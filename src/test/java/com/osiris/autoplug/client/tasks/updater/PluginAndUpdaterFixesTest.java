package com.osiris.autoplug.client.tasks.updater;

import com.osiris.autoplug.client.Server;
import com.osiris.autoplug.client.tasks.scheduler.RestartPlayerGuard;
import com.osiris.autoplug.client.tasks.updater.plugins.MinecraftPlugin;
import com.osiris.autoplug.client.tasks.updater.plugins.TaskPluginDownload;
import com.osiris.autoplug.client.tasks.updater.plugins.TaskPluginsUpdater;
import com.osiris.autoplug.client.tasks.updater.search.CustomDownloadUrlChecker;
import com.osiris.autoplug.client.tasks.updater.search.GithubSearch;
import com.osiris.autoplug.client.tasks.updater.search.SearchResult;
import com.osiris.autoplug.client.tasks.updater.search.spigot.SpigotSearchByAuthor;
import com.osiris.autoplug.client.tasks.updater.self.TaskSelfUpdater;
import com.osiris.autoplug.client.utils.UtilsEnvironment;
import com.osiris.autoplug.client.utils.UtilsMinecraft;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for #196, #61, #220, #55, #118/#305, #137, #157, #192, #146, #227.
 */
class PluginAndUpdaterFixesTest {

    @org.junit.jupiter.api.BeforeAll
    static void initLogger() throws Exception {
        com.osiris.autoplug.client.UtilsTest.init();
    }

    @Test
    void issue196AllowsNullAuthorInPluginYmlAndVelocityJson(@TempDir Path tempDir) throws Exception {
        File pluginsDir = tempDir.toFile();
        // Bukkit plugin.yml without author
        createZip(new File(pluginsDir, "NoAuthorBukkit.jar"), Map.of(
                "plugin.yml", "name: NoAuthorBukkit\nversion: 1.2.3\nmain: com.example.Main\n"
        ));
        // Velocity velocity-plugin.json without author or authors
        createZip(new File(pluginsDir, "NoAuthorVelocity.jar"), Map.of(
                "velocity-plugin.json", "{\"id\":\"noauthorvel\",\"name\":\"NoAuthorVelocity\",\"version\":\"2.0.0\"}"
        ));

        List<MinecraftPlugin> plugins = new UtilsMinecraft().getPlugins(pluginsDir);
        assertEquals(2, plugins.size());
        for (MinecraftPlugin pl : plugins) {
            assertNull(pl.getAuthor());
            assertFalse(TaskPluginsUpdater.hasConfiguredSource(pl));
            pl.setSpigotId(12345);
            assertTrue(TaskPluginsUpdater.hasConfiguredSource(pl));
        }

        // SpigotSearchByAuthor should return RESOURCE_NOT_FOUND cleanly instead of throwing on null author
        MinecraftPlugin nullAuthorPl = new MinecraftPlugin(null, "Foo", "1.0", null, 0, 0, null);
        SearchResult sr = new SpigotSearchByAuthor().search(nullAuthorPl);
        assertEquals(SearchResult.Type.RESOURCE_NOT_FOUND, sr.type);
    }

    @Test
    void issue61CustomProfileOverridesGlobalProfile() {
        assertEquals("NOTIFY", TaskPluginsUpdater.resolveEffectiveProfile("NOTIFY", "AUTOMATIC", null));
        assertEquals("MANUAL", TaskPluginsUpdater.resolveEffectiveProfile("manual", "AUTOMATIC", null));
        assertEquals("AUTOMATIC", TaskPluginsUpdater.resolveEffectiveProfile(null, "AUTOMATIC", null));
        assertEquals("NOTIFY", TaskPluginsUpdater.resolveEffectiveProfile("INVALID", "NOTIFY", null));
        // Explicit command override (e.g. .update plugins) takes precedence
        assertEquals("AUTOMATIC", TaskPluginsUpdater.resolveEffectiveProfile("NOTIFY", "NOTIFY", "AUTOMATIC"));
    }

    @Test
    void issue220SkipsRecentlyUpdatedPluginJars(@TempDir Path tempDir) throws Exception {
        File jar = tempDir.resolve("Recent.jar").toFile();
        assertTrue(jar.createNewFile());
        long now = System.currentTimeMillis();
        jar.setLastModified(now - 2 * 3600_000L); // 2 hours ago

        assertTrue(TaskPluginsUpdater.isRecentlyUpdated(jar, 12, now));
        assertFalse(TaskPluginsUpdater.isRecentlyUpdated(jar, 1, now));
        assertFalse(TaskPluginsUpdater.isRecentlyUpdated(jar, 0, now));
    }

