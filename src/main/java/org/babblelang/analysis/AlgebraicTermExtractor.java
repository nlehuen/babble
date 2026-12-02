package org.babblelang.analysis;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.BindingInfo;
import org.babblelang.analysis.typed.SourceSpan;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedParam;
import org.babblelang.effects.Effect;
import org.babblelang.ir.egraph.EGraph;
import org.babblelang.ir.egraph.ENode;

/**
 * AST-free algebraic term extractor feeding {@link AlgebraicVerifier} over {@link
 * org.babblelang.analysis.typed.TypedProgramTree} ({@code BIP027-I6}, {@code BIP053-I1}).
 */
final class AlgebraicTermExtractor {
    private static final int MAX_TERM_NODES = 64;

    private final TypedEffectContext ctx;

    AlgebraicTermExtractor(TypedEffectContext ctx) {
        this.ctx = ctx;
    }

    void validateAlgebraicSignature(
            Set<Effect> effects,
            List<Type.Parameter> params,
            Type result,
            boolean mutThis,
            boolean axiomatic,
            SourceSpan at) {
        List<String> errors =
                AlgebraicVerifier.validateAlgebraicSignature(
                        effects, params, result, mutThis, axiomatic, this::sameDomainType);
        for (String err : errors) {
            ctx.effectDiagnostic(err, at);
        }
    }

    void inferAlgebraicProperties(
            TypedCallable callable, EnumSet<Effect> effs, boolean[] mutParams, boolean mutThis) {
        if (callable == null || callable.signature() == null) {
            return;
        }
        Type.Function tf = callable.signature();
        List<TypedParam> paramDecls = callable.params();
        List<Type.Parameter> params = tf.parameters();
        Type result = tf.result();
        boolean anyMut = mutThis || EffectChecker.anyTrue(mutParams);
        boolean nothrow = effs.contains(Effect.NOTHROW);
        if (!anyMut && effs.contains(Effect.PURE) && effs.contains(Effect.DETERMINISTIC)) {
            AlgebraicVerifier.Term body =
                    extractPureBlock(callable.body(), paramDecls, null, -1, null);
            if (body != null && result != null) {
                body =
                        widenIfNeeded(
                                body,
                                result,
                                AlgebraicVerifier.primitiveKindOf(result),
                                new int[] {1});
            }
            AlgebraicVerifier.verifyPureProperties(
                    body, params, result, this::sameDomainType, nothrow, effs);
        } else if (anyMut && effs.contains(Effect.HERMETIC)) {
            AlgebraicVerifier.MutBody mutBody =
                    extractMutBody(callable.body(), paramDecls, params, mutParams, mutThis);
            AlgebraicVerifier.verifyMutProperties(mutBody, nothrow, effs);
        }
    }

    boolean certifyComponentTermination(List<Integer> componentCallableIds) {
        return ScpTerminationExtractor.certifyComponentTermination(ctx, componentCallableIds);
    }

    private boolean sameDomainType(Type a, Type b) {
        if (a == Type.ERROR || b == Type.ERROR) {
            return true;
        }
        return a.equals(b) || (ctx.assignable(a, b) && ctx.assignable(b, a));
    }

    // ---------------------------------------------------------------- pure expression extraction

    private record StateField(
            BindingId targetParam, String fieldName, int stateParamIndex, Type fieldType) {
        boolean matchesReceiver(TypedExpr recv) {
            TypedExpr u = unwrapSingleBlock(recv);
            if (targetParam == null) {
                return u instanceof TypedExpr.ThisRef;
            }
            return u instanceof TypedExpr.VarRef vr && targetParam.equals(vr.binding());
        }
    }

    private AlgebraicVerifier.Term extractPureBlock(
            TypedExpr body,
            List<TypedParam> paramDecls,
            StateField stateField,
            int budgetOverride,
            Map<BindingId, AlgebraicVerifier.Term> seedLocals) {
        List<TypedExpr> stmts = statementsOf(body);
        if (stmts.isEmpty()) {
            return null;
        }
        Map<BindingId, Integer> paramIndex = new HashMap<>();
        for (int i = 0; i < paramDecls.size(); i++) {
            if (paramDecls.get(i).binding() != null) {
                paramIndex.put(paramDecls.get(i).binding(), i);
            }
        }
        Map<BindingId, AlgebraicVerifier.Term> locals =
                seedLocals != null ? new HashMap<>(seedLocals) : new HashMap<>();
        int[] budget = {budgetOverride > 0 ? budgetOverride : MAX_TERM_NODES};
        return extractStatements(stmts, 0, paramIndex, locals, stateField, budget, true);
    }

