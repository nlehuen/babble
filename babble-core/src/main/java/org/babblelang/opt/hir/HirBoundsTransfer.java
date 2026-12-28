package org.babblelang.opt.hir;

import static org.babblelang.opt.HirEffectAnalysis.isPureNothrowTerminating;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.IntBounds.CmpOp;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.CoerceOp;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirEnumInfo;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.opt.HirEffectAnalysis;
import org.babblelang.opt.hir.HirSccpPass.Eval;
import org.babblelang.opt.hir.SccpFlowState.Flow;
import org.babblelang.opt.hir.SccpLattice.Lat;
import org.babblelang.opt.hir.SccpLattice.LatState;

/**
 * Stateless {@code -O2} {@link IntBounds} and {@link HirRangeBounds} transfer functions over
 * straight-line HIR operations ({@link HirExpr.Unary}, {@link HirExpr.Binary}, {@link
 * HirExpr.Coerce}, {@link HirExpr.As}, {@link HirExpr.Intrinsic}, and integral math/range calls;
 * {@code BIP047-I2}, {@code BIP047-I3}, {@code BIP091-D5}).
 *
 * <p>Registered in {@code CoverageScopes.O2_OPTIMIZER_CLASSES} so {@code -O2}-only range transfer
 * rules are credited exclusively by {@code -O2}.
 */
final class HirBoundsTransfer {
    private HirBoundsTransfer() {}

    static IntBounds evalArithBounds(
            HirExpr.BinaryOp op, IntBounds lb, IntBounds rb, PrimitiveKind out) {
        return switch (op) {
            case ADD -> IntBounds.add(lb, rb, out);
            case SUB -> IntBounds.sub(lb, rb, out);
            case MUL -> IntBounds.mul(lb, rb, out);
            case FLOOR_DIV -> IntBounds.floorDiv(lb, rb, out);
            case MOD -> IntBounds.floorMod(lb, rb, out);
            case BIT_AND -> IntBounds.bitAnd(lb, rb, out);
            case BIT_OR -> IntBounds.bitOr(lb, rb, out);
            case BIT_XOR -> IntBounds.bitXor(lb, rb, out);
            case SHL -> IntBounds.shl(lb, rb, out);
            case SHR -> IntBounds.shr(lb, rb, out);
            case USHR -> IntBounds.ushr(lb, rb, out);
            default -> IntBounds.full(out);
        };
    }

    static HirExpr.BinaryOp compoundBinaryOp(String op) {
        if (op == null) return null;
        return switch (op) {
            case "+", "+=" -> HirExpr.BinaryOp.ADD;
            case "-", "-=" -> HirExpr.BinaryOp.SUB;
            case "*", "*=" -> HirExpr.BinaryOp.MUL;
            case "/", "/=" -> HirExpr.BinaryOp.DIV;
            case "//", "//=" -> HirExpr.BinaryOp.FLOOR_DIV;
            case "%", "%=" -> HirExpr.BinaryOp.MOD;
            case "&", "&=" -> HirExpr.BinaryOp.BIT_AND;
            case "|", "|=" -> HirExpr.BinaryOp.BIT_OR;
            case "^", "^=" -> HirExpr.BinaryOp.BIT_XOR;
            case "<<", "<<=" -> HirExpr.BinaryOp.SHL;
            case ">>", ">>=" -> HirExpr.BinaryOp.SHR;
            case ">>>", ">>>=" -> HirExpr.BinaryOp.USHR;
            default -> null;
        };
    }

    static IntBounds byteBinaryReturnBounds(LoweringTargets.ArrayOpKind kind) {
        return switch (kind) {
            case GET_U8 -> IntBounds.of(0, 255);
            case GET_I16_LE, GET_I16_BE -> IntBounds.of(-32768, 32767);
            case GET_U16_LE, GET_U16_BE -> IntBounds.of(0, 65535);
            default -> null;
        };
    }

    static IntBounds byteBinaryReturnBounds(LoweringTargets.SliceOpKind kind) {
        return switch (kind) {
            case GET_U8 -> IntBounds.of(0, 255);
            case GET_I16_LE, GET_I16_BE -> IntBounds.of(-32768, 32767);
            case GET_U16_LE, GET_U16_BE -> IntBounds.of(0, 65535);
            default -> null;
        };
    }

    static int byteWidth(LoweringTargets.ArrayOpKind kind) {
        return switch (kind) {
            case GET, SET, GET_U8 -> 1;
            case GET_I16_LE, GET_I16_BE, GET_U16_LE, GET_U16_BE, SET_I16_LE, SET_I16_BE -> 2;
            case GET_I32_LE,
                    GET_I32_BE,
                    GET_F32_LE,
                    GET_F32_BE,
                    SET_I32_LE,
                    SET_I32_BE,
                    SET_F32_LE,
                    SET_F32_BE ->
                    4;
            case GET_I64_LE,
                    GET_I64_BE,
                    GET_F64_LE,
                    GET_F64_BE,
                    SET_I64_LE,
                    SET_I64_BE,
                    SET_F64_LE,
                    SET_F64_BE ->
                    8;
            default -> 0;
        };
    }

    static int byteWidth(LoweringTargets.SliceOpKind kind) {
        return switch (kind) {
            case GET, SET, GET_U8 -> 1;
            case GET_I16_LE, GET_I16_BE, GET_U16_LE, GET_U16_BE, SET_I16_LE, SET_I16_BE -> 2;
            case GET_I32_LE,
                    GET_I32_BE,
                    GET_F32_LE,
                    GET_F32_BE,
                    SET_I32_LE,
                    SET_I32_BE,
                    SET_F32_LE,
                    SET_F32_BE ->
                    4;
            case GET_I64_LE,
                    GET_I64_BE,
                    GET_F64_LE,
                    GET_F64_BE,
                    SET_I64_LE,
                    SET_I64_BE,
                    SET_F64_LE,
                    SET_F64_BE ->
                    8;
            default -> 0;
        };
    }

    private static boolean isEndianRead(LoweringTargets.ArrayOpKind kind) {
        return switch (kind) {
            case GET_I16_LE,
                    GET_I16_BE,
                    GET_U16_LE,
                    GET_U16_BE,
                    GET_I32_LE,
                    GET_I32_BE,
                    GET_F32_LE,
                    GET_F32_BE,
                    GET_I64_LE,
                    GET_I64_BE,
                    GET_F64_LE,
                    GET_F64_BE ->
                    true;
            default -> false;
        };
    }

