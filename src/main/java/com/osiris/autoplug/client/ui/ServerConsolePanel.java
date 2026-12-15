/* Copyright (c) 2022-2026 Osiris-Team. Licensed under the MIT License. */
package com.osiris.autoplug.client.ui;

import com.osiris.autoplug.client.Server;
import com.osiris.autoplug.client.console.Commands;
import com.osiris.autoplug.client.utils.io.AsyncInputStream;
import com.osiris.jlib.events.MessageEvent;
import com.osiris.jlib.logger.AL;
import com.osiris.jlib.logger.Message;
import com.osiris.jlib.logger.MessageFormatter;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.*;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.prefs.Preferences;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Next-generation server-owner terminal console:
 * true ANSI & Minecraft § color rendering, semantic log highlighting, live crash/problem diagnostics
 * with 1-click fixes, live online-player tracking with 1-click moderation, saved custom command snippets,
 * multi-match Tab-completion cycling, debounced log search, toggleable line wrap, and the full
 * AutoPlug Tasks & System deck integrated directly into the Console tab.
 */
public class ServerConsolePanel extends JPanel implements AutoCloseable {
    private static final int MAX_BUFFER_LINES = 2500;
    private static final Color TERM_BG = new Color(0x0A0F1A);
    private static final Color TERM_SURFACE = new Color(0x111827);
    private static final Color TERM_BORDER = new Color(0x1F2A3E);
    private static final Color TERM_FG = new Color(0xE2E8F0);
    private static final Color TERM_MUTED = new Color(0x64748B);
    private static final Color TERM_CYAN = new Color(0x38BDF8);
    private static final Color TERM_BLUE = new Color(0x60A5FA);
    private static final Color TERM_GREEN = new Color(0x34D399);
    private static final Color TERM_AMBER = new Color(0xFBBF24);
    private static final Color TERM_RED = new Color(0xF87171);
    private static final Color TERM_PURPLE = new Color(0xC084FC);
    private static final Color TERM_ORANGE = new Color(0xFB923C);
    private static final Color SEARCH_HIGHLIGHT = new Color(0x854D0E);

    private static final Pattern ANSI_OR_MC = Pattern.compile("\\u001B\\[([0-9;]*)m|§([0-9a-fklmnorA-FKLMNOR])");
    private static final Pattern TIMESTAMP_TAG = Pattern.compile("^(\\[?\\d{2}:\\d{2}:\\d{2}[^\\]]*\\]?)\\s*");
    private static final Pattern BRACKET_TAG = Pattern.compile("^(\\[[^\\]]{1,42}\\])\\s*");
    private static final Pattern PLAYER_JOIN = Pattern.compile("\\b([A-Za-z0-9_]{3,16})\\s+joined the game\\b");
    private static final Pattern PLAYER_LEAVE = Pattern.compile("\\b([A-Za-z0-9_]{3,16})\\s+(?:left the game|lost connection)\\b");

    static final List<String> KNOWN_COMMANDS = Arrays.asList(
            ".start", ".stop", ".stop both", ".restart", ".kill", ".backup", ".run tasks",
            ".check", ".check server", ".check plugins", ".check mods", ".check java",
            ".con info", ".con reload", ".ssh start", ".ssh stop", ".ssh restart",
            ".server info", ".find java", ".env info", ".ping", ".help",
            ".install plugin ", ".install mod ",
            "save-all", "list", "tps", "say ", "whitelist on", "whitelist off", "whitelist add ",
            "op ", "deop ", "kick ", "ban ", "pardon ", "time set day", "time set night",
            "weather clear", "gamemode survival ", "gamemode creative ", "difficulty ", "gamerule ", "plugins"
    );

    enum LogLevel { ALL, INFO, WARN, ERROR, AUTOPLUG }

    static final class LogEntry {
        final String raw;
        final String plain;
        final LogLevel level;
        final boolean isCommand;

        LogEntry(String raw, String plain, LogLevel level, boolean isCommand) {
            this.raw = raw;
            this.plain = plain;
            this.level = level;
            this.isCommand = isCommand;
        }
    }

    static final class StyledRun {
        final String text;
        final Color color;
        final boolean bold;
        StyledRun(String text, Color color, boolean bold) { this.text = text; this.color = color; this.bold = bold; }
    }

    static final class DiagnosticAlert {
        final String id;
        final String summary;
        final String actionLabel;
        final String commandOrSpecial;

        DiagnosticAlert(String id, String summary, String actionLabel, String commandOrSpecial) {
            this.id = id;
            this.summary = summary;
            this.actionLabel = actionLabel;
            this.commandOrSpecial = commandOrSpecial;
        }
    }

    // Legacy public fields preserved for full API/test compatibility
    public final JLabel labelConsole = new JLabel("Console");
    public final JTextArea txtConsole = new JTextArea();
    public final JTextField txtSendCommand = new JTextField();

    private final JToggleButton lineWrapToggle = new JToggleButton("Wrap", true);
    private final JTextPane terminalPane = new JTextPane() {
        @Override public boolean getScrollableTracksViewportWidth() {
            return lineWrapToggle.isSelected() || super.getScrollableTracksViewportWidth();
        }
    };
    private final StyledDocument terminalDoc = terminalPane.getStyledDocument();
    private final JScrollPane terminalScroll;
    private final JTextField searchField = new JTextField(12);
    private final JLabel statusPill = DashboardTheme.badge("○ Server Idle");
    private final JLabel ramPill = DashboardTheme.badge("AP — MB");
    private final JButton playersPill = new JButton("Players: 0");
    private final JToggleButton filterAll = new JToggleButton("All", true);
    private final JToggleButton filterInfo = new JToggleButton("INFO");
    private final JToggleButton filterWarn = new JToggleButton("WARN (0)");
    private final JToggleButton filterError = new JToggleButton("ERR (0)");
    private final JToggleButton filterAutoPlug = new JToggleButton("AutoPlug");
    private final JToggleButton autoScrollToggle = new JToggleButton("Follow", true);
    private final JToggleButton tasksDrawerToggle = new JToggleButton("Tasks", true);
    private final JPanel tasksDrawer;
    private final JPanel diagnosticBanner = DashboardTheme.chromeBar(new BorderLayout(8, 0));
    private final JLabel diagnosticText = new JLabel();
    private final JButton diagnosticActionBtn = new JButton();
    private final JLabel completionHint = new JLabel(" ");

    private final Deque<LogEntry> buffer = new ArrayDeque<>(MAX_BUFFER_LINES + 16);
    private final Set<String> onlinePlayers = new LinkedHashSet<>();
    private final List<String> customSnippets = new ArrayList<>();
    private final List<String> history = new ArrayList<>();
    private int historyIndex = -1;
    private String lastTabSeed = "";
    private int tabCycleIndex = -1;
    private boolean applyingTabCompletion;
    private int fontSize = 12;
    private int warnCount = 0;
    private int errorCount = 0;
    private long serverStartedAtMs = 0L;
    private DiagnosticAlert activeDiagnostic;
    private LogLevel activeFilter = LogLevel.ALL;
    private final String monoFontFamily;
    private final boolean liveAttached;
    private final boolean worldConsoleMode;
    private final Consumer<String> customCommandSink;
    private volatile boolean externalRunning;
    private final Consumer<String> folderOpener;
    private final Runnable openDiscoverCallback;

