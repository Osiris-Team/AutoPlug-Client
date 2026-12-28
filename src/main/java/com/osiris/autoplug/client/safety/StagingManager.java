/*
 * Copyright (c) 2021-2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.safety;

import com.osiris.autoplug.client.Server;
import com.osiris.autoplug.client.configs.GeneralConfig;
import com.osiris.autoplug.client.configs.SafetyConfig;
import com.osiris.autoplug.client.utils.GD;
import com.osiris.autoplug.client.utils.UtilsString;
import com.osiris.jlib.logger.AL;
import org.apache.commons.io.FileUtils;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Ephemeral Staging / Canary Server Pre-Update Verification Engine.
 * <p>
 * Clones the production server runtime (server JAR, plugins/mods, configs) into an isolated
 * temporary staging directory using fast hardlinks (skipping giant production worlds by default),
 * offsets network ports in {@code server.properties}, installs candidate update artifacts, boots
 * the staging server headless, and analyzes console output for NEW startup errors/exceptions
 * before approving updates for production.
 */
public final class StagingManager {

    private static final Object STAGING_LOCK = new Object();
    private static final Pattern ERROR_LINE_PATTERN = Pattern.compile(
            "(?i)(\\[[^\\]]*(ERROR|SEVERE)[^\\]]*\\]|\\b(Exception|Error)\\b:|NoClassDefFoundError|NoSuchMethodError|UnsupportedClassVersionError|AbstractMethodError|Could not load ['\"]?[^\\s'\"]+|Error occurred while enabling|Failed to load)");
    private static final Pattern BLAME_ENABLE_PATTERN = Pattern.compile(
            "(?i)(?:Error occurred while enabling|Disabling|Could not load ['\"]?(?:plugins|mods)[/\\\\]|Failed to load (?:plugin|mod) )\\s*([A-Za-z0-9_.-]+)");
    private static final Pattern TIMESTAMP_PREFIX = Pattern.compile("^\\[\\d{2}:\\d{2}:\\d{2}[^\\]]*\\]\\s*");
    private static final Pattern MEMORY_HEX_PATTERN = Pattern.compile("@[0-9a-fA-F]{4,}");

    public static final class CandidateUpdate {
        public final String category; // PLUGIN or MOD
        public final String name;
        public final String newVersion;
        public final File downloadedFile;
        @Nullable
        public final File oldInstalledFile;
        public final File finalProductionDest;
        public final String targetSubdir; // "plugins" or "mods"

        public CandidateUpdate(@NotNull String category,
                               @NotNull String name,
                               @Nullable String newVersion,
                               @NotNull File downloadedFile,
                               @Nullable File oldInstalledFile,
                               @NotNull File finalProductionDest,
                               @NotNull String targetSubdir) {
            this.category = category;
            this.name = name;
            this.newVersion = newVersion;
            this.downloadedFile = downloadedFile;
            this.oldInstalledFile = oldInstalledFile;
            this.finalProductionDest = finalProductionDest;
            this.targetSubdir = targetSubdir;
        }
    }

    public static final class StagingOptions {
        public int portOffset = 1000;
        public int timeoutSeconds = 90;
        public int soakSeconds = 10;
        public String readyPattern = "Done (";
        public boolean copyWorld = false;
        public boolean isolateOnFailure = true;
        public boolean baselineLogDiff = true;
        public String jvmXmx = "1G";
        /** Optional custom command override (useful for deterministic unit tests or custom wrappers). */
        @Nullable
        public List<String> customCommand;

        @NotNull
        public static StagingOptions fromConfig() {
            StagingOptions opts = new StagingOptions();
            try {
                SafetyConfig cfg = new SafetyConfig();
                opts.portOffset = cfg.staging_port_offset.asInt();
                opts.timeoutSeconds = cfg.staging_timeout_seconds.asInt();
                opts.soakSeconds = cfg.staging_soak_seconds.asInt();
                String rp = cfg.staging_ready_pattern.asString();
                if (rp != null && !rp.trim().isEmpty()) opts.readyPattern = rp.trim();
                opts.copyWorld = cfg.staging_copy_world.asBoolean();
                opts.isolateOnFailure = cfg.staging_isolate_on_failure.asBoolean();
                opts.baselineLogDiff = cfg.staging_baseline_log_diff.asBoolean();
                String xmx = cfg.staging_jvm_xmx.asString();
                opts.jvmXmx = xmx != null ? xmx.trim() : "";
            } catch (Exception ignored) {
            }
            return opts;
        }
    }

