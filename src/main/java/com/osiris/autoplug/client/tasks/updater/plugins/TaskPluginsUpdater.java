/*
 * Copyright (c) 2021-2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.tasks.updater.plugins;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;
import com.osiris.autoplug.client.Server;
import com.osiris.autoplug.client.configs.GeneralConfig;
import com.osiris.autoplug.client.configs.PluginsConfig;
import com.osiris.autoplug.client.configs.UpdaterConfig;
import com.osiris.autoplug.client.configs.WebConfig;
import com.osiris.autoplug.client.managers.FileManager;
import com.osiris.autoplug.client.network.online.connections.ConPluginsUpdateResult;
import com.osiris.autoplug.client.tasks.updater.search.SearchResult;
import com.osiris.autoplug.client.utils.GD;
import com.osiris.autoplug.client.utils.UtilsFile;
import com.osiris.autoplug.client.utils.UtilsLists;
import com.osiris.autoplug.client.utils.UtilsMinecraft;
import com.osiris.betterthread.BThread;
import com.osiris.betterthread.BThreadManager;
import com.osiris.betterthread.BWarning;
import com.osiris.dyml.YamlSection;
import com.osiris.dyml.exceptions.DuplicateKeyException;
import com.osiris.jlib.json.Json;
import com.osiris.jlib.json.exceptions.HttpErrorException;
import com.osiris.jlib.sort.QuickSort;
import org.jetbrains.annotations.NotNull;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.lang.reflect.Type;
import java.net.Socket;
import java.net.URI;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public class TaskPluginsUpdater extends BThread {
    private final String notifyProfile = "NOTIFY";
    private final String manualProfile = "MANUAL";
    private final String automaticProfile = "AUTOMATIC";
    private final int updatesDownloaded = 0;
    private final List<TaskPluginDownload> downloadTasksList = new ArrayList<>();
    @NotNull
    private final List<MinecraftPlugin> includedPlugins = new ArrayList<>();
    @NotNull
    private final List<MinecraftPlugin> allPlugins = new ArrayList<>();
    @NotNull
    private final List<MinecraftPlugin> excludedPlugins = new ArrayList<>();
    private final Gson gson = new GsonBuilder().create();
    PluginsConfig pluginsConfig;
    private UpdaterConfig updaterConfig;
    private String userProfile;
    /** Optional profile override (e.g. AUTOMATIC when invoked via .update plugins / .uplugin). */
    public String profileOverride;
    /** Optional case-insensitive plugin name filter (e.g. for .check plugin <name> / .update plugin <name>). */
    public String targetPluginName;
    /** If true, ignores skip-recently-updated-hours (used for explicit single-plugin or forced checks). */
    public boolean ignoreRecentUpdateSkip;
    private String pluginsConfigName;
    private Socket online_socket;
    private DataInputStream online_dis;
    private DataOutputStream online_dos;
    private int updatesAvailable = 0;
    private GeneralConfig generalConfig;
    private boolean stagingEnabled;
    private com.osiris.autoplug.client.safety.UpdateSnapshotManager batchSnapshotManager;
    private com.osiris.autoplug.client.safety.UpdateSnapshotManager.SnapshotManifest batchSnapshotManifest;
    private final List<TaskPluginDownload> deferredStagingDownloads = new ArrayList<>();

    public TaskPluginsUpdater(String name, BThreadManager manager) {
        super(name, manager);
    }

    @Override
    public void runAtStart() throws Exception {
        pluginsConfig = new PluginsConfig();
        pluginsConfig.load(); // No lock needed, since there are no other threads that access this file
        String name = pluginsConfig.getFileNameWithoutExt();

        pluginsConfigName = pluginsConfig.getFileNameWithoutExt();
        generalConfig = new GeneralConfig();
        updaterConfig = new UpdaterConfig();
        userProfile = (profileOverride != null && !profileOverride.trim().isEmpty())
                ? profileOverride.trim().toUpperCase(Locale.ROOT)
                : updaterConfig.plugins_updater_profile.asString();

        if (!updaterConfig.plugins_updater.asBoolean() && profileOverride == null && targetPluginName == null) {
            skip();
            return;
        }
        if (Server.isRunning()) throw new Exception("Cannot perform plugins update while server is running!");

        stagingEnabled = com.osiris.autoplug.client.safety.StagingManager.isEnabledInConfig();
        if (com.osiris.autoplug.client.safety.UpdateSnapshotManager.isEnabledInConfig()) {
            try {
                batchSnapshotManager = com.osiris.autoplug.client.safety.UpdateSnapshotManager.fromConfig();
                batchSnapshotManifest = batchSnapshotManager.beginSnapshot("PluginsUpdater");
            } catch (Exception e) {
                getWarnings().add(new BWarning(this, e, "Failed to initialize pre-update snapshot."));
            }
        }

        boolean webDbAvailable = false;
        String webDbUrl = null;
        boolean sendServerKeyToWebDb = false;
        if (updaterConfig.plugins_updater_web_database.asBoolean()) {
            try {
                webDbUrl = resolveWebDatabaseUrl(updaterConfig.plugins_updater_web_database_url.asString(), GD.OFFICIAL_WEBSITE);
                sendServerKeyToWebDb = shouldSendServerKey(webDbUrl, GD.OFFICIAL_WEBSITE);
                JsonObject obj = new JsonObject();
                String keyToSend = (sendServerKeyToWebDb && generalConfig.server_key.asString() != null)
                        ? generalConfig.server_key.asString() : "";
                obj.addProperty("serverKey", keyToSend);
                obj.addProperty("name", "PluginName");
                obj.addProperty("author", "PluginAuthor");
                Json.post(webDbUrl, obj);
                webDbAvailable = true;
            } catch (IllegalArgumentException e) {
                getWarnings().add(new BWarning(this, "Invalid plugins-updater.web-database.url configured: " + e.getMessage()));
            } catch (HttpErrorException e) {
                if (e.getHttpErrorCode() == 403)
                    getWarnings().add(new BWarning(this, "Plugin database returned 403 (public tier disabled or server not registered/premium). " +
                            "Disable " + new UtilsLists().toString(updaterConfig.plugins_updater_web_database.getKeys())
                            + " or configure a custom plugins-updater.web-database.url in /autoplug/updater.yml."));
                else if (e.getHttpErrorCode() == 429)
                    getWarnings().add(new BWarning(this, "Plugin database rate limit reached (429). Free/public lookups are rate-limited; upgrade to AutoPlug Premium or reduce check frequency."));
                else if (e.getHttpErrorCode() == 404) {
                    webDbAvailable = true;
                } else
                    getWarnings().add(new BWarning(this, e));
            } catch (Exception e) {
                getWarnings().add(new BWarning(this, e));
            }
        }

        int skipRecentHours = updaterConfig.plugins_updater_skip_recently_updated_hours.asInt();
        long nowMs = System.currentTimeMillis();
        int skippedRecentCount = 0;

        UtilsMinecraft utilsMinecraft = new UtilsMinecraft();
        this.allPlugins.addAll(utilsMinecraft.getPlugins(FileManager.convertRelativeToAbsolutePath(updaterConfig.plugins_updater_path.asString())));
        for (MinecraftPlugin installedPlugin : allPlugins) {
            try {
                final String plName = installedPlugin.getName();
                if (installedPlugin.getName() == null || installedPlugin.getName().isEmpty())
                    throw new Exception("The plugins name couldn't be determined for '" + installedPlugin.getInstallationPath() + "'!");

                YamlSection exclude = pluginsConfig.put(name, plName, "exclude").setDefValues("false");
                YamlSection customProfile = pluginsConfig.put(name, plName, "custom-profile");
                YamlSection version = pluginsConfig.put(name, plName, "version");
                if (installedPlugin.getVersion() != null) version.setDefValues(installedPlugin.getVersion());
                YamlSection latestVersion = pluginsConfig.put(name, plName, "latest-version");
                YamlSection author = pluginsConfig.put(name, plName, "author");
                if (installedPlugin.getAuthor() != null) author.setDefValues(installedPlugin.getAuthor());
                YamlSection spigotId = pluginsConfig.put(name, plName, "spigot-id").setDefValues("0");
                YamlSection modrinthId = pluginsConfig.put(name, plName, "modrinth-id");
                YamlSection hangarId = pluginsConfig.put(name, plName, "hangar-id");
                YamlSection bukkitId = pluginsConfig.put(name, plName, "bukkit-id").setDefValues("0");
                YamlSection ignoreContentType = pluginsConfig.put(name, plName, "ignore-content-type").setDefValues("false");
                YamlSection forceLatest = pluginsConfig.put(name, plName, "force-latest").setDefValues("false");
                YamlSection forceUpdate = pluginsConfig.put(name, plName, "force-update").setDefValues("false");
                YamlSection customCheckURL = pluginsConfig.put(name, plName, "custom-check-url");
                YamlSection customDownloadURL = pluginsConfig.put(name, plName, "custom-download-url");
                YamlSection githubRepoName = pluginsConfig.put(name, plName, "alternatives", "github", "repo-name");
                YamlSection githubAssetName = pluginsConfig.put(name, plName, "alternatives", "github", "asset-name");
                YamlSection githubReleaseType = pluginsConfig.put(name, plName, "alternatives", "github", "release-type");
                YamlSection jenkinsProjectUrl = pluginsConfig.put(name, plName, "alternatives", "jenkins", "project-url");
                YamlSection jenkinsArtifactName = pluginsConfig.put(name, plName, "alternatives", "jenkins", "artifact-name");
                YamlSection jenkinsBuildId = pluginsConfig.put(name, plName, "alternatives", "jenkins", "build-id").setDefValues("0");
                YamlSection mavenRepoUrl = pluginsConfig.put(name, plName, "alternatives", "maven", "repo-url");
                YamlSection mavenGroupId = pluginsConfig.put(name, plName, "alternatives", "maven", "group-id");
                YamlSection mavenArtifactId = pluginsConfig.put(name, plName, "alternatives", "maven", "artifact-id");
                YamlSection mavenVersion = pluginsConfig.put(name, plName, "alternatives", "maven", "version");

                if (exclude.asBoolean()) {
                    excludedPlugins.add(installedPlugin);
                    continue;
                }

                // Allow user-provided author or version in plugins.yml to fill missing jar metadata (issue #196)
                if ((installedPlugin.getAuthor() == null || installedPlugin.getAuthor().trim().isEmpty())
                        && author.asString() != null && !author.asString().trim().isEmpty()) {
                    installedPlugin.setAuthor(author.asString());
                }
                if ((installedPlugin.getVersion() == null || installedPlugin.getVersion().trim().isEmpty())
                        && version.asString() != null && !version.asString().trim().isEmpty()) {
                    installedPlugin.setVersion(version.asString());
                }

                // The plugin devs can add their spigot/bukkit ids to their plugin.yml files
                if (installedPlugin.getSpigotId() != 0 && (spigotId.asString() == null || spigotId.asInt() == 0))
                    spigotId.setValues(String.valueOf(installedPlugin.getSpigotId()));
                if (installedPlugin.getBukkitId() != 0 && (bukkitId.asString() == null || bukkitId.asInt() == 0))
                    bukkitId.setValues(String.valueOf(installedPlugin.getBukkitId()));

                // Fetch missing details from the AutoPlug-Web or configured custom plugin database
                boolean hasConfiguredSource = (spigotId.asString() != null && spigotId.asInt() != 0)
                        || (bukkitId.asString() != null && bukkitId.asInt() != 0)
                        || trimOrNull(modrinthId.asString()) != null
                        || trimOrNull(hangarId.asString()) != null
                        || trimOrNull(githubRepoName.asString()) != null
                        || trimOrNull(jenkinsProjectUrl.asString()) != null
                        || trimOrNull(mavenRepoUrl.asString()) != null
                        || trimOrNull(customCheckURL.asString()) != null
                        || trimOrNull(customDownloadURL.asString()) != null;
                if (webDbAvailable && !hasConfiguredSource && webDbUrl != null) {
                    try {
                        if (plName != null && installedPlugin.getAuthor() != null && !installedPlugin.getAuthor().trim().isEmpty()) {
                            JsonObject request = new JsonObject();
                            String keyToSend = (sendServerKeyToWebDb && generalConfig.server_key.asString() != null)
                                    ? generalConfig.server_key.asString() : "";
                            request.addProperty("serverKey", keyToSend);
                            request.addProperty("name", plName);
                            request.addProperty("author", installedPlugin.getAuthor());
                            JsonObject result = Json.post(webDbUrl, request).getAsJsonObject();
                            Type typeOfSet = new TypeToken<HashSet<Entry>>() {
                            }.getType();
                            int minUsages = updaterConfig.plugins_updater_web_database_min_usages.asInt();
                            Entry webSpigotId = parseWebDbEntry(result, "spigotId", typeOfSet, minUsages);
                            Entry webBukkitId = parseWebDbEntry(result, "bukkitId", typeOfSet, minUsages);
                            Entry webGithubRepoName = parseWebDbEntry(result, "githubRepoName", typeOfSet, minUsages);
                            Entry webGithubAssetName = parseWebDbEntry(result, "githubAssetName", typeOfSet, minUsages);
                            Entry webJenkinsProjectUrl = parseWebDbEntry(result, "jenkinsProjectUrl", typeOfSet, minUsages);
                            Entry webJenkinsArtifactName = parseWebDbEntry(result, "jenkinsArtifactName", typeOfSet, minUsages);

                            if (webSpigotId != null && (spigotId.asString() == null || spigotId.asInt() == 0))
                                spigotId.setValues(webSpigotId.key);
                            if (webBukkitId != null && (bukkitId.asString() == null || bukkitId.asInt() == 0))
                                bukkitId.setValues(webBukkitId.key);

                            if (githubRepoName.asString() == null && githubAssetName.asString() == null
                                    && webGithubRepoName != null && webGithubAssetName != null
                                    && (webSpigotId == null || webSpigotId.usage < webGithubRepoName.usage)
                                    && (webBukkitId == null || webBukkitId.usage < webGithubRepoName.usage)) {
                                spigotId.setValues("0");
                                bukkitId.setValues("0");
                                githubRepoName.setValues(webGithubRepoName.key);
                                githubAssetName.setValues(webGithubAssetName.key);
                            }
                            if (jenkinsProjectUrl.asString() == null && jenkinsArtifactName.asString() == null
                                    && webJenkinsProjectUrl != null && webJenkinsArtifactName != null
                                    && (webSpigotId == null || webSpigotId.usage < webJenkinsProjectUrl.usage)
                                    && (webBukkitId == null || webBukkitId.usage < webJenkinsProjectUrl.usage)) {
                                spigotId.setValues("0");
                                bukkitId.setValues("0");
                                jenkinsProjectUrl.setValues(webJenkinsProjectUrl.key);
                                jenkinsArtifactName.setValues(webJenkinsArtifactName.key);
                            }
                        }
                    } catch (HttpErrorException e) {
                        if (e.getHttpErrorCode() == 429) {
                            webDbAvailable = false;
                            addWarning(new BWarning(this, "Plugin database rate limit reached (429) while looking up " + plName + "; skipping remaining database lookups for this run."));
                        } else if (e.getHttpErrorCode() != 404) {
                            addWarning(new BWarning(this, e, "Issues for " + plName));
                        }
                    } catch (Exception e) {
                        addWarning(new BWarning(this, e, "Issues for " + plName));
                    }
                }

                // Update the detailed plugins in-memory values
                installedPlugin.setSpigotId(spigotId.asInt());
                installedPlugin.setBukkitId(bukkitId.asInt());
                installedPlugin.setIgnoreContentType(ignoreContentType.asBoolean());
                installedPlugin.setCustomDownloadURL(trimOrNull(customDownloadURL.asString()));
                installedPlugin.setCustomCheckURL(trimOrNull(customCheckURL.asString()));
                installedPlugin.setGithubRepoName(trimOrNull(githubRepoName.asString()));
                installedPlugin.setGithubAssetName(trimOrNull(githubAssetName.asString()));
                installedPlugin.githubReleaseType = trimOrNull(githubReleaseType.asString());
                installedPlugin.setJenkinsProjectUrl(trimOrNull(jenkinsProjectUrl.asString()));
                installedPlugin.setJenkinsArtifactName(trimOrNull(jenkinsArtifactName.asString()));
                installedPlugin.setJenkinsBuildId(jenkinsBuildId.asInt());
                installedPlugin.mavenRepoUrl = trimOrNull(mavenRepoUrl.asString());
                installedPlugin.mavenGroupId = trimOrNull(mavenGroupId.asString());
                installedPlugin.mavenArtifactId = trimOrNull(mavenArtifactId.asString());
                installedPlugin.mavenVersion = trimOrNull(mavenVersion.asString());
                installedPlugin.setModrinthId(trimOrNull(modrinthId.asString()));
                installedPlugin.hangarId = trimOrNull(hangarId.asString());
                installedPlugin.forceLatest = forceLatest.asBoolean();
                installedPlugin.forceUpdate = forceUpdate.asBoolean();

                String rawCustomProfile = trimOrNull(customProfile.asString());
                if (rawCustomProfile != null) {
                    String upperProf = rawCustomProfile.toUpperCase(Locale.ROOT);
                    if (upperProf.equals(notifyProfile) || upperProf.equals(manualProfile) || upperProf.equals(automaticProfile)) {
                        installedPlugin.customProfile = upperProf;
                    } else {
                        addWarning("Invalid custom-profile '" + rawCustomProfile + "' for plugin " + plName
                                + " (expected NOTIFY, MANUAL or AUTOMATIC). Falling back to global profile.");
                    }
                }

                // Filter to single target plugin if requested (.check plugin <name> / .update plugin <name>)
                if (targetPluginName != null && !plName.equalsIgnoreCase(targetPluginName.trim())) {
                    continue;
                }

                // Check for missing plugin details without permanently flipping exclude=true (issue #196)
                boolean hasSource = hasConfiguredSource(installedPlugin);
                if (!hasSource && (installedPlugin.getVersion() == null || installedPlugin.getVersion().trim().isEmpty())) {
                    excludedPlugins.add(installedPlugin);
                    this.addWarning("Plugin " + installedPlugin.getName() + " is missing 'version' in its plugin.yml file and was skipped." +
                            " Provide an ID/source or version in /autoplug/plugins.yml.");
                    continue;
                }
                if (!hasSource && (installedPlugin.getAuthor() == null || installedPlugin.getAuthor().trim().isEmpty())) {
                    excludedPlugins.add(installedPlugin);
                    this.addWarning("Plugin " + installedPlugin.getName() + " is missing 'author' or 'authors' in its plugin.yml file and was skipped." +
                            " Provide an ID/source or author in /autoplug/plugins.yml.");
                    continue;
                }

                // Issue #220: Skip checks on plugin files updated recently
                if (!ignoreRecentUpdateSkip && skipRecentHours > 0 && !installedPlugin.forceUpdate
                        && isRecentlyUpdated(new File(installedPlugin.getInstallationPath()), skipRecentHours, nowMs)) {
                    skippedRecentCount++;
                    addInfo("Skipped '" + plName + "' (updated within the last " + skipRecentHours + "h).");
                    continue;
                }

                includedPlugins.add(installedPlugin);
            } catch (DuplicateKeyException e) {
                addWarning(new BWarning(this, e, "Duplicate plugin '" + installedPlugin.getName() + "' (or plugin name from its plugin.yml) found in your plugins directory. " +
                        "Its recommended to remove it."));
            } catch (Exception e) {
                addWarning(new BWarning(this, e));
            }
        }

        if (pluginsConfig.keep_removed.asBoolean())
            pluginsConfig.save();
        else {
            pluginsConfig.save(true);
        }

        setStatus("Fetching latest plugin data...");
        int includedSize = includedPlugins.size();
        if (includedSize == 0) {
            if (targetPluginName != null) {
                throw new Exception("Plugin '" + targetPluginName + "' was not found in " + updaterConfig.plugins_updater_path.asString() + "!");
            }
            if (skippedRecentCount > 0) {
                finish("Skipped all " + skippedRecentCount + " plugin(s) updated within the last " + skipRecentHours + "h.");
                return;
            }
            throw new Exception("No plugins found in " + updaterConfig.plugins_updater_path.asString() + "! Nothing to check...");
        }
        setMax(includedSize);

        ExecutorService executorService;
        if (updaterConfig.plugins_updater_async.asBoolean())
            executorService = Executors.newFixedThreadPool(includedSize);
        else
            executorService = Executors.newSingleThreadExecutor();
        List<Future<SearchResult>> activeFutures = new ArrayList<>();

        String mcVersion = updaterConfig.plugins_updater_version.asString();
        if (mcVersion == null) mcVersion = updaterConfig.server_updater_version.asString();
        if (mcVersion == null) {
            try {
                mcVersion = Server.getMCVersion();
            } catch (Exception ignored) {
            }
        }
        boolean strictVersionCheck = updaterConfig.plugins_updater_strict_version_check.asBoolean();
        String serverSoftware = updaterConfig.server_software.asString();
        List<String> loaders = new InstalledPluginLoader(serverSoftware != null ? serverSoftware : "paper").getLoaderList();
        final String finalMcVersion = mcVersion;

        for (MinecraftPlugin pl : includedPlugins) {
            try {
                setStatus("Initialising update check for " + pl.getName() + "...");
                if (pl.customCheckURL != null) {
                    activeFutures.add(executorService.submit(() -> new ResourceFinder().findByCustomCheckURL(pl)));
                } else if (pl.getJenkinsProjectUrl() != null) {
                    activeFutures.add(executorService.submit(() -> new ResourceFinder().findByJenkinsUrl(pl)));
                } else if (pl.mavenRepoUrl != null) {
                    activeFutures.add(executorService.submit(() -> new ResourceFinder().findByMaven(pl)));
                } else if (pl.getGithubRepoName() != null) {
                    activeFutures.add(executorService.submit(() -> new ResourceFinder().findByGithubUrl(pl)));
                } else if (pl.hangarId != null) {
                    activeFutures.add(executorService.submit(() -> new ResourceFinder().findPluginByHangarId(pl, serverSoftware, finalMcVersion, strictVersionCheck)));
                } else if (pl.getSpigotId() != 0) {
                    activeFutures.add(executorService.submit(() -> new ResourceFinder().findPluginBySpigotId(pl, finalMcVersion, strictVersionCheck)));
                } else if (pl.getBukkitId() != 0) {
                    pl.setIgnoreContentType(true);
                    activeFutures.add(executorService.submit(() -> new ResourceFinder().findPluginByBukkitId(pl, finalMcVersion, strictVersionCheck)));
                } else if (pl.getModrinthId() != null) {
                    activeFutures.add(executorService.submit(() -> new ResourceFinder().findPluginByModrinthId(loaders, pl, finalMcVersion)));
                } else if (pl.getCustomDownloadURL() != null) {
                    // Issue #227: custom-download-url only -> download & compare SHA-256 hash
                    activeFutures.add(executorService.submit(() -> new ResourceFinder().findByCustomDownloadURL(pl)));
                } else {
                    pl.setIgnoreContentType(true);
                    activeFutures.add(executorService.submit(() -> new ResourceFinder().findUnknownSpigotPlugin(pl, finalMcVersion, strictVersionCheck)));
                }
            } catch (Exception e) {
                this.getWarnings().add(new BWarning(this, e, "Critical error while searching for update for '" + pl.getName() + "' plugin!"));
            }
        }

        List<SearchResult> results = new ArrayList<>();
        while (!activeFutures.isEmpty()) {
            Thread.sleep(250);
            Future<SearchResult> finishedFuture = null;
            for (Future<SearchResult> future : activeFutures) {
                if (future.isDone()) {
                    finishedFuture = future;
                    break;
                }
            }

            if (finishedFuture != null) {
                activeFutures.remove(finishedFuture);
                SearchResult result = finishedFuture.get();
                results.add(result);
                MinecraftPlugin pl = result.getPlugin();
                SearchResult.Type code = result.type;
                String resultSpigotId = result.getSpigotId();
                String resultBukkitId = result.getBukkitId();
                this.setStatus("Checked '" + pl.getName() + "' plugin (" + results.size() + "/" + includedSize + ")");
                if (code == SearchResult.Type.UP_TO_DATE || code == SearchResult.Type.UPDATE_AVAILABLE) {
                    if (code == SearchResult.Type.UPDATE_AVAILABLE && pl.isPremium())
                        getWarnings().add(new BWarning(this,
                                result.getPlugin().getName() + " (" + result.getLatestVersion() + ") is a premium plugin and thus not supported by the regular plugin updater!"));
                    else
                        doDownloadLogic(pl, result);
                } else if (code == SearchResult.Type.API_ERROR)
                    if (result.getException() != null)
                        getWarnings().add(new BWarning(this, result.getException(), "There was an api-error for " + pl.getName() + "!"));
                    else
                        getWarnings().add(new BWarning(this, new Exception("There was an api-error for " + pl.getName() + "!")));
                else if (code == SearchResult.Type.RESOURCE_NOT_FOUND)
                    getWarnings().add(new BWarning(this, new Exception("Plugin " + pl.getName() + " was not found by the search-algorithm! Specify an id in the /autoplug/plugins.yml file.")));
                else
                    getWarnings().add(new BWarning(this, new Exception("Unknown error occurred! Code: " + code + "."), "Notify the developers. Fastest way is through discord (https://discord.gg/GGNmtCC)."));

                try {
                    YamlSection mSpigotId = pluginsConfig.get(pluginsConfigName, pl.getName(), "spigot-id");
                    if (resultSpigotId != null && mSpigotId != null
                            && (mSpigotId.asString() == null || mSpigotId.asInt() == 0))
                        mSpigotId.setValues(resultSpigotId);

                    YamlSection mBukkitId = pluginsConfig.get(pluginsConfigName, pl.getName(), "bukkit-id");
                    if (resultBukkitId != null && mBukkitId != null
                            && (mBukkitId.asString() == null || mBukkitId.asInt() == 0))
                        mBukkitId.setValues(resultBukkitId);
                } catch (Exception e) {
                    getWarnings().add(new BWarning(this, e));
                }
            }
        }
        executorService.shutdown();

        pluginsConfig.save();

        // Wait until all download tasks have finished.
        while (!downloadTasksList.isEmpty()) {
            Thread.sleep(1000);
            TaskPluginDownload finishedDownloadTask = null;
            for (TaskPluginDownload task : downloadTasksList) {
                if (!task.isAlive()) {
                    finishedDownloadTask = task;
                    break;
                }
            }

            if (finishedDownloadTask != null) {
                downloadTasksList.remove(finishedDownloadTask);
                SearchResult matchingResult = null;
                for (SearchResult result : results) {
                    if (result.getPlugin().getName().equals(finishedDownloadTask.getPlName())) {
                        matchingResult = result;
                        break;
                    }
                }
                if (matchingResult == null)
                    throw new Exception("This should not happen! Please report to the devs!");

                if (finishedDownloadTask.isDownloadSuccessful())
                    matchingResult.type = SearchResult.Type.UPDATE_DOWNLOADED;

                if (finishedDownloadTask.deferInstallForStaging
                        && finishedDownloadTask.isDownloadSuccessful()
                        && !finishedDownloadTask.isBlockedBySecurity
                        && finishedDownloadTask.getDownloadDest() != null
                        && finishedDownloadTask.getDownloadDest().isFile()) {
                    deferredStagingDownloads.add(finishedDownloadTask);
                }

                if (finishedDownloadTask.isInstallSuccessful()) {
                    matchingResult.type = SearchResult.Type.UPDATE_INSTALLED;
                    YamlSection jenkinsBuildId = pluginsConfig.get(
                            pluginsConfigName, finishedDownloadTask.getPlName(), "alternatives", "jenkins", "build-id");
                    if (jenkinsBuildId != null && finishedDownloadTask.searchResult.jenkinsId > 0)
                        jenkinsBuildId.setValues(String.valueOf(finishedDownloadTask.searchResult.jenkinsId));
                    YamlSection version = pluginsConfig.get(
                            pluginsConfigName, finishedDownloadTask.getPlName(), "version");
                    if (version != null && finishedDownloadTask.searchResult.getLatestVersion() != null)
                        version.setValues(finishedDownloadTask.searchResult.getLatestVersion());
                }
            }
        }

        // Ephemeral Staging Verification for deferred AUTOMATIC plugin updates (when enabled in safety.yml)
        if (stagingEnabled && !deferredStagingDownloads.isEmpty()) {
            setStatus("Testing " + deferredStagingDownloads.size() + " plugin update(s) in ephemeral staging server...");
            List<com.osiris.autoplug.client.safety.StagingManager.CandidateUpdate> candidates = new ArrayList<>();
            Map<String, TaskPluginDownload> taskByName = new LinkedHashMap<>();
            File configuredPluginsDir = FileManager.convertRelativeToAbsolutePath(updaterConfig.plugins_updater_path.asString());
            String pluginsSubdir = com.osiris.autoplug.client.safety.StagingManager
                    .resolveRelativeSubdir(GD.WORKING_DIR, configuredPluginsDir, "plugins");
            for (TaskPluginDownload dt : deferredStagingDownloads) {
                candidates.add(new com.osiris.autoplug.client.safety.StagingManager.CandidateUpdate(
                        "PLUGIN", dt.getPlName(), dt.getPlLatestVersion(),
                        dt.getDownloadDest(), dt.getDeleteDest(), dt.getFinalDest(), pluginsSubdir));
                taskByName.put(dt.getPlName(), dt);
            }
            com.osiris.autoplug.client.safety.StagingManager.BatchVerificationResult vr =
                    com.osiris.autoplug.client.safety.StagingManager.verifyBatch(
                            GD.WORKING_DIR, candidates,
                            com.osiris.autoplug.client.safety.StagingManager.StagingOptions.fromConfig());
            for (com.osiris.autoplug.client.safety.StagingManager.CandidateUpdate approved : vr.approved) {
                TaskPluginDownload dt = taskByName.get(approved.name);
                if (dt == null) continue;
                try {
                    dt.installStagedFile();
                    for (SearchResult r : results) {
                        if (r.getPlugin() != null && r.getPlugin().getName().equals(dt.getPlName())) {
                            r.type = SearchResult.Type.UPDATE_INSTALLED;
                            break;
                        }
                    }
                    YamlSection jenkinsBuildId = pluginsConfig.get(
                            pluginsConfigName, dt.getPlName(), "alternatives", "jenkins", "build-id");
                    if (jenkinsBuildId != null && dt.searchResult != null && dt.searchResult.jenkinsId > 0)
                        jenkinsBuildId.setValues(String.valueOf(dt.searchResult.jenkinsId));
                    YamlSection version = pluginsConfig.get(pluginsConfigName, dt.getPlName(), "version");
                    if (version != null && dt.searchResult != null && dt.searchResult.getLatestVersion() != null)
                        version.setValues(dt.searchResult.getLatestVersion());
                } catch (Exception e) {
                    getWarnings().add(new BWarning(this, e, "Failed to install staging-approved plugin " + dt.getPlName()));
                }
            }
            File quarantineDir = new File(GD.WORKING_DIR, "autoplug/quarantine");
            for (com.osiris.autoplug.client.safety.StagingManager.CandidateUpdate rejected : vr.rejected) {
                String reason = vr.rejectionReasons.getOrDefault(rejected.name, "Failed staging verification.");
                com.osiris.autoplug.client.safety.SupplyChainSecurityGate.quarantineArtifact(
                        rejected.downloadedFile, quarantineDir, rejected.name, "Staging failed: " + reason, null);
                getWarnings().add(new BWarning(this, "[Staging] Quarantined plugin update '" + rejected.name
                        + "' (" + rejected.newVersion + "): " + reason));
            }
        }

        boolean anyInstalled = false;
        List<String> installedLabels = new ArrayList<>();
        for (SearchResult r : results) {
            if (r.type == SearchResult.Type.UPDATE_INSTALLED) {
                anyInstalled = true;
                if (r.getPlugin() != null) {
                    installedLabels.add("Plugin:" + r.getPlugin().getName()
                            + (r.getLatestVersion() != null ? " " + r.getLatestVersion() : ""));
                }
            }
        }
        if (batchSnapshotManager != null && batchSnapshotManifest != null) {
            batchSnapshotManager.finalizeSnapshot(batchSnapshotManifest);
            if (anyInstalled && !batchSnapshotManifest.entries.isEmpty()) {
                com.osiris.autoplug.client.safety.PostUpdateHealthMonitor.armForSnapshot(batchSnapshotManifest.id);
            }
        }
        if (anyInstalled) {
            com.osiris.autoplug.client.safety.LockfileManager.autoUpdateIfEnabled();
            com.osiris.autoplug.client.safety.FileIntegrityMonitor.refreshBaselineIfEnabled();
            com.osiris.autoplug.client.safety.ConfigGitTracker.recordPreUpdateBaselineIfEnabled("PluginsUpdater", installedLabels);
        }

        if (targetPluginName == null && new WebConfig().send_plugins_updater_results.asBoolean()) {
            setStatus("Sending update check results to AutoPlug-Web...");
            try {
                new ConPluginsUpdateResult(results, excludedPlugins)
                        .open();
            } catch (Exception e) {
                addWarning(new BWarning(this, e));
            }
        }

        pluginsConfig.save();
        if (excludedPlugins.size() > 0) {
            includedSize += excludedPlugins.size();
            finish("Checked " + results.size() + "/" + includedSize + " plugins. Some plugins were excluded.");
        } else {
            finish("Checked " + results.size() + "/" + includedSize + " plugins.");
        }
    }

    /**
     * Returns true if the plugin has any explicit update source configured in plugins.yml (issue #196, #227).
     */
    public static boolean hasConfiguredSource(@NotNull MinecraftPlugin pl) {
        return (pl.getJenkinsArtifactName() != null && pl.getJenkinsProjectUrl() != null)
                || (pl.getGithubRepoName() != null && !pl.getGithubRepoName().isEmpty())
                || pl.getSpigotId() != 0
                || pl.getBukkitId() != 0
                || (pl.getModrinthId() != null && !pl.getModrinthId().isEmpty())
                || (pl.hangarId != null && !pl.hangarId.isEmpty())
                || (pl.mavenRepoUrl != null && !pl.mavenRepoUrl.isEmpty())
                || (pl.getCustomCheckURL() != null && !pl.getCustomCheckURL().isEmpty())
                || (pl.getCustomDownloadURL() != null && !pl.getCustomDownloadURL().isEmpty());
    }

    /**
     * Resolves the effective update profile for a plugin: per-plugin {@code custom-profile} overrides
     * the global profile unless an explicit command override (like {@code .update plugins}) was supplied (issue #61).
     */
    public static String resolveEffectiveProfile(String customProfile, String globalProfile, String commandOverride) {
        if (commandOverride != null && !commandOverride.trim().isEmpty()) {
            return commandOverride.trim().toUpperCase(Locale.ROOT);
        }
        if (customProfile != null && !customProfile.trim().isEmpty()) {
            String upper = customProfile.trim().toUpperCase(Locale.ROOT);
            if ("NOTIFY".equals(upper) || "MANUAL".equals(upper) || "AUTOMATIC".equals(upper)) {
                return upper;
            }
        }
        return globalProfile;
    }

    /**
     * Returns true if {@code jarFile} was modified within the last {@code skipHours} hours (issue #220).
     */
    public static boolean isRecentlyUpdated(File jarFile, int skipHours, long nowMs) {
        if (jarFile == null || !jarFile.isFile() || skipHours <= 0) return false;
        long ageMs = nowMs - jarFile.lastModified();
        return ageMs >= 0 && ageMs < (skipHours * 3600_000L);
    }

    private static String trimOrNull(String s) {
        if (s == null) return null;
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    private Entry getValidEntryWithMostUsages(HashSet<Entry> _set, int minUsages) {
        Entry[] entries = new QuickSort().sort(_set.toArray(new Entry[0]), (thisEl, otherEl) -> {
            int thisUsage = ((Entry) thisEl.obj).usage;
            int otherUsage = ((Entry) otherEl.obj).usage;
            return Integer.compare(thisUsage, otherUsage);
        });
        for (int i = entries.length - 1; i >= 0; i--) {
            int usages = entries[i].usage;
            if (usages < minUsages) return null;
            String key = entries[i].key;
            if (!Objects.equals(key, "null") && !Objects.equals(key, "0"))
                return entries[i];
        }
        return null;
    }

    private void doDownloadLogic(@NotNull MinecraftPlugin pl, SearchResult result) {
        SearchResult.Type code = result.type;
        String type = result.getDownloadType();
        String latest = result.getLatestVersion();
        String downloadUrl = result.getDownloadUrl();
        if (pl.getCustomDownloadURL() != null) downloadUrl = pl.getCustomDownloadURL();

        if (pl.forceUpdate && code == SearchResult.Type.UP_TO_DATE)
            code = SearchResult.Type.UPDATE_AVAILABLE;

        if (code == SearchResult.Type.UP_TO_DATE) {
            return;
        }

        updatesAvailable++;
        try {
            YamlSection mLatest = pluginsConfig.get(pluginsConfigName, pl.getName(), "latest-version");
            if (mLatest != null && latest != null) mLatest.setValues(latest);
        } catch (Exception e) {
            getWarnings().add(new BWarning(this, e));
        }

        String effectiveProfile = resolveEffectiveProfile(pl.customProfile, userProfile, profileOverride);

        // Release Maturity Delay ("Soak Time") check for automatic updates (disabled by default in safety.yml)
        if (effectiveProfile.equals(automaticProfile) && !pl.forceUpdate && profileOverride == null) {
            com.osiris.autoplug.client.safety.ReleaseMaturityGate.Decision maturity =
                    com.osiris.autoplug.client.safety.ReleaseMaturityGate.evaluateFromConfig(
                            pl.getName(), latest, result.releaseTimestampMs);
            if (!maturity.allowed) {
                addInfo("[Safety] " + maturity.reason);
                return;
            }
        }

        if (effectiveProfile.equals(notifyProfile)) {
            addInfo("NOTIFY: Plugin '" + pl.getName() + "' has an update available (" + pl.getVersion() + " -> " + latest + "). Download url: " + downloadUrl);
        } else {
            if (type != null && (type.equals(".jar") || type.equals(".zip") || type.equals(".gz") || type.equals("external"))) {
                UtilsFile utilsFile = new UtilsFile();
                pl.setName(utilsFile.getValidFileName(pl.getName()));
                latest = utilsFile.getValidFileName(latest);
                if (!pl.isPremium()) {
                    File pluginsDir = FileManager.convertRelativeToAbsolutePath(updaterConfig.plugins_updater_path.asString());
                    if (effectiveProfile.equals(manualProfile)) {
                        File cache_dest = new File(GD.WORKING_DIR + "/autoplug/downloads/" + pl.getName() + "[" + latest + "].jar");
                        TaskPluginDownload task = new TaskPluginDownload("PluginDownloader", getManager(), pl.getName(), latest, downloadUrl, pl.getIgnoreContentType(), effectiveProfile, cache_dest);
                        task.plugin = pl;
                        task.searchResult = result;
                        downloadTasksList.add(task);
                        task.start();
                    } else {
                        File oldPl = new File(pl.getInstallationPath());
                        File dest = new File(pluginsDir, pl.getName() + "-LATEST-" + "[" + latest + "]" + ".jar");
                        TaskPluginDownload task = new TaskPluginDownload("PluginDownloader", getManager(), pl.getName(), latest, downloadUrl, pl.getIgnoreContentType(), effectiveProfile, dest, oldPl);
                        task.deferInstallForStaging = stagingEnabled;
                        task.snapshotManager = batchSnapshotManager;
                        task.snapshotManifest = batchSnapshotManifest;
                        task.plugin = pl;
                        task.searchResult = result;
                        downloadTasksList.add(task);
                        task.start();
                    }
                }
            } else {
                getWarnings().add(new BWarning(this, new Exception("Failed to download plugin update(" + latest + ") for " + pl.getName() + " because of unsupported type: " + type)));
            }
        }
    }

    /**
     * Resolves the plugin-details database URL. If {@code configuredUrl} is blank, defaults to
     * {@code officialWebsite + "api/minecraft-plugin-details"}. Only valid {@code http} or {@code https}
     * URLs with a non-empty host are accepted.
     */
    public static String resolveWebDatabaseUrl(String configuredUrl, String officialWebsite) {
        String trimmed = configuredUrl == null ? "" : configuredUrl.trim();
        if (trimmed.isEmpty()) {
            String base = (officialWebsite == null || officialWebsite.trim().isEmpty())
                    ? "https://autoplug.one/"
                    : officialWebsite.trim();
            if (!base.endsWith("/")) base += "/";
            return base + "api/minecraft-plugin-details";
        }
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (Exception e) {
            throw new IllegalArgumentException("Malformed URL: " + trimmed, e);
        }
        String scheme = uri.getScheme();
        if (scheme == null || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))) {
            throw new IllegalArgumentException("Only http:// or https:// URLs are allowed.");
        }
        if (uri.getHost() == null || uri.getHost().trim().isEmpty()) {
            throw new IllegalArgumentException("URL must include a valid host.");
        }
        return trimmed;
    }

    /**
     * Returns true only when {@code targetUrl} targets the exact same host (and effective port/scheme)
     * as {@code officialWebsite}, preventing {@code server.key} disclosure to third-party custom databases.
     */
    public static boolean shouldSendServerKey(String targetUrl, String officialWebsite) {
        if (targetUrl == null || officialWebsite == null) return false;
        try {
            URI target = URI.create(targetUrl.trim());
            URI official = URI.create(officialWebsite.trim());
            if (target.getHost() == null || official.getHost() == null) return false;
            if (!target.getHost().equalsIgnoreCase(official.getHost())) return false;
            String targetScheme = target.getScheme() == null ? "" : target.getScheme().toLowerCase(Locale.ROOT);
            String officialScheme = official.getScheme() == null ? "" : official.getScheme().toLowerCase(Locale.ROOT);
            if (!targetScheme.equals(officialScheme)) return false;
            int targetPort = target.getPort() != -1 ? target.getPort() : ("https".equals(targetScheme) ? 443 : 80);
            int officialPort = official.getPort() != -1 ? official.getPort() : ("https".equals(officialScheme) ? 443 : 80);
            return targetPort == officialPort;
        } catch (Exception e) {
            return false;
        }
    }

    private Entry parseWebDbEntry(JsonObject result, String field, Type typeOfSet, int minUsages) {
        if (result == null || !result.has(field) || result.get(field).isJsonNull()) return null;
        try {
            String raw = result.get(field).isJsonPrimitive()
                    ? result.get(field).getAsString()
                    : result.get(field).toString();
            if (raw == null || raw.trim().isEmpty()) return null;
            HashSet<Entry> set = gson.fromJson(raw, typeOfSet);
            return getValidEntryWithMostUsages(set, minUsages);
        } catch (Exception ignored) {
            return null;
        }
    }

    @NotNull
    public List<MinecraftPlugin> getIncludedPlugins() {
        return includedPlugins;
    }

    @NotNull
    public List<MinecraftPlugin> getExcludedPlugins() {
        return excludedPlugins;
    }

    @NotNull
    public List<MinecraftPlugin> getAllPlugins() {
        return allPlugins;
    }

    static class Entry {
        public String key;
        public int usage;

        public Entry(String key, int usage) {
            this.key = key;
            this.usage = usage;
        }
    }
}
