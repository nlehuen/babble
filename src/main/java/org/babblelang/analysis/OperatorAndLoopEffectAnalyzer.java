package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedOverloadResolution;
import org.babblelang.analysis.typed.TypedParam;
import org.babblelang.effects.Effect;
import org.babblelang.runtime.jvm.Operators;

/**
 * ANTLR-free operator-method, binary/unary operator, range, and {@code for}-loop effect analysis
 * ({@code BIP053-I1}).
 */
final class OperatorAndLoopEffectAnalyzer {
    private OperatorAndLoopEffectAnalyzer() {}

    static Reachability.Origin evalFor(CoreEffectAnalyzer w, TypedExpr.For ctx) {
        EffectChecker ec = w.ec;
        Reachability.Origin iterOrig = w.eval(ctx.iterable());
        Type iterType = w.effectiveType(ctx.iterable());
        TypedExpr.ForInfo info = ctx.forInfo();
        boolean trackConcurrentMut = false;
        boolean curatedFinite = false;
        boolean isArrayLoop = false;
        if (info != null) {
            w.recordTargetRead(iterOrig, iterType);
            boolean[] flags = {isArrayLoop, curatedFinite, trackConcurrentMut};
            applyForIterableEffects(w, iterType, info, iterOrig, ctx.iterable(), flags);
            isArrayLoop = flags[0];
            curatedFinite = flags[1];
            trackConcurrentMut = flags[2];
        }
        Object loopKey = ctx.binding() != null ? ctx.binding() : ctx;
        Type loopVarType = ctx.varType();
        Reachability.Origin elemOrig;
        if (loopVarType == null || ec.javaResolver.isDeeplyImmutable(loopVarType)) {
            elemOrig = Reachability.Origin.IMMUTABLE;
        } else {
            Reachability.Origin flat = iterOrig.flattenElements();
            elemOrig =
                    new Reachability.Origin(
                            flat.params,
                            flat.aliasesThis,
                            flat.external,
                            false,
                            null,
                            false,
                            null,
                            Set.of(loopKey),
                            new Reachability.PathKey(loopKey, List.of()));
            Reachability.Origin element = iterOrig.deriveProjection(false);
            elemOrig = elemOrig.join(element.owned() ? element.withoutUnique() : element);
        }
        Reachability.Origin[] breakAcc = new Reachability.Origin[1];
        List<Map<Object, Reachability.Origin>> breakEnvs = new ArrayList<>();
        List<Map<Object, Reachability.Origin>> continueEnvs = new ArrayList<>();
        w.flow.loopBreakOrigins.push(breakAcc);
        w.flow.loopBreakEnvs.push(breakEnvs);
        w.flow.loopContinueEnvs.push(continueEnvs);
        EffectFlowState.ActiveForLoop activeLoop =
                trackConcurrentMut ? new EffectFlowState.ActiveForLoop(iterOrig) : null;
        if (activeLoop != null) {
            w.flow.activeForIterables.add(activeLoop);
        }
        boolean outerHermetic = w.accum.hermetic;
        boolean outerNothrow = w.accum.nothrow;
        boolean outerTerminating = w.accum.terminating;
        w.accum.hermetic = true;
        w.accum.nothrow = true;
        w.accum.terminating = true;
        Reachability.Origin bodyOrig = Reachability.Origin.IMMUTABLE;
        try {
            int iter = 0;
            while (true) {
                breakEnvs.clear();
                continueEnvs.clear();
                Map<Object, Reachability.Origin> before = new HashMap<>(w.flow.env);
                w.flow.env.put(loopKey, elemOrig);
                bodyOrig = w.eval(ctx.body());
                w.flow.env.remove(loopKey);
                Map<Object, Reachability.Origin> backEdge = w.flow.env;
                for (Map<Object, Reachability.Origin> ce : continueEnvs) {
                    ce.remove(loopKey);
                    backEdge = w.mergeEnvs(backEdge, ce);
                }
                Map<Object, Reachability.Origin> merged =
                        iter++ < 2 ? w.mergeEnvs(before, backEdge) : w.widenEnvs(before, backEdge);
                if (CoreEffectAnalyzer.envsEqual(merged, before)) {
                    for (Map<Object, Reachability.Origin> be : breakEnvs) {
                        be.remove(loopKey);
                        merged = w.mergeEnvs(merged, be);
                    }
                    w.flow.env = merged;
                    break;
                }
                w.flow.env = merged;
            }
        } finally {
            w.flow.loopBreakEnvs.pop();
            w.flow.loopContinueEnvs.pop();
            boolean bodyHermetic = w.accum.hermetic;
            boolean bodyNothrow = w.accum.nothrow;
            boolean bodyTerminating = w.accum.terminating;
            w.accum.hermetic = outerHermetic && bodyHermetic;
            w.accum.nothrow = outerNothrow && bodyNothrow;
            w.accum.terminating = outerTerminating && bodyTerminating;
            boolean loopMutated = activeLoop != null && activeLoop.mutated;
            if (activeLoop != null) {
                w.flow.activeForIterables.remove(w.flow.activeForIterables.size() - 1);
                if (curatedFinite && (loopMutated || !bodyHermetic)) {
                    w.accum.terminating = false;
                    w.accum.nothrow = false;
                }
            }
            if (w.config.emitDiagnostics()) {
                boolean loopFinite = isArrayLoop || (curatedFinite && !loopMutated && bodyHermetic);
                boolean loopNothrowOk = loopFinite && bodyNothrow && (isArrayLoop || outerNothrow);
                EnumSet<Effect> fx = EnumSet.noneOf(Effect.class);
                if (bodyHermetic) {
                    fx.add(Effect.PURE);
                    fx.add(Effect.HERMETIC);
                }
                if (loopNothrowOk) {
                    fx.add(Effect.NOTHROW);
                }
                EffectSet loopEff =
                        EffectSet.ofInferred(
                                fx, false, false, false, loopFinite && bodyTerminating);
                w.tree.lowering().setForEffects(ctx.nodeId(), loopEff);
                ec.host.loweringSink().onForEffects(ctx.astOrigin(), loopEff);
            }
            w.flow.loopBreakOrigins.pop();
        }
        return breakAcc[0] != null
                ? EffectEscapeRules.joinBranchValues(w.state, bodyOrig, breakAcc[0])
                : bodyOrig;
    }

