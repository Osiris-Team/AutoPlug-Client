package io.github.projectunified.mcserverupdater.updater;

import io.github.projectunified.mcserverupdater.UpdateBuilder;
import io.github.projectunified.mcserverupdater.api.Checksum;
import io.github.projectunified.mcserverupdater.api.DebugConsumer;
import io.github.projectunified.mcserverupdater.api.Updater;
import io.github.projectunified.mcserverupdater.api.checksum.SimpleChecksum;
import io.github.projectunified.mcserverupdater.util.Utils;
import io.github.projectunified.mcserverupdater.util.VersionQuery;
import io.github.projectunified.mcserverupdater.util.WebUtils;
import org.json.JSONArray;
import org.json.JSONTokener;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLConnection;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Properties;

/**
 * Quilt has no server jar in its meta, the official way is the Quilt installer.
 * The installer is downloaded to the working directory and run there. It generates
 * {@code quilt-server-launch.jar}, a small launcher that needs the vanilla server jar next to it.
 * That launcher is copied to the output file and the vanilla jar is stored as
 * {@code minecraft_server.jar} to keep {@code server.jar} as the entry point.
 */
public class QuiltUpdater implements Updater, SimpleChecksum {
    private static final String META_URL = "https://meta.quiltmc.org/v3/versions";
    private static final String INSTALLER_FILE = "quilt-installer.jar";
    private static final String LAUNCHER_FILE = "quilt-server-launch.jar";
    private static final String LAUNCHER_PROPERTIES = "quilt-server-launcher.properties";
    private static final String VANILLA_JAR = "minecraft_server.jar";

    private final UpdateBuilder updateBuilder;
    private final String version;
    private final String loaderVersion;
    private final String installerURL;

    public QuiltUpdater(VersionQuery versionQuery) {
        this.updateBuilder = versionQuery.updateBuilder;
        this.version = versionQuery.isDefault ? getLatestGameVersion() : versionQuery.version;
        this.loaderVersion = getLatestLoaderVersion();
        if (version == null || loaderVersion == null) {
            throw new IllegalStateException("Cannot resolve the Quilt version");
        }
        updateBuilder.debug("Resolved Quilt " + version + " with loader " + loaderVersion);
        this.installerURL = getInstallerURL();
    }

    private JSONArray getVersions(String path) {
        String url = META_URL + path;
        updateBuilder.debug("Getting versions from " + url);
        URLConnection connection = WebUtils.openConnectionOrNull(url, updateBuilder);
        if (connection == null) {
            return null;
        }
        try (InputStream inputStream = connection.getInputStream()) {
            return new JSONArray(new JSONTokener(inputStream));
        } catch (Exception e) {
            debug("Failed to get versions from " + url, e);
            return null;
        }
    }

    private String getLatestGameVersion() {
        JSONArray jsonArray = getVersions("/game");
        if (jsonArray == null) {
            return null;
        }
        for (int i = 0; i < jsonArray.length(); i++) {
            if (jsonArray.getJSONObject(i).getBoolean("stable")) {
                return jsonArray.getJSONObject(i).getString("version");
            }
        }
        return null;
    }

    private String getLatestLoaderVersion() {
        List<String> versions = getReleaseVersions("/loader");
        return versions.isEmpty() ? null : Collections.max(versions, Utils.getVersionComparator());
    }

    private String getInstallerURL() {
        List<String> versions = getReleaseVersions("/installer");
        if (versions.isEmpty()) {
            throw new IllegalStateException("Cannot get the Quilt installer version");
        }
        String installerVersion = Collections.max(versions, Utils.getVersionComparator());
        return "https://maven.quiltmc.org/repository/release/org/quiltmc/quilt-installer/" + installerVersion
                + "/quilt-installer-" + installerVersion + ".jar";
    }

    /**
     * The loader and the installer have no stable flag, skip the betas instead
     */
    private List<String> getReleaseVersions(String path) {
        List<String> versions = new ArrayList<>();
        JSONArray jsonArray = getVersions(path);
        if (jsonArray == null) {
            return versions;
        }
        for (int i = 0; i < jsonArray.length(); i++) {
            String version = jsonArray.getJSONObject(i).getString("version");
            if (!version.contains("-") && !version.contains("+")) {
                versions.add(version);
            }
        }
        return versions;
    }

