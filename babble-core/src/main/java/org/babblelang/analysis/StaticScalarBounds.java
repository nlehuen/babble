package org.babblelang.analysis;

import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.BoundedScalarType;
import org.babblelang.analysis.model.FlagSetLayout;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.parser.NumericLiterals;

/**
 * Compile-time scalar bound derivation for Layer 2 bounded scalar types ({@code BIP047-D4}, {@code
 * BIP047-D5}, {@code BIP047-D10}, {@code BIP047-D15}, {@code BIP015-I4}): evaluates expression
 * {@link IntBounds} when checking against a {@link BoundedScalarType}-containing target, derives
 * refined {@code range of T(...)} types for discrete range literals and {@code .step(k)}, and
 * extracts flow-sensitive scalar refinements for {@link Narrowing}.
 */
final class StaticScalarBounds {

    private static final int MAX_EVAL_DEPTH = 24;

    private StaticScalarBounds() {}

    /**
     * When {@code expected} contains a {@link BoundedScalarType} and {@code actual} is a discrete
     * scalar that does not yet satisfy {@code expected}, refines {@code actual} with the
     * compile-time {@link IntBounds} of {@code site} if the refined type satisfies {@code
     * expected}.
     */
    static Type refineForTarget(
            TypeChecker checker,
            AstNode site,
            Type actual,
            Type expected,
            boolean borrowCovariant) {
        if (site == null
                || actual == null
                || expected == null
                || actual == Type.ERROR
                || expected == Type.ERROR
                || !Type.containsBoundedScalar(expected)) {
            return actual;
        }
        boolean alreadyOk =
                borrowCovariant
                        ? checker.algebra.borrowAssignable(actual, expected)
                        : checker.algebra.assignable(actual, expected);
        if (alreadyOk) {
            return actual;
        }
        Type base = Type.unrefined(actual);
        if (!(base instanceof Type.Simple simpleBase)) {
            return actual;
        }
        PrimitiveKind kind = PrimitiveKind.of(simpleBase);
        if (!IntBounds.isDiscreteIntegral(kind)) {
            return actual;
        }
        IntBounds computed = evalBounds(checker, site, kind);
        if (computed == null) {
            return actual;
        }
        Type candidate = Type.bounded(simpleBase, computed);
        if (candidate == Type.NOTHING) {
            return actual;
        }
        boolean refinedOk =
                borrowCovariant
                        ? checker.algebra.borrowAssignable(candidate, expected)
                        : checker.algebra.assignable(candidate, expected);
        return refinedOk ? candidate : actual;
    }

    static boolean isAssignable(TypeChecker checker, AstNode site, Type actual, Type expected) {
        if (Type.isUnresolved(actual)) {
            return false;
        }
        Type refined = refineForTarget(checker, site, actual, expected, false);
        return checker.algebra.assignable(refined, expected);
    }

    /**
     * Evaluates static {@link IntBounds} of {@code expr} converted/clamped to {@code targetKind}.
     */
    static IntBounds evalBounds(TypeChecker checker, AstNode expr, PrimitiveKind targetKind) {
        if (expr == null || !IntBounds.isDiscreteIntegral(targetKind)) {
            return null;
        }
        IntBounds raw =
                evalBoundsRec(checker, expr, Collections.newSetFromMap(new IdentityHashMap<>()), 0);
        if (raw == null) {
            return IntBounds.full(targetKind);
        }
        Type exprType = lookupType(checker, expr);
        PrimitiveKind srcKind = exprType != null ? PrimitiveKind.of(exprType) : targetKind;
        if (IntBounds.isDiscreteIntegral(srcKind) && srcKind != targetKind) {
            IntBounds converted = IntBounds.convert(raw, srcKind, targetKind);
            return converted != null ? converted : IntBounds.full(targetKind);
        }
        IntBounds clamped = IntBounds.meet(raw, IntBounds.full(targetKind));
        return clamped != null ? clamped : IntBounds.full(targetKind);
    }

