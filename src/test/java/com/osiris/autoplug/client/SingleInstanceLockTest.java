package com.osiris.autoplug.client;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class SingleInstanceLockTest {

    /**
     * Helper entry point invoked in a real child JVM to verify cross-process OS FileLock enforcement
     * and forced-kill stale-lock recovery.
     */
    public static void main(String[] args) throws Exception {
        Path dir = Paths.get(args[0]);
        SingleInstanceLock.AcquireResult res = SingleInstanceLock.acquire(dir, 0L);
        if (!res.isAcquired() || res.lock == null) {
            System.out.println("FAILED:" + res.status);
            System.out.flush();
            System.exit(3);
            return;
        }
        System.out.println("LOCKED:" + res.lock.getPid());
        System.out.flush();
        // Hold lock until parent terminates us
        Thread.sleep(60_000L);
    }

    @Test
    void sameJvmDoubleAcquireDetectsAlreadyRunningAndAllowsReacquireAfterClose(@TempDir Path tempDir) throws Exception {
        SingleInstanceLock.AcquireResult first = SingleInstanceLock.acquire(tempDir, 0L);
        assertTrue(first.isAcquired(), "First acquire must succeed");
        assertNotNull(first.lock);
        assertTrue(first.lock.isHeld());

        try {
            SingleInstanceLock.AcquireResult second = SingleInstanceLock.acquire(tempDir, 100L);
            assertTrue(second.isAlreadyRunning(), "Second acquire in same directory must report ALREADY_RUNNING");
            assertNull(second.lock);
            assertNotNull(second.existingInstance);
            assertEquals(SingleInstanceLock.currentPid(), second.existingInstance.pid);
            assertEquals(Boolean.TRUE, second.existingInstance.processAlive);

            String banner = SingleInstanceLock.formatAlreadyRunningBanner(tempDir, second);
            assertTrue(banner.contains("already running"));
            assertTrue(banner.contains(Long.toString(SingleInstanceLock.currentPid())));
            assertTrue(banner.contains(SingleInstanceLock.ALLOW_MULTIPLE_FLAG));

            SingleInstanceLock.appendDuplicateLaunchLog(tempDir, second);
            Path dupLog = tempDir.resolve(SingleInstanceLock.DUPLICATE_LOG_RELATIVE_PATH);
            assertTrue(Files.isRegularFile(dupLog));
            String logText = new String(Files.readAllBytes(dupLog), StandardCharsets.UTF_8);
            assertTrue(logText.contains("Blocked duplicate AutoPlug-Client launch"));
            assertFalse(Files.exists(tempDir.resolve("autoplug/logs/latest.log")),
                    "Duplicate abort must never touch latest.log");
        } finally {
            first.lock.close();
        }

        assertFalse(first.lock.isHeld());

        SingleInstanceLock.AcquireResult third = SingleInstanceLock.acquire(tempDir, 0L);
        assertTrue(third.isAcquired(), "Re-acquire after release must succeed immediately");
        assertNotNull(third.lock);
        third.lock.close();
    }

    @Test
    void differentDirectoriesAcquireConcurrentlyWithoutConflict(@TempDir Path root) {
        Path serverA = root.resolve("server-a");
        Path serverB = root.resolve("server-b");

        SingleInstanceLock.AcquireResult resA = SingleInstanceLock.acquire(serverA, 0L);
        SingleInstanceLock.AcquireResult resB = SingleInstanceLock.acquire(serverB, 0L);
        try {
            assertTrue(resA.isAcquired(), "Server A lock must succeed");
            assertTrue(resB.isAcquired(), "Server B lock in different directory must also succeed");
        } finally {
            if (resA.lock != null) resA.lock.close();
            if (resB.lock != null) resB.lock.close();
        }
    }

    @Test
    void graceWaitRecoversCleanlyDuringRestartHandoff(@TempDir Path tempDir) throws Exception {
        SingleInstanceLock.AcquireResult first = SingleInstanceLock.acquire(tempDir, 0L);
        assertTrue(first.isAcquired());
        assertNotNull(first.lock);

        Thread releaser = new Thread(() -> {
            try {
                Thread.sleep(300L);
            } catch (InterruptedException ignored) {}
            first.lock.close();
        });
        releaser.start();

        SingleInstanceLock.AcquireResult handoff = SingleInstanceLock.acquire(tempDir, 2500L);
        try {
            assertTrue(handoff.isAcquired(), "Second instance should cleanly acquire once first finishes shutting down within grace window");
        } finally {
            if (handoff.lock != null) handoff.lock.close();
            releaser.join(2000L);
        }
    }

    @Test
    void realCrossProcessLockBlocksSecondJvmAndRecoversAfterForcedKill(@TempDir Path tempDir) throws Exception {
        String javaBin = Paths.get(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").toLowerCase().contains("win") ? "java.exe" : "java").toString();
        String classpath = System.getProperty("java.class.path");

        Process child = new ProcessBuilder(javaBin, "-cp", classpath,
                SingleInstanceLockTest.class.getName(), tempDir.toAbsolutePath().toString())
                .redirectErrorStream(true)
                .start();

        try {
            CountDownLatch lockedLatch = new CountDownLatch(1);
            AtomicReference<String> firstLine = new AtomicReference<>();
            Thread reader = new Thread(() -> {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(child.getInputStream(), StandardCharsets.UTF_8))) {
                    String line = br.readLine();
                    firstLine.set(line);
                    if (line != null && line.startsWith("LOCKED:")) {
                        lockedLatch.countDown();
                    }
                } catch (Exception ignored) {}
            });
            reader.setDaemon(true);
            reader.start();

            assertTrue(lockedLatch.await(15, TimeUnit.SECONDS),
                    "Child JVM must acquire lock; output=" + firstLine.get());
            long childPid = Long.parseLong(firstLine.get().substring("LOCKED:".length()).trim());

            // Parent JVM tries to acquire in the SAME directory -> MUST report ALREADY_RUNNING with child's PID
            SingleInstanceLock.AcquireResult blocked = SingleInstanceLock.acquire(tempDir, 200L);
            assertTrue(blocked.isAlreadyRunning(), "Parent JVM must detect lock held by separate child JVM process");
            assertNotNull(blocked.existingInstance, "Readable autoplug.instance metadata must be available even on Windows");
            assertEquals(childPid, blocked.existingInstance.pid);
            assertEquals(Boolean.TRUE, blocked.existingInstance.processAlive);

            // Simulate hard crash / kill -9 / Task Manager kill (shutdown hooks do NOT run!)
            child.destroyForcibly();
            assertTrue(child.waitFor(10, TimeUnit.SECONDS), "Child JVM must terminate");

            // Next startup must recover automatically without manual lock cleanup!
            SingleInstanceLock.AcquireResult afterCrash = SingleInstanceLock.acquire(tempDir, 2000L);
            try {
                assertTrue(afterCrash.isAcquired(),
                        "OS kernel must release FileLock immediately after forced crash so next startup succeeds");
                assertNotNull(afterCrash.lock);
                assertEquals(SingleInstanceLock.currentPid(), afterCrash.lock.getPid());
            } finally {
                if (afterCrash.lock != null) afterCrash.lock.close();
            }
        } finally {
            if (child.isAlive()) {
                child.destroyForcibly();
            }
        }
    }

    @Test
    void bypassFlagAndPropertyHonored() {
        assertFalse(SingleInstanceLock.isBypassRequested(Collections.singletonList("skipSystemCheck")));
        assertTrue(SingleInstanceLock.isBypassRequested(Arrays.asList("test", "--allow-multiple-instances")));

        String prev = System.getProperty(SingleInstanceLock.ALLOW_MULTIPLE_PROPERTY);
        try {
            System.setProperty(SingleInstanceLock.ALLOW_MULTIPLE_PROPERTY, "true");
            assertTrue(SingleInstanceLock.isBypassRequested(Collections.emptyList()));
        } finally {
            if (prev == null) System.clearProperty(SingleInstanceLock.ALLOW_MULTIPLE_PROPERTY);
            else System.setProperty(SingleInstanceLock.ALLOW_MULTIPLE_PROPERTY, prev);
        }
    }

    @Test
    void waitForEnterBlocksUntilUserPressesEnterAndPrintsPrompt() throws Exception {
        java.io.PipedWriter writer = new java.io.PipedWriter();
        java.io.PipedReader reader = new java.io.PipedReader(writer);
        java.io.ByteArrayOutputStream outBytes = new java.io.ByteArrayOutputStream();
        java.io.PrintStream ps = new java.io.PrintStream(outBytes, true, "UTF-8");

        CountDownLatch finished = new CountDownLatch(1);
        Thread waiter = new Thread(() -> {
            SingleInstanceLock.waitForEnter(reader, ps);
            finished.countDown();
        });
        waiter.setDaemon(true);
        waiter.start();

        // Must stay blocked waiting for user input until Enter is pressed
        assertFalse(finished.await(200, TimeUnit.MILLISECONDS),
                "waitForEnter must keep waiting until the user presses Enter");
        String prompt = new String(outBytes.toByteArray(), StandardCharsets.UTF_8);
        assertTrue(prompt.contains("Press Enter to exit"), "Expected Enter prompt, got: " + prompt);

        // User presses Enter -> returns immediately
        writer.write("\n");
        writer.flush();
        assertTrue(finished.await(2, TimeUnit.SECONDS), "waitForEnter must return immediately after Enter");
        writer.close();
        reader.close();
    }
}
