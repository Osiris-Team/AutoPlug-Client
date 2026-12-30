/*
 * Copyright (c) 2021-2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.tasks.updater.tools;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Catalog of self-contained, officially distributed CLI binaries managed by AutoPlug-Client under
 * {@code ./autoplug/tools/bin/} (and optional portable PowerShell 7+ under {@code ./autoplug/tools/pwsh/}).
 * <p>
 * AutoPlug-Web's File Manager ({@code HostCapabilityProbe}) automatically prioritizes binaries found in
 * {@code ./autoplug/tools/bin/} over older host system tools, unlocking modern high-speed CLI operations
 * without requiring {@code root}/{@code sudo} or OS package managers (including inside Docker/Pterodactyl).
 */
public enum ManagedCliTool {

    RIPGREP(
            "rg",
            "ripgrep",
            "BurntSushi/ripgrep",
            "Ultra-fast recursive full-text search across configs and logs",
            "rg",
            "rg.exe",
            InstallMode.SINGLE_BINARY,
            true,
            new String[]{"--version"}
    ),
    FD(
            "fd",
            "fd",
            "sharkdp/fd",
            "Fast recursive file finder across deep server trees",
            "fd",
            "fd.exe",
            InstallMode.SINGLE_BINARY,
            true,
            new String[]{"--version"}
    ),
    JQ(
            "jq",
            "jq",
            "jqlang/jq",
            "JSON validator, formatter and query engine",
            "jq",
            "jq.exe",
            InstallMode.SINGLE_BINARY,
            true,
            new String[]{"--version"}
    ),
    SEVEN_ZIP(
            "7z",
            "7-Zip",
            "ip7z/7zip",
            "Multi-core .7z / .zip archive compression, inspection and extraction",
            "7zz",
            "7z.exe",
            InstallMode.SINGLE_BINARY,
            true,
            new String[]{"i"}
    ),
    ZSTD(
            "zstd",
            "Zstandard",
            "facebook/zstd",
            "Ultra-fast multi-core .zst / .tar.zst compression (official prebuilt binaries for Windows)",
            "zstd",
            "zstd.exe",
            InstallMode.SINGLE_BINARY,
            true,
            new String[]{"--version"}
    ),
    DUA(
            "dua",
            "dua (Disk Usage Analyzer)",
            "Byron/dua-cli",
            "Parallel multi-threaded Rust disk-usage analyzer (5-30x faster than du / PowerShell)",
            "dua",
            "dua.exe",
            InstallMode.SINGLE_BINARY,
            true,
            new String[]{"--version"}
    ),
    POWERSHELL(
            "pwsh",
            "PowerShell 7+",
            "PowerShell/PowerShell",
            "Portable PowerShell 7+ runtime (opt-in, ~75-115 MB; upgrades Windows S-Console from PS 5.1)",
            "pwsh",
            "pwsh.exe",
            InstallMode.FULL_DIRECTORY,
            false,
            new String[]{"--version"}
    );

    public enum InstallMode {
        /** Extracts a single static executable directly into {@code autoplug/tools/bin/}. */
        SINGLE_BINARY,
        /** Extracts the entire portable runtime directory into {@code autoplug/tools/<id>/}. */
        FULL_DIRECTORY
    }

    public enum ArchiveKind {
        RAW_BINARY,
        ZIP,
        TAR_GZ,
        TAR_XZ,
        SEVEN_Z
    }

    public enum OsType {
        LINUX,
        WINDOWS,
        MACOS
    }

    public enum ArchType {
        X86_64,
        AARCH64,
        X86,
        ARMV7
    }

    public static final class Platform {
        public final OsType os;
        public final ArchType arch;
        public final boolean muslLinux;

        public Platform(@NotNull OsType os, @NotNull ArchType arch, boolean muslLinux) {
            this.os = os;
            this.arch = arch;
            this.muslLinux = muslLinux;
        }

        public boolean isWindows() {
            return os == OsType.WINDOWS;
        }

        public boolean isLinux() {
            return os == OsType.LINUX;
        }

