/*
 * Copyright (c) 2022-2024 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.tasks.updater.mods;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.osiris.autoplug.client.tasks.updater.search.SearchResult;
import com.osiris.autoplug.client.utils.UtilsURL;
import com.osiris.jlib.logger.AL;
import com.osiris.jlib.sort.QuickSort;
import org.apache.commons.lang.StringUtils;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;

public class CurseForgeAPI {
    private final String baseUrl = "https://api.curseforge.com/v1";

    /**
     * Searches CurseForge v1 API for updates for a Bukkit/Paper/Spigot plugin using its unified {@code bukkit-id} (issue #171).
     */
    public SearchResult searchUpdatePlugin(com.osiris.autoplug.client.tasks.updater.plugins.MinecraftPlugin plugin,
                                           String mcVersion, boolean strictVersionCheck) {
        Exception exception = null;
        String latest = null;
        String type = ".jar";
        String downloadUrl = null;
        String fileName = null;
        SearchResult.Type resultType = SearchResult.Type.UP_TO_DATE;
        try {
            if (plugin.getBukkitId() <= 0) {
                throw new Exception("bukkit-id (CurseForge project ID) must be > 0!");
            }
            String cfId = String.valueOf(plugin.getBukkitId());
            String url = baseUrl + "/mods/" + cfId + "/files";
            if (strictVersionCheck && !plugin.forceLatest && mcVersion != null && !mcVersion.trim().isEmpty()) {
                url += "?gameVersion=" + mcVersion.trim();
            }
            url = new UtilsURL().clean(url);
            AL.debug(this.getClass(), "[" + plugin.getName() + "] Fetching CurseForge plugin files from: " + url);
            JsonArray arr = new CurseForgeJson().getJsonObject(url).get("data").getAsJsonArray();
            if (arr.size() == 0) {
                return new SearchResult(plugin, SearchResult.Type.RESOURCE_NOT_FOUND, null, null, ".jar", null, cfId, false);
            }
            new QuickSort().sortJsonArray(arr, (thisEl, otherEl) -> {
                int thisId = thisEl.el.getAsJsonObject().get("id").getAsInt();
                int otherId = otherEl.el.getAsJsonObject().get("id").getAsInt();
                return Integer.compare(thisId, otherId);
            });
            JsonObject release = null;
            for (int i = arr.size() - 1; i >= 0; i--) {
                JsonObject candidate = arr.get(i).getAsJsonObject();
                if (!candidate.has("downloadUrl") || candidate.get("downloadUrl").isJsonNull()) continue;
                if (strictVersionCheck && !plugin.forceLatest && mcVersion != null && !mcVersion.trim().isEmpty()
                        && candidate.has("gameVersions") && candidate.get("gameVersions").isJsonArray()) {
                    java.util.List<String> gvs = new java.util.ArrayList<>();
                    for (JsonElement el : candidate.getAsJsonArray("gameVersions")) {
                        if (el != null && !el.isJsonNull()) gvs.add(el.getAsString());
                    }
                    if (!com.osiris.autoplug.client.tasks.updater.search.VersionCompatibility.isCompatible(mcVersion, gvs)) {
                        continue;
                    }
                }
                release = candidate;
                break;
            }
            if (release == null) {
                return new SearchResult(plugin, SearchResult.Type.RESOURCE_NOT_FOUND, null, null, ".jar", null, cfId, false);
            }
            fileName = release.get("fileName").getAsString();
            downloadUrl = release.get("downloadUrl").getAsString();
            long releaseTs = (release.has("fileDate") && !release.get("fileDate").isJsonNull())
                    ? com.osiris.autoplug.client.safety.ReleaseMaturityGate.parseTimestampMs(release.get("fileDate").getAsString())
                    : -1L;
            String expectedSha1 = null;
            if (release.has("hashes")) {
                for (JsonElement value : release.getAsJsonArray("hashes")) {
                    JsonObject hash = value.getAsJsonObject();
                    if (hash.get("algo").getAsInt() == 1) expectedSha1 = hash.get("value").getAsString();
                }
            }
            if (fileName.contains(".")) type = fileName.substring(fileName.lastIndexOf("."));
            latest = fileName.replaceAll("[^0-9.]", "");
            if (latest.isEmpty() && release.has("displayName")) {
                latest = release.get("displayName").getAsString().replaceAll("[^0-9.]", "");
            }
            if (plugin.getInstallationPath() != null && Files.isRegularFile(Paths.get(plugin.getInstallationPath()))) {
                if (expectedSha1 != null) {
                    String actualSha1 = com.osiris.autoplug.client.utils.UtilsCrypto.fastSHA1(new File(plugin.getInstallationPath()));
                    if (!expectedSha1.equalsIgnoreCase(actualSha1)) {
                        resultType = SearchResult.Type.UPDATE_AVAILABLE;
                    }
                } else if (com.osiris.jlib.search.Version.isLatestBigger(plugin.getVersion() == null ? "0" : plugin.getVersion(), latest)) {
                    resultType = SearchResult.Type.UPDATE_AVAILABLE;
                }
            } else {
                resultType = SearchResult.Type.UPDATE_AVAILABLE;
            }
            SearchResult okResult = new SearchResult(plugin, resultType, latest, downloadUrl, type, null, String.valueOf(plugin.getBukkitId()), false);
            okResult.fileName = fileName;
            okResult.sha1 = expectedSha1;
            okResult.releaseTimestampMs = releaseTs;
            return okResult;
        } catch (Exception e) {
            exception = e;
            resultType = SearchResult.Type.API_ERROR;
        }
        SearchResult result = new SearchResult(plugin, resultType, latest, downloadUrl, type, null, String.valueOf(plugin.getBukkitId()), false);
        result.fileName = fileName;
        result.setException(exception);
        return result;
    }

    /**
     * Requires curseforgeId not null.
     */
    public SearchResult searchUpdate(InstalledModLoader modLoader, MinecraftMod mod, String mcVersion, boolean checkNameForModLoader) {
        boolean isIdNumber = isInt(mod.curseforgeId);
        String url;
        Exception exception = null;
        String latest = null;
        String type = ".jar";
        String downloadUrl = null;
        SearchResult.Type resultType = SearchResult.Type.UP_TO_DATE;
        String modInfo = mod.getName() + "/" + (modLoader.isFabric || modLoader.isQuilt ? "fabric" : "forge");
        try {
            if (!isIdNumber) { // Determine project id, since we only got slug
                try {
                    JsonObject json = JsonParser.parseString(sendCurseforgePost(getCurseforgeMurmurHash(Paths.get(mod.installationPath)))).getAsJsonObject();
                    mod.curseforgeId = json.getAsJsonObject("data").get("exactMatches").getAsJsonArray().get(0).getAsJsonObject().get("id").getAsString();
                } catch (Exception e) {
                    throw new Exception("Failed to determine curseforge-id!", e);
                }
            }
            if (mod.curseforgeId == null) throw new Exception("Failed to determine curseforge-id!");
            modInfo += "/" + mod.curseforgeId;
            url = baseUrl + "/mods/" + mod.curseforgeId + "/files" +
                    (mod.forceLatest ? "" : "?gameVersion=" + mcVersion);
            url = new UtilsURL().clean(url);
            AL.debug(this.getClass(), modInfo + " fetch details from: " + url);
            JsonArray arr;
            try {
                arr = new CurseForgeJson().getJsonObject(url).get("data").getAsJsonArray();
            } catch (Exception e) {
                if (!isInt(mod.curseforgeId)) { // Try another url, with slug replaced _ with -
                    url = baseUrl + "/mods/" + mod.curseforgeId.replace("_", "-") + "/files" +
                            (mod.forceLatest ? "" : "?gameVersion=" + mcVersion);
                    url = new UtilsURL().clean(url);
                    AL.debug(this.getClass(), modInfo + " fetch details from: " + url);
                    arr = new CurseForgeJson().getJsonObject(url).get("data").getAsJsonArray();
                } else
                    throw e;
            }
            // Compares this object with the specified object for order.
            // Returns a negative integer, zero, or a positive integer as this object is less than, equal to, or greater than the specified objec
            new QuickSort().sortJsonArray(arr, (thisEl, otherEl) -> {
                int thisId = thisEl.el.getAsJsonObject().get("id").getAsInt();
                int otherId = otherEl.el.getAsJsonObject().get("id").getAsInt();
                return Integer.compare(thisId, otherId);
            });
            JsonObject release = null;
            for (int i = arr.size() - 1; i >= 0; i--) {
                JsonObject tempRelease = arr.get(i).getAsJsonObject();
                boolean isVersionCompatible = false, isModLoaderCompatible = false;
                if (mod.forceLatest) {
                    isVersionCompatible = true;
                } else {
                    for (JsonElement el : tempRelease.get("gameVersions").getAsJsonArray()) {
                        if (el.getAsString().equals(mcVersion)) {
                            isVersionCompatible = true;
                            break;
                        }
                    }
                }

                // If the release has no fabric or forge tag, then we expect only forge support.
                if (modLoader.isNeoForge) {
                    for (JsonElement el : tempRelease.get("gameVersions").getAsJsonArray())
                        if ("neoforge".equalsIgnoreCase(el.getAsString())) isModLoaderCompatible = true;
                } else if (modLoader.isFabric || modLoader.isQuilt) { // FABRIC or QUILT
                    for (JsonElement el : tempRelease.get("gameVersions").getAsJsonArray()) { // check if game versions contain fabric
                        if (StringUtils.containsIgnoreCase(el.getAsString(), "fabric")) {
                            isModLoaderCompatible = true;
                            break;
                        }
                    }
                    if (checkNameForModLoader && !isModLoaderCompatible) // check if name contains fabric
                        if (StringUtils.containsIgnoreCase(
                                tempRelease.get("fileName").getAsString(),
                                "fabric")) {
                            isModLoaderCompatible = true;
                        }
                } else { // FORGE
                    isModLoaderCompatible = true; // since no fabric/forge tag == forge is supported,
                    // we only need to check if it has no fabric tag
                    for (JsonElement el : tempRelease.get("gameVersions").getAsJsonArray()) {
                        if (StringUtils.containsIgnoreCase(el.getAsString(), "fabric") || StringUtils.containsIgnoreCase(el.getAsString(), "neoforge")) {
                            isModLoaderCompatible = false;
                            break;
                        }
                    }
                }

                if (isVersionCompatible && isModLoaderCompatible) {
                    release = tempRelease;
                    break;
                }
            }
            if (release == null) {
                SearchResult missing = new SearchResult(null, SearchResult.Type.RESOURCE_NOT_FOUND, null, null, ".jar", null, null, false);
                missing.mod = mod;
                return missing;
            }
            return compatibleArtifactResult(release, mod);
        } catch (Exception e) {
            exception = e;
            resultType = SearchResult.Type.API_ERROR;
        }
        SearchResult result = new SearchResult(null, resultType, latest, downloadUrl, type, null, null, false);
        result.mod = mod;
        result.setException(exception);
        return result;
    }

    /** A copied file's timestamp says nothing about its version; compare publisher hashes. */
    public SearchResult compatibleArtifactResult(JsonObject release, MinecraftMod mod) throws Exception {
        String filename = release.get("fileName").getAsString();
        if (!release.has("downloadUrl") || release.get("downloadUrl").isJsonNull())
            throw new IOException("The publisher does not permit direct downloads for this release");
        SearchResult result = new SearchResult(null, SearchResult.Type.UPDATE_AVAILABLE, filename.replaceAll("[^0-9.]", ""),
                release.get("downloadUrl").getAsString(), ".jar", null, null, false);
        result.mod = mod; result.fileName = filename;
        result.fileSize = release.has("fileLength") ? release.get("fileLength").getAsLong() : -1;
        if (release.has("fileDate") && !release.get("fileDate").isJsonNull()) {
            result.releaseTimestampMs = com.osiris.autoplug.client.safety.ReleaseMaturityGate
                    .parseTimestampMs(release.get("fileDate").getAsString());
        }
        if (release.has("hashes")) for (JsonElement value : release.getAsJsonArray("hashes")) {
            JsonObject hash = value.getAsJsonObject();
            if (hash.get("algo").getAsInt() == 1) result.sha1 = hash.get("value").getAsString();
        }
        if (result.sha1 != null && Files.isRegularFile(Paths.get(mod.installationPath))) {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-1");
            try (java.io.InputStream in = Files.newInputStream(Paths.get(mod.installationPath))) {
                byte[] buffer = new byte[65536]; int n; while ((n = in.read(buffer)) != -1) digest.update(buffer, 0, n);
            }
            StringBuilder actual = new StringBuilder(); for (byte b : digest.digest()) actual.append(String.format("%02x", b & 255));
            if (result.sha1.equalsIgnoreCase(actual.toString())) result.type = SearchResult.Type.UP_TO_DATE;
        }
        return result;
    }

    private long fileDateToMs(String fileDate) {
        return Instant.parse(fileDate).toEpochMilli();
    }


    // UTIL METHODS:


    private boolean isInt(String s) {
        try {
            Integer.parseInt(s);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private String sendCurseforgePost(String murmurHash) throws Exception {
        String body = "{\n" +
                "  \"fingerprints\": [\n" +
                "    " + murmurHash + "\n" +
                "  ]\n" +
                "}";

        HttpURLConnection urlConn;
        URL mUrl = new URL(baseUrl + "/fingerprints");
        urlConn = (HttpURLConnection) mUrl.openConnection();
        urlConn.setDoOutput(true);
        urlConn.addRequestProperty("Accept", "application/json");
        urlConn.addRequestProperty("x-api-key", new CurseForgeJson().key);
        urlConn.addRequestProperty("Content-Type", "application/json");
        urlConn.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));

        StringBuilder content;
        BufferedReader br = new BufferedReader(new InputStreamReader(urlConn.getInputStream()));
        String line;
        content = new StringBuilder();
        while ((line = br.readLine()) != null) {
            content.append(line);
        }
        urlConn.disconnect();

        return content.toString();
    }

    private String getCurseforgeMurmurHash(Path file) throws IOException {
        final int m = 0x5bd1e995;
        final int r = 24;
        long k = 0x0L;
        int seed = 1;
        int shift = 0x0;

        // get file size
        long flength = Files.size(file);

        // convert file to byte array
        byte[] byteFile = Files.readAllBytes(file);

        long length = 0;
        char b;
        // get good bytes from file
        for (int i = 0; i < flength; i++) {
            b = (char) byteFile[i];

            if (b == 0x9 || b == 0xa || b == 0xd || b == 0x20) {
                continue;
            }

            length += 1;
        }
        long h = (seed ^ length);

        for (int i = 0; i < flength; i++) {
            b = (char) byteFile[i];

            if (b == 0x9 || b == 0xa || b == 0xd || b == 0x20) {
                continue;
            }

            if (b > 255) {
                while (b > 255) {
                    b -= 255;
                }
            }

            k = k | ((long) b << shift);

            shift = shift + 0x8;

            if (shift == 0x20) {
                h = 0x00000000FFFFFFFFL & h;

                k = k * m;
                k = 0x00000000FFFFFFFFL & k;

                k = k ^ (k >> r);
                k = 0x00000000FFFFFFFFL & k;

                k = k * m;
                k = 0x00000000FFFFFFFFL & k;

                h = h * m;
                h = 0x00000000FFFFFFFFL & h;

                h = h ^ k;
                h = 0x00000000FFFFFFFFL & h;

                k = 0x0;
                shift = 0x0;
            }
        }

        if (shift > 0) {
            h = h ^ k;
            h = 0x00000000FFFFFFFFL & h;

            h = h * m;
            h = 0x00000000FFFFFFFFL & h;
        }

        h = h ^ (h >> 13);
        h = 0x00000000FFFFFFFFL & h;

        h = h * m;
        h = 0x00000000FFFFFFFFL & h;

        h = h ^ (h >> 15);
        h = 0x00000000FFFFFFFFL & h;

        return String.valueOf(h);
    }

}
