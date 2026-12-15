package com.osiris.autoplug.client.ui;

import com.osiris.autoplug.client.browser.*;
import com.osiris.autoplug.client.launcher.DownloadProgress;
import com.osiris.autoplug.client.ui.DashboardComponents.*;
import static com.osiris.autoplug.client.ui.DashboardComponents.*;
import com.osiris.autoplug.client.ui.LauncherActions.*;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ActionEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseEvent;
import java.io.File;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Minimal, icon-first Swing dashboard with unified Grid/List views across Servers, Worlds, and Profiles.
 * Network, launcher, and disk operations never run on the EDT.
 */
public final class DashboardPanel extends JPanel implements AutoCloseable {
    // FlatLaf caches shared borders when the first controls are created.
    { DashboardTheme.installDefaults(); }

    private static final String EMPTY_PROFILE_LABEL = "No profiles yet";
    static final String ADAPTED_MARKER = " [mc:";

    private final LauncherActions actions;
    private final Consumer<LaunchChoicePanel> launchChoicePresenter;
    private final ServerBrowserService browser;
    private final boolean persistUiState;
    private boolean restoringPrefs;
    private String savedServerProfileId = "";
    private String savedWorldProfileId = "";
    private String currentPage = "Server Browser";
    private final ExecutorService workers = Executors.newFixedThreadPool(4, runnable -> {
        Thread thread = new Thread(runnable, "AutoPlug-Dashboard");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicInteger running = new AtomicInteger();

    // Global navigation & minimal inline status
    private final CardLayout cards = new CardLayout();
    private final JPanel pages = new JPanel(cards);
    private final Map<String, JToggleButton> navigationButtons = new LinkedHashMap<>();
    private final JLabel navigationTitle = new JLabel("Server Browser");
    private final JLabel status = new JLabel("Ready");
    private final JButton accountChip = new JButton("Sign in");
    private final JProgressBar progress = new JProgressBar(0, 100);
    private final OverallProgress overall = new OverallProgress();
    private final javax.swing.Timer progressClock = new javax.swing.Timer(400, e -> {
        if (running.get() > 0 || this.activeDownloads > 0) progress.setValue(overall.tick());
    });
    private boolean operationFailed;
    private final JTextField sourceUrl = new JTextField();
    private final JTextArea activity = textArea(5);

    // Server Browser state
    private final JLabel serverEmpty = new JLabel("Add a server or import Minecraft favorites to get started.", SwingConstants.CENTER);
    private JPanel serverEmptyBox;
    private JButton serverClearFilter;

    // Server Manager & Managed Worlds Console state (merged)
    private final CardLayout managerSubCards = new CardLayout();
    private final JPanel managerSubPages = new JPanel(managerSubCards);
    private final Map<String, JToggleButton> managerTabButtons = new LinkedHashMap<>();
    private ManagedWorldPanel managedWorldPanel;
    private AutoPlugConfigPanel configEditorPanel;
    private ServerPanel legacyServerPanel;
    private final ResponsiveGrid serverCards = new ResponsiveGrid(108, 46);
    private final JTextField serverSearch = new JTextField(13);
    private final JComboBox<String> serverFilter = new JComboBox<>(new String[]{"All", "Online", "Offline", "Has players"});
    private final JComboBox<String> serverSort = new JComboBox<>(new String[]{"Last joined", "Favorite order", "Name", "Players", "Latency", "Status", "Version", "Address", "MOTD"});
    private final JComboBox<Object> serverProfilePicker = new JComboBox<>();
    private boolean serverProfileUserPicked;
    private final JToggleButton reverseServerSort = new JToggleButton();
    private final JToggleButton serverGridMode = new JToggleButton();
    private final JToggleButton serverViewMode = new JToggleButton();
    private final Map<String, ServerCard> serverViews = new LinkedHashMap<>();
    private String selectedServerAddress;
    private final Map<String, ServerStatus> serverStatuses = new HashMap<>();
    private final Map<String, Long> serverPingRequests = new HashMap<>();
    private long nextServerPingRequest;
    private List<SavedServer> servers = Collections.emptyList();
    private int pingGeneration;

    // Worlds state
    private final ResponsiveGrid worldCards = new ResponsiveGrid(112, 48);
    private final JLabel worldEmpty = new JLabel("Minecraft saves appear here automatically, or create an online world.", SwingConstants.CENTER);
    private JPanel worldEmptyBox;
    private JButton worldClearFilter;
    private final JTextField worldSearch = new JTextField(13);
    private final JComboBox<String> worldFilter = new JComboBox<>(new String[]{"All worlds", "Singleplayer", "Online worlds", "Running", "Modded", "Vanilla", "Quick Play"});
    private final JComboBox<String> worldSort = new JComboBox<>(new String[]{"Last played", "Name", "Size", "Version"});
    private final JComboBox<Object> worldProfilePicker = new JComboBox<>();
    private boolean worldProfileUserPicked;
    private final JToggleButton reverseWorldSort = new JToggleButton();
    private final JToggleButton worldGridMode = new JToggleButton();
    private final JToggleButton worldViewMode = new JToggleButton();
    private final Map<String, WorldCard> worldViews = new LinkedHashMap<>();
    private final Map<String, ImageIcon> worldThumbCache = new HashMap<>();
    private List<WorldInfo> worlds = Collections.emptyList();

    // Profiles state
    private final CardLayout profileViewCards = new CardLayout();
    private final JPanel profileViewHost = new JPanel(profileViewCards);
    private final ResponsiveGrid profileCards = new ResponsiveGrid(112, 48);
    private final JLabel profileEmpty = new JLabel("No profiles match your filter.", SwingConstants.CENTER);
    private JPanel profileEmptyBox;
    private JButton profileClearFilter;
    private JButton profileLaunchBtn;
    private final DefaultTableModel profileModel = model("Name", "Role", "Minecraft", "Loader", "Usage", "Status");
    private final JTable profileTable = table(profileModel);
    private final JTextField profileSearch = new JTextField(12);
    private final JComboBox<String> typeFilter = new JComboBox<>(new String[]{"All profiles", "Client (MODS)", "Server (PLUGINS)", "Modded Server", "Hybrid (Mixed)", "Blueprints", "Needs review"});
    private final JToggleButton profileGridMode = new JToggleButton();
    private final JToggleButton profileViewMode = new JToggleButton();
    private JPanel profileGuideBanner;
    private JPanel profileInspector;
    private final CardLayout profileInspectorCards = new CardLayout();
    private final JPanel profileInspectorBody = new JPanel(profileInspectorCards);
    private JToggleButton inspectorTabOverview, inspectorTabPacks, inspectorTabBrowse, inspectorTabScreenshots, inspectorTabOverrides;
    private final JLabel profileMixBadge = DashboardTheme.badge("Empty");
    private PackContentPanel profilePackPanel;
    private ScreenshotGalleryPanel profileScreenshots;
    private final JSpinner ovRamSpinner = new JSpinner(new SpinnerNumberModel(0, 0, 65536, 512));
    private final JTextField ovJvmArgs = new JTextField();
    private final JSpinner ovWinW = new JSpinner(new SpinnerNumberModel(0, 0, 7680, 16));
    private final JSpinner ovWinH = new JSpinner(new SpinnerNumberModel(0, 0, 4320, 16));
    private final JTextField ovJavaPath = new JTextField();
    private final JTextField ovPreCmd = new JTextField();
    private final JTextField ovPostCmd = new JTextField();
    private List<ProfileInfo> profiles = Collections.emptyList();
    private List<ProfileInfo> visibleProfiles = Collections.emptyList();
    private List<LauncherActions.AccountInfo> savedAccounts = Collections.emptyList();
    private String selectedProfileId;
    private long profileDetailRequest;
    private final Map<String, ProfileTile> profileTileViews = new LinkedHashMap<>();
    private final JTextArea profileDetails = textArea(4);

    // Settings & Legacy Server Manager state
    private final JTextField java8 = new JTextField(), java17 = new JTextField(), java21 = new JTextField();
    private final JTextField extraJava = new JTextField();
    private final JComboBox<ProfileInfo> defaultProfile = new JComboBox<>();
    private final JSpinner port = new JSpinner(new SpinnerNumberModel(25565, 1, 65535, 1));
    private final JCheckBox upnp = new JCheckBox("Use UPnP when I choose Share");
    private final JCheckBox rememberAccount = new JCheckBox("Remember my Microsoft account");
    private final JCheckBox fullscreen = new JCheckBox("Launch Minecraft in fullscreen");
    private final JCheckBox keepConfigs = new JCheckBox("Keep settings, configs, mods and plugins intact between versions");
    private final JSlider memorySlider = new JSlider(1024, 16384, 4096);
    private final JLabel memoryValueLabel = DashboardTheme.badge("4096 MB (4.0 GB)");
    private final JTextField jvmArgsField = new JTextField("-XX:+UseG1GC");
    private final JSpinner windowWidthSpinner = new JSpinner(new SpinnerNumberModel(1280, 320, 7680, 16));
    private final JSpinner windowHeightSpinner = new JSpinner(new SpinnerNumberModel(720, 240, 4320, 16));
    private final JComboBox<String> onLaunchBehavior = new JComboBox<>(new String[]{"Keep open", "Minimize", "Hide to tray"});
    private final JCheckBox autoCheckUpdates = new JCheckBox("Check for profile & pack updates on startup", true);
    private final JCheckBox showConsoleOnCrash = new JCheckBox("Open console automatically if an online world server crashes", true);
    private final JLabel account = new JLabel("Loading account…");
    private ServerConsolePanel console;
    private DiscoverPanel discoverPanel;
    private SettingsInfo loadedSettings;
    private JDialog signInDialog;
    private JDialog launchDialog;
    private LaunchChoicePanel launchChoices;
    private final AutoCloseable downloadSubscription;
    private int activeDownloads;

    public DashboardPanel(LauncherActions actions, ServerBrowserService browser) {
        this(actions, browser, true);
    }

    /** The legacy controls can be omitted for a standalone preview without initializing a server. */
    public DashboardPanel(LauncherActions actions, ServerBrowserService browser, boolean includeLegacyControls) {
        this(actions, browser, includeLegacyControls, null);
    }

    DashboardPanel(LauncherActions actions, ServerBrowserService browser, boolean includeLegacyControls,
                   Consumer<LaunchChoicePanel> launchChoicePresenter) {
        super(new BorderLayout(0, 6));
        this.launchChoicePresenter = launchChoicePresenter;
        this.actions = Objects.requireNonNull(actions);
        this.browser = Objects.requireNonNull(browser);
        this.persistUiState = includeLegacyControls;
        setBorder(new EmptyBorder(6, 8, 6, 8));
        setPreferredSize(new Dimension(1100, 720));
        pages.setOpaque(false);

        // Single-row minimal top bar: compact brand + 5 nav pills on the left, micro status/progress on the right.
        JPanel topBar = DashboardTheme.chromeBar(new BorderLayout(8, 0));
        topBar.setName("top-navigation-bar");

        JPanel navRow = DashboardTheme.transparent(new FlowLayout(FlowLayout.LEFT, 3, 0));
        navigationTitle.setName("navigation-title");
        navigationTitle.setVisible(false);
        navRow.add(navigationTitle);

        ButtonGroup navGroup = new ButtonGroup();
        discoverPanel = new DiscoverPanel(includeLegacyControls, this::openLink, () -> {
            refreshProfiles();
            if (profilePackPanel != null) profilePackPanel.refreshInstalled();
            updateProfileMixSummary();
        }, (name, ver, ldr, type) -> {
            ProfileInfo created = actions.createProfile(name, ver, ldr, type, false);
            SwingUtilities.invokeLater(this::refreshProfiles);
            return created;
        });
        String[] names = {"Server Browser", "Worlds", "Discover", "Profiles", "Server Manager", "Settings"};
        JPanel[] views = {serverPage(), worldsPage(), discoverPanel, profilesPage(), managerPage(includeLegacyControls), settingsPage()};
        for (int i = 0; i < names.length; i++) {
            String name = names[i];
            pages.add(views[i], name);
            JToggleButton button = new JToggleButton(name, DashboardTheme.icon(name, 13));
            button.setFont(button.getFont().deriveFont(Font.BOLD, 11.5f));
            button.setMargin(new Insets(3, 7, 3, 7));
            button.setToolTipText(name);
            DashboardTheme.navigation(button);
            button.addActionListener(e -> {
                showPage(name);
                if (name.equals("Worlds")) refreshWorlds();
                if (name.equals("Discover") && discoverPanel != null) discoverPanel.onActivated();
            });
            navigationButtons.put(name, button);
            navGroup.add(button);
            navRow.add(button);
            if (i == 0) button.setSelected(true);
        }
        topBar.add(navRow, BorderLayout.WEST);

        // Minimal inline account chip + activity / progress pill on the right of the top bar
        JPanel statusCluster = DashboardTheme.transparent(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        accountChip.setName("account-status-chip");
        accountChip.setIcon(DashboardTheme.icon("profile", 12));
        DashboardTheme.compact(accountChip);
        accountChip.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        accountChip.setToolTipText("Microsoft account status — click to sign in or manage account");
        accountChip.addActionListener(e -> {
            if (isAccountAuthorized()) showAccountMenu(accountChip);
            else promptSignInToPlay("play Minecraft", () -> {});
        });
        statusCluster.add(accountChip);

        status.putClientProperty("html.disable", Boolean.TRUE);
        status.setName("activity-step");
        status.setFont(status.getFont().deriveFont(10.5f));
        status.setBorder(new EmptyBorder(0, 6, 0, 6));
        DashboardTheme.tint(status, false);

        progress.setName("activity-progress");
        progress.setPreferredSize(new Dimension(145, 22));
        progress.setLayout(new BorderLayout());
        progress.setStringPainted(false);
        progress.setBorderPainted(false);
        updateProgressVisual(false);
        progress.add(status, BorderLayout.CENTER);
        progress.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        progress.setToolTipText("Click to inspect activity log and download sources");
        progress.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                if (SwingUtilities.isLeftMouseButton(e)) information("Activity & download sources", activity.getText());
            }
        });
        statusCluster.add(progress);

        JButton details = microIconButton("Activity details", "activity", () -> information("Activity & download sources", activity.getText()));
        statusCluster.add(details);
        topBar.add(statusCluster, BorderLayout.EAST);

        add(topBar, BorderLayout.NORTH);
        add(pages, BorderLayout.CENTER);

        // Download source URL strip: completely hidden (0px) unless a download reports a source URL.
        sourceUrl.setName("download-source");
        sourceUrl.setEditable(false);
        sourceUrl.setVisible(false);
        DashboardTheme.compact(sourceUrl);
        sourceUrl.setToolTipText("Current download source — select and copy the full URL");
        sourceUrl.getAccessibleContext().setAccessibleName("Download source URL");
        add(sourceUrl, BorderLayout.SOUTH);

        actions.onProgress(this::receiveProgress);
        actions.onProgressValue(this::receiveProgressValue);
        downloadSubscription = DownloadProgress.subscribe(this::receiveDownloadProgress);

        restoreUiPreferences();
        installKeyboardShortcuts();

        refreshProfiles();
        refreshWorlds();
        refreshSettings();
        run("Importing Minecraft favorites", () -> { browser.importVanilla(); return browser.list(); }, this::showServers);
    }

    @Override protected void paintComponent(Graphics graphics) {
        super.paintComponent(graphics);
        DashboardTheme.canvas(graphics, getWidth(), getHeight());
    }

    private void updateProgressVisual(boolean active) {
        if (progress == null) return;
        progress.setBackground(DashboardTheme.subtleSurfaceColor());
        progress.setForeground(active
                ? new Color(DashboardTheme.dark() ? 0x21416B : 0xD6E6FF)
                : DashboardTheme.subtleSurfaceColor());
    }

    @Override public void updateUI() {
        super.updateUI();
        DashboardTheme.refreshColors(this);
        updateProgressVisual(running != null && (running.get() > 0 || activeDownloads > 0));
        if (profilePackPanel != null) profilePackPanel.updateThemeColors();
        if (profileScreenshots != null) profileScreenshots.updateThemeColors();
        if (console != null) console.updateThemeColors();
        if (managedWorldPanel != null) managedWorldPanel.updateThemeColors();
    }

    private void showPage(String name) {
        currentPage = name;
        cards.show(pages, name);
        navigationTitle.setText(name);
        JToggleButton selected = navigationButtons.get(name);
        if (selected != null) selected.setSelected(true);
        saveStrPref("page.active", name);
    }

    private void manageWorld(WorldInfo world) {
        showPage("Server Manager");
        showManagerSubTab("Online Worlds");
        if (managedWorldPanel != null) managedWorldPanel.select(world.id);
    }

    private void showManagerSubTab(String tabName) {
        managerSubCards.show(managerSubPages, tabName);
        JToggleButton btn = managerTabButtons.get(tabName);
        if (btn != null) btn.setSelected(true);
        saveStrPref("manager.tab", tabName);
        if ("Online Worlds".equals(tabName) && managedWorldPanel != null) managedWorldPanel.refresh();
    }

    // =========================================================================
    // SERVER BROWSER — Single-row minimal toolbar + Borderless Icon Grid + List
    // =========================================================================

    private JPanel serverPage() {
        JPanel page = page("Server Browser", "Your Minecraft favorites, with live status and matching local profiles.");

        // Single ultra-compact toolbar for pure Server Browser (Consoles are merged into Server Manager)
        JPanel topStrip = DashboardTheme.chromeBar(new BorderLayout(6, 0));
        topStrip.setName("server-top-strip");

        serverSearch.setName("server-search");
        DashboardTheme.compact(serverSearch);
        serverSearch.setPreferredSize(new Dimension(150, 24));
        serverSearch.setToolTipText("Search favorites by name, address, version, or MOTD");
        serverSearch.getAccessibleContext().setAccessibleName("Search servers");
        serverSearch.putClientProperty("JTextField.placeholderText", "Search servers…");
        addDocumentListener(serverSearch, this::arrangeServerCards);

        serverFilter.setName("server-filter");
        DashboardTheme.compact(serverFilter);
        serverFilter.setToolTipText("Filter servers by status");
        serverFilter.addActionListener(e -> { saveStrPref("servers.filter", String.valueOf(serverFilter.getSelectedItem())); arrangeServerCards(); });

        serverSort.setName("server-sort");
        DashboardTheme.compact(serverSort);
        serverSort.getAccessibleContext().setAccessibleName("Sort servers");
        serverSort.setToolTipText("Sort servers");
        serverSort.addActionListener(e -> { saveStrPref("servers.sort", String.valueOf(serverSort.getSelectedItem())); arrangeServerCards(); });

        configureProfilePicker(serverProfilePicker, "server-profile-picker", "Client profile used when joining servers");
        serverProfilePicker.addActionListener(e -> {
            if (!restoringPrefs) serverProfileUserPicked = true;
            ProfileInfo p = selectedExplicitProfile(serverProfilePicker);
            saveStrPref("servers.profile", p == null ? "" : p.id);
        });

        reverseServerSort.setName("server-sort-descending");
        styleMicroToggle(reverseServerSort, "sort", "Reverse sort order");
        reverseServerSort.addActionListener(e -> { saveBoolPref("servers.reverse", reverseServerSort.isSelected()); arrangeServerCards(); });

        JPanel viewToggle = createViewModeSwitch(serverGridMode, serverViewMode, "server-view-mode", list -> {
            serverCards.setListView(list);
            for (ServerCard card : serverViews.values()) card.setListMode(list);
            saveBoolPref("servers.list", list);
            arrangeServerCards();
        });

        JPanel leftControls = DashboardTheme.transparent(new WrapLayout(FlowLayout.LEFT, 4, 0));
        leftControls.add(serverSearch);
        leftControls.add(serverFilter);
        leftControls.add(serverSort);
        leftControls.add(reverseServerSort);
        leftControls.add(serverProfilePicker);
        topStrip.add(leftControls, BorderLayout.CENTER);

        JPanel rightControls = DashboardTheme.transparent(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        rightControls.add(viewToggle);
        rightControls.add(primaryCompactButton("Add server", "favorite", this::addServer));
        rightControls.add(microIconButton("Import Minecraft", "import", () -> run("Importing favorites", browser::importVanilla,
                count -> { status.setText("Imported " + count + " favorites"); refreshServers(); })));
        rightControls.add(microIconButton("Refresh status", "refresh", this::refreshServers));
        topStrip.add(rightControls, BorderLayout.EAST);
        page.add(topStrip, BorderLayout.NORTH);

        JPanel favoritesBody = DashboardTheme.transparent(new BorderLayout(0, 4));
        serverCards.setName("server-cards");
        serverCards.setBorder(new EmptyBorder(4, 2, 4, 2));
        serverClearFilter = compactActionButton("Clear filters", "close", () -> {
            serverSearch.setText("");
            serverFilter.setSelectedIndex(0);
        });
        serverEmptyBox = emptyStateBox(serverEmpty, serverClearFilter);
        favoritesBody.add(serverEmptyBox, BorderLayout.NORTH);
        favoritesBody.add(DashboardTheme.scroll(serverCards), BorderLayout.CENTER);
        page.add(favoritesBody, BorderLayout.CENTER);
        return page;
    }

    private void addServer() {
        JTextField name = new JTextField(), address = new JTextField();
        if (!form("Add a Minecraft server", fields("Name", name, "Address", address))) return;
        try {
            SavedServer server = new SavedServer(name.getText(), address.getText());
            run("Saving favorite", () -> { browser.add(server.name, server.address); return browser.list(); }, this::showServers);
        } catch (IllegalArgumentException e) { error(e); }
    }

    /** Rich server detail overlay dialog showing full MOTD, live status, and every action without bloating grid tiles. */
    private void showServerDetails(SavedServer server) {
        ServerStatus ping = serverStatuses.get(server.address);
        JPanel body = DashboardTheme.transparent(new BorderLayout(14, 10));
        body.setPreferredSize(new Dimension(460, 210));

        TileArt art = new TileArt(server.name, server.address);
        art.setPreferredSize(new Dimension(72, 72));
        if (ping != null && ping.icon != null) art.setIcon(new ImageIcon(ping.icon));
        art.setStatusDot(ping == null ? DashboardTheme.warnColor() : ping.online ? DashboardTheme.onlineColor() : DashboardTheme.offlineColor());
        JPanel left = DashboardTheme.transparent(new FlowLayout(FlowLayout.CENTER, 0, 0));
        left.add(art);
        body.add(left, BorderLayout.WEST);

        JPanel info = DashboardTheme.transparent(DashboardTheme.verticalStack());
        JLabel title = new JLabel(server.name);
        title.putClientProperty("html.disable", Boolean.TRUE);
        title.setFont(title.getFont().deriveFont(Font.BOLD, 16f));
        info.add(title);
        JLabel addr = new JLabel(server.address);
        addr.putClientProperty("html.disable", Boolean.TRUE);
        DashboardTheme.tint(addr, false);
        info.add(addr);

        JPanel pills = DashboardTheme.transparent(new FlowLayout(FlowLayout.LEFT, 4, 4));
        if (ping == null) {
            pills.add(DashboardTheme.badge("Checking…"));
        } else if (ping.online) {
            pills.add(DashboardTheme.badge("Online", new Color(16, 185, 129, 38), DashboardTheme.onlineColor()));
            pills.add(DashboardTheme.badge(ping.players + " / " + ping.capacity + " players"));
            if (ping.version != null && !ping.version.isEmpty()) pills.add(DashboardTheme.badge(ping.version));
            pills.add(DashboardTheme.badge(ping.latency + " ms"));
        } else {
            pills.add(DashboardTheme.badge("Offline", new Color(239, 68, 68, 35), DashboardTheme.errorColor()));
        }
        info.add(pills);

        String motdText = ping == null ? "Checking server status…"
                : ping.online ? (ping.motd == null || ping.motd.isEmpty() ? "No server message." : ping.motd)
                : (ping.message == null || ping.message.isEmpty() ? "Server unreachable." : ping.message);
        JTextArea motd = textArea(3);
        motd.setText(motdText);
        motd.setCaretPosition(0);
        DashboardTheme.tint(motd, false);
        JScrollPane motdScroll = new JScrollPane(motd);
        motdScroll.setBorder(BorderFactory.createLineBorder(DashboardTheme.borderColor(), 1, true));
        motdScroll.setPreferredSize(new Dimension(340, 62));
        info.add(motdScroll);

        JComboBox<Object> profilePicker = buildProfileComboForDialog(selectedExplicitProfile(serverProfilePicker));
        JPanel profRow = DashboardTheme.transparent(new BorderLayout(8, 0));
        profRow.setBorder(new EmptyBorder(6, 0, 0, 0));
        profRow.add(mutedMicroLabel("Client profile:"), BorderLayout.WEST);
        profRow.add(profilePicker, BorderLayout.CENTER);
        info.add(profRow);
        body.add(info, BorderLayout.CENTER);

        Object[] options = {"Join", "Ping", "Copy address", "Edit", "Remove", "Close"};
        int choice = JOptionPane.showOptionDialog(this, body, "Server details",
                JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null, options, options[0]);
        if (choice < 0 || choice == options.length - 1) return;
        selectServer(server, false);
        switch (choice) {
            case 0:
                Object picked = profilePicker.getSelectedItem();
                joinServer(server, picked instanceof ProfileInfo ? (ProfileInfo) picked : null);
                break;
            case 1: pingSelected(); break;
            case 2: copyServerAddress(); break;
            case 3: editServer(); break;
            case 4: removeServer(); break;
            default: break;
        }
    }

    private void removeServer() {
        SavedServer selected = selectedServer(); if (selected == null) return;
        if (!confirm("Remove favorite", "Remove “" + selected.name + "” from AutoPlug favorites?\nMinecraft's servers.dat remains unchanged.")) return;
        run("Removing favorite", () -> { browser.remove(selected.address); return browser.list(); }, this::showServers);
    }

    private void refreshServers() { run("Loading favorites", browser::list, this::showServers); }

    private void copyServerAddress() {
        SavedServer server = selectedServer(); if (server == null) return;
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(server.address), null);
        status.setText("Copied " + server.address);
    }

    private void editServer() {
        SavedServer selected = selectedServer(); if (selected == null) return;
        JTextField name = new JTextField(selected.name), address = new JTextField(selected.address);
        if (!form("Edit favorite", fields("Name", name, "Address", address))) return;
        try {
            SavedServer edited = new SavedServer(name.getText(), address.getText());
            run("Saving favorite", () -> {
                browser.add(edited.name, edited.address);
                if (!selected.address.equalsIgnoreCase(edited.address)) browser.remove(selected.address);
                return browser.list();
            }, this::showServers);
        } catch (IllegalArgumentException e) { error(e); }
    }

    private void pingSelected() {
        SavedServer selected = selectedServer(); if (selected == null) return;
        int generation = pingGeneration;
        long request = beginServerPing(selected);
        run("Checking " + selected.name, () -> browser.ping(selected), ping -> showPing(generation, selected, request, ping));
    }

    private void showServers(List<SavedServer> result) {
        displayServers(result, Collections.emptyMap());
        int generation = pingGeneration;
        for (SavedServer server : servers) {
            long request = beginServerPing(server);
            run("Checking " + server.name, () -> browser.ping(server), ping -> showPing(generation, server, request, ping));
        }
    }

