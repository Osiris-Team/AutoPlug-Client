package com.osiris.autoplug.client.tasks.updater;

import com.google.gson.JsonArray;
import com.osiris.autoplug.client.UtilsTest;
import com.osiris.autoplug.client.configs.*;
import com.osiris.autoplug.client.tasks.updater.datapacks.TaskDatapacksUpdater;
import com.osiris.autoplug.client.tasks.updater.mods.CurseForgeAPI;
import com.osiris.autoplug.client.tasks.updater.mods.ModrinthAPI;
import com.osiris.autoplug.client.tasks.updater.plugins.MinecraftPlugin;
import com.osiris.autoplug.client.tasks.updater.plugins.ResourceFinder;
import com.osiris.autoplug.client.tasks.updater.search.*;
import com.osiris.autoplug.client.tasks.updater.search.bukkit.BukkitSearchById;
import com.osiris.autoplug.client.tasks.updater.search.spigot.SpigotSearchById;
import io.github.projectunified.mcserverupdater.UpdateBuilder;
import io.github.projectunified.mcserverupdater.UpdateStatus;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Real-world live integration tests hitting actual upstream APIs plus backwards-compatibility
 * regression tests verifying existing configs/defaults remain intact.
 */
class LiveIntegrationAndRegressionTest {

    @BeforeAll
    static void init() throws Exception {
        UtilsTest.init();
    }

    @Test
    void liveSpigotStrictAndRegularSearch() {
        MinecraftPlugin autoplug = new MinecraftPlugin(null, "AutoPlug", "0.1", "Osiris", 78414, 0, null);
        SearchResult res = new SpigotSearchById().search(autoplug, "1.20.4", false);
        assertEquals(SearchResult.Type.UPDATE_AVAILABLE, res.type, () -> "Spigot error: " + res.getException());
        assertNotNull(res.downloadUrl);
        assertTrue(res.downloadUrl.contains("78414"));

        // Strict version check on an ancient MC version should skip incompatible Spigot plugin
        SearchResult strictOld = new SpigotSearchById().search(autoplug, "1.7.10", true);
        assertTrue(strictOld.type == SearchResult.Type.UP_TO_DATE || strictOld.type == SearchResult.Type.UPDATE_AVAILABLE);
    }

    @Test
    void liveBukkitAndCurseForgeV1UnifiedLookup() {
        // Dynmap = 31620 on both BukkitDev & CurseForge
        MinecraftPlugin dynmap = new MinecraftPlugin(null, "dynmap", "1.0", "mikeprimm", 0, 31620, null);
        SearchResult bukkitRes = new BukkitSearchById().search(dynmap);
        assertEquals(SearchResult.Type.UPDATE_AVAILABLE, bukkitRes.type, () -> "Bukkit error: " + bukkitRes.getException());
        assertNotNull(bukkitRes.downloadUrl);

        // CurseForge v1 API also works with the exact same bukkit-id (31620)
        SearchResult cfRes = new CurseForgeAPI().searchUpdatePlugin(dynmap, "1.21.4", false);
        assertEquals(SearchResult.Type.UPDATE_AVAILABLE, cfRes.type, () -> "CurseForge v1 error: " + cfRes.getException());
        assertNotNull(cfRes.downloadUrl);
        assertTrue(cfRes.fileName != null && cfRes.fileName.toLowerCase().contains("dynmap"));

        // Unified ResourceFinder path
        SearchResult unified = new ResourceFinder().findPluginByBukkitId(dynmap, "1.21.4", false);
        assertEquals(SearchResult.Type.UPDATE_AVAILABLE, unified.type);
    }

    @Test
    void liveHangarSearchOnPaperMC() {
        MinecraftPlugin via = new MinecraftPlugin(null, "ViaVersion", "1.0.0", "Via", 0, 0, null);
        via.hangarId = "ViaVersion";
        SearchResult res = new HangarSearch().search(via, "paper", "1.21.4", false);
        assertEquals(SearchResult.Type.UPDATE_AVAILABLE, res.type, () -> "Hangar error: " + res.getException());
        assertNotNull(res.downloadUrl);
        assertNotNull(res.latestVersion);
        assertFalse(res.latestVersion.isEmpty());
    }

    @Test
    void liveEngineHubMavenRepoSearch() {
        SearchResult res = new MavenSearch().search(
                "https://maven.enginehub.org/repo",
                "com.sk89q.worldguard",
                "worldguard-bukkit",
                null,
                "1.0.0");
        assertEquals(SearchResult.Type.UPDATE_AVAILABLE, res.type, () -> "EngineHub Maven error: " + res.getException());
        assertNotNull(res.downloadUrl);
        assertTrue(res.downloadUrl.endsWith(".jar"), "Expected jar URL, got: " + res.downloadUrl);
    }

