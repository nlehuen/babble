package org.babblelang.opt.hir;

import java.lang.reflect.Method;
import java.util.List;
import org.babblelang.analysis.interop.AxiomRegistry;
import org.babblelang.analysis.model.CoreRuntimeTypes;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.CoerceOp;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.opt.HirEffectAnalysis;
import org.babblelang.opt.HirRewriter;

/**
 * Shared stateless constant-folding and deforestation rules for {@link HirExpr.Coerce}, {@link
 * HirExpr.Intrinsic}, and pure core/Java intrinsic calls across {@code -O1} ({@link
 * HirEGraphSimplifyPass}, {@link HirConstClonePass}) and {@code -O2} ({@link HirSccpPass}, {@link
 * HirAeGraphPass}; {@code BIP091-D5}).
 *
 * <p>Credited under {@code Scope.OPTIMIZER} ({@code -O1}) because every rule here executes at
 * {@code -O1} as well as {@code -O2}.
 */
final class HirIntrinsicFolder {
    private HirIntrinsicFolder() {}

    /**
     * Folds explicit {@link HirExpr.Coerce} nodes ({@code Widen}, {@code Convert}, {@code
     * ProvenConvert}).
     */
    static HirExpr tryFoldCoerce(HirExpr.Coerce c) {
        return switch (c.op()) {
            case CoerceOp.Widen w -> tryFoldWiden(c, w);
            case CoerceOp.Convert cv -> tryFoldConvert(c, cv);
            case CoerceOp.ProvenConvert pv -> tryFoldProvenConvert(c, pv);
            case CoerceOp.UnboxFlagSet u -> tryFoldUnboxFlagSet(c, u);
            default -> null;
        };
    }

    private static HirExpr tryFoldUnboxFlagSet(HirExpr.Coerce c, CoerceOp.UnboxFlagSet u) {
        if (c.meta().wideningRank() >= 0 || c.meta().checkedType() != null) {
            return null;
        }
        HirExpr op = HirRewriter.unwrapTransparent(c.operand());
        if (op instanceof HirExpr.Coerce inner
                && inner.op() instanceof CoerceOp.BoxFlagSet b
                && b.flagSet().enumTypeId().equals(u.flagSet().enumTypeId())
                && inner.operand().meta().kind() == u.flagSet().storageKind()) {
            return inner.operand().withMeta(inner.operand().meta().withFlagSet(u.flagSet()));
        }
        return null;
    }

    /** Folds explicit {@link CoerceOp.Widen} on constants and lossless widening chains. */
    static HirExpr tryFoldWiden(HirExpr.Coerce c, CoerceOp.Widen w) {
        HirExpr op = HirRewriter.unwrapTransparent(c.operand());
        int rank = w.wideningRank();
        if (op instanceof HirExpr.Const cst && cst.value() instanceof Number) {
            return HirConstFolder.applyWidening(
                    cst.value(), cst.meta().kind(), c.meta().withWideningRank(rank));
        }
        PrimitiveKind target = PrimitiveKind.ofNumericRank(rank);
        if (target != PrimitiveKind.NONE
                && op.meta().kind() == target
                && hasExactPrimitiveStack(op)) {
            return op;
        }
        if (op instanceof HirExpr.Coerce inner
                && inner.op() instanceof CoerceOp.Widen iw
                && inner.operand().meta().kind().isPrimitive()) {
            int r1 = iw.wideningRank();
            if (r1 == rank || (r1 <= 3 && rank <= 3 && r1 < rank) || (r1 <= 2 && rank == 5)) {
                return HirExpr.Coerce.widen(
                        inner.operand(), Math.max(r1, rank), c.meta().withWideningRank(-1));
            }
        }
        return null;
    }

    /**
     * Folds explicit {@link CoerceOp.Convert} on constants, identity, bounds, and box/unbox chains.
     */
    static HirExpr tryFoldConvert(HirExpr.Coerce c, CoerceOp.Convert cv) {
        if (c.meta().wideningRank() >= 0 || c.meta().checkedType() != null) {
            return null;
        }
        if (cv.isChecked()) {
            return tryFoldCheckedConvert(c, cv);
        }
        HirExpr op = HirRewriter.unwrapTransparent(c.operand());
        PrimitiveKind to = cv.targetKind();
        PrimitiveKind from = op.meta().kind();
        if (from == to && hasExactPrimitiveStack(op)) {
            return op;
        }
        if (op instanceof HirExpr.Const cst) {
            Object folded = tryEvalProvenConstConvert(cst.value(), to);
            if (folded != null) {
                return new HirExpr.Const(folded, c.meta().withKind(to).withWideningRank(-1));
            }
        }
        // unbox[T](box(a)) -> a when a already has exact stack kind T
        if (op instanceof HirExpr.Coerce inner
                && inner.op() instanceof CoerceOp.Convert icv
                && !icv.isChecked()
                && icv.targetKind() == PrimitiveKind.NONE
                && to.isPrimitive()
                && inner.operand().meta().kind() == to
                && hasExactPrimitiveStack(inner.operand())) {
            return inner.operand();
        }
        return null;
    }

