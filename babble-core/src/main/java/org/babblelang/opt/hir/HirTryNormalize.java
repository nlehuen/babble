package org.babblelang.opt.hir;

import java.util.ArrayList;
import java.util.List;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirRewriter;

/**
 * Mandatory pre-emission normalization pass enforcing the JVM empty-operand-stack invariant across
 * {@link HirExpr.Try}, {@link HirExpr.While}, and {@link HirExpr.For} ({@code BIP028-D9}, {@code
 * BIP064-D5}).
 *
 * <p>On the JVM, entering an exception handler clears the operand stack, and HotSpot C1/C2 abort
 * OSR compilation ({@code COMPILE SKIPPED: OSR starts with non-empty stack}) whenever a loop header
 * / back-edge target has a non-empty operand stack. Whenever a {@link HirExpr.Try}, {@link
 * HirExpr.While}, or {@link HirExpr.For} appears inside a compound expression that would otherwise
 * leave values on the operand stack (binary RHS, call/array/overload arguments,
 * member/namespace/field assignments), this pass hoists preceding sibling expressions and the
 * try/loop-bearing operand(s) into sequential synthetic temp {@link HirVar}s in a wrapping {@link
 * HirExpr.Block}, preserving strict left-to-right evaluation order, unboxed primitive kinds, and
 * source lines.
 */
public final class HirTryNormalize {
    private HirTryNormalize() {}

    public static HirModule normalize(HirModule module) {
        int[] nextVarId = {module.nextVarId()};
        return HirRewriter.rewriteModule(
                module,
                (ownerMethodId, currentFnId, stmts) ->
                        HirRewriter.rewriteList(
                                stmts, s -> normalizeExpr(s, ownerMethodId, nextVarId)),
                defaultExpr -> normalizeExpr(defaultExpr, 0, nextVarId),
                () -> nextVarId[0]);
    }

    private static HirExpr normalizeExpr(HirExpr expr, int ownerId, int[] nextVarId) {
        if (expr == null || !containsTryOrLoop(expr)) {
            return expr;
        }
        // Bottom-up: normalize children first so inner compound expressions inside Try/If/etc. are
        // normalized.
        HirExpr cur =
                HirRewriter.rewriteChildren(
                        expr, child -> normalizeExpr(child, ownerId, nextVarId));
        return spillIfNeeded(cur, ownerId, nextVarId);
    }

