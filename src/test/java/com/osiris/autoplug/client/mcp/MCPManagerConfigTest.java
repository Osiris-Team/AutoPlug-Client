package com.osiris.autoplug.client.mcp;

import com.osiris.autoplug.client.configs.MCPConfig;
import com.osiris.autoplug.client.tasks.MCPManager;
import com.osiris.autoplug.client.utils.GD;
import com.osiris.jlib.logger.AL;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.lang.reflect.Field;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * End-to-end verification that the AutoPlug-Client MCP server mirrors SSHConfig/SSHManager:
 * disabled by default, configurable via {@code ./autoplug/mcp.yml}, fail-closed for non-loopback
 * binds without Bearer token, and serves live JSON-RPC 2.0 over local HTTP when explicitly started.
 */
class MCPManagerConfigTest {

    @TempDir
    Path tempDir;

    private String originalUserDir;
    private File originalWorkingDir;

    @BeforeAll
    static void initLogger() {
        try {
            Class<?> lfw = Class.forName("com.osiris.jlib.logger.LogFileWriter");
            Field bw = lfw.getDeclaredField("BUFFERED_WRITER");
            bw.setAccessible(true);
            if (bw.get(null) == null) {
                bw.set(null, new java.io.BufferedWriter(new java.io.StringWriter()));
            }
        } catch (Exception ignored) {}
        try {
            Field f = AL.class.getDeclaredField("STRIPPED_OUT");
            f.setAccessible(true);
            if (f.get(null) == null) {
                f.set(null, new PrintWriter(new OutputStream() {
                    @Override
                    public void write(int b) {}
                }));
            }
        } catch (Exception ignored) {}
    }

    @BeforeEach
    void setUp() {
        MCPManager.stop(false);
        originalUserDir = System.getProperty("user.dir");
        originalWorkingDir = GD.WORKING_DIR;
        System.setProperty("user.dir", tempDir.toAbsolutePath().toString());
        GD.WORKING_DIR = tempDir.toFile();
    }

    @AfterEach
    void tearDown() {
        MCPManager.stop(false);
        System.setProperty("user.dir", originalUserDir);
        GD.WORKING_DIR = originalWorkingDir;
    }

    @Test
    void disabledByDefaultAndDoesNotStartOnNormalStartup() throws Exception {
        MCPConfig cfg = new MCPConfig();
        assertFalse(cfg.enabled.asBoolean(), "MCP server MUST be disabled by default in ./autoplug/mcp.yml");
        assertEquals("http", cfg.transport.asString());
        assertEquals("127.0.0.1", cfg.host.asString());
        assertEquals(35556, cfg.port.asInt());
        assertEquals("/mcp", cfg.endpoint_path.asString());
        assertFalse(cfg.allow_mutating_commands.asBoolean(), "Mutating commands must default to false");
        assertEquals(20, cfg.max_commands_per_minute.asInt());

        assertFalse(MCPManager.start(false), "MCPManager.start(false) MUST NOT start when enabled=false");
        assertFalse(MCPManager.isRunning());
    }

    @Test
    void refusesNonLoopbackBindWithoutAuthToken() throws Exception {
        MCPConfig cfg = new MCPConfig();
        cfg.lockFile();
        cfg.enabled.setValues("true");
        cfg.host.setValues("0.0.0.0");
        cfg.port.setValues("0");
        cfg.auth_token.setValues("");
        cfg.save();
        cfg.unlockFile();

        assertFalse(MCPManager.start(false), "Non-loopback MCP bind without auth-token must be rejected fail-closed");
        assertFalse(MCPManager.isRunning());
    }

