package com.osiris.autoplug.client.ui;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/** Thin modal wrapper around {@link PackContentPanel} used for standalone world datapack management. */
final class PackContentDialog extends JDialog implements AutoCloseable {
    private final PackContentPanel panel;

    PackContentDialog(Window owner, String title, Path targetRoot, String gameVersion, String loader, boolean worldOnly, PackContentPanel.Category initialBrowse) {
        super(owner, title, ModalityType.APPLICATION_MODAL);
        this.panel = new PackContentPanel(worldOnly, null);
        this.panel.setTarget(targetRoot, gameVersion, loader, Collections.emptyList());

        JPanel root = new JPanel(new BorderLayout(0, 6));
        root.setBorder(new EmptyBorder(8, 10, 8, 10));
        root.setBackground(DashboardTheme.canvasColor());

        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("Installed", panel.installedView());
        tabs.addTab("Browse & Install (Modrinth)", panel.browseView());
        root.add(tabs, BorderLayout.CENTER);

        JPanel footer = DashboardTheme.transparent(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        JButton closeBtn = new JButton("Close", DashboardTheme.icon("close", 12));
        DashboardTheme.compact(closeBtn);
        closeBtn.addActionListener(e -> dispose());
        footer.add(closeBtn);
        root.add(footer, BorderLayout.SOUTH);

        setContentPane(root);
        setPreferredSize(new Dimension(760, 470));
        pack();
        setLocationRelativeTo(owner);
        addWindowListener(new java.awt.event.WindowAdapter() {
            @Override public void windowClosed(java.awt.event.WindowEvent e) { close(); }
        });
    }

    static List<PackContentPanel.InstalledItem> scanInstalled(Path root, boolean worldOnly, String filter) {
        return PackContentPanel.scanInstalled(root, worldOnly, filter);
    }
    static Path toggleDisabled(Path path) throws IOException { return PackContentPanel.toggleDisabled(path); }
    static int installMrpack(Path mrpack, Path profileDir) throws IOException { return PackContentPanel.installMrpack(mrpack, profileDir); }
    static Path safeResolve(Path root, String relative) throws IOException { return PackContentPanel.safeResolve(root, relative); }
    static int mixPacksFromProfile(Path src, Path dst, Set<PackContentPanel.Category> cats) throws IOException {
        return PackContentPanel.mixPacksFromProfile(src, dst, cats);
    }

    @Override public void close() { panel.close(); }
}
