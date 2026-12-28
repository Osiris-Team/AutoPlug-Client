/*
 * Copyright (c) 2021-2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.safety;

import com.osiris.autoplug.client.configs.SafetyConfig;
import com.osiris.autoplug.client.console.Commands;
import com.osiris.autoplug.client.mcp.AutoPlugMCPServer;
import com.osiris.autoplug.client.utils.GD;
import com.osiris.jlib.logger.AL;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ConfigGitTrackerTest {

    @TempDir
    Path tempDir;

    private String originalUserDir;
    private File originalWorkingDir;

    @BeforeAll
    static void initLogger() {
        AL.start();
    }

    @BeforeEach
    void setUp() {
        originalUserDir = System.getProperty("user.dir");
        originalWorkingDir = GD.WORKING_DIR;
        System.setProperty("user.dir", tempDir.toAbsolutePath().toString());
        GD.WORKING_DIR = tempDir.toFile();
        ConfigGitTracker.invalidateCache();
    }

    @AfterEach
    void tearDown() {
        ConfigGitTracker.invalidateCache();
        if (originalUserDir != null) System.setProperty("user.dir", originalUserDir);
        GD.WORKING_DIR = originalWorkingDir;
    }

    @Test
    void safetyConfigDefaultsConfigGitDisabled() throws Exception {
        SafetyConfig cfg = new SafetyConfig();
        assertFalse(cfg.config_git_enable.asBoolean(), "safety.config-git.enable must be false by default");
        assertTrue(cfg.config_git_report_after_boot.asBoolean());
        assertEquals(5, cfg.config_git_boot_settle_seconds.asInt());
    }

    @Test
    void embeddedGitTracksPluginAndModConfigMigrationsRedactsSecretsAndRestoresCleanly() throws Exception {
        File workDir = tempDir.toFile();

        // Pre-existing user Git repo in server root MUST remain untouched!
        File userGitDir = new File(workDir, ".git");
        assertTrue(userGitDir.mkdirs());
        File userHead = new File(userGitDir, "HEAD");
        Files.write(userHead.toPath(), "ref: refs/heads/user-custom-branch\n".getBytes(StandardCharsets.UTF_8));

        // AutoPlug secrets, world data, and plugin JAR binaries MUST NEVER be tracked!
        File apDir = new File(workDir, "autoplug");
        assertTrue(apDir.mkdirs());
        Files.write(new File(apDir, "general.yml").toPath(),
                "server:\n  key: SUPER_SECRET_SERVER_KEY_999\n".getBytes(StandardCharsets.UTF_8));
        File worldDir = new File(workDir, "world");
        assertTrue(worldDir.mkdirs());
        Files.write(new File(worldDir, "level.dat").toPath(), "BINARY_WORLD".getBytes(StandardCharsets.UTF_8));

        // Initial plugin, mod & server configs
        File essDir = new File(workDir, "plugins/EssentialsX");
        assertTrue(essDir.mkdirs());
        File essCfg = new File(essDir, "config.yml");
        String originalEss = "teleport-cooldown: 3\nlegacy-flag: true\napi-key: OLD_PLUGIN_API_SECRET\n";
        Files.write(essCfg.toPath(), originalEss.getBytes(StandardCharsets.UTF_8));
        Files.write(new File(workDir, "plugins/EssentialsX.jar").toPath(), new byte[]{0x50, 0x4B, 0x03, 0x04, 0x00});

        File modCfgDir = new File(workDir, "config");
        assertTrue(modCfgDir.mkdirs());
        File lithiumCfg = new File(modCfgDir, "lithium.properties");
        Files.write(lithiumCfg.toPath(), "mixin.alloc=true\n".getBytes(StandardCharsets.UTF_8));

        File serverProps = new File(workDir, "server.properties");
        Files.write(serverProps.toPath(), "max-players=20\nrcon.password=OldRconSecret123\n".getBytes(StandardCharsets.UTF_8));

        ConfigGitTracker.ConfigOptions opts = new ConfigGitTracker.ConfigOptions(workDir);
        opts.enable = true;

        // 1. Capture pre-update baseline
        ConfigGitTracker.PendingUpdateMarker marker = ConfigGitTracker.recordPreUpdateBaseline(
                workDir, opts, "PluginsUpdater", Arrays.asList("Plugin:EssentialsX 2.21.0", "Mod:FerriteCore 7.1.3"));
        assertNotNull(marker.baselineCommitId);
        assertTrue(new File(opts.repoDir, ".git").isDirectory(), "Isolated embedded .git must exist under autoplug/config-history/");
        assertFalse(new File(opts.repoDir, "autoplug/general.yml").exists(), "AutoPlug secrets must NEVER be mirrored");
        assertFalse(new File(opts.repoDir, "world/level.dat").exists(), "World files must NEVER be mirrored");
        assertFalse(new File(opts.repoDir, "plugins/EssentialsX.jar").exists(), "JAR binaries must NEVER be mirrored");

        // 2. Simulate post-update plugin/mod config migrations during server boot
        String migratedEss = "teleport-cooldown: 5\nnew-economy-tax: 0.05\napi-key: NEW_PLUGIN_API_SECRET\n";
        Files.write(essCfg.toPath(), migratedEss.getBytes(StandardCharsets.UTF_8));
        File ferriteCfg = new File(modCfgDir, "ferritecore.toml");
        Files.write(ferriteCfg.toPath(), "compact_blockstate = true\n".getBytes(StandardCharsets.UTF_8));
        Files.write(serverProps.toPath(), "max-players=50\nrcon.password=NewRconSecret456\n".getBytes(StandardCharsets.UTF_8));

        // Verify non-destructive working diff BEFORE finalizing
        ConfigGitTracker.DiffReport workingDiff = ConfigGitTracker.inspectWorkingDiff(workDir, opts);
        assertTrue(workingDiff.hasChanges());
        assertEquals(3, workingDiff.fileChanges.size());

        // 3. Finalize post-boot report (commits post-update state & writes diff report log)
        ConfigGitTracker.DiffReport postReport = ConfigGitTracker.finalizePendingUpdateReport(workDir, opts);
        assertNotNull(postReport);
        assertTrue(postReport.committed);
        assertEquals(3, postReport.fileChanges.size());
        assertNotNull(postReport.savedReportFile);
        assertTrue(postReport.savedReportFile.isFile());

        // Check semantic key extraction on plugins/EssentialsX/config.yml
        ConfigGitTracker.FileChange essChange = null;
        for (ConfigGitTracker.FileChange fc : postReport.fileChanges) {
            if ("plugins/EssentialsX/config.yml".equals(fc.path)) essChange = fc;
        }
        assertNotNull(essChange);
        assertEquals("MODIFIED", essChange.changeType);
        assertTrue(essChange.addedKeys.contains("new-economy-tax"), "Must detect added YAML key");
        assertTrue(essChange.changedKeys.contains("teleport-cooldown"), "Must detect changed YAML key");
        assertTrue(essChange.removedKeys.contains("legacy-flag"), "Must detect removed YAML key");

        // Verify strict secret redaction in unified diff AND saved report file!
        String savedReportText = new String(Files.readAllBytes(postReport.savedReportFile.toPath()), StandardCharsets.UTF_8);
        for (String leaked : Arrays.asList("OldRconSecret123", "NewRconSecret456", "OLD_PLUGIN_API_SECRET",
                "NEW_PLUGIN_API_SECRET", "SUPER_SECRET_SERVER_KEY_999")) {
            assertFalse(postReport.redactedUnifiedDiff.contains(leaked), "Unified diff must redact " + leaked);
            assertFalse(savedReportText.contains(leaked), "Saved diff report must redact " + leaked);
        }
        assertTrue(postReport.redactedUnifiedDiff.contains("<REDACTED>"));

        // Verify user's root ./.git was never modified!
        assertEquals("ref: refs/heads/user-custom-branch\n",
                new String(Files.readAllBytes(userHead.toPath()), StandardCharsets.UTF_8));

        // 4. Verify commit history & single-file restore via CLI `.config restore`
        List<ConfigGitTracker.CommitSummary> history = ConfigGitTracker.listHistory(opts.repoDir, 10);
        assertEquals(2, history.size());
        String baselineShort = marker.baselineCommitId.substring(0, 7);

        assertTrue(Commands.execute(".config status"));
        assertTrue(Commands.execute(".config history 5"));
        assertTrue(Commands.execute(".config diff " + postReport.shortCommitId));
        assertTrue(Commands.execute(".config restore " + baselineShort + " plugins/EssentialsX/config.yml"));

        assertEquals(originalEss, new String(Files.readAllBytes(essCfg.toPath()), StandardCharsets.UTF_8),
                "Single-file restore must revert plugins/EssentialsX/config.yml cleanly");
        assertTrue(ferriteCfg.isFile(), "Unrelated mod config must remain intact on single-file restore");
        assertEquals(3, ConfigGitTracker.listHistory(opts.repoDir, 10).size(),
                "Restore must record a clean audit commit in embedded Git history");

        // 5. Reject unsafe path traversal on restore
        ConfigGitTracker.RestoreResult badRestore = ConfigGitTracker.restoreFromCommit(
                workDir, opts, baselineShort, "../outside.yml");
        assertFalse(badRestore.success);
        ConfigGitTracker.RestoreResult autoplugRestore = ConfigGitTracker.restoreFromCommit(
                workDir, opts, baselineShort, "autoplug/general.yml");
        assertFalse(autoplugRestore.success);
    }

    @Test
    void tracksAllServerWorldProxyAndSteamConfigsWhileExcludingChunksSecretsAndUserExcludes() throws Exception {
        File workDir = tempDir.toFile();
        // Root Minecraft/Proxy/Forge configs
        Files.write(new File(workDir, "commands.yml").toPath(), "aliases: {}\n".getBytes(StandardCharsets.UTF_8));
        Files.write(new File(workDir, "permissions.yml").toPath(), "default: []\n".getBytes(StandardCharsets.UTF_8));
        Files.write(new File(workDir, "purpur.yml").toPath(), "settings:\n  tps-bar: true\n".getBytes(StandardCharsets.UTF_8));
        Files.write(new File(workDir, "ops.json").toPath(), "[]\n".getBytes(StandardCharsets.UTF_8));
        Files.write(new File(workDir, "whitelist.json").toPath(), "[]\n".getBytes(StandardCharsets.UTF_8));
        Files.write(new File(workDir, "velocity.toml").toPath(), "bind = \"0.0.0.0:25577\"\n".getBytes(StandardCharsets.UTF_8));
        Files.write(new File(workDir, "user_jvm_args.txt").toPath(), "-Xmx4G\n".getBytes(StandardCharsets.UTF_8));

        // Per-world Paper & Forge/NeoForge serverconfig files (MUST be tracked) alongside chunks/playerdata (MUST be skipped)
        File worldDir = new File(workDir, "world");
        File worldServerCfg = new File(worldDir, "serverconfig");
        File worldRegion = new File(worldDir, "region");
        File worldPlayerData = new File(worldDir, "playerdata");
        assertTrue(worldServerCfg.mkdirs());
        assertTrue(worldRegion.mkdirs());
        assertTrue(worldPlayerData.mkdirs());
        Files.write(new File(worldDir, "paper-world.yml").toPath(), "_version: 31\nchunks:\n  delay-chunk-unloads-by: 10s\n".getBytes(StandardCharsets.UTF_8));
        Files.write(new File(worldServerCfg, "forge-server.toml").toPath(), "removeErroringEntities = false\n".getBytes(StandardCharsets.UTF_8));
        Files.write(new File(worldRegion, "r.0.0.mca").toPath(), "CHUNK_BINARY".getBytes(StandardCharsets.UTF_8));
        Files.write(new File(worldPlayerData, "player.dat").toPath(), "PLAYER_BINARY".getBytes(StandardCharsets.UTF_8));

        // Non-Minecraft / Steam game server configs (Rust, Palworld)
        File rustCfg = new File(workDir, "server/rust/cfg/server.cfg");
        assertTrue(rustCfg.getParentFile().mkdirs());
        Files.write(rustCfg.toPath(), "server.maxplayers 100\n".getBytes(StandardCharsets.UTF_8));
        File palIni = new File(workDir, "Pal/Saved/Config/LinuxServer/PalWorldSettings.ini");
        assertTrue(palIni.getParentFile().mkdirs());
        Files.write(palIni.toPath(), "[/Script/Pal.PalGameWorldSettings]\nServerPlayerMaxNum=32\n".getBytes(StandardCharsets.UTF_8));

        // Files that MUST ALWAYS be excluded (secrets & volatile metadata)
        Files.write(new File(workDir, ".env").toPath(), "DB_PASSWORD=topsecret\n".getBytes(StandardCharsets.UTF_8));
        Files.write(new File(workDir, ".env.production").toPath(), "API_TOKEN=secret\n".getBytes(StandardCharsets.UTF_8));
        Files.write(new File(workDir, "version_history.json").toPath(), "{\"currentVersion\":\"1.21.4\"}\n".getBytes(StandardCharsets.UTF_8));

        // User-excluded noisy plugin folder
        File noisyDir = new File(workDir, "plugins/CoreProtect");
        assertTrue(noisyDir.mkdirs());
        Files.write(new File(noisyDir, "noisy.yml").toPath(), "ignore: true\n".getBytes(StandardCharsets.UTF_8));

        ConfigGitTracker.ConfigOptions opts = new ConfigGitTracker.ConfigOptions(workDir);
        opts.enable = true;
        opts.excludePaths.add("./plugins/CoreProtect");

        ConfigGitTracker.DiffReport initial = ConfigGitTracker.captureSnapshot(workDir, opts, "Initial all-server configs");
        assertTrue(initial.committed);

        // Verify ALL server, per-world, proxy, and Steam configs are mirrored & committed
        for (String expected : Arrays.asList(
                "commands.yml", "permissions.yml", "purpur.yml", "ops.json", "whitelist.json",
                "velocity.toml", "user_jvm_args.txt",
                "world/paper-world.yml", "world/serverconfig/forge-server.toml",
                "server/rust/cfg/server.cfg", "Pal/Saved/Config/LinuxServer/PalWorldSettings.ini")) {
            assertTrue(new File(opts.repoDir, expected).isFile(), "Must track server config: " + expected);
        }

        // Verify chunks, playerdata, .env secrets, version_history.json & user-excluded dirs are NEVER tracked
        for (String excluded : Arrays.asList(
                "world/region/r.0.0.mca", "world/playerdata/player.dat",
                ".env", ".env.production", "version_history.json", "plugins/CoreProtect/noisy.yml")) {
            assertFalse(new File(opts.repoDir, excluded).exists(), "Must exclude: " + excluded);
        }

        // Modify per-world Paper config & Rust config -> verify semantic diff & restore
        Files.write(new File(worldDir, "paper-world.yml").toPath(),
                "_version: 31\nchunks:\n  delay-chunk-unloads-by: 20s\n".getBytes(StandardCharsets.UTF_8));
        Files.write(rustCfg.toPath(), "server.maxplayers 150\n".getBytes(StandardCharsets.UTF_8));

        ConfigGitTracker.DiffReport diff = ConfigGitTracker.captureSnapshot(workDir, opts, "Server config tuning");
        assertTrue(diff.committed);
        assertEquals(2, diff.fileChanges.size());

        ConfigGitTracker.RestoreResult restored = ConfigGitTracker.restoreFromCommit(
                workDir, opts, initial.shortCommitId, "world/paper-world.yml");
        assertTrue(restored.success);
        assertTrue(new String(Files.readAllBytes(new File(worldDir, "paper-world.yml").toPath()), StandardCharsets.UTF_8)
                .contains("delay-chunk-unloads-by: 10s"));
    }

    @Test
    void mcpPolicyAllowsReadOnlyConfigCommandsAndBlocksMutatingOnes() {
        assertTrue(AutoPlugMCPServer.isCommandAllowed(".config", false));
        assertTrue(AutoPlugMCPServer.isCommandAllowed(".config status", false));
        assertTrue(AutoPlugMCPServer.isCommandAllowed(".config history", false));
        assertTrue(AutoPlugMCPServer.isCommandAllowed(".config history 10", false));
        assertTrue(AutoPlugMCPServer.isCommandAllowed(".config diff", false));
        assertTrue(AutoPlugMCPServer.isCommandAllowed(".config diff HEAD", false));

        assertFalse(AutoPlugMCPServer.isCommandAllowed(".config commit test", false));
        assertFalse(AutoPlugMCPServer.isCommandAllowed(".config restore abc1234", false));

        assertTrue(AutoPlugMCPServer.isCommandAllowed(".config commit manual", true));
        assertTrue(AutoPlugMCPServer.isCommandAllowed(".config restore abc1234 plugins/Chunky/config.yml", true));
    }
}