    private static IntBounds evalBoundsRec(
            TypeChecker checker, AstNode rawExpr, Set<AstNode> activeDefs, int depth) {
        if (rawExpr == null || depth > MAX_EVAL_DEPTH) {
            return null;
        }
        AstNode expr = unwrapParens(rawExpr);
        Type exprType = lookupType(checker, expr);
        IntBounds typeBounds = exprType != null ? Type.effectiveIntBounds(exprType) : null;
        PrimitiveKind kind = exprType != null ? PrimitiveKind.of(exprType) : PrimitiveKind.NONE;
        if (exprType != null && !IntBounds.isDiscreteIntegral(kind) && typeBounds == null) {
            return null;
        }

        IntBounds structural = evalStructural(checker, expr, kind, activeDefs, depth);
        if (structural == null) {
            return typeBounds;
        }
        return typeBounds != null ? IntBounds.meet(typeBounds, structural) : structural;
    }

    private static IntBounds evalStructural(
            TypeChecker checker,
            AstNode expr,
            PrimitiveKind kind,
            Set<AstNode> activeDefs,
            int depth) {
        if (expr instanceof AstExpr.IntLit il) {
            return intLiteralBounds(il.rawText(), false, kind);
        }
        if (expr instanceof AstExpr.LongLit ll) {
            return longLiteralBounds(ll.rawText(), false);
        }
        if (expr instanceof AstExpr.CharLit lit) {
            return IntBounds.exact(lit.value());
        }
        if (expr instanceof AstExpr.Negate neg) {
            AstNode op = unwrapParens(neg.operand());
            if (op instanceof AstExpr.IntLit il) {
                // Negated literals such as -2147483648 only fit once the sign is applied.
                return intLiteralBounds(il.rawText(), true, kind);
            }
            if (op instanceof AstExpr.LongLit ll) {
                return longLiteralBounds(ll.rawText(), true);
            }
            PrimitiveKind effKind = IntBounds.isDiscreteIntegral(kind) ? kind : PrimitiveKind.INT;
            IntBounds inner = evalBoundsRec(checker, op, activeDefs, depth + 1);
            return inner != null ? IntBounds.negate(inner, effKind) : null;
        }
        if (expr instanceof AstExpr.BitNot bitNot) {
            PrimitiveKind effKind = IntBounds.isDiscreteIntegral(kind) ? kind : PrimitiveKind.INT;
            IntBounds inner = evalBoundsRec(checker, bitNot.operand(), activeDefs, depth + 1);
            return inner != null ? IntBounds.bitNot(inner, effKind) : null;
        }
        if (expr instanceof AstExpr.Binary bin) {
            PrimitiveKind effKind =
                    IntBounds.isDiscreteIntegral(kind)
                            ? kind
                            : (bin.op() == AstExpr.BinaryOp.BIT_OR ? PrimitiveKind.INT : null);
            if (effKind == null) {
                return null;
            }
            IntBounds lb = evalBoundsRec(checker, bin.left(), activeDefs, depth + 1);
            IntBounds rb = evalBoundsRec(checker, bin.right(), activeDefs, depth + 1);
            if (lb == null || rb == null) {
                return null;
            }
            return switch (bin.op()) {
                case ADD -> IntBounds.add(lb, rb, effKind);
                case SUB -> IntBounds.sub(lb, rb, effKind);
                case MUL -> IntBounds.mul(lb, rb, effKind);
                case FLOOR_DIV -> IntBounds.floorDiv(lb, rb, effKind);
                case REM -> IntBounds.floorMod(lb, rb, effKind);
                case BIT_AND -> IntBounds.bitAnd(lb, rb, effKind);
                case BIT_OR -> IntBounds.bitOr(lb, rb, effKind);
                case BIT_XOR -> IntBounds.bitXor(lb, rb, effKind);
                case SHL -> IntBounds.shl(lb, rb, effKind);
                case SHR -> IntBounds.shr(lb, rb, effKind);
                case USHR -> IntBounds.ushr(lb, rb, effKind);
                default -> null;
            };
        }
        if (expr instanceof AstExpr.Ident id) {
            ScopeNode scope = checker.occurrenceScope(id);
            Object resolved = scope != null ? TypeChecker.resolveName(id, id.name(), scope) : null;
            if (resolved instanceof AstNode decl) {
                Type narrowed = checker.narrowing.narrowedType(decl);
                IntBounds nb = narrowed != null ? Type.effectiveIntBounds(narrowed) : null;
                if (decl instanceof AstExpr.Def def
                        && !def.isVar()
                        && !checker.isReassigned(def)
                        && def.value() != null
                        && activeDefs.add(def)) {
                    try {
                        IntBounds initB =
                                evalBoundsRec(checker, def.value(), activeDefs, depth + 1);
                        if (initB != null) {
                            return nb != null ? IntBounds.meet(nb, initB) : initB;
                        }
                    } finally {
                        activeDefs.remove(def);
                    }
                }
                return nb;
            }
        }
        if (expr instanceof AstExpr.Call call
                && call.callee() instanceof AstExpr.Select sel
                && !sel.safe()
                && "size".equals(sel.member())
                && call.args().isEmpty()) {
            Type recv = lookupType(checker, sel.target());
            if (recv instanceof Type.Array || recv instanceof Type.Slice) {
                return IntBounds.NON_NEGATIVE_INT;
            }
            if (recv instanceof Type.FlagSet fs) {
                FlagSetLayout layout = fs.layout();
                int n = layout != null ? layout.constantCount() : 64;
                return IntBounds.of(0L, n);
            }
        }
        if (expr instanceof AstExpr.Call conv
                && conv.callee() instanceof AstExpr.CoreScalar
                && conv.args().size() == 1
                && conv.args().getFirst().label() == null
                && !conv.args().getFirst().spread()
                && IntBounds.isDiscreteIntegral(kind)) {
            // Scalar conversions such as byte(3) or char(i + 1) wrap like Java casts.
            AstExpr arg = conv.args().getFirst().value();
            Type argType = lookupType(checker, arg);
            PrimitiveKind from = argType != null ? PrimitiveKind.of(argType) : PrimitiveKind.NONE;
            if (IntBounds.isDiscreteIntegral(from)) {
                IntBounds inner = evalBoundsRec(checker, arg, activeDefs, depth + 1);
                return inner != null ? IntBounds.convert(inner, from, kind) : null;
            }
        }
        if (expr instanceof AstExpr.If ifCtx && ifCtx.elseBranch() != null) {
            Type thenT = lookupType(checker, ifCtx.thenBlock());
            Type elseT = lookupType(checker, ifCtx.elseBranch());
            TypeEnv savedEnv = checker.walk.env;
            TypeEnv.Refinement ref = checker.narrowing.extractRefinement(ifCtx.test());
            IntBounds tb = null;
            IntBounds eb = null;
            try {
                if (thenT != Type.NOTHING) {
                    checker.walk.env = savedEnv.apply(ref.whenTrue(), ref.whenTrueDims());
                    tb = evalBoundsRec(checker, ifCtx.thenBlock(), activeDefs, depth + 1);
                }
                if (elseT != Type.NOTHING) {
                    checker.walk.env = savedEnv.apply(ref.whenFalse(), ref.whenFalseDims());
                    eb = evalBoundsRec(checker, ifCtx.elseBranch(), activeDefs, depth + 1);
                }
            } finally {
                checker.walk.env = savedEnv;
            }
            if (thenT == Type.NOTHING) {
                return eb;
            }
            if (elseT == Type.NOTHING) {
                return tb;
            }
            if (tb != null && eb != null) {
                return IntBounds.join(tb, eb);
            }
        }
        if (expr instanceof AstExpr.NullCoalesce nc) {
            Type leftT = lookupType(checker, nc.left());
            Type rightT = lookupType(checker, nc.right());
            IntBounds lb =
                    leftT != Type.NULL && leftT != Type.NOTHING
                            ? evalBoundsRec(checker, nc.left(), activeDefs, depth + 1)
                            : null;
            IntBounds rb =
                    rightT != Type.NOTHING
                            ? evalBoundsRec(checker, nc.right(), activeDefs, depth + 1)
                            : null;
            if (leftT == Type.NULL || leftT == Type.NOTHING) {
                return rb;
            }
            if (rightT == Type.NOTHING) {
                return lb;
            }
            if (lb != null && rb != null) {
                return IntBounds.join(lb, rb);
            }
        }
        return null;
    }

