package com.osiris.autoplug.client.network.online;

import com.osiris.autoplug.client.SingleInstanceLock;
import com.osiris.autoplug.client.configs.GeneralConfig;
import com.osiris.autoplug.client.configs.SystemConfig;
import com.osiris.autoplug.client.utils.GD;
import com.osiris.jlib.logger.AL;
import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.channel.*;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.handler.codec.ByteToMessageDecoder;
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslContextBuilder;
import io.netty.handler.ssl.util.InsecureTrustManagerFactory;
import org.jetbrains.annotations.Nullable;

import java.security.InvalidKeyException;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public abstract class DefaultConnection implements AutoCloseable {
    public static boolean DEBUG = false;
    public static ExecutorService exec = Executors.newCachedThreadPool();
    /** Serializes YAML config load/save I/O across parallel secondary connection startups (prevents Windows file-lock collisions). */
    public static final Object CONFIG_IO_LOCK = new Object();

    public static final String NO_KEY = "NO_KEY";
    public static final EventLoopGroup GROUP = new NioEventLoopGroup(2);
    public static final int TCP_KEEPALIVE_IDLE_SECONDS = 60;
    public static final int TCP_KEEPALIVE_INTERVAL_SECONDS = 10;
    public static final int TCP_KEEPALIVE_COUNT = 3;
    private static final int MAX_THROTTLE_RETRIES = 6;

    /**
     * Tunes OS-level Layer-4 TCP keepalive probes (60s idle, 10s interval, 3 probes) on Java 11+ JVMs via
     * reflection so Java 9 source compatibility is preserved while keeping NAT mappings warm across all
     * connections and reaping silent half-open drops without sending any application-layer bytes.
     *
     * @return number of keepalive options applied (SO_KEEPALIVE + up to 3 extended TCP options)
     */
    public static int applyTcpKeepaliveTuning(Channel ch) {
        if (ch == null) return 0;
        int applied = 0;
        try {
            if (ch.config().setOption(ChannelOption.SO_KEEPALIVE, true)) {
                applied++;
            }
        } catch (Throwable ignored) {
        }
        applied += trySetExtendedSocketOption(ch, "TCP_KEEPIDLE", TCP_KEEPALIVE_IDLE_SECONDS);
        applied += trySetExtendedSocketOption(ch, "TCP_KEEPINTERVAL", TCP_KEEPALIVE_INTERVAL_SECONDS);
        applied += trySetExtendedSocketOption(ch, "TCP_KEEPCOUNT", TCP_KEEPALIVE_COUNT);
        return applied;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static int trySetExtendedSocketOption(Channel ch, String fieldName, Integer value) {
        try {
            Class<?> extClass = Class.forName("jdk.net.ExtendedSocketOptions");
            java.net.SocketOption opt = (java.net.SocketOption) extClass.getField(fieldName).get(null);
            ChannelOption nettyOpt = io.netty.channel.socket.nio.NioChannelOption.of(opt);
            return ch.config().setOption(nettyOpt, value) ? 1 : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    public final byte conType;
    public byte errorCode = 0;
    public volatile Channel channel;
    private volatile boolean authenticated = false;
    public volatile boolean disabledInConfig = false;
    public volatile boolean reportedMissingByServer = false;
    public volatile long mainSessionEpoch = -1L;
    public AtomicBoolean isClosing = new AtomicBoolean(false);
    private final AtomicBoolean handlingThrottle = new AtomicBoolean(false);
    private boolean useSsl = false;

    /** Protected hook so tests can supply connection coordinates without touching disk configs. */
    protected static final class EndpointConfig {
        public final String serverKey;
        public final String ip;
        public final int port;
        public final boolean useSsl;

        public EndpointConfig(String serverKey, String ip, int port, boolean useSsl) {
            this.serverKey = serverKey;
            this.ip = ip;
            this.port = port;
            this.useSsl = useSsl;
        }
    }

    protected EndpointConfig loadEndpointConfig() throws Exception {
        synchronized (CONFIG_IO_LOCK) {
            String serverKey = new GeneralConfig().server_key.asString();
            if (serverKey == null || serverKey.equals("INSERT_KEY_HERE") || serverKey.equals("null") || serverKey.equals(NO_KEY))
                throw new InvalidKeyException("No valid key provided. Register your server at " + GD.OFFICIAL_WEBSITE);

            serverKey = serverKey.trim();

            SystemConfig systemConfig = new SystemConfig();
            String ip = systemConfig.autoplug_web_ip.asString();
            int port = systemConfig.autoplug_web_port.asInt();
            boolean ssl = systemConfig.autoplug_web_ssl.asBoolean();
            return new EndpointConfig(serverKey, ip, port, ssl);
        }
    }

    @Nullable public ConMain conMain = null;
    public boolean isSecondary(){
        return conMain != null;
    }

    public Thread reconnectThread = null;

    public DefaultConnection(byte con_type) {
        this.conType = con_type;
    }

    protected void initConnectionPipeline(SocketChannel ch) throws Exception {
        // Subclasses can install protocol handlers before authentication completes.
    }

    /** Grace wait (ms) on first server errorCode=2 before retrying once, allowing a half-open zombie session to clear. */
    protected long duplicateKeyRetryWaitMs = 10_500L;

    public synchronized boolean open() throws Exception {
        safeDebug("open()");
        _open(0);
        if (errorCode == 2) {
            // First errorCode=2 could be our own half-open zombie socket after a sudden network drop:
            // wait once past the server's 10s pong-liveness window before declaring a live duplicate conflict.
            if (!duplicateClientSuspected.get() && duplicateKeyRetryWaitMs > 0L) {
                safeWarn("AutoPlug-Web reports another client with this server key is already connected (errorCode=2). "
                        + "Waiting " + Math.max(1L, duplicateKeyRetryWaitMs / 1000L)
                        + "s in case a previous session is still timing out...", null);
                Thread.sleep(duplicateKeyRetryWaitMs);
                _open(0);
            }
            if (errorCode == 2) {
                duplicateClientSuspected.set(true);
                if (currentReconnectDelay < additionalReconnectDelay) {
                    currentReconnectDelay = Math.min(maxReconnectDelay, Math.max(initalReconnectDelay, additionalReconnectDelay));
                }
            }
        }
        if (errorCode != 0) {
            authenticated = false;
            Channel rejectedCh = this.channel;
            if (rejectedCh != null && rejectedCh.isActive()) {
                try { rejectedCh.close(); } catch (Exception ignored) {}
            }
        }
        throwError();
        return errorCode == 0;
    }

    public int initalReconnectDelay = 1000;
    public int additionalReconnectDelay = 30000;
    public int maxReconnectDelay = 60000;
    public int currentReconnectDelay = initalReconnectDelay;

    /** Minimum authenticated lifetime before a session counts as stable (> maxReconnectDelay + grace + jitter). */
    protected long stableConnectionThresholdMs = 90_000L;
    /** Consecutive short-lived authenticated drops before diagnosing a duplicate client sharing the same server key. */
    protected int rapidDisconnectConflictThreshold = 3;
    /** Enabled on permanent connections (ConMain) to detect & back off duplicate-key kick loops. */
    protected boolean enableDuplicateConflictBackoff = false;
    /** Random jitter bound (ms) added during duplicate-client backoff so competing clients break lockstep. */
    protected int duplicateConflictJitterMaxMs = 5000;

    private final AtomicLong lastAuthenticatedAtMs = new AtomicLong(0L);
    private final AtomicInteger consecutiveShortLivedDisconnects = new AtomicInteger(0);
    private final AtomicBoolean duplicateClientSuspected = new AtomicBoolean(false);

    protected int getNewReconnectDelay() {
        int delay = currentReconnectDelay;
        currentReconnectDelay = Math.min(maxReconnectDelay, currentReconnectDelay + additionalReconnectDelay); // For next time
        if (duplicateClientSuspected.get() && duplicateConflictJitterMaxMs > 0) {
            delay += ThreadLocalRandom.current().nextInt(duplicateConflictJitterMaxMs + 1);
        }
        return delay;
    }

    public boolean isDuplicateClientSuspected() {
        checkConnectionStabilized();
        return duplicateClientSuspected.get();
    }

    public int getConsecutiveShortLivedDisconnects() {
        checkConnectionStabilized();
        return consecutiveShortLivedDisconnects.get();
    }

    public long getLastAuthenticatedAtMs() {
        return lastAuthenticatedAtMs.get();
    }

    public boolean isAuthenticated() {
        return authenticated;
    }

    /**
     * Checks whether the active authenticated connection has survived long enough to be considered stable,
     * clearing any prior duplicate-client conflict state and restoring the fast initial reconnect delay.
     */
    public void checkConnectionStabilized() {
        if (!isConnected()) return;
        long connectedAt = lastAuthenticatedAtMs.get();
        if (connectedAt <= 0L) return;
        long livedMs = System.currentTimeMillis() - connectedAt;
        if (livedMs < stableConnectionThresholdMs) return;

        if (consecutiveShortLivedDisconnects.get() > 0 || duplicateClientSuspected.get()) {
            boolean wasSuspected = duplicateClientSuspected.getAndSet(false);
            consecutiveShortLivedDisconnects.set(0);
            currentReconnectDelay = initalReconnectDelay;
            if (wasSuspected) {
                safeInfo(getClass().getSimpleName() + " connection stabilized (" + (livedMs / 1000L)
                        + "s); previous duplicate-client conflict cleared.");
            }
        }
    }

    protected synchronized void onUnexpectedDisconnectAfterAuth() {
        if (isClosing.get()) return;
        // Atomically consume this session's auth timestamp so exceptionCaught + channelInactive never double-count.
        long connectedAt = lastAuthenticatedAtMs.getAndSet(0L);
        if (connectedAt <= 0L) return;

        long livedMs = Math.max(0L, System.currentTimeMillis() - connectedAt);
        if (livedMs >= stableConnectionThresholdMs) {
            boolean wasSuspected = duplicateClientSuspected.getAndSet(false);
            consecutiveShortLivedDisconnects.set(0);
            currentReconnectDelay = initalReconnectDelay;
            if (wasSuspected) {
                safeDebug("Session remained stable for " + (livedMs / 1000L) + "s before disconnect; cleared duplicate-client conflict.");
            }
            return;
        }

        int streak = consecutiveShortLivedDisconnects.incrementAndGet();
        if (!enableDuplicateConflictBackoff) return;

        if (streak >= rapidDisconnectConflictThreshold) {
            duplicateClientSuspected.set(true);
            if (currentReconnectDelay < additionalReconnectDelay) {
                currentReconnectDelay = Math.min(maxReconnectDelay, Math.max(initalReconnectDelay, additionalReconnectDelay));
            }
            final int nextDelaySec = Math.max(1, currentReconnectDelay / 1000);
            final long livedSec = Math.max(1L, livedMs / 1000L);
            final int reportedStreak = streak;
            // Collect OS process list asynchronously so OSHI initialization never stalls the synchronized connection monitor
            DefaultConnection.exec.submit(() -> {
                String procReport = SingleInstanceLock.formatRunningAutoPlugProcesses();
                safeWarn("POSSIBLE DUPLICATE AUTOPLUG-CLIENT DETECTED! "
                        + getClass().getSimpleName() + " authenticated " + reportedStreak
                        + " times in a row, but AutoPlug-Web closed the connection after only "
                        + livedSec + "s. "
                        + "Another AutoPlug-Client instance (in this folder, a copied folder, or on another machine) "
                        + "is likely running with the SAME server key (autoplug/general.yml -> server.key). "
                        + "Close the duplicate instance or use a unique server key. "
                        + "Backing off reconnects (next attempt in ~" + nextDelaySec + "s)."
                        + (procReport.isEmpty() ? "" : ("\n" + procReport)), null);
            });
        }
    }

    public volatile boolean isReconnectAllowed = true;
    public volatile boolean isReconnectAllowedWhenUserIsOffline = false;
    protected long preReconnectGraceMs = 5000L;

    protected void safeDebug(String msg) {
        try {
            if (com.osiris.jlib.logger.LogFileWriter.BUFFERED_WRITER == null) return;
            AL.debug(this.getClass(), msg);
        } catch (Throwable ignored) {
        }
    }

    protected void safeInfo(String msg) {
        try {
            if (com.osiris.jlib.logger.LogFileWriter.BUFFERED_WRITER == null) return;
            AL.info(msg);
        } catch (Throwable ignored) {
        }
    }

    protected void safeWarn(String msg, Throwable cause) {
        try {
            if (com.osiris.jlib.logger.LogFileWriter.BUFFERED_WRITER == null) return;
            if (cause != null) {
                Exception ex = (cause instanceof Exception) ? (Exception) cause : new Exception(cause);
                AL.warn(msg, ex);
            } else {
                AL.warn(msg);
            }
        } catch (Throwable ignored) {
        }
    }

    public boolean isReconnectPending() {
        Thread t = reconnectThread;
        return t != null && t.isAlive();
    }

    protected synchronized void closeChannelOnly() {
        if (channel != null && channel.isActive()) {
            try { channel.close(); } catch (Exception ignored) {}
        }
    }

    public synchronized void scheduleReconnect() {
        if (reconnectThread != null && reconnectThread != Thread.currentThread()) {
            try { reconnectThread.interrupt(); } catch (Exception ignored) {}
        }

        if (isClosing.get()) return;
        if (!isReconnectAllowed) return;
        if (!isReconnectAllowedWhenUserIsOffline){
            if(conMain != null && !conMain.isUserActive.get()) return; // Dont try reconnect when the user is offline anyways
        }

        reconnectThread = new Thread(() -> {
            try {
                int delay = getNewReconnectDelay();

                // Wait so that the user inactivity ping reaches the main con
                // and re-check before actually trying a reconnect to avoid wrong reconnects in this situation
                safeDebug("Connection closed, might be a valid close. Waiting " + preReconnectGraceMs + "ms before attempting actual reconnect...");
                if (preReconnectGraceMs > 0) Thread.sleep(preReconnectGraceMs);
                if (isClosing.get() || !isReconnectAllowed) return;
                if (!isReconnectAllowedWhenUserIsOffline){
                    if(conMain != null && !conMain.isUserActive.get()) return; // Dont try reconnect when the user is offline anyways
                }

                safeWarn(this.getClass().getSimpleName() + " Connection problems! Reconnecting in " + delay / 1000 + " seconds...", null);
                if (delay > 0) Thread.sleep(delay);
                if (isClosing.get() || !isReconnectAllowed) return;

                if(conMain != null // same as isSecondary()
                        && !conMain.isConnected()){
                    safeDebug("Reconnect attempt aborted," +
                            " because main con is not connected. Assume reconnect will be handled by main con.");
                    return;
                }

                if (!open()) {
                    if (disabledInConfig) return;
                    isClosing.set(false);
                    scheduleReconnect();
                }
            } catch (InterruptedException e){
                // Do nothing on interrupt since its planned
                safeDebug("Interrupted reconnect thread.");
            }
            catch (Exception e) {
                if (e instanceof InvalidKeyException) {
                    safeWarn("Reconnect aborted due to invalid server key", e);
                    return;
                }
                safeWarn("Reconnect error (will retry)", e);
                if (!isClosing.get() && isReconnectAllowed) {
                    scheduleReconnect();
                }
            }
        }, "AutoPlug-Reconnect-" + getClass().getSimpleName());

        reconnectThread.setDaemon(true);
        reconnectThread.start();
        closeChannelOnly();
    }

    private synchronized int _open(int throttleAttempt) throws Exception {
        errorCode = 0;
        authenticated = false;
        reportedMissingByServer = false;

        // Cancel any stale sleeping reconnectThread (e.g. from OS sleep/wake) so it cannot wake up later
        // and unnecessarily tear down the fresh channel we are opening right now.
        Thread rt = reconnectThread;
        if (rt != null && rt != Thread.currentThread()) {
            try { rt.interrupt(); } catch (Exception ignored) {}
        }

        // Close any previous channel BEFORE clearing isClosing so its channelInactive can NEVER trigger
        // a competing scheduleReconnect() or deadlock Netty's EventLoop waiting on synchronized(this).
        Channel oldChannel = this.channel;
        this.channel = null;
        if (oldChannel != null && oldChannel.isActive()) {
            isClosing.set(true);
            try { oldChannel.close().sync(); } catch (Exception ignored) {}
        }
        isClosing.set(false);

        EndpointConfig cfg = loadEndpointConfig();
        final String finalKey = cfg.serverKey;
        final String finalIp = cfg.ip;
        final int finalPort = cfg.port;
        this.useSsl = cfg.useSsl;

        safeDebug("[CON_TYPE: " + conType + "] Connecting to AutoPlug-Web (" + finalIp + ":" + finalPort + ")...");

        CompletableFuture<Byte> authFuture = new CompletableFuture<>();
        final AtomicBoolean authSucceeded = new AtomicBoolean(false);
        final AtomicBoolean disconnectHandled = new AtomicBoolean(false);
        final Runnable onAuthSuccess = () -> {
            authenticated = true;
            reportedMissingByServer = false;
            lastAuthenticatedAtMs.set(System.currentTimeMillis());
        };

        Object _this = this;

        Bootstrap b = new Bootstrap();
        b.group(GROUP)
                .channel(NioSocketChannel.class)
                .option(ChannelOption.TCP_NODELAY, true)
                .option(ChannelOption.SO_KEEPALIVE, true)
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 10000)
                .handler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel ch) throws Exception {
                        applyTcpKeepaliveTuning(ch);
                        // Assign active channel before any network I/O begins so channelInactive sees exact identity
                        DefaultConnection.this.channel = ch;

                        if (useSsl) {
                            SslContext sslCtx = SslContextBuilder.forClient()
                                    .trustManager(InsecureTrustManagerFactory.INSTANCE)
                                    .build();
                            ch.pipeline().addLast(sslCtx.newHandler(ch.alloc(), finalIp, finalPort));
                        }

                        ch.pipeline().addLast(new AuthHandler(finalKey, conType, authFuture, handlingThrottle, authSucceeded, onAuthSuccess));

                        initConnectionPipeline(ch);

                        ch.pipeline().addLast(new ChannelInboundHandlerAdapter() {
                            @Override
                            public void channelRead(ChannelHandlerContext ctx, Object msg)
                                    throws Exception {
                                if (msg instanceof ByteBuf) {
                                    ByteBuf buf = (ByteBuf) msg;

                                    if(DEBUG) AL.info("["+_this.getClass().getSimpleName()+"] inbound ByteBuf; readableBytes="
                                            + buf.readableBytes()
                                            + "; firstByte="
                                            + (buf.isReadable()
                                            ? (buf.getByte(buf.readerIndex()) & 0xFF)
                                            : -1));
                                } else {
                                    if(DEBUG) AL.info("["+_this.getClass().getSimpleName()+"] inbound message type="
                                            + msg.getClass().getName());
                                }

                                super.channelRead(ctx, msg);
                            }

                            @Override
                            public void channelInactive(ChannelHandlerContext ctx)
                                    throws Exception {
                                if(DEBUG) AL.info("["+_this.getClass().getSimpleName()+"] channelInactive");

                                if (ctx.channel() == DefaultConnection.this.channel) {
                                    authenticated = false;
                                }

                                // Only reconnect ONCE per channel after auth succeeded (exceptionCaught + channelInactive
                                // both fire on socket resets/keepalive timeouts — never double-escalate rDelay 1s -> 31s!);
                                // NEVER call synchronized scheduleReconnect() directly on Netty's EventLoop thread!
                                if (ctx.channel() == DefaultConnection.this.channel
                                        && authSucceeded.get()
                                        && !isClosing.get()
                                        && !handlingThrottle.get()
                                        && disconnectHandled.compareAndSet(false, true)) {
                                    DefaultConnection.exec.submit(() -> {
                                        onUnexpectedDisconnectAfterAuth();
                                        scheduleReconnect();
                                    });
                                }

                                super.channelInactive(ctx);
                            }

                            @Override
                            public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
                                if(DEBUG) AL.info("["+_this.getClass().getSimpleName()+"] exceptionCaught: " + cause);

                                if (ctx.channel() == DefaultConnection.this.channel
                                        && authSucceeded.get()
                                        && !isClosing.get()
                                        && !handlingThrottle.get()
                                        && disconnectHandled.compareAndSet(false, true)) {
                                    DefaultConnection.exec.submit(() -> {
                                        onUnexpectedDisconnectAfterAuth();
                                        scheduleReconnect();
                                    });
                                }
                                ctx.close();
                            }
                        });
                    }
                });

        try {
            handlingThrottle.set(false);
            channel = b.connect(finalIp, finalPort).sync().channel();
            this.errorCode = authFuture.get(60, TimeUnit.SECONDS);
            if (this.errorCode == 0) {
                authenticated = true;
                reportedMissingByServer = false;
                lastAuthenticatedAtMs.set(System.currentTimeMillis());
                if (consecutiveShortLivedDisconnects.get() == 0) {
                    if (duplicateClientSuspected.getAndSet(false)) {
                        safeInfo(getClass().getSimpleName() + " connected cleanly; previous duplicate-client conflict resolved.");
                    }
                    currentReconnectDelay = initalReconnectDelay; // Reset reconnect delay on success connect
                }
            }
        } catch (Exception e) {
            if (e.getMessage() != null && e.getMessage().contains("Throttled") && throttleAttempt < MAX_THROTTLE_RETRIES) {
                handlingThrottle.set(true);
                int punishment = 2000;
                try {
                    String[] parts = e.getMessage().split(":");
                    if (parts.length >= 2) {
                        punishment = Math.max(250, Math.min(30000, Integer.parseInt(parts[parts.length - 1].trim())));
                    }
                } catch (NumberFormatException ignored) {}
                safeDebug("[CON_TYPE: " + conType + "] Throttled! Retrying in " + punishment / 1000 + "s.");
                Thread.sleep(punishment + 250L);
                handlingThrottle.set(false);
                return _open(throttleAttempt + 1);
            }
            // Clean up failed/half-open channel before bubbling up
            Channel failedCh = this.channel;
            if (failedCh != null && failedCh.isActive()) {
                try { failedCh.close(); } catch (Exception ignored) {}
            }
            throw e;
        } finally {
            handlingThrottle.set(false);
        }

        return errorCode;
    }

    private void throwError() throws Exception {
        switch (errorCode) {
            case 0:
                safeDebug("[CON_TYPE: " + conType + "] Authenticated server successfully!");
                break;
            case 1:
                throw new Exception("[CON_TYPE: " + conType + "] Authentication failed (code:1): No matching server key found! "
                        + "Register your server at " + GD.OFFICIAL_WEBSITE
                        + ", get your server-key and add it to /autoplug/general.yml. Enter '.con reload' to retry.");
            case 2:
                String procReport = SingleInstanceLock.formatRunningAutoPlugProcesses();
                throw new Exception("[CON_TYPE: " + conType + "] Authentication failed (errorCode=2): "
                        + "Another AutoPlug-Client with this server key (autoplug/general.yml -> server.key) "
                        + "is already connected to AutoPlug-Web! Close that connection and restart AutoPlug."
                        + (procReport.isEmpty() ? "" : ("\n" + procReport)));
            case 3:
                throw new Exception("[CON_TYPE: " + conType + "] Authentication failed (code:3): "
                        + "Main-Con must be established first before secondary connections!");
            case 4:
                throw new Exception("[CON_TYPE: " + conType + "] Authentication failed (code:4): "
                        + "Unknown connection type! Make sure that AutoPlug is up-to-date!");
            case 5:
                throw new Exception("[CON_TYPE: " + conType + "] Authentication failed (code:5): "
                        + "No user account found for the provided server key!");
            case 7:
                throw new Exception("[CON_TYPE: " + conType + "] Authentication failed (code:7): "
                        + "A severe error occurred at AutoPlug-Web. Please notify the developers!");
            default:
                throw new Exception("[CON_TYPE: " + conType + "] Authentication failed with unknown error code: " + errorCode);
        }
    }

    public boolean isConnected() {
        return channel != null && channel.isActive() && authenticated;
    }

    @Override
    public synchronized void close() {
        safeDebug("close()");
        isClosing.set(true);
        authenticated = false;
        reportedMissingByServer = false;
        lastAuthenticatedAtMs.set(0L);
        consecutiveShortLivedDisconnects.set(0);
        duplicateClientSuspected.set(false);
        currentReconnectDelay = initalReconnectDelay;
        Thread rt = reconnectThread;
        if (rt != null && rt != Thread.currentThread()) {
            try { rt.interrupt(); } catch (Exception ignored) {}
        }
        if (channel != null && channel.isActive()) {
            channel.close();
        }
    }

    @Override
    public String toString() {
        boolean connected = isConnected();
        boolean closing = isClosing.get();

        Channel ch = this.channel;
        boolean chActive = ch != null && ch.isActive();
        boolean chOpen = ch != null && ch.isOpen();
        boolean chWritable = ch != null && ch.isWritable();
        String localPortStr = "";
        if (ch != null && ch.localAddress() instanceof java.net.InetSocketAddress) {
            localPortStr = " localPort=" + ((java.net.InetSocketAddress) ch.localAddress()).getPort();
        }

        return getClass().getSimpleName() +
                "@" + Integer.toHexString(System.identityHashCode(this)) +

                " " + (useSsl ? "ssl" : "!ssl") +
                " " + (connected ? "connected" : "!connected") +
                " " + (authenticated ? "auth" : "!auth") +
                " " + (closing ? "closing" : "!closing") +
                (disabledInConfig ? " disabledInConfig" : "") +
                (reportedMissingByServer ? " SERVER_REPORTS_OFFLINE" : "") +

                " " + (chActive ? "chActive" : "!chActive") +
                " " + (chOpen ? "chOpen" : "!chOpen") +
                " " + (chWritable ? "chWritable" : "!chWritable") +
                localPortStr +

                " err=" + errorCode +

                " rDelay=" + currentReconnectDelay +
                " rThread=" + (reconnectThread != null ? reconnectThread.getState() : "null") +
                (duplicateClientSuspected.get() ? " duplicateConflict=true(streak=" + consecutiveShortLivedDisconnects.get() + ")" : "");
    }

    public static class AuthHandler extends ByteToMessageDecoder {
        private final String key;
        private final byte type;
        private final CompletableFuture<Byte> future;
        private final AtomicBoolean handlingThrottle;
        private final AtomicBoolean authSucceeded;
        private final Runnable onAuthSuccess;
        private boolean sentKey = false;

        public AuthHandler(String key, byte type, CompletableFuture<Byte> future) {
            this(key, type, future, null, null, null);
        }

        public AuthHandler(String key, byte type, CompletableFuture<Byte> future, @Nullable AtomicBoolean handlingThrottle) {
            this(key, type, future, handlingThrottle, null, null);
        }

        public AuthHandler(String key, byte type, CompletableFuture<Byte> future,
                           @Nullable AtomicBoolean handlingThrottle,
                           @Nullable AtomicBoolean authSucceeded) {
            this(key, type, future, handlingThrottle, authSucceeded, null);
        }

        public AuthHandler(String key, byte type, CompletableFuture<Byte> future,
                           @Nullable AtomicBoolean handlingThrottle,
                           @Nullable AtomicBoolean authSucceeded,
                           @Nullable Runnable onAuthSuccess) {
            this.key = key;
            this.type = type;
            this.future = future;
            this.handlingThrottle = handlingThrottle;
            this.authSucceeded = authSucceeded;
            this.onAuthSuccess = onAuthSuccess;
        }

        @Override
        protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) throws Exception {

            if (!sentKey) {
                if (in.readableBytes() < 4) return;

                int punishment = in.readInt();
                if (punishment > 0) {
                    // Mark throttled BEFORE ctx.close() so channelInactive on the same EventLoop never spawns a competing reconnect
                    if (handlingThrottle != null) handlingThrottle.set(true);
                    future.completeExceptionally(new Exception("Throttled:" + punishment));
                    ctx.close();
                    return;
                }

                ByteBuf buf = ctx.alloc().buffer();
                NettyUtils.writeUTF(buf, key);
                buf.writeByte(type);
                ctx.writeAndFlush(buf);

                sentKey = true;
            } else {
                if (in.readableBytes() < 1) return;

                byte error = in.readByte();
                if (error == 0) {
                    if (authSucceeded != null) authSucceeded.set(true);
                    if (onAuthSuccess != null) onAuthSuccess.run();
                }
                ctx.pipeline().remove(this);
                future.complete(error);
            }
        }

        @Override
        public void channelInactive(ChannelHandlerContext ctx) throws Exception {
            if (!future.isDone()) {
                future.completeExceptionally(new java.io.IOException("Connection closed before authentication completed."));
            }
            super.channelInactive(ctx);
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            future.completeExceptionally(cause);
            ctx.close();
        }
    }
}