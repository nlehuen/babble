package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.effects.Effect;
import org.babblelang.parser.BabbleParser;
import org.babblelang.runtime.jvm.Operators;

/**
 * Operator-method, binary/unary operator, range, and {@code for}-loop effect analysis extracted
 * from {@link EffectBodyWalker}.
 */
final class OperatorAndLoopEffectAnalyzer {
    private OperatorAndLoopEffectAnalyzer() {}

    static Reachability.Origin evalFor(EffectBodyWalker w, BabbleParser.ForExpressionContext ctx) {
        EffectChecker ec = w.ec;
        Reachability.Origin iterOrig = w.eval(ctx.iterable);
        Type iterType = w.effectiveType(ctx.iterable);
        TypeChecker.ForIterableInfo info = ec.checker.forIterableInfo(ctx);
        boolean trackConcurrentMut = false;
        boolean curatedFinite = false;
        boolean isArrayLoop = false;
        if (info != null) {
            w.recordTargetRead(iterOrig, iterType);
            boolean[] flags = {isArrayLoop, curatedFinite, trackConcurrentMut};
            applyForIterableEffects(w, iterType, info, iterOrig, ctx.iterable, flags);
            isArrayLoop = flags[0];
            curatedFinite = flags[1];
            trackConcurrentMut = flags[2];
        }
        Type loopVarType = ec.checker.typeOfDeclarationForEffects(ctx);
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
                            Set.of(ctx),
                            new Reachability.PathKey(ctx, List.of()));
            // The loop variable is one of the iterable's elements: it aliases whatever they do
            // (for y in list(b): y aliases b), as an indexed read of the iterable would.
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
                Map<Object, Reachability.Origin> before = new IdentityHashMap<>(w.flow.env);
                w.flow.env.put(ctx, elemOrig);
                bodyOrig = w.eval(ctx.forBlock);
                w.flow.env.remove(ctx);
                Map<Object, Reachability.Origin> backEdge = w.flow.env;
                for (Map<Object, Reachability.Origin> ce : continueEnvs) {
                    ce.remove(ctx);
                    backEdge = w.mergeEnvs(backEdge, ce);
                }
                Map<Object, Reachability.Origin> merged =
                        iter++ < 2 ? w.mergeEnvs(before, backEdge) : w.widenEnvs(before, backEdge);
                if (EffectBodyWalker.envsEqual(merged, before)) {
                    for (Map<Object, Reachability.Origin> be : breakEnvs) {
                        be.remove(ctx);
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
                ec.pass
                        .analysis
                        .effects()
                        .setForEffects(
                                ctx,
                                EffectSet.ofInferred(
                                        fx, false, false, false, loopFinite && bodyTerminating));
            }
            w.flow.loopBreakOrigins.pop();
        }
        return breakAcc[0] != null
                ? EffectEscapeRules.joinBranchValues(w.state, bodyOrig, breakAcc[0])
                : bodyOrig;
    }

    static Reachability.Origin evalBinaryOp(EffectBodyWalker w, BabbleParser.BinaryOpContext bin) {
        Reachability.Origin leftOrig = w.eval(bin.left);
        Reachability.Origin rightOrig = w.eval(bin.right);
        String op = bin.op.getText();
        Type lt = w.effectiveType(bin.left);
        Type rt = w.effectiveType(bin.right);
        Type res = w.ec.checker.rawTypeOf(bin);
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
                            w, bin, opMethod, bin.left, leftOrig, lt, bin.right, rightOrig);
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
            EffectBodyWalker w,
            BabbleParser.BinaryOpContext bin,
            String op,
            Type lt,
            Type rt,
            Type res,
            Reachability.Origin leftOrig,
            Reachability.Origin rightOrig) {
        if (lt == Type.NOTHING || rt == Type.NOTHING) {
            // Never evaluated: an operand never yields a value (nothing is the bottom type).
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
                        && !EffectBodyWalker.isNonZeroIntegerConstant(bin.right)) {
                    w.accum.nothrow = false;
                }
            }
            default -> {
                // -, *, / on numbers are pure deterministic nothrow (1 / 0 == Infinity).
            }
        }
    }

    static Reachability.Origin applyOperatorMethodEffects(
            EffectBodyWalker w,
            ParserRuleContext at,
            String methodName,
            BabbleParser.ExpressionContext recvExpr,
            Reachability.Origin recvOrig,
            Type recvType,
            BabbleParser.ExpressionContext argExpr,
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
        Type resType = ec.checker.rawTypeOf(at);
        TypeChecker.ResolvedOverloadCall roc = ec.checker.resolvedOverloadCalls().get(at);
        if (roc != null && !roc.isSplit() && roc.altType() != null) {
            boolean iface = insts.size() == 1 && insts.get(0).node().isInterface();
            return applyOperatorFnEffects(
                    w,
                    at,
                    methodName,
                    roc.altType(),
                    iface ? null : roc.directTarget(),
                    recvExpr,
                    recvOrig,
                    recvType,
                    argExpr,
                    argOrig,
                    resType);
        }
        Reachability.Origin joined = null;
        for (Type.Instance inst : insts) {
            TypeNode.Member member = ec.checker.findMemberOnNode(inst.node(), methodName);
            if (member == null) {
                continue;
            }
            boolean iface = inst.node().isInterface();
            Type mt = ec.checker.memberTypeForEffects(inst.node(), member);
            if (mt instanceof Type.Function tf) {
                BabbleParser.FunctionLiteralContext lit =
                        iface
                                ? null
                                : (member.function != null
                                        ? member.function
                                        : ec.checker.literalOf(tf));
                Reachability.Origin o =
                        applyOperatorFnEffects(
                                w,
                                at,
                                methodName,
                                tf,
                                lit,
                                recvExpr,
                                recvOrig,
                                recvType,
                                argExpr,
                                argOrig,
                                resType);
                joined = joined == null ? o : joined.join(o);
            } else if (mt instanceof Type.Overloaded ov) {
                for (Type.Function tf : ov.alternatives()) {
                    BabbleParser.FunctionLiteralContext lit =
                            iface ? null : ec.checker.literalOf(tf);
                    Reachability.Origin o =
                            applyOperatorFnEffects(
                                    w,
                                    at,
                                    methodName,
                                    tf,
                                    lit,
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
            EffectBodyWalker w,
            ParserRuleContext at,
            String methodName,
            Type.Function tf,
            BabbleParser.FunctionLiteralContext lit,
            BabbleParser.ExpressionContext recvExpr,
            Reachability.Origin recvOrig,
            Type recvType,
            BabbleParser.ExpressionContext argExpr,
            Reachability.Origin argOrig,
            Type resType) {
        EffectChecker ec = w.ec;
        EffectChecker.CallableSummary sum = lit != null ? ec.summaries.get(lit) : null;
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
                    BabbleParser.FunctionLiteralContext cbLit = ec.checker.literalOf(cbFn);
                    EffectChecker.CallableSummary cbSum =
                            cbLit != null ? ec.summaries.get(cbLit) : null;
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
            if (w.containsFrozen(recvType)) {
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
                if (w.containsFrozen(argType)) {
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
                        && argOrig.uniqueOwner instanceof ParserRuleContext decl) {
                    MatchEffectAnalyzer.checkCaseConsume(w, decl, "consume", argExpr);
                    if (w.config.paramIndex().containsKey(decl)
                            && w.accum.borrowParams[w.config.paramIndex().get(decl)]) {
                        w.reportOnce(
                                "Cannot move borrowed parameter " + argExpr.getText(), argExpr);
                    } else {
                        w.flow.env.put(decl, Reachability.Origin.MOVED);
                    }
                }
            }
            if (mutP) {
                if (w.containsFrozen(w.effectiveType(argExpr))) {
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
                String mutLabel = eff.mutThis() ? recvExpr.getText() : argExpr.getText();
                String otherLabel = eff.mutThis() ? argExpr.getText() : recvExpr.getText();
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

    private static boolean isRestParamExpr(
            BabbleParser.ExpressionContext expr, EffectBodyWalker w) {
        return w.resolveOwnedLocalDecl(expr) instanceof BabbleParser.FnParamContext fp
                && fp.rest != null
                && fp.VAR() == null;
    }

    static void applyForIterableEffects(
            EffectBodyWalker w,
            Type iterType,
            TypeChecker.ForIterableInfo info,
            Reachability.Origin iterOrig,
            BabbleParser.ExpressionContext iterableExpr,
            boolean[] flags) {
        EffectChecker ec = w.ec;
        if (info == null) {
            w.accum.terminating = false;
            w.accum.nothrow = false;
            return;
        }
        switch (info.kind()) {
            case ARRAY, COUNTED_RANGE -> {
                flags[0] = true;
            }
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
                if (w.containsFrozen(iterType)) {
                    w.reportOnce("Cannot mutate frozen value via for loop", iterableExpr);
                }
                w.recordTargetMutation(iterOrig, iterableExpr, "iterator.next", iterableExpr, true);
            }
            case BABBLE_TO_JAVA_ITERABLE -> {
                w.accum.terminating = false;
                w.accum.nothrow = false;
                w.accum.throwsJavaError = true;
                boolean iterReturnsAlias = true;
                if (info.iteratorFn() != null) {
                    applyJavaIteratorMethodEffects(w, info.iteratorFn().result());
                    BabbleParser.FunctionLiteralContext iterLit =
                            ec.checker.literalOf(info.iteratorFn());
                    EffectChecker.CallableSummary iterSum =
                            iterLit != null ? ec.summaries.get(iterLit) : null;
                    EffectSet iterEff =
                            iterSum != null ? iterSum.effects() : info.iteratorFn().effects();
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
                        if (w.containsFrozen(iterType)) {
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
                if (info.iteratorFn() != null) {
                    BabbleParser.FunctionLiteralContext iterLit =
                            ec.checker.literalOf(info.iteratorFn());
                    EffectChecker.CallableSummary iterSum =
                            iterLit != null ? ec.summaries.get(iterLit) : null;
                    EffectSet iterEff =
                            iterSum != null ? iterSum.effects() : info.iteratorFn().effects();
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
                        if (w.containsFrozen(iterType)) {
                            w.reportOnce("Cannot mutate frozen value via for loop", iterableExpr);
                        }
                        w.recordTargetMutation(
                                iterOrig, iterableExpr, "iterator", iterableExpr, false);
                    }
                }
                boolean mutIter = false;
                boolean sharedIter = false;
                if (info.hasNextFn() != null) {
                    BabbleParser.FunctionLiteralContext hnLit =
                            ec.checker.literalOf(info.hasNextFn());
                    EffectChecker.CallableSummary hnSum =
                            hnLit != null ? ec.summaries.get(hnLit) : null;
                    EffectSet hnEff = hnSum != null ? hnSum.effects() : info.hasNextFn().effects();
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
                if (info.nextFn() != null) {
                    BabbleParser.FunctionLiteralContext nxLit = ec.checker.literalOf(info.nextFn());
                    EffectChecker.CallableSummary nxSum =
                            nxLit != null ? ec.summaries.get(nxLit) : null;
                    EffectSet nxEff = nxSum != null ? nxSum.effects() : info.nextFn().effects();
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
                    if (w.containsFrozen(iterType)) {
                        w.reportOnce("Cannot mutate frozen value via for loop", iterableExpr);
                    }
                    w.recordTargetMutation(
                            iterOrig, iterableExpr, "for loop iterator", iterableExpr, false);
                }
            }
            case BABBLE_ITERATOR -> {
                w.accum.terminating = false;
                boolean mutIter = false;
                if (info.hasNextFn() != null) {
                    w.applyEffects(info.hasNextFn().effects());
                    BabbleParser.FunctionLiteralContext hnLit =
                            ec.checker.literalOf(info.hasNextFn());
                    EffectChecker.CallableSummary hnSum =
                            hnLit != null ? ec.summaries.get(hnLit) : null;
                    if ((hnSum != null && hnSum.throwsJavaError())
                            || (hnSum == null && !info.hasNextFn().effects().isNothrow())) {
                        w.accum.throwsJavaError = true;
                    }
                    if (!info.hasNextFn().effects().borrowThis()) {
                        w.markStoredOrigin(iterOrig, "hasNext", iterableExpr);
                    }
                    if (info.hasNextFn().effects().mutThis()) {
                        mutIter = true;
                        w.recordTargetMutation(
                                iterOrig, iterableExpr, "hasNext", iterableExpr, false);
                    }
                }
                if (info.nextFn() != null) {
                    w.applyEffects(info.nextFn().effects());
                    BabbleParser.FunctionLiteralContext nLit = ec.checker.literalOf(info.nextFn());
                    EffectChecker.CallableSummary nSum =
                            nLit != null ? ec.summaries.get(nLit) : null;
                    if ((nSum != null && nSum.throwsJavaError())
                            || (nSum == null && !info.nextFn().effects().isNothrow())) {
                        w.accum.throwsJavaError = true;
                    }
                    if (!info.nextFn().effects().borrowThis()) {
                        w.markStoredOrigin(iterOrig, "next", iterableExpr);
                    }
                    if (info.nextFn().effects().mutThis()) {
                        mutIter = true;
                        w.recordTargetMutation(iterOrig, iterableExpr, "next", iterableExpr, false);
                    }
                }
                if (mutIter && w.containsFrozen(iterType)) {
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
                    TypeChecker.ForIterableInfo sub =
                            ec.checker.resolveForIterableInfoForEffects(effMember);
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

    private static void applyJavaIteratorMethodEffects(EffectBodyWalker w, Type iterType) {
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

    static Reachability.Origin evalRange(
            EffectBodyWalker w, BabbleParser.RangeExpressionContext range) {
        Reachability.Origin leftOrig = w.eval(range.left);
        Reachability.Origin rightOrig = w.eval(range.right);
        Type res = w.ec.checker.rawTypeOf(range);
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
        Type leftType = w.effectiveType(range.left);
        if (!w.ec.javaResolver.isDeeplyImmutable(leftType)) {
            if (!w.isUnattachedUniqueOrImmutable(leftOrig, leftType)) {
                staysUnique = false;
                rangeOrig = rangeOrig.absorbElement(leftOrig);
                if (leftOrig.unique && leftOrig.uniqueOwner != null) {
                    w.demoteUniqueOwner(leftOrig.uniqueOwner, Reachability.Origin.IMMUTABLE);
                }
            }
            w.markStoredOrigin(leftOrig, "range", range.left);
        }
        Type rightType = w.effectiveType(range.right);
        if (!w.ec.javaResolver.isDeeplyImmutable(rightType)) {
            if (!w.isUnattachedUniqueOrImmutable(rightOrig, rightType)) {
                staysUnique = false;
                rangeOrig = rangeOrig.absorbElement(rightOrig);
                if (rightOrig.unique && rightOrig.uniqueOwner != null) {
                    w.demoteUniqueOwner(rightOrig.uniqueOwner, Reachability.Origin.IMMUTABLE);
                }
            }
            w.markStoredOrigin(rightOrig, "range", range.right);
        }
        return staysUnique ? Reachability.Origin.ofUnique(range, null, false) : rangeOrig;
    }
}
