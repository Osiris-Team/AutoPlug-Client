package com.osiris.autoplug.client.network.online.connections;

import com.osiris.autoplug.client.Server;
import com.osiris.autoplug.client.configs.GeneralConfig;
import com.osiris.autoplug.client.configs.UpdaterConfig;
import com.osiris.autoplug.client.configs.WebConfig;
import com.osiris.autoplug.client.network.online.DefaultConnection;
import com.osiris.autoplug.client.network.online.NettyUtils;
import com.osiris.autoplug.client.utils.GD;
import com.osiris.autoplug.client.utils.UtilsMinecraft;
import com.osiris.jlib.logger.AL;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.socket.SocketChannel;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * One-shot connection (conType = 10) reporting detected server software, version,
 * mod loader, and local device identity (PC hostname, OS name, CPU arch) to AutoPlug-Web
 * so the web panel can display accurate software badges and clear target-device labels.
 */
public class ConServerSoftware extends DefaultConnection {
    /**
     * Optional backwards-compatible extension marker appended after the 3 base UTF fields
     * ({@code software}, {@code version}, {@code modLoader}). Older AutoPlug-Web servers read
     * only the first 3 fields and close immediately; newer servers detect this marker byte and
     * also read {@code hostName}, {@code osName}, and {@code osArch}.
     */
    public static final byte MACHINE_INFO_EXTENSION_MARKER = 0x01;
    public static final int MAX_HOST_NAME_LEN = 80;
    public static final int MAX_OS_NAME_LEN = 80;
    public static final int MAX_OS_ARCH_LEN = 32;

    private static final Map<String, String> KNOWN_STEAM_APPS = new HashMap<>();

    static {
        KNOWN_STEAM_APPS.put("258550", "Rust Dedicated");
        KNOWN_STEAM_APPS.put("2394010", "Palworld");
        KNOWN_STEAM_APPS.put("896660", "Valheim");
        KNOWN_STEAM_APPS.put("730", "Counter-Strike 2");
        KNOWN_STEAM_APPS.put("740", "CS:GO");
        KNOWN_STEAM_APPS.put("1690800", "Satisfactory");
        KNOWN_STEAM_APPS.put("2278520", "Enshrouded");
        KNOWN_STEAM_APPS.put("376030", "ARK: Survival Evolved");
        KNOWN_STEAM_APPS.put("2430930", "ARK: Survival Ascended");
        KNOWN_STEAM_APPS.put("294420", "7 Days to Die");
        KNOWN_STEAM_APPS.put("380870", "Project Zomboid");
        KNOWN_STEAM_APPS.put("1829350", "V Rising");
        KNOWN_STEAM_APPS.put("232250", "Team Fortress 2");
        KNOWN_STEAM_APPS.put("4020", "Garry's Mod");
        KNOWN_STEAM_APPS.put("222860", "Left 4 Dead 2");
        KNOWN_STEAM_APPS.put("233780", "Arma 3");
        KNOWN_STEAM_APPS.put("223350", "DayZ");
        KNOWN_STEAM_APPS.put("105600", "Terraria");
    }

    public static final class ServerSoftwareInfo {
        public final String software;
        public final String version;
        public final String modLoader;
        public final String hostName;
        public final String osName;
        public final String osArch;

        public ServerSoftwareInfo(String software, String version, String modLoader) {
            this(software, version, modLoader, "", "", "");
        }

        public ServerSoftwareInfo(String software,
                                  String version,
                                  String modLoader,
                                  String hostName,
                                  String osName,
                                  String osArch) {
            this.software = software == null ? "" : software.trim();
            this.version = version == null ? "" : version.trim();
            this.modLoader = modLoader == null ? "" : modLoader.trim();
            this.hostName = sanitizeMachineField(hostName, MAX_HOST_NAME_LEN);
            this.osName = sanitizeMachineField(osName, MAX_OS_NAME_LEN);
            this.osArch = sanitizeMachineField(osArch, MAX_OS_ARCH_LEN);
        }

