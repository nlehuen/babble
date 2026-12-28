package org.babblelang.opt;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.NominalRefTypes;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.effects.Effect;
import org.babblelang.ir.hir.AnnotationOp;
import org.babblelang.ir.hir.CoerceOp;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFieldTarget;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirPattern;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.ir.hir.IrEffect;

/**
 * Shared per-function alias partition and {@link IrEffect} analysis over structured {@link HirExpr}
 * trees ({@code BIP039-D2}).
 *
 * <p>Unifies the effect and alias classification rules across {@code HirLicmPass}, {@code
 * HirDcePass}, {@code HirPredicateReorderPass}, and {@code HirAeGraphPass}.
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
                            // Module exports are immutable bindings once initialized.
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
            // BIP048-D5: an unmovable, unremovable side-effect barrier to every enclosing pass.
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
                IrEffect base = callEffect(fx, hasCheck || !staticOrNonNull);
                HirExpr recv = jm.target().isStatic() ? null : c.receiver();
                yield callWriteBarrierArgs(base, recv, c.args());
            }
            case HirCallTarget.JavaConstructor _ ->
                    callWriteBarrierArgs(callEffect(c.meta().effects(), hasCheck), null, c.args());
            case HirCallTarget.Interface _, HirCallTarget.CoreMethod _ ->
                    callWriteBarrierArgs(
                            callEffect(c.meta().effects(), hasCheck), c.receiver(), c.args());
            case HirCallTarget.SelfRecurse _ -> {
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
                if (!"tuple".equals(cc.collectionKind())) {
                    yield IrEffect.IMPURE_THROW;
                }
                boolean anySpread = false;
                for (HirCallArg a : c.args()) {
                    if (a.spread()) {
                        anySpread = true;
                        break;
                    }
                }
                yield (hasCheck || anySpread) ? IrEffect.PURE_MAY_THROW : IrEffect.PURE_NOTHROW;
            }
            case HirCallTarget.Super _,
                    HirCallTarget.Safe _,
                    HirCallTarget.Dynamic _,
                    HirCallTarget.OverloadDispatch _ ->
                    IrEffect.IMPURE_THROW;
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
     * True if {@code expr} is statically guaranteed to be non-null (no NPE on field/array access).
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
            case HirExpr.Annotation a ->
                    switch (a.op()) {
                        case AnnotationOp.Narrow n ->
                                n.narrowKind() == HirExpr.NarrowKind.NON_NULL
                                        || n.narrowKind() == HirExpr.NarrowKind.IS_TYPE;
                        case AnnotationOp.Move ignored -> isNonNull(a.operand());
                        case AnnotationOp.Freeze ignored -> isNonNull(a.operand());
                        case AnnotationOp.TypeApply ignored -> expr.meta().kind().isPrimitive();
                    };
            case HirExpr.Const c -> c.value() != null;
            case HirExpr.Block b -> b.isTransparentSingleExpr() && isNonNull(b.statements().get(0));
            default -> expr.meta().kind().isPrimitive();
        };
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

    /**
     * True if {@code receiver} of a compiled Babble member/method access is statically guaranteed
     * non-null (in Babble's strict non-null type system, a non-nullable local {@code VarRead}
     * passed to a direct {@code ThisFieldGet} cannot be null).
     */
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
        List<HirExpr> vals = new java.util.ArrayList<>(args.size());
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

    public static org.babblelang.analysis.model.IntBounds boundsOf(HirExpr expr) {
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
            return org.babblelang.analysis.model.IntBounds.exact(n.longValue());
        }
        return null;
    }

    public static boolean isProvenNonZeroInteger(HirExpr expr) {
        org.babblelang.analysis.model.IntBounds b = boundsOf(expr);
        return b != null && b.isNonZero();
    }

    public static boolean isProvenNonNegativeInt(HirExpr expr) {
        org.babblelang.analysis.model.IntBounds b = boundsOf(expr);
        return b != null && b.isNonNegative();
    }

    public static boolean isProvenPositiveInteger(HirExpr expr) {
        org.babblelang.analysis.model.IntBounds b = boundsOf(expr);
        return b != null && b.isPositive();
    }

    // ---------------------------------------------------------------- purity & algebraic queries
    // (BIP091-D3)

    public static boolean isNumericKind(PrimitiveKind kind) {
        return kind.isNumeric();
    }

    public static boolean isIntegralKind(PrimitiveKind kind) {
        return kind == PrimitiveKind.INT || kind == PrimitiveKind.LONG;
    }

    public static boolean canLowerComparison(HirExpr.Binary b) {
        return org.babblelang.ir.hir.HirLoweringRules.canLowerComparison(b);
    }

    private static boolean isFoldableJava(Method m) {
        return org.babblelang.analysis.interop.AxiomRegistry.current().isFoldable(m);
    }

    private static boolean isWhitelistedIdempotentJava(Method m) {
        return org.babblelang.analysis.interop.AxiomRegistry.current().isIdempotent(m);
    }

    public static boolean isStringCheckedType(String checkedType) {
        return checkedType == null
                || "string|string|".equals(checkedType)
                || "string".equals(checkedType);
    }

    /**
     * Whether evaluating {@code expr} has zero observable side effects (no mutation, no I/O),
     * cannot throw any exception, and is guaranteed to terminate.
     */
    public static boolean isPureNothrowTerminating(HirExpr expr, HirModule module) {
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
            case HirExpr.Const c -> true;
            case HirExpr.EnumConstRef e ->
                    e.receiver() == null
                            || isPureNothrowTerminating(e.receiver(), module, visitingFns);
            case HirExpr.Intrinsic in ->
                    in.op().isPureNothrowSelf()
                            && (in.receiver() == null
                                    || isPureNothrowTerminating(in.receiver(), module, visitingFns))
                            && allPureNothrowTerminating(in.args(), module, visitingFns);
            case HirExpr.CoreCollectionRef r -> true;
            case HirExpr.CoreExceptionRef r -> true;
            case HirExpr.FunctionRef f -> true;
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
                                    && b.left().meta().stringType()
                                    && b.right().meta().stringType());
                }
                if (b.op() == HirExpr.BinaryOp.MOD || b.op() == HirExpr.BinaryOp.FLOOR_DIV) {
                    yield b.meta().kind().isPrimitive()
                            && isNumericKind(b.left().meta().kind())
                            && isNumericKind(b.right().meta().kind())
                            && isProvenNonZeroInteger(b.right());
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
            case HirExpr.Throw th -> false;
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
                    boolean trustedExt = fnFx != null && !hasCallableSignatureOrArg(ext, c.args());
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
                    boolean trustedExt = fnFx != null && !hasCallableSignatureOrArg(ext, c.args());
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
                if (jm.target().isStatic()) {
                    if (!jm.pureStaticReceiver()
                            && !isPureNothrowTerminating(c.receiver(), module, visitingFns)) {
                        yield false;
                    }
                } else {
                    if (!(c.receiver() instanceof HirExpr.Const rc && rc.value() != null)) {
                        yield false;
                    }
                }
                List<HirExpr> argExprs = c.argExprs();
                if (!allPureNothrowTerminating(argExprs, module, visitingFns)) {
                    yield false;
                }
                Method m = jm.target().method();
                if (isFoldableJava(m)) {
                    yield true;
                }
                EffectSet fx = c.meta().effects();
                yield fx.isPure()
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
                    if (isThisMethodPotentiallyUninitialized(c, dt, null, module)) {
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
            case HirCallTarget.CoreMethod _ -> {
                if (!isPureNothrowTerminating(c.receiver(), module, visitingFns)
                        || !allPureNothrowTerminating(c.argExprs(), module, visitingFns)) {
                    yield false;
                }
                EffectSet fx = c.meta().effects();
                yield fx.isPure() && !fx.mutThis() && fx.isNothrow() && fx.terminating();
            }
            case HirCallTarget.Interface _ -> {
                if (!isPureNothrowTerminating(c.receiver(), module, visitingFns)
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

    /**
     * Whether a scoped statement list (e.g. a {@code try} body) is pure, nothrow, and terminating.
     */
    public static boolean isPureStatements(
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
                    && (!isProvenPositiveInteger(cr.step())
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

    public static boolean usesCallableParameter(HirFunction fn) {
        if (fn == null) {
            return false;
        }
        Set<HirVar> callables =
                java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (org.babblelang.ir.hir.HirParam p : fn.params()) {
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

    public static boolean isFunctionPureNothrowTerminating(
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
        // Fallback: check small non-recursive function body directly (handles helpers calling axiom
        // pure nothrow Math.*).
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

    /** Whether a pure expression is also guaranteed deterministic (safe to CSE / LICM / fold). */
    public static boolean isDeterministic(HirExpr expr, HirModule module) {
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
                        case HirCallTarget.Interface _, HirCallTarget.CoreMethod _ ->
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

    public static boolean isIdempotentCall(HirExpr expr, HirModule module) {
        if (expr instanceof HirExpr.Call c
                && c.target() instanceof HirCallTarget.JavaMethod jm
                && isWhitelistedIdempotentJava(jm.target().method())) {
            return true;
        }
        return hasAlgebraicCallEffect(expr, Effect.IDEMPOTENT, module);
    }

    public static boolean isMonotoneCall(HirExpr expr, HirModule module) {
        return hasAlgebraicCallEffect(expr, Effect.MONOTONE, module);
    }

    public static boolean isInjectiveCall(HirExpr expr, HirModule module) {
        return hasAlgebraicCallEffect(expr, Effect.INJECTIVE, module);
    }

    public static boolean isAssociativeCall(HirExpr expr, HirModule module) {
        return hasAlgebraicCallEffect(expr, Effect.ASSOCIATIVE, module);
    }

    public static boolean isCommutativeCall(HirExpr expr, HirModule module) {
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
                case HirCallTarget.JavaMethod _ ->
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

    public static boolean isPatternPureNothrowTerminating(HirPattern pattern, HirModule module) {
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
            case HirPattern.Membership m -> false;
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

    /**
     * Collects all {@link HirVar#id()} that are written by {@code VarAssign} or bound inside a
     * loop.
     */
    public static void collectModifiedVars(HirExpr expr, Set<Integer> out) {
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
        java.lang.ref.WeakReference<HirModule> moduleRef;
        Set<String> fns;
        Set<String> bindings;
    }

    private static final ThreadLocal<TopLevelCache> TOP_LEVEL_CACHE =
            ThreadLocal.withInitial(TopLevelCache::new);

    public static boolean isDefinitelyInitializedTopLevelFn(String name, HirModule module) {
        return findDefinitelyInitializedTopLevelFns(module).contains(name);
    }

    public static boolean isDefinitelyInitializedTopLevelBinding(String name, HirModule module) {
        return findDefinitelyInitializedTopLevelBindings(module).contains(name);
    }

    /**
     * Collects top-level {@code def name = fn ...} bindings that appear in the leading pure
     * declaration prefix of the module and are never reassigned anywhere in the module.
     */
    public static Set<String> findDefinitelyInitializedTopLevelFns(HirModule module) {
        return cachedTopLevel(module).fns;
    }

    /**
     * Collects top-level {@code def name = fn|class|record|interface|const} bindings that appear in
     * the leading pure declaration prefix of the module and are never reassigned.
     */
    public static Set<String> findDefinitelyInitializedTopLevelBindings(HirModule module) {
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
        cache.moduleRef = new java.lang.ref.WeakReference<>(module);
        cache.fns = java.util.Collections.unmodifiableSet(fns);
        cache.bindings = java.util.Collections.unmodifiableSet(bindings);
        return cache;
    }

    private static void collectNameAssigns(HirExpr expr, Set<String> out) {
        if (expr == null) return;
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
