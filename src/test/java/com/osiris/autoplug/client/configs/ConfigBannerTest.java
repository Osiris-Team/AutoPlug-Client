package com.osiris.autoplug.client.configs;

import com.osiris.autoplug.client.utils.GD;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

class ConfigBannerTest {

    @TempDir
    Path tempDir;

    private String originalUserDir;
    private File originalWorkingDir;

    @BeforeEach
    void setUp() {
        originalUserDir = System.getProperty("user.dir");
        originalWorkingDir = GD.WORKING_DIR;
        System.setProperty("user.dir", tempDir.toAbsolutePath().toString());
        GD.WORKING_DIR = tempDir.toFile();
    }

    @AfterEach
    void tearDown() {
        System.setProperty("user.dir", originalUserDir);
        GD.WORKING_DIR = originalWorkingDir;
    }

    @Test
    void allConfigsIncludeJpmVersionBeforeConfigNameInBanner() throws Exception {
        String expectedVersion = readExpectedJpmVersion();
        assertFalse(expectedVersion.isEmpty(), "Expected JPM version in autoplug.properties");

        new GeneralConfig();
        new LoggerConfig();
        new WebConfig();
        new UpdaterConfig();
        new BackupConfig();
        new RestarterConfig();
        new SharedFilesConfig();
        new SSHConfig();
        new MCPConfig();
        new SafetyConfig();
        new PluginsConfig();
        new ModsConfig();
        new DatapacksConfig();
        new CustomTasksConfig();
        new SystemConfig();

        assertBannerVersion("autoplug/general.yml", expectedVersion, "General-Config");
        assertBannerVersion("autoplug/logger.yml", expectedVersion, "Logger-Config");
        assertBannerVersion("autoplug/web.yml", expectedVersion, "Web-Config");
        assertBannerVersion("autoplug/updater.yml", expectedVersion, "Updater-Config");
        assertBannerVersion("autoplug/backup.yml", expectedVersion, "Backup-Config");
        assertBannerVersion("autoplug/restarter.yml", expectedVersion, "Restarter-Config");
        assertBannerVersion("autoplug/shared-files.yml", expectedVersion, "Shared-Files-Config");
        assertBannerVersion("autoplug/ssh.yml", expectedVersion, "SSH-Config");
        assertBannerVersion("autoplug/mcp.yml", expectedVersion, "MCP-Config");
        assertBannerVersion("autoplug/safety.yml", expectedVersion, "Safety-Config");
        assertBannerVersion("autoplug/plugins.yml", expectedVersion, "Plugins-Config");
        assertBannerVersion("autoplug/mods.yml", expectedVersion, "Mods-Config");
        assertBannerVersion("autoplug/datapacks.yml", expectedVersion, "Datapacks-Config");
        assertBannerVersion("autoplug/custom-tasks.yml", expectedVersion, "Custom-Tasks-Config");
        assertBannerVersion("autoplug/system/config.yml", expectedVersion, "System-Config");
    }

    @Test
    void existingPluginsConfigUpdatesTopCommentOnLoadAndSave() throws Exception {
        String expectedVersion = readExpectedJpmVersion();
        Path pluginsYml = tempDir.resolve("autoplug/plugins.yml");
        Files.createDirectories(pluginsYml.getParent());
        Files.write(pluginsYml,
                ("# old outdated banner\n" +
                        "# exclude: false #### If a name/author/version is missing, the plugin gets excluded automatically\n" +
                        "plugins: \n" +
                        "  general: \n" +
                        "    keep-removed: true\n").getBytes(StandardCharsets.UTF_8));

        new PluginsConfig();

        String updated = new String(Files.readAllBytes(pluginsYml), StandardCharsets.UTF_8);
        assertTrue(updated.contains("/___/ v" + expectedVersion + " Plugins-Config"),
                "Expected updated banner with version in existing plugins.yml, got:\n" + updated);
        assertTrue(updated.contains("custom-profile:"),
                "Expected updated top comment in existing plugins.yml, got:\n" + updated);
        assertFalse(updated.contains("old outdated banner"),
                "Old top comment should be replaced on save");
    }

    private void assertBannerVersion(String relativePath, String expectedVersion, String configTitle) throws Exception {
        Path file = tempDir.resolve(relativePath);
        assertTrue(Files.exists(file), "Missing config file: " + relativePath);
        String content = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        String expectedLine = "/___/ v" + expectedVersion + " " + configTitle;
        assertTrue(content.contains(expectedLine),
                "Expected '" + expectedLine + "' in " + relativePath + ", got:\n" + content.substring(0, Math.min(content.length(), 600)));
    }

    private String readExpectedJpmVersion() throws Exception {
        try (InputStream is = ConfigBannerTest.class.getClassLoader().getResourceAsStream("autoplug.properties")) {
            assertNotNull(is, "autoplug.properties must be generated on classpath");
            Properties props = new Properties();
            props.load(is);
            String version = props.getProperty("version");
            assertNotNull(version);
            return version.trim();
        }
    }
}