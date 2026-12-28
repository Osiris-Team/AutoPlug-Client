package com.osiris.autoplug.client.ui;

import com.osiris.autoplug.client.configs.*;
import com.osiris.dyml.SmartString;
import com.osiris.dyml.Yaml;
import com.osiris.dyml.YamlSection;
import com.osiris.jlib.logger.AL;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.io.File;
import java.util.*;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Minimal, searchable editor for all AutoPlug YAML configuration files.
 * Loads/saves off the EDT using AutoPlug's MyYaml classes (when available) or direct Yaml files,
 * rendering booleans as checkboxes, known enums as dropdowns, lists as editable entries, and comments as tooltips.
 */
final class AutoPlugConfigPanel extends JPanel implements AutoCloseable {
    private static final String[] CONFIG_FILES = {
            "general.yml", "updater.yml", "backup.yml", "restarter.yml",
            "web.yml", "ssh.yml", "mcp.yml", "safety.yml", "shared-files.yml", "logger.yml",
            "plugins.yml", "mods.yml", "system.yml"
    };

    private static final Map<String, String[]> KNOWN_CHOICES = new HashMap<>();
    static {
        KNOWN_CHOICES.put("theme", new String[]{"light", "dark", "darcula"});
        KNOWN_CHOICES.put("target-software", new String[]{"MINECRAFT_SERVER", "MINECRAFT_CLIENT", "MINDUSTRY_SERVER", "MINDUSTRY_CLIENT", "OTHER"});
        KNOWN_CHOICES.put("profile", new String[]{"NOTIFY", "MANUAL", "AUTOMATIC"});
        KNOWN_CHOICES.put("transport", new String[]{"http", "stdio"});
    }