    static Reachability.Origin evalBinaryOp(CoreEffectAnalyzer w, TypedExpr.BinaryOp bin) {
        Reachability.Origin leftOrig = w.eval(bin.left());
        Reachability.Origin rightOrig = w.eval(bin.right());
        String op = bin.op();
        Type lt = w.effectiveType(bin.left());
        Type rt = w.effectiveType(bin.right());
        Type res = bin.type();
        if (res == Type.ERROR
                || lt == Type.ERROR
                || rt == Type.ERROR
                || w.hasPriorDiagnostic(bin)) {
            return Reachability.Origin.IMMUTABLE;
        }
        String opMethod = Operators.method(op);
        if (opMethod != null) {
            Reachability.Origin opOrig =
                    applyOperatorMethodEffects(
                            w, bin, opMethod, bin.left(), leftOrig, lt, bin.right(), rightOrig);
            if (opOrig != null) {
                boolean allInstances = true;
                for (Type m : Type.membersOf(TypeAlgebra.unwrapFrozen(lt))) {
                    if (!(m instanceof Type.Instance)) {
                        allInstances = false;
                        break;
                    }
                }
                if (allInstances) {
                    return opOrig;
                }
                applyBuiltinBinaryEffects(w, bin, op, lt, rt, res, leftOrig, rightOrig);
                return opOrig;
            }
        }
        applyBuiltinBinaryEffects(w, bin, op, lt, rt, res, leftOrig, rightOrig);
        return Reachability.Origin.IMMUTABLE;
    }

    private static void applyBuiltinBinaryEffects(
            CoreEffectAnalyzer w,
            TypedExpr.BinaryOp bin,
            String op,
            Type lt,
            Type rt,
            Type res,
            Reachability.Origin leftOrig,
            Reachability.Origin rightOrig) {
        if (lt == Type.NOTHING || rt == Type.NOTHING) {
            return;
        }
        EffectChecker ec = w.ec;
        switch (op) {
            case "+" -> {
                if (res == Type.STRING && (lt == Type.STRING || rt == Type.STRING)) {
                    if (lt != Type.STRING) {
                        w.applyEffects(ec.javaResolver.toStringProfile(lt));
                        if (lt instanceof Type.Array) {
                            w.recordTargetRead(leftOrig, lt);
                        }
                    }
                    if (rt != Type.STRING) {
                        w.applyEffects(ec.javaResolver.toStringProfile(rt));
                        if (rt instanceof Type.Array) {
                            w.recordTargetRead(rightOrig, rt);
                        }
                    }
                }
            }
            case "==", "!=", "<>" -> {
                w.applyEffects(ec.javaResolver.equalityProfile(lt, rt));
                if (lt instanceof Type.Array) {
                    w.recordTargetRead(leftOrig, lt);
                }
                if (rt instanceof Type.Array) {
                    w.recordTargetRead(rightOrig, rt);
                }
            }
            case "<", "<=", ">", ">=" -> w.applyEffects(ec.javaResolver.comparisonProfile(lt, rt));
            case "mod", "//" -> {
                if (!(lt instanceof Type.Instance)
                        && !CoreEffectAnalyzer.isNonZeroIntegerConstant(bin.right())) {
                    w.accum.nothrow = false;
                }
            }
            default -> {}
        }
    }

