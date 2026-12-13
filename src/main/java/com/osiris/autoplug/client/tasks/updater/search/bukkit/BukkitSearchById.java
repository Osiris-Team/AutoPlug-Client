/*
 * Copyright (c) 2021-2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.tasks.updater.search.bukkit;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.osiris.autoplug.client.tasks.updater.plugins.MinecraftPlugin;
import com.osiris.autoplug.client.tasks.updater.search.SearchResult;
import com.osiris.autoplug.client.tasks.updater.search.VersionCompatibility;
import com.osiris.jlib.json.Json;
import com.osiris.jlib.logger.AL;
import com.osiris.jlib.search.Version;

import java.util.Collections;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class BukkitSearchById {
    private final String apiBaseUrl;

    public BukkitSearchById() {
        this("https://api.curseforge.com");
    }

    public BukkitSearchById(String apiBaseUrl) {
        this.apiBaseUrl = apiBaseUrl.endsWith("/") ? apiBaseUrl.substring(0, apiBaseUrl.length() - 1) : apiBaseUrl;
    }

    public SearchResult search(MinecraftPlugin plugin) {
        return search(plugin, null, false);
    }

    /**
     * Searches BukkitDev's servermods API for a plugin release.
     * When {@code strictVersionCheck} is true (issue #244), scans from newest to oldest and selects
     * the latest release compatible with {@code mcVersion} (entries with missing {@code gameVersion}
     * metadata are treated as compatible).
     */
    public SearchResult search(MinecraftPlugin plugin, String mcVersion, boolean strictVersionCheck) {
        AL.debug(this.getClass(), "[" + plugin.getName() + "] Performing bukkit search by id");
        int bukkitId = plugin.getBukkitId();

        String url = apiBaseUrl + "/servermods/files?projectIds=" + bukkitId;
        AL.debug(this.getClass(), "[" + plugin.getName() + "] Fetching latest release... (" + url + ")");

        Exception exception = null;
        JsonArray versions;
        JsonObject json = null;
        String latest = null;
        String downloadUrl = null;
        String downloadType = "unknown";
        SearchResult.Type code = SearchResult.Type.UP_TO_DATE;
        try {
            versions = Json.getAsJsonArray(url);
            if (versions == null || versions.size() == 0) {
                return new SearchResult(plugin, SearchResult.Type.RESOURCE_NOT_FOUND, null, null, downloadType, null, String.valueOf(bukkitId), false);
            }

            if (strictVersionCheck && !plugin.forceLatest && mcVersion != null && !mcVersion.trim().isEmpty()) {
                for (int i = versions.size() - 1; i >= 0; i--) {
                    JsonObject candidate = versions.get(i).getAsJsonObject();
                    JsonElement gv = candidate.get("gameVersion");
                    if (gv == null || gv.isJsonNull() || gv.getAsString().trim().isEmpty()
                            || VersionCompatibility.isCompatible(mcVersion, Collections.singletonList(gv.getAsString()))) {
                        json = candidate;
                        break;
                    }
                }
                if (json == null) {
                    AL.debug(this.getClass(), "[" + plugin.getName() + "] No Bukkit release compatible with MC " + mcVersion);
                    return new SearchResult(plugin, SearchResult.Type.UP_TO_DATE, plugin.getVersion(), null, ".jar", null, String.valueOf(bukkitId), false);
                }
            } else {
                json = versions.get(versions.size() - 1).getAsJsonObject();
            }

            latest = json.get("name").getAsString();
            if (latest != null)
                latest = latest.replaceAll("[^0-9.]", ""); // Before passing over remove everything except numbers and dots

            if (latest == null) latest = "";
            if (Version.isLatestBigger(plugin.getVersion(), latest))
                code = SearchResult.Type.UPDATE_AVAILABLE;

            downloadUrl = json.get("downloadUrl").getAsString();
            Matcher m = Pattern.compile("[.][^.]+$")
                    .matcher(json.get("fileName").getAsString());
            if (m.find()) {
                downloadType = m.group(0);
            } else
                throw new Exception("[" + plugin.getName() + "] Couldn't find a downloadType in fileName: " + json.get("fileName").getAsString());
        } catch (Exception e) {
            exception = e;
            code = SearchResult.Type.API_ERROR;
        }

        AL.debug(this.getClass(), "[" + plugin.getName() + "] Finished check with results: code:" + code + " latest:" + latest + " downloadURL:" + downloadUrl + " type:" + downloadType + " ");
        SearchResult result = new SearchResult(plugin, code, latest, downloadUrl, downloadType, null, String.valueOf(bukkitId), false);
        result.setException(exception);
        return result;
    }

}
