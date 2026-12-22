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

    private static final int SPIN_ITERS = 2_000;
    private static final long PARK_NANOS = 50_000L;
    private static final long BARRIER_PARK_NANOS = 10_000L;

    private static final class SpinWorker extends Thread {
        final SpinPool pool;

        SpinWorker(SpinPool pool, Runnable target, String name) {
            super(target, name);
            this.pool = pool;
            setDaemon(true);
        }
    }

    private final int maxThreads;
    private final int decodeThreads;
    private final int nativeDecodeThreads;
    private final int prefillThreads;
    private final SpinWorker[] workers;
    private final AtomicIntegerArray parked;
    private final AtomicInteger epoch = new AtomicInteger(0);
    private final AtomicInteger doneCount = new AtomicInteger(0);
    private final AtomicReference<Throwable> workerFailure = new AtomicReference<>();
    private final ReentrantLock dispatchLock = new ReentrantLock();

    private int spawnedCount;
    private volatile Task currentTask;
    private volatile int activeWorkers;

    private SpinPool() {
        int avail = Math.max(1, Runtime.getRuntime().availableProcessors());
        int defaultThreads =
                avail >= 16 ? (avail * 3) / 4 : (avail >= 4 ? Math.max(1, avail / 2) : avail);
        int override = parsePositiveIntProp("babble.vector.threads");
        int decOverride = parsePositiveIntProp("babble.vector.decodeThreads");
        int preOverride = parsePositiveIntProp("babble.vector.prefillThreads");

        int dec = decOverride > 0 ? decOverride : (override > 0 ? override : defaultThreads);
        int nativeDecDefault = avail >= 16 ? avail / 2 : defaultThreads;
        int nativeDec =
                decOverride > 0 ? decOverride : (override > 0 ? override : nativeDecDefault);
        int pre = preOverride > 0 ? preOverride : (override > 0 ? override : defaultThreads);
        this.decodeThreads = Math.max(1, Math.min(avail, dec));
        this.nativeDecodeThreads = Math.max(1, Math.min(avail, nativeDec));
        this.prefillThreads = Math.max(1, Math.min(avail, pre));
        this.maxThreads = avail;

        this.workers = new SpinWorker[Math.max(0, maxThreads - 1)];
        this.parked = new AtomicIntegerArray(maxThreads);
    }

    private static int parsePositiveIntProp(String key) {
        String v = System.getProperty(key);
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
        boolean dispatched = false;
        int target = n - 1;
        Throwable callerFailure = null;
        boolean interrupted = false;
        try {
            if (cancelOnInterrupt && Thread.currentThread().isInterrupted()) {
                throw PlatformRuntime.interruptedError();
            }
            int curEpoch = epoch.get();
            for (int i = spawnedCount; i < target; i++) {
                final int id = i + 1;
                final int initEpoch = curEpoch;
                SpinWorker w =
                        new SpinWorker(this, () -> workerLoop(id, initEpoch), "babble-spin-" + id);
                workers[i] = w;
                w.start();
            }
            if (target > spawnedCount) {
                spawnedCount = target;
            }

            this.currentTask = task;
            this.activeWorkers = n;
            this.doneCount.set(0);
            this.workerFailure.set(null);
            this.epoch.incrementAndGet();
            dispatched = true;

            for (int i = 0; i < target; i++) {
                if (parked.get(i + 1) != 0) {
                    LockSupport.unpark(workers[i]);
                }
            }
            try {
                task.run(0, n);
            } catch (Throwable t) {
                callerFailure = t;
            }
        } finally {
            try {
                if (dispatched) {
                    boolean workersInterrupted = false;
                    int waitSpin = 0;
                    while (doneCount.get() < target) {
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
                this.currentTask = null;
                dispatchLock.unlock();
            }
        }

        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        if (callerFailure != null) {
            Throwable wf = workerFailure.getAndSet(null);
            if (wf != null && wf != callerFailure) {
                callerFailure.addSuppressed(wf);
            }
            throw sneakyThrow(callerFailure);
        }
        Throwable wf = workerFailure.getAndSet(null);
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
        while (true) {
            int spin = 0;
            int cur;
            while ((cur = epoch.get()) == myEpoch) {
                if (++spin < SPIN_ITERS) {
                    Thread.onSpinWait();
                } else if (spin < SPIN_ITERS + 64) {
                    parked.set(id, 1);
                    if (epoch.get() == myEpoch) {
                        Thread.interrupted();
                        LockSupport.parkNanos(PARK_NANOS);
                    }
                    parked.set(id, 0);
                } else {
                    parked.set(id, 1);
                    if (epoch.get() == myEpoch) {
                        Thread.interrupted();
                        LockSupport.park(this);
                    }
                    parked.set(id, 0);
                }
            }
            myEpoch = cur;
            int n = activeWorkers;
            if (id < n) {
                Task task = currentTask;
                try {
                    if (task != null) {
                        task.run(id, n);
                    }
                } catch (Throwable t) {
                    workerFailure.compareAndSet(null, t);
                } finally {
                    Thread.interrupted();
                    doneCount.incrementAndGet();
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static <E extends Throwable> RuntimeException sneakyThrow(Throwable t) throws E {
        throw (E) t;
    }
}