    /** Exact {@link IntBounds} for enum {@code .ordinal} and integral constant {@code .value}. */
    static IntBounds enumOpBounds(HirIntrinsic.EnumOp op, HirModule module) {
        HirClass cls = HirEnumOpt.findEnumClass(module, op.typeId());
        if (cls == null) {
            return null;
        }
        HirEnumInfo info = cls.enumInfo();
        int n = info.constants().size();
        if (op.op() == HirExpr.EnumOpKind.ORDINAL) {
            return IntBounds.of(0L, n - 1L);
        }
        if (op.op() == HirExpr.EnumOpKind.VALUE
                && IntBounds.isDiscreteIntegral(op.valueKind())
                && HirEnumOpt.allConstValues(info)) {
            IntBounds acc = null;
            for (HirEnumInfo.HirEnumConstant ec : info.constants()) {
                if (ec.hasConstNull()) {
                    return null;
                }
                Object v = ec.constScalarValue();
                long lv = v instanceof Character ch ? ch : ((Number) v).longValue();
                IntBounds single = IntBounds.exact(lv);
                acc = acc == null ? single : IntBounds.join(acc, single);
            }
            return acc;
        }
        return null;
    }

    static HirModule publishExportedReturnBounds(
            HirModule module, Map<Integer, IntBounds> fnReturnBounds) {
        if (module.ownExportedFunctions().isEmpty() || fnReturnBounds.isEmpty()) {
            return module;
        }
        Map<String, IntBounds> byJvmMethod = new HashMap<>();
        for (HirFunction fn : module.functions().values()) {
            IntBounds rb = fnReturnBounds.get(fn.id());
            if (rb != null && fn.jvmMethodName() != null) {
                String ownerJvm =
                        fn.lambdaOwnerJvmName() != null
                                ? fn.lambdaOwnerJvmName()
                                : module.className();
                byJvmMethod.merge(ownerJvm + "#" + fn.jvmMethodName(), rb, IntBounds::join);
            }
        }
        Map<String, LoweringTargets.ExportedFunctionTarget> newExports = null;
        for (Map.Entry<String, LoweringTargets.ExportedFunctionTarget> e :
                module.ownExportedFunctions().entrySet()) {
            LoweringTargets.ExportedFunctionTarget t = e.getValue();
            if (t.effects().isPure() && module.isOwnedExportTarget(t)) {
                IntBounds rb =
                        t.targetFunctionId() >= 0
                                ? fnReturnBounds.get(t.targetFunctionId())
                                : byJvmMethod.get(t.ownerJvmName() + "#" + t.jvmMethodName());
                if (rb != null && !rb.equals(t.returnBounds())) {
                    if (newExports == null) {
                        newExports = new LinkedHashMap<>(module.ownExportedFunctions());
                    }
                    newExports.put(e.getKey(), t.withReturnBounds(rb));
                }
            }
        }
        return newExports != null ? module.withOwnExportedFunctions(newExports) : module;
    }

    static PrimitiveKind boundedDescriptorKind(String descriptor) {
        if (descriptor == null || !descriptor.startsWith("bounded|")) {
            return null;
        }
        String payload = descriptor.substring(descriptor.lastIndexOf('|') + 1);
        return switch (payload.substring(0, payload.indexOf(':'))) {
            case "byte" -> PrimitiveKind.BYTE;
            case "short" -> PrimitiveKind.SHORT;
            case "char" -> PrimitiveKind.CHAR;
            case "int" -> PrimitiveKind.INT;
            case "long" -> PrimitiveKind.LONG;
            default -> null;
        };
    }

    /** Bounds of a {@code bounded|<display>|<base>:<lo>..<hi>;...} descriptor, else null. */
    static IntBounds boundedDescriptorBounds(String descriptor) {
        if (descriptor == null || !descriptor.startsWith("bounded|")) {
            return null;
        }
        String payload = descriptor.substring(descriptor.lastIndexOf('|') + 1);
        IntBounds out = null;
        for (String part : payload.substring(payload.indexOf(':') + 1).split(";", -1)) {
            int dots = part.indexOf("..", 1);
            IntBounds iv =
                    IntBounds.of(
                            Long.parseLong(part.substring(0, dots)),
                            Long.parseLong(part.substring(dots + 2)));
            out = out == null ? iv : IntBounds.join(out, iv);
        }
        return out;
    }

    // ---------------------------------------------------------------- straight-line expression ops

    static Eval evalRange(
            HirSccpPass.Runner r,
            HirExpr.Intrinsic in,
            HirIntrinsic.Range rng,
            Flow flow,
            boolean rewriting) {
        HirExpr oldStart = rng.start(in.args());
        HirExpr oldEnd = rng.end(in.args());
        Eval s = r.eval(oldStart, flow, rewriting);
        Eval e = r.eval(oldEnd, flow, rewriting);
        HirExpr.Intrinsic cur =
                (rewriting && (s.expr() != oldStart || e.expr() != oldEnd))
                        ? in.withArgs(List.of(s.expr(), e.expr()))
                        : in;
        if (IntBounds.isDiscreteIntegral(rng.elemKind())) {
            IntBounds loB = s.lat().boundsFor(rng.elemKind());
            IntBounds hiB = e.lat().boundsFor(rng.elemKind());
            HirRangeBounds.ArrayEndMargin endM =
                    HirRangeBounds.detectSymbolicArrayEndMargin(
                            rng.end(cur.args()), rng.inclusive(), flow.arrayLenVar);
            HirRangeBounds rb =
                    HirRangeBounds.of(
                            loB,
                            hiB,
                            rng.inclusive(),
                            null,
                            rng.elemKind(),
                            endM != null ? endM.arrVarId() : null,
                            endM != null ? endM.margin() : 0L);
            return new Eval(cur, Lat.ofRange(rb));
        }
        return new Eval(cur, Lat.BOTTOM);
    }

    static Eval evalArrayCreate(
            HirSccpPass.Runner r,
            HirExpr.Intrinsic in,
            HirIntrinsic.ArrayCreate ac,
            Flow flow,
            boolean rewriting) {
        List<HirExpr> newArgs = null;
        List<Eval> argEvals = new ArrayList<>(in.args().size());
        for (int i = 0; i < in.args().size(); i++) {
            HirExpr old = in.args().get(i);
            Eval ev = r.eval(old, flow, rewriting);
            argEvals.add(ev);
            if (rewriting && ev.expr() != old) {
                if (newArgs == null) newArgs = new ArrayList<>(in.args());
                newArgs.set(i, ev.expr());
            }
        }
        if (rewriting
                && ac.kind() == LoweringTargets.ArrayCreationKind.SIZE
                && in.args().size() == 1) {
            IntBounds sb = argEvals.get(0).lat().boundsFor(PrimitiveKind.INT);
            if (sb != null && sb.isNonNegative()) {
                HirExpr arg0 = newArgs != null ? newArgs.get(0) : in.args().get(0);
                HirExpr anchored =
                        SccpFlowState.anchorIfGuarded(arg0, in.args().get(0), flow, true);
                if (anchored != arg0) {
                    if (newArgs == null) newArgs = new ArrayList<>(in.args());
                    newArgs.set(0, anchored);
                }
            }
        }
        HirExpr.Intrinsic cur = newArgs != null ? in.withArgs(newArgs) : in;
        // After array(n) succeeds, n >= 0 is guaranteed on surviving paths.
        if (flow.reachable
                && ac.kind() == LoweringTargets.ArrayCreationKind.SIZE
                && cur.args().size() == 1) {
            HirExpr su = HirRangeBounds.unwrap(cur.args().get(0));
            if (su instanceof HirExpr.VarRead sv
                    && SccpFlowState.isTrackable(sv.var())
                    && sv.var().primitiveKind() == PrimitiveKind.INT) {
                IntBounds curB = flow.boundsOfVar(sv.var());
                IntBounds nonNeg = IntBounds.meet(curB, IntBounds.NON_NEGATIVE_INT);
                flow.putGuardedBounds(sv.var().id(), nonNeg, PrimitiveKind.INT, r.allocGuardId());
            }
        }
        return new Eval(cur, Lat.BOTTOM);
    }