    /** Render a snapshot without network work; also used by deterministic preview fixtures. */
    int displayServers(List<SavedServer> result, Map<String, ServerStatus> statuses) {
        ++pingGeneration;
        servers = new ArrayList<>(result);
        serverStatuses.clear();
        serverStatuses.putAll(statuses);
        serverPingRequests.clear();
        serverCards.removeAll();
        serverViews.clear();
        boolean listMode = serverCards.isListView();
        for (SavedServer server : servers) {
            ServerCard card = new ServerCard(server);
            card.setListMode(listMode);
            serverViews.put(server.address, card);
            card.update(serverStatuses.get(server.address));
        }
        arrangeServerCards();
        return pingGeneration;
    }

    void showPing(int generation, SavedServer server, ServerStatus ping) {
        if (closed.get() || generation != pingGeneration) return;
        ServerCard card = serverViews.get(server.address);
        if (card == null) return;
        serverStatuses.put(server.address, ping);
        card.update(ping);
        arrangeServerCards();
    }

    /** Called on the EDT; a newer manual check supersedes an in-flight check of the same favorite. */
    long beginServerPing(SavedServer server) {
        long request = ++nextServerPingRequest;
        serverPingRequests.put(server.address, request);
        serverStatuses.remove(server.address);
        ServerCard card = serverViews.get(server.address);
        if (card != null) card.update(null);
        return request;
    }

    void showPing(int generation, SavedServer server, long request, ServerStatus ping) {
        if (!Objects.equals(serverPingRequests.get(server.address), request)) return;
        showPing(generation, server, ping);
    }

    private SavedServer selectedServer() {
        ServerCard selected = serverViews.get(selectedServerAddress);
        if (selected != null && selected.panel.isVisible()) return selected.server;
        status.setText("Select a server first.");
        return null;
    }

    private void arrangeServerCards() {
        String query = serverSearch.getText().trim().toLowerCase(Locale.ROOT);
        List<ServerCard> ordered = new ArrayList<>(serverViews.values());
        String sort = String.valueOf(serverSort.getSelectedItem());
        Comparator<ServerCard> order = (left, right) -> 0;
        if ("Last joined".equals(sort)) order = Comparator.<ServerCard>comparingLong(card -> card.server.lastJoinedAt).reversed();
        else if ("Name".equals(sort)) order = Comparator.comparing(card -> card.server.name, String.CASE_INSENSITIVE_ORDER);
        else if ("Address".equals(sort)) order = Comparator.comparing(card -> card.server.address, String.CASE_INSENSITIVE_ORDER);
        else if ("Status".equals(sort)) order = Comparator.comparing(card -> card.state.getText());
        else if ("MOTD".equals(sort)) order = Comparator.comparing(card -> card.message.getText(), String.CASE_INSENSITIVE_ORDER);
        else if ("Version".equals(sort)) order = Comparator.comparing(card -> card.version.getText(), String.CASE_INSENSITIVE_ORDER);
        else if ("Players".equals(sort)) order = Comparator.<ServerCard>comparingInt(card -> {
            ServerStatus value = serverStatuses.get(card.server.address);
            return value != null && value.online ? value.players : -1;
        }).reversed();
        else if ("Latency".equals(sort)) order = Comparator.comparingLong(card -> {
            ServerStatus value = serverStatuses.get(card.server.address);
            return value != null && value.online ? value.latency : Long.MAX_VALUE;
        });
        if (!"Favorite order".equals(sort)) ordered.sort(order.thenComparing(card -> card.server.address));
        if (reverseServerSort.isSelected()) Collections.reverse(ordered);

        String filter = String.valueOf(serverFilter.getSelectedItem());
        List<ServerCard> onlineGroup = new ArrayList<>();
        List<ServerCard> offlineGroup = new ArrayList<>();
        for (ServerCard card : ordered) {
            ServerStatus s = serverStatuses.get(card.server.address);
            boolean online = s != null && s.online;
            boolean offline = s != null && !s.online;
            boolean filterMatch = "All".equals(filter)
                    || ("Online".equals(filter) && online)
                    || ("Offline".equals(filter) && offline)
                    || ("Has players".equals(filter) && online && s.players > 0);
            String text = card.server.name + " " + card.server.address + " " + card.message.getText() + " " + card.version.getText();
            boolean queryMatch = query.isEmpty() || text.toLowerCase(Locale.ROOT).contains(query);
            boolean visible = filterMatch && queryMatch;
            card.panel.setVisible(visible);
            if (visible) {
                if (offline) offlineGroup.add(card);
                else onlineGroup.add(card);
            }
        }

        serverCards.removeAll();
        for (ServerCard card : onlineGroup) serverCards.add(card.panel);
        if (!onlineGroup.isEmpty() && !offlineGroup.isEmpty()) {
            serverCards.add(sectionDivider("Offline · " + offlineGroup.size(), null));
        }
        for (ServerCard card : offlineGroup) serverCards.add(card.panel);

        ServerCard firstVisible = !onlineGroup.isEmpty() ? onlineGroup.get(0) : (!offlineGroup.isEmpty() ? offlineGroup.get(0) : null);
        ServerCard selected = serverViews.get(selectedServerAddress);
        if (selected == null || !selected.panel.isVisible()) {
            selectedServerAddress = firstVisible == null ? null : firstVisible.server.address;
        }
        for (ServerCard card : serverViews.values()) card.selectionChanged();

        serverEmpty.setText(servers.isEmpty() ? "Add a server or import Minecraft favorites to get started." : "No favorites match your filter.");
        boolean filteredEmpty = firstVisible == null && !servers.isEmpty();
        if (serverClearFilter != null) serverClearFilter.setVisible(filteredEmpty);
        if (serverEmptyBox != null) serverEmptyBox.setVisible(firstVisible == null);
        serverEmpty.setVisible(firstVisible == null);
        serverCards.revalidate();
        serverCards.repaint();
    }

    private void selectServer(SavedServer server, boolean focus) {
        selectedServerAddress = server.address;
        for (ServerCard card : serverViews.values()) card.selectionChanged();
        ServerCard selected = serverViews.get(server.address);
        if (selected != null && focus) {
            selected.select.requestFocusInWindow();
            serverCards.scrollRectToVisible(selected.panel.getBounds());
        }
    }

    private void navigateServer(SavedServer server, int offset) {
        List<ServerCard> visible = new ArrayList<>();
        for (Component component : serverCards.getComponents()) {
            if (component.isVisible()) {
                for (ServerCard card : serverViews.values()) if (card.panel == component) visible.add(card);
            }
        }
        for (int i = 0; i < visible.size(); i++) {
            if (visible.get(i).server.address.equals(server.address)) {
                int next = Math.max(0, Math.min(visible.size() - 1, i + offset));
                selectServer(visible.get(next).server, true);
                return;
            }
        }
    }

    /** Dual-mode server presentation: borderless 108x108 icon tile with inward hover scrim, or 46px list row. */
    private final class ServerCard {
        final SavedServer server;
        final CardLayout modeLayout = new CardLayout();
        final JPanel panel = DashboardTheme.transparent(modeLayout);

        // Shared semantic/accessible fields
        final TileArt icon;
        final TileArt listIcon;
        final JToggleButton select = new JToggleButton();
        final JLabel state = new JLabel("Checking…");
        final JTextArea message = textArea(1);
        final JLabel players = new JLabel("—");
        final JLabel version = new JLabel("—");
        final JLabel latency = new JLabel("—");
        final JLabel address;

        // Grid hover overlay elements
        final HoverScrim hoverScrim = new HoverScrim(3, true);
        final JLabel hoverPlayers = new JLabel("Checking…", SwingConstants.CENTER);
        final JLabel listName = new JLabel();
        final JLabel listStatus = new JLabel("Checking…");
        final JPanel listRow;

        ServerCard(SavedServer server) {
            this.server = server;
            panel.setName("server-" + server.address);
            panel.getAccessibleContext().setAccessibleName("Favorite server " + server.name);

            icon = new TileArt(server.name, server.address);
            icon.setName("server-icon");
            icon.setIcon(DashboardTheme.serverIcon());
            icon.setToolTipText(server.name + " — " + server.address + " (click to join)");

            listIcon = new TileArt(server.name, server.address);
            listIcon.setIcon(DashboardTheme.serverIcon());
            listIcon.setPreferredSize(new Dimension(36, 36));
            listIcon.setInset(1);

            // --- GRID MODE: Pure borderless icon tile, click anywhere on tile to Join ---
            JPanel gridTile = DashboardTheme.transparent(null);
            gridTile.setLayout(new OverlayLayout(gridTile));
            gridTile.setPreferredSize(new Dimension(108, 108));
            gridTile.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));

            select.putClientProperty("html.disable", Boolean.TRUE);
            select.setText(server.name);
            select.setName("select-server-" + server.address);
            select.setHorizontalAlignment(SwingConstants.CENTER);
            select.setForeground(Color.WHITE);
            select.setFont(select.getFont().deriveFont(Font.BOLD, 11f));
            select.setContentAreaFilled(false);
            select.setBorderPainted(false);
            select.setFocusPainted(false);
            select.setMargin(new Insets(0, 0, 0, 0));
            select.setToolTipText("Click to join " + server.name + " (" + server.address + ")");
            select.getAccessibleContext().setAccessibleName("Select server " + server.name);
            select.addActionListener(e -> selectServer(server, false));
            select.addFocusListener(new FocusAdapter() { @Override public void focusGained(FocusEvent e) { selectServer(server, false); } });
            bindServerKey("LEFT", "previous-server", () -> navigateServer(server, -1));
            bindServerKey("RIGHT", "next-server", () -> navigateServer(server, 1));
            bindServerKey("UP", "previous-server-row", () -> navigateServer(server, -serverCards.columns()));
            bindServerKey("DOWN", "next-server-row", () -> navigateServer(server, serverCards.columns()));
            bindServerKey("ENTER", "join-server", () -> { selectServer(server, false); joinSelected(); });

            state.setName("server-status");
            state.putClientProperty("html.disable", Boolean.TRUE);
            state.setFont(state.getFont().deriveFont(Font.BOLD, 9f));
            state.setHorizontalAlignment(SwingConstants.CENTER);
            state.setForeground(new Color(0xCBD5E1));

            hoverPlayers.putClientProperty("html.disable", Boolean.TRUE);
            hoverPlayers.setFont(hoverPlayers.getFont().deriveFont(Font.BOLD, 9.5f));
            hoverPlayers.setForeground(new Color(0xE2E8F0));

            // Compact top header leaves the center clear for the translucent Play icon watermark
            JPanel overlayTop = DashboardTheme.transparent(new BorderLayout(0, 0));
            overlayTop.add(select, BorderLayout.NORTH);
            overlayTop.add(hoverPlayers, BorderLayout.CENTER);
            state.setPreferredSize(new Dimension(0, 0)); // Kept visible on hover for status contract without crowding Play center
            overlayTop.add(state, BorderLayout.SOUTH);

            // Freed Join slot -> 3 crisp utility buttons at bottom: Ping, Copy IP, More…
            JPanel overlayActions = DashboardTheme.transparent(new FlowLayout(FlowLayout.CENTER, 4, 0));
            JButton pingOverlay = overlayAction("Ping selected", "ping", false, () -> { selectServer(server, false); pingSelected(); });
            JButton copyOverlay = overlayAction("Copy address", "copy", false, () -> { selectServer(server, false); copyServerAddress(); });
            copyOverlay.setName("grid-copy-" + server.address);
            JButton[] moreOverlayRef = new JButton[1];
            moreOverlayRef[0] = overlayAction("More…", "more", false, () -> showActionMenu(moreOverlayRef[0]));
            overlayActions.add(pingOverlay);
            overlayActions.add(copyOverlay);
            overlayActions.add(moreOverlayRef[0]);

            hoverScrim.add(overlayTop, BorderLayout.NORTH);
            hoverScrim.add(overlayActions, BorderLayout.SOUTH);
            hoverScrim.setName("server-hover-overlay");
            setOverlayVisible(false);
            hoverScrim.setAlignmentX(0.5f);
            hoverScrim.setAlignmentY(0.5f);

            icon.setAlignmentX(0.5f);
            icon.setAlignmentY(0.5f);
            icon.setMaximumSize(new Dimension(Integer.MAX_VALUE, Integer.MAX_VALUE));
            hoverScrim.setMaximumSize(new Dimension(Integer.MAX_VALUE, Integer.MAX_VALUE));

            // OverlayLayout paints the first added child on top
            gridTile.add(hoverScrim);
            gridTile.add(icon);

            // --- LIST MODE: Crisp 46px single-line horizontal row ---
            listRow = listRowPanel(new BorderLayout(10, 0));
            listRow.add(listIcon, BorderLayout.WEST);

            JPanel listMid = DashboardTheme.transparent(new BorderLayout(0, 1));
            JPanel listTopLine = DashboardTheme.transparent(new FlowLayout(FlowLayout.LEFT, 6, 0));
            listName.putClientProperty("html.disable", Boolean.TRUE);
            listName.setText(server.name);
            listName.setFont(listName.getFont().deriveFont(Font.BOLD, 12.5f));
            address = new JLabel(server.address);
            address.putClientProperty("html.disable", Boolean.TRUE);
            address.setName("server-address");
            address.setFont(address.getFont().deriveFont(10.5f));
            DashboardTheme.tint(address, false);
            listTopLine.add(listName);
            listTopLine.add(address);

            message.setName("server-message");
            message.setFocusable(false);
            message.setFont(message.getFont().deriveFont(10.5f));
            message.setRows(1);
            message.setLineWrap(false);
            DashboardTheme.tint(message, false);
            listMid.add(listTopLine, BorderLayout.NORTH);
            listMid.add(message, BorderLayout.CENTER);
            listRow.add(listMid, BorderLayout.CENTER);

            JPanel listEast = DashboardTheme.transparent(new FlowLayout(FlowLayout.RIGHT, 4, 4));
            listStatus.putClientProperty("html.disable", Boolean.TRUE);
            listStatus.setFont(listStatus.getFont().deriveFont(Font.BOLD, 10.5f));
            players.setName("server-players");
            version.setName("server-version");
            latency.setName("server-latency");
            for (JLabel fact : new JLabel[]{players, version, latency}) {
                fact.putClientProperty("html.disable", Boolean.TRUE);
                fact.setFont(fact.getFont().deriveFont(10.5f));
                DashboardTheme.tint(fact, false);
            }
            listEast.add(listStatus);
            listEast.add(players);
            listEast.add(version);
            listEast.add(latency);
            listEast.add(primaryCompactButton("Join", "join", () -> { selectServer(server, false); joinSelected(); }));
            listEast.add(microIconButton("Ping selected", "ping", () -> { selectServer(server, false); pingSelected(); }));
            listEast.add(microIconButton("Copy address", "copy", () -> { selectServer(server, false); copyServerAddress(); }));
            listEast.add(microIconButton("Edit server", "edit", () -> { selectServer(server, false); editServer(); }));
            listEast.add(microIconButton("Remove", "delete", () -> { selectServer(server, false); removeServer(); }));
            JButton[] listMoreRef = new JButton[1];
            listMoreRef[0] = microIconButton("More…", "more", () -> showActionMenu(listMoreRef[0]));
            listEast.add(listMoreRef[0]);
            listRow.add(listEast, BorderLayout.EAST);

            panel.add(gridTile, "grid");
            panel.add(listRow, "list");

