package org.babblelang.gpu.wgpu;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.ref.WeakReference;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import org.babblelang.runtime.jvm.mmap.MappedRegion;
import org.babblelang.runtime.tensor.TensorStorage;

/**
 * Zero-repack VRAM weight cache for {@link MappedRegion}-backed GGUF tensors ({@code BIP092-D6},
 * {@code BIP092-D9}, {@code BIP092-I5}).
 *
 * <ul>
 *   <li>Uploads raw quantized or half-precision slices directly from {@code
 *       FfmMappedRegion.nativeSegment().asSlice(...)} into {@code wgpuQueueWriteBuffer} with zero
 *       intermediate {@code byte[]} copy.
 *   <li>Supports prefix pinning ({@code --gpu-layers N} / {@code setPinnedWeightLimit}) plus LRU
 *       eviction under {@code std/gpu.setVramBudgetBytes}; evicted or oversized weights return
 *       {@code null} so {@link WgpuTensorBackend} falls back seamlessly to {@code
 *       TensorBackend.cpuFallback()} ({@code BIP090} AVX-512 VNNI) over the exact same zero-copy
 *       {@code FfmMappedRegion}.
 * </ul>
 */
public final class GpuWeightCache {

    public record CachedWeight(MemorySegment buffer, long rawByteOffset, long allocBytes) {}

    private static final class RegionKey {
        private final WeakReference<MappedRegion> regionRef;
        private final int regionIdentity;
        private final long byteOffset;
        private final long byteLength;
        private final int hash;

        RegionKey(MappedRegion region, long byteOffset, long byteLength) {
            this.regionRef = new WeakReference<>(region);
            this.regionIdentity = System.identityHashCode(region);
            this.byteOffset = byteOffset;
            this.byteLength = byteLength;
            this.hash =
                    31 * (31 * regionIdentity + Long.hashCode(byteOffset))
                            + Long.hashCode(byteLength);
        }

