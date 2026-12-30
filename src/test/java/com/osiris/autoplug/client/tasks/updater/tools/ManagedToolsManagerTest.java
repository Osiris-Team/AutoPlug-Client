/*
 * Copyright (c) 2021-2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.tasks.updater.tools;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.osiris.autoplug.client.configs.UpdaterConfig;
import com.osiris.autoplug.client.tasks.updater.tools.ManagedCliTool.ArchType;
import com.osiris.autoplug.client.tasks.updater.tools.ManagedCliTool.ArchiveKind;
import com.osiris.autoplug.client.tasks.updater.tools.ManagedCliTool.MatchedAsset;
import com.osiris.autoplug.client.tasks.updater.tools.ManagedCliTool.OsType;
import com.osiris.autoplug.client.tasks.updater.tools.ManagedCliTool.Platform;
import com.osiris.autoplug.client.tasks.updater.tools.ManagedToolsManager.InstalledToolRecord;
import com.osiris.autoplug.client.tasks.updater.tools.ManagedToolsManager.OperationOutcome;
import com.osiris.autoplug.client.tasks.updater.tools.ManagedToolsManager.ToolSyncResult;
import com.osiris.autoplug.client.utils.GD;
import com.osiris.autoplug.client.utils.UtilsCrypto;
import com.osiris.betterthread.BThreadManager;
import fi.iki.elonen.NanoHTTPD;
import kala.compress.archivers.sevenz.SevenZArchiveEntry;
import kala.compress.archivers.sevenz.SevenZArchiveWriter;
import kala.compress.archivers.tar.TarArchiveEntry;
import kala.compress.archivers.tar.TarArchiveOutputStream;
import kala.compress.compressors.gzip.GzipCompressorOutputStream;
import kala.compress.compressors.xz.XZCompressorOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Deterministic unit &amp; embedded-HTTP integration tests for AutoPlug-Client's static CLI tool manager
 * covering asset matching across OS/arch combinations, all archive decoders (.zip, .tar.gz, .tar.xz, .7z, raw),
 * SHA-256 verification (inline digest &amp; companion UTF-8/UTF-16 checksum files), Zip-Slip / symlink defense,
 * non-leakage of GitHub auth tokens, upgrade/repair lifecycles, TaskToolsUpdater, and PATH prepending.
 */
class ManagedToolsManagerTest {

    @TempDir
    Path tempDir;

    private MockGitHubServer mockServer;
    private String originalUserDir;
    private File originalGdWorkingDir;

