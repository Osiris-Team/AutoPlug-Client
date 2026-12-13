# AutoPlug-Client – Open GitHub Issues Progress Tracker

Date: 2026-12-13 | Repository: `Osiris-Team/AutoPlug-Client` | **No commits created** (all changes remain uncommitted for review).
Verification: `62/62` tests passed (0 failures, 0 errors), including **live real-world API tests** (`LiveIntegrationAndRegressionTest`) and **backwards-compatibility regression tests** confirming no breaking changes to existing configs/defaults.

## Summary

| Status | Count |
| :--- | :---: |
| ✅ Implemented / Fixed | **31** |
| ☑️ Already Fixed / Implemented Previously | **4** (`#63`, `#144`, `#148`, `#190`) |
| 🟡 Partially Implemented (Client-side done) | **3** (`#131`, `#159`, `#198`) |
| 🚫 Not Planned | **2** (`#50`, `#90`) |
| ⏭️ Handed off to `AutoPlug-Web` / Deferred | **4** (`#38`, `#96`, `#201`, `#207` — see `AUTOPLUG_WEB_HANDOFF.md`) |
| **Total Open Issues Reviewed** | **44** |

---

## Security & External Surface Review

### New / Extended External URLs & APIs

| Issue | Class | Endpoint / URL Pattern | Auth / Security Notes |
| :--- | :--- | :--- | :--- |
| `#256` | `HangarSearch` | `https://hangar.papermc.io/api/v1/projects/{slug}/versions?limit=25&platform={platform}` | Unauthenticated HTTPS GET; downloads follow Hangar's `downloadUrl` or `externalUrl` (which may point to third-party hosts). |
| `#141` | `PocketMineUpdater` | `https://api.github.com/repos/pmmp/PocketMine-MP/releases` | HTTPS GET; sends `github-token` if configured; downloads `PocketMine-MP.phar`. |
| `#155` | `ForgeUpdater` (upstream `MCServerUpdater`) | `https://files.minecraftforge.net/net/minecraftforge/forge/promotions_slim.json` & `https://maven.minecraftforge.net/net/minecraftforge/forge/{ver}/forge-{ver}-installer.jar` | Unauthenticated HTTPS GET + HEAD probe; runs official Forge installer via `java -jar ... --installServer .`. |
| `#155` | `NeoForgeUpdater` (upstream `MCServerUpdater`) | `https://maven.neoforged.net/api/maven/versions/releases/net/neoforged/{artifact}` & `.../releases/net/neoforged/{artifact}/{ver}/{artifact}-{ver}-installer.jar` | Unauthenticated HTTPS GET; runs official NeoForge installer via `java -jar ... --installServer .`. |
| `#155` | `QuiltUpdater` (upstream `MCServerUpdater`) | `https://meta.quiltmc.org/v3/versions/*` & `https://maven.quiltmc.org/repository/release/org/quiltmc/quilt-installer/...` | Unauthenticated HTTPS GET; runs official Quilt installer via `java -jar ... install server`. |
| `#155` | `DashSpigotUpdater` (upstream `MCServerUpdater`) | `https://jenkins.dashnetwork.xyz/` (job `DashSpigot`, artifact `paperclip\.jar`) | Third-party Jenkins host; only contacted when `server-updater.software` is set to `dashspigot`. |
| `#258` | `GithubActionsSearch` (via `GithubSearch`) | `https://api.github.com/repos/{owner}/{repo}/actions[/workflows/{wf}]/runs` & `/actions/runs/{id}/artifacts` | **Requires `github-token`** (`Authorization: Bearer <token>`); downloads zipped workflow artifacts. |
| `#157` | `GithubSearch` | `https://api.github.com/repos/{owner}/{repo}/releases?per_page=30` (in addition to existing `/releases/latest`) | Optional `Authorization: Bearer <token>` over HTTPS. |
| `#115` | `MavenSearch` | User-configured `repo-url` (e.g. `https://maven.enginehub.org/repo/.../maven-metadata.xml` & `.jar`) | Arbitrary user-supplied HTTP/HTTPS URL configured in `plugins.yml` / `mods.yml`. |
| `#222` | `CustomCheckURL` | Generalized JSON parser supporting any **BlobBuilds** API (e.g. `https://blob.build/api/builds/{project}/{channel}`) or static GitHub Pages `builds.json` repo | No hardcoded third-party host; only contacts URLs explicitly configured in `custom-check-url`. |
| `#227`, `#237`, `#62` | `CustomDownloadUrlChecker`, `InstallUrlParser`, `Commands` | User-configured direct `http://` / `https://` `.jar` or `.zip` URLs | Arbitrary user-supplied URLs; `CustomDownloadUrlChecker` compares SHA-256 for change detection only, not cryptographic trust. |
| `#171` | `CurseForgeAPI` | Existing `https://api.curseforge.com/v1/mods/{id}/files` | Reuses existing CurseForge v1 API key in `CurseForgeJson` as automatic fallback for `bukkit-id`. |
| `#62`, `#245` | `TaskDatapacksUpdater`, `Commands` | Existing `https://api.modrinth.com/v2` (`/version_file/{sha1}`, `/project/{id}/version`, `/search`) | Unauthenticated HTTPS GET; extended for datapacks and mod name search. |

