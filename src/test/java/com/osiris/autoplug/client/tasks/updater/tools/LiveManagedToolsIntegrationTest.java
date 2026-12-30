/*
 * Copyright (c) 2021-2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.tasks.updater.tools;

import com.osiris.autoplug.client.tasks.updater.tools.ManagedCliTool.ArchType;
import com.osiris.autoplug.client.tasks.updater.tools.ManagedCliTool.OsType;
import com.osiris.autoplug.client.tasks.updater.tools.ManagedCliTool.Platform;
import com.osiris.autoplug.client.tasks.updater.tools.ManagedToolsManager.InstalledToolRecord;
import com.osiris.autoplug.client.tasks.updater.tools.ManagedToolsManager.OperationOutcome;
import com.osiris.autoplug.client.tasks.updater.tools.ManagedToolsManager.SmokeTestResult;
import com.osiris.autoplug.client.tasks.updater.tools.ManagedToolsManager.ToolSyncResult;
import com.osiris.autoplug.client.utils.terminal.AsyncTerminal;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Real-world end-to-end integration tests that download actual official static CLI binaries from GitHub Releases,
 * verify cryptographic SHA-256 digests, extract them into {@code autoplug/tools/bin/}, execute real server-admin
 * workloads with every single binary, verify {@link AsyncTerminal} resolves them FIRST on {@code PATH},
 * and (when WSL2 Ubuntu is available on Windows) additionally install and execute real Linux static musl binaries
 * inside WSL2 Ubuntu.
 */
class LiveManagedToolsIntegrationTest {

    @TempDir
    Path tempDir;