    static Reachability.Origin applyOperatorMethodEffects(
            CoreEffectAnalyzer w,
            Object at,
            String methodName,
            TypedExpr recvExpr,
            Reachability.Origin recvOrig,
            Type recvType,
            TypedExpr argExpr,
            Reachability.Origin argOrig) {
        EffectChecker ec = w.ec;
        Type unwrapped = TypeAlgebra.unwrapFrozen(recvType);
        List<Type.Instance> insts = new ArrayList<>();
        for (Type m : Type.membersOf(unwrapped)) {
            if (m instanceof Type.Instance inst) {
                insts.add(inst);
            }
        }
        if (insts.isEmpty()) {
            return null;
        }
        Type resType = at instanceof TypedExpr e ? e.type() : Type.BOOL;
        TypedOverloadResolution roc =
                at instanceof TypedExpr e
                        ? w.tree.typingFacts().resolvedOverloadCall(e.nodeId())
                        : null;
        if (roc != null && !roc.isSplit() && roc.altType() != null) {
            boolean iface = insts.size() == 1 && insts.get(0).node().isInterface();
            return applyOperatorFnEffects(
                    w,
                    at,
                    methodName,
                    roc.altType(),
                    iface ? -1 : roc.directCallableId(),
                    recvExpr,
                    recvOrig,
                    recvType,
                    argExpr,
                    argOrig,
                    resType);
        }
        Reachability.Origin joined = null;
        for (Type.Instance inst : insts) {
            TypeNode.Member member = ec.host.findMember(inst.node(), methodName);
            if (member == null) {
                continue;
            }
            boolean iface = inst.node().isInterface();
            Type mt = ec.host.memberType(inst.node(), member);
            if (mt instanceof Type.Function tf) {
                int cid = -1;
                if (!iface) {
                    cid = ec.host.memberCallableId(member);
                    if (cid <= 0) {
                        cid = w.tree.typingFacts().functionLiteralId(tf);
                    }
                }
                Reachability.Origin o =
                        applyOperatorFnEffects(
                                w,
                                at,
                                methodName,
                                tf,
                                cid,
                                recvExpr,
                                recvOrig,
                                recvType,
                                argExpr,
                                argOrig,
                                resType);
                joined = joined == null ? o : joined.join(o);
            } else if (mt instanceof Type.Overloaded ov) {
                for (Type.Function tf : ov.alternatives()) {
                    int cid = iface ? -1 : w.tree.typingFacts().functionLiteralId(tf);
                    Reachability.Origin o =
                            applyOperatorFnEffects(
                                    w,
                                    at,
                                    methodName,
                                    tf,
                                    cid,
                                    recvExpr,
                                    recvOrig,
                                    recvType,
                                    argExpr,
                                    argOrig,
                                    resType);
                    joined = joined == null ? o : joined.join(o);
                }
            }
        }
        return joined;
    }