    private static HirExpr tryFoldCheckedConvert(HirExpr.Coerce c, CoerceOp.Convert cv) {
        HirExpr op = HirRewriter.unwrapTransparent(c.operand());
        if (op.meta().wideningRank() >= 0 || op.meta().checkedType() != null) {
            return null;
        }
        PrimitiveKind to = cv.targetKind();
        PrimitiveKind from = op.meta().kind();
        if (op instanceof HirExpr.Const cst) {
            Object foldedVal = tryEvalCheckedConstConvert(cst.value(), to);
            if (foldedVal != null) {
                return new HirExpr.Const(
                        foldedVal,
                        c.meta().withKind(to).withEffects(EffectSet.EMPTY).withWideningRank(-1));
            }
            return null;
        }
        if (IntBounds.isDiscreteIntegral(from) && IntBounds.isDiscreteIntegral(to)) {
            IntBounds ob = localIntBounds(op, 0);
            if (ob != null
                    && ob.min() >= IntBounds.minValue(to)
                    && ob.max() <= IntBounds.maxValue(to)) {
                HirExpr.Coerce pv =
                        HirExpr.Coerce.provenConvert(
                                c.operand(),
                                to,
                                c.meta()
                                        .withKind(to)
                                        .withEffects(EffectSet.EMPTY)
                                        .withWideningRank(-1));
                HirExpr simplified = tryFoldProvenConvert(pv, (CoerceOp.ProvenConvert) pv.op());
                return simplified != null ? simplified : pv;
            }
        }
        return null;
    }

    private static Object tryEvalCheckedConstConvert(Object val, PrimitiveKind to) {
        if (!IntBounds.isDiscreteIntegral(to)) {
            return null;
        }
        if (val instanceof Float || val instanceof Double) {
            if (to == PrimitiveKind.CHAR) {
                return null;
            }
            double d = ((Number) val).doubleValue();
            if (Double.isNaN(d)) {
                return null;
            }
            if (to == PrimitiveKind.LONG) {
                return (!Double.isInfinite(d) && d >= -0x1p63 && d < 0x1p63) ? (long) d : null;
            }
            double minExclusive = IntBounds.minValue(to) - 1.0;
            double maxExclusive = IntBounds.maxValue(to) + 1.0;
            return (d > minExclusive && d < maxExclusive) ? boxIntegral((long) d, to) : null;
        }
        if (val instanceof Number || val instanceof Character) {
            long l = val instanceof Character ch ? ch.charValue() : ((Number) val).longValue();
            return (l >= IntBounds.minValue(to) && l <= IntBounds.maxValue(to))
                    ? boxIntegral(l, to)
                    : null;
        }
        return null;
    }

    private static Object boxIntegral(long l, PrimitiveKind to) {
        return switch (to) {
            case BYTE -> (byte) l;
            case SHORT -> (short) l;
            case INT -> (int) l;
            case LONG -> l;
            case CHAR -> (char) l;
            default -> null;
        };
    }

    private static Object tryEvalProvenConstConvert(Object val, PrimitiveKind to) {
        if (val instanceof Number n) {
            if (HirEffectAnalysis.isNumericKind(to)) {
                return HirConstFolder.convertNumber(n, to);
            }
            if (to == PrimitiveKind.CHAR) {
                return (char) n.intValue();
            }
        } else if (val instanceof Character ch) {
            if (HirEffectAnalysis.isNumericKind(to)) {
                return HirConstFolder.convertNumber((int) ch.charValue(), to);
            }
            if (to == PrimitiveKind.CHAR) {
                return ch;
            }
        } else if (val instanceof Boolean b && to == PrimitiveKind.BOOL) {
            return b;
        }
        return null;
    }

