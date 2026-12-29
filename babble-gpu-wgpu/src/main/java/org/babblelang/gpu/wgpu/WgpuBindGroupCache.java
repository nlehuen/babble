package org.babblelang.gpu.wgpu;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Dynamic-uniform {@code WGPUBindGroupLayout} builder and zero-allocation LRU {@code WGPUBindGroup}
 * cache for {@link WgpuContext} ({@code BIP092-D12}).
 *
 * <p>Every compute shader in {@code babble-core} and {@code babble-gpu-wgpu} binds its uniform
 * parameter struct at {@code @group(0) @binding(0)} and its storage buffers at
 * {@code @binding(1..N)}. Compiling pipelines against an explicit layout with {@code
 * hasDynamicOffset = true} on binding 0 makes the {@code WGPUBindGroup} independent of the
 * per-dispatch uniform slot offset, so steady-state dispatches reuse cached bind groups via {@code
 * wgpuComputePassEncoderSetBindGroup(..., &uOff)} without calling {@code wgpuDeviceCreateBindGroup}
 * or {@code wgpuBindGroupRelease}.
 */
final class WgpuBindGroupCache {

    private static final int MAX_CACHED_BIND_GROUPS = 32768;
    private static final int MAX_STORAGE_BINDINGS = 32;
    private static final Pattern GROUP0_BINDING_PATTERN =
            Pattern.compile(
                    "@group\\(0\\)\\s*@binding\\((\\d+)\\)\\s*var<\\s*"
                            + "(uniform|storage\\s*,\\s*read_write|storage\\s*,\\s*read)\\s*>");

    record DynamicLayout(MemorySegment bindGroupLayout, MemorySegment pipelineLayout) {}

    private static final class Key {
        final long bglAddr;
        final long uniformAddr;
        final long[] triples;
        final int hash;

        Key(long bglAddr, long uniformAddr, long[] triples, int hash) {
            this.bglAddr = bglAddr;
            this.uniformAddr = uniformAddr;
            this.triples = triples;
            this.hash = hash;
        }

        boolean referencesBuffer(long bufAddr) {
            if (uniformAddr == bufAddr) {
                return true;
            }
            for (int i = 0; i < triples.length; i += 3) {
                if (triples[i] == bufAddr) {
                    return true;
                }
            }
            return false;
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
            if (o instanceof Key k) {
                return bglAddr == k.bglAddr
                        && uniformAddr == k.uniformAddr
                        && Arrays.equals(triples, k.triples);
            }
            if (o instanceof Probe p) {
                return p.matches(this);
            }
            return false;
        }
    }

    private static final class Probe {
        long bglAddr;
        long uniformAddr;
        int len;
        final long[] triples = new long[3 * MAX_STORAGE_BINDINGS];
        int hash;

        void load(
                long bglAddr,
                long uniformAddr,
                WgpuContext.BindingSlice[] bindings,
                long alignMask,
                long fullBindCap) {
            this.bglAddr = bglAddr;
            this.uniformAddr = uniformAddr;
            int n = bindings.length;
            this.len = n * 3;
            int h = 31 * Long.hashCode(bglAddr) + Long.hashCode(uniformAddr);
            for (int i = 0; i < n; i++) {
                WgpuContext.BindingSlice sl = bindings[i];
                long addr = sl.buffer().address();
                long total = sl.totalBufferBytes();
                long raw = sl.rawByteOffset();
                long off =
                        (total > 0L && total <= fullBindCap && raw >= 0L && raw <= fullBindCap)
                                ? 0L
                                : (raw & alignMask);
                long sz = Math.max(4L, total - off);
                int base = i * 3;
                triples[base] = addr;
                triples[base + 1] = off;
                triples[base + 2] = sz;
                h = 31 * h + Long.hashCode(addr);
                h = 31 * h + Long.hashCode(off);
                h = 31 * h + Long.hashCode(sz);
            }
            this.hash = h;
        }

        Key toKey() {
            return new Key(bglAddr, uniformAddr, Arrays.copyOf(triples, len), hash);
        }

        boolean matches(Key k) {
            if (bglAddr != k.bglAddr || uniformAddr != k.uniformAddr || len != k.triples.length) {
                return false;
            }
            for (int i = 0; i < len; i++) {
                if (triples[i] != k.triples[i]) {
                    return false;
                }
            }
            return true;
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Key k && matches(k);
        }
    }

