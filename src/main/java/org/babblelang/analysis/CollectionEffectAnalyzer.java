package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.effects.Effect;
import org.babblelang.parser.BabbleParser;

/**
 * Core collection, array, and range call-site lowering onto {@link CallContract} + {@link
 * CallTransfer#apply} ({@code BIP052-D1}, {@code BIP052-I3}).
 */
final class CollectionEffectAnalyzer {
    private CollectionEffectAnalyzer() {}

    private static final EffectSet PURE_NOTHROW =
            EffectSet.ofInferred(
                    EnumSet.of(Effect.PURE, Effect.HERMETIC, Effect.DETERMINISTIC, Effect.NOTHROW),
                    false,
                    true,
                    false,
                    true);

    private static final EffectSet ALLOC_NOTHROW =
            EffectSet.ofInferred(
                    EnumSet.of(Effect.HERMETIC, Effect.DETERMINISTIC, Effect.NOTHROW),
                    false,
                    true,
                    false,
                    true);

    private static final EffectSet ALLOC_THROWING =
            EffectSet.ofInferred(
                    EnumSet.of(Effect.HERMETIC, Effect.DETERMINISTIC), false, true, false, true);

    static Reachability.Origin evalCoreCollectionCall(
            EffectChecker ec,
            EffectBodyWalker w,
            String kind,
            ParserRuleContext ccc,
            List<BabbleParser.CallParameterContext> paramsList) {
        BabbleParser.ExpressionContext[] argExprs =
                new BabbleParser.ExpressionContext[paramsList.size()];
        Reachability.Origin[] argOrigins = new Reachability.Origin[paramsList.size()];
        for (int i = 0; i < paramsList.size(); i++) {
            argExprs[i] = paramsList.get(i).expression();
            argOrigins[i] = w.eval(argExprs[i]);
        }
        if ("array".equals(kind)) {
            return evalArrayFactoryCall(ec, w, ccc, paramsList, argExprs, argOrigins);
        }
        CoreCollectionSpec spec = CoreCollectionSpec.of(kind);
        if (spec == CoreCollectionSpec.ENTRY) {
            return evalEntryCall(ec, w, ccc, argExprs, argOrigins);
        }
        return evalMutableCollectionFactoryCall(ec, w, spec, ccc, paramsList, argExprs, argOrigins);
    }

    private static Reachability.Origin evalEntryCall(
            EffectChecker ec,
            EffectBodyWalker w,
            ParserRuleContext ccc,
            BabbleParser.ExpressionContext[] argExprs,
            Reachability.Origin[] argOrigins) {
        boolean immutableEntry = true;
        CallContract.SlotMode[] modes = new CallContract.SlotMode[argExprs.length];
        List<CallTransfer.CallArg> callArgs = new ArrayList<>(argExprs.length);
        BitSet absorbed = new BitSet(argExprs.length);
        for (int i = 0; i < argExprs.length; i++) {
            Type argType = w.effectiveType(argExprs[i]);
            boolean imm = ec.javaResolver.isDeeplyImmutable(argType);
            if (!imm) {
                immutableEntry = false;
                absorbed.set(i);
            }
            modes[i] =
                    imm
                            ? CallContract.SlotMode.IMMUTABLE_BORROW
                            : new CallContract.SlotMode(false, false, false, false, false);
            callArgs.add(simplePreservingArg(i, argExprs[i], argType, argOrigins[i], List.of()));
        }
        CallContract contract =
                new CallContract(
                        immutableEntry ? PURE_NOTHROW : ALLOC_NOTHROW,
                        false,
                        true,
                        false,
                        false,
                        Set.of(),
                        Set.of(),
                        null,
                        modes,
                        false,
                        List.of(),
                        immutableEntry
                                ? CallContract.ReturnRecipe.IMMUTABLE
                                : new CallContract.ReturnRecipe.Fresh(absorbed, false, false),
                        false);
        return CallTransfer.apply(
                contract,
                CallTransfer.CallSiteInput.receiverless(
                        ccc,
                        "entry",
                        immutableEntry ? Type.INT : Type.ANY,
                        Reachability.Origin.IMMUTABLE,
                        callArgs),
                w.state,
                w);
    }

