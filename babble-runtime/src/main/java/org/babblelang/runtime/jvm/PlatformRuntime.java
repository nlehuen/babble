package org.babblelang.runtime.jvm;

import java.util.ArrayList;
import java.util.List;
import java.util.ServiceLoader;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinTask;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * Platform execution SPI ({@code BIP018}, {@code BIP043-D8}) for structured parallelism and
 * adaptive dynamic chunking.
 *
 * <p>Lives in {@code babble-runtime} with zero dependencies outside {@code java.base}. Edition
 * overlays (such as a future JDK 28 {@code StructuredTaskScope} provider) plug in via {@link
 * ServiceLoader}; on JDK 25+, {@link Jdk25PlatformRuntime} backs structured fork-join and adaptive
 * chunk claiming on {@link ForkJoinPool}, implementing the exact state-machine invariants verified
 * in {@code formal/BabbleFormal/ParallelProtocol.lean}.
 */
public interface PlatformRuntime {

    /** Consumer invoked on each claimed half-open chunk {@code [lo, hi)}. */
    @FunctionalInterface
    interface IntRangeConsumer {
        void accept(int lo, int hi);
    }

    /**
     * Runs {@code branches} concurrently with structured lifetime and fail-fast cancellation
     * ({@code BIP043-D6}). Every branch completes before this method returns or throws; on failure,
     * the first-observed throwable is rethrown unchanged (preserving checked exception types) with
     * any sibling failures attached as suppressed exceptions.
     */
    Object[] forkJoin(Callable<Object>[] branches);

    /**
     * Processes {@code [0, count)} using adaptive dynamic chunk claiming across {@code O(cores)}
     * workers (or {@code threads} when {@code threads > 0}, with chunk size {@code chunkSize} when
     * {@code chunkSize > 0}). Guarantees exact single coverage on normal completion and fail-fast
     * cancellation with structured lifetime on failure.
     */
    void parallelFor(int count, int threads, int chunkSize, IntRangeConsumer consumer);

    /**
     * Returns the ambient {@link ScriptRuntime} bound on the current execution context, or {@code
     * null} when none is bound ({@code BIP065-D2}, {@code BIP074-I3}). Backed by {@link
     * ScopedValue}.
     */
    default ScriptRuntime currentScriptRuntimeOrNull() {
        return ScriptRuntime.scopedValueCurrentOrNull();
    }

    /** Runs {@code op} with {@code rt} lexically bound as the ambient {@link ScriptRuntime}. */
    default <R, X extends Throwable> R withScriptRuntime(
            ScriptRuntime rt, ScopedValue.CallableOp<R, X> op) throws X {
        return ScriptRuntime.withScopedValue(rt, op);
    }

    /** Runs {@code action} with {@code rt} lexically bound as the ambient {@link ScriptRuntime}. */
    default void runWithScriptRuntime(ScriptRuntime rt, Runnable action) {
        ScriptRuntime.runWithScopedValue(rt, action);
    }

    /** Returns the active {@link PlatformRuntime} provider. */
    static PlatformRuntime current() {
        return Holder.INSTANCE;
    }

    /**
     * Registers the engine's interruption error factory (e.g. {@code ExecutionInterruptedError}).
     */
    static void setInterruptErrorFactory(Supplier<Error> factory) {
        if (factory != null) {
            Holder.interruptErrorFactory = factory;
        }
    }

    /** Creates the configured interruption error when a parallel wait is interrupted. */
    static Error interruptedError() {
        return Holder.interruptErrorFactory.get();
    }

    /** Computes the adaptive chunk size for {@code count} items across {@code workers} workers. */
    static int adaptiveChunkSize(int count, int workers, int requestedChunkSize) {
        if (requestedChunkSize > 0) {
            return requestedChunkSize;
        }
        if (count <= 0) {
            return 1;
        }
        int targetChunks = Math.max(1, workers * 4);
        return Math.max(1, (count + targetChunks - 1) / targetChunks);
    }

    /** Resolves effective worker count ({@code threads <= 0} uses available processors). */
    static int effectiveWorkers(int requestedThreads, int count) {
        int base =
                requestedThreads > 0
                        ? requestedThreads
                        : Math.max(1, Runtime.getRuntime().availableProcessors());
        return Math.max(1, Math.min(base, Math.max(1, count)));
    }

    /** ServiceLoader holder (initialized once, thread-safe by JVM class initialization). */
    final class Holder {
        static final PlatformRuntime INSTANCE = load();
        static volatile Supplier<Error> interruptErrorFactory =
                () -> new Error("Execution interrupted");

        private Holder() {}

        private static PlatformRuntime load() {
            ServiceLoader<PlatformRuntime> loader = ServiceLoader.load(PlatformRuntime.class);
            for (PlatformRuntime provider : loader) {
                return provider;
            }
            return Jdk25PlatformRuntime.INSTANCE;
        }
    }

    /** Default JDK 25 implementation backed by {@link ForkJoinPool} and {@link ScopedValue}. */
    final class Jdk25PlatformRuntime implements PlatformRuntime {
        public static final Jdk25PlatformRuntime INSTANCE = new Jdk25PlatformRuntime();

