package org.babblelang.analysis.types;

import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.babblelang.analysis.model.BoundedScalarType;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.IntersectionType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.common.ClassShape;

/**
 * Static well-formedness checking ({@code BIP021-D10}), most-specific overload ordering ({@code
 * BIP021-D11}), static overlap/meet, runtime disjointness, and target-type selection ({@code
 * BIP021-D12}) for Babble overload sets.
 */
public final class OverloadSolver {

    private OverloadSolver() {}

    /** One call shape tested during exhaustive ambiguity checking. */
    public record CallShape(int posCount, List<String> kwNames) {}

    /** Result of comparing two alternatives at a call shape or concrete argument list. */
    public enum Order {
        FIRST_BETTER,
        SECOND_BETTER,
        INCOMPARABLE
    }

    // ---------------------------------------------------------------- exhaustive ambiguity check
    // (BIP021-D10)

    /**
     * Checks whether {@code alternatives} form an unambiguous overload set under {@code
     * BIP021-D10}.
     *
     * @return {@code null} when well-formed, or the exact diagnostic message for the first witness.
     */
    public static String checkWellFormed(
            TypeAlgebra algebra, String setName, List<FunctionType> alternatives) {
        int n = alternatives.size();
        for (int i = 0; i < n; i++) {
            FunctionType a = alternatives.get(i);
            for (int j = i + 1; j < n; j++) {
                FunctionType b = alternatives.get(j);
                String err = checkPair(algebra, setName, alternatives, i, j, a, b);
                if (err != null) {
                    return err;
                }
            }
        }
        return null;
    }

    private static Type stripScalarBounds(Type type) {
        return Type.mapTypes(type, t -> t instanceof BoundedScalarType bs ? bs.base() : null);
    }

    private static boolean differOnlyInScalarBounds(List<Type> paramsA, List<Type> paramsB) {
        boolean anyBounded = false;
        for (int i = 0; i < paramsA.size(); i++) {
            Type ta = paramsA.get(i);
            Type tb = paramsB.get(i);
            anyBounded |= Type.containsBoundedScalar(ta) || Type.containsBoundedScalar(tb);
            if (!stripScalarBounds(ta).equals(stripScalarBounds(tb))) {
                return false;
            }
        }
        return anyBounded;
    }

    private static String checkPair(
            TypeAlgebra algebra,
            String setName,
            List<FunctionType> all,
            int idxA,
            int idxB,
            FunctionType a,
            FunctionType b) {
        List<CallShape> shapes = commonShapes(a, b);
        for (CallShape shape : shapes) {
            List<Type> paramsA = effectiveParamTypes(a, shape);
            List<Type> paramsB = effectiveParamTypes(b, shape);
            if (paramsA == null || paramsB == null || paramsA.size() != paramsB.size()) {
                continue;
            }
            // BIP047-D10: reject alternatives whose parameter types at a common call shape differ
            // only in scalar bounds (matching JVM primitive/array erasure hygiene).
            if (differOnlyInScalarBounds(paramsA, paramsB)) {
                List<Type> erasedWitness = new ArrayList<>(paramsA.size());
                for (Type p : paramsA) {
                    erasedWitness.add(stripScalarBounds(p));
                }
                return formatAmbiguity(setName, shape, erasedWitness, a, b);
            }
            if (!allOverlap(algebra, paramsA, paramsB)) {
                continue;
            }
            Order order = compareAlternatives(algebra, a, paramsA, b, paramsB);
            if (order != Order.INCOMPARABLE) {
                continue;
            }
            List<Type> witness = new ArrayList<>(paramsA.size());
            boolean hasWitness = true;
            for (int r = 0; r < paramsA.size(); r++) {
                Type meet = staticMeet(algebra, paramsA.get(r), paramsB.get(r));
                if (meet == null || meet == Type.NOTHING) {
                    hasWitness = false;
                    break;
                }
                witness.add(meet);
            }
            if (!hasWitness) {
                continue;
            }
            if (hasMeetAlternative(
                    algebra, all, idxA, idxB, a, paramsA, b, paramsB, shape, witness)) {
                continue;
            }
            return formatAmbiguity(setName, shape, witness, a, b);
        }
        return null;
    }

    private static boolean hasMeetAlternative(
            TypeAlgebra algebra,
            List<FunctionType> all,
            int idxA,
            int idxB,
            FunctionType a,
            List<Type> paramsA,
            FunctionType b,
            List<Type> paramsB,
            CallShape shape,
            List<Type> witness) {
        for (int k = 0; k < all.size(); k++) {
            if (k == idxA || k == idxB) {
                continue;
            }
            FunctionType c = all.get(k);
            List<Type> paramsC = effectiveParamTypes(c, shape);
            if (paramsC == null || paramsC.size() != witness.size()) {
                continue;
            }
            // C must accept the witness and be strictly more specific than both A and B.
            if (!acceptsWitness(algebra, c, paramsC, witness)) {
                continue;
            }
            if (compareAlternatives(algebra, c, paramsC, a, paramsA) == Order.FIRST_BETTER
                    && compareAlternatives(algebra, c, paramsC, b, paramsB) == Order.FIRST_BETTER) {
                return true;
            }
        }
        return false;
    }

    private static boolean acceptsWitness(
            TypeAlgebra algebra, FunctionType fn, List<Type> fnParams, List<Type> witness) {
        return acceptsWitness(algebra, fn, fnParams, witness, false);
    }

    private static boolean acceptsWitness(
            TypeAlgebra algebra,
            FunctionType fn,
            List<Type> fnParams,
            List<Type> witness,
            boolean borrowAware) {
        if (fn.typeParameters().isEmpty()) {
            boolean frozenBorrowSafe = borrowAware;
            for (int i = 0; i < fnParams.size(); i++) {
                boolean borrowReadOnly = false;
                if (frozenBorrowSafe) {
                    CallableParam param = parameterAtPos(fn, i);
                    borrowReadOnly = param != null && !param.mut();
                }
                if (!paramAccepts(algebra, fnParams.get(i), witness.get(i), borrowReadOnly)) {
                    return false;
                }
            }
            return true;
        }
        return genericAccepts(algebra, fn, fnParams, witness, borrowAware);
    }

