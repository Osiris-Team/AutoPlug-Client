package com.osiris.autoplug.client.ui;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.plaf.ColorUIResource;
import java.awt.*;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.util.Locale;

/** Minimal, cohesive design tokens, vector icons, and icon-tile painters for light and dark themes. */
final class DashboardTheme {
    static final int ARC = 8;
    static final int SURFACE_ARC = 10;
    static final int TILE_ARC = 14;
    private static final Color BLUE = new Color(0x2563EB);
    private static final Color BLUE_DARK = new Color(0x3B82F6);
    private static final Color[] PALETTE = {
            new Color(0x2563EB), new Color(0x0D9488), new Color(0x7C3AED), new Color(0xD97706),
            new Color(0x0284C7), new Color(0x059669), new Color(0xE11D48), new Color(0x4F46E5)
    };

    private DashboardTheme() {}

    static void installDefaults() {
        UIManager.put("Button.arc", ARC);
        UIManager.put("Component.arc", ARC);
        UIManager.put("TextComponent.arc", ARC);
        UIManager.put("ProgressBar.arc", ARC);
        UIManager.put("Component.focusWidth", 1);
        UIManager.put("Component.innerFocusWidth", 0);
        UIManager.put("Component.focusColor", accent());
        UIManager.put("Component.focusedBorderColor", accent());
        UIManager.put("Button.focusedBorderColor", accent());
        UIManager.put("ToggleButton.selectedBackground", accentFill());
        UIManager.put("ToggleButton.selectedForeground", Color.WHITE);
        UIManager.put("ToggleButton.focusedBorderColor", accent());
        UIManager.put("TabbedPane.underlineColor", accent());
        UIManager.put("TabbedPane.tabHeight", 28);
        UIManager.put("ProgressBar.foreground", accentFill());
        UIManager.put("CheckBox.icon.selectedBackground", accentFill());
        UIManager.put("CheckBox.icon.selectedBorderColor", accentFill());
        UIManager.put("CheckBox.icon.checkmarkColor", Color.WHITE);
        UIManager.put("Table.background", new ColorUIResource(surfaceColor()));
        UIManager.put("Table.foreground", new ColorUIResource(textPrimary()));
        UIManager.put("Table.selectionBackground", accentFill());
        UIManager.put("Table.selectionForeground", Color.WHITE);
        UIManager.put("TableHeader.background", new ColorUIResource(dark() ? 0x1E293B : 0xF1F5F9));
        UIManager.put("TableHeader.foreground", new ColorUIResource(dark() ? 0xCBD5E1 : 0x334155));
        UIManager.put("Table.gridColor", new ColorUIResource(dark() ? 0x263244 : 0xE2E8F0));
        UIManager.put("ScrollBar.width", 8);
        UIManager.put("ScrollBar.thumbArc", 999);
        UIManager.put("ScrollBar.trackArc", 999);
    }

    static boolean dark() {
        Color background = UIManager.getColor("Panel.background");
        return background != null && background.getRed() + background.getGreen() + background.getBlue() < 420;
    }

    static Color canvasColor() { return dark() ? new Color(0x0F141E) : new Color(0xF4F6FA); }
    static Color surfaceColor() { return dark() ? new Color(0x18202E) : new Color(0xFFFFFF); }
    static Color subtleSurfaceColor() { return dark() ? new Color(0x1E293B) : new Color(0xEEF2F7); }
    static Color borderColor() { return dark() ? new Color(0x273244) : new Color(0xDFE6F0); }
    static Color textPrimary() { return dark() ? new Color(0xF1F5F9) : new Color(0x0F172A); }
    static Color muted() { return dark() ? new Color(0x94A3B8) : new Color(0x64748B); }
    static Color accent() { return dark() ? new Color(0x60A5FA) : BLUE; }
    static Color accentFill() { return dark() ? BLUE_DARK : BLUE; }
    static Color onlineColor() { return dark() ? new Color(0x34D399) : new Color(0x10B981); }
    static Color offlineColor() { return dark() ? new Color(0x64748B) : new Color(0x94A3B8); }
    static Color errorColor() { return dark() ? new Color(0xF87171) : new Color(0xEF4444); }
    static Color warnColor() { return dark() ? new Color(0xFBBF24) : new Color(0xD97706); }
    static Color blueprintColor() { return dark() ? new Color(0xA78BFA) : new Color(0x7C3AED); }

