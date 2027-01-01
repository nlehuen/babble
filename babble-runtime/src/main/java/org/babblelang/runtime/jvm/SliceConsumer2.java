package org.babblelang.runtime.jvm;

/** What {@code par.forEachSliceMut} calls with a row of each of two arrays ({@code BIP108-D10}). */
@FunctionalInterface
public interface SliceConsumer2<A, B> {
    void accept(int index, A first, B second);
}
