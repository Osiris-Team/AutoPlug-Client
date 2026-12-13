/*
 * Copyright (c) 2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.tasks.scheduler;

import com.osiris.autoplug.client.Main;
import com.osiris.autoplug.client.Server;
import com.osiris.autoplug.client.configs.WebConfig;
import com.osiris.autoplug.client.utils.GD;
import com.osiris.autoplug.client.utils.MineStat;
import com.osiris.jlib.logger.AL;

import java.io.File;
import java.io.FileInputStream;
import java.util.Locale;
import java.util.Properties;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;

/**
 * Checks whether online players should cause a scheduled restart to be skipped or delayed (issue #137).
 */
public final class RestartPlayerGuard {
    public static final String MODE_RESTART = "RESTART";
    public static final String MODE_SKIP = "SKIP";
    public static final String MODE_DELAY = "DELAY";

    private RestartPlayerGuard() {
    }

    /**
     * Returns true if the scheduled restart should proceed now (either immediately or after delaying until empty).
     * Returns false if the restart should be skipped or aborted because the server stopped while waiting.
     */
    public static boolean awaitOrAllowRestart(String mode, int checkIntervalSeconds) throws InterruptedException {
        return awaitOrAllowRestart(mode, checkIntervalSeconds, RestartPlayerGuard::queryCurrentPlayers, Server::isRunning,
                millis -> Thread.sleep(millis));
    }

    @FunctionalInterface
    public interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    public static boolean awaitOrAllowRestart(String mode, int checkIntervalSeconds,
                                              IntSupplier playerCountSupplier,
                                              BooleanSupplier serverRunningSupplier,
                                              Sleeper sleeper) throws InterruptedException {
        String normalized = normalizeMode(mode);
        if (MODE_RESTART.equals(normalized)) {
            return true;
        }
        int players = playerCountSupplier.getAsInt();
        if (players <= 0) {
            return true;
        }
        if (MODE_SKIP.equals(normalized)) {
            AL.info("Skipping scheduled restart because " + players + " player(s) are currently online.");
            return false;
        }
        // MODE_DELAY
        long intervalMs = Math.max(1, checkIntervalSeconds) * 1000L;
        AL.info("Delaying scheduled restart because " + players + " player(s) are online. Rechecking every "
                + Math.max(1, checkIntervalSeconds) + "s until server is empty...");
        while (true) {
            sleeper.sleep(intervalMs);
            if (!serverRunningSupplier.getAsBoolean()) {
                AL.info("Server stopped while waiting to restart; aborting delayed restart.");
                return false;
            }
            players = playerCountSupplier.getAsInt();
            if (players <= 0) {
                AL.info("All players have left the server. Proceeding with delayed restart now.");
                return true;
            }
        }
    }

    public static String normalizeMode(String mode) {
        if (mode == null) return MODE_RESTART;
        String upper = mode.trim().toUpperCase(Locale.ROOT);
        if (MODE_SKIP.equals(upper) || MODE_DELAY.equals(upper)) return upper;
        return MODE_RESTART;
    }

    /**
     * Queries the current online player count using an active ConSendPublicDetails connection or direct MineStat ping.
     * Returns -1 if player count could not be determined (treated as 0 so restarts aren't stuck forever on unreachable ping).
     */
    public static int queryCurrentPlayers() {
        try {
            if (Main.CON != null && Main.CON.CON_PUBLIC_DETAILS != null && Main.CON.CON_PUBLIC_DETAILS.isConnected()) {
                return Math.max(0, Main.CON.CON_PUBLIC_DETAILS.currentPlayers);
            }
        } catch (Exception ignored) {
        }
        try {
            String host = "127.0.0.1";
            int port = 25565;
            try {
                WebConfig webConfig = new WebConfig();
                if (webConfig.send_server_status_ip.asString() != null && !webConfig.send_server_status_ip.asString().isEmpty()) {
                    host = webConfig.send_server_status_ip.asString();
                }
                if (webConfig.send_server_status_port.asString() != null && !webConfig.send_server_status_port.asString().isEmpty()) {
                    port = webConfig.send_server_status_port.asInt();
                } else {
                    port = readServerPropertiesPort(port);
                }
            } catch (Exception e) {
                port = readServerPropertiesPort(port);
            }
            MineStat stat = new MineStat(host, port);
            if (stat.isServerUp()) {
                return Math.max(0, stat.getCurrentPlayers());
            }
        } catch (Exception e) {
            AL.debug(RestartPlayerGuard.class, "Failed to query online player count: " + e.getMessage());
        }
        return -1;
    }

    private static int readServerPropertiesPort(int fallback) {
        File propsFile = new File(GD.WORKING_DIR, "server.properties");
        if (!propsFile.isFile()) return fallback;
        try (FileInputStream in = new FileInputStream(propsFile)) {
            Properties props = new Properties();
            props.load(in);
            String p = props.getProperty("server-port");
            if (p != null && !p.trim().isEmpty()) return Integer.parseInt(p.trim());
        } catch (Exception ignored) {
        }
        return fallback;
    }
}
