package com.osiris.autoplug.client.network.online;

import com.osiris.autoplug.client.network.online.connections.*;
import com.osiris.jlib.logger.AL;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.socket.SocketChannel;
import io.netty.handler.codec.ReplayingDecoder;
import io.netty.handler.timeout.IdleStateEvent;
import io.netty.handler.timeout.IdleStateHandler;

import java.security.InvalidKeyException;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

public class ConMain extends DefaultConnection {
    /**
     * Backwards-compatible 1-byte heartbeat bitmask contract shared with AutoPlug-Web's {@code MainConnection}.
     * {@code 0x00} = inactive, {@code 0x01} = legacy active (no mask), {@code 0x80 | missingMask} = active + live missing mask.
     */
    public static final int HEARTBEAT_BITMASK_FLAG = 0x80;
    public static final int MISSING_CONSOLE_USER_INPUT = 0x01; // conType 1 -> CON_CONSOLE_RECEIVE
    public static final int MISSING_CONSOLE_STREAM     = 0x02; // conType 2 -> CON_CONSOLE_SEND
    public static final int MISSING_PRIVATE_DETAILS    = 0x04; // conType 6 -> CON_PRIVATE_DETAILS
    public static final int MISSING_FILE_MANAGER       = 0x08; // conType 5 -> CON_FILE_MANAGER
    public static final int MISSING_SYSTEM_CONSOLE     = 0x10; // conType 7 -> CON_SYSTEM_CONSOLE_SEND
    public static final int MISSING_SYSTEM_USER_INPUT  = 0x20; // conType 8 -> CON_SYSTEM_CONSOLE_RECEIVE
    public static final int MISSING_PUBLIC_DETAILS     = 0x40; // conType 4 -> CON_PUBLIC_DETAILS

    public final ConSendPublicDetails CON_PUBLIC_DETAILS = new ConSendPublicDetails();
    //
    public final ConAutoPlugConsoleReceive CON_CONSOLE_RECEIVE = new ConAutoPlugConsoleReceive();
    public final ConAutoPlugConsoleSend CON_CONSOLE_SEND = new ConAutoPlugConsoleSend();
    public final ConSystemConsoleSend CON_SYSTEM_CONSOLE_SEND = new ConSystemConsoleSend();
    public final ConSystemConsoleReceive CON_SYSTEM_CONSOLE_RECEIVE = new ConSystemConsoleReceive();
    public final ConSendPrivateDetails CON_PRIVATE_DETAILS = new ConSendPrivateDetails();
    public final ConFileManager CON_FILE_MANAGER = new ConFileManager();

    public boolean isDone = false; // So that the log isn't a mess because of the processes which start right after this.
    public AtomicBoolean isUserActive = new AtomicBoolean(false);
    public boolean isUserActiveOld = false;
    private volatile long lastSecondaryRecoveryMs = 0L;
    private final AtomicLong mainSessionEpoch = new AtomicLong(0L);
    /** Latest 7-bit missing-secondary mask reported by AutoPlug-Web (-1 if legacy server or no heartbeat yet). */
    public volatile int lastServerMissingMask = -1;

    /** Protected thresholds so tests can exercise server-guided desync recovery rapidly without 15s waits. */
    protected int serverMissingConsecutiveThreshold = 2;
    protected long staleReopenAuthGraceMs = 10_000L;
    protected long forcedResyncCooldownMs = 15_000L;
    protected long periodicRecoveryIntervalMs = 15_000L;

    private static final int[] TRACKED_BITS = new int[]{
            MISSING_CONSOLE_USER_INPUT,
            MISSING_CONSOLE_STREAM,
            MISSING_PRIVATE_DETAILS,
            MISSING_FILE_MANAGER,
            MISSING_SYSTEM_CONSOLE,
            MISSING_SYSTEM_USER_INPUT,
            MISSING_PUBLIC_DETAILS
    };
    private final int[] serverMissingStreaks = new int[TRACKED_BITS.length];
    private final long[] lastForcedResyncMs = new long[TRACKED_BITS.length];

