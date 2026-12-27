package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.TupleElem;
import org.babblelang.analysis.model.TupleType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.types.ConstraintStore;
import org.babblelang.analysis.types.TuplePackAlgebra;
import org.babblelang.analysis.types.TypeAlgebra;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstText;
import org.babblelang.ast.AstType;
import org.babblelang.effects.Effect;
import org.babblelang.parser.NumericLiterals;

/**
 * Type checking for {@code tuple(...)} literals, {@code t.get(i)} literal narrowing, {@code
 * t.size()} / {@code Iterable} / {@code Comparable} members, {@code f(...t)} tuple spreads, and
 * calls to {@code packRest} functions ({@code BIP059-D1}, {@code BIP059-D4}–{@code D8}, {@code
 * BIP015-I4}).
 */
final class TupleTypeChecker {
    static final EffectSet TUPLE_SIZE_EFFECTS = OperatorTypes.PURE_DET_NOTHROW;
    static final EffectSet TUPLE_GET_EFFECTS =
            EffectSet.ofInferred(
                    EnumSet.of(
                            Effect.PURE, Effect.HERMETIC, Effect.DETERMINISTIC, Effect.THREADSAFE),
                    false,
                    false,
                    false,
                    true);
    static final EffectSet TUPLE_ITER_EFFECTS =
            EffectSet.ofInferred(
                    EnumSet.of(
                            Effect.PURE, Effect.HERMETIC, Effect.DETERMINISTIC, Effect.THREADSAFE),
                    false,
                    false,
                    false,
                    true);
    static final EffectSet TUPLE_PROTOCOL_EFFECTS =
            EffectSet.ofInferred(
                    EnumSet.of(
                            Effect.PURE, Effect.HERMETIC, Effect.DETERMINISTIC, Effect.THREADSAFE),
                    false,
                    false,
                    false,
                    true);

    private TupleTypeChecker() {}

    /** Resolves {@code tuple of (...)} in expression position ({@link AstExpr.TypeApply}). */
    static Type applyTypesForTuple(TypeChecker checker, AstExpr.TypeApply ctx) {
        AstType.TypeArgs ta = ctx.typeArgs();
        ScopeNode scope = checker.scopeOf(ctx);
        if (!ta.parenthesized()
                && ta.args().size() == 1
                && ta.args().getFirst() instanceof AstType.TypeArg.TypeOrDimRef ref) {
            Type elem =
                    checker.annotator.annotation(
                            ScopeAnalysis.stripCapPrefix(ref.type()), scope, false);
            if (elem == Type.ERROR) {
                return Type.ERROR;
            }
            List<Capability> caps = checker.annotator.resolveTypeArgumentCapabilities(ta, scope);
            Capability cap =
                    checker.isDeeplyImmutable(elem) ? Capability.CONST_SHARED : caps.getFirst();
            return new Type.CoreCollection(
                    "tuple", List.of(new TupleType(List.of(new TupleElem(elem, cap, false)))));
        }
        List<AstType.TypeArg> typeArgs = ta.args();
        if (typeArgs.isEmpty()) {
            return new Type.CoreCollection("tuple", List.of(TupleType.EMPTY));
        }
        List<TupleElem> elems = new ArrayList<>(typeArgs.size());
        List<Capability> caps = checker.annotator.resolveTypeArgumentCapabilities(ta, scope);
        for (int i = 0; i < typeArgs.size(); i++) {
            AstType.TypeArg arg = typeArgs.get(i);
            AstType argType = ScopeAnalysis.typeArgType(arg);
            if (argType == null) {
                checker.warn("Expected type argument for tuple, got dimension expression", arg);
                return Type.ERROR;
            }
            Type resolved = checker.annotator.annotation(argType, scope, false);
            if (resolved == Type.ERROR) {
                return Type.ERROR;
            }
            Capability cap =
                    checker.isDeeplyImmutable(resolved) ? Capability.CONST_SHARED : caps.get(i);
            if (ScopeAnalysis.isTypeArgPack(arg)) {
                if (resolved instanceof TypeVar tv && tv.isVariadic()) {
                    elems.add(new TupleElem(tv, cap, true));
                } else if (resolved instanceof TupleType inner) {
                    for (TupleElem ie : inner.elements()) {
                        Capability mergedCap =
                                cap == Capability.CONST_SHARED
                                        ? ie.capability()
                                        : (checker.isDeeplyImmutable(ie.type())
                                                ? Capability.CONST_SHARED
                                                : cap);
                        elems.add(new TupleElem(ie.type(), mergedCap, ie.spread()));
                    }
                } else {
                    checker.warn(
                            "Type error: pack expansion ... requires a variadic type parameter or tuple type, got "
                                    + resolved,
                            arg);
                    return Type.ERROR;
                }
            } else {
                elems.add(new TupleElem(resolved, cap, false));
            }
        }
        return new Type.CoreCollection("tuple", List.of(new TupleType(elems)));
    }

