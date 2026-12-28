/*
 * Copyright Osiris Team
 * All rights reserved.
 *
 * This software is copyrighted work licensed under the terms of the
 * AutoPlug License.  Please consult the file "LICENSE" for details.
 */

package com.osiris.autoplug.client.mcp;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Dependency-free JSON-RPC 2.0 MCP server bridge for AutoPlug-Client supporting both
 * local Streamable HTTP ({@code POST /mcp}) and stdio transports.
 * Supports initialize, ping, tools/list, and policy-checked tools/call.
 * Defaults to deny-by-default mutating execution until a real bridge handler is attached.
 */
public class AutoPlugMCPServer {

    public static final String PROTOCOL_VERSION = "2024-11-05";
    public static final String SERVER_NAME = "autoplug-client-mcp";
    public static final String SERVER_VERSION = "1.0.0";
    public static final int MAX_HTTP_BODY_BYTES = 256 * 1024;

    private static final List<String> BLOCKED_COMMAND_SUBSTRINGS = Arrays.asList(
            "rm -rf", "mkfs", "dd if=", "chmod 777", "powershell", "cmd /c",
            "op ", "deop ", "ban-ip", "pardon-ip", "whitelist off", ".backup decrypt",
            ";", "&&", "||", "\n", "\r"
    );