        public boolean isMacOs() {
            return os == OsType.MACOS;
        }

        @NotNull
        public String id() {
            return os.name().toLowerCase(Locale.ROOT) + "-" + arch.name().toLowerCase(Locale.ROOT)
                    + (muslLinux ? "-musl" : "");
        }

        @Override
        public String toString() {
            return id();
        }

        @NotNull
        public static Platform detectCurrent() {
            return detect(
                    System.getProperty("os.name", "linux"),
                    System.getProperty("os.arch", "amd64"),
                    System.getenv("PROCESSOR_ARCHITECTURE"),
                    System.getenv("PROCESSOR_ARCHITEW6432"),
                    detectMuslLinux()
            );
        }

        @NotNull
        public static Platform detect(
                @Nullable String osNameRaw,
                @Nullable String osArchRaw,
                @Nullable String winProcArch,
                @Nullable String winWow64Arch,
                boolean muslLinux) {
            String osLow = osNameRaw == null ? "linux" : osNameRaw.toLowerCase(Locale.ROOT);
            OsType os;
            if (osLow.contains("win")) {
                os = OsType.WINDOWS;
            } else if (osLow.contains("mac") || osLow.contains("darwin")) {
                os = OsType.MACOS;
            } else {
                os = OsType.LINUX;
            }

            String archLow = osArchRaw == null ? "" : osArchRaw.toLowerCase(Locale.ROOT).trim();
            ArchType arch;
            if (archLow.equals("amd64") || archLow.equals("x86_64") || archLow.equals("x64")) {
                arch = ArchType.X86_64;
            } else if (archLow.equals("aarch64") || archLow.equals("arm64")) {
                arch = ArchType.AARCH64;
            } else if (archLow.equals("x86") || archLow.equals("i386") || archLow.equals("i686")) {
                // On Windows a 32-bit JVM may run on 64-bit Windows
                if (os == OsType.WINDOWS && isWin64Env(winProcArch, winWow64Arch)) {
                    arch = isWinArm64Env(winProcArch, winWow64Arch) ? ArchType.AARCH64 : ArchType.X86_64;
                } else {
                    arch = ArchType.X86;
                }
            } else if (archLow.startsWith("arm")) {
                arch = ArchType.ARMV7;
            } else if (os == OsType.WINDOWS && isWin64Env(winProcArch, winWow64Arch)) {
                arch = isWinArm64Env(winProcArch, winWow64Arch) ? ArchType.AARCH64 : ArchType.X86_64;
            } else {
                arch = ArchType.X86_64;
            }

            return new Platform(os, arch, os == OsType.LINUX && muslLinux);
        }

        private static boolean isWin64Env(@Nullable String procArch, @Nullable String wow64) {
            return (procArch != null && procArch.contains("64"))
                    || (wow64 != null && wow64.contains("64"));
        }

        private static boolean isWinArm64Env(@Nullable String procArch, @Nullable String wow64) {
            return (procArch != null && procArch.toUpperCase(Locale.ROOT).contains("ARM64"))
                    || (wow64 != null && wow64.toUpperCase(Locale.ROOT).contains("ARM64"));
        }

        private static boolean detectMuslLinux() {
            try {
                if (new File("/etc/alpine-release").exists()) return true;
                File libDir = new File("/lib");
                File[] musl = libDir.listFiles((dir, name) -> name.startsWith("ld-musl-"));
                return musl != null && musl.length > 0;
            } catch (Exception ignored) {
                return false;
            }
        }
    }

    public static final class MatchedAsset {
        public final String assetName;
        public final String downloadUrl;
        public final ArchiveKind archiveKind;
        public final long sizeBytes;
        /** Native GitHub API asset digest ({@code sha256:...}) when provided, stripped to 64 lowercase hex chars. */
        @Nullable
        public final String inlineSha256;
        /** Optional companion checksum asset URL (e.g. {@code .sha256}, {@code sha256sum.txt}, {@code hashes.sha256}). */
        @Nullable
        public final String checksumFileUrl;
        /** Optional companion bootstrap binary URL (e.g. {@code 7zr.exe} in {@code ip7z/7zip} for BCJ2-compressed {@code .7z}). */
        @Nullable
        public final String bootstrapExeUrl;
        @Nullable
        public final String bootstrapExeSha256;
        /** Exact entry name/suffix inside archive to extract (for SINGLE_BINARY mode), null for RAW_BINARY or FULL_DIRECTORY. */
        @Nullable
        public final List<String> preferredArchiveEntries;