    /** Types {@code tuple(...)} and {@code tuple of (...) (...)}. */
    static Type checkTupleCall(
            TypeChecker checker, TupleType explicitType, AstExpr.Call ctx, Type expected) {
        List<AstExpr.CallArg> args = ctx.args();
        for (AstExpr.CallArg arg : args) {
            String name = arg.label();
            if (name != null) {
                for (AstExpr.CallArg a : args) {
                    checker.synth(a.value());
                }
                checker.warn("No such parameter: " + name, ctx);
                return Type.ERROR;
            }
        }
        TupleType targetTuple =
                explicitType != null ? explicitType : extractExpectedTuple(expected);
        List<TupleElem> inferred = new ArrayList<>(args.size());
        boolean sawError = false;
        boolean sawSpread = false;
        int outSlot = 0;
        for (AstExpr.CallArg arg : args) {
            if (arg.spread()) {
                sawSpread = true;
                Type actual = checker.check(arg.value(), null);
                if (actual == Type.NOTHING) {
                    return Type.NOTHING;
                }
                if (actual == Type.ERROR) {
                    sawError = true;
                    continue;
                }
                if (actual instanceof TupleType inner) {
                    inferred.addAll(inner.elements());
                    outSlot = inner.isConcrete() ? outSlot + inner.size() : -1;
                } else {
                    checker.warn(
                            "Type error: tuple spread ... requires a tuple, got " + actual,
                            arg.value());
                    sawError = true;
                }
            } else {
                Type expElem = null;
                Capability expCap = Capability.CONST_SHARED;
                if (targetTuple != null
                        && outSlot >= 0
                        && outSlot < targetTuple.fixedPrefixCount()) {
                    TupleElem te = targetTuple.elements().get(outSlot);
                    expElem = te.type();
                    expCap = te.capability();
                }
                Type actual = checker.check(arg.value(), expElem);
                if (actual == Type.NOTHING) {
                    return Type.NOTHING;
                }
                if (actual == Type.ERROR) {
                    sawError = true;
                } else {
                    if (explicitType != null && expElem != null) {
                        checker.subsumes(arg.value(), actual, expElem);
                        checker.callableTyper.coerceSam(arg.value(), actual, expElem);
                    }
                    Type elemType = (explicitType != null && expElem != null) ? expElem : actual;
                    Capability cap =
                            checker.isDeeplyImmutable(elemType)
                                    ? Capability.CONST_SHARED
                                    : (expCap.isBorrowed() ? Capability.CONST_SHARED : expCap);
                    inferred.add(new TupleElem(elemType, cap, false));
                }
                if (outSlot >= 0) {
                    outSlot++;
                }
            }
        }
        if (sawError) {
            return Type.ERROR;
        }
        TupleType built = new TupleType(inferred);
        if (explicitType != null) {
            if (explicitType.isConcrete() && built.isConcrete()) {
                if (built.size() != explicitType.size()) {
                    checker.warn(
                            "Too "
                                    + (built.size() > explicitType.size() ? "many" : "few")
                                    + " tuple elements: expected "
                                    + explicitType.size()
                                    + ", got "
                                    + built.size(),
                            ctx);
                    return Type.ERROR;
                }
                if (sawSpread && !checker.algebra.assignable(built, explicitType)) {
                    checker.warn("Type error: expected " + explicitType + ", got " + built, ctx);
                    return Type.ERROR;
                }
            } else if (!checker.algebra.assignable(built, explicitType)) {
                checker.warn("Type error: expected " + explicitType + ", got " + built, ctx);
                return Type.ERROR;
            }
            return explicitType;
        }
        return built;
    }