    private static CallableParam parameterAtPos(FunctionType fn, int argIndex) {
        int restIdx = fn.restIndex();
        int pIdx = (restIdx >= 0 && argIndex >= restIdx) ? restIdx : argIndex;
        List<CallableParam> params = fn.parameters();
        return pIdx >= 0 && pIdx < params.size() ? params.get(pIdx) : null;
    }

    private static List<CallShape> commonShapes(FunctionType a, FunctionType b) {
        int minPosA = minPositional(a);
        int minPosB = minPositional(b);
        int maxPosA = maxPositional(a);
        int maxPosB = maxPositional(b);
        int minPos = Math.max(minPosA, minPosB);
        int maxPos;
        if (maxPosA == Integer.MAX_VALUE && maxPosB == Integer.MAX_VALUE) {
            maxPos = Math.max(a.restIndex(), b.restIndex()) + 1;
        } else if (maxPosA == Integer.MAX_VALUE) {
            maxPos = Math.max(maxPosB, a.restIndex());
        } else if (maxPosB == Integer.MAX_VALUE) {
            maxPos = Math.max(maxPosA, b.restIndex());
        } else {
            maxPos = Math.min(maxPosA, maxPosB);
        }
        List<CallShape> shapes = new ArrayList<>();
        for (int p = minPos; p <= maxPos; p++) {
            addShapesForPosCount(a, b, p, shapes);
        }
        for (int p = Math.min(minPos - 1, maxPos); p >= 0; p--) {
            addShapesForPosCount(a, b, p, shapes);
        }
        return shapes;
    }

    private static void addShapesForPosCount(
            FunctionType a, FunctionType b, int p, List<CallShape> shapes) {
        Set<String> reqKws = new LinkedHashSet<>();
        collectRequiredNamedAfter(a, p, reqKws);
        collectRequiredNamedAfter(b, p, reqKws);
        if (!canSupplyNamed(a, p, reqKws) || !canSupplyNamed(b, p, reqKws)) {
            return;
        }
        List<String> baseKw = List.copyOf(reqKws);
        shapes.add(new CallShape(p, baseKw));
        // Also test common optional named parameters that could distinguish or create a
        // cross-ambiguity.
        Set<String> optA = availableNamedAfter(a, p, reqKws);
        Set<String> optB = availableNamedAfter(b, p, reqKws);
        List<String> commonOpts = new ArrayList<>();
        for (String name : optA) {
            if (optB.contains(name)) {
                commonOpts.add(name);
            }
        }
        for (String opt : commonOpts) {
            List<String> withOpt = new ArrayList<>(baseKw.size() + 1);
            withOpt.addAll(baseKw);
            withOpt.add(opt);
            shapes.add(new CallShape(p, withOpt));
        }
        if (commonOpts.size() >= 2 && commonOpts.size() <= 4) {
            List<String> withAll = new ArrayList<>(baseKw.size() + commonOpts.size());
            withAll.addAll(baseKw);
            withAll.addAll(commonOpts);
            shapes.add(new CallShape(p, withAll));
        }
    }

    private static int minPositional(FunctionType fn) {
        // Required positional parameters can also be passed by name! So positional count can go
        // down to 0
        // if required positional params are passed by name — wait: in commonShapes we keep required
        // positional
        // params as positional, and handle keyword-only params in reqKws.
        // Wait: what if A is (a: int, b: double) and B is (b: int, a: double)? Passed by name f(a:
        // 1, b: 1)
        // has posCount = 0, kwNames = [a, b]! Let's support posCount starting at 0 when named
        // params overlap!
        int count = 0;
        for (CallableParam p : fn.parameters()) {
            if (p.keywordOnly() || p.rest() || p.optional()) {
                break;
            }
            count++;
        }
        return count;
    }

    private static int maxPositional(FunctionType fn) {
        if (fn.restIndex() >= 0) {
            return Integer.MAX_VALUE;
        }
        int count = 0;
        for (CallableParam p : fn.parameters()) {
            if (p.keywordOnly()) {
                break;
            }
            count++;
        }
        return count;
    }

    private static void collectRequiredNamedAfter(FunctionType fn, int posCount, Set<String> out) {
        for (int i = 0; i < fn.parameters().size(); i++) {
            CallableParam p = fn.parameters().get(i);
            if (p.rest()) {
                continue;
            }
            if (p.keywordOnly()) {
                if (!p.optional() && !p.name().isEmpty()) {
                    out.add(p.name());
                }
            } else if (i >= posCount && !p.optional() && !p.name().isEmpty()) {
                out.add(p.name());
            }
        }
    }

    private static boolean canSupplyNamed(FunctionType fn, int posCount, Set<String> names) {
        for (String name : names) {
            int idx = findNamedParam(fn, name);
            if (idx < 0) {
                return false;
            }
            CallableParam p = fn.parameters().get(idx);
            if (p.rest()) {
                return false;
            }
            if (!p.keywordOnly() && idx < posCount) {
                return false;
            }
        }
        return true;
    }

    private static Set<String> availableNamedAfter(
            FunctionType fn, int posCount, Set<String> already) {
        Set<String> out = new LinkedHashSet<>();
        for (int i = 0; i < fn.parameters().size(); i++) {
            CallableParam p = fn.parameters().get(i);
            if (p.rest() || p.name().isEmpty() || already.contains(p.name())) {
                continue;
            }
            if (p.keywordOnly() || i >= posCount) {
                out.add(p.name());
            }
        }
        return out;
    }

