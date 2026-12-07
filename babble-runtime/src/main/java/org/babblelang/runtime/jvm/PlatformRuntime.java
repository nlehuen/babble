package org.babblelang.runtime.jvm;

import java.util.ArrayList;
import java.util.List;
import java.util.ServiceLoader;
import java.util.concurrent.Callable;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinTask;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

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
     * the first-observed throwable is rethrown directly with any sibling failures attached as
     * suppressed exceptions.
     */
    Object[] forkJoin(Callable<Object>[] branches);

    /**
     * Processes {@code [0, count)} using adaptive dynamic chunk claiming across {@code O(cores)}
     * workers (or {@code threads} when {@code threads > 0}, with chunk size {@code chunkSize} when
     * {@code chunkSize > 0}). Guarantees exact single coverage on normal completion and fail-fast
     * cancellation with structured lifetime on failure.
     */
    void parallelFor(int count, int threads, int chunkSize, IntRangeConsumer consumer);

    /** Returns the active {@link PlatformRuntime} provider. */
    static PlatformRuntime current() {
        return Holder.INSTANCE;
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
                List<ForkJoinTask<?>> tasks = new ArrayList<>(n - 1);
                for (int i = 1; i < n; i++) {
                    final int idx = i;
                    tasks.add(
                            ForkJoinTask.adapt(() ->
                                            runBranch(
                                                    branches[idx],
                                                    idx,
                                                    results,
                                                    cancelled,
                                                    firstError,
                                                    extraErrors))
                                    .fork());
                }
                runBranch(branches[0], 0, results, cancelled, firstError, extraErrors);
                for (int i = tasks.size() - 1; i >= 0; i--) {
                    tasks.get(i).join();
                }
            } else {
                ForkJoinPool pool = ForkJoinPool.commonPool();
                List<Future<?>> futures = new ArrayList<>(n - 1);
                for (int i = 1; i < n; i++) {
                    final int idx = i;
                    futures.add(
                            pool.submit(() ->
                                    runBranch(
                                            branches[idx],
                                            idx,
                                            results,
                                            cancelled,
                                            firstError,
                                            extraErrors)));
                }
                runBranch(branches[0], 0, results, cancelled, firstError, extraErrors);
                awaitFutures(futures, cancelled, firstError, extraErrors);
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
                List<ForkJoinTask<?>> tasks = new ArrayList<>(workers - 1);
                for (int w = 1; w < workers; w++) {
                    tasks.add(ForkJoinTask.adapt(workerLoop).fork());
                }
                workerLoop.run();
                for (int i = tasks.size() - 1; i >= 0; i--) {
                    tasks.get(i).join();
                }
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
            List<Future<?>> futures = new ArrayList<>(workers - 1);
            for (int w = 1; w < workers; w++) {
                futures.add(pool.submit(workerLoop));
            }
            workerLoop.run();
            awaitFutures(futures, cancelled, firstError, extraErrors);
        }

        private static void awaitFutures(
                List<Future<?>> futures,
                AtomicBoolean cancelled,
                AtomicReference<Throwable> firstError,
                List<Throwable> extraErrors) {
            for (Future<?> f : futures) {
                try {
                    f.get();
                } catch (Throwable t) {
                    Throwable cause =
                            t instanceof java.util.concurrent.ExecutionException ee
                                    ? ee.getCause()
                                    : t;
                    recordError(cause, cancelled, firstError, extraErrors);
                }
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

        static RuntimeException rethrow(Throwable t) {
            if (t instanceof RuntimeException re) {
                return re;
            }
            if (t instanceof Error e) {
                throw e;
            }
            return new RuntimeException(t);
        }
    }
}