    /**
     * Folds {@link CoerceOp.ProvenConvert} on constants, identity, sign-extension shift pairs
     * ({@code ((x << 24) >> 24) -> byte}), and lossless widening prefixes ({@code BIP064-I2}).
     */
    static HirExpr tryFoldProvenConvert(HirExpr.Coerce c, CoerceOp.ProvenConvert pv) {
        if (c.meta().wideningRank() >= 0 || c.meta().checkedType() != null) {
            return null;
        }
        HirExpr op = HirRewriter.unwrapTransparent(c.operand());
        if (op.meta().wideningRank() >= 0 || op.meta().checkedType() != null) {
            return null;
        }
        PrimitiveKind to = pv.targetKind();
        PrimitiveKind from = op.meta().kind();
        if (from == to && hasExactPrimitiveStack(op)) {
            return op;
        }
        if (op instanceof HirExpr.Const cst) {
            Object folded = tryEvalProvenConstConvert(cst.value(), to);
            if (folded != null) {
                return new HirExpr.Const(folded, c.meta().withKind(to).withWideningRank(-1));
            }
        }
        // Sign-extension shift-pair elision: ProvenConvert[byte]((x << 24) >> 24) ->
        // ProvenConvert[byte](x),
        // ProvenConvert[int]((v << 32) >> 32) -> ProvenConvert[int](v), etc.
        if ((to == PrimitiveKind.BYTE || to == PrimitiveKind.SHORT || to == PrimitiveKind.INT)
                && (from == PrimitiveKind.INT || from == PrimitiveKind.LONG)
                && op instanceof HirExpr.Binary shr
                && shr.op() == HirExpr.BinaryOp.SHR) {
            int srcBits = from == PrimitiveKind.LONG ? 64 : 32;
            int dstBits = to == PrimitiveKind.BYTE ? 8 : (to == PrimitiveKind.SHORT ? 16 : 32);
            int needed = srcBits - dstBits;
            if (needed > 0 && constShiftCount(shr.right(), srcBits) == needed) {
                HirExpr innerLeft = HirRewriter.unwrapTransparent(shr.left());
                if (innerLeft instanceof HirExpr.Binary shl
                        && shl.op() == HirExpr.BinaryOp.SHL
                        && shl.meta().kind() == from
                        && shl.meta().wideningRank() < 0
                        && shl.meta().checkedType() == null
                        && constShiftCount(shl.right(), srcBits) == needed) {
                    HirExpr raw = shl.left();
                    if (raw.meta().kind() == from
                            && raw.meta().wideningRank() < 0
                            && raw.meta().checkedType() == null) {
                        return HirExpr.Coerce.provenConvert(raw, to, c.meta().withWideningRank(-1));
                    }
                }
            }
        }
        // Lossless intermediate integral widening: ProvenConvert[to](ProvenConvert[k1](x: k0))
        if (op instanceof HirExpr.Coerce inner
                && inner.op() instanceof CoerceOp.ProvenConvert ipv
                && inner.meta().wideningRank() < 0
                && inner.meta().checkedType() == null) {
            PrimitiveKind k0 = inner.operand().meta().kind();
            PrimitiveKind k1 = ipv.targetKind();
            boolean losslessIntegral =
                    (k0 == PrimitiveKind.BYTE
                                    && (k1 == PrimitiveKind.SHORT
                                            || k1 == PrimitiveKind.INT
                                            || k1 == PrimitiveKind.LONG))
                            || ((k0 == PrimitiveKind.SHORT || k0 == PrimitiveKind.CHAR)
                                    && (k1 == PrimitiveKind.INT || k1 == PrimitiveKind.LONG))
                            || (k0 == PrimitiveKind.INT && k1 == PrimitiveKind.LONG);
            if (losslessIntegral) {
                if (k0 == to && hasExactPrimitiveStack(inner.operand())) {
                    return inner.operand();
                }
                return HirExpr.Coerce.provenConvert(
                        inner.operand(), to, c.meta().withWideningRank(-1));
            }
        }
        return null;
    }

    private static int constShiftCount(HirExpr expr, int width) {
        HirExpr u = HirRewriter.unwrapTransparent(expr);
        if (u instanceof HirExpr.Const c && c.value() instanceof Number n) {
            return width == 64 ? (int) (n.longValue() & 63L) : (n.intValue() & 31);
        }
        return -1;
    }

