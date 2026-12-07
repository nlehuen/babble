package org.babblelang.tests;

import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.runtime.jvm.BabbleException;
import org.babblelang.runtime.jvm.PlatformRuntime;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link PlatformRuntime} adaptive chunking / fail-fast structured cancellation
 * ({@code BIP043-D6}, {@code BIP043-D8}) and multi-threaded {@code Interpreter} safety ({@code
 * BIP043-I1}).
 */
public class ParallelRuntimeAndInterpreterTestCase {

    @Test
    public void platformRuntimeParallelForCoversEveryIndexExactlyOnce() {
        int n = 10_000;
        AtomicIntegerArray counts = new AtomicIntegerArray(n);
        PlatformRuntime.current()
                .parallelFor(
                        n,
                        4,
                        17,
                        (lo, hi) -> {
                            for (int i = lo; i < hi; i++) {
                                counts.incrementAndGet(i);
                            }
                        });
        for (int i = 0; i < n; i++) {
            Assertions.assertEquals(1, counts.get(i), "Index " + i + " should be visited once");
        }
    }

    @Test
    public void platformRuntimeParallelForDefaultPoolAndEdgeCases() {
        AtomicInteger sum = new AtomicInteger();
        PlatformRuntime.current().parallelFor(0, 0, 0, (lo, hi) -> sum.addAndGet(1));
        Assertions.assertEquals(0, sum.get());

        PlatformRuntime.current()
                .parallelFor(
                        1,
                        0,
                        0,
                        (lo, hi) -> {
                            for (int i = lo; i < hi; i++) {
                                sum.addAndGet(i + 10);
                            }
                        });
        Assertions.assertEquals(10, sum.get());

        AtomicIntegerArray seen = new AtomicIntegerArray(500);
        PlatformRuntime.current()
                .parallelFor(
                        500,
                        0,
                        0,
                        (lo, hi) -> {
                            for (int i = lo; i < hi; i++) {
                                seen.incrementAndGet(i);
                            }
                        });
        for (int i = 0; i < 500; i++) {
            Assertions.assertEquals(1, seen.get(i));
        }
    }

