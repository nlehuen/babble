package org.babblelang.runtime.jvm;

/** What {@code par.forEachTileMut} calls with each tile and the place of its first element. */
@FunctionalInterface
public interface TileConsumer<S> {
    void accept(int row, int col, S tile);
}
