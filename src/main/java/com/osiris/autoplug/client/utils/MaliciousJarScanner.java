/*
 * Copyright (c) 2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.utils;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Static bytecode scanner for JAR files that inspects Java classfile constant pools for potentially
 * dangerous API usage and computes a 0–100% safety score (issue #16).
 */
public class MaliciousJarScanner {

    public enum Severity {
        CRITICAL(45),
        HIGH(10),
        MEDIUM(5);

        public final int penalty;

        Severity(int penalty) {
            this.penalty = penalty;
        }
    }

    public static final class Finding {
        public final String ruleId;
        public final Severity severity;
        public final String description;
        public final Set<String> classes = new LinkedHashSet<>();

        public Finding(String ruleId, Severity severity, String description) {
            this.ruleId = ruleId;
            this.severity = severity;
            this.description = description;
        }
    }

    public static final class JarScanReport {
        public final File jarFile;
        public final int classesScanned;
        public final int safetyScore;
        public final List<Finding> findings;
        public final String error;

        public JarScanReport(File jarFile, int classesScanned, int safetyScore, List<Finding> findings, String error) {
            this.jarFile = jarFile;
            this.classesScanned = classesScanned;
            this.safetyScore = safetyScore;
            this.findings = findings;
            this.error = error;
        }
    }

    public List<JarScanReport> scanDirectory(File dir) throws IOException {
        if (dir == null || !dir.isDirectory()) {
            throw new IOException("Directory does not exist: " + dir);
        }
        List<JarScanReport> reports = new ArrayList<>();
        File[] files = dir.listFiles();
        if (files == null) return reports;
        Arrays.sort(files, Comparator.comparing(File::getName, String.CASE_INSENSITIVE_ORDER));
        for (File f : files) {
            if (f.isFile() && f.getName().toLowerCase(Locale.ROOT).endsWith(".jar")) {
                reports.add(scanJar(f));
            }
        }
        return reports;
    }