        public boolean hasMachineInfo() {
            return !hostName.isEmpty() || !osName.isEmpty() || !osArch.isEmpty();
        }

        public boolean isEmpty() {
            return software.isEmpty() && version.isEmpty() && modLoader.isEmpty() && !hasMachineInfo();
        }

        public ServerSoftwareInfo withMachineInfo(String hostName, String osName, String osArch) {
            return new ServerSoftwareInfo(this.software, this.version, this.modLoader, hostName, osName, osArch);
        }
    }

    public static final class MachineIdentity {
        public final String hostName;
        public final String osName;
        public final String osArch;

        public MachineIdentity(String hostName, String osName, String osArch) {
            this.hostName = sanitizeMachineField(hostName, MAX_HOST_NAME_LEN);
            this.osName = sanitizeMachineField(osName, MAX_OS_NAME_LEN);
            this.osArch = sanitizeMachineField(osArch, MAX_OS_ARCH_LEN);
        }
    }

    private final ServerSoftwareInfo info;

    public ConServerSoftware(ServerSoftwareInfo info) {
        super((byte) 10);
        this.info = info != null ? info : new ServerSoftwareInfo("", "", "");
        this.isReconnectAllowed = false;
    }

    /**
     * Detects and sends local server software & device identity metadata asynchronously.
     * Failures (e.g. older AutoPlug-Web that does not support conType 10 yet) are logged at debug level only.
     */
    public static void sendAsyncQuietly() {
        if (com.osiris.autoplug.client.Main.CON == null || !com.osiris.autoplug.client.Main.CON.isConnected()) {
            return;
        }
        DefaultConnection.exec.submit(() -> {
            try {
                boolean sendPublic;
                boolean sendPrivate;
                synchronized (DefaultConnection.CONFIG_IO_LOCK) {
                    WebConfig wc = new WebConfig();
                    sendPublic = wc.send_public_details.asBoolean();
                    sendPrivate = wc.send_private_details.asBoolean();
                }
                if (!sendPublic && !sendPrivate) return;
                ServerSoftwareInfo detected = detectLocal(sendPublic);
                if (detected.isEmpty()) return;
                new ConServerSoftware(detected).open();
            } catch (Exception e) {
                AL.debug(ConServerSoftware.class, "Skipped/failed sending server software info: " + e.getMessage());
            }
        });
    }

    @Override
    public boolean open() throws Exception {
        if (info.isEmpty()) return false;
        boolean opened = super.open();
        if (!opened || channel == null || !channel.isActive()) {
            return false;
        }
        try {
            ByteBuf out = channel.alloc().buffer();
            serializePayload(out, info);
            channel.writeAndFlush(out).addListener(ChannelFutureListener.CLOSE_ON_FAILURE).await(10, TimeUnit.SECONDS);
            return true;
        } finally {
            close();
        }
    }

    @Override
    protected void initConnectionPipeline(SocketChannel ch) {
        // One-shot outbound push; no inbound frames expected after auth byte 0.
    }

    public static void serializePayload(ByteBuf out, ServerSoftwareInfo info) {
        NettyUtils.writeUTF(out, info != null ? info.software : "");
        NettyUtils.writeUTF(out, info != null ? info.version : "");
        NettyUtils.writeUTF(out, info != null ? info.modLoader : "");
        if (info != null && info.hasMachineInfo()) {
            out.writeByte(MACHINE_INFO_EXTENSION_MARKER);
            NettyUtils.writeUTF(out, info.hostName);
            NettyUtils.writeUTF(out, info.osName);
            NettyUtils.writeUTF(out, info.osArch);
        }
    }

    public static ServerSoftwareInfo detectLocal() {
        return detectLocal(true);
    }

