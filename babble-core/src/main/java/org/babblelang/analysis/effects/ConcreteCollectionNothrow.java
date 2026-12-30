package org.babblelang.analysis.effects;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.babblelang.analysis.model.CallableSummary;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.CoreCollectionSpec;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.JavaCallProfile;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.BindingInfo;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.analysis.typed.TypedTreeWalk;
import org.babblelang.analysis.typed.TypedTypeDecl;
import org.babblelang.analysis.types.PureOperatorRules;

/**
 * Concrete default collection ({@code list} → {@code ArrayList}, {@code set} → {@code
 * LinkedHashSet}, {@code map} → {@code LinkedHashMap}, {@code entry}) {@code nothrow} provenance
 * and symmetric {@code for}-loop non-mutation verification ({@code BIP096-I6}, {@code D3}, {@code
 * D6}, {@code D9}, {@code D10}).
 */
public final class ConcreteCollectionNothrow {
    private ConcreteCollectionNothrow() {}

    private static final Set<String> VIEW_FACTORY_METHODS =
            Set.of(
                    "subList",
                    "reversed",
                    "entrySet",
                    "keySet",
                    "values",
                    "iterator",
                    "listIterator");

    private static final Set<String> READ_ONLY_COLLECTION_METHODS =
            Set.of(
                    "get",
                    "at",
                    "size",
                    "isEmpty",
                    "contains",
                    "containsAll",
                    "indexOf",
                    "lastIndexOf",
                    "getFirst",
                    "getLast",
                    "getOrDefault",
                    "containsKey",
                    "containsValue",
                    "keySet",
                    "values",
                    "entrySet",
                    "getKey",
                    "getValue",
                    "equals",
                    "hashCode",
                    "toString",
                    "toArray",
                    "copy",
                    "slice");

    record ConcreteForTarget(
            TypedExpr backingExpr, CoreCollectionSpec backingKind, boolean isEntrySet) {}

    /**
     * Extracts the concrete default collection kind when {@code expr} is a direct built-in {@code
     * list(...)} / {@code set(...)} / {@code map(...)} / {@code entry(...)} factory (or {@code
     * freeze(...)} wrapping one, or {@code new java.util.ArrayList(...)}).
     */
    private static TypedExpr copyCallReceiver(TypedExpr expr) {
        if (expr instanceof TypedExpr.InvokeValue iv && iv.args().isEmpty()) {
            TypedExpr callee = unwrapTransparentAndFreeze(iv.calleeExpr());
            if (callee instanceof TypedExpr.FieldRead fr
                    && !fr.safeNull()
                    && "copy".equals(fr.fieldName())) {
                return fr.receiver();
            }
        }
        return null;
    }

    public static CoreCollectionSpec extractDirectFactoryKind(TypedExpr expr) {
        TypedExpr cur = unwrapTransparentAndFreeze(expr);
        TypedExpr copyRecv = copyCallReceiver(cur);
        while (copyRecv != null) {
            cur = unwrapTransparentAndFreeze(copyRecv);
            copyRecv = copyCallReceiver(cur);
        }
        if (cur == null) {
            return null;
        }
        if (cur instanceof TypedExpr.CollectionNew cn && cn.spec() != null) {
            return switch (cn.spec()) {
                case LIST, SET, MAP, ENTRY -> cn.spec();
                default -> null;
            };
        }
        if (cur instanceof TypedExpr.InvokeValue iv
                && iv.calleeExpr().type() instanceof Type.CoreCollection cc) {
            CoreCollectionSpec spec = CoreCollectionSpec.of(cc.kind());
            if (spec == CoreCollectionSpec.LIST
                    || spec == CoreCollectionSpec.SET
                    || spec == CoreCollectionSpec.MAP
                    || spec == CoreCollectionSpec.ENTRY) {
                return spec;
            }
        }
        return null;
    }

