/*
 * Copyright (c) 2021-2024 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.tasks.updater.mods;

import com.osiris.autoplug.client.Server;
import com.osiris.autoplug.client.configs.ModsConfig;
import com.osiris.autoplug.client.configs.UpdaterConfig;
import com.osiris.autoplug.client.configs.WebConfig;
import com.osiris.autoplug.client.managers.FileManager;
import com.osiris.autoplug.client.network.online.connections.ConModsUpdateResult;
import com.osiris.autoplug.client.tasks.updater.plugins.ResourceFinder;
import com.osiris.autoplug.client.tasks.updater.search.SearchResult;
import com.osiris.autoplug.client.utils.GD;
import com.osiris.autoplug.client.utils.SteamCMD;
import com.osiris.autoplug.client.utils.UtilsFile;
import com.osiris.autoplug.client.utils.UtilsMinecraft;
import com.osiris.betterthread.BThread;
import com.osiris.betterthread.BThreadManager;
import com.osiris.betterthread.BWarning;
import com.osiris.dyml.YamlSection;
import com.osiris.dyml.exceptions.DuplicateKeyException;
import org.jetbrains.annotations.NotNull;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public class TaskModsUpdater extends BThread {
    //private final ModsUpdateResultConnection con;
    private final String notifyProfile = "NOTIFY";
    private final String manualProfile = "MANUAL";
    private final String automaticProfile = "AUTOMATIC";
    private final int updatesDownloaded = 0;
    private final List<ModDownloadTask> downloadTasksList = new ArrayList<>();
    @NotNull
    private final List<MinecraftMod> includedMods = new ArrayList<>();
    @NotNull
    private final List<MinecraftMod> allMods = new ArrayList<>();
    @NotNull
    private final List<MinecraftMod> excludedMods = new ArrayList<>();
    ModsConfig modsConfig;
    private UpdaterConfig updaterConfig;
    private String userProfile;
    public String profileOverride;
    public String targetModName;
    private String modsConfigName;
    private Socket online_socket;
    private DataInputStream online_dis;
    private DataOutputStream online_dos;
    private int updatesAvailable = 0;
    private boolean stagingEnabled;
    private com.osiris.autoplug.client.safety.UpdateSnapshotManager batchSnapshotManager;
    private com.osiris.autoplug.client.safety.UpdateSnapshotManager.SnapshotManifest batchSnapshotManifest;
    private final List<TaskModDownload> deferredStagingDownloads = new ArrayList<>();

    public TaskModsUpdater(String name, BThreadManager manager) {
        super(name, manager);
    }


    @Override
    public void runAtStart() throws Exception {
        updaterConfig = new UpdaterConfig();
        if (!updaterConfig.mods_updater.asBoolean() && profileOverride == null && targetModName == null) {
            skip();
            return;
        }
        if (Server.isRunning()) throw new Exception("Cannot perform mods update while server is running!");

        stagingEnabled = com.osiris.autoplug.client.safety.StagingManager.isEnabledInConfig();
        if (com.osiris.autoplug.client.safety.UpdateSnapshotManager.isEnabledInConfig()) {
            try {
                batchSnapshotManager = com.osiris.autoplug.client.safety.UpdateSnapshotManager.fromConfig();
                batchSnapshotManifest = batchSnapshotManager.beginSnapshot("ModsUpdater");
            } catch (Exception e) {
                getWarnings().add(new BWarning(this, e, "Failed to initialize pre-update snapshot."));
            }
        }

        modsConfig = new ModsConfig();
        modsConfig.load(); // No lock needed, since there are no other threads that access this file
        String name = modsConfig.getFileNameWithoutExt();


        // First we get the latest mod details from the yml config.
        // The minimum required information is:
        // name, version, and author. Otherwise they won't get update-checked by AutoPlug (and are not inside the list below).
        setStatus("Fetching latest mod data...");

        userProfile = (profileOverride != null && !profileOverride.trim().isEmpty())
                ? profileOverride.trim().toUpperCase(java.util.Locale.ROOT)
                : updaterConfig.mods_updater_profile.asString();
        File modsDir = FileManager.convertRelativeToAbsolutePath(updaterConfig.mods_updater_path.asString());
        this.allMods.addAll(new UtilsMinecraft().getMods(modsDir));
        this.allMods.addAll(SteamWorkshopMod.findIn(modsDir));

        for (MinecraftMod installedMod :
                allMods) {
            try {
                final String plName = installedMod.getName();
                if (installedMod.getName() == null || installedMod.getName().isEmpty())
                    throw new Exception("The mods name couldn't be determined for '" + installedMod.installationPath + "'!");

                YamlSection exclude = modsConfig.put(name, plName, "exclude").setDefValues("false");
                YamlSection customProfile = modsConfig.put(name, plName, "custom-profile");
                YamlSection version = modsConfig.put(name, plName, "version");
                if (installedMod.getVersion() != null) version.setDefValues(installedMod.getVersion());
                YamlSection latestVersion = modsConfig.put(name, plName, "latest-version");
                YamlSection author = modsConfig.put(name, plName, "author");
                if (installedMod.getAuthor() != null) author.setDefValues(installedMod.getAuthor());
                YamlSection modrinthId = modsConfig.put(name, plName, "modrinth-id");
                YamlSection curseforgeId = modsConfig.put(name, plName, "curseforge-id");
                YamlSection steamWorkshopId = modsConfig.put(name, plName, "steam-workshop-id");
                YamlSection ignoreContentType = modsConfig.put(name, plName, "ignore-content-type").setDefValues("false");
                YamlSection forceLatest = modsConfig.put(name, plName, "force-latest").setDefValues("false");
                YamlSection forceUpdate = modsConfig.put(name, plName, "force-update").setDefValues("false");
                YamlSection customCheckURL = modsConfig.put(name, plName, "custom-check-url");
                YamlSection customDownloadURL = modsConfig.put(name, plName, "custom-download-url");
                YamlSection githubRepoUrl = modsConfig.put(name, plName, "alternatives", "github", "repo-name");
                YamlSection githubAssetName = modsConfig.put(name, plName, "alternatives", "github", "asset-name");
                YamlSection githubReleaseType = modsConfig.put(name, plName, "alternatives", "github", "release-type");
                YamlSection jenkinsProjectUrl = modsConfig.put(name, plName, "alternatives", "jenkins", "project-url");
                YamlSection jenkinsArtifactName = modsConfig.put(name, plName, "alternatives", "jenkins", "artifact-name");
                YamlSection jenkinsBuildId = modsConfig.put(name, plName, "alternatives", "jenkins", "build-id").setDefValues("0");
                YamlSection mavenRepoUrl = modsConfig.put(name, plName, "alternatives", "maven", "repo-url");
                YamlSection mavenGroupId = modsConfig.put(name, plName, "alternatives", "maven", "group-id");
                YamlSection mavenArtifactId = modsConfig.put(name, plName, "alternatives", "maven", "artifact-id");
                YamlSection mavenVersion = modsConfig.put(name, plName, "alternatives", "maven", "version");

                if (installedMod.modrinthId != null && modrinthId.asString() == null)
                    modrinthId.setValues(installedMod.modrinthId);
                if (installedMod.curseforgeId != null && curseforgeId.asString() == null)
                    curseforgeId.setValues(installedMod.curseforgeId);
                if (installedMod instanceof SteamWorkshopMod)
                    steamWorkshopId.setValues(((SteamWorkshopMod) installedMod).getPublishedId());

                // Update the detailed mods in-memory values
                installedMod.modrinthId = (modrinthId.asString());
                installedMod.curseforgeId = (curseforgeId.asString());
                installedMod.ignoreContentType = (ignoreContentType.asBoolean());
                installedMod.forceLatest = (forceLatest.asBoolean());
                installedMod.customCheckURL = (customCheckURL.asString());
                installedMod.customDownloadURL = (customDownloadURL.asString());
                installedMod.githubRepoName = (githubRepoUrl.asString());
                installedMod.githubAssetName = (githubAssetName.asString());
                installedMod.githubReleaseType = githubReleaseType.asString();
                installedMod.mavenRepoUrl = mavenRepoUrl.asString();
                installedMod.mavenGroupId = mavenGroupId.asString();
                installedMod.mavenArtifactId = mavenArtifactId.asString();
                installedMod.mavenVersion = mavenVersion.asString();
                installedMod.customProfile = customProfile.asString();
                installedMod.jenkinsProjectUrl = (jenkinsProjectUrl.asString());
                installedMod.jenkinsArtifactName = (jenkinsArtifactName.asString());
                installedMod.jenkinsBuildId = (jenkinsBuildId.asInt());
                installedMod.forceUpdate = forceUpdate.asBoolean();
                if (installedMod instanceof SteamWorkshopMod) {
                    // Steam Workshop mods don't have the usual jar metadata (author etc.),
                    // so the checks below don't apply to them.
                    ((SteamWorkshopMod) installedMod).setPublishedId(steamWorkshopId.asString());
                    installedMod.setVersion(version.asString());
                    if (exclude.asBoolean())
                        excludedMods.add(installedMod);
                    else
                        includedMods.add(installedMod);
                    continue;
                }

                if (targetModName != null && !plName.equalsIgnoreCase(targetModName.trim())) {
                    continue;
                }

                boolean hasAltModSource = (installedMod.customDownloadURL != null && !installedMod.customDownloadURL.trim().isEmpty())
                        || (installedMod.customCheckURL != null && !installedMod.customCheckURL.trim().isEmpty())
                        || (installedMod.mavenRepoUrl != null && !installedMod.mavenRepoUrl.trim().isEmpty())
                        || (installedMod.githubRepoName != null && !installedMod.githubRepoName.trim().isEmpty())
                        || (installedMod.jenkinsProjectUrl != null && !installedMod.jenkinsProjectUrl.trim().isEmpty());

                // Check for missing version in internal config
                if (!hasAltModSource && (installedMod.getVersion() == null)
                        && (modrinthId.asString() == null)
                        && (curseforgeId.asString() == null)) {
                    excludedMods.add(installedMod);
                    this.addWarning("Mod " + installedMod.getName() + " is missing 'version' in its internal config file and was skipped.");
                    continue;
                }

                // Check for missing author in internal config
                if (!hasAltModSource && (installedMod.getAuthor() == null)
                        && (modrinthId.asString() == null)
                        && (curseforgeId.asString() == null)
                        && jenkinsArtifactName.asString() == null
                        && githubAssetName.asString() == null) {
                    excludedMods.add(installedMod);
                    this.addWarning("Mod " + installedMod.getName() + " is missing 'author' or 'authors' in its internal config file and was skipped.");
                    continue;
                }

                if (exclude.asBoolean())
                    excludedMods.add(installedMod);
                else
                    includedMods.add(installedMod);
            } catch (DuplicateKeyException e) {
                addWarning(new BWarning(this, e, "Duplicate mod '" + installedMod.getName() + "' (or mod name from its internal config) found in your mods directory. " +
                        "Its recommended to remove it."));
            } catch (Exception e) {
                addWarning(new BWarning(this, e));
            }
        }

        if (modsConfig.keep_removed.asBoolean())
            modsConfig.save();
        else {
            modsConfig.save(true); // This overwrites the file and removes everything else that wasn't added via the add/put method before.
        }
        modsConfigName = modsConfig.getFileNameWithoutExt();

        // TODO DO COOL-DOWN CHECK STUFF LOCALLY
        /*
        long msLeft = online_dis.readLong(); // 0 if the last mods check was over 4 hours ago, else it returns the time left, till a new check is allowed
        if (msLeft != 0) {
            skip("Skipped. Cool-down still active (" + (msLeft / 60000) + " minutes remaining).");
            return;
        }

         */
        int includedSize = includedMods.size();
        if (includedSize == 0)
            throw new Exception("No mods found in " + updaterConfig.mods_updater_path.asString() + "! Nothing to check...");
        setMax(includedSize);

        // TODO USE THIS FOR RESULT REPORT
        int sizeJenkinsMods = 0;
        int sizeGithubMods = 0;
        int sizemodrinthMods = 0;
        int sizeBukkitMods = 0;
        int sizeUnknownMods = 0;
        int sizeCustomMods = 0;
        int sizeSteamWorkshopMods = 0;


        String mcVersion = updaterConfig.mods_updater_version.asString();
        if (mcVersion == null) mcVersion = updaterConfig.server_updater_version.asString();
        // mcVersion lookup from Server.getMCVersion() is deferred until a mod actually needs it
        // (e.g. Modrinth / CurseForge), so servers with only Workshop mods or non-JAR servers don't fail.

        ExecutorService executorService;
        if (updaterConfig.mods_updater_async.asBoolean())
            executorService = Executors.newFixedThreadPool(includedSize);
        else
            executorService = Executors.newSingleThreadExecutor();
        InstalledModLoader modLoader = new InstalledModLoader();
        List<Future<SearchResult>> activeFutures = new ArrayList<>();
        for (MinecraftMod mod :
                includedMods) {
            try {
                setStatus("Initialising update check for  " + mod.getName() + "...");
                if (mod instanceof SteamWorkshopMod) { // STEAM WORKSHOP MOD
                    sizeSteamWorkshopMods++;
                    activeFutures.add(executorService.submit(() -> createSteamWorkshopUpdateFinder().find((SteamWorkshopMod) mod)));
                } else if (mod.customCheckURL != null) { // Custom Check
                    sizeCustomMods++;
                    activeFutures.add(executorService.submit(() -> new ResourceFinder().findByCustomCheckURL(mod)));
                } else if (mod.jenkinsProjectUrl != null) { // JENKINS MOD
                    sizeJenkinsMods++;
                    activeFutures.add(executorService.submit(() -> new ResourceFinder().findByJenkinsUrl(mod)));
                } else if (mod.mavenRepoUrl != null) { // MAVEN MOD
                    activeFutures.add(executorService.submit(() -> new ResourceFinder().findByMaven(mod)));
                } else if (mod.githubRepoName != null) { // GITHUB MOD (Releases + auto-fallback to Actions)
                    sizeGithubMods++;
                    activeFutures.add(executorService.submit(() -> new ResourceFinder().findByGithubUrl(mod)));
                } else if (mod.modrinthId == null && mod.curseforgeId == null && mod.customDownloadURL != null) {
                    // Issue #227: custom-download-url only
                    activeFutures.add(executorService.submit(() -> new ResourceFinder().findByCustomDownloadURL(mod)));
                } else {
                    sizeUnknownMods++; // MODRINTH OR CURSEFORGE MOD
                    mod.ignoreContentType = true; // TODO temporary workaround for xamazon-json content type curseforge/bukkit issue: https://github.com/Osiris-Team/AutoPlug-Client/issues/109
                    if (mcVersion == null) mcVersion = Server.getMCVersion();
                    String finalMcVersion = mcVersion;
                    activeFutures.add(executorService.submit(() -> new ResourceFinder().findByModrinthOrCurseforge(modLoader, mod, finalMcVersion, updaterConfig.mods_update_check_name_for_mod_loader.asBoolean())));
                }
            } catch (Exception e) {
                this.getWarnings().add(new BWarning(this, e, "Critical error while searching for update for '" + mod.getName() + "' mod!"));
            }
        }

        List<SearchResult> results = new ArrayList<>();
        while (!activeFutures.isEmpty()) {
            Thread.sleep(250);
            Future<SearchResult> finishedFuture = null;
            for (Future<SearchResult> future :
                    activeFutures) {
                if (future.isDone()) {
                    finishedFuture = future;
                    break;
                }
            }

            if (finishedFuture != null) {
                activeFutures.remove(finishedFuture);
                SearchResult result = finishedFuture.get();
                results.add(result);
                MinecraftMod mod = result.mod;
                SearchResult.Type code = result.type;
                String type = result.getDownloadType(); // The file type to download (Note: When 'external' is returned nothing will be downloaded. Working on a fix for this!)
                String latest = result.getLatestVersion(); // The latest version as String
                String downloadUrl = result.getDownloadUrl(); // The download url for the latest version
                String resultModrinthId = mod.modrinthId;
                String resultCurseForgeId = mod.curseforgeId;
                this.setStatus("Checked '" + mod.getName() + "' mod (" + results.size() + "/" + includedSize + ")");
                if (code == SearchResult.Type.UP_TO_DATE || code == SearchResult.Type.UPDATE_AVAILABLE) {
                    doDownloadLogic(mod, result);
                } else if (code == SearchResult.Type.API_ERROR)
                    if (result.getException() != null)
                        getWarnings().add(new BWarning(this, result.getException(), "There was an api-error for " + mod.getName() + "!"));
                    else
                        getWarnings().add(new BWarning(this, new Exception("There was an api-error for " + mod.getName() + "!")));
                else if (code == SearchResult.Type.RESOURCE_NOT_FOUND)
                    getWarnings().add(new BWarning(this, new Exception("Mod " + mod.getName() + " was not found by the search-algorithm! Specify an id in /autoplug/mods.yml file.")));
                else
                    getWarnings().add(new BWarning(this, new Exception("Unknown error occurred! Code: " + code + "."), "Notify the developers. Fastest way is through discord (https://discord.gg/GGNmtCC)."));

                try {
                    YamlSection mModrinthId = modsConfig.get(modsConfigName, mod.getName(), "modrinth-id");
                    if (resultModrinthId != null && mModrinthId.asString() == null) // Because we can get a "null" string from the server
                        mModrinthId.setValues(resultModrinthId);

                    YamlSection mCurseForgeId = modsConfig.get(modsConfigName, mod.getName(), "curseforge-id");
                    if (resultCurseForgeId != null && mCurseForgeId.asString() == null) // Because we can get a "null" string from the server
                        mCurseForgeId.setValues(resultCurseForgeId);

                    // The config gets saved at the end of the runAtStart method.
                } catch (Exception e) {
                    getWarnings().add(new BWarning(this, e));
                }
            }
        }

        executorService.shutdown();

        // Wait until all download tasks have finished.
        while (!downloadTasksList.isEmpty()) {
            Thread.sleep(1000);
            ModDownloadTask download = null;
            for (ModDownloadTask task :
                    downloadTasksList) {
                if (!task.isAlive()) {
                    download = task;
                    break;
                }
            }

            if (download != null) {
                downloadTasksList.remove(download);
                SearchResult matchingResult = null;
                for (SearchResult result :
                        results) {
                    if (result.mod.getName().equals(download.getPlName())) {
                        matchingResult = result;
                        break;
                    }
                }
                if (matchingResult == null)
                    throw new Exception("This should not happen! Please report to the devs!");

                if (download.isDownloadSuccessful())
                    matchingResult.type = SearchResult.Type.UPDATE_DOWNLOADED;

                if (download instanceof TaskModDownload) {
                    TaskModDownload md = (TaskModDownload) download;
                    if (md.deferInstallForStaging
                            && md.isDownloadSuccessful()
                            && !md.isBlockedBySecurity
                            && md.getDownloadDest() != null
                            && md.getDownloadDest().isFile()) {
                        deferredStagingDownloads.add(md);
                    }
                }

                if (download.isInstallSuccessful()) {
                    matchingResult.type = SearchResult.Type.UPDATE_INSTALLED;
                    YamlSection jenkinsBuildId = modsConfig.get(
                            modsConfigName, download.getPlName(), "alternatives", "jenkins", "build-id");
                    if (jenkinsBuildId != null && download.getSearchResult().jenkinsId > 0)
                        jenkinsBuildId.setValues(String.valueOf(download.getSearchResult().jenkinsId));
                    YamlSection version = modsConfig.get(
                            modsConfigName, download.getPlName(), "version");
                    if (version != null && download.getSearchResult().getLatestVersion() != null)
                        version.setValues(download.getSearchResult().getLatestVersion());
                }

            }
        }

        // Ephemeral Staging Verification for deferred AUTOMATIC mod updates (when enabled in safety.yml)
        if (stagingEnabled && !deferredStagingDownloads.isEmpty()) {
            setStatus("Testing " + deferredStagingDownloads.size() + " mod update(s) in ephemeral staging server...");
            List<com.osiris.autoplug.client.safety.StagingManager.CandidateUpdate> candidates = new ArrayList<>();
            java.util.Map<String, TaskModDownload> taskByName = new java.util.LinkedHashMap<>();
            String modsSubdir = com.osiris.autoplug.client.safety.StagingManager
                    .resolveRelativeSubdir(GD.WORKING_DIR, modsDir, "mods");
            for (TaskModDownload md : deferredStagingDownloads) {
                candidates.add(new com.osiris.autoplug.client.safety.StagingManager.CandidateUpdate(
                        "MOD", md.getPlName(), md.getPlLatestVersion(),
                        md.getDownloadDest(), md.getDeleteDest(), md.getFinalDest(), modsSubdir));
                taskByName.put(md.getPlName(), md);
            }
            com.osiris.autoplug.client.safety.StagingManager.BatchVerificationResult vr =
                    com.osiris.autoplug.client.safety.StagingManager.verifyBatch(
                            GD.WORKING_DIR, candidates,
                            com.osiris.autoplug.client.safety.StagingManager.StagingOptions.fromConfig());
            for (com.osiris.autoplug.client.safety.StagingManager.CandidateUpdate approved : vr.approved) {
                TaskModDownload md = taskByName.get(approved.name);
                if (md == null) continue;
                try {
                    md.installStagedFile();
                    for (SearchResult r : results) {
                        if (r.mod != null && r.mod.getName().equals(md.getPlName())) {
                            r.type = SearchResult.Type.UPDATE_INSTALLED;
                            break;
                        }
                    }
                    YamlSection jenkinsBuildId = modsConfig.get(
                            modsConfigName, md.getPlName(), "alternatives", "jenkins", "build-id");
                    if (jenkinsBuildId != null && md.getSearchResult() != null && md.getSearchResult().jenkinsId > 0)
                        jenkinsBuildId.setValues(String.valueOf(md.getSearchResult().jenkinsId));
                    YamlSection version = modsConfig.get(modsConfigName, md.getPlName(), "version");
                    if (version != null && md.getSearchResult() != null && md.getSearchResult().getLatestVersion() != null)
                        version.setValues(md.getSearchResult().getLatestVersion());
                } catch (Exception e) {
                    getWarnings().add(new BWarning(this, e, "Failed to install staging-approved mod " + md.getPlName()));
                }
            }
            File quarantineDir = new File(GD.WORKING_DIR, "autoplug/quarantine");
            for (com.osiris.autoplug.client.safety.StagingManager.CandidateUpdate rejected : vr.rejected) {
                String reason = vr.rejectionReasons.getOrDefault(rejected.name, "Failed staging verification.");
                com.osiris.autoplug.client.safety.SupplyChainSecurityGate.quarantineArtifact(
                        rejected.downloadedFile, quarantineDir, rejected.name, "Staging failed: " + reason, null);
                getWarnings().add(new BWarning(this, "[Staging] Quarantined mod update '" + rejected.name
                        + "' (" + rejected.newVersion + "): " + reason));
            }
        }

        boolean anyInstalled = false;
        List<String> installedLabels = new ArrayList<>();
        for (SearchResult r : results) {
            if (r.type == SearchResult.Type.UPDATE_INSTALLED) {
                anyInstalled = true;
                if (r.mod != null) {
                    installedLabels.add("Mod:" + r.mod.getName()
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
            com.osiris.autoplug.client.safety.ConfigGitTracker.recordPreUpdateBaselineIfEnabled("ModsUpdater", installedLabels);
        }

        modsConfig.save();

        if (targetModName == null
                && com.osiris.autoplug.client.Main.CON != null
                && com.osiris.autoplug.client.Main.CON.isConnected()
                && new WebConfig().send_mods_updater_results.asBoolean()) {
            setStatus("Sending update check results to AutoPlug-Web...");
            try {
                new ConModsUpdateResult(results, excludedMods)
                        .open();
            } catch (Exception e) {
                addWarning(new BWarning(this, e));
            }
        }

        if (excludedMods.size() > 0) {
            includedSize += excludedMods.size();
            finish("Checked " + results.size() + "/" + includedSize + " mods. Some mods were excluded.");
        } else {
            finish("Checked " + results.size() + "/" + includedSize + " mods.");
        }

    }

    private void doDownloadLogic(@NotNull MinecraftMod mod, SearchResult result) {
        SearchResult.Type code = result.type;
        String type = result.getDownloadType(); // The file type to download (Note: When 'external' is returned nothing will be downloaded. Working on a fix for this!)
        String latest = result.getLatestVersion(); // The latest version as String
        String downloadUrl = result.getDownloadUrl(); // The download url for the latest version
        if (mod.customDownloadURL != null) downloadUrl = mod.customDownloadURL;

        if (mod.forceUpdate && code == SearchResult.Type.UP_TO_DATE)
            code = SearchResult.Type.UPDATE_AVAILABLE;

        if (code == SearchResult.Type.UP_TO_DATE) {
            //getSummary().add("Mod " +pl.getName()+ " is already on the latest version (" + pl.getVersion() + ")"); // Only for testing right now
        } else {
            updatesAvailable++;

            try {
                // Update the in-memory config
                YamlSection mLatest = modsConfig.get(modsConfigName, mod.getName(), "latest-version");
                mLatest.setValues(latest); // Gets saved later
            } catch (Exception e) {
                getWarnings().add(new BWarning(this, e));
            }

            String effectiveProfile = com.osiris.autoplug.client.tasks.updater.plugins.TaskPluginsUpdater
                    .resolveEffectiveProfile(mod.customProfile, userProfile, profileOverride);

            // Release Maturity Delay ("Soak Time") check for automatic updates (disabled by default in safety.yml)
            if (effectiveProfile.equals(automaticProfile) && !mod.forceUpdate && profileOverride == null) {
                com.osiris.autoplug.client.safety.ReleaseMaturityGate.Decision maturity =
                        com.osiris.autoplug.client.safety.ReleaseMaturityGate.evaluateFromConfig(
                                mod.getName(), latest, result.releaseTimestampMs);
                if (!maturity.allowed) {
                    addInfo("[Safety] " + maturity.reason);
                    return;
                }
            }

            if (effectiveProfile.equals(notifyProfile)) {
                if (mod instanceof SteamWorkshopMod)
                    addInfo("NOTIFY: Steam Workshop mod '" + mod.getName() + "' has an update available (" + mod.getVersion() + " -> " + latest + ").");
                else
                    addInfo("NOTIFY: Mod '" + mod.getName() + "' has an update available (" + mod.getVersion() + " -> " + latest + "). Download url: " + downloadUrl);
            } else {
                if (mod instanceof SteamWorkshopMod) {
                    SteamWorkshopMod wsMod = (SteamWorkshopMod) mod;
                    String workshopAppId = wsMod.getConsumerAppId();
                    if (workshopAppId == null || !workshopAppId.matches("\\d+")) {
                        workshopAppId = createSteamWorkshopUpdateFinder().getWorkshopAppId();
                    }
                    if (workshopAppId == null) {
                        getWarnings().add(new BWarning(this, new Exception("Steam Workshop mod '" + mod.getName() + "' was found, but neither Workshop metadata nor server-updater.software provided a numeric Steam app-id.")));
                        return;
                    }

                    TaskSteamWorkshopModDownload task = new TaskSteamWorkshopModDownload("SteamWorkshopModDownloader", getManager(),
                            wsMod, workshopAppId, effectiveProfile, createSteamCMD(), result);
                    downloadTasksList.add(task);
                    task.start();
                    return;
                }
                // Make sure that plName and plLatestVersion do not contain any slashes (/ or \) that could break the file name
                UtilsFile utilsFile = new UtilsFile();
                mod.setName(utilsFile.getValidFileName(mod.getName()));
                latest = utilsFile.getValidFileName(latest);
                if (type != null && (type.equals(".jar") || type.equals(".zip") || type.equals(".gz") || type.equals("external"))) {
                    if (effectiveProfile.equals(manualProfile)) {
                        File cache_dest = new File(GD.WORKING_DIR + "/autoplug/downloads/" + mod.getName() + "[" + latest + "].jar");
                        TaskModDownload task = new TaskModDownload("ModDownloader", getManager(), mod.getName(),
                                latest, downloadUrl, mod.ignoreContentType, effectiveProfile, cache_dest);
                        task.mod = mod;
                        task.searchResult = result;
                        downloadTasksList.add(task);
                        task.start();
                    } else {
                        File modsTargetDir = FileManager.convertRelativeToAbsolutePath(updaterConfig.mods_updater_path.asString());
                        File oldPl = new File(mod.installationPath);
                        File dest = new File(modsTargetDir, mod.getName() + "-LATEST-" + "[" + latest + "]" + ".jar");
                        TaskModDownload task = new TaskModDownload("ModDownloader", getManager(), mod.getName(),
                                latest, downloadUrl, mod.ignoreContentType, effectiveProfile, dest, oldPl);
                        task.deferInstallForStaging = stagingEnabled;
                        task.snapshotManager = batchSnapshotManager;
                        task.snapshotManifest = batchSnapshotManifest;
                        task.mod = mod;
                        task.searchResult = result;
                        downloadTasksList.add(task);
                        task.start();
                    }
                } else
                    getWarnings().add(new BWarning(this, new Exception("Failed to download mod update(" + latest + ") for " + mod.getName() + " because of unsupported type: " + type)));
            }
        }

    }

    SteamWorkshopUpdateFinder createSteamWorkshopUpdateFinder() {
        return new SteamWorkshopUpdateFinder(updaterConfig, createSteamCMD());
    }

    SteamCMD createSteamCMD() {
        return new SteamCMD();
    }

    /**
     * Returns a list containing only mods, that contain all the information needed to perform a search. <br>
     * That means, that a mod must have its name, its authors name and its version in its internal config file.
     */
    @NotNull
    public List<MinecraftMod> getIncludedMods() {
        return includedMods;
    }

    @NotNull
    public List<MinecraftMod> getExcludedMods() {
        return excludedMods;
    }

    /**
     * Returns a list containing all mods found in the /mods directory. <br>
     */
    @NotNull
    public List<MinecraftMod> getAllMods() {
        return allMods;
    }

}
