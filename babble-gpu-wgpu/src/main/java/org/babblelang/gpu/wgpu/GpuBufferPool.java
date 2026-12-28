package org.babblelang.gpu.wgpu;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.ref.Cleaner;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongConsumer;
import org.babblelang.runtime.tensor.DType;
import org.babblelang.runtime.tensor.GpuBufferHandle;

/**
 * Size-bucketed {@code WGPUBuffer} pool with encoder-fenced FBIP {@code const unique} buffer
 * donation, {@link Cleaner}-backed reclamation for GC-collected tensors, and advisory VRAM budget
 * watermark enforcement ({@code BIP092-D6}, {@code BIP092-I5}).
 */
public final class GpuBufferPool {

    private static final Cleaner CLEANER = Cleaner.create();
    public static final long DEFAULT_VRAM_BUDGET_BYTES =
            12L << 30; // 12 GiB default advisory budget
    private static final long PERIODIC_GC_RECLAIM_BYTES = 64L << 20;

    private record PooledBuffer(MemorySegment buffer, long bucketBytes) {}

    private static final class BufferCleanAction implements Runnable {
        private final ConcurrentLinkedQueue<PooledBuffer> gcQueue;
        private final AtomicBoolean released;
        private final MemorySegment buffer;
        private final long bucketBytes;

        BufferCleanAction(
                ConcurrentLinkedQueue<PooledBuffer> gcQueue,
                AtomicBoolean released,
                MemorySegment buffer,
                long bucketBytes) {
            this.gcQueue = gcQueue;
            this.released = released;
            this.buffer = buffer;
            this.bucketBytes = bucketBytes;
        }

        @Override
        public void run() {
            if (released.compareAndSet(false, true)) {
                gcQueue.add(new PooledBuffer(buffer, bucketBytes));
            }
        }
    }

    /**
     * Concrete {@link GpuBufferHandle} attached to GPU-resident {@code TensorStorage} instances.
     */
    public final class WgpuBufferHandle implements GpuBufferHandle {
        private final MemorySegment buffer;
        private final long logicalBytes;
        private final long bucketBytes;
        private final AtomicBoolean released = new AtomicBoolean(false);
        private final Cleaner.Cleanable cleanable;

        WgpuBufferHandle(MemorySegment buffer, long logicalBytes, long bucketBytes) {
            this.buffer = buffer;
            this.logicalBytes = logicalBytes;
            this.bucketBytes = bucketBytes;
            this.cleanable =
                    CLEANER.register(
                            this, new BufferCleanAction(gcReturned, released, buffer, bucketBytes));
        }

        public MemorySegment buffer() {
            return buffer;
        }

        public long logicalBytes() {
            return logicalBytes;
        }

        public long bucketBytes() {
            return bucketBytes;
        }

        @Override
        public boolean isLive() {
            return !released.get() && ctx.isAvailable();
        }

        @Override
        public void donateToPool() {
            if (released.compareAndSet(false, true)) {
                cleanable.clean(); // no-op inside BufferCleanAction since released is already true
                recycleFenced(buffer, bucketBytes);
            }
        }

        @Override
        public Object materializeHostArray(DType dtype, int length) {
            if (released.get()) {
                throw new IllegalStateException("GPU buffer handle has already been released");
            }
            return downloadToJavaArray(buffer, 0L, dtype, length);
        }
    }

    private final WgpuContext ctx;
    private final Map<Long, Deque<MemorySegment>> freeStorageBuckets = new HashMap<>();
    private final Map<Long, Deque<MemorySegment>> freeStagingBuckets = new HashMap<>();
    private final ConcurrentLinkedQueue<PooledBuffer> gcReturned = new ConcurrentLinkedQueue<>();
    private final AtomicLong vramUsedBytes = new AtomicLong(0L);
    private volatile long vramBudgetBytes;
    private volatile boolean explicitBudgetSet = false;
    private volatile LongConsumer weightEvictionHook;
    private MemorySegment dummyZeroBuf = MemorySegment.NULL;
    private long unpooledBytesSinceGc = 0L;

    public GpuBufferPool(WgpuContext ctx) {
        this.ctx = ctx;
        this.vramBudgetBytes = defaultBudgetFor(ctx);
    }

