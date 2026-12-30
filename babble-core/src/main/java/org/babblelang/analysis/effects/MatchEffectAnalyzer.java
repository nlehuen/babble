package org.babblelang.analysis.effects;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import org.babblelang.analysis.effects.AliasHeapModel.NodeId;
import org.babblelang.analysis.effects.AliasHeapModel.Ownership;
import org.babblelang.analysis.effects.AliasHeapModel.ReadResult;
import org.babblelang.analysis.effects.AliasHeapModel.RootSummary;
import org.babblelang.analysis.effects.AliasHeapModel.ValueRef;
import org.babblelang.analysis.effects.EffectFlowState.FlowSnapshot;
import org.babblelang.analysis.interop.JavaEffectResolver;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TupleType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.BindingInfo;
import org.babblelang.analysis.typed.LoopId;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedPattern;
import org.babblelang.analysis.typed.TypedTreeWalk;
import org.babblelang.analysis.typed.TypedTypeDecl;
import org.babblelang.analysis.types.MatchExhaustiveness;
import org.babblelang.common.SourceSpan;

/**
 * AST-free effect, ownership, and case-expression purity analysis for {@code match} expressions
 * over {@link AliasHeap} ({@code BIP038}, {@code BIP053-I2}).
 */
final class MatchEffectAnalyzer {

    static final class CasePureFrame {
        final SourceSpan rootSpan;
        final Set<LoopId> innerLoops;
        boolean reportedViolation;

        CasePureFrame(SourceSpan rootSpan, Set<LoopId> innerLoops) {
            this.rootSpan = rootSpan != null ? rootSpan : SourceSpan.UNKNOWN;
            this.innerLoops = innerLoops != null ? innerLoops : Set.of();
        }
    }

    private MatchEffectAnalyzer() {}

    static EvalResult evalMatch(CoreEffectAnalyzer w, TypedExpr.Match ctx) {
        return evalMatch(w, ctx, null);
    }

    static EvalResult evalMatch(
            CoreEffectAnalyzer w, TypedExpr.Match ctx, CoreEffectAnalyzer.TransferTarget target) {
        EvalResult scrutRes = w.eval(ctx.scrutinee());
        ValueRef scrutRef = scrutRes.ref();
        Type scrutType = w.effectiveType(ctx.scrutinee());
        if (ctx.elseArm() == null
                && MatchExhaustiveness.containsExternalClosedJavaType(scrutType)) {
            w.accum.nothrow = false;
            w.flow.recordActiveTryUnwinds();
        }
        FlowSnapshot fallthroughSnap = w.flow.snapshot();
        List<FlowSnapshot> armSnaps = new ArrayList<>();
        ValueRef resultRef = null;
        List<ValueRef> armRefs = new ArrayList<>();

        Capability scrutCap = scrutRes.cap();
        Capability joinedArmCap = null;
        for (TypedExpr.TypedMatchArm arm : ctx.arms()) {
            w.flow.restore(fallthroughSnap);
            w.flow.pushOperand(scrutRef);
            try {
                Set<LoopId> patLoops = collectLoopsInPattern(arm.pattern());
                runCasePure(
                        w,
                        arm.pattern().span(),
                        patLoops,
                        () -> {
                            evalPatternEffects(
                                    w, arm.pattern(), scrutRef, scrutType, scrutCap, true);
                            return null;
                        });
                if (arm.guard() != null) {
                    FlowSnapshot postPatternSnap = w.flow.snapshot();
                    Set<LoopId> guardLoops = collectLoopsInExpr(arm.guard());
                    runCasePure(
                            w,
                            arm.guard().span(),
                            guardLoops,
                            () -> {
                                w.evalIgnored(arm.guard());
                                return null;
                            });
                    w.flow.restore(postPatternSnap);
                }
            } finally {
                w.flow.popOperand();
            }
            boolean armDead = InitEffectAnalyzer.endsWithReturn(arm.body());
            EvalResult armRes =
                    target != null && !armDead
                            ? w.evalForTransfer(arm.body(), target.at(arm.body()))
                            : w.eval(arm.body());
            ValueRef armRef = armRes.ref();
            if (target == null) {
                joinedArmCap =
                        EffectEscapeRules.joinBranchCap(
                                joinedArmCap,
                                armRes.cap(),
                                w.effectiveType(arm.body()),
                                ctx.type(),
                                w);
            }
            armSnaps.add(w.flow.snapshot());
            armRefs.add(armRef);
            resultRef = resultRef == null ? armRef : ValueRef.join(resultRef, armRef);
        }
        if (ctx.elseArm() != null) {
            w.flow.restore(fallthroughSnap);
            TypedExpr.TypedMatchElse elseArm = ctx.elseArm();
            if (elseArm.binding() != null) {
                w.flow.env.put(
                        elseArm.binding(),
                        bindPatternRef(w, elseArm.binding(), scrutRef, true, true));
                w.flow.setBindingCap(elseArm.binding(), scrutCap);
            }
            boolean elseDead = InitEffectAnalyzer.endsWithReturn(elseArm.body());
            EvalResult elseRes =
                    target != null && !elseDead
                            ? w.evalForTransfer(elseArm.body(), target.at(elseArm.body()))
                            : w.eval(elseArm.body());
            ValueRef elseRef = elseRes.ref();
            if (target == null) {
                joinedArmCap =
                        EffectEscapeRules.joinBranchCap(
                                joinedArmCap,
                                elseRes.cap(),
                                w.effectiveType(elseArm.body()),
                                ctx.type(),
                                w);
            }
            armSnaps.add(w.flow.snapshot());
            armRefs.add(elseRef);
            resultRef = resultRef == null ? elseRef : ValueRef.join(resultRef, elseRef);
        } else {
            armSnaps.add(fallthroughSnap);
        }
        FlowSnapshot merged = armSnaps.get(0);
        for (int i = 1; i < armSnaps.size(); i++) {
            merged = FlowSnapshot.join(merged, armSnaps.get(i), false);
        }
        w.flow.restore(merged);
        ValueRef settled =
                resultRef != null
                        ? EffectEscapeRules.settleBranchValues(w.state, armRefs, resultRef)
                        : ValueRef.EMPTY;
        return EvalResult.of(
                settled,
                target != null
                        ? target.cap()
                        : (joinedArmCap != null ? joinedArmCap : Capability.CONST_SHARED));
    }

