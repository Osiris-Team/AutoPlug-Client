/*
 * Copyright (c) 2021-2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.safety;

import com.osiris.autoplug.client.Server;
import com.osiris.autoplug.client.configs.SafetyConfig;
import com.osiris.autoplug.client.utils.GD;
import com.osiris.autoplug.client.utils.io.AsyncInputStream;
import com.osiris.jlib.logger.AL;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Runtime server stability safeguards:
 * <ul>
 *     <li><b>Safe World-Save Stop Guard:</b> sends {@code save-all flush} before shutdown and waits for log confirmation.</li>
 *     <li><b>Freeze / Deadlock Watchdog:</b> detects hung server processes (via watchdog hang logs or extended inactivity),
 *         captures a Java thread dump ({@code jcmd}/{@code jstack}) for diagnostics, and optionally restarts the server.</li>
 * </ul>
 * Both safeguards are disabled by default in {@code safety.yml}.
 */
public final class ServerWatchdog {

    private static final Pattern HANG_LOG_PATTERN = Pattern.compile(
            "(?i)(A single server tick took|The server has not responded for|Watchdog Thread|Current Thread: Server thread)");

    private static final AtomicLong lastServerLogMs = new AtomicLong(0L);
    private static final AtomicBoolean explicitHangDetected = new AtomicBoolean(false);
    private static final AtomicBoolean recoveryInProgress = new AtomicBoolean(false);

    private static volatile Thread watchdogThread;
    private static volatile boolean running = false;

    private ServerWatchdog() {
    }

    public static void markServerStarted() {
        lastServerLogMs.set(System.currentTimeMillis());
        explicitHangDetected.set(false);
    }

    public static void onServerConsoleLine(@Nullable String line) {
        lastServerLogMs.set(System.currentTimeMillis());
        if (line != null && isHangLogLine(line)) {
            explicitHangDetected.set(true);
        }
    }

    public static boolean isHangLogLine(@Nullable String line) {
        return line != null && HANG_LOG_PATTERN.matcher(line).find();
    }

    /**
     * Executes safe world-save verification prior to stopping the server when enabled in {@code safety.yml}.
     */
    public static boolean performSafeStopSaveIfEnabled(@Nullable AsyncInputStream serverOut,
                                                       @NotNull Consumer<String> commandSubmitter) {
        boolean enabled;
        String saveCmd;
        String confirmPattern;
        int waitSeconds;
        try {
            SafetyConfig cfg = new SafetyConfig();
            enabled = cfg.safe_stop_enable.asBoolean();
            saveCmd = cfg.safe_stop_save_command.asString();
            confirmPattern = cfg.safe_stop_confirm_pattern.asString();
            waitSeconds = cfg.safe_stop_wait_seconds.asInt();
        } catch (Exception ignored) {
            return false;
        }
        if (!enabled || saveCmd == null || saveCmd.trim().isEmpty()) return false;
        return performSafeStopSave(serverOut, commandSubmitter, saveCmd.trim(),
                confirmPattern != null ? confirmPattern.trim() : "Saved the game", waitSeconds);
    }

    public static boolean performSafeStopSave(@Nullable AsyncInputStream serverOut,
                                              @NotNull Consumer<String> commandSubmitter,
                                              @NotNull String saveCommand,
                                              @NotNull String confirmPattern,
                                              int waitSeconds) {
        CountDownLatch savedLatch = new CountDownLatch(1);
        Consumer<String> listener = null;
        if (serverOut != null && !confirmPattern.isEmpty()) {
            listener = line -> {
                if (line != null && line.contains(confirmPattern)) {
                    savedLatch.countDown();
                }
            };
            serverOut.listeners.add(listener);
        }
        try {
            AL.info("[SafeStop] Sending '" + saveCommand + "' and waiting up to " + waitSeconds + "s for '" + confirmPattern + "'...");
            commandSubmitter.accept(saveCommand);
            if (listener == null) return true;
            boolean confirmed = savedLatch.await(Math.max(1, waitSeconds), TimeUnit.SECONDS);
            if (confirmed) {
                AL.info("[SafeStop] World save confirmed.");
            } else {
                AL.warn("[SafeStop] Timed out after " + waitSeconds + "s waiting for save confirmation; proceeding with stop.");
            }
            return confirmed;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } finally {
            if (serverOut != null && listener != null) {
                serverOut.listeners.remove(listener);
            }
        }
    }