    private static Reachability.Origin evalArrayFactoryCall(
            EffectChecker ec,
            EffectBodyWalker w,
            ParserRuleContext ccc,
            List<BabbleParser.CallParameterContext> paramsList,
            BabbleParser.ExpressionContext[] argExprs,
            Reachability.Origin[] argOrigins) {
        EffectSet eff = ALLOC_THROWING;
        boolean terminating = true;
        CallContract.SlotMode[] modes = new CallContract.SlotMode[paramsList.size()];
        List<CallTransfer.CallArg> callArgs = new ArrayList<>(paramsList.size());
        BitSet absorbed = new BitSet(paramsList.size());
        for (int i = 0; i < paramsList.size(); i++) {
            BabbleParser.CallParameterContext p = paramsList.get(i);
            String name = p.memberName() != null ? p.memberName().getText() : null;
            Type rawType = w.effectiveType(argExprs[i]);
            if ("from".equals(name)) {
                modes[i] = CallContract.SlotMode.CONST_BORROW;
                Type fromType = rawType instanceof Type.Frozen f ? f.of() : rawType;
                boolean staysUnique = true;
                if (fromType instanceof Type.Array arr) {
                    staysUnique = ec.javaResolver.isDeeplyImmutable(arr.element());
                } else if (fromType instanceof Type.JavaInstance ji) {
                    if (java.lang.Iterable.class.isAssignableFrom(ji.type())) {
                        EffectChecker.JavaCallProfile iterProf =
                                ec.javaResolver.resolveJavaMethodProfile(
                                        ji.type(),
                                        "iterator",
                                        JavaEffectResolver.lookupPublicMethod(
                                                ji.type(), "iterator"));
                        eff = CallContract.joinEffects(eff, iterProf.effects());
                        if (!iterProf.effects().isHermetic()) {
                            terminating = false;
                        }
                    }
                    if (!ji.typeArguments().isEmpty()) {
                        for (Type ta : ji.typeArguments()) {
                            if (!ec.javaResolver.isDeeplyImmutable(ta)) {
                                staysUnique = false;
                            }
                        }
                    } else {
                        staysUnique = false;
                    }
                } else if (fromType instanceof Type.Instance inst) {
                    applyBabbleIteratorFromEffects(
                            ec, w, inst, rawType, argOrigins[i], argExprs[i]);
                    staysUnique = false;
                    terminating = false;
                } else {
                    staysUnique = false;
                    terminating = false;
                }
                if (!staysUnique) {
                    absorbed.set(i);
                }
            } else {
                modes[i] = CallContract.SlotMode.IMMUTABLE_BORROW;
            }
            callArgs.add(simplePreservingArg(i, argExprs[i], rawType, argOrigins[i], List.of()));
        }
        if (!terminating) {
            eff =
                    EffectSet.ofInferred(
                            EffectSet.copySet(eff.effects()),
                            eff.mutThis(),
                            eff.borrowThis(),
                            eff.uniqueResult(),
                            false);
        }
        CallContract contract =
                new CallContract(
                        eff,
                        false,
                        false,
                        false,
                        false,
                        Set.of(),
                        Set.of(),
                        null,
                        modes,
                        false,
                        List.of(),
                        new CallContract.ReturnRecipe.Fresh(absorbed, false, false),
                        false);
        return CallTransfer.apply(
                contract,
                CallTransfer.CallSiteInput.receiverless(
                        ccc, "array", Type.ANY, Reachability.Origin.IMMUTABLE, callArgs),
                w.state,
                w);
    }

