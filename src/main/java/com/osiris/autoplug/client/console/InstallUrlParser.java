/*
 * Copyright (c) 2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.console;

import java.net.URI;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses URLs passed to {@code .install plugin url <url>} / {@code .install mod url <url>} (issue #237).
 * Recognizes direct {@code .jar} URLs as well as platform pages (Spigot, Modrinth, Hangar, GitHub, Bukkit/CurseForge).
 */
public final class InstallUrlParser {

    public enum SourceType {
        DIRECT_JAR,
        SPIGOT,
        BUKKIT,
        MODRINTH,
        HANGAR,
        GITHUB,
        CURSEFORGE
    }

    public static final class ParsedUrl {
        public final SourceType type;
        public final String identifier;
        public final String originalUrl;

        public ParsedUrl(SourceType type, String identifier, String originalUrl) {
            this.type = type;
            this.identifier = identifier;
            this.originalUrl = originalUrl;
        }
    }

    private static final Pattern SPIGOT_PATTERN = Pattern.compile("/resources/(?:[^/]+\\.)?(\\d+)(?:/|$)");
    private static final Pattern MODRINTH_PATTERN = Pattern.compile("/(?:plugin|mod|datapack|project)/([A-Za-z0-9_-]+)(?:/|$)");
    private static final Pattern HANGAR_PATTERN = Pattern.compile("^/([^/]+)/([^/]+)(?:/|$)");
    private static final Pattern GITHUB_REPO_PATTERN = Pattern.compile("^/([^/]+)/([^/]+)(?:/releases/?)?$");

    private InstallUrlParser() {
    }

    public static ParsedUrl parse(String rawUrl) throws IllegalArgumentException {
        if (rawUrl == null || rawUrl.trim().isEmpty()) {
            throw new IllegalArgumentException("URL cannot be empty.");
        }
        String trimmed = rawUrl.trim();
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid URL: " + trimmed, e);
        }
        String scheme = uri.getScheme();
        if (scheme == null || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))) {
            throw new IllegalArgumentException("URL must start with http:// or https:// : " + trimmed);
        }
        String host = uri.getHost() != null ? uri.getHost().toLowerCase(Locale.ROOT) : "";
        String path = uri.getPath() != null ? uri.getPath() : "";

        // 1. Direct .jar URL (e.g. direct download link or GitHub release asset .jar)
        if (path.toLowerCase(Locale.ROOT).endsWith(".jar")) {
            return new ParsedUrl(SourceType.DIRECT_JAR, trimmed, trimmed);
        }

        // 2. Known platform pages (Osiris-Team comment on #237)
        if (host.endsWith("spigotmc.org")) {
            Matcher m = SPIGOT_PATTERN.matcher(path);
            if (m.find()) {
                return new ParsedUrl(SourceType.SPIGOT, m.group(1), trimmed);
            }
        }
        if (host.endsWith("modrinth.com")) {
            Matcher m = MODRINTH_PATTERN.matcher(path);
            if (m.find()) {
                return new ParsedUrl(SourceType.MODRINTH, m.group(1), trimmed);
            }
        }
        if (host.equals("hangar.papermc.io")) {
            Matcher m = HANGAR_PATTERN.matcher(path);
            if (m.find()) {
                return new ParsedUrl(SourceType.HANGAR, m.group(2), trimmed);
            }
        }
        if (host.equals("github.com") || host.equals("www.github.com")) {
            Matcher m = GITHUB_REPO_PATTERN.matcher(path);
            if (m.find()) {
                return new ParsedUrl(SourceType.GITHUB, m.group(1) + "/" + m.group(2), trimmed);
            }
        }

        throw new IllegalArgumentException("Direct download URL must end with '.jar' (or point to a supported Spigot/Modrinth/Hangar/GitHub page): " + trimmed);
    }

    public static String extractFileNameFromUrl(String rawUrl, String fallback) {
        try {
            String path = URI.create(rawUrl).getPath();
            if (path != null && !path.isEmpty()) {
                int slash = path.lastIndexOf('/');
                String name = slash >= 0 ? path.substring(slash + 1) : path;
                if (!name.isEmpty()) return name;
            }
        } catch (Exception ignored) {
        }
        return fallback;
    }
}
