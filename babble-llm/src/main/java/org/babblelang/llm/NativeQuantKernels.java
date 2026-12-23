package org.babblelang.llm;

import java.io.IOException;
import java.io.InputStream;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import org.babblelang.runtime.jvm.SpinPool;
import org.babblelang.runtime.jvm.mmap.MappedRegion;
import org.babblelang.runtime.tensor.DType;
import org.babblelang.runtime.tensor.QuantizationKernels;
import org.babblelang.runtime.tensor.StorageFormat;
import org.babblelang.runtime.tensor.Tensor;

/**
 * Strictly {@code java.base}-only JDK 25 FFM bridge ({@link Linker.Option#critical(boolean)}) to
 * the optional multi-ISA {@code libbabble_vnni} shared library ({@code BIP075}).
 *
 * <p>Extracts the platform-matched binary from {@code META-INF/native/<os>-<arch>/} (or loads an
 * explicit override via {@code -Dbabble.llm.nativeLib=/path}) and binds stateless C11 leaf kernels
 * dispatched in parallel from {@link SpinPool}. Returns {@code null} from {@link #tryLoad()} on any
 * unsupported platform, missing compiler/artifact, or denied native access ({@code
 * --illegal-native-access=deny}), letting {@link LlmTensorBackend} fall back seamlessly to pure
 * Java.
 */
public final class NativeQuantKernels {
    static final int Q8_K_BYTES = 320;
    static final int Q8_0_BYTES = 40;
    private static final long PARALLEL_WORK_THRESHOLD = 131_072L;
    private static final int CRITICAL_ROW_CHUNK = 1024;
    private static final ThreadLocal<byte[]> QUANT_SCRATCH = new ThreadLocal<>();

    /** Splits [0, m) into 16-row-aligned slices so every worker stays on the 16x8 AVX-512 path. */
    private static int sliceStart(int wid, int active, int m) {
        if (m >= active * 16) {
            return ((wid * (m / 16)) / active) * 16;
        }
        return (wid * m) / active;
    }

    private static int sliceEnd(int wid, int active, int m) {
        if (wid == active - 1) {
            return m;
        }
        return sliceStart(wid + 1, active, m);
    }

    /**
     * Converts a native {@link MemorySegment} backed by an {@code Arena.ofShared()} session into a
     * zero-overhead {@code GlobalSession} address view for {@code Linker.Option.critical(true)}
     * calls, eliminating cross-thread {@code SharedSession.acquire0/release0} atomic contention.
     * Callers keep the owning {@link Tensor} alive via {@link
     * java.lang.ref.Reference#reachabilityFence}.
     */
    private static MemorySegment unguardedAddress(MemorySegment seg, long startByte) {
        MemorySegment slice = seg.asSlice(startByte);
        return slice.isNative() ? MemorySegment.ofAddress(slice.address()) : slice;
    }

    private final int activeIsa;
    private final String isaName;
    private final MethodHandle quantizeQ8K;
    private final MethodHandle quantizeQ80;
    private final MethodHandle matmulQ4K;
    private final MethodHandle matmulQ6K;
    private final MethodHandle matmulQ5K;
    private final MethodHandle matmulQ40;
    private final MethodHandle matmulQ80;
    private final MethodHandle matmulMxfp4;

    private NativeQuantKernels(
            int activeIsa,
            MethodHandle quantizeQ8K,
            MethodHandle quantizeQ80,
            MethodHandle matmulQ4K,
            MethodHandle matmulQ6K,
            MethodHandle matmulQ5K,
            MethodHandle matmulQ40,
            MethodHandle matmulQ80,
            MethodHandle matmulMxfp4) {
        this.activeIsa = activeIsa;
        this.isaName = formatIsaName(activeIsa);
        this.quantizeQ8K = quantizeQ8K;
        this.quantizeQ80 = quantizeQ80;
        this.matmulQ4K = matmulQ4K;
        this.matmulQ6K = matmulQ6K;
        this.matmulQ5K = matmulQ5K;
        this.matmulQ40 = matmulQ40;
        this.matmulQ80 = matmulQ80;
        this.matmulMxfp4 = matmulMxfp4;
    }