    private static HirExpr spillIfNeeded(HirExpr expr, int ownerId, int[] nextVarId) {
        return switch (expr) {
            case HirExpr.Def d -> {
                if (d.var() == null && d.value() != null && containsTryOrLoop(d.value())) {
                    Spill s = new Spill(ownerId, nextVarId);
                    HirExpr valRef = s.hoist(d.value());
                    yield s.wrap(
                            new HirExpr.Def(d.name(), d.target(), null, valRef, d.meta()),
                            d.meta());
                }
                yield d;
            }
            case HirExpr.NameAssign a -> {
                if (a.operator() == null && containsTryOrLoop(a.value())) {
                    Spill s = new Spill(ownerId, nextVarId);
                    HirExpr valRef = s.hoist(a.value());
                    yield s.wrap(
                            new HirExpr.NameAssign(
                                    a.name(),
                                    null,
                                    valRef,
                                    a.targetText(),
                                    a.valueText(),
                                    a.meta()),
                            a.meta());
                }
                yield a;
            }
            case HirExpr.ThisFieldInit a -> {
                if (containsTryOrLoop(a.value())) {
                    Spill s = new Spill(ownerId, nextVarId);
                    HirExpr valRef = s.hoist(a.value());
                    yield s.wrap(
                            new HirExpr.ThisFieldInit(
                                    a.classId(), a.memberIndex(), a.memberName(), valRef, a.meta()),
                            a.meta());
                }
                yield a;
            }
            case HirExpr.ThisFieldAssign a -> {
                if (a.operator() == null && containsTryOrLoop(a.value())) {
                    Spill s = new Spill(ownerId, nextVarId);
                    HirExpr recvRef = s.hoist(a.receiver());
                    HirExpr valRef = s.hoist(a.value());
                    yield s.wrap(a.withReceiverAndValue(recvRef, valRef), a.meta());
                }
                yield a;
            }
            case HirExpr.JavaFieldAssign a -> {
                if (a.operator() == null && containsTryOrLoop(a.value())) {
                    Spill s = new Spill(ownerId, nextVarId);
                    HirExpr recvRef = a.pureStaticReceiver() ? a.receiver() : s.hoist(a.receiver());
                    HirExpr valRef = s.hoist(a.value());
                    yield s.wrap(
                            new HirExpr.JavaFieldAssign(
                                    recvRef,
                                    a.receiverText(),
                                    a.pureStaticReceiver(),
                                    a.target(),
                                    null,
                                    valRef,
                                    a.targetText(),
                                    a.valueText(),
                                    a.meta()),
                            a.meta());
                }
                yield a;
            }
            case HirExpr.DynamicFieldAssign a -> {
                if (a.operator() == null && containsTryOrLoop(a.value())) {
                    Spill s = new Spill(ownerId, nextVarId);
                    HirExpr recvRef = s.hoist(a.receiver());
                    HirExpr valRef = s.hoist(a.value());
                    yield s.wrap(
                            new HirExpr.DynamicFieldAssign(
                                    recvRef,
                                    a.receiverText(),
                                    a.memberName(),
                                    null,
                                    valRef,
                                    a.targetText(),
                                    a.valueText(),
                                    a.meta()),
                            a.meta());
                }
                yield a;
            }
            case HirExpr.Binary b -> {
                if (containsTryOrLoop(b.right())) {
                    Spill s = new Spill(ownerId, nextVarId);
                    HirExpr lRef = s.hoist(b.left());
                    HirExpr rRef = s.hoist(b.right());
                    yield s.wrap(
                            new HirExpr.Binary(
                                    b.op(), lRef, rRef, b.leftText(), b.rightText(), b.meta()),
                            b.meta());
                }
                yield b;
            }
            case HirExpr.Range r -> {
                if (containsTryOrLoop(r.end()) || (r.isEnum() && containsTryOrLoop(r.start()))) {
                    Spill s = new Spill(ownerId, nextVarId);
                    HirExpr sRef = s.hoist(r.start());
                    HirExpr eRef = s.hoist(r.end());
                    yield s.wrap(
                            new HirExpr.Range(
                                    sRef,
                                    eRef,
                                    r.inclusive(),
                                    r.elemKind(),
                                    r.stringElement(),
                                    r.enumTypeId(),
                                    r.meta()),
                            r.meta());
                }
                yield r;
            }
            case HirExpr.ArrayCreate c -> {
                int lastTry = lastTryIndex(c.args());
                if (lastTry >= 0) {
                    Spill s = new Spill(ownerId, nextVarId);
                    List<HirExpr> na = s.hoistPrefix(c.args(), lastTry);
                    yield s.wrap(
                            new HirExpr.ArrayCreate(
                                    c.kind(),
                                    c.elemKind(),
                                    c.elementType(),
                                    c.componentInternalName(),
                                    c.componentIsJavaInterface(),
                                    c.componentClass(),
                                    na,
                                    c.linearStackEligible(),
                                    c.meta()),
                            c.meta());
                }
                yield c;
            }
            case HirExpr.TensorOp to -> {
                if ((to.target() != null && containsTryOrLoop(to.target()))
                        || anyContainsTryOrLoop(to.dims())
                        || anyContainsTryOrLoop(to.args())) {
                    Spill s = new Spill(ownerId, nextVarId);
                    HirExpr nt = to.target() != null ? s.hoist(to.target()) : null;
                    List<HirExpr> nd =
                            to.dims().isEmpty()
                                    ? to.dims()
                                    : s.hoistPrefix(to.dims(), to.dims().size() - 1);
                    List<HirExpr> na =
                            to.args().isEmpty()
                                    ? to.args()
                                    : s.hoistPrefix(to.args(), to.args().size() - 1);
                    yield s.wrap(
                            new HirExpr.TensorOp(
                                    to.plan(), nt, nd, na, to.reuseFirstUnique(), to.meta()),
                            to.meta());
                }
                yield to;
            }
            case HirExpr.TensorFusedKernel fk -> {
                int lastTry = lastTryIndex(fk.inputs());
                if (lastTry >= 0) {
                    Spill s = new Spill(ownerId, nextVarId);
                    List<HirExpr> ni = s.hoistPrefix(fk.inputs(), lastTry);
                    yield s.wrap(
                            new HirExpr.TensorFusedKernel(
                                    fk.dtypeName(),
                                    fk.steps(),
                                    ni,
                                    fk.reuseFirstUnique(),
                                    fk.meta()),
                            fk.meta());
                }
                yield fk;
            }
            case HirExpr.ArrayOp op -> {
                int lastTry = lastTryIndex(op.args());
                if (lastTry >= 0) {
                    Spill s = new Spill(ownerId, nextVarId);
                    HirExpr nr = s.hoist(op.receiver());
                    List<HirExpr> na = s.hoistPrefix(op.args(), lastTry);
                    yield s.wrap(
                            new HirExpr.ArrayOp(
                                    op.kind(),
                                    nr,
                                    op.receiverText(),
                                    op.elemKind(),
                                    op.elementType(),
                                    op.arrayClass(),
                                    op.componentClass(),
                                    na,
                                    op.inBounds(),
                                    op.meta()),
                            op.meta());
                }
                yield op;
            }
            case HirExpr.SliceOp op -> {
                int lastTry = lastTryIndex(op.args());
                if (lastTry >= 0) {
                    Spill s = new Spill(ownerId, nextVarId);
                    HirExpr nr = s.hoist(op.receiver());
                    List<HirExpr> na = s.hoistPrefix(op.args(), lastTry);
                    yield s.wrap(
                            new HirExpr.SliceOp(
                                    op.kind(),
                                    nr,
                                    op.receiverText(),
                                    op.elemKind(),
                                    op.elementType(),
                                    op.arrayClass(),
                                    op.componentClass(),
                                    na,
                                    op.meta()),
                            op.meta());
                }
                yield op;
            }
            case HirExpr.CoreCollectionCall c -> {
                int lastTry = lastTryCallArgIndex(c.args());
                if (lastTry >= 0) {
                    Spill s = new Spill(ownerId, nextVarId);
                    List<HirCallArg> na = s.hoistCallArgPrefix(c.args(), lastTry);
                    yield s.wrap(
                            new HirExpr.CoreCollectionCall(c.collectionKind(), na, c.meta()),
                            c.meta());
                }
                yield c;
            }
            case HirExpr.SuperCall c -> {
                int lastTry = lastTryCallArgIndex(c.args());
                if (lastTry >= 0) {
                    Spill s = new Spill(ownerId, nextVarId);
                    List<HirCallArg> na = s.hoistCallArgPrefix(c.args(), lastTry);
                    yield s.wrap(
                            new HirExpr.SuperCall(
                                    c.thisVar(),
                                    c.ownerClassId(),
                                    c.memberName(),
                                    c.targetInfo(),
                                    c.superTypeRef(),
                                    na,
                                    c.binding(),
                                    c.callSite(),
                                    c.meta()),
                            c.meta());
                }
                yield c;
            }
            case HirExpr.SelfRecurseCall c -> {
                int lastTry = lastTryIndex(c.args());
                if (lastTry >= 0) {
                    Spill s = new Spill(ownerId, nextVarId);
                    List<HirExpr> na = s.hoistPrefix(c.args(), lastTry);
                    yield s.wrap(
                            new HirExpr.SelfRecurseCall(c.functionId(), na, c.binding(), c.meta()),
                            c.meta());
                }
                yield c;
            }
            case HirExpr.SelfTailCall c -> {
                int lastTry = lastTryCallArgIndex(c.args());
                if (lastTry >= 0) {
                    Spill s = new Spill(ownerId, nextVarId);
                    List<HirCallArg> na = s.hoistCallArgPrefix(c.args(), lastTry);
                    yield s.wrap(
                            new HirExpr.SelfTailCall(c.functionId(), na, c.binding(), c.meta()),
                            c.meta());
                }
                yield c;
            }
            case HirExpr.DirectBabbleCall c -> {
                int lastTry = lastTryIndex(c.args());
                if (lastTry >= 0) {
                    Spill s = new Spill(ownerId, nextVarId);
                    HirExpr nc = isSettledCallee(c.callee()) ? c.callee() : s.hoist(c.callee());
                    List<HirExpr> na = s.hoistPrefix(c.args(), lastTry);
                    yield s.wrap(
                            new HirExpr.DirectBabbleCall(
                                    nc,
                                    c.targetFunctionId(),
                                    c.externalTarget(),
                                    na,
                                    c.binding(),
                                    c.meta()),
                            c.meta());
                }
                yield c;
            }
            case HirExpr.DirectStaticMethodCall c -> {
                int lastTry = lastTryIndex(c.args());
                if (lastTry >= 0) {
                    Spill s = new Spill(ownerId, nextVarId);
                    HirExpr nr = s.hoist(c.receiver());
                    List<HirExpr> na = s.hoistPrefix(c.args(), lastTry);
                    yield s.wrap(
                            new HirExpr.DirectStaticMethodCall(
                                    nr,
                                    c.memberName(),
                                    c.overloadAltIndex(),
                                    c.targetFunctionId(),
                                    c.externalTarget(),
                                    na,
                                    c.binding(),
                                    c.meta()),
                            c.meta());
                }
                yield c;
            }
            case HirExpr.DirectThisMethodCall c -> {
                int lastTry = lastTryCallArgIndex(c.args());
                if (lastTry >= 0) {
                    Spill s = new Spill(ownerId, nextVarId);
                    HirExpr nr = s.hoist(c.receiver());
                    List<HirCallArg> na = s.hoistCallArgPrefix(c.args(), lastTry);
                    yield s.wrap(
                            new HirExpr.DirectThisMethodCall(
                                    nr,
                                    c.receiverText(),
                                    c.classId(),
                                    c.externalClassJvmName(),
                                    c.classTypeId(),
                                    c.memberName(),
                                    c.overloadAltIndex(),
                                    c.targetFunctionId(),
                                    c.externalSignature(),
                                    na,
                                    c.binding(),
                                    c.callSite(),
                                    c.meta()),
                            c.meta());
                }
                yield c;
            }
            case HirExpr.InterfaceCall c -> {
                int lastTry = lastTryIndex(c.args());
                if (lastTry >= 0) {
                    Spill s = new Spill(ownerId, nextVarId);
                    HirExpr nr = s.hoist(c.receiver());
                    List<HirExpr> na = s.hoistPrefix(c.args(), lastTry);
                    yield s.wrap(
                            new HirExpr.InterfaceCall(
                                    nr,
                                    c.receiverText(),
                                    c.selectorLine(),
                                    c.interfaceTypeId(),
                                    c.memberName(),
                                    c.signature(),
                                    na,
                                    c.binding(),
                                    c.meta()),
                            c.meta());
                }
                yield c;
            }
            case HirExpr.JavaConstructorCall c -> {
                int lastTry = lastTryIndex(c.args());
                if (lastTry >= 0) {
                    Spill s = new Spill(ownerId, nextVarId);
                    HirExpr nc = c.pureStaticCallee() ? c.callee() : s.hoist(c.callee());
                    List<HirExpr> na = s.hoistPrefix(c.args(), lastTry);
                    yield s.wrap(
                            new HirExpr.JavaConstructorCall(
                                    nc,
                                    c.calleeText(),
                                    c.pureStaticCallee(),
                                    c.target(),
                                    na,
                                    c.meta()),
                            c.meta());
                }
                yield c;
            }
            case HirExpr.JavaMethodCall c -> {
                int lastTry = lastTryIndex(c.args());
                if (lastTry >= 0) {
                    Spill s = new Spill(ownerId, nextVarId);
                    HirExpr nr = c.pureStaticReceiver() ? c.receiver() : s.hoist(c.receiver());
                    List<HirExpr> na = s.hoistPrefix(c.args(), lastTry);
                    yield s.wrap(
                            new HirExpr.JavaMethodCall(
                                    nr,
                                    c.receiverText(),
                                    c.selectorLine(),
                                    c.pureStaticReceiver(),
                                    c.target(),
                                    na,
                                    c.meta()),
                            c.meta());
                }
                yield c;
            }
            case HirExpr.CoreMethodCall c -> {
                int lastTry = lastTryIndex(c.args());
                if (lastTry >= 0) {
                    Spill s = new Spill(ownerId, nextVarId);
                    HirExpr nr = s.hoist(c.receiver());
                    List<HirExpr> na = s.hoistPrefix(c.args(), lastTry);
                    yield s.wrap(
                            new HirExpr.CoreMethodCall(
                                    nr,
                                    c.receiverText(),
                                    c.selectorLine(),
                                    c.coreKind(),
                                    c.memberName(),
                                    na,
                                    c.meta()),
                            c.meta());
                }
                yield c;
            }
            case HirExpr.DynamicCall c -> {
                int lastTry = lastTryCallArgIndex(c.args());
                if (lastTry >= 0) {
                    Spill s = new Spill(ownerId, nextVarId);
                    HirExpr nc = s.hoist(c.callee());
                    List<HirCallArg> na = s.hoistCallArgPrefix(c.args(), lastTry);
                    yield s.wrap(
                            new HirExpr.DynamicCall(
                                    nc,
                                    na,
                                    c.binding(),
                                    c.babbleSig(),
                                    c.callSite(),
                                    c.constructorIndex(),
                                    c.meta()),
                            c.meta());
                }
                yield c;
            }
            case HirExpr.SafeCall c -> {
                int lastTry = lastTryCallArgIndex(c.args());
                if (lastTry >= 0) {
                    Spill outerSpill = new Spill(ownerId, nextVarId);
                    HirExpr recvRef = outerSpill.hoist(c.receiver());
                    Spill innerSpill = new Spill(ownerId, nextVarId);
                    List<HirCallArg> na = innerSpill.hoistCallArgPrefix(c.args(), lastTry);
                    HirExpr safeCall =
                            new HirExpr.SafeCall(
                                    recvRef,
                                    c.receiverText(),
                                    c.memberName(),
                                    c.selectorLine(),
                                    c.selectorCheckedType(),
                                    na,
                                    c.binding(),
                                    c.babbleSig(),
                                    c.callSite(),
                                    c.meta());
                    HirExpr nonNullBranch = innerSpill.wrap(safeCall, c.meta());
                    ExprMeta condMeta =
                            new ExprMeta(
                                    c.meta().line(),
                                    PrimitiveKind.BOOL,
                                    -1,
                                    null,
                                    EffectSet.EMPTY,
                                    true,
                                    false);
                    ExprMeta nullMeta =
                            new ExprMeta(
                                    c.meta().line(),
                                    PrimitiveKind.NONE,
                                    -1,
                                    null,
                                    EffectSet.EMPTY,
                                    true,
                                    false);
                    HirExpr isNull =
                            new HirExpr.Binary(
                                    HirExpr.BinaryOp.EQ,
                                    recvRef,
                                    new HirExpr.Const(null, nullMeta),
                                    c.receiverText(),
                                    "null",
                                    condMeta);
                    HirExpr guard =
                            new HirExpr.If(
                                    isNull,
                                    new HirExpr.Const(null, nullMeta),
                                    nonNullBranch,
                                    c.meta());
                    yield outerSpill.wrap(guard, c.meta());
                }
                yield c;
            }
            case HirExpr.MakeOverloadSet m -> {
                int lastTry = lastTryIndex(m.operands());
                if (lastTry >= 0) {
                    Spill s = new Spill(ownerId, nextVarId);
                    List<HirExpr> no = s.hoistPrefix(m.operands(), lastTry);
                    yield s.wrap(new HirExpr.MakeOverloadSet(no, m.metas(), m.meta()), m.meta());
                }
                yield m;
            }
            case HirExpr.OverloadDispatch d -> {
                int lastTry = lastTryIndex(d.args());
                if (lastTry >= 0) {
                    Spill s = new Spill(ownerId, nextVarId);
                    HirExpr nc = s.hoist(d.callee());
                    List<HirExpr> na = s.hoistPrefix(d.args(), lastTry);
                    yield s.wrap(
                            new HirExpr.OverloadDispatch(
                                    nc, d.calleeText(), d.callSite(), na, d.branches(), d.meta()),
                            d.meta());
                }
                yield d;
            }
            case HirExpr.DirectNew r -> {
                int lastTry = lastTryIndex(r.args());
                if (lastTry >= 0 || containsTryOrLoop(r.classRef())) {
                    Spill s = new Spill(ownerId, nextVarId);
                    HirExpr ncr = r.classRef() != null ? s.hoist(r.classRef()) : null;
                    List<HirExpr> na = lastTry >= 0 ? s.hoistPrefix(r.args(), lastTry) : r.args();
                    yield s.wrap(r.withRefAndArgs(ncr, na), r.meta());
                }
                yield r;
            }
            case HirExpr.RecordReuse r -> {
                int lastTry = lastTryIndex(r.args());
                if (lastTry >= 0 || containsTryOrLoop(r.target())) {
                    Spill s = new Spill(ownerId, nextVarId);
                    HirExpr nt = s.hoist(r.target());
                    List<HirExpr> na = lastTry >= 0 ? s.hoistPrefix(r.args(), lastTry) : r.args();
                    yield s.wrap(
                            new HirExpr.RecordReuse(
                                    nt,
                                    r.classId(),
                                    r.classTypeId(),
                                    r.classJvmName(),
                                    r.paramKinds(),
                                    na,
                                    r.meta()),
                            r.meta());
                }
                yield r;
            }
            case HirExpr.EnumOp eo -> {
                if (eo.arg() != null && containsTryOrLoop(eo.arg())) {
                    Spill s = new Spill(ownerId, nextVarId);
                    HirExpr nr = eo.receiver() != null ? s.hoist(eo.receiver()) : null;
                    HirExpr na = s.hoist(eo.arg());
                    yield s.wrap(
                            new HirExpr.EnumOp(
                                    eo.op(),
                                    nr,
                                    na,
                                    eo.typeId(),
                                    eo.enumName(),
                                    eo.valueKind(),
                                    eo.valueJvmDesc(),
                                    eo.nothrowOp(),
                                    eo.meta()),
                            eo.meta());
                }
                yield eo;
            }
            default -> expr;
        };
    }

