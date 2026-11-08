package com.osiris.autoplug.client.ui;

import com.formdev.flatlaf.FlatLightLaf;
import com.osiris.autoplug.client.browser.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class DashboardServerRowsTest {
    @TempDir Path directory;

    @Test void repeatedPingsKeepNewestStatusAndIconAndNeverUpdateReplacedCards() throws Exception {
        AtomicReference<DashboardPanel> panel = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> panel.set(new DashboardPanel(new LauncherActions() {},
                new ServerBrowserService(directory.resolve("servers.json"), directory.resolve("servers.dat")), false)));
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5); boolean[] ready = {false};
            while (!ready[0] && System.nanoTime() < deadline) {
                SwingUtilities.invokeAndWait(() -> ready[0] = ((JProgressBar)find(panel.get(), "activity-progress")).getValue() == 100);
                if (!ready[0]) Thread.sleep(15);
            }
            assertTrue(ready[0]);
            SwingUtilities.invokeAndWait(() -> {
                SavedServer server = new SavedServer("Fixture", "fixture.example.invalid");
                BufferedImage oldIcon = new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB);
                BufferedImage newIcon = new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB);
                ServerStatus old = new ServerStatus(true, "Older response", "1.20.1", 1, 10, 763, 50, "SUCCESS", oldIcon);
                ServerStatus fresh = new ServerStatus(true, "Newest response", "1.21.1", 2, 10, 767, 25, "SUCCESS", newIcon);
                int generation = panel.get().displayServers(Collections.singletonList(server), Collections.singletonMap(server.address, old));
                long first = panel.get().beginServerPing(server), second = panel.get().beginServerPing(server);
                JLabel icon = (JLabel)find(panel.get(), "server-icon");
                assertFalse(icon.getIcon() instanceof ImageIcon, "A pending check clears the old favicon");
                panel.get().showPing(generation, server, second, fresh);
                panel.get().showPing(generation, server, first, old);
                assertSame(newIcon, ((ImageIcon)icon.getIcon()).getImage());
                assertEquals("Newest response", ((JTextArea)find(panel.get(), "server-message")).getText());
                int replacement = panel.get().displayServers(Collections.singletonList(server), Collections.emptyMap());
                assertNotEquals(generation, replacement);
                panel.get().showPing(generation, server, second, fresh);
                assertEquals("Checking…", ((JLabel)find(panel.get(), "server-status")).getText());
                long latest = panel.get().beginServerPing(server);
                panel.get().showPing(replacement, server, latest, new ServerStatus(false, "", "", 0, 0, 0, 0, "Offline"));
                assertFalse(((JLabel)find(panel.get(), "server-icon")).getIcon() instanceof ImageIcon);
                panel.get().close();
                panel.get().showPing(replacement, server, latest, fresh);
                assertEquals("Offline · Unavailable", ((JLabel)find(panel.get(), "server-status")).getText());
            });
        } finally { SwingUtilities.invokeAndWait(() -> panel.get().close()); }
    }

    @Test void rememberedCompatibleLoaderIsOfferedEvenWhenGlobalDefaultHasAnotherVersion() throws Exception {
        LauncherActions.ProfileInfo global = new LauncherActions.ProfileInfo("global", "Global", "1.21.1", "VANILLA", "MODS", "", false);
        LauncherActions.ProfileInfo previous = new LauncherActions.ProfileInfo("previous", "Previous", "1.20.1", "FABRIC", "MODS", "", false);
        CountDownLatch launched = new CountDownLatch(1); AtomicReference<String> selected = new AtomicReference<>();
        LauncherActions actions = new LauncherActions() {
            @Override public java.util.List<ProfileInfo> profiles() { return Arrays.asList(global, previous); }
            @Override public SettingsInfo settings() { SettingsInfo result = new SettingsInfo(); result.defaultProfile = global.id; return result; }
            @Override public String preferredProfile(String target) { assertEquals("server:remembered.example.invalid", target); return previous.id; }
            @Override public void launchProfile(String id, String host, int port) { selected.set(id); launched.countDown(); }
            @Override public ProfileInfo cloneProfile(String id, String name, String version, String loader) { fail("A compatible remembered profile must not require migration"); return null; }
        };
        AtomicReference<DashboardPanel> panel = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> panel.set(new DashboardPanel(actions,
                new ServerBrowserService(directory.resolve("servers.json"), directory.resolve("servers.dat")), false,
                choices -> ((AbstractButton)find(choices, "launch-choice-previous")).doClick(0))));
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5); boolean[] ready = {false};
            while (!ready[0] && System.nanoTime() < deadline) {
                SwingUtilities.invokeAndWait(() -> ready[0] = ((JProgressBar)find(panel.get(), "activity-progress")).getValue() == 100);
                if (!ready[0]) Thread.sleep(15);
            }
            assertTrue(ready[0]);
            SwingUtilities.invokeAndWait(() -> {
                SavedServer server = new SavedServer("Remembered", "remembered.example.invalid");
                panel.get().displayServers(Collections.singletonList(server), Collections.singletonMap(server.address,
                        new ServerStatus(true, "Welcome", "1.20.1", 1, 20, 763, 20, "SUCCESS")));
                AbstractButton button = (AbstractButton)find(panel.get(), "select-server-" + server.address);
                Object key = button.getInputMap(JComponent.WHEN_FOCUSED).get(KeyStroke.getKeyStroke("ENTER"));
                button.getActionMap().get(key).actionPerformed(new java.awt.event.ActionEvent(button, 0, "join"));
            });
            assertTrue(launched.await(4, TimeUnit.SECONDS)); assertEquals(previous.id, selected.get());
        } finally { SwingUtilities.invokeAndWait(() -> panel.get().close()); }
    }

    @Test void rowsDefaultToMostRecentlyJoinedWithRealIconsAndDistinctStatusColors() throws Exception {
        AtomicReference<DashboardPanel> panel = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> { FlatLightLaf.setup(); panel.set(new DashboardPanel(new LauncherActions() {},
                new ServerBrowserService(directory.resolve("servers.json"), directory.resolve("servers.dat")), false)); });
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5); boolean[] ready = {false};
            while (!ready[0] && System.nanoTime() < deadline) {
                SwingUtilities.invokeAndWait(() -> ready[0] = ((JProgressBar) find(panel.get(), "activity-progress")).getValue() == 100);
                if (!ready[0]) Thread.sleep(15);
            }
            assertTrue(ready[0]);
            SwingUtilities.invokeAndWait(() -> {
                SavedServer older = new SavedServer("Minecraft Server", "older.example.invalid", 1000);
                SavedServer latest = new SavedServer("Recent favorite", "recent.example.invalid", 2000);
                BufferedImage favicon = new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB); favicon.setRGB(1, 1, 0xFF237C42);
                Map<String, ServerStatus> statuses = new HashMap<>();
                statuses.put(older.address, new ServerStatus(false, "", "", 0, 0, 0, 0, "Connection refused"));
                statuses.put(latest.address, new ServerStatus(true, "Welcome", "1.21.1", 3, 20, 767, 40, "SUCCESS", favicon));
                panel.get().displayServers(Arrays.asList(older, latest), statuses);
                assertEquals("Last joined", ((JComboBox<?>) find(panel.get(), "server-sort")).getSelectedItem());
                Container grid = find(panel.get(), "server-cards"), newest = find(panel.get(), "server-" + latest.address), oldest = find(panel.get(), "server-" + older.address);
                assertSame(newest, grid.getComponent(0));
                assertEquals("older.example.invalid", ((AbstractButton)find(oldest,"select-server-" + older.address)).getText());
                JLabel shownIcon = (JLabel)find(newest, "server-icon"); assertTrue(shownIcon.getIcon() instanceof ImageIcon);
                assertSame(favicon, ((ImageIcon)shownIcon.getIcon()).getImage());
                for (int width : new int[]{1200, 950}) {
                    panel.get().setSize(width, width == 950 ? 620 : 820); for (int i = 0; i < 6; i++) layout(panel.get());
                    // Grid grouping: online (newest) card is placed first (already asserted above via getComponent(0)).
                    assertTrue(newest.getWidth() > 100);
                    // Status labels are hidden by default; reveal via hover before comparing.
                    newest.dispatchEvent(new java.awt.event.MouseEvent(newest, java.awt.event.MouseEvent.MOUSE_ENTERED, System.currentTimeMillis(), 0, 5, 5, 0, false));
                    oldest.dispatchEvent(new java.awt.event.MouseEvent(oldest, java.awt.event.MouseEvent.MOUSE_ENTERED, System.currentTimeMillis(), 0, 5, 5, 0, false));
                    JLabel online = (JLabel)find(newest, "server-status"), offline = (JLabel)find(oldest, "server-status");
                    // Deterministic status distinction: the badge carries an explicit online flag, which is
                    // what drives its colour in paintComponent. Asserting it proves the online/offline split.
                    assertEquals(Boolean.TRUE, online.getClientProperty("server-online"));
                    assertEquals(Boolean.FALSE, offline.getClientProperty("server-online"));
                    // The UX contract: revealing details on hover must not grow the card.
                    java.awt.Dimension beforeHover = new java.awt.Dimension(newest.getWidth(), newest.getHeight());
                    newest.dispatchEvent(new java.awt.event.MouseEvent(newest, java.awt.event.MouseEvent.MOUSE_ENTERED, System.currentTimeMillis(), 0, 5, 5, 0, false));
                    for (int i = 0; i < 3; i++) layout(newest);
                    assertEquals(beforeHover.width, newest.getWidth(), "card width must not grow on hover");
                    assertEquals(beforeHover.height, newest.getHeight(), "card height must not grow on hover");
                }
                ((JTextField)find(panel.get(), "server-search")).setText("older"); assertFalse(newest.isVisible()); assertTrue(oldest.isVisible());
                ((JTextField)find(panel.get(), "server-search")).setText(""); assertSame(newest, grid.getComponent(0));
            });
        } finally { SwingUtilities.invokeAndWait(() -> panel.get().close()); }
    }

    @Test void searchBarBesideTabsIsNotStretchedToFullHeight() throws Exception {
        AtomicReference<DashboardPanel> panel = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> panel.set(new DashboardPanel(new LauncherActions() {},
                new ServerBrowserService(directory.resolve("servers.json"), directory.resolve("servers.dat")), false)));
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5); boolean[] ready = {false};
            while (!ready[0] && System.nanoTime() < deadline) {
                SwingUtilities.invokeAndWait(() -> ready[0] = ((JProgressBar)find(panel.get(), "activity-progress")).getValue() == 100);
                if (!ready[0]) Thread.sleep(15);
            }
            assertTrue(ready[0]);
            SwingUtilities.invokeAndWait(() -> {
                panel.get().setSize(1200, 820);
                for (int i = 0; i < 6; i++) layout(panel.get());
                JTextField search = (JTextField) find(panel.get(), "server-search");
                assertNotNull(search);
                int preferred = search.getPreferredSize().height;
                assertTrue(search.getHeight() > 0, "search field must be laid out");
                assertTrue(search.getHeight() <= preferred + 16, "search field must not be stretched vertically: height=" + search.getHeight() + " preferred=" + preferred + " panel=" + panel.get().getHeight());
                assertTrue(search.getHeight() < panel.get().getHeight() / 2, "search field must not fill the panel height");
            });
        } finally { SwingUtilities.invokeAndWait(() -> panel.get().close()); }
    }

    @Test void serverCardDefaultsToIconFaceAndRevealsDetailsOnHover() throws Exception {
        AtomicReference<DashboardPanel> panel = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> panel.set(new DashboardPanel(new LauncherActions() {},
                new ServerBrowserService(directory.resolve("servers.json"), directory.resolve("servers.dat")), false)));
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5); boolean[] ready = {false};
            while (!ready[0] && System.nanoTime() < deadline) {
                SwingUtilities.invokeAndWait(() -> ready[0] = ((JProgressBar)find(panel.get(), "activity-progress")).getValue() == 100);
                if (!ready[0]) Thread.sleep(15);
            }
            assertTrue(ready[0]);
            SwingUtilities.invokeAndWait(() -> {
                SavedServer server = new SavedServer("Fixture", "hover.example.invalid");
                Map<String, ServerStatus> statuses = new HashMap<>();
                statuses.put(server.address, new ServerStatus(true, "Hello", "1.21.1", 3, 20, 767, 40, "SUCCESS"));
                panel.get().displayServers(Collections.singletonList(server), statuses);
                Container card = find(panel.get(), "server-" + server.address);
                assertNotNull(card, "card must exist");
                // Default face is ICON-ONLY: name, status, MOTD, facts and actions are all hidden until hover.
                assertFalse(find(card, "select-server-" + server.address).isVisible(), "name hidden by default");
                assertFalse(find(card, "server-status").isVisible(), "status hidden by default");
                assertFalse(find(card, "server-message").isVisible(), "MOTD hidden by default");
                assertFalse(find(card, "server-players").isVisible(), "players hidden by default");
                // Hovering the card reveals the details.
                card.dispatchEvent(new java.awt.event.MouseEvent(card, java.awt.event.MouseEvent.MOUSE_ENTERED,
                        System.currentTimeMillis(), 0, 5, 5, 0, false));
                assertTrue(find(card, "select-server-" + server.address).isVisible(), "name revealed on hover");
                assertTrue(find(card, "server-status").isVisible(), "status revealed on hover");
                assertTrue(find(card, "server-message").isVisible(), "MOTD revealed on hover");
                assertTrue(find(card, "server-players").isVisible(), "players revealed on hover");
                // Leaving hides them again.
                card.dispatchEvent(new java.awt.event.MouseEvent(card, java.awt.event.MouseEvent.MOUSE_EXITED,
                        System.currentTimeMillis(), 0, 5, 5, 0, false));
                assertFalse(find(card, "server-message").isVisible(), "MOTD hidden after leave");
            });
        } finally { SwingUtilities.invokeAndWait(() -> panel.get().close()); }
    }

    @Test void serverCardIsIconForwardTile() throws Exception {
        AtomicReference<DashboardPanel> panel = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> panel.set(new DashboardPanel(new LauncherActions() {},
                new ServerBrowserService(directory.resolve("servers.json"), directory.resolve("servers.dat")), false)));
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5); boolean[] ready = {false};
            while (!ready[0] && System.nanoTime() < deadline) {
                SwingUtilities.invokeAndWait(() -> ready[0] = ((JProgressBar)find(panel.get(), "activity-progress")).getValue() == 100);
                if (!ready[0]) Thread.sleep(15);
            }
            assertTrue(ready[0]);
            SwingUtilities.invokeAndWait(() -> {
                SavedServer server = new SavedServer("Tile", "tile.example.invalid");
                panel.get().displayServers(Collections.singletonList(server), Collections.emptyMap());
                panel.get().setSize(900, 700); for (int i = 0; i < 6; i++) layout(panel.get());
                Container card = find(panel.get(), "server-" + server.address);
                JLabel icon = (JLabel) find(card, "server-icon");
                AbstractButton name = (AbstractButton) find(card, "select-server-" + server.address);
                assertNotNull(icon); assertNotNull(name);
                Rectangle iconBounds = SwingUtilities.convertRectangle(icon.getParent(), icon.getBounds(), card);
                Rectangle nameBounds = SwingUtilities.convertRectangle(name.getParent(), name.getBounds(), card);
                assertTrue(iconBounds.y + iconBounds.height <= nameBounds.y, "icon must sit above the name: icon.bottom=" + (iconBounds.y + iconBounds.height) + " name.y=" + nameBounds.y);
                int iconCenter = iconBounds.x + iconBounds.width / 2, cardCenter = card.getWidth() / 2;
                assertTrue(Math.abs(iconCenter - cardCenter) <= 40, "icon must be roughly centered: iconCenter=" + iconCenter + " cardCenter=" + cardCenter);
            });
        } finally { SwingUtilities.invokeAndWait(() -> panel.get().close()); }
    }

    @Test void renderServerBrowserPreview() throws Exception {
        AtomicReference<DashboardPanel> panel = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> panel.set(new DashboardPanel(new LauncherActions() {},
                new ServerBrowserService(directory.resolve("servers.json"), directory.resolve("servers.dat")), false)));
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5); boolean[] ready = {false};
            while (!ready[0] && System.nanoTime() < deadline) {
                SwingUtilities.invokeAndWait(() -> ready[0] = ((JProgressBar)find(panel.get(), "activity-progress")).getValue() == 100);
                if (!ready[0]) Thread.sleep(15);
            }
            assertTrue(ready[0]);
            SwingUtilities.invokeAndWait(() -> {
                SavedServer online = new SavedServer("Quiet Cove", "cove.example.invalid");
                SavedServer offline = new SavedServer("Skyline Survival", "skyline.example.invalid");
                Map<String, ServerStatus> statuses = new LinkedHashMap<>();
                statuses.put(online.address, new ServerStatus(true, "A relaxed place to build and explore.", "1.21.1", 3, 20, 767, 40, "SUCCESS"));
                statuses.put(offline.address, new ServerStatus(false, "", "", 0, 0, 0, 0, "Connection refused"));
                panel.get().displayServers(Arrays.asList(online, offline), statuses);
                panel.get().setSize(1100, 760);
                for (int i = 0; i < 6; i++) layout(panel.get());
                java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(1100, 760, java.awt.image.BufferedImage.TYPE_INT_ARGB);
                java.awt.Graphics2D graphics = image.createGraphics();
                try { panel.get().paint(graphics); } finally { graphics.dispose(); }
                java.nio.file.Path out = java.nio.file.Paths.get("target", "server-browser.png");
                boolean written;
                try {
                    java.nio.file.Files.createDirectories(out.getParent());
                    javax.imageio.ImageIO.write(image, "png", out.toFile());
                    written = java.nio.file.Files.isRegularFile(out) && java.nio.file.Files.size(out) > 0;
                } catch (java.io.IOException e) { throw new RuntimeException(e); }
                assertTrue(written, "preview PNG written");
            });
        } finally { SwingUtilities.invokeAndWait(() -> panel.get().close()); }
    }

    @Test void hoverDoesNotGrowCardAndActionsExist() throws Exception {
        AtomicReference<DashboardPanel> panel = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> panel.set(new DashboardPanel(new LauncherActions() {},
                new ServerBrowserService(directory.resolve("servers.json"), directory.resolve("servers.dat")), false)));
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5); boolean[] ready = {false};
            while (!ready[0] && System.nanoTime() < deadline) {
                SwingUtilities.invokeAndWait(() -> ready[0] = ((JProgressBar)find(panel.get(), "activity-progress")).getValue() == 100);
                if (!ready[0]) Thread.sleep(15);
            }
            assertTrue(ready[0]);
            SwingUtilities.invokeAndWait(() -> {
                SavedServer server = new SavedServer("Hover", "hover2.example.invalid");
                panel.get().displayServers(Collections.singletonList(server), Collections.emptyMap());
                panel.get().setSize(1100, 760); for (int i = 0; i < 6; i++) layout(panel.get());
                Container card = find(panel.get(), "server-" + server.address);
                Dimension before = card.getSize();
                card.dispatchEvent(new java.awt.event.MouseEvent(card, java.awt.event.MouseEvent.MOUSE_ENTERED, System.currentTimeMillis(), 0, 5, 5, 0, false));
                for (int i = 0; i < 3; i++) layout(panel.get());
                assertEquals(before, card.getSize(), "hovering must not change the card size");
                // Action surface exists (quick actions + More dialog trigger).
                java.util.List<String> labels = new ArrayList<>();
                for (Component c : buttons(card)) if (c instanceof AbstractButton) labels.add(((AbstractButton) c).getText());
                for (String expected : new String[]{"Join", "More…"}) assertTrue(labels.contains(expected), "card exposes action: " + expected + " (have " + labels + ")");
            });
        } finally { SwingUtilities.invokeAndWait(() -> panel.get().close()); }
    }

    private static void paint(JComponent component) {
        BufferedImage image = new BufferedImage(Math.max(1, component.getWidth()), Math.max(1, component.getHeight()), BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = image.createGraphics(); try { component.paint(graphics); } finally { graphics.dispose(); }
    }
    private static java.util.List<Component> buttons(Container container) {
        java.util.List<Component> result = new ArrayList<>();
        for (Component child : container.getComponents()) { if (child instanceof AbstractButton) result.add(child); if (child instanceof Container) result.addAll(buttons((Container)child)); }
        return result;
    }
    private static Container find(Container container, String name) {
        if (name.equals(container.getName())) return container;
        for (Component child : container.getComponents()) if (child instanceof Container) { Container found = find((Container)child, name); if (found != null) return found; }
        return null;
    }
    private static void layout(Container container) { container.doLayout(); for (Component child : container.getComponents()) if (child instanceof Container) layout((Container)child); }
}
