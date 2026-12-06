package org.babblelang.zstd;

import org.babblelang.runtime.jvm.Callable;
import org.babblelang.runtime.jvm.Members;

/**
 * Streaming RFC 8878 Zstandard encoder wrapping {@code zstd.Encoder} ({@code BIP060-D5}, {@code
 * BIP060-D9}).
 */
public final class ZstdEncoder {
    private final Object handle;
    private final Callable stepFn;
    private final Callable flushStepFn;
    private final Callable finishStepFn;
    private final Callable writeFn;
    private final Callable flushFn;
    private final Callable finishFn;
    private final Callable resetFn;
    private final Callable hasPendingOutputFn;
    private final Callable bytesReadFn;

    ZstdEncoder(Object handle) {
        this.handle = handle;
        this.stepFn = (Callable) Members.select(handle, "step", "Encoder");
        this.flushStepFn = (Callable) Members.select(handle, "flushStep", "Encoder");
        this.finishStepFn = (Callable) Members.select(handle, "finishStep", "Encoder");
        this.writeFn = (Callable) Members.select(handle, "write", "Encoder");
        this.flushFn = (Callable) Members.select(handle, "flush", "Encoder");
        this.finishFn = (Callable) Members.select(handle, "finish", "Encoder");
        this.resetFn = (Callable) Members.select(handle, "reset", "Encoder");
        this.hasPendingOutputFn = (Callable) Members.select(handle, "hasPendingOutput", "Encoder");
        this.bytesReadFn = (Callable) Members.select(handle, "bytesRead", "Encoder");
    }

    public ZstdStepResult step(
            byte[] src, int srcOff, int srcLen, byte[] dst, int dstOff, int dstLen) {
        Object res = BabbleZstd.invoke(stepFn, src, srcOff, srcLen, dst, dstOff, dstLen);
        return BabbleZstd.toStepResult(res);
    }

    public ZstdStepResult flushStep(byte[] dst, int dstOff, int dstLen) {
        Object res = BabbleZstd.invoke(flushStepFn, dst, dstOff, dstLen);
        return BabbleZstd.toStepResult(res);
    }

    public ZstdStepResult finishStep(byte[] dst, int dstOff, int dstLen) {
        Object res = BabbleZstd.invoke(finishStepFn, dst, dstOff, dstLen);
        return BabbleZstd.toStepResult(res);
    }

    public byte[] write(byte[] src) {
        return (byte[]) BabbleZstd.invoke(writeFn, src, 0, src.length);
    }

    public byte[] write(byte[] src, int offset, int len) {
        return (byte[]) BabbleZstd.invoke(writeFn, src, offset, len);
    }

    public byte[] flush() {
        return (byte[]) BabbleZstd.invoke(flushFn);
    }

    public byte[] finish() {
        return (byte[]) BabbleZstd.invoke(finishFn);
    }

    public void reset(ZstdDictionary dict, long contentSize) {
        BabbleZstd.invoke(resetFn, ZstdDictionary.unwrap(dict), contentSize);
    }

    public void reset() {
        reset(null, -1L);
    }

    public boolean hasPendingOutput() {
        return Boolean.TRUE.equals(BabbleZstd.invoke(hasPendingOutputFn));
    }

    public long bytesRead() {
        return ((Number) BabbleZstd.invoke(bytesReadFn)).longValue();
    }
}