    private static final class Spill {
        final int ownerId;
        final int[] nextVarId;
        final List<HirVar> vars = new ArrayList<>();
        final List<HirExpr> defs = new ArrayList<>();

        Spill(int ownerId, int[] nextVarId) {
            this.ownerId = ownerId;
            this.nextVarId = nextVarId;
        }

        HirExpr hoist(HirExpr expr) {
            PrimitiveKind vk = effectiveKind(expr.meta());
            int id = nextVarId[0]++;
            String name = "$try" + id;
            HirVar var =
                    new HirVar(
                            id,
                            name,
                            VariableKind.DEFINITION,
                            ownerId,
                            vk,
                            false,
                            true,
                            false,
                            true);
            vars.add(var);
            ExprMeta spillMeta =
                    expr.meta()
                            .withKind(vk)
                            .withWideningRank(-1)
                            .withCheckedType(null)
                            .withEffects(EffectSet.EMPTY)
                            .withoutBounds();
            defs.add(
                    new HirExpr.Def(
                            name,
                            new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1),
                            var,
                            expr,
                            spillMeta));
            return new HirExpr.VarRead(var, spillMeta);
        }

        List<HirExpr> hoistPrefix(List<HirExpr> exprs, int lastIdx) {
            List<HirExpr> out = new ArrayList<>(exprs.size());
            for (int i = 0; i < exprs.size(); i++) {
                out.add(i <= lastIdx ? hoist(exprs.get(i)) : exprs.get(i));
            }
            return out;
        }