    @Test
    void liveInstallExecuteAndResolveViaAsyncTerminalOnCurrentHost() throws Exception {
        Path serverRoot = Files.createDirectories(tempDir.resolve("live-host-server"));
        String envToken = System.getenv("GITHUB_TOKEN");
        ManagedToolsManager mgr = new ManagedToolsManager(
                serverRoot.toFile(),
                Platform.detectCurrent(),
                ManagedToolsManager.DEFAULT_GITHUB_API_BASE,
                envToken != null ? envToken : ""
        );
        Platform host = mgr.getPlatform();

        // 1. Download, SHA-256 verify & install all default tools straight from real GitHub Releases
        List<ManagedCliTool> defaults = Arrays.asList(
                ManagedCliTool.RIPGREP,
                ManagedCliTool.FD,
                ManagedCliTool.JQ,
                ManagedCliTool.SEVEN_ZIP,
                ManagedCliTool.ZSTD,
                ManagedCliTool.DUA
        );
        List<ManagedCliTool> installedTools = new ArrayList<>();
        for (ManagedCliTool tool : defaults) {
            ToolSyncResult res = mgr.syncTool(tool, "AUTOMATIC", true, null);
            if (tool == ManagedCliTool.ZSTD && !host.isWindows()) {
                assertEquals(OperationOutcome.UNSUPPORTED_PLATFORM, res.outcome, res.message);
                continue;
            }
            assertEquals(OperationOutcome.INSTALLED, res.outcome, "Failed installing " + tool.id + ": " + res.message);
            assertNotNull(res.installedFile);
            assertTrue(res.installedFile.isFile() && res.installedFile.length() > 10_000L,
                    "Installed binary too small for " + tool.id);
            assertNotNull(res.sha256);
            assertEquals(64, res.sha256.length());
            installedTools.add(tool);

            // Second sync must be an instant UP_TO_DATE no-op
            ToolSyncResult second = mgr.syncTool(tool, "AUTOMATIC", true, null);
            assertEquals(OperationOutcome.UP_TO_DATE, second.outcome, "Expected UP_TO_DATE for " + tool.id);

            // Smoke check (--version / i)
            SmokeTestResult smoke = mgr.runSmokeTest(tool, 15);
            assertTrue(smoke.success, "Smoke check failed for " + tool.id + ": exit=" + smoke.exitCode + " out=" + smoke.firstLine);
        }

        // Manifest verification
        Map<String, InstalledToolRecord> manifest = mgr.loadManifest();
        for (ManagedCliTool tool : installedTools) {
            assertTrue(manifest.containsKey(tool.id), "Manifest missing " + tool.id);
            assertNotNull(manifest.get(tool.id).version);
            assertEquals(64, manifest.get(tool.id).sha256.length());
        }

        // 2. Execute REAL workloads with every single downloaded binary!
        Path fixtureDir = Files.createDirectories(serverRoot.resolve("fixture-world"));
        Path nestedDir = Files.createDirectories(fixtureDir.resolve("plugins/Essentials"));
        Path propsFile = fixtureDir.resolve("server.properties");
        Path jsonFile = nestedDir.resolve("config.json");
        Path worldFile = nestedDir.resolve("paper-world.yml");
        Files.write(propsFile, "server-port=25565\nonline-mode=true\nmotd=AutoPlug Live Test\n".getBytes(StandardCharsets.UTF_8));
        Files.write(jsonFile, "{\"server\":\"paper\",\"port\":25565,\"plugins\":[\"ViaVersion\",\"LuckPerms\"]}".getBytes(StandardCharsets.UTF_8));
        Files.write(worldFile, "keep-spawn-loaded: true\n".getBytes(StandardCharsets.UTF_8));

        // 2a. ripgrep: real recursive content search
        ProcessOut rgOut = runProcess(serverRoot.toFile(),
                mgr.getBinaryFile(ManagedCliTool.RIPGREP).getAbsolutePath(),
                "-n", "--fixed-strings", "online-mode=true", fixtureDir.toAbsolutePath().toString());
        assertEquals(0, rgOut.exitCode, rgOut.output);
        assertTrue(rgOut.output.contains("server.properties") && rgOut.output.contains("online-mode=true"), rgOut.output);

        // 2b. fd: real recursive file search
        ProcessOut fdOut = runProcess(serverRoot.toFile(),
                mgr.getBinaryFile(ManagedCliTool.FD).getAbsolutePath(),
                "--fixed-strings", "paper-world.yml", fixtureDir.toAbsolutePath().toString());
        assertEquals(0, fdOut.exitCode, fdOut.output);
        assertTrue(fdOut.output.contains("paper-world.yml"), fdOut.output);

        // 2c. jq: real JSON query
        ProcessOut jqOut = runProcess(serverRoot.toFile(),
                mgr.getBinaryFile(ManagedCliTool.JQ).getAbsolutePath(),
                "-r", ".port", jsonFile.toAbsolutePath().toString());
        assertEquals(0, jqOut.exitCode, jqOut.output);
        assertEquals("25565", jqOut.output.trim());

        // 2d. 7-Zip standalone: real compress (.7z & .zip) + integrity test + extract + byte comparison
        File sevenZipBin = mgr.getBinaryFile(ManagedCliTool.SEVEN_ZIP);
        Path out7z = serverRoot.resolve("backup.7z");
        Path outZip = serverRoot.resolve("backup.zip");
        Path extracted = serverRoot.resolve("extracted-check");
        assertEquals(0, runProcess(serverRoot.toFile(), sevenZipBin.getAbsolutePath(),
                "a", "-t7z", "-bd", out7z.toString(), fixtureDir.toString()).exitCode);
        assertEquals(0, runProcess(serverRoot.toFile(), sevenZipBin.getAbsolutePath(),
                "t", "-bd", out7z.toString()).exitCode);
        assertEquals(0, runProcess(serverRoot.toFile(), sevenZipBin.getAbsolutePath(),
                "a", "-tzip", "-bd", outZip.toString(), fixtureDir.toString()).exitCode);
        assertEquals(0, runProcess(serverRoot.toFile(), sevenZipBin.getAbsolutePath(),
                "x", "-y", "-bd", "-o" + extracted.toString(), outZip.toString()).exitCode);
        assertArrayEquals(
                Files.readAllBytes(propsFile),
                Files.readAllBytes(extracted.resolve("fixture-world/server.properties")),
                "7-Zip extracted file content must match byte-for-byte!");

        // 2e. zstd (on Windows where official prebuilt binary exists): real compress + test + decompress
        if (installedTools.contains(ManagedCliTool.ZSTD)) {
            File zstdBin = mgr.getBinaryFile(ManagedCliTool.ZSTD);
            Path zstFile = serverRoot.resolve("server.properties.zst");
            Path restored = serverRoot.resolve("server.properties.restored");
            assertEquals(0, runProcess(serverRoot.toFile(), zstdBin.getAbsolutePath(),
                    "-q", "-f", "-o", zstFile.toString(), propsFile.toString()).exitCode);
            assertEquals(0, runProcess(serverRoot.toFile(), zstdBin.getAbsolutePath(),
                    "-t", "-q", zstFile.toString()).exitCode);
            assertEquals(0, runProcess(serverRoot.toFile(), zstdBin.getAbsolutePath(),
                    "-d", "-q", "-f", "-o", restored.toString(), zstFile.toString()).exitCode);
            assertArrayEquals(Files.readAllBytes(propsFile), Files.readAllBytes(restored));
        }

        // 2f. dua: real parallel disk-usage scan returning exact bytes
        ProcessOut duaOut = runProcess(fixtureDir.toFile(),
                mgr.getBinaryFile(ManagedCliTool.DUA).getAbsolutePath(),
                "--format", "bytes", "aggregate", "--no-total");
        assertEquals(0, duaOut.exitCode, duaOut.output);
        assertTrue(duaOut.output.contains("server.properties") && duaOut.output.contains("plugins"),
                "dua must report fixture entries with exact bytes: " + duaOut.output);

        // 3. REAL AsyncTerminal integration: verify S-Console resolves autoplug/tools/bin FIRST on PATH!
        List<String> lines = new CopyOnWriteArrayList<>();
        CountDownLatch done = new CountDownLatch(1);
        String sentinel = "AP_TOOLS_PATH_TEST_DONE";
        try (AsyncTerminal terminal = new AsyncTerminal(
                serverRoot.toFile(),
                line -> {
                    lines.add(line);
                    if (line.trim().equals(sentinel)) done.countDown();
                },
                lines::add)) {
            if (host.isWindows()) {
                terminal.sendCommands(
                        "foreach($t in @('rg','fd','jq','7z','zstd','dua')){ Write-Output ('RESOLVED:' + $t + '=' + (Get-Command $t -EA SilentlyContinue).Source) }; Write-Output ('AP_TOOLS_PATH_' + 'TEST_DONE')"
                );
            } else {
                terminal.sendCommands(
                        "for t in rg fd jq 7zz dua; do echo \"RESOLVED:$t=$(command -v $t)\"; done; printf '%s%s\\n' 'AP_TOOLS_PATH_' 'TEST_DONE'"
                );
            }
            assertTrue(done.await(20, TimeUnit.SECONDS), "AsyncTerminal did not finish in time; output=" + lines);
        }

        String joined = String.join("\n", lines).toLowerCase(Locale.ROOT).replace('\\', '/');
        String expectedBinPrefix = mgr.getBinDir().getAbsolutePath().toLowerCase(Locale.ROOT).replace('\\', '/');
        for (ManagedCliTool tool : installedTools) {
            String cmdKey = (!host.isWindows() && tool == ManagedCliTool.SEVEN_ZIP) ? "7zz" : tool.id;
            assertTrue(joined.contains("resolved:" + cmdKey + "=" + expectedBinPrefix),
                    "AsyncTerminal must resolve '" + cmdKey + "' from autoplug/tools/bin first! Output:\n" + joined);
        }
    }

