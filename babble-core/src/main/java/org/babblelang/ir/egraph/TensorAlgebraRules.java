package org.babblelang.ir.egraph;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.PrimitiveKind;

/**
 * Strictly bit-exact elementwise, cast, clamp, and structural/factory tensor e-graph rewrite rules
 * ({@code BIP076-I3}, {@code BIP085-D3} Clusters 2 &amp; 3).
 *
 * <p>Every floating-point rule here is bit-for-bit identical under IEEE-754 ({@code NaN}, {@code
 * ±0.0}, {@code ±Inf}) and verified via Z3 {@code QF_FP} ({@code BIP085-D7}). Non-bit-exact traps
 * ({@code float} {@code 1.0f / sqrt(x) -> rsqrt(x)}, {@code x * sigmoid(x) -> silu(x)}, {@code x +
 * 0.0 -> x}) are intentionally excluded.
 */
final class TensorAlgebraRules {
    private TensorAlgebraRules() {}

    static List<EGraphView.RewriteRule> normalRules() {
        return List.of(
                TensorAlgebraRules::unaryIdentitiesRule,
                TensorAlgebraRules::binaryIdentitiesRule,
                TensorAlgebraRules::castAndClampRule,
                TensorAlgebraRules::structuralAndFactoryRule);
    }

    static List<EGraphView.RewriteRule> expansiveRules() {
        return List.of(
                TensorAlgebraRules::commutativityRule,
                TensorAlgebraRules::signAndDoubleExpansionRule);
    }

    // ---------------------------------------------------------------- unary involutions &
    // idempotence

    private static void unaryIdentitiesRule(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        switch (n.op()) {
            case TENSOR_NEG -> {
                // -(-x) -> x (exact for IEEE-754 and two's complement int/long)
                for (ENode inner : g.nodesIn(n.child(0))) {
                    if (inner.op() == ENode.Op.TENSOR_NEG) {
                        out.union(id, inner.child(0));
                        return;
                    }
                }
            }
            case TENSOR_ABS -> {
                // abs(abs(x)) -> abs(x), abs(-x) -> abs(x)
                for (ENode inner : g.nodesIn(n.child(0))) {
                    if (inner.op() == ENode.Op.TENSOR_ABS) {
                        out.union(id, n.child(0));
                        return;
                    }
                    if (inner.op() == ENode.Op.TENSOR_NEG) {
                        TensorInfo info = TensorRuleSupport.infoOf(n);
                        out.addAndUnion(
                                id, ENode.tensor(ENode.Op.TENSOR_ABS, info, inner.child(0)));
                    }
                }
            }
            default -> {}
        }
    }

    // ---------------------------------------------------------------- exact binary identities

