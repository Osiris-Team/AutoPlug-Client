/*
 * Copyright (c) 2024-2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.tasks.updater.search;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.osiris.autoplug.client.utils.UtilsURL;
import com.osiris.jlib.json.Json;
import com.osiris.jlib.search.Version;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

/**
 * Checks custom JSON endpoints for plugin/mod updates (#63, #222).
 * Supports:
 * <ul>
 *   <li>Standard version/download JSON schemas ({@code version_number}/{@code version} + {@code download_url}/{@code download}/{@code file}/{@code download_file})</li>
 *   <li>BlobBuilds API JSON (e.g. {@code https://blob.build/api/builds/Slimefun4/Dev} or {@code .../latest}, using {@code buildId} + {@code fileDownloadUrl})</li>
 *   <li>Generic GitHub Pages {@code builds.json} repositories (numeric build-ID map entries with {@code status: "SUCCESS"} and relative {@code target} filename)</li>
 * </ul>
 */
public class CustomCheckURL {

    public CustomCheckURL() {
    }

    public SearchResult doCustomCheck(String url, String currentVersion) {
        url = new UtilsURL().clean(url);
        Exception exception = null;
        String latest = null;
        String type = ".jar";
        String downloadUrl = null;
        String fileName = null;
        SearchResult.Type code = SearchResult.Type.UP_TO_DATE;
        try {
            JsonElement response = Json.get(url);

            // 1. Check for BlobBuilds API response (e.g. blob.build/api/builds/{project}/{channel}[/latest])
            BuildMatch blobMatch = tryParseBlobBuilds(response);
            if (blobMatch != null) {
                latest = blobMatch.version;
                downloadUrl = blobMatch.downloadUrl;
                fileName = blobMatch.fileName;
            } else {
                // 2. Check for static builds.json map (e.g. GitHub Pages builds repo like thebusybiscuit.github.io/builds/.../builds.json)
                BuildMatch staticBuildsMatch = tryParseStaticBuildsMap(response, url);
                if (staticBuildsMatch != null) {
                    latest = staticBuildsMatch.version;
                    downloadUrl = staticBuildsMatch.downloadUrl;
                    fileName = staticBuildsMatch.fileName;
                } else {
                    // 3. Generic JSON traversal for version & download URL fields
                    List<String> latestVersions = new ArrayList<>();
                    List<String> downloadUrls = new ArrayList<>();
                    traverseJson("", response, (key, value) -> {
                        String s1 = getLatestVersionIfValid(key, value);
                        if (!s1.isEmpty()) latestVersions.add(s1);

                        String s2 = getDownloadUrlIfValid(key, value);
                        if (!s2.isEmpty()) downloadUrls.add(s2);
                    });

                    if (!latestVersions.isEmpty()) latest = latestVersions.get(0);
                    if (!downloadUrls.isEmpty()) downloadUrl = downloadUrls.get(0);
                }
            }

            if (fileName != null && fileName.contains(".")) {
                type = fileName.substring(fileName.lastIndexOf("."));
            } else if (downloadUrl != null && downloadUrl.toLowerCase(java.util.Locale.ROOT).endsWith(".zip")) {
                type = ".zip";
            }

            if (latest == null) latest = "";
            if (isNewer(latest, currentVersion)) code = SearchResult.Type.UPDATE_AVAILABLE;

        } catch (Exception e) {
            exception = e;
            code = SearchResult.Type.API_ERROR;
        }

        if (downloadUrl == null && url == null)
            code = SearchResult.Type.API_ERROR;
        SearchResult result = new SearchResult(null, code, latest, downloadUrl, type, null, null, false);
        result.fileName = fileName;
        result.setException(exception);
        return result;
    }

    private static boolean isNewer(String latest, String currentVersion) {
        if (latest == null || latest.isEmpty()) return false;
        String cur = currentVersion == null ? "0" : currentVersion.replaceAll("[^0-9.]", "");
        if (cur.isEmpty()) cur = "0";
        if (latest.matches("\\d+") && cur.matches("\\d+")) {
            try {
                return Long.parseLong(latest) > Long.parseLong(cur);
            } catch (NumberFormatException ignored) {
            }
        }
        return Version.isFirstBigger(latest, cur);
    }

    private static BuildMatch tryParseBlobBuilds(JsonElement response) {
        if (response == null || !response.isJsonObject()) return null;
        JsonObject root = response.getAsJsonObject();
        if (!root.has("data") || !root.get("data").isJsonObject()) return null;
        JsonObject data = root.getAsJsonObject("data");

        // Single build object (/latest)
        if (data.has("fileDownloadUrl") && (data.has("buildId") || data.has("build_id"))) {
            return extractBlobBuildObject(data);
        }

        // Channel map: {"Dev": [ {buildId, fileDownloadUrl}, ... ]}
        BuildMatch best = null;
        long bestId = -1;
        for (Map.Entry<String, JsonElement> entry : data.entrySet()) {
            if (!entry.getValue().isJsonArray()) continue;
            JsonArray builds = entry.getValue().getAsJsonArray();
            for (JsonElement el : builds) {
                if (!el.isJsonObject()) continue;
                BuildMatch candidate = extractBlobBuildObject(el.getAsJsonObject());
                if (candidate != null) {
                    long id = parseLongOrDefault(candidate.version, -1);
                    if (id >= bestId) {
                        bestId = id;
                        best = candidate;
                    }
                }
            }
        }
        return best;
    }

