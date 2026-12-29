package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.BoundedScalarType;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.CoreCollectionSpec;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.IntersectionType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.TupleType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.types.ConstraintStore;
import org.babblelang.analysis.types.TypeAlgebra;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstType;

/**
 * Core collection and array factory call typing extracted from {@link CallSolver} (BIP027-I1):
 * {@code array}, {@code array.of}, {@code entry}, {@code list}, {@code set}, {@code sortedset},
 * {@code map}, and {@code sortedmap}, with unified container factory checking.
 */
final class CollectionCallChecker {
    private final TypeChecker checker;

    CollectionCallChecker(TypeChecker checker) {
        this.checker = checker;
    }

    Type coreCollectionCall(
            String kind,
            List<Type> explicitArgs,
            List<Capability> explicitCaps,
            AstExpr.Call ctx,
            Type expected) {
        if ("array".equals(kind)) {
            Capability explicitElemCap =
                    explicitCaps != null && explicitCaps.size() == 1
                            ? explicitCaps.getFirst()
                            : null;
            return checkArrayCall(explicitArgs, explicitElemCap, ctx, expected);
        }
        if ("tuple".equals(kind)) {
            TupleType explicitTuple =
                    explicitArgs != null
                                    && explicitArgs.size() == 1
                                    && explicitArgs.getFirst() instanceof TupleType t
                            ? t
                            : null;
            return TupleTypeChecker.checkTupleCall(checker, explicitTuple, ctx, expected);
        }
        CoreCollectionSpec spec = CoreCollectionSpec.of(kind);
        List<AstExpr.CallArg> args = ctx.args();
        List<Type> expectedTypeArgs =
                extractExpectedCollectionArgs(expected, spec.backingInterface, spec.typeArity);
        List<Capability> expectedCaps =
                extractExpectedCollectionCaps(expected, spec.backingInterface, spec.typeArity);
        List<Capability> resolvedCaps =
                explicitCaps != null && explicitCaps.size() == spec.typeArity
                        ? explicitCaps
                        : expectedCaps;
        if (spec == CoreCollectionSpec.ENTRY) {
            return checkEntryCall(args, explicitArgs, expectedTypeArgs, resolvedCaps, ctx);
        }
        return checkContainerFactoryCall(
                spec, args, explicitArgs, expectedTypeArgs, resolvedCaps, ctx);
    }

    Type arrayOfCall(Type.ArrayOfFactory factory, AstExpr.Call ctx, Type expected) {
        if (!factory.shape().isDefault1D()) {
            return ArraySliceCallTyping.callShapedArrayOf(checker, factory, ctx);
        }
        List<AstExpr.CallArg> args = ctx.args();
        for (AstExpr.CallArg arg : args) {
            String name = arg.label();
            if (name != null) {
                synthAll(args);
                checker.warn("No such parameter: " + name, ctx);
                return Type.ERROR;
            }
        }
        Type explicitElem = factory.element();
        Type expectedElem = explicitElem == null ? extractExpectedArrayElement(expected) : null;
        Capability expectedElemCap =
                explicitElem != null
                        ? factory.elementCapability()
                        : extractExpectedArrayElementCap(expected);
        Type hintElem = explicitElem != null ? explicitElem : expectedElem;

        if (args.isEmpty()) {
            if (hintElem == null) {
                checker.warn("Missing type: cannot infer type arguments for array", ctx);
                return Type.ERROR;
            }
            if (dependsOnTypeVar(hintElem)) {
                checker.warn("Generic array creation: " + new Type.Array(hintElem), ctx);
                return Type.ERROR;
            }
            org.babblelang.analysis.model.TensorShape zeroShape =
                    new org.babblelang.analysis.model.TensorShape(
                            List.of(
                                    new org.babblelang.analysis.model.TensorShape.ShapeItem.Axis(
                                            null,
                                            new org.babblelang.analysis.model.TensorShape.DimExpr
                                                    .Const(0))));
            return expectedElemCap != null
                    ? new Type.Array(hintElem, zeroShape, expectedElemCap)
                    : new Type.Array(hintElem, zeroShape);
        }

        List<AstExpr> exprs = new ArrayList<>(args.size());
        List<Type> actuals = new ArrayList<>(args.size());
        for (AstExpr.CallArg arg : args) {
            exprs.add(arg.value());
            actuals.add(checker.check(arg.value(), hintElem));
        }

        Type elem;
        if (explicitElem != null) {
            elem = explicitElem;
            for (int i = 0; i < exprs.size(); i++) {
                checker.subsumes(exprs.get(i), actuals.get(i), elem);
            }
        } else if (expectedElem != null && allAssignable(exprs, actuals, expectedElem)) {
            elem = expectedElem;
            for (int i = 0; i < exprs.size(); i++) {
                checker.coerce(exprs.get(i), actuals.get(i), elem);
            }
        } else {
            elem = Type.unrefined(actuals.getFirst());
            for (int i = 1; i < actuals.size(); i++) {
                elem = checker.algebra.join(elem, Type.unrefined(actuals.get(i)));
                if (elem == null) {
                    return Type.ERROR;
                }
            }
            if (Type.isUnresolved(elem)) {
                return Type.ERROR;
            }
            for (int i = 0; i < exprs.size(); i++) {
                checker.coerce(exprs.get(i), actuals.get(i), elem);
            }
        }

        if (dependsOnTypeVar(elem)) {
            checker.warn("Generic array creation: " + new Type.Array(elem), ctx);
            return Type.ERROR;
        }
        org.babblelang.analysis.model.TensorShape ofShape =
                new org.babblelang.analysis.model.TensorShape(
                        List.of(
                                new org.babblelang.analysis.model.TensorShape.ShapeItem.Axis(
                                        null,
                                        new org.babblelang.analysis.model.TensorShape.DimExpr.Const(
                                                args.size()))));
        return expectedElemCap != null
                ? new Type.Array(elem, ofShape, expectedElemCap)
                : new Type.Array(elem, ofShape);
    }

