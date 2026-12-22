package org.babblelang.llm;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Adaptive persistent spin-wait worker pool ({@code BIP075-D10}) shared by {@link
 * NativeQuantKernels} and {@link org.babblelang.llm.vector.VectorTensorBackend}.
 *
 * <p>Strictly {@code java.base}-only. Eliminates {@code ForkJoinPool.commonPool()} park/unpark
 * latency across consecutive quantized GEMV/GEMM barriers while parking workers cleanly via {@link
 * LockSupport#parkNanos} during idle REPL waits so idle CPU drops to 0%.
 */
public final class SpinPool {
    @FunctionalInterface
    public interface Task {
        void run(int workerId, int activeWorkers);
    }

    public static final SpinPool INSTANCE = new SpinPool();

    private static final int SPIN_ITERS = 2_000;
    private static final long PARK_NANOS = 50_000L;

    private final int maxThreads;
    private final int decodeThreads;
    private final int nativeDecodeThreads;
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
        this.maxThreads =
                Math.max(
                        Math.max(this.decodeThreads, this.nativeDecodeThreads),
                        this.prefillThreads);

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

    /**
     * Runs {@code task} across {@code requestedThreads} workers (including the calling thread as
     * worker {@code 0}). Falls back to synchronous single-thread execution if invoked re-entrantly
     * from a worker thread so nested parallel regions never deadlock.
     */
    public void run(int requestedThreads, Task task) {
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
