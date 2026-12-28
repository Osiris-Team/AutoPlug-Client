/*
 * Copyright (c) 2021-2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.safety;

import com.osiris.autoplug.client.tasks.backup.TaskBackup;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.crypto.Cipher;
import javax.crypto.CipherInputStream;
import javax.crypto.CipherOutputStream;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.SecureRandom;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Backup Integrity Verification, Size-Anomaly Detection &amp; Streaming AES-256-GCM Encryption.
 * <p>
 * Encrypted format ({@code .apenc}):
 * <ul>
 *     <li>Bytes 0..5: ASCII magic {@code APENC1}</li>
 *     <li>Bytes 6..21: 16-byte random PBKDF2 salt</li>
 *     <li>Bytes 22..33: 12-byte random AES-GCM IV</li>
 *     <li>Bytes 34..EOF: AES-256-GCM ciphertext + 128-bit authentication tag</li>
 * </ul>
 * Key derivation: {@code PBKDF2WithHmacSHA256}, 200,000 iterations, 256-bit key.
 */
public final class BackupSafetyService {

    public static final String ENCRYPTED_EXTENSION = ".apenc";
    private static final byte[] MAGIC = "APENC1".getBytes(StandardCharsets.US_ASCII);
    private static final int SALT_BYTES = 16;
    private static final int IV_BYTES = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final int PBKDF2_ITERATIONS = 200_000;
    private static final int KEY_BITS = 256;

    public static final class VerificationResult {
        public final boolean valid;
        public final long sizeBytes;
        public final int entriesVerified;
        public final List<String> warnings = new ArrayList<>();
        @Nullable
        public final String error;

        public VerificationResult(boolean valid, long sizeBytes, int entriesVerified, @Nullable String error) {
            this.valid = valid;
            this.sizeBytes = sizeBytes;
            this.entriesVerified = entriesVerified;
            this.error = error;
        }
    }

    private BackupSafetyService() {
    }

    /**
     * Verifies backup integrity (full ZIP entry stream read/CRC validation or non-empty uncompressed folder)
     * plus checks for suspicious size drops relative to the previous backup.
     */
    @NotNull
    public static VerificationResult verifyBackup(@NotNull File backupArtifact,
                                                  @Nullable File backupDir,
                                                  long minSizeBytes,
                                                  int maxSizeDropPercent) {
        if (!backupArtifact.exists()) {
            return new VerificationResult(false, 0L, 0, "Backup artifact does not exist: " + backupArtifact.getAbsolutePath());
        }

        long actualSize;
        int entries = 0;

        if (backupArtifact.isFile() && backupArtifact.getName().toLowerCase(Locale.ROOT).endsWith(".zip")) {
            actualSize = backupArtifact.length();
            try (ZipFile zf = new ZipFile(backupArtifact)) {
                byte[] buf = new byte[65536];
                Enumeration<? extends ZipEntry> en = zf.entries();
                while (en.hasMoreElements()) {
                    ZipEntry entry = en.nextElement();
                    if (entry.isDirectory()) continue;
                    entries++;
                    try (InputStream in = zf.getInputStream(entry)) {
                        while (in.read(buf) != -1) {
                            // Stream through to trigger CRC & decompression verification
                        }
                    }
                }
            } catch (Exception e) {
                return new VerificationResult(false, actualSize, entries,
                        "Corrupted ZIP archive (" + backupArtifact.getName() + "): " + e.getMessage());
            }
            if (entries == 0) {
                return new VerificationResult(false, actualSize, 0,
                        "Backup ZIP contains 0 files (" + backupArtifact.getName() + ").");
            }
        } else if (backupArtifact.isDirectory()) {
            long[] stats = measureDirectory(backupArtifact);
            actualSize = stats[0];
            entries = (int) stats[1];
            if (entries == 0) {
                return new VerificationResult(false, actualSize, 0,
                        "Uncompressed backup directory contains 0 files (" + backupArtifact.getName() + ").");
            }
        } else {
            actualSize = backupArtifact.length();
            entries = 1;
        }

        VerificationResult res = new VerificationResult(true, actualSize, entries, null);
        if (minSizeBytes > 0 && actualSize < minSizeBytes) {
            res.warnings.add("Backup size (" + actualSize + " bytes) is below configured minimum (" + minSizeBytes + " bytes).");
        }

        if (backupDir != null && maxSizeDropPercent > 0) {
            long prevSize = findPreviousBackupSize(backupDir, backupArtifact);
            if (prevSize > 0 && actualSize < prevSize) {
                double dropPct = ((double) (prevSize - actualSize) * 100.0) / (double) prevSize;
                if (dropPct >= maxSizeDropPercent) {
                    res.warnings.add(String.format(Locale.ROOT,
                            "Size anomaly: backup shrank by %.1f%% compared to previous backup (%d -> %d bytes; threshold: %d%%).",
                            dropPct, prevSize, actualSize, maxSizeDropPercent));
                }
            }
        }
        return res;
    }