    public ConMain() {
        super((byte) 0);
        CON_PUBLIC_DETAILS.conMain = this;
        CON_CONSOLE_RECEIVE.conMain = this;
        CON_CONSOLE_SEND.conMain = this;
        CON_SYSTEM_CONSOLE_SEND.conMain = this;
        CON_SYSTEM_CONSOLE_RECEIVE.conMain = this;
        CON_PRIVATE_DETAILS.conMain = this;
        CON_FILE_MANAGER.conMain = this;
        this.isReconnectAllowedWhenUserIsOffline = true; // Since this is the main connection
        this.enableDuplicateConflictBackoff = true; // Detect & back off duplicate-key kick loops
    }

    DefaultConnection[] trackedSecondaryConnections() {
        return new DefaultConnection[]{
                CON_CONSOLE_RECEIVE,
                CON_CONSOLE_SEND,
                CON_PRIVATE_DETAILS,
                CON_FILE_MANAGER,
                CON_SYSTEM_CONSOLE_SEND,
                CON_SYSTEM_CONSOLE_RECEIVE,
                CON_PUBLIC_DETAILS
        };
    }

    DefaultConnection[] tempSecondaryConnections() {
        return new DefaultConnection[]{
                CON_CONSOLE_RECEIVE, CON_CONSOLE_SEND,
                CON_SYSTEM_CONSOLE_RECEIVE, CON_SYSTEM_CONSOLE_SEND,
                CON_FILE_MANAGER, CON_PRIVATE_DETAILS
        };
    }

    private synchronized void resetMissingTracking() {
        for (int i = 0; i < serverMissingStreaks.length; i++) {
            serverMissingStreaks[i] = 0;
            lastForcedResyncMs[i] = 0L;
        }
        for (DefaultConnection con : trackedSecondaryConnections()) {
            con.reportedMissingByServer = false;
        }
    }

    public void resetDisabledFlags() {
        for (DefaultConnection con : trackedSecondaryConnections()) {
            con.disabledInConfig = false;
        }
    }

    long getMainSessionEpoch() {
        return mainSessionEpoch.get();
    }