    public static synchronized void startIfEnabled() {
        stop();
        try {
            SafetyConfig cfg = new SafetyConfig();
            if (!cfg.watchdog_enable.asBoolean()) return;
            int intervalSec = Math.max(5, cfg.watchdog_check_interval_seconds.asInt());
            int maxSilentSec = Math.max(0, cfg.watchdog_max_silent_seconds.asInt());
            boolean captureDump = cfg.watchdog_capture_thread_dump.asBoolean();
            boolean autoRestart = cfg.watchdog_auto_restart.asBoolean();

            running = true;
            watchdogThread = new Thread(() -> {
                while (running) {
                    try {
                        Thread.sleep(intervalSec * 1000L);
                        if (!running) break;
                        if (!Server.isRunning()) {
                            explicitHangDetected.set(false);
                            continue;
                        }
                        boolean hangLog = explicitHangDetected.get();
                        long silentMs = lastServerLogMs.get() > 0 ? (System.currentTimeMillis() - lastServerLogMs.get()) : 0L;
                        boolean silentTimeout = maxSilentSec > 0 && lastServerLogMs.get() > 0
                                && silentMs >= (maxSilentSec * 1000L);

                        if ((hangLog || silentTimeout) && recoveryInProgress.compareAndSet(false, true)) {
                            try {
                                String reason = hangLog
                                        ? "Watchdog freeze log pattern detected"
                                        : ("Server silent for " + (silentMs / 1000L) + "s (threshold: " + maxSilentSec + "s)");
                                AL.warn("[Watchdog] Freeze detected: " + reason + "!");
                                explicitHangDetected.set(false);
                                if (captureDump) {
                                    Process proc = Server.getProcess();
                                    if (proc != null) {
                                        File dump = captureThreadDump(proc.pid(), new File(GD.WORKING_DIR, "autoplug/logs/thread-dumps"));
                                        if (dump != null) {
                                            AL.info("[Watchdog] Captured diagnostic thread dump: " + dump.getAbsolutePath());
                                        }
                                    }
                                }
                                if (autoRestart) {
                                    AL.warn("[Watchdog] Killing and restarting frozen server...");
                                    Server.executeAtomicRestart(true, null);
                                }
                            } finally {
                                recoveryInProgress.set(false);
                            }
                        }
                    } catch (InterruptedException ignored) {
                        break;
                    } catch (Exception e) {
                        AL.warn("[Watchdog] Check error: " + e.getMessage());
                    }
                }
            }, "AutoPlug-Watchdog");
            watchdogThread.setDaemon(true);
            watchdogThread.start();
            AL.info("[Watchdog] Started freeze/deadlock watchdog (interval=" + intervalSec + "s, maxSilent=" + maxSilentSec + "s).");
        } catch (Exception e) {
            AL.warn("[Watchdog] Failed to start watchdog: " + e.getMessage());
        }
    }

    public static synchronized void stop() {
        running = false;
        Thread t = watchdogThread;
        watchdogThread = null;
        if (t != null) t.interrupt();
    }

    public static void reloadFromConfig() {
        startIfEnabled();
    }

    public static boolean isRunning() {
        return running && watchdogThread != null && watchdogThread.isAlive();
    }

    /**
     * Captures a Java thread dump for {@code pid} using {@code jcmd <pid> Thread.print} (falling back to {@code jstack}).
     */
    @Nullable
    public static File captureThreadDump(long pid, @NotNull File outputDir) {
        if (pid <= 0) return null;
        if (!outputDir.exists()) outputDir.mkdirs();
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date());
        File outFile = new File(outputDir, "thread-dump-pid" + pid + "-" + stamp + ".txt");

        String javaHome = System.getProperty("java.home");
        String[][] attempts = new String[][]{
                {resolveJdkTool(javaHome, "jcmd"), String.valueOf(pid), "Thread.print"},
                {resolveJdkTool(javaHome, "jstack"), String.valueOf(pid)},
                {"jcmd", String.valueOf(pid), "Thread.print"},
                {"jstack", String.valueOf(pid)}
        };

        for (String[] cmd : attempts) {
            if (cmd[0] == null || cmd[0].isEmpty()) continue;
            try {
                Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
                StringBuilder sb = new StringBuilder();
                try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        sb.append(line).append('\n');
                    }
                }
                boolean finished = p.waitFor(10, TimeUnit.SECONDS);
                if (finished && p.exitValue() == 0 && sb.length() > 32) {
                    Files.write(outFile.toPath(), sb.toString().getBytes(StandardCharsets.UTF_8));
                    return outFile;
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    @Nullable
    private static String resolveJdkTool(@Nullable String javaHome, @NotNull String toolName) {
        if (javaHome == null || javaHome.isEmpty()) return null;
        boolean win = System.getProperty("os.name", "").toLowerCase().contains("win");
        String exe = win ? toolName + ".exe" : toolName;
        File direct = new File(new File(javaHome, "bin"), exe);
        if (direct.isFile()) return direct.getAbsolutePath();
        File parentBin = new File(new File(new File(javaHome).getParentFile(), "bin"), exe);
        if (parentBin.isFile()) return parentBin.getAbsolutePath();
        return null;
    }
}
