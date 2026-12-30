/*
 * Copyright (c) 2022-2023 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.utils.terminal;

import com.osiris.autoplug.client.tasks.updater.tools.ManagedToolsManager;
import com.osiris.autoplug.client.utils.io.AsyncReader;
import com.osiris.jlib.logger.AL;
import org.jline.utils.OSUtils;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

public class AsyncTerminal implements AutoCloseable {
    public Process process;
    public AsyncReader readerLines;
    public AsyncReader readerErrLines;
    public OutputStream out;

    public AsyncTerminal(File workingDir, Consumer<String> onLineReceived,
                         Consumer<String> onErrorLineReceived, String... commands) throws IOException {
        if (workingDir == null) workingDir = new File(System.getProperty("user.dir"));
        Process p;
        if (OSUtils.IS_WINDOWS) {
            File managedPwsh = ManagedToolsManager.findManagedPwshBinary(workingDir, true);
            p = null;
            if (managedPwsh != null) {
                try {
                    p = startWithManagedToolsPath(workingDir, managedPwsh.getAbsolutePath(), "-NoLogo");
                    if (!p.isAlive()) p = null;
                } catch (Exception ignored) {
                    p = null;
                }
            }
            if (p == null) {
                try {  // Try powershell first, use cmd as fallback
                    p = startWithManagedToolsPath(workingDir, "powershell");
                    if (!p.isAlive()) throw new Exception();
                } catch (Exception e) {
                    p = startWithManagedToolsPath(workingDir, "cmd");
                }
            }
        } else { // Unix based system, like Linux, Mac etc...
            try {  // Try bash first, use sh as fallback
                p = startWithManagedToolsPath(workingDir, "/bin/bash");
                if (!p.isAlive()) throw new Exception();
            } catch (Exception e) {
                p = startWithManagedToolsPath(workingDir, "/bin/sh");
            }
        }
        this.process = p;
        InputStream in = process.getInputStream();
        InputStream inErr = process.getErrorStream();
        this.out = process.getOutputStream();
        this.readerLines = new AsyncReader(in, onLineReceived);
        this.readerErrLines = new AsyncReader(inErr, onErrorLineReceived);
        sendCommands(commands);
    }

    public void sendCommands(String... commands) {
        try{
            if (commands != null)
                for (String command :
                        commands) {
                    out.write((command + "\n").getBytes(StandardCharsets.UTF_8));
                    out.flush();
                }
        } catch (Exception e) {
            AL.warn(e);
        }
    }

    @Override
    public void close() {
        process.destroy();
        process.destroyForcibly();
    }

    private static Process startWithManagedToolsPath(File workingDir, String... command) throws IOException {
        ProcessBuilder pb = new ProcessBuilder(command).directory(workingDir);
        ManagedToolsManager.prependManagedToolsToPath(pb.environment(), workingDir);
        return pb.start();
    }
}
