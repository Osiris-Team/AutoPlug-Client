package com.osiris.autoplug.client.ui;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.osiris.autoplug.client.tasks.updater.mods.ModrinthAPI;
import com.osiris.autoplug.client.ui.LauncherActions.ProfileInfo;

import javax.imageio.ImageIO;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.function.Consumer;

/**
 * First-class Minecraft content discovery hub: search, paginate, inspect, and 1-click install/uninstall
 * Modpacks (with automatic profile creation), Mods (with Vanilla-loader guard & automatic required dependencies),
 * Plugins, Resource Packs, Shader Packs, and Datapacks directly into any profile.
 */
final class DiscoverPanel extends JPanel implements AutoCloseable {

    static final class DiscoverItem {
        final String projectId;
        final String slug;
        final String title;
        final String author;
        final String description;
        final String projectType;
        final String iconUrl;
        final long downloads;

        DiscoverItem(String projectId, String slug, String title, String author, String description,
                     String projectType, String iconUrl, long downloads) {
            this.projectId = projectId;
            this.slug = slug;
            this.title = title;
            this.author = author;
            this.description = description;
            this.projectType = projectType == null ? "mod" : projectType.toLowerCase(Locale.ROOT);
            this.iconUrl = iconUrl == null ? "" : iconUrl;
            this.downloads = downloads;
        }
    }

    @FunctionalInterface
    interface SearchBackend {
        List<DiscoverItem> search(String query, String projectType, String sortIndex, String loader, int offset) throws Exception;
    }

    @FunctionalInterface
    interface ProfileCreator {
        ProfileInfo create(String name, String gameVersion, String loader, String type) throws Exception;
    }

    private static final int PAGE_SIZE = 24;
    private static final String[][] CATEGORIES = {
            {"all", "All"},
            {"modpack", "Modpacks"},
            {"mod", "Mods"},
            {"plugin", "Plugins"},
            {"resourcepack", "Resource Packs"},
            {"shader", "Shaders"},
            {"datapack", "Datapacks"}
    };

    private static final String[] QUICK_TAGS = {"Optimization", "Shaders", "Vanilla+", "Tech", "Magic", "Multiplayer"};

    private final SearchBackend backend;
    private final Consumer<String> linkOpener;
    private final Runnable onInstalled;
    private final ProfileCreator profileCreator;
    private final boolean liveNetwork;

    private final JTextField searchField = new JTextField(22);
    private final JComboBox<String> sortCombo = new JComboBox<>(new String[]{"Downloads", "Relevance", "Updated", "Newest"});
    private final JComboBox<Object> targetProfileCombo = new JComboBox<>();
    private final Map<String, JToggleButton> categoryButtons = new LinkedHashMap<>();
    private final JPanel resultsContainer = DashboardTheme.transparent(DashboardTheme.verticalStack());
    private final JButton loadMoreBtn = new JButton("Load more results", DashboardTheme.icon("refresh", 12));
    private final JLabel statusLabel = new JLabel("Browse & install Mods, Modpacks, Plugins, Resource Packs, Shaders & Datapacks.");
    private final Map<String, ImageIcon> iconCache = new ConcurrentHashMap<>();

    private final ExecutorService worker = Executors.newFixedThreadPool(3, r -> {
        Thread t = new Thread(r, "autoplug-discover");
        t.setDaemon(true);
        return t;
    });

    private volatile boolean closed;
    private volatile boolean loadedOnce;
    private volatile long searchGeneration;
    private boolean updatingProfiles;
    private boolean userPickedTarget;
    private String activeCategory = "all";
    private int currentOffset = 0;
    private boolean hasMoreResults = false;
    private List<DiscoverItem> currentItems = new ArrayList<>();
    private List<ProfileInfo> allProfiles = Collections.emptyList();
    private Set<String> installedProjectIds = Collections.emptySet();
    private Map<String, Path> installedFileByToken = Collections.emptyMap();

    DiscoverPanel(boolean liveNetwork, Consumer<String> linkOpener, Runnable onInstalled, ProfileCreator profileCreator) {
        this(liveNetwork, DiscoverPanel::searchModrinthLive, linkOpener, onInstalled, profileCreator);
    }

