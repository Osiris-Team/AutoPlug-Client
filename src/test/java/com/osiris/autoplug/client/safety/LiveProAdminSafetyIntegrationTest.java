/*
 * Copyright (c) 2021-2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.safety;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.osiris.autoplug.client.Main;
import com.osiris.autoplug.client.Server;
import com.osiris.autoplug.client.configs.*;
import com.osiris.autoplug.client.console.Commands;
import com.osiris.autoplug.client.network.online.ConMain;
import com.osiris.autoplug.client.tasks.backup.TaskBackup;
import com.osiris.autoplug.client.tasks.updater.datapacks.TaskDatapacksUpdater;
import com.osiris.autoplug.client.tasks.updater.mods.InstalledModLoader;
import com.osiris.autoplug.client.tasks.updater.mods.MinecraftMod;
import com.osiris.autoplug.client.tasks.updater.mods.ModrinthAPI;
import com.osiris.autoplug.client.tasks.updater.plugins.MinecraftPlugin;
import com.osiris.autoplug.client.tasks.updater.search.GithubSearch;
import com.osiris.autoplug.client.tasks.updater.search.HangarSearch;
import com.osiris.autoplug.client.tasks.updater.search.SearchResult;
import com.osiris.autoplug.client.utils.GD;
import com.osiris.autoplug.client.utils.tasks.MyBThreadManager;
import com.osiris.autoplug.client.utils.tasks.UtilsTasks;
import com.osiris.betterthread.BWarning;
import com.osiris.jlib.logger.AL;
import org.apache.commons.io.FileUtils;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.ServerSocket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Real-world, end-to-end live integration test suite for the entire Pro-Admin Safety &amp; Resilience Suite.
 * <p>
 * Unlike unit tests with synthetic stubs, this suite downloads and boots <b>real official Minecraft servers
 * (PaperMC 1.21.4 and Fabric 1.21.4)</b> with <b>real official plugins (Chunky, spark, ViaVersion)</b>,
 * <b>real official Fabric mods (FerriteCore, Lithium)</b>, <b>real Modrinth datapacks</b>, and a
 * <b>real compiled Bukkit JavaPlugin</b> throwing {@code NoSuchMethodError} inside Paper's real plugin loader.
 * <p>
 * Disabled during normal {@code mvn test}; run explicitly via:
 * <pre>
 *   mvn -B test -Dtest=LiveProAdminSafetyIntegrationTest -Dautoplug.liveSafetySuiteTest=true
 * </pre>
 */
@EnabledIfSystemProperty(named = "autoplug.liveSafetySuiteTest", matches = "true")
@TestMethodOrder(MethodOrderer.MethodName.class)
class LiveProAdminSafetyIntegrationTest {

    private static final String MC_VERSION = "1.21.4";
    private static final String USER_AGENT = "AutoPlug-Client-LiveSafetyTest/11.0 (https://autoplug.one)";

    // Well-known, long-lived, lightweight official projects (zero external dependencies)
    private static final String MODRINTH_PLUGIN_CHUNKY = "fALzjamp";
    private static final String MODRINTH_PLUGIN_VIAVERSION = "P1OZGk5p";
    private static final String MODRINTH_MOD_FERRITECORE = "uXXizFIs";
    private static final String MODRINTH_MOD_LITHIUM = "gvQqBUqZ";
    private static final String MODRINTH_MOD_VOICECHAT = "9eGKb6K1";
    private static final String HANGAR_VIAVERSION = "ViaVersion/ViaVersion";
    private static final String GITHUB_VIAVERSION = "ViaVersion/ViaVersion";

    private static final File CACHE_ROOT = new File("target/live-safety-cache");

    private static File cachedPaperJar;
    private static File cachedPaperWarmDir;
    private static File cachedFabricJar;
    private static File cachedFabricWarmDir;
    private static ArtifactDownload cachedChunkyOld;
    private static ArtifactDownload cachedChunkyLatest;
    private static ArtifactDownload cachedViaOld;
    private static ArtifactDownload cachedSparkLatest;
    private static ArtifactDownload cachedFerriteCore;
    private static ArtifactDownload cachedLithium;
    private static ArtifactDownload cachedVoiceChatOld;
    private static ArtifactDownload cachedVoiceChatLatest;
    private static ArtifactDownload cachedDatapack;
    private static File cachedBrokenBukkitPluginJar;

    private String originalUserDir;
    private File originalWorkingDir;
    private ConMain originalCon;

    private static final class ArtifactDownload {
        final String name;
        final String version;
        final File file;
        final String sha512;
        final String sha1;
        final String sha256;
        final long publishedMs;

        ArtifactDownload(String name, String version, File file,
                         String sha512, String sha1, String sha256, long publishedMs) {
            this.name = name;
            this.version = version;
            this.file = file;
            this.sha512 = sha512;
            this.sha1 = sha1;
            this.sha256 = sha256;
            this.publishedMs = publishedMs;
        }
    }

    @BeforeAll
    static void prepareRealUpstreamArtifacts() throws Exception {
        AL.start();
        if (!CACHE_ROOT.exists()) assertTrue(CACHE_ROOT.mkdirs());
        System.out.println("[LiveSafety] Preparing real official servers, plugins & mods in " + CACHE_ROOT.getAbsolutePath());

        // 1. Download real PaperMC 1.21.4 server JAR & pre-warm Paperclip cache/libraries once
        cachedPaperJar = downloadLatestPaperJar(MC_VERSION);
        assertTrue(cachedPaperJar.isFile() && cachedPaperJar.length() > 5_000_000L,
                "Real PaperMC JAR must be >5MB: " + cachedPaperJar);
        cachedPaperWarmDir = ensurePaperPreWarmed(cachedPaperJar);

        // 2. Download real Fabric 1.21.4 server launcher JAR & pre-warm .fabric/libraries once
        cachedFabricJar = downloadLatestFabricServerJar(MC_VERSION);
        assertTrue(cachedFabricJar.isFile() && cachedFabricJar.length() > 50_000L,
                "Real Fabric server launcher JAR must exist: " + cachedFabricJar);
        cachedFabricWarmDir = ensureFabricPreWarmed(cachedFabricJar);

        // 3. Download real Modrinth plugins (Chunky latest + older version, spark latest)
        List<ArtifactDownload> chunkyReleases = fetchModrinthVersions(MODRINTH_PLUGIN_CHUNKY, "Chunky", "paper", MC_VERSION, ".jar", 2);
        assertFalse(chunkyReleases.isEmpty(), "Chunky must have at least 1 real Paper 1.21.4 release on Modrinth");
        cachedChunkyLatest = chunkyReleases.get(0);
        cachedChunkyOld = chunkyReleases.size() >= 2 ? chunkyReleases.get(1) : chunkyReleases.get(0);

        List<ArtifactDownload> viaPair = fetchModrinthOldestAndNewest(MODRINTH_PLUGIN_VIAVERSION, "ViaVersion", "paper", MC_VERSION, ".jar");
        if (viaPair.isEmpty()) {
            viaPair = fetchModrinthOldestAndNewest(MODRINTH_PLUGIN_VIAVERSION, "ViaVersion", "spigot", MC_VERSION, ".jar");
        }
        assertFalse(viaPair.isEmpty(), "ViaVersion must have real Paper/Spigot 1.21.4 releases on Modrinth");
        cachedSparkLatest = viaPair.get(0); // newest
        cachedViaOld = viaPair.size() >= 2 ? viaPair.get(1) : viaPair.get(0); // oldest 1.21.4 release (e.g. 5.2.0)

        // 4. Download real Modrinth Fabric mods (FerriteCore + Lithium + Simple Voice Chat oldest->newest, zero required deps)
        List<ArtifactDownload> ferriteReleases = fetchModrinthVersions(MODRINTH_MOD_FERRITECORE, "FerriteCore", "fabric", MC_VERSION, ".jar", 1);
        assertFalse(ferriteReleases.isEmpty(), "FerriteCore must have a real Fabric 1.21.4 release on Modrinth");
        cachedFerriteCore = ferriteReleases.get(0);

        List<ArtifactDownload> lithiumReleases = fetchModrinthVersions(MODRINTH_MOD_LITHIUM, "Lithium", "fabric", MC_VERSION, ".jar", 1);
        assertFalse(lithiumReleases.isEmpty(), "Lithium must have a real Fabric 1.21.4 release on Modrinth");
        cachedLithium = lithiumReleases.get(0);

        List<ArtifactDownload> vcPair = fetchModrinthOldestAndNewest(MODRINTH_MOD_VOICECHAT, "SimpleVoiceChat", "fabric", MC_VERSION, ".jar");
        assertTrue(vcPair.size() >= 2, "Simple Voice Chat must have older + newer Fabric 1.21.4 releases on Modrinth");
        cachedVoiceChatLatest = vcPair.get(0);
        cachedVoiceChatOld = vcPair.get(1);

        // 5. Download a real Modrinth datapack for MC 1.21.4
        cachedDatapack = fetchRealModrinthDatapack(MC_VERSION);
        assertNotNull(cachedDatapack, "Must resolve a real Modrinth datapack for " + MC_VERSION);

        // 6. Compile a real Bukkit JavaPlugin JAR that throws NoSuchMethodError inside Paper's real onEnable()
        cachedBrokenBukkitPluginJar = compileRealBrokenBukkitPlugin(new File(CACHE_ROOT, "BrokenCanaryPlugin-2.0.0.jar"));
        assertTrue(cachedBrokenBukkitPluginJar.isFile() && cachedBrokenBukkitPluginJar.length() > 500L);

        System.out.println("[LiveSafety] All real artifacts ready: Paper=" + cachedPaperJar.getName()
                + ", Fabric=" + cachedFabricJar.getName()
                + ", Chunky=" + cachedChunkyOld.version + "->" + cachedChunkyLatest.version
                + ", ViaVersion=" + cachedViaOld.version + "->" + cachedSparkLatest.version
                + ", VoiceChat=" + cachedVoiceChatOld.version + "->" + cachedVoiceChatLatest.version
                + ", FerriteCore=" + cachedFerriteCore.version
                + ", Lithium=" + cachedLithium.version
                + ", Datapack=" + cachedDatapack.name);
    }

    @BeforeEach
    void captureGlobalState() {
        originalUserDir = System.getProperty("user.dir");
        originalWorkingDir = GD.WORKING_DIR;
        originalCon = Main.CON;
    }

    @AfterEach
    void restoreGlobalState() {
        try {
            if (Server.isRunning()) {
                Server.kill();
            }
        } catch (Exception ignored) {
        }
        FileIntegrityMonitor.stop();
        ServerWatchdog.stop();
        PostUpdateHealthMonitor.invalidateCache();
        ConfigGitTracker.invalidateCache();
        if (originalUserDir != null) System.setProperty("user.dir", originalUserDir);
        GD.WORKING_DIR = originalWorkingDir;
        Main.CON = originalCon;
    }

