package com.osiris.autoplug.client.network.online;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.channel.*;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.ByteToMessageDecoder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Full-stack real Netty loopback TCP stability integration tests for {@link ConMain} + all 7 secondary
 * connections against a stateful AutoPlug-Web mock server emitting real 1-byte {@code 0x80 | missingMask}
 * heartbeats. Reproduces and proves the fixes for:
 * <ol>
 *   <li>Orphaned silent secondary sockets surviving a {@code ConMain} reconnect</li>
 *   <li>Mid-session silent NAT/firewall eviction where local sockets remain {@code chActive} while Web reports OFFLINE</li>
 *   <li>Repeated {@code active=true/false} user-session churn &amp; {@code disabledInConfig} isolation</li>
 * </ol>
 */
class ConMainStabilityIntegrationTest {

    private static final byte[] ALL_SECONDARY_TYPES = new byte[]{1, 2, 6, 5, 7, 8, 4};
    private static final int[] ALL_BITS = new int[]{
            ConMain.MISSING_CONSOLE_USER_INPUT,
            ConMain.MISSING_CONSOLE_STREAM,
            ConMain.MISSING_PRIVATE_DETAILS,
            ConMain.MISSING_FILE_MANAGER,
            ConMain.MISSING_SYSTEM_CONSOLE,
            ConMain.MISSING_SYSTEM_USER_INPUT,
            ConMain.MISSING_PUBLIC_DETAILS
    };

    private EventLoopGroup bossGroup;
    private EventLoopGroup workerGroup;
    private Channel serverChannel;
    private int serverPort;

    private final AtomicBoolean userActive = new AtomicBoolean(true);
    private final AtomicReference<MockWebMainSession> activeSession = new AtomicReference<>();
    private final ConcurrentHashMap<Byte, AtomicInteger> serverConnectCounts = new ConcurrentHashMap<>();

    private static final class MockWebMainSession {
        final Channel mainChannel;
        final ConcurrentHashMap<Byte, Channel> secondaries = new ConcurrentHashMap<>();
        ScheduledFuture<?> heartbeatTask;

        MockWebMainSession(Channel mainChannel) {
            this.mainChannel = mainChannel;
        }

        int computeMissingMask() {
            int mask = 0;
            for (int i = 0; i < ALL_SECONDARY_TYPES.length; i++) {
                Channel c = secondaries.get(ALL_SECONDARY_TYPES[i]);
                if (c == null || !c.isActive()) {
                    mask |= ALL_BITS[i];
                }
            }
            return mask;
        }

        int onlineCount() {
            int n = (mainChannel != null && mainChannel.isActive()) ? 1 : 0;
            for (byte t : ALL_SECONDARY_TYPES) {
                Channel c = secondaries.get(t);
                if (c != null && c.isActive()) n++;
            }
            return n;
        }

        void attachSecondary(byte conType, Channel ch) {
            Channel prev = secondaries.put(conType, ch);
            if (prev != null && prev != ch && prev.isActive()) {
                prev.close();
            }
            ch.closeFuture().addListener(f -> secondaries.remove(conType, ch));
        }

        /** Simulates silent NAT eviction / half-open drop: server loses the slot WITHOUT sending FIN to client! */
        Channel dropReferenceSilentlyWithoutClosing(byte conType) {
            return secondaries.remove(conType);
        }

        void stopHeartbeat() {
            ScheduledFuture<?> t = heartbeatTask;
            if (t != null) t.cancel(false);
        }
    }

