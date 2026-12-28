/*
 * Copyright (c) 2021-2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.configs;

import com.osiris.autoplug.client.safety.FileIntegrityMonitor;
import com.osiris.autoplug.client.safety.ServerWatchdog;
import com.osiris.dyml.Yaml;
import com.osiris.dyml.YamlSection;
import com.osiris.dyml.exceptions.*;
import com.osiris.jlib.logger.AL;

import java.io.IOException;

/**
 * Configuration for advanced, production-grade server admin safety &amp; resilience features
 * (./autoplug/safety.yml).
 * <p>
 * ALL safety features are disabled (false) by default so standard/casual installations see zero
 * extra overhead or unexpected blocks unless an administrator explicitly opts in.
 */
public class SafetyConfig extends MyYaml {

    // 1. Ephemeral Staging / Canary Server Pre-Update Test
    public YamlSection staging_enable;
    public YamlSection staging_port_offset;
    public YamlSection staging_timeout_seconds;
    public YamlSection staging_soak_seconds;
    public YamlSection staging_ready_pattern;
    public YamlSection staging_copy_world;
    public YamlSection staging_isolate_on_failure;
    public YamlSection staging_baseline_log_diff;
    public YamlSection staging_jvm_xmx;

    // 2. Atomic Pre-Update Delta-Snapshots & Auto-Rollback
    public YamlSection snapshots_enable;
    public YamlSection snapshots_max_snapshots;
    public YamlSection snapshots_include_plugin_configs;
    public YamlSection auto_rollback_enable;
    public YamlSection auto_rollback_health_window_seconds;
    public YamlSection auto_rollback_max_crashes_in_window;
    public YamlSection auto_rollback_on_fatal_log;

    // 3. Release Maturity Delay ("Soak Time")
    public YamlSection release_maturity_enable;
    public YamlSection release_maturity_min_age_hours;
    public YamlSection release_maturity_allow_unknown_date;

    // 4. Supply-Chain Security (Hash Verification, Pre-Install JAR Malware Scan & FIM)
    public YamlSection verify_hashes_enable;
    public YamlSection malware_scan_enable;
    public YamlSection malware_scan_min_safety_score;
    public YamlSection malware_scan_block_on_critical;
    public YamlSection fim_enable;
    public YamlSection fim_interval_seconds;

    // 5. Reproducible Lockfile (autoplug-lock.json)
    public YamlSection lockfile_enable;
    public YamlSection lockfile_auto_update;
    public YamlSection lockfile_path;

    // 6. Safe World-Save Stop Guard & Freeze/Deadlock Watchdog
    public YamlSection safe_stop_enable;
    public YamlSection safe_stop_save_command;
    public YamlSection safe_stop_confirm_pattern;
    public YamlSection safe_stop_wait_seconds;
    public YamlSection watchdog_enable;
    public YamlSection watchdog_check_interval_seconds;
    public YamlSection watchdog_max_silent_seconds;
    public YamlSection watchdog_capture_thread_dump;
    public YamlSection watchdog_auto_restart;

    // 7. Backup Integrity Verification & AES-256-GCM Encryption
    public YamlSection backup_verify_enable;
    public YamlSection backup_verify_min_size_bytes;
    public YamlSection backup_verify_max_size_drop_percent;
    public YamlSection backup_encryption_enable;
    public YamlSection backup_encryption_passphrase;
    public YamlSection backup_encryption_delete_plaintext;

    // 8. Embedded Git Configuration Change Tracking
    public YamlSection config_git_enable;
    public YamlSection config_git_repo_path;
    public YamlSection config_git_report_after_boot;
    public YamlSection config_git_boot_settle_seconds;
    public YamlSection config_git_max_diff_lines;
    public YamlSection config_git_max_file_size_kb;
    public YamlSection config_git_include_paths;
    public YamlSection config_git_exclude_paths;