        public MatchedAsset(
                @NotNull String assetName,
                @NotNull String downloadUrl,
                @NotNull ArchiveKind archiveKind,
                long sizeBytes,
                @Nullable String inlineSha256,
                @Nullable String checksumFileUrl,
                @Nullable List<String> preferredArchiveEntries) {
            this(assetName, downloadUrl, archiveKind, sizeBytes, inlineSha256, checksumFileUrl, null, null, preferredArchiveEntries);
        }

        public MatchedAsset(
                @NotNull String assetName,
                @NotNull String downloadUrl,
                @NotNull ArchiveKind archiveKind,
                long sizeBytes,
                @Nullable String inlineSha256,
                @Nullable String checksumFileUrl,
                @Nullable String bootstrapExeUrl,
                @Nullable String bootstrapExeSha256,
                @Nullable List<String> preferredArchiveEntries) {
            this.assetName = assetName;
            this.downloadUrl = downloadUrl;
            this.archiveKind = archiveKind;
            this.sizeBytes = sizeBytes;
            this.inlineSha256 = inlineSha256;
            this.checksumFileUrl = checksumFileUrl;
            this.bootstrapExeUrl = bootstrapExeUrl;
            this.bootstrapExeSha256 = bootstrapExeSha256;
            this.preferredArchiveEntries = preferredArchiveEntries;
        }
    }

    public final String id;
    public final String displayName;
    public final String githubRepo;
    public final String description;
    public final String unixBinaryName;
    public final String windowsBinaryName;
    public final InstallMode installMode;
    public final boolean defaultEnabled;
    private final String[] smokeTestArgs;

    ManagedCliTool(
            @NotNull String id,
            @NotNull String displayName,
            @NotNull String githubRepo,
            @NotNull String description,
            @NotNull String unixBinaryName,
            @NotNull String windowsBinaryName,
            @NotNull InstallMode installMode,
            boolean defaultEnabled,
            @NotNull String[] smokeTestArgs) {
        this.id = id;
        this.displayName = displayName;
        this.githubRepo = githubRepo;
        this.description = description;
        this.unixBinaryName = unixBinaryName;
        this.windowsBinaryName = windowsBinaryName;
        this.installMode = installMode;
        this.defaultEnabled = defaultEnabled;
        this.smokeTestArgs = smokeTestArgs;
    }

    @NotNull
    public String binaryName(@NotNull Platform platform) {
        return platform.isWindows() ? windowsBinaryName : unixBinaryName;
    }

    @NotNull
    public String[] getSmokeTestArgs() {
        return Arrays.copyOf(smokeTestArgs, smokeTestArgs.length);
    }

    @NotNull
    public String officialReleasesUrl() {
        return "https://github.com/" + githubRepo + "/releases";
    }

    @NotNull
    public static List<String> defaultToolIds() {
        List<String> ids = new ArrayList<>();
        for (ManagedCliTool t : values()) {
            if (t.defaultEnabled) ids.add(t.id);
        }
        return Collections.unmodifiableList(ids);
    }

    @Nullable
    public static ManagedCliTool fromId(@Nullable String raw) {
        if (raw == null) return null;
        String norm = raw.trim().toLowerCase(Locale.ROOT);
        if (norm.isEmpty()) return null;
        for (ManagedCliTool tool : values()) {
            if (tool.id.equals(norm) || tool.name().toLowerCase(Locale.ROOT).equals(norm)) {
                return tool;
            }
        }
        // Friendly aliases
        if ("ripgrep".equals(norm)) return RIPGREP;
        if ("7zip".equals(norm) || "7zz".equals(norm) || "7za".equals(norm) || "p7zip".equals(norm)) return SEVEN_ZIP;
        if ("powershell".equals(norm) || "ps7".equals(norm) || "pwsh7".equals(norm)) return POWERSHELL;
        if ("fdfind".equals(norm)) return FD;
        if ("zstandard".equals(norm)) return ZSTD;
        if ("dua-cli".equals(norm)) return DUA;
        return null;
    }