        private static final class BabblePool extends ForkJoinPool {
            BabblePool(int parallelism) {
                super(parallelism);
            }
        }

        private static final class TaskHandle {
            final AtomicBoolean started = new AtomicBoolean(false);
            final AtomicReference<Thread> runner = new AtomicReference<>();
            final CountDownLatch done = new CountDownLatch(1);
            Future<?> future;
        }

        private Jdk25PlatformRuntime() {}

        private static boolean inManagedPool() {
            Thread t = Thread.currentThread();
            if (t instanceof java.util.concurrent.ForkJoinWorkerThread fwt) {
                ForkJoinPool pool = fwt.getPool();
                return pool == ForkJoinPool.commonPool() || pool instanceof BabblePool;
            }
            return false;
        }

        @Override
        public Object[] forkJoin(Callable<Object>[] branches) {
            int n = branches.length;
            if (n == 0) {
                return new Object[0];
            }
            if (n == 1) {
                try {
                    return new Object[] {branches[0].call()};
                } catch (Throwable t) {
                    throw rethrow(t);
                }
            }
            Object[] results = new Object[n];
            AtomicBoolean cancelled = new AtomicBoolean(false);
            AtomicReference<Throwable> firstError = new AtomicReference<>();
            List<Throwable> extraErrors = new ArrayList<>();

            if (inManagedPool()) {
                List<TaskHandle> handles = new ArrayList<>(n - 1);
                for (int i = 1; i < n; i++) {
                    final int idx = i;
                    TaskHandle handle = new TaskHandle();
                    handle.future =
                            ForkJoinTask.adapt(
                                            wrapTracked(
                                                    handle,
                                                    cancelled,
                                                    () ->
                                                            runBranch(
                                                                    branches[idx],
                                                                    idx,
                                                                    results,
                                                                    cancelled,
                                                                    firstError,
                                                                    extraErrors)))
                                    .fork();
                    handles.add(handle);
                }
                runBranch(branches[0], 0, results, cancelled, firstError, extraErrors);
                awaitTasks(handles, cancelled, true);
            } else {
                ForkJoinPool pool = ForkJoinPool.commonPool();
                List<TaskHandle> handles = new ArrayList<>(n - 1);
                for (int i = 1; i < n; i++) {
                    final int idx = i;
                    TaskHandle handle = new TaskHandle();
                    handle.future =
                            pool.submit(
                                    wrapTracked(
                                            handle,
                                            cancelled,
                                            () ->
                                                    runBranch(
                                                            branches[idx],
                                                            idx,
                                                            results,
                                                            cancelled,
                                                            firstError,
                                                            extraErrors)));
                    handles.add(handle);
                }
                runBranch(branches[0], 0, results, cancelled, firstError, extraErrors);
                awaitTasks(handles, cancelled, false);
            }

            Throwable err = firstError.get();
            if (err != null) {
                attachSuppressed(err, extraErrors);
                throw rethrow(err);
            }
            return results;
        }

        private static void runBranch(
                Callable<Object> branch,
                int idx,
                Object[] results,
                AtomicBoolean cancelled,
                AtomicReference<Throwable> firstError,
                List<Throwable> extraErrors) {
            if (cancelled.get()) {
                return;
            }
            try {
                results[idx] = branch.call();
            } catch (Throwable t) {
                recordError(t, cancelled, firstError, extraErrors);
            }
        }

        @Override
        public void parallelFor(int count, int threads, int chunkSize, IntRangeConsumer consumer) {
            if (count <= 0) {
                return;
            }
            int workers = effectiveWorkers(threads, count);
            int step = adaptiveChunkSize(count, workers, chunkSize);
            if (workers <= 1 || step >= count) {
                consumer.accept(0, count);
                return;
            }

            AtomicInteger nextIdx = new AtomicInteger(0);
            AtomicBoolean cancelled = new AtomicBoolean(false);
            AtomicReference<Throwable> firstError = new AtomicReference<>();
            List<Throwable> extraErrors = new ArrayList<>();

            Runnable workerLoop =
                    () -> {
                        while (!cancelled.get()) {
                            if (Thread.currentThread().isInterrupted()) {
                                recordError(
                                        PlatformRuntime.interruptedError(),
                                        cancelled,
                                        firstError,
                                        extraErrors);
                                return;
                            }
                            int lo = nextIdx.getAndAdd(step);
                            if (lo >= count) {
                                return;
                            }
                            int hi = Math.min(lo + step, count);
                            try {
                                consumer.accept(lo, hi);
                            } catch (Throwable t) {
                                recordError(t, cancelled, firstError, extraErrors);
                                return;
                            }
                        }
                    };

            if (threads > 0) {
                // Dedicated bounded pool when caller explicitly requests `threads: N`.
                try (BabblePool pool = new BabblePool(workers)) {
                    submitWorkers(pool, workers, workerLoop, cancelled);
                }
            } else if (inManagedPool()) {
                List<TaskHandle> handles = new ArrayList<>(workers - 1);
                for (int w = 1; w < workers; w++) {
                    TaskHandle handle = new TaskHandle();
                    handle.future =
                            ForkJoinTask.adapt(wrapTracked(handle, cancelled, workerLoop)).fork();
                    handles.add(handle);
                }
                workerLoop.run();
                awaitTasks(handles, cancelled, true);
            } else if (!SpinPool.INSTANCE.isCurrentThreadWorker()) {
                ScriptRuntime parentRuntime = ScriptRuntime.currentOrNull();
                int spinWorkers =
                        Runtime.getRuntime().availableProcessors() >= 16
                                ? Math.min(workers, SpinPool.INSTANCE.nativeDecodeThreads())
                                : workers;
                boolean ranOnSpinPool =
                        SpinPool.INSTANCE.tryRun(
                                spinWorkers,
                                true,
                                (wid, active) -> {
                                    if (wid == 0) {
                                        workerLoop.run();
                                    } else {
                                        ScriptRuntime.runWith(parentRuntime, workerLoop);
                                    }
                                });
                if (!ranOnSpinPool) {
                    submitWorkers(ForkJoinPool.commonPool(), workers, workerLoop, cancelled);
                }
            } else {
                submitWorkers(ForkJoinPool.commonPool(), workers, workerLoop, cancelled);
            }

            Throwable err = firstError.get();
            if (err != null) {
                attachSuppressed(err, extraErrors);
                throw rethrow(err);
            }
        }

