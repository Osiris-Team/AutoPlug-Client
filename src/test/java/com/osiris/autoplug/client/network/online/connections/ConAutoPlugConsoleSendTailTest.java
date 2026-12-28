package com.osiris.autoplug.client.network.online.connections;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ConAutoPlugConsoleSendTailTest {

    @Test
    void readTailLinesReturnsNewestLinesAndSkipsPartialFirstLineWhenByteCapped(@TempDir Path tmp) throws Exception {
        Path log = tmp.resolve("console-mirror.log");
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 150; i++) {
            sb.append("[12:00:00 INFO] Line number ").append(i).append('\n');
        }
        Files.write(log, sb.toString().getBytes(StandardCharsets.UTF_8));

        // Normal tail cap (80 lines within 64KB)
        List<String> tail = ConAutoPlugConsoleSend.readTailLines(log.toFile(), 80, 64 * 1024);
        assertEquals(80, tail.size());
        assertEquals("[12:00:00 INFO] Line number 71", tail.get(0));
        assertEquals("[12:00:00 INFO] Line number 150", tail.get(79));

        // Tight byte cap cuts mid-file; partial first line must be skipped cleanly
        List<String> smallCap = ConAutoPlugConsoleSend.readTailLines(log.toFile(), 80, 300);
        assertFalse(smallCap.isEmpty());
        assertEquals("[12:00:00 INFO] Line number 150", smallCap.get(smallCap.size() - 1));
        for (String line : smallCap) {
            assertTrue(line.startsWith("[12:00:00 INFO] Line number "),
                    "Byte-capped tail must not include truncated first fragment: " + line);
        }

        // Missing file returns empty list without throwing
        assertTrue(ConAutoPlugConsoleSend.readTailLines(tmp.resolve("missing.log").toFile(), 80, 64 * 1024).isEmpty());
    }

    @Test
    void rotatePreviousSystemLogArchivesNonEmptyLogAndPrunesOldest(@TempDir Path tmp) throws Exception {
        // Seed 3 existing rotated logs with staggered timestamps
        for (int i = 1; i <= 3; i++) {
            Path old = tmp.resolve("system-2026-12-2" + i + "_00-00-00.log");
            Files.write(old, ("old-" + i + "\n").getBytes(StandardCharsets.UTF_8));
            old.toFile().setLastModified(1_000_000L * i);
        }
        Path latest = tmp.resolve("system-latest.log");
        Files.write(latest, "previous s-console session\n".getBytes(StandardCharsets.UTF_8));
        latest.toFile().setLastModified(9_000_000L);

        // Rotate with maxKeep = 3 -> should archive latest and prune oldest (system-2026-12-21)
        ConSystemConsoleSend.rotatePreviousSystemLog(latest.toFile(), 3);

        assertFalse(Files.exists(latest), "system-latest.log should have been moved to an archive");
        long rotatedCount = Files.list(tmp)
                .filter(p -> p.getFileName().toString().startsWith("system-") && p.getFileName().toString().endsWith(".log"))
                .count();
        assertEquals(3, rotatedCount, "Should keep at most maxKeep rotated S-Console archives");
        assertFalse(Files.exists(tmp.resolve("system-2026-12-21_00-00-00.log")),
                "Oldest rotated archive should be pruned");
    }
}