        boolean isDead() {
            return regionRef.get() == null;
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof RegionKey other)) {
                return false;
            }
            if (regionIdentity != other.regionIdentity
                    || byteOffset != other.byteOffset
                    || byteLength != other.byteLength) {
                return false;
            }
            MappedRegion a = regionRef.get();
            MappedRegion b = other.regionRef.get();
            return a != null && a == b;
        }
    }

    private static final class Entry {
        final MemorySegment buffer;
        final long allocBytes;
        final boolean pinned;

        Entry(MemorySegment buffer, long allocBytes, boolean pinned) {
            this.buffer = buffer;
            this.allocBytes = allocBytes;
            this.pinned = pinned;
        }
    }

    private final WgpuContext ctx;
    private final GpuBufferPool pool;
    private final LinkedHashMap<RegionKey, Entry> lru = new LinkedHashMap<>(128, 0.75f, true);
    private volatile int maxGpuLayers = -1; // -1 = unlimited (up to VRAM budget)
    private volatile boolean rejectedAnyUpload = false;

    public GpuWeightCache(WgpuContext ctx, GpuBufferPool pool) {
        this.ctx = ctx;
        this.pool = pool;
        pool.setWeightEvictionHook(this::evictBytes);
        String prop = System.getProperty("babble.gpu.layers", "").trim();
        if (!prop.isEmpty()) {
            try {
                this.maxGpuLayers = Integer.parseInt(prop);
            } catch (NumberFormatException ignored) {
                // Keep default -1.
            }
        }
    }

    public synchronized void setMaxGpuLayers(int layers) {
        this.maxGpuLayers = layers;
        if (layers == 0) {
            clearAll();
        }
    }

    public int maxGpuLayers() {
        return maxGpuLayers;
    }

    public synchronized boolean isCached(TensorStorage storage) {
        MappedRegion region = storage.mapped();
        if (region == null) {
            return false;
        }
        return lru.containsKey(
                new RegionKey(region, storage.mappedByteOffset(), storage.mappedByteLength()));
    }

    public boolean hasRejectedUpload() {
        return rejectedAnyUpload;
    }

    /**
     * Resolves or uploads {@code storage}'s mapped bytes into VRAM, returning {@code null} when
     * {@code maxGpuLayers == 0} or when the weight exceeds device/budget limits (triggering CPU
     * fallback).
     */
    public synchronized CachedWeight getOrUpload(TensorStorage storage) {
        return getOrUpload(storage, false);
    }

    /**
     * Resolves or uploads {@code storage}'s mapped bytes into VRAM. When {@code sparseExpertBank}
     * is {@code true} (e.g. 3D {@code [E, M, K]} MoE expert banks touching {@code < 5%} of bytes
     * per token), reserves headroom within {@code weightCap} so 100%-active dense 2D projections,
     * shared experts, routers, and vocabulary heads across later layers remain VRAM-resident.
     */
    public synchronized CachedWeight getOrUpload(TensorStorage storage, boolean sparseExpertBank) {
        if (maxGpuLayers == 0 || !ctx.isAvailable()) {
            return null;
        }
        MappedRegion region = storage.mapped();
        if (region == null) {
            return null;
        }
        long byteOff = storage.mappedByteOffset();
        long byteLen = storage.mappedByteLength();
        long allocBytes = WgpuContext.align4(byteLen);
        if (allocBytes > ctx.maxBufferSize() || allocBytes > ctx.maxStorageBindingSize()) {
            rejectedAnyUpload = true;
            return null;
        }

        RegionKey key = new RegionKey(region, byteOff, byteLen);
        Entry existing = lru.get(key);
        if (existing != null) {
            return new CachedWeight(existing.buffer, 0L, existing.allocBytes);
        }

        reapDeadRegionsLocked();

        long budget = pool.vramBudgetBytes();
        // Reserve up to 640 MiB (or 12.5% on smaller budgets) for activations & KV cache
        long actHeadroom = Math.min(budget >>> 3, 640L << 20);
        long weightCap = Math.max(32L << 20, budget - actHeadroom);
        long denseReserve = sparseExpertBank ? Math.min(weightCap / 3L, 4224L << 20) : 0L;
        long effectiveCap = Math.max(32L << 20, weightCap - denseReserve);
        if (allocBytes > effectiveCap) {
            rejectedAnyUpload = true;
            return null;
        }
        if (pool.vramUsedBytes() + allocBytes > effectiveCap) {
            ctx.submitOpenEncoder();
            // Evict dead regions and weights belonging to OTHER MappedRegions (previously loaded
            // models), never live weights of the currently active MappedRegion — evicting same-
            // model prefix weights would thrash PCIe on every token of an oversized model instead
            // of running overflow layers zero-copy on CPU (BIP092-D6 / BIP092-Q6).
            evictOtherRegionsLocked(region, pool.vramUsedBytes() + allocBytes - effectiveCap);
            if (pool.vramUsedBytes() + allocBytes > effectiveCap) {
                rejectedAnyUpload = true;
                return null;
            }
        }

        MemorySegment buf =
                ctx.createRawBuffer(allocBytes, WgpuFfmBindings.WGPU_BUFFER_USAGE_DEVICE_STORAGE);
        if (WgpuContext.isNull(buf)) {
            return null;
        }

        try {
            uploadMappedRegionZeroCopy(region, byteOff, byteLen, allocBytes, buf);
        } catch (Throwable t) {
            ctx.destroyRawBuffer(buf);
            return null;
        }

        pool.recordExternalBytes(allocBytes);
        // Pin early weights when an explicit --gpu-layers count is configured
        boolean pin = maxGpuLayers > 0 && lru.size() < maxGpuLayers * 16;
        lru.put(key, new Entry(buf, allocBytes, pin));
        return new CachedWeight(buf, 0L, allocBytes);
    }

    private void uploadMappedRegionZeroCopy(
            MappedRegion region,
            long byteOff,
            long byteLen,
            long allocBytes,
            MemorySegment dstBuf) {
        if (byteLen <= 0L) {
            return;
        }
        MemorySegment nativeSeg = region.nativeSegment();
        if (nativeSeg != null) {
            // Zero-copy DMA directly from FfmMappedRegion MemorySegment!
            long alignedPrefix = byteLen & ~3L;
            if (alignedPrefix > 0L) {
                ctx.writeBuffer(dstBuf, 0L, nativeSeg.asSlice(byteOff, alignedPrefix));
            }
            int tail = (int) (byteLen - alignedPrefix);
            if (tail > 0) {
                try (Arena arena = Arena.ofConfined()) {
                    MemorySegment tailWord = arena.allocate(4L, 4L);
                    tailWord.set(ValueLayout.JAVA_INT, 0L, 0);
                    MemorySegment.copy(nativeSeg, alignedPrefix + byteOff, tailWord, 0L, tail);
                    ctx.writeBuffer(dstBuf, alignedPrefix, tailWord);
                }
            }
            return;
        }

        // HeapByteMappedRegion fallback: copy in 4 MiB chunks
        int chunkMax = 4 << 20;
        byte[] tmp = new byte[(int) Math.min(allocBytes, chunkMax)];
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment seg = arena.allocate(tmp.length, 4L);
            long written = 0L;
            while (written < byteLen) {
                int step = (int) Math.min(byteLen - written, tmp.length);
                int alignedStep = (step + 3) & ~3;
                if (alignedStep > step) {
                    java.util.Arrays.fill(tmp, step, alignedStep, (byte) 0);
                }
                region.getBytes(byteOff + written, tmp, 0, step);
                MemorySegment.copy(tmp, 0, seg, ValueLayout.JAVA_BYTE, 0L, alignedStep);
                ctx.writeBuffer(dstBuf, written, seg.asSlice(0L, alignedStep));
                written += step;
            }
        }
    }

    public synchronized void evictBytes(long bytesToFree) {
        if (bytesToFree <= 0L) {
            return;
        }
        ctx.submitOpenEncoder();
        evictBytesLocked(bytesToFree);
    }

    private void evictOtherRegionsLocked(MappedRegion activeRegion, long bytesToFree) {
        long freed = 0L;
        Iterator<Map.Entry<RegionKey, Entry>> it = lru.entrySet().iterator();
        while (it.hasNext() && freed < bytesToFree) {
            Map.Entry<RegionKey, Entry> e = it.next();
            MappedRegion owner = e.getKey().regionRef.get();
            if (owner == null || owner != activeRegion) {
                ctx.destroyRawBuffer(e.getValue().buffer);
                pool.recordExternalBytes(-e.getValue().allocBytes);
                freed += e.getValue().allocBytes;
                it.remove();
            }
        }
    }

    private void evictBytesLocked(long bytesToFree) {
        long freed = 0L;
        // Pass 1: evict unpinned LRU weights
        Iterator<Map.Entry<RegionKey, Entry>> it = lru.entrySet().iterator();
        while (it.hasNext() && freed < bytesToFree) {
            Map.Entry<RegionKey, Entry> e = it.next();
            if (!e.getValue().pinned || e.getKey().isDead()) {
                ctx.destroyRawBuffer(e.getValue().buffer);
                pool.recordExternalBytes(-e.getValue().allocBytes);
                freed += e.getValue().allocBytes;
                it.remove();
            }
        }
        // Pass 2: if still over hard budget, evict oldest pinned entries rather than crashing
        if (freed < bytesToFree) {
            it = lru.entrySet().iterator();
            while (it.hasNext() && freed < bytesToFree) {
                Map.Entry<RegionKey, Entry> e = it.next();
                ctx.destroyRawBuffer(e.getValue().buffer);
                pool.recordExternalBytes(-e.getValue().allocBytes);
                freed += e.getValue().allocBytes;
                it.remove();
            }
        }
    }

    private void reapDeadRegionsLocked() {
        Iterator<Map.Entry<RegionKey, Entry>> it = lru.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<RegionKey, Entry> e = it.next();
            if (e.getKey().isDead()) {
                ctx.destroyRawBuffer(e.getValue().buffer);
                pool.recordExternalBytes(-e.getValue().allocBytes);
                it.remove();
            }
        }
    }

    public synchronized void clearAll() {
        ctx.submitOpenEncoder();
        for (Entry e : lru.values()) {
            ctx.destroyRawBuffer(e.buffer);
            pool.recordExternalBytes(-e.allocBytes);
        }
        lru.clear();
        rejectedAnyUpload = false;
    }
}