    /**
     * When joining branches in synthesis mode ({@code expected == null}, {@code BIP099-D6}),
     * refines an unrefined discrete scalar branch (such as literal {@code 0}) via {@link
     * #evalBounds} if the sibling branch is already a {@link BoundedScalarType} of the same base.
     */
    static Type refineForBranchJoin(
            TypeChecker checker, AstNode site, Type actual, Type sibling, TypeEnv branchEnv) {
        if (site == null
                || !(sibling instanceof BoundedScalarType sibBs)
                || actual == null
                || actual instanceof BoundedScalarType
                || actual != sibBs.base()) {
            return actual;
        }
        PrimitiveKind kind = PrimitiveKind.of(sibBs.base());
        if (!IntBounds.isDiscreteIntegral(kind)) {
            return actual;
        }
        TypeEnv saved = checker.walk.env;
        IntBounds computed;
        try {
            if (branchEnv != null) {
                checker.walk.env = branchEnv;
            }
            computed = evalBounds(checker, site, kind);
        } finally {
            checker.walk.env = saved;
        }
        if (computed == null) {
            return actual;
        }
        Type refined = Type.bounded(sibBs.base(), computed);
        return refined != Type.NOTHING ? refined : actual;
    }

    /**
     * Derives the Layer 2 {@code range of T(...)} type for a discrete range literal {@code lo..hi}
     * or {@code lo..<hi}, rejecting statically empty discrete range literals per {@code
     * BIP047-D15}.
     */
    static Type refineDiscreteRangeType(
            TypeChecker checker, AstExpr.Range ctx, Type.Simple baseElem) {
        PrimitiveKind elemKind = PrimitiveKind.of(baseElem);
        if (!IntBounds.isDiscreteIntegral(elemKind)) {
            return new JavaInstanceType(org.babblelang.runtime.jvm.Range.class, List.of(baseElem));
        }
        boolean inclusive = ctx.inclusive();
        IntBounds loB = evalBounds(checker, ctx.left(), elemKind);
        IntBounds hiB = evalBounds(checker, ctx.right(), elemKind);
        IntBounds derived =
                IntBounds.forDiscreteRange(loB, hiB, inclusive, IntBounds.exact(1L), elemKind);
        if (derived == null) {
            checker.warn("Empty discrete range: " + TypeAnnotations.sourceText(ctx), ctx);
            return Type.ERROR;
        }
        Type refinedElem = Type.bounded(baseElem, derived);
        return new JavaInstanceType(org.babblelang.runtime.jvm.Range.class, List.of(refinedElem));
    }