    private static Reachability.Origin evalMutableCollectionFactoryCall(
            EffectChecker ec,
            EffectBodyWalker w,
            CoreCollectionSpec spec,
            ParserRuleContext ccc,
            List<BabbleParser.CallParameterContext> paramsList,
            BabbleParser.ExpressionContext[] argExprs,
            Reachability.Origin[] argOrigins) {
        EffectSet eff = ALLOC_NOTHROW;
        boolean throwsJavaError = false;
        boolean terminating = true;
        boolean hasCapacity = false;
        boolean hasFrom = false;
        boolean hasElements = false;
        boolean hasNonNullComparator = false;
        for (int i = 0; i < paramsList.size(); i++) {
            BabbleParser.CallParameterContext p = paramsList.get(i);
            if (p.memberName() != null
                    && "comparator".equals(p.memberName().getText())
                    && !Type.containsNull(w.effectiveType(argExprs[i]))) {
                hasNonNullComparator = true;
                break;
            }
        }
        CallContract.SlotMode[] modes = new CallContract.SlotMode[paramsList.size()];
        List<CallTransfer.CallArg> callArgs = new ArrayList<>(paramsList.size());
        List<CallContract.CallbackClause> callbacks = new ArrayList<>();
        BitSet absorbed = new BitSet(paramsList.size());
        for (int i = 0; i < paramsList.size(); i++) {
            BabbleParser.CallParameterContext p = paramsList.get(i);
            String name = p.memberName() != null ? p.memberName().getText() : null;
            Type rawType = w.effectiveType(argExprs[i]);
            List<CallTransfer.CallbackCandidate> candidates = List.of();
            if ("capacity".equals(name)) {
                hasCapacity = true;
                modes[i] = CallContract.SlotMode.IMMUTABLE_BORROW;
            } else if ("from".equals(name)) {
                hasFrom = true;
                modes[i] = CallContract.SlotMode.CONST_BORROW;
                Type fromType = rawType instanceof Type.Frozen f ? f.of() : rawType;
                if (fromType instanceof Type.JavaInstance ji) {
                    if (java.lang.Iterable.class.isAssignableFrom(ji.type())) {
                        EffectChecker.JavaCallProfile iterProf =
                                ec.javaResolver.resolveJavaMethodProfile(
                                        ji.type(),
                                        "iterator",
                                        JavaEffectResolver.lookupPublicMethod(
                                                ji.type(), "iterator"));
                        eff = CallContract.joinEffects(eff, iterProf.effects());
                        if (iterProf.mutReceiver()) {
                            if (w.containsFrozen(rawType)) {
                                w.reportOnce(
                                        "Cannot mutate frozen value via " + spec.kind, argExprs[i]);
                            }
                            w.recordTargetMutation(
                                    argOrigins[i], argExprs[i], "iterator", argExprs[i], false);
                        }
                        if (!iterProf.effects().isNothrow()) {
                            throwsJavaError = true;
                        }
                        if (!iterProf.effects().isHermetic() || !iterProf.effects().terminating()) {
                            terminating = false;
                        }
                    } else if (java.util.Map.class.isAssignableFrom(ji.type())) {
                        EffectChecker.JavaCallProfile entryProf =
                                ec.javaResolver.resolveJavaMethodProfile(
                                        ji.type(),
                                        "entrySet",
                                        JavaEffectResolver.lookupPublicMethod(
                                                ji.type(), "entrySet"));
                        eff = CallContract.joinEffects(eff, entryProf.effects());
                        if (!entryProf.effects().isNothrow()) {
                            throwsJavaError = true;
                        }
                        if (!entryProf.effects().isHermetic()
                                || !entryProf.effects().terminating()) {
                            terminating = false;
                        }
                    }
                } else if (fromType instanceof Type.Instance inst) {
                    applyBabbleIteratorFromEffects(
                            ec, w, inst, rawType, argOrigins[i], argExprs[i]);
                    eff = stripNothrow(eff);
                    throwsJavaError = true;
                    terminating = false;
                }
                eff =
                        applyKeyProtocol(
                                ec,
                                spec,
                                extractFromKeyType(ec, spec, fromType),
                                hasNonNullComparator,
                                eff);
                boolean fromImm = true;
                if (fromType instanceof Type.JavaInstance ji && !ji.typeArguments().isEmpty()) {
                    for (Type ta : ji.typeArguments()) {
                        if (!ec.javaResolver.isDeeplyImmutable(ta)) {
                            fromImm = false;
                        }
                    }
                } else {
                    fromImm = false;
                }
                if (!fromImm) {
                    absorbed.set(i);
                }
            } else if ("comparator".equals(name)) {
                modes[i] = new CallContract.SlotMode(false, false, false, false, false);
                candidates =
                        JavaCallLowering.buildSamCandidates(
                                ec, rawType, java.util.Comparator.class);
                CallContract.RetainedContract rc =
                        JavaCallLowering.resolveRetainedContract(
                                ec,
                                spec.backingInterface,
                                spec.kind,
                                new Type.JavaInstance(
                                        java.util.Comparator.class, List.of(Type.ANY)));
                callbacks.add(
                        new CallContract.CallbackClause(
                                i,
                                rc != null
                                        ? CallContract.CallbackInvocation.SYNCHRONOUS_AND_RETAINED
                                        : CallContract.CallbackInvocation.SYNCHRONOUS,
                                false,
                                null,
                                CallContract.CallbackReturnSink.DISCARDED,
                                rc));
                if (!(rawType instanceof Type.Function cmpFn)
                        || !cmpFn.effects().isPure()
                        || !cmpFn.effects().isDeterministic()) {
                    absorbed.set(i);
                }
            } else {
                hasElements = true;
                boolean imm = ec.javaResolver.isDeeplyImmutable(rawType);
                modes[i] =
                        imm
                                ? CallContract.SlotMode.IMMUTABLE_BORROW
                                : new CallContract.SlotMode(false, false, false, false, false);
                if (!imm) {
                    absorbed.set(i);
                }
                if (spec.isMap && !isDirectEntryFactoryCall(argExprs[i])) {
                    eff = applyMapEntryAccessEffects(ec, rawType, eff);
                }
                eff =
                        applyKeyProtocol(
                                ec,
                                spec,
                                extractElementKeyType(ec, spec, rawType),
                                hasNonNullComparator,
                                eff);
            }
            callArgs.add(simplePreservingArg(i, argExprs[i], rawType, argOrigins[i], candidates));
        }
        if (hasCapacity || ((hasFrom || hasElements) && spec.throwsOnElements)) {
            eff = stripNothrow(eff);
        }
        if (!terminating) {
            eff =
                    EffectSet.ofInferred(
                            EffectSet.copySet(eff.effects()),
                            eff.mutThis(),
                            eff.borrowThis(),
                            eff.uniqueResult(),
                            false);
        }
        CallContract contract =
                new CallContract(
                        eff,
                        throwsJavaError,
                        false,
                        false,
                        false,
                        Set.of(),
                        Set.of(),
                        null,
                        modes,
                        false,
                        callbacks,
                        new CallContract.ReturnRecipe.Fresh(absorbed, false, false),
                        false);
        return CallTransfer.apply(
                contract,
                CallTransfer.CallSiteInput.receiverless(
                        ccc, spec.kind, Type.ANY, Reachability.Origin.IMMUTABLE, callArgs),
                w.state,
                w);
    }