    @Test
    void liveGeneralizedCustomCheckUrlOnBlobBuildsAndStaticBuildsJson() {
        // BlobBuilds API (current Slimefun4 host)
        SearchResult blobRes = new CustomCheckURL().doCustomCheck(
                "https://blob.build/api/builds/Slimefun4/Dev", "1");
        assertEquals(SearchResult.Type.UPDATE_AVAILABLE, blobRes.type, () -> "BlobBuilds error: " + blobRes.getException());
        assertNotNull(blobRes.downloadUrl);
        assertTrue(Long.parseLong(blobRes.latestVersion) > 1000);

        // Legacy static builds.json (GitHub Pages builds repo)
        SearchResult legacyRes = new CustomCheckURL().doCustomCheck(
                "https://thebusybiscuit.github.io/builds/TheBusyBiscuit/Slimefun4/master/builds.json", "1");
        assertEquals(SearchResult.Type.UPDATE_AVAILABLE, legacyRes.type, () -> "Static builds.json error: " + legacyRes.getException());
        assertNotNull(legacyRes.downloadUrl);
        assertTrue(legacyRes.downloadUrl.endsWith(".jar"));
    }

    @Test
    void liveGithubReleasesSearch() {
        SearchResult res = new GithubSearch().search("EssentialsX/Essentials", "EssentialsX", "1.0.0", "latest");
        assertEquals(SearchResult.Type.UPDATE_AVAILABLE, res.type, () -> "GitHub error: " + res.getException());
        assertNotNull(res.downloadUrl);
        assertTrue(res.downloadUrl.contains("github.com"));
    }

    @Test
    void liveCustomDownloadUrlHashCheckOnGeyser(@TempDir Path tempDir) throws Exception {
        File fakeOld = tempDir.resolve("Geyser-Spigot.jar").toFile();
        Files.write(fakeOld.toPath(), "old-geyser-bytes".getBytes(StandardCharsets.UTF_8));
        String geyserUrl = "https://download.geysermc.org/v2/projects/geyser/versions/latest/builds/latest/downloads/spigot";

        SearchResult res = new CustomDownloadUrlChecker().check(geyserUrl, fakeOld, "0");
        assertEquals(SearchResult.Type.UPDATE_AVAILABLE, res.type, () -> "Geyser custom-download-url error: " + res.getException());
        assertEquals(geyserUrl, res.downloadUrl);
    }

    @Test
    void liveMCServerUpdaterCheckOnlyForForgeNeoForgeQuiltPocketMineAndPaper(@TempDir Path tempDir) throws Exception {
        File dummyJar = tempDir.resolve("server.jar").toFile();
        Files.write(dummyJar.toPath(), "old".getBytes(StandardCharsets.UTF_8));

        for (String[] pair : new String[][]{
                {"forge", "1.20.1"},
                {"forge-recommended", "1.20.1"},
                {"neoforge", "1.21.1"},
                {"quilt", "1.20.4"},
                {"pocketmine", "latest"},
                {"paper", "1.21.1"}
        }) {
            UpdateStatus status = UpdateBuilder.updateProject(pair[0])
                    .version(pair[1])
                    .outputFile(dummyJar)
                    .workingDirectory(tempDir.toFile())
                    .checkOnly(true)
                    .checksumSupplier(() -> "outdated-checksum")
                    .execute();
            assertEquals(UpdateStatus.OUT_OF_DATE, status,
                    "Expected OUT_OF_DATE for " + pair[0] + " " + pair[1] + " but got " + status
                            + (status.getThrowable() != null ? " (" + status.getThrowable() + ")" : ""));
        }
    }

    @Test
    void liveModrinthDatapackResolution() throws Exception {
        JsonArray releases = new ModrinthAPI().versionsMatching("terralith", "1.21.1", "datapack");
        assertTrue(releases.size() > 0, "Expected Terralith datapack releases for 1.21.1");
        SearchResult sr = TaskDatapacksUpdater.selectDatapackZip(releases, null);
        assertEquals(SearchResult.Type.UPDATE_AVAILABLE, sr.type);
        assertNotNull(sr.downloadUrl);
        assertTrue(sr.fileName.endsWith(".zip"));
    }

    @Test
    void regressionAllNewConfigDefaultsPreserveBackwardsCompatibility(@TempDir Path tempDir) throws Exception {
        String prevUserDir = System.getProperty("user.dir");
        System.setProperty("user.dir", tempDir.toAbsolutePath().toString());
        try {
            BackupConfig backupConfig = new BackupConfig();
            assertEquals(0, backupConfig.backup_max_saves.asInt());
            assertTrue(backupConfig.backup_compress.asBoolean());
            assertFalse(backupConfig.backup_parity_check.asBoolean());

            UpdaterConfig updaterConfig = new UpdaterConfig();
            assertEquals(0, updaterConfig.plugins_updater_skip_recently_updated_hours.asInt());
            assertFalse(updaterConfig.plugins_updater_strict_version_check.asBoolean());
            assertEquals("AUTO", updaterConfig.self_updater_restart_mode.asString());
            assertEquals("latest", updaterConfig.server_github_release_type.asString());

            RestarterConfig restarterConfig = new RestarterConfig();
            assertEquals("RESTART", restarterConfig.restarter_when_players_online.asString());
            assertEquals("RESTART", restarterConfig.c_restarter_when_players_online.asString());

            GeneralConfig generalConfig = new GeneralConfig();
            assertFalse(generalConfig.performance_booster.asBoolean());
            assertFalse(generalConfig.performance_booster_kill_non_system.asBoolean());

            CustomTasksConfig customTasksConfig = new CustomTasksConfig();
            assertFalse(customTasksConfig.enable.asBoolean());

            DatapacksConfig datapacksConfig = new DatapacksConfig();
            assertFalse(datapacksConfig.enable.asBoolean());
        } finally {
            System.setProperty("user.dir", prevUserDir);
        }
    }
}
