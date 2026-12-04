package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.BindingInfo;
import org.babblelang.analysis.typed.LoopId;
import org.babblelang.analysis.typed.SourceSpan;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedPattern;
import org.babblelang.analysis.typed.TypedTreeWalk;
import org.babblelang.analysis.typed.TypedTypeDecl;

/**
 * AST-free effect, ownership, and case-expression purity analysis for {@code match} expressions
 * ({@code BIP038}, {@code BIP053-I1}).
 *
 * <p>Every {@code case} pattern expression and {@code if} guard must be side-effect-free (pure): no
 * I/O, no mutation of enclosing variables, fields, parameters, {@code this}, collections, or
 * external state, no moving/freezing/consuming outer {@code unique} variables, no invoking {@code
 * calling}-forwarded callbacks, and no non-local {@code return}/{@code break}/{@code continue}.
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

    static Reachability.Origin evalMatch(CoreEffectAnalyzer w, TypedExpr.Match ctx) {
        Reachability.Origin scrutOrig = w.eval(ctx.scrutinee());
        Type scrutType = w.effectiveType(ctx.scrutinee());
        if (ctx.elseArm() == null
                && MatchExhaustiveness.containsExternalClosedJavaType(scrutType)) {
            // Runtime defense-in-depth throw if external Java enum/sealed adds a variant (BIP038
            // §5.3).
            w.accum.nothrow = false;
        }
        Reachability.Origin activeScrutOrig = scrutOrig;
        Map<Object, Reachability.Origin> fallthroughEnv = new HashMap<>(w.flow.env);
        List<Map<Object, Reachability.Origin>> armEnvs = new ArrayList<>();
        Reachability.Origin resultOrig = null;
        List<Reachability.Origin> armOrigins = new ArrayList<>();

        Object scrutKey = resolveSimpleScrutineeKey(ctx.scrutinee());
        for (TypedExpr.TypedMatchArm arm : ctx.arms()) {
            w.flow.env = new HashMap<>(fallthroughEnv);
            List<Object> addedReadOnly = new ArrayList<>();
            Set<LoopId> patLoops = collectLoopsInPattern(arm.pattern());
            runCasePure(
                    w,
                    arm.pattern().span(),
                    patLoops,
                    () -> {
                        evalPatternEffects(
                                w,
                                arm.pattern(),
                                activeScrutOrig,
                                scrutType,
                                true,
                                scrutKey,
                                addedReadOnly);
                        return null;
                    });
            if (arm.guard() != null) {
                Map<Object, Reachability.Origin> postPatternEnv = new HashMap<>(w.flow.env);
                Set<LoopId> guardLoops = collectLoopsInExpr(arm.guard());
                runCasePure(
                        w,
                        arm.guard().span(),
                        guardLoops,
                        () -> {
                            w.eval(arm.guard());
                            return null;
                        });
                // Guard cannot mutate or move outer/pattern state; restore pre-guard ownership so
                // confined guard-local aliases do not spuriously demote outer unique bindings.
                w.flow.env = postPatternEnv;
            }
            Reachability.Origin armOrig;
            try {
                armOrig = w.eval(arm.body());
                if (!addedReadOnly.isEmpty()
                        && EffectEscapeRules.touchesReadOnlyNarrowed(w.state, armOrig)
                        && w.flow.discardedExprKey != CoreEffectAnalyzer.unwrapParens(ctx)) {
                    w.reportOnce(
                            "Type error: cannot escape erased narrowed value from match arm",
                            arm.span());
                }
            } finally {
                for (Object k : addedReadOnly) {
                    w.flow.readOnlyNarrowedKeys.remove(k);
                }
            }
            armEnvs.add(w.flow.env);
            armOrigins.add(armOrig);
            resultOrig = resultOrig == null ? armOrig : resultOrig.join(armOrig);
        }
        if (ctx.elseArm() != null) {
            w.flow.env = new HashMap<>(fallthroughEnv);
            TypedExpr.TypedMatchElse elseArm = ctx.elseArm();
            if (elseArm.binding() != null) {
                w.flow.env.put(
                        elseArm.binding(),
                        bindPatternOrigin(w, elseArm.binding(), activeScrutOrig, true, true));
            }
            Reachability.Origin elseOrig = w.eval(elseArm.body());
            armEnvs.add(w.flow.env);
            armOrigins.add(elseOrig);
            resultOrig = resultOrig == null ? elseOrig : resultOrig.join(elseOrig);
        } else {
            armEnvs.add(fallthroughEnv);
        }
        Map<Object, Reachability.Origin> merged = armEnvs.get(0);
        for (int i = 1; i < armEnvs.size(); i++) {
            merged = w.mergeEnvs(merged, armEnvs.get(i));
        }
        w.flow.env = merged;
        return resultOrig != null
                ? EffectEscapeRules.settleBranchValues(w.state, armOrigins, resultOrig)
                : Reachability.Origin.IMMUTABLE;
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

    private static Reachability.Origin bindPatternOrigin(
            CoreEffectAnalyzer w,
            BindingId decl,
            Reachability.Origin sourceOrig,
            boolean isTopLevel,
            boolean allowUnique) {
        BindingInfo info = decl != null ? w.tree.bindingInfo(decl) : null;
        Type boundType = info != null ? info.type() : null;
        if (boundType == null || w.ec.javaResolver.isDeeplyImmutable(boundType)) {
            return Reachability.Origin.IMMUTABLE;
        }
        if (sourceOrig.moved) {
            return Reachability.Origin.MOVED;
        }
        if (allowUnique && isTopLevel && sourceOrig.unique && sourceOrig.uniqueOwner == null) {
            return new Reachability.Origin(
                    (BitSet) sourceOrig.params.clone(),
                    sourceOrig.aliasesThis,
                    sourceOrig.external,
                    true,
                    sourceOrig.elements(),
                    false,
                    decl,
                    Set.of(decl),
                    new Reachability.PathKey(decl, List.of()));
        }
        Reachability.Origin flat = sourceOrig.flattenElements();
        Set<Object> keys = new HashSet<>(flat.directKeys);
        keys.add(decl);
        Set<Reachability.PathKey> paths = new HashSet<>(sourceOrig.paths);
        paths.add(new Reachability.PathKey(decl, List.of()));
        Reachability.Origin bound =
                new Reachability.Origin(
                        (BitSet) flat.params.clone(),
                        flat.aliasesThis,
                        flat.external,
                        false,
                        sourceOrig.elements(),
                        false,
                        null,
                        Set.copyOf(keys),
                        Set.copyOf(paths),
                        sourceOrig.elementPaths);
        if (isTopLevel) {
            return bound;
        }
        Reachability.Origin element = sourceOrig.deriveProjection(false);
        return bound.join(element.owned() ? element.withoutUnique() : element);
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

    private static Object resolveSimpleScrutineeKey(TypedExpr scrutinee) {
        TypedExpr u = CoreEffectAnalyzer.unwrapParens(scrutinee);
        if (u instanceof TypedExpr.VarRef ref && ref.binding() != null) {
            return ref.binding();
        }
        return null;
    }

    private static void markReadOnlyNarrowedIfUnsound(
            CoreEffectAnalyzer w,
            Type before,
            Type target,
            Object key,
            List<Object> addedReadOnly) {
        if (key != null
                && before != null
                && target != null
                && w.ec.host.isUnsoundMutableNarrow(before, target)
                && !w.flow.readOnlyNarrowedKeys.contains(key)) {
            w.flow.readOnlyNarrowedKeys.add(key);
            if (addedReadOnly != null) {
                addedReadOnly.add(key);
            }
        }
    }

    private static void evalPatternEffects(
            CoreEffectAnalyzer w,
            TypedPattern pat,
            Reachability.Origin scrutOrig,
            Type scrutType,
            boolean isTopLevel) {
        evalPatternEffects(w, pat, scrutOrig, scrutType, isTopLevel, null, null);
    }

    private static void evalPatternEffects(
            CoreEffectAnalyzer w,
            TypedPattern pat,
            Reachability.Origin scrutOrig,
            Type scrutType,
            boolean isTopLevel,
            Object scrutKey,
            List<Object> addedReadOnly) {
        if (pat == null) {
            return;
        }
        switch (pat) {
            case TypedPattern.Or or -> {
                for (TypedPattern alt : or.alternatives()) {
                    evalPatternEffects(
                            w, alt, scrutOrig, scrutType, isTopLevel, scrutKey, addedReadOnly);
                }
            }
            case TypedPattern.Range r -> {
                w.eval(r.low());
                w.eval(r.high());
                if (r.step() != null) {
                    w.eval(r.step());
                    if (!CoreEffectAnalyzer.isPositiveIntegerConstant(r.step())) {
                        w.accum.nothrow = false;
                    }
                }
                if (r.elemKind() == PrimitiveKind.NONE && !r.stringElement()) {
                    Type elem = Type.withoutNull(scrutType);
                    w.applyEffects(w.ec.javaResolver.comparisonProfile(elem, elem));
                }
            }
            case TypedPattern.Value v -> {
                if (v.expr() != null) {
                    w.eval(v.expr());
                    w.applyEffects(
                            w.ec.javaResolver.equalityProfile(
                                    scrutType, w.effectiveType(v.expr())));
                }
            }
            case TypedPattern.Relational rp -> {
                w.eval(rp.rhs());
                Type rhsType = w.effectiveType(rp.rhs());
                String op = rp.op();
                if ("==".equals(op) || "!=".equals(op) || "<>".equals(op)) {
                    w.applyEffects(w.ec.javaResolver.equalityProfile(scrutType, rhsType));
                } else {
                    w.applyEffects(
                            w.ec.javaResolver.comparisonProfile(
                                    Type.withoutNull(scrutType), rhsType));
                }
            }
            case TypedPattern.InCollection mp ->
                    applyMembershipEffects(
                            w,
                            mp.membershipTarget(),
                            mp.span(),
                            mp.container(),
                            w.eval(mp.container()),
                            null,
                            scrutOrig);
            case TypedPattern.Bind bp -> {
                if (bp.binding() == null) {
                    // Wildcard `_`
                    break;
                }
                boolean subBindings = hasPatternBindings(bp.nested());
                Reachability.Origin bound =
                        bindPatternOrigin(w, bp.binding(), scrutOrig, isTopLevel, !subBindings);
                w.flow.env.put(bp.binding(), bound);
                Type target = bp.targetType();
                if (target != null && bp.hasExplicitTypeTest()) {
                    markReadOnlyNarrowedIfUnsound(
                            w, scrutType, target, bp.binding(), addedReadOnly);
                    if (isTopLevel) {
                        markReadOnlyNarrowedIfUnsound(
                                w, scrutType, target, scrutKey, addedReadOnly);
                    }
                }
                if (bp.nested() != null) {
                    Reachability.Origin subScrut =
                            bound != Reachability.Origin.IMMUTABLE ? bound : scrutOrig;
                    evalPatternEffects(w, bp.nested(), subScrut, scrutType, false);
                }
            }
            case TypedPattern.TypeTest tt -> {
                Type target = tt.targetType();
                if (target != null && isTopLevel) {
                    markReadOnlyNarrowedIfUnsound(w, scrutType, target, scrutKey, addedReadOnly);
                }
                if (tt.nested() != null) {
                    evalPatternEffects(w, tt.nested(), scrutOrig, scrutType, false);
                }
            }
            case TypedPattern.RecordDestructure rd -> {
                Reachability.Origin subScrut = scrutOrig;
                if (rd.wholeBinding() != null) {
                    boolean subBindings = false;
                    for (TypedPattern.FieldSubPattern f : rd.fields()) {
                        if (hasPatternBindings(f.pattern())) {
                            subBindings = true;
                            break;
                        }
                    }
                    Reachability.Origin bound =
                            bindPatternOrigin(
                                    w, rd.wholeBinding(), scrutOrig, isTopLevel, !subBindings);
                    w.flow.env.put(rd.wholeBinding(), bound);
                    if (rd.targetType() != null) {
                        markReadOnlyNarrowedIfUnsound(
                                w, scrutType, rd.targetType(), rd.wholeBinding(), addedReadOnly);
                    }
                    if (bound != Reachability.Origin.IMMUTABLE) {
                        subScrut = bound;
                    }
                }
                if (rd.targetType() != null && isTopLevel) {
                    markReadOnlyNarrowedIfUnsound(
                            w, scrutType, rd.targetType(), scrutKey, addedReadOnly);
                }
                if (rd.isJavaRecord()) {
                    for (java.lang.reflect.Method acc : rd.javaAccessors()) {
                        w.applyEffects(
                                w.ec.javaResolver
                                        .resolveJavaMethodProfile(
                                                acc.getDeclaringClass(), acc.getName(), acc)
                                        .effects());
                    }
                }
                for (TypedPattern.FieldSubPattern f : rd.fields()) {
                    Type subType = f.fieldType() != null ? f.fieldType() : Type.NULLABLE_ANY;
                    evalPatternEffects(w, f.pattern(), subScrut, subType, false);
                }
            }
            case TypedPattern.SeqDestructure sd -> {
                Reachability.Origin subScrut = scrutOrig;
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
                    Reachability.Origin bound =
                            bindPatternOrigin(
                                    w, sd.wholeBinding(), scrutOrig, isTopLevel, !subBindings);
                    w.flow.env.put(sd.wholeBinding(), bound);
                    if (sd.targetType() != null) {
                        markReadOnlyNarrowedIfUnsound(
                                w, scrutType, sd.targetType(), sd.wholeBinding(), addedReadOnly);
                    }
                    if (bound != Reachability.Origin.IMMUTABLE) {
                        subScrut = bound;
                    }
                }
                if (sd.targetType() != null && isTopLevel) {
                    markReadOnlyNarrowedIfUnsound(
                            w, scrutType, sd.targetType(), scrutKey, addedReadOnly);
                }
                w.recordTargetRead(subScrut, scrutType);
                if (!sd.isArray()) {
                    Class<?> listCls =
                            TypeAlgebra.unwrapFrozen(scrutType) instanceof Type.JavaInstance ji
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
                }
                Type elemType = sd.elementType() != null ? sd.elementType() : Type.NULLABLE_ANY;
                for (TypedPattern p : sd.prefix()) {
                    evalPatternEffects(w, p, subScrut, elemType, false);
                }
                if (sd.restBinding() != null) {
                    BindingId rp = sd.restBinding();
                    Reachability.Provenance elemProv = Reachability.Provenance.EMPTY;
                    Set<Reachability.PathKey> restElemPaths = Set.of();
                    boolean restUnique = true;
                    if (!w.ec.javaResolver.isDeeplyImmutable(elemType)) {
                        Reachability.Origin flat = subScrut.flattenElements();
                        elemProv =
                                new Reachability.Provenance(
                                        flat.params, flat.aliasesThis, flat.external);
                        restElemPaths =
                                Reachability.unionPaths(
                                        Reachability.truncatePaths(
                                                subScrut.paths, subScrut.directKeys),
                                        subScrut.elementPaths);
                        restUnique = subScrut.unique && subScrut.uniqueOwner == null;
                    }
                    w.flow.env.put(
                            rp,
                            new Reachability.Origin(
                                    Reachability.Origin.EMPTY_BITS,
                                    false,
                                    false,
                                    restUnique,
                                    elemProv,
                                    false,
                                    rp,
                                    Set.of(rp),
                                    Set.of(new Reachability.PathKey(rp, List.of())),
                                    restElemPaths));
                }
            }
        }
    }

    /** Effects of {@code x in c} and {@code x not in c}, the same as {@code case in c}. */
    static Reachability.Origin evalIn(CoreEffectAnalyzer w, TypedExpr.In in) {
        Reachability.Origin valueOrig = w.eval(in.left());
        applyMembershipEffects(
                w, in.membershipTarget(), in, in.right(), w.eval(in.right()), in.left(), valueOrig);
        return Reachability.Origin.IMMUTABLE;
    }

    private static void applyMembershipEffects(
            CoreEffectAnalyzer w,
            LoweringTargets.MembershipTarget mt,
            Object siteKey,
            TypedExpr container,
            Reachability.Origin contOrig,
            TypedExpr value,
            Reachability.Origin valueOrig) {
        if (mt == null) {
            return;
        }
        Type contType = w.effectiveType(container);
        w.recordTargetRead(contOrig, contType);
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
                                w, siteKey, method, container, contOrig, contType, value, valueOrig)
                        == null) {
                    Type unwrapped = TypeAlgebra.unwrapFrozen(contType);
                    applyJavaMembership(
                            w,
                            unwrapped instanceof Type.JavaInstance ji
                                    ? ji.type()
                                    : (map ? java.util.Map.class : java.util.Collection.class),
                            method);
                }
            }
            case ARRAY -> {
                Type valType = value != null ? w.effectiveType(value) : Type.NULLABLE_ANY;
                Type unwrapped = TypeAlgebra.unwrapFrozen(contType);
                Type elemType =
                        unwrapped instanceof Type.Array arr ? arr.element() : Type.NULLABLE_ANY;
                w.applyEffects(w.ec.javaResolver.equalityProfile(valType, elemType));
            }
            case RANGE -> {
                Type unwrapped = TypeAlgebra.unwrapFrozen(contType);
                if (unwrapped instanceof Type.JavaInstance ji
                        && org.babblelang.runtime.jvm.Range.class.isAssignableFrom(ji.type())
                        && !ji.typeArguments().isEmpty()) {
                    Type elem = Type.withoutNull(ji.typeArguments().get(0));
                    if (!Type.isNumericScalar(elem) && elem != Type.CHAR && elem != Type.STRING) {
                        w.applyEffects(w.ec.javaResolver.comparisonProfile(elem, elem));
                    }
                }
            }
        }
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
            CoreEffectAnalyzer w,
            Reachability.Origin target,
            CasePureFrame frame,
            boolean shallow) {
        if (!(target.unique || (target.localFresh() && shallow))
                || target.external
                || !target.params.isEmpty()
                || target.aliasesThis) {
            return false;
        }
        if (!shallow && target.hasElementTaint()) {
            return false;
        }
        if (target.uniqueOwner != null) {
            return isKeyInsideFrame(w, target.uniqueOwner, frame);
        }
        if (target.directKeys.isEmpty()) {
            return false;
        }
        for (Object k : target.directKeys) {
            if (!isKeyInsideFrame(w, k, frame)) {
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
            CoreEffectAnalyzer w,
            Reachability.Origin target,
            String reason,
            SourceSpan at,
            boolean shallow) {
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
