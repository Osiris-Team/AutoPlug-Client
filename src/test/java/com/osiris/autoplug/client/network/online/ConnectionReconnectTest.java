package com.osiris.autoplug.client.network.online;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ConnectionReconnectTest {

    @Test
    void reconnectReschedulesAfterTransientOpenExceptionUntilSuccess() throws Exception {
        CountDownLatch succeeded = new CountDownLatch(1);
        AtomicInteger attempts = new AtomicInteger(0);

        DefaultConnection conn = new DefaultConnection((byte) 5) {
            {
                this.preReconnectGraceMs = 20L;
                this.initalReconnectDelay = 10;
                this.additionalReconnectDelay = 10;
                this.isReconnectAllowedWhenUserIsOffline = true;
            }

            @Override
            public synchronized boolean open() throws Exception {
                int n = attempts.incrementAndGet();
                if (n < 3) {
                    throw new IOException("simulated transient failure #" + n);
                }
                succeeded.countDown();
                return true;
            }
        };

        // preReconnectGraceMs is overridden to 20ms above for fast test execution.
        conn.scheduleReconnect();
        assertTrue(succeeded.await(15, TimeUnit.SECONDS), "Expected reconnect loop to retry after exceptions and succeed");
        assertTrue(attempts.get() >= 3);
        conn.close();
        assertTrue(conn.isClosing.get());
    }

    @Test
    void manualClosePreventsReconnect() {
        AtomicInteger attempts = new AtomicInteger(0);
        DefaultConnection conn = new DefaultConnection((byte) 5) {
            {
                this.isReconnectAllowedWhenUserIsOffline = true;
            }

            @Override
            public synchronized boolean open() {
                attempts.incrementAndGet();
                return true;
            }
        };

        conn.close();
        conn.scheduleReconnect();
        assertNull(conn.reconnectThread);
        assertEquals(0, attempts.get());
    }

    @Test
    void conMainProtectsAgainstDuplicateReconnectWhenPending() {
        DefaultConnection con = new DefaultConnection((byte) 0) {
            @Override
            public synchronized boolean open() {
                return true;
            }
        };
        con.reconnectThread = new Thread(() -> {
            try {
                Thread.sleep(1000);
            } catch (InterruptedException ignored) {}
        });
        con.reconnectThread.start();
        assertTrue(con.isReconnectPending());
        con.close();
        assertFalse(con.isConnected());
    }
}