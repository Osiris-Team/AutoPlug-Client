/* Copyright (c) 2022-2026 Osiris-Team. Licensed under the MIT License. */
package com.osiris.autoplug.client.ui;

import com.formdev.flatlaf.FlatDarculaLaf;
import com.formdev.flatlaf.FlatDarkLaf;
import com.formdev.flatlaf.FlatLightLaf;
import com.osiris.autoplug.client.browser.ServerBrowserService;
import com.osiris.autoplug.client.configs.GeneralConfig;
import com.osiris.autoplug.client.utils.GD;
import com.osiris.betterlayout.utils.UIDebugWindow;
import com.osiris.jlib.logger.AL;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.prefs.Preferences;

/** One dashboard shared by the tray and the desktop window. Persists window size, position, and maximized state safely across monitors. */
public class MainWindow extends JFrame {
    public static volatile MainWindow GET;
    public static final Object lockUI = new Object();
    private static volatile LauncherActions launcherActions = new LauncherActions() {};
    private static volatile ServerBrowserService browserService = ServerBrowserService.defaults();
    public TrayIcon trayIcon;
    private DashboardPanel dashboard;
    private Timer persistTimer;
    private Rectangle lastNormalBounds;

    public static void setLauncherActions(LauncherActions actions) {
        launcherActions = Objects.requireNonNull(actions);
        SwingUtilities.invokeLater(() -> { if (GET != null) GET.installDashboard(); });
    }
    public static void setBrowserService(ServerBrowserService browser) { browserService = Objects.requireNonNull(browser); }

    public MainWindow(GeneralConfig generalConfig) throws Exception {
        Runnable initialize = () -> {
            synchronized (lockUI) { if (GET != null) GET.close(); GET = this; }
            initTheme(generalConfig);
            try { start(); } catch (Exception e) { AL.warn("Could not initialize the dashboard", e); }
        };
        if (SwingUtilities.isEventDispatchThread()) initialize.run(); else SwingUtilities.invokeAndWait(initialize);
    }

    public void initTheme() { initTheme(null); }
    public void initTheme(GeneralConfig generalConfig) {
        if (!SwingUtilities.isEventDispatchThread()) {
            final GeneralConfig configuration = generalConfig;
            SwingUtilities.invokeLater(() -> initTheme(configuration)); return;
        }
        try {
            if (generalConfig == null) generalConfig = new GeneralConfig();
            String theme = generalConfig.autoplug_system_tray_theme.asString();
            if ("dark".equals(theme)) FlatDarkLaf.setup();
            else if ("darcula".equals(theme)) FlatDarculaLaf.setup();
            else FlatLightLaf.setup();
            DashboardTheme.installDefaults();
            if (isDisplayable()) SwingUtilities.invokeLater(() -> SwingUtilities.updateComponentTreeUI(this));
        } catch (Exception e) { AL.warn("Failed to initialize the dashboard theme", e); }
    }

    public void close() {
        if (!SwingUtilities.isEventDispatchThread()) { SwingUtilities.invokeLater(this::close); return; }
        saveWindowState();
        if (persistTimer != null) persistTimer.stop();
        if (dashboard != null) dashboard.close();
        if (trayIcon != null && SystemTray.isSupported()) SystemTray.getSystemTray().remove(trayIcon);
        trayIcon = null; dispose(); if (GET == this) GET = null;
    }

