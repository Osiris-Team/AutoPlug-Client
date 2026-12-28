/*
 * Copyright (c) 2021-2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.safety;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.osiris.autoplug.client.configs.SafetyConfig;
import com.osiris.autoplug.client.utils.GD;
import com.osiris.jlib.logger.AL;
import org.apache.commons.io.FileUtils;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.*;

/**
 * Atomic pre-update delta snapshot &amp; rollback engine.
 * <p>
 * Before updating plugins, mods, or the server executable, captures only the exact files being
 * replaced (plus matching plugin config directories) into {@code ./autoplug/snapshots/<snapshotId>/}
 * together with a structured {@code manifest.json}. Rolling back restores the exact previous files
 * and removes newly introduced artifacts in under a second.
 */
public final class UpdateSnapshotManager {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public static final class SnapshotEntry {
        public String category; // PLUGIN, MOD, SERVER
        public String name;
        public String oldVersion;
        public String newVersion;
        public String originalPath;
        public String installedNewPath;
        public String backupRelPath;
        public String configOriginalPath;
        public String configBackupRelPath;
        public String oldSha256;
    }

    public static final class SnapshotManifest {
        public String id;
        public long createdAtMs;
        public String reason;
        public String healthStatus; // PENDING, VERIFIED_HEALTHY, ROLLED_BACK
        public List<SnapshotEntry> entries = new ArrayList<>();
    }

    public static final class RollbackResult {
        public final boolean success;
        public final String snapshotId;
        public final int restoredFiles;
        public final int removedNewFiles;
        public final String message;

        public RollbackResult(boolean success, String snapshotId, int restoredFiles, int removedNewFiles, String message) {
            this.success = success;
            this.snapshotId = snapshotId;
            this.restoredFiles = restoredFiles;
            this.removedNewFiles = removedNewFiles;
            this.message = message;
        }
    }

    private final File snapshotsRoot;
    private final int maxSnapshots;
    private final boolean includePluginConfigs;

    public UpdateSnapshotManager(@NotNull File snapshotsRoot, int maxSnapshots, boolean includePluginConfigs) {
        this.snapshotsRoot = snapshotsRoot;
        this.maxSnapshots = Math.max(1, maxSnapshots);
        this.includePluginConfigs = includePluginConfigs;
    }

    @NotNull
    public static UpdateSnapshotManager fromConfig() {
        File root = new File(GD.WORKING_DIR, "autoplug/snapshots");
        try {
            SafetyConfig cfg = new SafetyConfig();
            return new UpdateSnapshotManager(
                    root,
                    cfg.snapshots_max_snapshots.asInt(),
                    cfg.snapshots_include_plugin_configs.asBoolean()
            );
        } catch (Exception ignored) {
            return new UpdateSnapshotManager(root, 10, true);
        }
    }

    public static boolean isEnabledInConfig() {
        try {
            return new SafetyConfig().snapshots_enable.asBoolean();
        } catch (Exception ignored) {
            return false;
        }
    }