    static void seedImmutableDefaultCollections(EffectChecker ec, TypedProgramTree tree) {
        ec.immutableDefaultCollectionDefs.clear();
        if (tree == null) {
            return;
        }
        for (TypedExpr stmt : tree.topLevelStatements()) {
            scanImmutableCollectionDefs(ec, tree, stmt);
        }
        for (TypedTypeDecl td : tree.types()) {
            for (TypedExpr stmt : td.bodyStatements()) {
                scanImmutableCollectionDefs(ec, tree, stmt);
            }
            for (TypedExpr stmt : td.staticStatements()) {
                scanImmutableCollectionDefs(ec, tree, stmt);
            }
        }
        for (TypedCallable c : tree.callables()) {
            if (c.body() != null) {
                scanImmutableCollectionDefs(ec, tree, c.body());
            }
        }
    }

    private static void scanImmutableCollectionDefs(
            EffectChecker ec, TypedProgramTree tree, TypedExpr expr) {
        if (expr == null) {
            return;
        }
        if (expr instanceof TypedExpr.LocalDecl def
                && !def.isVar()
                && def.defKind() != LoweringTargets.DefKind.MEMBER
                && def.defKind() != LoweringTargets.DefKind.REQUIRED
                && def.binding() != null
                && def.init() != null) {
            BindingInfo info = tree.bindingInfo(def.binding());
            if (info == null || (!info.isVar() && !info.isReassigned())) {
                CoreCollectionSpec spec = extractDirectFactoryKind(def.init());
                if (spec != null) {
                    ec.immutableDefaultCollectionDefs.put(def.binding(), spec);
                }
            }
        }
        TypedTreeWalk.forEachChild(expr, child -> scanImmutableCollectionDefs(ec, tree, child));
    }

    static CoreCollectionSpec defaultCollectionKindOf(CoreEffectAnalyzer w, TypedExpr expr) {
        TypedExpr cur = unwrapTransparentAndFreeze(expr);
        if (cur == null) {
            return null;
        }
        CoreCollectionSpec direct = extractDirectFactoryKind(cur);
        if (direct != null) {
            return direct;
        }
        if (cur instanceof TypedExpr.VarRef vr
                && vr.checkedType() == null
                && vr.binding() != null) {
            BindingId trackable = NothrowGuardAnalysis.trackableBinding(w, vr);
            if (trackable != null) {
                CoreCollectionSpec tracked = w.flow.defaultCollections.get(trackable);
                if (tracked != null) {
                    return tracked;
                }
            }
            CoreCollectionSpec imm = w.ec.immutableDefaultCollectionDefs.get(vr.binding());
            if (imm != null) {
                BindingInfo info = w.tree.bindingInfo(vr.binding());
                if (info == null || (!info.isVar() && !info.isReassigned())) {
                    return imm;
                }
            }
        }
        if (cur instanceof TypedExpr.FieldRead fr
                && !fr.safeNull()
                && fr.checkedType() == null
                && fr.receiver() != null) {
            return fieldDefaultCollectionKind(w, fr.receiver(), fr.fieldName());
        }
        TypedExpr copyRecv = copyCallReceiver(cur);
        if (copyRecv != null) {
            CoreCollectionSpec rk = defaultCollectionKindOf(w, copyRecv);
            if (rk == CoreCollectionSpec.LIST
                    || rk == CoreCollectionSpec.SET
                    || rk == CoreCollectionSpec.MAP) {
                return rk;
            }
        }
        return null;
    }