    private boolean isMultiDimSecondArg(AstExpr.CallArg arg1) {
        if (arg1.label() != null || arg1.spread()) {
            return false;
        }
        AstExpr expr = CallableTyper.unwrapSingleExprBlocks(arg1.value());
        if (expr instanceof AstExpr.Fn fn) {
            return fn.params().size() >= 2;
        }
        Type t = checker.synth(arg1.value());
        return Type.isIntegralScalar(t);
    }

    private void synthAll(List<AstExpr.CallArg> args) {
        for (AstExpr.CallArg arg : args) {
            checker.synth(arg.value());
        }
    }

    private List<Type> extractExpectedCollectionArgs(
            Type expected, Class<?> targetClass, int arity) {
        if (expected == null || expected == Type.ERROR || expected == Type.NOTHING) {
            return null;
        }
        Type base = Type.withoutNull(expected);
        if (base instanceof JavaInstanceType ji) {
            Type projected =
                    checker.algebra.projectToJava(
                            new JavaInstanceType(targetClass, List.of()), ji.type());
            if (projected != null
                    && ji.typeArguments().size() == arity
                    && ji.type().isAssignableFrom(targetClass)) {
                return ji.typeArguments();
            }
            if (arity == 1
                    && (ji.type() == Iterable.class || ji.type() == Collection.class)
                    && ji.typeArguments().size() == 1) {
                return ji.typeArguments();
            }
        }
        return null;
    }

    private List<Capability> extractExpectedCollectionCaps(
            Type expected, Class<?> targetClass, int arity) {
        if (expected == null || expected == Type.ERROR || expected == Type.NOTHING) {
            return null;
        }
        Type base = Type.withoutNull(expected);
        if (base instanceof JavaInstanceType ji && ji.typeArgCapabilities().size() == arity) {
            if (ji.type().isAssignableFrom(targetClass)
                    || (arity == 1
                            && (ji.type() == Iterable.class || ji.type() == Collection.class))) {
                List<Capability> out = new ArrayList<>(arity);
                for (Capability c : ji.typeArgCapabilities()) {
                    out.add(c.isBorrowed() ? Capability.CONST_SHARED : c);
                }
                return out;
            }
        }
        return null;
    }

    private static Capability extractExpectedArrayElementCap(Type expected) {
        if (expected == null || expected == Type.ERROR || expected == Type.NOTHING) {
            return null;
        }
        Type base = Type.withoutNull(expected);
        if (base instanceof Type.Array arr) {
            Capability c = arr.elementCapability();
            return c.isBorrowed() ? Capability.CONST_SHARED : c;
        }
        return null;
    }

    private Type extractExpectedArrayElement(Type expected) {
        if (expected == null || expected == Type.ERROR || expected == Type.NOTHING) {
            return null;
        }
        Type base = Type.withoutNull(expected);
        if (base instanceof Type.Array arr && !Type.hasSyntheticTypeVar(arr.element())) {
            return arr.element();
        }
        return null;
    }

    static boolean dependsOnTypeVar(Type t) {
        return switch (t) {
            case TypeVar ignored -> true;
            case Type.Array a -> dependsOnTypeVar(a.element());
            case Type.Union u ->
                    u.members().stream().anyMatch(CollectionCallChecker::dependsOnTypeVar);
            case IntersectionType i ->
                    i.members().stream().anyMatch(CollectionCallChecker::dependsOnTypeVar);
            default -> false;
        };
    }

    static boolean hasDefaultElement(Type elem) {
        return org.babblelang.analysis.types.PureOperatorRules.hasDefaultElement(elem);
    }

