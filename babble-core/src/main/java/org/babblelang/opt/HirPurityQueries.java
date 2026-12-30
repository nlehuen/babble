package org.babblelang.opt;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import org.babblelang.analysis.interop.AxiomRegistry;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.effects.Effect;
import org.babblelang.ir.hir.AnnotationOp;
import org.babblelang.ir.hir.CoerceOp;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFieldTarget;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirLoweringRules;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirPattern;
import org.babblelang.ir.hir.HirVar;

/**
 * Stateless purity, determinism, algebraic-property, modified-variable, and module-prefix queries
 * over {@link HirExpr} and {@link HirModule} ({@code BIP091-D3}, {@code BIP096-I6}).
 */
final class HirPurityQueries {
    private HirPurityQueries() {}

    static boolean isNumericKind(PrimitiveKind kind) {
        return kind.isNumeric();
    }

    static boolean isIntegralKind(PrimitiveKind kind) {
        return kind == PrimitiveKind.INT || kind == PrimitiveKind.LONG;
    }

    static boolean canLowerComparison(HirExpr.Binary b) {
        return HirLoweringRules.canLowerComparison(b);
    }

    private static boolean isFoldableJava(Method m) {
        return AxiomRegistry.current().isFoldable(m);
    }

    private static boolean isWhitelistedIdempotentJava(Method m) {
        return AxiomRegistry.current().isIdempotent(m);
    }

    static boolean isStringCheckedType(String checkedType) {
        return checkedType == null
                || "string|string|".equals(checkedType)
                || "string".equals(checkedType);
    }

    static boolean isPureNothrowTerminating(HirExpr expr, HirModule module) {
        return isPureNothrowTerminating(expr, module, new HashSet<>());
    }

