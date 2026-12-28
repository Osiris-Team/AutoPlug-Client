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
import com.osiris.autoplug.client.configs.UpdaterConfig;
import com.osiris.autoplug.client.managers.FileManager;
import com.osiris.autoplug.client.tasks.updater.mods.MinecraftMod;
import com.osiris.autoplug.client.tasks.updater.plugins.MinecraftPlugin;
import com.osiris.autoplug.client.utils.GD;
import com.osiris.autoplug.client.utils.UtilsJar;
import com.osiris.autoplug.client.utils.UtilsMinecraft;
import com.osiris.jlib.logger.AL;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;

/**
 * Reproducible Server State Lockfile ({@code autoplug-lock.json}).
 * <p>
 * Captures exact versions and SHA-256 checksums of the server executable, Java runtime,
 * installed plugins, and installed mods so administrators can verify integrity across
 * Staging -&gt; Production promotions and multi-server fleets.
 */
public final class LockfileManager {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public static final class ArtifactEntry {
        public String name;
        public String version;
        public String fileName;
        public long sizeBytes;
        public String sha256;
    }

    public static final class LockfileData {
        public int schemaVersion = 1;
        public long generatedAtMs;
        public String javaVersion;
        public String serverSoftware;
        public String mcVersion;
        @Nullable
        public ArtifactEntry serverExecutable;
        public List<ArtifactEntry> plugins = new ArrayList<>();
        public List<ArtifactEntry> mods = new ArrayList<>();
    }

    public static final class VerificationReport {
        public final int matchedCount;
        public final List<String> drifted = new ArrayList<>();
        public final List<String> missing = new ArrayList<>();
        public final List<String> extra = new ArrayList<>();

        public VerificationReport(int matchedCount) {
            this.matchedCount = matchedCount;
        }

        public boolean isClean() {
            return drifted.isEmpty() && missing.isEmpty() && extra.isEmpty();
        }
    }

    private LockfileManager() {
    }

    @NotNull
    public static File resolveLockfilePath() {
        try {
            SafetyConfig cfg = new SafetyConfig();
            String raw = cfg.lockfile_path.asString();
            if (raw != null && !raw.trim().isEmpty()) {
                return FileManager.convertRelativeToAbsolutePath(raw.trim());
            }
        } catch (Exception ignored) {
        }
        return new File(GD.WORKING_DIR, "autoplug/autoplug-lock.json");
    }

    public static void autoUpdateIfEnabled() {
        try {
            SafetyConfig cfg = new SafetyConfig();
            if (!cfg.lockfile_enable.asBoolean() || !cfg.lockfile_auto_update.asBoolean()) return;
            UpdaterConfig uc = new UpdaterConfig();
            File pluginsDir = FileManager.convertRelativeToAbsolutePath(uc.plugins_updater_path.asString());
            File modsDir = FileManager.convertRelativeToAbsolutePath(uc.mods_updater_path.asString());
            File serverJar = new UtilsJar().determineServerJar();
            String software = uc.server_software.asString();
            String mcVer = uc.server_updater_version.asString();
            File lockFile = resolveLockfilePath();
            captureAndWrite(serverJar, pluginsDir, modsDir, software, mcVer, lockFile);
            AL.info("[Safety] Updated lockfile: " + lockFile.getAbsolutePath());
        } catch (Exception e) {
            AL.warn("[Safety] Failed to auto-update lockfile: " + e.getMessage());
        }
    }

    @NotNull
    public static LockfileData capture(@Nullable File serverJar,
                                       @Nullable File pluginsDir,
                                       @Nullable File modsDir,
                                       @Nullable String serverSoftware,
                                       @Nullable String mcVersion) throws Exception {
        LockfileData data = new LockfileData();
        data.generatedAtMs = System.currentTimeMillis();
        data.javaVersion = System.getProperty("java.version");
        data.serverSoftware = serverSoftware;
        data.mcVersion = mcVersion;

        if (serverJar != null && serverJar.isFile()) {
            data.serverExecutable = toArtifactEntry(serverJar.getName(), mcVersion, serverJar);
        }

        UtilsMinecraft um = new UtilsMinecraft();
        if (pluginsDir != null && pluginsDir.isDirectory()) {
            Map<String, MinecraftPlugin> byPath = new HashMap<>();
            try {
                for (MinecraftPlugin pl : um.getPlugins(pluginsDir)) {
                    if (pl.getInstallationPath() != null) {
                        byPath.put(new File(pl.getInstallationPath()).getName(), pl);
                    }
                }
            } catch (Exception ignored) {
            }
            File[] files = pluginsDir.listFiles();
            if (files != null) {
                Arrays.sort(files, Comparator.comparing(File::getName, String.CASE_INSENSITIVE_ORDER));
                for (File f : files) {
                    if (!f.isFile() || !f.getName().toLowerCase(Locale.ROOT).endsWith(".jar")) continue;
                    MinecraftPlugin pl = byPath.get(f.getName());
                    String name = (pl != null && pl.getName() != null) ? pl.getName() : stripJar(f.getName());
                    String ver = pl != null ? pl.getVersion() : null;
                    data.plugins.add(toArtifactEntry(name, ver, f));
                }
            }
        }

        if (modsDir != null && modsDir.isDirectory()) {
            Map<String, MinecraftMod> byPath = new HashMap<>();
            try {
                for (MinecraftMod m : um.getMods(modsDir)) {
                    if (m.installationPath != null) {
                        byPath.put(new File(m.installationPath).getName(), m);
                    }
                }
            } catch (Exception ignored) {
            }
            File[] files = modsDir.listFiles();
            if (files != null) {
                Arrays.sort(files, Comparator.comparing(File::getName, String.CASE_INSENSITIVE_ORDER));
                for (File f : files) {
                    if (!f.isFile() || !f.getName().toLowerCase(Locale.ROOT).endsWith(".jar")) continue;
                    MinecraftMod m = byPath.get(f.getName());
                    String name = (m != null && m.getName() != null) ? m.getName() : stripJar(f.getName());
                    String ver = m != null ? m.getVersion() : null;
                    data.mods.add(toArtifactEntry(name, ver, f));
                }
            }
        }

        return data;
    }

