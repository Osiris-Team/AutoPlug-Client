package com.osiris.autoplug.client.ui;

import com.osiris.autoplug.client.ui.LauncherActions.WorldInfo;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * 1-click World Backup Snapshot & Restore manager for both Singleplayer and Online Worlds.
 * Always validates zip paths against zip-slip, skips lock files/symlinks, and creates an
 * automatic safety backup before restoring over an existing world.
 */
final class WorldSnapshotManager {
    static final class SnapshotInfo {
        final Path file;
        final String name;
        final long createdAtMs;
        final long sizeBytes;

        SnapshotInfo(Path file, String name, long createdAtMs, long sizeBytes) {
            this.file = file;
            this.name = name;
            this.createdAtMs = createdAtMs;
            this.sizeBytes = sizeBytes;
        }
    }

    private WorldSnapshotManager() {}

    static Path snapshotsDirectory(Path dataDir, String worldId, Path worldDir) {
        String safeId = (worldId == null ? "world" : worldId).replaceAll("[^A-Za-z0-9._-]", "_");
        if (safeId.isEmpty() || ".".equals(safeId) || "..".equals(safeId)) safeId = "world";
        Path base = dataDir != null
                ? dataDir.toAbsolutePath().normalize().resolve("snapshots")
                : worldDir.toAbsolutePath().normalize().getParent().resolve(".autoplug-snapshots");
        return base.resolve(safeId).normalize();
    }

    static Path resolveWorldContentRoot(Path worldDir, boolean local) {
        Path norm = worldDir.toAbsolutePath().normalize();
        if (!local && Files.isDirectory(norm.resolve("world"))) return norm.resolve("world");
        return norm;
    }

    static SnapshotInfo createSnapshot(Path dataDir, String worldId, Path worldDir, boolean local, String label) throws IOException {
        Path contentRoot = resolveWorldContentRoot(worldDir, local);
        if (!Files.isDirectory(contentRoot)) throw new IOException("World directory does not exist: " + contentRoot);
        Path snapDir = snapshotsDirectory(dataDir, worldId, worldDir);
        Files.createDirectories(snapDir);

        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date());
        String cleanLabel = label == null ? "" : label.trim().replaceAll("[^A-Za-z0-9_-]", "-");
        if (cleanLabel.length() > 28) cleanLabel = cleanLabel.substring(0, 28);
        String baseName = cleanLabel.isEmpty() ? "snapshot-" + stamp : "snapshot-" + stamp + "-" + cleanLabel;
        Path dest = snapDir.resolve(baseName + ".zip");
        int suffix = 1;
        while (Files.exists(dest)) dest = snapDir.resolve(baseName + "-" + (suffix++) + ".zip");