    private static Type extractFromKeyType(
            EffectChecker ec, CoreCollectionSpec spec, Type fromType) {
        if (spec.isMap) {
            return fromType instanceof Type.JavaInstance ji
                            && java.util.Map.class.isAssignableFrom(ji.type())
                            && !ji.typeArguments().isEmpty()
                    ? ji.typeArguments().get(0)
                    : null;
        }
        return ec.checker.extractSequenceElement(fromType);
    }

    private static boolean isDirectEntryFactoryCall(BabbleParser.ExpressionContext expr) {
        BabbleParser.ExpressionContext u = EffectBodyWalker.unwrapParens(expr);
        return u instanceof BabbleParser.CallContext cc
                && cc.expression() instanceof BabbleParser.CoreCollectionContext ccc
                && "entry".equals(ccc.getText());
    }

    private static EffectSet applyMapEntryAccessEffects(
            EffectChecker ec, Type rawType, EffectSet eff) {
        Type unwrapped = TypeAlgebra.unwrapFrozen(Type.withoutNull(rawType));
        for (Type m : Type.membersOf(unwrapped)) {
            Type um = TypeAlgebra.unwrapFrozen(m);
            if (um instanceof Type.Instance inst) {
                for (String method : new String[] {"getKey", "getValue"}) {
                    TypeNode.Member mem = ec.checker.findMemberOnNode(inst.node(), method);
                    if (mem != null && mem.hasFunction) {
                        EffectChecker.CallableSummary cs =
                                mem.function != null ? ec.summaries.get(mem.function) : null;
                        if (cs != null) {
                            eff = CallContract.joinEffects(eff, cs.effects());
                            continue;
                        }
                        Type mt = ec.checker.memberTypeForEffects(inst.node(), mem);
                        if (mt instanceof Type.Function tf) {
                            eff = CallContract.joinEffects(eff, tf.effects());
                            continue;
                        }
                    }
                    eff = stripNothrow(eff);
                }
            } else {
                // Any non-fresh Map.Entry (e.g. removed IdentityHashMap/EnumMap entry or custom
                // Java Map.Entry) can throw from getKey()/getValue() (BIP032 E1/J2).
                eff =
                        CallContract.joinEffects(
                                eff,
                                ec.javaResolver
                                        .resolveJavaMethodProfile(
                                                java.util.Map.Entry.class,
                                                "getKey",
                                                JavaEffectResolver.lookupPublicMethod(
                                                        java.util.Map.Entry.class, "getKey"))
                                        .effects());
                eff =
                        CallContract.joinEffects(
                                eff,
                                ec.javaResolver
                                        .resolveJavaMethodProfile(
                                                java.util.Map.Entry.class,
                                                "getValue",
                                                JavaEffectResolver.lookupPublicMethod(
                                                        java.util.Map.Entry.class, "getValue"))
                                        .effects());
            }
        }
        return eff;
    }

