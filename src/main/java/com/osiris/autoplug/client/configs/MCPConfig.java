/*
 * Copyright (c) 2021-2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.configs;

import com.osiris.autoplug.client.tasks.MCPManager;
import com.osiris.dyml.Yaml;
import com.osiris.dyml.YamlSection;
import com.osiris.dyml.exceptions.DuplicateKeyException;
import com.osiris.dyml.exceptions.IllegalKeyException;
import com.osiris.dyml.exceptions.IllegalListException;
import com.osiris.dyml.exceptions.NotLoadedException;
import com.osiris.dyml.exceptions.YamlReaderException;
import com.osiris.dyml.exceptions.YamlWriterException;
import com.osiris.jlib.logger.AL;

import java.io.IOException;
import java.util.Locale;

public class MCPConfig extends MyYaml {

    public YamlSection enabled;
    public YamlSection transport;
    public YamlSection host;
    public YamlSection port;
    public YamlSection endpoint_path;
    public YamlSection auth_token;
    public YamlSection allow_mutating_commands;
    public YamlSection max_commands_per_minute;

    public MCPConfig() throws IOException, DuplicateKeyException, YamlReaderException, IllegalListException, NotLoadedException, IllegalKeyException, YamlWriterException {
        super(System.getProperty("user.dir") + "/autoplug/mcp.yml");

        addSingletonConfigFileEventListener(e -> {
            try {
                MCPManager.stop();
                MCPManager.start(false);
            } catch (Exception ex) {
                AL.warn("Failed to reload MCPManager!", ex);
            }
        });

        lockFile();
        load();
        String name = getFileNameWithoutExt();
        put(name).setComments(
                autoPlugBanner("MCP-Config"),
                "Thank you for using AutoPlug!",
                "You can find detailed installation instructions here: https://autoplug.one/installer",
                "If there are any questions or you just want to chat, join our Discord: https://discord.gg/GGNmtCC",
                " ",
                "#######################################################################################################################",
                "Disabled by default. Enable only if you want local/remote AI agents (Claude, Cursor, Antigravity, etc.) to inspect or control this AutoPlug instance via Model Context Protocol (JSON-RPC 2.0).");

        enabled = put(name, "enabled").setDefValues("false")
                .setComments(
                        "Enables the built-in MCP (Model Context Protocol) server on AutoPlug-Client startup.",
                        "Disabled (false) by default for security. You can also control it at runtime via '.mcp start', '.mcp stop', '.mcp restart', '.mcp pause', and '.mcp resume'.");

        transport = put(name, "transport").setDefValues("http")
                .setComments(
                        "Transport mode used by the MCP server.",
                        "Available options: 'http', 'stdio'.",
                        "http: Exposes a local Streamable HTTP JSON-RPC 2.0 endpoint (recommended while AutoPlug-Client runs interactively).",
                        "stdio: Reads/writes JSON-RPC 2.0 on standard input/output (only for dedicated headless subprocess launches).");

        host = put(name, "host").setDefValues("127.0.0.1")
                .setComments(
                        "Bind host/IP for HTTP transport (default: 127.0.0.1 loopback only).",
                        "SECURITY: Binding to a non-loopback address (e.g. 0.0.0.0) is refused unless 'auth-token' is set below.");

        port = put(name, "port").setDefValues("35556")
                .setComments(
                        "TCP port the HTTP MCP server listens on (default: 35556).",
                        "Example MCP client config URL: http://127.0.0.1:35556/mcp");

        endpoint_path = put(name, "endpoint-path").setDefValues("/mcp")
                .setComments(
                        "HTTP path accepting JSON-RPC 2.0 POST requests (default: /mcp).");

        auth_token = put(name, "auth-token").setDefValues("")
                .setComments(
                        "Optional Bearer token required in the 'Authorization: Bearer <token>' header.",
                        "Leave empty to allow unauthenticated loopback-only access (127.0.0.1).",
                        "REQUIRED if 'host' is set to a non-loopback address (server refuses to start without it).",
                        "WARNING: Stored in plain text in this file; restrict filesystem permissions accordingly.");

        allow_mutating_commands = put(name, "allow-mutating-commands").setDefValues("false")
                .setComments(
                        "When false (default), AI agents can only read status and run safe read-only commands (list, tps, status, .status, .check).",
                        "Set to true only if you explicitly want AI agents to execute mutating server commands (destructive shell/op/ban-ip commands remain blocked).");

        max_commands_per_minute = put(name, "max-commands-per-minute").setDefValues("20")
                .setComments(
                        "Maximum number of MCP tool command executions allowed per 60-second sliding window (1-600, default: 20).");

        validateValues();
        save();
        unlockFile();
    }

    @Override
    public Yaml validateValues() {
        String tr = transport != null ? transport.asString() : null;
        if (tr == null) {
            if (transport != null) transport.setValues("http");
        } else {
            String lower = tr.trim().toLowerCase(Locale.ROOT);
            if (!"http".equals(lower) && !"stdio".equals(lower)) {
                transport.setValues("http");
            }
        }

        if (host != null) {
            String h = host.asString();
            if (h == null || h.trim().isEmpty()) {
                host.setValues("127.0.0.1");
            }
        }

        if (port != null) {
            try {
                int p = port.asInt();
                if (p < 0 || p > 65535) {
                    port.setValues("35556");
                }
            } catch (Exception ignored) {
                port.setValues("35556");
            }
        }

        if (endpoint_path != null) {
            String ep = endpoint_path.asString();
            if (ep == null || ep.trim().isEmpty()) {
                endpoint_path.setValues("/mcp");
            } else if (!ep.trim().startsWith("/")) {
                endpoint_path.setValues("/" + ep.trim());
            }
        }

        if (max_commands_per_minute != null) {
            try {
                int rate = max_commands_per_minute.asInt();
                if (rate < 1) max_commands_per_minute.setValues("1");
                else if (rate > 600) max_commands_per_minute.setValues("600");
            } catch (Exception ignored) {
                max_commands_per_minute.setValues("20");
            }
        }
        return this;
    }
}