    static Eval evalArrayOp(
            HirSccpPass.Runner r,
            HirExpr.Intrinsic in,
            HirIntrinsic.ArrayOp op,
            Flow flow,
            boolean rewriting) {
        Eval recv = r.eval(in.receiver(), flow, rewriting);
        int width = byteWidth(op.kind());
        boolean checkIndexed = width > 0 && !in.args().isEmpty();
        boolean checkFill = op.kind() == LoweringTargets.ArrayOpKind.FILL && in.args().size() >= 3;
        // Capture receiver length before evaluating arguments, which may reassign the array
        // variable (`a.get((a = big; 3))`, BIP032 round 20).
        Flow preArgsFlow = (checkIndexed || checkFill) ? flow.copy() : null;
        List<HirExpr> newArgs = null;
        List<Eval> argEvals = checkFill ? new ArrayList<>(in.args().size()) : null;
        boolean provenInBounds = (checkIndexed || checkFill) ? false : op.inBounds();
        for (int i = 0; i < in.args().size(); i++) {
            HirExpr old = in.args().get(i);
            Eval ev = r.eval(old, flow, rewriting);
            if (argEvals != null) {
                argEvals.add(ev);
            }
            if (rewriting && ev.expr() != old) {
                if (newArgs == null) newArgs = new ArrayList<>(in.args());
                newArgs.set(i, ev.expr());
            }
            if (checkIndexed && i == 0) {
                IntBounds idxB = ev.lat().boundsFor(PrimitiveKind.INT);
                boolean provedNow =
                        width == 1
                                ? SccpFlowState.isProvenArrayIndexInBounds(
                                        recv.expr(), ev.expr(), old, idxB, preArgsFlow, flow)
                                : SccpFlowState.isProvenMultiByteInBounds(
                                        recv.expr(),
                                        ev.expr(),
                                        old,
                                        idxB,
                                        width,
                                        preArgsFlow,
                                        flow);
                provenInBounds =
                        provedNow || (width > 1 && isEndianRead(op.kind()) && op.inBounds());
                if (rewriting && provenInBounds) {
                    HirExpr anchoredIdx = SccpFlowState.anchorIfGuarded(ev.expr(), old, flow, true);
                    if (anchoredIdx != ev.expr()) {
                        if (newArgs == null) newArgs = new ArrayList<>(in.args());
                        newArgs.set(0, anchoredIdx);
                    }
                }
            }
        }
        if (checkFill) {
            provenInBounds =
                    SccpFlowState.isProvenFillInBounds(
                            recv.expr(),
                            argEvals.get(0),
                            argEvals.get(1),
                            in.args(),
                            preArgsFlow,
                            flow);
            if (rewriting && provenInBounds) {
                for (int ai = 0; ai < 2; ai++) {
                    HirExpr curArg = argEvals.get(ai).expr();
                    HirExpr anchored =
                            SccpFlowState.anchorIfGuarded(curArg, in.args().get(ai), flow, true);
                    if (anchored != curArg) {
                        if (newArgs == null) newArgs = new ArrayList<>(in.args());
                        newArgs.set(ai, anchored);
                    }
                }
            }
        }
        List<HirExpr> args = newArgs != null ? newArgs : in.args();
        HirExpr.Intrinsic cur =
                (rewriting
                                && (recv.expr() != in.receiver()
                                        || newArgs != null
                                        || provenInBounds != op.inBounds()))
                        ? in.withOp(op.withInBounds(provenInBounds))
                                .withReceiverAndArgs(recv.expr(), args)
                        : in;
        if (op.kind() == LoweringTargets.ArrayOpKind.SIZE) {
            HirExpr ru = HirRangeBounds.unwrap(cur.receiver());
            if (ru instanceof HirExpr.VarRead vr && SccpFlowState.isTrackable(vr.var())) {
                Integer cl = flow.constArrayLen.get(vr.var().id());
                if (cl != null) {
                    Lat cLat = Lat.ofConst(cl, PrimitiveKind.INT);
                    if (rewriting
                            && cur.meta().checkedType() == null
                            && cur.meta().wideningRank() < 0
                            && isPureNothrowTerminating(cur.receiver(), r.module())) {
                        HirExpr.Const folded =
                                new HirExpr.Const(
                                        cl, ExprMeta.of(cur.meta().line(), PrimitiveKind.INT));
                        return r.commitFold(cur, folded, true);
                    }
                    return new Eval(cur, cLat);
                }
            }
            HirExpr annotated =
                    SccpFlowState.attachBounds(
                            cur, IntBounds.NON_NEGATIVE_INT, PrimitiveKind.INT, rewriting);
            return new Eval(annotated, Lat.ofBounds(IntBounds.NON_NEGATIVE_INT, PrimitiveKind.INT));
        }
        IntBounds binBounds = byteBinaryReturnBounds(op.kind());
        if (binBounds != null) {
            return new Eval(
                    SccpFlowState.attachBounds(cur, binBounds, PrimitiveKind.INT, rewriting),
                    Lat.ofBounds(binBounds, PrimitiveKind.INT));
        }
        PrimitiveKind rk = cur.meta().kind();
        if (IntBounds.isDiscreteIntegral(rk)) {
            return new Eval(cur, Lat.ofBounds(IntBounds.full(rk), rk));
        }
        return new Eval(cur, Lat.BOTTOM);
    }