    public static ServerSoftwareInfo detectLocal(boolean includeSoftwareDetails) {
        MachineIdentity machine = detectLocalMachineIdentity();
        if (!includeSoftwareDetails) {
            return new ServerSoftwareInfo("", "", "", machine.hostName, machine.osName, machine.osArch);
        }
        String updaterSoftware = null;
        String updaterVersion = null;
        boolean serverUpdaterEnabled = false;
        String generalVersion = null;
        String targetSoftware = null;
        String startCommand = null;
        String installedJarVersion = null;

        synchronized (DefaultConnection.CONFIG_IO_LOCK) {
            try {
                UpdaterConfig uc = new UpdaterConfig();
                serverUpdaterEnabled = uc.server_updater.asBoolean();
                updaterSoftware = uc.server_software.asString();
                updaterVersion = uc.server_updater_version.asString();
            } catch (Exception e) {
                AL.debug(ConServerSoftware.class, "Unable to read UpdaterConfig for software detection: " + e.getMessage());
            }

            try {
                GeneralConfig gc = new GeneralConfig(false);
                generalVersion = gc.server_version.asString();
                targetSoftware = gc.autoplug_target_software.asString();
                startCommand = gc.server_start_command.asString();
            } catch (Exception e) {
                AL.debug(ConServerSoftware.class, "Unable to read GeneralConfig for software detection: " + e.getMessage());
            }
        }

        try {
            File exe = Server.getServerExecutable();
            if (exe != null && exe.exists() && exe.getName().toLowerCase(Locale.ROOT).endsWith(".jar")) {
                installedJarVersion = new UtilsMinecraft().getInstalledVersion(exe);
            }
        } catch (Exception e) {
            AL.debug(ConServerSoftware.class, "Unable to inspect server jar version: " + e.getMessage());
        }

        ServerSoftwareInfo sw = detect(updaterSoftware, serverUpdaterEnabled, updaterVersion, generalVersion,
                targetSoftware, startCommand, installedJarVersion, GD.WORKING_DIR);
        return sw.withMachineInfo(machine.hostName, machine.osName, machine.osArch);
    }

    /**
     * Detects the local machine's PC hostname, friendly OS name (including Linux distro from
     * {@code /etc/os-release} when present), and normalized CPU architecture.
     * Safe to invoke off Netty's EventLoop.
     */
    public static MachineIdentity detectLocalMachineIdentity() {
        String envComputer = safeGetenv("COMPUTERNAME");
        String envHost = safeGetenv("HOSTNAME");
        String inetHost = "";
        if (isWeakHostName(envComputer) && isWeakHostName(envHost)) {
            try {
                inetHost = InetAddress.getLocalHost().getHostName();
            } catch (Exception ignored) {
                inetHost = "";
            }
        }
        return detectMachineIdentity(
                envComputer,
                envHost,
                inetHost,
                System.getProperty("os.name"),
                System.getProperty("os.version"),
                System.getProperty("os.arch"),
                new File("/etc/hostname"),
                new File("/etc/os-release"));
    }

    public static MachineIdentity detectMachineIdentity(String envComputerName,
                                                        String envHostname,
                                                        String inetHostName,
                                                        String osNameProp,
                                                        String osVersionProp,
                                                        String osArchProp,
                                                        File etcHostnameFile,
                                                        File etcOsReleaseFile) {
        String host = pickBestHostName(envComputerName, envHostname, readFirstLineQuietly(etcHostnameFile), inetHostName);
        String os = detectFriendlyOsName(osNameProp, osVersionProp, etcOsReleaseFile);
        String arch = normalizeArch(osArchProp);
        return new MachineIdentity(host, os, arch);
    }

    private static String pickBestHostName(String... candidates) {
        String fallback = "";
        if (candidates == null) return "";
        for (String c : candidates) {
            String clean = sanitizeMachineField(c, MAX_HOST_NAME_LEN);
            if (clean.isEmpty()) continue;
            if (!isWeakHostName(clean)) {
                return clean;
            }
            if (fallback.isEmpty()) {
                fallback = clean;
            }
        }
        return fallback;
    }

    private static boolean isWeakHostName(String raw) {
        String s = trimToEmpty(raw).toLowerCase(Locale.ROOT);
        return s.isEmpty() || "localhost".equals(s) || "localhost.localdomain".equals(s)
                || "127.0.0.1".equals(s) || "::1".equals(s) || "unknown".equals(s);
    }

