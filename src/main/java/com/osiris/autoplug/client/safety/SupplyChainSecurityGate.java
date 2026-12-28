/*
 * Copyright (c) 2021-2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.safety;

import com.osiris.autoplug.client.configs.SafetyConfig;
import com.osiris.autoplug.client.tasks.updater.search.SearchResult;
import com.osiris.autoplug.client.utils.GD;
import com.osiris.autoplug.client.utils.MaliciousJarScanner;
import com.osiris.jlib.logger.AL;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.*;

/**
 * Supply-chain security gate executed on downloaded artifacts BEFORE installation into production.
 * <ul>
 *     <li>Verifies cryptographic artifact hashes (SHA-512 / SHA-256 / SHA-1) when exposed by the provider.</li>
 *     <li>Runs {@link MaliciousJarScanner} bytecode &amp; supply-chain IoC heuristics and quarantines risky JARs.</li>
 * </ul>
 */
public final class SupplyChainSecurityGate {

    public static final class GateResult {
        public final boolean allowed;
        public final String summary;
        @Nullable
        public final File quarantinedFile;
        @Nullable
        public final MaliciousJarScanner.JarScanReport scanReport;

        public GateResult(boolean allowed, String summary, @Nullable File quarantinedFile,
                          @Nullable MaliciousJarScanner.JarScanReport scanReport) {
            this.allowed = allowed;
            this.summary = summary;
            this.quarantinedFile = quarantinedFile;
            this.scanReport = scanReport;
        }
    }

    private SupplyChainSecurityGate() {
    }

    @NotNull
    public static GateResult inspectFromConfig(@NotNull File downloadedFile,
                                               @Nullable String artifactName,
                                               @Nullable SearchResult searchResult) {
        try {
            SafetyConfig cfg = new SafetyConfig();
            boolean verifyHashes = cfg.verify_hashes_enable.asBoolean();
            boolean malwareScan = cfg.malware_scan_enable.asBoolean();
            if (!verifyHashes && !malwareScan) {
                return new GateResult(true, "Supply-chain security gate disabled.", null, null);
            }
            File quarantineDir = new File(GD.WORKING_DIR, "autoplug/quarantine");
            return inspect(
                    downloadedFile,
                    artifactName,
                    searchResult,
                    verifyHashes,
                    malwareScan,
                    cfg.malware_scan_min_safety_score.asInt(),
                    cfg.malware_scan_block_on_critical.asBoolean(),
                    quarantineDir
            );
        } catch (Exception e) {
            AL.warn("SupplyChainSecurityGate failed to load config; continuing without block: " + e.getMessage());
            return new GateResult(true, "Supply-chain config unavailable.", null, null);
        }
    }

    @NotNull
    public static GateResult inspect(@NotNull File downloadedFile,
                                     @Nullable String artifactName,
                                     @Nullable SearchResult searchResult,
                                     boolean verifyHashes,
                                     boolean malwareScan,
                                     int minSafetyScore,
                                     boolean blockOnCritical,
                                     @NotNull File quarantineDir) {
        String label = artifactName != null && !artifactName.isEmpty() ? artifactName : downloadedFile.getName();
        if (!downloadedFile.isFile()) {
            return new GateResult(false, "Artifact missing: " + downloadedFile.getAbsolutePath(), null, null);
        }

        // 1. Provider cryptographic hash verification
        if (verifyHashes && searchResult != null) {
            String hashError = verifyExpectedHashes(downloadedFile, searchResult);
            if (hashError != null) {
                File q = quarantineArtifact(downloadedFile, quarantineDir, label, hashError, null);
                return new GateResult(false, "Blocked " + label + ": " + hashError, q, null);
            }
        }

        // 2. Pre-install JAR static bytecode & IoC scanner
        if (malwareScan && downloadedFile.getName().toLowerCase(Locale.ROOT).endsWith(".jar")) {
            MaliciousJarScanner scanner = new MaliciousJarScanner();
            MaliciousJarScanner.JarScanReport report = scanner.scanJar(downloadedFile);
            if (report.error != null) {
                File q = quarantineArtifact(downloadedFile, quarantineDir, label,
                        "JAR scan failed (corrupted or unreadable archive): " + report.error, report);
                return new GateResult(false, "Blocked " + label + ": unreadable JAR (" + report.error + ")", q, report);
            }

            List<MaliciousJarScanner.Finding> criticals = new ArrayList<>();
            for (MaliciousJarScanner.Finding f : report.findings) {
                if (f.severity == MaliciousJarScanner.Severity.CRITICAL) {
                    criticals.add(f);
                }
            }

            if ((blockOnCritical && !criticals.isEmpty()) || report.safetyScore < minSafetyScore) {
                StringBuilder reason = new StringBuilder();
                reason.append("Malware/security scan blocked ").append(label)
                        .append(" (score=").append(report.safetyScore).append("%, min=")
                        .append(minSafetyScore).append("%, critical=").append(criticals.size()).append(")");
                if (!report.findings.isEmpty()) {
                    reason.append(": ");
                    for (int i = 0; i < Math.min(3, report.findings.size()); i++) {
                        if (i > 0) reason.append("; ");
                        MaliciousJarScanner.Finding f = report.findings.get(i);
                        reason.append("[").append(f.severity).append(" ").append(f.ruleId).append("] ").append(f.description);
                    }
                }
                File q = quarantineArtifact(downloadedFile, quarantineDir, label, reason.toString(), report);
                return new GateResult(false, reason.toString(), q, report);
            }

            return new GateResult(true,
                    "Passed supply-chain checks (" + label + ", score=" + report.safetyScore + "%).", null, report);
        }

        return new GateResult(true, "Passed supply-chain checks (" + label + ").", null, null);
    }