    /**
     * Selects the best official GitHub release asset for {@code platform}, preferring statically linked
     * musl binaries on Linux for universal distro &amp; container compatibility (Ubuntu, Debian, Alpine, Rocky, Pterodactyl).
     */
    @Nullable
    public MatchedAsset matchReleaseAsset(@Nullable JsonArray assets, @NotNull Platform platform) {
        if (assets == null || assets.size() == 0) return null;
        switch (this) {
            case RIPGREP:
                return matchRustTargetArchive(assets, platform, "ripgrep", "rg", "rg.exe");
            case FD:
                return matchRustTargetArchive(assets, platform, "fd", "fd", "fd.exe");
            case JQ:
                return matchJqBinary(assets, platform);
            case SEVEN_ZIP:
                return matchSevenZipArchive(assets, platform);
            case ZSTD:
                return matchZstdArchive(assets, platform);
            case DUA:
                return matchRustTargetArchive(assets, platform, "dua", "dua", "dua.exe");
            case POWERSHELL:
                return matchPowerShellArchive(assets, platform);
            default:
                return null;
        }
    }

    @Nullable
    private MatchedAsset matchRustTargetArchive(
            @NotNull JsonArray assets,
            @NotNull Platform platform,
            @NotNull String prefix,
            @NotNull String unixBin,
            @NotNull String winBin) {
        List<String> targetSuffixes = new ArrayList<>();
        if (platform.isLinux()) {
            if (platform.arch == ArchType.X86_64) {
                targetSuffixes.add("x86_64-unknown-linux-musl.tar.gz");
                targetSuffixes.add("x86_64-unknown-linux-gnu.tar.gz");
            } else if (platform.arch == ArchType.AARCH64) {
                targetSuffixes.add("aarch64-unknown-linux-musl.tar.gz");
                targetSuffixes.add("aarch64-unknown-linux-gnu.tar.gz");
            } else if (platform.arch == ArchType.ARMV7) {
                targetSuffixes.add("armv7-unknown-linux-musleabihf.tar.gz");
                targetSuffixes.add("arm-unknown-linux-musleabihf.tar.gz");
                targetSuffixes.add("armv7-unknown-linux-gnueabihf.tar.gz");
                targetSuffixes.add("arm-unknown-linux-gnueabihf.tar.gz");
            } else if (platform.arch == ArchType.X86) {
                targetSuffixes.add("i686-unknown-linux-musl.tar.gz");
                targetSuffixes.add("i686-unknown-linux-gnu.tar.gz");
            }
        } else if (platform.isWindows()) {
            if (platform.arch == ArchType.X86_64) {
                targetSuffixes.add("x86_64-pc-windows-msvc.zip");
                targetSuffixes.add("x86_64-pc-windows-gnu.zip");
            } else if (platform.arch == ArchType.AARCH64) {
                targetSuffixes.add("aarch64-pc-windows-msvc.zip");
                targetSuffixes.add("aarch64-pc-windows-gnullvm.zip");
            } else if (platform.arch == ArchType.X86) {
                targetSuffixes.add("i686-pc-windows-msvc.zip");
            }
        } else if (platform.isMacOs()) {
            if (platform.arch == ArchType.AARCH64) {
                targetSuffixes.add("aarch64-apple-darwin.tar.gz");
                targetSuffixes.add("x86_64-apple-darwin.tar.gz");
            } else {
                targetSuffixes.add("x86_64-apple-darwin.tar.gz");
            }
        }

        for (String suffix : targetSuffixes) {
            JsonObject found = findAssetByPredicate(assets, name -> {
                String low = name.toLowerCase(Locale.ROOT);
                return low.startsWith(prefix + "-") && low.endsWith(suffix);
            });
            if (found != null) {
                ArchiveKind kind = suffix.endsWith(".zip") ? ArchiveKind.ZIP : ArchiveKind.TAR_GZ;
                String bin = platform.isWindows() ? winBin : unixBin;
                return toMatchedAsset(found, assets, kind, Collections.singletonList(bin));
            }
        }
        return null;
    }