    /** Crisp original 14px line icon that inherits the control foreground. */
    static Icon icon(String action) { return icon(action, 14); }

    /** Crisp original line icon scaled cleanly to the requested square size. */
    static Icon icon(String action, int size) {
        return new Icon() {
            public int getIconWidth() { return size; }
            public int getIconHeight() { return size; }
            public void paintIcon(Component component, Graphics graphics, int x, int y) {
                Graphics2D g = (Graphics2D) graphics.create();
                try {
                    g.translate(x, y);
                    double scale = size / 18.0;
                    g.scale(scale, scale);
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g.setColor(component.isEnabled() ? component.getForeground() : muted());
                    g.setStroke(new BasicStroke(1.75f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                    String key = action == null ? "" : action.toLowerCase(Locale.ROOT);
                    if (key.equals("grid") || key.equals("icons")) {
                        g.drawRoundRect(2, 2, 6, 6, 2, 2); g.drawRoundRect(10, 2, 6, 6, 2, 2);
                        g.drawRoundRect(2, 10, 6, 6, 2, 2); g.drawRoundRect(10, 10, 6, 6, 2, 2);
                    } else if (key.equals("list")) {
                        g.fillOval(2, 3, 2, 2); g.drawLine(7, 4, 16, 4);
                        g.fillOval(2, 8, 2, 2); g.drawLine(7, 9, 16, 9);
                        g.fillOval(2, 13, 2, 2); g.drawLine(7, 14, 16, 14);
                    } else if (key.equals("more")) {
                        g.fillOval(3, 8, 2, 2); g.fillOval(8, 8, 2, 2); g.fillOval(13, 8, 2, 2);
                    } else if (key.equals("filter")) {
                        Path2D p = new Path2D.Float();
                        p.moveTo(2, 3); p.lineTo(16, 3); p.lineTo(11, 9); p.lineTo(11, 15); p.lineTo(7, 13); p.lineTo(7, 9); p.closePath();
                        g.draw(p);
                    } else if (key.equals("info") || key.equals("help")) {
                        g.drawOval(2, 2, 14, 14);
                        g.drawArc(6, 5, 6, 4, 0, 180);
                        g.drawLine(12, 7, 9, 10);
                        g.fillOval(8, 12, 2, 2);
                    } else if (key.equals("console")) {
                        g.drawRoundRect(2, 3, 14, 12, 2, 2);
                        g.drawPolyline(new int[]{5, 8, 5}, new int[]{7, 9, 11}, 3);
                        g.drawLine(10, 11, 13, 11);
                    } else if (key.equals("close")) {
                        g.drawLine(4, 4, 14, 14); g.drawLine(14, 4, 4, 14);
                    } else if (key.equals("players")) {
                        g.drawOval(3, 2, 5, 5); g.drawOval(10, 4, 4, 4);
                        g.drawArc(1, 9, 10, 11, 0, 180); g.drawArc(9, 10, 8, 9, 0, 150);
                    } else if (key.equals("version")) {
                        g.drawRoundRect(2, 3, 14, 12, 2, 2); g.drawLine(2, 7, 16, 7);
                        g.fillOval(4, 4, 1, 1); g.drawLine(5, 10, 8, 10); g.drawLine(5, 12, 12, 12);
                    } else if (key.equals("address") || key.equals("link")) {
                        g.drawRoundRect(2, 5, 9, 7, 4, 4); g.drawRoundRect(7, 8, 9, 7, 4, 4);
                    } else if (key.equals("sort")) {
                        g.drawLine(5, 3, 5, 15); g.drawLine(2, 6, 5, 3); g.drawLine(8, 6, 5, 3);
                        g.drawLine(12, 3, 12, 15); g.drawLine(9, 12, 12, 15); g.drawLine(15, 12, 12, 15);
                    } else if (key.equals("online")) {
                        g.drawOval(2, 2, 14, 14); g.drawPolyline(new int[]{5, 8, 13}, new int[]{9, 12, 6}, 3);
                    } else if (key.equals("offline-server")) {
                        g.drawOval(2, 2, 14, 14); g.drawLine(5, 9, 13, 9);
                    } else if (key.contains("play") || key.contains("launch") || key.contains("join") || key.equals("start")) {
                        Path2D p = new Path2D.Float(); p.moveTo(5, 3); p.lineTo(15, 9); p.lineTo(5, 15); p.closePath(); g.fill(p);
                    } else if (key.contains("folder") || key.contains("configuration")) {
                        Path2D p = new Path2D.Float();
                        p.moveTo(2, 5); p.lineTo(7, 5); p.lineTo(9, 7); p.lineTo(16, 7); p.lineTo(15, 15); p.lineTo(2, 15); p.closePath();
                        g.draw(p);
                    } else if (key.contains("delete") || key.contains("remove")) {
                        g.drawLine(3, 5, 15, 5); g.drawLine(7, 2, 11, 2); g.drawRoundRect(5, 5, 8, 11, 2, 2);
                        g.drawLine(8, 8, 8, 13); g.drawLine(10, 8, 10, 13);
                    } else if (key.contains("copy") || key.contains("clone")) {
                        g.drawRoundRect(6, 6, 9, 10, 2, 2); g.drawLine(3, 12, 3, 2); g.drawLine(3, 2, 11, 2);
                    } else if (key.contains("edit")) {
                        g.drawLine(4, 13, 13, 4); g.drawLine(7, 15, 15, 7); g.drawLine(13, 4, 15, 7);
                        g.drawLine(4, 13, 3, 16); g.drawLine(3, 16, 7, 15);
                    } else if (key.contains("share")) {
                        g.drawLine(5, 9, 13, 4); g.drawLine(5, 9, 13, 14);
                        g.drawOval(2, 7, 4, 4); g.drawOval(12, 1, 4, 4); g.drawOval(12, 12, 4, 4);
                    } else if (key.contains("refresh") || key.contains("reload") || key.contains("update") || key.contains("restart")) {
                        g.drawArc(3, 3, 12, 12, 40, 285); g.drawLine(15, 2, 15, 7); g.drawLine(11, 7, 15, 7);
                    } else if (key.contains("ping") || key.contains("activity") || key.contains("check")) {
                        g.drawPolyline(new int[]{1, 5, 7, 10, 12, 17}, new int[]{10, 10, 4, 15, 9, 9}, 6);
                    } else if (key.contains("import") || key.contains("add jar")) {
                        g.drawLine(9, 2, 9, 11); g.drawLine(5, 7, 9, 11); g.drawLine(13, 7, 9, 11);
                        g.drawPolyline(new int[]{3, 3, 15, 15}, new int[]{12, 16, 16, 12}, 4);
                    } else if (key.contains("eula")) {
                        g.drawRoundRect(3, 2, 12, 14, 2, 2); g.drawLine(6, 6, 12, 6); g.drawLine(6, 9, 12, 9); g.drawLine(6, 12, 10, 12);
                    } else if (key.contains("settings") || key.contains("advanced")) {
                        for (int row = 4; row <= 14; row += 5) { g.drawLine(2, row, 16, row); g.fillOval(row == 9 ? 10 : 4, row - 2, 4, 4); }
                    } else if (key.contains("discover")) {
                        g.drawOval(2, 2, 14, 14);
                        Path2D p = new Path2D.Float();
                        p.moveTo(12, 6); p.lineTo(10, 10); p.lineTo(6, 12); p.lineTo(8, 8); p.closePath();
                        g.fill(p);
                    } else if (key.contains("world")) {
                        g.drawOval(2, 2, 14, 14); g.drawOval(6, 2, 6, 14); g.drawLine(2, 9, 16, 9);
                    } else if (key.contains("server")) {
                        g.drawRoundRect(2, 2, 14, 6, 2, 2); g.drawRoundRect(2, 10, 14, 6, 2, 2);
                        g.fillOval(4, 4, 2, 2); g.fillOval(4, 12, 2, 2);
                    } else if (key.contains("favorite") || key.contains("template") || key.equals("star")) {
                        Path2D p = new Path2D.Float();
                        for (int n = 0; n < 10; n++) {
                            double angle = -Math.PI / 2 + n * Math.PI / 5, r = n % 2 == 0 ? 7 : 3.2;
                            double px = 9 + Math.cos(angle) * r, py = 9 + Math.sin(angle) * r;
                            if (n == 0) p.moveTo(px, py); else p.lineTo(px, py);
                        }
                        p.closePath(); g.draw(p);
                    } else if (key.contains("profile") || key.contains("sign in") || key.contains("offline")) {
                        g.drawOval(6, 2, 6, 6); g.drawArc(3, 10, 12, 11, 0, 180);
                    } else if (key.contains("save") || key.contains("back")) {
                        g.drawRoundRect(3, 2, 12, 14, 2, 2); g.drawRect(6, 3, 6, 4); g.drawRect(6, 11, 6, 5);
                    } else if (key.equals("stop")) {
                        g.fillRoundRect(4, 4, 10, 10, 2, 2);
                    } else {
                        g.drawLine(3, 9, 15, 9); g.drawLine(9, 3, 9, 15);
                    }
                } finally { g.dispose(); }
            }
        };
    }

    static JButton primary(JButton button) {
        button.setBackground(accentFill());
        button.setForeground(Color.WHITE);
        button.setFont(button.getFont().deriveFont(Font.BOLD));
        button.setPreferredSize(null);
        return button;
    }

    static void navigation(JToggleButton button) {
        button.putClientProperty("AutoPlug.navigation", Boolean.TRUE);
        button.setFocusPainted(false);
        button.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        button.addItemListener(event -> refreshNavigation(button));
        refreshNavigation(button);
    }

    private static void refreshNavigation(JToggleButton button) {
        boolean sel = button.isSelected();
        button.setBackground(sel ? accentFill() : surfaceColor());
        button.setForeground(sel ? Color.WHITE : (dark() ? new Color(0xCBD5E1) : new Color(0x334155)));
        button.setBorderPainted(sel);
        button.setContentAreaFilled(sel);
        button.setOpaque(false);
    }

    static void segment(JToggleButton button) {
        button.putClientProperty("AutoPlug.segment", Boolean.TRUE);
        button.setFocusPainted(false);
        button.setFont(button.getFont().deriveFont(Font.BOLD, 11.5f));
        button.setMargin(new Insets(2, 8, 2, 8));
        button.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        button.addItemListener(event -> refreshSegment(button));
        refreshSegment(button);
    }

    private static void refreshSegment(JToggleButton button) {
        boolean sel = button.isSelected();
        button.setBackground(sel ? accentFill() : subtleSurfaceColor());
        button.setForeground(sel ? Color.WHITE : (dark() ? new Color(0xCBD5E1) : new Color(0x475569)));
    }

    static <T extends JComponent> T compact(T component) {
        Font font = component.getFont();
        if (font != null) component.setFont(font.deriveFont(11.5f));
        if (component instanceof AbstractButton) {
            ((AbstractButton) component).setMargin(new Insets(3, 8, 3, 8));
            ((AbstractButton) component).setFocusPainted(false);
            return component;
        }
        Dimension pref = component.getPreferredSize();
        if (pref != null) component.setPreferredSize(new Dimension(pref.width, Math.min(25, Math.max(24, pref.height))));
        return component;
    }

    static JLabel badge(String text) {
        return badge(text, null, null);
    }

    static JLabel badge(String text, Color bgOverride, Color fgOverride) {
        JLabel label = new JLabel(text) {
            @Override protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics.create();
                try {
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    Color bg = bgOverride != null ? bgOverride : (dark() ? new Color(37, 99, 235, 65) : new Color(0xE8F0FE));
                    g.setColor(bg);
                    g.fillRoundRect(0, 0, getWidth(), getHeight(), 10, 10);
                } finally { g.dispose(); }
                super.paintComponent(graphics);
            }
        };
        label.putClientProperty("html.disable", Boolean.TRUE);
        label.setBorder(new EmptyBorder(1, 6, 1, 6));
        if (fgOverride != null) label.setForeground(fgOverride);
        else tint(label, true);
        label.setFont(label.getFont().deriveFont(Font.BOLD, 10.5f));
        return label;
    }

    static void tint(JComponent component, boolean accent) {
        component.putClientProperty("AutoPlug.accent", accent);
        component.setForeground(accent ? accent() : muted());
    }

    static void refreshColors(Component component) {
        if (component instanceof JComponent) {
            JComponent jc = (JComponent) component;
            Object accent = jc.getClientProperty("AutoPlug.accent");
            if (accent instanceof Boolean) component.setForeground((Boolean) accent ? accent() : muted());
            if (component instanceof JToggleButton && Boolean.TRUE.equals(jc.getClientProperty("AutoPlug.navigation")))
                refreshNavigation((JToggleButton) component);
            if (component instanceof JToggleButton && Boolean.TRUE.equals(jc.getClientProperty("AutoPlug.segment")))
                refreshSegment((JToggleButton) component);
            if (component instanceof JTable) {
                JTable t = (JTable) component;
                t.setBackground(surfaceColor());
                t.setForeground(textPrimary());
                t.setGridColor(borderColor());
                if (t.getTableHeader() != null) {
                    t.getTableHeader().setBackground(subtleSurfaceColor());
                    t.getTableHeader().setForeground(dark() ? new Color(0xCBD5E1) : new Color(0x334155));
                }
            }
        }
        if (component instanceof Container) {
            for (Component child : ((Container) component).getComponents()) refreshColors(child);
        }
    }

    static JPanel transparent(LayoutManager layout) {
        JPanel panel = new JPanel(layout);
        panel.setOpaque(false);
        return panel;
    }

    /** Wrapped text may invalidate ancestors during measurement; avoid BoxLayout's mutable size caches. */
    static GridBagLayout verticalStack() { return new VerticalStackLayout(); }

    private static final class VerticalStackLayout extends GridBagLayout {
        VerticalStackLayout() {
            defaultConstraints.gridx = 0;
            defaultConstraints.gridy = GridBagConstraints.RELATIVE;
            defaultConstraints.weightx = 1;
            defaultConstraints.fill = GridBagConstraints.HORIZONTAL;
            defaultConstraints.anchor = GridBagConstraints.NORTHWEST;
        }
    }

    /** Minimal flat chrome strip for global navigation and per-page single-row toolbars. */
    static JPanel chromeBar(LayoutManager layout) {
        JPanel panel = new ChromeBar(layout);
        panel.setBorder(new EmptyBorder(3, 6, 3, 6));
        return panel;
    }

    static JPanel surface(LayoutManager layout, int padding) {
        JPanel panel = new Surface(layout);
        panel.setBorder(new EmptyBorder(padding, padding, padding, padding));
        return panel;
    }

    static JScrollPane scroll(Component view) {
        JScrollPane scroll = new JScrollPane(view);
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        scroll.setBorder(null);
        scroll.getVerticalScrollBar().setUnitIncrement(20);
        return scroll;
    }

    static void canvas(Graphics graphics, int width, int height) {
        if (width <= 0 || height <= 0) return;
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setColor(canvasColor());
            g.fillRect(0, 0, width, height);
        } finally { g.dispose(); }
    }