    @Test
    void startsHttpServerWhenEnabledEnforcesBearerAuthOriginCheckAndServesJsonRpc() throws Exception {
        MCPConfig cfg = new MCPConfig();
        cfg.lockFile();
        cfg.enabled.setValues("true");
        cfg.host.setValues("127.0.0.1");
        cfg.port.setValues("0"); // Ephemeral localhost port
        cfg.endpoint_path.setValues("/mcp");
        cfg.auth_token.setValues("super-secret-token");
        cfg.allow_mutating_commands.setValues("false");
        cfg.max_commands_per_minute.setValues("15");
        cfg.save();
        cfg.unlockFile();

        assertTrue(MCPManager.start(false), "MCPManager.start(false) must start when mcp.yml has enabled=true");
        assertTrue(MCPManager.isRunning());
        int port = AutoPlugClientMcpBridge.getSharedServer().getBoundPort();
        assertTrue(port > 0, "Expected ephemeral bound port > 0");
        assertEquals(15, AutoPlugClientMcpBridge.getShared().getMaxCommandsPerMinute());

        String endpoint = "http://127.0.0.1:" + port + "/mcp";

        // 1. Missing Bearer token -> 401 Unauthorized
        HttpResult unauth = postJson(endpoint, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}", null, null);
        assertEquals(401, unauth.status);

        // 2. Foreign browser Origin (incl. spoofed prefix localhost.evil.com) -> 403 Forbidden (real raw TCP socket so JDK doesn't strip Origin)
        assertEquals(403, postRawWithOrigin(port, "/mcp", "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ping\"}",
                "Bearer super-secret-token", "https://evil.example"));
        assertEquals(403, postRawWithOrigin(port, "/mcp", "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ping\"}",
                "Bearer super-secret-token", "http://localhost.evil.com"));

        // 3. Valid Bearer token -> 200 OK JSON-RPC initialize + ping + server_status
        HttpResult init = postJson(endpoint, "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"initialize\"}",
                "Bearer super-secret-token", null);
        assertEquals(200, init.status);
        assertTrue(init.body.contains(AutoPlugMCPServer.SERVER_NAME));

        HttpResult statusCall = postJson(endpoint,
                "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"tools/call\",\"params\":{\"name\":\"server_status\"}}",
                "Bearer super-secret-token", "http://127.0.0.1:8080");
        assertEquals(200, statusCall.status);
        assertTrue(statusCall.body.contains("server_running="));

        // 4. Clean stop
        assertTrue(MCPManager.stop(true));
        assertFalse(MCPManager.isRunning());
    }

    private static int postRawWithOrigin(int port, String path, String json, String authHeader, String origin) throws Exception {
        byte[] payload = json.getBytes(StandardCharsets.UTF_8);
        try (java.net.Socket s = new java.net.Socket("127.0.0.1", port)) {
            s.setSoTimeout(3000);
            OutputStream os = s.getOutputStream();
            String req = "POST " + path + " HTTP/1.1\r\n"
                    + "Host: 127.0.0.1:" + port + "\r\n"
                    + "Content-Type: application/json\r\n"
                    + "Authorization: " + authHeader + "\r\n"
                    + "Origin: " + origin + "\r\n"
                    + "Content-Length: " + payload.length + "\r\n"
                    + "Connection: close\r\n\r\n";
            os.write(req.getBytes(StandardCharsets.UTF_8));
            os.write(payload);
            os.flush();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8))) {
                String statusLine = br.readLine();
                assertNotNull(statusLine, "Expected HTTP status line");
                String[] parts = statusLine.split(" ");
                return Integer.parseInt(parts[1]);
            }
        }
    }

    private static final class HttpResult {
        final int status;
        final String body;
        HttpResult(int status, String body) {
            this.status = status;
            this.body = body;
        }
    }

    private static HttpResult postJson(String urlStr, String json, String authHeader, String originHeader) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(urlStr).openConnection();
        con.setRequestMethod("POST");
        con.setDoOutput(true);
        con.setConnectTimeout(3000);
        con.setReadTimeout(3000);
        con.setRequestProperty("Content-Type", "application/json");
        if (authHeader != null) con.setRequestProperty("Authorization", authHeader);
        if (originHeader != null) con.setRequestProperty("Origin", originHeader);
        try (OutputStream os = con.getOutputStream()) {
            os.write(json.getBytes(StandardCharsets.UTF_8));
        }
        int status = con.getResponseCode();
        InputStream stream = status >= 400 ? con.getErrorStream() : con.getInputStream();
        StringBuilder sb = new StringBuilder();
        if (stream != null) {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line);
                }
            }
        }
        con.disconnect();
        return new HttpResult(status, sb.toString());
    }
}
