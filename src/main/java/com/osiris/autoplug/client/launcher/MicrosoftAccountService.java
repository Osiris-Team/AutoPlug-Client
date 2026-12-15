package com.osiris.autoplug.client.launcher;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import okhttp3.FormBody;
import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Microsoft OAuth 2.0 authentication (PKCE localhost loopback primary + device-code fallback)
 * and the Xbox-to-Minecraft token exchange, followed by a mandatory Minecraft: Java Edition
 * entitlement (ownership) check. Only AutoPlug's own registered application ID is used; it cannot
 * be overridden by settings, environment variables or command arguments.
 */
public class MicrosoftAccountService {
    /** AutoPlug's own registered public Microsoft Entra application (client) ID. Not user-configurable. */
    public static final String CLIENT_ID = "d6fd3b07-a3b4-401f-afe8-b77ae1ac98e3";
    private static final String AUTHORITY = "https://login.microsoftonline.com/consumers/oauth2/v2.0/";
    private static final String SCOPES = "XboxLive.signin offline_access";
    private static final MediaType JSON = MediaType.parse("application/json");
    private static final SecureRandom RANDOM = new SecureRandom();
    interface Transport { JsonObject execute(Request request, boolean allowError) throws IOException; }
    private final Transport transport;
    public MicrosoftAccountService() { this(MicrosoftAccountService::execute); }
    MicrosoftAccountService(Transport transport) { this.transport = transport; }

    public static final class LoopbackLogin implements AutoCloseable {
        public final String authorizationUrl;
        public final String redirectUri;
        public final String state;
        public final int port;
        private final String clientId;
        private final String codeVerifier;
        private final HttpServer server;
        private final CompletableFuture<String> codeFuture;
        private final AtomicBoolean closed = new AtomicBoolean(false);

        LoopbackLogin(String clientId, String authorizationUrl, String redirectUri, String state,
                      String codeVerifier, int port, HttpServer server, CompletableFuture<String> codeFuture) {
            this.clientId = clientId;
            this.authorizationUrl = authorizationUrl;
            this.redirectUri = redirectUri;
            this.state = state;
            this.codeVerifier = codeVerifier;
            this.port = port;
            this.server = server;
            this.codeFuture = codeFuture;
        }

        @Override public void close() {
            if (closed.compareAndSet(false, true)) {
                try { server.stop(0); } catch (RuntimeException ignored) { }
                codeFuture.cancel(true);
            }
        }
    }

    public static final class DeviceLogin {
        public final String userCode;
        public final String verificationUri;
        public final String message;
        public final Instant expiresAt;
        private final String clientId;
        private final String deviceCode;
        private final int intervalSeconds;
        DeviceLogin(String clientId, JsonObject json) {
            this.clientId = clientId;
            userCode = json.get("user_code").getAsString();
            verificationUri = json.get("verification_uri").getAsString();
            message = json.has("message") ? json.get("message").getAsString() : "Open " + verificationUri + " and enter " + userCode;
            deviceCode = json.get("device_code").getAsString();
            intervalSeconds = json.has("interval") ? Math.min(60, Math.max(1, json.get("interval").getAsInt())) : 5;
            expiresAt = Instant.now().plusSeconds(json.get("expires_in").getAsLong());
        }
    }

    /** Starts browser sign-in (PKCE + loopback redirect) with AutoPlug's registered application ID. */
    public LoopbackLogin beginLoopbackLogin() throws IOException { return beginLoopbackLogin(CLIENT_ID); }

    /** Package-private so tests can use a fixture ID against a fake transport. */
    LoopbackLogin beginLoopbackLogin(String clientId) throws IOException {
        validateClientId(clientId);
        String codeVerifier = randomBase64Url(32);
        String codeChallenge = pkceS256(codeVerifier);
        String expectedState = randomBase64Url(24);
        CompletableFuture<String> codeFuture = new CompletableFuture<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        int port = server.getAddress().getPort();
        String redirectUri = "http://127.0.0.1:" + port + "/callback";
        server.createContext("/callback", exchange -> handleLoopbackCallback(exchange, expectedState, codeFuture));
        server.setExecutor(null);
        server.start();
        String authUrl = AUTHORITY + "authorize"
                + "?client_id=" + urlEncode(clientId)
                + "&response_type=code"
                + "&redirect_uri=" + urlEncode(redirectUri)
                + "&response_mode=query"
                + "&scope=" + urlEncode(SCOPES)
                + "&state=" + urlEncode(expectedState)
                + "&code_challenge=" + urlEncode(codeChallenge)
                + "&code_challenge_method=S256"
                + "&prompt=select_account";
        return new LoopbackLogin(clientId, authUrl, redirectUri, expectedState, codeVerifier, port, server, codeFuture);
    }

