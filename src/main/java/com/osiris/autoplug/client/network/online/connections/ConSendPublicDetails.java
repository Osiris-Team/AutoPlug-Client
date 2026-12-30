/*
 * Copyright (c) 2021-2023 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.network.online.connections;

import com.osiris.autoplug.client.Server;
import com.osiris.autoplug.client.configs.WebConfig;
import com.osiris.autoplug.client.network.online.DefaultConnection;
import com.osiris.autoplug.client.network.online.NettyUtils;
import com.osiris.autoplug.client.utils.GD;
import com.osiris.autoplug.client.utils.MineStat;
import com.osiris.jlib.logger.AL;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;

import java.io.FileInputStream;
import java.util.Properties;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;


/**
 * Sends public details to AutoPlug-Web like
 * if the server is running/online, or the player count.
 * This connection should always stay active.
 */
public class ConSendPublicDetails extends DefaultConnection {
    public String host = "127.0.0.1"; // instead of localhost, use directly the resolved loop-back address
    public int port = 0;
    public boolean isRunning;
    public MineStat mineStat;
    public String version;
    public int currentPlayers;
    public int maxPlayers;

    public ConSendPublicDetails() {
        super((byte) 4);  // Each connection has its own auth_id.
        this.isReconnectAllowedWhenUserIsOffline = true; // Permanent connection: stays online even when no panel user is active
    }

    @Override
    public boolean open() throws Exception {
        boolean enabled;
        String configuredHost;
        String configuredPortStr;
        synchronized (DefaultConnection.CONFIG_IO_LOCK) {
            WebConfig webConfig = new WebConfig();
            enabled = webConfig.send_public_details.asBoolean();
            configuredHost = webConfig.send_server_status_ip.asString();
            configuredPortStr = webConfig.send_server_status_port.asString();
            if (enabled && configuredPortStr == null) {
                try {
                    String portAsString = null;
                    try (FileInputStream fis = new FileInputStream(GD.WORKING_DIR + "/server.properties")) {
                        Properties properties = new Properties();
                        properties.load(fis);
                        portAsString = properties.getProperty("server-port");
                    } catch (Exception ignored) {
                    }
                    if (portAsString != null) {
                        port = webConfig.send_server_status_port.setDefValues(portAsString).asInt();
                        webConfig.lockFile();
                        webConfig.save();
                        webConfig.unlockFile();
                    } else {
                        throw new Exception("Failed to find the servers' port! Please set it manually inside the '/autoplug/web-config.yml'.");
                    }
                } catch (Exception e) {
                    AL.warn(e);
                }
            } else if (enabled) {
                port = webConfig.send_server_status_port.asInt();
            }
        }
        this.disabledInConfig = !enabled;
        if (enabled) {
            super.open();
            host = configuredHost;

            final Channel activeChannel = this.channel;
            final AtomicBoolean probing = new AtomicBoolean(false);
            // Offload blocking MineStat TCP probe off Netty's shared EventLoop so console/heartbeat never stall
            ScheduledFuture<?> task = activeChannel.eventLoop().scheduleAtFixedRate(() -> {
                if (!activeChannel.isActive()) return;
                if (!probing.compareAndSet(false, true)) return;
                DefaultConnection.exec.submit(() -> {
                    try {
                        if (!activeChannel.isActive()) return;
                        MineStat stat = new MineStat(host, port);
                        mineStat = stat;
                        isRunning = Server.isRunning();
                        String ver = stat.getVersion();
                        version = (ver != null) ? ver.replaceAll("[a-zA-Z]", "").trim() : "-";
                        currentPlayers = stat.getCurrentPlayers();
                        maxPlayers = stat.getMaximumPlayers();

                        if (!activeChannel.isActive()) return;
                        ByteBuf dos = activeChannel.alloc().buffer();
                        dos.writeBoolean(isRunning);
                        NettyUtils.writeUTF(dos, version);
                        dos.writeInt(currentPlayers);
                        dos.writeInt(maxPlayers);
                        activeChannel.writeAndFlush(dos).addListener(io.netty.channel.ChannelFutureListener.CLOSE_ON_FAILURE);
                    } catch (Exception e) {
                        AL.debug(ConSendPublicDetails.class, "Public details tick failed: " + e.getMessage());
                    } finally {
                        probing.set(false);
                    }
                });
            }, 0, 5, TimeUnit.SECONDS);
            activeChannel.closeFuture().addListener(f -> task.cancel(false));

            AL.debug(this.getClass(), "Connection '" + this.getClass().getSimpleName() + "' connected.");
            return true;
        } else {
            AL.debug(this.getClass(), "Connection '" + this.getClass().getSimpleName() + "' not connected, because not enabled in the web-config.");
            return false;
        }
    }
}