        List<HirCallArg> hoistCallArgPrefix(List<HirCallArg> args, int lastIdx) {
            List<HirCallArg> out = new ArrayList<>(args.size());
            for (int i = 0; i < args.size(); i++) {
                HirCallArg a = args.get(i);
                out.add(i <= lastIdx ? a.withValue(hoist(a.value())) : a);
            }
            return out;
        }

        HirExpr wrap(HirExpr tail, ExprMeta meta) {
            List<HirExpr> stmts = new ArrayList<>(defs.size() + 1);
            stmts.addAll(defs);
            stmts.add(tail);
            return new HirExpr.Block(stmts, false, new String[0], vars, -1, meta);
        }
    }

    private static PrimitiveKind effectiveKind(ExprMeta meta) {
        if (!meta.kind().isPrimitive()) {
            return PrimitiveKind.NONE;
        }
        int rank = meta.wideningRank();
        if (rank >= 1 && rank <= 5) {
            return switch (rank) {
                case 1 -> PrimitiveKind.SHORT;
                case 2 -> PrimitiveKind.INT;
                case 3 -> PrimitiveKind.LONG;
                case 4 -> PrimitiveKind.FLOAT;
                case 5 -> PrimitiveKind.DOUBLE;
                default -> meta.kind();
            };
        }
        return meta.kind();
    }

    private static int lastTryIndex(List<HirExpr> list) {
        for (int i = list.size() - 1; i >= 0; i--) {
            if (containsTryOrLoop(list.get(i))) {
                return i;
            }
        }
        return -1;
    }

    private static int lastTryCallArgIndex(List<HirCallArg> list) {
        for (int i = list.size() - 1; i >= 0; i--) {
            if (containsTryOrLoop(list.get(i).value())) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Whether {@code expr} contains a {@link HirExpr.Try}, {@link HirExpr.While}, or {@link
     * HirExpr.For} in the same method/initializer frame ({@code BIP028-D9}, {@code BIP064-D5}).
     */
    /**
     * Whether a direct call's callee reads the same value, and cannot fail, wherever it is
     * evaluated: a function reference, or a final name known to be defined. Such a callee needs no
     * spill ahead of the arguments ({@code BIP071-D8}).
     */
    private static boolean isSettledCallee(HirExpr callee) {
        return callee instanceof HirExpr.FunctionRef
                || (callee instanceof HirExpr.NameRead n
                        && n.finalBinding()
                        && n.definitelyDefined());
    }

    public static boolean containsTryOrLoop(HirExpr expr) {
        if (expr == null) {
            return false;
        }
        return switch (expr) {
            case HirExpr.Try ignored -> true;
            case HirExpr.While ignored -> true;
            case HirExpr.For ignored -> true;
            case HirExpr.Parallel p -> p.hasJoin() && anyContainsTryOrLoop(p.joinBody());
            case HirExpr.Const ignored -> false;
            case HirExpr.IntParseFallback ignored -> false;
            case HirExpr.CoreCollectionRef ignored -> false;
            case HirExpr.CoreExceptionRef ignored -> false;
            case HirExpr.VarRead ignored -> false;
            case HirExpr.NameRead ignored -> false;
            case HirExpr.ThisRef ignored -> false;
            case HirExpr.RecurseRef ignored -> false;
            case HirExpr.Continue ignored -> false;
            case HirExpr.FunctionRef ignored -> false;
            case HirExpr.ClassExpr ignored -> false;
            case HirExpr.InterfaceExpr ignored -> false;
            case HirExpr.EnumConstRef e -> containsTryOrLoop(e.receiver());
            case HirExpr.EnumOp e -> containsTryOrLoop(e.receiver()) || containsTryOrLoop(e.arg());
            case HirExpr.Def d -> containsTryOrLoop(d.value());
            case HirExpr.VarAssign a -> containsTryOrLoop(a.value());
            case HirExpr.NameAssign a -> containsTryOrLoop(a.value());
            case HirExpr.ThisFieldInit a -> containsTryOrLoop(a.value());
            case HirExpr.ThisFieldAssign a ->
                    containsTryOrLoop(a.receiver()) || containsTryOrLoop(a.value());
            case HirExpr.JavaFieldAssign a ->
                    containsTryOrLoop(a.receiver()) || containsTryOrLoop(a.value());
            case HirExpr.DynamicFieldAssign a ->
                    containsTryOrLoop(a.receiver()) || containsTryOrLoop(a.value());
            case HirExpr.ThisFieldGet g -> containsTryOrLoop(g.receiver());
            case HirExpr.JavaFieldGet g -> containsTryOrLoop(g.receiver());
            case HirExpr.ModuleExportGet g -> containsTryOrLoop(g.receiver());
            case HirExpr.DynamicSelect s -> containsTryOrLoop(s.receiver());
            case HirExpr.Unary u -> containsTryOrLoop(u.operand());
            case HirExpr.Binary b -> containsTryOrLoop(b.left()) || containsTryOrLoop(b.right());
            case HirExpr.Range r -> containsTryOrLoop(r.start()) || containsTryOrLoop(r.end());
            case HirExpr.Logic l -> containsTryOrLoop(l.left()) || containsTryOrLoop(l.right());
            case HirExpr.Is i -> containsTryOrLoop(i.left());
            case HirExpr.As a -> containsTryOrLoop(a.left());
            case HirExpr.NonNull n -> containsTryOrLoop(n.operand());
            case HirExpr.SpreadAdapt s -> containsTryOrLoop(s.value());
            case HirExpr.JavaSamAdapt j -> containsTryOrLoop(j.value());
            case HirExpr.TypeApply t -> containsTryOrLoop(t.inner());
            case HirExpr.Block b -> anyContainsTryOrLoop(b.statements());
            case HirExpr.If i ->
                    containsTryOrLoop(i.cond())
                            || containsTryOrLoop(i.thenBranch())
                            || containsTryOrLoop(i.elseBranch());
            case HirExpr.Match m -> matchContainsTryOrLoop(m);
            case HirExpr.Break b -> containsTryOrLoop(b.value());
            case HirExpr.Return r -> containsTryOrLoop(r.value());
            case HirExpr.Throw th -> containsTryOrLoop(th.value());
            case HirExpr.ArrayCreate c -> anyContainsTryOrLoop(c.args());
            case HirExpr.ArrayOp op ->
                    containsTryOrLoop(op.receiver()) || anyContainsTryOrLoop(op.args());
            case HirExpr.SliceOp op ->
                    containsTryOrLoop(op.receiver()) || anyContainsTryOrLoop(op.args());
            case HirExpr.TensorOp to ->
                    (to.target() != null && containsTryOrLoop(to.target()))
                            || anyContainsTryOrLoop(to.dims())
                            || anyContainsTryOrLoop(to.args());
            case HirExpr.TensorFusedKernel fk -> anyContainsTryOrLoop(fk.inputs());
            case HirExpr.CoreCollectionCall c -> anyCallArgContainsTryOrLoop(c.args());
            case HirExpr.SuperCall c -> anyCallArgContainsTryOrLoop(c.args());
            case HirExpr.SelfRecurseCall c -> anyContainsTryOrLoop(c.args());
            case HirExpr.SelfTailCall c -> anyCallArgContainsTryOrLoop(c.args());
            case HirExpr.DirectBabbleCall c ->
                    containsTryOrLoop(c.callee()) || anyContainsTryOrLoop(c.args());
            case HirExpr.DirectStaticMethodCall c ->
                    containsTryOrLoop(c.receiver()) || anyContainsTryOrLoop(c.args());
            case HirExpr.DirectThisMethodCall c ->
                    containsTryOrLoop(c.receiver()) || anyCallArgContainsTryOrLoop(c.args());
            case HirExpr.InterfaceCall c ->
                    containsTryOrLoop(c.receiver()) || anyContainsTryOrLoop(c.args());
            case HirExpr.JavaConstructorCall c ->
                    (!c.pureStaticCallee() && containsTryOrLoop(c.callee()))
                            || anyContainsTryOrLoop(c.args());
            case HirExpr.JavaMethodCall c ->
                    (!c.pureStaticReceiver() && containsTryOrLoop(c.receiver()))
                            || anyContainsTryOrLoop(c.args());
            case HirExpr.CoreMethodCall c ->
                    containsTryOrLoop(c.receiver()) || anyContainsTryOrLoop(c.args());
            case HirExpr.SafeCall c ->
                    containsTryOrLoop(c.receiver()) || anyCallArgContainsTryOrLoop(c.args());
            case HirExpr.DynamicCall c ->
                    containsTryOrLoop(c.callee()) || anyCallArgContainsTryOrLoop(c.args());
            case HirExpr.MakeOverloadSet m -> anyContainsTryOrLoop(m.operands());
            case HirExpr.OverloadSelect s -> containsTryOrLoop(s.set());
            case HirExpr.OverloadDispatch d ->
                    containsTryOrLoop(d.callee()) || anyContainsTryOrLoop(d.args());
            case HirExpr.DirectNew r ->
                    containsTryOrLoop(r.classRef()) || anyContainsTryOrLoop(r.args());
            case HirExpr.RecordReuse r ->
                    containsTryOrLoop(r.target()) || anyContainsTryOrLoop(r.args());
            case HirExpr.Move m -> containsTryOrLoop(m.operand());
            case HirExpr.Freeze f -> containsTryOrLoop(f.operand());
            case HirExpr.Literally l -> containsTryOrLoop(l.body());
            case HirExpr.Narrow n -> containsTryOrLoop(n.operand());
            case HirExpr.Convert cv -> containsTryOrLoop(cv.operand());
            case HirExpr.ProvenConvert pv -> containsTryOrLoop(pv.operand());
            case HirExpr.Widen w -> containsTryOrLoop(w.operand());
        };
    }

    private static boolean matchContainsTryOrLoop(HirExpr.Match m) {
        if (containsTryOrLoop(m.scrutinee())) {
            return true;
        }
        for (HirExpr.MatchArm arm : m.arms()) {
            if (patternContainsTryOrLoop(arm.pattern())
                    || containsTryOrLoop(arm.guard())
                    || containsTryOrLoop(arm.body())) {
                return true;
            }
        }
        return m.elseArm() != null && containsTryOrLoop(m.elseArm().body());
    }

    private static boolean patternContainsTryOrLoop(org.babblelang.ir.hir.HirPattern p) {
        if (p == null) {
            return false;
        }
        return switch (p) {
            case org.babblelang.ir.hir.HirPattern.Const ignored -> false;
            case org.babblelang.ir.hir.HirPattern.BabbleEnumConst ignored -> false;
            case org.babblelang.ir.hir.HirPattern.Wildcard ignored -> false;
            case org.babblelang.ir.hir.HirPattern.TypeTest ignored -> false;
            case org.babblelang.ir.hir.HirPattern.ValueExpr v -> containsTryOrLoop(v.expr());
            case org.babblelang.ir.hir.HirPattern.Bind b -> patternContainsTryOrLoop(b.inner());
            case org.babblelang.ir.hir.HirPattern.Or o -> {
                for (org.babblelang.ir.hir.HirPattern alt : o.alternatives()) {
                    if (patternContainsTryOrLoop(alt)) {
                        yield true;
                    }
                }
                yield false;
            }
            case org.babblelang.ir.hir.HirPattern.Relational r -> containsTryOrLoop(r.rhs());
            case org.babblelang.ir.hir.HirPattern.RangeTest r ->
                    containsTryOrLoop(r.lo())
                            || containsTryOrLoop(r.hi())
                            || containsTryOrLoop(r.step());
            case org.babblelang.ir.hir.HirPattern.Membership m -> containsTryOrLoop(m.container());
            case org.babblelang.ir.hir.HirPattern.RecordDestructure rd -> {
                for (org.babblelang.ir.hir.HirPattern fp : rd.fieldPatterns()) {
                    if (patternContainsTryOrLoop(fp)) {
                        yield true;
                    }
                }
                yield false;
            }
            case org.babblelang.ir.hir.HirPattern.SequenceDestructure sd -> {
                for (org.babblelang.ir.hir.HirPattern ep : sd.elemPatterns()) {
                    if (patternContainsTryOrLoop(ep)) {
                        yield true;
                    }
                }
                yield false;
            }
        };
    }

    private static boolean anyContainsTryOrLoop(List<HirExpr> list) {
        for (HirExpr e : list) {
            if (containsTryOrLoop(e)) {
                return true;
            }
        }
        return false;
    }

    private static boolean anyCallArgContainsTryOrLoop(List<HirCallArg> list) {
        for (HirCallArg a : list) {
            if (containsTryOrLoop(a.value())) {
                return true;
            }
        }
        return false;
    }
}
