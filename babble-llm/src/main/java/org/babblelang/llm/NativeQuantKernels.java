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
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.babblelang.runtime.jvm.SpinPool;
import org.babblelang.runtime.jvm.mmap.MappedRegion;
import org.babblelang.runtime.tensor.CpuIndexedMatmulKernels;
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
    private static final ThreadLocal<byte[]> PACKED_QUANT_SCRATCH = new ThreadLocal<>();
    private static final ThreadLocal<float[]> COL_MAJOR_SCRATCH = new ThreadLocal<>();
    private static final ThreadLocal<float[]> PACKED_FLOAT_SCRATCH = new ThreadLocal<>();

    private static final long HUGEPAGE_MIN_BYTES = 256L * 1024L * 1024L;
    private static final Set<Long> ADVISED_SEGMENTS = ConcurrentHashMap.newKeySet();

    /**
     * Optimal prefill thread count for native AVX-512/VNNI kernels: matches physical core count
     * ({@link SpinPool#nativeDecodeThreads()}) to avoid SMT L1d/port contention unless explicitly
     * overridden via {@code -Dbabble.vector.prefillThreads} or {@code -Dbabble.vector.threads}.
     */
    private static int nativePrefillThreads() {
        String pre = System.getProperty("babble.vector.prefillThreads");
        String all = System.getProperty("babble.vector.threads");
        if ((pre != null && !pre.isBlank()) || (all != null && !all.isBlank())) {
            return SpinPool.INSTANCE.prefillThreads();
        }
        return SpinPool.INSTANCE.nativeDecodeThreads();
    }

    /** Guided 16-row-aligned tile chunking: larger tiles early, 16-row tiles in the tail. */
    private static long claimGuidedRange(AtomicInteger nextRow, int m, int maxTile, int active) {
        for (; ; ) {
            int cur = nextRow.get();
            if (cur >= m) {
                return -1L;
            }
            int rem = m - cur;
            int step =
                    rem <= (m >>> 2)
                            ? 16
                            : Math.min(
                                    maxTile,
                                    Math.max(16, ((rem / Math.max(1, active * 2)) / 16) * 16));
            int end = Math.min(m, cur + step);
            if (nextRow.compareAndSet(cur, end)) {
                return (((long) cur) << 32) | (end & 0xFFFFFFFFL);
            }
        }
    }

    /** Dynamic 16-row-aligned tile size balancing asymmetric cores (X3D/P+E) and page faults. */
    private static int dynamicRowTile(int m, int n, int activeThreads) {
        int base = (n <= 4) ? 64 : 32;
        int maxBalanced = Math.max(16, ((m / Math.max(1, activeThreads * 3)) / 16) * 16);
        int tile = Math.min(base, maxBalanced);
        return Math.max(16, tile);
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
    private final MethodHandle madviseHugepage;
    private final MethodHandle quantizeQ8K;
    private final MethodHandle quantizeQ80;
    private final MethodHandle matmulQ4K;
    private final MethodHandle matmulQ6K;
    private final MethodHandle matmulQ5K;
    private final MethodHandle matmulQ40;
    private final MethodHandle matmulQ80;
    private final MethodHandle matmulMxfp4;
    private final MethodHandle matmulF32;
    private final MethodHandle matmulBf16;

    private NativeQuantKernels(
            int activeIsa,
            MethodHandle madviseHugepage,
            MethodHandle quantizeQ8K,
            MethodHandle quantizeQ80,
            MethodHandle matmulQ4K,
            MethodHandle matmulQ6K,
            MethodHandle matmulQ5K,
            MethodHandle matmulQ40,
            MethodHandle matmulQ80,
            MethodHandle matmulMxfp4,
            MethodHandle matmulF32,
            MethodHandle matmulBf16) {
        this.activeIsa = activeIsa;
        this.isaName = formatIsaName(activeIsa);
        this.madviseHugepage = madviseHugepage;
        this.quantizeQ8K = quantizeQ8K;
        this.quantizeQ80 = quantizeQ80;
        this.matmulQ4K = matmulQ4K;
        this.matmulQ6K = matmulQ6K;
        this.matmulQ5K = matmulQ5K;
        this.matmulQ40 = matmulQ40;
        this.matmulQ80 = matmulQ80;
        this.matmulMxfp4 = matmulMxfp4;
        this.matmulF32 = matmulF32;
        this.matmulBf16 = matmulBf16;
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
            MethodHandle madviseHandle =
                    lookup.find("babble_madvise_hugepage")
                            .map(sym ->
                                    linker.downcallHandle(
                                            sym,
                                            FunctionDescriptor.ofVoid(
                                                    ValueLayout.ADDRESS, ValueLayout.JAVA_LONG)))
                            .orElse(null);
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
            MethodHandle mF32 =
                    linker.downcallHandle(
                            lookup.findOrThrow("babble_matmul_f32"), matmulDesc, critical);
            MethodHandle mBf16 =
                    linker.downcallHandle(
                            lookup.findOrThrow("babble_matmul_bf16"), matmulDesc, critical);

            int isa = (int) activeIsaHandle.invokeExact();
            return new NativeQuantKernels(
                    isa,
                    madviseHandle,
                    q8k,
                    q80,
                    mQ4K,
                    mQ6K,
                    mQ5K,
                    mQ40,
                    mQ80,
                    mMxfp4,
                    mF32,
                    mBf16);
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

    private static int actKind(StorageFormat fmt) {
        return switch (fmt) {
            case Q4_K, Q6_K, Q5_K -> 2; // Q8_K quantized
            case Q4_0, Q8_0, MXFP4 -> 1; // Q8_0 quantized
            case MMAP_F32, MMAP_BF16 -> 0; // col-major FP32
            default -> -1;
        };
    }

    private static boolean supportsFormat(StorageFormat fmt, long elemOff, int k) {
        return switch (fmt) {
            case Q4_K, Q6_K, Q5_K -> elemOff % 256L == 0L && k > 0 && k % 256 == 0;
            case Q4_0, Q8_0, MXFP4 -> elemOff % 32L == 0L && k > 0 && k % 32 == 0;
            case MMAP_F32, MMAP_BF16 -> k > 0 && k % 16 == 0;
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
            case MMAP_F32 -> matmulF32;
            case MMAP_BF16 -> matmulBf16;
            default -> throw new IllegalStateException("Unsupported native format: " + fmt);
        };
    }

    private void maybeAdviseHugepage(MemorySegment seg) {
        if (madviseHugepage == null || !seg.isNative()) {
            return;
        }
        long size = seg.byteSize();
        if (size < HUGEPAGE_MIN_BYTES) {
            return;
        }
        long addr = seg.address();
        if (ADVISED_SEGMENTS.add(addr)) {
            try {
                madviseHugepage.invokeExact(MemorySegment.ofAddress(addr), size);
            } catch (Throwable ignored) {
                // Best-effort OS hint; ignore on unsupported kernels/containers.
            }
        }
    }

    private MemorySegment prepareRhsSegment(float[] rhs, int k, int n, int aKind) {
        if (aKind == 0) {
            if (n == 1) {
                return MemorySegment.ofArray(rhs);
            }
            int needed = k * n;
            float[] colMajor = COL_MAJOR_SCRATCH.get();
            if (colMajor == null || colMajor.length < needed) {
                colMajor = new float[needed];
                COL_MAJOR_SCRATCH.set(colMajor);
            }
            for (int r = 0; r < k; r++) {
                int rOff = r * n;
                for (int c = 0; c < n; c++) {
                    colMajor[c * k + r] = rhs[rOff + c];
                }
            }
            return MemorySegment.ofArray(colMajor);
        }
        return MemorySegment.ofArray(quantizeActivations(rhs, k, n, aKind == 2));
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
            int nt = Math.min(n, nativePrefillThreads());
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
        return tryMatmulMulti(weights, x, null, accumDType);
    }

    private static int classifyFloatBias(Tensor bias, int m, int n, boolean is1D) {
        if (bias == null) {
            return 0;
        }
        if (bias.dtype() != DType.FLOAT
                || bias.offset() != 0L
                || !bias.storage().isMutableDenseArray()) {
            return -1;
        }
        int[] bSh = bias.shape();
        long[] bSt = bias.strides();
        if (is1D) {
            return (bSh.length == 1 && bSh[0] == m && bias.isContiguous()) ? 1 : -1;
        }
        if (bSh.length == 2 && bSh[0] == m && bSh[1] == 1 && bias.isContiguous()) {
            return 1;
        }
        if (bSh.length == 2 && bSh[0] == m && bSh[1] == n && bSt[0] == 1L && bSt[1] == 0L) {
            return 1;
        }
        if (bSh.length == 1 && bSh[0] == n && bias.isContiguous()) {
            return 2;
        }
        if (bSh.length == 2 && bSh[0] == 1 && bSh[1] == n && bias.isContiguous()) {
            return 2;
        }
        if (bSh.length == 2 && bSh[0] == m && bSh[1] == n && bSt[0] == 0L && bSt[1] == 1L) {
            return 2;
        }
        if (bSh.length == 2 && bSh[0] == m && bSh[1] == n && bias.isContiguous()) {
            return 3;
        }
        return -1;
    }

    private static void applyFloatBiasRows(
            float[] out, int r0, int r1, int n, float[] biasArr, int biasKind) {
        if (biasKind == 1) {
            if (n == 1) {
                for (int r = r0; r < r1; r++) {
                    out[r] += biasArr[r];
                }
            } else {
                for (int r = r0; r < r1; r++) {
                    float bv = biasArr[r];
                    int base = r * n;
                    for (int c = 0; c < n; c++) {
                        out[base + c] += bv;
                    }
                }
            }
        } else if (biasKind == 2) {
            for (int r = r0; r < r1; r++) {
                int base = r * n;
                for (int c = 0; c < n; c++) {
                    out[base + c] += biasArr[c];
                }
            }
        } else if (biasKind == 3) {
            int lo = r0 * n;
            int hi = r1 * n;
            for (int i = lo; i < hi; i++) {
                out[i] += biasArr[i];
            }
        }
    }

    Tensor[] tryMatmulMulti(Tensor[] weights, Tensor x, Tensor[] biases, DType accumDType) {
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
        int firstActKind = actKind(weights[0].storage().format());
        if (firstActKind < 0) {
            return null;
        }
        MemorySegment[] wBases = new MemorySegment[nMat];
        long[] rowBytesArr = new long[nMat];
        MethodHandle[] handles = new MethodHandle[nMat];
        int[] ms = new int[nMat];
        float[][] outs = new float[nMat][];
        MemorySegment[] outSegs = new MemorySegment[nMat];
        int[] biasKinds = new int[nMat];
        float[][] biasArrs = new float[nMat][];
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
                    || actKind(fmt) != firstActKind
                    || !supportsFormat(fmt, w.offset(), k)) {
                return null;
            }
            MemorySegment seg = QuantizationKernels.resolveSegment(w.storage().mapped());
            if (seg == null) {
                return null;
            }
            maybeAdviseHugepage(seg);
            long startByte =
                    w.storage().mappedByteOffset()
                            + (w.offset() / fmt.blockElements()) * fmt.blockBytes();
            wBases[i] = unguardedAddress(seg, startByte);
            rowBytesArr[i] = fmt.byteSizeForElements(k);
            handles[i] = matmulHandle(fmt);
            ms[i] = w.dim(0);
            outs[i] = new float[ms[i] * n];
            outSegs[i] = MemorySegment.ofArray(outs[i]);
            if (biases != null && biases[i] != null) {
                int bk = classifyFloatBias(biases[i], ms[i], n, is1D);
                biasKinds[i] = bk;
                if (bk > 0) {
                    biasArrs[i] = biases[i].storage().floatArray();
                }
            }
            totalRows += ms[i];
        }

        float[] xFloat = x.contiguous().storage().floatArray();
        MemorySegment xQSeg = prepareRhsSegment(xFloat, k, n, firstActKind);
        final int totR = totalRows;

        long work = (long) totR * (long) n * (long) k;
        if (work >= PARALLEL_WORK_THRESHOLD && totR >= 64) {
            int maxNt = n == 1 ? SpinPool.INSTANCE.nativeDecodeThreads() : nativePrefillThreads();
            if (n == 1 && work < 6_000_000L && maxNt > 8) {
                maxNt = Math.max(8, maxNt / 2);
            }
            int nt = Math.min(maxNt, Math.max(1, (totR + 15) / 16));
            if (n == 1) {
                // Static contiguous per-matrix row split for decode: zero atomic contention and
                // sequential hardware-prefetcher-friendly streaming per physical core.
                SpinPool.INSTANCE.run(
                        nt,
                        (wid, active) -> {
                            for (int gi = 0; gi < nMat; gi++) {
                                int m = ms[gi];
                                int r0 = (wid * m) / active;
                                int r1 = ((wid + 1) * m) / active;
                                if (r0 < r1) {
                                    invokeMatmulChunked(
                                            handles[gi],
                                            wBases[gi],
                                            rowBytesArr[gi],
                                            r0,
                                            r1,
                                            k,
                                            1,
                                            xQSeg,
                                            outSegs[gi]);
                                    if (biasKinds[gi] > 0) {
                                        applyFloatBiasRows(
                                                outs[gi], r0, r1, 1, biasArrs[gi], biasKinds[gi]);
                                    }
                                }
                            }
                        });
            } else {
                final int tile = (totR <= 2048) ? 16 : dynamicRowTile(totR, n, nt);
                int[] offsets = new int[nMat + 1];
                int totalTiles = 0;
                for (int gi = 0; gi < nMat; gi++) {
                    offsets[gi] = totalTiles;
                    totalTiles += (ms[gi] + tile - 1) / tile;
                }
                offsets[nMat] = totalTiles;
                final int nTiles = totalTiles;
                AtomicInteger nextTile = new AtomicInteger(0);
                SpinPool.INSTANCE.run(
                        nt,
                        (wid, active) -> {
                            for (; ; ) {
                                int t = nextTile.getAndIncrement();
                                if (t >= nTiles) {
                                    break;
                                }
                                int gi = 0;
                                while (gi + 1 < nMat && t >= offsets[gi + 1]) {
                                    gi++;
                                }
                                int r0 = (t - offsets[gi]) * tile;
                                int r1 = Math.min(ms[gi], r0 + tile);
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
                                if (biasKinds[gi] > 0) {
                                    applyFloatBiasRows(
                                            outs[gi], r0, r1, n, biasArrs[gi], biasKinds[gi]);
                                }
                            }
                        });
            }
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
                if (biasKinds[gi] > 0) {
                    applyFloatBiasRows(outs[gi], 0, ms[gi], n, biasArrs[gi], biasKinds[gi]);
                }
            }
        }

        Tensor[] result = new Tensor[nMat];
        for (int i = 0; i < nMat; i++) {
            Tensor res =
                    is1D
                            ? Tensor.fromUnique(DType.FLOAT, outs[i], ms[i])
                            : Tensor.fromUnique(DType.FLOAT, outs[i], ms[i], n);
            if (biasKinds[i] < 0) {
                res =
                        org.babblelang.runtime.tensor.TensorBackend.current()
                                .elementwiseBinary(
                                        org.babblelang.runtime.tensor.TensorBackend.BinaryOp.ADD,
                                        res,
                                        biases[i],
                                        true);
            }
            result[i] = res;
        }
        java.lang.ref.Reference.reachabilityFence(weights);
        return result;
    }

    /**
     * Single-barrier native FFM implementation of {@code W.matmulIndexed(ids, x)} ({@code
     * BIP090-I3}): validates shapes and expert ID bounds up front, quantizes unique input columns
     * once ({@code 1} for 1-D broadcast decode, {@code B} for 2-D broadcast prefill), buckets slots
     * by expert in flat {@code int[]} arrays, packs contiguous per-expert activation slices, and
     * dispatches all active experts across ONE {@link SpinPool} barrier with dynamic work-stealing.
     */
    Tensor tryMatmulIndexed(Tensor w, Tensor ids, Tensor x, DType accumDType) {
        if (accumDType != null
                || w.dtype() != DType.FLOAT
                || x.dtype() != DType.FLOAT
                || w.rank() != 3
                || (ids.rank() != 1 && ids.rank() != 2)) {
            return null;
        }
        StorageFormat fmt = w.storage().format();
        int aKind = actKind(fmt);
        if (!fmt.isMmap() || aKind < 0) {
            return null;
        }
        int m = w.dim(1);
        int k = w.dim(2);
        long[] st = w.strides();
        if (st[0] != (long) m * (long) k
                || st[1] != (long) k
                || st[2] != 1L
                || !supportsFormat(fmt, w.offset(), k)) {
            return null;
        }
        MemorySegment seg = QuantizationKernels.resolveSegment(w.storage().mapped());
        if (seg == null) {
            return null;
        }
        maybeAdviseHugepage(seg);

        CpuIndexedMatmulKernels.Plan plan = CpuIndexedMatmulKernels.validateAndExtract(w, ids, x);
        int e = plan.e();
        int totalSlots = plan.totalSlots();
        if (m == 0 || k == 0 || totalSlots == 0) {
            return Tensor.zeros(DType.FLOAT, plan.outShape());
        }

        int uniqueCols = plan.xBroadcast() ? (plan.is1DIds() ? 1 : plan.dim1()) : totalSlots;
        float[] xFlat = x.contiguous().storage().floatArray();

        // 1. Flat int[] expert bucketing (zero boxing; fast O(P^2) path for small distinct decode)
        int[] eids = plan.expertIds();
        boolean fastDistinct = (totalSlots <= 16 && uniqueCols == 1);
        if (fastDistinct) {
            for (int i = 0; i < totalSlots && fastDistinct; i++) {
                int ei = eids[i];
                for (int j = i + 1; j < totalSlots; j++) {
                    if (eids[j] == ei) {
                        fastDistinct = false;
                        break;
                    }
                }
            }
        }
        int nActive;
        int[] activeExperts;
        int[] activeCounts;
        int[] activeStarts;
        int[] bucketSlots;
        if (fastDistinct) {
            nActive = totalSlots;
            activeExperts = eids;
            activeCounts = new int[nActive];
            activeStarts = new int[nActive];
            bucketSlots = new int[nActive];
            for (int i = 0; i < nActive; i++) {
                activeCounts[i] = 1;
                activeStarts[i] = i;
                bucketSlots[i] = i;
            }
        } else {
            int[] counts = new int[e];
            int act = 0;
            int maxCnt = 0;
            for (int s = 0; s < totalSlots; s++) {
                int eid = eids[s];
                int nc = ++counts[eid];
                if (nc == 1) {
                    act++;
                }
                if (nc > maxCnt) {
                    maxCnt = nc;
                }
            }
            nActive = act;
            activeExperts = new int[nActive];
            activeCounts = new int[nActive];
            activeStarts = new int[nActive];
            int[] expToActive = new int[e];
            java.util.Arrays.fill(expToActive, -1);
            // Order active experts descending by token count (LPT scheduling) to eliminate tail
            // stragglers when sparse MoE prefill dispatches ~450 experts with unequal batch sizes.
            if (maxCnt > 1 && nActive > 16) {
                int[] freq = new int[maxCnt + 1];
                for (int eid = 0; eid < e; eid++) {
                    int c = counts[eid];
                    if (c > 0) {
                        freq[c]++;
                    }
                }
                int[] posByCnt = new int[maxCnt + 1];
                int cur = 0;
                for (int c = maxCnt; c >= 1; c--) {
                    posByCnt[c] = cur;
                    cur += freq[c];
                }
                for (int eid = 0; eid < e; eid++) {
                    int c = counts[eid];
                    if (c > 0) {
                        int ai = posByCnt[c]++;
                        expToActive[eid] = ai;
                        activeExperts[ai] = eid;
                        activeCounts[ai] = c;
                    }
                }
                int slotCursor = 0;
                for (int ai = 0; ai < nActive; ai++) {
                    activeStarts[ai] = slotCursor;
                    slotCursor += activeCounts[ai];
                }
            } else {
                int aiCursor = 0;
                int slotCursor = 0;
                for (int eid = 0; eid < e; eid++) {
                    int c = counts[eid];
                    if (c > 0) {
                        expToActive[eid] = aiCursor;
                        activeExperts[aiCursor] = eid;
                        activeCounts[aiCursor] = c;
                        activeStarts[aiCursor] = slotCursor;
                        slotCursor += c;
                        aiCursor++;
                    }
                }
            }
            int[] bucketFill = activeStarts.clone();
            bucketSlots = new int[totalSlots];
            for (int s = 0; s < totalSlots; s++) {
                int ai = expToActive[eids[s]];
                bucketSlots[bucketFill[ai]++] = s;
            }
        }

        // 2. Quantize unique input columns ONCE and pack contiguous per-expert slices
        boolean xBroad = plan.xBroadcast();
        boolean is1D = plan.is1DIds();
        int dim1 = plan.dim1();
        boolean zeroCopyDecode = (uniqueCols == 1 && nActive == totalSlots);

        MemorySegment[] expXSegs = new MemorySegment[nActive];
        if (aKind == 0) {
            MemorySegment baseColSeg = prepareRhsSegment(xFlat, k, uniqueCols, 0);
            if (zeroCopyDecode) {
                java.util.Arrays.fill(expXSegs, baseColSeg);
            } else {
                float[] colMajor = uniqueCols == 1 ? xFlat : COL_MAJOR_SCRATCH.get();
                int needed = totalSlots * k;
                float[] packed = PACKED_FLOAT_SCRATCH.get();
                if (packed == null || packed.length < needed) {
                    packed = new float[needed];
                    PACKED_FLOAT_SCRATCH.set(packed);
                }
                MemorySegment packedSeg = MemorySegment.ofArray(packed);
                for (int ai = 0; ai < nActive; ai++) {
                    int start = activeStarts[ai];
                    int cnt = activeCounts[ai];
                    for (int c = 0; c < cnt; c++) {
                        int s = bucketSlots[start + c];
                        int xCol = xBroad ? (is1D ? 0 : (s % dim1)) : s;
                        System.arraycopy(colMajor, xCol * k, packed, (start + c) * k, k);
                    }
                    expXSegs[ai] = packedSeg.asSlice((long) start * (long) k * 4L);
                }
            }
        } else {
            boolean kQuant = (aKind == 2);
            byte[] xQ = quantizeActivations(xFlat, k, uniqueCols, kQuant);
            MemorySegment xQSeg = MemorySegment.ofArray(xQ);
            if (zeroCopyDecode) {
                java.util.Arrays.fill(expXSegs, xQSeg);
            } else {
                int nb = kQuant ? (k / 256) : (k / 32);
                int colBytes = nb * (kQuant ? Q8_K_BYTES : Q8_0_BYTES);
                int needed = totalSlots * colBytes;
                byte[] packed = PACKED_QUANT_SCRATCH.get();
                if (packed == null || packed.length < needed) {
                    packed = new byte[needed];
                    PACKED_QUANT_SCRATCH.set(packed);
                }
                MemorySegment packedSeg = MemorySegment.ofArray(packed);
                for (int ai = 0; ai < nActive; ai++) {
                    int start = activeStarts[ai];
                    int cnt = activeCounts[ai];
                    int expOff = start * colBytes;
                    if (kQuant) {
                        // babble_q8_k layout is block-major: dst[b * n + col]
                        for (int b = 0; b < nb; b++) {
                            int srcBlkBase = b * uniqueCols;
                            int dstBlkBase = expOff + b * cnt * Q8_K_BYTES;
                            for (int c = 0; c < cnt; c++) {
                                int s = bucketSlots[start + c];
                                int xCol = xBroad ? (is1D ? 0 : (s % dim1)) : s;
                                System.arraycopy(
                                        xQ,
                                        (srcBlkBase + xCol) * Q8_K_BYTES,
                                        packed,
                                        dstBlkBase + c * Q8_K_BYTES,
                                        Q8_K_BYTES);
                            }
                        }
                    } else {
                        // babble_q8_0_act layout is column-major: dst[col * nb + b]
                        for (int c = 0; c < cnt; c++) {
                            int s = bucketSlots[start + c];
                            int xCol = xBroad ? (is1D ? 0 : (s % dim1)) : s;
                            System.arraycopy(
                                    xQ, xCol * colBytes, packed, (start + c) * colBytes, colBytes);
                        }
                    }
                    expXSegs[ai] = packedSeg.asSlice((long) expOff);
                }
            }
        }

        // 3. Prepare per-expert base pointers and disjoint output buffers (zero false sharing)
        long startByte =
                w.storage().mappedByteOffset()
                        + (w.offset() / fmt.blockElements()) * fmt.blockBytes();
        long rowBytes = fmt.byteSizeForElements(k);
        long expBytes = rowBytes * (long) m;
        MethodHandle mh = matmulHandle(fmt);

        MemorySegment[] wBases = new MemorySegment[nActive];
        float[][] expOuts = new float[nActive][];
        MemorySegment[] expOutSegs = new MemorySegment[nActive];
        for (int ai = 0; ai < nActive; ai++) {
            wBases[ai] = unguardedAddress(seg, startByte + (long) activeExperts[ai] * expBytes);
            expOuts[ai] = new float[m * activeCounts[ai]];
            expOutSegs[ai] = MemorySegment.ofArray(expOuts[ai]);
        }

        // 4. ONE SpinPool barrier with dynamic tile work-stealing across all active experts
        long totalWork = (long) totalSlots * (long) m * (long) k;
        if (totalWork >= PARALLEL_WORK_THRESHOLD) {
            int nt =
                    totalSlots <= 16
                            ? SpinPool.INSTANCE.nativeDecodeThreads()
                            : nativePrefillThreads();
            int targetTiles = nt * 12;
            int perExp = Math.max(1, (targetTiles + nActive - 1) / nActive);
            int rawTile = (m + perExp - 1) / perExp;
            int tile = Math.min(m, Math.max(16, ((rawTile + 15) / 16) * 16));
            int tilesPerExp = (m + tile - 1) / tile;
            int totalTiles = nActive * tilesPerExp;
            AtomicInteger nextTile = new AtomicInteger(0);
            SpinPool.INSTANCE.run(
                    Math.min(totalTiles, nt),
                    (wid, active) -> {
                        for (; ; ) {
                            int t = nextTile.getAndIncrement();
                            if (t >= totalTiles) {
                                break;
                            }
                            int ai = t / tilesPerExp;
                            int r0 = (t % tilesPerExp) * tile;
                            int r1 = Math.min(m, r0 + tile);
                            invokeMatmulChunked(
                                    mh,
                                    wBases[ai],
                                    rowBytes,
                                    r0,
                                    r1,
                                    k,
                                    activeCounts[ai],
                                    expXSegs[ai],
                                    expOutSegs[ai]);
                        }
                    });
        } else {
            for (int ai = 0; ai < nActive; ai++) {
                invokeMatmulChunked(
                        mh,
                        wBases[ai],
                        rowBytes,
                        0,
                        m,
                        k,
                        activeCounts[ai],
                        expXSegs[ai],
                        expOutSegs[ai]);
            }
        }

        // 5. Scatter per-expert outputs into [M, totalSlots]
        float[] out = new float[m * totalSlots];
        if ((long) m * (long) totalSlots >= 65_536L && m >= 16) {
            int nt = Math.min(m, nativePrefillThreads());
            final int nAct = nActive;
            SpinPool.INSTANCE.run(
                    nt,
                    (wid, active) -> {
                        int r0 = (wid * m) / active;
                        int r1 = ((wid + 1) * m) / active;
                        for (int r = r0; r < r1; r++) {
                            int outRow = r * totalSlots;
                            for (int ai = 0; ai < nAct; ai++) {
                                int cnt = activeCounts[ai];
                                int start = activeStarts[ai];
                                float[] src = expOuts[ai];
                                int srcRow = r * cnt;
                                for (int c = 0; c < cnt; c++) {
                                    out[outRow + bucketSlots[start + c]] = src[srcRow + c];
                                }
                            }
                        }
                    });
        } else {
            for (int r = 0; r < m; r++) {
                int outRow = r * totalSlots;
                for (int ai = 0; ai < nActive; ai++) {
                    int cnt = activeCounts[ai];
                    int start = activeStarts[ai];
                    float[] src = expOuts[ai];
                    int srcRow = r * cnt;
                    for (int c = 0; c < cnt; c++) {
                        out[outRow + bucketSlots[start + c]] = src[srcRow + c];
                    }
                }
            }
        }

        java.lang.ref.Reference.reachabilityFence(w);
        return Tensor.fromUnique(DType.FLOAT, out, plan.outShape());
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
        maybeAdviseHugepage(seg);
        long startByte =
                a2.storage().mappedByteOffset()
                        + (aElemOff / fmt.blockElements()) * fmt.blockBytes();
        MemorySegment wBase = unguardedAddress(seg, startByte);
        long rowBytes = fmt.byteSizeForElements(k);
        MethodHandle mh = matmulHandle(fmt);

        float[] rhs = b2.contiguous().storage().floatArray();
        MemorySegment xQSeg = prepareRhsSegment(rhs, k, n, actKind(fmt));
        float[] out = new float[m * n];
        MemorySegment outSeg = MemorySegment.ofArray(out);

        long work = (long) m * (long) n * (long) k;
        if (work >= PARALLEL_WORK_THRESHOLD && m >= 64) {
            int maxNt = n == 1 ? SpinPool.INSTANCE.nativeDecodeThreads() : nativePrefillThreads();
            if (n == 1 && work < 6_000_000L && maxNt > 8) {
                maxNt = Math.max(8, maxNt / 2);
            }
            int nt = Math.min(maxNt, Math.max(1, (m + 15) / 16));
            if (n == 1) {
                SpinPool.INSTANCE.run(
                        nt,
                        (wid, active) -> {
                            int r0 = (wid * m) / active;
                            int r1 = ((wid + 1) * m) / active;
                            if (r0 < r1) {
                                invokeMatmulChunked(
                                        mh, wBase, rowBytes, r0, r1, k, 1, xQSeg, outSeg);
                            }
                        });
            } else {
                int maxTile = (m <= 2048) ? 16 : dynamicRowTile(m, n, nt);
                AtomicInteger nextRow = new AtomicInteger(0);
                SpinPool.INSTANCE.run(
                        nt,
                        (wid, active) -> {
                            for (; ; ) {
                                long range = claimGuidedRange(nextRow, m, maxTile, active);
                                if (range < 0L) {
                                    break;
                                }
                                int r0 = (int) (range >>> 32);
                                int r1 = (int) range;
                                invokeMatmulChunked(
                                        mh, wBase, rowBytes, r0, r1, k, n, xQSeg, outSeg);
                            }
                        });
            }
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
        int aKind = actKind(fmt);
        MemorySegment xQSeg =
                aKind == 0
                        ? MemorySegment.ofArray(aFloat)
                        : MemorySegment.ofArray(quantizeActivations(rhsColMajor, k, m, aKind == 2));
        float[] outT = new float[n * m];
        MemorySegment outTSeg = MemorySegment.ofArray(outT);

        long work = (long) m * (long) n * (long) k;
        if (work >= PARALLEL_WORK_THRESHOLD && n >= 64) {
            int maxNt = m == 1 ? SpinPool.INSTANCE.nativeDecodeThreads() : nativePrefillThreads();
            int nt = Math.min(maxNt, Math.max(1, (n + 15) / 16));
            int maxTile = dynamicRowTile(n, m, nt);
            AtomicInteger nextRow = new AtomicInteger(0);
            SpinPool.INSTANCE.run(
                    nt,
                    (wid, active) -> {
                        for (; ; ) {
                            long range = claimGuidedRange(nextRow, n, maxTile, active);
                            if (range < 0L) {
                                break;
                            }
                            int r0 = (int) (range >>> 32);
                            int r1 = (int) range;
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