    private static long defaultBudgetFor(WgpuContext ctx) {
        String prop = System.getProperty("babble.gpu.vramBudgetBytes", "").trim();
        if (!prop.isEmpty()) {
            try {
                long parsed = Long.parseLong(prop);
                if (parsed > 0L) {
                    return parsed;
                }
            } catch (NumberFormatException ignored) {
                // Fall back to device-scaled default.
            }
        }
        return Math.max(2L << 30, Math.min(DEFAULT_VRAM_BUDGET_BYTES, ctx.maxBufferSize()));
    }

    public void setWeightEvictionHook(LongConsumer hook) {
        this.weightEvictionHook = hook;
    }

    public long vramUsedBytes() {
        return Math.max(0L, vramUsedBytes.get());
    }

    public long vramBudgetBytes() {
        return vramBudgetBytes;
    }

    public synchronized void setVramBudgetBytes(long bytes) {
        drainGcQueueLocked();
        if (bytes > 0L) {
            this.vramBudgetBytes = bytes;
            this.explicitBudgetSet = true;
        } else {
            this.vramBudgetBytes = defaultBudgetFor(ctx);
            this.explicitBudgetSet = false;
        }
        if (vramUsedBytes.get() > this.vramBudgetBytes) {
            ctx.submitOpenEncoder();
            evictToTargetLocked(this.vramBudgetBytes);
        }
    }

    public void recordExternalBytes(long deltaBytes) {
        vramUsedBytes.addAndGet(deltaBytes);
    }

    /** Returns a shared 16-byte zeroed storage buffer for unused optional shader bindings. */
    public synchronized MemorySegment dummyZeroBuffer() {
        if (WgpuContext.isNull(dummyZeroBuf)) {
            dummyZeroBuf =
                    ctx.createRawBuffer(16L, WgpuFfmBindings.WGPU_BUFFER_USAGE_DEVICE_STORAGE);
            if (WgpuContext.isNull(dummyZeroBuf)) {
                throw new OutOfMemoryError("Failed to allocate WebGPU dummy storage buffer");
            }
            ctx.clearBuffer(dummyZeroBuf, 0L, 16L);
            vramUsedBytes.addAndGet(16L);
        }
        return dummyZeroBuf;
    }

    /**
     * Allocates or reuses a pooled storage buffer wrapped in a GC-tracked {@link WgpuBufferHandle}.
     */
    public synchronized WgpuBufferHandle allocateHandle(long logicalBytes, boolean zeroInit) {
        drainGcQueueLocked();
        long bucket = bucketSize(logicalBytes);
        if (bucket > ctx.maxBufferSize() || bucket > ctx.maxStorageBindingSize()) {
            throw new OutOfMemoryError(
                    "Requested GPU storage buffer ("
                            + bucket
                            + " B) exceeds device limit ("
                            + Math.min(ctx.maxBufferSize(), ctx.maxStorageBindingSize())
                            + " B)");
        }
        Deque<MemorySegment> list = freeStorageBuckets.get(bucket);
        MemorySegment raw = (list != null && !list.isEmpty()) ? list.pop() : null;
        if (raw == null && unpooledBytesSinceGc >= PERIODIC_GC_RECLAIM_BYTES) {
            unpooledBytesSinceGc = 0L;
            ctx.submitOpenEncoder();
            System.gc();
            Thread.onSpinWait();
            drainGcQueueLocked();
            list = freeStorageBuckets.get(bucket);
            raw = (list != null && !list.isEmpty()) ? list.pop() : null;
        }
        if (raw == null) {
            long budget = this.vramBudgetBytes;
            if (vramUsedBytes.get() + bucket > budget) {
                unpooledBytesSinceGc = 0L;
                ctx.submitOpenEncoder();
                drainGcQueueLocked();
                if (freeStorageBuckets.isEmpty() || vramUsedBytes.get() + bucket > budget) {
                    System.gc();
                    Thread.onSpinWait();
                    drainGcQueueLocked();
                }
                evictToTargetLocked(Math.max(0L, budget - bucket));
                list = freeStorageBuckets.get(bucket);
                raw = (list != null && !list.isEmpty()) ? list.pop() : null;
            }
            if (raw == null) {
                if (explicitBudgetSet && vramUsedBytes.get() + bucket > budget) {
                    throw new OutOfMemoryError(
                            "GPU VRAM budget exceeded: requested "
                                    + bucket
                                    + " B with "
                                    + vramUsedBytes.get()
                                    + " B in use (budget "
                                    + budget
                                    + " B)");
                }
                raw = ctx.createRawBuffer(bucket, WgpuFfmBindings.WGPU_BUFFER_USAGE_DEVICE_STORAGE);
                if (WgpuContext.isNull(raw)) {
                    throw new OutOfMemoryError(
                            "WebGPU device failed to allocate storage buffer of " + bucket + " B");
                }
                vramUsedBytes.addAndGet(bucket);
                unpooledBytesSinceGc += bucket;
            }
        }
        if (zeroInit) {
            ctx.clearBuffer(raw, 0L, bucket);
        }
        return new WgpuBufferHandle(raw, logicalBytes, bucket);
    }