    private static boolean isPureNothrowTerminating(
            HirExpr expr, HirModule module, Set<Integer> visitingFns) {
        if (expr == null) {
            return true;
        }
        if (expr.meta().checkedType() != null) {
            return false;
        }
        return switch (expr) {
            case HirExpr.Const ignored -> true;
            case HirExpr.EnumConstRef e ->
                    e.receiver() == null
                            || isPureNothrowTerminating(e.receiver(), module, visitingFns);
            case HirExpr.Intrinsic in ->
                    in.op().isPureNothrowSelf()
                            && (in.receiver() == null
                                    || isPureNothrowTerminating(in.receiver(), module, visitingFns))
                            && allPureNothrowTerminating(in.args(), module, visitingFns);
            case HirExpr.CoreCollectionRef ignored -> true;
            case HirExpr.CoreExceptionRef ignored -> true;
            case HirExpr.FunctionRef ignored -> true;
            case HirExpr.VarRead v -> !v.var().mayBeUndefined() || v.var().definitelyDefined();
            case HirExpr.NameRead nr -> nr.finalBinding() && nr.definitelyDefined();
            case HirExpr.ThisRef t ->
                    t.var() != null && (!t.var().mayBeUndefined() || t.var().definitelyDefined());
            case HirExpr.Unary u -> {
                if (!isPureNothrowTerminating(u.operand(), module, visitingFns)) {
                    yield false;
                }
                if (u.op() == HirExpr.UnaryOp.NOT) {
                    yield true;
                }
                yield u.meta().kind().isPrimitive() && isNumericKind(u.operand().meta().kind());
            }
            case HirExpr.Binary b -> {
                if (!isPureNothrowTerminating(b.left(), module, visitingFns)
                        || !isPureNothrowTerminating(b.right(), module, visitingFns)) {
                    yield false;
                }
                if (b.op().isComparison()) {
                    yield canLowerComparison(b)
                            || ((b.op() == HirExpr.BinaryOp.EQ || b.op() == HirExpr.BinaryOp.NEQ)
                                    && ((b.left().meta().stringType()
                                                    && b.right().meta().stringType())
                                            || HirEffectAnalysis.isNullConst(b.left())
                                            || HirEffectAnalysis.isNullConst(b.right())
                                            || HirLoweringRules.isRefEnumComparison(b)));
                }
                if (b.op() == HirExpr.BinaryOp.MOD || b.op() == HirExpr.BinaryOp.FLOOR_DIV) {
                    yield b.meta().kind().isPrimitive()
                            && isNumericKind(b.left().meta().kind())
                            && isNumericKind(b.right().meta().kind())
                            && HirEffectAnalysis.isProvenNonZeroInteger(b.right());
                }
                if (b.meta().kind().isPrimitive()
                        && isNumericKind(b.left().meta().kind())
                        && isNumericKind(b.right().meta().kind())) {
                    yield true;
                }
                if (b.op().isBitwise()
                        && !b.op().isShift()
                        && b.meta().kind() == PrimitiveKind.BOOL
                        && b.left().meta().kind() == PrimitiveKind.BOOL
                        && b.right().meta().kind() == PrimitiveKind.BOOL) {
                    yield true;
                }
                yield b.op() == HirExpr.BinaryOp.ADD
                        && b.left().meta().stringType()
                        && b.right().meta().stringType();
            }
            case HirExpr.Logic l ->
                    isPureNothrowTerminating(l.left(), module, visitingFns)
                            && isPureNothrowTerminating(l.right(), module, visitingFns);
            case HirExpr.Block b ->
                    !b.opensNamespaceScope() && isPureLocalBlock(b, Set.of(), module, visitingFns);
            case HirExpr.For f ->
                    f.countedRange() != null
                            && isPureForWithLocals(f, Set.of(), module, visitingFns);
            case HirExpr.If i ->
                    isPureNothrowTerminating(i.cond(), module, visitingFns)
                            && isPureNothrowTerminating(i.thenBranch(), module, visitingFns)
                            && (i.elseBranch() == null
                                    || isPureNothrowTerminating(
                                            i.elseBranch(), module, visitingFns));
            case HirExpr.Match m -> isMatchPureNothrowTerminating(m, module, visitingFns);
            case HirExpr.Try t -> isTryPureNothrowTerminating(t, Set.of(), module, visitingFns);
            case HirExpr.Parallel p -> {
                boolean ok = true;
                for (HirExpr.ParallelBranch br : p.branches()) {
                    if (!isPureNothrowTerminating(br.value(), module, visitingFns)) {
                        ok = false;
                        break;
                    }
                }
                yield ok
                        && (!p.hasJoin()
                                || allPureNothrowTerminating(p.joinBody(), module, visitingFns));
            }
            case HirExpr.Throw ignored -> false;
            case HirExpr.As a ->
                    a.targetDescriptor() == null
                            && a.samTarget() == null
                            && isPureNothrowTerminating(a.left(), module, visitingFns);
            case HirExpr.Annotation a -> isPureNothrowTerminating(a.operand(), module, visitingFns);
            case HirExpr.Coerce c ->
                    switch (c.op()) {
                        case CoerceOp.Convert cv -> {
                            if (cv.isChecked()) {
                                yield false;
                            }
                            PrimitiveKind from = c.operand().meta().kind();
                            PrimitiveKind to = cv.targetKind();
                            boolean safe =
                                    from == to
                                            || to == PrimitiveKind.NONE
                                            || (from.isPrimitive() && to.isPrimitive());
                            yield safe
                                    && isPureNothrowTerminating(c.operand(), module, visitingFns);
                        }
                        case CoerceOp.ProvenConvert ignored ->
                                isPureNothrowTerminating(c.operand(), module, visitingFns);
                        case CoerceOp.Widen ignored ->
                                c.operand().meta().kind().isPrimitive()
                                        && isPureNothrowTerminating(
                                                c.operand(), module, visitingFns);
                        case CoerceOp.BoxFlagSet ignored ->
                                isPureNothrowTerminating(c.operand(), module, visitingFns);
                        case CoerceOp.UnboxFlagSet ignored ->
                                c.operand().meta().nonNull()
                                        && isPureNothrowTerminating(
                                                c.operand(), module, visitingFns);
                        case CoerceOp.NonNull ignored -> false;
                        case CoerceOp.SpreadAdapt ignored -> false;
                        case CoerceOp.JavaSamAdapt ignored -> false;
                    };
            case HirExpr.MakeOverloadSet m ->
                    allPureNothrowTerminating(m.operands(), module, visitingFns);
            case HirExpr.OverloadSelect s ->
                    s.exactSet() && isPureNothrowTerminating(s.set(), module, visitingFns);
            case HirExpr.FieldGet g ->
                    switch (g.target()) {
                        case HirFieldTarget.ModuleExport me ->
                                me.target().definitelyInitialized()
                                        && isPureNothrowTerminating(
                                                g.receiver(), module, visitingFns);
                        case HirFieldTarget.ThisField tf -> {
                            if (tf.receiverText() == null) {
                                if (tf.classId() < 0 || tf.memberIndex() < 0) {
                                    yield false;
                                }
                                HirClass cls = module.clazz(tf.classId());
                                yield cls != null
                                        && tf.immutableField()
                                        && tf.definitelyDefined()
                                        && (cls.allDefFieldsFinalSafe()
                                                || tf.memberIndex() >= cls.primDefBits().length
                                                || cls.primDefBits()[tf.memberIndex()] < 0)
                                        && isPureNothrowTerminating(
                                                g.receiver(), module, visitingFns);
                            }
                            yield tf.immutableField()
                                    && tf.definitelyDefined()
                                    && isPureNothrowTerminating(g.receiver(), module, visitingFns)
                                    && (g.receiver() instanceof HirExpr.ThisRef
                                            || g.receiver() instanceof HirExpr.DirectNew
                                            || g.receiver() instanceof HirExpr.VarRead
                                            || isNarrowAnnotation(g.receiver()));
                        }
                        default -> false;
                    };
            case HirExpr.Call c -> isCallPureNothrowTerminating(c, module, visitingFns);
            // An opaque barrier where it stands (BIP048-D5), but transparent in the body of a
            // callee whose summary is being computed: it does not taint its callers (BIP048-D4).
            case HirExpr.Literally l ->
                    !visitingFns.isEmpty()
                            && isPureNothrowTerminating(l.body(), module, visitingFns);
            case HirExpr.DirectNew r -> {
                if (!r.valueType()) {
                    yield false;
                }
                if (!r.plainRecord() || (r.binding() != null && r.binding().hasOmitted())) {
                    EffectSet fx = r.meta().effects();
                    if (!fx.isPure() || !fx.isNothrow() || !fx.terminating()) {
                        yield false;
                    }
                }
                boolean classRefOk =
                        isPureNothrowTerminating(r.classRef(), module, visitingFns)
                                || (r.classRef() instanceof HirExpr.NameRead nr
                                        && isDefinitelyInitializedTopLevelBinding(
                                                nr.name(), module));
                yield classRefOk && allPureNothrowTerminating(r.args(), module, visitingFns);
            }
            default -> false;
        };
    }

