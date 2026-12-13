# AutoPlug-Client Release Notes & Changelog

**AutoPlug v.11.0.0 released!** @everyone
The largest update ever, at the best time of the year! :tada: :gift:

- **Full Minecraft Client Launcher** – launch Vanilla, Fabric, Forge, NeoForge & Quilt straight from AutoPlug.
- **Version-Free Auto-Adapting Profiles** – build your setup once; AutoPlug auto-upgrades & downgrades mods for any server or world version.
- **Mix Anything in One Profile** – freely combine mods, plugins, modpacks, shaders, resource packs & datapacks with drag-and-drop.
- **True 1-Click Server & World Join** – click any icon in the minimalist grid to launch with smart matching, zero popups, zero profile hunting.
- **Client + Server + Online Worlds Unified** – play, host & share multiplayer worlds with UPnP straight from one app—no separate server setup.
- **Next-Gen Console & Visual Config** – colorized terminal, live player controls, instant crash diagnostics & full GUI config editing.
- **Built-In Crash & World Protection** – pre-launch mod conflict guard, 1-click world snapshots & automatic pre-restore safety backups.
- **Switch in Seconds** – 1-click browser Microsoft login (multi-account) + instant import from Prism, MultiMC, Modrinth, CurseForge & `.minecraft`.

Server owners, fear not! This update also contains 41 fixes + new features from open Github issues. You can find the full list here: https://github.com/Osiris-Team/AutoPlug-Client/blob/master/RELEASE_NOTES.md

This update is completely free, thus any purchase over https://autoplug.one/store is greatly appreciated!

https://github.com/Osiris-Team/AutoPlug-Releases

## 2026-12-13

### Bug Fixes & Core Improvements