    private static CoreCollectionSpec fieldDefaultCollectionKind(
            CoreEffectAnalyzer w, TypedExpr recv, String fieldName) {
        Type rt = w.effectiveType(recv);
        if (rt == null || rt == Type.ERROR || Type.containsNull(rt)) {
            return null;
        }
        List<Type> members = Type.membersOf(rt);
        if (members.isEmpty()) {
            return null;
        }
        CoreCollectionSpec agreed = null;
        for (Type m : members) {
            if (!(m instanceof InstanceType inst) || inst.descriptor().isInterface()) {
                return null;
            }
            TypeDescriptor.Member mem = w.ec.host.findMember(inst.descriptor(), fieldName);
            if (mem == null
                    || mem.isMutable()
                    || mem.isMethod()
                    || mem.defaultCollectionKind == null) {
                return null;
            }
            if (agreed == null) {
                agreed = mem.defaultCollectionKind;
            } else if (agreed != mem.defaultCollectionKind) {
                return null;
            }
        }
        return agreed;
    }

    static boolean isNothrowHashEqKey(EffectChecker ec, Type keyType, Type argType) {
        if (keyType == null || argType == null || keyType == Type.ERROR || argType == Type.ERROR) {
            return false;
        }
        return ec.javaResolver.hashCodeProfile(keyType).isNothrow()
                && ec.javaResolver.hashCodeProfile(argType).isNothrow()
                && ec.javaResolver.equalityProfile(keyType, argType).isNothrow();
    }

    static Type containerTypeArg(Type recvType, int index) {
        Type u = Type.withoutNull(recvType);
        if (u instanceof JavaInstanceType ji && index < ji.typeArguments().size()) {
            return ji.typeArguments().get(index);
        }
        if (u instanceof Type.Union union && !union.members().isEmpty()) {
            List<Type> parts = new ArrayList<>(union.members().size());
            for (Type m : union.members()) {
                Type ta = containerTypeArg(m, index);
                if (ta == null) {
                    return null;
                }
                parts.add(ta);
            }
            return Type.union(parts);
        }
        return null;
    }

    static boolean isConcreteCollectionMethodNothrow(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            TypedExpr.CallCollection cc,
            TypedExpr[] argExprs) {
        if (cc.safeNull() || cc.calleeCheckedType() != null) {
            return false;
        }
        for (TypedExpr.CallArg a : cc.args()) {
            if (a.isSpread() || a.checkedType() != null) {
                return false;
            }
        }
        CoreCollectionSpec spec = defaultCollectionKindOf(w, cc.receiver());
        if (spec == null) {
            return false;
        }
        String m = cc.methodName();
        Type recvType = w.effectiveType(cc.receiver());
        return switch (spec) {
            case LIST ->
                    switch (argExprs.length) {
                        case 0 ->
                                "size".equals(m)
                                        || "isEmpty".equals(m)
                                        || "clear".equals(m)
                                        || "reversed".equals(m);
                        case 1 -> {
                            if ("add".equals(m)) {
                                yield true;
                            }
                            if ("get".equals(m) || "at".equals(m) || "removeAt".equals(m)) {
                                yield NothrowGuardAnalysis.isProvenInBounds(
                                        w, cc.receiver(), argExprs[0]);
                            }
                            if ("contains".equals(m)
                                    || "indexOf".equals(m)
                                    || "lastIndexOf".equals(m)) {
                                Type elemT = containerTypeArg(recvType, 0);
                                yield elemT != null
                                        && ec.javaResolver
                                                .equalityProfile(
                                                        elemT, w.effectiveType(argExprs[0]))
                                                .isNothrow();
                            }
                            yield false;
                        }
                        case 2 ->
                                "set".equals(m)
                                        && NothrowGuardAnalysis.isProvenInBounds(
                                                w, cc.receiver(), argExprs[0]);
                        default -> false;
                    };
            case SET ->
                    switch (argExprs.length) {
                        case 0 -> "size".equals(m) || "isEmpty".equals(m) || "clear".equals(m);
                        case 1 ->
                                ("contains".equals(m) || "add".equals(m) || "remove".equals(m))
                                        && isNothrowHashEqKey(
                                                ec,
                                                containerTypeArg(recvType, 0),
                                                w.effectiveType(argExprs[0]));
                        default -> false;
                    };
            case MAP ->
                    switch (argExprs.length) {
                        case 0 ->
                                "size".equals(m)
                                        || "isEmpty".equals(m)
                                        || "clear".equals(m)
                                        || "keySet".equals(m)
                                        || "values".equals(m)
                                        || "entrySet".equals(m);
                        case 1 -> {
                            if ("get".equals(m) || "containsKey".equals(m) || "remove".equals(m)) {
                                yield isNothrowHashEqKey(
                                        ec,
                                        containerTypeArg(recvType, 0),
                                        w.effectiveType(argExprs[0]));
                            }
                            if ("containsValue".equals(m)) {
                                Type valT = containerTypeArg(recvType, 1);
                                yield valT != null
                                        && ec.javaResolver
                                                .equalityProfile(valT, w.effectiveType(argExprs[0]))
                                                .isNothrow();
                            }
                            yield false;
                        }
                        case 2 ->
                                ("getOrDefault".equals(m)
                                                || "put".equals(m)
                                                || "putIfAbsent".equals(m))
                                        && isNothrowHashEqKey(
                                                ec,
                                                containerTypeArg(recvType, 0),
                                                w.effectiveType(argExprs[0]));
                        default -> false;
                    };
            case ENTRY -> argExprs.length == 0 && ("getKey".equals(m) || "getValue".equals(m));
            default -> false;
        };
    }

