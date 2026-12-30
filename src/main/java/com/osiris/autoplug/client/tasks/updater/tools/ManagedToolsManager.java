/*
 * Copyright (c) 2021-2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.tasks.updater.tools;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.osiris.autoplug.client.tasks.updater.search.GithubSearch;
import com.osiris.autoplug.client.tasks.updater.tools.ManagedCliTool.ArchiveKind;
import com.osiris.autoplug.client.tasks.updater.tools.ManagedCliTool.InstallMode;
import com.osiris.autoplug.client.tasks.updater.tools.ManagedCliTool.MatchedAsset;
import com.osiris.autoplug.client.tasks.updater.tools.ManagedCliTool.Platform;
import com.osiris.autoplug.client.utils.UtilsCrypto;
import kala.compress.archivers.sevenz.SevenZArchiveEntry;
import kala.compress.archivers.sevenz.SevenZArchiveReader;
import kala.compress.archivers.tar.TarArchiveEntry;
import kala.compress.archivers.tar.TarArchiveInputStream;
import kala.compress.compressors.gzip.GzipCompressorInputStream;
import kala.compress.compressors.xz.XZCompressorInputStream;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.apache.commons.io.FileUtils;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Downloads, SHA-256 verifies, safely extracts, and atomically installs self-contained static CLI tools
 * per AutoPlug-Client instance under {@code <workingDir>/autoplug/tools/bin/} (and optional portable
 * PowerShell 7+ under {@code <workingDir>/autoplug/tools/pwsh/}).
 * <p>
 * Security properties:
 * <ul>
 *     <li>Sends GitHub {@code Authorization} headers strictly to trusted GitHub API hosts
 *         ({@link GithubSearch#isTrustedGithubHost(String)}) and never to CDN redirects or third-party hosts.</li>
 *     <li>Verifies SHA-256 against GitHub's native {@code asset.digest} field (falling back to official
 *         release checksum assets) and fails closed by default on mismatch or missing digest.</li>
 *     <li>Enforces Zip-Slip / path-traversal checks, rejects symlinks in single-binary extraction, and
 *         caps total extracted bytes to mitigate archive bombs.</li>
 *     <li>Installs via isolated staging directory + atomic rename so interrupted runs never leave
 *         half-written binaries in {@code autoplug/tools/bin/}.</li>
 * </ul>
 */
public final class ManagedToolsManager {

    public static final String DEFAULT_GITHUB_API_BASE = "https://api.github.com";
    private static final long MAX_SINGLE_BINARY_DOWNLOAD_BYTES = 100L * 1024L * 1024L;   // 100 MB
    private static final long MAX_FULL_RUNTIME_DOWNLOAD_BYTES = 300L * 1024L * 1024L;    // 300 MB
    private static final long MAX_SINGLE_BINARY_EXTRACTED_BYTES = 100L * 1024L * 1024L;  // 100 MB
    private static final long MAX_FULL_RUNTIME_EXTRACTED_BYTES = 600L * 1024L * 1024L;   // 600 MB
    private static final Pattern HEX_64_PATTERN = Pattern.compile("\\b([0-9a-fA-F]{64})\\b");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private final File workingDir;
    private final Platform platform;
    private final String githubApiBaseUrl;
    @Nullable
    private final String githubTokenOverride;
    private final OkHttpClient httpClient;

    public interface ProgressListener {
        void onStatus(@NotNull String message);
    }

    public enum OperationOutcome {
        UP_TO_DATE,
        UPDATE_AVAILABLE_NOTIFY,
        DOWNLOADED_MANUAL,
        INSTALLED,
        UPDATED,
        UNSUPPORTED_PLATFORM,
        FAILED
    }

    public static final class InstalledToolRecord {
        public String id;
        public String version;
        public String assetName;
        public String sha256;
        public String platform;
        public String binaryPath;
        public long installedAtEpochMs;
    }

    public static final class CheckResult {
        public final ManagedCliTool tool;
        public final Platform platform;
        public final boolean supportedOnPlatform;
        public final boolean updateAvailable;
        @Nullable
        public final String installedVersion;
        @Nullable
        public final String latestVersion;
        @Nullable
        public final MatchedAsset matchedAsset;
        @Nullable
        public final String expectedSha256;
        @Nullable
        public final String note;

        public CheckResult(
                @NotNull ManagedCliTool tool,
                @NotNull Platform platform,
                boolean supportedOnPlatform,
                boolean updateAvailable,
                @Nullable String installedVersion,
                @Nullable String latestVersion,
                @Nullable MatchedAsset matchedAsset,
                @Nullable String expectedSha256,
                @Nullable String note) {
            this.tool = tool;
            this.platform = platform;
            this.supportedOnPlatform = supportedOnPlatform;
            this.updateAvailable = updateAvailable;
            this.installedVersion = installedVersion;
            this.latestVersion = latestVersion;
            this.matchedAsset = matchedAsset;
            this.expectedSha256 = expectedSha256;
            this.note = note;
        }
    }

    public static final class ToolSyncResult {
        public final ManagedCliTool tool;
        public final OperationOutcome outcome;
        @Nullable
        public final String previousVersion;
        @Nullable
        public final String newVersion;
        @Nullable
        public final File installedFile;
        @Nullable
        public final String sha256;
        @NotNull
        public final String message;
        @Nullable
        public final Throwable error;

        public ToolSyncResult(
                @NotNull ManagedCliTool tool,
                @NotNull OperationOutcome outcome,
                @Nullable String previousVersion,
                @Nullable String newVersion,
                @Nullable File installedFile,
                @Nullable String sha256,
                @NotNull String message,
                @Nullable Throwable error) {
            this.tool = tool;
            this.outcome = outcome;
            this.previousVersion = previousVersion;
            this.newVersion = newVersion;
            this.installedFile = installedFile;
            this.sha256 = sha256;
            this.message = message;
            this.error = error;
        }

        public boolean isSuccess() {
            return outcome != OperationOutcome.FAILED;
        }
    }

    public static final class SmokeTestResult {
        public final boolean success;
        public final int exitCode;
        @NotNull
        public final String firstLine;

        public SmokeTestResult(boolean success, int exitCode, @NotNull String firstLine) {
            this.success = success;
            this.exitCode = exitCode;
            this.firstLine = firstLine;
        }
    }

