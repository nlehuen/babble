package org.babblelang.runtime.jvm;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Adaptive persistent spin-wait worker pool ({@code BIP075-D10}, {@code BIP076-D6}) shared by
 * {@link PlatformRuntime.Jdk25PlatformRuntime}, {@code CpuFloatKernels}, and {@code
 * NativeQuantKernels}.
 *
 * <p>Strictly {@code java.base}-only. Lazily spawns daemon workers on first multi-worker dispatch,
 * eliminates {@code ForkJoinPool.commonPool()} park/unpark latency across tight consecutive
 * barriers, and parks workers cleanly via {@link LockSupport#parkNanos} during idle periods so idle
 * CPU drops to 0%.
 */
public final class SpinPool {
    @FunctionalInterface
    public interface Task {
        void run(int workerId, int activeWorkers);
    }

    public static final SpinPool INSTANCE = new SpinPool();

    private static final int SPIN_ITERS = 16_000;
    private static final long PARK_NANOS = 50_000L;
    private static final long BARRIER_PARK_NANOS = 10_000L;
    private static final int PARKED_STRIDE = 16;

    private static final class SpinWorker extends Thread {
        final SpinPool pool;

        SpinWorker(SpinPool pool, Runnable target, String name) {
            super(target, name);
            this.pool = pool;
            setDaemon(true);
        }
    }

    private static final class Dispatch {
        final int epoch;
        final int activeWorkers;
        final Task task;
        final AtomicInteger doneCount = new AtomicInteger(0);
        final AtomicReference<Throwable> workerFailure = new AtomicReference<>();

        Dispatch(int epoch, int activeWorkers, Task task) {
            this.epoch = epoch;
            this.activeWorkers = activeWorkers;
            this.task = task;
        }
    }

    private final int maxThreads;
    private final int decodeThreads;
    private final int nativeDecodeThreads;
    private final int prefillThreads;
    private final SpinWorker[] workers;
    private final AtomicIntegerArray parked;
    private final AtomicInteger parkedCount = new AtomicInteger(0);
    private final ReentrantLock dispatchLock = new ReentrantLock();

    private int spawnedCount;
    private int epochCounter;
    private volatile Dispatch currentDispatch;

    private SpinPool() {
        this(
                Math.max(1, Runtime.getRuntime().availableProcessors()),
                System.getProperty("babble.vector.threads"),
                System.getProperty("babble.vector.decodeThreads"),
                System.getProperty("babble.vector.prefillThreads"));
    }

    SpinPool(int avail, String allProp, String decProp, String preProp) {
        int clampedAvail = Math.max(1, avail);
        int[] counts = resolveThreadCounts(clampedAvail, allProp, decProp, preProp);
        this.decodeThreads = counts[0];
        this.nativeDecodeThreads = counts[1];
        this.prefillThreads = counts[2];
        this.maxThreads = clampedAvail;

        this.workers = new SpinWorker[clampedAvail - 1];
        this.parked = new AtomicIntegerArray(clampedAvail * PARKED_STRIDE);
    }

    static int[] resolveThreadCounts(int avail, String allProp, String decProp, String preProp) {
        int defaultThreads =
                avail >= 16 ? (avail * 3) / 4 : (avail >= 4 ? Math.max(1, avail / 2) : avail);
        int override = parsePositiveInt(allProp);
        int decOverride = parsePositiveInt(decProp);
        int preOverride = parsePositiveInt(preProp);
        int nativeDecDefault = avail >= 16 ? avail / 2 : defaultThreads;
        int dec = pickPositive(decOverride, override, defaultThreads);
        int nativeDec = pickPositive(decOverride, override, nativeDecDefault);
        int pre = pickPositive(preOverride, override, defaultThreads);
        return new int[] {
            Math.min(avail, dec), Math.min(avail, nativeDec), Math.min(avail, pre),
        };
    }

    private static int pickPositive(int specific, int general, int fallback) {
        return Math.max(1, specific > 0 ? specific : (general > 0 ? general : fallback));
    }

    static int parsePositiveInt(String v) {
        if (v == null || v.isBlank()) {
            return -1;
        }
        try {
            int n = Integer.parseInt(v.trim());
            return n > 0 ? n : -1;
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    public int decodeThreads() {
        return decodeThreads;
    }

    /** Optimal decode thread count for memory-bandwidth-bound native VNNI/DotProd GEMV. */
    public int nativeDecodeThreads() {
        return nativeDecodeThreads;
    }

    public int prefillThreads() {
        return prefillThreads;
    }

    /** Returns {@code true} if the calling thread is a daemon worker owned by this pool. */
    public boolean isCurrentThreadWorker() {
        return Thread.currentThread() instanceof SpinWorker sw && sw.pool == this;
    }

    /**
     * Runs {@code task} across {@code requestedThreads} workers (including the calling thread as
     * worker {@code 0}). Falls back to synchronous single-thread execution if invoked re-entrantly
     * or while contended by another thread.
     */
    public void run(int requestedThreads, Task task) {
        if (!tryRun(requestedThreads, false, task)) {
            task.run(0, 1);
        }
    }

    /**
     * Attempts to dispatch {@code task} across {@code requestedThreads} workers (including the
     * calling thread as worker {@code 0}). Returns {@code false} if {@code requestedThreads <= 1}
     * (after clamping to {@code [1, maxThreads]}) or if the pool is currently busy, allowing
     * callers such as {@link PlatformRuntime.Jdk25PlatformRuntime#parallelFor} to fall back to
     * {@code ForkJoinPool.commonPool()}.
     *
     * <p>Guarantees structured lifetime: all active workers finish before this method returns or
     * throws. If {@code cancelOnInterrupt} is {@code true} and the calling thread is interrupted,
     * active workers are interrupted, awaited to completion, the caller interrupt flag is
     * preserved, and {@link PlatformRuntime#interruptedError()} is thrown (unless worker {@code 0}
     * already failed with another throwable).
     */
    public boolean tryRun(int requestedThreads, boolean cancelOnInterrupt, Task task) {
        int n = Math.max(1, Math.min(maxThreads, requestedThreads));
        if (n <= 1
                || dispatchLock.isHeldByCurrentThread()
                || isCurrentThreadWorker()
                || !dispatchLock.tryLock()) {
            return false;
        }
        Dispatch dispatch = null;
        int target = n - 1;
        Throwable callerFailure = null;
        boolean interrupted = false;
        try {
            if (cancelOnInterrupt && Thread.currentThread().isInterrupted()) {
                throw PlatformRuntime.interruptedError();
            }
            int prevEpoch = this.epochCounter;
            int nextEpoch = prevEpoch + 1;
            this.epochCounter = nextEpoch;
            for (int i = spawnedCount; i < target; i++) {
                final int id = i + 1;
                final int initEpoch = prevEpoch;
                SpinWorker w =
                        new SpinWorker(this, () -> workerLoop(id, initEpoch), "babble-spin-" + id);
                workers[i] = w;
                w.start();
            }
            if (target > spawnedCount) {
                spawnedCount = target;
            }

            dispatch = new Dispatch(nextEpoch, n, task);
            this.currentDispatch = dispatch;

            if (parkedCount.get() > 0) {
                for (int i = 0; i < target; i++) {
                    if (parked.get((i + 1) * PARKED_STRIDE) != 0) {
                        LockSupport.unpark(workers[i]);
                    }
                }
            }
            try {
                task.run(0, n);
            } catch (Throwable t) {
                callerFailure = t;
            }
        } finally {
            try {
                if (dispatch != null) {
                    boolean workersInterrupted = false;
                    int waitSpin = 0;
                    while (dispatch.doneCount.get() < target) {
                        if (Thread.interrupted()) {
                            interrupted = true;
                            if (cancelOnInterrupt && !workersInterrupted) {
                                workersInterrupted = true;
                                for (int i = 0; i < target; i++) {
                                    workers[i].interrupt();
                                }
                            }
                        }
                        if (++waitSpin < SPIN_ITERS) {
                            Thread.onSpinWait();
                        } else {
                            LockSupport.parkNanos(BARRIER_PARK_NANOS);
                        }
                    }
                    if (Thread.interrupted()) {
                        interrupted = true;
                    }
                }
            } finally {
                this.currentDispatch = null;
                dispatchLock.unlock();
            }
        }

        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        Throwable wf = dispatch != null ? dispatch.workerFailure.get() : null;
        if (callerFailure != null) {
            if (wf != null && wf != callerFailure) {
                callerFailure.addSuppressed(wf);
            }
            throw sneakyThrow(callerFailure);
        }
        if (wf != null) {
            throw sneakyThrow(wf);
        }
        if (interrupted && cancelOnInterrupt) {
            throw PlatformRuntime.interruptedError();
        }
        return true;
    }

    private void workerLoop(int id, int initialEpoch) {
        int myEpoch = initialEpoch;
        int parkSlot = id * PARKED_STRIDE;
        int spin = 0;
        while (true) {
            Dispatch d;
            while ((d = this.currentDispatch) == null || d.epoch == myEpoch) {
                if (++spin < SPIN_ITERS) {
                    Thread.onSpinWait();
                } else if (spin < SPIN_ITERS + 64) {
                    parked.set(parkSlot, 1);
                    parkedCount.incrementAndGet();
                    try {
                        Dispatch check = this.currentDispatch;
                        if (check == null || check.epoch == myEpoch) {
                            Thread.interrupted();
                            LockSupport.parkNanos(PARK_NANOS);
                        }
                    } finally {
                        parked.set(parkSlot, 0);
                        parkedCount.decrementAndGet();
                    }
                } else {
                    parked.set(parkSlot, 1);
                    parkedCount.incrementAndGet();
                    try {
                        Dispatch check = this.currentDispatch;
                        if (check == null || check.epoch == myEpoch) {
                            Thread.interrupted();
                            LockSupport.park(this);
                        }
                    } finally {
                        parked.set(parkSlot, 0);
                        parkedCount.decrementAndGet();
                    }
                }
            }
            myEpoch = d.epoch;
            if (id < d.activeWorkers) {
                spin = 0;
                Thread.interrupted();
                try {
                    d.task.run(id, d.activeWorkers);
                } catch (Throwable t) {
                    d.workerFailure.compareAndSet(null, t);
                } finally {
                    Thread.interrupted();
                    d.doneCount.incrementAndGet();
                }
            } else if (id >= nativeDecodeThreads) {
                // Excess SMT worker beyond the physical-core hot set: park immediately instead of
                // burning spin cycles on active cores. Keep physical-core workers (id <
                // nativeDecodeThreads) spinning so narrow dispatches (e.g. GQA attention) never
                // force futex unpark storms on the next wide GEMM.
                spin = SPIN_ITERS + 64;
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static <E extends Throwable> RuntimeException sneakyThrow(Throwable t) throws E {
        throw (E) t;
    }
}
