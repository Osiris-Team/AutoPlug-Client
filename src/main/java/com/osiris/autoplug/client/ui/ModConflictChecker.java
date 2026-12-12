package com.osiris.autoplug.client.ui;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Fast, offline pre-launch mod conflict, loader-mismatch, duplicate-ID, and missing-dependency checker.
 * Inspects installed JARs under {@code <profileDir>/mods} without executing any mod code.
 */
final class ModConflictChecker {
    enum Severity { ERROR, WARNING }

    static final class ConflictIssue {
        final Severity severity;
        final String title;
        final String detail;
        final Path offendingFile;

        ConflictIssue(Severity severity, String title, String detail, Path offendingFile) {
            this.severity = severity;
            this.title = title;
            this.detail = detail;
            this.offendingFile = offendingFile;
        }
    }

    private static final class ModMeta {
        final Path file;
        final String id;
        final String name;
        final boolean fabric;
        final boolean quilt;
        final boolean forge;
        final boolean neoforge;
        final Set<String> providedIds = new LinkedHashSet<>();
        final Set<String> requiredDeps = new LinkedHashSet<>();
        final Set<String> breaksIds = new LinkedHashSet<>();

        ModMeta(Path file, String id, String name, boolean fabric, boolean quilt, boolean forge, boolean neoforge) {
            this.file = file;
            this.id = id;
            this.name = name;
            this.fabric = fabric;
            this.quilt = quilt;
            this.forge = forge;
            this.neoforge = neoforge;
            if (!id.isEmpty()) providedIds.add(id);
        }
    }

    private static final Pattern TOML_MOD_ID = Pattern.compile("(?m)^\\s*modId\\s*=\\s*\"([^\"]+)\"");
    private static final Set<String> RUNTIME_BUILTIN_DEPS = new HashSet<>(Arrays.asList(
            "minecraft", "java", "fabricloader", "quilt_loader", "mixinextras", "forge", "neoforge", "fml"
    ));

    private static final List<String[]> KNOWN_CONFLICTS = Arrays.asList(
            new String[]{"optifine", "sodium", "OptiFine is incompatible with Sodium (renderer conflict). Disable OptiFine to keep Sodium's performance."},
            new String[]{"optifine", "iris", "OptiFine is incompatible with Iris Shaders. Use Iris + Sodium instead of OptiFine."},
            new String[]{"optifine", "lithium", "OptiFine often breaks Lithium optimizations."},
            new String[]{"optifine", "embeddium", "OptiFine is incompatible with Embeddium."},
            new String[]{"optifine", "rubidium", "OptiFine is incompatible with Rubidium."},
            new String[]{"optifine", "oculus", "OptiFine is incompatible with Oculus Shaders."},
            new String[]{"sodium", "embeddium", "Sodium and Embeddium cannot both be installed in the same profile."},
            new String[]{"sodium", "rubidium", "Sodium and Rubidium cannot both be installed in the same profile."},
            new String[]{"iris", "oculus", "Iris and Oculus are competing shader loaders and will crash together."}
    );

    private ModConflictChecker() {}

    static List<ConflictIssue> inspectProfile(Path profileDir, String profileLoader) {
        if (profileDir == null) return Collections.emptyList();
        Path modsDir = profileDir.resolve("mods");
        if (!Files.isDirectory(modsDir)) return Collections.emptyList();

        String loader = profileLoader == null ? "" : profileLoader.trim().toUpperCase(Locale.ROOT);
        List<ModMeta> mods = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(modsDir, "*.jar")) {
            for (Path jar : stream) {
                if (!Files.isRegularFile(jar) || Files.isSymbolicLink(jar)) continue;
                ModMeta meta = readModMeta(jar);
                if (meta != null) mods.add(meta);
            }
        } catch (Exception ignored) {
            return Collections.emptyList();
        }
        if (mods.isEmpty()) return Collections.emptyList();

        List<ConflictIssue> issues = new ArrayList<>();
        Map<String, List<ModMeta>> byId = new LinkedHashMap<>();
        Set<String> allProvided = new HashSet<>();

