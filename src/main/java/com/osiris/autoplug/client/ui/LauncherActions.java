package com.osiris.autoplug.client.ui;

import java.util.Collections;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;

/** Application services used by the dashboard. Calls run outside Swing's event thread. */
public interface LauncherActions {
    /** Replaces the dashboard's activity listener; null releases it. Callbacks may arrive on any thread. */
    default void onProgress(Consumer<String> listener) {}
    /** Optional measured current-step progress (0–100); null or a negative value means indeterminate. */
    default void onProgressValue(Consumer<Integer> listener) {}
    /** Ensures compatible ready vanilla client/server defaults without replacing a valid user selection. */
    default ProfileInfo ensureDefaultProfiles(String gameVersion) throws Exception { throw unavailable(); }
    default List<ProfileInfo> profiles() throws Exception { return Collections.emptyList(); }
    default ProfileInfo createProfile(String name, String version, String loader, String type, boolean template) throws Exception { throw unavailable(); }
    default ProfileInfo cloneProfile(String sourceId, String name, String targetVersion, String loader) throws Exception { throw unavailable(); }
    default void deleteProfile(String id) throws Exception { throw unavailable(); }
    default String checkProfile(String id) throws Exception { throw unavailable(); }
    default String updateProfile(String id) throws Exception { throw unavailable(); }
    default void setTemplate(String id, boolean template) throws Exception { throw unavailable(); }
    default void addArtifact(String profileId, String jarPath, String modrinthId) throws Exception { throw unavailable(); }
    default com.osiris.autoplug.client.profiles.SharedProfileClientService.RemoteProfileManifest fetchSharedProfilePreview(String profileIdOrUrl) throws Exception { throw unavailable(); }
    default ProfileInfo importSharedProfile(String profileIdOrUrl, boolean optInSync) throws Exception { throw unavailable(); }
    default String exportSharedProfileJson(String profileId) throws Exception { throw unavailable(); }
    default List<WorldInfo> worlds() throws Exception { return Collections.emptyList(); }
    default WorldInfo createWorld(String name, String serverProfileId, String clientProfileId) throws Exception { throw unavailable(); }
    default void setWorldEulaAccepted(String id, boolean accepted) throws Exception { throw unavailable(); }
    default void launchWorld(String id, boolean share) throws Exception { throw unavailable(); }
    default void launchWorld(String id, boolean share, String profileId) throws Exception { launchWorld(id, share); }
    /** Starts an existing singleplayer save and returns the backend's launch status. */
    default String launchLocalWorld(String id, String version) throws Exception { throw unavailable(); }
    default String launchLocalWorld(String id, String version, String profileId) throws Exception { return launchLocalWorld(id, version); }
    default String preferredProfile(String target) throws Exception { return ""; }
    default void rememberProfile(String target, String profileId) throws Exception { }
    default String shareWorld(String id) throws Exception { throw unavailable(); }
    default String serverLog(String id) throws Exception { return "Start this online world to view its AutoPlug console."; }
    default void serverCommand(String id, String command) throws Exception { throw unavailable(); }
    default void stopWorld(String id) throws Exception { throw unavailable(); }
    default void restartWorld(String id) throws Exception { throw unavailable(); }
    default void launchProfile(String profileId, String host, int port) throws Exception { throw unavailable(); }
    default void stopProfile(String profileId) throws Exception { throw unavailable(); }
    default void saveProfileOverrides(String profileId, ProfileOverrides overrides) throws Exception { throw unavailable(); }
    default SettingsInfo settings() throws Exception { return new SettingsInfo(); }
    default void saveSettings(SettingsInfo settings) throws Exception { throw unavailable(); }
    /** Deliver sign-in instructions (loopback URL or device code) before waiting for the account provider. Never log tokens. */
    default java.nio.file.Path dataDirectory() { return null; }
    default void signInMicrosoft(Consumer<String> instructions) throws Exception { throw unavailable(); }
    default void signInMicrosoft(Consumer<String> instructions, boolean useDeviceCode) throws Exception { signInMicrosoft(instructions); }
    default List<AccountInfo> accounts() throws Exception { return Collections.emptyList(); }
    default void selectAccount(String uuid) throws Exception { throw unavailable(); }
    default void removeAccount(String uuid) throws Exception { throw unavailable(); }
    default void signOut() throws Exception { }

    static UnsupportedOperationException unavailable() {
        return new UnsupportedOperationException("The launcher service is not available yet.");
    }

