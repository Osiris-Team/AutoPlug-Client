package com.osiris.autoplug.client.network.online;

import com.osiris.autoplug.client.network.online.connections.*;
import com.osiris.jlib.logger.AL;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.socket.SocketChannel;
import io.netty.handler.codec.ReplayingDecoder;
import io.netty.handler.timeout.IdleStateEvent;
import io.netty.handler.timeout.IdleStateHandler;
import org.jetbrains.annotations.Nullable;

import java.security.InvalidKeyException;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public class ConMain extends DefaultConnection {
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

    @Override
    protected void initConnectionPipeline(SocketChannel ch) {
        // Install heartbeat decoder BEFORE AuthHandler completes so early server pings are never dropped
        ch.pipeline().addLast(new IdleStateHandler(30, 0, 0, TimeUnit.SECONDS));
        ch.pipeline().addLast(new ReplayingDecoder<Void>() {
            @Override
            protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) {
                boolean active = in.readBoolean();
                isUserActive.set(active);
                checkConnectionStabilized();

                ByteBuf pong = ctx.alloc().buffer(1);
                pong.writeBoolean(true);
                ctx.writeAndFlush(pong);

                try {
                    if (active && !isUserActiveOld) {
                        AL.debug(ConMain.class, "Owner/Staff is online/active.");
                        lastSecondaryRecoveryMs = System.currentTimeMillis();
                        DefaultConnection.exec.submit(ConMain.this::ensureAllTempConsOpen);
                    } else if (active && (System.currentTimeMillis() - lastSecondaryRecoveryMs) >= 15000L) {
                        lastSecondaryRecoveryMs = System.currentTimeMillis();
                        DefaultConnection.exec.submit(ConMain.this::recoverDisconnectedTempCons);
                    } else if (!active && isUserActiveOld) {
                        AL.debug(ConMain.class, "Owner/Staff is offline/inactive.");
                        closeTempCons();
                    }
                    isUserActiveOld = active;
                } catch (Exception e) {
                    AL.warn(e);
                }
                checkpoint();
            }

            @Override
            public void userEventTriggered(ChannelHandlerContext ctx, Object evt) throws Exception {
                if (evt instanceof IdleStateEvent) {
                    AL.warn("Server connection timed out (no ping received). Assuming connection is dead.");
                    // Closing the context triggers DefaultConnection's guarded tail channelInactive() -> reconnect
                    ctx.close();
                } else {
                    super.userEventTriggered(ctx, evt);
                }
            }
        });
    }

    @Override
    public boolean open() {
        try {
            // Reset active-session state on every fresh/reconnected ConMain open so first active=true ping wakes sub-cons immediately
            isUserActiveOld = false;
            isUserActive.set(false);
            AL.info("Authenticating server...");
            super.open();
            AL.info("Authentication success!");
            CON_PUBLIC_DETAILS.open();
            ConServerSoftware.sendAsyncQuietly();
            isDone = true;
        } catch (Exception e) {
            isDone = true;
            AL.warn(e);
            if (e instanceof InvalidKeyException) return false;
            if (!isReconnectPending()) scheduleReconnect();
            return false;
        }
        return true;
    }

    @Override
    public void close() {
        closeTempCons();
        closePermCons();
    }

    public void closePermCons() {
        isUserActiveOld = false;
        isUserActive.set(false);
        super.close();
        try { if (CON_PUBLIC_DETAILS.isConnected()) CON_PUBLIC_DETAILS.close(); } catch (Exception ignored) {}
    }

    private void ensureAllTempConsOpen() {
        DefaultConnection[] cons = new DefaultConnection[]{
                CON_CONSOLE_RECEIVE, CON_CONSOLE_SEND,
                CON_SYSTEM_CONSOLE_RECEIVE, CON_SYSTEM_CONSOLE_SEND,
                CON_FILE_MANAGER, CON_PRIVATE_DETAILS
        };
        for (DefaultConnection con : cons) {
            DefaultConnection.exec.submit(() -> openSecondarySafely(con));
        }
    }

    private void recoverDisconnectedTempCons() {
        if (!isUserActive.get() || !isConnected()) return;
        DefaultConnection[] cons = new DefaultConnection[]{
                CON_CONSOLE_RECEIVE, CON_CONSOLE_SEND,
                CON_SYSTEM_CONSOLE_RECEIVE, CON_SYSTEM_CONSOLE_SEND,
                CON_FILE_MANAGER, CON_PRIVATE_DETAILS
        };
        for (DefaultConnection con : cons) {
            if (!con.isConnected() && !con.isReconnectPending()) {
                DefaultConnection.exec.submit(() -> openSecondarySafely(con));
            }
        }
    }

    private void openSecondarySafely(DefaultConnection con) {
        if (!isUserActive.get() || !isConnected() || isClosing.get()) return;
        if (con.isConnected()) return;
        try {
            con.isClosing.set(false);
            con.open();
            // Guard against fast user-inactive transition while secondary handshake was in flight
            if (!isUserActive.get() || !isConnected() || isClosing.get()) {
                con.close();
            }
        } catch (Exception e) {
            AL.warn("Failed opening " + con.getClass().getSimpleName() + ": " + e.getMessage());
            if (!(e instanceof InvalidKeyException) && isUserActive.get() && isConnected() && !isClosing.get()) {
                con.scheduleReconnect();
            }
        }
    }

    public void closeTempCons() {
        try { if (CON_CONSOLE_RECEIVE.isConnected()) CON_CONSOLE_RECEIVE.close(); } catch (Exception ignored) {}
        try { if (CON_CONSOLE_SEND.isConnected()) CON_CONSOLE_SEND.close(); } catch (Exception ignored) {}
        try { if (CON_PRIVATE_DETAILS.isConnected()) CON_PRIVATE_DETAILS.close(); } catch (Exception ignored) {}
        try { if (CON_FILE_MANAGER.isConnected()) CON_FILE_MANAGER.close(); } catch (Exception ignored) {}
        try { if (CON_SYSTEM_CONSOLE_RECEIVE.isConnected()) CON_SYSTEM_CONSOLE_RECEIVE.close(); } catch (Exception ignored) {}
        try { if (CON_SYSTEM_CONSOLE_SEND.isConnected()) CON_SYSTEM_CONSOLE_SEND.close(); } catch (Exception ignored) {}
    }
}