        for (ModMeta m : mods) {
            for (String pid : m.providedIds) allProvided.add(pid.toLowerCase(Locale.ROOT));
            if (!m.id.isEmpty()) {
                byId.computeIfAbsent(m.id.toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(m);
            }
            // Also detect OptiFine jars by filename since OptiFine lacks standard fabric.mod.json/mods.toml
            String fileLower = m.file.getFileName().toString().toLowerCase(Locale.ROOT);
            if (fileLower.contains("optifine") || fileLower.contains("optifabric")) {
                allProvided.add("optifine");
                byId.computeIfAbsent("optifine", k -> new ArrayList<>()).add(m);
            }
        }

        // 1. Loader mismatch check
        for (ModMeta m : mods) {
            boolean isFabricFamily = m.fabric || m.quilt;
            boolean isForgeFamily = m.forge || m.neoforge;
            if (("FABRIC".equals(loader) || "QUILT".equals(loader)) && isForgeFamily && !isFabricFamily) {
                issues.add(new ConflictIssue(Severity.ERROR,
                        "Wrong mod loader: " + m.name,
                        m.file.getFileName() + " is a Forge/NeoForge mod inside a " + loader + " profile.",
                        m.file));
            } else if (("FORGE".equals(loader) || "NEOFORGE".equals(loader)) && isFabricFamily && !isForgeFamily) {
                issues.add(new ConflictIssue(Severity.ERROR,
                        "Wrong mod loader: " + m.name,
                        m.file.getFileName() + " is a Fabric/Quilt mod inside a " + loader + " profile.",
                        m.file));
            } else if ("VANILLA".equals(loader) && (isFabricFamily || isForgeFamily)) {
                issues.add(new ConflictIssue(Severity.WARNING,
                        "Mod in Vanilla profile: " + m.name,
                        m.file.getFileName() + " will not load on Vanilla. Switch profile loader to Fabric/Forge/NeoForge.",
                        m.file));
            }
        }

        // 2. Duplicate mod IDs
        for (Map.Entry<String, List<ModMeta>> e : byId.entrySet()) {
            if (e.getValue().size() > 1 && !"optifine".equals(e.getKey())) {
                List<ModMeta> dupes = e.getValue();
                StringBuilder names = new StringBuilder();
                for (int i = 0; i < dupes.size(); i++) {
                    if (i > 0) names.append(", ");
                    names.append(dupes.get(i).file.getFileName());
                }
                issues.add(new ConflictIssue(Severity.ERROR,
                        "Duplicate mod '" + e.getKey() + "'",
                        "Multiple JARs provide the same mod ID (" + names + "). Remove or disable the older version.",
                        dupes.get(dupes.size() - 1).file));
            }
        }

        // 3. Known hard incompatibilities
        for (String[] rule : KNOWN_CONFLICTS) {
            String a = rule[0], b = rule[1], reason = rule[2];
            if (allProvided.contains(a) && allProvided.contains(b)) {
                Path offending = byId.containsKey(a) && !byId.get(a).isEmpty() ? byId.get(a).get(0).file : null;
                issues.add(new ConflictIssue(Severity.ERROR,
                        "Mod conflict: " + a + " + " + b,
                        reason,
                        offending));
            }
        }

        // 4. Declared Fabric breaks/conflicts
        for (ModMeta m : mods) {
            for (String broken : m.breaksIds) {
                String key = broken.toLowerCase(Locale.ROOT);
                if (allProvided.contains(key) && !key.equals(m.id.toLowerCase(Locale.ROOT))) {
                    Path offending = byId.containsKey(key) && !byId.get(key).isEmpty() ? byId.get(key).get(0).file : m.file;
                    issues.add(new ConflictIssue(Severity.ERROR,
                            "Incompatible mods: " + m.name + " conflicts with " + broken,
                            m.file.getFileName() + " explicitly declares an incompatibility with '" + broken + "'.",
                            offending));
                }
            }
        }

        // 5. Missing required dependencies (Fabric/Quilt)
        if ("FABRIC".equals(loader) || "QUILT".equals(loader)) {
            boolean hasFabricApi = allProvided.contains("fabric-api") || allProvided.contains("fabric")
                    || allProvided.contains("quilted_fabric_api") || allProvided.contains("qsl");
            for (ModMeta m : mods) {
                for (String dep : m.requiredDeps) {
                    String depLower = dep.toLowerCase(Locale.ROOT);
                    if (RUNTIME_BUILTIN_DEPS.contains(depLower)) continue;
                    if (depLower.startsWith("fabric-") && hasFabricApi) continue;
                    if ("fabric".equals(depLower) && hasFabricApi) continue;
                    if (!allProvided.contains(depLower)) {
                        issues.add(new ConflictIssue(Severity.WARNING,
                                "Missing dependency '" + dep + "'",
                                m.name + " (" + m.file.getFileName() + ") requires '" + dep + "', which is not installed in this profile.",
                                null));
                    }
                }
            }
        }

        return issues;
    }

