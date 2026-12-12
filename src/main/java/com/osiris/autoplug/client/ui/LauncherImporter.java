package com.osiris.autoplug.client.ui;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Imports CurseForge modpack archives (.zip with manifest.json) and existing game instances
 * from the Official Minecraft Launcher, Prism Launcher, MultiMC, and Modrinth App.
 */
final class LauncherImporter {
    enum SourceLauncher {
        OFFICIAL("Official .minecraft"),
        PRISM("Prism Launcher"),
        MULTIMC("MultiMC"),
        MODRINTH("Modrinth App"),
        CUSTOM("Custom Folder");

        final String label;
        SourceLauncher(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    static final class CurseForgeManifest {
        final String name;
        final String version;
        final String gameVersion;
        final String loader;
        final String overridesDir;
        final int fileCount;

        CurseForgeManifest(String name, String version, String gameVersion, String loader, String overridesDir, int fileCount) {
            this.name = name;
            this.version = version;
            this.gameVersion = gameVersion;
            this.loader = loader;
            this.overridesDir = overridesDir;
            this.fileCount = fileCount;
        }
    }

    static final class ExternalInstance {
        final SourceLauncher source;
        final String name;
        final String gameVersion;
        final String loader;
        final Path gameDir;
        final int modCount;

        ExternalInstance(SourceLauncher source, String name, String gameVersion, String loader, Path gameDir, int modCount) {
            this.source = source;
            this.name = name;
            this.gameVersion = gameVersion;
            this.loader = loader;
            this.gameDir = gameDir;
            this.modCount = modCount;
        }

        @Override public String toString() {
            return "[" + source.label + "] " + name + " (" + gameVersion + " · " + loader
                    + (modCount > 0 ? " · " + modCount + " mods" : "") + ")";
        }
    }

    static final class ImportReport {
        final int modsCopied;
        final int packsCopied;
        final int configsCopied;
        final int externalManifestMods;

        ImportReport(int modsCopied, int packsCopied, int configsCopied, int externalManifestMods) {
            this.modsCopied = modsCopied;
            this.packsCopied = packsCopied;
            this.configsCopied = configsCopied;
            this.externalManifestMods = externalManifestMods;
        }

        int totalCopied() { return modsCopied + packsCopied + configsCopied; }
    }

    private static final long MAX_SINGLE_EXTRACT_BYTES = 128L * 1024 * 1024;
    private static final Set<String> SAFE_COPY_DIRS = new HashSet<>(Arrays.asList(
            "mods", "plugins", "resourcepacks", "shaderpacks", "datapacks", "config", "defaultconfigs", "kubejs", "scripts"
    ));
    private static final Set<String> SAFE_COPY_FILES = new HashSet<>(Arrays.asList(
            "options.txt", "optionsof.txt", "optionsshaders.txt", "servers.dat"
    ));

    private LauncherImporter() {}

    static boolean isCurseForgeZip(Path archive) {
        if (archive == null || !Files.isRegularFile(archive)) return false;
        String lower = archive.getFileName().toString().toLowerCase(Locale.ROOT);
        if (!lower.endsWith(".zip")) return false;
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            return zip.getEntry("manifest.json") != null;
        } catch (Exception ignored) {
            return false;
        }
    }

    static CurseForgeManifest readCurseForgeManifest(Path archive) throws IOException {
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            ZipEntry entry = zip.getEntry("manifest.json");
            if (entry == null) throw new IOException("Archive does not contain CurseForge manifest.json");
            JsonObject root;
            try (InputStream in = zip.getInputStream(entry);
                 InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                root = JsonParser.parseReader(reader).getAsJsonObject();
            }
            String name = root.has("name") && root.get("name").isJsonPrimitive()
                    ? root.get("name").getAsString().trim()
                    : archive.getFileName().toString().replaceFirst("(?i)\\.zip$", "");
            String packVersion = root.has("version") && root.get("version").isJsonPrimitive()
                    ? root.get("version").getAsString().trim() : "";
            String overrides = root.has("overrides") && root.get("overrides").isJsonPrimitive()
                    ? root.get("overrides").getAsString().trim() : "overrides";
            if (overrides.isEmpty()) overrides = "overrides";
            while (overrides.startsWith("/")) overrides = overrides.substring(1);
            while (overrides.endsWith("/")) overrides = overrides.substring(0, overrides.length() - 1);

            String gameVersion = "1.21.1";
            String loader = "FABRIC";
            if (root.has("minecraft") && root.get("minecraft").isJsonObject()) {
                JsonObject mc = root.getAsJsonObject("minecraft");
                if (mc.has("version") && mc.get("version").isJsonPrimitive()) {
                    gameVersion = mc.get("version").getAsString().trim();
                }
                if (mc.has("modLoaders") && mc.get("modLoaders").isJsonArray()) {
                    JsonArray loaders = mc.getAsJsonArray("modLoaders");
                    for (JsonElement el : loaders) {
                        if (!el.isJsonObject()) continue;
                        JsonObject lo = el.getAsJsonObject();
                        String id = lo.has("id") && lo.get("id").isJsonPrimitive() ? lo.get("id").getAsString().toLowerCase(Locale.ROOT) : "";
                        if (id.startsWith("neoforge")) { loader = "NEOFORGE"; break; }
                        if (id.startsWith("forge")) { loader = "FORGE"; break; }
                        if (id.startsWith("fabric")) { loader = "FABRIC"; break; }
                        if (id.startsWith("quilt")) { loader = "QUILT"; break; }
                    }
                }
            }
            int fileCount = (root.has("files") && root.get("files").isJsonArray()) ? root.getAsJsonArray("files").size() : 0;
            return new CurseForgeManifest(name, packVersion, gameVersion, loader, overrides, fileCount);
        }
    }

