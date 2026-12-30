package org.babblelang.opt;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.NominalRefTypes;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.ir.hir.AnnotationOp;
import org.babblelang.ir.hir.CoerceOp;
import org.babblelang.ir.hir.ExprMeta;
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
import org.babblelang.ir.hir.IrEffect;

/**
 * Shared per-function alias partition and {@link IrEffect} analysis over structured {@link HirExpr}
 * trees ({@code BIP039-D2}, {@code BIP096-I6}).
 *
 * <p>Unifies the effect and alias classification rules across {@code HirLicmPass}, {@code
 * HirDcePass}, {@code HirPredicateReorderPass}, {@code HirEffectRefinePass}, and {@code
 * HirAeGraphPass}. Stateless purity and algebraic queries live in {@link HirPurityQueries}.
 */
public final class HirEffectAnalysis {
    private final HirModule module;
    private final HirFunction currentFn;
    private final Map<Integer, IrEffect.AliasClass> varAliases;

    private HirEffectAnalysis(
            HirModule module, HirFunction currentFn, Map<Integer, IrEffect.AliasClass> varAliases) {
        this.module = module;
        this.currentFn = currentFn;
        this.varAliases = varAliases;
    }

    /** Builds an effect analysis scoped to a specific {@link HirFunction}. */
    public static HirEffectAnalysis forFunction(HirFunction fn, HirModule module) {
        return new HirEffectAnalysis(module, fn, computeVarAliases(fn));
    }

    /** Builds a conservative module-level effect analysis (for top-level/class/interface code). */
    public static HirEffectAnalysis forModule(HirModule module) {
        return new HirEffectAnalysis(module, null, Map.of());
    }

    /** Computes immutable per-variable alias partitions for {@code fn}. */
    public static Map<Integer, IrEffect.AliasClass> computeVarAliases(HirFunction fn) {
        return HirAliasAnalysis.computeVarAliases(fn);
    }

    /** Returns the alias partition of the object referenced by {@code expr}. */
    public IrEffect.AliasClass aliasOf(HirExpr expr) {
        return HirAliasAnalysis.staticAliasOf(expr, varAliases);
    }