            installHover(panel, this::setHovered,
                    () -> {
                        if (!serverCards.isListView()) { selectServer(server, false); joinSelected(); }
                        else selectServer(server, true);
                    },
                    () -> { if (serverCards.isListView()) { selectServer(server, false); joinSelected(); } },
                    null);
        }

        void setListMode(boolean list) {
            modeLayout.show(panel, list ? "list" : "grid");
            if (list) setOverlayVisible(false);
        }

        private void setOverlayVisible(boolean visible) {
            hoverScrim.setVisible(visible);
            select.setVisible(visible);
            state.setVisible(visible);
            hoverPlayers.setVisible(visible);
            hoverScrim.repaint();
        }

        private void setHovered(boolean hovered) {
            if (!serverCards.isListView()) {
                setOverlayVisible(hovered);
            } else {
                listRow.putClientProperty("AutoPlug.hovered", hovered);
                listRow.repaint();
            }
        }

        private void showActionMenu(Component anchor) {
            selectServer(server, false);
            JPopupMenu menu = new JPopupMenu();
            ServerStatus ping = serverStatuses.get(server.address);
            String targetVer = ping != null && ping.online ? gameVersionFromStatus(ping.version) : "";
            menu.add(buildPlayWithProfileMenu("Join with profile", targetVer, p -> joinServer(server, p)));
            if (!serverCards.isListView()) {
                menu.addSeparator();
                menu.add(menuItem("Edit…", "edit", () -> editServer()));
                menu.add(menuItem("Details…", "more", () -> showServerDetails(server)));
                menu.addSeparator();
                menu.add(menuItem("Remove", "delete", () -> removeServer()));
            } else {
                menu.add(menuItem("Details…", "more", () -> showServerDetails(server)));
            }
            if (anchor != null && anchor.isShowing()) menu.show(anchor, 0, anchor.getHeight());
            else showServerDetails(server);
        }

        private void bindServerKey(String key, String name, Runnable action) {
            select.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke(key), name);
            select.getActionMap().put(name, new AbstractAction() {
                @Override public void actionPerformed(ActionEvent event) { action.run(); }
            });
        }

        void selectionChanged() {
            boolean selected = server.address.equals(selectedServerAddress);
            select.setSelected(selected);
            icon.setSelected(selected);
            listIcon.setSelected(selected);
            panel.putClientProperty("AutoPlug.selected", selected);
            listRow.putClientProperty("AutoPlug.selected", selected);
            panel.repaint();
        }

        void update(ServerStatus ping) {
            boolean online = ping != null && ping.online;
            boolean offline = ping != null && !ping.online;
            String stateText = ping == null ? "Checking…" : online ? "Online" : "Offline · Unavailable";
            state.setText(stateText);
            state.putClientProperty("server-online", ping == null ? null : ping.online);
            listStatus.setText(ping == null ? "Checking…" : online ? "● Online" : "○ Offline");
            listStatus.setForeground(ping == null ? DashboardTheme.warnColor() : online ? DashboardTheme.onlineColor() : DashboardTheme.offlineColor());

            Color dotColor = ping == null ? DashboardTheme.warnColor() : online ? DashboardTheme.onlineColor() : DashboardTheme.offlineColor();
            icon.setStatusDot(dotColor);
            listIcon.setStatusDot(dotColor);
            icon.setCornerTag(online ? String.valueOf(ping.players) : null,
                    online && ping.players > 0 ? new Color(16, 185, 129, 215) : new Color(15, 23, 42, 185));
            icon.setDimmed(offline);
            listIcon.setDimmed(offline);

            Icon artwork = ping != null && ping.icon != null ? new ImageIcon(ping.icon) : DashboardTheme.serverIcon();
            icon.setIcon(artwork);
            listIcon.setIcon(artwork);

            String detail = ping == null ? "Checking status…" : online ? Objects.toString(ping.motd, "") : Objects.toString(ping.message, "Status unavailable");
            message.setText(detail.replace('\n', ' '));
            message.setCaretPosition(0);
            message.setToolTipText(detail);

            String playerSummary = online ? ping.players + " / " + ping.capacity : "—";
            players.setText("Players: " + playerSummary);
            version.setText(online && ping.version != null && !ping.version.isEmpty() ? ping.version : "—");
            latency.setText(online ? ping.latency + " ms" : "Latency: —");
            hoverPlayers.setText(online ? ping.players + "/" + ping.capacity + " · " + ping.latency + "ms" : (offline ? "Offline" : "Checking…"));
            hoverPlayers.setForeground(online ? new Color(0x6EE7B7) : new Color(0xCBD5E1));

            String tip = server.name + " (" + server.address + ")" + (online ? " — " + ping.players + "/" + ping.capacity + " · " + ping.latency + "ms" : " — " + stateText);
            icon.setToolTipText(tip);
        }
    }

    private void joinSelected() {
        SavedServer server = selectedServer();
        if (server != null) joinServer(server, serverProfileUserPicked ? selectedExplicitProfile(serverProfilePicker) : null);
    }

    /**
     * Zero-popup smart server join:
     * 1. Enforces Microsoft sign-in (or unlocked developer mode) per Mojang EULA.
     * 2. Uses explicit profile (toolbar picker / context menu) OR smartly resolves remembered -> default -> version-matched profile immediately.
     * 3. Only shows at most ONE dialog if no profile exists for the server's Minecraft version.
     */
    private void joinServer(SavedServer server, ProfileInfo explicitProfile) {
        requireSignedIn("join " + server.name, () -> joinServerAuthorized(server, explicitProfile));
    }

    private void joinServerAuthorized(SavedServer server, ProfileInfo explicitProfile) {
        ServerStatus ping = serverStatuses.get(server.address);
        String targetVersion = ping != null && ping.online ? gameVersionFromStatus(ping.version) : "";
        List<ProfileInfo> clients = readyClientProfiles();

        // Explicit profile picked in toolbar or menu -> auto-adapt if server runs another version
        if (explicitProfile != null) {
            if (!ready(explicitProfile)) return;
            if (ping != null && ping.online && !targetVersion.isEmpty() && !versionMatches(ping.version, explicitProfile.gameVersion)) {
                adaptProfileAndRun(explicitProfile, targetVersion, server.name, adapted -> launchOnServer(server, adapted));
                return;
            }
            launchOnServer(server, explicitProfile);
            return;
        }

        if (clients.isEmpty()) {
            run("Preparing your default Minecraft profile", () -> { actions.ensureDefaultProfiles(targetVersion); return actions.profiles(); }, result -> {
                profiles = result; showProfiles(); refreshDefaultProfiles();
                if (readyClientProfiles().isEmpty()) information("Default profile unavailable", "AutoPlug could not prepare the default client. Check the activity details and try again.");
                else joinServerAuthorized(server, null);
            });
            return;
        }

        ProfileInfo base = preferredBase(clients);
        run("Resolving best profile for " + server.name, () -> actions.preferredProfile("server:" + server.address), rememberedId -> {
            ProfileInfo resolved = resolveBestServerProfile(clients, rememberedId, base, targetVersion, ping != null && ping.online);
            if (resolved != null) {
                launchOnServer(server, resolved);
                return;
            }
            // No local profile on targetVersion yet -> automatically adapt the base profile's mods/loader to targetVersion
            adaptProfileAndRun(base, targetVersion, server.name, adapted -> launchOnServer(server, adapted));
        });
    }

    static boolean isAutoAdaptedVariant(ProfileInfo profile) {
        return profile != null && profile.name != null && profile.name.contains(ADAPTED_MARKER) && profile.name.endsWith("]");
    }

    /**
     * Automatically adapts a version-agnostic profile to {@code targetVersion}:
     * reuses an existing ready cached variant if present, otherwise clones and upgrades/downgrades its mods automatically.
     * Cached variants are grouped silently under their parent profile so the Profiles grid never gets cluttered.
     */
    private void adaptProfileAndRun(ProfileInfo base, String targetVersion, String targetLabel, Consumer<ProfileInfo> onReady) {
        if (base == null || targetVersion == null || targetVersion.trim().isEmpty() || targetVersion.equals(base.gameVersion)) {
            if (base != null) onReady.accept(base);
            return;
        }
        String adaptedName = base.name + ADAPTED_MARKER + targetVersion + "]";
        for (ProfileInfo existing : readyClientProfiles()) {
            if (targetVersion.equals(existing.gameVersion)
                    && base.loader.equalsIgnoreCase(existing.loader)
                    && (existing.name.equalsIgnoreCase(adaptedName) || existing.name.equalsIgnoreCase(base.name + " " + targetVersion))) {
                onReady.accept(existing);
                return;
            }
        }
        run("Adapting " + base.name + " for Minecraft " + targetVersion,
                () -> actions.cloneProfile(base.id, adaptedName, targetVersion, base.loader),
                cloned -> finishProfileAdaptation(cloned, targetLabel, onReady));
    }

    private void finishProfileAdaptation(ProfileInfo cloned, String targetLabel, Consumer<ProfileInfo> onReady) {
        refreshProfiles();
        if (cloned.launchable) { onReady.accept(cloned); return; }
        run("Checking adapted profile compatibility", () -> actions.checkProfile(cloned.id), plan -> {
            if (!confirmText("Review incompatible mods before launching", plan + "\n\nApply updates and launch “" + targetLabel + "”?")) return;
            run("Updating mods for adapted profile", () -> actions.updateProfile(cloned.id), summary ->
                run("Verifying adapted profile", actions::profiles, updated -> {
                    profiles = updated; showProfiles(); refreshDefaultProfiles();
                    ProfileInfo readyCloned = findProfileById(updated, cloned.id);
                    if (readyCloned != null && readyCloned.launchable) onReady.accept(readyCloned);
                    else information("Migration summary", summary);
                }));
        });
    }

    private ProfileInfo resolveBestServerProfile(List<ProfileInfo> readyClients, String rememberedId, ProfileInfo base,
                                                 String targetVersion, boolean serverOnline) {
        ProfileInfo remembered = findProfileById(readyClients, rememberedId);
        if (!serverOnline || targetVersion.isEmpty()) {
            return remembered != null ? remembered : base;
        }
        // 1. Remembered profile for this server if version matches
        if (remembered != null && targetVersion.equals(remembered.gameVersion)) return remembered;
        // 2. Global default if version matches
        if (base != null && targetVersion.equals(base.gameVersion)) return base;
        // 3. Any ready client profile matching the server's version (preferring default loader)
        ProfileInfo exactLoader = matchingClientProfile(readyClients, targetVersion, base != null ? base.loader : "VANILLA");
        if (exactLoader != null) return exactLoader;
        for (ProfileInfo p : readyClients) if (targetVersion.equals(p.gameVersion)) return p;
        return null;
    }

    private ProfileInfo preferredBase(List<ProfileInfo> clients) {
        if (loadedSettings != null) {
            for (ProfileInfo profile : clients) if (profile.id.equals(loadedSettings.defaultProfile) && profile.launchable && !profile.template) return profile;
        }
        for (ProfileInfo profile : clients) if (profile.launchable && !profile.template) return profile;
        return clients.get(0);
    }

    private void launchOnServer(SavedServer server, ProfileInfo profile) {
        if (!ready(profile)) return;
        runWithModConflictCheck(profile, () -> {
            ServerAddress address = ServerAddress.parse(server.address);
            run("Launching " + profile.name, () -> {
                actions.launchProfile(profile.id, address.host, address.port);
                try { actions.rememberProfile("server:" + server.address, profile.id); browser.recordJoined(server.address); }
                catch (Exception e) { receiveProgress("Minecraft started, but the last-used choice could not be saved: " + message(e)); }
                return null;
            }, ignored -> { status.setText("Launch requested for " + server.name); refreshServers(); refreshProfiles(); });
        });
    }

    static String gameVersionFromStatus(String version) {
        if (version == null) return "";
        java.util.regex.Matcher match = java.util.regex.Pattern.compile("(?<![0-9A-Za-z.])(?:[0-9]{2}w[0-9]{2}[a-z]|[0-9]+\\.[0-9]+(?:\\.[0-9]+)?(?:-(?:pre|rc)[0-9]+)?)(?![0-9A-Za-z.-])").matcher(version);
        String result = "";
        while (match.find()) {
            if (!result.isEmpty() && !result.equals(match.group())) return "";
            result = match.group();
        }
        return result;
    }

    static ProfileInfo matchingClientProfile(List<ProfileInfo> profiles, String version, String loader) {
        if (version == null || version.isEmpty() || loader == null) return null;
        for (ProfileInfo profile : profiles) {
            if ("MODS".equalsIgnoreCase(profile.type) && profile.gameVersion.equals(version)
                    && profile.loader.equalsIgnoreCase(loader) && profile.launchable && !profile.template) return profile;
        }
        return null;
    }

    static boolean versionMatches(String serverVersion, String profileVersion) {
        if (serverVersion == null || profileVersion == null || profileVersion.isEmpty()) return false;
        return java.util.regex.Pattern.compile("(?<![0-9A-Za-z.-])" + java.util.regex.Pattern.quote(profileVersion) + "(?![0-9A-Za-z.-])").matcher(serverVersion).find();
    }

    // =========================================================================
    // WORLDS — Unified single-row toolbar + Borderless Icon Grid + Compact List
    // =========================================================================

    private JPanel worldsPage() {
        JPanel page = page("Worlds", "Your Minecraft saves and online worlds, together in one place.");

        worldSearch.setName("world-search");
        DashboardTheme.compact(worldSearch);
        worldSearch.setPreferredSize(new Dimension(140, 24));
        worldSearch.setToolTipText("Search worlds by name or version");
        worldSearch.putClientProperty("JTextField.placeholderText", "Search worlds…");
        addDocumentListener(worldSearch, this::showWorlds);

        worldFilter.setName("world-filter");
        DashboardTheme.compact(worldFilter);
        worldFilter.setToolTipText("Filter worlds");
        worldFilter.addActionListener(e -> { saveStrPref("worlds.filter", String.valueOf(worldFilter.getSelectedItem())); showWorlds(); });

        worldSort.setName("world-sort");
        DashboardTheme.compact(worldSort);
        worldSort.setToolTipText("Sort worlds");
        worldSort.addActionListener(e -> { saveStrPref("worlds.sort", String.valueOf(worldSort.getSelectedItem())); showWorlds(); });

        configureProfilePicker(worldProfilePicker, "world-profile-picker", "Client profile used when launching worlds");
        worldProfilePicker.addActionListener(e -> {
            if (!restoringPrefs) worldProfileUserPicked = true;
            ProfileInfo p = selectedExplicitProfile(worldProfilePicker);
            saveStrPref("worlds.profile", p == null ? "" : p.id);
        });

        reverseWorldSort.setName("world-sort-descending");
        styleMicroToggle(reverseWorldSort, "sort", "Reverse sort order");
        reverseWorldSort.addActionListener(e -> { saveBoolPref("worlds.reverse", reverseWorldSort.isSelected()); showWorlds(); });

        JPanel viewToggle = createViewModeSwitch(worldGridMode, worldViewMode, "world-view-mode", list -> {
            worldCards.setListView(list);
            for (WorldCard card : worldViews.values()) card.setListMode(list);
            saveBoolPref("worlds.list", list);
            worldCards.revalidate();
            worldCards.repaint();
        });

        JPanel controls = DashboardTheme.chromeBar(new BorderLayout(6, 0));
        controls.setName("world-top-strip");
        JPanel leftControls = DashboardTheme.transparent(new WrapLayout(FlowLayout.LEFT, 4, 0));
        leftControls.add(worldSearch);
        leftControls.add(worldFilter);
        leftControls.add(worldSort);
        leftControls.add(reverseWorldSort);
        leftControls.add(worldProfilePicker);
        controls.add(leftControls, BorderLayout.CENTER);

        JPanel rightControls = DashboardTheme.transparent(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        rightControls.add(viewToggle);
        rightControls.add(primaryCompactButton("Create world", "world", this::createWorld));
        rightControls.add(microIconButton("Refresh", "refresh", this::refreshWorlds));
        controls.add(rightControls, BorderLayout.EAST);
        page.add(controls, BorderLayout.NORTH);

        JPanel body = DashboardTheme.transparent(new BorderLayout(0, 4));
        worldCards.setName("world-cards");
        worldCards.setBorder(new EmptyBorder(4, 2, 4, 2));
        worldClearFilter = compactActionButton("Clear filters", "close", () -> {
            worldSearch.setText("");
            worldFilter.setSelectedIndex(0);
        });
        worldEmptyBox = emptyStateBox(worldEmpty, worldClearFilter);
        body.add(worldEmptyBox, BorderLayout.NORTH);
        body.add(DashboardTheme.scroll(worldCards), BorderLayout.CENTER);
        page.add(body, BorderLayout.CENTER);
        return page;
    }

    private void createWorld() { createWorld(false); }

    private void createWorld(boolean defaultsChecked) {
        List<ProfileInfo> serverProfiles = new ArrayList<>();
        for (ProfileInfo p : profiles) if (!"MODS".equalsIgnoreCase(p.type) && p.launchable) serverProfiles.add(p);
        List<ProfileInfo> clientProfiles = clientProfiles();
        clientProfiles.removeIf(p -> !p.launchable || p.template);
        if (serverProfiles.isEmpty() || clientProfiles.isEmpty()) {
            if (defaultsChecked) {
                information("Default profiles unavailable", "AutoPlug could not prepare matching defaults. Check the activity details and try again.");
                return;
            }
            run("Preparing default world profiles", () -> { actions.ensureDefaultProfiles(""); return actions.profiles(); }, result -> {
                profiles = result; showProfiles(); refreshDefaultProfiles(); createWorld(true);
            });
            return;
        }
        JTextField name = new JTextField();
        JComboBox<ProfileInfo> server = new JComboBox<>(serverProfiles.toArray(new ProfileInfo[0]));
        JComboBox<ProfileInfo> client = new JComboBox<>(clientProfiles.toArray(new ProfileInfo[0]));
        JCheckBox eula = new JCheckBox("I accept the Minecraft EULA");
        if (!form("Create online world", fields("World name", name, "Server profile", server, "Client profile", client, "Minecraft EULA", toolbar(eula, button("Read EULA", this::openEula))))) return;
        if (!required(name)) return;
        ProfileInfo serverProfile = (ProfileInfo) server.getSelectedItem(), clientProfile = (ProfileInfo) client.getSelectedItem();
        if (serverProfile == null || clientProfile == null) return;
        boolean accepted = eula.isSelected();
        String worldName = name.getText().trim();
        run("Creating isolated world", () -> {
            WorldInfo world = actions.createWorld(worldName, serverProfile.id, clientProfile.id);
            if (accepted) actions.setWorldEulaAccepted(world.id, true);
            return world;
        }, world -> { refreshWorlds(); showProfiles(); });
    }

    private void refreshWorlds() {
        run("Loading worlds", actions::worlds, result -> { worlds = result; showWorlds(); showProfiles(); });
    }

    private void showWorlds() {
        worldCards.removeAll();
        worldViews.clear();
        String query = worldSearch.getText().trim().toLowerCase(Locale.ROOT);
        String filter = String.valueOf(worldFilter.getSelectedItem());
        String sort = String.valueOf(worldSort.getSelectedItem());

        List<WorldInfo> filtered = new ArrayList<>();
        for (WorldInfo world : worlds) {
            if ("Singleplayer".equals(filter) && !world.local) continue;
            if ("Online worlds".equals(filter) && world.local) continue;
            if ("Running".equals(filter) && !world.running) continue;
            if ("Modded".equals(filter) && !world.modded) continue;
            if ("Vanilla".equals(filter) && world.modded) continue;
            if ("Quick Play".equals(filter) && !world.quickPlayEligible) continue;
            if (!query.isEmpty() && !world.name.toLowerCase(Locale.ROOT).contains(query)
                    && !world.gameVersion.toLowerCase(Locale.ROOT).contains(query)) continue;
            filtered.add(world);
        }

        Comparator<WorldInfo> comparator;
        if ("Name".equals(sort)) comparator = Comparator.comparing(w -> w.name, String.CASE_INSENSITIVE_ORDER);
        else if ("Size".equals(sort)) comparator = Comparator.<WorldInfo>comparingLong(w -> w.sizeBytes).reversed();
        else if ("Version".equals(sort)) comparator = Comparator.<WorldInfo, String>comparing(w -> w.gameVersion, String.CASE_INSENSITIVE_ORDER).reversed();
        else comparator = Comparator.<WorldInfo>comparingLong(w -> w.lastPlayed).reversed();
        filtered.sort(Comparator.<WorldInfo, Boolean>comparing(w -> !w.running).thenComparing(comparator));
        if (reverseWorldSort.isSelected()) Collections.reverse(filtered);

        boolean listMode = worldCards.isListView();
        for (WorldInfo world : filtered) {
            WorldCard card = new WorldCard(world);
            card.setListMode(listMode);
            worldViews.put(world.id, card);
            worldCards.add(card.panel);
        }

        worldEmpty.setText(worlds.isEmpty() ? "Minecraft saves appear here automatically, or create an online world." : "No worlds match your filter.");
        boolean filteredEmpty = filtered.isEmpty() && !worlds.isEmpty();
        if (worldClearFilter != null) worldClearFilter.setVisible(filteredEmpty);
        if (worldEmptyBox != null) worldEmptyBox.setVisible(filtered.isEmpty());
        worldEmpty.setVisible(filtered.isEmpty());
        worldCards.revalidate();
        worldCards.repaint();
    }

    /** Dual-mode world presentation: borderless 112x112 icon tile with inward hover scrim, or 48px list row. */
    private final class WorldCard {
        final WorldInfo world;
        final CardLayout modeLayout = new CardLayout();
        final JPanel panel = DashboardTheme.transparent(modeLayout);
        final TileArt icon;
        final TileArt listIcon;
        final HoverScrim hoverScrim = new HoverScrim(3, true);
        final JPanel listRow;

        WorldCard(WorldInfo world) {
            this.world = world;
            panel.setName("world-" + world.id);
            panel.getAccessibleContext().setAccessibleName("World " + world.name);

            String versionText = knownWorldVersion(world) ? world.gameVersion : "version unknown";
            String uptime = world.running ? liveUptimeSuffix(world.runningSinceMs) : "";
            String kindLabel = (world.local ? "Singleplayer" : "Online world") + (world.running ? " · Live" + (uptime.isEmpty() ? "" : " " + uptime) : "");

            icon = new TileArt(world.name, world.id);
            icon.setCornerTag(world.running ? (uptime.isEmpty() ? "LIVE" : "LIVE · " + uptime) : world.local ? "SP" : "MP",
                    world.running ? new Color(16, 185, 129, 215) : world.local ? new Color(15, 23, 42, 180) : new Color(37, 99, 235, 210));
            if (world.running) icon.setStatusDot(DashboardTheme.onlineColor());
            else if (!world.local) icon.setStatusDot(DashboardTheme.accent());
            String playtimeTip = world.playtimeSeconds > 0 ? " · Playtime: " + formatDuration(world.playtimeSeconds) : "";
            icon.setToolTipText(world.name + " · " + kindLabel + " · Minecraft " + versionText + playtimeTip + " (click to play)");

            listIcon = new TileArt(world.name, world.id);
            listIcon.setPreferredSize(new Dimension(38, 38));
            listIcon.setInset(1);
            if (world.running) listIcon.setStatusDot(DashboardTheme.onlineColor());

            ImageIcon cached = world.thumbnail == null ? null : worldThumbCache.get(world.thumbnail);
            if (cached != null) {
                icon.setIcon(cached);
                listIcon.setIcon(cached);
            } else if (world.thumbnail != null && !world.thumbnail.isEmpty()) {
                run("Loading world thumbnail", () -> {
                    File file = new File(world.thumbnail);
                    if (!file.isFile() || file.length() > 8 * 1024 * 1024) return null;
                    java.awt.image.BufferedImage bitmap = javax.imageio.ImageIO.read(file);
                    return bitmap == null ? null : new ImageIcon(bitmap);
                }, loaded -> {
                    if (loaded != null) {
                        worldThumbCache.put(world.thumbnail, loaded);
                        icon.setIcon(loaded);
                        listIcon.setIcon(loaded);
                    }
                });
            }

            // --- GRID MODE: Click anywhere on the icon tile to launch/play directly ---
            JPanel gridTile = DashboardTheme.transparent(null);
            gridTile.setLayout(new OverlayLayout(gridTile));
            gridTile.setPreferredSize(new Dimension(112, 112));
            gridTile.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));

            JLabel gridName = new JLabel(world.name, SwingConstants.CENTER);
            gridName.putClientProperty("html.disable", Boolean.TRUE);
            gridName.setFont(gridName.getFont().deriveFont(Font.BOLD, 11f));
            gridName.setForeground(Color.WHITE);

            JLabel gridKind = new JLabel(kindLabel, SwingConstants.CENTER);
            gridKind.putClientProperty("html.disable", Boolean.TRUE);
            gridKind.setFont(gridKind.getFont().deriveFont(Font.BOLD, 9.5f));
            gridKind.setForeground(world.running ? new Color(0x6EE7B7) : new Color(0x93C5FD));

            // Compact top header leaves the center clear for the translucent Play icon watermark
            JPanel overlayTop = DashboardTheme.transparent(new BorderLayout(0, 1));
            overlayTop.add(gridName, BorderLayout.NORTH);
            overlayTop.add(gridKind, BorderLayout.SOUTH);

            // Freed Launch/Play slot -> 3 crisp utility buttons at bottom
            JPanel overlayActions = DashboardTheme.transparent(new FlowLayout(FlowLayout.CENTER, 4, 0));
            JButton[] moreBtnRef = new JButton[1];
            moreBtnRef[0] = overlayAction("More…", "more", false, () -> showActionMenu(moreBtnRef[0]));
            if (world.local) {
                overlayActions.add(overlayAction("Datapacks & packs", "import", false, () -> openWorldPacks(world)));
                overlayActions.add(overlayAction("Open folder", "folder", false, () -> openFolder(world.directory)));
                overlayActions.add(moreBtnRef[0]);
            } else {
                overlayActions.add(overlayAction("Server console", "console", false, () -> manageWorld(world)));
                overlayActions.add(overlayAction("Share world", "share", false, () -> shareManagedWorld(world)));
                overlayActions.add(moreBtnRef[0]);
            }

            hoverScrim.add(overlayTop, BorderLayout.NORTH);
            hoverScrim.add(overlayActions, BorderLayout.SOUTH);
            hoverScrim.setVisible(false);
            hoverScrim.setAlignmentX(0.5f);
            hoverScrim.setAlignmentY(0.5f);
            hoverScrim.setMaximumSize(new Dimension(Integer.MAX_VALUE, Integer.MAX_VALUE));

            icon.setAlignmentX(0.5f);
            icon.setAlignmentY(0.5f);
            icon.setMaximumSize(new Dimension(Integer.MAX_VALUE, Integer.MAX_VALUE));

            gridTile.add(hoverScrim);
            gridTile.add(icon);

            // --- LIST MODE ---
            listRow = listRowPanel(new BorderLayout(10, 0));
            listRow.add(listIcon, BorderLayout.WEST);

            JPanel listMid = DashboardTheme.transparent(new BorderLayout(0, 1));
            JPanel titleRow = DashboardTheme.transparent(new FlowLayout(FlowLayout.LEFT, 5, 0));
            JLabel nameLabel = new JLabel(world.name);
            nameLabel.putClientProperty("html.disable", Boolean.TRUE);
            nameLabel.setFont(nameLabel.getFont().deriveFont(Font.BOLD, 12.5f));
            titleRow.add(nameLabel);
            titleRow.add(DashboardTheme.badge(kindLabel,
                    world.running ? new Color(16, 185, 129, 38) : null,
                    world.running ? DashboardTheme.onlineColor() : null));
            if (world.metadataAvailable && world.quickPlayEligible) {
                titleRow.add(DashboardTheme.badge("Quick Play"));
            }

            String sub = "Minecraft " + versionText
                    + (world.local ? "" : " · Server: " + profileName(world.serverProfileId) + " · Client: " + profileName(world.clientProfileId))
                    + (world.metadataAvailable && world.sizeBytes >= 0 ? " · " + readableSize(world.sizeBytes, !world.sizeComplete) : "")
                    + (world.playtimeSeconds > 0 ? " · Playtime: " + formatDuration(world.playtimeSeconds) : "");
            JLabel subLabel = new JLabel(sub);
            subLabel.putClientProperty("html.disable", Boolean.TRUE);
            subLabel.setFont(subLabel.getFont().deriveFont(10.5f));
            DashboardTheme.tint(subLabel, false);

            listMid.add(titleRow, BorderLayout.NORTH);
            listMid.add(subLabel, BorderLayout.CENTER);
            listRow.add(listMid, BorderLayout.CENTER);

            JPanel listActions = DashboardTheme.transparent(new FlowLayout(FlowLayout.RIGHT, 4, 4));
            JButton[] listMoreRef = new JButton[1];
            listMoreRef[0] = microIconButton("More…", "more", () -> showActionMenu(listMoreRef[0]));
            if (world.local) {
                listActions.add(primaryCompactButton("Launch", "launch", () -> launchLocalWorld(world)));
                listActions.add(compactActionButton("Packs", "import", () -> openWorldPacks(world)));
                listActions.add(compactActionButton("Open folder", "folder", () -> openFolder(world.directory)));
                listActions.add(listMoreRef[0]);
            } else {
                listActions.add(primaryCompactButton("Play locally", "play", () -> launchManagedWorld(world, false)));
                listActions.add(compactActionButton("Server console", "console", () -> manageWorld(world)));
                listActions.add(compactActionButton("Share", "share", () -> shareManagedWorld(world)));
                listActions.add(microIconButton("Open folder", "folder", () -> openFolder(world.directory)));
                listActions.add(compactActionButton("Minecraft EULA", "eula", () -> acceptWorldEula(world)));
                listActions.add(listMoreRef[0]);
            }
            listRow.add(listActions, BorderLayout.EAST);

            panel.add(gridTile, "grid");
            panel.add(listRow, "list");

            installHover(panel, this::setHovered,
                    () -> {
                        if (!worldCards.isListView()) {
                            if (world.local) launchLocalWorld(world); else launchManagedWorld(world, false);
                        }
                    },
                    () -> {
                        if (worldCards.isListView()) {
                            if (world.local) launchLocalWorld(world); else launchManagedWorld(world, false);
                        }
                    },
                    null);
        }

        void setListMode(boolean list) {
            modeLayout.show(panel, list ? "list" : "grid");
            if (list) hoverScrim.setVisible(false);
        }

        private void setHovered(boolean hovered) {
            if (!worldCards.isListView()) {
                hoverScrim.setVisible(hovered);
                hoverScrim.repaint();
            } else {
                listRow.putClientProperty("AutoPlug.hovered", hovered);
                listRow.repaint();
            }
        }

        private void showActionMenu(Component anchor) {
            JPopupMenu menu = new JPopupMenu();
            if (world.local) {
                menu.add(buildPlayWithProfileMenu("Launch with profile", world.gameVersion, p -> launchLocalWorld(world, p)));
                menu.add(menuItem("Snapshots & restore…", "backup", () -> WorldSnapshotManager.showSnapshotsDialog(
                        SwingUtilities.getWindowAncestor(DashboardPanel.this), actions.dataDirectory(), world, DashboardPanel.this::refreshWorlds)));
                menu.add(menuItem("Details…", "more", () -> showWorldDetails(world)));
            } else {
                menu.add(buildPlayWithProfileMenu("Play with profile", world.gameVersion, p -> launchManagedWorld(world, false, p)));
                if (world.running) {
                    menu.add(menuItem("Stop online world", "close", () -> run("Stopping " + world.name, () -> { actions.stopWorld(world.id); return null; }, ignored -> refreshWorlds())));
                }
                menu.add(menuItem("Snapshots & restore…", "backup", () -> WorldSnapshotManager.showSnapshotsDialog(
                        SwingUtilities.getWindowAncestor(DashboardPanel.this), actions.dataDirectory(), world, DashboardPanel.this::refreshWorlds)));
                menu.add(menuItem("Datapacks & packs…", "import", () -> openWorldPacks(world)));
                if (!worldCards.isListView()) {
                    menu.add(menuItem("Minecraft EULA…", "eula", () -> acceptWorldEula(world)));
                    menu.add(menuItem("Open folder", "folder", () -> openFolder(world.directory)));
                }
                menu.addSeparator();
                menu.add(menuItem("Details…", "more", () -> showWorldDetails(world)));
            }
            if (anchor != null && anchor.isShowing()) menu.show(anchor, 0, anchor.getHeight());
            else showWorldDetails(world);
        }
    }

    private void showWorldDetails(WorldInfo world) {
        JPanel body = DashboardTheme.transparent(new BorderLayout(14, 10));
        body.setPreferredSize(new Dimension(500, 230));

        TileArt art = new TileArt(world.name, world.id);
        art.setPreferredSize(new Dimension(72, 72));
        if (world.thumbnail != null && worldThumbCache.containsKey(world.thumbnail)) art.setIcon(worldThumbCache.get(world.thumbnail));
        JPanel left = DashboardTheme.transparent(new FlowLayout(FlowLayout.CENTER, 0, 0));
        left.add(art);
        body.add(left, BorderLayout.WEST);

        JPanel info = DashboardTheme.transparent(DashboardTheme.verticalStack());
        JLabel title = new JLabel(world.name);
        title.putClientProperty("html.disable", Boolean.TRUE);
        title.setFont(title.getFont().deriveFont(Font.BOLD, 16f));
        info.add(title);

        JPanel badges = DashboardTheme.transparent(new FlowLayout(FlowLayout.LEFT, 4, 4));
        badges.add(DashboardTheme.badge(world.local ? "Singleplayer" : "Online world" + (world.running ? " · Online" : "")));
        badges.add(DashboardTheme.badge("Minecraft " + (knownWorldVersion(world) ? world.gameVersion : "version unknown")));
        if (world.metadataAvailable && world.quickPlayEligible) badges.add(DashboardTheme.badge("Quick Play"));
        info.add(badges);

        JTextArea meta = textArea(5);
        StringBuilder sb = new StringBuilder();
        if (!world.local) {
            sb.append("Server profile: ").append(profileName(world.serverProfileId))
                    .append("  ·  Client profile: ").append(profileName(world.clientProfileId)).append('\n');
        }
        sb.append(worldMetadata(world)).append('\n');
        if (world.playtimeSeconds > 0) sb.append("Tracked playtime: ").append(formatDuration(world.playtimeSeconds)).append('\n');
        if (!world.dataPacks.isEmpty()) sb.append("Datapacks: ").append(String.join(", ", world.dataPacks)).append('\n');
        sb.append("Folder: ").append(world.directory);
        meta.setText(sb.toString());
        meta.setCaretPosition(0);
        DashboardTheme.tint(meta, false);
        JScrollPane scroll = new JScrollPane(meta);
        scroll.setBorder(BorderFactory.createLineBorder(DashboardTheme.borderColor(), 1, true));
        scroll.setPreferredSize(new Dimension(380, 96));
        info.add(scroll);

        ProfileInfo currentChoice = !world.local ? findProfileById(readyClientProfiles(), world.clientProfileId) : selectedExplicitProfile(worldProfilePicker);
        JComboBox<Object> profilePicker = buildProfileComboForDialog(currentChoice);
        JPanel profRow = DashboardTheme.transparent(new BorderLayout(8, 0));
        profRow.setBorder(new EmptyBorder(6, 0, 0, 0));
        profRow.add(mutedMicroLabel("Client profile:"), BorderLayout.WEST);
        profRow.add(profilePicker, BorderLayout.CENTER);
        info.add(profRow);
        body.add(info, BorderLayout.CENTER);

        Object[] options = world.local
                ? new Object[]{"Launch", "Snapshots", "Open folder", "Close"}
                : new Object[]{"Play locally", "Server console", "Snapshots", "Share", "View profile", "Minecraft EULA", "Open folder", "Close"};
        int choice = JOptionPane.showOptionDialog(this, body, "World details",
                JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null, options, options[0]);
        if (choice < 0 || choice == options.length - 1) return;
        ProfileInfo chosenProfile = profilePicker.getSelectedItem() instanceof ProfileInfo ? (ProfileInfo) profilePicker.getSelectedItem() : null;
        if (world.local) {
            if (choice == 0) launchLocalWorld(world, chosenProfile);
            else if (choice == 1) WorldSnapshotManager.showSnapshotsDialog(SwingUtilities.getWindowAncestor(this), actions.dataDirectory(), world, this::refreshWorlds);
            else if (choice == 2) openFolder(world.directory);
        } else {
            switch (choice) {
                case 0: launchManagedWorld(world, false, chosenProfile); break;
                case 1: manageWorld(world); break;
                case 2: WorldSnapshotManager.showSnapshotsDialog(SwingUtilities.getWindowAncestor(this), actions.dataDirectory(), world, this::refreshWorlds); break;
                case 3: shareManagedWorld(world); break;
                case 4:
                    showPage("Profiles");
                    for (ProfileInfo p : profiles) if (p.id.equals(world.serverProfileId)) { selectProfile(p, true); break; }
                    break;
                case 5: acceptWorldEula(world); break;
                case 6: openFolder(world.directory); break;
                default: break;
            }
        }
    }

    private void shareManagedWorld(WorldInfo world) {
        if (!confirm("Share this world", "Share “" + world.name + "” beyond this PC?\nThis may open a router port using UPnP and expose the server to the internet.\nOnly share the join address with people you trust.")) return;
        if (!world.running) { launchManagedWorld(world, true); return; }
        run("Preparing world sharing", () -> actions.shareWorld(world.id), address -> { showShare(address); refreshWorlds(); });
    }

    private void acceptWorldEula(WorldInfo world) {
        JCheckBox accept = new JCheckBox("I accept the Minecraft EULA");
        if (!form("Minecraft EULA", fields("Read the terms", button("Open Minecraft EULA", this::openEula), "Your agreement", accept)) || !accept.isSelected()) return;
        run("Saving EULA acceptance", () -> { actions.setWorldEulaAccepted(world.id, true); return null; }, ignored -> {});
    }

    static String worldMetadata(WorldInfo world) {
        if (!world.metadataAvailable) return "Additional save metadata unavailable";
        String played = world.lastPlayed <= 0 ? "Unknown" : DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(world.lastPlayed));
        String size = world.sizeBytes < 0 ? "Unknown" : (world.sizeComplete ? "" : "At least ") + readableSize(world.sizeBytes, !world.sizeComplete);
        return "Last played: " + played + "  ·  Size: " + size + "\n"
                + (world.modded ? "Modded" : "Vanilla") + "  ·  Cheats: " + (world.cheats ? "On" : "Off")
                + "  ·  Hardcore: " + (world.hardcore ? "On" : "Off") + "  ·  Datapacks: " + world.dataPacks.size();
    }

    static String readableSize(long bytes) { return readableSize(bytes, false); }

    private static String readableSize(long bytes, boolean lowerBound) {
        if (bytes < 1024) return bytes + " B";
        double value = bytes;
        String[] units = {"B", "KiB", "MiB", "GiB", "TiB"};
        int unit = 0;
        while (value >= 1024 && unit < units.length - 1) { value /= 1024; unit++; }
        return String.format(Locale.ROOT, "%.1f %s", lowerBound ? Math.floor(value * 10) / 10 : value, units[unit]);
    }

    private static boolean knownWorldVersion(WorldInfo world) {
        return world.gameVersion != null && !world.gameVersion.trim().isEmpty();
    }

    private void launchManagedWorld(WorldInfo world, boolean share) {
        launchManagedWorld(world, share, worldProfileUserPicked ? selectedExplicitProfile(worldProfilePicker) : null);
    }

    private void launchManagedWorld(WorldInfo world, boolean share, ProfileInfo explicitProfile) {
        if (world.running) { manageWorld(world); return; }
        requireSignedIn("play " + world.name, () -> launchManagedWorldAuthorized(world, share, explicitProfile));
    }

    private void launchManagedWorldAuthorized(WorldInfo world, boolean share, ProfileInfo explicitProfile) {
        ProfileInfo server = findProfileById(profiles, world.serverProfileId);
        ProfileInfo prior = findProfileById(profiles, world.clientProfileId);
        String requiredVersion = server == null ? world.gameVersion : server.gameVersion;
        List<ProfileInfo> compatible = new ArrayList<>();
        for (ProfileInfo p : readyClientProfiles()) {
            if (requiredVersion != null && !requiredVersion.isEmpty() && !requiredVersion.equals(p.gameVersion)) continue;
            if (server != null && "MODS_SERVER".equals(server.type) && !"VANILLA".equals(server.loader) && !server.loader.equals(p.loader)) continue;
            compatible.add(p);
        }
        if (explicitProfile != null) {
            if (!ready(explicitProfile)) return;
            if (requiredVersion != null && !requiredVersion.isEmpty() && !requiredVersion.equals(explicitProfile.gameVersion)) {
                adaptProfileAndRun(explicitProfile, requiredVersion, world.name, adapted -> startManagedWorldWithProfile(world, share, adapted));
                return;
            }
            startManagedWorldWithProfile(world, share, explicitProfile);
            return;
        }
        if (compatible.isEmpty()) {
            List<ProfileInfo> allReady = readyClientProfiles();
            if (!allReady.isEmpty() && requiredVersion != null && !requiredVersion.isEmpty()) {
                adaptProfileAndRun(preferredBase(allReady), requiredVersion, world.name, adapted -> startManagedWorldWithProfile(world, share, adapted));
                return;
            }
            information("No compatible profile", "No ready client profile matches " + world.name + ".");
            return;
        }
        run("Resolving profile for " + world.name, () -> actions.preferredProfile("world:" + world.id), rememberedId -> {
            ProfileInfo chosen = findProfileById(compatible, rememberedId);
            if (chosen == null && prior != null) chosen = findProfileById(compatible, prior.id);
            if (chosen == null && loadedSettings != null) chosen = findProfileById(compatible, loadedSettings.defaultProfile);
            if (chosen == null) chosen = compatible.get(0);
            startManagedWorldWithProfile(world, share, chosen);
        });
    }

    private void startManagedWorldWithProfile(WorldInfo world, boolean share, ProfileInfo chosen) {
        runWithModConflictCheck(chosen, () -> run("Starting " + world.name + " with " + chosen.name, () -> {
            actions.launchWorld(world.id, share, chosen.id);
            return share ? actions.shareWorld(world.id) : "";
        }, result -> {
            if (share) showShare(result);
            refreshWorlds();
            refreshProfiles();
            if (managedWorldPanel != null) managedWorldPanel.refresh();
        }));
    }

    private void launchLocalWorld(WorldInfo world) {
        launchLocalWorld(world, worldProfileUserPicked ? selectedExplicitProfile(worldProfilePicker) : null);
    }

    private void launchLocalWorld(WorldInfo world, ProfileInfo explicitProfile) {
        requireSignedIn("launch " + world.name, () -> launchLocalWorldAuthorized(world, explicitProfile));
    }

    private void launchLocalWorldAuthorized(WorldInfo world, ProfileInfo explicitProfile) {
        String version = world.gameVersion;
        if (!knownWorldVersion(world)) {
            JTextField choice = new JTextField(explicitProfile != null ? explicitProfile.gameVersion : "");
            JTextArea explanation = textArea(3);
            explanation.setText("This save has no recorded Minecraft version. Enter the version you last used for it. Opening a save in the wrong version can upgrade or damage it.");
            JPanel prompt = new JPanel(new BorderLayout(0, 10));
            prompt.add(explanation, BorderLayout.NORTH);
            prompt.add(fields("Minecraft version", choice), BorderLayout.CENTER);
            if (!form("Choose this save's existing version", prompt) || !required(choice)) return;
            version = choice.getText().trim();
        }
        final String selectedVersion = version;

        if (explicitProfile != null) {
            if (!ready(explicitProfile)) return;
            if (!selectedVersion.equals(explicitProfile.gameVersion)) {
                adaptProfileAndRun(explicitProfile, selectedVersion, world.name, adapted -> startLocalWorldWithProfile(world, selectedVersion, adapted));
                return;
            }
            startLocalWorldWithProfile(world, selectedVersion, explicitProfile);
            return;
        }

        // Zero-popup smart resolution: remembered -> default -> version-matched ready profile (ensuring default if none exists)
        run("Preparing " + world.name, () -> {
            List<ProfileInfo> existing = actions.profiles();
            boolean hasMatch = false;
            for (ProfileInfo p : existing) if ("MODS".equalsIgnoreCase(p.type) && p.launchable && !p.template && selectedVersion.equals(p.gameVersion)) { hasMatch = true; break; }
            if (!hasMatch) {
                actions.ensureDefaultProfiles(selectedVersion);
                existing = actions.profiles();
            }
            return existing;
        }, result -> {
            profiles = result; showProfiles(); refreshDefaultProfiles();
            List<ProfileInfo> compatible = new ArrayList<>();
            for (ProfileInfo p : readyClientProfiles()) if (selectedVersion.equals(p.gameVersion)) compatible.add(p);
            if (compatible.isEmpty()) {
                information("No compatible profile", "Could not prepare a ready Minecraft " + selectedVersion + " client profile.");
                return;
            }
            run("Resolving profile for " + world.name, () -> actions.preferredProfile("world:" + world.id), rememberedId -> {
                ProfileInfo chosen = findProfileById(compatible, rememberedId);
                if (chosen == null && loadedSettings != null) chosen = findProfileById(compatible, loadedSettings.defaultProfile);
                if (chosen == null && !world.modded) {
                    for (ProfileInfo p : compatible) if ("VANILLA".equalsIgnoreCase(p.loader)) { chosen = p; break; }
                }
                if (chosen == null) chosen = compatible.get(0);
                startLocalWorldWithProfile(world, selectedVersion, chosen);
            });
        });
    }

    private void startLocalWorldWithProfile(WorldInfo world, String version, ProfileInfo chosen) {
        runWithModConflictCheck(chosen, () -> run("Launching " + world.name + " (" + chosen.name + ")",
                () -> actions.launchLocalWorld(world.id, version, chosen.id),
                text -> { status.setText(text); status.setToolTipText(text); }));
    }

    private String profileName(String id) {
        for (ProfileInfo profile : profiles) if (profile.id.equals(id)) return profile.name;
        return id;
    }

    private void showShare(String text) {
        JTextArea area = textArea(6);
        area.setText(text);
        JPanel panel = new JPanel(new BorderLayout(0, 8));
        panel.add(new JScrollPane(area));
        panel.add(button("Copy details", () -> Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null)), BorderLayout.SOUTH);
        JOptionPane.showMessageDialog(this, panel, "World sharing", JOptionPane.INFORMATION_MESSAGE);
    }

    // =========================================================================
    // PROFILES — Clear role mental model + Icon Grid & Table List + Compact Inspector
    // =========================================================================

    private JPanel profilesPage() {
        profileTable.setName("profile-table");
        profileDetails.setName("profile-details");
        JPanel page = page("Profiles", "Isolated modpacks and pluginpacks, reusable across worlds and servers.");

        // Single ultra-compact toolbar
        profileSearch.setName("profile-search");
        DashboardTheme.compact(profileSearch);
        profileSearch.setPreferredSize(new Dimension(125, 24));
        profileSearch.putClientProperty("JTextField.placeholderText", "Search profiles…");
        addDocumentListener(profileSearch, this::showProfiles);

        typeFilter.setName("profile-filter");
        DashboardTheme.compact(typeFilter);
        typeFilter.setToolTipText("Filter profiles by role or status");
        typeFilter.addActionListener(e -> { saveStrPref("profiles.filter", String.valueOf(typeFilter.getSelectedItem())); showProfiles(); });

        JPanel viewToggle = createViewModeSwitch(profileGridMode, profileViewMode, "profile-view-mode", list -> {
            profileViewCards.show(profileViewHost, list ? "table" : "grid");
            saveBoolPref("profiles.list", list);
        });

        JButton guideToggle = microIconButton("How profiles work", "help", () -> {
            if (profileGuideBanner != null) {
                boolean next = !profileGuideBanner.isVisible();
                profileGuideBanner.setVisible(next);
                saveBoolPref("profiles.guide.hidden", !next);
                page.revalidate();
            }
        });

        JPanel topStrip = DashboardTheme.chromeBar(new BorderLayout(6, 0));
        topStrip.setName("profile-top-strip");
        JPanel leftTools = DashboardTheme.transparent(new WrapLayout(FlowLayout.LEFT, 4, 0));
        leftTools.add(profileSearch);
        leftTools.add(typeFilter);
        leftTools.add(primaryCompactButton("Create", "profile", this::createProfile));
        JButton[] importRef = new JButton[1];
        importRef[0] = compactActionButton("Import…", "import", () -> showProfileImportMenu(importRef[0]));
        importRef[0].setName("profiles-import");
        importRef[0].setToolTipText("Import a profile from an AutoPlug Share ID, Official .minecraft, Prism, MultiMC, Modrinth App, CurseForge .zip, or .mrpack");
        leftTools.add(importRef[0]);
        leftTools.add(compactActionButton("Clone / migrate", "clone", () -> cloneProfile(selectedProfile(), null)));
        leftTools.add(compactActionButton("Check", "check", () -> checkOrUpdate(false)));
        leftTools.add(compactActionButton("Update", "update", () -> checkOrUpdate(true)));
        topStrip.add(leftTools, BorderLayout.CENTER);

        JPanel rightTools = DashboardTheme.transparent(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        rightTools.add(viewToggle);
        rightTools.add(microIconButton("Refresh", "refresh", this::refreshProfiles));
        rightTools.add(guideToggle);
        topStrip.add(rightTools, BorderLayout.EAST);

        // Collapsible 1-line visual mental model banner with clickable quick-filter badges
        profileGuideBanner = DashboardTheme.chromeBar(new BorderLayout(6, 0));
        profileGuideBanner.setName("profile-guide-banner");
        JPanel guidePills = DashboardTheme.transparent(new WrapLayout(FlowLayout.LEFT, 5, 0));
        guidePills.add(clickableGuideBadge("Client", new Color(16, 185, 129, 36), DashboardTheme.onlineColor(), "Client (MODS)"));
        guidePills.add(mutedMicroLabel("joins servers & singleplayer  ·"));
        guidePills.add(clickableGuideBadge("Server", new Color(37, 99, 235, 36), DashboardTheme.accent(), "Server (PLUGINS)"));
        guidePills.add(mutedMicroLabel("+ Client powers online worlds  ·"));
        guidePills.add(clickableGuideBadge("Blueprint", new Color(124, 58, 237, 36), DashboardTheme.blueprintColor(), "Blueprints"));
        guidePills.add(mutedMicroLabel("clone for new MC versions"));
        profileGuideBanner.add(guidePills, BorderLayout.CENTER);
        JButton hideGuide = microIconButton("Hide guide", "close", () -> {
            profileGuideBanner.setVisible(false);
            saveBoolPref("profiles.guide.hidden", true);
            page.revalidate();
        });
        profileGuideBanner.add(hideGuide, BorderLayout.EAST);

        JPanel northStack = DashboardTheme.transparent(new BorderLayout(0, 4));
        northStack.add(topStrip, BorderLayout.NORTH);
        northStack.add(profileGuideBanner, BorderLayout.SOUTH);
        page.add(northStack, BorderLayout.NORTH);

        // Center: unified Icon Grid (default) + Table List (1-click toggle)
        JPanel gridWrap = DashboardTheme.transparent(new BorderLayout(0, 4));
        profileCards.setName("profile-cards");
        profileCards.setBorder(new EmptyBorder(4, 2, 4, 2));
        profileClearFilter = compactActionButton("Clear filters", "close", () -> {
            profileSearch.setText("");
            typeFilter.setSelectedIndex(0);
        });
        profileEmptyBox = emptyStateBox(profileEmpty, profileClearFilter);
        gridWrap.add(profileEmptyBox, BorderLayout.NORTH);
        gridWrap.add(DashboardTheme.scroll(profileCards), BorderLayout.CENTER);

        JPanel tableWrap = DashboardTheme.surface(new BorderLayout(), 4);
        tableWrap.add(tableScroll(profileTable), BorderLayout.CENTER);

        profileViewHost.setOpaque(false);
        profileViewHost.add(gridWrap, "grid");
        profileViewHost.add(tableWrap, "table");
        page.add(profileViewHost, BorderLayout.CENTER);

        // Compact seamless inline Profile Workspace (Overview | Packs | Browse & Mix | Screenshots | Overrides)
        profilePackPanel = new PackContentPanel(false, this::updateProfileMixSummary);
        profileScreenshots = new ScreenshotGalleryPanel();
        profileInspector = DashboardTheme.surface(new BorderLayout(0, 6), 8);
        profileInspector.setName("profile-inspector");

        JPanel inspectorHeader = DashboardTheme.transparent(new BorderLayout(8, 0));
        ButtonGroup inspGroup = new ButtonGroup();
        inspectorTabOverview = new JToggleButton("Overview", DashboardTheme.icon("profile", 12));
        inspectorTabPacks = new JToggleButton("Packs (0)", DashboardTheme.icon("import", 12));
        inspectorTabBrowse = new JToggleButton("Browse & Mix", DashboardTheme.icon("ping", 12));
        inspectorTabScreenshots = new JToggleButton("Screenshots", DashboardTheme.icon("palette", 12));
        inspectorTabOverrides = new JToggleButton("Overrides", DashboardTheme.icon("settings", 12));
        inspectorTabOverview.setName("profile-tab-overview");
        inspectorTabPacks.setName("profile-tab-packs");
        inspectorTabBrowse.setName("profile-tab-browse");
        inspectorTabScreenshots.setName("profile-tab-screenshots");
        inspectorTabOverrides.setName("profile-tab-overrides");
        for (JToggleButton t : new JToggleButton[]{inspectorTabOverview, inspectorTabPacks, inspectorTabBrowse, inspectorTabScreenshots, inspectorTabOverrides}) {
            DashboardTheme.segment(t);
            inspGroup.add(t);
        }
        inspectorTabOverview.setSelected(true);
        inspectorTabOverview.addActionListener(e -> showProfileInspectorTab("overview"));
        inspectorTabPacks.addActionListener(e -> showProfileInspectorTab("packs"));
        inspectorTabBrowse.addActionListener(e -> showProfileInspectorTab("browse"));
        inspectorTabScreenshots.addActionListener(e -> showProfileInspectorTab("screenshots"));
        inspectorTabOverrides.addActionListener(e -> showProfileInspectorTab("overrides"));

        JPanel inspTabs = DashboardTheme.transparent(new FlowLayout(FlowLayout.LEFT, 3, 0));
        inspTabs.add(inspectorTabOverview);
        inspTabs.add(inspectorTabPacks);
        inspTabs.add(inspectorTabBrowse);
        inspTabs.add(inspectorTabScreenshots);
        inspTabs.add(inspectorTabOverrides);
        inspectorHeader.add(inspTabs, BorderLayout.WEST);

        profileMixBadge.setName("profile-mix-badge");
        profileMixBadge.setVisible(false);
        inspectorHeader.add(profileMixBadge, BorderLayout.EAST);
        profileInspector.add(inspectorHeader, BorderLayout.NORTH);

        JPanel overviewTab = DashboardTheme.transparent(new BorderLayout(10, 4));
        profileDetails.setFont(profileDetails.getFont().deriveFont(11f));
        JScrollPane detailsScroll = DashboardTheme.scroll(profileDetails);
        detailsScroll.setPreferredSize(new Dimension(420, 102));
        overviewTab.add(detailsScroll, BorderLayout.CENTER);

        JPanel inspectorActions = DashboardTheme.transparent(new BorderLayout(0, 4));
        JPanel mainActions = DashboardTheme.transparent(new WrapLayout(FlowLayout.RIGHT, 4, 0));
        profileLaunchBtn = primaryCompactButton("Launch client", "launch", this::launchSelectedProfile);
        mainActions.add(profileLaunchBtn);
        mainActions.add(compactActionButton("Add JAR", "add jar", this::addArtifact));
        mainActions.add(compactActionButton("Toggle template", "template", () -> {
            ProfileInfo profile = selectedProfile(); if (profile == null) return;
            run("Saving template", () -> { actions.setTemplate(profile.id, !profile.template); return null; }, ignored -> refreshProfiles());
        }));
        mainActions.add(microIconButton("Copy shareable JSON", "copy", () -> {
            ProfileInfo profile = selectedProfile(); if (profile == null) return;
            run("Exporting shareable profile JSON", () -> actions.exportSharedProfileJson(profile.id), json -> {
                Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(json), null);
                status.setText("Copied safe shareable JSON for '" + profile.name + "' to clipboard.");
            });
        }));
        mainActions.add(microIconButton("Open folder", "folder", () -> {
            ProfileInfo profile = selectedProfile(); if (profile != null) openFolder(profile.directory);
        }));
        mainActions.add(microIconButton("Delete", "delete", this::deleteSelectedProfile));

        JPanel linksRow = DashboardTheme.transparent(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        linksRow.add(mutedMicroLabel("Get mods:"));
        linksRow.add(compactLinkButton("Modrinth", () -> openLink("https://modrinth.com/mods")));
        linksRow.add(compactLinkButton("CurseForge", () -> openLink("https://www.curseforge.com/minecraft")));
        linksRow.add(compactLinkButton("AutoPlug mods", () -> openLink("https://autoplug.one/installer/mods")));
        linksRow.add(compactLinkButton("Profiles", () -> openLink("https://autoplug.one/profiles")));

        inspectorActions.add(mainActions, BorderLayout.NORTH);
        inspectorActions.add(linksRow, BorderLayout.SOUTH);
        overviewTab.add(inspectorActions, BorderLayout.EAST);

        profileInspectorBody.setOpaque(false);
        profileInspectorBody.add(overviewTab, "overview");
        profileInspectorBody.add(profilePackPanel.installedView(), "packs");
        profileInspectorBody.add(profilePackPanel.browseView(), "browse");
        profileInspectorBody.add(profileScreenshots.view(), "screenshots");
        profileInspectorBody.add(buildProfileOverridesTab(), "overrides");
        profileInspectorBody.setPreferredSize(new Dimension(600, 106));
        profileInspector.add(profileInspectorBody, BorderLayout.CENTER);
        page.add(profileInspector, BorderLayout.SOUTH);

        profileTable.getSelectionModel().addListSelectionListener(e -> {
            if (e.getValueIsAdjusting()) return;
            int row = profileTable.getSelectedRow();
            if (row >= 0 && row < visibleProfiles.size()) {
                ProfileInfo profile = visibleProfiles.get(profileTable.convertRowIndexToModel(row));
                selectProfile(profile, false);
            }
        });
        return page;
    }

    private void launchSelectedProfile() {
        ProfileInfo profile = selectedProfile();
        if (profile == null) return;
        if (profile.running) {
            run("Stopping " + profile.name, () -> { actions.stopProfile(profile.id); return null; }, ignored -> refreshProfiles());
            return;
        }
        if (!ready(profile)) return;
        if (!"MODS".equalsIgnoreCase(profile.type)) {
            information("Client profiles", "Only Client (MODS) profiles launch the Minecraft client.\nServer profiles run your Online Worlds in the Worlds tab.");
            return;
        }
        requireSignedIn("launch " + profile.name, () ->
                runWithModConflictCheck(profile, () ->
                        run("Launching " + profile.name, () -> { actions.launchProfile(profile.id, null, 25565); return null; }, ignored -> refreshProfiles())));
    }

    private void runWithModConflictCheck(ProfileInfo profile, Runnable proceedLaunch) {
        if (profile == null || profile.directory == null || profile.directory.isEmpty()) {
            proceedLaunch.run();
            return;
        }
        java.nio.file.Path dir = java.nio.file.Paths.get(profile.directory);
        run("Checking mod compatibility", () -> ModConflictChecker.inspectProfile(dir, profile.loader), issues -> {
            if (issues == null || issues.isEmpty()) {
                proceedLaunch.run();
                return;
            }
            StringBuilder sb = new StringBuilder();
            List<java.nio.file.Path> disableCandidates = new ArrayList<>();
            for (ModConflictChecker.ConflictIssue issue : issues) {
                sb.append(issue.severity == ModConflictChecker.Severity.ERROR ? "✖ " : "⚠ ")
                        .append(issue.title).append('\n')
                        .append("   ").append(issue.detail).append("\n\n");
                if (issue.offendingFile != null && !disableCandidates.contains(issue.offendingFile)) {
                    disableCandidates.add(issue.offendingFile);
                }
            }
            JTextArea area = textArea(10);
            area.setText(sb.toString().trim());
            area.setCaretPosition(0);
            JScrollPane sp = new JScrollPane(area);
            sp.setPreferredSize(new Dimension(540, 220));
            Object[] opts = disableCandidates.isEmpty()
                    ? new Object[]{"Launch anyway", "Cancel"}
                    : new Object[]{"Disable conflicting JARs & Launch", "Launch anyway", "Cancel"};
            int choice = JOptionPane.showOptionDialog(this, sp,
                    "Pre-launch mod check (" + issues.size() + " issue" + (issues.size() == 1 ? "" : "s") + ")",
                    JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null, opts, opts[0]);
            if (choice < 0 || choice == opts.length - 1) return;
            if (!disableCandidates.isEmpty() && choice == 0) {
                run("Disabling conflicting JARs", () -> {
                    for (java.nio.file.Path jar : disableCandidates) {
                        if (java.nio.file.Files.isRegularFile(jar)) PackContentPanel.toggleDisabled(jar);
                    }
                    return null;
                }, ignored -> {
                    if (profilePackPanel != null) profilePackPanel.refreshInstalled();
                    proceedLaunch.run();
                });
            } else {
                proceedLaunch.run();
            }
        });
    }

    private JPanel buildProfileOverridesTab() {
        JPanel root = DashboardTheme.transparent(new BorderLayout(0, 6));
        root.setName("profile-overrides-panel");

        ovRamSpinner.setName("profile-override-ram");
        ovJvmArgs.setName("profile-override-jvm");
        ovWinW.setName("profile-override-width");
        ovWinH.setName("profile-override-height");
        ovJavaPath.setName("profile-override-java");
        ovPreCmd.setName("profile-override-pre");
        ovPostCmd.setName("profile-override-post");

        ovRamSpinner.setEditor(new JSpinner.NumberEditor(ovRamSpinner, "#"));
        ovWinW.setEditor(new JSpinner.NumberEditor(ovWinW, "#"));
        ovWinH.setEditor(new JSpinner.NumberEditor(ovWinH, "#"));
        for (JComponent c : new JComponent[]{ovRamSpinner, ovJvmArgs, ovWinW, ovWinH, ovJavaPath, ovPreCmd, ovPostCmd}) {
            DashboardTheme.compact(c);
        }
        ovJvmArgs.putClientProperty("JTextField.placeholderText", "Blank = inherit global JVM args");
        ovJavaPath.putClientProperty("JTextField.placeholderText", "Blank = auto-resolved Java");
        ovPreCmd.putClientProperty("JTextField.placeholderText", "Optional shell command before Minecraft starts");
        ovPostCmd.putClientProperty("JTextField.placeholderText", "Optional shell command after Minecraft exits");

        JPanel grid = DashboardTheme.transparent(new GridLayout(1, 2, 12, 0));
        JPanel leftCol = DashboardTheme.transparent(new GridBagLayout());
        JPanel rightCol = DashboardTheme.transparent(new GridBagLayout());

        JPanel resRow = DashboardTheme.transparent(new FlowLayout(FlowLayout.LEFT, 4, 0));
        resRow.add(ovWinW);
        resRow.add(new JLabel("×"));
        resRow.add(ovWinH);
        resRow.add(mutedMicroLabel("(0 = global)"));

        JPanel ramRow = DashboardTheme.transparent(new FlowLayout(FlowLayout.LEFT, 4, 0));
        ramRow.add(ovRamSpinner);
        ramRow.add(mutedMicroLabel("MB (0 = global)"));

        JPanel javaRow = DashboardTheme.transparent(new BorderLayout(4, 0));
        javaRow.add(ovJavaPath, BorderLayout.CENTER);
        javaRow.add(microIconButton("Browse Java executable", "folder", () -> {
            JFileChooser ch = new JFileChooser();
            ch.setDialogTitle("Select Java executable");
            if (ch.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
                ovJavaPath.setText(ch.getSelectedFile().getAbsolutePath());
            }
        }), BorderLayout.EAST);

        addCompactFormRow(leftCol, 0, "RAM override:", ramRow);
        addCompactFormRow(leftCol, 1, "JVM args:", ovJvmArgs);
        addCompactFormRow(leftCol, 2, "Window size:", resRow);

        addCompactFormRow(rightCol, 0, "Java path:", javaRow);
        addCompactFormRow(rightCol, 1, "Pre-launch:", ovPreCmd);
        addCompactFormRow(rightCol, 2, "Post-exit:", ovPostCmd);

        grid.add(leftCol);
        grid.add(rightCol);
        root.add(DashboardTheme.scroll(grid), BorderLayout.CENTER);

        JPanel bar = DashboardTheme.transparent(new BorderLayout(6, 0));
        bar.add(mutedMicroLabel("Leave fields blank or 0 to inherit global Settings."), BorderLayout.WEST);
        JPanel btns = DashboardTheme.transparent(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        JButton resetBtn = compactActionButton("Reset to global", "refresh", () -> {
            ovRamSpinner.setValue(0);
            ovJvmArgs.setText("");
            ovWinW.setValue(0);
            ovWinH.setValue(0);
            ovJavaPath.setText("");
            ovPreCmd.setText("");
            ovPostCmd.setText("");
        });
        JButton saveBtn = primaryCompactButton("Save overrides", "save", this::saveSelectedProfileOverrides);
        saveBtn.setName("profile-override-save");
        btns.add(resetBtn);
        btns.add(saveBtn);
        bar.add(btns, BorderLayout.EAST);
        root.add(bar, BorderLayout.SOUTH);
        return root;
    }

    private static void addCompactFormRow(JPanel panel, int row, String label, JComponent field) {
        GridBagConstraints lc = new GridBagConstraints();
        lc.gridx = 0; lc.gridy = row; lc.anchor = GridBagConstraints.WEST; lc.insets = new Insets(2, 0, 2, 8);
        JLabel l = new JLabel(label);
        l.setFont(l.getFont().deriveFont(Font.BOLD, 11f));
        panel.add(l, lc);
        GridBagConstraints fc = new GridBagConstraints();
        fc.gridx = 1; fc.gridy = row; fc.weightx = 1; fc.fill = GridBagConstraints.HORIZONTAL; fc.insets = new Insets(2, 0, 2, 0);
        panel.add(field, fc);
    }

    private void populateOverridesForm(ProfileInfo profile) {
        LauncherActions.ProfileOverrides o = profile == null || profile.overrides == null
                ? new LauncherActions.ProfileOverrides() : profile.overrides;
        ovRamSpinner.setValue(Math.max(0, Math.min(65536, o.maxMemoryMb)));
        ovJvmArgs.setText(o.jvmArgs == null ? "" : o.jvmArgs);
        ovWinW.setValue(Math.max(0, Math.min(7680, o.windowWidth)));
        ovWinH.setValue(Math.max(0, Math.min(4320, o.windowHeight)));
        ovJavaPath.setText(o.javaPath == null ? "" : o.javaPath);
        ovPreCmd.setText(o.preLaunchCommand == null ? "" : o.preLaunchCommand);
        ovPostCmd.setText(o.postExitCommand == null ? "" : o.postExitCommand);
    }

    private void saveSelectedProfileOverrides() {
        ProfileInfo profile = selectedProfile();
        if (profile == null) return;
        LauncherActions.ProfileOverrides overrides = new LauncherActions.ProfileOverrides(
                (Integer) ovRamSpinner.getValue(),
                ovJvmArgs.getText(),
                (Integer) ovWinW.getValue(),
                (Integer) ovWinH.getValue(),
                ovJavaPath.getText(),
                ovPreCmd.getText(),
                ovPostCmd.getText());
        run("Saving profile overrides", () -> { actions.saveProfileOverrides(profile.id, overrides); return null; }, ignored -> {
            status.setText("Saved overrides for " + profile.name + ".");
            refreshProfiles();
        });
    }

    private void showProfileImportMenu(Component anchor) {
        JPopupMenu menu = new JPopupMenu();
        menu.add(menuItem("From AutoPlug Share ID / URL…", "import", this::importFromAutoPlugShareId));
        menu.addSeparator();
        menu.add(menuItem("From another launcher (Official, Prism, MultiMC, Modrinth)…", "import", this::importFromOtherLauncher));
        menu.add(menuItem("From CurseForge modpack (.zip)…", "import", this::importCurseForgeModpack));
        menu.add(menuItem("From Modrinth modpack (.mrpack)…", "import", this::importMrpackAsProfile));
        if (anchor != null && anchor.isShowing()) menu.show(anchor, 0, anchor.getHeight());
        else importFromOtherLauncher();
    }

    private void importFromAutoPlugShareId() {
        JTextField idField = new JTextField();
        idField.putClientProperty("JTextField.placeholderText", "AP-PRF-XXXXXX or https://autoplug.one/profiles/AP-PRF-XXXXXX");
        JTextArea hint = textArea(2);
        hint.setText("Paste an AutoPlug Share ID or URL. AutoPlug will fetch the manifest and show you every mod/plugin ID for confirmation before downloading anything.");
        DashboardTheme.tint(hint, false);
        JPanel askPanel = DashboardTheme.transparent(new BorderLayout(0, 8));
        askPanel.add(hint, BorderLayout.NORTH);
        askPanel.add(fields("Share ID or URL", idField), BorderLayout.CENTER);
        if (!form("Import AutoPlug Shared Profile", askPanel) || !required(idField)) return;
        final String shareId = idField.getText().trim();

        run("Fetching shared profile manifest", () -> actions.fetchSharedProfilePreview(shareId), manifest -> {
            StringBuilder preview = new StringBuilder();
            preview.append("Name: ").append(manifest.name).append(" (").append(manifest.id)
                    .append(" · rev ").append(manifest.revision).append(")\n");
            preview.append("Type: ").append(manifest.type)
                    .append("  |  MC ").append(manifest.gameVersion)
                    .append("  |  Loader: ").append(manifest.loader);
            if (manifest.loaderVersion != null && !manifest.loaderVersion.isEmpty()) {
                preview.append(" ").append(manifest.loaderVersion);
            }
            preview.append("\n");
            if (manifest.maxMemoryMb > 0) {
                preview.append("Recommended RAM: ").append(manifest.maxMemoryMb).append(" MB\n");
            }
            if (manifest.serverAddress != null && !manifest.serverAddress.isEmpty()) {
                preview.append("Server Address: ").append(manifest.serverAddress).append("\n");
            }
            if (manifest.description != null && !manifest.description.isEmpty()) {
                preview.append("\n").append(manifest.description).append("\n");
            }
            preview.append("\nEntries (").append(manifest.entries.size()).append("):\n");
            if (manifest.entries.isEmpty()) {
                preview.append("  (none)\n");
            } else {
                for (com.osiris.autoplug.client.profiles.SharedProfileClientService.RemoteEntry e : manifest.entries) {
                    preview.append("  • [").append(e.kind).append("] ").append(e.name)
                            .append(" (").append(e.source).append(":").append(e.externalId).append(")")
                            .append(e.optional ? " [optional]" : "").append("\n");
                }
            }
            if (!manifest.pluginPackIds.isEmpty()) {
                preview.append("\nLinked Plugin Packs: ").append(String.join(", ", manifest.pluginPackIds)).append("\n");
            }

            JTextArea previewArea = textArea(12);
            previewArea.setText(preview.toString());
            previewArea.setCaretPosition(0);
            JScrollPane scroll = new JScrollPane(previewArea);
            scroll.setPreferredSize(new Dimension(480, 220));

            JCheckBox optInSync = new JCheckBox("Enable revision update checks (opt-in; never modifies files automatically)", false);
            optInSync.setOpaque(false);

            JPanel confirmPanel = DashboardTheme.transparent(new BorderLayout(0, 8));
            confirmPanel.add(scroll, BorderLayout.CENTER);
            confirmPanel.add(optInSync, BorderLayout.SOUTH);

            if (!form("Confirm Shared Profile Import", confirmPanel)) return;
            final boolean syncFlag = optInSync.isSelected();
            run("Importing shared profile '" + manifest.name + "'",
                    () -> actions.importSharedProfile(shareId, syncFlag),
                    created -> {
                        status.setText("Imported shared profile '" + created.name + "' (" + manifest.id + ").");
                        refreshProfiles();
                    });
        });
    }

    private void openPluginPackBrowserDialog() {
        JTextField queryField = new JTextField();
        queryField.putClientProperty("JTextField.placeholderText", "Search term (e.g. survival) or Pack ID (e.g. ab12cd34)");
        JTextArea hint = textArea(2);
        hint.setText("Search curated AutoPlug Plugin Packs from autoplug.one or enter a Pack ID directly to preview and install its plugins.");
        DashboardTheme.tint(hint, false);
        JPanel askPanel = DashboardTheme.transparent(new BorderLayout(0, 8));
        askPanel.add(hint, BorderLayout.NORTH);
        askPanel.add(fields("Search or Pack ID", queryField), BorderLayout.CENTER);
        if (!form("Browse / Install AutoPlug Plugin Packs", askPanel)) return;
        final String q = queryField.getText() == null ? "" : queryField.getText().trim();

        run("Searching AutoPlug Plugin Packs",
                () -> com.osiris.autoplug.client.console.PluginPackInstaller.searchPacks(q, com.osiris.autoplug.client.utils.GD.OFFICIAL_WEBSITE),
                packs -> {
                    if (packs.isEmpty() && !q.isEmpty()) {
                        // Treat as direct pack ID or URL fallback
                        run("Installing plugin pack '" + q + "'", () -> {
                            com.osiris.autoplug.client.console.PluginPackInstaller.InstallSummary sum =
                                    com.osiris.autoplug.client.console.PluginPackInstaller.installPack(q,
                                            cmd -> com.osiris.autoplug.client.console.Commands.execute(cmd));
                            return sum;
                        }, sum -> status.setText("Plugin Pack '" + sum.manifest.name + "': " + sum.succeeded + " installed, " + sum.failed + " failed."));
                        return;
                    }
                    if (packs.isEmpty()) {
                        status.setText("No public plugin packs matched '" + q + "'.");
                        return;
                    }
                    JComboBox<Object> packCombo = new JComboBox<>();
                    for (com.osiris.autoplug.client.console.PluginPackInstaller.PackManifest pm : packs) {
                        packCombo.addItem(pm.name + " (" + pm.id + ") — " + pm.plugins.size() + " plugins");
                    }
                    JTextArea detailsArea = textArea(10);
                    Runnable updatePreview = () -> {
                        int idx = Math.max(0, packCombo.getSelectedIndex());
                        com.osiris.autoplug.client.console.PluginPackInstaller.PackManifest sel = packs.get(idx);
                        StringBuilder sb = new StringBuilder();
                        sb.append(sel.name).append(" (ID: ").append(sel.id).append(")\n");
                        if (sel.description != null && !sel.description.isEmpty()) sb.append(sel.description).append("\n");
                        sb.append("\nPlugins (").append(sel.plugins.size()).append("):\n");
                        for (com.osiris.autoplug.client.console.PluginPackInstaller.PackEntry e : sel.plugins) {
                            sb.append("  • ").append(e.name).append("\n");
                        }
                        detailsArea.setText(sb.toString());
                        detailsArea.setCaretPosition(0);
                    };
                    packCombo.addActionListener(e -> updatePreview.run());
                    updatePreview.run();

                    JScrollPane sp = new JScrollPane(detailsArea);
                    sp.setPreferredSize(new Dimension(460, 200));
                    JPanel pickPanel = DashboardTheme.transparent(new BorderLayout(0, 8));
                    pickPanel.add(fields("Select Plugin Pack", packCombo), BorderLayout.NORTH);
                    pickPanel.add(sp, BorderLayout.CENTER);
                    if (!form("Confirm Plugin Pack Install", pickPanel)) return;

                    com.osiris.autoplug.client.console.PluginPackInstaller.PackManifest chosen = packs.get(Math.max(0, packCombo.getSelectedIndex()));
                    run("Installing Plugin Pack '" + chosen.name + "'",
                            () -> com.osiris.autoplug.client.console.PluginPackInstaller.installManifest(chosen,
                                    cmd -> com.osiris.autoplug.client.console.Commands.execute(cmd)),
                            sum -> status.setText("Plugin Pack '" + sum.manifest.name + "': " + sum.succeeded + " installed, " + sum.failed + " failed."));
                });
    }

    private void importFromOtherLauncher() {
        run("Scanning other Minecraft launchers", LauncherImporter::discoverExternalInstances, discovered -> {
            JComboBox<Object> combo = new JComboBox<>();
            for (LauncherImporter.ExternalInstance inst : discovered) combo.addItem(inst);
            combo.addItem("Browse custom instance folder…");
            JTextField nameField = new JTextField(discovered.isEmpty() ? "Imported Profile" : discovered.get(0).name);
            combo.addActionListener(e -> {
                if (combo.getSelectedItem() instanceof LauncherImporter.ExternalInstance) {
                    nameField.setText(((LauncherImporter.ExternalInstance) combo.getSelectedItem()).name);
                }
            });
            JTextArea note = textArea(2);
            note.setText(discovered.isEmpty()
                    ? "No Official .minecraft, Prism, MultiMC, or Modrinth App profiles were auto-detected. Choose 'Browse custom instance folder…' to select any folder manually."
                    : "Found " + discovered.size() + " instance" + (discovered.size() == 1 ? "" : "s") + ". AutoPlug will copy mods, resource packs, shaders, and configs into a clean isolated profile.");
            DashboardTheme.tint(note, false);
            JPanel panel = DashboardTheme.transparent(new BorderLayout(0, 8));
            panel.add(note, BorderLayout.NORTH);
            panel.add(fields("Source instance", combo, "New profile name", nameField), BorderLayout.CENTER);
            if (!form("Import profile from another launcher", panel) || !required(nameField)) return;

            LauncherImporter.ExternalInstance chosen;
            if (combo.getSelectedItem() instanceof LauncherImporter.ExternalInstance) {
                chosen = (LauncherImporter.ExternalInstance) combo.getSelectedItem();
            } else {
                JFileChooser chooser = new JFileChooser();
                chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
                chooser.setDialogTitle("Select Minecraft / Prism / MultiMC / Modrinth instance folder");
                if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
                chosen = LauncherImporter.inspectCustomDirectory(chooser.getSelectedFile().toPath());
                if (chosen == null) return;
            }
            final LauncherImporter.ExternalInstance src = chosen;
            final String newName = nameField.getText().trim();
            run("Importing " + newName + " from " + src.source.label, () -> {
                ProfileInfo created = actions.createProfile(newName, src.gameVersion, src.loader, "MODS", false);
                LauncherImporter.ImportReport rep = LauncherImporter.importExternalInstance(src, java.nio.file.Paths.get(created.directory));
                return new Object[]{created, rep};
            }, result -> {
                ProfileInfo created = (ProfileInfo) result[0];
                LauncherImporter.ImportReport rep = (LauncherImporter.ImportReport) result[1];
                refreshProfiles();
                selectProfile(created, true);
                information("Imported " + created.name,
                        "Imported from " + src.source.label + ":\n"
                                + "• " + rep.modsCopied + " mod(s)/plugin(s)\n"
                                + "• " + rep.packsCopied + " resource/shader/datapack(s)\n"
                                + "• " + rep.configsCopied + " config/option file(s)");
            });
        });
    }

    private void importCurseForgeModpack() {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Import CurseForge Modpack (.zip)");
        chooser.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("CurseForge Modpack (*.zip)", "zip"));
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        java.nio.file.Path zip = chooser.getSelectedFile().toPath();
        run("Importing CurseForge modpack", () -> {
            LauncherImporter.CurseForgeManifest manifest = LauncherImporter.readCurseForgeManifest(zip);
            ProfileInfo created = actions.createProfile(manifest.name, manifest.gameVersion, manifest.loader, "MODS", false);
            LauncherImporter.ImportReport rep = LauncherImporter.importCurseForgePack(zip, java.nio.file.Paths.get(created.directory));
            return new Object[]{created, manifest, rep};
        }, result -> {
            ProfileInfo created = (ProfileInfo) result[0];
            LauncherImporter.CurseForgeManifest manifest = (LauncherImporter.CurseForgeManifest) result[1];
            LauncherImporter.ImportReport rep = (LauncherImporter.ImportReport) result[2];
            refreshProfiles();
            selectProfile(created, true);
            information("Imported CurseForge modpack: " + manifest.name,
                    "Created " + manifest.loader + " profile for Minecraft " + manifest.gameVersion + ".\n"
                            + "Extracted " + rep.totalCopied() + " override file(s) (" + rep.modsCopied + " mods, " + rep.packsCopied + " packs, " + rep.configsCopied + " configs)."
                            + (rep.externalManifestMods > 0
                            ? "\n\nNote: manifest.json references " + rep.externalManifestMods + " CurseForge mod IDs (saved in .autoplug/curseforge-manifest.json). Add any missing JARs via Discover or drag-and-drop."
                            : ""));
        });
    }

    private void importMrpackAsProfile() {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Import Modrinth Modpack (.mrpack)");
        chooser.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("Modrinth Modpack (*.mrpack)", "mrpack"));
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        java.nio.file.Path mrpack = chooser.getSelectedFile().toPath();
        run("Importing .mrpack modpack", () -> {
            PackContentPanel.MrpackManifest manifest = PackContentPanel.readMrpackManifest(mrpack);
            String name = manifest.name.isEmpty() ? mrpack.getFileName().toString().replaceFirst("(?i)\\.mrpack$", "") : manifest.name;
            ProfileInfo created = actions.createProfile(name, manifest.gameVersion, manifest.loader, "MODS", false);
            int files = PackContentPanel.installMrpack(mrpack, java.nio.file.Paths.get(created.directory), false);
            return new Object[]{created, files};
        }, result -> {
            ProfileInfo created = (ProfileInfo) result[0];
            int files = (Integer) result[1];
            refreshProfiles();
            selectProfile(created, true);
            status.setText("Imported " + created.name + " (" + files + " files).");
        });
    }

    private void deleteSelectedProfile() {
        ProfileInfo profile = selectedProfile(); if (profile == null) return;
        if (!confirm("Delete profile", "Move “" + profile.name + "” and its isolated profile directory to AutoPlug's trash?")) return;
        run("Deleting profile", () -> { actions.deleteProfile(profile.id); return null; }, ignored -> refreshProfiles());
    }

    private void selectProfile(ProfileInfo profile, boolean syncTable) {
        if (profile == null) return;
        selectedProfileId = profile.id;
        for (ProfileTile tile : profileTileViews.values()) tile.selectionChanged();
        if (syncTable) {
            for (int i = 0; i < visibleProfiles.size(); i++) {
                if (visibleProfiles.get(i).id.equals(profile.id)) {
                    int viewRow = profileTable.convertRowIndexToView(i);
                    if (viewRow >= 0 && profileTable.getSelectedRow() != viewRow) {
                        profileTable.setRowSelectionInterval(viewRow, viewRow);
                    }
                    break;
                }
            }
        }
        updateProfileDetails(profile);
    }

    private void showProfileInspectorTab(String tab) {
        profileInspectorCards.show(profileInspectorBody, tab);
        boolean expanded = !"overview".equals(tab);
        profileInspectorBody.setPreferredSize(new Dimension(600, expanded ? 230 : 106));
        if (inspectorTabOverview != null) inspectorTabOverview.setSelected("overview".equals(tab));
        if (inspectorTabPacks != null) inspectorTabPacks.setSelected("packs".equals(tab));
        if (inspectorTabBrowse != null) inspectorTabBrowse.setSelected("browse".equals(tab));
        if (inspectorTabScreenshots != null) inspectorTabScreenshots.setSelected("screenshots".equals(tab));
        if (inspectorTabOverrides != null) inspectorTabOverrides.setSelected("overrides".equals(tab));
        if ("packs".equals(tab) && profilePackPanel != null) profilePackPanel.refreshInstalled();
        if ("screenshots".equals(tab) && profileScreenshots != null) profileScreenshots.reload();
        if ("overrides".equals(tab)) populateOverridesForm(selectedProfile());
        if (profileInspector != null) {
            profileInspector.revalidate();
            if (profileInspector.getParent() != null) profileInspector.getParent().revalidate();
        }
    }

    private void updateProfileMixSummary() {
        if (profilePackPanel == null) return;
        int count = profilePackPanel.installedCount();
        if (inspectorTabPacks != null) inspectorTabPacks.setText("Packs (" + count + ")");
        String mix = profilePackPanel.mixSummary();
        profileMixBadge.setText(mix);
        profileMixBadge.setVisible(!mix.isEmpty());
    }

    private void updateProfileDetails(ProfileInfo profile) {
        updateProfileActionState(profile);
        populateOverridesForm(profile);
        if (profilePackPanel != null && profile.directory != null && !profile.directory.isEmpty()) {
            boolean isServer = !"MODS".equalsIgnoreCase(profile.type);
            profilePackPanel.setTarget(java.nio.file.Paths.get(profile.directory), profile.name, profile.gameVersion, profile.loader, isServer, profiles);
        }
        if (profileScreenshots != null && profile.directory != null && !profile.directory.isEmpty()) {
            profileScreenshots.setProfileDirectory(java.nio.file.Paths.get(profile.directory));
        }
        String usage = describeProfileUsage(profile);
        String cachedVersions = describeAdaptedVersions(profile);
        StringBuilder sb = new StringBuilder();
        sb.append(profile.name).append(" · ").append(humanProfileRole(profile))
                .append(" · ").append(shortLoaderLabel(profile.loader))
                .append(" — ").append(profile.running
                        ? "Running" + (liveUptimeSuffix(profile.runningSinceMs).isEmpty() ? "" : " (" + liveUptimeSuffix(profile.runningSinceMs) + ")")
                        : (profile.launchable ? "Ready to launch · Auto-adapts version" : "Needs migration review"));
        if (!usage.isEmpty()) sb.append(" · ").append(usage);
        if (profile.playtimeSeconds > 0) sb.append(" · Playtime: ").append(formatDuration(profile.playtimeSeconds));
        if (profile.overrides != null && profile.overrides.hasAnyOverride()) sb.append(" · Custom overrides");
        if (!cachedVersions.isEmpty()) sb.append(" · Cached: ").append(cachedVersions);
        sb.append('\n').append(profile.directory);
        if (profile.migrationSummary != null && !profile.migrationSummary.isEmpty()) {
            sb.append('\n').append(profile.migrationSummary);
        }
        profileDetails.setText(sb.toString());
        profileDetails.setCaretPosition(0);

        // Quiet local folder scan off the EDT without triggering global progress bar noise
        String assetFolder = "PLUGINS".equalsIgnoreCase(profile.type) ? "plugins" : "mods";
        long request = ++profileDetailRequest;
        if (!closed.get()) {
            try {
                workers.submit(() -> {
                    File folder = new File(profile.directory, assetFolder);
                    String[] jars = folder.list((parent, name) -> name.toLowerCase(Locale.ROOT).endsWith(".jar"));
                    boolean empty = !folder.exists() || (jars != null && jars.length == 0);
                    SwingUtilities.invokeLater(() -> {
                        if (closed.get()) return;
                        String note = "No " + assetFolder + " added yet. Use Add JAR to build your pack, or keep this profile empty.";
                        if (empty && request == profileDetailRequest && profile.id.equals(selectedProfileId)
                                && !profileDetails.getText().contains(note)) {
                            profileDetails.append("\n" + note);
                            profileDetails.setCaretPosition(0);
                        }
                    });
                });
            } catch (RejectedExecutionException ignored) { }
        }
    }

    private void updateProfileActionState(ProfileInfo profile) {
        if (profileLaunchBtn == null) return;
        if (profile == null) {
            profileLaunchBtn.setText("Launch client");
            profileLaunchBtn.setEnabled(false);
            profileLaunchBtn.setToolTipText("Select a Client (MODS) profile to launch Minecraft");
        } else if (profile.running) {
            profileLaunchBtn.setText("Stop client");
            profileLaunchBtn.setEnabled(true);
            profileLaunchBtn.setToolTipText("Stop running Minecraft instance for " + profile.name);
        } else if (profile.template) {
            profileLaunchBtn.setText("Launch client");
            profileLaunchBtn.setEnabled(false);
            profileLaunchBtn.setToolTipText("Blueprints cannot launch directly — use Clone / migrate to create a working profile");
        } else if (!"MODS".equalsIgnoreCase(profile.type)) {
            profileLaunchBtn.setText("Launch client");
            profileLaunchBtn.setEnabled(false);
            profileLaunchBtn.setToolTipText("Server profiles power Online Worlds — launch them from the Worlds tab");
        } else if (!profile.launchable) {
            profileLaunchBtn.setText("Launch client");
            profileLaunchBtn.setEnabled(false);
            profileLaunchBtn.setToolTipText("Review and apply pending migration updates before launching");
        } else {
            profileLaunchBtn.setText("Launch client");
            profileLaunchBtn.setEnabled(true);
            profileLaunchBtn.setToolTipText("Launch Minecraft with " + profile.name);
        }
    }

    private static String humanProfileRole(ProfileInfo profile) {
        if (profile.template) return "Blueprint";
        if ("MODS".equalsIgnoreCase(profile.type)) return "Client · Mods + Packs";
        if ("PLUGINS".equalsIgnoreCase(profile.type)) return "Server · Plugins";
        if ("MODS_SERVER".equalsIgnoreCase(profile.type)) return "Server · Mods";
        if ("MIXED".equalsIgnoreCase(profile.type)) return "Hybrid · Mods + Plugins";
        return profile.type;
    }

    private String describeProfileUsage(ProfileInfo profile) {
        List<String> parts = new ArrayList<>();
        if (loadedSettings != null && profile.id.equals(loadedSettings.defaultProfile)) parts.add("★ Default client");
        if (profile.template) parts.add("Reusable blueprint");
        List<String> linkedWorlds = new ArrayList<>();
        for (WorldInfo w : worlds) {
            if (!w.local && (profile.id.equals(w.serverProfileId) || profile.id.equals(w.clientProfileId))) {
                linkedWorlds.add(w.name);
            }
        }
        if (linkedWorlds.size() == 1) parts.add("Used by: " + linkedWorlds.get(0));
        else if (linkedWorlds.size() > 1) parts.add("Used by: " + linkedWorlds.get(0) + " +" + (linkedWorlds.size() - 1));
        return String.join(" · ", parts);
    }

    private void showProfileDetailsDialog(ProfileInfo profile) {
        selectProfile(profile, true);
        JPanel body = DashboardTheme.transparent(new BorderLayout(14, 10));
        body.setPreferredSize(new Dimension(480, 220));

        TileArt art = new TileArt(profile.name, profile.loader);
        art.setForcedColor(DashboardTheme.loaderColor(profile.loader));
        art.setPreferredSize(new Dimension(72, 72));
        JPanel left = DashboardTheme.transparent(new FlowLayout(FlowLayout.CENTER, 0, 0));
        left.add(art);
        body.add(left, BorderLayout.WEST);

        JPanel info = DashboardTheme.transparent(DashboardTheme.verticalStack());
        JLabel title = new JLabel(profile.name);
        title.putClientProperty("html.disable", Boolean.TRUE);
        title.setFont(title.getFont().deriveFont(Font.BOLD, 16f));
        info.add(title);

        JPanel badges = DashboardTheme.transparent(new FlowLayout(FlowLayout.LEFT, 4, 4));
        badges.add(DashboardTheme.badge(humanProfileRole(profile)));
        badges.add(DashboardTheme.badge("MC " + profile.gameVersion));
        badges.add(DashboardTheme.badge(profile.loader));
        badges.add(DashboardTheme.badge(profile.launchable ? "Ready" : "Review needed",
                profile.launchable ? new Color(16, 185, 129, 36) : new Color(245, 158, 11, 36),
                profile.launchable ? DashboardTheme.onlineColor() : DashboardTheme.warnColor()));
        info.add(badges);

        JTextArea area = textArea(4);
        String usage = describeProfileUsage(profile);
        area.setText((usage.isEmpty() ? "" : usage + "\n")
                + "Folder: " + profile.directory
                + (profile.migrationSummary == null || profile.migrationSummary.isEmpty() ? "" : "\n" + profile.migrationSummary));
        area.setCaretPosition(0);
        DashboardTheme.tint(area, false);
        JScrollPane scroll = new JScrollPane(area);
        scroll.setBorder(BorderFactory.createLineBorder(DashboardTheme.borderColor(), 1, true));
        scroll.setPreferredSize(new Dimension(360, 95));
        info.add(scroll);
        body.add(info, BorderLayout.CENTER);

        boolean canLaunch = "MODS".equalsIgnoreCase(profile.type) && !profile.template;
        Object[] options = canLaunch
                ? new Object[]{"Launch client", "Add JAR", "Clone / migrate", "Open folder", "Delete", "Close"}
                : new Object[]{"Clone / migrate", "Add JAR", "Open folder", "Delete", "Close"};
        int choice = JOptionPane.showOptionDialog(this, body, "Profile details",
                JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null, options, options[0]);
        if (choice < 0 || choice == options.length - 1) return;
        if (canLaunch) {
            switch (choice) {
                case 0: launchSelectedProfile(); break;
                case 1: addArtifact(); break;
                case 2: cloneProfile(profile, null); break;
                case 3: openFolder(profile.directory); break;
                case 4: deleteSelectedProfile(); break;
                default: break;
            }
        } else {
            switch (choice) {
                case 0: cloneProfile(profile, null); break;
                case 1: addArtifact(); break;
                case 2: openFolder(profile.directory); break;
                case 3: deleteSelectedProfile(); break;
                default: break;
            }
        }
    }

    /** Borderless 112x112 icon tile for a Profile with loader-colored emblem, version-agnostic badge, and centered Play hover. */
    private final class ProfileTile {
        final ProfileInfo profile;
        final JPanel panel = DashboardTheme.transparent(null);
        final TileArt art;
        final HoverScrim hoverScrim;

        ProfileTile(ProfileInfo profile) {
            this.profile = profile;
            boolean canLaunch = "MODS".equalsIgnoreCase(profile.type) && !profile.template;
            hoverScrim = new HoverScrim(3, canLaunch);
            panel.setLayout(new OverlayLayout(panel));
            panel.setName("profile-" + profile.id);
            panel.setPreferredSize(new Dimension(112, 112));
            panel.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));

            boolean isDefault = loadedSettings != null && profile.id.equals(loadedSettings.defaultProfile);
            String loaderShort = shortLoaderLabel(profile.loader);
            String liveUp = profile.running ? liveUptimeSuffix(profile.runningSinceMs) : "";
            art = new TileArt(profile.name, profile.loader);
            art.setForcedColor(DashboardTheme.loaderColor(profile.loader));
            // Show meaningful LIVE uptime or Loader / Default role instead of pinning a single Minecraft version
            String cornerLabel = profile.running
                    ? (liveUp.isEmpty() ? "LIVE" : "LIVE · " + liveUp)
                    : (profile.template ? "Blueprint" : ((isDefault ? "★ " : "") + loaderShort));
            art.setCornerTag(cornerLabel,
                    profile.running ? new Color(16, 185, 129, 225)
                            : isDefault ? new Color(217, 119, 6, 220)
                            : profile.template ? new Color(124, 58, 237, 210)
                            : new Color(15, 23, 42, 190));
            art.setStatusDot(profile.running ? DashboardTheme.onlineColor()
                    : !profile.launchable ? DashboardTheme.warnColor()
                    : profile.template ? DashboardTheme.blueprintColor()
                    : DashboardTheme.onlineColor());
            String pt = profile.playtimeSeconds > 0 ? " · Playtime: " + formatDuration(profile.playtimeSeconds) : "";
            art.setToolTipText(profile.name + " · " + humanProfileRole(profile) + " · " + loaderShort + pt
                    + " (auto-adapts to target MC version; currently " + profile.gameVersion + ")");

            JLabel nameLbl = new JLabel(profile.name, SwingConstants.CENTER);
            nameLbl.putClientProperty("html.disable", Boolean.TRUE);
            nameLbl.setFont(nameLbl.getFont().deriveFont(Font.BOLD, 11f));
            nameLbl.setForeground(Color.WHITE);

            String usage = describeProfileUsage(profile);
            JLabel roleLbl = new JLabel(usage.isEmpty() ? loaderShort + " · " + shortProfileRole(profile) : usage, SwingConstants.CENTER);
            roleLbl.putClientProperty("html.disable", Boolean.TRUE);
            roleLbl.setFont(roleLbl.getFont().deriveFont(Font.BOLD, 9.5f));
            roleLbl.setForeground(profile.template ? new Color(0xC4B5FD) : !profile.launchable ? new Color(0xFCD34D) : new Color(0x6EE7B7));

            // Compact top header leaves the center clear for the translucent Play icon watermark
            JPanel overlayTop = DashboardTheme.transparent(new BorderLayout(0, 1));
            overlayTop.add(nameLbl, BorderLayout.NORTH);
            overlayTop.add(roleLbl, BorderLayout.SOUTH);

            // Freed Launch button slot -> 3 rich utility buttons: Packs & Mix, Clone, More…
            JPanel actionsRow = DashboardTheme.transparent(new FlowLayout(FlowLayout.CENTER, 4, 0));
            actionsRow.add(overlayAction("Packs & Mix", "import", false, () -> { selectProfile(profile, true); openProfilePacks(profile); }));
            actionsRow.add(overlayAction("Clone / migrate", "clone", false, () -> { selectProfile(profile, true); cloneProfile(profile, null); }));
            JButton[] moreRef = new JButton[1];
            moreRef[0] = overlayAction("More…", "more", false, () -> showProfileActionMenu(profile, moreRef[0]));
            actionsRow.add(moreRef[0]);

            hoverScrim.add(overlayTop, BorderLayout.NORTH);
            hoverScrim.add(actionsRow, BorderLayout.SOUTH);
            hoverScrim.setVisible(false);
            hoverScrim.setAlignmentX(0.5f);
            hoverScrim.setAlignmentY(0.5f);
            hoverScrim.setMaximumSize(new Dimension(Integer.MAX_VALUE, Integer.MAX_VALUE));

            art.setAlignmentX(0.5f);
            art.setAlignmentY(0.5f);
            art.setMaximumSize(new Dimension(Integer.MAX_VALUE, Integer.MAX_VALUE));

            panel.add(hoverScrim);
            panel.add(art);

            installHover(panel, hovered -> { hoverScrim.setVisible(hovered); hoverScrim.repaint(); },
                    () -> {
                        boolean wasSelected = profile.id.equals(selectedProfileId);
                        selectProfile(profile, true);
                        if (canLaunch && wasSelected) launchSelectedProfile();
                    },
                    () -> {
                        selectProfile(profile, true);
                        if (canLaunch) launchSelectedProfile();
                        else cloneProfile(profile, null);
                    },
                    null);

            // Drag & drop .jar/.zip/.mrpack directly onto any profile icon tile
            PackContentPanel.installFileDropTarget(panel, dropped -> {
                selectProfile(profile, true);
                showProfileInspectorTab("packs");
                if (profilePackPanel != null) profilePackPanel.importFilesOffEdt(dropped);
            });
        }

        private void showProfileActionMenu(ProfileInfo profile, Component anchor) {
            selectProfile(profile, true);
            JPopupMenu menu = new JPopupMenu();
            if ("MODS".equalsIgnoreCase(profile.type) && !profile.template) {
                menu.add(menuItem(profile.running ? "Stop running client" : "Launch client", profile.running ? "close" : "launch", () -> launchSelectedProfile()));
            }
            menu.add(menuItem("Packs & content (Mods, Resource, Shaders, Modpacks)…", "import", () -> openProfilePacks(profile)));
            menu.add(menuItem("Screenshots gallery", "palette", () -> showProfileInspectorTab("screenshots")));
            menu.add(menuItem("Per-profile overrides (RAM / JVM / Hooks)", "settings", () -> showProfileInspectorTab("overrides")));
            menu.add(menuItem("Clone / migrate…", "clone", () -> cloneProfile(profile, null)));
            menu.add(menuItem("Add JAR…", "add jar", () -> addArtifact()));
            menu.add(menuItem("Check updates", "check", () -> checkOrUpdate(false)));
            menu.add(menuItem("Update assets", "update", () -> checkOrUpdate(true)));
            menu.add(menuItem("Open folder", "folder", () -> openFolder(profile.directory)));
            menu.addSeparator();
            menu.add(menuItem("Details…", "more", () -> showProfileDetailsDialog(profile)));
            menu.add(menuItem("Delete", "delete", () -> deleteSelectedProfile()));
            if (anchor != null && anchor.isShowing()) menu.show(anchor, 0, anchor.getHeight());
            else showProfileDetailsDialog(profile);
        }

        void selectionChanged() {
            boolean selected = profile.id.equals(selectedProfileId);
            art.setSelected(selected);
            panel.putClientProperty("AutoPlug.selected", selected);
            panel.repaint();
        }
    }

    private void createProfile() {
        JTextField name = new JTextField(), version = new JTextField("1.21.1");
        JComboBox<String> loader = loaders("VANILLA");
        String[] roleLabels = {
                "Client (Mods + Packs) — Play Minecraft & join servers",
                "Server (Plugins) — Host Paper/Spigot/Purpur worlds",
                "Server (Mods) — Host modded Fabric/Forge worlds",
                "Hybrid Server (Mods + Plugins) — Mix mods & plugins"
        };
        String[] roleCodes = {"MODS", "PLUGINS", "MODS_SERVER", "MIXED"};
        JComboBox<String> roleChoice = new JComboBox<>(roleLabels);
        JCheckBox template = new JCheckBox("Save as a reusable Blueprint (clone later for new versions)");
        if (!form("Create profile", fields("Name", name, "Minecraft version", version, "Loader", loader, "Profile role", roleChoice, "Blueprint", template))) return;
        if (!required(name, version)) return;
        String profileName = name.getText().trim(), gameVersion = version.getText().trim(), loaderName = String.valueOf(loader.getSelectedItem());
        String typeName = roleCodes[Math.max(0, roleChoice.getSelectedIndex())];
        boolean isTemplate = template.isSelected();
        run("Creating profile", () -> actions.createProfile(profileName, gameVersion, loaderName, typeName, isTemplate), this::profileCreated);
    }

    private void cloneProfile(ProfileInfo source, String suggestedVersion) {
        if (source == null) return;
        JComboBox<ProfileInfo> base = new JComboBox<>(profiles.toArray(new ProfileInfo[0]));
        base.setSelectedItem(source);
        JTextField name = new JTextField(source.name + " copy");
        JTextField version = new JTextField(suggestedVersion == null ? source.gameVersion : suggestedVersion);
        JComboBox<String> loader = loaders(source.loader);
        if (!form("Clone and migrate profile", fields("Base profile", base, "New name", name, "Target version", version, "Target loader", loader))) return;
        if (!required(name, version)) return;
        ProfileInfo chosen = (ProfileInfo) base.getSelectedItem();
        if (chosen == null) return;
        if (!confirm("Confirm profile migration", "Clone “" + chosen.name + "” for " + version.getText().trim() + " / " + loader.getSelectedItem() + "?\nAutoPlug will check upgrades and downgrades. Applying the migration may disable incompatible assets.\nReview and apply the migration before launching.")) return;
        String profileName = name.getText().trim(), gameVersion = version.getText().trim(), loaderName = String.valueOf(loader.getSelectedItem());
        run("Cloning and checking assets", () -> actions.cloneProfile(chosen.id, profileName, gameVersion, loaderName), this::profileCreated);
    }

    private void profileCreated(ProfileInfo profile) {
        refreshProfiles();
        if (profile != null) {
            information("Profile created: " + profile.name,
                    (profile.migrationSummary == null || profile.migrationSummary.trim().isEmpty() ? "Created isolated profile at:\n" + profile.directory : profile.migrationSummary)
                            + (profile.launchable ? "" : "\n\nReview and apply updates to finish migration. This profile cannot launch until its migration is resolved."));
        }
    }

    private void checkOrUpdate(boolean update) {
        ProfileInfo profile = selectedProfile(); if (profile == null) return;
        if (update) {
            run("Checking profile before update", () -> actions.checkProfile(profile.id), summary -> {
                if (!confirmText("Apply profile update", summary + "\n\nApply these changes? Incompatible assets may be disabled.")) return;
                run("Updating profile", () -> actions.updateProfile(profile.id), result -> { information("Update summary", result); refreshProfiles(); });
            });
        } else {
            run("Checking profile", () -> actions.checkProfile(profile.id), summary -> information("Compatibility and updates", summary));
        }
    }

    private void addArtifact() {
        ProfileInfo profile = selectedProfile(); if (profile == null) return;
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Add a JAR to " + profile.name);
        chooser.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("Minecraft mod or plugin (*.jar)", "jar"));
        chooser.setAcceptAllFileFilterUsed(false);
        chooser.setMultiSelectionEnabled(false);
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        File file = chooser.getSelectedFile();
        JTextField modrinth = new JTextField();
        if (!form("Add " + file.getName(), fields("Destination profile", new JLabel(profile.name), "Modrinth project ID / slug (optional)", modrinth))) return;
        importArtifact(profile, file.getAbsolutePath(), modrinth.getText().trim());
    }

    void importArtifact(ProfileInfo profile, String jarPath, String modrinthId) {
        run("Adding mod or plugin", () -> { actions.addArtifact(profile.id, jarPath, modrinthId.isEmpty() ? null : modrinthId); return null; }, ignored -> {
            refreshProfiles();
            status.setText("Added " + new File(jarPath).getName() + " to " + profile.name + ".");
        });
    }

    private void refreshProfiles() {
        run("Loading profiles", actions::profiles, result -> { profiles = result; showProfiles(); refreshDefaultProfiles(); });
    }

    private void showProfiles() {
        String filter = String.valueOf(typeFilter.getSelectedItem());
        String query = profileSearch.getText().trim().toLowerCase(Locale.ROOT);
        visibleProfiles = new ArrayList<>();
        profileModel.setRowCount(0);
        profileCards.removeAll();
        profileTileViews.clear();

        List<ProfileInfo> clientGroup = new ArrayList<>();
        List<ProfileInfo> serverGroup = new ArrayList<>();
        List<ProfileInfo> blueprintGroup = new ArrayList<>();

        for (ProfileInfo profile : profiles) {
            if (isAutoAdaptedVariant(profile)) continue; // Version caches stay grouped cleanly under their parent profile
            boolean matchesFilter = "All profiles".equals(filter)
                    || ("Client (MODS)".equals(filter) && "MODS".equalsIgnoreCase(profile.type) && !profile.template)
                    || ("Server (PLUGINS)".equals(filter) && "PLUGINS".equalsIgnoreCase(profile.type) && !profile.template)
                    || ("Modded Server".equals(filter) && "MODS_SERVER".equalsIgnoreCase(profile.type) && !profile.template)
                    || ("Hybrid (Mixed)".equals(filter) && "MIXED".equalsIgnoreCase(profile.type) && !profile.template)
                    || ("Blueprints".equals(filter) && profile.template)
                    || ("Needs review".equals(filter) && !profile.launchable);
            String haystack = (profile.name + " " + profile.gameVersion + " " + profile.loader + " " + profile.type).toLowerCase(Locale.ROOT);
            boolean matchesQuery = query.isEmpty() || haystack.contains(query);
            if (!matchesFilter || !matchesQuery) continue;

            visibleProfiles.add(profile);
            String usage = describeProfileUsage(profile);
            profileModel.addRow(new Object[]{
                    profile.name, humanProfileRole(profile), profile.gameVersion, profile.loader,
                    usage.isEmpty() ? "—" : usage, profile.launchable ? "Ready" : "Review needed"
            });

            if (profile.template) blueprintGroup.add(profile);
            else if ("MODS".equalsIgnoreCase(profile.type)) clientGroup.add(profile);
            else serverGroup.add(profile);
        }

        addProfileSection("Client Profiles", "Join servers & singleplayer", clientGroup);
        addProfileSection("Server Profiles", "Power online worlds", serverGroup);
        addProfileSection("Blueprints", "Clone to create new packs", blueprintGroup);

        boolean filteredEmpty = visibleProfiles.isEmpty() && !profiles.isEmpty();
        if (profileClearFilter != null) profileClearFilter.setVisible(filteredEmpty);
        if (profileEmptyBox != null) profileEmptyBox.setVisible(visibleProfiles.isEmpty());
        profileEmpty.setVisible(visibleProfiles.isEmpty());

        ProfileInfo selected = null;
        for (ProfileInfo p : visibleProfiles) if (p.id.equals(selectedProfileId)) { selected = p; break; }
        if (selected == null && !visibleProfiles.isEmpty()) selected = visibleProfiles.get(0);
        if (selected != null) selectProfile(selected, true);
        else {
            selectedProfileId = null;
            updateProfileActionState(null);
            profileDetails.setText("Select a profile to inspect its folder, mods, and usage.");
        }

        profileCards.revalidate();
        profileCards.repaint();
    }

    private void addProfileSection(String title, String hint, List<ProfileInfo> group) {
        if (group.isEmpty()) return;
        profileCards.add(sectionDivider(title + " · " + group.size(), hint));
        for (ProfileInfo profile : group) {
            ProfileTile tile = new ProfileTile(profile);
            profileTileViews.put(profile.id, tile);
            profileCards.add(tile.panel);
        }
    }

    private ProfileInfo selectedProfile() {
        for (ProfileInfo p : visibleProfiles) if (p.id.equals(selectedProfileId)) return p;
        int row = profileTable.getSelectedRow();
        if (row >= 0 && row < visibleProfiles.size()) return visibleProfiles.get(profileTable.convertRowIndexToModel(row));
        status.setText("Select a profile first.");
        return null;
    }

    private boolean ready(ProfileInfo profile) {
        if (profile == null) return false;
        if (!profile.launchable) { information("Migration needs review", profile.migrationSummary + "\nResolve the listed issues before launching this profile."); return false; }
        if (profile.template) { information("Blueprint profile", "Clone this blueprint into a working profile before launching it."); return false; }
        return true;
    }

    private List<ProfileInfo> clientProfiles() {
        List<ProfileInfo> result = new ArrayList<>();
        for (ProfileInfo p : profiles) if ("MODS".equalsIgnoreCase(p.type)) result.add(p);
        return result;
    }

    // =========================================================================
    // SERVER MANAGER — Unified hub for Local Server, Managed World Consoles, Plugins/Mods, Tasks & Config
    // =========================================================================

    private JPanel managerPage(boolean includeLegacyControls) {
        JPanel page = page("Server Manager", "Manage AutoPlug server, online world consoles, plugins/mods, tasks, SSH, and configs.");

        JPanel topBar = DashboardTheme.chromeBar(new BorderLayout(6, 0));
        topBar.setName("server-manager-strip");

        ButtonGroup subGroup = new ButtonGroup();
        JPanel tabRow = DashboardTheme.transparent(new WrapLayout(FlowLayout.LEFT, 3, 0));
        String[][] subTabs = {
                {"Console", "console"},
                {"Online Worlds", "world"},
                {"Plugins & Mods", "import"},
                {"AutoPlug Config", "configuration"}
        };
        for (int i = 0; i < subTabs.length; i++) {
            String tabName = subTabs[i][0], iconKey = subTabs[i][1];
            JToggleButton btn = new JToggleButton(tabName, DashboardTheme.icon(iconKey, 12));
            btn.setName("manager-tab-" + tabName.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-"));
            DashboardTheme.segment(btn);
            btn.addActionListener(e -> showManagerSubTab(tabName));
            subGroup.add(btn);
            managerTabButtons.put(tabName, btn);
            tabRow.add(btn);
            if (i == 0) btn.setSelected(true);
        }
        topBar.add(tabRow, BorderLayout.CENTER);
        JButton btnPluginPacks = compactActionButton("Plugin Packs…", "import", this::openPluginPackBrowserDialog);
        btnPluginPacks.setName("manager-plugin-packs");
        btnPluginPacks.setToolTipText("Browse and install curated AutoPlug Plugin Packs from autoplug.one");
        JPanel managerRight = DashboardTheme.transparent(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        managerRight.add(btnPluginPacks);
        topBar.add(managerRight, BorderLayout.EAST);
        page.add(topBar, BorderLayout.NORTH);

        managerSubPages.setOpaque(false);

        // 1. Overhauled Server Owner Console (with all AutoPlug Tasks & System + Owner Macros + Diagnostics integrated!)
        JPanel consoleWrap = DashboardTheme.transparent(new BorderLayout());
        console = new ServerConsolePanel(consoleWrap, includeLegacyControls, this::openFolder, () -> {
            showPage("Discover");
            if (discoverPanel != null) discoverPanel.onActivated();
        });
        if (!includeLegacyControls) {
            console.appendSampleLine("[22:40:01] [AutoPlug] [INFO] AutoPlug 11.0 initialized — checking server, plugins & mods...");
            console.appendSampleLine("[22:40:02] [Server thread/INFO] Starting minecraft server version 1.21.1 (Paper)");
            console.appendSampleLine("[22:40:03] [Server thread/INFO] Preparing spawn area: 100%");
            console.appendSampleLine("[22:40:04] [Server thread/INFO] Done (2.418s)! For help, type \"help\"");
            console.appendSampleLine("[22:40:12] [Server thread/INFO] Alex joined the game");
            console.appendSampleLine("[22:40:18] [Server thread/WARN] Can't keep up! Is the server overloaded? Running 2140ms behind");
            console.appendSampleLine("[22:40:25] [AutoPlug] [INFO] \u001B[32mAll 14 plugins & 8 mods are up to date.\u001B[0m");
            console.appendSampleLine("[22:40:31] [Server thread/ERROR] [ExamplePlugin] Failed to sync leaderboard: timeout");
        }
        consoleWrap.add(console, BorderLayout.CENTER);
        managerSubPages.add(consoleWrap, "Console");

        // 2. Online Worlds Console (uses the same overhauled obsidian ANSI ServerConsolePanel!)
        managedWorldPanel = new ManagedWorldPanel(actions, world -> launchManagedWorld(world, false), this::openFolder, () -> {
            showPage("Discover");
            if (discoverPanel != null) discoverPanel.onActivated();
        });
        managerSubPages.add(managedWorldPanel, "Online Worlds");

        // 3. Plugins & Mods
        JPanel addonsWrap = DashboardTheme.transparent(new BorderLayout());
        if (includeLegacyControls) {
            try {
                legacyServerPanel = new ServerPanel(addonsWrap);
                addonsWrap.add(legacyServerPanel, BorderLayout.CENTER);
            } catch (Exception e) {
                JTextArea problem = textArea(5);
                problem.setText("Plugins & mods panels could not load: " + e.getMessage());
                addonsWrap.add(new JScrollPane(problem), BorderLayout.CENTER);
            }
        } else {
            JPanel noteCard = DashboardTheme.surface(new BorderLayout(), 24);
            JLabel note = new JLabel("Installed server plugins & mods appear here when running AutoPlug.", SwingConstants.CENTER);
            DashboardTheme.tint(note, false);
            noteCard.add(note, BorderLayout.CENTER);
            addonsWrap.add(noteCard, BorderLayout.CENTER);
        }
        managerSubPages.add(addonsWrap, "Plugins & Mods");

        // 4. Full AutoPlug YAML Configuration Editor
        JPanel configWrap = DashboardTheme.transparent(new BorderLayout());
        if (includeLegacyControls) {
            configEditorPanel = new AutoPlugConfigPanel(new File(System.getProperty("user.dir"), "autoplug"), this::setActivity);
            configWrap.add(configEditorPanel, BorderLayout.CENTER);
        } else {
            JPanel noteCard = DashboardTheme.surface(new BorderLayout(), 24);
            JLabel note = new JLabel("All AutoPlug YAML config files (general, updater, backup, restarter, web, ssh, shared-files, logger) are editable here when running AutoPlug.", SwingConstants.CENTER);
            DashboardTheme.tint(note, false);
            noteCard.add(note, BorderLayout.CENTER);
            configWrap.add(noteCard, BorderLayout.CENTER);
        }
        managerSubPages.add(configWrap, "AutoPlug Config");

        page.add(managerSubPages, BorderLayout.CENTER);
        return page;
    }

    ServerConsolePanel consolePanel() { return console; }
    DiscoverPanel discoverPanel() { return discoverPanel; }

    // =========================================================================
    // SETTINGS — Compact responsive 2-column layout + slim save strip
    // =========================================================================

    private JPanel settingsPage() {
        JPanel page = page("Settings", "Runtime choices, default profiles, local networking and Minecraft accounts.");

        JPanel identity = settingsGroup("Minecraft account");
        identity.setName("settings-account");
        identity.add(stackedFields("Current account", account));
        identity.add(rememberAccount);
        identity.add(Box.createVerticalStrut(4));
        JButton signOutBtn = compactActionButton("Sign out", "close", this::signOutMicrosoft);
        signOutBtn.setName("settings-sign-out");
        JButton[] switchRef = new JButton[1];
        switchRef[0] = compactActionButton("Accounts ▾", "profile", () -> showAccountMenu(switchRef[0]));
        switchRef[0].setName("settings-accounts-menu");
        switchRef[0].setToolTipText("Switch between saved Microsoft accounts or remove an account");
        identity.add(toolbar(
                primaryCompactButton("Sign in with Microsoft", "sign in", () -> promptSignInToPlay("play Minecraft", null)),
                switchRef[0],
                signOutBtn
        ));
        JTextArea note = textArea(2);
        note.setText("Sign in with a licensed Microsoft account to play on online servers and manage your worlds.");
        DashboardTheme.tint(note, false);
        note.setFont(note.getFont().deriveFont(11f));
        note.setBorder(new EmptyBorder(6, 0, 0, 0));
        identity.add(note);

        JPanel performance = settingsGroup("Memory & performance");
        performance.setName("settings-performance");
        memorySlider.setName("settings-memory-slider");
        memorySlider.setMajorTickSpacing(2048);
        memorySlider.setMinorTickSpacing(512);
        memorySlider.setSnapToTicks(true);
        memorySlider.setOpaque(false);
        memorySlider.addChangeListener(e -> updateMemoryLabel(memorySlider.getValue()));
        JPanel memHeader = DashboardTheme.transparent(new BorderLayout(8, 0));
        JLabel memLbl = new JLabel("Allocated Minecraft RAM");
        memLbl.setFont(memLbl.getFont().deriveFont(Font.BOLD, 11.5f));
        memHeader.add(memLbl, BorderLayout.WEST);
        memHeader.add(memoryValueLabel, BorderLayout.EAST);
        performance.add(memHeader);
        performance.add(memorySlider);
        performance.add(Box.createVerticalStrut(6));

        jvmArgsField.setName("settings-jvm-args");
        DashboardTheme.compact(jvmArgsField);
        jvmArgsField.putClientProperty("JTextField.placeholderText", "e.g. -XX:+UseG1GC -XX:+UnlockExperimentalVMOptions");
        performance.add(stackedFields("Custom JVM arguments", jvmArgsField));
        performance.add(Box.createVerticalStrut(4));
        performance.add(toolbar(
                compactActionButton("G1GC", "check", () -> jvmArgsField.setText("-XX:+UseG1GC -XX:+UnlockExperimentalVMOptions")),
                compactActionButton("Aikar's flags", "activity", () -> jvmArgsField.setText("-XX:+UseG1GC -XX:+ParallelRefProcEnabled -XX:MaxGCPauseMillis=200 -XX:+UnlockExperimentalVMOptions -XX:+DisableExplicitGC")),
                compactActionButton("Clear flags", "close", () -> jvmArgsField.setText(""))
        ));
        performance.add(Box.createVerticalStrut(8));

        windowWidthSpinner.setName("settings-window-width");
        windowHeightSpinner.setName("settings-window-height");
        windowWidthSpinner.setEditor(new JSpinner.NumberEditor(windowWidthSpinner, "#"));
        windowHeightSpinner.setEditor(new JSpinner.NumberEditor(windowHeightSpinner, "#"));
        DashboardTheme.compact(windowWidthSpinner);
        DashboardTheme.compact(windowHeightSpinner);
        JPanel resRow = DashboardTheme.transparent(new FlowLayout(FlowLayout.LEFT, 6, 0));
        resRow.add(new JLabel("Window size:"));
        resRow.add(windowWidthSpinner);
        resRow.add(new JLabel("×"));
        resRow.add(windowHeightSpinner);
        fullscreen.addActionListener(e -> syncResolutionEnabled());
        syncResolutionEnabled();
        performance.add(resRow);

        JPanel defaults = settingsGroup("Defaults & sharing");
        defaults.setName("settings-defaults");
        port.setEditor(new JSpinner.NumberEditor(port, "#"));
        JComboBox<String> themePicker = new JComboBox<>(new String[]{"light", "dark", "darcula"});
        themePicker.setName("settings-theme");
        DashboardTheme.compact(themePicker);
        themePicker.setSelectedItem(DashboardTheme.dark() ? "dark" : "light");
        themePicker.addActionListener(e -> applyUiTheme(String.valueOf(themePicker.getSelectedItem())));
        onLaunchBehavior.setName("settings-launch-behavior");
        DashboardTheme.compact(onLaunchBehavior);
        defaults.add(stackedFields("Default client profile", defaultProfile, "Preferred server port", port,
                "Dashboard theme", themePicker, "On game launch", onLaunchBehavior));
        defaults.add(Box.createVerticalStrut(4));
        defaults.add(fullscreen);
        keepConfigs.setToolTipText("Preserves your options, config files, mods and plugins when switching Minecraft versions.");
        defaults.add(keepConfigs);
        defaults.add(upnp);
        JTextArea sharing = textArea(2);
        sharing.setText("Sharing is always explicit. UPnP opens a router port only after you choose Share.");
        DashboardTheme.tint(sharing, false);
        sharing.setFont(sharing.getFont().deriveFont(11f));
        sharing.setBorder(new EmptyBorder(6, 0, 0, 0));
        defaults.add(sharing);

        JPanel storage = settingsGroup("Updates, storage & recovery");
        storage.setName("settings-storage");
        autoCheckUpdates.setName("settings-auto-updates");
        showConsoleOnCrash.setName("settings-console-on-crash");
        storage.add(autoCheckUpdates);
        storage.add(showConsoleOnCrash);
        storage.add(Box.createVerticalStrut(6));
        JButton openDataBtn = compactActionButton("Open data folder", "folder", () -> {
            java.nio.file.Path dir = actions.dataDirectory();
            openFolder(dir != null ? dir.toString() : System.getProperty("user.dir"));
        });
        openDataBtn.setName("settings-open-data");
        JButton clearCacheBtn = compactActionButton("Clear cache", "delete", this::clearLauncherCache);
        clearCacheBtn.setName("settings-clear-cache");
        JButton resetLayoutBtn = compactActionButton("Reset UI layout", "refresh", this::resetUiPreferences);
        resetLayoutBtn.setName("settings-reset-layout");
        JButton discordHelpBtn = compactActionButton("Discord help", "help", () ->
                DiscordSupportHelper.copySummaryAndOpenDiscord(this, "AutoPlug Support Request", activity.getText()));
        discordHelpBtn.setName("settings-discord-help");
        discordHelpBtn.setToolTipText("Copy a redacted diagnostic summary and open AutoPlug's Discord community");
        storage.add(toolbar(openDataBtn, clearCacheBtn, resetLayoutBtn, discordHelpBtn));

        JPanel advanced = settingsGroup(null);
        advanced.setName("settings-advanced");
        JToggleButton disclosure = new JToggleButton("Advanced", DashboardTheme.icon("advanced", 13));
        DashboardTheme.compact(disclosure);
        disclosure.setToolTipText("Show optional Java runtime overrides");
        disclosure.getAccessibleContext().setAccessibleName("Advanced runtime settings");
        disclosure.setAlignmentX(Component.LEFT_ALIGNMENT);
        advanced.add(disclosure);

        JPanel runtime = DashboardTheme.transparent(new BorderLayout(0, 6));
        runtime.setName("advanced-runtime-fields");
        JTextArea hint = textArea(2);
        hint.setText("Java is resolved automatically. Override paths only when you need a specific installation.");
        DashboardTheme.tint(hint, false);
        hint.setFont(hint.getFont().deriveFont(11f));
        runtime.add(hint, BorderLayout.NORTH);
        runtime.add(stackedFields("Java 8 executable", java8, "Java 17 executable", java17, "Java 21 executable", java21, "Other runtimes (major=path; …)", extraJava));
        runtime.setVisible(false);
        advanced.add(runtime);

        alignGroup(identity);
        alignGroup(performance);
        alignGroup(defaults);
        alignGroup(storage);
        alignGroup(advanced);

        disclosure.addActionListener(e -> {
            boolean open = disclosure.isSelected();
            runtime.setVisible(open);
            disclosure.setText(open ? "Advanced −" : "Advanced");
            page.revalidate();
        });

        JPanel left = DashboardTheme.transparent(DashboardTheme.verticalStack());
        left.add(identity);
        left.add(Box.createVerticalStrut(8));
        left.add(performance);
        left.add(Box.createVerticalStrut(8));
        left.add(storage);

        JPanel right = DashboardTheme.transparent(DashboardTheme.verticalStack());
        right.add(defaults);
        right.add(Box.createVerticalStrut(8));
        right.add(advanced);

        ResponsiveSettings settings = new ResponsiveSettings(left, right);
        settings.setName("responsive-settings");
        page.add(DashboardTheme.scroll(settings), BorderLayout.CENTER);

        JPanel saveBar = DashboardTheme.chromeBar(new FlowLayout(FlowLayout.LEFT, 4, 0));
        saveBar.add(primaryCompactButton("Save settings", "save", this::saveSettings));
        saveBar.add(compactActionButton("Reload", "reload", this::refreshSettings));
        page.add(saveBar, BorderLayout.SOUTH);
        return page;
    }

    private void applyUiTheme(String theme) {
        if (!persistUiState) return;
        run("Applying " + theme + " theme", () -> {
            com.osiris.autoplug.client.configs.GeneralConfig cfg = new com.osiris.autoplug.client.configs.GeneralConfig(false);
            cfg.lockFile();
            try {
                cfg.autoplug_system_tray_theme.setValues(theme);
                cfg.save();
            } finally {
                cfg.unlockFile();
            }
            return cfg;
        }, cfg -> { if (MainWindow.GET != null) MainWindow.GET.initTheme(cfg); });
    }

    private static JPanel settingsGroup(String title) {
        JPanel panel = DashboardTheme.surface(DashboardTheme.verticalStack(), 12);
        panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        if (title != null) panel.add(section(title));
        return panel;
    }

    private static void alignGroup(JPanel panel) {
        for (Component child : panel.getComponents()) {
            if (child instanceof JComponent) ((JComponent) child).setAlignmentX(Component.LEFT_ALIGNMENT);
        }
    }

    private static JPanel stackedFields(Object... fields) {
        JPanel panel = DashboardTheme.transparent(new GridBagLayout());
        panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        for (int i = 0; i < fields.length; i += 2) {
            JComponent control = (JComponent) fields[i + 1];
            JLabel label = new JLabel(String.valueOf(fields[i]));
            label.setFont(label.getFont().deriveFont(11.5f));
            label.setLabelFor(control);
            DashboardTheme.tint(label, false);
            GridBagConstraints c = new GridBagConstraints();
            c.gridx = 0; c.gridy = i; c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
            c.insets = new Insets(i == 0 ? 0 : 6, 0, 2, 0);
            panel.add(label, c);
            c.gridy++; c.insets = new Insets(0, 0, 0, 0);
            panel.add(control, c);
            control.setMinimumSize(new Dimension(80, control.getPreferredSize().height));
        }
        return panel;
    }

    /** Reflows real controls, preserving edits; vertical scrolling remains available at narrow sizes. */
    private static final class ResponsiveSettings extends JPanel implements Scrollable {
        ResponsiveSettings(JPanel left, JPanel right) { super(null); setOpaque(false); add(left); add(right); }
        private boolean wide(int width) { return width >= 980; }
        @Override public void doLayout() {
            int width = getWidth();
            int column = wide(width) ? (width - 8) / 2 : width;
            int y = 0;
            for (int i = 0; i < getComponentCount(); i++) {
                Component child = getComponent(i);
                child.setSize(column, child.getPreferredSize().height);
                int height = child.getPreferredSize().height;
                child.setBounds(wide(width) ? i * (column + 8) : 0, wide(width) ? 0 : y, column, height);
                y += height + 8;
            }
        }
        @Override public Dimension getPreferredSize() {
            int width = getParent() == null ? 800 : getParent().getWidth();
            int column = wide(width) ? Math.max(200, (width - 8) / 2) : Math.max(200, width);
            int height = 0;
            for (Component child : getComponents()) {
                if (child.getWidth() != column) child.setSize(column, Math.max(1, child.getHeight()));
                int ch = child.getPreferredSize().height;
                height = wide(width) ? Math.max(height, ch) : height + ch + 8;
            }
            return new Dimension(600, height + 16);
        }
        public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        public int getScrollableUnitIncrement(Rectangle visible, int orientation, int direction) { return 16; }
        public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction) { return visible.height - 16; }
        public boolean getScrollableTracksViewportWidth() { return true; }
        public boolean getScrollableTracksViewportHeight() { return false; }
    }

    private void refreshSettings() {
        run("Loading settings", () -> {
            SettingsInfo s = actions.settings();
            List<LauncherActions.AccountInfo> accs = Collections.emptyList();
            try { accs = actions.accounts(); } catch (Exception ignored) { }
            return new Object[]{s, accs};
        }, result -> {
            @SuppressWarnings("unchecked")
            List<LauncherActions.AccountInfo> accs = (List<LauncherActions.AccountInfo>) result[1];
            savedAccounts = accs == null ? Collections.emptyList() : accs;
            showSettings((SettingsInfo) result[0]);
        });
    }

    private void showSettings(SettingsInfo settings) {
        loadedSettings = settings;
        java8.setText(settings.javaPaths.getOrDefault(8, settings.java8));
        java17.setText(settings.javaPaths.getOrDefault(17, settings.java17));
        java21.setText(settings.javaPaths.getOrDefault(21, settings.java21));
        StringJoiner extra = new StringJoiner("; ");
        settings.javaPaths.forEach((major, path) -> { if (major != 8 && major != 17 && major != 21) extra.add(major + "=" + path); });
        extraJava.setText(extra.toString());
        account.setText(settings.account);
        port.setValue(Math.max(1, Math.min(65535, settings.port)));
        upnp.setSelected(settings.upnp);
        rememberAccount.setSelected(settings.rememberAccount);
        fullscreen.setSelected(settings.fullscreen);
        keepConfigs.setSelected(settings.keepConfigs);
        int mem = Math.max(1024, Math.min(16384, settings.maxMemoryMb > 0 ? settings.maxMemoryMb : 4096));
        memorySlider.setValue(mem);
        updateMemoryLabel(mem);
        jvmArgsField.setText(settings.jvmArgs == null ? "" : settings.jvmArgs);
        windowWidthSpinner.setValue(Math.max(320, Math.min(7680, settings.windowWidth >= 320 ? settings.windowWidth : 1280)));
        windowHeightSpinner.setValue(Math.max(240, Math.min(4320, settings.windowHeight >= 240 ? settings.windowHeight : 720)));
        syncResolutionEnabled();
        restoreComboSelection(onLaunchBehavior, settings.onLaunchBehavior);
        autoCheckUpdates.setSelected(settings.autoCheckUpdates);
        showConsoleOnCrash.setSelected(settings.showConsoleOnCrash);
        updateAccountChip();
        refreshDefaultProfiles();
        showProfiles();
    }

    private void openProfilePacks(ProfileInfo profile) {
        if (profile == null) { status.setText("Select a profile first."); return; }
        showPage("Profiles");
        selectProfile(profile, true);
        showProfileInspectorTab("packs");
    }

    private void openWorldPacks(WorldInfo world) {
        if (world == null) return;
        java.nio.file.Path worldDir = java.nio.file.Paths.get(world.directory);
        java.nio.file.Path root = (!world.local && java.nio.file.Files.isDirectory(worldDir.resolve("world")))
                ? worldDir.resolve("world") : worldDir;
        try (PackContentDialog dialog = new PackContentDialog(
                SwingUtilities.getWindowAncestor(this),
                "Datapacks & packs — " + world.name,
                root, world.gameVersion, "", true, PackContentPanel.Category.DATAPACK)) {
            dialog.setVisible(true);
        }
        refreshWorlds();
    }

    private void refreshDefaultProfiles() {
        String selected = loadedSettings == null ? "" : loadedSettings.defaultProfile;
        defaultProfile.removeAllItems();
        defaultProfile.addItem(null);
        for (ProfileInfo p : clientProfiles()) {
            defaultProfile.addItem(p);
            if (p.id.equals(selected)) defaultProfile.setSelectedItem(p);
        }
        refreshInlineProfilePicker(serverProfilePicker, savedServerProfileId);
        refreshInlineProfilePicker(worldProfilePicker, savedWorldProfileId);
        if (discoverPanel != null) discoverPanel.setProfiles(profiles, selected);
    }

    private void refreshInlineProfilePicker(JComboBox<Object> picker, String savedFallbackId) {
        boolean prevRestoring = restoringPrefs;
        restoringPrefs = true;
        try {
            Object previous = picker.getSelectedItem();
            String wantedId = previous instanceof ProfileInfo ? ((ProfileInfo) previous).id
                    : (savedFallbackId != null && !savedFallbackId.isEmpty() ? savedFallbackId
                    : (loadedSettings != null ? loadedSettings.defaultProfile : null));
            picker.removeAllItems();
            List<ProfileInfo> ready = readyClientProfiles();
            if (ready.isEmpty()) {
                picker.addItem(EMPTY_PROFILE_LABEL);
                return;
            }
            ProfileInfo match = null;
            for (ProfileInfo p : ready) {
                if (isAutoAdaptedVariant(p)) continue;
                picker.addItem(p);
                if (wantedId != null && p.id.equals(wantedId)) match = p;
            }
            if (picker.getItemCount() == 0) {
                for (ProfileInfo p : ready) {
                    picker.addItem(p);
                    if (wantedId != null && p.id.equals(wantedId)) match = p;
                }
            }
            if (picker.getItemCount() > 0) picker.setSelectedItem(match != null ? match : picker.getItemAt(0));
            if (savedFallbackId != null && !savedFallbackId.isEmpty() && match != null && savedFallbackId.equals(match.id)) {
                if (picker == serverProfilePicker) serverProfileUserPicked = true;
                else if (picker == worldProfilePicker) worldProfileUserPicked = true;
            }
        } finally {
            restoringPrefs = prevRestoring;
        }
    }

    private void configureProfilePicker(JComboBox<Object> picker, String name, String tooltip) {
        picker.setName(name);
        picker.addItem(EMPTY_PROFILE_LABEL);
        DashboardTheme.compact(picker);
        picker.setPreferredSize(new Dimension(150, 24));
        picker.setToolTipText(tooltip + " — auto-adapts mods & packs to each server/world version");
        picker.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> l, Object value, int index, boolean sel, boolean focus) {
                JLabel lbl = (JLabel) super.getListCellRendererComponent(l, "", index, sel, focus);
                lbl.putClientProperty("html.disable", Boolean.TRUE);
                if (value instanceof ProfileInfo) {
                    ProfileInfo p = (ProfileInfo) value;
                    lbl.setText(index < 0 ? p.name : p.name + " · " + shortLoaderLabel(p.loader));
                } else {
                    lbl.setText(value == null ? EMPTY_PROFILE_LABEL : String.valueOf(value));
                }
                return lbl;
            }
        });
    }

    static String shortLoaderLabel(String loader) {
        if (loader == null || loader.trim().isEmpty()) return "Vanilla";
        String upper = loader.trim().toUpperCase(Locale.ROOT);
        switch (upper) {
            case "VANILLA": return "Vanilla";
            case "FABRIC": return "Fabric";
            case "QUILT": return "Quilt";
            case "FORGE": return "Forge";
            case "NEOFORGE": return "NeoForge";
            case "PAPER": return "Paper";
            case "SPIGOT": return "Spigot";
            case "PURPUR": return "Purpur";
            case "MOHIST": return "Mohist";
            case "ARCLIGHT": return "Arclight";
            case "SPONGE": return "Sponge";
            default: return loader.trim();
        }
    }

    private static String shortProfileRole(ProfileInfo profile) {
        if (profile == null) return "";
        if (profile.template) return "Blueprint";
        if ("MIXED".equalsIgnoreCase(profile.type)) return "Hybrid";
        if ("PLUGINS".equalsIgnoreCase(profile.type) || "MODS_SERVER".equalsIgnoreCase(profile.type)) return "Server";
        return "Client";
    }

    private JComboBox<Object> buildProfileComboForDialog(ProfileInfo initial) {
        JComboBox<Object> combo = new JComboBox<>();
        configureProfilePicker(combo, "dialog-profile-picker", "Choose a client profile (auto-adapts version)");
        combo.removeAllItems();
        List<ProfileInfo> ready = readyClientProfiles();
        if (ready.isEmpty()) {
            combo.addItem(EMPTY_PROFILE_LABEL);
            return combo;
        }
        ProfileInfo match = null;
        for (ProfileInfo p : ready) {
            combo.addItem(p);
            if (initial != null && p.id.equals(initial.id)) match = p;
        }
        combo.setSelectedItem(match != null ? match : ready.get(0));
        return combo;
    }

    private JMenu buildPlayWithProfileMenu(String label, String preferredVersion, Consumer<ProfileInfo> onPick) {
        JMenu menu = new JMenu(label);
        menu.setIcon(DashboardTheme.icon("profile", 13));
        List<ProfileInfo> ready = readyClientProfiles();
        if (ready.isEmpty()) {
            JMenuItem none = new JMenuItem("No ready client profiles");
            none.setEnabled(false);
            menu.add(none);
            return menu;
        }
        // Show version-matched profiles first
        ready.sort(Comparator.comparing((ProfileInfo p) -> !(preferredVersion != null && !preferredVersion.isEmpty() && preferredVersion.equals(p.gameVersion)))
                .thenComparing(p -> p.name, String.CASE_INSENSITIVE_ORDER));
        for (ProfileInfo p : ready) {
            boolean match = preferredVersion != null && !preferredVersion.isEmpty() && preferredVersion.equals(p.gameVersion);
            String hint = preferredVersion != null && !preferredVersion.isEmpty() && !match ? " (auto-adapts)" : "";
            JMenuItem item = new JMenuItem((match ? "✓ " : "") + p.name + " · " + shortLoaderLabel(p.loader) + hint);
            item.putClientProperty("html.disable", Boolean.TRUE);
            item.addActionListener(e -> onPick.accept(p));
            menu.add(item);
        }
        return menu;
    }

    private static ProfileInfo selectedExplicitProfile(JComboBox<Object> picker) {
        Object item = picker.getSelectedItem();
        return item instanceof ProfileInfo ? (ProfileInfo) item : null;
    }

    private List<ProfileInfo> readyClientProfiles() {
        List<ProfileInfo> result = new ArrayList<>();
        for (ProfileInfo p : profiles) if ("MODS".equalsIgnoreCase(p.type) && p.launchable && !p.template) result.add(p);
        return result;
    }

    private static ProfileInfo findProfileById(List<ProfileInfo> list, String id) {
        if (id == null || id.isEmpty() || list == null) return null;
        for (ProfileInfo p : list) if (id.equals(p.id)) return p;
        return null;
    }

    // =========================================================================
    // MOJANG-COMPLIANT MICROSOFT AUTHENTICATION GATE
    // =========================================================================

    /** UI hint only; LauncherServices independently refuses every launch without a verified Microsoft account. */
    boolean isAccountAuthorized() {
        if (loadedSettings == null) return false;
        return loadedSettings.authenticated || isMicrosoftAccountLabel(loadedSettings.account);
    }

    private static boolean isMicrosoftAccountLabel(String label) {
        return label != null && label.toLowerCase(Locale.ROOT).contains("(microsoft)");
    }

    static String formatDuration(long seconds) {
        if (seconds < 60) return "<1m";
        long mins = seconds / 60;
        if (mins < 60) return mins + "m";
        long hours = mins / 60;
        long rem = mins % 60;
        return rem == 0 ? (hours + "h") : (hours + "h " + rem + "m");
    }

    static String liveUptimeSuffix(long startedAtMs) {
        if (startedAtMs <= 0L) return "";
        long elapsedSec = Math.max(0L, (System.currentTimeMillis() - startedAtMs) / 1000L);
        return formatDuration(elapsedSec);
    }

    private void updateAccountChip() {
        java.nio.file.Path dataDir = actions.dataDirectory();
        if (loadedSettings != null && (loadedSettings.authenticated || isMicrosoftAccountLabel(loadedSettings.account))) {
            String display = loadedSettings.account == null ? "Signed in" : loadedSettings.account.replace(" (Microsoft)", "").trim();
            String name = display.isEmpty() ? "Microsoft" : display;
            Icon avatar = PlayerAvatarCache.iconFor(name, loadedSettings.activeAccountUuid, false, 18, dataDir, true, this::updateAccountChip);
            accountChip.setIcon(avatar);
            accountChip.setText(name);
            accountChip.setForeground(DashboardTheme.onlineColor());
            accountChip.setToolTipText("Signed in with Microsoft (" + name + ") — click to switch accounts or manage");
            account.setIcon(avatar);
        } else {
            accountChip.setIcon(DashboardTheme.icon("profile", 12));
            accountChip.setText("Sign in");
            accountChip.setForeground(DashboardTheme.accent());
            accountChip.setToolTipText("Sign in with Microsoft (1-click browser sign-in) to join servers and launch worlds");
            account.setIcon(DashboardTheme.icon("profile", 14));
        }
    }

    private void showAccountMenu(Component anchor) {
        JPopupMenu menu = new JPopupMenu();
        java.nio.file.Path dataDir = actions.dataDirectory();
        if (!savedAccounts.isEmpty()) {
            JMenuItem sectionHeader = new JMenuItem("Minecraft accounts (" + savedAccounts.size() + ")");
            sectionHeader.setEnabled(false);
            menu.add(sectionHeader);
            for (LauncherActions.AccountInfo acc : savedAccounts) {
                Icon head = PlayerAvatarCache.iconFor(acc.username, acc.uuid, false, 18, dataDir, true, this::updateAccountChip);
                String text = (acc.active ? "✓ " : "") + acc.username;
                JMenuItem item = new JMenuItem(text, head);
                item.putClientProperty("html.disable", Boolean.TRUE);
                if (acc.active) {
                    item.setFont(item.getFont().deriveFont(Font.BOLD));
                    item.setEnabled(false);
                } else {
                    item.addActionListener(e -> run("Switching to " + acc.username, () -> {
                        actions.selectAccount(acc.uuid);
                        return null;
                    }, ignored -> refreshSettings()));
                }
                menu.add(item);
            }
            {
                JMenu removeMenu = new JMenu("Remove saved account");
                removeMenu.setIcon(DashboardTheme.icon("delete", 12));
                for (LauncherActions.AccountInfo acc : savedAccounts) {
                    JMenuItem rem = new JMenuItem(acc.username);
                    rem.putClientProperty("html.disable", Boolean.TRUE);
                    rem.addActionListener(e -> run("Removing account " + acc.username, () -> {
                        actions.removeAccount(acc.uuid);
                        return null;
                    }, ignored -> refreshSettings()));
                    removeMenu.add(rem);
                }
                menu.add(removeMenu);
            }
            menu.addSeparator();
        } else {
            String label = loadedSettings != null && loadedSettings.account != null ? loadedSettings.account : "Not signed in";
            JMenuItem header = new JMenuItem(label);
            header.putClientProperty("html.disable", Boolean.TRUE);
            header.setEnabled(false);
            menu.add(header);
            menu.addSeparator();
        }
        menu.add(menuItem("+ Add Microsoft account…", "sign in", () -> promptSignInToPlay("add a Microsoft account", null)));
        if (isAccountAuthorized()) {
            menu.add(menuItem("Sign out all", "close", this::signOutMicrosoft));
        }
        menu.addSeparator();
        menu.add(menuItem("Account settings", "settings", () -> showPage("Settings")));
        if (anchor != null && anchor.isShowing()) menu.show(anchor, 0, anchor.getHeight());
        else showPage("Settings");
    }

    private void signOutMicrosoft() {
        run("Signing out", () -> { actions.signOut(); return null; }, ignored -> {
            savedAccounts = Collections.emptyList();
            refreshSettings();
            status.setText("Signed out of Microsoft account.");
        });
    }

    private String describeAdaptedVersions(ProfileInfo parent) {
        if (parent == null || parent.name == null) return "";
        String prefix = parent.name + ADAPTED_MARKER;
        List<String> versions = new ArrayList<>();
        for (ProfileInfo p : profiles) {
            if (p.name != null && p.name.startsWith(prefix) && p.name.endsWith("]")
                    && p.loader.equalsIgnoreCase(parent.loader)) {
                versions.add(p.gameVersion);
            }
        }
        return String.join(", ", versions);
    }

    private void requireSignedIn(String actionDescription, Runnable onAuthorized) {
        if (isAccountAuthorized()) {
            onAuthorized.run();
            return;
        }
        promptSignInToPlay(actionDescription, onAuthorized);
    }

    private void promptSignInToPlay(String actionDescription, Runnable onAuthorized) {
        MicrosoftSignInDialog dialog = new MicrosoftSignInDialog(
                SwingUtilities.getWindowAncestor(this),
                actionDescription,
                rememberAccount.isSelected(),
                (remember, useDeviceCode, onInstruction) -> {
                    SettingsInfo toSave = new SettingsInfo();
                    SwingUtilities.invokeAndWait(() -> {
                        rememberAccount.setSelected(remember);
                        SettingsInfo form = settingsFromForm();
                        toSave.java8 = form.java8; toSave.java17 = form.java17; toSave.java21 = form.java21;
                        toSave.javaPaths = form.javaPaths; toSave.defaultProfile = form.defaultProfile;
                        toSave.port = form.port; toSave.upnp = form.upnp; toSave.rememberAccount = remember;
                        toSave.fullscreen = form.fullscreen; toSave.keepConfigs = form.keepConfigs;
                        toSave.maxMemoryMb = form.maxMemoryMb; toSave.jvmArgs = form.jvmArgs;
                        toSave.windowWidth = form.windowWidth; toSave.windowHeight = form.windowHeight;
                        toSave.onLaunchBehavior = form.onLaunchBehavior;
                        toSave.autoCheckUpdates = form.autoCheckUpdates;
                        toSave.showConsoleOnCrash = form.showConsoleOnCrash;
                        toSave.account = form.account;
                    });
                    actions.saveSettings(toSave);
                    actions.signInMicrosoft(onInstruction, useDeviceCode);
                },
                this::openLink);
        signInDialog = dialog;
        dialog.setVisible(true);
        signInDialog = null;
        if (!dialog.isSucceeded()) return;

        rememberAccount.setSelected(dialog.isRememberSelected());
        run("Refreshing Microsoft account", () -> {
            SettingsInfo s = actions.settings();
            List<LauncherActions.AccountInfo> accs = Collections.emptyList();
            try { accs = actions.accounts(); } catch (Exception ignored) { }
            return new Object[]{s, accs};
        }, result -> {
            @SuppressWarnings("unchecked")
            List<LauncherActions.AccountInfo> accs = (List<LauncherActions.AccountInfo>) result[1];
            savedAccounts = accs == null ? Collections.emptyList() : accs;
            showSettings((SettingsInfo) result[0]);
            if (isAccountAuthorized() && onAuthorized != null) onAuthorized.run();
        });
    }

    private SettingsInfo settingsFromForm() {
        SettingsInfo settings = new SettingsInfo();
        settings.java8 = java8.getText().trim();
        settings.java17 = java17.getText().trim();
        settings.java21 = java21.getText().trim();
        if (!settings.java8.isEmpty()) settings.javaPaths.put(8, settings.java8);
        if (!settings.java17.isEmpty()) settings.javaPaths.put(17, settings.java17);
        if (!settings.java21.isEmpty()) settings.javaPaths.put(21, settings.java21);
        for (String entry : extraJava.getText().split(";")) {
            if (entry.trim().isEmpty()) continue;
            String[] pair = entry.trim().split("=", 2);
            try {
                int major = Integer.parseInt(pair[0].trim());
                if (major < 1 || pair.length != 2 || pair[1].trim().isEmpty()) throw new IllegalArgumentException();
                settings.javaPaths.put(major, pair[1].trim());
            } catch (RuntimeException e) {
                throw new IllegalArgumentException("Other runtimes must use major=path, separated by semicolons.");
            }
        }
        ProfileInfo profile = (ProfileInfo) defaultProfile.getSelectedItem();
        settings.defaultProfile = profile == null ? "" : profile.id;
        settings.port = (Integer) port.getValue();
        settings.upnp = upnp.isSelected();
        settings.rememberAccount = rememberAccount.isSelected();
        settings.fullscreen = fullscreen.isSelected();
        settings.keepConfigs = keepConfigs.isSelected();
        settings.maxMemoryMb = memorySlider.getValue();
        settings.jvmArgs = jvmArgsField.getText().trim();
        settings.windowWidth = (Integer) windowWidthSpinner.getValue();
        settings.windowHeight = (Integer) windowHeightSpinner.getValue();
        settings.onLaunchBehavior = String.valueOf(onLaunchBehavior.getSelectedItem());
        settings.autoCheckUpdates = autoCheckUpdates.isSelected();
        settings.showConsoleOnCrash = showConsoleOnCrash.isSelected();
        settings.account = account.getText();
        return settings;
    }

    private void updateMemoryLabel(int mb) {
        memoryValueLabel.setText(String.format(Locale.ROOT, "%d MB (%.1f GB)", mb, mb / 1024.0));
    }

    private void syncResolutionEnabled() {
        boolean custom = !fullscreen.isSelected();
        windowWidthSpinner.setEnabled(custom);
        windowHeightSpinner.setEnabled(custom);
    }

    private void clearLauncherCache() {
        java.nio.file.Path dataDir = actions.dataDirectory();
        if (dataDir == null) { status.setText("No launcher cache directory configured in preview mode."); return; }
        java.nio.file.Path cache = dataDir.resolve("cache/tmp");
        run("Clearing temporary cache", () -> {
            if (!java.nio.file.Files.isDirectory(cache)) return 0;
            int removed = 0;
            try (java.util.stream.Stream<java.nio.file.Path> walk = java.nio.file.Files.walk(cache)) {
                List<java.nio.file.Path> paths = walk.sorted(Comparator.reverseOrder()).collect(java.util.stream.Collectors.toList());
                for (java.nio.file.Path p : paths) {
                    if (!p.equals(cache) && java.nio.file.Files.deleteIfExists(p)) removed++;
                }
            }
            return removed;
        }, count -> status.setText("Cleared " + count + " cached temporary file" + (count == 1 ? "" : "s") + "."));
    }

    private void resetUiPreferences() {
        try {
            java.util.prefs.Preferences.userNodeForPackage(DashboardPanel.class).clear();
            java.util.prefs.Preferences.userNodeForPackage(MainWindow.class).clear();
            status.setText("UI layout, filters, and window bounds reset to defaults.");
        } catch (Exception e) {
            error(e);
        }
    }

    private void saveSettings() {
        try {
            SettingsInfo settings = settingsFromForm();
            run("Saving settings", () -> { actions.saveSettings(settings); return settings; }, this::showSettings);
        } catch (IllegalArgumentException e) { error(e); }
    }

    // =========================================================================
    // BACKGROUND EXECUTION & PROGRESS TRACKING
    // =========================================================================

    private <T> void run(String description, Callable<T> work, Consumer<T> success) {
        if (closed.get()) return;
        int active = running.incrementAndGet();
        if (active == 1) { sourceUrl.setVisible(false); setActivity(description + "…"); }
        if (active == 1 && activeDownloads == 0) { overall.start(); operationFailed = false; progress.setValue(overall.value()); progressClock.start(); }
        updateProgressVisual(true);
        progress.setVisible(true);
        try {
            workers.submit(() -> {
                try {
                    T result = work.call();
                    SwingUtilities.invokeLater(() -> {
                        if (closed.get()) return;
                        String before = status.getText();
                        try { success.accept(result); }
                        finally {
                            finishOperation();
                            if (running.get() == 0 && Objects.equals(before, status.getText())) setActivity(description + " complete");
                        }
                    });
                } catch (Exception e) {
                    SwingUtilities.invokeLater(() -> {
                        if (closed.get()) return;
                        operationFailed = true;
                        finishOperation();
                        setActivity(description + " failed: " + message(e));
                        error(e);
                    });
                }
            });
        } catch (RejectedExecutionException ignored) { finishOperation(); }
    }

    private void finishOperation() {
        if (running.decrementAndGet() <= 0 && activeDownloads == 0) {
            progressClock.stop();
            if (!operationFailed) progress.setValue(overall.complete());
            updateProgressVisual(false);
        }
    }

    private void receiveProgress(String message) {
        if (message == null || message.trim().isEmpty()) return;
        SwingUtilities.invokeLater(() -> {
            if (closed.get()) return;
            setActivity(message);
            java.util.regex.Matcher url = java.util.regex.Pattern.compile("https?://[^\\s<>]+", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(message);
            if (url.find()) { sourceUrl.setText(url.group()); sourceUrl.setCaretPosition(0); sourceUrl.setVisible(true); revalidate(); }
        });
    }

    private void receiveDownloadProgress(DownloadProgress.Event event) {
        SwingUtilities.invokeLater(() -> {
            if (closed.get()) return;
            int before = activeDownloads;
            activeDownloads = event.activeTransfers;
            if (before == 0 && activeDownloads > 0 && running.get() == 0) {
                overall.start(); operationFailed = false; progress.setValue(overall.value()); progressClock.start();
                updateProgressVisual(true);
            }
            String label = event.message + (event.complete ? " — complete" : event.finished ? " — stopped" : "");
            if (!Objects.equals(status.getText(), label)) setActivity(label);
            if (event.sourceUrl != null && !event.sourceUrl.isEmpty()) {
                if (!Objects.equals(sourceUrl.getText(), event.sourceUrl)) activity.append("Source: " + event.sourceUrl + "\n");
                sourceUrl.setText(event.sourceUrl);
                sourceUrl.setCaretPosition(0);
                sourceUrl.setVisible(true);
            }
            boolean measured = event.totalBytes > 0 && event.downloadedBytes >= 0;
            if (measured) {
                int percent = (int) Math.min(100, 100.0 * event.downloadedBytes / event.totalBytes);
                progress.setToolTipText("Overall progress is estimated. Current file: " + percent + "% · " + readableSize(event.downloadedBytes) + " / " + readableSize(event.totalBytes));
            }
            if (event.finished && !event.complete && running.get() == 0) operationFailed = true;
            if (event.finished && running.get() == 0 && activeDownloads == 0) {
                progressClock.stop();
                if (!operationFailed) progress.setValue(overall.complete());
                updateProgressVisual(false);
            }
            revalidate();
        });
    }

    private void receiveProgressValue(Integer percent) {
        SwingUtilities.invokeLater(() -> {
            if (closed.get() || running.get() == 0) return;
            if (percent != null && percent >= 0 && percent <= 100) {
                progress.setToolTipText("Overall progress is estimated. Current step: " + percent + "%");
            }
        });
    }

    private void setActivity(String message) {
        status.setText(message);
        status.setToolTipText(message);
        activity.append(message + "\n");
        if (activity.getDocument().getLength() > 100000) activity.setText(activity.getText().substring(activity.getText().length() - 80000));
    }

    // =========================================================================
    // UI HELPERS
    // =========================================================================

    private void restoreUiPreferences() {
        if (!persistUiState) return;
        restoringPrefs = true;
        try {
            java.util.prefs.Preferences prefs = java.util.prefs.Preferences.userNodeForPackage(DashboardPanel.class);
            if (prefs.getBoolean("servers.list", false)) serverViewMode.doClick();
            if (prefs.getBoolean("worlds.list", false)) worldViewMode.doClick();
            if (prefs.getBoolean("profiles.list", false)) profileViewMode.doClick();
            if (prefs.getBoolean("profiles.guide.hidden", false) && profileGuideBanner != null) {
                profileGuideBanner.setVisible(false);
            }
            restoreComboSelection(serverFilter, prefs.get("servers.filter", ""));
            restoreComboSelection(serverSort, prefs.get("servers.sort", ""));
            reverseServerSort.setSelected(prefs.getBoolean("servers.reverse", false));
            restoreComboSelection(worldFilter, prefs.get("worlds.filter", ""));
            restoreComboSelection(worldSort, prefs.get("worlds.sort", ""));
            reverseWorldSort.setSelected(prefs.getBoolean("worlds.reverse", false));
            restoreComboSelection(typeFilter, prefs.get("profiles.filter", ""));
            savedServerProfileId = prefs.get("servers.profile", "");
            savedWorldProfileId = prefs.get("worlds.profile", "");
            String savedManagerTab = prefs.get("manager.tab", "");
            if (!savedManagerTab.isEmpty() && managerTabButtons.containsKey(savedManagerTab)) {
                showManagerSubTab(savedManagerTab);
            }
            String savedPage = prefs.get("page.active", "");
            if (!savedPage.isEmpty() && navigationButtons.containsKey(savedPage)) {
                showPage(savedPage);
                if ("Discover".equals(savedPage) && discoverPanel != null) discoverPanel.onActivated();
            }
        } catch (RuntimeException ignored) {
        } finally {
            restoringPrefs = false;
        }
    }

    private static void restoreComboSelection(JComboBox<String> combo, String value) {
        if (value == null || value.isEmpty()) return;
        for (int i = 0; i < combo.getItemCount(); i++) {
            if (value.equals(combo.getItemAt(i))) { combo.setSelectedIndex(i); return; }
        }
    }

    private void saveBoolPref(String key, boolean value) {
        if (!persistUiState || restoringPrefs) return;
        try {
            java.util.prefs.Preferences.userNodeForPackage(DashboardPanel.class).putBoolean(key, value);
        } catch (RuntimeException ignored) { }
    }

    private void saveStrPref(String key, String value) {
        if (!persistUiState || restoringPrefs) return;
        try {
            java.util.prefs.Preferences.userNodeForPackage(DashboardPanel.class).put(key, value == null ? "" : value);
        } catch (RuntimeException ignored) { }
    }

    private void installKeyboardShortcuts() {
        int menuMask = java.awt.event.InputEvent.CTRL_DOWN_MASK;
        if (!GraphicsEnvironment.isHeadless()) {
            try { menuMask = Toolkit.getDefaultToolkit().getMenuShortcutKeyMask(); } catch (HeadlessException ignored) { }
        }
        InputMap im = getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT);
        ActionMap am = getActionMap();

        im.put(KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_F, menuMask), "focus-search");
        am.put("focus-search", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent e) {
                if ("Discover".equals(currentPage) && discoverPanel != null) {
                    discoverPanel.focusSearch();
                    return;
                }
                JTextField target = "Worlds".equals(currentPage) ? worldSearch
                        : "Profiles".equals(currentPage) ? profileSearch
                        : "Server Browser".equals(currentPage) ? serverSearch : null;
                if (target != null && target.isShowing()) { target.requestFocusInWindow(); target.selectAll(); }
            }
        });

        im.put(KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_F5, 0), "refresh-active-page");
        am.put("refresh-active-page", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent e) {
                if ("Server Browser".equals(currentPage)) refreshServers();
                else if ("Worlds".equals(currentPage)) refreshWorlds();
                else if ("Discover".equals(currentPage) && discoverPanel != null) discoverPanel.refreshDiscover();
                else if ("Profiles".equals(currentPage)) refreshProfiles();
                else if ("Server Manager".equals(currentPage) && managedWorldPanel != null) managedWorldPanel.refresh();
                else if ("Settings".equals(currentPage)) refreshSettings();
            }
        });

        String[] pageOrder = {"Server Browser", "Worlds", "Discover", "Profiles", "Server Manager", "Settings"};
        for (int i = 0; i < pageOrder.length; i++) {
            final String name = pageOrder[i];
            im.put(KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_1 + i, java.awt.event.InputEvent.ALT_DOWN_MASK), "nav-" + i);
            am.put("nav-" + i, new AbstractAction() {
                @Override public void actionPerformed(ActionEvent e) {
                    showPage(name);
                    if ("Worlds".equals(name)) refreshWorlds();
                    if ("Discover".equals(name) && discoverPanel != null) discoverPanel.onActivated();
                }
            });
        }

        for (JTextField field : new JTextField[]{serverSearch, worldSearch, profileSearch}) {
            field.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ESCAPE, 0), "clear-search");
            field.getActionMap().put("clear-search", new AbstractAction() {
                @Override public void actionPerformed(ActionEvent e) { field.setText(""); }
            });
        }
    }

    private JPanel emptyStateBox(JLabel label, JButton clearButton) {
        DashboardTheme.tint(label, false);
        JPanel box = DashboardTheme.transparent(new FlowLayout(FlowLayout.CENTER, 8, 28));
        box.add(label);
        clearButton.setVisible(false);
        box.add(clearButton);
        return box;
    }

    private JLabel clickableGuideBadge(String text, Color bg, Color fg, String filterItem) {
        JLabel badge = DashboardTheme.badge(text, bg, fg);
        badge.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        badge.setToolTipText("Click to filter by " + filterItem);
        badge.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                if (!SwingUtilities.isLeftMouseButton(e)) return;
                Object current = typeFilter.getSelectedItem();
                typeFilter.setSelectedItem(filterItem.equals(current) ? "All profiles" : filterItem);
            }
        });
        return badge;
    }

    private JPanel createViewModeSwitch(JToggleButton gridBtn, JToggleButton listBtn, String listButtonName, Consumer<Boolean> onListMode) {
        ButtonGroup group = new ButtonGroup();
        styleMicroToggle(gridBtn, "grid", "Icon grid view");
        styleMicroToggle(listBtn, "list", "List view");
        listBtn.setName(listButtonName);
        gridBtn.setSelected(true);
        gridBtn.addActionListener(e -> onListMode.accept(false));
        listBtn.addActionListener(e -> onListMode.accept(true));
        group.add(gridBtn);
        group.add(listBtn);
        JPanel pair = DashboardTheme.transparent(new FlowLayout(FlowLayout.LEFT, 2, 0));
        pair.add(gridBtn);
        pair.add(listBtn);
        return pair;
    }

    private static void styleMicroToggle(JToggleButton btn, String iconKey, String tooltip) {
        btn.setIcon(DashboardTheme.icon(iconKey, 13));
        btn.setToolTipText(tooltip);
        btn.getAccessibleContext().setAccessibleName(tooltip);
        btn.setMargin(new Insets(0, 0, 0, 0));
        btn.setPreferredSize(new Dimension(26, 24));
        btn.setFocusPainted(false);
        btn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        DashboardTheme.segment(btn);
    }

    private static JButton compactActionButton(String text, String iconKey, Runnable action) {
        JButton b = new JButton(text, DashboardTheme.icon(iconKey, 12));
        DashboardTheme.compact(b);
        b.setToolTipText(text);
        b.getAccessibleContext().setAccessibleName(text);
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        b.addActionListener(e -> action.run());
        return b;
    }

    private static JButton primaryCompactButton(String text, String iconKey, Runnable action) {
        return DashboardTheme.primary(compactActionButton(text, iconKey, action));
    }

    private static JButton microIconButton(String tooltip, String iconKey, Runnable action) {
        JButton b = new JButton(DashboardTheme.icon(iconKey, 13));
        b.setToolTipText(tooltip);
        b.getAccessibleContext().setAccessibleName(tooltip);
        b.setMargin(new Insets(0, 0, 0, 0));
        b.setPreferredSize(new Dimension(26, 24));
        b.setFocusPainted(false);
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        b.addActionListener(e -> action.run());
        return b;
    }

    private static JButton compactLinkButton(String text, Runnable action) {
        JButton b = new JButton(text);
        b.setFont(b.getFont().deriveFont(11f));
        b.setMargin(new Insets(1, 6, 1, 6));
        b.setPreferredSize(new Dimension(b.getPreferredSize().width, 22));
        b.setFocusPainted(false);
        b.setToolTipText("Open " + text);
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        b.addActionListener(e -> action.run());
        return b;
    }

    private static JMenuItem menuItem(String text, String iconKey, Runnable action) {
        JMenuItem item = new JMenuItem(text, DashboardTheme.icon(iconKey, 13));
        item.addActionListener(e -> action.run());
        return item;
    }

    private static JLabel mutedMicroLabel(String text) {
        JLabel label = new JLabel(text);
        label.putClientProperty("html.disable", Boolean.TRUE);
        label.setFont(label.getFont().deriveFont(11f));
        DashboardTheme.tint(label, false);
        return label;
    }

    private static void addDocumentListener(JTextField field, Runnable onChange) {
        field.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            public void insertUpdate(javax.swing.event.DocumentEvent e) { onChange.run(); }
            public void removeUpdate(javax.swing.event.DocumentEvent e) { onChange.run(); }
            public void changedUpdate(javax.swing.event.DocumentEvent e) { onChange.run(); }
        });
    }

    private void openFolder(String directory) {
        run("Opening folder", () -> {
            if (!Desktop.isDesktopSupported()) throw new UnsupportedOperationException("Opening folders is unavailable on this system.");
            Desktop.getDesktop().open(new File(directory));
            return null;
        }, ignored -> {});
    }

    private void openLink(String url) {
        run("Opening mod downloads", () -> {
            if (!Desktop.isDesktopSupported()) throw new UnsupportedOperationException("Open " + url + " in your browser.");
            Desktop.getDesktop().browse(java.net.URI.create(url));
            return null;
        }, ignored -> {});
    }

    private void openEula() {
        run("Opening Minecraft EULA", () -> {
            if (!Desktop.isDesktopSupported()) throw new UnsupportedOperationException("Open https://aka.ms/MinecraftEULA in your browser.");
            Desktop.getDesktop().browse(java.net.URI.create("https://aka.ms/MinecraftEULA"));
            return null;
        }, ignored -> {});
    }

    private void error(Exception e) {
        String msg = message(e);
        JTextArea text = textArea(8);
        text.setText(msg);
        text.setCaretPosition(0);
        JScrollPane scroll = new JScrollPane(text);
        scroll.setPreferredSize(new Dimension(540, 210));
        Object[] options = {"OK", "Copy summary & Open Discord"};
        int choice = JOptionPane.showOptionDialog(this, scroll, "Could not complete action",
                JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null, options, options[0]);
        if (choice == 1) {
            DiscordSupportHelper.copySummaryAndOpenDiscord(this, "Action failed", msg + "\n" + activity.getText());
        }
    }
    private static String message(Exception e) { return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(); }

    private void information(String title, String message) {
        JTextArea text = textArea(9);
        text.setText(message);
        text.setCaretPosition(0);
        JScrollPane scroll = new JScrollPane(text);
        scroll.setPreferredSize(new Dimension(560, 240));
        JOptionPane.showMessageDialog(this, scroll, title, JOptionPane.INFORMATION_MESSAGE);
    }

    private boolean confirm(String title, String message) {
        return JOptionPane.showConfirmDialog(this, message, title, JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE) == JOptionPane.OK_OPTION;
    }

    private boolean confirmText(String title, String message) {
        JTextArea text = textArea(12);
        text.setText(message);
        JScrollPane scroll = new JScrollPane(text);
        scroll.setPreferredSize(new Dimension(640, 340));
        return JOptionPane.showConfirmDialog(this, scroll, title, JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE) == JOptionPane.OK_OPTION;
    }

    private boolean form(String title, JPanel fields) {
        fields.setPreferredSize(new Dimension(520, Math.max(150, fields.getPreferredSize().height)));
        return JOptionPane.showConfirmDialog(this, fields, title, JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION;
    }

    private boolean required(JTextField... fields) {
        for (JTextField field : fields) {
            if (field.getText().trim().isEmpty()) { information("Missing details", "Complete all required fields before continuing."); return false; }
        }
        return true;
    }

    private static JComboBox<String> loaders(String selected) {
        JComboBox<String> result = new JComboBox<>(new String[]{"VANILLA", "FABRIC", "QUILT", "FORGE", "NEOFORGE", "PAPER", "SPIGOT", "PURPUR", "MOHIST", "ARCLIGHT", "SPONGE"});
        result.setSelectedItem(selected);
        return result;
    }

    private static JLabel section(String title) {
        JLabel label = new JLabel(title);
        label.setFont(label.getFont().deriveFont(Font.BOLD, 14f));
        label.setBorder(new EmptyBorder(0, 0, 6, 0));
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        return label;
    }

    private static JPanel page(String title, String description) {
        JPanel page = DashboardTheme.transparent(new BorderLayout(0, 6));
        page.setName("page-" + title);
        page.getAccessibleContext().setAccessibleName(title);
        page.getAccessibleContext().setAccessibleDescription(description);
        return page;
    }

    private static JPanel toolbar(JComponent... components) {
        JPanel panel = DashboardTheme.transparent(new WrapLayout(FlowLayout.LEFT, 4, 2));
        for (JComponent component : components) panel.add(component);
        panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        return panel;
    }

    private static JButton button(String text, Runnable action) {
        JButton button = new JButton(text, DashboardTheme.icon("Add server".equals(text) ? "favorite" : text, 13));
        button.setToolTipText(text);
        button.getAccessibleContext().setAccessibleName(text);
        button.setMargin(new Insets(4, 9, 4, 9));
        button.addActionListener(e -> action.run());
        return button;
    }

    private static JTextArea textArea(int rows) {
        JTextArea area = new JTextArea(rows, 28);
        area.setEditable(false);
        area.setOpaque(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setFont(UIManager.getFont("Label.font"));
        return area;
    }

    private static DefaultTableModel model(String... columns) {
        return new DefaultTableModel(columns, 0) {
            @Override public boolean isCellEditable(int row, int column) { return false; }
        };
    }

    private static JTable table(DefaultTableModel model) {
        JTable table = new JTable(model);
        table.setRowHeight(30);
        table.setFillsViewportHeight(true);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setAutoCreateRowSorter(true);
        table.getTableHeader().setReorderingAllowed(false);
        javax.swing.table.DefaultTableCellRenderer text = new javax.swing.table.DefaultTableCellRenderer();
        text.putClientProperty("html.disable", Boolean.TRUE);
        table.setDefaultRenderer(Object.class, text);
        return table;
    }

    private static JScrollPane tableScroll(JTable table) {
        JScrollPane scroll = DashboardTheme.scroll(table);
        scroll.setColumnHeaderView(table.getTableHeader());
        return scroll;
    }

    private static JPanel fields(Object... fields) {
        JPanel panel = DashboardTheme.transparent(new GridBagLayout());
        panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        for (int i = 0; i < fields.length; i += 2) {
            GridBagConstraints label = new GridBagConstraints();
            label.gridx = 0; label.gridy = i / 2; label.anchor = GridBagConstraints.WEST; label.insets = new Insets(4, 0, 4, 12);
            panel.add(new JLabel(String.valueOf(fields[i])), label);
            GridBagConstraints value = new GridBagConstraints();
            value.gridx = 1; value.gridy = i / 2; value.weightx = 1; value.fill = GridBagConstraints.HORIZONTAL; value.insets = new Insets(4, 0, 4, 0);
            panel.add((Component) fields[i + 1], value);
        }
        panel.setMaximumSize(new Dimension(Integer.MAX_VALUE, panel.getPreferredSize().height + 14));
        return panel;
    }

    static final class WrapLayout extends FlowLayout {
        private int lastWidth = -1;
        WrapLayout(int align, int hgap, int vgap) { super(align, hgap, vgap); }
        @Override public void layoutContainer(Container target) {
            super.layoutContainer(target);
            if (lastWidth != target.getWidth()) {
                lastWidth = target.getWidth();
                if (target.getParent() instanceof JComponent) ((JComponent) target.getParent()).revalidate();
            }
        }
        @Override public Dimension preferredLayoutSize(Container target) {
            int width = target.getWidth();
            if (width <= 0) return super.preferredLayoutSize(target);
            Insets inset = target.getInsets();
            int available = width - inset.left - inset.right - getHgap() * 2;
            int rowWidth = 0, rowHeight = 0, height = getVgap() * 2, maxWidth = 0;
            for (Component child : target.getComponents()) {
                if (!child.isVisible()) continue;
                Dimension size = child.getPreferredSize();
                if (rowWidth > 0 && rowWidth + getHgap() + size.width > available) {
                    height += rowHeight + getVgap();
                    maxWidth = Math.max(maxWidth, rowWidth);
                    rowWidth = 0;
                    rowHeight = 0;
                }
                rowWidth += (rowWidth == 0 ? 0 : getHgap()) + size.width;
                rowHeight = Math.max(rowHeight, size.height);
            }
            return new Dimension(Math.max(maxWidth, rowWidth) + inset.left + inset.right + getHgap() * 2, height + rowHeight + inset.top + inset.bottom);
        }
    }

    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        workers.shutdownNow();
        progressClock.stop();
        if (launchChoices != null) launchChoices.close();
        if (launchDialog != null) launchDialog.dispose();
        if (managedWorldPanel != null) managedWorldPanel.close();
        if (configEditorPanel != null) configEditorPanel.close();
        if (legacyServerPanel != null) legacyServerPanel.close();
        if (profilePackPanel != null) profilePackPanel.close();
        if (profileScreenshots != null) profileScreenshots.close();
        if (discoverPanel != null) discoverPanel.close();
        progress.setIndeterminate(false);
        progress.setVisible(false);
        actions.onProgress(null);
        actions.onProgressValue(null);
        try { downloadSubscription.close(); } catch (Exception ignored) { }
        if (console != null) console.close();
        if (signInDialog != null) signInDialog.dispose();
    }
}