    private Type checkArrayCall(
            List<Type> explicitArgs, Capability explicitElemCap, AstExpr.Call ctx, Type expected) {
        List<AstExpr.CallArg> args = ctx.args();
        Type explicitElem =
                explicitArgs != null && explicitArgs.size() == 1 ? explicitArgs.getFirst() : null;
        Type expectedElem = explicitElem == null ? extractExpectedArrayElement(expected) : null;
        Capability elemCap =
                explicitElemCap != null
                        ? explicitElemCap
                        : extractExpectedArrayElementCap(expected);
        Type hintElem = explicitElem != null ? explicitElem : expectedElem;

        if (args.isEmpty()) {
            checker.warn("Missing parameter: size", ctx);
            return Type.ERROR;
        }
        if (args.size() > 2
                || (args.size() == 2
                        && !"init".equals(args.get(1).label())
                        && !"from".equals(args.get(0).label())
                        && isMultiDimSecondArg(args.get(1)))) {
            return ArraySliceCallTyping.callMultiDimArrayFactory(
                    checker, explicitElem, elemCap, ctx, expected);
        }

        AstExpr.CallArg arg0 = args.getFirst();
        String name0 = arg0.label();
        if (args.size() == 2) {
            if (name0 != null) {
                synthAll(args);
                checker.warn("No such parameter: " + name0, ctx);
                return Type.ERROR;
            }
            Type lenType = checker.check(arg0.value(), Type.INT);
            checker.subsumes(arg0.value(), lenType, Type.INT);
            AstExpr.CallArg arg1 = args.get(1);
            String name1 = arg1.label();
            if ("init".equals(name1)) {
                Type initType = checker.check(arg1.value(), hintElem);
                Type elem;
                if (explicitElem != null) {
                    elem = explicitElem;
                    checker.subsumes(arg1.value(), initType, elem);
                } else if (expectedElem != null
                        && StaticScalarBounds.isAssignable(
                                checker, arg1.value(), initType, expectedElem)) {
                    elem = expectedElem;
                    checker.coerce(arg1.value(), initType, elem);
                } else {
                    if (Type.isUnresolved(initType)) {
                        return Type.ERROR;
                    }
                    elem = Type.unrefined(initType);
                }
                if (dependsOnTypeVar(elem)) {
                    checker.warn("Generic array creation: " + new Type.Array(elem), ctx);
                    return Type.ERROR;
                }
                if (elemCap != null && elemCap.isUnique() && !checker.isDeeplyImmutable(elem)) {
                    checker.warn(
                            "Cannot initialize unique elements from a single init value: "
                                    + new Type.Array(elem, elemCap),
                            arg1.value());
                    return Type.ERROR;
                }
                org.babblelang.analysis.model.TensorShape s1 =
                        new org.babblelang.analysis.model.TensorShape(
                                List.of(
                                        new org.babblelang.analysis.model.TensorShape.ShapeItem
                                                .Axis(
                                                null,
                                                ArraySliceCallTyping.extractSeqDim(
                                                        checker, arg0.value()))));
                return elemCap != null
                        ? new Type.Array(elem, s1, elemCap)
                        : new Type.Array(elem, s1);
            }
            if (name1 == null) {
                Type expectedFn =
                        hintElem != null
                                ? new FunctionType(
                                        List.of(new CallableParam("i", Type.INT, false)), hintElem)
                                : new FunctionType(
                                        List.of(new CallableParam("i", Type.INT, false)),
                                        Type.NULLABLE_ANY);
                Type fnType = checker.check(arg1.value(), expectedFn);
                if (Type.isUnresolved(fnType)) {
                    return hintElem != null ? new Type.Array(hintElem) : Type.ERROR;
                }
                Type retType = extractArrayInitFnReturn(fnType, arg1.value());
                if (retType == Type.ERROR) {
                    return Type.ERROR;
                }
                Type elem;
                if (explicitElem != null) {
                    elem = explicitElem;
                    checker.subsumes(arg1.value(), retType, elem);
                } else if (expectedElem != null
                        && checker.algebra.assignable(retType, expectedElem)) {
                    elem = expectedElem;
                } else {
                    elem = Type.unrefined(retType);
                }
                if (dependsOnTypeVar(elem)) {
                    checker.warn("Generic array creation: " + new Type.Array(elem), ctx);
                    return Type.ERROR;
                }
                org.babblelang.analysis.model.TensorShape s1 =
                        new org.babblelang.analysis.model.TensorShape(
                                List.of(
                                        new org.babblelang.analysis.model.TensorShape.ShapeItem
                                                .Axis(
                                                null,
                                                ArraySliceCallTyping.extractSeqDim(
                                                        checker, arg0.value()))));
                return elemCap != null
                        ? new Type.Array(elem, s1, elemCap)
                        : new Type.Array(elem, s1);
            }
            synthAll(args);
            checker.warn("No such parameter: " + name1, ctx);
            return Type.ERROR;
        }
        if ("from".equals(name0)) {
            Type fromHint =
                    hintElem != null
                            ? new JavaInstanceType(Iterable.class, List.of(hintElem))
                            : null;
            Type srcType = checker.check(arg0.value(), fromHint);
            if (Type.isUnresolved(srcType)) {
                return hintElem != null ? new Type.Array(hintElem) : Type.ERROR;
            }
            Type srcElem =
                    srcType instanceof Type.Array sa
                            ? sa.element()
                            : extractIterableElement(srcType);
            if (srcElem == null) {
                checker.warn(
                        "Type error: expected iterable or array, got " + srcType, arg0.value());
                return Type.ERROR;
            }
            Type elem = hintElem != null ? hintElem : srcElem;
            if (hintElem != null
                    && !Type.isUnresolved(srcElem)
                    && !checker.algebra.assignable(srcElem, hintElem)) {
                checker.warn(
                        "Type error: expected " + hintElem + " elements, got " + srcElem,
                        arg0.value());
                return Type.ERROR;
            }
            if (dependsOnTypeVar(elem)) {
                checker.warn("Generic array creation: " + new Type.Array(elem), ctx);
                return Type.ERROR;
            }
            Capability srcElemCap = extractSourceElementCapability(srcType);
            if (elemCap != null
                    && srcElemCap != null
                    && Capability.implicitTransfer(srcElemCap, elemCap) == null
                    && !checker.isDeeplyImmutable(elem)) {
                checker.warn(
                        "Type error: expected "
                                + elemCap.display()
                                + " "
                                + elem
                                + " elements, got "
                                + srcElemCap.display()
                                + " "
                                + srcElem,
                        arg0.value());
                return Type.ERROR;
            }
            Capability outCap =
                    elemCap != null
                            ? elemCap
                            : (srcElemCap != null && srcElemCap.isMut()
                                    ? Capability.MUT_SHARED
                                    : null);
            return outCap != null ? new Type.Array(elem, outCap) : new Type.Array(elem);
        }

        if (name0 == null) {
            Type lenType = checker.check(arg0.value(), Type.INT);
            checker.subsumes(arg0.value(), lenType, Type.INT);
            Type elem = hintElem;
            if (elem == null) {
                checker.warn("Missing type: cannot infer type arguments for array", ctx);
                return Type.ERROR;
            }
            if (dependsOnTypeVar(elem)) {
                checker.warn("Generic array creation: " + new Type.Array(elem), ctx);
                return Type.ERROR;
            }
            if (!Type.isUnresolved(elem) && !hasDefaultElement(elem)) {
                String reason =
                        elem instanceof BoundedScalarType
                                ? "does not include 0"
                                : "has non-null elements";
                checker.warn("No default element: " + new Type.Array(elem) + " " + reason, ctx);
                return Type.ERROR;
            }
            org.babblelang.analysis.model.TensorShape s1 =
                    new org.babblelang.analysis.model.TensorShape(
                            List.of(
                                    new org.babblelang.analysis.model.TensorShape.ShapeItem.Axis(
                                            null,
                                            ArraySliceCallTyping.extractSeqDim(
                                                    checker, arg0.value()))));
            return elemCap != null ? new Type.Array(elem, s1, elemCap) : new Type.Array(elem, s1);
        }

        synthAll(args);
        checker.warn("No such parameter: " + name0, ctx);
        return Type.ERROR;
    }

