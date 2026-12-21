package org.babblelang.runtime.jvm.mmap;

import java.lang.foreign.MemorySegment;
import java.util.Objects;

/**
 * Heap {@code byte[]}-backed {@link MappedFile} for portable in-memory GGUF buffers and unit tests
 * ({@code BIP033-D11}).
 */
public final class HeapByteMappedRegion implements MappedFile {
    private final byte[] data;
    private final int baseOffset;
    private final int length;
    private volatile boolean closed;

    public HeapByteMappedRegion(byte[] data) {
        this(Objects.requireNonNull(data, "data"), 0, data.length);
    }

    public HeapByteMappedRegion(byte[] data, int baseOffset, int length) {
        Objects.requireNonNull(data, "data");
        if (baseOffset < 0 || length < 0 || baseOffset + length > data.length) {
            throw new IndexOutOfBoundsException(
                    "Range [" + baseOffset + ", +" + length + ") out of bounds for " + data.length);
        }
        this.data = data;
        this.baseOffset = baseOffset;
        this.length = length;
    }

    private int check(long offset, int width) {
        if (closed) {
            throw new IllegalStateException("MappedFile is closed");
        }
        if (offset < 0 || offset + width > length) {
            throw new IndexOutOfBoundsException(
                    "Offset " + offset + " (width " + width + ") out of bounds for size " + length);
        }
        return baseOffset + (int) offset;
    }

    @Override
    public long size() {
        return length;
    }

    @Override
    public byte getByte(long offset) {
        return data[check(offset, 1)];
    }

    @Override
    public short getShortLE(long offset) {
        int i = check(offset, 2);
        return (short) ((data[i] & 0xFF) | ((data[i + 1] & 0xFF) << 8));
    }

    @Override
    public int getIntLE(long offset) {
        int i = check(offset, 4);
        return (data[i] & 0xFF)
                | ((data[i + 1] & 0xFF) << 8)
                | ((data[i + 2] & 0xFF) << 16)
                | ((data[i + 3] & 0xFF) << 24);
    }

    @Override
    public long getLongLE(long offset) {
        int i = check(offset, 8);
        return (data[i] & 0xFFL)
                | ((data[i + 1] & 0xFFL) << 8)
                | ((data[i + 2] & 0xFFL) << 16)
                | ((data[i + 3] & 0xFFL) << 24)
                | ((data[i + 4] & 0xFFL) << 32)
                | ((data[i + 5] & 0xFFL) << 40)
                | ((data[i + 6] & 0xFFL) << 48)
                | ((data[i + 7] & 0xFFL) << 56);
    }

    @Override
    public float getFloatLE(long offset) {
        return Float.intBitsToFloat(getIntLE(offset));
    }

    @Override
    public double getDoubleLE(long offset) {
        return Double.longBitsToDouble(getLongLE(offset));
    }

    @Override
    public void getBytes(long offset, byte[] dst, int dstOffset, int len) {
        if (len < 0 || dstOffset < 0 || dstOffset + len > dst.length) {
            throw new IndexOutOfBoundsException("Invalid destination range");
        }
        int i = check(offset, len);
        System.arraycopy(data, i, dst, dstOffset, len);
    }

    @Override
    public MappedRegion slice(long offset, long sliceLength) {
        if (closed) {
            throw new IllegalStateException("MappedFile is closed");
        }
        if (offset < 0 || sliceLength < 0 || offset + sliceLength > length) {
            throw new IndexOutOfBoundsException(
                    "Slice ["
                            + offset
                            + ", +"
                            + sliceLength
                            + ") out of bounds for size "
                            + length);
        }
        return new HeapByteMappedRegion(data, baseOffset + (int) offset, (int) sliceLength);
    }

    /**
     * Returns a heap {@link MemorySegment} view over this region after checking liveness ({@code
     * BIP075-D3}).
     */
    public MemorySegment heapSegment() {
        if (closed) {
            throw new IllegalStateException("MappedFile is closed");
        }
        return MemorySegment.ofArray(data).asSlice(baseOffset, length);
    }

    @Override
    public void load() {}

    @Override
    public void unload() {}

    @Override
    public boolean isClosed() {
        return closed;
    }

    @Override
    public void close() {
        closed = true;
    }
}
