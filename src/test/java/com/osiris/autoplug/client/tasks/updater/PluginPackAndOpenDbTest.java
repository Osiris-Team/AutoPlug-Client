/*
 * Copyright (c) 2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.tasks.updater;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.osiris.autoplug.client.console.PluginPackInstaller;
import com.osiris.autoplug.client.tasks.updater.plugins.TaskPluginsUpdater;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for #198 (AutoPlug Plugin Packs client installer) and #207 (open/custom plugin database URL & key safety).
 */
class PluginPackAndOpenDbTest {

    @org.junit.jupiter.api.BeforeAll
    static void initLogger() {
        if (!com.osiris.jlib.logger.AL.isStarted) {
            com.osiris.jlib.logger.AL.start();
        }
    }

    @Test
    void searchPacksParsesPublicPackListOverHttp() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            server.createContext("/api/plugin-packs", exchange -> {
                String json = "{\"packs\":["
                        + "{\"id\":\"smp1\",\"name\":\"Survival Core\",\"description\":\"Core plugins\",\"plugins\":[{\"name\":\"EssentialsX\",\"spigotId\":\"9089\"}]},"
                        + "{\"id\":\"pvp2\",\"name\":\"PvP Arena\",\"description\":\"Arena stack\",\"plugins\":[]}"
                        + "]}";
                byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            });
            server.start();

            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
            List<PluginPackInstaller.PackManifest> results = PluginPackInstaller.searchPacks("survival", baseUrl);
            assertEquals(2, results.size());
            assertEquals("smp1", results.get(0).id);
            assertEquals("Survival Core", results.get(0).name);
            assertEquals(1, results.get(0).plugins.size());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void resolvePackUrlBuildsOfficialApiOrAcceptsSafeHttpUrl() {
        assertEquals("https://autoplug.one/api/plugin-packs/ab12cd34",
                PluginPackInstaller.resolvePackUrl("ab12cd34", "https://autoplug.one/"));
        assertEquals("https://autoplug.one/api/plugin-packs/smp_core-1",
                PluginPackInstaller.resolvePackUrl("smp_core-1", "https://autoplug.one"));
        assertEquals("https://selfhosted.example.com/api/plugin-packs/demo1",
                PluginPackInstaller.resolvePackUrl("https://selfhosted.example.com/api/plugin-packs/demo1", "https://autoplug.one/"));

        assertThrows(IllegalArgumentException.class,
                () -> PluginPackInstaller.resolvePackUrl("", "https://autoplug.one/"));
        assertThrows(IllegalArgumentException.class,
                () -> PluginPackInstaller.resolvePackUrl("a", "https://autoplug.one/"));
        assertThrows(IllegalArgumentException.class,
                () -> PluginPackInstaller.resolvePackUrl("../admin", "https://autoplug.one/"));
        assertThrows(IllegalArgumentException.class,
                () -> PluginPackInstaller.resolvePackUrl("file:///etc/passwd", "https://autoplug.one/"));
    }

    @Test
    void buildInstallCommandFollowsSourcePriorityAndRejectsUnsafeInputs() {
        PluginPackInstaller.PackEntry spigot = new PluginPackInstaller.PackEntry(
                "EssentialsX", "9089", "31081", "essentialsx", "EssentialsX/Essentials", "EssentialsX/Essentials", "EssentialsX", null);
        assertEquals(".install plugin spigot 9089", PluginPackInstaller.buildInstallCommandForEntry(spigot));

        PluginPackInstaller.PackEntry modrinth = new PluginPackInstaller.PackEntry(
                "LuckPerms", "0", "0", "Vebnzrzj", "LuckPerms/LuckPerms", null, null, null);
        assertEquals(".install plugin modrinth Vebnzrzj", PluginPackInstaller.buildInstallCommandForEntry(modrinth));

        PluginPackInstaller.PackEntry hangar = new PluginPackInstaller.PackEntry(
                "ViaVersion", null, null, null, "ViaVersion/ViaVersion", null, null, null);
        assertEquals(".install plugin hangar ViaVersion/ViaVersion", PluginPackInstaller.buildInstallCommandForEntry(hangar));

        PluginPackInstaller.PackEntry bukkit = new PluginPackInstaller.PackEntry(
                "WorldEdit", "0", "31043", null, null, null, null, null);
        assertEquals(".install plugin bukkit 31043", PluginPackInstaller.buildInstallCommandForEntry(bukkit));

        PluginPackInstaller.PackEntry github = new PluginPackInstaller.PackEntry(
                "Spark", null, null, null, null, "lucko/spark", "spark-bukkit", null);
        assertEquals(".install plugin github lucko/spark spark-bukkit", PluginPackInstaller.buildInstallCommandForEntry(github));

        PluginPackInstaller.PackEntry directUrl = new PluginPackInstaller.PackEntry(
                "Geyser", null, null, null, null, null, null, "https://download.geysermc.org/v2/projects/geyser/versions/latest/builds/latest/downloads/spigot");
        assertEquals(".install plugin url https://download.geysermc.org/v2/projects/geyser/versions/latest/builds/latest/downloads/spigot",
                PluginPackInstaller.buildInstallCommandForEntry(directUrl));

        PluginPackInstaller.PackEntry byName = new PluginPackInstaller.PackEntry(
                "Vault", null, null, null, null, null, null, null);
        assertEquals(".install plugin Vault", PluginPackInstaller.buildInstallCommandForEntry(byName));

        PluginPackInstaller.PackEntry unsafeUrl = new PluginPackInstaller.PackEntry(
                "Evil", null, null, null, null, null, null, "file:///tmp/evil.jar");
        assertThrows(IllegalArgumentException.class, () -> PluginPackInstaller.buildInstallCommandForEntry(unsafeUrl));

        PluginPackInstaller.PackEntry injectedName = new PluginPackInstaller.PackEntry(
                "Vault\n.stop", null, null, null, null, null, null, null);
        assertThrows(IllegalArgumentException.class, () -> PluginPackInstaller.buildInstallCommandForEntry(injectedName));
    }

