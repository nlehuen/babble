package org.babblelang.runtime.jvm;

/**
 * What {@code par.forEachSliceMut} calls with a row of each of three arrays ({@code BIP108-D10}).
 */
@FunctionalInterface
public interface SliceConsumer3<A, B, C> {
    void accept(int index, A first, B second, C third);
}