    private static TupleType extractExpectedTuple(Type expected) {
        if (expected == null || expected == Type.ERROR) {
            return null;
        }
        Type base = Type.withoutNull(expected);
        if (base instanceof TupleType tup) {
            return tup;
        }
        if (base instanceof Type.Union u) {
            TupleType only = null;
            for (Type m : u.members()) {
                if (m instanceof TupleType t) {
                    if (only != null) {
                        return null;
                    }
                    only = t;
                }
            }
            return only;
        }
        return null;
    }

    /** Member lookup on a {@link TupleType} ({@code BIP059-D1}, {@code BIP059-D7}). */
    static Type tupleMember(TypeChecker checker, TupleType tup, String name, AstNode at) {
        switch (name) {
            case "size":
                return new FunctionType(List.of(), Type.INT, TUPLE_SIZE_EFFECTS);
            case "get":
                return new FunctionType(
                        List.of(new CallableParam("index", Type.INT, false, false, true, false)),
                        tup.elementUnion(),
                        TUPLE_GET_EFFECTS);
            case "iterator":
                {
                    Type elem = tup.elementUnion();
                    Capability cap = TuplePackAlgebra.elementUnionCap(tup);
                    Type iterType =
                            new JavaInstanceType(
                                    java.util.Iterator.class, List.of(elem), List.of(cap));
                    return new FunctionType(
                            List.of(),
                            List.of(),
                            iterType,
                            Capability.MUT_BORROWED,
                            TUPLE_ITER_EFFECTS,
                            Set.of(),
                            Set.of());
                }
            case "equals":
                return new FunctionType(
                        List.of(
                                new CallableParam(
                                        "other", Type.NULLABLE_ANY, false, false, true, false)),
                        Type.BOOL,
                        TUPLE_PROTOCOL_EFFECTS);
            case "hashCode":
                return new FunctionType(List.of(), Type.INT, TUPLE_PROTOCOL_EFFECTS);
            case "toString":
                return new FunctionType(List.of(), Type.STRING, TUPLE_PROTOCOL_EFFECTS);
            case "compareTo":
                if (TuplePackAlgebra.isComparableTuple(checker.algebra, tup)) {
                    return new FunctionType(
                            List.of(new CallableParam("other", tup, false, false, true, false)),
                            Type.INT,
                            TUPLE_PROTOCOL_EFFECTS);
                }
                checker.warn("No such name in " + tup + ": compareTo", at);
                return Type.ERROR;
            default:
                checker.warn("No such name in " + tup + ": " + name, at);
                return Type.ERROR;
        }
    }