    private static boolean isCallPureNothrowTerminating(
            HirExpr.Call c, HirModule module, Set<Integer> visitingFns) {
        return switch (c.target()) {
            case HirCallTarget.DirectBabble db -> {
                boolean calleeOk =
                        isPureNothrowTerminating(c.receiver(), module, visitingFns)
                                || (c.receiver() instanceof HirExpr.NameRead nr
                                        && isDefinitelyInitializedTopLevelFn(nr.name(), module));
                if (!calleeOk || !allPureNothrowTerminating(c.argExprs(), module, visitingFns)) {
                    yield false;
                }
                if (db.externalTarget() != null) {
                    LoweringTargets.ExportedFunctionTarget ext = db.externalTarget();
                    EffectSet callFx = c.meta().effects();
                    EffectSet fnFx = ext.effects();
                    boolean trustedExt =
                            fnFx != null
                                    && !HirEffectAnalysis.hasCallableSignatureOrArg(ext, c.args());
                    yield !ext.hasMutParam()
                            && (trustedExt
                                    ? (fnFx.isPure() && fnFx.isNothrow() && fnFx.terminating())
                                    : (callFx.isPure()
                                            && callFx.isNothrow()
                                            && callFx.terminating()
                                            && (fnFx == null
                                                    || (fnFx.isPure()
                                                            && fnFx.isNothrow()
                                                            && fnFx.terminating()))));
                }
                HirFunction fn = module.function(db.targetFunctionId());
                yield fn != null
                        && isCallSitePure(fn, c.meta().effects())
                        && isFunctionPureNothrowTerminating(
                                fn, c.meta().effects(), module, visitingFns);
            }
            case HirCallTarget.DirectStaticMethod ds -> {
                if (!isPureNothrowTerminating(c.receiver(), module, visitingFns)
                        || !allPureNothrowTerminating(c.argExprs(), module, visitingFns)) {
                    yield false;
                }
                if (ds.externalTarget() != null) {
                    LoweringTargets.ExportedFunctionTarget ext = ds.externalTarget();
                    EffectSet callFx = c.meta().effects();
                    EffectSet fnFx = ext.effects();
                    boolean trustedExt =
                            fnFx != null
                                    && !HirEffectAnalysis.hasCallableSignatureOrArg(ext, c.args());
                    yield !ext.hasMutParam()
                            && (trustedExt
                                    ? (fnFx.isPure() && fnFx.isNothrow() && fnFx.terminating())
                                    : (callFx.isPure()
                                            && callFx.isNothrow()
                                            && callFx.terminating()
                                            && (fnFx == null
                                                    || (fnFx.isPure()
                                                            && fnFx.isNothrow()
                                                            && fnFx.terminating()))));
                }
                if (!(c.receiver() instanceof HirExpr.NameRead nr
                        && nr.finalBinding()
                        && nr.definitelyDefined())) {
                    yield false;
                }
                HirFunction fn = module.function(ds.targetFunctionId());
                yield fn != null
                        && isCallSitePure(fn, c.meta().effects())
                        && isFunctionPureNothrowTerminating(
                                fn, c.meta().effects(), module, visitingFns);
            }
            case HirCallTarget.JavaMethod jm -> {
                boolean constNonNullRecv = false;
                if (jm.target().isStatic()) {
                    if (!jm.pureStaticReceiver()
                            && !isPureNothrowTerminating(c.receiver(), module, visitingFns)) {
                        yield false;
                    }
                    constNonNullRecv = true;
                } else {
                    constNonNullRecv =
                            c.receiver() instanceof HirExpr.Const rc && rc.value() != null;
                    if (!constNonNullRecv
                            && (!HirEffectAnalysis.isNonNull(c.receiver())
                                    || !isPureNothrowTerminating(
                                            c.receiver(), module, visitingFns))) {
                        yield false;
                    }
                }
                List<HirExpr> argExprs = c.argExprs();
                if (!allPureNothrowTerminating(argExprs, module, visitingFns)) {
                    yield false;
                }
                Method m = jm.target().method();
                if (constNonNullRecv && isFoldableJava(m)) {
                    yield true;
                }
                EffectSet fx = c.meta().effects();
                yield fx.isPure()
                        && !fx.mutThis()
                        && fx.isNothrow()
                        && fx.terminating()
                        && allArgsPrimitiveOrImmutable(argExprs);
            }
            case HirCallTarget.DirectThisMethod dt -> {
                if (!isPureNothrowTerminating(c.receiver(), module, visitingFns)) {
                    yield false;
                }
                for (HirCallArg a : c.args()) {
                    if (!isPureNothrowTerminating(a.value(), module, visitingFns)) {
                        yield false;
                    }
                }
                if (dt.receiverText() != null
                        && !(c.receiver() instanceof HirExpr.ThisRef
                                || c.receiver() instanceof HirExpr.DirectNew
                                || c.receiver() instanceof HirExpr.VarRead
                                || isNarrowAnnotation(c.receiver()))) {
                    yield false;
                }
                if (dt.targetFunctionId() >= 0) {
                    if (HirEffectAnalysis.isThisMethodPotentiallyUninitialized(
                            c, dt, null, module)) {
                        yield false;
                    }
                    HirFunction fn = module.function(dt.targetFunctionId());
                    yield fn != null
                            && c.meta().effects().isNothrow()
                            && isCallSitePure(fn, c.meta().effects())
                            && isFunctionPureNothrowTerminating(
                                    fn, c.meta().effects(), module, visitingFns);
                }
                EffectSet fx = c.meta().effects();
                yield fx.isPure() && !fx.mutThis() && fx.isNothrow() && fx.terminating();
            }
            case HirCallTarget.CoreCollection cc -> {
                if (!"tuple".equals(cc.collectionKind()) || c.meta().checkedType() != null) {
                    yield false;
                }
                for (HirCallArg a : c.args()) {
                    if (a.spread() || !isPureNothrowTerminating(a.value(), module, visitingFns)) {
                        yield false;
                    }
                }
                yield true;
            }
            case HirCallTarget.CoreMethod ignored -> {
                if (!HirEffectAnalysis.isNonNull(c.receiver())
                        || !isPureNothrowTerminating(c.receiver(), module, visitingFns)
                        || !allPureNothrowTerminating(c.argExprs(), module, visitingFns)) {
                    yield false;
                }
                EffectSet fx = c.meta().effects();
                yield fx.isPure() && !fx.mutThis() && fx.isNothrow() && fx.terminating();
            }
            case HirCallTarget.Interface ignored -> {
                if (!HirEffectAnalysis.isNonNull(c.receiver())
                        || !isPureNothrowTerminating(c.receiver(), module, visitingFns)
                        || !allPureNothrowTerminating(c.argExprs(), module, visitingFns)) {
                    yield false;
                }
                EffectSet fx = c.meta().effects();
                yield fx.isPure()
                        && !fx.mutThis()
                        && fx.isNothrow()
                        && fx.terminating()
                        && (c.receiver() instanceof HirExpr.ThisRef
                                || c.receiver() instanceof HirExpr.DirectNew
                                || c.receiver() instanceof HirExpr.VarRead
                                || isNarrowAnnotation(c.receiver()));
            }
            default -> false;
        };
    }