    /** Two-letter uppercase monogram derived from a server, world, or profile name. */
    static String monogram(String name) {
        if (name == null) return "AP";
        String cleaned = name.replaceAll("[^\\p{L}\\p{Nd}\\s]", " ").trim();
        if (cleaned.isEmpty()) return "AP";
        String[] parts = cleaned.split("\\s+");
        if (parts.length >= 2) {
            return (parts[0].substring(0, 1) + parts[1].substring(0, 1)).toUpperCase(Locale.ROOT);
        }
        String word = parts[0];
        return (word.length() >= 2 ? word.substring(0, 2) : word).toUpperCase(Locale.ROOT);
    }

    /** Deterministic color from a string seed so icon tiles without custom art stay recognizable. */
    static Color accentForSeed(String seed) {
        int hash = seed == null ? 0 : seed.toLowerCase(Locale.ROOT).hashCode();
        return PALETTE[Math.floorMod(hash, PALETTE.length)];
    }

    /** Semantic color per Minecraft loader so profile icons are instantly scannable. */
    static Color loaderColor(String loader) {
        if (loader == null) return PALETTE[0];
        switch (loader.toUpperCase(Locale.ROOT)) {
            case "VANILLA": return new Color(0x16A34A);
            case "FABRIC": return new Color(0xC28B59);
            case "QUILT": return new Color(0x8B5CF6);
            case "FORGE": return new Color(0xEA580C);
            case "NEOFORGE": return new Color(0xD97706);
            case "PAPER": return new Color(0x0284C7);
            case "SPIGOT": return new Color(0xCA8A04);
            case "PURPUR": return new Color(0x7C3AED);
            case "MOHIST": return new Color(0xDB2777);
            case "ARCLIGHT": return new Color(0x0D9488);
            case "SPONGE": return new Color(0xEAB308);
            default: return accentForSeed(loader);
        }
    }

