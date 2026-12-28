package com.osiris.autoplug.client.mcp;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class AutoPlugMCPServerTest {

    @Test
    void handlesHandshakePingAndNotifications() {
        AutoPlugMCPServer server = new AutoPlugMCPServer();
        String init = server.handleMessage("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\"}");
        assertNotNull(init);
        assertTrue(init.contains("\"protocolVersion\":\"" + AutoPlugMCPServer.PROTOCOL_VERSION + "\""));
        assertTrue(init.contains("\"name\":\"" + AutoPlugMCPServer.SERVER_NAME + "\""));

        String ping = server.handleMessage("{\"jsonrpc\":\"2.0\",\"id\":\"p1\",\"method\":\"ping\"}");
        assertNotNull(ping);
        assertTrue(ping.contains("\"id\":\"p1\""));
        assertTrue(ping.contains("\"result\":{}"));

        assertNull(server.handleMessage("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}"));
    }

    @Test
    void enforcesCommandPolicyAndReturnsErrorsOnMalformedRequests() {
        AutoPlugMCPServer readOnly = new AutoPlugMCPServer(new AutoPlugMCPServer.ToolHandler() {
            @Override
            public String getStatus() {
                return "running: \"ok\"\nplayers=3";
            }

            @Override
            public String executeCommand(String command, boolean allowMutating) {
                return "ran:" + command;
            }
        }, false);

        String listTools = readOnly.handleMessage("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}");
        assertTrue(listTools.contains("server_status"));
        assertTrue(listTools.contains("server_execute_command"));

        String status = readOnly.handleMessage(
                "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"server_status\"}}");
        assertTrue(status.contains("running: \\\"ok\\\"\\nplayers=3"));

        String okRead = readOnly.handleMessage(
                "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"tools/call\",\"params\":{\"name\":\"server_execute_command\",\"arguments\":{\"command\":\"list\"}}}");
        assertTrue(okRead.contains("ran:list"));

        String blockedMut = readOnly.handleMessage(
                "{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"tools/call\",\"params\":{\"name\":\"server_execute_command\",\"arguments\":{\"command\":\"restart\"}}}");
        assertTrue(blockedMut.contains("-32000"));

        String blockedDanger = readOnly.handleMessage(
                "{\"jsonrpc\":\"2.0\",\"id\":6,\"method\":\"tools/call\",\"params\":{\"name\":\"server_execute_command\",\"arguments\":{\"command\":\"rm -rf /\"}}}");
        assertTrue(blockedDanger.contains("-32000"));

        assertTrue(readOnly.handleMessage("not-json").contains("-32700"));
        assertTrue(readOnly.handleMessage("{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"nope\"}").contains("-32601"));
        assertTrue(readOnly.handleMessage("{\"jsonrpc\":\"2.0\",\"id\":8}").contains("-32600"));
        assertTrue(readOnly.handleMessage(
                "{\"jsonrpc\":\"2.0\",\"id\":9,\"method\":\"tools/call\",\"params\":{\"name\":\"server_execute_command\"}}").contains("-32602"));
    }

    @Test
    void safeDefaultHandlerNeverFakesSuccess() {
        AutoPlugMCPServer def = new AutoPlugMCPServer();
        String status = def.handleMessage(
                "{\"jsonrpc\":\"2.0\",\"id\":10,\"method\":\"tools/call\",\"params\":{\"name\":\"server_status\"}}");
        assertTrue(status.contains("unattached"));

        String exec = def.handleMessage(
                "{\"jsonrpc\":\"2.0\",\"id\":11,\"method\":\"tools/call\",\"params\":{\"name\":\"server_execute_command\",\"arguments\":{\"command\":\"list\"}}}");
        assertTrue(exec.contains("-32000"));
    }

    @Test
    void servesOverStdioStreamsCleanly() throws Exception {
        AutoPlugMCPServer server = new AutoPlugMCPServer();
        ByteArrayInputStream in = new ByteArrayInputStream(
                "{\"jsonrpc\":\"2.0\",\"id\":42,\"method\":\"ping\"}\n".getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        server.start(in, out);
        long deadline = System.currentTimeMillis() + 3000;
        while (server.isRunning() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
        server.stop();
        String response = out.toString("UTF-8");
        assertTrue(response.contains("\"id\":42"));
    }
}