    /**
     * Returns the shallow effect of {@code expr}'s own operation (excluding child sub-expressions).
     */
    public IrEffect shallowEffectOf(HirExpr expr) {
        if (expr == null) {
            return IrEffect.PURE_NOTHROW;
        }
        boolean hasCheck = expr.meta().checkedType() != null;
        return switch (expr) {
            case HirExpr.Const ignored ->
                    hasCheck ? IrEffect.PURE_MAY_THROW : IrEffect.PURE_NOTHROW;
            case HirExpr.CoreCollectionRef ignored -> IrEffect.PURE_NOTHROW;
            case HirExpr.CoreExceptionRef ignored -> IrEffect.PURE_NOTHROW;
            case HirExpr.FunctionRef ignored -> IrEffect.PURE_NOTHROW;
            case HirExpr.EnumConstRef ignored ->
                    hasCheck ? IrEffect.PURE_MAY_THROW : IrEffect.PURE_NOTHROW;
            case HirExpr.Intrinsic in ->
                    in.op()
                            .shallowEffect(
                                    in.receiver(),
                                    in.args(),
                                    hasCheck,
                                    this::aliasOf,
                                    HirEffectAnalysis::isNonNull,
                                    HirEffectAnalysis::isNonNullReceiver,
                                    HirEffectAnalysis::isProvenNonNegativeInt);
            case HirExpr.ThisRef t ->
                    t.var() != null ? varReadEffect(t.var(), hasCheck) : IrEffect.READ_SHARED_THROW;
            case HirExpr.RecurseRef r ->
                    r.var() != null ? varReadEffect(r.var(), hasCheck) : IrEffect.READ_SHARED_THROW;
            case HirExpr.VarRead v -> varReadEffect(v.var(), hasCheck);
            case HirExpr.NameRead nr -> {
                boolean nothrow =
                        (nr.definitelyDefined()
                                        || isDefinitelyInitializedTopLevelFn(nr.name(), module))
                                && !hasCheck;
                if (nr.finalBinding()) {
                    yield nothrow ? IrEffect.PURE_NOTHROW : IrEffect.PURE_MAY_THROW;
                }
                yield nothrow ? IrEffect.READ_SHARED : IrEffect.READ_SHARED_THROW;
            }
            case HirExpr.FieldGet g ->
                    switch (g.target()) {
                        case HirFieldTarget.ThisField tf -> thisFieldGetEffect(g, tf, hasCheck);
                        case HirFieldTarget.JavaField jf -> javaFieldGetEffect(g, jf, hasCheck);
                        case HirFieldTarget.ModuleExport me -> {
                            boolean nothrow =
                                    me.target().definitelyInitialized()
                                            && !hasCheck
                                            && isNonNull(g.receiver());
                            yield nothrow ? IrEffect.PURE_NOTHROW : IrEffect.PURE_MAY_THROW;
                        }
                        case HirFieldTarget.DynamicMember ignored -> IrEffect.IMPURE_THROW;
                        case HirFieldTarget.ThisFieldInit ignored -> IrEffect.IMPURE_THROW;
                    };
            case HirExpr.FieldSet s ->
                    switch (s.target()) {
                        case HirFieldTarget.ThisFieldInit ignored ->
                                IrEffect.write(IrEffect.AliasClass.SHARED, true);
                        case HirFieldTarget.ThisField tf ->
                                (s.operator() == null
                                                && ((tf.classId() >= 0 && tf.memberIndex() >= 0)
                                                        || (tf.externalClassJvmName() != null
                                                                && tf.memberName() != null)))
                                        ? IrEffect.write(aliasOf(s.receiver()), false)
                                        : IrEffect.IMPURE_THROW;
                        case HirFieldTarget.JavaField jf ->
                                s.operator() == null
                                        ? IrEffect.write(
                                                jf.target().isStatic()
                                                        ? IrEffect.AliasClass.SHARED
                                                        : aliasOf(s.receiver()),
                                                false)
                                        : IrEffect.IMPURE_THROW;
                        case HirFieldTarget.DynamicMember ignored ->
                                s.operator() == null
                                        ? IrEffect.write(aliasOf(s.receiver()), false)
                                        : IrEffect.IMPURE_THROW;
                        case HirFieldTarget.ModuleExport ignored -> IrEffect.IMPURE_THROW;
                    };
            case HirExpr.Def d ->
                    (d.var() != null && !d.var().cell())
                            ? IrEffect.write(IrEffect.AliasClass.NONE, true)
                            : IrEffect.WRITE_SHARED_THROW;
            case HirExpr.VarAssign a -> varAssignShallowEffect(a, hasCheck);
            case HirExpr.NameAssign ignored -> IrEffect.IMPURE_THROW;
            case HirExpr.TensorFusedKernel fk ->
                    fk.reuseFirstUnique() ? IrEffect.IMPURE_THROW : IrEffect.PURE_MAY_THROW;
            case HirExpr.Unary u -> {
                if (u.op() == HirExpr.UnaryOp.NOT) {
                    yield hasCheck ? IrEffect.PURE_MAY_THROW : IrEffect.PURE_NOTHROW;
                }
                if (u.meta().kind().isPrimitive() && u.operand().meta().kind().isNumeric()) {
                    yield hasCheck ? IrEffect.PURE_MAY_THROW : IrEffect.PURE_NOTHROW;
                }
                yield effectFromEffectSet(u.meta().effects(), false);
            }
            case HirExpr.Binary b -> binaryShallowEffect(b, hasCheck);
            case HirExpr.Logic ignored ->
                    hasCheck ? IrEffect.PURE_MAY_THROW : IrEffect.PURE_NOTHROW;
            case HirExpr.Is ignored -> hasCheck ? IrEffect.PURE_MAY_THROW : IrEffect.PURE_NOTHROW;
            case HirExpr.As a ->
                    (a.targetDescriptor() == null && a.samTarget() == null)
                            ? IrEffect.PURE_NOTHROW
                            : IrEffect.PURE_MAY_THROW;
            case HirExpr.Annotation ignored -> IrEffect.PURE_NOTHROW;
            case HirExpr.Coerce c ->
                    switch (c.op()) {
                        case CoerceOp.NonNull n ->
                                n.expectedType() == null
                                        ? IrEffect.PURE_NOTHROW
                                        : IrEffect.PURE_MAY_THROW;
                        case CoerceOp.Convert cv -> convertShallowEffect(c, cv);
                        case CoerceOp.ProvenConvert ignored ->
                                hasCheck ? IrEffect.PURE_MAY_THROW : IrEffect.PURE_NOTHROW;
                        case CoerceOp.Widen ignored ->
                                c.operand().meta().kind().isPrimitive()
                                        ? IrEffect.PURE_NOTHROW
                                        : IrEffect.PURE_MAY_THROW;
                        case CoerceOp.BoxFlagSet ignored ->
                                hasCheck ? IrEffect.PURE_MAY_THROW : IrEffect.PURE_NOTHROW;
                        case CoerceOp.UnboxFlagSet ignored ->
                                c.operand().meta().nonNull() && !hasCheck
                                        ? IrEffect.PURE_NOTHROW
                                        : IrEffect.PURE_MAY_THROW;
                        case CoerceOp.SpreadAdapt ignored -> IrEffect.PURE_MAY_THROW;
                        case CoerceOp.JavaSamAdapt ignored -> IrEffect.PURE_MAY_THROW;
                    };
            case HirExpr.Literally ignored -> IrEffect.IMPURE_THROW;
            case HirExpr.Block ignored -> IrEffect.PURE_NOTHROW;
            case HirExpr.If ignored -> IrEffect.PURE_NOTHROW;
            case HirExpr.Match m -> {
                if (!m.exhaustive()) {
                    yield IrEffect.PURE_MAY_THROW;
                }
                for (HirExpr.MatchArm arm : m.arms()) {
                    if (!isPatternPureNothrowTerminating(arm.pattern(), module)) {
                        yield IrEffect.PURE_MAY_THROW;
                    }
                }
                yield IrEffect.PURE_NOTHROW;
            }
            case HirExpr.While ignored ->
                    new IrEffect(IrEffect.Kind.PURE, IrEffect.AliasClass.NONE, true, false, true);
            case HirExpr.For ignored -> IrEffect.IMPURE_THROW;
            case HirExpr.Try ignored -> IrEffect.PURE_NOTHROW;
            case HirExpr.Parallel ignored -> IrEffect.IMPURE_THROW;
            case HirExpr.Break ignored -> IrEffect.IMPURE_THROW;
            case HirExpr.Continue ignored -> IrEffect.IMPURE_THROW;
            case HirExpr.Return ignored -> IrEffect.IMPURE_THROW;
            case HirExpr.Throw ignored -> IrEffect.IMPURE_THROW;
            case HirExpr.DirectNew r -> {
                if (!r.valueType() || !r.meta().deeplyImmutable()) {
                    yield IrEffect.IMPURE_THROW;
                }
                if (!r.plainRecord() || (r.binding() != null && r.binding().hasOmitted())) {
                    yield callEffect(r.meta().effects(), hasCheck);
                }
                yield hasCheck ? IrEffect.PURE_MAY_THROW : IrEffect.PURE_NOTHROW;
            }
            case HirExpr.RecordReuse ignored -> IrEffect.IMPURE_THROW;
            case HirExpr.Call c -> shallowCallEffect(c, hasCheck);
            case HirExpr.SelfTailCall ignored -> IrEffect.IMPURE_THROW;
            case HirExpr.MakeOverloadSet ignored -> IrEffect.PURE_NOTHROW;
            case HirExpr.OverloadSelect ignored -> IrEffect.PURE_MAY_THROW;
            case HirExpr.ClassExpr ignored -> IrEffect.IMPURE_THROW;
            case HirExpr.InterfaceExpr ignored -> IrEffect.IMPURE_THROW;
        };
    }