    static IntBounds localIntBounds(HirExpr expr, int depth) {
        if (expr == null) {
            return null;
        }
        HirExpr u = HirRewriter.unwrapTransparent(expr);
        PrimitiveKind kind = u.meta().kind();
        if (!IntBounds.isDiscreteIntegral(kind)) {
            return null;
        }
        if (u.meta().bounds() != null) {
            return u.meta().bounds();
        }
        if (depth > 8) {
            return IntBounds.full(kind);
        }
        if (u instanceof HirExpr.Const c) {
            if (c.value() instanceof Number n) {
                return IntBounds.exact(n.longValue());
            }
            if (c.value() instanceof Character ch) {
                return IntBounds.exact(ch.charValue());
            }
        }
        if (u instanceof HirExpr.Coerce c && c.meta().wideningRank() < 0) {
            if (c.op() instanceof CoerceOp.Convert cv && cv.isChecked()) {
                return IntBounds.full(kind);
            }
            if (c.op() instanceof CoerceOp.ProvenConvert
                    || c.op() instanceof CoerceOp.Convert
                    || c.op() instanceof CoerceOp.Widen) {
                PrimitiveKind sk = c.operand().meta().kind();
                if (IntBounds.isDiscreteIntegral(sk)) {
                    IntBounds ob = localIntBounds(c.operand(), depth + 1);
                    if (ob != null) {
                        return IntBounds.convert(ob, sk, kind);
                    }
                }
            }
        }
        if (u instanceof HirExpr.Binary b
                && b.meta().checkedType() == null
                && b.meta().wideningRank() < 0
                && (kind == PrimitiveKind.INT || kind == PrimitiveKind.LONG)
                && b.left().meta().kind() == kind
                && IntBounds.isDiscreteIntegral(b.right().meta().kind())) {
            IntBounds lb = localIntBounds(b.left(), depth + 1);
            IntBounds rb = localIntBounds(b.right(), depth + 1);
            if (lb != null && rb != null) {
                IntBounds res =
                        switch (b.op()) {
                            case BIT_AND -> IntBounds.bitAnd(lb, rb, kind);
                            case BIT_OR -> IntBounds.bitOr(lb, rb, kind);
                            case BIT_XOR -> IntBounds.bitXor(lb, rb, kind);
                            case SHL -> IntBounds.shl(lb, rb, kind);
                            case SHR -> IntBounds.shr(lb, rb, kind);
                            case USHR -> IntBounds.ushr(lb, rb, kind);
                            case ADD -> IntBounds.add(lb, rb, kind);
                            case SUB -> IntBounds.sub(lb, rb, kind);
                            case MOD -> IntBounds.floorMod(lb, rb, kind);
                            default -> IntBounds.full(kind);
                        };
                if (res != null) {
                    return res;
                }
            }
        }
        return IntBounds.full(kind);
    }

    private static boolean hasExactPrimitiveStack(HirExpr expr) {
        return expr instanceof HirExpr.Const
                || expr instanceof HirExpr.VarRead
                || expr instanceof HirExpr.Binary
                || expr instanceof HirExpr.Unary
                || (expr instanceof HirExpr.Coerce c
                        && (c.op() instanceof CoerceOp.Convert
                                || c.op() instanceof CoerceOp.ProvenConvert
                                || c.op() instanceof CoerceOp.Widen))
                || expr instanceof HirExpr.If;
    }