    static Eval evalSliceOp(
            HirSccpPass.Runner r,
            HirExpr.Intrinsic in,
            HirIntrinsic.SliceOp op,
            Flow flow,
            boolean rewriting) {
        Eval recv = r.eval(in.receiver(), flow, rewriting);
        int width = byteWidth(op.kind());
        boolean checkIndexed = width > 0 && !in.args().isEmpty();
        Flow preArgsFlow = checkIndexed ? flow.copy() : null;
        List<HirExpr> newArgs = null;
        boolean provenInBounds = checkIndexed ? false : op.inBounds();
        for (int i = 0; i < in.args().size(); i++) {
            HirExpr old = in.args().get(i);
            Eval ev = r.eval(old, flow, rewriting);
            if (rewriting && ev.expr() != old) {
                if (newArgs == null) newArgs = new ArrayList<>(in.args());
                newArgs.set(i, ev.expr());
            }
            if (checkIndexed && i == 0) {
                IntBounds idxB = ev.lat().boundsFor(PrimitiveKind.INT);
                provenInBounds =
                        width == 1
                                ? SccpFlowState.isProvenArrayIndexInBounds(
                                        recv.expr(), ev.expr(), old, idxB, preArgsFlow, flow)
                                : SccpFlowState.isProvenMultiByteInBounds(
                                        recv.expr(),
                                        ev.expr(),
                                        old,
                                        idxB,
                                        width,
                                        preArgsFlow,
                                        flow);
                if (rewriting && provenInBounds) {
                    HirExpr anchoredIdx = SccpFlowState.anchorIfGuarded(ev.expr(), old, flow, true);
                    if (anchoredIdx != ev.expr()) {
                        if (newArgs == null) newArgs = new ArrayList<>(in.args());
                        newArgs.set(0, anchoredIdx);
                    }
                }
            }
        }
        List<HirExpr> args = newArgs != null ? newArgs : in.args();
        HirExpr.Intrinsic cur =
                (rewriting
                                && (recv.expr() != in.receiver()
                                        || newArgs != null
                                        || provenInBounds != op.inBounds()))
                        ? in.withOp(op.withInBounds(provenInBounds))
                                .withReceiverAndArgs(recv.expr(), args)
                        : in;
        if (op.kind() == LoweringTargets.SliceOpKind.SIZE) {
            HirExpr ru = HirRangeBounds.unwrap(cur.receiver());
            if (ru instanceof HirExpr.VarRead vr && SccpFlowState.isTrackable(vr.var())) {
                Integer cl = flow.constArrayLen.get(vr.var().id());
                if (cl != null) {
                    Lat cLat = Lat.ofConst(cl, PrimitiveKind.INT);
                    if (rewriting
                            && cur.meta().checkedType() == null
                            && cur.meta().wideningRank() < 0
                            && isPureNothrowTerminating(cur.receiver(), r.module())) {
                        HirExpr.Const folded =
                                new HirExpr.Const(
                                        cl, ExprMeta.of(cur.meta().line(), PrimitiveKind.INT));
                        return r.commitFold(cur, folded, true);
                    }
                    return new Eval(cur, cLat);
                }
            }
            HirExpr annotated =
                    SccpFlowState.attachBounds(
                            cur, IntBounds.NON_NEGATIVE_INT, PrimitiveKind.INT, rewriting);
            return new Eval(annotated, Lat.ofBounds(IntBounds.NON_NEGATIVE_INT, PrimitiveKind.INT));
        }
        IntBounds binBounds = byteBinaryReturnBounds(op.kind());
        if (binBounds != null) {
            return new Eval(
                    SccpFlowState.attachBounds(cur, binBounds, PrimitiveKind.INT, rewriting),
                    Lat.ofBounds(binBounds, PrimitiveKind.INT));
        }
        PrimitiveKind rk = cur.meta().kind();
        if (IntBounds.isDiscreteIntegral(rk)) {
            return new Eval(cur, Lat.ofBounds(IntBounds.full(rk), rk));
        }
        return new Eval(cur, Lat.BOTTOM);
    }

    static Eval evalUnary(HirSccpPass.Runner r, HirExpr.Unary u, Flow flow, boolean rewriting) {
        Eval op = r.eval(u.operand(), flow, rewriting);
        HirExpr.Unary cur =
                (rewriting && op.expr() != u.operand())
                        ? new HirExpr.Unary(u.op(), op.expr(), u.operandText(), u.meta())
                        : u;
        HirExpr folded = HirConstFolder.tryFoldUnary(cur);
        if (folded instanceof HirExpr.Const fc) return r.commitFold(cur, fc, rewriting);
        if (op.lat().isConst()) {
            HirExpr sFold =
                    HirConstFolder.tryFoldUnary(
                            new HirExpr.Unary(
                                    u.op(),
                                    HirSccpPass.Runner.synthConst(op.lat(), u.meta().line()),
                                    "",
                                    u.meta()));
            if (sFold instanceof HirExpr.Const fc) return r.commitPureFold(cur, fc, rewriting);
        }
        if ((u.op() == HirExpr.UnaryOp.NEGATE || u.op() == HirExpr.UnaryOp.BIT_NOT)
                && (cur.meta().kind() == PrimitiveKind.INT
                        || cur.meta().kind() == PrimitiveKind.LONG)) {
            IntBounds ob = op.lat().boundsFor(cur.operand().meta().kind());
            if (ob != null) {
                IntBounds nb =
                        u.op() == HirExpr.UnaryOp.BIT_NOT
                                ? IntBounds.bitNot(ob, cur.meta().kind())
                                : IntBounds.negate(ob, cur.meta().kind());
                HirExpr annotated =
                        SccpFlowState.attachBounds(cur, nb, cur.meta().kind(), rewriting);
                return new Eval(annotated, Lat.ofBounds(nb, cur.meta().kind()));
            }
        }
        return new Eval(cur, Lat.BOTTOM);
    }