    public SafetyConfig() throws IOException, DuplicateKeyException, YamlReaderException, IllegalListException, NotLoadedException, IllegalKeyException, YamlWriterException {
        super(System.getProperty("user.dir") + "/autoplug/safety.yml");

        addSingletonConfigFileEventListener(e -> {
            try {
                FileIntegrityMonitor.reloadFromConfig();
                ServerWatchdog.reloadFromConfig();
                com.osiris.autoplug.client.safety.PostUpdateHealthMonitor.reloadFromConfig();
                com.osiris.autoplug.client.safety.ConfigGitTracker.reloadFromConfig();
            } catch (Exception ex) {
                AL.warn("Failed to reload safety services after safety.yml edit!", ex);
            }
        });

        lockFile();
        load();
        String name = getFileNameWithoutExt();
        put(name).setComments(
                autoPlugBanner("Safety-Config"),
                "Thank you for using AutoPlug!",
                "You can find detailed installation instructions here: https://autoplug.one/installer",
                "If there are any questions or you just want to chat, join our Discord: https://discord.gg/GGNmtCC",
                " ",
                "#######################################################################################################################",
                "Pro-Admin Safety & Resilience Suite (CI/CD Staging, Snapshots, Auto-Rollback, Release Maturity, Supply-Chain Security, Lockfile, Watchdog, Backup Crypto).",
                "ALL features in this file are DISABLED (false) by default. Enable only what your server operations require.");

        // 1. Staging
        put(name, "staging").setComments(
                "Ephemeral Staging / Canary Pre-Update Verification.",
                "Boots an isolated lightweight clone of your server with candidate plugin/mod updates and scans startup logs for NEW errors before installing to production.");
        staging_enable = put(name, "staging", "enable").setDefValues("false")
                .setComments("Disabled (false) by default. When true, AUTOMATIC plugin/mod updates are tested in an ephemeral staging server before production install.");
        staging_port_offset = put(name, "staging", "port-offset").setDefValues("1000")
                .setComments("Port offset added to server-port and query.port in staging server.properties (default: 1000).");
        staging_timeout_seconds = put(name, "staging", "timeout-seconds").setDefValues("90")
                .setComments("Maximum seconds to wait for the staging server to finish booting (default: 90).");
        staging_soak_seconds = put(name, "staging", "soak-seconds").setDefValues("10")
                .setComments("Extra seconds to keep the staging server running after ready-pattern appears to catch delayed plugin/mod enable errors (default: 10).");
        staging_ready_pattern = put(name, "staging", "ready-pattern").setDefValues("Done (")
                .setComments("Log substring indicating the server finished starting up cleanly (default: 'Done (').");
        staging_copy_world = put(name, "staging", "copy-world").setDefValues("false")
                .setComments("When false (default), staging boots with a fresh temporary world instead of copying huge production worlds.");
        staging_isolate_on_failure = put(name, "staging", "isolate-on-failure").setDefValues("true")
                .setComments("When true, if a multi-update batch fails staging, AutoPlug identifies and quarantines only the failing update(s) and lets healthy updates proceed.");
        staging_baseline_log_diff = put(name, "staging", "baseline-log-diff").setDefValues("true")
                .setComments("When true, pre-existing error signatures from your last production log are ignored so only NEW update-induced errors fail staging.");
        staging_jvm_xmx = put(name, "staging", "jvm-xmx").setDefValues("1G")
                .setComments("Optional JVM max heap override for the staging child process (e.g. '1G', '2G'). Leave empty to inherit the server start command.");

        // 2. Snapshots & Auto-Rollback
        put(name, "snapshots").setComments(
                "Atomic Pre-Update Delta-Snapshots & Automated Post-Update Rollback.",
                "Captures changed JARs and optional plugin config directories into ./autoplug/snapshots/ before applying updates.");
        snapshots_enable = put(name, "snapshots", "enable").setDefValues("false")
                .setComments("Disabled (false) by default. Creates fast pre-update delta snapshots before installing plugin/mod/server updates (use '.rollback' to restore).");
        snapshots_max_snapshots = put(name, "snapshots", "max-snapshots").setDefValues("10")
                .setComments("Maximum number of update snapshots retained in ./autoplug/snapshots/ (1-100, default: 10).");
        snapshots_include_plugin_configs = put(name, "snapshots", "include-plugin-configs").setDefValues("true")
                .setComments("Also snapshot matching ./plugins/<PluginName>/ configuration folders before updating a plugin.");
        auto_rollback_enable = put(name, "snapshots", "auto-rollback", "enable").setDefValues("false")
                .setComments("Disabled (false) by default. Automatically rolls back the latest update snapshot if the server crashes or hits fatal errors during the post-update health window.");
        auto_rollback_health_window_seconds = put(name, "snapshots", "auto-rollback", "health-window-seconds").setDefValues("180")
                .setComments("Duration in seconds after an update batch during which crashes/fatal errors trigger an automatic rollback (default: 180).");
        auto_rollback_max_crashes_in_window = put(name, "snapshots", "auto-rollback", "max-crashes-in-window").setDefValues("2")
                .setComments("Number of unexpected server crashes inside the health window that trigger automatic rollback (default: 2).");
        auto_rollback_on_fatal_log = put(name, "snapshots", "auto-rollback", "rollback-on-fatal-log").setDefValues("true")
                .setComments("Immediately trigger automatic rollback if fatal startup linkage errors (NoSuchMethodError, NoClassDefFoundError, UnsupportedClassVersionError) appear during the health window.");

        // 3. Release Maturity Delay
        put(name, "release-maturity").setComments(
                "Release Maturity Delay ('Soak Time').",
                "Defers automatic updates until a newly published release has been live for at least min-release-age-hours without being yanked or hotfixed.");
        release_maturity_enable = put(name, "release-maturity", "enable").setDefValues("false")
                .setComments("Disabled (false) by default. When true, releases newer than min-release-age-hours are deferred during automatic update checks.");
        release_maturity_min_age_hours = put(name, "release-maturity", "min-release-age-hours").setDefValues("168")
                .setComments("Minimum age in hours before a release is eligible for automatic installation (default: 168 = 7 days).");
        release_maturity_allow_unknown_date = put(name, "release-maturity", "allow-unknown-publish-date").setDefValues("true")
                .setComments("When true (default), providers that do not expose a publish timestamp are still allowed to update.");

        // 4. Supply-Chain Security & FIM
        put(name, "supply-chain").setComments(
                "Supply-Chain Integrity, Pre-Install JAR Security Scanner & File Integrity Monitor (FIM).");
        verify_hashes_enable = put(name, "supply-chain", "verify-hashes", "enable").setDefValues("false")
                .setComments("Disabled (false) by default. Verifies downloaded artifacts against provider SHA-512 / SHA-256 / SHA-1 hashes when available.");
        malware_scan_enable = put(name, "supply-chain", "malware-scan", "enable").setDefValues("false")
                .setComments("Disabled (false) by default. Runs static bytecode/supply-chain heuristic scanning on every downloaded plugin/mod JAR before installation.");
        malware_scan_min_safety_score = put(name, "supply-chain", "malware-scan", "min-safety-score").setDefValues("60")
                .setComments("Minimum safety score (0-100) required to install a scanned JAR; lower scores are quarantined into ./autoplug/quarantine/ (default: 60).");
        malware_scan_block_on_critical = put(name, "supply-chain", "malware-scan", "block-on-critical").setDefValues("true")
                .setComments("When true, any CRITICAL finding (Force-OP, malware IoCs, credential exfiltration, OS process execution) blocks and quarantines the JAR.");
        fim_enable = put(name, "supply-chain", "file-integrity-monitor", "enable").setDefValues("false")
                .setComments("Disabled (false) by default. Periodically verifies SHA-256 hashes of server JAR, plugins, mods, ops.json, and whitelist.json against a known baseline.");
        fim_interval_seconds = put(name, "supply-chain", "file-integrity-monitor", "interval-seconds").setDefValues("60")
                .setComments("Check interval in seconds for File Integrity Monitoring (minimum 15, default: 60).");

        // 5. Lockfile
        put(name, "lockfile").setComments(
                "Reproducible Lockfile (autoplug-lock.json) for Staging-to-Production & Multi-Server Fleet promotion.");
        lockfile_enable = put(name, "lockfile", "enable").setDefValues("false")
                .setComments("Disabled (false) by default. Enables automatic lockfile generation/tracking (manual '.lockfile generate|verify' works anytime).");
        lockfile_auto_update = put(name, "lockfile", "auto-update-on-changes").setDefValues("true")
                .setComments("Automatically regenerate the lockfile after completed update runs or rollbacks when lockfile.enable is true.");
        lockfile_path = put(name, "lockfile", "path").setDefValues("./autoplug/autoplug-lock.json")
                .setComments("Destination path of the generated lockfile JSON.");

        // 6. Watchdog & Safe Stop
        put(name, "watchdog").setComments(
                "Safe World-Save Stop Verification & Freeze/Deadlock Watchdog.");
        safe_stop_enable = put(name, "watchdog", "safe-stop", "enable").setDefValues("false")
                .setComments("Disabled (false) by default. Sends save-command before server stop and waits for confirm-pattern in console output to reduce world corruption.");
        safe_stop_save_command = put(name, "watchdog", "safe-stop", "save-command").setDefValues("save-all flush")
                .setComments("Command sent to the server console prior to shutdown (default: 'save-all flush').");
        safe_stop_confirm_pattern = put(name, "watchdog", "safe-stop", "confirm-pattern").setDefValues("Saved the game")
                .setComments("Console substring confirming the world save completed (default: 'Saved the game').");
        safe_stop_wait_seconds = put(name, "watchdog", "safe-stop", "wait-seconds").setDefValues("20")
                .setComments("Maximum seconds to wait for save confirmation before proceeding with stop (default: 20).");
        watchdog_enable = put(name, "watchdog", "freeze-watchdog", "enable").setDefValues("false")
                .setComments("Disabled (false) by default. Monitors the running server for freezes/deadlocks and watchdog hang logs.");
        watchdog_check_interval_seconds = put(name, "watchdog", "freeze-watchdog", "check-interval-seconds").setDefValues("30")
                .setComments("How often the watchdog checks server responsiveness in seconds (default: 30).");
        watchdog_max_silent_seconds = put(name, "watchdog", "freeze-watchdog", "max-silent-seconds").setDefValues("300")
                .setComments("Seconds without server output after an active watchdog warning before declaring a freeze (0 disables silence-only trigger; default: 300).");
        watchdog_capture_thread_dump = put(name, "watchdog", "freeze-watchdog", "capture-thread-dump").setDefValues("true")
                .setComments("Captures a Java thread dump via jcmd/jstack into ./autoplug/logs/thread-dumps/ before restarting a frozen server.");
        watchdog_auto_restart = put(name, "watchdog", "freeze-watchdog", "auto-restart").setDefValues("true")
                .setComments("When true, kills and restarts a confirmed frozen server after capturing diagnostics.");

        // 7. Backup Verification & Encryption
        put(name, "backup").setComments(
                "Backup Integrity Verification, Size-Anomaly Alerts & Client-Side AES-256-GCM Encryption.");
        backup_verify_enable = put(name, "backup", "verify-integrity", "enable").setDefValues("false")
                .setComments("Disabled (false) by default. Verifies every newly created backup archive (ZIP entry read + CRC + size anomaly check against previous backup).");
        backup_verify_min_size_bytes = put(name, "backup", "verify-integrity", "min-size-bytes").setDefValues("1024")
                .setComments("Minimum plausible backup size in bytes below which a warning is raised (default: 1024).");
        backup_verify_max_size_drop_percent = put(name, "backup", "verify-integrity", "max-size-drop-percent").setDefValues("40")
                .setComments("Raise a warning if a new backup is more than this percentage smaller than the previous backup (0 disables, default: 40).");
        backup_encryption_enable = put(name, "backup", "encryption", "enable").setDefValues("false")
                .setComments("Disabled (false) by default. Encrypts created backup ZIPs using authenticated AES-256-GCM (.zip.apenc) before upload. Decrypt anytime via '.backup decrypt <file>'.");
        backup_encryption_passphrase = put(name, "backup", "encryption", "passphrase").setDefValues("")
                .setComments(
                        "Passphrase used to derive the AES-256-GCM key via PBKDF2-HMAC-SHA256 (200,000 iterations). Required when encryption.enable is true.",
                        "WARNING: Keep a separate offline copy of this passphrase — without it encrypted backups cannot be decrypted!");
        backup_encryption_delete_plaintext = put(name, "backup", "encryption", "delete-plaintext-after-encrypt").setDefValues("false")
                .setComments("When true, deletes the unencrypted .zip locally once the encrypted .zip.apenc has been created and verified.");

        // 8. Embedded Git Configuration Change Tracking
        put(name, "config-git").setComments(
                "Embedded Git (pure-Java JGit) Configuration Change Tracker.",
                "Tracks plugin, mod, and server config files in an isolated repository (./autoplug/config-history/) so updates report exact added/changed/removed config keys and allow instant '.config restore <commit> [file]'.");
        config_git_enable = put(name, "config-git", "enable").setDefValues("false")
                .setComments("Disabled (false) by default. Automatically commits config snapshots before plugin/mod/server updates and reports post-boot config changes.");
        config_git_repo_path = put(name, "config-git", "repo-path").setDefValues("./autoplug/config-history")
                .setComments("Isolated embedded Git directory (never touches any user ./.git in the server root).");
        config_git_report_after_boot = put(name, "config-git", "report-after-server-boot").setDefValues("true")
                .setComments("After an update, waits for the server to finish booting so updated plugins/mods migrate their configs, then commits and reports the exact diff.");
        config_git_boot_settle_seconds = put(name, "config-git", "boot-settle-seconds").setDefValues("5")
                .setComments("Seconds to wait after server 'Done (' before capturing post-update config migrations (default: 5).");
        config_git_max_diff_lines = put(name, "config-git", "max-diff-lines-in-report").setDefValues("40")
                .setComments("Maximum unified diff lines printed directly in the console report (full diff is always saved under ./autoplug/logs/ and viewable via '.config diff').");
        config_git_max_file_size_kb = put(name, "config-git", "max-file-size-kb").setDefValues("512")
                .setComments("Skip text files larger than this size in KB to keep embedded Git snapshots fast and compact (default: 512).");
        config_git_include_paths = put(name, "config-git", "include-paths").setDefValues(
                "./"
        ).setComments(
                "Root directories/files tracked by embedded Git (default './' tracks ALL text configs across server root, plugins, mods, per-world paper-world.yml / Forge serverconfig/*.toml, proxies, and Steam/generic game servers).",
                "Allowed extensions: .yml, .yaml, .toml, .json, .json5, .properties, .conf, .cfg, .ini, .hocon, .xml, .txt.");
        config_git_exclude_paths = put(name, "config-git", "exclude-paths").setDefValues(
                "./autoplug",
                "./logs",
                "./crash-reports",
                "./cache",
                "./libraries",
                "./versions",
                "./.fabric",
                "./backups"
        ).setComments("Directories/files excluded from embedded Git tracking (binaries, world regions/playerdata, .env files, and AutoPlug secret configs are always excluded).");

        validateValues();
        save();
        unlockFile();
    }