    public static final class StagingRunResult {
        public final boolean passed;
        public final boolean readySeen;
        public final boolean timedOut;
        public final int exitCode;
        public final List<String> newErrors;
        public final Set<String> blamedNames;
        public final List<String> logLines;
        @Nullable
        public final File savedLogFile;

        public StagingRunResult(boolean passed, boolean readySeen, boolean timedOut, int exitCode,
                                List<String> newErrors, Set<String> blamedNames, List<String> logLines,
                                @Nullable File savedLogFile) {
            this.passed = passed;
            this.readySeen = readySeen;
            this.timedOut = timedOut;
            this.exitCode = exitCode;
            this.newErrors = newErrors;
            this.blamedNames = blamedNames;
            this.logLines = logLines;
            this.savedLogFile = savedLogFile;
        }
    }

    public static final class BatchVerificationResult {
        public final List<CandidateUpdate> approved = new ArrayList<>();
        public final List<CandidateUpdate> rejected = new ArrayList<>();
        public final Map<String, String> rejectionReasons = new LinkedHashMap<>();
        @Nullable
        public StagingRunResult lastRunResult;
    }

    private StagingManager() {
    }

    public static boolean isEnabledInConfig() {
        try {
            return new SafetyConfig().staging_enable.asBoolean();
        } catch (Exception ignored) {
            return false;
        }
    }

    /**
     * Resolves {@code targetDir} as a clean relative subdirectory under {@code workingDir} for staging,
     * falling back to {@code fallback} when {@code targetDir} is null or outside {@code workingDir}.
     */
    @NotNull
    public static String resolveRelativeSubdir(@NotNull File workingDir,
                                               @Nullable File targetDir,
                                               @NotNull String fallback) {
        if (targetDir == null) return fallback;
        try {
            Path base = workingDir.toPath().toAbsolutePath().normalize();
            Path target = targetDir.toPath().toAbsolutePath().normalize();
            if (target.startsWith(base)) {
                Path rel = base.relativize(target);
                String s = rel.toString().replace('\\', '/');
                if (!s.isEmpty() && !".".equals(s)) return s;
            }
        } catch (Exception ignored) {
        }
        return fallback;
    }

    /**
     * Verifies a batch of candidate plugin/mod updates against an ephemeral staging server.
     * When {@code options.isolateOnFailure} is true and a multi-update batch fails, isolates
     * failing candidate(s) (via blame detection + targeted verification) so clean updates still proceed.
     */
    @NotNull
    public static BatchVerificationResult verifyBatch(@NotNull File workingDir,
                                                      @NotNull List<CandidateUpdate> candidates,
                                                      @NotNull StagingOptions options) {
        synchronized (STAGING_LOCK) {
            BatchVerificationResult batchResult = new BatchVerificationResult();
            if (candidates.isEmpty()) return batchResult;

            Set<String> baselineErrors = options.baselineLogDiff
                    ? extractBaselineErrorSignatures(workingDir)
                    : Collections.emptySet();

            StagingRunResult fullRun = runStaging(workingDir, candidates, options, baselineErrors);
            batchResult.lastRunResult = fullRun;

            if (fullRun.passed) {
                batchResult.approved.addAll(candidates);
                return batchResult;
            }

            if (!options.isolateOnFailure || candidates.size() == 1) {
                String reason = summarizeFailure(fullRun);
                for (CandidateUpdate c : candidates) {
                    batchResult.rejected.add(c);
                    batchResult.rejectionReasons.put(c.name, reason);
                }
                return batchResult;
            }

            // First try fast blame-based exclusion if stacktraces/logs directly named specific candidate(s)
            List<CandidateUpdate> blamed = new ArrayList<>();
            List<CandidateUpdate> unblamed = new ArrayList<>();
            for (CandidateUpdate c : candidates) {
                if (isCandidateBlamed(c, fullRun.blamedNames, fullRun.newErrors)) {
                    blamed.add(c);
                } else {
                    unblamed.add(c);
                }
            }

            if (!blamed.isEmpty() && !unblamed.isEmpty()) {
                StagingRunResult cleanRun = runStaging(workingDir, unblamed, options, baselineErrors);
                batchResult.lastRunResult = cleanRun;
                if (cleanRun.passed) {
                    batchResult.approved.addAll(unblamed);
                    String reason = summarizeFailure(fullRun);
                    for (CandidateUpdate b : blamed) {
                        batchResult.rejected.add(b);
                        batchResult.rejectionReasons.put(b.name, "Blamed in staging failure: " + reason);
                    }
                    return batchResult;
                }
            }

            // Fallback: isolate each candidate individually so good updates are not blocked by a single broken one
            for (CandidateUpdate candidate : candidates) {
                StagingRunResult single = runStaging(workingDir, Collections.singletonList(candidate), options, baselineErrors);
                batchResult.lastRunResult = single;
                if (single.passed) {
                    batchResult.approved.add(candidate);
                } else {
                    batchResult.rejected.add(candidate);
                    batchResult.rejectionReasons.put(candidate.name, summarizeFailure(single));
                }
            }
            return batchResult;
        }
    }