    /**
     * TEST 1 — Real PaperMC 1.21.4 Ephemeral Staging &amp; Fault Isolation:
     * Boots REAL PaperMC inside StagingManager with a real Modrinth plugin update (Chunky) AND a real compiled
     * broken Bukkit plugin (BrokenCanaryPlugin throwing NoSuchMethodError in onEnable).
     * Proves:
     *  - Real Paper detects the broken plugin error &amp; StagingManager isolates and quarantines ONLY the broken plugin
     *  - Real Paper re-boots cleanly with the healthy real Modrinth Chunky update and approves it
     *  - Production server.properties, prod Chunky config.yml, and prod world remain 100% untouched
     */
    @Test
    void live01_realPaperStagingIsolatesBrokenBukkitPluginAndApprovesRealModrinthPlugin(@TempDir Path tempDir) throws Exception {
        File workDir = tempDir.toFile();
        int prodPort = findFreePort();
        initPaperWorkspace(workDir, prodPort, false);

        // Install real older Chunky + prod plugin config + prod world marker
        File pluginsDir = new File(workDir, "plugins");
        pluginsDir.mkdirs();
        File oldChunky = new File(pluginsDir, cachedChunkyOld.file.getName());
        Files.copy(cachedChunkyOld.file.toPath(), oldChunky.toPath(), StandardCopyOption.REPLACE_EXISTING);

        File prodChunkyCfgDir = new File(pluginsDir, "Chunky");
        prodChunkyCfgDir.mkdirs();
        File prodChunkyCfg = new File(prodChunkyCfgDir, "config.yml");
        String originalChunkyCfg = "# Production sentinel config\nversion: 1\ncontinue-on-restart: false\n";
        Files.write(prodChunkyCfg.toPath(), originalChunkyCfg.getBytes(StandardCharsets.UTF_8));

        File prodProps = new File(workDir, "server.properties");
        String originalProps = new String(Files.readAllBytes(prodProps.toPath()), StandardCharsets.UTF_8);

        File prodWorldDir = new File(workDir, "world");
        prodWorldDir.mkdirs();
        Files.write(new File(prodWorldDir, "level.dat").toPath(), "PROD_WORLD_DO_NOT_COPY".getBytes(StandardCharsets.UTF_8));

        // Prepare candidate updates in autoplug/downloads
        File downloadsDir = new File(workDir, "autoplug/downloads");
        downloadsDir.mkdirs();
        File chunkyCandidateDl = new File(downloadsDir, "Chunky-LATEST-[" + cachedChunkyLatest.version + "].jar");
        File brokenCandidateDl = new File(downloadsDir, "BrokenCanaryPlugin-2.0.0.jar");
        Files.copy(cachedChunkyLatest.file.toPath(), chunkyCandidateDl.toPath(), StandardCopyOption.REPLACE_EXISTING);
        Files.copy(cachedBrokenBukkitPluginJar.toPath(), brokenCandidateDl.toPath(), StandardCopyOption.REPLACE_EXISTING);

        StagingManager.CandidateUpdate goodCand = new StagingManager.CandidateUpdate(
                "PLUGIN", "Chunky", cachedChunkyLatest.version,
                chunkyCandidateDl, oldChunky, new File(pluginsDir, chunkyCandidateDl.getName()), "plugins");
        StagingManager.CandidateUpdate badCand = new StagingManager.CandidateUpdate(
                "PLUGIN", "BrokenCanaryPlugin", "2.0.0",
                brokenCandidateDl, null, new File(pluginsDir, brokenCandidateDl.getName()), "plugins");

        StagingManager.StagingOptions opts = new StagingManager.StagingOptions();
        opts.portOffset = 1000;
        opts.timeoutSeconds = 180;
        opts.soakSeconds = 3;
        opts.copyWorld = false;
        opts.isolateOnFailure = true;
        opts.baselineLogDiff = true;
        opts.jvmXmx = "1G";

        StagingManager.BatchVerificationResult vr = StagingManager.verifyBatch(
                workDir, Arrays.asList(goodCand, badCand), opts);

        assertEquals(1, vr.approved.size(),
                "Real PaperMC staging must approve healthy real Modrinth plugin Chunky. Rejected reasons: " + vr.rejectionReasons);
        assertEquals("Chunky", vr.approved.get(0).name);
        assertEquals(1, vr.rejected.size(),
                "Real PaperMC staging must isolate & reject BrokenCanaryPlugin");
        assertEquals("BrokenCanaryPlugin", vr.rejected.get(0).name);
        assertNotNull(vr.rejectionReasons.get("BrokenCanaryPlugin"));

        // Verify failure diagnostic log was saved under autoplug/logs/staging-*.log
        File logsDir = new File(workDir, "autoplug/logs");
        File[] stagingLogs = logsDir.listFiles((d, n) -> n.startsWith("staging-") && n.endsWith(".log"));
        assertNotNull(stagingLogs);
        assertTrue(stagingLogs.length >= 1, "Must save real PaperMC staging failure report");
        String failLogContent = new String(Files.readAllBytes(stagingLogs[0].toPath()), StandardCharsets.UTF_8);
        assertTrue(failLogContent.contains("BrokenCanaryPlugin") || failLogContent.contains("NoSuchMethodError"),
                "Saved staging failure log must contain the real PaperMC exception");

        // Verify staging NEVER mutated production server.properties or production Chunky config.yml!
        assertEquals(originalProps, new String(Files.readAllBytes(prodProps.toPath()), StandardCharsets.UTF_8),
                "Production server.properties must remain byte-for-byte untouched by real Paper staging");
        assertEquals(originalChunkyCfg, new String(Files.readAllBytes(prodChunkyCfg.toPath()), StandardCharsets.UTF_8),
                "Production plugins/Chunky/config.yml must remain untouched by real Paper staging");
    }

    /**
     * TEST 2 — Real Fabric 1.21.4 Modded Server Staging:
     * Boots a REAL Fabric 1.21.4 server inside StagingManager with REAL Modrinth mods (FerriteCore + Lithium).
     */
    @Test
    void live02_realFabricStagingVerifiesRealModrinthMods(@TempDir Path tempDir) throws Exception {
        File workDir = tempDir.toFile();
        int prodPort = findFreePort();
        initFabricWorkspace(workDir, prodPort);

        File modsDir = new File(workDir, "mods");
        modsDir.mkdirs();
        File downloadsDir = new File(workDir, "autoplug/downloads");
        downloadsDir.mkdirs();

        File ferriteDl = new File(downloadsDir, cachedFerriteCore.file.getName());
        File lithiumDl = new File(downloadsDir, cachedLithium.file.getName());
        Files.copy(cachedFerriteCore.file.toPath(), ferriteDl.toPath(), StandardCopyOption.REPLACE_EXISTING);
        Files.copy(cachedLithium.file.toPath(), lithiumDl.toPath(), StandardCopyOption.REPLACE_EXISTING);

        StagingManager.CandidateUpdate c1 = new StagingManager.CandidateUpdate(
                "MOD", "FerriteCore", cachedFerriteCore.version,
                ferriteDl, null, new File(modsDir, ferriteDl.getName()), "mods");
        StagingManager.CandidateUpdate c2 = new StagingManager.CandidateUpdate(
                "MOD", "Lithium", cachedLithium.version,
                lithiumDl, null, new File(modsDir, lithiumDl.getName()), "mods");

        File prodProps = new File(workDir, "server.properties");
        String originalProps = new String(Files.readAllBytes(prodProps.toPath()), StandardCharsets.UTF_8);

        StagingManager.StagingOptions opts = new StagingManager.StagingOptions();
        opts.portOffset = 1000;
        opts.timeoutSeconds = 180;
        opts.soakSeconds = 3;
        opts.copyWorld = false;
        opts.isolateOnFailure = true;
        opts.baselineLogDiff = true;
        opts.jvmXmx = "1G";

        StagingManager.BatchVerificationResult vr = StagingManager.verifyBatch(
                workDir, Arrays.asList(c1, c2), opts);

        assertEquals(2, vr.approved.size(),
                "Real Fabric 1.21.4 staging must approve real Modrinth FerriteCore + Lithium. Rejected: " + vr.rejectionReasons);
        assertTrue(vr.rejected.isEmpty());
        assertNotNull(vr.lastRunResult);
        assertTrue(vr.lastRunResult.readySeen, "Real Fabric server must print Done (");
        assertEquals(originalProps, new String(Files.readAllBytes(prodProps.toPath()), StandardCharsets.UTF_8),
                "Production server.properties must remain untouched by Fabric staging");
    }

    /**
     * TEST 3 — Real PaperMC Live Post-Update Auto-Rollback via real {@link Server#start()}:
     * Captures a real pre-update delta snapshot of Chunky + Chunky config.yml, installs BrokenCanaryPlugin,
     * corrupts config.yml, arms PostUpdateHealthMonitor, and starts the REAL PaperMC 1.21.4 server via Server.start().
     * Verifies the ENTIRE live recovery chain:
     *   real Paper throws NoSuchMethodError -> ASYNC_SERVER_IN -> PostUpdateHealthMonitor ->
     *   Server.executeAtomicRestart -> stops Paper -> rolls back snapshot -> restarts Paper cleanly to Done (!
     */
    @Test
    void live03_realPaperLiveServerAutoRollbackRecoversFromFatalPluginUpdate(@TempDir Path tempDir) throws Exception {
        File workDir = tempDir.toFile();
        int port = findFreePort();
        initPaperWorkspace(workDir, port, true);

        // Enable snapshots + auto-rollback in safety.yml
        SafetyConfig safetyCfg = new SafetyConfig();
        safetyCfg.lockFile();
        safetyCfg.load();
        safetyCfg.snapshots_enable.setValues("true");
        safetyCfg.auto_rollback_enable.setValues("true");
        safetyCfg.auto_rollback_health_window_seconds.setValues("300");
        safetyCfg.auto_rollback_on_fatal_log.setValues("true");
        safetyCfg.lockfile_enable.setValues("true");
        safetyCfg.lockfile_auto_update.setValues("true");
        safetyCfg.save();
        safetyCfg.unlockFile();
        PostUpdateHealthMonitor.reloadFromConfig();

        // Known-good pre-update state: real Chunky + custom config.yml
        File pluginsDir = new File(workDir, "plugins");
        pluginsDir.mkdirs();
        File goodChunky = new File(pluginsDir, cachedChunkyOld.file.getName());
        Files.copy(cachedChunkyOld.file.toPath(), goodChunky.toPath(), StandardCopyOption.REPLACE_EXISTING);

        File chunkyCfgDir = new File(pluginsDir, "Chunky");
        chunkyCfgDir.mkdirs();
        File chunkyCfg = new File(chunkyCfgDir, "config.yml");
        String knownGoodCfg = "# Known good config before broken update\nversion: 1\ncontinue-on-restart: true\n";
        Files.write(chunkyCfg.toPath(), knownGoodCfg.getBytes(StandardCharsets.UTF_8));

        // Capture real delta snapshot before installing broken update
        UpdateSnapshotManager snapMgr = UpdateSnapshotManager.fromConfig();
        UpdateSnapshotManager.SnapshotManifest manifest = snapMgr.beginSnapshot("LiveTest-BrokenPluginUpdate");
        File brokenDest = new File(pluginsDir, "BrokenCanaryPlugin-2.0.0.jar");
        snapMgr.captureBeforeReplace(manifest, "PLUGIN", "Chunky", cachedChunkyOld.version, "2.0.0-broken",
                goodChunky, brokenDest);

        // Simulate broken update replacing Chunky and corrupting config.yml
        assertTrue(goodChunky.delete());
        Files.copy(cachedBrokenBukkitPluginJar.toPath(), brokenDest.toPath(), StandardCopyOption.REPLACE_EXISTING);
        Files.write(chunkyCfg.toPath(), "# CORRUPTED_BY_BROKEN_UPDATE\n".getBytes(StandardCharsets.UTF_8));
        snapMgr.finalizeSnapshot(manifest);

        // Arm PostUpdateHealthMonitor (exact production call)
        PostUpdateHealthMonitor.armForSnapshot(manifest.id);

        // Boot REAL PaperMC 1.21.4 via AutoPlug's real Server.start()!
        Server.start();
        assertTrue(Server.isRunning(), "Real PaperMC server must start");
        Process firstProcess = Server.getProcess();
        assertNotNull(firstProcess);

        // Wait for PostUpdateHealthMonitor to catch the REAL Paper NoSuchMethodError, roll back, and restart Paper!
        long deadline = System.currentTimeMillis() + 240_000L;
        boolean rolledBack = false;
        while (System.currentTimeMillis() < deadline) {
            UpdateSnapshotManager.SnapshotManifest current = snapMgr.loadManifest(manifest.id);
            if (current != null && "ROLLED_BACK".equals(current.healthStatus)
                    && Server.getProcess() != null && Server.getProcess() != firstProcess && Server.isRunning()) {
                rolledBack = true;
                break;
            }
            Thread.sleep(1000);
        }
        assertTrue(rolledBack, "PostUpdateHealthMonitor must catch real Paper NoSuchMethodError, roll back snapshot, and restart Paper");

        // Verify the restarted REAL PaperMC server finishes booting cleanly to "Done (" with Chunky restored!
        List<String> restartedLines = new CopyOnWriteArrayList<>();
        CountDownLatch restartedReady = new CountDownLatch(1);
        if (Server.ASYNC_SERVER_IN != null) {
            Server.ASYNC_SERVER_IN.listeners.add(line -> {
                restartedLines.add(line);
                if (line.contains("Done (")) restartedReady.countDown();
            });
        }
        // Also check latest.log in case "Done (" appeared just before our listener attached
        boolean readyAfterRestart = waitForServerReady(workDir, restartedReady, 150_000L);
        assertTrue(readyAfterRestart, "Restored real PaperMC server must reach 'Done (' cleanly. Captured lines: " + restartedLines.size());

        // Gracefully stop restored server
        Server.stop();
        assertFalse(Server.isRunning(), "Real PaperMC must stop cleanly after rollback verification");

        // Verify exact filesystem restoration & loop prevention
        assertFalse(brokenDest.exists(), "BrokenCanaryPlugin JAR must be deleted by rollback");
        assertTrue(goodChunky.isFile(), "Original real Chunky JAR must be restored");
        String restoredCfg = new String(Files.readAllBytes(chunkyCfg.toPath()), StandardCharsets.UTF_8);
        assertFalse(restoredCfg.contains("CORRUPTED_BY_BROKEN_UPDATE"),
                "Corrupted post-update config must be rolled back");
        assertTrue(restoredCfg.contains("# Known good config before broken update")
                        && restoredCfg.contains("continue-on-restart: true"),
                "Original plugins/Chunky/config.yml contents must be restored (and merged cleanly by real Chunky on reboot). Got:\n" + restoredCfg);
        assertNull(PostUpdateHealthMonitor.loadPendingState(new File(workDir, "autoplug/snapshots")),
                "Pending health marker must be cleared to prevent rollback loops");
        assertTrue(LockfileManager.resolveLockfilePath().isFile(),
                "Lockfile must be auto-updated after rollback");
    }

