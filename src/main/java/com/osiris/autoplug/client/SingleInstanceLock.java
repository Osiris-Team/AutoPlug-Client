/*
 * Copyright (c) 2021-2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client;

import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Properties;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * OS-enforced single-instance lock scoped to a server's working directory.
 * <p>
 * Uses an exclusive {@link FileLock} on {@code <workingDir>/autoplug/system/autoplug.lock}
 * paired with a readable sibling metadata file {@code autoplug.instance} so a second accidental
 * launch (e.g. double-clicking {@code start.bat}/{@code start.cmd}) is detected immediately
 * before logs, configs, or network connections are touched. Because the lock is held by the OS
 * kernel, crashes or forced kills release it automatically with zero stale-lock fallout.
 */
public final class SingleInstanceLock implements AutoCloseable {
    public static final String ALLOW_MULTIPLE_FLAG = "--allow-multiple-instances";
    public static final String ALLOW_MULTIPLE_PROPERTY = "autoplug.allowMultipleInstances";
    public static final String LOCK_RELATIVE_PATH = "autoplug/system/autoplug.lock";
    public static final String INFO_RELATIVE_PATH = "autoplug/system/autoplug.instance";
    public static final String DUPLICATE_LOG_RELATIVE_PATH = "autoplug/logs/duplicate-instance.log";

    private static final long DEFAULT_GRACE_WAIT_MS = 1500L;
    private static final long POLL_INTERVAL_MS = 250L;

    private static volatile SingleInstanceLock currentLock;
    private static volatile oshi.SystemInfo cachedSystemInfo;

    public enum Status {
        ACQUIRED,
        ALREADY_RUNNING,
        UNAVAILABLE
    }

    public static final class InstanceInfo {
        public final long pid;
        @Nullable public final String startedAt;
        @Nullable public final String workingDir;
        @Nullable public final Boolean processAlive;

        public InstanceInfo(long pid, @Nullable String startedAt, @Nullable String workingDir, @Nullable Boolean processAlive) {
            this.pid = pid;
            this.startedAt = startedAt;
            this.workingDir = workingDir;
            this.processAlive = processAlive;
        }
    }

    public static final class RunningProcessInfo {
        public final long pid;
        public final String name;
        public final String command;
        @Nullable public final String workingDir;
        @Nullable public final String startedAt;
        public final boolean currentProcess;

        public RunningProcessInfo(long pid, String name, String command,
                                  @Nullable String workingDir, @Nullable String startedAt, boolean currentProcess) {
            this.pid = pid;
            this.name = name;
            this.command = command;
            this.workingDir = workingDir;
            this.startedAt = startedAt;
            this.currentProcess = currentProcess;
        }
    }

    public static final class AcquireResult {
        public final Status status;
        @Nullable public final SingleInstanceLock lock;
        public final Path lockFile;
        @Nullable public final InstanceInfo existingInstance;
        @Nullable public final String errorMessage;

        private AcquireResult(Status status,
                              @Nullable SingleInstanceLock lock,
                              Path lockFile,
                              @Nullable InstanceInfo existingInstance,
                              @Nullable String errorMessage) {
            this.status = status;
            this.lock = lock;
            this.lockFile = lockFile;
            this.existingInstance = existingInstance;
            this.errorMessage = errorMessage;
        }

        public boolean isAcquired() {
            return status == Status.ACQUIRED;
        }

        public boolean isAlreadyRunning() {
            return status == Status.ALREADY_RUNNING;
        }
    }

    private final Path workingDir;
    private final Path lockFile;
    private final Path infoFile;
    private final long pid;
    private final String startedAt;
    private FileChannel channel;
    private FileLock fileLock;
    private volatile boolean released = false;

    private SingleInstanceLock(Path workingDir, Path lockFile, Path infoFile,
                               FileChannel channel, FileLock fileLock, long pid, String startedAt) {
        this.workingDir = workingDir;
        this.lockFile = lockFile;
        this.infoFile = infoFile;
        this.channel = channel;
        this.fileLock = fileLock;
        this.pid = pid;
        this.startedAt = startedAt;
    }

    public static boolean isBypassRequested(@Nullable java.util.Collection<String> args) {
        if (Boolean.getBoolean(ALLOW_MULTIPLE_PROPERTY)) return true;
        if (args != null) {
            for (String arg : args) {
                if (ALLOW_MULTIPLE_FLAG.equalsIgnoreCase(arg)) return true;
            }
        }
        return false;
    }

