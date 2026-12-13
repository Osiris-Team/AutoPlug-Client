package com.osiris.autoplug.client.tasks.updater;

import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import com.osiris.autoplug.client.console.Commands;
import com.osiris.autoplug.client.console.DependencyResolver;
import com.osiris.autoplug.client.console.InstallUrlParser;
import com.osiris.autoplug.client.tasks.CustomTasksRunner;
import com.osiris.autoplug.client.tasks.PerformanceBooster;
import com.osiris.autoplug.client.tasks.updater.datapacks.TaskDatapacksUpdater;
import com.osiris.autoplug.client.tasks.updater.plugins.MinecraftPlugin;
import com.osiris.autoplug.client.tasks.updater.search.*;
import com.osiris.autoplug.client.tasks.updater.search.bukkit.BukkitSearchById;
import com.osiris.autoplug.client.tasks.updater.search.spigot.SpigotSearchById;
import com.osiris.autoplug.client.utils.MaliciousJarScanner;
import com.osiris.autoplug.client.utils.UtilsCrypto;
import com.sun.net.httpserver.HttpServer;
import io.github.projectunified.mcserverupdater.UpdateBuilder;
import io.github.projectunified.mcserverupdater.updater.SpigotUpdater;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for #244, #256, #115, #222, #258, #237, #245, #76, #16, #199, #164, #197, #141, #155, #62.
 */
class NewProvidersAndCommandsTest {

    @org.junit.jupiter.api.BeforeAll
    static void initLogger() throws Exception {
        com.osiris.autoplug.client.UtilsTest.init();
    }

