package io.github.projectunified.mcserverupdater.launcher;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.jar.JarFile;

/**
 * Entry point of the jar that {@link io.github.projectunified.mcserverupdater.updater.ForgeLikeUpdater}
 * writes when the loader generates no server jar of its own.
 * <p>
 * It starts the run script of the server and forwards the console and the exit code. The server
 * directory is read from the {@value #SERVER_DIRECTORY} attribute of the manifest, because the jar
 * is not necessarily generated in the directory of the server. This class is copied into that jar,
 * so it must stay compatible with the Java version of the server.
 */
public final class ScriptLauncher {
    /**
     * The manifest attribute that holds the absolute path of the server directory
     */
    public static final String SERVER_DIRECTORY = "Server-Directory";

    private ScriptLauncher() {
        // EMPTY
    }

    public static void main(String[] args) throws Exception {
        File jar = new File(ScriptLauncher.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        File directory = jar.getParentFile();
        try (JarFile jarFile = new JarFile(jar)) {
            String serverDirectory = jarFile.getManifest().getMainAttributes().getValue(SERVER_DIRECTORY);
            if (serverDirectory != null && !serverDirectory.isEmpty()) {
                directory = new File(serverDirectory);
            }
        }

        boolean windows = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win");
        String script = windows ? "run.bat" : "run.sh";
        if (!new File(directory, script).isFile()) {
            System.err.println("Cannot find " + script + " in " + directory);
            System.exit(1);
        }

        List<String> command = new ArrayList<>(windows ? Arrays.asList("cmd", "/c", script) : Arrays.asList("sh", script));
        command.addAll(Arrays.asList(args));
        ProcessBuilder processBuilder = new ProcessBuilder(command)
                .directory(directory)
                .inheritIO();
        // the run scripts call "java", prefer the JVM that started this jar over the one on the PATH
        Map<String, String> environment = processBuilder.environment();
        String javaBin = System.getProperty("java.home") + File.separator + "bin";
        String pathKey = "PATH";
        for (String key : environment.keySet()) {
            if ("PATH".equalsIgnoreCase(key)) {
                pathKey = key;
                break;
            }
        }
        String path = environment.get(pathKey);
        environment.put(pathKey, path == null ? javaBin : javaBin + File.pathSeparator + path);
        final Process process = processBuilder.start();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            process.destroy();
            try {
                process.waitFor();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }));
        System.exit(process.waitFor());
    }
}
