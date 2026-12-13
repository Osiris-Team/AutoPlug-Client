package io.github.projectunified.mcserverupdater.updater;

import io.github.projectunified.mcserverupdater.UpdateBuilder;
import io.github.projectunified.mcserverupdater.api.Checksum;
import io.github.projectunified.mcserverupdater.api.DebugConsumer;
import io.github.projectunified.mcserverupdater.api.Updater;
import io.github.projectunified.mcserverupdater.api.checksum.SimpleChecksum;
import io.github.projectunified.mcserverupdater.launcher.ScriptLauncher;
import io.github.projectunified.mcserverupdater.util.WebUtils;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLConnection;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

/**
 * Shared logic of the loaders that are installed by running an installer jar
 * instead of downloading a ready to use server jar (Forge and NeoForge).
 * <p>
 * The installer is downloaded to the working directory and run with {@code --installServer} there,
 * which downloads the Minecraft server, the libraries and generates the run scripts.
 * The entry point of the generated server depends on the version:
 * <ul>
 * <li>A jar next to the output file (both loaders 1.5.2 - 1.16.5, Forge 1.20.3+), which is copied
 * to the output file and started with {@code java -jar}</li>
 * <li>Only run scripts and the libraries (Forge 1.17 - 1.20.2, NeoForge), where the output file
 * becomes a small launcher jar that starts the run script of the working directory,
 * see {@link ScriptLauncher}</li>
 * </ul>
 */
public abstract class ForgeLikeUpdater implements Updater, SimpleChecksum {
    private static final String INSTALLER_FILE = "forge-installer.jar";

    /**
     * The resolved installer of a loader
     */
    protected static final class Installer {
        public final String version;
        public final String url;

        protected Installer(String version, String url) {
            this.version = version;
            this.url = url;
        }
    }

    private final UpdateBuilder updateBuilder;
    private final String version;
    private final String serverJarPrefix;
    private final String installerURL;

    /**
     * @param updateBuilder   the update builder
     * @param installer       the resolved installer
     * @param serverJarPrefix the prefix of the generated server jar, e.g. forge or neoforge
     */
    protected ForgeLikeUpdater(UpdateBuilder updateBuilder, Installer installer, String serverJarPrefix) {
        this.updateBuilder = updateBuilder;
        this.version = installer.version;
        this.serverJarPrefix = serverJarPrefix;
        this.installerURL = installer.url;
    }

    private File downloadInstaller() throws IOException {
        File installer = new File(updateBuilder.workingDirectory(), INSTALLER_FILE);
        updateBuilder.debug("Downloading the installer from " + installerURL);
        URLConnection connection = WebUtils.openConnection(installerURL, updateBuilder);
        try (InputStream inputStream = connection.getInputStream()) {
            Files.copy(inputStream, installer.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        return installer;
    }

    private boolean runInstaller(File installer, File serverDirectory) throws IOException, InterruptedException {
        String javaExecutable = System.getProperty("MCServerUpdater.javaExecutable", "java");
        updateBuilder.debug("Running the installer in " + serverDirectory);
        ProcessBuilder processBuilder = new ProcessBuilder(
                javaExecutable,
                "-jar",
                installer.getAbsolutePath(),
                "--installServer",
                "."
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

    private File getServerJar(File serverDirectory) {
        String[] names = {
                serverJarPrefix + "-" + version + "-shim.jar",
                serverJarPrefix + "-" + version + ".jar",
                serverJarPrefix + "-" + version + "-universal.jar",
                // Forge 1.6.4 and older
                "minecraftforge-universal-" + version + ".jar"
        };
        for (String name : names) {
            File file = new File(serverDirectory, name);
            if (file.isFile()) {
                return file;
            }
        }
        // unknown naming, just look for a jar that is not the installer or the vanilla server
        File[] files = serverDirectory.listFiles();
        if (files != null) {
            for (File file : files) {
                String name = file.getName();
                if (name.startsWith(serverJarPrefix + "-") && name.endsWith(".jar")
                        && !name.contains("-installer") && !name.contains("-sources")) {
                    return file;
                }
            }
        }
        return null;
    }

    @Override
    public boolean update(File file) throws Exception {
        File serverDirectory = updateBuilder.workingDirectory();
        File installer = downloadInstaller();
        try {
            if (!runInstaller(installer, serverDirectory)) {
                debug("The installer failed to install " + version);
                return false;
            }
        } finally {
            Files.deleteIfExists(installer.toPath());
            Files.deleteIfExists(new File(serverDirectory, installer.getName() + ".log").toPath());
        }
        File serverJar = getServerJar(serverDirectory);
        if (serverJar == null) {
            if (!new File(serverDirectory, "run.sh").isFile() && !new File(serverDirectory, "run.bat").isFile()) {
                debug("The installer generated neither a server jar nor a run script for " + version);
                return false;
            }
            debug("There is no server jar for " + version + ", writing a launcher jar for the run script");
            writeLauncherJar(serverDirectory, file);
            return true;
        }
        if (!serverJar.getCanonicalFile().equals(file.getCanonicalFile())) {
            updateBuilder.debug("Copying " + serverJar.getName() + " to " + file.getName());
            if (!serverDirectory.getCanonicalFile().equals(file.getCanonicalFile().getParentFile())) {
                debug("The copied jar needs the files of " + serverDirectory + " next to it");
            }
            Files.copy(serverJar.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        return true;
    }

    /**
     * Write a jar that starts the run script of the server, so that {@code java -jar server.jar} works
     * for the loaders that generate no server jar
     */
    private void writeLauncherJar(File serverDirectory, File file) throws IOException {
        try (JarOutputStream jarOutputStream = new JarOutputStream(Files.newOutputStream(file.toPath()))) {
            Manifest manifest = new Manifest();
            manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
            manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, ScriptLauncher.class.getName());
            manifest.getMainAttributes().putValue(ScriptLauncher.SERVER_DIRECTORY, serverDirectory.getAbsolutePath());
            jarOutputStream.putNextEntry(new JarEntry("META-INF/MANIFEST.MF"));
            manifest.write(jarOutputStream);
            jarOutputStream.closeEntry();

            jarOutputStream.putNextEntry(new JarEntry(ScriptLauncher.class.getName().replace('.', '/') + ".class"));
            try (InputStream inputStream = ScriptLauncher.class.getResourceAsStream("ScriptLauncher.class")) {
                byte[] buffer = new byte[1024];
                int length;
                while ((length = inputStream.read(buffer)) != -1) {
                    jarOutputStream.write(buffer, 0, length);
                }
            }
            jarOutputStream.closeEntry();
        }
    }

    @Override
    public String getChecksum() {
        return serverJarPrefix + "-" + version;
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
