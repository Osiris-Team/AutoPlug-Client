/*
 * Copyright (c) 2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.console;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.osiris.autoplug.client.utils.GD;
import com.osiris.jlib.json.Json;
import com.osiris.jlib.logger.AL;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Fetches and installs AutoPlug-Web Plugin Packs via {@code .install plugin pack <id>} (#198).
 * Consumes the public JSON contract at {@code GET {OFFICIAL_WEBSITE}api/plugin-packs/{id}}.
 */
public final class PluginPackInstaller {

    @FunctionalInterface
    public interface PluginCommandRunner {
        boolean run(String installCommand) throws Exception;
    }

    public static final class PackEntry {
        public final String name;
        public final String spigotId;
        public final String bukkitId;
        public final String modrinthId;
        public final String hangarId;
        public final String githubRepo;
        public final String githubAsset;
        public final String downloadUrl;

        public PackEntry(String name, String spigotId, String bukkitId, String modrinthId,
                         String hangarId, String githubRepo, String githubAsset, String downloadUrl) {
            this.name = name;
            this.spigotId = spigotId;
            this.bukkitId = bukkitId;
            this.modrinthId = modrinthId;
            this.hangarId = hangarId;
            this.githubRepo = githubRepo;
            this.githubAsset = githubAsset;
            this.downloadUrl = downloadUrl;
        }
    }

    public static final class PackManifest {
        public final String id;
        public final String name;
        public final String description;
        public final List<PackEntry> plugins;

        public PackManifest(String id, String name, String description, List<PackEntry> plugins) {
            this.id = id;
            this.name = name;
            this.description = description;
            this.plugins = plugins;
        }
    }

    public static final class InstallSummary {
        public final PackManifest manifest;
        public final int succeeded;
        public final int failed;

        public InstallSummary(PackManifest manifest, int succeeded, int failed) {
            this.manifest = manifest;
            this.succeeded = succeeded;
            this.failed = failed;
        }
    }

    private PluginPackInstaller() {
    }