    private static Set<LoopId> collectLoopsInExpr(TypedExpr root) {
        if (root == null) {
            return Set.of();
        }
        Set<LoopId> loops = new HashSet<>();
        collectLoopsInto(root, loops);
        return loops;
    }

    private static void collectLoopsInto(TypedExpr expr, Set<LoopId> loops) {
        if (expr == null) {
            return;
        }
        if (expr instanceof TypedExpr.While wh && wh.loopId() != null) {
            loops.add(wh.loopId());
        } else if (expr instanceof TypedExpr.For f && f.loopId() != null) {
            loops.add(f.loopId());
        }
        TypedTreeWalk.forEachChild(expr, child -> collectLoopsInto(child, loops));
    }

    private static Set<LoopId> collectLoopsInPattern(TypedPattern pat) {
        if (pat == null) {
            return Set.of();
        }
        Set<LoopId> loops = new HashSet<>();
        collectLoopsInPatternInto(pat, loops);
        return loops;
    }

    private static void collectLoopsInPatternInto(TypedPattern pat, Set<LoopId> loops) {
        if (pat == null) {
            return;
        }
        switch (pat) {
            case TypedPattern.Value v -> collectLoopsInto(v.expr(), loops);
            case TypedPattern.Range r -> {
                collectLoopsInto(r.low(), loops);
                collectLoopsInto(r.high(), loops);
                collectLoopsInto(r.step(), loops);
            }
            case TypedPattern.Relational r -> collectLoopsInto(r.rhs(), loops);
            case TypedPattern.InCollection ic -> collectLoopsInto(ic.container(), loops);
            case TypedPattern.Bind b -> collectLoopsInPatternInto(b.nested(), loops);
            case TypedPattern.TypeTest tt -> collectLoopsInPatternInto(tt.nested(), loops);
            case TypedPattern.RecordDestructure rd -> {
                for (TypedPattern.FieldSubPattern f : rd.fields()) {
                    collectLoopsInPatternInto(f.pattern(), loops);
                }
            }
            case TypedPattern.SeqDestructure sd -> {
                for (TypedPattern p : sd.prefix()) {
                    collectLoopsInPatternInto(p, loops);
                }
            }
            case TypedPattern.Or or -> {
                for (TypedPattern alt : or.alternatives()) {
                    collectLoopsInPatternInto(alt, loops);
                }
            }
        }
    }