    public static AcquireResult acquireCurrent(File workingDir) {
        AcquireResult result = acquire(workingDir.toPath(), DEFAULT_GRACE_WAIT_MS);
        if (result.isAcquired()) {
            currentLock = result.lock;
        }
        return result;
    }

    @Nullable
    public static SingleInstanceLock getCurrent() {
        return currentLock;
    }

    public static synchronized void releaseCurrent() {
        SingleInstanceLock lock = currentLock;
        currentLock = null;
        if (lock != null) {
            lock.close();
        }
    }

    public static AcquireResult acquire(Path workingDir) {
        return acquire(workingDir, DEFAULT_GRACE_WAIT_MS);
    }

    public static AcquireResult acquire(Path workingDir, long graceWaitMs) {
        Path normalizedDir = workingDir.toAbsolutePath().normalize();
        Path lockFile = normalizedDir.resolve(LOCK_RELATIVE_PATH);
        Path infoFile = normalizedDir.resolve(INFO_RELATIVE_PATH);

        try {
            Path parent = lockFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
        } catch (IOException e) {
            return new AcquireResult(Status.UNAVAILABLE, null, lockFile, null,
                    "Failed to prepare lock directory: " + e.getMessage());
        }

        long deadline = System.currentTimeMillis() + Math.max(0L, graceWaitMs);
        while (true) {
            AcquireResult attempt = tryAcquireOnce(normalizedDir, lockFile, infoFile);
            if (attempt.status != Status.ALREADY_RUNNING) {
                return attempt;
            }
            long remaining = deadline - System.currentTimeMillis();
            if (remaining <= 0L) {
                return new AcquireResult(Status.ALREADY_RUNNING, null, lockFile, readInstanceInfo(infoFile), null);
            }
            try {
                Thread.sleep(Math.min(POLL_INTERVAL_MS, remaining));
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return new AcquireResult(Status.ALREADY_RUNNING, null, lockFile, readInstanceInfo(infoFile), null);
            }
        }
    }

    private static AcquireResult tryAcquireOnce(Path workingDir, Path lockFile, Path infoFile) {
        FileChannel channel = null;
        try {
            channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            FileLock lock = channel.tryLock();
            if (lock == null) {
                closeQuietly(channel);
                return new AcquireResult(Status.ALREADY_RUNNING, null, lockFile, null, null);
            }

            long pid = currentPid();
            String startedAt = Instant.now().toString();
            writeInstanceInfoQuietly(infoFile, pid, startedAt, workingDir);

            SingleInstanceLock instance = new SingleInstanceLock(workingDir, lockFile, infoFile, channel, lock, pid, startedAt);
            return new AcquireResult(Status.ACQUIRED, instance, lockFile, new InstanceInfo(pid, startedAt, workingDir.toString(), Boolean.TRUE), null);
        } catch (OverlappingFileLockException e) {
            closeQuietly(channel);
            return new AcquireResult(Status.ALREADY_RUNNING, null, lockFile, null, null);
        } catch (IOException e) {
            closeQuietly(channel);
            // Some Windows sharing modes or exotic filesystems may throw IOException on lock contention
            if (isContentionIoException(e)) {
                return new AcquireResult(Status.ALREADY_RUNNING, null, lockFile, null, e.getMessage());
            }
            return new AcquireResult(Status.UNAVAILABLE, null, lockFile, null, e.getMessage());
        } catch (Exception e) {
            closeQuietly(channel);
            return new AcquireResult(Status.UNAVAILABLE, null, lockFile, null, e.getMessage());
        }
    }

    private static boolean isContentionIoException(IOException e) {
        String msg = e.getMessage();
        if (msg == null) return false;
        String lower = msg.toLowerCase(Locale.ROOT);
        return lower.contains("another process has locked")
                || lower.contains("being used by another process")
                || lower.contains("resource temporarily unavailable")
                || lower.contains("anderer prozess")
                || lower.contains("bereits verwendet");
    }

