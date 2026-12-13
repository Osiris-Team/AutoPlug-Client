package com.osiris.autoplug.client.tasks.backup;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for Backup enhancements: #226 (max-saves), #138 (uncompressed backups), #216 (CRC-32 parity check).
 */
class BackupFeaturesTest {

    @Test
    void pruneExcessBackupsDeletesOldestZipAndDirectoryEntries(@TempDir Path tempDir) throws Exception {
        File dir = tempDir.toFile();
        File b1 = new File(dir, "2026-01-01-00.00-BACKUP.zip");
        File b2 = new File(dir, "2026-01-02-00.00-BACKUP");
        File b3 = new File(dir, "2026-01-03-00.00-BACKUP.zip");
        assertTrue(b1.createNewFile());
        assertTrue(b2.mkdirs());
        Files.write(new File(b2, "world.dat").toPath(), "abc".getBytes(StandardCharsets.UTF_8));
        assertTrue(b3.createNewFile());

        long now = System.currentTimeMillis();
        b1.setLastModified(now - 30_000);
        b2.setLastModified(now - 20_000);
        b3.setLastModified(now - 10_000);

        // maxSaves = 2 -> must leave at most 1 before creating the new backup (deleting b1 and b2)
        int deleted = TaskBackup.pruneExcessBackups(dir, 2);
        assertEquals(2, deleted);
        assertFalse(b1.exists());
        assertFalse(b2.exists());
        assertTrue(b3.exists());
    }

    @Test
    void deleteBackupsOlderThanRemovesBothZipAndFolders(@TempDir Path tempDir) throws Exception {
        File dir = tempDir.toFile();
        File oldFolder = new File(dir, "2020-01-01-00.00-BACKUP");
        File newZip = new File(dir, "2026-12-01-00.00-BACKUP.zip");
        assertTrue(oldFolder.mkdirs());
        assertTrue(newZip.createNewFile());
        long now = System.currentTimeMillis();
        oldFolder.setLastModified(now - 10L * 86_400_000L);
        newZip.setLastModified(now - 1_000L);

        int deleted = TaskBackup.deleteBackupsOlderThan(dir, new Date(now - 5L * 86_400_000L));
        assertEquals(1, deleted);
        assertFalse(oldFolder.exists());
        assertTrue(newZip.exists());
    }

    @Test
    void copyUncompressedBackupRespectsExclusions(@TempDir Path tempDir) throws Exception {
        File serverDir = tempDir.resolve("server").toFile();
        File worldDir = new File(serverDir, "world");
        File excludedDir = new File(serverDir, "plugins/dynmap");
        assertTrue(worldDir.mkdirs());
        assertTrue(excludedDir.mkdirs());
        Files.write(new File(worldDir, "level.dat").toPath(), "world-data".getBytes(StandardCharsets.UTF_8));
        Files.write(new File(excludedDir, "tile.png").toPath(), "big-tile".getBytes(StandardCharsets.UTF_8));

        File dest = tempDir.resolve("backups/2026-12-13-BACKUP").toFile();
        TaskBackup.copyUncompressedBackup(
                Collections.singletonList(serverDir),
                Collections.singletonList(excludedDir),
                dest);

        assertTrue(new File(dest, "server/world/level.dat").isFile());
        assertFalse(new File(dest, "server/plugins/dynmap/tile.png").exists());
    }

    @Test
    void computeBackupCrc32DetectsChangesAndIgnoresExcludedFiles(@TempDir Path tempDir) throws Exception {
        File serverDir = tempDir.resolve("server").toFile();
        File logsDir = new File(serverDir, "logs");
        assertTrue(logsDir.mkdirs());
        File dataFile = new File(serverDir, "data.txt");
        File logFile = new File(logsDir, "latest.log");
        Files.write(dataFile.toPath(), "initial".getBytes(StandardCharsets.UTF_8));
        Files.write(logFile.toPath(), "log-1".getBytes(StandardCharsets.UTF_8));

        List<File> inc = Collections.singletonList(serverDir);
        List<File> exc = Collections.singletonList(logsDir);

        String crc1 = TaskBackup.computeBackupCrc32(inc, exc);
        // Changing an excluded file must not change CRC-32
        Files.write(logFile.toPath(), "log-2-changed".getBytes(StandardCharsets.UTF_8));
        String crc2 = TaskBackup.computeBackupCrc32(inc, exc);
        assertEquals(crc1, crc2);

        // Changing an included file must change CRC-32
        Files.write(dataFile.toPath(), "modified".getBytes(StandardCharsets.UTF_8));
        String crc3 = TaskBackup.computeBackupCrc32(inc, exc);
        assertNotEquals(crc1, crc3);
    }
}