    public ManagedToolsManager(@NotNull File workingDir) {
        this(workingDir, Platform.detectCurrent(), DEFAULT_GITHUB_API_BASE, null);
    }

    public ManagedToolsManager(
            @NotNull File workingDir,
            @NotNull Platform platform,
            @NotNull String githubApiBaseUrl,
            @Nullable String githubTokenOverride) {
        this.workingDir = workingDir;
        this.platform = platform;
        this.githubApiBaseUrl = githubApiBaseUrl.endsWith("/")
                ? githubApiBaseUrl.substring(0, githubApiBaseUrl.length() - 1)
                : githubApiBaseUrl;
        this.githubTokenOverride = githubTokenOverride;
        this.httpClient = new OkHttpClient.Builder()
                .followRedirects(true)
                .followSslRedirects(true)
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(90, TimeUnit.SECONDS)
                .build();
    }

    @NotNull
    public File getWorkingDir() {
        return workingDir;
    }

    @NotNull
    public Platform getPlatform() {
        return platform;
    }

    @NotNull
    public File getToolsRootDir() {
        return new File(workingDir, "autoplug/tools");
    }

    @NotNull
    public File getBinDir() {
        return new File(getToolsRootDir(), "bin");
    }

    @NotNull
    public File getPwshDir() {
        return new File(getToolsRootDir(), "pwsh");
    }

    @NotNull
    public File getManifestFile() {
        return new File(getToolsRootDir(), "tools-manifest.json");
    }

    @NotNull
    public File getDownloadsDir() {
        return new File(workingDir, "autoplug/downloads/tools");
    }

    @NotNull
    public File getBinaryFile(@NotNull ManagedCliTool tool) {
        if (tool.installMode == InstallMode.FULL_DIRECTORY) {
            return new File(new File(getToolsRootDir(), tool.id), tool.binaryName(platform));
        }
        return new File(getBinDir(), tool.binaryName(platform));
    }

    public boolean isInstalled(@NotNull ManagedCliTool tool) {
        File bin = getBinaryFile(tool);
        return bin.isFile() && bin.length() > 0L;
    }

    /**
     * Prepends {@code <workingDir>/autoplug/tools/bin} (and {@code <workingDir>/autoplug/tools/pwsh} when present)
     * to a {@link ProcessBuilder} environment's {@code PATH} variable, preserving Windows' case-insensitive
     * {@code Path} key semantics.
     */
    public static void prependManagedToolsToPath(@NotNull Map<String, String> env, @NotNull File workingDir) {
        File toolsRoot = new File(workingDir, "autoplug/tools");
        File binDir = new File(toolsRoot, "bin");
        File pwshDir = new File(toolsRoot, "pwsh");

        List<String> dirsToPrepend = new ArrayList<>();
        if (binDir.isDirectory()) {
            dirsToPrepend.add(binDir.getAbsolutePath());
        }
        if (pwshDir.isDirectory()) {
            dirsToPrepend.add(pwshDir.getAbsolutePath());
        }
        if (dirsToPrepend.isEmpty()) return;

        String pathKey = "PATH";
        for (String existingKey : env.keySet()) {
            if ("PATH".equalsIgnoreCase(existingKey)) {
                pathKey = existingKey;
                break;
            }
        }
        String current = env.get(pathKey);
        String sep = File.pathSeparator;
        StringBuilder updated = new StringBuilder();
        for (String dir : dirsToPrepend) {
            if (current == null || !pathContainsDir(current, dir)) {
                if (updated.length() > 0) updated.append(sep);
                updated.append(dir);
            }
        }
        if (updated.length() == 0) return;
        if (current != null && !current.isEmpty()) {
            updated.append(sep).append(current);
        }
        env.put(pathKey, updated.toString());
    }

    /**
     * Returns the AutoPlug-managed portable PowerShell 7+ binary ({@code autoplug/tools/pwsh/pwsh.exe} or {@code pwsh})
     * when installed and non-empty, or {@code null} otherwise.
     */
    @Nullable
    public static File findManagedPwshBinary(@NotNull File workingDir, boolean windows) {
        File candidate = new File(workingDir, "autoplug/tools/pwsh/" + (windows ? "pwsh.exe" : "pwsh"));
        return (candidate.isFile() && candidate.length() > 0L) ? candidate : null;
    }

    private static boolean pathContainsDir(@NotNull String pathValue, @NotNull String dir) {
        String normDir = normalizePathForCompare(dir);
        for (String entry : pathValue.split(Pattern.quote(File.pathSeparator))) {
            if (normalizePathForCompare(entry).equals(normDir)) return true;
        }
        return false;
    }

    private static String normalizePathForCompare(@NotNull String p) {
        String s = p.trim();
        while (s.length() > 1 && (s.endsWith("/") || s.endsWith("\\"))) {
            s = s.substring(0, s.length() - 1);
        }
        return File.separatorChar == '\\' ? s.toLowerCase(Locale.ROOT) : s;
    }

    // =========================================================================
    // MANIFEST PERSISTENCE
    // =========================================================================

    @NotNull
    public synchronized Map<String, InstalledToolRecord> loadManifest() {
        Map<String, InstalledToolRecord> map = new LinkedHashMap<>();
        File mf = getManifestFile();
        if (!mf.isFile()) return map;
        try {
            String json = new String(Files.readAllBytes(mf.toPath()), StandardCharsets.UTF_8);
            JsonElement root = JsonParser.parseString(json);
            if (!root.isJsonObject()) return map;
            JsonObject toolsObj = root.getAsJsonObject().has("tools") && root.getAsJsonObject().get("tools").isJsonObject()
                    ? root.getAsJsonObject().getAsJsonObject("tools")
                    : root.getAsJsonObject();
            for (Map.Entry<String, JsonElement> e : toolsObj.entrySet()) {
                if (e.getValue().isJsonObject()) {
                    InstalledToolRecord rec = GSON.fromJson(e.getValue(), InstalledToolRecord.class);
                    if (rec != null) {
                        if (rec.id == null) rec.id = e.getKey();
                        map.put(e.getKey(), rec);
                    }
                }
            }
        } catch (Exception ignored) {
            // Corrupt manifest -> treat as empty so updater cleanly refreshes
        }
        return map;
    }

