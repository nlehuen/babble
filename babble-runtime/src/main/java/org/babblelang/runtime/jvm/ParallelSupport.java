package org.babblelang.runtime.jvm;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntConsumer;
import java.util.function.IntFunction;
import java.util.function.IntPredicate;
import java.util.function.LongFunction;
import java.util.function.Predicate;

/**
 * Runtime support for {@code parallel (...)} and {@code std/parallel} combinators ({@code BIP043}),
 * backed by {@link PlatformRuntime} and strictly confined to {@code java.base}.
 *
 * <p>Methods called from {@code std/parallel.jvm.ba} accept standard {@code java.util.function.*}
 * SAM interfaces so Babble's {@link Faces#toJavaSam} automatically captures the active {@link
 * ScriptRuntime} across both interpreted and compiled execution modes.
 */
public final class ParallelSupport {
    private ParallelSupport() {}

    /** Executes Java {@link Callable}s via {@link PlatformRuntime#forkJoin(Callable[])}. */
    public static Object[] forkJoinCallables(Callable<Object>[] branches) {
        return PlatformRuntime.current().forkJoin(branches);
    }

    private static int checkedIntRangeLength(int start, int end) {
        long len = (long) end - (long) start;
        if (len <= 0L) {
            return 0;
        }
        if (len > Integer.MAX_VALUE) {
            throw new BabbleException("Parallel range too large: " + len);
        }
        return (int) len;
    }

    private static int checkedLongRangeLength(long start, long end) {
        if (end <= start) {
            return 0;
        }
        long len;
        try {
            len = Math.subtractExact(end, start);
        } catch (ArithmeticException overflow) {
            throw new BabbleException("Parallel range too large");
        }
        if (len > Integer.MAX_VALUE) {
            throw new BabbleException("Parallel range too large: " + len);
        }
        return (int) len;
    }

    /** Parallel map over an integer range {@code [start, end)} preserving exact index order. */
    public static <U> List<U> mapRange(
            int start, int end, IntFunction<U> fn, int threads, int chunkSize) {
        int count = checkedIntRangeLength(start, end);
        if (count == 0) {
            return new ArrayList<>(0);
        }
        @SuppressWarnings("unchecked")
        U[] out = (U[]) new Object[count];
        PlatformRuntime.current()
                .parallelFor(
                        count,
                        threads,
                        chunkSize,
                        (lo, hi) -> {
                            for (int i = lo; i < hi; i++) {
                                out[i] = fn.apply(start + i);
                            }
                        });
        return toArrayList(out);
    }

    /** Parallel map over a long range {@code [start, end)} preserving exact index order. */
    public static <U> List<U> mapLongRange(
            long start, long end, LongFunction<U> fn, int threads, int chunkSize) {
        int count = checkedLongRangeLength(start, end);
        if (count == 0) {
            return new ArrayList<>(0);
        }
        @SuppressWarnings("unchecked")
        U[] out = (U[]) new Object[count];
        PlatformRuntime.current()
                .parallelFor(
                        count,
                        threads,
                        chunkSize,
                        (lo, hi) -> {
                            for (int i = lo; i < hi; i++) {
                                out[i] = fn.apply(start + i);
                            }
                        });
        return toArrayList(out);
    }

    /** Parallel map over a {@link List} preserving exact index order. */
    @SuppressWarnings("unchecked")
    public static <T, U> List<U> mapList(
            List<T> xs, Function<T, U> fn, int threads, int chunkSize) {
        int count = xs.size();
        if (count == 0) {
            return new ArrayList<>(0);
        }
        Object[] snapshot = xs.toArray();
        U[] out = (U[]) new Object[count];
        PlatformRuntime.current()
                .parallelFor(
                        count,
                        threads,
                        chunkSize,
                        (lo, hi) -> {
                            for (int i = lo; i < hi; i++) {
                                out[i] = fn.apply((T) snapshot[i]);
                            }
                        });
        return toArrayList(out);
    }

    /** Parallel map over any JVM array preserving exact index order. */
    @SuppressWarnings("unchecked")
    public static <T, U> List<U> mapArray(
            Object arr, Function<T, U> fn, int threads, int chunkSize) {
        int count = Array.getLength(arr);
        if (count == 0) {
            return new ArrayList<>(0);
        }
        U[] out = (U[]) new Object[count];
        PlatformRuntime.current()
                .parallelFor(
                        count,
                        threads,
                        chunkSize,
                        (lo, hi) -> {
                            for (int i = lo; i < hi; i++) {
                                out[i] = fn.apply((T) Array.get(arr, i));
                            }
                        });
        return toArrayList(out);
    }

