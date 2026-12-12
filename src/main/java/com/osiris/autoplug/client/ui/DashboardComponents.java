package com.osiris.autoplug.client.ui;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.RoundRectangle2D;
import java.util.function.Consumer;

/** Shared minimal icon-first grid, tile artwork, and hover-overlay primitives used across all views. */
final class DashboardComponents {
    static final String SECTION_HEADER = "AutoPlug.sectionHeader";

    private DashboardComponents() {}

    /**
     * Unified responsive container supporting dense fixed-square icon grids and full-width compact list rows,
     * plus optional full-width micro section headers (e.g. Offline servers or Profile role groups).
     */
    static final class ResponsiveGrid extends JPanel implements Scrollable {
        private final int tileSize;
        private final int listRowHeight;
        private final int gridGap;
        private final int listGap;
        private boolean listView;
        private int lastColumns = -1;

        ResponsiveGrid(int tileSize, int listRowHeight) {
            super(null);
            this.tileSize = tileSize;
            this.listRowHeight = listRowHeight;
            this.gridGap = 10;
            this.listGap = 4;
            setOpaque(false);
        }

        boolean isListView() { return listView; }

        void setListView(boolean list) {
            if (this.listView == list) return;
            this.listView = list;
            revalidate();
            repaint();
        }

        int columns() {
            if (listView) return 1;
            int width = availableWidth();
            return Math.max(1, (width + gridGap) / (tileSize + gridGap));
        }

        private int availableWidth() {
            int width = getWidth();
            if (width <= 0 && getParent() != null) width = getParent().getWidth();
            return Math.max(tileSize, width);
        }

        @Override public void doLayout() {
            int width = availableWidth();
            int cols = columns();
            int gap = listView ? listGap : gridGap;
            int y = 0;
            int col = 0;
            int itemW = listView ? width : tileSize;
            int itemH = listView ? listRowHeight : tileSize;
            for (Component c : getComponents()) {
                if (!c.isVisible()) continue;
                boolean header = c instanceof JComponent && Boolean.TRUE.equals(((JComponent) c).getClientProperty(SECTION_HEADER));
                if (header) {
                    if (col > 0) { y += itemH + gap; col = 0; }
                    int hh = Math.max(20, c.getPreferredSize().height);
                    if (y > 0) y += 4;
                    c.setBounds(0, y, width, hh);
                    y += hh + 4;
                } else {
                    if (listView) {
                        c.setBounds(0, y, itemW, itemH);
                        y += itemH + gap;
                    } else {
                        c.setBounds(col * (itemW + gap), y, itemW, itemH);
                        col++;
                        if (col >= cols) { col = 0; y += itemH + gap; }
                    }
                }
            }
            if (lastColumns != cols) {
                lastColumns = cols;
                revalidate();
            }
        }

        @Override public Dimension getPreferredSize() {
            int width = availableWidth();
            int cols = columns();
            int gap = listView ? listGap : gridGap;
            int y = 0;
            int col = 0;
            int itemH = listView ? listRowHeight : tileSize;
            boolean any = false;
            for (Component c : getComponents()) {
                if (!c.isVisible()) continue;
                any = true;
                boolean header = c instanceof JComponent && Boolean.TRUE.equals(((JComponent) c).getClientProperty(SECTION_HEADER));
                if (header) {
                    if (col > 0) { y += itemH + gap; col = 0; }
                    if (y > 0) y += 4;
                    y += Math.max(20, c.getPreferredSize().height) + 4;
                } else {
                    if (listView) {
                        y += itemH + gap;
                    } else {
                        col++;
                        if (col >= cols) { col = 0; y += itemH + gap; }
                    }
                }
            }
            if (!listView && col > 0) y += itemH + gap;
            return new Dimension(Math.max(tileSize, width), any ? Math.max(0, y - gap) : 0);
        }