    private static <T> T runCasePure(
            CoreEffectAnalyzer w, SourceSpan rootSpan, Set<LoopId> innerLoops, Supplier<T> action) {
        boolean prevHermetic = w.accum.hermetic;
        w.accum.hermetic = true;
        CasePureFrame frame = new CasePureFrame(rootSpan, innerLoops);
        w.casePureStack.push(frame);
        T res;
        try {
            res = action.get();
        } finally {
            w.casePureStack.pop();
        }
        boolean innerHermetic = w.accum.hermetic;
        w.accum.hermetic = prevHermetic && innerHermetic;
        if (!innerHermetic && !frame.reportedViolation) {
            reportCaseViolation(
                    w, "Case expression must be pure: performs I/O or external mutation", rootSpan);
        }
        return res;
    }

    private static ValueRef bindPatternRef(
            CoreEffectAnalyzer w,
            BindingId decl,
            ValueRef sourceRef,
            boolean isTopLevel,
            boolean allowUnique) {
        BindingInfo info = decl != null ? w.tree.bindingInfo(decl) : null;
        Type boundType = info != null ? info.type() : null;
        if (boundType == null || w.ec.javaResolver.isDeeplyImmutable(boundType)) {
            return ValueRef.EMPTY;
        }
        if (sourceRef.moved()) {
            return ValueRef.MOVED;
        }
        if (allowUnique
                && isTopLevel
                && sourceRef.sourceBinding() == null
                && w.flow.heap.isDeeplyUnique(sourceRef, Set.of())) {
            return sourceRef.withoutSourceBinding();
        }
        if (sourceRef.sourceBinding() != null && w.flow.heap.isOwnedShell(sourceRef)) {
            EffectEscapeRules.demoteToShared(w.state, sourceRef);
        } else if (!allowUnique && w.flow.heap.isOwnedShell(sourceRef)) {
            EffectEscapeRules.demoteToShared(w.state, sourceRef);
        }
        return sourceRef.withoutSourceBinding();
    }

    private static boolean hasPatternBindings(TypedPattern pat) {
        if (pat == null) {
            return false;
        }
        return switch (pat) {
            case TypedPattern.Bind b -> b.binding() != null || hasPatternBindings(b.nested());
            case TypedPattern.TypeTest tt -> hasPatternBindings(tt.nested());
            case TypedPattern.RecordDestructure rd -> {
                if (rd.wholeBinding() != null) {
                    yield true;
                }
                for (TypedPattern.FieldSubPattern f : rd.fields()) {
                    if (hasPatternBindings(f.pattern())) {
                        yield true;
                    }
                }
                yield false;
            }
            case TypedPattern.SeqDestructure sd -> {
                if (sd.wholeBinding() != null || sd.restBinding() != null) {
                    yield true;
                }
                for (TypedPattern p : sd.prefix()) {
                    if (hasPatternBindings(p)) {
                        yield true;
                    }
                }
                yield false;
            }
            case TypedPattern.Or or -> {
                for (TypedPattern alt : or.alternatives()) {
                    if (hasPatternBindings(alt)) {
                        yield true;
                    }
                }
                yield false;
            }
            default -> false;
        };
    }

    private static Capability narrowedCapability(
            CoreEffectAnalyzer w, Type before, Type target, Capability sourceCap) {
        if (target != null && w.isDeeplyImmutable(target)) {
            return Capability.CONST_SHARED;
        }
        if (before != null
                && target != null
                && w.ec.host.isErasedOrCovariantNarrow(before, target)) {
            return Capability.CONST_BORROWED;
        }
        return sourceCap != null ? sourceCap : Capability.CONST_BORROWED;
    }

    private static Capability resolveSeqElemCap(
            CoreEffectAnalyzer w, Type scrutType, Capability scrutCap, Type elemType) {
        if (elemType == null
                || elemType == Type.ERROR
                || w.ec.javaResolver.isDeeplyImmutable(elemType)) {
            return Capability.CONST_SHARED;
        }
        Capability joined = null;
        for (Type m : Type.membersOf(Type.withoutNull(scrutType))) {
            Capability c = null;
            if (m instanceof Type.Array arr) {
                c = Capability.adapt(scrutCap, arr.elementCapability());
            } else if (m instanceof Type.CoreCollection cc && !cc.typeArgCapabilities().isEmpty()) {
                c = Capability.adapt(scrutCap, cc.typeArgCapabilities().get(0));
            } else if (m instanceof JavaInstanceType ji && !ji.typeArgCapabilities().isEmpty()) {
                c = Capability.adapt(scrutCap, ji.typeArgCapabilities().get(0));
            }
            if (c != null) {
                joined = joined == null ? c : Capability.join(joined, c);
            }
        }
        return joined != null ? joined : Capability.CONST_BORROWED;
    }