    /** Uploads a JVM primitive array into a newly allocated {@link WgpuBufferHandle}. */
    public WgpuBufferHandle uploadJavaArray(DType dtype, Object array, int elemOffset, int count) {
        long byteLen = (long) count * dtype.byteWidth();
        WgpuBufferHandle handle = allocateHandle(Math.max(4L, byteLen), false);
        if (byteLen == 0L) {
            return handle;
        }
        long alignedLen = WgpuContext.align4(byteLen);
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment scratch = arena.allocate(alignedLen, 8L);
            if (alignedLen > byteLen) {
                scratch.set(ValueLayout.JAVA_INT, alignedLen - 4L, 0);
            }
            switch (dtype) {
                case FLOAT ->
                        MemorySegment.copy(
                                (float[]) array,
                                elemOffset,
                                scratch,
                                ValueLayout.JAVA_FLOAT_UNALIGNED,
                                0L,
                                count);
                case INT ->
                        MemorySegment.copy(
                                (int[]) array,
                                elemOffset,
                                scratch,
                                ValueLayout.JAVA_INT_UNALIGNED,
                                0L,
                                count);
                case SHORT, FLOAT16, BFLOAT16 ->
                        MemorySegment.copy(
                                (short[]) array,
                                elemOffset,
                                scratch,
                                ValueLayout.JAVA_SHORT_UNALIGNED,
                                0L,
                                count);
                case BYTE ->
                        MemorySegment.copy(
                                (byte[]) array,
                                elemOffset,
                                scratch,
                                ValueLayout.JAVA_BYTE,
                                0L,
                                count);
                case BOOL -> {
                    boolean[] ba = (boolean[]) array;
                    for (int i = 0; i < count; i++) {
                        scratch.set(ValueLayout.JAVA_BYTE, i, (byte) (ba[elemOffset + i] ? 1 : 0));
                    }
                }
                case LONG ->
                        MemorySegment.copy(
                                (long[]) array,
                                elemOffset,
                                scratch,
                                ValueLayout.JAVA_LONG_UNALIGNED,
                                0L,
                                count);
                case DOUBLE ->
                        MemorySegment.copy(
                                (double[]) array,
                                elemOffset,
                                scratch,
                                ValueLayout.JAVA_DOUBLE_UNALIGNED,
                                0L,
                                count);
            }
            ctx.writeBuffer(handle.buffer(), 0L, scratch);
        }
        return handle;
    }

    /** Downloads {@code count} elements of {@code dtype} into a fresh canonical JVM array. */
    public Object downloadToJavaArray(
            MemorySegment srcBuffer, long srcByteOffset, DType dtype, int count) {
        long byteLen = (long) count * dtype.byteWidth();
        Object out =
                switch (dtype) {
                    case FLOAT -> new float[count];
                    case INT -> new int[count];
                    case SHORT, FLOAT16, BFLOAT16 -> new short[count];
                    case BYTE -> new byte[count];
                    case BOOL -> new boolean[count];
                    case LONG -> new long[count];
                    case DOUBLE -> new double[count];
                };
        if (count == 0) {
            return out;
        }
        long copyLen = WgpuContext.align4(byteLen);
        long stagingBucket = bucketSize(copyLen);
        MemorySegment staging = acquireStaging(stagingBucket);
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment dst = arena.allocate(copyLen, 8L);
            ctx.readback(srcBuffer, srcByteOffset, staging, dst, byteLen);
            switch (dtype) {
                case FLOAT ->
                        MemorySegment.copy(
                                dst, ValueLayout.JAVA_FLOAT_UNALIGNED, 0L, (float[]) out, 0, count);
                case INT ->
                        MemorySegment.copy(
                                dst, ValueLayout.JAVA_INT_UNALIGNED, 0L, (int[]) out, 0, count);
                case SHORT, FLOAT16, BFLOAT16 ->
                        MemorySegment.copy(
                                dst, ValueLayout.JAVA_SHORT_UNALIGNED, 0L, (short[]) out, 0, count);
                case BYTE ->
                        MemorySegment.copy(dst, ValueLayout.JAVA_BYTE, 0L, (byte[]) out, 0, count);
                case BOOL -> {
                    boolean[] ba = (boolean[]) out;
                    for (int i = 0; i < count; i++) {
                        ba[i] = dst.get(ValueLayout.JAVA_BYTE, i) != 0;
                    }
                }
                case LONG ->
                        MemorySegment.copy(
                                dst, ValueLayout.JAVA_LONG_UNALIGNED, 0L, (long[]) out, 0, count);
                case DOUBLE ->
                        MemorySegment.copy(
                                dst,
                                ValueLayout.JAVA_DOUBLE_UNALIGNED,
                                0L,
                                (double[]) out,
                                0,
                                count);
            }
            return out;
        } finally {
            releaseStaging(staging, stagingBucket);
        }
    }

    /** Reads a single 32-bit unsigned latch word and recycles {@code latchHandle}. */
    public int readAndReleaseIntLatch(WgpuBufferHandle latchHandle) {
        try {
            int[] arr = (int[]) downloadToJavaArray(latchHandle.buffer(), 0L, DType.INT, 1);
            return arr[0];
        } finally {
            latchHandle.donateToPool();
        }
    }

    private synchronized MemorySegment acquireStaging(long bucket) {
        Deque<MemorySegment> q = freeStagingBuckets.get(bucket);
        if (q != null && !q.isEmpty()) {
            return q.pop();
        }
        MemorySegment s =
                ctx.createRawBuffer(bucket, WgpuFfmBindings.WGPU_BUFFER_USAGE_STAGING_READ);
        if (WgpuContext.isNull(s)) {
            throw new OutOfMemoryError(
                    "Failed to allocate WebGPU staging buffer (" + bucket + " B)");
        }
        return s;
    }

    private synchronized void releaseStaging(MemorySegment staging, long bucket) {
        freeStagingBuckets.computeIfAbsent(bucket, k -> new ArrayDeque<>()).push(staging);
    }

    private void recycleFenced(MemorySegment buffer, long bucketBytes) {
        ctx.registerOnNextSubmit(() -> {
            synchronized (GpuBufferPool.this) {
                freeStorageBuckets
                        .computeIfAbsent(bucketBytes, k -> new ArrayDeque<>())
                        .push(buffer);
                if (vramUsedBytes.get() > vramBudgetBytes) {
                    evictFreeBucketsOnlyLocked(vramBudgetBytes);
                }
            }
        });
    }

    private void drainGcQueueLocked() {
        PooledBuffer item;
        while ((item = gcReturned.poll()) != null) {
            PooledBuffer pb = item;
            recycleFenced(pb.buffer(), pb.bucketBytes());
        }
    }

    private void evictToTargetLocked(long targetBytes) {
        evictFreeBucketsOnlyLocked(targetBytes);
        if (vramUsedBytes.get() > targetBytes && weightEvictionHook != null) {
            long needToFree = vramUsedBytes.get() - targetBytes;
            weightEvictionHook.accept(needToFree);
        }
    }

    private void evictFreeBucketsOnlyLocked(long targetBytes) {
        for (var entry : freeStorageBuckets.entrySet()) {
            long sz = entry.getKey();
            Deque<MemorySegment> q = entry.getValue();
            while (!q.isEmpty() && vramUsedBytes.get() > targetBytes) {
                MemorySegment buf = q.pop();
                ctx.destroyRawBuffer(buf);
                vramUsedBytes.addAndGet(-sz);
            }
            if (vramUsedBytes.get() <= targetBytes) {
                break;
            }
        }
    }

    public static long bucketSize(long logicalBytes) {
        long aligned = Math.max(64L, WgpuContext.align4(logicalBytes));
        long p = 64L;
        while (p < aligned && p < (1L << 30)) {
            p <<= 1;
        }
        return p >= aligned ? p : aligned;
    }
}
