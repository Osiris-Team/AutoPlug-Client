/*
 * Copyright (c) 2021-2024 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.console;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.URL;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Scanner;

import org.jetbrains.annotations.NotNull;

import com.osiris.autoplug.client.Main;
import com.osiris.autoplug.client.Server;
import com.osiris.autoplug.client.configs.SSHConfig;
import com.osiris.autoplug.client.configs.UpdaterConfig;
import com.osiris.autoplug.client.managers.FileManager;
import com.osiris.autoplug.client.network.online.connections.ConSendPrivateDetails;
import com.osiris.autoplug.client.network.online.connections.ConSendPublicDetails;
import com.osiris.autoplug.client.tasks.BeforeServerStartupTasks;
import com.osiris.autoplug.client.tasks.SSHManager;
import com.osiris.autoplug.client.tasks.backup.TaskBackup;
import com.osiris.autoplug.client.tasks.updater.java.TaskJavaUpdater;
import com.osiris.autoplug.client.tasks.updater.mods.InstalledModLoader;
import com.osiris.autoplug.client.tasks.updater.mods.MinecraftMod;
import com.osiris.autoplug.client.tasks.updater.mods.TaskModDownload;
import com.osiris.autoplug.client.tasks.updater.mods.TaskModsUpdater;
import com.osiris.autoplug.client.tasks.updater.plugins.MinecraftPlugin;
import com.osiris.autoplug.client.tasks.updater.plugins.ResourceFinder;
import com.osiris.autoplug.client.tasks.updater.plugins.TaskPluginDownload;
import com.osiris.autoplug.client.tasks.updater.plugins.TaskPluginsUpdater;
import com.osiris.autoplug.client.tasks.updater.search.SearchResult;
import com.osiris.autoplug.client.tasks.updater.self.TaskSelfUpdater;
import com.osiris.autoplug.client.tasks.updater.server.TaskServerUpdater;
import com.osiris.autoplug.client.tasks.updater.tools.ManagedCliTool;
import com.osiris.autoplug.client.tasks.updater.tools.ManagedToolsManager;
import com.osiris.autoplug.client.tasks.updater.tools.TaskToolsUpdater;
import com.osiris.autoplug.client.utils.GD;
import com.osiris.autoplug.client.utils.UtilsFile;
import com.osiris.autoplug.client.utils.UtilsMinecraft;
import com.osiris.autoplug.client.utils.tasks.MyBThreadManager;
import com.osiris.autoplug.client.utils.tasks.UtilsTasks;
import com.osiris.jlib.logger.AL;
import com.osiris.autoplug.client.tasks.updater.plugins.InstalledPluginLoader;

/**
 * Listens for input started with .
 * List the server with .help
 */
public final class Commands {
    
    
    public static SSHManager sshManager;