    private static void evalPatternEffects(
            CoreEffectAnalyzer w,
            TypedPattern pat,
            ValueRef scrutRef,
            Type scrutType,
            Capability scrutCap,
            boolean isTopLevel) {
        if (pat == null) {
            return;
        }
        switch (pat) {
            case TypedPattern.Or or -> {
                for (TypedPattern alt : or.alternatives()) {
                    evalPatternEffects(w, alt, scrutRef, scrutType, scrutCap, isTopLevel);
                }
            }
            case TypedPattern.Range r -> {
                w.evalIgnored(r.low());
                w.evalIgnored(r.high());
                if (r.step() != null) {
                    w.evalIgnored(r.step());
                    if (!EffectEscapeRules.isPositiveIntegerConstant(r.step())) {
                        w.accum.nothrow = false;
                        w.flow.recordActiveTryUnwinds();
                    }
                }
                if (r.elemKind() == PrimitiveKind.NONE && !r.stringElement()) {
                    Type elem = Type.withoutNull(scrutType);
                    w.applyEffects(w.ec.javaResolver.comparisonProfile(elem, elem));
                    w.flow.recordActiveTryUnwinds();
                }
            }
            case TypedPattern.Value v -> {
                if (v.expr() != null) {
                    w.evalIgnored(v.expr());
                    w.applyEffects(
                            w.ec.javaResolver.equalityProfile(
                                    scrutType, w.effectiveType(v.expr())));
                    w.flow.recordActiveTryUnwinds();
                }
            }
            case TypedPattern.Relational rp -> {
                w.evalIgnored(rp.rhs());
                Type rhsType = w.effectiveType(rp.rhs());
                String op = rp.op();
                if ("==".equals(op) || "!=".equals(op)) {
                    w.applyEffects(w.ec.javaResolver.equalityProfile(scrutType, rhsType));
                } else {
                    w.applyEffects(
                            w.ec.javaResolver.comparisonProfile(
                                    Type.withoutNull(scrutType), rhsType));
                }
                w.flow.recordActiveTryUnwinds();
            }
            case TypedPattern.InCollection mp ->
                    applyMembershipEffects(
                            w,
                            mp.membershipTarget(),
                            mp.span(),
                            mp.container(),
                            w.eval(mp.container()).ref(),
                            null,
                            scrutRef);
            case TypedPattern.Bind bp -> {
                if (bp.binding() == null) {
                    break;
                }
                boolean subBindings = hasPatternBindings(bp.nested());
                ValueRef bound =
                        bindPatternRef(w, bp.binding(), scrutRef, isTopLevel, !subBindings);
                w.flow.env.put(bp.binding(), bound);
                Type target = bp.targetType();
                Capability bindCap =
                        (target != null && bp.hasExplicitTypeTest())
                                ? narrowedCapability(w, scrutType, target, scrutCap)
                                : scrutCap;
                if (bp.binding() != null) {
                    w.flow.setBindingCap(bp.binding(), bindCap);
                }
                if (isTopLevel
                        && scrutRef != null
                        && scrutRef.sourceBinding() != null
                        && target != null
                        && bp.hasExplicitTypeTest()
                        && w.ec.host.isErasedOrCovariantNarrow(scrutType, target)) {
                    w.flow.setBindingCap(scrutRef.sourceBinding(), Capability.CONST_BORROWED);
                }
                if (bp.nested() != null) {
                    ValueRef subScrut = !bound.isEmpty() ? bound : scrutRef;
                    evalPatternEffects(w, bp.nested(), subScrut, scrutType, bindCap, false);
                }
            }
            case TypedPattern.TypeTest tt -> {
                Type target = tt.targetType();
                if (target != null
                        && isTopLevel
                        && scrutRef != null
                        && scrutRef.sourceBinding() != null
                        && w.ec.host.isErasedOrCovariantNarrow(scrutType, target)) {
                    w.flow.setBindingCap(scrutRef.sourceBinding(), Capability.CONST_BORROWED);
                }
                if (tt.nested() != null) {
                    Capability nestedCap =
                            target != null
                                    ? narrowedCapability(w, scrutType, target, scrutCap)
                                    : scrutCap;
                    evalPatternEffects(w, tt.nested(), scrutRef, scrutType, nestedCap, false);
                }
            }
            case TypedPattern.RecordDestructure rd -> {
                ValueRef subScrut = scrutRef;
                if (rd.wholeBinding() != null) {
                    boolean subBindings = false;
                    for (TypedPattern.FieldSubPattern f : rd.fields()) {
                        if (hasPatternBindings(f.pattern())) {
                            subBindings = true;
                            break;
                        }
                    }
                    ValueRef bound =
                            bindPatternRef(
                                    w, rd.wholeBinding(), scrutRef, isTopLevel, !subBindings);
                    w.flow.env.put(rd.wholeBinding(), bound);
                    w.flow.setBindingCap(
                            rd.wholeBinding(),
                            narrowedCapability(w, scrutType, rd.targetType(), scrutCap));
                    if (!bound.isEmpty()) {
                        subScrut = bound;
                    }
                }
                if (rd.targetType() != null
                        && isTopLevel
                        && scrutRef != null
                        && scrutRef.sourceBinding() != null
                        && w.ec.host.isErasedOrCovariantNarrow(scrutType, rd.targetType())) {
                    w.flow.setBindingCap(scrutRef.sourceBinding(), Capability.CONST_BORROWED);
                }
                if (rd.isJavaRecord()) {
                    for (java.lang.reflect.Method acc : rd.javaAccessors()) {
                        w.applyEffects(
                                w.ec.javaResolver
                                        .resolveJavaMethodProfile(
                                                acc.getDeclaringClass(), acc.getName(), acc)
                                        .effects());
                    }
                    w.flow.recordActiveTryUnwinds();
                }
                Capability effRecCap =
                        rd.targetType() != null
                                ? narrowedCapability(w, scrutType, rd.targetType(), scrutCap)
                                : scrutCap;
                for (TypedPattern.FieldSubPattern f : rd.fields()) {
                    Type subType = f.fieldType() != null ? f.fieldType() : Type.NULLABLE_ANY;
                    ReadResult fr = w.flow.heap.readField(subScrut, f.fieldName(), false);
                    w.flow.heap = fr.heap();
                    Capability fieldCap;
                    if (w.ec.javaResolver.isDeeplyImmutable(subType)) {
                        fieldCap = Capability.CONST_SHARED;
                    } else if (rd.isJavaRecord()) {
                        fieldCap =
                                effRecCap.guaranteesDeepImmutability()
                                        ? Capability.CONST_SHARED
                                        : Capability.CONST_BORROWED;
                    } else {
                        Type ownerType = rd.targetType() != null ? rd.targetType() : scrutType;
                        Capability declCap =
                                MemberReadEffectAnalyzer.resolveMemberFieldCapability(
                                        w, ownerType, f.fieldName());
                        fieldCap = Capability.adapt(effRecCap, declCap);
                    }
                    evalPatternEffects(w, f.pattern(), fr.value(), subType, fieldCap, false);
                }
            }
            case TypedPattern.SeqDestructure sd -> {
                ValueRef subScrut = scrutRef;
                if (sd.wholeBinding() != null) {
                    boolean subBindings = sd.restBinding() != null;
                    if (!subBindings) {
                        for (TypedPattern p : sd.prefix()) {
                            if (hasPatternBindings(p)) {
                                subBindings = true;
                                break;
                            }
                        }
                    }
                    ValueRef bound =
                            bindPatternRef(
                                    w, sd.wholeBinding(), scrutRef, isTopLevel, !subBindings);
                    w.flow.env.put(sd.wholeBinding(), bound);
                    w.flow.setBindingCap(
                            sd.wholeBinding(),
                            narrowedCapability(w, scrutType, sd.targetType(), scrutCap));
                    if (!bound.isEmpty()) {
                        subScrut = bound;
                    }
                }
                if (sd.targetType() != null
                        && isTopLevel
                        && scrutRef != null
                        && scrutRef.sourceBinding() != null
                        && w.ec.host.isErasedOrCovariantNarrow(scrutType, sd.targetType())) {
                    w.flow.setBindingCap(scrutRef.sourceBinding(), Capability.CONST_BORROWED);
                }
                w.recordTargetRead(subScrut, scrutType);
                if (!sd.isArray() && !sd.isTuple()) {
                    Class<?> listCls =
                            scrutType instanceof JavaInstanceType ji
                                            && java.util.List.class.isAssignableFrom(ji.type())
                                    ? ji.type()
                                    : java.util.List.class;
                    w.applyEffects(
                            w.ec.javaResolver
                                    .resolveJavaMethodProfile(
                                            listCls,
                                            "size",
                                            JavaEffectResolver.lookupPublicMethod(listCls, "size"))
                                    .effects());
                    if (!sd.prefix().isEmpty() || sd.hasRest()) {
                        w.applyEffects(
                                w.ec.javaResolver
                                        .resolveJavaMethodProfile(
                                                listCls,
                                                "get",
                                                JavaEffectResolver.lookupPublicMethod(
                                                        listCls, "get", int.class))
                                        .effects());
                    }
                    w.flow.recordActiveTryUnwinds();
                }
                Type elemType = sd.elementType() != null ? sd.elementType() : Type.NULLABLE_ANY;
                Capability effScrutCap =
                        sd.targetType() != null
                                ? narrowedCapability(w, scrutType, sd.targetType(), scrutCap)
                                : scrutCap;
                Capability elemCap = resolveSeqElemCap(w, scrutType, effScrutCap, elemType);
                List<TypedPattern> prefix = sd.prefix();
                TupleType tupScrut =
                        sd.isTuple() && scrutType instanceof TupleType t
                                ? t
                                : (sd.isTuple() && sd.targetType() instanceof TupleType t
                                        ? t
                                        : null);
                for (int i = 0; i < prefix.size(); i++) {
                    ReadResult er =
                            w.flow.heap.readElement(subScrut, "[lit:i:" + i + "]", Set.of());
                    w.flow.heap = er.heap();
                    Type slotType =
                            sd.isTuple() && i < sd.elementTypes().size()
                                    ? sd.elementTypes().get(i)
                                    : elemType;
                    Capability slotCap = elemCap;
                    if (sd.isTuple()) {
                        if (w.ec.javaResolver.isDeeplyImmutable(slotType)) {
                            slotCap = Capability.CONST_SHARED;
                        } else if (tupScrut != null && i < tupScrut.fixedPrefixCount()) {
                            slotCap =
                                    Capability.adapt(
                                            effScrutCap, tupScrut.elements().get(i).capability());
                        }
                    }
                    evalPatternEffects(w, prefix.get(i), er.value(), slotType, slotCap, false);
                }
                if (sd.restBinding() != null) {
                    BindingId rp = sd.restBinding();
                    int restSite = w.flow.syntheticSiteId(sd);
                    boolean immElem = w.ec.javaResolver.isDeeplyImmutable(elemType);
                    boolean restUnique =
                            immElem
                                    || (!effScrutCap.isConst()
                                            && subScrut.sourceBinding() == null
                                            && w.flow.heap.isDeeplyUnique(subScrut, Set.of()));
                    ValueRef restRef =
                            w.flow.allocate(
                                    restSite,
                                    restUnique ? Ownership.UNIQUE : Ownership.LOCAL_FRESH,
                                    null);
                    if (!immElem && !subScrut.isEmpty()) {
                        if (w.flow.heap.isOwnedShell(subScrut)) {
                            EffectEscapeRules.demoteKeepLocalFresh(w.state, subScrut);
                        }
                        ReadResult elemRead = w.flow.heap.readElement(subScrut, null, Set.of());
                        w.flow.heap = elemRead.heap();
                        w.flow.heap =
                                w.flow.heap.writeElement(
                                        restRef, null, elemRead.value(), restUnique, Set.of());
                    }
                    w.flow.env.put(rp, restRef);
                    BindingInfo restInfo = w.tree.bindingInfo(rp);
                    Type restType = restInfo != null ? restInfo.type() : null;
                    boolean restHasMutElem =
                            !immElem
                                    && resolveSeqElemCap(
                                                    w, restType, Capability.MUT_SHARED, elemType)
                                            .isMut();
                    Capability restCap;
                    if (immElem || (!restHasMutElem && elemCap == Capability.CONST_SHARED)) {
                        restCap = restUnique ? Capability.MUT_UNIQUE : Capability.MUT_SHARED;
                    } else if (!effScrutCap.isMut()) {
                        restCap =
                                effScrutCap.guaranteesDeepImmutability()
                                        ? Capability.CONST_SHARED
                                        : Capability.CONST_BORROWED;
                    } else {
                        restCap = restUnique ? Capability.MUT_UNIQUE : Capability.MUT_SHARED;
                    }
                    w.flow.setBindingCap(rp, restCap);
                }
            }
        }
    }

