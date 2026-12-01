package org.babblelang.runtime.jvm;

/**
 * Static factory methods for constructing {@link Range} instances, separated from the {@link Range}
 * interface so runtime type checks ({@code x instanceof Range}) do not pull all concrete range
 * implementations and iterators into tree-shaken AOT jars.
 */
public final class Ranges {
    private Ranges() {}

    public static IntRange<Byte> ofByte(byte start, byte end, boolean inclusive) {
        return IntRange.ofByte(start, end, inclusive);
    }

    public static IntRange<Byte> ofByte(byte start, byte end, boolean inclusive, int step) {
        return IntRange.ofByte(start, end, inclusive, step);
    }

    public static IntRange<Short> ofShort(short start, short end, boolean inclusive) {
        return IntRange.ofShort(start, end, inclusive);
    }

    public static IntRange<Short> ofShort(short start, short end, boolean inclusive, int step) {
        return IntRange.ofShort(start, end, inclusive, step);
    }

    public static IntRange<Integer> ofInt(int start, int end, boolean inclusive) {
        return IntRange.ofInt(start, end, inclusive);
    }

    public static IntRange<Integer> ofInt(int start, int end, boolean inclusive, int step) {
        return IntRange.ofInt(start, end, inclusive, step);
    }

    public static LongRange ofLong(long start, long end, boolean inclusive) {
        return LongRange.of(start, end, inclusive);
    }

    public static LongRange ofLong(long start, long end, boolean inclusive, long step) {
        return LongRange.of(start, end, inclusive, step);
    }

    public static CharRange ofChar(char start, char end, boolean inclusive) {
        return CharRange.of(start, end, inclusive);
    }

    public static CharRange ofChar(char start, char end, boolean inclusive, int step) {
        return CharRange.of(start, end, inclusive, step);
    }

    public static DoubleRange<Float> ofFloat(float start, float end, boolean inclusive) {
        return DoubleRange.ofFloat(start, end, inclusive);
    }

    public static DoubleRange<Double> ofDouble(double start, double end, boolean inclusive) {
        return DoubleRange.ofDouble(start, end, inclusive);
    }

    public static <T extends Comparable<? super T>> ComparableRange<T> ofComparable(
            T start, T end, boolean inclusive) {
        return new ComparableRange<>(start, end, inclusive);
    }
}