    /**
     * TEST 4 — Real Release Maturity Gate + Supply-Chain Hash/Bytecode Gate + FIM
     * against LIVE Modrinth (Plugins/Mods/Datapacks), Hangar, and GitHub APIs &amp; real downloaded JARs.
     */
    @Test
    void live04_realReleaseMaturitySupplyChainAndFimAgainstLiveApisAndRealJars(@TempDir Path tempDir) throws Exception {
        File workDir = tempDir.toFile();
        switchWorkingDir(workDir);

        // 1. Real Modrinth Plugin search -> verify live releaseTimestampMs & SHA-512
        ModrinthAPI modrinthAPI = new ModrinthAPI();
        MinecraftPlugin chunkyPl = new MinecraftPlugin(
                new File(workDir, "plugins/Chunky.jar").getAbsolutePath(), "Chunky", "0.0.1", "pop4959", 0, 0, null);
        chunkyPl.setModrinthId(MODRINTH_PLUGIN_CHUNKY);
        SearchResult mrPluginRes = modrinthAPI.searchUpdatePlugin(Collections.singletonList("paper"), chunkyPl, MC_VERSION);
        assertNotEquals(SearchResult.Type.API_ERROR, mrPluginRes.type, "Live Modrinth plugin lookup must succeed");
        assertTrue(mrPluginRes.releaseTimestampMs > 0L, "Live Modrinth plugin response must populate releaseTimestampMs");
        assertNotNull(mrPluginRes.sha512, "Live Modrinth plugin response must populate sha512");

        // 2. Real Modrinth Mod search -> verify live releaseTimestampMs & SHA-512
        InstalledModLoader fabricLoader = new InstalledModLoader();
        fabricLoader.isFabric = true;
        MinecraftMod ferriteMod = new MinecraftMod(
                new File(workDir, "mods/ferritecore.jar").getAbsolutePath(), "FerriteCore", "0.0.1", "malte0811", null, null, null);
        ferriteMod.modrinthId = MODRINTH_MOD_FERRITECORE;
        SearchResult mrModRes = modrinthAPI.searchUpdateMod(fabricLoader, ferriteMod, MC_VERSION);
        assertNotEquals(SearchResult.Type.API_ERROR, mrModRes.type, "Live Modrinth mod lookup must succeed");
        assertTrue(mrModRes.releaseTimestampMs > 0L, "Live Modrinth mod response must populate releaseTimestampMs");
        assertNotNull(mrModRes.sha512, "Live Modrinth mod response must populate sha512");

        // 3. Real Hangar Plugin search (ViaVersion) -> verify live createdAt timestamp & SHA-256
        MinecraftPlugin viaPl = new MinecraftPlugin(
                new File(workDir, "plugins/ViaVersion.jar").getAbsolutePath(), "ViaVersion", "0.0.1", "ViaVersion", 0, 0, null);
        viaPl.hangarId = HANGAR_VIAVERSION;
        SearchResult hangarRes = new HangarSearch().search(viaPl, "PAPER", MC_VERSION, false);
        assertEquals(SearchResult.Type.UPDATE_AVAILABLE, hangarRes.type, "Live Hangar ViaVersion lookup must succeed");
        assertTrue(hangarRes.releaseTimestampMs > 0L, "Live Hangar response must populate releaseTimestampMs");
        assertNotNull(hangarRes.sha256, "Live Hangar response must populate sha256");

        // 4. Real GitHub Release search (ViaVersion) -> verify live published_at timestamp (skip only if rate-limited)
        SearchResult ghRes = new GithubSearch().search(GITHUB_VIAVERSION, "ViaVersion", "0.0.1");
        if (ghRes.type != SearchResult.Type.API_ERROR) {
            assertTrue(ghRes.releaseTimestampMs > 0L, "Live GitHub release response must populate releaseTimestampMs");
        }

        // 5. Real ReleaseMaturityGate evaluation on real live timestamps
        long now = System.currentTimeMillis();
        long ageHours = Math.max(0L, (now - cachedChunkyLatest.publishedMs) / 3600_000L);
        assertFalse(ReleaseMaturityGate.evaluate("Chunky", cachedChunkyLatest.version,
                cachedChunkyLatest.publishedMs, true, (int) (ageHours + 24), true, now).allowed,
                "Maturity gate must defer when minAgeHours exceeds real release age");
        assertTrue(ReleaseMaturityGate.evaluate("Chunky", cachedChunkyLatest.version,
                cachedChunkyLatest.publishedMs, true, Math.max(1, (int) Math.min(ageHours, 168)), true, now + (200L * 3600_000L)).allowed,
                "Maturity gate must allow once release exceeds 7-day (168h) soak window");

        // 6. Real SupplyChainSecurityGate: ZERO false positives across real official plugins, mods & datapack!
        File quarantineDir = new File(workDir, "autoplug/quarantine");
        ArtifactDownload[] realArtifacts = new ArtifactDownload[]{
                cachedChunkyLatest, cachedSparkLatest, cachedFerriteCore, cachedLithium, cachedDatapack
        };
        for (ArtifactDownload art : realArtifacts) {
            SearchResult expectedHashes = new SearchResult(null, SearchResult.Type.UPDATE_AVAILABLE,
                    art.version, "", art.file.getName().endsWith(".zip") ? ".zip" : ".jar", null, null, false);
            expectedHashes.sha512 = art.sha512;
            expectedHashes.sha1 = art.sha1;
            expectedHashes.sha256 = art.sha256;

            SupplyChainSecurityGate.GateResult res = SupplyChainSecurityGate.inspect(
                    art.file, art.name, expectedHashes, true, true, 60, true, quarantineDir);
            assertTrue(res.allowed,
                    "Real official artifact '" + art.name + "' (" + art.file.getName()
                            + ") must NOT be false-positive blocked! Reason: " + res.summary);
        }

        // 7. Flip 1 byte in a copy of real Chunky JAR -> MUST be blocked & quarantined!
        File tamperedChunky = new File(workDir, "autoplug/downloads/Chunky-tampered.jar");
        tamperedChunky.getParentFile().mkdirs();
        byte[] bytes = Files.readAllBytes(cachedChunkyLatest.file.toPath());
        bytes[bytes.length - 1] ^= (byte) 0x55;
        Files.write(tamperedChunky.toPath(), bytes);

        SearchResult realChunkySr = new SearchResult(null, SearchResult.Type.UPDATE_AVAILABLE,
                cachedChunkyLatest.version, "", ".jar", null, null, false);
        realChunkySr.sha512 = cachedChunkyLatest.sha512;
        SupplyChainSecurityGate.GateResult tamperedRes = SupplyChainSecurityGate.inspect(
                tamperedChunky, "Chunky", realChunkySr, true, false, 60, true, quarantineDir);
        assertFalse(tamperedRes.allowed, "1-byte tampered real JAR must be blocked by SHA-512 verification");
        assertNotNull(tamperedRes.quarantinedFile);
        assertTrue(tamperedRes.quarantinedFile.isFile(), "Tampered real JAR must be quarantined");

        // 8. Real FileIntegrityMonitor against real Paper JAR + real plugins + real mods + ops.json
        File pluginsDir = new File(workDir, "plugins");
        File modsDir = new File(workDir, "mods");
        pluginsDir.mkdirs();
        modsDir.mkdirs();
        File paperCopy = new File(workDir, "paper.jar");
        Files.copy(cachedPaperJar.toPath(), paperCopy.toPath(), StandardCopyOption.REPLACE_EXISTING);
        Files.copy(cachedChunkyLatest.file.toPath(), new File(pluginsDir, cachedChunkyLatest.file.getName()).toPath(), StandardCopyOption.REPLACE_EXISTING);
        Files.copy(cachedFerriteCore.file.toPath(), new File(modsDir, cachedFerriteCore.file.getName()).toPath(), StandardCopyOption.REPLACE_EXISTING);
        File opsJson = new File(workDir, "ops.json");
        Files.write(opsJson.toPath(), "[]\n".getBytes(StandardCharsets.UTF_8));

        Map<String, String> baseline = FileIntegrityMonitor.computeCurrentHashes(workDir, pluginsDir, modsDir, paperCopy);
        assertTrue(baseline.size() >= 4);
        assertTrue(FileIntegrityMonitor.compare(baseline,
                FileIntegrityMonitor.computeCurrentHashes(workDir, pluginsDir, modsDir, paperCopy)).isClean());

        // Simulate out-of-band compromise on ops.json & rogue plugin drop
        Files.write(opsJson.toPath(), "[{\"name\":\"attacker\",\"level\":4}]\n".getBytes(StandardCharsets.UTF_8));
        Files.copy(cachedBrokenBukkitPluginJar.toPath(), new File(pluginsDir, "RogueBackdoor.jar").toPath(), StandardCopyOption.REPLACE_EXISTING);

        FileIntegrityMonitor.FimCheckResult fimRes = FileIntegrityMonitor.compare(baseline,
                FileIntegrityMonitor.computeCurrentHashes(workDir, pluginsDir, modsDir, paperCopy));
        assertFalse(fimRes.isClean());
        assertTrue(fimRes.modified.contains("ops.json"));
        assertTrue(fimRes.added.contains("plugins/RogueBackdoor.jar"));
    }

