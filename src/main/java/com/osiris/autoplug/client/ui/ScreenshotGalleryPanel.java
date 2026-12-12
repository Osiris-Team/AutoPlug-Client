package com.osiris.autoplug.client.ui;

import javax.imageio.ImageIO;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * In-app Screenshot Gallery for a Minecraft profile ({@code <profileDir>/screenshots}).
 * Scans and decodes thumbnails strictly off-EDT, supports click-to-preview lightbox,
 * copy image to clipboard, open folder, and delete.
 */
final class ScreenshotGalleryPanel implements AutoCloseable {
    static final class ScreenshotItem {
        final Path file;
        final String name;
        final long modifiedMs;
        final BufferedImage thumbnail;

        ScreenshotItem(Path file, String name, long modifiedMs, BufferedImage thumbnail) {
            this.file = file;
            this.name = name;
            this.modifiedMs = modifiedMs;
            this.thumbnail = thumbnail;
        }
    }

    private static final int THUMB_W = 136;
    private static final int THUMB_H = 80;
    private static final int MAX_THUMBS = 120;

    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "AutoPlug-Screenshots");
        t.setDaemon(true);
        return t;
    });
    private volatile boolean closed;
    private Path profileDir;
    private List<ScreenshotItem> items = Collections.emptyList();

    private final JPanel root;
    private final JPanel grid = new JPanel(new DashboardPanel.WrapLayout(FlowLayout.LEFT, 8, 8));
    private final JScrollPane scroll;
    private final JLabel statusLabel = new JLabel("Select a profile to browse its screenshots.");

    ScreenshotGalleryPanel() {
        root = DashboardTheme.transparent(new BorderLayout(0, 6));
        root.setName("profile-screenshots-panel");

        JPanel bar = DashboardTheme.transparent(new BorderLayout(6, 0));
        statusLabel.setName("screenshots-status");
        statusLabel.putClientProperty("html.disable", Boolean.TRUE);
        statusLabel.setFont(statusLabel.getFont().deriveFont(11f));
        DashboardTheme.tint(statusLabel, false);
        bar.add(statusLabel, BorderLayout.CENTER);

        JPanel actions = DashboardTheme.transparent(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        JButton refreshBtn = new JButton("Refresh", DashboardTheme.icon("refresh", 12));
        DashboardTheme.compact(refreshBtn);
        refreshBtn.addActionListener(e -> reload());
        JButton folderBtn = new JButton("Folder", DashboardTheme.icon("folder", 12));
        DashboardTheme.compact(folderBtn);
        folderBtn.addActionListener(e -> openScreenshotsFolder());
        actions.add(refreshBtn);
        actions.add(folderBtn);
        bar.add(actions, BorderLayout.EAST);
        root.add(bar, BorderLayout.NORTH);

        grid.setOpaque(true);
        grid.setBackground(DashboardTheme.surfaceColor());
        scroll = new JScrollPane(grid);
        scroll.setBorder(BorderFactory.createLineBorder(DashboardTheme.borderColor(), 1, true));
        scroll.getViewport().setBackground(DashboardTheme.surfaceColor());
        scroll.getVerticalScrollBar().setUnitIncrement(18);
        root.add(scroll, BorderLayout.CENTER);
    }

    JPanel view() { return root; }

    void updateThemeColors() {
        grid.setBackground(DashboardTheme.surfaceColor());
        scroll.getViewport().setBackground(DashboardTheme.surfaceColor());
        scroll.setBorder(BorderFactory.createLineBorder(DashboardTheme.borderColor(), 1, true));
        DashboardTheme.refreshColors(root);
    }

    void setProfileDirectory(Path dir) {
        this.profileDir = dir == null ? null : dir.toAbsolutePath().normalize();
        reload();
    }

    void reload() {
        if (closed) return;
        Path dir = profileDir;
        if (dir == null) {
            items = Collections.emptyList();
            renderGrid();
            statusLabel.setText("Select a profile to browse its screenshots.");
            return;
        }
        statusLabel.setText("Loading screenshots…");
        worker.submit(() -> {
            List<ScreenshotItem> loaded = scanScreenshots(dir);
            if (closed) return;
            SwingUtilities.invokeLater(() -> {
                if (closed || !Objects.equals(profileDir, dir)) return;
                items = loaded;
                renderGrid();
            });
        });
    }

    static List<ScreenshotItem> scanScreenshots(Path profileDir) {
        if (profileDir == null) return Collections.emptyList();
        Path shotsDir = profileDir.resolve("screenshots");
        if (!Files.isDirectory(shotsDir)) return Collections.emptyList();
        List<Path> files = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(shotsDir)) {
            for (Path p : ds) {
                if (!Files.isRegularFile(p) || Files.isSymbolicLink(p)) continue;
                String lower = p.getFileName().toString().toLowerCase(Locale.ROOT);
                if (lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg")) {
                    files.add(p);
                }
            }
        } catch (IOException ignored) {
            return Collections.emptyList();
        }
        files.sort((a, b) -> {
            try {
                return Long.compare(Files.getLastModifiedTime(b).toMillis(), Files.getLastModifiedTime(a).toMillis());
            } catch (IOException e) {
                return b.getFileName().toString().compareToIgnoreCase(a.getFileName().toString());
            }
        });
        List<ScreenshotItem> result = new ArrayList<>();
        int limit = Math.min(files.size(), MAX_THUMBS);
        for (int i = 0; i < limit; i++) {
            Path f = files.get(i);
            long mod = 0L;
            try { mod = Files.getLastModifiedTime(f).toMillis(); } catch (IOException ignored) { }
            BufferedImage thumb = readThumbnail(f, THUMB_W, THUMB_H);
            if (thumb != null) {
                result.add(new ScreenshotItem(f, f.getFileName().toString(), mod, thumb));
            }
        }
        return result;
    }

    private static BufferedImage readThumbnail(Path file, int w, int h) {
        try {
            BufferedImage src = ImageIO.read(file.toFile());
            if (src == null || src.getWidth() <= 0 || src.getHeight() <= 0) return null;
            BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = out.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setClip(new RoundRectangle2D.Float(0, 0, w, h, 8f, 8f));
            double scale = Math.max((double) w / src.getWidth(), (double) h / src.getHeight());
            int dw = (int) Math.round(src.getWidth() * scale);
            int dh = (int) Math.round(src.getHeight() * scale);
            g.drawImage(src, (w - dw) / 2, (h - dh) / 2, dw, dh, null);
            g.dispose();
            return out;
        } catch (Exception ignored) {
            return null;
        }
    }

    private void renderGrid() {
        grid.removeAll();
        if (items.isEmpty()) {
            statusLabel.setText("No screenshots yet — press F2 in Minecraft to capture moments here.");
            JLabel empty = new JLabel("No screenshots in this profile yet.");
            empty.putClientProperty("html.disable", Boolean.TRUE);
            empty.setBorder(new EmptyBorder(18, 12, 18, 12));
            DashboardTheme.tint(empty, false);
            grid.add(empty);
        } else {
            statusLabel.setText(items.size() + " screenshot" + (items.size() == 1 ? "" : "s") + " · Click any shot to view or copy");
            SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm");
            for (int i = 0; i < items.size(); i++) {
                final int index = i;
                ScreenshotItem item = items.get(i);
                JPanel tile = new JPanel(new BorderLayout(0, 3));
                tile.setOpaque(true);
                tile.setBackground(DashboardTheme.subtleSurfaceColor());
                tile.setBorder(BorderFactory.createCompoundBorder(
                        BorderFactory.createLineBorder(DashboardTheme.borderColor(), 1, true),
                        new EmptyBorder(4, 4, 4, 4)));
                tile.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                tile.setToolTipText(item.name + (item.modifiedMs > 0 ? " (" + fmt.format(new Date(item.modifiedMs)) + ")" : ""));

                JLabel pic = new JLabel(new ImageIcon(item.thumbnail));
                tile.add(pic, BorderLayout.CENTER);

                String caption = item.name.length() > 18 ? item.name.substring(0, 15) + "…" : item.name;
                JLabel lbl = new JLabel(caption, SwingConstants.CENTER);
                lbl.putClientProperty("html.disable", Boolean.TRUE);
                lbl.setFont(lbl.getFont().deriveFont(10f));
                DashboardTheme.tint(lbl, false);
                tile.add(lbl, BorderLayout.SOUTH);

                tile.addMouseListener(new MouseAdapter() {
                    @Override public void mouseClicked(MouseEvent e) { openLightbox(index); }
                });
                grid.add(tile);
            }
        }
        grid.revalidate();
        grid.repaint();
    }

    private void openLightbox(int startIndex) {
        if (items.isEmpty() || startIndex < 0 || startIndex >= items.size()) return;
        Window owner = SwingUtilities.getWindowAncestor(root);
        JDialog dialog = new JDialog(owner, "Screenshot Viewer", Dialog.ModalityType.APPLICATION_MODAL);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);

        int[] current = new int[]{startIndex};
        JLabel imageLbl = new JLabel("", SwingConstants.CENTER);
        JLabel captionLbl = new JLabel("", SwingConstants.LEFT);
        captionLbl.putClientProperty("html.disable", Boolean.TRUE);
        captionLbl.setFont(captionLbl.getFont().deriveFont(Font.BOLD, 12f));
        BufferedImage[] fullImage = new BufferedImage[1];

        Runnable showCurrent = () -> {
            ScreenshotItem it = items.get(current[0]);
            captionLbl.setText(it.name + "  (" + (current[0] + 1) + "/" + items.size() + ")");
            imageLbl.setIcon(null);
            imageLbl.setText("Loading…");
            worker.submit(() -> {
                BufferedImage img = null;
                try { img = ImageIO.read(it.file.toFile()); } catch (Exception ignored) { }
                BufferedImage loaded = img;
                SwingUtilities.invokeLater(() -> {
                    fullImage[0] = loaded;
                    if (loaded == null) {
                        imageLbl.setText("Could not load image.");
                        return;
                    }
                    int maxW = 760, maxH = 460;
                    double scale = Math.min(1.0, Math.min((double) maxW / loaded.getWidth(), (double) maxH / loaded.getHeight()));
                    int sw = Math.max(1, (int) Math.round(loaded.getWidth() * scale));
                    int sh = Math.max(1, (int) Math.round(loaded.getHeight() * scale));
                    Image scaled = loaded.getScaledInstance(sw, sh, Image.SCALE_SMOOTH);
                    imageLbl.setText("");
                    imageLbl.setIcon(new ImageIcon(scaled));
                });
            });
        };

        JPanel content = DashboardTheme.surface(new BorderLayout(0, 8), 12);
        content.setPreferredSize(new Dimension(800, 540));
        content.add(captionLbl, BorderLayout.NORTH);
        JScrollPane sp = new JScrollPane(imageLbl);
        sp.setBorder(BorderFactory.createLineBorder(DashboardTheme.borderColor(), 1, true));
        content.add(sp, BorderLayout.CENTER);

        JPanel controls = DashboardTheme.transparent(new BorderLayout(6, 0));
        JPanel nav = DashboardTheme.transparent(new FlowLayout(FlowLayout.LEFT, 4, 0));
        JButton prevBtn = new JButton("◀ Prev");
        DashboardTheme.compact(prevBtn);
        prevBtn.addActionListener(e -> {
            if (current[0] > 0) { current[0]--; showCurrent.run(); }
        });
        JButton nextBtn = new JButton("Next ▶");
        DashboardTheme.compact(nextBtn);
        nextBtn.addActionListener(e -> {
            if (current[0] + 1 < items.size()) { current[0]++; showCurrent.run(); }
        });
        nav.add(prevBtn);
        nav.add(nextBtn);
        controls.add(nav, BorderLayout.WEST);

        JPanel acts = DashboardTheme.transparent(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        JButton copyBtn = DashboardTheme.primary(new JButton("Copy image", DashboardTheme.icon("copy", 12)));
        DashboardTheme.compact(copyBtn);
        copyBtn.addActionListener(e -> {
            if (fullImage[0] != null) {
                copyImageToClipboard(fullImage[0]);
                copyBtn.setText("Copied ✓");
            }
        });
        JButton delBtn = new JButton("Delete", DashboardTheme.icon("delete", 12));
        DashboardTheme.compact(delBtn);
        delBtn.addActionListener(e -> {
            ScreenshotItem it = items.get(current[0]);
            if (JOptionPane.showConfirmDialog(dialog, "Delete screenshot '" + it.name + "'?", "Delete Screenshot",
                    JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE) == JOptionPane.YES_OPTION) {
                try {
                    Files.deleteIfExists(it.file);
                    dialog.dispose();
                    reload();
                } catch (IOException ex) {
                    JOptionPane.showMessageDialog(dialog, "Could not delete screenshot: " + ex.getMessage(), "Error", JOptionPane.ERROR_MESSAGE);
                }
            }
        });
        JButton closeBtn = new JButton("Close");
        DashboardTheme.compact(closeBtn);
        closeBtn.addActionListener(e -> dialog.dispose());
        acts.add(copyBtn);
        acts.add(delBtn);
        acts.add(closeBtn);
        controls.add(acts, BorderLayout.EAST);
        content.add(controls, BorderLayout.SOUTH);

        dialog.setContentPane(content);
        dialog.pack();
        dialog.setLocationRelativeTo(owner);
        showCurrent.run();
        dialog.setVisible(true);
    }

    private void openScreenshotsFolder() {
        if (profileDir == null) return;
        Path dir = profileDir.resolve("screenshots");
        try {
            Files.createDirectories(dir);
            if (!GraphicsEnvironment.isHeadless() && Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                Desktop.getDesktop().open(dir.toFile());
            }
        } catch (Exception ignored) { }
    }

    private static void copyImageToClipboard(BufferedImage image) {
        try {
            if (GraphicsEnvironment.isHeadless()) return;
            Transferable transferable = new Transferable() {
                @Override public DataFlavor[] getTransferDataFlavors() { return new DataFlavor[]{DataFlavor.imageFlavor}; }
                @Override public boolean isDataFlavorSupported(DataFlavor flavor) { return DataFlavor.imageFlavor.equals(flavor); }
                @Override public Object getTransferData(DataFlavor flavor) throws UnsupportedFlavorException {
                    if (!DataFlavor.imageFlavor.equals(flavor)) throw new UnsupportedFlavorException(flavor);
                    return image;
                }
            };
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(transferable, null);
        } catch (Exception ignored) { }
    }

    @Override public void close() {
        closed = true;
        worker.shutdownNow();
    }
}
