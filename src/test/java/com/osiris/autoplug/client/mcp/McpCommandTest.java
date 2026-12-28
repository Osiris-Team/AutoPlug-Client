package com.osiris.autoplug.client.mcp;

import com.osiris.autoplug.client.console.Commands;
import com.osiris.jlib.logger.AL;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.io.PrintWriter;
import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.*;

class McpCommandTest {

    @BeforeAll
    static void initLogFileWriter() {
        try {
            Class<?> lfw = Class.forName("com.osiris.jlib.logger.LogFileWriter");
            java.lang.reflect.Field bw = lfw.getDeclaredField("BUFFERED_WRITER");
            bw.setAccessible(true);
            if (bw.get(null) == null) {
                bw.set(null, new java.io.BufferedWriter(new java.io.StringWriter()));
            }
        } catch (Exception ignored) {}
    }

    @BeforeAll
    static void initLogger() {
        try {
            Field f = AL.class.getField("STRIPPED_OUT");
            if (f.get(null) == null) {
                f.set(null, new PrintWriter(new OutputStream() {
                    @Override
                    public void write(int b) {}
                }));
            }
        } catch (Exception ignored) {
            try {
                Field f = AL.class.getDeclaredField("STRIPPED_OUT");
                f.setAccessible(true);
                if (f.get(null) == null) {
                    f.set(null, new PrintWriter(new OutputStream() {
                        @Override
                        public void write(int b) {}
                    }));
                }
            } catch (Exception ignored2) {}
        }
    }

    @Test
    void handlesMcpOperatorCommandsSafely() {
        AutoPlugClientMcpBridge bridge = AutoPlugClientMcpBridge.getShared();
        bridge.setPaused(false);

        assertTrue(Commands.execute(".mcp status"));
        assertTrue(Commands.execute(".mcp pause"));
        assertTrue(bridge.isPaused());

        assertTrue(Commands.execute(".mcp resume"));
        assertFalse(bridge.isPaused());

        assertTrue(Commands.execute(".mcp audit"));
        assertTrue(Commands.execute(".mcp unknown-subcmd"));
        assertTrue(Commands.execute(".mcp stop"));
    }
}
