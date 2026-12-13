/*
 * Copyright (c) 2021-2024 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.configs;

import com.osiris.autoplug.client.utils.GD;
import com.osiris.dyml.Yaml;
import com.osiris.dyml.YamlSection;
import com.osiris.dyml.exceptions.*;

import java.io.IOException;

public class PluginsConfig extends MyYaml {

    public YamlSection keep_removed;

    public PluginsConfig() throws IOException, DuplicateKeyException, YamlReaderException, IllegalListException, YamlWriterException, NotLoadedException, IllegalKeyException {
        super(System.getProperty("user.dir") + "/autoplug/plugins.yml");

        addSingletonConfigFileEventListener(e -> {
        });

        lockFile();
        load();
        String name = getFileNameWithoutExt();
        put(name).setComments(
                "#######################################################################################################################\n" +
                        "    ___       __       ___  __\n" +
                        "   / _ |__ __/ /____  / _ \\/ /_ _____ _\n" +
                        "  / __ / // / __/ _ \\/ ___/ / // / _ `/\n" +
                        " /_/ |_\\_,_/\\__/\\___/_/  /_/\\_,_/\\_, /\n" +
                        "                                /___/ Plugins-Config\n" +
                        "Thank you for using AutoPlug!\n" +
                        "You can find detailed installation instructions here: https://autoplug.one/installer\n" +
                        "If there are any questions or you just want chat, join our Discord: https://discord.gg/GGNmtCC\n" +
                        "\n" +
                        "#######################################################################################################################\n" +
                        "\n" +
                        "\n" +
                        "IMPORTANT: Before changing a setting in this file, make sure to read its explanation below! This will save you and me a lot of time in some cases.\n" +
                        "\n" +
                        "\n" +
                        "This file contains detailed information about your installed plugins. It is fetched from each plugins 'plugin.yml' file (located inside their jars).\n" +
                        "Example configuration for the EssentialsX plugin with each setting explained:\n" +
                        "  Essentials: \n" +
                        "    exclude: false #### Set to true to skip checking this plugin.\n" +
                        "    custom-profile: #### Optional per-plugin profile override: NOTIFY, MANUAL, or AUTOMATIC.\n" +
                        "    version: 1434 #### Gets fetched from 'plugin.yml' and refreshed after each check\n " +
                        "    latest-version: 1434 #### Gets refreshed after each check\n " +
                        "    author: Zenexer #### Gets fetched from 'plugin.yml' and refreshed after each check #### If multiple names are provided, only the first author will be used.\n" +
                        "    #### Note that only one id is necessary, provided multiple for demonstration purposes.\n" +
                        "    spigot-id: 871 #### Gets found by AutoPlugs' smart search algorithm and set in a check or can be set by you #### You can find it directly in the url. Example URLs id is 78414. Example URL: https://www.spigotmc.org/resources/autoplug-automatic-plugin-updater.78414/\n " +
                        "    bukkit-id: 93271 #### BukkitDev / CurseForge Project-ID (both platforms share the same numeric ID; automatically falls back to CurseForge v1 API).\n " +
                        "    modrinth-id: #### Modrinth project ID or slug.\n" +
                        "    hangar-id: #### PaperMC Hangar project slug or owner/slug (https://hangar.papermc.io).\n" +
                        "    custom-check-url: #### Links to a JSON endpoint with version/download keys, a BlobBuilds API URL (e.g. https://blob.build/api/builds/Slimefun4/Dev), or a static builds.json repo.\n" +
                        "    custom-download-url: #### Static url to the plugins latest jar file. If set without any ID/check URL, AutoPlug downloads & compares SHA-256 hash automatically.\n" +
                        "    ignore-content-type: false #### When downloading a file the file host is asked for the file-type which must be .jar, when true this check is not performed.\n" +
                        "    force-latest: false #### If true, bypasses strict MC version compatibility checks for this plugin.\n" +
                        "    force-update: false #### If true, downloads the update every time even if its already on the latest version. Do NOT enable, unless you have a really good reason to.\n" +
                        "    alternatives: #### Make sure to configure only one alternative source per plugin.\n" +
                        "      github: \n" +
                        "        repo-name: EssentialsX/Essentials #### Provided by you #### Can be found in its url: https://github.com/EssentialsX/Essentials\n" +
                        "        asset-name: EssentialsX #### Optional #### Wrong: 'EssentialsX-1.7.23.jar', we discard the version information.\n" +
                        "        release-type: latest #### 'latest' (default), 'pre-release', 'any', or 'actions' (auto-falls back to GitHub Actions artifacts if no release matches and github-token is set).\n" +
                        "      jenkins: \n" +
                        "        project-url: https://ci.ender.zone/job/EssentialsX/ #### Provided by you ### Note that each plugins jenkins url looks different.\n" +
                        "        artifact-name: EssentialsX #### Provided by you #### Wrong: 'EssentialsX-1.7.23.jar', we discard the version information.\n" +
                        "        build-id: 1434 #### The currently installed build identifier. Don't touch this.\n" +
                        "      maven:\n" +
                        "        repo-url: https://maven.enginehub.org/repo #### Maven repo base URL or direct version directory URL\n" +
                        "        group-id: com.sk89q.worldguard\n" +
                        "        artifact-id: worldguard-bukkit\n" +
                        "        version: 7.0.7-SNAPSHOT #### Optional; omit to auto-pick latest from maven-metadata.xml\n" +
                        "The configuration for uninstalled plugins wont be removed from this file, but they are automatically excluded from future checks (the exclude value is ignored).\n" +
                        "Note for plugin devs: You can add your spigot/bukkit-id to your plugin.yml file. For more information visit " + GD.OFFICIAL_WEBSITE + "faq/2\n");

        keep_removed = put(name, "general", "keep-removed").setDefValues("true")
                .setComments("Keep the plugins entry in this file even after its removal/uninstallation?");

        save();
        unlockFile();
    }


    @Override
    public Yaml validateValues() {
        return this;
    }
}