    /** Effects of {@code x in c} and {@code x not in c}, the same as {@code case in c}. */
    static EvalResult evalIn(CoreEffectAnalyzer w, TypedExpr.In in) {
        ValueRef valueRef = w.eval(in.left()).ref();
        w.flow.pushOperand(valueRef);
        try {
            applyMembershipEffects(
                    w,
                    in.membershipTarget(),
                    in,
                    in.right(),
                    w.eval(in.right()).ref(),
                    in.left(),
                    valueRef);
        } finally {
            w.flow.popOperand();
        }
        return EvalResult.EMPTY_CONST_SHARED;
    }

    private static void applyMembershipEffects(
            CoreEffectAnalyzer w,
            LoweringTargets.MembershipTarget mt,
            Object siteKey,
            TypedExpr container,
            ValueRef contRef,
            TypedExpr value,
            ValueRef valueRef) {
        if (mt == null) {
            return;
        }
        Type contType = w.effectiveType(container);
        w.recordTargetRead(contRef, contType);
        switch (mt.kind()) {
            case DYNAMIC -> {
                w.accum.deterministic = false;
                w.accum.nothrow = false;
                applyJavaMembership(w, java.util.Collection.class, "contains");
                applyJavaMembership(w, java.util.Map.class, "containsKey");
            }
            case COLLECTION, MAP -> {
                boolean map = mt.kind() == LoweringTargets.MembershipKind.MAP;
                String method = map ? "containsKey" : "contains";
                if (OperatorAndLoopEffectAnalyzer.applyOperatorMethodEffects(
                                w,
                                siteKey,
                                method,
                                container,
                                contRef,
                                w.capOf(container),
                                contType,
                                value,
                                valueRef,
                                value != null ? w.capOf(value) : null)
                        == null) {
                    org.babblelang.analysis.model.CoreCollectionSpec defSpec =
                            ConcreteCollectionNothrow.defaultCollectionKindOf(w, container);
                    Type keyOrElemT = ConcreteCollectionNothrow.containerTypeArg(contType, 0);
                    Type valT = value != null ? w.effectiveType(value) : Type.NULLABLE_ANY;
                    boolean concreteNothrow =
                            switch (defSpec) {
                                case LIST ->
                                        !map
                                                && keyOrElemT != null
                                                && w.ec.javaResolver
                                                        .equalityProfile(keyOrElemT, valT)
                                                        .isNothrow();
                                case SET ->
                                        !map
                                                && ConcreteCollectionNothrow.isNothrowHashEqKey(
                                                        w.ec, keyOrElemT, valT);
                                case MAP ->
                                        map
                                                && ConcreteCollectionNothrow.isNothrowHashEqKey(
                                                        w.ec, keyOrElemT, valT);
                                case null, default -> false;
                            };
                    if (!concreteNothrow) {
                        applyJavaMembership(
                                w,
                                contType instanceof JavaInstanceType ji
                                        ? ji.type()
                                        : (map ? java.util.Map.class : java.util.Collection.class),
                                method);
                    }
                }
            }
            case ARRAY -> {
                Type valType = value != null ? w.effectiveType(value) : Type.NULLABLE_ANY;
                Type elemType =
                        contType instanceof Type.Array arr ? arr.element() : Type.NULLABLE_ANY;
                w.applyEffects(w.ec.javaResolver.equalityProfile(valType, elemType));
            }
            case FLAGSET -> {}
            case RANGE -> {
                if (contType instanceof JavaInstanceType ji
                        && org.babblelang.runtime.jvm.Range.class.isAssignableFrom(ji.type())
                        && !ji.typeArguments().isEmpty()) {
                    Type elem = Type.withoutNull(ji.typeArguments().get(0));
                    if (!Type.isNumericScalar(elem)
                            && Type.unrefined(elem) != Type.CHAR
                            && elem != Type.STRING) {
                        w.applyEffects(w.ec.javaResolver.comparisonProfile(elem, elem));
                    }
                }
            }
        }
        w.flow.recordActiveTryUnwinds();
    }