        private static void submitWorkers(
                ForkJoinPool pool, int workers, Runnable workerLoop, AtomicBoolean cancelled) {
            List<TaskHandle> handles = new ArrayList<>(workers - 1);
            for (int w = 1; w < workers; w++) {
                TaskHandle handle = new TaskHandle();
                handle.future = pool.submit(wrapTracked(handle, cancelled, workerLoop));
                handles.add(handle);
            }
            workerLoop.run();
            awaitTasks(handles, cancelled, false);
        }

        private static Runnable wrapTracked(
                TaskHandle handle, AtomicBoolean cancelled, Runnable body) {
            ScriptRuntime parentRuntime = ScriptRuntime.currentOrNull();
            return () -> {
                if (!handle.started.compareAndSet(false, true)) {
                    return;
                }
                Thread.interrupted();
                synchronized (handle) {
                    handle.runner.set(Thread.currentThread());
                }
                try {
                    if (!cancelled.get()) {
                        ScriptRuntime.runWith(parentRuntime, body);
                    }
                } finally {
                    synchronized (handle) {
                        handle.runner.set(null);
                        Thread.interrupted();
                    }
                    handle.done.countDown();
                }
            };
        }

        private static void cancelAll(List<TaskHandle> handles, AtomicBoolean cancelled) {
            cancelled.set(true);
            for (TaskHandle h : handles) {
                if (h.started.compareAndSet(false, true)) {
                    h.done.countDown();
                    h.future.cancel(false);
                } else {
                    synchronized (h) {
                        Thread t = h.runner.get();
                        if (t != null) {
                            t.interrupt();
                        }
                    }
                    h.future.cancel(false);
                }
            }
        }

        private static void awaitTasks(
                List<TaskHandle> handles, AtomicBoolean cancelled, boolean samePool) {
            boolean interrupted = Thread.interrupted();
            if (interrupted) {
                cancelAll(handles, cancelled);
            }
            for (int i = handles.size() - 1; i >= 0; i--) {
                TaskHandle h = handles.get(i);
                if (samePool) {
                    // Only invoke ForkJoinTask work-stealing join when `h.future` was forked onto
                    // the current ForkJoinWorkerThread's own pool; cross-pool ForkJoinTask.get()
                    // causes OpenJDK's awaitDone to steal unrelated tasks from a foreign caller
                    // ForkJoinPool (such as JUnit Jupiter's test executor pool).
                    ((ForkJoinTask<?>) h.future).quietlyJoin();
                }
                while (true) {
                    try {
                        h.done.await();
                        break;
                    } catch (InterruptedException ie) {
                        interrupted = true;
                        cancelAll(handles, cancelled);
                    }
                }
            }
            if (interrupted) {
                Thread.currentThread().interrupt();
                throw PlatformRuntime.interruptedError();
            }
        }

        private static void recordError(
                Throwable t,
                AtomicBoolean cancelled,
                AtomicReference<Throwable> firstError,
                List<Throwable> extraErrors) {
            cancelled.set(true);
            if (!firstError.compareAndSet(null, t)) {
                synchronized (extraErrors) {
                    extraErrors.add(t);
                }
            }
        }

        private static void attachSuppressed(Throwable first, List<Throwable> extraErrors) {
            synchronized (extraErrors) {
                for (Throwable extra : extraErrors) {
                    if (extra != first) {
                        first.addSuppressed(extra);
                    }
                }
            }
        }

        @SuppressWarnings("unchecked")
        static <E extends Throwable> RuntimeException rethrow(Throwable t) throws E {
            throw (E) t;
        }
    }
}