    @Nullable
    public static String verifyExpectedHashes(@NotNull File file, @NotNull SearchResult sr) {
        try {
            if (sr.sha512 != null && !sr.sha512.trim().isEmpty()) {
                String actual = computeHash(file, "SHA-512");
                if (!sr.sha512.trim().equalsIgnoreCase(actual)) {
                    return "SHA-512 mismatch (expected=" + sr.sha512.trim() + ", actual=" + actual + ")";
                }
            }
            if (sr.sha256 != null && !sr.sha256.trim().isEmpty()) {
                String actual = computeHash(file, "SHA-256");
                if (!sr.sha256.trim().equalsIgnoreCase(actual)) {
                    return "SHA-256 mismatch (expected=" + sr.sha256.trim() + ", actual=" + actual + ")";
                }
            }
            if (sr.sha1 != null && !sr.sha1.trim().isEmpty()) {
                String actual = computeHash(file, "SHA-1");
                if (!sr.sha1.trim().equalsIgnoreCase(actual)) {
                    return "SHA-1 mismatch (expected=" + sr.sha1.trim() + ", actual=" + actual + ")";
                }
            }
            return null;
        } catch (Exception e) {
            return "Failed to compute artifact hash: " + e.getMessage();
        }
    }

    @NotNull
    public static String computeHash(@NotNull File file, @NotNull String algorithm) throws Exception {
        MessageDigest digest = MessageDigest.getInstance(algorithm);
        try (InputStream in = new BufferedInputStream(new FileInputStream(file), 65536)) {
            byte[] buf = new byte[65536];
            int read;
            while ((read = in.read(buf)) != -1) {
                digest.update(buf, 0, read);
            }
        }
        byte[] raw = digest.digest();
        StringBuilder sb = new StringBuilder(raw.length * 2);
        for (byte b : raw) {
            sb.append(String.format("%02x", b & 0xff));
        }
        return sb.toString();
    }

    @NotNull
    public static String sha256(@NotNull File file) throws Exception {
        return computeHash(file, "SHA-256");
    }

    @Nullable
    public static File quarantineArtifact(@NotNull File file,
                                          @NotNull File quarantineDir,
                                          @NotNull String label,
                                          @NotNull String reason,
                                          @Nullable MaliciousJarScanner.JarScanReport report) {
        try {
            if (!quarantineDir.exists()) quarantineDir.mkdirs();
            String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date());
            String safeFileName = file.getName().replaceAll("[^A-Za-z0-9._-]", "_");
            File target = new File(quarantineDir, stamp + "-" + safeFileName);
            Files.copy(file.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);

            File reportFile = new File(quarantineDir, stamp + "-" + safeFileName + ".report.txt");
            StringBuilder sb = new StringBuilder();
            sb.append("Artifact: ").append(label).append('\n');
            sb.append("Original File: ").append(file.getAbsolutePath()).append('\n');
            sb.append("Quarantined At: ").append(new Date()).append('\n');
            sb.append("Reason: ").append(reason).append('\n');
            if (report != null) {
                sb.append("Safety Score: ").append(report.safetyScore).append("%\n");
                sb.append("Classes Scanned: ").append(report.classesScanned).append('\n');
                for (MaliciousJarScanner.Finding f : report.findings) {
                    sb.append(" - [").append(f.severity).append("] ").append(f.ruleId)
                            .append(": ").append(f.description)
                            .append(" (").append(String.join(", ", f.classes)).append(")\n");
                }
            }
            Files.write(reportFile.toPath(), sb.toString().getBytes(StandardCharsets.UTF_8));
            return target;
        } catch (Exception e) {
            AL.warn("Failed to quarantine artifact " + file.getName() + ": " + e.getMessage());
            return null;
        }
    }
}
