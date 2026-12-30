package com.osiris.autoplug.client.network.online.connections;

import com.osiris.autoplug.client.configs.LoggerConfig;
import com.osiris.autoplug.client.configs.WebConfig;
import com.osiris.autoplug.client.network.online.DefaultConnection;
import com.osiris.autoplug.client.utils.GD;
import com.osiris.jlib.events.MessageEvent;
import com.osiris.jlib.logger.AL;
import com.osiris.jlib.logger.Message;
import com.osiris.jlib.logger.MessageFormatter;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class ConAutoPlugConsoleSend extends DefaultConnection {
    private static final int INITIAL_TAIL_MAX_LINES = 80;
    private static final int INITIAL_TAIL_MAX_BYTES = 64 * 1024;
    private static volatile Channel staticChannel;

    public static boolean isDebug;
    static {
        try {
            isDebug = new LoggerConfig().debug.asBoolean();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public ConAutoPlugConsoleSend() { super((byte) 2); }

    public static final MessageEvent<Message> onMessageEvent = message -> {
        if (message == null || (message.getType() == Message.Type.DEBUG && !isDebug)) return;
        try { send(MessageFormatter.formatForAnsiConsole(message)); }
        catch (Exception e) { AL.warn("Failed to send message!", e); }
    };

    public static void send(String message) {
        try {
            Channel ch = staticChannel;
            if (message != null && ch != null && ch.isActive()) {
                String finalMsg = message.contains(System.lineSeparator()) ? message : message + "\n";
                ByteBuf buf = ch.alloc().buffer();
                buf.writeCharSequence(finalMsg, StandardCharsets.UTF_8);
                ch.writeAndFlush(buf).addListener(io.netty.channel.ChannelFutureListener.CLOSE_ON_FAILURE);
            }
        } catch (Exception ignored) {
            // Never log via AL.warn here because onMessageEvent would recurse infinitely
        }
    }

    /**
     * Reads up to the last {@code maxLines} lines from the trailing {@code maxBytes} of {@code file}
     * without loading large log files into memory.
     */
    static List<String> readTailLines(File file, int maxLines, int maxBytes) {
        if (file == null || !file.isFile() || !file.canRead() || maxLines <= 0 || maxBytes <= 0) {
            return Collections.emptyList();
        }
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            long len = raf.length();
            if (len <= 0) return Collections.emptyList();
            long startPos = Math.max(0L, len - maxBytes);
            int toRead = (int) (len - startPos);
            raf.seek(startPos);
            byte[] buf = new byte[toRead];
            raf.readFully(buf);
            String chunk = new String(buf, StandardCharsets.UTF_8);
            String[] split = chunk.split("\\r?\\n", -1);
            int firstIdx = (startPos > 0L && split.length > 1) ? 1 : 0; // Skip potentially truncated first line
            int endIdx = split.length;
            while (endIdx > firstIdx && split[endIdx - 1].isEmpty()) {
                endIdx--;
            }
            int from = Math.max(firstIdx, endIdx - maxLines);
            List<String> lines = new ArrayList<>(Math.max(0, endIdx - from));
            for (int i = from; i < endIdx; i++) {
                lines.add(split[i]);
            }
            return lines;
        } catch (Exception ignored) {
            return Collections.emptyList();
        }
    }

    private void sendInitialRecentLogTail() {
        List<String> recent = readTailLines(GD.FILE_OUT, INITIAL_TAIL_MAX_LINES, INITIAL_TAIL_MAX_BYTES);
        if (recent.isEmpty()) {
            recent = readTailLines(GD.AP_LATEST_LOG, INITIAL_TAIL_MAX_LINES, INITIAL_TAIL_MAX_BYTES);
        }
        if (recent.isEmpty()) return;
        Channel ch = staticChannel;
        if (ch == null || !ch.isActive()) return;
        StringBuilder batch = new StringBuilder(recent.size() * 64);
        for (String line : recent) {
            batch.append(line).append('\n');
        }
        ByteBuf buf = ch.alloc().buffer();
        buf.writeCharSequence(batch, StandardCharsets.UTF_8);
        ch.writeAndFlush(buf);
    }

    @Override
    public boolean open() throws Exception {
        boolean enabled;
        synchronized (DefaultConnection.CONFIG_IO_LOCK) {
            enabled = new WebConfig().online_console.asBoolean();
        }
        this.disabledInConfig = !enabled;
        if (!enabled) return false;
        super.open();
        staticChannel = this.channel;
        sendInitialRecentLogTail();
        if (!AL.actionsOnMessageEvent.contains(onMessageEvent)) AL.actionsOnMessageEvent.add(onMessageEvent);
        return true;
    }

    @Override
    public void close() {
        try { AL.actionsOnMessageEvent.remove(onMessageEvent); } catch (Exception ignored) {}
        if (staticChannel == this.channel) staticChannel = null;
        super.close();
    }
}