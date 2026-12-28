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
import io.netty.channel.socket.SocketChannel;

import java.io.File;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * One-shot connection (conType = 10) reporting detected server software, version,
 * and mod loader to AutoPlug-Web so the web panel can display accurate software badges
 * and tailor checks/tools per server.
 */
public class ConServerSoftware extends DefaultConnection {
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

        public ServerSoftwareInfo(String software, String version, String modLoader) {
            this.software = software == null ? "" : software.trim();
            this.version = version == null ? "" : version.trim();
            this.modLoader = modLoader == null ? "" : modLoader.trim();
        }

        public boolean isEmpty() {
            return software.isEmpty() && version.isEmpty() && modLoader.isEmpty();
        }
    }

    private final ServerSoftwareInfo info;

    public ConServerSoftware(ServerSoftwareInfo info) {
        super((byte) 10);
        this.info = info != null ? info : new ServerSoftwareInfo("", "", "");
        this.isReconnectAllowed = false;
    }

    /**
     * Detects and sends local server software metadata asynchronously.
     * Failures (e.g. older AutoPlug-Web that does not support conType 10 yet) are logged at debug level only.
     */
    public static void sendAsyncQuietly() {
        if (com.osiris.autoplug.client.Main.CON == null || !com.osiris.autoplug.client.Main.CON.isConnected()) {
            return;
        }
        DefaultConnection.exec.submit(() -> {
            try {
                boolean enabled;
                synchronized (DefaultConnection.CONFIG_IO_LOCK) {
                    enabled = new WebConfig().send_public_details.asBoolean();
                }
                if (!enabled) return;
                ServerSoftwareInfo detected = detectLocal();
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
            channel.writeAndFlush(out).await(10, TimeUnit.SECONDS);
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
    }

    public static ServerSoftwareInfo detectLocal() {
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

        return detect(updaterSoftware, serverUpdaterEnabled, updaterVersion, generalVersion,
                targetSoftware, startCommand, installedJarVersion, GD.WORKING_DIR);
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