    private final WgpuFfmBindings b;
    private final Probe probe = new Probe();
    private final HashMap<Key, MemorySegment> cache = new HashMap<>(4096);
    private final ArrayDeque<Key> fifoOrder = new ArrayDeque<>(4096);
    private final List<MemorySegment> pendingReleases = new ArrayList<>();

    WgpuBindGroupCache(WgpuFfmBindings bindings) {
        this.b = bindings;
    }

    /**
     * Parses {@code @group(0)} buffer declarations from {@code wgsl} and constructs an explicit
     * layout with a dynamic-offset uniform binding 0, or returns {@code null} if the shader uses
     * non-standard bindings or multiple bind groups.
     */
    DynamicLayout tryCreateDynamicLayout(MemorySegment device, String wgsl) {
        if (b.deviceCreateBindGroupLayout == null
                || b.deviceCreatePipelineLayout == null
                || b.pipelineLayoutRelease == null
                || wgsl.contains("@group(1)")) {
            return null;
        }
        int[] types = new int[MAX_STORAGE_BINDINGS + 1];
        int maxBinding = -1;
        Matcher m = GROUP0_BINDING_PATTERN.matcher(wgsl);
        while (m.find()) {
            int idx = Integer.parseInt(m.group(1));
            if (idx < 0 || idx > MAX_STORAGE_BINDINGS) {
                return null;
            }
            String kind = m.group(2);
            int type;
            if (kind.startsWith("uniform")) {
                type = WgpuFfmBindings.WGPU_BUFFER_BINDING_TYPE_UNIFORM;
            } else if (kind.contains("read_write")) {
                type = WgpuFfmBindings.WGPU_BUFFER_BINDING_TYPE_STORAGE;
            } else {
                type = WgpuFfmBindings.WGPU_BUFFER_BINDING_TYPE_READ_ONLY_STORAGE;
            }
            if (types[idx] != 0 && types[idx] != type) {
                return null;
            }
            types[idx] = type;
            if (idx > maxBinding) {
                maxBinding = idx;
            }
        }
        if (maxBinding < 1 || types[0] != WgpuFfmBindings.WGPU_BUFFER_BINDING_TYPE_UNIFORM) {
            return null;
        }
        for (int i = 1; i <= maxBinding; i++) {
            if (types[i] != WgpuFfmBindings.WGPU_BUFFER_BINDING_TYPE_STORAGE
                    && types[i] != WgpuFfmBindings.WGPU_BUFFER_BINDING_TYPE_READ_ONLY_STORAGE) {
                return null;
            }
        }
        int count = maxBinding + 1;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment entries =
                    arena.allocate(
                            (long) count * WgpuFfmBindings.BIND_GROUP_LAYOUT_ENTRY_BYTES, 8L);
            entries.fill((byte) 0);
            for (int i = 0; i < count; i++) {
                long base = (long) i * WgpuFfmBindings.BIND_GROUP_LAYOUT_ENTRY_BYTES;
                entries.set(ValueLayout.JAVA_INT, base + 8L, i);
                entries.set(
                        ValueLayout.JAVA_LONG,
                        base + 16L,
                        WgpuFfmBindings.WGPU_SHADER_STAGE_COMPUTE);
                entries.set(ValueLayout.JAVA_INT, base + 40L, types[i]);
                entries.set(
                        ValueLayout.JAVA_INT,
                        base + 44L,
                        i == 0 ? WgpuFfmBindings.WGPU_TRUE : WgpuFfmBindings.WGPU_FALSE);
                entries.set(ValueLayout.JAVA_LONG, base + 48L, 0L);
            }
            MemorySegment bglDesc =
                    arena.allocate(WgpuFfmBindings.BIND_GROUP_LAYOUT_DESCRIPTOR_BYTES, 8L);
            bglDesc.fill((byte) 0);
            bglDesc.set(ValueLayout.JAVA_LONG, 24L, count);
            bglDesc.set(ValueLayout.ADDRESS, 32L, entries);
            MemorySegment bgl =
                    (MemorySegment) b.deviceCreateBindGroupLayout.invokeExact(device, bglDesc);
            if (WgpuContext.isNull(bgl)) {
                return null;
            }
            MemorySegment bglArr = arena.allocate(ValueLayout.ADDRESS, 1L);
            bglArr.set(ValueLayout.ADDRESS, 0L, bgl);
            MemorySegment plDesc =
                    arena.allocate(WgpuFfmBindings.PIPELINE_LAYOUT_DESCRIPTOR_BYTES, 8L);
            plDesc.fill((byte) 0);
            plDesc.set(ValueLayout.JAVA_LONG, 24L, 1L);
            plDesc.set(ValueLayout.ADDRESS, 32L, bglArr);
            MemorySegment pl =
                    (MemorySegment) b.deviceCreatePipelineLayout.invokeExact(device, plDesc);
            if (WgpuContext.isNull(pl)) {
                b.bindGroupLayoutRelease.invokeExact(bgl);
                return null;
            }
            return new DynamicLayout(bgl, pl);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Looks up or creates a cached {@code WGPUBindGroup} for {@code pipe}'s dynamic-uniform layout.
     * Caller must hold {@link WgpuContext}'s monitor.
     */
    @SuppressWarnings("SuspiciousMethodCalls")
    MemorySegment getOrCreate(
            MemorySegment device,
            MemorySegment bindGroupLayout,
            MemorySegment uniformArena,
            long uniformSlotBytes,
            WgpuContext.BindingSlice[] storageBindings,
            long alignMask,
            long fullBindCap,
            MemorySegment entriesScratch,
            MemorySegment bgDescScratch)
            throws Throwable {
        if (storageBindings.length > MAX_STORAGE_BINDINGS) {
            return MemorySegment.NULL;
        }
        probe.load(
                bindGroupLayout.address(),
                uniformArena.address(),
                storageBindings,
                alignMask,
                fullBindCap);
        MemorySegment hit = cache.get(probe);
        if (hit != null) {
            return hit;
        }
        int entryCount = 1 + storageBindings.length;
        long entriesBytes = (long) entryCount * WgpuFfmBindings.BIND_GROUP_ENTRY_BYTES;
        MemorySegment entries = entriesScratch.asSlice(0L, entriesBytes);
        entries.fill((byte) 0);
        WgpuContext.writeBindGroupEntry(entries, 0, 0, uniformArena, 0L, uniformSlotBytes);
        for (int i = 0; i < storageBindings.length; i++) {
            int base = i * 3;
            WgpuContext.writeBindGroupEntry(
                    entries,
                    i + 1,
                    i + 1,
                    storageBindings[i].buffer(),
                    probe.triples[base + 1],
                    probe.triples[base + 2]);
        }
        bgDescScratch.fill((byte) 0);
        bgDescScratch.set(ValueLayout.ADDRESS, 24L, bindGroupLayout);
        bgDescScratch.set(ValueLayout.JAVA_LONG, 32L, entryCount);
        bgDescScratch.set(ValueLayout.ADDRESS, 40L, entries);
        MemorySegment bg =
                (MemorySegment) b.deviceCreateBindGroup.invokeExact(device, bgDescScratch);
        if (WgpuContext.isNull(bg)) {
            return MemorySegment.NULL;
        }
        while (cache.size() >= MAX_CACHED_BIND_GROUPS && !fifoOrder.isEmpty()) {
            Key oldestKey = fifoOrder.pollFirst();
            MemorySegment oldest = cache.remove(oldestKey);
            if (oldest != null) {
                pendingReleases.add(oldest);
                break;
            }
        }
        Key key = probe.toKey();
        cache.put(key, bg);
        fifoOrder.addLast(key);
        return bg;
    }

    void evictBuffer(long bufferAddr) {
        if (cache.isEmpty()) {
            return;
        }
        Iterator<Map.Entry<Key, MemorySegment>> it = cache.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Key, MemorySegment> e = it.next();
            if (e.getKey().referencesBuffer(bufferAddr)) {
                MemorySegment bg = e.getValue();
                it.remove();
                pendingReleases.add(bg);
            }
        }
    }

    void flushPendingReleases() {
        if (pendingReleases.isEmpty()) {
            return;
        }
        for (int i = 0, n = pendingReleases.size(); i < n; i++) {
            try {
                b.bindGroupRelease.invokeExact(pendingReleases.get(i));
            } catch (Throwable ignored) {
                // Best-effort cleanup.
            }
        }
        pendingReleases.clear();
    }

    void clear() {
        flushPendingReleases();
        for (MemorySegment bg : cache.values()) {
            try {
                b.bindGroupRelease.invokeExact(bg);
            } catch (Throwable ignored) {
                // Best-effort shutdown cleanup.
            }
        }
        cache.clear();
        fifoOrder.clear();
    }
}