    /**
     * TEST 5 — Real Reproducible Lockfile ({@link LockfileManager}) across real Paper JAR + real Plugins + real Mods.
     */
    @Test
    void live05_realLockfileCapturesAndDetectsDriftOnRealServerPluginsAndMods(@TempDir Path tempDir) throws Exception {
        File workDir = tempDir.toFile();
        File pluginsDir = new File(workDir, "plugins");
        File modsDir = new File(workDir, "mods");
        pluginsDir.mkdirs();
        modsDir.mkdirs();

        File paperCopy = new File(workDir, "paper-1.21.4.jar");
        File chunkyDest = new File(pluginsDir, cachedChunkyLatest.file.getName());
        File sparkDest = new File(pluginsDir, cachedSparkLatest.file.getName());
        File ferriteDest = new File(modsDir, cachedFerriteCore.file.getName());
        File lithiumDest = new File(modsDir, cachedLithium.file.getName());

        Files.copy(cachedPaperJar.toPath(), paperCopy.toPath(), StandardCopyOption.REPLACE_EXISTING);
        Files.copy(cachedChunkyLatest.file.toPath(), chunkyDest.toPath(), StandardCopyOption.REPLACE_EXISTING);
        Files.copy(cachedSparkLatest.file.toPath(), sparkDest.toPath(), StandardCopyOption.REPLACE_EXISTING);
        Files.copy(cachedFerriteCore.file.toPath(), ferriteDest.toPath(), StandardCopyOption.REPLACE_EXISTING);
        Files.copy(cachedLithium.file.toPath(), lithiumDest.toPath(), StandardCopyOption.REPLACE_EXISTING);

        File lockFile = new File(workDir, "autoplug/autoplug-lock.json");
        LockfileManager.LockfileData captured = LockfileManager.captureAndWrite(
                paperCopy, pluginsDir, modsDir, "paper", MC_VERSION, lockFile);
        assertTrue(lockFile.isFile());
        assertNotNull(captured.serverExecutable);
        assertEquals(2, captured.plugins.size(), "Must lock both real plugins (Chunky, spark)");
        assertEquals(2, captured.mods.size(), "Must lock both real mods (FerriteCore, Lithium)");

        // Reload from disk and verify clean state
        LockfileManager.LockfileData reloaded = LockfileManager.read(lockFile);
        assertNotNull(reloaded);
        LockfileManager.VerificationReport clean = LockfileManager.verify(
                reloaded, LockfileManager.capture(paperCopy, pluginsDir, modsDir, "paper", MC_VERSION));
        assertTrue(clean.isClean());
        assertEquals(5, clean.matchedCount, "1 real server JAR + 2 real plugins + 2 real mods must all match SHA-256");

        // Drift: swap Chunky to older version & delete Lithium
        Files.copy(cachedChunkyOld.file.toPath(), chunkyDest.toPath(), StandardCopyOption.REPLACE_EXISTING);
        assertTrue(lithiumDest.delete());

        LockfileManager.VerificationReport drifted = LockfileManager.verify(
                reloaded, LockfileManager.capture(paperCopy, pluginsDir, modsDir, "paper", MC_VERSION));
        assertFalse(drifted.isClean());
        assertEquals(1, drifted.drifted.size(), "Modified real Chunky JAR must report as drifted");
        assertEquals(1, drifted.missing.size(), "Removed real Lithium JAR must report as missing");
    }

    /**
     * TEST 6 — Real PaperMC Live Safe-Stop ({@code save-all flush} confirmation) &amp; Live JDK {@code jcmd} Thread Dump.
     */
    @Test
    void live06_realPaperSafeStopConfirmationAndLiveJdkThreadDump(@TempDir Path tempDir) throws Exception {
        File workDir = tempDir.toFile();
        int port = findFreePort();
        initPaperWorkspace(workDir, port, true);

        // Install real Chunky so Paper boots with a real plugin
        File pluginsDir = new File(workDir, "plugins");
        pluginsDir.mkdirs();
        Files.copy(cachedChunkyLatest.file.toPath(),
                new File(pluginsDir, cachedChunkyLatest.file.getName()).toPath(),
                StandardCopyOption.REPLACE_EXISTING);

        // Enable Safe-Stop in safety.yml
        SafetyConfig safetyCfg = new SafetyConfig();
        safetyCfg.lockFile();
        safetyCfg.load();
        safetyCfg.safe_stop_enable.setValues("true");
        safetyCfg.safe_stop_save_command.setValues("save-all flush");
        safetyCfg.safe_stop_confirm_pattern.setValues("Saved the game");
        safetyCfg.safe_stop_wait_seconds.setValues("30");
        safetyCfg.save();
        safetyCfg.unlockFile();

        // Start REAL PaperMC 1.21.4 via Server.start()
        Server.start();
        assertTrue(Server.isRunning(), "Real PaperMC must be running");

        List<String> consoleLines = new CopyOnWriteArrayList<>();
        CountDownLatch readyLatch = new CountDownLatch(1);
        CountDownLatch savedLatch = new CountDownLatch(1);
        assertNotNull(Server.ASYNC_SERVER_IN);
        Server.ASYNC_SERVER_IN.listeners.add(line -> {
            consoleLines.add(line);
            if (line.contains("Done (")) readyLatch.countDown();
            if (line.contains("Saved the game")) savedLatch.countDown();
        });

        assertTrue(waitForServerReady(workDir, readyLatch, 150_000L), "Real PaperMC must reach Done (");

        // Capture a REAL JDK jcmd/jstack thread dump of the live running PaperMC JVM!
        Process proc = Server.getProcess();
        assertNotNull(proc);
        File dumpsDir = new File(workDir, "autoplug/logs/thread-dumps");
        File dumpFile = ServerWatchdog.captureThreadDump(proc.pid(), dumpsDir);
        assertNotNull(dumpFile, "ServerWatchdog must capture a real JDK thread dump for running PaperMC PID " + proc.pid());
        assertTrue(dumpFile.isFile() && dumpFile.length() > 1024L, "Real PaperMC thread dump must be non-empty");
        String dumpText = new String(Files.readAllBytes(dumpFile.toPath()), StandardCharsets.UTF_8);
        assertTrue(dumpText.contains("Server thread") || dumpText.contains("java.lang.Thread.State"),
                "Real PaperMC thread dump must contain live Minecraft JVM threads");

        // Execute Server.stop() -> Safe-Stop must send 'save-all flush' and receive 'Saved the game' from real PaperMC!
        Server.stop();
        assertFalse(Server.isRunning(), "Real PaperMC must stop cleanly");
        assertTrue(savedLatch.await(2, TimeUnit.SECONDS) || containsLine(consoleLines, "Saved the game"),
                "Real PaperMC must have confirmed 'Saved the game' in response to SafeStop's 'save-all flush'");
    }

    /**
     * TEST 7 — Real {@link TaskBackup} Integrity Verification + Size-Anomaly + Streaming AES-256-GCM Encryption
     * + {@code .backup decrypt} + Quarantine/Snapshot Exclusion on a real PaperMC server directory.
     */
    @Test
    void live07_realTaskBackupVerifyEncryptDecryptAndExclusionsOnRealPaperDir(@TempDir Path tempDir) throws Exception {
        File workDir = tempDir.toFile();
        int port = findFreePort();
        initPaperWorkspace(workDir, port, true);

        // Populate real Paper files, real Chunky plugin, realistic incompressible world region data,
        // PLUS quarantined JAR & snapshot directory that MUST be excluded from backups!
        File pluginsDir = new File(workDir, "plugins");
        pluginsDir.mkdirs();
        Files.copy(cachedChunkyLatest.file.toPath(),
                new File(pluginsDir, cachedChunkyLatest.file.getName()).toPath(),
                StandardCopyOption.REPLACE_EXISTING);

        File worldRegionDir = new File(workDir, "world/region");
        worldRegionDir.mkdirs();
        byte[] regionBytes = new byte[512 * 1024]; // 512 KB incompressible world chunk data
        new Random(1337L).nextBytes(regionBytes);
        File regionFile = new File(worldRegionDir, "r.0.0.mca");
        Files.write(regionFile.toPath(), regionBytes);
        Files.write(new File(workDir, "world/level.dat").toPath(), "REAL_WORLD_DAT".getBytes(StandardCharsets.UTF_8));

        File quarantineDir = new File(workDir, "autoplug/quarantine");
        quarantineDir.mkdirs();
        Files.write(new File(quarantineDir, "evil-quarantined.jar").toPath(), "DO_NOT_BACKUP_MALWARE".getBytes(StandardCharsets.UTF_8));

        File snapshotsDir = new File(workDir, "autoplug/snapshots/snap-001");
        snapshotsDir.mkdirs();
        Files.write(new File(snapshotsDir, "manifest.json").toPath(), "{}".getBytes(StandardCharsets.UTF_8));

        // Enable real BackupConfig (compress=true, cooldown=0, exclude=true)
        BackupConfig backupCfg = new BackupConfig();
        backupCfg.lockFile();
        backupCfg.load();
        backupCfg.backup.setValues("true");
        backupCfg.backup_compress.setValues("true");
        backupCfg.backup_cool_down.setValues("0");
        backupCfg.backup_upload.setValues("false");
        backupCfg.save();
        backupCfg.unlockFile();

        // Enable Backup Verification + AES-256-GCM Encryption + Delete Plaintext in safety.yml
        String passphrase = "LiveTest-AES256-GCM-Passphrase-2026!";
        SafetyConfig safetyCfg = new SafetyConfig();
        safetyCfg.lockFile();
        safetyCfg.load();
        safetyCfg.backup_verify_enable.setValues("true");
        safetyCfg.backup_verify_min_size_bytes.setValues("1024");
        safetyCfg.backup_verify_max_size_drop_percent.setValues("30");
        safetyCfg.backup_encryption_enable.setValues("true");
        safetyCfg.backup_encryption_passphrase.setValues(passphrase);
        safetyCfg.backup_encryption_delete_plaintext.setValues("true");
        safetyCfg.save();
        safetyCfg.unlockFile();

        // Run REAL TaskBackup #1 (full server with 512KB world + real Paper JAR + real Chunky JAR)
        MyBThreadManager mgr1 = new UtilsTasks().createManagerAndPrinter();
        TaskBackup task1 = new TaskBackup("LiveBackup1", mgr1.manager);
        task1.ignoreCooldown = true;
        task1.start();
        while (!task1.isFinished() || task1.isAlive()) Thread.sleep(200);

        File backupsDir = new File(workDir, "autoplug/backups");
        File[] encFiles = backupsDir.listFiles((d, n) -> n.endsWith(".zip.apenc"));
        File[] plainZips = backupsDir.listFiles((d, n) -> n.endsWith(".zip"));
        assertNotNull(encFiles);
        assertEquals(1, encFiles.length, "Real TaskBackup must produce exactly 1 encrypted .zip.apenc archive");
        assertTrue(plainZips == null || plainZips.length == 0,
                "Plaintext .zip must be deleted when delete-plaintext-after-encrypt=true");

        // Verify TaskBackup.listBackupEntries recognizes encrypted .zip.apenc
        List<File> listed = TaskBackup.listBackupEntries(backupsDir);
        assertEquals(1, listed.size());
        assertEquals(encFiles[0].getName(), listed.get(0).getName());

        // Decrypt using AutoPlug's real CLI command `.backup decrypt`!
        File decryptedZip = new File(workDir, "restored-backup.zip");
        assertTrue(Commands.execute(".backup decrypt \"" + encFiles[0].getAbsolutePath()
                + "\" \"" + decryptedZip.getAbsolutePath() + "\""));
        assertTrue(decryptedZip.isFile() && decryptedZip.length() > 500_000L,
                "Decrypted backup ZIP must exist and contain full Paper + world data");

        // Inspect real decrypted ZIP entries: must contain paper.jar & world/level.dat, MUST NOT contain quarantine/snapshots!
        boolean hasPaper = false;
        boolean hasWorldDat = false;
        boolean hasChunky = false;
        boolean hasQuarantine = false;
        boolean hasSnapshots = false;
        try (ZipFile zf = new ZipFile(decryptedZip)) {
            Enumeration<? extends ZipEntry> entries = zf.entries();
            while (entries.hasMoreElements()) {
                String entryName = entries.nextElement().getName().replace('\\', '/');
                if (entryName.endsWith("paper-1.21.4.jar")) hasPaper = true;
                if (entryName.endsWith("world/level.dat")) hasWorldDat = true;
                if (entryName.contains("Chunky")) hasChunky = true;
                if (entryName.contains("autoplug/quarantine")) hasQuarantine = true;
                if (entryName.contains("autoplug/snapshots")) hasSnapshots = true;
            }
        }
        assertTrue(hasPaper, "Decrypted backup must contain real paper-1.21.4.jar");
        assertTrue(hasWorldDat, "Decrypted backup must contain world/level.dat");
        assertTrue(hasChunky, "Decrypted backup must contain real Chunky plugin JAR");
        assertFalse(hasQuarantine, "Backup must NEVER archive autoplug/quarantine malware JARs");
        assertFalse(hasSnapshots, "Backup must exclude autoplug/snapshots");

        // Verify size-drop anomaly warning when world & server binaries suddenly vanish (>95% drop) before Backup #2
        assertTrue(decryptedZip.delete(), "Remove decrypted archive from workDir before Backup #2");
        assertTrue(regionFile.delete());
        assertTrue(new File(workDir, "paper-1.21.4.jar").delete());
        FileUtils.deleteQuietly(new File(workDir, "cache"));
        FileUtils.deleteQuietly(new File(workDir, "versions"));
        FileUtils.deleteQuietly(new File(workDir, "libraries"));
        // Age encrypted backup #1 slightly and rename so backup #2 gets a distinct filename
        File agedBackup1 = new File(backupsDir, "2026-01-01-00.00-BACKUP.zip.apenc");
        assertTrue(encFiles[0].renameTo(agedBackup1));
        agedBackup1.setLastModified(System.currentTimeMillis() - 60_000L);

        // Temporarily disable encryption for backup #2 so size drop is compared directly against backup #1
        safetyCfg.lockFile();
        safetyCfg.load();
        safetyCfg.backup_encryption_enable.setValues("false");
        safetyCfg.save();
        safetyCfg.unlockFile();

        MyBThreadManager mgr2 = new UtilsTasks().createManagerAndPrinter();
        TaskBackup task2 = new TaskBackup("LiveBackup2", mgr2.manager);
        task2.ignoreCooldown = true;
        task2.start();
        while (!task2.isFinished() || task2.isAlive()) Thread.sleep(200);

        boolean foundSizeAnomaly = false;
        for (BWarning w : task2.getWarnings()) {
            String msg = (w.getExtraInfo() != null ? w.getExtraInfo() : "")
                    + " " + (w.getException() != null && w.getException().getMessage() != null ? w.getException().getMessage() : "");
            if (msg.contains("Size anomaly")) {
                foundSizeAnomaly = true;
            }
        }
        assertTrue(foundSizeAnomaly, "TaskBackup #2 must emit a [BackupVerify] Size anomaly warning after dramatic shrinkage");
    }

