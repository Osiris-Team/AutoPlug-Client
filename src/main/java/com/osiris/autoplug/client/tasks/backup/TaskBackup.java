/*
 * Copyright (c) 2021-2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.tasks.backup;

import com.osiris.autoplug.client.Server;
import com.osiris.autoplug.client.configs.BackupConfig;
import com.osiris.autoplug.client.configs.SystemConfig;
import com.osiris.autoplug.client.utils.UtilsConfig;
import com.osiris.autoplug.client.utils.UtilsFile;
import com.osiris.autoplug.client.utils.tasks.CoolDownReport;
import com.osiris.betterthread.BThread;
import com.osiris.betterthread.BThreadManager;
import com.osiris.betterthread.BWarning;
import com.osiris.jlib.logger.AL;
import net.lingala.zip4j.ZipFile;
import net.lingala.zip4j.model.ExcludeFileFilter;
import net.lingala.zip4j.model.ZipParameters;
import net.lingala.zip4j.progress.ProgressMonitor;
import org.apache.commons.io.FileUtils;
import org.apache.commons.lang.time.DateUtils;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.zip.CRC32;

public class TaskBackup extends BThread {

    private File autoplug_backups;
    private final LocalDateTime date = LocalDateTime.now();
    private final DateTimeFormatter formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd-HH.mm");
    private final String formattedDate = date.format(formatter);
    public boolean ignoreCooldown;

    public TaskBackup(String name, BThreadManager manager) {
        super(name, manager);
    }


    @Override
    public void runAtStart() throws Exception {
        super.runAtStart();
        createBackup();
    }

    private void createBackup() throws Exception {
        if (Server.isRunning()) throw new Exception("Cannot perform backup while server is running!");

        BackupConfig config = new BackupConfig();
        SystemConfig systemConfig = new SystemConfig();
        systemConfig.lockFile();
        systemConfig.load();
        String previousCrc = systemConfig.last_backup_crc32.asString();
        // Do cool-down check stuff
        if (!ignoreCooldown) {
            String format = "dd/MM/yyyy HH:mm:ss";
            CoolDownReport coolDownReport = new UtilsConfig().getCoolDown(
                    config.backup_cool_down.asInt(),
                    new SimpleDateFormat(format),
                    systemConfig.timestamp_last_backup.asString()); // Get the report first before saving any new values
            if (coolDownReport.isInCoolDown()) {
                systemConfig.unlockFile();
                this.skip("Skipped. Cool-down still active (" + (((coolDownReport.getMsRemaining() / 1000) / 60)) + " minutes remaining).");
                return;
            }
            // Update the cool-down with current time
            systemConfig.timestamp_last_backup.setValues(LocalDateTime.now().format(DateTimeFormatter.ofPattern(format)));
            systemConfig.save(); // Save the current timestamp to file
            systemConfig.unlockFile();
        } else {
            systemConfig.unlockFile();
        }

        if (!config.backup.asBoolean()) {
            skip();
            finish();
            return;
        }

        autoplug_backups = new UtilsFile().pathToFile(config.backup_path.asString());
        autoplug_backups.mkdirs();

        List<File> filesToBackup = new ArrayList<>();
        if (config.backup_include.asBoolean()) filesToBackup.addAll(config.getIncludedFiles());
        List<File> excludedFiles = new ArrayList<>();
        if (config.backup_exclude.asBoolean()) {
            excludedFiles.addAll(config.getExcludedFiles());
            // Never archive ephemeral staging clones or quarantined malicious JARs into backups
            File stagingDir = new File(com.osiris.autoplug.client.utils.GD.WORKING_DIR, "autoplug/staging");
            File quarantineDir = new File(com.osiris.autoplug.client.utils.GD.WORKING_DIR, "autoplug/quarantine");
            if (!excludedFiles.contains(stagingDir)) excludedFiles.add(stagingDir);
            if (!excludedFiles.contains(quarantineDir)) excludedFiles.add(quarantineDir);
        }

        // Issue #216: Parity check (CRC-32) before creating a new backup
        String computedCrc = null;
        if (config.backup_parity_check.asBoolean()) {
            setStatus("Running CRC-32 parity check...");
            computedCrc = computeBackupCrc32(filesToBackup, excludedFiles);
            List<File> existingBackups = listBackupEntries(autoplug_backups);
            if (!existingBackups.isEmpty() && computedCrc.equals(previousCrc)) {
                this.skip("Skipped backup. No file changes detected (CRC-32 parity unchanged: " + computedCrc + ").");
                return;
            }
        }

        int max_days_server = config.backup_max_days.asInt();
        // Removes backup files & directories older than user defined days
        if (max_days_server <= 0) {
            setStatus("Skipping delete of older backups...");
        } else {
            Date oldestAllowedFileDate = DateUtils.addDays(new Date(), -max_days_server);
            int deleted_files = deleteBackupsOlderThan(autoplug_backups, oldestAllowedFileDate);
            setStatus("Deleting backups older than " + max_days_server + " days... Deleted: " + deleted_files + " backups");
        }

        // Issue #226: Keep at most max-saves backups (delete oldest before creating the new one)
        int maxSaves = config.backup_max_saves.asInt();
        if (maxSaves > 0) {
            int deletedExcess = pruneExcessBackups(autoplug_backups, maxSaves);
            if (deletedExcess > 0) {
                setStatus("Deleted " + deletedExcess + " oldest backup(s) to respect max-saves=" + maxSaves);
            }
        }

        Thread.sleep(1000);

        boolean compress = config.backup_compress.asBoolean();
        File backupOutput;
        // Reserve +1 step for post-archive verification, encryption & upload so isFinished() only becomes true at finish().
        setMax(Math.max(1, filesToBackup.size()) + 1);
        if (compress) {
            String server_backup_dest = autoplug_backups.getAbsolutePath() + "/" + formattedDate + "-BACKUP.zip";
            backupOutput = new File(server_backup_dest);
            setStatus("Creating backup zip...");
            try (ZipFile zip = new ZipFile(server_backup_dest)) {
                ProgressMonitor progress = zip.getProgressMonitor();
                BThread _this = this;
                Thread progressThread = new Thread(() -> {
                    try {
                        while (!_this.isFinished() && !Thread.currentThread().isInterrupted()) { // Parent thread
                            setStatus("Backing up " + progress.getFileName() + " " + progress.getPercentDone() + "% - " + progress.getCurrentTask());
                            Thread.sleep(100);
                        }
                    } catch (InterruptedException ignored) {
                    } catch (Exception e) {
                        addWarning(new BWarning(this, e));
                    }
                });
                progressThread.setDaemon(true);
                progressThread.start();
                try {
                    if (config.backup_exclude.asBoolean()) {
                        for (File file : excludedFiles) {
                            AL.debug(this.getClass(), "Excluded '" + file.getName() + "' from backup. Full path: " + file.getAbsolutePath());
                        }
                        Set<Path> excludedPaths = normalizePaths(excludedFiles);
                        excludedPaths.add(backupOutput.toPath().toAbsolutePath().normalize());
                        ExcludeFileFilter excludeFileFilter = f -> f != null
                                && isExcluded(f.toPath().toAbsolutePath().normalize(), excludedPaths);
                        for (File file : filesToBackup) { // Add each file to the zip
                            try {
                                ZipParameters zipParameters = new ZipParameters();
                                zipParameters.setExcludeFileFilter(excludeFileFilter);
                                if (file.isDirectory())
                                    zip.addFolder(file, zipParameters);
                                else
                                    zip.addFile(file, zipParameters);
                            } catch (Exception e) {
                                getWarnings().add(new BWarning(this, e, "Failed to add " + file.getName() + " to zip."));
                            }
                            step();
                        }
                    } else {
                        Path selfZipPath = backupOutput.toPath().toAbsolutePath().normalize();
                        ExcludeFileFilter selfFilter = f -> f != null
                                && f.toPath().toAbsolutePath().normalize().equals(selfZipPath);
                        for (File file : filesToBackup) { // Add each file to the zip
                            try {
                                ZipParameters zipParameters = new ZipParameters();
                                zipParameters.setExcludeFileFilter(selfFilter);
                                if (file.isDirectory())
                                    zip.addFolder(file, zipParameters);
                                else
                                    zip.addFile(file, zipParameters);
                            } catch (Exception e) {
                                getWarnings().add(new BWarning(this, e, "Failed to add " + file.getName() + " to zip."));
                            }
                            step();
                        }
                    }
                } finally {
                    progressThread.interrupt();
                }
            }
        } else {
            // Issue #138: Uncompressed directory backup
            backupOutput = new File(autoplug_backups, formattedDate + "-BACKUP");
            setStatus("Creating uncompressed backup folder...");
            copyUncompressedBackup(filesToBackup, excludedFiles, backupOutput, (file, err) ->
                    getWarnings().add(new BWarning(this, err, "Failed to copy " + file.getName() + " to backup folder.")));
            step();
        }

        // Persist updated CRC-32 if parity check is enabled
        if (computedCrc != null) {
            try {
                systemConfig.lockFile();
                systemConfig.load();
                systemConfig.last_backup_crc32.setValues(computedCrc);
                systemConfig.save();
            } finally {
                systemConfig.unlockFile();
            }
        }

        // Pro-Admin Backup Integrity Verification & Client-Side AES-256-GCM Encryption (both disabled by default in safety.yml)
        boolean abortUploadDueToIntegrityFailure = false;
        try {
            com.osiris.autoplug.client.configs.SafetyConfig safetyCfg = new com.osiris.autoplug.client.configs.SafetyConfig();
            if (safetyCfg.backup_verify_enable.asBoolean()) {
                setStatus("Verifying backup integrity...");
                com.osiris.autoplug.client.safety.BackupSafetyService.VerificationResult vr =
                        com.osiris.autoplug.client.safety.BackupSafetyService.verifyBackup(
                                backupOutput,
                                autoplug_backups,
                                safetyCfg.backup_verify_min_size_bytes.asInt(),
                                safetyCfg.backup_verify_max_size_drop_percent.asInt());
                if (!vr.valid) {
                    abortUploadDueToIntegrityFailure = true;
                    getWarnings().add(new BWarning(this, "[BackupVerify] FAILED: " + vr.error));
                } else {
                    AL.info("[BackupVerify] Verified " + backupOutput.getName()
                            + " (" + vr.entriesVerified + " file(s), " + vr.sizeBytes + " bytes).");
                    for (String w : vr.warnings) {
                        getWarnings().add(new BWarning(this, "[BackupVerify] " + w));
                    }
                }
            }
            if (!abortUploadDueToIntegrityFailure && safetyCfg.backup_encryption_enable.asBoolean()) {
                if (!backupOutput.isFile()) {
                    abortUploadDueToIntegrityFailure = true;
                    getWarnings().add(new BWarning(this, "[BackupCrypto] Encryption requires compressed ZIP backups (backup.compress: true) — aborting upload to avoid sending plaintext."));
                } else {
                    String pass = safetyCfg.backup_encryption_passphrase.asString();
                    if (pass == null || pass.trim().isEmpty()) {
                        abortUploadDueToIntegrityFailure = true;
                        getWarnings().add(new BWarning(this, "[BackupCrypto] backup.encryption.enable is true but passphrase is empty — skipping encryption and aborting upload to avoid sending plaintext!"));
                    } else {
                        setStatus("Encrypting backup with AES-256-GCM...");
                        File encryptedFile = new File(backupOutput.getAbsolutePath()
                                + com.osiris.autoplug.client.safety.BackupSafetyService.ENCRYPTED_EXTENSION);
                        com.osiris.autoplug.client.safety.BackupSafetyService.encryptFile(
                                backupOutput, encryptedFile, pass.toCharArray());
                        if (safetyCfg.backup_encryption_delete_plaintext.asBoolean()) {
                            FileUtils.deleteQuietly(backupOutput);
                        }
                        backupOutput = encryptedFile;
                        AL.info("[BackupCrypto] Created encrypted backup: " + encryptedFile.getName());
                    }
                }
            }
        } catch (Exception e) {
            try {
                if (new com.osiris.autoplug.client.configs.SafetyConfig().backup_encryption_enable.asBoolean()) {
                    abortUploadDueToIntegrityFailure = true;
                }
            } catch (Exception ignored) {
            }
            getWarnings().add(new BWarning(this, e, "Backup safety verification/encryption encountered an error."));
        }

        // Upload
        if (config.backup_upload.asBoolean() && !abortUploadDueToIntegrityFailure) {
            if (!compress && backupOutput.isDirectory()) {
                getWarnings().add(new BWarning(this, "Upload of uncompressed backup directories is not supported directly; enable compress: true to upload as zip."));
            } else {
                setStatus("Uploading server-files backup...");

                if (config.backup_upload_alternatives_google_drive_enable.asBoolean()) {
                    try {
                        BackupGoogleDrive backupGoogleDrive = new BackupGoogleDrive();
                        backupGoogleDrive.uploadToGoogleDrive(backupOutput, config);
                    } catch (Exception e) {
                        getWarnings().add(new BWarning(this, e, "Failed to upload backup."));
                    }
                } else {
                    Upload upload = new Upload(config.backup_upload_host.asString(),
                            config.backup_upload_port.asInt(),
                            config.backup_upload_user.asString(),
                            config.backup_upload_password.asString(),
                            config.backup_upload_path.asString(),
                            backupOutput);

                    String rsa = config.backup_upload_rsa.asString();
                    try {
                        if (rsa == null || rsa.trim().isEmpty()) upload.ftps();
                        else upload.sftp(rsa.trim());

                        if (config.backup_upload_delete_on_complete.asBoolean())
                            FileUtils.deleteQuietly(backupOutput);
                    } catch (Exception e) {
                        getWarnings().add(new BWarning(this, e, "Failed to upload backup."));
                    }
                }
            }

            if (getWarnings().size() > 0)
                setStatus("Completed backup & upload (" + getWarnings().size() + " warnings).");
            else
                setStatus("Completed backup & upload.");
        } else {
            if (getWarnings().size() > 0)
                setStatus("Completed backup & skipped upload (" + getWarnings().size() + " warnings).");
            else
                setStatus("Completed backup & skipped upload.");
        }

        AL.debug(this.getClass(), "Created backup at: " + backupOutput.getAbsolutePath());
        finish();
    }

    /**
     * Lists existing backup artifacts (zip files and uncompressed -BACKUP folders) in {@code backupDir}.
     */
    public static List<File> listBackupEntries(File backupDir) {
        List<File> entries = new ArrayList<>();
        if (backupDir == null || !backupDir.isDirectory()) return entries;
        File[] children = backupDir.listFiles();
        if (children == null) return entries;
        for (File f : children) {
            if (f.isFile() && (f.getName().endsWith(".zip") || f.getName().endsWith(".zip.apenc"))) {
                entries.add(f);
            } else if (f.isDirectory() && f.getName().endsWith("-BACKUP")) {
                entries.add(f);
            }
        }
        return entries;
    }

    /**
     * Deletes backup files and uncompressed backup directories older than {@code oldestAllowedDate}.
     */
    public static int deleteBackupsOlderThan(File backupDir, Date oldestAllowedDate) {
        int deleted = 0;
        long cutoff = oldestAllowedDate.getTime();
        for (File entry : listBackupEntries(backupDir)) {
            if (entry.lastModified() < cutoff) {
                if (FileUtils.deleteQuietly(entry)) deleted++;
            }
        }
        return deleted;
    }

    /**
     * Deletes the oldest backups in {@code backupDir} so that at most {@code maxSaves - 1} remain
     * before a new backup is created (resulting in at most {@code maxSaves} after creation).
     */
    public static int pruneExcessBackups(File backupDir, int maxSaves) {
        if (maxSaves <= 0) return 0;
        List<File> entries = listBackupEntries(backupDir);
        if (entries.size() < maxSaves) return 0;
        entries.sort(Comparator.comparingLong(File::lastModified).thenComparing(File::getName));
        int toDelete = entries.size() - maxSaves + 1;
        int deleted = 0;
        for (int i = 0; i < toDelete && i < entries.size(); i++) {
            if (FileUtils.deleteQuietly(entries.get(i))) deleted++;
        }
        return deleted;
    }

    /**
     * Copies included files and folders into {@code destDir} without compression, skipping {@code excludedFiles}.
     */
    public static void copyUncompressedBackup(List<File> includedFiles, List<File> excludedFiles, File destDir) throws IOException {
        copyUncompressedBackup(includedFiles, excludedFiles, destDir, null);
    }

    public static void copyUncompressedBackup(List<File> includedFiles, List<File> excludedFiles, File destDir,
                                              java.util.function.BiConsumer<File, Exception> errorHandler) throws IOException {
        if (!destDir.exists() && !destDir.mkdirs()) {
            throw new IOException("Failed to create uncompressed backup directory: " + destDir);
        }
        Set<Path> excludedPaths = normalizePaths(excludedFiles);
        Path destNorm = destDir.toPath().toAbsolutePath().normalize();
        excludedPaths.add(destNorm);

        for (File source : includedFiles) {
            if (source == null || !source.exists()) continue;
            Path sourceNorm = source.toPath().toAbsolutePath().normalize();
            if (isExcluded(sourceNorm, excludedPaths)) continue;
            try {
                if (source.isDirectory()) {
                    copyDirectoryRecursive(sourceNorm, destDir.toPath().resolve(source.getName()), excludedPaths);
                } else {
                    Path target = destDir.toPath().resolve(source.getName());
                    if (target.getParent() != null) Files.createDirectories(target.getParent());
                    Files.copy(sourceNorm, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
                }
            } catch (Exception e) {
                if (errorHandler != null) errorHandler.accept(source, e);
                else if (e instanceof IOException) throw (IOException) e;
                else throw new IOException(e);
            }
        }
    }

    private static void copyDirectoryRecursive(Path sourceDir, Path targetDir, Set<Path> excludedPaths) throws IOException {
        Files.createDirectories(targetDir);
        File[] children = sourceDir.toFile().listFiles();
        if (children == null) return;
        for (File child : children) {
            Path childNorm = child.toPath().toAbsolutePath().normalize();
            if (isExcluded(childNorm, excludedPaths)) continue;
            Path childTarget = targetDir.resolve(child.getName());
            if (child.isDirectory()) {
                copyDirectoryRecursive(childNorm, childTarget, excludedPaths);
            } else if (child.isFile()) {
                Files.copy(childNorm, childTarget, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
            }
        }
    }

    /**
     * Computes a deterministic hex CRC-32 checksum over all included files (excluding {@code excludedFiles}).
     */
    public static String computeBackupCrc32(List<File> includedFiles, List<File> excludedFiles) throws IOException {
        Set<Path> excludedPaths = normalizePaths(excludedFiles);
        TreeSet<Path> uniqueFiles = new TreeSet<>();
        for (File source : includedFiles) {
            if (source == null || !source.exists()) continue;
            collectFiles(source.toPath().toAbsolutePath().normalize(), excludedPaths, uniqueFiles);
        }
        CRC32 crc32 = new CRC32();
        byte[] buffer = new byte[65536];
        for (Path file : uniqueFiles) {
            byte[] nameBytes = file.toString().getBytes(StandardCharsets.UTF_8);
            crc32.update(nameBytes, 0, nameBytes.length);
            crc32.update(0);
            try (InputStream in = Files.newInputStream(file)) {
                int read;
                while ((read = in.read(buffer)) != -1) {
                    crc32.update(buffer, 0, read);
                }
            }
            crc32.update(0);
        }
        return String.format("%08x", crc32.getValue());
    }

    private static void collectFiles(Path current, Set<Path> excludedPaths, Set<Path> out) {
        if (isExcluded(current, excludedPaths)) return;
        File f = current.toFile();
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children == null) return;
            for (File child : children) {
                collectFiles(child.toPath().toAbsolutePath().normalize(), excludedPaths, out);
            }
        } else if (f.isFile()) {
            out.add(current);
        }
    }

    private static Set<Path> normalizePaths(List<File> files) {
        Set<Path> paths = new HashSet<>();
        if (files == null) return paths;
        for (File f : files) {
            if (f != null) paths.add(f.toPath().toAbsolutePath().normalize());
        }
        return paths;
    }

    private static boolean isExcluded(Path candidate, Set<Path> excludedPaths) {
        for (Path excluded : excludedPaths) {
            if (candidate.startsWith(excluded)) return true;
        }
        return false;
    }

}