        @Override public Dimension getPreferredScrollableViewportSize() { return new Dimension(800, 520); }
        @Override public int getScrollableUnitIncrement(Rectangle visible, int orientation, int direction) { return 28; }
        @Override public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction) { return Math.max(28, visible.height - 28); }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() { return false; }
    }

    /** Crisp micro section header spanning full grid width without taking excessive space. */
    static JPanel sectionDivider(String title, String hint) {
        JPanel row = DashboardTheme.transparent(new BorderLayout(8, 0));
        row.putClientProperty(SECTION_HEADER, Boolean.TRUE);
        row.setBorder(new EmptyBorder(2, 2, 0, 2));
        JLabel left = new JLabel(title);
        left.putClientProperty("html.disable", Boolean.TRUE);
        left.setFont(left.getFont().deriveFont(Font.BOLD, 11f));
        DashboardTheme.tint(left, false);
        row.add(left, BorderLayout.WEST);
        if (hint != null && !hint.isEmpty()) {
            JLabel right = new JLabel(hint);
            right.putClientProperty("html.disable", Boolean.TRUE);
            right.setFont(right.getFont().deriveFont(10.5f));
            DashboardTheme.tint(right, false);
            row.add(right, BorderLayout.EAST);
        }
        return row;
    }

    /**
     * Borderless rounded-square icon artwork. Keeps Swing's {@link #getIcon()} contract intact
     * (so custom {@link ImageIcon}s remain inspectable) while rendering rounded favicons, deterministic
     * monogram emblems, status dots, selection rings, and optional micro corner pills.
     */
    static final class TileArt extends JLabel {
        private String title = "";
        private String seed = "";
        private Color forcedColor;
        private Color statusDot;
        private String cornerTag;
        private Color cornerTagBg;
        private boolean dimmed;
        private boolean selected;
        private int inset = 3;

        TileArt(String title, String seed) {
            this.title = title == null ? "" : title;
            this.seed = seed == null ? "" : seed;
            setOpaque(false);
            setHorizontalAlignment(SwingConstants.CENTER);
        }

        void setTileTitle(String title) { this.title = title == null ? "" : title; repaint(); }
        void setSeed(String seed) { this.seed = seed == null ? "" : seed; repaint(); }
        void setForcedColor(Color color) { this.forcedColor = color; repaint(); }
        void setStatusDot(Color dot) { this.statusDot = dot; repaint(); }
        void setCornerTag(String tag, Color bg) { this.cornerTag = tag; this.cornerTagBg = bg; repaint(); }
        void setDimmed(boolean dimmed) { this.dimmed = dimmed; repaint(); }
        void setSelected(boolean selected) { this.selected = selected; repaint(); }
        void setInset(int inset) { this.inset = inset; repaint(); }

        @Override protected void paintComponent(Graphics graphics) {
            int w = getWidth(), h = getHeight();
            int size = Math.min(w, h) - inset * 2;
            if (size <= 4) return;
            int x = (w - size) / 2;
            int y = (h - size) / 2;
            Image img = getIcon() instanceof ImageIcon ? ((ImageIcon) getIcon()).getImage() : null;
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                DashboardTheme.paintTileIcon(g, x, y, size, img, title, seed, forcedColor, dimmed, selected);
                if (cornerTag != null && !cornerTag.isEmpty() && size >= 64) {
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                    g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 9));
                    FontMetrics fm = g.getFontMetrics();
                    int tw = fm.stringWidth(cornerTag) + 8;
                    int th = 14;
                    int bx = x + 5;
                    int by = y + 5;
                    g.setColor(cornerTagBg != null ? cornerTagBg : new Color(15, 23, 42, 185));
                    g.fillRoundRect(bx, by, tw, th, 7, 7);
                    g.setColor(Color.WHITE);
                    g.drawString(cornerTag, bx + 4, by + fm.getAscent() + 1);
                }
                if (statusDot != null) {
                    int dotSize = size >= 64 ? 11 : 7;
                    DashboardTheme.paintStatusDot(g, x + size - dotSize / 2 - 2, y + dotSize / 2 + 2, dotSize, statusDot);
                }
            } finally { g.dispose(); }
        }
    }

    /** Translucent dark glass scrim overlaid strictly inside the icon bounds on hover (never grows tile). */
    static final class HoverScrim extends JPanel {
        private final int inset;
        private boolean showPlayWatermark;

        HoverScrim(int inset) {
            this(inset, false);
        }

        HoverScrim(int inset, boolean showPlayWatermark) {
            super(new BorderLayout(0, 2));
            this.inset = inset;
            this.showPlayWatermark = showPlayWatermark;
            setOpaque(false);
            setBorder(new EmptyBorder(inset + 5, inset + 6, inset + 5, inset + 6));
        }

        void setShowPlayWatermark(boolean show) {
            this.showPlayWatermark = show;
            repaint();
        }

        boolean showsPlayWatermark() { return showPlayWatermark; }

        @Override protected void paintComponent(Graphics graphics) {
            int w = getWidth(), h = getHeight();
            int size = Math.min(w, h) - inset * 2;
            if (size <= 4) return;
            int x = (w - size) / 2;
            int y = (h - size) / 2;
            int arc = Math.max(8, Math.min(DashboardTheme.TILE_ARC, size / 5));
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(new Color(11, 17, 29, 232));
                g.fill(new RoundRectangle2D.Float(x, y, size, size, arc, arc));
                if (showPlayWatermark && size >= 64) {
                    int disc = Math.max(34, Math.min(44, size * 40 / 100));
                    int cx = x + (size - disc) / 2;
                    int cy = y + (size - disc) / 2 + 2;
                    g.setColor(new Color(59, 130, 246, 78));
                    g.fillOval(cx, cy, disc, disc);
                    g.setColor(new Color(255, 255, 255, 72));
                    g.setStroke(new BasicStroke(1.25f));
                    g.drawOval(cx, cy, disc, disc);
                    // Crisp centered play triangle slightly offset right for optical balance
                    int r = disc / 4;
                    int midX = cx + disc / 2 + 2;
                    int midY = cy + disc / 2;
                    Polygon tri = new Polygon(
                            new int[]{midX - r, midX - r, midX + r + 1},
                            new int[]{midY - r - 1, midY + r + 1, midY},
                            3);
                    g.setColor(new Color(255, 255, 255, 195));
                    g.fillPolygon(tri);
                }
                g.setColor(new Color(255, 255, 255, 42));
                g.setStroke(new BasicStroke(1f));
                g.draw(new RoundRectangle2D.Float(x + 0.5f, y + 0.5f, size - 1f, size - 1f, arc, arc));
            } finally { g.dispose(); }
            super.paintComponent(graphics);
        }
    }

    /** Crisp micro pill/icon button designed for dark translucent hover overlays. */
    static JButton overlayAction(String tooltip, String iconKey, boolean primary, Runnable action) {
        JButton btn = new JButton() {
            @Override protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics.create();
                try {
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    Color bg = primary
                            ? (getModel().isRollover() ? new Color(0x3B82F6) : DashboardTheme.accentFill())
                            : (getModel().isRollover() ? new Color(255, 255, 255, 68) : new Color(255, 255, 255, 34));
                    g.setColor(bg);
                    g.fillRoundRect(0, 0, getWidth(), getHeight(), 8, 8);
                } finally { g.dispose(); }
                super.paintComponent(graphics);
            }
        };
        btn.setIcon(DashboardTheme.icon(iconKey, 12));
        btn.setForeground(Color.WHITE);
        btn.setToolTipText(tooltip);
        btn.getAccessibleContext().setAccessibleName(tooltip);
        btn.setContentAreaFilled(false);
        btn.setBorderPainted(false);
        btn.setFocusPainted(false);
        btn.setOpaque(false);
        btn.setMargin(new Insets(0, 0, 0, 0));
        btn.setPreferredSize(new Dimension(26, 22));
        btn.setMinimumSize(new Dimension(24, 20));
        btn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        btn.addActionListener(e -> action.run());
        return btn;
    }

    /** Subtle flat list row container used when switching any page to List View. */
    static JPanel listRowPanel(LayoutManager layout) {
        JPanel row = new JPanel(layout) {
            @Override protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics.create();
                try {
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    boolean selected = Boolean.TRUE.equals(getClientProperty("AutoPlug.selected"));
                    boolean hovered = Boolean.TRUE.equals(getClientProperty("AutoPlug.hovered"));
                    g.setColor(hovered ? DashboardTheme.subtleSurfaceColor() : DashboardTheme.surfaceColor());
                    g.fillRoundRect(0, 0, getWidth(), getHeight(), DashboardTheme.ARC, DashboardTheme.ARC);
                    g.setColor(selected ? DashboardTheme.accent() : DashboardTheme.borderColor());
                    g.setStroke(new BasicStroke(selected ? 1.6f : 1f));
                    g.draw(new RoundRectangle2D.Float(0.5f, 0.5f, getWidth() - 1f, getHeight() - 1f, DashboardTheme.ARC, DashboardTheme.ARC));
                } finally { g.dispose(); }
                super.paintComponent(graphics);
            }
        };
        row.setOpaque(false);
        row.setBorder(new EmptyBorder(4, 8, 4, 8));
        return row;
    }

    /**
     * Attaches flicker-free hover tracking across a tile and all descendants, while also working
     * synchronously for headless unit tests that dispatch synthetic MouseEvents directly on {@code root}.
     */
    static void installHover(JComponent root, Consumer<Boolean> onHover, Runnable onClick, Runnable onDoubleClick, Consumer<MouseEvent> onPopup) {
        MouseAdapter adapter = new MouseAdapter() {
            @Override public void mouseEntered(MouseEvent e) { onHover.accept(true); }
            @Override public void mouseExited(MouseEvent e) {
                if (root.isShowing() && e.getComponent() != null) {
                    Point pt = SwingUtilities.convertPoint(e.getComponent(), e.getPoint(), root);
                    if (root.contains(pt)) return;
                }
                onHover.accept(false);
            }
            @Override public void mousePressed(MouseEvent e) {
                if (e.isPopupTrigger() && onPopup != null) { onPopup.accept(e); return; }
                if (SwingUtilities.isLeftMouseButton(e) && e.getClickCount() <= 1 && onClick != null && !(e.getComponent() instanceof AbstractButton)) {
                    onClick.run();
                }
            }
            @Override public void mouseReleased(MouseEvent e) {
                if (e.isPopupTrigger() && onPopup != null) onPopup.accept(e);
            }
            @Override public void mouseClicked(MouseEvent e) {
                if (SwingUtilities.isLeftMouseButton(e) && e.getClickCount() == 2 && onDoubleClick != null
                        && !(e.getComponent() instanceof AbstractButton)) {
                    onDoubleClick.run();
                }
            }
        };
        attachRecursive(root, adapter);
    }

    private static void attachRecursive(Component component, MouseAdapter adapter) {
        component.addMouseListener(adapter);
        if (component instanceof Container) {
            for (Component child : ((Container) component).getComponents()) {
                attachRecursive(child, adapter);
            }
        }
    }
}
