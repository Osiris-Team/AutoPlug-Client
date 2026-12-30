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

        ConSystemConsoleReceive.ParsedIncomingCommand manual =
                ConSystemConsoleReceive.parseIncomingLine("ls -la /srv/minecraft");
        assertFalse(manual.confirmedAutomated);
        assertEquals("ls -la /srv/minecraft", manual.command);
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
}
