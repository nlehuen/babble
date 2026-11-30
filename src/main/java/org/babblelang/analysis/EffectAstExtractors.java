package org.babblelang.analysis;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.effects.Effect;
import org.babblelang.ir.egraph.EGraph;
import org.babblelang.ir.egraph.ENode;
import org.babblelang.parser.BabbleParser;
import org.babblelang.parser.StringLiterals;
import org.babblelang.runtime.ClassShape;
import org.babblelang.runtime.Operators;

/**
 * Thin ANTLR AST extraction adapters feeding the ANTLR-free {@link AlgebraicVerifier} (and {@code
 * SizeChangeTermination}) cores ({@code BIP027-I6}).
 */
final class EffectAstExtractors {
    private static final int MAX_TERM_NODES = 64;

    private final EffectChecker ec;

    EffectAstExtractors(EffectChecker ec) {
        this.ec = ec;
    }

    // ---------------------------------------------------------------- algebraic signature &
    // inference entry points

    void validateAlgebraicSignature(
            Set<Effect> effects,
            List<Type.Parameter> params,
            Type result,
            boolean mutThis,
            boolean axiomatic,
            ParserRuleContext at) {
        List<String> errors =
                AlgebraicVerifier.validateAlgebraicSignature(
                        effects, params, result, mutThis, axiomatic, this::sameDomainType);
        for (String err : errors) {
            ec.checker.effectDiagnostic(err, at);
        }
    }

    void inferAlgebraicProperties(
            BabbleParser.FunctionLiteralContext fn,
            EnumSet<Effect> effs,
            boolean[] mutParams,
            boolean mutThis) {
        Type fnRaw = ec.checker.rawTypeOf(fn);
        if (!(fnRaw instanceof Type.Function tf)) {
            return;
        }
        List<BabbleParser.FnParamContext> paramDecls = fn.fnParameters().fnParam();
        List<Type.Parameter> params = tf.parameters();
        Type result = tf.result();
        boolean anyMut = mutThis || EffectChecker.anyTrue(mutParams);
        boolean nothrow = effs.contains(Effect.NOTHROW);
        if (!anyMut && effs.contains(Effect.PURE) && effs.contains(Effect.DETERMINISTIC)) {
            AlgebraicVerifier.Term body =
                    extractPureBlock(fn.functionBlock, paramDecls, null, -1, null);
            AlgebraicVerifier.verifyPureProperties(
                    body, params, result, this::sameDomainType, nothrow, effs);
        } else if (anyMut && effs.contains(Effect.HERMETIC)) {
            AlgebraicVerifier.MutBody mutBody =
                    extractMutBody(fn.functionBlock, paramDecls, params, mutParams, mutThis);
            AlgebraicVerifier.verifyMutProperties(mutBody, nothrow, effs);
        }
    }

    private boolean sameDomainType(Type a, Type b) {
        if (a == Type.ERROR || b == Type.ERROR) {
            return true;
        }
        return a.equals(b) || (ec.checker.assignable(a, b) && ec.checker.assignable(b, a));
    }

    // ---------------------------------------------------------------- pure expression term
    // extraction

    private record StateField(
            ParserRuleContext targetParam, String fieldName, int stateParamIndex, Type fieldType) {
        boolean matchesReceiver(BabbleParser.ExpressionContext recv, EffectAstExtractors self) {
            BabbleParser.ExpressionContext u = EffectBodyWalker.unwrapParens(recv);
            if (targetParam == null) {
                return u instanceof BabbleParser.ThisExpressionContext;
            }
            return self.resolveParam(u) == targetParam;
        }
    }

    private AlgebraicVerifier.Term extractPureBlock(
            BabbleParser.BlockContext block,
            List<BabbleParser.FnParamContext> paramDecls,
            StateField stateField,
            int budgetOverride,
            Map<ParserRuleContext, AlgebraicVerifier.Term> seedLocals) {
        if (block == null || block.expression().isEmpty()) {
            return null;
        }
        Map<ParserRuleContext, Integer> paramIndex = new IdentityHashMap<>();
        for (int i = 0; i < paramDecls.size(); i++) {
            paramIndex.put(paramDecls.get(i), i);
        }
        Map<ParserRuleContext, AlgebraicVerifier.Term> locals =
                seedLocals != null ? new IdentityHashMap<>(seedLocals) : new IdentityHashMap<>();
        int[] budget = {budgetOverride > 0 ? budgetOverride : MAX_TERM_NODES};
        return extractStatements(
                block.expression(), 0, paramIndex, locals, stateField, budget, true);
    }

    private AlgebraicVerifier.Term extractStatements(
            List<BabbleParser.ExpressionContext> stmts,
            int startIdx,
            Map<ParserRuleContext, Integer> paramIndex,
            Map<ParserRuleContext, AlgebraicVerifier.Term> locals,
            StateField stateField,
            int[] budget,
            boolean allowReturn) {
        if (startIdx >= stmts.size()) {
            return null;
        }
        for (int i = startIdx; i < stmts.size(); i++) {
            BabbleParser.ExpressionContext stmt = EffectBodyWalker.unwrapParens(stmts.get(i));
            boolean isLast = (i == stmts.size() - 1);
            if (stmt instanceof BabbleParser.ReturnExpressionContext ret) {
                if (!allowReturn) {
                    return null;
                }
                if (ret.expression() == null) {
                    return new AlgebraicVerifier.Const(null, Type.NULL, PrimitiveKind.NONE);
                }
                return extractExpr(ret.expression(), paramIndex, locals, stateField, budget);
            }
            if (stmt instanceof BabbleParser.DefExpressionContext def) {
                if (isLast || def.value == null) {
                    return null;
                }
                AlgebraicVerifier.Term val =
                        extractExpr(def.value, paramIndex, locals, stateField, budget);
                if (val == null) {
                    return null;
                }
                locals.put(def, val);
                continue;
            }
            if (stmt instanceof BabbleParser.AssignExpressionContext assign
                    && ScopeAnalysis.assignReceiver(assign) == null) {
                String name = ScopeAnalysis.assignName(assign);
                Object resolved =
                        ec.checker.resolveNameForEffects(
                                name, ec.checker.occurrenceScopeOf(assign));
                if (!(resolved instanceof ParserRuleContext decl)
                        || (!locals.containsKey(decl) && !paramIndex.containsKey(decl))) {
                    return null;
                }
                AlgebraicVerifier.Term rhs =
                        extractExpr(assign.value, paramIndex, locals, stateField, budget);
                if (rhs == null) {
                    return null;
                }
                String compoundOp = Operators.compound(assign.op.getText());
                AlgebraicVerifier.Term nextVal = rhs;
                if (compoundOp != null) {
                    AlgebraicVerifier.Term cur =
                            locals.containsKey(decl)
                                    ? locals.get(decl)
                                    : paramTerm(
                                            paramIndex.get(decl),
                                            ec.checker.typeOfDeclarationForEffects(decl));
                    Type resType = ec.checker.rawTypeOf(assign);
                    nextVal = buildBinaryTerm(compoundOp, cur, rhs, resType, budget);
                    if (nextVal == null) {
                        return null;
                    }
                }
                locals.put(decl, nextVal);
                if (isLast) {
                    return nextVal;
                }
                continue;
            }
            if (!isLast && allowReturn && stmt instanceof BabbleParser.IfExpressionContext ie) {
                AlgebraicVerifier.Term early =
                        tryExtractEarlyReturnIf(
                                ie.ifExpr(), stmts, i + 1, paramIndex, locals, stateField, budget);
                if (early != null) {
                    return early;
                }
                return null;
            }
            if (isLast) {
                return extractExpr(stmt, paramIndex, locals, stateField, budget);
            }
            return null;
        }
        return null;
    }

    private AlgebraicVerifier.Term tryExtractEarlyReturnIf(
            BabbleParser.IfExprContext ifCtx,
            List<BabbleParser.ExpressionContext> outerStmts,
            int nextIdx,
            Map<ParserRuleContext, Integer> paramIndex,
            Map<ParserRuleContext, AlgebraicVerifier.Term> locals,
            StateField stateField,
            int[] budget) {
        if (ifCtx.elseBlock != null || ifCtx.elseIf != null) {
            return null;
        }
        if (ifCtx.thenBlock == null || ifCtx.thenBlock.expression().isEmpty()) {
            return null;
        }
        List<BabbleParser.ExpressionContext> thenStmts = ifCtx.thenBlock.expression();
        BabbleParser.ExpressionContext lastThen =
                EffectBodyWalker.unwrapParens(thenStmts.get(thenStmts.size() - 1));
        if (!(lastThen instanceof BabbleParser.ReturnExpressionContext)) {
            return null;
        }
        AlgebraicVerifier.Term cond =
                extractExpr(ifCtx.test, paramIndex, locals, stateField, budget);
        if (cond == null) {
            return null;
        }
        Map<ParserRuleContext, AlgebraicVerifier.Term> thenLocals = new IdentityHashMap<>(locals);
        AlgebraicVerifier.Term thenTerm =
                extractStatements(thenStmts, 0, paramIndex, thenLocals, stateField, budget, true);
        if (thenTerm == null) {
            return null;
        }
        Map<ParserRuleContext, AlgebraicVerifier.Term> elseLocals = new IdentityHashMap<>(locals);
        AlgebraicVerifier.Term elseTerm =
                extractStatements(
                        outerStmts, nextIdx, paramIndex, elseLocals, stateField, budget, true);
        if (elseTerm == null) {
            return null;
        }
        if (!consumeNode(budget)) {
            return null;
        }
        Type resType = thenTerm.type();
        return new AlgebraicVerifier.Ite(
                cond, thenTerm, elseTerm, resType, AlgebraicVerifier.primitiveKindOf(resType));
    }

