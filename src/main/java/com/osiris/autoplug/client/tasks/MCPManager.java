/*
 * Copyright (c) 2021-2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.tasks;

import com.osiris.autoplug.client.configs.MCPConfig;
import com.osiris.autoplug.client.mcp.AutoPlugClientMcpBridge;
import com.osiris.jlib.logger.AL;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * Manages the lifecycle of the optional AutoPlug-Client MCP server, mirroring {@link SSHManager}:
 * never runs unless explicitly enabled in {@code ./autoplug/mcp.yml} ({@code mcp.enabled: true})
 * or started explicitly by the operator via {@code .mcp start}.
 */
public class MCPManager {

    public static synchronized boolean start(boolean force) {
        return start(force, null);
    }

    public static synchronized boolean start(boolean force, @Nullable Boolean allowMutatingOverride) {
        if (isRunning()) {
            AL.info("MCP Server is already running! (" + getEndpointSummary() + ")");
            return true;
        }

        MCPConfig mcpConfig;
        try {
            mcpConfig = new MCPConfig();
        } catch (Exception e) {
            AL.warn("Failed to load MCPConfig (./autoplug/mcp.yml).", e);
            return false;
        }

        try {
            if (!mcpConfig.enabled.asBoolean() && !force) {
                return false;
            }

            String transport = mcpConfig.transport.asString();
            String mode = (transport == null || transport.trim().isEmpty())
                    ? "http"
                    : transport.trim().toLowerCase(Locale.ROOT);
            boolean allowMutating = allowMutatingOverride != null
                    ? allowMutatingOverride.booleanValue()
                    : mcpConfig.allow_mutating_commands.asBoolean();
            int maxPerMin = mcpConfig.max_commands_per_minute.asInt();

            boolean started;
            if ("stdio".equals(mode)) {
                AutoPlugClientMcpBridge.getShared().setMaxCommandsPerMinute(maxPerMin);
                started = AutoPlugClientMcpBridge.startSharedServer(allowMutating);
                if (started) {
                    AL.info("MCP server started (transport=stdio, mode="
                            + (allowMutating ? "mutating" : "read-only")
                            + ", rateLimit=" + maxPerMin + "/min).");
                }
            } else {
                String host = mcpConfig.host.asString();
                if (host == null || host.trim().isEmpty()) host = "127.0.0.1";
                int port = mcpConfig.port.asInt();
                String endpointPath = mcpConfig.endpoint_path.asString();
                if (endpointPath == null || endpointPath.trim().isEmpty()) endpointPath = "/mcp";
                String authToken = mcpConfig.auth_token.asString();

                started = AutoPlugClientMcpBridge.startSharedHttpServer(
                        host.trim(), port, endpointPath.trim(), authToken, allowMutating, maxPerMin);
                if (started) {
                    boolean hasAuth = authToken != null && !authToken.trim().isEmpty();
                    AL.info("MCP server started at " + getEndpointSummary()
                            + " (mode=" + (allowMutating ? "mutating" : "read-only")
                            + ", auth=" + (hasAuth ? "bearer-token" : "loopback-only")
                            + ", rateLimit=" + maxPerMin + "/min).");
                }
            }
            return started;
        } catch (Exception e) {
            AL.warn("Failed to start MCP Server! Reason: " + e.getMessage(), e);
            stop(false);
            return false;
        }
    }

    public static boolean stop() {
        return stop(false);
    }

    public static synchronized boolean stop(boolean printInfo) {
        if (!isRunning()) {
            if (printInfo) AL.info("MCP Server is not running!");
            return true;
        }
        try {
            AutoPlugClientMcpBridge.stopSharedServer();
            AL.info("MCP Server stopped.");
            return true;
        } catch (Exception e) {
            AL.warn("Failed to stop MCP Server!", e);
            return false;
        }
    }

    public static boolean isRunning() {
        return AutoPlugClientMcpBridge.isSharedServerRunning();
    }

    public static String getEndpointSummary() {
        return AutoPlugClientMcpBridge.getSharedEndpointSummary();
    }
}