    /**
     * Encrypts {@code plaintextFile} into {@code encryptedOutput} using authenticated AES-256-GCM
     * with PBKDF2-HMAC-SHA256 key derivation.
     */
    @NotNull
    public static File encryptFile(@NotNull File plaintextFile,
                                   @NotNull File encryptedOutput,
                                   @NotNull char[] passphrase) throws Exception {
        if (passphrase.length == 0) {
            throw new IllegalArgumentException("Backup encryption passphrase must not be empty.");
        }
        if (!plaintextFile.isFile()) {
            throw new FileNotFoundException("Plaintext backup not found: " + plaintextFile.getAbsolutePath());
        }

        SecureRandom rng = new SecureRandom();
        byte[] salt = new byte[SALT_BYTES];
        byte[] iv = new byte[IV_BYTES];
        rng.nextBytes(salt);
        rng.nextBytes(iv);

        SecretKeySpec key = deriveKey(passphrase, salt);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));

        if (encryptedOutput.getParentFile() != null) encryptedOutput.getParentFile().mkdirs();
        File tmp = new File(encryptedOutput.getAbsolutePath() + ".tmp");
        try (OutputStream rawOut = new BufferedOutputStream(new FileOutputStream(tmp), 65536)) {
            rawOut.write(MAGIC);
            rawOut.write(salt);
            rawOut.write(iv);
            try (InputStream in = new BufferedInputStream(new FileInputStream(plaintextFile), 65536);
                 CipherOutputStream cos = new CipherOutputStream(rawOut, cipher)) {
                byte[] buf = new byte[65536];
                int read;
                while ((read = in.read(buf)) != -1) {
                    cos.write(buf, 0, read);
                }
            }
        } catch (Exception e) {
            tmp.delete();
            throw e;
        }
        Files.move(tmp.toPath(), encryptedOutput.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        return encryptedOutput;
    }

    /**
     * Decrypts an {@code APENC1} AES-256-GCM backup file back to plaintext.
     * Fails with {@link javax.crypto.AEADBadTagException} (wrapped in IOException) if passphrase is wrong or data is tampered.
     */
    @NotNull
    public static File decryptFile(@NotNull File encryptedFile,
                                   @NotNull File plaintextOutput,
                                   @NotNull char[] passphrase) throws Exception {
        if (passphrase.length == 0) {
            throw new IllegalArgumentException("Backup decryption passphrase must not be empty.");
        }
        if (!encryptedFile.isFile()) {
            throw new FileNotFoundException("Encrypted backup not found: " + encryptedFile.getAbsolutePath());
        }

        File tmp = new File(plaintextOutput.getAbsolutePath() + ".tmp");
        try (InputStream rawIn = new BufferedInputStream(new FileInputStream(encryptedFile), 65536)) {
            byte[] magic = readExact(rawIn, MAGIC.length);
            if (!Arrays.equals(MAGIC, magic)) {
                throw new IOException("Invalid encrypted backup header (expected APENC1 format).");
            }
            byte[] salt = readExact(rawIn, SALT_BYTES);
            byte[] iv = readExact(rawIn, IV_BYTES);

            SecretKeySpec key = deriveKey(passphrase, salt);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));

            if (plaintextOutput.getParentFile() != null) plaintextOutput.getParentFile().mkdirs();
            try (CipherInputStream cis = new CipherInputStream(rawIn, cipher);
                 OutputStream out = new BufferedOutputStream(new FileOutputStream(tmp), 65536)) {
                byte[] buf = new byte[65536];
                int read;
                while ((read = cis.read(buf)) != -1) {
                    out.write(buf, 0, read);
                }
            }
        } catch (Exception e) {
            tmp.delete();
            throw e;
        }
        Files.move(tmp.toPath(), plaintextOutput.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        return plaintextOutput;
    }

    private static SecretKeySpec deriveKey(char[] passphrase, byte[] salt) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(passphrase, salt, PBKDF2_ITERATIONS, KEY_BITS);
        try {
            SecretKeyFactory skf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            byte[] keyBytes = skf.generateSecret(spec).getEncoded();
            return new SecretKeySpec(keyBytes, "AES");
        } finally {
            spec.clearPassword();
        }
    }

    private static byte[] readExact(InputStream in, int len) throws IOException {
        byte[] out = new byte[len];
        int offset = 0;
        while (offset < len) {
            int r = in.read(out, offset, len - offset);
            if (r < 0) throw new EOFException("Truncated encrypted backup header.");
            offset += r;
        }
        return out;
    }

    private static long findPreviousBackupSize(@NotNull File backupDir, @NotNull File currentArtifact) {
        List<File> entries = TaskBackup.listBackupEntries(backupDir);
        File best = null;
        for (File e : entries) {
            if (e.getAbsolutePath().equals(currentArtifact.getAbsolutePath())) continue;
            if (best == null || e.lastModified() > best.lastModified()) {
                best = e;
            }
        }
        if (best == null) return -1L;
        return best.isDirectory() ? measureDirectory(best)[0] : best.length();
    }

    private static long[] measureDirectory(@NotNull File dir) {
        long size = 0L;
        long count = 0L;
        Deque<File> stack = new ArrayDeque<>();
        stack.push(dir);
        while (!stack.isEmpty()) {
            File cur = stack.pop();
            File[] children = cur.listFiles();
            if (children == null) continue;
            for (File f : children) {
                if (f.isDirectory()) {
                    stack.push(f);
                } else if (f.isFile()) {
                    size += f.length();
                    count++;
                }
            }
        }
        return new long[]{size, count};
    }
}