    private static final Pattern ID_NUMBER = Pattern.compile("\"id\"\\s*:\\s*(-?\\d+)");
    private static final Pattern ID_STRING = Pattern.compile("\"id\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"");
    private static final Pattern METHOD_FIELD = Pattern.compile("\"method\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"");
    private static final Pattern NAME_FIELD = Pattern.compile("\"name\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"");
    private static final Pattern COMMAND_FIELD = Pattern.compile("\"command\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"");

    public interface ToolHandler {
        String getStatus();
        String executeCommand(String command, boolean allowMutating);
    }

    private static final ToolHandler SAFE_DEFAULT_HANDLER = new ToolHandler() {
        @Override
        public String getStatus() {
            return "unattached: no live AutoPlug-Client server bridge is registered in this process.";
        }

        @Override
        public String executeCommand(String command, boolean allowMutating) {
            throw new UnsupportedOperationException("No live AutoPlug-Client server bridge attached.");
        }
    };

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final ToolHandler handler;
    private final boolean allowMutatingCommands;
    private volatile Thread workerThread;
    private volatile HttpServer httpServer;
    private volatile ExecutorService httpExecutor;
    private volatile int boundPort = -1;
    private volatile String endpointSummary = "stopped";

    public AutoPlugMCPServer() {
        this(SAFE_DEFAULT_HANDLER, false);
    }

    public AutoPlugMCPServer(ToolHandler handler, boolean allowMutatingCommands) {
        this.handler = Objects.requireNonNull(handler, "handler");
        this.allowMutatingCommands = allowMutatingCommands;
    }

    public boolean isRunning() {
        return running.get();
    }

    public int getBoundPort() {
        return boundPort;
    }

    public String getEndpointSummary() {
        return running.get() ? endpointSummary : "stopped";
    }

    public static boolean isLoopbackHost(String host) {
        if (host == null) return false;
        String clean = host.trim().toLowerCase(Locale.ROOT);
        if (clean.startsWith("[") && clean.endsWith("]")) {
            clean = clean.substring(1, clean.length() - 1);
        }
        return "127.0.0.1".equals(clean)
                || "localhost".equals(clean)
                || "::1".equals(clean)
                || "0:0:0:0:0:0:0:1".equals(clean);
    }

    public void start() {
        start(System.in, System.out);
    }

    public void start(InputStream in, OutputStream out) {
        Objects.requireNonNull(in, "in");
        Objects.requireNonNull(out, "out");
        if (!running.compareAndSet(false, true)) return;
        endpointSummary = "stdio";
        workerThread = new Thread(() -> serveLoop(in, out), "autoplug-mcp-stdio");
        workerThread.setDaemon(true);
        workerThread.start();
    }

    /**
     * Starts an embedded local HTTP JSON-RPC 2.0 MCP endpoint (e.g. {@code http://127.0.0.1:35556/mcp}).
     * Refuses to bind to non-loopback addresses when {@code authToken} is empty (fail-closed).
     */
    public void startHttp(String host, int port, String endpointPath, String authToken) throws IOException {
        String bindHost = (host == null || host.trim().isEmpty()) ? "127.0.0.1" : host.trim();
        String cleanPath = (endpointPath == null || endpointPath.trim().isEmpty()) ? "/mcp" : endpointPath.trim();
        if (!cleanPath.startsWith("/")) cleanPath = "/" + cleanPath;
        final String requiredToken = (authToken == null || authToken.trim().isEmpty()) ? null : authToken.trim();

        if (!isLoopbackHost(bindHost) && requiredToken == null) {
            throw new IllegalArgumentException(
                    "Refusing to bind MCP HTTP server to non-loopback host '" + bindHost
                            + "' without a non-empty 'auth-token' in ./autoplug/mcp.yml.");
        }
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("Invalid MCP HTTP port: " + port);
        }
        if (!running.compareAndSet(false, true)) return;

        HttpServer server = null;
        ExecutorService pool = null;
        try {
            server = HttpServer.create(new InetSocketAddress(bindHost, port), 0);
            pool = Executors.newFixedThreadPool(2, new ThreadFactory() {
                private int idx = 1;
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "autoplug-mcp-http-" + (idx++));
                    t.setDaemon(true);
                    return t;
                }
            });
            server.setExecutor(pool);
            final String expectedPath = cleanPath;
            server.createContext(cleanPath, new HttpHandler() {
                @Override
                public void handle(HttpExchange exchange) throws IOException {
                    handleHttpExchange(exchange, expectedPath, requiredToken);
                }
            });
            server.start();
            this.httpServer = server;
            this.httpExecutor = pool;
            this.boundPort = server.getAddress().getPort();
            this.endpointSummary = "http://" + bindHost + ":" + this.boundPort + cleanPath;
        } catch (IOException | RuntimeException ex) {
            running.set(false);
            if (server != null) {
                try { server.stop(0); } catch (Exception ignored) {}
            }
            if (pool != null) {
                pool.shutdownNow();
            }
            throw ex;
        }
    }

    public void stop() {
        running.set(false);
        endpointSummary = "stopped";
        boundPort = -1;
        HttpServer hs = httpServer;
        httpServer = null;
        if (hs != null) {
            try { hs.stop(0); } catch (Exception ignored) {}
        }
        ExecutorService exec = httpExecutor;
        httpExecutor = null;
        if (exec != null) {
            exec.shutdownNow();
        }
        Thread t = workerThread;
        workerThread = null;
        if (t != null) t.interrupt();
    }

    private void handleHttpExchange(HttpExchange exchange, String expectedPath, String requiredToken) throws IOException {
        try {
            String reqPath = exchange.getRequestURI() != null ? exchange.getRequestURI().getPath() : "";
            if (!expectedPath.equals(reqPath)) {
                sendText(exchange, 404, "application/json; charset=utf-8",
                        errorResponse("null", -32600, "Not found"));
                return;
            }

            // DNS-rebinding / cross-origin protection: reject foreign browser origins
            String origin = exchange.getRequestHeaders().getFirst("Origin");
            if (origin != null && !origin.trim().isEmpty() && !isAllowedOrigin(origin)) {
                sendText(exchange, 403, "application/json; charset=utf-8",
                        errorResponse("null", -32000, "Forbidden origin"));
                return;
            }

            if (requiredToken != null && !isAuthorized(exchange.getRequestHeaders(), requiredToken)) {
                exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer realm=\"autoplug-mcp\"");
                sendText(exchange, 401, "application/json; charset=utf-8",
                        errorResponse("null", -32000, "Unauthorized: valid Bearer token required"));
                return;
            }

            String method = exchange.getRequestMethod();
            if (!"POST".equalsIgnoreCase(method)) {
                exchange.getResponseHeaders().set("Allow", "POST");
                sendText(exchange, 405, "application/json; charset=utf-8",
                        errorResponse("null", -32600, "Method Not Allowed: use POST with JSON-RPC 2.0 payload"));
                return;
            }

            byte[] body = readBoundedBody(exchange.getRequestBody(), MAX_HTTP_BODY_BYTES);
            if (body == null) {
                sendText(exchange, 413, "application/json; charset=utf-8",
                        errorResponse("null", -32600, "Payload Too Large"));
                return;
            }

            String payload = new String(body, StandardCharsets.UTF_8);
            String response = handleMessage(payload);
            if (response == null) {
                exchange.sendResponseHeaders(202, -1);
                return;
            }
            sendText(exchange, 200, "application/json; charset=utf-8", response);
        } finally {
            exchange.close();
        }
    }