- **Allow null plugin `author` metadata (#196):** Plugins without an `author`/`authors` field in `plugin.yml` or `velocity-plugin.json` threw errors or were permanently marked `exclude: true` even when the user manually configured an update ID or author in `plugins.yml`. Fixed null-author parsing in `UtilsMinecraft` and `SpigotSearchByName`/`SpigotSearchByAuthor`, and updated `TaskPluginsUpdater` so plugins with any configured update source or manual author are included and missing metadata no longer permanently overwrites `exclude: true`.
- **Persist source IDs on `.install plugin` / `.install mod` (#218, #146):** Installing a plugin via `.install plugin bukkit...` did not write its source ID into `plugins.yml`, causing the next `.check plugins` run to search Spigot first (and a typo checked `mSpigotId` instead of `mBukkitId`). Added `persistInstalledPluginSource`/`persistInstalledModSource` in `Commands`, fixed the `mBukkitId` typo in `TaskPluginsUpdater`, and added case-insensitive asset matching in `GithubSearch` and `JenkinsSearch`.
- **Per-plugin and per-mod update profiles (#61):** Users could only configure a single global update profile (`NOTIFY`, `MANUAL`, or `AUTOMATIC`) for all plugins. Added a validated `custom-profile` option per plugin/mod in `plugins.yml`/`mods.yml` overriding the global updater profile.
- **GitHub API authentication token (#192):** Unauthenticated GitHub API requests hit strict IP rate limits when checking multiple servers or plugins concurrently. Added a masked `github-token` setting in `UpdaterConfig` (with `GITHUB_TOKEN` env fallback) sent strictly over HTTPS to `api.github.com`/`github.com`.
- **Skip checks on recently updated plugins (#220):** Checking every plugin on every restart caused unnecessary API load and timeouts. Added `plugins-updater.skip-recently-updated-hours` in `UpdaterConfig` and `TaskPluginsUpdater.isRecentlyUpdated` to skip recently modified plugin JARs (bypassed by `force-update: true` or manual `.check plugins`).
- **Cyrillic / non-ASCII directory and JAR paths (#55):** Passing absolute `-jar` paths with Cyrillic or accented characters caused JVM launcher/agent errors on Windows. Updated `Server` to set `ProcessBuilder.directory(GD.WORKING_DIR)` and relativize `-jar` paths inside the working directory, and fixed URI-to-`File` and `charAt` handling in `UtilsJar` and `UtilsString`.
- **Preserve server ANSI escape codes (#131 partial):** AutoPlug's keyword line colorizer overwrote existing ANSI escape sequences emitted by the server process. Updated `Server` to skip keyword wrapping when a line already contains `\u001B[`.
- **Panel restart hook & Pterodactyl self-update fix (#118, #305):** On Pterodactyl, `TaskSelfUpdater` overwrote hardcoded `./AutoPlug-Client.jar` instead of the running JAR and exited with code `0`, leaving the server stopped instead of restarting. Added `self-updater.restart-mode` (`AUTO`, `LOCAL`, `PANEL`, `PANEL_EXIT_ZERO`), expanded `UtilsEnvironment.isManagedPanelEnvironment` (Pterodactyl/Pelican/PufferPanel), replaced `UtilsJar.getThisJar()` in place, and exited with code `1` in `AUTO`/`PANEL` mode to trigger panel auto-restart.
- **Spigot BuildTools local Git fallback (#197):** Running BuildTools on restricted systems without a system-wide `git` failed with `Cannot run program "git"`. Updated `SpigotUpdater` to detect portable git under `./autoplug/system/git/{cmd,bin,mingw64/bin}`, prepend it to BuildTools' `PATH`, and log an actionable hint on git errors.

### Backup & Restarter Enhancements

- **Maximum backup count retention (#226):** Backup retention only supported `max-days`, risking disk exhaustion on frequent restarts. Added `max-saves` in `BackupConfig` and `TaskBackup.pruneExcessBackups` to delete the oldest backups before creating a new one.
- **Uncompressed directory backups (#138):** Packaging backups into a single `.zip` broke setups with strict per-file upload size limits. Added `compress: true/false` in `BackupConfig` and `TaskBackup.copyUncompressedBackup` so uncompressed `<date>-BACKUP/` folders are created and cleaned up by `max-days`/`max-saves`.
- **CRC-32 parity check before backups (#216):** Backups ran even when no files changed since the last backup. Added `parity-check` in `BackupConfig` and `last-backup-crc32` in `SystemConfig` so `TaskBackup.computeBackupCrc32` skips unchanged backups.
- **Skip or delay scheduled restarts when players are online (#137):** Scheduled restarts unconditionally kicked online players. Added `when-players-online` (`RESTART`, `SKIP`, `DELAY`) and `delay-check-interval-seconds` in `RestarterConfig` plus `RestartPlayerGuard` in `RestartJob` and `CustomRestartJob`.

### Updaters, Sources & Commands

- **Upstream `ProjectUnified/MCServerUpdater` merge + Forge, NeoForge, Quilt, DashSpigot & PocketMine-MP (#155, #141):** The server updater lacked Forge, NeoForge, Quilt, and PocketMine-MP support. Merged upstream `ProjectUnified/MCServerUpdater` (`f3de6e4`: `ForgeLikeUpdater`, `ForgeUpdater`, `NeoForgeUpdater`, `QuiltUpdater`, `ScriptLauncher`, `DashSpigotUpdater`, `VersionUtils` fix), added `PocketMineUpdater` (`pocketmine`, `pocketmine-mp`, `pmmp`) and `forge-recommended`, fixed Windows case-insensitive `PATH` in `ScriptLauncher`, and updated `TaskServerUpdater` to run installer-based loaders in the server directory in `AUTOMATIC` mode.
- **Unified GitHub Releases & Actions + ZIP extraction fix (#157, #258):** GitHub updates ignored pre-releases, lacked GitHub Actions workflow artifact support, and had a broken ZIP unpacker in `TaskPluginDownload`. Added `release-type` (`latest`, `pre-release`, `any`, `actions`) under a single `alternatives.github` config block with automatic fallback to `GithubActionsSearch` when a `github-token` is set, and replaced ZIP extraction with Zip-Slip-safe `ZipFile` extraction and fixed best-JAR selection in `TaskPluginDownload` and `TaskModDownload`.
- **Hash-checked `custom-download-url`-only updates (#227):** Plugins/mods with only a static `custom-download-url` (e.g. Geyser/Floodgate) could not be checked for updates. Added `CustomDownloadUrlChecker` to download and compare SHA-256 against the installed JAR when no other source ID/check URL is configured.
- **Strict plugin MC version compatibility checks (#244):** Spigot and Bukkit plugin updates ignored the running Minecraft version (and `TaskPluginsUpdater` had a missing assignment bug for `server_updater_version`). Added `VersionCompatibility`, `plugins-updater.strict-version-check`, and per-plugin `force-latest` across Spigot (`testedVersions`), Bukkit/CurseForge (`gameVersion`), and Hangar while allowing missing metadata.
- **PaperMC Hangar plugin support (#256):** PaperMC's Hangar platform was unsupported. Added `HangarSearch` (Hangar REST API v1), `hangar-id` in `plugins.yml`, and `.install plugin hangar <slug>`.
- **Unified Bukkit / CurseForge v1 plugin support (#171):** BukkitDev and CurseForge share the same numeric Project ID, yet plugins could fail on the legacy `servermods` endpoint. Added automatic fallback to `CurseForgeAPI.searchUpdatePlugin` (CurseForge v1) inside `ResourceFinder.findPluginByBukkitId` and added `.install plugin curseforge <id>` mapped to `bukkit-id`.
- **Generic Maven Repository updater (#115):** Maven-hosted builds (e.g. EngineHub WorldGuard/WorldEdit dev snapshots) could not be updated automatically. Added `MavenSearch` parsing `maven-metadata.xml` (SNAPSHOT and release) under `alternatives.maven` for plugins and mods.
- **Generalized BlobBuilds & static `builds.json` support (#222, #63):** Build servers such as BlobBuilds (`blob.build`, used by Slimefun4) and static GitHub Pages `builds.json` repos were not parsed by `CustomCheckURL`. Extended `CustomCheckURL` to natively parse BlobBuilds JSON (`buildId` + `fileDownloadUrl`) and generic numeric `builds.json` maps without hardcoding any third-party host.
- **Direct URL install commands (#237):** Users could not install plugins/mods from direct `.jar` URLs or platform page links. Added `InstallUrlParser` and `.install plugin/mod url <url>` (`.ip url`/`.im url`), rejecting non-`.jar` direct links and auto-resolving Spigot, Modrinth, Hangar, and GitHub page URLs.
- **Enhanced MANUAL & single-item update commands (#76, #159 partial, #198 partial):** `MANUAL` mode lacked commands to apply downloaded plugins or trigger immediate updates for single items. Added `.mupdate`, `.uplugins`/`.update plugins`, `.uplugin <name>`/`.update plugin <name>`, `.check plugin <name>`, `.umods`/`.umod <name>`, `.check mod <name>`, `.userver`, `.ujava`, and `.uself`.
- **Auto-install required plugin & mod dependencies (#245):** Installing a plugin or mod left mandatory dependencies missing. Added `DependencyResolver` (`plugin.yml`, `bungee.yml`, `velocity-plugin.json`, `fabric.mod.json`, `mods.toml`) and cycle-safe auto-installation in `Commands.installPlugin`/`installMod`.
- **Auto Datapack updater (#62):** World datapacks had no automatic update mechanism. Added `DatapacksConfig` (`autoplug/datapacks.yml`), `TaskDatapacksUpdater` (Modrinth SHA-1 auto-detection, `custom-check-url`, `custom-download-url`), and `.check datapacks` / `.update datapacks` / `.install datapack`.
- **Pre/Post custom lifecycle tasks (#199):** Users could not run custom shell commands or scripts around startup/shutdown. Added `CustomTasksConfig` (`autoplug/custom-tasks.yml`, disabled by default) and `CustomTasksRunner` for all 6 lifecycle hooks (`pre/post-ap-startup`, `pre/post-server-start`, `pre/post-ap-shutdown`).
- **Pre-startup performance booster (#164):** Unnecessary background user processes could contend for CPU/RAM. Added `PerformanceBooster` (disabled by default in `GeneralConfig`) with include/exclude lists and system/ancestor process protection.
- **Static malicious JAR scanner (#16):** Users had no built-in way to check plugin JARs for risky Java APIs. Added zero-dependency JVM classfile constant-pool scanner `MaliciousJarScanner` (0–100% safety score) with `.scan` (`.sc`), `.scan plugins` (`.scp`), and `.scan <folder-path>`.

### Security & External Surface Review

- **New External URLs / APIs:**
  - `https://hangar.papermc.io/api/v1/projects/{slug}/versions` (`HangarSearch`, unauthenticated HTTPS; may return `externalUrl` on third-party hosts).
  - `https://api.github.com/repos/pmmp/PocketMine-MP/releases` (`PocketMineUpdater`, optional `github-token`).
  - `https://files.minecraftforge.net/net/minecraftforge/forge/promotions_slim.json` & `https://maven.minecraftforge.net/net/minecraftforge/forge/...` (`ForgeUpdater`, upstream `MCServerUpdater`).
  - `https://maven.neoforged.net/api/maven/versions/releases/net/neoforged/...` & `.../releases/net/neoforged/...` (`NeoForgeUpdater`, upstream `MCServerUpdater`).
  - `https://meta.quiltmc.org/v3/versions/*` & `https://maven.quiltmc.org/repository/release/org/quiltmc/quilt-installer/...` (`QuiltUpdater`, upstream `MCServerUpdater`).
  - `https://jenkins.dashnetwork.xyz/` (`DashSpigotUpdater`, upstream `MCServerUpdater`; only contacted if `software: dashspigot`).
  - `https://api.github.com/repos/{owner}/{repo}/actions/...` (`GithubActionsSearch`, requires `github-token`).
  - User-configured URLs: Maven repos (`MavenSearch`), `custom-check-url` (`CustomCheckURL` including BlobBuilds / `builds.json`), `custom-download-url` (`CustomDownloadUrlChecker`), and `.install plugin/mod/datapack url`.
  - Extended existing APIs: `https://api.curseforge.com/v1/mods/{id}/files` (CurseForge v1 fallback for `bukkit-id`) and `https://api.modrinth.com/v2` (datapacks & mod search).
- **Upstream `ProjectUnified/MCServerUpdater` (`f3de6e4`) Security Review:** Audited all 8 changed/added files (`ForgeLikeUpdater`, `ForgeUpdater`, `NeoForgeUpdater`, `QuiltUpdater`, `ScriptLauncher`, `DashSpigotUpdater`, `PandaSpigotUpdater`, `VersionUtils`, `UpdateBuilder`); no obfuscation, no unexpected endpoints, no new dependencies, and discrete-argument `ProcessBuilder` invocation in `ScriptLauncher` (no shell-string concatenation).
- **Hardening & Attack-Surface Notes:**
  - `github-token` is masked in debug logs and restricted via `GithubSearch.isTrustedGithubHost` to exact `https://api.github.com` and `https://github.com` hosts only.
  - `.zip` extraction in `TaskPluginDownload.extractBestJarFromArchive` uses `java.util.zip.ZipFile` with canonical path containment checks to block Zip Slip traversal entries.
  - `CustomTasksRunner` (`custom-tasks.yml`) and `PerformanceBooster` (`general.yml`) are **disabled by default**; write access to `custom-tasks.yml` grants OS command execution, and write access to `./autoplug/system/git` controls the `git` binary on BuildTools `PATH`.
  - `DependencyResolver` auto-installs missing dependencies using the top search match without interactive confirmation; `MaliciousJarScanner` is static/heuristic-only and does not execute bytecode.
