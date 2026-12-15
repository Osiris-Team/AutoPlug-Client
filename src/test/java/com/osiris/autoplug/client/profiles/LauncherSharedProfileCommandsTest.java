package com.osiris.autoplug.client.profiles;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LauncherSharedProfileCommandsTest {

    @BeforeAll
    static void initLogger() {
        if (!com.osiris.jlib.logger.AL.isStarted) {
            com.osiris.jlib.logger.AL.start();
        }
    }

    @Test
    void profilesExportAndImportAndSyncCheckWorkEndToEnd(@TempDir Path tempDir) throws Exception {
        LauncherServices services = new LauncherServices(tempDir, s -> {});
        List<String> out = new ArrayList<>();
        LauncherCommands cli = new LauncherCommands(services, out::add);

        // 1. Create a local profile with sensitive fields and verify .profiles export strips them
        Profile local = services.getProfiles().create("Local SMP", "1.21.4", "paper", ProfileType.PLUGINS);
        local.maxMemoryMb = 4096;
        local.javaPath = "/opt/private-jdk/bin/java";
        local.preLaunchCommand = "echo top-secret";
        services.getProfiles().save(local);

        cli.execute(Arrays.asList(".profiles", "export", local.id));
        assertEquals(1, out.size());
        String exportedJson = out.get(0);
        assertTrue(exportedJson.contains("Local SMP"));
        assertTrue(exportedJson.contains("4096"));
        assertFalse(exportedJson.contains("javaPath"));
        assertFalse(exportedJson.contains("top-secret"));

        // 2. Import a remote shared profile via local HTTP server & verify sync-check
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            server.createContext("/api/profiles/AP-PRF-CLI01", exchange -> {
                String path = exchange.getRequestURI().getPath();
                String body = path.endsWith("/revision")
                        ? "{\"id\":\"AP-PRF-CLI01\",\"revision\":4,\"syncMode\":\"OPT_IN_SYNC\"}"
                        : "{\"id\":\"AP-PRF-CLI01\",\"revision\":2,\"name\":\"Remote Friends\",\"type\":\"PLUGINS\",\"gameVersion\":\"1.21.4\",\"loader\":\"paper\",\"entries\":[],\"pluginPackIds\":[]}";
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            });
            server.start();

            String remoteUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/profiles/AP-PRF-CLI01";
            out.clear();
            cli.execute(Arrays.asList(".profiles", "import", remoteUrl, "--sync"));
            assertEquals(1, out.size());
            assertTrue(out.get(0).contains("Imported shared profile 'Remote Friends'"));
            assertTrue(out.get(0).contains("OPT_IN_SYNC"));

            Profile imported = services.getProfiles().list().stream()
                    .filter(p -> "Remote Friends".equals(p.name))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("Imported profile not found"));
            assertEquals("AP-PRF-CLI01", imported.sourceProfileId);
            assertEquals(2, imported.syncedRevision);
            assertTrue(imported.syncOptIn);

            // Verify checkRevisionUpdate detects rev 2 -> rev 4
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
            SharedProfileClientService.RevisionStatus rev =
                    SharedProfileClientService.checkRevisionUpdate(imported, baseUrl);
            assertTrue(rev.updateAvailable);
            assertEquals(2, rev.localRevision);
            assertEquals(4, rev.remoteRevision);
        } finally {
            server.stop(0);
        }
    }
}