    private AlgebraicVerifier.Term extractStatements(
            List<TypedExpr> stmts,
            int startIdx,
            Map<BindingId, Integer> paramIndex,
            Map<BindingId, AlgebraicVerifier.Term> locals,
            StateField stateField,
            int[] budget,
            boolean allowReturn) {
        if (startIdx >= stmts.size()) {
            return null;
        }
        for (int i = startIdx; i < stmts.size(); i++) {
            TypedExpr stmt = unwrapSingleBlock(stmts.get(i));
            boolean isLast = (i == stmts.size() - 1);
            if (stmt instanceof TypedExpr.Return ret) {
                if (!allowReturn) {
                    return null;
                }
                if (ret.value() == null) {
                    return new AlgebraicVerifier.Const(null, Type.NULL, PrimitiveKind.NONE);
                }
                return extractExpr(ret.value(), paramIndex, locals, stateField, budget);
            }
            if (stmt instanceof TypedExpr.LocalDecl def) {
                if (isLast || def.init() == null || def.binding() == null) {
                    return null;
                }
                AlgebraicVerifier.Term val =
                        extractExpr(def.init(), paramIndex, locals, stateField, budget);
                if (val == null) {
                    return null;
                }
                BindingInfo bi = ctx.tree().bindingInfo(def.binding());
                Type declType = bi != null ? bi.type() : def.type();
                if (declType != null) {
                    val =
                            widenIfNeeded(
                                    val,
                                    declType,
                                    AlgebraicVerifier.primitiveKindOf(declType),
                                    budget);
                }
                locals.put(def.binding(), val);
                continue;
            }
            if (stmt instanceof TypedExpr.Assign assign) {
                BindingId decl = assign.binding();
                if (decl == null || (!locals.containsKey(decl) && !paramIndex.containsKey(decl))) {
                    return null;
                }
                AlgebraicVerifier.Term rhs =
                        extractExpr(assign.rhs(), paramIndex, locals, stateField, budget);
                if (rhs == null) {
                    return null;
                }
                AlgebraicVerifier.Term nextVal = rhs;
                BindingInfo bi = ctx.tree().bindingInfo(decl);
                Type targetDeclType = bi != null ? bi.type() : assign.type();
                if (assign.compoundOp() != null) {
                    AlgebraicVerifier.Term cur =
                            locals.containsKey(decl)
                                    ? locals.get(decl)
                                    : paramTerm(paramIndex.get(decl), targetDeclType);
                    nextVal = buildBinaryTerm(assign.compoundOp(), cur, rhs, assign.type(), budget);
                    if (nextVal == null) {
                        return null;
                    }
                }
                if (targetDeclType != null) {
                    nextVal =
                            widenIfNeeded(
                                    nextVal,
                                    targetDeclType,
                                    AlgebraicVerifier.primitiveKindOf(targetDeclType),
                                    budget);
                }
                locals.put(decl, nextVal);
                if (isLast) {
                    return nextVal;
                }
                continue;
            }
            if (!isLast && allowReturn && stmt instanceof TypedExpr.If ifExpr) {
                AlgebraicVerifier.Term early =
                        tryExtractEarlyReturnIf(
                                ifExpr, stmts, i + 1, paramIndex, locals, stateField, budget);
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
            TypedExpr.If ifExpr,
            List<TypedExpr> outerStmts,
            int nextIdx,
            Map<BindingId, Integer> paramIndex,
            Map<BindingId, AlgebraicVerifier.Term> locals,
            StateField stateField,
            int[] budget) {
        if (ifExpr.elseBranch() != null) {
            return null;
        }
        List<TypedExpr> thenStmts = statementsOf(ifExpr.thenBranch());
        if (thenStmts.isEmpty()) {
            return null;
        }
        TypedExpr lastThen = unwrapSingleBlock(thenStmts.get(thenStmts.size() - 1));
        if (!(lastThen instanceof TypedExpr.Return)) {
            return null;
        }
        AlgebraicVerifier.Term cond =
                extractExpr(ifExpr.condition(), paramIndex, locals, stateField, budget);
        if (cond == null) {
            return null;
        }
        Map<BindingId, AlgebraicVerifier.Term> thenLocals = new HashMap<>(locals);
        AlgebraicVerifier.Term thenTerm =
                extractStatements(thenStmts, 0, paramIndex, thenLocals, stateField, budget, true);
        if (thenTerm == null) {
            return null;
        }
        Map<BindingId, AlgebraicVerifier.Term> elseLocals = new HashMap<>(locals);
        AlgebraicVerifier.Term elseTerm =
                extractStatements(
                        outerStmts, nextIdx, paramIndex, elseLocals, stateField, budget, true);
        if (elseTerm == null || !consumeNode(budget)) {
            return null;
        }
        Type resType = thenTerm.type();
        return new AlgebraicVerifier.Ite(
                cond, thenTerm, elseTerm, resType, AlgebraicVerifier.primitiveKindOf(resType));
    }

    private AlgebraicVerifier.Term extractExpr(
            TypedExpr raw,
            Map<BindingId, Integer> paramIndex,
            Map<BindingId, AlgebraicVerifier.Term> locals,
            StateField stateField,
            int[] budget) {
        if (raw == null || !consumeNode(budget)) {
            return null;
        }
        if (raw instanceof TypedExpr.Widen w) {
            AlgebraicVerifier.Term inner =
                    extractExpr(w.expr(), paramIndex, locals, stateField, budget);
            if (inner == null) {
                return null;
            }
            return widenIfNeeded(
                    inner, w.type(), AlgebraicVerifier.primitiveKindOf(w.type()), budget);
        }
        TypedExpr expr = unwrapSingleBlock(raw);
        if (expr instanceof TypedExpr.Widen w) {
            AlgebraicVerifier.Term inner =
                    extractExpr(w.expr(), paramIndex, locals, stateField, budget);
            return inner != null
                    ? widenIfNeeded(
                            inner, w.type(), AlgebraicVerifier.primitiveKindOf(w.type()), budget)
                    : null;
        }
        Type type = expr.type();
        PrimitiveKind kind = AlgebraicVerifier.primitiveKindOf(type);

        return switch (expr) {
            case TypedExpr.Block blk -> {
                Map<BindingId, AlgebraicVerifier.Term> nested = new HashMap<>(locals);
                AlgebraicVerifier.Term term =
                        extractStatements(
                                blk.statements(), 0, paramIndex, nested, stateField, budget, false);
                yield (term == null
                                || AlgebraicVerifier.mutatesOuterLocals(locals, nested, paramIndex))
                        ? null
                        : term;
            }
            case TypedExpr.Literal lit -> extractLiteral(lit, type, kind);
            case TypedExpr.VarRef vr -> {
                BindingId decl = vr.binding();
                if (decl != null) {
                    if (locals.containsKey(decl)) {
                        yield locals.get(decl);
                    }
                    Integer idx = paramIndex.get(decl);
                    if (idx != null) {
                        yield paramTerm(idx, type);
                    }
                    BindingInfo bi = ctx.tree().bindingInfo(decl);
                    if (bi != null && !bi.isReassigned() && ctx.isImmutableConstantValue(type)) {
                        yield new AlgebraicVerifier.Opaque("ext@" + decl.id(), type, kind);
                    }
                }
                yield null;
            }
            case TypedExpr.FieldRead fr -> {
                if (stateField != null
                        && stateField.fieldName().equals(fr.fieldName())
                        && stateField.matchesReceiver(fr.receiver())) {
                    yield paramTerm(stateField.stateParamIndex(), stateField.fieldType());
                }
                yield null;
            }
            case TypedExpr.UnaryOp un -> {
                AlgebraicVerifier.Term sub =
                        extractExpr(un.operand(), paramIndex, locals, stateField, budget);
                if (sub == null) {
                    yield null;
                }
                yield switch (un.op()) {
                    case NEGATE ->
                            new AlgebraicVerifier.Unary(
                                    ENode.Op.NEG,
                                    widenIfNeeded(sub, type, kind, budget),
                                    type,
                                    kind);
                    case NOT ->
                            new AlgebraicVerifier.Unary(
                                    ENode.Op.NOT, sub, Type.BOOL, PrimitiveKind.BOOL);
                    case BIT_NOT -> null;
                };
            }
            case TypedExpr.BooleanOp boolOp -> {
                AlgebraicVerifier.Term l =
                        extractExpr(boolOp.left(), paramIndex, locals, stateField, budget);
                AlgebraicVerifier.Term r =
                        extractExpr(boolOp.right(), paramIndex, locals, stateField, budget);
                if (l == null || r == null) {
                    yield null;
                }
                ENode.Op op = boolOp.isAnd() ? ENode.Op.AND : ENode.Op.OR;
                yield new AlgebraicVerifier.Binary(op, l, r, Type.BOOL, PrimitiveKind.BOOL);
            }
            case TypedExpr.BinaryOp bin -> {
                AlgebraicVerifier.Term l =
                        extractExpr(bin.left(), paramIndex, locals, stateField, budget);
                AlgebraicVerifier.Term r =
                        extractExpr(bin.right(), paramIndex, locals, stateField, budget);
                if (l == null || r == null) {
                    yield null;
                }
                yield buildBinaryTerm(bin.op(), l, r, type, budget);
            }
            case TypedExpr.TypeCast tc -> {
                AlgebraicVerifier.Term sub =
                        extractExpr(tc.expr(), paramIndex, locals, stateField, budget);
                yield sub != null ? new AlgebraicVerifier.Cast(sub, sub.type(), type, kind) : null;
            }
            case TypedExpr.If ifExpr -> extractIf(ifExpr, paramIndex, locals, stateField, budget);
            case TypedExpr.NewBabble nb ->
                    extractNewBabble(nb, paramIndex, locals, stateField, budget);
            case TypedExpr.CallJava cj ->
                    extractPureCall(
                            cj, cj.receiver(), cj.args(), paramIndex, locals, stateField, budget);
            case TypedExpr.CallBabble cb ->
                    extractPureCall(cb, null, cb.args(), paramIndex, locals, stateField, budget);
            case TypedExpr.CallMethod cm ->
                    extractPureCall(
                            cm,
                            cm.isStatic() ? null : cm.receiver(),
                            cm.args(),
                            paramIndex,
                            locals,
                            stateField,
                            budget);
            case TypedExpr.InvokeValue iv ->
                    extractInvokeValue(iv, paramIndex, locals, stateField, budget);
            default -> null;
        };
    }

    private static AlgebraicVerifier.Term extractLiteral(
            TypedExpr.Literal lit, Type type, PrimitiveKind kind) {
        return switch (lit.kind()) {
            case NULL -> new AlgebraicVerifier.Const(null, Type.NULL, PrimitiveKind.NONE);
            case BOOL -> new AlgebraicVerifier.Const(lit.value(), Type.BOOL, PrimitiveKind.BOOL);
            case BYTE, SHORT, INT -> {
                if (!(lit.value() instanceof Number n)) {
                    yield null;
                }
                if (kind == PrimitiveKind.LONG) {
                    yield new AlgebraicVerifier.Const(n.longValue(), Type.LONG, PrimitiveKind.LONG);
                }
                if (kind == PrimitiveKind.DOUBLE) {
                    yield new AlgebraicVerifier.Const(
                            n.doubleValue(), Type.DOUBLE, PrimitiveKind.DOUBLE);
                }
                if (kind == PrimitiveKind.FLOAT) {
                    yield new AlgebraicVerifier.Const(
                            n.floatValue(), Type.FLOAT, PrimitiveKind.FLOAT);
                }
                yield new AlgebraicVerifier.Const(
                        n.intValue(), type, kind == PrimitiveKind.NONE ? PrimitiveKind.INT : kind);
            }
            case LONG ->
                    lit.value() instanceof Number n
                            ? new AlgebraicVerifier.Const(
                                    n.longValue(), Type.LONG, PrimitiveKind.LONG)
                            : null;
            case FLOAT ->
                    lit.value() instanceof Number n
                            ? new AlgebraicVerifier.Const(
                                    n.floatValue(), Type.FLOAT, PrimitiveKind.FLOAT)
                            : null;
            case DOUBLE ->
                    lit.value() instanceof Number n
                            ? new AlgebraicVerifier.Const(
                                    n.doubleValue(), Type.DOUBLE, PrimitiveKind.DOUBLE)
                            : null;
            case CHAR ->
                    lit.value() instanceof Character c
                            ? new AlgebraicVerifier.Const(c, Type.CHAR, PrimitiveKind.CHAR)
                            : null;
            case STRING ->
                    lit.value() instanceof String s
                            ? new AlgebraicVerifier.Const(s, Type.STRING, PrimitiveKind.NONE)
                            : null;
        };
    }

    private AlgebraicVerifier.Term extractIf(
            TypedExpr.If ifExpr,
            Map<BindingId, Integer> paramIndex,
            Map<BindingId, AlgebraicVerifier.Term> locals,
            StateField stateField,
            int[] budget) {
        AlgebraicVerifier.Term cond =
                extractExpr(ifExpr.condition(), paramIndex, locals, stateField, budget);
        if (cond == null || ifExpr.thenBranch() == null) {
            return null;
        }
        Map<BindingId, AlgebraicVerifier.Term> thenLocals = new HashMap<>(locals);
        AlgebraicVerifier.Term thenTerm =
                extractStatements(
                        statementsOf(ifExpr.thenBranch()),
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
        if (ifExpr.elseBranch() instanceof TypedExpr.If nestedIf) {
            elseTerm = extractIf(nestedIf, paramIndex, locals, stateField, budget);
        } else if (ifExpr.elseBranch() != null) {
            Map<BindingId, AlgebraicVerifier.Term> elseLocals = new HashMap<>(locals);
            elseTerm =
                    extractStatements(
                            statementsOf(ifExpr.elseBranch()),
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
        Type resType = ifExpr.type();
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

    private AlgebraicVerifier.Term extractNewBabble(
            TypedExpr.NewBabble nb,
            Map<BindingId, Integer> paramIndex,
            Map<BindingId, AlgebraicVerifier.Term> locals,
            StateField stateField,
            int[] budget) {
        if (nb.typeNode() == null || nb.typeNode().isInterface() || hasNamedOrSpread(nb.args())) {
            return null;
        }
        List<AlgebraicVerifier.Term> args =
                extractArgTerms(nb.args(), paramIndex, locals, stateField, budget);
        if (args == null) {
            return null;
        }
        EffectChecker.CallableSummary cs = ctx.constructorSummary(nb.typeNode(), nb.ctorIndex());
        boolean inj =
                nb.isRecord()
                        && nb.ctorIndex() == 0
                        && cs != null
                        && cs.effects().isPure()
                        && cs.effects().isDeterministic()
                        && !nb.typeNode().parameters.isEmpty();
        return new AlgebraicVerifier.Ctor(
                "babble:ctor@" + nb.typeNode().id() + "#" + nb.ctorIndex(), args, inj, nb.type());
    }

    private AlgebraicVerifier.Term extractInvokeValue(
            TypedExpr.InvokeValue iv,
            Map<BindingId, Integer> paramIndex,
            Map<BindingId, AlgebraicVerifier.Term> locals,
            StateField stateField,
            int[] budget) {
        if (hasNamedOrSpread(iv.args())) {
            return null;
        }
        if (iv.calleeExpr() instanceof TypedExpr.CoreTypeRef ctr
                && ctr.refKind() == TypedExpr.CoreRefKind.SCALAR
                && iv.args().size() == 1) {
            AlgebraicVerifier.Term arg =
                    extractExpr(iv.args().get(0).expr(), paramIndex, locals, stateField, budget);
            return arg != null
                    ? new AlgebraicVerifier.Cast(
                            arg,
                            arg.type(),
                            iv.type(),
                            AlgebraicVerifier.primitiveKindOf(iv.type()))
                    : null;
        }
        return extractPureCall(iv, null, iv.args(), paramIndex, locals, stateField, budget);
    }

    private AlgebraicVerifier.Term extractPureCall(
            TypedExpr call,
            TypedExpr receiver,
            List<TypedExpr.CallArg> callArgs,
            Map<BindingId, Integer> paramIndex,
            Map<BindingId, AlgebraicVerifier.Term> locals,
            StateField stateField,
            int[] budget) {
        if (hasNamedOrSpread(callArgs)) {
            return null;
        }
        EffectSet fx = calleeIntrinsicOrResolvedEffects(call);
        if (fx == null || !fx.isPure() || !fx.isDeterministic()) {
            return null;
        }
        String symbol = callSymbol(call, callArgs.size());
        if (symbol == null) {
            return null;
        }
        List<AlgebraicVerifier.Term> allArgs = new ArrayList<>(callArgs.size() + 1);
        boolean hasReceiver = false;
        if (receiver != null) {
            Type recvType = receiver.type();
            if (!(recvType instanceof Type.JavaClassValue
                    || recvType instanceof Type.ClassValue
                    || recvType instanceof Type.Module
                    || recvType instanceof Type.JavaPackage)) {
                AlgebraicVerifier.Term recvTerm =
                        extractExpr(receiver, paramIndex, locals, stateField, budget);
                if (recvTerm == null) {
                    return null;
                }
                allArgs.add(recvTerm);
                hasReceiver = true;
            }
        }
        List<AlgebraicVerifier.Term> explicitArgs =
                extractArgTerms(callArgs, paramIndex, locals, stateField, budget);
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
                symbol,
                List.copyOf(allArgs),
                fx,
                props,
                call.type(),
                AlgebraicVerifier.primitiveKindOf(call.type()),
                hasReceiver);
    }

    private List<AlgebraicVerifier.Term> extractArgTerms(
            List<TypedExpr.CallArg> argParams,
            Map<BindingId, Integer> paramIndex,
            Map<BindingId, AlgebraicVerifier.Term> locals,
            StateField stateField,
            int[] budget) {
        List<AlgebraicVerifier.Term> out = new ArrayList<>(argParams.size());
        for (TypedExpr.CallArg ap : argParams) {
            AlgebraicVerifier.Term t =
                    extractExpr(ap.expr(), paramIndex, locals, stateField, budget);
            if (t == null) {
                return null;
            }
            out.add(t);
        }
        return out;
    }

    private static boolean hasNamedOrSpread(List<TypedExpr.CallArg> args) {
        for (TypedExpr.CallArg a : args) {
            if (a.namedParam() != null || a.isSpread()) {
                return true;
            }
        }
        return false;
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
                yield Type.isNumericScalar(resType)
                        ? new AlgebraicVerifier.Binary(
                                ENode.Op.ADD,
                                widenIfNeeded(l, resType, resKind, budget),
                                widenIfNeeded(r, resType, resKind, budget),
                                resType,
                                resKind)
                        : null;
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
        consumeNode(budget);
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
            TypedExpr body,
            List<TypedParam> paramDecls,
            List<Type.Parameter> params,
            boolean[] mutParams,
            boolean mutThis) {
        List<TypedExpr> stmts = statementsOf(body);
        if (stmts.isEmpty()) {
            return null;
        }
        Map<BindingId, Integer> paramIndex = new HashMap<>();
        List<PrimitiveKind> paramKinds = new ArrayList<>(params.size());
        for (int i = 0; i < paramDecls.size(); i++) {
            if (paramDecls.get(i).binding() != null) {
                paramIndex.put(paramDecls.get(i).binding(), i);
            }
            paramKinds.add(
                    i < params.size()
                            ? AlgebraicVerifier.primitiveKindOf(params.get(i).type())
                            : PrimitiveKind.NONE);
        }
        Map<BindingId, AlgebraicVerifier.Term> locals = new HashMap<>();
        int[] budget = {MAX_TERM_NODES};

        int n = stmts.size();
        for (int i = 0; i < n - 1; i++) {
            TypedExpr s = unwrapSingleBlock(stmts.get(i));
            if (s instanceof TypedExpr.LocalDecl def
                    && def.init() != null
                    && def.binding() != null) {
                AlgebraicVerifier.Term val =
                        extractExpr(def.init(), paramIndex, locals, null, budget);
                if (val == null) {
                    return null;
                }
                locals.put(def.binding(), val);
                continue;
            }
            return null;
        }

        TypedExpr last = unwrapSingleBlock(stmts.get(n - 1));
        if (last instanceof TypedExpr.Return ret && ret.value() != null) {
            last = unwrapSingleBlock(ret.value());
        }
        if (last instanceof TypedExpr.CallJava
                || last instanceof TypedExpr.CallBabble
                || last instanceof TypedExpr.CallMethod
                || last instanceof TypedExpr.InvokeValue) {
            return extractForwardMutCall(
                    last, paramDecls, mutParams, mutThis, paramIndex, locals, budget);
        }
        if (last instanceof TypedExpr.FieldWrite fw) {
            TypedExpr recv = unwrapSingleBlock(fw.receiver());
            int targetIdx = -1;
            BindingId targetParam = null;
            if (mutThis && recv instanceof TypedExpr.ThisRef) {
                targetIdx = -1;
            } else if (recv instanceof TypedExpr.VarRef vr
                    && vr.binding() != null
                    && paramIndex.containsKey(vr.binding())) {
                int idx = paramIndex.get(vr.binding());
                if (idx < 0 || idx >= mutParams.length || !mutParams[idx]) {
                    return null;
                }
                targetIdx = idx;
                targetParam = vr.binding();
            } else {
                return null;
            }
            Type fieldType = fw.type();
            PrimitiveKind fieldKind = AlgebraicVerifier.primitiveKindOf(fieldType);
            int stateIdx = paramDecls.size();
            StateField sf = new StateField(targetParam, fw.fieldName(), stateIdx, fieldType);

            AlgebraicVerifier.Term rhs = extractExpr(fw.rhs(), paramIndex, locals, sf, budget);
            if (rhs == null) {
                return null;
            }
            AlgebraicVerifier.Term nextState;
            if (fw.compoundOp() == null) {
                nextState = rhs;
            } else {
                AlgebraicVerifier.Term curState = paramTerm(stateIdx, fieldType);
                nextState = buildBinaryTerm(fw.compoundOp(), curState, rhs, fieldType, budget);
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
            TypedExpr call,
            List<TypedParam> paramDecls,
            boolean[] mutParams,
            boolean mutThis,
            Map<BindingId, Integer> paramIndex,
            Map<BindingId, AlgebraicVerifier.Term> locals,
            int[] budget) {
        EffectSet calleeFx = calleeIntrinsicOrResolvedEffects(call);
        if (calleeFx == null
                || (!calleeFx.has(Effect.IDEMPOTENT) && !calleeFx.has(Effect.COMMUTATIVE))) {
            return null;
        }
        List<TypedExpr.CallArg> callArgs = callArgsOf(call);
        if (hasNamedOrSpread(callArgs)) {
            return null;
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
        TypedExpr receiver = callReceiverOf(call);
        int targetArgIdx = -1;
        if (receiver != null) {
            TypedExpr recv = unwrapSingleBlock(receiver);
            if (mutThis) {
                if (!(recv instanceof TypedExpr.ThisRef)) {
                    return null;
                }
            } else if (mutParamIdx >= 0) {
                BindingId expected = paramDecls.get(mutParamIdx).binding();
                if (!(recv instanceof TypedExpr.VarRef vr
                        && expected != null
                        && expected.equals(vr.binding()))) {
                    return null;
                }
            } else {
                return null;
            }
        } else {
            if (mutThis || mutParamIdx < 0) {
                return null;
            }
            BindingId expected = paramDecls.get(mutParamIdx).binding();
            for (int i = 0; i < callArgs.size(); i++) {
                TypedExpr ae = unwrapSingleBlock(callArgs.get(i).expr());
                if (ae instanceof TypedExpr.VarRef vr
                        && expected != null
                        && expected.equals(vr.binding())) {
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
                    extractExpr(callArgs.get(i).expr(), paramIndex, locals, null, budget);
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
            case AlgebraicVerifier.Const ignored -> false;
            case AlgebraicVerifier.Opaque ignored -> false;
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

    // ---------------------------------------------------------------- callee resolution

    private String callSymbol(TypedExpr call, int argCount) {
        if (call instanceof TypedExpr.CallJava cj) {
            Method rm = cj.member().method();
            if (rm != null) {
                return "java:"
                        + rm.getDeclaringClass().getName()
                        + "."
                        + rm.getName()
                        + ":"
                        + rm.getParameterCount();
            }
            return "java:"
                    + cj.member().owner().getName()
                    + "."
                    + cj.member().name()
                    + ":"
                    + argCount;
        }
        if (call instanceof TypedExpr.CallBabble cb && cb.targetCallableId() > 0) {
            TypedCallable target = ctx.tree().callable(cb.targetCallableId());
            if (target != null && (!target.capturedBindings().isEmpty() || target.hasThis())) {
                return null;
            }
            return "babble:fn@" + cb.targetCallableId();
        }
        if (call instanceof TypedExpr.CallMethod cm && cm.targetCallableId() > 0) {
            return "babble:fn@" + cm.targetCallableId();
        }
        if (call instanceof TypedExpr.InvokeValue iv) {
            Type calleeType = iv.calleeExpr().type();
            if (calleeType instanceof Type.JavaMethod jm) {
                return "java:" + jm.owner().getName() + "." + jm.name() + ":" + argCount;
            }
            if (calleeType instanceof Type.Function fn) {
                int cid = ctx.callableIdOf(fn);
                if (cid > 0) {
                    TypedCallable target = ctx.tree().callable(cid);
                    if (target != null
                            && (!target.capturedBindings().isEmpty() || target.hasThis())) {
                        return null;
                    }
                    return "babble:fn@" + cid;
                }
            }
            TypedExpr ce = unwrapSingleBlock(iv.calleeExpr());
            if (ce instanceof TypedExpr.VarRef vr && vr.binding() != null) {
                BindingInfo bi = ctx.tree().bindingInfo(vr.binding());
                if (bi != null && !bi.isReassigned()) {
                    return "babble:decl@" + vr.binding().id();
                }
            }
        }
        return null;
    }

    EffectSet calleeIntrinsicOrResolvedEffects(TypedExpr call) {
        if (call == null) {
            return null;
        }
        if (call instanceof TypedExpr.CallJava cj) {
            Method rm = cj.member().method();
            if (rm != null) {
                return ctx.javaResolver()
                        .resolveJavaMethodProfile(rm.getDeclaringClass(), rm.getName(), rm)
                        .effects();
            }
            Constructor<?> rc = cj.member().constructor();
            if (rc != null) {
                return ctx.javaResolver()
                        .resolveJavaConstructorProfile(rc.getDeclaringClass(), rc)
                        .effects();
            }
            return ctx.javaResolver()
                    .resolveJavaMethodProfile(cj.member().owner(), cj.member().name(), null)
                    .effects();
        }
        if (call instanceof TypedExpr.CallBabble cb && cb.targetCallableId() > 0) {
            EffectChecker.CallableSummary s = ctx.summaryOf(cb.targetCallableId());
            if (s != null) {
                return s.effects();
            }
            if (cb.calleeExpr() != null && cb.calleeExpr().type() instanceof Type.Function fn) {
                return fn.effects();
            }
        }
        if (call instanceof TypedExpr.CallMethod cm && cm.targetCallableId() > 0) {
            EffectChecker.CallableSummary s = ctx.summaryOf(cm.targetCallableId());
            if (s != null) {
                return s.effects();
            }
        }
        if (call instanceof TypedExpr.InvokeValue iv) {
            Type callee = iv.calleeExpr().type();
            if (callee instanceof Type.JavaMethod jm) {
                return ctx.javaResolver()
                        .resolveJavaMethodProfile(jm.owner(), jm.name(), null)
                        .effects();
            }
            if (callee instanceof Type.JavaClassValue jcv) {
                return ctx.javaResolver().resolveJavaConstructorProfile(jcv.type(), null).effects();
            }
            if (callee instanceof Type.Function fn) {
                int cid = ctx.callableIdOf(fn);
                if (cid > 0) {
                    EffectChecker.CallableSummary s = ctx.summaryOf(cid);
                    if (s != null) {
                        return s.effects();
                    }
                }
                return fn.effects();
            }
        }
        return null;
    }

    private static List<TypedExpr.CallArg> callArgsOf(TypedExpr call) {
        return switch (call) {
            case TypedExpr.CallJava cj -> cj.args();
            case TypedExpr.CallBabble cb -> cb.args();
            case TypedExpr.CallMethod cm -> cm.args();
            case TypedExpr.InvokeValue iv -> iv.args();
            default -> List.of();
        };
    }

    private static TypedExpr callReceiverOf(TypedExpr call) {
        return switch (call) {
            case TypedExpr.CallJava cj -> cj.receiver();
            case TypedExpr.CallMethod cm -> cm.isStatic() ? null : cm.receiver();
            default -> null;
        };
    }

    private static List<TypedExpr> statementsOf(TypedExpr expr) {
        if (expr == null) {
            return List.of();
        }
        if (expr instanceof TypedExpr.Block blk) {
            return blk.statements();
        }
        return List.of(expr);
    }

    private static TypedExpr unwrapSingleBlock(TypedExpr expr) {
        TypedExpr cur = expr;
        while (cur instanceof TypedExpr.Block blk && blk.statements().size() == 1) {
            cur = blk.statements().get(0);
        }
        return cur;
    }
}
