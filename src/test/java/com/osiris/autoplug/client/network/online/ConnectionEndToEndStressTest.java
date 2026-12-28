package com.osiris.autoplug.client.network.online;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.channel.*;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.ByteToMessageDecoder;
import io.netty.handler.codec.ReplayingDecoder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Real loopback TCP integration tests exercising {@link DefaultConnection} against a real Netty
 * {@link ServerBootstrap} on an ephemeral localhost port. Verifies handshake wire order, throttle backoff
 * without reconnect storms, EventLoop deadlock immunity, stale-channel isolation, mid-session auto-reconnect,
 * and concurrent parallel secondary connections.
 */
class ConnectionEndToEndStressTest {

    private EventLoopGroup bossGroup;
    private EventLoopGroup workerGroup;
    private Channel serverChannel;
    private int serverPort;

    private volatile ServerBehavior behavior = (ch, key, conType) -> {
        ByteBuf ack = ch.alloc().buffer(1);
        ack.writeByte(0);
        ch.writeAndFlush(ack);
    };
    private final AtomicInteger punishmentRemaining = new AtomicInteger(0);
    private volatile int punishmentMs = 0;

    @FunctionalInterface
    interface ServerBehavior {
        void onAuthed(Channel ch, String serverKey, byte conType);
    }

