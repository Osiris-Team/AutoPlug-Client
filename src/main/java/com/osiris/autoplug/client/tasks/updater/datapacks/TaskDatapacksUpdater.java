/*
 * Copyright (c) 2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.tasks.updater.datapacks;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.osiris.autoplug.client.Server;
import com.osiris.autoplug.client.configs.DatapacksConfig;
import com.osiris.autoplug.client.configs.UpdaterConfig;
import com.osiris.autoplug.client.managers.FileManager;
import com.osiris.autoplug.client.tasks.updater.TaskDownload;
import com.osiris.autoplug.client.tasks.updater.mods.ModrinthAPI;
import com.osiris.autoplug.client.tasks.updater.plugins.TaskPluginsUpdater;
import com.osiris.autoplug.client.tasks.updater.search.CustomCheckURL;
import com.osiris.autoplug.client.tasks.updater.search.CustomDownloadUrlChecker;
import com.osiris.autoplug.client.tasks.updater.search.SearchResult;
import com.osiris.autoplug.client.utils.GD;
import com.osiris.betterthread.BThread;
import com.osiris.betterthread.BThreadManager;
import com.osiris.betterthread.BWarning;
import com.osiris.dyml.YamlSection;
import org.apache.commons.io.FileUtils;

import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Automatic Minecraft datapack updater supporting Modrinth (with SHA-1 hash resolution),
 * custom-check-url, and custom-download-url (issue #62).
 */
public class TaskDatapacksUpdater extends BThread {
    public String profileOverride;

    public TaskDatapacksUpdater(String name, BThreadManager manager) {
        super(name, manager);
    }