    /**
     * TEST 8 — Real PaperMC 1.21.4 Old-&gt;New Plugin Upgrade ({@code ViaVersion 5.2.0 -> 5.13.x}) &amp;
     * Full Embedded Git Feature Verification:
     * <ol>
     *     <li>Boots REAL PaperMC 1.21.4 with REAL OLD ViaVersion (Dec 2024) so the old plugin generates its authentic old {@code plugins/ViaVersion/config.yml}.</li>
     *     <li>Captures pre-update embedded Git baseline (with a pre-existing root {@code ./.git/HEAD} to prove zero interference).</li>
     *     <li>Upgrades JAR to REAL LATEST ViaVersion (2026) and re-boots REAL PaperMC via {@link Server#start()}.</li>
     *     <li>Verifies {@link ConfigGitTracker} auto-commits &amp; reports the genuine plugin-driven config schema migration on {@code Done (}, writes {@code config-diff-*.log}, and extracts real added/changed keys.</li>
     *     <li>Exercises EVERY embedded Git feature live: uncommitted working diff ({@code .config status} &amp; {@code .config diff}), live {@code rcon.password} secret redaction, manual {@code .config commit}, deleted-file detection, single-file {@code .config restore}, and full-snapshot {@code .config restore}.</li>
     * </ol>
     */
    @Test
    void live08_realPaperOldToNewViaVersionUpgradeExercisesAllEmbeddedGitFeatures(@TempDir Path tempDir) throws Exception {
        File workDir = tempDir.toFile();
        int port = findFreePort();
        initPaperWorkspace(workDir, port, true);

        // Pre-existing user root ./.git MUST remain completely untouched!
        File userRootGit = new File(workDir, ".git");
        assertTrue(userRootGit.mkdirs());
        File userRootHead = new File(userRootGit, "HEAD");
        Files.write(userRootHead.toPath(), "ref: refs/heads/admin-prod-repo\n".getBytes(StandardCharsets.UTF_8));

        // Enable embedded Git config tracking in safety.yml
        SafetyConfig safetyCfg = new SafetyConfig();
        safetyCfg.lockFile();
        safetyCfg.load();
        safetyCfg.config_git_enable.setValues("true");
        safetyCfg.config_git_report_after_boot.setValues("true");
        safetyCfg.config_git_boot_settle_seconds.setValues("2");
        safetyCfg.save();
        safetyCfg.unlockFile();
        ConfigGitTracker.reloadFromConfig();

        // Phase 1: Boot REAL PaperMC 1.21.4 with REAL OLD ViaVersion (e.g. 5.2.0 from Dec 2024)
        File pluginsDir = new File(workDir, "plugins");
        pluginsDir.mkdirs();
        File oldViaJar = new File(pluginsDir, "ViaVersion-" + cachedViaOld.version + ".jar");
        Files.copy(cachedViaOld.file.toPath(), oldViaJar.toPath(), StandardCopyOption.REPLACE_EXISTING);

        Server.start();
        assertTrue(Server.isRunning(), "Real PaperMC with OLD ViaVersion must start");
        CountDownLatch boot1Ready = new CountDownLatch(1);
        assertNotNull(Server.ASYNC_SERVER_IN);
        Server.ASYNC_SERVER_IN.listeners.add(line -> {
            if (line.contains("Done (")) boot1Ready.countDown();
        });
        assertTrue(waitForServerReady(workDir, boot1Ready, 150_000L), "Real PaperMC with OLD ViaVersion must reach Done (");
        Server.stop();
        assertFalse(Server.isRunning());

        File viaCfg = new File(pluginsDir, "ViaVersion/config.yml");
        assertTrue(viaCfg.isFile() && viaCfg.length() > 500L,
                "OLD ViaVersion " + cachedViaOld.version + " must have generated its real config.yml");
        String oldViaCfgContent = new String(Files.readAllBytes(viaCfg.toPath()), StandardCharsets.UTF_8);
        File serverProps = new File(workDir, "server.properties");
        String baselinePropsContent = new String(Files.readAllBytes(serverProps.toPath()), StandardCharsets.UTF_8);

        // Phase 2: Record pre-update baseline & upgrade JAR to REAL LATEST ViaVersion (2 years newer!)
        ConfigGitTracker.recordPreUpdateBaselineIfEnabled(
                "PluginsUpdater",
                Collections.singletonList("Plugin:ViaVersion " + cachedViaOld.version + "->" + cachedSparkLatest.version));

        ConfigGitTracker.ConfigOptions opts = ConfigGitTracker.ConfigOptions.fromConfig(workDir);
        List<ConfigGitTracker.CommitSummary> preHistory = ConfigGitTracker.listHistory(opts.repoDir, 10);
        assertEquals(1, preHistory.size(), "Baseline pre-update commit must exist");
        String baselineShort = preHistory.get(0).shortId;

        assertTrue(oldViaJar.delete());
        File newViaJar = new File(pluginsDir, "ViaVersion-" + cachedSparkLatest.version + ".jar");
        Files.copy(cachedSparkLatest.file.toPath(), newViaJar.toPath(), StandardCopyOption.REPLACE_EXISTING);

        // Phase 3: Boot REAL PaperMC 1.21.4 with REAL NEW ViaVersion -> genuine config schema migration!
        Server.start();
        assertTrue(Server.isRunning(), "Real PaperMC with NEW ViaVersion must start");
        CountDownLatch boot2Ready = new CountDownLatch(1);
        assertNotNull(Server.ASYNC_SERVER_IN);
        Server.ASYNC_SERVER_IN.listeners.add(line -> {
            if (line.contains("Done (")) boot2Ready.countDown();
        });
        assertTrue(waitForServerReady(workDir, boot2Ready, 150_000L), "Real PaperMC with NEW ViaVersion must reach Done (");

        long deadline = System.currentTimeMillis() + 30_000L;
        List<ConfigGitTracker.CommitSummary> postHistory = preHistory;
        while (System.currentTimeMillis() < deadline) {
            postHistory = ConfigGitTracker.listHistory(opts.repoDir, 10);
            if (postHistory.size() >= 2) break;
            Thread.sleep(500);
        }
        Server.stop();
        assertFalse(Server.isRunning());

        assertTrue(postHistory.size() >= 2,
                "Embedded Git must auto-commit real ViaVersion " + cachedViaOld.version + " -> " + cachedSparkLatest.version + " config migration");

        ConfigGitTracker.DiffReport migrationDiff = ConfigGitTracker.inspectCommitDiff(opts.repoDir, postHistory.get(0).commitId);
        assertNotNull(migrationDiff);
        ConfigGitTracker.FileChange viaChange = null;
        for (ConfigGitTracker.FileChange fc : migrationDiff.fileChanges) {
            if ("plugins/ViaVersion/config.yml".equals(fc.path)) viaChange = fc;
        }
        assertNotNull(viaChange, "Embedded Git must detect REAL ViaVersion config.yml migration between "
                + cachedViaOld.version + " and " + cachedSparkLatest.version + "!");
        assertEquals("MODIFIED", viaChange.changeType);
        assertTrue(viaChange.addedLines > 0, "Real ViaVersion upgrade must add genuine new config lines");
        assertFalse(viaChange.addedKeys.isEmpty() && viaChange.changedKeys.isEmpty(),
                "Semantic diff must report real keys migrated by ViaVersion");

        File logsDir = new File(workDir, "autoplug/logs");
        File[] diffLogs = logsDir.listFiles((d, n) -> n.startsWith("config-diff-") && n.endsWith(".log"));
        assertNotNull(diffLogs);
        assertTrue(diffLogs.length >= 1, "Must write saved config-diff report log");
        String savedLog = new String(Files.readAllBytes(diffLogs[0].toPath()), StandardCharsets.UTF_8);
        assertTrue(savedLog.contains("plugins/ViaVersion/config.yml"));

        String migratedViaCfgContent = new String(Files.readAllBytes(viaCfg.toPath()), StandardCharsets.UTF_8);
        assertNotEquals(oldViaCfgContent, migratedViaCfgContent,
                "Real ViaVersion 5.2.0 vs latest must genuinely differ on disk");

        // Phase 4: Test ALL remaining Git features live (including ALL real Paper server & per-world configs!):
        // Verify Paper's real server configs (bukkit.yml, spigot.yml, commands.yml, permissions.yml,
        // config/paper-global.yml, config/paper-world-defaults.yml, world/paper-world.yml, ops.json, whitelist.json)
        // are ALL tracked automatically inside embedded Git (while world/region/*.mca chunks are excluded!)
        for (String realServerCfg : Arrays.asList(
                "server.properties", "bukkit.yml", "spigot.yml", "commands.yml", "permissions.yml",
                "config/paper-global.yml", "config/paper-world-defaults.yml",
                "world/paper-world.yml", "ops.json", "whitelist.json")) {
            assertTrue(new File(opts.repoDir, realServerCfg).isFile(),
                    "Embedded Git must automatically track real PaperMC server config: " + realServerCfg);
        }
        assertFalse(new File(opts.repoDir, "world/region").exists(),
                "Embedded Git must NEVER mirror world/region chunk directories");

        // 4a) Uncommitted working-tree diff across server.properties (with rcon.password redaction) + spigot.yml + world/paper-world.yml
        File spigotYml = new File(workDir, "spigot.yml");
        File paperWorldYml = new File(workDir, "world/paper-world.yml");
        String baselineSpigotYml = new String(Files.readAllBytes(spigotYml.toPath()), StandardCharsets.UTF_8);
        String baselinePaperWorldYml = new String(Files.readAllBytes(paperWorldYml.toPath()), StandardCharsets.UTF_8);

        String updatedProps = baselinePropsContent + "rcon.password=LivePaperRconTopSecret2026!\n";
        Files.write(serverProps.toPath(), updatedProps.getBytes(StandardCharsets.UTF_8));
        Files.write(spigotYml.toPath(), (baselineSpigotYml + "\n# admin-tuning: true\n").getBytes(StandardCharsets.UTF_8));
        Files.write(paperWorldYml.toPath(), (baselinePaperWorldYml + "\n# per-world-tuning: enabled\n").getBytes(StandardCharsets.UTF_8));

        ConfigGitTracker.DiffReport workingDiff = ConfigGitTracker.inspectWorkingDiff(workDir, opts);
        assertTrue(workingDiff.hasChanges());
        assertEquals(3, workingDiff.fileChanges.size(),
                "Working diff must detect changes across server.properties, spigot.yml, and world/paper-world.yml");
        assertFalse(workingDiff.redactedUnifiedDiff.contains("LivePaperRconTopSecret2026!"),
                "Working diff must redact rcon.password");
        assertTrue(workingDiff.redactedUnifiedDiff.contains("<REDACTED>"));
        assertTrue(Commands.execute(".config status"));
        assertTrue(Commands.execute(".config diff"));

        // 4b) Manual commit & commit diff & history
        assertTrue(Commands.execute(".config commit Manual RCON and server config update"));
        List<ConfigGitTracker.CommitSummary> afterManual = ConfigGitTracker.listHistory(opts.repoDir, 10);
        assertEquals(postHistory.size() + 1, afterManual.size());
        String manualCommitShort = afterManual.get(0).shortId;
        ConfigGitTracker.DiffReport manualCommitDiff = ConfigGitTracker.inspectCommitDiff(opts.repoDir, manualCommitShort);
        assertNotNull(manualCommitDiff);
        assertFalse(manualCommitDiff.redactedUnifiedDiff.contains("LivePaperRconTopSecret2026!"));
        assertTrue(Commands.execute(".config history 10"));
        assertTrue(Commands.execute(".config diff " + manualCommitShort));

        // 4c) Deleted config file detection + recovery from Git!
        assertTrue(viaCfg.delete());
        assertTrue(Commands.execute(".config commit Accidental deletion of ViaVersion config"));
        List<ConfigGitTracker.CommitSummary> afterDelete = ConfigGitTracker.listHistory(opts.repoDir, 10);
        ConfigGitTracker.DiffReport delDiff = ConfigGitTracker.inspectCommitDiff(opts.repoDir, afterDelete.get(0).commitId);
        assertNotNull(delDiff);
        boolean sawDeleted = false;
        for (ConfigGitTracker.FileChange fc : delDiff.fileChanges) {
            if ("plugins/ViaVersion/config.yml".equals(fc.path) && "DELETED".equals(fc.changeType)) sawDeleted = true;
        }
        assertTrue(sawDeleted, "Embedded Git must track DELETED config files");

        // 4d) Single-file restore from baseline (restores old ViaVersion config while keeping updated server.properties!)
        assertTrue(Commands.execute(".config restore " + baselineShort + " plugins/ViaVersion/config.yml"));
        assertEquals(oldViaCfgContent, new String(Files.readAllBytes(viaCfg.toPath()), StandardCharsets.UTF_8),
                "Single-file restore must recover exact pre-update ViaVersion 5.2.0 config.yml");
        assertTrue(new String(Files.readAllBytes(serverProps.toPath()), StandardCharsets.UTF_8)
                        .contains("LivePaperRconTopSecret2026!"),
                "Single-file restore must NOT clobber unrelated server.properties");

        // 4e) Full-snapshot restore (no file arg -> restores ALL tracked server & plugin configs back to baseline!)
        assertTrue(Commands.execute(".config restore " + baselineShort));
        assertEquals(baselinePropsContent, new String(Files.readAllBytes(serverProps.toPath()), StandardCharsets.UTF_8),
                "Full restore must revert server.properties back to pre-update baseline");
        assertEquals(baselineSpigotYml, new String(Files.readAllBytes(spigotYml.toPath()), StandardCharsets.UTF_8),
                "Full restore must revert spigot.yml back to pre-update baseline");
        assertEquals(baselinePaperWorldYml, new String(Files.readAllBytes(paperWorldYml.toPath()), StandardCharsets.UTF_8),
                "Full restore must revert world/paper-world.yml back to pre-update baseline");
        assertEquals(oldViaCfgContent, new String(Files.readAllBytes(viaCfg.toPath()), StandardCharsets.UTF_8));

        // 4f) Pre-existing user root ./.git/HEAD was NEVER touched!
        assertEquals("ref: refs/heads/admin-prod-repo\n",
                new String(Files.readAllBytes(userRootHead.toPath()), StandardCharsets.UTF_8));
    }