    @Test
    void liveInstallLinuxStaticMuslBinariesAndExecuteInsideWsl2Ubuntu() throws Exception {
        Assumptions.assumeTrue(System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win"),
                "WSL2 cross-OS test runs on Windows hosts with WSL2 Ubuntu");
        ProcessOut wslCheck = runProcess(tempDir.toFile(), "wsl.exe", "-d", "Ubuntu", "--", "echo", "WSL_READY");
        Assumptions.assumeTrue(wslCheck.exitCode == 0 && wslCheck.output.contains("WSL_READY"),
                "WSL2 Ubuntu not available; skipping cross-OS Linux static binary execution test");

        // Download & extract REAL Linux x86_64 static musl binaries (rg, fd, jq, 7zzs) right from Windows Java!
        Path linuxSrv = Files.createDirectories(tempDir.resolve("live-linux-cross"));
        String envToken = System.getenv("GITHUB_TOKEN");
        ManagedToolsManager linuxMgr = new ManagedToolsManager(
                linuxSrv.toFile(),
                new Platform(OsType.LINUX, ArchType.X86_64, true),
                ManagedToolsManager.DEFAULT_GITHUB_API_BASE,
                envToken != null ? envToken : ""
        );

        for (ManagedCliTool tool : Arrays.asList(ManagedCliTool.RIPGREP, ManagedCliTool.FD, ManagedCliTool.JQ, ManagedCliTool.SEVEN_ZIP, ManagedCliTool.DUA)) {
            ToolSyncResult res = linuxMgr.syncTool(tool, "AUTOMATIC", true, null);
            assertEquals(OperationOutcome.INSTALLED, res.outcome, "Linux cross-install failed for " + tool.id + ": " + res.message);
            assertNotNull(res.installedFile);
            // Verify ELF magic bytes (7F 45 4C 46)
            byte[] head = Files.readAllBytes(res.installedFile.toPath());
            assertTrue(head.length > 4 && head[0] == 0x7F && head[1] == 'E' && head[2] == 'L' && head[3] == 'F',
                    tool.id + " must be a real Linux ELF binary!");
        }
        // zstd has no official Linux prebuilt binary -> must cleanly report UNSUPPORTED_PLATFORM
        ToolSyncResult zstdLin = linuxMgr.syncTool(ManagedCliTool.ZSTD, "AUTOMATIC", true, null);
        assertEquals(OperationOutcome.UNSUPPORTED_PLATFORM, zstdLin.outcome);

        // Execute EVERY downloaded Linux static binary inside REAL WSL2 Ubuntu (pass script via stdin to avoid Win32 quoting quirks)!
        String wslBinPath = toWslPath(linuxMgr.getBinDir().getAbsolutePath());
        String script = "set -e\n"
                + "T=$(mktemp -d)\n"
                + "trap 'rm -rf \"$T\"' EXIT\n"
                + "cp -r '" + wslBinPath + "' \"$T/bin\"\n"
                + "chmod +x \"$T/bin\"/*\n"
                + "mkdir -p \"$T/work/sub\"\n"
                + "printf 'hello-autoplug-linux\\n' > \"$T/work/sub/test.yml\"\n"
                + "printf '{\"ok\":true,\"n\":42}\\n' > \"$T/work/data.json\"\n"
                + "\"$T/bin/rg\" --version | head -n1\n"
                + "\"$T/bin/rg\" -F 'hello-autoplug-linux' \"$T/work\" | grep -q 'test.yml'\n"
                + "\"$T/bin/fd\" --version | head -n1\n"
                + "\"$T/bin/fd\" -F 'test.yml' \"$T/work\" | grep -q 'test.yml'\n"
                + "\"$T/bin/jq\" --version\n"
                + "test \"$(\"$T/bin/jq\" -r '.n' \"$T/work/data.json\")\" = '42'\n"
                + "\"$T/bin/7zz\" a -t7z -bd \"$T/out.7z\" \"$T/work\" >/dev/null\n"
                + "\"$T/bin/7zz\" t -bd \"$T/out.7z\" >/dev/null\n"
                + "\"$T/bin/dua\" --version\n"
                + "(cd \"$T/work\" && \"$T/bin/dua\" --format bytes aggregate --no-total | grep -q 'data.json')\n"
                + "echo 'ALL_LINUX_STATIC_BINARIES_PASSED'\n";

        ProcessOut exec = runProcessWithStdin(tempDir.toFile(), script, "wsl.exe", "-d", "Ubuntu", "--", "bash", "--noprofile", "--norc", "-s");
        assertEquals(0, exec.exitCode, "WSL2 execution failed:\n" + exec.output);
        assertTrue(exec.output.contains("ALL_LINUX_STATIC_BINARIES_PASSED"), exec.output);
    }