    @Test
    public void platformRuntimeParallelForFailsFastAndWaitsForWorkers() {
        AtomicInteger active = new AtomicInteger();
        AtomicBoolean siblingFinished = new AtomicBoolean();
        CountDownLatch entered = new CountDownLatch(2);
        RuntimeException thrown =
                Assertions.assertThrows(
                        BabbleException.class,
                        () ->
                                PlatformRuntime.current()
                                        .parallelFor(
                                                100,
                                                2,
                                                1,
                                                (lo, hi) -> {
                                                    active.incrementAndGet();
                                                    try {
                                                        entered.countDown();
                                                        entered.await();
                                                        if (lo == 0) {
                                                            throw new BabbleException("boom");
                                                        }
                                                        Thread.sleep(20);
                                                        siblingFinished.set(true);
                                                    } catch (InterruptedException ie) {
                                                        Thread.currentThread().interrupt();
                                                    } finally {
                                                        active.decrementAndGet();
                                                    }
                                                }));
        Assertions.assertEquals("boom", thrown.getMessage());
        // Structured lifetime: no worker still active after parallelFor exits.
        Assertions.assertEquals(0, active.get());
        Assertions.assertTrue(siblingFinished.get());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void platformRuntimeForkJoinRunsBranchesAndPropagatesFirstError() {
        Object[] empty = PlatformRuntime.current().forkJoin(new Callable[0]);
        Assertions.assertEquals(0, empty.length);

        Object[] single = PlatformRuntime.current().forkJoin(new Callable[] {() -> 42});
        Assertions.assertArrayEquals(new Object[] {42}, single);

        Object[] res =
                PlatformRuntime.current()
                        .forkJoin(new Callable[] {() -> "a", () -> 2 + 3, () -> true});
        Assertions.assertArrayEquals(new Object[] {"a", 5, true}, res);

        AtomicInteger active = new AtomicInteger();
        CountDownLatch bothStarted = new CountDownLatch(2);
        BabbleException err =
                Assertions.assertThrows(
                        BabbleException.class,
                        () ->
                                PlatformRuntime.current()
                                        .forkJoin(
                                                new Callable[] {
                                                    () -> {
                                                        active.incrementAndGet();
                                                        try {
                                                            bothStarted.countDown();
                                                            bothStarted.await();
                                                            throw new BabbleException("left-fail");
                                                        } finally {
                                                            active.decrementAndGet();
                                                        }
                                                    },
                                                    () -> {
                                                        active.incrementAndGet();
                                                        try {
                                                            bothStarted.countDown();
                                                            bothStarted.await();
                                                            Thread.sleep(20);
                                                            return "right-ok";
                                                        } finally {
                                                            active.decrementAndGet();
                                                        }
                                                    }
                                                }));
        Assertions.assertEquals("left-fail", err.getMessage());
        Assertions.assertEquals(0, active.get());
    }

    @Test
    public void interpreterExecutesMultiThreadedClosuresAndClassesSafely() throws Exception {
        String source =
                """
                def Point = record (x: int, y: int) (
                    def sum = fn (): int -> (this.x + this.y)
                )
                def fib = fn (n: int): int -> (
                    if n <= 1 then (n) else (fib(n - 1) + fib(n - 2))
                )
                def total = java.util.concurrent.atomic.AtomicInteger(0)
                def worker = fn io (id: int): null -> (
                    var acc: int = 0
                    for i in 0..<20 then (
                        def p = Point(id, i)
                        acc += p.sum() + fib(8)
                    )
                    total.addAndGet(acc)
                    null
                )
                def t1 = java.lang.Thread(fn io (): null -> (worker(1)))
                def t2 = java.lang.Thread(fn io (): null -> (worker(2)))
                def t3 = java.lang.Thread(fn io (): null -> (worker(3)))
                def t4 = java.lang.Thread(fn io (): null -> (worker(4)))
                t1.start(); t2.start(); t3.start(); t4.start()
                t1.join(); t2.join(); t3.join(); t4.join()
                total.get()
                """;
        BabbleScriptEngine engine =
                (BabbleScriptEngine)
                        new org.babblelang.engine.BabbleScriptEngineFactory().getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, BabbleScriptEngine.Mode.INTERPRET);
        Object result = engine.eval(source);
        // Expected: sum_{id=1..4} sum_{i=0..19} (id + i + 21) = 4*(20*21 + 190) + 20*(1+2+3+4)
        // = 4*610 + 200 = 2640
        Assertions.assertEquals(2640, result);
    }

    @Test
    @SuppressWarnings("unchecked")
    public void platformRuntimeNestedForkJoinAndParallelForWorkStealCleanly() {
        Object[] outer =
                PlatformRuntime.current()
                        .forkJoin(
                                new Callable[] {
                                    () -> {
                                        AtomicInteger acc = new AtomicInteger();
                                        PlatformRuntime.current()
                                                .parallelFor(
                                                        200,
                                                        0,
                                                        10,
                                                        (lo, hi) -> {
                                                            for (int i = lo; i < hi; i++) {
                                                                acc.addAndGet(i);
                                                            }
                                                        });
                                        return acc.get();
                                    },
                                    () -> {
                                        Object[] inner =
                                                PlatformRuntime.current()
                                                        .forkJoin(
                                                                new Callable[] {
                                                                    () -> 11, () -> 31
                                                                });
                                        return (int) inner[0] + (int) inner[1];
                                    }
                                });
        Assertions.assertEquals(19_900, outer[0]);
        Assertions.assertEquals(42, outer[1]);
    }