    static Eval evalBinary(HirSccpPass.Runner r, HirExpr.Binary b, Flow flow, boolean rewriting) {
        HirModule module = r.module();
        int[] rewrites = r.rewrites();
        Eval l = r.eval(b.left(), flow, rewriting);
        Eval rhs = r.eval(b.right(), flow, rewriting);
        HirExpr.Binary cur =
                (rewriting && (l.expr() != b.left() || rhs.expr() != b.right()))
                        ? new HirExpr.Binary(
                                b.op(), l.expr(), rhs.expr(), b.leftText(), b.rightText(), b.meta())
                        : b;
        HirExpr folded = HirConstFolder.tryFoldBinary(cur, module);
        if (folded != null) {
            if (SccpConditionRefiner.endsInThrow(folded)) {
                flow.reachable = false;
                if (rewriting) {
                    rewrites[0]++;
                    return new Eval(folded, Lat.TOP);
                }
                return new Eval(cur, Lat.TOP);
            }
            if (folded instanceof HirExpr.Const fc) return r.commitFold(cur, fc, rewriting);
        }
        if (l.lat().isConst() && rhs.lat().isConst()) {
            HirExpr.Const lc =
                    new HirExpr.Const(
                            l.lat().value(),
                            b.left().meta().withKind(l.lat().kind()).withWideningRank(-1));
            HirExpr.Const rc =
                    new HirExpr.Const(
                            rhs.lat().value(),
                            b.right().meta().withKind(rhs.lat().kind()).withWideningRank(-1));
            HirExpr sFold =
                    HirConstFolder.tryFoldBinary(
                            new HirExpr.Binary(b.op(), lc, rc, "", "", b.meta()), module);
            if (sFold instanceof HirExpr.Const fc) return r.commitPureFold(cur, fc, rewriting);
        }

        PrimitiveKind lk = cur.left().meta().kind();
        PrimitiveKind rk = cur.right().meta().kind();
        if (b.op().isComparison()
                && IntBounds.isDiscreteIntegral(lk)
                && IntBounds.isDiscreteIntegral(rk)
                && (lk == PrimitiveKind.CHAR) == (rk == PrimitiveKind.CHAR)
                && cur.meta().checkedType() == null) {
            IntBounds lb = l.lat().boundsFor(lk);
            IntBounds rb = rhs.lat().boundsFor(rk);
            CmpOp cmp = SccpConditionRefiner.toCmpOp(b.op());
            Boolean res =
                    (lb != null && rb != null && cmp != null)
                            ? IntBounds.evalCmp(cmp, lb, rb)
                            : null;
            if (res != null) {
                HirExpr.Const bc =
                        new HirExpr.Const(
                                res, cur.meta().withKind(PrimitiveKind.BOOL).withWideningRank(-1));
                return r.commitPureFold(cur, bc, rewriting);
            }
            return new Eval(cur, Lat.BOTTOM);
        }

        PrimitiveKind out = cur.meta().kind();
        if ((b.op().isArithmetic() || b.op().isBitwise())
                && (out == PrimitiveKind.INT || out == PrimitiveKind.LONG)
                && IntBounds.isDiscreteIntegral(lk)
                && IntBounds.isDiscreteIntegral(rk)) {
            IntBounds lb = l.lat().boundsFor(lk);
            IntBounds rb = rhs.lat().boundsFor(rk);
            if (lb != null && rb != null) {
                boolean isDivOrMod =
                        b.op() == HirExpr.BinaryOp.FLOOR_DIV || b.op() == HirExpr.BinaryOp.MOD;
                if (isDivOrMod
                        && rb.isConstant()
                        && rb.min() == 0L
                        && isPureNothrowTerminating(cur.right(), module)) {
                    HirExpr.Const zeroC =
                            new HirExpr.Const(
                                    SccpLattice.boxedScalar(0L, out),
                                    ExprMeta.of(cur.meta().line(), out));
                    HirExpr throwFold =
                            HirConstFolder.tryFoldBinary(
                                    new HirExpr.Binary(
                                            b.op(),
                                            cur.left(),
                                            zeroC,
                                            cur.leftText(),
                                            cur.rightText(),
                                            cur.meta()),
                                    module);
                    if (throwFold != null && SccpConditionRefiner.endsInThrow(throwFold)) {
                        flow.reachable = false;
                        if (rewriting) {
                            rewrites[0]++;
                            return new Eval(throwFold, Lat.TOP);
                        }
                        return new Eval(cur, Lat.TOP);
                    }
                }
                // Range algebraic simplifications: 0 <= a < b (with b > 0) => a mod b == a, a // b
                // == 0.
                if (isDivOrMod
                        && rb.isPositive()
                        && lb.isNonNegative()
                        && lb.max() < rb.min()
                        && cur.meta().checkedType() == null
                        && cur.meta().wideningRank() < 0
                        && isPureNothrowTerminating(cur.right(), module)) {
                    if (b.op() == HirExpr.BinaryOp.MOD
                            && cur.left().meta().kind() == out
                            && cur.left().meta().wideningRank() < 0) {
                        if (rewriting) {
                            rewrites[0]++;
                            return new Eval(cur.left(), Lat.ofBounds(lb, out));
                        }
                        return new Eval(cur, Lat.ofBounds(lb, out));
                    }
                    if (b.op() == HirExpr.BinaryOp.FLOOR_DIV
                            && isPureNothrowTerminating(cur.left(), module)) {
                        HirExpr.Const zeroC =
                                new HirExpr.Const(
                                        SccpLattice.boxedScalar(0L, out),
                                        cur.meta().withWideningRank(-1));
                        return r.commitFold(cur, zeroC, rewriting);
                    }
                }
                IntBounds resB = evalArithBounds(b.op(), lb, rb, out);
                if (isDivOrMod && rb.isNonZero() && rewriting) {
                    HirExpr anchoredR =
                            SccpFlowState.anchorIfGuarded(cur.right(), b.right(), flow, true);
                    if (anchoredR != cur.right()) {
                        cur =
                                new HirExpr.Binary(
                                        cur.op(),
                                        cur.left(),
                                        anchoredR,
                                        cur.leftText(),
                                        cur.rightText(),
                                        cur.meta());
                    }
                }
                // Post-division narrowing: surviving path guarantees divisor != 0!
                if (isDivOrMod && flow.reachable) {
                    HirExpr ru = HirRangeBounds.unwrap(cur.right());
                    if (ru instanceof HirExpr.VarRead rv
                            && SccpFlowState.isTrackable(rv.var())
                            && IntBounds.isDiscreteIntegral(rv.var().primitiveKind())) {
                        IntBounds nz = flow.boundsOfVar(rv.var()).excluding(0L);
                        flow.putGuardedBounds(
                                rv.var().id(), nz, rv.var().primitiveKind(), r.allocGuardId());
                    }
                }
                if (resB == null) {
                    flow.reachable = false;
                    return new Eval(cur, Lat.TOP);
                }
                if (resB.isConstant()
                        && cur.meta().checkedType() == null
                        && cur.meta().wideningRank() < 0) {
                    HirExpr.Const c =
                            new HirExpr.Const(
                                    SccpLattice.boxedScalar(resB.min(), out),
                                    cur.meta().withWideningRank(-1));
                    return r.commitPureFold(cur, c, rewriting);
                }
                HirExpr annotated = SccpFlowState.attachBounds(cur, resB, out, rewriting);
                return new Eval(annotated, Lat.ofBounds(resB, out));
            }
        }
        return new Eval(cur, Lat.BOTTOM);
    }

    static Eval evalCoerce(HirSccpPass.Runner r, HirExpr.Coerce c, Flow flow, boolean rewriting) {
        Eval op = r.eval(c.operand(), flow, rewriting);
        return switch (c.op()) {
            case CoerceOp.Convert cv ->
                    evalConvertOp(c, cv, op, r.module(), rewriting, r.rewrites());
            case CoerceOp.ProvenConvert pv ->
                    evalProvenConvertOp(c, pv, op, r.module(), rewriting, r.rewrites());
            case CoerceOp.Widen w -> evalWidenOp(c, w, op, r.module(), rewriting, r.rewrites());
            default ->
                    new Eval(
                            rewriting && op.expr() != c.operand() ? c.withOperand(op.expr()) : c,
                            Lat.BOTTOM);
        };
    }

