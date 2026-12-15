package com.osiris.autoplug.client.network.online;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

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
}