    private static ModMeta readModMeta(Path jar) {
        String fallbackName = jar.getFileName().toString();
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            ZipEntry fabricEntry = zip.getEntry("fabric.mod.json");
            ZipEntry quiltEntry = zip.getEntry("quilt.mod.json");
            ZipEntry forgeEntry = zip.getEntry("META-INF/mods.toml");
            ZipEntry neoEntry = zip.getEntry("META-INF/neoforge.mods.toml");

            boolean isFabric = fabricEntry != null;
            boolean isQuilt = quiltEntry != null;
            boolean isForge = forgeEntry != null;
            boolean isNeo = neoEntry != null;

            String id = "";
            String name = fallbackName;
            Set<String> provides = new LinkedHashSet<>();
            Set<String> depends = new LinkedHashSet<>();
            Set<String> breaks = new LinkedHashSet<>();

            if (fabricEntry != null) {
                JsonObject obj = readJson(zip, fabricEntry);
                if (obj != null) {
                    if (obj.has("id") && obj.get("id").isJsonPrimitive()) id = obj.get("id").getAsString().trim();
                    if (obj.has("name") && obj.get("name").isJsonPrimitive()) name = obj.get("name").getAsString().trim();
                    if (obj.has("provides") && obj.get("provides").isJsonArray()) {
                        for (JsonElement el : obj.getAsJsonArray("provides")) {
                            if (el.isJsonPrimitive()) provides.add(el.getAsString().trim());
                        }
                    }
                    if (obj.has("depends") && obj.get("depends").isJsonObject()) {
                        for (Map.Entry<String, JsonElement> e : obj.getAsJsonObject("depends").entrySet()) {
                            depends.add(e.getKey().trim());
                        }
                    }
                    if (obj.has("breaks") && obj.get("breaks").isJsonObject()) {
                        for (Map.Entry<String, JsonElement> e : obj.getAsJsonObject("breaks").entrySet()) {
                            // Only flag wildcard or unconditional breaks to avoid false positives on version-bounded breaks
                            String range = e.getValue().isJsonPrimitive() ? e.getValue().getAsString().trim() : "";
                            if ("*".equals(range)) breaks.add(e.getKey().trim());
                        }
                    }
                }
            } else if (quiltEntry != null) {
                JsonObject obj = readJson(zip, quiltEntry);
                if (obj != null && obj.has("quilt_loader") && obj.get("quilt_loader").isJsonObject()) {
                    JsonObject ql = obj.getAsJsonObject("quilt_loader");
                    if (ql.has("id") && ql.get("id").isJsonPrimitive()) id = ql.get("id").getAsString().trim();
                    if (ql.has("metadata") && ql.get("metadata").isJsonObject()) {
                        JsonObject md = ql.getAsJsonObject("metadata");
                        if (md.has("name") && md.get("name").isJsonPrimitive()) name = md.get("name").getAsString().trim();
                    }
                }
            }

            if (id.isEmpty() && (neoEntry != null || forgeEntry != null)) {
                String toml = readText(zip, neoEntry != null ? neoEntry : forgeEntry);
                Matcher m = TOML_MOD_ID.matcher(toml);
                if (m.find()) id = m.group(1).trim();
            }

            // Also record embedded JiJ jars under META-INF/jars/ as provided IDs so bundled libraries don't trigger false missing-dep warnings
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                String ename = e.getName();
                if (ename.startsWith("META-INF/jars/") && ename.endsWith(".jar")) {
                    String base = ename.substring("META-INF/jars/".length(), ename.length() - 4).toLowerCase(Locale.ROOT);
                    int dash = base.indexOf('-');
                    if (dash > 1) provides.add(base.substring(0, dash));
                    provides.add(base);
                }
            }

            ModMeta meta = new ModMeta(jar, id, name, isFabric, isQuilt, isForge, isNeo);
            meta.providedIds.addAll(provides);
            meta.requiredDeps.addAll(depends);
            meta.breaksIds.addAll(breaks);
            return meta;
        } catch (Exception ignored) {
            return new ModMeta(jar, "", fallbackName, false, false, false, false);
        }
    }

    private static JsonObject readJson(ZipFile zip, ZipEntry entry) {
        try (InputStream in = zip.getInputStream(entry);
             InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            JsonElement parsed = JsonParser.parseReader(reader);
            return parsed != null && parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String readText(ZipFile zip, ZipEntry entry) {
        try (InputStream in = zip.getInputStream(entry)) {
            byte[] buf = new byte[Math.min(65536, Math.max(4096, (int) entry.getSize() + 1))];
            int n = in.read(buf);
            return n <= 0 ? "" : new String(buf, 0, n, StandardCharsets.UTF_8);
        } catch (Exception ignored) {
            return "";
        }
    }
}
