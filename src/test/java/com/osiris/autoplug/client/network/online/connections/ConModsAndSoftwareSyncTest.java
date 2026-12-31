package com.osiris.autoplug.client.network.online.connections;

import com.osiris.autoplug.client.network.online.NettyUtils;
import com.osiris.autoplug.client.tasks.updater.mods.MinecraftMod;
import com.osiris.autoplug.client.tasks.updater.mods.SteamWorkshopMod;
import com.osiris.autoplug.client.tasks.updater.search.SearchResult;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;

class ConModsAndSoftwareSyncTest {

    @Test
    void serializeModsPayloadMatchesWireOrderIncludingSteamWorkshop() {
        MinecraftMod fabricMod = new MinecraftMod("mods/lithium.jar", "Lithium", "0.12.1", "jellysquid3", "gvQqBUqZ", null, null);
        fabricMod.githubRepoName = "CaffeineMC/lithium-fabric";
        fabricMod.githubAssetName = "lithium";
        SearchResult sr1 = new SearchResult(null, SearchResult.Type.UPDATE_AVAILABLE, "0.13.0",
                "https://cdn.modrinth.com/lithium.jar", ".jar", null, null, false);
        sr1.mod = fabricMod;

        SteamWorkshopMod steamMod = new SteamWorkshopMod(new File("mods/cf"), "CF", "1559212036", "1700000000");
        SearchResult sr2 = new SearchResult(null, SearchResult.Type.UP_TO_DATE, "1700000000", null, "steam", null, null, false);
        sr2.mod = steamMod;

        MinecraftMod excluded = new MinecraftMod("mods/local.jar", "CustomMod", "1.0", "owner", null, null, null);

        ByteBuf buf = Unpooled.buffer();
        try {
            ConModsUpdateResult.serializePayload(buf, Arrays.asList(sr1, sr2), Collections.singletonList(excluded));

            assertEquals(2, buf.readInt());

            // Mod 1: Modrinth + GitHub
            assertEquals("Lithium", NettyUtils.readUTF(buf));
            assertEquals("jellysquid3", NettyUtils.readUTF(buf));
            assertEquals("0.12.1", NettyUtils.readUTF(buf));
            assertEquals(SearchResult.Type.UPDATE_AVAILABLE.id, buf.readByte());
            assertEquals(".jar", NettyUtils.readUTF(buf));
            assertEquals("0.13.0", NettyUtils.readUTF(buf));
            assertEquals("https://cdn.modrinth.com/lithium.jar", NettyUtils.readUTF(buf));
            assertEquals("gvQqBUqZ", NettyUtils.readUTF(buf));
            assertEquals("null", NettyUtils.readUTF(buf)); // curseforgeId
            assertEquals("null", NettyUtils.readUTF(buf)); // steamWorkshopId
            assertEquals("CaffeineMC/lithium-fabric", NettyUtils.readUTF(buf));
            assertEquals("lithium", NettyUtils.readUTF(buf));
            assertEquals("null", NettyUtils.readUTF(buf));
            assertEquals("null", NettyUtils.readUTF(buf));

            // Mod 2: Steam Workshop
            assertEquals("CF", NettyUtils.readUTF(buf));
            assertEquals("SteamWorkshop", NettyUtils.readUTF(buf));
            assertEquals("1700000000", NettyUtils.readUTF(buf));
            assertEquals(SearchResult.Type.UP_TO_DATE.id, buf.readByte());
            assertEquals("steam", NettyUtils.readUTF(buf));
            assertEquals("1700000000", NettyUtils.readUTF(buf));
            assertEquals("null", NettyUtils.readUTF(buf));
            assertEquals("null", NettyUtils.readUTF(buf));
            assertEquals("null", NettyUtils.readUTF(buf));
            assertEquals("1559212036", NettyUtils.readUTF(buf)); // steamWorkshopId
            assertEquals("null", NettyUtils.readUTF(buf));
            assertEquals("null", NettyUtils.readUTF(buf));
            assertEquals("null", NettyUtils.readUTF(buf));
            assertEquals("null", NettyUtils.readUTF(buf));

            // Excluded
            assertEquals(1, buf.readInt());
            assertEquals("CustomMod", NettyUtils.readUTF(buf));
            assertEquals("owner", NettyUtils.readUTF(buf));
            assertEquals("1.0", NettyUtils.readUTF(buf));
            assertEquals(0, buf.readableBytes());
        } finally {
            buf.release();
        }
    }