    private static Reachability.Origin applyOperatorFnEffects(
            CoreEffectAnalyzer w,
            Object at,
            String methodName,
            Type.Function tf,
            int targetCid,
            TypedExpr recvExpr,
            Reachability.Origin recvOrig,
            Type recvType,
            TypedExpr argExpr,
            Reachability.Origin argOrig,
            Type resType) {
        EffectChecker ec = w.ec;
        EffectChecker.CallableSummary sum = targetCid > 0 ? ec.summaries.get(targetCid) : null;
        EffectSet eff = sum != null ? sum.effects() : tf.effects();
        if (sum != null) {
            w.applyCallableSummaryEffects(sum);
        } else {
            w.applyEffects(eff);
            if (!eff.isNothrow()) {
                w.accum.throwsJavaError = true;
            }
        }
        if (argExpr != null && tf.forwardedEffectParams().contains(0)) {
            Type argT = w.effectiveType(argExpr);
            for (Type member : Type.membersOf(TypeAlgebra.unwrapFrozen(Type.withoutNull(argT)))) {
                if (member instanceof Type.Function cbFn) {
                    int cbCid = w.tree.typingFacts().functionLiteralId(cbFn);
                    EffectChecker.CallableSummary cbSum =
                            cbCid > 0 ? ec.summaries.get(cbCid) : null;
                    if (cbSum != null) {
                        w.applyCallableSummaryEffects(cbSum);
                    } else {
                        w.applyEffects(cbFn.effects());
                        if (!cbFn.effects().isNothrow()) {
                            w.accum.throwsJavaError = true;
                        }
                    }
                } else {
                    w.applyEffects(EffectSet.EMPTY);
                }
            }
        } else if (argExpr == null
                && !tf.forwardedEffectParams().isEmpty()
                && !tf.parameters().isEmpty()) {
            for (int fIdx : tf.forwardedEffectParams()) {
                if (fIdx < tf.parameters().size()
                        && tf.parameters().get(fIdx).type() instanceof Type.Function cbFn) {
                    w.applyEffects(cbFn.effects());
                } else {
                    w.applyEffects(EffectSet.EMPTY);
                }
            }
        }
        boolean recvShallow = sum == null || !sum.deepMutThis();
        if (eff.mutThis()) {
            if (CoreEffectAnalyzer.containsFrozen(recvType)) {
                w.reportOnce("Cannot call mut method " + methodName + " on frozen value", at);
            }
            w.recordTargetMutation(
                    recvOrig, recvExpr, "operator method " + methodName, at, recvShallow);
        }
        if (sum != null && sum.readsThis()) {
            w.recordTargetRead(recvOrig, recvType);
        }
        if (!eff.borrowThis()) {
            if (recvOrig.owned() && recvOrig.uniqueOwner != null) {
                w.demoteUniqueOwner(recvOrig.uniqueOwner, Reachability.Origin.IMMUTABLE);
            }
            w.markStoredOrigin(recvOrig, "operator method " + methodName, at);
        }
        boolean mutP = false;
        boolean borrowP = true;
        boolean uniqueP = false;
        if (argExpr != null && !tf.parameters().isEmpty()) {
            mutP =
                    sum != null
                            ? (sum.mutParams().length > 0 && sum.mutParams()[0])
                            : tf.parameters().get(0).mut();
            borrowP =
                    sum != null
                            ? (sum.borrowParams().length > 0 && sum.borrowParams()[0])
                            : tf.parameters().get(0).borrow();
            uniqueP =
                    sum != null
                            ? (sum.uniqueParams().length > 0 && sum.uniqueParams()[0])
                            : tf.parameters().get(0).unique();
            boolean readP = sum != null && sum.readParams().length > 0 && sum.readParams()[0];
            if (uniqueP && !argOrig.moved) {
                Type argType = w.effectiveType(argExpr);
                if (CoreEffectAnalyzer.containsFrozen(argType)) {
                    w.reportOnce(
                            "Argument for unique parameter of operator method "
                                    + methodName
                                    + " cannot be frozen",
                            argExpr);
                } else if (!argOrig.unique
                        && argOrig != Reachability.Origin.IMMUTABLE
                        && !ec.javaResolver.isDeeplyImmutable(argType)
                        && argType != Type.ERROR) {
                    w.reportOnce(
                            "Argument for unique parameter of operator method "
                                    + methodName
                                    + " must be unique",
                            argExpr);
                } else if (!borrowP
                        && argOrig.unique
                        && argOrig.uniqueOwner instanceof BindingId decl) {
                    MatchEffectAnalyzer.checkCaseConsume(
                            w, decl, "consume", w.tree.exprLabel(argExpr), argExpr.span());
                    if (w.config.paramIndex().containsKey(decl)
                            && w.accum.borrowParams[w.config.paramIndex().get(decl)]) {
                        w.reportOnce(
                                "Cannot move borrowed parameter " + w.tree.exprLabel(argExpr),
                                argExpr);
                    } else {
                        w.flow.env.put(decl, Reachability.Origin.MOVED);
                    }
                }
            }
            if (mutP) {
                if (CoreEffectAnalyzer.containsFrozen(w.effectiveType(argExpr))) {
                    w.reportOnce(
                            "Cannot pass frozen value to mut parameter of operator method "
                                    + methodName,
                            argExpr);
                }
                w.recordTargetMutation(
                        argOrig, argExpr, "operator method " + methodName, at, false);
            }
            if (readP) {
                w.recordTargetRead(argOrig, w.effectiveType(argExpr));
            }
            if (!borrowP) {
                if (!uniqueP && argOrig.owned() && argOrig.uniqueOwner != null) {
                    w.demoteUniqueOwner(
                            argOrig.uniqueOwner,
                            eff.mutThis() ? recvOrig : Reachability.Origin.IMMUTABLE);
                }
                if (eff.mutThis()) {
                    EffectEscapeRules.taintReachableLocals(w.state, argOrig, recvOrig);
                }
                w.markStoredOrigin(argOrig, "operator method " + methodName, at);
            }
            boolean conflict =
                    (eff.mutThis()
                                    && Reachability.staticallyAliases(
                                            recvOrig, recvShallow, argOrig, false))
                            || ((mutP || uniqueP)
                                    && Reachability.staticallyAliases(
                                            argOrig, false, recvOrig, false));
            if (conflict) {
                String recvLabel = w.tree.exprLabel(recvExpr);
                String argLabel = w.tree.exprLabel(argExpr);
                String mutLabel = eff.mutThis() ? recvLabel : argLabel;
                String otherLabel = eff.mutThis() ? argLabel : recvLabel;
                w.reportOnce(
                        "Exclusivity error: mut target "
                                + mutLabel
                                + " aliases argument "
                                + otherLabel,
                        argExpr);
            }
        }
        boolean immRes = ec.javaResolver.isDeeplyImmutable(resType);
        boolean fnRes = resType instanceof Type.Function || resType instanceof Type.Overloaded;
        if (immRes && !fnRes) {
            return Reachability.Origin.IMMUTABLE;
        }
        if (eff.uniqueResult()) {
            return Reachability.Origin.ofUnique(at, null, false);
        }
        boolean known = sum != null && sum.returnKnown();
        boolean resultDiscarded = at != null && at == w.flow.discardedExprKey;
        Reachability.Origin out =
                (known ? sum.returnExternal() : !(eff.isHermetic() && eff.isDeterministic()))
                        ? Reachability.Origin.ofExternal(null, false)
                        : Reachability.Origin.IMMUTABLE;
        boolean includeRecv = !known || sum.returnThis() || !eff.borrowThis();
        if (includeRecv && recvOrig != null && recvOrig != Reachability.Origin.IMMUTABLE) {
            if (!resultDiscarded && recvOrig.owned() && recvOrig.uniqueOwner != null) {
                w.demoteUniqueOwner(recvOrig.uniqueOwner, Reachability.Origin.IMMUTABLE);
            }
            Reachability.Origin flat = recvOrig.flattenElements();
            out = out == Reachability.Origin.IMMUTABLE ? flat : out.join(flat);
        }
        if (argExpr != null && argOrig != null && argOrig != Reachability.Origin.IMMUTABLE) {
            boolean includeArg = !known || sum.returnParams().get(0) || !borrowP;
            if (includeArg) {
                if (!resultDiscarded && argOrig.owned() && argOrig.uniqueOwner != null) {
                    w.demoteUniqueOwner(argOrig.uniqueOwner, Reachability.Origin.IMMUTABLE);
                }
                Reachability.Origin flat = argOrig.flattenElements();
                out = out == Reachability.Origin.IMMUTABLE ? flat : out.join(flat);
            }
        }
        if (out == Reachability.Origin.IMMUTABLE) {
            return fnRes
                    ? Reachability.Origin.IMMUTABLE
                    : Reachability.Origin.ofUnique(at, null, false);
        }
        return out.owned() ? out.withoutUnique() : out;
    }