    @Nullable
    private MatchedAsset matchJqBinary(@NotNull JsonArray assets, @NotNull Platform platform) {
        List<String> exactNames = new ArrayList<>();
        if (platform.isLinux()) {
            if (platform.arch == ArchType.X86_64) {
                exactNames.add("jq-linux-amd64");
                exactNames.add("jq-linux64");
            } else if (platform.arch == ArchType.AARCH64) {
                exactNames.add("jq-linux-arm64");
            } else if (platform.arch == ArchType.ARMV7) {
                exactNames.add("jq-linux-armhf");
                exactNames.add("jq-linux-armel");
            } else if (platform.arch == ArchType.X86) {
                exactNames.add("jq-linux-i386");
            }
        } else if (platform.isWindows()) {
            if (platform.arch == ArchType.X86_64) {
                exactNames.add("jq-windows-amd64.exe");
                exactNames.add("jq-win64.exe");
            } else if (platform.arch == ArchType.AARCH64) {
                exactNames.add("jq-windows-arm64.exe");
                exactNames.add("jq-windows-amd64.exe");
            } else if (platform.arch == ArchType.X86) {
                exactNames.add("jq-windows-i386.exe");
            }
        } else if (platform.isMacOs()) {
            if (platform.arch == ArchType.AARCH64) {
                exactNames.add("jq-macos-arm64");
                exactNames.add("jq-macos-amd64");
            } else {
                exactNames.add("jq-macos-amd64");
                exactNames.add("jq-osx-amd64");
            }
        }

        for (String expected : exactNames) {
            JsonObject found = findAssetByPredicate(assets, name -> name.equalsIgnoreCase(expected));
            if (found != null) {
                return toMatchedAsset(found, assets, ArchiveKind.RAW_BINARY, null);
            }
        }
        return null;
    }

    @Nullable
    private MatchedAsset matchSevenZipArchive(@NotNull JsonArray assets, @NotNull Platform platform) {
        if (platform.isWindows()) {
            // ip7z/7zip ships standalone console 7za.exe (supports .zip/.7z/.tar/.gz with zero DLLs) inside 7z*-extra.7z
            JsonObject extra = findAssetByPredicate(assets, name -> {
                String low = name.toLowerCase(Locale.ROOT);
                return low.startsWith("7z") && low.endsWith("-extra.7z");
            });
            if (extra != null) {
                List<String> entries;
                if (platform.arch == ArchType.AARCH64) {
                    entries = Arrays.asList("arm64/7za.exe", "x64/7za.exe", "7za.exe");
                } else if (platform.arch == ArchType.X86) {
                    entries = Collections.singletonList("7za.exe");
                } else {
                    entries = Arrays.asList("x64/7za.exe", "7za.exe");
                }
                // ip7z/7zip's *-extra.7z uses BCJ2 multi-stream compression, which pure-Java 7z readers do not decode;
                // capture the official companion 7zr.exe (+ its native SHA-256) from the same release as a verified bootstrapper.
                JsonObject sevenZr = findAssetByPredicate(assets, name -> name.equalsIgnoreCase("7zr.exe"));
                String bootUrl = sevenZr != null ? getString(sevenZr, "browser_download_url") : null;
                String bootSha = sevenZr != null ? parseSha256DigestField(getString(sevenZr, "digest")) : null;
                return toMatchedAsset(extra, assets, ArchiveKind.SEVEN_Z, bootUrl, bootSha, entries);
            }
            return null;
        }

        if (platform.isLinux()) {
            String archToken;
            if (platform.arch == ArchType.AARCH64) archToken = "-linux-arm64.tar.xz";
            else if (platform.arch == ArchType.ARMV7) archToken = "-linux-arm.tar.xz";
            else if (platform.arch == ArchType.X86) archToken = "-linux-x86.tar.xz";
            else archToken = "-linux-x64.tar.xz";

            JsonObject found = findAssetByPredicate(assets, name -> {
                String low = name.toLowerCase(Locale.ROOT);
                return low.startsWith("7z") && low.endsWith(archToken);
            });
            if (found != null) {
                // Prefer statically-linked 7zzs (works on both glibc and Alpine musl), fall back to 7zz
                return toMatchedAsset(found, assets, ArchiveKind.TAR_XZ, Arrays.asList("7zzs", "7zz"));
            }
            return null;
        }

        if (platform.isMacOs()) {
            // 7z*-mac.tar.xz is a universal arm64+x64 binary; 7z*-mac-x64.tar.xz is Intel-only
            List<String> suffixes = platform.arch == ArchType.AARCH64
                    ? Collections.singletonList("-mac.tar.xz")
                    : Arrays.asList("-mac.tar.xz", "-mac-x64.tar.xz");
            for (String suf : suffixes) {
                JsonObject found = findAssetByPredicate(assets, name -> {
                    String low = name.toLowerCase(Locale.ROOT);
                    return low.startsWith("7z") && low.endsWith(suf);
                });
                if (found != null) {
                    return toMatchedAsset(found, assets, ArchiveKind.TAR_XZ, Arrays.asList("7zz", "7zzs"));
                }
            }
        }
        return null;
    }