    @Test
    void parseManifestAndInstallPackEndToEndOverHttp() throws Exception {
        String payload = "{\n" +
                "  \"id\": \"smp2026\",\n" +
                "  \"name\": \"Modern SMP Core\",\n" +
                "  \"description\": \"Paper SMP starter pack\",\n" +
                "  \"mcVersions\": \"1.21.4\",\n" +
                "  \"serverSoftware\": \"Paper\",\n" +
                "  \"plugins\": [\n" +
                "    {\"name\": \"EssentialsX\", \"spigotId\": \"9089\"},\n" +
                "    {\"name\": \"LuckPerms\", \"modrinthId\": \"Vebnzrzj\"},\n" +
                "    {\"name\": \"BrokenPlugin\", \"nameOnly\": true},\n" +
                "    {\"name\": \"\"}\n" +
                "  ]\n" +
                "}";

        // Verify parseManifest directly
        JsonObject parsedJson = JsonParser.parseString(payload).getAsJsonObject();
        PluginPackInstaller.PackManifest manifest = PluginPackInstaller.parseManifest(parsedJson);
        assertEquals("smp2026", manifest.id);
        assertEquals("Modern SMP Core", manifest.name);
        assertEquals(3, manifest.plugins.size());

        // Spin up ephemeral local HTTP server to verify end-to-end fetch + resilient multi-plugin install
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/plugin-packs/smp2026", exchange -> {
            byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            String url = "http://127.0.0.1:" + port + "/api/plugin-packs/smp2026";
            List<String> executed = new ArrayList<>();
            PluginPackInstaller.InstallSummary summary = PluginPackInstaller.installPack(url, cmd -> {
                executed.add(cmd);
                if (cmd.contains("BrokenPlugin")) {
                    throw new RuntimeException("Simulated install failure");
                }
                return true;
            });

            assertEquals("smp2026", summary.manifest.id);
            assertEquals(2, summary.succeeded);
            assertEquals(1, summary.failed);
            assertEquals(3, executed.size());
            assertEquals(".install plugin spigot 9089", executed.get(0));
            assertEquals(".install plugin modrinth Vebnzrzj", executed.get(1));
            assertEquals(".install plugin BrokenPlugin", executed.get(2));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void webDatabaseUrlResolutionAndServerKeyIsolation() {
        assertEquals("https://autoplug.one/api/minecraft-plugin-details",
                TaskPluginsUpdater.resolveWebDatabaseUrl(null, "https://autoplug.one/"));
        assertEquals("https://autoplug.one/api/minecraft-plugin-details",
                TaskPluginsUpdater.resolveWebDatabaseUrl("   ", "https://autoplug.one"));
        assertEquals("https://plugins.mycommunity.net/api/minecraft-plugin-details",
                TaskPluginsUpdater.resolveWebDatabaseUrl("https://plugins.mycommunity.net/api/minecraft-plugin-details", "https://autoplug.one/"));

        assertThrows(IllegalArgumentException.class,
                () -> TaskPluginsUpdater.resolveWebDatabaseUrl("file:///etc/passwd", "https://autoplug.one/"));
        assertThrows(IllegalArgumentException.class,
                () -> TaskPluginsUpdater.resolveWebDatabaseUrl("ftp://plugins.example.com/db", "https://autoplug.one/"));
        assertThrows(IllegalArgumentException.class,
                () -> TaskPluginsUpdater.resolveWebDatabaseUrl("not a url", "https://autoplug.one/"));

        // Server key MUST only be sent to the exact official AutoPlug-Web host + scheme + port
        assertTrue(TaskPluginsUpdater.shouldSendServerKey(
                "https://autoplug.one/api/minecraft-plugin-details", "https://autoplug.one/"));
        assertFalse(TaskPluginsUpdater.shouldSendServerKey(
                "https://plugins.mycommunity.net/api/minecraft-plugin-details", "https://autoplug.one/"));
        assertFalse(TaskPluginsUpdater.shouldSendServerKey(
                "https://autoplug.one.attacker.tld/api/minecraft-plugin-details", "https://autoplug.one/"));
        assertFalse(TaskPluginsUpdater.shouldSendServerKey(
                "http://autoplug.one/api/minecraft-plugin-details", "https://autoplug.one/"));
        assertFalse(TaskPluginsUpdater.shouldSendServerKey(
                "https://autoplug.one:8443/api/minecraft-plugin-details", "https://autoplug.one/"));
    }
}
