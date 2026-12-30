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

    @Test
    void duplicateKeyCompetingClientsDetectedAndBackedOffThenClearedOnStabilization() throws Exception {
        // Reproduces exact AutoPlug-Web ClientAuthenticator behavior:
        // a new CON_TYPE=0 connection with the same key kicks/closes the previously active channel.
        java.util.concurrent.atomic.AtomicReference<Channel> activeMain = new java.util.concurrent.atomic.AtomicReference<>();
        behavior = (ch, key, conType) -> {
            Channel previous = activeMain.getAndSet(ch);
            if (previous != null && previous != ch && previous.isActive()) {
                previous.close();
            }
            ByteBuf ack = ch.alloc().buffer(1);
            ack.writeByte(0);
            ch.writeAndFlush(ack);
        };

        TestTcpConnection clientA = newClient((byte) 0, "shared-key");
        TestTcpConnection clientB = newClient((byte) 0, "shared-key");
        for (TestTcpConnection c : new TestTcpConnection[]{clientA, clientB}) {
            c.enableDuplicateConflictBackoff = true;
            c.preReconnectGraceMs = 25L;
            c.initalReconnectDelay = 30;
            c.additionalReconnectDelay = 350;
            c.maxReconnectDelay = 700;
            c.duplicateConflictJitterMaxMs = 40;
            c.rapidDisconnectConflictThreshold = 3;
            c.stableConnectionThresholdMs = 950L; // > maxReconnectDelay + grace + jitter
        }

        try {
            assertTrue(clientA.open());
            Thread.sleep(60);
            assertTrue(clientB.open()); // Kicks clientA, starting the tug-of-war!

            // Wait up to 8s for conflict detection to trigger and escalate backoff
            long deadline = System.currentTimeMillis() + 8000L;
            while (System.currentTimeMillis() < deadline
                    && (!clientA.isDuplicateClientSuspected() || !clientB.isDuplicateClientSuspected())) {
                Thread.sleep(50);
            }

            assertTrue(clientA.isDuplicateClientSuspected(),
                    "Client A must detect duplicate-key kick loop (streak=" + clientA.getConsecutiveShortLivedDisconnects() + ")");
            assertTrue(clientB.isDuplicateClientSuspected(),
                    "Client B must also detect duplicate-key kick loop (streak=" + clientB.getConsecutiveShortLivedDisconnects() + ")");
            assertTrue(clientA.currentReconnectDelay >= clientA.additionalReconnectDelay,
                    "Client A must escalate reconnect delay out of fast ping-pong loop");

            // Now user closes duplicate Client B -> Client A must reconnect and automatically clear conflict once stable
            clientB.close();

            long stabilizeDeadline = System.currentTimeMillis() + 8000L;
            while (System.currentTimeMillis() < stabilizeDeadline
                    && (!clientA.isConnected() || clientA.isDuplicateClientSuspected())) {
                Thread.sleep(60);
            }

            assertTrue(clientA.isConnected(), "Surviving Client A must stay connected after duplicate closes");
            assertFalse(clientA.isDuplicateClientSuspected(),
                    "Conflict flag must clear automatically once surviving client stays stable");
            assertEquals(0, clientA.getConsecutiveShortLivedDisconnects());
            assertEquals(clientA.initalReconnectDelay, clientA.currentReconnectDelay,
                    "Fast initial reconnect delay must be restored once connection stabilizes");
        } finally {
            clientA.close();
            clientB.close();
        }
    }

    @Test
    void singleTransientDropAfterConnectDoesNotFalsePositiveDuplicateConflict() throws Exception {
        List<Channel> accepted = new CopyOnWriteArrayList<>();
        CountDownLatch twoConnects = new CountDownLatch(2);
        behavior = (ch, key, conType) -> {
            accepted.add(ch);
            ByteBuf ack = ch.alloc().buffer(1);
            ack.writeByte(0);
            ch.writeAndFlush(ack);
            twoConnects.countDown();
        };

        TestTcpConnection client = newClient((byte) 0, "transient-key");
        client.enableDuplicateConflictBackoff = true;
        client.preReconnectGraceMs = 20L;
        client.initalReconnectDelay = 30;
        client.additionalReconnectDelay = 400;
        client.rapidDisconnectConflictThreshold = 3;
        client.stableConnectionThresholdMs = 500L;

        try {
            assertTrue(client.open());
            accepted.get(0).close().sync(); // Single transient drop right after connect

            assertTrue(twoConnects.await(3, TimeUnit.SECONDS), "Single drop must still reconnect fast");
            assertFalse(client.isDuplicateClientSuspected(), "A single drop must never trigger duplicate-client alarm");

            // Once it survives stableConnectionThresholdMs, streak resets to 0
            Thread.sleep(650L);
            assertEquals(0, client.getConsecutiveShortLivedDisconnects());
            assertFalse(client.isDuplicateClientSuspected());
        } finally {
            client.close();
        }
    }

    @Test
    void secondaryConnectionDoesNotTriggerDuplicateConflictBackoff() throws Exception {
        List<Channel> accepted = new CopyOnWriteArrayList<>();
        CountDownLatch fourConnects = new CountDownLatch(4);
        behavior = (ch, key, conType) -> {
            accepted.add(ch);
            ByteBuf ack = ch.alloc().buffer(1);
            ack.writeByte(0);
            ch.writeAndFlush(ack);
            fourConnects.countDown();
            if (accepted.size() < 4) {
                ch.eventLoop().schedule(() -> ch.close(), 30, TimeUnit.MILLISECONDS);
            }
        };

        TestTcpConnection secondary = newClient((byte) 2, "secondary-key");
        // enableDuplicateConflictBackoff defaults to false for secondary connections
        secondary.preReconnectGraceMs = 15L;
        secondary.initalReconnectDelay = 20;
        secondary.additionalReconnectDelay = 500;
        secondary.rapidDisconnectConflictThreshold = 3;
        secondary.stableConnectionThresholdMs = 5000L;

        try {
            assertTrue(secondary.open());
            assertTrue(fourConnects.await(5, TimeUnit.SECONDS));
            assertFalse(secondary.isDuplicateClientSuspected(),
                    "Secondary connections must never falsely trigger duplicate-client conflict backoff");
        } finally {
            secondary.close();
        }
    }

    @Test
    void serverErrorCode2RetriesOnceForZombieRecoveryThenSucceedsCleanly() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        behavior = (ch, key, conType) -> {
            int attempt = attempts.incrementAndGet();
            ByteBuf resp = ch.alloc().buffer(1);
            if (attempt == 1) {
                // First attempt sees stale half-open zombie -> server returns Error Code 2
                resp.writeByte(2);
                ch.writeAndFlush(resp).addListener(ChannelFutureListener.CLOSE);
            } else {
                // Zombie timed out during grace wait -> second attempt succeeds with 0
                resp.writeByte(0);
                ch.writeAndFlush(resp);
            }
        };

        TestTcpConnection client = newClient((byte) 0, "zombie-recovery-key");
        client.enableDuplicateConflictBackoff = true;
        client.duplicateKeyRetryWaitMs = 120L;
        try {
            assertTrue(client.open(), "open() must retry once on errorCode=2 and succeed once zombie clears");
            assertEquals(2, attempts.get(), "Expected exactly 1 initial attempt + 1 built-in zombie-recovery retry");
            assertTrue(client.isConnected());
            assertFalse(client.isDuplicateClientSuspected(),
                    "Successful recovery after transient errorCode=2 must not leave conflict flag set");
            assertEquals(client.initalReconnectDelay, client.currentReconnectDelay);
        } finally {
            client.close();
        }
    }

    @Test
    void persistentServerErrorCode2MarksConflictBacksOffAndClearsOnceOtherClientDisconnects() throws Exception {
        AtomicBoolean otherClientAlive = new AtomicBoolean(true);
        AtomicInteger attempts = new AtomicInteger();
        behavior = (ch, key, conType) -> {
            attempts.incrementAndGet();
            ByteBuf resp = ch.alloc().buffer(1);
            if (otherClientAlive.get()) {
                resp.writeByte(2);
                ch.writeAndFlush(resp).addListener(ChannelFutureListener.CLOSE);
            } else {
                resp.writeByte(0);
                ch.writeAndFlush(resp);
            }
        };

        TestTcpConnection client = newClient((byte) 0, "live-dup-key");
        client.enableDuplicateConflictBackoff = true;
        client.duplicateKeyRetryWaitMs = 120L;
        client.initalReconnectDelay = 30;
        client.additionalReconnectDelay = 500;
        client.maxReconnectDelay = 1000;

        // Spawn a real dummy JVM whose command line contains "AutoPlug-Client" so the errorCode=2 process check
        // is verified end-to-end regardless of workspace directory name or Surefire manifest classpath!
        String javaBin = java.nio.file.Paths.get(System.getProperty("java.home"), "bin",
                System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win") ? "java.exe" : "java").toString();
        Process dummyOtherAutoPlug = new ProcessBuilder(
                javaBin, "-Dautoplug.simulated=AutoPlug-Client.jar",
                "-cp", System.getProperty("java.class.path"),
                "com.osiris.autoplug.client.SingleInstanceIntegrationTest",
                "dummy-autoplug", "."
        ).redirectErrorStream(true).start();

        try {
            // Wait briefly for dummy process to start up so OS process table sees its command line
            try (java.io.BufferedReader br = new java.io.BufferedReader(
                    new java.io.InputStreamReader(dummyOtherAutoPlug.getInputStream(), java.nio.charset.StandardCharsets.UTF_8))) {
                br.readLine();
            }

            // 1. Initial open(): tries twice (1 + 1 grace retry), still gets 2 -> throws clear error & backs off
            Exception ex1 = assertThrows(Exception.class, client::open);
            assertTrue(ex1.getMessage().contains("errorCode=2"), "Exception must cite errorCode=2: " + ex1.getMessage());
            assertTrue(ex1.getMessage().contains("server.key"), "Exception must point to server.key: " + ex1.getMessage());
            assertTrue(ex1.getMessage().contains("Running processes (")
                            && ex1.getMessage().contains("pid: " + dummyOtherAutoPlug.pid())
                            && ex1.getMessage().contains("unique server-key"),
                    "errorCode=2 message must include live AutoPlug process listing with real PID "
                            + dummyOtherAutoPlug.pid() + ": " + ex1.getMessage());
            assertEquals(2, attempts.get());
            assertTrue(client.isDuplicateClientSuspected(), "Persistent errorCode=2 must mark duplicateClientSuspected");
            assertTrue(client.currentReconnectDelay >= client.additionalReconnectDelay,
                    "Persistent errorCode=2 must escalate reconnect backoff delay");
            assertFalse(client.isConnected(), "Rejected channel must be closed");

            // 2. Subsequent retry while conflict is already suspected: fails fast (1 attempt, no extra grace sleep)
            int beforeSecond = attempts.get();
            Exception ex2 = assertThrows(Exception.class, client::open);
            assertTrue(ex2.getMessage().contains("errorCode=2"));
            assertEquals(beforeSecond + 1, attempts.get(),
                    "Subsequent retries during known conflict must not perform redundant inner retry sleeps");

            // 3. Other client stops -> next open() succeeds, clears conflict flag, and restores fast reconnect delay
            otherClientAlive.set(false);
            assertTrue(client.open(), "Client must connect cleanly once the duplicate client disconnects");
            assertTrue(client.isConnected());
            assertFalse(client.isDuplicateClientSuspected(),
                    "Conflict flag must clear immediately once server accepts connection with code 0");
            assertEquals(client.initalReconnectDelay, client.currentReconnectDelay,
                    "Initial fast reconnect delay must be restored on clean connect");
        } finally {
            client.close();
            if (dummyOtherAutoPlug.isAlive()) {
                dummyOtherAutoPlug.destroyForcibly();
                dummyOtherAutoPlug.waitFor(5, TimeUnit.SECONDS);
            }
        }
    }
}