    /**
     * Refines {@code (lo..hi).step(k)} (and {@code (lo..hi).reversed().step(k)}) when {@code k} is
     * statically proven positive ({@code BIP047-D4}).
     */
    static Type refineRangeStepCall(TypeChecker checker, AstExpr.Call call, Type callResult) {
        if (callResult == null || callResult == Type.ERROR) {
            return callResult;
        }
        Type elem = Type.rangeElement(callResult);
        if (elem == null) {
            return callResult;
        }
        Type baseElem = Type.unrefined(elem);
        if (!(baseElem instanceof Type.Simple simpleBase)) {
            return callResult;
        }
        PrimitiveKind elemKind = PrimitiveKind.of(simpleBase);
        if (!IntBounds.isDiscreteIntegral(elemKind)) {
            return callResult;
        }
        if (!(call.callee() instanceof AstExpr.Select sel)
                || sel.safe()
                || !"step".equals(sel.member())
                || call.args().size() != 1
                || call.args().getFirst().spread()) {
            return callResult;
        }
        AstExpr.Range rangeCtx = unwrapRangeLiteral(sel.target());
        if (rangeCtx == null) {
            return callResult;
        }
        PrimitiveKind stepKind =
                elemKind == PrimitiveKind.LONG ? PrimitiveKind.LONG : PrimitiveKind.INT;
        IntBounds stepB = evalBounds(checker, call.args().getFirst().value(), stepKind);
        if (stepB == null || !stepB.isPositive()) {
            return callResult;
        }
        boolean inclusive = rangeCtx.inclusive();
        IntBounds loB = evalBounds(checker, rangeCtx.left(), elemKind);
        IntBounds hiB = evalBounds(checker, rangeCtx.right(), elemKind);
        IntBounds stepped = IntBounds.forDiscreteRange(loB, hiB, inclusive, stepB, elemKind);
        if (stepped == null) {
            return callResult;
        }
        return new JavaInstanceType(
                org.babblelang.runtime.jvm.Range.class, List.of(Type.bounded(simpleBase, stepped)));
    }