    /**
     * TEST 9 — Real Fabric 1.21.4 Old-&gt;New Mod Upgrade ({@code Simple Voice Chat 2.5.26 -> 2.6.x}):
     * Boots REAL Fabric 1.21.4 with REAL OLD Simple Voice Chat (Dec 2024) so the mod creates its real
     * {@code config/voicechat/voicechat-server.properties}, captures the embedded Git pre-update baseline,
     * upgrades to REAL LATEST Simple Voice Chat (2026), re-boots Fabric via {@link Server#start()}, and
     * proves {@link ConfigGitTracker} tracks &amp; reports the authentic Fabric mod config migration and
     * restores it cleanly via {@code .config restore}.
     */
    @Test
    void live09_realFabricOldToNewVoiceChatModUpgradeTracksRealModConfigMigration(@TempDir Path tempDir) throws Exception {
        File workDir = tempDir.toFile();
        int port = findFreePort();
        initFabricWorkspace(workDir, port);

        // Enable embedded Git config tracking in safety.yml
        SafetyConfig safetyCfg = new SafetyConfig();
        safetyCfg.lockFile();
        safetyCfg.load();
        safetyCfg.config_git_enable.setValues("true");
        safetyCfg.config_git_report_after_boot.setValues("true");
        safetyCfg.config_git_boot_settle_seconds.setValues("2");
        safetyCfg.save();
        safetyCfg.unlockFile();
        ConfigGitTracker.reloadFromConfig();

        // Phase 1: Boot REAL Fabric 1.21.4 with REAL OLD Simple Voice Chat (2.5.26, Dec 2024) + Lithium
        File modsDir = new File(workDir, "mods");
        modsDir.mkdirs();
        File oldVcJar = new File(modsDir, "voicechat-" + cachedVoiceChatOld.version + ".jar");
        Files.copy(cachedVoiceChatOld.file.toPath(), oldVcJar.toPath(), StandardCopyOption.REPLACE_EXISTING);
        Files.copy(cachedLithium.file.toPath(), new File(modsDir, cachedLithium.file.getName()).toPath(), StandardCopyOption.REPLACE_EXISTING);

        Server.start();
        assertTrue(Server.isRunning(), "Real Fabric with OLD Simple Voice Chat must start");
        CountDownLatch boot1Ready = new CountDownLatch(1);
        assertNotNull(Server.ASYNC_SERVER_IN);
        Server.ASYNC_SERVER_IN.listeners.add(line -> {
            if (line.contains("Done (")) boot1Ready.countDown();
        });
        assertTrue(waitForServerReady(workDir, boot1Ready, 150_000L), "Real Fabric with OLD Simple Voice Chat must reach Done (");
        Server.stop();
        assertFalse(Server.isRunning());

        File vcProps = new File(workDir, "config/voicechat/voicechat-server.properties");
        assertTrue(vcProps.isFile() && vcProps.length() > 200L,
                "OLD Simple Voice Chat " + cachedVoiceChatOld.version + " must have generated real config/voicechat/voicechat-server.properties");
        String oldVcPropsContent = new String(Files.readAllBytes(vcProps.toPath()), StandardCharsets.UTF_8);

        // Phase 2: Capture pre-update baseline & upgrade JAR to REAL LATEST Simple Voice Chat (2026)
        ConfigGitTracker.recordPreUpdateBaselineIfEnabled(
                "ModsUpdater",
                Collections.singletonList("Mod:SimpleVoiceChat " + cachedVoiceChatOld.version + "->" + cachedVoiceChatLatest.version));

        ConfigGitTracker.ConfigOptions opts = ConfigGitTracker.ConfigOptions.fromConfig(workDir);
        List<ConfigGitTracker.CommitSummary> preHistory = ConfigGitTracker.listHistory(opts.repoDir, 10);
        assertEquals(1, preHistory.size());
        String baselineShort = preHistory.get(0).shortId;

        assertTrue(oldVcJar.delete());
        File newVcJar = new File(modsDir, "voicechat-" + cachedVoiceChatLatest.version + ".jar");
        Files.copy(cachedVoiceChatLatest.file.toPath(), newVcJar.toPath(), StandardCopyOption.REPLACE_EXISTING);

        // Phase 3: Re-boot REAL Fabric 1.21.4 with NEW Simple Voice Chat -> real mod config migration!
        Server.start();
        assertTrue(Server.isRunning(), "Real Fabric with NEW Simple Voice Chat must start");
        CountDownLatch boot2Ready = new CountDownLatch(1);
        assertNotNull(Server.ASYNC_SERVER_IN);
        Server.ASYNC_SERVER_IN.listeners.add(line -> {
            if (line.contains("Done (")) boot2Ready.countDown();
        });
        assertTrue(waitForServerReady(workDir, boot2Ready, 150_000L), "Real Fabric with NEW Simple Voice Chat must reach Done (");

        long deadline = System.currentTimeMillis() + 30_000L;
        List<ConfigGitTracker.CommitSummary> postHistory = preHistory;
        while (System.currentTimeMillis() < deadline) {
            postHistory = ConfigGitTracker.listHistory(opts.repoDir, 10);
            if (postHistory.size() >= 2) break;
            Thread.sleep(500);
        }
        Server.stop();
        assertFalse(Server.isRunning());

        assertTrue(postHistory.size() >= 2,
                "Embedded Git must auto-commit real Fabric mod config migration ("
                        + cachedVoiceChatOld.version + " -> " + cachedVoiceChatLatest.version + ")");

        ConfigGitTracker.DiffReport modDiff = ConfigGitTracker.inspectCommitDiff(opts.repoDir, postHistory.get(0).commitId);
        assertNotNull(modDiff);
        boolean foundVoiceChatCfg = false;
        for (ConfigGitTracker.FileChange fc : modDiff.fileChanges) {
            if (fc.path.startsWith("config/voicechat/")) {
                foundVoiceChatCfg = true;
            }
        }
        assertTrue(foundVoiceChatCfg,
                "Embedded Git must detect REAL config/voicechat/* migration on Fabric mod upgrade!");

        // Verify .config restore cleanly restores the 2024 Voice Chat config
        assertTrue(Commands.execute(".config restore " + baselineShort + " config/voicechat/voicechat-server.properties"));
        assertEquals(oldVcPropsContent, new String(Files.readAllBytes(vcProps.toPath()), StandardCharsets.UTF_8),
                ".config restore must revert real Fabric mod config back to 2024 pre-update baseline");
    }