    static ConcreteForTarget resolveConcreteForIterable(
            CoreEffectAnalyzer w, TypedExpr iterableExpr) {
        TypedExpr cur = NothrowGuardAnalysis.unwrapParenBlock(iterableExpr);
        if (cur == null) {
            return null;
        }
        CoreCollectionSpec direct = defaultCollectionKindOf(w, cur);
        if (direct == CoreCollectionSpec.LIST || direct == CoreCollectionSpec.SET) {
            return new ConcreteForTarget(cur, direct, false);
        }
        if (cur instanceof TypedExpr.CallCollection cc
                && !cc.safeNull()
                && cc.calleeCheckedType() == null
                && cc.args().isEmpty()
                && ("entrySet".equals(cc.methodName())
                        || "keySet".equals(cc.methodName())
                        || "values".equals(cc.methodName()))
                && defaultCollectionKindOf(w, cc.receiver()) == CoreCollectionSpec.MAP) {
            return new ConcreteForTarget(
                    cc.receiver(), CoreCollectionSpec.MAP, "entrySet".equals(cc.methodName()));
        }
        return null;
    }

    static boolean isConcreteForLoopNonMutating(
            CoreEffectAnalyzer w,
            TypedExpr.For forExpr,
            ConcreteForTarget target,
            boolean bodyHermetic) {
        if (target == null || !bodyHermetic) {
            return false;
        }
        TypedExpr backing = unwrapTransparentAndFreeze(target.backingExpr());
        if (backing == null) {
            return false;
        }
        Capability backingCap = w.capOf(target.backingExpr());
        if (backingCap != null && backingCap.guaranteesDeepImmutability()) {
            return true;
        }
        if (backing instanceof TypedExpr.CollectionNew) {
            return true;
        }
        List<TypedExpr> scopeRoots = enclosingScopeRoots(w);
        if (scopeRoots.isEmpty()) {
            return false;
        }
        if (backing instanceof TypedExpr.VarRef vr && vr.binding() != null) {
            if (isUnaliasedLocalCollection(w, scopeRoots, vr.binding())) {
                return !exprMutatesBinding(forExpr.body(), vr.binding());
            }
            return false;
        }
        if (backing instanceof TypedExpr.FieldRead) {
            Set<BindingId> safeFreshLocals = collectUnaliasedLocalCollections(w, scopeRoots);
            return bodyOnlyMutatesFreshLocals(w, forExpr.body(), safeFreshLocals);
        }
        return false;
    }