    /** A saved, ownership-verified Microsoft account. */
    final class AccountInfo {
        public final String username, uuid;
        public final boolean active;

        public AccountInfo(String username, String uuid, boolean active) {
            this.username = username == null ? "" : username;
            this.uuid = uuid == null ? "" : uuid;
            this.active = active;
        }
    }

    final class ProfileOverrides {
        public int maxMemoryMb;
        public String jvmArgs = "";
        public int windowWidth;
        public int windowHeight;
        public String javaPath = "";
        public String preLaunchCommand = "";
        public String postExitCommand = "";

        public ProfileOverrides() {}

        public ProfileOverrides(int maxMemoryMb, String jvmArgs, int windowWidth, int windowHeight,
                                String javaPath, String preLaunchCommand, String postExitCommand) {
            this.maxMemoryMb = Math.max(0, maxMemoryMb);
            this.jvmArgs = jvmArgs == null ? "" : jvmArgs.trim();
            this.windowWidth = Math.max(0, windowWidth);
            this.windowHeight = Math.max(0, windowHeight);
            this.javaPath = javaPath == null ? "" : javaPath.trim();
            this.preLaunchCommand = preLaunchCommand == null ? "" : preLaunchCommand.trim();
            this.postExitCommand = postExitCommand == null ? "" : postExitCommand.trim();
        }

        public boolean hasAnyOverride() {
            return maxMemoryMb > 0 || !jvmArgs.isEmpty() || windowWidth > 0 || windowHeight > 0
                    || !javaPath.isEmpty() || !preLaunchCommand.isEmpty() || !postExitCommand.isEmpty();
        }
    }

    final class ProfileInfo {
        public final String id, name, gameVersion, loader, type, directory, migrationSummary;
        public final boolean template, launchable, running;
        public final long runningSinceMs, playtimeSeconds, lastPlayedAt;
        public final ProfileOverrides overrides;
        public ProfileInfo(String id, String name, String gameVersion, String loader, String type, String directory, boolean template) {
            this(id, name, gameVersion, loader, type, directory, template, "", true, false, 0L, 0L, 0L, new ProfileOverrides());
        }
        public ProfileInfo(String id, String name, String gameVersion, String loader, String type, String directory, boolean template, String migrationSummary, boolean launchable) {
            this(id, name, gameVersion, loader, type, directory, template, migrationSummary, launchable, false, 0L, 0L, 0L, new ProfileOverrides());
        }
        public ProfileInfo(String id, String name, String gameVersion, String loader, String type, String directory, boolean template, String migrationSummary, boolean launchable,
                           boolean running, long runningSinceMs, long playtimeSeconds, long lastPlayedAt, ProfileOverrides overrides) {
            this.id = id; this.name = name; this.gameVersion = gameVersion; this.loader = loader;
            this.type = type; this.directory = directory; this.template = template;
            this.migrationSummary = migrationSummary; this.launchable = launchable;
            this.running = running;
            this.runningSinceMs = runningSinceMs;
            this.playtimeSeconds = Math.max(0L, playtimeSeconds);
            this.lastPlayedAt = Math.max(0L, lastPlayedAt);
            this.overrides = overrides == null ? new ProfileOverrides() : overrides;
        }
        @Override public String toString() { return name + " · " + gameVersion + " / " + loader; }
    }