    private final File configDir;
    private final Consumer<String> statusSink;
    private final JComboBox<String> fileSelector = new JComboBox<>(CONFIG_FILES);
    private final JTextField searchField = new JTextField(16);
    private final JPanel fieldsHost = DashboardTheme.transparent(DashboardTheme.verticalStack());
    private final JLabel infoLabel = new JLabel("Select a config file to edit AutoPlug settings.");
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "AutoPlug-ConfigEditor");
        t.setDaemon(true);
        return t;
    });
    private volatile boolean closed;
    private Yaml loadedYaml;
    private String loadedFileName;
    private final List<FieldBinding> bindings = new ArrayList<>();

    AutoPlugConfigPanel(File configDir, Consumer<String> statusSink) {
        super(new BorderLayout(0, 6));
        this.configDir = configDir;
        this.statusSink = statusSink != null ? statusSink : s -> {};
        setOpaque(false);
        setName("autoplug-config-panel");

        JPanel topBar = DashboardTheme.chromeBar(new BorderLayout(6, 0));
        JPanel left = DashboardTheme.transparent(new FlowLayout(FlowLayout.LEFT, 4, 0));
        fileSelector.setName("config-file-selector");
        DashboardTheme.compact(fileSelector);
        fileSelector.setToolTipText("Choose an AutoPlug configuration file");
        fileSelector.addActionListener(e -> loadSelectedAsync());
        left.add(fileSelector);

        searchField.setName("config-search");
        DashboardTheme.compact(searchField);
        searchField.setPreferredSize(new Dimension(165, 24));
        searchField.putClientProperty("JTextField.placeholderText", "Filter keys…");
        searchField.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            public void insertUpdate(javax.swing.event.DocumentEvent e) { applyFilter(); }
            public void removeUpdate(javax.swing.event.DocumentEvent e) { applyFilter(); }
            public void changedUpdate(javax.swing.event.DocumentEvent e) { applyFilter(); }
        });
        left.add(searchField);
        topBar.add(left, BorderLayout.CENTER);

        JPanel right = DashboardTheme.transparent(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        JButton saveBtn = DashboardTheme.primary(compactBtn("Save config", "save", this::saveAsync));
        saveBtn.setName("config-save");
        right.add(saveBtn);
        right.add(compactBtn("Reload", "refresh", this::loadSelectedAsync));
        right.add(compactIconBtn("Open config file", "folder", this::openCurrentFile));
        topBar.add(right, BorderLayout.EAST);
        add(topBar, BorderLayout.NORTH);

        fieldsHost.setBorder(new EmptyBorder(4, 4, 8, 4));
        JPanel topAnchor = DashboardTheme.transparent(new BorderLayout());
        topAnchor.add(fieldsHost, BorderLayout.NORTH);
        JScrollPane scroll = DashboardTheme.scroll(topAnchor);
        scroll.setBorder(BorderFactory.createLineBorder(DashboardTheme.borderColor(), 1, true));
        add(scroll, BorderLayout.CENTER);

        infoLabel.putClientProperty("html.disable", Boolean.TRUE);
        infoLabel.setFont(infoLabel.getFont().deriveFont(10.5f));
        DashboardTheme.tint(infoLabel, false);
        add(infoLabel, BorderLayout.SOUTH);

        loadSelectedAsync();
    }

    void loadSelectedAsync() {
        String name = String.valueOf(fileSelector.getSelectedItem());
        if (closed || name == null) return;
        infoLabel.setText("Loading " + name + "…");
        worker.submit(() -> {
            try {
                Yaml yaml = openYaml(name);
                List<SectionSnapshot> snapshots = extractLeafSections(yaml);
                SwingUtilities.invokeLater(() -> {
                    if (closed) return;
                    loadedYaml = yaml;
                    loadedFileName = name;
                    renderSections(snapshots);
                    infoLabel.setText(name + " · " + snapshots.size() + " editable entries");
                });
            } catch (Exception e) {
                SwingUtilities.invokeLater(() -> {
                    if (closed) return;
                    loadedYaml = null;
                    bindings.clear();
                    fieldsHost.removeAll();
                    JLabel msg = new JLabel("Could not load " + name + ": " + e.getMessage());
                    msg.putClientProperty("html.disable", Boolean.TRUE);
                    DashboardTheme.tint(msg, false);
                    msg.setBorder(new EmptyBorder(16, 12, 16, 12));
                    fieldsHost.add(msg);
                    fieldsHost.revalidate();
                    fieldsHost.repaint();
                    infoLabel.setText("Failed to load " + name);
                });
            }
        });
    }

    private Yaml openYaml(String name) throws Exception {
        boolean isDefaultDir = configDir.isDirectory()
                && configDir.getAbsoluteFile().equals(new File(System.getProperty("user.dir"), "autoplug").getAbsoluteFile());
        if (isDefaultDir && AL.isStarted) {
            try {
                switch (name) {
                    case "general.yml": return new GeneralConfig(false);
                    case "updater.yml": return new UpdaterConfig();
                    case "backup.yml": return new BackupConfig();
                    case "restarter.yml": return new RestarterConfig();
                    case "web.yml": return new WebConfig();
                    case "ssh.yml": return new SSHConfig();
                    case "mcp.yml": return new MCPConfig();
                    case "safety.yml": return new SafetyConfig();
                    case "shared-files.yml": return new SharedFilesConfig();
                    case "logger.yml": return new LoggerConfig();
                    case "plugins.yml": return new PluginsConfig();
                    case "mods.yml": return new ModsConfig();
                    case "system.yml": return new SystemConfig();
                    default: break;
                }
            } catch (Exception ignored) {
                // Fall back to direct Yaml file load if AutoPlug's logger/watchers are not initialized yet.
            }
        }
        File file = new File(configDir, name);
        if (!file.isFile()) return null;
        Yaml yaml = new Yaml(file);
        yaml.lockFile();
        try { yaml.load(); } finally { yaml.unlockFile(); }
        return yaml;
    }

    private List<SectionSnapshot> extractLeafSections(Yaml yaml) {
        List<SectionSnapshot> result = new ArrayList<>();
        if (yaml == null) return result;
        List<YamlSection> all = yaml.getAllLoaded();
        if (all == null) return result;
        Set<String> seen = new LinkedHashSet<>();
        for (YamlSection sec : all) {
            if (sec == null) continue;
            List<String> keys = sec.getKeys();
            if (keys == null || keys.size() <= 1) continue;
            List<YamlSection> children = sec.getChildSections();
            if (children != null && !children.isEmpty()) continue;
            String path = String.join(".", keys);
            if (!seen.add(path)) continue;
            String group = keys.size() >= 3 ? keys.get(1) : keys.get(0);
            String label = keys.size() >= 3 ? String.join(" / ", keys.subList(2, keys.size())) : keys.get(keys.size() - 1);
            List<String> values = new ArrayList<>();
            List<SmartString> raw = sec.getValues();
            if (raw != null) {
                for (SmartString s : raw) values.add(s == null || s.asString() == null ? "" : s.asString());
            }
            if (values.isEmpty() && sec.getDefValues() != null) {
                for (SmartString s : sec.getDefValues()) values.add(s == null || s.asString() == null ? "" : s.asString());
            }
            String comment = "";
            List<String> comments = sec.getComments();
            if (comments != null && !comments.isEmpty()) {
                StringBuilder cb = new StringBuilder();
                for (String c : comments) {
                    if (c == null) continue;
                    String trimmed = c.trim();
                    if (trimmed.isEmpty() || trimmed.startsWith("###")) continue;
                    if (cb.length() > 0) cb.append(' ');
                    cb.append(trimmed);
                }
                comment = cb.toString();
            }
            result.add(new SectionSnapshot(sec, path, group, label, keys.get(keys.size() - 1), values, comment));
        }
        return result;
    }

    private void renderSections(List<SectionSnapshot> snapshots) {
        fieldsHost.removeAll();
        bindings.clear();
        if (snapshots.isEmpty()) {
            JLabel empty = new JLabel("No keys found in this YAML file yet. Start AutoPlug once to populate defaults.");
            empty.putClientProperty("html.disable", Boolean.TRUE);
            DashboardTheme.tint(empty, false);
            empty.setBorder(new EmptyBorder(20, 12, 20, 12));
            fieldsHost.add(empty);
            fieldsHost.revalidate();
            fieldsHost.repaint();
            return;
        }
        String lastGroup = null;
        for (SectionSnapshot snap : snapshots) {
            JPanel groupHeader = null;
            if (!Objects.equals(lastGroup, snap.group)) {
                lastGroup = snap.group;
                groupHeader = DashboardComponents.sectionDivider(snap.group, null);
                groupHeader.setBorder(new EmptyBorder(8, 4, 2, 4));
                fieldsHost.add(groupHeader);
            }
            JPanel row = DashboardTheme.transparent(new BorderLayout(10, 0));
            row.setBorder(new EmptyBorder(3, 6, 3, 6));

            JPanel labelCol = DashboardTheme.transparent(new BorderLayout(0, 1));
            JLabel nameLbl = new JLabel(snap.label);
            nameLbl.putClientProperty("html.disable", Boolean.TRUE);
            nameLbl.setFont(nameLbl.getFont().deriveFont(Font.BOLD, 11.5f));
            nameLbl.setToolTipText(snap.comment.isEmpty() ? snap.path : snap.path + " — " + snap.comment);
            labelCol.add(nameLbl, BorderLayout.NORTH);

            if (!snap.comment.isEmpty()) {
                String shortComment = snap.comment.length() > 110 ? snap.comment.substring(0, 107) + "…" : snap.comment;
                JLabel hintLbl = new JLabel(shortComment);
                hintLbl.putClientProperty("html.disable", Boolean.TRUE);
                hintLbl.setFont(hintLbl.getFont().deriveFont(10f));
                hintLbl.setToolTipText(snap.comment);
                DashboardTheme.tint(hintLbl, false);
                labelCol.add(hintLbl, BorderLayout.SOUTH);
            }
            row.add(labelCol, BorderLayout.CENTER);

            JComponent editor;
            String firstVal = snap.values.isEmpty() ? "" : snap.values.get(0);
            String lowerVal = firstVal.trim().toLowerCase(Locale.ROOT);
            boolean isBool = snap.values.size() <= 1 && ("true".equals(lowerVal) || "false".equals(lowerVal));
            String[] choices = KNOWN_CHOICES.get(snap.leafKey.toLowerCase(Locale.ROOT));

            if (isBool) {
                JCheckBox cb = new JCheckBox("Enabled", Boolean.parseBoolean(lowerVal));
                cb.setOpaque(false);
                cb.setFont(cb.getFont().deriveFont(11.5f));
                cb.setPreferredSize(new Dimension(220, 24));
                editor = cb;
            } else if (choices != null && snap.values.size() <= 1) {
                JComboBox<String> combo = new JComboBox<>(choices);
                combo.setEditable(true);
                combo.setSelectedItem(firstVal);
                DashboardTheme.compact(combo);
                combo.setPreferredSize(new Dimension(220, 24));
                editor = combo;
            } else if (snap.values.size() > 1) {
                JTextField listField = new JTextField(String.join(", ", snap.values));
                DashboardTheme.compact(listField);
                listField.setPreferredSize(new Dimension(220, 24));
                listField.setToolTipText("Comma-separated list values");
                editor = listField;
            } else {
                JTextField textField = new JTextField(firstVal);
                DashboardTheme.compact(textField);
                textField.setPreferredSize(new Dimension(220, 24));
                editor = textField;
            }
            if (!snap.comment.isEmpty()) editor.setToolTipText(snap.comment);
            row.add(editor, BorderLayout.EAST);

            fieldsHost.add(row);
            bindings.add(new FieldBinding(snap, row, groupHeader, editor, snap.values.size() > 1));
        }
        applyFilter();
        fieldsHost.revalidate();
        fieldsHost.repaint();
    }

    private void applyFilter() {
        String q = searchField.getText().trim().toLowerCase(Locale.ROOT);
        Map<String, Boolean> groupVisible = new HashMap<>();
        for (FieldBinding b : bindings) {
            String hay = (b.snap.path + " " + b.snap.label + " " + b.snap.comment).toLowerCase(Locale.ROOT);
            boolean match = q.isEmpty() || hay.contains(q);
            b.row.setVisible(match);
            if (match) groupVisible.put(b.snap.group, Boolean.TRUE);
        }
        for (FieldBinding b : bindings) {
            if (b.groupHeader != null) b.groupHeader.setVisible(Boolean.TRUE.equals(groupVisible.get(b.snap.group)));
        }
        fieldsHost.revalidate();
        fieldsHost.repaint();
    }

    private void saveAsync() {
        Yaml yaml = loadedYaml;
        String fileName = loadedFileName;
        if (yaml == null || closed) return;

        List<Runnable> writes = new ArrayList<>();
        String newTheme = null;
        for (FieldBinding b : bindings) {
            if (b.editor instanceof JCheckBox) {
                String val = String.valueOf(((JCheckBox) b.editor).isSelected());
                writes.add(() -> b.snap.section.setValues(val));
            } else if (b.editor instanceof JComboBox) {
                Object item = ((JComboBox<?>) b.editor).getSelectedItem();
                String val = item == null ? "" : String.valueOf(item).trim();
                if ("general.yml".equals(fileName) && "theme".equalsIgnoreCase(b.snap.leafKey)) newTheme = val;
                writes.add(() -> b.snap.section.setValues(val));
            } else if (b.editor instanceof JTextField) {
                String val = ((JTextField) b.editor).getText().trim();
                if (b.isList) {
                    List<String> parts = new ArrayList<>();
                    for (String p : val.split(",")) {
                        if (!p.trim().isEmpty()) parts.add(p.trim());
                    }
                    writes.add(() -> b.snap.section.setValues(parts.toArray(new String[0])));
                } else {
                    writes.add(() -> b.snap.section.setValues(val));
                }
            }
        }
        final String themeToApply = newTheme;
        infoLabel.setText("Saving " + fileName + "…");
        worker.submit(() -> {
            try {
                yaml.lockFile();
                try {
                    for (Runnable write : writes) write.run();
                    yaml.save();
                } finally {
                    yaml.unlockFile();
                }
                SwingUtilities.invokeLater(() -> {
                    if (closed) return;
                    infoLabel.setText("Saved " + fileName);
                    statusSink.accept("Saved " + fileName);
                    if (themeToApply != null && MainWindow.GET != null && yaml instanceof GeneralConfig) {
                        MainWindow.GET.initTheme((GeneralConfig) yaml);
                    }
                });
            } catch (Exception e) {
                AL.warn("Failed to save " + fileName, e);
                SwingUtilities.invokeLater(() -> {
                    if (closed) return;
                    infoLabel.setText("Save failed: " + e.getMessage());
                    JOptionPane.showMessageDialog(this, "Could not save " + fileName + ":\n" + e.getMessage(),
                            "Config save failed", JOptionPane.ERROR_MESSAGE);
                });
            }
        });
    }

    private void openCurrentFile() {
        String name = String.valueOf(fileSelector.getSelectedItem());
        File file = new File(configDir, name);
        worker.submit(() -> {
            try {
                if (Desktop.isDesktopSupported()) {
                    Desktop.getDesktop().open(file.exists() ? file : configDir);
                }
            } catch (Exception e) {
                SwingUtilities.invokeLater(() -> infoLabel.setText("Could not open file: " + e.getMessage()));
            }
        });
    }

    private static JButton compactBtn(String text, String icon, Runnable action) {
        JButton b = new JButton(text, DashboardTheme.icon(icon, 12));
        DashboardTheme.compact(b);
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        b.addActionListener(e -> action.run());
        return b;
    }

    private static JButton compactIconBtn(String tooltip, String icon, Runnable action) {
        JButton b = new JButton(DashboardTheme.icon(icon, 13));
        b.setToolTipText(tooltip);
        b.getAccessibleContext().setAccessibleName(tooltip);
        b.setMargin(new Insets(0, 0, 0, 0));
        b.setPreferredSize(new Dimension(26, 24));
        b.setFocusPainted(false);
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        b.addActionListener(e -> action.run());
        return b;
    }

    @Override public void close() {
        closed = true;
        worker.shutdownNow();
    }

    private static final class SectionSnapshot {
        final YamlSection section;
        final String path, group, label, leafKey, comment;
        final List<String> values;
        SectionSnapshot(YamlSection section, String path, String group, String label, String leafKey, List<String> values, String comment) {
            this.section = section; this.path = path; this.group = group; this.label = label;
            this.leafKey = leafKey; this.values = values; this.comment = comment;
        }
    }

    private static final class FieldBinding {
        final SectionSnapshot snap;
        final JPanel row;
        final JPanel groupHeader;
        final JComponent editor;
        final boolean isList;
        FieldBinding(SectionSnapshot snap, JPanel row, JPanel groupHeader, JComponent editor, boolean isList) {
            this.snap = snap; this.row = row; this.groupHeader = groupHeader; this.editor = editor; this.isList = isList;
        }
    }
}