    private static BuildMatch extractBlobBuildObject(JsonObject obj) {
        if (!obj.has("fileDownloadUrl") || obj.get("fileDownloadUrl").isJsonNull()) return null;
        JsonElement idEl = obj.has("buildId") ? obj.get("buildId") : obj.get("build_id");
        if (idEl == null || idEl.isJsonNull()) return null;
        String dlUrl = obj.get("fileDownloadUrl").getAsString();
        String ver = idEl.getAsString().replaceAll("[^0-9.]", "");
        String fname = dlUrl.contains("/") ? dlUrl.substring(dlUrl.lastIndexOf('/') + 1) : null;
        return new BuildMatch(ver, dlUrl, fname);
    }

    private static BuildMatch tryParseStaticBuildsMap(JsonElement response, String sourceUrl) {
        if (response == null || !response.isJsonObject()) return null;
        JsonObject root = response.getAsJsonObject();
        long bestId = -1;
        JsonObject bestObj = null;
        for (Map.Entry<String, JsonElement> entry : root.entrySet()) {
            if (!entry.getKey().matches("\\d+")) continue;
            if (!entry.getValue().isJsonObject()) continue;
            JsonObject obj = entry.getValue().getAsJsonObject();
            boolean looksLikeBuildEntry = obj.has("target") || obj.has("status") || (obj.has("id") && obj.has("sha"));
            if (!looksLikeBuildEntry) continue;
            if (obj.has("status") && !obj.get("status").isJsonNull()
                    && !"SUCCESS".equalsIgnoreCase(obj.get("status").getAsString())) {
                continue;
            }
            long id = Long.parseLong(entry.getKey());
            if (id > bestId) {
                bestId = id;
                bestObj = obj;
            }
        }
        if (bestObj == null || bestId < 0) return null;
        String target;
        if (bestObj.has("target") && !bestObj.get("target").isJsonNull()) {
            target = bestObj.get("target").getAsString().trim();
        } else {
            String project = inferProjectFromBuildsJsonUrl(sourceUrl);
            if (project == null || project.isEmpty()) return null;
            target = project + "-" + bestId + ".jar";
        }
        String resolvedUrl = target;
        if (!target.startsWith("http://") && !target.startsWith("https://") && sourceUrl != null) {
            try {
                resolvedUrl = URI.create(sourceUrl).resolve(target).toString();
            } catch (Exception ignored) {
                int slash = sourceUrl.lastIndexOf('/');
                resolvedUrl = (slash >= 0 ? sourceUrl.substring(0, slash + 1) : "") + target;
            }
        }
        return new BuildMatch(String.valueOf(bestId), resolvedUrl, target);
    }

    private static String inferProjectFromBuildsJsonUrl(String sourceUrl) {
        if (sourceUrl == null) return null;
        try {
            String path = URI.create(sourceUrl).getPath();
            if (path == null) return null;
            String[] segs = path.split("/");
            // Typical pattern: /builds/<owner>/<project>/<branch>/builds.json -> project is segs[length - 3]
            if (segs.length >= 4 && "builds.json".equalsIgnoreCase(segs[segs.length - 1])) {
                return segs[segs.length - 3];
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static long parseLongOrDefault(String s, long def) {
        try {
            return Long.parseLong(s);
        } catch (Exception e) {
            return def;
        }
    }

    private static final class BuildMatch {
        final String version;
        final String downloadUrl;
        final String fileName;

        BuildMatch(String version, String downloadUrl, String fileName) {
            this.version = version;
            this.downloadUrl = downloadUrl;
            this.fileName = fileName;
        }
    }

    /**
     * Returns empty string if not valid.
     */
    private String getLatestVersionIfValid(String key, String value) {
        if (key.equals("version_number") || key.equals("version"))
            return value.replaceAll("[^0-9.]", "");
        else return "";
    }

    /**
     * Returns empty string if not valid.
     */
    private String getDownloadUrlIfValid(String key, String value) {
        if (key.equals("download_url") || key.equals("download") || key.equals("file")
                || key.equals("download_file") || key.equals("fileDownloadUrl"))
            return value;
        else return "";
    }

    public static void traverseJson(String key, JsonElement element, BiConsumer<String, String> code) {
        if (element.isJsonObject()) {
            JsonObject obj = element.getAsJsonObject();
            for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
                traverseJson(entry.getKey(), entry.getValue(), code);
            }
        } else if (element.isJsonArray()) {
            JsonArray array = element.getAsJsonArray();
            for (JsonElement item : array) {
                traverseJson(key, item, code);
            }
        } else if (element.isJsonNull()) {
            code.accept(key, "");
        } else if (element.isJsonPrimitive()) {
            code.accept(key, element.getAsString());
        } else
            throw new IllegalArgumentException("Invalid JSON response format");
    }
}