    private static void binaryIdentitiesRule(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        TensorInfo info = TensorRuleSupport.infoOf(n);
        if (info == null || info.hasCustomBroadcast()) {
            return;
        }
        String dt = info.dtype();
        switch (n.op()) {
            case TENSOR_ADD -> {
                int l = n.child(0), r = n.child(1);
                // x + (-0.0) -> x (IEEE-754 bit-exact; x + (+0.0) is NOT bit-exact on -0.0!)
                if (TensorRuleSupport.isFloatingDtype(dt)) {
                    if (TensorRuleSupport.isNegZeroFloatScalar(g, r)) {
                        out.union(id, l);
                        return;
                    }
                    if (TensorRuleSupport.isNegZeroFloatScalar(g, l)) {
                        out.union(id, r);
                        return;
                    }
                }
                // x + (-y) -> x - y
                for (ENode rn : g.nodesIn(r)) {
                    if (rn.op() == ENode.Op.TENSOR_NEG) {
                        out.addAndUnion(
                                id, ENode.tensor(ENode.Op.TENSOR_SUB, info, l, rn.child(0)));
                    }
                }
            }
            case TENSOR_SUB -> {
                int l = n.child(0), r = n.child(1);
                // x - (-y) -> x + y
                for (ENode rn : g.nodesIn(r)) {
                    if (rn.op() == ENode.Op.TENSOR_NEG) {
                        out.addAndUnion(
                                id, ENode.tensor(ENode.Op.TENSOR_ADD, info, l, rn.child(0)));
                    }
                }
            }
            case TENSOR_MUL -> {
                int l = n.child(0), r = n.child(1);
                // x * 1 -> x, 1 * x -> x (exact for int/long and IEEE-754 canonical NaN)
                if (TensorRuleSupport.isOneScalar(g, r)) {
                    out.union(id, l);
                    return;
                }
                if (TensorRuleSupport.isOneScalar(g, l)) {
                    out.union(id, r);
                    return;
                }
                // x * (-1) -> -x, (-1) * x -> -x
                if (TensorRuleSupport.isNegOneScalar(g, r)) {
                    out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_NEG, info, l));
                    return;
                }
                if (TensorRuleSupport.isNegOneScalar(g, l)) {
                    out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_NEG, info, r));
                    return;
                }
                // (-x) * (-y) -> x * y
                for (ENode ln : g.nodesIn(l)) {
                    if (ln.op() != ENode.Op.TENSOR_NEG) {
                        continue;
                    }
                    for (ENode rn : g.nodesIn(r)) {
                        if (rn.op() == ENode.Op.TENSOR_NEG) {
                            out.addAndUnion(
                                    id,
                                    ENode.tensor(
                                            ENode.Op.TENSOR_MUL, info, ln.child(0), rn.child(0)));
                        }
                    }
                }
            }
            case TENSOR_DIV -> {
                int l = n.child(0), r = n.child(1);
                // x / 1 -> x (exact for int/long and IEEE-754)
                if (TensorRuleSupport.isOneScalar(g, r)) {
                    out.union(id, l);
                    return;
                }
                // x / (-1) -> -x (IEEE-754 floats only; avoids Wasm i32.div_s(INT_MIN, -1) trap)
                if (TensorRuleSupport.isFloatingDtype(dt)
                        && TensorRuleSupport.isNegOneScalar(g, r)) {
                    out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_NEG, info, l));
                    return;
                }
                // 1.0 / sqrt(x) -> rsqrt(x) on double ONLY (bit-exact with 1.0 / Math.sqrt(v))
                if ("double".equals(dt) && TensorRuleSupport.isOneScalar(g, l)) {
                    for (ENode rn : g.nodesIn(r)) {
                        if (rn.op() == ENode.Op.TENSOR_SQRT) {
                            out.addAndUnion(
                                    id, ENode.tensor(ENode.Op.TENSOR_RSQRT, info, rn.child(0)));
                        }
                    }
                }
            }
            case TENSOR_MAX, TENSOR_MIN -> {
                // max(x, x) -> x, min(x, x) -> x
                if (g.find(n.child(0)) == g.find(n.child(1))) {
                    out.union(id, n.child(0));
                }
            }
            default -> {}
        }
    }

    // ---------------------------------------------------------------- cast & clamp rules

    private static void castAndClampRule(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        TensorInfo info = TensorRuleSupport.infoOf(n);
        if (info == null) {
            return;
        }
        if (n.op() == ENode.Op.TENSOR_CAST) {
            String dst = info.dtype();
            String src = info.extra() instanceof String s ? s : null;
            if (dst != null && dst.equals(src)) {
                out.union(id, n.child(0));
                return;
            }
            for (ENode inner : g.nodesIn(n.child(0))) {
                if (inner.op() != ENode.Op.TENSOR_CAST) {
                    continue;
                }
                TensorInfo ii = TensorRuleSupport.infoOf(inner);
                if (ii == null) {
                    continue;
                }
                String origSrc = ii.extra() instanceof String s ? s : null;
                String mid = ii.dtype();
                if (origSrc == null || mid == null || dst == null) {
                    continue;
                }
                // Lossless widening followed by narrowing back or intermediate double-free cast:
                // cast(cast(x: f16/bf16/byte/short, double), float) -> cast(x, float)
                // cast(cast(x: byte/short/int, long), int) -> cast(x, int)
                // cast(cast(x: T, W), T) -> x when W strictly subsumes T losslessly
                if (isLosslessWiden(origSrc, mid)) {
                    if (origSrc.equals(dst)) {
                        out.union(id, inner.child(0));
                        return;
                    }
                    if (("double".equals(mid) && "float".equals(dst) && fitsExactInFloat(origSrc))
                            || ("long".equals(mid)
                                    && "int".equals(dst)
                                    && fitsExactInInt(origSrc))) {
                        TensorInfo merged = info.withExtra(origSrc);
                        out.addAndUnion(
                                id, ENode.tensor(ENode.Op.TENSOR_CAST, merged, inner.child(0)));
                    }
                }
            }
            return;
        }
        if (n.op() == ENode.Op.TENSOR_CLAMP) {
            double[] outerB = clampBounds(info);
            if (outerB == null || outerB[0] > outerB[1]) {
                return;
            }
            for (ENode inner : g.nodesIn(n.child(0))) {
                if (inner.op() != ENode.Op.TENSOR_CLAMP) {
                    continue;
                }
                TensorInfo ii = TensorRuleSupport.infoOf(inner);
                double[] innerB = clampBounds(ii);
                if (innerB == null || innerB[0] > innerB[1]) {
                    continue;
                }
                double lo = Math.max(innerB[0], outerB[0]);
                double hi = Math.min(innerB[1], outerB[1]);
                if (lo <= hi) {
                    TensorInfo merged =
                            TensorInfo.elementwise(
                                            info.dtype(),
                                            info.dims(),
                                            false,
                                            info.nothrow() && ii.nothrow())
                                    .withExtra(List.of(lo, hi));
                    out.addAndUnion(
                            id, ENode.tensor(ENode.Op.TENSOR_CLAMP, merged, inner.child(0)));
                }
            }
        }
    }

    // ---------------------------------------------------------------- structural & factory rules

    private static void structuralAndFactoryRule(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        TensorInfo info = TensorRuleSupport.infoOf(n);
        if (info == null) {
            return;
        }
        // where(c, x, x) -> x (when c is nothrow and shapes provably match x)
        if (n.op() == ENode.Op.TENSOR_WHERE && n.arity() == 3) {
            int cClass = n.child(0), aClass = n.child(1), bClass = n.child(2);
            if (g.find(aClass) == g.find(bClass) && TensorRuleSupport.isClassNothrow(g, cClass)) {
                TensorInfo ci = TensorRuleSupport.findTensorInfo(g, cClass);
                TensorInfo ai = TensorRuleSupport.findTensorInfo(g, aClass);
                if (TensorRuleSupport.hasKnownShape(ci) && TensorRuleSupport.sameShape(g, ci, ai)) {
                    out.union(id, aClass);
                    return;
                }
            }
            // where(c, u(a), u(b)) -> u(where(c, a, b)) for matching total unary u
            for (ENode an : g.nodesIn(aClass)) {
                if (!isTotalUnary(an.op())) {
                    continue;
                }
                for (ENode bn : g.nodesIn(bClass)) {
                    if (bn.op() != an.op()) {
                        continue;
                    }
                    int w =
                            g.addHelper(
                                    ENode.tensor(
                                            ENode.Op.TENSOR_WHERE,
                                            info,
                                            cClass,
                                            an.child(0),
                                            bn.child(0)));
                    TensorInfo uInfo =
                            TensorRuleSupport.copySym(
                                    TensorInfo.elementwise(
                                            info.dtype(), info.dims(), false, info.nothrow()),
                                    info);
                    out.addAndUnion(id, ENode.tensor(an.op(), uInfo, w));
                }
            }
            return;
        }

        // slice(concat(t0, t1, ..., ax), ax, start, end, 1) -> slice(t_k, ax, start-off, end-off,
        // 1)
        if (n.op() == ENode.Op.TENSOR_SLICE && info.axes().size() == 1) {
            int ax = info.axes().get(0);
            if (!(info.extra() instanceof List<?> sl)
                    || sl.size() != 3
                    || !(sl.get(0) instanceof Integer start)
                    || !(sl.get(1) instanceof Integer end)
                    || !(sl.get(2) instanceof Integer step)) {
                return;
            }
            if (step != 1 || start < 0 || end < start) {
                return;
            }
            for (ENode inner : g.nodesIn(n.child(0))) {
                if (inner.op() != ENode.Op.TENSOR_CONCAT || inner.arity() < 2) {
                    continue;
                }
                if (!TensorRuleSupport.hasSingleAxis(inner, ax)) {
                    continue;
                }
                tryNarrowSliceOfConcat(g, id, info, inner, ax, start, end, out);
            }
            return;
        }

        // BIP087-I3: constant-fill view folding (bit-exact on ALL dtypes & symbolic shapes)
        if ((n.op() == ENode.Op.TENSOR_TRANSPOSE
                        || n.op() == ENode.Op.TENSOR_PERMUTE
                        || n.op() == ENode.Op.TENSOR_RESHAPE
                        || n.op() == ENode.Op.TENSOR_BROADCAST
                        || n.op() == ENode.Op.TENSOR_UNSQUEEZE
                        || n.op() == ENode.Op.TENSOR_SQUEEZE)
                && n.arity() == 1
                && info.nothrow()
                && info.extra() == null
                && TensorRuleSupport.hasKnownShape(info)) {
            for (ENode inner : g.nodesIn(n.child(0))) {
                if (inner.op() != ENode.Op.TENSOR_FULL) {
                    continue;
                }
                TensorInfo fi = TensorRuleSupport.infoWithKnownExtra(inner);
                if (fi == null || !fi.dtype().equals(info.dtype())) {
                    continue;
                }
                if (n.op() == ENode.Op.TENSOR_RESHAPE
                        && !TensorRuleSupport.sameElementCount(g, fi, info)) {
                    continue;
                }
                TensorInfo outInfo =
                        TensorRuleSupport.copySym(
                                TensorInfo.factory(info.dtype(), info.dims(), true, fi.extra()),
                                info);
                out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_FULL, outInfo));
            }
            return;
        }

        // BIP087-I3 / D5: constant-fill reduction folding:
        // - max/min(full(S, c), ax) -> full(S', c) when nonEmpty(S) is proved
        // - mean(zeros(S), ax) -> zeros(S') when nonEmpty(S) is proved (0/0 is NaN when empty!)
        // - sum(zeros(S), ax) -> zeros(S') (exact for +0.0 and integral 0 even on empty shapes)
        if ((n.op() == ENode.Op.TENSOR_RMAX
                        || n.op() == ENode.Op.TENSOR_RMIN
                        || n.op() == ENode.Op.TENSOR_MEAN
                        || n.op() == ENode.Op.TENSOR_SUM)
                && n.arity() == 1
                && info.dims() != null
                && !info.dims().isEmpty()
                && TensorRuleSupport.hasKnownShape(info)) {
            for (ENode inner : g.nodesIn(n.child(0))) {
                if (inner.op() != ENode.Op.TENSOR_FULL) {
                    continue;
                }
                TensorInfo fi = TensorRuleSupport.infoWithKnownExtra(inner);
                if (fi == null || !fi.dtype().equals(info.dtype())) {
                    continue;
                }
                boolean ok =
                        switch (n.op()) {
                            case TENSOR_RMAX, TENSOR_RMIN -> fi.nonEmpty();
                            case TENSOR_MEAN ->
                                    fi.nonEmpty() && TensorRuleSupport.isZeroFillValue(fi.extra());
                            case TENSOR_SUM -> TensorRuleSupport.isZeroFillValue(fi.extra());
                            default -> false;
                        };
                if (ok) {
                    TensorInfo outInfo =
                            TensorRuleSupport.copySym(
                                    TensorInfo.factory(info.dtype(), info.dims(), true, fi.extra()),
                                    info);
                    out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_FULL, outInfo));
                }
            }
            return;
        }

        // Constant folding on TENSOR_FULL: u(full(s, c)) -> full(s, u(c)) for NEG/ABS
        if ((n.op() == ENode.Op.TENSOR_NEG || n.op() == ENode.Op.TENSOR_ABS) && n.arity() == 1) {
            for (ENode inner : g.nodesIn(n.child(0))) {
                if (inner.op() != ENode.Op.TENSOR_FULL) {
                    continue;
                }
                TensorInfo fi = TensorRuleSupport.infoWithKnownExtra(inner);
                if (fi == null) {
                    continue;
                }
                Object folded = evalExactUnaryConst(n.op(), fi.dtype(), fi.extra());
                if (folded != null) {
                    TensorInfo outInfo =
                            TensorRuleSupport.copySym(
                                    TensorInfo.factory(fi.dtype(), fi.dims(), true, folded), fi);
                    out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_FULL, outInfo));
                }
            }
            return;
        }

        // full(s, c1) op full(s, c2) -> full(s, c1 op c2) for exact ADD/SUB/MUL on matching shapes
        if ((n.op() == ENode.Op.TENSOR_ADD
                        || n.op() == ENode.Op.TENSOR_SUB
                        || n.op() == ENode.Op.TENSOR_MUL)
                && !info.hasCustomBroadcast()) {
            for (ENode ln : g.nodesIn(n.child(0))) {
                if (ln.op() != ENode.Op.TENSOR_FULL) {
                    continue;
                }
                TensorInfo li = TensorRuleSupport.infoWithKnownExtra(ln);
                if (li == null) {
                    continue;
                }
                for (ENode rn : g.nodesIn(n.child(1))) {
                    if (rn.op() != ENode.Op.TENSOR_FULL) {
                        continue;
                    }
                    TensorInfo ri = TensorRuleSupport.infoOf(rn);
                    if (ri == null
                            || ri.extra() == null
                            || !li.dtype().equals(ri.dtype())
                            || !TensorRuleSupport.sameShape(g, li, ri)) {
                        continue;
                    }
                    Object folded =
                            evalExactBinaryConst(n.op(), li.dtype(), li.extra(), ri.extra());
                    if (folded != null) {
                        TensorInfo outInfo =
                                TensorRuleSupport.copySym(
                                        TensorInfo.factory(li.dtype(), li.dims(), true, folded),
                                        li);
                        out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_FULL, outInfo));
                    }
                }
            }
        }
    }

    private static void tryNarrowSliceOfConcat(
            EGraphView g,
            int id,
            TensorInfo sliceInfo,
            ENode concat,
            int ax,
            int start,
            int end,
            EGraphView.MatchRecorder out) {
        int n = concat.arity();
        List<Integer> refDims = null;
        int offset = 0;
        int chosenIdx = -1;
        int chosenStart = 0;
        int chosenEnd = 0;
        for (int i = 0; i < n; i++) {
            int ch = concat.child(i);
            TensorInfo ti = TensorRuleSupport.findTensorInfo(g, ch);
            if (ti == null
                    || !TensorRuleSupport.isStaticPositiveShape(ti.dims())
                    || ax < 0
                    || ax >= ti.dims().size()) {
                return;
            }
            if (refDims == null) {
                refDims = ti.dims();
            } else {
                if (refDims.size() != ti.dims().size()) {
                    return;
                }
                for (int d = 0; d < refDims.size(); d++) {
                    if (d != ax && !refDims.get(d).equals(ti.dims().get(d))) {
                        return;
                    }
                }
            }
            int len = ti.dims().get(ax);
            if (chosenIdx < 0 && start >= offset && end <= offset + len) {
                chosenIdx = i;
                chosenStart = start - offset;
                chosenEnd = end - offset;
            }
            offset += len;
        }
        if (chosenIdx < 0) {
            return;
        }
        // Every dropped operand must be statically nothrow
        for (int i = 0; i < n; i++) {
            if (i != chosenIdx && !TensorRuleSupport.isClassNothrow(g, concat.child(i))) {
                return;
            }
        }
        int target = concat.child(chosenIdx);
        TensorInfo tInfo = TensorRuleSupport.findTensorInfo(g, target);
        if (chosenStart == 0 && chosenEnd == tInfo.dims().get(ax)) {
            out.union(id, target);
        } else {
            TensorInfo slOut =
                    TensorInfo.view(
                            sliceInfo.dtype(),
                            sliceInfo.dims(),
                            List.of(ax),
                            sliceInfo.nothrow(),
                            false,
                            List.of(chosenStart, chosenEnd, 1));
            out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_SLICE, slOut, target));
        }
    }

    // ---------------------------------------------------------------- expansive rules

    private static void commutativityRule(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        switch (n.op()) {
            case TENSOR_ADD, TENSOR_MUL, TENSOR_MAX, TENSOR_MIN -> {
                TensorInfo info = TensorRuleSupport.infoOf(n);
                if (info != null && info.hasCustomBroadcast()) {
                    return;
                }
                int c0 = n.child(0);
                int c1 = n.child(1);
                if (g.find(c0) != g.find(c1)) {
                    out.addAndUnion(id, ENode.tensor(n.op(), info, c1, c0));
                }
            }
            default -> {}
        }
    }

    private static void signAndDoubleExpansionRule(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        TensorInfo info = TensorRuleSupport.infoOf(n);
        if (info == null || info.hasCustomBroadcast()) {
            return;
        }
        // x * 2 -> x + x (exact on int/long and IEEE-754 floats; avoids scalar const mul if fusion
        // benefits)
        if (n.op() == ENode.Op.TENSOR_MUL) {
            int l = n.child(0), r = n.child(1);
            if (TensorRuleSupport.isTwoScalar(g, r) && !TensorRuleSupport.isScalarClass(g, l)) {
                out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_ADD, info, l, l));
            } else if (TensorRuleSupport.isTwoScalar(g, l)
                    && !TensorRuleSupport.isScalarClass(g, r)) {
                out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_ADD, info, r, r));
            }
        } else if (n.op() == ENode.Op.TENSOR_ADD && g.find(n.child(0)) == g.find(n.child(1))) {
            int two = constTwoForDtype(g, info.dtype());
            if (two >= 0) {
                out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_MUL, info, n.child(0), two));
            }
        }
    }

    // ---------------------------------------------------------------- helpers

    private static int constTwoForDtype(EGraphView g, String dt) {
        if (dt == null) {
            return -1;
        }
        return switch (dt) {
            case "int" -> g.addHelper(ENode.constVal(2, PrimitiveKind.INT));
            case "long" -> g.addHelper(ENode.constVal(2L, PrimitiveKind.LONG));
            case "float" -> g.addHelper(ENode.constVal(2.0f, PrimitiveKind.FLOAT));
            case "double" -> g.addHelper(ENode.constVal(2.0d, PrimitiveKind.DOUBLE));
            default -> -1;
        };
    }

    private static boolean isTotalUnary(ENode.Op op) {
        return switch (op) {
            case TENSOR_NEG,
                    TENSOR_ABS,
                    TENSOR_EXP,
                    TENSOR_LOG,
                    TENSOR_SQRT,
                    TENSOR_RSQRT,
                    TENSOR_SIN,
                    TENSOR_COS,
                    TENSOR_TANH,
                    TENSOR_SILU,
                    TENSOR_SIGMOID,
                    TENSOR_GELU ->
                    true;
            default -> false;
        };
    }

    private static final Map<String, Set<String>> LOSSLESS_WIDENS =
            Map.of(
                    "byte", Set.of("short", "int", "long", "float", "double"),
                    "short", Set.of("int", "long", "float", "double"),
                    "int", Set.of("long", "double"),
                    "float16", Set.of("float", "double"),
                    "bfloat16", Set.of("float", "double"),
                    "float", Set.of("double"));
    private static final Set<String> EXACT_IN_FLOAT =
            Set.of("byte", "short", "float16", "bfloat16");
    private static final Set<String> EXACT_IN_INT = Set.of("byte", "short", "int");

    private static boolean isLosslessWiden(String src, String dst) {
        return src.equals(dst) || LOSSLESS_WIDENS.getOrDefault(src, Set.of()).contains(dst);
    }

    private static boolean fitsExactInFloat(String src) {
        return EXACT_IN_FLOAT.contains(src);
    }

    private static boolean fitsExactInInt(String src) {
        return EXACT_IN_INT.contains(src);
    }

    private static double[] clampBounds(TensorInfo info) {
        if (info == null || !(info.extra() instanceof List<?> raw) || raw.size() != 2) {
            return null;
        }
        if (raw.get(0) instanceof Double lo && raw.get(1) instanceof Double hi) {
            return new double[] {lo, hi};
        }
        return null;
    }

    private static Object evalExactUnaryConst(ENode.Op op, String dt, Object val) {
        boolean neg = op == ENode.Op.TENSOR_NEG;
        return switch (dt) {
            case "int" -> {
                int v = ((Number) val).intValue();
                yield neg ? -v : Math.abs(v);
            }
            case "long" -> {
                long v = ((Number) val).longValue();
                yield neg ? -v : Math.abs(v);
            }
            case "float" -> {
                float v = ((Number) val).floatValue();
                yield neg ? -v : Math.abs(v);
            }
            case "double" -> {
                double v = ((Number) val).doubleValue();
                yield neg ? -v : Math.abs(v);
            }
            default -> null;
        };
    }

    private static Object evalExactBinaryConst(ENode.Op op, String dt, Object a, Object b) {
        return switch (dt) {
            case "int" -> {
                int x = ((Number) a).intValue(), y = ((Number) b).intValue();
                yield op == ENode.Op.TENSOR_ADD
                        ? x + y
                        : (op == ENode.Op.TENSOR_SUB ? x - y : x * y);
            }
            case "long" -> {
                long x = ((Number) a).longValue(), y = ((Number) b).longValue();
                yield op == ENode.Op.TENSOR_ADD
                        ? x + y
                        : (op == ENode.Op.TENSOR_SUB ? x - y : x * y);
            }
            case "float" -> {
                float x = ((Number) a).floatValue(), y = ((Number) b).floatValue();
                yield op == ENode.Op.TENSOR_ADD
                        ? x + y
                        : (op == ENode.Op.TENSOR_SUB ? x - y : x * y);
            }
            case "double" -> {
                double x = ((Number) a).doubleValue(), y = ((Number) b).doubleValue();
                yield op == ENode.Op.TENSOR_ADD
                        ? x + y
                        : (op == ENode.Op.TENSOR_SUB ? x - y : x * y);
            }
            default -> null;
        };
    }
}
