package com.osiris.autoplug.client.ui;

import com.google.gson.*;
import com.osiris.autoplug.client.launcher.DownloadProgress;
import com.osiris.autoplug.client.tasks.updater.mods.ModrinthAPI;
import com.osiris.autoplug.client.ui.LauncherActions.ProfileInfo;

import javax.imageio.ImageIO;
import javax.swing.*;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.awt.datatransfer.DataFlavor;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Embeddable content & pack mixing workspace for Profiles and Worlds.
 * Features off-EDT file I/O, automatic archive type detection, drag-and-drop import,
 * full-spec hash-verified .mrpack import & export, automatic Modrinth required dependency resolution,
 * collection.json metadata registration, bulk SHA-1 update checks, and cross-profile mixing.
 */
final class PackContentPanel implements AutoCloseable {
    enum Category {
        MOD("Mods", "mod", "mods", ".jar"),
        PLUGIN("Plugins", "plugin", "plugins", ".jar"),
        RESOURCEPACK("Resource Packs", "resourcepack", "resourcepacks", ".zip"),
        SHADER("Shader Packs", "shader", "shaderpacks", ".zip"),
        DATAPACK("Datapacks", "datapack", "datapacks", ".zip"),
        MODPACK("Modpacks", "modpack", "mods", ".mrpack");

        final String label, modrinthType, folder, extension;
        Category(String label, String modrinthType, String folder, String extension) {
            this.label = label; this.modrinthType = modrinthType; this.folder = folder; this.extension = extension;
        }
        @Override public String toString() { return label; }
    }

    static final class MrpackManifest {
        final String name;
        final String gameVersion;
        final String loader;
        final String loaderVersion;

        MrpackManifest(String name, String gameVersion, String loader, String loaderVersion) {
            this.name = name == null ? "" : name;
            this.gameVersion = gameVersion == null || gameVersion.isEmpty() ? "1.21.1" : gameVersion;
            this.loader = loader == null || loader.isEmpty() ? "FABRIC" : loader;
            this.loaderVersion = loaderVersion == null ? "" : loaderVersion;
        }
    }

    static final class InstallReport {
        final String mainFileName;
        final String targetFolder;
        final int dependenciesInstalled;
        final int extractedFiles;

        InstallReport(String mainFileName, String targetFolder, int dependenciesInstalled, int extractedFiles) {
            this.mainFileName = mainFileName;
            this.targetFolder = targetFolder;
            this.dependenciesInstalled = dependenciesInstalled;
            this.extractedFiles = extractedFiles;
        }
    }

