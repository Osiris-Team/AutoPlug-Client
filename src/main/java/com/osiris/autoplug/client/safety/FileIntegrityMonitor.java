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
import com.google.gson.reflect.TypeToken;
import com.osiris.autoplug.client.configs.SafetyConfig;
import com.osiris.autoplug.client.configs.UpdaterConfig;
import com.osiris.autoplug.client.managers.FileManager;
import com.osiris.autoplug.client.utils.GD;
import com.osiris.autoplug.client.utils.UtilsJar;
import com.osiris.jlib.logger.AL;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Runtime File Integrity Monitor (FIM).
 * <p>
 * Disabled by default. When enabled in {@code safety.yml}, records SHA-256 hashes of critical
 * server files ({@code server.jar}, {@code plugins/*.jar}, {@code mods/*.jar}, {@code ops.json},
 * {@code whitelist.json}, {@code server.properties}) and periodically alerts if any file is
 * added, modified, or removed outside an authorized AutoPlug update.
 */
public final class FileIntegrityMonitor {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Type MAP_TYPE = new TypeToken<Map<String, String>>() {}.getType();

    private static volatile Thread monitorThread;
    private static volatile boolean running = false;

    public static final class FimCheckResult {
        public final int monitoredFiles;
        public final List<String> added = new ArrayList<>();
        public final List<String> modified = new ArrayList<>();
        public final List<String> removed = new ArrayList<>();

        public FimCheckResult(int monitoredFiles) {
            this.monitoredFiles = monitoredFiles;
        }

        public boolean isClean() {
            return added.isEmpty() && modified.isEmpty() && removed.isEmpty();
        }
    }

    private FileIntegrityMonitor() {
    }

    public static synchronized void startIfEnabled() {
        stop();
        try {
            SafetyConfig cfg = new SafetyConfig();
            if (!cfg.fim_enable.asBoolean()) return;
            int intervalSeconds = Math.max(15, cfg.fim_interval_seconds.asInt());
            File baselineFile = getBaselineFile();
            if (!baselineFile.isFile()) {
                refreshBaseline();
                AL.info("[FIM] Initialized File Integrity Monitor baseline (" + baselineFile.getAbsolutePath() + ").");
            }
            running = true;
            monitorThread = new Thread(() -> {
                while (running) {
                    try {
                        Thread.sleep(intervalSeconds * 1000L);
                        if (!running) break;
                        FimCheckResult res = checkNow();
                        if (res != null && !res.isClean()) {
                            logAlerts(res);
                        }
                    } catch (InterruptedException ignored) {
                        break;
                    } catch (Exception e) {
                        AL.warn("[FIM] Integrity check error: " + e.getMessage());
                    }
                }
            }, "AutoPlug-FIM");
            monitorThread.setDaemon(true);
            monitorThread.start();
            AL.info("[FIM] Started File Integrity Monitor (interval: " + intervalSeconds + "s).");
        } catch (Exception e) {
            AL.warn("[FIM] Failed to start File Integrity Monitor: " + e.getMessage());
        }
    }

    public static synchronized void stop() {
        running = false;
        Thread t = monitorThread;
        monitorThread = null;
        if (t != null) {
            t.interrupt();
        }
    }

    public static void reloadFromConfig() {
        startIfEnabled();
    }

    public static boolean isRunning() {
        return running && monitorThread != null && monitorThread.isAlive();
    }

    public static void refreshBaselineIfEnabled() {
        try {
            if (new SafetyConfig().fim_enable.asBoolean()) {
                refreshBaseline();
            }
        } catch (Exception ignored) {
        }
    }

    @NotNull
    public static File getBaselineFile() {
        return new File(GD.WORKING_DIR, "autoplug/safety/fim-baseline.json");
    }

    @NotNull
    public static Map<String, String> refreshBaseline() throws Exception {
        Map<String, String> snapshot = computeCurrentHashes(GD.WORKING_DIR, resolvePluginsDir(), resolveModsDir(), resolveServerJar());
        writeBaseline(getBaselineFile(), snapshot);
        return snapshot;
    }

    @Nullable
    public static FimCheckResult checkNow() throws Exception {
        File baselineFile = getBaselineFile();
        if (!baselineFile.isFile()) return null;
        Map<String, String> baseline = readBaseline(baselineFile);
        Map<String, String> current = computeCurrentHashes(GD.WORKING_DIR, resolvePluginsDir(), resolveModsDir(), resolveServerJar());
        return compare(baseline, current);
    }

    @NotNull
    public static Map<String, String> computeCurrentHashes(@NotNull File workingDir,
                                                           @Nullable File pluginsDir,
                                                           @Nullable File modsDir,
                                                           @Nullable File serverJar) throws Exception {
        Map<String, String> hashes = new TreeMap<>();
        Path base = workingDir.toPath().toAbsolutePath().normalize();

        if (serverJar != null && serverJar.isFile()) {
            addHashed(hashes, base, serverJar);
        }
        String[] criticalTopFiles = new String[]{"ops.json", "whitelist.json", "banned-ips.json", "server.properties"};
        for (String name : criticalTopFiles) {
            File f = new File(workingDir, name);
            if (f.isFile()) addHashed(hashes, base, f);
        }
        hashJarFolder(hashes, base, pluginsDir);
        hashJarFolder(hashes, base, modsDir);
        return hashes;
    }

    @NotNull
    public static FimCheckResult compare(@NotNull Map<String, String> baseline, @NotNull Map<String, String> current) {
        FimCheckResult res = new FimCheckResult(current.size());
        for (Map.Entry<String, String> e : baseline.entrySet()) {
            String curHash = current.get(e.getKey());
            if (curHash == null) {
                res.removed.add(e.getKey());
            } else if (!curHash.equalsIgnoreCase(e.getValue())) {
                res.modified.add(e.getKey());
            }
        }
        for (String key : current.keySet()) {
            if (!baseline.containsKey(key)) {
                res.added.add(key);
            }
        }
        return res;
    }

    public static void writeBaseline(@NotNull File baselineFile, @NotNull Map<String, String> hashes) throws Exception {
        if (baselineFile.getParentFile() != null) baselineFile.getParentFile().mkdirs();
        Files.write(baselineFile.toPath(), GSON.toJson(hashes).getBytes(StandardCharsets.UTF_8));
    }

    @NotNull
    public static Map<String, String> readBaseline(@NotNull File baselineFile) throws Exception {
        String raw = new String(Files.readAllBytes(baselineFile.toPath()), StandardCharsets.UTF_8);
        Map<String, String> map = GSON.fromJson(raw, MAP_TYPE);
        return map != null ? map : new TreeMap<>();
    }

    public static void logAlerts(@NotNull FimCheckResult res) {
        AL.warn("[FIM ALERT] Unexpected file-system changes detected outside AutoPlug!");
        for (String f : res.added) AL.warn("  [FIM +ADDED] " + f);
        for (String f : res.modified) AL.warn("  [FIM ~MODIFIED] " + f);
        for (String f : res.removed) AL.warn("  [FIM -REMOVED] " + f);
        AL.warn("[FIM] Run '.safety fim baseline' after verifying these changes are authorized.");
    }

    private static void hashJarFolder(Map<String, String> hashes, Path base, @Nullable File dir) throws Exception {
        if (dir == null || !dir.isDirectory()) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.isFile() && f.getName().toLowerCase(Locale.ROOT).endsWith(".jar")) {
                addHashed(hashes, base, f);
            }
        }
    }

    private static void addHashed(Map<String, String> hashes, Path base, File f) throws Exception {
        Path norm = f.toPath().toAbsolutePath().normalize();
        String key = norm.startsWith(base) ? base.relativize(norm).toString().replace('\\', '/') : norm.toString();
        hashes.put(key, SupplyChainSecurityGate.sha256(f));
    }

    @Nullable
    private static File resolvePluginsDir() {
        try {
            return FileManager.convertRelativeToAbsolutePath(new UpdaterConfig().plugins_updater_path.asString());
        } catch (Exception ignored) {
            return new File(GD.WORKING_DIR, "plugins");
        }
    }

    @Nullable
    private static File resolveModsDir() {
        try {
            return FileManager.convertRelativeToAbsolutePath(new UpdaterConfig().mods_updater_path.asString());
        } catch (Exception ignored) {
            return new File(GD.WORKING_DIR, "mods");
        }
    }

    @Nullable
    private static File resolveServerJar() {
        try {
            return new UtilsJar().determineServerJar();
        } catch (Exception ignored) {
            return null;
        }
    }
}