    private static boolean isRestParamExpr(TypedExpr expr, CoreEffectAnalyzer w) {
        BindingId decl = w.resolveOwnedLocalDecl(expr);
        if (decl == null) {
            return false;
        }
        Integer idx = w.config.paramIndex().get(decl);
        if (idx == null || idx < 0 || idx >= w.params.size()) {
            return false;
        }
        TypedParam p = w.params.get(idx);
        return p.isRest() && !p.isVar();
    }

    static void applyForIterableEffects(
            CoreEffectAnalyzer w,
            Type iterType,
            TypedExpr.ForInfo info,
            Reachability.Origin iterOrig,
            TypedExpr iterableExpr,
            boolean[] flags) {
        if (info == null) {
            w.accum.terminating = false;
            w.accum.nothrow = false;
            return;
        }
        applyForIterableEffects(
                w,
                iterType,
                info.kind(),
                info.iteratorFn(),
                info.hasNextFn(),
                info.nextFn(),
                iterOrig,
                iterableExpr,
                flags);
    }

    static void applyForIterableEffects(
            CoreEffectAnalyzer w,
            Type iterType,
            TypeChecker.ForIterableInfo info,
            Reachability.Origin iterOrig,
            TypedExpr iterableExpr,
            boolean[] flags) {
        if (info == null) {
            w.accum.terminating = false;
            w.accum.nothrow = false;
            return;
        }
        applyForIterableEffects(
                w,
                iterType,
                info.kind(),
                info.iteratorFn(),
                info.hasNextFn(),
                info.nextFn(),
                iterOrig,
                iterableExpr,
                flags);
    }