    public void start() throws Exception {
        setDefaultCloseOperation(JFrame.HIDE_ON_CLOSE); setName("AutoPlug-Dashboard"); setTitle("AutoPlug — Minecraft Dashboard");
        setMinimumSize(new Dimension(950, 620));
        installDashboard();
        pack();
        restoreWindowState();
        installWindowPersistenceListeners();
        getRootPane().getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke(KeyEvent.VK_F12, 0), "ui-debug");
        getRootPane().getActionMap().put("ui-debug", new AbstractAction() { @Override public void actionPerformed(ActionEvent e) { new UIDebugWindow(MainWindow.this); } });
        Image image = loadIcon(); if (image != null) setIconImage(image);
        if (SystemTray.isSupported()) {
            if (image == null) image = new BufferedImage(24, 24, BufferedImage.TYPE_INT_ARGB);
            PopupMenu menu = new PopupMenu(); MenuItem open = new MenuItem("Open AutoPlug Dashboard");
            open.addActionListener(e -> openDashboard()); menu.add(open);
            trayIcon = new TrayIcon(image, "AutoPlug", menu); trayIcon.setImageAutoSize(true);
            trayIcon.addActionListener(e -> openDashboard());
            trayIcon.addMouseListener(new MouseAdapter() { @Override public void mouseClicked(MouseEvent e) { if (e.getButton() == MouseEvent.BUTTON1) openDashboard(); } });
            try { SystemTray.getSystemTray().add(trayIcon); }
            catch (AWTException e) { trayIcon = null; AL.warn("Tray unavailable; opening the desktop dashboard", e); }
        }
        setVisible(trayIcon == null);
    }

    private void installWindowPersistenceListeners() {
        persistTimer = new Timer(250, e -> saveWindowState());
        persistTimer.setRepeats(false);
        addComponentListener(new ComponentAdapter() {
            @Override public void componentMoved(ComponentEvent e) { captureNormalBounds(); persistTimer.restart(); }
            @Override public void componentResized(ComponentEvent e) { captureNormalBounds(); persistTimer.restart(); }
        });
        addWindowStateListener(e -> { captureNormalBounds(); persistTimer.restart(); });
        addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent e) { saveWindowState(); }
            @Override public void windowDeactivated(WindowEvent e) { saveWindowState(); }
        });
    }

    private void captureNormalBounds() {
        if ((getExtendedState() & Frame.MAXIMIZED_BOTH) == 0 && getWidth() >= getMinimumSize().width && getHeight() >= getMinimumSize().height) {
            lastNormalBounds = getBounds();
        }
    }

    private void restoreWindowState() {
        try {
            Preferences prefs = Preferences.userNodeForPackage(MainWindow.class);
            int w = prefs.getInt("window.w", -1);
            int h = prefs.getInt("window.h", -1);
            int x = prefs.getInt("window.x", Integer.MIN_VALUE);
            int y = prefs.getInt("window.y", Integer.MIN_VALUE);
            boolean maximized = prefs.getBoolean("window.maximized", false);
            if (w > 0 && h > 0 && x != Integer.MIN_VALUE && y != Integer.MIN_VALUE) {
                Rectangle safe = clampBoundsToScreens(new Rectangle(x, y, w, h), getMinimumSize(), usableScreenBounds());
                if (safe != null) {
                    setBounds(safe);
                    lastNormalBounds = safe;
                    if (maximized) setExtendedState(getExtendedState() | Frame.MAXIMIZED_BOTH);
                    return;
                }
            }
        } catch (RuntimeException ignored) { }
        setLocationRelativeTo(null);
        lastNormalBounds = getBounds();
    }

    private void saveWindowState() {
        try {
            Preferences prefs = Preferences.userNodeForPackage(MainWindow.class);
            boolean maximized = (getExtendedState() & Frame.MAXIMIZED_BOTH) != 0;
            Rectangle bounds = (!maximized && getWidth() >= getMinimumSize().width && getHeight() >= getMinimumSize().height)
                    ? getBounds() : lastNormalBounds;
            if (bounds != null) {
                prefs.putInt("window.x", bounds.x);
                prefs.putInt("window.y", bounds.y);
                prefs.putInt("window.w", bounds.width);
                prefs.putInt("window.h", bounds.height);
            }
            prefs.putBoolean("window.maximized", maximized);
        } catch (RuntimeException ignored) { }
    }

    private static List<Rectangle> usableScreenBounds() {
        List<Rectangle> result = new ArrayList<>();
        try {
            Toolkit tk = Toolkit.getDefaultToolkit();
            for (GraphicsDevice gd : GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices()) {
                GraphicsConfiguration gc = gd.getDefaultConfiguration();
                Rectangle b = gc.getBounds();
                Insets in = tk.getScreenInsets(gc);
                result.add(new Rectangle(b.x + in.left, b.y + in.top,
                        Math.max(200, b.width - in.left - in.right),
                        Math.max(200, b.height - in.top - in.bottom)));
            }
        } catch (HeadlessException ignored) { }
        return result;
    }

    /**
     * Clamps saved window bounds onto an available screen so unplugged monitors never leave the window off-screen.
     */
    static Rectangle clampBoundsToScreens(Rectangle saved, Dimension minimum, List<Rectangle> screens) {
        if (saved == null || screens == null || screens.isEmpty()) return null;
        int minW = minimum != null ? minimum.width : 800;
        int minH = minimum != null ? minimum.height : 500;
        Rectangle targetScreen = null;
        long bestArea = -1;
        for (Rectangle screen : screens) {
            Rectangle inter = saved.intersection(screen);
            long area = inter.isEmpty() ? 0 : (long) inter.width * inter.height;
            if (area > bestArea) {
                bestArea = area;
                targetScreen = screen;
            }
        }
        if (targetScreen == null || bestArea <= 0) {
            targetScreen = screens.get(0);
        }
        int w = Math.min(targetScreen.width, Math.max(minW, saved.width));
        int h = Math.min(targetScreen.height, Math.max(minH, saved.height));
        int x = bestArea > 0
                ? Math.max(targetScreen.x, Math.min(saved.x, targetScreen.x + targetScreen.width - w))
                : targetScreen.x + Math.max(0, (targetScreen.width - w) / 2);
        int y = bestArea > 0
                ? Math.max(targetScreen.y, Math.min(saved.y, targetScreen.y + targetScreen.height - h))
                : targetScreen.y + Math.max(0, (targetScreen.height - h) / 2);
        return new Rectangle(x, y, w, h);
    }

    private void installDashboard() {
        if (dashboard != null) dashboard.close();
        dashboard = new DashboardPanel(launcherActions, browserService); setContentPane(dashboard); revalidate(); repaint();
    }
    private void openDashboard() { SwingUtilities.invokeLater(() -> { setVisible(true); setState(Frame.NORMAL); toFront(); requestFocus(); }); }
    private Image loadIcon() {
        File custom = new File(GD.WORKING_DIR, "autoplug/system/icon.png");
        try { if (custom.isFile() && custom.length() > 0) { Image image = ImageIO.read(custom); if (image != null) return image; } }
        catch (Exception e) { AL.warn("Could not read the custom tray icon", e); }
        try (InputStream stream = getClass().getResourceAsStream("/autoplug-icon.png")) { return stream == null ? null : ImageIO.read(stream); }
        catch (Exception e) { AL.warn("Could not read the dashboard icon", e); return null; }
    }
}
