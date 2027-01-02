package org.babblelang.tests;

import java.util.List;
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
                def worker = fn io threadsafe (id: int): null -> (
                    var acc: int = 0
                    for i in 0..<20 do (
                        def p = Point(id, i)
                        acc += p.sum() + fib(8)
                    )
                    total.addAndGet(acc)
                    null
                )
                def t1 = java.lang.Thread(fn io threadsafe (): null -> (worker(1)))
                def t2 = java.lang.Thread(fn io threadsafe (): null -> (worker(2)))
                def t3 = java.lang.Thread(fn io threadsafe (): null -> (worker(3)))
                def t4 = java.lang.Thread(fn io threadsafe (): null -> (worker(4)))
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

        java.io.IOException checkedDirect =
                Assertions.assertThrows(
                        java.io.IOException.class,
                        () ->
                                PlatformRuntime.current()
                                        .forkJoin(
                                                new Callable[] {
                                                    () -> {
                                                        throw new java.io.IOException(
                                                                "checked-boom");
                                                    }
                                                }));
        Assertions.assertEquals("checked-boom", checkedDirect.getMessage());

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

    @Test
    @SuppressWarnings("unchecked")
    public void
            platformRuntimeInterruptCancelsAndJoinsRunningBranchesWithExecutionInterruptedError()
                    throws Exception {
        // 1. Interrupting a Babble `parallel` expression with a spinning branch in INTERPRET mode
        //    must stop the worker, preserve the interrupt flag, and throw
        //    ExecutionInterruptedError.
        String source =
                """
                def spin = fn (): int -> (
                    var i = 0
                    forever (while true do (i += 1))
                    i
                )
                parallel (
                    def a = 1
                    def b = spin()
                )
                """;
        BabbleScriptEngine engine =
                (BabbleScriptEngine)
                        new org.babblelang.engine.BabbleScriptEngineFactory().getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, BabbleScriptEngine.Mode.INTERPRET);
        javax.script.CompiledScript compiled = engine.compile(source);
        java.util.concurrent.atomic.AtomicReference<Throwable> thrown =
                new java.util.concurrent.atomic.AtomicReference<>();
        AtomicBoolean interruptPreserved = new AtomicBoolean(false);
        Thread runner =
                new Thread(() -> {
                    try {
                        compiled.eval();
                    } catch (Throwable t) {
                        thrown.set(t);
                        interruptPreserved.set(Thread.currentThread().isInterrupted());
                        Thread.interrupted();
                    }
                });
        runner.start();
        Thread.sleep(60);
        runner.interrupt();
        runner.join(5_000);
        Assertions.assertFalse(runner.isAlive(), "Interrupted parallel runner must exit promptly");
        Assertions.assertInstanceOf(
                org.babblelang.engine.ExecutionInterruptedError.class,
                thrown.get(),
                "Expected ExecutionInterruptedError, got: " + thrown.get());
        Assertions.assertTrue(
                interruptPreserved.get(), "Caller thread interrupt flag must be preserved");

        // 2. Direct PlatformRuntime.forkJoin interruption: verify structured lifetime (worker exits
        //    before forkJoin throws) and unstarted-task cancellation in cancelAll.
        CountDownLatch workerStarted = new CountDownLatch(1);
        AtomicInteger activeWorkers = new AtomicInteger(0);
        java.util.concurrent.atomic.AtomicReference<Throwable> fjErr =
                new java.util.concurrent.atomic.AtomicReference<>();
        AtomicBoolean fjInterrupted = new AtomicBoolean(false);
        Thread fjRunner =
                new Thread(() -> {
                    try {
                        PlatformRuntime.current()
                                .forkJoin(
                                        new Callable[] {
                                            () -> {
                                                workerStarted.await();
                                                return 1;
                                            },
                                            () -> {
                                                activeWorkers.incrementAndGet();
                                                try {
                                                    workerStarted.countDown();
                                                    Thread.sleep(30_000);
                                                    return 2;
                                                } finally {
                                                    activeWorkers.decrementAndGet();
                                                }
                                            }
                                        });
                    } catch (Throwable t) {
                        fjErr.set(t);
                        fjInterrupted.set(Thread.currentThread().isInterrupted());
                        Thread.interrupted();
                    }
                });
        fjRunner.start();
        Assertions.assertTrue(
                workerStarted.await(5, java.util.concurrent.TimeUnit.SECONDS),
                "Worker branch did not start");
        Thread.sleep(30);
        fjRunner.interrupt();
        fjRunner.join(5_000);
        Assertions.assertFalse(fjRunner.isAlive(), "Interrupted forkJoin thread must exit");
        Assertions.assertInstanceOf(
                org.babblelang.engine.ExecutionInterruptedError.class, fjErr.get());
        Assertions.assertTrue(fjInterrupted.get());
        Assertions.assertEquals(
                0, activeWorkers.get(), "Structured lifetime: worker must exit before throw");

        // 3. Pre-interrupted thread entering parallelFor cancels queued workers immediately.
        java.util.concurrent.atomic.AtomicReference<Throwable> preErr =
                new java.util.concurrent.atomic.AtomicReference<>();
        AtomicBoolean preInterrupted = new AtomicBoolean(false);
        Thread preRunner =
                new Thread(() -> {
                    Thread.currentThread().interrupt();
                    try {
                        PlatformRuntime.current().parallelFor(100, 2, 1, (lo, hi) -> {});
                    } catch (Throwable t) {
                        preErr.set(t);
                        preInterrupted.set(Thread.currentThread().isInterrupted());
                        Thread.interrupted();
                    }
                });
        preRunner.start();
        preRunner.join(5_000);
        Assertions.assertInstanceOf(
                org.babblelang.engine.ExecutionInterruptedError.class, preErr.get());
        Assertions.assertTrue(preInterrupted.get());
    }

    @Test
    public void parallelSupportRejectsOverflowingIntAndLongRanges() {
        int neg = -2_000_000_000;
        int pos = 2_000_000_000;
        Assertions.assertThrows(
                BabbleException.class,
                () -> org.babblelang.runtime.jvm.ParallelSupport.mapRange(neg, pos, i -> i, 0, 0));
        Assertions.assertThrows(
                BabbleException.class,
                () ->
                        org.babblelang.runtime.jvm.ParallelSupport.filterRange(
                                neg, pos, i -> true, 0, 0));
        Assertions.assertThrows(
                BabbleException.class,
                () ->
                        org.babblelang.runtime.jvm.ParallelSupport.reduceRange(
                                neg, pos, 0, i -> i, Integer::sum, 0, 0));
        Assertions.assertThrows(
                BabbleException.class,
                () ->
                        org.babblelang.runtime.jvm.ParallelSupport.reduceRangeDirect(
                                neg, pos, 0, Integer::sum, 0, 0));
        Assertions.assertThrows(
                BabbleException.class,
                () ->
                        org.babblelang.runtime.jvm.ParallelSupport.forEachRange(
                                neg, pos, i -> {}, 0, 0));

        // Long subtraction overflow (Long.MIN_VALUE ..< 10L wraps to negative in raw subtraction).
        BabbleException longOverflow =
                Assertions.assertThrows(
                        BabbleException.class,
                        () ->
                                org.babblelang.runtime.jvm.ParallelSupport.mapLongRange(
                                        Long.MIN_VALUE, 10L, i -> i, 0, 0));
        Assertions.assertTrue(longOverflow.getMessage().contains("Parallel range too large"));
    }

    @Test
    public void interpreterConcurrentNamedArgsAndLocalEnumCreationAreRaceFree() throws Exception {
        for (int iter = 0; iter < 5; iter++) {
            String source =
                    """
                    def sub = fn (x: int, y: int): int -> (x - y)
                    def makeColor = fn (n: int): int -> (
                        def Color = enum ( def Red; def Green; def Blue )
                        def c = if n % 3 == 0 then (Color.Red) else if n % 3 == 1 then (Color.Green) else (Color.Blue)
                        def m = match c
                            case Color.Red then (10)
                            case Color.Green then (20)
                            case Color.Blue then (30)
                        if c == Color.Red then (m + 1) else (m)
                    )
                    def par = import("std/parallel")
                    def named = par.map(0..<64, fn (i: int): int -> (sub(y: i, x: 100)))
                    def colors = par.map(0..<64, fn (i: int): int -> (makeColor(i)))
                    list(named.get(0), named.get(63), colors.get(0), colors.get(1), colors.get(2))
                    """;
            BabbleScriptEngine engine =
                    (BabbleScriptEngine)
                            new org.babblelang.engine.BabbleScriptEngineFactory().getScriptEngine();
            engine.put(BabbleScriptEngine.MODE, BabbleScriptEngine.Mode.INTERPRET);
            Object result = engine.eval(source);
            Assertions.assertEquals(java.util.List.of(100, 37, 11, 20, 30), result);
        }
    }

    @Test
    public void interpreterParallelFailureReportsBranchLineNotParallelKeyword() throws Exception {
        String source =
                """
                def zero = 0
                parallel (
                    def a = 1
                    def b = 1 // zero
                )
                """;
        for (BabbleScriptEngine.Mode mode :
                new BabbleScriptEngine.Mode[] {
                    BabbleScriptEngine.Mode.INTERPRET, BabbleScriptEngine.Mode.COMPILE
                }) {
            BabbleScriptEngine engine =
                    (BabbleScriptEngine)
                            new org.babblelang.engine.BabbleScriptEngineFactory().getScriptEngine();
            engine.put(BabbleScriptEngine.MODE, mode);
            org.babblelang.engine.DiagnosticScriptException ex =
                    Assertions.assertThrows(
                            org.babblelang.engine.DiagnosticScriptException.class,
                            () -> engine.eval(source));
            Assertions.assertEquals(
                    4,
                    ex.getLineNumber(),
                    "Failing line in "
                            + mode
                            + " should be line 4 (branch expression), frames="
                            + ex.frames());
            Assertions.assertTrue(
                    ex.frames().stream()
                            .anyMatch(f -> "<parallel>".equals(f.symbolName()) && f.line() == 4),
                    "Expected <parallel> frame at line 4 in " + mode + ", got: " + ex.frames());
        }

        // Branch 0 failure also reports exact branch line.
        String branch0Source =
                """
                def zero = 0
                parallel (
                    def a = 1 // zero
                    def b = 2
                )
                """;
        BabbleScriptEngine interp =
                (BabbleScriptEngine)
                        new org.babblelang.engine.BabbleScriptEngineFactory().getScriptEngine();
        interp.put(BabbleScriptEngine.MODE, BabbleScriptEngine.Mode.INTERPRET);
        org.babblelang.engine.DiagnosticScriptException b0 =
                Assertions.assertThrows(
                        org.babblelang.engine.DiagnosticScriptException.class,
                        () -> interp.eval(branch0Source));
        Assertions.assertEquals(3, b0.getLineNumber(), "Branch 0 failing line: " + b0.frames());
    }

    private static final class ExternalMutationFixtures {
        static final int[] BUF = new int[1];
        static final Box BOX = new Box();

        static final class Box {
            @SuppressWarnings("UnusedVariable") // Bytecode-analysis test fixture field.
            int x;
        }

        @SuppressWarnings("unused")
        static void putArray(int v) {
            BUF[0] = v;
        }

        @SuppressWarnings("unused")
        static void putField(int v) {
            BOX.x = v;
        }

        @SuppressWarnings("unused")
        static int pureAdd(int a, int b) {
            return a + b;
        }
    }

    @Test
    public void bytecodeEffectAnalyzerRejectsExternalArrayStoreFromThreadsafe() throws Exception {
        java.lang.reflect.Method putArray =
                ExternalMutationFixtures.class.getDeclaredMethod("putArray", int.class);
        java.lang.reflect.Method putField =
                ExternalMutationFixtures.class.getDeclaredMethod("putField", int.class);
        java.lang.reflect.Method pureAdd =
                ExternalMutationFixtures.class.getDeclaredMethod("pureAdd", int.class, int.class);

        org.babblelang.analysis.interop.BytecodeEffectAnalyzer.Result arrayRes =
                org.babblelang.analysis.interop.BytecodeEffectAnalyzer.analyze(putArray);
        Assertions.assertFalse(
                arrayRes.effects().isThreadsafe(),
                "Method writing to static final int[] must not be inferred THREADSAFE");
        Assertions.assertFalse(arrayRes.effects().isHermetic());

        org.babblelang.analysis.interop.BytecodeEffectAnalyzer.Result fieldRes =
                org.babblelang.analysis.interop.BytecodeEffectAnalyzer.analyze(putField);
        Assertions.assertFalse(
                fieldRes.effects().isThreadsafe(),
                "Method writing to field of static final Box must not be inferred THREADSAFE");
        Assertions.assertFalse(fieldRes.effects().isHermetic());

        org.babblelang.analysis.interop.BytecodeEffectAnalyzer.Result pureRes =
                org.babblelang.analysis.interop.BytecodeEffectAnalyzer.analyze(pureAdd);
        Assertions.assertTrue(
                pureRes.effects().isThreadsafe(),
                "Pure arithmetic method should be inferred THREADSAFE");
    }

    @Test
    @SuppressWarnings("unchecked")
    public void foreignForkJoinPoolDoesNotStealCallerTasksAndIsolatesInterpreterFrames()
            throws Exception {
        // 1. A foreign 1-thread ForkJoinPool (such as JUnit Jupiter's test executor pool) invoking
        //    PlatformRuntime.forkJoin must NOT steal queued sibling tasks re-entrantly on the same
        //    foreign ForkJoinWorkerThread while blocked waiting for commonPool branches.
        try (java.util.concurrent.ForkJoinPool foreignPool =
                new java.util.concurrent.ForkJoinPool(1)) {
            AtomicBoolean task1InFlight = new AtomicBoolean(false);
            AtomicBoolean stolenReentrantly = new AtomicBoolean(false);
            CountDownLatch branchEntered = new CountDownLatch(1);
            CountDownLatch allowBranchFinish = new CountDownLatch(1);

            java.util.concurrent.Future<Integer> f1 =
                    foreignPool.submit(() -> {
                        task1InFlight.set(true);
                        try {
                            Object[] res =
                                    PlatformRuntime.current()
                                            .forkJoin(
                                                    new Callable[] {
                                                        () -> 20,
                                                        () -> {
                                                            branchEntered.countDown();
                                                            allowBranchFinish.await();
                                                            return 22;
                                                        }
                                                    });
                            return (int) res[0] + (int) res[1];
                        } finally {
                            task1InFlight.set(false);
                        }
                    });
            Assertions.assertTrue(
                    branchEntered.await(5, java.util.concurrent.TimeUnit.SECONDS),
                    "commonPool branch did not start");
            java.util.concurrent.Future<List<String>> f2 =
                    foreignPool.submit(() -> {
                        if (task1InFlight.get()) {
                            stolenReentrantly.set(true);
                        }
                        BabbleScriptEngine inner =
                                (BabbleScriptEngine)
                                        new org.babblelang.engine.BabbleScriptEngineFactory()
                                                .getScriptEngine();
                        inner.put(BabbleScriptEngine.MODE, BabbleScriptEngine.Mode.INTERPRET);
                        org.babblelang.engine.DiagnosticScriptException ex =
                                Assertions.assertThrows(
                                        org.babblelang.engine.DiagnosticScriptException.class,
                                        () ->
                                                inner.eval(
                                                        """
                                                        def Box = class (def v: int) (
                                                            def run = fn (): int -> (
                                                                (fn (): int -> ( 10 // this.v ))()
                                                            )
                                                        )
                                                        Box(0).run()
                                                        """));
                        return ex.frames().stream()
                                .map(org.babblelang.common.BabbleFrame::format)
                                .toList();
                    });
            Thread.sleep(30);
            allowBranchFinish.countDown();
            Assertions.assertEquals(42, f1.get());
            Assertions.assertFalse(
                    stolenReentrantly.get(),
                    "Foreign ForkJoinPool worker must not steal sibling tasks during forkJoin");
            Assertions.assertEquals(
                    List.of(
                            "at run.<fn> (<input>:3)",
                            "at Box.run (<input>:3)",
                            "at <module> (<input>:6)"),
                    f2.get());
        }

        // 2. Re-entrant independent BabbleScriptEngine.eval on the same thread (e.g. via a Java
        //    host callback) and nested interpreted parallel (...) work-stealing in commonPool must
        //    isolate InterpreterFrames across roots without leaking outer <module> frames.
        Runnable nestedCallback =
                () -> {
                    BabbleScriptEngine inner =
                            (BabbleScriptEngine)
                                    new org.babblelang.engine.BabbleScriptEngineFactory()
                                            .getScriptEngine();
                    inner.put(BabbleScriptEngine.MODE, BabbleScriptEngine.Mode.INTERPRET);
                    org.babblelang.engine.DiagnosticScriptException ex =
                            Assertions.assertThrows(
                                    org.babblelang.engine.DiagnosticScriptException.class,
                                    () ->
                                            inner.eval(
                                                    """
                                                    def Box = class (def v: int) (
                                                        def run = fn (): int -> (
                                                            (fn (): int -> ( 10 // this.v ))()
                                                        )
                                                    )
                                                    Box(0).run()
                                                    """));
                    Assertions.assertEquals(
                            List.of(
                                    "at run.<fn> (<input>:3)",
                                    "at Box.run (<input>:3)",
                                    "at <module> (<input>:6)"),
                            ex.frames().stream()
                                    .map(org.babblelang.common.BabbleFrame::format)
                                    .toList());
                };
        BabbleScriptEngine outer =
                (BabbleScriptEngine)
                        new org.babblelang.engine.BabbleScriptEngineFactory().getScriptEngine();
        outer.put(BabbleScriptEngine.MODE, BabbleScriptEngine.Mode.INTERPRET);
        outer.put("cb", nestedCallback);
        outer.eval(
                """
                def r = cb as java.lang.Runnable
                def res = parallel (
                    def a = parallel (def p = 3; def q = 4) then (p + q)
                    def b = parallel (def u = 5; def v = 6) then (u + v)
                ) then (a + b)
                r.run()
                """);
    }

    @Test
    @org.junit.jupiter.api.parallel.ResourceLock(org.junit.jupiter.api.parallel.Resources.GLOBAL)
    public void spinPoolHandlesContentionNestedParallelForErrorsAndInterruptsSafely()
            throws Exception {
        org.babblelang.runtime.jvm.SpinPool pool = org.babblelang.runtime.jvm.SpinPool.INSTANCE;
        Assertions.assertFalse(pool.isCurrentThreadWorker());
        Assertions.assertTrue(pool.decodeThreads() >= 1);
        Assertions.assertTrue(pool.nativeDecodeThreads() >= 1);
        Assertions.assertTrue(pool.prefillThreads() >= 1);

        // 1. Nested SpinPool.run falls back cleanly; nested PlatformRuntime.parallelFor inside
        //    a SpinPool worker falls back to ForkJoinPool without deadlock and covers all items.
        int n = 64;
        AtomicIntegerArray nestedCounts = new AtomicIntegerArray(n);
        AtomicBoolean sawWorkerThread = new AtomicBoolean(false);
        pool.run(
                Math.max(2, Runtime.getRuntime().availableProcessors()),
                (wid, active) -> {
                    if (wid > 0) {
                        sawWorkerThread.set(pool.isCurrentThreadWorker());
                    }
                    // Re-entrant SpinPool.run must execute synchronously on (0, 1)
                    AtomicInteger reentrantActive = new AtomicInteger();
                    pool.run(4, (rw, ra) -> reentrantActive.set(ra));
                    Assertions.assertEquals(1, reentrantActive.get());

                    if (wid == 0) {
                        PlatformRuntime.current()
                                .parallelFor(
                                        n,
                                        0,
                                        4,
                                        (lo, hi) -> {
                                            for (int i = lo; i < hi; i++) {
                                                nestedCounts.incrementAndGet(i);
                                            }
                                        });
                    }
                });
        for (int i = 0; i < n; i++) {
            Assertions.assertEquals(1, nestedCounts.get(i));
        }

        // 2. Contended SpinPool: while one thread holds dispatchLock inside tryRun, a second
        //    thread's parallelFor falls back to ForkJoinPool.commonPool() and completes.
        if (Runtime.getRuntime().availableProcessors() >= 2) {
            CountDownLatch lockHeld = new CountDownLatch(1);
            CountDownLatch releaseLock = new CountDownLatch(1);
            java.util.concurrent.atomic.AtomicReference<Throwable> holderErr =
                    new java.util.concurrent.atomic.AtomicReference<>();
            Thread holder =
                    new Thread(() -> {
                        try {
                            while (!pool.tryRun(
                                    2,
                                    false,
                                    (wid, active) -> {
                                        if (wid == 0) {
                                            lockHeld.countDown();
                                            try {
                                                releaseLock.await(
                                                        5, java.util.concurrent.TimeUnit.SECONDS);
                                            } catch (InterruptedException ie) {
                                                Thread.currentThread().interrupt();
                                            }
                                        }
                                    })) {
                                Thread.yield();
                            }
                        } catch (Throwable t) {
                            holderErr.set(t);
                        }
                    });
            holder.start();
            Assertions.assertTrue(lockHeld.await(5, java.util.concurrent.TimeUnit.SECONDS));
            try {
                AtomicIntegerArray fallbackCounts = new AtomicIntegerArray(32);
                Assertions.assertFalse(pool.tryRun(2, false, (w, a) -> {}));
                PlatformRuntime.current()
                        .parallelFor(
                                32,
                                0,
                                4,
                                (lo, hi) -> {
                                    for (int i = lo; i < hi; i++) {
                                        fallbackCounts.incrementAndGet(i);
                                    }
                                });
                for (int i = 0; i < 32; i++) {
                    Assertions.assertEquals(1, fallbackCounts.get(i));
                }
            } finally {
                releaseLock.countDown();
                holder.join(5_000);
            }
            Assertions.assertNull(holderErr.get());

            // 3. Structured lifetime when worker 0 throws an Error: barrier waits for worker 1.
            AtomicInteger activeWorkers = new AtomicInteger();
            CountDownLatch worker1Entered = new CountDownLatch(1);
            AssertionError err =
                    Assertions.assertThrows(
                            AssertionError.class,
                            () ->
                                    pool.tryRun(
                                            2,
                                            false,
                                            (wid, active) -> {
                                                activeWorkers.incrementAndGet();
                                                try {
                                                    if (wid == 0) {
                                                        worker1Entered.await();
                                                        throw new AssertionError("worker0-error");
                                                    } else {
                                                        worker1Entered.countDown();
                                                        Thread.sleep(20);
                                                    }
                                                } catch (InterruptedException ie) {
                                                    Thread.currentThread().interrupt();
                                                } finally {
                                                    activeWorkers.decrementAndGet();
                                                }
                                            }));
            Assertions.assertEquals("worker0-error", err.getMessage());
            Assertions.assertEquals(0, activeWorkers.get());

            // 4. Interrupting caller during parallelFor on SpinPool cancels & awaits worker 1.
            new org.babblelang.engine.BabbleScriptEngineFactory().getScriptEngine();
            CountDownLatch pfWorkerStarted = new CountDownLatch(1);
            AtomicInteger pfActive = new AtomicInteger();
            java.util.concurrent.atomic.AtomicReference<Throwable> pfThrown =
                    new java.util.concurrent.atomic.AtomicReference<>();
            AtomicBoolean pfInterrupted = new AtomicBoolean(false);
            Thread pfCaller =
                    new Thread(() -> {
                        try {
                            PlatformRuntime.current()
                                    .parallelFor(
                                            16,
                                            0,
                                            1,
                                            (lo, hi) -> {
                                                pfActive.incrementAndGet();
                                                try {
                                                    if (lo > 0) {
                                                        pfWorkerStarted.countDown();
                                                    }
                                                    Thread.sleep(10_000);
                                                } catch (InterruptedException ie) {
                                                    Thread.currentThread().interrupt();
                                                } finally {
                                                    pfActive.decrementAndGet();
                                                }
                                            });
                        } catch (Throwable t) {
                            pfThrown.set(t);
                            pfInterrupted.set(Thread.currentThread().isInterrupted());
                            Thread.interrupted();
                        }
                    });
            pfCaller.start();
            Assertions.assertTrue(pfWorkerStarted.await(5, java.util.concurrent.TimeUnit.SECONDS));
            pfCaller.interrupt();
            pfCaller.join(5_000);
            Assertions.assertFalse(pfCaller.isAlive());
            Assertions.assertInstanceOf(
                    org.babblelang.engine.ExecutionInterruptedError.class, pfThrown.get());
            Assertions.assertTrue(pfInterrupted.get());
            Assertions.assertEquals(0, pfActive.get());

            // 5. PlatformRuntime edge cases: zero-count adaptiveChunkSize, null interrupt factory
            //    no-op, and parallelFor work-stealing inside ForkJoinPool.commonPool().
            Assertions.assertEquals(1, PlatformRuntime.adaptiveChunkSize(0, 4, 0));
            Assertions.assertEquals(1, PlatformRuntime.adaptiveChunkSize(-5, 2, 0));
            PlatformRuntime.setInterruptErrorFactory(null);
            AtomicInteger commonSum = new AtomicInteger();
            java.util.concurrent.ForkJoinPool.commonPool()
                    .submit(() ->
                            PlatformRuntime.current()
                                    .parallelFor(
                                            64,
                                            0,
                                            4,
                                            (lo, hi) -> {
                                                for (int i = lo; i < hi; i++) {
                                                    commonSum.addAndGet(i);
                                                }
                                            }))
                    .get(5, java.util.concurrent.TimeUnit.SECONDS);
            Assertions.assertEquals(63 * 64 / 2, commonSum.get());
        }
    }
}