### Credentials, Execution & Attack-Surface Notes

- **GitHub Token (`#192`, `#258`):** `github-token` is stored in plaintext in `autoplug/updater.yml` (or `GITHUB_TOKEN` env var), masked in debug dumps via `UtilsConfig.printAllModulesToDebugExceptServerKey`, and gated by `GithubSearch.isTrustedGithubHost` so `Authorization: Bearer` is only sent over `https://` to exact hosts `api.github.com` or `github.com`.
- **Upstream `ProjectUnified/MCServerUpdater` Merge Review (`f3de6e4`):** Reviewed all 8 upstream changed/added files (`ForgeLikeUpdater`, `ForgeUpdater`, `NeoForgeUpdater`, `QuiltUpdater`, `ScriptLauncher`, `DashSpigotUpdater`, `PandaSpigotUpdater`, `VersionUtils`, `UpdateBuilder`); found no obfuscation, no unexpected endpoints, no new dependencies, and safe discrete-arg `ProcessBuilder` invocation in `ScriptLauncher` (improved Windows case-insensitive `PATH` lookup and `TaskServerUpdater` working directory for installer-based loaders).
- **Arbitrary Shell Execution (`#199`):** `CustomTasksRunner` executes commands from `autoplug/custom-tasks.yml` via `cmd.exe /c` or `/bin/sh -c`; disabled by default (`enable: false`) with a 120s timeout, and write access to `custom-tasks.yml` grants OS command execution.
- **Process Termination (`#164`):** `PerformanceBooster` terminates processes via `ProcessHandle.destroy()`; disabled by default (`enable: false`, `kill-non-system-processes: false`) and always protects AutoPlug's PID, all ancestor PIDs, `root`/`SYSTEM` users, and a default `exclude-list`.
- **ZIP Extraction / Zip Slip (`#157`, `#258`):** `TaskPluginDownload.extractBestJarFromArchive` extracts `.zip` archives using `java.util.zip.ZipFile` with canonical path containment checks (`resolved.startsWith(baseDirPath)`), rejecting Zip Slip traversal entries (`../../...`) with `SecurityException`.
- **Local Git `PATH` Injection (`#197`):** `SpigotUpdater.configureLocalGitPath` prepends `./autoplug/system/git/{cmd,bin,mingw64/bin}` to BuildTools' `PATH`; write access to that folder controls the `git` binary executed during Spigot builds.
- **Unattended Dependency Auto-Install (`#245`):** `.install plugin` / `.install mod` installs missing mandatory dependencies by picking the top Spigot/Modrinth search hit non-interactively; verify installed dependency JARs if using plugins with ambiguous dependency names.
- **Static JAR Scanner Limitations (`#16`):** `MaliciousJarScanner` parses `.class` constant pools statically without loading or executing bytecode, but its 0–100% score is heuristic-only and cannot guarantee safety against obfuscated payloads.