    private static AstExpr.Range unwrapRangeLiteral(AstNode expr) {
        AstNode cur = unwrapParens(expr);
        if (cur instanceof AstExpr.Call call
                && call.callee() instanceof AstExpr.Select sel
                && !sel.safe()
                && "reversed".equals(sel.member())
                && call.args().isEmpty()) {
            cur = unwrapParens(sel.target());
        }
        return cur instanceof AstExpr.Range r ? r : null;
    }

    /**
     * If {@code rangeExpr} is an unstepped discrete range literal with exact constant endpoints
     * {@code [A, B]}, returns {@code new long[] {A, B}}; otherwise {@code null}.
     */
    static long[] exactUnsteppedRange(
            TypeChecker checker, AstNode rangeExpr, PrimitiveKind elemKind) {
        AstExpr.Range rangeCtx = unwrapRangeLiteral(rangeExpr);
        if (rangeCtx == null || !IntBounds.isDiscreteIntegral(elemKind)) {
            return null;
        }
        IntBounds loB = evalBounds(checker, rangeCtx.left(), elemKind);
        IntBounds hiB = evalBounds(checker, rangeCtx.right(), elemKind);
        if (loB == null || hiB == null || !loB.isConstant() || !hiB.isConstant()) {
            return null;
        }
        long lo = loB.min();
        long hi = rangeCtx.inclusive() ? hiB.min() : hiB.min() - 1L;
        return lo <= hi ? new long[] {lo, hi} : null;
    }

    /** Extracts flow-sensitive refinements for {@code <, <=, >, >=, ==, !=} on discrete scalars. */
    static TypeEnv.Refinement extractComparisonRefinement(
            TypeChecker checker, AstExpr.Binary opCtx) {
        IntBounds.CmpOp cmpOp =
                switch (opCtx.op()) {
                    case LT -> IntBounds.CmpOp.LT;
                    case LTE -> IntBounds.CmpOp.LTE;
                    case GT -> IntBounds.CmpOp.GT;
                    case GTE -> IntBounds.CmpOp.GTE;
                    case EQ -> IntBounds.CmpOp.EQ;
                    case NEQ -> IntBounds.CmpOp.NEQ;
                    default -> null;
                };
        if (cmpOp == null) {
            return TypeEnv.Refinement.EMPTY;
        }
        Type lt = lookupType(checker, opCtx.left());
        Type rt = lookupType(checker, opCtx.right());
        if (lt == null || rt == null || Type.isUnresolved(lt) || Type.isUnresolved(rt)) {
            return TypeEnv.Refinement.EMPTY;
        }
        boolean bothIntegral = Type.isIntegralScalar(lt) && Type.isIntegralScalar(rt);
        boolean bothChar = Type.unrefined(lt) == Type.CHAR && Type.unrefined(rt) == Type.CHAR;
        if (!bothIntegral && !bothChar) {
            return TypeEnv.Refinement.EMPTY;
        }
        PrimitiveKind cmpKind =
                bothChar
                        ? PrimitiveKind.CHAR
                        : PrimitiveKind.comparisonKind(PrimitiveKind.of(lt), PrimitiveKind.of(rt));
        if (!IntBounds.isDiscreteIntegral(cmpKind)) {
            return TypeEnv.Refinement.EMPTY;
        }
        Map<TypeEnv.PathKey, Type> whenTrue = new HashMap<>(2);
        Map<TypeEnv.PathKey, Type> whenFalse = new HashMap<>(2);

        TypeEnv.PathKey pathL = checker.narrowing.narrowablePath(opCtx.left());
        if (pathL != null && IntBounds.isDiscreteIntegral(PrimitiveKind.of(lt))) {
            IntBounds rhsB = evalBounds(checker, opCtx.right(), cmpKind);
            refineDeclSide(lt, cmpOp, informative(rhsB, rt), pathL, whenTrue, whenFalse);
        }
        TypeEnv.PathKey pathR = checker.narrowing.narrowablePath(opCtx.right());
        if (pathR != null && IntBounds.isDiscreteIntegral(PrimitiveKind.of(rt))) {
            IntBounds lhsB = evalBounds(checker, opCtx.left(), cmpKind);
            refineDeclSide(rt, cmpOp.swap(), informative(lhsB, lt), pathR, whenTrue, whenFalse);
        }
        if (whenTrue.isEmpty() && whenFalse.isEmpty()) {
            return TypeEnv.Refinement.EMPTY;
        }
        return new TypeEnv.Refinement(
                whenTrue.isEmpty() ? Map.of() : Collections.unmodifiableMap(whenTrue),
                whenFalse.isEmpty() ? Map.of() : Collections.unmodifiableMap(whenFalse));
    }

