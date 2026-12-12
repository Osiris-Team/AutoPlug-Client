/*
 * Copyright (c) 2022-2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.ui;

import com.osiris.dyml.Yaml;
import com.osiris.dyml.YamlSection;
import com.osiris.dyml.exceptions.DuplicateKeyException;
import com.osiris.dyml.exceptions.IllegalListException;
import com.osiris.dyml.exceptions.YamlReaderException;
import com.osiris.jlib.logger.AL;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.TableRowSorter;
import java.awt.*;
import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Minimal searchable Minecraft plugins manager with direct install & update check actions. */
public class MinecraftPluginsPanel extends JPanel {
    public final JButton btnRefreshData = new JButton("Refresh", DashboardTheme.icon("refresh", 12));
    public final JTable table;
    private final DefaultTableModel model;
    private final TableRowSorter<DefaultTableModel> sorter;
    private final JTextField filterField = new JTextField(15);
    private final JLabel summaryLabel = new JLabel("No plugins indexed yet.");
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "AutoPlug-PluginsUI");
        t.setDaemon(true);
        return t;
    });

    public MinecraftPluginsPanel(Container parent) throws Exception {
        super(new BorderLayout(0, 6));
        setOpaque(false);
        setBorder(new EmptyBorder(4, 0, 0, 0));

        model = new DefaultTableModel(new String[]{"Name", "Version", "Latest", "Author", "Status"}, 0) {
            @Override public boolean isCellEditable(int row, int column) { return false; }
        };
        table = new JTable(model);
        table.setRowHeight(28);
        table.setFillsViewportHeight(true);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.getTableHeader().setReorderingAllowed(false);
        sorter = new TableRowSorter<>(model);
        table.setRowSorter(sorter);
        DefaultTableCellRenderer safe = new DefaultTableCellRenderer();
        safe.putClientProperty("html.disable", Boolean.TRUE);
        table.setDefaultRenderer(Object.class, safe);

        JPanel topBar = DashboardTheme.chromeBar(new BorderLayout(6, 0));
        JPanel left = DashboardTheme.transparent(new FlowLayout(FlowLayout.LEFT, 4, 0));
        DashboardTheme.compact(filterField);
        filterField.setPreferredSize(new Dimension(160, 24));
        filterField.putClientProperty("JTextField.placeholderText", "Filter plugins…");
        filterField.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            public void insertUpdate(javax.swing.event.DocumentEvent e) { applyFilter(); }
            public void removeUpdate(javax.swing.event.DocumentEvent e) { applyFilter(); }
            public void changedUpdate(javax.swing.event.DocumentEvent e) { applyFilter(); }
        });
        left.add(filterField);
        topBar.add(left, BorderLayout.CENTER);

        JPanel right = DashboardTheme.transparent(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        JButton installBtn = DashboardTheme.primary(compactBtn("Install plugin", "import", this::promptInstallPlugin));
        right.add(installBtn);
        right.add(compactBtn("Check updates", "check", () -> runCommandAsync(".check plugins")));
        right.add(compactBtn("Open folder", "folder", this::openPluginsFolder));
        DashboardTheme.compact(btnRefreshData);
        btnRefreshData.addActionListener(e -> {
            try { updateData(); } catch (Exception ex) { AL.warn(ex); }
        });
        right.add(btnRefreshData);
        topBar.add(right, BorderLayout.EAST);
        add(topBar, BorderLayout.NORTH);

        JScrollPane scroll = DashboardTheme.scroll(table);
        scroll.setBorder(BorderFactory.createLineBorder(DashboardTheme.borderColor(), 1, true));
        add(scroll, BorderLayout.CENTER);

        summaryLabel.putClientProperty("html.disable", Boolean.TRUE);
        summaryLabel.setFont(summaryLabel.getFont().deriveFont(10.5f));
        DashboardTheme.tint(summaryLabel, false);
        add(summaryLabel, BorderLayout.SOUTH);

        updateData();
    }

    public void updateData() throws YamlReaderException, IOException, DuplicateKeyException, IllegalListException {
        File yamlFile = new File(System.getProperty("user.dir") + "/autoplug/plugins.yml");
        java.util.List<Object[]> rows = new java.util.ArrayList<>();
        if (yamlFile.exists()) {
            Yaml plConfig = new Yaml(yamlFile);
            plConfig.load();
            YamlSection root = plConfig.get("plugins");
            if (root != null) {
                List<YamlSection> sections = root.getChildSections();
                for (YamlSection sec : sections) {
                    String name = sec.getLastKey();
                    if ("general".equalsIgnoreCase(name)) continue;
                    String version = safeStr(plConfig.get("plugins", name, "version"));
                    String latest = safeStr(plConfig.get("plugins", name, "latest-version"));
                    String author = safeStr(plConfig.get("plugins", name, "author"));
                    String status = (latest.isEmpty() || latest.equals("-") || latest.equals(version)) ? "Up to date" : "Update: " + latest;
                    rows.add(new Object[]{name, version, latest.isEmpty() ? "—" : latest, author.isEmpty() ? "—" : author, status});
                }
            }
        }
        Runnable apply = () -> {
            model.setRowCount(0);
            for (Object[] r : rows) model.addRow(r);
            summaryLabel.setText(rows.isEmpty() ? "No plugins recorded in autoplug/plugins.yml yet. Run Check updates or Install plugin."
                    : rows.size() + " plugin" + (rows.size() == 1 ? "" : "s") + " tracked");
        };
        if (SwingUtilities.isEventDispatchThread()) apply.run(); else SwingUtilities.invokeLater(apply);
    }

    private void promptInstallPlugin() {
        String[] sources = {"Spigot ID", "Modrinth ID / Slug", "Bukkit ID", "GitHub (owner/repo)", "Search by name"};
        JComboBox<String> source = new JComboBox<>(sources);
        JTextField query = new JTextField();
        JPanel form = new JPanel(new GridLayout(0, 1, 0, 4));
        form.add(new JLabel("Source:"));
        form.add(source);
        form.add(new JLabel("Plugin ID, repo, or name:"));
        form.add(query);
        if (JOptionPane.showConfirmDialog(this, form, "Install plugin via AutoPlug", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return;
        String value = query.getText().trim();
        if (value.isEmpty()) return;
        String cmd;
        switch (source.getSelectedIndex()) {
            case 0: cmd = ".install plugin spigot " + value; break;
            case 1: cmd = ".install plugin modrinth " + value; break;
            case 2: cmd = ".install plugin bukkit " + value; break;
            case 3: cmd = ".install plugin github " + value; break;
            default: cmd = ".install plugin " + value; break;
        }
        runCommandAsync(cmd);
    }

    private void runCommandAsync(String command) {
        summaryLabel.setText("Running " + command + "…");
        worker.submit(() -> {
            try {
                ServerConsolePanel.executeCommand(command);
                updateData();
                SwingUtilities.invokeLater(() -> summaryLabel.setText("Completed: " + command));
            } catch (Exception e) {
                AL.warn(e);
                SwingUtilities.invokeLater(() -> summaryLabel.setText("Failed: " + e.getMessage()));
            }
        });
    }

    private void openPluginsFolder() {
        File dir = new File(System.getProperty("user.dir"), "plugins");
        if (!dir.exists()) dir = new File(System.getProperty("user.dir"));
        File target = dir;
        worker.submit(() -> {
            try { if (Desktop.isDesktopSupported()) Desktop.getDesktop().open(target); }
            catch (Exception e) { AL.warn(e); }
        });
    }

    private void applyFilter() {
        String text = filterField.getText().trim().toLowerCase(Locale.ROOT);
        if (text.isEmpty()) sorter.setRowFilter(null);
        else sorter.setRowFilter(RowFilter.regexFilter("(?i)" + java.util.regex.Pattern.quote(text)));
    }

    private static String safeStr(YamlSection sec) {
        if (sec == null) return "";
        String v = sec.asString();
        return v == null ? "" : v;
    }

    private static JButton compactBtn(String text, String icon, Runnable action) {
        JButton b = new JButton(text, DashboardTheme.icon(icon, 12));
        DashboardTheme.compact(b);
        b.addActionListener(e -> action.run());
        return b;
    }
}