    /**
     * Starts a new snapshot folder and returns its manifest for recording individual file changes.
     */
    @NotNull
    public SnapshotManifest beginSnapshot(@NotNull String reason) throws IOException {
        if (!snapshotsRoot.exists() && !snapshotsRoot.mkdirs()) {
            throw new IOException("Failed to create snapshots directory: " + snapshotsRoot);
        }
        String baseId = new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date())
                + "-" + UUID.randomUUID().toString().substring(0, 6);
        File dir = new File(snapshotsRoot, baseId);
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("Failed to create snapshot directory: " + dir);
        }
        SnapshotManifest manifest = new SnapshotManifest();
        manifest.id = baseId;
        manifest.createdAtMs = System.currentTimeMillis();
        manifest.reason = reason;
        manifest.healthStatus = "PENDING";
        saveManifest(manifest);
        return manifest;
    }

    /**
     * Captures an existing artifact (and optional matching plugin config directory) prior to replacement.
     */
    @NotNull
    public synchronized SnapshotEntry captureBeforeReplace(@NotNull SnapshotManifest manifest,
                                              @NotNull String category,
                                              @NotNull String name,
                                              @Nullable String oldVersion,
                                              @Nullable String newVersion,
                                              @Nullable File oldFile,
                                              @Nullable File newDestFile) throws IOException {
        File snapDir = new File(snapshotsRoot, manifest.id);
        File filesDir = new File(snapDir, "files");
        if (!filesDir.exists()) filesDir.mkdirs();

        SnapshotEntry entry = new SnapshotEntry();
        entry.category = category;
        entry.name = name;
        entry.oldVersion = oldVersion;
        entry.newVersion = newVersion;
        entry.originalPath = oldFile != null ? oldFile.getAbsolutePath() : null;
        entry.installedNewPath = newDestFile != null ? newDestFile.getAbsolutePath() : null;

        if (oldFile != null && oldFile.isFile()) {
            String safeName = manifest.entries.size() + "_" + oldFile.getName().replaceAll("[^A-Za-z0-9._-]", "_");
            File backupFile = new File(filesDir, safeName);
            Files.copy(oldFile.toPath(), backupFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            entry.backupRelPath = "files/" + safeName;
            try {
                entry.oldSha256 = SupplyChainSecurityGate.sha256(oldFile);
            } catch (Exception ignored) {
            }

            if (includePluginConfigs && "PLUGIN".equalsIgnoreCase(category) && oldFile.getParentFile() != null) {
                File configFolder = new File(oldFile.getParentFile(), name);
                if (configFolder.isDirectory()) {
                    File configsRoot = new File(snapDir, "configs");
                    if (!configsRoot.exists()) configsRoot.mkdirs();
                    String cfgFolderName = manifest.entries.size() + "_" + name.replaceAll("[^A-Za-z0-9._-]", "_");
                    File cfgBackup = new File(configsRoot, cfgFolderName);
                    FileUtils.copyDirectory(configFolder, cfgBackup);
                    entry.configOriginalPath = configFolder.getAbsolutePath();
                    entry.configBackupRelPath = "configs/" + cfgFolderName;
                }
            }
        }

        manifest.entries.add(entry);
        saveManifest(manifest);
        return entry;
    }

    /**
     * Finalizes the snapshot, prunes old snapshots beyond retention, or deletes an empty snapshot.
     */
    public synchronized void finalizeSnapshot(@NotNull SnapshotManifest manifest) {
        if (manifest.entries.isEmpty()) {
            FileUtils.deleteQuietly(new File(snapshotsRoot, manifest.id));
            return;
        }
        try {
            saveManifest(manifest);
            pruneOldSnapshots();
        } catch (Exception e) {
            AL.warn("Failed to finalize snapshot " + manifest.id + ": " + e.getMessage());
        }
    }

    public synchronized void updateHealthStatus(@NotNull String snapshotId, @NotNull String healthStatus) {
        SnapshotManifest m = loadManifest(snapshotId);
        if (m == null) return;
        m.healthStatus = healthStatus;
        try {
            saveManifest(m);
        } catch (Exception e) {
            AL.warn("Failed to update snapshot health status: " + e.getMessage());
        }
    }

    @NotNull
    public List<SnapshotManifest> listSnapshots() {
        List<SnapshotManifest> list = new ArrayList<>();
        if (!snapshotsRoot.isDirectory()) return list;
        File[] dirs = snapshotsRoot.listFiles();
        if (dirs == null) return list;
        for (File d : dirs) {
            if (!d.isDirectory()) continue;
            SnapshotManifest m = loadManifest(d.getName());
            if (m != null) list.add(m);
        }
        list.sort((a, b) -> Long.compare(b.createdAtMs, a.createdAtMs));
        return list;
    }

    @Nullable
    public SnapshotManifest loadManifest(@NotNull String snapshotId) {
        File manifestFile = new File(new File(snapshotsRoot, snapshotId), "manifest.json");
        if (!manifestFile.isFile()) return null;
        try {
            String raw = new String(Files.readAllBytes(manifestFile.toPath()), StandardCharsets.UTF_8);
            return GSON.fromJson(raw, SnapshotManifest.class);
        } catch (Exception e) {
            AL.warn("Failed to read snapshot manifest " + snapshotId + ": " + e.getMessage());
            return null;
        }
    }

    @NotNull
    public RollbackResult rollbackLatest() {
        List<SnapshotManifest> list = listSnapshots();
        if (list.isEmpty()) {
            return new RollbackResult(false, "", 0, 0, "No update snapshots found in " + snapshotsRoot.getAbsolutePath());
        }
        return rollback(list.get(0).id);
    }

    /**
     * Restores backed-up artifacts and removes newly installed files from the given snapshot.
     * Caller should ensure the server is stopped before rolling back live JARs.
     */
    @NotNull
    public synchronized RollbackResult rollback(@NotNull String snapshotId) {
        SnapshotManifest manifest = loadManifest(snapshotId);
        if (manifest == null) {
            return new RollbackResult(false, snapshotId, 0, 0, "Snapshot not found: " + snapshotId);
        }
        File snapDir = new File(snapshotsRoot, snapshotId);
        int restored = 0;
        int removed = 0;

        // Roll back in reverse order of application
        for (int i = manifest.entries.size() - 1; i >= 0; i--) {
            SnapshotEntry entry = manifest.entries.get(i);
            try {
                if (entry.installedNewPath != null && !entry.installedNewPath.isEmpty()) {
                    File newFile = new File(entry.installedNewPath);
                    if (newFile.isFile() && newFile.delete()) {
                        removed++;
                    }
                }
                if (entry.backupRelPath != null && entry.originalPath != null) {
                    File backupFile = new File(snapDir, entry.backupRelPath);
                    File originalFile = new File(entry.originalPath);
                    if (backupFile.isFile()) {
                        if (originalFile.getParentFile() != null) {
                            originalFile.getParentFile().mkdirs();
                        }
                        Files.copy(backupFile.toPath(), originalFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
                        restored++;
                    }
                }
                if (entry.configBackupRelPath != null && entry.configOriginalPath != null) {
                    File cfgBackup = new File(snapDir, entry.configBackupRelPath);
                    File cfgTarget = new File(entry.configOriginalPath);
                    if (cfgBackup.isDirectory()) {
                        if (cfgTarget.exists()) FileUtils.deleteDirectory(cfgTarget);
                        FileUtils.copyDirectory(cfgBackup, cfgTarget);
                    }
                }
            } catch (Exception e) {
                return new RollbackResult(false, snapshotId, restored, removed,
                        "Rollback failed on '" + entry.name + "': " + e.getMessage());
            }
        }

        manifest.healthStatus = "ROLLED_BACK";
        try {
            saveManifest(manifest);
        } catch (Exception ignored) {
        }
        return new RollbackResult(true, snapshotId, restored, removed,
                "Rolled back snapshot " + snapshotId + " (restored " + restored + " artifact(s), removed " + removed + " updated file(s)).");
    }

    private void saveManifest(@NotNull SnapshotManifest manifest) throws IOException {
        File snapDir = new File(snapshotsRoot, manifest.id);
        if (!snapDir.exists()) snapDir.mkdirs();
        Path target = new File(snapDir, "manifest.json").toPath();
        Files.write(target, GSON.toJson(manifest).getBytes(StandardCharsets.UTF_8));
    }

    private void pruneOldSnapshots() {
        List<SnapshotManifest> list = listSnapshots();
        if (list.size() <= maxSnapshots) return;
        for (int i = maxSnapshots; i < list.size(); i++) {
            FileUtils.deleteQuietly(new File(snapshotsRoot, list.get(i).id));
        }
    }
}