    private static void applyJavaMembership(CoreEffectAnalyzer w, Class<?> cls, String method) {
        w.applyEffects(
                w.ec.javaResolver
                        .resolveJavaMethodProfile(
                                cls,
                                method,
                                JavaEffectResolver.lookupPublicMethod(cls, method, Object.class))
                        .effects());
    }

    // ---------------------------------------------------------------- case-expression purity

    static void reportCaseViolation(CoreEffectAnalyzer w, String msg, Object at) {
        for (CasePureFrame f : w.casePureStack) {
            f.reportedViolation = true;
        }
        w.reportCasePureOnce(msg, at);
    }

    private static boolean isKeyInsideFrame(CoreEffectAnalyzer w, Object key, CasePureFrame frame) {
        if (key instanceof BindingId decl) {
            BindingInfo info = w.tree.bindingInfo(decl);
            return info != null && frame.rootSpan.contains(info.span());
        }
        if (key instanceof TypedExpr e) {
            return frame.rootSpan.contains(e.span());
        }
        if (key instanceof SourceSpan sp) {
            return frame.rootSpan.contains(sp);
        }
        return false;
    }

    static boolean isOwnedInsideCaseExpr(
            CoreEffectAnalyzer w, ValueRef target, CasePureFrame frame, boolean shallow) {
        if (target == null || target.isEmpty()) {
            return false;
        }
        RootSummary own = w.flow.heap.owners(target.nodes(), shallow);
        if (!own.isEmpty()) {
            return false;
        }
        boolean owned =
                w.flow.heap.isDeeplyUnique(target, Set.of())
                        || (shallow && w.flow.heap.isOwnedShell(target));
        if (!owned) {
            return false;
        }
        if (target.sourceBinding() != null) {
            return isKeyInsideFrame(w, target.sourceBinding(), frame);
        }
        for (NodeId n : target.nodes()) {
            if (n instanceof NodeId.AllocSite as) {
                SourceSpan sp = w.allocSpan(as.typedNodeId());
                if (sp == null || !frame.rootSpan.contains(sp)) {
                    return false;
                }
            } else {
                return false;
            }
        }
        return true;
    }