    /**
     * Attempts to load {@code libbabble_vnni}. Respects {@code -Dbabble.llm.native=auto|force|off}
     * (also {@code false}) and {@code -Dbabble.llm.nativeLib=<path>}. Never throws unless {@code
     * -Dbabble.llm.native=force} is explicitly requested.
     */
    public static NativeQuantKernels tryLoad() {
        String mode =
                System.getProperty("babble.llm.native", "auto").trim().toLowerCase(Locale.ROOT);
        if ("false".equals(mode) || "off".equals(mode) || "0".equals(mode)) {
            return null;
        }
        boolean force = "force".equals(mode) || "true".equals(mode) || "1".equals(mode);
        try {
            Path libPath = resolveLibraryPath();
            if (libPath == null) {
                if (force) {
                    throw new IllegalStateException(
                            "Native VNNI library not found for platform " + platformDir());
                }
                return null;
            }
            SymbolLookup lookup = SymbolLookup.libraryLookup(libPath, Arena.global());
            Linker linker = Linker.nativeLinker();
            Linker.Option critical = Linker.Option.critical(true);

            MethodHandle activeIsaHandle =
                    linker.downcallHandle(
                            lookup.findOrThrow("babble_vnni_active_isa"),
                            FunctionDescriptor.of(ValueLayout.JAVA_INT),
                            critical);
            FunctionDescriptor quantDesc =
                    FunctionDescriptor.ofVoid(
                            ValueLayout.ADDRESS,
                            ValueLayout.JAVA_INT,
                            ValueLayout.JAVA_INT,
                            ValueLayout.JAVA_INT,
                            ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS);
            FunctionDescriptor matmulDesc =
                    FunctionDescriptor.ofVoid(
                            ValueLayout.ADDRESS,
                            ValueLayout.JAVA_LONG,
                            ValueLayout.JAVA_INT,
                            ValueLayout.JAVA_INT,
                            ValueLayout.JAVA_INT,
                            ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS);

            MethodHandle q8k =
                    linker.downcallHandle(
                            lookup.findOrThrow("babble_quantize_q8_k"), quantDesc, critical);
            MethodHandle q80 =
                    linker.downcallHandle(
                            lookup.findOrThrow("babble_quantize_q8_0"), quantDesc, critical);
            MethodHandle mQ4K =
                    linker.downcallHandle(
                            lookup.findOrThrow("babble_matmul_q4k_q8k"), matmulDesc, critical);
            MethodHandle mQ6K =
                    linker.downcallHandle(
                            lookup.findOrThrow("babble_matmul_q6k_q8k"), matmulDesc, critical);
            MethodHandle mQ5K =
                    linker.downcallHandle(
                            lookup.findOrThrow("babble_matmul_q5k_q8k"), matmulDesc, critical);
            MethodHandle mQ40 =
                    linker.downcallHandle(
                            lookup.findOrThrow("babble_matmul_q40_q80"), matmulDesc, critical);
            MethodHandle mQ80 =
                    linker.downcallHandle(
                            lookup.findOrThrow("babble_matmul_q80_q80"), matmulDesc, critical);
            MethodHandle mMxfp4 =
                    linker.downcallHandle(
                            lookup.findOrThrow("babble_matmul_mxfp4_q80"), matmulDesc, critical);

            int isa = (int) activeIsaHandle.invokeExact();
            return new NativeQuantKernels(isa, q8k, q80, mQ4K, mQ6K, mQ5K, mQ40, mQ80, mMxfp4);
        } catch (Throwable t) {
            if (force) {
                throw new IllegalStateException("Failed to load native VNNI library", t);
            }
            return null;
        }
    }

    public int activeIsa() {
        return activeIsa;
    }

    public String isaName() {
        return isaName;
    }

    private static String formatIsaName(int isa) {
        return switch (isa) {
            case 3 -> "AVX-512 VNNI";
            case 2 -> "AVX-VNNI";
            case 1 -> "AVX2+FMA";
            case 12 -> "ARM64 i8mm";
            case 11 -> "ARM64 DotProd";
            case 10 -> "ARM64 NEON";
            default -> "C11 scalar";
        };
    }