    @Override
    public void runAtStart() throws Exception {
        super.runAtStart();
        DatapacksConfig config = new DatapacksConfig();
        config.load();
        if (!config.enable.asBoolean() && profileOverride == null) {
            skip();
            return;
        }
        if (Server.isRunning()) throw new Exception("Cannot perform datapacks update while server is running!");

        String cfgName = config.getFileNameWithoutExt();
        String globalProfile = (profileOverride != null && !profileOverride.trim().isEmpty())
                ? profileOverride.trim().toUpperCase(Locale.ROOT)
                : config.profile.asString();

        UpdaterConfig updaterConfig = new UpdaterConfig();
        String mcVersion = updaterConfig.server_updater_version.asString();
        if (mcVersion == null) {
            try {
                mcVersion = Server.getMCVersion();
            } catch (Exception ignored) {
            }
        }

        List<File> datapackFiles = new ArrayList<>();
        for (String rawPath : config.paths.asStringList()) {
            if (rawPath == null || rawPath.trim().isEmpty()) continue;
            File dir = FileManager.convertRelativeToAbsolutePath(rawPath.trim());
            if (!dir.isDirectory()) continue;
            File[] children = dir.listFiles();
            if (children == null) continue;
            for (File f : children) {
                if (f.isFile() && f.getName().toLowerCase(Locale.ROOT).endsWith(".zip") && isValidDatapackZip(f)) {
                    datapackFiles.add(f);
                }
            }
        }

        if (datapackFiles.isEmpty()) {
            finish("No datapacks found to check.");
            return;
        }

        setMax(datapackFiles.size());
        int checked = 0;
        int updated = 0;
        ModrinthAPI modrinthAPI = new ModrinthAPI();

        for (File dpFile : datapackFiles) {
            String dpKey = sanitizeKey(stripExtension(dpFile.getName()));
            try {
                YamlSection exclude = config.put(cfgName, dpKey, "exclude").setDefValues("false");
                YamlSection customProfile = config.put(cfgName, dpKey, "custom-profile");
                YamlSection modrinthId = config.put(cfgName, dpKey, "modrinth-id");
                YamlSection version = config.put(cfgName, dpKey, "version").setDefValues("0");
                YamlSection customCheckUrl = config.put(cfgName, dpKey, "custom-check-url");
                YamlSection customDownloadUrl = config.put(cfgName, dpKey, "custom-download-url");

                if (exclude.asBoolean()) {
                    step();
                    continue;
                }

                setStatus("Checking datapack '" + dpKey + "'...");
                SearchResult result = null;
                if (customCheckUrl.asString() != null && !customCheckUrl.asString().trim().isEmpty()) {
                    result = new CustomCheckURL().doCustomCheck(customCheckUrl.asString(), version.asString());
                } else if (customDownloadUrl.asString() != null && !customDownloadUrl.asString().trim().isEmpty()
                        && (modrinthId.asString() == null || modrinthId.asString().trim().isEmpty())) {
                    result = new CustomDownloadUrlChecker().check(customDownloadUrl.asString(), dpFile, version.asString());
                } else {
                    String projectId = modrinthId.asString();
                    if (projectId == null || projectId.trim().isEmpty()) {
                        try {
                            projectId = modrinthAPI.findProjectForArtifact(dpFile.toPath());
                            if (projectId != null) {
                                modrinthId.setValues(projectId);
                            }
                        } catch (Exception e) {
                            addWarning(new BWarning(this, e, "Failed Modrinth SHA-1 lookup for datapack " + dpKey));
                        }
                    }
                    if (projectId != null && !projectId.trim().isEmpty()) {
                        result = searchModrinthDatapack(modrinthAPI, projectId.trim(), mcVersion, dpFile);
                    }
                }

                checked++;
                if (result != null && result.type == SearchResult.Type.UPDATE_AVAILABLE) {
                    String effectiveProfile = TaskPluginsUpdater.resolveEffectiveProfile(customProfile.asString(), globalProfile, profileOverride);
                    if ("AUTOMATIC".equals(effectiveProfile) && profileOverride == null) {
                        com.osiris.autoplug.client.safety.ReleaseMaturityGate.Decision maturity =
                                com.osiris.autoplug.client.safety.ReleaseMaturityGate.evaluateFromConfig(
                                        dpKey, result.latestVersion, result.releaseTimestampMs);
                        if (!maturity.allowed) {
                            addInfo("[Safety] " + maturity.reason);
                            step();
                            continue;
                        }
                    }
                    String dlUrl = (customDownloadUrl.asString() != null && !customDownloadUrl.asString().trim().isEmpty())
                            ? customDownloadUrl.asString().trim()
                            : result.downloadUrl;
                    if ("NOTIFY".equals(effectiveProfile)) {
                        addInfo("NOTIFY: Datapack '" + dpKey + "' has an update available (" + version.asString() + " -> " + result.latestVersion + "). URL: " + dlUrl);
                    } else if (dlUrl != null && !dlUrl.isEmpty()) {
                        File downloadsDir = new File(GD.WORKING_DIR, "autoplug/downloads");
                        downloadsDir.mkdirs();
                        String dlName = (result.fileName != null && !result.fileName.isEmpty())
                                ? result.fileName
                                : (dpKey + "-" + result.latestVersion + ".zip");
                        File cacheDest = new File(downloadsDir, dlName);
                        if (cacheDest.exists()) cacheDest.delete();
                        cacheDest.createNewFile();
                        TaskDownload dl = new TaskDownload("DatapackDownloader", getManager(), dlUrl, cacheDest);
                        dl.start();
                        while (!dl.isFinished()) Thread.sleep(250);
                        if (dl.isSuccess()) {
                            com.osiris.autoplug.client.safety.SupplyChainSecurityGate.GateResult sec =
                                    com.osiris.autoplug.client.safety.SupplyChainSecurityGate.inspectFromConfig(cacheDest, dpKey, result);
                            if (!sec.allowed) {
                                addWarning(sec.summary);
                                step();
                                continue;
                            }
                            if ("AUTOMATIC".equals(effectiveProfile)) {
                                File finalDest = new File(dpFile.getParentFile(), dlName);
                                if (!dpFile.equals(finalDest) && dpFile.exists()) dpFile.delete();
                                FileUtils.copyFile(cacheDest, finalDest);
                                if (result.latestVersion != null) version.setValues(result.latestVersion);
                                updated++;
                                addInfo("Updated datapack '" + dpKey + "' to " + result.latestVersion);
                            } else {
                                addInfo("Downloaded datapack update for '" + dpKey + "' to " + cacheDest.getAbsolutePath());
                            }
                        } else {
                            addWarning("Failed to download datapack update for '" + dpKey + "'");
                        }
                    }
                } else if (result != null && result.type == SearchResult.Type.API_ERROR && result.getException() != null) {
                    addWarning(new BWarning(this, result.getException(), "API error checking datapack " + dpKey));
                }
            } catch (Exception e) {
                addWarning(new BWarning(this, e, "Error checking datapack " + dpKey));
            }
            step();
        }

        if (config.keep_removed.asBoolean()) config.save();
        else config.save(true);

        finish("Checked " + checked + " datapack(s), updated " + updated + ".");
    }

