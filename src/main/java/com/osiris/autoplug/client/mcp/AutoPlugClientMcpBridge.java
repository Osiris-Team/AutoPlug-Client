/*
 * Copyright Osiris Team
 * All rights reserved.
 *
 * This software is copyrighted work licensed under the terms of the
 * AutoPlug License.  Please consult the file "LICENSE" for details.
 */

package com.osiris.autoplug.client.mcp;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Safety-hardened bridge connecting {@link AutoPlugMCPServer} to live AutoPlug-Client
 * server status and command execution. Adds sliding-window rate limiting, an instant
 * emergency pause kill-switch, and a bounded audit ring buffer (Java 8 compatible).
 */
public class AutoPlugClientMcpBridge implements AutoPlugMCPServer.ToolHandler {

    public static final int DEFAULT_MAX_COMMANDS_PER_MINUTE = 20;
    public static final int DEFAULT_MAX_AUDIT_EVENTS = 100;
    private static final long WINDOW_MS = 60_000L;

    public interface StatusSupplier {
        String readStatus() throws Exception;
    }

    public interface CommandExecutor {
        String execute(String command) throws Exception;
    }

    public interface Clock {
        long nowMs();
    }

    public static final class AuditEvent {
        private final long timestampMs;
        private final String command;
        private final String decision;
        private final String detail;

        public AuditEvent(long timestampMs, String command, String decision, String detail) {
            this.timestampMs = timestampMs;
            this.command = command;
            this.decision = decision;
            this.detail = detail;
        }

        public long getTimestampMs() { return timestampMs; }
        public String getCommand() { return command; }
        public String getDecision() { return decision; }
        public String getDetail() { return detail; }

        @Override
        public String toString() {
            return "[" + decision + "] " + command + (detail.isEmpty() ? "" : " (" + detail + ")");
        }
    }

    private final StatusSupplier statusSupplier;
    private final CommandExecutor commandExecutor;
    private final Clock clock;
    private volatile int maxCommandsPerMinute;
    private final int maxAuditEvents;

    private final AtomicBoolean paused = new AtomicBoolean(false);
    private final Object lock = new Object();
    private final Deque<Long> commandTimestamps = new ArrayDeque<Long>();
    private final Deque<AuditEvent> auditEvents = new ArrayDeque<AuditEvent>();

    public AutoPlugClientMcpBridge(StatusSupplier statusSupplier, CommandExecutor commandExecutor) {
        this(statusSupplier, commandExecutor, new Clock() {
            @Override
            public long nowMs() {
                return System.currentTimeMillis();
            }
        }, DEFAULT_MAX_COMMANDS_PER_MINUTE, DEFAULT_MAX_AUDIT_EVENTS);
    }

    public AutoPlugClientMcpBridge(StatusSupplier statusSupplier,
                                   CommandExecutor commandExecutor,
                                   Clock clock,
                                   int maxCommandsPerMinute,
                                   int maxAuditEvents) {
        this.statusSupplier = Objects.requireNonNull(statusSupplier, "statusSupplier");
        this.commandExecutor = Objects.requireNonNull(commandExecutor, "commandExecutor");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.maxCommandsPerMinute = Math.max(1, maxCommandsPerMinute);
        this.maxAuditEvents = Math.max(10, maxAuditEvents);
    }

    public void setPaused(boolean pausedState) {
        paused.set(pausedState);
        recordAudit("<control>", pausedState ? "PAUSED" : "RESUMED",
                pausedState ? "AI agent commands halted by operator." : "AI agent commands re-enabled.");
    }

    public boolean isPaused() {
        return paused.get();
    }

    public void setMaxCommandsPerMinute(int maxCommandsPerMinute) {
        this.maxCommandsPerMinute = Math.max(1, maxCommandsPerMinute);
    }

    public int getMaxCommandsPerMinute() {
        return maxCommandsPerMinute;
    }

    public List<AuditEvent> getRecentAuditEvents() {
        synchronized (lock) {
            return Collections.unmodifiableList(new ArrayList<AuditEvent>(auditEvents));
        }
    }

    @Override
    public String getStatus() {
        try {
            String raw = statusSupplier.readStatus();
            String state = paused.get() ? " | mcp=PAUSED" : " | mcp=ACTIVE";
            return (raw != null && !raw.trim().isEmpty() ? raw.trim() : "status=unknown") + state;
        } catch (Exception ex) {
            recordAudit("server_status", "ERROR", safeMessage(ex));
            return "status=error (" + safeMessage(ex) + ")";
        }
    }

