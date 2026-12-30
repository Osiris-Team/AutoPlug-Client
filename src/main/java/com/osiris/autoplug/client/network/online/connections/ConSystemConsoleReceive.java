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
     * When enabled, confirmed automated commands from AutoPlug-Web are omitted completely from the regular
     * AutoPlug/Server console (no {@code AL} log output) while still executing and logging normally in the
     * System Console ({@code system-latest.log}).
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
        String clean = rawLine;
        while (clean.endsWith("\r") || clean.endsWith("\n")) {
            clean = clean.substring(0, clean.length() - 1);
        }
        if (clean.endsWith(AUTOMATED_CMD_TAG)) {
            String stripped = clean.substring(0, clean.length() - AUTOMATED_CMD_TAG.length());
            return new ParsedIncomingCommand(stripped, true);
        }
        return new ParsedIncomingCommand(clean, false);
    }

    static boolean shouldLogToRegularConsole(ParsedIncomingCommand parsed) {
        return !(parsed.confirmedAutomated && hideAutomatedSystemCommands);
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
        this.disabledInConfig = !enabled;
        if (!enabled) {
            AL.debug(this.getClass(), "Connection '" + this.getClass().getSimpleName() + "' not connected, because not enabled in the web-config.");
            return false;
        }
        super.open();
        AL.debug(this.getClass(), "Connection '" + this.getClass().getSimpleName() + "' connected.");
        return true;
    }

    static final long TERMINAL_READY_WAIT_MS = 5_000L;

    static boolean dispatchToSystemTerminal(String command, long waitTimeoutMs) {
        long deadline = System.currentTimeMillis() + Math.max(0L, waitTimeoutMs);
        while (true) {
            com.osiris.autoplug.client.utils.terminal.AsyncTerminal term = ConSystemConsoleSend.asyncTerminal;
            if (term != null && (term.process == null || term.process.isAlive())) {
                term.sendCommands(command);
                return true;
            }
            if (System.currentTimeMillis() >= deadline) {
                return false;
            }
            try {
                Thread.sleep(25L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    @Override
    protected void initConnectionPipeline(SocketChannel ch) {
        ch.pipeline().addLast(new LineBasedFrameDecoder(65536));
        ch.pipeline().addLast(new StringDecoder(StandardCharsets.UTF_8));
        ch.pipeline().addLast(new SimpleChannelInboundHandler<String>() {
            @Override
            protected void channelRead0(ChannelHandlerContext ctx, String line) {
                ParsedIncomingCommand parsed = parseIncomingLine(line);
                // When hideAutomatedSystemCommands is active, emit NOTHING to AL (not even AL.debug, because
                // AL.debug always fires AL.actionsOnMessageEvent into the Web AutoPlug Console and prints when debug=true).
                // The command still runs and logs normally inside the System Console (system-latest.log + Web S-Console).
                if (shouldLogToRegularConsole(parsed)) {
                    AL.info("Received Web-Command for S-Console: " + parsed.command);
                }
                // Dispatch off Netty EventLoop and wait briefly if ConSystemConsoleSend is still spawning the shell process
                DefaultConnection.exec.submit(() -> {
                    if (!dispatchToSystemTerminal(parsed.command, TERMINAL_READY_WAIT_MS)) {
                        safeWarn("Failed to execute '" + parsed.command
                                + "' because there is no system terminal active.", null);
                    }
                });
            }
        });
    }

}