/*
 * Copyright (c) 2026 Osiris-Team.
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
import com.osiris.autoplug.client.tasks.updater.plugins.MinecraftPlugin;
import com.osiris.jlib.search.Version;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Plugin update checker for PaperMC's Hangar platform (https://hangar.papermc.io) (issue #256).
 */
public class HangarSearch {
    private final String apiBaseUrl;

    public HangarSearch() {
        this("https://hangar.papermc.io/api/v1");
    }

    public HangarSearch(String apiBaseUrl) {
        this.apiBaseUrl = apiBaseUrl.endsWith("/") ? apiBaseUrl.substring(0, apiBaseUrl.length() - 1) : apiBaseUrl;
    }

    /**
     * Searches Hangar for the latest compatible version of a plugin.
     *
     * @param plugin      the plugin with {@code hangarId} set to slug or {@code owner/slug}
     * @param platform    Hangar platform name: {@code PAPER}, {@code VELOCITY}, or {@code WATERFALL}
     * @param mcVersion   target Minecraft version (optional)
     * @param strictCheck if true, skips versions explicitly incompatible with {@code mcVersion}
     */
    public SearchResult search(MinecraftPlugin plugin, String platform, String mcVersion, boolean strictCheck) {
        Exception exception = null;
        SearchResult.Type resultType = SearchResult.Type.UP_TO_DATE;
        String latestVersion = null;
        String downloadUrl = null;
        String downloadType = ".jar";
        String fileName = null;
        String sha256 = null;
        long createdAtMs = -1L;

        try {
            String projectId = normalizeProjectId(plugin.hangarId);
            if (projectId == null || projectId.isEmpty()) {
                throw new IllegalArgumentException("hangar-id is empty");
            }
            String hangarPlatform = normalizePlatform(platform);
            String url = apiBaseUrl + "/projects/" + projectId + "/versions?limit=25&platform="
                    + URLEncoder.encode(hangarPlatform, "UTF-8");

            JsonObject root = getJson(url).getAsJsonObject();
            JsonArray versions = root.has("result") && root.get("result").isJsonArray()
                    ? root.getAsJsonArray("result")
                    : new JsonArray();

            JsonObject selected = null;
            for (JsonElement el : versions) {
                JsonObject ver = el.getAsJsonObject();
                JsonObject downloads = ver.has("downloads") && ver.get("downloads").isJsonObject()
                        ? ver.getAsJsonObject("downloads") : null;
                if (downloads == null || !downloads.has(hangarPlatform)) continue;

                if (strictCheck && !plugin.forceLatest && mcVersion != null && !mcVersion.trim().isEmpty()) {
                    List<String> deps = extractPlatformVersions(ver, hangarPlatform);
                    if (!VersionCompatibility.isCompatible(mcVersion, deps)) {
                        continue;
                    }
                }
                selected = ver;
                break;
            }

            if (selected == null) {
                SearchResult notFound = new SearchResult(plugin, SearchResult.Type.RESOURCE_NOT_FOUND, null, null, ".jar", null, null, false);
                return notFound;
            }

            String rawName = selected.has("name") && !selected.get("name").isJsonNull()
                    ? selected.get("name").getAsString() : "";
            latestVersion = rawName.replaceAll("[^0-9.]", "");
            if (latestVersion.isEmpty()) latestVersion = rawName;

            if (selected.has("createdAt") && !selected.get("createdAt").isJsonNull()) {
                createdAtMs = com.osiris.autoplug.client.safety.ReleaseMaturityGate
                        .parseTimestampMs(selected.get("createdAt").getAsString());
            }

            JsonObject platformDl = selected.getAsJsonObject("downloads").getAsJsonObject(hangarPlatform);
            if (platformDl.has("downloadUrl") && !platformDl.get("downloadUrl").isJsonNull()) {
                downloadUrl = platformDl.get("downloadUrl").getAsString();
            } else if (platformDl.has("externalUrl") && !platformDl.get("externalUrl").isJsonNull()) {
                downloadUrl = platformDl.get("externalUrl").getAsString();
            }
            if (platformDl.has("fileInfo") && platformDl.get("fileInfo").isJsonObject()) {
                JsonObject fi = platformDl.getAsJsonObject("fileInfo");
                if (fi.has("name") && !fi.get("name").isJsonNull()) {
                    fileName = fi.get("name").getAsString();
                    if (fileName.contains(".")) {
                        downloadType = fileName.substring(fileName.lastIndexOf("."));
                    }
                }
                if (fi.has("sha256Hash") && !fi.get("sha256Hash").isJsonNull()) {
                    sha256 = fi.get("sha256Hash").getAsString();
                }
            }
            if (downloadUrl == null || downloadUrl.isEmpty()) {
                throw new Exception("Hangar version '" + rawName + "' has no download URL for platform " + hangarPlatform);
            }

            if (Version.isLatestBigger(plugin.getVersion() == null ? "0" : plugin.getVersion(), latestVersion)) {
                resultType = SearchResult.Type.UPDATE_AVAILABLE;
            }
        } catch (Exception e) {
            exception = e;
            resultType = SearchResult.Type.API_ERROR;
        }

        SearchResult rs = new SearchResult(plugin, resultType, latestVersion, downloadUrl, downloadType, null, null, false);
        rs.setException(exception);
        rs.fileName = fileName;
        rs.sha256 = sha256;
        rs.releaseTimestampMs = createdAtMs;
        return rs;
    }

    public static String normalizeProjectId(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        while (trimmed.startsWith("/")) trimmed = trimmed.substring(1);
        while (trimmed.endsWith("/")) trimmed = trimmed.substring(0, trimmed.length() - 1);
        // Hangar API v1 accepts either slug or author/slug; if author/slug is given, slug is after '/'
        if (trimmed.contains("/")) {
            String[] parts = trimmed.split("/");
            return parts[parts.length - 1];
        }
        return trimmed;
    }

    public static String normalizePlatform(String serverSoftware) {
        if (serverSoftware == null) return "PAPER";
        String lower = serverSoftware.trim().toLowerCase(Locale.ROOT);
        if (lower.equals("velocity")) return "VELOCITY";
        if (lower.equals("waterfall") || lower.equals("bungeecord") || lower.equals("bungee")) return "WATERFALL";
        return "PAPER";
    }

    private static List<String> extractPlatformVersions(JsonObject versionObj, String platform) {
        List<String> out = new ArrayList<>();
        if (!versionObj.has("platformDependencies") || !versionObj.get("platformDependencies").isJsonObject()) {
            return out;
        }
        JsonObject deps = versionObj.getAsJsonObject("platformDependencies");
        if (deps.has(platform) && deps.get(platform).isJsonArray()) {
            for (JsonElement el : deps.getAsJsonArray(platform)) {
                if (el != null && !el.isJsonNull()) out.add(el.getAsString());
            }
        }
        return out;
    }

    private static JsonElement getJson(String urlString) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlString).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(20000);
        conn.setRequestProperty("User-Agent", "AutoPlug-Client - https://autoplug.one");
        conn.setRequestProperty("Accept", "application/json");
        try {
            int code = conn.getResponseCode();
            if (code != 200) throw new IOException("Hangar API returned HTTP " + code + " for " + urlString);
            try (InputStream in = conn.getInputStream();
                 InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                return JsonParser.parseReader(reader);
            }
        } finally {
            conn.disconnect();
        }
    }
}