    static void checkCaseVarAssign(
            CoreEffectAnalyzer w, BindingId decl, String name, TypedExpr at) {
        if (w.casePureStack.isEmpty()) {
            return;
        }
        if (decl == null || !isKeyInsideFrame(w, decl, w.casePureStack.peek())) {
            reportCaseViolation(
                    w, "Case expression must be pure: cannot assign to variable " + name, at);
        }
    }

    static void checkCaseConstructingFieldAssign(
            CoreEffectAnalyzer w, TypedExpr recv, String fieldName, TypedExpr at) {
        if (w.casePureStack.isEmpty()) {
            return;
        }
        TypedExpr u = CoreEffectAnalyzer.unwrapParens(recv);
        int ownerTid = u instanceof TypedExpr.ThisRef t ? t.ownerTypeDeclId() : -1;
        TypedTypeDecl td = ownerTid > 0 ? w.tree.typeDecl(ownerTid) : null;
        if (td == null || !w.casePureStack.peek().rootSpan.contains(td.span())) {
            reportCaseViolation(
                    w,
                    "Case expression must be pure: cannot perform field assignment ." + fieldName,
                    at);
        }
    }

    static void checkCaseFieldAssign(CoreEffectAnalyzer w, String fieldName, TypedExpr at) {
        if (w.casePureStack.isEmpty()) {
            return;
        }
        reportCaseViolation(
                w,
                "Case expression must be pure: cannot perform field assignment ." + fieldName,
                at);
    }

