package org.babblelang.analysis;

import java.lang.reflect.Method;
import java.util.List;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.parser.BabbleParser;
import org.babblelang.runtime.JavaTypes;

/**
 * The origin of a Java call's result (BIP019 §4.1): deterministic callees return fresh or
 * argument/receiver-derived results, a {@code view} is part of its receiver, and a new object
 * ({@code fresh}, {@code unique}, a constructor or a collection factory) absorbs the arguments it
 * may hold, so that a projection of it is never taken for a unique value (BIP032 `O3`).
 */
final class JavaCallResultOrigins {
    private JavaCallResultOrigins() {}

    static Reachability.Origin of(
            EffectChecker ec,
            EffectBodyWalker w,
            ParserRuleContext call,
            EffectChecker.JavaCallProfile profile,
            Class<?> owner,
            String methodName,
            BabbleParser.ExpressionContext receiverExpr,
            Reachability.Origin recvOrig,
            BabbleParser.ExpressionContext[] argExprs,
            Reachability.Origin[] argOrigins,
            Type resType) {
        // Result origin (BIP019 §4.1: w.deterministic callees return fresh or
        // argument/receiver-derived results):
        if (ec.javaResolver.isDeeplyImmutable(resType)) {
            return Reachability.Origin.IMMUTABLE;
        }
        if (profile.fresh() || profile.effects().uniqueResult()) {
            return freshResultOrigin(ec, w, call, profile, argExprs, argOrigins);
        }
        if (receiverExpr != null && profile.view()) {
            if ("iterator".equals(methodName) || "listIterator".equals(methodName)) {
                // An iterator is a fresh local cursor shell whose elements and backing collection
                // come from the receiver: shallow cursor advances (`next`) stay local to the
                // iterator, while deep mutations (`remove`) and yielded elements still carry the
                // receiver's provenance. Over a unique local it aliases the collection while it
                // lives, so the local stays fresh (mutable in place) but is no longer unique: it
                // cannot be consumed, moved or reused in place under a live cursor (BIP032 round
                // 9).
                if (recvOrig.owned() && recvOrig.uniqueOwner != null) {
                    w.dropUniqueKeepFresh(recvOrig.uniqueOwner);
                }
                Reachability.Origin freshIter = Reachability.Origin.ofUnique(call, null, false);
                if (recvOrig != Reachability.Origin.IMMUTABLE) {
                    freshIter = freshIter.absorbElement(recvOrig);
                }
                return freshIter;
            }
            // A view is part of its receiver, and may also be a non-immutable argument returned as
            // is (Optional.orElse(other)): then it is not unique.
            Reachability.Origin view = recvOrig.deriveProjection(false);
            boolean mayReturnArgument = false;
            for (int i = 0; i < argOrigins.length; i++) {
                if (argOrigins[i] != Reachability.Origin.IMMUTABLE
                        && !ec.javaResolver.isDeeplyImmutable(w.effectiveType(argExprs[i]))) {
                    view = view.join(argOrigins[i]);
                    mayReturnArgument = true;
                }
            }
            return mayReturnArgument && view.owned() ? view.withoutUnique() : view;
        }
        if (receiverExpr != null
                && argExprs.length >= 1
                && ("get".equals(methodName) || "getOrDefault".equals(methodName))
                && (java.util.List.class.isAssignableFrom(owner)
                        || java.util.Map.class.isAssignableFrom(owner))) {
            Reachability.Origin proj =
                    recvOrig.deriveIndexedProjection(
                            InitEffectAnalyzer.literalIndexSegment(argExprs), false);
            if ("getOrDefault".equals(methodName)
                    && argOrigins.length >= 2
                    && argOrigins[1] != Reachability.Origin.IMMUTABLE) {
                proj = proj.join(argOrigins[1].deriveProjection(false));
            }
            return proj.owned() ? proj.withoutUnique() : proj;
        }
        boolean deterministicCall =
                profile.effects().isHermetic() && profile.effects().isDeterministic();
        if ("<init>".equals(methodName)
                || JavaEffectResolver.isCollectionFactoryMethod(owner, methodName)) {
            if (deterministicCall) {
                return freshResultOrigin(ec, w, call, profile, argExprs, argOrigins);
            }
            return Reachability.Origin.ofExternal(call, false);
        }
        if (deterministicCall) {
            Reachability.Origin out = Reachability.Origin.IMMUTABLE;
            if (receiverExpr != null && recvOrig != Reachability.Origin.IMMUTABLE) {
                out = recvOrig.flattenElements().deriveProjection(false);
            }
            for (int i = 0; i < argOrigins.length; i++) {
                if (argOrigins[i] != Reachability.Origin.IMMUTABLE) {
                    Reachability.Origin proj =
                            argOrigins[i].flattenElements().deriveProjection(false);
                    out = out == Reachability.Origin.IMMUTABLE ? proj : out.join(proj);
                }
            }
            if (out == Reachability.Origin.IMMUTABLE) {
                return Reachability.Origin.ofUnique(call, null, false);
            }
            if (out.owned()) {
                out = out.withoutUnique();
            }
            return out;
        }
        Reachability.Origin out = Reachability.Origin.ofExternal(call, false);
        if (receiverExpr != null) {
            out = out.join(recvOrig.deriveProjection(false));
        }
        for (int i = 0; i < argOrigins.length; i++) {
            boolean borrowP = i < profile.borrowParams().length && profile.borrowParams()[i];
            if (!borrowP) {
                out = out.join(argOrigins[i].deriveProjection(false));
            }
        }
        return out;
    }

