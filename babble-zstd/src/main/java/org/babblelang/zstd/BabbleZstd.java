package org.babblelang.zstd;

import java.io.IOException;
import java.io.StringWriter;
import java.util.List;
import org.babblelang.runtime.jvm.BabbleEnumConstant;
import org.babblelang.runtime.jvm.Callable;
import org.babblelang.runtime.jvm.Launcher;
import org.babblelang.runtime.jvm.Members;
import org.babblelang.runtime.jvm.Module;
import org.babblelang.runtime.jvm.ScriptRuntime;
import org.babblelang.runtime.jvm.ThrownException;

/**
 * {@code babble-runtime}-only Java API facade for the pure-Babble RFC 8878 Zstandard codec ({@code
 * zstd/zstd.ba}, {@code BIP060-D9}).
 *
 * <p>Loads the pre-compiled {@code zstd/zstd.ba} module once via {@link Launcher#open} with zero
 * dependency on {@code babble-core} or any native library.
 */
public final class BabbleZstd {
    public static final int MIN_LEVEL = 1;
    public static final int DEFAULT_LEVEL = 3;
    public static final int MAX_LEVEL = 19;
    public static final int MAX_BLOCK_SIZE = 131072;
    public static final int DEFAULT_MAX_WINDOW_SIZE = 134217728;
    public static final int DEFAULT_MAX_OUTPUT_SIZE = 268435456;

    private static final String[] NO_NAMES = null;
    private static final ScriptRuntime RUNTIME = new ScriptRuntime(null, null, null);

    private static final class Holder {
        static final Module MODULE = loadModule();
        static final Callable COMPRESS = fn("compress");
        static final Callable COMPRESS_SLICE = fn("compressSlice");
        static final Callable DECOMPRESS = fn("decompress");
        static final Callable DECOMPRESS_SLICE = fn("decompressSlice");
        static final Callable COMPRESS_BOUND = fn("compressBound");
        static final Callable WRITE_SKIPPABLE = fn("writeSkippableFrame");
        static final Callable INSPECT_FRAME = fn("inspectFrame");
        static final Callable STRATEGY_FOR_LEVEL = fn("strategyForLevel");
        static final Callable DICTIONARY = fn("dictionary");
        static final Callable RAW_DICTIONARY = fn("rawDictionary");
        static final Callable DECODER = fn("decoder");
        static final Callable ENCODER = fn("encoder");

        private static Module loadModule() {
            try {
                Launcher launcher =
                        Launcher.open(
                                BabbleZstd.class.getClassLoader(), new StringWriter(), List.of());
                return launcher.loadModule("zstd/zstd.ba");
            } catch (IOException e) {
                throw new IllegalStateException(
                        "Failed to load pre-compiled zstd/zstd.ba via Launcher.open", e);
            }
        }

        private static Callable fn(String name) {
            return (Callable) Members.select(MODULE, name, "zstd");
        }
    }

    private BabbleZstd() {}

    public static int compressBound(int srcSize) {
        return ((Number) invoke(Holder.COMPRESS_BOUND, srcSize)).intValue();
    }

    public static String strategyForLevel(int level) {
        return enumName(invoke(Holder.STRATEGY_FOR_LEVEL, level));
    }

    public static byte[] writeSkippableFrame(byte[] payload) {
        return writeSkippableFrame(payload, 0);
    }

    public static byte[] writeSkippableFrame(byte[] payload, int variant) {
        return (byte[]) invoke(Holder.WRITE_SKIPPABLE, payload, variant);
    }

    public static ZstdFrameInfo inspectFrame(byte[] data) {
        return inspectFrame(data, 0, data.length);
    }

    public static ZstdFrameInfo inspectFrame(byte[] data, int offset, int len) {
        Object info = invoke(Holder.INSPECT_FRAME, data, offset, len);
        String kind = enumName(Members.select(info, "kind", "FrameInfo"));
        long skipSize = ((Number) Members.select(info, "skippableSize", "FrameInfo")).longValue();
        long winSize = ((Number) Members.select(info, "windowSize", "FrameInfo")).longValue();
        Object rawCs = Members.select(info, "contentSize", "FrameInfo");
        Long cs = rawCs instanceof Number n ? n.longValue() : null;
        boolean hasChecksum = Boolean.TRUE.equals(Members.select(info, "hasChecksum", "FrameInfo"));
        int dictId = ((Number) Members.select(info, "dictId", "FrameInfo")).intValue();
        int headerSize = ((Number) Members.select(info, "headerSize", "FrameInfo")).intValue();
        return new ZstdFrameInfo(kind, skipSize, winSize, cs, hasChecksum, dictId, headerSize);
    }

    public static ZstdDictionary dictionary(byte[] data) {
        return new ZstdDictionary(invoke(Holder.DICTIONARY, data));
    }