    private static Type extractElementKeyType(
            EffectChecker ec, CoreCollectionSpec spec, Type rawType) {
        if (!spec.isMap) {
            return rawType;
        }
        Type unwrapped = rawType instanceof Type.Frozen f ? f.of() : rawType;
        if (unwrapped instanceof Type.JavaInstance ji
                && java.util.Map.Entry.class.isAssignableFrom(ji.type())
                && !ji.typeArguments().isEmpty()) {
            return ji.typeArguments().get(0);
        }
        Type projected = ec.checker.projectToJava(unwrapped, java.util.Map.Entry.class);
        if (projected instanceof Type.JavaInstance ji && !ji.typeArguments().isEmpty()) {
            return ji.typeArguments().get(0);
        }
        return null;
    }

    private static EffectSet applyKeyProtocol(
            EffectChecker ec,
            CoreCollectionSpec spec,
            Type keyType,
            boolean hasComparator,
            EffectSet eff) {
        if (keyType == null) {
            return eff;
        }
        return switch (spec.keyProtocol) {
            case NONE -> eff;
            case HASH_EQ -> {
                EffectSet withEq =
                        CallContract.joinEffects(
                                eff, ec.javaResolver.equalityProfile(keyType, keyType));
                yield CallContract.joinEffects(withEq, ec.javaResolver.hashCodeProfile(keyType));
            }
            case COMPARE ->
                    hasComparator
                            ? eff
                            : CallContract.joinEffects(
                                    eff, ec.javaResolver.comparisonProfile(keyType, keyType));
        };
    }

    private static EffectSet stripNothrow(EffectSet eff) {
        if (!eff.isNothrow()) {
            return eff;
        }
        EnumSet<Effect> copy = EffectSet.copySet(eff.effects());
        copy.remove(Effect.NOTHROW);
        return EffectSet.ofInferred(
                copy, eff.mutThis(), eff.borrowThis(), eff.uniqueResult(), eff.terminating());
    }

    private static CallTransfer.CallArg simplePreservingArg(
            int idx,
            BabbleParser.ExpressionContext expr,
            Type type,
            Reachability.Origin orig,
            List<CallTransfer.CallbackCandidate> candidates) {
        return new CallTransfer.CallArg(
                idx,
                "#" + idx,
                expr.getText(),
                expr,
                type,
                orig,
                orig,
                false,
                false,
                false,
                true,
                false,
                -1,
                candidates);
    }

    private static void applyBabbleIteratorFromEffects(
            EffectChecker ec,
            EffectBodyWalker w,
            Type.Instance inst,
            Type rawFrom,
            Reachability.Origin fromOrig,
            BabbleParser.ExpressionContext fromExpr) {
        TypeNode.Member iterMem = ec.checker.findMemberOnNode(inst.node(), "iterator");
        if (iterMem == null) {
            return;
        }
        Type mt = ec.checker.memberTypeForEffects(inst.node(), iterMem);
        if (!(mt instanceof Type.Function tf)) {
            return;
        }
        BabbleParser.FunctionLiteralContext lit =
                iterMem.function != null ? iterMem.function : ec.checker.literalOf(tf);
        EffectChecker.CallableSummary sum = lit != null ? ec.summaries.get(lit) : null;
        EffectSet iterEff = sum != null ? sum.effects() : tf.effects();
        boolean iterReturnsAlias;
        if (sum != null) {
            w.applyCallableSummaryEffects(sum);
            iterReturnsAlias =
                    !sum.returnKnown()
                            || sum.returnThis()
                            || !iterEff.borrowThis()
                            || !iterEff.uniqueResult();
        } else {
            w.applyEffects(iterEff);
            iterReturnsAlias = !iterEff.uniqueResult() || !iterEff.borrowThis();
        }
        if (!iterEff.borrowThis()) {
            w.markStoredOrigin(fromOrig, "iterator", fromExpr);
        }
        boolean mutReceiver = iterEff.mutThis();
        boolean sharedIter = false;
        Type retType = TypeAlgebra.unwrapFrozen(Type.withoutNull(tf.result()));
        if (retType instanceof Type.Instance retInst) {
            boolean[] flags = applyBabbleIteratorStep(ec, w, retInst);
            if (iterReturnsAlias) {
                mutReceiver |= flags[0];
                sharedIter |= flags[1];
            }
        } else if (retType instanceof Type.JavaInstance ji
                && java.util.Iterator.class.isAssignableFrom(ji.type())) {
            boolean[] flags = applyBabbleIteratorStep(ec, w, inst);
            if (iterReturnsAlias) {
                mutReceiver |= flags[0] || true;
                sharedIter |= flags[1];
            }
        }
        if (sharedIter) {
            w.markStoredOrigin(fromOrig, "collection from iterator", fromExpr);
        }
        if (mutReceiver) {
            if (w.containsFrozen(rawFrom)) {
                w.reportOnce("Cannot mutate frozen value via iterator", fromExpr);
            }
            w.recordTargetMutation(fromOrig, fromExpr, "iterator", fromExpr, false);
        }
    }

