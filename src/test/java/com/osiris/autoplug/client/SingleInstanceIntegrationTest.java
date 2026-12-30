package com.osiris.autoplug.client;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * End-to-end real-subprocess integration tests for AutoPlug-Client's single-instance protection,
 * live OS AutoPlug process diagnostics ({@link SingleInstanceLock#findRunningAutoPlugProcesses()}),
 * concurrent double/quadruple-click startup races, log preservation, hard-crash recovery,
 * self-updater lock handoff, {@code --allow-multiple-instances} bypass, and standalone CLI coexistence.
 */
class SingleInstanceIntegrationTest {

    /**
     * Minimal helper entry point used for deterministic concurrent OS-process lock race tests
     * and self-updater handoff tests.
     */
    public static void main(String[] args) throws Exception {
        String mode = args[0];
        Path dir = Paths.get(args[1]);
        if ("race".equals(mode)) {
            long graceMs = Long.parseLong(args[2]);
            SingleInstanceLock.AcquireResult res = SingleInstanceLock.acquire(dir, graceMs);
            if (!res.isAcquired() || res.lock == null) {
                System.err.print(SingleInstanceLock.formatAlreadyRunningBanner(dir, res));
                SingleInstanceLock.appendDuplicateLaunchLog(dir, res);
                System.out.println("RESULT:ALREADY_RUNNING");
                System.out.flush();
                System.exit(2);
                return;
            }
            System.out.println("RESULT:ACQUIRED:" + res.lock.getPid());
            System.out.flush();
            Thread.sleep(30_000L);
        } else if ("handoff-holder".equals(mode)) {
            long holdMs = Long.parseLong(args[2]);
            SingleInstanceLock.AcquireResult res = SingleInstanceLock.acquireCurrent(dir.toFile());
            if (!res.isAcquired()) {
                System.out.println("HANDOFF_FAIL:" + res.status);
                System.exit(3);
                return;
            }
            System.out.println("HOLDING:" + SingleInstanceLock.currentPid());
            System.out.flush();
            Thread.sleep(holdMs);
            // Mirrors TaskSelfUpdater: release lock right before spawning replacement & exiting
            SingleInstanceLock.releaseCurrent();
            System.out.println("RELEASED");
            System.out.flush();
            Thread.sleep(500L);
        } else if ("dummy-autoplug".equals(mode)) {
            System.out.println("DUMMY_READY:" + SingleInstanceLock.currentPid());
            System.out.flush();
            Thread.sleep(30_000L);
        }
    }

    private static String javaBin() {
        return Paths.get(System.getProperty("java.home"), "bin",
                System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win") ? "java.exe" : "java").toString();
    }

    private static String classpath() {
        return System.getProperty("java.class.path");
    }

    private static void seedMinimalServerConfigs(Path serverDir) throws IOException {
        Path apDir = serverDir.resolve("autoplug");
        Files.createDirectories(apDir);
        Files.write(apDir.resolve("general.yml"), (
                "general:\n" +
                "  autoplug:\n" +
                "    target-software: MINECRAFT_SERVER\n" +
                "    auto-stop: false\n" +
                "    start-on-boot: false\n" +
                "    system-tray:\n" +
                "      enable: false\n" +
                "  server:\n" +
                "    key: INSERT_KEY_HERE\n" +
                "    auto-start: false\n" +
                "    auto-eula: true\n" +
                "    start-command: java -jar server.jar\n"
        ).getBytes(StandardCharsets.UTF_8));
        Files.write(apDir.resolve("logger.yml"), (
                "logger:\n" +
                "  debug: false\n" +
                "  autoplug-label: AP\n" +
                "  force-ANSI: false\n"
        ).getBytes(StandardCharsets.UTF_8));
    }

    private static Process startRealMain(Path workingDir, String... extraArgs) throws IOException {
        List<String> cmd = new ArrayList<>();
        cmd.add(javaBin());
        cmd.add("-Djava.awt.headless=true");
        cmd.add("-Dautoplug.home=" + workingDir.resolve(".autoplug-home").toAbsolutePath());
        cmd.add("-cp");
        cmd.add(classpath());
        cmd.add(Main.class.getName());
        for (String a : extraArgs) cmd.add(a);

        return new ProcessBuilder(cmd)
                .directory(workingDir.toFile())
                .start();
    }

    private static String readAllAsync(InputStream in, StringBuilder sink) {
        Thread t = new Thread(() -> {
            byte[] buf = new byte[1024];
            try {
                int r;
                while ((r = in.read(buf)) != -1) {
                    synchronized (sink) {
                        sink.append(new String(buf, 0, r, StandardCharsets.UTF_8));
                    }
                }
            } catch (IOException ignored) {}
        });
        t.setDaemon(true);
        t.start();
        return "";
    }

    private static void awaitFileContains(Path file, String needle, long timeoutMs, StringBuilder out, StringBuilder err) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (Files.isRegularFile(file)) {
                String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
                if (text.contains(needle)) return;
            }
            Thread.sleep(100L);
        }
        String content = Files.isRegularFile(file) ? new String(Files.readAllBytes(file), StandardCharsets.UTF_8) : "<missing>";
        fail("Timed out waiting for " + file + " to contain '" + needle + "'. File=" + content
                + "\nSTDOUT=" + out + "\nSTDERR=" + err);
    }

    private static void stopProcessCleanly(Process p) {
        if (p == null) return;
        try {
            if (p.isAlive()) {
                p.destroyForcibly();
                p.waitFor(10, TimeUnit.SECONDS);
            }
            try { p.getInputStream().close(); } catch (Exception ignored) {}
            try { p.getErrorStream().close(); } catch (Exception ignored) {}
            try { p.getOutputStream().close(); } catch (Exception ignored) {}
            // Brief settle on Windows so OS releases file handles before JUnit @TempDir deletion
            Thread.sleep(100L);
        } catch (Exception ignored) {
            if (p.isAlive()) p.destroyForcibly();
        }
    }

    @Test
    void realMainSubprocessBlocksDuplicateLaunchPreservesLogsReportsRunningProcessesAndRecoversOnStop(@TempDir Path serverDir) throws Exception {
        seedMinimalServerConfigs(serverDir);

        StringBuilder out1 = new StringBuilder();
        StringBuilder err1 = new StringBuilder();
        Process proc1 = startRealMain(serverDir, "skipSystemCheck");
        readAllAsync(proc1.getInputStream(), out1);
        readAllAsync(proc1.getErrorStream(), err1);

        try {
            Path latestLog = serverDir.resolve("autoplug/logs/latest.log");
            awaitFileContains(latestLog, "Initialised successfully.", 25_000L, out1, err1);

            long pid1 = proc1.pid();
            Path infoFile = serverDir.resolve(SingleInstanceLock.INFO_RELATIVE_PATH);
            SingleInstanceLock.InstanceInfo info1 = SingleInstanceLock.readInstanceInfo(infoFile);
            assertNotNull(info1, "autoplug.instance metadata must exist for running Main");
            assertEquals(pid1, info1.pid);
            assertEquals(Boolean.TRUE, info1.processAlive);

            String logBeforeDup = new String(Files.readAllBytes(latestLog), StandardCharsets.UTF_8);

            // Launch SECOND real Main process in the EXACT SAME directory (simulates double-click on start.cmd!)
            StringBuilder out2 = new StringBuilder();
            StringBuilder err2 = new StringBuilder();
            Process proc2 = startRealMain(serverDir, "skipSystemCheck");
            readAllAsync(proc2.getInputStream(), out2);
            readAllAsync(proc2.getErrorStream(), err2);

            assertTrue(proc2.waitFor(15, TimeUnit.SECONDS),
                    "Duplicate Main process must abort quickly instead of hanging; stdout=" + out2 + " stderr=" + err2);
            assertEquals(2, proc2.exitValue(), "Duplicate Main process must exit with code 2; stderr=" + err2);

            String stderr2;
            synchronized (err2) {
                stderr2 = err2.toString();
            }
            assertTrue(stderr2.contains("Another AutoPlug-Client instance is already running"),
                    "Stderr must print clear duplicate banner: " + stderr2);
            assertTrue(stderr2.contains(Long.toString(pid1)),
                    "Stderr banner must identify active PID " + pid1 + ": " + stderr2);
            assertTrue(stderr2.contains("Running processes (") && stderr2.contains("[lock holder]"),
                    "Stderr banner must include live running AutoPlug processes list with [lock holder]: " + stderr2);
            assertTrue(stderr2.contains(SingleInstanceLock.ALLOW_MULTIPLE_FLAG),
                    "Stderr banner must mention override flag: " + stderr2);

            // Dedicated duplicate-instance.log must record the blocked attempt
            Path dupLog = serverDir.resolve(SingleInstanceLock.DUPLICATE_LOG_RELATIVE_PATH);
            assertTrue(Files.isRegularFile(dupLog), "duplicate-instance.log must be written");
            String dupLogText = new String(Files.readAllBytes(dupLog), StandardCharsets.UTF_8);
            assertTrue(dupLogText.contains("PID=" + pid1), "duplicate-instance.log must record holder PID: " + dupLogText);

            // Process 1 MUST remain completely alive and its latest.log MUST NOT be truncated or corrupted!
            assertTrue(proc1.isAlive(), "Original Main process must stay alive uninterrupted");
            String logAfterDup = new String(Files.readAllBytes(latestLog), StandardCharsets.UTF_8);
            assertTrue(logAfterDup.startsWith(logBeforeDup),
                    "Blocked duplicate launch MUST NEVER truncate or overwrite active instance's latest.log!");

            // Hard-kill Process 1 (simulate power loss / Task Manager kill without shutdown hook)
            proc1.destroyForcibly();
            assertTrue(proc1.waitFor(10, TimeUnit.SECONDS));

            // Process 3 must start cleanly right after hard crash without any manual lock deletion!
            StringBuilder out3 = new StringBuilder();
            StringBuilder err3 = new StringBuilder();
            Process proc3 = startRealMain(serverDir, "skipSystemCheck");
            readAllAsync(proc3.getInputStream(), out3);
            readAllAsync(proc3.getErrorStream(), err3);
            try {
                awaitFileContains(latestLog, "Initialised successfully.", 25_000L, out3, err3);
                // Verify autoplug.instance was updated to Process 3's PID
                long deadline = System.currentTimeMillis() + 5_000L;
                SingleInstanceLock.InstanceInfo info3 = null;
                while (System.currentTimeMillis() < deadline) {
                    info3 = SingleInstanceLock.readInstanceInfo(infoFile);
                    if (info3 != null && info3.pid == proc3.pid()) break;
                    Thread.sleep(50L);
                }
                assertNotNull(info3);
                assertEquals(proc3.pid(), info3.pid, "Fresh Main instance after crash must take ownership of lock metadata");
                assertTrue(proc3.isAlive());
            } finally {
                stopProcessCleanly(proc3);
            }
        } finally {
            stopProcessCleanly(proc1);
        }
    }

    @Test
    void realMainSubprocessesRunConcurrentlyInSeparateDirectoriesAndAreBothDiscovered(@TempDir Path root) throws Exception {
        Path dirA = root.resolve("server-alpha");
        Path dirB = root.resolve("server-beta");
        seedMinimalServerConfigs(dirA);
        seedMinimalServerConfigs(dirB);

        StringBuilder outA = new StringBuilder(), errA = new StringBuilder();
        StringBuilder outB = new StringBuilder(), errB = new StringBuilder();
        Process procA = startRealMain(dirA, "skipSystemCheck");
        Process procB = startRealMain(dirB, "skipSystemCheck");
        readAllAsync(procA.getInputStream(), outA);
        readAllAsync(procA.getErrorStream(), errA);
        readAllAsync(procB.getInputStream(), outB);
        readAllAsync(procB.getErrorStream(), errB);

        try {
            awaitFileContains(dirA.resolve("autoplug/logs/latest.log"), "Initialised successfully.", 25_000L, outA, errA);
            awaitFileContains(dirB.resolve("autoplug/logs/latest.log"), "Initialised successfully.", 25_000L, outB, errB);

            assertTrue(procA.isAlive(), "Server A must stay running");
            assertTrue(procB.isAlive(), "Server B in separate directory must also stay running");

            List<SingleInstanceLock.RunningProcessInfo> found = SingleInstanceLock.findRunningAutoPlugProcesses();
            boolean foundA = found.stream().anyMatch(p -> p.pid == procA.pid());
            boolean foundB = found.stream().anyMatch(p -> p.pid == procB.pid());
            assertTrue(foundA, "Live OS process discovery must find Server A PID=" + procA.pid() + " (found=" + found.size() + ")");
            assertTrue(foundB, "Live OS process discovery must find Server B PID=" + procB.pid() + " (found=" + found.size() + ")");
        } finally {
            stopProcessCleanly(procA);
            stopProcessCleanly(procB);
        }
    }

    @Test
    void realMainAllowMultipleInstancesBypassAndStandaloneCliCoexistence(@TempDir Path serverDir) throws Exception {
        seedMinimalServerConfigs(serverDir);

        StringBuilder out1 = new StringBuilder(), err1 = new StringBuilder();
        Process proc1 = startRealMain(serverDir, "skipSystemCheck");
        readAllAsync(proc1.getInputStream(), out1);
        readAllAsync(proc1.getErrorStream(), err1);

        try {
            awaitFileContains(serverDir.resolve("autoplug/logs/latest.log"), "Initialised successfully.", 25_000L, out1, err1);

            // 1. Standalone LauncherEntry CLI command (.profiles list) in the SAME working directory must NOT be blocked!
            StringBuilder outCli = new StringBuilder(), errCli = new StringBuilder();
            Process cliProc = startRealMain(serverDir, ".profiles", "list");
            readAllAsync(cliProc.getInputStream(), outCli);
            readAllAsync(cliProc.getErrorStream(), errCli);
            assertTrue(cliProc.waitFor(20, TimeUnit.SECONDS), "Standalone .profiles CLI must finish cleanly");
            assertEquals(0, cliProc.exitValue(),
                    "Standalone CLI commands must not be blocked by running server lock; stderr=" + errCli);

            // 2. Explicit --allow-multiple-instances bypass lets a second Main pass startup lock without exiting with code 2
            StringBuilder outBypass = new StringBuilder(), errBypass = new StringBuilder();
            Process bypassProc = startRealMain(serverDir, "skipSystemCheck", SingleInstanceLock.ALLOW_MULTIPLE_FLAG);
            readAllAsync(bypassProc.getInputStream(), outBypass);
            readAllAsync(bypassProc.getErrorStream(), errBypass);
            try {
                // Wait 3s -> must NOT have exited with duplicate code 2
                boolean exitedEarly = bypassProc.waitFor(3, TimeUnit.SECONDS);
                if (exitedEarly) {
                    assertNotEquals(2, bypassProc.exitValue(),
                            "--allow-multiple-instances must bypass single-instance exit code 2; stderr=" + errBypass);
                } else {
                    assertTrue(bypassProc.isAlive());
                }
            } finally {
                stopProcessCleanly(bypassProc);
            }
        } finally {
            stopProcessCleanly(proc1);
        }
    }

    @Test
    void fourConcurrentOsProcessesRacingSameDirectoryAllowExactlyOneWinner(@TempDir Path serverDir) throws Exception {
        int racers = 4;
        ExecutorService pool = Executors.newFixedThreadPool(racers);
        CountDownLatch gate = new CountDownLatch(1);
        List<Process> spawned = new ArrayList<>();

        try {
            List<Future<String>> futures = new ArrayList<>();
            for (int i = 0; i < racers; i++) {
                futures.add(pool.submit(() -> {
                    gate.await(5, TimeUnit.SECONDS);
                    Process p = new ProcessBuilder(
                            javaBin(), "-cp", classpath(),
                            SingleInstanceIntegrationTest.class.getName(),
                            "race", serverDir.toAbsolutePath().toString(), "400"
                    ).start();
                    synchronized (spawned) {
                        spawned.add(p);
                    }
                    try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                        String line = br.readLine();
                        if (line != null && line.startsWith("RESULT:ALREADY_RUNNING")) {
                            p.waitFor(5, TimeUnit.SECONDS);
                            assertEquals(2, p.exitValue());
                        }
                        return line != null ? line : "EOF";
                    }
                }));
            }
            gate.countDown();

            int acquired = 0;
            int blocked = 0;
            for (Future<String> f : futures) {
                String res = f.get(20, TimeUnit.SECONDS);
                if (res.startsWith("RESULT:ACQUIRED:")) acquired++;
                else if (res.equals("RESULT:ALREADY_RUNNING")) blocked++;
                else fail("Unexpected race outcome: " + res);
            }

            assertEquals(1, acquired, "EXACTLY 1 racing OS process must acquire the directory lock");
            assertEquals(racers - 1, blocked, "All other racing OS processes must abort cleanly with ALREADY_RUNNING");
        } finally {
            synchronized (spawned) {
                for (Process p : spawned) stopProcessCleanly(p);
            }
            pool.shutdownNow();
        }
    }

    @Test
    void selfUpdaterReleaseHandoffAcrossTwoOsProcessesSucceedsWithinGraceWindow(@TempDir Path serverDir) throws Exception {
        Process holder = new ProcessBuilder(
                javaBin(), "-cp", classpath(),
                SingleInstanceIntegrationTest.class.getName(),
                "handoff-holder", serverDir.toAbsolutePath().toString(), "600"
        ).redirectErrorStream(true).start();

        try {
            CountDownLatch holding = new CountDownLatch(1);
            AtomicReference<String> lineRef = new AtomicReference<>();
            Thread t = new Thread(() -> {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(holder.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        lineRef.compareAndSet(null, line);
                        if (line.startsWith("HOLDING:")) holding.countDown();
                    }
                } catch (Exception ignored) {}
            });
            t.setDaemon(true);
            t.start();

            assertTrue(holding.await(15, TimeUnit.SECONDS), "Holder must acquire lock first; out=" + lineRef.get());

            // Replacement process starts while holder is still releasing (within 1.5s default grace window!)
            SingleInstanceLock.AcquireResult replacement = SingleInstanceLock.acquire(serverDir, 2500L);
            try {
                assertTrue(replacement.isAcquired(),
                        "Replacement process must smoothly acquire lock once SelfUpdater holder releases it");
                assertNotNull(replacement.lock);
                assertTrue(replacement.lock.isHeld());
            } finally {
                if (replacement.lock != null) replacement.lock.close();
            }
        } finally {
            stopProcessCleanly(holder);
        }
    }

    @Test
    void findRunningAutoPlugProcessesDetectsLiveChildJvmWithoutWmicAndFormatsClearMessage() throws Exception {
        Process dummy = new ProcessBuilder(
                javaBin(), "-Dautoplug.marker=AutoPlug-Client-TestProbe",
                "-cp", classpath(),
                SingleInstanceIntegrationTest.class.getName(),
                "dummy-autoplug", "."
        ).redirectErrorStream(true).start();

        try {
            CountDownLatch ready = new CountDownLatch(1);
            Thread t = new Thread(() -> {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(dummy.getInputStream(), StandardCharsets.UTF_8))) {
                    String line = br.readLine();
                    if (line != null && line.startsWith("DUMMY_READY:")) ready.countDown();
                } catch (Exception ignored) {}
            });
            t.setDaemon(true);
            t.start();

            assertTrue(ready.await(15, TimeUnit.SECONDS), "Dummy AutoPlug JVM must start");
            long dummyPid = dummy.pid();

            List<SingleInstanceLock.RunningProcessInfo> processes = SingleInstanceLock.findRunningAutoPlugProcesses();
            SingleInstanceLock.RunningProcessInfo match = processes.stream()
                    .filter(p -> p.pid == dummyPid)
                    .findFirst()
                    .orElse(null);

            assertNotNull(match, "ProcessHandle discovery must detect live child AutoPlug JVM PID=" + dummyPid);
            assertTrue(match.command.toLowerCase(Locale.ROOT).contains("autoplug"),
                    "Detected process command must include autoplug: " + match.command);
            assertFalse(match.currentProcess);

            String formatted = SingleInstanceLock.formatRunningAutoPlugProcesses(dummyPid);
            assertTrue(formatted.contains("Running processes ("), formatted);
            assertTrue(formatted.contains("pid: " + dummyPid + " [lock holder]"), formatted);
            assertTrue(formatted.contains("unique server-key"), formatted);
        } finally {
            stopProcessCleanly(dummy);
        }
    }
}