    private AlgebraicVerifier.Term extractExpr(
            BabbleParser.ExpressionContext raw,
            Map<ParserRuleContext, Integer> paramIndex,
            Map<ParserRuleContext, AlgebraicVerifier.Term> locals,
            StateField stateField,
            int[] budget) {
        if (raw == null || !consumeNode(budget)) {
            return null;
        }
        BabbleParser.ExpressionContext expr = EffectBodyWalker.unwrapParens(raw);
        Type type = ec.checker.rawTypeOf(expr);
        PrimitiveKind kind = AlgebraicVerifier.primitiveKindOf(type);

        if (expr instanceof BabbleParser.BlockExpressionContext be) {
            Map<ParserRuleContext, AlgebraicVerifier.Term> nested = new IdentityHashMap<>(locals);
            AlgebraicVerifier.Term term =
                    extractStatements(
                            be.block().expression(),
                            0,
                            paramIndex,
                            nested,
                            stateField,
                            budget,
                            false);
            return (term == null
                            || AlgebraicVerifier.mutatesOuterLocals(locals, nested, paramIndex))
                    ? null
                    : term;
        }
        if (expr instanceof BabbleParser.NullContext) {
            return new AlgebraicVerifier.Const(null, Type.NULL, PrimitiveKind.NONE);
        }
        if (expr instanceof BabbleParser.BooleanContext bc) {
            return new AlgebraicVerifier.Const(
                    "true".equals(bc.getText()), Type.BOOL, PrimitiveKind.BOOL);
        }
        if (expr instanceof BabbleParser.IntegerContext ic) {
            try {
                int v = Integer.parseInt(ic.getText());
                if (kind == PrimitiveKind.LONG) {
                    return new AlgebraicVerifier.Const((long) v, Type.LONG, PrimitiveKind.LONG);
                }
                if (kind == PrimitiveKind.DOUBLE) {
                    return new AlgebraicVerifier.Const(
                            (double) v, Type.DOUBLE, PrimitiveKind.DOUBLE);
                }
                if (kind == PrimitiveKind.FLOAT) {
                    return new AlgebraicVerifier.Const((float) v, Type.FLOAT, PrimitiveKind.FLOAT);
                }
                return new AlgebraicVerifier.Const(
                        v, type, kind == PrimitiveKind.NONE ? PrimitiveKind.INT : kind);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        if (expr instanceof BabbleParser.LongLiteralContext lc) {
            try {
                String txt = lc.getText();
                long v = Long.parseLong(txt.substring(0, txt.length() - 1));
                return new AlgebraicVerifier.Const(v, Type.LONG, PrimitiveKind.LONG);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        if (expr instanceof BabbleParser.FloatLiteralContext fc) {
            try {
                String txt = fc.getText();
                float v = Float.parseFloat(txt.substring(0, txt.length() - 1));
                return new AlgebraicVerifier.Const(v, Type.FLOAT, PrimitiveKind.FLOAT);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        if (expr instanceof BabbleParser.DoubleContext dc) {
            try {
                double v = Double.parseDouble(dc.getText());
                return new AlgebraicVerifier.Const(v, Type.DOUBLE, PrimitiveKind.DOUBLE);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        if (expr instanceof BabbleParser.CharLiteralContext cc) {
            try {
                return new AlgebraicVerifier.Const(
                        StringLiterals.decodeChar(cc.getText()), Type.CHAR, PrimitiveKind.CHAR);
            } catch (IllegalArgumentException ignored) {
                return null;
            }
        }
        if (expr instanceof BabbleParser.StringContext sc) {
            try {
                return new AlgebraicVerifier.Const(
                        StringLiterals.decode(sc), Type.STRING, PrimitiveKind.NONE);
            } catch (IllegalArgumentException ignored) {
                return null;
            }
        }
        if (expr instanceof BabbleParser.SelectorContext sel) {
            if (sel.expression() == null) {
                Object resolved =
                        ec.checker.resolveNameForEffects(
                                sel.ID().getText(), ec.checker.occurrenceScopeOf(sel));
                if (resolved instanceof ParserRuleContext decl) {
                    if (locals.containsKey(decl)) {
                        return locals.get(decl);
                    }
                    Integer idx = paramIndex.get(decl);
                    if (idx != null) {
                        return paramTerm(idx, type);
                    }
                    if (!ec.checker.isReassigned(decl)
                            && ec.javaResolver.isImmutableConstantValue(type)) {
                        return new AlgebraicVerifier.Opaque(
                                "ext@" + System.identityHashCode(decl), type, kind);
                    }
                }
                return null;
            }
            if (stateField != null
                    && stateField.fieldName().equals(ScopeAnalysis.selectorName(sel))
                    && stateField.matchesReceiver(sel.expression(), this)) {
                return paramTerm(stateField.stateParamIndex(), stateField.fieldType());
            }
            return null;
        }
        if (expr instanceof BabbleParser.NegateContext neg) {
            AlgebraicVerifier.Term sub =
                    extractExpr(neg.operand, paramIndex, locals, stateField, budget);
            if (sub == null) {
                return null;
            }
            return new AlgebraicVerifier.Unary(
                    ENode.Op.NEG, widenIfNeeded(sub, type, kind, budget), type, kind);
        }
        if (expr instanceof BabbleParser.BooleanNotContext notCtx) {
            AlgebraicVerifier.Term sub =
                    extractExpr(notCtx.expression(), paramIndex, locals, stateField, budget);
            return sub != null
                    ? new AlgebraicVerifier.Unary(ENode.Op.NOT, sub, Type.BOOL, PrimitiveKind.BOOL)
                    : null;
        }
        if (expr instanceof BabbleParser.BooleanOpContext boolOp) {
            AlgebraicVerifier.Term l =
                    extractExpr(boolOp.left, paramIndex, locals, stateField, budget);
            AlgebraicVerifier.Term r =
                    extractExpr(boolOp.right, paramIndex, locals, stateField, budget);
            if (l == null || r == null) {
                return null;
            }
            ENode.Op op = "and".equals(boolOp.op.getText()) ? ENode.Op.AND : ENode.Op.OR;
            return new AlgebraicVerifier.Binary(op, l, r, Type.BOOL, PrimitiveKind.BOOL);
        }
        if (expr instanceof BabbleParser.BinaryOpContext bin) {
            AlgebraicVerifier.Term l =
                    extractExpr(bin.left, paramIndex, locals, stateField, budget);
            AlgebraicVerifier.Term r =
                    extractExpr(bin.right, paramIndex, locals, stateField, budget);
            if (l == null || r == null) {
                return null;
            }
            return buildBinaryTerm(bin.op.getText(), l, r, type, budget);
        }
        if (expr instanceof BabbleParser.AsExpressionContext asExpr) {
            AlgebraicVerifier.Term sub =
                    extractExpr(asExpr.left, paramIndex, locals, stateField, budget);
            if (sub == null) {
                return null;
            }
            return new AlgebraicVerifier.Cast(sub, sub.type(), type, kind);
        }
        if (expr instanceof BabbleParser.IfExpressionContext ifWrap) {
            return extractIf(ifWrap.ifExpr(), paramIndex, locals, stateField, budget);
        }
        if (expr instanceof BabbleParser.CallContext call) {
            return extractCall(call, paramIndex, locals, stateField, budget);
        }
        return null;
    }

    private AlgebraicVerifier.Term extractIf(
            BabbleParser.IfExprContext ifCtx,
            Map<ParserRuleContext, Integer> paramIndex,
            Map<ParserRuleContext, AlgebraicVerifier.Term> locals,
            StateField stateField,
            int[] budget) {
        AlgebraicVerifier.Term cond =
                extractExpr(ifCtx.test, paramIndex, locals, stateField, budget);
        if (cond == null || ifCtx.thenBlock == null) {
            return null;
        }
        Map<ParserRuleContext, AlgebraicVerifier.Term> thenLocals = new IdentityHashMap<>(locals);
        AlgebraicVerifier.Term thenTerm =
                extractStatements(
                        ifCtx.thenBlock.expression(),
                        0,
                        paramIndex,
                        thenLocals,
                        stateField,
                        budget,
                        false);
        if (thenTerm == null
                || AlgebraicVerifier.mutatesOuterLocals(locals, thenLocals, paramIndex)) {
            return null;
        }
        AlgebraicVerifier.Term elseTerm;
        if (ifCtx.elseIf != null) {
            elseTerm = extractIf(ifCtx.elseIf, paramIndex, locals, stateField, budget);
        } else if (ifCtx.elseBlock != null) {
            Map<ParserRuleContext, AlgebraicVerifier.Term> elseLocals =
                    new IdentityHashMap<>(locals);
            elseTerm =
                    extractStatements(
                            ifCtx.elseBlock.expression(),
                            0,
                            paramIndex,
                            elseLocals,
                            stateField,
                            budget,
                            false);
            if (AlgebraicVerifier.mutatesOuterLocals(locals, elseLocals, paramIndex)) {
                return null;
            }
        } else {
            elseTerm = new AlgebraicVerifier.Const(null, Type.NULL, PrimitiveKind.NONE);
        }
        if (elseTerm == null) {
            return null;
        }
        Type resType = ec.checker.rawTypeOf(ifCtx);
        if (resType == null || resType == Type.ERROR) {
            resType = thenTerm.type();
        }
        PrimitiveKind kind = AlgebraicVerifier.primitiveKindOf(resType);
        return new AlgebraicVerifier.Ite(
                cond,
                widenIfNeeded(thenTerm, resType, kind, budget),
                widenIfNeeded(elseTerm, resType, kind, budget),
                resType,
                kind);
    }

    private AlgebraicVerifier.Term extractCall(
            BabbleParser.CallContext call,
            Map<ParserRuleContext, Integer> paramIndex,
            Map<ParserRuleContext, AlgebraicVerifier.Term> locals,
            StateField stateField,
            int[] budget) {
        List<BabbleParser.CallParameterContext> argParams = call.callParameters().callParameter();
        for (BabbleParser.CallParameterContext ap : argParams) {
            if (ScopeAnalysis.callParamName(ap) != null || ap.spread != null) {
                return null;
            }
        }
        Type resType = ec.checker.rawTypeOf(call);
        PrimitiveKind resKind = AlgebraicVerifier.primitiveKindOf(resType);

        // Core scalar conversions `double(x)`, `int(x)`, etc.
        if (call.expression() instanceof BabbleParser.CoreScalarRefContext
                && argParams.size() == 1) {
            AlgebraicVerifier.Term arg =
                    extractExpr(
                            argParams.get(0).expression(), paramIndex, locals, stateField, budget);
            return arg != null
                    ? new AlgebraicVerifier.Cast(arg, arg.type(), resType, resKind)
                    : null;
        }

        // Babble class / record constructor
        Type calleeType = ec.checker.rawTypeOf(call.expression());
        if (calleeType instanceof Type.ClassValue cv && !cv.node().isInterface()) {
            List<AlgebraicVerifier.Term> args =
                    extractArgTerms(argParams, paramIndex, locals, stateField, budget);
            if (args == null) {
                return null;
            }
            int ctorIdx = ec.checker.resolvedConstructorIndexForEffects(call);
            EffectChecker.CallableSummary cs = ec.constructorSummary(cv.node(), ctorIdx);
            boolean isVal = cv.node().kind == ClassShape.Kind.VALUE_CLASS;
            boolean inj =
                    isVal
                            && ctorIdx == 0
                            && cs != null
                            && cs.effects().isPure()
                            && cs.effects().isDeterministic()
                            && !cv.node().parameters.isEmpty();
            return new AlgebraicVerifier.Ctor(
                    "babble:ctor@" + System.identityHashCode(cv.node()) + "#" + ctorIdx,
                    args,
                    inj,
                    resType);
        }

        EffectSet fx = calleeIntrinsicOrResolvedEffects(call);
        if (fx == null || !fx.isPure() || !fx.isDeterministic()) {
            return null;
        }
        String symbol = callSymbol(call, calleeType);
        if (symbol == null) {
            return null;
        }
        List<AlgebraicVerifier.Term> allArgs = new ArrayList<>(argParams.size() + 1);
        boolean hasReceiver = false;
        BabbleParser.ExpressionContext unwrappedCallee =
                call.expression() instanceof BabbleParser.TypeApplyContext ta
                        ? ta.expression()
                        : call.expression();
        if (unwrappedCallee instanceof BabbleParser.SelectorContext sel
                && sel.expression() != null) {
            Type recvType = ec.checker.rawTypeOf(sel.expression());
            if (!(recvType instanceof Type.JavaClassValue
                    || recvType instanceof Type.ClassValue
                    || recvType instanceof Type.Module
                    || recvType instanceof Type.JavaPackage)) {
                AlgebraicVerifier.Term recvTerm =
                        extractExpr(sel.expression(), paramIndex, locals, stateField, budget);
                if (recvTerm == null) {
                    return null;
                }
                allArgs.add(recvTerm);
                hasReceiver = true;
            }
        }
        List<AlgebraicVerifier.Term> explicitArgs =
                extractArgTerms(argParams, paramIndex, locals, stateField, budget);
        if (explicitArgs == null) {
            return null;
        }
        allArgs.addAll(explicitArgs);
        EGraph.CallProps props =
                new EGraph.CallProps(
                        fx.has(Effect.IDEMPOTENT),
                        fx.has(Effect.ASSOCIATIVE),
                        fx.has(Effect.COMMUTATIVE),
                        false,
                        fx.has(Effect.MONOTONE),
                        fx.has(Effect.INJECTIVE));
        return new AlgebraicVerifier.Call(
                symbol, List.copyOf(allArgs), fx, props, resType, resKind, hasReceiver);
    }

    private List<AlgebraicVerifier.Term> extractArgTerms(
            List<BabbleParser.CallParameterContext> argParams,
            Map<ParserRuleContext, Integer> paramIndex,
            Map<ParserRuleContext, AlgebraicVerifier.Term> locals,
            StateField stateField,
            int[] budget) {
        List<AlgebraicVerifier.Term> out = new ArrayList<>(argParams.size());
        for (BabbleParser.CallParameterContext ap : argParams) {
            AlgebraicVerifier.Term t =
                    extractExpr(ap.expression(), paramIndex, locals, stateField, budget);
            if (t == null) {
                return null;
            }
            out.add(t);
        }
        return out;
    }

    private AlgebraicVerifier.Term buildBinaryTerm(
            String op,
            AlgebraicVerifier.Term l,
            AlgebraicVerifier.Term r,
            Type resType,
            int[] budget) {
        PrimitiveKind resKind = AlgebraicVerifier.primitiveKindOf(resType);
        return switch (op) {
            case "+" -> {
                if (resType == Type.STRING) {
                    yield new AlgebraicVerifier.Binary(
                            ENode.Op.STR_ADD, l, r, Type.STRING, PrimitiveKind.NONE);
                }
                if (!Type.isNumericScalar(resType)) {
                    yield null;
                }
                yield new AlgebraicVerifier.Binary(
                        ENode.Op.ADD,
                        widenIfNeeded(l, resType, resKind, budget),
                        widenIfNeeded(r, resType, resKind, budget),
                        resType,
                        resKind);
            }
            case "-" ->
                    Type.isNumericScalar(resType)
                            ? new AlgebraicVerifier.Binary(
                                    ENode.Op.SUB,
                                    widenIfNeeded(l, resType, resKind, budget),
                                    widenIfNeeded(r, resType, resKind, budget),
                                    resType,
                                    resKind)
                            : null;
            case "*" ->
                    Type.isNumericScalar(resType)
                            ? new AlgebraicVerifier.Binary(
                                    ENode.Op.MUL,
                                    widenIfNeeded(l, resType, resKind, budget),
                                    widenIfNeeded(r, resType, resKind, budget),
                                    resType,
                                    resKind)
                            : null;
            case "/" ->
                    Type.isNumericScalar(resType)
                            ? new AlgebraicVerifier.Binary(
                                    ENode.Op.DIV,
                                    widenIfNeeded(l, resType, resKind, budget),
                                    widenIfNeeded(r, resType, resKind, budget),
                                    resType,
                                    resKind)
                            : null;
            case "//" ->
                    Type.isIntegralScalar(resType)
                            ? new AlgebraicVerifier.Binary(
                                    ENode.Op.FLOOR_DIV,
                                    widenIfNeeded(l, resType, resKind, budget),
                                    widenIfNeeded(r, resType, resKind, budget),
                                    resType,
                                    resKind)
                            : null;
            case "mod" ->
                    Type.isIntegralScalar(resType)
                            ? new AlgebraicVerifier.Binary(
                                    ENode.Op.MOD,
                                    widenIfNeeded(l, resType, resKind, budget),
                                    widenIfNeeded(r, resType, resKind, budget),
                                    resType,
                                    resKind)
                            : null;
            case "==" ->
                    new AlgebraicVerifier.Binary(ENode.Op.EQ, l, r, Type.BOOL, PrimitiveKind.BOOL);
            case "!=", "<>" ->
                    new AlgebraicVerifier.Binary(ENode.Op.NEQ, l, r, Type.BOOL, PrimitiveKind.BOOL);
            case "<" ->
                    new AlgebraicVerifier.Binary(ENode.Op.LT, l, r, Type.BOOL, PrimitiveKind.BOOL);
            case "<=" ->
                    new AlgebraicVerifier.Binary(ENode.Op.LTE, l, r, Type.BOOL, PrimitiveKind.BOOL);
            case ">" ->
                    new AlgebraicVerifier.Binary(ENode.Op.GT, l, r, Type.BOOL, PrimitiveKind.BOOL);
            case ">=" ->
                    new AlgebraicVerifier.Binary(ENode.Op.GTE, l, r, Type.BOOL, PrimitiveKind.BOOL);
            default -> null;
        };
    }

    private static AlgebraicVerifier.Term widenIfNeeded(
            AlgebraicVerifier.Term term, Type targetType, PrimitiveKind targetKind, int[] budget) {
        if (term.type().equals(targetType)
                || targetKind == PrimitiveKind.NONE
                || !Type.isNumericScalar(term.type())) {
            return term;
        }
        if (term instanceof AlgebraicVerifier.Const c && c.value() instanceof Number n) {
            Object converted =
                    switch (targetKind) {
                        case LONG -> n.longValue();
                        case FLOAT -> n.floatValue();
                        case DOUBLE -> n.doubleValue();
                        case INT -> n.intValue();
                        default -> null;
                    };
            if (converted != null) {
                return new AlgebraicVerifier.Const(converted, targetType, targetKind);
            }
        }
        if (!consumeNode(budget)) {
            return term;
        }
        return new AlgebraicVerifier.Cast(term, term.type(), targetType, targetKind);
    }

    private static AlgebraicVerifier.Term paramTerm(int idx, Type type) {
        return new AlgebraicVerifier.Param(idx, type, AlgebraicVerifier.primitiveKindOf(type));
    }

    private static boolean consumeNode(int[] budget) {
        return --budget[0] >= 0;
    }

    // ---------------------------------------------------------------- mutating body extraction

    private AlgebraicVerifier.MutBody extractMutBody(
            BabbleParser.BlockContext block,
            List<BabbleParser.FnParamContext> paramDecls,
            List<Type.Parameter> params,
            boolean[] mutParams,
            boolean mutThis) {
        if (block == null || block.expression().isEmpty()) {
            return null;
        }
        Map<ParserRuleContext, Integer> paramIndex = new IdentityHashMap<>();
        List<PrimitiveKind> paramKinds = new ArrayList<>(params.size());
        for (int i = 0; i < paramDecls.size(); i++) {
            paramIndex.put(paramDecls.get(i), i);
            paramKinds.add(
                    i < params.size()
                            ? AlgebraicVerifier.primitiveKindOf(params.get(i).type())
                            : PrimitiveKind.NONE);
        }
        Map<ParserRuleContext, AlgebraicVerifier.Term> locals = new IdentityHashMap<>();
        int[] budget = {MAX_TERM_NODES};

        // Allow leading pure local `def`s followed by one mutating call or one target-field
        // assignment.
        List<BabbleParser.ExpressionContext> stmts = block.expression();
        int n = stmts.size();
        for (int i = 0; i < n - 1; i++) {
            BabbleParser.ExpressionContext s = EffectBodyWalker.unwrapParens(stmts.get(i));
            if (s instanceof BabbleParser.DefExpressionContext def && def.value != null) {
                AlgebraicVerifier.Term val =
                        extractExpr(def.value, paramIndex, locals, null, budget);
                if (val == null) {
                    return null;
                }
                locals.put(def, val);
                continue;
            }
            return null;
        }

        BabbleParser.ExpressionContext last = EffectBodyWalker.unwrapParens(stmts.get(n - 1));
        if (last instanceof BabbleParser.ReturnExpressionContext ret && ret.expression() != null) {
            last = EffectBodyWalker.unwrapParens(ret.expression());
        }
        // 1. Forwarding to an `idempotent` / `commutative` mut method: only valid when the
        // call mutates `this` (or the sole mut parameter) and every other argument is a pure,
        // state-independent expression over the value parameters (never reading the mutated
        // target's fields or aliasing it).
        if (last instanceof BabbleParser.CallContext call) {
            return extractForwardMutCall(
                    call, paramDecls, mutParams, mutThis, paramIndex, locals, budget);
        }
        // 2. Single-field state transition `this.field <op>= rhs` or `mutParam.field <op>= rhs`
        if (last instanceof BabbleParser.AssignExpressionContext assign
                && ScopeAnalysis.assignReceiver(assign) != null) {
            BabbleParser.ExpressionContext recv =
                    EffectBodyWalker.unwrapParens(ScopeAnalysis.assignReceiver(assign));
            int targetIdx = -1;
            ParserRuleContext targetParam = null;
            if (mutThis && recv instanceof BabbleParser.ThisExpressionContext) {
                targetIdx = -1;
            } else if (resolveParam(recv) instanceof BabbleParser.FnParamContext p) {
                int idx = paramDecls.indexOf(p);
                if (idx < 0 || idx >= mutParams.length || !mutParams[idx]) {
                    return null;
                }
                targetIdx = idx;
                targetParam = p;
            } else {
                return null;
            }
            String fieldName = ScopeAnalysis.assignName(assign);
            Type fieldType = ec.checker.rawTypeOf(assign);
            PrimitiveKind fieldKind = AlgebraicVerifier.primitiveKindOf(fieldType);
            int stateIdx = paramDecls.size();
            StateField sf = new StateField(targetParam, fieldName, stateIdx, fieldType);

            AlgebraicVerifier.Term rhs = extractExpr(assign.value, paramIndex, locals, sf, budget);
            if (rhs == null) {
                return null;
            }
            String op = assign.op.getText();
            AlgebraicVerifier.Term nextState;
            if ("=".equals(op)) {
                nextState = rhs;
            } else {
                String binOp = Operators.compound(op);
                if (binOp == null) {
                    return null;
                }
                AlgebraicVerifier.Term curState = paramTerm(stateIdx, fieldType);
                nextState = buildBinaryTerm(binOp, curState, rhs, fieldType, budget);
                if (nextState == null) {
                    return null;
                }
            }
            return new AlgebraicVerifier.FieldTransition(
                    stateIdx,
                    targetIdx,
                    paramDecls.size(),
                    List.copyOf(paramKinds),
                    fieldKind,
                    nextState);
        }
        return null;
    }

    private AlgebraicVerifier.MutBody extractForwardMutCall(
            BabbleParser.CallContext call,
            List<BabbleParser.FnParamContext> paramDecls,
            boolean[] mutParams,
            boolean mutThis,
            Map<ParserRuleContext, Integer> paramIndex,
            Map<ParserRuleContext, AlgebraicVerifier.Term> locals,
            int[] budget) {
        EffectSet calleeFx = calleeIntrinsicOrResolvedEffects(call);
        if (calleeFx == null
                || (!calleeFx.has(Effect.IDEMPOTENT) && !calleeFx.has(Effect.COMMUTATIVE))) {
            return null;
        }
        List<BabbleParser.CallParameterContext> callArgs = call.callParameters().callParameter();
        for (BabbleParser.CallParameterContext ap : callArgs) {
            if (ap.spread != null || ScopeAnalysis.callParamName(ap) != null) {
                return null;
            }
        }
        int mutParamIdx = -1;
        for (int i = 0; i < mutParams.length; i++) {
            if (mutParams[i]) {
                if (mutParamIdx >= 0 || mutThis) {
                    return null;
                }
                mutParamIdx = i;
            }
        }
        BabbleParser.ExpressionContext calleeExpr =
                EffectBodyWalker.unwrapParens(call.expression());
        if (calleeExpr instanceof BabbleParser.TypeApplyContext ta) {
            calleeExpr = EffectBodyWalker.unwrapParens(ta.expression());
        }
        int targetArgIdx = -1;
        if (calleeExpr instanceof BabbleParser.SelectorContext sel && sel.expression() != null) {
            BabbleParser.ExpressionContext recv = EffectBodyWalker.unwrapParens(sel.expression());
            if (mutThis) {
                if (!(recv instanceof BabbleParser.ThisExpressionContext)) {
                    return null;
                }
            } else if (mutParamIdx >= 0) {
                if (resolveParam(recv) != paramDecls.get(mutParamIdx)) {
                    return null;
                }
            } else {
                return null;
            }
        } else {
            // Standalone function call `f(mutTarget, valueArgs...)`: find the single mut target
            // argument matching `mutParamIdx`.
            if (mutThis || mutParamIdx < 0) {
                return null;
            }
            for (int i = 0; i < callArgs.size(); i++) {
                BabbleParser.ExpressionContext ae =
                        EffectBodyWalker.unwrapParens(callArgs.get(i).expression());
                if (resolveParam(ae) == paramDecls.get(mutParamIdx)) {
                    if (targetArgIdx >= 0) {
                        return null;
                    }
                    targetArgIdx = i;
                }
            }
            if (targetArgIdx < 0) {
                return null;
            }
        }
        for (int i = 0; i < callArgs.size(); i++) {
            if (i == targetArgIdx) {
                continue;
            }
            AlgebraicVerifier.Term argTerm =
                    extractExpr(callArgs.get(i).expression(), paramIndex, locals, null, budget);
            if (argTerm == null || termMentionsParam(argTerm, mutParamIdx)) {
                return null;
            }
        }
        return new AlgebraicVerifier.ForwardMutCall(calleeFx);
    }

    private static boolean termMentionsParam(AlgebraicVerifier.Term term, int paramIdx) {
        if (paramIdx < 0 || term == null) {
            return false;
        }
        return switch (term) {
            case AlgebraicVerifier.Param p -> p.index() == paramIdx;
            case AlgebraicVerifier.Const c -> false;
            case AlgebraicVerifier.Opaque o -> false;
            case AlgebraicVerifier.Unary u -> termMentionsParam(u.operand(), paramIdx);
            case AlgebraicVerifier.Binary b ->
                    termMentionsParam(b.left(), paramIdx) || termMentionsParam(b.right(), paramIdx);
            case AlgebraicVerifier.Cast c -> termMentionsParam(c.operand(), paramIdx);
            case AlgebraicVerifier.Ite ite ->
                    termMentionsParam(ite.cond(), paramIdx)
                            || termMentionsParam(ite.thenBranch(), paramIdx)
                            || termMentionsParam(ite.elseBranch(), paramIdx);
            case AlgebraicVerifier.Call c ->
                    c.args().stream().anyMatch(a -> termMentionsParam(a, paramIdx));
            case AlgebraicVerifier.Ctor c ->
                    c.args().stream().anyMatch(a -> termMentionsParam(a, paramIdx));
        };
    }

    // ---------------------------------------------------------------- callee resolution helpers

    private Object resolveParam(BabbleParser.ExpressionContext expr) {
        if (expr instanceof BabbleParser.SelectorContext sel && sel.expression() == null) {
            Object r =
                    ec.checker.resolveNameForEffects(
                            sel.ID().getText(), ec.checker.occurrenceScopeOf(sel));
            if (r instanceof ParserRuleContext prc && ScopeAnalysis.isParamDecl(prc)) {
                return r;
            }
        }
        return null;
    }

    private String callSymbol(BabbleParser.CallContext call, Type calleeType) {
        Method rm = ec.checker.resolvedJavaMethodOf(call);
        if (rm != null) {
            return "java:"
                    + rm.getDeclaringClass().getName()
                    + "."
                    + rm.getName()
                    + ":"
                    + rm.getParameterCount();
        }
        if (calleeType instanceof Type.JavaMethod jm) {
            return "java:"
                    + jm.owner().getName()
                    + "."
                    + jm.name()
                    + ":"
                    + call.callParameters().callParameter().size();
        }
        if (calleeType instanceof Type.Function fn) {
            BabbleParser.FunctionLiteralContext lit = ec.checker.literalOf(fn);
            if (lit != null) {
                return "babble:fn@" + System.identityHashCode(lit);
            }
        }
        BabbleParser.ExpressionContext calleeExpr =
                EffectBodyWalker.unwrapParens(call.expression());
        if (calleeExpr instanceof BabbleParser.SelectorContext sel && sel.expression() == null) {
            Object resolved =
                    ec.checker.resolveNameForEffects(
                            sel.ID().getText(), ec.checker.occurrenceScopeOf(sel));
            if (resolved instanceof ParserRuleContext decl && !ec.checker.isReassigned(decl)) {
                return "babble:decl@" + System.identityHashCode(decl);
            }
        }
        return null;
    }

    EffectSet calleeIntrinsicOrResolvedEffects(BabbleParser.CallContext call) {
        Method rm = ec.checker.resolvedJavaMethodOf(call);
        if (rm != null) {
            return ec.javaResolver
                    .resolveJavaMethodProfile(rm.getDeclaringClass(), rm.getName(), rm)
                    .effects();
        }
        Constructor<?> rc = ec.checker.resolvedJavaConstructorOf(call);
        if (rc != null) {
            return ec.javaResolver
                    .resolveJavaConstructorProfile(rc.getDeclaringClass(), rc)
                    .effects();
        }
        Type callee = ec.checker.rawTypeOf(call.expression());
        if (callee instanceof Type.JavaMethod jm) {
            return ec.javaResolver.resolveJavaMethodProfile(jm.owner(), jm.name(), null).effects();
        }
        if (callee instanceof Type.JavaClassValue jcv) {
            return ec.javaResolver.resolveJavaConstructorProfile(jcv.type(), null).effects();
        }
        if (callee instanceof Type.Function fn) {
            BabbleParser.FunctionLiteralContext lit = ec.checker.literalOf(fn);
            if (lit != null && ec.summaries.containsKey(lit)) {
                return ec.summaries.get(lit).effects();
            }
            return fn.effects();
        }
        return null;
    }

    // ---------------------------------------------------------------- polynomial SCP extraction
    // (BIP027-I6)

    /**
     * Attempts to certify termination of a cyclic WTO component via Ben-Amram &amp; Lee's
     * polynomial-time Size-Change Termination ({@link SizeChangeTermination}) over guarded integer
     * decreases and acyclic {@code record} structural descent.
     *
     * <p>Conservatively returns {@code false} if any callable in {@code component} is not a
     * non-interface function literal, has a rest parameter, or can be invoked
     * indirectly/dynamically within the component.
     */
    boolean certifyComponentTermination(List<ParserRuleContext> component) {
        int n = component.size();
        if (n == 0) {
            return true;
        }
        Map<BabbleParser.FunctionLiteralContext, Integer> compIds = new IdentityHashMap<>();
        BabbleParser.FunctionLiteralContext[] fns = new BabbleParser.FunctionLiteralContext[n];
        int[] arities = new int[n];
        for (int i = 0; i < n; i++) {
            if (!(component.get(i) instanceof BabbleParser.FunctionLiteralContext fn)) {
                return false;
            }
            if (ec.modifiers.isInterfaceDefault(fn)
                    || ec.pass.analysis.calls().restIndex(fn) >= 0) {
                return false;
            }
            compIds.put(fn, i);
            fns[i] = fn;
            arities[i] = fn.fnParameters().fnParam().size();
        }

        List<SizeChangeTermination.CallGraph> graphs = new ArrayList<>();
        for (int id = 0; id < n; id++) {
            BabbleParser.FunctionLiteralContext fn = fns[id];
            ScpWalker walker = new ScpWalker(fn, id, compIds, graphs);
            if (!walker.walkFunction()) {
                return false;
            }
        }
        return SizeChangeTermination.isTerminating(arities, graphs);
    }

    private record ParamDesc(
            int paramIdx, SizeChangeTermination.Relation rel, boolean isInt, boolean isRecord) {}

    private record ScpPathEnv(
            Map<Integer, Long> lowerBounds, Map<ParserRuleContext, ParamDesc> locals) {
        ScpPathEnv copy() {
            return new ScpPathEnv(
                    new java.util.HashMap<>(lowerBounds), new IdentityHashMap<>(locals));
        }

        ScpPathEnv withLowerBound(int paramIdx, long bound) {
            Long prev = lowerBounds.get(paramIdx);
            if (prev != null && prev >= bound) {
                return this;
            }
            ScpPathEnv next = copy();
            next.lowerBounds.put(paramIdx, bound);
            return next;
        }
    }

    private final class ScpWalker {
        private final BabbleParser.FunctionLiteralContext owner;
        private final int ownerId;
        private final Map<BabbleParser.FunctionLiteralContext, Integer> compIds;
        private final List<SizeChangeTermination.CallGraph> outGraphs;
        private final Map<ParserRuleContext, Integer> trackedIntParams = new IdentityHashMap<>();
        private final Map<ParserRuleContext, Integer> trackedRecordParams = new IdentityHashMap<>();

        ScpWalker(
                BabbleParser.FunctionLiteralContext owner,
                int ownerId,
                Map<BabbleParser.FunctionLiteralContext, Integer> compIds,
                List<SizeChangeTermination.CallGraph> outGraphs) {
            this.owner = owner;
            this.ownerId = ownerId;
            this.compIds = compIds;
            this.outGraphs = outGraphs;
            List<BabbleParser.FnParamContext> params = owner.fnParameters().fnParam();
            for (int i = 0; i < params.size(); i++) {
                BabbleParser.FnParamContext p = params.get(i);
                if (ec.checker.isReassigned(p)) {
                    continue;
                }
                Type pt = ec.checker.typeOfDeclarationForEffects(p);
                if (isIntegerType(pt)) {
                    trackedIntParams.put(p, i);
                } else if (isRecordType(pt)) {
                    trackedRecordParams.put(p, i);
                }
            }
        }

        boolean walkFunction() {
            ScpPathEnv env = new ScpPathEnv(new java.util.HashMap<>(), new IdentityHashMap<>());
            for (BabbleParser.FnParamContext p : owner.fnParameters().fnParam()) {
                if (p.defaultValue != null && !walkExpr(p.defaultValue, env)) {
                    return false;
                }
            }
            return walkBlock(owner.functionBlock, env);
        }

        private boolean walkBlock(BabbleParser.BlockContext block, ScpPathEnv env) {
            if (block == null) {
                return true;
            }
            ScpPathEnv cur = env.copy();
            for (BabbleParser.ExpressionContext stmt : block.expression()) {
                BabbleParser.ExpressionContext u = EffectBodyWalker.unwrapParens(stmt);
                if (u instanceof BabbleParser.DefExpressionContext def) {
                    if (def.value != null && !walkExpr(def.value, cur)) {
                        return false;
                    }
                    if (def.value != null && !ec.checker.isReassigned(def)) {
                        ParamDesc desc = describeArg(def.value, cur);
                        if (desc != null) {
                            cur.locals().put(def, desc);
                        }
                    }
                    continue;
                }
                if (u instanceof BabbleParser.IfExpressionContext ie) {
                    BabbleParser.IfExprContext ifCtx = ie.ifExpr();
                    if (!walkIf(ifCtx, cur)) {
                        return false;
                    }
                    // Early-return guard refinement for subsequent statements in the block.
                    if (ifCtx.elseBlock == null
                            && ifCtx.elseIf == null
                            && alwaysExitsBlock(ifCtx.thenBlock)) {
                        cur = assume(ifCtx.test, false, cur);
                    } else if (ifCtx.elseBlock != null
                            && alwaysExitsBlock(ifCtx.elseBlock)
                            && !alwaysExitsBlock(ifCtx.thenBlock)) {
                        cur = assume(ifCtx.test, true, cur);
                    }
                    continue;
                }
                if (!walkExpr(u, cur)) {
                    return false;
                }
            }
            return true;
        }

        private boolean walkIf(BabbleParser.IfExprContext ifCtx, ScpPathEnv env) {
            if (!walkExpr(ifCtx.test, env)) {
                return false;
            }
            ScpPathEnv thenEnv = assume(ifCtx.test, true, env);
            if (!walkBlock(ifCtx.thenBlock, thenEnv)) {
                return false;
            }
            ScpPathEnv elseEnv = assume(ifCtx.test, false, env);
            if (ifCtx.elseIf != null) {
                return walkIf(ifCtx.elseIf, elseEnv);
            }
            if (ifCtx.elseBlock != null) {
                return walkBlock(ifCtx.elseBlock, elseEnv);
            }
            return true;
        }

        private boolean walkMatch(BabbleParser.MatchExpressionContext m, ScpPathEnv env) {
            if (!walkExpr(m.scrutinee, env)) {
                return false;
            }
            ParamDesc scrutDesc = describeArg(m.scrutinee, env);
            ScpPathEnv fallthroughEnv = env;
            for (BabbleParser.CaseClauseContext cc : m.caseClause()) {
                if (!walkPatternExprs(cc.pattern(), fallthroughEnv)) {
                    return false;
                }
                ScpPathEnv armEnv = fallthroughEnv.copy();
                armEnv = bindPatternScp(cc.pattern(), scrutDesc, armEnv);
                if (cc.guard != null) {
                    if (!walkExpr(cc.guard, armEnv)) {
                        return false;
                    }
                    armEnv = assume(cc.guard, true, armEnv);
                }
                if (!walkBlock(cc.armBlock, armEnv)) {
                    return false;
                }
                if (cc.guard == null
                        && scrutDesc != null
                        && scrutDesc.isInt()
                        && scrutDesc.rel() == SizeChangeTermination.Relation.SAME) {
                    fallthroughEnv =
                            refineFallthroughFromPattern(
                                    cc.pattern(), scrutDesc.paramIdx(), fallthroughEnv);
                }
            }
            if (m.elseClause() != null) {
                ScpPathEnv elseEnv = fallthroughEnv.copy();
                if (m.elseClause().name != null && scrutDesc != null) {
                    elseEnv.locals().put(m.elseClause(), scrutDesc);
                }
                if (!walkBlock(m.elseClause().elseBlock, elseEnv)) {
                    return false;
                }
            }
            return true;
        }

        private boolean walkPatternExprs(BabbleParser.PatternContext pat, ScpPathEnv env) {
            for (BabbleParser.AtomicPatternContext atom : pat.atomicPattern()) {
                switch (atom) {
                    case BabbleParser.ValuePatternContext vp -> {
                        if (!BlockScopes.isWildcardExpr(vp.expr) && !walkExpr(vp.expr, env)) {
                            return false;
                        }
                    }
                    case BabbleParser.RelationalPatternContext rp -> {
                        if (!walkExpr(rp.rhs, env)) {
                            return false;
                        }
                    }
                    case BabbleParser.MembershipPatternContext mp -> {
                        if (!walkExpr(mp.container, env)) {
                            return false;
                        }
                    }
                    case BabbleParser.TypeOrDestructurePatternContext tp -> {
                        if (tp.patternArgs() != null) {
                            for (BabbleParser.PatternArgContext arg :
                                    tp.patternArgs().patternArg()) {
                                if (!walkPatternExprs(arg.pattern(), env)) {
                                    return false;
                                }
                            }
                        }
                    }
                    case BabbleParser.BindingPatternContext bp -> {
                        if (bp.patternArgs() != null) {
                            for (BabbleParser.PatternArgContext arg :
                                    bp.patternArgs().patternArg()) {
                                if (!walkPatternExprs(arg.pattern(), env)) {
                                    return false;
                                }
                            }
                        }
                    }
                    default -> {}
                }
            }
            return true;
        }

        private ScpPathEnv bindPatternScp(
                BabbleParser.PatternContext pat, ParamDesc targetDesc, ScpPathEnv env) {
            if (pat.atomicPattern().size() != 1) {
                return env;
            }
            BabbleParser.AtomicPatternContext atom = pat.atomicPattern(0);
            if (atom instanceof BabbleParser.BindingPatternContext bp) {
                if (targetDesc != null) {
                    env.locals().put(bp, targetDesc);
                }
                if (bp.patternArgs() != null) {
                    env = bindPatternArgsScp(bp, bp.patternArgs(), targetDesc, env);
                }
                return env;
            }
            if (atom instanceof BabbleParser.TypeOrDestructurePatternContext tp) {
                if (tp.patternArgs() != null) {
                    env = bindPatternArgsScp(tp, tp.patternArgs(), targetDesc, env);
                }
                return env;
            }
            if (atom instanceof BabbleParser.RelationalPatternContext rp
                    && targetDesc != null
                    && targetDesc.isInt()
                    && targetDesc.rel() == SizeChangeTermination.Relation.SAME) {
                Long c = evalIntConst(rp.rhs);
                if (c != null) {
                    return refineBound(env, targetDesc.paramIdx(), rp.op.getText(), c);
                }
            }
            if (atom instanceof BabbleParser.ValuePatternContext vp
                    && targetDesc != null
                    && targetDesc.isInt()
                    && targetDesc.rel() == SizeChangeTermination.Relation.SAME) {
                LoweringMetadata.RangePatternSource rps = ec.checker.matchRangePattern(vp);
                if (rps != null) {
                    Long lo = evalIntConst(rps.lo());
                    if (lo != null) {
                        return refineBound(env, targetDesc.paramIdx(), ">=", lo);
                    }
                } else {
                    Long c = evalIntConst(vp.expr);
                    if (c != null) {
                        return refineBound(env, targetDesc.paramIdx(), "==", c);
                    }
                }
            }
            return env;
        }

        private ScpPathEnv bindPatternArgsScp(
                ParserRuleContext owner,
                BabbleParser.PatternArgsContext args,
                ParamDesc parentDesc,
                ScpPathEnv env) {
            MatchTyper.RecordDestructureInfo recInfo = ec.checker.matchRecordDestructure(owner);
            if (recInfo == null
                    || recInfo.isJavaRecord()
                    || parentDesc == null
                    || !parentDesc.isRecord()) {
                return env;
            }
            List<BabbleParser.PatternArgContext> argList = args.patternArg();
            for (int i = 0; i < argList.size() && i < recInfo.fieldTypes().size(); i++) {
                Type ft = recInfo.fieldTypes().get(i);
                ParamDesc fieldDesc =
                        new ParamDesc(
                                parentDesc.paramIdx(),
                                SizeChangeTermination.Relation.DOWN,
                                isIntegerType(ft),
                                isRecordType(ft));
                env = bindPatternScp(argList.get(i).pattern(), fieldDesc, env);
            }
            return env;
        }

        private ScpPathEnv refineFallthroughFromPattern(
                BabbleParser.PatternContext pat, int paramIdx, ScpPathEnv env) {
            if (pat.atomicPattern().size() != 1) {
                return env;
            }
            BabbleParser.AtomicPatternContext atom = pat.atomicPattern(0);
            if (atom instanceof BabbleParser.RelationalPatternContext rp) {
                Long c = evalIntConst(rp.rhs);
                String neg = AlgebraicVerifier.negateComparisonOp(rp.op.getText());
                if (c != null && neg != null) {
                    return refineBound(env, paramIdx, neg, c);
                }
            } else if (atom instanceof BabbleParser.ValuePatternContext vp
                    && ec.checker.matchRangePattern(vp) == null) {
                Long c = evalIntConst(vp.expr);
                if (c != null) {
                    return refineBound(env, paramIdx, "!=", c);
                }
            }
            return env;
        }

        private boolean walkExpr(ParserRuleContext raw, ScpPathEnv env) {
            if (raw == null) {
                return true;
            }
            ParserRuleContext ctx =
                    raw instanceof BabbleParser.ExpressionContext e
                            ? EffectBodyWalker.unwrapParens(e)
                            : raw;
            if (ctx instanceof BabbleParser.BlockContext b) {
                return walkBlock(b, env);
            }
            if (ctx instanceof BabbleParser.BlockExpressionContext be) {
                return walkBlock(be.block(), env);
            }
            if (ctx instanceof BabbleParser.ForeverExpressionContext) {
                return false;
            }
            if (ctx instanceof BabbleParser.RecurseContext) {
                // Bare non-called `recurse` escapes as a first-class value.
                return false;
            }
            if (ctx instanceof BabbleParser.FunctionLiteralContext inner) {
                return !treeReferencesComponent(inner);
            }
            if (ctx instanceof BabbleParser.ClassExpressionContext
                    || ctx instanceof BabbleParser.ObjectExpressionContext
                    || ctx instanceof BabbleParser.InterfaceExpressionContext) {
                return !treeReferencesComponent(ctx);
            }
            if (ctx instanceof BabbleParser.IfExpressionContext ie) {
                return walkIf(ie.ifExpr(), env);
            }
            if (ctx instanceof BabbleParser.MatchExpressionContext m) {
                return walkMatch(m, env);
            }
            if (ctx instanceof BabbleParser.BooleanOpContext bo) {
                if (!walkExpr(bo.left, env)) {
                    return false;
                }
                boolean isAnd = "and".equals(bo.op.getText());
                return walkExpr(bo.right, assume(bo.left, isAnd, env));
            }
            if (ctx instanceof BabbleParser.CallContext call) {
                return walkCall(call, env);
            }
            if (ctx instanceof BabbleParser.SelectorContext sel) {
                if (sel.expression() != null && !walkExpr(sel.expression(), env)) {
                    return false;
                }
                // Passing a component function as a value (not directly invoked) could escape into
                // a HOF.
                return !selectorTargetsComponent(sel);
            }
            if (ctx instanceof BabbleParser.NegateContext neg) {
                if (!walkExpr(neg.operand, env)) {
                    return false;
                }
                return !typeOperatorMethodInComponent(
                        ec.checker.rawTypeOf(neg.operand), Operators.NEGATE);
            }
            if (ctx instanceof BabbleParser.AssignExpressionContext assign) {
                String baseOp = Operators.compound(assign.op.getText());
                String opMethod = baseOp != null ? Operators.method(baseOp) : null;
                if (opMethod != null
                        && (typeOperatorMethodInComponent(
                                        ec.compoundAssignLhsType(assign), opMethod)
                                || typeOperatorMethodInComponent(
                                        ec.checker.rawTypeOf(assign), opMethod))) {
                    return false;
                }
            }
            if (ctx instanceof BabbleParser.BinaryOpContext bin) {
                if (!walkExpr(bin.left, env) || !walkExpr(bin.right, env)) {
                    return false;
                }
                String op = bin.op.getText();
                if ("+".equals(op) && ec.checker.rawTypeOf(bin) == Type.STRING) {
                    if (typeToStringInComponent(ec.checker.rawTypeOf(bin.left))
                            || typeToStringInComponent(ec.checker.rawTypeOf(bin.right))) {
                        return false;
                    }
                }
                String opMethod = Operators.method(op);
                if (opMethod != null
                        && typeOperatorMethodInComponent(
                                ec.checker.rawTypeOf(bin.left), opMethod)) {
                    return false;
                }
                return true;
            }
            for (int i = 0; i < ctx.getChildCount(); i++) {
                if (ctx.getChild(i) instanceof ParserRuleContext child && !walkExpr(child, env)) {
                    return false;
                }
            }
            return true;
        }

        private boolean walkCall(BabbleParser.CallContext call, ScpPathEnv env) {
            List<BabbleParser.CallParameterContext> callParams =
                    call.callParameters().callParameter();
            for (BabbleParser.CallParameterContext ap : callParams) {
                if (!walkExpr(ap.expression(), env)) {
                    return false;
                }
            }
            BabbleParser.ExpressionContext calleeExpr =
                    EffectBodyWalker.unwrapParens(call.expression());
            if (calleeExpr instanceof BabbleParser.TypeApplyContext ta) {
                calleeExpr = EffectBodyWalker.unwrapParens(ta.expression());
            }

            // 1. Direct `recurse(...)`
            if (calleeExpr instanceof BabbleParser.RecurseContext) {
                return recordDirectCall(owner, ownerId, callParams, env);
            }

            // 2. Direct single-target call to a member of this component
            BabbleParser.FunctionLiteralContext directTarget =
                    resolveDirectComponentCallee(calleeExpr);
            if (directTarget != null) {
                if (calleeExpr instanceof BabbleParser.SelectorContext sel
                        && sel.expression() != null) {
                    if (!walkExpr(sel.expression(), env)) {
                        return false;
                    }
                }
                return recordDirectCall(directTarget, compIds.get(directTarget), callParams, env);
            }

            // 3. Walk non-direct callee expression; reject if its type could dynamically reach the
            // component.
            if (!walkExpr(call.expression(), env)) {
                return false;
            }
            Type calleeType = ec.checker.rawTypeOf(call.expression());
            if (typeReachesComponent(calleeType)) {
                return false;
            }
            return true;
        }

        private boolean recordDirectCall(
                BabbleParser.FunctionLiteralContext targetFn,
                int targetId,
                List<BabbleParser.CallParameterContext> callParams,
                ScpPathEnv env) {
            for (BabbleParser.CallParameterContext ap : callParams) {
                if (ap.spread != null) {
                    return false;
                }
            }
            Type targetRaw = ec.checker.rawTypeOf(targetFn);
            List<Type.Parameter> targetParams =
                    targetRaw instanceof Type.Function tf ? tf.parameters() : List.of();
            List<SizeChangeTermination.Edge> edges = new ArrayList<>();
            for (BabbleParser.CallParameterContext ap : callParams) {
                int dstIdx = ec.checker.parameterIndexForArg(targetParams, callParams, ap);
                if (dstIdx < 0) {
                    continue;
                }
                ParamDesc desc = describeArg(ap.expression(), env);
                if (desc != null) {
                    edges.add(new SizeChangeTermination.Edge(desc.paramIdx(), dstIdx, desc.rel()));
                }
            }
            outGraphs.add(SizeChangeTermination.CallGraph.of(ownerId, targetId, edges));
            return true;
        }

        private ParamDesc describeArg(BabbleParser.ExpressionContext raw, ScpPathEnv env) {
            BabbleParser.ExpressionContext expr = EffectBodyWalker.unwrapParens(raw);
            // 1. Bare variable: tracked parameter or local alias/descent
            if (expr instanceof BabbleParser.SelectorContext sel && sel.expression() == null) {
                Object resolved =
                        ec.checker.resolveNameForEffects(
                                sel.ID().getText(), ec.checker.occurrenceScopeOf(sel));
                if (resolved instanceof ParserRuleContext decl) {
                    ParamDesc local = env.locals().get(decl);
                    if (local != null) {
                        return local;
                    }
                    Integer intIdx = trackedIntParams.get(decl);
                    if (intIdx != null) {
                        return new ParamDesc(
                                intIdx, SizeChangeTermination.Relation.SAME, true, false);
                    }
                    Integer recIdx = trackedRecordParams.get(decl);
                    if (recIdx != null) {
                        return new ParamDesc(
                                recIdx, SizeChangeTermination.Relation.SAME, false, true);
                    }
                }
                return null;
            }
            // 2. Acyclic record field structural descent: `xs.next`, `t.left.right`
            if (expr instanceof BabbleParser.SelectorContext sel && sel.expression() != null) {
                ParamDesc base = describeArg(sel.expression(), env);
                if (base != null && base.isRecord()) {
                    Type recvType = ec.checker.rawTypeOf(sel.expression());
                    if (isRecordFieldAccess(recvType, ScopeAnalysis.selectorName(sel))) {
                        Type resType = ec.checker.rawTypeOf(sel);
                        return new ParamDesc(
                                base.paramIdx(),
                                SizeChangeTermination.Relation.DOWN,
                                isIntegerType(resType),
                                isRecordType(resType));
                    }
                }
                return null;
            }
            // 3. Guarded integer subtraction / negative addition: `n - k`, `n + (-k)`, `a - b`
            if (expr instanceof BabbleParser.BinaryOpContext bin) {
                String op = bin.op.getText();
                if ("-".equals(op) || "+".equals(op)) {
                    ParamDesc left = describeArg(bin.left, env);
                    if (left != null
                            && left.isInt()
                            && left.rel() == SizeChangeTermination.Relation.SAME) {
                        Long lb = env.lowerBounds().get(left.paramIdx());
                        if (lb != null && lb >= 0) {
                            Long c = evalIntConst(bin.right);
                            if (c != null) {
                                long delta = "-".equals(op) ? c : -c;
                                if (delta >= 1 && delta <= Integer.MAX_VALUE) {
                                    return new ParamDesc(
                                            left.paramIdx(),
                                            SizeChangeTermination.Relation.DOWN,
                                            true,
                                            false);
                                }
                                if (delta == 0) {
                                    return left;
                                }
                            } else if ("-".equals(op)) {
                                ParamDesc right = describeArg(bin.right, env);
                                if (right != null
                                        && right.isInt()
                                        && right.rel() == SizeChangeTermination.Relation.SAME) {
                                    Long rlb = env.lowerBounds().get(right.paramIdx());
                                    if (rlb != null && rlb >= 1) {
                                        return new ParamDesc(
                                                left.paramIdx(),
                                                SizeChangeTermination.Relation.DOWN,
                                                true,
                                                false);
                                    }
                                }
                            }
                        }
                    }
                }
                return null;
            }
            // 4. Guarded integer halving / floorDiv / floorMod: `int(n / 2)`, `Math.floorDiv(n,
            // 2)`, `Math.floorMod(a, b)`
            if (expr instanceof BabbleParser.CallContext call) {
                List<BabbleParser.CallParameterContext> args =
                        call.callParameters().callParameter();
                if (call.expression() instanceof BabbleParser.CoreScalarRefContext
                        && args.size() == 1) {
                    Type dst = ec.checker.rawTypeOf(call);
                    if (dst == Type.INT || dst == Type.LONG) {
                        BabbleParser.ExpressionContext inner =
                                EffectBodyWalker.unwrapParens(args.get(0).expression());
                        if (inner instanceof BabbleParser.BinaryOpContext bin
                                && "/".equals(bin.op.getText())) {
                            return describeDivDecrease(bin.left, bin.right, env, true);
                        }
                    }
                }
                Method rm = ec.checker.resolvedJavaMethodOf(call);
                if (rm != null && rm.getDeclaringClass() == Math.class && args.size() == 2) {
                    if ("floorDiv".equals(rm.getName())) {
                        return describeDivDecrease(
                                args.get(0).expression(), args.get(1).expression(), env, false);
                    }
                    if ("floorMod".equals(rm.getName())) {
                        ParamDesc mod = describeArg(args.get(1).expression(), env);
                        if (mod != null
                                && mod.isInt()
                                && mod.rel() == SizeChangeTermination.Relation.SAME) {
                            Long lb = env.lowerBounds().get(mod.paramIdx());
                            if (lb != null && lb >= 1) {
                                return new ParamDesc(
                                        mod.paramIdx(),
                                        SizeChangeTermination.Relation.DOWN,
                                        true,
                                        false);
                            }
                        }
                    }
                }
            }
            return null;
        }

        private ParamDesc describeDivDecrease(
                BabbleParser.ExpressionContext numExpr,
                BabbleParser.ExpressionContext denExpr,
                ScpPathEnv env,
                boolean floatDiv) {
            ParamDesc num = describeArg(numExpr, env);
            Long denom = evalIntConst(denExpr);
            if (num == null
                    || !num.isInt()
                    || num.rel() != SizeChangeTermination.Relation.SAME
                    || denom == null) {
                return null;
            }
            Long lb = env.lowerBounds().get(num.paramIdx());
            if (lb == null || lb < 0) {
                return null;
            }
            if (denom >= 2 && lb >= 1) {
                return new ParamDesc(
                        num.paramIdx(), SizeChangeTermination.Relation.DOWN, true, false);
            }
            // Floating-point `/` converts `long` to IEEE-754 `double`, which can round UP above
            // 2^53 so `long(n / 1) == n + 1` — only exact integer division or `int` (exact in
            // double) preserves `<= n` when `denom == 1`.
            if (denom >= 1 && (!floatDiv || ec.checker.rawTypeOf(numExpr) != Type.LONG)) {
                return num;
            }
            return null;
        }

        private ScpPathEnv assume(
                BabbleParser.ExpressionContext raw, boolean truth, ScpPathEnv env) {
            BabbleParser.ExpressionContext cond = EffectBodyWalker.unwrapParens(raw);
            if (cond instanceof BabbleParser.BooleanNotContext notCtx) {
                return assume(notCtx.expression(), !truth, env);
            }
            if (cond instanceof BabbleParser.BooleanOpContext bo) {
                boolean isAnd = "and".equals(bo.op.getText());
                if (isAnd && truth) {
                    return assume(bo.right, true, assume(bo.left, true, env));
                }
                if (!isAnd && !truth) {
                    return assume(bo.right, false, assume(bo.left, false, env));
                }
                return env;
            }
            if (cond instanceof BabbleParser.BinaryOpContext bin) {
                String op = bin.op.getText();
                if (!truth) {
                    op = AlgebraicVerifier.negateComparisonOp(op);
                    if (op == null) {
                        return env;
                    }
                }
                ParamDesc lp = describeArg(bin.left, env);
                ParamDesc rp = describeArg(bin.right, env);
                Long lc = evalIntConst(bin.left);
                Long rc = evalIntConst(bin.right);
                if (lp != null
                        && lp.isInt()
                        && lp.rel() == SizeChangeTermination.Relation.SAME
                        && rc != null) {
                    return refineBound(env, lp.paramIdx(), op, rc);
                }
                if (rp != null
                        && rp.isInt()
                        && rp.rel() == SizeChangeTermination.Relation.SAME
                        && lc != null) {
                    String flipped = AlgebraicVerifier.flipComparisonOp(op);
                    if (flipped != null) {
                        return refineBound(env, rp.paramIdx(), flipped, lc);
                    }
                }
                if (lp != null
                        && lp.isInt()
                        && lp.rel() == SizeChangeTermination.Relation.SAME
                        && rp != null
                        && rp.isInt()
                        && rp.rel() == SizeChangeTermination.Relation.SAME) {
                    Long rlb = env.lowerBounds().get(rp.paramIdx());
                    if (rlb != null) {
                        if (">".equals(op) && rlb < Long.MAX_VALUE) {
                            return env.withLowerBound(lp.paramIdx(), rlb + 1);
                        }
                        if (">=".equals(op)) {
                            return env.withLowerBound(lp.paramIdx(), rlb);
                        }
                    }
                    Long llb = env.lowerBounds().get(lp.paramIdx());
                    if (llb != null) {
                        if ("<".equals(op) && llb < Long.MAX_VALUE) {
                            return env.withLowerBound(rp.paramIdx(), llb + 1);
                        }
                        if ("<=".equals(op)) {
                            return env.withLowerBound(rp.paramIdx(), llb);
                        }
                    }
                }
            }
            return env;
        }

        private ScpPathEnv refineBound(ScpPathEnv env, int paramIdx, String op, long c) {
            return switch (op) {
                case ">" -> c < Long.MAX_VALUE ? env.withLowerBound(paramIdx, c + 1) : env;
                case ">=", "==" -> env.withLowerBound(paramIdx, c);
                case "!=", "<>" -> {
                    Long cur = env.lowerBounds().get(paramIdx);
                    yield (cur != null && cur == c && c < Long.MAX_VALUE)
                            ? env.withLowerBound(paramIdx, c + 1)
                            : env;
                }
                default -> env;
            };
        }

        private BabbleParser.FunctionLiteralContext resolveDirectComponentCallee(
                BabbleParser.ExpressionContext calleeExpr) {
            if (calleeExpr instanceof BabbleParser.SelectorContext sel) {
                if (sel.expression() == null) {
                    Object resolved =
                            ec.checker.resolveNameForEffects(
                                    sel.ID().getText(), ec.checker.occurrenceScopeOf(sel));
                    if (resolved instanceof BabbleParser.DefExpressionContext def
                            && !ec.checker.isReassigned(def)
                            && def.value instanceof BabbleParser.FunctionLiteralContext lit
                            && compIds.containsKey(lit)) {
                        return lit;
                    }
                } else if (EffectBodyWalker.unwrapParens(sel.expression())
                        instanceof BabbleParser.ThisExpressionContext) {
                    Type recv = ec.checker.rawTypeOf(sel.expression());
                    if (recv instanceof Type.Instance inst && !inst.node().isInterface()) {
                        TypeNode.Member mem =
                                inst.node().members.get(ScopeAnalysis.selectorName(sel));
                        if (mem != null
                                && mem.function != null
                                && compIds.containsKey(mem.function)) {
                            return mem.function;
                        }
                    }
                }
            }
            return null;
        }

        private boolean selectorTargetsComponent(BabbleParser.SelectorContext sel) {
            if (sel.expression() == null) {
                Object resolved =
                        ec.checker.resolveNameForEffects(
                                sel.ID().getText(), ec.checker.occurrenceScopeOf(sel));
                if (resolved instanceof BabbleParser.DefExpressionContext def
                        && def.value instanceof BabbleParser.FunctionLiteralContext lit
                        && compIds.containsKey(lit)) {
                    return true;
                }
            }
            return typeReachesComponent(ec.checker.rawTypeOf(sel));
        }

        private boolean typeReachesComponent(Type type) {
            if (type == null) {
                return false;
            }
            for (Type m : Type.membersOf(type)) {
                if (m instanceof Type.Function fn) {
                    BabbleParser.FunctionLiteralContext lit = ec.checker.literalOf(fn);
                    if (lit != null && compIds.containsKey(lit)) {
                        return true;
                    }
                } else if (m instanceof Type.Overloaded ov) {
                    for (Type.Function fn : ov.alternatives()) {
                        BabbleParser.FunctionLiteralContext lit = ec.checker.literalOf(fn);
                        if (lit != null && compIds.containsKey(lit)) {
                            return true;
                        }
                    }
                }
            }
            return false;
        }

        private boolean typeOperatorMethodInComponent(Type type, String methodName) {
            if (type == null || methodName == null) {
                return false;
            }
            for (Type m : Type.membersOf(TypeAlgebra.unwrapFrozen(type))) {
                if (m instanceof Type.Instance inst) {
                    TypeNode.Member mem = ec.checker.findMemberOnNode(inst.node(), methodName);
                    if (mem == null) {
                        continue;
                    }
                    if (mem.function != null && compIds.containsKey(mem.function)) {
                        return true;
                    }
                    if (typeReachesComponent(ec.checker.memberTypeForEffects(inst.node(), mem))) {
                        return true;
                    }
                }
            }
            return false;
        }

        private boolean typeToStringInComponent(Type type) {
            Set<ParserRuleContext> hit =
                    java.util.Collections.newSetFromMap(new IdentityHashMap<>());
            ec.addToStringTargets(type, compIds.keySet(), hit);
            return !hit.isEmpty();
        }

        private boolean treeReferencesComponent(org.antlr.v4.runtime.tree.ParseTree tree) {
            if (tree instanceof BabbleParser.RecurseContext) {
                return true;
            }
            if (tree instanceof BabbleParser.SelectorContext sel && selectorTargetsComponent(sel)) {
                return true;
            }
            for (int i = 0; i < tree.getChildCount(); i++) {
                if (treeReferencesComponent(tree.getChild(i))) {
                    return true;
                }
            }
            return false;
        }
    }

    private static boolean isIntegerType(Type t) {
        if (t instanceof Type.Frozen f) {
            t = f.of();
        }
        return t == Type.BYTE || t == Type.SHORT || t == Type.INT || t == Type.LONG;
    }

    private static boolean isRecordType(Type t) {
        if (t == null || t == Type.ERROR || t == Type.NOTHING) {
            return false;
        }
        Type unwrapped = TypeAlgebra.unwrapFrozen(Type.withoutNull(t));
        if (unwrapped == Type.NOTHING) {
            return false;
        }
        boolean hasRecord = false;
        for (Type m : Type.membersOf(unwrapped)) {
            Type um = TypeAlgebra.unwrapFrozen(m);
            if (um instanceof Type.Instance inst
                    && inst.node().kind == ClassShape.Kind.VALUE_CLASS) {
                hasRecord = true;
            } else if (!Type.isCoreScalar(um) && um != Type.STRING) {
                return false;
            }
        }
        return hasRecord;
    }

    private static boolean isRecordFieldAccess(Type recvType, String fieldName) {
        if (recvType == null || fieldName == null) {
            return false;
        }
        Type unwrapped = TypeAlgebra.unwrapFrozen(Type.withoutNull(recvType));
        if (unwrapped instanceof Type.Instance inst
                && inst.node().kind == ClassShape.Kind.VALUE_CLASS) {
            TypeNode.Member m = inst.node().members.get(fieldName);
            return m != null && !m.isMethod() && !m.hasFunction;
        }
        return false;
    }

    private static boolean alwaysExitsBlock(BabbleParser.BlockContext block) {
        if (block == null || block.expression().isEmpty()) {
            return false;
        }
        for (BabbleParser.ExpressionContext stmt : block.expression()) {
            BabbleParser.ExpressionContext u = EffectBodyWalker.unwrapParens(stmt);
            if (u instanceof BabbleParser.ReturnExpressionContext) {
                return true;
            }
            if (u instanceof BabbleParser.IfExpressionContext ie) {
                BabbleParser.IfExprContext ifCtx = ie.ifExpr();
                if (ifCtx.elseBlock != null
                        && alwaysExitsBlock(ifCtx.thenBlock)
                        && alwaysExitsBlock(ifCtx.elseBlock)) {
                    return true;
                }
            }
            if (u instanceof BabbleParser.MatchExpressionContext m && m.elseClause() != null) {
                boolean allExit = alwaysExitsBlock(m.elseClause().elseBlock);
                for (BabbleParser.CaseClauseContext cc : m.caseClause()) {
                    if (!alwaysExitsBlock(cc.armBlock)) {
                        allExit = false;
                        break;
                    }
                }
                if (allExit) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Long evalIntConst(BabbleParser.ExpressionContext raw) {
        BabbleParser.ExpressionContext e = EffectBodyWalker.unwrapParens(raw);
        if (e instanceof BabbleParser.NegateContext neg) {
            Long sub = evalIntConst(neg.operand);
            return sub != null && sub != Long.MIN_VALUE ? -sub : null;
        }
        if (e instanceof BabbleParser.IntegerContext ic) {
            try {
                return Long.parseLong(ic.getText());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        if (e instanceof BabbleParser.LongLiteralContext lc) {
            try {
                String txt = lc.getText();
                return Long.parseLong(txt.substring(0, txt.length() - 1));
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }
}