    private IrEffect shallowCallEffect(HirExpr.Call c, boolean hasCheck) {
        return switch (c.target()) {
            case HirCallTarget.DirectBabble db ->
                    callWriteBarrierArgs(
                            directCallEffect(
                                    c.meta().effects(),
                                    db.externalTarget(),
                                    db.targetFunctionId(),
                                    c.args(),
                                    hasCheck),
                            null,
                            c.args());
            case HirCallTarget.DirectStaticMethod ds -> {
                boolean staticInitDone =
                        ds.externalTarget() != null
                                || (c.receiver() instanceof HirExpr.NameRead nr
                                        && nr.finalBinding()
                                        && nr.definitelyDefined());
                yield callWriteBarrierArgs(
                        directCallEffect(
                                c.meta().effects(),
                                ds.externalTarget(),
                                ds.targetFunctionId(),
                                c.args(),
                                hasCheck || !staticInitDone),
                        null,
                        c.args());
            }
            case HirCallTarget.DirectThisMethod dt -> {
                boolean tdzRisk = isThisMethodPotentiallyUninitialized(c, dt, currentFn, module);
                yield callWriteBarrierArgs(
                        directCallEffect(
                                c.meta().effects(),
                                null,
                                dt.targetFunctionId(),
                                c.args(),
                                hasCheck || tdzRisk || !isNonNullReceiver(c.receiver())),
                        c.receiver(),
                        c.args());
            }
            case HirCallTarget.JavaMethod jm -> {
                EffectSet fx = c.meta().effects();
                boolean staticOrNonNull =
                        (jm.target().isStatic() && jm.pureStaticReceiver())
                                || isNonNull(c.receiver());
                Method m = jm.target().method();
                boolean effectiveCheck =
                        hasCheck
                                && !(m.getDeclaringClass() == String.class
                                        && m.getReturnType() == String.class
                                        && "string|string|".equals(c.meta().checkedType()));
                IrEffect base = callEffect(fx, effectiveCheck || !staticOrNonNull);
                HirExpr recv = jm.target().isStatic() ? null : c.receiver();
                yield callWriteBarrierArgs(base, recv, c.args());
            }
            case HirCallTarget.JavaConstructor ignored ->
                    callWriteBarrierArgs(callEffect(c.meta().effects(), hasCheck), null, c.args());
            case HirCallTarget.Interface ignored ->
                    callWriteBarrierArgs(
                            callEffect(c.meta().effects(), hasCheck || !isNonNull(c.receiver())),
                            c.receiver(),
                            c.args());
            case HirCallTarget.CoreMethod ignored ->
                    callWriteBarrierArgs(
                            callEffect(c.meta().effects(), hasCheck || !isNonNull(c.receiver())),
                            c.receiver(),
                            c.args());
            case HirCallTarget.SelfRecurse ignored -> {
                IrEffect base = callEffect(c.meta().effects(), hasCheck);
                if (base.kind() == IrEffect.Kind.PURE && currentFn != null) {
                    if (hasMutParam(currentFn)
                            || currentFn.effects().mutThis()
                            || hasCapturedCell(currentFn)) {
                        base =
                                new IrEffect(
                                        IrEffect.Kind.WRITE,
                                        IrEffect.AliasClass.SHARED,
                                        base.nothrow(),
                                        base.terminates(),
                                        base.deterministic());
                    } else if (hasMutableOwnerClass(currentFn.ownerClassId())) {
                        base =
                                IrEffect.read(
                                        IrEffect.AliasClass.SHARED,
                                        base.nothrow(),
                                        base.terminates(),
                                        base.deterministic());
                    }
                }
                yield callWriteBarrierArgs(base, null, c.args());
            }
            case HirCallTarget.CoreCollection cc -> {
                boolean anySpread = false;
                for (HirCallArg a : c.args()) {
                    if (a.spread()) {
                        anySpread = true;
                        break;
                    }
                }
                if ("tuple".equals(cc.collectionKind())) {
                    yield (hasCheck || anySpread) ? IrEffect.PURE_MAY_THROW : IrEffect.PURE_NOTHROW;
                }
                EffectSet fx = c.meta().effects();
                if (fx == null || anySpread) {
                    yield IrEffect.IMPURE_THROW;
                }
                boolean nothrow = !hasCheck && fx.isNothrow();
                if (!fx.isHermetic() || fx.isIO()) {
                    yield new IrEffect(
                            IrEffect.Kind.IMPURE,
                            IrEffect.AliasClass.SHARED,
                            nothrow,
                            fx.terminating(),
                            fx.isDeterministic());
                }
                yield new IrEffect(
                        IrEffect.Kind.WRITE,
                        IrEffect.AliasClass.SHARED,
                        nothrow,
                        fx.terminating(),
                        fx.isDeterministic());
            }
            case HirCallTarget.Super ignored -> IrEffect.IMPURE_THROW;
            case HirCallTarget.Safe ignored -> IrEffect.IMPURE_THROW;
            case HirCallTarget.Dynamic ignored -> IrEffect.IMPURE_THROW;
            case HirCallTarget.OverloadDispatch ignored -> IrEffect.IMPURE_THROW;
        };
    }