    public synchronized void saveManifest(@NotNull Map<String, InstalledToolRecord> records) throws IOException {
        File mf = getManifestFile();
        File parent = mf.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Failed to create tools directory: " + parent.getAbsolutePath());
        }
        JsonObject root = new JsonObject();
        root.addProperty("schemaVersion", 1);
        root.addProperty("platform", platform.id());
        JsonObject toolsObj = new JsonObject();
        for (Map.Entry<String, InstalledToolRecord> entry : records.entrySet()) {
            toolsObj.add(entry.getKey(), GSON.toJsonTree(entry.getValue()));
        }
        root.add("tools", toolsObj);

        File tmp = new File(parent, "tools-manifest.json.tmp-" + UUID.randomUUID().toString().substring(0, 8));
        Files.write(tmp.toPath(), GSON.toJson(root).getBytes(StandardCharsets.UTF_8));
        moveFileReplacing(tmp.toPath(), mf.toPath());
    }

    // =========================================================================
    // RELEASE CHECK & SYNC PIPELINE
    // =========================================================================

    @NotNull
    public CheckResult checkForUpdate(@NotNull ManagedCliTool tool) throws IOException {
        Map<String, InstalledToolRecord> manifest = loadManifest();
        InstalledToolRecord existing = manifest.get(tool.id);
        boolean binaryPresent = isInstalled(tool);
        String installedVersion = (binaryPresent && existing != null) ? existing.version : null;

        String releaseUrl = githubApiBaseUrl + "/repos/" + tool.githubRepo + "/releases/latest";
        JsonObject release = fetchJsonObject(releaseUrl);
        String tagName = getString(release, "tag_name");
        if (tagName == null || tagName.trim().isEmpty()) {
            throw new IOException("GitHub release for " + tool.githubRepo + " is missing tag_name.");
        }
        String latestVersion = tagName.trim();
        JsonArray assets = release.has("assets") && release.get("assets").isJsonArray()
                ? release.getAsJsonArray("assets")
                : new JsonArray();

        MatchedAsset matched = tool.matchReleaseAsset(assets, platform);
        if (matched == null) {
            return new CheckResult(
                    tool, platform, false, false, installedVersion, latestVersion, null, null,
                    "No official prebuilt binary for " + platform.id() + " in " + tool.githubRepo + " (" + latestVersion + ")."
            );
        }

        String expectedSha = matched.inlineSha256;
        if (expectedSha == null && matched.checksumFileUrl != null) {
            try {
                expectedSha = fetchChecksumFromCompanionFile(matched.checksumFileUrl, matched.assetName);
            } catch (Exception ignored) {
                // Handled by requireSha256 policy during install
            }
        }

        boolean needsUpdate = !binaryPresent
                || installedVersion == null
                || !latestVersion.equals(installedVersion)
                || (existing != null && existing.platform != null && !platform.id().equals(existing.platform));

        return new CheckResult(tool, platform, true, needsUpdate, installedVersion, latestVersion, matched, expectedSha, null);
    }

    @NotNull
    public ToolSyncResult syncTool(
            @NotNull ManagedCliTool tool,
            @NotNull String profile,
            boolean requireSha256,
            @Nullable ProgressListener listener) {
        String normProfile = profile.trim().toUpperCase(Locale.ROOT);
        try {
            emit(listener, "Checking " + tool.displayName + " (" + tool.githubRepo + ")...");
            CheckResult check = checkForUpdate(tool);
            if (!check.supportedOnPlatform) {
                return new ToolSyncResult(
                        tool, OperationOutcome.UNSUPPORTED_PLATFORM, check.installedVersion, check.latestVersion,
                        isInstalled(tool) ? getBinaryFile(tool) : null, null,
                        check.note != null ? check.note : ("Not available for " + platform.id()), null
                );
            }
            if (!check.updateAvailable) {
                Map<String, InstalledToolRecord> manifest = loadManifest();
                InstalledToolRecord rec = manifest.get(tool.id);
                return new ToolSyncResult(
                        tool, OperationOutcome.UP_TO_DATE, check.installedVersion, check.latestVersion,
                        getBinaryFile(tool), rec != null ? rec.sha256 : null,
                        tool.displayName + " is up-to-date (" + check.latestVersion + ").", null
                );
            }

            if ("NOTIFY".equals(normProfile)) {
                String from = check.installedVersion == null ? "not installed" : check.installedVersion;
                return new ToolSyncResult(
                        tool, OperationOutcome.UPDATE_AVAILABLE_NOTIFY, check.installedVersion, check.latestVersion,
                        isInstalled(tool) ? getBinaryFile(tool) : null, check.expectedSha256,
                        "Update available for " + tool.displayName + " (" + from + " -> " + check.latestVersion + ").", null
                );
            }

            MatchedAsset asset = check.matchedAsset;
            if (asset == null) {
                throw new IOException("Matched asset missing for " + tool.id);
            }
            if (requireSha256 && (check.expectedSha256 == null || check.expectedSha256.isEmpty())) {
                throw new SecurityException("Refusing to install " + tool.displayName + " (" + asset.assetName
                        + "): no SHA-256 digest published by release and require-sha256 is enabled.");
            }

            File stagingDir = new File(getToolsRootDir(), ".tmp/" + tool.id + "-" + UUID.randomUUID().toString().substring(0, 8));
            if (!stagingDir.mkdirs()) {
                throw new IOException("Failed to create staging directory: " + stagingDir.getAbsolutePath());
            }

            try {
                File downloaded = new File(stagingDir, sanitizeAssetFileName(asset.assetName));
                long maxDlBytes = tool.installMode == InstallMode.FULL_DIRECTORY
                        ? MAX_FULL_RUNTIME_DOWNLOAD_BYTES : MAX_SINGLE_BINARY_DOWNLOAD_BYTES;
                emit(listener, "Downloading " + asset.assetName + " (" + check.latestVersion + ")...");
                downloadFile(asset.downloadUrl, downloaded, maxDlBytes);

                String actualSha = UtilsCrypto.fastSHA256(downloaded);
                if (actualSha == null || actualSha.trim().isEmpty()) {
                    throw new IOException("Failed to compute SHA-256 for " + downloaded.getName());
                }
                actualSha = actualSha.trim().toLowerCase(Locale.ROOT);
                if (check.expectedSha256 != null && !check.expectedSha256.equalsIgnoreCase(actualSha)) {
                    throw new SecurityException("SHA-256 mismatch for " + asset.assetName
                            + "! Expected: " + check.expectedSha256 + ", actual: " + actualSha);
                }

                if ("MANUAL".equals(normProfile)) {
                    File manualDir = getDownloadsDir();
                    if (!manualDir.exists() && !manualDir.mkdirs()) {
                        throw new IOException("Failed to create manual downloads dir: " + manualDir.getAbsolutePath());
                    }
                    File manualDest = new File(manualDir, downloaded.getName());
                    moveFileReplacing(downloaded.toPath(), manualDest.toPath());
                    return new ToolSyncResult(
                            tool, OperationOutcome.DOWNLOADED_MANUAL, check.installedVersion, check.latestVersion,
                            manualDest, actualSha,
                            "Downloaded & verified " + asset.assetName + " to " + manualDest.getAbsolutePath(), null
                    );
                }

                // AUTOMATIC install into autoplug/tools/bin/ (or autoplug/tools/pwsh/)
                emit(listener, "Installing " + tool.displayName + " (" + check.latestVersion + ")...");
                File installedBinary = installVerifiedAsset(tool, asset, downloaded, stagingDir, requireSha256);

                InstalledToolRecord rec = new InstalledToolRecord();
                rec.id = tool.id;
                rec.version = check.latestVersion;
                rec.assetName = asset.assetName;
                rec.sha256 = actualSha;
                rec.platform = platform.id();
                rec.binaryPath = installedBinary.getAbsolutePath();
                rec.installedAtEpochMs = System.currentTimeMillis();

                Map<String, InstalledToolRecord> manifest = loadManifest();
                manifest.put(tool.id, rec);
                saveManifest(manifest);

                boolean wasUpgrade = check.installedVersion != null;
                OperationOutcome outcome = wasUpgrade ? OperationOutcome.UPDATED : OperationOutcome.INSTALLED;
                String msg = wasUpgrade
                        ? ("Updated " + tool.displayName + " (" + check.installedVersion + " -> " + check.latestVersion + ").")
                        : ("Installed " + tool.displayName + " " + check.latestVersion + " -> " + installedBinary.getAbsolutePath());
                return new ToolSyncResult(tool, outcome, check.installedVersion, check.latestVersion, installedBinary, actualSha, msg, null);
            } finally {
                FileUtils.deleteQuietly(stagingDir);
                cleanupEmptyTmpRoot();
            }
        } catch (Throwable t) {
            return new ToolSyncResult(
                    tool, OperationOutcome.FAILED, null, null, null, null,
                    "Failed to sync " + tool.displayName + ": " + (t.getMessage() != null ? t.getMessage() : t.toString()),
                    t
            );
        }
    }

    /**
     * Runs a quick non-destructive smoke check (e.g. {@code --version}) against an installed tool binary.
     */
    @NotNull
    public SmokeTestResult runSmokeTest(@NotNull ManagedCliTool tool, int timeoutSeconds) {
        File bin = getBinaryFile(tool);
        if (!bin.isFile()) {
            return new SmokeTestResult(false, -1, "Binary not installed: " + bin.getAbsolutePath());
        }
        List<String> cmd = new ArrayList<>();
        cmd.add(bin.getAbsolutePath());
        cmd.addAll(Arrays.asList(tool.getSmokeTestArgs()));
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(workingDir);
            pb.redirectErrorStream(true);
            p = pb.start();
            StringBuilder firstNonEmpty = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (firstNonEmpty.length() == 0 && !line.trim().isEmpty()) {
                        firstNonEmpty.append(line.trim());
                    }
                }
            }
            boolean finished = p.waitFor(Math.max(3, timeoutSeconds), TimeUnit.SECONDS);
            if (!finished) {
                p.destroyForcibly();
                return new SmokeTestResult(false, -1, "Timed out after " + timeoutSeconds + "s");
            }
            int code = p.exitValue();
            return new SmokeTestResult(code == 0, code, firstNonEmpty.toString());
        } catch (Exception e) {
            if (p != null) p.destroyForcibly();
            return new SmokeTestResult(false, -1, e.getMessage() != null ? e.getMessage() : e.toString());
        }
    }

    // =========================================================================
    // EXTRACTION & ATOMIC INSTALLATION
    // =========================================================================

    @NotNull
    private File installVerifiedAsset(
            @NotNull ManagedCliTool tool,
            @NotNull MatchedAsset asset,
            @NotNull File downloaded,
            @NotNull File stagingDir,
            boolean requireSha256) throws IOException {
        if (tool.installMode == InstallMode.FULL_DIRECTORY) {
            return installFullDirectoryRuntime(tool, asset, downloaded, stagingDir);
        }

        File binDir = getBinDir();
        if (!binDir.exists() && !binDir.mkdirs()) {
            throw new IOException("Failed to create tools bin directory: " + binDir.getAbsolutePath());
        }
        File targetBinary = getBinaryFile(tool);
        File stagedBinary = new File(stagingDir, "staged-" + targetBinary.getName());

        if (asset.archiveKind == ArchiveKind.RAW_BINARY) {
            moveFileReplacing(downloaded.toPath(), stagedBinary.toPath());
        } else {
            List<String> preferred = asset.preferredArchiveEntries != null
                    ? asset.preferredArchiveEntries
                    : Collections.singletonList(tool.binaryName(platform));
            try {
                extractSingleBinary(downloaded, asset.archiveKind, preferred, stagedBinary);
            } catch (IOException ex) {
                if (asset.archiveKind == ArchiveKind.SEVEN_Z
                        && platform.isWindows()
                        && asset.bootstrapExeUrl != null
                        && isUnsupportedSevenZCoderError(ex)) {
                    extractSingleFromSevenZViaVerifiedBootstrap(asset, downloaded, preferred, stagingDir, stagedBinary, requireSha256);
                } else {
                    throw ex;
                }
            }
        }

        if (!stagedBinary.isFile() || stagedBinary.length() == 0L) {
            throw new IOException("Extracted binary is missing or empty for " + tool.id);
        }
        makeExecutable(stagedBinary);
        moveFileReplacing(stagedBinary.toPath(), targetBinary.toPath());
        makeExecutable(targetBinary);
        return targetBinary;
    }

    @NotNull
    private File installFullDirectoryRuntime(
            @NotNull ManagedCliTool tool,
            @NotNull MatchedAsset asset,
            @NotNull File downloaded,
            @NotNull File stagingDir) throws IOException {
        File extractDir = new File(stagingDir, "extracted");
        if (!extractDir.mkdirs()) {
            throw new IOException("Failed to create staging extract dir: " + extractDir.getAbsolutePath());
        }
        extractFullArchiveSafely(downloaded, asset.archiveKind, extractDir, MAX_FULL_RUNTIME_EXTRACTED_BYTES);

        // If archive wrapped everything inside a single top-level directory, unwrap it cleanly
        File payloadRoot = unwrapSingleTopLevelDirIfBinaryInside(extractDir, tool.binaryName(platform));
        File expectedBinInStage = new File(payloadRoot, tool.binaryName(platform));
        if (!expectedBinInStage.isFile()) {
            throw new IOException("Expected executable '" + tool.binaryName(platform)
                    + "' was not found inside " + asset.assetName);
        }
        makeExecutable(expectedBinInStage);

        File finalDir = new File(getToolsRootDir(), tool.id);
        File backupDir = new File(getToolsRootDir(), tool.id + ".bak-" + UUID.randomUUID().toString().substring(0, 8));
        if (finalDir.getParentFile() != null && !finalDir.getParentFile().exists()) {
            finalDir.getParentFile().mkdirs();
        }
        boolean movedOld = false;
        try {
            if (finalDir.exists()) {
                moveDirReplacing(finalDir.toPath(), backupDir.toPath());
                movedOld = true;
            }
            moveDirReplacing(payloadRoot.toPath(), finalDir.toPath());
            if (movedOld) {
                FileUtils.deleteQuietly(backupDir);
            }
        } catch (IOException ex) {
            if (movedOld && backupDir.exists() && !finalDir.exists()) {
                try {
                    moveDirReplacing(backupDir.toPath(), finalDir.toPath());
                } catch (IOException ignored) {
                }
            }
            throw new IOException("Failed to swap " + tool.displayName + " runtime directory (close running terminal first if locked): " + ex.getMessage(), ex);
        }

        File finalBinary = new File(finalDir, tool.binaryName(platform));
        makeExecutable(finalBinary);
        return finalBinary;
    }

    static void extractSingleBinary(
            @NotNull File archiveFile,
            @NotNull ArchiveKind kind,
            @NotNull List<String> preferredEntries,
            @NotNull File destBinary) throws IOException {
        if (kind == ArchiveKind.ZIP) {
            extractSingleFromZip(archiveFile, preferredEntries, destBinary);
        } else if (kind == ArchiveKind.TAR_GZ || kind == ArchiveKind.TAR_XZ) {
            extractSingleFromTar(archiveFile, kind == ArchiveKind.TAR_XZ, preferredEntries, destBinary);
        } else if (kind == ArchiveKind.SEVEN_Z) {
            extractSingleFromSevenZ(archiveFile, preferredEntries, destBinary);
        } else {
            throw new IOException("Unsupported archive kind for single-binary extraction: " + kind);
        }
    }

    private static void extractSingleFromZip(
            @NotNull File zipPath,
            @NotNull List<String> preferredEntries,
            @NotNull File destBinary) throws IOException {
        try (ZipFile zf = new ZipFile(zipPath)) {
            ZipEntry best = null;
            int bestRank = Integer.MAX_VALUE;
            Enumeration<? extends ZipEntry> entries = zf.entries();
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                validateEntryNameSafe(e.getName());
                if (e.isDirectory()) continue;
                int rank = matchPreferenceRank(e.getName(), preferredEntries);
                if (rank >= 0 && rank < bestRank) {
                    best = e;
                    bestRank = rank;
                }
            }
            if (best == null) {
                throw new IOException("None of " + preferredEntries + " found inside ZIP " + zipPath.getName());
            }
            try (InputStream in = zf.getInputStream(best)) {
                copyBounded(in, destBinary, MAX_SINGLE_BINARY_EXTRACTED_BYTES);
            }
        }
    }

    private static void extractSingleFromTar(
            @NotNull File tarFile,
            boolean xzCompressed,
            @NotNull List<String> preferredEntries,
            @NotNull File destBinary) throws IOException {
        // Because tar is sequential, extract best matching candidate found (highest priority wins)
        File tempBest = new File(destBinary.getParentFile(), destBinary.getName() + ".cand");
        int bestRank = Integer.MAX_VALUE;
        try (InputStream fis = new BufferedInputStream(new FileInputStream(tarFile));
             InputStream decomp = xzCompressed ? new XZCompressorInputStream(fis) : new GzipCompressorInputStream(fis);
             TarArchiveInputStream tis = new TarArchiveInputStream(decomp)) {
            TarArchiveEntry entry;
            while ((entry = tis.getNextEntry()) != null) {
                validateEntryNameSafe(entry.getName());
                if (entry.isDirectory() || entry.isSymbolicLink()) continue;
                int rank = matchPreferenceRank(entry.getName(), preferredEntries);
                if (rank >= 0 && rank < bestRank) {
                    copyBounded(tis, tempBest, MAX_SINGLE_BINARY_EXTRACTED_BYTES);
                    bestRank = rank;
                    if (bestRank == 0) break;
                }
            }
        }
        if (bestRank == Integer.MAX_VALUE || !tempBest.isFile()) {
            FileUtils.deleteQuietly(tempBest);
            throw new IOException("None of " + preferredEntries + " found inside TAR " + tarFile.getName());
        }
        moveFileReplacing(tempBest.toPath(), destBinary.toPath());
    }

    private static void extractSingleFromSevenZ(
            @NotNull File sevenZFile,
            @NotNull List<String> preferredEntries,
            @NotNull File destBinary) throws IOException {
        File tempBest = new File(destBinary.getParentFile(), destBinary.getName() + ".cand");
        int bestRank = Integer.MAX_VALUE;
        try (SevenZArchiveReader reader = new SevenZArchiveReader(sevenZFile.toPath())) {
            SevenZArchiveEntry entry;
            while ((entry = reader.getNextEntry()) != null) {
                validateEntryNameSafe(entry.getName());
                if (entry.isDirectory() || !entry.hasStream()) continue;
                int rank = matchPreferenceRank(entry.getName(), preferredEntries);
                if (rank >= 0 && rank < bestRank) {
                    try (InputStream in = reader.getInputStream(entry)) {
                        copyBounded(in, tempBest, MAX_SINGLE_BINARY_EXTRACTED_BYTES);
                    }
                    bestRank = rank;
                    if (bestRank == 0) break;
                }
            }
        }
        if (bestRank == Integer.MAX_VALUE || !tempBest.isFile()) {
            FileUtils.deleteQuietly(tempBest);
            throw new IOException("None of " + preferredEntries + " found inside 7z " + sevenZFile.getName());
        }
        moveFileReplacing(tempBest.toPath(), destBinary.toPath());
    }

    private static boolean isUnsupportedSevenZCoderError(@NotNull IOException ex) {
        String msg = ex.getMessage();
        if (msg == null) return false;
        String low = msg.toLowerCase(Locale.ROOT);
        return low.contains("multi input/output") || low.contains("unsupported") || low.contains("bcj2");
    }

    /**
     * Fallback for BCJ2-compressed official {@code ip7z/7zip} {@code *-extra.7z} Windows archives:
     * downloads the official companion {@code 7zr.exe} from the same GitHub release, verifies its SHA-256
     * digest, validates all archive entry paths against Zip-Slip, and extracts only the matched executable.
     */
    private void extractSingleFromSevenZViaVerifiedBootstrap(
            @NotNull MatchedAsset asset,
            @NotNull File sevenZFile,
            @NotNull List<String> preferredEntries,
            @NotNull File stagingDir,
            @NotNull File destBinary,
            boolean requireSha256) throws IOException {
        if (asset.bootstrapExeUrl == null || asset.bootstrapExeUrl.trim().isEmpty()) {
            throw new IOException("7z archive uses BCJ2 multi-stream compression and no companion 7zr.exe bootstrapper is available.");
        }
        if (requireSha256 && (asset.bootstrapExeSha256 == null || asset.bootstrapExeSha256.isEmpty())) {
            throw new SecurityException("Refusing to run companion 7zr.exe bootstrapper without verified SHA-256 digest.");
        }
        File bootstrapExe = new File(stagingDir, "7zr-bootstrap.exe");
        downloadFile(asset.bootstrapExeUrl, bootstrapExe, 15L * 1024L * 1024L);
        String actualBootSha = UtilsCrypto.fastSHA256(bootstrapExe);
        if (actualBootSha == null || actualBootSha.trim().isEmpty()) {
            throw new IOException("Failed to compute SHA-256 for 7zr.exe bootstrapper.");
        }
        if (asset.bootstrapExeSha256 != null && !asset.bootstrapExeSha256.equalsIgnoreCase(actualBootSha.trim())) {
            throw new SecurityException("SHA-256 mismatch for companion 7zr.exe! Expected: "
                    + asset.bootstrapExeSha256 + ", actual: " + actualBootSha.trim());
        }

        // 1. Inspect archive entries first (Zip-Slip guard + select highest-priority arch binary)
        List<String> listLines = execCapture(stagingDir, 30,
                bootstrapExe.getAbsolutePath(), "l", "-slt", "-bd", "--", sevenZFile.getAbsolutePath());
        String chosenRawEntry = null;
        int bestRank = Integer.MAX_VALUE;
        boolean skippedArchiveSelfHeader = false;
        for (String line : listLines) {
            if (!line.startsWith("Path = ")) continue;
            if (!skippedArchiveSelfHeader) {
                skippedArchiveSelfHeader = true;
                continue;
            }
            String entryPath = line.substring("Path = ".length()).trim();
            if (entryPath.isEmpty()) continue;
            validateEntryNameSafe(entryPath);
            int rank = matchPreferenceRank(entryPath, preferredEntries);
            if (rank >= 0 && rank < bestRank) {
                bestRank = rank;
                chosenRawEntry = entryPath;
            }
        }
        if (chosenRawEntry == null) {
            throw new IOException("None of " + preferredEntries + " found inside " + sevenZFile.getName());
        }

        // 2. Extract only the single validated binary flat into an isolated staging dir
        File flatOut = new File(stagingDir, "7z-boot-out");
        if (!flatOut.mkdirs()) {
            throw new IOException("Failed to create 7zr staging dir: " + flatOut.getAbsolutePath());
        }
        execCapture(stagingDir, 30,
                bootstrapExe.getAbsolutePath(), "e", "-y", "-bd",
                "-o" + flatOut.getAbsolutePath(),
                "--", sevenZFile.getAbsolutePath(), chosenRawEntry);

        String baseName = chosenRawEntry.replace('\\', '/');
        int slash = baseName.lastIndexOf('/');
        if (slash >= 0) baseName = baseName.substring(slash + 1);
        File extracted = new File(flatOut, baseName);
        if (!extracted.isFile() || extracted.length() == 0L || extracted.length() > MAX_SINGLE_BINARY_EXTRACTED_BYTES) {
            throw new IOException("7zr bootstrapper did not produce expected binary '" + baseName + "'.");
        }
        moveFileReplacing(extracted.toPath(), destBinary.toPath());
    }

    @NotNull
    private static List<String> execCapture(@NotNull File workDir, int timeoutSeconds, @NotNull String... cmd) throws IOException {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(workDir);
        pb.redirectErrorStream(true);
        Process p = pb.start();
        List<String> lines = new ArrayList<>();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                lines.add(line);
            }
        }
        try {
            if (!p.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                throw new IOException("Bootstrap extractor timed out after " + timeoutSeconds + "s.");
            }
        } catch (InterruptedException ie) {
            p.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new IOException("Bootstrap extractor interrupted.", ie);
        }
        if (p.exitValue() != 0) {
            throw new IOException("Bootstrap extractor failed (exit " + p.exitValue() + "): "
                    + (lines.isEmpty() ? "" : lines.get(lines.size() - 1)));
        }
        return lines;
    }

    static void extractFullArchiveSafely(
            @NotNull File archiveFile,
            @NotNull ArchiveKind kind,
            @NotNull File destDir,
            long maxTotalBytes) throws IOException {
        Path canonicalRoot = destDir.toPath().toAbsolutePath().normalize();
        long totalWritten = 0L;

        if (kind == ArchiveKind.ZIP) {
            try (ZipFile zf = new ZipFile(archiveFile)) {
                Enumeration<? extends ZipEntry> entries = zf.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry e = entries.nextElement();
                    validateEntryNameSafe(e.getName());
                    Path out = resolveSafeChild(canonicalRoot, e.getName());
                    if (e.isDirectory()) {
                        Files.createDirectories(out);
                    } else {
                        if (out.getParent() != null) Files.createDirectories(out.getParent());
                        try (InputStream in = zf.getInputStream(e)) {
                            totalWritten += copyBounded(in, out.toFile(), maxTotalBytes - totalWritten);
                        }
                    }
                }
            }
        } else if (kind == ArchiveKind.TAR_GZ || kind == ArchiveKind.TAR_XZ) {
            try (InputStream fis = new BufferedInputStream(new FileInputStream(archiveFile));
                 InputStream decomp = kind == ArchiveKind.TAR_XZ ? new XZCompressorInputStream(fis) : new GzipCompressorInputStream(fis);
                 TarArchiveInputStream tis = new TarArchiveInputStream(decomp)) {
                TarArchiveEntry entry;
                while ((entry = tis.getNextEntry()) != null) {
                    validateEntryNameSafe(entry.getName());
                    if (entry.isSymbolicLink()) {
                        throw new SecurityException("Refusing symlink entry inside archive: " + entry.getName());
                    }
                    Path out = resolveSafeChild(canonicalRoot, entry.getName());
                    if (entry.isDirectory()) {
                        Files.createDirectories(out);
                    } else {
                        if (out.getParent() != null) Files.createDirectories(out.getParent());
                        totalWritten += copyBounded(tis, out.toFile(), maxTotalBytes - totalWritten);
                        if ((entry.getMode() & 0111) != 0) {
                            makeExecutable(out.toFile());
                        }
                    }
                }
            }
        } else {
            throw new IOException("Unsupported full-directory archive format: " + kind);
        }
    }

    /**
     * Matches normalized archive entry paths against an ordered preference list.
     * Exact normalized matches score {@code i * 2} while nested suffix matches ({@code .../pref}) score
     * {@code i * 2 + 1}, ensuring e.g. root {@code 7za.exe} always beats {@code arm64/7za.exe} on x86.
     */
    static int matchPreferenceRank(@NotNull String rawEntryName, @NotNull List<String> preferredEntries) {
        String norm = normalizeEntryPath(rawEntryName);
        if (norm.isEmpty()) return -1;
        String normLow = norm.toLowerCase(Locale.ROOT);
        for (int i = 0; i < preferredEntries.size(); i++) {
            String pref = normalizeEntryPath(preferredEntries.get(i)).toLowerCase(Locale.ROOT);
            if (pref.isEmpty()) continue;
            if (normLow.equals(pref)) {
                return i * 2;
            }
            if (normLow.endsWith("/" + pref)) {
                return i * 2 + 1;
            }
        }
        return -1;
    }

    static void validateEntryNameSafe(@Nullable String rawName) throws IOException {
        if (rawName == null || rawName.isEmpty()) {
            throw new SecurityException("Archive contains empty entry name.");
        }
        if (rawName.indexOf('\0') >= 0) {
            throw new SecurityException("Archive entry contains NUL byte.");
        }
        String norm = rawName.replace('\\', '/');
        if (norm.startsWith("/") || (norm.length() >= 2 && norm.charAt(1) == ':')) {
            throw new SecurityException("Zip-Slip blocked (absolute entry path): " + rawName);
        }
        for (String seg : norm.split("/")) {
            if ("..".equals(seg)) {
                throw new SecurityException("Zip-Slip blocked (parent traversal): " + rawName);
            }
        }
    }

    @NotNull
    private static Path resolveSafeChild(@NotNull Path canonicalRoot, @NotNull String entryName) throws IOException {
        String clean = normalizeEntryPath(entryName);
        Path target = canonicalRoot.resolve(clean).normalize();
        if (!target.startsWith(canonicalRoot)) {
            throw new SecurityException("Zip-Slip blocked (escapes target root): " + entryName);
        }
        return target;
    }

    @NotNull
    private static String normalizeEntryPath(@NotNull String raw) {
        String s = raw.replace('\\', '/').trim();
        while (s.startsWith("./")) s = s.substring(2);
        while (s.startsWith("/")) s = s.substring(1);
        return s;
    }

    @NotNull
    private static File unwrapSingleTopLevelDirIfBinaryInside(@NotNull File extractDir, @NotNull String binaryName) {
        if (new File(extractDir, binaryName).isFile()) return extractDir;
        File[] children = extractDir.listFiles();
        if (children != null && children.length == 1 && children[0].isDirectory()) {
            if (new File(children[0], binaryName).isFile()) {
                return children[0];
            }
        }
        return extractDir;
    }

    private static long copyBounded(@NotNull InputStream in, @NotNull File outFile, long maxBytes) throws IOException {
        if (maxBytes <= 0L) {
            throw new SecurityException("Archive extraction exceeded maximum allowed size.");
        }
        long written = 0L;
        byte[] buf = new byte[65536];
        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(outFile), 65536)) {
            int n;
            while ((n = in.read(buf)) != -1) {
                written += n;
                if (written > maxBytes) {
                    throw new SecurityException("Archive extraction exceeded size limit (" + maxBytes + " bytes).");
                }
                out.write(buf, 0, n);
            }
        }
        return written;
    }

    // =========================================================================
    // HTTP & CHECKSUM PARSING
    // =========================================================================

    @NotNull
    private JsonObject fetchJsonObject(@NotNull String url) throws IOException {
        Request.Builder rb = new Request.Builder()
                .url(url)
                .header("User-Agent", "AutoPlug-Client - https://autoplug.one")
                .header("Accept", "application/vnd.github+json");
        attachGithubAuthIfTrusted(rb, url);

        try (Response resp = httpClient.newCall(rb.build()).execute()) {
            if (resp.code() != 200) {
                throw new IOException("HTTP " + resp.code() + " while querying " + url);
            }
            ResponseBody body = resp.body();
            if (body == null) throw new IOException("Empty response body from " + url);
            String json = body.string();
            JsonElement parsed = JsonParser.parseString(json);
            if (!parsed.isJsonObject()) {
                throw new IOException("Expected JSON object from " + url);
            }
            return parsed.getAsJsonObject();
        }
    }

    private void downloadFile(@NotNull String url, @NotNull File dest, long maxBytes) throws IOException {
        // Deliberately do NOT send Authorization header on public release asset downloads (which redirect to CDN hosts)
        Request req = new Request.Builder()
                .url(url)
                .header("User-Agent", "AutoPlug-Client - https://autoplug.one")
                .build();
        try (Response resp = httpClient.newCall(req).execute()) {
            if (resp.code() != 200) {
                throw new IOException("Download failed with HTTP " + resp.code() + " for " + url);
            }
            ResponseBody body = resp.body();
            if (body == null) {
                throw new IOException("Download returned empty body for " + url);
            }
            long contentLen = body.contentLength();
            if (contentLen > maxBytes) {
                throw new SecurityException("Remote asset exceeds maximum allowed size (" + contentLen + " > " + maxBytes + " bytes).");
            }
            try (InputStream in = new BufferedInputStream(body.byteStream())) {
                copyBounded(in, dest, maxBytes);
            }
        }
    }

    @Nullable
    private String fetchChecksumFromCompanionFile(@NotNull String checksumUrl, @NotNull String assetName) throws IOException {
        Request req = new Request.Builder()
                .url(checksumUrl)
                .header("User-Agent", "AutoPlug-Client - https://autoplug.one")
                .build();
        try (Response resp = httpClient.newCall(req).execute()) {
            if (resp.code() != 200 || resp.body() == null) return null;
            byte[] raw = resp.body().bytes();
            String text = decodeChecksumText(raw);
            return parseChecksumFromText(text, assetName);
        }
    }

    /**
     * Decodes UTF-8 or UTF-16LE/BE (used by Microsoft PowerShell's {@code hashes.sha256}) checksum files.
     */
    @NotNull
    static String decodeChecksumText(@NotNull byte[] raw) {
        if (raw.length >= 2) {
            if ((raw[0] & 0xFF) == 0xFF && (raw[1] & 0xFF) == 0xFE) {
                return new String(raw, 2, raw.length - 2, StandardCharsets.UTF_16LE);
            }
            if ((raw[0] & 0xFF) == 0xFE && (raw[1] & 0xFF) == 0xFF) {
                return new String(raw, 2, raw.length - 2, StandardCharsets.UTF_16BE);
            }
        }
        String s = new String(raw, StandardCharsets.UTF_8);
        if (!s.isEmpty() && s.charAt(0) == '\uFEFF') {
            s = s.substring(1);
        }
        return s;
    }

    /**
     * Parses a SHA-256 hex digest for {@code assetName} from single-hash {@code .sha256} files or
     * multi-entry {@code sha256sum.txt} / {@code hashes.sha256} manifests.
     */
    @Nullable
    static String parseChecksumFromText(@NotNull String text, @NotNull String assetName) {
        String targetLow = assetName.toLowerCase(Locale.ROOT);
        String singleCandidate = null;
        int hashLines = 0;

        for (String line : text.replace("\r\n", "\n").split("\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
            Matcher m = HEX_64_PATTERN.matcher(trimmed);
            if (!m.find()) continue;
            String hex = m.group(1).toLowerCase(Locale.ROOT);
            hashLines++;
            if (singleCandidate == null) singleCandidate = hex;
            String lowLine = trimmed.toLowerCase(Locale.ROOT);
            if (lowLine.contains(targetLow)) {
                return hex;
            }
        }
        return hashLines == 1 ? singleCandidate : null;
    }

    private void attachGithubAuthIfTrusted(@NotNull Request.Builder rb, @NotNull String url) {
        if (!GithubSearch.isTrustedGithubHost(url)) return;
        String token = githubTokenOverride != null ? githubTokenOverride : GithubSearch.resolveGithubToken();
        if (token != null && !token.trim().isEmpty()) {
            rb.header("Authorization", "Bearer " + token.trim());
        }
    }

    // =========================================================================
    // FILESYSTEM HELPERS
    // =========================================================================

    private static void makeExecutable(@NotNull File file) {
        try {
            Set<PosixFilePermission> perms = new HashSet<>();
            perms.add(PosixFilePermission.OWNER_READ);
            perms.add(PosixFilePermission.OWNER_WRITE);
            perms.add(PosixFilePermission.OWNER_EXECUTE);
            perms.add(PosixFilePermission.GROUP_READ);
            perms.add(PosixFilePermission.GROUP_EXECUTE);
            perms.add(PosixFilePermission.OTHERS_READ);
            perms.add(PosixFilePermission.OTHERS_EXECUTE);
            Files.setPosixFilePermissions(file.toPath(), perms);
        } catch (UnsupportedOperationException | IOException ignored) {
            // Non-POSIX filesystem (e.g. Windows NTFS)
        }
        file.setExecutable(true, false);
    }

    private static void moveFileReplacing(@NotNull Path source, @NotNull Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void moveDirReplacing(@NotNull Path source, @NotNull Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(source, target);
        }
    }

    private void cleanupEmptyTmpRoot() {
        File tmpRoot = new File(getToolsRootDir(), ".tmp");
        if (tmpRoot.isDirectory()) {
            String[] list = tmpRoot.list();
            if (list == null || list.length == 0) {
                tmpRoot.delete();
            }
        }
    }

    @NotNull
    private static String sanitizeAssetFileName(@NotNull String raw) {
        String base = raw.replace('\\', '/');
        int idx = base.lastIndexOf('/');
        if (idx >= 0) base = base.substring(idx + 1);
        base = base.replaceAll("[^A-Za-z0-9._-]", "_");
        return base.isEmpty() ? "asset.bin" : base;
    }

    @Nullable
    private static String getString(@NotNull JsonObject obj, @NotNull String key) {
        if (!obj.has(key) || obj.get(key).isJsonNull()) return null;
        return obj.get(key).getAsString();
    }

    private static void emit(@Nullable ProgressListener listener, @NotNull String msg) {
        if (listener != null) listener.onStatus(msg);
    }
}