    /**
     * Returns true if the provided String is a AutoPlug command.
     *
     * @param command An AutoPlug command like .help for example.
     */
    public static boolean execute(@NotNull String command) {

        if (command != null && (command.trim().startsWith(".profiles") || command.trim().startsWith(".mc ")
                || (command.trim().startsWith(".check ") || command.trim().startsWith(".update ")) && command.contains("--profile"))) {
            try {
                com.osiris.autoplug.client.profiles.LauncherCommands launcher = new com.osiris.autoplug.client.profiles.LauncherCommands(Main.getLauncher(), AL::info);
                launcher.execute(launcher.tokenize(command));
            } catch (Exception e) { AL.warn("Launcher command failed: " + e.getMessage()); }
            return true;
        }



        String first = "";
        try {
            Objects.requireNonNull(command);
            command = command.trim();
            first = Character.toString(command.charAt(0));
        } catch (StringIndexOutOfBoundsException e) {
            AL.info("Enter .help for all available commands!");
            return false;
        } catch (Exception e) {
            AL.warn("Failed to read command '" + command + "'! Enter .help for all available commands!", e);
            return false;
        }

        if (first.equals(".")) {
            try {
                if (command.equals(".help") || command.equals(".h")) {
                    AL.info("");
                    AL.info(".help | Prints out this (Shortcut: .h)");
                    AL.info(".profiles list/create/clone/delete/template/add | Manage isolated client/server collections");
                    AL.info(".check|.update mods|plugins --profile <id> | Review/apply profile updates; migration requires confirmation");
                    AL.info(".mc launch <profile> [--server host:port] | .mc servers list/import/add | .mc worlds list/create/launch/share/stop");
                    AL.info(".ping | Responds with 'Pong!' as a way to test if AutoPlug is running.");
                    AL.info(".run tasks | Runs the 'before server startup tasks' without starting the server (.rt)");
                    AL.info(".con info | Shows details about AutoPlugs network connections (.ci)");
                    AL.info(".con reload | Closes and reconnects all connections (.cr)");
                    AL.info(".backup | Ignores cool-down and does an backup (.b)");
                    AL.info(".env info | Shows environment details (.ei)");
                    AL.info(".find java | Finds all Java installations and lists current Javas binaries (.fj)");
                    AL.info("");
                    AL.info("Server related commands:");
                    AL.info(".start | Starts the server (.s)");
                    AL.info(".restart | Restarts the server (.r)");
                    AL.info(".stop | Stops and saves the server (.st)");
                    AL.info(".stop both | Stops, saves your server and closes AutoPlug safely (.stb)");
                    AL.info(".kill | Kills the server without saving (.k)");
                    AL.info(".kill both | Kills the server without saving and closes AutoPlug (.kb)");
                    AL.info(".server info | Shows details about this server (.si)");
                    AL.info("");
                    AL.info("Direct install commands:");
                    AL.info(".install plugin <name> | Installs a new plugin by its name over spigot (.ip)");
                    AL.info(".install plugin spigot|bukkit|modrinth|hangar|curseforge <id> | Installs a new plugin via id (.ip)");
                    AL.info(".install plugin github <author>/<name> (optional <asset-name>) | Installs a new plugin via github (.ip)");
                    AL.info(".install plugin url <url> | Installs a plugin from a direct .jar URL or platform page (.ip url)");
                    AL.info(".install plugin pack <pack-id> | Installs all plugins from an AutoPlug-Web Plugin Pack (.ip pack <id>)");
                    AL.info(".install mod <name> | Installs a new mod by its name (.im)");
                    AL.info(".install mod modrinth|curseforge <id> | Installs a new mod via id (.im)");
                    AL.info(".install mod github <author>/<name> (optional <asset-name>) | Installs a new mod via github (.im)");
                    AL.info(".install mod url <url> | Installs a mod from a direct .jar URL or platform page (.im url)");
                    AL.info(".install datapack modrinth <id> | url <url> | Installs a datapack into world datapacks (.id)");
                    AL.info(".install tool <rg|fd|jq|7z|zstd|dua|pwsh> | Installs a static CLI binary into ./autoplug/tools/bin/");
                    AL.info("");
                    AL.info("Update checking commands: (note that all the checks below");
                    AL.info("ignore the cool-down and behave according to the selected profile)");
                    AL.info(".check | Checks for AutoPlug updates (.c)");
                    AL.info(".check java | Checks for Java updates (.cj)");
                    AL.info(".check tools | Checks for managed static CLI tool updates (.ct)");
                    AL.info(".check server | Checks for server updates (.cs)");
                    AL.info(".check plugins | Checks for plugins updates (.cp)");
                    AL.info(".check plugin <name> | Checks for updates for a specific plugin");
                    AL.info(".check mods | Checks for mods updates (.cm)");
                    AL.info(".check mod <name> | Checks for updates for a specific mod");
                    AL.info(".check datapacks | Checks for datapacks updates (.cd)");
                    AL.info("");
                    AL.info("Direct update commands (download and install immediately):");
                    AL.info(".update self (.uself) | .update java (.ujava) | .update tools (.utools) | .update server (.userver)");
                    AL.info(".tools [status|verify] | Inspect managed static CLI binaries under ./autoplug/tools/bin/");
                    AL.info(".update plugins (.uplugins) | .update plugin <name> (.uplugin <name>)");
                    AL.info(".update mods (.umods) | .update mod <name> (.umod <name>) | .update datapacks (.udatapacks)");
                    AL.info(".mupdate | Installs downloaded plugin jars from ./autoplug/downloads into ./plugins");
                    AL.info("");
                    AL.info("Security & Pro-Admin Safety commands (./autoplug/safety.yml):");
                    AL.info(".scan (.sc) | Scans the current working directory for potentially malicious jar files");
                    AL.info(".scan plugins (.scp) | Scans the ./plugins folder for potentially malicious jar files");
                    AL.info(".scan <folder-path> (.sc <folder-path>) | Scans the provided folder for malicious jar files");
                    AL.info(".safety status | fim check | fim baseline | dump | Inspect safety modules, FIM & thread dumps");
                    AL.info(".rollback list | latest | <snapshot-id> | List or restore pre-update delta snapshots");
                    AL.info(".lockfile generate | verify | show | Manage reproducible autoplug-lock.json");
                    AL.info(".staging test | Run an on-demand ephemeral staging boot verification");
                    AL.info(".config status | diff [commit] | history [n] | commit [msg] | restore <commit> [file] | Embedded Git config history");
                    AL.info(".backup decrypt <file.apenc> [output.zip] | Decrypt an AES-256-GCM encrypted backup");
                    AL.info("");
                    AL.info(".ssh stop | Stops the SSH-Server");
                    AL.info(".ssh start | Starts the SSH-Server");
                    AL.info(".ssh restart | Restarts the SSH-Server");
                    AL.info(".mcp stop | Stops the MCP-Server");
                    AL.info(".mcp start [--mutating] | Starts the MCP-Server (uses ./autoplug/mcp.yml)");
                    AL.info(".mcp restart [--mutating] | Restarts the MCP-Server");
                    AL.info(".mcp status|pause|resume|audit | Inspect & pause/resume the AI MCP bridge");

                    AL.info("");
                    return true;
                } else if (command.equals(".mcp") || command.startsWith(".mcp ")) {
                    com.osiris.autoplug.client.mcp.AutoPlugClientMcpBridge bridge =
                            com.osiris.autoplug.client.mcp.AutoPlugClientMcpBridge.getShared();
                    String arg = command.equals(".mcp") ? "status" : command.substring(5).trim().toLowerCase();
                    if (arg.equals("status")) {
                        AL.info("MCP server running=" + com.osiris.autoplug.client.tasks.MCPManager.isRunning()
                                + " | endpoint=" + com.osiris.autoplug.client.tasks.MCPManager.getEndpointSummary()
                                + " | " + bridge.getStatus());
                    } else if (arg.equals("pause")) {
                        bridge.setPaused(true);
                        AL.info("MCP bridge PAUSED: AI agent commands are halted.");
                    } else if (arg.equals("resume")) {
                        bridge.setPaused(false);
                        AL.info("MCP bridge RESUMED: AI agent commands are re-enabled.");
                    } else if (arg.equals("audit")) {
                        java.util.List<com.osiris.autoplug.client.mcp.AutoPlugClientMcpBridge.AuditEvent> events =
                                bridge.getRecentAuditEvents();
                        if (events.isEmpty()) {
                            AL.info("MCP audit log is empty.");
                        } else {
                            int limit = Math.min(10, events.size());
                            for (int i = 0; i < limit; i++) {
                                AL.info("  " + events.get(i).toString());
                            }
                        }
                    } else if (arg.equals("start") || arg.equals("start --mutating")) {
                        Boolean mutOverride = arg.endsWith("--mutating") ? Boolean.TRUE : null;
                        com.osiris.autoplug.client.tasks.MCPManager.start(true, mutOverride);
                    } else if (arg.equals("stop")) {
                        com.osiris.autoplug.client.tasks.MCPManager.stop(true);
                    } else if (arg.equals("restart") || arg.equals("restart --mutating")) {
                        Boolean mutOverride = arg.endsWith("--mutating") ? Boolean.TRUE : null;
                        com.osiris.autoplug.client.tasks.MCPManager.stop(true);
                        com.osiris.autoplug.client.tasks.MCPManager.start(true, mutOverride);
                    } else {
                        AL.info("Usage: .mcp start [--mutating] | stop | restart [--mutating] | status | pause | resume | audit");
                    }
                    return true;
                } else if (command.equals(".start") || command.equals(".s")) {
                    Server.start();
                    return true;
                } else if (command.equals(".restart") || command.equals(".r")) {
                    Server.restart();
                    return true;
                } else if (command.equals(".stop") || command.equals(".st")) {
                    Server.stop();
                    return true;
                } else if (command.equals(".stop both") || command.equals(".stb")) {
                    // All the stuff that needs to be done before shutdown is done by the ShutdownHook.
                    // See SystemChecker.addShutdownHook() for details.
                    System.exit(0);
                    return true;
                } else if (command.equals(".kill") || command.equals(".k")) {
                    Server.kill();
                    return true;
                } else if (command.equals(".kill both") || command.equals(".kb")) {
                    Server.kill();
                    AL.info("Killing AutoPlug-Client and Server! Ahhhh!");
                    AL.info("Achievement unlocked: Double kill!");
                    Thread.sleep(3000);
                    System.exit(0);
                    return true;
                } else if (command.equals(".run tasks") || command.equals(".rt")) {
                    new BeforeServerStartupTasks();
                    return true;
                } else if (command.equals(".con info") || command.equals(".ci")) {
                    String conflictInfo = Main.CON.isDuplicateClientSuspected()
                            ? " DUPLICATE_CLIENT_SUSPECTED(streak=" + Main.CON.getConsecutiveShortLivedDisconnects()
                                + ", rDelay=" + Main.CON.currentReconnectDelay + "ms)"
                            : (Main.CON.getConsecutiveShortLivedDisconnects() > 0
                                ? " rapidDrops=" + Main.CON.getConsecutiveShortLivedDisconnects() : "");
                    com.osiris.autoplug.client.SingleInstanceLock activeLock = com.osiris.autoplug.client.SingleInstanceLock.getCurrent();
                    String lockInfo = activeLock != null && activeLock.isHeld()
                            ? " instanceLock=PID:" + activeLock.getPid()
                            : "";
                    String maskInfo = Main.CON.lastServerMissingMask >= 0
                            ? " serverMissingMask=0x" + Integer.toHexString(Main.CON.lastServerMissingMask)
                            : "";
                    AL.info("Main connection: connected=" + Main.CON.isConnected() + " user/staff active=" + Main.CON.isUserActive.get() + maskInfo + conflictInfo + lockInfo);
                    AL.info(Main.CON.toString());
                    AL.info(Main.CON.CON_PUBLIC_DETAILS.toString());
                    AL.info(Main.CON.CON_PRIVATE_DETAILS.toString());
                    AL.info(Main.CON.CON_CONSOLE_SEND.toString());
                    AL.info(Main.CON.CON_CONSOLE_RECEIVE.toString());
                    AL.info(Main.CON.CON_SYSTEM_CONSOLE_SEND.toString());
                    AL.info(Main.CON.CON_SYSTEM_CONSOLE_RECEIVE.toString());
                    AL.info(Main.CON.CON_FILE_MANAGER.toString());
                    return true;
                } else if (command.equals(".con reload") || command.equals(".cr")) {
                    if(Main.CON.reconnectThread != null){
                        try{
                            Main.CON.reconnectThread.interrupt();
                        } catch (Exception e) {}
                        AL.debug(Commands.class, "Stopped reconnect thread.");
                    }
                    Main.CON.resetDisabledFlags();
                    Main.CON.close();
                    AL.info("Closed connections, reconnecting in 10 seconds...");
                    Thread.sleep(10000);
                    Main.CON.open();
                    return true;
                } else if (command.equals(".server info") || command.equals(".si")) {
                    AL.info("AutoPlug-Version: " + GD.VERSION);
                    ConSendPublicDetails conPublic = Main.CON.CON_PUBLIC_DETAILS;
                    ConSendPrivateDetails conPrivate = Main.CON.CON_PRIVATE_DETAILS;
                    AL.info("Running: " + Server.isRunning());
                    String ip;
                    try (BufferedReader in = new BufferedReader(new InputStreamReader(new URL("http://checkip.amazonaws.com").openStream()))) {
                        ip = in.readLine();
                    } catch (Exception e) {
                        ip = "- (failed to reach http://checkip.amazonaws.com)";
                    }
                    AL.info("Public-IP: " + ip);
                    AL.info("Device-/Local-IP: " + InetAddress.getLocalHost().getHostAddress());
                    if (!conPublic.isConnected()) {
                        AL.info(conPublic.getClass().getSimpleName() + " is not active, thus more information cannot be retrieved!");
                    } else {
                        AL.info("Details from " + conPublic.getClass().getSimpleName() + ":");
                        AL.info("Host: " + conPublic.host + ":" + conPublic.port);
                        AL.info("Running: " + conPublic.isRunning);
                        AL.info("Version: " + conPublic.version);
                        AL.info("Players: " + conPublic.currentPlayers);
                        if (conPublic.mineStat != null) {
                            AL.info("Ping result: " + conPublic.mineStat.pingResult.name());
                        } else
                            AL.info("Ping result: -");
                        AL.info("Details from " + conPrivate.getClass().getSimpleName() + ":");
                        AL.info("CPU usage: " + conPrivate.cpuUsage + "%");
                        AL.info("CPU current: " + conPrivate.cpuSpeed + " GHz");
                        AL.info("CPU max: " + conPrivate.cpuMaxSpeed + " GHz");
                        AL.info("MEM free: " + conPrivate.memAvailable + " Gb");
                        AL.info("MEM used: " + conPrivate.memUsed + " Gb");
                        AL.info("MEM total: " + conPrivate.memTotal + " Gb");
                    }
                    return true;
                } else if (command.equals(".env info") || command.equals(".ei")) {

                    AL.info("###################################################");
                    AL.info("ALL PROPERTIES:");
                    AL.info("###################################################");
                    Properties props = System.getProperties();
                    props.forEach((key, val) -> {
                        AL.info(key + ": " + val);
                    });

                    AL.info("###################################################");
                    AL.info("ALL ENVIRONMENT VARIABLES:");
                    AL.info("###################################################");
                    // Get all environment variables
                    Map<String, String> env = System.getenv();
                    // Loop through and print each environment variable
                    for (Map.Entry<String, String> entry : env.entrySet()) {
                        String key = entry.getKey();
                        String value = entry.getValue();
                        AL.info(key + ": " + value);
                    }

                    return true;
                } else if (command.equals(".find java") || command.equals(".fj")) {
                    Path directoryPath = new File(System.getProperty("java.home")).toPath();

                    AL.info("###################################################");
                    AL.info("ALL BINARY FILES IN " + directoryPath + ": ");
                    AL.info("###################################################");
                    try {
                        Files.walkFileTree(directoryPath, new SimpleFileVisitor<Path>() {
                            @Override
                            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                                // Check if the file name contains "java"
                                if (file.toFile().isFile() && (!file.getFileName().toString().contains(".") || file.getFileName().toString().contains(".exe"))) {
                                    AL.info(file.toString());
                                }
                                return FileVisitResult.CONTINUE;
                            }
                        });
                    } catch (IOException e) {
                        AL.warn(e);
                    }

                    AL.info("###################################################");
                    AL.info("JAVA INSTALLATIONS: ");
                    AL.info("###################################################");
                    List<String> javaInstallations = findJavaInstallations();

                    if (javaInstallations.isEmpty()) {
                        AL.info("No Java installations found.");
                    } else {
                        AL.info("Possible Java installations found:");
                        for (String installation : javaInstallations) {
                            AL.info(installation);
                        }
                    }
                    return true;
                } else if (command.equals(".check") || command.equals(".c")) {
                    MyBThreadManager myManager = new UtilsTasks().createManagerAndPrinter();
                    new TaskSelfUpdater("SelfUpdater", myManager.manager).start();
                    new UtilsTasks().printResultsWhenDone(myManager.manager);
                    return true;
                } else if (command.equals(".update self") || command.equals(".uself")) {
                    MyBThreadManager myManager = new UtilsTasks().createManagerAndPrinter();
                    TaskSelfUpdater task = new TaskSelfUpdater("SelfUpdater", myManager.manager);
                    task.profileOverride = "AUTOMATIC";
                    task.start();
                    new UtilsTasks().printResultsWhenDone(myManager.manager);
                    return true;
                } else if (command.equals(".check java") || command.equals(".cj")) {
                    MyBThreadManager myManager = new UtilsTasks().createManagerAndPrinter();
                    new TaskJavaUpdater("JavaUpdater", myManager.manager).start();
                    new UtilsTasks().printResultsWhenDone(myManager.manager);
                    return true;
                } else if (command.equals(".update java") || command.equals(".ujava")) {
                    MyBThreadManager myManager = new UtilsTasks().createManagerAndPrinter();
                    TaskJavaUpdater task = new TaskJavaUpdater("JavaUpdater", myManager.manager);
                    task.profileOverride = "AUTOMATIC";
                    task.start();
                    new UtilsTasks().printResultsWhenDone(myManager.manager);
                    return true;
                } else if (command.equals(".check tools") || command.equals(".ct")) {
                    MyBThreadManager myManager = new UtilsTasks().createManagerAndPrinter();
                    new TaskToolsUpdater("ToolsUpdater", myManager.manager).start();
                    new UtilsTasks().printResultsWhenDone(myManager.manager);
                    return true;
                } else if (command.equals(".update tools") || command.equals(".utools")) {
                    MyBThreadManager myManager = new UtilsTasks().createManagerAndPrinter();
                    TaskToolsUpdater task = new TaskToolsUpdater("ToolsUpdater", myManager.manager);
                    task.profileOverride = "AUTOMATIC";
                    task.start();
                    new UtilsTasks().printResultsWhenDone(myManager.manager);
                    return true;
                } else if (command.startsWith(".update tool ") || command.startsWith(".utool ")
                        || command.startsWith(".install tool ")) {
                    String toolId;
                    if (command.startsWith(".update tool ")) toolId = command.substring(".update tool ".length()).trim();
                    else if (command.startsWith(".utool ")) toolId = command.substring(".utool ".length()).trim();
                    else toolId = command.substring(".install tool ".length()).trim();
                    MyBThreadManager myManager = new UtilsTasks().createManagerAndPrinter();
                    TaskToolsUpdater task = new TaskToolsUpdater("ToolsUpdater", myManager.manager);
                    task.profileOverride = "AUTOMATIC";
                    task.targetToolId = toolId;
                    task.start();
                    new UtilsTasks().printResultsWhenDone(myManager.manager);
                    return true;
                } else if (command.equals(".tools") || command.startsWith(".tools ")) {
                    handleToolsCommand(command);
                    return true;
                } else if (command.equals(".check server") || command.equals(".cs")) {
                    MyBThreadManager myManager = new UtilsTasks().createManagerAndPrinter();
                    new TaskServerUpdater("ServerUpdater", myManager.manager).start();
                    new UtilsTasks().printResultsWhenDone(myManager.manager);
                    return true;
                } else if (command.equals(".update server") || command.equals(".userver")) {
                    MyBThreadManager myManager = new UtilsTasks().createManagerAndPrinter();
                    TaskServerUpdater task = new TaskServerUpdater("ServerUpdater", myManager.manager);
                    task.profileOverride = "AUTOMATIC";
                    task.start();
                    new UtilsTasks().printResultsWhenDone(myManager.manager);
                    return true;
                } else if (command.equals(".check plugins") || command.equals(".cp")) {
                    MyBThreadManager myManager = new UtilsTasks().createManagerAndPrinter();
                    TaskPluginsUpdater task = new TaskPluginsUpdater("PluginsUpdater", myManager.manager);
                    task.ignoreRecentUpdateSkip = true;
                    task.start();
                    new UtilsTasks().printResultsWhenDone(myManager.manager);
                    return true;
                } else if (command.startsWith(".check plugin ")) {
                    String plName = command.substring(".check plugin ".length()).trim();
                    MyBThreadManager myManager = new UtilsTasks().createManagerAndPrinter();
                    TaskPluginsUpdater task = new TaskPluginsUpdater("PluginsUpdater", myManager.manager);
                    task.targetPluginName = plName;
                    task.ignoreRecentUpdateSkip = true;
                    task.start();
                    new UtilsTasks().printResultsWhenDone(myManager.manager);
                    return true;
                } else if (command.equals(".update plugins") || command.equals(".uplugins")) {
                    MyBThreadManager myManager = new UtilsTasks().createManagerAndPrinter();
                    TaskPluginsUpdater task = new TaskPluginsUpdater("PluginsUpdater", myManager.manager);
                    task.profileOverride = "AUTOMATIC";
                    task.ignoreRecentUpdateSkip = true;
                    task.start();
                    new UtilsTasks().printResultsWhenDone(myManager.manager);
                    return true;
                } else if (command.startsWith(".update plugin ") || command.startsWith(".uplugin ")) {
                    String plName = command.startsWith(".update plugin ")
                            ? command.substring(".update plugin ".length()).trim()
                            : command.substring(".uplugin ".length()).trim();
                    MyBThreadManager myManager = new UtilsTasks().createManagerAndPrinter();
                    TaskPluginsUpdater task = new TaskPluginsUpdater("PluginsUpdater", myManager.manager);
                    task.profileOverride = "AUTOMATIC";
                    task.targetPluginName = plName;
                    task.ignoreRecentUpdateSkip = true;
                    task.start();
                    new UtilsTasks().printResultsWhenDone(myManager.manager);
                    return true;
                } else if (command.equals(".check mods") || command.equals(".cm")) {
                    MyBThreadManager myManager = new UtilsTasks().createManagerAndPrinter();
                    new TaskModsUpdater("ModsUpdater", myManager.manager).start();
                    new UtilsTasks().printResultsWhenDone(myManager.manager);
                    return true;
                } else if (command.startsWith(".check mod ")) {
                    String modName = command.substring(".check mod ".length()).trim();
                    MyBThreadManager myManager = new UtilsTasks().createManagerAndPrinter();
                    TaskModsUpdater task = new TaskModsUpdater("ModsUpdater", myManager.manager);
                    task.targetModName = modName;
                    task.start();
                    new UtilsTasks().printResultsWhenDone(myManager.manager);
                    return true;
                } else if (command.equals(".update mods") || command.equals(".umods")) {
                    MyBThreadManager myManager = new UtilsTasks().createManagerAndPrinter();
                    TaskModsUpdater task = new TaskModsUpdater("ModsUpdater", myManager.manager);
                    task.profileOverride = "AUTOMATIC";
                    task.start();
                    new UtilsTasks().printResultsWhenDone(myManager.manager);
                    return true;
                } else if (command.startsWith(".update mod ") || command.startsWith(".umod ")) {
                    String modName = command.startsWith(".update mod ")
                            ? command.substring(".update mod ".length()).trim()
                            : command.substring(".umod ".length()).trim();
                    MyBThreadManager myManager = new UtilsTasks().createManagerAndPrinter();
                    TaskModsUpdater task = new TaskModsUpdater("ModsUpdater", myManager.manager);
                    task.profileOverride = "AUTOMATIC";
                    task.targetModName = modName;
                    task.start();
                    new UtilsTasks().printResultsWhenDone(myManager.manager);
                    return true;
                } else if (command.equals(".check datapacks") || command.equals(".cd")) {
                    MyBThreadManager myManager = new UtilsTasks().createManagerAndPrinter();
                    new com.osiris.autoplug.client.tasks.updater.datapacks.TaskDatapacksUpdater("DatapacksUpdater", myManager.manager).start();
                    new UtilsTasks().printResultsWhenDone(myManager.manager);
                    return true;
                } else if (command.equals(".update datapacks") || command.equals(".udatapacks")) {
                    MyBThreadManager myManager = new UtilsTasks().createManagerAndPrinter();
                    com.osiris.autoplug.client.tasks.updater.datapacks.TaskDatapacksUpdater task =
                            new com.osiris.autoplug.client.tasks.updater.datapacks.TaskDatapacksUpdater("DatapacksUpdater", myManager.manager);
                    task.profileOverride = "AUTOMATIC";
                    task.start();
                    new UtilsTasks().printResultsWhenDone(myManager.manager);
                    return true;
                } else if (command.equals(".mupdate")) {
                    UpdaterConfig updaterConfig = new UpdaterConfig();
                    File downloadsDir = new File(GD.WORKING_DIR, "autoplug/downloads");
                    File pluginsDir = FileManager.convertRelativeToAbsolutePath(updaterConfig.plugins_updater_path.asString());
                    int installed = applyManualPluginUpdates(downloadsDir, pluginsDir);
                    AL.info("Applied " + installed + " manual plugin update(s) from " + downloadsDir.getAbsolutePath());
                    return true;
                } else if (command.equals(".scan") || command.equals(".sc")
                        || command.equals(".scan plugins") || command.equals(".scp")
                        || command.startsWith(".scan ") || command.startsWith(".sc ")) {
                    runScanCommand(command);
                    return true;
                } else if (command.startsWith(".install plugin") || command.startsWith(".ip")) {
                    installPlugin(command);
                    return true;
                } else if (command.startsWith(".install mod") || command.startsWith(".im")) {
                    installMod(command);
                    return true;
                } else if (command.startsWith(".install datapack") || command.startsWith(".id ")) {
                    installDatapack(command);
                    return true;
                } else if (command.equals(".backup") || command.equals(".b")) {
                    MyBThreadManager myManager = new UtilsTasks().createManagerAndPrinter();
                    TaskBackup backupTask = new TaskBackup("BackupTask", myManager.manager);
                    backupTask.ignoreCooldown = true;
                    backupTask.start();
                    new UtilsTasks().printResultsWhenDone(myManager.manager);
                    return true;
                } else if (command.startsWith(".backup decrypt ")) {
                    handleBackupDecryptCommand(command);
                    return true;
                } else if (command.equals(".rollback") || command.startsWith(".rollback ")) {
                    handleRollbackCommand(command);
                    return true;
                } else if (command.equals(".lockfile") || command.startsWith(".lockfile ")) {
                    handleLockfileCommand(command);
                    return true;
                } else if (command.equals(".staging") || command.startsWith(".staging ")) {
                    handleStagingCommand(command);
                    return true;
                } else if (command.equals(".safety") || command.startsWith(".safety ")) {
                    handleSafetyCommand(command);
                    return true;
                } else if (command.equals(".config") || command.startsWith(".config ")) {
                    handleConfigGitCommand(command);
                    return true;
                } else if (command.equals(".ssh stop")) {
                    SSHManager.stop(true);
                    return true;
                } else if (command.equals(".ssh start")) {
                    SSHManager.start(true);
                    return true;
                } else if (command.equals(".ssh restart")) {
                    SSHManager.stop(true);
                    SSHManager.start(true);
                    return true;
                } else if (command.equals(".ping")) { // This is used for the SSH test, as well as for users to test if AutoPlug is running.
                    AL.info("Pong!");
                    return true;
                } else {
                    AL.info("Command '" + command + "' not found! Enter .help or .h for all available commands!");
                    return true;
                }
            } catch (Exception e) {
                AL.warn("Error at execution of '" + command + "' command!", e);
                return true;
            }
        } else { // Is not an AP command - should be sent to the server
            return false;
        }
    }

    public static List<String> findJavaInstallations() {
        List<String> installations = new ArrayList<>();

        // Get all drives on the system
        File[] drives;
        try {
            drives = File.listRoots();
        } catch (Exception e) {
            AL.warn("Failed to fetch drives, using fallback hardcoded drives.", e);
            drives = new File[]{Paths.get("/").toFile(), Paths.get("C:\\").toFile(), Paths.get("D:\\").toFile()};
        }

        for (File drive : drives) {
            try {
                findJavaInstallationsInDrive(drive, installations);
            } catch (Exception e) {
                AL.warn("Failed for drive: " + drive, e);
            }
        }

        return installations;
    }

    private static void findJavaInstallationsInDrive(File directory, List<String> installations) {
        // Check if the directory is named "bin"
        File binDirectory = new File(directory, "bin");

        if (binDirectory.exists() && binDirectory.isDirectory()) {
            // Check if the "java" file exists in the "bin" directory
            for (File f : binDirectory.listFiles()) {
                if (f.getName().startsWith("java")) {
                    installations.add(binDirectory.getAbsolutePath());
                    break;
                }
            }
        }

        // Recursively search subdirectories
        File[] subDirectories = directory.listFiles(File::isDirectory);
        if (subDirectories != null) {
            for (File subDirectory : subDirectories) {
                findJavaInstallationsInDrive(subDirectory, installations);
            }
        }
    }

    public static boolean installPlugin(String command) throws Exception {
        return installPlugin(command, new java.util.HashSet<>());
    }

    private static boolean installPlugin(String command, java.util.Set<String> visitedDeps) throws Exception {
        String input = command.replaceFirst("\\.install plugin", "").replaceFirst("\\.ip", "").trim();

        // Issue #198: Install all plugins from an AutoPlug-Web Plugin Pack
        if (input.startsWith("pack ")) {
            String packArg = input.substring("pack ".length()).trim();
            PluginPackInstaller.InstallSummary summary = PluginPackInstaller.installPack(
                    packArg,
                    entryCmd -> installPlugin(entryCmd, visitedDeps)
            );
            return summary.succeeded > 0 && summary.failed == 0;
        }

        SearchResult result = null;
        String tempName = "NEW_PLUGIN";
        UpdaterConfig updaterConfig = new UpdaterConfig();
        File pluginsDir = FileManager.convertRelativeToAbsolutePath(updaterConfig.plugins_updater_path.asString());
        if (!pluginsDir.exists()) pluginsDir.mkdirs();

        MinecraftPlugin plugin = new MinecraftPlugin(new File(pluginsDir + "/" + tempName).getAbsolutePath(),
                tempName, "0", "", 0, 0, "");

        String mcVersion = updaterConfig.plugins_updater_version.asString();
        if (mcVersion == null) mcVersion = updaterConfig.server_updater_version.asString();
        if (mcVersion == null) {
            try {
                mcVersion = Server.getMCVersion();
            } catch (Exception ignored) {
            }
        }
        String serverSoftware = updaterConfig.server_software.asString();
        boolean strictCheck = updaterConfig.plugins_updater_strict_version_check.asBoolean();

        // Issue #237: Direct .jar URL or platform page URL support
        if (input.startsWith("url ") || input.startsWith("http://") || input.startsWith("https://")) {
            String rawUrl = input.startsWith("url ") ? input.substring(4).trim() : input.trim();
            InstallUrlParser.ParsedUrl parsed;
            try {
                parsed = InstallUrlParser.parse(rawUrl);
            } catch (IllegalArgumentException e) {
                AL.warn(e.getMessage());
                return false;
            }
            if (parsed.type == InstallUrlParser.SourceType.SPIGOT) {
                input = "spigot " + parsed.identifier;
            } else if (parsed.type == InstallUrlParser.SourceType.MODRINTH) {
                input = "modrinth " + parsed.identifier;
            } else if (parsed.type == InstallUrlParser.SourceType.HANGAR) {
                input = "hangar " + parsed.identifier;
            } else if (parsed.type == InstallUrlParser.SourceType.GITHUB) {
                input = "github " + parsed.identifier;
            } else if (parsed.type == InstallUrlParser.SourceType.DIRECT_JAR) {
                plugin.setCustomDownloadURL(parsed.identifier);
                plugin.setIgnoreContentType(false);
                String fileName = InstallUrlParser.extractFileNameFromUrl(parsed.identifier, tempName + ".jar");
                String baseName = fileName.endsWith(".jar") ? fileName.substring(0, fileName.length() - 4) : fileName;
                plugin.setName(baseName);
                result = new SearchResult(plugin, SearchResult.Type.UPDATE_AVAILABLE, "custom", parsed.identifier, ".jar", null, null, false);
            }
        }

        if (result == null) {
            if (input.startsWith("spigot")) {
                int spigotId = Integer.parseInt(input.replaceFirst("spigot", "").trim());
                plugin.setSpigotId(spigotId);
                result = new ResourceFinder().findPluginBySpigotId(plugin, mcVersion, strictCheck);
            } else if (input.startsWith("bukkit") || input.startsWith("curseforge")) {
                int bukkitId = Integer.parseInt(input.replaceFirst("bukkit", "").replaceFirst("curseforge", "").trim());
                plugin.setBukkitId(bukkitId);
                plugin.setIgnoreContentType(true);
                result = new ResourceFinder().findPluginByBukkitId(plugin, mcVersion, strictCheck);
            } else if (input.startsWith("hangar")) {
                String hangarSlug = input.replaceFirst("hangar", "").trim();
                plugin.hangarId = hangarSlug;
                result = new ResourceFinder().findPluginByHangarId(plugin, serverSoftware, mcVersion, strictCheck);
            } else if (input.startsWith("github")) {
                String[] split = input.replaceFirst("github", "").trim().split(" ");
                if (!input.contains("/")) {
                    AL.warn("The github format must be <author>/<name> (and optional <asset-name>).");
                    return false;
                }
                plugin.setGithubRepoName(split[0]);
                if (split.length >= 2) plugin.setGithubAssetName(split[1]);
                else plugin.setGithubAssetName(split[0].split("/")[1]);
                result = new ResourceFinder().findByGithubUrl(plugin);
            } else if (input.startsWith("modrinth")) {
                plugin.setModrinthId(input.replaceFirst("modrinth", "").trim());
                result = new ResourceFinder().findPluginByModrinthId(new InstalledPluginLoader(serverSoftware != null ? serverSoftware : "paper").getLoaderList(), plugin, mcVersion);
            }
        }
        /*
        Nothing of the above worked thus do search by name
         */
        if (!SearchResult.isMatchFound(result)) {
            plugin.setName(input.trim());

            try { // SPIGOT
                result = new ResourceFinder().findUnknownSpigotPlugin(plugin);
                if (!result.similarPlugins.isEmpty()) {
                    if (!visitedDeps.isEmpty()) {
                        // Non-interactive mode when auto-installing a dependency (#245): pick top download match
                        MinecraftPlugin top = result.similarPlugins.get(0);
                        plugin.setSpigotId(top.getSpigotId());
                        result = new ResourceFinder().findPluginBySpigotId(plugin, mcVersion, strictCheck);
                    } else {
                        List<MinecraftPlugin> similarPlugins = result.similarPlugins;
                        AL.info("Multiple results (" + similarPlugins.size() + "):");
                        AL.info("Sorted by most downloads first.");
                        for (int i = 0; i < similarPlugins.size(); i++) {
                            MinecraftPlugin similarPl = similarPlugins.get(i);
                            AL.info(i + ". " + similarPl.getName() + " by " + similarPl.getAuthor());
                        }
                        AL.info("Enter the number to install it or press enter to abort:");
                        String input2 = "";
                        Scanner scanner = new Scanner(System.in);
                        while (true) {
                            input2 = scanner.nextLine();
                            if (input2.trim().isEmpty()) {
                                AL.info("Aborted.");
                                break;
                            }
                            try {
                                int i = Integer.parseInt(input2.trim());
                                MinecraftPlugin chosen = similarPlugins.get(i);
                                plugin.setSpigotId(chosen.getSpigotId());
                                result = new ResourceFinder().findPluginBySpigotId(plugin, mcVersion, strictCheck);
                                break;
                            } catch (Exception e) {
                                AL.warn(e);
                                AL.info("Not a valid option. Try again.");
                            }
                        }
                    }
                }
            } catch (Exception e) {
                AL.warn("Failed to find plugin named '" + plugin.getName() + "' at spigotmc.org.", e);
            }
        }

        if (!SearchResult.isMatchFound(result)) {
            AL.warn("Failed to find plugin, check the provided name for typos.");
            return false;
        }
        MyBThreadManager myManager = new UtilsTasks().createManagerAndPrinter();
        String safeName = new UtilsFile().getValidFileName(result.plugin.getName());
        String safeVersion = new UtilsFile().getValidFileName(result.latestVersion != null ? result.latestVersion : "latest");
        File finalDest = new File(pluginsDir, safeName + "-LATEST-[" + safeVersion + "].jar");
        TaskPluginDownload task = new TaskPluginDownload("PluginDownloader", myManager.manager, safeName, safeVersion,
                result.downloadUrl, result.plugin.getIgnoreContentType(), "AUTOMATIC", finalDest);
        task.plugin = result.plugin;
        task.searchResult = result;
        task.start();
        new UtilsTasks().printResultsWhenDone(myManager.manager);

        MinecraftPlugin installedPl = null;
        List<MinecraftPlugin> plugins = new UtilsMinecraft().getPlugins(pluginsDir);
        for (MinecraftPlugin pl : plugins) {
            if (pl.getInstallationPath().equals(finalDest.getAbsolutePath())) {
                installedPl = pl;
                finalDest = new UtilsFile().renameFile(task.getFinalDest(),
                        new File(pl.getInstallationPath()).getName().replace(tempName, pl.getName()));
                break;
            }
        }

        // Issue #218: Persist the chosen source ID/URL into plugins.yml immediately
        String configPlName = installedPl != null ? installedPl.getName() : safeName;
        persistInstalledPluginSource(configPlName, installedPl, result.plugin);
        com.osiris.autoplug.client.safety.LockfileManager.autoUpdateIfEnabled();
        com.osiris.autoplug.client.safety.FileIntegrityMonitor.refreshBaselineIfEnabled();
        com.osiris.autoplug.client.safety.ConfigGitTracker.recordPreUpdateBaselineIfEnabled(
                "InstallPlugin", java.util.Collections.singletonList("Plugin:" + configPlName));

        AL.info("Installed to: " + finalDest);

        // Issue #245: Auto-install required plugin dependencies
        visitedDeps.add(configPlName.toLowerCase(java.util.Locale.ROOT));
        List<String> reqDeps = DependencyResolver.getRequiredPluginDependencies(finalDest);
        if (!reqDeps.isEmpty()) {
            java.util.Set<String> installedNames = new java.util.HashSet<>();
            for (MinecraftPlugin p : new UtilsMinecraft().getPlugins(pluginsDir)) {
                if (p.getName() != null) installedNames.add(p.getName().toLowerCase(java.util.Locale.ROOT));
            }
            for (String dep : reqDeps) {
                String lowerDep = dep.toLowerCase(java.util.Locale.ROOT);
                if (installedNames.contains(lowerDep) || visitedDeps.contains(lowerDep)) continue;
                visitedDeps.add(lowerDep);
                AL.info("Auto-installing required plugin dependency: " + dep);
                try {
                    installPlugin(".install plugin " + dep, visitedDeps);
                } catch (Exception e) {
                    AL.warn("Failed to auto-install plugin dependency '" + dep + "': " + e.getMessage());
                }
            }
        }
        return true;
    }

    /**
     * Saves the source metadata (spigot-id, bukkit-id, modrinth-id, hangar-id, curseforge-id, github,
     * custom-download-url) of a newly installed plugin into {@code /autoplug/plugins.yml} so subsequent
     * update checks use the exact source chosen by the user (issue #218).
     */
    public static void persistInstalledPluginSource(String pluginName, MinecraftPlugin jarMeta, MinecraftPlugin sourceSpec) {
        if (pluginName == null || pluginName.trim().isEmpty() || sourceSpec == null) return;
        try {
            com.osiris.autoplug.client.configs.PluginsConfig cfg = new com.osiris.autoplug.client.configs.PluginsConfig();
            cfg.lockFile();
            try {
                cfg.load();
                String root = cfg.getFileNameWithoutExt();
                cfg.put(root, pluginName, "exclude").setDefValues("false");
                if (jarMeta != null && jarMeta.getVersion() != null)
                    cfg.put(root, pluginName, "version").setValues(jarMeta.getVersion());
                if (jarMeta != null && jarMeta.getAuthor() != null)
                    cfg.put(root, pluginName, "author").setValues(jarMeta.getAuthor());
                cfg.put(root, pluginName, "spigot-id").setValues(String.valueOf(sourceSpec.getSpigotId()));
                cfg.put(root, pluginName, "bukkit-id").setValues(String.valueOf(sourceSpec.getBukkitId()));
                if (sourceSpec.getModrinthId() != null && !sourceSpec.getModrinthId().isEmpty())
                    cfg.put(root, pluginName, "modrinth-id").setValues(sourceSpec.getModrinthId());
                if (sourceSpec.hangarId != null && !sourceSpec.hangarId.isEmpty())
                    cfg.put(root, pluginName, "hangar-id").setValues(sourceSpec.hangarId);
                if (sourceSpec.getCustomDownloadURL() != null && !sourceSpec.getCustomDownloadURL().isEmpty())
                    cfg.put(root, pluginName, "custom-download-url").setValues(sourceSpec.getCustomDownloadURL());
                if (sourceSpec.getGithubRepoName() != null && !sourceSpec.getGithubRepoName().isEmpty()) {
                    cfg.put(root, pluginName, "alternatives", "github", "repo-name").setValues(sourceSpec.getGithubRepoName());
                    if (sourceSpec.getGithubAssetName() != null && !sourceSpec.getGithubAssetName().isEmpty())
                        cfg.put(root, pluginName, "alternatives", "github", "asset-name").setValues(sourceSpec.getGithubAssetName());
                }
                cfg.save();
            } finally {
                cfg.unlockFile();
            }
        } catch (Exception e) {
            AL.warn("Failed to persist source config for plugin '" + pluginName + "' in plugins.yml", e);
        }
    }

    public static boolean installMod(String command) throws Exception {
        return installMod(command, new java.util.HashSet<>());
    }

    private static boolean installMod(String command, java.util.Set<String> visitedDeps) throws Exception {
        String input = command.replaceFirst("\\.install mod", "").replaceFirst("\\.im", "").trim();

        SearchResult result = null;
        String tempName = "NEW_MOD";
        UpdaterConfig updaterConfig = new UpdaterConfig();
        File modsDir = FileManager.convertRelativeToAbsolutePath(updaterConfig.mods_updater_path.asString());
        if (!modsDir.exists()) modsDir.mkdirs();

        String mcVersion = updaterConfig.mods_updater_version.asString();
        if (mcVersion == null) mcVersion = updaterConfig.server_updater_version.asString();
        if (mcVersion == null) {
            try {
                mcVersion = Server.getMCVersion();
            } catch (Exception ignored) {
            }
        }

        MinecraftMod mod = new MinecraftMod(new File(modsDir + "/" + tempName).getAbsolutePath(), tempName, "0",
                "", null, null, "");

        // Issue #237: Direct .jar URL or platform page URL support
        if (input.startsWith("url ") || input.startsWith("http://") || input.startsWith("https://")) {
            String rawUrl = input.startsWith("url ") ? input.substring(4).trim() : input.trim();
            InstallUrlParser.ParsedUrl parsed;
            try {
                parsed = InstallUrlParser.parse(rawUrl);
            } catch (IllegalArgumentException e) {
                AL.warn(e.getMessage());
                return false;
            }
            if (parsed.type == InstallUrlParser.SourceType.MODRINTH) {
                input = "modrinth " + parsed.identifier;
            } else if (parsed.type == InstallUrlParser.SourceType.GITHUB) {
                input = "github " + parsed.identifier;
            } else if (parsed.type == InstallUrlParser.SourceType.DIRECT_JAR) {
                mod.customDownloadURL = parsed.identifier;
                String fileName = InstallUrlParser.extractFileNameFromUrl(parsed.identifier, tempName + ".jar");
                String baseName = fileName.endsWith(".jar") ? fileName.substring(0, fileName.length() - 4) : fileName;
                mod.setName(baseName);
                result = new SearchResult(null, SearchResult.Type.UPDATE_AVAILABLE, "custom", parsed.identifier, ".jar", null, null, false);
                result.mod = mod;
            } else {
                AL.warn("Unsupported URL platform for mods: " + rawUrl);
                return false;
            }
        }

        if (result == null) {
            if (input.startsWith("modrinth")) {
                mod.modrinthId = input.replaceFirst("modrinth", "").trim();
                result = new ResourceFinder().findModByModrinthId(new InstalledModLoader(), mod, mcVersion);
            } else if (input.startsWith("curseforge")) {
                mod.curseforgeId = input.replaceFirst("curseforge", "").trim();
                result = new ResourceFinder().findModByCurseforgeId(new InstalledModLoader(), mod,
                        mcVersion, updaterConfig.mods_update_check_name_for_mod_loader.asBoolean());
            } else if (input.startsWith("github")) {
                String[] split = input.replaceFirst("github", "").trim().split(" ");
                if (!input.contains("/")) {
                    AL.warn("The github format must be <author>/<name> (and optional <asset-name>).");
                    return false;
                }
                mod.githubRepoName = split[0];
                if (split.length >= 2) mod.githubAssetName = split[1];
                else mod.githubAssetName = split[0].split("/")[1];
                result = new ResourceFinder().findByGithubUrl(mod);
            }
        }
        /*
        Nothing of the above worked thus do search by name via Modrinth search API
         */
        if (!SearchResult.isMatchFound(result)) {
            mod.setName(input.trim());
            try {
                InstalledModLoader loader = new InstalledModLoader();
                String loaderName = loader.isNeoForge ? "neoforge" : (loader.isFabric || loader.isQuilt ? "fabric" : "forge");
                com.google.gson.JsonArray hits = new com.osiris.autoplug.client.tasks.updater.mods.ModrinthAPI()
                        .searchProjects(input.trim(), "mod", mcVersion, loaderName, 5);
                if (hits.size() > 0) {
                    String projectId = hits.get(0).getAsJsonObject().get("project_id").getAsString();
                    mod.modrinthId = projectId;
                    result = new ResourceFinder().findModByModrinthId(loader, mod, mcVersion);
                }
            } catch (Exception e) {
                AL.warn("Failed to search Modrinth for mod '" + mod.getName() + "': " + e.getMessage());
            }
        }

        if (!SearchResult.isMatchFound(result)) {
            AL.warn("Failed to find mod, check the provided name for typos.");
            return false;
        }
        MyBThreadManager myManager = new UtilsTasks().createManagerAndPrinter();
        String safeName = new UtilsFile().getValidFileName(result.mod.getName());
        String safeVersion = new UtilsFile().getValidFileName(result.latestVersion != null ? result.latestVersion : "latest");
        File finalDest = new File(modsDir, safeName + "-LATEST-[" + safeVersion + "].jar");
        TaskModDownload task = new TaskModDownload("ModDownloader", myManager.manager, safeName, safeVersion,
                result.downloadUrl, result.mod.ignoreContentType, "AUTOMATIC", finalDest);
        task.mod = result.mod;
        task.searchResult = result;
        task.start();
        new UtilsTasks().printResultsWhenDone(myManager.manager);

        MinecraftMod installedMod = null;
        List<MinecraftMod> mods = new UtilsMinecraft().getMods(modsDir);
        for (MinecraftMod mod2 : mods) {
            if (mod2.installationPath.equals(finalDest.getAbsolutePath())) {
                installedMod = mod2;
                finalDest = new UtilsFile().renameFile(task.getFinalDest(),
                        new File(mod2.installationPath).getName().replace(tempName, mod2.getName()));
                break;
            }
        }

        // Persist source metadata into mods.yml (#218)
        String configModName = installedMod != null ? installedMod.getName() : safeName;
        persistInstalledModSource(configModName, installedMod, result.mod);
        com.osiris.autoplug.client.safety.LockfileManager.autoUpdateIfEnabled();
        com.osiris.autoplug.client.safety.FileIntegrityMonitor.refreshBaselineIfEnabled();
        com.osiris.autoplug.client.safety.ConfigGitTracker.recordPreUpdateBaselineIfEnabled(
                "InstallMod", java.util.Collections.singletonList("Mod:" + configModName));
        AL.info("Installed to: " + finalDest);

        // Issue #245: Auto-install required mod dependencies
        visitedDeps.add(configModName.toLowerCase(java.util.Locale.ROOT));
        List<String> reqDeps = DependencyResolver.getRequiredModDependencies(finalDest);
        if (!reqDeps.isEmpty()) {
            java.util.Set<String> installedIds = new java.util.HashSet<>();
            for (MinecraftMod m : new UtilsMinecraft().getMods(modsDir)) {
                if (m.getName() != null) installedIds.add(m.getName().toLowerCase(java.util.Locale.ROOT));
                if (m.modrinthId != null) installedIds.add(m.modrinthId.toLowerCase(java.util.Locale.ROOT));
                if (m.curseforgeId != null) installedIds.add(m.curseforgeId.toLowerCase(java.util.Locale.ROOT));
            }
            for (String dep : reqDeps) {
                String lowerDep = dep.toLowerCase(java.util.Locale.ROOT);
                if (installedIds.contains(lowerDep) || visitedDeps.contains(lowerDep)) continue;
                visitedDeps.add(lowerDep);
                AL.info("Auto-installing required mod dependency: " + dep);
                try {
                    installMod(".install mod " + dep, visitedDeps);
                } catch (Exception e) {
                    AL.warn("Failed to auto-install mod dependency '" + dep + "': " + e.getMessage());
                }
            }
        }
        return true;
    }

    public static void persistInstalledModSource(String modName, MinecraftMod jarMeta, MinecraftMod sourceSpec) {
        if (modName == null || modName.trim().isEmpty() || sourceSpec == null) return;
        try {
            com.osiris.autoplug.client.configs.ModsConfig cfg = new com.osiris.autoplug.client.configs.ModsConfig();
            cfg.lockFile();
            try {
                cfg.load();
                String root = cfg.getFileNameWithoutExt();
                cfg.put(root, modName, "exclude").setDefValues("false");
                if (jarMeta != null && jarMeta.getVersion() != null)
                    cfg.put(root, modName, "version").setValues(jarMeta.getVersion());
                if (jarMeta != null && jarMeta.getAuthor() != null)
                    cfg.put(root, modName, "author").setValues(jarMeta.getAuthor());
                if (sourceSpec.modrinthId != null && !sourceSpec.modrinthId.isEmpty())
                    cfg.put(root, modName, "modrinth-id").setValues(sourceSpec.modrinthId);
                if (sourceSpec.curseforgeId != null && !sourceSpec.curseforgeId.isEmpty())
                    cfg.put(root, modName, "curseforge-id").setValues(sourceSpec.curseforgeId);
                if (sourceSpec.customDownloadURL != null && !sourceSpec.customDownloadURL.isEmpty())
                    cfg.put(root, modName, "custom-download-url").setValues(sourceSpec.customDownloadURL);
                if (sourceSpec.githubRepoName != null && !sourceSpec.githubRepoName.isEmpty()) {
                    cfg.put(root, modName, "alternatives", "github", "repo-name").setValues(sourceSpec.githubRepoName);
                    if (sourceSpec.githubAssetName != null && !sourceSpec.githubAssetName.isEmpty())
                        cfg.put(root, modName, "alternatives", "github", "asset-name").setValues(sourceSpec.githubAssetName);
                }
                cfg.save();
            } finally {
                cfg.unlockFile();
            }
        } catch (Exception e) {
            AL.warn("Failed to persist source config for mod '" + modName + "' in mods.yml", e);
        }
    }

    /**
     * Installs a datapack into the configured world datapacks folder (issues #62, #198).
     */
    public static boolean installDatapack(String command) throws Exception {
        String input = command.replaceFirst("\\.install datapack", "").replaceFirst("\\.id", "").trim();
        com.osiris.autoplug.client.configs.DatapacksConfig dpConfig = new com.osiris.autoplug.client.configs.DatapacksConfig();
        List<String> paths = dpConfig.paths.asStringList();
        File targetDir = FileManager.convertRelativeToAbsolutePath(
                (paths != null && !paths.isEmpty() && paths.get(0) != null) ? paths.get(0) : "./world/datapacks");
        if (!targetDir.exists()) targetDir.mkdirs();

        String downloadUrl;
        String fileName;
        if (input.startsWith("url ") || input.startsWith("http://") || input.startsWith("https://")) {
            downloadUrl = input.startsWith("url ") ? input.substring(4).trim() : input.trim();
            if (!downloadUrl.toLowerCase(java.util.Locale.ROOT).endsWith(".zip")) {
                AL.warn("Datapack URL must end with '.zip': " + downloadUrl);
                return false;
            }
            fileName = InstallUrlParser.extractFileNameFromUrl(downloadUrl, "datapack.zip");
        } else {
            String projectId = input.startsWith("modrinth") ? input.replaceFirst("modrinth", "").trim() : input;
            String mcVersion = null;
            try {
                mcVersion = Server.getMCVersion();
            } catch (Exception ignored) {
            }
            com.osiris.autoplug.client.tasks.updater.mods.ModrinthAPI api = new com.osiris.autoplug.client.tasks.updater.mods.ModrinthAPI();
            com.google.gson.JsonArray releases = api.versionsMatching(projectId, mcVersion, "datapack");
            SearchResult sr = com.osiris.autoplug.client.tasks.updater.datapacks.TaskDatapacksUpdater.selectDatapackZip(releases, null);
            if (!SearchResult.isMatchFound(sr) || sr.downloadUrl == null) {
                AL.warn("Failed to find datapack '" + projectId + "' on Modrinth.");
                return false;
            }
            downloadUrl = sr.downloadUrl;
            fileName = sr.fileName != null ? sr.fileName : (projectId + ".zip");
        }
        File dest = new File(targetDir, fileName);
        MyBThreadManager myManager = new UtilsTasks().createManagerAndPrinter();
        com.osiris.autoplug.client.tasks.updater.TaskDownload dl =
                new com.osiris.autoplug.client.tasks.updater.TaskDownload("DatapackDownloader", myManager.manager, downloadUrl, dest);
        dl.start();
        new UtilsTasks().printResultsWhenDone(myManager.manager);
        AL.info("Installed datapack to: " + dest.getAbsolutePath());
        return true;
    }

    /**
     * Installs downloaded plugin JARs from {@code downloadsDir} into {@code pluginsDir},
     * replacing older JARs of the same plugin when present (issue #76 {@code .mupdate}).
     */
    public static int applyManualPluginUpdates(File downloadsDir, File pluginsDir) throws Exception {
        if (downloadsDir == null || !downloadsDir.isDirectory()) return 0;
        if (pluginsDir == null) return 0;
        if (!pluginsDir.exists()) pluginsDir.mkdirs();

        UtilsMinecraft utilsMc = new UtilsMinecraft();
        List<MinecraftPlugin> downloaded = utilsMc.getPlugins(downloadsDir);
        if (downloaded.isEmpty()) return 0;

        List<MinecraftPlugin> existing = utilsMc.getPlugins(pluginsDir);
        Map<String, MinecraftPlugin> existingByName = new java.util.HashMap<>();
        for (MinecraftPlugin ex : existing) {
            if (ex.getName() != null) {
                existingByName.put(ex.getName().toLowerCase(java.util.Locale.ROOT), ex);
            }
        }

        com.osiris.autoplug.client.safety.UpdateSnapshotManager snapMgr = null;
        com.osiris.autoplug.client.safety.UpdateSnapshotManager.SnapshotManifest snapMan = null;
        if (com.osiris.autoplug.client.safety.UpdateSnapshotManager.isEnabledInConfig()) {
            try {
                snapMgr = com.osiris.autoplug.client.safety.UpdateSnapshotManager.fromConfig();
                snapMan = snapMgr.beginSnapshot("ManualPluginUpdate");
            } catch (Exception e) {
                AL.warn("[Safety] Failed to initialize snapshot for .mupdate: " + e.getMessage());
            }
        }

        int applied = 0;
        List<String> appliedLabels = new ArrayList<>();
        for (MinecraftPlugin dlPl : downloaded) {
            if (dlPl.getName() == null) continue;
            File src = new File(dlPl.getInstallationPath());
            if (!src.isFile()) continue;
            com.osiris.autoplug.client.safety.SupplyChainSecurityGate.GateResult sec =
                    com.osiris.autoplug.client.safety.SupplyChainSecurityGate.inspectFromConfig(src, dlPl.getName(), null);
            if (!sec.allowed) {
                AL.warn("[Safety] Skipped manual update for '" + dlPl.getName() + "': " + sec.summary);
                continue;
            }
            MinecraftPlugin old = existingByName.get(dlPl.getName().toLowerCase(java.util.Locale.ROOT));
            File oldFile = (old != null) ? new File(old.getInstallationPath()) : null;
            File dest = new File(pluginsDir, src.getName());
            if (snapMgr != null && snapMan != null) {
                try {
                    snapMgr.captureBeforeReplace(snapMan, "PLUGIN", dlPl.getName(),
                            old != null ? old.getVersion() : null, dlPl.getVersion(), oldFile, dest);
                } catch (Exception e) {
                    AL.warn("[Safety] Failed to snapshot '" + dlPl.getName() + "' before .mupdate: " + e.getMessage());
                }
            }
            if (oldFile != null && oldFile.isFile()) oldFile.delete();
            Files.move(src.toPath(), dest.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            applied++;
            appliedLabels.add("Plugin:" + dlPl.getName() + (dlPl.getVersion() != null ? " " + dlPl.getVersion() : ""));
        }
        if (snapMgr != null && snapMan != null) {
            snapMgr.finalizeSnapshot(snapMan);
            if (applied > 0 && !snapMan.entries.isEmpty()) {
                com.osiris.autoplug.client.safety.PostUpdateHealthMonitor.armForSnapshot(snapMan.id);
            }
        }
        if (applied > 0) {
            com.osiris.autoplug.client.safety.LockfileManager.autoUpdateIfEnabled();
            com.osiris.autoplug.client.safety.FileIntegrityMonitor.refreshBaselineIfEnabled();
            com.osiris.autoplug.client.safety.ConfigGitTracker.recordPreUpdateBaselineIfEnabled("ManualPluginUpdate", appliedLabels);
        }
        return applied;
    }

    /**
     * Runs the JAR security scanner for {@code .scan}, {@code .sc}, {@code .scan plugins}, {@code .scp},
     * or {@code .scan <folder-path>} (issue #16).
     */
    public static void runScanCommand(String command) throws Exception {
        File targetDir;
        if (command.equals(".scan") || command.equals(".sc")) {
            targetDir = GD.WORKING_DIR;
        } else if (command.equals(".scan plugins") || command.equals(".scp")) {
            UpdaterConfig cfg = new UpdaterConfig();
            targetDir = FileManager.convertRelativeToAbsolutePath(cfg.plugins_updater_path.asString());
        } else {
            String arg = command.startsWith(".scan ")
                    ? command.substring(".scan ".length()).trim()
                    : command.substring(".sc ".length()).trim();
            File f = new File(arg);
            targetDir = f.isAbsolute() ? f : FileManager.convertRelativeToAbsolutePath(arg);
        }
        com.osiris.autoplug.client.utils.MaliciousJarScanner scanner = new com.osiris.autoplug.client.utils.MaliciousJarScanner();
        List<com.osiris.autoplug.client.utils.MaliciousJarScanner.JarScanReport> reports = scanner.scanDirectory(targetDir);
        if (reports.isEmpty()) {
            AL.info("No .jar files found in: " + targetDir.getAbsolutePath());
            return;
        }
        AL.info("Scan results for " + targetDir.getAbsolutePath() + " (" + reports.size() + " jar(s)):");
        for (com.osiris.autoplug.client.utils.MaliciousJarScanner.JarScanReport r : reports) {
            if (r.error != null) {
                AL.warn("  " + r.jarFile.getName() + " -> ERROR: " + r.error);
            } else {
                AL.info("  " + r.jarFile.getName() + " -> Safety Score: " + r.safetyScore + "% (" + r.classesScanned + " classes, " + r.findings.size() + " finding(s))");
                for (com.osiris.autoplug.client.utils.MaliciousJarScanner.Finding f : r.findings) {
                    AL.info("    [" + f.severity + "] " + f.description + " (" + String.join(", ", f.classes) + ")");
                }
            }
        }
    }

    private static void handleRollbackCommand(String command) throws Exception {
        String arg = command.equals(".rollback") ? "list" : command.substring(".rollback".length()).trim();
        com.osiris.autoplug.client.safety.UpdateSnapshotManager mgr =
                com.osiris.autoplug.client.safety.UpdateSnapshotManager.fromConfig();
        if (arg.isEmpty() || arg.equalsIgnoreCase("list")) {
            List<com.osiris.autoplug.client.safety.UpdateSnapshotManager.SnapshotManifest> snaps = mgr.listSnapshots();
            if (snaps.isEmpty()) {
                AL.info("No update snapshots found. Enable 'safety.snapshots.enable: true' in ./autoplug/safety.yml.");
                return;
            }
            AL.info("Available pre-update snapshots (" + snaps.size() + "):");
            for (com.osiris.autoplug.client.safety.UpdateSnapshotManager.SnapshotManifest m : snaps) {
                AL.info("  " + m.id + " | status=" + m.healthStatus + " | reason=" + m.reason
                        + " | artifacts=" + m.entries.size());
            }
            return;
        }
        if (Server.isRunning()) {
            AL.info("Stopping server before applying rollback...");
            Server.stop();
        }
        com.osiris.autoplug.client.safety.UpdateSnapshotManager.RollbackResult res =
                arg.equalsIgnoreCase("latest") ? mgr.rollbackLatest() : mgr.rollback(arg);
        if (res.success) {
            AL.info("[Rollback] " + res.message);
            com.osiris.autoplug.client.safety.LockfileManager.autoUpdateIfEnabled();
            com.osiris.autoplug.client.safety.FileIntegrityMonitor.refreshBaselineIfEnabled();
        } else {
            AL.warn("[Rollback] " + res.message);
        }
    }

    private static void handleLockfileCommand(String command) throws Exception {
        String arg = command.equals(".lockfile") ? "show" : command.substring(".lockfile".length()).trim().toLowerCase(java.util.Locale.ROOT);
        File lockFile = com.osiris.autoplug.client.safety.LockfileManager.resolveLockfilePath();
        UpdaterConfig uc = new UpdaterConfig();
        File pluginsDir = FileManager.convertRelativeToAbsolutePath(uc.plugins_updater_path.asString());
        File modsDir = FileManager.convertRelativeToAbsolutePath(uc.mods_updater_path.asString());
        File serverJar = new com.osiris.autoplug.client.utils.UtilsJar().determineServerJar();

        if (arg.equals("generate") || arg.equals("gen") || arg.equals("capture")) {
            com.osiris.autoplug.client.safety.LockfileManager.LockfileData data =
                    com.osiris.autoplug.client.safety.LockfileManager.captureAndWrite(
                            serverJar, pluginsDir, modsDir,
                            uc.server_software.asString(), uc.server_updater_version.asString(), lockFile);
            AL.info("[Lockfile] Generated " + lockFile.getAbsolutePath()
                    + " (plugins=" + data.plugins.size() + ", mods=" + data.mods.size() + ").");
        } else if (arg.equals("verify") || arg.equals("check")) {
            com.osiris.autoplug.client.safety.LockfileManager.LockfileData expected =
                    com.osiris.autoplug.client.safety.LockfileManager.read(lockFile);
            if (expected == null) {
                AL.warn("[Lockfile] No lockfile found at " + lockFile.getAbsolutePath() + ". Run '.lockfile generate' first.");
                return;
            }
            com.osiris.autoplug.client.safety.LockfileManager.LockfileData actual =
                    com.osiris.autoplug.client.safety.LockfileManager.capture(
                            serverJar, pluginsDir, modsDir,
                            uc.server_software.asString(), uc.server_updater_version.asString());
            com.osiris.autoplug.client.safety.LockfileManager.VerificationReport rep =
                    com.osiris.autoplug.client.safety.LockfileManager.verify(expected, actual);
            if (rep.isClean()) {
                AL.info("[Lockfile] OK — all " + rep.matchedCount + " tracked artifact(s) match lockfile SHA-256 checksums.");
            } else {
                AL.warn("[Lockfile] DRIFT DETECTED (matched=" + rep.matchedCount
                        + ", drifted=" + rep.drifted.size() + ", missing=" + rep.missing.size()
                        + ", extra=" + rep.extra.size() + "):");
                for (String s : rep.drifted) AL.warn("  ~ DRIFTED: " + s);
                for (String s : rep.missing) AL.warn("  - MISSING: " + s);
                for (String s : rep.extra) AL.warn("  + EXTRA: " + s);
            }
        } else if (arg.equals("show")) {
            com.osiris.autoplug.client.safety.LockfileManager.LockfileData data =
                    com.osiris.autoplug.client.safety.LockfileManager.read(lockFile);
            if (data == null) {
                AL.info("No lockfile at " + lockFile.getAbsolutePath() + ". Use '.lockfile generate' to create one.");
                return;
            }
            AL.info("Lockfile: " + lockFile.getAbsolutePath());
            AL.info("  Software=" + data.serverSoftware + " | MC=" + data.mcVersion + " | Java=" + data.javaVersion);
            AL.info("  Plugins=" + data.plugins.size() + " | Mods=" + data.mods.size());
        } else {
            AL.info("Usage: .lockfile generate | verify | show");
        }
    }

    private static void handleStagingCommand(String command) throws Exception {
        String arg = command.equals(".staging") ? "test" : command.substring(".staging".length()).trim().toLowerCase(java.util.Locale.ROOT);
        if (!arg.equals("test")) {
            AL.info("Usage: .staging test");
            return;
        }
        com.osiris.autoplug.client.safety.StagingManager.StagingOptions opts =
                com.osiris.autoplug.client.safety.StagingManager.StagingOptions.fromConfig();
        java.util.Set<String> baseline = opts.baselineLogDiff
                ? com.osiris.autoplug.client.safety.StagingManager.extractBaselineErrorSignatures(GD.WORKING_DIR)
                : java.util.Collections.emptySet();
        com.osiris.autoplug.client.safety.StagingManager.StagingRunResult res =
                com.osiris.autoplug.client.safety.StagingManager.runStaging(
                        GD.WORKING_DIR, java.util.Collections.emptyList(), opts, baseline);
        if (res.passed) {
            AL.info("[Staging] PASSED — ephemeral server booted cleanly with 0 new errors.");
        } else {
            AL.warn("[Staging] FAILED — ready=" + res.readySeen + ", timedOut=" + res.timedOut
                    + ", exitCode=" + res.exitCode + ", newErrors=" + res.newErrors.size());
            if (res.savedLogFile != null) {
                AL.warn("[Staging] Diagnostic log saved to: " + res.savedLogFile.getAbsolutePath());
            }
        }
    }

    private static void handleSafetyCommand(String command) throws Exception {
        String arg = command.equals(".safety") ? "status" : command.substring(".safety".length()).trim().toLowerCase(java.util.Locale.ROOT);
        com.osiris.autoplug.client.configs.SafetyConfig cfg = new com.osiris.autoplug.client.configs.SafetyConfig();
        if (arg.equals("status")) {
            AL.info("Pro-Admin Safety Suite (./autoplug/safety.yml — all features opt-in):");
            AL.info("  staging.enable = " + cfg.staging_enable.asBoolean());
            AL.info("  snapshots.enable = " + cfg.snapshots_enable.asBoolean()
                    + " | auto-rollback.enable = " + cfg.auto_rollback_enable.asBoolean());
            AL.info("  release-maturity.enable = " + cfg.release_maturity_enable.asBoolean()
                    + " (min-age=" + cfg.release_maturity_min_age_hours.asInt() + "h)");
            AL.info("  supply-chain.verify-hashes = " + cfg.verify_hashes_enable.asBoolean()
                    + " | malware-scan = " + cfg.malware_scan_enable.asBoolean()
                    + " | fim = " + cfg.fim_enable.asBoolean() + " (running=" + com.osiris.autoplug.client.safety.FileIntegrityMonitor.isRunning() + ")");
            AL.info("  lockfile.enable = " + cfg.lockfile_enable.asBoolean());
            AL.info("  watchdog.safe-stop = " + cfg.safe_stop_enable.asBoolean()
                    + " | freeze-watchdog = " + cfg.watchdog_enable.asBoolean() + " (running=" + com.osiris.autoplug.client.safety.ServerWatchdog.isRunning() + ")");
            AL.info("  backup.verify-integrity = " + cfg.backup_verify_enable.asBoolean()
                    + " | encryption = " + cfg.backup_encryption_enable.asBoolean());
            AL.info("  config-git.enable = " + cfg.config_git_enable.asBoolean()
                    + " | report-after-boot = " + cfg.config_git_report_after_boot.asBoolean());
        } else if (arg.equals("fim baseline")) {
            Map<String, String> hashes = com.osiris.autoplug.client.safety.FileIntegrityMonitor.refreshBaseline();
            AL.info("[FIM] Baseline refreshed (" + hashes.size() + " monitored file(s)).");
        } else if (arg.equals("fim check")) {
            com.osiris.autoplug.client.safety.FileIntegrityMonitor.FimCheckResult res =
                    com.osiris.autoplug.client.safety.FileIntegrityMonitor.checkNow();
            if (res == null) {
                AL.warn("[FIM] No baseline found. Run '.safety fim baseline' first.");
            } else if (res.isClean()) {
                AL.info("[FIM] OK — all " + res.monitoredFiles + " monitored file(s) match baseline.");
            } else {
                com.osiris.autoplug.client.safety.FileIntegrityMonitor.logAlerts(res);
            }
        } else if (arg.equals("dump")) {
            Process proc = Server.getProcess();
            if (proc == null || !proc.isAlive()) {
                AL.warn("[Safety] Cannot capture thread dump: server is not running.");
                return;
            }
            File dump = com.osiris.autoplug.client.safety.ServerWatchdog.captureThreadDump(
                    proc.pid(), new File(GD.WORKING_DIR, "autoplug/logs/thread-dumps"));
            if (dump != null) {
                AL.info("[Safety] Thread dump saved to: " + dump.getAbsolutePath());
            } else {
                AL.warn("[Safety] Failed to capture thread dump (ensure jcmd or jstack from a JDK is installed).");
            }
        } else {
            AL.info("Usage: .safety status | fim check | fim baseline | dump");
        }
    }

    private static void handleBackupDecryptCommand(String command) throws Exception {
        String rest = command.substring(".backup decrypt ".length()).trim();
        if (rest.isEmpty()) {
            AL.info("Usage: .backup decrypt <encrypted-file.apenc> [output.zip]");
            return;
        }
        List<String> tokens = new com.osiris.autoplug.client.utils.UtilsString().splitBySpacesAndQuotes(rest);
        String inArg = tokens.get(0).replace("\"", "");
        File inFile = new File(inArg).isAbsolute() ? new File(inArg) : FileManager.convertRelativeToAbsolutePath(inArg);
        File outFile;
        if (tokens.size() >= 2) {
            String outArg = tokens.get(1).replace("\"", "");
            outFile = new File(outArg).isAbsolute() ? new File(outArg) : FileManager.convertRelativeToAbsolutePath(outArg);
        } else {
            String name = inFile.getName();
            if (name.endsWith(com.osiris.autoplug.client.safety.BackupSafetyService.ENCRYPTED_EXTENSION)) {
                name = name.substring(0, name.length() - com.osiris.autoplug.client.safety.BackupSafetyService.ENCRYPTED_EXTENSION.length());
            } else {
                name = name + ".decrypted";
            }
            outFile = new File(inFile.getParentFile(), name);
        }
        String pass = new com.osiris.autoplug.client.configs.SafetyConfig().backup_encryption_passphrase.asString();
        if (pass == null || pass.trim().isEmpty()) {
            AL.warn("[BackupCrypto] Set safety.backup.encryption.passphrase in ./autoplug/safety.yml before decrypting.");
            return;
        }
        com.osiris.autoplug.client.safety.BackupSafetyService.decryptFile(inFile, outFile, pass.toCharArray());
        AL.info("[BackupCrypto] Successfully decrypted to: " + outFile.getAbsolutePath());
    }

    private static void handleConfigGitCommand(String command) throws Exception {
        String rest = command.equals(".config") ? "status" : command.substring(".config".length()).trim();
        String lower = rest.toLowerCase(java.util.Locale.ROOT);
        com.osiris.autoplug.client.safety.ConfigGitTracker.ConfigOptions opts =
                com.osiris.autoplug.client.safety.ConfigGitTracker.ConfigOptions.fromConfig(GD.WORKING_DIR);

        if (lower.equals("status")) {
            List<com.osiris.autoplug.client.safety.ConfigGitTracker.CommitSummary> history =
                    com.osiris.autoplug.client.safety.ConfigGitTracker.listHistory(opts.repoDir, 1);
            AL.info("[ConfigGit] Embedded Git Config Tracker (auto-track=" + opts.enable
                    + ", repo=" + opts.repoDir.getAbsolutePath() + "):");
            if (history.isEmpty()) {
                AL.info("  No commits yet. Enable 'safety.config-git.enable: true' in ./autoplug/safety.yml or run '.config commit'.");
                return;
            }
            com.osiris.autoplug.client.safety.ConfigGitTracker.CommitSummary latest = history.get(0);
            AL.info("  HEAD: " + latest.shortId + " (" + latest.changedFileCount + " file(s)) — " + latest.message);
            com.osiris.autoplug.client.safety.ConfigGitTracker.DiffReport working =
                    com.osiris.autoplug.client.safety.ConfigGitTracker.inspectWorkingDiff(GD.WORKING_DIR, opts);
            if (!working.hasChanges()) {
                AL.info("  Working configs: clean (no changes since " + latest.shortId + ").");
            } else {
                AL.info("  Modified configs since " + latest.shortId + " (" + working.fileChanges.size() + " file(s)):");
                for (com.osiris.autoplug.client.safety.ConfigGitTracker.FileChange fc : working.fileChanges) {
                    String ks = com.osiris.autoplug.client.safety.ConfigGitTracker.formatKeySummary(fc);
                    AL.info("    " + fc.changeType + " " + fc.path + " (+" + fc.addedLines + " / -" + fc.removedLines + ")"
                            + (ks.isEmpty() ? "" : " [" + ks + "]"));
                }
            }
        } else if (lower.equals("history") || lower.startsWith("history ") || lower.equals("log") || lower.startsWith("log ")) {
            int limit = 15;
            String[] parts = rest.split("\\s+");
            if (parts.length >= 2) {
                try {
                    limit = Math.max(1, Math.min(100, Integer.parseInt(parts[1])));
                } catch (NumberFormatException ignored) {
                }
            }
            List<com.osiris.autoplug.client.safety.ConfigGitTracker.CommitSummary> history =
                    com.osiris.autoplug.client.safety.ConfigGitTracker.listHistory(opts.repoDir, limit);
            if (history.isEmpty()) {
                AL.info("[ConfigGit] No config commits found. Run '.config commit' to create the initial baseline.");
                return;
            }
            java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
            AL.info("[ConfigGit] Config commit history (" + history.size() + "):");
            for (com.osiris.autoplug.client.safety.ConfigGitTracker.CommitSummary c : history) {
                AL.info("  " + c.shortId + " | " + fmt.format(new java.util.Date(c.timestampMs))
                        + " | " + c.changedFileCount + " file(s) | " + c.message);
            }
        } else if (lower.equals("diff") || lower.startsWith("diff ")) {
            String ref = rest.length() > 4 ? rest.substring(4).trim() : "";
            com.osiris.autoplug.client.safety.ConfigGitTracker.DiffReport report = ref.isEmpty()
                    ? com.osiris.autoplug.client.safety.ConfigGitTracker.inspectWorkingDiff(GD.WORKING_DIR, opts)
                    : com.osiris.autoplug.client.safety.ConfigGitTracker.inspectCommitDiff(opts.repoDir, ref);
            if (report == null) {
                AL.warn("[ConfigGit] Commit or repository not found for ref '" + ref + "'.");
                return;
            }
            if (!report.hasChanges()) {
                AL.info("[ConfigGit] No configuration differences found" + (ref.isEmpty() ? " against HEAD." : " in " + ref + "."));
                return;
            }
            AL.info("[ConfigGit] Diff (" + (report.shortCommitId != null ? report.shortCommitId : "working-tree")
                    + ", " + report.fileChanges.size() + " file(s)):");
            for (com.osiris.autoplug.client.safety.ConfigGitTracker.FileChange fc : report.fileChanges) {
                String ks = com.osiris.autoplug.client.safety.ConfigGitTracker.formatKeySummary(fc);
                AL.info("  " + fc.changeType + " " + fc.path + " (+" + fc.addedLines + " / -" + fc.removedLines + ")"
                        + (ks.isEmpty() ? "" : " [" + ks + "]"));
            }
            for (String line : report.redactedUnifiedDiff.replace("\r\n", "\n").split("\n")) {
                AL.info("  " + line);
            }
        } else if (lower.equals("commit") || lower.startsWith("commit ")) {
            String msg = rest.length() > 6 ? rest.substring(6).trim() : "";
            if (msg.isEmpty()) msg = "Manual config snapshot";
            com.osiris.autoplug.client.safety.ConfigGitTracker.DiffReport report =
                    com.osiris.autoplug.client.safety.ConfigGitTracker.captureSnapshot(GD.WORKING_DIR, opts, msg);
            if (!report.committed) {
                AL.info("[ConfigGit] Nothing to commit — tracked configs are clean"
                        + (report.shortCommitId != null ? " (HEAD: " + report.shortCommitId + ")." : "."));
            } else {
                AL.info("[ConfigGit] Committed " + report.shortCommitId + " (" + report.fileChanges.size()
                        + " changed file(s)): " + msg);
            }
        } else if (lower.startsWith("restore ")) {
            String argsStr = rest.substring("restore ".length()).trim();
            List<String> tokens = new com.osiris.autoplug.client.utils.UtilsString().splitBySpacesAndQuotes(argsStr);
            if (tokens.isEmpty()) {
                AL.info("Usage: .config restore <commit-id> [relative/path/to/config.yml]");
                return;
            }
            String commitRef = tokens.get(0).replace("\"", "");
            String relPath = tokens.size() >= 2 ? tokens.get(1).replace("\"", "") : null;
            com.osiris.autoplug.client.safety.ConfigGitTracker.RestoreResult res =
                    com.osiris.autoplug.client.safety.ConfigGitTracker.restoreFromCommit(GD.WORKING_DIR, opts, commitRef, relPath);
            if (res.success) {
                AL.info("[ConfigGit] " + res.message);
                for (String f : res.restoredFiles) {
                    AL.info("  restored: " + f);
                }
            } else {
                AL.warn("[ConfigGit] " + res.message);
            }
        } else {
            AL.info("Usage: .config status | diff [commit] | history [limit] | commit [message] | restore <commit> [file]");
        }
    }

    private static void handleToolsCommand(String command) {
        String arg = command.equals(".tools") ? "status" : command.substring(".tools".length()).trim().toLowerCase(java.util.Locale.ROOT);
        boolean runVerify = "verify".equals(arg) || "status --verify".equals(arg);
        if (!"status".equals(arg) && !"list".equals(arg) && !runVerify) {
            AL.info("Usage: .tools [status|list|verify] | .check tools | .update tools | .install tool <rg|fd|jq|7z|zstd|dua|pwsh>");
            return;
        }
        File root = GD.WORKING_DIR != null ? GD.WORKING_DIR : new File(System.getProperty("user.dir"));
        ManagedToolsManager mgr = new ManagedToolsManager(root);
        Map<String, ManagedToolsManager.InstalledToolRecord> manifest = mgr.loadManifest();
        AL.info("[Tools] Platform: " + mgr.getPlatform().id() + " | Bin dir: " + mgr.getBinDir().getAbsolutePath());
        for (ManagedCliTool tool : ManagedCliTool.values()) {
            boolean installed = mgr.isInstalled(tool);
            ManagedToolsManager.InstalledToolRecord rec = manifest.get(tool.id);
            String ver = (rec != null && rec.version != null) ? rec.version : (installed ? "untracked" : "-");
            String hash = (rec != null && rec.sha256 != null && rec.sha256.length() >= 12)
                    ? (" sha256:" + rec.sha256.substring(0, 12)) : "";
            String suffix = "";
            if (runVerify && installed) {
                ManagedToolsManager.SmokeTestResult smoke = mgr.runSmokeTest(tool, 10);
                suffix = " | verify=" + (smoke.success ? ("OK (" + smoke.firstLine + ")") : ("FAIL (exit=" + smoke.exitCode + " " + smoke.firstLine + ")"));
            }
            AL.info("  " + tool.id + " (" + tool.displayName + "): "
                    + (installed ? ("INSTALLED " + ver + hash + " -> " + mgr.getBinaryFile(tool).getAbsolutePath()) : "not installed")
                    + (tool.defaultEnabled ? "" : " [opt-in]")
                    + suffix);
        }
    }


}
