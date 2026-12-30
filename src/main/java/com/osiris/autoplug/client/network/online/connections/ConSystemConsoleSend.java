package com.osiris.autoplug.client.network.online.connections;

import com.osiris.autoplug.client.configs.WebConfig;
import com.osiris.autoplug.client.network.online.DefaultConnection;
import com.osiris.autoplug.client.utils.GD;
import com.osiris.autoplug.client.utils.terminal.AsyncTerminal;
import com.osiris.jlib.logger.AL;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import org.jetbrains.annotations.NotNull;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.Locale;

public class ConSystemConsoleSend extends DefaultConnection {
    private static final int MAX_ROTATED_SYSTEM_LOGS = 15;
    public static volatile AsyncTerminal asyncTerminal;
    public static volatile BufferedWriter asyncTerminalLogWriter;

    private static volatile Channel staticChannel;

    public ConSystemConsoleSend() {
        super((byte) 7);
    }

    public static void send(@NotNull String message) {
        try {
            if (asyncTerminalLogWriter != null) {
                try{
                    asyncTerminalLogWriter.write(message + "\n");
                    asyncTerminalLogWriter.flush();
                } catch (IOException e) {
                    if(e.getMessage().contains("close")); // Stream already closed
                    else throw e;
                }

            }
        } catch (Exception e) {
            AL.warn("Failed to write to " + GD.SYSTEM_LATEST_LOG, e);
        }

        try {
            Channel ch = staticChannel;
            if (ch != null && ch.isActive()) {
                String finalMsg = message.contains(System.lineSeparator()) ? message : message + "\n";
                ByteBuf buf = ch.alloc().buffer();
                buf.writeCharSequence(finalMsg, StandardCharsets.UTF_8);
                ch.writeAndFlush(buf).addListener(io.netty.channel.ChannelFutureListener.CLOSE_ON_FAILURE);
            }
        } catch (Exception ignored) { }
    }

    @Override
    public boolean open() throws Exception {
        boolean enabled;
        synchronized (DefaultConnection.CONFIG_IO_LOCK) {
            enabled = new WebConfig().online_system_console.asBoolean();
        }
        this.disabledInConfig = !enabled;
        if (!enabled) {
            AL.debug(this.getClass(), "Connection '" + this.getClass().getSimpleName() + "' not connected, because not enabled in the web-config.");
            return false;
        }

        if (asyncTerminal != null) {
            try { asyncTerminal.close(); } catch (Exception ignored) { }
            asyncTerminal = null;
        }
        if (asyncTerminalLogWriter != null) {
            try { asyncTerminalLogWriter.close(); } catch (Exception ignored) { }
            asyncTerminalLogWriter = null;
        }
        rotatePreviousSystemLog(GD.SYSTEM_LATEST_LOG, MAX_ROTATED_SYSTEM_LOGS);
        GD.SYSTEM_LATEST_LOG.getParentFile().mkdirs();
        GD.SYSTEM_LATEST_LOG.createNewFile();
        BufferedWriter writer = new BufferedWriter(new FileWriter(GD.SYSTEM_LATEST_LOG));
        asyncTerminalLogWriter = writer;
        // Start AsyncTerminal BEFORE authenticating with AutoPlug-Web so an immediate command
        // arriving on ConSystemConsoleReceive (e.g. File Manager probe) never hits asyncTerminal == null.
        AsyncTerminal term = new AsyncTerminal(null, ConSystemConsoleSend::send, ConSystemConsoleSend::send);
        asyncTerminal = term;

        try {
            super.open();
            staticChannel = this.channel;
        } catch (Exception e) {
            if (asyncTerminal == term) asyncTerminal = null;
            try { term.close(); } catch (Exception ignored) { }
            if (asyncTerminalLogWriter == writer) asyncTerminalLogWriter = null;
            try { writer.close(); } catch (Exception ignored) { }
            throw e;
        }

        send("Connected to AutoPlug-Web at " + new Date());
        send("Current working directory: " + GD.WORKING_DIR);

        AL.debug(this.getClass(), "Connection '" + this.getClass().getSimpleName() + "' connected.");
        return true;
    }

    /**
     * Archives the previous non-empty {@code system-latest.log} into {@code system-YYYY-MM-DD_HH-mm-ss.log}
     * so AutoPlug-Web's S-Console can lazily scroll back into earlier sessions, pruning archives beyond {@code maxKeep}.
     */
    static void rotatePreviousSystemLog(File latestLog, int maxKeep) {
        if (latestLog == null || !latestLog.exists()) return;
        File dir = latestLog.getParentFile();
        if (latestLog.length() > 0 && dir != null) {
            String stamp = new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.ROOT)
                    .format(new Date(latestLog.lastModified() > 0 ? latestLog.lastModified() : System.currentTimeMillis()));
            File archived = new File(dir, "system-" + stamp + ".log");
            int suffix = 1;
            while (archived.exists()) {
                archived = new File(dir, "system-" + stamp + "-" + suffix++ + ".log");
            }
            if (!latestLog.renameTo(archived)) {
                latestLog.delete();
            }
            File[] rotated = dir.listFiles((d, name) -> {
                String lower = name.toLowerCase(Locale.ROOT);
                return lower.startsWith("system-") && lower.endsWith(".log") && !lower.equals("system-latest.log");
            });
            if (rotated != null && rotated.length > maxKeep) {
                Arrays.sort(rotated, Comparator.comparingLong(File::lastModified).reversed());
                for (int i = maxKeep; i < rotated.length; i++) {
                    rotated[i].delete();
                }
            }
        } else {
            latestLog.delete();
        }
    }

    @Override
    public void close() {
        if (staticChannel == this.channel) staticChannel = null;
        AsyncTerminal term = asyncTerminal;
        asyncTerminal = null;
        try { if (term != null) term.close(); } catch (Exception ignored) { }
        BufferedWriter writer = asyncTerminalLogWriter;
        asyncTerminalLogWriter = null;
        try { if (writer != null) writer.close(); } catch (Exception ignored) { }
        super.close();
    }
}