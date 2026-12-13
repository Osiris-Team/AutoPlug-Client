package com.osiris.autoplug.client.launcher;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import okhttp3.Request;
import okio.Buffer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class MicrosoftLoopbackAuthTest {
    private static final String TEST_CLIENT_ID = "12345678-1234-1234-1234-123456789abc";

    @Test void defaultAutoPlugClientIdIsBundledAndOverridable() {
        assertEquals("d6fd3b07-a3b4-401f-afe8-b77ae1ac98e3", MicrosoftAccountService.DEFAULT_CLIENT_ID);
        assertEquals("custom-id-1234", MicrosoftAccountService.resolveClientId("  custom-id-1234  "));
        String resolved = MicrosoftAccountService.resolveClientId("");
        assertNotNull(resolved);
        assertFalse(resolved.isEmpty());
    }

    @Test void pkceS256MatchesRfc7636Vector() {
        // RFC 7636 Appendix B test vector
        String verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", MicrosoftAccountService.pkceS256(verifier));
    }

    @Test void loopbackAuthRejectsBadStateThenCompletesFullExchange() throws Exception {
        AtomicReference<String> capturedTokenBody = new AtomicReference<>();
        MicrosoftAccountService service = new MicrosoftAccountService((request, allowError) -> {
            String url = request.url().toString();
            if (url.endsWith("/token")) {
                capturedTokenBody.set(bodyString(request));
                JsonObject res = new JsonObject();
                res.addProperty("access_token", "ms-access-token");
                res.addProperty("refresh_token", "ms-refresh-token");
                return res;
            }
            if (url.contains("user.auth.xboxlive.com")) {
                JsonObject res = new JsonObject();
                res.addProperty("Token", "xbl-token");
                return res;
            }
            if (url.contains("xsts.auth.xboxlive.com")) {
                JsonObject res = new JsonObject();
                res.addProperty("Token", "xsts-token");
                JsonObject xui = new JsonObject();
                xui.addProperty("uhs", "user-hash");
                xui.addProperty("xid", "xuid-99");
                JsonArray arr = new JsonArray(); arr.add(xui);
                JsonObject dc = new JsonObject(); dc.add("xui", arr);
                res.add("DisplayClaims", dc);
                return res;
            }
            if (url.contains("login_with_xbox")) {
                JsonObject res = new JsonObject();
                res.addProperty("access_token", "mc-jwt-token");
                res.addProperty("expires_in", 86400);
                return res;
            }
            if (url.contains("entitlements/mcstore")) {
                JsonObject res = new JsonObject();
                JsonArray items = new JsonArray();
                JsonObject game = new JsonObject(); game.addProperty("name", "game_minecraft");
                items.add(game);
                res.add("items", items);
                return res;
            }
            if (url.contains("minecraft/profile")) {
                JsonObject res = new JsonObject();
                res.addProperty("name", "LoopbackSteve");
                res.addProperty("id", "0123456789abcdef0123456789abcdef");
                return res;
            }
            throw new IOException("Unexpected URL: " + url);
        });

        try (MicrosoftAccountService.LoopbackLogin login = service.beginLoopbackLogin(TEST_CLIENT_ID)) {
            assertTrue(login.port > 0);
            assertTrue(login.redirectUri.startsWith("http://127.0.0.1:" + login.port + "/callback"));
            assertTrue(login.authorizationUrl.contains("response_type=code"));
            assertTrue(login.authorizationUrl.contains("code_challenge_method=S256"));
            assertTrue(login.authorizationUrl.contains("prompt=select_account"));

            ExecutorService exec = Executors.newSingleThreadExecutor();
            try {
                Future<MinecraftAccount> future = exec.submit(() -> service.completeLoopbackLogin(login, 10));

                // 1. CSRF state mismatch must return 400 and NOT complete login
                HttpURLConnection badState = (HttpURLConnection) new URL(login.redirectUri + "?code=EVIL&state=wrong-state").openConnection();
                assertEquals(400, badState.getResponseCode());
                badState.disconnect();
                assertFalse(future.isDone());

                // 2. Valid callback with matching state must return 200 HTML and complete token exchange
                HttpURLConnection ok = (HttpURLConnection) new URL(login.redirectUri + "?code=AUTH_CODE_42&state=" + login.state).openConnection();
                assertEquals(200, ok.getResponseCode());
                assertTrue(ok.getContentType().contains("text/html"));
                ok.disconnect();

                MinecraftAccount account = future.get();
                assertEquals("LoopbackSteve", account.username);
                assertEquals("0123456789abcdef0123456789abcdef", account.uuid);
                assertFalse(account.offline);
                String body = capturedTokenBody.get();
                assertNotNull(body);
                assertTrue(body.contains("grant_type=authorization_code"));
                assertTrue(body.contains("code=AUTH_CODE_42"));
                assertTrue(body.contains("code_verifier="));
            } finally {
                exec.shutdownNow();
            }
        }
    }

    @Test void loopbackAuthAccessDeniedThrowsCancelledError() throws Exception {
        MicrosoftAccountService service = new MicrosoftAccountService((req, allow) -> {
            throw new IOException("Should not call token endpoint on access_denied");
        });
        try (MicrosoftAccountService.LoopbackLogin login = service.beginLoopbackLogin(TEST_CLIENT_ID)) {
            ExecutorService exec = Executors.newSingleThreadExecutor();
            try {
                Future<MinecraftAccount> future = exec.submit(() -> service.completeLoopbackLogin(login, 10));
                HttpURLConnection denied = (HttpURLConnection) new URL(login.redirectUri + "?error=access_denied&state=" + login.state).openConnection();
                assertEquals(200, denied.getResponseCode());
                denied.disconnect();

                Exception ex = assertThrows(Exception.class, future::get);
                assertTrue(ex.getCause().getMessage().toLowerCase().contains("cancelled"));
            } finally {
                exec.shutdownNow();
            }
        }
    }

    private static String bodyString(Request request) throws IOException {
        Buffer buf = new Buffer();
        if (request.body() != null) request.body().writeTo(buf);
        return buf.readString(StandardCharsets.UTF_8);
    }
}