    /**
     * Executes a single ephemeral staging run with the provided candidate updates.
     */
    @NotNull
    public static StagingRunResult runStaging(@NotNull File workingDir,
                                              @NotNull List<CandidateUpdate> candidates,
                                              @NotNull StagingOptions options,
                                              @NotNull Set<String> baselineErrorSignatures) {
        synchronized (STAGING_LOCK) {
            return runStagingLocked(workingDir, candidates, options, baselineErrorSignatures);
        }
    }

    @NotNull
    private static StagingRunResult runStagingLocked(@NotNull File workingDir,
                                                     @NotNull List<CandidateUpdate> candidates,
                                                     @NotNull StagingOptions options,
                                                     @NotNull Set<String> baselineErrorSignatures) {
        String runId = new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date())
                + "-" + UUID.randomUUID().toString().substring(0, 6);
        File stagingDir = new File(workingDir, "autoplug/staging/" + runId);
        List<String> logLines = Collections.synchronizedList(new ArrayList<String>());
        Process proc = null;

        try {
            prepareStagingDirectory(workingDir, stagingDir, candidates, options);
            List<String> command = resolveStagingCommand(workingDir, stagingDir, options);
            AL.info("[Staging] Booting ephemeral staging server (" + runId + ", " + candidates.size() + " candidate update(s))...");

            ProcessBuilder pb = new ProcessBuilder(command);
            pb.directory(stagingDir);
            pb.redirectErrorStream(true);
            pb.environment().put("AUTOPLUG_STAGING", "true");
            proc = pb.start();

            final Process activeProc = proc;
            final boolean[] readyFlag = new boolean[]{false};
            final long[] readyAtMs = new long[]{-1L};
            final String readyPat = options.readyPattern != null ? options.readyPattern : "Done (";

            Thread reader = new Thread(() -> {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(activeProc.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        logLines.add(line);
                        if (!readyFlag[0] && !readyPat.isEmpty() && line.contains(readyPat)) {
                            readyFlag[0] = true;
                            readyAtMs[0] = System.currentTimeMillis();
                        }
                    }
                } catch (IOException ignored) {
                }
            }, "AutoPlug-Staging-Reader-" + runId);
            reader.setDaemon(true);
            reader.start();

            long deadlineMs = System.currentTimeMillis() + (options.timeoutSeconds * 1000L);
            boolean timedOut = false;

            while (activeProc.isAlive()) {
                long now = System.currentTimeMillis();
                if (readyFlag[0] && (now - readyAtMs[0]) >= (options.soakSeconds * 1000L)) {
                    // Graceful stop of staging process
                    try {
                        OutputStream os = activeProc.getOutputStream();
                        os.write(("stop" + System.lineSeparator()).getBytes(StandardCharsets.UTF_8));
                        os.flush();
                    } catch (Exception ignored) {
                    }
                    activeProc.waitFor(30, TimeUnit.SECONDS);
                    break;
                }
                if (now >= deadlineMs) {
                    timedOut = !readyFlag[0];
                    break;
                }
                Thread.sleep(250);
            }

            if (activeProc.isAlive()) {
                activeProc.destroyForcibly();
                activeProc.waitFor(5, TimeUnit.SECONDS);
            }
            reader.join(2000);

            int exitCode = activeProc.isAlive() ? -1 : activeProc.exitValue();
            List<String> newErrors = new ArrayList<>();
            Set<String> blamed = new LinkedHashSet<>();

