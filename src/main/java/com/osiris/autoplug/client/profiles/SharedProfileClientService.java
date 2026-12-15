/*
 * Copyright (c) 2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.profiles;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.osiris.autoplug.client.console.PluginPackInstaller;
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
 * Client-side consumer & exporter for AutoPlug-Web Shareable Profiles
 * ({@code GET /api/profiles/{id}} and {@code GET /api/profiles/{id}/revision}).
 *
 * <p>Security invariants:
 * <ul>
 *     <li>ID-based only — never downloads arbitrary ZIP bundles or executes remote shell commands.</li>
 *     <li>Explicitly ignores any remote {@code javaPath}, {@code preLaunchCommand}, or {@code postExitCommand}.</li>
 *     <li>Sync is strictly opt-in ({@code SNAPSHOT_ONCE} by default).</li>
 *     <li>Exports only safe metadata & IDs — never includes {@code server.key}, tokens, or local paths.</li>
 * </ul>
 */
public final class SharedProfileClientService {

    private static final Gson PRETTY_GSON = new GsonBuilder().setPrettyPrinting().create();

    public static final class RemoteEntry {
        public final String kind;
        public final String source;
        public final String externalId;
        public final String name;
        public final String pinnedVersion;
        public final boolean optional;

        public RemoteEntry(String kind, String source, String externalId, String name, String pinnedVersion, boolean optional) {
            this.kind = kind;
            this.source = source;
            this.externalId = externalId;
            this.name = name;
            this.pinnedVersion = pinnedVersion;
            this.optional = optional;
        }
    }

    public static final class RemoteProfileManifest {
        public final String id;
        public final int revision;
        public final String name;
        public final String description;
        public final String type;
        public final String gameVersion;
        public final String loader;
        public final String loaderVersion;
        public final String syncMode;
        public final int maxMemoryMb;
        public final String serverAddress;
        public final List<RemoteEntry> entries;
        public final List<String> pluginPackIds;

        public RemoteProfileManifest(String id, int revision, String name, String description, String type,
                                     String gameVersion, String loader, String loaderVersion, String syncMode,
                                     int maxMemoryMb, String serverAddress, List<RemoteEntry> entries,
                                     List<String> pluginPackIds) {
            this.id = id;
            this.revision = revision;
            this.name = name;
            this.description = description;
            this.type = type;
            this.gameVersion = gameVersion;
            this.loader = loader;
            this.loaderVersion = loaderVersion;
            this.syncMode = syncMode;
            this.maxMemoryMb = maxMemoryMb;
            this.serverAddress = serverAddress;
            this.entries = entries;
            this.pluginPackIds = pluginPackIds;
        }
    }

    public static final class ImportSummary {
        public final Profile profile;
        public final RemoteProfileManifest manifest;
        public final int entriesInstalled;
        public final int entriesFailed;
        public final int packsInstalled;

        public ImportSummary(Profile profile, RemoteProfileManifest manifest, int entriesInstalled, int entriesFailed, int packsInstalled) {
            this.profile = profile;
            this.manifest = manifest;
            this.entriesInstalled = entriesInstalled;
            this.entriesFailed = entriesFailed;
            this.packsInstalled = packsInstalled;
        }
    }

    public static final class RevisionStatus {
        public final String profileId;
        public final int localRevision;
        public final int remoteRevision;
        public final boolean updateAvailable;

        public RevisionStatus(String profileId, int localRevision, int remoteRevision) {
            this.profileId = profileId;
            this.localRevision = localRevision;
            this.remoteRevision = remoteRevision;
            this.updateAvailable = remoteRevision > localRevision;
        }
    }

    private SharedProfileClientService() {
    }