    private static boolean[] applyBabbleIteratorStep(
            EffectChecker ec, EffectBodyWalker w, Type.Instance iterInst) {
        boolean mut = false;
        boolean shared = false;
        for (String step : new String[] {"hasNext", "next"}) {
            TypeNode.Member m = ec.checker.findMemberOnNode(iterInst.node(), step);
            if (m != null
                    && ec.checker.memberTypeForEffects(iterInst.node(), m)
                            instanceof Type.Function fn) {
                BabbleParser.FunctionLiteralContext lit =
                        m.function != null ? m.function : ec.checker.literalOf(fn);
                EffectChecker.CallableSummary sum = lit != null ? ec.summaries.get(lit) : null;
                EffectSet eff = sum != null ? sum.effects() : fn.effects();
                if (sum != null) {
                    w.applyCallableSummaryEffects(sum);
                } else {
                    w.applyEffects(eff);
                }
                mut |= eff.mutThis();
                shared |= !eff.borrowThis();
            }
        }
        return new boolean[] {mut, shared};
    }

    static boolean isArrayProtocolMethod(String name) {
        return "size".equals(name)
                || "get".equals(name)
                || "set".equals(name)
                || "equals".equals(name)
                || "hashCode".equals(name)
                || "toString".equals(name);
    }

    static boolean isNonReassignedBareBinding(
            EffectChecker ec, BabbleParser.ExpressionContext expr) {
        while (expr instanceof BabbleParser.BlockExpressionContext b
                && b.block().expression().size() == 1) {
            expr = b.block().expression(0);
        }
        if (expr instanceof BabbleParser.SelectorContext rsel && rsel.expression() == null) {
            Object resolved =
                    ec.checker.resolveNameForEffects(
                            rsel.ID().getText(), ec.checker.occurrenceScopeOf(rsel));
            return resolved instanceof ParserRuleContext decl && !ec.checker.isReassigned(decl);
        }
        return false;
    }

    static Reachability.Origin evalArrayOfCall(
            EffectChecker ec,
            EffectBodyWalker w,
            ParserRuleContext call,
            List<BabbleParser.CallParameterContext> paramsList) {
        BabbleParser.ExpressionContext[] argExprs =
                new BabbleParser.ExpressionContext[paramsList.size()];
        Reachability.Origin[] argOrigins = new Reachability.Origin[paramsList.size()];
        CallContract.SlotMode[] modes = new CallContract.SlotMode[paramsList.size()];
        List<CallTransfer.CallArg> callArgs = new ArrayList<>(paramsList.size());
        BitSet absorbed = new BitSet(paramsList.size());
        for (int i = 0; i < paramsList.size(); i++) {
            argExprs[i] = paramsList.get(i).expression();
            argOrigins[i] = w.eval(argExprs[i]);
            Type argType = w.effectiveType(argExprs[i]);
            boolean imm = ec.javaResolver.isDeeplyImmutable(argType);
            modes[i] =
                    imm
                            ? CallContract.SlotMode.IMMUTABLE_BORROW
                            : new CallContract.SlotMode(false, false, false, false, false);
            if (!imm) {
                absorbed.set(i);
            }
            callArgs.add(simplePreservingArg(i, argExprs[i], argType, argOrigins[i], List.of()));
        }
        CallContract contract =
                new CallContract(
                        ALLOC_NOTHROW,
                        false,
                        true,
                        false,
                        false,
                        Set.of(),
                        Set.of(),
                        null,
                        modes,
                        false,
                        List.of(),
                        new CallContract.ReturnRecipe.Fresh(absorbed, false, false),
                        false);
        return CallTransfer.apply(
                contract,
                CallTransfer.CallSiteInput.receiverless(
                        call, "array", Type.ANY, Reachability.Origin.IMMUTABLE, callArgs),
                w.state,
                w);
    }