    private static boolean isNarrowAnnotation(HirExpr expr) {
        return expr instanceof HirExpr.Annotation a && a.op() instanceof AnnotationOp.Narrow;
    }

    private static boolean isPureLocalBlock(
            HirExpr.Block b, Set<Integer> outerLocals, HirModule module, Set<Integer> visitingFns) {
        return isPureStatements(b.statements(), b.declaredVars(), outerLocals, module, visitingFns);
    }

    static boolean isPureStatements(
            List<HirExpr> stmts, List<HirVar> declaredVars, HirModule module) {
        return isPureStatements(stmts, declaredVars, Set.of(), module, new HashSet<>());
    }

    private static boolean isPureStatements(
            List<HirExpr> stmts,
            List<HirVar> declaredVars,
            Set<Integer> outerLocals,
            HirModule module,
            Set<Integer> visitingFns) {
        if (declaredVars.isEmpty() && outerLocals.isEmpty()) {
            return allPureNothrowTerminating(stmts, module, visitingFns);
        }
        Set<Integer> localIds = declaredVars.isEmpty() ? outerLocals : new HashSet<>(outerLocals);
        for (HirVar v : declaredVars) {
            if (!v.isCaptured()) {
                localIds.add(v.id());
            }
        }
        return allPureWithLocals(stmts, localIds, module, visitingFns);
    }

    private static boolean isTryPureNothrowTerminating(
            HirExpr.Try t, Set<Integer> outerLocals, HirModule module, Set<Integer> visitingFns) {
        if (t.tryOpensNamespaceScope() || t.finallyOpensNamespaceScope()) {
            return false;
        }
        if (!isPureStatements(t.tryBody(), t.tryDeclaredVars(), outerLocals, module, visitingFns)) {
            return false;
        }
        for (HirExpr.HirCatch cc : t.catches()) {
            if (cc.opensNamespaceScope()
                    || !isPureStatements(
                            cc.body(), cc.declaredVars(), outerLocals, module, visitingFns)) {
                return false;
            }
        }
        return !t.hasFinally()
                || isPureStatements(
                        t.finallyBody(), t.finallyDeclaredVars(), outerLocals, module, visitingFns);
    }