    @Test
    void issue244StrictVersionCompatibilityForSpigotAndBukkit() throws Exception {
        assertTrue(VersionCompatibility.isCompatible("1.20.4", List.of("1.19", "1.20")));
        assertFalse(VersionCompatibility.isCompatible("1.21.1", List.of("1.19", "1.20")));
        assertTrue(VersionCompatibility.isCompatible("1.20.4", List.of("1.19-1.21")));
        assertTrue(VersionCompatibility.isCompatible("1.21.1", Collections.emptyList())); // missing metadata allowed

        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/resources/100/versions", ex -> respond(ex, "[{\"name\":\"2.0.0\"}]"));
        server.createContext("/resources/100", ex -> respond(ex,
                "{\"premium\":false,\"file\":{\"type\":\".jar\",\"url\":\"dl\"},\"testedVersions\":[\"1.19\",\"1.20\"]}"));
        server.createContext("/resources/101/versions", ex -> respond(ex, "[{\"name\":\"2.0.0\"}]"));
        server.createContext("/resources/101", ex -> respond(ex,
                "{\"premium\":false,\"file\":{\"type\":\".jar\",\"url\":\"dl\"}}"));
        server.createContext("/servermods/files", ex -> respond(ex,
                "[{\"name\":\"Plugin 1.5.0\",\"fileName\":\"P-1.5.0.jar\",\"downloadUrl\":\"http://x/1.5.0.jar\",\"gameVersion\":\"1.20.4\"},"
                        + "{\"name\":\"Plugin 2.0.0\",\"fileName\":\"P-2.0.0.jar\",\"downloadUrl\":\"http://x/2.0.0.jar\",\"gameVersion\":\"1.21.4\"}]"));
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            MinecraftPlugin pl = new MinecraftPlugin(null, "TestPl", "1.0.0", "Auth", 100, 500, null);
            SpigotSearchById spigot = new SpigotSearchById(base);

            // Incompatible with 1.21.1 under strict check -> skipped (UP_TO_DATE)
            assertEquals(SearchResult.Type.UP_TO_DATE, spigot.search(pl, "1.21.1", true).type);
            // Compatible with 1.20.4 -> UPDATE_AVAILABLE
            assertEquals(SearchResult.Type.UPDATE_AVAILABLE, spigot.search(pl, "1.20.4", true).type);
            // Missing testedVersions metadata -> allowed even in strict mode
            pl.setSpigotId(101);
            assertEquals(SearchResult.Type.UPDATE_AVAILABLE, spigot.search(pl, "1.21.1", true).type);

            // Bukkit strict check selects 1.5.0 (compatible with 1.20.4) instead of 2.0.0 (1.21.4)
            BukkitSearchById bukkit = new BukkitSearchById(base);
            SearchResult bRes = bukkit.search(pl, "1.20.4", true);
            assertEquals(SearchResult.Type.UPDATE_AVAILABLE, bRes.type);
            assertEquals("1.5.0", bRes.latestVersion);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void issue256HangarSearchFetchesCompatiblePaperVersion() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/projects/ViaVersion/versions", ex -> respond(ex,
                "{\"result\":["
                        + "{\"name\":\"5.1.0\",\"platformDependencies\":{\"PAPER\":[\"1.21.4\"]},"
                        + "\"downloads\":{\"PAPER\":{\"downloadUrl\":\"https://hangar.papermc.io/dl/5.1.0.jar\",\"fileInfo\":{\"name\":\"ViaVersion-5.1.0.jar\"}}}},"
                        + "{\"name\":\"5.0.0\",\"platformDependencies\":{\"PAPER\":[\"1.20.4\"]},"
                        + "\"downloads\":{\"PAPER\":{\"downloadUrl\":\"https://hangar.papermc.io/dl/5.0.0.jar\",\"fileInfo\":{\"name\":\"ViaVersion-5.0.0.jar\"}}}}"
                        + "]}"));
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            MinecraftPlugin pl = new MinecraftPlugin(null, "ViaVersion", "4.9.0", "Via", 0, 0, null);
            pl.hangarId = "ViaVersion/ViaVersion";

            SearchResult strictRes = new HangarSearch(base).search(pl, "paper", "1.20.4", true);
            assertEquals(SearchResult.Type.UPDATE_AVAILABLE, strictRes.type);
            assertEquals("5.0.0", strictRes.latestVersion);
            assertEquals("https://hangar.papermc.io/dl/5.0.0.jar", strictRes.downloadUrl);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void issue115MavenSearchResolvesEngineHubSnapshotsAndReleases() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/repo/com/sk89q/worldguard/worldguard-bukkit/7.0.7-SNAPSHOT/maven-metadata.xml", ex -> respond(ex,
                "<metadata><groupId>com.sk89q.worldguard</groupId><artifactId>worldguard-bukkit</artifactId><version>7.0.7-SNAPSHOT</version>"
                        + "<versioning><snapshot><timestamp>20261201.120000</timestamp><buildNumber>42</buildNumber></snapshot>"
                        + "<snapshotVersions><snapshotVersion><extension>jar</extension><value>7.0.7-20261201.120000-42</value></snapshotVersion></snapshotVersions></versioning></metadata>"));
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/repo";
            SearchResult res = new MavenSearch().search(base, "com.sk89q.worldguard", "worldguard-bukkit", "7.0.7-SNAPSHOT", "7.0.6");
            assertEquals(SearchResult.Type.UPDATE_AVAILABLE, res.type);
            assertTrue(res.downloadUrl.endsWith("/worldguard-bukkit-7.0.7-20261201.120000-42.jar"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void issue222CustomCheckUrlSupportsBlobBuildsAndStaticBuildsJson() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/builds/TheBusyBiscuit/Slimefun4/master/builds.json", ex -> respond(ex,
                "{\"1100\":{\"status\":\"SUCCESS\",\"target\":\"Slimefun4-1100.jar\"},"
                        + "\"1101\":{\"status\":\"FAILURE\",\"target\":\"Slimefun4-1101.jar\"}}"));
        server.createContext("/api/builds/Slimefun4/Dev", ex -> respond(ex,
                "{\"success\":true,\"data\":{\"Dev\":["
                        + "{\"buildId\":1159,\"fileDownloadUrl\":\"https://blob.build/dl/Slimefun4/Dev/1159.jar\"},"
                        + "{\"buildId\":1160,\"fileDownloadUrl\":\"https://blob.build/dl/Slimefun4/Dev/1160.jar\"}"
                        + "]}}"));
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            SearchResult staticRes = new CustomCheckURL().doCustomCheck(
                    base + "/builds/TheBusyBiscuit/Slimefun4/master/builds.json", "1050");
            assertEquals(SearchResult.Type.UPDATE_AVAILABLE, staticRes.type);
            assertEquals("1100", staticRes.latestVersion);
            assertTrue(staticRes.downloadUrl.endsWith("/Slimefun4-1100.jar"));

            SearchResult blobRes = new CustomCheckURL().doCustomCheck(base + "/api/builds/Slimefun4/Dev", "1159");
            assertEquals(SearchResult.Type.UPDATE_AVAILABLE, blobRes.type);
            assertEquals("1160", blobRes.latestVersion);
            assertEquals("https://blob.build/dl/Slimefun4/Dev/1160.jar", blobRes.downloadUrl);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void issue258GithubSearchAutoCascadesToWorkflowArtifacts() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        // Simulate a repo with NO GitHub Releases (404) -> GithubSearch must cascade automatically to Actions
        server.createContext("/repos/MaxMaeder/DriveBackupV2/releases/latest", ex -> {
            ex.sendResponseHeaders(404, -1);
            ex.close();
        });
        server.createContext("/repos/MaxMaeder/DriveBackupV2/actions/runs", ex -> respond(ex,
                "{\"workflow_runs\":[{\"id\":999}]}"));
        server.createContext("/repos/MaxMaeder/DriveBackupV2/actions/runs/999/artifacts", ex -> respond(ex,
                "{\"artifacts\":[{\"id\":100,\"name\":\"DriveBackupV2\",\"expired\":true,\"archive_download_url\":\"http://expired\"},"
                        + "{\"id\":200,\"name\":\"DriveBackupV2\",\"expired\":false,\"archive_download_url\":\"http://dl/artifact-200.zip\"}]}"));
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            SearchResult res = new GithubSearch(base, "ghp_tok")
                    .search("MaxMaeder/DriveBackupV2", "DriveBackupV2", "150", "latest");
            assertEquals(SearchResult.Type.UPDATE_AVAILABLE, res.type);
            assertEquals(200L, res.githubActionsArtifactId);
            assertEquals(".zip", res.downloadType);
            assertEquals("http://dl/artifact-200.zip", res.downloadUrl);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void issue237InstallUrlParserHandlesDirectAndPlatformUrls() {
        assertEquals(InstallUrlParser.SourceType.DIRECT_JAR,
                InstallUrlParser.parse("https://example.com/downloads/MyPlugin-1.0.jar").type);
        InstallUrlParser.ParsedUrl sp = InstallUrlParser.parse("https://www.spigotmc.org/resources/essentialsx.9089/");
        assertEquals(InstallUrlParser.SourceType.SPIGOT, sp.type);
        assertEquals("9089", sp.identifier);

        InstallUrlParser.ParsedUrl mr = InstallUrlParser.parse("https://modrinth.com/plugin/viaversion");
        assertEquals(InstallUrlParser.SourceType.MODRINTH, mr.type);
        assertEquals("viaversion", mr.identifier);

        InstallUrlParser.ParsedUrl hg = InstallUrlParser.parse("https://hangar.papermc.io/PaperMC/EssentialsX");
        assertEquals(InstallUrlParser.SourceType.HANGAR, hg.type);
        assertEquals("EssentialsX", hg.identifier);

        InstallUrlParser.ParsedUrl gh = InstallUrlParser.parse("https://github.com/EssentialsX/Essentials");
        assertEquals(InstallUrlParser.SourceType.GITHUB, gh.type);
        assertEquals("EssentialsX/Essentials", gh.identifier);

        assertThrows(IllegalArgumentException.class,
                () -> InstallUrlParser.parse("https://example.com/not-a-jar.zip"));
    }

    @Test
    void issue245DependencyResolverExtractsPluginAndModDeps(@TempDir Path tempDir) throws Exception {
        File pluginJar = tempDir.resolve("MyPlugin.jar").toFile();
        PluginAndUpdaterFixesTest.createZip(pluginJar, Map.of(
                "plugin.yml", "name: MyPlugin\nversion: 1.0\ndepend: [Vault, ProtocolLib]\n"
        ));
        assertEquals(List.of("Vault", "ProtocolLib"), DependencyResolver.getRequiredPluginDependencies(pluginJar));

        File fabricJar = tempDir.resolve("MyMod.jar").toFile();
        PluginAndUpdaterFixesTest.createZip(fabricJar, Map.of(
                "fabric.mod.json", "{\"id\":\"mymod\",\"depends\":{\"fabricloader\":\">=0.15\",\"minecraft\":\"1.20.4\",\"fabric-api\":\"*\",\"cloth-config\":\"*\"}}"
        ));
        assertEquals(List.of("fabric-api", "cloth-config"), DependencyResolver.getRequiredModDependencies(fabricJar));
    }

    @Test
    void issue76ManualUpdateMovesAndReplacesDownloadedPlugins(@TempDir Path tempDir) throws Exception {
        File downloads = tempDir.resolve("downloads").toFile();
        File plugins = tempDir.resolve("plugins").toFile();
        assertTrue(downloads.mkdirs());
        assertTrue(plugins.mkdirs());

        File oldJar = new File(plugins, "Demo-1.0.jar");
        File newJar = new File(downloads, "Demo-2.0.jar");
        PluginAndUpdaterFixesTest.createZip(oldJar, Map.of("plugin.yml", "name: Demo\nversion: 1.0\nauthor: Me\n"));
        PluginAndUpdaterFixesTest.createZip(newJar, Map.of("plugin.yml", "name: Demo\nversion: 2.0\nauthor: Me\n"));

        int applied = Commands.applyManualPluginUpdates(downloads, plugins);
        assertEquals(1, applied);
        assertFalse(oldJar.exists());
        assertFalse(newJar.exists());
        assertTrue(new File(plugins, "Demo-2.0.jar").isFile());
    }

    @Test
    void issue16MaliciousJarScannerScoresCleanVsSuspiciousJars(@TempDir Path tempDir) throws Exception {
        // Build a clean jar containing a simple harmless class (this test class isn't harmless, use StringComparator!)
        File cleanJar = tempDir.resolve("clean.jar").toFile();
        packClassIntoJar(cleanJar, com.osiris.autoplug.client.utils.StringComparator.class);

        // Build a suspicious jar containing CustomTasksRunner (uses ProcessBuilder!)
        File riskyJar = tempDir.resolve("risky.jar").toFile();
        packClassIntoJar(riskyJar, CustomTasksRunner.class);

        MaliciousJarScanner scanner = new MaliciousJarScanner();
        MaliciousJarScanner.JarScanReport cleanReport = scanner.scanJar(cleanJar);
        MaliciousJarScanner.JarScanReport riskyReport = scanner.scanJar(riskyJar);

        assertEquals(100, cleanReport.safetyScore);
        assertTrue(riskyReport.safetyScore < cleanReport.safetyScore);
        assertTrue(riskyReport.findings.stream().anyMatch(f -> "PROCESS_EXEC".equals(f.ruleId)));
    }

    @Test
    void issue199And164And197And141And155And62(@TempDir Path tempDir) throws Exception {
        // #199: skips missing script file cleanly
        int ran = CustomTasksRunner.runCommands("TEST", List.of("./does-not-exist-script.sh"), tempDir.toFile(), 10);
        assertEquals(0, ran);

        // #164: performance booster rules
        Set<Long> protectedPids = Set.of(42L);
        assertFalse(PerformanceBooster.shouldKill(new PerformanceBooster.ProcessDescriptor(42L, "chrome.exe", "user"),
                protectedPids, true, List.of("chrome"), List.of(), true));
        assertFalse(PerformanceBooster.shouldKill(new PerformanceBooster.ProcessDescriptor(99L, "svchost.exe", "NT AUTHORITY\\SYSTEM"),
                protectedPids, true, List.of(), List.of(), true));
        assertTrue(PerformanceBooster.shouldKill(new PerformanceBooster.ProcessDescriptor(100L, "chrome.exe", "player"),
                protectedPids, false, List.of("chrome"), List.of("java"), true));
        assertFalse(PerformanceBooster.shouldKill(new PerformanceBooster.ProcessDescriptor(101L, "java.exe", "player"),
                protectedPids, true, List.of(), List.of("java"), true));

        // #197: local git bin discovery & PATH injection
        File gitBin = tempDir.resolve("autoplug/system/git/bin").toFile();
        assertTrue(gitBin.mkdirs());
        assertTrue(new File(gitBin, "git").createNewFile());
        ProcessBuilder pb = new ProcessBuilder("echo");
        assertTrue(SpigotUpdater.configureLocalGitPath(pb, tempDir.resolve("autoplug/system/git").toFile()));
        String pathVal = pb.environment().entrySet().stream()
                .filter(e -> e.getKey().equalsIgnoreCase("PATH"))
                .map(Map.Entry::getValue).findFirst().orElse("");
        assertTrue(pathVal.contains(gitBin.getAbsolutePath()));

        // #141 & #155: registered upstream MCServerUpdater loaders + PocketMine
        Set<String> names = UpdateBuilder.getUpdaterNames();
        assertTrue(names.contains("pocketmine"));
        assertTrue(names.contains("forge"));
        assertTrue(names.contains("forge-recommended"));
        assertTrue(names.contains("neoforge"));
        assertTrue(names.contains("quilt"));
        assertTrue(names.contains("dashspigot"));
        assertTrue(com.osiris.autoplug.client.tasks.updater.server.TaskServerUpdater.isInstallerBasedServerSoftware("forge"));
        assertTrue(com.osiris.autoplug.client.tasks.updater.server.TaskServerUpdater.isInstallerBasedServerSoftware("neoforge"));
        assertTrue(com.osiris.autoplug.client.tasks.updater.server.TaskServerUpdater.isInstallerBasedServerSoftware("quilt"));
        assertFalse(com.osiris.autoplug.client.tasks.updater.server.TaskServerUpdater.isInstallerBasedServerSoftware("paper"));

        // #62: datapack validation & SHA-1 comparison
        File dpZip = tempDir.resolve("cool-datapack.zip").toFile();
        PluginAndUpdaterFixesTest.createZip(dpZip, Map.of("pack.mcmeta", "{\"pack\":{\"pack_format\":48,\"description\":\"test\"}}"));
        assertTrue(TaskDatapacksUpdater.isValidDatapackZip(dpZip));
        String sha1 = UtilsCrypto.fastSHA1(dpZip);
        JsonArray releases = JsonParser.parseString(
                "[{\"version_number\":\"1.0.0\",\"files\":[{\"filename\":\"dp.zip\",\"url\":\"http://x/dp.zip\",\"primary\":true,\"hashes\":{\"sha1\":\"" + sha1 + "\"}}]}]"
        ).getAsJsonArray();
        assertEquals(SearchResult.Type.UP_TO_DATE, TaskDatapacksUpdater.selectDatapackZip(releases, dpZip).type);
    }

    private static void respond(com.sun.net.httpserver.HttpExchange ex, String body) throws java.io.IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.sendResponseHeaders(200, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static void packClassIntoJar(File jarFile, Class<?> clazz) throws Exception {
        String resource = clazz.getName().replace('.', '/') + ".class";
        try (InputStream in = clazz.getClassLoader().getResourceAsStream(resource);
             ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(jarFile))) {
            assertNotNull(in);
            zos.putNextEntry(new ZipEntry(resource));
            zos.write(in.readAllBytes());
            zos.closeEntry();
        }
    }
}