    static void checkCaseTargetMutation(
            CoreEffectAnalyzer w, ValueRef target, String reason, SourceSpan at, boolean shallow) {
        if (w.casePureStack.isEmpty()) {
            return;
        }
        if (!isOwnedInsideCaseExpr(w, target, w.casePureStack.peek(), shallow)) {
            reportCaseViolation(w, "Case expression must be pure: cannot perform " + reason, at);
        }
    }

    static void checkCaseConsume(
            CoreEffectAnalyzer w, BindingId decl, String verb, String label, SourceSpan at) {
        if (w.casePureStack.isEmpty() || decl == null) {
            return;
        }
        if (!isKeyInsideFrame(w, decl, w.casePureStack.peek())) {
            reportCaseViolation(
                    w, "Case expression must be pure: cannot " + verb + " variable " + label, at);
        }
    }

    static void checkCaseForwardedCallback(CoreEffectAnalyzer w, TypedExpr expr) {
        if (w.casePureStack.isEmpty()) {
            return;
        }
        reportCaseViolation(
                w,
                "Case expression must be pure: cannot invoke calling parameter "
                        + w.tree.exprLabel(expr),
                expr);
    }

    static void checkCaseFrameWrite(CoreEffectAnalyzer w, SourceSpan at) {
        if (w.casePureStack.isEmpty()) {
            return;
        }
        SourceSpan reportAt = at != null ? at : w.casePureStack.peek().rootSpan;
        reportCaseViolation(
                w,
                "Case expression must be pure: cannot mutate outer variable via closure",
                reportAt);
    }

    static void checkCaseControlFlow(CoreEffectAnalyzer w, TypedExpr at, String kind) {
        if (w.casePureStack.isEmpty()) {
            return;
        }
        if ("return".equals(kind)) {
            reportCaseViolation(
                    w, "Case expression must be pure: cannot return from case expression", at);
            return;
        }
        LoopId targetLoop =
                at instanceof TypedExpr.Break brk
                        ? brk.targetLoop()
                        : (at instanceof TypedExpr.Continue cont ? cont.targetLoop() : null);
        if (targetLoop == null || !w.casePureStack.peek().innerLoops.contains(targetLoop)) {
            reportCaseViolation(
                    w,
                    "Case expression must be pure: cannot " + kind + " out of case expression",
                    at);
        }
    }
}