    @Override
    protected void initConnectionPipeline(SocketChannel ch) {
        // Install heartbeat decoder BEFORE AuthHandler completes so early server pings are never dropped
        ch.pipeline().addLast(new IdleStateHandler(30, 0, 0, TimeUnit.SECONDS));
        ch.pipeline().addLast(new ReplayingDecoder<Void>() {
            @Override
            protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) {
                byte rawFlags = in.readByte();
                boolean active = (rawFlags != 0);
                boolean hasServerMask = active && ((rawFlags & HEARTBEAT_BITMASK_FLAG) != 0);
                int serverMissingMask = hasServerMask ? (rawFlags & 0x7F) : -1;
                lastServerMissingMask = serverMissingMask;

                isUserActive.set(active);
                checkConnectionStabilized();

                ByteBuf pong = ctx.alloc().buffer(1);
                pong.writeBoolean(true);
                ctx.writeAndFlush(pong);

                try {
                    long now = System.currentTimeMillis();
                    if (active && !isUserActiveOld) {
                        safeDebug("Owner/Staff is online/active.");
                        resetMissingTracking();
                        lastSecondaryRecoveryMs = now;
                        DefaultConnection.exec.submit(ConMain.this::ensureAllTempConsOpen);
                    } else if (active) {
                        if (hasServerMask) {
                            reconcileServerMissingMask(serverMissingMask, now);
                        }
                        if ((now - lastSecondaryRecoveryMs) >= periodicRecoveryIntervalMs) {
                            lastSecondaryRecoveryMs = now;
                            DefaultConnection.exec.submit(ConMain.this::recoverDisconnectedTempCons);
                        }
                    } else if (!active && isUserActiveOld) {
                        safeDebug("Owner/Staff is offline/inactive.");
                        resetMissingTracking();
                        // Never block Netty's EventLoop on synchronized con.close() calls
                        DefaultConnection.exec.submit(ConMain.this::closeTempCons);
                    }
                    isUserActiveOld = active;
                } catch (Exception e) {
                    safeWarn("Error handling heartbeat", e);
                }
                checkpoint();
            }

            @Override
            public void userEventTriggered(ChannelHandlerContext ctx, Object evt) throws Exception {
                if (evt instanceof IdleStateEvent) {
                    safeWarn("Server connection timed out (no ping received). Assuming connection is dead.", null);
                    // Closing the context triggers DefaultConnection's guarded tail channelInactive() -> reconnect
                    ctx.close();
                } else {
                    super.userEventTriggered(ctx, evt);
                }
            }
        });
    }

    /**
     * Reconciles AutoPlug-Web's live secondary-connection status mask against our local sockets.
     * Detects and self-heals half-open / NAT-evicted / superseded sockets where the local channel still reports
     * {@code chActive} while AutoPlug-Web reports the slot as OFFLINE.
     */
    void reconcileServerMissingMask(int missingMask, long nowMs) {
        if (!isConnected() || isClosing.get()) return;
        DefaultConnection[] cons = trackedSecondaryConnections();
        long currentEpoch = mainSessionEpoch.get();
        synchronized (this) {
            for (int i = 0; i < cons.length; i++) {
                DefaultConnection con = cons[i];
                boolean missing = (missingMask & TRACKED_BITS[i]) != 0;
                if (!missing) {
                    serverMissingStreaks[i] = 0;
                    con.reportedMissingByServer = false;
                    continue;
                }

                con.reportedMissingByServer = true;
                if (con.disabledInConfig) {
                    serverMissingStreaks[i] = 0;
                    continue;
                }

                int streak = ++serverMissingStreaks[i];
                if (streak < serverMissingConsecutiveThreshold) continue;
                if (con.isReconnectPending()) continue;
                if ((nowMs - lastForcedResyncMs[i]) < forcedResyncCooldownMs) continue;

                boolean localConnected = con.isConnected();
                boolean staleEpoch = localConnected && con.mainSessionEpoch != currentEpoch;
                long authAgeMs = nowMs - con.getLastAuthenticatedAtMs();
                if (localConnected && !staleEpoch && authAgeMs < staleReopenAuthGraceMs) {
                    // Freshly authenticated moments ago; give AutoPlug-Web a brief window before forcing reopen
                    continue;
                }

                lastForcedResyncMs[i] = nowMs;
                serverMissingStreaks[i] = 0;
                final DefaultConnection target = con;
                final boolean force = localConnected;
                DefaultConnection.exec.submit(() -> openSecondarySafely(target, force));
            }
        }
    }

    @Override
    public boolean open() {
        try {
            // Reset active-session state AND close any orphaned temp secondary channels from a previous MainConnection
            // BEFORE opening the new MainConnection so stale half-open sockets can never survive a reconnect.
            isUserActiveOld = false;
            isUserActive.set(false);
            lastServerMissingMask = -1;
            resetMissingTracking();
            closeTempCons();
            safeInfo("Authenticating server...");
            super.open();
            long epoch = mainSessionEpoch.incrementAndGet();
            safeInfo("Authentication success!");
            openPermanentSecondary(epoch);
            ConServerSoftware.sendAsyncQuietly();
            isDone = true;
        } catch (Exception e) {
            isDone = true;
            safeWarn("ConMain open failed", e);
            if (e instanceof InvalidKeyException) return false;
            if (!isReconnectPending()) scheduleReconnect();
            return false;
        }
        return true;
    }

    void openPermanentSecondary(long epoch) {
        try {
            CON_PUBLIC_DETAILS.isClosing.set(false);
            if (CON_PUBLIC_DETAILS.open()) {
                CON_PUBLIC_DETAILS.mainSessionEpoch = epoch;
            }
        } catch (Exception pubEx) {
            safeWarn("Failed opening ConSendPublicDetails: " + pubEx.getMessage(), null);
            if (!(pubEx instanceof InvalidKeyException) && isConnected() && !isClosing.get()) {
                CON_PUBLIC_DETAILS.scheduleReconnect();
            }
        }
    }

    @Override
    public void close() {
        closeTempCons();
        closePermCons();
    }

    public void closePermCons() {
        isUserActiveOld = false;
        isUserActive.set(false);
        lastServerMissingMask = -1;
        resetMissingTracking();
        super.close();
        try { CON_PUBLIC_DETAILS.close(); } catch (Exception ignored) {}
    }

    private void ensureAllTempConsOpen() {
        long epoch = mainSessionEpoch.get();
        for (DefaultConnection con : tempSecondaryConnections()) {
            boolean staleEpoch = con.isConnected() && con.mainSessionEpoch != epoch;
            DefaultConnection.exec.submit(() -> openSecondarySafely(con, staleEpoch));
        }
        if (!CON_PUBLIC_DETAILS.isConnected() && !CON_PUBLIC_DETAILS.disabledInConfig && !CON_PUBLIC_DETAILS.isReconnectPending()) {
            DefaultConnection.exec.submit(() -> openSecondarySafely(CON_PUBLIC_DETAILS, false));
        }
    }

    private void recoverDisconnectedTempCons() {
        if (!isUserActive.get() || !isConnected()) return;
        long epoch = mainSessionEpoch.get();
        for (DefaultConnection con : tempSecondaryConnections()) {
            if (con.disabledInConfig) continue;
            boolean staleEpoch = con.isConnected() && con.mainSessionEpoch != epoch;
            if ((!con.isConnected() || staleEpoch) && !con.isReconnectPending()) {
                DefaultConnection.exec.submit(() -> openSecondarySafely(con, staleEpoch));
            }
        }
        if (!CON_PUBLIC_DETAILS.disabledInConfig
                && (!CON_PUBLIC_DETAILS.isConnected() || CON_PUBLIC_DETAILS.mainSessionEpoch != epoch)
                && !CON_PUBLIC_DETAILS.isReconnectPending()) {
            DefaultConnection.exec.submit(() -> openSecondarySafely(CON_PUBLIC_DETAILS, CON_PUBLIC_DETAILS.isConnected()));
        }
    }

    void openSecondarySafely(DefaultConnection con) {
        openSecondarySafely(con, false);
    }

    void openSecondarySafely(DefaultConnection con, boolean forceReopen) {
        boolean isPermSecondary = (con == CON_PUBLIC_DETAILS || con.conType == 4);
        if (!isConnected() || isClosing.get()) return;
        if (!isPermSecondary && !isUserActive.get()) return;
        long currentEpoch = mainSessionEpoch.get();
        boolean staleEpoch = con.isConnected() && con.mainSessionEpoch != currentEpoch;
        if (con.isConnected() && !forceReopen && !staleEpoch) return;
        try {
            if (con.isConnected() && (forceReopen || staleEpoch)) {
                safeWarn(con.getClass().getSimpleName() + " appears out of sync with AutoPlug-Web ("
                        + (staleEpoch ? "stale session from previous MainConnection" : "AutoPlug-Web reports OFFLINE while local socket is open")
                        + "). Closing stale socket and reconnecting...", null);
            }
            con.isClosing.set(false);
            boolean opened = con.open();
            if (opened) {
                con.mainSessionEpoch = currentEpoch;
                con.reportedMissingByServer = false;
            }
            // Guard against fast user-inactive transition while secondary handshake was in flight
            if (!isConnected() || isClosing.get() || (!isPermSecondary && !isUserActive.get())) {
                con.close();
            }
        } catch (Exception e) {
            safeWarn("Failed opening " + con.getClass().getSimpleName() + ": " + e.getMessage(), null);
            if (!(e instanceof InvalidKeyException) && isConnected() && !isClosing.get()
                    && (isPermSecondary || isUserActive.get())) {
                con.scheduleReconnect();
            }
        }
    }

    public void closeTempCons() {
        for (DefaultConnection con : tempSecondaryConnections()) {
            try { con.close(); } catch (Exception ignored) {}
        }
    }
}