    public static ZstdDictionary rawDictionary(byte[] data) {
        return new ZstdDictionary(invoke(Holder.RAW_DICTIONARY, data));
    }

    public static byte[] compress(byte[] data) {
        return compress(data, DEFAULT_LEVEL, false, null);
    }

    public static byte[] compress(byte[] data, int level) {
        return compress(data, level, false, null);
    }

    public static byte[] compress(byte[] data, int level, boolean checksum, ZstdDictionary dict) {
        return (byte[]) invoke(Holder.COMPRESS, data, level, checksum, ZstdDictionary.unwrap(dict));
    }

    public static byte[] compressSlice(
            byte[] data, int offset, int len, int level, boolean checksum, ZstdDictionary dict) {
        return (byte[])
                invoke(
                        Holder.COMPRESS_SLICE,
                        data,
                        offset,
                        len,
                        level,
                        checksum,
                        ZstdDictionary.unwrap(dict));
    }

    public static byte[] decompress(byte[] data) {
        return decompress(data, null, DEFAULT_MAX_OUTPUT_SIZE, DEFAULT_MAX_WINDOW_SIZE);
    }

    public static byte[] decompress(byte[] data, ZstdDictionary dict) {
        return decompress(data, dict, DEFAULT_MAX_OUTPUT_SIZE, DEFAULT_MAX_WINDOW_SIZE);
    }

    public static byte[] decompress(
            byte[] data, ZstdDictionary dict, int maxOutputSize, int maxWindowSize) {
        return (byte[])
                invoke(
                        Holder.DECOMPRESS,
                        data,
                        ZstdDictionary.unwrap(dict),
                        maxOutputSize,
                        maxWindowSize);
    }

    public static byte[] decompressSlice(
            byte[] data,
            int offset,
            int len,
            ZstdDictionary dict,
            int maxOutputSize,
            int maxWindowSize) {
        return (byte[])
                invoke(
                        Holder.DECOMPRESS_SLICE,
                        data,
                        offset,
                        len,
                        ZstdDictionary.unwrap(dict),
                        maxOutputSize,
                        maxWindowSize);
    }

    public static ZstdDecoder newDecoder() {
        return newDecoder(null, -1L, DEFAULT_MAX_WINDOW_SIZE);
    }

    public static ZstdDecoder newDecoder(
            ZstdDictionary dict, long maxOutputSize, int maxWindowSize) {
        Object dec =
                invoke(Holder.DECODER, ZstdDictionary.unwrap(dict), maxOutputSize, maxWindowSize);
        return new ZstdDecoder(dec);
    }

    public static ZstdEncoder newEncoder() {
        return newEncoder(DEFAULT_LEVEL, false, null, -1L);
    }

    public static ZstdEncoder newEncoder(
            int level, boolean checksum, ZstdDictionary dict, long contentSize) {
        Object enc =
                invoke(Holder.ENCODER, level, checksum, ZstdDictionary.unwrap(dict), contentSize);
        return new ZstdEncoder(enc);
    }

    static Object invoke(Callable fn, Object... args) {
        try {
            return fn.call(RUNTIME, args, NO_NAMES, null);
        } catch (ThrownException te) {
            throw toZstdException(te);
        }
    }

    static Object invokeMethod(Object receiver, String method, Object... args) {
        Callable fn = (Callable) Members.select(receiver, method, "zstd");
        return invoke(fn, args);
    }

    static ZstdStepResult toStepResult(Object res) {
        int consumed = ((Number) Members.select(res, "consumed", "StepResult")).intValue();
        int produced = ((Number) Members.select(res, "produced", "StepResult")).intValue();
        boolean done = Boolean.TRUE.equals(Members.select(res, "done", "StepResult"));
        return new ZstdStepResult(consumed, produced, done);
    }

    private static ZstdException toZstdException(ThrownException te) {
        Object val = te.value();
        if (val != null && Members.hasMember(val, "kind") && Members.hasMember(val, "message")) {
            String kind = enumName(Members.select(val, "kind", "ZstdError"));
            Object rawMsg = Members.select(val, "message", "ZstdError");
            String msg = rawMsg != null ? String.valueOf(rawMsg) : te.getMessage();
            int off =
                    Members.hasMember(val, "offset")
                            ? ((Number) Members.select(val, "offset", "ZstdError")).intValue()
                            : -1;
            return new ZstdException(kind, msg, off, te);
        }
        return new ZstdException("CORRUPTION", te.getMessage(), -1, te);
    }

    private static String enumName(Object value) {
        if (value instanceof Enum<?> e) {
            return e.name();
        }
        if (value instanceof BabbleEnumConstant bec) {
            return bec.name();
        }
        return String.valueOf(value);
    }
}