    private final boolean worldOnly;
    private final Runnable onContentChanged;
    private final ModrinthAPI modrinth = new ModrinthAPI();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "AutoPlug-Packs");
        t.setDaemon(true);
        return t;
    });
    private volatile boolean closed;

    private Path targetRoot;
    private String profileName = "";
    private String gameVersion = "";
    private String loader = "";
    private boolean targetIsServer;
    private List<ProfileInfo> mixableProfiles = Collections.emptyList();
    private final Map<Path, String> pendingUpdates = new LinkedHashMap<>();

    private final JPanel installedPanel;
    private final JPanel browsePanel;
    private JScrollPane installedScroll;
    private JScrollPane browseScroll;

    // Installed view
    private final JComboBox<String> installedFilter;
    private final DefaultTableModel installedModel = nonEditableModel("Name", "Category", "Status", "Size");
    private final JTable installedTable = styledTable(installedModel);
    private final List<InstalledItem> installedItems = new ArrayList<>();
    private final Map<Path, Icon> packIcons = new ConcurrentHashMap<>();
    private final JLabel installedStatus = new JLabel("Select a profile to view its packs — or drag & drop .jar / .zip / .mrpack files here.");

    // Browse & Mix view
    private final JComboBox<Category> browseCategory;
    private final JTextField browseSearch = new JTextField(16);
    private final JCheckBox anyVersionCheck = new JCheckBox("Any MC version");
    private final JLabel targetBadge = DashboardTheme.badge("No profile");
    private final DefaultTableModel browseModel = nonEditableModel("Name", "Author", "Downloads", "Summary");
    private final JTable browseTable = styledTable(browseModel);
    private final List<BrowseHit> browseHits = new ArrayList<>();
    private final JLabel browseStatus = new JLabel("Search Modrinth to mix Mods, Plugins, Modpacks, Resource Packs, Shaders, or Datapacks.");

    PackContentPanel(boolean worldOnly, Runnable onContentChanged) {
        this.worldOnly = worldOnly;
        this.onContentChanged = onContentChanged != null ? onContentChanged : () -> {};
        installedFilter = new JComboBox<>(worldOnly
                ? new String[]{"All", "Datapacks"}
                : new String[]{"All", "Mods", "Plugins", "Resource Packs", "Shader Packs", "Datapacks"});
        browseCategory = new JComboBox<>(worldOnly
                ? new Category[]{Category.DATAPACK}
                : new Category[]{Category.MOD, Category.PLUGIN, Category.MODPACK, Category.RESOURCEPACK, Category.SHADER, Category.DATAPACK});
        this.installedPanel = buildInstalledPanel();
        this.browsePanel = buildBrowsePanel();
        installedTable.getColumnModel().getColumn(0).setCellRenderer(new DefaultTableCellRenderer() {
            { putClientProperty("html.disable", Boolean.TRUE); }
            @Override public Component getTableCellRendererComponent(JTable table, Object value, boolean selected,
                                                                     boolean hasFocus, int row, int column) {
                super.getTableCellRendererComponent(table, value, selected, hasFocus, row, column);
                InstalledItem item = filteredItemAt(row);
                if (item != null) {
                    Icon custom = packIcons.get(item.path);
                    setIcon(custom != null ? custom : defaultCategoryIcon(item.category));
                    setIconTextGap(6);
                } else {
                    setIcon(null);
                }
                return this;
            }
        });
    }

    JPanel installedView() { return installedPanel; }
    JPanel browseView() { return browsePanel; }
    int installedCount() { return installedItems.size(); }

    /** Refreshes table viewport & border colors cleanly on live Light <-> Dark theme switches. */
    void updateThemeColors() {
        for (JScrollPane sp : new JScrollPane[]{installedScroll, browseScroll}) {
            if (sp == null) continue;
            sp.getViewport().setBackground(DashboardTheme.surfaceColor());
            sp.setBorder(BorderFactory.createLineBorder(DashboardTheme.borderColor(), 1, true));
        }
        DashboardTheme.refreshColors(installedPanel);
        DashboardTheme.refreshColors(browsePanel);
    }

    /** Concise breakdown of mixed content categories inside the active profile, e.g. "3 Mods · 1 Resource · 1 Shader". */
    String mixSummary() {
        if (installedItems.isEmpty()) return "";
        Map<Category, Integer> counts = new EnumMap<>(Category.class);
        for (InstalledItem item : installedItems) {
            if (item.enabled) counts.merge(item.category, 1, Integer::sum);
        }
        if (counts.isEmpty()) return installedItems.size() + " disabled";
        List<String> parts = new ArrayList<>();
        for (Map.Entry<Category, Integer> e : counts.entrySet()) {
            String shortName = e.getKey() == Category.RESOURCEPACK ? "Resource"
                    : e.getKey() == Category.SHADER ? "Shader"
                    : e.getKey() == Category.DATAPACK ? "Datapack"
                    : e.getKey() == Category.PLUGIN ? "Plugin" : "Mod";
            parts.add(e.getValue() + " " + shortName + (e.getValue() == 1 ? "" : "s"));
        }
        return String.join(" · ", parts);
    }

    void setTarget(Path root, String gameVersion, String loader, List<ProfileInfo> allProfiles) {
        setTarget(root, "", gameVersion, loader, false, allProfiles);
    }

    void setTarget(Path root, String profileName, String gameVersion, String loader, boolean isServer, List<ProfileInfo> allProfiles) {
        this.targetRoot = root == null ? null : root.toAbsolutePath().normalize();
        this.profileName = profileName == null ? "" : profileName.trim();
        this.gameVersion = gameVersion == null ? "" : gameVersion.trim();
        this.loader = loader == null ? "" : loader.trim();
        this.targetIsServer = isServer;
        this.pendingUpdates.clear();
        this.mixableProfiles = allProfiles == null ? Collections.emptyList() : new ArrayList<>(allProfiles);
        String tag = (this.loader.isEmpty() ? "Profile" : DashboardPanel.shortLoaderLabel(this.loader)) + " · Auto-version";
        targetBadge.setText(tag);
        targetBadge.setToolTipText(this.gameVersion.isEmpty()
                ? "Auto-adapts to target Minecraft version"
                : "Auto-adapts to target Minecraft version (currently " + this.gameVersion + ")");
        refreshInstalled();
    }

    private JPanel buildInstalledPanel() {
        JPanel panel = DashboardTheme.transparent(new BorderLayout(0, 4));
        panel.setName("inline-packs-installed");

        JPanel bar = DashboardTheme.transparent(new BorderLayout(6, 0));
        JPanel left = DashboardTheme.transparent(new FlowLayout(FlowLayout.LEFT, 4, 0));
        installedFilter.setName("packs-category-filter");
        DashboardTheme.compact(installedFilter);
        installedFilter.addActionListener(e -> refreshInstalled());
        left.add(installedFilter);
        bar.add(left, BorderLayout.WEST);

        JPanel right = DashboardTheme.transparent(new FlowLayout(FlowLayout.RIGHT, 3, 0));
        right.add(DashboardTheme.primary(compactBtn("Import / .mrpack", "import", this::importLocalFile)));
        if (!worldOnly) {
            JButton mixBtn = compactBtn("Mix from profile…", "clone", this::promptMixFromProfile);
            mixBtn.setName("packs-mix-from-profile");
            mixBtn.setToolTipText("Copy & mix Mods, Plugins, Resource Packs, Shaders, or Datapacks from another profile into this one");
            right.add(mixBtn);

            JButton checkUpBtn = compactBtn("Check updates", "update", this::checkInstalledUpdates);
            checkUpBtn.setName("packs-check-updates");
            checkUpBtn.setToolTipText("Check all installed packs for Modrinth updates via SHA-1");
            right.add(checkUpBtn);

            JButton exportBtn = compactBtn("Export .mrpack", "share", this::exportProfileBundle);
            exportBtn.setName("packs-export-mrpack");
            exportBtn.setToolTipText("Export this mixed profile as a shareable .mrpack bundle");
            right.add(exportBtn);
        }
        right.add(compactBtn("Toggle", "settings", this::toggleSelectedEnabled));
        right.add(compactBtn("Remove", "delete", this::deleteSelectedInstalled));
        right.add(compactBtn("Folder", "folder", this::openTargetFolder));
        bar.add(right, BorderLayout.EAST);
        panel.add(bar, BorderLayout.NORTH);

        installedScroll = tableScroll(installedTable);
        panel.add(installedScroll, BorderLayout.CENTER);

        // Drag-and-drop support directly onto the Packs table & panel
        installFileDropTarget(panel, this::importFilesOffEdt);
        installFileDropTarget(installedTable, this::importFilesOffEdt);

        installedStatus.putClientProperty("html.disable", Boolean.TRUE);
        installedStatus.setFont(installedStatus.getFont().deriveFont(10.5f));
        DashboardTheme.tint(installedStatus, false);
        panel.add(installedStatus, BorderLayout.SOUTH);
        return panel;
    }

    private JPanel buildBrowsePanel() {
        JPanel panel = DashboardTheme.transparent(new BorderLayout(0, 4));
        panel.setName("inline-packs-browse");

        JPanel bar = DashboardTheme.transparent(new BorderLayout(6, 0));
        JPanel left = DashboardTheme.transparent(new FlowLayout(FlowLayout.LEFT, 4, 0));
        browseCategory.setName("pack-browse-category");
        DashboardTheme.compact(browseCategory);
        browseSearch.setName("pack-browse-search");
        DashboardTheme.compact(browseSearch);
        browseSearch.setPreferredSize(new Dimension(170, 24));
        browseSearch.putClientProperty("JTextField.placeholderText", "Search Modrinth…");
        browseSearch.addActionListener(e -> searchModrinth());

        anyVersionCheck.setOpaque(false);
        anyVersionCheck.setFont(anyVersionCheck.getFont().deriveFont(11f));
        anyVersionCheck.setToolTipText("Allow mixing packs across Minecraft versions (handy for Resource Packs, Shaders & Datapacks)");

        left.add(browseCategory);
        left.add(browseSearch);
        left.add(anyVersionCheck);
        left.add(DashboardTheme.primary(compactBtn("Search", "ping", this::searchModrinth)));
        bar.add(left, BorderLayout.CENTER);

        JPanel right = DashboardTheme.transparent(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        right.add(targetBadge);
        JButton installBtn = DashboardTheme.primary(compactBtn("Add to profile", "import", this::installSelectedHit));
        installBtn.setName("pack-browse-install");
        right.add(installBtn);
        bar.add(right, BorderLayout.EAST);
        panel.add(bar, BorderLayout.NORTH);

        browseScroll = tableScroll(browseTable);
        panel.add(browseScroll, BorderLayout.CENTER);

        browseStatus.putClientProperty("html.disable", Boolean.TRUE);
        browseStatus.setFont(browseStatus.getFont().deriveFont(10.5f));
        DashboardTheme.tint(browseStatus, false);
        panel.add(browseStatus, BorderLayout.SOUTH);
        return panel;
    }

    void refreshInstalled() {
        installedItems.clear();
        installedModel.setRowCount(0);
        if (targetRoot == null) {
            installedStatus.setText("Select a profile to manage its packs.");
            return;
        }
        String filter = String.valueOf(installedFilter.getSelectedItem());
        List<InstalledItem> allItems = scanInstalled(targetRoot, worldOnly, "All");
        List<InstalledItem> filtered = "All".equals(filter) ? allItems : scanInstalled(targetRoot, worldOnly, filter);
        installedItems.addAll(allItems);
        for (InstalledItem item : filtered) {
            String updateNote = pendingUpdates.get(item.path);
            String stateText = !item.enabled ? "Disabled" : (updateNote != null ? "Update → " + updateNote : "Enabled");
            installedModel.addRow(new Object[]{
                    item.displayName, item.category.label, stateText,
                    DashboardPanel.readableSize(item.sizeBytes)
            });
        }
        String mix = mixSummary();
        installedStatus.setText(allItems.isEmpty()
                ? "Empty profile — drag & drop .jar/.zip/.mrpack here, mix from another profile, or use Discover."
                : allItems.size() + " pack" + (allItems.size() == 1 ? "" : "s") + (mix.isEmpty() ? "" : " · " + mix));
        loadPackIconsAsync(filtered);
        onContentChanged.run();
    }

    private void loadPackIconsAsync(List<InstalledItem> items) {
        List<Path> pending = new ArrayList<>();
        for (InstalledItem item : items) {
            if (!packIcons.containsKey(item.path)) pending.add(item.path);
        }
        if (pending.isEmpty() || closed) return;
        worker.submit(() -> {
            boolean any = false;
            for (Path p : pending) {
                if (closed) return;
                BufferedImage img = extractPackIcon(p);
                if (img != null) {
                    packIcons.put(p, new ImageIcon(renderPackThumbnail(img, 18)));
                    any = true;
                }
            }
            if (any && !closed) SwingUtilities.invokeLater(installedTable::repaint);
        });
    }

    /** Extracts pack.png (for Resource Packs / Datapacks / Shaders) or declared mod icon PNG from an archive. */
    static BufferedImage extractPackIcon(Path archive) {
        if (archive == null || !Files.isRegularFile(archive)) return null;
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            ZipEntry iconEntry = zip.getEntry("pack.png");
            if (iconEntry == null) {
                ZipEntry fabricEntry = zip.getEntry("fabric.mod.json");
                if (fabricEntry != null) {
                    try (InputStream in = zip.getInputStream(fabricEntry);
                         InputStreamReader r = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                        JsonElement el = JsonParser.parseReader(r);
                        if (el != null && el.isJsonObject()) {
                            JsonElement iconEl = el.getAsJsonObject().get("icon");
                            if (iconEl != null && iconEl.isJsonPrimitive()) {
                                String iconPath = iconEl.getAsString().trim();
                                if (iconPath.startsWith("/")) iconPath = iconPath.substring(1);
                                if (!iconPath.isEmpty()) iconEntry = zip.getEntry(iconPath);
                            }
                        }
                    } catch (Exception ignored) { }
                }
            }
            if (iconEntry == null) iconEntry = zip.getEntry("icon.png");
            if (iconEntry == null || iconEntry.getSize() > 4L * 1024 * 1024) return null;
            try (InputStream in = zip.getInputStream(iconEntry)) {
                return ImageIO.read(in);
            }
        } catch (Exception ignored) {
            return null;
        }
    }

    private static BufferedImage renderPackThumbnail(BufferedImage src, int size) {
        BufferedImage out = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setClip(new RoundRectangle2D.Float(0, 0, size, size, 4f, 4f));
        g.drawImage(src, 0, 0, size, size, null);
        g.dispose();
        return out;
    }

    private static Icon defaultCategoryIcon(Category cat) {
        switch (cat) {
            case RESOURCEPACK: return DashboardTheme.icon("palette", 13);
            case SHADER: return DashboardTheme.icon("sun", 13);
            case DATAPACK: return DashboardTheme.icon("world", 13);
            case PLUGIN: return DashboardTheme.icon("server", 13);
            default: return DashboardTheme.icon("mods", 13);
        }
    }

    static List<InstalledItem> scanInstalled(Path root, boolean worldOnly, String filter) {
        List<InstalledItem> result = new ArrayList<>();
        if (root == null) return result;
        Category[] categories = worldOnly
                ? new Category[]{Category.DATAPACK}
                : new Category[]{Category.MOD, Category.PLUGIN, Category.RESOURCEPACK, Category.SHADER, Category.DATAPACK};
        for (Category cat : categories) {
            if (!"All".equals(filter) && !cat.label.equals(filter)) continue;
            Path dir = root.resolve(cat.folder);
            if (!Files.isDirectory(dir)) continue;
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
                for (Path p : stream) {
                    if (!Files.isRegularFile(p)) continue;
                    String fn = p.getFileName().toString();
                    boolean enabled = fn.toLowerCase(Locale.ROOT).endsWith(cat.extension);
                    boolean disabled = fn.toLowerCase(Locale.ROOT).endsWith(cat.extension + ".disabled");
                    if (!enabled && !disabled) continue;
                    String display = disabled ? fn.substring(0, fn.length() - ".disabled".length()) : fn;
                    long size = 0;
                    try { size = Files.size(p); } catch (IOException ignored) { }
                    result.add(new InstalledItem(p, display, cat, enabled, size));
                }
            } catch (IOException ignored) { }
        }
        result.sort(Comparator.comparing((InstalledItem i) -> i.category.label).thenComparing(i -> i.displayName, String.CASE_INSENSITIVE_ORDER));
        return result;
    }

    /** Auto-detects the Minecraft content category from an archive's internal descriptors (fabric.mod.json, plugin.yml, shaders/, pack.mcmeta, etc.). */
    static Category detectCategory(Path file, boolean worldOnly, Path profileRoot) {
        if (file == null) return Category.MOD;
        String lower = file.getFileName().toString().toLowerCase(Locale.ROOT);
        if (lower.endsWith(".mrpack")) return Category.MODPACK;
        if (worldOnly) return Category.DATAPACK;
        if (Files.isRegularFile(file)) {
            try (ZipFile zip = new ZipFile(file.toFile())) {
                if (lower.endsWith(".jar")) {
                    if (zip.getEntry("fabric.mod.json") != null || zip.getEntry("quilt.mod.json") != null
                            || zip.getEntry("META-INF/mods.toml") != null || zip.getEntry("META-INF/neoforge.mods.toml") != null
                            || zip.getEntry("mcmod.info") != null) {
                        return Category.MOD;
                    }
                    if (zip.getEntry("plugin.yml") != null || zip.getEntry("paper-plugin.yml") != null
                            || zip.getEntry("bungee.yml") != null || zip.getEntry("velocity-plugin.json") != null) {
                        return Category.PLUGIN;
                    }
                } else if (lower.endsWith(".zip")) {
                    boolean hasShaders = false, hasData = false, hasAssets = false;
                    Enumeration<? extends ZipEntry> entries = zip.entries();
                    int inspected = 0;
                    while (entries.hasMoreElements() && inspected++ < 400) {
                        String n = entries.nextElement().getName().replace('\\', '/').toLowerCase(Locale.ROOT);
                        if (n.startsWith("shaders/") || n.contains("/shaders/")) { hasShaders = true; break; }
                        if (n.startsWith("data/")) hasData = true;
                        if (n.startsWith("assets/")) hasAssets = true;
                    }
                    if (hasShaders) return Category.SHADER;
                    if (hasData && !hasAssets) return Category.DATAPACK;
                    if (hasAssets) return Category.RESOURCEPACK;
                }
            } catch (IOException ignored) { }
        }
        if (lower.endsWith(".jar")) {
            return (profileRoot != null && Files.isDirectory(profileRoot.resolve("plugins")) && !Files.isDirectory(profileRoot.resolve("mods")))
                    ? Category.PLUGIN : Category.MOD;
        }
        return Category.RESOURCEPACK;
    }

    /** Installs a TransferHandler accepting dragged .jar / .zip / .mrpack files from the OS file manager. */
    static void installFileDropTarget(JComponent target, Consumer<List<Path>> onDrop) {
        if (target == null || onDrop == null) return;
        target.setTransferHandler(new TransferHandler() {
            @Override public boolean canImport(TransferSupport support) {
                return support.isDataFlavorSupported(DataFlavor.javaFileListFlavor);
            }
            @Override @SuppressWarnings("unchecked")
            public boolean importData(TransferSupport support) {
                if (!canImport(support)) return false;
                try {
                    List<File> files = (List<File>) support.getTransferable().getTransferData(DataFlavor.javaFileListFlavor);
                    List<Path> valid = new ArrayList<>();
                    for (File f : files) {
                        if (!f.isFile()) continue;
                        String n = f.getName().toLowerCase(Locale.ROOT);
                        if (n.endsWith(".jar") || n.endsWith(".zip") || n.endsWith(".mrpack")) valid.add(f.toPath());
                    }
                    if (valid.isEmpty()) return false;
                    onDrop.accept(valid);
                    return true;
                } catch (Exception ignored) {
                    return false;
                }
            }
        });
    }

    static Path toggleDisabled(Path path) throws IOException {
        String name = path.getFileName().toString();
        String toggled = name.endsWith(".disabled") ? name.substring(0, name.length() - ".disabled".length()) : name + ".disabled";
        Path target = path.resolveSibling(toggled);
        return Files.move(path, target, StandardCopyOption.REPLACE_EXISTING);
    }

    /** Copies selected pack categories from sourceProfileDir into targetProfileDir without deleting existing packs. */
    static int mixPacksFromProfile(Path sourceProfileDir, Path targetProfileDir, Set<Category> categories) throws IOException {
        if (sourceProfileDir == null || targetProfileDir == null || categories == null || categories.isEmpty()) return 0;
        Path srcNorm = sourceProfileDir.toAbsolutePath().normalize();
        Path dstNorm = targetProfileDir.toAbsolutePath().normalize();
        if (srcNorm.equals(dstNorm)) return 0;
        int copied = 0;
        for (Category cat : categories) {
            if (cat == Category.MODPACK) continue;
            Path srcDir = srcNorm.resolve(cat.folder);
            if (!Files.isDirectory(srcDir)) continue;
            Path dstDir = dstNorm.resolve(cat.folder);
            Files.createDirectories(dstDir);
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(srcDir)) {
                for (Path file : stream) {
                    if (!Files.isRegularFile(file) || Files.isSymbolicLink(file)) continue;
                    String fn = file.getFileName().toString().toLowerCase(Locale.ROOT);
                    if (!fn.endsWith(cat.extension) && !fn.endsWith(cat.extension + ".disabled")) continue;
                    Path dest = safeResolve(dstDir, file.getFileName().toString());
                    Files.copy(file, dest, StandardCopyOption.REPLACE_EXISTING);
                    copied++;
                }
            }
        }
        return copied;
    }

    /** Parses modrinth.index.json inside a .mrpack to extract pack name, MC version, and loader/loaderVersion. */
    static MrpackManifest readMrpackManifest(Path mrpack) throws IOException {
        try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(mrpack))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if ("modrinth.index.json".equals(entry.getName().replace('\\', '/'))) {
                    ByteArrayOutputStream buf = new ByteArrayOutputStream();
                    byte[] tmp = new byte[8192]; int n;
                    while ((n = zis.read(tmp)) != -1) buf.write(tmp, 0, n);
                    JsonObject idx = JsonParser.parseString(new String(buf.toByteArray(), StandardCharsets.UTF_8)).getAsJsonObject();
                    String name = str(idx, "name");
                    String mcVer = "1.21.1";
                    String loader = "VANILLA";
                    String loaderVer = "";
                    if (idx.has("dependencies") && idx.get("dependencies").isJsonObject()) {
                        JsonObject deps = idx.getAsJsonObject("dependencies");
                        if (deps.has("minecraft")) mcVer = deps.get("minecraft").getAsString();
                        if (deps.has("fabric-loader")) { loader = "FABRIC"; loaderVer = deps.get("fabric-loader").getAsString(); }
                        else if (deps.has("quilt-loader")) { loader = "QUILT"; loaderVer = deps.get("quilt-loader").getAsString(); }
                        else if (deps.has("neoforge")) { loader = "NEOFORGE"; loaderVer = deps.get("neoforge").getAsString(); }
                        else if (deps.has("forge")) { loader = "FORGE"; loaderVer = deps.get("forge").getAsString(); }
                    }
                    return new MrpackManifest(name, mcVer, loader, loaderVer);
                }
            }
        }
        return new MrpackManifest(mrpack.getFileName().toString(), "1.21.1", "FABRIC", "");
    }

    static int installMrpack(Path mrpack, Path profileDir) throws IOException {
        return installMrpack(mrpack, profileDir, false);
    }

    /**
     * Full-spec secure .mrpack installer:
     * - enforces zip-slip safety on overrides and files
     * - respects client/server environment filters in modrinth.index.json
     * - enforces HTTPS on all download URLs
     * - verifies SHA-512 / SHA-1 hashes on every downloaded file before placing it in the profile
     */
    static int installMrpack(Path mrpack, Path profileDir, boolean isServer) throws IOException {
        int count = 0;
        JsonObject index = null;
        try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(mrpack))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                String name = entry.getName().replace('\\', '/');
                if ("modrinth.index.json".equals(name)) {
                    ByteArrayOutputStream buf = new ByteArrayOutputStream();
                    byte[] tmp = new byte[8192]; int n;
                    while ((n = zis.read(tmp)) != -1) buf.write(tmp, 0, n);
                    index = JsonParser.parseString(new String(buf.toByteArray(), StandardCharsets.UTF_8)).getAsJsonObject();
                } else if (!entry.isDirectory() && isApplicableOverride(name, isServer)) {
                    String rel = name.substring(name.indexOf('/') + 1);
                    if (rel.isEmpty()) continue;
                    Path dest = safeResolve(profileDir, rel);
                    Files.createDirectories(dest.getParent());
                    Files.copy(zis, dest, StandardCopyOption.REPLACE_EXISTING);
                    count++;
                }
            }
        }
        if (index != null && index.has("files") && index.get("files").isJsonArray()) {
            for (JsonElement el : index.getAsJsonArray("files")) {
                JsonObject f = el.getAsJsonObject();
                if (!isApplicableEnv(f, isServer)) continue;
                if (!f.has("path") || !f.has("downloads")) continue;
                JsonArray downloads = f.getAsJsonArray("downloads");
                if (downloads.size() == 0) continue;
                Path dest = safeResolve(profileDir, f.get("path").getAsString());
                String sha512 = hashField(f, "sha512");
                String sha1 = hashField(f, "sha1");
                IOException lastErr = null;
                boolean downloaded = false;
                for (JsonElement urlEl : downloads) {
                    String url = urlEl.getAsString();
                    if (!url.startsWith("https://")) continue;
                    try {
                        downloadAndVerify(url, dest, dest.getFileName().toString(), sha512, sha1);
                        downloaded = true;
                        break;
                    } catch (IOException ex) {
                        lastErr = ex;
                    }
                }
                if (!downloaded) {
                    throw lastErr != null ? lastErr : new IOException("No valid HTTPS download URL for " + f.get("path").getAsString());
                }
                count++;
            }
        }
        return count;
    }

    private static boolean isApplicableOverride(String entryName, boolean isServer) {
        if (entryName.startsWith("overrides/")) return true;
        return isServer ? entryName.startsWith("server-overrides/") : entryName.startsWith("client-overrides/");
    }

    static boolean isApplicableEnv(JsonObject fileEntry, boolean isServer) {
        if (fileEntry == null || !fileEntry.has("env") || !fileEntry.get("env").isJsonObject()) return true;
        JsonObject env = fileEntry.getAsJsonObject("env");
        String side = isServer ? "server" : "client";
        return !env.has(side) || !"unsupported".equalsIgnoreCase(env.get(side).getAsString());
    }

    /** Exports a profile's mixed content (mods, plugins, resourcepacks, shaderpacks, datapacks) into a shareable .mrpack bundle. */
    static int exportMrpack(Path profileDir, String packName, String mcVersion, String loader, Path destFile) throws IOException {
        JsonObject index = new JsonObject();
        index.addProperty("formatVersion", 1);
        index.addProperty("game", "minecraft");
        index.addProperty("versionId", "1.0.0");
        index.addProperty("name", packName == null || packName.isEmpty() ? profileDir.getFileName().toString() : packName);
        index.addProperty("summary", "Exported mixed profile bundle from AutoPlug");
        index.add("files", new JsonArray());
        JsonObject deps = new JsonObject();
        deps.addProperty("minecraft", mcVersion == null || mcVersion.isEmpty() ? "1.21.1" : mcVersion);
        if (loader != null && !"VANILLA".equalsIgnoreCase(loader)) {
            String key = "FABRIC".equalsIgnoreCase(loader) ? "fabric-loader"
                    : "QUILT".equalsIgnoreCase(loader) ? "quilt-loader"
                    : "NEOFORGE".equalsIgnoreCase(loader) ? "neoforge"
                    : "FORGE".equalsIgnoreCase(loader) ? "forge" : "";
            if (!key.isEmpty()) deps.addProperty(key, "*");
        }
        index.add("dependencies", deps);

        List<InstalledItem> items = scanInstalled(profileDir, false, "All");
        int count = 0;
        if (destFile.getParent() != null) Files.createDirectories(destFile.getParent());
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(destFile))) {
            zos.putNextEntry(new ZipEntry("modrinth.index.json"));
            zos.write(new GsonBuilder().setPrettyPrinting().create().toJson(index).getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            for (InstalledItem item : items) {
                if (!item.enabled || !Files.isRegularFile(item.path)) continue;
                String entryPath = "overrides/" + item.category.folder + "/" + item.path.getFileName();
                zos.putNextEntry(new ZipEntry(entryPath));
                Files.copy(item.path, zos);
                zos.closeEntry();
                count++;
            }
        }
        return count;
    }

    /**
     * Installs a Modrinth project into {@code profileDir}, automatically resolving & installing
     * required Modrinth dependencies, verifying SHA-512/SHA-1 hashes, and recording {@code modrinthId}
     * inside {@code collection.json} for automatic cross-version upgrades/downgrades.
     */
    static InstallReport installModrinthProjectWithDeps(ModrinthAPI api, String projectId, String displayName, Category cat,
                                                        Path profileDir, String gameVersion, String loader, boolean isServer) throws IOException {
        Set<String> visited = new HashSet<>();
        visited.add(projectId);
        JsonObject rel = pickBestRelease(api, projectId, cat, gameVersion, loader);
        JsonObject file = pickPrimaryFile(rel);
        String url = file.get("url").getAsString();
        String fileName = file.get("filename").getAsString();
        String sha512 = hashField(file, "sha512");
        String sha1 = hashField(file, "sha1");

        if (cat == Category.MODPACK || fileName.toLowerCase(Locale.ROOT).endsWith(".mrpack")) {
            Path tmp = Files.createTempFile("autoplug-mrpack-", ".mrpack");
            try {
                downloadAndVerify(url, tmp, fileName, sha512, sha1);
                int extracted = installMrpack(tmp, profileDir, isServer);
                return new InstallReport(fileName, "profile", 0, extracted);
            } finally { Files.deleteIfExists(tmp); }
        }

        Path destDir = profileDir.resolve(cat.folder);
        Files.createDirectories(destDir);
        Path dest = safeResolve(destDir, fileName);
        downloadAndVerify(url, dest, fileName, sha512, sha1);
        if (fileName.toLowerCase(Locale.ROOT).endsWith(".jar")) {
            recordCollectionMetadata(profileDir, fileName, displayName, projectId);
        }

        int depsInstalled = 0;
        if (rel.has("dependencies") && rel.get("dependencies").isJsonArray()) {
            depsInstalled = installRequiredDependencies(api, rel.getAsJsonArray("dependencies"), cat, profileDir, gameVersion, loader, visited, 0);
        }
        return new InstallReport(fileName, cat.folder, depsInstalled, 1);
    }

    private static int installRequiredDependencies(ModrinthAPI api, JsonArray dependencies, Category parentCat,
                                                   Path profileDir, String gameVersion, String loader,
                                                   Set<String> visited, int depth) {
        if (depth >= 2 || dependencies == null) return 0;
        int installed = 0;
        Set<String> knownIds = readCollectionModrinthIds(profileDir);
        for (JsonElement el : dependencies) {
            if (!el.isJsonObject()) continue;
            JsonObject dep = el.getAsJsonObject();
            if (!"required".equalsIgnoreCase(str(dep, "dependency_type"))) continue;
            String depProjectId = str(dep, "project_id");
            String depVersionId = str(dep, "version_id");
            if (depProjectId.isEmpty() && depVersionId.isEmpty()) continue;
            String key = !depProjectId.isEmpty() ? depProjectId : depVersionId;
            if (!visited.add(key) || (!depProjectId.isEmpty() && knownIds.contains(depProjectId))) continue;
            try {
                JsonObject depRel = !depVersionId.isEmpty()
                        ? api.versionMetadata(depVersionId)
                        : pickBestRelease(api, depProjectId, parentCat, gameVersion, loader);
                if (depProjectId.isEmpty()) depProjectId = str(depRel, "project_id");
                if (!depProjectId.isEmpty() && knownIds.contains(depProjectId)) continue;
                JsonObject file = pickPrimaryFile(depRel);
                String url = file.get("url").getAsString();
                String fileName = file.get("filename").getAsString();
                Path destDir = profileDir.resolve(parentCat.folder);
                Files.createDirectories(destDir);
                Path dest = safeResolve(destDir, fileName);
                if (!Files.exists(dest)) {
                    downloadAndVerify(url, dest, fileName, hashField(file, "sha512"), hashField(file, "sha1"));
                    if (fileName.toLowerCase(Locale.ROOT).endsWith(".jar")) {
                        recordCollectionMetadata(profileDir, fileName, fileName, depProjectId);
                    }
                    installed++;
                    if (depRel.has("dependencies") && depRel.get("dependencies").isJsonArray()) {
                        installed += installRequiredDependencies(api, depRel.getAsJsonArray("dependencies"),
                                parentCat, profileDir, gameVersion, loader, visited, depth + 1);
                    }
                }
            } catch (Exception ignored) { }
        }
        return installed;
    }

    private static JsonObject pickBestRelease(ModrinthAPI api, String projectId, Category cat, String gameVersion, String loader) throws IOException {
        String loaderFilter = (cat == Category.MOD || cat == Category.PLUGIN || cat == Category.MODPACK) ? loader : "";
        JsonArray versions = api.versionsMatching(projectId, gameVersion, loaderFilter);
        if (versions.size() == 0) versions = api.versionsMatching(projectId, "", loaderFilter);
        if (versions.size() == 0) versions = api.versionsMatching(projectId, "", "");
        if (versions.size() == 0) throw new IOException("No downloadable release found on Modrinth.");
        return versions.get(0).getAsJsonObject();
    }

    private static JsonObject pickPrimaryFile(JsonObject release) throws IOException {
        JsonArray files = release.getAsJsonArray("files");
        if (files == null || files.size() == 0) throw new IOException("Release has no files.");
        JsonObject primary = files.get(0).getAsJsonObject();
        for (JsonElement fe : files) {
            JsonObject f = fe.getAsJsonObject();
            if (f.has("primary") && f.get("primary").getAsBoolean()) return f;
        }
        return primary;
    }

    /** Records an installed artifact's Modrinth project ID into collection.json so auto-upgrade/downgrade tracks it. */
    static void recordCollectionMetadata(Path profileDir, String fileName, String displayName, String modrinthId) {
        if (profileDir == null || fileName == null || fileName.isEmpty() || modrinthId == null || modrinthId.isEmpty()) return;
        Path meta = profileDir.resolve("collection.json");
        try {
            JsonObject root = Files.isRegularFile(meta)
                    ? JsonParser.parseString(new String(Files.readAllBytes(meta), StandardCharsets.UTF_8)).getAsJsonObject()
                    : new JsonObject();
            JsonArray entries = root.has("entries") && root.get("entries").isJsonArray()
                    ? root.getAsJsonArray("entries") : new JsonArray();
            boolean updated = false;
            for (JsonElement el : entries) {
                if (!el.isJsonObject()) continue;
                JsonObject o = el.getAsJsonObject();
                if (fileName.equals(str(o, "file"))) {
                    o.addProperty("modrinthId", modrinthId);
                    updated = true;
                    break;
                }
            }
            if (!updated) {
                JsonObject entry = new JsonObject();
                entry.addProperty("file", fileName);
                entry.addProperty("name", displayName == null || displayName.isEmpty() ? fileName : displayName);
                entry.addProperty("modrinthId", modrinthId);
                entries.add(entry);
            }
            root.add("entries", entries);
            Files.write(meta, new GsonBuilder().setPrettyPrinting().create().toJson(root).getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) { }
    }

    /** Reads all Modrinth project IDs already recorded in collection.json for the given profile directory. */
    static Set<String> readCollectionModrinthIds(Path profileDir) {
        Set<String> ids = new HashSet<>();
        if (profileDir == null) return ids;
        Path meta = profileDir.resolve("collection.json");
        if (!Files.isRegularFile(meta)) return ids;
        try {
            JsonObject root = JsonParser.parseString(new String(Files.readAllBytes(meta), StandardCharsets.UTF_8)).getAsJsonObject();
            if (root.has("entries") && root.get("entries").isJsonArray()) {
                for (JsonElement el : root.getAsJsonArray("entries")) {
                    if (!el.isJsonObject()) continue;
                    String id = str(el.getAsJsonObject(), "modrinthId");
                    if (!id.isEmpty()) ids.add(id);
                }
            }
        } catch (Exception ignored) { }
        return ids;
    }

    static Path safeResolve(Path root, String relative) throws IOException {
        Path normalized = root.resolve(relative).normalize();
        if (!normalized.startsWith(root.normalize())) throw new IOException("Blocked unsafe path outside profile: " + relative);
        return normalized;
    }

    private void promptMixFromProfile() {
        if (targetRoot == null) return;
        List<ProfileInfo> sources = new ArrayList<>();
        for (ProfileInfo p : mixableProfiles) {
            if (p.directory != null && !p.directory.isEmpty()
                    && !Paths.get(p.directory).toAbsolutePath().normalize().equals(targetRoot)) {
                sources.add(p);
            }
        }
        if (sources.isEmpty()) {
            installedStatus.setText("No other profiles available to mix from.");
            return;
        }
        JComboBox<ProfileInfo> sourceCombo = new JComboBox<>(sources.toArray(new ProfileInfo[0]));
        JCheckBox cbMods = new JCheckBox("Mods", true);
        JCheckBox cbPlugins = new JCheckBox("Plugins", true);
        JCheckBox cbRes = new JCheckBox("Resource Packs", true);
        JCheckBox cbShaders = new JCheckBox("Shader Packs", true);
        JCheckBox cbData = new JCheckBox("Datapacks", true);
        JPanel checks = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        checks.add(cbMods); checks.add(cbPlugins); checks.add(cbRes); checks.add(cbShaders); checks.add(cbData);
        JPanel form = new JPanel(new BorderLayout(0, 8));
        form.add(new JLabel("Copy & mix packs into this profile from:"), BorderLayout.NORTH);
        form.add(sourceCombo, BorderLayout.CENTER);
        form.add(checks, BorderLayout.SOUTH);
        if (JOptionPane.showConfirmDialog(installedPanel, form, "Mix packs from another profile", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return;
        ProfileInfo src = (ProfileInfo) sourceCombo.getSelectedItem();
        if (src == null) return;
        Set<Category> selectedCats = EnumSet.noneOf(Category.class);
        if (cbMods.isSelected()) selectedCats.add(Category.MOD);
        if (cbPlugins.isSelected()) selectedCats.add(Category.PLUGIN);
        if (cbRes.isSelected()) selectedCats.add(Category.RESOURCEPACK);
        if (cbShaders.isSelected()) selectedCats.add(Category.SHADER);
        if (cbData.isSelected()) selectedCats.add(Category.DATAPACK);
        if (selectedCats.isEmpty()) return;

        Path srcPath = Paths.get(src.directory);
        Path dstPath = targetRoot;
        installedStatus.setText("Mixing packs from " + src.name + "…");
        worker.submit(() -> {
            try {
                int copied = mixPacksFromProfile(srcPath, dstPath, selectedCats);
                SwingUtilities.invokeLater(() -> {
                    if (closed) return;
                    refreshInstalled();
                    installedStatus.setText(copied == 0
                            ? "No matching packs found in " + src.name + "."
                            : "Mixed " + copied + " pack" + (copied == 1 ? "" : "s") + " from " + src.name + "!");
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> { if (!closed) installedStatus.setText("Mix failed: " + ex.getMessage()); });
            }
        });
    }

    private void checkInstalledUpdates() {
        if (targetRoot == null || installedItems.isEmpty()) {
            installedStatus.setText("No installed packs to check.");
            return;
        }
        List<InstalledItem> snapshot = new ArrayList<>(installedItems);
        String ver = gameVersion;
        String ldr = loader;
        installedStatus.setText("Checking " + snapshot.size() + " installed packs on Modrinth…");
        worker.submit(() -> {
            try {
                Map<String, InstalledItem> bySha1 = new LinkedHashMap<>();
                for (InstalledItem item : snapshot) {
                    if (!item.enabled || !Files.isRegularFile(item.path)) continue;
                    String sha1 = computeHash(item.path, "SHA-1");
                    bySha1.put(sha1, item);
                }
                JsonObject updates = modrinth.latestUpdatesBySha1(bySha1.keySet(), ver, ldr);
                Map<Path, String> foundUpdates = new LinkedHashMap<>();
                for (Map.Entry<String, InstalledItem> e : bySha1.entrySet()) {
                    String currentHash = e.getKey();
                    if (!updates.has(currentHash) || !updates.get(currentHash).isJsonObject()) continue;
                    JsonObject latest = updates.getAsJsonObject(currentHash);
                    JsonObject file = pickPrimaryFile(latest);
                    String latestSha1 = hashField(file, "sha1");
                    if (!latestSha1.isEmpty() && !latestSha1.equalsIgnoreCase(currentHash)) {
                        foundUpdates.put(e.getValue().path, str(latest, "version_number"));
                    }
                }
                SwingUtilities.invokeLater(() -> {
                    if (closed) return;
                    pendingUpdates.clear();
                    pendingUpdates.putAll(foundUpdates);
                    refreshInstalled();
                    installedStatus.setText(foundUpdates.isEmpty()
                            ? "All " + bySha1.size() + " checked packs are up to date on Modrinth."
                            : foundUpdates.size() + " pack update" + (foundUpdates.size() == 1 ? "" : "s") + " available — see Status column.");
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> { if (!closed) installedStatus.setText("Update check failed: " + ex.getMessage()); });
            }
        });
    }

    private void exportProfileBundle() {
        if (targetRoot == null) return;
        JFileChooser chooser = new JFileChooser();
        String safeName = (profileName.isEmpty() ? "autoplug-profile" : profileName).replaceAll("[^A-Za-z0-9._-]+", "-");
        chooser.setSelectedFile(new File(safeName + ".mrpack"));
        if (chooser.showSaveDialog(installedPanel) != JFileChooser.APPROVE_OPTION) return;
        Path dest = chooser.getSelectedFile().toPath();
        Path src = targetRoot;
        String name = profileName, ver = gameVersion, ldr = loader;
        installedStatus.setText("Exporting " + dest.getFileName() + "…");
        worker.submit(() -> {
            try {
                int count = exportMrpack(src, name, ver, ldr, dest);
                SwingUtilities.invokeLater(() -> {
                    if (!closed) installedStatus.setText("Exported " + count + " packs to " + dest.getFileName() + "!");
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> { if (!closed) installedStatus.setText("Export failed: " + ex.getMessage()); });
            }
        });
    }

    private void toggleSelectedEnabled() {
        int row = installedTable.getSelectedRow();
        if (row < 0) return;
        InstalledItem item = filteredItemAt(row);
        if (item == null) return;
        worker.submit(() -> {
            try {
                toggleDisabled(item.path);
                SwingUtilities.invokeLater(() -> { if (!closed) refreshInstalled(); });
            } catch (IOException e) {
                SwingUtilities.invokeLater(() -> { if (!closed) installedStatus.setText("Could not toggle " + item.displayName + ": " + e.getMessage()); });
            }
        });
    }

    private void deleteSelectedInstalled() {
        int row = installedTable.getSelectedRow();
        if (row < 0) return;
        InstalledItem item = filteredItemAt(row);
        if (item == null) return;
        if (JOptionPane.showConfirmDialog(installedPanel, "Remove “" + item.displayName + "”?", "Remove pack", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
        worker.submit(() -> {
            try {
                Files.deleteIfExists(item.path);
                SwingUtilities.invokeLater(() -> { if (!closed) refreshInstalled(); });
            } catch (IOException e) {
                SwingUtilities.invokeLater(() -> { if (!closed) installedStatus.setText("Delete failed: " + e.getMessage()); });
            }
        });
    }

    private InstalledItem filteredItemAt(int viewRow) {
        String filter = String.valueOf(installedFilter.getSelectedItem());
        int modelRow = installedTable.convertRowIndexToModel(viewRow);
        int idx = 0;
        for (InstalledItem item : installedItems) {
            if (!"All".equals(filter) && !item.category.label.equals(filter)) continue;
            if (idx == modelRow) return item;
            idx++;
        }
        return null;
    }

    private void importLocalFile() {
        if (targetRoot == null) return;
        JFileChooser chooser = new JFileChooser();
        chooser.setMultiSelectionEnabled(true);
        chooser.setDialogTitle("Import & mix mods, plugins, resource packs, shaders, datapacks, or .mrpack");
        chooser.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("Minecraft content (*.jar, *.zip, *.mrpack)", "jar", "zip", "mrpack"));
        if (chooser.showOpenDialog(installedPanel) != JFileChooser.APPROVE_OPTION) return;
        File[] chosen = chooser.getSelectedFiles();
        List<Path> paths = new ArrayList<>();
        for (File f : chosen) paths.add(f.toPath());
        importFilesOffEdt(paths);
    }

    /** Imports one or more local files off-EDT with automatic archive type detection (.jar/.zip/.mrpack). */
    void importFilesOffEdt(List<Path> files) {
        if (targetRoot == null || files == null || files.isEmpty()) return;
        Path destRoot = targetRoot;
        boolean srv = targetIsServer;
        installedStatus.setText("Importing " + files.size() + " file" + (files.size() == 1 ? "" : "s") + "…");
        worker.submit(() -> {
            int added = 0;
            int cfExternal = 0;
            String lastFolder = "";
            try {
                for (Path file : files) {
                    if (!worldOnly && LauncherImporter.isCurseForgeZip(file)) {
                        LauncherImporter.ImportReport report = LauncherImporter.importCurseForgePack(file, destRoot);
                        added += report.totalCopied();
                        cfExternal += report.externalManifestMods;
                        lastFolder = "profile (CurseForge overrides)";
                        continue;
                    }
                    Category cat = detectCategory(file, worldOnly, destRoot);
                    if (cat == Category.MODPACK) {
                        added += installMrpack(file, destRoot, srv);
                        lastFolder = "profile";
                    } else {
                        Path destDir = destRoot.resolve(cat.folder);
                        Files.createDirectories(destDir);
                        Path dest = safeResolve(destDir, file.getFileName().toString());
                        Files.copy(file, dest, StandardCopyOption.REPLACE_EXISTING);
                        added++;
                        lastFolder = cat.folder + "/";
                    }
                }
                final int total = added;
                final int manifestRefs = cfExternal;
                final String folderNote = lastFolder;
                SwingUtilities.invokeLater(() -> {
                    if (closed) return;
                    refreshInstalled();
                    String cfNote = manifestRefs > 0
                            ? " (CurseForge manifest lists " + manifestRefs + " external mod refs saved in .autoplug/curseforge-manifest.json)"
                            : "";
                    installedStatus.setText("Imported " + total + " file" + (total == 1 ? "" : "s")
                            + (folderNote.isEmpty() ? "" : " → " + folderNote) + cfNote);
                });
            } catch (Exception e) {
                SwingUtilities.invokeLater(() -> { if (!closed) installedStatus.setText("Import failed: " + e.getMessage()); });
            }
        });
    }

    private void searchModrinth() {
        Category cat = (Category) browseCategory.getSelectedItem();
        if (cat == null) return;
        String query = browseSearch.getText().trim();
        String verFilter = anyVersionCheck.isSelected() ? "" : gameVersion;
        String loaderFilter = anyVersionCheck.isSelected() ? "" : loader;
        browseStatus.setText("Searching Modrinth (" + cat.label + ")…");
        worker.submit(() -> {
            try {
                JsonArray hits = modrinth.searchProjects(query, cat.modrinthType, verFilter, loaderFilter, 25);
                List<BrowseHit> parsed = new ArrayList<>();
                for (JsonElement el : hits) {
                    JsonObject o = el.getAsJsonObject();
                    parsed.add(new BrowseHit(
                            str(o, "project_id"), str(o, "title"), str(o, "author"),
                            o.has("downloads") ? o.get("downloads").getAsLong() : 0,
                            str(o, "description"), cat));
                }
                SwingUtilities.invokeLater(() -> {
                    if (closed) return;
                    browseHits.clear();
                    browseHits.addAll(parsed);
                    browseModel.setRowCount(0);
                    for (BrowseHit h : parsed) {
                        browseModel.addRow(new Object[]{h.title, h.author, formatCount(h.downloads), h.description});
                    }
                    browseStatus.setText("Found " + parsed.size() + " " + cat.label.toLowerCase(Locale.ROOT) + " on Modrinth");
                });
            } catch (Exception e) {
                SwingUtilities.invokeLater(() -> { if (!closed) browseStatus.setText("Search failed: " + e.getMessage()); });
            }
        });
    }

    private void installSelectedHit() {
        if (targetRoot == null) { browseStatus.setText("Select a profile first."); return; }
        int row = browseTable.getSelectedRow();
        if (row < 0 || row >= browseHits.size()) { browseStatus.setText("Select a search result first."); return; }
        BrowseHit hit = browseHits.get(browseTable.convertRowIndexToModel(row));
        browseStatus.setText("Installing " + hit.title + " (+ required dependencies)…");
        Path destProfile = targetRoot;
        String ver = anyVersionCheck.isSelected() ? "" : gameVersion;
        String ldr = anyVersionCheck.isSelected() ? "" : loader;
        boolean srv = targetIsServer;
        worker.submit(() -> {
            try {
                InstallReport report = installModrinthProjectWithDeps(modrinth, hit.projectId, hit.title, hit.category, destProfile, ver, ldr, srv);
                SwingUtilities.invokeLater(() -> {
                    if (closed) return;
                    refreshInstalled();
                    String depNote = report.dependenciesInstalled > 0
                            ? " + " + report.dependenciesInstalled + " required dep" + (report.dependenciesInstalled == 1 ? "" : "s")
                            : "";
                    browseStatus.setText("Added " + hit.title + depNote + " → " + report.targetFolder + "/");
                });
            } catch (Exception e) {
                SwingUtilities.invokeLater(() -> { if (!closed) browseStatus.setText("Install failed: " + e.getMessage()); });
            }
        });
    }

    static void downloadAndVerify(String url, Path dest, String label, String expectedSha512, String expectedSha1) throws IOException {
        if (url == null || !url.startsWith("https://")) throw new IOException("Blocked non-HTTPS download URL.");
        if (dest.getParent() != null) Files.createDirectories(dest.getParent());
        Path tmp = dest.resolveSibling(dest.getFileName().toString() + ".part");
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setConnectTimeout(15000);
        con.setReadTimeout(30000);
        con.setRequestProperty("User-Agent", "AutoPlug-Client/11.0");
        try (DownloadProgress.Transfer transfer = DownloadProgress.begin("Downloading " + label, url)) {
            int code = con.getResponseCode();
            transfer.redirect(con.getURL().toString());
            if (code != 200) throw new IOException("Download failed (HTTP " + code + ")");
            long total = con.getContentLengthLong();
            try (InputStream in = con.getInputStream(); OutputStream out = Files.newOutputStream(tmp)) {
                byte[] buf = new byte[16384];
                long read = 0; int n;
                while ((n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                    read += n;
                    transfer.update(read, total);
                }
                transfer.complete(read, total);
            }
        } catch (IOException ex) {
            Files.deleteIfExists(tmp);
            throw ex;
        } finally { con.disconnect(); }

        // Cryptographic integrity verification when Modrinth provides hashes
        if (expectedSha512 != null && !expectedSha512.isEmpty()) {
            String actual = computeHash(tmp, "SHA-512");
            if (!expectedSha512.equalsIgnoreCase(actual)) {
                Files.deleteIfExists(tmp);
                throw new IOException("SHA-512 hash mismatch for " + label);
            }
        } else if (expectedSha1 != null && !expectedSha1.isEmpty()) {
            String actual = computeHash(tmp, "SHA-1");
            if (!expectedSha1.equalsIgnoreCase(actual)) {
                Files.deleteIfExists(tmp);
                throw new IOException("SHA-1 hash mismatch for " + label);
            }
        }
        Files.move(tmp, dest, StandardCopyOption.REPLACE_EXISTING);
    }

    static String computeHash(Path file, String algorithm) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance(algorithm);
            try (InputStream in = Files.newInputStream(file)) {
                byte[] buf = new byte[65536]; int n;
                while ((n = in.read(buf)) != -1) md.update(buf, 0, n);
            }
            StringBuilder hex = new StringBuilder();
            for (byte b : md.digest()) hex.append(String.format("%02x", b & 0xff));
            return hex.toString();
        } catch (Exception e) {
            throw new IOException("Hash error (" + algorithm + ")", e);
        }
    }

    private static String hashField(JsonObject obj, String algo) {
        if (obj == null || !obj.has("hashes") || !obj.get("hashes").isJsonObject()) return "";
        return str(obj.getAsJsonObject("hashes"), algo);
    }

    private void openTargetFolder() {
        if (targetRoot == null) return;
        try {
            Path dir = worldOnly ? targetRoot.resolve("datapacks") : targetRoot;
            Files.createDirectories(dir);
            if (!GraphicsEnvironment.isHeadless() && Desktop.isDesktopSupported()) {
                Desktop.getDesktop().open(dir.toFile());
            }
        } catch (Exception e) {
            installedStatus.setText("Could not open folder: " + e.getMessage());
        }
    }

    private static String str(JsonObject o, String key) {
        return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : "";
    }

    private static String formatCount(long n) {
        if (n >= 1_000_000) return String.format(Locale.ROOT, "%.1fM", n / 1_000_000.0);
        if (n >= 1_000) return String.format(Locale.ROOT, "%.1fK", n / 1_000.0);
        return String.valueOf(n);
    }

    private static DefaultTableModel nonEditableModel(String... cols) {
        return new DefaultTableModel(cols, 0) { @Override public boolean isCellEditable(int r, int c) { return false; } };
    }

    private static JScrollPane tableScroll(JTable table) {
        JScrollPane scroll = DashboardTheme.scroll(table);
        scroll.setColumnHeaderView(table.getTableHeader());
        scroll.getViewport().setOpaque(true);
        scroll.getViewport().setBackground(DashboardTheme.surfaceColor());
        scroll.setBorder(BorderFactory.createLineBorder(DashboardTheme.borderColor(), 1, true));
        return scroll;
    }

    private static JTable styledTable(DefaultTableModel model) {
        JTable t = new JTable(model);
        t.setRowHeight(24);
        t.setFillsViewportHeight(true);
        t.setShowHorizontalLines(true);
        t.setShowVerticalLines(false);
        t.setIntercellSpacing(new Dimension(0, 1));
        t.setBackground(DashboardTheme.surfaceColor());
        t.setForeground(DashboardTheme.textPrimary());
        t.setGridColor(DashboardTheme.borderColor());
        t.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        t.setAutoCreateRowSorter(true);
        t.getTableHeader().setReorderingAllowed(false);
        t.getTableHeader().setBackground(DashboardTheme.subtleSurfaceColor());
        t.getTableHeader().setForeground(DashboardTheme.dark() ? new Color(0xCBD5E1) : new Color(0x334155));
        t.getTableHeader().setFont(t.getTableHeader().getFont().deriveFont(Font.BOLD, 11f));
        DefaultTableCellRenderer safe = new DefaultTableCellRenderer();
        safe.putClientProperty("html.disable", Boolean.TRUE);
        t.setDefaultRenderer(Object.class, safe);
        return t;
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

    static final class InstalledItem {
        final Path path;
        final String displayName;
        final Category category;
        final boolean enabled;
        final long sizeBytes;
        InstalledItem(Path path, String displayName, Category category, boolean enabled, long sizeBytes) {
            this.path = path; this.displayName = displayName; this.category = category; this.enabled = enabled; this.sizeBytes = sizeBytes;
        }
    }

    private static final class BrowseHit {
        final String projectId, title, author, description;
        final long downloads;
        final Category category;
        BrowseHit(String projectId, String title, String author, long downloads, String description, Category category) {
            this.projectId = projectId; this.title = title; this.author = author;
            this.downloads = downloads; this.description = description; this.category = category;
        }
    }
}