    private static boolean allPureWithLocals(
            List<HirExpr> stmts,
            Set<Integer> localIds,
            HirModule module,
            Set<Integer> visitingFns) {
        for (HirExpr s : stmts) {
            if (!isPureStmtWithLocals(s, localIds, module, visitingFns)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isPureStmtWithLocals(
            HirExpr s, Set<Integer> localIds, HirModule module, Set<Integer> visitingFns) {
        if (s instanceof HirExpr.Def d && d.var() != null && localIds.contains(d.var().id())) {
            return d.value() == null || isPureNothrowTerminating(d.value(), module, visitingFns);
        }
        if (s instanceof HirExpr.VarAssign a
                && a.operator() == null
                && localIds.contains(a.var().id())) {
            return isPureNothrowTerminating(a.value(), module, visitingFns);
        }
        if (s instanceof HirExpr.Block inner && !inner.opensNamespaceScope()) {
            return isPureLocalBlock(inner, localIds, module, visitingFns);
        }
        if (s instanceof HirExpr.For f) {
            return isPureForWithLocals(f, localIds, module, visitingFns);
        }
        return isPureNothrowTerminating(s, module, visitingFns);
    }

    private static boolean isPureForWithLocals(
            HirExpr.For f, Set<Integer> localIds, HirModule module, Set<Integer> visitingFns) {
        EffectSet fx = f.meta().effects();
        if (!fx.isPure() || !fx.isNothrow() || !fx.terminating()) {
            return false;
        }
        if (f.countedRange() != null) {
            HirExpr.CountedRangeLoop cr = f.countedRange();
            if (!isPureNothrowTerminating(cr.start(), module, visitingFns)
                    || !isPureNothrowTerminating(cr.end(), module, visitingFns)) {
                return false;
            }
            if (cr.step() != null
                    && (!HirEffectAnalysis.isProvenPositiveInteger(cr.step())
                            || !isPureNothrowTerminating(cr.step(), module, visitingFns))) {
                return false;
            }
        } else if (!isPureNothrowTerminating(f.iterable(), module, visitingFns)) {
            return false;
        }
        Set<Integer> extended = new HashSet<>(localIds);
        for (HirVar v : f.bodyDeclaredVars()) {
            if (!v.isCaptured()) {
                extended.add(v.id());
            }
        }
        return allPureWithLocals(f.body(), extended, module, visitingFns);
    }

    private static boolean allArgsPrimitiveOrImmutable(List<HirExpr> args) {
        for (HirExpr a : args) {
            if (!a.meta().kind().isPrimitive()
                    && !a.meta().deeplyImmutable()
                    && !a.meta().stringType()) {
                return false;
            }
        }
        return true;
    }

    /**
     * Whether a direct call of {@code fn} can be pure, as far as its callable arguments go. A
     * function that calls or passes on a function-typed parameter ({@code fn calling f}, {@code
     * BIP017}) has its own effects only on condition of what each call passes: a callback may
     * reassign a local of the caller's frame (a {@code borrow} closure, {@code BIP016} §4.5), which
     * is no effect of the caller as a whole, but makes the call itself impure. Only the call site's
     * effects know, so they must be pure too.
     */
    private static boolean isCallSitePure(HirFunction fn, EffectSet callSiteEffects) {
        return callSiteEffects.isPure() || !usesCallableParameter(fn);
    }

    static boolean usesCallableParameter(HirFunction fn) {
        if (fn == null) {
            return false;
        }
        Set<HirVar> callables = Collections.newSetFromMap(new IdentityHashMap<>());
        for (HirParam p : fn.params()) {
            if (p.var() != null
                    && (p.callable()
                            || p.samTarget() != null
                            || (p.checkedType() != null && p.checkedType().startsWith("fn|")))) {
                callables.add(p.var());
            }
        }
        boolean[] found = {false};
        for (HirExpr stmt : fn.body()) {
            findCallableUse(stmt, callables, found);
            if (found[0]) {
                return true;
            }
        }
        return false;
    }

    private static void findCallableUse(HirExpr expr, Set<HirVar> vars, boolean[] found) {
        if (expr == null || found[0]) {
            return;
        }
        if (expr instanceof HirExpr.Call c && c.target() instanceof HirCallTarget.Dynamic) {
            found[0] = true;
            return;
        }
        if (!vars.isEmpty() && expr instanceof HirExpr.VarRead r && vars.contains(r.var())) {
            found[0] = true;
            return;
        }
        expr.forEachChild(child -> findCallableUse(child, vars, found));
    }

    static boolean isFunctionPureNothrowTerminating(
            HirFunction fn, EffectSet callSiteEffects, HirModule module, Set<Integer> visitingFns) {
        if (fn == null || fn.namespaceScope() || !fn.capturedVars().isEmpty()) {
            return false;
        }
        EffectSet fx = fn.effects();
        if (!fx.isPure() || !fx.isDeterministic() || fx.mutThis()) {
            return false;
        }
        if (usesCallableParameter(fn)) {
            return callSiteEffects != null
                    && callSiteEffects.isPure()
                    && callSiteEffects.isDeterministic()
                    && callSiteEffects.isNothrow()
                    && callSiteEffects.terminating();
        }
        boolean nothrow = fx.isNothrow() || callSiteEffects.isNothrow();
        boolean term = fx.terminating() || callSiteEffects.terminating();
        if (nothrow && term) {
            return true;
        }
        if (!visitingFns.add(fn.id())) {
            return false;
        }
        try {
            for (HirExpr stmt : fn.body()) {
                if (!isBodyStmtPureNothrowTerminating(stmt, module, visitingFns)) {
                    return false;
                }
            }
            return true;
        } finally {
            visitingFns.remove(fn.id());
        }
    }

    private static boolean isBodyStmtPureNothrowTerminating(
            HirExpr expr, HirModule module, Set<Integer> visitingFns) {
        if (expr instanceof HirExpr.Def d && d.var() != null && !d.var().isCaptured()) {
            return d.value() == null || isPureNothrowTerminating(d.value(), module, visitingFns);
        }
        if (expr instanceof HirExpr.Return r) {
            return isPureNothrowTerminating(r.value(), module, visitingFns);
        }
        return isPureNothrowTerminating(expr, module, visitingFns);
    }

    static boolean isDeterministic(HirExpr expr, HirModule module) {
        if (expr == null) {
            return true;
        }
        if (expr instanceof HirExpr.Call c) {
            boolean det =
                    switch (c.target()) {
                        case HirCallTarget.DirectBabble db ->
                                isDirectTargetDeterministic(
                                        db.externalTarget(),
                                        db.targetFunctionId(),
                                        c.meta().effects(),
                                        module);
                        case HirCallTarget.DirectStaticMethod ds ->
                                isDirectTargetDeterministic(
                                        ds.externalTarget(),
                                        ds.targetFunctionId(),
                                        c.meta().effects(),
                                        module);
                        case HirCallTarget.DirectThisMethod dt -> {
                            HirFunction fn =
                                    dt.targetFunctionId() >= 0
                                            ? module.function(dt.targetFunctionId())
                                            : null;
                            if (fn != null && usesCallableParameter(fn)) {
                                yield fn.effects().isDeterministic()
                                        && c.meta().effects().isDeterministic();
                            }
                            EffectSet fx = fn != null ? fn.effects() : c.meta().effects();
                            yield fx.isDeterministic();
                        }
                        case HirCallTarget.Interface ignored ->
                                c.meta().effects().isDeterministic();
                        case HirCallTarget.CoreMethod ignored ->
                                c.meta().effects().isDeterministic();
                        case HirCallTarget.JavaMethod jm ->
                                isFoldableJava(jm.target().method())
                                        || c.meta().effects().isDeterministic();
                        default -> true;
                    };
            if (!det) {
                return false;
            }
        } else if (expr instanceof HirExpr.For f) {
            if (!f.meta().effects().isDeterministic()) {
                return false;
            }
        }
        boolean[] ok = {true};
        expr.forEachChild(child -> {
            if (ok[0] && !isDeterministic(child, module)) {
                ok[0] = false;
            }
        });
        return ok[0];
    }

    static boolean isIdempotentCall(HirExpr expr, HirModule module) {
        if (expr instanceof HirExpr.Call c
                && c.target() instanceof HirCallTarget.JavaMethod jm
                && isWhitelistedIdempotentJava(jm.target().method())) {
            return true;
        }
        return hasAlgebraicCallEffect(expr, Effect.IDEMPOTENT, module);
    }

    static boolean isMonotoneCall(HirExpr expr, HirModule module) {
        return hasAlgebraicCallEffect(expr, Effect.MONOTONE, module);
    }

    static boolean isInjectiveCall(HirExpr expr, HirModule module) {
        return hasAlgebraicCallEffect(expr, Effect.INJECTIVE, module);
    }

    static boolean isAssociativeCall(HirExpr expr, HirModule module) {
        return hasAlgebraicCallEffect(expr, Effect.ASSOCIATIVE, module);
    }

    static boolean isCommutativeCall(HirExpr expr, HirModule module) {
        return hasAlgebraicCallEffect(expr, Effect.COMMUTATIVE, module);
    }

    private static boolean hasPureDetProp(EffectSet fx, Effect prop) {
        return fx != null && fx.isPure() && fx.isDeterministic() && fx.has(prop);
    }

    private static boolean hasAlgebraicCallEffect(HirExpr expr, Effect prop, HirModule module) {
        if (expr instanceof HirExpr.Call c) {
            return switch (c.target()) {
                case HirCallTarget.DirectBabble db ->
                        hasDirectTargetAlgebraicEffect(
                                db.externalTarget(),
                                db.targetFunctionId(),
                                c.meta().effects(),
                                prop,
                                module);
                case HirCallTarget.DirectStaticMethod ds ->
                        hasDirectTargetAlgebraicEffect(
                                ds.externalTarget(),
                                ds.targetFunctionId(),
                                c.meta().effects(),
                                prop,
                                module);
                case HirCallTarget.JavaMethod ignored ->
                        c.meta().isPure() && c.meta().effects().has(prop);
                default -> false;
            };
        }
        return false;
    }

    private static boolean isMatchPureNothrowTerminating(
            HirExpr.Match m, HirModule module, Set<Integer> visitingFns) {
        if (!m.exhaustive() && m.elseArm() == null) {
            return false;
        }
        if (!isPureNothrowTerminating(m.scrutinee(), module, visitingFns)) {
            return false;
        }
        for (HirExpr.MatchArm arm : m.arms()) {
            if (!isPatternPureNothrowTerminating(arm.pattern(), module, visitingFns)) {
                return false;
            }
            if (arm.guard() != null
                    && !isPureNothrowTerminating(arm.guard(), module, visitingFns)) {
                return false;
            }
            if (!isPureNothrowTerminating(arm.body(), module, visitingFns)) {
                return false;
            }
        }
        return m.elseArm() == null
                || isPureNothrowTerminating(m.elseArm().body(), module, visitingFns);
    }

    static boolean isPatternPureNothrowTerminating(HirPattern pattern, HirModule module) {
        return isPatternPureNothrowTerminating(pattern, module, new HashSet<>());
    }

    private static boolean isPatternPureNothrowTerminating(
            HirPattern pattern, HirModule module, Set<Integer> visitingFns) {
        return switch (pattern) {
            case HirPattern.Const ignored -> true;
            case HirPattern.BabbleEnumConst ignored -> true;
            case HirPattern.Wildcard ignored -> true;
            case HirPattern.TypeTest ignored -> true;
            case HirPattern.ValueExpr v -> isPureNothrowTerminating(v.expr(), module, visitingFns);
            case HirPattern.Bind b ->
                    b.inner() == null
                            || isPatternPureNothrowTerminating(b.inner(), module, visitingFns);
            case HirPattern.Or o -> {
                for (HirPattern alt : o.alternatives()) {
                    if (!isPatternPureNothrowTerminating(alt, module, visitingFns)) {
                        yield false;
                    }
                }
                yield true;
            }
            case HirPattern.Relational r ->
                    (r.op() == HirExpr.BinaryOp.EQ
                                    || r.op() == HirExpr.BinaryOp.NEQ
                                    || r.scrutineeKind().isPrimitive())
                            && isPureNothrowTerminating(r.rhs(), module, visitingFns);
            case HirPattern.RangeTest r ->
                    (r.step() == null
                                    || (r.step() instanceof HirExpr.Const sc
                                            && sc.value() instanceof Number sn
                                            && sn.longValue() > 0L))
                            && (r.elemKind().isPrimitive() || r.stringElement() || r.isEnum())
                            && isPureNothrowTerminating(r.lo(), module, visitingFns)
                            && isPureNothrowTerminating(r.hi(), module, visitingFns);
            case HirPattern.Membership ignored -> false;
            case HirPattern.RecordDestructure rd -> {
                if (rd.isJavaRecord()) {
                    yield false;
                }
                for (HirPattern fp : rd.fieldPatterns()) {
                    if (!isPatternPureNothrowTerminating(fp, module, visitingFns)) {
                        yield false;
                    }
                }
                yield true;
            }
            case HirPattern.SequenceDestructure sd -> {
                if (!sd.isArray()) {
                    yield false;
                }
                for (HirPattern ep : sd.elemPatterns()) {
                    if (!isPatternPureNothrowTerminating(ep, module, visitingFns)) {
                        yield false;
                    }
                }
                yield true;
            }
        };
    }

    private static boolean allPureNothrowTerminating(
            List<HirExpr> exprs, HirModule module, Set<Integer> visitingFns) {
        for (HirExpr e : exprs) {
            if (!isPureNothrowTerminating(e, module, visitingFns)) {
                return false;
            }
        }
        return true;
    }

    static void collectModifiedVars(HirExpr expr, Set<Integer> out) {
        if (expr == null) {
            return;
        }
        if (expr instanceof HirExpr.VarAssign a) {
            out.add(a.var().id());
        } else if (expr instanceof HirExpr.Def d && d.var() != null) {
            out.add(d.var().id());
        } else if (expr instanceof HirExpr.Block b) {
            for (HirVar v : b.declaredVars()) {
                out.add(v.id());
            }
        } else if (expr instanceof HirExpr.For f) {
            if (f.loopVar() != null) {
                out.add(f.loopVar().id());
            }
            for (HirVar v : f.bodyDeclaredVars()) {
                out.add(v.id());
            }
        } else if (expr instanceof HirExpr.Match m) {
            if (m.scrutineeVar() != null) {
                out.add(m.scrutineeVar().id());
            }
            for (HirExpr.MatchArm arm : m.arms()) {
                for (HirVar bv : arm.boundVars()) {
                    out.add(bv.id());
                }
            }
            if (m.elseArm() != null && m.elseArm().var() != null) {
                out.add(m.elseArm().var().id());
            }
        } else if (expr instanceof HirExpr.Try t) {
            for (HirVar v : t.tryDeclaredVars()) {
                out.add(v.id());
            }
            for (HirExpr.HirCatch cc : t.catches()) {
                if (cc.var() != null) {
                    out.add(cc.var().id());
                }
                for (HirVar v : cc.declaredVars()) {
                    out.add(v.id());
                }
            }
            for (HirVar v : t.finallyDeclaredVars()) {
                out.add(v.id());
            }
        } else if (expr instanceof HirExpr.Parallel p) {
            for (HirExpr.ParallelBranch br : p.branches()) {
                if (br.target() != null) {
                    out.add(br.target().id());
                }
            }
            for (HirVar v : p.joinDeclaredVars()) {
                out.add(v.id());
            }
        }
        expr.forEachChild(child -> collectModifiedVars(child, out));
    }

    private static final class TopLevelCache {
        WeakReference<HirModule> moduleRef;
        Set<String> fns;
        Set<String> bindings;
    }

    private static final ThreadLocal<TopLevelCache> TOP_LEVEL_CACHE =
            ThreadLocal.withInitial(TopLevelCache::new);

    static boolean isDefinitelyInitializedTopLevelFn(String name, HirModule module) {
        return findDefinitelyInitializedTopLevelFns(module).contains(name);
    }

    static boolean isDefinitelyInitializedTopLevelBinding(String name, HirModule module) {
        return findDefinitelyInitializedTopLevelBindings(module).contains(name);
    }

    static Set<String> findDefinitelyInitializedTopLevelFns(HirModule module) {
        return cachedTopLevel(module).fns;
    }

    static Set<String> findDefinitelyInitializedTopLevelBindings(HirModule module) {
        return cachedTopLevel(module).bindings;
    }

    private static TopLevelCache cachedTopLevel(HirModule module) {
        TopLevelCache cache = TOP_LEVEL_CACHE.get();
        if (cache.moduleRef != null && cache.moduleRef.get() == module) {
            return cache;
        }
        Set<String> reassignedNames = new HashSet<>();
        HirRewriter.rewriteModuleBodies(
                module,
                stmts -> {
                    for (HirExpr s : stmts) {
                        collectNameAssigns(s, reassignedNames);
                    }
                    return stmts;
                });
        Set<String> fns = new HashSet<>();
        Set<String> bindings = new HashSet<>();
        for (HirExpr stmt : module.topLevelStatements()) {
            if (stmt instanceof HirExpr.Def d
                    && d.var() == null
                    && d.target().kind() == LoweringTargets.DefKind.LEXICAL) {
                HirExpr val = HirRewriter.unwrapTransparent(d.value());
                if (val instanceof HirExpr.FunctionRef) {
                    if (!reassignedNames.contains(d.name())) {
                        fns.add(d.name());
                        bindings.add(d.name());
                    }
                    continue;
                }
                if (val instanceof HirExpr.Const
                        || val instanceof HirExpr.ClassExpr
                        || val instanceof HirExpr.InterfaceExpr) {
                    if (!reassignedNames.contains(d.name())) {
                        bindings.add(d.name());
                    }
                    continue;
                }
            }
            break;
        }
        cache.moduleRef = new WeakReference<>(module);
        cache.fns = Collections.unmodifiableSet(fns);
        cache.bindings = Collections.unmodifiableSet(bindings);
        return cache;
    }

    private static void collectNameAssigns(HirExpr expr, Set<String> out) {
        if (expr == null) {
            return;
        }
        if (expr instanceof HirExpr.NameAssign a) {
            out.add(a.name());
        }
        expr.forEachChild(child -> collectNameAssigns(child, out));
    }

    private static boolean isDirectTargetDeterministic(
            LoweringTargets.ExportedFunctionTarget ext,
            int targetFunctionId,
            EffectSet callFx,
            HirModule module) {
        if (ext != null) {
            return ext.effects().isDeterministic() && callFx.isDeterministic();
        }
        HirFunction fn = module.function(targetFunctionId);
        if (fn != null && usesCallableParameter(fn)) {
            return fn.effects().isDeterministic() && callFx.isDeterministic();
        }
        return (fn != null ? fn.effects() : callFx).isDeterministic();
    }

    private static boolean hasDirectTargetAlgebraicEffect(
            LoweringTargets.ExportedFunctionTarget ext,
            int targetFunctionId,
            EffectSet callFx,
            Effect prop,
            HirModule module) {
        EffectSet calleeFx;
        if (ext != null) {
            if (ext.hasMutParam()) {
                return false;
            }
            calleeFx = ext.effects();
        } else {
            HirFunction fn = module.function(targetFunctionId);
            if (fn == null) {
                return false;
            }
            if (usesCallableParameter(fn)) {
                return hasPureDetProp(fn.effects(), prop) && hasPureDetProp(callFx, prop);
            }
            calleeFx = fn.effects();
        }
        return hasPureDetProp(calleeFx, prop) || hasPureDetProp(callFx, prop);
    }
}
