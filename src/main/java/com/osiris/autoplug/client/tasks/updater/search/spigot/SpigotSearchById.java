/*
 * Copyright (c) 2021-2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.tasks.updater.search.spigot;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.osiris.autoplug.client.tasks.updater.plugins.MinecraftPlugin;
import com.osiris.autoplug.client.tasks.updater.search.SearchResult;
import com.osiris.autoplug.client.tasks.updater.search.VersionCompatibility;
import com.osiris.jlib.json.Json;
import com.osiris.jlib.logger.AL;
import com.osiris.jlib.search.Version;

import java.util.ArrayList;
import java.util.List;

public class SpigotSearchById {
    private final String apiBaseUrl;

    public SpigotSearchById() {
        this("https://api.spiget.org/v2");
    }

    public SpigotSearchById(String apiBaseUrl) {
        this.apiBaseUrl = apiBaseUrl.endsWith("/") ? apiBaseUrl.substring(0, apiBaseUrl.length() - 1) : apiBaseUrl;
    }

    public SearchResult search(MinecraftPlugin plugin) {
        return search(plugin, null, false);
    }

    /**
     * Searches Spiget for the latest release of a plugin by Spigot resource ID.
     * When {@code strictVersionCheck} is true (issue #244) and the resource explicitly declares
     * {@code testedVersions} that do not include {@code mcVersion}, the update is skipped (returns UP_TO_DATE).
     * Missing or empty {@code testedVersions} metadata is treated as compatible.
     */
    public SearchResult search(MinecraftPlugin plugin, String mcVersion, boolean strictVersionCheck) {
        int spigotId = plugin.getSpigotId();
        Exception exception = null;

        String url = apiBaseUrl + "/resources/" + spigotId + "/versions?size=1&sort=-releaseDate";
        AL.debug(this.getClass(), "[" + plugin.getName() + "] Fetching latest release... (" + url + ")");
        String latest = null;
        String type = null;
        String downloadUrl = null;
        SearchResult.Type code = SearchResult.Type.UP_TO_DATE;
        boolean isPremium = false;
        long releaseTs = -1L;
        try {
            // Get the latest version
            JsonObject latestVersionObj = Json.getAsJsonArray(url).get(0).getAsJsonObject();
            latest = latestVersionObj.get("name").getAsString();
            if (latestVersionObj.has("releaseDate") && !latestVersionObj.get("releaseDate").isJsonNull()) {
                releaseTs = com.osiris.autoplug.client.safety.ReleaseMaturityGate
                        .parseTimestampMs(latestVersionObj.get("releaseDate").getAsString());
            }
            if (latest != null)
                latest = latest.replaceAll("[^0-9.]", ""); // Before passing over remove everything except numbers and dots

            // Get the file type, premium flag, and testedVersions in a single request
            String url1 = apiBaseUrl + "/resources/" + spigotId;
            AL.debug(this.getClass(), "[" + plugin.getName() + "] Fetching resource details... (" + url1 + ")");
            JsonObject resource = Json.getAsObject(url1);
            JsonObject json = resource.getAsJsonObject("file");
            isPremium = resource.has("premium") && !resource.get("premium").isJsonNull()
                    && Boolean.parseBoolean(resource.get("premium").getAsString());
            type = json.get("type").getAsString();

            // Download over the spiget api
            downloadUrl = apiBaseUrl + "/resources/" + spigotId + "/download";

            boolean compatible = true;
            if (strictVersionCheck && !plugin.forceLatest && mcVersion != null && !mcVersion.trim().isEmpty()) {
                List<String> testedVersions = extractTestedVersions(resource);
                compatible = VersionCompatibility.isCompatible(mcVersion, testedVersions);
                if (!compatible) {
                    AL.debug(this.getClass(), "[" + plugin.getName() + "] Skipping Spigot update " + latest
                            + ": not compatible with MC " + mcVersion + " (testedVersions=" + testedVersions + ")");
                }
            }

            if (compatible && Version.isLatestBigger(plugin.getVersion(), latest == null ? "0" : latest))
                code = SearchResult.Type.UPDATE_AVAILABLE;
        } catch (Exception e) {
            exception = e;
            code = SearchResult.Type.API_ERROR;
        }

        AL.debug(this.getClass(), "[" + plugin.getName() + "] Finished check with results: code:" + code + " latest:" + latest + " downloadURL:" + downloadUrl + " type:" + type + " ");
        SearchResult result = new SearchResult(plugin, code, latest, downloadUrl, type, String.valueOf(spigotId), null, isPremium);
        result.releaseTimestampMs = releaseTs;
        result.setException(exception);
        return result;
    }

    public static List<String> extractTestedVersions(JsonObject resource) {
        List<String> versions = new ArrayList<>();
        if (resource == null || !resource.has("testedVersions") || !resource.get("testedVersions").isJsonArray()) {
            return versions;
        }
        JsonArray arr = resource.getAsJsonArray("testedVersions");
        for (JsonElement el : arr) {
            if (el != null && !el.isJsonNull()) {
                String v = el.getAsString().trim();
                if (!v.isEmpty()) versions.add(v);
            }
        }
        return versions;
    }
}