    /**
     * Comparing against an operand whose bounds are its whole kind ({@code a < b} with {@code b:
     * int}) only shaves off {@code MIN_VALUE}/{@code MAX_VALUE}; such edge-only refinements would
     * leak noisy bounded types into ordinary code, so they are left to -O2 CVRP ({@code
     * BIP047-I2}).
     */
    private static IntBounds informative(IntBounds otherBounds, Type otherType) {
        if (otherBounds == null) {
            return null;
        }
        PrimitiveKind kind = PrimitiveKind.of(otherType);
        return IntBounds.isDiscreteIntegral(kind) && otherBounds.isFull(kind) ? null : otherBounds;
    }

    private static void refineDeclSide(
            Type curType,
            IntBounds.CmpOp op,
            IntBounds otherBounds,
            TypeEnv.PathKey key,
            Map<TypeEnv.PathKey, Type> whenTrue,
            Map<TypeEnv.PathKey, Type> whenFalse) {
        if (otherBounds == null) {
            return;
        }
        Type base = Type.unrefined(curType);
        if (!(base instanceof Type.Simple simpleBase)) {
            return;
        }
        PrimitiveKind declKind = PrimitiveKind.of(simpleBase);
        IntBounds curB = Type.effectiveIntBounds(curType);
        if (curB == null || !IntBounds.isDiscreteIntegral(declKind)) {
            return;
        }
        IntBounds tB = IntBounds.refineLeft(op, curB, otherBounds, true, declKind);
        if (tB != null && !tB.equals(curB)) {
            Type narrowed = Type.bounded(simpleBase, tB);
            if (narrowed != Type.NOTHING && !narrowed.equals(curType)) {
                whenTrue.put(key, narrowed);
            }
        }
        IntBounds fB = IntBounds.refineLeft(op, curB, otherBounds, false, declKind);
        if (fB != null && !fB.equals(curB)) {
            Type narrowed = Type.bounded(simpleBase, fB);
            if (narrowed != Type.NOTHING && !narrowed.equals(curType)) {
                whenFalse.put(key, narrowed);
            }
        }
    }

    /** Extracts flow-sensitive refinements for {@code x in r} and {@code r.contains(x)}. */
    static TypeEnv.Refinement extractRangeMembershipRefinement(
            TypeChecker checker, AstExpr valueExpr, AstExpr rangeExpr) {
        TypeEnv.PathKey path = checker.narrowing.narrowablePath(valueExpr);
        if (path == null) {
            return TypeEnv.Refinement.EMPTY;
        }
        Type valType = lookupType(checker, valueExpr);
        Type containerType = lookupType(checker, rangeExpr);
        if (valType == null || containerType == null) {
            return TypeEnv.Refinement.EMPTY;
        }
        Type rangeElem = Type.rangeElement(containerType);
        if (rangeElem == null || Type.unrefined(valType) != Type.unrefined(rangeElem)) {
            return TypeEnv.Refinement.EMPTY;
        }
        Type base = Type.unrefined(valType);
        if (!(base instanceof Type.Simple simpleBase)) {
            return TypeEnv.Refinement.EMPTY;
        }
        PrimitiveKind kind = PrimitiveKind.of(simpleBase);
        IntBounds curB = Type.effectiveIntBounds(valType);
        IntBounds elemB = Type.effectiveIntBounds(rangeElem);
        if (!IntBounds.isDiscreteIntegral(kind) || curB == null || elemB == null) {
            return TypeEnv.Refinement.EMPTY;
        }
        Map<TypeEnv.PathKey, Type> whenTrue = Map.of();
        IntBounds met = IntBounds.meet(curB, elemB);
        if (met != null && !met.equals(curB)) {
            Type t = Type.bounded(simpleBase, met);
            if (t != Type.NOTHING) {
                whenTrue = Map.of(path, t);
            }
        }
        Map<TypeEnv.PathKey, Type> whenFalse = Map.of();
        long[] exact = exactUnsteppedRange(checker, rangeExpr, kind);
        if (exact != null) {
            IntBounds exc = curB.excludingRange(exact[0], exact[1]);
            if (exc != null && !exc.equals(curB)) {
                Type f = Type.bounded(simpleBase, exc);
                if (f != Type.NOTHING) {
                    whenFalse = Map.of(path, f);
                }
            }
        }
        if (whenTrue.isEmpty() && whenFalse.isEmpty()) {
            return TypeEnv.Refinement.EMPTY;
        }
        return new TypeEnv.Refinement(whenTrue, whenFalse);
    }

