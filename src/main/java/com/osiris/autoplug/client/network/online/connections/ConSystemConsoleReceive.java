package com.osiris.autoplug.client.network.online.connections;

import com.osiris.autoplug.client.configs.WebConfig;
import com.osiris.autoplug.client.network.online.DefaultConnection;
import com.osiris.jlib.logger.AL;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.socket.SocketChannel;
import io.netty.handler.codec.LineBasedFrameDecoder;
import io.netty.handler.codec.string.StringDecoder;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class ConSystemConsoleReceive extends DefaultConnection {

    /**
     * Wire suffix attached exclusively by AutoPlug-Web's server-side automation ({@code ConSystemUserInput.sendAutomatedCommand})
     * and stripped server-side from manual user console inputs.
     */
    public static final String AUTOMATED_CMD_TAG = " #AP_SYS_AUTO";

    /**
     * Client-side toggle mirrored from {@code web.yml -> online-system-console-hide-automated} (default {@code true}).
     * When enabled, confirmed automated commands from AutoPlug-Web are omitted from the regular AutoPlug/Server console
     * (logged only at debug level) while still executing and logging normally in the System Console ({@code system-latest.log}).
     */
    public static volatile boolean hideAutomatedSystemCommands = true;

    public static final class ParsedIncomingCommand {
        public final String command;
        public final boolean confirmedAutomated;

        public ParsedIncomingCommand(String command, boolean confirmedAutomated) {
            this.command = command;
            this.confirmedAutomated = confirmedAutomated;
        }
    }

    public static ParsedIncomingCommand parseIncomingLine(String rawLine) {
        if (rawLine == null) {
            return new ParsedIncomingCommand("", false);
        }
        if (rawLine.endsWith(AUTOMATED_CMD_TAG)) {
            String stripped = rawLine.substring(0, rawLine.length() - AUTOMATED_CMD_TAG.length());
            return new ParsedIncomingCommand(stripped, true);
        }
        return new ParsedIncomingCommand(rawLine, false);
    }

    public ConSystemConsoleReceive() {
        super((byte) 8);
    }

    @Override
    public boolean open() throws Exception {
        boolean enabled;
        boolean hideAutomated;
        synchronized (DefaultConnection.CONFIG_IO_LOCK) {
            WebConfig cfg = new WebConfig();
            enabled = cfg.online_system_console.asBoolean();
            hideAutomated = cfg.online_system_console_hide_automated.asBoolean();
        }
        hideAutomatedSystemCommands = hideAutomated;
        if (!enabled) {
            AL.debug(this.getClass(), "Connection '" + this.getClass().getSimpleName() + "' not connected, because not enabled in the web-config.");
            return false;
        }
        super.open();
        AL.debug(this.getClass(), "Connection '" + this.getClass().getSimpleName() + "' connected.");
        return true;
    }

    @Override
    protected void initConnectionPipeline(SocketChannel ch) {
        ch.pipeline().addLast(new LineBasedFrameDecoder(65536));
        ch.pipeline().addLast(new StringDecoder(StandardCharsets.UTF_8));
        ch.pipeline().addLast(new SimpleChannelInboundHandler<String>() {
            @Override
            protected void channelRead0(ChannelHandlerContext ctx, String line) {
                ParsedIncomingCommand parsed = parseIncomingLine(line);
                if (parsed.confirmedAutomated && hideAutomatedSystemCommands) {
                    AL.debug(ConSystemConsoleReceive.class, "Received automated Web-Command for S-Console: " + parsed.command);
                } else {
                    AL.info("Received Web-Command for S-Console: " + parsed.command);
                }
                if (ConSystemConsoleSend.asyncTerminal == null) {
                    AL.warn("Failed to execute '" + parsed.command
                            + "' because there is no system terminal active.");
                    return;
                }
                DefaultConnection.exec.submit(() ->
                        ConSystemConsoleSend.asyncTerminal.sendCommands(parsed.command));
            }
        });
    }

}