    private static void applyForIterableEffects(
            CoreEffectAnalyzer w,
            Type iterType,
            LoweringTargets.ForKind kind,
            Type.Function iteratorFn,
            Type.Function hasNextFn,
            Type.Function nextFn,
            Reachability.Origin iterOrig,
            TypedExpr iterableExpr,
            boolean[] flags) {
        EffectChecker ec = w.ec;
        switch (kind) {
            case ARRAY, COUNTED_RANGE -> flags[0] = true;
            case JAVA_ITERABLE -> {
                boolean curatedFinite = false;
                boolean curatedNothrow = false;
                Type unwrapped = iterType instanceof Type.Frozen f ? f.of() : iterType;
                if (unwrapped instanceof Type.JavaInstance ji) {
                    if (ji.type() == org.babblelang.runtime.jvm.Range.class) {
                        curatedFinite = true;
                        curatedNothrow = true;
                    } else {
                        EffectChecker.JavaCallProfile iterProf =
                                ec.javaResolver.resolveJavaMethodProfile(
                                        ji.type(),
                                        "iterator",
                                        JavaEffectResolver.lookupPublicMethod(
                                                ji.type(), "iterator"));
                        w.applyEffects(iterProf.effects());
                        if (iterProf.mutReceiver()) {
                            w.recordTargetMutation(
                                    iterOrig, iterableExpr, "iterator", iterableExpr, false);
                        }
                        Type unorderedKey = JavaEffectResolver.unorderedHashKeyType(iterType);
                        if (unorderedKey != null) {
                            w.applyEffects(ec.javaResolver.hashCodeProfile(unorderedKey));
                        }
                        if (iterProf.view()) {
                            flags[2] = true;
                            boolean finiteIterable =
                                    java.util.Collection.class.isAssignableFrom(ji.type())
                                            || isRestParamExpr(iterableExpr, w);
                            if (finiteIterable
                                    && iterProf.effects().isHermetic()
                                    && iterProf.effects().terminating()) {
                                curatedFinite = true;
                                curatedNothrow = iterProf.effects().isNothrow();
                            }
                        }
                    }
                }
                if (curatedFinite) {
                    flags[1] = true;
                } else {
                    w.accum.terminating = false;
                }
                if (!curatedNothrow) {
                    w.accum.nothrow = false;
                    w.accum.throwsJavaError = true;
                }
            }
            case JAVA_ITERATOR -> {
                w.accum.terminating = false;
                w.accum.nothrow = false;
                w.accum.throwsJavaError = true;
                applyJavaIteratorMethodEffects(w, iterType);
                if (CoreEffectAnalyzer.containsFrozen(iterType)) {
                    w.reportOnce("Cannot mutate frozen value via for loop", iterableExpr);
                }
                w.recordTargetMutation(iterOrig, iterableExpr, "iterator.next", iterableExpr, true);
            }
            case BABBLE_TO_JAVA_ITERABLE -> {
                w.accum.terminating = false;
                w.accum.nothrow = false;
                w.accum.throwsJavaError = true;
                boolean iterReturnsAlias = true;
                if (iteratorFn != null) {
                    applyJavaIteratorMethodEffects(w, iteratorFn.result());
                    int iterCid = w.tree.typingFacts().functionLiteralId(iteratorFn);
                    EffectChecker.CallableSummary iterSum =
                            iterCid > 0 ? ec.summaries.get(iterCid) : null;
                    EffectSet iterEff = iterSum != null ? iterSum.effects() : iteratorFn.effects();
                    if (iterSum != null) {
                        w.applyCallableSummaryEffects(iterSum);
                        iterReturnsAlias =
                                !iterSum.returnKnown()
                                        || iterSum.returnThis()
                                        || !iterEff.borrowThis();
                    } else {
                        w.applyEffects(iterEff);
                        iterReturnsAlias = !iterEff.uniqueResult() || !iterEff.borrowThis();
                    }
                    if (!iterEff.borrowThis()) {
                        w.markStoredOrigin(iterOrig, "iterator", iterableExpr);
                    }
                    if (iterEff.mutThis() || iterReturnsAlias) {
                        if (CoreEffectAnalyzer.containsFrozen(iterType)) {
                            w.reportOnce("Cannot mutate frozen value via for loop", iterableExpr);
                        }
                        w.recordTargetMutation(
                                iterOrig,
                                iterableExpr,
                                iterEff.mutThis() ? "iterator" : "for loop iterator",
                                iterableExpr,
                                false);
                    }
                }
            }
            case BABBLE_ITERABLE -> {
                w.accum.terminating = false;
                boolean iterReturnsAlias = true;
                if (iteratorFn != null) {
                    int iterCid = w.tree.typingFacts().functionLiteralId(iteratorFn);
                    EffectChecker.CallableSummary iterSum =
                            iterCid > 0 ? ec.summaries.get(iterCid) : null;
                    EffectSet iterEff = iterSum != null ? iterSum.effects() : iteratorFn.effects();
                    if (iterSum != null) {
                        w.applyCallableSummaryEffects(iterSum);
                        iterReturnsAlias =
                                !iterSum.returnKnown()
                                        || iterSum.returnThis()
                                        || !iterSum.effects().uniqueResult();
                    } else {
                        w.applyEffects(iterEff);
                        if (!iterEff.isNothrow()) {
                            w.accum.throwsJavaError = true;
                        }
                        iterReturnsAlias = !iterEff.uniqueResult();
                    }
                    if (!iterEff.borrowThis()) {
                        w.markStoredOrigin(iterOrig, "iterator", iterableExpr);
                    }
                    if (iterEff.mutThis()) {
                        if (CoreEffectAnalyzer.containsFrozen(iterType)) {
                            w.reportOnce("Cannot mutate frozen value via for loop", iterableExpr);
                        }
                        w.recordTargetMutation(
                                iterOrig, iterableExpr, "iterator", iterableExpr, false);
                    }
                }
                boolean mutIter = false;
                boolean sharedIter = false;
                if (hasNextFn != null) {
                    int hnCid = w.tree.typingFacts().functionLiteralId(hasNextFn);
                    EffectChecker.CallableSummary hnSum =
                            hnCid > 0 ? ec.summaries.get(hnCid) : null;
                    EffectSet hnEff = hnSum != null ? hnSum.effects() : hasNextFn.effects();
                    if (hnSum != null) {
                        w.applyCallableSummaryEffects(hnSum);
                    } else {
                        w.applyEffects(hnEff);
                        if (!hnEff.isNothrow()) {
                            w.accum.throwsJavaError = true;
                        }
                    }
                    mutIter |= hnEff.mutThis();
                    sharedIter |= !hnEff.borrowThis();
                }
                if (nextFn != null) {
                    int nxCid = w.tree.typingFacts().functionLiteralId(nextFn);
                    EffectChecker.CallableSummary nxSum =
                            nxCid > 0 ? ec.summaries.get(nxCid) : null;
                    EffectSet nxEff = nxSum != null ? nxSum.effects() : nextFn.effects();
                    if (nxSum != null) {
                        w.applyCallableSummaryEffects(nxSum);
                    } else {
                        w.applyEffects(nxEff);
                        if (!nxEff.isNothrow()) {
                            w.accum.throwsJavaError = true;
                        }
                    }
                    mutIter |= nxEff.mutThis();
                    sharedIter |= !nxEff.borrowThis();
                }
                if (sharedIter && iterReturnsAlias) {
                    w.markStoredOrigin(iterOrig, "for loop iterator", iterableExpr);
                }
                if (mutIter && iterReturnsAlias) {
                    if (CoreEffectAnalyzer.containsFrozen(iterType)) {
                        w.reportOnce("Cannot mutate frozen value via for loop", iterableExpr);
                    }
                    w.recordTargetMutation(
                            iterOrig, iterableExpr, "for loop iterator", iterableExpr, false);
                }
            }
            case BABBLE_ITERATOR -> {
                w.accum.terminating = false;
                boolean mutIter = false;
                if (hasNextFn != null) {
                    w.applyEffects(hasNextFn.effects());
                    int hnCid = w.tree.typingFacts().functionLiteralId(hasNextFn);
                    EffectChecker.CallableSummary hnSum =
                            hnCid > 0 ? ec.summaries.get(hnCid) : null;
                    if ((hnSum != null && hnSum.throwsJavaError())
                            || (hnSum == null && !hasNextFn.effects().isNothrow())) {
                        w.accum.throwsJavaError = true;
                    }
                    if (!hasNextFn.effects().borrowThis()) {
                        w.markStoredOrigin(iterOrig, "hasNext", iterableExpr);
                    }
                    if (hasNextFn.effects().mutThis()) {
                        mutIter = true;
                        w.recordTargetMutation(
                                iterOrig, iterableExpr, "hasNext", iterableExpr, false);
                    }
                }
                if (nextFn != null) {
                    w.applyEffects(nextFn.effects());
                    int nCid = w.tree.typingFacts().functionLiteralId(nextFn);
                    EffectChecker.CallableSummary nSum = nCid > 0 ? ec.summaries.get(nCid) : null;
                    if ((nSum != null && nSum.throwsJavaError())
                            || (nSum == null && !nextFn.effects().isNothrow())) {
                        w.accum.throwsJavaError = true;
                    }
                    if (!nextFn.effects().borrowThis()) {
                        w.markStoredOrigin(iterOrig, "next", iterableExpr);
                    }
                    if (nextFn.effects().mutThis()) {
                        mutIter = true;
                        w.recordTargetMutation(iterOrig, iterableExpr, "next", iterableExpr, false);
                    }
                }
                if (mutIter && CoreEffectAnalyzer.containsFrozen(iterType)) {
                    w.reportOnce("Cannot mutate frozen value via for loop", iterableExpr);
                }
            }
            case DYNAMIC_UNION -> {
                w.accum.terminating = false;
                w.accum.nothrow = false;
                boolean frozenOuter = iterType instanceof Type.Frozen;
                Type unwrapped = frozenOuter ? ((Type.Frozen) iterType).of() : iterType;
                for (Type member : Type.membersOf(Type.withoutNull(unwrapped))) {
                    Type effMember = frozenOuter ? Type.frozen(member) : member;
                    TypeChecker.ForIterableInfo sub = ec.host.resolveForIterableInfo(effMember);
                    if (sub != null && sub.kind() != LoweringTargets.ForKind.DYNAMIC_UNION) {
                        boolean[] subFlags = {false, false, false};
                        applyForIterableEffects(
                                w, effMember, sub, iterOrig, iterableExpr, subFlags);
                        flags[2] |= subFlags[2];
                    }
                }
            }
        }
    }