    /**
     * Computes the conservative deep {@link IrEffect} of evaluating {@code expr} and all of its
     * sub-expressions. Writes to non-cell local variables declared inside a nested {@link
     * HirExpr.Block} are invisible outside that block and do not taint its external purity.
     */
    public IrEffect effectOf(HirExpr expr) {
        return effectOf(expr, null);
    }

    private IrEffect effectOf(HirExpr expr, Set<Integer> localDeclared) {
        if (expr == null) {
            return IrEffect.PURE_NOTHROW;
        }
        IrEffect own = shallowEffectOf(expr);
        if (localDeclared != null) {
            if (expr instanceof HirExpr.Def d
                    && d.var() != null
                    && !d.var().cell()
                    && localDeclared.contains(d.var().id())) {
                own = IrEffect.PURE_NOTHROW;
            } else if (expr instanceof HirExpr.VarAssign a
                    && a.operator() == null
                    && !a.var().cell()
                    && localDeclared.contains(a.var().id())) {
                own = IrEffect.PURE_NOTHROW;
            }
        }
        if (own == IrEffect.IMPURE_THROW) {
            return own;
        }
        IrEffect[] acc = {own};
        switch (expr) {
            case HirExpr.Block b -> {
                Set<Integer> innerDeclared = localDeclared;
                if (!b.declaredVars().isEmpty()) {
                    innerDeclared =
                            localDeclared != null ? new HashSet<>(localDeclared) : new HashSet<>();
                    for (HirVar v : b.declaredVars()) {
                        if (!v.cell()) {
                            innerDeclared.add(v.id());
                        }
                    }
                }
                for (HirExpr s : b.statements()) {
                    acc[0] = IrEffect.combine(acc[0], effectOf(s, innerDeclared));
                }
            }
            case HirExpr.Call c -> {
                switch (c.target()) {
                    case HirCallTarget.JavaMethod jm -> {
                        if (!jm.target().isStatic() || !jm.pureStaticReceiver()) {
                            acc[0] =
                                    IrEffect.combine(acc[0], effectOf(c.receiver(), localDeclared));
                        }
                    }
                    case HirCallTarget.JavaConstructor jc -> {
                        if (!jc.pureStaticCallee() && c.receiver() != null) {
                            acc[0] =
                                    IrEffect.combine(acc[0], effectOf(c.receiver(), localDeclared));
                        }
                    }
                    case HirCallTarget.DirectBabble db -> {
                        if (db.externalTarget() != null
                                && db.externalTarget().overloadAltIndex() >= 0
                                && c.receiver() instanceof HirExpr.OverloadSelect os
                                && os.exactSet()
                                && os.set() instanceof HirExpr.FieldGet fg
                                && fg.target() instanceof HirFieldTarget.ModuleExport meg
                                && meg.target().definitelyInitialized()) {
                            acc[0] =
                                    IrEffect.combine(
                                            acc[0], effectOf(fg.receiver(), localDeclared));
                        } else if (!(c.receiver() instanceof HirExpr.NameRead nr
                                && isDefinitelyInitializedTopLevelFn(nr.name(), module))) {
                            acc[0] =
                                    IrEffect.combine(acc[0], effectOf(c.receiver(), localDeclared));
                        }
                    }
                    default -> {
                        if (c.receiver() != null) {
                            acc[0] =
                                    IrEffect.combine(acc[0], effectOf(c.receiver(), localDeclared));
                        }
                    }
                }
                for (HirCallArg a : c.args()) {
                    acc[0] = IrEffect.combine(acc[0], effectOf(a.value(), localDeclared));
                }
            }
            case HirExpr.FieldGet g when g.target() instanceof HirFieldTarget.JavaField jf -> {
                if (!jf.target().isStatic() || !jf.pureStaticReceiver()) {
                    acc[0] = IrEffect.combine(acc[0], effectOf(g.receiver(), localDeclared));
                }
            }
            case HirExpr.DirectNew r -> {
                if (!(r.classRef() instanceof HirExpr.NameRead nr
                        && isDefinitelyInitializedTopLevelBinding(nr.name(), module))) {
                    acc[0] = IrEffect.combine(acc[0], effectOf(r.classRef(), localDeclared));
                }
                for (HirExpr a : r.args()) {
                    acc[0] = IrEffect.combine(acc[0], effectOf(a, localDeclared));
                }
            }
            default -> {
                Set<Integer> scoped = localDeclared;
                expr.forEachChild(
                        child -> acc[0] = IrEffect.combine(acc[0], effectOf(child, scoped)));
            }
        }
        return acc[0];
    }

    /**
     * True if {@code expr} is statically guaranteed to be non-null on every path (never relying on
     * an unanchored path-sensitive null narrowing).
     */
    public static boolean isNonNull(HirExpr expr) {
        if (expr == null) {
            return false;
        }
        return switch (expr) {
            case HirExpr.ThisRef ignored -> true;
            case HirExpr.EnumConstRef ignored -> true;
            case HirExpr.DirectNew ignored -> true;
            case HirExpr.Intrinsic in -> in.op().alwaysNonNull();
            case HirExpr.TensorFusedKernel ignored -> true;
            case HirExpr.VarRead vr ->
                    vr.var().nonNullSlot()
                            && (!vr.var().mayBeUndefined() || vr.var().definitelyDefined())
                            && vr.meta().checkedType() == null;
            case HirExpr.FieldGet fg ->
                    fg.meta().checkedType() == null
                            && switch (fg.target()) {
                                case HirFieldTarget.ThisField tf ->
                                        tf.nonNullField()
                                                && tf.definitelyDefined()
                                                && isNonNullReceiver(fg.receiver());
                                case HirFieldTarget.ModuleExport me ->
                                        me.target().nonNullExport()
                                                && me.target().definitelyInitialized()
                                                && isNonNull(fg.receiver());
                                default -> fg.meta().kind().isPrimitive();
                            };
            case HirExpr.Annotation a ->
                    switch (a.op()) {
                        case AnnotationOp.Narrow n ->
                                n.narrowKind() == HirExpr.NarrowKind.NON_NULL
                                        || n.narrowKind() == HirExpr.NarrowKind.IS_TYPE
                                        || isNonNull(a.operand());
                        case AnnotationOp.Move ignored -> isNonNull(a.operand());
                        case AnnotationOp.Freeze ignored -> isNonNull(a.operand());
                        case AnnotationOp.TypeApply ignored -> expr.meta().kind().isPrimitive();
                    };
            case HirExpr.Const c -> c.value() != null;
            case HirExpr.Call c
                    when c.target() instanceof HirCallTarget.JavaMethod jm
                            && jm.target().method().getDeclaringClass() == String.class
                            && jm.target().method().getReturnType() == String.class ->
                    true;
            case HirExpr.Block b -> b.isTransparentSingleExpr() && isNonNull(b.statements().get(0));
            default -> expr.meta().kind().isPrimitive();
        };
    }