    private static int findNamedParam(FunctionType fn, String name) {
        for (int i = 0; i < fn.parameters().size(); i++) {
            CallableParam p = fn.parameters().get(i);
            if (!p.rest() && name.equals(p.name())) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Returns the parameter types of {@code fn} at {@code shape} (positional args first, then named
     * args in {@code shape.kwNames()} order), or {@code null} if {@code fn} does not accept {@code
     * shape}.
     */
    public static List<Type> effectiveParamTypes(FunctionType fn, CallShape shape) {
        int restIdx = fn.restIndex();
        int maxPos = maxPositional(fn);
        if (shape.posCount() > maxPos) {
            return null;
        }
        List<CallableParam> params = fn.parameters();
        boolean[] filled = new boolean[params.size()];
        List<Type> types = new ArrayList<>(shape.posCount() + shape.kwNames().size());
        for (int i = 0; i < shape.posCount(); i++) {
            int pIdx = (restIdx >= 0 && i >= restIdx) ? restIdx : i;
            if (pIdx >= params.size()) {
                return null;
            }
            CallableParam p = params.get(pIdx);
            if (p.keywordOnly()) {
                return null;
            }
            if (!p.rest()) {
                filled[pIdx] = true;
            }
            types.add(p.type());
        }
        for (String name : shape.kwNames()) {
            int pIdx = findNamedParam(fn, name);
            if (pIdx < 0 || filled[pIdx]) {
                return null;
            }
            filled[pIdx] = true;
            types.add(params.get(pIdx).type());
        }
        for (int i = 0; i < params.size(); i++) {
            CallableParam p = params.get(i);
            if (!p.rest() && !p.optional() && !filled[i]) {
                return null;
            }
        }
        return types;
    }

    private static String formatAmbiguity(
            String setName, CallShape shape, List<Type> witness, FunctionType a, FunctionType b) {
        StringBuilder args = new StringBuilder();
        for (int i = 0; i < witness.size(); i++) {
            if (i > 0) {
                args.append(", ");
            }
            if (i >= shape.posCount()) {
                args.append(shape.kwNames().get(i - shape.posCount())).append(": ");
            }
            args.append(TypeDisplay.display(witness.get(i)));
        }
        return "Ambiguous overloads of "
                + setName
                + ": "
                + setName
                + "("
                + args
                + ") fits "
                + formatAlternative(a)
                + " and "
                + formatAlternative(b);
    }

    public static String formatAlternative(FunctionType fn) {
        return fn.typeParameters().isEmpty() ? "fn " + fn : fn.toString();
    }

    // ---------------------------------------------------------------- specificity ordering
    // (BIP021-D10, BIP021-D11)

    /**
     * Compares two alternatives at a common parameter shape (same arity). {@code A} is strictly
     * more specific than {@code B} when {@code B} accepts every argument list {@code A} accepts (by
     * subtyping, numeric widening, or generic instantiation) and not vice versa.
     */
    public static Order compareAlternatives(
            TypeAlgebra algebra,
            FunctionType a,
            List<Type> paramsA,
            FunctionType b,
            List<Type> paramsB) {
        boolean bAcceptsA = alternativeAccepts(algebra, b, paramsB, paramsA);
        boolean aAcceptsB = alternativeAccepts(algebra, a, paramsA, paramsB);
        if (bAcceptsA && !aAcceptsB) {
            return Order.FIRST_BETTER;
        }
        if (aAcceptsB && !bAcceptsA) {
            return Order.SECOND_BETTER;
        }
        return Order.INCOMPARABLE;
    }

    /** Whether {@code general} can accept every argument tuple that {@code specific} accepts. */
    private static boolean alternativeAccepts(
            TypeAlgebra algebra,
            FunctionType general,
            List<Type> genParams,
            List<Type> specParams) {
        if (genParams.size() != specParams.size()) {
            return false;
        }
        if (general.typeParameters().isEmpty()) {
            for (int i = 0; i < genParams.size(); i++) {
                CallableParam param = parameterAtPos(general, i);
                boolean borrowReadOnly = param != null && !param.mut();
                if (!paramAccepts(algebra, genParams.get(i), specParams.get(i), borrowReadOnly)) {
                    return false;
                }
            }
            return true;
        }
        return genericAccepts(algebra, general, genParams, specParams, true);
    }

    /**
     * Whether a generic alternative {@code general} can be instantiated to accept {@code argTypes}.
     */
    private static boolean genericAccepts(
            TypeAlgebra algebra,
            FunctionType general,
            List<Type> genParams,
            List<Type> argTypes,
            boolean borrowAware) {
        // Rename general's type vars fresh so they never collide with argTypes' own type vars.
        Map<TypeVar, Type> freshMap = new HashMap<>();
        List<TypeVar> freshVars = new ArrayList<>(general.typeParameters().size());
        for (int i = 0; i < general.typeParameters().size(); i++) {
            TypeVar tv = general.typeParameters().get(i);
            TypeVar fresh = new TypeVar(tv.owner(), tv.name(), i, null);
            freshMap.put(tv, fresh);
            freshVars.add(fresh);
        }
        // Apply bounds with fresh vars substituted (supports F-bounds).
        List<TypeVar> boundedFresh = new ArrayList<>(freshVars.size());
        Map<TypeVar, Type> finalMap = new HashMap<>();
        for (int i = 0; i < general.typeParameters().size(); i++) {
            TypeVar orig = general.typeParameters().get(i);
            Type bound = orig.bound() != null ? algebra.substitute(orig.bound(), freshMap) : null;
            TypeVar fv = new TypeVar(orig.owner(), orig.name(), i, bound, orig.isVariadic());
            boundedFresh.add(fv);
            finalMap.put(orig, fv);
        }
        Set<TypeVar> solving = new LinkedHashSet<>(boundedFresh);
        ConstraintStore store = algebra.store(solving, true);
        for (int i = 0; i < genParams.size(); i++) {
            Type pattern = algebra.substitute(genParams.get(i), finalMap);
            Type arg = argTypes.get(i);
            boolean borrowReadOnly = false;
            if (borrowAware) {
                CallableParam param = parameterAtPos(general, i);
                borrowReadOnly = param != null && !param.mut();
            }
            if (!algebra.relate(
                    arg,
                    pattern,
                    TypeAlgebra.RelateMode.ASSIGNABLE,
                    store,
                    borrowReadOnly,
                    false)) {
                return false;
            }
        }
        Map<TypeVar, Type> solved = solveConstraints(store, boundedFresh);
        for (TypeVar tv : boundedFresh) {
            Type inferred = solved.get(tv);
            if (inferred == null || inferred == Type.NOTHING) {
                continue;
            }
            if (tv.bound() != null) {
                Type bound = algebra.substitute(tv.bound(), solved);
                boolean ok =
                        tv.isVariadic()
                                ? TuplePackAlgebra.satisfiesPackBound(algebra, tv, inferred, bound)
                                : algebra.assignable(inferred, bound);
                if (!ok) {
                    return false;
                }
            }
        }
        boolean frozenBorrowSafe = borrowAware;
        // Verify each substituted parameter accepts the corresponding arg type.
        for (int i = 0; i < genParams.size(); i++) {
            Type instParam =
                    algebra.substitute(algebra.substitute(genParams.get(i), finalMap), solved);
            boolean borrowReadOnly = false;
            if (frozenBorrowSafe) {
                CallableParam param = parameterAtPos(general, i);
                borrowReadOnly = param != null && !param.mut();
            }
            if (!paramAccepts(algebra, instParam, argTypes.get(i), borrowReadOnly)) {
                return false;
            }
        }
        return true;
    }

    public static Map<TypeVar, Type> solveConstraints(ConstraintStore store, List<TypeVar> vars) {
        Map<TypeVar, Type> solved = new HashMap<>();
        for (TypeVar tv : vars) {
            Type t = store.lower(tv);
            if (t == null) {
                List<Type> ups = store.uppers(tv);
                if (!ups.isEmpty()) {
                    t = ups.get(0);
                }
            }
            if (t != null) {
                solved.put(tv, t);
            }
        }
        return solved;
    }

    /**
     * Whether a parameter of type {@code paramType} accepts an argument of type {@code argType}
     * (subtype or widening).
     */
    public static boolean paramAccepts(TypeAlgebra algebra, Type paramType, Type argType) {
        return paramAccepts(algebra, paramType, argType, false);
    }

    public static boolean paramAccepts(
            TypeAlgebra algebra, Type paramType, Type argType, boolean borrowCovariant) {
        if (paramType.equals(argType)) {
            return true;
        }
        if (borrowCovariant
                ? algebra.relate(
                        argType, paramType, TypeAlgebra.RelateMode.ASSIGNABLE, null, true, false)
                : algebra.assignable(argType, paramType)) {
            return true;
        }
        // Numeric widening along the scalar DAG (BIP011-D4, BIP033-D7).
        if (!Type.isWideningNumeric(argType, paramType)) {
            return false;
        }
        if (paramType instanceof BoundedScalarType paramBs) {
            org.babblelang.analysis.model.IntBounds argB = Type.effectiveIntBounds(argType);
            return argB != null && argB.isSubsetOf(paramBs.bounds());
        }
        return true;
    }

    // ---------------------------------------------------------------- static overlap & meet
    // (BIP021 §4.5 table)

    private static boolean allOverlap(TypeAlgebra algebra, List<Type> a, List<Type> b) {
        for (int i = 0; i < a.size(); i++) {
            if (!staticOverlaps(algebra, a.get(i), b.get(i))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Static overlap per BIP021 §4.5 table: whether some static argument type fits both {@code a}
     * and {@code b}.
     */
    public static boolean staticOverlaps(TypeAlgebra algebra, Type a, Type b) {
        return staticOverlaps(algebra, a, b, new HashSet<>());
    }

    private static boolean staticOverlaps(TypeAlgebra algebra, Type a, Type b, Set<String> active) {
        if (a == Type.ERROR
                || b == Type.ERROR
                || a == Type.NOTHING
                || b == Type.NOTHING
                || a.equals(b)) {
            return true;
        }
        if (a instanceof Type.Union || b instanceof Type.Union) {
            for (Type ma : Type.membersOf(a)) {
                for (Type mb : Type.membersOf(b)) {
                    if (staticOverlaps(algebra, ma, mb, active)) {
                        return true;
                    }
                }
            }
            return false;
        }
        if (a == Type.NULL || b == Type.NULL) {
            return a == b;
        }
        if (a == Type.ANY || b == Type.ANY) {
            return true;
        }
        if (a instanceof TypeVar tv) {
            return typeVarOverlaps(algebra, tv, b, active);
        }
        if (b instanceof TypeVar tv) {
            return typeVarOverlaps(algebra, tv, a, active);
        }
        if (a instanceof IntersectionType ia) {
            return intersectionOverlaps(algebra, ia, b, active);
        }
        if (b instanceof IntersectionType ib) {
            return intersectionOverlaps(algebra, ib, a, active);
        }
        // Numeric scalars overlap only when one widens to the other in the scalar DAG
        // (accounting for discrete scalar bounds when present).
        if (Type.isNumericScalar(a) && Type.isNumericScalar(b)) {
            if (Type.isHalfFloat(a) || Type.isHalfFloat(b)) {
                return PureOperatorRules.numericMeet(a, b) != null;
            }
            if (a instanceof BoundedScalarType || b instanceof BoundedScalarType) {
                org.babblelang.analysis.model.IntBounds ba = Type.effectiveIntBounds(a);
                org.babblelang.analysis.model.IntBounds bb = Type.effectiveIntBounds(b);
                if (ba != null && bb != null) {
                    int minRank = Math.min(Type.numericRank(a), Type.numericRank(b));
                    org.babblelang.analysis.model.PrimitiveKind minKind =
                            org.babblelang.analysis.model.PrimitiveKind.ofNumericRank(minRank);
                    return org.babblelang.analysis.model.IntBounds.meet(
                                    org.babblelang.analysis.model.IntBounds.meet(ba, bb),
                                    org.babblelang.analysis.model.IntBounds.full(minKind))
                            != null;
                }
            }
            return true;
        }
        if (Type.isPrimitiveScalar(a) && Type.isPrimitiveScalar(b)) {
            if (Type.unrefined(a) != Type.unrefined(b)) {
                return false;
            }
            if (a instanceof BoundedScalarType || b instanceof BoundedScalarType) {
                org.babblelang.analysis.model.IntBounds ba = Type.effectiveIntBounds(a);
                org.babblelang.analysis.model.IntBounds bb = Type.effectiveIntBounds(b);
                return ba != null
                        && bb != null
                        && org.babblelang.analysis.model.IntBounds.meet(ba, bb) != null;
            }
            return a.equals(b);
        }
        // Function types overlap iff they share a reachable arity and have overlapping results.
        if (a instanceof FunctionType fa && b instanceof FunctionType fb) {
            return !commonShapes(fa, fb).isEmpty()
                    && staticOverlaps(algebra, fa.result(), fb.result(), active);
        }
        if (a instanceof FunctionType || b instanceof FunctionType) {
            return false;
        }
        // Arrays: shapes must overlap; primitive elements must be equal; reference elements must
        // statically overlap.
        if (a instanceof Type.Array aa && b instanceof Type.Array ba) {
            if (TensorTypeAlgebra.areSeqShapesDisjoint(aa.shape(), ba.shape())) {
                return false;
            }
            Type ae = aa.element();
            Type be = ba.element();
            if (Type.isPrimitiveScalar(ae) || Type.isPrimitiveScalar(be)) {
                return ae.equals(be);
            }
            return staticOverlaps(algebra, ae, be, active);
        }
        if (a instanceof Type.Array || b instanceof Type.Array) {
            return algebra.assignable(a, b) || algebra.assignable(b, a);
        }
        // Slices: mirror array shape and element overlap rules.
        if (a instanceof Type.Slice sa && b instanceof Type.Slice sb) {
            if (TensorTypeAlgebra.areSeqShapesDisjoint(sa.shape(), sb.shape())) {
                return false;
            }
            Type ae = sa.element();
            Type be = sb.element();
            if (Type.isPrimitiveScalar(ae) || Type.isPrimitiveScalar(be)) {
                return ae.equals(be);
            }
            return staticOverlaps(algebra, ae, be, active);
        }
        if (a instanceof Type.Slice || b instanceof Type.Slice) {
            return algebra.assignable(a, b) || algebra.assignable(b, a);
        }
        if (a instanceof Type.FlagSet fa && b instanceof Type.FlagSet fb) {
            return fa.enumDescriptor() == fb.enumDescriptor();
        }
        if (a instanceof Type.FlagSet || b instanceof Type.FlagSet) {
            return algebra.assignable(a, b) || algebra.assignable(b, a);
        }
        // Babble classes, records, and interfaces.
        if (a instanceof InstanceType ia && b instanceof InstanceType ib) {
            if (ia.descriptor() == ib.descriptor()) {
                return typeArgsOverlap(
                        algebra,
                        ia.descriptor().kind == ClassShape.Kind.VALUE_CLASS,
                        ia.typeArguments(),
                        ib.typeArguments(),
                        active);
            }
            if (ia.descriptor().isInterface() && ib.descriptor().isInterface()) {
                return true;
            }
            if (ia.descriptor().isInterface()) {
                Type proj = algebra.projectToBabble(ib, ia.descriptor());
                return proj instanceof InstanceType pi
                        && typeArgsOverlap(
                                algebra, false, ia.typeArguments(), pi.typeArguments(), active);
            }
            if (ib.descriptor().isInterface()) {
                Type proj = algebra.projectToBabble(ia, ib.descriptor());
                return proj instanceof InstanceType pi
                        && typeArgsOverlap(
                                algebra, false, pi.typeArguments(), ib.typeArguments(), active);
            }
            // Two distinct Babble classes/records never overlap (no class inheritance).
            return false;
        }
        if (a instanceof InstanceType ia && b instanceof JavaInstanceType jb) {
            return babbleJavaOverlap(algebra, ia, jb, active);
        }
        if (a instanceof JavaInstanceType ja && b instanceof InstanceType ib) {
            return babbleJavaOverlap(algebra, ib, ja, active);
        }
        // Parameterized Java instances (including list, set, map, entry, Iterable, etc.).
        if (a instanceof JavaInstanceType ja && b instanceof JavaInstanceType jb) {
            return javaTypesOverlap(algebra, ja, jb, active);
        }
        // Core scalar vs Java interface/supertype (e.g. int vs Comparable of int, string vs
        // CharSequence).
        if (algebra.assignable(a, b) || algebra.assignable(b, a)) {
            return true;
        }
        return javaClassesCastable(JavaTypeBridge.javaClassOf(a), JavaTypeBridge.javaClassOf(b));
    }

    private static boolean typeVarOverlaps(
            TypeAlgebra algebra, TypeVar tv, Type other, Set<String> active) {
        String key = "TV:" + System.identityHashCode(tv) + ":" + other;
        if (!active.add(key)) {
            return true;
        }
        try {
            Type bound = tv.bound() != null ? tv.bound() : Type.NULLABLE_ANY;
            return staticOverlaps(algebra, bound, other, active);
        } finally {
            active.remove(key);
        }
    }

    private static boolean intersectionOverlaps(
            TypeAlgebra algebra, IntersectionType inter, Type other, Set<String> active) {
        for (Type m : inter.members()) {
            if (!staticOverlaps(algebra, m, other, active)) {
                return false;
            }
        }
        return true;
    }

    private static boolean javaClassesCastable(Class<?> ca, Class<?> cb) {
        if (ca == null || cb == null) {
            return false;
        }
        if ((org.babblelang.runtime.jvm.Range.class.isAssignableFrom(ca)
                        && java.util.Collection.class.isAssignableFrom(cb))
                || (org.babblelang.runtime.jvm.Range.class.isAssignableFrom(cb)
                        && java.util.Collection.class.isAssignableFrom(ca))) {
            return false;
        }
        return (ca.isInterface() && cb.isInterface())
                || (ca.isInterface() && !Modifier.isFinal(cb.getModifiers()))
                || (cb.isInterface() && !Modifier.isFinal(ca.getModifiers()));
    }

    private static boolean babbleJavaOverlap(
            TypeAlgebra algebra, InstanceType bi, JavaInstanceType ji, Set<String> active) {
        if (ji.type().isInterface()) {
            if (bi.descriptor().isInterface()) {
                return true;
            }
            Type proj = algebra.projectToJava(bi, ji.type());
            return proj instanceof JavaInstanceType pj
                    && typeArgsOverlap(
                            algebra,
                            isCovariantJavaClass(ji.type()),
                            pj.typeArguments(),
                            ji.typeArguments(),
                            active);
        }
        return (bi.descriptor().isInterface() && !Modifier.isFinal(ji.type().getModifiers()))
                || ji.type() == Object.class;
    }

    private static boolean javaTypesOverlap(
            TypeAlgebra algebra, JavaInstanceType ja, JavaInstanceType jb, Set<String> active) {
        Class<?> ca = ja.type();
        Class<?> cb = jb.type();
        if (ca == cb) {
            return typeArgsOverlap(
                    algebra,
                    isCovariantJavaClass(ca),
                    ja.typeArguments(),
                    jb.typeArguments(),
                    active);
        }
        if (ca.isAssignableFrom(cb)) {
            return javaSuperOverlap(algebra, ja, jb, active);
        }
        if (cb.isAssignableFrom(ca)) {
            return javaSuperOverlap(algebra, jb, ja, active);
        }
        return javaClassesCastable(ca, cb);
    }

    private static boolean javaSuperOverlap(
            TypeAlgebra algebra, JavaInstanceType sup, JavaInstanceType sub, Set<String> active) {
        Type proj = algebra.projectToJava(sub, sup.type());
        return !(proj instanceof JavaInstanceType pj)
                || typeArgsOverlap(
                        algebra,
                        isCovariantJavaClass(sup.type()),
                        sup.typeArguments(),
                        pj.typeArguments(),
                        active);
    }

    private static boolean isCovariantJavaClass(Class<?> cls) {
        return cls == java.util.Map.Entry.class
                || cls == Iterable.class
                || cls == java.util.Iterator.class
                || cls == org.babblelang.runtime.jvm.Range.class;
    }

    private static boolean typeArgsOverlap(
            TypeAlgebra algebra,
            boolean covariant,
            List<Type> argsA,
            List<Type> argsB,
            Set<String> active) {
        if (argsA.isEmpty() || argsB.isEmpty() || argsA.size() != argsB.size()) {
            return true;
        }
        for (int i = 0; i < argsA.size(); i++) {
            Type ta = argsA.get(i);
            Type tb = argsB.get(i);
            boolean ok =
                    (covariant || ta instanceof TypeVar || tb instanceof TypeVar)
                            ? staticOverlaps(algebra, ta, tb, active)
                            : ta.equals(tb);
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    /**
     * Computes a static witness type that fits both {@code a} and {@code b} (their static meet), or
     * {@code null} if they do not statically overlap.
     */
    public static Type staticMeet(TypeAlgebra algebra, Type a, Type b) {
        return staticMeet(algebra, a, b, new HashSet<>());
    }

    private static Type staticMeet(TypeAlgebra algebra, Type a, Type b, Set<String> active) {
        if (!staticOverlaps(algebra, a, b)) {
            return null;
        }
        if (a.equals(b)) {
            return a;
        }
        if (a == Type.NULL || b == Type.NULL) {
            Type other = a == Type.NULL ? b : a;
            return Type.containsNull(other) ? Type.NULL : null;
        }
        if (a == Type.ANY || b == Type.ANY) {
            Type nonNull = Type.withoutNull(a == Type.ANY ? b : a);
            return nonNull != Type.NOTHING ? nonNull : null;
        }
        if (a instanceof TypeVar tv) {
            return typeVarMeet(algebra, tv, b, active);
        }
        if (b instanceof TypeVar tv) {
            return typeVarMeet(algebra, tv, a, active);
        }
        if (a instanceof Type.Union || b instanceof Type.Union) {
            // Prefer non-null witness when available.
            Type nullWitness = null;
            for (Type x : Type.membersOf(a)) {
                for (Type y : Type.membersOf(b)) {
                    Type m = staticMeet(algebra, x, y, active);
                    if (m != null && m != Type.NOTHING) {
                        if (m == Type.NULL) {
                            nullWitness = m;
                        } else {
                            return m;
                        }
                    }
                }
            }
            return nullWitness;
        }
        if (Type.isNumericScalar(a) && Type.isNumericScalar(b)) {
            if (Type.isHalfFloat(a) || Type.isHalfFloat(b)) {
                return PureOperatorRules.numericMeet(a, b);
            }
            if (a instanceof BoundedScalarType || b instanceof BoundedScalarType) {
                org.babblelang.analysis.model.IntBounds ba = Type.effectiveIntBounds(a);
                org.babblelang.analysis.model.IntBounds bb = Type.effectiveIntBounds(b);
                if (ba != null && bb != null) {
                    int minRank = Math.min(Type.numericRank(a), Type.numericRank(b));
                    org.babblelang.analysis.model.PrimitiveKind minKind =
                            org.babblelang.analysis.model.PrimitiveKind.ofNumericRank(minRank);
                    org.babblelang.analysis.model.IntBounds met =
                            org.babblelang.analysis.model.IntBounds.meet(
                                    org.babblelang.analysis.model.IntBounds.meet(ba, bb),
                                    org.babblelang.analysis.model.IntBounds.full(minKind));
                    return met == null ? null : Type.bounded(minKind, met);
                }
            }
            return Type.numericRank(a) <= Type.numericRank(b) ? a : b;
        }
        if (Type.unrefined(a) == Type.CHAR && Type.unrefined(b) == Type.CHAR) {
            org.babblelang.analysis.model.IntBounds ba = Type.effectiveIntBounds(a);
            org.babblelang.analysis.model.IntBounds bb = Type.effectiveIntBounds(b);
            org.babblelang.analysis.model.IntBounds met =
                    org.babblelang.analysis.model.IntBounds.meet(ba, bb);
            return met == null ? null : Type.bounded(Type.CHAR, met);
        }
        if (paramAccepts(algebra, b, a)) {
            return a;
        }
        if (paramAccepts(algebra, a, b)) {
            return b;
        }
        // Two interfaces (or intersections of interfaces) meet at their intersection A & B
        // (BIP022).
        if (isInterfaceLike(a) && isInterfaceLike(b)) {
            return Type.intersection(a, b);
        }
        return a;
    }

    private static Type typeVarMeet(
            TypeAlgebra algebra, TypeVar tv, Type other, Set<String> active) {
        String key = "M:" + System.identityHashCode(tv) + ":" + other;
        if (!active.add(key)) {
            return other;
        }
        try {
            Type bound = tv.bound() != null ? tv.bound() : Type.NULLABLE_ANY;
            return staticMeet(algebra, bound, other, active);
        } finally {
            active.remove(key);
        }
    }

    public static boolean isInterfaceLike(Type t) {
        if (t instanceof InstanceType i) {
            return i.descriptor().isInterface();
        }
        if (t instanceof JavaInstanceType j) {
            return j.type().isInterface();
        }
        return t instanceof IntersectionType;
    }

    // ---------------------------------------------------------------- target-type selection &
    // signature key (BIP021-D12)

    /**
     * Picks the index of the most specific alternative in {@code set} assignable to {@code target},
     * or {@code -1} if none matches.
     */
    public static int selectAlternativeForFunction(
            TypeAlgebra algebra,
            Type.Overloaded set,
            FunctionType target,
            boolean checkingEffects) {
        List<FunctionType> alts = set.alternatives();
        List<Type> targetParams = target.parameters().stream().map(CallableParam::type).toList();
        int best = -1;
        for (int i = 0; i < alts.size(); i++) {
            FunctionType alt = alts.get(i);
            if (!algebra.functionRelates(alt, target, checkingEffects)) {
                continue;
            }
            if (best < 0) {
                best = i;
            } else {
                CallShape shape = new CallShape(targetParams.size(), List.of());
                List<Type> pa = effectiveParamTypes(alt, shape);
                List<Type> pb = effectiveParamTypes(alts.get(best), shape);
                if (pa != null
                        && pb != null
                        && compareAlternatives(algebra, alt, pa, alts.get(best), pb)
                                == Order.FIRST_BETTER) {
                    best = i;
                }
            }
        }
        return best;
    }

    /**
     * Picks the index of the most specific alternative in {@code set} assignable to the functional
     * Java interface {@code samInterface}, or {@code -1} if none matches.
     */
    public static int selectAlternativeForSam(
            TypeAlgebra algebra, Type.Overloaded set, JavaInstanceType samInterface) {
        List<FunctionType> alts = set.alternatives();
        int best = -1;
        for (int i = 0; i < alts.size(); i++) {
            FunctionType alt = alts.get(i);
            if (!algebra.assignable(alt, samInterface)) {
                continue;
            }
            if (best < 0) {
                best = i;
            } else {
                FunctionType prev = alts.get(best);
                if (alt.parameters().size() == prev.parameters().size()) {
                    List<Type> pa = alt.parameters().stream().map(CallableParam::type).toList();
                    List<Type> pb = prev.parameters().stream().map(CallableParam::type).toList();
                    if (compareAlternatives(algebra, alt, pa, prev, pb) == Order.FIRST_BETTER) {
                        best = i;
                    }
                }
            }
        }
        return best;
    }

    /**
     * Picks the index of the most specific alternative in {@code set} accepting a Java interface
     * method's parameter types (BIP021-D13), or {@code -1} if none matches. Tries exact Java
     * nullability first, then falls back to non-null at {@code UNSPECIFIED} positions when needed.
     */
    public static int selectAlternativeForJavaMethod(
            TypeAlgebra algebra,
            Type.Overloaded set,
            java.lang.reflect.Method jm,
            List<Type> javaParamTypes,
            List<Type> fallbackParamTypes) {
        int match = matchJavaMethodPass(algebra, set, jm, javaParamTypes);
        if (match >= 0 || fallbackParamTypes == null) {
            return match;
        }
        return matchJavaMethodPass(algebra, set, jm, fallbackParamTypes);
    }

    private static int matchJavaMethodPass(
            TypeAlgebra algebra,
            Type.Overloaded set,
            java.lang.reflect.Method jm,
            List<Type> paramTypes) {
        List<FunctionType> alts = set.alternatives();
        int count = paramTypes.size();
        CallShape shape = new CallShape(count, List.of());
        List<Integer> matchedIdx = new ArrayList<>();
        List<List<Type>> matchedEff = new ArrayList<>();
        for (int i = 0; i < alts.size(); i++) {
            FunctionType alt = alts.get(i);
            List<Type> eff = effectiveParamTypes(alt, shape);
            if (eff != null && acceptsWitness(algebra, alt, eff, paramTypes)) {
                matchedIdx.add(i);
                matchedEff.add(eff);
                continue;
            }
            if (jm.isVarArgs() && count > 0 && alt.restIndex() == count - 1) {
                Type last = Type.withoutNull(paramTypes.get(count - 1));
                if (last instanceof Type.Array arr) {
                    List<Type> expanded = new ArrayList<>(count);
                    List<Type> effVar = new ArrayList<>(count);
                    for (int j = 0; j < count - 1; j++) {
                        expanded.add(paramTypes.get(j));
                        effVar.add(alt.parameters().get(j).type());
                    }
                    expanded.add(arr.element());
                    effVar.add(alt.parameters().get(count - 1).type());
                    if (acceptsWitness(algebra, alt, effVar, expanded)) {
                        matchedIdx.add(i);
                        matchedEff.add(effVar);
                    }
                }
            }
        }
        return pickMostSpecificIndex(algebra, alts, matchedIdx, matchedEff);
    }

    /**
     * Picks the index of the most specific alternative in {@code set} accepting positional {@code
     * argTypes}, or {@code -1}.
     */
    public static int selectAlternativeForPositionalArgs(
            TypeAlgebra algebra, Type.Overloaded set, List<Type> argTypes) {
        List<FunctionType> alts = set.alternatives();
        CallShape shape = new CallShape(argTypes.size(), List.of());
        List<Integer> matchedIdx = new ArrayList<>();
        List<List<Type>> matchedEff = new ArrayList<>();
        for (int i = 0; i < alts.size(); i++) {
            FunctionType alt = alts.get(i);
            List<Type> eff = effectiveParamTypes(alt, shape);
            if (eff != null && acceptsWitness(algebra, alt, eff, argTypes, true)) {
                matchedIdx.add(i);
                matchedEff.add(eff);
            }
        }
        return pickMostSpecificIndex(algebra, alts, matchedIdx, matchedEff);
    }

    private static int pickMostSpecificIndex(
            TypeAlgebra algebra,
            List<FunctionType> alts,
            List<Integer> matchedIdx,
            List<List<Type>> matchedEff) {
        if (matchedIdx.isEmpty()) {
            return -1;
        }
        int bestPos = -1;
        for (int i = 0; i < matchedIdx.size(); i++) {
            boolean beaten = false;
            FunctionType cand = alts.get(matchedIdx.get(i));
            List<Type> candEff = matchedEff.get(i);
            for (int j = 0; j < matchedIdx.size(); j++) {
                if (i == j) {
                    continue;
                }
                FunctionType other = alts.get(matchedIdx.get(j));
                if (compareAlternatives(algebra, other, matchedEff.get(j), cand, candEff)
                        == Order.FIRST_BETTER) {
                    beaten = true;
                    break;
                }
            }
            if (!beaten) {
                if (bestPos >= 0) {
                    return -1;
                }
                bestPos = i;
            }
        }
        return bestPos >= 0 ? matchedIdx.get(bestPos) : -1;
    }

    /**
     * Fully qualified Java method signature for BIP021 §4.8 diagnostics, e.g. {@code
     * java.lang.Appendable.append(java.lang.CharSequence, int, int)}.
     */
    public static String javaMethodSignature(java.lang.reflect.Method method) {
        StringBuilder sb =
                new StringBuilder(method.getDeclaringClass().getName())
                        .append('.')
                        .append(method.getName())
                        .append('(');
        Class<?>[] params = method.getParameterTypes();
        for (int i = 0; i < params.length; i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(params[i].getTypeName());
        }
        return sb.append(')').toString();
    }

    /**
     * Canonical signature key for {@link org.babblelang.runtime.jvm.OverloadSet#select(String)}.
     */
    public static String signatureKey(FunctionType fn) {
        StringBuilder sb = new StringBuilder();
        List<CallableParam> params = fn.parameters();
        for (int i = 0; i < params.size(); i++) {
            if (i > 0) {
                sb.append(';');
            }
            sb.append(paramDescriptor(params.get(i).type()));
        }
        sb.append('#').append(fn.restIndex());
        return sb.toString();
    }

    /**
     * Runtime type descriptor for a parameter type (used in {@link
     * org.babblelang.runtime.jvm.OverloadSet}).
     */
    public static String paramDescriptor(Type type) {
        if (type == null
                || type == Type.ERROR
                || type == Type.NULLABLE_ANY
                || type instanceof TypeVar) {
            return "";
        }
        String desc = PureOperatorRules.runtimeDescriptor(type);
        return desc != null ? desc : "";
    }

    /** Parameter descriptors array for runtime {@link org.babblelang.common.OverloadAltMeta}. */
    public static String[] paramDescriptors(FunctionType fn) {
        List<CallableParam> params = fn.parameters();
        String[] descs = new String[params.size()];
        for (int i = 0; i < params.size(); i++) {
            descs[i] = paramDescriptor(params.get(i).type());
        }
        return descs;
    }

    /**
     * Runtime type-test descriptor list for one union-split component (supports {@code null} and
     * {@code A & B}).
     */
    public static List<String> runtimeTestDescriptors(Type component) {
        if (component == Type.NULL) {
            return List.of("null");
        }
        Type base = component;
        if (base instanceof IntersectionType inter) {
            List<String> descs = new ArrayList<>(inter.members().size());
            for (Type m : inter.members()) {
                String d = PureOperatorRules.runtimeDescriptor(m);
                if (d != null) {
                    descs.add(d);
                }
            }
            return descs;
        }
        String d = PureOperatorRules.runtimeDescriptor(base);
        return d != null ? List.of(d) : List.of();
    }

    /**
     * Checks whether two distinct split components {@code ca} and {@code cb} (that select different
     * alternatives) can be reliably told apart at runtime (BIP021-D11 #4).
     *
     * <p>Returns {@code true} if they are runtime-disjoint ({@code !overlapsErased}), OR if both
     * have concrete runtime test descriptors and one is strictly more specific than the other (e.g.
     * {@code Shape & Named} vs {@code Shape}, or {@code Circle} vs {@code Shape}) with distinct
     * runtime test descriptors (so erased generics like {@code list of int} vs {@code list of
     * string} return {@code false}).
     */
    public static boolean runtimeDistinguishable(TypeAlgebra algebra, Type ca, Type cb) {
        if (!algebra.overlapsErased(ca, cb)) {
            return true;
        }
        // Two functions or any TypeVar are never distinguishable at runtime.
        Type ua = ca;
        Type ub = cb;
        if (ua instanceof TypeVar
                || ub instanceof TypeVar
                || ua instanceof FunctionType
                || ub instanceof FunctionType
                || ua instanceof Type.Overloaded
                || ub instanceof Type.Overloaded
                || ua == Type.ANY
                || ub == Type.ANY) {
            return false;
        }
        List<String> da = runtimeTestDescriptors(ca);
        List<String> db = runtimeTestDescriptors(cb);
        if (da.isEmpty() || db.isEmpty() || new HashSet<>(da).equals(new HashSet<>(db))) {
            return false;
        }
        // Must be strictly ordered by specificity so testing the more specific one first is sound.
        boolean aSubB = algebra.assignable(ca, cb);
        boolean bSubA = algebra.assignable(cb, ca);
        return aSubB != bSubA;
    }

    public static String formatCandidates(List<FunctionType> alternatives) {
        return alternatives.stream()
                .map(OverloadSolver::formatParamList)
                .collect(Collectors.joining(", "));
    }

    private static String formatParamList(FunctionType fn) {
        String s = TypeDisplay.display(fn);
        int open = s.indexOf('(');
        int close = s.lastIndexOf(')');
        return open >= 0 && close > open ? s.substring(open, close + 1) : s;
    }
}
