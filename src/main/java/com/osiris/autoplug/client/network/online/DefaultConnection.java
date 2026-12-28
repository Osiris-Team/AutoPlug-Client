package com.osiris.autoplug.client.network.online;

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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public abstract class DefaultConnection implements AutoCloseable {
    public static boolean DEBUG = false;
    public static ExecutorService exec = Executors.newCachedThreadPool();
    /** Serializes YAML config load/save I/O across parallel secondary connection startups (prevents Windows file-lock collisions). */
    public static final Object CONFIG_IO_LOCK = new Object();

    public static final String NO_KEY = "NO_KEY";
    public static final EventLoopGroup GROUP = new NioEventLoopGroup(2);
    private static final int MAX_THROTTLE_RETRIES = 6;

    public final byte conType;
    public byte errorCode = 0;
    public volatile Channel channel;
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

    public synchronized boolean open() throws Exception {
        safeDebug("open()");
        try {
            _open(0);
        } catch (Exception e) {
            if (errorCode == 2) {
                safeDebug("Server reports duplicate key. Waiting 10s for old session to clear...");
                Thread.sleep(10000);
                _open(0);
            } else {
                throw e;
            }
        }
        throwError();
        return errorCode == 0;
    }

    public int initalReconnectDelay = 1000;
    public int additionalReconnectDelay = 30000;
    public int maxReconnectDelay = 60000;
    public int currentReconnectDelay = initalReconnectDelay;
    protected int getNewReconnectDelay() {
        int delay = currentReconnectDelay;
        currentReconnectDelay = Math.min(maxReconnectDelay, currentReconnectDelay + additionalReconnectDelay); // For next time
        return delay;
    }

    public volatile boolean isReconnectAllowed = true;
    public volatile boolean isReconnectAllowedWhenUserIsOffline = false;
    protected long preReconnectGraceMs = 5000L;

    private void safeDebug(String msg) {
        try {
            if (com.osiris.jlib.logger.LogFileWriter.BUFFERED_WRITER == null) return;
            AL.debug(this.getClass(), msg);
        } catch (Throwable ignored) {
        }
    }

    private void safeWarn(String msg, Throwable cause) {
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
                        // Assign active channel before any network I/O begins so channelInactive sees exact identity
                        DefaultConnection.this.channel = ch;

                        if (useSsl) {
                            SslContext sslCtx = SslContextBuilder.forClient()
                                    .trustManager(InsecureTrustManagerFactory.INSTANCE)
                                    .build();
                            ch.pipeline().addLast(sslCtx.newHandler(ch.alloc(), finalIp, finalPort));
                        }

                        ch.pipeline().addLast(new AuthHandler(finalKey, conType, authFuture, handlingThrottle, authSucceeded));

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

                                // Only reconnect for the CURRENT active channel after auth succeeded;
                                // NEVER call synchronized scheduleReconnect() directly on Netty's EventLoop thread!
                                if (ctx.channel() == DefaultConnection.this.channel
                                        && authSucceeded.get()
                                        && !isClosing.get()
                                        && !handlingThrottle.get()) {
                                    DefaultConnection.exec.submit(DefaultConnection.this::scheduleReconnect);
                                }

                                super.channelInactive(ctx);
                            }

                            @Override
                            public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
                                if(DEBUG) AL.info("["+_this.getClass().getSimpleName()+"] exceptionCaught: " + cause);

                                if (ctx.channel() == DefaultConnection.this.channel
                                        && authSucceeded.get()
                                        && !isClosing.get()
                                        && !handlingThrottle.get()) {
                                    DefaultConnection.exec.submit(DefaultConnection.this::scheduleReconnect);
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
            currentReconnectDelay = initalReconnectDelay; // Reset reconnect delay on success connect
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
        if (errorCode == 0) safeDebug("[CON_TYPE: " + conType + "] Authenticated server successfully!");
        else if (errorCode == 1) throw new Exception("Authentication failed: No matching server key found!");
        else if (errorCode == 2) throw new Exception("Authentication failed: Another client with this key is already connected!");
        else if (errorCode == 3) throw new Exception("Authentication failed: Main-Con must be established first!");
        else throw new Exception("Authentication failed with unknown error code: " + errorCode);
    }

    public boolean isConnected() {
        return channel != null && channel.isActive();
    }

    @Override
    public synchronized void close() {
        safeDebug("close()");
        isClosing.set(true);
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
        boolean secondary = isSecondary();
        boolean closing = isClosing.get();

        boolean chActive = channel != null && channel.isActive();
        boolean chOpen = channel != null && channel.isOpen();
        boolean chWritable = channel != null && channel.isWritable();

        return getClass().getSimpleName() +
                "@" + Integer.toHexString(System.identityHashCode(this)) +

                " " + (useSsl ? "ssl" : "!ssl") +
                " " + (connected ? "connected" : "!connected") +
                " " + (closing ? "closing" : "!closing") +

                " " + (chActive ? "chActive" : "!chActive") +
                " " + (chOpen ? "chOpen" : "!chOpen") +
                " " + (chWritable ? "chWritable" : "!chWritable") +

                " err=" + errorCode +

                " rDelay=" + currentReconnectDelay +
                " rThread=" + (reconnectThread != null ? reconnectThread.getState() : "null");
    }

    public static class AuthHandler extends ByteToMessageDecoder {
        private final String key;
        private final byte type;
        private final CompletableFuture<Byte> future;
        private final AtomicBoolean handlingThrottle;
        private final AtomicBoolean authSucceeded;
        private boolean sentKey = false;

        public AuthHandler(String key, byte type, CompletableFuture<Byte> future) {
            this(key, type, future, null, null);
        }

        public AuthHandler(String key, byte type, CompletableFuture<Byte> future, @Nullable AtomicBoolean handlingThrottle) {
            this(key, type, future, handlingThrottle, null);
        }

        public AuthHandler(String key, byte type, CompletableFuture<Byte> future,
                           @Nullable AtomicBoolean handlingThrottle,
                           @Nullable AtomicBoolean authSucceeded) {
            this.key = key;
            this.type = type;
            this.future = future;
            this.handlingThrottle = handlingThrottle;
            this.authSucceeded = authSucceeded;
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
                if (error == 0 && authSucceeded != null) {
                    authSucceeded.set(true);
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