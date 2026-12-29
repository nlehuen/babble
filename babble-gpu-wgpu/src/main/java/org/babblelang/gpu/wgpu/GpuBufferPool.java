package org.babblelang.gpu.wgpu;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.ref.PhantomReference;
import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongConsumer;
import org.babblelang.runtime.tensor.DType;
import org.babblelang.runtime.tensor.GpuBufferHandle;

/**
 * Size-bucketed {@code WGPUBuffer} pool with encoder-fenced FBIP {@code const unique} buffer
 * donation, synchronous {@link PhantomReference}-backed reclamation for GC-collected tensors, and
 * advisory VRAM budget watermark enforcement ({@code BIP092-D6}, {@code BIP092-I5}).
 */
public final class GpuBufferPool {

    public static final long DEFAULT_VRAM_BUDGET_BYTES =
            12L << 30; // 12 GiB default advisory budget

    private static final int READBACK_SCRATCH_BYTES = 64 << 10;
    private static final ThreadLocal<MemorySegment> READBACK_SCRATCH =
            ThreadLocal.withInitial(() -> Arena.global().allocate(READBACK_SCRATCH_BYTES, 8L));

    private static final class BufferPhantomRef
            extends PhantomReference<GpuBufferPool.WgpuBufferHandle> {
        final AtomicBoolean released;
        final MemorySegment buffer;
        final long bucketBytes;
        BufferPhantomRef prev;
        BufferPhantomRef next;
        boolean inList;

        BufferPhantomRef(
                GpuBufferPool.WgpuBufferHandle referent,
                ReferenceQueue<GpuBufferPool.WgpuBufferHandle> queue,
                AtomicBoolean released,
                MemorySegment buffer,
                long bucketBytes) {
            super(referent, queue);
            this.released = released;
            this.buffer = buffer;
            this.bucketBytes = bucketBytes;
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
        private final AtomicBoolean primaryOwnerReleased = new AtomicBoolean(false);
        private volatile int requiredSlices = 1;
        private final AtomicInteger pendingDonations = new AtomicInteger(1);
        private final BufferPhantomRef phantomRef;

        WgpuBufferHandle(MemorySegment buffer, long logicalBytes, long bucketBytes) {
            this.buffer = buffer;
            this.logicalBytes = logicalBytes;
            this.bucketBytes = bucketBytes;
            this.phantomRef = new BufferPhantomRef(this, refQueue, released, buffer, bucketBytes);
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

        /**
         * Sets the number of disjoint slice owners sharing this buffer (e.g. fused multi-GEMV
         * outputs) that must die before deterministic pool donation recycles the buffer.
         */
        void setRequiredDonations(int count) {
            int c = Math.max(1, count);
            requiredSlices = c;
            pendingDonations.set(c);
        }

        void addPin() {
            pendingDonations.incrementAndGet();
        }

        void releasePin() {
            if (pendingDonations.decrementAndGet() <= 0) {
                donateToPool();
            }
        }

        @Override
        public boolean isLive() {
            return !released.get() && ctx.isAvailable();
        }

        @Override
        public void donateToPool() {
            if (released.compareAndSet(false, true)) {
                phantomRef.clear();
                recycleFenced(buffer, bucketBytes, phantomRef);
            }
        }

        @Override
        public void tryDonateConsumed() {
            if (requiredSlices == 1 && !primaryOwnerReleased.compareAndSet(false, true)) {
                return;
            }
            if (pendingDonations.decrementAndGet() <= 0) {
                donateToPool();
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
    private final ReferenceQueue<WgpuBufferHandle> refQueue = new ReferenceQueue<>();
    private BufferPhantomRef refHead;
    private final AtomicLong vramUsedBytes = new AtomicLong(0L);
    private volatile long vramBudgetBytes;
    private volatile boolean explicitBudgetSet = false;
    private volatile LongConsumer weightEvictionHook;
    private volatile Runnable beforeReadbackHook;
    private MemorySegment dummyZeroBuf = MemorySegment.NULL;
    private long unpooledBytesSinceGc = 0L;

    public GpuBufferPool(WgpuContext ctx) {
        this.ctx = ctx;
        this.vramBudgetBytes = defaultBudgetFor(ctx);
        ctx.setAfterSubmitHook(this::advanceSubmitEpoch);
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
        return Math.max(2L << 30, DEFAULT_VRAM_BUDGET_BYTES);
    }

    public void setWeightEvictionHook(LongConsumer hook) {
        this.weightEvictionHook = hook;
    }

    void setBeforeReadbackHook(Runnable hook) {
        this.beforeReadbackHook = hook;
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
        long budget = this.vramBudgetBytes;
        if (raw == null) {
            if (vramUsedBytes.get() + bucket > budget) {
                unpooledBytesSinceGc = 0L;
                harvestPhantomRefsLocked();
                ctx.submitOpenEncoder();
                list = freeStorageBuckets.get(bucket);
                raw = (list != null && !list.isEmpty()) ? list.pop() : null;
                if (raw == null) {
                    evictToTargetLocked(Math.max(0L, budget - bucket));
                    list = freeStorageBuckets.get(bucket);
                    raw = (list != null && !list.isEmpty()) ? list.pop() : null;
                }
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
        WgpuBufferHandle handle = new WgpuBufferHandle(raw, logicalBytes, bucket);
        linkRefLocked(handle.phantomRef);
        return handle;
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
        Runnable pre = beforeReadbackHook;
        if (pre != null) {
            pre.run();
        }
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
        try (Arena arena = copyLen > READBACK_SCRATCH_BYTES ? Arena.ofConfined() : null) {
            MemorySegment dst =
                    arena != null
                            ? arena.allocate(copyLen, 8L)
                            : READBACK_SCRATCH.get().asSlice(0L, copyLen);
            ctx.readback(srcBuffer, srcOffOrZero(srcByteOffset), staging, dst, byteLen);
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

    private static long srcOffOrZero(long srcByteOffset) {
        return Math.max(0L, srcByteOffset);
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

    private void linkRefLocked(BufferPhantomRef ref) {
        ref.prev = null;
        ref.next = refHead;
        if (refHead != null) {
            refHead.prev = ref;
        }
        refHead = ref;
        ref.inList = true;
    }

    private void unlinkRefLocked(BufferPhantomRef ref) {
        if (!ref.inList) {
            return;
        }
        BufferPhantomRef p = ref.prev;
        BufferPhantomRef n = ref.next;
        if (p != null) {
            p.next = n;
        } else {
            refHead = n;
        }
        if (n != null) {
            n.prev = p;
        }
        ref.prev = null;
        ref.next = null;
        ref.inList = false;
    }

    private void recycleFenced(
            MemorySegment buffer, long bucketBytes, BufferPhantomRef refToUnlink) {
        synchronized (this) {
            if (refToUnlink != null) {
                unlinkRefLocked(refToUnlink);
            }
            Deque<MemorySegment> q = freeStorageBuckets.get(bucketBytes);
            if (q == null) {
                q = new ArrayDeque<>();
                freeStorageBuckets.put(bucketBytes, q);
            }
            q.push(buffer);
            if (vramUsedBytes.get() > vramBudgetBytes) {
                ctx.submitOpenEncoder();
                evictFreeBucketsOnlyLocked(vramBudgetBytes);
            }
        }
    }

    private void advanceSubmitEpoch() {}

    /**
     * Harvests Cleaner-unreachable handles at an explicit {@code std/gpu.sync} barrier when a large
     * warmup or prefill burst allocated substantial unpooled VRAM, so subsequent runs hit the pool.
     */
    public synchronized void onDeviceSync() {
        drainGcQueueLocked();
        if (unpooledBytesSinceGc >= (128L << 20)) {
            unpooledBytesSinceGc = 0L;
            harvestPhantomRefsLocked();
        }
    }

    /** Destroys all pooled storage, staging, and dummy buffers before device teardown. */
    public synchronized void destroyAll() {
        Reference<? extends WgpuBufferHandle> ref;
        while ((ref = refQueue.poll()) != null) {
            BufferPhantomRef bpr = (BufferPhantomRef) ref;
            unlinkRefLocked(bpr);
            bpr.clear();
            if (bpr.released.compareAndSet(false, true)) {
                ctx.destroyRawBuffer(bpr.buffer);
                vramUsedBytes.addAndGet(-bpr.bucketBytes);
            }
        }
        for (BufferPhantomRef bpr = refHead; bpr != null; ) {
            BufferPhantomRef next = bpr.next;
            bpr.prev = null;
            bpr.next = null;
            bpr.inList = false;
            bpr.clear();
            if (bpr.released.compareAndSet(false, true)) {
                ctx.destroyRawBuffer(bpr.buffer);
                vramUsedBytes.addAndGet(-bpr.bucketBytes);
            }
            bpr = next;
        }
        refHead = null;
        for (var e : freeStorageBuckets.entrySet()) {
            long sz = e.getKey();
            for (MemorySegment buf : e.getValue()) {
                ctx.destroyRawBuffer(buf);
                vramUsedBytes.addAndGet(-sz);
            }
        }
        freeStorageBuckets.clear();
        for (Deque<MemorySegment> q : freeStagingBuckets.values()) {
            for (MemorySegment buf : q) {
                ctx.destroyRawBuffer(buf);
            }
        }
        freeStagingBuckets.clear();
        if (!WgpuContext.isNull(dummyZeroBuf)) {
            ctx.destroyRawBuffer(dummyZeroBuf);
            dummyZeroBuf = MemorySegment.NULL;
            vramUsedBytes.addAndGet(-16L);
        }
    }

    private void reclaimPhantomLocked(BufferPhantomRef bpr) {
        unlinkRefLocked(bpr);
        bpr.clear();
        if (bpr.released.compareAndSet(false, true)) {
            recycleFenced(bpr.buffer, bpr.bucketBytes, null);
        }
    }

    private void drainGcQueueLocked() {
        Reference<? extends WgpuBufferHandle> ref;
        while ((ref = refQueue.poll()) != null) {
            reclaimPhantomLocked((BufferPhantomRef) ref);
        }
    }

    private void harvestPhantomRefsLocked() {
        drainGcQueueLocked();
        if (refHead != null) {
            System.gc();
            Reference<? extends WgpuBufferHandle> first = refQueue.poll();
            if (first != null) {
                reclaimPhantomLocked((BufferPhantomRef) first);
            } else {
                try {
                    Reference<? extends WgpuBufferHandle> waited = refQueue.remove(2L);
                    if (waited != null) {
                        reclaimPhantomLocked((BufferPhantomRef) waited);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            drainGcQueueLocked();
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
            long half = p + (p >> 1);
            if (half >= aligned) {
                return WgpuContext.align4(half);
            }
            p <<= 1;
        }
        return p >= aligned ? p : aligned;
    }
}
