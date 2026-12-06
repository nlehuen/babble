package org.babblelang.zstd;

import org.babblelang.runtime.jvm.Callable;
import org.babblelang.runtime.jvm.Members;

/**
 * Streaming RFC 8878 Zstandard decoder wrapping {@code zstd.Decoder} ({@code BIP060-D5}, {@code
 * BIP060-D9}).
 */
public final class ZstdDecoder {
    private final Object handle;
    private final Callable stepFn;
    private final Callable feedFn;
    private final Callable finishFn;
    private final Callable resetFn;
    private final Callable hasPendingOutputFn;
    private final Callable bytesWrittenFn;
    private final Callable isAtFrameBoundaryFn;

    ZstdDecoder(Object handle) {
        this.handle = handle;
        this.stepFn = (Callable) Members.select(handle, "step", "Decoder");
        this.feedFn = (Callable) Members.select(handle, "feed", "Decoder");
        this.finishFn = (Callable) Members.select(handle, "finish", "Decoder");
        this.resetFn = (Callable) Members.select(handle, "reset", "Decoder");
        this.hasPendingOutputFn = (Callable) Members.select(handle, "hasPendingOutput", "Decoder");
        this.bytesWrittenFn = (Callable) Members.select(handle, "bytesWritten", "Decoder");
        this.isAtFrameBoundaryFn =
                (Callable) Members.select(handle, "isAtFrameBoundary", "Decoder");
    }

    public ZstdStepResult step(
            byte[] src, int srcOff, int srcLen, byte[] dst, int dstOff, int dstLen) {
        Object res = BabbleZstd.invoke(stepFn, src, srcOff, srcLen, dst, dstOff, dstLen);
        return BabbleZstd.toStepResult(res);
    }

    public byte[] feed(byte[] src) {
        return (byte[]) BabbleZstd.invoke(feedFn, src, 0, src.length);
    }

    public byte[] feed(byte[] src, int offset, int len) {
        return (byte[]) BabbleZstd.invoke(feedFn, src, offset, len);
    }

    public byte[] finish() {
        return (byte[]) BabbleZstd.invoke(finishFn);
    }

    public void reset(ZstdDictionary dict) {
        BabbleZstd.invoke(resetFn, ZstdDictionary.unwrap(dict));
    }

    public void reset() {
        reset(null);
    }

    public boolean hasPendingOutput() {
        return Boolean.TRUE.equals(BabbleZstd.invoke(hasPendingOutputFn));
    }

    public long bytesWritten() {
        return ((Number) BabbleZstd.invoke(bytesWrittenFn)).longValue();
    }

    public boolean isAtFrameBoundary() {
        return Boolean.TRUE.equals(BabbleZstd.invoke(isAtFrameBoundaryFn));
    }
}