    @NotNull
    public static LockfileData captureAndWrite(@Nullable File serverJar,
                                               @Nullable File pluginsDir,
                                               @Nullable File modsDir,
                                               @Nullable String serverSoftware,
                                               @Nullable String mcVersion,
                                               @NotNull File lockfileDest) throws Exception {
        LockfileData data = capture(serverJar, pluginsDir, modsDir, serverSoftware, mcVersion);
        if (lockfileDest.getParentFile() != null) lockfileDest.getParentFile().mkdirs();
        Files.write(lockfileDest.toPath(), GSON.toJson(data).getBytes(StandardCharsets.UTF_8));
        return data;
    }

    @Nullable
    public static LockfileData read(@NotNull File lockfile) throws IOException {
        if (!lockfile.isFile()) return null;
        String raw = new String(Files.readAllBytes(lockfile.toPath()), StandardCharsets.UTF_8);
        return GSON.fromJson(raw, LockfileData.class);
    }

    @NotNull
    public static VerificationReport verify(@NotNull LockfileData expected, @NotNull LockfileData actual) {
        int matched = 0;
        List<String> drifted = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        List<String> extra = new ArrayList<>();

        if (expected.serverExecutable != null) {
            if (actual.serverExecutable == null) {
                missing.add("server:" + expected.serverExecutable.fileName);
            } else if (Objects.equals(expected.serverExecutable.sha256, actual.serverExecutable.sha256)) {
                matched++;
            } else {
                drifted.add("server:" + expected.serverExecutable.fileName + " (sha256 changed)");
            }
        }

        matched += compareLists("plugin", expected.plugins, actual.plugins, drifted, missing, extra);
        matched += compareLists("mod", expected.mods, actual.mods, drifted, missing, extra);

        VerificationReport report = new VerificationReport(matched);
        report.drifted.addAll(drifted);
        report.missing.addAll(missing);
        report.extra.addAll(extra);
        return report;
    }

    private static int compareLists(String kind,
                                    List<ArtifactEntry> expected,
                                    List<ArtifactEntry> actual,
                                    List<String> drifted,
                                    List<String> missing,
                                    List<String> extra) {
        int matched = 0;
        Map<String, ArtifactEntry> expectedByName = new LinkedHashMap<>();
        for (ArtifactEntry e : expected) expectedByName.put(e.name.toLowerCase(Locale.ROOT), e);
        Map<String, ArtifactEntry> actualByName = new LinkedHashMap<>();
        for (ArtifactEntry a : actual) actualByName.put(a.name.toLowerCase(Locale.ROOT), a);

        for (Map.Entry<String, ArtifactEntry> entry : expectedByName.entrySet()) {
            ArtifactEntry exp = entry.getValue();
            ArtifactEntry act = actualByName.get(entry.getKey());
            if (act == null) {
                missing.add(kind + ":" + exp.name + " (" + exp.fileName + ")");
            } else if (Objects.equals(exp.sha256, act.sha256)) {
                matched++;
            } else {
                drifted.add(kind + ":" + exp.name + " (" + exp.version + " -> " + act.version + ", sha256 mismatch)");
            }
        }
        for (Map.Entry<String, ArtifactEntry> entry : actualByName.entrySet()) {
            if (!expectedByName.containsKey(entry.getKey())) {
                ArtifactEntry act = entry.getValue();
                extra.add(kind + ":" + act.name + " (" + act.fileName + ")");
            }
        }
        return matched;
    }

    private static ArtifactEntry toArtifactEntry(String name, @Nullable String version, File file) throws Exception {
        ArtifactEntry e = new ArtifactEntry();
        e.name = name;
        e.version = version;
        e.fileName = file.getName();
        e.sizeBytes = file.length();
        e.sha256 = SupplyChainSecurityGate.sha256(file);
        return e;
    }

    private static String stripJar(String fileName) {
        return fileName.toLowerCase(Locale.ROOT).endsWith(".jar")
                ? fileName.substring(0, fileName.length() - 4) : fileName;
    }
}