    static Eval evalConvertOp(
            HirExpr.Coerce c,
            CoerceOp.Convert cv,
            Eval op,
            HirModule module,
            boolean rewriting,
            int[] rewrites) {
        HirExpr.Coerce cur = (rewriting && op.expr() != c.operand()) ? c.withOperand(op.expr()) : c;
        HirExpr folded = HirIntrinsicFolder.tryFoldConvert(cur, cv);
        if (folded != null) {
            Lat lat =
                    folded instanceof HirExpr.Const fc
                            ? Lat.ofConst(fc.value(), fc.meta().kind())
                            : (IntBounds.isDiscreteIntegral(cv.targetKind())
                                            && IntBounds.isDiscreteIntegral(
                                                    cur.operand().meta().kind())
                                            && op.lat().boundsFor(cur.operand().meta().kind())
                                                    != null)
                                    ? Lat.ofBounds(
                                            IntBounds.convert(
                                                    op.lat().boundsFor(cur.operand().meta().kind()),
                                                    cur.operand().meta().kind(),
                                                    cv.targetKind()),
                                            cv.targetKind())
                                    : op.lat();
            if (rewriting) {
                rewrites[0]++;
                return new Eval(folded, lat);
            }
            return new Eval(cur, lat);
        }
        if (op.lat().isConst() && cv.targetKind().isPrimitive()) {
            HirExpr sFold =
                    HirIntrinsicFolder.tryFoldConvert(
                            cur.withOperand(
                                    new HirExpr.Const(
                                            op.lat().value(),
                                            ExprMeta.of(c.meta().line(), op.lat().kind()))),
                            cv);
            if (sFold instanceof HirExpr.Const fc) {
                Lat lat = Lat.ofConst(fc.value(), fc.meta().kind());
                if (rewriting
                        && HirEffectAnalysis.isPureNothrowTerminating(cur.operand(), module)) {
                    rewrites[0]++;
                    return new Eval(fc, lat);
                }
                return new Eval(cur, lat);
            }
        }
        if (IntBounds.isDiscreteIntegral(cv.targetKind())
                && IntBounds.isDiscreteIntegral(cur.operand().meta().kind())) {
            IntBounds ob = op.lat().boundsFor(cur.operand().meta().kind());
            if (ob != null) {
                if (cv.isChecked()
                        && cur.meta().wideningRank() < 0
                        && cur.meta().checkedType() == null
                        && ob.min() >= IntBounds.minValue(cv.targetKind())
                        && ob.max() <= IntBounds.maxValue(cv.targetKind())) {
                    IntBounds pb =
                            IntBounds.convert(ob, cur.operand().meta().kind(), cv.targetKind());
                    HirExpr.Coerce pv =
                            HirExpr.Coerce.provenConvert(
                                    cur.operand(),
                                    cv.targetKind(),
                                    cur.meta()
                                            .withEffects(EffectSet.EMPTY)
                                            .withBounds(pb)
                                            .withWideningRank(-1));
                    HirExpr foldedPv =
                            HirIntrinsicFolder.tryFoldProvenConvert(
                                    pv, (CoerceOp.ProvenConvert) pv.op());
                    HirExpr outExpr = foldedPv != null ? foldedPv : pv;
                    Lat lat = Lat.ofBounds(pb, cv.targetKind());
                    if (rewriting) {
                        rewrites[0]++;
                        return new Eval(outExpr, lat);
                    }
                    return new Eval(cur, lat);
                }
                IntBounds cb =
                        cv.isChecked()
                                ? IntBounds.meet(ob, IntBounds.full(cv.targetKind()))
                                : IntBounds.convert(
                                        ob, cur.operand().meta().kind(), cv.targetKind());
                if (cb != null) {
                    HirExpr annotated =
                            SccpFlowState.attachBounds(cur, cb, cv.targetKind(), rewriting);
                    return new Eval(annotated, Lat.ofBounds(cb, cv.targetKind()));
                }
            }
        }
        return new Eval(cur, Lat.BOTTOM);
    }

    static Eval evalProvenConvertOp(
            HirExpr.Coerce c,
            CoerceOp.ProvenConvert pv,
            Eval op,
            HirModule module,
            boolean rewriting,
            int[] rewrites) {
        HirExpr.Coerce cur = (rewriting && op.expr() != c.operand()) ? c.withOperand(op.expr()) : c;
        HirExpr folded = HirIntrinsicFolder.tryFoldProvenConvert(cur, pv);
        if (folded != null) {
            Lat lat;
            if (folded instanceof HirExpr.Const fc) {
                lat = Lat.ofConst(fc.value(), fc.meta().kind());
            } else if (IntBounds.isDiscreteIntegral(pv.targetKind())
                    && IntBounds.isDiscreteIntegral(cur.operand().meta().kind())
                    && op.lat().boundsFor(cur.operand().meta().kind()) != null) {
                lat =
                        Lat.ofBounds(
                                IntBounds.convert(
                                        op.lat().boundsFor(cur.operand().meta().kind()),
                                        cur.operand().meta().kind(),
                                        pv.targetKind()),
                                pv.targetKind());
            } else {
                lat = Lat.BOTTOM;
            }
            if (rewriting) {
                rewrites[0]++;
                return new Eval(folded, lat);
            }
            return new Eval(cur, lat);
        }
        if (op.lat().isConst()) {
            HirExpr sFold =
                    HirIntrinsicFolder.tryFoldProvenConvert(
                            cur.withOperand(
                                    new HirExpr.Const(
                                            op.lat().value(),
                                            ExprMeta.of(c.meta().line(), op.lat().kind()))),
                            pv);
            if (sFold instanceof HirExpr.Const fc) {
                Lat lat = Lat.ofConst(fc.value(), fc.meta().kind());
                if (rewriting
                        && HirEffectAnalysis.isPureNothrowTerminating(cur.operand(), module)) {
                    rewrites[0]++;
                    return new Eval(fc, lat);
                }
                return new Eval(cur, lat);
            }
        }
        if (IntBounds.isDiscreteIntegral(pv.targetKind())
                && IntBounds.isDiscreteIntegral(cur.operand().meta().kind())) {
            IntBounds ob = op.lat().boundsFor(cur.operand().meta().kind());
            if (ob != null) {
                IntBounds cb = IntBounds.convert(ob, cur.operand().meta().kind(), pv.targetKind());
                HirExpr annotated = SccpFlowState.attachBounds(cur, cb, pv.targetKind(), rewriting);
                return new Eval(annotated, Lat.ofBounds(cb, pv.targetKind()));
            }
        }
        return new Eval(cur, Lat.BOTTOM);
    }