    private static List<TypedExpr> enclosingScopeRoots(CoreEffectAnalyzer w) {
        if (w.ownerCallable != null && w.ownerCallable.body() != null) {
            return List.of(w.ownerCallable.body());
        }
        if (w.ownerKind == CoreEffectAnalyzer.OwnerKind.TOP_LEVEL) {
            return w.tree.topLevelStatements();
        }
        return List.of();
    }

    private static Set<BindingId> collectUnaliasedLocalCollections(
            CoreEffectAnalyzer w, List<TypedExpr> roots) {
        Set<BindingId> candidates = new HashSet<>();
        for (TypedExpr root : roots) {
            collectLocalCollectionCandidates(w, root, candidates);
        }
        Set<BindingId> out = new HashSet<>();
        for (BindingId id : candidates) {
            if (isUnaliasedLocalCollection(w, roots, id)) {
                out.add(id);
            }
        }
        return out;
    }

    private static void collectLocalCollectionCandidates(
            CoreEffectAnalyzer w, TypedExpr expr, Set<BindingId> out) {
        if (expr == null || expr instanceof TypedExpr.TypeDeclExpr) {
            return;
        }
        if (expr instanceof TypedExpr.LocalDecl def
                && !def.isVar()
                && def.binding() != null
                && def.init() != null
                && extractDirectFactoryKind(def.init()) != null) {
            BindingInfo info = w.tree.bindingInfo(def.binding());
            if (info != null
                    && !info.isVar()
                    && !info.isReassigned()
                    && !info.isCaptured()
                    && w.isOwnedScopeLocal(def.binding(), info)) {
                out.add(def.binding());
            }
        }
        TypedTreeWalk.forEachChild(expr, child -> collectLocalCollectionCandidates(w, child, out));
    }

    private static boolean isUnaliasedLocalCollection(
            CoreEffectAnalyzer w, List<TypedExpr> roots, BindingId targetId) {
        BindingInfo info = w.tree.bindingInfo(targetId);
        if (info == null
                || info.isVar()
                || info.isReassigned()
                || info.isCaptured()
                || !w.isOwnedScopeLocal(targetId, info)
                || !w.ec.immutableDefaultCollectionDefs.containsKey(targetId)) {
            return false;
        }
        boolean[] aliased = {false};
        for (TypedExpr root : roots) {
            checkUnaliasedUses(root, targetId, false, aliased);
            if (aliased[0]) {
                return false;
            }
        }
        return true;
    }

    private static void checkUnaliasedUses(
            TypedExpr expr, BindingId targetId, boolean directForIterable, boolean[] aliased) {
        if (expr == null || aliased[0] || expr instanceof TypedExpr.TypeDeclExpr) {
            return;
        }
        if (expr instanceof TypedExpr.Block b
                && b.statements().size() == 1
                && !b.opensScope()
                && b.declaredFrameBindings().isEmpty()) {
            checkUnaliasedUses(b.statements().get(0), targetId, directForIterable, aliased);
            return;
        }
        if (expr instanceof TypedExpr.VarRef vr) {
            if (targetId.equals(vr.binding()) && !directForIterable) {
                aliased[0] = true;
            }
            return;
        }
        if (expr instanceof TypedExpr.For f) {
            checkUnaliasedUses(f.iterable(), targetId, true, aliased);
            checkUnaliasedUses(f.body(), targetId, false, aliased);
            return;
        }
        if (expr instanceof TypedExpr.CallCollection cc) {
            if (isDirectBindingRef(cc.receiver(), targetId)) {
                if (VIEW_FACTORY_METHODS.contains(cc.methodName()) && !directForIterable) {
                    aliased[0] = true;
                    return;
                }
            } else {
                checkUnaliasedUses(cc.receiver(), targetId, false, aliased);
            }
            for (TypedExpr.CallArg a : cc.args()) {
                checkUnaliasedUses(a.expr(), targetId, false, aliased);
            }
            return;
        }
        if (expr instanceof TypedExpr.IndexWrite iw) {
            if (!isDirectBindingRef(iw.receiver(), targetId)) {
                checkUnaliasedUses(iw.receiver(), targetId, false, aliased);
            }
            checkUnaliasedUses(iw.index(), targetId, false, aliased);
            checkUnaliasedUses(iw.rhs(), targetId, false, aliased);
            return;
        }
        if (expr instanceof TypedExpr.In inExpr) {
            checkUnaliasedUses(inExpr.left(), targetId, false, aliased);
            if (!isDirectBindingRef(inExpr.right(), targetId)) {
                checkUnaliasedUses(inExpr.right(), targetId, false, aliased);
            }
            return;
        }
        TypedExpr freezeArg = isFreezeCall(expr);
        if (freezeArg != null) {
            if (!isDirectBindingRef(freezeArg, targetId)) {
                checkUnaliasedUses(freezeArg, targetId, false, aliased);
            }
            return;
        }
        if (expr instanceof TypedExpr.InvokeValue iv && directSelectorBindingCall(iv, targetId)) {
            for (TypedExpr.CallArg a : iv.args()) {
                checkUnaliasedUses(a.expr(), targetId, false, aliased);
            }
            return;
        }
        TypedTreeWalk.forEachChild(
                expr, child -> checkUnaliasedUses(child, targetId, false, aliased));
    }

