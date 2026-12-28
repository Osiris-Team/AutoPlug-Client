package com.osiris.autoplug.client.mcp;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class AutoPlugClientMcpBridgeTest {

    @Test
    void enforcesRateLimitPauseAndRecordsAuditEvents() {
        final AtomicLong fakeClock = new AtomicLong(1_000_000L);
        final List<String> executed = new ArrayList<String>();

        AutoPlugClientMcpBridge bridge = new AutoPlugClientMcpBridge(
                new AutoPlugClientMcpBridge.StatusSupplier() {
                    @Override
                    public String readStatus() {
                        return "running=true players=4";
                    }
                },
                new AutoPlugClientMcpBridge.CommandExecutor() {
                    @Override
                    public String execute(String command) {
                        executed.add(command);
                        return "ok:" + command;
                    }
                },
                new AutoPlugClientMcpBridge.Clock() {
                    @Override
                    public long nowMs() {
                        return fakeClock.get();
                    }
                },
                2,
                10
        );

        assertTrue(bridge.getStatus().contains("running=true"));
        assertTrue(bridge.getStatus().contains("mcp=ACTIVE"));

        assertEquals("ok:list", bridge.executeCommand("list", false));
        assertEquals("ok:tps", bridge.executeCommand("tps", false));
        assertEquals(2, executed.size());

        // Third command within the same minute must be rate-limited
        assertThrows(UnsupportedOperationException.class, () -> bridge.executeCommand("status", false));
        assertEquals("DENIED_RATE_LIMIT", bridge.getRecentAuditEvents().get(0).getDecision());

        // Advance past 60s window -> allowed again
        fakeClock.addAndGet(61_000L);
        assertEquals("ok:status", bridge.executeCommand("status", false));

        // Pause kill-switch halts execution immediately
        bridge.setPaused(true);
        assertTrue(bridge.getStatus().contains("mcp=PAUSED"));
        assertThrows(UnsupportedOperationException.class, () -> bridge.executeCommand("list", false));
        assertEquals("DENIED_PAUSED", bridge.getRecentAuditEvents().get(0).getDecision());

        // Resume restores execution
        bridge.setPaused(false);
        assertEquals("ok:list", bridge.executeCommand("list", false));

        // Policy still denies dangerous commands even when mutating=true
        assertThrows(UnsupportedOperationException.class, () -> bridge.executeCommand("rm -rf /", true));
        assertEquals("DENIED_POLICY", bridge.getRecentAuditEvents().get(0).getDecision());
    }

    @Test
    void worksEndToEndWithAutoPlugMcpServerAndHandlesErrors() {
        AutoPlugClientMcpBridge bridge = new AutoPlugClientMcpBridge(
                new AutoPlugClientMcpBridge.StatusSupplier() {
                    @Override
                    public String readStatus() {
                        return "server=online";
                    }
                },
                new AutoPlugClientMcpBridge.CommandExecutor() {
                    @Override
                    public String execute(String command) {
                        throw new IllegalStateException("console offline");
                    }
                }
        );
        AutoPlugMCPServer mcp = new AutoPlugMCPServer(bridge, false);
        String statusResp = mcp.handleMessage(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"server_status\"}}");
        assertTrue(statusResp.contains("server=online | mcp=ACTIVE"));

        String errResp = mcp.handleMessage(
                "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"name\":\"server_execute_command\",\"arguments\":{\"command\":\"list\"}}}");
        assertTrue(errResp.contains("\"isError\":true"));
        assertTrue(errResp.contains("console offline"));
        assertEquals("ERROR", bridge.getRecentAuditEvents().get(0).getDecision());
    }
}