    static Eval evalWidenOp(
            HirExpr.Coerce c,
            CoerceOp.Widen w,
            Eval op,
            HirModule module,
            boolean rewriting,
            int[] rewrites) {
        HirExpr.Coerce cur = (rewriting && op.expr() != c.operand()) ? c.withOperand(op.expr()) : c;
        HirExpr folded = HirIntrinsicFolder.tryFoldWiden(cur, w);
        if (folded != null) {
            Lat lat =
                    folded instanceof HirExpr.Const fc
                            ? Lat.ofConst(fc.value(), fc.meta().kind())
                            : op.lat();
            if (rewriting) {
                rewrites[0]++;
                return new Eval(folded, lat);
            }
            return new Eval(cur, lat);
        }
        if (op.lat().isConst()) {
            HirExpr sFold =
                    HirIntrinsicFolder.tryFoldWiden(
                            cur.withOperand(
                                    new HirExpr.Const(
                                            op.lat().value(),
                                            ExprMeta.of(c.meta().line(), op.lat().kind()))),
                            w);
            if (sFold instanceof HirExpr.Const fc) {
                Lat lat = Lat.ofConst(fc.value(), fc.meta().kind());
                if (rewriting && HirEffectAnalysis.isPureNothrowTerminating(cur, module)) {
                    rewrites[0]++;
                    return new Eval(fc, lat);
                }
                return new Eval(cur, lat);
            }
        }
        PrimitiveKind target = PrimitiveKind.ofNumericRank(w.wideningRank());
        if (IntBounds.isDiscreteIntegral(target)
                && IntBounds.isDiscreteIntegral(cur.operand().meta().kind())) {
            IntBounds ob = op.lat().boundsFor(cur.operand().meta().kind());
            if (ob != null) {
                IntBounds wb = IntBounds.convert(ob, cur.operand().meta().kind(), target);
                HirExpr annotated = SccpFlowState.attachBounds(cur, wb, target, rewriting);
                return new Eval(annotated, Lat.ofBounds(wb, target));
            }
        }
        return new Eval(cur, Lat.BOTTOM);
    }

    static Eval evalAsOp(HirExpr.As a, Eval left, boolean rewriting) {
        HirExpr.As cur =
                (rewriting && left.expr() != a.left())
                        ? new HirExpr.As(
                                left.expr(),
                                a.target(),
                                a.samTarget(),
                                a.targetDescriptor(),
                                a.meta())
                        : a;
        PrimitiveKind bk = boundedDescriptorKind(a.targetDescriptor());
        IntBounds ab = bk != null ? boundedDescriptorBounds(a.targetDescriptor()) : null;
        return new Eval(cur, ab != null ? Lat.ofBounds(ab, bk) : Lat.BOTTOM);
    }

    static Eval evalJavaMethodCall(
            HirSccpPass.Runner r,
            HirExpr.Call jm,
            HirCallTarget.JavaMethod jt,
            Flow flow,
            boolean rewriting) {
        Eval recvEval =
                jm.receiver() != null && (!jt.target().isStatic() || !jt.pureStaticReceiver())
                        ? r.eval(jm.receiver(), flow, rewriting)
                        : new Eval(jm.receiver(), Lat.BOTTOM);
        List<Eval> argEvals = new ArrayList<>(jm.args().size());
        List<HirCallArg> na = r.evalCallArgList(jm.args(), argEvals, flow, rewriting);
        HirExpr.Call call = rewriting ? jm.withReceiverAndArgs(recvEval.expr(), na) : jm;
        HirExpr folded = HirIntrinsicFolder.tryFoldJavaCall(call, r.module());
        if (folded != null) {
            Lat lat =
                    folded instanceof HirExpr.Const fc
                            ? HirSccpPass.Runner.latOfConst(fc)
                            : Lat.BOTTOM;
            if (rewriting) {
                r.rewrites()[0]++;
                return new Eval(folded, lat);
            }
            return new Eval(call, lat);
        }
        if (recvEval.lat().state() == LatState.RANGE_VAL) {
            Eval rangeRes =
                    evalRangeMethodCall(
                            call,
                            jt.target().method().getName(),
                            recvEval.lat().rangeBounds(),
                            argEvals,
                            flow,
                            r.module(),
                            rewriting,
                            r.rewrites(),
                            r.nextGuardId());
            if (rangeRes != null) return rangeRes;
        }
        Eval mathRes =
                evalIntegralMathCall(call, jt, argEvals, r.module(), rewriting, r.rewrites());
        if (mathRes != null) return mathRes;
        return r.finishIntegralMetaEval(call);
    }

    static Eval evalCoreMethodCall(
            HirSccpPass.Runner r,
            HirExpr.Call cm,
            HirCallTarget.CoreMethod ct,
            Flow flow,
            boolean rewriting) {
        Eval recvEval = r.eval(cm.receiver(), flow, rewriting);
        List<Eval> argEvals = new ArrayList<>(cm.args().size());
        List<HirCallArg> na = r.evalCallArgList(cm.args(), argEvals, flow, rewriting);
        HirExpr.Call call = rewriting ? cm.withReceiverAndArgs(recvEval.expr(), na) : cm;
        if (recvEval.lat().state() == LatState.RANGE_VAL) {
            Eval rangeRes =
                    evalRangeMethodCall(
                            call,
                            ct.memberName(),
                            recvEval.lat().rangeBounds(),
                            argEvals,
                            flow,
                            r.module(),
                            rewriting,
                            r.rewrites(),
                            r.nextGuardId());
            if (rangeRes != null) return rangeRes;
        }
        return r.finishIntegralMetaEval(call);
    }