    private static String detectFriendlyOsName(String osNameProp, String osVersionProp, File etcOsReleaseFile) {
        String rawName = sanitizeMachineField(osNameProp, MAX_OS_NAME_LEN);
        String rawVer = sanitizeMachineField(osVersionProp, 32);
        String lower = rawName.toLowerCase(Locale.ROOT);

        if (lower.contains("linux")) {
            String pretty = readOsReleasePrettyName(etcOsReleaseFile);
            if (!pretty.isEmpty()) {
                return sanitizeMachineField(pretty, MAX_OS_NAME_LEN);
            }
            return rawName.isEmpty() ? "Linux" : rawName;
        }
        if (lower.contains("mac os x") || lower.equals("darwin")) {
            return rawVer.isEmpty() ? "macOS" : sanitizeMachineField("macOS " + rawVer, MAX_OS_NAME_LEN);
        }
        if (lower.contains("windows")) {
            return rawName;
        }
        if (!rawName.isEmpty() && !rawVer.isEmpty() && !lower.contains(rawVer.toLowerCase(Locale.ROOT))) {
            return sanitizeMachineField(rawName + " " + rawVer, MAX_OS_NAME_LEN);
        }
        return rawName;
    }

    private static String normalizeArch(String rawArch) {
        String clean = sanitizeMachineField(rawArch, MAX_OS_ARCH_LEN).toLowerCase(Locale.ROOT);
        if ("amd64".equals(clean) || "x86_64".equals(clean) || "x64".equals(clean)) return "x86_64";
        if ("aarch64".equals(clean) || "arm64".equals(clean)) return "arm64";
        if ("x86".equals(clean) || "i386".equals(clean) || "i686".equals(clean)) return "x86";
        return clean;
    }

