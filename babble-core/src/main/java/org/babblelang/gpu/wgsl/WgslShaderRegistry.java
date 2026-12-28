package org.babblelang.gpu.wgsl;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.ir.hir.HirExpr;

/**
 * Per-compilation / per-backend WGSL shader table that deduplicates AOT {@link
 * HirExpr.TensorFusedKernel} shaders and tracks referenced built-in {@link WgslKernelId}s ({@code
 * BIP092-D2}, {@code BIP092-D11}).
 */
public final class WgslShaderRegistry {

    private final Map<WgslKernelId, WgslCompiledShader> builtinShaders =
            new EnumMap<>(WgslKernelId.class);
    private final Map<String, WgslCompiledShader> fusedByKey = new LinkedHashMap<>();
    private final Map<Integer, WgslCompiledShader> byKernelId = new LinkedHashMap<>();
    private int nextFusedId = WgslKernelId.FIRST_FUSED_KERNEL_ID;

    /** Ensures a built-in {@link WgslKernelId} is registered and returns its {@code kernelId}. */
    public synchronized WgslCompiledShader requireBuiltin(WgslKernelId id) {
        WgslCompiledShader existing = builtinShaders.get(id);
        if (existing != null) {
            return existing;
        }
        WgslCompiledShader compiled = WgslCoreShaders.build(id);
        builtinShaders.put(id, compiled);
        byKernelId.put(compiled.kernelId(), compiled);
        return compiled;
    }

    /**
     * Compiles or reuses a deduplicated {@link WgslCompiledShader} for an HIR {@link
     * HirExpr.TensorFusedKernel}.
     */
    public synchronized WgslCompiledShader registerFused(HirExpr.TensorFusedKernel fk) {
        String key = WgslFusedKernelGen.buildCacheKey(fk);
        WgslCompiledShader existing = fusedByKey.get(key);
        if (existing != null) {
            return existing;
        }
        int id = nextFusedId++;
        WgslCompiledShader compiled = WgslFusedKernelGen.compile(id, fk);
        fusedByKey.put(key, compiled);
        byKernelId.put(id, compiled);
        return compiled;
    }

    /**
     * Compiles or reuses a deduplicated {@link WgslCompiledShader} from primitive fused-step
     * descriptors (used by JVM {@code WgpuTensorBackend.evalFusedFloat}).
     */
    public synchronized WgslCompiledShader registerFused(
            boolean reuseFirstUnique,
            boolean[] isScalarInput,
            String[] ops,
            int[] leftRefs,
            int[] rightRefs,
            int[] thirdRefs,
            boolean[] isUnary) {
        boolean allowReuse = reuseFirstUnique && isScalarInput.length > 0 && !isScalarInput[0];
        String key =
                WgslFusedKernelGen.buildCacheKey(
                        allowReuse, isScalarInput, ops, leftRefs, rightRefs, thirdRefs, isUnary);
        WgslCompiledShader existing = fusedByKey.get(key);
        if (existing != null) {
            return existing;
        }
        int id = nextFusedId++;
        WgslCompiledShader compiled =
                WgslFusedKernelGen.compile(
                        id,
                        allowReuse,
                        isScalarInput,
                        ops,
                        leftRefs,
                        rightRefs,
                        thirdRefs,
                        isUnary);
        fusedByKey.put(key, compiled);
        byKernelId.put(id, compiled);
        return compiled;
    }

    public synchronized WgslCompiledShader getByKernelId(int kernelId) {
        return byKernelId.get(kernelId);
    }

    public synchronized boolean isEmpty() {
        return byKernelId.isEmpty();
    }

    public synchronized int size() {
        return byKernelId.size();
    }

    public synchronized List<WgslCompiledShader> allShaders() {
        return Collections.unmodifiableList(new ArrayList<>(byKernelId.values()));
    }
}
