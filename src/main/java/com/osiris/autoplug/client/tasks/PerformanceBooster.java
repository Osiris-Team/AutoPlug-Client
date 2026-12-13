/*
 * Copyright (c) 2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.tasks;

import com.osiris.jlib.logger.AL;
import org.apache.commons.lang.SystemUtils;

import java.io.File;
import java.util.*;

/**
 * Before-startup performance booster that terminates unnecessary user-space processes
 * to free memory and CPU before starting the Minecraft server (issue #164).
 * Always protects AutoPlug itself, all of its ancestor processes, and system/root processes.
 */
public final class PerformanceBooster {

    public static final class ProcessDescriptor {
        public final long pid;
        public final String commandName;
        public final String user;

        public ProcessDescriptor(long pid, String commandName, String user) {
            this.pid = pid;
            this.commandName = commandName;
            this.user = user;
        }
    }

    private PerformanceBooster() {
    }

    /**
     * Evaluates whether a process should be killed according to include/exclude lists and system-process rules.
     */
    public static boolean shouldKill(ProcessDescriptor proc,
                                     Set<Long> protectedPids,
                                     boolean killNonSystemProcesses,
                                     Collection<String> includeList,
                                     Collection<String> excludeList,
                                     boolean isWindows) {
        if (proc == null || protectedPids.contains(proc.pid)) return false;
        String name = normalizeName(proc.commandName);
        if (name.isEmpty()) return false;

        // Always respect exclude list
        if (matchesAny(name, excludeList)) return false;

        // Explicit include list always matches (unless protected/excluded)
        if (matchesAny(name, includeList)) return true;

        // Optional kill-all-non-system mode: compare process user with root (Linux) / SYSTEM (Windows)
        if (killNonSystemProcesses) {
            return !isSystemUser(proc.user, isWindows);
        }
        return false;
    }

    public static boolean isSystemUser(String user, boolean isWindows) {
        if (user == null || user.trim().isEmpty()) return true; // Unknown user -> treat as protected system process
        String lower = user.trim().toLowerCase(Locale.ROOT);
        if (isWindows) {
            return lower.contains("system")
                    || lower.contains("local service")
                    || lower.contains("network service")
                    || lower.startsWith("nt authority\\");
        } else {
            return lower.equals("root") || lower.equals("systemd") || lower.equals("daemon") || lower.equals("nobody");
        }
    }

    /**
     * Collects the current process PID and all its ancestor PIDs so AutoPlug never kills itself or its shell/parent.
     */
    public static Set<Long> collectProtectedPids() {
        Set<Long> pids = new HashSet<>();
        ProcessHandle current = ProcessHandle.current();
        while (current != null) {
            pids.add(current.pid());
            current = current.parent().orElse(null);
        }
        return pids;
    }

    /**
     * Runs the performance booster against live OS processes using Java 9's {@link ProcessHandle}.
     */
    public static int execute(boolean killNonSystemProcesses, List<String> includeList, List<String> excludeList) {
        Set<Long> protectedPids = collectProtectedPids();
        boolean isWindows = SystemUtils.IS_OS_WINDOWS;
        int killed = 0;

        Iterator<ProcessHandle> it = ProcessHandle.allProcesses().iterator();
        while (it.hasNext()) {
            ProcessHandle handle = it.next();
            try {
                if (!handle.isAlive() || protectedPids.contains(handle.pid())) continue;
                ProcessHandle.Info info = handle.info();
                String cmd = info.command().orElse("");
                String user = info.user().orElse("");
                ProcessDescriptor desc = new ProcessDescriptor(handle.pid(), cmd, user);
                if (shouldKill(desc, protectedPids, killNonSystemProcesses, includeList, excludeList, isWindows)) {
                    if (handle.destroy()) {
                        killed++;
                        AL.info("Performance booster terminated process: " + normalizeName(cmd) + " (PID " + handle.pid() + ")");
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return killed;
    }

    public static String normalizeName(String rawCommand) {
        if (rawCommand == null || rawCommand.trim().isEmpty()) return "";
        String trimmed = rawCommand.trim();
        String base = new File(trimmed).getName();
        return base.toLowerCase(Locale.ROOT);
    }

    private static boolean matchesAny(String normalizedProcName, Collection<String> patterns) {
        if (patterns == null) return false;
        for (String p : patterns) {
            if (p == null || p.trim().isEmpty()) continue;
            String needle = p.trim().toLowerCase(Locale.ROOT);
            if (normalizedProcName.equals(needle)
                    || normalizedProcName.equals(needle + ".exe")
                    || normalizedProcName.contains(needle)) {
                return true;
            }
        }
        return false;
    }
}