    /**
     * Paints a crisp borderless rounded-square icon tile (real artwork or stylized gradient monogram).
     */
    static void paintTileIcon(Graphics2D g, int x, int y, int size, Image image, String title, String seed,
                              Color forcedColor, boolean dimmed, boolean selected) {
        Graphics2D g2 = (Graphics2D) g.create();
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            if (dimmed) g2.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.56f));
            int arc = Math.max(8, Math.min(TILE_ARC, size / 5));
            RoundRectangle2D clip = new RoundRectangle2D.Float(x, y, size, size, arc, arc);
            Shape oldClip = g2.getClip();
            g2.clip(clip);
            if (image != null) {
                g2.setColor(dark() ? new Color(0x1E293B) : new Color(0xE2E8F0));
                g2.fillRect(x, y, size, size);
                int iw = image.getWidth(null), ih = image.getHeight(null);
                if (iw > 0 && ih > 0) {
                    double scale = Math.max((double) size / iw, (double) size / ih);
                    int dw = (int) Math.round(iw * scale), dh = (int) Math.round(ih * scale);
                    g2.drawImage(image, x + (size - dw) / 2, y + (size - dh) / 2, dw, dh, null);
                } else {
                    g2.drawImage(image, x, y, size, size, null);
                }
            } else {
                Color base = forcedColor != null ? forcedColor : accentForSeed(seed != null && !seed.isEmpty() ? seed : title);
                Color top = blend(base, Color.WHITE, dark() ? 0.10f : 0.16f);
                Color bottom = blend(base, Color.BLACK, dark() ? 0.34f : 0.20f);
                g2.setPaint(new GradientPaint(x, y, top, x + size, y + size, bottom));
                g2.fillRect(x, y, size, size);
                // Subtle diagonal highlight sheen
                g2.setColor(new Color(255, 255, 255, 28));
                g2.fillOval(x - size / 4, y - size / 3, size, size);
                // Crisp centered monogram
                String initials = monogram(title);
                boolean showCaption = size >= 72 && title != null && !title.trim().isEmpty();
                int monogramYOffset = showCaption ? -Math.round(size * 0.08f) : 0;
                Font font = new Font(Font.SANS_SERIF, Font.BOLD, Math.max(12, Math.round(size * (showCaption ? 0.31f : 0.34f))));
                g2.setFont(font);
                FontMetrics fm = g2.getFontMetrics();
                int tx = x + (size - fm.stringWidth(initials)) / 2;
                int ty = y + (size - fm.getHeight()) / 2 + fm.getAscent() + monogramYOffset;
                g2.setColor(new Color(0, 0, 0, 55));
                g2.drawString(initials, tx, ty + 1);
                g2.setColor(Color.WHITE);
                g2.drawString(initials, tx, ty);
                // For fallback tiles without custom artwork, subtly paint truncated name so dense grids stay scannable
                if (showCaption) {
                    Font capFont = new Font(Font.SANS_SERIF, Font.BOLD, 10);
                    g2.setFont(capFont);
                    FontMetrics cfm = g2.getFontMetrics();
                    String caption = ellipsize(title.trim(), cfm, size - 12);
                    int cw = cfm.stringWidth(caption);
                    int cy = y + size - 7;
                    g2.setColor(new Color(0, 0, 0, 65));
                    g2.fillRect(x, y + size - 20, size, 20);
                    g2.setColor(new Color(255, 255, 255, 235));
                    g2.drawString(caption, x + (size - cw) / 2, cy);
                }
            }
            g2.setClip(oldClip);
            // Subtle inner hairline border or crisp selection ring
            if (selected) {
                g2.setComposite(AlphaComposite.SrcOver);
                g2.setColor(accent());
                g2.setStroke(new BasicStroke(2.2f));
                g2.draw(new RoundRectangle2D.Float(x + 1f, y + 1f, size - 2f, size - 2f, arc, arc));
            } else {
                g2.setColor(dark() ? new Color(255, 255, 255, 28) : new Color(15, 23, 42, 22));
                g2.setStroke(new BasicStroke(1f));
                g2.draw(new RoundRectangle2D.Float(x + 0.5f, y + 0.5f, size - 1f, size - 1f, arc, arc));
            }
        } finally { g2.dispose(); }
    }

    /** Crisp status indicator dot with a matching canvas halo ring so it stays clear on any artwork. */
    static void paintStatusDot(Graphics2D g, int cx, int cy, int diameter, Color fill) {
        Graphics2D g2 = (Graphics2D) g.create();
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int r = diameter / 2;
            g2.setColor(canvasColor());
            g2.fillOval(cx - r - 2, cy - r - 2, diameter + 4, diameter + 4);
            g2.setColor(fill);
            g2.fillOval(cx - r, cy - r, diameter, diameter);
        } finally { g2.dispose(); }
    }

    private static String ellipsize(String text, FontMetrics fm, int maxWidth) {
        if (fm.stringWidth(text) <= maxWidth) return text;
        String ellipsis = "…";
        int limit = Math.max(0, maxWidth - fm.stringWidth(ellipsis));
        int end = text.length();
        while (end > 1 && fm.stringWidth(text.substring(0, end)) > limit) end--;
        return text.substring(0, end).trim() + ellipsis;
    }

    private static Color blend(Color a, Color b, float ratio) {
        float inv = 1f - ratio;
        return new Color(
                Math.min(255, Math.max(0, Math.round(a.getRed() * inv + b.getRed() * ratio))),
                Math.min(255, Math.max(0, Math.round(a.getGreen() * inv + b.getGreen() * ratio))),
                Math.min(255, Math.max(0, Math.round(a.getBlue() * inv + b.getBlue() * ratio)))
        );
    }

    static JLabel worldThumbnail() {
        JLabel label = new JLabel() {
            @Override protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics.create();
                try {
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g.clip(new RoundRectangle2D.Float(0, 0, getWidth(), getHeight(), TILE_ARC, TILE_ARC));
                    g.setColor(dark() ? new Color(0x1E293B) : new Color(0xE2E8F0));
                    g.fillRect(0, 0, getWidth(), getHeight());
                    if (getIcon() == null) {
                        g.setColor(accent()); g.setStroke(new BasicStroke(1.7f));
                        int x = getWidth() / 2 - 18, y = getHeight() / 2 - 18;
                        g.drawOval(x, y, 36, 36); g.drawOval(x + 9, y, 18, 36);
                        g.drawLine(x, y + 18, x + 36, y + 18);
                    }
                    super.paintComponent(g);
                } finally { g.dispose(); }
            }
        };
        label.setHorizontalAlignment(SwingConstants.CENTER);
        label.setPreferredSize(new Dimension(84, 84));
        return label;
    }

    /** Fallback server icon for components expecting a Swing Icon. */
    static Icon serverIcon() {
        return new Icon() {
            public int getIconWidth() { return 64; }
            public int getIconHeight() { return 64; }
            public void paintIcon(Component component, Graphics graphics, int x, int y) {
                Graphics2D g = (Graphics2D) graphics.create();
                try {
                    g.translate(x, y);
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g.setColor(dark() ? new Color(0x1E3A5F) : new Color(0xE0ECFF));
                    g.fillRoundRect(0, 0, 64, 64, TILE_ARC, TILE_ARC);
                    g.setColor(accent());
                    g.setStroke(new BasicStroke(2f));
                    g.drawRoundRect(14, 15, 36, 14, 4, 4);
                    g.drawRoundRect(14, 35, 36, 14, 4, 4);
                    g.fillOval(20, 20, 4, 4); g.fillOval(20, 40, 4, 4);
                    g.drawLine(30, 22, 43, 22); g.drawLine(30, 42, 43, 42);
                } finally { g.dispose(); }
            }
        };
    }

    private static final class ChromeBar extends JPanel {
        ChromeBar(LayoutManager layout) { super(layout); setOpaque(false); }
        @Override protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(surfaceColor());
                g.fillRoundRect(0, 0, getWidth(), getHeight(), SURFACE_ARC, SURFACE_ARC);
                g.setColor(borderColor());
                g.setStroke(new BasicStroke(1f));
                g.draw(new RoundRectangle2D.Float(0.5f, 0.5f, getWidth() - 1f, getHeight() - 1f, SURFACE_ARC, SURFACE_ARC));
            } finally { g.dispose(); }
            super.paintComponent(graphics);
        }
    }

    private static final class Surface extends JPanel {
        Surface(LayoutManager layout) { super(layout); setOpaque(false); }
        @Override public Dimension getMaximumSize() { return new Dimension(Integer.MAX_VALUE, getPreferredSize().height); }
        @Override protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(surfaceColor());
                g.fillRoundRect(0, 0, getWidth(), getHeight(), SURFACE_ARC, SURFACE_ARC);
                boolean selected = Boolean.TRUE.equals(getClientProperty("AutoPlug.selected"));
                g.setColor(selected ? accent() : borderColor());
                g.setStroke(new BasicStroke(selected ? 1.8f : 1f));
                g.draw(new RoundRectangle2D.Float(0.5f, 0.5f, getWidth() - 1f, getHeight() - 1f, SURFACE_ARC, SURFACE_ARC));
            } finally { g.dispose(); }
            super.paintComponent(graphics);
        }
    }
}
