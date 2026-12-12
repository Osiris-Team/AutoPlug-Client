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

/** Compact client mods and tools panel using the unified dashboard theme. */
public class ClientPanel extends JPanel {
    public ClientPanel(Container parent) throws Exception {
        super(new BorderLayout(0, 6));
        setOpaque(false);

        JTabbedPane tabs = new JTabbedPane();
        tabs.setTabLayoutPolicy(JTabbedPane.SCROLL_TAB_LAYOUT);

        if (GD.TARGET == Target.MINECRAFT_CLIENT || GD.TARGET == Target.MINECRAFT_SERVER) {
            tabs.addTab("Mods", new MinecraftModsPanel(tabs));
        } else if (GD.TARGET == Target.MINDUSTRY_CLIENT || GD.TARGET == Target.MINDUSTRY_SERVER) {
            tabs.addTab("Mods", new MindustryModsPanel(tabs));
        }
        tabs.addTab("Settings", new SettingsPanel(tabs));
        add(tabs, BorderLayout.CENTER);
    }
}