    static HirExpr tryFoldJavaCall(HirExpr.Call c, HirModule module) {
        if (!(c.target() instanceof HirCallTarget.JavaMethod jm)) {
            return null;
        }
        HirExpr rangeFolded = tryFoldRangeCall(c, jm, module);
        if (rangeFolded != null) {
            return rangeFolded;
        }
        Method m = jm.target().method();
        if (jm.target().isStatic()
                && jm.pureStaticReceiver()
                && AxiomRegistry.current().isFoldable(m)) {
            if (c.meta().checkedType() != null) {
                return null;
            }
            Class<?>[] pts = m.getParameterTypes();
            if (pts.length != c.args().size()) {
                return null;
            }
            Object[] jArgs = new Object[pts.length];
            for (int i = 0; i < pts.length; i++) {
                HirExpr arg = HirRewriter.unwrapTransparent(c.argExpr(i));
                if (!(arg instanceof HirExpr.Const ac) || !(ac.value() instanceof Number n)) {
                    return null;
                }
                if (pts[i] == double.class) jArgs[i] = n.doubleValue();
                else if (pts[i] == float.class) jArgs[i] = n.floatValue();
                else if (pts[i] == int.class) jArgs[i] = n.intValue();
                else if (pts[i] == long.class) jArgs[i] = n.longValue();
                else return null;
            }
            try {
                Object res = m.invoke(null, jArgs);
                PrimitiveKind rk = PrimitiveKind.ofJavaClass(m.getReturnType());
                if (rk != PrimitiveKind.NONE && res != null) {
                    return HirConstFolder.applyWidening(res, rk, c.meta());
                }
            } catch (Exception ignored) {
                return null;
            }
        }
        if (!jm.target().isStatic()
                && AxiomRegistry.current().isFoldable(m)
                && HirEffectAnalysis.isStringCheckedType(c.meta().checkedType())
                && c.args().isEmpty()) {
            HirExpr recv = HirRewriter.unwrapTransparent(c.receiver());
            if (!(recv instanceof HirExpr.Const rc) || !(rc.value() instanceof String s)) {
                return null;
            }
            try {
                Object res = m.invoke(s);
                if (res instanceof Integer iVal) {
                    return HirConstFolder.applyWidening(iVal, PrimitiveKind.INT, c.meta());
                }
                if (res instanceof Boolean bVal) {
                    return new HirExpr.Const(
                            bVal, c.meta().withKind(PrimitiveKind.BOOL).withWideningRank(-1));
                }
                if (res instanceof String sVal) {
                    return new HirExpr.Const(
                            sVal,
                            new ExprMeta(
                                    c.meta().line(),
                                    PrimitiveKind.NONE,
                                    -1,
                                    null,
                                    c.meta().effects(),
                                    true,
                                    true));
                }
            } catch (Exception ignored) {
                return null;
            }
        }
        return null;
    }