    static ImportReport importCurseForgePack(Path archive, Path targetProfileDir) throws IOException {
        CurseForgeManifest manifest = readCurseForgeManifest(archive);
        Path targetRoot = targetProfileDir.toAbsolutePath().normalize();
        Files.createDirectories(targetRoot);
        String prefix = manifest.overridesDir + "/";

        int mods = 0, packs = 0, configs = 0;
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) continue;
                String name = entry.getName().replace('\\', '/');
                if (!name.startsWith(prefix)) continue;
                String rel = name.substring(prefix.length());
                if (rel.isEmpty() || rel.startsWith("/") || rel.contains("..")) continue;
                Path dest = targetRoot.resolve(rel).normalize();
                if (!dest.startsWith(targetRoot)) continue;
                if (entry.getSize() > MAX_SINGLE_EXTRACT_BYTES) continue;
                Files.createDirectories(dest.getParent());
                try (InputStream in = zip.getInputStream(entry)) {
                    Files.copy(in, dest, StandardCopyOption.REPLACE_EXISTING);
                }
                String top = rel.contains("/") ? rel.substring(0, rel.indexOf('/')).toLowerCase(Locale.ROOT) : "";
                if ("mods".equals(top) || "plugins".equals(top)) mods++;
                else if ("resourcepacks".equals(top) || "shaderpacks".equals(top) || "datapacks".equals(top)) packs++;
                else configs++;
            }
            // Persist the original manifest inside .autoplug/curseforge-manifest.json for reference
            ZipEntry manifestEntry = zip.getEntry("manifest.json");
            if (manifestEntry != null) {
                Path metaDir = targetRoot.resolve(".autoplug");
                Files.createDirectories(metaDir);
                try (InputStream in = zip.getInputStream(manifestEntry)) {
                    Files.copy(in, metaDir.resolve("curseforge-manifest.json"), StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
        return new ImportReport(mods, packs, configs, manifest.fileCount);
    }

    static List<ExternalInstance> discoverExternalInstances() {
        List<ExternalInstance> found = new ArrayList<>();
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String home = System.getProperty("user.home", "");
        String appData = System.getenv("APPDATA");

        if (os.contains("win") && appData != null && !appData.isEmpty()) {
            Path ad = Paths.get(appData);
            addIfValidOfficial(found, ad.resolve(".minecraft"));
            found.addAll(discoverMmcStyleInstances(ad.resolve("PrismLauncher").resolve("instances"), SourceLauncher.PRISM));
            found.addAll(discoverMmcStyleInstances(ad.resolve("MultiMC").resolve("instances"), SourceLauncher.MULTIMC));
            found.addAll(discoverModrinthInstances(ad.resolve("ModrinthApp").resolve("profiles")));
            found.addAll(discoverModrinthInstances(ad.resolve("com.modrinth.theseus").resolve("profiles")));
        } else if (os.contains("mac") && !home.isEmpty()) {
            Path appSupport = Paths.get(home, "Library", "Application Support");
            addIfValidOfficial(found, appSupport.resolve("minecraft"));
            found.addAll(discoverMmcStyleInstances(appSupport.resolve("PrismLauncher").resolve("instances"), SourceLauncher.PRISM));
            found.addAll(discoverMmcStyleInstances(appSupport.resolve("MultiMC").resolve("instances"), SourceLauncher.MULTIMC));
            found.addAll(discoverModrinthInstances(appSupport.resolve("ModrinthApp").resolve("profiles")));
        } else if (!home.isEmpty()) {
            Path h = Paths.get(home);
            addIfValidOfficial(found, h.resolve(".minecraft"));
            found.addAll(discoverMmcStyleInstances(h.resolve(".local/share/PrismLauncher/instances"), SourceLauncher.PRISM));
            found.addAll(discoverMmcStyleInstances(h.resolve(".local/share/MultiMC/instances"), SourceLauncher.MULTIMC));
            found.addAll(discoverModrinthInstances(h.resolve(".local/share/ModrinthApp/profiles")));
        }
        return found;
    }

    static List<ExternalInstance> discoverMmcStyleInstances(Path instancesDir, SourceLauncher source) {
        List<ExternalInstance> result = new ArrayList<>();
        if (instancesDir == null || !Files.isDirectory(instancesDir)) return result;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(instancesDir)) {
            for (Path dir : stream) {
                if (!Files.isDirectory(dir) || Files.isSymbolicLink(dir)) continue;
                Path mcDir = Files.isDirectory(dir.resolve(".minecraft")) ? dir.resolve(".minecraft")
                        : (Files.isDirectory(dir.resolve("minecraft")) ? dir.resolve("minecraft") : null);
                if (mcDir == null) continue;
                String name = dir.getFileName().toString();
                Path cfg = dir.resolve("instance.cfg");
                if (Files.isRegularFile(cfg)) {
                    try {
                        for (String line : Files.readAllLines(cfg, StandardCharsets.UTF_8)) {
                            if (line.startsWith("name=")) {
                                String val = line.substring(5).trim();
                                if (!val.isEmpty()) name = val;
                                break;
                            }
                        }
                    } catch (IOException ignored) { }
                }
                String version = "1.21.1";
                String loader = "VANILLA";
                Path packJson = dir.resolve("mmc-pack.json");
                if (Files.isRegularFile(packJson)) {
                    try {
                        JsonObject obj = JsonParser.parseString(new String(Files.readAllBytes(packJson), StandardCharsets.UTF_8)).getAsJsonObject();
                        if (obj.has("components") && obj.get("components").isJsonArray()) {
                            for (JsonElement el : obj.getAsJsonArray("components")) {
                                if (!el.isJsonObject()) continue;
                                JsonObject comp = el.getAsJsonObject();
                                String uid = comp.has("uid") ? comp.get("uid").getAsString() : "";
                                String ver = comp.has("version") ? comp.get("version").getAsString() : "";
                                if ("net.minecraft".equals(uid) && !ver.isEmpty()) version = ver;
                                else if ("net.fabricmc.fabric-loader".equals(uid)) loader = "FABRIC";
                                else if ("org.quiltmc.quilt-loader".equals(uid)) loader = "QUILT";
                                else if ("net.minecraftforge".equals(uid)) loader = "FORGE";
                                else if ("net.neoforged".equals(uid)) loader = "NEOFORGE";
                            }
                        }
                    } catch (Exception ignored) { }
                }
                result.add(new ExternalInstance(source, name, version, loader, mcDir, countJars(mcDir.resolve("mods"))));
            }
        } catch (IOException ignored) { }
        return result;
    }

    static List<ExternalInstance> discoverModrinthInstances(Path profilesDir) {
        List<ExternalInstance> result = new ArrayList<>();
        if (profilesDir == null || !Files.isDirectory(profilesDir)) return result;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(profilesDir)) {
            for (Path dir : stream) {
                if (!Files.isDirectory(dir) || Files.isSymbolicLink(dir)) continue;
                String name = dir.getFileName().toString();
                String version = "1.21.1";
                String loader = "FABRIC";
                Path meta = dir.resolve("profile.json");
                if (Files.isRegularFile(meta)) {
                    try {
                        JsonObject obj = JsonParser.parseString(new String(Files.readAllBytes(meta), StandardCharsets.UTF_8)).getAsJsonObject();
                        if (obj.has("name") && obj.get("name").isJsonPrimitive()) name = obj.get("name").getAsString();
                        if (obj.has("game_version") && obj.get("game_version").isJsonPrimitive()) version = obj.get("game_version").getAsString();
                        if (obj.has("loader") && obj.get("loader").isJsonPrimitive()) loader = obj.get("loader").getAsString().toUpperCase(Locale.ROOT);
                    } catch (Exception ignored) { }
                }
                int mods = countJars(dir.resolve("mods"));
                if (mods > 0 || Files.isDirectory(dir.resolve("resourcepacks")) || Files.isDirectory(dir.resolve("config")) || Files.isRegularFile(meta)) {
                    result.add(new ExternalInstance(SourceLauncher.MODRINTH, name, version, sanitizeLoader(loader), dir, mods));
                }
            }
        } catch (IOException ignored) { }
        return result;
    }

    static ExternalInstance inspectCustomDirectory(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) return null;
        Path gameDir = Files.isDirectory(dir.resolve(".minecraft")) ? dir.resolve(".minecraft")
                : (Files.isDirectory(dir.resolve("minecraft")) ? dir.resolve("minecraft") : dir);
        String name = dir.getFileName() == null ? "Imported Profile" : dir.getFileName().toString();
        int mods = countJars(gameDir.resolve("mods"));
        String loader = mods > 0 ? inferLoaderFromMods(gameDir.resolve("mods")) : "VANILLA";
        return new ExternalInstance(SourceLauncher.CUSTOM, name, "1.21.1", loader, gameDir, mods);
    }

    static ImportReport importExternalInstance(ExternalInstance instance, Path targetProfileDir) throws IOException {
        Path srcRoot = instance.gameDir.toAbsolutePath().normalize();
        Path dstRoot = targetProfileDir.toAbsolutePath().normalize();
        Files.createDirectories(dstRoot);
        int[] counts = new int[3]; // [mods, packs, configs]

        for (String sub : SAFE_COPY_DIRS) {
            Path srcDir = srcRoot.resolve(sub);
            if (!Files.isDirectory(srcDir) || Files.isSymbolicLink(srcDir)) continue;
            Path dstDir = dstRoot.resolve(sub);
            Files.walkFileTree(srcDir, new SimpleFileVisitor<Path>() {
                @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                    if (Files.isSymbolicLink(dir)) return FileVisitResult.SKIP_SUBTREE;
                    Files.createDirectories(dstDir.resolve(srcDir.relativize(dir)));
                    return FileVisitResult.CONTINUE;
                }
                @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    if (Files.isSymbolicLink(file)) return FileVisitResult.CONTINUE;
                    Path dest = dstDir.resolve(srcDir.relativize(file));
                    Files.createDirectories(dest.getParent());
                    Files.copy(file, dest, StandardCopyOption.REPLACE_EXISTING);
                    if ("mods".equals(sub) || "plugins".equals(sub)) counts[0]++;
                    else if ("resourcepacks".equals(sub) || "shaderpacks".equals(sub) || "datapacks".equals(sub)) counts[1]++;
                    else counts[2]++;
                    return FileVisitResult.CONTINUE;
                }
            });
        }
        for (String fileName : SAFE_COPY_FILES) {
            Path srcFile = srcRoot.resolve(fileName);
            if (Files.isRegularFile(srcFile) && !Files.isSymbolicLink(srcFile)) {
                Files.copy(srcFile, dstRoot.resolve(fileName), StandardCopyOption.REPLACE_EXISTING);
                counts[2]++;
            }
        }
        return new ImportReport(counts[0], counts[1], counts[2], 0);
    }

    private static void addIfValidOfficial(List<ExternalInstance> out, Path mcDir) {
        if (mcDir == null || !Files.isDirectory(mcDir)) return;
        int mods = countJars(mcDir.resolve("mods"));
        if (mods > 0 || Files.isDirectory(mcDir.resolve("resourcepacks")) || Files.isRegularFile(mcDir.resolve("options.txt"))) {
            String loader = mods > 0 ? inferLoaderFromMods(mcDir.resolve("mods")) : "VANILLA";
            out.add(new ExternalInstance(SourceLauncher.OFFICIAL, "Official Minecraft", "1.21.1", loader, mcDir, mods));
        }
    }

    private static int countJars(Path dir) {
        if (!Files.isDirectory(dir)) return 0;
        int count = 0;
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, "*.jar")) {
            for (Path ignored : ds) count++;
        } catch (IOException ignored) { }
        return count;
    }

    private static String inferLoaderFromMods(Path modsDir) {
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(modsDir, "*.jar")) {
            for (Path jar : ds) {
                try (ZipFile zip = new ZipFile(jar.toFile())) {
                    if (zip.getEntry("fabric.mod.json") != null) return "FABRIC";
                    if (zip.getEntry("quilt.mod.json") != null) return "QUILT";
                    if (zip.getEntry("META-INF/neoforge.mods.toml") != null) return "NEOFORGE";
                    if (zip.getEntry("META-INF/mods.toml") != null) return "FORGE";
                } catch (Exception ignored) { }
            }
        } catch (IOException ignored) { }
        return "FABRIC";
    }

    private static String sanitizeLoader(String loader) {
        if (loader == null) return "VANILLA";
        String up = loader.trim().toUpperCase(Locale.ROOT);
        if (Arrays.asList("VANILLA", "FABRIC", "QUILT", "FORGE", "NEOFORGE").contains(up)) return up;
        return "FABRIC";
    }
}