    @Test
    void issue55RelativizesJarPathsInCyrillicDirectories(@TempDir Path tempDir) {
        File cyrillicDir = tempDir.resolve("Привет").toFile();
        assertTrue(cyrillicDir.mkdirs());
        File serverJar = new File(cyrillicDir, "Привет.jar");

        assertEquals("Привет.jar", Server.formatServerJarArgument(serverJar, cyrillicDir));
        List<String> cmds = new ArrayList<>(Arrays.asList("java", "-Xmx2G", "-jar", serverJar.getAbsolutePath(), "--nogui"));
        Server.relativizeJarArgs(cmds, cyrillicDir);
        assertEquals("Привет.jar", cmds.get(3));
    }

    @Test
    void issue118And305PanelDetectionAndRestartModes(@TempDir Path tempDir) throws Exception {
        UtilsEnvironment env = new UtilsEnvironment();
        assertTrue(env.isManagedPanelEnvironment(Map.of("P_SERVER_UUID", "abc")));
        assertTrue(env.isManagedPanelEnvironment(Map.of("PUFFERPANEL_SERVER", "1")));
        assertTrue(env.isManagedPanelEnvironment(Map.of("PELICAN_SERVER", "1")));
        assertFalse(env.isManagedPanelEnvironment(Map.of("HOME", "/root")));

        // AUTO on Pterodactyl/Panel exits non-zero so panel restarts container (issue #305)
        assertEquals(TaskSelfUpdater.RestartAction.PANEL_IN_PLACE_EXIT_NON_ZERO,
                TaskSelfUpdater.resolveRestartAction("AUTO", true));
        assertEquals(TaskSelfUpdater.RestartAction.LOCAL_SPAWN,
                TaskSelfUpdater.resolveRestartAction("AUTO", false));
        assertEquals(TaskSelfUpdater.RestartAction.LOCAL_SPAWN,
                TaskSelfUpdater.resolveRestartAction("LOCAL", true));
        assertEquals(TaskSelfUpdater.RestartAction.PANEL_IN_PLACE_EXIT_ZERO,
                TaskSelfUpdater.resolveRestartAction("PANEL_EXIT_ZERO", true));

        File renamedJar = tempDir.resolve("server.jar").toFile();
        assertTrue(renamedJar.createNewFile());
        assertEquals(renamedJar, TaskSelfUpdater.resolveCurrentJarTarget(renamedJar, "./AutoPlug-Client.jar"));
    }

    @Test
    void issue137RestartPlayerGuardSkipAndDelay() throws Exception {
        // SKIP when players online
        assertFalse(RestartPlayerGuard.awaitOrAllowRestart("SKIP", 1, () -> 3, () -> true, ms -> {}));
        // SKIP when empty -> allowed
        assertTrue(RestartPlayerGuard.awaitOrAllowRestart("SKIP", 1, () -> 0, () -> true, ms -> {}));
        // RESTART always allowed
        assertTrue(RestartPlayerGuard.awaitOrAllowRestart("RESTART", 1, () -> 5, () -> true, ms -> {}));
        // DELAY waits until player count drops to 0
        AtomicInteger calls = new AtomicInteger(0);
        assertTrue(RestartPlayerGuard.awaitOrAllowRestart("DELAY", 1,
                () -> calls.getAndIncrement() < 2 ? 2 : 0, () -> true, ms -> {}));
        assertEquals(3, calls.get());
        // DELAY aborts if server stops while waiting
        assertFalse(RestartPlayerGuard.awaitOrAllowRestart("DELAY", 1, () -> 2, () -> false, ms -> {}));
    }