    DiscoverPanel(boolean liveNetwork, SearchBackend backend, Consumer<String> linkOpener, Runnable onInstalled, ProfileCreator profileCreator) {
        super(new BorderLayout(0, 6));
        this.liveNetwork = liveNetwork;
        this.backend = backend;
        this.linkOpener = linkOpener != null ? linkOpener : url -> {};
        this.onInstalled = onInstalled != null ? onInstalled : () -> {};
        this.profileCreator = profileCreator;
        setOpaque(false);
        setName("page-Discover");

        // --- Row 1: Compact Search + Sort + Target Profile ---
        JPanel topBar = DashboardTheme.chromeBar(new BorderLayout(6, 0));
        topBar.setName("discover-top-strip");

        JPanel leftSearch = DashboardTheme.transparent(new DashboardPanel.WrapLayout(FlowLayout.LEFT, 4, 0));
        searchField.setName("discover-search");
        DashboardTheme.compact(searchField);
        searchField.setPreferredSize(new Dimension(235, 24));
        searchField.putClientProperty("JTextField.placeholderText", "Search mods, modpacks, plugins, shaders, resource packs…");
        searchField.addActionListener(e -> triggerSearch());
        leftSearch.add(searchField);

        JButton searchBtn = DashboardTheme.primary(compactBtn("Search", "ping", this::triggerSearch));
        searchBtn.setName("discover-search-btn");
        leftSearch.add(searchBtn);

        sortCombo.setName("discover-sort");
        DashboardTheme.compact(sortCombo);
        sortCombo.setToolTipText("Sort discovery results");
        sortCombo.addActionListener(e -> { if (liveNetwork && loadedOnce) triggerSearch(); });
        leftSearch.add(sortCombo);
        topBar.add(leftSearch, BorderLayout.CENTER);

        JPanel rightTarget = DashboardTheme.transparent(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        JLabel installLbl = new JLabel("Install to:");
        installLbl.putClientProperty("html.disable", Boolean.TRUE);
        installLbl.setFont(installLbl.getFont().deriveFont(Font.BOLD, 11f));
        DashboardTheme.tint(installLbl, false);
        rightTarget.add(installLbl);

        targetProfileCombo.setName("discover-target-profile");
        DashboardTheme.compact(targetProfileCombo);
        targetProfileCombo.setPreferredSize(new Dimension(168, 24));
        targetProfileCombo.setToolTipText("Choose which profile receives 1-click installs (auto-detects installed items & loader compatibility)");
        targetProfileCombo.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> l, Object value, int index, boolean sel, boolean focus) {
                JLabel lbl = (JLabel) super.getListCellRendererComponent(l, "", index, sel, focus);
                lbl.putClientProperty("html.disable", Boolean.TRUE);
                if (value instanceof ProfileInfo) {
                    ProfileInfo p = (ProfileInfo) value;
                    lbl.setText(index < 0 ? p.name : p.name + " · " + DashboardPanel.shortLoaderLabel(p.loader));
                } else {
                    lbl.setText("No profile selected");
                }
                return lbl;
            }
        });
        targetProfileCombo.addActionListener(e -> {
            if (!updatingProfiles) userPickedTarget = true;
            refreshInstalledIndex();
            renderFiltered(currentItems);
        });
        rightTarget.add(targetProfileCombo);
        topBar.add(rightTarget, BorderLayout.EAST);

        // --- Row 2: 1-Click Category Pills + Curated Quick-Explore Tags ---
        JPanel filterBar = DashboardTheme.chromeBar(new BorderLayout(6, 0));
        filterBar.setName("discover-category-strip");

        ButtonGroup catGroup = new ButtonGroup();
        JPanel catRow = DashboardTheme.transparent(new DashboardPanel.WrapLayout(FlowLayout.LEFT, 3, 0));
        for (String[] cat : CATEGORIES) {
            JToggleButton btn = new JToggleButton(cat[1]);
            btn.setName("discover-cat-" + cat[0]);
            DashboardTheme.segment(btn);
            btn.setFont(btn.getFont().deriveFont(Font.BOLD, 11f));
            btn.setMargin(new Insets(2, 7, 2, 7));
            btn.addActionListener(e -> {
                activeCategory = cat[0];
                if (liveNetwork && loadedOnce) triggerSearch();
                else renderFiltered(currentItems);
            });
            catGroup.add(btn);
            categoryButtons.put(cat[0], btn);
            catRow.add(btn);
            if ("all".equals(cat[0])) btn.setSelected(true);
        }
        filterBar.add(catRow, BorderLayout.WEST);

        JPanel quickRow = DashboardTheme.transparent(new DashboardPanel.WrapLayout(FlowLayout.RIGHT, 3, 0));
        for (String tag : QUICK_TAGS) {
            JButton chip = new JButton(tag);
            DashboardTheme.compact(chip);
            chip.setFont(chip.getFont().deriveFont(10.5f));
            chip.setMargin(new Insets(1, 6, 1, 6));
            chip.setToolTipText("Quick search: " + tag);
            chip.addActionListener(e -> {
                searchField.setText(tag);
                if ("Shaders".equalsIgnoreCase(tag)) selectCategory("shader");
                else if ("Multiplayer".equalsIgnoreCase(tag)) selectCategory("plugin");
                if (liveNetwork) triggerSearch();
                else renderFiltered(currentItems);
            });
            quickRow.add(chip);
        }
        filterBar.add(quickRow, BorderLayout.EAST);

        JPanel headerStack = DashboardTheme.transparent(new BorderLayout(0, 4));
        headerStack.add(topBar, BorderLayout.NORTH);
        headerStack.add(filterBar, BorderLayout.SOUTH);
        add(headerStack, BorderLayout.NORTH);

        // --- Center: Scrollable Top-Anchored Content Cards + Load More ---
        loadMoreBtn.setName("discover-load-more");
        DashboardTheme.compact(loadMoreBtn);
        loadMoreBtn.setVisible(false);
        loadMoreBtn.addActionListener(e -> loadMore());

        JPanel topAnchor = DashboardTheme.transparent(new BorderLayout(0, 6));
        topAnchor.add(resultsContainer, BorderLayout.NORTH);
        JPanel loadMoreWrap = DashboardTheme.transparent(new FlowLayout(FlowLayout.CENTER, 0, 6));
        loadMoreWrap.add(loadMoreBtn);
        topAnchor.add(loadMoreWrap, BorderLayout.CENTER);
        JScrollPane scroll = DashboardTheme.scroll(topAnchor);
        scroll.getVerticalScrollBar().setUnitIncrement(24);
        add(scroll, BorderLayout.CENTER);

        // --- Footer micro status ---
        statusLabel.setName("discover-status");
        statusLabel.putClientProperty("html.disable", Boolean.TRUE);
        statusLabel.setFont(statusLabel.getFont().deriveFont(10.5f));
        DashboardTheme.tint(statusLabel, false);
        statusLabel.setBorder(new EmptyBorder(0, 2, 0, 2));
        add(statusLabel, BorderLayout.SOUTH);

        // Drag-and-drop local content directly into the chosen profile
        PackContentPanel.installFileDropTarget(this, this::handleDroppedFiles);
    }

    void focusSearch() {
        searchField.requestFocusInWindow();
        searchField.selectAll();
    }

    void refreshDiscover() {
        refreshInstalledIndex();
        if (liveNetwork) triggerSearch();
        else renderFiltered(currentItems);
    }

    void setProfiles(List<ProfileInfo> profiles, String defaultProfileId) {
        this.allProfiles = profiles == null ? Collections.emptyList() : new ArrayList<>(profiles);
        Object prev = targetProfileCombo.getSelectedItem();
        String wantedId = (userPickedTarget && prev instanceof ProfileInfo)
                ? ((ProfileInfo) prev).id
                : (defaultProfileId != null && !defaultProfileId.isEmpty() ? defaultProfileId
                : (prev instanceof ProfileInfo ? ((ProfileInfo) prev).id : null));
        updatingProfiles = true;
        try {
            targetProfileCombo.removeAllItems();
            if (allProfiles.isEmpty()) return;
            ProfileInfo chosen = null;
            for (ProfileInfo p : allProfiles) {
                if (p.template || DashboardPanel.isAutoAdaptedVariant(p)) continue;
                targetProfileCombo.addItem(p);
                if (wantedId != null && p.id.equals(wantedId)) chosen = p;
            }
            if (chosen != null) targetProfileCombo.setSelectedItem(chosen);
            else if (targetProfileCombo.getItemCount() > 0) targetProfileCombo.setSelectedIndex(0);
        } finally {
            updatingProfiles = false;
        }
        refreshInstalledIndex();
        if (!currentItems.isEmpty()) renderFiltered(currentItems);
    }

    void onActivated() {
        refreshInstalledIndex();
        if (!loadedOnce) {
            loadedOnce = true;
            if (liveNetwork) triggerSearch();
            else showItems(defaultShowcaseItems());
        } else {
            renderFiltered(currentItems);
        }
    }

    void selectCategory(String cat) {
        activeCategory = cat;
        JToggleButton btn = categoryButtons.get(cat);
        if (btn != null) btn.setSelected(true);
    }

    /** Populates cards synchronously (used by tests & offline previews without hitting the internet). */
    void showItems(List<DiscoverItem> items) {
        this.currentItems = items == null ? new ArrayList<>() : new ArrayList<>(items);
        if (!this.currentItems.isEmpty()) loadedOnce = true;
        hasMoreResults = false;
        loadMoreBtn.setVisible(false);
        refreshInstalledIndex();
        renderFiltered(this.currentItems);
    }

    void triggerSearch() {
        currentOffset = 0;
        runSearchPage(false);
    }

    private void loadMore() {
        currentOffset += PAGE_SIZE;
        runSearchPage(true);
    }

    private void runSearchPage(boolean append) {
        loadedOnce = true;
        String query = searchField.getText().trim();
        String category = activeCategory;
        String sort = String.valueOf(sortCombo.getSelectedItem()).toLowerCase(Locale.ROOT);
        ProfileInfo target = selectedProfile();
        String loader = target != null ? target.loader : "";
        int offset = currentOffset;
        long gen = ++searchGeneration;
        loadMoreBtn.setEnabled(false);
        statusLabel.setText((append ? "Loading more from Modrinth" : "Searching Modrinth" + (query.isEmpty() ? " trending " + categoryLabel(category) : " for \"" + query + "\"")) + "…");

        if (closed) return;
        try {
            worker.submit(() -> {
                try {
                    List<DiscoverItem> hits = backend.search(query, category, sort, loader, offset);
                    SwingUtilities.invokeLater(() -> {
                        if (closed || gen != searchGeneration) return;
                        if (append) {
                            currentItems = new ArrayList<>(currentItems);
                            currentItems.addAll(hits);
                        } else {
                            currentItems = new ArrayList<>(hits);
                        }
                        hasMoreResults = hits.size() >= PAGE_SIZE;
                        loadMoreBtn.setVisible(hasMoreResults);
                        loadMoreBtn.setEnabled(true);
                        refreshInstalledIndex();
                        renderFiltered(currentItems);
                        statusLabel.setText(currentItems.isEmpty()
                                ? "No results found. Try another search term or switch category to All."
                                : "Showing " + currentItems.size() + " Minecraft results from Modrinth — 1-click Install includes required dependencies.");
                    });
                } catch (Exception ex) {
                    SwingUtilities.invokeLater(() -> {
                        if (closed || gen != searchGeneration) return;
                        loadMoreBtn.setEnabled(true);
                        statusLabel.setText("Could not reach Modrinth (" + ex.getMessage() + "). Check your connection and click Search.");
                    });
                }
            });
        } catch (RejectedExecutionException ignored) { }
    }

    /** Refreshes the quick lookup index of already-installed Modrinth IDs & filenames for the selected target profile. */
    private void refreshInstalledIndex() {
        ProfileInfo profile = selectedProfile();
        if (profile == null || profile.directory == null || profile.directory.isEmpty()) {
            installedProjectIds = Collections.emptySet();
            installedFileByToken = Collections.emptyMap();
            return;
        }
        Path root = Paths.get(profile.directory).toAbsolutePath().normalize();
        installedProjectIds = PackContentPanel.readCollectionModrinthIds(root);
        Map<String, Path> byToken = new LinkedHashMap<>();
        for (PackContentPanel.InstalledItem item : PackContentPanel.scanInstalled(root, false, "All")) {
            String base = item.displayName.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "");
            byToken.put(base, item.path);
        }
        installedFileByToken = byToken;
    }

    Path findInstalledPath(DiscoverItem item) {
        if (item == null) return null;
        if (!item.projectId.isEmpty() && installedProjectIds.contains(item.projectId)) {
            // Also try to locate the actual file for 1-click uninstall
            String slugToken = item.slug.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "");
            for (Map.Entry<String, Path> e : installedFileByToken.entrySet()) {
                if (!slugToken.isEmpty() && e.getKey().contains(slugToken)) return e.getValue();
            }
            return Paths.get(item.slug); // Sentinel: known installed via collection.json
        }
        String slugToken = item.slug.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "");
        if (slugToken.length() >= 3) {
            for (Map.Entry<String, Path> e : installedFileByToken.entrySet()) {
                if (e.getKey().contains(slugToken)) return e.getValue();
            }
        }
        return null;
    }

    private void renderFiltered(List<DiscoverItem> items) {
        resultsContainer.removeAll();
        int shown = 0;
        for (DiscoverItem item : items) {
            if (!"all".equals(activeCategory) && !activeCategory.equalsIgnoreCase(item.projectType)) continue;
            resultsContainer.add(buildItemCard(item));
            resultsContainer.add(Box.createVerticalStrut(5));
            shown++;
        }
        if (shown == 0) {
            JPanel empty = DashboardTheme.surface(new BorderLayout(), 16);
            JLabel msg = new JLabel("No matching content in this category. Try \"All\" or enter a search query.", SwingConstants.CENTER);
            msg.putClientProperty("html.disable", Boolean.TRUE);
            DashboardTheme.tint(msg, false);
            empty.add(msg, BorderLayout.CENTER);
            resultsContainer.add(empty);
        }
        resultsContainer.revalidate();
        resultsContainer.repaint();
    }

    private JPanel buildItemCard(DiscoverItem item) {
        JPanel card = DashboardComponents.listRowPanel(new BorderLayout(10, 0));
        card.setName("discover-item-" + item.slug);
        card.setBorder(new EmptyBorder(7, 10, 7, 10));

        DashboardComponents.TileArt art = new DashboardComponents.TileArt(item.title, item.slug);
        art.setPreferredSize(new Dimension(44, 44));
        art.setInset(1);
        art.setForcedColor(categoryColor(item.projectType));
        if (!item.iconUrl.isEmpty()) {
            ImageIcon cached = iconCache.get(item.iconUrl);
            if (cached != null) art.setIcon(cached);
            else if (liveNetwork) loadIconAsync(item.iconUrl, art);
        }
        card.add(art, BorderLayout.WEST);

        Path installedPath = findInstalledPath(item);
        boolean isInstalled = installedPath != null;

        JPanel mid = DashboardTheme.transparent(new BorderLayout(0, 2));
        JPanel titleRow = DashboardTheme.transparent(new FlowLayout(FlowLayout.LEFT, 5, 0));
        JLabel titleLbl = new JLabel(item.title);
        titleLbl.putClientProperty("html.disable", Boolean.TRUE);
        titleLbl.setFont(titleLbl.getFont().deriveFont(Font.BOLD, 12.5f));
        titleLbl.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        titleLbl.setToolTipText("Click for details");
        titleLbl.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent e) {
                if (SwingUtilities.isLeftMouseButton(e)) showItemDetails(item);
            }
        });
        titleRow.add(titleLbl);

        Color catColor = categoryColor(item.projectType);
        titleRow.add(DashboardTheme.badge(categoryLabel(item.projectType),
                new Color(catColor.getRed(), catColor.getGreen(), catColor.getBlue(), 42), catColor));

        if (isInstalled) {
            JLabel installedPill = DashboardTheme.badge("Installed ✓", new Color(16, 185, 129, 44), DashboardTheme.onlineColor());
            installedPill.setName("discover-installed-badge-" + item.slug);
            titleRow.add(installedPill);
        }

        JLabel metaLbl = new JLabel("by " + item.author + " · " + formatDownloads(item.downloads) + " downloads");
        metaLbl.putClientProperty("html.disable", Boolean.TRUE);
        metaLbl.setFont(metaLbl.getFont().deriveFont(10.5f));
        DashboardTheme.tint(metaLbl, false);
        titleRow.add(metaLbl);

        JLabel descLbl = new JLabel(item.description);
        descLbl.putClientProperty("html.disable", Boolean.TRUE);
        descLbl.setFont(descLbl.getFont().deriveFont(11f));
        DashboardTheme.tint(descLbl, false);

        mid.add(titleRow, BorderLayout.NORTH);
        mid.add(descLbl, BorderLayout.CENTER);
        card.add(mid, BorderLayout.CENTER);

        JPanel right = DashboardTheme.transparent(new FlowLayout(FlowLayout.RIGHT, 4, 8));
        if (isInstalled && Files.isRegularFile(installedPath)) {
            JButton removeBtn = compactBtn("Uninstall", "delete", () -> uninstallItem(item, installedPath));
            removeBtn.setName("discover-uninstall-" + item.slug);
            right.add(removeBtn);
        } else {
            JButton installBtn = DashboardTheme.primary(compactBtn(isInstalled ? "Reinstall" : "Install", "import", () -> {}));
            installBtn.setName("discover-install-" + item.slug);
            installBtn.addActionListener(e -> installItem(item, installBtn));
            right.add(installBtn);
        }

        JButton webBtn = new JButton(DashboardTheme.icon("link", 12));
        webBtn.setToolTipText("View " + item.title + " on Modrinth");
        webBtn.setPreferredSize(new Dimension(26, 24));
        webBtn.setMargin(new Insets(0, 0, 0, 0));
        webBtn.setFocusPainted(false);
        webBtn.addActionListener(e -> linkOpener.accept("https://modrinth.com/" + item.projectType + "/" + item.slug));
        right.add(webBtn);

        card.add(right, BorderLayout.EAST);
        return card;
    }

    private void showItemDetails(DiscoverItem item) {
        JPanel body = DashboardTheme.transparent(DashboardTheme.verticalStack());
        body.setPreferredSize(new Dimension(440, 150));
        JLabel meta = new JLabel(categoryLabel(item.projectType) + " by " + item.author + " · " + formatDownloads(item.downloads) + " downloads");
        meta.putClientProperty("html.disable", Boolean.TRUE);
        DashboardTheme.tint(meta, false);
        JTextArea desc = new JTextArea(4, 38);
        desc.setEditable(false);
        desc.setOpaque(false);
        desc.setLineWrap(true);
        desc.setWrapStyleWord(true);
        desc.setText(item.description + "\n\nModrinth URL: https://modrinth.com/" + item.projectType + "/" + item.slug);
        body.add(meta);
        body.add(Box.createVerticalStrut(8));
        body.add(desc);
        Object[] opts = {"Open on Modrinth", "Close"};
        int choice = JOptionPane.showOptionDialog(this, body, item.title, JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null, opts, opts[1]);
        if (choice == 0) linkOpener.accept("https://modrinth.com/" + item.projectType + "/" + item.slug);
    }

    private void uninstallItem(DiscoverItem item, Path file) {
        statusLabel.setText("Removing " + item.title + "…");
        worker.submit(() -> {
            try {
                Files.deleteIfExists(file);
                SwingUtilities.invokeLater(() -> {
                    if (closed) return;
                    refreshInstalledIndex();
                    renderFiltered(currentItems);
                    statusLabel.setText("Removed " + item.title + ".");
                    onInstalled.run();
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> { if (!closed) statusLabel.setText("Could not remove " + item.title + ": " + ex.getMessage()); });
            }
        });
    }

    /** Checks if installing a Mod into a VANILLA profile needs a modded loader and offers 1-click Fabric setup. */
    static boolean isVanillaModMismatch(DiscoverItem item, ProfileInfo profile) {
        return item != null && profile != null
                && "mod".equalsIgnoreCase(item.projectType)
                && "VANILLA".equalsIgnoreCase(profile.loader);
    }

    private void installItem(DiscoverItem item, JButton triggerBtn) {
        ProfileInfo profile = selectedProfile();
        if (profile == null || profile.directory == null || profile.directory.trim().isEmpty()) {
            statusLabel.setText("Create or select a target profile first in the top-right 'Install to' picker.");
            return;
        }

        // 1. Modpack -> offer 1-click "Create dedicated profile from modpack" vs mixing into current profile
        if ("modpack".equalsIgnoreCase(item.projectType) && profileCreator != null) {
            Object[] opts = {"Create new profile (Recommended)", "Mix into " + profile.name, "Cancel"};
            int choice = JOptionPane.showOptionDialog(this,
                    "How should “" + item.title + "” be installed?\nCreating a new profile automatically configures its exact mod loader (Fabric/Forge/NeoForge).",
                    "Install Modpack", JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null, opts, opts[0]);
            if (choice == 2 || choice < 0) return;
            if (choice == 0) {
                installModpackAsNewProfile(item, triggerBtn);
                return;
            }
        }

        // 2. Vanilla Loader Guard when installing a Mod into a VANILLA profile
        if (isVanillaModMismatch(item, profile)) {
            ProfileInfo existingModded = findModdedClientProfile();
            if (existingModded != null) {
                Object[] opts = {"Install into " + existingModded.name + " (" + DashboardPanel.shortLoaderLabel(existingModded.loader) + ")",
                        "Create Fabric profile", "Cancel"};
                int choice = JOptionPane.showOptionDialog(this,
                        "“" + profile.name + "” is a Vanilla profile and cannot load mods.\nInstall “" + item.title + "” into a modded profile instead?",
                        "Vanilla profile cannot load mods", JOptionPane.DEFAULT_OPTION, JOptionPane.INFORMATION_MESSAGE, null, opts, opts[0]);
                if (choice == 0) {
                    targetProfileCombo.setSelectedItem(existingModded);
                    profile = existingModded;
                } else if (choice == 1 && profileCreator != null) {
                    createFabricProfileAndInstall(item, triggerBtn);
                    return;
                } else {
                    return;
                }
            } else if (profileCreator != null) {
                Object[] opts = {"Create Fabric profile & install", "Cancel"};
                int choice = JOptionPane.showOptionDialog(this,
                        "“" + profile.name + "” is a Vanilla profile and cannot load mods.\nCreate a ready Fabric profile automatically and install “" + item.title + "” there?",
                        "Mod loader required", JOptionPane.DEFAULT_OPTION, JOptionPane.INFORMATION_MESSAGE, null, opts, opts[0]);
                if (choice == 0) {
                    createFabricProfileAndInstall(item, triggerBtn);
                    return;
                }
                return;
            }
        }

        performInstallIntoProfile(item, profile, triggerBtn);
    }

    private ProfileInfo findModdedClientProfile() {
        for (ProfileInfo p : allProfiles) {
            if ("MODS".equalsIgnoreCase(p.type) && !p.template && !DashboardPanel.isAutoAdaptedVariant(p)
                    && !"VANILLA".equalsIgnoreCase(p.loader)) {
                return p;
            }
        }
        return null;
    }

    private void createFabricProfileAndInstall(DiscoverItem item, JButton triggerBtn) {
        triggerBtn.setEnabled(false);
        triggerBtn.setText("Creating profile…");
        statusLabel.setText("Creating Fabric profile for " + item.title + "…");
        worker.submit(() -> {
            try {
                ProfileInfo created = profileCreator.create("Modded Minecraft", "1.21.1", "FABRIC", "MODS");
                SwingUtilities.invokeLater(() -> {
                    if (closed) return;
                    performInstallIntoProfile(item, created, triggerBtn);
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> {
                    triggerBtn.setText("Install");
                    triggerBtn.setEnabled(true);
                    statusLabel.setText("Could not create Fabric profile: " + ex.getMessage());
                });
            }
        });
    }

    private void installModpackAsNewProfile(DiscoverItem item, JButton triggerBtn) {
        triggerBtn.setEnabled(false);
        triggerBtn.setText("Installing…");
        statusLabel.setText("Downloading modpack " + item.title + " & creating matching profile…");
        worker.submit(() -> {
            Path tmp = null;
            try {
                ModrinthAPI api = new ModrinthAPI();
                JsonArray versions = api.versionsMatching(item.projectId, "", "");
                if (versions.size() == 0) throw new IOException("No downloadable modpack release found.");
                JsonObject rel = versions.get(0).getAsJsonObject();
                JsonArray files = rel.getAsJsonArray("files");
                JsonObject primary = files.get(0).getAsJsonObject();
                for (JsonElement fe : files) {
                    JsonObject f = fe.getAsJsonObject();
                    if (f.has("primary") && f.get("primary").getAsBoolean()) { primary = f; break; }
                }
                tmp = Files.createTempFile("autoplug-modpack-", ".mrpack");
                JsonObject hashes = primary.has("hashes") && primary.get("hashes").isJsonObject() ? primary.getAsJsonObject("hashes") : null;
                PackContentPanel.downloadAndVerify(primary.get("url").getAsString(), tmp, primary.get("filename").getAsString(),
                        hashes != null && hashes.has("sha512") ? hashes.get("sha512").getAsString() : "",
                        hashes != null && hashes.has("sha1") ? hashes.get("sha1").getAsString() : "");
                PackContentPanel.MrpackManifest manifest = PackContentPanel.readMrpackManifest(tmp);
                ProfileInfo created = profileCreator.create(item.title, manifest.gameVersion, manifest.loader, "MODS");
                int count = PackContentPanel.installMrpack(tmp, Paths.get(created.directory), false);
                SwingUtilities.invokeLater(() -> {
                    if (closed) return;
                    triggerBtn.setText("Installed ✓");
                    triggerBtn.setEnabled(true);
                    statusLabel.setText("Created " + DashboardPanel.shortLoaderLabel(manifest.loader) + " profile “" + created.name + "” with " + count + " modpack files!");
                    onInstalled.run();
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> {
                    triggerBtn.setText("Install");
                    triggerBtn.setEnabled(true);
                    statusLabel.setText("Modpack install failed: " + ex.getMessage());
                });
            } finally {
                if (tmp != null) try { Files.deleteIfExists(tmp); } catch (IOException ignored) { }
            }
        });
    }

    private void performInstallIntoProfile(DiscoverItem item, ProfileInfo profile, JButton triggerBtn) {
        Path profileRoot = Paths.get(profile.directory).toAbsolutePath().normalize();
        PackContentPanel.Category cat = categoryFromProjectType(item.projectType);
        boolean isServer = !"MODS".equalsIgnoreCase(profile.type);
        triggerBtn.setEnabled(false);
        triggerBtn.setText("Installing…");
        statusLabel.setText("Downloading " + item.title + " (+ required deps) into " + profile.name + "…");

        worker.submit(() -> {
            try {
                PackContentPanel.InstallReport report = PackContentPanel.installModrinthProjectWithDeps(
                        new ModrinthAPI(), item.projectId, item.title, cat, profileRoot, profile.gameVersion, profile.loader, isServer);
                SwingUtilities.invokeLater(() -> {
                    if (closed) return;
                    refreshInstalledIndex();
                    renderFiltered(currentItems);
                    String depNote = report.dependenciesInstalled > 0
                            ? " + " + report.dependenciesInstalled + " required dep" + (report.dependenciesInstalled == 1 ? "" : "s")
                            : "";
                    statusLabel.setText("Installed " + item.title + depNote + " into " + profile.name + " [" + report.targetFolder + "/].");
                    onInstalled.run();
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> {
                    triggerBtn.setText("Install");
                    triggerBtn.setEnabled(true);
                    statusLabel.setText("Install failed for " + item.title + ": " + ex.getMessage());
                });
            }
        });
    }

    private void handleDroppedFiles(List<Path> files) {
        ProfileInfo profile = selectedProfile();
        if (profile == null || profile.directory == null || profile.directory.isEmpty()) {
            statusLabel.setText("Select a target profile first to drop files into it.");
            return;
        }
        Path destRoot = Paths.get(profile.directory).toAbsolutePath().normalize();
        boolean isServer = !"MODS".equalsIgnoreCase(profile.type);
        statusLabel.setText("Importing " + files.size() + " dropped file(s) into " + profile.name + "…");
        worker.submit(() -> {
            int added = 0;
            try {
                for (Path f : files) {
                    PackContentPanel.Category cat = PackContentPanel.detectCategory(f, false, destRoot);
                    if (cat == PackContentPanel.Category.MODPACK) {
                        added += PackContentPanel.installMrpack(f, destRoot, isServer);
                    } else {
                        Path dir = destRoot.resolve(cat.folder);
                        Files.createDirectories(dir);
                        Files.copy(f, PackContentPanel.safeResolve(dir, f.getFileName().toString()), StandardCopyOption.REPLACE_EXISTING);
                        added++;
                    }
                }
                final int count = added;
                SwingUtilities.invokeLater(() -> {
                    if (closed) return;
                    refreshInstalledIndex();
                    renderFiltered(currentItems);
                    statusLabel.setText("Imported " + count + " dropped file(s) into " + profile.name + "!");
                    onInstalled.run();
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> { if (!closed) statusLabel.setText("Drop import failed: " + ex.getMessage()); });
            }
        });
    }

    private void loadIconAsync(String url, DashboardComponents.TileArt target) {
        if (closed || !url.startsWith("https://")) return;
        try {
            worker.submit(() -> {
                try {
                    HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
                    con.setConnectTimeout(6000);
                    con.setReadTimeout(8000);
                    con.setRequestProperty("User-Agent", "AutoPlug-Client/11.0");
                    if (con.getResponseCode() != 200) return;
                    try (InputStream in = con.getInputStream()) {
                        BufferedImage img = ImageIO.read(in);
                        if (img != null) {
                            ImageIcon icon = new ImageIcon(img);
                            iconCache.put(url, icon);
                            SwingUtilities.invokeLater(() -> { if (!closed) target.setIcon(icon); });
                        }
                    } finally { con.disconnect(); }
                } catch (Exception ignored) { }
            });
        } catch (RejectedExecutionException ignored) { }
    }

    private ProfileInfo selectedProfile() {
        Object sel = targetProfileCombo.getSelectedItem();
        return sel instanceof ProfileInfo ? (ProfileInfo) sel : null;
    }

    private static List<DiscoverItem> searchModrinthLive(String query, String projectType, String sortIndex, String loader, int offset) throws Exception {
        ModrinthAPI api = new ModrinthAPI();
        JsonArray hits = api.searchProjects(query, projectType, "", loader, sortIndex, PAGE_SIZE, offset);
        List<DiscoverItem> result = new ArrayList<>();
        for (JsonElement el : hits) {
            JsonObject o = el.getAsJsonObject();
            result.add(new DiscoverItem(
                    str(o, "project_id"), str(o, "slug"), str(o, "title"),
                    str(o, "author"), str(o, "description"), str(o, "project_type"),
                    str(o, "icon_url"), o.has("downloads") ? o.get("downloads").getAsLong() : 0L));
        }
        return result;
    }

    static List<DiscoverItem> defaultShowcaseItems() {
        return Arrays.asList(
                new DiscoverItem("AANobbMI", "sodium", "Sodium", "jellysquid3", "Modern rendering engine for Minecraft that massively boosts FPS and reduces micro-stutter.", "mod", "", 48_200_000L),
                new DiscoverItem("YL57xq9U", "iris", "Iris Shaders", "coderbot", "Modern shaders mod for Minecraft compatible with Sodium and OptiFine shader packs.", "mod", "", 31_400_000L),
                new DiscoverItem("1KVo5zza", "fabulously-optimized", "Fabulously Optimized", "robotkoer", "Fast, simple, and compatible performance modpack with full OptiFine feature parity.", "modpack", "", 19_600_000L),
                new DiscoverItem("HVnmMxH1", "complementary-unbound", "Complementary Shaders - Unbound", "EminGT", "Transforming the visuals of Minecraft with exceptional quality, detail, and performance.", "shader", "", 22_900_000L),
                new DiscoverItem("w0TnApzs", "faithful-32x", "Faithful 32x", "Faithful Team", "The classic high-resolution resource pack staying true to Minecraft's original art style.", "resourcepack", "", 12_100_000L),
                new DiscoverItem("8oi3bsk5", "terralith", "Terralith", "Stardust Labs", "Overworld biome overhaul datapack adding 85+ brand-new biomes and stunning terrain.", "datapack", "", 16_500_000L),
                new DiscoverItem("lu3uz6t6", "essentialsx", "EssentialsX", "EssentialsX", "The essential plugin suite for Spigot & Paper servers: homes, warps, economy, chat & moderation.", "plugin", "", 14_300_000L)
        );
    }

    static PackContentPanel.Category categoryFromProjectType(String projectType) {
        if (projectType == null) return PackContentPanel.Category.MOD;
        switch (projectType.toLowerCase(Locale.ROOT)) {
            case "plugin": return PackContentPanel.Category.PLUGIN;
            case "modpack": return PackContentPanel.Category.MODPACK;
            case "resourcepack": return PackContentPanel.Category.RESOURCEPACK;
            case "shader": return PackContentPanel.Category.SHADER;
            case "datapack": return PackContentPanel.Category.DATAPACK;
            default: return PackContentPanel.Category.MOD;
        }
    }

    private static String categoryLabel(String type) {
        if (type == null) return "All";
        switch (type.toLowerCase(Locale.ROOT)) {
            case "modpack": return "Modpack";
            case "mod": return "Mod";
            case "plugin": return "Plugin";
            case "resourcepack": return "Resource Pack";
            case "shader": return "Shader";
            case "datapack": return "Datapack";
            default: return "All";
        }
    }

    private static Color categoryColor(String type) {
        if (type == null) return DashboardTheme.accent();
        switch (type.toLowerCase(Locale.ROOT)) {
            case "modpack": return new Color(0x8B5CF6);
            case "mod": return new Color(0x10B981);
            case "plugin": return new Color(0x0284C7);
            case "resourcepack": return new Color(0xD97706);
            case "shader": return new Color(0xEC4899);
            case "datapack": return new Color(0x14B8A6);
            default: return DashboardTheme.accent();
        }
    }

    private static String formatDownloads(long n) {
        if (n >= 1_000_000) return String.format(Locale.ROOT, "%.1fM", n / 1_000_000.0);
        if (n >= 1_000) return String.format(Locale.ROOT, "%.1fK", n / 1_000.0);
        return String.valueOf(n);
    }

    private static String str(JsonObject o, String key) {
        return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : "";
    }

    private static JButton compactBtn(String text, String icon, Runnable action) {
        JButton b = new JButton(text, DashboardTheme.icon(icon, 12));
        DashboardTheme.compact(b);
        b.addActionListener(e -> action.run());
        return b;
    }

    @Override public void close() {
        closed = true;
        worker.shutdownNow();
    }
}
