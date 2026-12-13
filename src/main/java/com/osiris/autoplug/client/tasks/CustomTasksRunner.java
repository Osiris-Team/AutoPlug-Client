/*
 * Copyright (c) 2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.tasks;

import com.osiris.autoplug.client.configs.CustomTasksConfig;
import com.osiris.autoplug.client.utils.GD;
import com.osiris.dyml.YamlSection;
import com.osiris.jlib.logger.AL;
import org.apache.commons.lang.SystemUtils;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Executes user-defined Pre and Post custom tasks/scripts for AutoPlug lifecycle hooks (issue #199).
 */
public final class CustomTasksRunner {

    public enum Hook {
        PRE_AP_STARTUP,
        POST_AP_STARTUP,
        PRE_SERVER_START,
        POST_SERVER_START,
        PRE_AP_SHUTDOWN,
        POST_AP_SHUTDOWN
    }

    private CustomTasksRunner() {
    }

    public static void runHook(Hook hook) {
        try {
            CustomTasksConfig config = new CustomTasksConfig();
            if (!config.enable.asBoolean()) return;
            YamlSection section = sectionFor(config, hook);
            if (section == null) return;
            List<String> commands = section.asStringList();
            if (commands == null || commands.isEmpty()) return;
            int timeoutSeconds = config.timeout_seconds.asInt();
            runCommands(hook.name(), commands, GD.WORKING_DIR, timeoutSeconds);
        } catch (Exception e) {
            AL.warn("Failed executing custom task hook " + hook + ": " + e.getMessage(), e);
        }
    }

    public static int runCommands(String hookName, List<String> entries, File workingDir, int timeoutSeconds) {
        int executed = 0;
        if (entries == null || entries.isEmpty()) return 0;
        for (String raw : entries) {
            if (raw == null || raw.trim().isEmpty()) continue;
            String entry = raw.trim();
            try {
                if (isScriptPath(entry)) {
                    File scriptFile = resolveFile(entry, workingDir);
                    if (!scriptFile.isFile()) {
                        AL.info("[" + hookName + "] Skipping missing custom task script: " + entry);
                        continue;
                    }
                }
                List<String> cmd = buildShellCommand(entry, SystemUtils.IS_OS_WINDOWS);
                AL.info("[" + hookName + "] Executing custom task: " + entry);
                ProcessBuilder pb = new ProcessBuilder(cmd);
                if (workingDir != null && workingDir.isDirectory()) pb.directory(workingDir);
                pb.redirectErrorStream(true);
                Process p = pb.start();
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        AL.info("[" + hookName + "] " + line);
                    }
                }
                boolean finished;
                if (timeoutSeconds > 0) {
                    finished = p.waitFor(timeoutSeconds, TimeUnit.SECONDS);
                    if (!finished) {
                        p.destroyForcibly();
                        AL.warn("[" + hookName + "] Custom task timed out after " + timeoutSeconds + "s: " + entry);
                        continue;
                    }
                } else {
                    p.waitFor();
                }
                int exit = p.exitValue();
                if (exit != 0) {
                    AL.warn("[" + hookName + "] Custom task exited with code " + exit + ": " + entry);
                }
                executed++;
            } catch (Exception e) {
                AL.warn("[" + hookName + "] Error running custom task '" + entry + "': " + e.getMessage(), e);
            }
        }
        return executed;
    }

    public static boolean isScriptPath(String entry) {
        if (entry.contains(" ")) return false;
        String lower = entry.toLowerCase(Locale.ROOT);
        return lower.endsWith(".sh") || lower.endsWith(".bat") || lower.endsWith(".cmd") || lower.endsWith(".ps1");
    }

    public static List<String> buildShellCommand(String command, boolean isWindows) {
        List<String> cmd = new ArrayList<>();
        if (isWindows) {
            cmd.add("cmd.exe");
            cmd.add("/c");
            cmd.add(command);
        } else {
            cmd.add("/bin/sh");
            cmd.add("-c");
            cmd.add(command);
        }
        return cmd;
    }

    private static File resolveFile(String path, File workingDir) {
        File f = new File(path);
        if (f.isAbsolute() || workingDir == null) return f;
        return new File(workingDir, path);
    }

    private static YamlSection sectionFor(CustomTasksConfig config, Hook hook) {
        switch (hook) {
            case PRE_AP_STARTUP: return config.pre_ap_startup;
            case POST_AP_STARTUP: return config.post_ap_startup;
            case PRE_SERVER_START: return config.pre_server_start;
            case POST_SERVER_START: return config.post_server_start;
            case PRE_AP_SHUTDOWN: return config.pre_ap_shutdown;
            case POST_AP_SHUTDOWN: return config.post_ap_shutdown;
            default: return null;
        }
    }
}