    @Test
    void detectsMinecraftFabricAndSteamSoftwareAccurately(@TempDir Path tempDir) throws Exception {
        Files.createDirectories(tempDir.resolve(".fabric"));
        ConServerSoftware.ServerSoftwareInfo fabric = ConServerSoftware.detect(
                "fabric", true, "latest", "1.21.4", "MINECRAFT_SERVER",
                "java -jar fabric-server.jar", "1.21.4", tempDir.toFile());
        assertEquals("Fabric", fabric.software);
        assertEquals("1.21.4", fabric.version);
        assertEquals("Fabric", fabric.modLoader);

        ConServerSoftware.ServerSoftwareInfo steam = ConServerSoftware.detect(
                "258550", true, null, null, "OTHER",
                "./RustDedicated -batchmode", null, tempDir.toFile());
        assertEquals("Rust Dedicated", steam.software);

        ConServerSoftware.ServerSoftwareInfo node = ConServerSoftware.detect(
                "paper", false, null, null, "OTHER",
                "node server.js", null, new File(tempDir.toFile(), "empty-sub"));
        assertEquals("Node.js", node.software);
        assertEquals("", node.modLoader);
    }

    @Test
    void detectsMachineHostnameOsAndArchAcrossPlatforms(@TempDir Path tempDir) throws Exception {
        Path osRelease = tempDir.resolve("os-release");
        Files.write(osRelease, "NAME=\"Ubuntu\"\nPRETTY_NAME=\"Ubuntu 24.04.1 LTS\"\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Path etcHostname = tempDir.resolve("hostname");
        Files.write(etcHostname, "vps-eu-01\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));

        ConServerSoftware.MachineIdentity linux = ConServerSoftware.detectMachineIdentity(
                "", "localhost", "127.0.0.1", "Linux", "6.8.0", "amd64",
                etcHostname.toFile(), osRelease.toFile());
        assertEquals("vps-eu-01", linux.hostName);
        assertEquals("Ubuntu 24.04.1 LTS", linux.osName);
        assertEquals("x86_64", linux.osArch);

        ConServerSoftware.MachineIdentity win = ConServerSoftware.detectMachineIdentity(
                "GAMING-PC\r\n", "", "", "Windows 11", "10.0", "amd64",
                null, null);
        assertEquals("GAMING-PC", win.hostName);
        assertEquals("Windows 11", win.osName);
        assertEquals("x86_64", win.osArch);

        ConServerSoftware.MachineIdentity mac = ConServerSoftware.detectMachineIdentity(
                "", "MacBook-Pro", "", "Mac OS X", "15.2", "aarch64",
                null, null);
        assertEquals("MacBook-Pro", mac.hostName);
        assertEquals("macOS 15.2", mac.osName);
        assertEquals("arm64", mac.osArch);
    }

    @Test
    void serializesLegacyAndExtendedMachinePayloadBackwardsCompatibly() {
        // Legacy 3-field payload (no machine info -> no extension marker byte)
        ConServerSoftware.ServerSoftwareInfo legacy = new ConServerSoftware.ServerSoftwareInfo("Paper", "1.21.4", "");
        ByteBuf legacyBuf = Unpooled.buffer();
        try {
            ConServerSoftware.serializePayload(legacyBuf, legacy);
            assertEquals("Paper", NettyUtils.readUTF(legacyBuf));
            assertEquals("1.21.4", NettyUtils.readUTF(legacyBuf));
            assertEquals("", NettyUtils.readUTF(legacyBuf));
            assertEquals(0, legacyBuf.readableBytes());
        } finally {
            legacyBuf.release();
        }

        // Extended 6-field payload (3 base fields + 0x01 marker + hostName, osName, osArch)
        ConServerSoftware.ServerSoftwareInfo extended = new ConServerSoftware.ServerSoftwareInfo(
                "Paper", "1.21.4", "", "GAMING-PC", "Windows 11", "x86_64");
        ByteBuf extBuf = Unpooled.buffer();
        try {
            ConServerSoftware.serializePayload(extBuf, extended);
            assertEquals("Paper", NettyUtils.readUTF(extBuf));
            assertEquals("1.21.4", NettyUtils.readUTF(extBuf));
            assertEquals("", NettyUtils.readUTF(extBuf));
            assertEquals(ConServerSoftware.MACHINE_INFO_EXTENSION_MARKER, extBuf.readByte());
            assertEquals("GAMING-PC", NettyUtils.readUTF(extBuf));
            assertEquals("Windows 11", NettyUtils.readUTF(extBuf));
            assertEquals("x86_64", NettyUtils.readUTF(extBuf));
            assertEquals(0, extBuf.readableBytes());
        } finally {
            extBuf.release();
        }
    }

    @Test
    void realTcpLoopbackTransmitsExtendedPayloadToNewAndLegacyServers() throws Exception {
        io.netty.channel.EventLoopGroup boss = new io.netty.channel.nio.NioEventLoopGroup(1);
        io.netty.channel.EventLoopGroup worker = new io.netty.channel.nio.NioEventLoopGroup(1);
        io.netty.channel.Channel serverCh = null;
        try {
            final java.util.concurrent.atomic.AtomicBoolean legacyMode = new java.util.concurrent.atomic.AtomicBoolean(false);
            final java.util.concurrent.CountDownLatch modernReceived = new java.util.concurrent.CountDownLatch(1);
            final java.util.concurrent.CountDownLatch legacyReceived = new java.util.concurrent.CountDownLatch(1);
            final java.util.concurrent.atomic.AtomicReference<String[]> capturedModern = new java.util.concurrent.atomic.AtomicReference<>();
            final java.util.concurrent.atomic.AtomicReference<String[]> capturedLegacy = new java.util.concurrent.atomic.AtomicReference<>();

            io.netty.bootstrap.ServerBootstrap sb = new io.netty.bootstrap.ServerBootstrap();
            sb.group(boss, worker)
                    .channel(io.netty.channel.socket.nio.NioServerSocketChannel.class)
                    .childHandler(new io.netty.channel.ChannelInitializer<io.netty.channel.socket.SocketChannel>() {
                        @Override
                        protected void initChannel(io.netty.channel.socket.SocketChannel ch) {
                            ch.pipeline().addLast(new io.netty.handler.codec.ReplayingDecoder<Integer>(0) {
                                @Override
                                public void channelActive(io.netty.channel.ChannelHandlerContext ctx) throws Exception {
                                    ByteBuf punish = ctx.alloc().buffer(4);
                                    punish.writeInt(0);
                                    ctx.writeAndFlush(punish);
                                    super.channelActive(ctx);
                                }

                                @Override
                                protected void decode(io.netty.channel.ChannelHandlerContext ctx, ByteBuf in, java.util.List<Object> out) {
                                    if (state() == 0) {
                                        NettyUtils.readUTF(in); // serverKey
                                        byte conType = in.readByte();
                                        assertEquals((byte) 10, conType);
                                        checkpoint(1);
                                        ByteBuf ack = ctx.alloc().buffer(1);
                                        ack.writeByte(0);
                                        ctx.writeAndFlush(ack);
                                    } else if (state() == 1) {
                                        String sw = NettyUtils.readUTF(in);
                                        String ver = NettyUtils.readUTF(in);
                                        String loader = NettyUtils.readUTF(in);
                                        if (legacyMode.get()) {
                                            capturedLegacy.set(new String[]{sw, ver, loader});
                                            legacyReceived.countDown();
                                            checkpoint(2);
                                            ctx.close();
                                            return;
                                        }
                                        byte marker = in.readByte();
                                        assertEquals(ConServerSoftware.MACHINE_INFO_EXTENSION_MARKER, marker);
                                        String host = NettyUtils.readUTF(in);
                                        String os = NettyUtils.readUTF(in);
                                        String arch = NettyUtils.readUTF(in);
                                        capturedModern.set(new String[]{sw, ver, loader, host, os, arch});
                                        modernReceived.countDown();
                                        checkpoint(2);
                                        ctx.close();
                                    }
                                }
                            });
                        }
                    });
            serverCh = sb.bind("127.0.0.1", 0).sync().channel();
            final int port = ((java.net.InetSocketAddress) serverCh.localAddress()).getPort();

            // 1. Modern AutoPlug-Web server reads all 6 fields cleanly
            legacyMode.set(false);
            ConServerSoftware conModern = new ConServerSoftware(
                    new ConServerSoftware.ServerSoftwareInfo("Purpur", "1.21.4", "", "NODE-EU-1", "Debian 12", "x86_64")) {
                @Override
                protected EndpointConfig loadEndpointConfig() {
                    return new EndpointConfig("TEST_KEY_MACHINE_TCP", "127.0.0.1", port, false);
                }
            };
            assertTrue(conModern.open());
            assertTrue(modernReceived.await(5, java.util.concurrent.TimeUnit.SECONDS));
            assertArrayEquals(
                    new String[]{"Purpur", "1.21.4", "", "NODE-EU-1", "Debian 12", "x86_64"},
                    capturedModern.get());

            // 2. Legacy AutoPlug-Web server reads only the first 3 fields and closes cleanly
            legacyMode.set(true);
            ConServerSoftware conAgainstLegacy = new ConServerSoftware(
                    new ConServerSoftware.ServerSoftwareInfo("Paper", "1.21.4", "", "HOME-PC", "Windows 11", "x86_64")) {
                @Override
                protected EndpointConfig loadEndpointConfig() {
                    return new EndpointConfig("TEST_KEY_MACHINE_TCP", "127.0.0.1", port, false);
                }
            };
            assertTrue(conAgainstLegacy.open());
            assertTrue(legacyReceived.await(5, java.util.concurrent.TimeUnit.SECONDS));
            assertArrayEquals(new String[]{"Paper", "1.21.4", ""}, capturedLegacy.get());
        } finally {
            if (serverCh != null) serverCh.close().syncUninterruptibly();
            boss.shutdownGracefully().syncUninterruptibly();
            worker.shutdownGracefully().syncUninterruptibly();
        }
    }
}
