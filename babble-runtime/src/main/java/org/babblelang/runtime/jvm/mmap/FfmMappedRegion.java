package org.babblelang.runtime.jvm.mmap;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Direct JDK 25 {@link Arena#ofShared()} + {@link FileChannel#map} + {@link MemorySegment} 64-bit
 * memory-mapped file ({@code BIP033-D11}, {@code BIP074}). Supports multi-GB files with zero 2 GB
 * chunking and single-instruction unaligned little-endian loads.
 */
public final class FfmMappedRegion implements MappedFile {
    private static final ValueLayout.OfShort SHORT_LE =
            ValueLayout.JAVA_SHORT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfInt INT_LE =
            ValueLayout.JAVA_INT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfLong LONG_LE =
            ValueLayout.JAVA_LONG_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfFloat FLOAT_LE =
            ValueLayout.JAVA_FLOAT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfDouble DOUBLE_LE =
            ValueLayout.JAVA_DOUBLE_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);

    private final Arena arena;
    private final MemorySegment segment;
    private final AtomicBoolean closed;

    private FfmMappedRegion(Arena arena, MemorySegment segment, AtomicBoolean closed) {
        this.arena = arena;
        this.segment = segment;
        this.closed = closed;
    }

    @SuppressWarnings("MustBeClosedChecker")
    public static FfmMappedRegion openRead(Path path) throws IOException {
        Arena arena = Arena.ofShared();
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
            long fileSize = channel.size();
            MemorySegment seg =
                    fileSize == 0L
                            ? MemorySegment.NULL.reinterpret(0L)
                            : channel.map(FileChannel.MapMode.READ_ONLY, 0L, fileSize, arena);
            return new FfmMappedRegion(arena, seg, new AtomicBoolean(false));
        } catch (Throwable t) {
            arena.close();
            throw t;
        }
    }

    private void checkOpen() {
        if (closed.get()) {
            throw new IllegalStateException("MappedFile is closed");
        }
    }

    @Override
    public long size() {
        return segment.byteSize();
    }

    @Override
    public byte getByte(long offset) {
        checkOpen();
        return segment.get(ValueLayout.JAVA_BYTE, offset);
    }

    @Override
    public short getShortLE(long offset) {
        checkOpen();
        return segment.get(SHORT_LE, offset);
    }

    @Override
    public int getIntLE(long offset) {
        checkOpen();
        return segment.get(INT_LE, offset);
    }

    @Override
    public long getLongLE(long offset) {
        checkOpen();
        return segment.get(LONG_LE, offset);
    }

    @Override
    public float getFloatLE(long offset) {
        checkOpen();
        return segment.get(FLOAT_LE, offset);
    }

    @Override
    public double getDoubleLE(long offset) {
        checkOpen();
        return segment.get(DOUBLE_LE, offset);
    }

    @Override
    public void getBytes(long offset, byte[] dst, int dstOffset, int len) {
        checkOpen();
        if (len < 0 || dstOffset < 0 || dstOffset + len > dst.length) {
            throw new IndexOutOfBoundsException("Invalid destination range");
        }
        if (len == 0) {
            return;
        }
        MemorySegment.copy(segment, ValueLayout.JAVA_BYTE, offset, dst, dstOffset, len);
    }

    @Override
    public MappedRegion slice(long offset, long length) {
        checkOpen();
        if (offset < 0 || length < 0 || offset + length > segment.byteSize()) {
            throw new IndexOutOfBoundsException(
                    "Slice ["
                            + offset
                            + ", +"
                            + length
                            + ") out of bounds for size "
                            + segment.byteSize());
        }
        MemorySegment sub =
                length == 0L ? MemorySegment.NULL.reinterpret(0L) : segment.asSlice(offset, length);
        return new FfmSliceRegion(sub, closed);
    }

    @Override
    public MemorySegment nativeSegment() {
        checkOpen();
        return segment;
    }

    @Override
    public void load() {
        checkOpen();
        if (segment.byteSize() > 0L && segment.isMapped()) {
            segment.load();
        }
    }

    @Override
    public void unload() {
        checkOpen();
        if (segment.byteSize() > 0L && segment.isMapped()) {
            segment.unload();
        }
    }

    @Override
    public boolean isClosed() {
        return closed.get();
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            arena.close();
        }
    }

    private static final class FfmSliceRegion implements MappedRegion {
        private final MemorySegment segment;
        private final AtomicBoolean closed;

        FfmSliceRegion(MemorySegment segment, AtomicBoolean closed) {
            this.segment = segment;
            this.closed = closed;
        }

        private void checkOpen() {
            if (closed.get()) {
                throw new IllegalStateException("MappedFile is closed");
            }
        }

        @Override
        public long size() {
            return segment.byteSize();
        }

        @Override
        public byte getByte(long offset) {
            checkOpen();
            return segment.get(ValueLayout.JAVA_BYTE, offset);
        }

        @Override
        public short getShortLE(long offset) {
            checkOpen();
            return segment.get(SHORT_LE, offset);
        }

        @Override
        public int getIntLE(long offset) {
            checkOpen();
            return segment.get(INT_LE, offset);
        }

        @Override
        public long getLongLE(long offset) {
            checkOpen();
            return segment.get(LONG_LE, offset);
        }

        @Override
        public float getFloatLE(long offset) {
            checkOpen();
            return segment.get(FLOAT_LE, offset);
        }

        @Override
        public double getDoubleLE(long offset) {
            checkOpen();
            return segment.get(DOUBLE_LE, offset);
        }

        @Override
        public void getBytes(long offset, byte[] dst, int dstOffset, int len) {
            checkOpen();
            if (len == 0) {
                return;
            }
            MemorySegment.copy(segment, ValueLayout.JAVA_BYTE, offset, dst, dstOffset, len);
        }

        @Override
        public MappedRegion slice(long offset, long length) {
            checkOpen();
            if (offset < 0 || length < 0 || offset + length > segment.byteSize()) {
                throw new IndexOutOfBoundsException(
                        "Slice ["
                                + offset
                                + ", +"
                                + length
                                + ") out of bounds for size "
                                + segment.byteSize());
            }
            MemorySegment sub =
                    length == 0L
                            ? MemorySegment.NULL.reinterpret(0L)
                            : segment.asSlice(offset, length);
            return new FfmSliceRegion(sub, closed);
        }

        @Override
        public MemorySegment nativeSegment() {
            checkOpen();
            return segment;
        }
    }
}