    private final ConcurrentLinkedQueue<String> pending = new ConcurrentLinkedQueue<>();
    private final AtomicInteger queued = new AtomicInteger();
    private final MessageEvent<Message> logListener = message -> append(MessageFormatter.formatForFile(message));
    private final Consumer<String> serverListener = this::append;
    private final ExecutorService commandExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "AutoPlug-ConsoleCommands");
        t.setDaemon(true);
        return t;
    });
    private final javax.swing.Timer timer;
    private final javax.swing.Timer searchDebounceTimer;
    private AsyncInputStream observed;
    private volatile boolean closed;

    public ServerConsolePanel(Container parent) {
        this(parent, true, null, null);
    }

    ServerConsolePanel(Container parent, boolean liveAttached, Consumer<String> folderOpener) {
        this(parent, liveAttached, folderOpener, null);
    }

    ServerConsolePanel(Container parent, boolean liveAttached, Consumer<String> folderOpener, Runnable openDiscoverCallback) {
        this(parent, liveAttached, false, null, folderOpener, openDiscoverCallback);
    }

    /** Creates a dedicated obsidian ANSI console wired to an Online World's isolated command sink (no duplicate local-server tasks deck). */
    static ServerConsolePanel forWorldConsole(Container parent, Consumer<String> commandSink, Runnable openDiscoverCallback) {
        return new ServerConsolePanel(parent, false, true, commandSink, null, openDiscoverCallback);
    }

    private ServerConsolePanel(Container parent, boolean liveAttached, boolean worldConsoleMode,
                               Consumer<String> customCommandSink, Consumer<String> folderOpener, Runnable openDiscoverCallback) {
        super(new BorderLayout(0, 5));
        this.liveAttached = liveAttached;
        this.worldConsoleMode = worldConsoleMode;
        this.customCommandSink = customCommandSink;
        this.folderOpener = folderOpener;
        this.openDiscoverCallback = openDiscoverCallback;
        this.monoFontFamily = detectBestMonoFont();
        loadCustomSnippets();
        setOpaque(false);
        setBorder(new EmptyBorder(2, 0, 0, 0));
        setName(worldConsoleMode ? "online-world-console" : "server-console-panel");

        searchDebounceTimer = new javax.swing.Timer(120, e -> rerenderDocument());
        searchDebounceTimer.setRepeats(false);

        // --- TOP STACK: Telemetry + Filter HUD + Collapsible Tasks & System Deck (hidden in Online World mode to avoid duplicate controls) ---
        JPanel northStack = DashboardTheme.transparent(new BorderLayout(0, 4));
        northStack.add(buildTelemetryHud(), BorderLayout.NORTH);
        tasksDrawer = buildTasksAndOwnerDeck();
        if (worldConsoleMode) {
            tasksDrawer.setVisible(false);
            tasksDrawerToggle.setSelected(false);
            tasksDrawerToggle.setVisible(false);
            ramPill.setVisible(false);
        }
        northStack.add(tasksDrawer, BorderLayout.CENTER);
        add(northStack, BorderLayout.NORTH);

        // --- CENTER: Obsidian Rich-Styled Terminal Pane ---
        terminalPane.setName("console-terminal");
        terminalPane.setEditable(false);
        terminalPane.setBackground(TERM_BG);
        terminalPane.setForeground(TERM_FG);
        terminalPane.setCaretColor(TERM_CYAN);
        terminalPane.setSelectionColor(new Color(0x1D4ED8));
        terminalPane.setSelectedTextColor(Color.WHITE);
        terminalPane.setFont(new Font(monoFontFamily, Font.PLAIN, fontSize));
        terminalPane.setBorder(new EmptyBorder(4, 8, 4, 8));
        applyCompactLineSpacing();

        terminalScroll = new JScrollPane(terminalPane);
        terminalScroll.getViewport().setBackground(TERM_BG);
        terminalScroll.setBorder(BorderFactory.createLineBorder(TERM_BORDER, 1, true));
        terminalScroll.getVerticalScrollBar().setUnitIncrement(22);
        add(terminalScroll, BorderLayout.CENTER);

        // --- SOUTH: Smart Diagnostic Banner + Next-Gen Prompt Bar ---
        JPanel southStack = DashboardTheme.transparent(new BorderLayout(0, 4));
        southStack.add(buildDiagnosticBanner(), BorderLayout.NORTH);
        southStack.add(buildPromptBar(), BorderLayout.SOUTH);
        add(southStack, BorderLayout.SOUTH);

        installGlobalShortcuts();

        if (liveAttached) {
            AL.actionsOnMessageEvent.add(logListener);
        }
        timer = new javax.swing.Timer(150, e -> {
            drain();
            updateTelemetry();
        });
        timer.start();
        updateTelemetry();
    }

    /** Refreshes HUD & diagnostic colors cleanly on live Light <-> Dark theme changes. */
    void updateThemeColors() {
        DashboardTheme.refreshColors(this);
        updateLevelCounters();
        updateTelemetry();
    }

    private JPanel buildTelemetryHud() {
        JPanel hud = DashboardTheme.chromeBar(new BorderLayout(6, 0));
        hud.setName("console-hud");

        JPanel left = DashboardTheme.transparent(new DashboardPanel.WrapLayout(FlowLayout.LEFT, 3, 0));
        statusPill.setName("console-server-status");
        ramPill.setName("console-ram-pill");
        ramPill.setToolTipText("AutoPlug JVM heap memory usage");
        left.add(statusPill);
        left.add(ramPill);

        playersPill.setName("console-players-pill");
        DashboardTheme.compact(playersPill);
        playersPill.setFont(playersPill.getFont().deriveFont(Font.BOLD, 10.5f));
        playersPill.setMargin(new Insets(1, 6, 1, 6));
        playersPill.setToolTipText("Live players detected in console — click for 1-click player actions");
        playersPill.addActionListener(e -> showPlayersMenu(playersPill));
        left.add(playersPill);

        ButtonGroup levelGroup = new ButtonGroup();
        configureLevelPill(filterAll, LogLevel.ALL, "console-filter-all", levelGroup);
        configureLevelPill(filterInfo, LogLevel.INFO, "console-filter-info", levelGroup);
        configureLevelPill(filterWarn, LogLevel.WARN, "console-filter-warn", levelGroup);
        configureLevelPill(filterError, LogLevel.ERROR, "console-filter-error", levelGroup);
        configureLevelPill(filterAutoPlug, LogLevel.AUTOPLUG, "console-filter-autoplug", levelGroup);
        left.add(filterAll);
        left.add(filterInfo);
        left.add(filterWarn);
        left.add(filterError);
        left.add(filterAutoPlug);
        hud.add(left, BorderLayout.CENTER);

        JPanel right = DashboardTheme.transparent(new FlowLayout(FlowLayout.RIGHT, 2, 0));
        searchField.setName("console-search");
        DashboardTheme.compact(searchField);
        searchField.setPreferredSize(new Dimension(96, 23));
        searchField.putClientProperty("JTextField.placeholderText", "Search…");
        searchField.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) { searchDebounceTimer.restart(); }
            public void removeUpdate(DocumentEvent e) { searchDebounceTimer.restart(); }
            public void changedUpdate(DocumentEvent e) { searchDebounceTimer.restart(); }
        });
        right.add(searchField);

        DashboardTheme.segment(tasksDrawerToggle);
        tasksDrawerToggle.setName("console-tasks-toggle");
        tasksDrawerToggle.setMargin(new Insets(1, 5, 1, 5));
        tasksDrawerToggle.setToolTipText("Show or hide all AutoPlug Tasks & System controls");
        tasksDrawerToggle.addActionListener(e -> {
            tasksDrawer.setVisible(tasksDrawerToggle.isSelected());
            revalidate();
        });
        right.add(tasksDrawerToggle);

        DashboardTheme.segment(lineWrapToggle);
        lineWrapToggle.setName("console-wrap-toggle");
        lineWrapToggle.setMargin(new Insets(1, 5, 1, 5));
        lineWrapToggle.setToolTipText("Toggle soft line wrapping for long stack traces");
        lineWrapToggle.addActionListener(e -> { terminalPane.revalidate(); terminalPane.repaint(); });
        right.add(lineWrapToggle);

        DashboardTheme.segment(autoScrollToggle);
        autoScrollToggle.setMargin(new Insets(1, 5, 1, 5));
        autoScrollToggle.setToolTipText("Auto-scroll to latest log lines");
        right.add(autoScrollToggle);

        if (worldConsoleMode) {
            JButton[] macrosBtn = new JButton[1];
            macrosBtn[0] = deckMenuBtn("Owner Macros ▾", "play", () -> showOwnerMacrosMenu(macrosBtn[0]));
            macrosBtn[0].setName("world-owner-macros");
            right.add(macrosBtn[0]);
        }
        right.add(microToolBtn("A-", "Smaller terminal font", () -> adjustFont(-1)));
        right.add(microToolBtn("A+", "Larger terminal font", () -> adjustFont(1)));
        right.add(microIconToolBtn("Copy log", "copy", this::copyVisibleLog));
        right.add(microIconToolBtn("Export .log", "save", this::exportLog));
        right.add(microIconToolBtn("Get help on AutoPlug Discord", "help", () ->
                DiscordSupportHelper.copySummaryAndOpenDiscord(this, "AutoPlug Server Console", txtConsole.getText())));
        right.add(microIconToolBtn("Clear console (Ctrl+L)", "delete", this::clearConsole));
        hud.add(right, BorderLayout.EAST);
        return hud;
    }

    private JPanel buildDiagnosticBanner() {
        diagnosticBanner.setName("console-diagnostic-banner");
        diagnosticBanner.setVisible(false);

        diagnosticText.setName("console-diagnostic-text");
        diagnosticText.putClientProperty("html.disable", Boolean.TRUE);
        diagnosticText.setFont(diagnosticText.getFont().deriveFont(Font.BOLD, 11f));
        diagnosticText.setForeground(TERM_AMBER);
        diagnosticBanner.add(diagnosticText, BorderLayout.CENTER);

        JPanel right = DashboardTheme.transparent(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        diagnosticActionBtn.setName("console-diagnostic-action");
        DashboardTheme.compact(diagnosticActionBtn);
        DashboardTheme.primary(diagnosticActionBtn);
        diagnosticActionBtn.addActionListener(e -> runDiagnosticFix());
        right.add(diagnosticActionBtn);

        JButton discordBtn = new JButton("Get help on Discord", DashboardTheme.icon("link", 11));
        discordBtn.setName("console-diagnostic-discord");
        DashboardTheme.compact(discordBtn);
        discordBtn.setToolTipText("Copy a privacy-redacted summary of this error and open AutoPlug's Discord");
        discordBtn.addActionListener(e -> {
            String ctx = activeDiagnostic != null ? activeDiagnostic.summary : "Console Diagnostic";
            DiscordSupportHelper.copySummaryAndOpenDiscord(this, ctx, txtConsole.getText());
        });
        right.add(discordBtn);

        JButton dismiss = microIconToolBtn("Dismiss alert", "close", () -> {
            activeDiagnostic = null;
            diagnosticBanner.setVisible(false);
        });
        right.add(dismiss);
        diagnosticBanner.add(right, BorderLayout.EAST);
        return diagnosticBanner;
    }

    /** Complete AutoPlug Tasks & System + Server Owner Quick Deck integrated directly into the Console tab. */
    private JPanel buildTasksAndOwnerDeck() {
        JPanel deck = DashboardTheme.surface(new BorderLayout(0, 4), 6);
        deck.setName("console-tasks-deck");

        JPanel row1 = DashboardTheme.transparent(new DashboardPanel.WrapLayout(FlowLayout.LEFT, 4, 2));
        row1.add(deckTag("Power & Tasks"));
        row1.add(deckCmdBtn("Start", ".start", true, false));
        row1.add(deckCmdBtn("Restart", ".restart", false, true));
        row1.add(deckCmdBtn("Stop", ".stop", false, true));
        row1.add(deckCmdBtn("Stop server & AutoPlug", ".stop both", false, true));
        row1.add(deckCmdBtn("Kill server", ".kill", false, true));
        row1.add(deckCmdBtn("Create backup", ".backup", true, false));
        row1.add(deckCmdBtn("Run startup tasks", ".run tasks", false, false));

        JButton[] macrosRef = new JButton[1];
        macrosRef[0] = deckMenuBtn("Owner Macros ▾", "play", () -> showOwnerMacrosMenu(macrosRef[0]));
        macrosRef[0].setName("console-owner-macros");
        row1.add(macrosRef[0]);

        JButton openFolderBtn = deckActionBtn("Open autoplug folder", "configuration", () -> {
            String dir = new File(System.getProperty("user.dir"), "autoplug").getAbsolutePath();
            if (folderOpener != null) folderOpener.accept(dir);
            else openFolderFallback(dir);
        });
        row1.add(openFolderBtn);

        JPanel row2 = DashboardTheme.transparent(new DashboardPanel.WrapLayout(FlowLayout.LEFT, 4, 2));
        row2.add(deckTag("Checks & System"));
        row2.add(deckCmdBtn("Check AutoPlug", ".check", false, false));
        row2.add(deckCmdBtn("Check server", ".check server", false, false));
        row2.add(deckCmdBtn("Check plugins", ".check plugins", false, false));
        row2.add(deckCmdBtn("Check mods", ".check mods", false, false));
        row2.add(deckCmdBtn("Check Java", ".check java", false, false));
        row2.add(deckCmdBtn("Connection info", ".con info", false, false));
        row2.add(deckCmdBtn("Reload connections", ".con reload", false, false));
        row2.add(deckCmdBtn("SSH start", ".ssh start", false, false));
        row2.add(deckCmdBtn("SSH stop", ".ssh stop", false, false));
        row2.add(deckCmdBtn("SSH restart", ".ssh restart", false, false));
        row2.add(deckCmdBtn("Server info", ".server info", false, false));
        row2.add(deckCmdBtn("Find Java", ".find java", false, false));
        row2.add(deckCmdBtn("Env info", ".env info", false, false));
        row2.add(deckCmdBtn("Ping", ".ping", false, false));
        row2.add(deckCmdBtn("Help", ".help", false, false));

        deck.add(row1, BorderLayout.NORTH);
        deck.add(row2, BorderLayout.SOUTH);
        return deck;
    }

    private JPanel buildPromptBar() {
        JPanel wrapper = DashboardTheme.transparent(new BorderLayout(0, 2));

        completionHint.setName("console-autocomplete-hint");
        completionHint.putClientProperty("html.disable", Boolean.TRUE);
        completionHint.setFont(new Font(monoFontFamily, Font.PLAIN, 11));
        DashboardTheme.tint(completionHint, false);
        completionHint.setBorder(new EmptyBorder(0, 6, 0, 6));
        wrapper.add(completionHint, BorderLayout.NORTH);

        JPanel promptBar = new JPanel(new BorderLayout(6, 0)) {
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                try {
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g2.setColor(TERM_SURFACE);
                    g2.fillRoundRect(0, 0, getWidth(), getHeight(), 8, 8);
                    g2.setColor(TERM_BORDER);
                    g2.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 8, 8);
                } finally { g2.dispose(); }
            }
        };
        promptBar.setOpaque(false);
        promptBar.setBorder(new EmptyBorder(4, 8, 4, 6));

        JLabel chevron = new JLabel("❯");
        chevron.setFont(new Font(monoFontFamily, Font.BOLD, 14));
        chevron.setForeground(TERM_CYAN);
        promptBar.add(chevron, BorderLayout.WEST);

        txtSendCommand.setName("console-command-input");
        txtSendCommand.putClientProperty("JTextField.placeholderText", "Type a Minecraft or .autoplug command (Tab cycles · ↑/↓ history)…");
        txtSendCommand.setFont(new Font(monoFontFamily, Font.PLAIN, 13));
        txtSendCommand.setBackground(TERM_SURFACE);
        txtSendCommand.setForeground(TERM_FG);
        txtSendCommand.setCaretColor(TERM_CYAN);
        txtSendCommand.setBorder(new EmptyBorder(3, 4, 3, 4));
        txtSendCommand.setFocusTraversalKeysEnabled(false); // Allow Tab autocomplete cycling
        txtSendCommand.addActionListener(e -> submit());
        txtSendCommand.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) { onPromptTyped(); }
            public void removeUpdate(DocumentEvent e) { onPromptTyped(); }
            public void changedUpdate(DocumentEvent e) { onPromptTyped(); }
        });
        bindPromptKeys();
        promptBar.add(txtSendCommand, BorderLayout.CENTER);

        JButton execute = DashboardTheme.primary(new JButton("Send", DashboardTheme.icon("play", 12)));
        DashboardTheme.compact(execute);
        execute.setPreferredSize(null);
        execute.addActionListener(e -> submit());
        promptBar.add(execute, BorderLayout.EAST);

        wrapper.add(promptBar, BorderLayout.CENTER);
        return wrapper;
    }

    private void showPlayersMenu(Component anchor) {
        JPopupMenu menu = new JPopupMenu();
        if (onlinePlayers.isEmpty()) {
            JMenuItem none = new JMenuItem("No online players detected yet");
            none.setEnabled(false);
            menu.add(none);
            menu.add(macroItem("Query server (list)", "list"));
        } else {
            for (String player : onlinePlayers) {
                JMenu sub = new JMenu("● " + player);
                sub.putClientProperty("html.disable", Boolean.TRUE);
                sub.add(macroItem("Op " + player, "op " + player));
                sub.add(macroItem("Deop " + player, "deop " + player));
                sub.add(macroItem("Whitelist add " + player, "whitelist add " + player));
                sub.add(promptMacroItem("Whisper " + player + "…", "Message to " + player + ":", "tell " + player + " "));
                sub.addSeparator();
                sub.add(promptMacroItem("Kick " + player + "…", "Kick reason (optional):", "kick " + player + " "));
                sub.add(promptMacroItem("Ban " + player + "…", "Ban reason (optional):", "ban " + player + " "));
                menu.add(sub);
            }
        }
        if (anchor != null && anchor.isShowing()) menu.show(anchor, 0, anchor.getHeight());
    }

    private void showOwnerMacrosMenu(Component anchor) {
        JPopupMenu menu = new JPopupMenu();
        menu.add(macroItem("Save all worlds (save-all)", "save-all"));
        menu.add(macroItem("List online players (list)", "list"));
        menu.add(macroItem("Check server TPS (tps)", "tps"));
        menu.addSeparator();
        menu.add(promptMacroItem("Broadcast announcement (say …)", "Broadcast message to all players:", "say "));
        menu.add(macroItem("Set time to Day (time set day)", "time set day"));
        menu.add(macroItem("Clear weather (weather clear)", "weather clear"));
        menu.addSeparator();
        menu.add(macroItem("Enable whitelist (whitelist on)", "whitelist on"));
        menu.add(macroItem("Disable whitelist (whitelist off)", "whitelist off"));
        menu.add(promptMacroItem("Whitelist player (whitelist add …)", "Player name to whitelist:", "whitelist add "));
        menu.addSeparator();
        menu.add(promptMacroItem("Op player (op …)", "Player name to grant OP:", "op "));
        menu.add(promptMacroItem("Kick player (kick …)", "Player name (and optional reason):", "kick "));
        menu.add(promptMacroItem("Ban player (ban …)", "Player name (and optional reason):", "ban "));
        menu.addSeparator();

        // Saved custom owner snippets
        JMenu snippetsMenu = new JMenu("Saved Snippets (" + customSnippets.size() + ")");
        for (String snippet : new ArrayList<>(customSnippets)) {
            snippetsMenu.add(macroItem(snippet, snippet));
        }
        if (!customSnippets.isEmpty()) snippetsMenu.addSeparator();
        JMenuItem addSnippet = new JMenuItem("+ Save custom command snippet…");
        addSnippet.addActionListener(e -> {
            String cmd = JOptionPane.showInputDialog(this, "Enter command to bookmark (e.g. say Server restarting in 5 min!):",
                    "Save custom snippet", JOptionPane.PLAIN_MESSAGE);
            if (cmd != null && !cmd.trim().isEmpty()) {
                addCustomSnippet(cmd.trim());
            }
        });
        snippetsMenu.add(addSnippet);
        if (!customSnippets.isEmpty()) {
            JMenuItem clearSnippets = new JMenuItem("Clear saved snippets");
            clearSnippets.addActionListener(e -> { customSnippets.clear(); saveCustomSnippets(); });
            snippetsMenu.add(clearSnippets);
        }
        menu.add(snippetsMenu);

        if (anchor != null && anchor.isShowing()) menu.show(anchor, 0, anchor.getHeight());
    }

    void addCustomSnippet(String command) {
        if (command == null || command.trim().isEmpty()) return;
        String c = command.trim();
        if (!customSnippets.contains(c)) {
            customSnippets.add(c);
            saveCustomSnippets();
        }
    }

    List<String> customSnippets() { return Collections.unmodifiableList(customSnippets); }
    Set<String> onlinePlayers() { return Collections.unmodifiableSet(onlinePlayers); }
    DiagnosticAlert activeDiagnostic() { return activeDiagnostic; }

    private void loadCustomSnippets() {
        if (!liveAttached) return;
        try {
            String raw = Preferences.userNodeForPackage(ServerConsolePanel.class).get("console.snippets", "");
            if (!raw.isEmpty()) {
                for (String s : raw.split("\n")) {
                    if (!s.trim().isEmpty()) customSnippets.add(s.trim());
                }
            }
        } catch (RuntimeException ignored) { }
    }

    private void saveCustomSnippets() {
        if (!liveAttached) return;
        try {
            Preferences.userNodeForPackage(ServerConsolePanel.class).put("console.snippets", String.join("\n", customSnippets));
        } catch (RuntimeException ignored) { }
    }

    private void runDiagnosticFix() {
        if (activeDiagnostic == null) return;
        String target = activeDiagnostic.commandOrSpecial;
        if ("__DISCOVER__".equals(target)) {
            if (openDiscoverCallback != null) openDiscoverCallback.run();
        } else if (target != null && !target.isEmpty()) {
            submitCommand(target);
        }
        activeDiagnostic = null;
        diagnosticBanner.setVisible(false);
    }

    private JMenuItem macroItem(String label, String cmd) {
        JMenuItem item = new JMenuItem(label);
        item.putClientProperty("html.disable", Boolean.TRUE);
        item.addActionListener(e -> submitCommand(cmd));
        return item;
    }

    private JMenuItem promptMacroItem(String label, String prompt, String prefix) {
        JMenuItem item = new JMenuItem(label);
        item.putClientProperty("html.disable", Boolean.TRUE);
        item.addActionListener(e -> {
            String value = JOptionPane.showInputDialog(this, prompt, label, JOptionPane.PLAIN_MESSAGE);
            if (value != null && !value.trim().isEmpty()) submitCommand(prefix + value.trim());
        });
        return item;
    }

    private void configureLevelPill(JToggleButton btn, LogLevel level, String name, ButtonGroup group) {
        btn.setName(name);
        DashboardTheme.segment(btn);
        btn.setFont(btn.getFont().deriveFont(Font.BOLD, 10.5f));
        btn.setMargin(new Insets(1, 5, 1, 5));
        btn.addActionListener(e -> {
            activeFilter = level;
            rerenderDocument();
        });
        group.add(btn);
    }

    private JLabel deckTag(String text) {
        JLabel l = new JLabel(text);
        l.putClientProperty("html.disable", Boolean.TRUE);
        l.setFont(l.getFont().deriveFont(Font.BOLD, 10f));
        DashboardTheme.tint(l, false);
        l.setBorder(new EmptyBorder(0, 2, 0, 4));
        return l;
    }

    private JButton deckCmdBtn(String label, String command, boolean primary, boolean confirmDanger) {
        JButton b = new JButton(label);
        DashboardTheme.compact(b);
        b.setFont(b.getFont().deriveFont(primary ? Font.BOLD : Font.PLAIN, 10.5f));
        b.setMargin(new Insets(2, 6, 2, 6));
        if (primary) DashboardTheme.primary(b);
        b.setToolTipText("Run " + command);
        b.addActionListener(e -> {
            if (confirmDanger) {
                int choice = JOptionPane.showConfirmDialog(this, "Execute '" + command + "' on the AutoPlug server?",
                        label, JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
                if (choice != JOptionPane.YES_OPTION) return;
            }
            submitCommand(command);
        });
        return b;
    }

    private JButton deckMenuBtn(String label, String iconKey, Runnable action) {
        JButton b = new JButton(label, DashboardTheme.icon(iconKey, 11));
        DashboardTheme.compact(b);
        b.setFont(b.getFont().deriveFont(Font.BOLD, 10.5f));
        b.setMargin(new Insets(2, 7, 2, 7));
        b.addActionListener(e -> action.run());
        return b;
    }

    private JButton deckActionBtn(String label, String iconKey, Runnable action) {
        JButton b = new JButton(label, DashboardTheme.icon(iconKey, 11));
        DashboardTheme.compact(b);
        b.setFont(b.getFont().deriveFont(10.5f));
        b.setMargin(new Insets(2, 6, 2, 6));
        b.addActionListener(e -> action.run());
        return b;
    }

    private JButton microToolBtn(String text, String tip, Runnable action) {
        JButton b = new JButton(text);
        DashboardTheme.compact(b);
        b.setFont(b.getFont().deriveFont(Font.BOLD, 10.5f));
        b.setMargin(new Insets(1, 4, 1, 4));
        b.setToolTipText(tip);
        b.addActionListener(e -> action.run());
        return b;
    }

    private JButton microIconToolBtn(String tip, String icon, Runnable action) {
        JButton b = new JButton(DashboardTheme.icon(icon, 12));
        b.setToolTipText(tip);
        b.getAccessibleContext().setAccessibleName(tip);
        b.setMargin(new Insets(0, 0, 0, 0));
        b.setPreferredSize(new Dimension(23, 23));
        b.setFocusPainted(false);
        b.addActionListener(e -> action.run());
        return b;
    }

    private void bindPromptKeys() {
        InputMap im = txtSendCommand.getInputMap(JComponent.WHEN_FOCUSED);
        ActionMap am = txtSendCommand.getActionMap();
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_UP, 0), "history-prev");
        am.put("history-prev", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent e) {
                if (history.isEmpty()) return;
                historyIndex = historyIndex < 0 ? history.size() - 1 : Math.max(0, historyIndex - 1);
                txtSendCommand.setText(history.get(historyIndex));
            }
        });
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_DOWN, 0), "history-next");
        am.put("history-next", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent e) {
                if (history.isEmpty() || historyIndex < 0) return;
                historyIndex++;
                if (historyIndex >= history.size()) { historyIndex = -1; txtSendCommand.setText(""); }
                else txtSendCommand.setText(history.get(historyIndex));
            }
        });
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_TAB, 0), "tab-complete");
        am.put("tab-complete", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent e) {
                cycleTabCompletion();
            }
        });
    }

    private void onPromptTyped() {
        if (applyingTabCompletion) return;
        lastTabSeed = "";
        tabCycleIndex = -1;
        updateCompletionHint();
    }

    private void cycleTabCompletion() {
        String seed = lastTabSeed.isEmpty() ? txtSendCommand.getText().trim() : lastTabSeed;
        List<String> matches = autocompleteMatches(seed);
        if (matches.isEmpty()) return;
        lastTabSeed = seed;
        tabCycleIndex = (tabCycleIndex + 1) % matches.size();
        applyingTabCompletion = true;
        try {
            txtSendCommand.setText(matches.get(tabCycleIndex));
        } finally {
            applyingTabCompletion = false;
        }
        String preview = String.join(" · ", matches.subList(0, Math.min(5, matches.size())));
        completionHint.setText("Tab (" + (tabCycleIndex + 1) + "/" + matches.size() + "): " + preview);
    }

    private void installGlobalShortcuts() {
        int mask = java.awt.event.InputEvent.CTRL_DOWN_MASK;
        if (!GraphicsEnvironment.isHeadless()) {
            try { mask = Toolkit.getDefaultToolkit().getMenuShortcutKeyMask(); } catch (HeadlessException ignored) { }
        }
        InputMap im = getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT);
        ActionMap am = getActionMap();
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_F, mask), "focus-search");
        am.put("focus-search", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent e) { searchField.requestFocusInWindow(); searchField.selectAll(); }
        });
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_L, mask), "clear-console");
        am.put("clear-console", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent e) { clearConsole(); }
        });
    }

    private void updateCompletionHint() {
        String text = txtSendCommand.getText().trim();
        if (text.isEmpty()) { completionHint.setText(" "); return; }
        List<String> matches = autocompleteMatches(text);
        if (!matches.isEmpty()) {
            String preview = String.join(" · ", matches.subList(0, Math.min(4, matches.size())));
            completionHint.setText("Tab ↦ " + preview);
        } else {
            completionHint.setText(" ");
        }
    }

    static String autocomplete(String prefix) {
        List<String> matches = autocompleteMatches(prefix);
        return matches.isEmpty() ? null : matches.get(0);
    }

    static List<String> autocompleteMatches(String prefix) {
        List<String> matches = new ArrayList<>();
        if (prefix == null) return matches;
        String trimmed = prefix.trim().toLowerCase(Locale.ROOT);
        if (trimmed.isEmpty()) return matches;
        for (String cmd : KNOWN_COMMANDS) {
            if (cmd.toLowerCase(Locale.ROOT).startsWith(trimmed)) matches.add(cmd);
        }
        return matches;
    }

    private void adjustFont(int delta) {
        fontSize = Math.max(9, Math.min(20, fontSize + delta));
        terminalPane.setFont(new Font(monoFontFamily, Font.PLAIN, fontSize));
        rerenderDocument();
    }

    private void copyVisibleLog() {
        try {
            String text = terminalDoc.getText(0, terminalDoc.getLength());
            if (!GraphicsEnvironment.isHeadless()) {
                Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);
            }
            completionHint.setText("✓ Copied console log to clipboard");
        } catch (Exception ignored) { }
    }

    private void exportLog() {
        JFileChooser chooser = new JFileChooser();
        chooser.setSelectedFile(new File("autoplug-console.log"));
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        File file = chooser.getSelectedFile();
        try {
            String text = terminalDoc.getText(0, terminalDoc.getLength());
            Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
            completionHint.setText("✓ Exported console log to " + file.getName());
        } catch (Exception e) {
            completionHint.setText("Export failed: " + e.getMessage());
        }
    }

    public void clearConsole() {
        buffer.clear();
        warnCount = 0;
        errorCount = 0;
        activeDiagnostic = null;
        diagnosticBanner.setVisible(false);
        updateLevelCounters();
        txtConsole.setText("");
        try { terminalDoc.remove(0, terminalDoc.getLength()); } catch (BadLocationException ignored) { }
    }

    void setExternalRunning(boolean running) {
        this.externalRunning = running;
        updateTelemetry();
    }

    /** Replaces the rendered log buffer cleanly for polled Online World logs, preserving ANSI/§ colors, live players & diagnostics. */
    void replaceFullLog(String rawLog) {
        buffer.clear();
        onlinePlayers.clear();
        warnCount = 0;
        errorCount = 0;
        activeDiagnostic = null;
        diagnosticBanner.setVisible(false);
        String text = rawLog == null ? "" : rawLog;
        if (!text.isEmpty()) {
            List<String> lines = normalizeIncomingLines(text);
            int start = Math.max(0, lines.size() - MAX_BUFFER_LINES);
            for (int i = start; i < lines.size(); i++) {
                String raw = lines.get(i);
                String plain = stripAnsiAndMc(raw);
                LogLevel level = classifyLevel(plain);
                boolean isCmd = plain.startsWith("❯ ") || plain.startsWith("> ");
                buffer.addLast(new LogEntry(raw, plain, level, isCmd));
                if (level == LogLevel.WARN) warnCount++;
                if (level == LogLevel.ERROR) errorCount++;
                trackOnlinePlayers(plain);
                DiagnosticAlert diag = detectDiagnostic(plain);
                if (diag != null) showDiagnostic(diag);
            }
        }
        updateLevelCounters();
        updatePlayersPill();
        rerenderDocument();
    }

    private void updateTelemetry() {
        Runtime rt = Runtime.getRuntime();
        long usedMb = Math.max(1, (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024));
        ramPill.setText("AP " + usedMb + " MB");
        boolean running = false;
        if (worldConsoleMode) {
            running = externalRunning;
        } else {
            try { running = liveAttached && Server.isRunning(); } catch (Throwable ignored) { }
        }
        if (running) {
            if (serverStartedAtMs == 0L) serverStartedAtMs = System.currentTimeMillis();
            long secs = Math.max(0, (System.currentTimeMillis() - serverStartedAtMs) / 1000);
            statusPill.setText(worldConsoleMode
                    ? "● World Online"
                    : String.format(Locale.ROOT, "● Online %02d:%02d:%02d", secs / 3600, (secs % 3600) / 60, secs % 60));
            statusPill.setForeground(DashboardTheme.onlineColor());
        } else {
            serverStartedAtMs = 0L;
            statusPill.setText(worldConsoleMode ? "○ World Stopped" : "○ Server Idle");
            statusPill.setForeground(DashboardTheme.muted());
        }
    }

    public static void executeCommand(String command) throws Exception {
        if (command == null || command.trim().isEmpty()) return;
        if (!Commands.execute(command)) Server.submitCommand(command);
    }

    private void submit() {
        String command = txtSendCommand.getText();
        txtSendCommand.setText("");
        lastTabSeed = "";
        tabCycleIndex = -1;
        submitCommand(command);
    }

    void submitCommand(String command) {
        if (command == null || command.trim().isEmpty() || closed) return;
        String trimmed = command.trim();
        if (history.isEmpty() || !history.get(history.size() - 1).equals(trimmed)) history.add(trimmed);
        if (history.size() > 120) history.remove(0);
        historyIndex = -1;
        if (customCommandSink != null) {
            customCommandSink.accept(trimmed);
            return;
        }
        append("❯ " + trimmed);
        if (!liveAttached) return;
        commandExecutor.submit(() -> {
            try { executeCommand(trimmed); }
            catch (Exception e) { append("[ERROR] Command failed: " + e.getMessage()); }
        });
    }

    /** Appends a log line (preserves ANSI & Minecraft § color codes for styled rendering). */
    public void appendSampleLine(String rawLine) {
        append(rawLine);
    }

    /** Splits multi-line chunks, collapses duplicate/multiple line breaks, and drops empty or whitespace-only lines. */
    static List<String> normalizeIncomingLines(String text) {
        if (text == null || text.isEmpty()) return Collections.emptyList();
        String[] parts = text.split("\\r?\\n|\\r");
        List<String> result = new ArrayList<>(parts.length);
        for (String part : parts) {
            if (part == null || part.isEmpty()) continue;
            if (stripAnsiAndMc(part).trim().isEmpty()) continue;
            result.add(part);
        }
        return result;
    }

    private void append(String text) {
        if (closed || text == null) return;
        for (String line : normalizeIncomingLines(text)) {
            if (queued.incrementAndGet() > 1500) { queued.decrementAndGet(); return; }
            if (line.length() > 16384) line = line.substring(0, 16384) + " [line truncated]";
            pending.add(line);
        }
    }

    private void drain() {
        if (closed) return;
        if (liveAttached) {
            AsyncInputStream current = Server.ASYNC_SERVER_IN;
            if (observed != current) {
                if (observed != null) observed.listeners.remove(serverListener);
                observed = current;
                if (observed != null) observed.listeners.add(serverListener);
            }
        }
        List<LogEntry> added = null;
        String raw;
        while ((raw = pending.poll()) != null) {
            queued.decrementAndGet();
            String plain = stripAnsiAndMc(raw);
            LogLevel level = classifyLevel(plain);
            boolean isCmd = plain.startsWith("❯ ") || plain.startsWith("> ");
            LogEntry entry = new LogEntry(raw, plain, level, isCmd);
            if (buffer.size() >= MAX_BUFFER_LINES) {
                LogEntry removed = buffer.removeFirst();
                if (removed.level == LogLevel.WARN) warnCount = Math.max(0, warnCount - 1);
                if (removed.level == LogLevel.ERROR) errorCount = Math.max(0, errorCount - 1);
            }
            buffer.addLast(entry);
            if (level == LogLevel.WARN) warnCount++;
            if (level == LogLevel.ERROR) errorCount++;
            trackOnlinePlayers(plain);
            DiagnosticAlert diag = detectDiagnostic(plain);
            if (diag != null) showDiagnostic(diag);
            if (added == null) added = new ArrayList<>();
            added.add(entry);
        }
        if (added == null) return;

        // Keep legacy txtConsole synced for callers/tests
        StringBuilder legacyBatch = new StringBuilder();
        for (LogEntry entry : added) legacyBatch.append(entry.plain).append('\n');
        txtConsole.append(legacyBatch.toString());
        int legacyExcess = txtConsole.getDocument().getLength() - 250000;
        if (legacyExcess > 0) {
            try { txtConsole.getDocument().remove(0, legacyExcess); } catch (BadLocationException ignored) { }
        }

        updateLevelCounters();
        updatePlayersPill();
        String query = searchField.getText().trim().toLowerCase(Locale.ROOT);
        for (LogEntry entry : added) {
            if (matchesFilter(entry, activeFilter, query)) {
                insertStyledLine(entry, query);
            }
        }
        applyCompactLineSpacing();
        trimDocumentIfNeeded();
        if (autoScrollToggle.isSelected()) {
            terminalPane.setCaretPosition(terminalDoc.getLength());
        }
    }

    private void trackOnlinePlayers(String plain) {
        Matcher jm = PLAYER_JOIN.matcher(plain);
        if (jm.find()) { onlinePlayers.add(jm.group(1)); return; }
        Matcher lm = PLAYER_LEAVE.matcher(plain);
        if (lm.find()) onlinePlayers.remove(lm.group(1));
    }

    private void updatePlayersPill() {
        playersPill.setText("Players: " + onlinePlayers.size());
        playersPill.setForeground(onlinePlayers.isEmpty() ? DashboardTheme.muted() : DashboardTheme.onlineColor());
    }

    private void showDiagnostic(DiagnosticAlert diag) {
        activeDiagnostic = diag;
        diagnosticText.setText("⚡ " + diag.summary);
        diagnosticActionBtn.setText(diag.actionLabel);
        diagnosticBanner.setVisible(true);
        revalidate();
    }

    /** Real-time server-owner crash & configuration problem detector. */
    static DiagnosticAlert detectDiagnostic(String plain) {
        if (plain == null || plain.isEmpty()) return null;
        String lower = plain.toLowerCase(Locale.ROOT);
        if (lower.contains("you need to agree to the eula")) {
            return new DiagnosticAlert("eula", "Minecraft EULA not accepted yet — accept eula.txt to start the server.", "Check server", ".server info");
        }
        if (lower.contains("failed to bind to port") || lower.contains("address already in use")) {
            return new DiagnosticAlert("port", "Port conflict detected — another server is already using this port.", "Kill & check", ".kill");
        }
        if (lower.contains("unsupportedclassversionerror") || lower.contains("compiled by a more recent version of the java runtime")) {
            return new DiagnosticAlert("java", "Java version mismatch — this server needs a newer Java runtime.", "Check Java", ".check java");
        }
        if (lower.contains("outofmemoryerror")) {
            return new DiagnosticAlert("oom", "Server ran out of memory (OutOfMemoryError) — increase -Xmx in AutoPlug Config.", "Server info", ".server info");
        }
        if (lower.contains("unknowndependencyexception") || lower.contains("missing required") || lower.contains("could not find required")) {
            return new DiagnosticAlert("dep", "Missing plugin or mod dependency detected — install it from Discover.", "Open Discover", "__DISCOVER__");
        }
        return null;
    }

    private void updateLevelCounters() {
        filterWarn.setText("WARN (" + warnCount + ")");
        filterError.setText("ERR (" + errorCount + ")");
        if (!filterWarn.isSelected()) filterWarn.setForeground(warnCount > 0 ? TERM_AMBER : DashboardTheme.muted());
        if (!filterError.isSelected()) filterError.setForeground(errorCount > 0 ? TERM_RED : DashboardTheme.muted());
    }

    private void rerenderDocument() {
        try { terminalDoc.remove(0, terminalDoc.getLength()); } catch (BadLocationException ignored) { }
        String query = searchField.getText().trim().toLowerCase(Locale.ROOT);
        for (LogEntry entry : buffer) {
            if (matchesFilter(entry, activeFilter, query)) {
                insertStyledLine(entry, query);
            }
        }
        applyCompactLineSpacing();
        if (autoScrollToggle.isSelected()) {
            terminalPane.setCaretPosition(terminalDoc.getLength());
        }
    }

    private static boolean matchesFilter(LogEntry entry, LogLevel filter, String queryLower) {
        if (filter != LogLevel.ALL && entry.level != filter) return false;
        return queryLower.isEmpty() || entry.plain.toLowerCase(Locale.ROOT).contains(queryLower);
    }

    private void applyCompactLineSpacing() {
        SimpleAttributeSet para = new SimpleAttributeSet();
        StyleConstants.setLineSpacing(para, -0.12f);
        StyleConstants.setSpaceAbove(para, 0f);
        StyleConstants.setSpaceBelow(para, 0f);
        Style defaultStyle = terminalDoc.getStyle(StyleContext.DEFAULT_STYLE);
        if (defaultStyle != null) {
            StyleConstants.setLineSpacing(defaultStyle, -0.12f);
            StyleConstants.setSpaceAbove(defaultStyle, 0f);
            StyleConstants.setSpaceBelow(defaultStyle, 0f);
        }
        terminalDoc.setParagraphAttributes(0, Math.max(1, terminalDoc.getLength()), para, false);
    }

    private void insertStyledLine(LogEntry entry, String queryLower) {
        if (terminalDoc.getLength() > 0) {
            insertPlain("\n", TERM_FG, false, null);
        }
        List<StyledRun> runs = parseStyledRuns(entry.raw, entry.level, entry.isCommand);
        for (StyledRun run : runs) {
            insertWithSearchHighlight(run.text, run.color, run.bold, queryLower);
        }
    }

    private void insertWithSearchHighlight(String text, Color fg, boolean bold, String queryLower) {
        if (queryLower == null || queryLower.isEmpty()) {
            insertPlain(text, fg, bold, null);
            return;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        int pos = 0;
        int idx;
        while ((idx = lower.indexOf(queryLower, pos)) >= 0) {
            if (idx > pos) insertPlain(text.substring(pos, idx), fg, bold, null);
            insertPlain(text.substring(idx, idx + queryLower.length()), Color.WHITE, true, SEARCH_HIGHLIGHT);
            pos = idx + queryLower.length();
        }
        if (pos < text.length()) insertPlain(text.substring(pos), fg, bold, null);
    }

    private void insertPlain(String text, Color fg, boolean bold, Color bg) {
        SimpleAttributeSet attrs = new SimpleAttributeSet();
        StyleConstants.setFontFamily(attrs, monoFontFamily);
        StyleConstants.setFontSize(attrs, fontSize);
        StyleConstants.setForeground(attrs, fg != null ? fg : TERM_FG);
        StyleConstants.setBold(attrs, bold);
        if (bg != null) StyleConstants.setBackground(attrs, bg);
        try {
            terminalDoc.insertString(terminalDoc.getLength(), text, attrs);
        } catch (BadLocationException ignored) { }
    }

    private void trimDocumentIfNeeded() {
        int excess = terminalDoc.getLength() - 250000;
        if (excess > 0) {
            try { terminalDoc.remove(0, excess); } catch (BadLocationException ignored) { }
        }
    }

    static String stripAnsiAndMc(String raw) {
        return raw == null ? "" : ANSI_OR_MC.matcher(raw).replaceAll("");
    }

    static LogLevel classifyLevel(String plain) {
        if (plain == null) return LogLevel.INFO;
        String upper = plain.toUpperCase(Locale.ROOT);
        if (upper.contains("[ERROR]") || upper.contains("/ERROR]") || upper.contains("[FATAL]")
                || upper.contains("/FATAL]") || upper.contains("[SEVERE]") || upper.contains("EXCEPTION")
                || plain.startsWith("\tat ") || plain.startsWith("Caused by:")) {
            return LogLevel.ERROR;
        }
        if (upper.contains("[WARN]") || upper.contains("/WARN]") || upper.contains("[WARNING]")) {
            return LogLevel.WARN;
        }
        if (upper.contains("[AUTOPLUG]") || upper.contains("[AP]") || plain.startsWith("❯ .")) {
            return LogLevel.AUTOPLUG;
        }
        return LogLevel.INFO;
    }

    /** Parses ANSI SGR escape sequences, Minecraft § codes, and semantic server log highlights into color runs. */
    static List<StyledRun> parseStyledRuns(String raw, LogLevel level, boolean isCommand) {
        List<StyledRun> runs = new ArrayList<>();
        if (raw == null || raw.isEmpty()) return runs;
        if (isCommand) {
            runs.add(new StyledRun(stripAnsiAndMc(raw), TERM_BLUE, true));
            return runs;
        }
        boolean hasExplicitCodes = ANSI_OR_MC.matcher(raw).find();
        if (hasExplicitCodes) {
            Color currentColor = defaultColorFor(level);
            boolean bold = false;
            Matcher m = ANSI_OR_MC.matcher(raw);
            int last = 0;
            while (m.find()) {
                if (m.start() > last) {
                    runs.add(new StyledRun(raw.substring(last, m.start()), currentColor, bold));
                }
                if (m.group(1) != null) {
                    String[] codes = m.group(1).isEmpty() ? new String[]{"0"} : m.group(1).split(";");
                    for (String code : codes) {
                        switch (code) {
                            case "0": currentColor = defaultColorFor(level); bold = false; break;
                            case "1": bold = true; break;
                            case "22": bold = false; break;
                            case "30": case "90": currentColor = TERM_MUTED; break;
                            case "31": case "91": currentColor = TERM_RED; break;
                            case "32": case "92": currentColor = TERM_GREEN; break;
                            case "33": case "93": currentColor = TERM_AMBER; break;
                            case "34": case "94": currentColor = TERM_BLUE; break;
                            case "35": case "95": currentColor = TERM_PURPLE; break;
                            case "36": case "96": currentColor = TERM_CYAN; break;
                            case "37": case "97": currentColor = TERM_FG; break;
                            default: break;
                        }
                    }
                } else if (m.group(2) != null) {
                    char mc = Character.toLowerCase(m.group(2).charAt(0));
                    switch (mc) {
                        case 'r': currentColor = defaultColorFor(level); bold = false; break;
                        case 'l': bold = true; break;
                        case '0': case '8': currentColor = TERM_MUTED; break;
                        case '1': case '9': currentColor = TERM_BLUE; break;
                        case '2': case 'a': currentColor = TERM_GREEN; break;
                        case '3': case 'b': currentColor = TERM_CYAN; break;
                        case '4': case 'c': currentColor = TERM_RED; break;
                        case '5': case 'd': currentColor = TERM_PURPLE; break;
                        case '6': case 'e': currentColor = TERM_AMBER; break;
                        case '7': case 'f': currentColor = TERM_FG; break;
                        default: break;
                    }
                }
                last = m.end();
            }
            if (last < raw.length()) runs.add(new StyledRun(raw.substring(last), currentColor, bold));
            return runs;
        }

        // Semantic highlighting for plain Minecraft / AutoPlug server logs
        String rest = raw;
        Matcher ts = TIMESTAMP_TAG.matcher(rest);
        if (ts.find()) {
            runs.add(new StyledRun(ts.group(0), TERM_MUTED, false));
            rest = rest.substring(ts.end());
        }
        int tags = 0;
        while (tags < 2) {
            Matcher bt = BRACKET_TAG.matcher(rest);
            if (!bt.find()) break;
            String tag = bt.group(0);
            Color tagColor = tag.toUpperCase(Locale.ROOT).contains("ERR") || tag.toUpperCase(Locale.ROOT).contains("FATAL") ? TERM_RED
                    : tag.toUpperCase(Locale.ROOT).contains("WARN") ? TERM_AMBER
                    : tag.toUpperCase(Locale.ROOT).contains("AUTOPLUG") || tag.toUpperCase(Locale.ROOT).contains("[AP]") ? TERM_BLUE
                    : TERM_CYAN;
            runs.add(new StyledRun(tag, tagColor, tagColor == TERM_RED || tagColor == TERM_AMBER));
            rest = rest.substring(bt.end());
            tags++;
        }
        if (!rest.isEmpty()) {
            String lower = rest.toLowerCase(Locale.ROOT);
            Color bodyColor = defaultColorFor(level);
            boolean bold = level == LogLevel.ERROR;
            if (level == LogLevel.INFO) {
                if (lower.contains("joined the game") || lower.contains("logged in with entity") || lower.contains("done (")) {
                    bodyColor = TERM_GREEN;
                } else if (lower.contains("left the game") || lower.contains("lost connection")) {
                    bodyColor = TERM_ORANGE;
                }
            }
            runs.add(new StyledRun(rest, bodyColor, bold));
        }
        return runs;
    }

    private static Color defaultColorFor(LogLevel level) {
        switch (level) {
            case ERROR: return TERM_RED;
            case WARN: return TERM_AMBER;
            case AUTOPLUG: return TERM_BLUE;
            default: return TERM_FG;
        }
    }

    private static String detectBestMonoFont() {
        try {
            Set<String> available = new HashSet<>(Arrays.asList(
                    GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames()));
            for (String preferred : new String[]{"JetBrains Mono", "Cascadia Code", "Cascadia Mono", "Fira Code", "Consolas", "DejaVu Sans Mono", "Ubuntu Mono"}) {
                if (available.contains(preferred)) return preferred;
            }
        } catch (Throwable ignored) { }
        return Font.MONOSPACED;
    }

    private static void openFolderFallback(String path) {
        try {
            File dir = new File(path);
            if (!dir.exists()) dir.mkdirs();
            if (!GraphicsEnvironment.isHeadless() && Desktop.isDesktopSupported()) {
                Desktop.getDesktop().open(dir);
            }
        } catch (Exception ignored) { }
    }

    @Override public void close() {
        closed = true;
        timer.stop();
        searchDebounceTimer.stop();
        if (liveAttached) {
            AL.actionsOnMessageEvent.remove(logListener);
            if (observed != null) observed.listeners.remove(serverListener);
        }
        observed = null;
        pending.clear();
        queued.set(0);
        commandExecutor.shutdownNow();
    }
}
