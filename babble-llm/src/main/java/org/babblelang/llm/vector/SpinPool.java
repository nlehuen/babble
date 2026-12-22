package org.babblelang.llm.vector;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Adaptive persistent spin-wait worker pool ({@code BIP075-D10}) for {@link VectorTensorBackend}.
 *
 * <p>Eliminates {@code ForkJoinPool.commonPool()} park/unpark latency and 31-thread SMT contention
 * across consecutive quantized GEMV barriers (empirically lifting 8B Q4_K_M decode from {@code
 * 46.2 GB/s} to {@code 54.4–54.8 GB/s}, 94% of the hardware DRAM roofline). Workers spin briefly
 * via {@link Thread#onSpinWait()} between adjacent matmuls in a token step and park cleanly via
 * {@link LockSupport#parkNanos} during idle REPL waits so idle CPU drops to 0%.
 */
final class SpinPool {
    @FunctionalInterface
    interface Task {
        void run(int workerId, int activeWorkers);
    }

    static final SpinPool INSTANCE = new SpinPool();

    private static final int SPIN_ITERS = 2_000;
    private static final long PARK_NANOS = 50_000L;

    private final int maxThreads;
    private final int decodeThreads;
    private final int prefillThreads;
    private final Thread[] workers;
    private final AtomicIntegerArray parked;
    private final AtomicInteger epoch = new AtomicInteger(0);
    private final AtomicInteger doneCount = new AtomicInteger(0);
    private final ReentrantLock dispatchLock = new ReentrantLock();

    private volatile Task currentTask;
    private volatile int activeWorkers;

    private SpinPool() {
        int avail = Math.max(1, Runtime.getRuntime().availableProcessors());
        int defaultThreads = avail >= 16 ? (avail * 3) / 4 : (avail >= 4 ? Math.max(1, avail / 2) : avail);
        int override = parsePositiveIntProp("babble.vector.threads");
        int decOverride = parsePositiveIntProp("babble.vector.decodeThreads");
        int preOverride = parsePositiveIntProp("babble.vector.prefillThreads");

        int dec = decOverride > 0 ? decOverride : (override > 0 ? override : defaultThreads);
        int pre = preOverride > 0 ? preOverride : (override > 0 ? override : defaultThreads);
        this.decodeThreads = Math.max(1, Math.min(avail, dec));
        this.prefillThreads = Math.max(1, Math.min(avail, pre));
        this.maxThreads = Math.max(this.decodeThreads, this.prefillThreads);

        this.workers = new Thread[Math.max(0, maxThreads - 1)];
        this.parked = new AtomicIntegerArray(maxThreads);
        for (int w = 1; w < maxThreads; w++) {
            final int id = w;
            Thread t = new Thread(() -> workerLoop(id), "babble-vec-" + id);
            t.setDaemon(true);
            t.start();
            workers[w - 1] = t;
        }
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

    int decodeThreads() {
        return decodeThreads;
    }

    int prefillThreads() {
        return prefillThreads;
    }

    /**
     * Runs {@code task} across {@code requestedThreads} workers (including the calling thread as
     * worker {@code 0}). Falls back to synchronous single-thread execution if invoked re-entrantly
     * from a worker thread so nested parallel regions never deadlock.
     */
    void run(int requestedThreads, Task task) {
        int n = Math.max(1, Math.min(maxThreads, requestedThreads));
        if (n <= 1 || !dispatchLock.tryLock()) {
            task.run(0, 1);
            return;
        }
        try {
            this.currentTask = task;
            this.activeWorkers = n;
            this.doneCount.set(0);
            this.epoch.incrementAndGet();
            for (int i = 0; i < n - 1; i++) {
                if (parked.get(i + 1) != 0) {
                    LockSupport.unpark(workers[i]);
                }
            }
            RuntimeException callerFailure = null;
            try {
                task.run(0, n);
            } catch (RuntimeException e) {
                callerFailure = e;
            }
            int target = n - 1;
            while (doneCount.get() < target) {
                Thread.onSpinWait();
            }
            this.currentTask = null;
            if (callerFailure != null) {
                throw callerFailure;
            }
        } finally {
            dispatchLock.unlock();
        }
    }

    private void workerLoop(int id) {
        int myEpoch = 0;
        while (true) {
            int spin = 0;
            int cur;
            while ((cur = epoch.get()) == myEpoch) {
                if (++spin < SPIN_ITERS) {
                    Thread.onSpinWait();
                } else {
                    parked.set(id, 1);
                    if (epoch.get() == myEpoch) {
                        LockSupport.parkNanos(PARK_NANOS);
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
                } finally {
                    doneCount.incrementAndGet();
                }
            }
        }
    }
}
