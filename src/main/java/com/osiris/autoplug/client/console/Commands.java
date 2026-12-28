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
                    AL.info("");
                    AL.info("Update checking commands: (note that all the checks below");
                    AL.info("ignore the cool-down and behave according to the selected profile)");
                    AL.info(".check | Checks for AutoPlug updates (.c)");
                    AL.info(".check java | Checks for Java updates (.cj)");
                    AL.info(".check server | Checks for server updates (.cs)");
                    AL.info(".check plugins | Checks for plugins updates (.cp)");
                    AL.info(".check plugin <name> | Checks for updates for a specific plugin");
                    AL.info(".check mods | Checks for mods updates (.cm)");
                    AL.info(".check mod <name> | Checks for updates for a specific mod");
                    AL.info(".check datapacks | Checks for datapacks updates (.cd)");
                    AL.info("");
                    AL.info("Direct update commands (download and install immediately):");
                    AL.info(".update self (.uself) | .update java (.ujava) | .update server (.userver)");
                    AL.info(".update plugins (.uplugins) | .update plugin <name> (.uplugin <name>)");
                    AL.info(".update mods (.umods) | .update mod <name> (.umod <name>) | .update datapacks (.udatapacks)");
                    AL.info(".mupdate | Installs downloaded plugin jars from ./autoplug/downloads into ./plugins");
                    AL.info("");
                    AL.info("Security scanner commands:");
                    AL.info(".scan (.sc) | Scans the current working directory for potentially malicious jar files");
                    AL.info(".scan plugins (.scp) | Scans the ./plugins folder for potentially malicious jar files");
                    AL.info(".scan <folder-path> (.sc <folder-path>) | Scans the provided folder for malicious jar files");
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
                    AL.info("Main connection: connected=" + Main.CON.isConnected() + " user/staff active=" + Main.CON.isUserActive.get());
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

        int applied = 0;
        for (MinecraftPlugin dlPl : downloaded) {
            if (dlPl.getName() == null) continue;
            File src = new File(dlPl.getInstallationPath());
            if (!src.isFile()) continue;
            MinecraftPlugin old = existingByName.get(dlPl.getName().toLowerCase(java.util.Locale.ROOT));
            if (old != null) {
                File oldFile = new File(old.getInstallationPath());
                if (oldFile.isFile()) oldFile.delete();
            }
            File dest = new File(pluginsDir, src.getName());
            Files.move(src.toPath(), dest.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            applied++;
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


}