    @Test
    void issue157And192And146GithubTokenReleaseTypeAndZipExtraction(@TempDir Path tempDir) throws Exception {
        AtomicReference<String> receivedAuth = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/repos/Owner/Towny/releases", ex -> {
            receivedAuth.set(ex.getRequestHeaders().getFirst("Authorization"));
            String json = "["
                    + "{\"tag_name\":\"0.100.2.0-pre1\",\"draft\":false,\"prerelease\":true,"
                    + "\"assets\":[{\"name\":\"Towny-0.100.2.0-PRE1.jar\",\"browser_download_url\":\"https://example.com/Towny-pre.jar\"}]},"
                    + "{\"tag_name\":\"0.100.1.0\",\"draft\":false,\"prerelease\":false,"
                    + "\"assets\":[{\"name\":\"Towny-0.100.1.0.zip\",\"browser_download_url\":\"https://example.com/Towny.zip\"}]}"
                    + "]";
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            GithubSearch gs = new GithubSearch(base, "ghp_secret_token");
            // Pre-release selection + case-insensitive asset matching ("towny" vs "Towny-0.100.2.0-PRE1.jar")
            SearchResult res = gs.search("Owner/Towny", "towny", "0.100.1.0", "pre-release");
            assertEquals("Bearer ghp_secret_token", receivedAuth.get());
            assertEquals(SearchResult.Type.UPDATE_AVAILABLE, res.type);
            assertEquals("https://example.com/Towny-pre.jar", res.downloadUrl);
            assertEquals(".jar", res.downloadType);
        } finally {
            server.stop(0);
        }

        // ZIP extraction selecting best matching jar (ignoring -sources.jar and unrelated jars)
        File archive = tempDir.resolve("bundle.zip").toFile();
        createZip(archive, Map.of(
                "TownyChat-0.100.jar", "chat",
                "Towny-0.100-sources.jar", "src",
                "nested/Towny-0.100.jar", "main-plugin"
        ));
        File selected = TaskPluginDownload.extractBestJarFromArchive(archive, tempDir.resolve("out").toFile(), false, "Towny");
        assertEquals("Towny-0.100.jar", selected.getName());

        // Security checks: strict HTTPS GitHub host matching & Zip Slip rejection
        assertTrue(GithubSearch.isTrustedGithubHost("https://api.github.com/repos/Owner/Repo/releases"));
        assertTrue(GithubSearch.isTrustedGithubHost("https://github.com/Owner/Repo/releases/download/v1/a.jar"));
        assertFalse(GithubSearch.isTrustedGithubHost("http://api.github.com/repos/Owner/Repo"));
        assertFalse(GithubSearch.isTrustedGithubHost("https://evil.com/api.github.com/file.jar"));
        assertFalse(GithubSearch.isTrustedGithubHost("https://github.com.evil.com/file.jar"));

        File maliciousZip = tempDir.resolve("zipslip.zip").toFile();
        createZip(maliciousZip, Map.of("../../escape.jar", "bad"));
        assertThrows(SecurityException.class,
                () -> TaskPluginDownload.extractBestJarFromArchive(maliciousZip, tempDir.resolve("out2").toFile(), false, "escape"));
    }

    @Test
    void issue227CustomDownloadUrlHashComparison(@TempDir Path tempDir) throws Exception {
        AtomicReference<byte[]> servedBytes = new AtomicReference<>("jar-v1-bytes".getBytes(StandardCharsets.UTF_8));
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/geyser.jar", ex -> {
            byte[] data = servedBytes.get();
            ex.getResponseHeaders().add("Content-Type", "application/java-archive");
            ex.sendResponseHeaders(200, data.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(data);
            }
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/geyser.jar";
            File installed = tempDir.resolve("Geyser.jar").toFile();
            Files.write(installed.toPath(), "jar-v1-bytes".getBytes(StandardCharsets.UTF_8));

            CustomDownloadUrlChecker checker = new CustomDownloadUrlChecker();
            SearchResult same = checker.check(url, installed, "1.0");
            assertEquals(SearchResult.Type.UP_TO_DATE, same.type);

            servedBytes.set("jar-v2-updated-bytes".getBytes(StandardCharsets.UTF_8));
            SearchResult changed = checker.check(url, installed, "1.0");
            assertEquals(SearchResult.Type.UPDATE_AVAILABLE, changed.type);
            assertEquals(url, changed.downloadUrl);
        } finally {
            server.stop(0);
        }
    }

    static void createZip(File dest, Map<String, String> entries) throws Exception {
        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(dest))) {
            for (Map.Entry<String, String> e : entries.entrySet()) {
                zos.putNextEntry(new ZipEntry(e.getKey()));
                zos.write(e.getValue().getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        }
    }
}