    private static String toWslPath(String windowsPath) {
        String norm = windowsPath.replace('\\', '/');
        if (norm.length() >= 2 && norm.charAt(1) == ':') {
            char drive = Character.toLowerCase(norm.charAt(0));
            return "/mnt/" + drive + norm.substring(2);
        }
        return norm;
    }

    private static final class ProcessOut {
        final int exitCode;
        final String output;

        ProcessOut(int exitCode, String output) {
            this.exitCode = exitCode;
            this.output = output;
        }
    }

    private static ProcessOut runProcess(File workDir, String... cmd) throws IOException, InterruptedException {
        return runProcessWithStdin(workDir, null, cmd);
    }

    private static ProcessOut runProcessWithStdin(File workDir, String stdinText, String... cmd) throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(workDir);
        pb.redirectErrorStream(true);
        Process p = pb.start();
        if (stdinText != null) {
            try (java.io.OutputStream os = p.getOutputStream()) {
                os.write(stdinText.getBytes(StandardCharsets.UTF_8));
                os.flush();
            }
        }
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
            }
        }
        boolean done = p.waitFor(45, TimeUnit.SECONDS);
        if (!done) {
            p.destroyForcibly();
            return new ProcessOut(-1, "TIMEOUT\n" + sb);
        }
        return new ProcessOut(p.exitValue(), sb.toString());
    }
}