    private static boolean directSelectorBindingCall(TypedExpr.InvokeValue iv, BindingId targetId) {
        TypedExpr callee = CallTargetResolver.unwrapParensAndTypeApply(iv.calleeExpr());
        if (!(callee instanceof TypedExpr.FieldRead fr)
                || fr.safeNull()
                || !isDirectBindingRef(fr.receiver(), targetId)) {
            return false;
        }
        String name = fr.fieldName();
        return "copy".equals(name)
                || "slice".equals(name)
                || "getOrBuild".equals(name)
                || "getOrFill".equals(name);
    }

    private static boolean exprMutatesBinding(TypedExpr expr, BindingId targetId) {
        boolean[] mutated = {false};
        scanExprMutatesBinding(expr, targetId, mutated);
        return mutated[0];
    }

    private static void scanExprMutatesBinding(
            TypedExpr expr, BindingId targetId, boolean[] mutated) {
        if (expr == null || mutated[0] || expr instanceof TypedExpr.TypeDeclExpr) {
            return;
        }
        if (expr instanceof TypedExpr.CallCollection cc
                && isDirectBindingRef(cc.receiver(), targetId)
                && !READ_ONLY_COLLECTION_METHODS.contains(cc.methodName())) {
            mutated[0] = true;
            return;
        }
        if (expr instanceof TypedExpr.IndexWrite iw
                && isDirectBindingRef(iw.receiver(), targetId)) {
            mutated[0] = true;
            return;
        }
        if (expr instanceof TypedExpr.InvokeValue iv && isGetOrFillOnBinding(iv, targetId)) {
            mutated[0] = true;
            return;
        }
        TypedTreeWalk.forEachChild(expr, child -> scanExprMutatesBinding(child, targetId, mutated));
    }

    private static boolean isGetOrFillOnBinding(TypedExpr.InvokeValue iv, BindingId targetId) {
        TypedExpr callee = CallTargetResolver.unwrapParensAndTypeApply(iv.calleeExpr());
        return callee instanceof TypedExpr.FieldRead fr
                && !fr.safeNull()
                && "getOrFill".equals(fr.fieldName())
                && isDirectBindingRef(fr.receiver(), targetId);
    }

    private static boolean bodyOnlyMutatesFreshLocals(
            CoreEffectAnalyzer w, TypedExpr body, Set<BindingId> safeFreshLocals) {
        boolean[] unsafe = {false};
        scanUnsafePreexistingMutation(w, body, safeFreshLocals, unsafe);
        return !unsafe[0];
    }

