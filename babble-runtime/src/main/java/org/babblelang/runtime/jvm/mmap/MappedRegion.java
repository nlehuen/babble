package org.babblelang.runtime.jvm.mmap;

import java.lang.foreign.MemorySegment;

/**
 * Read-only 64-bit little-endian random-access binary region ({@code BIP033-D11}), backed by a
 * direct JDK 25 {@link MemorySegment} ({@link FfmMappedRegion}) or a heap byte array ({@link
 * HeapByteMappedRegion}).
 *
 * <p>Strictly {@code java.base}-only.
 */
public interface MappedRegion {
    /** Total size of this region in bytes. */
    long size();

    /** Reads a single signed byte at {@code offset}. */
    byte getByte(long offset);

    /** Reads a little-endian 16-bit integer at {@code offset}. */
    short getShortLE(long offset);

    /** Reads a little-endian 32-bit integer at {@code offset}. */
    int getIntLE(long offset);

    /** Reads a little-endian 64-bit integer at {@code offset}. */
    long getLongLE(long offset);

    /** Reads a little-endian IEEE-754 32-bit float at {@code offset}. */
    float getFloatLE(long offset);

    /** Reads a little-endian IEEE-754 64-bit double at {@code offset}. */
    double getDoubleLE(long offset);

    /** Copies {@code len} bytes starting at {@code offset} into {@code dst[dstOffset..]}. */
    void getBytes(long offset, byte[] dst, int dstOffset, int len);

    /** Returns a zero-copy sub-region covering {@code [offset, offset + length)}. */
    MappedRegion slice(long offset, long length);

    /**
     * Optional underlying {@link MemorySegment} for zero-copy native/FFM/quantization-kernel
     * access, or {@code null} when heap-backed.
     */
    default MemorySegment nativeSegment() {
        return null;
    }
}
