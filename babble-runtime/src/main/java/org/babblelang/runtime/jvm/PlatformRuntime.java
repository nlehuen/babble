package org.babblelang.runtime.jvm;

import java.util.ArrayList;
import java.util.List;
import java.util.ServiceLoader;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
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
 * ServiceLoader}; on JDK 21, {@link Jdk21PlatformRuntime} backs structured fork-join and adaptive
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
     * null} when none is bound ({@code BIP065-D2}). Default JDK 21 carrier uses {@link
     * ThreadLocal}; a JDK 25+ provider can override carrier hooks with {@code ScopedValue}.
     */
    default ScriptRuntime currentScriptRuntimeOrNull() {
        return ScriptRuntime.threadLocalCurrentOrNull();
    }

    /** Installs {@code rt} as the ambient {@link ScriptRuntime}, returning the previous binding. */
    default ScriptRuntime enterScriptRuntime(ScriptRuntime rt) {
        return ScriptRuntime.enterThreadLocal(rt);
    }

    /**
     * Restores the ambient {@link ScriptRuntime} previously returned by {@link
     * #enterScriptRuntime}.
     */
    default void restoreScriptRuntime(ScriptRuntime previous) {
        ScriptRuntime.restoreThreadLocal(previous);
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
            return Jdk21PlatformRuntime.INSTANCE;
        }
    }

    /** Default JDK 21 implementation backed by {@link ForkJoinPool}. */
    final class Jdk21PlatformRuntime implements PlatformRuntime {
        public static final Jdk21PlatformRuntime INSTANCE = new Jdk21PlatformRuntime();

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

        private Jdk21PlatformRuntime() {}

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
                awaitTasks(handles, cancelled, firstError, extraErrors);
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
                awaitTasks(handles, cancelled, firstError, extraErrors);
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
                    submitWorkers(pool, workers, workerLoop, cancelled, firstError, extraErrors);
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
                awaitTasks(handles, cancelled, firstError, extraErrors);
            } else {
                submitWorkers(
                        ForkJoinPool.commonPool(),
                        workers,
                        workerLoop,
                        cancelled,
                        firstError,
                        extraErrors);
            }

            Throwable err = firstError.get();
            if (err != null) {
                attachSuppressed(err, extraErrors);
                throw rethrow(err);
            }
        }

        private static void submitWorkers(
                ForkJoinPool pool,
                int workers,
                Runnable workerLoop,
                AtomicBoolean cancelled,
                AtomicReference<Throwable> firstError,
                List<Throwable> extraErrors) {
            List<TaskHandle> handles = new ArrayList<>(workers - 1);
            for (int w = 1; w < workers; w++) {
                TaskHandle handle = new TaskHandle();
                handle.future = pool.submit(wrapTracked(handle, cancelled, workerLoop));
                handles.add(handle);
            }
            workerLoop.run();
            awaitTasks(handles, cancelled, firstError, extraErrors);
        }

        private static Runnable wrapTracked(
                TaskHandle handle, AtomicBoolean cancelled, Runnable body) {
            ScriptRuntime parentRuntime = ScriptRuntime.currentOrNull();
            return () -> {
                if (!handle.started.compareAndSet(false, true)) {
                    return;
                }
                handle.runner.set(Thread.currentThread());
                ScriptRuntime prevRuntime = ScriptRuntime.enter(parentRuntime);
                try {
                    if (!cancelled.get()) {
                        body.run();
                    }
                } finally {
                    ScriptRuntime.restore(prevRuntime);
                    handle.runner.set(null);
                    Thread.interrupted();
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
                    Thread t = h.runner.get();
                    if (t != null) {
                        t.interrupt();
                    }
                    h.future.cancel(true);
                }
            }
        }

        private static void awaitTasks(
                List<TaskHandle> handles,
                AtomicBoolean cancelled,
                AtomicReference<Throwable> firstError,
                List<Throwable> extraErrors) {
            boolean interrupted = Thread.interrupted();
            if (interrupted) {
                cancelAll(handles, cancelled);
            }
            for (int i = handles.size() - 1; i >= 0; i--) {
                TaskHandle h = handles.get(i);
                while (true) {
                    try {
                        h.future.get();
                        break;
                    } catch (InterruptedException ie) {
                        interrupted = true;
                        cancelAll(handles, cancelled);
                    } catch (CancellationException ce) {
                        break;
                    } catch (ExecutionException ee) {
                        recordError(ee.getCause(), cancelled, firstError, extraErrors);
                        break;
                    }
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