    private static void scanUnsafePreexistingMutation(
            CoreEffectAnalyzer w,
            TypedExpr expr,
            Set<BindingId> safeFreshLocals,
            boolean[] unsafe) {
        if (expr == null || unsafe[0] || expr instanceof TypedExpr.TypeDeclExpr) {
            return;
        }
        switch (expr) {
            case TypedExpr.FieldWrite _, TypedExpr.JavaFieldWrite _, TypedExpr.CallSuper _ -> {
                unsafe[0] = true;
                return;
            }
            case TypedExpr.IndexWrite iw -> {
                Type rt = Type.withoutNull(w.effectiveType(iw.receiver()));
                if (!(rt instanceof Type.Array)
                        && !isAnyDirectBindingRef(iw.receiver(), safeFreshLocals)) {
                    unsafe[0] = true;
                    return;
                }
            }
            case TypedExpr.CallCollection cc -> {
                if (!READ_ONLY_COLLECTION_METHODS.contains(cc.methodName())
                        && !isAnyDirectBindingRef(cc.receiver(), safeFreshLocals)) {
                    unsafe[0] = true;
                    return;
                }
            }
            case TypedExpr.CallJava cj -> {
                JavaCallProfile prof = JavaCallLowering.resolveCallJavaProfile(w.ec, cj);
                if (prof != null) {
                    if ((prof.mutReceiver()
                                    && !isAnyDirectBindingRef(cj.receiver(), safeFreshLocals))
                            || hasNonFreshMutJavaArg(prof, cj.args(), safeFreshLocals)) {
                        unsafe[0] = true;
                        return;
                    }
                } else if (cj.member() == null || !cj.member().isConstructor()) {
                    unsafe[0] = true;
                    return;
                }
            }
            case TypedExpr.CallMethod cm -> {
                if (babbleCallMayMutatePreexisting(
                        w, cm.calleeType(), cm.receiver(), cm.args(), safeFreshLocals)) {
                    unsafe[0] = true;
                    return;
                }
            }
            case TypedExpr.CallBabble cb -> {
                if (!isSafeSpecialOrFreshCall(w, cb.calleeExpr(), cb.args(), safeFreshLocals)) {
                    unsafe[0] = true;
                    return;
                }
            }
            case TypedExpr.InvokeValue iv -> {
                if (!isSafeSpecialOrFreshCall(w, iv.calleeExpr(), iv.args(), safeFreshLocals)) {
                    unsafe[0] = true;
                    return;
                }
            }
            default -> {}
        }
        TypedTreeWalk.forEachChild(
                expr, child -> scanUnsafePreexistingMutation(w, child, safeFreshLocals, unsafe));
    }