    private static String platformDir() {
        String osRaw = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String os;
        if (osRaw.contains("linux")) {
            os = "linux";
        } else if (osRaw.contains("mac") || osRaw.contains("darwin")) {
            os = "macos";
        } else if (osRaw.contains("win")) {
            os = "windows";
        } else {
            return null;
        }
        String archRaw = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        String arch;
        if ("amd64".equals(archRaw) || "x86_64".equals(archRaw)) {
            arch = "x86_64";
        } else if ("aarch64".equals(archRaw) || "arm64".equals(archRaw)) {
            arch = "aarch64";
        } else {
            arch = archRaw;
        }
        return os + "-" + arch;
    }

    private static String libraryFileName(String plat) {
        if (plat.startsWith("macos-")) {
            return "libbabble_vnni.dylib";
        }
        if (plat.startsWith("windows-")) {
            return "babble_vnni.dll";
        }
        return "libbabble_vnni.so";
    }

    private static Path resolveLibraryPath() throws IOException {
        String explicit = System.getProperty("babble.llm.nativeLib");
        if (explicit != null && !explicit.isBlank()) {
            Path p = Path.of(explicit.trim());
            return Files.isRegularFile(p) ? p : null;
        }
        String plat = platformDir();
        if (plat == null) {
            return null;
        }
        String libName = libraryFileName(plat);
        String resource = "/META-INF/native/" + plat + "/" + libName;
        byte[] bytes;
        try (InputStream in = NativeQuantKernels.class.getResourceAsStream(resource)) {
            if (in == null) {
                return null;
            }
            bytes = in.readAllBytes();
        }
        String hash = shortSha256(bytes);
        Path cacheDir = Path.of(System.getProperty("java.io.tmpdir"), "babble-llm-native-" + hash);
        Path target = cacheDir.resolve(libName);
        if (!Files.isRegularFile(target)) {
            Files.createDirectories(cacheDir);
            Path tmp = Files.createTempFile(cacheDir, "babble_vnni_", ".tmp");
            try {
                Files.write(tmp, bytes);
                Files.move(
                        tmp,
                        target,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicFallback) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        }
        return target;
    }

    private static String shortSha256(byte[] data) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
            return HexFormat.of().formatHex(digest, 0, 8);
        } catch (NoSuchAlgorithmException e) {
            return Integer.toHexString(java.util.Arrays.hashCode(data));
        }
    }

    private static boolean isKQuant(StorageFormat fmt) {
        return fmt == StorageFormat.Q4_K || fmt == StorageFormat.Q6_K || fmt == StorageFormat.Q5_K;
    }

    private static boolean supportsFormat(StorageFormat fmt, long elemOff, int k) {
        return switch (fmt) {
            case Q4_K, Q6_K, Q5_K -> elemOff % 256L == 0L && k > 0 && k % 256 == 0;
            case Q4_0, Q8_0, MXFP4 -> elemOff % 32L == 0L && k > 0 && k % 32 == 0;
            default -> false;
        };
    }

    private MethodHandle matmulHandle(StorageFormat fmt) {
        return switch (fmt) {
            case Q4_K -> matmulQ4K;
            case Q6_K -> matmulQ6K;
            case Q5_K -> matmulQ5K;
            case Q4_0 -> matmulQ40;
            case Q8_0 -> matmulQ80;
            case MXFP4 -> matmulMxfp4;
            default -> throw new IllegalStateException("Unsupported native format: " + fmt);
        };
    }

    private byte[] quantizeActivations(float[] rhs, int k, int n, boolean kQuant) {
        int nb = kQuant ? (k / 256) : (k / 32);
        int blkBytes = kQuant ? Q8_K_BYTES : Q8_0_BYTES;
        int needed = n * nb * blkBytes;
        byte[] xQ = QUANT_SCRATCH.get();
        if (xQ == null || xQ.length < needed) {
            xQ = new byte[needed];
            QUANT_SCRATCH.set(xQ);
        }
        MemorySegment rhsSeg = MemorySegment.ofArray(rhs);
        MemorySegment xQSeg = MemorySegment.ofArray(xQ);
        MethodHandle qh = kQuant ? quantizeQ8K : quantizeQ80;
        if (n >= 4 && (long) k * n >= 32_768L) {
            int nt = Math.min(n, SpinPool.INSTANCE.prefillThreads());
            SpinPool.INSTANCE.run(
                    nt,
                    (wid, active) -> {
                        int c0 = (wid * n) / active;
                        int c1 = ((wid + 1) * n) / active;
                        if (c0 < c1) {
                            invokeQuantize(qh, rhsSeg, k, n, c0, c1, xQSeg);
                        }
                    });
        } else {
            invokeQuantize(qh, rhsSeg, k, n, 0, n, xQSeg);
        }
        return xQ;
    }

    private static void invokeQuantize(
            MethodHandle qh,
            MemorySegment rhsSeg,
            int k,
            int n,
            int c0,
            int c1,
            MemorySegment xQSeg) {
        try {
            qh.invokeExact(rhsSeg, k, n, c0, c1, xQSeg);
        } catch (Throwable t) {
            throw rethrowUnchecked(t);
        }
    }

    private static void invokeMatmulChunked(
            MethodHandle mh,
            MemorySegment wBase,
            long rowBytes,
            int r0,
            int r1,
            int k,
            int n,
            MemorySegment xQSeg,
            MemorySegment outSeg) {
        try {
            for (int r = r0; r < r1; r += CRITICAL_ROW_CHUNK) {
                int end = Math.min(r1, r + CRITICAL_ROW_CHUNK);
                mh.invokeExact(wBase, rowBytes, r, end, k, n, xQSeg, outSeg);
            }
        } catch (Throwable t) {
            throw rethrowUnchecked(t);
        }
    }

    private static RuntimeException rethrowUnchecked(Throwable t) {
        if (t instanceof RuntimeException re) {
            return re;
        }
        if (t instanceof Error err) {
            throw err;
        }
        return new IllegalStateException("Native VNNI invocation failed", t);
    }

    /**
     * Fused multi-output GEMV/GEMM ({@code [wq, wk, wv] @ x} or {@code [wGate, wUp] @ x}) for both
     * 1-D decode ({@code x: [K]}) and 2-D prefill ({@code x: [K, N]}) over a single {@link
     * SpinPool} barrier, quantizing {@code x} once to {@code Q8_K}/{@code Q8_0}.
     */
    Tensor[] tryMatmulMulti(Tensor[] weights, Tensor x, DType accumDType) {
        if (accumDType != null
                || weights == null
                || weights.length == 0
                || x.dtype() != DType.FLOAT
                || (x.rank() != 1 && x.rank() != 2)) {
            return null;
        }
        boolean is1D = (x.rank() == 1);
        int k = x.dim(0);
        int n = is1D ? 1 : x.dim(1);
        int nMat = weights.length;
        boolean firstKQuant = isKQuant(weights[0].storage().format());
        MemorySegment[] wBases = new MemorySegment[nMat];
        long[] rowBytesArr = new long[nMat];
        MethodHandle[] handles = new MethodHandle[nMat];
        int[] ms = new int[nMat];
        float[][] outs = new float[nMat][];
        MemorySegment[] outSegs = new MemorySegment[nMat];
        int totalRows = 0;

        for (int i = 0; i < nMat; i++) {
            Tensor w = weights[i];
            if (w.dtype() != DType.FLOAT || w.rank() != 2 || w.dim(1) != k) {
                return null;
            }
            long[] st = w.strides();
            StorageFormat fmt = w.storage().format();
            if (!fmt.isMmap()
                    || st[0] != (long) k
                    || st[1] != 1L
                    || isKQuant(fmt) != firstKQuant
                    || !supportsFormat(fmt, w.offset(), k)) {
                return null;
            }
            MemorySegment seg = QuantizationKernels.resolveSegment(w.storage().mapped());
            if (seg == null) {
                return null;
            }
            long startByte =
                    w.storage().mappedByteOffset()
                            + (w.offset() / fmt.blockElements()) * fmt.blockBytes();
            wBases[i] = unguardedAddress(seg, startByte);
            rowBytesArr[i] = fmt.byteSizeForElements(k);
            handles[i] = matmulHandle(fmt);
            ms[i] = w.dim(0);
            outs[i] = new float[ms[i] * n];
            outSegs[i] = MemorySegment.ofArray(outs[i]);
            totalRows += ms[i];
        }

        float[] xFloat = x.contiguous().storage().floatArray();
        byte[] xQ = quantizeActivations(xFloat, k, n, firstKQuant);
        MemorySegment xQSeg = MemorySegment.ofArray(xQ);
        final int totR = totalRows;

        if ((long) totR * (long) n * (long) k >= PARALLEL_WORK_THRESHOLD && totR >= 64) {
            int nt =
                    n == 1
                            ? SpinPool.INSTANCE.nativeDecodeThreads()
                            : SpinPool.INSTANCE.prefillThreads();
            SpinPool.INSTANCE.run(
                    nt,
                    (wid, active) -> {
                        for (int gi = 0; gi < nMat; gi++) {
                            int m = ms[gi];
                            int r0 = sliceStart(wid, active, m);
                            int r1 = sliceEnd(wid, active, m);
                            if (r0 < r1) {
                                invokeMatmulChunked(
                                        handles[gi],
                                        wBases[gi],
                                        rowBytesArr[gi],
                                        r0,
                                        r1,
                                        k,
                                        n,
                                        xQSeg,
                                        outSegs[gi]);
                            }
                        }
                    });
        } else {
            for (int gi = 0; gi < nMat; gi++) {
                invokeMatmulChunked(
                        handles[gi],
                        wBases[gi],
                        rowBytesArr[gi],
                        0,
                        ms[gi],
                        k,
                        n,
                        xQSeg,
                        outSegs[gi]);
            }
        }

        Tensor[] result = new Tensor[nMat];
        for (int i = 0; i < nMat; i++) {
            result[i] =
                    is1D
                            ? Tensor.fromUnique(DType.FLOAT, outs[i], ms[i])
                            : Tensor.fromUnique(DType.FLOAT, outs[i], ms[i], n);
        }
        java.lang.ref.Reference.reachabilityFence(weights);
        return result;
    }

    /**
     * Attempts native quantized matmul ({@code W @ X} or {@code X @ W^T}); returns {@code null} to
     * fall back.
     */
    Tensor tryMatmul(Tensor a, Tensor b, DType accumDType) {
        if (accumDType != null || a.dtype() != DType.FLOAT || b.dtype() != DType.FLOAT) {
            return null;
        }
        int ra = a.rank();
        int rb = b.rank();
        if (ra < 1 || rb < 1 || ra > 2 || rb > 2) {
            return null;
        }
        boolean squeezeM = (ra == 1);
        boolean squeezeN = (rb == 1);
        Tensor a2 = squeezeM ? a.unsqueeze(0) : a;
        Tensor b2 = squeezeN ? b.unsqueeze(1) : b;
        int m = a2.dim(0);
        int k = a2.dim(1);
        int n = b2.dim(1);
        if (b2.dim(0) != k) {
            return null;
        }

        long[] sA = a2.strides();
        if (a2.storage().format().isMmap() && sA[0] == (long) k && sA[1] == 1L) {
            return tryQuantizedLeft(a2, b2, m, k, n, squeezeM, squeezeN);
        }
        long[] sB = b2.strides();
        if (b2.storage().format().isMmap() && sB[0] == 1L && sB[1] == (long) k) {
            return tryQuantizedTransposed(a2, b2, m, k, n, squeezeM, squeezeN);
        }
        return null;
    }

    private Tensor tryQuantizedLeft(
            Tensor a2, Tensor b2, int m, int k, int n, boolean squeezeM, boolean squeezeN) {
        StorageFormat fmt = a2.storage().format();
        long aElemOff = a2.offset();
        if (!supportsFormat(fmt, aElemOff, k)) {
            return null;
        }
        MappedRegion region = a2.storage().mapped();
        MemorySegment seg = QuantizationKernels.resolveSegment(region);
        if (seg == null) {
            return null;
        }
        long startByte =
                a2.storage().mappedByteOffset()
                        + (aElemOff / fmt.blockElements()) * fmt.blockBytes();
        MemorySegment wBase = unguardedAddress(seg, startByte);
        long rowBytes = fmt.byteSizeForElements(k);
        MethodHandle mh = matmulHandle(fmt);

        float[] rhs = b2.contiguous().storage().floatArray();
        byte[] xQ = quantizeActivations(rhs, k, n, isKQuant(fmt));
        MemorySegment xQSeg = MemorySegment.ofArray(xQ);
        float[] out = new float[m * n];
        MemorySegment outSeg = MemorySegment.ofArray(out);

        long work = (long) m * (long) n * (long) k;
        if (work >= PARALLEL_WORK_THRESHOLD && m >= 64) {
            int nt =
                    n == 1
                            ? SpinPool.INSTANCE.nativeDecodeThreads()
                            : SpinPool.INSTANCE.prefillThreads();
            SpinPool.INSTANCE.run(
                    nt,
                    (wid, active) -> {
                        int r0 = sliceStart(wid, active, m);
                        int r1 = sliceEnd(wid, active, m);
                        if (r0 < r1) {
                            invokeMatmulChunked(mh, wBase, rowBytes, r0, r1, k, n, xQSeg, outSeg);
                        }
                    });
        } else {
            invokeMatmulChunked(mh, wBase, rowBytes, 0, m, k, n, xQSeg, outSeg);
        }

        java.lang.ref.Reference.reachabilityFence(a2);
        Tensor res = Tensor.fromUnique(DType.FLOAT, out, m, n);
        if (squeezeM) res = res.squeeze(0);
        if (squeezeN) res = res.squeeze(res.rank() - 1);
        return res;
    }

    private Tensor tryQuantizedTransposed(
            Tensor a2, Tensor b2, int m, int k, int n, boolean squeezeM, boolean squeezeN) {
        StorageFormat fmt = b2.storage().format();
        long bElemOff = b2.offset();
        if (!supportsFormat(fmt, bElemOff, k)) {
            return null;
        }
        MappedRegion region = b2.storage().mapped();
        MemorySegment seg = QuantizationKernels.resolveSegment(region);
        if (seg == null) {
            return null;
        }
        long startByte =
                b2.storage().mappedByteOffset()
                        + (bElemOff / fmt.blockElements()) * fmt.blockBytes();
        MemorySegment wBase = unguardedAddress(seg, startByte);
        long rowBytes = fmt.byteSizeForElements(k);
        MethodHandle mh = matmulHandle(fmt);

        // a2 is [m, k] row-major; transpose to [k, m] only when m > 1 so each column is one a-row
        float[] aFloat = a2.contiguous().storage().floatArray();
        float[] rhsColMajor;
        if (m == 1) {
            rhsColMajor = aFloat;
        } else {
            rhsColMajor = new float[k * m];
            for (int r = 0; r < m; r++) {
                int rOff = r * k;
                for (int j = 0; j < k; j++) {
                    rhsColMajor[j * m + r] = aFloat[rOff + j];
                }
            }
        }
        byte[] xQ = quantizeActivations(rhsColMajor, k, m, isKQuant(fmt));
        MemorySegment xQSeg = MemorySegment.ofArray(xQ);
        float[] outT = new float[n * m];
        MemorySegment outTSeg = MemorySegment.ofArray(outT);

        long work = (long) m * (long) n * (long) k;
        if (work >= PARALLEL_WORK_THRESHOLD && n >= 64) {
            int nt =
                    m == 1
                            ? SpinPool.INSTANCE.nativeDecodeThreads()
                            : SpinPool.INSTANCE.prefillThreads();
            SpinPool.INSTANCE.run(
                    nt,
                    (wid, active) -> {
                        int r0 = sliceStart(wid, active, n);
                        int r1 = sliceEnd(wid, active, n);
                        if (r0 < r1) {
                            invokeMatmulChunked(mh, wBase, rowBytes, r0, r1, k, m, xQSeg, outTSeg);
                        }
                    });
        } else {
            invokeMatmulChunked(mh, wBase, rowBytes, 0, n, k, m, xQSeg, outTSeg);
        }

        float[] out;
        if (m == 1) {
            out = outT;
        } else {
            out = new float[m * n];
            for (int c = 0; c < n; c++) {
                int cOff = c * m;
                for (int r = 0; r < m; r++) {
                    out[r * n + c] = outT[cOff + r];
                }
            }
        }

        java.lang.ref.Reference.reachabilityFence(b2);
        Tensor res = Tensor.fromUnique(DType.FLOAT, out, m, n);
        if (squeezeM) res = res.squeeze(0);
        if (squeezeN) res = res.squeeze(res.rank() - 1);
        return res;
    }
}
