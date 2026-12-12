/*
 * Copyright (c) 2022-2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.ui;

import com.osiris.autoplug.client.Target;
import com.osiris.autoplug.client.utils.GD;

import javax.swing.*;
import java.awt.*;
import java.io.File;

/** Unified server content panel hosting Plugins, Mods, AutoPlug YAML Config, and Tools. */
public class ServerPanel extends JPanel implements AutoCloseable {
    private final AutoPlugConfigPanel configPanel;

    public ServerPanel(Container parent) throws Exception {
        super(new BorderLayout(0, 6));
        setOpaque(false);

        JTabbedPane tabs = new JTabbedPane();
        tabs.setTabLayoutPolicy(JTabbedPane.SCROLL_TAB_LAYOUT);

        if (GD.TARGET == Target.MINECRAFT_CLIENT || GD.TARGET == Target.MINECRAFT_SERVER) {
            tabs.addTab("Plugins", new MinecraftPluginsPanel(tabs));
            tabs.addTab("Mods", new MinecraftModsPanel(tabs));
        } else if (GD.TARGET == Target.MINDUSTRY_SERVER || GD.TARGET == Target.MINDUSTRY_CLIENT) {
            tabs.addTab("Mods", new MindustryModsPanel(tabs));
        }

        configPanel = new AutoPlugConfigPanel(new File(System.getProperty("user.dir"), "autoplug"), null);
        tabs.addTab("AutoPlug Config", configPanel);
        tabs.addTab("Tools", new SettingsPanel(tabs));
        add(tabs, BorderLayout.CENTER);
    }

    @Override public void close() {
        if (configPanel != null) configPanel.close();
    }
}