    private static String readOsReleasePrettyName(File osReleaseFile) {
        if (osReleaseFile == null || !osReleaseFile.isFile() || !osReleaseFile.canRead()) return "";
        String fallbackName = "";
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(new FileInputStream(osReleaseFile), StandardCharsets.UTF_8))) {
            String line;
            int linesRead = 0;
            while ((line = br.readLine()) != null && linesRead++ < 64) {
                String trimmed = line.trim();
                if (trimmed.startsWith("PRETTY_NAME=")) {
                    String val = stripWrappingQuotes(trimmed.substring("PRETTY_NAME=".length()).trim());
                    if (!val.isEmpty()) return val;
                } else if (trimmed.startsWith("NAME=") && fallbackName.isEmpty()) {
                    fallbackName = stripWrappingQuotes(trimmed.substring("NAME=".length()).trim());
                }
            }
        } catch (Exception ignored) {
        }
        return fallbackName;
    }

    private static String readFirstLineQuietly(File file) {
        if (file == null || !file.isFile() || !file.canRead()) return "";
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line = br.readLine();
            return line == null ? "" : line.trim();
        } catch (Exception ignored) {
            return "";
        }
    }

    private static String stripWrappingQuotes(String s) {
        if (s == null) return "";
        if (s.length() >= 2 && ((s.startsWith("\"") && s.endsWith("\"")) || (s.startsWith("'") && s.endsWith("'")))) {
            return s.substring(1, s.length() - 1).trim();
        }
        return s;
    }

    private static String safeGetenv(String key) {
        try {
            String val = System.getenv(key);
            return val == null ? "" : val;
        } catch (Exception ignored) {
            return "";
        }
    }

    static String sanitizeMachineField(String raw, int maxLen) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || "null".equalsIgnoreCase(trimmed)) return "";
        StringBuilder sb = new StringBuilder(Math.min(trimmed.length(), maxLen));
        for (int i = 0; i < trimmed.length() && sb.length() < maxLen; i++) {
            char c = trimmed.charAt(i);
            if (!Character.isISOControl(c)) {
                sb.append(c);
            }
        }
        return sb.toString().trim();
    }

    public static ServerSoftwareInfo detect(String updaterSoftware,
                                            boolean serverUpdaterEnabled,
                                            String updaterVersion,
                                            String generalVersion,
                                            String targetSoftware,
                                            String startCommand,
                                            String installedJarVersion,
                                            File workingDir) {
        String software = "";
        String version = "";
        String modLoader = "";

        String cleanUpdaterSw = trimToEmpty(updaterSoftware);
        String cleanTarget = trimToEmpty(targetSoftware).toUpperCase(Locale.ROOT);
        String cleanStart = trimToEmpty(startCommand);
        String lowerStart = cleanStart.toLowerCase(Locale.ROOT);

        // 1. Numeric Steam AppID configured in updater.yml takes precedence
        if (cleanUpdaterSw.matches("\\d+")) {
            String known = KNOWN_STEAM_APPS.get(cleanUpdaterSw);
            software = known != null ? known : ("SteamCMD (" + cleanUpdaterSw + ")");
            if (hasSteamWorkshopMods(workingDir)) {
                modLoader = "Steam Workshop";
            }
            return new ServerSoftwareInfo(software, pickVersion(installedJarVersion, updaterVersion, generalVersion), modLoader);
        }

        // 2. Detect mod loader from working directory markers
        modLoader = detectModLoaderFromDir(workingDir);

        // 3. Detect non-Minecraft runtimes when target is OTHER / MINDUSTRY or start command clearly indicates another runtime
        boolean explicitNonMcTarget = "OTHER".equals(cleanTarget) || "MINDUSTRY_SERVER".equals(cleanTarget);
        if ("MINDUSTRY_SERVER".equals(cleanTarget) || lowerStart.contains("mindustry")) {
            software = "Mindustry";
        } else if (explicitNonMcTarget || !serverUpdaterEnabled) {
            String fromCmd = inferNonMinecraftSoftwareFromCommand(lowerStart);
            if (!fromCmd.isEmpty()) {
                software = fromCmd;
            }
        }

        // 4. Inspect Minecraft server files in working directory
        if (software.isEmpty()) {
            software = detectMinecraftSoftwareFromDir(workingDir);
        }

        // 5. Fallback to configured updater.yml software (if Minecraft target or updater enabled)
        if (software.isEmpty() && !cleanUpdaterSw.isEmpty() && (!explicitNonMcTarget || serverUpdaterEnabled)) {
            software = prettySoftwareName(cleanUpdaterSw);
        }

        // 6. Infer mod loader from software name if still empty
        if (modLoader.isEmpty()) {
            modLoader = inferModLoaderFromSoftware(software);
        }
        if (modLoader.isEmpty() && hasSteamWorkshopMods(workingDir)) {
            modLoader = "Steam Workshop";
        }

        version = pickVersion(installedJarVersion, updaterVersion, generalVersion);
        return new ServerSoftwareInfo(software, version, modLoader);
    }

    private static String pickVersion(String installedJarVersion, String updaterVersion, String generalVersion) {
        String jar = trimToEmpty(installedJarVersion);
        if (!jar.isEmpty() && !"latest".equalsIgnoreCase(jar)) return jar;
        String upd = trimToEmpty(updaterVersion);
        if (!upd.isEmpty() && !"latest".equalsIgnoreCase(upd)) return upd;
        String gen = trimToEmpty(generalVersion);
        if (!gen.isEmpty() && !"latest".equalsIgnoreCase(gen)) return gen;
        return !upd.isEmpty() ? upd : "";
    }

    private static String detectModLoaderFromDir(File dir) {
        if (dir == null || !dir.isDirectory()) return "";
        if (new File(dir, ".fabric").exists()) return "Fabric";
        if (new File(dir, ".quilt").exists()) return "Quilt";
        if (new File(dir, "libraries/net/neoforged").exists()) return "NeoForge";
        if (new File(dir, "libraries/net/minecraftforge").exists()) return "Forge";
        return "";
    }

    private static boolean hasSteamWorkshopMods(File dir) {
        if (dir == null || !dir.isDirectory()) return false;
        File modsDir = new File(dir, "mods");
        if (!modsDir.isDirectory()) return false;
        File[] children = modsDir.listFiles();
        if (children == null) return false;
        for (File child : children) {
            if (child.isDirectory() && new File(child, "meta.cpp").exists()) {
                return true;
            }
        }
        return false;
    }

    private static String detectMinecraftSoftwareFromDir(File dir) {
        if (dir == null || !dir.isDirectory()) return "";
        if (new File(dir, "purpur.yml").exists()) return "Purpur";
        if (new File(dir, "pufferfish.yml").exists()) return "Pufferfish";
        if (new File(dir, "folia.yml").exists()) return "Folia";
        if (new File(dir, "config/paper-global.yml").exists() || new File(dir, "paper.yml").exists()) return "Paper";
        if (new File(dir, "velocity.toml").exists()) return "Velocity";
        if (new File(dir, "waterfall.yml").exists()) return "Waterfall";
        if (new File(dir, ".fabric").exists()) return "Fabric";
        if (new File(dir, ".quilt").exists()) return "Quilt";
        if (new File(dir, "libraries/net/neoforged").exists()) return "NeoForge";
        if (new File(dir, "libraries/net/minecraftforge").exists()) return "Forge";
        if (new File(dir, "spigot.yml").exists()) return "Spigot";
        if (new File(dir, "bukkit.yml").exists()) return "Bukkit";
        return "";
    }

    private static String inferNonMinecraftSoftwareFromCommand(String lowerStart) {
        if (lowerStart.isEmpty()) return "";
        if (lowerStart.contains("rustdedicated")) return "Rust Dedicated";
        if (lowerStart.contains("palserver")) return "Palworld";
        if (lowerStart.contains("valheim_server")) return "Valheim";
        if (lowerStart.contains("factoryserver")) return "Satisfactory";
        if (lowerStart.contains("factorio")) return "Factorio";
        if (lowerStart.contains("srcds") || lowerStart.contains("cs2")) return "Source / CS2";
        if (lowerStart.contains("nginx")) return "Nginx";
        if (lowerStart.contains("docker")) return "Docker";
        if (lowerStart.startsWith("node ") || lowerStart.contains("npm ") || lowerStart.contains("npx ")) return "Node.js";
        if (lowerStart.contains("uvicorn") || lowerStart.contains("gunicorn") || lowerStart.startsWith("python")) return "Python";
        return "";
    }

    private static String inferModLoaderFromSoftware(String software) {
        String lower = trimToEmpty(software).toLowerCase(Locale.ROOT);
        if (lower.contains("neoforge")) return "NeoForge";
        if (lower.contains("forge")) return "Forge";
        if (lower.contains("fabric")) return "Fabric";
        if (lower.contains("quilt")) return "Quilt";
        return "";
    }

    public static String prettySoftwareName(String raw) {
        String lower = trimToEmpty(raw).toLowerCase(Locale.ROOT);
        switch (lower) {
            case "paper": return "Paper";
            case "purpur": return "Purpur";
            case "pufferfish": return "Pufferfish";
            case "folia": return "Folia";
            case "spigot": return "Spigot";
            case "bukkit":
            case "craftbukkit": return "CraftBukkit";
            case "velocity": return "Velocity";
            case "waterfall": return "Waterfall";
            case "bungeecord": return "BungeeCord";
            case "fabric": return "Fabric";
            case "quilt":
            case "quiltmc": return "Quilt";
            case "forge":
            case "minecraftforge":
            case "forge-recommended": return "Forge";
            case "neoforge":
            case "neoforged": return "NeoForge";
            case "vanilla": return "Vanilla";
            case "pocketmine":
            case "pocketmine-mp":
            case "pmmp": return "PocketMine-MP";
            case "mohist": return "Mohist";
            case "arclight": return "Arclight";
            case "sponge":
            case "spongevanilla": return "Sponge";
            default:
                if (lower.isEmpty()) return "";
                return Character.toUpperCase(lower.charAt(0)) + lower.substring(1);
        }
    }

    private static String trimToEmpty(String s) {
        return s == null ? "" : s.trim();
    }
}
