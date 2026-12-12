/*
 * Copyright (c) 2022-2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.ui;

import com.osiris.autoplug.client.configs.GeneralConfig;
import com.osiris.betterlayout.utils.UIDebugWindow;
import com.osiris.jlib.logger.AL;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.io.File;

/** Compact utility tools panel (theme selector, config directory, and UI debugger). */
public class SettingsPanel extends JPanel {
    public SettingsPanel(Container parent) {
        super(new BorderLayout(0, 8));
        setOpaque(false);
        setBorder(new EmptyBorder(8, 4, 8, 4));

        JPanel card = DashboardTheme.surface(DashboardTheme.verticalStack(), 12);
        JLabel title = new JLabel("Appearance & tools");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 14f));
        title.setBorder(new EmptyBorder(0, 0, 8, 0));
        card.add(title);

        JPanel row = DashboardTheme.transparent(new FlowLayout(FlowLayout.LEFT, 6, 4));
        JLabel themeLbl = new JLabel("Theme:");
        DashboardTheme.tint(themeLbl, false);
        row.add(themeLbl);

        JComboBox<String> themeCombo = new JComboBox<>(new String[]{"light", "dark", "darcula"});
        DashboardTheme.compact(themeCombo);
        themeCombo.setSelectedItem(DashboardTheme.dark() ? "dark" : "light");
        themeCombo.addActionListener(e -> applyTheme(String.valueOf(themeCombo.getSelectedItem())));
        row.add(themeCombo);

        JButton openCfg = new JButton("Open autoplug folder", DashboardTheme.icon("folder", 12));
        DashboardTheme.compact(openCfg);
        openCfg.addActionListener(e -> openAutoPlugFolder());
        row.add(openCfg);

        JButton btnOpenUIDebug = new JButton("Open UI-Debug", DashboardTheme.icon("settings", 12));
        DashboardTheme.compact(btnOpenUIDebug);
        btnOpenUIDebug.addActionListener(e -> {
            try {
                if (MainWindow.GET != null) new UIDebugWindow(MainWindow.GET);
            } catch (Exception ex) {
                AL.warn(ex);
            }
        });
        row.add(btnOpenUIDebug);

        card.add(row);
        add(card, BorderLayout.NORTH);
    }

    private static void applyTheme(String theme) {
        try {
            GeneralConfig cfg = new GeneralConfig(false);
            cfg.lockFile();
            try {
                cfg.autoplug_system_tray_theme.setValues(theme);
                cfg.save();
            } finally {
                cfg.unlockFile();
            }
            if (MainWindow.GET != null) MainWindow.GET.initTheme(cfg);
        } catch (Exception e) {
            AL.warn("Failed to switch theme to " + theme, e);
        }
    }

    private static void openAutoPlugFolder() {
        File dir = new File(System.getProperty("user.dir"), "autoplug");
        if (!dir.exists()) dir = new File(System.getProperty("user.dir"));
        try {
            if (Desktop.isDesktopSupported()) Desktop.getDesktop().open(dir);
        } catch (Exception e) {
            AL.warn(e);
        }
    }
}
