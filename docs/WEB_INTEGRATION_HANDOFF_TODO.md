# AutoPlug-Client — Web Integration Handoff & Remaining To-Do

This document lists all remaining client-side work needed to complete integration with the updated **`AutoPlug-Web`** backend, along with exact wire/REST contracts already implemented on the web side.

> **Deployment Note:** `AutoPlug-Web` is **100% backwards-compatible** with currently released `AutoPlug-Client` versions (TLS 1.2 + TLS 1.3, unchanged Netty binary protocol, unchanged `POST /api/minecraft-plugin-details` JSON). You can deploy `AutoPlug-Web` immediately while waiting for Mojang launcher approval.

---

## Already Implemented in Client Working Tree (Uncommitted — Ready to Test & Ship)

- **Single-target remote update commands (`#159`):** `.update plugin <name>` (`.uplugin`), `.update mod <name>` (`.umod`), `.update server` (`.userver`), `.update java` (`.ujava`), `.update self` (`.uself`) — already wired to AutoPlug-Web's **Confirm Update** button in `SectionUserChecks`.
- **Plugin Pack CLI installer (`#198`):** `.install plugin pack <pack-id>` (`.ip pack <id>`) via `PluginPackInstaller.java` calling `GET {OFFICIAL_WEBSITE}api/plugin-packs/{id}` — already wired to AutoPlug-Web's **Packs** tab.
- **Open / Custom Plugin DB tier (`#207`):** `updater.yml -> plugins-updater.web-database.url` + `HTTP 429` rate-limit handling + host-restricted `server.key` transmission in `TaskPluginsUpdater.java`.

---

## Remaining Client To-Do Items (Prioritized)

### P0 — External Blocker: Mojang Launcher Approval
- [ ] Wait for Mojang approval for the Microsoft/Minecraft OAuth client ID so players can sign in via the native launcher.
- [ ] Until approved, keep client releases gated on OAuth verification; all P1–P4 items below can be implemented and unit-tested locally in the meantime.

---

### P1 — Shareable Profiles Integration (Import, Share & Optional Opt-In Sync)

`AutoPlug-Web` already exposes the public JSON API and UI (`/profiles`, `/profiles/{id}`, Installer → **Profiles** tab) matching `com.osiris.autoplug.client.profiles.Profile` & `ProfileType`.

#### Web REST Contracts (Live in `RESTSharedProfilesAPI`)
- **`GET {OFFICIAL_WEBSITE}api/profiles/{id}?install=true`** (rate limit: 120 req/min/IP)
  Returns `200 OK` JSON (or `404`):
  ```json
  {
    "id": "AP-PRF-XXXXXX",
    "name": "Fabric Friends SMP",
    "description": "Lightweight client modpack for Friday sessions",
    "type": "MODS",
    "gameVersion": "1.21.4",
    "loader": "fabric",
    "loaderVersion": "0.16.10",
    "pluginPackIds": ["AP-PACK-123456"],
    "entries": [
      {
        "kind": "mod",
        "name": "Sodium",
        "modrinthId": "AANobbMI",
        "spigotId": "",
        "hangarId": "",
        "curseforgeId": "",
        "bukkitId": "",
        "githubRepo": "",
        "pinnedVersion": "0.6.5"
      }
    ],
    "runtimeConfig": {
      "maxMemoryMb": 4096,
      "windowWidth": 0,
      "windowHeight": 0,
      "serverAddress": "play.friends.gg:25565"
    },
    "syncMode": "SNAPSHOT_ONCE",
    "revision": 1,
    "authorName": "Alice",
    "downloads": 12,
    "createdAt": 1765650000000,
    "updatedAt": 1765650000000
  }
  ```
- **`GET {OFFICIAL_WEBSITE}api/profiles/{id}/revision`** — lightweight check returning `{ "id", "revision", "syncMode", "updatedAt" }`.
- **`GET {OFFICIAL_WEBSITE}api/profiles?q=...&type=...&loader=...&mcVersion=...&limit=25`** — public profile search.

#### Client Implementation Tasks
- [x] **CLI Import Command (`.profiles import <id> [--sync]`):** Implemented in `SharedProfileClientService` & `LauncherCommands` (fetches `GET /api/profiles/{id}?install=true`, creates local `Profile` with safe `runtimeConfig`, strips `javaPath`/`preLaunchCommand`/`postExitCommand`, installs entries & linked `pluginPackIds`, defaults to `SNAPSHOT_ONCE`).
- [x] **Launcher UI ("Import Shared Profile" Dialog):** Implemented **"From AutoPlug Share ID / URL…"** in `DashboardPanel.showProfileImportMenu` (`LauncherActions` / `LauncherServices`) accepting `AP-PRF-XXXXXX` or `https://autoplug.one/profiles/AP-PRF-XXXXXX` with a full confirmation preview before downloading anything and opt-in sync toggle (default OFF).
- [x] **Optional Export / Share Helper (`.profiles export <profile-id>`):** Implemented in `SharedProfileClientService.exportSafeManifestJson` & `LauncherCommands` (exports clean ID/metadata JSON, strips local paths, hooks, and secrets).
- [x] **Optional Opt-In Sync Revision Check (`.profiles sync-check <profile-id>`):** Implemented in `SharedProfileClientService.checkRevisionUpdate` & `LauncherCommands` (`SNAPSHOT_ONCE` by default; polls `GET /api/profiles/{id}/revision` on demand without silently modifying files).

---

### P2 — End-to-End Verification & UI Polish for Existing Features
- [ ] **Plugin Packs UI + E2E Test:**
  - Verify `.install plugin pack <id>` live against a running `AutoPlug-Web` instance (`GET /api/plugin-packs/{id}`).
  - Optional: Add a **"Browse / Install Plugin Pack"** dialog in the Client UI (`PackContentPanel` / `DashboardPanel`) querying `GET /api/plugin-packs?q=...`.
- [ ] **Confirm Update (`#159`) E2E Test:**
  - Verify clicking **Confirm Update** on `AutoPlug-Web` (`SectionUserChecks`) sends `.update plugin <name>` over `ConAutoPlugConsoleReceive`, updates the single plugin, and pushes fresh `ConPluginsUpdateResult` back to the web dashboard.
- [ ] **Open Plugin DB (`#207`) E2E Test:**
  - Verify a non-premium client receives `200` from `POST /api/minecraft-plugin-details` under the public rate-limited tier and cleanly handles `429` without failing the updater run.

---

### P3 — Optional Future Enhancement: Mod Usage Telemetry (`ConModsUpdateResult`)
- Currently `AutoPlug-Web` only tracks plugin usage stats (`MinecraftPlugin` / `MinecraftPluginSum`) sent by `ConPluginsUpdateResult` (auth_id `3`).
- [ ] If you want native AutoPlug-DB usage stats & verified IDs for **Mods** (analogous to Plugins in `ViewStats` & `AutoPlugDbInsightsHelper`), design a new additive secondary connection (e.g. `ConModsUpdateResult`, new `auth_id`) so older Web/Client versions remain unaffected.

---

### P4 — Release & Security Checklist (Before Client Commit / Release)
- [x] Update `RELEASE_NOTES.md` (following `.agents/rules/release-notes.md`, including the mandatory **Security & External Surface Review** section for `/api/profiles/*`, `/api/plugin-packs/*`, and `plugins-updater.web-database.url`).
- [ ] Remove any temporary untracked artifacts (`COMMIT_MESSAGE.txt`, `__pycache__/`) before committing.
- [x] Run client test suite (`SharedProfileClientServiceTest`, `PluginPackAndOpenDbTest`).