---

## 1. Implemented / Fixed (Easy → Hard)

### Phase 1 – Easy Bug Fixes & Config Features

- [x] **[#196](https://github.com/Osiris-Team/AutoPlug-Client/issues/196) – Allow author to be null when retrieving details from plugin jar**
  Plugins without an `author`/`authors` field in `plugin.yml` or `velocity-plugin.json` threw errors or were permanently marked `exclude: true` even when the user manually configured an update ID or author in `plugins.yml`.
  Fixed null-author parsing in `UtilsMinecraft` and `SpigotSearchByName`/`SpigotSearchByAuthor`, and updated `TaskPluginsUpdater` so plugins with any configured update source or manual author are included and missing metadata no longer permanently overwrites `exclude: true`.

- [x] **[#218](https://github.com/Osiris-Team/AutoPlug-Client/issues/218) – `.install plugin bukkit31620`, saves the Spigot ID instead?**
  Installing a plugin via `.install plugin bukkit...` did not write its source ID into `plugins.yml`, causing the next `.check plugins` run to search Spigot first (and a typo checked `mSpigotId` instead of `mBukkitId`).
  Added `persistInstalledPluginSource` / `persistInstalledModSource` in `Commands` to save the chosen source ID/URL immediately on install and fixed the `mBukkitId` typo in `TaskPluginsUpdater`.

- [x] **[#146](https://github.com/Osiris-Team/AutoPlug-Client/issues/146) – Dynmap does not update via the plugin updater**
  Dynmap failed to update because `.install plugin bukkit31620` lost the Bukkit ID and GitHub/Jenkins asset matching was strictly case-sensitive.
  Persisting `bukkit-id` on install (from `#218`), adding automatic CurseForge v1 fallback (`#171`), and adding case-insensitive asset-matching fallbacks in `GithubSearch` and `JenkinsSearch` resolve Dynmap updates (verified live against Dynmap ID `31620`).

- [x] **[#61](https://github.com/Osiris-Team/AutoPlug-Client/issues/61) – Update Profile per Plugin**
  Users could only configure a single global update profile (`NOTIFY`, `MANUAL`, or `AUTOMATIC`) for all plugins, causing issues with premium or sensitive plugins.
  Added a validated per-plugin and per-mod `custom-profile` option in `plugins.yml`/`mods.yml` that overrides the global updater profile in `TaskPluginsUpdater` and `TaskModsUpdater`.

- [x] **[#192](https://github.com/Osiris-Team/AutoPlug-Client/issues/192) – Option to provide Github authentication credentials**
  Unauthenticated GitHub API calls quickly hit strict IP rate limits when updating multiple servers or plugins concurrently.
  Added a masked `github-token` setting in `UpdaterConfig` (with `GITHUB_TOKEN` env fallback) and sent it via `Authorization: Bearer <token>` strictly over HTTPS to `api.github.com`/`github.com` across `GithubSearch`, `GithubActionsSearch`, `TaskPluginDownload`, `TaskModDownload`, and `mcserverupdater` `WebUtils`.

- [x] **[#226](https://github.com/Osiris-Team/AutoPlug-Client/issues/226) – Maximum amount of backups to keep at a time**
  Backup retention only supported `max-days`, so frequent server restarts could fill up disk space unless old backups were deleted manually.
  Added `max-saves` to `BackupConfig` and `TaskBackup.pruneExcessBackups` to automatically delete the oldest backup(s) before creating a new one whenever the limit is reached.

- [x] **[#220](https://github.com/Osiris-Team/AutoPlug-Client/issues/220) – Skip checks on plugin files updated recently**
  Repeatedly checking every plugin on restart caused excessive API requests and timeouts even for plugins that had just been updated.
  Added `plugins-updater.skip-recently-updated-hours` in `UpdaterConfig` and `TaskPluginsUpdater.isRecentlyUpdated` to skip API checks for recently modified plugin JARs unless `force-update` or a manual `.check plugins` command is used.

- [x] **[#55](https://github.com/Osiris-Team/AutoPlug-Client/issues/55) – Server cannot be started when directory/name contains Cyrillic characters**
  Passing an absolute `-jar` path containing Cyrillic or accented characters caused Java's agent/launcher loader on Windows to fail to start the server JAR.
  Updated `Server` to set `ProcessBuilder.directory(GD.WORKING_DIR)` and relativize `-jar` paths inside the working directory, and fixed URI-to-`File` and `charAt` handling in `UtilsJar` and `UtilsString`.

- [x] **[#141](https://github.com/Osiris-Team/AutoPlug-Client/issues/141) – pocket-mine auto-Update support**
  AutoPlug's built-in server updater did not support updating PocketMine-MP (`PocketMine-MP.phar`) servers.
  Implemented `PocketMineUpdater` (fetching `PocketMine-MP.phar` from `pmmp/PocketMine-MP` GitHub releases) and registered it under `pocketmine`, `pocketmine-mp`, and `pmmp` in `UpdateBuilder` (verified live).

---

### Phase 2 – Backup, Restarter, Panel Hook & Download Logic

- [x] **[#138](https://github.com/Osiris-Team/AutoPlug-Client/issues/138) – Option to have uncompressed backups**
  Always packaging backups into a single `.zip` archive broke setups with strict per-file size limits (such as 128 MB FTP limits).
  Added `compress: true/false` in `BackupConfig` and `TaskBackup.copyUncompressedBackup` so `compress: false` copies files into `<date>-BACKUP/` folders while `max-days` and `max-saves` clean up both zips and backup directories.

- [x] **[#216](https://github.com/Osiris-Team/AutoPlug-Client/issues/216) – Parity Check before creating backups**
  Backups still ran after the cooldown expired even when no players had joined and no files had changed, causing needless downtime and disk wear.
  Added `parity-check` in `BackupConfig` and `last-backup-crc32` in `SystemConfig` so `TaskBackup.computeBackupCrc32` hashes all included (non-excluded) files and skips creating a backup when the CRC-32 checksum is unchanged.

- [x] **[#137](https://github.com/Osiris-Team/AutoPlug-Client/issues/137) – Option to skip/delay a reboot/restart when there are players on the server**
  Scheduled restarts unconditionally kicked online players instead of skipping or waiting for the server to empty.
  Added `when-players-online` (`RESTART`, `SKIP`, `DELAY`) and `delay-check-interval-seconds` to `RestarterConfig` plus `RestartPlayerGuard` in `RestartJob` and `CustomRestartJob` to check live player counts before restarting.

- [x] **[#118](https://github.com/Osiris-Team/AutoPlug-Client/issues/118) – Create hook for online console/panel to properly restart autoplug**
  Spawning a child JVM process during self-updates disconnected online panel daemons like Pterodactyl and PufferPanel from the new AutoPlug process.
  Added `self-updater.restart-mode` (`AUTO`, `LOCAL`, `PANEL`, `PANEL_EXIT_ZERO`) in `UpdaterConfig` and expanded `UtilsEnvironment.isManagedPanelEnvironment` to replace the JAR in place and hand restart control back to the panel.

- [x] **[#305](https://github.com/Osiris-Team/AutoPlug-Client/issues/305) – AutoPlug Update is not working on Ptero**
  On Pterodactyl, `TaskSelfUpdater` overwrote hardcoded `./AutoPlug-Client.jar` instead of the actual running JAR and called `System.exit(0)`, causing Wings to treat the container as stopped instead of restarting it.
  Updated `TaskSelfUpdater` to prefer `UtilsJar.getThisJar()` as the in-place replacement target and exit with code `1` in `AUTO`/`PANEL` mode (configurable via `restart-mode`) so Pterodactyl triggers an automatic restart.

- [x] **[#157](https://github.com/Osiris-Team/AutoPlug-Client/issues/157) – Add the ability to select release type from github and zip checking for releases from github**
  GitHub updates always queried `/releases/latest` (ignoring pre-releases), rejected `.zip` downloads, and had a broken ZIP unpacker in `TaskPluginDownload` that never set `isZip = true` and sorted scores without sorting the file array.
  Added `release-type` (`latest`, `pre-release`, `any`, `actions`) to `GithubSearch` and updater configs, allowed `.zip`/`.gz` updates in `TaskPluginsUpdater`/`TaskModsUpdater`, and fixed Zip-Slip-safe recursive JAR extraction and similarity selection in `TaskPluginDownload` and `TaskModDownload`.

- [x] **[#227](https://github.com/Osiris-Team/AutoPlug-Client/issues/227) – Enhance "custom-download-url" logic**
  Plugins like Geyser or Floodgate configured with only a static `custom-download-url` and no platform ID could not be checked for updates at all.
  Added `CustomDownloadUrlChecker` and wired it into `ResourceFinder`, `TaskPluginsUpdater`, and `TaskModsUpdater` so `custom-download-url`-only entries download the remote artifact, compare its SHA-256 hash against the installed JAR, and update only when changed (verified live against Geyser).

---

### Phase 3 – Commands, Version Compatibility & New Plugin Sources

- [x] **[#237](https://github.com/Osiris-Team/AutoPlug-Client/issues/237) – Add `.install plugin url`, `.ip url`, `.install mod url` and `.im url` Command**
  There was no console command to install a plugin or mod directly from a `.jar` download URL or by pasting a platform page URL.
  Implemented `InstallUrlParser` and integrated `.install plugin/mod url <url>` (`.ip url` / `.im url`) in `Commands`, rejecting non-`.jar` direct links while auto-extracting IDs from Spigot, Modrinth, Hangar, and GitHub page URLs.

- [x] **[#76](https://github.com/Osiris-Team/AutoPlug-Client/issues/76) – Better MANUAL updater**
  `MANUAL` mode only downloaded updates into `./autoplug/downloads` with no commands to immediately apply them or force-update individual components.
  Added `.mupdate` (installs downloaded plugin JARs from `./autoplug/downloads` into `./plugins`) and direct `AUTOMATIC`-override commands `.uplugins`/`.update plugins`, `.uplugin <name>`/`.update plugin <name>`, `.umods`/`.umod <name>`, `.userver`, `.ujava`, and `.uself` in `Commands`.

- [x] **[#244](https://github.com/Osiris-Team/AutoPlug-Client/issues/244) – Strict version compatibility checks for plugins**
  Plugin update checks on Spigot and Bukkit ignored the server's Minecraft version, risking incompatible plugin updates (and `TaskPluginsUpdater` had a missing assignment bug on `server_updater_version`).
  Added `VersionCompatibility`, `plugins-updater.strict-version-check`, and per-plugin `force-latest` to filter explicitly incompatible versions on Spigot (`testedVersions`), Bukkit/CurseForge (`gameVersion`), and Hangar while still allowing plugins with missing version metadata.

- [x] **[#256](https://github.com/Osiris-Team/AutoPlug-Client/issues/256) – Support for Hangar Plugin Updating From Papermc.io**
  PaperMC's official Hangar plugin platform (`hangar.papermc.io`) was not supported for installing or updating plugins.
  Added `HangarSearch` (Hangar REST API v1 for Paper/Velocity/Waterfall), `hangar-id` support in `plugins.yml`/`TaskPluginsUpdater`/`ResourceFinder`, and `.install plugin hangar <slug>` in `Commands` (verified live on ViaVersion).

- [x] **[#171](https://github.com/Osiris-Team/AutoPlug-Client/issues/171) – Plugin Curseforge support**
  BukkitDev and CurseForge share the exact same numeric Project ID, yet plugins on CurseForge could fail when the legacy `servermods` endpoint did not serve them and `.install plugin curseforge <id>` did not exist.
  Unified Bukkit/CurseForge under the existing `bukkit-id` field (no duplicate config key) by adding automatic fallback to CurseForge v1 API (`CurseForgeAPI.searchUpdatePlugin`) in `ResourceFinder.findPluginByBukkitId` and adding `.install plugin curseforge <id>` in `Commands` (verified live on Dynmap `31620`).

- [x] **[#115](https://github.com/Osiris-Team/AutoPlug-Client/issues/115) – Fetch updates for EngineHub plugins from their Maven Repo**
  Plugins distributed via Maven repositories such as EngineHub's WorldGuard/WorldEdit SNAPSHOT builds could not be auto-updated.
  Implemented a generic `MavenSearch` parsing standard `maven-metadata.xml` (both SNAPSHOT and release tracks) and wired `alternatives.maven` into `TaskPluginsUpdater` and `TaskModsUpdater` (verified live against EngineHub WorldGuard).

- [x] **[#222](https://github.com/Osiris-Team/AutoPlug-Client/issues/222) – Please add compatibility for the Slimefun Repo**
  Slimefun and its ecosystem use BlobBuilds (`blob.build`) and static GitHub Pages `builds.json` repositories, which `CustomCheckURL` previously could not parse.
  Generalized `CustomCheckURL` (instead of adding a person-specific repo config) to automatically parse BlobBuilds API responses (`buildId` + `fileDownloadUrl`) and generic static `builds.json` build maps (verified live against both `blob.build/api/builds/Slimefun4/Dev` and `thebusybiscuit.github.io/builds/.../builds.json`).

---

### Phase 4 – Advanced Tasks, Scanner, GitHub Actions, Forge, Dependencies & Datapacks

- [x] **[#258](https://github.com/Osiris-Team/AutoPlug-Client/issues/258) – Support for Dev/Branch GitHub Actions Builds (Workflow Artifacts)**
  Developers publishing dev builds only as zipped GitHub Actions workflow artifacts could not be tracked or auto-updated.
  Unified GitHub Releases and GitHub Actions under the single `alternatives.github` config block: `GithubSearch` checks Releases first and automatically cascades to `GithubActionsSearch` (or directly via `release-type: actions`) with Zip-Slip-safe ZIP-to-JAR extraction when a `github-token` is configured.

- [x] **[#199](https://github.com/Osiris-Team/AutoPlug-Client/issues/199) – Pre and Post Custom Tasks**
  Users had no way to execute custom commands or shell scripts around AutoPlug startup, Minecraft server start, or AutoPlug shutdown.
  Added `CustomTasksConfig` (`autoplug/custom-tasks.yml`) and `CustomTasksRunner` for all six lifecycle hooks (`pre/post-ap-startup`, `pre/post-server-start`, `pre/post-ap-shutdown`) in `Main`, `Server`, and `SystemChecker`, cleanly skipping missing script files.

- [x] **[#197](https://github.com/Osiris-Team/AutoPlug-Client/issues/197) – Fix git install/run issues on restricted systems (spigot server updater)**
  Running Spigot's BuildTools on restricted systems without a global `git` installation failed with `Cannot run program "git"`.
  Updated `SpigotUpdater` to detect a local portable git installation under `./autoplug/system/git/{cmd,bin,mingw64/bin}`, prepend it to BuildTools' `PATH`, and print an actionable hint if git is still missing.

- [x] **[#164](https://github.com/Osiris-Team/AutoPlug-Client/issues/164) – Performance booster**
  Unnecessary background user processes could consume CPU and RAM while the Minecraft server was running.
  Added `PerformanceBooster` (disabled by default in `GeneralConfig` under `performance-booster`) with `include-list`, `exclude-list`, and optional `kill-non-system-processes` that safely protects AutoPlug, its ancestor processes, and `root`/`SYSTEM` processes before startup in `TaskGeneral`.

- [x] **[#16](https://github.com/Osiris-Team/AutoPlug-Client/issues/16) – Plugin verification / Malicious code scanner**
  Server owners had no built-in way to scan plugin JARs for potentially malicious Java API calls like `ProcessBuilder`, `Runtime.exec`, force-OP, or dynamic code loading.
  Implemented a zero-dependency JVM classfile constant-pool scanner (`MaliciousJarScanner`) producing a 0–100% safety score with categorized findings, exposed via `.scan` (`.sc`), `.scan plugins` (`.scp`), and `.scan <folder-path>` in `Commands`.

- [x] **[#155](https://github.com/Osiris-Team/AutoPlug-Client/issues/155) – forge auto-update support**
  The server updater lacked support for Forge (as well as NeoForge and Quilt) servers.
  Merged the latest upstream `ProjectUnified/MCServerUpdater` (`f3de6e4`, adding `ForgeLikeUpdater`, `ForgeUpdater`, `NeoForgeUpdater`, `QuiltUpdater`, `ScriptLauncher`, `DashSpigotUpdater`, and `VersionUtils` fix), registered `forge-recommended`, fixed Windows case-insensitive `PATH` in `ScriptLauncher`, and updated `TaskServerUpdater` to run installer-based loaders in the server directory (verified live).

- [x] **[#245](https://github.com/Osiris-Team/AutoPlug-Client/issues/245) – Auto-install plugin/mod dependencies**
  Installing a plugin or mod via `.install plugin/mod` did not install its required dependencies, causing server startup failures until users installed them manually.
  Added `DependencyResolver` to parse mandatory dependencies from `plugin.yml`, `bungee.yml`, `velocity-plugin.json`, `fabric.mod.json`, and `mods.toml`, and updated `Commands.installPlugin` / `installMod` to auto-install missing dependencies with cycle protection.

- [x] **[#62](https://github.com/Osiris-Team/AutoPlug-Client/issues/62) – Auto Datapack updater**
  Minecraft world datapacks had no automatic update mechanism on server restart.
  Added `DatapacksConfig` (`autoplug/datapacks.yml`), `TaskDatapacksUpdater` (supporting Modrinth SHA-1 auto-identification, `custom-check-url`, and `custom-download-url`) in `BeforeServerStartupTasks`, and `.check datapacks` / `.update datapacks` / `.install datapack` commands in `Commands` (verified live on Terralith).

---

## 2. Already Fixed / Implemented Previously

- [x] **[#63](https://github.com/Osiris-Team/AutoPlug-Client/issues/63) – Custom check URLs for checking plugins from outside bukkit.org/spigotmc.org**
  Users needed a way to check for plugin updates from external JSON endpoints outside Bukkit/Spigot.
  Already implemented via `CustomCheckURL` and `custom-check-url` (further extended for `#222` to also handle BlobBuilds and static `builds.json` repos).

- [x] **[#190](https://github.com/Osiris-Team/AutoPlug-Client/issues/190) – `[WEB] Issues with file manager`**
  The stack trace reported a socket write error in `AutoPlug-Web`'s `ConFileManager`.
  Confirmed already fixed in `AutoPlug-Web` (can be closed on GitHub).

- [x] **[#148](https://github.com/Osiris-Team/AutoPlug-Client/issues/148) – `[WEB] bug related to accepting staff invitation`**
  Staff invitation acceptance previously failed in the AutoPlug-Web dashboard.
  Confirmed already fixed in `AutoPlug-Web` (can be closed on GitHub).

- [x] **[#144](https://github.com/Osiris-Team/AutoPlug-Client/issues/144) – `[WEB] Buttons not working correctly?`**
  The restart button in the AutoPlug-Web dashboard was reported as not working.
  Confirmed already fixed in `AutoPlug-Web` (can be closed on GitHub).

---

## 3. Partially Implemented (Client-Side Done)

- [ ] **[#159](https://github.com/Osiris-Team/AutoPlug-Client/issues/159) – `[Suggestion] New "Wait for Confirmation" Profile`**
  Users wanted update notifications with a one-click confirmation to apply updates per plugin before installing potentially breaking releases.
  Implemented the client-side per-plugin update commands (`.update plugin <name>` / `.uplugin <name>`), and documented the remaining web "Confirm Update" button in `AUTOPLUG_WEB_HANDOFF.md`.

- [ ] **[#198](https://github.com/Osiris-Team/AutoPlug-Client/issues/198) – Support mod/plugin packs**
  The checklist tracks full console/GUI support for managing single items and mod/plugin/datapack packs.
  Profiles/packs and GUI panels already existed and `.check plugin <name>`, `.check mod <name>`, and `.install datapack` were added, while AutoPlug-Web plugin-pack APIs are handed off in `AUTOPLUG_WEB_HANDOFF.md`.

- [ ] **[#131](https://github.com/Osiris-Team/AutoPlug-Client/issues/131) – Full color support for server process I/O (advanced terminal features)**
  Child server processes launched via piped `ProcessBuilder` lack a real PTY, preventing full native ANSI colors and causing AutoPlug's line colorizer to overwrite existing ANSI codes.
  Updated `Server.java` to preserve existing ANSI escape sequences (`\u001B[`) instead of clobbering them, while full PTY allocation remains open as it requires adding a native PTY dependency (e.g. `pty4j`) to `pom.xml`/`JPM.java`.

---

## 4. Not Planned & Web / Deferred Handoff

- [ ] **[#50](https://github.com/Osiris-Team/AutoPlug-Client/issues/50) – Add search through songodas API** *(Not Planned)*
  The issue requested a Songoda Marketplace API v2 integration for AutoPlug-Web.
  Marked as **not planned** because Songoda Marketplace has been discontinued.

- [ ] **[#90](https://github.com/Osiris-Team/AutoPlug-Client/issues/90) – Support for mcmarket.org** *(Not Planned)*
  Users requested authenticated downloads of paid/premium plugins from MC-Market (now BuiltByBit).
  Marked as **not planned** for now due to paid/private API credential and resource-ownership requirements.

- [ ] **[#38](https://github.com/Osiris-Team/AutoPlug-Client/issues/38) – Add support to website for regenerating server keys** *(AutoPlug-Web Handoff)*
  Users who accidentally leak a server key want a button on the website to regenerate it.
  Documented with full client-side auth/reconnect context in `AUTOPLUG_WEB_HANDOFF.md`.

- [ ] **[#96](https://github.com/Osiris-Team/AutoPlug-Client/issues/96) – `[WEB] Translate page`** *(AutoPlug-Web Handoff)*
  The AutoPlug web panel is currently English-only and needs Vaadin i18n translations.
  Documented as an `AutoPlug-Web` implementation task in `AUTOPLUG_WEB_HANDOFF.md`.

- [ ] **[#207](https://github.com/Osiris-Team/AutoPlug-Client/issues/207) – `@TraceEntertains` enhancements** *(AutoPlug-Web Handoff)*
  This meta-issue covers AutoPlug-Web panel modding/extensions, open third-party plugin info databases, easier Steam/non-MC game server support, self-host pricing, and Pterodactyl feature parity.
  SteamCMD game-server and Workshop support are already implemented on the client, and the remaining web/API items are broken down in `AUTOPLUG_WEB_HANDOFF.md`.

- [ ] **[#201](https://github.com/Osiris-Team/AutoPlug-Client/issues/201) – Control AutoPlug via Discord** *(Deferred)*
  The issue is an empty feature request ("Importance: 3/10") for controlling AutoPlug from Discord.
  Deferred because it lacks a specification and would require adding a Discord bot library plus a secure role/permission model.