    private Type extractArrayInitFnReturn(Type fnType, AstExpr at) {
        if (fnType instanceof FunctionType f) {
            int required = 0;
            int max = f.parameters().size();
            boolean hasRest = false;
            for (CallableParam p : f.parameters()) {
                if (p.rest()) {
                    hasRest = true;
                    break;
                }
                if (!p.optional()) {
                    required++;
                }
            }
            if (required > 1 || (!hasRest && max < 1)) {
                checker.warn(
                        "Type error: expected fn (int): T for array initializer, got " + fnType,
                        at);
                return Type.ERROR;
            }
            Type p0 = f.parameters().getFirst().type();
            if (!checker.algebra.assignable(Type.INT, p0)) {
                checker.warn(
                        "Type error: array initializer parameter must accept int, got " + p0, at);
                return Type.ERROR;
            }
            return f.result();
        }
        if (fnType instanceof Type.Overloaded ov) {
            for (FunctionType f : ov.alternatives()) {
                if (f.parameters().size() >= 1
                        && !f.parameters().getFirst().rest()
                        && checker.algebra.assignable(Type.INT, f.parameters().getFirst().type())) {
                    return f.result();
                }
            }
        }
        checker.warn("Type error: expected fn (int): T for array initializer, got " + fnType, at);
        return Type.ERROR;
    }

    private boolean allAssignable(List<AstExpr> exprs, List<Type> actuals, Type target) {
        for (int i = 0; i < actuals.size(); i++) {
            if (!StaticScalarBounds.isAssignable(checker, exprs.get(i), actuals.get(i), target)) {
                return false;
            }
        }
        return true;
    }

    private Type checkEntryCall(
            List<AstExpr.CallArg> args,
            List<Type> explicitArgs,
            List<Type> expectedArgs,
            List<Capability> resolvedCaps,
            AstExpr.Call ctx) {
        if (args.size() != 2) {
            checker.warn(
                    args.size() < 2
                            ? "Missing parameter: " + (args.isEmpty() ? "key" : "value")
                            : "Too many parameters: 2 declared, " + args.size() + " given",
                    ctx);
            synthAll(args);
            return Type.ERROR;
        }
        String n0 = args.get(0).label();
        String n1 = args.get(1).label();
        int keyIdx = 0;
        int valIdx = 1;
        if (n0 != null || n1 != null) {
            if ("value".equals(n0) && "key".equals(n1)) {
                keyIdx = 1;
                valIdx = 0;
            } else if ((n0 != null && !"key".equals(n0))
                    || (n1 != null && !"value".equals(n1))
                    || (n0 != null && n0.equals(n1))) {
                checker.warn(
                        "No such parameter: "
                                + (n0 != null && !"key".equals(n0) && !"value".equals(n0)
                                        ? n0
                                        : n1),
                        ctx);
                synthAll(args);
                return Type.ERROR;
            }
        }
        Type expK =
                explicitArgs != null
                        ? explicitArgs.get(0)
                        : (expectedArgs != null ? expectedArgs.get(0) : null);
        Type expV =
                explicitArgs != null
                        ? explicitArgs.get(1)
                        : (expectedArgs != null ? expectedArgs.get(1) : null);
        Type k = checker.check(args.get(keyIdx).value(), expK);
        Type v = checker.check(args.get(valIdx).value(), expV);
        if (explicitArgs != null) {
            checker.subsumes(args.get(keyIdx).value(), k, explicitArgs.get(0));
            checker.subsumes(args.get(valIdx).value(), v, explicitArgs.get(1));
            return resolvedCaps != null
                    ? new JavaInstanceType(Map.Entry.class, explicitArgs, resolvedCaps)
                    : new JavaInstanceType(Map.Entry.class, explicitArgs);
        }
        return resolvedCaps != null
                ? new JavaInstanceType(Map.Entry.class, List.of(k, v), resolvedCaps)
                : new JavaInstanceType(Map.Entry.class, List.of(k, v));
    }