    private static void applyJavaIteratorMethodEffects(CoreEffectAnalyzer w, Type iterType) {
        Type unwrapped = TypeAlgebra.unwrapFrozen(Type.withoutNull(iterType));
        List<Class<?>> classes = new ArrayList<>();
        collectJavaIteratorClasses(unwrapped, classes);
        if (classes.isEmpty()) {
            classes.add(java.util.Iterator.class);
        }
        for (Class<?> cls : classes) {
            w.applyEffects(
                    w.ec.javaResolver
                            .resolveJavaMethodProfile(
                                    cls,
                                    "hasNext",
                                    JavaEffectResolver.lookupPublicMethod(cls, "hasNext"))
                            .effects());
            w.applyEffects(
                    w.ec.javaResolver
                            .resolveJavaMethodProfile(
                                    cls, "next", JavaEffectResolver.lookupPublicMethod(cls, "next"))
                            .effects());
        }
    }

    private static void collectJavaIteratorClasses(Type t, List<Class<?>> out) {
        if (t == null) {
            return;
        }
        Type u = TypeAlgebra.unwrapFrozen(Type.withoutNull(t));
        if (u instanceof Type.JavaInstance ji
                && java.util.Iterator.class.isAssignableFrom(ji.type())) {
            out.add(ji.type());
        } else if (u instanceof Type.Union union) {
            for (Type m : union.members()) {
                collectJavaIteratorClasses(m, out);
            }
        } else if (u instanceof Type.Intersection inter) {
            for (Type m : inter.members()) {
                collectJavaIteratorClasses(m, out);
            }
        } else if (u instanceof Type.TypeVar tv) {
            collectJavaIteratorClasses(tv.effectiveBound(), out);
        }
    }