    @BeforeEach
    void startLoopbackServer() throws Exception {
        bossGroup = new NioEventLoopGroup(1);
        workerGroup = new NioEventLoopGroup(2);
        punishmentRemaining.set(0);
        punishmentMs = 0;

        ServerBootstrap sb = new ServerBootstrap()
                .group(bossGroup, workerGroup)
                .channel(NioServerSocketChannel.class)
                .childOption(ChannelOption.TCP_NODELAY, true)
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel ch) {
                        ch.pipeline().addLast(new ByteToMessageDecoder() {
                            @Override
                            public void channelActive(ChannelHandlerContext ctx) throws Exception {
                                int p = punishmentRemaining.getAndDecrement() > 0 ? punishmentMs : 0;
                                ByteBuf b = ctx.alloc().buffer(4);
                                b.writeInt(p);
                                ctx.writeAndFlush(b);
                                if (p > 0) {
                                    ctx.close();
                                }
                                super.channelActive(ctx);
                            }

                            @Override
                            protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) {
                                if (in.readableBytes() < 2) return;
                                in.markReaderIndex();
                                int len = in.readUnsignedShort();
                                if (in.readableBytes() < len + 1) {
                                    in.resetReaderIndex();
                                    return;
                                }
                                in.resetReaderIndex();
                                String key = NettyUtils.readUTF(in);
                                byte conType = in.readByte();
                                ctx.pipeline().remove(this);
                                behavior.onAuthed(ctx.channel(), key, conType);
                            }
                        });
                    }
                });

        serverChannel = sb.bind("127.0.0.1", 0).sync().channel();
        serverPort = ((InetSocketAddress) serverChannel.localAddress()).getPort();
    }

    @AfterEach
    void stopLoopbackServer() {
        if (serverChannel != null) serverChannel.close().syncUninterruptibly();
        if (bossGroup != null) bossGroup.shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
        if (workerGroup != null) workerGroup.shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
    }

    private TestTcpConnection newClient(byte conType, String key) {
        return new TestTcpConnection(conType, key, serverPort);
    }

    private static class TestTcpConnection extends DefaultConnection {
        private final String key;
        private final int port;
        final AtomicInteger reconnectScheduleCount = new AtomicInteger();
        final CountDownLatch pingReceived = new CountDownLatch(1);
        final AtomicBoolean lastPingValue = new AtomicBoolean(false);
        volatile boolean installHeartbeatDecoder = false;

        TestTcpConnection(byte conType, String key, int port) {
            super(conType);
            this.key = key;
            this.port = port;
            this.isReconnectAllowed = true;
            this.isReconnectAllowedWhenUserIsOffline = true;
            this.preReconnectGraceMs = 50L;
            this.initalReconnectDelay = 50;
        }

        @Override
        protected EndpointConfig loadEndpointConfig() {
            return new EndpointConfig(key, "127.0.0.1", port, false);
        }

        @Override
        protected void initConnectionPipeline(SocketChannel ch) {
            if (!installHeartbeatDecoder) return;
            ch.pipeline().addLast(new ReplayingDecoder<Void>() {
                @Override
                protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) {
                    boolean active = in.readBoolean();
                    lastPingValue.set(active);
                    ByteBuf pong = ctx.alloc().buffer(1);
                    pong.writeBoolean(true);
                    ctx.writeAndFlush(pong);
                    pingReceived.countDown();
                    checkpoint();
                }
            });
        }

        @Override
        public synchronized void scheduleReconnect() {
            reconnectScheduleCount.incrementAndGet();
            super.scheduleReconnect();
        }
    }

    @Test
    void realTcpAuthAndImmediateHeartbeatRoundTripZeroDroppedBytes() throws Exception {
        CountDownLatch pongReceived = new CountDownLatch(1);
        behavior = (ch, key, conType) -> {
            assertEquals("valid-key", key);
            assertEquals((byte) 0, conType);
            ch.pipeline().addLast(new SimpleChannelInboundHandler<ByteBuf>() {
                @Override
                protected void channelRead0(ChannelHandlerContext ctx, ByteBuf msg) {
                    if (msg.readableBytes() >= 1 && msg.readBoolean()) {
                        pongReceived.countDown();
                    }
                }
            });
            // Write ack=0 followed IMMEDIATELY by heartbeat=true (exact race that used to drop first ping!)
            ByteBuf frame = ch.alloc().buffer(2);
            frame.writeByte(0);
            frame.writeBoolean(true);
            ch.writeAndFlush(frame);
        };

        TestTcpConnection client = newClient((byte) 0, "valid-key");
        client.installHeartbeatDecoder = true;
        try {
            assertTrue(client.open());
            assertTrue(client.pingReceived.await(3, TimeUnit.SECONDS), "Client must receive immediate heartbeat");
            assertTrue(client.lastPingValue.get());
            assertTrue(pongReceived.await(3, TimeUnit.SECONDS), "Server must receive pong reply");
            assertEquals(0, client.reconnectScheduleCount.get());
        } finally {
            client.close();
        }
    }

    @Test
    void throttleBackoffRetriesCleanlyWithZeroCompetingReconnectThreads() throws Exception {
        punishmentRemaining.set(2);
        punishmentMs = 250; // 250ms throttle x 2 -> 3rd succeeds

        AtomicInteger authedAttempts = new AtomicInteger();
        behavior = (ch, key, conType) -> {
            authedAttempts.incrementAndGet();
            ByteBuf ack = ch.alloc().buffer(1);
            ack.writeByte(0);
            ch.writeAndFlush(ack);
        };

        TestTcpConnection client = newClient((byte) 2, "secret");
        try {
            assertTrue(client.open(), "Connection must succeed after throttle backoff retries");
            assertEquals(1, authedAttempts.get());
            assertEquals(0, client.reconnectScheduleCount.get(),
                    "Throttled channel closes MUST NOT trigger competing scheduleReconnect() threads");
            assertTrue(client.isConnected());
        } finally {
            client.close();
        }
    }

    @Test
    void invalidKeyRejectionDoesNotTriggerReconnectLoop() {
        behavior = (ch, key, conType) -> {
            ByteBuf err = ch.alloc().buffer(1);
            err.writeByte(1); // Invalid key
            ch.writeAndFlush(err).addListener(ChannelFutureListener.CLOSE);
        };

        TestTcpConnection client = newClient((byte) 0, "wrong-key");
        try {
            Exception ex = assertThrows(Exception.class, client::open);
            assertTrue(ex.getMessage().contains("No matching server key"));
            // Wait briefly for server close / channelInactive to fire on EventLoop
            Thread.sleep(150);
            assertEquals(0, client.reconnectScheduleCount.get(),
                    "Failed auth (errorCode=1) must NEVER spawn a background scheduleReconnect()");
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            fail("Interrupted");
        } finally {
            client.close();
        }
    }

    @Test
    void rapidReopenClosesOldChannelWithoutEventLoopDeadlockOrStaleKill() throws Exception {
        List<Channel> serverSideChannels = new CopyOnWriteArrayList<>();
        behavior = (ch, key, conType) -> {
            serverSideChannels.add(ch);
            ByteBuf ack = ch.alloc().buffer(1);
            ack.writeByte(0);
            ch.writeAndFlush(ack);
        };

        TestTcpConnection client = newClient((byte) 5, "key-reopen");
        try {
            // Rapidly re-open 5 times while previous channel is still active (previously risked EventLoop deadlock!)
            for (int i = 0; i < 5; i++) {
                assertTrue(client.open(), "Re-open #" + i + " must succeed without deadlock");
            }
            Channel latest = client.channel;
            assertNotNull(latest);
            assertTrue(latest.isActive());

            // Force-close all older server channels and verify the live newest channel stays active
            for (int i = 0; i < serverSideChannels.size() - 1; i++) {
                serverSideChannels.get(i).close().sync();
            }
            Thread.sleep(150);
            assertSame(latest, client.channel);
            assertTrue(client.isConnected(), "Stale channel close must never kill the active replacement channel");
            assertEquals(0, client.reconnectScheduleCount.get());
        } finally {
            client.close();
        }
    }

    @Test
    void midSessionServerDropReconnectsAutomaticallyOffEventLoop() throws Exception {
        AtomicInteger connects = new AtomicInteger();
        CountDownLatch reconnected = new CountDownLatch(2);
        List<Channel> accepted = new CopyOnWriteArrayList<>();

        behavior = (ch, key, conType) -> {
            accepted.add(ch);
            connects.incrementAndGet();
            ByteBuf ack = ch.alloc().buffer(1);
            ack.writeByte(0);
            ch.writeAndFlush(ack);
            reconnected.countDown();
        };

        TestTcpConnection client = newClient((byte) 0, "key-drop");
        try {
            assertTrue(client.open());
            assertEquals(1, connects.get());

            // Simulate sudden network / server drop mid-session
            accepted.get(0).close().sync();

            assertTrue(reconnected.await(5, TimeUnit.SECONDS),
                    "Client must automatically reconnect after mid-session drop");
            assertTrue(client.reconnectScheduleCount.get() >= 1);
            assertTrue(client.isConnected());
        } finally {
            client.close();
        }
    }

    @Test
    void sixParallelSecondaryConnectionsOpenAndCloseCleanlyUnderConcurrency() throws Exception {
        AtomicInteger authed = new AtomicInteger();
        behavior = (ch, key, conType) -> {
            authed.incrementAndGet();
            ByteBuf ack = ch.alloc().buffer(1);
            ack.writeByte(0);
            ch.writeAndFlush(ack);
        };

        byte[] types = new byte[]{1, 2, 5, 6, 7, 8};
        ExecutorService pool = Executors.newFixedThreadPool(types.length);
        List<TestTcpConnection> cons = new ArrayList<>();
        try {
            List<Future<Boolean>> futures = new ArrayList<>();
            for (byte t : types) {
                TestTcpConnection c = newClient(t, "parallel-key");
                cons.add(c);
                futures.add(pool.submit(c::open));
            }
            for (Future<Boolean> f : futures) {
                assertTrue(f.get(10, TimeUnit.SECONDS), "Every parallel secondary connection must open cleanly");
            }
            assertEquals(types.length, authed.get());
            for (TestTcpConnection c : cons) {
                assertTrue(c.isConnected());
                assertEquals(0, c.reconnectScheduleCount.get());
            }
        } finally {
            for (TestTcpConnection c : cons) c.close();
            pool.shutdownNow();
        }
    }
}