    /**
     * The origin of a new object a call returns: unique, its elements absorbing every argument it
     * may hold (an {@code Optional.of(a)}, a {@code List.of(a)}), so that a projection of it is not
     * taken for a unique value. Deeply immutable and unattached unique arguments are not absorbed,
     * nor borrowed ones whose elements are all immutable: the new object can keep at most the
     * elements of a borrowed argument ({@code Arrays.copyOf(ints, n)} holds nothing of {@code
     * ints}).
     */
    private static Reachability.Origin freshResultOrigin(
            EffectChecker ec,
            EffectBodyWalker w,
            ParserRuleContext call,
            EffectChecker.JavaCallProfile profile,
            BabbleParser.ExpressionContext[] argExprs,
            Reachability.Origin[] argOrigins) {
        Reachability.Origin fresh = Reachability.Origin.ofUnique(call, null, false);
        for (int i = 0; i < argOrigins.length; i++) {
            Type argType = w.effectiveType(argExprs[i]);
            boolean borrowed = i < profile.borrowParams().length && profile.borrowParams()[i];
            if (!ec.javaResolver.isDeeplyImmutable(argType)
                    && !w.isUnattachedUniqueOrImmutable(argOrigins[i], argType)
                    && !(borrowed && holdsOnlyImmutable(ec, argType))) {
                fresh = fresh.absorbElement(argOrigins[i]);
            }
        }
        return fresh;
    }

    /** Whether every element of an array or collection type is primitive or deeply immutable. */
    private static boolean holdsOnlyImmutable(EffectChecker ec, Type type) {
        List<Type> elements =
                switch (Type.withoutNull(TypeAlgebra.unwrapFrozen(type))) {
                    case Type.Array a -> List.of(a.element());
                    case Type.JavaInstance ji -> ji.typeArguments();
                    case Type.CoreCollection cc -> cc.typeArguments();
                    default -> null;
                };
        return elements != null
                && !elements.isEmpty()
                && elements.stream()
                        .allMatch(e ->
                                Type.isPrimitiveScalar(e) || ec.javaResolver.isDeeplyImmutable(e));
    }

    /**
     * A Babble callback that a Java call may keep (a non-borrow parameter) can run later from any
     * method of the object the call returns, or of the objects that object yields. Curated axioms
     * trust every implementation of some of them ({@code Comparator.compare}, {@code
     * Iterator.hasNext}) to be hermetic/pure/non-mutating/borrowing, so a pure caller would not be
     * charged the callback's effects: the callback must keep that full contract itself ({@code
     * BIP032} rounds 16 & 20).
     */
    static void checkRetainedCallback(
            EffectChecker ec,
            EffectBodyWalker w,
            Type argType,
            Class<?> samClass,
            BabbleParser.ExpressionContext argExpr,
            Class<?> owner,
            String methodName,
            Type resType) {
        AxiomData.MemberAxiom contract = null;
        for (Type r : Type.membersOf(TypeAlgebra.unwrapFrozen(Type.withoutNull(resType)))) {
            Class<?> rc = JavaTypeBridge.javaClassOf(TypeAlgebra.unwrapFrozen(r));
            AxiomData.MemberAxiom c = BuiltinAxioms.current().retainedCallbackContract(rc);
            if (contract == null
                    || (c != null
                            && c.effects().isDeterministic()
                            && !contract.effects().isDeterministic())) {
                contract = c;
            }
        }
        if (contract == null) {
            return;
        }
        // Respect any local user `axiom` overriding the curated protocol method's effects (e.g.
        // `axiom java.util.Comparator.compare: fn volatile`).
        EffectSet contractEffects = contract.effects();
        Method contractMethod =
                JavaEffectResolver.lookupPublicMethod(contract.ownerClass(), contract.name());
        EffectChecker.JavaCallProfile resolvedProfile =
                ec.javaResolver.resolveJavaMethodProfile(
                        contract.ownerClass(), contract.name(), contractMethod);
        if (resolvedProfile != null) {
            contractEffects = resolvedProfile.effects();
        }
        if (!contractEffects.isHermetic()) {
            return;
        }
        for (Type m : Type.membersOf(argType)) {
            if (m == Type.ERROR || m == Type.NULL) {
                continue;
            }
            if (!retainedCallbackSatisfies(
                    ec, TypeAlgebra.unwrapFrozen(m), samClass, contract, contractEffects)) {
                String keeper =
                        owner != null
                                ? owner.getName() + "." + methodName
                                : String.valueOf(methodName);
                w.reportOnce(
                        "Callback kept by "
                                + keeper
                                + " violates "
                                + (contractEffects.isDeterministic() ? "pure" : "hermetic")
                                + " guarantee of axiom "
                                + contract.ownerClass().getName()
                                + "."
                                + contract.name(),
                        argExpr);
                return;
            }
        }
    }

