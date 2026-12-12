package com.osiris.autoplug.client.ui;

import com.formdev.flatlaf.FlatLightLaf;
import com.formdev.flatlaf.FlatDarkLaf;
import com.osiris.autoplug.client.browser.ServerBrowserService;
import com.osiris.autoplug.client.browser.SavedServer;
import com.osiris.autoplug.client.browser.ServerStatus;
import com.osiris.autoplug.client.ui.LauncherActions.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import static org.junit.jupiter.api.Assertions.*;

class DashboardPanelTest {
    @TempDir Path directory;

    @Test void firstLaunchUtilitySummaryAndActionsFitCompactProfilesPage() throws Exception {
        String summary = "Client utility mods install on first launch: Fabric API, Sodium, Entity Culling, ImmediatelyFast and Mod Menu, with required libraries. Exact-version availability is checked before launch.";
        ProfileInfo profile = new ProfileInfo("fabric", "Default (FABRIC)", "1.21.1", "FABRIC", "MODS", directory.toString(), false, summary, true);
        LauncherActions actions = new LauncherActions() { @Override public List<ProfileInfo> profiles() { return Collections.singletonList(profile); } };
        AtomicReference<DashboardPanel> panel = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> { FlatLightLaf.setup(); panel.set(new DashboardPanel(actions,
                new ServerBrowserService(directory.resolve("servers.json"), directory.resolve("servers.dat")), false)); });
        try {
            awaitUi(() -> ((JProgressBar)findNamed(panel.get(), "activity-progress")).getValue() == 100);
            SwingUtilities.invokeAndWait(() -> {
                findButton(panel.get(), "Profiles").doClick(0);
                assertNotNull(findNamed(panel.get(), "profile-fabric"), "Profile icon tile rendered in grid view");
                ((AbstractButton)findNamed(panel.get(), "profile-view-mode")).doClick(0);
                ((JTable)findNamed(panel.get(), "profile-table")).setRowSelectionInterval(0, 0);
            });
            awaitUi(() -> ((JTextArea)findNamed(panel.get(), "profile-details")).getText().contains("No mods added yet."));
            SwingUtilities.invokeAndWait(() -> {
                panel.get().setSize(950, 620); for (int i = 0; i < 8; i++) layout(panel.get());
                JTextArea details = (JTextArea)findNamed(panel.get(), "profile-details");
                assertEquals(0, details.getCaretPosition(), "The background empty-collection note must not hide the beginning");
                assertTrue(details.getText().contains(summary)); assertTrue(details.getText().contains("Ready to launch"));
                JViewport viewport = (JViewport)SwingUtilities.getAncestorOfClass(JViewport.class, details);
                try {
                    Rectangle first = details.modelToView(0), last = details.modelToView(details.getDocument().getLength());
                    assertTrue(viewport.getViewRect().contains(first), "Directory and readiness remain visible");
                    assertTrue(viewport.getViewRect().contains(last), "The complete first-launch summary and empty-collection note fit");
                } catch (javax.swing.text.BadLocationException e) { throw new AssertionError(e); }
                assertTrue(findNamed(panel.get(), "profile-table").getHeight() >= 100, "Profile list remains useful");
                for (String label : new String[]{"Launch client", "Add JAR", "Modrinth", "CurseForge", "AutoPlug mods"}) {
                    AbstractButton action = findButton(panel.get(), label);
                    Rectangle bounds = SwingUtilities.convertRectangle(action.getParent(), action.getBounds(), panel.get());
                    assertTrue(bounds.x >= 0 && bounds.y >= 0 && bounds.width > 0 && bounds.height > 0
                            && bounds.x + bounds.width <= 950 && bounds.y + bounds.height <= 620, label + " stays visible");
                }
            });
        } finally { SwingUtilities.invokeAndWait(() -> panel.get().close()); }
    }

    @Test void progressKeepsLiveStepThroughOtherRefreshAndReleasesSubscriptions() throws Exception {
        AtomicReference<Consumer<String>> listener = new AtomicReference<>();
        AtomicReference<Consumer<Integer>> measured = new AtomicReference<>();
        CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicInteger settingsCalls = new AtomicInteger();
        LauncherActions actions = new LauncherActions() {
            @Override public void onProgress(Consumer<String> callback) { listener.set(callback); }
            @Override public void onProgressValue(Consumer<Integer> callback) { measured.set(callback); }
            @Override public SettingsInfo settings() { SettingsInfo result = new SettingsInfo(); result.account = "Account " + settingsCalls.incrementAndGet(); return result; }
            @Override public void addArtifact(String id, String path, String project) throws Exception { started.countDown(); assertTrue(release.await(4, TimeUnit.SECONDS)); }
        };
        AtomicReference<DashboardPanel> panel = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> panel.set(new DashboardPanel(actions, new ServerBrowserService(directory.resolve("servers.json"), directory.resolve("servers.dat")), false)));
        try {
            awaitUi(() -> ((JProgressBar) findNamed(panel.get(), "activity-progress")).getValue() == 100);
            SwingUtilities.invokeAndWait(() -> panel.get().importArtifact(new ProfileInfo("test", "Test", "1.21.1", "VANILLA", "MODS", "", false), "example.jar", ""));
            assertTrue(started.await(4, TimeUnit.SECONDS));
            listener.get().accept("Resolving libraries https://example.invalid/library.jar");
            awaitUi(() -> containsText(panel.get(), "Resolving libraries"));
            SwingUtilities.invokeAndWait(() -> {
                assertFalse(((JProgressBar) findNamed(panel.get(), "activity-progress")).isIndeterminate());
                assertTrue(((JProgressBar) findNamed(panel.get(), "activity-progress")).getValue() < 100);
                assertEquals("https://example.invalid/library.jar", ((JTextField) findNamed(panel.get(), "download-source")).getText());
                findButton(panel.get(), "Reload").doClick();
            });
            awaitUi(() -> containsText(panel.get(), "Account 2"));
            SwingUtilities.invokeAndWait(() -> assertTrue(containsText(panel.get(), "Resolving libraries")));
            measured.get().accept(37);
            awaitUi(() -> ((JProgressBar) findNamed(panel.get(), "activity-progress")).getToolTipText().contains("Current step: 37%"));
            AtomicInteger beforeRefresh = new AtomicInteger();
            SwingUtilities.invokeAndWait(() -> {
                assertFalse(((JProgressBar) findNamed(panel.get(), "activity-progress")).isIndeterminate());
                beforeRefresh.set(((JProgressBar) findNamed(panel.get(), "activity-progress")).getValue());
                findButton(panel.get(), "Reload").doClick();
            });
            awaitUi(() -> containsText(panel.get(), "Account 3"));
            SwingUtilities.invokeAndWait(() -> {
                JProgressBar bar = (JProgressBar) findNamed(panel.get(), "activity-progress");
                assertFalse(bar.isIndeterminate()); assertTrue(bar.getValue() >= beforeRefresh.get()); assertTrue(bar.getValue() < 100);
            });
            release.countDown(); awaitUi(() -> ((JProgressBar) findNamed(panel.get(), "activity-progress")).getValue() == 100);
            Consumer<String> stale = listener.get();
            SwingUtilities.invokeAndWait(() -> panel.get().close()); assertNull(listener.get()); assertNull(measured.get());
            stale.accept("Should not appear");
            SwingUtilities.invokeAndWait(() -> assertFalse(containsText(panel.get(), "Should not appear")));
        } finally { release.countDown(); SwingUtilities.invokeAndWait(() -> panel.get().close()); }
    }

    @Test void navigationAndSettingsReflowWithoutDiscardingEdits() throws Exception {
        AtomicReference<DashboardPanel> panel = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> panel.set(new DashboardPanel(new LauncherActions() {}, new ServerBrowserService(directory.resolve("servers.json"), directory.resolve("servers.dat")), false)));
        try {
            awaitUi(() -> ((JProgressBar) findNamed(panel.get(), "activity-progress")).getValue() == 100);
            SwingUtilities.invokeAndWait(() -> {
                for (String view : new String[]{"Server Browser", "Worlds", "Discover", "Profiles", "Server Manager", "Settings"}) {
                    findButton(panel.get(), view).doClick();
                    assertEquals(view, ((JLabel) findNamed(panel.get(), "navigation-title")).getText());
                    assertTrue(findNamed(panel.get(), "page-" + view).isVisible());
                }
                panel.get().setSize(1200, 820); for (int i = 0; i < 3; i++) layout(panel.get());
                Container grid = findNamed(panel.get(), "responsive-settings");
                assertEquals(grid.getComponent(0).getY(), grid.getComponent(1).getY());
                assertTrue(grid.getComponent(1).getX() > grid.getComponent(0).getX());
                assertFalse(findNamed(panel.get(), "advanced-runtime-fields").isVisible());
                findButton(panel.get(), "Advanced").doClick();
                assertTrue(findNamed(panel.get(), "advanced-runtime-fields").isVisible());
                JTextField runtime = findTextField(findNamed(panel.get(), "advanced-runtime-fields")); runtime.setText("/chosen/java");
                panel.get().setSize(950, 620); for (int i = 0; i < 3; i++) layout(panel.get());
                assertEquals(grid.getComponent(0).getX(), grid.getComponent(1).getX());
                assertTrue(grid.getComponent(1).getY() >= grid.getComponent(0).getHeight());
                assertTrue(runtime.getWidth() >= 80); assertEquals("/chosen/java", runtime.getText());
                assertNotNull(findButton(panel.get(), "Save settings"));
                AbstractButton importer = findAccessibleButton(panel.get(), "Import Minecraft");
                assertNotNull(importer); assertNotNull(importer.getIcon()); assertEquals("Import Minecraft", importer.getToolTipText());
            });
        } finally { SwingUtilities.invokeAndWait(() -> panel.get().close()); }
    }

    @Test void settingsMeasurementSurvivesChildLayoutInvalidation() throws Exception {
        AtomicReference<DashboardPanel> panel = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> panel.set(new DashboardPanel(new LauncherActions() {}, new ServerBrowserService(directory.resolve("servers.json"), directory.resolve("servers.dat")), false)));
        try {
            awaitUi(() -> ((JProgressBar) findNamed(panel.get(), "activity-progress")).getValue() == 100);
            SwingUtilities.invokeAndWait(() -> {
                findButton(panel.get(), "Settings").doClick();
                findButton(panel.get(), "Advanced").doClick();
                Container responsive = findNamed(panel.get(), "responsive-settings");
                JScrollPane scroll = (JScrollPane) SwingUtilities.getAncestorOfClass(JScrollPane.class, responsive);
                for (Container group : new Container[]{findNamed(panel.get(), "settings-account"), findNamed(panel.get(), "settings-defaults"), findNamed(panel.get(), "settings-advanced"), (Container) responsive.getComponent(1)}) {
                    AtomicBoolean invalidated = new AtomicBoolean();
                    // Wrapped text can synchronously invalidate an ancestor while Swing measures it.
                    // Force that lifecycle event once, including in headless CI.
                    JTextArea wrapped = new JTextArea("A wrapped text measurement invalidates its containing layout.") {
                        @Override public Dimension getPreferredSize() {
                            if (getParent() != null && invalidated.compareAndSet(false, true)) {
                                LayoutManager manager = getParent().getLayout();
                                if (manager instanceof LayoutManager2) ((LayoutManager2) manager).invalidateLayout(getParent());
                            }
                            return super.getPreferredSize();
                        }
                    };
                    wrapped.setLineWrap(true); group.add(wrapped);
                    scroll.setSize(620, 350); scroll.doLayout();
                    assertTrue(invalidated.get(), "Regression must actually invalidate during measurement");
                    assertTrue(responsive.getPreferredSize().height > 0);
                    group.remove(wrapped);
                }
            });
        } finally { SwingUtilities.invokeAndWait(() -> panel.get().close()); }
    }

    @Test void serverCardJoinKeepsAddressThroughRefreshDuringDefaultPreparation() throws Exception {
        CountDownLatch preparing = new CountDownLatch(1), release = new CountDownLatch(1), launched = new CountDownLatch(1);
        AtomicBoolean prepared = new AtomicBoolean(); AtomicReference<List<String>> request = new AtomicReference<>();
        ProfileInfo client = new ProfileInfo("ready", "Default", "1.21.1", "VANILLA", "MODS", "", false);
        LauncherActions actions = new LauncherActions() {
            @Override public SettingsInfo settings() { SettingsInfo s = new SettingsInfo(); s.authenticated = true; s.account = "Alex (Microsoft)"; return s; }
            @Override public List<ProfileInfo> profiles() { return prepared.get() ? Arrays.asList(client) : Collections.emptyList(); }
            @Override public ProfileInfo ensureDefaultProfiles(String version) throws Exception {
                assertFalse(SwingUtilities.isEventDispatchThread()); assertEquals("1.21.1", version);
                preparing.countDown(); assertTrue(release.await(4, TimeUnit.SECONDS)); prepared.set(true); return client;
            }
            @Override public void launchProfile(String id, String host, int port) {
                assertFalse(SwingUtilities.isEventDispatchThread()); request.set(Arrays.asList(id, host, String.valueOf(port))); launched.countDown();
            }
        };
        SavedServer first = new SavedServer("Same name", "first.example.invalid:25566"), second = new SavedServer("Same name", "second.example.invalid:25567");
        Map<String, ServerStatus> statuses = new LinkedHashMap<>(); statuses.put(first.address, onlineStatus("First", "1.21.1")); statuses.put(second.address, onlineStatus("Second", "1.21.1"));
        AtomicReference<DashboardPanel> panel = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> panel.set(new DashboardPanel(actions, new ServerBrowserService(directory.resolve("servers.json"), directory.resolve("servers.dat")), false,
                choices -> ((AbstractButton)findNamed(choices, "launch-choice-ready")).doClick())));
        try {
            awaitUi(() -> ((JProgressBar) findNamed(panel.get(), "activity-progress")).getValue() == 100);
            SwingUtilities.invokeAndWait(() -> {
                panel.get().displayServers(Arrays.asList(first, second), statuses);
                findButton(findNamed(panel.get(), "server-" + first.address), "Join").doClick();
            });
            assertTrue(preparing.await(4, TimeUnit.SECONDS));
            SwingUtilities.invokeAndWait(() -> {
                panel.get().displayServers(Arrays.asList(second, first), statuses);
                ((AbstractButton) findNamed(panel.get(), "select-server-" + second.address)).doClick();
            });
            release.countDown(); assertTrue(launched.await(4, TimeUnit.SECONDS));
            assertEquals(Arrays.asList("ready", "first.example.invalid", "25566"), request.get());
        } finally { release.countDown(); SwingUtilities.invokeAndWait(() -> panel.get().close()); }
    }

    @Test void serverCardsRejectStalePingsAndKeepCurrentVersionForKeyboardJoin() throws Exception {
        CountDownLatch launched = new CountDownLatch(1); AtomicReference<String> launchedProfile = new AtomicReference<>();
        LauncherActions actions = new LauncherActions() {
            @Override public SettingsInfo settings() { SettingsInfo s = new SettingsInfo(); s.authenticated = true; s.account = "Alex (Microsoft)"; return s; }
            @Override public List<ProfileInfo> profiles() { return Arrays.asList(
                    new ProfileInfo("newer", "Newer", "1.21.1", "VANILLA", "MODS", "", false),
                    new ProfileInfo("older", "Older", "1.20.1", "VANILLA", "MODS", "", false)); }
            @Override public void launchProfile(String id, String host, int port) { launchedProfile.set(id); launched.countDown(); }
        };
        SavedServer first = new SavedServer("First", "first.example.invalid"), removed = new SavedServer("Removed", "removed.example.invalid");
        AtomicReference<DashboardPanel> panel = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> panel.set(new DashboardPanel(actions, new ServerBrowserService(directory.resolve("servers.json"), directory.resolve("servers.dat")), false,
                choices -> ((AbstractButton)findNamed(choices, "launch-choice-older")).doClick())));
        try {
            awaitUi(() -> ((JProgressBar) findNamed(panel.get(), "activity-progress")).getValue() == 100);
            SwingUtilities.invokeAndWait(() -> {
                int oldGeneration = panel.get().displayServers(Arrays.asList(first, removed), Collections.emptyMap());
                assertTrue(containsText(findNamed(panel.get(), "server-" + first.address), "Checking…"));
                int generation = panel.get().displayServers(Arrays.asList(first), Collections.emptyMap());
                panel.get().showPing(generation, first, onlineStatus("Current message", "1.20.1"));
                panel.get().showPing(oldGeneration, first, onlineStatus("Stale message", "1.21.1"));
                panel.get().showPing(oldGeneration, removed, onlineStatus("Removed result", "1.21.1"));
                Container card = findNamed(panel.get(), "server-" + first.address);
                assertTrue(containsText(card, "Current message")); assertTrue(containsText(card, "1.20.1"));
                assertFalse(containsText(card, "Stale message")); assertNull(findNamed(panel.get(), "server-" + removed.address));
                AbstractButton select = (AbstractButton) findNamed(card, "select-server-" + first.address);
                Object binding = select.getInputMap(JComponent.WHEN_FOCUSED).get(KeyStroke.getKeyStroke("ENTER"));
                assertNotNull(binding); select.getActionMap().get(binding).actionPerformed(new java.awt.event.ActionEvent(select, 0, "keyboard"));
            });
            assertTrue(launched.await(4, TimeUnit.SECONDS)); assertEquals("older", launchedProfile.get());
        } finally { SwingUtilities.invokeAndWait(() -> panel.get().close()); }
    }

    @Test void serverCardsReflowFilterAndDisplayLiteralTextWithoutLosingControls() throws Exception {
        AtomicReference<DashboardPanel> panel = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> { FlatLightLaf.setup(); panel.set(new DashboardPanel(new LauncherActions() {}, new ServerBrowserService(directory.resolve("servers.json"), directory.resolve("servers.dat")), false)); });
        try {
            awaitUi(() -> ((JProgressBar) findNamed(panel.get(), "activity-progress")).getValue() == 100);
            SwingUtilities.invokeAndWait(() -> {
                SavedServer first = new SavedServer("<html><b>Literal 雪</b> — A very long Minecraft favorite name", "first.example.invalid"), second = new SavedServer("Other", "second.example.invalid");
                Map<String, ServerStatus> statuses = new LinkedHashMap<>();
                statuses.put(first.address, onlineStatus("<html><img src='https://example.invalid/not-a-logo'>\nWelcome 雪", "Paper 1.21.1"));
                statuses.put(second.address, new ServerStatus(false, "", "", 0, 0, 0, 0, "Connection refused"));
                panel.get().displayServers(Arrays.asList(first, second), statuses);
                Container firstCard = findNamed(panel.get(), "server-" + first.address), secondCard = findNamed(panel.get(), "server-" + second.address);
                AbstractButton title = (AbstractButton) findNamed(firstCard, "select-server-" + first.address);
                assertEquals(first.name, title.getText()); assertNull(title.getClientProperty(javax.swing.plaf.basic.BasicHTML.propertyKey));
                // Icon-only default face: details live in the component tree but are hidden until hover.
                assertTrue(containsText(firstCard, "<html><img"));
                assertTrue(containsText(firstCard, "Players: 12 / 40"));
                assertTrue(containsText(secondCard, "Unavailable")); assertTrue(containsText(secondCard, "Connection refused"));
                assertTrue(containsText(secondCard, "Latency: —"));
                for (String action : new String[]{"Ping selected", "Copy address", "Edit server", "Remove"}) {
                    AbstractButton button = findAccessibleButton(firstCard, action); assertNotNull(button); assertNotNull(button.getIcon()); assertTrue(button.isFocusable());
                }
                panel.get().setSize(1200, 820); for (int i = 0; i < 5; i++) layout(panel.get());
                // Grid layout: cards may share a row (same Y, different X) OR stack (same X, later Y).
                assertTrue(firstCard.getY() != secondCard.getY() || firstCard.getX() != secondCard.getX());
                ((AbstractButton) findNamed(secondCard, "select-server-" + second.address)).doClick();
                ((JComboBox<?>) findNamed(panel.get(), "server-sort")).setSelectedItem("Name");
                assertTrue(((AbstractButton) findNamed(secondCard, "select-server-" + second.address)).isSelected());
                panel.get().setSize(950, 620); for (int i = 0; i < 5; i++) layout(panel.get());
                // Cards must not overlap in the grid at narrower widths.
                java.awt.Rectangle a = firstCard.getBounds(), b = secondCard.getBounds();
                assertFalse(a.intersects(b), "grid cards must not overlap");
                // Switch to List view and verify all inline actions fit within the row at 950px width.
                ((AbstractButton) findNamed(panel.get(), "server-view-mode")).doClick();
                for (int i = 0; i < 5; i++) layout(panel.get());
                for (String action : new String[]{"Join", "Ping selected", "Copy address", "Edit server", "Remove"}) {
                    AbstractButton button = findAccessibleButton(firstCard, action);
                    Rectangle bounds = SwingUtilities.convertRectangle(button.getParent(), button.getBounds(), firstCard);
                    assertTrue(bounds.width > 0 && bounds.x >= 0 && bounds.x + bounds.width <= firstCard.getWidth(), action + " must fit within its row");
                }
                JTextField search = (JTextField) findNamed(panel.get(), "server-search"); search.setText("first.example");
                assertTrue(firstCard.isVisible()); assertFalse(secondCard.isVisible()); assertTrue(title.isSelected());
                search.setText("no matching favorite"); assertFalse(firstCard.isVisible()); assertTrue(containsText(panel.get(), "No favorites match"));
                search.setText(""); panel.get().displayServers(Collections.emptyList(), Collections.emptyMap());
                assertEquals(0, findNamed(panel.get(), "server-cards").getComponentCount()); assertTrue(containsText(panel.get(), "Add a server or import"));
            });
        } finally { SwingUtilities.invokeAndWait(() -> panel.get().close()); }
    }

    private static ServerStatus onlineStatus(String message, String version) { return new ServerStatus(true, message, version, 12, 40, 0, 38, "SUCCESS"); }

    @Test void parallelDownloadCompletionKeepsProgressVisibleUntilLastTransferEnds() throws Exception {
        AtomicReference<DashboardPanel> panel = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> panel.set(new DashboardPanel(new LauncherActions() {}, new ServerBrowserService(directory.resolve("servers.json"), directory.resolve("servers.dat")), false)));
        try {
            awaitUi(() -> ((JProgressBar) findNamed(panel.get(), "activity-progress")).getValue() == 100);
            try (com.osiris.autoplug.client.launcher.DownloadProgress.Transfer first = com.osiris.autoplug.client.launcher.DownloadProgress.begin("First asset", "https://example.invalid/first.jar");
                 com.osiris.autoplug.client.launcher.DownloadProgress.Transfer second = com.osiris.autoplug.client.launcher.DownloadProgress.begin("Second asset", "https://example.invalid/second.jar")) {
                first.complete(20, 20);
                awaitUi(() -> containsText(panel.get(), "First asset — complete"));
                SwingUtilities.invokeAndWait(() -> {
                    JProgressBar bar = (JProgressBar) findNamed(panel.get(), "activity-progress"); assertTrue(bar.isVisible()); assertFalse(bar.isIndeterminate()); assertTrue(bar.getValue() < 100);
                });
                second.complete(30, 30);
                awaitUi(() -> ((JProgressBar) findNamed(panel.get(), "activity-progress")).getValue() == 100);
                SwingUtilities.invokeAndWait(() -> assertEquals("https://example.invalid/second.jar", ((JTextField) findNamed(panel.get(), "download-source")).getText()));
            }
        } finally { SwingUtilities.invokeAndWait(() -> panel.get().close()); }
    }

    @Test void worldMetadataReportsUnknownAndBoundedSizeTruthfully() {
        WorldInfo unknown = new WorldInfo("unknown", "Unknown", "", "", "", "", false, true, "");
        assertEquals("Additional save metadata unavailable", DashboardPanel.worldMetadata(unknown));
        WorldInfo bounded = new WorldInfo("known", "Known", "", "", "", "", false, true, "1.21.1", true, -1, 1536, false, Arrays.asList("vanilla", "file/pack"), true, false, true);
        String detail = DashboardPanel.worldMetadata(bounded);
        assertTrue(detail.contains("Last played: Unknown")); assertTrue(detail.contains("Size: At least 1.5 KiB"));
        assertTrue(detail.contains("Modded")); assertTrue(detail.contains("Cheats: On")); assertTrue(detail.contains("Hardcore: Off")); assertTrue(detail.contains("Datapacks: 2"));
        WorldInfo partial = new WorldInfo("partial", "Partial", "", "", "", "", false, true, "1.21.1", false, -1, 1588, false, Arrays.asList("vanilla"), false, false, true);
        assertTrue(DashboardPanel.worldMetadata(partial).contains("At least 1.5 KiB"));
    }

    @Test void versionSelectionDoesNotConfuseVersionPrefixes() {
        assertTrue(DashboardPanel.versionMatches("Paper 1.21.1", "1.21.1"));
        assertFalse(DashboardPanel.versionMatches("Paper 1.21.11", "1.21.1"));
        assertFalse(DashboardPanel.versionMatches("1.21", "1.2"));
        assertFalse(DashboardPanel.versionMatches(null, "1.21"));
        assertEquals("1.21.1", DashboardPanel.gameVersionFromStatus("Paper 1.21.1"));
        assertEquals("", DashboardPanel.gameVersionFromStatus("1.8 - 1.21.1"));
        assertEquals("1.21.5-pre2", DashboardPanel.gameVersionFromStatus("Paper 1.21.5-pre2"));
        assertEquals("25w34a", DashboardPanel.gameVersionFromStatus("25w34a"));
        assertFalse(DashboardPanel.versionMatches("1.21.5-pre2", "1.21.5"));
    }

    @Test void automaticJoinRequiresClientTypeExactVersionLoaderAndReadyWorkingProfile() {
        ProfileInfo otherLoader = new ProfileInfo("wrong", "Forge", "1.21.1", "FORGE", "MODS", "", false);
        ProfileInfo template = new ProfileInfo("template", "Base", "1.21.1", "FABRIC", "MODS", "", true);
        ProfileInfo pending = new ProfileInfo("pending", "Pending", "1.21.1", "FABRIC", "MODS", "", false, "Review", false);
        ProfileInfo server = new ProfileInfo("server", "Server", "1.21.1", "FABRIC", "MODS_SERVER", "", false);
        ProfileInfo ready = new ProfileInfo("ready", "Client", "1.21.1", "FABRIC", "MODS", "", false);
        List<ProfileInfo> candidates = Arrays.asList(otherLoader, template, pending, server, ready);
        assertSame(ready, DashboardPanel.matchingClientProfile(candidates, "1.21.1", "fabric"));
        assertNull(DashboardPanel.matchingClientProfile(candidates, "1.21", "FABRIC"));
        assertNull(DashboardPanel.matchingClientProfile(candidates, "", "FABRIC"));
    }

    @Test void loadsServicesOffEventThreadAndBuildsAllFiveViews() throws Exception {
        AtomicBoolean onEventThread = new AtomicBoolean(); CountDownLatch calls = new CountDownLatch(3);
        LauncherActions actions = fixtures(onEventThread, calls);
        AtomicReference<DashboardPanel> panel = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> panel.set(new DashboardPanel(actions, new ServerBrowserService(directory.resolve("servers.json"), directory.resolve("servers.dat")), false)));
        try {
            assertTrue(calls.await(4, TimeUnit.SECONDS)); assertFalse(onEventThread.get());
            SwingUtilities.invokeAndWait(() -> {
                for (String view : new String[]{"Server Browser", "Worlds", "Profiles", "Server Manager", "Settings"})
                    assertNotNull(findButton(panel.get(), view), "Missing navigation: " + view);
                assertNotNull(findButton(panel.get(), "Create world"));
                assertNotNull(findButton(panel.get(), "Sign in with Microsoft"));
            });
        } finally { SwingUtilities.invokeAndWait(() -> panel.get().close()); }
    }

    @Test void localWorldLaunchUsesRecordedVersionWithoutProfileEulaOrSharing() throws Exception {
        CountDownLatch launched = new CountDownLatch(1);
        AtomicReference<List<String>> request = new AtomicReference<>(); AtomicBoolean onEventThread = new AtomicBoolean();
        String result = "Minecraft 1.12.2 started with automatic entry for Old cottage.";
        ProfileInfo vanilla = new ProfileInfo("local-vanilla", "Vanilla", "1.12.2", "VANILLA", "MODS", "", false);
        LauncherActions actions = new LauncherActions() {
            @Override public SettingsInfo settings() { SettingsInfo s = new SettingsInfo(); s.authenticated = true; s.account = "Alex (Microsoft)"; return s; }
            @Override public List<WorldInfo> worlds() {
                return Arrays.asList(new WorldInfo("local:cottage", "Old cottage", "", "", directory.toString(), "", false, true, "1.12.2"));
            }
            @Override public List<ProfileInfo> profiles() {
                return Arrays.asList(new ProfileInfo("newer-profile", "Different version", "1.21.1", "FABRIC", "MODS", "", false), vanilla);
            }
            @Override public ProfileInfo ensureDefaultProfiles(String version) { assertEquals("1.12.2", version); return vanilla; }
            @Override public String launchLocalWorld(String id, String version) {
                onEventThread.set(SwingUtilities.isEventDispatchThread()); request.set(Arrays.asList(id, version)); launched.countDown(); return result;
            }
            @Override public void launchWorld(String id, boolean share) { fail("A local save must not start a managed server"); }
        };
        AtomicReference<DashboardPanel> panel = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> panel.set(new DashboardPanel(actions, new ServerBrowserService(directory.resolve("servers.json"), directory.resolve("servers.dat")), false,
                choices -> ((AbstractButton)findNamed(choices, "launch-choice-local-vanilla")).doClick())));
        try {
            awaitUi(() -> findNamed(panel.get(), "world-local:cottage") != null);
            SwingUtilities.invokeAndWait(() -> {
                Container card = findNamed(panel.get(), "world-local:cottage");
                assertTrue(containsText(card, "Singleplayer")); assertTrue(containsText(card, "Minecraft 1.12.2"));
                assertNull(findButton(card, "Share")); assertNull(findButton(card, "Minecraft EULA")); assertNull(findButton(card, "Play locally"));
                findButton(card, "Launch").doClick();
            });
            assertTrue(launched.await(4, TimeUnit.SECONDS)); assertFalse(onEventThread.get());
            assertEquals(Arrays.asList("local:cottage", "1.12.2"), request.get());
            awaitUi(() -> containsText(panel.get(), result));
        } finally { SwingUtilities.invokeAndWait(() -> panel.get().close()); }
    }

    @Test void unknownLocalVersionIsVisibleAndManagedWorldKeepsItsOwnControls() throws Exception {
        CountDownLatch managedLaunch = new CountDownLatch(1);
        ProfileInfo client = new ProfileInfo("client", "Client", "1.21.1", "VANILLA", "MODS", "", false);
        LauncherActions actions = new LauncherActions() {
            @Override public SettingsInfo settings() { SettingsInfo s = new SettingsInfo(); s.authenticated = true; s.account = "Alex (Microsoft)"; return s; }
            @Override public List<WorldInfo> worlds() {
                return Arrays.asList(new WorldInfo("local:old", "Old save", "", "", directory.toString(), "", false, true, ""),
                        new WorldInfo("managed", "Friends", "server", "client", directory.toString(), "", false, false, "1.21.1"));
            }
            @Override public List<ProfileInfo> profiles() { return Arrays.asList(client); }
            @Override public ProfileInfo ensureDefaultProfiles(String version) { return client; }
            @Override public void launchWorld(String id, boolean share) { assertEquals("managed", id); assertFalse(share); managedLaunch.countDown(); }
            @Override public String launchLocalWorld(String id, String version) { fail("Managed play must not launch a local save"); return ""; }
        };
        AtomicReference<DashboardPanel> panel = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> panel.set(new DashboardPanel(actions, new ServerBrowserService(directory.resolve("servers.json"), directory.resolve("servers.dat")), false,
                choices -> ((AbstractButton)findNamed(choices, "launch-choice-client")).doClick())));
        try {
            awaitUi(() -> findNamed(panel.get(), "world-managed") != null);
            SwingUtilities.invokeAndWait(() -> {
                Container local = findNamed(panel.get(), "world-local:old");
                assertTrue(containsText(local, "version unknown")); assertNotNull(findButton(local, "Launch"));
                assertFalse(containsText(local, "Server:")); assertNull(findButton(local, "Share"));
                Container managed = findNamed(panel.get(), "world-managed");
                assertTrue(containsText(managed, "Online world")); assertNotNull(findButton(managed, "Share"));
                assertNotNull(findButton(managed, "Minecraft EULA")); assertNull(findButton(managed, "Launch"));
                findButton(managed, "Play locally").doClick();
            });
            assertTrue(managedLaunch.await(4, TimeUnit.SECONDS));
        } finally { SwingUtilities.invokeAndWait(() -> panel.get().close()); }
    }

    @Test void consoleReceivesBackgroundLogsAndReleasesListenerOnClose() throws Exception {
        java.util.List<com.osiris.jlib.events.MessageEvent<com.osiris.jlib.logger.Message>> before =
                new java.util.ArrayList<>(com.osiris.jlib.logger.AL.actionsOnMessageEvent);
        AtomicReference<ServerConsolePanel> panel = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> panel.set(new ServerConsolePanel(new JPanel())));
        try {
            java.util.List<com.osiris.jlib.events.MessageEvent<com.osiris.jlib.logger.Message>> added =
                    new java.util.ArrayList<>(com.osiris.jlib.logger.AL.actionsOnMessageEvent); added.removeAll(before);
            assertEquals(1, added.size());
            added.get(0).executeOnEvent(new com.osiris.jlib.logger.Message(com.osiris.jlib.logger.Message.Type.INFO, "Background task finished"));
            AtomicReference<String> output = new AtomicReference<>(""); long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (!output.get().contains("Background task finished") && System.nanoTime() < deadline) {
                Thread.sleep(30); SwingUtilities.invokeAndWait(() -> output.set(panel.get().txtConsole.getText()));
            }
            assertTrue(output.get().contains("Background task finished"));
            SwingUtilities.invokeAndWait(() -> panel.get().close());
            assertFalse(com.osiris.jlib.logger.AL.actionsOnMessageEvent.contains(added.get(0)));
        } finally { SwingUtilities.invokeAndWait(() -> panel.get().close()); }
    }

    @Test void jarImportKeepsSelectedProfileAndOptionalProjectAndRunsOffEventThread() throws Exception {
        CountDownLatch imported = new CountDownLatch(1); AtomicBoolean onEventThread = new AtomicBoolean();
        AtomicReference<List<String>> request = new AtomicReference<>();
        LauncherActions actions = new LauncherActions() {
            @Override public void addArtifact(String id, String path, String project) {
                onEventThread.set(SwingUtilities.isEventDispatchThread()); request.set(Arrays.asList(id, path, project)); imported.countDown();
            }
        };
        AtomicReference<DashboardPanel> panel = new AtomicReference<>();
        ProfileInfo selected = new ProfileInfo("selected-profile", "My pack", "1.21.1", "FABRIC", "MODS", directory.toString(), false);
        String jar = directory.resolve("a mod with spaces.jar").toString();
        SwingUtilities.invokeAndWait(() -> {
            panel.set(new DashboardPanel(actions, new ServerBrowserService(directory.resolve("servers.json"), directory.resolve("servers.dat")), false));
            panel.get().importArtifact(selected, jar, "sodium");
        });
        try {
            assertTrue(imported.await(4, TimeUnit.SECONDS)); assertFalse(onEventThread.get());
            assertEquals(Arrays.asList("selected-profile", jar, "sodium"), request.get());
        } finally { SwingUtilities.invokeAndWait(() -> panel.get().close()); }
    }

    @Test void filterRecoveryAndSmartProfileLaunchGatingWorkEndToEnd() throws Exception {
        CountDownLatch calls = new CountDownLatch(3);
        LauncherActions actions = fixtures(new AtomicBoolean(), calls);
        AtomicReference<DashboardPanel> panel = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            FlatLightLaf.setup();
            panel.set(new DashboardPanel(actions, new ServerBrowserService(directory.resolve("servers.json"), directory.resolve("servers.dat")), false));
        });
        try {
            assertTrue(calls.await(4, TimeUnit.SECONDS));
            awaitUi(() -> ((JProgressBar) findNamed(panel.get(), "activity-progress")).getValue() == 100);
            SwingUtilities.invokeAndWait(() -> {
                SavedServer server = new SavedServer("Quiet Cove", "cove.example.invalid");
                panel.get().displayServers(Collections.singletonList(server),
                        Collections.singletonMap(server.address, onlineStatus("Welcome", "Paper 1.21.1")));
                JTextField search = (JTextField) findNamed(panel.get(), "server-search");
                search.setText("nonexistent");
                assertNull(findNamed(panel.get(), "server-" + server.address));
                AbstractButton clear = findButton(findNamed(panel.get(), "page-Server Browser"), "Clear filters");
                assertNotNull(clear); assertTrue(clear.isVisible(), "Clear filters appears when search hides results");
                clear.doClick();
                assertEquals("", search.getText());
                Container restored = findNamed(panel.get(), "server-" + server.address);
                assertNotNull(restored); assertTrue(restored.isVisible());

                // Profiles: linked world name is shown; Launch client is enabled for ready Client and disabled for Server/Blueprint
                findButton(panel.get(), "Profiles").doClick();
                AbstractButton launchBtn = findButton(findNamed(panel.get(), "page-Profiles"), "Launch client");
                assertNotNull(launchBtn);
                assertTrue(launchBtn.isEnabled(), "Ready Client profile can launch");
                assertTrue(((JTextArea) findNamed(panel.get(), "profile-details")).getText().contains("Used by: Quiet Cove"));
                ((AbstractButton) findNamed(panel.get(), "profile-view-mode")).doClick();
                JTable table = (JTable) findNamed(panel.get(), "profile-table");
                // Row 2 is Paper (Server) and Row 3 is Template (Blueprint)
                table.setRowSelectionInterval(2, 2);
                assertFalse(launchBtn.isEnabled(), "Server profile must not enable Launch client");
                table.setRowSelectionInterval(3, 3);
                assertFalse(launchBtn.isEnabled(), "Blueprint profile must not enable Launch client");
            });
        } finally { SwingUtilities.invokeAndWait(() -> panel.get().close()); }
    }

    @Test void developerOfflineModeIsHiddenByDefaultAndPasswordBufferIsZeroed() throws Exception {
        char[] wrong = "not-the-dev-password".toCharArray();
        assertFalse(DashboardPanel.verifyDeveloperPassword(wrong));
        for (char c : wrong) assertEquals('\0', c, "Password buffer must be wiped after verification");
        assertFalse(DashboardPanel.verifyDeveloperPassword(null));
        assertFalse(DashboardPanel.verifyDeveloperPassword(new char[0]));

        AtomicReference<DashboardPanel> panel = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            FlatLightLaf.setup();
            panel.set(new DashboardPanel(new LauncherActions() {}, new ServerBrowserService(directory.resolve("servers.json"), directory.resolve("servers.dat")), false));
        });
        try {
            awaitUi(() -> ((JProgressBar) findNamed(panel.get(), "activity-progress")).getValue() == 100);
            SwingUtilities.invokeAndWait(() -> {
                // No fake "AP" badge in top navigation
                assertFalse(containsText(findNamed(panel.get(), "top-navigation-bar"), "AP"));
                // Consoles merged into Server Manager, not in Server Browser; Tasks & System merged directly into Console
                assertNull(findButton(findNamed(panel.get(), "page-Server Browser"), "Consoles"));
                assertNotNull(findNamed(panel.get(), "manager-tab-console"));
                assertNotNull(findNamed(panel.get(), "manager-tab-online-worlds"));
                assertNull(findNamed(panel.get(), "manager-tab-tasks-system"), "Tasks & System is integrated directly inside Console");
                assertNotNull(findNamed(panel.get(), "manager-tab-autoplug-config"));
                Container deck = findNamed(panel.get(), "console-tasks-deck");
                assertNotNull(deck);
                assertNotNull(findButton(deck, "Check AutoPlug"));
                assertNotNull(findButton(deck, "Create backup"));
                assertNotNull(findButton(deck, "SSH start"));
                assertNotNull(findNamed(deck, "console-owner-macros"));

                // Offline mode is completely absent from main account card and hidden until dev unlock
                findButton(panel.get(), "Settings").doClick();
                Container accountCard = findNamed(panel.get(), "settings-account");
                assertNull(findButton(accountCard, "Use offline name"));
                assertFalse(findNamed(panel.get(), "developer-offline-panel").isVisible());
                assertFalse(findNamed(panel.get(), "developer-unlock").isVisible());
                findButton(panel.get(), "Advanced").doClick();
                assertTrue(findNamed(panel.get(), "developer-unlock").isVisible());
                assertFalse(findNamed(panel.get(), "developer-offline-panel").isVisible());
            });
        } finally { SwingUtilities.invokeAndWait(() -> panel.get().close()); }
    }

    @Test void autoPlugConfigPanelLoadsFiltersAndSavesYamlOffEdt() throws Exception {
        Path cfgDir = directory.resolve("autoplug");
        Files.createDirectories(cfgDir);
        Path general = cfgDir.resolve("general.yml");
        Files.write(general, Arrays.asList(
                "general:",
                "  autoplug:",
                "    # Theme choice",
                "    auto-stop: false",
                "    system-tray:",
                "      theme: light"
        ));
        AtomicReference<AutoPlugConfigPanel> editor = new AtomicReference<>();
        AtomicReference<String> savedStatus = new AtomicReference<>("");
        SwingUtilities.invokeAndWait(() -> editor.set(new AutoPlugConfigPanel(cfgDir.toFile(), savedStatus::set)));
        try {
            awaitUi(() -> containsText(editor.get(), "auto-stop"));
            SwingUtilities.invokeAndWait(() -> {
                JTextField search = (JTextField) findNamed(editor.get(), "config-search");
                search.setText("theme");
                search.setText("");
                findButton(editor.get(), "Save config").doClick();
            });
            awaitUi(() -> savedStatus.get().contains("Saved general.yml"));
            assertTrue(Files.exists(general));
        } finally { SwingUtilities.invokeAndWait(() -> editor.get().close()); }
    }

    @Test void authGateAndZeroPopupExplicitProfilePickersWorkForServersAndWorlds() throws Exception {
        CountDownLatch serverLaunched = new CountDownLatch(1), worldLaunched = new CountDownLatch(1);
        AtomicReference<String> serverProfileUsed = new AtomicReference<>(), worldProfileUsed = new AtomicReference<>();
        ProfileInfo vanilla = new ProfileInfo("vanilla", "Vanilla", "1.21.1", "VANILLA", "MODS", directory.toString(), false);
        ProfileInfo fabric = new ProfileInfo("fabric", "Fabric Pack", "1.21.1", "FABRIC", "MODS", directory.toString(), false);
        AtomicBoolean signedIn = new AtomicBoolean(false);

        LauncherActions actions = new LauncherActions() {
            @Override public SettingsInfo settings() {
                SettingsInfo s = new SettingsInfo();
                s.authenticated = signedIn.get();
                s.account = signedIn.get() ? "Alex (Microsoft)" : "Not signed in";
                s.defaultProfile = vanilla.id;
                return s;
            }
            @Override public List<ProfileInfo> profiles() { return Arrays.asList(vanilla, fabric); }
            @Override public List<WorldInfo> worlds() {
                return Collections.singletonList(new WorldInfo("local:home", "Home Save", "", "", directory.toString(), "", false, true, "1.21.1"));
            }
            @Override public void launchProfile(String id, String host, int port) { serverProfileUsed.set(id); serverLaunched.countDown(); }
            @Override public String launchLocalWorld(String id, String version, String profileId) {
                worldProfileUsed.set(profileId); worldLaunched.countDown(); return "Started";
            }
        };

        AtomicReference<DashboardPanel> panel = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            FlatLightLaf.setup();
            panel.set(new DashboardPanel(actions, new ServerBrowserService(directory.resolve("servers.json"), directory.resolve("servers.dat")), false));
        });
        try {
            awaitUi(() -> ((JProgressBar) findNamed(panel.get(), "activity-progress")).getValue() == 100);
            // Unauthenticated state: account chip prompts sign-in and auth gate reports unauthorized
            SwingUtilities.invokeAndWait(() -> {
                assertFalse(panel.get().isAccountAuthorized());
                assertEquals("Sign in", ((AbstractButton) findNamed(panel.get(), "account-status-chip")).getText());
            });

            // Sign in and refresh settings -> chip shows username, zero-popup explicit profile launch works for BOTH servers and worlds
            signedIn.set(true);
            SwingUtilities.invokeAndWait(() -> findButton(findNamed(panel.get(), "page-Settings"), "Reload").doClick());
            awaitUi(() -> panel.get().isAccountAuthorized());
            SwingUtilities.invokeAndWait(() -> {
                assertEquals("Alex", ((AbstractButton) findNamed(panel.get(), "account-status-chip")).getText());
                SavedServer server = new SavedServer("Test SMP", "smp.example.invalid");
                panel.get().displayServers(Collections.singletonList(server),
                        Collections.singletonMap(server.address, onlineStatus("Hi", "Fabric 1.21.1")));
                JComboBox<?> serverPicker = (JComboBox<?>) findNamed(panel.get(), "server-profile-picker");
                serverPicker.setSelectedItem(fabric);
                findButton(findNamed(panel.get(), "server-" + server.address), "Join").doClick();
            });
            assertTrue(serverLaunched.await(4, TimeUnit.SECONDS));
            assertEquals("fabric", serverProfileUsed.get());

            SwingUtilities.invokeAndWait(() -> {
                findButton(panel.get(), "Worlds").doClick();
                JComboBox<?> worldPicker = (JComboBox<?>) findNamed(panel.get(), "world-profile-picker");
                worldPicker.setSelectedItem(fabric);
                findButton(findNamed(panel.get(), "world-local:home"), "Launch").doClick();
            });
            assertTrue(worldLaunched.await(4, TimeUnit.SECONDS));
            assertEquals("fabric", worldProfileUsed.get(), "Singleplayer local world can launch directly with chosen Fabric profile without popups");
        } finally { SwingUtilities.invokeAndWait(() -> panel.get().close()); }
    }

    @Test void windowBoundsPersistenceRecoversFromDisconnectedMonitorAndEnforcesMinimums() {
        Rectangle primary = new Rectangle(0, 0, 1920, 1040);
        Rectangle secondary = new Rectangle(1920, 0, 1920, 1040);
        Dimension min = new Dimension(950, 620);

        // Saved bounds on secondary monitor stay put when secondary is connected
        Rectangle onSecondary = MainWindow.clampBoundsToScreens(new Rectangle(2100, 120, 1200, 760), min, Arrays.asList(primary, secondary));
        assertEquals(new Rectangle(2100, 120, 1200, 760), onSecondary);

        // When secondary monitor is unplugged, window recovers onto primary monitor
        Rectangle recovered = MainWindow.clampBoundsToScreens(new Rectangle(2100, 120, 1200, 760), min, Collections.singletonList(primary));
        assertTrue(primary.contains(recovered), "Recovered bounds must be fully visible on primary screen: " + recovered);
        assertEquals(1200, recovered.width);
        assertEquals(760, recovered.height);

        // Undersized bounds are clamped up to minimum size
        Rectangle tooSmall = MainWindow.clampBoundsToScreens(new Rectangle(100, 100, 400, 300), min, Collections.singletonList(primary));
        assertEquals(950, tooSmall.width);
        assertEquals(620, tooSmall.height);
    }

    @Test void packContentScansTogglesAndInstallsMrpackSafely() throws Exception {
        Path profileDir = directory.resolve("profile-packs");
        Files.createDirectories(profileDir.resolve("mods"));
        Files.createDirectories(profileDir.resolve("resourcepacks"));
        Files.createDirectories(profileDir.resolve("shaderpacks"));
        Files.createDirectories(profileDir.resolve("datapacks"));
        Path mod = Files.write(profileDir.resolve("mods/sodium.jar"), new byte[]{1, 2, 3});
        Files.write(profileDir.resolve("resourcepacks/faithful.zip"), new byte[]{4, 5});
        Files.write(profileDir.resolve("shaderpacks/complementary.zip"), new byte[]{6, 7});
        Files.write(profileDir.resolve("datapacks/terralith.zip"), new byte[]{8, 9});

        List<PackContentPanel.InstalledItem> items = PackContentDialog.scanInstalled(profileDir, false, "All");
        assertEquals(4, items.size(), "All 4 pack categories discovered");
        assertTrue(items.stream().allMatch(i -> i.enabled));

        // Toggle disable & re-enable
        Path disabled = PackContentDialog.toggleDisabled(mod);
        assertTrue(disabled.getFileName().toString().endsWith(".jar.disabled"));
        List<PackContentPanel.InstalledItem> afterDisable = PackContentDialog.scanInstalled(profileDir, false, "Mods");
        assertEquals(1, afterDisable.size());
        assertFalse(afterDisable.get(0).enabled);
        PackContentDialog.toggleDisabled(disabled);
        assertTrue(PackContentDialog.scanInstalled(profileDir, false, "Mods").get(0).enabled);

        // Valid .mrpack override extraction + zip-slip defense
        Path mrpack = directory.resolve("sample.mrpack");
        try (java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(Files.newOutputStream(mrpack))) {
            zos.putNextEntry(new java.util.zip.ZipEntry("overrides/resourcepacks/bundled.zip"));
            zos.write(new byte[]{9, 9});
            zos.closeEntry();
        }
        assertEquals(1, PackContentDialog.installMrpack(mrpack, profileDir));
        assertTrue(Files.exists(profileDir.resolve("resourcepacks/bundled.zip")));
        assertThrows(java.io.IOException.class, () -> PackContentDialog.safeResolve(profileDir, "../../escape.txt"));

        // Cross-profile pack mixing merges packs without deleting existing ones
        Path otherProfile = directory.resolve("profile-other");
        Files.createDirectories(otherProfile.resolve("shaderpacks"));
        Files.createDirectories(otherProfile.resolve("plugins"));
        Files.write(otherProfile.resolve("shaderpacks/bsl.zip"), new byte[]{1, 1});
        Files.write(otherProfile.resolve("plugins/worldedit.jar"), new byte[]{2, 2});
        int mixed = PackContentDialog.mixPacksFromProfile(otherProfile, profileDir,
                java.util.EnumSet.of(PackContentPanel.Category.SHADER, PackContentPanel.Category.PLUGIN));
        assertEquals(2, mixed);
        assertTrue(Files.exists(profileDir.resolve("shaderpacks/complementary.zip")), "Existing packs preserved");
        assertTrue(Files.exists(profileDir.resolve("shaderpacks/bsl.zip")), "Mixed shader added");
        assertTrue(Files.exists(profileDir.resolve("plugins/worldedit.jar")), "Mixed plugin added");

        // Hybrid MIXED profile creation creates both mods/ and plugins/ directories
        com.osiris.autoplug.client.profiles.ProfileStore store = new com.osiris.autoplug.client.profiles.ProfileStore(directory.resolve("store-profiles"));
        com.osiris.autoplug.client.profiles.Profile hybrid = store.create("Hybrid Server", "1.21.1", "MOHIST", com.osiris.autoplug.client.profiles.ProfileType.MIXED);
        assertTrue(Files.isDirectory(hybrid.getDirectory().resolve("mods")));
        assertTrue(Files.isDirectory(hybrid.getDirectory().resolve("plugins")));
    }

    @Test void inlineProfilePacksWorkspaceShowsLiveMixSummaryWithoutPopups() throws Exception {
        Path profDir = directory.resolve("mixed-client");
        Files.createDirectories(profDir.resolve("mods"));
        Files.createDirectories(profDir.resolve("resourcepacks"));
        Files.createDirectories(profDir.resolve("shaderpacks"));
        Files.write(profDir.resolve("mods/sodium.jar"), new byte[]{1, 2});
        Files.write(profDir.resolve("resourcepacks/faithful.zip"), new byte[]{3, 4});
        Files.write(profDir.resolve("shaderpacks/iris-shader.zip"), new byte[]{5, 6});

        ProfileInfo mixedClient = new ProfileInfo("mixed-client", "Mixed Pack", "1.21.1", "FABRIC", "MODS", profDir.toString(), false);
        LauncherActions actions = new LauncherActions() {
            @Override public List<ProfileInfo> profiles() { return Collections.singletonList(mixedClient); }
        };
        AtomicReference<DashboardPanel> panel = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            FlatLightLaf.setup();
            panel.set(new DashboardPanel(actions, new ServerBrowserService(directory.resolve("servers.json"), directory.resolve("servers.dat")), false));
        });
        try {
            awaitUi(() -> ((JProgressBar) findNamed(panel.get(), "activity-progress")).getValue() == 100);
            SwingUtilities.invokeAndWait(() -> {
                findButton(panel.get(), "Profiles").doClick();
                AbstractButton packsTab = (AbstractButton) findNamed(panel.get(), "profile-tab-packs");
                assertNotNull(packsTab);
                assertEquals("Packs (3)", packsTab.getText());
                JLabel mixBadge = (JLabel) findNamed(panel.get(), "profile-mix-badge");
                assertTrue(mixBadge.isVisible());
                assertTrue(mixBadge.getText().contains("1 Mod") && mixBadge.getText().contains("1 Resource") && mixBadge.getText().contains("1 Shader"),
                        "Live mix summary badge shows all mixed types: " + mixBadge.getText());
                packsTab.doClick();
                assertTrue(findNamed(panel.get(), "inline-packs-installed").isVisible());
                assertNotNull(findNamed(panel.get(), "packs-mix-from-profile"));
                ((AbstractButton) findNamed(panel.get(), "profile-tab-browse")).doClick();
                assertTrue(findNamed(panel.get(), "inline-packs-browse").isVisible());
            });
        } finally { SwingUtilities.invokeAndWait(() -> panel.get().close()); }
    }

    @Test void iconTileSingleClickLaunchesWithPlayWatermarkAndExtraAction() throws Exception {
        CountDownLatch serverJoined = new CountDownLatch(1), worldStarted = new CountDownLatch(1);
        ProfileInfo fabric = new ProfileInfo("fabric", "Fabric Pack", "1.21.1", "FABRIC", "MODS", directory.toString(), false);
        LauncherActions actions = new LauncherActions() {
            @Override public SettingsInfo settings() {
                SettingsInfo s = new SettingsInfo(); s.authenticated = true; s.account = "Alex (Microsoft)"; s.defaultProfile = fabric.id; return s;
            }
            @Override public List<ProfileInfo> profiles() { return Collections.singletonList(fabric); }
            @Override public List<WorldInfo> worlds() {
                return Collections.singletonList(new WorldInfo("local:home", "Home Save", "", "", directory.toString(), "", false, true, "1.21.1"));
            }
            @Override public void launchProfile(String id, String host, int port) { serverJoined.countDown(); }
            @Override public String launchLocalWorld(String id, String version, String profileId) { worldStarted.countDown(); return "Started"; }
        };
        AtomicReference<DashboardPanel> panel = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            FlatLightLaf.setup();
            panel.set(new DashboardPanel(actions, new ServerBrowserService(directory.resolve("servers.json"), directory.resolve("servers.dat")), false));
        });
        try {
            awaitUi(() -> ((JProgressBar) findNamed(panel.get(), "activity-progress")).getValue() == 100);
            SwingUtilities.invokeAndWait(() -> {
                SavedServer server = new SavedServer("Quick SMP", "quick.example.invalid");
                panel.get().displayServers(Collections.singletonList(server),
                        Collections.singletonMap(server.address, onlineStatus("Hi", "Paper 1.21.1")));
                Container card = findNamed(panel.get(), "server-" + server.address);
                DashboardComponents.HoverScrim scrim = (DashboardComponents.HoverScrim) findNamed(card, "server-hover-overlay");
                assertTrue(scrim.showsPlayWatermark(), "Server hover scrim paints centered Play watermark");
                assertNotNull(findNamed(card, "grid-copy-" + server.address), "Freed Join slot gives space for extra Copy IP button");
                // Single left-click directly on the icon tile launches immediately
                Component icon = findNamed(card, "server-icon");
                icon.dispatchEvent(new java.awt.event.MouseEvent(icon, java.awt.event.MouseEvent.MOUSE_PRESSED,
                        System.currentTimeMillis(), java.awt.event.InputEvent.BUTTON1_DOWN_MASK, 40, 40, 1, false, java.awt.event.MouseEvent.BUTTON1));
            });
            assertTrue(serverJoined.await(4, TimeUnit.SECONDS), "Single-clicking server icon tile joins directly");

            SwingUtilities.invokeAndWait(() -> {
                findButton(panel.get(), "Worlds").doClick();
                Container worldCard = findNamed(panel.get(), "world-local:home");
                worldCard.dispatchEvent(new java.awt.event.MouseEvent(worldCard, java.awt.event.MouseEvent.MOUSE_PRESSED,
                        System.currentTimeMillis(), java.awt.event.InputEvent.BUTTON1_DOWN_MASK, 40, 40, 1, false, java.awt.event.MouseEvent.BUTTON1));
            });
            assertTrue(worldStarted.await(4, TimeUnit.SECONDS), "Single-clicking world icon tile launches directly");
        } finally { SwingUtilities.invokeAndWait(() -> panel.get().close()); }
    }

    @Test void profileAutoAdaptsToServerVersionWithoutProminentVersionClutter() throws Exception {
        CountDownLatch launched = new CountDownLatch(1);
        AtomicReference<String> clonedTargetVersion = new AtomicReference<>();
        AtomicReference<String> launchedProfileId = new AtomicReference<>();
        ProfileInfo fabric = new ProfileInfo("fabric", "Fabric Pack", "1.21.1", "FABRIC", "MODS", directory.toString(), false);
        ProfileInfo adapted = new ProfileInfo("fabric-1204", "Fabric Pack 1.20.4", "1.20.4", "FABRIC", "MODS", directory.toString(), false);
        LauncherActions actions = new LauncherActions() {
            @Override public SettingsInfo settings() {
                SettingsInfo s = new SettingsInfo(); s.authenticated = true; s.account = "Alex (Microsoft)"; s.defaultProfile = fabric.id; return s;
            }
            @Override public List<ProfileInfo> profiles() { return Collections.singletonList(fabric); }
            @Override public ProfileInfo cloneProfile(String sourceId, String name, String targetVersion, String loader) {
                clonedTargetVersion.set(targetVersion);
                return adapted;
            }
            @Override public void launchProfile(String id, String host, int port) {
                launchedProfileId.set(id);
                launched.countDown();
            }
        };
        AtomicReference<DashboardPanel> panel = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            FlatLightLaf.setup();
            panel.set(new DashboardPanel(actions, new ServerBrowserService(directory.resolve("servers.json"), directory.resolve("servers.dat")), false));
        });
        try {
            awaitUi(() -> ((JProgressBar) findNamed(panel.get(), "activity-progress")).getValue() == 100);
            SwingUtilities.invokeAndWait(() -> {
                @SuppressWarnings("unchecked")
                JComboBox<Object> picker = (JComboBox<Object>) findNamed(panel.get(), "server-profile-picker");
                picker.setSelectedItem(fabric);
                Component rendered = picker.getRenderer().getListCellRendererComponent(new JList<>(), fabric, -1, false, false);
                assertEquals("Fabric Pack", ((JLabel) rendered).getText(), "Closed picker stays clean without MC version clutter");
                Component dropdownItem = picker.getRenderer().getListCellRendererComponent(new JList<>(), fabric, 1, false, false);
                assertEquals("Fabric Pack · Fabric", ((JLabel) dropdownItem).getText(), "Dropdown shows loader instead of pinning MC version");

                SavedServer olderServer = new SavedServer("Legacy SMP", "legacy.example.invalid");
                panel.get().displayServers(Collections.singletonList(olderServer),
                        Collections.singletonMap(olderServer.address, onlineStatus("Older server", "Paper 1.20.4")));
                Component icon = findNamed(findNamed(panel.get(), "server-" + olderServer.address), "server-icon");
                icon.dispatchEvent(new java.awt.event.MouseEvent(icon, java.awt.event.MouseEvent.MOUSE_PRESSED,
                        System.currentTimeMillis(), java.awt.event.InputEvent.BUTTON1_DOWN_MASK, 40, 40, 1, false, java.awt.event.MouseEvent.BUTTON1));
            });
            assertTrue(launched.await(4, TimeUnit.SECONDS), "Cross-version join auto-adapts and launches with zero popups");
            assertEquals("1.20.4", clonedTargetVersion.get());
            assertEquals("fabric-1204", launchedProfileId.get());
        } finally { SwingUtilities.invokeAndWait(() -> panel.get().close()); }
    }

    @Test void microsoftSignInDialogParsesDevicePromptsAndExplainsBeginnerErrors() {
        MicrosoftSignInDialog.DevicePrompt parsed = MicrosoftSignInDialog.parseDevicePrompt(
                "To sign in, use a web browser to open the page https://www.microsoft.com/link and enter the code ABCD-EFGH to authenticate.");
        assertEquals("https://www.microsoft.com/link", parsed.verificationUrl);
        assertEquals("ABCD-EFGH", parsed.userCode);

        // Non-Microsoft URLs are rejected back to official microsoft.com/link
        MicrosoftSignInDialog.DevicePrompt spoofed = MicrosoftSignInDialog.parseDevicePrompt(
                "Open https://evil.example.invalid/login and enter code WXYZ1234");
        assertEquals(MicrosoftSignInDialog.DEFAULT_LOGIN_URL, spoofed.verificationUrl);
        assertEquals("WXYZ1234", spoofed.userCode);

        // Beginner-friendly error translations
        MicrosoftSignInDialog.FriendlyError noClientId = MicrosoftSignInDialog.explainError(
                new IllegalArgumentException("Configure AutoPlug's registered Microsoft public application client ID first."));
        assertTrue(noClientId.needsClientId);

        MicrosoftSignInDialog.FriendlyError noLicense = MicrosoftSignInDialog.explainError(
                new java.io.IOException("This Microsoft account has no Minecraft Java Edition entitlement."));
        assertEquals("https://www.minecraft.net", noLicense.helpUrl);

        MicrosoftSignInDialog.FriendlyError noXbox = MicrosoftSignInDialog.explainError(
                new java.io.IOException("Create an Xbox profile for this Microsoft account before signing in."));
        assertEquals("https://www.xbox.com", noXbox.helpUrl);

        MicrosoftSignInDialog.FriendlyError child = MicrosoftSignInDialog.explainError(
                new java.io.IOException("This child account needs an Xbox family organizer's permission."));
        assertEquals("https://account.microsoft.com/family", child.helpUrl);

        MicrosoftSignInDialog.FriendlyError expired = MicrosoftSignInDialog.explainError(
                new java.io.IOException("Microsoft sign-in expired. Try again."));
        assertFalse(expired.needsClientId);
        assertTrue(expired.title.toLowerCase(java.util.Locale.ROOT).contains("expired"));
    }

    @Test void profilePickersOmitAutoOptionAndConsoleAndDiscoverWorkAsFirstClassCitizens() throws Exception {
        ProfileInfo vanilla = new ProfileInfo("vanilla", "Everyday Minecraft", "1.21.1", "VANILLA", "MODS", directory.toString(), false);
        ProfileInfo fabric = new ProfileInfo("fabric", "Fabric Pack", "1.21.1", "FABRIC", "MODS", directory.toString(), false);
        LauncherActions actions = new LauncherActions() {
            @Override public List<ProfileInfo> profiles() { return Arrays.asList(vanilla, fabric); }
            @Override public SettingsInfo settings() {
                SettingsInfo s = new SettingsInfo(); s.defaultProfile = vanilla.id; s.authenticated = true; s.account = "Alex (Microsoft)"; return s;
            }
        };
        AtomicReference<DashboardPanel> panel = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            FlatDarkLaf.setup();
            panel.set(new DashboardPanel(actions, new ServerBrowserService(directory.resolve("servers.json"), directory.resolve("servers.dat")), false));
        });
        try {
            awaitUi(() -> ((JProgressBar) findNamed(panel.get(), "activity-progress")).getValue() == 100);
            SwingUtilities.invokeAndWait(() -> {
                // No "Profile: Auto" option in Server Browser or Worlds pickers — only direct real profiles
                JComboBox<?> serverPicker = (JComboBox<?>) findNamed(panel.get(), "server-profile-picker");
                JComboBox<?> worldPicker = (JComboBox<?>) findNamed(panel.get(), "world-profile-picker");
                assertEquals(2, serverPicker.getItemCount());
                assertEquals(2, worldPicker.getItemCount());
                for (int i = 0; i < serverPicker.getItemCount(); i++) {
                    assertTrue(serverPicker.getItemAt(i) instanceof ProfileInfo, "Only real profiles listed, never Profile: Auto");
                    assertTrue(worldPicker.getItemAt(i) instanceof ProfileInfo, "Only real profiles listed, never Profile: Auto");
                }

                // First-class Discover tab in main navigation with category pills & install cards
                AbstractButton discoverNav = findButton(findNamed(panel.get(), "top-navigation-bar"), "Discover");
                assertNotNull(discoverNav, "Discover must be a top-level first-class navigation tab");
                discoverNav.doClick();
                assertNotNull(findNamed(panel.get(), "discover-cat-all"));
                assertNotNull(findNamed(panel.get(), "discover-cat-modpack"));
                assertNotNull(findNamed(panel.get(), "discover-cat-mod"));
                assertNotNull(findNamed(panel.get(), "discover-cat-plugin"));
                assertNotNull(findNamed(panel.get(), "discover-cat-resourcepack"));
                assertNotNull(findNamed(panel.get(), "discover-cat-shader"));
                assertNotNull(findNamed(panel.get(), "discover-cat-datapack"));
                assertNotNull(findNamed(panel.get(), "discover-install-sodium"));
                ((AbstractButton) findNamed(panel.get(), "discover-cat-shader")).doClick();
                assertNotNull(findNamed(panel.get(), "discover-install-complementary-unbound"));
                assertNull(findNamed(panel.get(), "discover-install-sodium"));
            });

            // Overhauled ServerConsolePanel: ANSI + Minecraft § color runs, classification, and Tab-autocomplete
            List<ServerConsolePanel.StyledRun> ansiRuns = ServerConsolePanel.parseStyledRuns(
                    "\u001B[32mServer ready\u001B[0m §cAlert", ServerConsolePanel.LogLevel.INFO, false);
            assertEquals(3, ansiRuns.size());
            assertEquals("Server ready", ansiRuns.get(0).text);
            assertEquals(" ", ansiRuns.get(1).text);
            assertEquals("Alert", ansiRuns.get(2).text);
            assertEquals(ServerConsolePanel.LogLevel.ERROR, ServerConsolePanel.classifyLevel("[22:40:31] [Server thread/ERROR] Crash"));
            assertEquals(ServerConsolePanel.LogLevel.WARN, ServerConsolePanel.classifyLevel("[22:40:18] [Server thread/WARN] Lag"));
            assertEquals(ServerConsolePanel.LogLevel.AUTOPLUG, ServerConsolePanel.classifyLevel("[22:40:01] [AutoPlug] Checking"));
            assertEquals(".backup", ServerConsolePanel.autocomplete(".bac"));
            assertEquals("whitelist on", ServerConsolePanel.autocomplete("whi"));
        } finally { SwingUtilities.invokeAndWait(() -> panel.get().close()); }
    }

    @Test void archiveDetectionMrpackExportEnvFilteringAndCollectionMetadataWork() throws Exception {
        // 1. Archive auto-detection for Mod, Plugin, Shader, Datapack, Resource Pack
        Path modJar = writeSingleEntryZip(directory.resolve("sample-mod.jar"), "fabric.mod.json", "{}");
        Path pluginJar = writeSingleEntryZip(directory.resolve("sample-plugin.jar"), "plugin.yml", "name: Test");
        Path shaderZip = writeSingleEntryZip(directory.resolve("sample-shader.zip"), "shaders/gbuffers_terrain.fsh", "");
        Path dataZip = writeSingleEntryZip(directory.resolve("sample-datapack.zip"), "data/test/functions/a.mcfunction", "");
        Path resZip = writeSingleEntryZip(directory.resolve("sample-resource.zip"), "assets/minecraft/textures/a.png", "");
        assertEquals(PackContentPanel.Category.MOD, PackContentPanel.detectCategory(modJar, false, directory));
        assertEquals(PackContentPanel.Category.PLUGIN, PackContentPanel.detectCategory(pluginJar, false, directory));
        assertEquals(PackContentPanel.Category.SHADER, PackContentPanel.detectCategory(shaderZip, false, directory));
        assertEquals(PackContentPanel.Category.DATAPACK, PackContentPanel.detectCategory(dataZip, false, directory));
        assertEquals(PackContentPanel.Category.RESOURCEPACK, PackContentPanel.detectCategory(resZip, false, directory));

        // 2. .mrpack env filtering (client vs server)
        com.google.gson.JsonObject serverOnly = com.google.gson.JsonParser.parseString("{\"env\":{\"client\":\"unsupported\",\"server\":\"required\"}}").getAsJsonObject();
        assertFalse(PackContentPanel.isApplicableEnv(serverOnly, false));
        assertTrue(PackContentPanel.isApplicableEnv(serverOnly, true));

        // 3. Export mixed profile to .mrpack -> read manifest -> re-import into fresh profile
        Path srcProfile = directory.resolve("src-mix");
        Files.createDirectories(srcProfile.resolve("mods"));
        Files.createDirectories(srcProfile.resolve("shaderpacks"));
        Files.write(srcProfile.resolve("mods/sodium.jar"), new byte[]{1, 2, 3});
        Files.write(srcProfile.resolve("shaderpacks/iris.zip"), new byte[]{4, 5, 6});
        Path exported = directory.resolve("exported.mrpack");
        assertEquals(2, PackContentPanel.exportMrpack(srcProfile, "My Mix", "1.21.1", "FABRIC", exported));
        PackContentPanel.MrpackManifest manifest = PackContentPanel.readMrpackManifest(exported);
        assertEquals("My Mix", manifest.name);
        assertEquals("1.21.1", manifest.gameVersion);
        assertEquals("FABRIC", manifest.loader);

        Path dstProfile = directory.resolve("dst-mix");
        assertEquals(2, PackContentPanel.installMrpack(exported, dstProfile, false));
        assertTrue(Files.exists(dstProfile.resolve("mods/sodium.jar")));
        assertTrue(Files.exists(dstProfile.resolve("shaderpacks/iris.zip")));

        // 4. collection.json modrinthId registration
        PackContentPanel.recordCollectionMetadata(srcProfile, "sodium.jar", "Sodium", "AANobbMI");
        assertTrue(PackContentPanel.readCollectionModrinthIds(srcProfile).contains("AANobbMI"));
    }

    @Test void discoverInstalledDetectionVanillaGuardCacheGroupingAndSignOutWork() throws Exception {
        Path fabricDir = directory.resolve("fabric-prof");
        Files.createDirectories(fabricDir.resolve("mods"));
        Files.write(fabricDir.resolve("mods/sodium-fabric-0.6.jar"), new byte[]{7, 8});
        PackContentPanel.recordCollectionMetadata(fabricDir, "sodium-fabric-0.6.jar", "Sodium", "AANobbMI");

        ProfileInfo vanilla = new ProfileInfo("vanilla", "Everyday Minecraft", "1.21.1", "VANILLA", "MODS", directory.resolve("v").toString(), false);
        ProfileInfo fabric = new ProfileInfo("fabric", "Fabric Pack", "1.21.1", "FABRIC", "MODS", fabricDir.toString(), false);
        ProfileInfo cached = new ProfileInfo("fabric-1204", "Fabric Pack [mc:1.20.4]", "1.20.4", "FABRIC", "MODS", directory.resolve("c").toString(), false);

        AtomicBoolean signedIn = new AtomicBoolean(true);
        LauncherActions actions = new LauncherActions() {
            @Override public List<ProfileInfo> profiles() { return Arrays.asList(vanilla, fabric, cached); }
            @Override public SettingsInfo settings() {
                SettingsInfo s = new SettingsInfo();
                s.defaultProfile = fabric.id;
                s.authenticated = signedIn.get();
                s.account = signedIn.get() ? "Alex (Microsoft)" : "Not signed in";
                return s;
            }
            @Override public void signOut() { signedIn.set(false); }
        };

        // Vanilla mod mismatch guard
        DiscoverPanel.DiscoverItem sodiumItem = DiscoverPanel.defaultShowcaseItems().get(0);
        assertTrue(DiscoverPanel.isVanillaModMismatch(sodiumItem, vanilla));
        assertFalse(DiscoverPanel.isVanillaModMismatch(sodiumItem, fabric));

        AtomicReference<DashboardPanel> panel = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            FlatDarkLaf.setup();
            panel.set(new DashboardPanel(actions, new ServerBrowserService(directory.resolve("servers.json"), directory.resolve("servers.dat")), false));
        });
        try {
            awaitUi(() -> ((JProgressBar) findNamed(panel.get(), "activity-progress")).getValue() == 100);
            SwingUtilities.invokeAndWait(() -> {
                // Auto-adapted cache variant is hidden from Profiles grid & pickers, grouped under parent Overview
                findButton(panel.get(), "Profiles").doClick();
                assertNotNull(findNamed(panel.get(), "profile-fabric"));
                assertNull(findNamed(panel.get(), "profile-fabric-1204"), "Auto-adapted version cache stays hidden under parent profile");
                assertEquals(2, ((JComboBox<?>) findNamed(panel.get(), "server-profile-picker")).getItemCount());

                // Discover detects Sodium is already installed in Fabric Pack (default) and offers Uninstall
                findButton(panel.get(), "Discover").doClick();
                assertNotNull(findNamed(panel.get(), "discover-installed-badge-sodium"));
                assertNotNull(findNamed(panel.get(), "discover-uninstall-sodium"));

                // Explicit Sign out clears auth cleanly
                findButton(panel.get(), "Settings").doClick();
                ((AbstractButton) findNamed(panel.get(), "settings-sign-out")).doClick();
            });
            awaitUi(() -> !panel.get().isAccountAuthorized());
            SwingUtilities.invokeAndWait(() ->
                    assertEquals("Sign in", ((AbstractButton) findNamed(panel.get(), "account-status-chip")).getText()));
        } finally { SwingUtilities.invokeAndWait(() -> panel.get().close()); }
    }

    @Test void consoleDiagnosticsLivePlayersTabCyclingAndSnippetsWork() throws Exception {
        assertEquals("eula", ServerConsolePanel.detectDiagnostic("You need to agree to the EULA in order to run the server.").id);
        assertEquals("port", ServerConsolePanel.detectDiagnostic("**** FAILED TO BIND TO PORT! Address already in use").id);
        assertEquals("java", ServerConsolePanel.detectDiagnostic("UnsupportedClassVersionError: compiled by a more recent version of the Java Runtime").id);
        assertEquals("oom", ServerConsolePanel.detectDiagnostic("java.lang.OutOfMemoryError: Java heap space").id);
        assertEquals("__DISCOVER__", ServerConsolePanel.detectDiagnostic("org.bukkit.plugin.UnknownDependencyException: Vault").commandOrSpecial);

        List<String> checkMatches = ServerConsolePanel.autocompleteMatches(".check");
        assertTrue(checkMatches.size() >= 5, "Multi-match Tab cycling covers all .check* commands: " + checkMatches);

        AtomicReference<ServerConsolePanel> consoleRef = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> consoleRef.set(new ServerConsolePanel(new JPanel(), false, null, null)));
        try {
            SwingUtilities.invokeAndWait(() -> {
                consoleRef.get().appendSampleLine("[22:40:12] [Server thread/INFO] Alex joined the game");
                consoleRef.get().appendSampleLine("[22:40:15] [Server thread/ERROR] **** FAILED TO BIND TO PORT!");
                consoleRef.get().addCustomSnippet("say Welcome to AutoPlug!");
            });
            awaitUi(() -> consoleRef.get().onlinePlayers().contains("Alex") && consoleRef.get().activeDiagnostic() != null);
            SwingUtilities.invokeAndWait(() -> {
                assertEquals("Players: 1", ((AbstractButton) findNamed(consoleRef.get(), "console-players-pill")).getText());
                assertTrue(findNamed(consoleRef.get(), "console-diagnostic-banner").isVisible());
                assertEquals(Collections.singletonList("say Welcome to AutoPlug!"), consoleRef.get().customSnippets());
                consoleRef.get().appendSampleLine("[22:42:00] [Server thread/INFO] Alex left the game");
            });
            awaitUi(() -> consoleRef.get().onlinePlayers().isEmpty());
            SwingUtilities.invokeAndWait(() ->
                    assertEquals("Players: 0", ((AbstractButton) findNamed(consoleRef.get(), "console-players-pill")).getText()));
        } finally { SwingUtilities.invokeAndWait(() -> consoleRef.get().close()); }
    }

    @Test void onlineWorldsConsoleSettingsMemoryAndDeduplicationWork() throws Exception {
        AtomicReference<SettingsInfo> saved = new AtomicReference<>();
        CountDownLatch savedLatch = new CountDownLatch(1);
        LauncherActions actions = new LauncherActions() {
            @Override public SettingsInfo settings() {
                SettingsInfo s = new SettingsInfo();
                s.maxMemoryMb = 6144; s.jvmArgs = "-XX:+UseG1GC"; s.fullscreen = false;
                s.windowWidth = 1600; s.windowHeight = 900; s.onLaunchBehavior = "Minimize";
                return s;
            }
            @Override public void saveSettings(SettingsInfo s) { saved.set(s); savedLatch.countDown(); }
            @Override public List<WorldInfo> worlds() {
                return Collections.singletonList(new WorldInfo("ow", "Friends Realm", "p", "c", directory.toString(), "", true, false, "1.21.1"));
            }
            @Override public String serverLog(String id) { return "[22:40:12] [Server thread/INFO] Alex joined the game\n"; }
        };
        AtomicReference<DashboardPanel> panel = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            FlatDarkLaf.setup();
            panel.set(new DashboardPanel(actions, new ServerBrowserService(directory.resolve("servers.json"), directory.resolve("servers.dat")), false));
        });
        try {
            awaitUi(() -> ((JProgressBar) findNamed(panel.get(), "activity-progress")).getValue() == 100);
            SwingUtilities.invokeAndWait(() -> {
                // De-duplicated Profiles top bar (no redundant "Packs & content" button)
                assertNull(findButton(findNamed(panel.get(), "profile-top-strip"), "Packs & content"));

                // Online Worlds uses the new overhauled obsidian ANSI ServerConsolePanel
                findButton(panel.get(), "Server Manager").doClick();
                ((AbstractButton) findNamed(panel.get(), "manager-tab-online-worlds")).doClick();
                assertNotNull(findNamed(panel.get(), "online-world-console"));

                // Enriched Settings controls load & save real values
                findButton(panel.get(), "Settings").doClick();
                JSlider mem = (JSlider) findNamed(panel.get(), "settings-memory-slider");
                assertEquals(6144, mem.getValue());
                mem.setValue(8192);
                ((JTextField) findNamed(panel.get(), "settings-jvm-args")).setText("-XX:+UseG1GC -XX:+DisableExplicitGC");
                ((JSpinner) findNamed(panel.get(), "settings-window-width")).setValue(1920);
                ((JSpinner) findNamed(panel.get(), "settings-window-height")).setValue(1080);
                findButton(findNamed(panel.get(), "page-Settings"), "Save settings").doClick();
            });
            assertTrue(savedLatch.await(4, TimeUnit.SECONDS));
            assertEquals(8192, saved.get().maxMemoryMb);
            assertEquals("-XX:+UseG1GC -XX:+DisableExplicitGC", saved.get().jvmArgs);
            assertEquals(1920, saved.get().windowWidth);
            assertEquals(1080, saved.get().windowHeight);
            assertEquals("Minimize", saved.get().onLaunchBehavior);
        } finally { SwingUtilities.invokeAndWait(() -> panel.get().close()); }
    }

    private static Path writeSingleEntryZip(Path dest, String entryName, String content) throws Exception {
        try (java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(Files.newOutputStream(dest))) {
            zos.putNextEntry(new java.util.zip.ZipEntry(entryName));
            zos.write(content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        return dest;
    }

    /** Offscreen fixture preview; does not initialize AutoPlug, sign in, or contact public servers. */
    public static void main(String[] args) throws Exception {
        Path output = Paths.get(args.length == 0 ? "target/dashboard-preview" : args[0]); Files.createDirectories(output);
        int width = args.length > 1 ? Integer.parseInt(args[1]) : 1200;
        int height = args.length > 2 ? Integer.parseInt(args[2]) : 820;
        Path data = Files.createTempDirectory("autoplug-dashboard-preview-");
        AtomicReference<DashboardPanel> panel = new AtomicReference<>(); CountDownLatch calls = new CountDownLatch(3);
        SwingUtilities.invokeAndWait(() -> {
            if (args.length > 3 && "dark".equalsIgnoreCase(args[3])) FlatDarkLaf.setup(); else FlatLightLaf.setup();
            com.osiris.autoplug.client.utils.GD.TARGET = com.osiris.autoplug.client.Target.MINECRAFT_SERVER;
            panel.set(new DashboardPanel(fixtures(new AtomicBoolean(), calls), new ServerBrowserService(data.resolve("servers.json"), data.resolve("servers.dat")), true));
        });
        calls.await(4, TimeUnit.SECONDS);
        // The empty local import finishes before injecting render-only examples; no server is pinged.
        awaitUi(() -> ((JProgressBar) findNamed(panel.get(), "activity-progress")).getValue() == 100);
        SwingUtilities.invokeAndWait(() -> {
            SavedServer online = new SavedServer("Quiet Cove", "cove.example.invalid"), unavailable = new SavedServer("Skyline Survival", "skyline.example.invalid:25566"), checking = new SavedServer("Weekend Adventure", "weekend.example.invalid");
            Map<String, ServerStatus> statuses = new LinkedHashMap<>();
            statuses.put(online.address, onlineStatus("A relaxed place to build, explore, and meet friends.\nNew adventures every weekend.", "Paper 1.21.1"));
            statuses.put(unavailable.address, new ServerStatus(false, "", "", 0, 0, 0, 0, "Could not reach the server. Try again when it is online."));
            panel.get().displayServers(Arrays.asList(online, unavailable, checking), statuses);
        });
        try {
            // Seed sample ANSI/semantic log lines in console & showcase items in Discover for realistic offline previews
            SwingUtilities.invokeAndWait(() -> {
                if (panel.get().discoverPanel() != null) {
                    panel.get().discoverPanel().showItems(DiscoverPanel.defaultShowcaseItems());
                }
                if (panel.get().consolePanel() != null) {
                    panel.get().consolePanel().appendSampleLine("[22:40:01] [AutoPlug] [INFO] AutoPlug 11.0 initialized — checking server, plugins & mods...");
                    panel.get().consolePanel().appendSampleLine("[22:40:02] [Server thread/INFO] Starting minecraft server version 1.21.1 (Paper)");
                    panel.get().consolePanel().appendSampleLine("[22:40:03] [Server thread/INFO] Preparing spawn area: 100%");
                    panel.get().consolePanel().appendSampleLine("[22:40:04] [Server thread/INFO] Done (2.418s)! For help, type \"help\"");
                    panel.get().consolePanel().appendSampleLine("[22:40:12] [Server thread/INFO] Alex joined the game");
                    panel.get().consolePanel().appendSampleLine("[22:40:18] [Server thread/WARN] Can't keep up! Is the server overloaded? Running 2140ms behind");
                    panel.get().consolePanel().appendSampleLine("[22:40:25] [AutoPlug] [INFO] \u001B[32mAll 14 plugins & 8 mods are up to date.\u001B[0m");
                    panel.get().consolePanel().appendSampleLine("[22:40:31] [Server thread/ERROR] [ExamplePlugin] Failed to sync leaderboard: timeout");
                }
            });
            Thread.sleep(220);
            for (String view : new String[]{"Server Browser", "Worlds", "Discover", "Profiles", "Server Manager", "Settings"}) {
                SwingUtilities.invokeAndWait(() -> {
                    findButton(panel.get(), view).doClick();
                    if ("Server Manager".equals(view)) {
                        AbstractButton cTab = (AbstractButton) findNamed(panel.get(), "manager-tab-console");
                        if (cTab != null) cTab.doClick();
                    }
                });
                Thread.sleep(50);
                SwingUtilities.invokeAndWait(() -> {
                    try {
                    panel.get().setSize(width, height); for (int pass = 0; pass < 3; pass++) layout(panel.get());
                    BufferedImage bitmap = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
                    Graphics2D graphics = bitmap.createGraphics();
                    graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                    graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    panel.get().printAll(graphics); graphics.dispose();
                    ImageIO.write(bitmap, "png", output.resolve(view.toLowerCase().replace(' ', '-') + ".png").toFile());
                    } catch (Exception e) { throw new RuntimeException(e); }
                });
            }
            // Render hovered tile previews (centered Play icon watermark + 3 bottom utility actions)
            String[][] hoverShots = {
                    {"Server Browser", "server-cove.example.invalid", "server-hover.png"},
                    {"Worlds", "world-local:cottage", "world-hover.png"},
                    {"Profiles", "profile-vanilla", "profile-hover.png"}
            };
            for (String[] shot : hoverShots) {
                SwingUtilities.invokeAndWait(() -> {
                    findButton(panel.get(), shot[0]).doClick();
                    panel.get().setSize(width, height);
                    for (int pass = 0; pass < 3; pass++) layout(panel.get());
                    Container card = findNamed(panel.get(), shot[1]);
                    if (card != null) {
                        card.dispatchEvent(new java.awt.event.MouseEvent(card, java.awt.event.MouseEvent.MOUSE_ENTERED,
                                System.currentTimeMillis(), 0, 20, 20, 0, false));
                        layout(panel.get());
                    }
                    try {
                        BufferedImage bitmap = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
                        Graphics2D graphics = bitmap.createGraphics();
                        graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                        graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                        panel.get().printAll(graphics); graphics.dispose();
                        ImageIO.write(bitmap, "png", output.resolve(shot[2]).toFile());
                    } catch (Exception e) { throw new RuntimeException(e); }
                });
            }
            // Also render Profiles inline Packs & Browse views
            SwingUtilities.invokeAndWait(() -> findButton(panel.get(), "Profiles").doClick());
            for (String ptab : new String[]{"profile-tab-packs", "profile-tab-browse"}) {
                SwingUtilities.invokeAndWait(() -> {
                    AbstractButton tab = (AbstractButton) findNamed(panel.get(), ptab);
                    if (tab != null) tab.doClick();
                });
                Thread.sleep(80);
                SwingUtilities.invokeAndWait(() -> {
                    try {
                        panel.get().setSize(width, height); for (int pass = 0; pass < 3; pass++) layout(panel.get());
                        BufferedImage bitmap = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
                        Graphics2D graphics = bitmap.createGraphics();
                        graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                        graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                        panel.get().printAll(graphics); graphics.dispose();
                        ImageIO.write(bitmap, "png", output.resolve(ptab + ".png").toFile());
                    } catch (Exception e) { throw new RuntimeException(e); }
                });
            }
            // Also render Server Manager sub-tabs (Online Worlds, AutoPlug Config)
            SwingUtilities.invokeAndWait(() -> findButton(panel.get(), "Server Manager").doClick());
            for (String sub : new String[]{"manager-tab-online-worlds", "manager-tab-autoplug-config"}) {
                SwingUtilities.invokeAndWait(() -> {
                    AbstractButton tab = (AbstractButton) findNamed(panel.get(), sub);
                    if (tab != null) tab.doClick();
                });
                Thread.sleep(250);
                SwingUtilities.invokeAndWait(() -> {
                    try {
                        panel.get().setSize(width, height); for (int pass = 0; pass < 3; pass++) layout(panel.get());
                        BufferedImage bitmap = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
                        Graphics2D graphics = bitmap.createGraphics();
                        graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                        graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                        panel.get().printAll(graphics); graphics.dispose();
                        ImageIO.write(bitmap, "png", output.resolve(sub + ".png").toFile());
                    } catch (Exception e) { throw new RuntimeException(e); }
                });
            }
        } finally { SwingUtilities.invokeAndWait(() -> panel.get().close()); }
    }

    private static LauncherActions fixtures(AtomicBoolean onEventThread, CountDownLatch calls) {
        return new LauncherActions() {
            private void called() { if (SwingUtilities.isEventDispatchThread()) onEventThread.set(true); calls.countDown(); }
            @Override public List<ProfileInfo> profiles() {
                called(); return Arrays.asList(
                        new ProfileInfo("vanilla", "Everyday Minecraft", "1.21.1", "VANILLA", "MODS", "/profiles/everyday", false),
                        new ProfileInfo("fabric", "Exploration pack", "1.21.1", "FABRIC", "MODS", "/profiles/exploration", false),
                        new ProfileInfo("paper", "Friends server", "1.21.1", "PAPER", "PLUGINS", "/profiles/friends", false),
                        new ProfileInfo("template", "My base template", "1.21.1", "FABRIC", "MODS", "/profiles/base", true));
            }
            @Override public List<WorldInfo> worlds() {
                called(); return Arrays.asList(new WorldInfo("local:cottage", "Lakeside cottage", "", "", "/.minecraft/saves/Lakeside cottage", "", false, true, "1.21.1", false, 1791072000000L, 184549376, true, Arrays.asList("vanilla"), false, false, true),
                        new WorldInfo("cove", "Quiet Cove", "paper", "vanilla", "/worlds/quiet-cove", "", false, false, "1.21.1", true, 1790990000000L, 597688320, true, Arrays.asList("vanilla", "file/terrain"), true, false, false),
                        new WorldInfo("local:archive", "An old adventure", "", "", "/.minecraft/saves/An old adventure", "", false, true, ""));
            }
            @Override public SettingsInfo settings() { called(); SettingsInfo settings = new SettingsInfo(); settings.authenticated = true; settings.account = "Alex (Microsoft)"; settings.defaultProfile = "vanilla"; settings.java17 = "/runtimes/java-17/bin/java"; settings.java21 = "/runtimes/java-21/bin/java"; return settings; }
        };
    }
    private static AbstractButton findButton(Container container, String text) {
        for (Component component : container.getComponents()) {
            if (component instanceof AbstractButton && text.equals(((AbstractButton) component).getText())) return (AbstractButton) component;
            if (component instanceof Container) { AbstractButton found = findButton((Container) component, text); if (found != null) return found; }
        }
        return null;
    }
    private static AbstractButton findAccessibleButton(Container container, String name) {
        for (Component component : container.getComponents()) {
            if (component instanceof AbstractButton && name.equals(component.getAccessibleContext().getAccessibleName())) return (AbstractButton) component;
            if (component instanceof Container) { AbstractButton found = findAccessibleButton((Container) component, name); if (found != null) return found; }
        } return null;
    }
    private static JTextField findTextField(Container container) {
        for (Component component : container.getComponents()) {
            if (component instanceof JTextField) return (JTextField) component;
            if (component instanceof Container) { JTextField found = findTextField((Container) component); if (found != null) return found; }
        } return null;
    }
    private static Container findNamed(Container container, String name) {
        if (name.equals(container.getName())) return container;
        for (Component child : container.getComponents()) if (child instanceof Container) {
            Container found = findNamed((Container) child, name); if (found != null) return found;
        }
        return null;
    }
    private static boolean containsText(Container container, String text) {
        if (container instanceof JLabel && ((JLabel) container).getText() != null && ((JLabel) container).getText().contains(text)) return true;
        if (container instanceof JTextArea && ((JTextArea) container).getText().contains(text)) return true;
        for (Component child : container.getComponents()) if (child instanceof Container && containsText((Container) child, text)) return true;
        return false;
    }
    private static void awaitUi(java.util.function.BooleanSupplier condition) throws Exception {
        AtomicBoolean satisfied = new AtomicBoolean(); long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
        while (!satisfied.get() && System.nanoTime() < deadline) {
            SwingUtilities.invokeAndWait(() -> satisfied.set(condition.getAsBoolean()));
            if (!satisfied.get()) Thread.sleep(20);
        }
        assertTrue(satisfied.get(), "Dashboard update did not arrive");
    }
    private static void layout(Container container) { container.doLayout(); for (Component component : container.getComponents()) if (component instanceof Container) layout((Container) component); }
}
