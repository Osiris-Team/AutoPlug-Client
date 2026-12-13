/*
 * Copyright (c) 2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.tasks.updater.search;

import com.osiris.jlib.search.Version;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fetches plugin/mod updates from Maven repositories (including EngineHub's Maven repo for WorldGuard/WorldEdit
 * dev SNAPSHOT builds as well as release repositories) using standard {@code maven-metadata.xml} (issue #115).
 */
public class MavenSearch {

    /**
     * Searches a Maven repository for the latest release or SNAPSHOT jar.
     *
     * @param repoUrl        Repository base URL (e.g. {@code https://maven.enginehub.org/repo}) OR direct version directory URL
     * @param groupId        Maven groupId (e.g. {@code com.sk89q.worldguard}); optional if {@code repoUrl} already points to the artifact/version directory
     * @param artifactId     Maven artifactId (e.g. {@code worldguard-bukkit}); optional if {@code repoUrl} already points to the artifact/version directory
     * @param targetVersion  Specific version or SNAPSHOT track (e.g. {@code 7.0.7-SNAPSHOT}), or null/empty to pick the latest from artifact-level metadata
     * @param currentVersion Currently installed version/snapshot timestamp
     */
    public SearchResult search(String repoUrl, String groupId, String artifactId, String targetVersion, String currentVersion) {
        Exception exception = null;
        SearchResult.Type resultType = SearchResult.Type.UP_TO_DATE;
        String latestVersion = null;
        String downloadUrl = null;
        String fileName = null;
        String downloadType = ".jar";

        try {
            if (repoUrl == null || repoUrl.trim().isEmpty()) {
                throw new IllegalArgumentException("Maven repo-url is empty");
            }
            String baseDir = buildBaseDir(repoUrl.trim(), groupId, artifactId);
            String resolvedArtifactId = (artifactId != null && !artifactId.trim().isEmpty())
                    ? artifactId.trim()
                    : inferArtifactIdFromUrl(baseDir, targetVersion);

            String versionDir;
            String resolvedVersion = (targetVersion != null && !targetVersion.trim().isEmpty()) ? targetVersion.trim() : null;

            if (resolvedVersion == null) {
                // Check metadata at baseDir: could be either artifact-level or already a SNAPSHOT version dir
                String metaXml = fetchText(baseDir + "/maven-metadata.xml");
                if (metaXml.contains("<snapshot>") || metaXml.contains("<snapshotVersions>")) {
                    resolvedVersion = extractTag(metaXml, "version");
                    if (resolvedArtifactId == null) resolvedArtifactId = extractTag(metaXml, "artifactId");
                    versionDir = baseDir;
                    return buildSnapshotResult(metaXml, versionDir, resolvedArtifactId, resolvedVersion, currentVersion);
                } else {
                    if (resolvedArtifactId == null) resolvedArtifactId = extractTag(metaXml, "artifactId");
                    resolvedVersion = extractLatestVersionFromArtifactMetadata(metaXml);
                    if (resolvedVersion == null) {
                        throw new Exception("Could not determine latest version from " + baseDir + "/maven-metadata.xml");
                    }
                    versionDir = baseDir + "/" + resolvedVersion;
                }
            } else {
                versionDir = baseDir.endsWith("/" + resolvedVersion) ? baseDir : (baseDir + "/" + resolvedVersion);
            }

            if (resolvedVersion.endsWith("-SNAPSHOT")) {
                String snapXml = fetchText(versionDir + "/maven-metadata.xml");
                if (resolvedArtifactId == null) resolvedArtifactId = extractTag(snapXml, "artifactId");
                return buildSnapshotResult(snapXml, versionDir, resolvedArtifactId, resolvedVersion, currentVersion);
            } else {
                latestVersion = resolvedVersion;
                fileName = resolvedArtifactId + "-" + resolvedVersion + ".jar";
                downloadUrl = versionDir + "/" + fileName;
                if (isNewerVersion(currentVersion, latestVersion)) {
                    resultType = SearchResult.Type.UPDATE_AVAILABLE;
                }
            }
        } catch (Exception e) {
            exception = e;
            resultType = SearchResult.Type.API_ERROR;
        }

        SearchResult rs = new SearchResult(null, resultType, latestVersion, downloadUrl, downloadType, null, null, false);
        rs.setException(exception);
        rs.fileName = fileName;
        return rs;
    }

