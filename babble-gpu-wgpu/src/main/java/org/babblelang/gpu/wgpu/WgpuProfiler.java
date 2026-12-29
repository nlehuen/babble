package org.babblelang.gpu.wgpu;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Opt-in per-dispatch GPU timestamp profiler for {@link WgpuContext} ({@code
 * -Dbabble.wgpu.profile=true} or {@code BABBLE_WGPU_PROFILE=1}).
 *
 * <p>Every profiled dispatch runs in its own compute pass with {@code timestampWrites}; at each
 * submit the query set is resolved, read back synchronously, and accumulated per {@code
 * kernel@workgroups} key. A summary table prints to stderr at shutdown (or via {@link #report}).
 * Profiling serializes GPU work, so absolute throughput drops; relative kernel costs stay accurate.
 */
final class WgpuProfiler {

    /** Maximum profiled passes per command encoder (matches {@code BATCH_FLUSH_PASSES}). */
    static final int MAX_SLOTS = 2048;

    private final WgpuFfmBindings b;
    private final MemorySegment querySet;
    private final MemorySegment resolveBuffer;
    private final MemorySegment stagingBuffer;
    private final MemorySegment passDesc;
    private final MemorySegment tsWrites;
    private final List<String> slotLabels = new ArrayList<>();
    private final Map<String, long[]> stats = new HashMap<>();
    private long totalGpuNs;
    private long totalDispatches;
    private long encodeNs;
    private long submits;
    private long waitNs;
    private long spanNs;

    private WgpuProfiler(
            WgpuFfmBindings b,
            MemorySegment querySet,
            MemorySegment resolveBuffer,
            MemorySegment stagingBuffer) {
        this.b = b;
        this.querySet = querySet;
        this.resolveBuffer = resolveBuffer;
        this.stagingBuffer = stagingBuffer;
        this.passDesc = Arena.global().allocate(WgpuFfmBindings.COMPUTE_PASS_DESCRIPTOR_BYTES, 8L);
        this.tsWrites = Arena.global().allocate(WgpuFfmBindings.PASS_TIMESTAMP_WRITES_BYTES, 8L);
    }

    static boolean requested() {
        String prop = System.getProperty("babble.wgpu.profile", "");
        String env = System.getenv("BABBLE_WGPU_PROFILE");
        return "true".equalsIgnoreCase(prop)
                || "1".equals(prop)
                || "coarse".equalsIgnoreCase(prop)
                || "1".equals(env)
                || "true".equalsIgnoreCase(env)
                || "coarse".equalsIgnoreCase(env);
    }

    /**
     * Coarse mode times whole compute passes (many dispatches) instead of isolating each dispatch,
     * measuring real batched GPU occupancy including inter-dispatch barriers.
     */
    boolean coarse() {
        return coarse;
    }

    private final boolean coarse =
            "coarse".equalsIgnoreCase(System.getProperty("babble.wgpu.profile", ""))
                    || "coarse".equalsIgnoreCase(System.getenv("BABBLE_WGPU_PROFILE"));

    /** Creates the profiler's query set and buffers, or returns {@code null} when unsupported. */
    static WgpuProfiler tryCreate(WgpuFfmBindings b, MemorySegment device, WgpuContext ctx) {
        if (b.deviceCreateQuerySet == null
                || b.commandEncoderResolveQuerySet == null
                || b.querySetRelease == null) {
            return null;
        }
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment desc = arena.allocate(WgpuFfmBindings.QUERY_SET_DESCRIPTOR_BYTES, 8L);
            desc.fill((byte) 0);
            desc.set(ValueLayout.JAVA_INT, 24L, WgpuFfmBindings.WGPU_QUERY_TYPE_TIMESTAMP);
            desc.set(ValueLayout.JAVA_INT, 28L, MAX_SLOTS * 2);
            MemorySegment qs = (MemorySegment) b.deviceCreateQuerySet.invokeExact(device, desc);
            if (WgpuContext.isNull(qs)) {
                return null;
            }
            long bytes = MAX_SLOTS * 2L * 8L;
            MemorySegment resolve =
                    ctx.createRawBuffer(
                            bytes,
                            WgpuFfmBindings.WGPU_BUFFER_USAGE_QUERY_RESOLVE
                                    | WgpuFfmBindings.WGPU_BUFFER_USAGE_COPY_SRC);
            MemorySegment staging =
                    ctx.createRawBuffer(bytes, WgpuFfmBindings.WGPU_BUFFER_USAGE_STAGING_READ);
            return new WgpuProfiler(b, qs, resolve, staging);
        } catch (Throwable t) {
            return null;
        }
    }

    boolean slotsFull() {
        return slotLabels.size() >= MAX_SLOTS;
    }

    int pendingSlots() {
        return slotLabels.size();
    }

    /** Begins a timestamped compute pass for the next dispatch labelled {@code key}. */
    MemorySegment beginTimedPass(MemorySegment encoder, String key) throws Throwable {
        int slot = slotLabels.size();
        slotLabels.add(key);
        tsWrites.fill((byte) 0);
        tsWrites.set(ValueLayout.ADDRESS, 8L, querySet);
        tsWrites.set(ValueLayout.JAVA_INT, 16L, slot * 2);
        tsWrites.set(ValueLayout.JAVA_INT, 20L, slot * 2 + 1);
        passDesc.fill((byte) 0);
        passDesc.set(ValueLayout.ADDRESS, 24L, tsWrites);
        totalDispatches++;
        return (MemorySegment) b.commandEncoderBeginComputePass.invokeExact(encoder, passDesc);
    }

    /** Records the query resolve + staging copy into {@code encoder} before it is finished. */
    void recordResolve(MemorySegment encoder) throws Throwable {
        int n = slotLabels.size();
        if (n == 0) {
            return;
        }
        b.commandEncoderResolveQuerySet.invokeExact(encoder, querySet, 0, n * 2, resolveBuffer, 0L);
        b.commandEncoderCopyBufferToBuffer.invokeExact(
                encoder, resolveBuffer, 0L, stagingBuffer, 0L, n * 16L);
    }

    /** Reads back resolved timestamps after submit and accumulates per-label GPU time. */
    void collect(WgpuContext ctx) {
        int n = slotLabels.size();
        if (n == 0) {
            return;
        }
        long bytes = n * 16L;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment host = arena.allocate(bytes, 8L);
            ctx.readbackStagingDirect(stagingBuffer, host, bytes);
            long first = Long.MAX_VALUE;
            long last = Long.MIN_VALUE;
            long prevT1 = -1L;
            for (int i = 0; i < n; i++) {
                long t0 = host.get(ValueLayout.JAVA_LONG, i * 16L);
                long t1 = host.get(ValueLayout.JAVA_LONG, i * 16L + 8L);
                first = Math.min(first, t0);
                last = Math.max(last, t1);
                long dt = t1 > t0 ? t1 - t0 : 0L;
                long gap = (prevT1 >= 0L && t0 > prevT1) ? (t0 - prevT1) : 0L;
                prevT1 = t1;
                long[] s = stats.computeIfAbsent(slotLabels.get(i), k -> new long[3]);
                s[0] += dt;
                s[1]++;
                s[2] += gap;
                totalGpuNs += dt;
            }
            if (last > first) {
                spanNs += last - first;
            }
        } finally {
            slotLabels.clear();
        }
    }

    void addEncodeNs(long ns) {
        encodeNs += ns;
    }

    void addWaitNs(long ns) {
        waitNs += ns;
    }

    void countSubmit() {
        submits++;
    }

    synchronized void reset() {
        stats.clear();
        totalGpuNs = 0L;
        totalDispatches = 0L;
        encodeNs = 0L;
        submits = 0L;
        waitNs = 0L;
        spanNs = 0L;
    }

    void destroy(WgpuContext ctx) {
        ctx.destroyRawBuffer(resolveBuffer);
        ctx.destroyRawBuffer(stagingBuffer);
        if (!WgpuContext.isNull(querySet)) {
            try {
                b.querySetRelease.invokeExact(querySet);
            } catch (Throwable ignored) {
                // Best-effort shutdown cleanup.
            }
        }
    }

    /** Formats the accumulated per-kernel GPU time table, most expensive first. */
    String report() {
        StringBuilder sb = new StringBuilder();
        sb.append(
                String.format(
                        Locale.ROOT,
                        "[wgpu-profile] gpu=%.2f ms (submit spans %.2f ms) over %d dispatches, %d"
                                + " submits, host encode=%.2f ms, host wait=%.2f ms%n",
                        totalGpuNs / 1e6,
                        spanNs / 1e6,
                        totalDispatches,
                        submits,
                        encodeNs / 1e6,
                        waitNs / 1e6));
        List<Map.Entry<String, long[]>> rows = new ArrayList<>(stats.entrySet());
        rows.sort((x, y) ->
                Long.compare(y.getValue()[0] + y.getValue()[2], x.getValue()[0] + x.getValue()[2]));
        int shown = 0;
        for (Map.Entry<String, long[]> e : rows) {
            long[] s = e.getValue();
            sb.append(
                    String.format(
                            Locale.ROOT,
                            "[wgpu-profile] %6.2f%% %9.3f ms (gap %9.3f ms, %7.2f us/d) %7d x %8.2f us  %s%n",
                            totalGpuNs > 0 ? 100.0 * s[0] / totalGpuNs : 0.0,
                            s[0] / 1e6,
                            s[2] / 1e6,
                            s[2] / 1e3 / Math.max(1L, s[1]),
                            s[1],
                            s[0] / 1e3 / Math.max(1L, s[1]),
                            e.getKey()));
            if (++shown >= 60) {
                break;
            }
        }
        return sb.toString();
    }
}