    @Nullable
    private MatchedAsset matchZstdArchive(@NotNull JsonArray assets, @NotNull Platform platform) {
        if (!platform.isWindows()) {
            // facebook/zstd official GitHub Releases currently publish prebuilt binaries for Windows only
            // (Linux/macOS assets are source tarballs).
            return null;
        }
        List<String> suffixes;
        if (platform.arch == ArchType.AARCH64) {
            suffixes = Arrays.asList("-win-arm64.zip", "-win64.zip");
        } else if (platform.arch == ArchType.X86) {
            suffixes = Collections.singletonList("-win32.zip");
        } else {
            suffixes = Collections.singletonList("-win64.zip");
        }
        for (String suf : suffixes) {
            JsonObject found = findAssetByPredicate(assets, name -> {
                String low = name.toLowerCase(Locale.ROOT);
                return low.startsWith("zstd-") && low.endsWith(suf);
            });
            if (found != null) {
                return toMatchedAsset(found, assets, ArchiveKind.ZIP, Collections.singletonList("zstd.exe"));
            }
        }
        return null;
    }

    @Nullable
    private MatchedAsset matchPowerShellArchive(@NotNull JsonArray assets, @NotNull Platform platform) {
        List<String> suffixes = new ArrayList<>();
        if (platform.isWindows()) {
            if (platform.arch == ArchType.AARCH64) {
                suffixes.add("-win-arm64.zip");
                suffixes.add("-win-x64.zip");
            } else if (platform.arch == ArchType.X86) {
                suffixes.add("-win-x86.zip");
            } else {
                suffixes.add("-win-x64.zip");
            }
        } else if (platform.isLinux()) {
            if (platform.arch == ArchType.X86_64) {
                if (platform.muslLinux) {
                    suffixes.add("-linux-musl-x64.tar.gz");
                }
                suffixes.add("-linux-x64.tar.gz");
            } else if (platform.arch == ArchType.AARCH64) {
                suffixes.add("-linux-arm64.tar.gz");
            } else if (platform.arch == ArchType.ARMV7) {
                suffixes.add("-linux-arm32.tar.gz");
            }
        } else if (platform.isMacOs()) {
            if (platform.arch == ArchType.AARCH64) {
                suffixes.add("-osx-arm64.tar.gz");
                suffixes.add("-osx-x64.tar.gz");
            } else {
                suffixes.add("-osx-x64.tar.gz");
            }
        }

        for (String suf : suffixes) {
            JsonObject found = findAssetByPredicate(assets, name -> {
                String low = name.toLowerCase(Locale.ROOT);
                return low.startsWith("powershell-")
                        && !low.contains("fxdependent")
                        && low.endsWith(suf);
            });
            if (found != null) {
                ArchiveKind kind = suf.endsWith(".zip") ? ArchiveKind.ZIP : ArchiveKind.TAR_GZ;
                return toMatchedAsset(found, assets, kind, null);
            }
        }
        return null;
    }

