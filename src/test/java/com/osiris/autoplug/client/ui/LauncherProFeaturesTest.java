package com.osiris.autoplug.client.ui;

import com.osiris.autoplug.client.launcher.AccountStore;
import com.osiris.autoplug.client.launcher.MinecraftAccount;
import com.osiris.autoplug.client.profiles.LauncherServices;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class LauncherProFeaturesTest {

    @Test void consoleIgnoresEmptyLinesAndCollapsesMultipleLineBreaks() {
        assertTrue(ServerConsolePanel.normalizeIncomingLines("").isEmpty());
        assertTrue(ServerConsolePanel.normalizeIncomingLines("   \t  ").isEmpty());
        assertTrue(ServerConsolePanel.normalizeIncomingLines("\u001B[32m   \u001B[0m\n\n\r\n").isEmpty());

        List<String> lines = ServerConsolePanel.normalizeIncomingLines(
                "\n\n[INFO] Starting\r\n\r\n\r\n   \n[INFO] Done!\n\n\n");
        assertEquals(2, lines.size());
        assertEquals("[INFO] Starting", lines.get(0));
        assertEquals("[INFO] Done!", lines.get(1));
    }

    @Test void discordSupportHelperRedactsSecretsAndUsesOfficialInvite() {
        assertEquals("https://discord.gg/GGNmtCC", DiscordSupportHelper.DISCORD_INVITE_URL);
        String sensitive = "Launching with --accessToken super_secret_tok_999\n"
                + "Header: Bearer abcdef1234567890\n"
                + "Token: eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJ1c2VyIn0.signature123456\n"
                + "User email: player@example.com from 203.0.113.42 on 127.0.0.1\n"
                + "Home: " + System.getProperty("user.home") + "\\AutoPlug\n"
                + "Error: OutOfMemoryError Java heap space";
        String summary = DiscordSupportHelper.buildRedactedSummary("Client Launch", sensitive);
        assertFalse(summary.contains("super_secret_tok_999"));
        assertFalse(summary.contains("abcdef1234567890"));
        assertFalse(summary.contains("signature123456"));
        assertFalse(summary.contains("player@example.com"));
        assertFalse(summary.contains("203.0.113.42"));
        assertTrue(summary.contains("127.0.0.1"));
        assertTrue(summary.contains("OutOfMemoryError"));
        assertTrue(summary.contains("<REDACTED>"));
    }

    @Test void modConflictCheckerDetectsConflictsWrongLoaderDuplicatesAndMissingDeps(@TempDir Path tmp) throws Exception {
        Path mods = tmp.resolve("mods");
        Files.createDirectories(mods);

        // 1. OptiFine + Sodium + missing fabric-api + Forge mod in Fabric profile + duplicate mod ID
        writeZip(mods.resolve("OptiFine_1.21.1.jar"), "dummy.txt", "optifine");
        writeZip(mods.resolve("sodium-0.6.jar"), "fabric.mod.json",
                "{\"id\":\"sodium\",\"name\":\"Sodium\",\"depends\":{\"minecraft\":\"1.21.1\",\"fabric-api\":\"*\"}}");
        writeZip(mods.resolve("sodium-old.jar"), "fabric.mod.json",
                "{\"id\":\"sodium\",\"name\":\"Sodium Old\"}");
        writeZip(mods.resolve("forge-only-mod.jar"), "META-INF/mods.toml",
                "modLoader=\"javafml\"\n[[mods]]\nmodId=\"forgeonly\"\n");

        List<ModConflictChecker.ConflictIssue> issues = ModConflictChecker.inspectProfile(tmp, "FABRIC");
        assertTrue(issues.stream().anyMatch(i -> i.title.toLowerCase().contains("optifine") && i.title.toLowerCase().contains("sodium")),
                "Should flag OptiFine + Sodium conflict");
        assertTrue(issues.stream().anyMatch(i -> i.title.toLowerCase().contains("wrong mod loader")),
                "Should flag Forge mod in Fabric profile");
        assertTrue(issues.stream().anyMatch(i -> i.title.toLowerCase().contains("duplicate mod")),
                "Should flag duplicate sodium mod ID");
        assertTrue(issues.stream().anyMatch(i -> i.title.toLowerCase().contains("missing dependency") && i.title.contains("fabric-api")),
                "Should flag missing fabric-api");

        // 2. Clean Fabric profile with fabric-api should have 0 issues
        Path clean = tmp.resolve("clean");
        Files.createDirectories(clean.resolve("mods"));
        writeZip(clean.resolve("mods/fabric-api.jar"), "fabric.mod.json",
                "{\"id\":\"fabric-api\",\"name\":\"Fabric API\"}");
        writeZip(clean.resolve("mods/sodium.jar"), "fabric.mod.json",
                "{\"id\":\"sodium\",\"name\":\"Sodium\",\"depends\":{\"minecraft\":\"1.21.1\",\"fabric-api\":\"*\"}}");
        assertTrue(ModConflictChecker.inspectProfile(clean, "FABRIC").isEmpty());
    }

    @Test void packContentPanelExtractsPackPngAndModIcons(@TempDir Path tmp) throws Exception {
        byte[] png = samplePngBytes();
        Path rp = tmp.resolve("fancy-pack.zip");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(rp))) {
            zos.putNextEntry(new ZipEntry("pack.mcmeta"));
            zos.write("{\"pack\":{\"pack_format\":34}}".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("pack.png"));
            zos.write(png);
            zos.closeEntry();
        }
        BufferedImage extracted = PackContentPanel.extractPackIcon(rp);
        assertNotNull(extracted);
        assertEquals(16, extracted.getWidth());

        Path modJar = tmp.resolve("cool-mod.jar");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(modJar))) {
            zos.putNextEntry(new ZipEntry("fabric.mod.json"));
            zos.write("{\"id\":\"cool\",\"icon\":\"assets/cool/icon.png\"}".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("assets/cool/icon.png"));
            zos.write(png);
            zos.closeEntry();
        }
        assertNotNull(PackContentPanel.extractPackIcon(modJar));
    }

    @Test void curseForgeModpackAndExternalLaunchersImportSafely(@TempDir Path tmp) throws Exception {
        // 1. CurseForge modpack zip with overrides + zip-slip attempt
        Path cfZip = tmp.resolve("awesome-pack.zip");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(cfZip))) {
            zos.putNextEntry(new ZipEntry("manifest.json"));
            zos.write(("{\"name\":\"Awesome CF\",\"version\":\"1.0\",\"overrides\":\"overrides\","
                    + "\"minecraft\":{\"version\":\"1.21.1\",\"modLoaders\":[{\"id\":\"neoforge-21.1.40\",\"primary\":true}]},"
                    + "\"files\":[{\"projectID\":123,\"fileID\":456,\"required\":true}]}").getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("overrides/mods/bundled.jar"));
            zos.write("jar".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("overrides/config/settings.toml"));
            zos.write("ok = true".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("overrides/../../escape.txt"));
            zos.write("evil".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        assertTrue(LauncherImporter.isCurseForgeZip(cfZip));
        LauncherImporter.CurseForgeManifest manifest = LauncherImporter.readCurseForgeManifest(cfZip);
        assertEquals("Awesome CF", manifest.name);
        assertEquals("1.21.1", manifest.gameVersion);
        assertEquals("NEOFORGE", manifest.loader);
        assertEquals(1, manifest.fileCount);

        Path cfTarget = tmp.resolve("cf-profile");
        LauncherImporter.ImportReport rep = LauncherImporter.importCurseForgePack(cfZip, cfTarget);
        assertEquals(1, rep.modsCopied);
        assertEquals(1, rep.configsCopied);
        assertEquals(1, rep.externalManifestMods);
        assertTrue(Files.isRegularFile(cfTarget.resolve("mods/bundled.jar")));
        assertTrue(Files.isRegularFile(cfTarget.resolve("config/settings.toml")));
        assertTrue(Files.isRegularFile(cfTarget.resolve(".autoplug/curseforge-manifest.json")));
        assertFalse(Files.exists(tmp.resolve("escape.txt")));

        // 2. Prism Launcher instance discovery & import
        Path prismInstances = tmp.resolve("PrismLauncher/instances");
        Path inst = prismInstances.resolve("SurvivalPack");
        Files.createDirectories(inst.resolve(".minecraft/mods"));
        Files.write(inst.resolve("instance.cfg"), "name=My Prism Survival\n".getBytes(StandardCharsets.UTF_8));
        Files.write(inst.resolve("mmc-pack.json"),
                ("{\"components\":[{\"uid\":\"net.minecraft\",\"version\":\"1.20.4\"},"
                        + "{\"uid\":\"net.fabricmc.fabric-loader\",\"version\":\"0.15.11\"}]}").getBytes(StandardCharsets.UTF_8));
        Files.write(inst.resolve(".minecraft/mods/iris.jar"), "jar".getBytes(StandardCharsets.UTF_8));
        Files.write(inst.resolve(".minecraft/options.txt"), "fov:90".getBytes(StandardCharsets.UTF_8));

        List<LauncherImporter.ExternalInstance> found = LauncherImporter.discoverMmcStyleInstances(prismInstances, LauncherImporter.SourceLauncher.PRISM);
        assertEquals(1, found.size());
        assertEquals("My Prism Survival", found.get(0).name);
        assertEquals("1.20.4", found.get(0).gameVersion);
        assertEquals("FABRIC", found.get(0).loader);
        assertEquals(1, found.get(0).modCount);

        Path imported = tmp.resolve("imported-prism");
        LauncherImporter.ImportReport prismRep = LauncherImporter.importExternalInstance(found.get(0), imported);
        assertEquals(1, prismRep.modsCopied);
        assertTrue(Files.isRegularFile(imported.resolve("mods/iris.jar")));
        assertTrue(Files.isRegularFile(imported.resolve("options.txt")));
    }

    @Test void screenshotGalleryAndWorldSnapshotsWorkSafely(@TempDir Path tmp) throws Exception {
        // Screenshots
        Path profileDir = tmp.resolve("profile-shots");
        Files.createDirectories(profileDir.resolve("screenshots"));
        Files.write(profileDir.resolve("screenshots/2026-01-01_12.00.00.png"), samplePngBytes());
        List<ScreenshotGalleryPanel.ScreenshotItem> shots = ScreenshotGalleryPanel.scanScreenshots(profileDir);
        assertEquals(1, shots.size());
        assertNotNull(shots.get(0).thumbnail);

        // World Snapshots & Restore + Safety Backup + Zip-Slip rejection
        Path dataDir = tmp.resolve("data");
        Path worldDir = tmp.resolve("saves/MyWorld");
        Files.createDirectories(worldDir.resolve("region"));
        Files.write(worldDir.resolve("level.dat"), "v1".getBytes(StandardCharsets.UTF_8));
        Files.write(worldDir.resolve("region/r.0.0.mca"), "chunk-v1".getBytes(StandardCharsets.UTF_8));
        Files.write(worldDir.resolve("session.lock"), "lock".getBytes(StandardCharsets.UTF_8));

        WorldSnapshotManager.SnapshotInfo snap1 = WorldSnapshotManager.createSnapshot(dataDir, "local:MyWorld", worldDir, true, "before-boss");
        assertTrue(Files.isRegularFile(snap1.file));
        assertEquals(1, WorldSnapshotManager.listSnapshots(dataDir, "local:MyWorld", worldDir).size());

        // Mutate world and restore
        Files.write(worldDir.resolve("level.dat"), "v2-corrupted".getBytes(StandardCharsets.UTF_8));
        WorldSnapshotManager.SnapshotInfo safety = WorldSnapshotManager.restoreSnapshot(snap1.file, dataDir, "local:MyWorld", worldDir, true);
        assertNotNull(safety);
        assertTrue(safety.name.contains("pre-restore"));
        assertEquals("v1", new String(Files.readAllBytes(worldDir.resolve("level.dat")), StandardCharsets.UTF_8));
        assertTrue(Files.isRegularFile(worldDir.resolve("session.lock")));

        // Zip-slip archive must be rejected before modifying world
        Path evilZip = tmp.resolve("evil.zip");
        writeZip(evilZip, "../pwned.txt", "bad");
        assertThrows(IOException.class, () -> WorldSnapshotManager.restoreSnapshot(evilZip, dataDir, "local:MyWorld", worldDir, true));
    }

    @Test void multiAccountSwitchingPerProfileOverridesAndDurationFormatting(@TempDir Path tmp) throws Exception {
        // Duration formatting
        assertEquals("<1m", DashboardPanel.formatDuration(25));
        assertEquals("14m", DashboardPanel.formatDuration(14 * 60));
        assertEquals("2h", DashboardPanel.formatDuration(2 * 3600));
        assertEquals("2h 15m", DashboardPanel.formatDuration(2 * 3600 + 15 * 60));

        // Avatar fallback icon
        BufferedImage avatar = PlayerAvatarCache.renderFallbackAvatar("Alex", "0123456789abcdef0123456789abcdef", false, 24);
        assertEquals(24, avatar.getWidth());

        // Pre-seed two Microsoft accounts in AccountStore
        Path root = tmp.resolve("autoplug-data");
        Files.createDirectories(root);
        AccountStore store = new AccountStore(root.resolve("accounts.json"));
        MinecraftAccount acc1 = new MinecraftAccount("Alex", "11111111111111111111111111111111", "tok1", "ref1", com.osiris.autoplug.client.launcher.MicrosoftAccountService.CLIENT_ID, "x1", Instant.now().plusSeconds(3600));
        MinecraftAccount acc2 = new MinecraftAccount("Steve", "22222222222222222222222222222222", "tok2", "ref2", com.osiris.autoplug.client.launcher.MicrosoftAccountService.CLIENT_ID, "x2", Instant.now().plusSeconds(3600));
        store.save(acc1);
        store.save(acc2);

        try (LauncherServices services = new LauncherServices(root, tmp.resolve("mc"), msg -> {})) {
            List<LauncherActions.AccountInfo> list = services.accounts();
            assertEquals(2, list.size());
            services.selectAccount(acc2.uuid);
            assertEquals("Steve (Microsoft)", services.settings().account);
            assertEquals(acc2.uuid, services.settings().activeAccountUuid);

            services.removeAccount(acc2.uuid);
            assertEquals(1, services.accounts().size());
            assertEquals("Alex (Microsoft)", services.settings().account);

            // Per-profile overrides persistence
            LauncherActions.ProfileInfo created = services.createProfile("Heavy Modpack", "1.21.1", "FABRIC", "MODS", false);
            Path fakeJava = tmp.resolve("java-custom");
            Files.write(fakeJava, "bin".getBytes(StandardCharsets.UTF_8));
            LauncherActions.ProfileOverrides ov = new LauncherActions.ProfileOverrides(
                    8192, "-XX:+UseZGC", 1920, 1080, fakeJava.toString(), "echo pre", "echo post");
            services.saveProfileOverrides(created.id, ov);

            LauncherActions.ProfileInfo reloaded = services.profiles().stream()
                    .filter(p -> p.id.equals(created.id)).findFirst().orElseThrow(AssertionError::new);
            assertTrue(reloaded.overrides.hasAnyOverride());
            assertEquals(8192, reloaded.overrides.maxMemoryMb);
            assertEquals("-XX:+UseZGC", reloaded.overrides.jvmArgs);
            assertEquals(1920, reloaded.overrides.windowWidth);
            assertEquals(1080, reloaded.overrides.windowHeight);
            assertEquals(fakeJava.toString(), reloaded.overrides.javaPath);
            assertEquals("echo pre", reloaded.overrides.preLaunchCommand);
            assertEquals("echo post", reloaded.overrides.postExitCommand);
        }
    }

    private static void writeZip(Path path, String entryName, String content) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(path))) {
            zos.putNextEntry(new ZipEntry(entryName));
            zos.write(content.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
    }

    private static byte[] samplePngBytes() throws IOException {
        BufferedImage img = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        img.setRGB(0, 0, 0xFF33AA55);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "png", baos);
        return baos.toByteArray();
    }
}