    /** Run on a worker thread. Interrupting the worker cancels waiting and stops the loopback listener. */
    public MinecraftAccount completeLoopbackLogin(LoopbackLogin login) throws IOException, InterruptedException {
        return completeLoopbackLogin(login, 300);
    }

    public MinecraftAccount completeLoopbackLogin(LoopbackLogin login, long timeoutSeconds) throws IOException, InterruptedException {
        Objects.requireNonNull(login, "login");
        try {
            String code = login.codeFuture.get(Math.max(1L, timeoutSeconds), TimeUnit.SECONDS);
            JsonObject result = post(AUTHORITY + "token", new FormBody.Builder()
                    .add("client_id", login.clientId)
                    .add("grant_type", "authorization_code")
                    .add("code", code)
                    .add("redirect_uri", login.redirectUri)
                    .add("code_verifier", login.codeVerifier)
                    .add("scope", SCOPES)
                    .build(), false);
            return exchange(login.clientId, result);
        } catch (TimeoutException e) {
            throw new IOException("Microsoft sign-in timed out. Start sign-in again.");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof IOException) throw (IOException) cause;
            throw new IOException(cause == null ? "Microsoft sign-in failed." : cause.getMessage(), cause);
        } finally {
            login.close();
        }
    }

    /** Starts device-code sign-in with AutoPlug's registered application ID. */
    public DeviceLogin beginLogin() throws IOException { return beginLogin(CLIENT_ID); }

    /** Package-private so tests can use a fixture ID against a fake transport. */
    DeviceLogin beginLogin(String clientId) throws IOException {
        validateClientId(clientId);
        JsonObject response = post(AUTHORITY + "devicecode", new FormBody.Builder()
                .add("client_id", clientId).add("scope", SCOPES).build(), false);
        return new DeviceLogin(clientId, response);
    }

    private static void validateClientId(String clientId) {
        if (clientId == null || !clientId.matches("[A-Za-z0-9-]{8,128}"))
            throw new IllegalArgumentException("Invalid Microsoft application client ID.");
    }

    private static void handleLoopbackCallback(HttpExchange exchange, String expectedState, CompletableFuture<String> codeFuture) throws IOException {
        try {
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                writeHtml(exchange, 405, "Method Not Allowed", "Invalid request method.");
                return;
            }
            Map<String, String> params = parseQuery(exchange.getRequestURI().getRawQuery());
            String state = params.getOrDefault("state", "");
            boolean stateValid = MessageDigest.isEqual(
                    expectedState.getBytes(StandardCharsets.UTF_8),
                    state.getBytes(StandardCharsets.UTF_8));
            if (!stateValid) {
                writeHtml(exchange, 400, "Sign-in could not be verified",
                        "The security token did not match this AutoPlug sign-in attempt. Please close this tab and try again.");
                return;
            }
            String error = params.getOrDefault("error", "");
            if (!error.isEmpty()) {
                writeHtml(exchange, 200, "Sign-in cancelled",
                        "Microsoft sign-in was not completed. You can close this browser tab and return to AutoPlug.");
                codeFuture.completeExceptionally(authError(error));
                return;
            }
            String code = params.getOrDefault("code", "");
            if (code.isEmpty()) {
                writeHtml(exchange, 400, "Missing authorization code",
                        "Microsoft did not return a sign-in code. Please close this tab and try again in AutoPlug.");
                codeFuture.completeExceptionally(new IOException("Microsoft did not return an authorization code."));
                return;
            }
            writeHtml(exchange, 200, "Signed in to AutoPlug!",
                    "Authentication succeeded. You can close this browser tab and return to AutoPlug.");
            codeFuture.complete(code);
        } finally {
            exchange.close();
        }
    }

    private static void writeHtml(HttpExchange exchange, int status, String heading, String body) throws IOException {
        String html = "<!doctype html><html><head><meta charset='utf-8'><title>AutoPlug Sign-In</title>"
                + "<style>body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;"
                + "background:#111419;color:#e6edf3;font-family:system-ui,-apple-system,Segoe UI,Roboto,sans-serif;}"
                + ".card{background:#191e26;border:1px solid #2b3240;border-radius:12px;padding:28px 34px;max-width:420px;text-align:center;"
                + "box-shadow:0 12px 32px rgba(0,0,0,.45);}h1{font-size:20px;margin:0 0 10px;}p{color:#9ca7b8;font-size:14px;line-height:1.5;margin:0;}</style>"
                + "</head><body><div class='card'><h1>" + escapeHtml(heading) + "</h1><p>" + escapeHtml(body) + "</p></div></body></html>";
        byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static String escapeHtml(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    static Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> map = new LinkedHashMap<>();
        if (rawQuery == null || rawQuery.isEmpty()) return map;
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            String k = eq >= 0 ? pair.substring(0, eq) : pair;
            String v = eq >= 0 ? pair.substring(eq + 1) : "";
            try {
                map.put(URLDecoder.decode(k, "UTF-8"), URLDecoder.decode(v, "UTF-8"));
            } catch (Exception ignored) { }
        }
        return map;
    }

    static String pkceS256(String verifier) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String randomBase64Url(int byteCount) {
        byte[] bytes = new byte[byteCount];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String urlEncode(String value) {
        try { return URLEncoder.encode(value, "UTF-8"); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    /** Run on a worker thread. Interrupting the worker cancels polling. */
    public MinecraftAccount completeLogin(DeviceLogin login) throws IOException, InterruptedException {
        Objects.requireNonNull(login, "login");
        int interval = login.intervalSeconds;
        while (Instant.now().isBefore(login.expiresAt)) {
            Thread.sleep(interval * 1000L);
            JsonObject result = post(AUTHORITY + "token", new FormBody.Builder()
                    .add("client_id", login.clientId)
                    .add("grant_type", "urn:ietf:params:oauth:grant-type:device_code")
                    .add("device_code", login.deviceCode).build(), true);
            if (!result.has("error")) return exchange(login.clientId, result);
            String error = result.get("error").getAsString();
            if (error.equals("authorization_pending")) continue;
            if (error.equals("slow_down")) { interval = Math.min(60, interval + 5); continue; }
            throw authError(error);
        }
        throw new IOException("Microsoft sign-in expired. Start sign-in again.");
    }

    public MinecraftAccount refresh(MinecraftAccount account) throws IOException {
        if (account.refreshToken.isEmpty()) throw new IOException("Microsoft sign-in is required again.");
        JsonObject result = post(AUTHORITY + "token", new FormBody.Builder()
                .add("client_id", account.clientId).add("scope", SCOPES)
                .add("grant_type", "refresh_token").add("refresh_token", account.refreshToken).build(), false);
        if (!result.has("refresh_token")) result.addProperty("refresh_token", account.refreshToken);
        return exchange(account.clientId, result);
    }

    private MinecraftAccount exchange(String clientId, JsonObject microsoft) throws IOException {
        JsonObject properties = new JsonObject();
        properties.addProperty("AuthMethod", "RPS");
        properties.addProperty("SiteName", "user.auth.xboxlive.com");
        properties.addProperty("RpsTicket", "d=" + microsoft.get("access_token").getAsString());
        JsonObject userRequest = new JsonObject();
        userRequest.add("Properties", properties);
        userRequest.addProperty("RelyingParty", "http://auth.xboxlive.com");
        userRequest.addProperty("TokenType", "JWT");
        JsonObject xbox = postJson("https://user.auth.xboxlive.com/user/authenticate", userRequest);

        JsonArray tokens = new JsonArray();
        tokens.add(xbox.get("Token").getAsString());
        JsonObject xstsProperties = new JsonObject();
        xstsProperties.addProperty("SandboxId", "RETAIL");
        xstsProperties.add("UserTokens", tokens);
        JsonObject xstsRequest = new JsonObject();
        xstsRequest.add("Properties", xstsProperties);
        xstsRequest.addProperty("RelyingParty", "rp://api.minecraftservices.com/");
        xstsRequest.addProperty("TokenType", "JWT");
        JsonObject xsts = postJson("https://xsts.auth.xboxlive.com/xsts/authorize", xstsRequest);
        JsonObject claims = xsts.getAsJsonObject("DisplayClaims").getAsJsonArray("xui").get(0).getAsJsonObject();
        String userHash = claims.get("uhs").getAsString();
        String xuid = claims.has("xid") ? claims.get("xid").getAsString() : "";
        JsonObject minecraftRequest = new JsonObject();
        minecraftRequest.addProperty("identityToken", "XBL3.0 x=" + userHash + ";" + xsts.get("Token").getAsString());
        JsonObject minecraft = postJson("https://api.minecraftservices.com/authentication/login_with_xbox", minecraftRequest);
        String token = minecraft.get("access_token").getAsString();
        JsonObject entitlements = getAuthorized("https://api.minecraftservices.com/entitlements/mcstore", token);
        if (!entitlements.has("items") || entitlements.getAsJsonArray("items").size() == 0)
            throw new IOException("This Microsoft account has no Minecraft Java Edition entitlement.");
        JsonObject profile = getAuthorized("https://api.minecraftservices.com/minecraft/profile", token);
        return new MinecraftAccount(profile.get("name").getAsString(), profile.get("id").getAsString(), token,
                microsoft.has("refresh_token") ? microsoft.get("refresh_token").getAsString() : "", clientId, xuid,
                Instant.now().plusSeconds(minecraft.get("expires_in").getAsLong()));
    }

    private JsonObject postJson(String url, JsonObject body) throws IOException {
        return post(url, RequestBody.create(JSON, body.toString()), false);
    }
    private JsonObject post(String url, RequestBody body, boolean allowError) throws IOException {
        return transport.execute(new Request.Builder().url(url).header("Accept", "application/json")
                .header("x-xbl-contract-version", "1").post(body).build(), allowError);
    }
    private JsonObject getAuthorized(String url, String token) throws IOException {
        return transport.execute(new Request.Builder().url(url).header("Authorization", "Bearer " + token).build(), false);
    }
    private static JsonObject execute(Request request, boolean allowError) throws IOException {
        try (Response response = LauncherFiles.HTTP.newCall(request).execute()) {
            if (response.body() == null) throw new IOException("Empty authentication response.");
            JsonObject result;
            try { result = JsonParser.parseString(response.body().string()).getAsJsonObject(); }
            catch (RuntimeException e) { throw new IOException("Invalid authentication response (HTTP " + response.code() + ")."); }
            if (!response.isSuccessful() && !(allowError && result.has("error"))) {
                if (result.has("XErr")) {
                    long xboxError = result.get("XErr").getAsLong();
                    if (xboxError == 2148916233L) throw new IOException("Create an Xbox profile for this Microsoft account before signing in.");
                    if (xboxError == 2148916238L) throw new IOException("This child account needs an Xbox family organizer's permission.");
                }
                if (response.code() == 403 && request.url().host().equals("api.minecraftservices.com"))
                    throw new IOException("Minecraft services rejected access. Check that AutoPlug's Microsoft app registration is approved and the account is eligible.");
                if (result.has("error") && result.get("error").isJsonPrimitive()) throw authError(result.get("error").getAsString());
                throw new IOException("Authentication failed (HTTP " + response.code() + "). Check account ownership and Microsoft app registration.");
            }
            return result;
        }
    }
    private static IOException authError(String code) {
        if (code.equals("authorization_declined") || code.equals("access_denied")) return new IOException("Microsoft sign-in was cancelled.");
        if (code.equals("expired_token")) return new IOException("Microsoft sign-in expired. Try again.");
        if (code.equals("invalid_grant")) return new IOException("Microsoft sign-in is required again.");
        // Do not surface remote token-bearing response bodies in logs or dialogs.
        return new IOException("Microsoft authentication failed. Check the registered client ID and try signing in again.");
    }
}