    static boolean isNullConst(HirExpr expr) {
        HirExpr cur = HirRewriter.unwrapTransparent(expr);
        return cur instanceof HirExpr.Const c && c.value() == null;
    }

    private IrEffect varReadEffect(HirVar v, boolean hasCheck) {
        boolean nothrow = (!v.mayBeUndefined() || v.definitelyDefined()) && !hasCheck;
        if (!v.cell()) {
            return nothrow ? IrEffect.PURE_NOTHROW : IrEffect.PURE_MAY_THROW;
        }
        if (v.kind() == VariableKind.THIS || v.kind() == VariableKind.RECURSE) {
            return nothrow ? IrEffect.PURE_NOTHROW : IrEffect.PURE_MAY_THROW;
        }
        return nothrow ? IrEffect.READ_SHARED : IrEffect.READ_SHARED_THROW;
    }

    private IrEffect thisFieldGetEffect(
            HirExpr.FieldGet g, HirFieldTarget.ThisField tf, boolean hasCheck) {
        boolean isExternal =
                tf.classId() < 0 && tf.externalClassJvmName() != null && tf.memberName() != null;
        boolean isValue = false;
        if (!isExternal) {
            if (tf.classId() < 0 || tf.memberIndex() < 0) {
                return IrEffect.IMPURE_THROW;
            }
            HirClass cls = module.clazz(tf.classId());
            if (cls == null || !cls.hasCompiledClass()) {
                return IrEffect.IMPURE_THROW;
            }
            isValue = cls.shape().isValue();
        }
        boolean isFinal =
                tf.immutableField()
                        || isValue
                        || g.receiver().meta().frozen()
                        || g.receiver().meta().deeplyImmutable();
        IrEffect.AliasClass alias = isFinal ? IrEffect.AliasClass.FROZEN : aliasOf(g.receiver());
        boolean nothrow = !hasCheck && tf.definitelyDefined() && isNonNullReceiver(g.receiver());
        return IrEffect.read(alias, nothrow, true, true);
    }

    private static IrEffect varAssignShallowEffect(HirExpr.VarAssign a, boolean hasCheck) {
        if (a.var().cell()) {
            return IrEffect.IMPURE_THROW;
        }
        if (a.operator() == null) {
            return IrEffect.write(IrEffect.AliasClass.NONE, !hasCheck);
        }
        if (a.var().primitiveKind().isNumeric() && a.value().meta().kind().isNumeric()) {
            boolean defined = !a.var().mayBeUndefined() || a.var().definitelyDefined();
            boolean nothrow = !hasCheck && defined;
            String op = a.operator();
            if (nothrow
                    && ("//".equals(op)
                            || "//=".equals(op)
                            || "%".equals(op)
                            || "%=".equals(op)
                            || "/".equals(op)
                            || "/=".equals(op))) {
                boolean floatDiv =
                        ("/".equals(op) || "/=".equals(op))
                                && (a.var().primitiveKind() == PrimitiveKind.FLOAT
                                        || a.var().primitiveKind() == PrimitiveKind.DOUBLE);
                nothrow = floatDiv || isProvenNonZeroInteger(a.value());
            }
            return IrEffect.write(IrEffect.AliasClass.NONE, nothrow);
        }
        return IrEffect.IMPURE_THROW;
    }

    public static boolean isThisMethodPotentiallyUninitialized(
            HirExpr.Call c,
            HirCallTarget.DirectThisMethod dt,
            HirFunction enclosingFn,
            HirModule module) {
        if (dt.classId() < 0 || module == null) {
            return false;
        }
        HirClass cls = module.clazz(dt.classId());
        if (cls == null || cls.allDefFieldsFinalSafe()) {
            return false;
        }
        HirExpr recvU = HirRewriter.unwrapTransparent(c.receiver());
        while (recvU instanceof HirExpr.Annotation a && a.op() instanceof AnnotationOp.Narrow) {
            recvU = HirRewriter.unwrapTransparent(a.operand());
        }
        if (recvU instanceof HirExpr.ThisRef) {
            return true;
        }
        return enclosingFn == null && !(recvU instanceof HirExpr.DirectNew);
    }

    private static boolean isNonNullReceiver(HirExpr receiver) {
        if (isNonNull(receiver)) {
            return true;
        }
        return receiver instanceof HirExpr.VarRead vr
                && vr.meta().nonNull()
                && (!vr.var().mayBeUndefined() || vr.var().definitelyDefined());
    }