    /**
     * Specialized call typing for direct {@code t.get(i)} on a {@link TupleType} ({@code
     * BIP059-D1}): compile-time empty check, literal bounds check, and literal-index narrowing.
     * Returns {@code null} if {@code ctx} is not a direct tuple {@code .get(...)} call.
     */
    static Type tryCheckDirectTupleGet(TypeChecker checker, AstExpr.Call ctx) {
        if (!(ctx.callee() instanceof AstExpr.Select sel) || !"get".equals(sel.member())) {
            return null;
        }
        Type recvType = checker.walk.types.get(sel.target());
        if (recvType == null) {
            return null;
        }
        boolean safe = sel.safe();
        Type baseRecv = safe ? Type.withoutNull(recvType) : recvType;
        if (!(baseRecv instanceof TupleType tup)) {
            return null;
        }
        List<AstExpr.CallArg> args = ctx.args();
        if (args.size() != 1 || args.getFirst().label() != null || args.getFirst().spread()) {
            return null;
        }
        AstExpr idxExpr = args.getFirst().value();
        Type idxType = checker.check(idxExpr, Type.INT);
        if (idxType == Type.NOTHING) {
            return Type.NOTHING;
        }
        if (idxType != Type.ERROR) {
            checker.subsumes(idxExpr, idxType, Type.INT);
        }
        if (tup.elements().isEmpty()) {
            checker.warn("Cannot index empty tuple of ()", ctx);
            return Type.ERROR;
        }
        Integer lit = constantIntLiteral(idxExpr);
        Type result;
        if (lit != null) {
            if (lit < 0 || (tup.isConcrete() && lit >= tup.size())) {
                checker.warn("Tuple index " + lit + " out of bounds for " + tup, ctx);
                return Type.ERROR;
            }
            if (lit < tup.fixedPrefixCount()) {
                result = tup.elements().get(lit).type();
            } else {
                result = tup.elementUnion();
            }
        } else {
            result = tup.elementUnion();
        }
        return safe && !Type.isUnresolved(result) ? Type.nullable(result) : result;
    }