    private static boolean isAllowedOrigin(String origin) {
        try {
            java.net.URI uri = java.net.URI.create(origin.trim());
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null) return false;
            if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) return false;
            return isLoopbackHost(host) || "autoplug.one".equalsIgnoreCase(host);
        } catch (Exception ignored) {
            return false;
        }
    }

    private static boolean isAuthorized(Headers headers, String requiredToken) {
        String auth = headers.getFirst("Authorization");
        if (auth == null) return false;
        String trimmed = auth.trim();
        if (trimmed.length() <= 7 || !trimmed.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return false;
        }
        String provided = trimmed.substring(7).trim();
        return MessageDigest.isEqual(
                provided.getBytes(StandardCharsets.UTF_8),
                requiredToken.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] readBoundedBody(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > maxBytes) {
                return null;
            }
            baos.write(buf, 0, n);
        }
        return baos.toByteArray();
    }

    private static void sendText(HttpExchange exchange, int status, String contentType, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private void serveLoop(InputStream in, OutputStream out) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
             PrintWriter writer = new PrintWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8), false)) {
            String line;
            while (running.get() && (line = reader.readLine()) != null) {
                if (line.trim().isEmpty()) continue;
                String response = handleMessage(line);
                if (response != null) {
                    writer.println(response);
                    writer.flush();
                }
            }
        } catch (IOException ex) {
            if (running.get()) {
                System.err.println("[AutoPlugMCPServer] I/O error in stdio loop: " + ex.getMessage());
            }
        } finally {
            running.set(false);
        }
    }

    /**
     * Handles one JSON-RPC 2.0 request line. Returns null for notifications (no response expected).
     */
    public String handleMessage(String rawLine) {
        if (rawLine == null || rawLine.trim().isEmpty()) {
            return errorResponse("null", -32700, "Parse error: empty request");
        }
        String trimmed = rawLine.trim();
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) {
            return errorResponse("null", -32700, "Parse error: expected JSON object");
        }
        String idLiteral = extractIdLiteral(trimmed);
        String method = extractJsonString(METHOD_FIELD, trimmed);
        if (method == null || method.isEmpty()) {
            return errorResponse(idLiteral != null ? idLiteral : "null", -32600, "Invalid Request: missing method");
        }
        // Notifications have no id and produce no response
        if (idLiteral == null || method.startsWith("notifications/")) {
            return null;
        }
        switch (method) {
            case "initialize":
                return "{\"jsonrpc\":\"2.0\",\"id\":" + idLiteral
                        + ",\"result\":{\"protocolVersion\":\"" + PROTOCOL_VERSION
                        + "\",\"capabilities\":{\"tools\":{}}"
                        + ",\"serverInfo\":{\"name\":\"" + SERVER_NAME
                        + "\",\"version\":\"" + SERVER_VERSION + "\"}}}";
            case "ping":
                return "{\"jsonrpc\":\"2.0\",\"id\":" + idLiteral + ",\"result\":{}}";
            case "tools/list":
                return "{\"jsonrpc\":\"2.0\",\"id\":" + idLiteral
                        + ",\"result\":{\"tools\":["
                        + "{\"name\":\"server_status\",\"description\":\"Read current AutoPlug managed server status\","
                        + "\"inputSchema\":{\"type\":\"object\",\"properties\":{}}},"
                        + "{\"name\":\"server_execute_command\",\"description\":\"Execute a policy-checked command on the managed server\","
                        + "\"inputSchema\":{\"type\":\"object\",\"properties\":{\"command\":{\"type\":\"string\"}},\"required\":[\"command\"]}}"
                        + "]}}";
            case "tools/call":
                return handleToolCall(idLiteral, trimmed);
            default:
                return errorResponse(idLiteral, -32601, "Method not found: " + method);
        }
    }

    private String handleToolCall(String idLiteral, String json) {
        String toolName = extractJsonString(NAME_FIELD, json);
        if (toolName == null || toolName.isEmpty()) {
            return errorResponse(idLiteral, -32602, "Invalid params: missing tool name");
        }
        if ("server_status".equals(toolName)) {
            try {
                String status = handler.getStatus();
                return toolTextResult(idLiteral, status != null ? status : "unknown", false);
            } catch (Exception ex) {
                return toolTextResult(idLiteral, "status error: " + ex.getMessage(), true);
            }
        }
        if ("server_execute_command".equals(toolName)) {
            String cmd = extractJsonString(COMMAND_FIELD, json);
            if (cmd == null || cmd.trim().isEmpty()) {
                return errorResponse(idLiteral, -32602, "Invalid params: missing non-empty command");
            }
            if (!isCommandAllowed(cmd, allowMutatingCommands)) {
                return errorResponse(idLiteral, -32000, "Command denied by MCP security policy");
            }
            try {
                String out = handler.executeCommand(cmd.trim(), allowMutatingCommands);
                return toolTextResult(idLiteral, out != null ? out : "ok", false);
            } catch (UnsupportedOperationException ex) {
                return errorResponse(idLiteral, -32000, ex.getMessage());
            } catch (Exception ex) {
                return toolTextResult(idLiteral, "command failed: " + ex.getMessage(), true);
            }
        }
        return errorResponse(idLiteral, -32601, "Unknown tool: " + toolName);
    }

    public static boolean isCommandAllowed(String command, boolean allowMutating) {
        if (command == null || command.trim().isEmpty()) return false;
        String lower = command.trim().toLowerCase(Locale.ROOT);
        for (String blocked : BLOCKED_COMMAND_SUBSTRINGS) {
            if (lower.contains(blocked)) return false;
        }
        if (!allowMutating) {
            return lower.equals("list") || lower.equals("tps") || lower.equals("status")
                    || lower.equals(".status") || lower.equals(".check")
                    || lower.equals(".safety") || lower.equals(".safety status")
                    || lower.equals(".safety fim check")
                    || lower.equals(".rollback") || lower.equals(".rollback list")
                    || lower.equals(".lockfile") || lower.equals(".lockfile show")
                    || lower.equals(".lockfile verify") || lower.equals(".lockfile check")
                    || lower.equals(".config") || lower.equals(".config status")
                    || lower.equals(".config history") || lower.startsWith(".config history ")
                    || lower.equals(".config log") || lower.startsWith(".config log ")
                    || lower.equals(".config diff") || lower.startsWith(".config diff ");
        }
        return true;
    }

    private static String toolTextResult(String idLiteral, String text, boolean isError) {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + idLiteral
                + ",\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"" + escapeJson(text)
                + "\"}],\"isError\":" + isError + "}}";
    }

    private static String errorResponse(String idLiteral, int code, String message) {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + idLiteral
                + ",\"error\":{\"code\":" + code + ",\"message\":\"" + escapeJson(message) + "\"}}";
    }

    private static String extractIdLiteral(String json) {
        Matcher num = ID_NUMBER.matcher(json);
        if (num.find()) return num.group(1);
        Matcher str = ID_STRING.matcher(json);
        if (str.find()) return "\"" + str.group(1) + "\"";
        return null;
    }

    private static String extractJsonString(Pattern pattern, String json) {
        Matcher m = pattern.matcher(json);
        if (!m.find()) return null;
        return unescapeJson(m.group(1));
    }

    static String escapeJson(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\': sb.append("\\\\"); break;
                case '"': sb.append("\\\""); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String unescapeJson(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char next = s.charAt(++i);
                switch (next) {
                    case '"': sb.append('"'); break;
                    case '\\': sb.append('\\'); break;
                    case '/': sb.append('/'); break;
                    case 'n': sb.append('\n'); break;
                    case 'r': sb.append('\r'); break;
                    case 't': sb.append('\t'); break;
                    default: sb.append(next);
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    public static void main(String[] args) {
        new AutoPlugMCPServer().start();
    }
}
