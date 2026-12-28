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
import com.osiris.autoplug.client.managers.FileManager;
import com.osiris.autoplug.client.utils.GD;
import com.osiris.jlib.logger.AL;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.Status;
import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.diff.DiffFormatter;
import org.eclipse.jgit.diff.Edit;
import org.eclipse.jgit.diff.RawTextComparator;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectLoader;
import org.eclipse.jgit.lib.ObjectReader;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.StoredConfig;
import org.eclipse.jgit.patch.FileHeader;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevTree;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.AbstractTreeIterator;
import org.eclipse.jgit.treewalk.CanonicalTreeParser;
import org.eclipse.jgit.treewalk.EmptyTreeIterator;
import org.eclipse.jgit.treewalk.FileTreeIterator;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.eclipse.jgit.treewalk.filter.PathFilter;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Embedded pure-Java Git (Eclipse JGit) configuration change tracker &amp; post-update reporter.
 * <p>
 * Maintains an isolated Git repository under {@code ./autoplug/config-history/} containing a mirrored
 * allowlist of server, plugin, and mod text configuration files — completely isolated from any user
 * {@code ./.git} repository and strictly excluding worlds, JARs, databases, logs, and AutoPlug secrets.
 * <p>
 * Disabled by default in {@code ./autoplug/safety.yml} ({@code safety.config-git.enable: false}).
 * When enabled:
 * <ol>
 *     <li>Captures a pre-update config baseline commit whenever plugins, mods, or the server update.</li>
 *     <li>After the server boots ({@code Done (}) and plugins/mods migrate their configs, automatically
 *         commits the post-update state, extracts semantic added/removed/changed keys, redacts secrets,
 *         writes a full diff log, and prints a concise report to the console.</li>
 *     <li>Provides {@code .config status | diff | history | commit | restore} for inspection &amp; rollback.</li>
 * </ol>
 */
public final class ConfigGitTracker {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Object REPO_LOCK = new Object();
    private static final String PENDING_MARKER_NAME = ".pending-update.json";
    private static final long STACK_SAME_CYCLE_MS = 15 * 60_000L;

    private static final Set<String> ALLOWED_EXTENSIONS = new HashSet<>(Arrays.asList(
            ".yml", ".yaml", ".toml", ".json", ".json5", ".properties", ".conf", ".cfg", ".ini", ".hocon", ".xml", ".txt"
    ));

    private static final Set<String> EXCLUDED_DIR_NAMES = new HashSet<>(Arrays.asList(
            ".git", "autoplug", "logs", "crash-reports", "cache", "backups", "libraries", "versions",
            ".fabric", ".paper-remapped", "bundler", "userdata", "playerdata", "stats", "advancements",
            "region", "entities", "poi", "data", "datapacks", "generated", "dynmap", "bluemap", "web",
            "tiles", "schematics", "node_modules", "remappedsrc", "downloading", "temp", "tmp", "tmp-client"
    ));

    private static final Set<String> EXCLUDED_FILE_NAMES = new HashSet<>(Arrays.asList(
            "usercache.json", "usernamecache.json", "version_history.json", "eula.txt",
            "session.lock", "latest.log", ".env"
    ));

    // Secret AutoPlug files that must NEVER enter embedded Git even if explicitly listed
    private static final Set<String> BLOCKED_SECRET_REL_PATHS = new HashSet<>(Arrays.asList(
            "autoplug/general.yml", "autoplug/backup.yml", "autoplug/safety.yml",
            "autoplug/ssh.yml", "autoplug/mcp.yml"
    ));

    private static final int MAX_WALK_DEPTH = 8;

    // Secret redaction patterns applied to diff/report output (never mutating underlying repo objects)
    private static final Pattern DISCORD_WEBHOOK =
            Pattern.compile("https://(?:ptb\\.|canary\\.)?discord(?:app)?\\.com/api/webhooks/\\d+/[^\\s\"'<>)]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern SLACK_WEBHOOK =
            Pattern.compile("https://hooks\\.slack\\.com/services/[^\\s\"'<>)]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern URL_CREDS =
            Pattern.compile("(?i)(https?://)[^/\\s:@]+:[^/\\s@]+@");
    private static final Pattern SECRET_KV =
            Pattern.compile("(?i)(rcon\\.password|password|passphrase|client[-_]?secret|refresh[-_]?token|auth[-_]?token|github[-_]?token|server[-_]?key|api[-_]?key|access[-_]?token|secret[-_]?key|webhook[-_]?url)(\\s*[:=]\\s*)[^\\r\\n]+");

    // Semantic key extraction from diff lines (YAML / TOML / .properties)
    private static final Pattern YAML_OR_PROP_KEY = Pattern.compile("^\\s*([A-Za-z0-9_.-]+)\\s*[:=]\\s*(.*)$");

    // Zero-disk-I/O hot-path caches for Server.ASYNC_SERVER_IN
    private static volatile boolean pendingCacheInit = false;
    private static volatile File cachedWorkingDir = null;
    private static volatile boolean cachedHasPending = false;
    private static volatile boolean postBootScheduled = false;

    public static final class ConfigOptions {
        public boolean enable = false;
        public File repoDir;
        public boolean reportAfterServerBoot = true;
        public int bootSettleSeconds = 5;
        public int maxDiffLinesInReport = 40;
        public int maxFileSizeKb = 512;
        public List<String> includePaths = new ArrayList<>(Collections.singletonList("./"));
        public List<String> excludePaths = new ArrayList<>(Arrays.asList(
                "./autoplug",
                "./logs",
                "./crash-reports",
                "./cache",
                "./libraries",
                "./versions",
                "./.fabric",
                "./backups"
        ));

        public ConfigOptions(@NotNull File workingDir) {
            this.repoDir = new File(workingDir, "autoplug/config-history");
        }

        @NotNull
        public static ConfigOptions fromConfig(@NotNull File workingDir) {
            ConfigOptions opts = new ConfigOptions(workingDir);
            try {
                SafetyConfig cfg = new SafetyConfig();
                opts.enable = cfg.config_git_enable.asBoolean();
                String rawRepo = cfg.config_git_repo_path.asString();
                if (rawRepo != null && !rawRepo.trim().isEmpty()) {
                    opts.repoDir = resolveUnderOrAbsolute(workingDir, rawRepo.trim());
                }
                opts.reportAfterServerBoot = cfg.config_git_report_after_boot.asBoolean();
                opts.bootSettleSeconds = Math.max(0, cfg.config_git_boot_settle_seconds.asInt());
                opts.maxDiffLinesInReport = Math.max(5, cfg.config_git_max_diff_lines.asInt());
                opts.maxFileSizeKb = Math.max(16, cfg.config_git_max_file_size_kb.asInt());
                List<String> inc = cfg.config_git_include_paths.asStringList();
                if (inc != null && !inc.isEmpty()) {
                    opts.includePaths = new ArrayList<>();
                    for (String s : inc) {
                        if (s != null && !s.trim().isEmpty()) opts.includePaths.add(s.trim());
                    }
                }
                List<String> exc = cfg.config_git_exclude_paths.asStringList();
                if (exc != null && !exc.isEmpty()) {
                    opts.excludePaths = new ArrayList<>();
                    for (String s : exc) {
                        if (s != null && !s.trim().isEmpty()) opts.excludePaths.add(s.trim());
                    }
                }
            } catch (Exception ignored) {
            }
            return opts;
        }
    }

    public static final class FileChange {
        public final String changeType; // ADDED, MODIFIED, DELETED
        public final String path;
        public final int addedLines;
        public final int removedLines;
        public final List<String> addedKeys = new ArrayList<>();
        public final List<String> removedKeys = new ArrayList<>();
        public final List<String> changedKeys = new ArrayList<>();

        public FileChange(String changeType, String path, int addedLines, int removedLines) {
            this.changeType = changeType;
            this.path = path;
            this.addedLines = addedLines;
            this.removedLines = removedLines;
        }
    }

    public static final class DiffReport {
        @Nullable
        public final String commitId;
        @Nullable
        public final String shortCommitId;
        @Nullable
        public final String parentCommitId;
        public final String message;
        public final long timestampMs;
        public final boolean committed;
        public final List<FileChange> fileChanges = new ArrayList<>();
        public String redactedUnifiedDiff = "";
        @Nullable
        public File savedReportFile;

        public DiffReport(@Nullable String commitId, @Nullable String parentCommitId,
                          @NotNull String message, long timestampMs, boolean committed) {
            this.commitId = commitId;
            this.shortCommitId = (commitId != null && commitId.length() >= 7) ? commitId.substring(0, 7) : commitId;
            this.parentCommitId = parentCommitId;
            this.message = message;
            this.timestampMs = timestampMs;
            this.committed = committed;
        }

        public boolean hasChanges() {
            return !fileChanges.isEmpty();
        }
    }

    public static final class CommitSummary {
        public final String commitId;
        public final String shortId;
        public final long timestampMs;
        public final String message;
        public final int changedFileCount;

        public CommitSummary(String commitId, long timestampMs, String message, int changedFileCount) {
            this.commitId = commitId;
            this.shortId = commitId != null && commitId.length() >= 7 ? commitId.substring(0, 7) : commitId;
            this.timestampMs = timestampMs;
            this.message = message;
            this.changedFileCount = changedFileCount;
        }
    }

    public static final class PendingUpdateMarker {
        public String baselineCommitId;
        public long armedAtMs;
        public List<String> updatedItems = new ArrayList<>();
    }

    public static final class RestoreResult {
        public final boolean success;
        public final String commitId;
        @Nullable
        public final String safetyCommitId;
        public final List<String> restoredFiles = new ArrayList<>();
        public final String message;

        public RestoreResult(boolean success, String commitId, @Nullable String safetyCommitId, String message) {
            this.success = success;
            this.commitId = commitId;
            this.safetyCommitId = safetyCommitId;
            this.message = message;
        }
    }

    private ConfigGitTracker() {
    }

    public static boolean isEnabledInConfig() {
        try {
            return new SafetyConfig().config_git_enable.asBoolean();
        } catch (Exception ignored) {
            return false;
        }
    }

    public static void invalidateCache() {
        synchronized (REPO_LOCK) {
            pendingCacheInit = false;
            cachedWorkingDir = null;
            cachedHasPending = false;
            postBootScheduled = false;
        }
    }

    public static void reloadFromConfig() {
        invalidateCache();
    }

    /**
     * Records a pre-update embedded Git config baseline and arms post-boot config-change reporting
     * when {@code safety.config-git.enable} is {@code true}. Safe to call from multiple updaters in
     * one startup cycle (stacks updated item labels while preserving the initial baseline commit).
     */
    public static void recordPreUpdateBaselineIfEnabled(@NotNull String source, @NotNull List<String> updatedItems) {
        if (GD.WORKING_DIR == null) return;
        ConfigOptions opts = ConfigOptions.fromConfig(GD.WORKING_DIR);
        if (!opts.enable) return;
        try {
            recordPreUpdateBaseline(GD.WORKING_DIR, opts, source, updatedItems);
        } catch (Exception e) {
            AL.warn("[ConfigGit] Failed to record pre-update config baseline: " + e.getMessage());
        }
    }

    @NotNull
    public static PendingUpdateMarker recordPreUpdateBaseline(@NotNull File workingDir,
                                                              @NotNull ConfigOptions options,
                                                              @NotNull String source,
                                                              @NotNull List<String> updatedItems) throws Exception {
        synchronized (REPO_LOCK) {
            String summary = updatedItems.isEmpty() ? source : (source + ": " + String.join(", ", updatedItems));
            DiffReport preCommit = captureSnapshot(workingDir, options, "Pre-update config baseline (" + summary + ")");
            String headId = preCommit.commitId;
            if (headId == null) {
                headId = resolveHeadCommitId(options.repoDir);
            }

            long now = System.currentTimeMillis();
            PendingUpdateMarker existing = loadPendingMarker(options.repoDir);
            PendingUpdateMarker marker;
            if (existing != null && (now - existing.armedAtMs) >= 0 && (now - existing.armedAtMs) <= STACK_SAME_CYCLE_MS) {
                marker = existing;
                if (marker.baselineCommitId == null || marker.baselineCommitId.isEmpty()) {
                    marker.baselineCommitId = headId;
                }
            } else {
                marker = new PendingUpdateMarker();
                marker.baselineCommitId = headId;
                marker.armedAtMs = now;
            }
            for (String item : updatedItems) {
                if (item != null && !item.trim().isEmpty() && !marker.updatedItems.contains(item.trim())) {
                    marker.updatedItems.add(item.trim());
                }
            }
            if (marker.updatedItems.isEmpty()) {
                marker.updatedItems.add(source);
            }
            savePendingMarker(options.repoDir, marker);
            cachedWorkingDir = workingDir;
            cachedHasPending = true;
            pendingCacheInit = true;
            postBootScheduled = false;
            return marker;
        }
    }

    /**
     * Called on every live server console line from {@code Server.ASYNC_SERVER_IN}.
     * Zero disk I/O on the hot path when no post-update config check is pending.
     */
    public static void onServerConsoleLine(@Nullable String line) {
        if (line == null || line.isEmpty() || GD.WORKING_DIR == null) return;
        File wd = GD.WORKING_DIR;
        if (!hasPendingFast(wd)) return;
        if (postBootScheduled) return;
        if (!line.contains("Done (")) return;

        synchronized (REPO_LOCK) {
            if (postBootScheduled || !cachedHasPending) return;
            ConfigOptions opts = ConfigOptions.fromConfig(wd);
            if (!opts.enable || !opts.reportAfterServerBoot) {
                clearPendingMarker(opts.repoDir);
                return;
            }
            postBootScheduled = true;
            final int settleSec = opts.bootSettleSeconds;
            Thread t = new Thread(() -> {
                try {
                    if (settleSec > 0) {
                        Thread.sleep(settleSec * 1000L);
                    }
                    finalizePendingUpdateReport(wd, ConfigOptions.fromConfig(wd));
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                } catch (Exception e) {
                    AL.warn("[ConfigGit] Post-boot config diff report failed: " + e.getMessage());
                } finally {
                    synchronized (REPO_LOCK) {
                        postBootScheduled = false;
                    }
                }
            }, "AutoPlug-ConfigGit-PostBoot");
            t.setDaemon(true);
            t.start();
        }
    }

    /**
     * Called when the server stops gracefully so any pending update config changes written on
     * shutdown are still captured &amp; reported.
     */
    public static void onServerStopped() {
        if (GD.WORKING_DIR == null) return;
        File wd = GD.WORKING_DIR;
        if (!hasPendingFast(wd)) return;
        try {
            ConfigOptions opts = ConfigOptions.fromConfig(wd);
            if (opts.enable) {
                finalizePendingUpdateReport(wd, opts);
            }
        } catch (Exception e) {
            AL.warn("[ConfigGit] Post-stop config diff report failed: " + e.getMessage());
        }
    }

    private static boolean hasPendingFast(@NotNull File workingDir) {
        if (pendingCacheInit && workingDir.equals(cachedWorkingDir)) {
            return cachedHasPending;
        }
        synchronized (REPO_LOCK) {
            if (pendingCacheInit && workingDir.equals(cachedWorkingDir)) {
                return cachedHasPending;
            }
            cachedWorkingDir = workingDir;
            File defaultMarker = new File(new File(workingDir, "autoplug/config-history"), PENDING_MARKER_NAME);
            if (defaultMarker.isFile()) {
                cachedHasPending = true;
            } else {
                ConfigOptions opts = ConfigOptions.fromConfig(workingDir);
                cachedHasPending = opts.enable && loadPendingMarker(opts.repoDir) != null;
            }
            pendingCacheInit = true;
            return cachedHasPending;
        }
    }

    /**
     * Finalizes a pending post-update config check: commits any config changes written during
     * server startup, saves a full redacted report to {@code ./autoplug/logs/}, and logs a concise
     * summary directly to the user console.
     */
    @Nullable
    public static DiffReport finalizePendingUpdateReport(@NotNull File workingDir,
                                                         @NotNull ConfigOptions options) throws Exception {
        synchronized (REPO_LOCK) {
            PendingUpdateMarker marker = loadPendingMarker(options.repoDir);
            if (marker == null) {
                cachedWorkingDir = workingDir;
                cachedHasPending = false;
                pendingCacheInit = true;
                return null;
            }
            clearPendingMarker(options.repoDir);
            String itemsLabel = marker.updatedItems.isEmpty()
                    ? "update"
                    : String.join(", ", marker.updatedItems);
            DiffReport report = captureSnapshot(workingDir, options,
                    "Post-update config changes after: " + itemsLabel);

            if (report.committed && report.hasChanges()) {
                report.savedReportFile = writeDiffReportFile(workingDir, itemsLabel, report);
                logUserFriendlyReport(itemsLabel, marker.baselineCommitId, report, options.maxDiffLinesInReport);
            } else {
                AL.info("[ConfigGit] No configuration changes detected after update (" + itemsLabel + ").");
            }
            return report;
        }
    }

    /**
     * Mirrors all allowlisted config files from {@code workingDir} into the isolated embedded Git
     * repository and creates a commit if anything was added, modified, or deleted.
     */
    @NotNull
    public static DiffReport captureSnapshot(@NotNull File workingDir,
                                             @NotNull ConfigOptions options,
                                             @NotNull String commitMessage) throws Exception {
        synchronized (REPO_LOCK) {
            ensureInitialized(options.repoDir);
            syncMirrorWorkingTree(workingDir, options);

            try (Git git = Git.open(options.repoDir)) {
                git.add().addFilepattern(".").call();
                git.add().setUpdate(true).addFilepattern(".").call();

                Status status = git.status().call();
                ObjectId oldHead = git.getRepository().resolve(Constants.HEAD);
                if (oldHead != null && status.isClean()) {
                    return new DiffReport(oldHead.getName(), null, commitMessage, System.currentTimeMillis(), false);
                }
                if (oldHead == null && status.isClean()) {
                    // Nothing tracked yet; do not create an empty orphan commit
                    return new DiffReport(null, null, commitMessage, System.currentTimeMillis(), false);
                }

                PersonIdent author = new PersonIdent("AutoPlug", "autoplug@localhost");
                RevCommit commit = git.commit()
                        .setAuthor(author)
                        .setCommitter(author)
                        .setMessage(commitMessage)
                        .call();

                RevTree parentTree = null;
                String parentId = null;
                if (commit.getParentCount() > 0) {
                    parentId = commit.getParent(0).getId().getName();
                    try (RevWalk rw = new RevWalk(git.getRepository())) {
                        parentTree = rw.parseCommit(commit.getParent(0).getId()).getTree();
                    }
                }
                DiffReport report = new DiffReport(
                        commit.getId().getName(),
                        parentId,
                        commitMessage,
                        commit.getCommitTime() * 1000L,
                        true
                );
                populateDiffBetweenTrees(git.getRepository(), parentTree, commit.getTree(), report);
                return report;
            }
        }
    }

    /**
     * Computes a non-destructive diff of live config files in {@code workingDir} against {@code HEAD}
     * without creating a new commit (used by {@code .config status} and {@code .config diff}).
     */
    @NotNull
    public static DiffReport inspectWorkingDiff(@NotNull File workingDir,
                                                @NotNull ConfigOptions options) throws Exception {
        synchronized (REPO_LOCK) {
            if (!new File(options.repoDir, ".git").isDirectory()) {
                return new DiffReport(null, null, "Not initialized", System.currentTimeMillis(), false);
            }
            syncMirrorWorkingTree(workingDir, options);

            try (Git git = Git.open(options.repoDir)) {
                Repository repo = git.getRepository();
                ObjectId headId = repo.resolve(Constants.HEAD);
                DiffReport report = new DiffReport(
                        null,
                        headId != null ? headId.getName() : null,
                        "Uncommitted working configuration changes vs HEAD",
                        System.currentTimeMillis(),
                        false
                );
                AbstractTreeIterator oldTree = headId != null
                        ? prepareTreeParser(repo, headId)
                        : new EmptyTreeIterator();
                AbstractTreeIterator newTree = new FileTreeIterator(repo);
                populateDiffFromIterators(repo, oldTree, newTree, report);
                return report;
            }
        }
    }

    /**
     * Computes the secret-redacted unified diff and per-file key summary for any historical commit.
     */
    @Nullable
    public static DiffReport inspectCommitDiff(@NotNull File repoDir, @NotNull String commitRef) throws Exception {
        synchronized (REPO_LOCK) {
            if (!new File(repoDir, ".git").isDirectory()) return null;
            try (Git git = Git.open(repoDir)) {
                Repository repo = git.getRepository();
                ObjectId objId = repo.resolve(commitRef);
                if (objId == null) return null;
                try (RevWalk rw = new RevWalk(repo)) {
                    RevCommit commit = rw.parseCommit(objId);
                    RevCommit parent = commit.getParentCount() > 0 ? rw.parseCommit(commit.getParent(0).getId()) : null;
                    DiffReport report = new DiffReport(
                            commit.getId().getName(),
                            parent != null ? parent.getId().getName() : null,
                            commit.getFullMessage().trim(),
                            commit.getCommitTime() * 1000L,
                            true
                    );
                    populateDiffBetweenTrees(repo, parent != null ? parent.getTree() : null, commit.getTree(), report);
                    return report;
                }
            }
        }
    }

    /**
     * Lists the most recent commits in the embedded config Git repository.
     */
    @NotNull
    public static List<CommitSummary> listHistory(@NotNull File repoDir, int limit) throws Exception {
        synchronized (REPO_LOCK) {
            List<CommitSummary> list = new ArrayList<>();
            if (!new File(repoDir, ".git").isDirectory()) return list;
            try (Git git = Git.open(repoDir)) {
                Repository repo = git.getRepository();
                if (repo.resolve(Constants.HEAD) == null) return list;
                Iterable<RevCommit> commits = git.log().setMaxCount(Math.max(1, limit)).call();
                for (RevCommit c : commits) {
                    int changedCount = countChangedFiles(repo, c);
                    list.add(new CommitSummary(
                            c.getId().getName(),
                            c.getCommitTime() * 1000L,
                            c.getShortMessage(),
                            changedCount
                    ));
                }
            }
            return list;
        }
    }

    /**
     * Restores either a single config file (when {@code relativeFilePath} is provided) or all tracked
     * config files from {@code commitRef} back into {@code workingDir}. Creates a pre-restore safety
     * commit first so any restore itself is reversible.
     */
    @NotNull
    public static RestoreResult restoreFromCommit(@NotNull File workingDir,
                                                  @NotNull ConfigOptions options,
                                                  @NotNull String commitRef,
                                                  @Nullable String relativeFilePath) throws Exception {
        synchronized (REPO_LOCK) {
            if (!new File(options.repoDir, ".git").isDirectory()) {
                return new RestoreResult(false, commitRef, null,
                        "No embedded config Git repository found at " + options.repoDir.getAbsolutePath());
            }

            String cleanRel = null;
            if (relativeFilePath != null && !relativeFilePath.trim().isEmpty()) {
                cleanRel = normalizeRelativeConfigPath(relativeFilePath);
                if (cleanRel == null) {
                    return new RestoreResult(false, commitRef, null,
                            "Invalid or unsafe relative config path: " + relativeFilePath);
                }
            }

            // Capture safety checkpoint before mutating live server configs
            DiffReport safety = captureSnapshot(workingDir, options,
                    "Pre-restore safety checkpoint before restoring " + commitRef);
            String safetyId = safety.committed ? safety.shortCommitId : null;

            Path workRoot = workingDir.toPath().toAbsolutePath().normalize();
            String resolvedFullId;
            String resolvedShortId;
            List<String> restored = new ArrayList<>();

            try (Git git = Git.open(options.repoDir)) {
                Repository repo = git.getRepository();
                ObjectId targetObj = repo.resolve(commitRef);
                if (targetObj == null) {
                    return new RestoreResult(false, commitRef, safetyId, "Commit not found: " + commitRef);
                }
                try (RevWalk rw = new RevWalk(repo)) {
                    RevCommit commit = rw.parseCommit(targetObj);
                    resolvedFullId = commit.getId().getName();
                    resolvedShortId = resolvedFullId.substring(0, 7);

                    try (TreeWalk tw = new TreeWalk(repo)) {
                        tw.addTree(commit.getTree());
                        tw.setRecursive(true);
                        if (cleanRel != null) {
                            tw.setFilter(PathFilter.create(cleanRel));
                        }
                        while (tw.next()) {
                            String entryPath = tw.getPathString();
                            if (PENDING_MARKER_NAME.equals(entryPath) || entryPath.startsWith(".git/")) continue;
                            Path liveTarget = workRoot.resolve(entryPath).normalize();
                            if (!liveTarget.startsWith(workRoot)) continue;
                            ObjectLoader loader = repo.open(tw.getObjectId(0));
                            if (liveTarget.getParent() != null) Files.createDirectories(liveTarget.getParent());
                            Files.write(liveTarget, loader.getBytes());
                            restored.add(entryPath);
                        }
                    }
                }
            }

            if (restored.isEmpty()) {
                return new RestoreResult(false, resolvedShortId, safetyId,
                        cleanRel != null
                                ? "File '" + cleanRel + "' was not found in commit " + resolvedShortId + "."
                                : "Commit " + resolvedShortId + " contained no tracked config files.");
            }

            // Record post-restore commit so Git history reflects the rollback cleanly
            captureSnapshot(workingDir, options,
                    "Restored " + restored.size() + " config file(s) from " + resolvedShortId
                            + (cleanRel != null ? " (" + cleanRel + ")" : ""));

            RestoreResult res = new RestoreResult(true, resolvedShortId, safetyId,
                    "Restored " + restored.size() + " config file(s) from commit " + resolvedShortId
                            + (safetyId != null ? " (pre-restore safety checkpoint: " + safetyId + ")." : "."));
            res.restoredFiles.addAll(restored);
            return res;
        }
    }

    /**
     * Redacts sensitive secret/credential values inside diff text before displaying in console/logs.
     */
    @NotNull
    public static String redactSensitiveDiff(@Nullable String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String s = raw;
        s = DISCORD_WEBHOOK.matcher(s).replaceAll("https://discord.com/api/webhooks/<REDACTED>");
        s = SLACK_WEBHOOK.matcher(s).replaceAll("https://hooks.slack.com/services/<REDACTED>");
        s = URL_CREDS.matcher(s).replaceAll("$1<REDACTED>@");
        s = SECRET_KV.matcher(s).replaceAll("$1$2<REDACTED>");
        return s;
    }

    // ========================================================================================================
    // Internal Mirror Sync, JGit Diff & Semantic Key Extraction Helpers
    // ========================================================================================================

    private static void ensureInitialized(@NotNull File repoDir) throws Exception {
        if (!repoDir.exists() && !repoDir.mkdirs()) {
            throw new IOException("Failed to create embedded Git directory: " + repoDir);
        }
        File dotGit = new File(repoDir, ".git");
        if (!dotGit.isDirectory()) {
            try (Git git = Git.init().setDirectory(repoDir).call()) {
                StoredConfig cfg = git.getRepository().getConfig();
                cfg.setBoolean("core", null, "autocrlf", false);
                cfg.setString("user", null, "name", "AutoPlug");
                cfg.setString("user", null, "email", "autoplug@localhost");
                cfg.save();
            }
        }
        // Ensure .pending-update.json is always ignored by Git inside the mirror repo
        File gitExclude = new File(repoDir, ".git/info/exclude");
        if (gitExclude.getParentFile() != null) gitExclude.getParentFile().mkdirs();
        String existing = gitExclude.isFile()
                ? new String(Files.readAllBytes(gitExclude.toPath()), StandardCharsets.UTF_8) : "";
        if (!existing.contains(PENDING_MARKER_NAME)) {
            String updated = existing + (existing.endsWith("\n") || existing.isEmpty() ? "" : "\n")
                    + PENDING_MARKER_NAME + "\n";
            Files.write(gitExclude.toPath(), updated.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static void syncMirrorWorkingTree(@NotNull File workingDir,
                                              @NotNull ConfigOptions options) throws IOException {
        Path workRoot = workingDir.toPath().toAbsolutePath().normalize();
        Path repoRoot = options.repoDir.toPath().toAbsolutePath().normalize();
        long maxBytes = Math.max(16L, options.maxFileSizeKb) * 1024L;

        // Resolve configured user exclude paths relative to workingDir
        Set<Path> excludedRoots = new HashSet<>();
        excludedRoots.add(repoRoot);
        if (options.excludePaths != null) {
            for (String rawExc : options.excludePaths) {
                if (rawExc == null || rawExc.trim().isEmpty()) continue;
                Path ep = resolveUnderOrAbsolute(workingDir, rawExc.trim()).toPath().toAbsolutePath().normalize();
                excludedRoots.add(ep);
            }
        }

        // Collect all eligible live config files keyed by forward-slash relative path
        Map<String, Path> liveConfigs = new TreeMap<>();
        for (String rawInc : options.includePaths) {
            if (rawInc == null || rawInc.trim().isEmpty()) continue;
            File target = resolveUnderOrAbsolute(workingDir, rawInc.trim());
            Path targetPath = target.toPath().toAbsolutePath().normalize();
            if (!targetPath.startsWith(workRoot) || !Files.exists(targetPath)) continue;
            // Never mirror anything inside the repo dir itself
            if (targetPath.startsWith(repoRoot)) continue;

            if (Files.isRegularFile(targetPath)) {
                collectIfEligible(workRoot, targetPath, maxBytes, excludedRoots, true, liveConfigs);
            } else if (Files.isDirectory(targetPath)) {
                walkEligibleConfigs(workRoot, repoRoot, targetPath, maxBytes, excludedRoots, 0, liveConfigs);
            }
        }

        // Write/update mirrored files only when contents differ (keeps timestamps & I/O minimal)
        for (Map.Entry<String, Path> entry : liveConfigs.entrySet()) {
            Path mirrorDst = repoRoot.resolve(entry.getKey()).normalize();
            if (!mirrorDst.startsWith(repoRoot)) continue;
            byte[] srcBytes = Files.readAllBytes(entry.getValue());
            if (Files.isRegularFile(mirrorDst)) {
                byte[] existing = Files.readAllBytes(mirrorDst);
                if (Arrays.equals(srcBytes, existing)) continue;
            }
            if (mirrorDst.getParent() != null) Files.createDirectories(mirrorDst.getParent());
            Files.write(mirrorDst, srcBytes);
        }

        // Remove stale mirrored files that no longer exist in workingDir (leaving .git & marker untouched)
        if (Files.isDirectory(repoRoot)) {
            pruneDeletedMirrorFiles(repoRoot, repoRoot, liveConfigs.keySet());
        }
    }

    private static void walkEligibleConfigs(Path workRoot, Path repoRoot, Path dir,
                                            long maxBytes, Set<Path> excludedRoots, int depth,
                                            Map<String, Path> out) {
        if (depth > MAX_WALK_DEPTH) return;
        File[] children = dir.toFile().listFiles();
        if (children == null) return;
        for (File child : children) {
            Path p = child.toPath().toAbsolutePath().normalize();
            if (Files.isSymbolicLink(p)) continue;
            if (p.startsWith(repoRoot) || isUnderExcluded(p, excludedRoots)) continue;
            String lower = child.getName().toLowerCase(Locale.ROOT);
            if (child.isDirectory()) {
                if (EXCLUDED_DIR_NAMES.contains(lower)) continue;
                walkEligibleConfigs(workRoot, repoRoot, p, maxBytes, excludedRoots, depth + 1, out);
            } else if (child.isFile()) {
                collectIfEligible(workRoot, p, maxBytes, excludedRoots, false, out);
            }
        }
    }

    private static void collectIfEligible(Path workRoot, Path file, long maxBytes,
                                          Set<Path> excludedRoots, boolean explicitFile,
                                          Map<String, Path> out) {
        try {
            if (!Files.isRegularFile(file) || Files.isSymbolicLink(file)) return;
            Path rel = workRoot.relativize(file);
            String relStr = rel.toString().replace('\\', '/');
            if (relStr.isEmpty() || relStr.startsWith("../")) return;

            String lowerRel = relStr.toLowerCase(Locale.ROOT);
            if (lowerRel.equals(".git") || lowerRel.startsWith(".git/")) return;
            if (BLOCKED_SECRET_REL_PATHS.contains(lowerRel)) return;
            if (!explicitFile) {
                if (lowerRel.equals("autoplug") || lowerRel.startsWith("autoplug/")) return;
                if (isUnderExcluded(file, excludedRoots)) return;
            }
            String fileNameLower = file.getFileName().toString().toLowerCase(Locale.ROOT);
            if (EXCLUDED_FILE_NAMES.contains(fileNameLower) || fileNameLower.startsWith(".env")) return;
            if (!hasAllowedExtension(fileNameLower)) return;

            long size = Files.size(file);
            if (size > maxBytes) return;
            if (isLikelyBinary(file)) return;

            out.put(relStr, file);
        } catch (IOException ignored) {
        }
    }

    private static boolean isUnderExcluded(Path p, Set<Path> excludedRoots) {
        for (Path ex : excludedRoots) {
            if (p.equals(ex) || p.startsWith(ex)) return true;
        }
        return false;
    }

    private static void pruneDeletedMirrorFiles(Path repoRoot, Path currentDir, Set<String> liveRelPaths) {
        File[] children = currentDir.toFile().listFiles();
        if (children == null) return;
        for (File child : children) {
            String name = child.getName();
            if (".git".equals(name) || PENDING_MARKER_NAME.equals(name)) continue;
            Path p = child.toPath().toAbsolutePath().normalize();
            if (child.isDirectory()) {
                pruneDeletedMirrorFiles(repoRoot, p, liveRelPaths);
                File[] remaining = child.listFiles();
                if (remaining != null && remaining.length == 0) {
                    child.delete();
                }
            } else if (child.isFile()) {
                String rel = repoRoot.relativize(p).toString().replace('\\', '/');
                if (!liveRelPaths.contains(rel)) {
                    child.delete();
                }
            }
        }
    }

    private static void populateDiffBetweenTrees(@NotNull Repository repo,
                                                 @Nullable RevTree oldTreeObj,
                                                 @NotNull RevTree newTreeObj,
                                                 @NotNull DiffReport report) throws IOException {
        try (ObjectReader reader = repo.newObjectReader()) {
            AbstractTreeIterator oldIter;
            if (oldTreeObj != null) {
                CanonicalTreeParser oldParser = new CanonicalTreeParser();
                oldParser.reset(reader, oldTreeObj.getId());
                oldIter = oldParser;
            } else {
                oldIter = new EmptyTreeIterator();
            }
            CanonicalTreeParser newParser = new CanonicalTreeParser();
            newParser.reset(reader, newTreeObj.getId());
            populateDiffFromIterators(repo, oldIter, newParser, report);
        }
    }

    private static void populateDiffFromIterators(@NotNull Repository repo,
                                                  @NotNull AbstractTreeIterator oldIter,
                                                  @NotNull AbstractTreeIterator newIter,
                                                  @NotNull DiffReport report) throws IOException {
        ByteArrayOutputStream fullPatchOut = new ByteArrayOutputStream();
        try (DiffFormatter df = new DiffFormatter(fullPatchOut)) {
            df.setRepository(repo);
            df.setDiffComparator(RawTextComparator.DEFAULT);
            df.setDetectRenames(true);
            df.setContext(2);

            List<DiffEntry> entries = df.scan(oldIter, newIter);
            for (DiffEntry entry : entries) {
                String path = entry.getChangeType() == DiffEntry.ChangeType.DELETE
                        ? entry.getOldPath()
                        : entry.getNewPath();
                if (PENDING_MARKER_NAME.equals(path)) continue;

                FileHeader fh = df.toFileHeader(entry);
                int added = 0;
                int removed = 0;
                for (Edit edit : fh.toEditList()) {
                    added += edit.getEndB() - edit.getBeginB();
                    removed += edit.getEndA() - edit.getBeginA();
                }

                // Format using the SAME DiffFormatter that ran scan(oldIter, newIter) so FileTreeIterator working-tree reads work!
                df.flush();
                int patchStart = fullPatchOut.size();
                df.format(entry);
                df.flush();
                byte[] allBytes = fullPatchOut.toByteArray();
                String singlePatch = new String(allBytes, patchStart, allBytes.length - patchStart, StandardCharsets.UTF_8);

                String typeStr;
                switch (entry.getChangeType()) {
                    case ADD:
                        typeStr = "ADDED";
                        break;
                    case DELETE:
                        typeStr = "DELETED";
                        break;
                    default:
                        typeStr = "MODIFIED";
                        break;
                }
                FileChange fc = new FileChange(typeStr, path, added, removed);
                extractSemanticKeys(singlePatch, fc);
                report.fileChanges.add(fc);
            }
            df.flush();
        }
        report.redactedUnifiedDiff = redactSensitiveDiff(new String(fullPatchOut.toByteArray(), StandardCharsets.UTF_8));
    }

    static void extractSemanticKeys(@NotNull String unifiedPatch, @NotNull FileChange target) {
        Set<String> addedKeys = new LinkedHashSet<>();
        Set<String> removedKeys = new LinkedHashSet<>();
        String[] lines = unifiedPatch.replace("\r\n", "\n").split("\n");
        for (String line : lines) {
            if (line.startsWith("+++") || line.startsWith("---") || line.startsWith("@@")) continue;
            if (line.startsWith("+")) {
                String key = parseKey(line.substring(1));
                if (key != null) addedKeys.add(key);
            } else if (line.startsWith("-")) {
                String key = parseKey(line.substring(1));
                if (key != null) removedKeys.add(key);
            }
        }
        for (String k : addedKeys) {
            if (removedKeys.contains(k)) {
                target.changedKeys.add(k);
            } else {
                target.addedKeys.add(k);
            }
        }
        for (String k : removedKeys) {
            if (!addedKeys.contains(k)) {
                target.removedKeys.add(k);
            }
        }
    }

    @Nullable
    private static String parseKey(@NotNull String body) {
        String trimmed = body.trim();
        if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("//")
                || trimmed.startsWith("-") || trimmed.startsWith("{") || trimmed.startsWith("}")) {
            return null;
        }
        Matcher m = YAML_OR_PROP_KEY.matcher(body);
        if (!m.matches()) return null;
        String key = m.group(1);
        if (key == null || key.length() > 64) return null;
        return key;
    }

    private static int countChangedFiles(@NotNull Repository repo, @NotNull RevCommit commit) {
        try (ObjectReader reader = repo.newObjectReader();
             DiffFormatter df = new DiffFormatter(new ByteArrayOutputStream())) {
            df.setRepository(repo);
            AbstractTreeIterator oldIter;
            if (commit.getParentCount() > 0) {
                try (RevWalk rw = new RevWalk(repo)) {
                    RevCommit parent = rw.parseCommit(commit.getParent(0).getId());
                    CanonicalTreeParser p = new CanonicalTreeParser();
                    p.reset(reader, parent.getTree().getId());
                    oldIter = p;
                }
            } else {
                oldIter = new EmptyTreeIterator();
            }
            CanonicalTreeParser newIter = new CanonicalTreeParser();
            newIter.reset(reader, commit.getTree().getId());
            return df.scan(oldIter, newIter).size();
        } catch (Exception ignored) {
            return 0;
        }
    }

    private static AbstractTreeIterator prepareTreeParser(@NotNull Repository repo, @NotNull ObjectId commitId) throws IOException {
        try (RevWalk rw = new RevWalk(repo)) {
            RevCommit commit = rw.parseCommit(commitId);
            RevTree tree = commit.getTree();
            CanonicalTreeParser parser = new CanonicalTreeParser();
            try (ObjectReader reader = repo.newObjectReader()) {
                parser.reset(reader, tree.getId());
            }
            return parser;
        }
    }

    @Nullable
    private static String resolveHeadCommitId(@NotNull File repoDir) {
        if (!new File(repoDir, ".git").isDirectory()) return null;
        try (Git git = Git.open(repoDir)) {
            ObjectId head = git.getRepository().resolve(Constants.HEAD);
            return head != null ? head.getName() : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static void logUserFriendlyReport(@NotNull String itemsLabel,
                                              @Nullable String baselineCommitId,
                                              @NotNull DiffReport report,
                                              int maxDiffLines) {
        String shortId = report.shortCommitId != null ? report.shortCommitId : "HEAD";
        String prevShort = (baselineCommitId != null && baselineCommitId.length() >= 7)
                ? baselineCommitId.substring(0, 7)
                : (report.parentCommitId != null && report.parentCommitId.length() >= 7
                ? report.parentCommitId.substring(0, 7) : null);

        AL.info("[ConfigGit] Configuration changes detected after update (" + itemsLabel + ") [commit " + shortId + "]:");
        for (FileChange fc : report.fileChanges) {
            String marker = "ADDED".equals(fc.changeType) ? "+" : ("DELETED".equals(fc.changeType) ? "-" : "~");
            StringBuilder line = new StringBuilder();
            line.append("  ").append(marker).append(' ').append(fc.path)
                    .append(" (+").append(fc.addedLines).append(" / -").append(fc.removedLines).append(')');
            String keySummary = formatKeySummary(fc);
            if (!keySummary.isEmpty()) {
                line.append(" [").append(keySummary).append(']');
            }
            AL.info(line.toString());
        }

        if (report.redactedUnifiedDiff != null && !report.redactedUnifiedDiff.trim().isEmpty()) {
            String[] diffLines = report.redactedUnifiedDiff.replace("\r\n", "\n").split("\n");
            int show = Math.min(diffLines.length, Math.max(5, maxDiffLines));
            AL.info("[ConfigGit] --- Diff preview (" + show + "/" + diffLines.length + " lines; run '.config diff " + shortId + "' for full diff) ---");
            for (int i = 0; i < show; i++) {
                AL.info("  " + diffLines[i]);
            }
            if (diffLines.length > show) {
                AL.info("  ... (" + (diffLines.length - show) + " more line(s) truncated)");
            }
        }
        if (report.savedReportFile != null) {
            AL.info("[ConfigGit] Full diff report saved to: " + report.savedReportFile.getAbsolutePath());
        }
        if (prevShort != null) {
            AL.info("[ConfigGit] Tip: Run '.config history' or '.config restore " + prevShort + " <file>' to revert any unwanted change.");
        }
    }

    @NotNull
    public static String formatKeySummary(@NotNull FileChange fc) {
        List<String> parts = new ArrayList<>();
        if (!fc.addedKeys.isEmpty()) parts.add("added: " + joinPreview(fc.addedKeys, 6));
        if (!fc.changedKeys.isEmpty()) parts.add("changed: " + joinPreview(fc.changedKeys, 6));
        if (!fc.removedKeys.isEmpty()) parts.add("removed: " + joinPreview(fc.removedKeys, 6));
        return String.join(" | ", parts);
    }

    private static String joinPreview(List<String> items, int max) {
        if (items.size() <= max) return String.join(", ", items);
        return String.join(", ", items.subList(0, max)) + " (+" + (items.size() - max) + " more)";
    }

    @Nullable
    private static File writeDiffReportFile(@NotNull File workingDir,
                                            @NotNull String itemsLabel,
                                            @NotNull DiffReport report) {
        try {
            File logsDir = new File(workingDir, "autoplug/logs");
            if (!logsDir.exists()) logsDir.mkdirs();
            String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date());
            File outFile = new File(logsDir, "config-diff-" + stamp + ".log");
            StringBuilder sb = new StringBuilder();
            sb.append("=== AutoPlug Embedded Git Config Change Report ===\n");
            sb.append("Updated: ").append(itemsLabel).append('\n');
            sb.append("Commit:  ").append(report.commitId).append('\n');
            if (report.parentCommitId != null) {
                sb.append("Parent:  ").append(report.parentCommitId).append('\n');
            }
            sb.append("\nChanged Files (").append(report.fileChanges.size()).append("):\n");
            for (FileChange fc : report.fileChanges) {
                sb.append(" - [").append(fc.changeType).append("] ").append(fc.path)
                        .append(" (+").append(fc.addedLines).append(" / -").append(fc.removedLines).append(')');
                String ks = formatKeySummary(fc);
                if (!ks.isEmpty()) sb.append(" [").append(ks).append(']');
                sb.append('\n');
            }
            sb.append("\nUnified Diff (secrets redacted):\n");
            sb.append(report.redactedUnifiedDiff).append('\n');
            Files.write(outFile.toPath(), sb.toString().getBytes(StandardCharsets.UTF_8));
            return outFile;
        } catch (Exception ignored) {
            return null;
        }
    }

    @Nullable
    public static PendingUpdateMarker loadPendingMarker(@NotNull File repoDir) {
        File f = new File(repoDir, PENDING_MARKER_NAME);
        if (!f.isFile()) return null;
        try {
            String raw = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            return GSON.fromJson(raw, PendingUpdateMarker.class);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static void savePendingMarker(@NotNull File repoDir, @NotNull PendingUpdateMarker marker) throws IOException {
        if (!repoDir.exists()) repoDir.mkdirs();
        File f = new File(repoDir, PENDING_MARKER_NAME);
        Files.write(f.toPath(), GSON.toJson(marker).getBytes(StandardCharsets.UTF_8));
    }

    public static void clearPendingMarker(@NotNull File repoDir) {
        synchronized (REPO_LOCK) {
            File f = new File(repoDir, PENDING_MARKER_NAME);
            if (f.exists()) f.delete();
            cachedHasPending = false;
            pendingCacheInit = true;
        }
    }

    private static boolean hasAllowedExtension(@NotNull String lowerFileName) {
        for (String ext : ALLOWED_EXTENSIONS) {
            if (lowerFileName.endsWith(ext)) return true;
        }
        return false;
    }

    private static boolean isLikelyBinary(@NotNull Path file) throws IOException {
        byte[] buf = new byte[4096];
        try (InputStream in = Files.newInputStream(file)) {
            int n = in.read(buf);
            for (int i = 0; i < n; i++) {
                if (buf[i] == 0) return true;
            }
        }
        return false;
    }

    @Nullable
    private static String normalizeRelativeConfigPath(@NotNull String raw) {
        String s = raw.trim().replace('\\', '/');
        while (s.startsWith("./")) s = s.substring(2);
        while (s.startsWith("/")) s = s.substring(1);
        if (s.isEmpty() || s.contains("..") || s.startsWith(".git") || s.toLowerCase(Locale.ROOT).startsWith("autoplug/")) {
            return null;
        }
        return s;
    }

    @NotNull
    private static File resolveUnderOrAbsolute(@NotNull File workingDir, @NotNull String rawPath) {
        String p = rawPath.trim();
        if (p.equals(".") || p.equals("./") || p.equals(".\\")) {
            return workingDir;
        }
        if (p.startsWith("./") || p.startsWith(".\\")) {
            return new File(workingDir, p.substring(2));
        }
        File f = new File(p);
        if (f.isAbsolute()) return f;
        File converted = FileManager.convertRelativeToAbsolutePath(p);
        return converted != null ? converted : new File(workingDir, p);
    }
}
