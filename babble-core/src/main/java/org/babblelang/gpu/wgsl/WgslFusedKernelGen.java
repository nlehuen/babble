package org.babblelang.gpu.wgsl;

import java.util.List;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirExpr;

/**
 * Ahead-of-time and runtime specialized WGSL compute shader generator for {@link
 * HirExpr.TensorFusedKernel} multi-use elementwise DAGs ({@code BIP092-D2}, §4.2, mirroring {@code
 * JvmFusedTensorKernelGen} from {@code BIP090-D3}).
 *
 * <p>Consumes any {@code float32} fused tensor DAG (including unary transcendentals, binary ops,
 * ternary {@code CLAMP}, scalar uniform inputs, and shared multi-use {@code def} SSA intermediates
 * from {@code TensorOptPass.fuseMultiUseDefs}) and emits a single register-resident {@code @compute
 * @workgroup_size(256)} WGSL shader with optional {@code const unique} FBIP in-place output buffer
 * reuse ({@code reuseFirstUnique}).
 */
public final class WgslFusedKernelGen {

    public static final int WORKGROUP_SIZE = 256;

    private WgslFusedKernelGen() {}

    /** Returns {@code true} if {@code fk} can be compiled to a specialized {@code f32} WGSL DAG. */
    public static boolean isSupported(HirExpr.TensorFusedKernel fk) {
        if (fk == null || !"float".equals(fk.dtypeName())) {
            return false;
        }
        List<HirExpr> inputs = fk.inputs();
        List<HirExpr.FusedTensorStep> steps = fk.steps();
        if (inputs.isEmpty() || steps.isEmpty()) {
            return false;
        }
        boolean hasTensor = false;
        for (HirExpr in : inputs) {
            PrimitiveKind pk = in.meta().kind();
            if (pk == PrimitiveKind.NONE) {
                hasTensor = true;
            } else if (!pk.isNumeric()) {
                return false;
            }
        }
        if (!hasTensor) {
            return false;
        }
        for (HirExpr.FusedTensorStep st : steps) {
            if (!isSupportedStep(st.op(), st.isUnary(), st.isTernary())) {
                return false;
            }
        }
        return true;
    }

    public static boolean isSupportedStep(String op, boolean isUnary, boolean isTernary) {
        if (isUnary) {
            return switch (op) {
                case "NEG",
                        "ABS",
                        "EXP",
                        "LOG",
                        "SQRT",
                        "RSQRT",
                        "SIN",
                        "COS",
                        "TANH",
                        "SIGMOID",
                        "SILU",
                        "GELU" ->
                        true;
                default -> false;
            };
        }
        if (isTernary) {
            return "CLAMP".equals(op);
        }
        return switch (op) {
            case "ADD", "SUB", "MUL", "DIV", "MAX", "MIN", "POW" -> true;
            default -> false;
        };
    }

    /**
     * Builds the canonical deduplication cache key for an HIR {@link HirExpr.TensorFusedKernel}.
     */
    public static String buildCacheKey(HirExpr.TensorFusedKernel fk) {
        boolean[] isScalar = classifyScalarInputs(fk.inputs());
        boolean allowReuse = fk.reuseFirstUnique() && !isScalar[0];
        int nSteps = fk.steps().size();
        String[] ops = new String[nSteps];
        int[] leftRefs = new int[nSteps];
        int[] rightRefs = new int[nSteps];
        int[] thirdRefs = new int[nSteps];
        boolean[] isUnary = new boolean[nSteps];
        for (int i = 0; i < nSteps; i++) {
            HirExpr.FusedTensorStep st = fk.steps().get(i);
            ops[i] = st.op();
            leftRefs[i] = st.leftRef();
            rightRefs[i] = st.rightRef();
            thirdRefs[i] = st.thirdRef();
            isUnary[i] = st.isUnary();
        }
        return buildCacheKey(allowReuse, isScalar, ops, leftRefs, rightRefs, thirdRefs, isUnary);
    }

