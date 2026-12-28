/*
 * Copyright (c) 2021-2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.tasks.updater.search;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.osiris.autoplug.client.configs.UpdaterConfig;
import com.osiris.jlib.search.Version;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Unified GitHub update checker supporting Releases (stable, pre-release, any) and automatic
 * fallback (or explicit {@code release-type: actions}) to GitHub Actions workflow artifacts (#157, #192, #258).
 */
public class GithubSearch {
    public static final String RELEASE_LATEST = "latest";
    public static final String RELEASE_PRE_RELEASE = "pre-release";
    public static final String RELEASE_ANY = "any";
    public static final String RELEASE_ACTIONS = "actions";

    private final String apiBaseUrl;
    private final String tokenOverride;

    public GithubSearch() {
        this("https://api.github.com", null);
    }

    public GithubSearch(String apiBaseUrl, String tokenOverride) {
        this.apiBaseUrl = apiBaseUrl.endsWith("/") ? apiBaseUrl.substring(0, apiBaseUrl.length() - 1) : apiBaseUrl;
        this.tokenOverride = tokenOverride;
    }

    /**
     * Resolves a configured GitHub token from UpdaterConfig or the GITHUB_TOKEN environment variable.
     */
    public static String resolveGithubToken() {
        try {
            String cfg = new UpdaterConfig().github_token.asString();
            if (cfg != null && !cfg.trim().isEmpty()) return cfg.trim();
        } catch (Exception ignored) {
        }
        String env = System.getenv("GITHUB_TOKEN");
        if (env != null && !env.trim().isEmpty()) return env.trim();
        return null;
    }

    /**
     * Returns true only for HTTPS URLs whose exact host is {@code api.github.com} or {@code github.com},
     * preventing token leakage to spoofed paths/domains or unencrypted HTTP endpoints.
     */
    public static boolean isTrustedGithubHost(String urlString) {
        if (urlString == null || urlString.trim().isEmpty()) return false;
        try {
            java.net.URI uri = java.net.URI.create(urlString.trim());
            if (!"https".equalsIgnoreCase(uri.getScheme())) return false;
            String host = uri.getHost();
            return "api.github.com".equalsIgnoreCase(host) || "github.com".equalsIgnoreCase(host);
        } catch (Exception e) {
            return false;
        }
    }