    @Override
    public Yaml validateValues() {
        clampInt(staging_port_offset, 1, 50000, 1000);
        clampInt(staging_timeout_seconds, 10, 600, 90);
        clampInt(staging_soak_seconds, 0, 180, 10);
        clampInt(snapshots_max_snapshots, 1, 100, 10);
        clampInt(auto_rollback_health_window_seconds, 15, 3600, 180);
        clampInt(auto_rollback_max_crashes_in_window, 1, 10, 2);
        clampInt(release_maturity_min_age_hours, 0, 8760, 168);
        clampInt(malware_scan_min_safety_score, 0, 100, 60);
        clampInt(fim_interval_seconds, 15, 86400, 60);
        clampInt(safe_stop_wait_seconds, 1, 300, 20);
        clampInt(watchdog_check_interval_seconds, 5, 3600, 30);
        clampInt(watchdog_max_silent_seconds, 0, 86400, 300);
        clampInt(backup_verify_min_size_bytes, 0, Integer.MAX_VALUE, 1024);
        clampInt(backup_verify_max_size_drop_percent, 0, 99, 40);
        clampInt(config_git_boot_settle_seconds, 0, 120, 5);
        clampInt(config_git_max_diff_lines, 5, 500, 40);
        clampInt(config_git_max_file_size_kb, 16, 16384, 512);
        return this;
    }

    private static void clampInt(YamlSection sec, int min, int max, int fallback) {
        if (sec == null) return;
        try {
            int val = sec.asInt();
            if (val < min) sec.setValues(String.valueOf(min));
            else if (val > max) sec.setValues(String.valueOf(max));
        } catch (Exception ignored) {
            sec.setValues(String.valueOf(fallback));
        }
    }
}