        Path tmp = Files.createTempFile(snapDir, ".snap-", ".tmp");
        try {
            try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(tmp))) {
                Files.walkFileTree(contentRoot, new SimpleFileVisitor<Path>() {
                    @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                        if (Files.isSymbolicLink(dir)) return FileVisitResult.SKIP_SUBTREE;
                        return FileVisitResult.CONTINUE;
                    }
                    @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                        if (Files.isSymbolicLink(file)) return FileVisitResult.CONTINUE;
                        String fname = file.getFileName().toString();
                        if ("session.lock".equals(fname) || ".profile.lock".equals(fname)) return FileVisitResult.CONTINUE;
                        String rel = contentRoot.relativize(file).toString().replace('\\', '/');
                        zos.putNextEntry(new ZipEntry(rel));
                        Files.copy(file, zos);
                        zos.closeEntry();
                        return FileVisitResult.CONTINUE;
                    }
                });
            }
            Files.move(tmp, dest, StandardCopyOption.REPLACE_EXISTING);
            long size = Files.size(dest);
            long mod = Files.getLastModifiedTime(dest).toMillis();
            return new SnapshotInfo(dest, dest.getFileName().toString(), mod, size);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    static List<SnapshotInfo> listSnapshots(Path dataDir, String worldId, Path worldDir) {
        Path snapDir = snapshotsDirectory(dataDir, worldId, worldDir);
        if (!Files.isDirectory(snapDir)) return Collections.emptyList();
        List<SnapshotInfo> result = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(snapDir, "*.zip")) {
            for (Path p : ds) {
                if (!Files.isRegularFile(p) || Files.isSymbolicLink(p)) continue;
                long mod = Files.getLastModifiedTime(p).toMillis();
                long size = Files.size(p);
                result.add(new SnapshotInfo(p, p.getFileName().toString(), mod, size));
            }
        } catch (IOException ignored) { }
        result.sort(Comparator.comparingLong((SnapshotInfo s) -> s.createdAtMs).reversed());
        return result;
    }

    /**
     * Restores a snapshot zip into the target world directory.
     * Validates every zip entry against path traversal first, creates an automatic
     * {@code pre-restore} safety snapshot of the current world, and then restores cleanly.
     */
    static SnapshotInfo restoreSnapshot(Path snapshotZip, Path dataDir, String worldId, Path worldDir, boolean local) throws IOException {
        if (snapshotZip == null || !Files.isRegularFile(snapshotZip))
            throw new IOException("Snapshot archive not found.");
        Path contentRoot = resolveWorldContentRoot(worldDir, local);

        // 1. Validate every entry before touching the live world directory
        try (ZipFile zip = new ZipFile(snapshotZip.toFile())) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            int count = 0;
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                String name = e.getName().replace('\\', '/');
                if (name.startsWith("/") || name.contains(".."))
                    throw new IOException("Snapshot contains an unsafe path: " + name);
                Path resolved = contentRoot.resolve(name).normalize();
                if (!resolved.startsWith(contentRoot))
                    throw new IOException("Snapshot entry escapes target world directory: " + name);
                count++;
            }
            if (count == 0) throw new IOException("Snapshot archive is empty.");
        }

        // 2. Safety backup before replacing
        SnapshotInfo safetyBackup = null;
        if (Files.isDirectory(contentRoot)) {
            safetyBackup = createSnapshot(dataDir, worldId, worldDir, local, "pre-restore");
            deleteContentsExceptLock(contentRoot);
        } else {
            Files.createDirectories(contentRoot);
        }

        // 3. Extract snapshot entries
        try (ZipFile zip = new ZipFile(snapshotZip.toFile())) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                String name = e.getName().replace('\\', '/');
                Path dest = contentRoot.resolve(name).normalize();
                if (!dest.startsWith(contentRoot)) continue;
                if (e.isDirectory()) {
                    Files.createDirectories(dest);
                } else {
                    Files.createDirectories(dest.getParent());
                    try (InputStream in = zip.getInputStream(e)) {
                        Files.copy(in, dest, StandardCopyOption.REPLACE_EXISTING);
                    }
                }
            }
        }
        return safetyBackup;
    }

    private static void deleteContentsExceptLock(Path dir) throws IOException {
        Files.walkFileTree(dir, new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                String fname = file.getFileName().toString();
                if (!"session.lock".equals(fname) && !".profile.lock".equals(fname)) {
                    Files.deleteIfExists(file);
                }
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult postVisitDirectory(Path d, IOException exc) throws IOException {
                if (!d.equals(dir)) {
                    try { Files.deleteIfExists(d); } catch (DirectoryNotEmptyException ignored) { }
                }
                return FileVisitResult.CONTINUE;
            }
        });
    }

    static void showSnapshotsDialog(Window owner, Path dataDir, WorldInfo world, Runnable onChanged) {
        if (world == null || world.directory == null || world.directory.isEmpty()) return;
        Path worldDir = Paths.get(world.directory);
        JDialog dialog = new JDialog(owner, "World Snapshots — " + world.name, Dialog.ModalityType.APPLICATION_MODAL);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);

        ExecutorService exec = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "AutoPlug-WorldSnapshots");
            t.setDaemon(true);
            return t;
        });

        DefaultTableModel model = new DefaultTableModel(new Object[]{"Snapshot", "Created", "Size"}, 0) {
            @Override public boolean isCellEditable(int row, int col) { return false; }
        };
        JTable table = new JTable(model);
        table.setRowHeight(24);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setShowHorizontalLines(true);
        table.setShowVerticalLines(false);

        JLabel status = new JLabel(world.running
                ? "World is running — snapshots can be created, stop the world before restoring."
                : "Create timestamped snapshots or restore an older state (an automatic safety backup is always kept).");
        status.putClientProperty("html.disable", Boolean.TRUE);
        status.setFont(status.getFont().deriveFont(11f));
        DashboardTheme.tint(status, false);

        List<SnapshotInfo> loaded = new ArrayList<>();
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");

        Runnable reload = () -> exec.submit(() -> {
            List<SnapshotInfo> snaps = listSnapshots(dataDir, world.id, worldDir);
            SwingUtilities.invokeLater(() -> {
                loaded.clear();
                loaded.addAll(snaps);
                model.setRowCount(0);
                for (SnapshotInfo s : snaps) {
                    model.addRow(new Object[]{s.name, fmt.format(new Date(s.createdAtMs)), DashboardPanel.readableSize(s.sizeBytes)});
                }
            });
        });

        JButton createBtn = DashboardTheme.primary(new JButton("Create snapshot", DashboardTheme.icon("backup", 12)));
        DashboardTheme.compact(createBtn);
        createBtn.addActionListener(e -> {
            String note = JOptionPane.showInputDialog(dialog, "Optional label for this snapshot (e.g. before-nether):", "Create Snapshot", JOptionPane.PLAIN_MESSAGE);
            if (note == null) return;
            status.setText("Creating snapshot…");
            createBtn.setEnabled(false);
            exec.submit(() -> {
                try {
                    SnapshotInfo snap = createSnapshot(dataDir, world.id, worldDir, world.local, note);
                    SwingUtilities.invokeLater(() -> {
                        createBtn.setEnabled(true);
                        status.setText("Created " + snap.name + " (" + DashboardPanel.readableSize(snap.sizeBytes) + ")");
                        reload.run();
                    });
                } catch (Exception ex) {
                    SwingUtilities.invokeLater(() -> {
                        createBtn.setEnabled(true);
                        status.setText("Snapshot failed: " + ex.getMessage());
                    });
                }
            });
        });

        JButton restoreBtn = new JButton("Restore selected", DashboardTheme.icon("refresh", 12));
        DashboardTheme.compact(restoreBtn);
        restoreBtn.setEnabled(!world.running);
        restoreBtn.addActionListener(e -> {
            int row = table.getSelectedRow();
            if (row < 0 || row >= loaded.size()) return;
            SnapshotInfo chosen = loaded.get(row);
            int ok = JOptionPane.showConfirmDialog(dialog,
                    "Restore '" + world.name + "' to snapshot '" + chosen.name + "'?\n"
                            + "A safety backup of the current world will be created automatically first.",
                    "Restore World Snapshot", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
            if (ok != JOptionPane.YES_OPTION) return;
            status.setText("Restoring snapshot…");
            restoreBtn.setEnabled(false);
            exec.submit(() -> {
                try {
                    SnapshotInfo safety = restoreSnapshot(chosen.file, dataDir, world.id, worldDir, world.local);
                    SwingUtilities.invokeLater(() -> {
                        restoreBtn.setEnabled(!world.running);
                        status.setText("Restored " + chosen.name + (safety != null ? " (safety backup: " + safety.name + ")" : ""));
                        reload.run();
                        if (onChanged != null) onChanged.run();
                    });
                } catch (Exception ex) {
                    SwingUtilities.invokeLater(() -> {
                        restoreBtn.setEnabled(!world.running);
                        status.setText("Restore failed: " + ex.getMessage());
                    });
                }
            });
        });

        JButton deleteBtn = new JButton("Delete", DashboardTheme.icon("delete", 12));
        DashboardTheme.compact(deleteBtn);
        deleteBtn.addActionListener(e -> {
            int row = table.getSelectedRow();
            if (row < 0 || row >= loaded.size()) return;
            SnapshotInfo chosen = loaded.get(row);
            if (JOptionPane.showConfirmDialog(dialog, "Delete snapshot '" + chosen.name + "'?", "Delete Snapshot",
                    JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE) == JOptionPane.YES_OPTION) {
                try {
                    Files.deleteIfExists(chosen.file);
                    reload.run();
                } catch (IOException ex) {
                    status.setText("Delete failed: " + ex.getMessage());
                }
            }
        });

        JButton folderBtn = new JButton("Folder", DashboardTheme.icon("folder", 12));
        DashboardTheme.compact(folderBtn);
        folderBtn.addActionListener(e -> {
            Path dir = snapshotsDirectory(dataDir, world.id, worldDir);
            try {
                Files.createDirectories(dir);
                if (!GraphicsEnvironment.isHeadless() && Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN))
                    Desktop.getDesktop().open(dir.toFile());
            } catch (Exception ignored) { }
        });

        JButton closeBtn = new JButton("Close");
        DashboardTheme.compact(closeBtn);
        closeBtn.addActionListener(e -> dialog.dispose());

        JPanel top = DashboardTheme.transparent(new BorderLayout(8, 0));
        top.add(status, BorderLayout.CENTER);
        JPanel topActs = DashboardTheme.transparent(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        topActs.add(createBtn);
        topActs.add(restoreBtn);
        topActs.add(deleteBtn);
        topActs.add(folderBtn);
        top.add(topActs, BorderLayout.EAST);

        JScrollPane sp = new JScrollPane(table);
        sp.setBorder(BorderFactory.createLineBorder(DashboardTheme.borderColor(), 1, true));

        JPanel bottom = DashboardTheme.transparent(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        bottom.add(closeBtn);

        JPanel root = DashboardTheme.surface(new BorderLayout(0, 8), 12);
        root.setPreferredSize(new Dimension(640, 360));
        root.add(top, BorderLayout.NORTH);
        root.add(sp, BorderLayout.CENTER);
        root.add(bottom, BorderLayout.SOUTH);

        dialog.setContentPane(root);
        dialog.pack();
        dialog.setLocationRelativeTo(owner);
        dialog.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override public void windowClosed(java.awt.event.WindowEvent e) { exec.shutdownNow(); }
        });
        reload.run();
        dialog.setVisible(true);
    }
}