    private static boolean hasNonFreshMutJavaArg(
            JavaCallProfile prof, List<TypedExpr.CallArg> args, Set<BindingId> safeFreshLocals) {
        var modes = prof.paramModes();
        for (int i = 0; i < args.size(); i++) {
            int pIdx = Math.min(i, Math.max(0, modes.length - 1));
            if (pIdx < modes.length
                    && modes[pIdx].mut()
                    && !isAnyDirectBindingRef(args.get(i).expr(), safeFreshLocals)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSafeSpecialOrFreshCall(
            CoreEffectAnalyzer w,
            TypedExpr calleeExpr,
            List<TypedExpr.CallArg> args,
            Set<BindingId> safeFreshLocals) {
        if (calleeExpr.type() instanceof Type.CoreCollection
                || calleeExpr.type() instanceof Type.ArrayOfFactory
                || calleeExpr.type() == PureOperatorRules.FREEZE_FUNCTION
                || calleeExpr.type() == PureOperatorRules.DISCARD_FUNCTION) {
            return true;
        }
        TypedExpr unwrapped = CallTargetResolver.unwrapParensAndTypeApply(calleeExpr);
        TypedExpr recv =
                unwrapped instanceof TypedExpr.FieldRead fr && !fr.safeNull()
                        ? fr.receiver()
                        : null;
        String memberName =
                unwrapped instanceof TypedExpr.FieldRead fr && !fr.safeNull()
                        ? fr.fieldName()
                        : null;
        if (recv != null && memberName != null) {
            Type rt = Type.withoutNull(w.effectiveType(recv));
            if (rt instanceof Type.Array || rt instanceof Type.Slice) {
                return true;
            }
            if ("copy".equals(memberName)
                    || "slice".equals(memberName)
                    || "getOrBuild".equals(memberName)) {
                return true;
            }
            if ("getOrFill".equals(memberName)) {
                return isAnyDirectBindingRef(recv, safeFreshLocals);
            }
        }
        return !babbleCallMayMutatePreexisting(w, calleeExpr.type(), recv, args, safeFreshLocals);
    }

    private static boolean babbleCallMayMutatePreexisting(
            CoreEffectAnalyzer w,
            Type calleeType,
            TypedExpr recv,
            List<TypedExpr.CallArg> args,
            Set<BindingId> safeFreshLocals) {
        if (calleeType instanceof Type.ClassValue cv) {
            return cv.descriptor().isInterface();
        }
        if (!(calleeType instanceof FunctionType fn)) {
            return true;
        }
        int cid = w.tree.typingFacts().functionLiteralId(fn);
        CallableSummary sum = cid > 0 ? w.ec.summaries.get(cid) : null;
        EffectSet eff = sum != null ? sum.effects() : fn.effects();
        if (!eff.isHermetic()) {
            return true;
        }
        if (eff.mutThis() && (recv == null || !isAnyDirectBindingRef(recv, safeFreshLocals))) {
            return true;
        }
        for (int i = 0; i < args.size(); i++) {
            boolean mutParam =
                    sum != null
                            ? (i < sum.mutParams().length && sum.mutParams()[i])
                            : (i < fn.parameters().size() && fn.parameters().get(i).mut());
            if (mutParam && !isAnyDirectBindingRef(args.get(i).expr(), safeFreshLocals)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isDirectBindingRef(TypedExpr expr, BindingId id) {
        TypedExpr u = NothrowGuardAnalysis.unwrapParenBlock(expr);
        return u instanceof TypedExpr.VarRef vr && id.equals(vr.binding());
    }

    private static boolean isAnyDirectBindingRef(TypedExpr expr, Set<BindingId> ids) {
        TypedExpr u = NothrowGuardAnalysis.unwrapParenBlock(expr);
        return u instanceof TypedExpr.VarRef vr
                && vr.binding() != null
                && ids.contains(vr.binding());
    }

    private static TypedExpr unwrapTransparentAndFreeze(TypedExpr expr) {
        TypedExpr cur = expr;
        while (cur != null) {
            if (cur instanceof TypedExpr.Block b
                    && b.statements().size() == 1
                    && !b.opensScope()
                    && b.declaredFrameBindings().isEmpty()) {
                cur = b.statements().get(0);
            } else if (cur instanceof TypedExpr.TypeApplyExpr ta) {
                cur = ta.target();
            } else if (cur instanceof TypedExpr.Widen w) {
                cur = w.expr();
            } else {
                TypedExpr frozen = isFreezeCall(cur);
                if (frozen != null) {
                    cur = frozen;
                } else {
                    return cur;
                }
            }
        }
        return null;
    }

    private static TypedExpr isFreezeCall(TypedExpr expr) {
        if (expr instanceof TypedExpr.InvokeValue iv
                && iv.calleeExpr().type() == PureOperatorRules.FREEZE_FUNCTION
                && iv.args().size() == 1
                && !iv.args().get(0).isSpread()) {
            return iv.args().get(0).expr();
        }
        return null;
    }
}