    /**
     * Unified factory checker for sequence ({@code list}/{@code set}/{@code sortedset}) and map
     * ({@code map}/{@code sortedmap}) constructors: shares {@code capacity:}, {@code comparator:},
     * {@code from:}, positional-element, and {@code Comparable} validation.
     */
    private Type checkContainerFactoryCall(
            CoreCollectionSpec spec,
            List<AstExpr.CallArg> args,
            List<Type> explicitArgs,
            List<Type> expectedArgs,
            List<Capability> resolvedCaps,
            AstExpr.Call ctx) {
        String kind = spec.kind;
        Class<?> javaClass = spec.backingInterface;
        boolean isMap = spec.isMap;
        boolean isSorted = spec.isSorted();
        Type hint0 =
                explicitArgs != null
                        ? explicitArgs.get(0)
                        : (expectedArgs != null ? expectedArgs.get(0) : null);
        Type hint1 =
                isMap
                        ? (explicitArgs != null
                                ? explicitArgs.get(1)
                                : (expectedArgs != null ? expectedArgs.get(1) : null))
                        : null;
        int count = args.size();
        String n0 = count > 0 ? args.get(0).label() : null;
        String n1 = count > 1 ? args.get(1).label() : null;

        Type primaryType = null;
        Type secondaryType = null;
        boolean hasComparator = false;
        boolean comparatorIsNull = false;

        if (count == 0) {
            primaryType = hint0;
            secondaryType = hint1;
            if (primaryType == null || (isMap && secondaryType == null)) {
                checker.warn("Missing type: cannot infer type arguments for " + kind, ctx);
                return Type.ERROR;
            }
        } else if (count == 1 && "capacity".equals(n0)) {
            if (isSorted) {
                checker.warn("No such parameter: capacity", ctx);
                synthAll(args);
                return Type.ERROR;
            }
            Type capType = checker.check(args.getFirst().value(), Type.INT);
            checker.subsumes(args.getFirst().value(), capType, Type.INT);
            primaryType = hint0;
            secondaryType = hint1;
            if (primaryType == null || (isMap && secondaryType == null)) {
                checker.warn("Missing type: cannot infer type arguments for " + kind, ctx);
                return Type.ERROR;
            }
        } else if (count == 1 && "comparator".equals(n0)) {
            if (!isSorted) {
                checker.warn("No such parameter: comparator", ctx);
                synthAll(args);
                return Type.ERROR;
            }
            hasComparator = true;
            primaryType = checkComparatorArg(args.getFirst().value(), hint0, kind, ctx);
            if (primaryType == Type.ERROR) {
                return Type.ERROR;
            }
            if (isMap) {
                secondaryType = hint1;
                if (secondaryType == null) {
                    checker.warn("Missing type: cannot infer type arguments for " + kind, ctx);
                    return Type.ERROR;
                }
            }
            comparatorIsNull = checker.synth(args.getFirst().value()) == Type.NULL;
        } else if ((count == 1 && "from".equals(n0))
                || (count == 2
                        && isSorted
                        && (("from".equals(n0) && "comparator".equals(n1))
                                || ("comparator".equals(n0) && "from".equals(n1))))) {
            int fromIdx = "from".equals(n0) ? 0 : 1;
            Type expectedSource =
                    isMap
                            ? ((hint0 != null && hint1 != null)
                                    ? new JavaInstanceType(Map.class, List.of(hint0, hint1))
                                    : null)
                            : (hint0 != null
                                    ? new JavaInstanceType(Iterable.class, List.of(hint0))
                                    : null);
            Type fromType = checker.check(args.get(fromIdx).value(), expectedSource);
            if (isMap) {
                List<Type> fromKV = extractMapEntries(fromType);
                primaryType = hint0 != null ? hint0 : (fromKV != null ? fromKV.get(0) : null);
                secondaryType = hint1 != null ? hint1 : (fromKV != null ? fromKV.get(1) : null);
            } else {
                primaryType = hint0 != null ? hint0 : extractIterableElement(fromType);
            }
            // The copy is shallow: the elements of a frozen source stay frozen, so they must fit
            // the explicit element types (BIP032 O2).
            if (!checkFromElements(
                    args.get(fromIdx).value(), fromType, isMap, hint0, isMap ? hint1 : null)) {
                if (count == 2) {
                    checker.synth(args.get(1 - fromIdx).value());
                }
                return Type.ERROR;
            }
            if (primaryType == null || (isMap && secondaryType == null)) {
                if (!Type.isUnresolved(fromType)) {
                    checker.warn(
                            "Type error: expected "
                                    + (isMap ? "map" : "java.lang.Iterable")
                                    + ", got "
                                    + fromType,
                            args.get(fromIdx).value());
                }
                if (count == 2) {
                    checker.synth(args.get(1 - fromIdx).value());
                }
                return Type.ERROR;
            }
            if (resolvedCaps == null) {
                resolvedCaps = inferFromContainerCaps(fromType, isMap);
            }
            Type borrowTarget =
                    isMap
                            ? (resolvedCaps != null && resolvedCaps.size() == 2
                                    ? new JavaInstanceType(
                                            Map.class,
                                            List.of(primaryType, secondaryType),
                                            resolvedCaps)
                                    : new JavaInstanceType(
                                            Map.class, List.of(primaryType, secondaryType)))
                            : (resolvedCaps != null && resolvedCaps.size() == 1
                                    ? new JavaInstanceType(
                                            Iterable.class, List.of(primaryType), resolvedCaps)
                                    : new JavaInstanceType(Iterable.class, List.of(primaryType)));
            checker.callableTyper.subsumesBorrow(args.get(fromIdx).value(), fromType, borrowTarget);
            if (count == 2) {
                int compIdx = 1 - fromIdx;
                hasComparator = true;
                Type compPattern =
                        Type.nullable(new JavaInstanceType(Comparator.class, List.of(primaryType)));
                Type compType = checker.check(args.get(compIdx).value(), compPattern);
                checker.subsumes(args.get(compIdx).value(), compType, compPattern);
                comparatorIsNull = compType == Type.NULL;
            }
        } else if (spec == CoreCollectionSpec.LIST
                && count == 2
                && n0 == null
                && "init".equals(n1)) {
            Type lenType = checker.check(args.getFirst().value(), Type.INT);
            checker.subsumes(args.getFirst().value(), lenType, Type.INT);
            AstExpr initExpr = args.get(1).value();
            Type initType = checker.check(initExpr, hint0);
            if (explicitArgs != null) {
                primaryType = explicitArgs.getFirst();
                checker.subsumes(initExpr, initType, primaryType);
            } else if (hint0 != null
                    && StaticScalarBounds.isAssignable(checker, initExpr, initType, hint0)) {
                primaryType = hint0;
                checker.coerce(initExpr, initType, primaryType);
            } else {
                if (Type.isUnresolved(initType)) {
                    return Type.ERROR;
                }
                primaryType = Type.unrefined(initType);
            }
            Capability elemCap =
                    resolvedCaps != null && resolvedCaps.size() == 1
                            ? resolvedCaps.getFirst()
                            : null;
            if (elemCap != null && elemCap.isUnique() && !checker.isDeeplyImmutable(primaryType)) {
                checker.warn(
                        "Cannot initialize unique elements from a single init value: "
                                + new JavaInstanceType(
                                        javaClass, List.of(primaryType), resolvedCaps),
                        initExpr);
                return Type.ERROR;
            }
        } else if (spec == CoreCollectionSpec.LIST
                && count == 2
                && n0 == null
                && n1 == null
                && isLambdaListInitCandidate(args.get(0).value(), args.get(1).value(), hint0)) {
            AstExpr arg0 = args.get(0).value();
            AstExpr fnExpr = args.get(1).value();
            Type lenType = checker.check(arg0, explicitArgs != null ? Type.INT : null);
            if (explicitArgs == null
                    && !Type.isUnresolved(lenType)
                    && !checker.algebra.assignable(lenType, Type.INT)) {
                Type t1 = checker.check(fnExpr, hint0);
                primaryType = finishTwoElementListLiteral(args, explicitArgs, hint0, lenType, t1);
            } else {
                checker.subsumes(arg0, lenType, Type.INT);
                Type expectedFn =
                        hint0 != null
                                ? new FunctionType(
                                        List.of(new CallableParam("i", Type.INT, false)), hint0)
                                : new FunctionType(
                                        List.of(new CallableParam("i", Type.INT, false)),
                                        Type.NULLABLE_ANY);
                Type fnType = checker.check(fnExpr, expectedFn);
                if (Type.isUnresolved(fnType)) {
                    return hint0 != null
                            ? new JavaInstanceType(javaClass, List.of(hint0))
                            : Type.ERROR;
                }
                Type retType = extractArrayInitFnReturn(fnType, fnExpr);
                if (retType == Type.ERROR) {
                    return Type.ERROR;
                }
                if (explicitArgs != null) {
                    primaryType = explicitArgs.getFirst();
                    checker.subsumes(fnExpr, retType, primaryType);
                } else if (hint0 != null && checker.algebra.assignable(retType, hint0)) {
                    primaryType = hint0;
                } else {
                    primaryType = Type.unrefined(retType);
                }
                checker.walk.listInitFnCalls.add(ctx);
            }
        } else {
            for (int i = 0; i < count; i++) {
                if (args.get(i).label() != null) {
                    checker.warn("No such parameter: " + args.get(i).label(), ctx);
                    synthAll(args);
                    return Type.ERROR;
                }
            }
            if (spec == CoreCollectionSpec.LIST && count == 2 && !hintAllowsFunction(hint0)) {
                Type tabulateElem = tryCheckNonLambdaListTabulate(args, explicitArgs, hint0, ctx);
                if (tabulateElem != null) {
                    if (tabulateElem == Type.ERROR) {
                        return Type.ERROR;
                    }
                    primaryType = tabulateElem;
                }
            }
            if (primaryType == null) {
                Type[] resolved =
                        isMap
                                ? checkMapPositionalEntries(args, explicitArgs, hint0, hint1)
                                : checkSeqPositionalElements(args, explicitArgs, hint0);
                if (resolved == null) {
                    return Type.ERROR;
                }
                primaryType = resolved[0];
                secondaryType = isMap ? resolved[1] : null;
                CollectionLookupChecker.checkDuplicateFactoryConstants(checker, spec, args);
            }
        }

        if (isSorted && (!hasComparator || comparatorIsNull) && !Type.isUnresolved(primaryType)) {
            if (!isNaturallyComparable(primaryType)) {
                checker.warn(
                        "Type error: " + primaryType + " is not Comparable (pass comparator: ...)",
                        ctx);
                return Type.ERROR;
            }
        }
        List<Type> resArgs = isMap ? List.of(primaryType, secondaryType) : List.of(primaryType);
        return resolvedCaps != null && resolvedCaps.size() == resArgs.size()
                ? new JavaInstanceType(javaClass, resArgs, resolvedCaps)
                : new JavaInstanceType(javaClass, resArgs);
    }