    // ========================================================================================================
    // Workspace Bootstrap & Real Upstream Artifact Download Helpers
    // ========================================================================================================

    private void switchWorkingDir(File workDir) {
        System.setProperty("user.dir", workDir.getAbsolutePath());
        GD.WORKING_DIR = workDir;
        ConMain dummyCon = new ConMain();
        dummyCon.isDone = true;
        Main.CON = dummyCon;
        PostUpdateHealthMonitor.invalidateCache();
    }

    private void initPaperWorkspace(File workDir, int port, boolean disableAutoUpdaters) throws Exception {
        switchWorkingDir(workDir);
        // Copy real Paper JAR + link/copy pre-warmed Paperclip cache/libraries/versions so boot takes ~10-15s
        File paperDest = new File(workDir, "paper-1.21.4.jar");
        Files.copy(cachedPaperJar.toPath(), paperDest.toPath(), StandardCopyOption.REPLACE_EXISTING);
        for (String preWarmedDir : Arrays.asList("cache", "libraries", "versions")) {
            File src = new File(cachedPaperWarmDir, preWarmedDir);
            if (src.isDirectory()) {
                copyDirectoryHardlinkJars(src.toPath(), new File(workDir, preWarmedDir).toPath());
            }
        }

        Files.write(new File(workDir, "eula.txt").toPath(), "eula=true\n".getBytes(StandardCharsets.UTF_8));
        writeBaseServerProperties(new File(workDir, "server.properties"), port);
        configureAutoPlugForRealServer(workDir, "\"" + resolveCurrentJavaBin() + "\" -Xmx1G -jar paper-1.21.4.jar nogui", disableAutoUpdaters);
    }

    private void initFabricWorkspace(File workDir, int port) throws Exception {
        switchWorkingDir(workDir);
        File fabricDest = new File(workDir, "fabric-server-mc.1.21.4.jar");
        Files.copy(cachedFabricJar.toPath(), fabricDest.toPath(), StandardCopyOption.REPLACE_EXISTING);
        for (String preWarmedDir : Arrays.asList(".fabric", "libraries")) {
            File src = new File(cachedFabricWarmDir, preWarmedDir);
            if (src.isDirectory()) {
                copyDirectoryHardlinkJars(src.toPath(), new File(workDir, preWarmedDir).toPath());
            }
        }
        File vanillaServerJar = new File(cachedFabricWarmDir, "server.jar");
        if (vanillaServerJar.isFile()) {
            Files.copy(vanillaServerJar.toPath(), new File(workDir, "server.jar").toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        File launcherProps = new File(cachedFabricWarmDir, "fabric-server-launcher.properties");
        if (launcherProps.isFile()) {
            Files.copy(launcherProps.toPath(), new File(workDir, "fabric-server-launcher.properties").toPath(), StandardCopyOption.REPLACE_EXISTING);
        }

        Files.write(new File(workDir, "eula.txt").toPath(), "eula=true\n".getBytes(StandardCharsets.UTF_8));
        writeBaseServerProperties(new File(workDir, "server.properties"), port);
        configureAutoPlugForRealServer(workDir, "\"" + resolveCurrentJavaBin() + "\" -Xmx1G -jar fabric-server-mc.1.21.4.jar nogui", true);
    }

    private static void writeBaseServerProperties(File propsFile, int port) throws IOException {
        String content = "server-port=" + port + "\n"
                + "server-ip=127.0.0.1\n"
                + "online-mode=false\n"
                + "level-type=minecraft\\:flat\n"
                + "generator-settings={\"biome\"\\:\"minecraft\\:plains\",\"layers\"\\:[{\"block\"\\:\"minecraft\\:bedrock\",\"height\"\\:1}]}\n"
                + "view-distance=2\n"
                + "simulation-distance=2\n"
                + "spawn-monsters=false\n"
                + "spawn-animals=false\n"
                + "spawn-npcs=false\n"
                + "enable-rcon=false\n"
                + "enable-query=false\n"
                + "max-players=5\n";
        Files.write(propsFile.toPath(), content.getBytes(StandardCharsets.UTF_8));
    }

    private static void configureAutoPlugForRealServer(File workDir, String startCommand, boolean disableAllTasks) throws Exception {
        LoggerConfig loggerCfg = new LoggerConfig();
        loggerCfg.lockFile();
        loggerCfg.load();
        loggerCfg.live_tasks.setValues("false");
        loggerCfg.color_server_log.setValues("false");
        loggerCfg.save();
        loggerCfg.unlockFile();

        GeneralConfig generalCfg = new GeneralConfig();
        generalCfg.lockFile();
        generalCfg.load();
        generalCfg.autoplug_auto_stop.setValues("false");
        generalCfg.autoplug_target_software.setValues("MINECRAFT_SERVER");
        generalCfg.server_start_command.setValues(startCommand);
        generalCfg.server_restart_on_crash.setValues("false");
        generalCfg.save();
        generalCfg.unlockFile();

        if (disableAllTasks) {
            UpdaterConfig updaterCfg = new UpdaterConfig();
            updaterCfg.lockFile();
            updaterCfg.load();
            updaterCfg.self_updater.setValues("false");
            updaterCfg.java_updater.setValues("false");
            updaterCfg.server_updater.setValues("false");
            updaterCfg.plugins_updater.setValues("false");
            updaterCfg.mods_updater.setValues("false");
            updaterCfg.save();
            updaterCfg.unlockFile();

            BackupConfig backupCfg = new BackupConfig();
            backupCfg.lockFile();
            backupCfg.load();
            backupCfg.backup.setValues("false");
            backupCfg.save();
            backupCfg.unlockFile();

            RestarterConfig restarterCfg = new RestarterConfig();
            restarterCfg.lockFile();
            restarterCfg.load();
            restarterCfg.c_restarter_enabled.setValues("false");
            restarterCfg.restarter_enabled.setValues("false");
            restarterCfg.save();
            restarterCfg.unlockFile();
        }
    }

    private static File downloadLatestPaperJar(String mcVersion) throws Exception {
        File dest = new File(CACHE_ROOT, "paper-" + mcVersion + ".jar");
        if (dest.isFile() && dest.length() > 5_000_000L) return dest;

        JsonObject latest = httpGetJson("https://fill.papermc.io/v3/projects/paper/versions/" + mcVersion + "/builds/latest")
                .getAsJsonObject();
        JsonObject app = latest.getAsJsonObject("downloads").getAsJsonObject("server:default");
        String downloadUrl = app.get("url").getAsString();
        String expectedSha256 = app.getAsJsonObject("checksums").get("sha256").getAsString();

        downloadFile(downloadUrl, dest);
        assertEquals(expectedSha256.toLowerCase(Locale.ROOT),
                SupplyChainSecurityGate.sha256(dest).toLowerCase(Locale.ROOT),
                "Downloaded PaperMC JAR SHA-256 must match official PaperMC Fill v3 checksum");
        return dest;
    }

    private static File ensurePaperPreWarmed(File paperJar) throws Exception {
        File warmDir = new File(CACHE_ROOT, "paper-warm-" + MC_VERSION);
        File marker = new File(warmDir, ".warmed");
        if (marker.isFile() && new File(warmDir, "libraries").isDirectory()) {
            return warmDir;
        }
        if (!warmDir.exists()) warmDir.mkdirs();
        Files.copy(paperJar.toPath(), new File(warmDir, paperJar.getName()).toPath(), StandardCopyOption.REPLACE_EXISTING);
        Files.write(new File(warmDir, "eula.txt").toPath(), "eula=true\n".getBytes(StandardCharsets.UTF_8));
        writeBaseServerProperties(new File(warmDir, "server.properties"), findFreePort());

        System.out.println("[LiveSafety] Pre-warming real PaperMC " + MC_VERSION + " bundler once...");
        bootOnceAndStop(warmDir, Arrays.asList(resolveCurrentJavaBin(), "-Xmx1G", "-jar", paperJar.getName(), "nogui"), 240);
        Files.write(marker.toPath(), "ok\n".getBytes(StandardCharsets.UTF_8));
        return warmDir;
    }

    private static File downloadLatestFabricServerJar(String mcVersion) throws Exception {
        File dest = new File(CACHE_ROOT, "fabric-server-mc." + mcVersion + ".jar");
        if (dest.isFile() && dest.length() > 50_000L) return dest;

        JsonArray loaders = httpGetJson("https://meta.fabricmc.net/v2/versions/loader/" + mcVersion).getAsJsonArray();
        String loaderVer = loaders.get(0).getAsJsonObject().getAsJsonObject("loader").get("version").getAsString();
        JsonArray installers = httpGetJson("https://meta.fabricmc.net/v2/versions/installer").getAsJsonArray();
        String installerVer = installers.get(0).getAsJsonObject().get("version").getAsString();

        String url = "https://meta.fabricmc.net/v2/versions/loader/" + mcVersion + "/" + loaderVer + "/" + installerVer + "/server/jar";
        downloadFile(url, dest);
        return dest;
    }

    private static File ensureFabricPreWarmed(File fabricJar) throws Exception {
        File warmDir = new File(CACHE_ROOT, "fabric-warm-" + MC_VERSION);
        File marker = new File(warmDir, ".warmed");
        if (marker.isFile() && new File(warmDir, ".fabric").isDirectory() && new File(warmDir, "libraries").isDirectory()) {
            return warmDir;
        }
        if (!warmDir.exists()) warmDir.mkdirs();
        Files.copy(fabricJar.toPath(), new File(warmDir, fabricJar.getName()).toPath(), StandardCopyOption.REPLACE_EXISTING);
        Files.write(new File(warmDir, "eula.txt").toPath(), "eula=true\n".getBytes(StandardCharsets.UTF_8));
        writeBaseServerProperties(new File(warmDir, "server.properties"), findFreePort());

        System.out.println("[LiveSafety] Pre-warming real Fabric " + MC_VERSION + " server launcher once...");
        bootOnceAndStop(warmDir, Arrays.asList(resolveCurrentJavaBin(), "-Xmx1G", "-jar", fabricJar.getName(), "nogui"), 240);
        Files.write(marker.toPath(), "ok\n".getBytes(StandardCharsets.UTF_8));
        return warmDir;
    }

    private static void bootOnceAndStop(File dir, List<String> cmd, int timeoutSec) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(dir);
        pb.redirectErrorStream(true);
        Process p = pb.start();
        CountDownLatch ready = new CountDownLatch(1);
        List<String> tail = Collections.synchronizedList(new ArrayList<String>());
        Thread reader = new Thread(() -> {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (tail.size() > 80) tail.remove(0);
                    tail.add(line);
                    if (line.contains("Done (")) ready.countDown();
                }
            } catch (IOException ignored) {
            }
        });
        reader.setDaemon(true);
        reader.start();

