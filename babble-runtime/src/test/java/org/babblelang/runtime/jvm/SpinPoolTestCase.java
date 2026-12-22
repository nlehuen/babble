package org.babblelang.runtime.jvm;

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** Unit tests for {@link SpinPool} thread sizing, dispatch, failure propagation, and interrupts. */
class SpinPoolTestCase {

    @Test
    void threadCountResolutionAndPropertyParsing() {
        assertEquals(-1, SpinPool.parsePositiveInt(null));
        assertEquals(-1, SpinPool.parsePositiveInt("   "));
        assertEquals(-1, SpinPool.parsePositiveInt("0"));
        assertEquals(-1, SpinPool.parsePositiveInt("-4"));
        assertEquals(-1, SpinPool.parsePositiveInt("abc"));
        assertEquals(6, SpinPool.parsePositiveInt(" 6 "));

        assertArrayEquals(new int[] {2, 2, 2}, SpinPool.resolveThreadCounts(2, null, null, null));
        assertArrayEquals(new int[] {4, 4, 4}, SpinPool.resolveThreadCounts(8, null, null, null));
        assertArrayEquals(
                new int[] {12, 8, 12}, SpinPool.resolveThreadCounts(16, null, null, null));
        assertArrayEquals(new int[] {6, 6, 6}, SpinPool.resolveThreadCounts(16, "6", null, null));
        assertArrayEquals(new int[] {5, 5, 10}, SpinPool.resolveThreadCounts(16, "6", "5", "10"));

        SpinPool pool = new SpinPool(4, "3", "2", "4");
        assertEquals(2, pool.decodeThreads());
        assertEquals(2, pool.nativeDecodeThreads());
        assertEquals(4, pool.prefillThreads());
        assertFalse(pool.isCurrentThreadWorker());
    }

    @Test
    void singleThreadReentrancyAndContentionFallback() throws Exception {
        SpinPool pool = new SpinPool(4, null, null, null);
        AtomicInteger singleRan = new AtomicInteger();
        pool.run(1, (id, n) -> singleRan.addAndGet(id + n));
        assertEquals(1, singleRan.get());
        assertFalse(pool.tryRun(1, false, (id, n) -> {}));

        AtomicBoolean reentrantReturnedFalse = new AtomicBoolean(true);
        AtomicBoolean workerFlagSeen = new AtomicBoolean(false);
        CountDownLatch inTask = new CountDownLatch(1);
        CountDownLatch releaseTask = new CountDownLatch(1);
        boolean contendedReturnedFalse;

        Thread caller =
                new Thread(() ->
                        assertTrue(
                                pool.tryRun(
                                        3,
                                        false,
                                        (id, n) -> {
                                            if (id == 0) {
                                                reentrantReturnedFalse.set(
                                                        pool.tryRun(2, false, (a, b) -> {}));
                                                inTask.countDown();
                                                try {
                                                    releaseTask.await(5, TimeUnit.SECONDS);
                                                } catch (InterruptedException e) {
                                                    Thread.currentThread().interrupt();
                                                }
                                            } else {
                                                if (pool.isCurrentThreadWorker()
                                                        && !pool.tryRun(2, false, (a, b) -> {})) {
                                                    workerFlagSeen.set(true);
                                                }
                                            }
                                        })));
        caller.start();
        assertTrue(inTask.await(5, TimeUnit.SECONDS));
        contendedReturnedFalse = pool.tryRun(2, false, (id, n) -> {});
        releaseTask.countDown();
        caller.join(5_000);

        assertFalse(reentrantReturnedFalse.get());
        assertFalse(contendedReturnedFalse);
        assertTrue(workerFlagSeen.get());
    }

    @Test
    void failurePropagationAndSuppressedWorkerErrors() {
        SpinPool pool = new SpinPool(4, null, null, null);

        IllegalStateException callerOnly =
                assertThrows(
                        IllegalStateException.class,
                        () ->
                                pool.tryRun(
                                        2,
                                        false,
                                        (id, n) -> {
                                            if (id == 0) {
                                                throw new IllegalStateException("caller-only");
                                            }
                                        }));
        assertEquals("caller-only", callerOnly.getMessage());
        assertEquals(0, callerOnly.getSuppressed().length);

        IllegalArgumentException workerOnly =
                assertThrows(
                        IllegalArgumentException.class,
                        () ->
                                pool.tryRun(
                                        3,
                                        false,
                                        (id, n) -> {
                                            if (id == 1) {
                                                throw new IllegalArgumentException("worker-only");
                                            }
                                        }));
        assertEquals("worker-only", workerOnly.getMessage());

        IllegalStateException both =
                assertThrows(
                        IllegalStateException.class,
                        () ->
                                pool.tryRun(
                                        3,
                                        false,
                                        (id, n) -> {
                                            if (id == 0) {
                                                throw new IllegalStateException("caller-both");
                                            }
                                            if (id == 1) {
                                                throw new IllegalArgumentException("worker-both");
                                            }
                                        }));
        assertEquals("caller-both", both.getMessage());
        assertEquals(1, both.getSuppressed().length);
        assertEquals("worker-both", both.getSuppressed()[0].getMessage());
    }

    @Test
    void interruptHandlingAndWorkerParking() throws Exception {
        SpinPool pool = new SpinPool(3, null, null, null);
        // Warm up workers and let them enter timed/indefinite park, then unpark on next dispatch.
        assertTrue(pool.tryRun(2, false, (id, n) -> {}));
        Thread.sleep(15);
        assertTrue(pool.tryRun(2, false, (id, n) -> {}));

        // Pre-interrupted caller with cancelOnInterrupt=true throws immediately before dispatch.
        Thread.currentThread().interrupt();
        try {
            assertThrows(Error.class, () -> pool.tryRun(2, true, (id, n) -> {}));
        } finally {
            assertTrue(Thread.interrupted());
        }

        // Mid-barrier interrupt with cancelOnInterrupt=true interrupts active workers and throws.
        CountDownLatch workerStarted = new CountDownLatch(1);
        CountDownLatch workerSawInterrupt = new CountDownLatch(1);
        Thread main = Thread.currentThread();
        Thread interrupter =
                new Thread(() -> {
                    try {
                        if (workerStarted.await(5, TimeUnit.SECONDS)) {
                            Thread.sleep(5);
                            main.interrupt();
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });
        interrupter.start();
        try {
            assertThrows(
                    Error.class,
                    () ->
                            pool.tryRun(
                                    2,
                                    true,
                                    (id, n) -> {
                                        if (id == 1) {
                                            workerStarted.countDown();
                                            long deadline =
                                                    System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                                            while (System.nanoTime() < deadline) {
                                                if (Thread.currentThread().isInterrupted()) {
                                                    workerSawInterrupt.countDown();
                                                    return;
                                                }
                                                Thread.onSpinWait();
                                            }
                                        }
                                    }));
        } finally {
            assertTrue(Thread.interrupted());
        }
        assertTrue(workerSawInterrupt.await(5, TimeUnit.SECONDS));
        interrupter.join(5_000);
    }
}