    private static boolean hintAllowsFunction(Type hint) {
        if (hint == null) {
            return false;
        }
        Type base = Type.withoutNull(hint);
        if (base instanceof FunctionType || base instanceof Type.Overloaded) {
            return true;
        }
        if (base instanceof Type.Union u) {
            for (Type m : u.members()) {
                if (hintAllowsFunction(m)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isLambdaListInitCandidate(AstExpr arg0, AstExpr arg1, Type hint0) {
        if (hintAllowsFunction(hint0)) {
            return false;
        }
        if (CallableTyper.unwrapSingleExprBlocks(arg0) instanceof AstExpr.Fn) {
            return false;
        }
        if (!(CallableTyper.unwrapSingleExprBlocks(arg1) instanceof AstExpr.Fn flc)) {
            return false;
        }
        List<AstExpr.Param> params = flc.params();
        if (params.isEmpty()) {
            return false;
        }
        int required = 0;
        for (int i = 0; i < params.size(); i++) {
            AstExpr.Param p = params.get(i);
            if (p.restKind() != AstType.RestKind.NONE) {
                return i == 0;
            }
            if (p.defaultValue() == null) {
                required++;
            }
        }
        return required <= 1;
    }

    private Type tryExtractInitFnReturnSilent(Type fnType) {
        if (fnType instanceof FunctionType f) {
            if (f.typeParameters().isEmpty()
                    && f.parameters().size() == 1
                    && !f.parameters().getFirst().rest()
                    && checker.algebra.assignable(Type.INT, f.parameters().getFirst().type())) {
                return f.result();
            }
        } else if (fnType instanceof Type.Overloaded ov) {
            for (FunctionType f : ov.alternatives()) {
                if (f.typeParameters().isEmpty()
                        && f.parameters().size() == 1
                        && !f.parameters().getFirst().rest()
                        && checker.algebra.assignable(Type.INT, f.parameters().getFirst().type())) {
                    return f.result();
                }
            }
        }
        return null;
    }

    private Type tryCheckNonLambdaListTabulate(
            List<AstExpr.CallArg> args, List<Type> explicitArgs, Type hint0, AstExpr.Call ctx) {
        AstExpr arg0 = args.get(0).value();
        AstExpr arg1 = args.get(1).value();
        // Fast skip when arg1 is obviously a scalar/string/null literal.
        AstExpr inner1 = CallableTyper.unwrapSingleExprBlocks(arg1);
        if (inner1 instanceof AstExpr.IntLit
                || inner1 instanceof AstExpr.LongLit
                || inner1 instanceof AstExpr.FloatLit
                || inner1 instanceof AstExpr.DoubleLit
                || inner1 instanceof AstExpr.Float16Lit
                || inner1 instanceof AstExpr.BFloat16Lit
                || inner1 instanceof AstExpr.StringLit
                || inner1 instanceof AstExpr.CharLit
                || inner1 instanceof AstExpr.BoolLit
                || inner1 instanceof AstExpr.NullLit) {
            return null;
        }
        Type t0 = checker.check(arg0, hint0);
        Type t1 = checker.check(arg1, hint0);
        Type retType = tryExtractInitFnReturnSilent(t1);
        if (retType != null) {
            // Re-check integer literal arg0 as int if hint0 narrowed/widened it (e.g. list of byte
            // (4, f)).
            if (CallableTyper.unwrapSingleExprBlocks(arg0) instanceof AstExpr.IntLit
                    && Type.unrefined(t0) != Type.INT) {
                t0 = checker.check(arg0, Type.INT);
            }
            if (checker.algebra.assignable(t0, Type.INT)) {
                checker.subsumes(arg0, t0, Type.INT);
                Type elem;
                if (explicitArgs != null) {
                    elem = explicitArgs.getFirst();
                    checker.subsumes(arg1, retType, elem);
                } else if (hint0 != null && checker.algebra.assignable(retType, hint0)) {
                    elem = hint0;
                } else {
                    elem = Type.unrefined(retType);
                }
                checker.walk.listInitFnCalls.add(ctx);
                return elem;
            }
        }
        // Not a tabulate call: finish positional 2-element list checking without re-checking args.
        return finishTwoElementListLiteral(args, explicitArgs, hint0, t0, t1);
    }

    private Type finishTwoElementListLiteral(
            List<AstExpr.CallArg> args, List<Type> explicitArgs, Type hint0, Type t0, Type t1) {
        AstExpr arg0 = args.get(0).value();
        AstExpr arg1 = args.get(1).value();
        List<AstExpr> exprs = List.of(arg0, arg1);
        List<Type> actuals = List.of(t0, t1);
        Type elemType;
        if (explicitArgs != null) {
            elemType = explicitArgs.getFirst();
            checker.subsumes(arg0, t0, elemType);
            checker.subsumes(arg1, t1, elemType);
        } else if (hint0 != null
                && Type.containsBoundedScalar(hint0)
                && allAssignable(exprs, actuals, hint0)) {
            elemType = hint0;
            checker.coerce(arg0, t0, elemType);
            checker.coerce(arg1, t1, elemType);
        } else {
            elemType = checker.algebra.join(Type.unrefined(t0), Type.unrefined(t1));
            if (elemType == null) {
                return Type.ERROR;
            }
            checker.coerce(arg0, t0, elemType);
            checker.coerce(arg1, t1, elemType);
        }
        CollectionLookupChecker.checkDuplicateFactoryConstants(
                checker, CoreCollectionSpec.LIST, args);
        return elemType;
    }

    private Type[] checkSeqPositionalElements(
            List<AstExpr.CallArg> args, List<Type> explicitArgs, Type hintT) {
        int count = args.size();
        List<AstExpr> exprs = new ArrayList<>(count);
        List<Type> actuals = new ArrayList<>(count);
        for (AstExpr.CallArg arg : args) {
            exprs.add(arg.value());
            actuals.add(checker.check(arg.value(), hintT));
        }
        Type elemType;
        if (explicitArgs != null) {
            elemType = explicitArgs.getFirst();
            for (int i = 0; i < count; i++) {
                checker.subsumes(exprs.get(i), actuals.get(i), elemType);
            }
        } else if (hintT != null
                && Type.containsBoundedScalar(hintT)
                && allAssignable(exprs, actuals, hintT)) {
            // BIP047-D10: a bounded element hint (`list of int(> 0)`) types constant elements;
            // other hints (including unsolved type variables) keep the join below.
            elemType = hintT;
            for (int i = 0; i < count; i++) {
                checker.coerce(exprs.get(i), actuals.get(i), elemType);
            }
        } else {
            elemType = Type.unrefined(actuals.getFirst());
            for (int i = 1; i < count; i++) {
                elemType = checker.algebra.join(elemType, Type.unrefined(actuals.get(i)));
                if (elemType == null) {
                    return null;
                }
            }
            for (int i = 0; i < count; i++) {
                checker.coerce(exprs.get(i), actuals.get(i), elemType);
            }
        }
        return new Type[] {elemType};
    }

    private Type[] checkMapPositionalEntries(
            List<AstExpr.CallArg> args, List<Type> explicitArgs, Type hintK, Type hintV) {
        int count = args.size();
        Type entryHint =
                (hintK != null && hintV != null)
                        ? new JavaInstanceType(Map.Entry.class, List.of(hintK, hintV))
                        : null;
        List<AstExpr> exprs = new ArrayList<>(count);
        List<Type> actuals = new ArrayList<>(count);
        for (AstExpr.CallArg arg : args) {
            exprs.add(arg.value());
            actuals.add(checker.check(arg.value(), entryHint));
        }
        if (explicitArgs != null) {
            Type expectedEntry = new JavaInstanceType(Map.Entry.class, explicitArgs);
            for (int i = 0; i < count; i++) {
                checker.subsumes(exprs.get(i), actuals.get(i), expectedEntry);
            }
            return new Type[] {explicitArgs.get(0), explicitArgs.get(1)};
        }
        Type keyType = null;
        Type valType = null;
        for (int i = 0; i < count; i++) {
            Type argType = actuals.get(i);
            if (Type.isUnresolved(argType)) {
                return null;
            }
            Type projected = checker.algebra.projectToJava(argType, Map.Entry.class);
            if (!(projected instanceof JavaInstanceType entryInst)
                    || entryInst.typeArguments().size() != 2) {
                checker.warn("Type error: expected entry, got " + argType, exprs.get(i));
                return null;
            }
            Type k = entryInst.typeArguments().get(0);
            Type v = entryInst.typeArguments().get(1);
            if (keyType == null) {
                keyType = k;
                valType = v;
            } else {
                keyType = checker.algebra.join(keyType, k);
                valType = checker.algebra.join(valType, v);
                if (keyType == null || valType == null) {
                    return null;
                }
            }
        }
        return new Type[] {keyType, valType};
    }

    private Type checkComparatorArg(AstExpr compExpr, Type hintT, String kind, AstExpr.Call ctx) {
        if (hintT != null) {
            Type compPattern = new JavaInstanceType(Comparator.class, List.of(hintT));
            Type compType = checker.check(compExpr, compPattern);
            checker.subsumes(compExpr, compType, compPattern);
            return hintT;
        }
        TypeVar tv = new TypeVar(null, "T", 0);
        Set<TypeVar> solving = Set.of(tv);
        Type compPattern = new JavaInstanceType(Comparator.class, List.of(tv));
        ConstraintStore store = checker.algebra.store(solving, true);
        Type actualComp = checker.check(compExpr, compPattern);
        if (Type.isUnresolved(actualComp)) {
            return Type.ERROR;
        }
        checker.algebra.relate(actualComp, compPattern, TypeAlgebra.RelateMode.ASSIGNABLE, store);
        Type solved = store.solution(tv);
        if (solved == null) {
            checker.warn("Missing type: cannot infer type arguments for " + kind, ctx);
            return Type.ERROR;
        }
        checker.subsumes(
                compExpr, actualComp, new JavaInstanceType(Comparator.class, List.of(solved)));
        return solved;
    }

    /**
     * Element type of an iterable: the elements of a {@code frozen} iterable are {@code frozen} too
     * (as for a spread, {@code CallSolver.extractSequenceElement}).
     */
    Type extractIterableElement(Type type) {
        if (Type.isUnresolved(type)) {
            return null;
        }
        Type projected = checker.algebra.projectToJava(type, Iterable.class);
        if (projected instanceof JavaInstanceType ji && ji.typeArguments().size() == 1) {
            return ji.typeArguments().getFirst();
        }
        return null;
    }

    private List<Type> extractMapEntries(Type type) {
        if (Type.isUnresolved(type)) {
            return null;
        }
        Type projected = checker.algebra.projectToJava(type, Map.class);
        if (projected instanceof JavaInstanceType ji && ji.typeArguments().size() == 2) {
            return List.of(ji.typeArguments().get(0), ji.typeArguments().get(1));
        }
        return null;
    }

    private boolean checkFromElements(
            AstExpr source, Type sourceType, boolean isMap, Type hint0, Type hint1) {
        if (Type.isUnresolved(sourceType)) {
            return true;
        }
        List<Type> actual =
                isMap ? extractMapEntries(sourceType) : asList(extractIterableElement(sourceType));
        List<Type> declared = isMap ? Arrays.asList(hint0, hint1) : Arrays.asList(hint0);
        if (actual == null) {
            return true;
        }
        for (int i = 0; i < declared.size(); i++) {
            Type want = declared.get(i);
            Type got = actual.get(i);
            if (want != null
                    && got != null
                    && !Type.isUnresolved(got)
                    && !checker.algebra.assignable(got, want)) {
                checker.warn("Type error: expected " + want + " elements, got " + got, source);
                return false;
            }
        }
        return true;
    }

    private static List<Type> asList(Type t) {
        return t == null ? null : Collections.singletonList(t);
    }

    private boolean isNaturallyComparable(Type type) {
        if (Type.containsNull(type)) {
            return false;
        }
        type = Type.unrefined(type);
        if (type == Type.BYTE
                || type == Type.SHORT
                || type == Type.INT
                || type == Type.LONG
                || type == Type.FLOAT16
                || type == Type.BFLOAT16
                || type == Type.FLOAT
                || type == Type.DOUBLE
                || type == Type.BOOL
                || type == Type.CHAR
                || type == Type.STRING) {
            return true;
        }
        if (type instanceof JavaInstanceType ji) {
            return Comparable.class.isAssignableFrom(ji.type());
        }
        if (type instanceof InstanceType inst) {
            return TypeAlgebra.implementsJava(inst.descriptor(), Comparable.class);
        }
        return false;
    }

    private List<Capability> inferFromContainerCaps(Type fromType, boolean isMap) {
        if (Type.isUnresolved(fromType)) {
            return null;
        }
        if (isMap) {
            Type projected = checker.algebra.projectToJava(fromType, Map.class);
            if (projected instanceof JavaInstanceType ji && ji.typeArgCapabilities().size() == 2) {
                Capability kCap =
                        ji.typeArgCapabilities().get(0) == Capability.MUT_SHARED
                                ? Capability.MUT_SHARED
                                : Capability.CONST_SHARED;
                Capability vCap =
                        ji.typeArgCapabilities().get(1) == Capability.MUT_SHARED
                                ? Capability.MUT_SHARED
                                : Capability.CONST_SHARED;
                return (kCap == Capability.MUT_SHARED || vCap == Capability.MUT_SHARED)
                        ? List.of(kCap, vCap)
                        : null;
            }
            return null;
        }
        Capability srcCap = extractSourceElementCapability(fromType);
        if (srcCap == null) {
            Type projected = checker.algebra.projectToJava(fromType, Iterable.class);
            srcCap = extractSourceElementCapability(projected);
        }
        return srcCap == Capability.MUT_SHARED ? List.of(Capability.MUT_SHARED) : null;
    }

    private static Capability extractSourceElementCapability(Type srcType) {
        Type base = Type.withoutNull(srcType);
        if (base instanceof Type.Array arr) {
            return arr.elementCapability();
        }
        if (base instanceof JavaInstanceType ji && !ji.typeArgCapabilities().isEmpty()) {
            return ji.typeArgCapabilities().getFirst();
        }
        if (base instanceof Type.CoreCollection cc && !cc.typeArgCapabilities().isEmpty()) {
            return cc.typeArgCapabilities().getFirst();
        }
        return null;
    }
}