    static Reachability.Origin evalRange(CoreEffectAnalyzer w, TypedExpr.RangeExpr range) {
        Reachability.Origin leftOrig = w.eval(range.start());
        Reachability.Origin rightOrig = w.eval(range.end());
        Type res = range.type();
        if (res == Type.ERROR || w.hasPriorDiagnostic(range)) {
            return Reachability.Origin.IMMUTABLE;
        }
        Type elem = Type.rangeElement(res);
        if (elem != null
                && !Type.isNumericScalar(elem)
                && elem != Type.CHAR
                && elem != Type.STRING) {
            w.applyEffects(w.ec.javaResolver.comparisonProfile(elem, elem));
        }
        if (w.ec.javaResolver.isDeeplyImmutable(res)) {
            return Reachability.Origin.IMMUTABLE;
        }
        Reachability.Origin rangeOrig = Reachability.Origin.ofUnique(range, null, false);
        boolean staysUnique = true;
        Type leftType = w.effectiveType(range.start());
        if (!w.ec.javaResolver.isDeeplyImmutable(leftType)) {
            if (!w.isUnattachedUniqueOrImmutable(leftOrig, leftType)) {
                staysUnique = false;
                rangeOrig = rangeOrig.absorbElement(leftOrig);
                if (leftOrig.unique && leftOrig.uniqueOwner != null) {
                    w.demoteUniqueOwner(leftOrig.uniqueOwner, Reachability.Origin.IMMUTABLE);
                }
            }
            w.markStoredOrigin(leftOrig, "range", range.start());
        }
        Type rightType = w.effectiveType(range.end());
        if (!w.ec.javaResolver.isDeeplyImmutable(rightType)) {
            if (!w.isUnattachedUniqueOrImmutable(rightOrig, rightType)) {
                staysUnique = false;
                rangeOrig = rangeOrig.absorbElement(rightOrig);
                if (rightOrig.unique && rightOrig.uniqueOwner != null) {
                    w.demoteUniqueOwner(rightOrig.uniqueOwner, Reachability.Origin.IMMUTABLE);
                }
            }
            w.markStoredOrigin(rightOrig, "range", range.end());
        }
        return staysUnique ? Reachability.Origin.ofUnique(range, null, false) : rangeOrig;
    }
}