    /** Builds the canonical deduplication cache key from primitive step descriptors. */
    public static String buildCacheKey(
            boolean allowReuse,
            boolean[] isScalarInput,
            String[] ops,
            int[] leftRefs,
            int[] rightRefs,
            int[] thirdRefs,
            boolean[] isUnary) {
        StringBuilder sb = new StringBuilder();
        sb.append("fused_f32|").append(allowReuse ? '1' : '0').append('|');
        for (boolean sc : isScalarInput) {
            sb.append(sc ? 'S' : 'T');
        }
        for (int i = 0; i < ops.length; i++) {
            sb.append('|')
                    .append(ops[i])
                    .append(':')
                    .append(leftRefs[i])
                    .append(',')
                    .append(rightRefs[i])
                    .append(',')
                    .append(thirdRefs != null && i < thirdRefs.length ? thirdRefs[i] : -1)
                    .append(',')
                    .append(isUnary[i] ? 'U' : 'N');
        }
        return sb.toString();
    }

    public static boolean[] classifyScalarInputs(List<HirExpr> inputs) {
        boolean[] isScalar = new boolean[inputs.size()];
        for (int i = 0; i < inputs.size(); i++) {
            PrimitiveKind pk = inputs.get(i).meta().kind();
            isScalar[i] = (pk != PrimitiveKind.NONE && pk.isNumeric());
        }
        return isScalar;
    }

    /** Compiles an HIR {@link HirExpr.TensorFusedKernel} to a {@link WgslCompiledShader}. */
    public static WgslCompiledShader compile(int kernelId, HirExpr.TensorFusedKernel fk) {
        if (!isSupported(fk)) {
            throw new IllegalArgumentException("Unsupported TensorFusedKernel: " + fk);
        }
        boolean[] isScalar = classifyScalarInputs(fk.inputs());
        int nSteps = fk.steps().size();
        String[] ops = new String[nSteps];
        int[] leftRefs = new int[nSteps];
        int[] rightRefs = new int[nSteps];
        int[] thirdRefs = new int[nSteps];
        boolean[] isUnary = new boolean[nSteps];
        for (int i = 0; i < nSteps; i++) {
            HirExpr.FusedTensorStep st = fk.steps().get(i);
            ops[i] = st.op();
            leftRefs[i] = st.leftRef();
            rightRefs[i] = st.rightRef();
            thirdRefs[i] = st.thirdRef();
            isUnary[i] = st.isUnary();
        }
        return compile(
                kernelId,
                fk.reuseFirstUnique(),
                isScalar,
                ops,
                leftRefs,
                rightRefs,
                thirdRefs,
                isUnary);
    }