    /**
     * Deforests {@code .contains*}, {@code .start*}, {@code .end*}, {@code .inclusive}, and {@code
     * .isEmpty} on inline {@link HirIntrinsic.Range} expressions (including {@code .step(constPos)}
     * and {@code .reversed()}).
     */
    private static HirExpr tryFoldRangeCall(
            HirExpr.Call c, HirCallTarget.JavaMethod jm, HirModule module) {
        if (jm.target().isStatic()
                || c.meta().checkedType() != null
                || c.meta().wideningRank() >= 0) {
            return null;
        }
        Class<?> owner = jm.target().method().getDeclaringClass();
        CoreRuntimeTypes.Kind ownerKind = CoreRuntimeTypes.ofClass(owner);
        if (ownerKind == null
                || !ownerKind.isRange()
                || ownerKind == CoreRuntimeTypes.Kind.COMPARABLE_RANGE) {
            return null;
        }
        // Unwrap .reversed() and at most one .step(constPos) to reach the underlying Range.
        long stepVal = 1L;
        boolean sawStep = false;
        HirExpr cur = HirRewriter.unwrapTransparent(c.receiver());
        while (cur instanceof HirExpr.Call inner
                && inner.target() instanceof HirCallTarget.JavaMethod innerJm
                && !innerJm.target().isStatic()) {
            String iname = innerJm.target().method().getName();
            if ("reversed".equals(iname) && inner.args().isEmpty()) {
                cur = HirRewriter.unwrapTransparent(inner.receiver());
                continue;
            }
            if ("step".equals(iname) && inner.args().size() == 1 && !sawStep) {
                HirExpr sArg = HirRewriter.unwrapTransparent(inner.argExpr(0));
                if (!(sArg instanceof HirExpr.Const sc)
                        || !(sc.value() instanceof Number sn)
                        || sn.longValue() <= 0L) {
                    return null;
                }
                stepVal = sn.longValue();
                sawStep = true;
                cur = HirRewriter.unwrapTransparent(inner.receiver());
                continue;
            }
            break;
        }
        if (!(cur instanceof HirExpr.Intrinsic rngIn
                && rngIn.op() instanceof HirIntrinsic.Range rng)) {
            return null;
        }
        PrimitiveKind ek = rng.elemKind();
        if (!ek.isPrimitive()) {
            return null;
        }
        HirExpr lo = HirRewriter.unwrapTransparent(rng.start(rngIn.args()));
        HirExpr hi = HirRewriter.unwrapTransparent(rng.end(rngIn.args()));
        if (!HirEffectAnalysis.isPureNothrowTerminating(lo, module)
                || !HirEffectAnalysis.isPureNothrowTerminating(hi, module)) {
            return null;
        }
        String name = jm.target().method().getName();
        int ln = c.meta().line();
        ExprMeta boolMeta = ExprMeta.of(ln, PrimitiveKind.BOOL);
        if (c.args().isEmpty()) {
            if ("inclusive".equals(name)) {
                return new HirExpr.Const(rng.inclusive(), boolMeta);
            }
            if (("startInt".equals(name)
                            || "startLong".equals(name)
                            || "startChar".equals(name)
                            || "startDouble".equals(name))
                    && lo.meta().kind() == c.meta().kind()
                    && lo.meta().wideningRank() < 0) {
                return lo;
            }
            if (("endInt".equals(name)
                            || "endLong".equals(name)
                            || "endChar".equals(name)
                            || "endDouble".equals(name))
                    && hi.meta().kind() == c.meta().kind()
                    && hi.meta().wideningRank() < 0) {
                return hi;
            }
            if ("isEmpty".equals(name)
                    && lo instanceof HirExpr.Const lc
                    && hi instanceof HirExpr.Const hc) {
                boolean empty =
                        switch (ek) {
                            case BYTE, SHORT, INT ->
                                    rng.inclusive()
                                            ? ((Number) lc.value()).intValue()
                                                    > ((Number) hc.value()).intValue()
                                            : ((Number) lc.value()).intValue()
                                                    >= ((Number) hc.value()).intValue();
                            case LONG ->
                                    rng.inclusive()
                                            ? ((Number) lc.value()).longValue()
                                                    > ((Number) hc.value()).longValue()
                                            : ((Number) lc.value()).longValue()
                                                    >= ((Number) hc.value()).longValue();
                            case CHAR ->
                                    rng.inclusive()
                                            ? (Character) lc.value() > (Character) hc.value()
                                            : (Character) lc.value() >= (Character) hc.value();
                            case FLOAT16, BFLOAT16, FLOAT, DOUBLE -> {
                                double a = ((Number) lc.value()).doubleValue();
                                double b = ((Number) hc.value()).doubleValue();
                                yield rng.inclusive() ? !(a <= b) : !(a < b);
                            }
                            default -> false;
                        };
                return new HirExpr.Const(empty, boolMeta);
            }
            return null;
        }
        if (c.args().size() == 1
                && ("containsInt".equals(name)
                        || "containsLong".equals(name)
                        || "containsChar".equals(name))) {
            HirExpr x = HirRewriter.unwrapTransparent(c.argExpr(0));
            if (x.meta().kind() != ek
                    || x.meta().wideningRank() >= 0
                    || lo.meta().kind() != ek
                    || lo.meta().wideningRank() >= 0
                    || hi.meta().kind() != ek
                    || hi.meta().wideningRank() >= 0) {
                return null;
            }
            // Only duplicate x/lo if cheap pure leaf (Const or VarRead) so no expression is
            // duplicated!
            if (!isCheapPureLeaf(x, module)
                    || !isCheapPureLeaf(lo, module)
                    || !isCheapPureLeaf(hi, module)) {
                return null;
            }
            HirExpr loCheck = new HirExpr.Binary(HirExpr.BinaryOp.LTE, lo, x, "", "", boolMeta);
            HirExpr hiCheck =
                    new HirExpr.Binary(
                            rng.inclusive() ? HirExpr.BinaryOp.LTE : HirExpr.BinaryOp.LT,
                            x,
                            hi,
                            "",
                            "",
                            boolMeta);
            HirExpr boundsCheck =
                    new HirExpr.Logic(HirExpr.LogicOp.AND, loCheck, hiCheck, boolMeta);
            if (stepVal == 1L) {
                return boundsCheck;
            }
            // Stepped contains deforestation: lo <= x and x < hi and (x - lo) mod step == 0 (when x
            // - lo cannot overflow)
            if (ek == PrimitiveKind.INT
                    && lo instanceof HirExpr.Const lc
                    && hi instanceof HirExpr.Const hc
                    && lc.value() instanceof Number lNum
                    && hc.value() instanceof Number hNum) {
                long span = (long) hNum.intValue() - (long) lNum.intValue();
                if (span >= 0L && span <= Integer.MAX_VALUE) {
                    ExprMeta intMeta = ExprMeta.of(ln, PrimitiveKind.INT);
                    HirExpr diff = new HirExpr.Binary(HirExpr.BinaryOp.SUB, x, lo, "", "", intMeta);
                    HirExpr stepC = new HirExpr.Const((int) stepVal, intMeta);
                    HirExpr rem =
                            new HirExpr.Binary(HirExpr.BinaryOp.MOD, diff, stepC, "", "", intMeta);
                    HirExpr zero = new HirExpr.Const(0, intMeta);
                    HirExpr stepCheck =
                            new HirExpr.Binary(HirExpr.BinaryOp.EQ, rem, zero, "", "", boolMeta);
                    return new HirExpr.Logic(HirExpr.LogicOp.AND, boundsCheck, stepCheck, boolMeta);
                }
            }
            if (ek == PrimitiveKind.LONG
                    && lo instanceof HirExpr.Const lc
                    && hi instanceof HirExpr.Const hc
                    && lc.value() instanceof Number lNum
                    && hc.value() instanceof Number hNum
                    && lNum.longValue() >= 0L
                    && hNum.longValue() >= lNum.longValue()) {
                ExprMeta longMeta = ExprMeta.of(ln, PrimitiveKind.LONG);
                HirExpr diff = new HirExpr.Binary(HirExpr.BinaryOp.SUB, x, lo, "", "", longMeta);
                HirExpr stepC = new HirExpr.Const(stepVal, longMeta);
                HirExpr rem =
                        new HirExpr.Binary(HirExpr.BinaryOp.MOD, diff, stepC, "", "", longMeta);
                HirExpr zero = new HirExpr.Const(0L, longMeta);
                HirExpr stepCheck =
                        new HirExpr.Binary(HirExpr.BinaryOp.EQ, rem, zero, "", "", boolMeta);
                return new HirExpr.Logic(HirExpr.LogicOp.AND, boundsCheck, stepCheck, boolMeta);
            }
        }
        return null;
    }

