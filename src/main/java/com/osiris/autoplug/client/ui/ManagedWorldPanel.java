package com.osiris.autoplug.client.ui;

import com.osiris.autoplug.client.ui.LauncherActions.WorldInfo;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** Online Worlds console and lifecycle controls backed by the overhauled obsidian ANSI ServerConsolePanel. */
final class ManagedWorldPanel extends JPanel implements AutoCloseable {
    private final LauncherActions actions;
    private final Consumer<WorldInfo> start;
    private final Consumer<String> open;
    private final JComboBox<WorldInfo> worlds = new JComboBox<>();
    // Kept synchronized with the rendered ServerConsolePanel for reflection-based contract tests
    private final JTextArea output = new JTextArea();
    private final JTextField command;
    private final ServerConsolePanel worldConsole;
    private final JLabel state = new JLabel("Choose an online world");
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "AutoPlug-world-console"); t.setDaemon(true); return t; });
    private final AtomicBoolean reading = new AtomicBoolean(), closed = new AtomicBoolean();
    private final Timer timer = new Timer(1800, e -> { if (isShowing()) refreshLog(); });
    private String wanted;
    private boolean updatingChoices;

    ManagedWorldPanel(LauncherActions actions, Consumer<WorldInfo> start, Consumer<String> open) {
        this(actions, start, open, null);
    }

    ManagedWorldPanel(LauncherActions actions, Consumer<WorldInfo> start, Consumer<String> open, Runnable openDiscoverCallback) {
        super(new BorderLayout(0, 6));
        this.actions = actions;
        this.start = start;
        this.open = open;
        setName("managed-world-console");
        setBorder(new EmptyBorder(4, 0, 0, 0));
        setOpaque(false);

        worlds.setName("managed-world-selector");
        DashboardTheme.compact(worlds);
        worlds.setPreferredSize(new Dimension(200, 24));
        worlds.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> l, Object value, int i, boolean selected, boolean focus) {
                JLabel label = (JLabel) super.getListCellRendererComponent(l, "", i, selected, focus);
                label.putClientProperty("html.disable", Boolean.TRUE);
                if (value instanceof WorldInfo) {
                    WorldInfo w = (WorldInfo) value;
                    label.setText(w.name + (w.running ? " · Online" : " · Stopped"));
                }
                return label;
            }
        });

        JPanel topBar = DashboardTheme.chromeBar(new DashboardPanel.WrapLayout(FlowLayout.LEFT, 4, 2));
        topBar.add(worlds);
        topBar.add(primaryButton("Play / start", "play", () -> { WorldInfo w = selected(); if (w != null) start.accept(w); }));
        topBar.add(actionButton("Stop", "stop", () -> action(w -> actions.stopWorld(w.id))));
        topBar.add(actionButton("Restart", "restart", () -> action(w -> actions.restartWorld(w.id))));
        topBar.add(actionButton("Back up", "save", () -> send(".backup")));
        topBar.add(actionButton("Server status", "activity", () -> send("list")));
        topBar.add(actionButton("AutoPlug help", "help", () -> send(".help")));
        topBar.add(actionButton("Configuration", "configuration", () -> { WorldInfo w = selected(); if (w != null) open.accept(new java.io.File(w.directory, "autoplug").toString()); }));
        topBar.add(actionButton("World folder", "folder", () -> { WorldInfo w = selected(); if (w != null) open.accept(w.directory); }));
        topBar.add(actionButton("Refresh", "refresh", this::refresh));
        add(topBar, BorderLayout.NORTH);

        // Reuse the full obsidian ANSI-colored ServerConsolePanel (Players pill, Diagnostics, Owner Macros, Tab-cycling, Search)
        worldConsole = ServerConsolePanel.forWorldConsole(this, this::send, openDiscoverCallback);
        command = worldConsole.txtSendCommand;
        String initialMessage = "Each online world runs its own isolated AutoPlug server, console, and config.\nChoose an online world above and click Play / start.";
        output.setText(initialMessage);
        worldConsole.replaceFullLog(initialMessage);
        add(worldConsole, BorderLayout.CENTER);

        state.putClientProperty("html.disable", Boolean.TRUE);
        state.setFont(state.getFont().deriveFont(10.5f));
        DashboardTheme.tint(state, false);
        add(state, BorderLayout.SOUTH);

        worlds.addActionListener(e -> {
            if (!updatingChoices) {
                output.setText("");
                worldConsole.clearConsole();
                refreshLog();
            }
        });
        timer.start();
    }

    void updateThemeColors() {
        worldConsole.updateThemeColors();
    }

    private JButton actionButton(String text, String icon, Runnable action) {
        JButton b = new JButton(text, DashboardTheme.icon(icon, 12));
        DashboardTheme.compact(b);
        b.setToolTipText(text);
        b.addActionListener(e -> action.run());
        return b;
    }

    private JButton primaryButton(String text, String icon, Runnable action) {
        return DashboardTheme.primary(actionButton(text, icon, action));
    }

    private WorldInfo selected() { return (WorldInfo) worlds.getSelectedItem(); }
    void select(String id) { wanted = id; refresh(); }

    void refresh() {
        submitWork(() -> {
            List<WorldInfo> result = new ArrayList<>();
            for (WorldInfo w : actions.worlds()) if (!w.local) result.add(w);
            return result;
        }, result -> {
            String previous = wanted != null ? wanted : selected() == null ? null : selected().id;
            updatingChoices = true;
            try {
                worlds.removeAllItems();
                for (WorldInfo w : result) {
                    worlds.addItem(w);
                    if (w.id.equals(previous)) worlds.setSelectedItem(w);
                }
            } finally { updatingChoices = false; }
            wanted = null;
            if (result.isEmpty()) {
                state.setText("Create an online world in Worlds to get started.");
                worldConsole.setExternalRunning(false);
            }
            refreshLog();
        });
    }

    private void send(String text) { action(w -> actions.serverCommand(w.id, text)); }

    private interface Operation { void run(WorldInfo world) throws Exception; }

    private void action(Operation operation) {
        WorldInfo world = selected(); if (world == null) return;
        state.setText("Working on " + world.name + "…");
        submitWork(() -> { operation.run(world); return world.id; },
                id -> { if (selected() != null && selected().id.equals(id)) state.setText("Command completed"); refresh(); },
                e -> { if (selected() != null && selected().id.equals(world.id)) state.setText("Could not complete action: " + e.getMessage()); });
    }

    void refreshLog() {
        WorldInfo world = selected(); if (world == null || !reading.compareAndSet(false, true)) return;
        try {
            worker.submit(() -> {
                String text;
                try { text = actions.serverLog(world.id); } catch (Exception e) { text = "Console unavailable: " + e.getMessage(); }
                String log = text;
                SwingUtilities.invokeLater(() -> {
                    reading.set(false);
                    if (closed.get() || selected() == null) return;
                    if (!selected().id.equals(world.id)) { refreshLog(); return; }
                    worldConsole.setExternalRunning(world.running);
                    if (!output.getText().equals(log)) {
                        output.setText(log);
                        worldConsole.replaceFullLog(log);
                    }
                    state.setText(world.name + (world.running ? " · Online" : " · Stopped") + " · latest 64 KiB");
                });
            });
        } catch (RejectedExecutionException e) { reading.set(false); }
    }

    private <T> void submitWork(Callable<T> task, Consumer<T> success) {
        submitWork(task, success, e -> state.setText("Could not complete action: " + e.getMessage()));
    }

    private <T> void submitWork(Callable<T> task, Consumer<T> success, Consumer<Exception> failure) {
        if (closed.get()) return;
        try {
            worker.submit(() -> {
                try {
                    T result = task.call();
                    SwingUtilities.invokeLater(() -> { if (!closed.get()) success.accept(result); });
                } catch (Exception e) {
                    SwingUtilities.invokeLater(() -> { if (!closed.get()) failure.accept(e); });
                }
            });
        } catch (RejectedExecutionException ignored) { }
    }

    @Override public void close() {
        closed.set(true);
        timer.stop();
        worldConsole.close();
        worker.shutdownNow();
    }
}