        boolean ok = ready.await(timeoutSec, TimeUnit.SECONDS);
        try {
            OutputStream os = p.getOutputStream();
            os.write(("stop" + System.lineSeparator()).getBytes(StandardCharsets.UTF_8));
            os.flush();
        } catch (Exception ignored) {
        }
        if (!p.waitFor(30, TimeUnit.SECONDS)) {
            p.destroyForcibly();
            p.waitFor(10, TimeUnit.SECONDS);
        }
        reader.join(2000);
        assertTrue(ok, "Pre-warm real server failed to reach 'Done ('. Last lines:\n" + String.join("\n", tail));
    }

    private static List<ArtifactDownload> fetchModrinthOldestAndNewest(String projectId, String displayName,
                                                                       String loader, String mcVersion,
                                                                       String ext) throws Exception {
        ModrinthAPI api = new ModrinthAPI();
        JsonArray versions = api.versionsFor(projectId, mcVersion, loader);
        List<ArtifactDownload> out = new ArrayList<>();
        if (versions == null || versions.size() == 0) return out;
        ArtifactDownload newest = downloadModrinthVersionObj(versions.get(0).getAsJsonObject(), displayName, ext);
        if (newest != null) out.add(newest);
        if (versions.size() >= 2) {
            ArtifactDownload oldest = downloadModrinthVersionObj(versions.get(versions.size() - 1).getAsJsonObject(), displayName, ext);
            if (oldest != null && (newest == null || !oldest.version.equals(newest.version))) {
                out.add(oldest);
            }
        }
        return out;
    }

    private static ArtifactDownload downloadModrinthVersionObj(JsonObject ver, String displayName, String ext) throws Exception {
        String verNum = ver.get("version_number").getAsString();
        JsonObject primaryFile = null;
        for (JsonElement fel : ver.getAsJsonArray("files")) {
            JsonObject f = fel.getAsJsonObject();
            String fname = f.get("filename").getAsString();
            if (!fname.toLowerCase(Locale.ROOT).endsWith(ext)) continue;
            primaryFile = f;
            if (f.has("primary") && f.get("primary").getAsBoolean()) break;
        }
        if (primaryFile == null) return null;
        String fname = primaryFile.get("filename").getAsString();
        String url = primaryFile.get("url").getAsString();
        JsonObject hashes = primaryFile.getAsJsonObject("hashes");
        String sha512 = hashes != null && hashes.has("sha512") ? hashes.get("sha512").getAsString() : null;
        String sha1 = hashes != null && hashes.has("sha1") ? hashes.get("sha1").getAsString() : null;
        long publishedMs = ver.has("date_published")
                ? ReleaseMaturityGate.parseTimestampMs(ver.get("date_published").getAsString()) : -1L;

        File dest = new File(CACHE_ROOT, "artifacts/" + displayName + "-" + fname);
        if (!dest.isFile() || (sha512 != null && !sha512.equalsIgnoreCase(SupplyChainSecurityGate.computeHash(dest, "SHA-512")))) {
            downloadFile(url, dest);
        }
        return new ArtifactDownload(displayName, verNum, dest, sha512, sha1, null, publishedMs);
    }

    private static List<ArtifactDownload> fetchModrinthVersions(String projectId, String displayName,
                                                                String loader, String mcVersion,
                                                                String ext, int maxCount) throws Exception {
        ModrinthAPI api = new ModrinthAPI();
        JsonArray versions = api.versionsFor(projectId, mcVersion, loader);
        List<ArtifactDownload> out = new ArrayList<>();
        Set<String> seenVersions = new HashSet<>();
        for (JsonElement el : versions) {
            if (out.size() >= maxCount) break;
            JsonObject ver = el.getAsJsonObject();
            String verNum = ver.get("version_number").getAsString();
            if (!seenVersions.add(verNum)) continue;
            JsonObject primaryFile = null;
            for (JsonElement fel : ver.getAsJsonArray("files")) {
                JsonObject f = fel.getAsJsonObject();
                String fname = f.get("filename").getAsString();
                if (!fname.toLowerCase(Locale.ROOT).endsWith(ext)) continue;
                primaryFile = f;
                if (f.has("primary") && f.get("primary").getAsBoolean()) break;
            }
            if (primaryFile == null) continue;
            String fname = primaryFile.get("filename").getAsString();
            String url = primaryFile.get("url").getAsString();
            JsonObject hashes = primaryFile.getAsJsonObject("hashes");
            String sha512 = hashes != null && hashes.has("sha512") ? hashes.get("sha512").getAsString() : null;
            String sha1 = hashes != null && hashes.has("sha1") ? hashes.get("sha1").getAsString() : null;
            long publishedMs = ver.has("date_published")
                    ? ReleaseMaturityGate.parseTimestampMs(ver.get("date_published").getAsString()) : -1L;

            File dest = new File(CACHE_ROOT, "artifacts/" + displayName + "-" + fname);
            if (!dest.isFile() || (sha512 != null && !sha512.equalsIgnoreCase(SupplyChainSecurityGate.computeHash(dest, "SHA-512")))) {
                downloadFile(url, dest);
            }
            out.add(new ArtifactDownload(displayName, verNum, dest, sha512, sha1, null, publishedMs));
        }
        return out;
    }

    private static ArtifactDownload fetchRealModrinthDatapack(String mcVersion) throws Exception {
        ModrinthAPI api = new ModrinthAPI();
        JsonArray hits = api.searchProjects("fast leaf decay", "datapack", mcVersion, null, "downloads", 10);
        for (JsonElement el : hits) {
            JsonObject hit = el.getAsJsonObject();
            String projectId = hit.get("project_id").getAsString();
            String title = hit.get("title").getAsString();
            JsonArray versions = api.versionsMatching(projectId, mcVersion, "datapack");
            SearchResult sr = TaskDatapacksUpdater.selectDatapackZip(versions, null);
            if (sr.type == SearchResult.Type.UPDATE_AVAILABLE && sr.downloadUrl != null && sr.fileName != null) {
                File dest = new File(CACHE_ROOT, "artifacts/dp-" + sr.fileName);
                if (!dest.isFile() || (sr.sha512 != null && !sr.sha512.equalsIgnoreCase(SupplyChainSecurityGate.computeHash(dest, "SHA-512")))) {
                    downloadFile(sr.downloadUrl, dest);
                }
                if (TaskDatapacksUpdater.isValidDatapackZip(dest)) {
                    return new ArtifactDownload(title, sr.latestVersion, dest, sr.sha512, sr.sha1, null, sr.releaseTimestampMs);
                }
            }
        }
        return null;
    }

    /**
     * Compiles a real Bukkit/Paper {@code JavaPlugin} JAR whose {@code onEnable()} throws a real
     * {@link NoSuchMethodError} when loaded by PaperMC 1.21.4 (compiled against a compile-only stub,
     * packaging only the plugin class + {@code plugin.yml}).
     */
    private static File compileRealBrokenBukkitPlugin(File outputJar) throws Exception {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler, "JDK javac compiler is required for LiveProAdminSafetyIntegrationTest");

        File buildDir = new File(CACHE_ROOT, "broken-plugin-build");
        FileUtils.deleteQuietly(buildDir);
        File srcStub = new File(buildDir, "src/org/bukkit/plugin/java/JavaPlugin.java");
        File srcPlugin = new File(buildDir, "src/com/autoplug/livetest/BrokenCanaryPlugin.java");
        File classesDir = new File(buildDir, "classes");
        srcStub.getParentFile().mkdirs();
        srcPlugin.getParentFile().mkdirs();
        classesDir.mkdirs();

        String stubCode = "package org.bukkit.plugin.java;\n"
                + "public abstract class JavaPlugin {\n"
                + "    public void onEnable() {}\n"
                + "}\n";
        String pluginCode = "package com.autoplug.livetest;\n"
                + "import org.bukkit.plugin.java.JavaPlugin;\n"
                + "public final class BrokenCanaryPlugin extends JavaPlugin {\n"
                + "    @Override\n"
                + "    public void onEnable() {\n"
                + "        throw new NoSuchMethodError(\"Simulated incompatible Paper API call in BrokenCanaryPlugin\");\n"
                + "    }\n"
                + "}\n";
        Files.write(srcStub.toPath(), stubCode.getBytes(StandardCharsets.UTF_8));
        Files.write(srcPlugin.toPath(), pluginCode.getBytes(StandardCharsets.UTF_8));

        int rc = compiler.run(null, null, null,
                "-d", classesDir.getAbsolutePath(),
                "--release", "17",
                srcStub.getAbsolutePath(),
                srcPlugin.getAbsolutePath());
        assertEquals(0, rc, "Compiling real BrokenCanaryPlugin must succeed");

        File compiledClass = new File(classesDir, "com/autoplug/livetest/BrokenCanaryPlugin.class");
        assertTrue(compiledClass.isFile());

        String pluginYml = "name: BrokenCanaryPlugin\n"
                + "version: '2.0.0'\n"
                + "main: com.autoplug.livetest.BrokenCanaryPlugin\n"
                + "api-version: '1.21'\n";

        if (outputJar.getParentFile() != null) outputJar.getParentFile().mkdirs();
        try (JarOutputStream jos = new JarOutputStream(new FileOutputStream(outputJar))) {
            jos.putNextEntry(new JarEntry("plugin.yml"));
            jos.write(pluginYml.getBytes(StandardCharsets.UTF_8));
            jos.closeEntry();

            jos.putNextEntry(new JarEntry("com/autoplug/livetest/BrokenCanaryPlugin.class"));
            jos.write(Files.readAllBytes(compiledClass.toPath()));
            jos.closeEntry();
        }
        return outputJar;
    }

    private static boolean waitForServerReady(File workDir, CountDownLatch latch, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        File latestLog = new File(workDir, "logs/latest.log");
        while (System.currentTimeMillis() < deadline) {
            if (latch.await(1, TimeUnit.SECONDS)) return true;
            if (latestLog.isFile()) {
                String content = new String(Files.readAllBytes(latestLog.toPath()), StandardCharsets.UTF_8);
                if (content.contains("Done (")) return true;
            }
        }
        return false;
    }

    private static boolean containsLine(List<String> lines, String needle) {
        for (String l : lines) {
            if (l != null && l.contains(needle)) return true;
        }
        return false;
    }

    private static JsonElement httpGetJson(String urlStr) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(15_000);
        conn.setReadTimeout(30_000);
        conn.setRequestProperty("User-Agent", USER_AGENT);
        conn.setRequestProperty("Accept", "application/json");
        try {
            int code = conn.getResponseCode();
            if (code != 200) throw new IOException("HTTP " + code + " from " + urlStr);
            try (InputStream in = conn.getInputStream();
                 InputStreamReader r = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                return JsonParser.parseReader(r);
            }
        } finally {
            conn.disconnect();
        }
    }

    private static void downloadFile(String urlStr, File dest) throws IOException {
        if (dest.getParentFile() != null) dest.getParentFile().mkdirs();
        File tmp = new File(dest.getAbsolutePath() + ".part");
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(15_000);
        conn.setReadTimeout(60_000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", USER_AGENT);
        try {
            int code = conn.getResponseCode();
            if (code != 200) throw new IOException("Download HTTP " + code + " for " + urlStr);
            try (InputStream in = new BufferedInputStream(conn.getInputStream(), 65536);
                 OutputStream out = new BufferedOutputStream(new FileOutputStream(tmp), 65536)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            }
            Files.move(tmp.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } finally {
            conn.disconnect();
            if (tmp.exists()) tmp.delete();
        }
    }

    private static void copyDirectoryHardlinkJars(Path source, Path target) throws IOException {
        Files.walk(source).forEach(src -> {
            try {
                Path rel = source.relativize(src);
                Path dst = target.resolve(rel);
                if (Files.isDirectory(src)) {
                    Files.createDirectories(dst);
                } else {
                    if (dst.getParent() != null) Files.createDirectories(dst.getParent());
                    String name = src.getFileName().toString().toLowerCase(Locale.ROOT);
                    if (name.endsWith(".jar")) {
                        try {
                            Files.deleteIfExists(dst);
                            Files.createLink(dst, src);
                            return;
                        } catch (Exception ignored) {
                        }
                    }
                    Files.copy(src, dst, StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    private static String resolveCurrentJavaBin() {
        boolean win = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        return new File(new File(System.getProperty("java.home"), "bin"), win ? "java.exe" : "java").getAbsolutePath();
    }

    private static int findFreePort() throws IOException {
        try (ServerSocket ss = new ServerSocket(0)) {
            int p = ss.getLocalPort();
            // Ensure port + 1000 stays valid (<= 65535) for staging offset tests
            return (p > 60000) ? (30000 + (p % 20000)) : p;
        }
    }
}