    final class WorldInfo {
        public final String id, name, serverProfileId, clientProfileId, directory, thumbnail, gameVersion;
        public final boolean running, local;
        public final boolean modded, sizeComplete, cheats, hardcore, quickPlayEligible, metadataAvailable;
        public final long lastPlayed, sizeBytes, runningSinceMs, playtimeSeconds;
        public final List<String> dataPacks;
        public WorldInfo(String id, String name, String serverProfileId, String clientProfileId, String directory, String thumbnail, boolean running) {
            this(id, name, serverProfileId, clientProfileId, directory, thumbnail, running, false, "");
        }
        public WorldInfo(String id, String name, String serverProfileId, String clientProfileId, String directory, String thumbnail, boolean running, boolean local, String gameVersion) {
            this(id, name, serverProfileId, clientProfileId, directory, thumbnail, running, local, gameVersion,
                    false, -1, -1, false, Collections.emptyList(), false, false, false, false, 0L, 0L);
        }
        public WorldInfo(String id, String name, String serverProfileId, String clientProfileId, String directory, String thumbnail, boolean running, boolean local, String gameVersion,
                         boolean modded, long lastPlayed, long sizeBytes, boolean sizeComplete, List<String> dataPacks, boolean cheats, boolean hardcore, boolean quickPlayEligible) {
            this(id, name, serverProfileId, clientProfileId, directory, thumbnail, running, local, gameVersion,
                    modded, lastPlayed, sizeBytes, sizeComplete, dataPacks, cheats, hardcore, quickPlayEligible, true, 0L, 0L);
        }
        public WorldInfo(String id, String name, String serverProfileId, String clientProfileId, String directory, String thumbnail, boolean running, boolean local, String gameVersion,
                         boolean modded, long lastPlayed, long sizeBytes, boolean sizeComplete, List<String> dataPacks, boolean cheats, boolean hardcore, boolean quickPlayEligible,
                         long runningSinceMs, long playtimeSeconds) {
            this(id, name, serverProfileId, clientProfileId, directory, thumbnail, running, local, gameVersion,
                    modded, lastPlayed, sizeBytes, sizeComplete, dataPacks, cheats, hardcore, quickPlayEligible, true, runningSinceMs, playtimeSeconds);
        }
        private WorldInfo(String id, String name, String serverProfileId, String clientProfileId, String directory, String thumbnail, boolean running, boolean local, String gameVersion,
                         boolean modded, long lastPlayed, long sizeBytes, boolean sizeComplete, List<String> dataPacks, boolean cheats, boolean hardcore, boolean quickPlayEligible, boolean metadataAvailable,
                         long runningSinceMs, long playtimeSeconds) {
            this.id = id; this.name = name; this.serverProfileId = serverProfileId; this.clientProfileId = clientProfileId; this.directory = directory;
            this.thumbnail = thumbnail; this.running = running; this.local = local; this.gameVersion = gameVersion == null ? "" : gameVersion;
            this.modded = modded; this.lastPlayed = lastPlayed; this.sizeBytes = sizeBytes; this.sizeComplete = sizeComplete;
            this.dataPacks = Collections.unmodifiableList(new java.util.ArrayList<>(dataPacks == null ? Collections.emptyList() : dataPacks));
            this.cheats = cheats; this.hardcore = hardcore; this.quickPlayEligible = quickPlayEligible; this.metadataAvailable = metadataAvailable;
            this.runningSinceMs = Math.max(0L, runningSinceMs);
            this.playtimeSeconds = Math.max(0L, playtimeSeconds);
        }
        public WorldInfo withRuntime(long runningSinceMs, long playtimeSeconds) {
            return new WorldInfo(id, name, serverProfileId, clientProfileId, directory, thumbnail, running, local, gameVersion,
                    modded, lastPlayed, sizeBytes, sizeComplete, dataPacks, cheats, hardcore, quickPlayEligible, metadataAvailable,
                    runningSinceMs, playtimeSeconds);
        }
        @Override public String toString() { return name; }
    }

    final class SettingsInfo {
        public String java8 = "", java17 = "", java21 = "", defaultProfile = "", account = "Not signed in", activeAccountUuid = "";
        public Map<Integer, String> javaPaths = new LinkedHashMap<>();
        public int port = 25565;
        public boolean upnp = true;
        public boolean rememberAccount = true;
        public boolean fullscreen = true;
        /** Keep Minecraft settings/configs (including mods and plugins) intact between versions. Enabled by default. */
        public boolean keepConfigs = true;
        /** True when signed into a Microsoft account that passed the Minecraft: Java Edition ownership check. Launching requires it. */
        public boolean authenticated = false;
        /** Allocated maximum Minecraft client heap memory in MiB (default 4096 MiB = 4 GB). */
        public int maxMemoryMb = 4096;
        /** Optional extra JVM arguments appended before Minecraft's main class. */
        public String jvmArgs = "-XX:+UseG1GC";
        /** Custom game window width/height when fullscreen is disabled. */
        public int windowWidth = 1280;
        public int windowHeight = 720;
        /** Launcher window behavior when Minecraft starts: Keep open, Minimize, or Hide to tray. */
        public String onLaunchBehavior = "Keep open";
        /** Automatically check profile/pack updates in the background on startup. */
        public boolean autoCheckUpdates = true;
        /** Surface the console automatically if a world server crashes or errors. */
        public boolean showConsoleOnCrash = true;
    }
}