    /**
     * Evaluates and optionally simplifies {@code java.lang.Math.abs}, {@code min}, and {@code max}
     * on integral scalars using inferred {@link IntBounds}.
     */
    static Eval evalIntegralMathCall(
            HirExpr.Call call,
            HirCallTarget.JavaMethod jm,
            List<Eval> argEvals,
            HirModule module,
            boolean rewriting,
            int[] rewrites) {
        Method m = jm.target().method();
        if (m.getDeclaringClass() != Math.class) {
            return null;
        }
        PrimitiveKind rk = call.meta().kind();
        if (rk != PrimitiveKind.INT && rk != PrimitiveKind.LONG) {
            return null;
        }
        String name = m.getName();
        boolean pureReceiver =
                jm.pureStaticReceiver()
                        || call.receiver() == null
                        || isPureNothrowTerminating(call.receiver(), module);
        if ("abs".equals(name) && argEvals.size() == 1) {
            IntBounds xb = argEvals.get(0).lat().boundsFor(rk);
            if (xb == null) return null;
            HirExpr arg0 = call.argExpr(0);
            if (pureReceiver
                    && xb.isNonNegative()
                    && call.meta().checkedType() == null
                    && call.meta().wideningRank() < 0
                    && arg0.meta().kind() == rk
                    && arg0.meta().wideningRank() < 0) {
                if (rewriting) {
                    rewrites[0]++;
                    return new Eval(arg0, Lat.ofBounds(xb, rk));
                }
                return new Eval(call, Lat.ofBounds(xb, rk));
            }
            IntBounds outBounds = IntBounds.abs(xb, rk);
            if (pureReceiver
                    && outBounds != null
                    && outBounds.isConstant()
                    && call.meta().checkedType() == null
                    && call.meta().wideningRank() < 0
                    && isPureNothrowTerminating(arg0, module)) {
                // Box each branch: a conditional of long and int promotes the int to a Long.
                Object val =
                        rk == PrimitiveKind.LONG
                                ? (Object) outBounds.min()
                                : (Object) (int) outBounds.min();
                if (rewriting) {
                    rewrites[0]++;
                    return new Eval(
                            new HirExpr.Const(val, call.meta().withBounds(outBounds)),
                            Lat.ofConst(val, rk));
                }
                return new Eval(call, Lat.ofConst(val, rk));
            }
            HirExpr annotated = SccpFlowState.attachBounds(call, outBounds, rk, rewriting);
            return new Eval(annotated, Lat.ofBounds(outBounds, rk));
        }
        if (("min".equals(name) || "max".equals(name)) && argEvals.size() == 2) {
            IntBounds ab = argEvals.get(0).lat().boundsFor(rk);
            IntBounds bb = argEvals.get(1).lat().boundsFor(rk);
            if (ab == null || bb == null) return null;
            boolean isMin = "min".equals(name);
            boolean chooseA = isMin ? ab.max() <= bb.min() : ab.min() >= bb.max();
            boolean chooseB = isMin ? bb.max() <= ab.min() : bb.min() >= ab.max();
            HirExpr arg0 = call.argExpr(0);
            HirExpr arg1 = call.argExpr(1);
            if (pureReceiver
                    && call.meta().checkedType() == null
                    && call.meta().wideningRank() < 0) {
                if (chooseA
                        && arg0.meta().kind() == rk
                        && arg0.meta().wideningRank() < 0
                        && isPureNothrowTerminating(arg1, module)) {
                    if (rewriting) {
                        rewrites[0]++;
                        return new Eval(arg0, Lat.ofBounds(ab, rk));
                    }
                    return new Eval(call, Lat.ofBounds(ab, rk));
                }
                if (chooseB
                        && arg1.meta().kind() == rk
                        && arg1.meta().wideningRank() < 0
                        && isPureNothrowTerminating(arg0, module)) {
                    if (rewriting) {
                        rewrites[0]++;
                        return new Eval(arg1, Lat.ofBounds(bb, rk));
                    }
                    return new Eval(call, Lat.ofBounds(bb, rk));
                }
            }
            IntBounds outBounds =
                    isMin
                            ? IntBounds.of(
                                    Math.min(ab.min(), bb.min()), Math.min(ab.max(), bb.max()))
                            : IntBounds.of(
                                    Math.max(ab.min(), bb.min()), Math.max(ab.max(), bb.max()));
            HirExpr annotated = SccpFlowState.attachBounds(call, outBounds, rk, rewriting);
            return new Eval(annotated, Lat.ofBounds(outBounds, rk));
        }
        return null;
    }

    static Eval evalRangeMethodCall(
            HirExpr call,
            String methodName,
            HirRangeBounds rb,
            List<Eval> argEvals,
            Flow flow,
            HirModule module,
            boolean rewriting,
            int[] rewrites,
            int[] nextGuardId) {
        if ("reversed".equals(methodName) && argEvals.isEmpty()) {
            return new Eval(call, Lat.ofRange(rb.reversed()));
        }
        if ("step".equals(methodName) && argEvals.size() == 1) {
            PrimitiveKind sk =
                    rb.elemKind() == PrimitiveKind.LONG ? PrimitiveKind.LONG : PrimitiveKind.INT;
            IntBounds sb = argEvals.get(0).lat().boundsFor(sk);
            if (sb != null && sb.max() <= 0L) {
                flow.reachable = false;
                return new Eval(call, Lat.TOP);
            }
            HirExpr su = HirRangeBounds.unwrap(argEvals.get(0).expr());
            if (flow.reachable
                    && su instanceof HirExpr.VarRead sv
                    && SccpFlowState.isTrackable(sv.var())
                    && IntBounds.isDiscreteIntegral(sv.var().primitiveKind())) {
                IntBounds pos =
                        IntBounds.meet(
                                flow.boundsOfVar(sv.var()),
                                IntBounds.positive(sv.var().primitiveKind()));
                flow.putGuardedBounds(
                        sv.var().id(), pos, sv.var().primitiveKind(), nextGuardId[0]++);
            }
            return new Eval(call, Lat.ofRange(rb.withStep(sb)));
        }
        if ("isEmpty".equals(methodName) && argEvals.isEmpty()) {
            Boolean res =
                    rb.guaranteedEmpty()
                            ? Boolean.TRUE
                            : (rb.guaranteedNonEmpty() ? Boolean.FALSE : null);
            if (res != null && call.meta().checkedType() == null) {
                HirExpr.Const bc =
                        new HirExpr.Const(
                                res, call.meta().withKind(PrimitiveKind.BOOL).withWideningRank(-1));
                Lat lat = Lat.ofConst(bc.value(), PrimitiveKind.BOOL);
                if (rewriting && isPureNothrowTerminating(call, module)) {
                    rewrites[0]++;
                    return new Eval(bc, lat);
                }
                return new Eval(call, lat);
            }
        }
        if (methodName.startsWith("contains") && argEvals.size() == 1) {
            IntBounds xb = argEvals.get(0).lat().boundsFor(rb.elemKind());
            Boolean res = rb.evalContains(xb);
            if (res != null && call.meta().checkedType() == null) {
                HirExpr.Const bc =
                        new HirExpr.Const(
                                res, call.meta().withKind(PrimitiveKind.BOOL).withWideningRank(-1));
                Lat lat = Lat.ofConst(bc.value(), PrimitiveKind.BOOL);
                if (rewriting && isPureNothrowTerminating(call, module)) {
                    rewrites[0]++;
                    return new Eval(bc, lat);
                }
                return new Eval(call, lat);
            }
        }
        PrimitiveKind rk = call.meta().kind();
        if (methodName.startsWith("start")
                && argEvals.isEmpty()
                && IntBounds.isDiscreteIntegral(rk)) {
            IntBounds sb = IntBounds.convert(rb.startBounds(), rb.elemKind(), rk);
            HirExpr annotated = SccpFlowState.attachBounds(call, sb, rk, rewriting);
            return new Eval(annotated, Lat.ofBounds(sb, rk));
        }
        if (methodName.startsWith("end")
                && argEvals.isEmpty()
                && IntBounds.isDiscreteIntegral(rk)) {
            IntBounds eb = IntBounds.convert(rb.endBounds(), rb.elemKind(), rk);
            HirExpr annotated = SccpFlowState.attachBounds(call, eb, rk, rewriting);
            return new Eval(annotated, Lat.ofBounds(eb, rk));
        }
        return null;
    }
}