    private static boolean retainedCallbackSatisfies(
            EffectChecker ec,
            Type callback,
            Class<?> samClass,
            AxiomData.MemberAxiom contract,
            EffectSet contractEffects) {
        if (callback instanceof Type.Intersection inter) {
            for (Type part : inter.members()) {
                if (retainedCallbackSatisfies(
                        ec, TypeAlgebra.unwrapFrozen(part), samClass, contract, contractEffects)) {
                    return true;
                }
            }
            return false;
        }
        EffectSet eff = null;
        boolean[] mutP = null;
        boolean[] borrowP = null;
        boolean[] uniqueP = null;
        List<Type.Parameter> params = null;
        if (callback instanceof Type.Function fn) {
            BabbleParser.FunctionLiteralContext lit = ec.checker.literalOf(fn);
            if (lit != null && ec.summaries.containsKey(lit)) {
                EffectChecker.CallableSummary sum = ec.summaries.get(lit);
                eff = sum.effects();
                mutP = sum.mutParams();
                borrowP = sum.borrowParams();
                uniqueP = sum.uniqueParams();
            } else {
                eff = fn.effects();
                params = fn.parameters();
            }
        } else if (callback instanceof Type.Instance inst) {
            Method sam = JavaTypes.functionalMethod(samClass);
            TypeNode.Member impl =
                    sam != null ? ec.checker.findMemberOnNode(inst.node(), sam.getName()) : null;
            if (impl != null && impl.function != null && ec.summaries.containsKey(impl.function)) {
                EffectChecker.CallableSummary sum = ec.summaries.get(impl.function);
                eff = sum.effects();
                mutP = sum.mutParams();
                borrowP = sum.borrowParams();
                uniqueP = sum.uniqueParams();
            } else if (impl != null
                    && ec.checker.memberTypeForEffects(inst.node(), impl)
                            instanceof Type.Function tf) {
                eff = tf.effects();
                params = tf.parameters();
            }
        } else if (callback instanceof Type.JavaInstance java) {
            Method sam = JavaTypes.functionalMethod(samClass);
            AxiomData.MemberAxiom ax =
                    sam != null
                            ? BuiltinAxioms.current()
                                    .inheritedContract(
                                            List.of(java.type()),
                                            sam.getName(),
                                            sam.getParameterCount())
                            : null;
            if (ax != null && ax.curated() && !ax.inferredEffects()) {
                eff = ax.effects();
                if (ax.mutReceiver() && !contract.mutReceiver()) {
                    return false;
                }
                if (ax.mutParams() != null) {
                    mutP = ax.mutParams();
                }
                if (ax.borrowParams() != null) {
                    borrowP = ax.borrowParams();
                }
            }
        }
        if (eff == null
                || !eff.isHermetic()
                || (contractEffects.isDeterministic() && !eff.isDeterministic())
                || (contractEffects.isNothrow() && !eff.isNothrow())) {
            return false;
        }
        if (eff.mutThis() && (!contract.mutReceiver() || contractEffects.isDeterministic())) {
            return false;
        }
        if (mutP != null) {
            for (boolean b : mutP) {
                if (b) {
                    return false;
                }
            }
        }
        if (borrowP != null) {
            for (boolean b : borrowP) {
                if (!b) {
                    return false;
                }
            }
        }
        if (uniqueP != null) {
            for (boolean b : uniqueP) {
                if (b) {
                    return false;
                }
            }
        }
        if (params != null) {
            for (Type.Parameter p : params) {
                if (p.mut() || !p.borrow() || p.unique()) {
                    return false;
                }
            }
        }
        return true;
    }
}