    private interface AssetNamePredicate {
        boolean matches(@NotNull String name);
    }

    @Nullable
    private static JsonObject findAssetByPredicate(@NotNull JsonArray assets, @NotNull AssetNamePredicate predicate) {
        for (JsonElement el : assets) {
            if (!el.isJsonObject()) continue;
            JsonObject obj = el.getAsJsonObject();
            String name = getString(obj, "name");
            String url = getString(obj, "browser_download_url");
            if (name != null && url != null && predicate.matches(name)) {
                return obj;
            }
        }
        return null;
    }

    @NotNull
    private static MatchedAsset toMatchedAsset(
            @NotNull JsonObject asset,
            @NotNull JsonArray allAssets,
            @NotNull ArchiveKind kind,
            @Nullable List<String> preferredEntries) {
        return toMatchedAsset(asset, allAssets, kind, null, null, preferredEntries);
    }

    @NotNull
    private static MatchedAsset toMatchedAsset(
            @NotNull JsonObject asset,
            @NotNull JsonArray allAssets,
            @NotNull ArchiveKind kind,
            @Nullable String bootstrapExeUrl,
            @Nullable String bootstrapExeSha256,
            @Nullable List<String> preferredEntries) {
        String name = getString(asset, "name");
        String url = getString(asset, "browser_download_url");
        long size = asset.has("size") && !asset.get("size").isJsonNull() ? asset.get("size").getAsLong() : -1L;
        String inlineSha = parseSha256DigestField(getString(asset, "digest"));
        String checksumUrl = findCompanionChecksumUrl(name, allAssets);
        return new MatchedAsset(
                name == null ? "" : name,
                url == null ? "" : url,
                kind,
                size,
                inlineSha,
                checksumUrl,
                bootstrapExeUrl,
                bootstrapExeSha256,
                preferredEntries
        );
    }

    @Nullable
    static String parseSha256DigestField(@Nullable String digestField) {
        if (digestField == null) return null;
        String trimmed = digestField.trim().toLowerCase(Locale.ROOT);
        if (trimmed.startsWith("sha256:")) {
            trimmed = trimmed.substring("sha256:".length()).trim();
        }
        if (trimmed.length() == 64 && isHex(trimmed)) {
            return trimmed;
        }
        return null;
    }

    @Nullable
    private static String findCompanionChecksumUrl(@Nullable String assetName, @NotNull JsonArray allAssets) {
        if (assetName == null || assetName.trim().isEmpty()) return null;
        String exactSidecar = (assetName + ".sha256").toLowerCase(Locale.ROOT);
        String exactSidecarSum = (assetName + ".sha256sum").toLowerCase(Locale.ROOT);
        String genericUrl = null;
        for (JsonElement el : allAssets) {
            if (!el.isJsonObject()) continue;
            JsonObject obj = el.getAsJsonObject();
            String n = getString(obj, "name");
            String u = getString(obj, "browser_download_url");
            if (n == null || u == null) continue;
            String low = n.toLowerCase(Locale.ROOT);
            if (low.equals(exactSidecar) || low.equals(exactSidecarSum)) {
                return u;
            }
            if (genericUrl == null && (low.equals("sha256sum.txt") || low.equals("sha256sums")
                    || low.equals("sha256sums.txt") || low.equals("hashes.sha256"))) {
                genericUrl = u;
            }
        }
        return genericUrl;
    }

    static boolean isHex(@NotNull String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!ok) return false;
        }
        return true;
    }

    @Nullable
    private static String getString(@NotNull JsonObject obj, @NotNull String key) {
        if (!obj.has(key) || obj.get(key).isJsonNull()) return null;
        return obj.get(key).getAsString();
    }
}