    private static boolean isCheapPureLeaf(HirExpr expr, HirModule module) {
        if (expr instanceof HirExpr.Const) {
            return true;
        }
        return expr instanceof HirExpr.VarRead v
                && HirEffectAnalysis.isPureNothrowTerminating(v, module);
    }

    static Long asIntegral(HirExpr expr) {
        if (expr instanceof HirExpr.Const c && c.value() instanceof Number n) {
            if (c.meta().kind() == PrimitiveKind.INT) return (long) n.intValue();
            if (c.meta().kind() == PrimitiveKind.LONG) return n.longValue();
        }
        return null;
    }

    /**
     * Folds {@code tuple(...).size()} and {@code tuple(...).get(k)} on pure tuple literals ({@code
     * BIP059}).
     */
    static HirExpr tryFoldCoreMethodCall(HirExpr.Call c, HirModule module) {
        if (!(c.target() instanceof HirCallTarget.CoreMethod cm)
                || !"tuple".equals(cm.coreKind())
                || c.meta().checkedType() != null
                || c.meta().wideningRank() >= 0) {
            return null;
        }
        HirExpr recv = HirRewriter.unwrapTransparent(c.receiver());
        if (!(recv instanceof HirExpr.Call ccCall
                        && ccCall.target() instanceof HirCallTarget.CoreCollection cc)
                || !"tuple".equals(cc.collectionKind())) {
            return null;
        }
        List<HirCallArg> elems = ccCall.args();
        for (HirCallArg a : elems) {
            if (a.spread()) {
                return null;
            }
        }
        if ("size".equals(cm.memberName()) && c.args().isEmpty()) {
            for (HirCallArg a : elems) {
                if (!HirEffectAnalysis.isPureNothrowTerminating(a.value(), module)) {
                    return null;
                }
            }
            return new HirExpr.Const(elems.size(), c.meta().withKind(PrimitiveKind.INT));
        }
        if ("get".equals(cm.memberName()) && c.args().size() == 1) {
            Long idx = asIntegral(HirRewriter.unwrapTransparent(c.argExpr(0)));
            if (idx == null || idx < 0 || idx >= elems.size()) {
                return null;
            }
            int k = idx.intValue();
            for (int i = 0; i < elems.size(); i++) {
                if (i != k
                        && !HirEffectAnalysis.isPureNothrowTerminating(
                                elems.get(i).value(), module)) {
                    return null;
                }
            }
            HirExpr chosen = elems.get(k).value();
            PrimitiveKind targetKind = c.meta().kind();
            if (chosen.meta().kind() == targetKind && chosen.meta().wideningRank() < 0) {
                return chosen;
            }
            if (targetKind == PrimitiveKind.NONE || chosen.meta().kind() == PrimitiveKind.NONE) {
                return HirExpr.Coerce.convert(chosen, targetKind, c.meta());
            }
        }
        return null;
    }

