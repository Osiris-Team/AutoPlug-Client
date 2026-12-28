package com.osiris.autoplug.client.safety;

import com.osiris.autoplug.client.configs.SafetyConfig;
import com.osiris.autoplug.client.tasks.updater.search.SearchResult;
import com.osiris.autoplug.client.utils.GD;
import com.osiris.autoplug.client.utils.MaliciousJarScanner;
import com.osiris.autoplug.client.utils.io.AsyncInputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class ProAdminSafetySuiteTest {

    @TempDir
    Path tempDir;

    private String originalUserDir;
    private File originalWorkingDir;

    @BeforeEach
    void setUp() {
        originalUserDir = System.getProperty("user.dir");
        originalWorkingDir = GD.WORKING_DIR;
        System.setProperty("user.dir", tempDir.toAbsolutePath().toString());
        GD.WORKING_DIR = tempDir.toFile();
    }

    @AfterEach
    void tearDown() {
        FileIntegrityMonitor.stop();
        ServerWatchdog.stop();
        PostUpdateHealthMonitor.invalidateCache();
        System.setProperty("user.dir", originalUserDir);
        GD.WORKING_DIR = originalWorkingDir;
    }

    @Test
    void safetyConfigDefaultsAllFeaturesDisabledAndSetsSevenDayMaturity() throws Exception {
        SafetyConfig cfg = new SafetyConfig();
        assertFalse(cfg.staging_enable.asBoolean(), "staging must be disabled by default");
        assertFalse(cfg.snapshots_enable.asBoolean(), "snapshots must be disabled by default");
        assertFalse(cfg.auto_rollback_enable.asBoolean(), "auto-rollback must be disabled by default");
        assertFalse(cfg.release_maturity_enable.asBoolean(), "release-maturity must be disabled by default");
        assertEquals(168, cfg.release_maturity_min_age_hours.asInt(), "min-release-age-hours default must be 168h (7 days)");
        assertFalse(cfg.verify_hashes_enable.asBoolean(), "verify-hashes must be disabled by default");
        assertFalse(cfg.malware_scan_enable.asBoolean(), "malware-scan must be disabled by default");
        assertFalse(cfg.fim_enable.asBoolean(), "FIM must be disabled by default");
        assertFalse(cfg.lockfile_enable.asBoolean(), "lockfile must be disabled by default");
        assertFalse(cfg.safe_stop_enable.asBoolean(), "safe-stop must be disabled by default");
        assertFalse(cfg.watchdog_enable.asBoolean(), "freeze-watchdog must be disabled by default");
        assertFalse(cfg.backup_verify_enable.asBoolean(), "backup verify must be disabled by default");
        assertFalse(cfg.backup_encryption_enable.asBoolean(), "backup encryption must be disabled by default");
    }

    @Test
    void releaseMaturityGateEnforcesSevenDayDefaultAndParsesTimestamps() {
        long now = 1_750_000_000_000L;
        long oneDayAgo = now - (24L * 3600_000L);
        long eightDaysAgo = now - (192L * 3600_000L);

        // Disabled -> always allowed
        assertTrue(ReleaseMaturityGate.evaluate("Vault", "2.0", oneDayAgo, false, 168, true, now).allowed);

        // Enabled (168h = 7d) -> 24h release deferred, 192h release allowed
        ReleaseMaturityGate.Decision deferred = ReleaseMaturityGate.evaluate("Vault", "2.0", oneDayAgo, true, 168, true, now);
        assertFalse(deferred.allowed);
        assertEquals(24L, deferred.ageHours);
        assertTrue(deferred.reason.contains("168h"));

        ReleaseMaturityGate.Decision approved = ReleaseMaturityGate.evaluate("Vault", "2.0", eightDaysAgo, true, 168, true, now);
        assertTrue(approved.allowed);
        assertEquals(192L, approved.ageHours);

        // Unknown publish date respects allowUnknownDate
        assertTrue(ReleaseMaturityGate.evaluate("Vault", "2.0", -1L, true, 168, true, now).allowed);
        assertFalse(ReleaseMaturityGate.evaluate("Vault", "2.0", -1L, true, 168, false, now).allowed);

        // Timestamp parsing (ISO-8601 & epoch seconds)
        assertTrue(ReleaseMaturityGate.parseTimestampMs("2026-01-15T10:20:30Z") > 0L);
        assertEquals(1_700_000_000_000L, ReleaseMaturityGate.parseTimestampMs("1700000000"));
        assertEquals(-1L, ReleaseMaturityGate.parseTimestampMs("not-a-date"));
    }

    @Test
    void supplyChainGateVerifiesHashesDetectsMalwareIocsAndQuarantines() throws Exception {
        File quarantineDir = tempDir.resolve("autoplug/quarantine").toFile();

        // 1. Clean JAR + valid SHA-256
        File cleanJar = createSyntheticJar(tempDir.resolve("GoodPlugin.jar").toFile(),
                "com/example/GoodPlugin.class", Arrays.asList("java/lang/Object", "HelloWorld"));
        SearchResult srOk = new SearchResult(null, SearchResult.Type.UPDATE_AVAILABLE, "1.0", "", ".jar", null, null, false);
        srOk.sha256 = SupplyChainSecurityGate.sha256(cleanJar);

        SupplyChainSecurityGate.GateResult okRes = SupplyChainSecurityGate.inspect(
                cleanJar, "GoodPlugin", srOk, true, true, 60, true, quarantineDir);
        assertTrue(okRes.allowed);
        assertNull(okRes.quarantinedFile);

        // 2. Hash mismatch -> blocked & quarantined
        SearchResult srTampered = new SearchResult(null, SearchResult.Type.UPDATE_AVAILABLE, "1.0", "", ".jar", null, null, false);
        srTampered.sha256 = "0000000000000000000000000000000000000000000000000000000000000000";
        SupplyChainSecurityGate.GateResult hashFail = SupplyChainSecurityGate.inspect(
                cleanJar, "GoodPlugin", srTampered, true, false, 60, true, quarantineDir);
        assertFalse(hashFail.allowed);
        assertNotNull(hashFail.quarantinedFile);
        assertTrue(hashFail.quarantinedFile.isFile());

        // 3. Synthetic malicious JAR with fractureiser IoC + credential exfiltration
        File badJar = createSyntheticJar(tempDir.resolve("EvilPlugin.jar").toFile(),
                "com/evil/Loader.class",
                Arrays.asList("https://dl.mcas.gg/stage0", "https://discord.com/api/webhooks/123", "autoplug/general.yml"));
        SupplyChainSecurityGate.GateResult malRes = SupplyChainSecurityGate.inspect(
                badJar, "EvilPlugin", null, false, true, 60, true, quarantineDir);
        assertFalse(malRes.allowed);
        assertNotNull(malRes.quarantinedFile);
        assertNotNull(malRes.scanReport);
        boolean foundFractureiser = false;
        boolean foundCredExfil = false;
        for (MaliciousJarScanner.Finding f : malRes.scanReport.findings) {
            if ("FRACTUREISER_IOC".equals(f.ruleId)) foundFractureiser = true;
            if ("CREDENTIAL_EXFIL".equals(f.ruleId)) foundCredExfil = true;
        }
        assertTrue(foundFractureiser, "Must flag FRACTUREISER_IOC");
        assertTrue(foundCredExfil, "Must flag CREDENTIAL_EXFIL");
    }

    @Test
    void snapshotManagerCapturesRestoresAndPrunesAndHealthMonitorTracksCrashes() throws Exception {
        File pluginsDir = tempDir.resolve("plugins").toFile();
        pluginsDir.mkdirs();
        File oldJar = new File(pluginsDir, "Vault-1.0.jar");
        Files.write(oldJar.toPath(), "OLD_VAULT_BINARY".getBytes(StandardCharsets.UTF_8));
        File cfgDir = new File(pluginsDir, "Vault");
        cfgDir.mkdirs();
        File cfgFile = new File(cfgDir, "config.yml");
        Files.write(cfgFile.toPath(), "economy: original\n".getBytes(StandardCharsets.UTF_8));

        File newJar = new File(pluginsDir, "Vault-LATEST-[2.0].jar");
        File snapshotsRoot = tempDir.resolve("autoplug/snapshots").toFile();
        UpdateSnapshotManager mgr = new UpdateSnapshotManager(snapshotsRoot, 2, true);

        UpdateSnapshotManager.SnapshotManifest manifest = mgr.beginSnapshot("PluginsUpdater");
        mgr.captureBeforeReplace(manifest, "PLUGIN", "Vault", "1.0", "2.0", oldJar, newJar);
        // Simulate update install + config mutation
        assertTrue(oldJar.delete());
        Files.write(newJar.toPath(), "NEW_BROKEN_VAULT".getBytes(StandardCharsets.UTF_8));
        Files.write(cfgFile.toPath(), "economy: corrupted\n".getBytes(StandardCharsets.UTF_8));
        mgr.finalizeSnapshot(manifest);

        // Arm PostUpdateHealthMonitor & verify crash/fatal-log logic
        long now = 1_750_000_000_000L;
        PostUpdateHealthMonitor.armForSnapshot(snapshotsRoot, manifest.id, now);
        assertTrue(PostUpdateHealthMonitor.isFatalUpdateErrorLine("java.lang.NoSuchMethodError: org.bukkit.Foo.bar()V"));
        assertFalse(PostUpdateHealthMonitor.recordCrashAndShouldRollback(snapshotsRoot, 180, 2, now + 10_000L));
        assertTrue(PostUpdateHealthMonitor.recordCrashAndShouldRollback(snapshotsRoot, 180, 2, now + 20_000L));

        // Execute rollback
        UpdateSnapshotManager.RollbackResult rb = mgr.rollback(manifest.id);
        assertTrue(rb.success);
        assertEquals(1, rb.restoredFiles);
        assertEquals(1, rb.removedNewFiles);
        assertFalse(newJar.exists(), "Updated JAR must be removed on rollback");
        assertTrue(oldJar.isFile(), "Original JAR must be restored");
        assertEquals("OLD_VAULT_BINARY", new String(Files.readAllBytes(oldJar.toPath()), StandardCharsets.UTF_8));
        assertEquals("economy: original\n", new String(Files.readAllBytes(cfgFile.toPath()), StandardCharsets.UTF_8));
        assertEquals("ROLLED_BACK", mgr.loadManifest(manifest.id).healthStatus);

        // Verify window expiry marks snapshot healthy and clears pending marker
        PostUpdateHealthMonitor.armForSnapshot(snapshotsRoot, manifest.id, now);
        assertFalse(PostUpdateHealthMonitor.recordCrashAndShouldRollback(snapshotsRoot, 60, 1, now + 120_000L));
        assertNull(PostUpdateHealthMonitor.loadPendingState(snapshotsRoot));
        assertEquals("VERIFIED_HEALTHY", mgr.loadManifest(manifest.id).healthStatus);
    }

    @Test
    void stagingManagerIsolatesBrokenPluginAndApprovesHealthyOneWithRealSubprocess() throws Exception {
        File workDir = tempDir.toFile();
        File pluginsDir = new File(workDir, "plugins");
        pluginsDir.mkdirs();
        File worldDir = new File(workDir, "world");
        worldDir.mkdirs();
        Files.write(new File(worldDir, "level.dat").toPath(), "HUGE_WORLD".getBytes(StandardCharsets.UTF_8));
        File prodProps = new File(workDir, "server.properties");
        String originalProps = "server-port=25565\nonline-mode=true\n";
        Files.write(prodProps.toPath(), originalProps.getBytes(StandardCharsets.UTF_8));
        File prodPluginCfgDir = new File(pluginsDir, "GoodPlugin");
        prodPluginCfgDir.mkdirs();
        File prodPluginCfg = new File(prodPluginCfgDir, "config.yml");
        String originalPluginCfg = "prod-only-value: intact\n";
        Files.write(prodPluginCfg.toPath(), originalPluginCfg.getBytes(StandardCharsets.UTF_8));

        // Pre-existing baseline warning in production logs/latest.log should be ignored by baseline diff
        File logsDir = new File(workDir, "logs");
        logsDir.mkdirs();
        Files.write(new File(logsDir, "latest.log").toPath(),
                "[12:00:00 ERROR]: LegacyPlugin harmless pre-existing error\n".getBytes(StandardCharsets.UTF_8));

        File downloadsDir = new File(workDir, "autoplug/downloads");
        downloadsDir.mkdirs();
        File goodDl = new File(downloadsDir, "GoodPlugin-[2.0].jar");
        File badDl = new File(downloadsDir, "BrokenPlugin-[2.0].jar");
        Files.write(goodDl.toPath(), "GOOD".getBytes(StandardCharsets.UTF_8));
        Files.write(badDl.toPath(), "BAD".getBytes(StandardCharsets.UTF_8));

        StagingManager.CandidateUpdate goodCand = new StagingManager.CandidateUpdate(
                "PLUGIN", "GoodPlugin", "2.0", goodDl, null, new File(pluginsDir, "GoodPlugin-[2.0].jar"), "plugins");
        StagingManager.CandidateUpdate badCand = new StagingManager.CandidateUpdate(
                "PLUGIN", "BrokenPlugin", "2.0", badDl, null, new File(pluginsDir, "BrokenPlugin-[2.0].jar"), "plugins");

        StagingManager.StagingOptions opts = new StagingManager.StagingOptions();
        opts.timeoutSeconds = 20;
        opts.soakSeconds = 1;
        opts.copyWorld = false;
        opts.isolateOnFailure = true;
        opts.baselineLogDiff = true;
        opts.customCommand = buildDummyServerCommand();

        StagingManager.BatchVerificationResult vr = StagingManager.verifyBatch(
                workDir, Arrays.asList(goodCand, badCand), opts);

        assertEquals(1, vr.approved.size(), "GoodPlugin should be approved after isolation");
        assertEquals("GoodPlugin", vr.approved.get(0).name);
        assertEquals(1, vr.rejected.size(), "BrokenPlugin should be rejected");
        assertEquals("BrokenPlugin", vr.rejected.get(0).name);
        assertNotNull(vr.rejectionReasons.get("BrokenPlugin"));
        // Verify staging NEVER mutated production server.properties or plugin configs via hardlinks!
        assertEquals(originalProps, new String(Files.readAllBytes(prodProps.toPath()), StandardCharsets.UTF_8),
                "Production server.properties must remain completely untouched by staging overrides");
        assertEquals(originalPluginCfg, new String(Files.readAllBytes(prodPluginCfg.toPath()), StandardCharsets.UTF_8),
                "Production plugin config must remain isolated from mutations inside staging");
    }

    @Test
    void lockfileAndFimDetectDriftAndTampering() throws Exception {
        File workDir = tempDir.toFile();
        File serverJar = new File(workDir, "paper.jar");
        File pluginsDir = new File(workDir, "plugins");
        File modsDir = new File(workDir, "mods");
        pluginsDir.mkdirs();
        modsDir.mkdirs();
        File plA = new File(pluginsDir, "Essentials.jar");
        File opsJson = new File(workDir, "ops.json");
        Files.write(serverJar.toPath(), "PAPER_1".getBytes(StandardCharsets.UTF_8));
        Files.write(plA.toPath(), "ESSENTIALS_1".getBytes(StandardCharsets.UTF_8));
        Files.write(opsJson.toPath(), "[]".getBytes(StandardCharsets.UTF_8));

        // Lockfile capture & clean verify
        File lockFile = new File(workDir, "autoplug/autoplug-lock.json");
        LockfileManager.LockfileData expected = LockfileManager.captureAndWrite(
                serverJar, pluginsDir, modsDir, "paper", "1.21.4", lockFile);
        assertTrue(lockFile.isFile());
        LockfileManager.VerificationReport cleanRep = LockfileManager.verify(
                expected, LockfileManager.capture(serverJar, pluginsDir, modsDir, "paper", "1.21.4"));
        assertTrue(cleanRep.isClean());
        assertEquals(2, cleanRep.matchedCount);

        // FIM baseline
        Map<String, String> fimBaseline = FileIntegrityMonitor.computeCurrentHashes(workDir, pluginsDir, modsDir, serverJar);

        // Simulate out-of-band tampering
        Files.write(plA.toPath(), "ESSENTIALS_TAMPERED".getBytes(StandardCharsets.UTF_8));
        Files.write(new File(pluginsDir, "Rogue.jar").toPath(), "ROGUE".getBytes(StandardCharsets.UTF_8));
        Files.write(opsJson.toPath(), "[{\"name\":\"hacker\"}]".getBytes(StandardCharsets.UTF_8));

        LockfileManager.VerificationReport driftRep = LockfileManager.verify(
                expected, LockfileManager.capture(serverJar, pluginsDir, modsDir, "paper", "1.21.4"));
        assertFalse(driftRep.isClean());
        assertEquals(1, driftRep.drifted.size());
        assertEquals(1, driftRep.extra.size());

        Map<String, String> fimCurrent = FileIntegrityMonitor.computeCurrentHashes(workDir, pluginsDir, modsDir, serverJar);
        FileIntegrityMonitor.FimCheckResult fimRes = FileIntegrityMonitor.compare(fimBaseline, fimCurrent);
        assertFalse(fimRes.isClean());
        assertTrue(fimRes.modified.contains("ops.json"));
        assertTrue(fimRes.added.contains("plugins/Rogue.jar"));
    }

    @Test
    void watchdogSafeStopConfirmsSaveAndDetectsHangLogs() throws Exception {
        assertTrue(ServerWatchdog.isHangLogLine("[12:00:00 ERROR]: The server has not responded for 10 seconds!"));
        assertTrue(ServerWatchdog.isHangLogLine("A single server tick took 60.00 seconds"));
        assertFalse(ServerWatchdog.isHangLogLine("[12:00:00 INFO]: Player joined the game"));

        PipedOutputStream pipeOut = new PipedOutputStream();
        PipedInputStream pipeIn = new PipedInputStream(pipeOut);
        AsyncInputStream asyncIn = new AsyncInputStream(pipeIn);

        AtomicReference<String> sentCmd = new AtomicReference<>();
        boolean confirmed = ServerWatchdog.performSafeStopSave(asyncIn, cmd -> {
            sentCmd.set(cmd);
            try {
                pipeOut.write("[12:00:01 INFO]: Saved the game\n".getBytes(StandardCharsets.UTF_8));
                pipeOut.flush();
            } catch (IOException ignored) {
            }
        }, "save-all flush", "Saved the game", 5);

        assertTrue(confirmed);
        assertEquals("save-all flush", sentCmd.get());
        pipeOut.close();
        pipeIn.close();
    }

    @Test
    void backupSafetyVerifiesArchivesDetectsAnomalyAndEncryptsDecryptsAes256Gcm() throws Exception {
        File backupsDir = tempDir.resolve("autoplug/backups").toFile();
        backupsDir.mkdirs();

        // Previous large incompressible backup (~20 KB)
        byte[] largePayload = new byte[20_000];
        new Random(42L).nextBytes(largePayload);
        File prevZip = createZipWithPayload(new File(backupsDir, "2026-12-27-BACKUP.zip"), "world.dat", largePayload);
        prevZip.setLastModified(System.currentTimeMillis() - 60_000L);

        // New much smaller backup (~500 B compressed -> triggers >40% size drop anomaly warning)
        byte[] smallPayload = "tiny world payload".getBytes(StandardCharsets.UTF_8);
        File smallZip = createZipWithPayload(new File(backupsDir, "2026-12-28-BACKUP.zip"), "world.dat", smallPayload);

        BackupSafetyService.VerificationResult vr = BackupSafetyService.verifyBackup(smallZip, backupsDir, 100, 40);
        assertTrue(vr.valid);
        assertEquals(1, vr.entriesVerified);
        assertFalse(vr.warnings.isEmpty(), "Must warn about dramatic size drop vs previous backup");

        // Corrupted ZIP rejected
        File corruptZip = new File(backupsDir, "corrupt-BACKUP.zip");
        Files.write(corruptZip.toPath(), "NOT_A_VALID_ZIP_BYTES".getBytes(StandardCharsets.UTF_8));
        BackupSafetyService.VerificationResult badVr = BackupSafetyService.verifyBackup(corruptZip, backupsDir, 10, 40);
        assertFalse(badVr.valid);
        assertNotNull(badVr.error);

        // AES-256-GCM encryption & decryption round-trip
        File encFile = new File(backupsDir, "2026-12-28-BACKUP.zip.apenc");
        char[] pass = "SuperSecret-ProAdmin-Passphrase-2026!".toCharArray();
        BackupSafetyService.encryptFile(smallZip, encFile, pass);
        assertTrue(encFile.isFile());

        File decFile = new File(backupsDir, "decrypted.zip");
        BackupSafetyService.decryptFile(encFile, decFile, pass);
        assertArrayEquals(Files.readAllBytes(smallZip.toPath()), Files.readAllBytes(decFile.toPath()));

        // Wrong passphrase must fail authentication
        File wrongOut = new File(backupsDir, "wrong.zip");
        assertThrows(Exception.class, () ->
                BackupSafetyService.decryptFile(encFile, wrongOut, "WrongPassphrase".toCharArray()));
        assertFalse(wrongOut.exists(), "Failed decrypt must not leave partial output file");

        // Tampered ciphertext must fail GCM tag verification
        byte[] tampered = Files.readAllBytes(encFile.toPath());
        tampered[tampered.length - 1] ^= (byte) 0xFF;
        File tamperedFile = new File(backupsDir, "tampered.zip.apenc");
        Files.write(tamperedFile.toPath(), tampered);
        assertThrows(Exception.class, () ->
                BackupSafetyService.decryptFile(tamperedFile, wrongOut, pass));

        // Verify TaskBackup retention listing includes encrypted .zip.apenc files
        List<File> listed = com.osiris.autoplug.client.tasks.backup.TaskBackup.listBackupEntries(backupsDir);
        boolean foundEnc = false;
        for (File f : listed) {
            if (f.getName().equals("2026-12-28-BACKUP.zip.apenc")) foundEnc = true;
        }
        assertTrue(foundEnc, "TaskBackup.listBackupEntries must include .zip.apenc archives for retention pruning");
    }

    @Test
    void multiUpdaterSnapshotsStackAndRollbackInReverseOrder() throws Exception {
        File serverJar = tempDir.resolve("paper.jar").toFile();
        File pluginsDir = tempDir.resolve("plugins").toFile();
        pluginsDir.mkdirs();
        File oldPlugin = new File(pluginsDir, "Core-1.0.jar");
        File newPlugin = new File(pluginsDir, "Core-LATEST-[2.0].jar");
        Files.write(serverJar.toPath(), "PAPER_OLD".getBytes(StandardCharsets.UTF_8));
        Files.write(oldPlugin.toPath(), "CORE_OLD".getBytes(StandardCharsets.UTF_8));

        File snapshotsRoot = tempDir.resolve("autoplug/snapshots").toFile();
        UpdateSnapshotManager mgr = new UpdateSnapshotManager(snapshotsRoot, 10, true);

        // Snapshot 1: ServerUpdater
        UpdateSnapshotManager.SnapshotManifest s1 = mgr.beginSnapshot("ServerUpdater");
        mgr.captureBeforeReplace(s1, "SERVER", "paper", "100", "101", serverJar, serverJar);
        Files.write(serverJar.toPath(), "PAPER_NEW".getBytes(StandardCharsets.UTF_8));
        mgr.finalizeSnapshot(s1);

        // Snapshot 2: PluginsUpdater in the same startup cycle
        UpdateSnapshotManager.SnapshotManifest s2 = mgr.beginSnapshot("PluginsUpdater");
        mgr.captureBeforeReplace(s2, "PLUGIN", "Core", "1.0", "2.0", oldPlugin, newPlugin);
        assertTrue(oldPlugin.delete());
        Files.write(newPlugin.toPath(), "CORE_NEW".getBytes(StandardCharsets.UTF_8));
        mgr.finalizeSnapshot(s2);

        long now = 1_750_000_000_000L;
        PostUpdateHealthMonitor.armForSnapshot(snapshotsRoot, s1.id, now);
        PostUpdateHealthMonitor.armForSnapshot(snapshotsRoot, s2.id, now + 5_000L);

        PostUpdateHealthMonitor.PendingState pending = PostUpdateHealthMonitor.loadPendingState(snapshotsRoot);
        assertNotNull(pending);
        assertEquals(Arrays.asList(s1.id, s2.id), pending.getEffectiveSnapshotIds(),
                "Multiple snapshots armed in one startup cycle must stack instead of overwriting");

        assertTrue(PostUpdateHealthMonitor.rollbackAllReverse(mgr, pending.getEffectiveSnapshotIds()));
        assertEquals("PAPER_OLD", new String(Files.readAllBytes(serverJar.toPath()), StandardCharsets.UTF_8));
        assertTrue(oldPlugin.isFile());
        assertEquals("CORE_OLD", new String(Files.readAllBytes(oldPlugin.toPath()), StandardCharsets.UTF_8));
        assertFalse(newPlugin.exists());
    }

    @Test
    void datapackMetadataMcpPolicyAndCustomSubdirResolutionWorkCleanly() throws Exception {
        // 1. Datapack Modrinth metadata populates releaseTimestampMs + sha512/sha1
        String json = "[{\"version_number\":\"2.1.0\",\"date_published\":\"2026-01-10T08:00:00Z\","
                + "\"files\":[{\"filename\":\"pack-2.1.0.zip\",\"url\":\"https://cdn.modrinth.com/pack.zip\",\"primary\":true,"
                + "\"hashes\":{\"sha512\":\"abc512\",\"sha1\":\"def1\"}}]}]";
        com.google.gson.JsonArray arr = com.google.gson.JsonParser.parseString(json).getAsJsonArray();
        SearchResult sr = com.osiris.autoplug.client.tasks.updater.datapacks.TaskDatapacksUpdater.selectDatapackZip(arr, null);
        assertEquals(SearchResult.Type.UPDATE_AVAILABLE, sr.type);
        assertEquals("abc512", sr.sha512);
        assertEquals("def1", sr.sha1);
        assertTrue(sr.releaseTimestampMs > 0L, "Datapack selector must populate releaseTimestampMs for maturity gate");

        // 2. MCP command policy for safety suite commands
        assertTrue(com.osiris.autoplug.client.mcp.AutoPlugMCPServer.isCommandAllowed(".safety status", false));
        assertTrue(com.osiris.autoplug.client.mcp.AutoPlugMCPServer.isCommandAllowed(".safety fim check", false));
        assertTrue(com.osiris.autoplug.client.mcp.AutoPlugMCPServer.isCommandAllowed(".rollback list", false));
        assertTrue(com.osiris.autoplug.client.mcp.AutoPlugMCPServer.isCommandAllowed(".lockfile verify", false));
        assertFalse(com.osiris.autoplug.client.mcp.AutoPlugMCPServer.isCommandAllowed(".rollback latest", false));
        assertFalse(com.osiris.autoplug.client.mcp.AutoPlugMCPServer.isCommandAllowed(".staging test", false));
        assertFalse(com.osiris.autoplug.client.mcp.AutoPlugMCPServer.isCommandAllowed(".safety dump", false));
        assertTrue(com.osiris.autoplug.client.mcp.AutoPlugMCPServer.isCommandAllowed(".rollback latest", true));
        assertTrue(com.osiris.autoplug.client.mcp.AutoPlugMCPServer.isCommandAllowed(".staging test", true));
        // Decrypting encrypted backups must ALWAYS be blocked via MCP even when mutating commands are enabled
        assertFalse(com.osiris.autoplug.client.mcp.AutoPlugMCPServer.isCommandAllowed(".backup decrypt backup.zip.apenc", true));

        // 3. Custom relative plugin/mod directory resolution for staging
        File customPlugins = tempDir.resolve("custom/plugins").toFile();
        assertEquals("custom/plugins", StagingManager.resolveRelativeSubdir(tempDir.toFile(), customPlugins, "plugins"));
    }

    private static List<String> buildDummyServerCommand() {
        String javaBin = new File(new File(System.getProperty("java.home"), "bin"),
                System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win") ? "java.exe" : "java")
                .getAbsolutePath();
        String cp = System.getProperty("java.class.path");
        return Arrays.asList(javaBin, "-cp", cp, StagingDummyServer.class.getName());
    }

    /**
     * Lightweight dummy Minecraft server process used to test {@link StagingManager} end-to-end.
     */
    public static final class StagingDummyServer {
        public static void main(String[] args) throws Exception {
            File cwd = new File(System.getProperty("user.dir"));
            // Verify production world was NOT copied when copyWorld=false
            if (new File(cwd, "world/level.dat").isFile()) {
                System.out.println("[12:00:00 ERROR]: Production world was unexpectedly copied into staging!");
                System.exit(2);
            }
            // Deliberately mutate staged plugin config to prove staging never mutates production via hardlinks
            File stagedPluginCfg = new File(cwd, "plugins/GoodPlugin/config.yml");
            if (stagedPluginCfg.isFile()) {
                Files.write(stagedPluginCfg.toPath(), "MUTATED_BY_STAGING\n".getBytes(StandardCharsets.UTF_8));
            }
            // Emit the known baseline error (should be ignored by baselineLogDiff)
            System.out.println("[12:00:01 ERROR]: LegacyPlugin harmless pre-existing error");

            File pluginsDir = new File(cwd, "plugins");
            File[] jars = pluginsDir.listFiles();
            if (jars != null) {
                for (File f : jars) {
                    if (f.getName().contains("BrokenPlugin")) {
                        System.out.println("[12:00:02 ERROR]: Error occurred while enabling BrokenPlugin v2.0");
                        System.out.println("java.lang.NoSuchMethodError: org.bukkit.Server.brokenApi()V");
                    }
                }
            }
            System.out.println("[12:00:03 INFO]: Done (0.123s)! For help, type \"help\"");
            System.out.flush();
            // Wait briefly for graceful 'stop' command
            BufferedReader br = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
            String line;
            while ((line = br.readLine()) != null) {
                if ("stop".equalsIgnoreCase(line.trim())) break;
            }
        }
    }

    private static File createZipWithPayload(File dest, String entryName, byte[] payload) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(dest))) {
            zos.putNextEntry(new ZipEntry(entryName));
            zos.write(payload);
            zos.closeEntry();
        }
        return dest;
    }

    private static File createSyntheticJar(File dest, String classEntryName, List<String> utf8Strings) throws IOException {
        ByteArrayOutputStream classBytes = new ByteArrayOutputStream();
        DataOutputStream dos = new DataOutputStream(classBytes);
        dos.writeInt(0xCAFEBABE);
        dos.writeShort(0);
        dos.writeShort(52);
        dos.writeShort(utf8Strings.size() + 1);
        for (String s : utf8Strings) {
            dos.writeByte(1); // CONSTANT_Utf8
            byte[] encoded = s.getBytes(StandardCharsets.UTF_8);
            dos.writeShort(encoded.length);
            dos.write(encoded);
        }
        dos.flush();

        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(dest))) {
            zos.putNextEntry(new ZipEntry(classEntryName));
            zos.write(classBytes.toByteArray());
            zos.closeEntry();
        }
        return dest;
    }
}