    public static JsonElement getGithubJson(String urlString, String token) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlString).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(20000);
        conn.setRequestProperty("User-Agent", "AutoPlug-Client - https://autoplug.one");
        conn.setRequestProperty("Accept", "application/vnd.github+json");
        if (token != null && !token.trim().isEmpty()) {
            conn.setRequestProperty("Authorization", "Bearer " + token.trim());
        }
        try {
            int code = conn.getResponseCode();
            if (code != 200) {
                throw new IOException("GitHub API returned HTTP " + code + " for " + urlString);
            }
            try (InputStream in = conn.getInputStream();
                 InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                return JsonParser.parseReader(reader);
            }
        } finally {
            conn.disconnect();
        }
    }

    public SearchResult search(String githubRepoName, String githubAssetName, String version) {
        return search(githubRepoName, githubAssetName, version, RELEASE_LATEST);
    }

    /**
     * Unified GitHub lookup:
     * 1) If {@code releaseType} is {@code actions}, searches GitHub Actions workflow artifacts directly.
     * 2) Otherwise checks GitHub Releases ({@code latest}, {@code pre-release}, or {@code any}).
     * 3) If no matching Release / asset is found and a GitHub token is available, automatically falls back
     *    to GitHub Actions workflow artifacts so users only need to configure {@code repo-name} (and optional {@code asset-name}).
     */
    public SearchResult search(String githubRepoName, String githubAssetName, String version, String releaseType) {
        String token = tokenOverride != null ? tokenOverride : resolveGithubToken();
        String normalizedType = normalizeReleaseType(releaseType);

        if (RELEASE_ACTIONS.equals(normalizedType)) {
            return new GithubActionsSearch(apiBaseUrl, token)
                    .search(githubRepoName, null, null, githubAssetName, parseArtifactId(version));
        }

        Exception exception = null;
        SearchResult.Type resultType = SearchResult.Type.UP_TO_DATE;
        String downloadUrl = null;
        String downloadType = ".jar";
        String latestVersion = null;
        String fileName = null;
        long publishedMs = -1L;
        try {
            JsonObject selectedRelease = fetchRelease(githubRepoName, normalizedType, token);
            if (selectedRelease == null) {
                throw new Exception("No matching GitHub release (" + normalizedType + ") found for " + githubRepoName);
            }
            if (selectedRelease.has("published_at") && !selectedRelease.get("published_at").isJsonNull()) {
                publishedMs = com.osiris.autoplug.client.safety.ReleaseMaturityGate
                        .parseTimestampMs(selectedRelease.get("published_at").getAsString());
            } else if (selectedRelease.has("created_at") && !selectedRelease.get("created_at").isJsonNull()) {
                publishedMs = com.osiris.autoplug.client.safety.ReleaseMaturityGate
                        .parseTimestampMs(selectedRelease.get("created_at").getAsString());
            }

            latestVersion = selectedRelease.get("tag_name").getAsString();
            if (latestVersion != null)
                latestVersion = latestVersion.replaceAll("[^0-9.]", "");

            if (latestVersion == null) latestVersion = "";
            if (Version.isLatestBigger(version == null ? "0" : version, latestVersion))
                resultType = SearchResult.Type.UPDATE_AVAILABLE;

            // Sort release assets by name length (shortest first)
            List<JsonObject> sortedArtifactObjects = new ArrayList<>();
            for (JsonElement e : selectedRelease.getAsJsonArray("assets")) {
                JsonObject obj = e.getAsJsonObject();
                String name = obj.get("name").getAsString();
                if (sortedArtifactObjects.isEmpty()) sortedArtifactObjects.add(obj);
                else {
                    int finalIndex = 0;
                    boolean isSmaller = false;
                    for (int i = 0; i < sortedArtifactObjects.size(); i++) {
                        String n = sortedArtifactObjects.get(i).get("name").getAsString();
                        if (name.length() < n.length()) {
                            isSmaller = true;
                            finalIndex = i;
                            break;
                        }
                    }
                    if (!isSmaller) sortedArtifactObjects.add(obj);
                    else sortedArtifactObjects.add(finalIndex, obj);
                }
            }

            JsonObject matched = matchAsset(sortedArtifactObjects, githubAssetName);
            if (matched != null) {
                fileName = matched.get("name").getAsString();
                downloadUrl = matched.get("browser_download_url").getAsString();
                if (fileName.contains("."))
                    downloadType = fileName.substring(fileName.lastIndexOf("."));
            }

            if (downloadUrl == null) {
                List<String> names = new ArrayList<>();
                for (JsonObject obj : sortedArtifactObjects) {
                    names.add(obj.get("name").getAsString());
                }
                throw new Exception("Failed to find an asset-name containing '" + githubAssetName + "' inside of " + Arrays.toString(names.toArray()));
            }
        } catch (Exception e) {
            // Automatic cascade: if Releases failed or had no matching asset and a GitHub token is present,
            // fall back to checking GitHub Actions workflow artifacts (#258).
            if (token != null && !token.trim().isEmpty()) {
                SearchResult actionsResult = new GithubActionsSearch(apiBaseUrl, token)
                        .search(githubRepoName, null, null, githubAssetName, parseArtifactId(version));
                if (SearchResult.isMatchFound(actionsResult)) {
                    return actionsResult;
                }
            }
            exception = e;
            resultType = SearchResult.Type.API_ERROR;
        }

        SearchResult rs = new SearchResult(null, resultType, latestVersion, downloadUrl, downloadType, null, null, false);
        rs.setException(exception);
        rs.fileName = fileName;
        rs.releaseTimestampMs = publishedMs;
        return rs;
    }

    private JsonObject fetchRelease(String githubRepoName, String releaseType, String token) throws IOException {
        if (RELEASE_LATEST.equals(releaseType)) {
            return getGithubJson(apiBaseUrl + "/repos/" + githubRepoName + "/releases/latest", token).getAsJsonObject();
        }
        JsonArray releases = getGithubJson(apiBaseUrl + "/repos/" + githubRepoName + "/releases?per_page=30", token).getAsJsonArray();
        for (JsonElement el : releases) {
            JsonObject release = el.getAsJsonObject();
            if (release.has("draft") && release.get("draft").getAsBoolean()) continue;
            boolean isPrerelease = release.has("prerelease") && release.get("prerelease").getAsBoolean();
            if (RELEASE_PRE_RELEASE.equals(releaseType)) {
                if (isPrerelease) return release;
            } else {
                return release;
            }
        }
        return null;
    }

    private static long parseArtifactId(String version) {
        if (version == null) return 0L;
        String clean = version.trim();
        if (clean.matches("\\d+")) {
            try {
                return Long.parseLong(clean);
            } catch (NumberFormatException ignored) {
            }
        }
        return 0L;
    }

    private static JsonObject matchAsset(List<JsonObject> sortedArtifacts, String assetName) {
        if (assetName == null || assetName.trim().isEmpty()) {
            for (JsonObject obj : sortedArtifacts) {
                String n = obj.get("name").getAsString().toLowerCase(Locale.ROOT);
                if (n.endsWith(".jar") || n.endsWith(".zip")) return obj;
            }
            return sortedArtifacts.isEmpty() ? null : sortedArtifacts.get(0);
        }
        // First pass: exact case contains
        for (JsonObject obj : sortedArtifacts) {
            String n = obj.get("name").getAsString();
            if (n.contains(assetName)) return obj;
        }
        // Second pass: case-insensitive contains
        String lowerQuery = assetName.toLowerCase(Locale.ROOT);
        for (JsonObject obj : sortedArtifacts) {
            String n = obj.get("name").getAsString().toLowerCase(Locale.ROOT);
            if (n.contains(lowerQuery)) return obj;
        }
        return null;
    }

    public static String normalizeReleaseType(String releaseType) {
        if (releaseType == null || releaseType.trim().isEmpty()) return RELEASE_LATEST;
        String lower = releaseType.trim().toLowerCase(Locale.ROOT);
        if (lower.equals("actions") || lower.equals("workflow") || lower.equals("dev")) {
            return RELEASE_ACTIONS;
        }
        if (lower.equals("pre-release") || lower.equals("prerelease") || lower.equals("pre") || lower.equals("beta")) {
            return RELEASE_PRE_RELEASE;
        }
        if (lower.equals("any") || lower.equals("all")) {
            return RELEASE_ANY;
        }
        return RELEASE_LATEST;
    }
}