            for (String line : new ArrayList<>(logLines)) {
                if (isErrorLine(line)) {
                    String sig = normalizeErrorSignature(line);
                    if (!baselineErrorSignatures.contains(sig)) {
                        newErrors.add(line);
                        extractBlamedNames(line, blamed);
                    }
                }
            }

            boolean passed = readyFlag[0] && !timedOut && newErrors.isEmpty()
                    && (exitCode == 0 || exitCode == 143 || exitCode == 130);
            File savedLog = null;
            if (!passed) {
                savedLog = writeStagingFailureLog(workingDir, runId, candidates, logLines, newErrors);
            }

            return new StagingRunResult(passed, readyFlag[0], timedOut, exitCode, newErrors, blamed, logLines, savedLog);
        } catch (Exception e) {
            List<String> errs = Collections.singletonList("Staging harness error: " + e.getMessage());
            File savedLog = writeStagingFailureLog(workingDir, runId, candidates, logLines, errs);
            return new StagingRunResult(false, false, false, -1, errs, Collections.emptySet(), logLines, savedLog);
        } finally {
            if (proc != null && proc.isAlive()) {
                try {
                    proc.destroyForcibly();
                    proc.waitFor(3, TimeUnit.SECONDS);
                } catch (Exception ignored) {
                }
            }
            FileUtils.deleteQuietly(stagingDir);
        }
    }

    /**
     * Prepares an isolated staging clone: hardlinks JARs/configs, skips world folders unless enabled,
     * patches {@code server.properties} to isolated ports, and applies candidate updates.
     */
    static void prepareStagingDirectory(@NotNull File workingDir,
                                        @NotNull File stagingDir,
                                        @NotNull List<CandidateUpdate> candidates,
                                        @NotNull StagingOptions options) throws IOException {
        if (!stagingDir.exists() && !stagingDir.mkdirs()) {
            throw new IOException("Failed to create staging directory: " + stagingDir);
        }

        Set<String> copiedTopDirs = new HashSet<>();
        File[] topEntries = workingDir.listFiles();
        if (topEntries != null) {
            for (File entry : topEntries) {
                String n = entry.getName();
                String lower = n.toLowerCase(Locale.ROOT);
                // Never copy AutoPlug metadata/backups/logs/staging into staging
                if (lower.equals("autoplug") || lower.equals("logs") || lower.equals("crash-reports")
                        || lower.equals("backups")) {
                    continue;
                }
                if (entry.isDirectory()) {
                    if (!options.copyWorld && isLikelyWorldDirectory(entry)) {
                        continue;
                    }
                    if (lower.equals("libraries") || lower.equals("versions")) {
                        // Immutable runtime libraries/versions are safe to hardlink
                        copyTreeSafeForStaging(entry.toPath(), new File(stagingDir, n).toPath(), true);
                        copiedTopDirs.add(lower);
                    } else if (lower.equals("plugins") || lower.equals("mods") || lower.equals("config")
                            || lower.equals("cache") || lower.equals(".fabric") || options.copyWorld) {
                        // Only .jar binaries (incl. Paperclip cache/ & Fabric .fabric/ remapped JARs) are hardlinked;
                        // configs/databases/metadata are copied so staging NEVER mutates production!
                        copyTreeSafeForStaging(entry.toPath(), new File(stagingDir, n).toPath(), false);
                        copiedTopDirs.add(lower);
                    }
                } else if (entry.isFile()) {
                    if (lower.endsWith(".jar")) {
                        linkOrCopyFile(entry.toPath(), new File(stagingDir, n).toPath());
                    } else if (lower.endsWith(".yml") || lower.endsWith(".yaml")
                            || lower.endsWith(".json") || lower.endsWith(".properties")
                            || lower.endsWith(".toml") || lower.equals("eula.txt")) {
                        // ALWAYS copy mutable top-level config files so staging edits never touch production!
                        copyFileIsolated(entry.toPath(), new File(stagingDir, n).toPath());
                    }
                }
            }
        }

        // Also mirror any custom targetSubdir directories (e.g., custom plugins-updater.path / mods-updater.path)
        for (CandidateUpdate c : candidates) {
            String top = c.targetSubdir.replace('\\', '/');
            int slash = top.indexOf('/');
            String topSegment = slash > 0 ? top.substring(0, slash) : top;
            if (!topSegment.isEmpty() && !copiedTopDirs.contains(topSegment.toLowerCase(Locale.ROOT))) {
                File customSrc = new File(workingDir, topSegment);
                if (customSrc.isDirectory()) {
                    copyTreeSafeForStaging(customSrc.toPath(), new File(stagingDir, topSegment).toPath(), false);
                    copiedTopDirs.add(topSegment.toLowerCase(Locale.ROOT));
                }
            }
        }

        // Ensure EULA is accepted in staging so server boots non-interactively (delete first to guarantee no hardlink)
        Path stagingEula = new File(stagingDir, "eula.txt").toPath();
        Files.deleteIfExists(stagingEula);
        Files.write(stagingEula, "eula=true\n".getBytes(StandardCharsets.UTF_8));

        // Patch server.properties for port & world isolation
        patchStagingServerProperties(new File(stagingDir, "server.properties"), options.portOffset, options.copyWorld);

        // Apply candidate updates inside staging directory (never mutating production files!)
        for (CandidateUpdate c : candidates) {
            File targetDir = new File(stagingDir, c.targetSubdir);
            if (!targetDir.exists()) targetDir.mkdirs();
            if (c.oldInstalledFile != null) {
                File oldInStaging = new File(targetDir, c.oldInstalledFile.getName());
                if (oldInStaging.exists()) oldInStaging.delete();
            }
            File stagedDest = new File(targetDir, c.finalProductionDest.getName());
            Files.copy(c.downloadedFile.toPath(), stagedDest.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    static void patchStagingServerProperties(@NotNull File propsFile, int portOffset, boolean copyWorld) throws IOException {
        Properties props = new Properties();
        if (propsFile.isFile()) {
            try (InputStream in = new FileInputStream(propsFile)) {
                props.load(in);
            }
        }
        int basePort = parsePort(props.getProperty("server-port"), 25565);
        int stagedPort = Math.min(65535, Math.max(1025, basePort + portOffset));
        props.setProperty("server-port", String.valueOf(stagedPort));

        int baseQuery = parsePort(props.getProperty("query.port"), basePort);
        int stagedQuery = Math.min(65535, Math.max(1025, baseQuery + portOffset));
        props.setProperty("query.port", String.valueOf(stagedQuery));
        props.setProperty("enable-rcon", "false");
        props.setProperty("enable-query", "false");
        props.setProperty("online-mode", "false");
        props.setProperty("server-ip", "127.0.0.1");
        if (!copyWorld) {
            props.setProperty("level-name", "ap_staging_world");
            props.setProperty("level-type", "minecraft:flat");
            // Minecraft 1.20/1.21+ logs "[ERROR]: No key layers in MapLike[{}]" when level-type=minecraft:flat
            // is used with empty generator-settings={}. Provide a valid minimal flat preset so staging boots cleanly.
            props.setProperty("generator-settings", "{\"biome\":\"minecraft:plains\",\"layers\":[{\"block\":\"minecraft:bedrock\",\"height\":1}]}");
            props.setProperty("view-distance", "2");
            props.setProperty("simulation-distance", "2");
            props.setProperty("spawn-monsters", "false");
            props.setProperty("spawn-animals", "false");
            props.setProperty("spawn-npcs", "false");
        }
        // Always unlink before writing so a hardlink could never be mutated in place
        Files.deleteIfExists(propsFile.toPath());
        try (OutputStream out = new FileOutputStream(propsFile)) {
            props.store(out, "AutoPlug ephemeral staging overrides");
        }
    }

    static List<String> resolveStagingCommand(@NotNull File workingDir,
                                              @NotNull File stagingDir,
                                              @NotNull StagingOptions options) throws Exception {
        if (options.customCommand != null && !options.customCommand.isEmpty()) {
            return new ArrayList<>(options.customCommand);
        }
        GeneralConfig gc = new GeneralConfig();
        String raw = gc.server_start_command.asString();
        if (raw == null || raw.trim().isEmpty()) {
            File exe = Server.getServerExecutable();
            raw = "java -jar \"" + exe.getName() + "\" nogui";
        }
        // Mirror Server.createProcess() managed Java-Updater JRE selection so staging uses the exact same Java version
        try {
            com.osiris.autoplug.client.configs.UpdaterConfig uc = new com.osiris.autoplug.client.configs.UpdaterConfig();
            if (uc.java_updater.asBoolean() && "AUTOMATIC".equalsIgnoreCase(uc.java_updater_profile.asString())
                    && raw.contains(" -jar ")) {
                File managedJava = Server.resolveManagedJavaExecutable();
                if (managedJava != null && managedJava.isFile()) {
                    List<String> initialParts = new UtilsString().splitBySpacesAndQuotes(raw);
                    if (!initialParts.isEmpty()) {
                        raw = raw.replaceFirst(Pattern.quote(initialParts.get(0)),
                                Matcher.quoteReplacement("\"" + managedJava.getAbsolutePath() + "\""));
                    }
                }
            }
        } catch (Exception ignored) {
        }
        List<String> parts = new UtilsString().splitBySpacesAndQuotes(raw);
        List<String> cleaned = new ArrayList<>();
        boolean xmxInjected = false;
        String xmxOverride = (options.jvmXmx != null && !options.jvmXmx.trim().isEmpty()) ? options.jvmXmx.trim() : null;
        for (int i = 0; i < parts.size(); i++) {
            String tok = parts.get(i).replace("\"", "");
            if (xmxOverride != null && (tok.startsWith("-Xmx") || tok.startsWith("-Xms"))) {
                if (!xmxInjected) {
                    cleaned.add("-Xmx" + xmxOverride);
                    xmxInjected = true;
                }
                continue;
            }
            if (i > 0 && "-jar".equals(parts.get(i - 1).replace("\"", ""))) {
                File jar = new File(tok);
                if (jar.isAbsolute()) {
                    File stagedSameName = new File(stagingDir, jar.getName());
                    if (stagedSameName.isFile()) {
                        tok = stagedSameName.getName();
                    }
                }
            }
            cleaned.add(tok);
        }
        if (xmxOverride != null && !xmxInjected && cleaned.size() > 1
                && cleaned.get(0).toLowerCase(Locale.ROOT).contains("java")) {
            cleaned.add(1, "-Xmx" + xmxOverride);
        }
        boolean hasNoGui = false;
        for (String c : cleaned) {
            if ("nogui".equalsIgnoreCase(c) || "--nogui".equalsIgnoreCase(c)) {
                hasNoGui = true;
                break;
            }
        }
        if (!hasNoGui && cleaned.contains("-jar")) {
            cleaned.add("nogui");
        }
        return cleaned;
    }

    @NotNull
    public static Set<String> extractBaselineErrorSignatures(@NotNull File workingDir) {
        Set<String> signatures = new HashSet<>();
        File latestLog = new File(workingDir, "logs/latest.log");
        if (!latestLog.isFile()) return signatures;
        try {
            List<String> lines = Files.readAllLines(latestLog.toPath(), StandardCharsets.UTF_8);
            int start = Math.max(0, lines.size() - 2000);
            for (int i = start; i < lines.size(); i++) {
                String line = lines.get(i);
                if (isErrorLine(line)) {
                    signatures.add(normalizeErrorSignature(line));
                }
            }
        } catch (Exception ignored) {
        }
        return signatures;
    }

    public static boolean isErrorLine(@Nullable String line) {
        if (line == null || line.trim().isEmpty()) return false;
        return ERROR_LINE_PATTERN.matcher(line).find();
    }

    @NotNull
    public static String normalizeErrorSignature(@NotNull String line) {
        String s = TIMESTAMP_PREFIX.matcher(line.trim()).replaceFirst("");
        s = MEMORY_HEX_PATTERN.matcher(s).replaceAll("@HEX");
        return s.trim();
    }

    static void extractBlamedNames(@NotNull String line, @NotNull Set<String> out) {
        Matcher m = BLAME_ENABLE_PATTERN.matcher(line);
        if (m.find()) {
            String raw = m.group(1);
            if (raw != null && !raw.trim().isEmpty()) {
                out.add(raw.trim().replaceAll("\\.jar$", ""));
            }
        }
    }

    static boolean isCandidateBlamed(@NotNull CandidateUpdate candidate,
                                     @NotNull Set<String> blamedNames,
                                     @NotNull List<String> errorLines) {
        String lowerName = candidate.name.toLowerCase(Locale.ROOT);
        for (String b : blamedNames) {
            String lb = b.toLowerCase(Locale.ROOT);
            if (lb.equals(lowerName) || lb.contains(lowerName) || lowerName.contains(lb)) {
                return true;
            }
        }
        String jarBase = candidate.finalProductionDest.getName().toLowerCase(Locale.ROOT);
        for (String err : errorLines) {
            String le = err.toLowerCase(Locale.ROOT);
            if (le.contains(lowerName) || le.contains(jarBase)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isLikelyWorldDirectory(@NotNull File dir) {
        String lower = dir.getName().toLowerCase(Locale.ROOT);
        if (lower.startsWith("world")) return true;
        return new File(dir, "level.dat").isFile() || new File(dir, "region").isDirectory();
    }

    /**
     * Clones a directory tree into staging safely: hardlinks immutable {@code .jar} binaries
     * (and files under immutable trees such as {@code libraries/}/{@code versions/}) for instant
     * zero-copy setup, while ALWAYS copying mutable config/database files so staging can never
     * corrupt production state.
     */
    private static void copyTreeSafeForStaging(Path source, Path target, boolean immutableTree) throws IOException {
        Files.walk(source).forEach(src -> {
            try {
                Path rel = source.relativize(src);
                Path dst = target.resolve(rel);
                if (Files.isDirectory(src)) {
                    Files.createDirectories(dst);
                } else {
                    String fname = src.getFileName() != null ? src.getFileName().toString().toLowerCase(Locale.ROOT) : "";
                    if (immutableTree || fname.endsWith(".jar")) {
                        linkOrCopyFile(src, dst);
                    } else {
                        copyFileIsolated(src, dst);
                    }
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    private static void copyFileIsolated(Path src, Path dst) throws IOException {
        if (dst.getParent() != null) Files.createDirectories(dst.getParent());
        Files.deleteIfExists(dst);
        Files.copy(src, dst, StandardCopyOption.REPLACE_EXISTING);
    }

    private static void linkOrCopyFile(Path src, Path dst) throws IOException {
        if (dst.getParent() != null) Files.createDirectories(dst.getParent());
        try {
            Files.deleteIfExists(dst);
            Files.createLink(dst, src);
        } catch (Exception ignored) {
            Files.copy(src, dst, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static int parsePort(@Nullable String raw, int fallback) {
        if (raw == null) return fallback;
        try {
            int p = Integer.parseInt(raw.trim());
            return (p > 0 && p <= 65535) ? p : fallback;
        } catch (Exception ignored) {
            return fallback;
        }
    }

    @NotNull
    private static String summarizeFailure(@NotNull StagingRunResult run) {
        if (run.timedOut) {
            return "Staging server timed out before ready pattern appeared.";
        }
        if (!run.readySeen) {
            return "Staging server exited (code " + run.exitCode + ") before finishing startup"
                    + (run.newErrors.isEmpty() ? "." : ": " + run.newErrors.get(0));
        }
        if (!run.newErrors.isEmpty()) {
            return run.newErrors.size() + " new startup error(s), first: " + run.newErrors.get(0);
        }
        return "Staging server exited with non-zero code " + run.exitCode + ".";
    }

    @Nullable
    private static File writeStagingFailureLog(@NotNull File workingDir,
                                               @NotNull String runId,
                                               @NotNull List<CandidateUpdate> candidates,
                                               @NotNull List<String> logLines,
                                               @NotNull List<String> errors) {
        try {
            File logsDir = new File(workingDir, "autoplug/logs");
            if (!logsDir.exists()) logsDir.mkdirs();
            File logFile = new File(logsDir, "staging-" + runId + ".log");
            StringBuilder sb = new StringBuilder();
            sb.append("=== AutoPlug Staging Failure Report (").append(runId).append(") ===\n");
            sb.append("Candidates:\n");
            for (CandidateUpdate c : candidates) {
                sb.append(" - [").append(c.category).append("] ").append(c.name)
                        .append(" -> ").append(c.newVersion).append('\n');
            }
            sb.append("\nDetected New Errors (").append(errors.size()).append("):\n");
            for (String e : errors) sb.append(" ! ").append(e).append('\n');
            sb.append("\nFull Staging Console Output:\n");
            for (String l : new ArrayList<>(logLines)) sb.append(l).append('\n');
            Files.write(logFile.toPath(), sb.toString().getBytes(StandardCharsets.UTF_8));
            return logFile;
        } catch (Exception ignored) {
            return null;
        }
    }
}