    private IrEffect javaFieldGetEffect(
            HirExpr.FieldGet g, HirFieldTarget.JavaField jf, boolean hasCheck) {
        Field field = jf.target().field();
        boolean isFinal = Modifier.isFinal(field.getModifiers());
        IrEffect.AliasClass alias =
                isFinal
                        ? IrEffect.AliasClass.FROZEN
                        : (jf.target().isStatic()
                                ? IrEffect.AliasClass.SHARED
                                : aliasOf(g.receiver()));
        boolean nothrow =
                !hasCheck
                        && ((jf.target().isStatic() && jf.pureStaticReceiver())
                                || isNonNull(g.receiver()));
        return IrEffect.read(alias, nothrow, true, true);
    }

    private IrEffect binaryShallowEffect(HirExpr.Binary b, boolean hasCheck) {
        PrimitiveKind lk = b.left().meta().kind();
        PrimitiveKind rk = b.right().meta().kind();
        if (b.op().isComparison() && canLowerComparison(b)) {
            return hasCheck ? IrEffect.PURE_MAY_THROW : IrEffect.PURE_NOTHROW;
        }
        if ((b.op() == HirExpr.BinaryOp.EQ || b.op() == HirExpr.BinaryOp.NEQ)
                && (isNullConst(b.left())
                        || isNullConst(b.right())
                        || HirLoweringRules.isRefEnumComparison(b))) {
            return hasCheck ? IrEffect.PURE_MAY_THROW : IrEffect.PURE_NOTHROW;
        }
        if ((b.op() == HirExpr.BinaryOp.ADD
                        || b.op() == HirExpr.BinaryOp.EQ
                        || b.op() == HirExpr.BinaryOp.NEQ)
                && b.left().meta().stringType()
                && b.right().meta().stringType()) {
            return hasCheck ? IrEffect.PURE_MAY_THROW : IrEffect.PURE_NOTHROW;
        }
        if (b.op().isBitwise()
                && !b.op().isShift()
                && b.meta().kind() == PrimitiveKind.BOOL
                && lk == PrimitiveKind.BOOL
                && rk == PrimitiveKind.BOOL) {
            return hasCheck ? IrEffect.PURE_MAY_THROW : IrEffect.PURE_NOTHROW;
        }
        if (b.meta().kind().isPrimitive() && lk.isNumeric() && rk.isNumeric()) {
            if ((b.op() == HirExpr.BinaryOp.MOD || b.op() == HirExpr.BinaryOp.FLOOR_DIV)
                    && (b.meta().kind() == PrimitiveKind.INT
                            || b.meta().kind() == PrimitiveKind.LONG)) {
                boolean nonZero = isProvenNonZeroInteger(b.right());
                return (nonZero && !hasCheck) ? IrEffect.PURE_NOTHROW : IrEffect.PURE_MAY_THROW;
            }
            return hasCheck ? IrEffect.PURE_MAY_THROW : IrEffect.PURE_NOTHROW;
        }
        return effectFromEffectSet(b.meta().effects(), hasCheck);
    }

    private static IrEffect convertShallowEffect(HirExpr.Coerce c, CoerceOp.Convert cv) {
        if (cv.isChecked() || c.meta().checkedType() != null) {
            return IrEffect.PURE_MAY_THROW;
        }
        PrimitiveKind from = c.operand().meta().kind();
        PrimitiveKind to = cv.targetKind();
        if (from == to || to == PrimitiveKind.NONE) {
            return IrEffect.PURE_NOTHROW;
        }
        if (from.isPrimitive() && to.isPrimitive()) {
            return IrEffect.PURE_NOTHROW;
        }
        return IrEffect.PURE_MAY_THROW;
    }

    public static boolean hasCallableSignatureOrArg(
            LoweringTargets.ExportedFunctionTarget ext, List<HirCallArg> args) {
        if (ext != null && ext.signature() != null) {
            String[] descs = ext.signature().parameterJvmDescriptors();
            if (descs != null) {
                for (String d : descs) {
                    if (NominalRefTypes.OBJECT_DESC.equals(d)) {
                        return true;
                    }
                }
            }
        }
        if (args != null) {
            for (HirCallArg arg : args) {
                HirExpr v = arg.value();
                if (v instanceof HirExpr.FunctionRef) {
                    return true;
                }
                String ct = v != null ? v.meta().checkedType() : null;
                if (ct != null && ct.startsWith("fn|")) {
                    return true;
                }
            }
        }
        return false;
    }

    private IrEffect directCallEffect(
            EffectSet fx,
            LoweringTargets.ExportedFunctionTarget ext,
            int targetFunctionId,
            List<HirCallArg> args,
            boolean forceMayThrow) {
        IrEffect base = callEffect(fx, forceMayThrow);
        boolean targetMut = ext != null && ext.hasMutParam();
        if (ext != null) {
            EffectSet extFx = ext.effects();
            if (extFx != null) {
                if (!hasCallableSignatureOrArg(ext, args)) {
                    base = effectFromEffectSet(extFx, forceMayThrow);
                } else if (!extFx.isPure() || extFx.mutThis()) {
                    base = IrEffect.combine(base, effectFromEffectSet(extFx, forceMayThrow));
                }
            }
        } else if (targetFunctionId >= 0) {
            HirFunction target = module.function(targetFunctionId);
            if (target != null) {
                if (hasMutParam(target) || target.effects().mutThis() || hasCapturedCell(target)) {
                    targetMut = true;
                }
                if (!target.effects().isPure() || target.effects().mutThis()) {
                    base =
                            IrEffect.combine(
                                    base, effectFromEffectSet(target.effects(), forceMayThrow));
                }
            }
        }
        if (targetMut && base.kind() == IrEffect.Kind.PURE) {
            return new IrEffect(
                    IrEffect.Kind.WRITE,
                    IrEffect.AliasClass.SHARED,
                    base.nothrow(),
                    base.terminates(),
                    base.deterministic());
        }
        return base;
    }