    private static void writeInstanceInfoQuietly(Path infoFile, long pid, String startedAt, Path workingDir) {
        try {
            Properties props = new Properties();
            props.setProperty("pid", Long.toString(pid));
            props.setProperty("startedAt", startedAt);
            props.setProperty("workingDir", workingDir.toString());
            try (OutputStream out = Files.newOutputStream(infoFile,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
                props.store(out, "Active AutoPlug-Client instance metadata");
            }
        } catch (Exception ignored) {
            // Best-effort diagnostics only; lockFile is the source of truth
        }
    }

    @Nullable
    public static InstanceInfo readInstanceInfo(Path infoFile) {
        if (!Files.isRegularFile(infoFile)) return null;
        try (InputStream in = Files.newInputStream(infoFile)) {
            Properties props = new Properties();
            props.load(in);
            long pid = -1L;
            String pidStr = props.getProperty("pid");
            if (pidStr != null && !pidStr.trim().isEmpty()) {
                try {
                    pid = Long.parseLong(pidStr.trim());
                } catch (NumberFormatException ignored) {}
            }
            Boolean alive = null;
            if (pid > 0) {
                try {
                    alive = ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(Boolean.FALSE);
                } catch (Throwable ignored) {}
            }
            return new InstanceInfo(pid, props.getProperty("startedAt"), props.getProperty("workingDir"), alive);
        } catch (Exception e) {
            return null;
        }
    }

    public static String formatAlreadyRunningBanner(Path workingDir, AcquireResult result) {
        StringBuilder sb = new StringBuilder();
        sb.append("\n========================================================================\n");
        sb.append("[AutoPlug] ERROR: Another AutoPlug-Client instance is already running\n");
        sb.append("in this directory! Startup aborted to prevent log/config corruption\n");
        sb.append("and Web-Panel reconnect loops.\n\n");
        sb.append("  Directory  : ").append(workingDir.toAbsolutePath().normalize()).append('\n');
        if (result.existingInstance != null && result.existingInstance.pid > 0) {
            sb.append("  Active PID : ").append(result.existingInstance.pid);
            if (Boolean.TRUE.equals(result.existingInstance.processAlive)) {
                sb.append(" (running)");
            }
            if (result.existingInstance.startedAt != null && !result.existingInstance.startedAt.isEmpty()) {
                sb.append(", started ").append(result.existingInstance.startedAt);
            }
            sb.append('\n');
        }
        sb.append("  Lock file  : ").append(result.lockFile).append('\n');
        long lockHolderPid = result.existingInstance != null ? result.existingInstance.pid : -1L;
        String runningSummary = formatRunningAutoPlugProcesses(lockHolderPid);
        if (!runningSummary.isEmpty()) {
            sb.append('\n').append(runningSummary);
        }
        sb.append("\nHow to fix:\n");
        sb.append("  - Switch to the already open AutoPlug-Client window, OR close it first\n");
        sb.append("    using '.stop both' before starting AutoPlug again.\n");
        sb.append("  - To run a second server on this machine, place it in a separate folder.\n");
        sb.append("  - Advanced override: pass ").append(ALLOW_MULTIPLE_FLAG).append('\n');
        sb.append("========================================================================\n");
        return sb.toString();
    }

    /**
     * Discovers all currently running OS processes with {@code "autoplug"} in their executable name or
     * start command line.
     * <p>
     * Fast two-phase approach:
     * <ol>
     *   <li>Scan {@link ProcessHandle#allProcesses()} (~2ms) to collect command lines directly on Linux/macOS
     *       and shortlist only {@code java}/{@code javaw}/AutoPlug candidate PIDs when {@code commandLine()} is
     *       unavailable (OpenJDK on Windows always returns empty {@code commandLine()}).</li>
     *   <li>Query OSHI's native {@code OperatingSystem.getProcess(pid)} ONLY for those few candidate PIDs
     *       (instead of all 300+ OS processes), keeping execution under ~50ms on Windows 11 with zero {@code wmic}.</li>
     * </ol>
     */
    public static List<RunningProcessInfo> findRunningAutoPlugProcesses() {
        List<RunningProcessInfo> matches = new ArrayList<>();
        long myPid = currentPid();
        List<Integer> candidatePidsNeedingCmdLine = new ArrayList<>();

        try (Stream<ProcessHandle> stream = ProcessHandle.allProcesses()) {
            List<ProcessHandle> all = stream.collect(Collectors.toList());
            for (ProcessHandle ph : all) {
                try {
                    ProcessHandle.Info info = ph.info();
                    String execPath = info.command().orElse("");
                    String baseName = extractProcessBaseName(execPath);
                    String lowerName = baseName.toLowerCase(Locale.ROOT);
                    String cmdLine = info.commandLine().orElse("");
                    if (cmdLine.isEmpty()) {
                        Optional<String[]> argsOpt = info.arguments();
                        if (argsOpt.isPresent() && argsOpt.get().length > 0) {
                            String joinedArgs = String.join(" ", argsOpt.get());
                            cmdLine = execPath.isEmpty() ? joinedArgs : (execPath + " " + joinedArgs);
                        }
                    }

                    long pid = ph.pid();
                    if (!cmdLine.isEmpty()) {
                        if (lowerName.contains("autoplug") || cmdLine.toLowerCase(Locale.ROOT).contains("autoplug")) {
                            String startedAt = info.startInstant().map(Instant::toString).orElse(null);
                            matches.add(new RunningProcessInfo(
                                    pid,
                                    baseName.isEmpty() ? "unknown" : baseName,
                                    cmdLine,
                                    null,
                                    startedAt,
                                    pid == myPid
                            ));
                        }
                    } else if (isAutoPlugCandidateExecutable(lowerName) && pid > 0 && pid <= Integer.MAX_VALUE) {
                        // Windows OpenJDK leaves commandLine() empty -> inspect only Java/AutoPlug PIDs via OSHI
                        candidatePidsNeedingCmdLine.add((int) pid);
                    }
                } catch (Throwable ignored) {
                    // Individual inaccessible OS processes are skipped cleanly
                }
            }
        } catch (Throwable ignored) {
        }

        if (!candidatePidsNeedingCmdLine.isEmpty()) {
            try {
                oshi.SystemInfo si = cachedSystemInfo;
                if (si == null) {
                    si = new oshi.SystemInfo();
                    cachedSystemInfo = si;
                }
                oshi.software.os.OperatingSystem os = si.getOperatingSystem();
                List<oshi.software.os.OSProcess> inspected = os.getProcesses(candidatePidsNeedingCmdLine);
                if (inspected != null) {
                    for (oshi.software.os.OSProcess p : inspected) {
                        if (p == null) continue;
                        try {
                            String name = p.getName() != null ? p.getName() : "";
                            String cmdLine = p.getCommandLine() != null ? p.getCommandLine().trim() : "";
                            if (cmdLine.isEmpty()) {
                                List<String> args = p.getArguments();
                                if (args != null && !args.isEmpty()) {
                                    cmdLine = String.join(" ", args);
                                } else if (p.getPath() != null && !p.getPath().isEmpty()) {
                                    cmdLine = p.getPath();
                                }
                            }
                            if (name.toLowerCase(Locale.ROOT).contains("autoplug")
                                    || cmdLine.toLowerCase(Locale.ROOT).contains("autoplug")) {
                                long pid = p.getProcessID();
                                String cwd = p.getCurrentWorkingDirectory();
                                if (cwd != null && cwd.trim().isEmpty()) cwd = null;
                                String startedAt = p.getStartTime() > 0L
                                        ? Instant.ofEpochMilli(p.getStartTime()).toString()
                                        : null;
                                matches.add(new RunningProcessInfo(
                                        pid,
                                        name.isEmpty() ? "unknown" : name,
                                        cmdLine.isEmpty() ? name : cmdLine,
                                        cwd,
                                        startedAt,
                                        pid == myPid
                                ));
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        matches.sort(Comparator.comparingLong(p -> p.pid));
        return matches;
    }

    private static boolean isAutoPlugCandidateExecutable(String lowerBaseName) {
        if (lowerBaseName == null || lowerBaseName.isEmpty()) return false;
        return lowerBaseName.contains("autoplug")
                || lowerBaseName.equals("java")
                || lowerBaseName.equals("java.exe")
                || lowerBaseName.equals("javaw")
                || lowerBaseName.equals("javaw.exe");
    }

    public static String formatRunningAutoPlugProcesses() {
        return formatRunningAutoPlugProcesses(-1L);
    }

    public static String formatRunningAutoPlugProcesses(long lockHolderPid) {
        List<RunningProcessInfo> processes = findRunningAutoPlugProcesses();
        if (processes.isEmpty()) return "";

        StringBuilder sb = new StringBuilder();
        sb.append("Running processes (").append(processes.size())
                .append(") with \"autoplug\" in name or start command:\n");
        int shown = Math.min(processes.size(), 20);
        for (int i = 0; i < shown; i++) {
            RunningProcessInfo p = processes.get(i);
            sb.append("  - ").append(p.name)
                    .append(" | pid: ").append(p.pid);
            if (lockHolderPid > 0 && p.pid == lockHolderPid) {
                sb.append(" [lock holder]");
            }
            if (p.currentProcess) {
                sb.append(" [this process]");
            }
            if (p.workingDir != null && !p.workingDir.isEmpty()) {
                sb.append(" | dir: ").append(p.workingDir);
            }
            if (p.startedAt != null && !p.startedAt.isEmpty()) {
                sb.append(" | started: ").append(p.startedAt);
            }
            sb.append(" | command: ").append(truncateForDisplay(p.command, 260)).append('\n');
        }
        if (processes.size() > shown) {
            sb.append("  ... and ").append(processes.size() - shown).append(" more.\n");
        }
        sb.append("Make sure each of these processes has its own, unique server-key.\n");
        return sb.toString();
    }

    private static String extractProcessBaseName(String execPath) {
        if (execPath == null || execPath.isEmpty()) return "";
        int slash = Math.max(execPath.lastIndexOf('/'), execPath.lastIndexOf('\\'));
        return slash >= 0 && slash + 1 < execPath.length() ? execPath.substring(slash + 1) : execPath;
    }

    private static String truncateForDisplay(String text, int maxLen) {
        if (text == null) return "";
        if (text.length() <= maxLen) return text;
        return text.substring(0, maxLen - 3) + "...";
    }

    /**
     * Records blocked duplicate launches into a dedicated log file without touching
     * the active instance's {@code latest.log} or {@code console-mirror.log}.
     */
    public static void appendDuplicateLaunchLog(Path workingDir, AcquireResult result) {
        try {
            Path dupLog = workingDir.toAbsolutePath().normalize().resolve(DUPLICATE_LOG_RELATIVE_PATH);
            Path parent = dupLog.getParent();
            if (parent != null) Files.createDirectories(parent);
            long attemptedPid = currentPid();
            String existingPid = (result.existingInstance != null && result.existingInstance.pid > 0)
                    ? Long.toString(result.existingInstance.pid)
                    : "unknown";
            String line = "[" + Instant.now() + "] Blocked duplicate AutoPlug-Client launch (attempted PID="
                    + attemptedPid + ") because instance PID=" + existingPid
                    + " already holds " + result.lockFile;
            try (PrintWriter pw = new PrintWriter(new OutputStreamWriter(
                    Files.newOutputStream(dupLog, StandardOpenOption.CREATE, StandardOpenOption.APPEND),
                    StandardCharsets.UTF_8))) {
                pw.println(line);
            }
        } catch (Exception ignored) {
            // Never fail abort path if logging is unavailable
        }
    }

    /**
     * Detects whether this process was launched by double-clicking a script (e.g. {@code start.bat}/{@code start.cmd})
     * from Windows Explorer, where exiting immediately would close the console window before the user can read the error.
     */
    public static boolean isWindowsExplorerLaunched() {
        String os = System.getProperty("os.name", "");
        if (!os.toLowerCase(Locale.ROOT).contains("win")) return false;
        if (System.console() == null) return false;
        try {
            Optional<ProcessHandle> cur = ProcessHandle.current().parent();
            for (int depth = 0; depth < 3 && cur.isPresent(); depth++) {
                Optional<String> cmd = cur.get().info().command();
                if (cmd.isPresent()) {
                    String lower = cmd.get().toLowerCase(Locale.ROOT);
                    if (lower.endsWith("\\explorer.exe") || lower.equals("explorer.exe")) {
                        return true;
                    }
                }
                cur = cur.get().parent();
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    public static void pauseBrieflyIfExplorerLaunched() {
        if (!isWindowsExplorerLaunched()) return;
        System.err.println("Closing this duplicate window in 10 seconds (or press Ctrl+C / close window)...");
        try {
            Thread.sleep(10_000L);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    public static long currentPid() {
        try {
            return ProcessHandle.current().pid();
        } catch (Throwable ignored) {
            return -1L;
        }
    }

    public long getPid() {
        return pid;
    }

    public String getStartedAt() {
        return startedAt;
    }

    public Path getLockFile() {
        return lockFile;
    }

    public Path getWorkingDir() {
        return workingDir;
    }

    public boolean isHeld() {
        return !released && fileLock != null && fileLock.isValid();
    }

    @Override
    public synchronized void close() {
        if (released) return;
        released = true;
        // Remove readable metadata BEFORE releasing the lock (never delete lockFile itself to avoid Unix inode lock races)
        try {
            Files.deleteIfExists(infoFile);
        } catch (Exception ignored) {}
        try {
            if (fileLock != null && fileLock.isValid()) {
                fileLock.release();
            }
        } catch (Exception ignored) {}
        closeQuietly(channel);
        fileLock = null;
        channel = null;
    }

    private static void closeQuietly(@Nullable FileChannel ch) {
        if (ch != null) {
            try {
                ch.close();
            } catch (Exception ignored) {}
        }
    }
}