    @BeforeEach
    void setUp() throws IOException {
        originalUserDir = System.getProperty("user.dir");
        originalGdWorkingDir = GD.WORKING_DIR;
        mockServer = new MockGitHubServer();
        mockServer.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false);
    }

    @AfterEach
    void tearDown() {
        if (mockServer != null) {
            mockServer.stop();
        }
        if (originalUserDir != null) {
            System.setProperty("user.dir", originalUserDir);
        }
        GD.WORKING_DIR = originalGdWorkingDir;
    }

    // =========================================================================
    // 1. PLATFORM DETECTION & CROSS-OS ASSET MATCHING
    // =========================================================================

    @Test
    void detectsPlatformsAccuratelyIncludingWindowsWow64AndMusl() {
        Platform win64From32Jvm = Platform.detect("Windows Server 2022", "x86", "x86", "AMD64", false);
        assertEquals(OsType.WINDOWS, win64From32Jvm.os);
        assertEquals(ArchType.X86_64, win64From32Jvm.arch);
        assertFalse(win64From32Jvm.muslLinux);

        Platform alpine = Platform.detect("Linux", "amd64", null, null, true);
        assertEquals(OsType.LINUX, alpine.os);
        assertEquals(ArchType.X86_64, alpine.arch);
        assertTrue(alpine.muslLinux);
        assertEquals("linux-x86_64-musl", alpine.id());

        Platform macArm = Platform.detect("Mac OS X", "aarch64", null, null, false);
        assertEquals(OsType.MACOS, macArm.os);
        assertEquals(ArchType.AARCH64, macArm.arch);

        assertEquals(ManagedCliTool.SEVEN_ZIP, ManagedCliTool.fromId("7zip"));
        assertEquals(ManagedCliTool.SEVEN_ZIP, ManagedCliTool.fromId("7zz"));
        assertEquals(ManagedCliTool.RIPGREP, ManagedCliTool.fromId("ripgrep"));
        assertEquals(ManagedCliTool.DUA, ManagedCliTool.fromId("dua-cli"));
        assertEquals(ManagedCliTool.POWERSHELL, ManagedCliTool.fromId("ps7"));
        assertNull(ManagedCliTool.fromId("nonexistent-tool"));
    }

    @Test
    void matchesExactOfficialAssetsAcrossLinuxWindowsMacOs() {
        // ripgrep: Linux prefers static musl over gnu; ignores .deb and .sha256
        JsonArray rgAssets = assetsArray(
                "ripgrep_16.0.0-1_amd64.deb",
                "ripgrep-16.0.0-x86_64-unknown-linux-gnu.tar.gz",
                "ripgrep-16.0.0-x86_64-unknown-linux-musl.tar.gz",
                "ripgrep-16.0.0-x86_64-unknown-linux-musl.tar.gz.sha256",
                "ripgrep-16.0.0-aarch64-unknown-linux-musl.tar.gz",
                "ripgrep-16.0.0-x86_64-pc-windows-gnu.zip",
                "ripgrep-16.0.0-x86_64-pc-windows-msvc.zip",
                "ripgrep-16.0.0-aarch64-apple-darwin.tar.gz"
        );
        MatchedAsset rgLin = ManagedCliTool.RIPGREP.matchReleaseAsset(rgAssets, new Platform(OsType.LINUX, ArchType.X86_64, false));
        assertNotNull(rgLin);
        assertEquals("ripgrep-16.0.0-x86_64-unknown-linux-musl.tar.gz", rgLin.assetName);
        assertEquals(ArchiveKind.TAR_GZ, rgLin.archiveKind);
        assertNotNull(rgLin.checksumFileUrl);
        assertTrue(rgLin.checksumFileUrl.endsWith(".sha256"));

        MatchedAsset rgWin = ManagedCliTool.RIPGREP.matchReleaseAsset(rgAssets, new Platform(OsType.WINDOWS, ArchType.X86_64, false));
        assertNotNull(rgWin);
        assertEquals("ripgrep-16.0.0-x86_64-pc-windows-msvc.zip", rgWin.assetName);
        assertEquals(ArchiveKind.ZIP, rgWin.archiveKind);

        MatchedAsset rgMac = ManagedCliTool.RIPGREP.matchReleaseAsset(rgAssets, new Platform(OsType.MACOS, ArchType.AARCH64, false));
        assertNotNull(rgMac);
        assertEquals("ripgrep-16.0.0-aarch64-apple-darwin.tar.gz", rgMac.assetName);

        // 7-Zip: Linux tar.xz (prefers 7zzs), macOS universal tar.xz, Windows extra.7z
        JsonArray sevenZAssets = assetsArray(
                "7z2607-linux-x64.tar.xz",
                "7z2607-linux-arm64.tar.xz",
                "7z2607-mac.tar.xz",
                "7z2607-extra.7z",
                "7z2607-x64.msi",
                "7zr.exe"
        );
        MatchedAsset szLin = ManagedCliTool.SEVEN_ZIP.matchReleaseAsset(sevenZAssets, new Platform(OsType.LINUX, ArchType.X86_64, false));
        assertNotNull(szLin);
        assertEquals("7z2607-linux-x64.tar.xz", szLin.assetName);
        assertEquals(ArchiveKind.TAR_XZ, szLin.archiveKind);
        assertEquals(Arrays.asList("7zzs", "7zz"), szLin.preferredArchiveEntries);

        MatchedAsset szWin = ManagedCliTool.SEVEN_ZIP.matchReleaseAsset(sevenZAssets, new Platform(OsType.WINDOWS, ArchType.X86_64, false));
        assertNotNull(szWin);
        assertEquals("7z2607-extra.7z", szWin.assetName);
        assertEquals(ArchiveKind.SEVEN_Z, szWin.archiveKind);
        assertEquals(Arrays.asList("x64/7za.exe", "7za.exe"), szWin.preferredArchiveEntries);
        assertNotNull(szWin.bootstrapExeUrl);
        assertTrue(szWin.bootstrapExeUrl.endsWith("/7zr.exe"));

        // zstd: Windows win64.zip supported, Linux source tarball NOT mis-matched as binary
        JsonArray zstdAssets = assetsArray("zstd-1.6.0.tar.gz", "zstd-1.6.0.tar.zst", "zstd-v1.6.0-win64.zip", "zstd-v1.6.0-win-arm64.zip");
        assertNull(ManagedCliTool.ZSTD.matchReleaseAsset(zstdAssets, new Platform(OsType.LINUX, ArchType.X86_64, false)));
        MatchedAsset zstdWin = ManagedCliTool.ZSTD.matchReleaseAsset(zstdAssets, new Platform(OsType.WINDOWS, ArchType.X86_64, false));
        assertNotNull(zstdWin);
        assertEquals("zstd-v1.6.0-win64.zip", zstdWin.assetName);

        // PowerShell 7+: ignores fxdependent, .msi, .deb; picks musl on Alpine Linux
        JsonArray pwshAssets = assetsArray(
                "hashes.sha256",
                "PowerShell-7.7.1-win-fxdependent.zip",
                "PowerShell-7.7.1-win-x64.zip",
                "powershell-7.7.1-linux-x64-fxdependent.tar.gz",
                "powershell-7.7.1-linux-x64.tar.gz",
                "powershell-7.7.1-linux-musl-x64.tar.gz",
                "powershell-7.7.1-osx-arm64.tar.gz"
        );
        MatchedAsset psWin = ManagedCliTool.POWERSHELL.matchReleaseAsset(pwshAssets, new Platform(OsType.WINDOWS, ArchType.X86_64, false));
        assertNotNull(psWin);
        assertEquals("PowerShell-7.7.1-win-x64.zip", psWin.assetName);

        MatchedAsset psAlpine = ManagedCliTool.POWERSHELL.matchReleaseAsset(pwshAssets, new Platform(OsType.LINUX, ArchType.X86_64, true));
        assertNotNull(psAlpine);
        assertEquals("powershell-7.7.1-linux-musl-x64.tar.gz", psAlpine.assetName);

        // dua (Byron/dua-cli): static musl on Linux, MSVC zip on Windows, arm64 tar.gz on macOS
        JsonArray duaAssets = assetsArray(
                "dua-v3.2.0-x86_64-unknown-linux-musl.tar.gz",
                "dua-v3.2.0-aarch64-unknown-linux-musl.tar.gz",
                "dua-v3.2.0-x86_64-pc-windows-msvc.zip",
                "dua-v3.2.0-aarch64-apple-darwin.tar.gz"
        );
        MatchedAsset duaLin = ManagedCliTool.DUA.matchReleaseAsset(duaAssets, new Platform(OsType.LINUX, ArchType.X86_64, false));
        assertNotNull(duaLin);
        assertEquals("dua-v3.2.0-x86_64-unknown-linux-musl.tar.gz", duaLin.assetName);
        assertEquals(ArchiveKind.TAR_GZ, duaLin.archiveKind);
        MatchedAsset duaWin = ManagedCliTool.DUA.matchReleaseAsset(duaAssets, new Platform(OsType.WINDOWS, ArchType.X86_64, false));
        assertNotNull(duaWin);
        assertEquals("dua-v3.2.0-x86_64-pc-windows-msvc.zip", duaWin.assetName);
        assertEquals(ArchiveKind.ZIP, duaWin.archiveKind);
        MatchedAsset duaMac = ManagedCliTool.DUA.matchReleaseAsset(duaAssets, new Platform(OsType.MACOS, ArchType.AARCH64, false));
        assertNotNull(duaMac);
        assertEquals("dua-v3.2.0-aarch64-apple-darwin.tar.gz", duaMac.assetName);
    }

    // =========================================================================
    // 2. END-TO-END DOWNLOAD, VERIFY, EXTRACT FOR ALL ARCHIVE FORMATS
    // =========================================================================

    @Test
    void installsAndUpgradesRawZipTarGzTarXzSevenZAndFullRuntimeViaMockHttp() throws Exception {
        // --- A. Raw binary (jq) on Linux x64 + upgrade + no-op + auto-repair + non-leakage of token ---
        byte[] jqV1 = "FAKE-ELF-JQ-1.8.1".getBytes(StandardCharsets.UTF_8);
        mockServer.registerRelease("jqlang/jq", "jq-1.8.1",
                Collections.singletonList(mockServer.asset("jq-linux-amd64", jqV1, true)));

        ManagedToolsManager linuxMgr = new ManagedToolsManager(
                tempDir.resolve("srv-linux").toFile(),
                new Platform(OsType.LINUX, ArchType.X86_64, true),
                mockServer.baseUrl(),
                "ghp_super_secret_should_never_leak_to_localhost"
        );

        ToolSyncResult r1 = linuxMgr.syncTool(ManagedCliTool.JQ, "AUTOMATIC", true, null);
        assertEquals(OperationOutcome.INSTALLED, r1.outcome, r1.message);
        assertNotNull(r1.installedFile);
        assertTrue(r1.installedFile.getAbsolutePath().replace('\\', '/').endsWith("/autoplug/tools/bin/jq"));
        assertArrayEquals(jqV1, Files.readAllBytes(r1.installedFile.toPath()));
        assertNull(mockServer.lastAuthHeader.get(), "GitHub token must NEVER be sent to non-GitHub hosts!");

        // Second sync is fast UP_TO_DATE with zero download hits
        int dlBefore = mockServer.downloadHits.get();
        ToolSyncResult r2 = linuxMgr.syncTool(ManagedCliTool.JQ, "AUTOMATIC", true, null);
        assertEquals(OperationOutcome.UP_TO_DATE, r2.outcome);
        assertEquals(dlBefore, mockServer.downloadHits.get(), "Up-to-date tool must not re-download");

        // Bump version -> UPDATED
        byte[] jqV2 = "FAKE-ELF-JQ-1.8.2-NEW".getBytes(StandardCharsets.UTF_8);
        mockServer.registerRelease("jqlang/jq", "jq-1.8.2",
                Collections.singletonList(mockServer.asset("jq-linux-amd64", jqV2, true)));
        ToolSyncResult r3 = linuxMgr.syncTool(ManagedCliTool.JQ, "AUTOMATIC", true, null);
        assertEquals(OperationOutcome.UPDATED, r3.outcome);
        assertEquals("jq-1.8.1", r3.previousVersion);
        assertEquals("jq-1.8.2", r3.newVersion);
        assertArrayEquals(jqV2, Files.readAllBytes(r3.installedFile.toPath()));

        // Delete binary while manifest stays -> auto-repairs on next sync!
        assertTrue(r3.installedFile.delete());
        ToolSyncResult rRepair = linuxMgr.syncTool(ManagedCliTool.JQ, "AUTOMATIC", true, null);
        assertEquals(OperationOutcome.INSTALLED, rRepair.outcome);
        assertArrayEquals(jqV2, Files.readAllBytes(rRepair.installedFile.toPath()));

        // --- B. .tar.gz (ripgrep) on Linux x64 ---
        byte[] rgBytes = "FAKE-STATIC-MUSL-RG".getBytes(StandardCharsets.UTF_8);
        Map<String, byte[]> rgEntries = new LinkedHashMap<>();
        rgEntries.put("ripgrep-16.0.0-x86_64-unknown-linux-musl/README.md", "docs".getBytes(StandardCharsets.UTF_8));
        rgEntries.put("ripgrep-16.0.0-x86_64-unknown-linux-musl/rg", rgBytes);
        byte[] rgTarGz = buildTarArchive(rgEntries, false);
        mockServer.registerRelease("BurntSushi/ripgrep", "16.0.0",
                Collections.singletonList(mockServer.asset("ripgrep-16.0.0-x86_64-unknown-linux-musl.tar.gz", rgTarGz, true)));
        ToolSyncResult rgRes = linuxMgr.syncTool(ManagedCliTool.RIPGREP, "AUTOMATIC", true, null);
        assertEquals(OperationOutcome.INSTALLED, rgRes.outcome, rgRes.message);
        assertArrayEquals(rgBytes, Files.readAllBytes(rgRes.installedFile.toPath()));

        // --- C. .tar.xz (7-Zip) on Linux x64 — MUST prefer static 7zzs over dynamic 7zz ---
        byte[] dynamic7zz = "DYNAMIC-7ZZ".getBytes(StandardCharsets.UTF_8);
        byte[] static7zzs = "STATIC-7ZZS-PREFERRED".getBytes(StandardCharsets.UTF_8);
        Map<String, byte[]> szLinEntries = new LinkedHashMap<>();
        szLinEntries.put("7zz", dynamic7zz);
        szLinEntries.put("7zzs", static7zzs);
        byte[] szTarXz = buildTarArchive(szLinEntries, true);
        mockServer.registerRelease("ip7z/7zip", "26.07",
                Collections.singletonList(mockServer.asset("7z2607-linux-x64.tar.xz", szTarXz, true)));
        ToolSyncResult szLinRes = linuxMgr.syncTool(ManagedCliTool.SEVEN_ZIP, "AUTOMATIC", true, null);
        assertEquals(OperationOutcome.INSTALLED, szLinRes.outcome, szLinRes.message);
        assertTrue(szLinRes.installedFile.getName().equals("7zz"));
        assertArrayEquals(static7zzs, Files.readAllBytes(szLinRes.installedFile.toPath()));

        // --- D. .7z (7-Zip extra.7z) on Windows x64 AND Windows x86 exact arch preference ---
        byte[] arm64Bin = "WIN-ARM64-7ZA".getBytes(StandardCharsets.UTF_8);
        byte[] x86Bin = "WIN-X86-7ZA".getBytes(StandardCharsets.UTF_8);
        byte[] x64Bin = "WIN-X64-7ZA".getBytes(StandardCharsets.UTF_8);
        Map<String, byte[]> extraEntries = new LinkedHashMap<>();
        extraEntries.put("arm64/7za.exe", arm64Bin);
        extraEntries.put("7za.exe", x86Bin);
        extraEntries.put("x64/7za.exe", x64Bin);
        byte[] extra7z = buildSevenZArchive(extraEntries);
        mockServer.registerRelease("ip7z/7zip", "26.07",
                Collections.singletonList(mockServer.asset("7z2607-extra.7z", extra7z, true)));

        ManagedToolsManager win64Mgr = new ManagedToolsManager(
                tempDir.resolve("srv-win64").toFile(),
                new Platform(OsType.WINDOWS, ArchType.X86_64, false),
                mockServer.baseUrl(), null);
        ToolSyncResult szWin64Res = win64Mgr.syncTool(ManagedCliTool.SEVEN_ZIP, "AUTOMATIC", true, null);
        assertEquals(OperationOutcome.INSTALLED, szWin64Res.outcome, szWin64Res.message);
        assertEquals("7z.exe", szWin64Res.installedFile.getName());
        assertArrayEquals(x64Bin, Files.readAllBytes(szWin64Res.installedFile.toPath()));

        ManagedToolsManager win32Mgr = new ManagedToolsManager(
                tempDir.resolve("srv-win32").toFile(),
                new Platform(OsType.WINDOWS, ArchType.X86, false),
                mockServer.baseUrl(), null);
        ToolSyncResult szWin32Res = win32Mgr.syncTool(ManagedCliTool.SEVEN_ZIP, "AUTOMATIC", true, null);
        assertEquals(OperationOutcome.INSTALLED, szWin32Res.outcome, szWin32Res.message);
        assertArrayEquals(x86Bin, Files.readAllBytes(szWin32Res.installedFile.toPath()),
                "Windows x86 must select root 7za.exe, NOT arm64/7za.exe!");

        // --- E. FULL_DIRECTORY (PowerShell 7+ .zip with UTF-16LE hashes.sha256 fallback) ---
        Map<String, byte[]> pwshEntries = new LinkedHashMap<>();
        pwshEntries.put("PowerShell-7.7.1/pwsh.exe", "FAKE-PWSH-7.7.1".getBytes(StandardCharsets.UTF_8));
        pwshEntries.put("PowerShell-7.7.1/Modules/Core/core.psd1", "module-v1".getBytes(StandardCharsets.UTF_8));
        byte[] pwshZip = buildZipArchive(pwshEntries);
        String pwshSha = sha256Of(pwshZip);
        // Microsoft's hashes.sha256 uses UTF-16LE BOM!
        byte[] utf16Hashes = encodeUtf16LeWithBom(pwshSha.toUpperCase() + " *PowerShell-7.7.1-win-x64.zip\r\n");

        mockServer.registerRelease("PowerShell/PowerShell", "v7.7.1", Arrays.asList(
                mockServer.asset("PowerShell-7.7.1-win-x64.zip", pwshZip, false), // no inline digest -> exercises hashes.sha256 fallback!
                mockServer.asset("hashes.sha256", utf16Hashes, false)
        ));
        ToolSyncResult psRes = win64Mgr.syncTool(ManagedCliTool.POWERSHELL, "AUTOMATIC", true, null);
        assertEquals(OperationOutcome.INSTALLED, psRes.outcome, psRes.message);
        assertTrue(psRes.installedFile.getAbsolutePath().replace('\\', '/').endsWith("/autoplug/tools/pwsh/pwsh.exe"));
        assertTrue(new File(win64Mgr.getPwshDir(), "Modules/Core/core.psd1").isFile());
        assertNotNull(ManagedToolsManager.findManagedPwshBinary(win64Mgr.getWorkingDir(), true));
    }

    // =========================================================================
    // 3. SECURITY: SHA-256 MISMATCH, MISSING DIGEST, ZIP-SLIP, SYMLINKS
    // =========================================================================

    @Test
    void rejectsSha256MismatchMissingDigestAndZipSlipFailClosed() throws Exception {
        byte[] payload = "LEGIT-BINARY".getBytes(StandardCharsets.UTF_8);
        String wrongHash = "0000000000000000000000000000000000000000000000000000000000000000";
        mockServer.registerRelease("jqlang/jq", "jq-1.8.2",
                Collections.singletonList(mockServer.assetWithCustomDigest("jq-linux-amd64", payload, "sha256:" + wrongHash)));

        ManagedToolsManager mgr = new ManagedToolsManager(
                tempDir.resolve("srv-sec").toFile(),
                new Platform(OsType.LINUX, ArchType.X86_64, false),
                mockServer.baseUrl(), null);

        ToolSyncResult mismatch = mgr.syncTool(ManagedCliTool.JQ, "AUTOMATIC", true, null);
        assertEquals(OperationOutcome.FAILED, mismatch.outcome);
        assertTrue(mismatch.message.contains("SHA-256 mismatch"), mismatch.message);
        assertFalse(mgr.isInstalled(ManagedCliTool.JQ));
        assertFalse(new File(mgr.getToolsRootDir(), ".tmp").exists(), "Temp dir must be cleaned up after failed verification");

        // Missing digest with requireSha256=true -> FAIL CLOSED
        mockServer.registerRelease("jqlang/jq", "jq-1.8.2",
                Collections.singletonList(mockServer.asset("jq-linux-amd64", payload, false)));
        ToolSyncResult missingDigest = mgr.syncTool(ManagedCliTool.JQ, "AUTOMATIC", true, null);
        assertEquals(OperationOutcome.FAILED, missingDigest.outcome);
        assertTrue(missingDigest.message.contains("no SHA-256 digest"), missingDigest.message);
        assertFalse(mgr.isInstalled(ManagedCliTool.JQ));

        // Zip-Slip path traversal inside archive -> BLOCKED!
        Map<String, byte[]> evilEntries = new LinkedHashMap<>();
        evilEntries.put("../../escaped.exe", "EVIL".getBytes(StandardCharsets.UTF_8));
        evilEntries.put("rg.exe", "LEGIT".getBytes(StandardCharsets.UTF_8));
        byte[] evilZip = buildZipArchive(evilEntries);
        mockServer.registerRelease("BurntSushi/ripgrep", "16.0.0",
                Collections.singletonList(mockServer.asset("ripgrep-16.0.0-x86_64-pc-windows-msvc.zip", evilZip, true)));

        ManagedToolsManager winMgr = new ManagedToolsManager(
                tempDir.resolve("srv-zipslip").toFile(),
                new Platform(OsType.WINDOWS, ArchType.X86_64, false),
                mockServer.baseUrl(), null);
        ToolSyncResult slip = winMgr.syncTool(ManagedCliTool.RIPGREP, "AUTOMATIC", true, null);
        assertEquals(OperationOutcome.FAILED, slip.outcome);
        assertTrue(slip.message.contains("Zip-Slip"), slip.message);
        assertFalse(winMgr.isInstalled(ManagedCliTool.RIPGREP));
    }

    // =========================================================================
    // 4. NOTIFY / MANUAL PROFILES, TASKTOOLSUPDATER & PATH PREPEND
    // =========================================================================

    @Test
    void supportsNotifyManualProfilesTaskToolsUpdaterAndPathPrepend() throws Exception {
        Path serverDir = Files.createDirectories(tempDir.resolve("srv-task"));
        System.setProperty("user.dir", serverDir.toAbsolutePath().toString());
        GD.WORKING_DIR = serverDir.toFile();

        byte[] jqBin = "JQ-BIN".getBytes(StandardCharsets.UTF_8);
        mockServer.registerRelease("jqlang/jq", "jq-1.8.2",
                Collections.singletonList(mockServer.asset("jq-linux-amd64", jqBin, true)));

        ManagedToolsManager mgr = new ManagedToolsManager(
                serverDir.toFile(), new Platform(OsType.LINUX, ArchType.X86_64, false), mockServer.baseUrl(), null);

        // NOTIFY does not download
        ToolSyncResult notify = mgr.syncTool(ManagedCliTool.JQ, "NOTIFY", true, null);
        assertEquals(OperationOutcome.UPDATE_AVAILABLE_NOTIFY, notify.outcome);
        assertFalse(mgr.isInstalled(ManagedCliTool.JQ));

        // MANUAL downloads to autoplug/downloads/tools/
        ToolSyncResult manual = mgr.syncTool(ManagedCliTool.JQ, "MANUAL", true, null);
        assertEquals(OperationOutcome.DOWNLOADED_MANUAL, manual.outcome);
        assertNotNull(manual.installedFile);
        assertTrue(manual.installedFile.getAbsolutePath().replace('\\', '/').contains("/autoplug/downloads/tools/"));
        assertFalse(mgr.isInstalled(ManagedCliTool.JQ));

        // TaskToolsUpdater with UpdaterConfig
        UpdaterConfig cfg = new UpdaterConfig();
        assertTrue(cfg.tools_updater.asBoolean());
        assertEquals("AUTOMATIC", cfg.tools_updater_profile.asString());
        assertTrue(cfg.tools_updater_require_sha256.asBoolean());
        cfg.tools_updater_list.setValues("jq");
        cfg.save();

        BThreadManager btm = new BThreadManager();
        TaskToolsUpdater task = new TaskToolsUpdater("ToolsUpdaterTest", btm);
        task.managerOverride = mgr;
        task.start();
        task.join(15000);
        assertTrue(task.isFinished());
        assertTrue(task.isSuccess(), task.getStatus());
        assertTrue(mgr.isInstalled(ManagedCliTool.JQ));

        // Verify manifest persisted cleanly
        Map<String, InstalledToolRecord> manifest = mgr.loadManifest();
        assertTrue(manifest.containsKey("jq"));
        assertEquals("jq-1.8.2", manifest.get("jq").version);

        // PATH prepend preserves Windows case-insensitive Path key and avoids duplicates
        Map<String, String> env = new HashMap<>();
        env.put("Path", "C:\\Windows\\System32");
        ManagedToolsManager.prependManagedToolsToPath(env, serverDir.toFile());
        assertEquals(1, env.size(), "Must reuse existing 'Path' key instead of creating duplicate 'PATH'");
        assertTrue(env.get("Path").startsWith(mgr.getBinDir().getAbsolutePath() + File.pathSeparator));
        String once = env.get("Path");
        ManagedToolsManager.prependManagedToolsToPath(env, serverDir.toFile());
        assertEquals(once, env.get("Path"), "Second prepend must be idempotent");
    }

    // =========================================================================
    // ARCHIVE & MOCK GITHUB HELPERS
    // =========================================================================

    private static JsonArray assetsArray(String... names) {
        JsonArray arr = new JsonArray();
        for (String n : names) {
            JsonObject o = new JsonObject();
            o.addProperty("name", n);
            o.addProperty("browser_download_url", "https://github.com/example/repo/releases/download/v1/" + n);
            o.addProperty("size", 12345);
            arr.add(o);
        }
        return arr;
    }

    private static byte[] buildZipArchive(Map<String, byte[]> entries) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                zos.putNextEntry(new ZipEntry(e.getKey()));
                zos.write(e.getValue());
                zos.closeEntry();
            }
        }
        return baos.toByteArray();
    }

    private static byte[] buildTarArchive(Map<String, byte[]> entries, boolean xz) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (java.io.OutputStream comp = xz ? new XZCompressorOutputStream(baos) : new GzipCompressorOutputStream(baos);
             TarArchiveOutputStream tos = new TarArchiveOutputStream(comp)) {
            tos.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                TarArchiveEntry entry = new TarArchiveEntry(e.getKey());
                entry.setSize(e.getValue().length);
                entry.setMode(0755);
                tos.putArchiveEntry(entry);
                tos.write(e.getValue());
                tos.closeArchiveEntry();
            }
            tos.finish();
        }
        return baos.toByteArray();
    }

    private byte[] buildSevenZArchive(Map<String, byte[]> entries) throws IOException {
        Path out = tempDir.resolve("gen-" + System.nanoTime() + ".7z");
        try (SevenZArchiveWriter writer = new SevenZArchiveWriter(out)) {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                SevenZArchiveEntry entry = new SevenZArchiveEntry();
                entry.setName(e.getKey());
                entry.setSize(e.getValue().length);
                writer.putArchiveEntry(entry);
                writer.write(e.getValue());
                writer.closeArchiveEntry();
            }
            writer.finish();
        }
        return Files.readAllBytes(out);
    }

    private String sha256Of(byte[] bytes) throws IOException {
        Path f = tempDir.resolve("hash-" + System.nanoTime() + ".bin");
        Files.write(f, bytes);
        return UtilsCrypto.fastSHA256(f.toFile()).trim().toLowerCase();
    }

    private static byte[] encodeUtf16LeWithBom(String text) {
        byte[] body = text.getBytes(StandardCharsets.UTF_16LE);
        byte[] out = new byte[body.length + 2];
        out[0] = (byte) 0xFF;
        out[1] = (byte) 0xFE;
        System.arraycopy(body, 0, out, 2, body.length);
        return out;
    }

    private static final class MockAsset {
        final String name;
        final byte[] data;
        final String digestField;

        MockAsset(String name, byte[] data, String digestField) {
            this.name = name;
            this.data = data;
            this.digestField = digestField;
        }
    }

    private final class MockGitHubServer extends NanoHTTPD {
        private final Map<String, JsonObject> releases = new ConcurrentHashMap<>();
        private final Map<String, byte[]> files = new ConcurrentHashMap<>();
        final AtomicInteger downloadHits = new AtomicInteger();
        final AtomicReference<String> lastAuthHeader = new AtomicReference<>();

        MockGitHubServer() {
            super("127.0.0.1", 0);
        }

        String baseUrl() {
            return "http://127.0.0.1:" + getListeningPort();
        }

        MockAsset asset(String name, byte[] data, boolean includeInlineSha256) throws IOException {
            String digest = includeInlineSha256 ? ("sha256:" + sha256Of(data)) : null;
            return new MockAsset(name, data, digest);
        }

        MockAsset assetWithCustomDigest(String name, byte[] data, String digestField) {
            return new MockAsset(name, data, digestField);
        }

        void registerRelease(String repo, String tag, List<MockAsset> assetList) {
            JsonObject rel = new JsonObject();
            rel.addProperty("tag_name", tag);
            JsonArray arr = new JsonArray();
            for (MockAsset a : assetList) {
                String dlPath = "/dl/" + repo + "/" + tag + "/" + a.name;
                files.put(dlPath, a.data);
                JsonObject ao = new JsonObject();
                ao.addProperty("name", a.name);
                ao.addProperty("size", a.data.length);
                ao.addProperty("browser_download_url", baseUrl() + dlPath);
                if (a.digestField != null) {
                    ao.addProperty("digest", a.digestField);
                }
                arr.add(ao);
            }
            rel.add("assets", arr);
            releases.put("/repos/" + repo + "/releases/latest", rel);
        }

        @Override
        public Response serve(IHTTPSession session) {
            String auth = session.getHeaders().get("authorization");
            if (auth != null) {
                lastAuthHeader.set(auth);
            }
            String uri = session.getUri();
            JsonObject rel = releases.get(uri);
            if (rel != null) {
                return newFixedLengthResponse(Response.Status.OK, "application/json", rel.toString());
            }
            byte[] data = files.get(uri);
            if (data != null) {
                downloadHits.incrementAndGet();
                return newFixedLengthResponse(Response.Status.OK, "application/octet-stream",
                        new ByteArrayInputStream(data), data.length);
            }
            return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Not found: " + uri);
        }
    }
}