    static Reachability.Origin evalArrayMethodCall(
            EffectChecker ec,
            EffectBodyWalker w,
            ParserRuleContext call,
            BabbleParser.ExpressionContext receiverExpr,
            Reachability.Origin recvOrig,
            Type recvType,
            Type.Array arr,
            String methodName,
            List<BabbleParser.CallParameterContext> args,
            BabbleParser.ExpressionContext[] argExprs,
            Reachability.Origin[] argOrigins,
            Type resType) {
        if (resType == Type.ERROR) {
            return Reachability.Origin.IMMUTABLE;
        }
        CallContract contract;
        List<CallTransfer.CallArg> callArgs = new ArrayList<>(argExprs.length);
        switch (methodName) {
            case "size" -> {
                contract =
                        new CallContract(
                                PURE_NOTHROW,
                                false,
                                true,
                                false,
                                false,
                                Set.of(),
                                Set.of(),
                                CallContract.SlotMode.IMMUTABLE_BORROW,
                                new CallContract.SlotMode[0],
                                false,
                                List.of(),
                                CallContract.ReturnRecipe.IMMUTABLE,
                                false);
            }
            case "get" -> {
                contract =
                        new CallContract(
                                ALLOC_THROWING,
                                false,
                                false,
                                false,
                                false,
                                Set.of(),
                                Set.of(),
                                CallContract.SlotMode.CONST_BORROW,
                                new CallContract.SlotMode[] {
                                    CallContract.SlotMode.IMMUTABLE_BORROW
                                },
                                false,
                                List.of(),
                                new CallContract.ReturnRecipe.Projection(
                                        true,
                                        new BitSet(0),
                                        InitEffectAnalyzer.literalIndexSegment(argExprs),
                                        true),
                                false);
                for (int i = 0; i < argExprs.length; i++) {
                    callArgs.add(
                            simplePreservingArg(
                                    i,
                                    argExprs[i],
                                    w.effectiveType(argExprs[i]),
                                    argOrigins[i],
                                    List.of()));
                }
            }
            case "set" -> {
                int valIdx = -1;
                for (int i = 0; i < args.size(); i++) {
                    if ("value".equals(ScopeAnalysis.callParamName(args.get(i)))) {
                        valIdx = i;
                        break;
                    }
                }
                if (valIdx < 0
                        && args.size() >= 2
                        && ScopeAnalysis.callParamName(args.get(1)) == null) {
                    valIdx = 1;
                }
                CallContract.SlotMode[] pModes = new CallContract.SlotMode[argExprs.length];
                for (int i = 0; i < argExprs.length; i++) {
                    Type t = w.effectiveType(argExprs[i]);
                    boolean isVal = (i == valIdx) && !ec.javaResolver.isDeeplyImmutable(t);
                    pModes[i] =
                            isVal
                                    ? new CallContract.SlotMode(false, false, false, false, false)
                                    : CallContract.SlotMode.IMMUTABLE_BORROW;
                    callArgs.add(simplePreservingArg(i, argExprs[i], t, argOrigins[i], List.of()));
                }
                contract =
                        new CallContract(
                                ALLOC_THROWING,
                                false,
                                false,
                                false,
                                false,
                                Set.of(),
                                Set.of(),
                                CallContract.SlotMode.SHALLOW_MUT,
                                pModes,
                                false,
                                List.of(),
                                CallContract.ReturnRecipe.IMMUTABLE,
                                true);
            }
            case "equals" -> {
                CallContract.SlotMode[] pModes =
                        argExprs.length == 1
                                ? new CallContract.SlotMode[] {CallContract.SlotMode.CONST_BORROW}
                                : new CallContract.SlotMode[0];
                for (int i = 0; i < argExprs.length; i++) {
                    callArgs.add(
                            simplePreservingArg(
                                    i,
                                    argExprs[i],
                                    w.effectiveType(argExprs[i]),
                                    argOrigins[i],
                                    List.of()));
                }
                contract =
                        new CallContract(
                                ec.javaResolver.singleEqualityProfile(arr.element()),
                                false,
                                false,
                                false,
                                false,
                                Set.of(),
                                Set.of(),
                                CallContract.SlotMode.CONST_BORROW,
                                pModes,
                                false,
                                List.of(),
                                CallContract.ReturnRecipe.IMMUTABLE,
                                false);
            }
            case "hashCode" -> {
                contract =
                        new CallContract(
                                ec.javaResolver.hashCodeProfile(arr.element()),
                                false,
                                false,
                                false,
                                false,
                                Set.of(),
                                Set.of(),
                                CallContract.SlotMode.CONST_BORROW,
                                new CallContract.SlotMode[0],
                                false,
                                List.of(),
                                CallContract.ReturnRecipe.IMMUTABLE,
                                false);
            }
            case "toString" -> {
                contract =
                        new CallContract(
                                ec.javaResolver.toStringProfile(arr.element()),
                                false,
                                false,
                                false,
                                false,
                                Set.of(),
                                Set.of(),
                                CallContract.SlotMode.CONST_BORROW,
                                new CallContract.SlotMode[0],
                                false,
                                List.of(),
                                CallContract.ReturnRecipe.IMMUTABLE,
                                false);
            }
            default -> {
                return Reachability.Origin.IMMUTABLE;
            }
        }
        return CallTransfer.apply(
                contract,
                CallTransfer.CallSiteInput.methodCall(
                        call,
                        methodName,
                        methodName,
                        resType,
                        receiverExpr,
                        receiverExpr.getText(),
                        recvType,
                        recvOrig,
                        callArgs),
                w.state,
                w);
    }

