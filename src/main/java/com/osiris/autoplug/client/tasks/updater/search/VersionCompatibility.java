/*
 * Copyright (c) 2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.tasks.updater.search;

import java.util.Collection;
import java.util.Locale;

/**
 * Shared Minecraft version compatibility matching for strict plugin version checks (issue #244).
 * Handles exact versions ("1.20.4"), minor-series entries ("1.20"), and range syntax ("1.20-1.21.4", "1.20.x").
 */
public final class VersionCompatibility {
    private VersionCompatibility() {
    }

    /**
     * Checks if {@code mcVersion} is compatible with {@code supportedVersions}.
     * If {@code supportedVersions} is null or empty (missing metadata), returns {@code true}
     * so plugins without declared metadata are not falsely rejected.
     */
    public static boolean isCompatible(String mcVersion, Collection<String> supportedVersions) {
        if (mcVersion == null || mcVersion.trim().isEmpty()) return true;
        if (supportedVersions == null || supportedVersions.isEmpty()) return true;
        String target = normalizeMcVersion(mcVersion);
        if (target.isEmpty()) return true;

        boolean sawAnyVersionToken = false;
        for (String entry : supportedVersions) {
            if (entry == null || entry.trim().isEmpty()) continue;
            sawAnyVersionToken = true;
            if (matchesSingle(target, entry.trim())) return true;
        }
        return !sawAnyVersionToken;
    }

    public static boolean matchesSingle(String targetMcVersion, String declaredEntry) {
        String target = normalizeMcVersion(targetMcVersion);
        String declared = declaredEntry.trim().toLowerCase(Locale.ROOT);
        if (target.isEmpty() || declared.isEmpty()) return true;

        // Handle range like "1.20-1.21.4" or "1.19.4 - 1.21"
        if (declared.contains("-")) {
            String[] parts = declared.split("-", 2);
            String low = normalizeMcVersion(parts[0]);
            String high = normalizeMcVersion(parts[1]);
            if (!low.isEmpty() && !high.isEmpty()) {
                return compareMcVersion(target, low) >= 0 && compareMcVersion(target, high) <= 0;
            }
        }

        // Handle wildcard like "1.20.x" or "1.20.*"
        if (declared.endsWith(".x") || declared.endsWith(".*")) {
            String prefix = normalizeMcVersion(declared.substring(0, declared.length() - 2));
            return !prefix.isEmpty() && (target.equals(prefix) || target.startsWith(prefix + "."));
        }

        String normDeclared = normalizeMcVersion(declared);
        if (normDeclared.isEmpty()) return false;
        if (target.equals(normDeclared)) return true;

        // Spigot's testedVersions lists minor versions like "1.20" to mean all 1.20.x patches
        String[] declaredParts = normDeclared.split("\\.");
        if (declaredParts.length == 2 && target.startsWith(normDeclared + ".")) {
            return true;
        }
        // Or target is "1.20" and declared is "1.20.4"
        String[] targetParts = target.split("\\.");
        if (targetParts.length == 2 && normDeclared.startsWith(target + ".")) {
            return true;
        }
        return false;
    }

    public static String normalizeMcVersion(String raw) {
        if (raw == null) return "";
        // Extract first x.y or x.y.z version token (e.g. "CB 1.20.4-R0.1" -> "1.20.4")
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+\\.\\d+(?:\\.\\d+)?)").matcher(raw);
        return m.find() ? m.group(1) : "";
    }

    public static int compareMcVersion(String a, String b) {
        int[] pa = parseParts(a);
        int[] pb = parseParts(b);
        for (int i = 0; i < 3; i++) {
            int cmp = Integer.compare(pa[i], pb[i]);
            if (cmp != 0) return cmp;
        }
        return 0;
    }

    private static int[] parseParts(String v) {
        int[] out = new int[3];
        if (v == null || v.isEmpty()) return out;
        String[] parts = v.split("\\.");
        for (int i = 0; i < Math.min(3, parts.length); i++) {
            try {
                out[i] = Integer.parseInt(parts[i]);
            } catch (NumberFormatException ignored) {
            }
        }
        return out;
    }
}