    @Test
    @SuppressWarnings("unchecked")
    public void platformRuntimeAttachesSuppressedSiblingErrorsAndPropagatesCheckedAndError() {
        CountDownLatch ready = new CountDownLatch(2);
        BabbleException err =
                Assertions.assertThrows(
                        BabbleException.class,
                        () ->
                                PlatformRuntime.current()
                                        .forkJoin(
                                                new Callable[] {
                                                    () -> {
                                                        ready.countDown();
                                                        ready.await();
                                                        throw new BabbleException("err-a");
                                                    },
                                                    () -> {
                                                        ready.countDown();
                                                        ready.await();
                                                        throw new BabbleException("err-b");
                                                    }
                                                }));
        Assertions.assertTrue("err-a".equals(err.getMessage()) || "err-b".equals(err.getMessage()));
        Assertions.assertEquals(1, err.getSuppressed().length);

        RuntimeException checkedWrap =
                Assertions.assertThrows(
                        RuntimeException.class,
                        () ->
                                PlatformRuntime.current()
                                        .forkJoin(
                                                new Callable[] {
                                                    () -> {
                                                        throw new Exception("checked-boom");
                                                    }
                                                }));
        Assertions.assertEquals("checked-boom", checkedWrap.getCause().getMessage());

        AssertionError propagated =
                Assertions.assertThrows(
                        AssertionError.class,
                        () ->
                                PlatformRuntime.current()
                                        .forkJoin(
                                                new Callable[] {
                                                    () -> {
                                                        throw new AssertionError("fatal");
                                                    }
                                                }));
        Assertions.assertEquals("fatal", propagated.getMessage());

        // Single-element adaptiveChunkSize and effectiveWorkers edge cases.
        Assertions.assertEquals(1, PlatformRuntime.adaptiveChunkSize(0, 4, 0));
        Assertions.assertEquals(7, PlatformRuntime.adaptiveChunkSize(100, 4, 7));
        Assertions.assertEquals(1, PlatformRuntime.effectiveWorkers(4, 0));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void platformRuntimeCoversForeignThreadAndManagedPoolPaths() throws Exception {
        // Explicit plain non-ForkJoin thread to cover the non-ForkJoinWorkerThread branch of
        // inManagedPool() and both forkJoin + parallelFor commonPool submission paths.
        java.util.concurrent.atomic.AtomicReference<Throwable> threadErr =
                new java.util.concurrent.atomic.AtomicReference<>();
        Thread plain =
                new Thread(() -> {
                    try {
                        Assertions.assertEquals(
                                0, PlatformRuntime.current().forkJoin(new Callable[0]).length);
                        Assertions.assertEquals(
                                9, PlatformRuntime.current().forkJoin(new Callable[] {() -> 9})[0]);
                        Object[] res =
                                PlatformRuntime.current()
                                        .forkJoin(new Callable[] {() -> 20, () -> 22});
                        Assertions.assertEquals(42, (int) res[0] + (int) res[1]);

                        // parallelFor count <= 0, workers == 1, step >= count, threads == 0
                        AtomicInteger sum = new AtomicInteger();
                        PlatformRuntime.current()
                                .parallelFor(0, 0, 0, (l, h) -> sum.addAndGet(999));
                        PlatformRuntime.current()
                                .parallelFor(5, 1, 1, (l, h) -> sum.addAndGet(h - l));
                        PlatformRuntime.current()
                                .parallelFor(5, 2, 10, (l, h) -> sum.addAndGet(h - l));
                        PlatformRuntime.current()
                                .parallelFor(
                                        64,
                                        0,
                                        4,
                                        (l, h) -> {
                                            for (int i = l; i < h; i++) {
                                                sum.addAndGet(1);
                                            }
                                        });
                        Assertions.assertEquals(74, sum.get());

                        // parallelFor fail-fast cancellation on commonPool
                        BabbleException pfErr =
                                Assertions.assertThrows(
                                        BabbleException.class,
                                        () ->
                                                PlatformRuntime.current()
                                                        .parallelFor(
                                                                100,
                                                                2,
                                                                1,
                                                                (l, h) -> {
                                                                    if (l == 0) {
                                                                        throw new BabbleException(
                                                                                "pf-boom");
                                                                    }
                                                                    try {
                                                                        Thread.sleep(5);
                                                                    } catch (
                                                                            InterruptedException
                                                                                    ie) {
                                                                        Thread.currentThread()
                                                                                .interrupt();
                                                                    }
                                                                }));
                        Assertions.assertEquals("pf-boom", pfErr.getMessage());
                    } catch (Throwable t) {
                        threadErr.set(t);
                    }
                });
        plain.start();
        plain.join();
        if (threadErr.get() != null) {
            throw new AssertionError(threadErr.get());
        }

        // Run inside ForkJoinPool.commonPool() directly so inManagedPool() is true for forkJoin
        // failure and parallelFor with threads == 0 (work-stealing path).
        java.util.concurrent.ForkJoinPool.commonPool()
                .submit(() -> {
                    BabbleException err =
                            Assertions.assertThrows(
                                    BabbleException.class,
                                    () ->
                                            PlatformRuntime.current()
                                                    .forkJoin(
                                                            new Callable[] {
                                                                () -> {
                                                                    throw new BabbleException(
                                                                            "fj-managed");
                                                                },
                                                                () -> 1
                                                            }));
                    Assertions.assertEquals("fj-managed", err.getMessage());

                    AtomicInteger total = new AtomicInteger();
                    PlatformRuntime.current()
                            .parallelFor(40, 0, 4, (l, h) -> total.addAndGet(h - l));
                    Assertions.assertEquals(40, total.get());
                })
                .get();
    }

    @Test
    public void parallelSupportCoversRangeEdgeCasesAndSingleWorkerFastPaths() {
        Assertions.assertTrue(
                org.babblelang.runtime.jvm.ParallelSupport.mapRange(5, 2, i -> i, 0, 0).isEmpty());
        Assertions.assertTrue(
                org.babblelang.runtime.jvm.ParallelSupport.mapLongRange(5L, 2L, i -> i, 0, 0)
                        .isEmpty());
        BabbleException tooLarge =
                Assertions.assertThrows(
                        BabbleException.class,
                        () ->
                                org.babblelang.runtime.jvm.ParallelSupport.mapLongRange(
                                        0L, (long) Integer.MAX_VALUE + 2L, i -> i, 0, 0));
        Assertions.assertTrue(tooLarge.getMessage().contains("Parallel range too large"));
        Assertions.assertTrue(
                org.babblelang.runtime.jvm.ParallelSupport.filterRange(5, 2, i -> true, 0, 0)
                        .isEmpty());
        Assertions.assertEquals(
                7,
                org.babblelang.runtime.jvm.ParallelSupport.reduceRange(
                        5, 2, 7, i -> i, Integer::sum, 0, 0));
        Assertions.assertEquals(
                16,
                org.babblelang.runtime.jvm.ParallelSupport.reduceRange(
                        0, 4, 10, i -> i, Integer::sum, 1, 1));
        Assertions.assertEquals(
                16,
                org.babblelang.runtime.jvm.ParallelSupport.reduceRange(
                        0, 4, 10, i -> i, Integer::sum, 2, 10));

        // Inclusive MAX_VALUE ranges fall back cleanly without int/long overflow.
        org.babblelang.runtime.jvm.IntRange<Integer> maxIntRange =
                org.babblelang.runtime.jvm.Ranges.ofInt(
                        Integer.MAX_VALUE - 1, Integer.MAX_VALUE, true);
        Assertions.assertEquals(
                java.util.List.of(Integer.MAX_VALUE - 1, Integer.MAX_VALUE),
                org.babblelang.runtime.jvm.ParallelSupport.mapIntRange(maxIntRange, i -> i, 2, 1));

        org.babblelang.runtime.jvm.LongRange maxLongRange =
                org.babblelang.runtime.jvm.Ranges.ofLong(Long.MAX_VALUE - 1L, Long.MAX_VALUE, true);
        Assertions.assertEquals(
                java.util.List.of(Long.MAX_VALUE - 1L, Long.MAX_VALUE),
                org.babblelang.runtime.jvm.ParallelSupport.mapLongRangeObj(
                        maxLongRange, i -> i, 2, 1));

        // Exclusive LongRange fast path & descending LongRange fallback.
        org.babblelang.runtime.jvm.LongRange exclLong =
                org.babblelang.runtime.jvm.Ranges.ofLong(1L, 4L, false);
        Assertions.assertEquals(
                java.util.List.of(1L, 2L, 3L),
                org.babblelang.runtime.jvm.ParallelSupport.mapLongRangeObj(exclLong, i -> i, 2, 1));
        org.babblelang.runtime.jvm.LongRange revLong =
                (org.babblelang.runtime.jvm.LongRange)
                        org.babblelang.runtime.jvm.Ranges.ofLong(1L, 3L, true).reversed();
        Assertions.assertEquals(
                java.util.List.of(3L, 2L, 1L),
                org.babblelang.runtime.jvm.ParallelSupport.mapLongRangeObj(revLong, i -> i, 2, 1));
    }
}