    public JarScanReport scanJar(File jarFile) {
        if (jarFile == null || !jarFile.isFile()) {
            return new JarScanReport(jarFile, 0, 0, Collections.emptyList(), "File does not exist");
        }
        Map<String, Finding> findingsMap = new LinkedHashMap<>();
        int classesScanned = 0;
        try (ZipFile zip = new ZipFile(jarFile)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory() || !entry.getName().endsWith(".class")) continue;
                classesScanned++;
                String className = entry.getName().substring(0, entry.getName().length() - 6).replace('/', '.');
                try (InputStream in = zip.getInputStream(entry)) {
                    Set<String> symbols = readConstantPoolUtf8s(in);
                    evaluateSymbols(className, symbols, findingsMap);
                } catch (Exception ignored) {
                    // Skip malformed or obfuscated class entries without aborting the scan
                }
            }
        } catch (Exception e) {
            return new JarScanReport(jarFile, classesScanned, 0, Collections.emptyList(), e.getMessage());
        }

        int penalty = 0;
        for (Finding f : findingsMap.values()) {
            penalty += f.severity.penalty;
        }
        int score = Math.max(0, Math.min(100, 100 - penalty));
        return new JarScanReport(jarFile, classesScanned, score, new ArrayList<>(findingsMap.values()), null);
    }

    private static void evaluateSymbols(String className, Set<String> symbols, Map<String, Finding> findings) {
        if (symbols.contains("java/lang/ProcessBuilder")) {
            record(findings, "PROCESS_EXEC", Severity.CRITICAL,
                    "Spawns external OS processes via ProcessBuilder", className);
        }
        if (symbols.contains("java/lang/Runtime") && symbols.contains("exec")) {
            record(findings, "RUNTIME_EXEC", Severity.CRITICAL,
                    "Executes OS commands via Runtime.exec()", className);
        }
        if (symbols.contains("java/net/URLClassLoader") || symbols.contains("defineClass")
                || symbols.contains("javax/script/ScriptEngineManager")) {
            record(findings, "DYNAMIC_CODE_EXEC", Severity.CRITICAL,
                    "Loads or executes dynamic bytecode/scripts at runtime", className);
        }
        if (symbols.contains("setOp") && (symbols.contains("org/bukkit/entity/Player")
                || symbols.contains("org/bukkit/OfflinePlayer") || symbols.contains("org/bukkit/permissions/ServerOperator"))) {
            record(findings, "FORCE_OP", Severity.CRITICAL,
                    "Modifies player operator (OP) status via setOp()", className);
        }
        if (symbols.contains("loadLibrary") && symbols.contains("java/lang/System")) {
            record(findings, "NATIVE_CODE", Severity.CRITICAL,
                    "Loads native system libraries via System.loadLibrary()", className);
        }
        if (symbols.contains("javax/naming/InitialContext") || containsSubstring(symbols, "${jndi:")) {
            record(findings, "JNDI_LOOKUP", Severity.CRITICAL,
                    "References JNDI lookup / Log4Shell-style injection pattern", className);
        }
        if (containsSubstring(symbols, "dl.mcas.gg") || containsSubstring(symbols, "skyrage.de")
                || containsSubstring(symbols, "files.skyrage.de") || containsSubstring(symbols, "stage0.jar")
                || containsSubstring(symbols, "85.217.144.130") || containsSubstring(symbols, "107.189.3.101")
                || containsSubstring(symbols, "libwebgl64.jar")) {
            record(findings, "FRACTUREISER_IOC", Severity.CRITICAL,
                    "Contains known Minecraft supply-chain malware IoC (fractureiser/skyrage)", className);
        }
        if (containsSubstring(symbols, "discord.com/api/webhooks")
                && (containsSubstring(symbols, ".ssh") || containsSubstring(symbols, "general.yml")
                || containsSubstring(symbols, "launcher_accounts.json"))) {
            record(findings, "CREDENTIAL_EXFIL", Severity.CRITICAL,
                    "Combines Discord webhook URL with credential/key file access", className);
        }
        if (symbols.contains("javax/crypto/Cipher")) {
            record(findings, "CRYPTO_API", Severity.HIGH,
                    "Uses javax.crypto.Cipher (could encrypt files/payloads)", className);
        }
        if (symbols.contains("java/net/Socket") || symbols.contains("java/net/ServerSocket")
                || symbols.contains("java/net/HttpURLConnection") || symbols.contains("java/net/URL")) {
            record(findings, "NETWORK_IO", Severity.HIGH,
                    "Performs direct network/socket/URL connections", className);
        }
        if (symbols.contains("java/lang/reflect/Method") && symbols.contains("setAccessible")) {
            record(findings, "REFLECTION_BYPASS", Severity.HIGH,
                    "Uses reflection with setAccessible() to bypass access checks", className);
        }
        if (symbols.contains("java/nio/file/Files") || symbols.contains("java/io/File")) {
            record(findings, "FILESYSTEM_IO", Severity.MEDIUM,
                    "Accesses local filesystem (java.io.File / java.nio.file.Files)", className);
        }
        if (symbols.contains("getenv") && symbols.contains("java/lang/System")) {
            record(findings, "ENV_ACCESS", Severity.MEDIUM,
                    "Reads system environment variables via System.getenv()", className);
        }
    }

    private static boolean containsSubstring(Set<String> symbols, String needle) {
        String lowerNeedle = needle.toLowerCase(Locale.ROOT);
        for (String s : symbols) {
            if (s != null && s.toLowerCase(Locale.ROOT).contains(lowerNeedle)) {
                return true;
            }
        }
        return false;
    }

    private static void record(Map<String, Finding> findings, String ruleId, Severity severity, String desc, String className) {
        Finding f = findings.computeIfAbsent(ruleId, k -> new Finding(ruleId, severity, desc));
        if (f.classes.size() < 5) {
            f.classes.add(className);
        }
    }

    /**
     * Parses the JVM classfile constant pool header and returns all CONSTANT_Utf8 strings.
     */
    public static Set<String> readConstantPoolUtf8s(InputStream rawIn) throws IOException {
        DataInputStream in = new DataInputStream(new BufferedInputStream(rawIn));
        int magic = in.readInt();
        if (magic != 0xCAFEBABE) {
            return Collections.emptySet();
        }
        in.readUnsignedShort(); // minor
        in.readUnsignedShort(); // major
        int cpCount = in.readUnsignedShort();
        Set<String> utf8s = new HashSet<>();
        for (int i = 1; i < cpCount; i++) {
            int tag = in.readUnsignedByte();
            switch (tag) {
                case 1: // CONSTANT_Utf8
                    utf8s.add(in.readUTF());
                    break;
                case 3: // Integer
                case 4: // Float
                case 9: // Fieldref
                case 10: // Methodref
                case 11: // InterfaceMethodref
                case 12: // NameAndType
                case 17: // Dynamic
                case 18: // InvokeDynamic
                    in.skipBytes(4);
                    break;
                case 5: // Long
                case 6: // Double
                    in.skipBytes(8);
                    i++; // 8-byte constants consume two pool entries
                    break;
                case 7: // Class
                case 8: // String
                case 16: // MethodType
                case 19: // Module
                case 20: // Package
                    in.skipBytes(2);
                    break;
                case 15: // MethodHandle
                    in.skipBytes(3);
                    break;
                default:
                    // Unknown tag; abort parsing this class safely
                    return utf8s;
            }
        }
        return utf8s;
    }
}