    /**
     * Resolves a pack ID (e.g. {@code ab12cd34}) or explicit {@code http(s)} pack JSON URL.
     */
    @NotNull
    @Contract("null, _ -> fail")
    public static String resolvePackUrl(@Nullable String packIdOrUrl, @Nullable String officialWebsite) {
        if (packIdOrUrl == null || packIdOrUrl.trim().isEmpty()) {
            throw new IllegalArgumentException("Plugin pack ID cannot be empty. Usage: .install plugin pack <pack-id>");
        }
        String trimmed = packIdOrUrl.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("https://") || lower.startsWith("http://")) {
            validateSafeHttpUrl(trimmed);
            return trimmed;
        }
        if (!trimmed.matches("[A-Za-z0-9_-]{3,16}")) {
            throw new IllegalArgumentException("Invalid plugin pack ID '" + trimmed + "'. Expected 3-16 alphanumeric characters.");
        }
        String base = (officialWebsite == null || officialWebsite.trim().isEmpty())
                ? "https://autoplug.one/" : officialWebsite.trim();
        if (!base.endsWith("/")) base += "/";
        return base + "api/plugin-packs/" + trimmed;
    }

    /**
     * Parses a JSON object matching the AutoPlug-Web {@code GET /api/plugin-packs/{id}} contract.
     */
    @NotNull
    @Contract("null -> fail")
    public static PackManifest parseManifest(@Nullable JsonObject json) {
        if (json == null) {
            throw new IllegalArgumentException("Plugin pack JSON response was empty.");
        }
        String id = optString(json, "id");
        String name = optString(json, "name");
        String description = optString(json, "description");
        JsonArray pluginsArr = json.has("plugins") && json.get("plugins").isJsonArray()
                ? json.getAsJsonArray("plugins") : new JsonArray();

        List<PackEntry> entries = new ArrayList<>();
        for (JsonElement el : pluginsArr) {
            if (el == null || !el.isJsonObject()) continue;
            JsonObject p = el.getAsJsonObject();
            String pName = optString(p, "name");
            if (pName == null || pName.isEmpty()) continue;
            entries.add(new PackEntry(
                    pName,
                    optString(p, "spigotId"),
                    optString(p, "bukkitId"),
                    optString(p, "modrinthId"),
                    optString(p, "hangarId"),
                    optString(p, "githubRepo"),
                    optString(p, "githubAsset"),
                    optString(p, "downloadUrl")
            ));
        }
        return new PackManifest(
                id != null ? id : "unknown",
                name != null ? name : "Unnamed Pack",
                description != null ? description : "",
                entries
        );
    }

    /**
     * Builds the highest-confidence {@code .install plugin ...} command for a single pack entry.
     */
    @NotNull
    @Contract("null -> fail")
    public static String buildInstallCommandForEntry(@Nullable PackEntry entry) {
        if (entry == null) {
            throw new IllegalArgumentException("Plugin pack entry cannot be null.");
        }
        if (isNumericId(entry.spigotId)) {
            return ".install plugin spigot " + entry.spigotId.trim();
        }
        if (isSafeSlug(entry.modrinthId)) {
            return ".install plugin modrinth " + entry.modrinthId.trim();
        }
        if (isSafeSlug(entry.hangarId)) {
            return ".install plugin hangar " + entry.hangarId.trim();
        }
        if (isNumericId(entry.bukkitId)) {
            return ".install plugin bukkit " + entry.bukkitId.trim();
        }
        if (isSafeGithubRepo(entry.githubRepo)) {
            String cmd = ".install plugin github " + entry.githubRepo.trim();
            if (isSafeToken(entry.githubAsset)) {
                cmd += " " + entry.githubAsset.trim();
            }
            return cmd;
        }
        if (entry.downloadUrl != null && !entry.downloadUrl.trim().isEmpty()) {
            String url = entry.downloadUrl.trim();
            validateSafeHttpUrl(url);
            return ".install plugin url " + url;
        }
        if (isSafeName(entry.name)) {
            return ".install plugin " + entry.name.trim();
        }
        throw new IllegalArgumentException("Plugin pack entry has no valid source or name.");
    }

    /**
     * Searches public AutoPlug Plugin Packs via {@code GET {OFFICIAL_WEBSITE}api/plugin-packs?q=...&limit=20}.
     */
    @NotNull
    public static List<PackManifest> searchPacks(@Nullable String query, @Nullable String officialWebsite) throws Exception {
        String base = (officialWebsite == null || officialWebsite.trim().isEmpty())
                ? "https://autoplug.one/" : officialWebsite.trim();
        if (!base.endsWith("/")) base += "/";
        String encoded = query == null ? "" : java.net.URLEncoder.encode(query.trim(), "UTF-8");
        String url = base + "api/plugin-packs?limit=20" + (encoded.isEmpty() ? "" : "&q=" + encoded);
        JsonElement root = Json.get(url);
        List<PackManifest> results = new ArrayList<>();
        if (root == null || root.isJsonNull()) return results;
        JsonArray arr = null;
        if (root.isJsonArray()) {
            arr = root.getAsJsonArray();
        } else if (root.isJsonObject()) {
            JsonObject obj = root.getAsJsonObject();
            if (obj.has("packs") && obj.get("packs").isJsonArray()) {
                arr = obj.getAsJsonArray("packs");
            } else if (obj.has("items") && obj.get("items").isJsonArray()) {
                arr = obj.getAsJsonArray("items");
            }
        }
        if (arr != null) {
            for (JsonElement el : arr) {
                if (el != null && el.isJsonObject()) {
                    results.add(parseManifest(el.getAsJsonObject()));
                }
            }
        }
        return results;
    }

    /**
     * Fetches the pack manifest from AutoPlug-Web (or explicit URL) and installs every plugin entry.
     */
    @NotNull
    public static InstallSummary installPack(@NotNull String packIdOrUrl, @NotNull PluginCommandRunner runner) throws Exception {
        String url = resolvePackUrl(packIdOrUrl, GD.OFFICIAL_WEBSITE);
        AL.info("Fetching plugin pack from " + url + " ...");
        JsonObject json = Json.getAsObject(url);
        PackManifest manifest = parseManifest(json);
        return installManifest(manifest, runner);
    }

    @NotNull
    public static InstallSummary installManifest(@Nullable PackManifest manifest, @NotNull PluginCommandRunner runner) {
        if (manifest == null || manifest.plugins.isEmpty()) {
            AL.warn("Plugin pack contains no plugins to install.");
            return new InstallSummary(manifest, 0, 0);
        }
        AL.info("Installing Plugin Pack '" + manifest.name + "' (" + manifest.id + ") with " + manifest.plugins.size() + " plugin(s)...");
        int succeeded = 0;
        int failed = 0;
        int idx = 0;
        for (PackEntry entry : manifest.plugins) {
            idx++;
            try {
                String cmd = buildInstallCommandForEntry(entry);
                AL.info("[" + idx + "/" + manifest.plugins.size() + "] Installing " + entry.name + " via: " + cmd);
                if (runner.run(cmd)) {
                    succeeded++;
                } else {
                    failed++;
                    AL.warn("Failed to install plugin '" + entry.name + "' from pack '" + manifest.id + "'.");
                }
            } catch (Exception e) {
                failed++;
                AL.warn("Error installing plugin '" + entry.name + "' from pack '" + manifest.id + "': " + e.getMessage(), e);
            }
        }
        AL.info("Plugin Pack '" + manifest.name + "' (" + manifest.id + ") complete: "
                + succeeded + "/" + manifest.plugins.size() + " installed, " + failed + " failed.");
        return new InstallSummary(manifest, succeeded, failed);
    }

    private static String optString(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return null;
        try {
            String val = obj.get(key).getAsString().trim();
            if (val.isEmpty() || val.equalsIgnoreCase("null")) return null;
            return val;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static boolean isNumericId(String s) {
        if (s == null) return false;
        String trimmed = s.trim();
        return !trimmed.isEmpty() && !trimmed.equals("0") && trimmed.matches("\\d{1,12}");
    }

    private static boolean isSafeSlug(String s) {
        if (s == null) return false;
        String trimmed = s.trim();
        return !trimmed.isEmpty() && !trimmed.contains("..") && trimmed.matches("[A-Za-z0-9_./-]{1,100}");
    }

    private static boolean isSafeGithubRepo(String s) {
        if (s == null) return false;
        String trimmed = s.trim();
        return !trimmed.contains("..") && trimmed.matches("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+");
    }

    private static boolean isSafeToken(String s) {
        if (s == null) return false;
        String trimmed = s.trim();
        return !trimmed.isEmpty() && !trimmed.contains(" ") && !containsControlChars(trimmed);
    }

    private static boolean isSafeName(String s) {
        if (s == null) return false;
        String trimmed = s.trim();
        return !trimmed.isEmpty() && !containsControlChars(trimmed);
    }

    private static void validateSafeHttpUrl(String url) {
        String lower = url.toLowerCase(Locale.ROOT);
        if ((!lower.startsWith("https://") && !lower.startsWith("http://")) || containsControlChars(url) || url.contains(" ")) {
            throw new IllegalArgumentException("Unsafe or invalid HTTP(S) URL: " + url);
        }
    }

    private static boolean containsControlChars(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\r' || c == '\n' || c == '\0' || Character.isISOControl(c)) return true;
        }
        return false;
    }
}
