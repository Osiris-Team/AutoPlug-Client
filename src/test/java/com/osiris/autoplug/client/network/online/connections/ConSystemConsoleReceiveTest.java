/*
 * Copyright (c) 2021-2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.network.online.connections;

import com.osiris.autoplug.client.configs.WebConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ConSystemConsoleReceiveTest {

    @TempDir
    Path tempDir;

    private String originalUserDir;
    private boolean originalHideSetting;

    @BeforeEach
    void setUp() {
        originalUserDir = System.getProperty("user.dir");
        originalHideSetting = ConSystemConsoleReceive.hideAutomatedSystemCommands;
    }

    @AfterEach
    void tearDown() {
        if (originalUserDir != null) {
            System.setProperty("user.dir", originalUserDir);
        }
        ConSystemConsoleReceive.hideAutomatedSystemCommands = originalHideSetting;
    }

    @Test
    void parsesAndStripsConfirmedAutomatedWebCommandTag() {
        ConSystemConsoleReceive.ParsedIncomingCommand auto =
                ConSystemConsoleReceive.parseIncomingLine("echo 'AP_FM_PROBE_BEGIN_abc' #AP_SYS_AUTO");
        assertTrue(auto.confirmedAutomated);
        assertEquals("echo 'AP_FM_PROBE_BEGIN_abc'", auto.command);

        ConSystemConsoleReceive.ParsedIncomingCommand autoCr =
                ConSystemConsoleReceive.parseIncomingLine("echo hi #AP_SYS_AUTO\r");
        assertTrue(autoCr.confirmedAutomated);
        assertEquals("echo hi", autoCr.command);

        ConSystemConsoleReceive.ParsedIncomingCommand manual =
                ConSystemConsoleReceive.parseIncomingLine("ls -la /srv/minecraft");
        assertFalse(manual.confirmedAutomated);
        assertEquals("ls -la /srv/minecraft", manual.command);

        ConSystemConsoleReceive.hideAutomatedSystemCommands = true;
        assertFalse(ConSystemConsoleReceive.shouldLogToRegularConsole(auto),
                "Confirmed automated commands must be completely omitted from regular AutoPlug console when toggle is active");
        assertTrue(ConSystemConsoleReceive.shouldLogToRegularConsole(manual),
                "Manual user commands must always be logged in regular AutoPlug console");

        ConSystemConsoleReceive.hideAutomatedSystemCommands = false;
        assertTrue(ConSystemConsoleReceive.shouldLogToRegularConsole(auto),
                "Confirmed automated commands must be logged again when user disables the toggle");
    }

    @Test
    void webConfigHideAutomatedToggleDefaultsTrueAndSyncsRuntimeFlag() throws Exception {
        System.setProperty("user.dir", tempDir.toAbsolutePath().toString());
        WebConfig cfg = new WebConfig();
        assertTrue(cfg.online_system_console_hide_automated.asBoolean(),
                "online-system-console-hide-automated must default to true");
        assertTrue(ConSystemConsoleReceive.hideAutomatedSystemCommands);

        cfg.lockFile();
        cfg.online_system_console_hide_automated.setValues("false");
        cfg.save();
        cfg.unlockFile();

        WebConfig reloaded = new WebConfig();
        assertFalse(reloaded.online_system_console_hide_automated.asBoolean());
        assertFalse(ConSystemConsoleReceive.hideAutomatedSystemCommands);
    }

    @Test
    void waitsBrieflyForAsyncTerminalStartupInsteadOfDroppingEarlyProbeCommand() throws Exception {
        // Reproduces exact AP-TEST-SERVER-LIVE 21:49:37 race where AutoPlug-Web sent AP_FM_PROBE_BEGIN on
        // ConSystemConsoleReceive (type 8) ~50ms before ConSystemConsoleSend (type 7) finished spawning PowerShell.
        com.osiris.autoplug.client.utils.terminal.AsyncTerminal prev = ConSystemConsoleSend.asyncTerminal;
        java.util.List<String> receivedOutput = new java.util.concurrent.CopyOnWriteArrayList<>();
        com.osiris.autoplug.client.utils.terminal.AsyncTerminal spawned = null;
        try {
            ConSystemConsoleSend.asyncTerminal = null;

            // Command arrives while asyncTerminal is still null; 120ms later ConSystemConsoleSend finishes spawning shell
            final java.util.concurrent.atomic.AtomicReference<com.osiris.autoplug.client.utils.terminal.AsyncTerminal> ref =
                    new java.util.concurrent.atomic.AtomicReference<>();
            Thread spawner = new Thread(() -> {
                try {
                    Thread.sleep(120L);
                    com.osiris.autoplug.client.utils.terminal.AsyncTerminal t =
                            new com.osiris.autoplug.client.utils.terminal.AsyncTerminal(
                                    null, receivedOutput::add, receivedOutput::add);
                    ref.set(t);
                    ConSystemConsoleSend.asyncTerminal = t;
                } catch (Exception ignored) {
                }
            });
            spawner.start();

            boolean dispatched = ConSystemConsoleReceive.dispatchToSystemTerminal("echo AP_RACE_OK_42", 4_000L);
            spawner.join(3_000L);
            spawned = ref.get();
            assertTrue(dispatched, "Early command arriving during shell startup must wait and dispatch cleanly");
            assertNotNull(spawned);

            long deadline = System.currentTimeMillis() + 5_000L;
            boolean sawMarker = false;
            while (System.currentTimeMillis() < deadline) {
                for (String line : receivedOutput) {
                    if (line != null && line.contains("AP_RACE_OK_42")) {
                        sawMarker = true;
                        break;
                    }
                }
                if (sawMarker) break;
                Thread.sleep(30L);
            }
            assertTrue(sawMarker, "Dispatched command must actually execute in AsyncTerminal, output=" + receivedOutput);

            // When no terminal ever starts within timeout, dispatch returns false cleanly without hanging
            ConSystemConsoleSend.asyncTerminal = null;
            assertFalse(ConSystemConsoleReceive.dispatchToSystemTerminal("echo nope", 60L));
        } finally {
            if (spawned != null) {
                try { spawned.close(); } catch (Exception ignored) {}
                try {
                    if (spawned.process != null) {
                        spawned.process.waitFor(3, java.util.concurrent.TimeUnit.SECONDS);
                    }
                } catch (Exception ignored) {}
            }
            ConSystemConsoleSend.asyncTerminal = prev;
        }
    }
}
