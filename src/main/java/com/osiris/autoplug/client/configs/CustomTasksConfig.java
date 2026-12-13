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
 * Configuration for user-defined Pre and Post custom lifecycle tasks/scripts (issue #199).
 */
public class CustomTasksConfig extends MyYaml {
    public YamlSection enable;
    public YamlSection timeout_seconds;
    public YamlSection pre_ap_startup;
    public YamlSection post_ap_startup;
    public YamlSection pre_server_start;
    public YamlSection post_server_start;
    public YamlSection pre_ap_shutdown;
    public YamlSection post_ap_shutdown;

    public CustomTasksConfig() throws IOException, DuplicateKeyException, YamlReaderException, IllegalListException, YamlWriterException, NotLoadedException, IllegalKeyException {
        super(System.getProperty("user.dir") + "/autoplug/custom-tasks.yml");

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
                        "                                /___/ Custom-Tasks-Config\n" +
                        "Define shell commands or script files (.sh / .bat / .cmd) to run at each AutoPlug lifecycle hook.\n" +
                        "Missing script files are skipped with a warning rather than aborting startup.\n" +
                        "#######################################################################################################################");

        enable = put(name, "enable").setDefValues("false")
                .setComments("Enable/disable execution of custom pre/post lifecycle tasks.");
        timeout_seconds = put(name, "timeout-seconds").setDefValues("120")
                .setComments("Maximum time in seconds to wait for each custom command/script (0 = no timeout).");

        pre_ap_startup = put(name, "pre-ap-startup")
                .setComments("Commands or script paths executed before AutoPlug initializes its tasks/connections.");
        post_ap_startup = put(name, "post-ap-startup")
                .setComments("Commands or script paths executed after AutoPlug finishes initialization.");
        pre_server_start = put(name, "pre-server-start")
                .setComments("Commands or script paths executed right before the Minecraft server process starts.");
        post_server_start = put(name, "post-server-start")
                .setComments("Commands or script paths executed right after the Minecraft server process starts.");
        pre_ap_shutdown = put(name, "pre-ap-shutdown")
                .setComments("Commands or script paths executed at the start of AutoPlug shutdown (before stopping the server).");
        post_ap_shutdown = put(name, "post-ap-shutdown")
                .setComments("Commands or script paths executed at the end of AutoPlug shutdown (after stopping the server).");

        save();
        unlockFile();
    }

    @Override
    public Yaml validateValues() {
        return this;
    }
}