    private File downloadInstaller() throws IOException {
        File installer = new File(updateBuilder.workingDirectory(), INSTALLER_FILE);
        updateBuilder.debug("Downloading the Quilt installer from " + installerURL);
        URLConnection connection = WebUtils.openConnection(installerURL, updateBuilder);
        try (InputStream inputStream = connection.getInputStream()) {
            Files.copy(inputStream, installer.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        return installer;
    }

    private boolean runInstaller(File installer, File serverDirectory) throws IOException, InterruptedException {
        String javaExecutable = System.getProperty("MCServerUpdater.javaExecutable", "java");
        updateBuilder.debug("Running the Quilt installer in " + serverDirectory);
        ProcessBuilder processBuilder = new ProcessBuilder(
                javaExecutable,
                "-jar",
                installer.getAbsolutePath(),
                "install",
                "server",
                version,
                loaderVersion,
                "--install-dir=" + serverDirectory.getAbsolutePath(),
                "--download-server"
        );
        processBuilder.directory(serverDirectory);
        processBuilder.redirectErrorStream(true);
        Process process = processBuilder.start();
        Runtime.getRuntime().addShutdownHook(new Thread(process::destroy));
        try (InputStream inputStream = process.getInputStream()) {
            byte[] buffer = new byte[1024];
            int length;
            while ((length = inputStream.read(buffer)) != -1) {
                updateBuilder.debug(new String(buffer, 0, length).trim());
            }
        }
        return process.waitFor() == 0;
    }

    @Override
    public boolean update(File file) throws Exception {
        File serverDirectory = updateBuilder.workingDirectory();
        File vanilla = new File(serverDirectory, "server.jar");
        // the previous launcher must not be mistaken for the vanilla server by the installer
        Files.deleteIfExists(vanilla.toPath());

        File installer = downloadInstaller();
        try {
            if (!runInstaller(installer, serverDirectory)) {
                debug("The Quilt installer failed to install " + version);
                return false;
            }
        } finally {
            Files.deleteIfExists(installer.toPath());
        }

        File launcher = new File(serverDirectory, LAUNCHER_FILE);
        if (!launcher.isFile() || !vanilla.isFile()) {
            debug("The Quilt installer did not generate the server launcher");
            return false;
        }
        Files.move(vanilla.toPath(), new File(serverDirectory, VANILLA_JAR).toPath(), StandardCopyOption.REPLACE_EXISTING);
        if (!launcher.getCanonicalFile().equals(file.getCanonicalFile())) {
            debug("Copying " + launcher.getName() + " to " + file.getName());
            if (!serverDirectory.getCanonicalFile().equals(file.getCanonicalFile().getParentFile())) {
                debug("The copied jar needs the files of " + serverDirectory + " next to it");
            }
            Files.copy(launcher.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        setVanillaJar(serverDirectory);
        return true;
    }

    private void setVanillaJar(File serverDirectory) throws IOException {
        File propertiesFile = new File(serverDirectory, LAUNCHER_PROPERTIES);
        Properties properties = new Properties();
        if (propertiesFile.isFile()) {
            try (InputStream inputStream = Files.newInputStream(propertiesFile.toPath())) {
                properties.load(inputStream);
            }
        }
        properties.setProperty("serverJar", VANILLA_JAR);
        try (OutputStream outputStream = Files.newOutputStream(propertiesFile.toPath())) {
            properties.store(outputStream, null);
        }
    }

    @Override
    public String getChecksum() {
        return "quilt-" + version + "-" + loaderVersion;
    }

    @Override
    public void setChecksum(File file) throws Exception {
        updateBuilder.checksumConsumer().accept(getChecksum());
    }

    @Override
    public String getCurrentChecksum(File file) throws Exception {
        return updateBuilder.checksumSupplier().get();
    }

    @Override
    public Checksum getChecksumChecker() {
        return this;
    }

    @Override
    public DebugConsumer getDebugConsumer() {
        return updateBuilder.debugConsumer();
    }
}