    /** Parallel filter over an integer range {@code [start, end)} preserving exact order. */
    public static List<Integer> filterRange(
            int start, int end, IntPredicate pred, int threads, int chunkSize) {
        int count = checkedIntRangeLength(start, end);
        if (count == 0) {
            return new ArrayList<>(0);
        }
        boolean[] keep = new boolean[count];
        PlatformRuntime.current()
                .parallelFor(
                        count,
                        threads,
                        chunkSize,
                        (lo, hi) -> {
                            for (int i = lo; i < hi; i++) {
                                keep[i] = pred.test(start + i);
                            }
                        });
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            if (keep[i]) {
                out.add(start + i);
            }
        }
        return out;
    }

    /** Parallel filter over a {@link List} preserving exact input order. */
    @SuppressWarnings("unchecked")
    public static <T> List<T> filterList(
            List<T> xs, Predicate<T> pred, int threads, int chunkSize) {
        int count = xs.size();
        if (count == 0) {
            return new ArrayList<>(0);
        }
        Object[] snapshot = xs.toArray();
        boolean[] keep = new boolean[count];
        PlatformRuntime.current()
                .parallelFor(
                        count,
                        threads,
                        chunkSize,
                        (lo, hi) -> {
                            for (int i = lo; i < hi; i++) {
                                keep[i] = pred.test((T) snapshot[i]);
                            }
                        });
        List<T> out = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            if (keep[i]) {
                out.add((T) snapshot[i]);
            }
        }
        return out;
    }

    /** Parallel filter over a JVM array preserving exact input order. */
    @SuppressWarnings("unchecked")
    public static <T> List<T> filterArray(
            Object arr, Predicate<T> pred, int threads, int chunkSize) {
        int count = Array.getLength(arr);
        if (count == 0) {
            return new ArrayList<>(0);
        }
        boolean[] keep = new boolean[count];
        PlatformRuntime.current()
                .parallelFor(
                        count,
                        threads,
                        chunkSize,
                        (lo, hi) -> {
                            for (int i = lo; i < hi; i++) {
                                keep[i] = pred.test((T) Array.get(arr, i));
                            }
                        });
        List<T> out = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            if (keep[i]) {
                out.add((T) Array.get(arr, i));
            }
        }
        return out;
    }

    /**
     * Deterministic associative chunked tree reduction over {@code [0, count)} (matching {@code
     * BabbleFormal.ParallelDRF.parallel_reduce_chunks_eq_foldl}, {@code BIP043-D14}): folds each
     * non-empty chunk independently, merges chunk results left-to-right with {@code combine}, and
     * applies {@code seed} once on the left so {@code seed} need not be a two-sided identity.
     */
    @SuppressWarnings("unchecked")
    private static <R> R reduceIndexed(
            int count,
            R seed,
            IntFunction<R> mapper,
            BiFunction<R, R, R> combine,
            int threads,
            int chunkSize) {
        if (count <= 0) {
            return seed;
        }
        int workers = PlatformRuntime.effectiveWorkers(threads, count);
        int step = PlatformRuntime.adaptiveChunkSize(count, workers, chunkSize);
        if (workers <= 1 || step >= count) {
            R acc = seed;
            for (int i = 0; i < count; i++) {
                acc = combine.apply(acc, mapper.apply(i));
            }
            return acc;
        }
        int numChunks = (count + step - 1) / step;
        R[] chunkResults = (R[]) new Object[numChunks];
        PlatformRuntime.current()
                .parallelFor(
                        numChunks,
                        workers,
                        1,
                        (cLo, cHi) -> {
                            for (int c = cLo; c < cHi; c++) {
                                int lo = c * step;
                                int hi = Math.min(lo + step, count);
                                R acc = mapper.apply(lo);
                                for (int i = lo + 1; i < hi; i++) {
                                    acc = combine.apply(acc, mapper.apply(i));
                                }
                                chunkResults[c] = acc;
                            }
                        });
        R total = chunkResults[0];
        for (int c = 1; c < numChunks; c++) {
            total = combine.apply(total, chunkResults[c]);
        }
        return combine.apply(seed, total);
    }

    public static <R> R reduceRange(
            int start,
            int end,
            R seed,
            IntFunction<R> map,
            BiFunction<R, R, R> combine,
            int threads,
            int chunkSize) {
        int count = checkedIntRangeLength(start, end);
        return reduceIndexed(count, seed, i -> map.apply(start + i), combine, threads, chunkSize);
    }

    public static Integer reduceRangeDirect(
            int start,
            int end,
            int seed,
            BiFunction<Integer, Integer, Integer> combine,
            int threads,
            int chunkSize) {
        int count = checkedIntRangeLength(start, end);
        return reduceIndexed(count, seed, i -> start + i, combine, threads, chunkSize);
    }

    @SuppressWarnings("unchecked")
    public static <T, R> R reduceList(
            List<T> xs,
            R seed,
            Function<T, R> map,
            BiFunction<R, R, R> combine,
            int threads,
            int chunkSize) {
        Object[] snapshot = xs.toArray();
        return reduceIndexed(
                snapshot.length,
                seed,
                i -> map.apply((T) snapshot[i]),
                combine,
                threads,
                chunkSize);
    }

    @SuppressWarnings("unchecked")
    public static <T> T reduceListDirect(
            List<T> xs, T seed, BiFunction<T, T, T> combine, int threads, int chunkSize) {
        Object[] snapshot = xs.toArray();
        return reduceIndexed(
                snapshot.length, seed, i -> (T) snapshot[i], combine, threads, chunkSize);
    }

    @SuppressWarnings("unchecked")
    public static <T, R> R reduceArray(
            Object arr,
            R seed,
            Function<T, R> map,
            BiFunction<R, R, R> combine,
            int threads,
            int chunkSize) {
        int count = Array.getLength(arr);
        return reduceIndexed(
                count, seed, i -> map.apply((T) Array.get(arr, i)), combine, threads, chunkSize);
    }

    @SuppressWarnings("unchecked")
    public static <T> T reduceArrayDirect(
            Object arr, T seed, BiFunction<T, T, T> combine, int threads, int chunkSize) {
        int count = Array.getLength(arr);
        return reduceIndexed(count, seed, i -> (T) Array.get(arr, i), combine, threads, chunkSize);
    }

    public static void forEachRange(
            int start, int end, IntConsumer fn, int threads, int chunkSize) {
        int count = checkedIntRangeLength(start, end);
        PlatformRuntime.current()
                .parallelFor(
                        count,
                        threads,
                        chunkSize,
                        (lo, hi) -> {
                            for (int i = lo; i < hi; i++) {
                                fn.accept(start + i);
                            }
                        });
    }

    @SuppressWarnings("unchecked")
    public static <T> void forEachList(List<T> xs, Consumer<T> fn, int threads, int chunkSize) {
        int count = xs.size();
        Object[] snapshot = xs.toArray();
        PlatformRuntime.current()
                .parallelFor(
                        count,
                        threads,
                        chunkSize,
                        (lo, hi) -> {
                            for (int i = lo; i < hi; i++) {
                                fn.accept((T) snapshot[i]);
                            }
                        });
    }

    @SuppressWarnings("unchecked")
    public static <T> void forEachArray(Object arr, Consumer<T> fn, int threads, int chunkSize) {
        int count = Array.getLength(arr);
        PlatformRuntime.current()
                .parallelFor(
                        count,
                        threads,
                        chunkSize,
                        (lo, hi) -> {
                            for (int i = lo; i < hi; i++) {
                                fn.accept((T) Array.get(arr, i));
                            }
                        });
    }

    /** Disjoint in-place fill of a {@code mut unique} JVM array ({@code BIP043-D7}). */
    public static <T> void fillArray(Object dst, IntFunction<T> fn, int threads, int chunkSize) {
        int count = Array.getLength(dst);
        PlatformRuntime.current()
                .parallelFor(
                        count,
                        threads,
                        chunkSize,
                        (lo, hi) -> {
                            for (int i = lo; i < hi; i++) {
                                Array.set(dst, i, fn.apply(i));
                            }
                        });
    }

    /** Disjoint in-place fill of a pre-sized {@code mut unique} list ({@code BIP043-D7}). */
    @SuppressWarnings("unchecked")
    public static <T> void fillList(List<T> dst, IntFunction<T> fn, int threads, int chunkSize) {
        int count = dst.size();
        T[] out = (T[]) new Object[count];
        PlatformRuntime.current()
                .parallelFor(
                        count,
                        threads,
                        chunkSize,
                        (lo, hi) -> {
                            for (int i = lo; i < hi; i++) {
                                out[i] = fn.apply(i);
                            }
                        });
        for (int i = 0; i < count; i++) {
            dst.set(i, out[i]);
        }
    }

    /** Disjoint in-place map of a {@code mut unique} JVM array ({@code BIP043-D7}). */
    @SuppressWarnings("unchecked")
    public static <T> void mapInPlaceArray(
            Object xs, Function<T, T> fn, int threads, int chunkSize) {
        int count = Array.getLength(xs);
        PlatformRuntime.current()
                .parallelFor(
                        count,
                        threads,
                        chunkSize,
                        (lo, hi) -> {
                            for (int i = lo; i < hi; i++) {
                                Array.set(xs, i, fn.apply((T) Array.get(xs, i)));
                            }
                        });
    }

    /** Disjoint in-place map of a {@code mut unique} list ({@code BIP043-D7}). */
    @SuppressWarnings("unchecked")
    public static <T> void mapInPlaceList(
            List<T> xs, Function<T, T> fn, int threads, int chunkSize) {
        int count = xs.size();
        Object[] snapshot = xs.toArray();
        T[] out = (T[]) new Object[count];
        PlatformRuntime.current()
                .parallelFor(
                        count,
                        threads,
                        chunkSize,
                        (lo, hi) -> {
                            for (int i = lo; i < hi; i++) {
                                out[i] = fn.apply((T) snapshot[i]);
                            }
                        });
        for (int i = 0; i < count; i++) {
            xs.set(i, out[i]);
        }
    }

    /** Disjoint in-place element mutation over a {@code mut unique} array ({@code BIP043-D7}). */
    @SuppressWarnings("unchecked")
    public static <T> void forEachMutArray(Object xs, Consumer<T> fn, int threads, int chunkSize) {
        int count = Array.getLength(xs);
        PlatformRuntime.current()
                .parallelFor(
                        count,
                        threads,
                        chunkSize,
                        (lo, hi) -> {
                            for (int i = lo; i < hi; i++) {
                                fn.accept((T) Array.get(xs, i));
                            }
                        });
    }

    /** Disjoint in-place element mutation over a {@code mut unique} list ({@code BIP043-D7}). */
    @SuppressWarnings("unchecked")
    public static <T> void forEachMutList(List<T> xs, Consumer<T> fn, int threads, int chunkSize) {
        int count = xs.size();
        Object[] snapshot = xs.toArray();
        PlatformRuntime.current()
                .parallelFor(
                        count,
                        threads,
                        chunkSize,
                        (lo, hi) -> {
                            for (int i = lo; i < hi; i++) {
                                fn.accept((T) snapshot[i]);
                            }
                        });
    }

    /** Parallel map over any {@link Range} of {@code int} (fast-pathing contiguous ascending). */
    public static <U> List<U> mapIntRange(
            Range<Integer> r, IntFunction<U> fn, int threads, int chunkSize) {
        if (r.isEmpty()) {
            return new ArrayList<>(0);
        }
        IntRange<?> ir = contiguousAscendingIntRange(r);
        if (ir != null) {
            return mapRange(ir.startInt(), exclusiveEnd(ir), fn, threads, chunkSize);
        }
        return mapList(materializeIntRange(r), fn::apply, threads, chunkSize);
    }

    /** Parallel map over any {@link Range} of {@code long} (fast-pathing contiguous ascending). */
    public static <U> List<U> mapLongRangeObj(
            Range<Long> r, LongFunction<U> fn, int threads, int chunkSize) {
        if (r.isEmpty()) {
            return new ArrayList<>(0);
        }
        if (r instanceof LongRange lr
                && !lr.descending()
                && lr.step() == 1L
                && (!lr.inclusive() || lr.endLong() < Long.MAX_VALUE)) {
            long end = lr.inclusive() ? lr.endLong() + 1L : lr.endLong();
            return mapLongRange(lr.startLong(), end, fn, threads, chunkSize);
        }
        List<Long> elems = new ArrayList<>();
        for (Object o : (Iterable<?>) r) {
            elems.add((Long) o);
        }
        return mapList(elems, fn::apply, threads, chunkSize);
    }

    /** Parallel filter over any {@link Range} of {@code int}. */
    public static List<Integer> filterIntRange(
            Range<Integer> r, IntPredicate pred, int threads, int chunkSize) {
        if (r.isEmpty()) {
            return new ArrayList<>(0);
        }
        IntRange<?> ir = contiguousAscendingIntRange(r);
        if (ir != null) {
            return filterRange(ir.startInt(), exclusiveEnd(ir), pred, threads, chunkSize);
        }
        return filterList(materializeIntRange(r), pred::test, threads, chunkSize);
    }

    /** Parallel direct reduction over any {@link Range} of {@code int}. */
    public static Integer reduceIntRangeDirect(
            Range<Integer> r,
            int seed,
            BiFunction<Integer, Integer, Integer> combine,
            int threads,
            int chunkSize) {
        if (r.isEmpty()) {
            return seed;
        }
        IntRange<?> ir = contiguousAscendingIntRange(r);
        if (ir != null) {
            return reduceRangeDirect(
                    ir.startInt(), exclusiveEnd(ir), seed, combine, threads, chunkSize);
        }
        return reduceListDirect(materializeIntRange(r), seed, combine, threads, chunkSize);
    }

    /** Parallel map-reduce over any {@link Range} of {@code int}. */
    public static <R> R reduceIntRange(
            Range<Integer> r,
            R seed,
            IntFunction<R> mapper,
            BiFunction<R, R, R> combine,
            int threads,
            int chunkSize) {
        if (r.isEmpty()) {
            return seed;
        }
        IntRange<?> ir = contiguousAscendingIntRange(r);
        if (ir != null) {
            return reduceRange(
                    ir.startInt(), exclusiveEnd(ir), seed, mapper, combine, threads, chunkSize);
        }
        return reduceList(materializeIntRange(r), seed, mapper::apply, combine, threads, chunkSize);
    }

    /**
     * Disjoint parallel chunk mutation over any JVM array ({@code BIP078-D3}): partitions {@code
     * dst} into non-overlapping {@link Slice}s of size {@code chunkSize} (last chunk possibly
     * shorter) and invokes {@code fn.accept(chunkIdx, chunkSlice)} concurrently.
     */
    @SuppressWarnings("unchecked")
    public static <S> void forEachChunkMutArray(
            Object dst, int chunkSize, BiConsumer<Integer, S> fn, int threads) {
        if (chunkSize <= 0) {
            throw new IllegalArgumentException("chunkSize must be positive: " + chunkSize);
        }
        Object raw = Values.unwrap(dst);
        int len = Array.getLength(raw);
        if (len == 0) {
            return;
        }
        int numChunks = (int) (((long) len + chunkSize - 1L) / chunkSize);
        PlatformRuntime.current()
                .parallelFor(
                        numChunks,
                        threads,
                        1,
                        (lo, hi) -> {
                            for (int c = lo; c < hi; c++) {
                                int start = c * chunkSize;
                                int end = Math.min(start + chunkSize, len);
                                fn.accept(c, (S) Slice.ofRange(raw, start, end));
                            }
                        });
    }

    /** Rows of axis 0 of {@code dst}, each a view that no other call gets ({@code BIP108-D10}). */
    @SuppressWarnings("unchecked")
    public static <S> void forEachSliceMut(Object dst, BiConsumer<Integer, S> fn, int threads) {
        NdSlice view = rowsOf(dst);
        forEachRow(view.dim(0), threads, i -> fn.accept(i, (S) view.select(0, i)));
    }

    /** As {@link #forEachSliceMut(Object, BiConsumer, int)}, with the same row of two arrays. */
    @SuppressWarnings("unchecked")
    public static <A, B> void forEachSliceMut2(
            Object first, Object second, SliceConsumer2<A, B> fn, int threads) {
        NdSlice a = rowsOf(first);
        NdSlice b = rowsOf(second);
        checkSameRows(a, b);
        forEachRow(a.dim(0), threads, i -> fn.accept(i, (A) a.select(0, i), (B) b.select(0, i)));
    }

    /** As {@link #forEachSliceMut(Object, BiConsumer, int)}, with the same row of three arrays. */
    @SuppressWarnings("unchecked")
    public static <A, B, C> void forEachSliceMut3(
            Object first, Object second, Object third, SliceConsumer3<A, B, C> fn, int threads) {
        NdSlice a = rowsOf(first);
        NdSlice b = rowsOf(second);
        NdSlice c = rowsOf(third);
        checkSameRows(a, b);
        checkSameRows(a, c);
        forEachRow(
                a.dim(0),
                threads,
                i -> fn.accept(i, (A) a.select(0, i), (B) b.select(0, i), (C) c.select(0, i)));
    }

    /** Tiles of axes 0 and 1 of {@code dst}. Those on the far edges can be smaller. */
    @SuppressWarnings("unchecked")
    public static <S> void forEachTileMut(
            Object dst, int tileRows, int tileCols, TileConsumer<S> fn, int threads) {
        if (tileRows <= 0 || tileCols <= 0) {
            throw new BabbleException("tile size must be positive: " + tileRows + " x " + tileCols);
        }
        NdSlice view = rowsOf(dst);
        int rows = view.dim(0);
        int cols = view.dim(1);
        int across = (int) (((long) cols + tileCols - 1L) / tileCols);
        long tiles = ((long) rows + tileRows - 1L) / tileRows * across;
        PlatformRuntime.current()
                .parallelFor(
                        Math.toIntExact(tiles),
                        threads,
                        1,
                        (lo, hi) -> {
                            for (int t = lo; t < hi; t++) {
                                int r0 = t / across * tileRows;
                                int c0 = t % across * tileCols;
                                Range<?> r = tileRange(r0, tileRows, rows);
                                Range<?> c = tileRange(c0, tileCols, cols);
                                NdSlice band = view.sliceAxis(0, r);
                                fn.accept(r0, c0, (S) band.sliceAxis(1, c));
                            }
                        });
    }

    private static Range<?> tileRange(int from, int size, int bound) {
        return IntRange.ofInt(from, (int) Math.min((long) from + size, bound), false);
    }

    private static NdSlice rowsOf(Object dst) {
        int rank = NdSeqRuntime.rank(dst);
        if (rank < 2) {
            throw new BabbleException(
                    "expected an array or slice with at least 2 axes, got " + rank);
        }
        return NdSeqRuntime.toNdSlice(dst);
    }

    private static void checkSameRows(NdSlice a, NdSlice b) {
        if (a.dim(0) != b.dim(0)) {
            throw new BabbleException(
                    "axis 0 must have the same size in each destination, got "
                            + a.dim(0)
                            + " and "
                            + b.dim(0));
        }
    }

    private static void forEachRow(int rows, int threads, IntConsumer row) {
        PlatformRuntime.current()
                .parallelFor(
                        rows,
                        threads,
                        0,
                        (lo, hi) -> {
                            for (int i = lo; i < hi; i++) {
                                row.accept(i);
                            }
                        });
    }

    /** Parallel forEach over any {@link Range} of {@code int}. */
    public static void forEachIntRange(
            Range<Integer> r, IntConsumer fn, int threads, int chunkSize) {
        if (r.isEmpty()) {
            return;
        }
        IntRange<?> ir = contiguousAscendingIntRange(r);
        if (ir != null) {
            forEachRange(ir.startInt(), exclusiveEnd(ir), fn, threads, chunkSize);
            return;
        }
        forEachList(materializeIntRange(r), fn::accept, threads, chunkSize);
    }

    private static IntRange<?> contiguousAscendingIntRange(Range<Integer> r) {
        if (r instanceof IntRange<?> ir
                && !ir.descending()
                && ir.step() == 1
                && (!ir.inclusive() || ir.endInt() < Integer.MAX_VALUE)) {
            return ir;
        }
        return null;
    }

    private static int exclusiveEnd(IntRange<?> ir) {
        return ir.inclusive() ? ir.endInt() + 1 : ir.endInt();
    }

    private static List<Integer> materializeIntRange(Range<Integer> r) {
        List<Integer> elems = new ArrayList<>();
        for (Object o : (Iterable<?>) r) {
            elems.add(((Number) o).intValue());
        }
        return elems;
    }

    private static <U> List<U> toArrayList(U[] arr) {
        List<U> list = new ArrayList<>(arr.length);
        for (U item : arr) {
            list.add(item);
        }
        return list;
    }
}
