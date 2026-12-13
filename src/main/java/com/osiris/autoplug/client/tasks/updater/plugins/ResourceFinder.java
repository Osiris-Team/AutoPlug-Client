/*
 * Copyright (c) 2021-2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.tasks.updater.plugins;


import com.osiris.autoplug.client.tasks.updater.mods.CurseForgeAPI;
import com.osiris.autoplug.client.tasks.updater.mods.InstalledModLoader;
import com.osiris.autoplug.client.tasks.updater.mods.MinecraftMod;
import com.osiris.autoplug.client.tasks.updater.mods.ModrinthAPI;
import com.osiris.autoplug.client.tasks.updater.search.*;
import com.osiris.autoplug.client.tasks.updater.search.bukkit.BukkitSearchById;
import com.osiris.autoplug.client.tasks.updater.search.spigot.SpigotSearchByAuthor;
import com.osiris.autoplug.client.tasks.updater.search.spigot.SpigotSearchById;
import com.osiris.autoplug.client.tasks.updater.search.spigot.SpigotSearchByName;

import java.io.File;
import java.util.List;

public class ResourceFinder {

    /** Exact artifact identity; callers persist it only after an approved update is applied. */
    public String findModrinthProject(java.nio.file.Path installed) throws java.io.IOException {
        return new ModrinthAPI().findProjectForArtifact(installed);
    }

    /** Exact loader/game-version path used by isolated client and server profiles. */
    public SearchResult findCompatibleModrinthArtifact(List<String> loaders, String project, String gameVersion, java.nio.file.Path installed) {
        return new ModrinthAPI().searchCompatible(loaders, project, gameVersion, installed);
    }

    /**
     * If the spigot/bukkit id is not given this type of search
     * based on the plugins' name and author will be executed. <br>
     */
    public SearchResult findUnknownSpigotPlugin(MinecraftPlugin plugin) {
        return findUnknownSpigotPlugin(plugin, null, false);
    }

    public SearchResult findUnknownSpigotPlugin(MinecraftPlugin plugin, String mcVersion, boolean strictVersionCheck) {
        // Do spigot search by name
        SearchResult sr = new SpigotSearchByName().search(plugin);

        SearchResult sr2 = null;
        if (!SearchResult.isMatchFound(sr)) {
            // Couldn't find author or resource via first search
            // Do alternative search:
            sr2 = new SpigotSearchByAuthor().search(plugin);
            sr2.similarPlugins.addAll(sr.similarPlugins);
            sr = sr2;
        }

        if (strictVersionCheck && SearchResult.isMatchFound(sr) && plugin.getSpigotId() != 0 && !plugin.forceLatest) {
            sr = new SpigotSearchById().search(plugin, mcVersion, true);
        }

        plugin.setPremium(sr.isPremium);
        sr.plugin = plugin;
        return sr;
    }

    /**
     * If the modrinth/bukkit id is not given this type of search
     * based on the mods' name and author will be executed.
     */
    public SearchResult findByModrinthOrCurseforge(InstalledModLoader modLoader, MinecraftMod mod, String mcVersion, boolean checkNameForModLoader) {
        SearchResult sr = new ModrinthAPI().searchUpdateMod(modLoader, mod, mcVersion);

        if (sr == null || sr.type == SearchResult.Type.API_ERROR || sr.type == SearchResult.Type.RESOURCE_NOT_FOUND) {
            sr = new CurseForgeAPI().searchUpdate(modLoader, mod, mcVersion, checkNameForModLoader);
        }

        sr.mod = mod;
        return sr;
    }

    public SearchResult findPluginBySpigotId(MinecraftPlugin plugin) {
        return findPluginBySpigotId(plugin, null, false);
    }

    public SearchResult findPluginBySpigotId(MinecraftPlugin plugin, String mcVersion, boolean strictVersionCheck) {
        SearchResult sr = new SpigotSearchById().search(plugin, mcVersion, strictVersionCheck);
        plugin.setPremium(sr.isPremium);
        sr.plugin = plugin;
        return sr;
    }

    public SearchResult findPluginByBukkitId(MinecraftPlugin plugin) {
        return findPluginByBukkitId(plugin, null, false);
    }

    public SearchResult findPluginByBukkitId(MinecraftPlugin plugin, String mcVersion, boolean strictVersionCheck) {
        SearchResult sr = new BukkitSearchById().search(plugin, mcVersion, strictVersionCheck);
        // BukkitDev and CurseForge share the exact same numeric Project ID (#171):
        // if legacy ServerMods API fails or finds no download, automatically fall back to CurseForge v1 API.
        if (!SearchResult.isMatchFound(sr) || sr.downloadUrl == null || sr.downloadUrl.isEmpty()) {
            SearchResult cf = new CurseForgeAPI().searchUpdatePlugin(plugin, mcVersion, strictVersionCheck);
            if (SearchResult.isMatchFound(cf)) {
                sr = cf;
            }
        }
        plugin.setPremium(sr.isPremium);
        sr.plugin = plugin;
        return sr;
    }

    public SearchResult findPluginByModrinthId(List<String> loaders, MinecraftPlugin plugin, String mcVersion) {
        SearchResult sr = new ModrinthAPI().searchUpdatePlugin(loaders, plugin, mcVersion);
        sr.plugin = plugin;
        return sr;
    }

    public SearchResult findPluginByHangarId(MinecraftPlugin plugin, String serverSoftware, String mcVersion, boolean strictVersionCheck) {
        SearchResult sr = new HangarSearch().search(plugin, serverSoftware, mcVersion, strictVersionCheck);
        sr.plugin = plugin;
        return sr;
    }

    public SearchResult findModByModrinthId(InstalledModLoader modLoader, MinecraftMod mod, String mcVersion) {
        SearchResult sr = new ModrinthAPI().searchUpdateMod(modLoader, mod, mcVersion);
        sr.mod = mod;
        return sr;
    }

    public SearchResult findModByCurseforgeId(InstalledModLoader modLoader, MinecraftMod mod, String mcVersion, boolean checkNameForModLoader) {
        SearchResult sr = new CurseForgeAPI().searchUpdate(modLoader, mod, mcVersion, checkNameForModLoader);
        sr.mod = mod;
        return sr;
    }

    public SearchResult findByGithubUrl(MinecraftMod mod) {
        SearchResult sr = new GithubSearch().search(mod.githubRepoName, mod.githubAssetName, mod.getVersion(), mod.githubReleaseType);
        sr.mod = mod;
        return sr;
    }

    public SearchResult findByJenkinsUrl(MinecraftMod mod) {
        SearchResult sr = new JenkinsSearch().search(mod.jenkinsProjectUrl, mod.jenkinsArtifactName, mod.jenkinsBuildId);
        sr.mod = mod;
        return sr;
    }

    public SearchResult findByGithubUrl(MinecraftPlugin plugin) {
        SearchResult sr = new GithubSearch().search(plugin.getGithubRepoName(), plugin.getGithubAssetName(), plugin.getVersion(), plugin.githubReleaseType);
        plugin.setPremium(sr.isPremium);
        sr.plugin = plugin;
        return sr;
    }

    public SearchResult findByJenkinsUrl(MinecraftPlugin plugin) {
        SearchResult sr = new JenkinsSearch().search(plugin.getJenkinsProjectUrl(), plugin.getJenkinsArtifactName(), plugin.getJenkinsBuildId());
        plugin.setPremium(sr.isPremium);
        sr.plugin = plugin;
        return sr;
    }

    public SearchResult findByCustomCheckURL(MinecraftMod mod) {
        SearchResult sr = new CustomCheckURL().doCustomCheck(mod.customCheckURL, mod.getVersion());
        sr.mod = mod;
        return sr;
    }

    public SearchResult findByCustomCheckURL(MinecraftPlugin plugin) {
        SearchResult sr = new CustomCheckURL().doCustomCheck(plugin.customCheckURL, plugin.getVersion());
        sr.plugin = plugin;
        return sr;
    }

    public SearchResult findByCustomDownloadURL(MinecraftPlugin plugin) {
        File installed = plugin.getInstallationPath() != null ? new File(plugin.getInstallationPath()) : null;
        SearchResult sr = new CustomDownloadUrlChecker().check(plugin.getCustomDownloadURL(), installed, plugin.getVersion());
        sr.plugin = plugin;
        return sr;
    }

    public SearchResult findByCustomDownloadURL(MinecraftMod mod) {
        File installed = mod.installationPath != null ? new File(mod.installationPath) : null;
        SearchResult sr = new CustomDownloadUrlChecker().check(mod.customDownloadURL, installed, mod.getVersion());
        sr.mod = mod;
        return sr;
    }

    public SearchResult findByMaven(MinecraftPlugin plugin) {
        SearchResult sr = new MavenSearch().search(plugin.mavenRepoUrl, plugin.mavenGroupId, plugin.mavenArtifactId, plugin.mavenVersion, plugin.getVersion());
        sr.plugin = plugin;
        return sr;
    }

    public SearchResult findByMaven(MinecraftMod mod) {
        SearchResult sr = new MavenSearch().search(mod.mavenRepoUrl, mod.mavenGroupId, mod.mavenArtifactId, mod.mavenVersion, mod.getVersion());
        sr.mod = mod;
        return sr;
    }
}