    private static SearchResult searchModrinthDatapack(ModrinthAPI api, String projectId, String mcVersion, File installedZip) {
        if (mcVersion != null && !mcVersion.trim().isEmpty()) {
            try {
                com.google.gson.JsonArray versions = api.versionsMatching(projectId, mcVersion.trim(), "datapack");
                return selectDatapackZip(versions, installedZip);
            } catch (Exception e) {
                SearchResult err = new SearchResult(null, SearchResult.Type.API_ERROR, null, null, ".zip", null, null, false);
                err.setException(e);
                return err;
            }
        }
        try {
            com.google.gson.JsonArray versions = api.versionsMatching(projectId, null, "datapack");
            return selectDatapackZip(versions, installedZip);
        } catch (Exception e) {
            SearchResult err = new SearchResult(null, SearchResult.Type.API_ERROR, null, null, ".zip", null, null, false);
            err.setException(e);
            return err;
        }
    }

    public static SearchResult selectDatapackZip(com.google.gson.JsonArray releases, File installedZip) throws Exception {
        if (releases == null || releases.size() == 0) {
            return new SearchResult(null, SearchResult.Type.RESOURCE_NOT_FOUND, null, null, ".zip", null, null, false);
        }
        JsonObject latestRelease = releases.get(0).getAsJsonObject();
        JsonObject selectedFile = null;
        for (JsonElement el : latestRelease.getAsJsonArray("files")) {
            JsonObject f = el.getAsJsonObject();
            String fname = f.get("filename").getAsString();
            if (!fname.toLowerCase(Locale.ROOT).endsWith(".zip")) continue;
            selectedFile = f;
            if (f.has("primary") && f.get("primary").getAsBoolean()) break;
        }
        if (selectedFile == null) {
            return new SearchResult(null, SearchResult.Type.RESOURCE_NOT_FOUND, null, null, ".zip", null, null, false);
        }
        String versionNum = latestRelease.get("version_number").getAsString();
        String url = selectedFile.get("url").getAsString();
        String fileName = selectedFile.get("filename").getAsString();
        SearchResult.Type type = SearchResult.Type.UPDATE_AVAILABLE;

        String expectedSha512 = null;
        String expectedSha1 = null;
        if (selectedFile.has("hashes") && selectedFile.get("hashes").isJsonObject()) {
            JsonObject hashes = selectedFile.getAsJsonObject("hashes");
            if (hashes.has("sha512") && !hashes.get("sha512").isJsonNull()) {
                expectedSha512 = hashes.get("sha512").getAsString();
            }
            if (hashes.has("sha1") && !hashes.get("sha1").isJsonNull()) {
                expectedSha1 = hashes.get("sha1").getAsString();
            }
            if (installedZip != null && installedZip.isFile() && expectedSha1 != null) {
                String actual = com.osiris.autoplug.client.utils.UtilsCrypto.fastSHA1(installedZip);
                if (expectedSha1.equalsIgnoreCase(actual)) {
                    type = SearchResult.Type.UP_TO_DATE;
                }
            }
        }
        SearchResult sr = new SearchResult(null, type, versionNum, url, ".zip", null, null, false);
        sr.fileName = fileName;
        sr.sha512 = expectedSha512;
        sr.sha1 = expectedSha1;
        if (latestRelease.has("date_published") && !latestRelease.get("date_published").isJsonNull()) {
            sr.releaseTimestampMs = com.osiris.autoplug.client.safety.ReleaseMaturityGate
                    .parseTimestampMs(latestRelease.get("date_published").getAsString());
        }
        return sr;
    }

    /**
     * Verifies that a .zip file contains a valid {@code pack.mcmeta} descriptor.
     */
    public static boolean isValidDatapackZip(File zipFile) {
        if (zipFile == null || !zipFile.isFile()) return false;
        try (ZipFile zip = new ZipFile(zipFile)) {
            ZipEntry entry = zip.getEntry("pack.mcmeta");
            if (entry == null) return false;
            try (InputStreamReader reader = new InputStreamReader(zip.getInputStream(entry), StandardCharsets.UTF_8)) {
                JsonObject obj = JsonParser.parseReader(reader).getAsJsonObject();
                return obj.has("pack");
            }
        } catch (Exception e) {
            return false;
        }
    }

    private static String stripExtension(String name) {
        int idx = name.lastIndexOf('.');
        return idx > 0 ? name.substring(0, idx) : name;
    }

    private static String sanitizeKey(String s) {
        return s.replace(":", "").trim();
    }
}