    @Override
    public String executeCommand(String command, boolean allowMutating) {
        String cleanCmd = command == null ? "" : command.trim();
        if (cleanCmd.isEmpty()) {
            recordAudit("", "DENIED_INVALID", "Empty command");
            throw new IllegalArgumentException("Command cannot be empty.");
        }
        if (paused.get()) {
            recordAudit(cleanCmd, "DENIED_PAUSED", "MCP bridge is paused by operator");
            throw new UnsupportedOperationException("MCP bridge is currently paused by the operator.");
        }
        if (!AutoPlugMCPServer.isCommandAllowed(cleanCmd, allowMutating)) {
            recordAudit(cleanCmd, "DENIED_POLICY", "Blocked by MCP command policy");
            throw new UnsupportedOperationException("Command denied by MCP security policy.");
        }
        if (!acquireRateSlot()) {
            recordAudit(cleanCmd, "DENIED_RATE_LIMIT", "Exceeded " + maxCommandsPerMinute + " cmds/min");
            throw new UnsupportedOperationException("Rate limit exceeded (" + maxCommandsPerMinute + " commands/minute).");
        }
        try {
            String out = commandExecutor.execute(cleanCmd);
            recordAudit(cleanCmd, "ALLOWED", "Executed");
            return out != null ? out : "ok";
        } catch (Exception ex) {
            recordAudit(cleanCmd, "ERROR", safeMessage(ex));
            throw new RuntimeException("Command execution failed: " + safeMessage(ex), ex);
        }
    }

    private boolean acquireRateSlot() {
        long now = clock.nowMs();
        synchronized (lock) {
            while (!commandTimestamps.isEmpty() && (now - commandTimestamps.peekFirst()) >= WINDOW_MS) {
                commandTimestamps.removeFirst();
            }
            if (commandTimestamps.size() >= maxCommandsPerMinute) {
                return false;
            }
            commandTimestamps.addLast(now);
            return true;
        }
    }

    private void recordAudit(String command, String decision, String detail) {
        long now = clock.nowMs();
        String safeCmd = command == null ? "" : (command.length() > 120 ? command.substring(0, 120) : command);
        String safeDetail = detail == null ? "" : (detail.length() > 160 ? detail.substring(0, 160) : detail);
        synchronized (lock) {
            auditEvents.addFirst(new AuditEvent(now, safeCmd, decision, safeDetail));
            while (auditEvents.size() > maxAuditEvents) {
                auditEvents.removeLast();
            }
        }
    }

    private static String safeMessage(Exception ex) {
        String m = ex.getMessage();
        return (m == null || m.trim().isEmpty()) ? ex.getClass().getSimpleName() : m.trim();
    }

    private static volatile AutoPlugClientMcpBridge SHARED_BRIDGE;
    private static volatile AutoPlugMCPServer SHARED_SERVER;

    public static AutoPlugClientMcpBridge getShared() {
        AutoPlugClientMcpBridge inst = SHARED_BRIDGE;
        if (inst == null) {
            synchronized (AutoPlugClientMcpBridge.class) {
                inst = SHARED_BRIDGE;
                if (inst == null) {
                    inst = new AutoPlugClientMcpBridge(
                            new StatusSupplier() {
                                @Override
                                public String readStatus() {
                                    return "server_running=" + com.osiris.autoplug.client.Server.isRunning();
                                }
                            },
                            new CommandExecutor() {
                                @Override
                                public String execute(String command) throws Exception {
                                    com.osiris.autoplug.client.Server.submitCommand(command);
                                    return "submitted:" + command;
                                }
                            }
                    );
                    SHARED_BRIDGE = inst;
                }
            }
        }
        return inst;
    }

    public static synchronized boolean startSharedServer(boolean allowMutating) {
        if (SHARED_SERVER != null && SHARED_SERVER.isRunning()) {
            return false;
        }
        SHARED_SERVER = new AutoPlugMCPServer(getShared(), allowMutating);
        SHARED_SERVER.start();
        return true;
    }

    public static synchronized boolean startSharedHttpServer(String host,
                                                             int port,
                                                             String endpointPath,
                                                             String authToken,
                                                             boolean allowMutating,
                                                             int maxCommandsPerMinute) throws java.io.IOException {
        if (SHARED_SERVER != null && SHARED_SERVER.isRunning()) {
            return false;
        }
        AutoPlugClientMcpBridge bridge = getShared();
        bridge.setMaxCommandsPerMinute(maxCommandsPerMinute);
        AutoPlugMCPServer server = new AutoPlugMCPServer(bridge, allowMutating);
        server.startHttp(host, port, endpointPath, authToken);
        SHARED_SERVER = server;
        return true;
    }

    public static synchronized boolean stopSharedServer() {
        if (SHARED_SERVER == null || !SHARED_SERVER.isRunning()) {
            return false;
        }
        SHARED_SERVER.stop();
        return true;
    }

    public static boolean isSharedServerRunning() {
        AutoPlugMCPServer s = SHARED_SERVER;
        return s != null && s.isRunning();
    }

    public static AutoPlugMCPServer getSharedServer() {
        return SHARED_SERVER;
    }

    public static String getSharedEndpointSummary() {
        AutoPlugMCPServer s = SHARED_SERVER;
        return (s != null && s.isRunning()) ? s.getEndpointSummary() : "stopped";
    }
}