    @NotNull
    @Contract("null, _, _ -> fail")
    public static String resolveProfileUrl(@Nullable String profileIdOrUrl, @Nullable String officialWebsite, boolean countInstall) {
        if (profileIdOrUrl == null || profileIdOrUrl.trim().isEmpty()) {
            throw new IllegalArgumentException("Profile ID cannot be empty. Usage: .profiles import <profile-id>");
        }
        String trimmed = profileIdOrUrl.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("https://") || lower.startsWith("http://")) {
            validateSafeHttpUrl(trimmed);
            String normalized = normalizeSharePageUrlToApi(trimmed);
            if (countInstall && !normalized.contains("install=")) {
                normalized += (normalized.contains("?") ? "&" : "?") + "install=true";
            }
            return normalized;
        }
        if (!trimmed.matches("[A-Za-z0-9_-]{3,32}")) {
            throw new IllegalArgumentException("Invalid profile ID '" + trimmed + "'.");
        }
        String base = normalizeBaseUrl(officialWebsite);
        return base + "api/profiles/" + trimmed + (countInstall ? "?install=true" : "");
    }

    @NotNull
    @Contract("null, _ -> fail")
    public static String resolveRevisionUrl(@Nullable String profileIdOrUrl, @Nullable String officialWebsite) {
        if (profileIdOrUrl == null || profileIdOrUrl.trim().isEmpty()) {
            throw new IllegalArgumentException("Profile ID cannot be empty.");
        }
        String trimmed = profileIdOrUrl.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("https://") || lower.startsWith("http://")) {
            validateSafeHttpUrl(trimmed);
            String normalized = normalizeSharePageUrlToApi(trimmed);
            String noQuery = normalized.contains("?") ? normalized.substring(0, normalized.indexOf('?')) : normalized;
            return noQuery.endsWith("/revision") ? noQuery : noQuery + "/revision";
        }
        if (!trimmed.matches("[A-Za-z0-9_-]{3,32}")) {
            throw new IllegalArgumentException("Invalid profile ID '" + trimmed + "'.");
        }
        return normalizeBaseUrl(officialWebsite) + "api/profiles/" + trimmed + "/revision";
    }

    @NotNull
    @Contract("null -> fail")
    public static RemoteProfileManifest parseManifest(@Nullable JsonObject json) {
        if (json == null) {
            throw new IllegalArgumentException("Shared profile JSON response was empty.");
        }
        String id = optString(json, "id");
        int revision = optInt(json, "revision", 1);
        String name = optString(json, "name");
        String description = optString(json, "description");
        String type = optString(json, "type");
        String gameVersion = optString(json, "gameVersion");
        String loader = optString(json, "loader");
        String loaderVersion = optString(json, "loaderVersion");
        String syncMode = optString(json, "syncMode");

        int maxMemoryMb = 0;
        String serverAddress = null;
        if (json.has("runtimeConfig") && json.get("runtimeConfig").isJsonObject()) {
            JsonObject rc = json.getAsJsonObject("runtimeConfig");
            int rawMem = optInt(rc, "maxMemoryMb", 0);
            if (rawMem >= 256 && rawMem <= 65536) {
                maxMemoryMb = rawMem;
            }
            String addr = optString(rc, "serverAddress");
            if (addr != null && !containsControlChars(addr) && addr.length() <= 128) {
                serverAddress = addr;
            }
            // Security: deliberately ignore javaPath, preLaunchCommand, postExitCommand if present
        }

        List<RemoteEntry> entries = new ArrayList<>();
        if (json.has("entries") && json.get("entries").isJsonArray()) {
            JsonArray arr = json.getAsJsonArray("entries");
            for (JsonElement el : arr) {
                if (el == null || !el.isJsonObject()) continue;
                JsonObject obj = el.getAsJsonObject();
                String extId = optString(obj, "externalId");
                String src = optString(obj, "source");
                if (extId == null) {
                    if (optString(obj, "spigotId") != null) { src = "spigot"; extId = optString(obj, "spigotId"); }
                    else if (optString(obj, "modrinthId") != null) { src = "modrinth"; extId = optString(obj, "modrinthId"); }
                    else if (optString(obj, "hangarId") != null) { src = "hangar"; extId = optString(obj, "hangarId"); }
                    else if (optString(obj, "bukkitId") != null) { src = "bukkit"; extId = optString(obj, "bukkitId"); }
                    else if (optString(obj, "curseforgeId") != null) { src = "curseforge"; extId = optString(obj, "curseforgeId"); }
                    else if (optString(obj, "githubRepo") != null) { src = "github"; extId = optString(obj, "githubRepo"); }
                }
                String eName = optString(obj, "name");
                if (extId == null && eName == null) continue;
                entries.add(new RemoteEntry(
                        defaultStr(optString(obj, "kind"), "plugin"),
                        defaultStr(src, "modrinth"),
                        extId != null ? extId : eName,
                        eName != null ? eName : extId,
                        optString(obj, "pinnedVersion"),
                        obj.has("optional") && obj.get("optional").isJsonPrimitive() && obj.get("optional").getAsBoolean()
                ));
            }
        }

        List<String> packIds = new ArrayList<>();
        if (json.has("pluginPackIds") && json.get("pluginPackIds").isJsonArray()) {
            for (JsonElement el : json.getAsJsonArray("pluginPackIds")) {
                if (el != null && el.isJsonPrimitive()) {
                    String pid = el.getAsString().trim();
                    if (pid.matches("[A-Za-z0-9_-]{3,16}")) {
                        packIds.add(pid);
                    }
                }
            }
        }

        return new RemoteProfileManifest(
                id != null ? id : "unknown",
                Math.max(1, revision),
                name != null ? name : "Imported Profile",
                description != null ? description : "",
                type != null ? type : "PLUGINS",
                gameVersion != null ? gameVersion : "1.21.4",
                loader != null ? loader : "paper",
                loaderVersion != null ? loaderVersion : "",
                syncMode != null ? syncMode : "SNAPSHOT_ONCE",
                maxMemoryMb,
                serverAddress,
                entries,
                packIds
        );
    }

    @NotNull
    public static RemoteProfileManifest fetchProfile(@NotNull String profileIdOrUrl, @Nullable String officialWebsite) throws Exception {
        String url = resolveProfileUrl(profileIdOrUrl, officialWebsite, true);
        AL.info("Fetching shared profile from " + url + " ...");
        return parseManifest(Json.getAsObject(url));
    }

    @NotNull
    @Contract("null, _ -> fail")
    public static RevisionStatus checkRevisionUpdate(@Nullable Profile localProfile, @Nullable String officialWebsite) throws Exception {
        if (localProfile == null || localProfile.sourceProfileId == null || localProfile.sourceProfileId.trim().isEmpty()) {
            throw new IllegalArgumentException("Profile is not linked to a remote AutoPlug-Web shared profile.");
        }
        String url = resolveRevisionUrl(localProfile.sourceProfileId, officialWebsite);
        JsonObject obj = Json.getAsObject(url);
        int remoteRev = optInt(obj, "revision", localProfile.syncedRevision);
        return new RevisionStatus(localProfile.sourceProfileId, localProfile.syncedRevision, remoteRev);
    }

    @NotNull
    @Contract("null, _, _, _ -> fail; _, null, _, _ -> fail")
    public static ImportSummary importProfile(@Nullable RemoteProfileManifest manifest,
                                              @Nullable ProfileStore store,
                                              @Nullable PluginPackInstaller.PluginCommandRunner commandRunner,
                                              boolean optInSync) throws Exception {
        if (manifest == null) throw new IllegalArgumentException("Manifest cannot be null.");
        if (store == null) throw new IllegalArgumentException("ProfileStore cannot be null.");

        ProfileType profileType = mapProfileType(manifest.type);
        Profile created = store.create(manifest.name, manifest.gameVersion, manifest.loader, profileType);
        created.loaderVersion = manifest.loaderVersion;
        created.maxMemoryMb = manifest.maxMemoryMb;
        created.sourceProfileId = manifest.id;
        created.syncedRevision = manifest.revision;
        created.syncOptIn = optInSync;
        // Security: never set javaPath, preLaunchCommand, or postExitCommand from remote manifests
        created.javaPath = null;
        created.preLaunchCommand = null;
        created.postExitCommand = null;
        store.save(created);

        int installed = 0;
        int failed = 0;
        if (commandRunner != null) {
            for (RemoteEntry entry : manifest.entries) {
                if (entry.optional) continue;
                try {
                    String cmd = buildInstallCommand(entry);
                    if (cmd != null) {
                        if (commandRunner.run(cmd)) installed++;
                        else failed++;
                    }
                } catch (Exception e) {
                    failed++;
                    AL.warn("Failed installing profile entry '" + entry.name + "': " + e.getMessage());
                }
            }
        }

        int packsInstalled = 0;
        if (commandRunner != null) {
            for (String packId : manifest.pluginPackIds) {
                try {
                    if (commandRunner.run(".install plugin pack " + packId)) {
                        packsInstalled++;
                    }
                } catch (Exception e) {
                    AL.warn("Failed installing linked plugin pack '" + packId + "': " + e.getMessage());
                }
            }
        }

        return new ImportSummary(created, manifest, installed, failed, packsInstalled);
    }

    public static String buildInstallCommand(RemoteEntry entry) {
        if (entry == null || entry.externalId == null || entry.externalId.trim().isEmpty()) return null;
        String src = entry.source == null ? "" : entry.source.trim().toLowerCase(Locale.ROOT);
        String extId = entry.externalId.trim();
        if (containsControlChars(extId) || extId.contains(" ")) {
            throw new IllegalArgumentException("Unsafe externalId in shared profile: " + extId);
        }
        boolean isMod = "mod".equalsIgnoreCase(entry.kind);
        if (isMod) {
            if ("modrinth".equals(src) || "curseforge".equals(src)) {
                return ".install mod " + src + " " + extId;
            }
            return ".install mod " + extId;
        }
        PluginPackInstaller.PackEntry pe = new PluginPackInstaller.PackEntry(
                entry.name,
                "spigot".equals(src) ? extId : null,
                "bukkit".equals(src) ? extId : null,
                "modrinth".equals(src) ? extId : null,
                "hangar".equals(src) ? extId : null,
                "github".equals(src) ? extId : null,
                null,
                null
        );
        return PluginPackInstaller.buildInstallCommandForEntry(pe);
    }

    /**
     * Exports a local {@link Profile} to a safe, ID-only JSON manifest compatible with
     * AutoPlug-Web Shareable Profiles (strips local paths, hooks, and credentials).
     */
    @NotNull
    @Contract("null -> fail")
    public static String exportSafeManifestJson(@Nullable Profile profile) {
        if (profile == null) throw new IllegalArgumentException("Profile cannot be null.");
        JsonObject root = new JsonObject();
        root.addProperty("name", defaultStr(profile.name, "Exported Profile"));
        root.addProperty("type", profile.type != null ? profile.type.name() : "PLUGINS");
        root.addProperty("gameVersion", defaultStr(profile.gameVersion, ""));
        root.addProperty("loader", defaultStr(profile.loader, ""));
        root.addProperty("loaderVersion", defaultStr(profile.loaderVersion, ""));
        root.addProperty("syncMode", profile.syncOptIn ? "OPT_IN_SYNC" : "SNAPSHOT_ONCE");
        if (profile.sourceProfileId != null && !profile.sourceProfileId.trim().isEmpty()) {
            root.addProperty("sourceProfileId", profile.sourceProfileId);
            root.addProperty("revision", Math.max(1, profile.syncedRevision));
        }

        JsonObject rc = new JsonObject();
        if (profile.maxMemoryMb > 0) {
            rc.addProperty("maxMemoryMb", profile.maxMemoryMb);
        }
        root.add("runtimeConfig", rc);
        root.add("entries", new JsonArray());
        root.add("pluginPackIds", new JsonArray());
        return PRETTY_GSON.toJson(root);
    }

    public static ImportSummary fetchAndImport(String profileIdOrUrl,
                                               ProfileStore store,
                                               PluginPackInstaller.PluginCommandRunner commandRunner,
                                               boolean optInSync) throws Exception {
        RemoteProfileManifest manifest = fetchProfile(profileIdOrUrl, GD.OFFICIAL_WEBSITE);
        return importProfile(manifest, store, commandRunner, optInSync);
    }

    private static ProfileType mapProfileType(String raw) {
        if (raw == null) return ProfileType.PLUGINS;
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        for (ProfileType pt : ProfileType.values()) {
            if (pt.name().equals(upper)) return pt;
        }
        if ("MODS_CLIENT".equals(upper)) return ProfileType.MODS;
        return ProfileType.PLUGINS;
    }

    private static String normalizeSharePageUrlToApi(String url) {
        // Convert browser share link https://host/profiles/<id> -> https://host/api/profiles/<id>
        int idx = url.indexOf("/profiles/");
        if (idx > 0 && !url.contains("/api/profiles/")) {
            return url.substring(0, idx) + "/api/profiles/" + url.substring(idx + "/profiles/".length());
        }
        return url;
    }

    private static String normalizeBaseUrl(String officialWebsite) {
        String base = (officialWebsite == null || officialWebsite.trim().isEmpty())
                ? "https://autoplug.one/"
                : officialWebsite.trim();
        return base.endsWith("/") ? base : base + "/";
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

    private static String optString(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return null;
        try {
            String v = obj.get(key).getAsString().trim();
            return (v.isEmpty() || "null".equalsIgnoreCase(v)) ? null : v;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static int optInt(JsonObject obj, String key, int fallback) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return fallback;
        try {
            return obj.get(key).getAsInt();
        } catch (Exception ignored) {
            return fallback;
        }
    }

    private static String defaultStr(String v, String fallback) {
        return (v == null || v.trim().isEmpty()) ? fallback : v;
    }
}