    /** Folds {@link HirExpr.Intrinsic} nodes when constant-evaluable ({@code BIP091-D5}). */
    static HirExpr tryFoldIntrinsic(HirExpr.Intrinsic in, HirModule module) {
        if (in.op() instanceof HirIntrinsic.EnumOp eo) {
            return HirEnumOpt.tryFoldEnumOp(in, eo, module);
        }
        if (in.op() instanceof HirIntrinsic.FlagSetOp fo) {
            return tryFoldFlagSetOp(in, fo, module);
        }
        return null;
    }

    static HirExpr tryFoldFlagSetOp(
            HirExpr.Intrinsic in, HirIntrinsic.FlagSetOp fo, HirModule module) {
        if (in.meta().wideningRank() >= 0 || in.meta().checkedType() != null) {
            return null;
        }
        org.babblelang.ir.hir.HirFlagSetMeta fs = fo.flagSet();
        boolean wide = fs.isWide();
        return switch (fo.kind()) {
            case ENUM_BIT -> {
                HirExpr r =
                        in.receiver() != null ? HirRewriter.unwrapTransparent(in.receiver()) : null;
                if (r instanceof HirExpr.EnumConstRef ecr
                        && HirEnumOpt.isPureEnumRef(ecr, module)) {
                    int ord = ecr.ordinal();
                    if (ord >= 0 && ord < fs.constantCount()) {
                        long bit = fs.bitOfOrdinal(ord);
                        Object v = wide ? Long.valueOf(bit) : (Object) Integer.valueOf((int) bit);
                        yield new HirExpr.Const(v, in.meta().withFlagSet(fs));
                    }
                }
                yield null;
            }
            case BITS -> {
                HirExpr r =
                        in.receiver() != null ? HirRewriter.unwrapTransparent(in.receiver()) : null;
                if (r instanceof HirExpr.Const cst && cst.value() instanceof Number n) {
                    Object v =
                            wide
                                    ? Long.valueOf(n.longValue())
                                    : (Object) Integer.valueOf(n.intValue());
                    yield new HirExpr.Const(v, in.meta().withFlagSet(null));
                }
                yield null;
            }
            case SIZE -> {
                HirExpr r =
                        in.receiver() != null ? HirRewriter.unwrapTransparent(in.receiver()) : null;
                if (r instanceof HirExpr.Const cst && cst.value() instanceof Number n) {
                    int cnt = wide ? Long.bitCount(n.longValue()) : Integer.bitCount(n.intValue());
                    yield new HirExpr.Const(cnt, in.meta());
                }
                yield null;
            }
            case FROM_BITS_TRUNCATING -> {
                if (in.args().size() == 1
                        && HirRewriter.unwrapTransparent(in.args().get(0))
                                instanceof HirExpr.Const cst
                        && cst.value() instanceof Number n) {
                    if (wide) {
                        yield new HirExpr.Const(
                                n.longValue() & fs.allMask(), in.meta().withFlagSet(fs));
                    }
                    yield new HirExpr.Const(
                            n.intValue() & fs.intAllMask(), in.meta().withFlagSet(fs));
                }
                yield null;
            }
            case FROM_BITS -> {
                if (in.args().size() == 1
                        && HirRewriter.unwrapTransparent(in.args().get(0))
                                instanceof HirExpr.Const cst
                        && cst.value() instanceof Number n) {
                    long masked =
                            wide
                                    ? (n.longValue() & ~fs.allMask())
                                    : ((n.intValue() & 0xFFFF_FFFFL) & ~fs.allMask());
                    if (masked != 0L) {
                        yield new HirExpr.Const(null, in.meta());
                    }
                }
                yield null;
            }
            case TO_STRING -> {
                HirExpr r =
                        in.receiver() != null ? HirRewriter.unwrapTransparent(in.receiver()) : null;
                if (r instanceof HirExpr.Const cst && cst.value() instanceof Number n) {
                    long raw = wide ? n.longValue() : (n.intValue() & 0xFFFF_FFFFL);
                    yield new HirExpr.Const(fs.formatBits(raw), in.meta());
                }
                yield null;
            }
            case HASH_CODE -> {
                HirExpr r =
                        in.receiver() != null ? HirRewriter.unwrapTransparent(in.receiver()) : null;
                if (r instanceof HirExpr.Const cst && cst.value() instanceof Number n) {
                    int h = wide ? Long.hashCode(n.longValue()) : Integer.hashCode(n.intValue());
                    yield new HirExpr.Const(h, in.meta());
                }
                yield null;
            }
        };
    }
}
