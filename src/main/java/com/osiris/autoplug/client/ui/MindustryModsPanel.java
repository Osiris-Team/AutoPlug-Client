/*
 * Copyright (c) 2022-2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.ui;

import com.osiris.jlib.logger.AL;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.TableRowSorter;
import java.awt.*;
import java.io.File;
import java.util.Locale;

/** Minimal searchable Mindustry mods view reading local config/mods entries. */
public class MindustryModsPanel extends JPanel {
    private final DefaultTableModel model;
    private final TableRowSorter<DefaultTableModel> sorter;
    private final JTextField filterField = new JTextField(15);
    private final JLabel summaryLabel = new JLabel("No Mindustry mods found.");

    public MindustryModsPanel(Container parent) {
        super(new BorderLayout(0, 6));
        setOpaque(false);
        setBorder(new EmptyBorder(4, 0, 0, 0));

        model = new DefaultTableModel(new String[]{"Mod file / folder", "Type", "Size"}, 0) {
            @Override public boolean isCellEditable(int row, int column) { return false; }
        };
        JTable table = new JTable(model);
        table.setRowHeight(28);
        table.setFillsViewportHeight(true);
        table.getTableHeader().setReorderingAllowed(false);
        sorter = new TableRowSorter<>(model);
        table.setRowSorter(sorter);
        DefaultTableCellRenderer safe = new DefaultTableCellRenderer();
        safe.putClientProperty("html.disable", Boolean.TRUE);
        table.setDefaultRenderer(Object.class, safe);

        JPanel topBar = DashboardTheme.chromeBar(new BorderLayout(6, 0));
        DashboardTheme.compact(filterField);
        filterField.setPreferredSize(new Dimension(160, 24));
        filterField.putClientProperty("JTextField.placeholderText", "Filter Mindustry mods…");
        filterField.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            public void insertUpdate(javax.swing.event.DocumentEvent e) { applyFilter(); }
            public void removeUpdate(javax.swing.event.DocumentEvent e) { applyFilter(); }
            public void changedUpdate(javax.swing.event.DocumentEvent e) { applyFilter(); }
        });
        topBar.add(filterField, BorderLayout.WEST);

        JPanel right = DashboardTheme.transparent(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        JButton openBtn = new JButton("Open folder", DashboardTheme.icon("folder", 12));
        DashboardTheme.compact(openBtn);
        openBtn.addActionListener(e -> openModsFolder());
        JButton refreshBtn = new JButton("Refresh", DashboardTheme.icon("refresh", 12));
        DashboardTheme.compact(refreshBtn);
        refreshBtn.addActionListener(e -> refreshData());
        right.add(openBtn);
        right.add(refreshBtn);
        topBar.add(right, BorderLayout.EAST);
        add(topBar, BorderLayout.NORTH);

        JScrollPane scroll = DashboardTheme.scroll(table);
        scroll.setBorder(BorderFactory.createLineBorder(DashboardTheme.borderColor(), 1, true));
        add(scroll, BorderLayout.CENTER);

        summaryLabel.putClientProperty("html.disable", Boolean.TRUE);
        summaryLabel.setFont(summaryLabel.getFont().deriveFont(10.5f));
        DashboardTheme.tint(summaryLabel, false);
        add(summaryLabel, BorderLayout.SOUTH);

        refreshData();
    }

    public void refreshData() {
        model.setRowCount(0);
        File dir = new File(System.getProperty("user.dir"), "config/mods");
        File[] files = dir.isDirectory() ? dir.listFiles() : null;
        int count = 0;
        if (files != null) {
            for (File f : files) {
                model.addRow(new Object[]{f.getName(), f.isDirectory() ? "Folder" : "Archive",
                        f.isDirectory() ? "—" : DashboardPanel.readableSize(f.length())});
                count++;
            }
        }
        summaryLabel.setText(count == 0 ? "No Mindustry mods in config/mods yet." : count + " Mindustry mod" + (count == 1 ? "" : "s"));
    }

    private void openModsFolder() {
        File dir = new File(System.getProperty("user.dir"), "config/mods");
        if (!dir.exists()) dir = new File(System.getProperty("user.dir"));
        try { if (Desktop.isDesktopSupported()) Desktop.getDesktop().open(dir); }
        catch (Exception e) { AL.warn(e); }
    }

    private void applyFilter() {
        String text = filterField.getText().trim().toLowerCase(Locale.ROOT);
        if (text.isEmpty()) sorter.setRowFilter(null);
        else sorter.setRowFilter(RowFilter.regexFilter("(?i)" + java.util.regex.Pattern.quote(text)));
    }
}