    static Reachability.Origin evalRangeMethodCall(
            EffectChecker ec,
            EffectBodyWalker w,
            ParserRuleContext call,
            BabbleParser.ExpressionContext receiverExpr,
            Reachability.Origin recvOrig,
            Type elemType,
            String methodName,
            BabbleParser.ExpressionContext[] argExprs,
            Type resType) {
        if (resType == Type.ERROR) {
            return Reachability.Origin.IMMUTABLE;
        }
        Class<?> ownerClass = rangeRuntimeClass(elemType);
        Class<?>[] paramTypes =
                switch (methodName) {
                    case "contains" -> new Class<?>[] {Object.class};
                    case "step" -> new Class<?>[] {elemType == Type.LONG ? long.class : int.class};
                    case "equals" -> new Class<?>[] {Object.class};
                    default -> new Class<?>[0];
                };
        java.lang.reflect.Method m = null;
        try {
            m = ownerClass.getMethod(methodName, paramTypes);
        } catch (NoSuchMethodException ignored) {
            // Fall through to name-based lookup below.
        }
        if (m == null) {
            m = JavaEffectResolver.lookupPublicMethod(ownerClass, methodName);
        }
        EffectChecker.JavaCallProfile prof =
                ec.javaResolver.resolveJavaMethodProfile(ownerClass, methodName, m);
        EffectSet eff = prof.effects();
        if ("step".equals(methodName)
                && argExprs.length == 1
                && EffectBodyWalker.isPositiveIntegerConstant(argExprs[0])
                && eff.isPure()
                && eff.isHermetic()
                && eff.isDeterministic()) {
            eff = PURE_NOTHROW;
        } else if (elemType == Type.STRING
                && ("contains".equals(methodName)
                        || "isEmpty".equals(methodName)
                        || "equals".equals(methodName)
                        || "hashCode".equals(methodName)
                        || "toString".equals(methodName))
                && eff.isPure()
                && eff.isHermetic()
                && eff.isDeterministic()) {
            EffectSet cmpEff = ec.javaResolver.comparisonProfile(Type.STRING, Type.STRING);
            if (cmpEff.isNothrow()) {
                eff = PURE_NOTHROW;
            }
        }
        boolean hasRecv = receiverExpr != null;
        CallContract.ReturnRecipe recipe =
                ec.javaResolver.isDeeplyImmutable(resType)
                        ? CallContract.ReturnRecipe.IMMUTABLE
                        : (hasRecv
                                ? new CallContract.ReturnRecipe.Projection(
                                        true, new BitSet(0), null, false)
                                : new CallContract.ReturnRecipe.Fresh(new BitSet(0), false, false));
        CallContract contract =
                new CallContract(
                        eff,
                        false,
                        false,
                        false,
                        false,
                        Set.of(),
                        Set.of(),
                        hasRecv ? CallContract.SlotMode.CONST_BORROW : null,
                        new CallContract.SlotMode[0],
                        false,
                        List.of(),
                        recipe,
                        false);
        CallTransfer.CallSiteInput input =
                hasRecv
                        ? CallTransfer.CallSiteInput.methodCall(
                                call,
                                methodName,
                                methodName,
                                resType,
                                receiverExpr,
                                receiverExpr.getText(),
                                w.effectiveType(receiverExpr),
                                recvOrig,
                                List.of())
                        : CallTransfer.CallSiteInput.receiverless(
                                call,
                                methodName,
                                resType,
                                Reachability.Origin.IMMUTABLE,
                                List.of());
        return CallTransfer.apply(contract, input, w.state, w);
    }

    private static Class<?> rangeRuntimeClass(Type elemType) {
        if (elemType == Type.BYTE || elemType == Type.SHORT || elemType == Type.INT) {
            return org.babblelang.runtime.jvm.IntRange.class;
        }
        if (elemType == Type.LONG) {
            return org.babblelang.runtime.jvm.LongRange.class;
        }
        if (elemType == Type.CHAR) {
            return org.babblelang.runtime.jvm.CharRange.class;
        }
        if (elemType == Type.FLOAT || elemType == Type.DOUBLE) {
            return org.babblelang.runtime.jvm.DoubleRange.class;
        }
        return org.babblelang.runtime.jvm.Range.class;
    }
}
