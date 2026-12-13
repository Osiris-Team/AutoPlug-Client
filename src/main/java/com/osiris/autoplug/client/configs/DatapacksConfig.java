/*
 * Copyright (c) 2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.configs;

import com.osiris.dyml.Yaml;
import com.osiris.dyml.YamlSection;
import com.osiris.dyml.exceptions.*;

import java.io.IOException;

/**
 * Configuration for the automatic Datapack updater (issue #62).
 */
public class DatapacksConfig extends MyYaml {
    public YamlSection enable;
    public YamlSection profile;
    public YamlSection paths;
    public YamlSection keep_removed;

    public DatapacksConfig() throws IOException, DuplicateKeyException, YamlReaderException, IllegalListException, YamlWriterException, NotLoadedException, IllegalKeyException {
        super(System.getProperty("user.dir") + "/autoplug/datapacks.yml");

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
                        "                                /___/ Datapacks-Config\n" +
                        "Thank you for using AutoPlug!\n" +
                        "#######################################################################################################################\n" +
                        "Automatically checks and updates .zip datapacks inside your world datapacks folder(s).\n" +
                        "Supported sources per datapack: modrinth-id (auto-detected via SHA-1 hash when possible), custom-check-url, or custom-download-url.\n");

        enable = put(name, "general", "enable").setDefValues("false")
                .setComments("Enable/disable automatic datapack update checks before server startup.");
        profile = put(name, "general", "profile").setDefValues("AUTOMATIC")
                .setComments("Available profiles: NOTIFY, MANUAL, AUTOMATIC.");
        paths = put(name, "general", "paths").setDefValues("./world/datapacks")
                .setComments("List of datapack folders to check (e.g. ./world/datapacks).");
        keep_removed = put(name, "general", "keep-removed").setDefValues("true")
                .setComments("Keep removed datapack entries in this file?");

        save();
        unlockFile();
    }

    @Override
    public Yaml validateValues() {
        return this;
    }
}
