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
import com.osiris.autoplug.client.Server;
import com.osiris.autoplug.client.configs.SafetyConfig;
import com.osiris.autoplug.client.utils.GD;
import com.osiris.jlib.logger.AL;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * Automated post-update health monitor &amp; boot-loop / fatal-error rollback guard.
 * <p>
 * When an update batch installs with snapshots enabled, records a persisted pending health window
 * ({@code ./autoplug/snapshots/pending-health.json}) that stacks snapshots from all updaters in the
 * same startup cycle (server + plugins + mods). Uses zero-disk-I/O in-memory caching on the console
 * hot path so busy servers are never slowed down. If {@code safety.snapshots.auto-rollback.enable}
 * is true and the server hits fatal linkage errors or repeated crashes within the health window,
 * automatically rolls back all armed snapshots in reverse order via {@link Server#executeAtomicRestart}
 * and clears the pending marker so it never enters an infinite rollback loop.
 */
public final class PostUpdateHealthMonitor {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Pattern FATAL_UPDATE_LOG_PATTERN = Pattern.compile(
            "(?i)(java\\.lang\\.NoSuchMethodError|java\\.lang\\.NoClassDefFoundError|java\\.lang\\.UnsupportedClassVersionError|java\\.lang\\.AbstractMethodError|Failed to start the minecraft server|Encountered an unexpected exception)");
    private static final long STACK_SAME_CYCLE_MS = 15 * 60_000L;

    public static final class PendingState {
        public String snapshotId;
        public List<String> snapshotIds = new ArrayList<>();
        public long armedAtMs;
        public int crashCount;
        public String triggerReason;

        @NotNull
        public List<String> getEffectiveSnapshotIds() {
            Set<String> ordered = new LinkedHashSet<>();
            if (snapshotIds != null) {
                for (String id : snapshotIds) {
                    if (id != null && !id.trim().isEmpty()) ordered.add(id.trim());
                }
            }
            if (snapshotId != null && !snapshotId.trim().isEmpty()) {
                ordered.add(snapshotId.trim());
            }
            return new ArrayList<>(ordered);
        }
    }

    private static final Object STATE_LOCK = new Object();
    private static final AtomicBoolean rollbackInProgress = new AtomicBoolean(false);

    // Zero-disk-I/O caches for the high-frequency console line hot path
    private static volatile boolean pendingCacheInitialized = false;
    private static volatile File cachedPendingRoot = null;
    private static volatile PendingState cachedPendingState = null;

    private static volatile boolean configCacheInitialized = false;
    private static volatile boolean cachedAutoRollbackEnabled = false;
    private static volatile int cachedWindowSeconds = 300;
    private static volatile boolean cachedRollbackOnFatal = true;

    private PostUpdateHealthMonitor() {
    }

    public static void reloadFromConfig() {
        try {
            SafetyConfig cfg = new SafetyConfig();
            cachedAutoRollbackEnabled = cfg.auto_rollback_enable.asBoolean();
            cachedWindowSeconds = Math.max(1, cfg.auto_rollback_health_window_seconds.asInt());
            cachedRollbackOnFatal = cfg.auto_rollback_on_fatal_log.asBoolean();
            configCacheInitialized = true;
        } catch (Exception ignored) {
            cachedAutoRollbackEnabled = false;
            configCacheInitialized = true;
        }
    }

    /** Clears in-memory caches (primarily for unit tests or after external file edits). */
    public static void invalidateCache() {
        synchronized (STATE_LOCK) {
            pendingCacheInitialized = false;
            cachedPendingRoot = null;
            cachedPendingState = null;
            configCacheInitialized = false;
        }
    }

    public static void armForSnapshot(@NotNull String snapshotId) {
        armForSnapshot(new File(GD.WORKING_DIR, "autoplug/snapshots"), snapshotId, System.currentTimeMillis());
        reloadFromConfig();
    }

    /**
     * Arms the post-update health monitor for {@code snapshotId}. If another updater already armed
     * a snapshot in the same startup cycle (e.g. ServerUpdater + PluginsUpdater + ModsUpdater),
     * appends {@code snapshotId} so an auto-rollback restores the full update batch in reverse order.
     */
    public static void armForSnapshot(@NotNull File snapshotsRoot, @NotNull String snapshotId, long nowMs) {
        synchronized (STATE_LOCK) {
            try {
                if (!snapshotsRoot.exists()) snapshotsRoot.mkdirs();
                PendingState existing = loadPendingState(snapshotsRoot);
                PendingState state;
                if (existing != null && existing.crashCount == 0
                        && (nowMs - existing.armedAtMs) >= 0
                        && (nowMs - existing.armedAtMs) <= STACK_SAME_CYCLE_MS) {
                    state = existing;
                    List<String> ids = state.getEffectiveSnapshotIds();
                    if (!ids.contains(snapshotId)) {
                        ids.add(snapshotId);
                    }
                    state.snapshotIds = ids;
                    state.snapshotId = snapshotId;
                    state.armedAtMs = nowMs;
                } else {
                    state = new PendingState();
                    state.snapshotId = snapshotId;
                    state.snapshotIds = new ArrayList<>(Collections.singletonList(snapshotId));
                    state.armedAtMs = nowMs;
                    state.crashCount = 0;
                }
                savePendingState(snapshotsRoot, state);
                cachedPendingRoot = snapshotsRoot;
                cachedPendingState = state;
                pendingCacheInitialized = true;
            } catch (Exception e) {
                AL.warn("[Safety] Failed to arm post-update health monitor: " + e.getMessage());
            }
        }
    }

    /**
     * Called on each live server console line. Zero disk I/O on the hot path via in-memory caching.
     */
    public static void onServerConsoleLine(@Nullable String line) {
        if (line == null || line.isEmpty()) return;
        File snapshotsRoot = new File(GD.WORKING_DIR, "autoplug/snapshots");
        PendingState state = getCachedPendingState(snapshotsRoot);
        if (state == null) return;

        if (!configCacheInitialized) {
            reloadFromConfig();
        }
        if (!cachedAutoRollbackEnabled) return;

        int windowSec = cachedWindowSeconds;
        boolean rollbackOnFatal = cachedRollbackOnFatal;

        long now = System.currentTimeMillis();
        if (isWindowExpired(state, windowSec, now)) {
            markHealthyAndClear(snapshotsRoot, state.getEffectiveSnapshotIds());
            return;
        }

        if (rollbackOnFatal && isFatalUpdateErrorLine(line)) {
            triggerAutoRollbackAsync(snapshotsRoot, state.getEffectiveSnapshotIds(),
                    "Fatal post-update log error detected: " + line.trim());
        }
    }

    @Nullable
    private static PendingState getCachedPendingState(@NotNull File snapshotsRoot) {
        if (pendingCacheInitialized && snapshotsRoot.equals(cachedPendingRoot)) {
            return cachedPendingState;
        }
        synchronized (STATE_LOCK) {
            if (pendingCacheInitialized && snapshotsRoot.equals(cachedPendingRoot)) {
                return cachedPendingState;
            }
            cachedPendingRoot = snapshotsRoot;
            cachedPendingState = loadPendingState(snapshotsRoot);
            pendingCacheInitialized = true;
            return cachedPendingState;
        }
    }

    /**
     * Called when the server exits unexpectedly with a non-zero exit code.
     *
     * @return {@code true} if auto-rollback handled the recovery (caller should NOT perform normal crash restart).
     */
    public static boolean onUnexpectedServerCrash(int exitCode) {
        File snapshotsRoot = new File(GD.WORKING_DIR, "autoplug/snapshots");
        boolean enabled;
        int windowSec;
        int maxCrashes;
        try {
            SafetyConfig cfg = new SafetyConfig();
            enabled = cfg.auto_rollback_enable.asBoolean();
            windowSec = cfg.auto_rollback_health_window_seconds.asInt();
            maxCrashes = cfg.auto_rollback_max_crashes_in_window.asInt();
            cachedAutoRollbackEnabled = enabled;
            cachedWindowSeconds = Math.max(1, windowSec);
            cachedRollbackOnFatal = cfg.auto_rollback_on_fatal_log.asBoolean();
            configCacheInitialized = true;
        } catch (Exception ignored) {
            return false;
        }
        if (!enabled) return false;

        boolean shouldRollback = recordCrashAndShouldRollback(snapshotsRoot, windowSec, maxCrashes, System.currentTimeMillis());
        if (!shouldRollback) return false;

        PendingState state = loadPendingState(snapshotsRoot);
        if (state == null) return false;
        executeRollbackAndRestart(snapshotsRoot, state.getEffectiveSnapshotIds(),
                "Server crashed " + state.crashCount + " time(s) (exitCode=" + exitCode + ") within "
                        + windowSec + "s post-update health window.");
        return true;
    }

    static boolean recordCrashAndShouldRollback(@NotNull File snapshotsRoot,
                                                int windowSeconds,
                                                int maxCrashesInWindow,
                                                long nowMs) {
        synchronized (STATE_LOCK) {
            PendingState state = loadPendingState(snapshotsRoot);
            if (state == null) return false;
            if (isWindowExpired(state, windowSeconds, nowMs)) {
                markHealthyAndClear(snapshotsRoot, state.getEffectiveSnapshotIds());
                return false;
            }
            state.crashCount++;
            try {
                savePendingState(snapshotsRoot, state);
                cachedPendingRoot = snapshotsRoot;
                cachedPendingState = state;
                pendingCacheInitialized = true;
            } catch (Exception ignored) {
            }
            return state.crashCount >= Math.max(1, maxCrashesInWindow);
        }
    }

    public static boolean isFatalUpdateErrorLine(@Nullable String line) {
        return line != null && FATAL_UPDATE_LOG_PATTERN.matcher(line).find();
    }

    public static boolean isWindowExpired(@NotNull PendingState state, int windowSeconds, long nowMs) {
        return (nowMs - state.armedAtMs) > (Math.max(1, windowSeconds) * 1000L);
    }

    private static void triggerAutoRollbackAsync(@NotNull File snapshotsRoot,
                                                 @NotNull List<String> snapshotIds,
                                                 @NotNull String reason) {
        if (snapshotIds.isEmpty()) return;
        if (!rollbackInProgress.compareAndSet(false, true)) return;
        Thread t = new Thread(() -> {
            try {
                executeRollbackAndRestart(snapshotsRoot, snapshotIds, reason);
            } finally {
                rollbackInProgress.set(false);
            }
        }, "AutoPlug-AutoRollback");
        t.setDaemon(true);
        t.start();
    }

    /**
     * Rolls back all provided {@code snapshotIds} in reverse chronological order (newest first).
     */
    static boolean rollbackAllReverse(@NotNull UpdateSnapshotManager manager, @NotNull List<String> snapshotIds) {
        boolean anySuccess = false;
        for (int i = snapshotIds.size() - 1; i >= 0; i--) {
            String id = snapshotIds.get(i);
            UpdateSnapshotManager.RollbackResult result = manager.rollback(id);
            if (result.success) {
                anySuccess = true;
                AL.info("[AUTO-ROLLBACK] " + result.message);
            } else {
                AL.warn("[AUTO-ROLLBACK] Rollback failed for " + id + ": " + result.message);
            }
        }
        return anySuccess;
    }

    private static void executeRollbackAndRestart(@NotNull File snapshotsRoot,
                                                  @NotNull List<String> snapshotIds,
                                                  @NotNull String reason) {
        AL.warn("[AUTO-ROLLBACK] Triggered for " + snapshotIds.size() + " snapshot(s) " + snapshotIds + ": " + reason);
        clearPendingState(snapshotsRoot); // Always clear BEFORE restart so we never loop!
        final boolean[] restoredAny = new boolean[]{false};
        Server.executeAtomicRestart(false, () -> {
            UpdateSnapshotManager manager = UpdateSnapshotManager.fromConfig();
            restoredAny[0] = rollbackAllReverse(manager, snapshotIds);
            if (restoredAny[0]) {
                LockfileManager.autoUpdateIfEnabled();
                FileIntegrityMonitor.refreshBaselineIfEnabled();
                AL.info("[AUTO-ROLLBACK] Restarting server on restored known-good state...");
            }
        });
    }

    private static void markHealthyAndClear(@NotNull File snapshotsRoot, @NotNull List<String> snapshotIds) {
        clearPendingState(snapshotsRoot);
        try {
            UpdateSnapshotManager mgr = new UpdateSnapshotManager(snapshotsRoot, 10, true);
            for (String id : snapshotIds) {
                mgr.updateHealthStatus(id, "VERIFIED_HEALTHY");
            }
        } catch (Exception ignored) {
        }
    }

    @Nullable
    public static PendingState loadPendingState(@NotNull File snapshotsRoot) {
        File f = new File(snapshotsRoot, "pending-health.json");
        if (!f.isFile()) return null;
        try {
            String raw = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            PendingState st = GSON.fromJson(raw, PendingState.class);
            if (st == null || st.getEffectiveSnapshotIds().isEmpty()) return null;
            return st;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static void savePendingState(@NotNull File snapshotsRoot, @NotNull PendingState state) throws Exception {
        File f = new File(snapshotsRoot, "pending-health.json");
        Files.write(f.toPath(), GSON.toJson(state).getBytes(StandardCharsets.UTF_8));
    }

    public static void clearPendingState(@NotNull File snapshotsRoot) {
        synchronized (STATE_LOCK) {
            File f = new File(snapshotsRoot, "pending-health.json");
            if (f.exists()) f.delete();
            if (snapshotsRoot.equals(cachedPendingRoot)) {
                cachedPendingState = null;
                pendingCacheInitialized = true;
            }
        }
    }
}
