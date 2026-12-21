package org.babblelang.runtime.jvm.mmap;

/**
 * Closeable read-only memory-mapped file handle ({@code BIP033-D11}). Deterministic {@link
 * #close()} unmaps the underlying OS mapping immediately.
 */
public interface MappedFile extends MappedRegion, AutoCloseable {
    /** Hints the OS to fault pages into RAM (best-effort no-op on non-mapped regions). */
    void load();

    /** Hints the OS that mapped pages may be evicted (best-effort no-op on non-mapped regions). */
    void unload();

    /** Whether {@link #close()} has been called. */
    boolean isClosed();

    @Override
    void close();
}