    /** Extracts a compile-time constant integer literal (including unary {@code -N}), or null. */
    static Integer constantIntLiteral(AstExpr expr) {
        if (expr instanceof AstExpr.IntLit ic) {
            try {
                return NumericLiterals.parseInt(ic.rawText(), false);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        if (expr instanceof AstExpr.Negate nc && nc.operand() instanceof AstExpr.IntLit ic) {
            try {
                return NumericLiterals.parseInt(ic.rawText(), true);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    /** A logical positional argument produced by expanding concrete or symbolic tuple spreads. */
    private record LogicalArg(
            int astArgIndex,
            AstExpr expr,
            Type type,
            boolean fromTupleSpread,
            boolean packSpread) {}

    /**
     * Handles {@link CallSolver#bind} when the callee has a {@code packRest} parameter or the call
     * contains a {@code ...t} tuple spread. Returns {@code true} if handled, {@code false} to fall
     * back to standard {@link CallSolver#bind}.
     */
    static boolean tryBindWithTupleSpreadOrPack(
            TypeChecker checker,
            CallSolver solver,
            List<CallableParam> parameters,
            List<? extends AstNode> declarations,
            List<AstExpr.CallArg> arguments,
            AstNode ctx,
            boolean frozenBorrowSafe,
            Set<Integer> forwardedEffectParams) {
        int packIdx = -1;
        int restIdx = -1;
        for (int i = 0; i < parameters.size(); i++) {
            if (parameters.get(i).packRest()) {
                packIdx = i;
            } else if (parameters.get(i).rest()) {
                restIdx = i;
            }
        }
        boolean hasSpread = false;
        for (AstExpr.CallArg arg : arguments) {
            if (arg.spread()) {
                hasSpread = true;
                break;
            }
        }
        if (packIdx < 0 && !hasSpread) {
            return false;
        }
        // Peek spread argument types to see whether any spread is a TupleType.
        boolean hasTupleSpread = false;
        Type[] spreadTypes = new Type[arguments.size()];
        for (int i = 0; i < arguments.size(); i++) {
            AstExpr.CallArg arg = arguments.get(i);
            if (arg.spread()) {
                Type t = checker.walk.types.get(arg.value());
                if (t == null) {
                    t = checker.check(arg.value(), null);
                }
                spreadTypes[i] = t;
                if (t instanceof TupleType) {
                    hasTupleSpread = true;
                }
            }
        }
        if (packIdx < 0 && !hasTupleSpread) {
            return false;
        }
        // Preserve BIP021 single-param sequence spread (`fn (xs: list of int)` called with `...t`)
        // when the tuple arity differs from 1.
        if (packIdx < 0
                && restIdx < 0
                && parameters.size() == 1
                && arguments.size() == 1
                && arguments.getFirst().spread()
                && spreadTypes[0] instanceof TupleType tup
                && (!tup.isConcrete() || tup.size() != 1)
                && solver.sequenceTargetElement(parameters.getFirst().type()) != null) {
            return false;
        }

        // Split arguments into positional (possibly with tuple spreads) and trailing named args.
        List<LogicalArg> positional = new ArrayList<>();
        Map<String, Integer> namedArgs = new HashMap<>();
        boolean sawNamed = false;
        for (int i = 0; i < arguments.size(); i++) {
            AstExpr.CallArg arg = arguments.get(i);
            String name = arg.label();
            if (name != null) {
                sawNamed = true;
                if (arg.spread()) {
                    checker.warn("Spread argument cannot be named: " + name, arg);
                    continue;
                }
                if (namedArgs.put(name, i) != null) {
                    checker.warn("Parameter given twice: " + name, ctx);
                }
                continue;
            }
            if (sawNamed) {
                checker.warn(
                        "Named argument out of position: "
                                + (arg.spread() ? "..." : "")
                                + AstText.compact(arg.value()),
                        ctx);
                checker.synth(arg.value());
                continue;
            }
            if (arg.spread()) {
                Type st = spreadTypes[i];
                if (st instanceof TupleType tup) {
                    for (TupleElem elem : tup.elements()) {
                        positional.add(
                                new LogicalArg(i, arg.value(), elem.type(), true, elem.spread()));
                    }
                } else {
                    if (packIdx >= 0) {
                        checker.warn(
                                "Type error: expected tuple for pack spread, got " + st,
                                arg.value());
                    } else {
                        // Homogeneous spread alongside a tuple spread in a rest call: pass through
                        positional.add(new LogicalArg(i, arg.value(), st, false, false));
                    }
                }
            } else {
                positional.add(new LogicalArg(i, arg.value(), null, false, false));
            }
        }

        if (packIdx >= 0) {
            bindIntoPackRest(
                    checker,
                    solver,
                    parameters,
                    declarations,
                    packIdx,
                    positional,
                    namedArgs,
                    arguments,
                    ctx,
                    frozenBorrowSafe,
                    forwardedEffectParams);
            return true;
        }
        bindConcreteTupleSpread(
                checker,
                solver,
                parameters,
                declarations,
                restIdx,
                positional,
                namedArgs,
                arguments,
                ctx,
                frozenBorrowSafe,
                forwardedEffectParams);
        return true;
    }

    private static void bindIntoPackRest(
            TypeChecker checker,
            CallSolver solver,
            List<CallableParam> parameters,
            List<? extends AstNode> declarations,
            int packIdx,
            List<LogicalArg> positional,
            Map<String, Integer> namedArgs,
            List<AstExpr.CallArg> arguments,
            AstNode ctx,
            boolean frozenBorrowSafe,
            Set<Integer> forwardedEffectParams) {
        if (!namedArgs.isEmpty()) {
            for (Map.Entry<String, Integer> e : namedArgs.entrySet()) {
                checker.synth(arguments.get(e.getValue()).value());
                checker.warn("No such parameter: " + e.getKey(), ctx);
            }
        }
        int posCursor = 0;
        for (int p = 0; p < packIdx; p++) {
            CallableParam param = parameters.get(p);
            if (posCursor >= positional.size()) {
                if (!param.optional()) {
                    checker.warn("Missing parameter: " + param.name(), ctx);
                }
                continue;
            }
            LogicalArg la = positional.get(posCursor);
            if (la.packSpread()) {
                checker.warn("Missing parameter: " + param.name(), ctx);
                break;
            }
            posCursor++;
            Type expectedParam = relaxedCallback(param.type(), p, forwardedEffectParams);
            Type actual =
                    la.fromTupleSpread() ? la.type() : checker.check(la.expr(), expectedParam);
            AstNode decl =
                    declarations != null && p < declarations.size() ? declarations.get(p) : null;
            solver.bindArgument(
                    la.fromTupleSpread() ? null : decl,
                    actual,
                    expectedParam,
                    frozenBorrowSafe && !param.mut(),
                    la.expr());
        }
        CallableParam packParam = parameters.get(packIdx);
        List<TupleElem> tailElems = new ArrayList<>();
        for (int i = posCursor; i < positional.size(); i++) {
            LogicalArg la = positional.get(i);
            Type t = la.fromTupleSpread() ? la.type() : checker.check(la.expr(), null);
            tailElems.add(new TupleElem(t, Capability.CONST_SHARED, la.packSpread()));
        }
        TupleType actualTail = new TupleType(tailElems);
        Type expectedPackTuple =
                new TupleType(
                        List.of(new TupleElem(packParam.type(), Capability.CONST_SHARED, true)));
        if (!checker.algebra.relate(
                actualTail,
                expectedPackTuple,
                TypeAlgebra.RelateMode.ASSIGNABLE,
                null,
                frozenBorrowSafe && !packParam.mut(),
                false)) {
            checker.warn("Type error: expected " + expectedPackTuple + ", got " + actualTail, ctx);
        }
    }

    private static void bindConcreteTupleSpread(
            TypeChecker checker,
            CallSolver solver,
            List<CallableParam> parameters,
            List<? extends AstNode> declarations,
            int restIdx,
            List<LogicalArg> positional,
            Map<String, Integer> namedArgs,
            List<AstExpr.CallArg> arguments,
            AstNode ctx,
            boolean frozenBorrowSafe,
            Set<Integer> forwardedEffectParams) {
        for (LogicalArg la : positional) {
            if (la.packSpread()) {
                checker.warn(
                        "Type error: cannot spread variadic tuple into fixed-arity function",
                        la.expr());
                return;
            }
        }
        int kwStart = parameters.size();
        for (int i = 0; i < parameters.size(); i++) {
            if (parameters.get(i).keywordOnly()) {
                kwStart = i;
                break;
            }
        }
        int maxPositional = restIdx >= 0 ? Integer.MAX_VALUE : kwStart;
        boolean bindingError = false;
        if (positional.size() > maxPositional) {
            checker.warn(
                    "Too many parameters: "
                            + maxPositional
                            + " declared, "
                            + positional.size()
                            + " given",
                    ctx);
            bindingError = true;
        }
        boolean[] boundParam = new boolean[parameters.size()];
        for (int i = 0; i < positional.size(); i++) {
            LogicalArg la = positional.get(i);
            int pIdx = (restIdx >= 0 && i >= restIdx) ? restIdx : i;
            if (pIdx >= parameters.size() || (restIdx < 0 && pIdx >= kwStart)) {
                if (!la.fromTupleSpread()) {
                    checker.synth(la.expr());
                }
                continue;
            }
            boundParam[pIdx] = true;
            CallableParam param = parameters.get(pIdx);
            Type expectedParam = relaxedCallback(param.type(), pIdx, forwardedEffectParams);
            Type actual =
                    la.fromTupleSpread() ? la.type() : checker.check(la.expr(), expectedParam);
            AstNode decl =
                    !la.fromTupleSpread() && declarations != null && pIdx < declarations.size()
                            ? declarations.get(pIdx)
                            : null;
            if (la.fromTupleSpread()
                    && spreadElementNeedsConversion(checker, actual, expectedParam)) {
                checker.warn(
                        "Type error: cannot convert spread tuple element "
                                + actual
                                + " to parameter "
                                + param.name()
                                + ": "
                                + expectedParam
                                + " (convert the element explicitly)",
                        la.expr());
                continue;
            }
            solver.bindArgument(
                    decl, actual, expectedParam, frozenBorrowSafe && !param.mut(), la.expr());
        }
        for (Map.Entry<String, Integer> entry : namedArgs.entrySet()) {
            String name = entry.getKey();
            int argIdx = entry.getValue();
            int pIdx = -1;
            for (int j = 0; j < parameters.size(); j++) {
                if (parameters.get(j).name().equals(name) && !parameters.get(j).rest()) {
                    pIdx = j;
                    break;
                }
            }
            AstExpr argExpr = arguments.get(argIdx).value();
            if (pIdx < 0) {
                checker.synth(argExpr);
                checker.warn("No such parameter: " + name, ctx);
                bindingError = true;
                continue;
            }
            if (boundParam[pIdx]) {
                checker.synth(argExpr);
                checker.warn("Parameter given twice: " + name, ctx);
                bindingError = true;
                continue;
            }
            boundParam[pIdx] = true;
            CallableParam param = parameters.get(pIdx);
            Type expectedParam = relaxedCallback(param.type(), pIdx, forwardedEffectParams);
            Type actual = checker.check(argExpr, expectedParam);
            AstNode decl =
                    declarations != null && pIdx < declarations.size()
                            ? declarations.get(pIdx)
                            : null;
            solver.bindArgument(
                    decl, actual, expectedParam, frozenBorrowSafe && !param.mut(), argExpr);
        }
        if (!bindingError) {
            for (int p = 0; p < parameters.size(); p++) {
                CallableParam param = parameters.get(p);
                if (!param.rest() && !param.optional() && !boundParam[p]) {
                    checker.warn("Missing parameter: " + param.name(), ctx);
                }
            }
        }
    }

    /**
     * Spread tuple elements bind as they are: no backend widens them, so an element reaching its
     * parameter only through a numeric conversion is rejected ({@code BIP032}).
     */
    private static boolean spreadElementNeedsConversion(
            TypeChecker checker, Type element, Type expected) {
        if (!Type.isNumericScalar(Type.withoutNull(element)) || Type.hasTypeVar(expected)) {
            return false;
        }
        for (Type m : TypeAlgebra.alternatives(expected)) {
            if (m.equals(element)
                    || m.equals(Type.withoutNull(element))
                    || (!Type.isNumericScalar(m) && checker.algebra.assignable(element, m))) {
                return false;
            }
        }
        return true;
    }

    private static Type relaxedCallback(
            Type expectedParam, int index, Set<Integer> forwardedEffectParams) {
        if (forwardedEffectParams.contains(index) && expectedParam instanceof FunctionType cb) {
            return cb.withEffects(cb.effects().relaxedForForwardedCallback());
        }
        return expectedParam;
    }

    /**
     * Generic call solver path when {@code parameters} has a {@code packRest} parameter or {@code
     * arguments} contains a {@code ...t} tuple spread. Returns {@code null} if standard {@link
     * CallSolver#genericBabbleCall} should handle it.
     */
    static Type tryGenericPackOrTupleSpreadCall(
            TypeChecker checker,
            CallSolver solver,
            List<TypeVar> solvingList,
            List<CallableParam> parameters,
            List<? extends AstNode> declarations,
            Type resultPattern,
            Set<Integer> forwardedEffectParams,
            TypeDescriptor ctorNode,
            List<AstExpr.CallArg> arguments,
            AstExpr.Call ctx,
            String description,
            Type expected) {
        int packIdx = -1;
        for (int i = 0; i < parameters.size(); i++) {
            if (parameters.get(i).packRest()) {
                packIdx = i;
                break;
            }
        }
        boolean hasTupleSpread = false;
        Type[] preSpreadTypes = new Type[arguments.size()];
        for (int i = 0; i < arguments.size(); i++) {
            if (arguments.get(i).spread()) {
                Type st = checker.check(arguments.get(i).value(), null);
                preSpreadTypes[i] = st;
                if (st instanceof TupleType) {
                    hasTupleSpread = true;
                }
            }
        }
        if (packIdx < 0 && !hasTupleSpread) {
            return null;
        }
        Set<TypeVar> solving = Set.copyOf(solvingList);
        ConstraintStore store = checker.algebra.store(solving, true);
        Map<TypeVar, Type> retHints = solver.collectReturnHints(resultPattern, expected, solving);

        List<LogicalArg> positional = new ArrayList<>();
        for (int i = 0; i < arguments.size(); i++) {
            AstExpr.CallArg arg = arguments.get(i);
            if (arg.label() != null) {
                continue;
            }
            if (arg.spread()) {
                Type st = preSpreadTypes[i];
                if (st instanceof TupleType tup) {
                    for (TupleElem elem : tup.elements()) {
                        positional.add(
                                new LogicalArg(i, arg.value(), elem.type(), true, elem.spread()));
                    }
                } else if (packIdx >= 0) {
                    if (!Type.isUnresolved(st)) {
                        checker.warn(
                                "Type error: cannot spread non-tuple value of type "
                                        + st
                                        + " into variadic pack parameter",
                                arg.value());
                    }
                    return Type.ERROR;
                } else {
                    positional.add(new LogicalArg(i, arg.value(), st, false, false));
                }
            } else {
                positional.add(new LogicalArg(i, arg.value(), null, false, false));
            }
        }
        int fixedCount = packIdx >= 0 ? packIdx : parameters.size();
        for (int i = 0; i < Math.min(fixedCount, positional.size()); i++) {
            LogicalArg la = positional.get(i);
            if (la.packSpread()) {
                break;
            }
            CallableParam param = parameters.get(i);
            Type pattern = relaxedCallback(param.type(), i, forwardedEffectParams);
            Map<TypeVar, Type> hintEnv =
                    CallSolver.placeholderEnvWithHints(solving, store, retHints);
            Type expectedArg =
                    !la.fromTupleSpread() ? checker.algebra.substitute(pattern, hintEnv) : null;
            Type actual = la.fromTupleSpread() ? la.type() : checker.check(la.expr(), expectedArg);
            boolean borrowReadOnly = param.borrow() && !param.mut();
            checker.algebra.relate(
                    actual, pattern, TypeAlgebra.RelateMode.ASSIGNABLE, store, borrowReadOnly);
        }
        if (packIdx >= 0) {
            CallableParam packParam = parameters.get(packIdx);
            List<TupleElem> tailElems = new ArrayList<>();
            for (int i = packIdx; i < positional.size(); i++) {
                LogicalArg la = positional.get(i);
                Type actual = la.fromTupleSpread() ? la.type() : checker.check(la.expr(), null);
                tailElems.add(new TupleElem(actual, Capability.CONST_SHARED, la.packSpread()));
            }
            TupleType tailTuple = new TupleType(tailElems);
            boolean borrowReadOnly = packParam.borrow() && !packParam.mut();
            checker.algebra.relate(
                    tailTuple,
                    packParam.type(),
                    TypeAlgebra.RelateMode.ASSIGNABLE,
                    store,
                    borrowReadOnly);
        }
        Map<TypeVar, Type> inferred = new HashMap<>(solvingList.size());
        for (TypeVar tv : solvingList) {
            Type sol = store.solution(tv);
            if (sol == null) {
                sol = retHints.get(tv);
            }
            if (sol == null || sol == Type.ERROR) {
                checker.warn("Missing type: cannot infer type arguments for " + description, ctx);
                return Type.ERROR;
            }
            inferred.put(tv, sol);
        }
        if (!solver.checkBabbleBoundsPublic(solvingList, inferred, ctx, null)) {
            return Type.ERROR;
        }
        Type substitutedResult = checker.algebra.substitute(resultPattern, inferred);
        List<CallableParam> substitutedParams =
                TuplePackAlgebra.substituteFunctionParams(
                        checker.algebra, new FunctionType(parameters, resultPattern), inferred);
        solver.bind(substitutedParams, declarations, arguments, ctx, true, forwardedEffectParams);
        return substitutedResult;
    }
}
