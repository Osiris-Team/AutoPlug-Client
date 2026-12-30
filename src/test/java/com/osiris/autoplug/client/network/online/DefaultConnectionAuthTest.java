package com.osiris.autoplug.client.network.online;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Regression test for the ConPluginsUpdateResult 60-second auth hang:
 * verifies AuthHandler fails authFuture immediately on channelInactive.
 */
class DefaultConnectionAuthTest {

    @Test
    void channelInactiveFailsAuthFutureImmediatelyInsteadOfHanging() {
        CompletableFuture<Byte> authFuture = new CompletableFuture<>();
        EmbeddedChannel ch = new EmbeddedChannel(new DefaultConnection.AuthHandler("test-key", (byte) 3, authFuture));

        // Server closes channel before completing authentication
        ch.close();

        assertTrue(authFuture.isDone(), "authFuture must complete immediately on channelInactive");
        assertTrue(authFuture.isCompletedExceptionally(), "authFuture must fail exceptionally on premature close");
        assertThrows(ExecutionException.class, () -> authFuture.get(1, TimeUnit.SECONDS));
    }

    @Test
    void normalAuthHandshakeCompletesWithZeroStatusAndRemovesHandler() throws Exception {
        CompletableFuture<Byte> authFuture = new CompletableFuture<>();
        EmbeddedChannel ch = new EmbeddedChannel(new DefaultConnection.AuthHandler("server-secret", (byte) 3, authFuture));

        // 1. Server sends punishment = 0 (4 bytes)
        ByteBuf punish = Unpooled.buffer(4);
        punish.writeInt(0);
        ch.writeInbound(punish);

        // Client writes key + conType
        ByteBuf sent = ch.readOutbound();
        assertNotNull(sent, "Client must send server key and connection type");
        sent.release();
        assertFalse(authFuture.isDone());

        // 2. Server sends auth-success byte 0
        ByteBuf ack = Unpooled.buffer(1);
        ack.writeByte(0);
        ch.writeInbound(ack);

        assertTrue(authFuture.isDone());
        assertEquals((byte) 0, authFuture.get(1, TimeUnit.SECONDS).byteValue());
        assertNull(ch.pipeline().get(DefaultConnection.AuthHandler.class),
                "AuthHandler must remove itself from pipeline after auth completes");

        ch.finishAndReleaseAll();
    }

    @Test
    void throttledPunishmentSetsHandlingThrottleBeforeChannelInactiveFires() {
        CompletableFuture<Byte> authFuture = new CompletableFuture<>();
        AtomicBoolean handlingThrottle = new AtomicBoolean(false);
        AtomicBoolean observedThrottledOnInactive = new AtomicBoolean(false);

        EmbeddedChannel ch = new EmbeddedChannel(
                new DefaultConnection.AuthHandler("test-key", (byte) 2, authFuture, handlingThrottle),
                new ChannelInboundHandlerAdapter() {
                    @Override
                    public void channelInactive(ChannelHandlerContext ctx) throws Exception {
                        observedThrottledOnInactive.set(handlingThrottle.get());
                        super.channelInactive(ctx);
                    }
                }
        );

        ByteBuf punish = Unpooled.buffer(4);
        punish.writeInt(2000);
        ch.writeInbound(punish);

        assertTrue(handlingThrottle.get(), "handlingThrottle must be true when punished");
        assertTrue(observedThrottledOnInactive.get(),
                "channelInactive must already observe handlingThrottle=true so no competing reconnect thread starts");
        assertTrue(authFuture.isCompletedExceptionally());
        ch.finishAndReleaseAll();
    }

    @Test
    void authSuccessForwardsTrailingEarlyHeartbeatByteToDownstreamHandler() throws Exception {
        CompletableFuture<Byte> authFuture = new CompletableFuture<>();
        AtomicBoolean receivedEarlyPing = new AtomicBoolean(false);
        AtomicBoolean pingValue = new AtomicBoolean(false);

        EmbeddedChannel ch = new EmbeddedChannel(
                new DefaultConnection.AuthHandler("server-secret", (byte) 0, authFuture),
                new ChannelInboundHandlerAdapter() {
                    @Override
                    public void channelRead(ChannelHandlerContext ctx, Object msg) {
                        ByteBuf buf = (ByteBuf) msg;
                        try {
                            if (buf.isReadable()) {
                                receivedEarlyPing.set(true);
                                pingValue.set(buf.readBoolean());
                            }
                        } finally {
                            buf.release();
                        }
                    }
                }
        );

        ByteBuf punish = Unpooled.buffer(4);
        punish.writeInt(0);
        ch.writeInbound(punish);
        ByteBuf sent = ch.readOutbound();
        if (sent != null) sent.release();

        // Server sends ack (0) AND immediate heartbeat boolean (true) coalesced in one TCP frame
        ByteBuf combined = Unpooled.buffer(2);
        combined.writeByte(0);
        combined.writeBoolean(true);
        ch.writeInbound(combined);

        assertEquals((byte) 0, authFuture.get(1, TimeUnit.SECONDS).byteValue());
        assertTrue(receivedEarlyPing.get(), "Downstream heartbeat decoder must receive early ping byte without dropping it");
        assertTrue(pingValue.get());
        ch.finishAndReleaseAll();
    }

    @Test
    void applyTcpKeepaliveTuningConfiguresRealNioSocketAndHandlesNull() throws Exception {
        assertEquals(0, DefaultConnection.applyTcpKeepaliveTuning(null));
        io.netty.channel.socket.nio.NioSocketChannel nioCh = new io.netty.channel.socket.nio.NioSocketChannel();
        try {
            int applied = DefaultConnection.applyTcpKeepaliveTuning(nioCh);
            assertTrue(applied >= 1, "Expected at least SO_KEEPALIVE to be applied, got " + applied);
            assertEquals(Boolean.TRUE, nioCh.config().getOption(io.netty.channel.ChannelOption.SO_KEEPALIVE));
        } finally {
            nioCh.unsafe().closeForcibly();
        }
    }
}