    /** Extracts only discrete-scalar refinements from {@code map} (for early-exit narrowing). */
    static Map<TypeEnv.PathKey, Type> filterScalarRefinements(
            Map<TypeEnv.PathKey, Type> map, Set<AstNode> assigned) {
        if (map == null || map.isEmpty()) {
            return Map.of();
        }
        Map<TypeEnv.PathKey, Type> out = null;
        for (Map.Entry<TypeEnv.PathKey, Type> e : map.entrySet()) {
            if (assigned != null && assigned.contains(e.getKey().root())) {
                continue;
            }
            Type t = e.getValue();
            if (t instanceof BoundedScalarType) {
                if (out == null) {
                    out = new HashMap<>();
                }
                out.put(e.getKey(), t);
            }
        }
        return out == null ? Map.of() : Collections.unmodifiableMap(out);
    }

    /**
     * Whether every entry of {@code refinement} only tightens the scalar bounds of a variable whose
     * current type already has the same base: such refinements are erased at runtime, so lowering
     * needs no guard anchor for them (empty refinements count as bounds-only).
     */
    static boolean isBoundsOnlyRefinement(
            TypeChecker checker, Map<TypeEnv.PathKey, Type> refinement, TypeEnv env) {
        for (Map.Entry<TypeEnv.PathKey, Type> e : refinement.entrySet()) {
            Type narrowed = e.getValue();
            Type current = env.lookup(e.getKey());
            if (current == null) {
                current = checker.narrowing.declaredPathType(e.getKey());
            }
            if (!(narrowed instanceof BoundedScalarType bs)
                    || current == null
                    || Type.unrefined(current) != bs.base()) {
                return false;
            }
        }
        return true;
    }

    private static Type lookupType(TypeChecker checker, AstNode expr) {
        return checker.walk.types.get(expr);
    }

    /** Exact bounds of an {@code INT} token under contextual {@code kind}, or null on overflow. */
    private static IntBounds intLiteralBounds(String text, boolean negate, PrimitiveKind kind) {
        try {
            if (NumericLiterals.isNonDecimal(text)) {
                long v =
                        switch (kind) {
                            case BYTE -> NumericLiterals.parseByte(text, negate);
                            case SHORT -> NumericLiterals.parseShort(text, negate);
                            default -> NumericLiterals.parseInt(text, negate);
                        };
                return IntBounds.exact(v);
            }
            if (kind == PrimitiveKind.LONG) {
                return IntBounds.exact(NumericLiterals.parseLong(text, negate));
            }
            return IntBounds.exact(NumericLiterals.parseInt(text, negate));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Exact bounds of a {@code LONG_LIT} token, or null on overflow. */
    private static IntBounds longLiteralBounds(String text, boolean negate) {
        try {
            return IntBounds.exact(NumericLiterals.parseLong(text, negate));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static AstNode unwrapParens(AstNode expr) {
        AstNode cur = expr;
        while (cur instanceof AstExpr.Block b && b.expressions().size() == 1) {
            cur = b.expressions().getFirst();
        }
        return cur;
    }
}