    /**
     * Compiles primitive fused-step descriptors into a {@link WgslCompiledShader} (shared by both
     * AOT {@code WasmTensorEmitter} and JVM {@code WgpuTensorBackend.evalFusedFloat}).
     *
     * <p>Uniform {@code Params} layout (4 bytes per field, padded to 16-byte multiple):
     *
     * <ol>
     *   <li>{@code len: u32} — total logical elements
     *   <li>{@code wg_stride: u32} — 1-D threads per {@code gid.y} row ({@code 65535 * 256})
     *   <li>{@code off_t0..off_t{T-1}: u32} — element offset for each tensor input
     *   <li>{@code out_off: u32} — element offset for output buffer (omitted when {@code
     *       inPlaceOutput0}, which writes back to {@code off_t0 + i})
     *   <li>{@code s_0..s_{S-1}: f32} — each scalar input in input-index order
     *   <li>trailing {@code _pad*: u32} fields up to a 16-byte multiple
     * </ol>
     */
    public static WgslCompiledShader compile(
            int kernelId,
            boolean reuseFirstUnique,
            boolean[] isScalarInput,
            String[] ops,
            int[] leftRefs,
            int[] rightRefs,
            int[] thirdRefs,
            boolean[] isUnary) {
        int nInputs = isScalarInput.length;
        int nSteps = ops.length;
        if (nInputs == 0 || nSteps == 0) {
            throw new IllegalArgumentException("Fused kernel requires non-empty inputs and steps");
        }
        int tensorCount = 0;
        int scalarCount = 0;
        int[] tensorBindingOfInput = new int[nInputs];
        int[] scalarOrdOfInput = new int[nInputs];
        for (int i = 0; i < nInputs; i++) {
            if (isScalarInput[i]) {
                tensorBindingOfInput[i] = -1;
                scalarOrdOfInput[i] = scalarCount++;
            } else {
                tensorBindingOfInput[i] = 1 + tensorCount++;
                scalarOrdOfInput[i] = -1;
            }
        }
        if (tensorCount == 0) {
            throw new IllegalArgumentException("Fused kernel requires at least one tensor input");
        }
        boolean inPlace = reuseFirstUnique && !isScalarInput[0];
        int storageBufferCount = inPlace ? tensorCount : (tensorCount + 1);
        int outBinding = inPlace ? 1 : (1 + tensorCount);

        boolean needsHelpers = false;
        for (int s = 0; s < nSteps; s++) {
            String op = ops[s];
            boolean tern =
                    !isUnary[s] && thirdRefs != null && s < thirdRefs.length && thirdRefs[s] >= 0;
            if (!isSupportedStep(op, isUnary[s], tern)) {
                throw new IllegalArgumentException("Unsupported fused step op: " + op);
            }
            if ("TANH".equals(op)
                    || "SIGMOID".equals(op)
                    || "SILU".equals(op)
                    || "GELU".equals(op)
                    || "CLAMP".equals(op)) {
                needsHelpers = true;
            }
        }

        int rawWords = 2 + tensorCount + (inPlace ? 0 : 1) + scalarCount;
        int paddedWords = ((rawWords + 3) / 4) * 4;
        int uniformBytes = paddedWords * 4;

        StringBuilder wgsl = new StringBuilder(1024);
        wgsl.append("struct Params {\n");
        wgsl.append("    len: u32,\n");
        wgsl.append("    wg_stride: u32,\n");
        for (int t = 0; t < tensorCount; t++) {
            wgsl.append("    off").append(t).append(": u32,\n");
        }
        if (!inPlace) {
            wgsl.append("    out_off: u32,\n");
        }
        for (int sc = 0; sc < scalarCount; sc++) {
            wgsl.append("    s").append(sc).append(": f32,\n");
        }
        for (int p = rawWords; p < paddedWords; p++) {
            wgsl.append("    pad").append(p - rawWords).append(": u32,\n");
        }
        wgsl.append("}\n\n");

        wgsl.append("@group(0) @binding(0) var<uniform> params: Params;\n");
        for (int t = 0; t < tensorCount; t++) {
            int binding = 1 + t;
            String mode = (inPlace && t == 0) ? "read_write" : "read";
            wgsl.append("@group(0) @binding(")
                    .append(binding)
                    .append(") var<storage, ")
                    .append(mode)
                    .append("> buf")
                    .append(t)
                    .append(": array<f32>;\n");
        }
        if (!inPlace) {
            wgsl.append("@group(0) @binding(")
                    .append(outBinding)
                    .append(") var<storage, read_write> out_buf: array<f32>;\n");
        }
        wgsl.append('\n');

        if (needsHelpers) {
            wgsl.append(WgslMathSnippets.FLOAT_ACTIVATIONS).append('\n');
        }

        wgsl.append("@compute @workgroup_size(").append(WORKGROUP_SIZE).append(")\n");
        wgsl.append("fn main(@builtin(global_invocation_id) gid: vec3<u32>) {\n");
        wgsl.append("    let i = gid.x + gid.y * params.wg_stride;\n");
        wgsl.append("    if (i >= params.len) {\n");
        wgsl.append("        return;\n");
        wgsl.append("    }\n");

        // Pre-load each tensor input element once into an SSA local so multi-use inputs and
        // in-place buf0 overwrites never read redundant or overwritten memory.
        for (int t = 0; t < tensorCount; t++) {
            wgsl.append("    let v")
                    .append(t)
                    .append(" = buf")
                    .append(t)
                    .append("[params.off")
                    .append(t)
                    .append(" + i];\n");
        }

        for (int s = 0; s < nSteps; s++) {
            String op = ops[s];
            String lhs =
                    resolveRefExpr(
                            leftRefs[s],
                            nInputs,
                            isScalarInput,
                            tensorBindingOfInput,
                            scalarOrdOfInput);
            String expr;
            if (isUnary[s]) {
                expr =
                        switch (op) {
                            case "NEG" -> "-" + lhs;
                            case "ABS" -> "abs(" + lhs + ")";
                            case "EXP" -> "exp(" + lhs + ")";
                            case "LOG" -> "log(" + lhs + ")";
                            case "SQRT" -> "sqrt(" + lhs + ")";
                            case "RSQRT" -> "inverseSqrt(" + lhs + ")";
                            case "SIN" -> "sin(" + lhs + ")";
                            case "COS" -> "cos(" + lhs + ")";
                            case "TANH" -> "babble_tanh(" + lhs + ")";
                            case "SIGMOID" -> "babble_sigmoid(" + lhs + ")";
                            case "SILU" -> "babble_silu(" + lhs + ")";
                            case "GELU" -> "babble_gelu(" + lhs + ")";
                            default -> throw new IllegalStateException("Unexpected unary: " + op);
                        };
            } else if (thirdRefs != null && s < thirdRefs.length && thirdRefs[s] >= 0) {
                String lo =
                        resolveRefExpr(
                                rightRefs[s],
                                nInputs,
                                isScalarInput,
                                tensorBindingOfInput,
                                scalarOrdOfInput);
                String hi =
                        resolveRefExpr(
                                thirdRefs[s],
                                nInputs,
                                isScalarInput,
                                tensorBindingOfInput,
                                scalarOrdOfInput);
                expr = "babble_clamp(" + lhs + ", " + lo + ", " + hi + ")";
            } else {
                String rhs =
                        resolveRefExpr(
                                rightRefs[s],
                                nInputs,
                                isScalarInput,
                                tensorBindingOfInput,
                                scalarOrdOfInput);
                expr =
                        switch (op) {
                            case "ADD" -> "(" + lhs + " + " + rhs + ")";
                            case "SUB" -> "(" + lhs + " - " + rhs + ")";
                            case "MUL" -> "(" + lhs + " * " + rhs + ")";
                            case "DIV" -> "(" + lhs + " / " + rhs + ")";
                            case "MAX" -> "max(" + lhs + ", " + rhs + ")";
                            case "MIN" -> "min(" + lhs + ", " + rhs + ")";
                            case "POW" -> "pow(" + lhs + ", " + rhs + ")";
                            default -> throw new IllegalStateException("Unexpected binary: " + op);
                        };
            }
            wgsl.append("    let t").append(s).append(" = ").append(expr).append(";\n");
        }

        String finalReg = "t" + (nSteps - 1);
        if (inPlace) {
            wgsl.append("    buf0[params.off0 + i] = ").append(finalReg).append(";\n");
        } else {
            wgsl.append("    out_buf[params.out_off + i] = ").append(finalReg).append(";\n");
        }
        wgsl.append("}\n");

        String key =
                buildCacheKey(inPlace, isScalarInput, ops, leftRefs, rightRefs, thirdRefs, isUnary);
        return new WgslCompiledShader(
                kernelId,
                key,
                "main",
                wgsl.toString(),
                uniformBytes,
                storageBufferCount,
                WORKGROUP_SIZE,
                1,
                1,
                inPlace,
                false,
                false);
    }

    private static String resolveRefExpr(
            int ref,
            int nInputs,
            boolean[] isScalarInput,
            int[] tensorBindingOfInput,
            int[] scalarOrdOfInput) {
        if (ref < 0) {
            throw new IllegalArgumentException("Negative step ref: " + ref);
        }
        if (ref < nInputs) {
            if (isScalarInput[ref]) {
                return "params.s" + scalarOrdOfInput[ref];
            }
            int tensorOrd = tensorBindingOfInput[ref] - 1;
            return "v" + tensorOrd;
        }
        return "t" + (ref - nInputs);
    }
}
