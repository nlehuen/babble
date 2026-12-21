package org.babblelang.runtime.jvm.mmap;

/**
 * Internal JVM bridge implemented by {@code std/io} {@code JvmMappedFile} / {@code JvmMappedSlice}
 * so {@code tensor.fromMmap} accesses the underlying zero-copy {@link MappedRegion} directly while
 * {@code std/io} keeps handle-table borrow/uniqueness safety ({@code BIP033-D11}).
 */
public interface MappedRegionProvider {
    MappedRegion unwrapMappedRegion();
}