    private SearchResult buildSnapshotResult(String snapXml, String versionDir, String artifactId, String baseVersion, String currentVersion) throws Exception {
        String resolvedSnapValue = extractSnapshotJarValue(snapXml);
        if (resolvedSnapValue == null) {
            String ts = extractTag(snapXml, "timestamp");
            String build = extractTag(snapXml, "buildNumber");
            if (ts != null && build != null && baseVersion != null) {
                resolvedSnapValue = baseVersion.replace("-SNAPSHOT", "") + "-" + ts + "-" + build;
            }
        }
        if (resolvedSnapValue == null) {
            throw new Exception("Could not determine snapshot artifact version from " + versionDir + "/maven-metadata.xml");
        }
        String fileName = artifactId + "-" + resolvedSnapValue + ".jar";
        String downloadUrl = versionDir + "/" + fileName;
        String normalizedLatest = resolvedSnapValue.replaceAll("[^0-9.]", "");
        String normalizedCurrent = currentVersion == null ? "0" : currentVersion.replaceAll("[^0-9.]", "");
        SearchResult.Type type = (!normalizedLatest.equals(normalizedCurrent)
                && (normalizedCurrent.isEmpty() || Version.isLatestBigger(normalizedCurrent, normalizedLatest)))
                ? SearchResult.Type.UPDATE_AVAILABLE
                : SearchResult.Type.UP_TO_DATE;
        SearchResult rs = new SearchResult(null, type, normalizedLatest, downloadUrl, ".jar", null, null, false);
        rs.fileName = fileName;
        return rs;
    }

    public static String extractLatestVersionFromArtifactMetadata(String xml) {
        String release = extractTag(xml, "release");
        if (release != null && !release.isEmpty()) return release;
        String latest = extractTag(xml, "latest");
        if (latest != null && !latest.isEmpty()) return latest;
        List<String> versions = extractAllTags(xml, "version");
        return versions.isEmpty() ? null : versions.get(versions.size() - 1);
    }

    public static String extractSnapshotJarValue(String xml) {
        Pattern blockPattern = Pattern.compile("<snapshotVersion>(.*?)</snapshotVersion>", Pattern.DOTALL);
        Matcher m = blockPattern.matcher(xml);
        String fallback = null;
        while (m.find()) {
            String block = m.group(1);
            String ext = extractTag(block, "extension");
            String classifier = extractTag(block, "classifier");
            String value = extractTag(block, "value");
            if ("jar".equalsIgnoreCase(ext) && value != null) {
                if (classifier == null || classifier.isEmpty()) {
                    return value;
                }
                if (fallback == null && !classifier.equalsIgnoreCase("sources") && !classifier.equalsIgnoreCase("javadoc")) {
                    fallback = value;
                }
            }
        }
        return fallback;
    }

    private static String buildBaseDir(String repoUrl, String groupId, String artifactId) {
        String clean = repoUrl.endsWith("/") ? repoUrl.substring(0, repoUrl.length() - 1) : repoUrl;
        if (groupId != null && !groupId.trim().isEmpty() && artifactId != null && !artifactId.trim().isEmpty()) {
            return clean + "/" + groupId.trim().replace('.', '/') + "/" + artifactId.trim();
        }
        return clean;
    }

    private static String inferArtifactIdFromUrl(String baseDir, String targetVersion) {
        String[] parts = baseDir.split("/");
        if (parts.length == 0) return null;
        String last = parts[parts.length - 1];
        if ((last.endsWith("-SNAPSHOT") || (targetVersion != null && last.equals(targetVersion))) && parts.length >= 2) {
            return parts[parts.length - 2];
        }
        return last;
    }

    private static boolean isNewerVersion(String currentVersion, String latestVersion) {
        String cur = currentVersion == null ? "0" : currentVersion.replaceAll("[^0-9.]", "");
        String lat = latestVersion == null ? "0" : latestVersion.replaceAll("[^0-9.]", "");
        if (cur.isEmpty()) cur = "0";
        if (lat.isEmpty()) return false;
        return Version.isLatestBigger(cur, lat);
    }

    private static String extractTag(String xml, String tag) {
        Matcher m = Pattern.compile("<" + tag + ">\\s*([^<]+?)\\s*</" + tag + ">").matcher(xml);
        return m.find() ? m.group(1).trim() : null;
    }

    private static List<String> extractAllTags(String xml, String tag) {
        List<String> list = new ArrayList<>();
        Matcher m = Pattern.compile("<" + tag + ">\\s*([^<]+?)\\s*</" + tag + ">").matcher(xml);
        while (m.find()) list.add(m.group(1).trim());
        return list;
    }

    private static String fetchText(String urlString) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlString).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(20000);
        conn.setRequestProperty("User-Agent", "AutoPlug-Client - https://autoplug.one");
        try {
            int code = conn.getResponseCode();
            if (code != 200) throw new IOException("Maven repo returned HTTP " + code + " for " + urlString);
            try (InputStream in = conn.getInputStream()) {
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
        } finally {
            conn.disconnect();
        }
    }
}