    @BeforeEach
    void startStatefulMockWebServer() throws Exception {
        bossGroup = new NioEventLoopGroup(1);
        workerGroup = new NioEventLoopGroup(2);
        userActive.set(true);
        activeSession.set(null);
        serverConnectCounts.clear();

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
                                ByteBuf punish = ctx.alloc().buffer(4);
                                punish.writeInt(0);
                                ctx.writeAndFlush(punish);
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
                                NettyUtils.readUTF(in);
                                byte conType = in.readByte();
                                ctx.pipeline().remove(this);
                                onAuthenticated(ctx.channel(), conType);
                            }
                        });
                    }
                });

        serverChannel = sb.bind("127.0.0.1", 0).sync().channel();
        serverPort = ((InetSocketAddress) serverChannel.localAddress()).getPort();
    }

    private void onAuthenticated(Channel ch, byte conType) {
        serverConnectCounts.computeIfAbsent(conType, k -> new AtomicInteger()).incrementAndGet();
        if (conType == 0) {
            MockWebMainSession session = new MockWebMainSession(ch);
            MockWebMainSession prev = activeSession.getAndSet(session);
            if (prev != null) {
                prev.stopHeartbeat();
                if (prev.mainChannel.isActive()) prev.mainChannel.close();
            }
            ch.pipeline().addLast(new SimpleChannelInboundHandler<ByteBuf>() {
                @Override
                protected void channelRead0(ChannelHandlerContext ctx, ByteBuf msg) {
                    msg.skipBytes(msg.readableBytes());
                }
            });
            ByteBuf ack = ch.alloc().buffer(1);
            ack.writeByte(0);
            ch.writeAndFlush(ack).addListener(f -> {
                if (f.isSuccess()) {
                    session.heartbeatTask = ch.eventLoop().scheduleAtFixedRate(() -> {
                        if (!ch.isActive()) {
                            session.stopHeartbeat();
                            return;
                        }
                        byte hb = userActive.get()
                                ? (byte) (ConMain.HEARTBEAT_BITMASK_FLAG | session.computeMissingMask())
                                : (byte) 0;
                        ByteBuf buf = ch.alloc().buffer(1);
                        buf.writeByte(hb);
                        ch.writeAndFlush(buf).addListener(ChannelFutureListener.CLOSE_ON_FAILURE);
                    }, 20, 60, TimeUnit.MILLISECONDS);
                }
            });
            ch.closeFuture().addListener(f -> session.stopHeartbeat());
            return;
        }

        MockWebMainSession session = activeSession.get();
        if (session == null || !session.mainChannel.isActive()) {
            ByteBuf err = ch.alloc().buffer(1);
            err.writeByte(3);
            ch.writeAndFlush(err).addListener(ChannelFutureListener.CLOSE);
            return;
        }
        session.attachSecondary(conType, ch);
        ByteBuf ack = ch.alloc().buffer(1);
        ack.writeByte(0);
        ch.writeAndFlush(ack);
    }

    @AfterEach
    void stopServer() {
        MockWebMainSession s = activeSession.getAndSet(null);
        if (s != null) {
            s.stopHeartbeat();
            if (s.mainChannel.isActive()) s.mainChannel.close().syncUninterruptibly();
            for (Channel c : s.secondaries.values()) {
                if (c.isActive()) c.close().syncUninterruptibly();
            }
        }
        if (serverChannel != null) serverChannel.close().syncUninterruptibly();
        if (bossGroup != null) bossGroup.shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
        if (workerGroup != null) workerGroup.shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
    }

    private static final class LoopbackSecondary extends DefaultConnection {
        private final int port;

        LoopbackSecondary(byte conType, int port) {
            super(conType);
            this.port = port;
            this.preReconnectGraceMs = 30L;
            this.initalReconnectDelay = 30;
            this.additionalReconnectDelay = 50;
            this.maxReconnectDelay = 150;
        }

        @Override
        protected EndpointConfig loadEndpointConfig() {
            return new EndpointConfig("stab-key", "127.0.0.1", port, false);
        }

        @Override
        public synchronized boolean open() throws Exception {
            if (disabledInConfig) return false;
            return super.open();
        }
    }

    private final class LoopbackConMain extends ConMain {
        final LoopbackSecondary c1 = new LoopbackSecondary((byte) 1, serverPort);
        final LoopbackSecondary c2 = new LoopbackSecondary((byte) 2, serverPort);
        final LoopbackSecondary c6 = new LoopbackSecondary((byte) 6, serverPort);
        final LoopbackSecondary c5 = new LoopbackSecondary((byte) 5, serverPort);
        final LoopbackSecondary c7 = new LoopbackSecondary((byte) 7, serverPort);
        final LoopbackSecondary c8 = new LoopbackSecondary((byte) 8, serverPort);
        final LoopbackSecondary c4 = new LoopbackSecondary((byte) 4, serverPort);

        LoopbackConMain() {
            this.preReconnectGraceMs = 30L;
            this.initalReconnectDelay = 30;
            this.additionalReconnectDelay = 50;
            this.maxReconnectDelay = 150;
            this.serverMissingConsecutiveThreshold = 2;
            this.staleReopenAuthGraceMs = 150L;
            this.forcedResyncCooldownMs = 250L;
            this.periodicRecoveryIntervalMs = 500L;
            for (LoopbackSecondary s : new LoopbackSecondary[]{c1, c2, c6, c5, c7, c8, c4}) {
                s.conMain = this;
            }
            c4.isReconnectAllowedWhenUserIsOffline = true;
        }

        @Override
        protected EndpointConfig loadEndpointConfig() {
            return new EndpointConfig("stab-key", "127.0.0.1", serverPort, false);
        }

        @Override
        DefaultConnection[] trackedSecondaryConnections() {
            return new DefaultConnection[]{c1, c2, c6, c5, c7, c8, c4};
        }

        @Override
        DefaultConnection[] tempSecondaryConnections() {
            return new DefaultConnection[]{c1, c2, c6, c5, c7, c8};
        }

        @Override
        void openPermanentSecondary(long epoch) {
            if (!c4.disabledInConfig) {
                try {
                    c4.isClosing.set(false);
                    if (c4.open()) {
                        c4.mainSessionEpoch = epoch;
                    }
                } catch (Exception ignored) {}
            }
        }

        @Override
        public void closePermCons() {
            super.closePermCons();
            try { c4.close(); } catch (Exception ignored) {}
        }
    }

    @FunctionalInterface
    private interface Condition {
        boolean check() throws Exception;
    }

    private static void awaitUntil(long timeoutMs, Condition cond, String msg) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (cond.check()) return;
            Thread.sleep(25);
        }
        fail(msg);
    }

    @Test
    void conMainReconnectWithOrphanedSilentSocketsTearsDownStaleChannelsAndRestoresAllEightOnline() throws Exception {
        LoopbackConMain main = new LoopbackConMain();
        List<Channel> orphanedServerChannels = new ArrayList<>();
        try {
            assertTrue(main.open());
            awaitUntil(5000, () -> activeSession.get() != null && activeSession.get().onlineCount() == 8,
                    "Initial bring-up must reach 8/8 ONLINE on server");
            awaitUntil(3000, () -> main.lastServerMissingMask == 0, "Initial missingMask must reach 0");

            MockWebMainSession firstSession = activeSession.get();
            Channel oldC1 = main.c1.channel;
            Channel oldC5 = main.c5.channel;
            Channel oldC7 = main.c7.channel;
            Channel oldC8 = main.c8.channel;

            // Reproduce the exact bug: server drops ONLY MainConnection while the 4 silent secondary sockets
            // remain physically open (no FIN delivered to client, like NAT flap / lost FIN during reconnect)!
            for (byte t : new byte[]{1, 5, 7, 8}) {
                Channel orphan = firstSession.dropReferenceSilentlyWithoutClosing(t);
                if (orphan != null) orphanedServerChannels.add(orphan);
            }
            firstSession.mainChannel.close().sync();

            // ConMain must automatically reconnect to a NEW MockWebMainSession, tear down all orphaned secondary sockets,
            // and bring ALL 8 connections back ONLINE (including all 4 silent ones)!
            awaitUntil(8000, () -> activeSession.get() != null
                            && activeSession.get() != firstSession
                            && activeSession.get().onlineCount() == 8
                            && main.lastServerMissingMask == 0,
                    "After ConMain reconnect with orphaned silent sockets, ALL 8 connections must converge back to ONLINE! "
                            + "serverOnline=" + (activeSession.get() != null ? activeSession.get().onlineCount() : -1)
                            + " mask=0x" + Integer.toHexString(main.lastServerMissingMask));

            // Every single one of the 4 silent sockets MUST have been replaced by a fresh channel on the new epoch!
            long newEpoch = main.getMainSessionEpoch();
            assertNotSame(oldC1, main.c1.channel);
            assertNotSame(oldC5, main.c5.channel);
            assertNotSame(oldC7, main.c7.channel);
            assertNotSame(oldC8, main.c8.channel);
            assertFalse(oldC1.isActive());
            assertFalse(oldC5.isActive());
            assertFalse(oldC7.isActive());
            assertFalse(oldC8.isActive());
            for (DefaultConnection s : main.trackedSecondaryConnections()) {
                assertTrue(s.isConnected(), s.getClass().getSimpleName() + " must be connected");
                assertFalse(s.reportedMissingByServer, s.getClass().getSimpleName() + " must NOT show SERVER_REPORTS_OFFLINE");
                assertEquals(newEpoch, s.mainSessionEpoch, "All secondary sockets must match the new MainConnection epoch");
            }
        } finally {
            main.close();
            for (Channel ch : orphanedServerChannels) {
                if (ch.isActive()) ch.close().syncUninterruptibly();
            }
        }
    }

    @Test
    void midSessionSilentNatEvictionOfFourIdleSocketsSelfHealsAutomaticallyWithoutTouchingHealthyChannels() throws Exception {
        LoopbackConMain main = new LoopbackConMain();
        List<Channel> zombieServerChannels = new ArrayList<>();
        try {
            assertTrue(main.open());
            awaitUntil(5000, () -> activeSession.get() != null && activeSession.get().onlineCount() == 8,
                    "Initial bring-up must reach 8/8 ONLINE");
            awaitUntil(3000, () -> main.lastServerMissingMask == 0, "Initial missingMask must reach 0");

            // Wait past staleReopenAuthGraceMs (150ms) so connections are settled
            Thread.sleep(220);
            int c2Before = serverConnectCounts.get((byte) 2).get();
            int c4Before = serverConnectCounts.get((byte) 4).get();
            int c6Before = serverConnectCounts.get((byte) 6).get();

            Channel zombie1 = main.c1.channel;
            Channel zombie5 = main.c5.channel;
            Channel zombie7 = main.c7.channel;
            Channel zombie8 = main.c8.channel;

            // Simulate carrier NAT silently dropping the 4 idle sockets on server side while client STILL sees chActive!
            MockWebMainSession session = activeSession.get();
            for (byte t : new byte[]{1, 5, 7, 8}) {
                Channel z = session.dropReferenceSilentlyWithoutClosing(t);
                assertNotNull(z);
                zombieServerChannels.add(z);
            }
            assertEquals(4, session.onlineCount(), "Server must see exactly 4/8 online (user's exact symptom)");
            // Local client sockets are STILL physically active before heartbeat reconciliation kicks in!
            assertTrue(zombie1.isActive() && zombie5.isActive() && zombie7.isActive() && zombie8.isActive());

            // Heartbeat bitmask MUST automatically detect all 4 half-open zombies and heal back to 8/8 ONLINE!
            awaitUntil(6000, () -> session.onlineCount() == 8 && main.lastServerMissingMask == 0,
                    "ConMain heartbeat bitmask reconciliation must self-heal all 4 silent half-open sockets back to 8/8 ONLINE! "
                            + "online=" + session.onlineCount() + " mask=0x" + Integer.toHexString(main.lastServerMissingMask));

            // All 4 zombie channels replaced & closed; the 3 healthy chatty connections untouched!
            assertNotSame(zombie1, main.c1.channel);
            assertNotSame(zombie5, main.c5.channel);
            assertNotSame(zombie7, main.c7.channel);
            assertNotSame(zombie8, main.c8.channel);
            assertFalse(zombie1.isActive());
            assertFalse(zombie5.isActive());
            assertFalse(zombie7.isActive());
            assertFalse(zombie8.isActive());

            assertEquals(c2Before, serverConnectCounts.get((byte) 2).get(), "Healthy ConAutoPlugConsoleSend must not be disturbed");
            assertEquals(c4Before, serverConnectCounts.get((byte) 4).get(), "Healthy ConSendPublicDetails must not be disturbed");
            assertEquals(c6Before, serverConnectCounts.get((byte) 6).get(), "Healthy ConSendPrivateDetails must not be disturbed");
        } finally {
            main.close();
            for (Channel ch : zombieServerChannels) {
                if (ch.isActive()) ch.close().syncUninterruptibly();
            }
        }
    }

    @Test
    void repeatedUserActiveChurnCyclesAndDisabledConfigIsolationStayStableWithZeroLeaks() throws Exception {
        LoopbackConMain main = new LoopbackConMain();
        // Disable System Console connections via config flag -> must NEVER reconnect or thrash
        main.c7.disabledInConfig = true;
        main.c8.disabledInConfig = true;

        try {
            assertTrue(main.open());

            for (int cycle = 1; cycle <= 5; cycle++) {
                final int cNum = cycle;
                userActive.set(true);
                // Main + 5 enabled secondaries (1, 2, 4, 5, 6) = 6 online; disabled 7 & 8 must stay at 0 connects
                awaitUntil(5000, () -> activeSession.get() != null
                                && activeSession.get().onlineCount() == 6
                                && main.c1.isConnected() && main.c2.isConnected()
                                && main.c4.isConnected() && main.c5.isConnected() && main.c6.isConnected(),
                        "Cycle " + cNum + " active=true must bring all 6 enabled connections online");

                // Flip user offline -> all temp connections close off EventLoop, permanent c4 stays ONLINE!
                userActive.set(false);
                awaitUntil(5000, () -> !main.isUserActive.get()
                                && !main.c1.isConnected() && !main.c2.isConnected()
                                && !main.c5.isConnected() && !main.c6.isConnected()
                                && main.c4.isConnected() && main.isConnected(),
                        "Cycle " + cNum + " active=false must close all temp secondaries while keeping Main + PublicDetails alive");
            }

            assertNull(serverConnectCounts.get((byte) 7), "Disabled conType 7 must have 0 connection attempts across all cycles");
            assertNull(serverConnectCounts.get((byte) 8), "Disabled conType 8 must have 0 connection attempts across all cycles");

            // Final clean shutdown leaves zero active channels and zero pending reconnect threads
            main.close();
            awaitUntil(3000, () -> !main.isConnected()
                            && !main.c4.isConnected()
                            && !main.isReconnectPending(),
                    "Clean close() must shut down all channels and leave no pending reconnect threads");
            for (DefaultConnection s : main.trackedSecondaryConnections()) {
                assertFalse(s.isConnected());
                assertFalse(s.isReconnectPending());
            }
        } finally {
            main.close();
        }
    }
}