    private static IrEffect callEffect(EffectSet fx, boolean forceMayThrow) {
        if (fx == null) {
            return IrEffect.IMPURE_THROW;
        }
        return effectFromEffectSet(fx, forceMayThrow);
    }

    private static IrEffect effectFromEffectSet(EffectSet fx, boolean forceMayThrow) {
        if (fx == null) {
            return IrEffect.IMPURE_THROW;
        }
        boolean nothrow = !forceMayThrow && fx.isNothrow();
        boolean terminates = fx.terminating();
        boolean det = fx.isDeterministic();
        if (fx.isIO() || !fx.isHermetic()) {
            return new IrEffect(
                    IrEffect.Kind.IMPURE, IrEffect.AliasClass.SHARED, nothrow, terminates, det);
        }
        if (fx.isPure() && !fx.mutThis()) {
            return new IrEffect(
                    IrEffect.Kind.PURE, IrEffect.AliasClass.NONE, nothrow, terminates, det);
        }
        return new IrEffect(
                IrEffect.Kind.WRITE, IrEffect.AliasClass.SHARED, nothrow, terminates, det);
    }

    private static boolean hasMutParam(HirFunction fn) {
        for (HirParam p : fn.params()) {
            if (p.isMut()) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasCapturedCell(HirFunction fn) {
        for (HirVar v : fn.capturedVars()) {
            if (v.cell()) {
                return true;
            }
        }
        return false;
    }

    private boolean hasMutableOwnerClass(int ownerClassId) {
        if (ownerClassId < 0 || module == null) {
            return false;
        }
        HirClass cls = module.classes().get(ownerClassId);
        if (cls == null || !cls.shape().isValue() || !cls.allDefFieldsFinalSafe()) {
            return true;
        }
        PrimitiveKind[] kinds = cls.memberKinds();
        String[] descs = cls.memberNominalDescriptors();
        for (int i = 0; i < kinds.length; i++) {
            if (!kinds[i].isPrimitive()
                    && !(descs != null
                            && i < descs.length
                            && "Ljava/lang/String;".equals(descs[i]))) {
                return true;
            }
        }
        return false;
    }

    private IrEffect callWriteBarrier(IrEffect base, HirExpr receiver, List<HirExpr> args) {
        if (base.kind() == IrEffect.Kind.PURE) {
            return pureCallReadBarrier(base, receiver, args);
        }
        if (base.kind() != IrEffect.Kind.WRITE) {
            return base;
        }
        IrEffect.AliasClass unique = null;
        boolean multipleUnique = false;
        boolean touchesShared = false;
        if (receiver != null && isMutableRef(receiver)) {
            IrEffect.AliasClass a = aliasOf(receiver);
            if (a instanceof IrEffect.AliasClass.UniqueParam) {
                unique = a;
            } else if (a instanceof IrEffect.AliasClass.Shared) {
                touchesShared = true;
            }
        }
        for (HirExpr arg : args) {
            if (arg == null || !isMutableRef(arg)) {
                continue;
            }
            IrEffect.AliasClass a = aliasOf(arg);
            if (a instanceof IrEffect.AliasClass.UniqueParam) {
                if (unique == null) {
                    unique = a;
                } else if (!unique.equals(a)) {
                    multipleUnique = true;
                }
            } else if (a instanceof IrEffect.AliasClass.Shared) {
                touchesShared = true;
            }
        }
        if (unique == null) {
            return base;
        }
        if (multipleUnique || touchesShared) {
            return new IrEffect(
                    IrEffect.Kind.IMPURE,
                    IrEffect.AliasClass.SHARED,
                    base.nothrow(),
                    base.terminates(),
                    base.deterministic());
        }
        return new IrEffect(
                IrEffect.Kind.WRITE,
                unique,
                base.nothrow(),
                base.terminates(),
                base.deterministic());
    }

    private IrEffect pureCallReadBarrier(IrEffect base, HirExpr receiver, List<HirExpr> args) {
        IrEffect.AliasClass readAlias = null;
        if (receiver != null && isMutableRef(receiver)) {
            IrEffect.AliasClass a = aliasOf(receiver);
            if (!(a instanceof IrEffect.AliasClass.None
                    || a instanceof IrEffect.AliasClass.Frozen)) {
                readAlias = a;
            }
        }
        for (HirExpr arg : args) {
            HirExpr argU = HirRewriter.unwrapTransparent(arg);
            if (argU instanceof HirExpr.FunctionRef fr && module != null) {
                HirFunction fn = module.function(fr.functionId());
                if (fn != null
                        && (hasCapturedCell(fn) || !fn.effects().isPure() || hasMutParam(fn))) {
                    return new IrEffect(
                            IrEffect.Kind.WRITE,
                            IrEffect.AliasClass.SHARED,
                            base.nothrow(),
                            base.terminates(),
                            base.deterministic());
                }
            } else if (argU != null
                    && argU.meta().checkedType() != null
                    && argU.meta().checkedType().startsWith("fn|")) {
                return new IrEffect(
                        IrEffect.Kind.WRITE,
                        IrEffect.AliasClass.SHARED,
                        base.nothrow(),
                        base.terminates(),
                        base.deterministic());
            }
            if (arg == null || !isMutableRef(arg)) {
                continue;
            }
            IrEffect.AliasClass a = aliasOf(arg);
            if (!(a instanceof IrEffect.AliasClass.None
                    || a instanceof IrEffect.AliasClass.Frozen)) {
                readAlias = readAlias == null ? a : IrEffect.mergeAlias(readAlias, a);
            }
        }
        if (readAlias == null) {
            return base;
        }
        return IrEffect.read(readAlias, base.nothrow(), base.terminates(), base.deterministic());
    }

    private IrEffect callWriteBarrierArgs(IrEffect base, HirExpr receiver, List<HirCallArg> args) {
        if (base.kind() != IrEffect.Kind.WRITE && base.kind() != IrEffect.Kind.PURE) {
            return base;
        }
        if (receiver == null && args.isEmpty()) {
            return base;
        }
        List<HirExpr> vals = new ArrayList<>(args.size());
        for (HirCallArg arg : args) {
            vals.add(arg.value());
        }
        return callWriteBarrier(base, receiver, vals);
    }

    private static boolean isMutableRef(HirExpr expr) {
        if (expr == null) {
            return false;
        }
        ExprMeta meta = expr.meta();
        if (meta.kind().isPrimitive()
                || meta.deeplyImmutable()
                || meta.frozen()
                || meta.stringType()) {
            return false;
        }
        return !(expr instanceof HirExpr.Const c && c.value() == null)
                && !(expr instanceof HirExpr.FunctionRef)
                && !(expr instanceof HirExpr.CoreCollectionRef)
                && !(expr instanceof HirExpr.CoreExceptionRef)
                && !(expr instanceof HirExpr.EnumConstRef);
    }

    public static IntBounds boundsOf(HirExpr expr) {
        if (expr == null) {
            return null;
        }
        HirExpr cur = expr;
        while (true) {
            if (cur.meta().bounds() != null) {
                return cur.meta().bounds();
            }
            HirExpr unwrapped = HirRewriter.unwrapTransparent(cur);
            if (unwrapped instanceof HirExpr.Annotation a
                    && a.op() instanceof AnnotationOp.Narrow) {
                cur = a.operand();
            } else if (unwrapped != cur) {
                cur = unwrapped;
            } else {
                break;
            }
        }
        if (cur instanceof HirExpr.Const c && c.value() instanceof Number n) {
            return IntBounds.exact(n.longValue());
        }
        return null;
    }

    public static boolean isProvenNonZeroInteger(HirExpr expr) {
        IntBounds b = boundsOf(expr);
        return b != null && b.isNonZero();
    }

    public static boolean isProvenNonNegativeInt(HirExpr expr) {
        IntBounds b = boundsOf(expr);
        return b != null && b.isNonNegative();
    }

    public static boolean isProvenPositiveInteger(HirExpr expr) {
        IntBounds b = boundsOf(expr);
        return b != null && b.isPositive();
    }

    // ---------------------------------------------------------------- purity & algebraic queries
    // (delegated to HirPurityQueries)

    public static boolean isNumericKind(PrimitiveKind kind) {
        return HirPurityQueries.isNumericKind(kind);
    }

    public static boolean isIntegralKind(PrimitiveKind kind) {
        return HirPurityQueries.isIntegralKind(kind);
    }

    public static boolean canLowerComparison(HirExpr.Binary b) {
        return HirPurityQueries.canLowerComparison(b);
    }

    public static boolean isStringCheckedType(String checkedType) {
        return HirPurityQueries.isStringCheckedType(checkedType);
    }

    public static boolean isPureNothrowTerminating(HirExpr expr, HirModule module) {
        return HirPurityQueries.isPureNothrowTerminating(expr, module);
    }

    public static boolean isPureStatements(
            List<HirExpr> stmts, List<HirVar> declaredVars, HirModule module) {
        return HirPurityQueries.isPureStatements(stmts, declaredVars, module);
    }

    public static boolean usesCallableParameter(HirFunction fn) {
        return HirPurityQueries.usesCallableParameter(fn);
    }

    public static boolean isFunctionPureNothrowTerminating(
            HirFunction fn, EffectSet callSiteEffects, HirModule module, Set<Integer> visitingFns) {
        return HirPurityQueries.isFunctionPureNothrowTerminating(
                fn, callSiteEffects, module, visitingFns);
    }

    public static boolean isDeterministic(HirExpr expr, HirModule module) {
        return HirPurityQueries.isDeterministic(expr, module);
    }

    public static boolean isIdempotentCall(HirExpr expr, HirModule module) {
        return HirPurityQueries.isIdempotentCall(expr, module);
    }

    public static boolean isMonotoneCall(HirExpr expr, HirModule module) {
        return HirPurityQueries.isMonotoneCall(expr, module);
    }

    public static boolean isInjectiveCall(HirExpr expr, HirModule module) {
        return HirPurityQueries.isInjectiveCall(expr, module);
    }

    public static boolean isAssociativeCall(HirExpr expr, HirModule module) {
        return HirPurityQueries.isAssociativeCall(expr, module);
    }

    public static boolean isCommutativeCall(HirExpr expr, HirModule module) {
        return HirPurityQueries.isCommutativeCall(expr, module);
    }

    public static boolean isPatternPureNothrowTerminating(HirPattern pattern, HirModule module) {
        return HirPurityQueries.isPatternPureNothrowTerminating(pattern, module);
    }

    public static void collectModifiedVars(HirExpr expr, Set<Integer> out) {
        HirPurityQueries.collectModifiedVars(expr, out);
    }

    public static boolean isDefinitelyInitializedTopLevelFn(String name, HirModule module) {
        return HirPurityQueries.isDefinitelyInitializedTopLevelFn(name, module);
    }

    public static boolean isDefinitelyInitializedTopLevelBinding(String name, HirModule module) {
        return HirPurityQueries.isDefinitelyInitializedTopLevelBinding(name, module);
    }

    public static Set<String> findDefinitelyInitializedTopLevelFns(HirModule module) {
        return HirPurityQueries.findDefinitelyInitializedTopLevelFns(module);
    }

    public static Set<String> findDefinitelyInitializedTopLevelBindings(HirModule module) {
        return HirPurityQueries.findDefinitelyInitializedTopLevelBindings(module);
    }
}
