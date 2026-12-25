package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.CoreCollectionSpec;
import org.babblelang.analysis.model.Type;
import org.babblelang.parser.BabbleParser;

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
            BabbleParser.CallContext ctx,
            Type expected) {
        if ("array".equals(kind)) {
            Capability explicitElemCap =
                    explicitCaps != null && explicitCaps.size() == 1 ? explicitCaps.get(0) : null;
            return checkArrayCall(explicitArgs, explicitElemCap, ctx, expected);
        }
        if ("tuple".equals(kind)) {
            Type.Tuple explicitTuple =
                    explicitArgs != null
                                    && explicitArgs.size() == 1
                                    && explicitArgs.get(0) instanceof Type.Tuple t
                            ? t
                            : null;
            return TupleTypeChecker.checkTupleCall(checker, explicitTuple, ctx, expected);
        }
        CoreCollectionSpec spec = CoreCollectionSpec.of(kind);
        List<BabbleParser.CallParameterContext> args = ctx.callParameters().callParameter();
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

    Type arrayOfCall(Type.ArrayOfFactory factory, BabbleParser.CallContext ctx, Type expected) {
        List<BabbleParser.CallParameterContext> args = ctx.callParameters().callParameter();
        for (BabbleParser.CallParameterContext arg : args) {
            String name = ScopeAnalysis.callParamName(arg);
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
            return expectedElemCap != null
                    ? new Type.Array(hintElem, expectedElemCap)
                    : new Type.Array(hintElem);
        }

        List<BabbleParser.ExpressionContext> exprs = new ArrayList<>(args.size());
        List<Type> actuals = new ArrayList<>(args.size());
        for (BabbleParser.CallParameterContext arg : args) {
            exprs.add(arg.expression());
            actuals.add(checker.check(arg.expression(), hintElem));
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
            elem = Type.unrefined(actuals.get(0));
            for (int i = 1; i < actuals.size(); i++) {
                elem = checker.algebra.join(elem, Type.unrefined(actuals.get(i)));
                if (elem == null) {
                    return Type.ERROR;
                }
            }
            if (TypeChecker.isUnresolved(elem)) {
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
        return expectedElemCap != null
                ? new Type.Array(elem, expectedElemCap)
                : new Type.Array(elem);
    }

    private void synthAll(List<BabbleParser.CallParameterContext> args) {
        for (BabbleParser.CallParameterContext arg : args) {
            checker.synth(arg.expression());
        }
    }

    private List<Type> extractExpectedCollectionArgs(
            Type expected, Class<?> targetClass, int arity) {
        if (expected == null || expected == Type.ERROR || expected == Type.NOTHING) {
            return null;
        }
        Type base = Type.withoutNull(expected);
        if (base instanceof Type.JavaInstance ji) {
            Type projected =
                    checker.algebra.projectToJava(
                            new Type.JavaInstance(targetClass, List.of()), ji.type());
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
        if (base instanceof Type.JavaInstance ji && ji.typeArgCapabilities().size() == arity) {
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
            case Type.TypeVar ignored -> true;
            case Type.Array a -> dependsOnTypeVar(a.element());
            case Type.Union u ->
                    u.members().stream().anyMatch(CollectionCallChecker::dependsOnTypeVar);
            case Type.Intersection i ->
                    i.members().stream().anyMatch(CollectionCallChecker::dependsOnTypeVar);
            default -> false;
        };
    }

    static boolean hasDefaultElement(Type elem) {
        if (elem instanceof Type.BoundedScalar bs) {
            return bs.bounds().contains(0L);
        }
        return Type.isPrimitiveScalar(elem) || Type.containsNull(elem);
    }

    private Type checkArrayCall(
            List<Type> explicitArgs,
            Capability explicitElemCap,
            BabbleParser.CallContext ctx,
            Type expected) {
        List<BabbleParser.CallParameterContext> args = ctx.callParameters().callParameter();
        Type explicitElem =
                explicitArgs != null && explicitArgs.size() == 1 ? explicitArgs.get(0) : null;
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
        if (args.size() > 2) {
            checker.warn("Too many parameters: 2 declared, " + args.size() + " given", ctx);
            synthAll(args);
            return Type.ERROR;
        }

        BabbleParser.CallParameterContext arg0 = args.get(0);
        String name0 = ScopeAnalysis.callParamName(arg0);
        if (args.size() == 2) {
            if (name0 != null) {
                synthAll(args);
                checker.warn("No such parameter: " + name0, ctx);
                return Type.ERROR;
            }
            Type lenType = checker.check(arg0.expression(), Type.INT);
            checker.subsumes(arg0.expression(), lenType, Type.INT);
            BabbleParser.CallParameterContext arg1 = args.get(1);
            String name1 = ScopeAnalysis.callParamName(arg1);
            if ("init".equals(name1)) {
                Type initType = checker.check(arg1.expression(), hintElem);
                Type elem;
                if (explicitElem != null) {
                    elem = explicitElem;
                    checker.subsumes(arg1.expression(), initType, elem);
                } else if (expectedElem != null
                        && StaticScalarBounds.isAssignable(
                                checker, arg1.expression(), initType, expectedElem)) {
                    elem = expectedElem;
                    checker.coerce(arg1.expression(), initType, elem);
                } else {
                    if (TypeChecker.isUnresolved(initType)) {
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
                            arg1.expression());
                    return Type.ERROR;
                }
                return elemCap != null ? new Type.Array(elem, elemCap) : new Type.Array(elem);
            }
            if (name1 == null) {
                Type expectedFn =
                        hintElem != null
                                ? new Type.Function(
                                        List.of(new Type.Parameter("i", Type.INT, false)), hintElem)
                                : new Type.Function(
                                        List.of(new Type.Parameter("i", Type.INT, false)),
                                        Type.NULLABLE_ANY);
                Type fnType = checker.check(arg1.expression(), expectedFn);
                if (TypeChecker.isUnresolved(fnType)) {
                    return hintElem != null ? new Type.Array(hintElem) : Type.ERROR;
                }
                Type retType = extractArrayInitFnReturn(fnType, arg1.expression());
                if (retType == Type.ERROR) {
                    return Type.ERROR;
                }
                Type elem;
                if (explicitElem != null) {
                    elem = explicitElem;
                    checker.subsumes(arg1.expression(), retType, elem);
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
                return elemCap != null ? new Type.Array(elem, elemCap) : new Type.Array(elem);
            }
            synthAll(args);
            checker.warn("No such parameter: " + name1, ctx);
            return Type.ERROR;
        }
        if ("from".equals(name0)) {
            Type fromHint =
                    hintElem != null
                            ? new Type.JavaInstance(Iterable.class, List.of(hintElem))
                            : null;
            Type srcType = checker.check(arg0.expression(), fromHint);
            if (TypeChecker.isUnresolved(srcType)) {
                return hintElem != null ? new Type.Array(hintElem) : Type.ERROR;
            }
            Type srcElem =
                    srcType instanceof Type.Array sa
                            ? sa.element()
                            : extractIterableElement(srcType);
            if (srcElem == null) {
                checker.warn(
                        "Type error: expected iterable or array, got " + srcType,
                        arg0.expression());
                return Type.ERROR;
            }
            Type elem = hintElem != null ? hintElem : srcElem;
            if (hintElem != null
                    && !TypeChecker.isUnresolved(srcElem)
                    && !checker.algebra.assignable(srcElem, hintElem)) {
                checker.warn(
                        "Type error: expected " + hintElem + " elements, got " + srcElem,
                        arg0.expression());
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
                        arg0.expression());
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
            Type lenType = checker.check(arg0.expression(), Type.INT);
            checker.subsumes(arg0.expression(), lenType, Type.INT);
            Type elem = hintElem;
            if (elem == null) {
                checker.warn("Missing type: cannot infer type arguments for array", ctx);
                return Type.ERROR;
            }
            if (dependsOnTypeVar(elem)) {
                checker.warn("Generic array creation: " + new Type.Array(elem), ctx);
                return Type.ERROR;
            }
            if (!TypeChecker.isUnresolved(elem) && !hasDefaultElement(elem)) {
                String reason =
                        elem instanceof Type.BoundedScalar
                                ? "does not include 0"
                                : "has non-null elements";
                checker.warn("No default element: " + new Type.Array(elem) + " " + reason, ctx);
                return Type.ERROR;
            }
            return elemCap != null ? new Type.Array(elem, elemCap) : new Type.Array(elem);
        }

        synthAll(args);
        checker.warn("No such parameter: " + name0, ctx);
        return Type.ERROR;
    }

    private Type extractArrayInitFnReturn(Type fnType, BabbleParser.ExpressionContext at) {
        if (fnType instanceof Type.Function f) {
            int required = 0;
            int max = f.parameters().size();
            boolean hasRest = false;
            for (Type.Parameter p : f.parameters()) {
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
            Type p0 = f.parameters().get(0).type();
            if (!checker.algebra.assignable(Type.INT, p0)) {
                checker.warn(
                        "Type error: array initializer parameter must accept int, got " + p0, at);
                return Type.ERROR;
            }
            return f.result();
        }
        if (fnType instanceof Type.Overloaded ov) {
            for (Type.Function f : ov.alternatives()) {
                if (f.parameters().size() >= 1
                        && !f.parameters().get(0).rest()
                        && checker.algebra.assignable(Type.INT, f.parameters().get(0).type())) {
                    return f.result();
                }
            }
        }
        checker.warn("Type error: expected fn (int): T for array initializer, got " + fnType, at);
        return Type.ERROR;
    }

    private boolean allAssignable(
            List<BabbleParser.ExpressionContext> exprs, List<Type> actuals, Type target) {
        for (int i = 0; i < actuals.size(); i++) {
            if (!StaticScalarBounds.isAssignable(checker, exprs.get(i), actuals.get(i), target)) {
                return false;
            }
        }
        return true;
    }

    private Type checkEntryCall(
            List<BabbleParser.CallParameterContext> args,
            List<Type> explicitArgs,
            List<Type> expectedArgs,
            List<Capability> resolvedCaps,
            BabbleParser.CallContext ctx) {
        if (args.size() != 2) {
            checker.warn(
                    args.size() < 2
                            ? "Missing parameter: " + (args.isEmpty() ? "key" : "value")
                            : "Too many parameters: 2 declared, " + args.size() + " given",
                    ctx);
            synthAll(args);
            return Type.ERROR;
        }
        String n0 = ScopeAnalysis.callParamName(args.get(0));
        String n1 = ScopeAnalysis.callParamName(args.get(1));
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
        Type k = checker.check(args.get(keyIdx).expression(), expK);
        Type v = checker.check(args.get(valIdx).expression(), expV);
        if (explicitArgs != null) {
            checker.subsumes(args.get(keyIdx).expression(), k, explicitArgs.get(0));
            checker.subsumes(args.get(valIdx).expression(), v, explicitArgs.get(1));
            return resolvedCaps != null
                    ? new Type.JavaInstance(Map.Entry.class, explicitArgs, resolvedCaps)
                    : new Type.JavaInstance(Map.Entry.class, explicitArgs);
        }
        return resolvedCaps != null
                ? new Type.JavaInstance(Map.Entry.class, List.of(k, v), resolvedCaps)
                : new Type.JavaInstance(Map.Entry.class, List.of(k, v));
    }

    /**
     * Unified factory checker for sequence ({@code list}/{@code set}/{@code sortedset}) and map
     * ({@code map}/{@code sortedmap}) constructors: shares {@code capacity:}, {@code comparator:},
     * {@code from:}, positional-element, and {@code Comparable} validation.
     */
    private Type checkContainerFactoryCall(
            CoreCollectionSpec spec,
            List<BabbleParser.CallParameterContext> args,
            List<Type> explicitArgs,
            List<Type> expectedArgs,
            List<Capability> resolvedCaps,
            BabbleParser.CallContext ctx) {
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
        String n0 = count > 0 ? ScopeAnalysis.callParamName(args.get(0)) : null;
        String n1 = count > 1 ? ScopeAnalysis.callParamName(args.get(1)) : null;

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
            Type capType = checker.check(args.get(0).expression(), Type.INT);
            checker.subsumes(args.get(0).expression(), capType, Type.INT);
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
            primaryType = checkComparatorArg(args.get(0).expression(), hint0, kind, ctx);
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
            comparatorIsNull = checker.synth(args.get(0).expression()) == Type.NULL;
        } else if ((count == 1 && "from".equals(n0))
                || (count == 2
                        && isSorted
                        && (("from".equals(n0) && "comparator".equals(n1))
                                || ("comparator".equals(n0) && "from".equals(n1))))) {
            int fromIdx = "from".equals(n0) ? 0 : 1;
            Type expectedSource =
                    isMap
                            ? ((hint0 != null && hint1 != null)
                                    ? new Type.JavaInstance(Map.class, List.of(hint0, hint1))
                                    : null)
                            : (hint0 != null
                                    ? new Type.JavaInstance(Iterable.class, List.of(hint0))
                                    : null);
            Type fromType = checker.check(args.get(fromIdx).expression(), expectedSource);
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
                    args.get(fromIdx).expression(), fromType, isMap, hint0, isMap ? hint1 : null)) {
                if (count == 2) {
                    checker.synth(args.get(1 - fromIdx).expression());
                }
                return Type.ERROR;
            }
            if (primaryType == null || (isMap && secondaryType == null)) {
                if (!TypeChecker.isUnresolved(fromType)) {
                    checker.warn(
                            "Type error: expected "
                                    + (isMap ? "map" : "java.lang.Iterable")
                                    + ", got "
                                    + fromType,
                            args.get(fromIdx).expression());
                }
                if (count == 2) {
                    checker.synth(args.get(1 - fromIdx).expression());
                }
                return Type.ERROR;
            }
            if (resolvedCaps == null) {
                resolvedCaps = inferFromContainerCaps(fromType, isMap);
            }
            Type borrowTarget =
                    isMap
                            ? (resolvedCaps != null && resolvedCaps.size() == 2
                                    ? new Type.JavaInstance(
                                            Map.class,
                                            List.of(primaryType, secondaryType),
                                            resolvedCaps)
                                    : new Type.JavaInstance(
                                            Map.class, List.of(primaryType, secondaryType)))
                            : (resolvedCaps != null && resolvedCaps.size() == 1
                                    ? new Type.JavaInstance(
                                            Iterable.class, List.of(primaryType), resolvedCaps)
                                    : new Type.JavaInstance(Iterable.class, List.of(primaryType)));
            checker.callableTyper.subsumesBorrow(
                    args.get(fromIdx).expression(), fromType, borrowTarget);
            if (count == 2) {
                int compIdx = 1 - fromIdx;
                hasComparator = true;
                Type compPattern =
                        Type.nullable(
                                new Type.JavaInstance(Comparator.class, List.of(primaryType)));
                Type compType = checker.check(args.get(compIdx).expression(), compPattern);
                checker.subsumes(args.get(compIdx).expression(), compType, compPattern);
                comparatorIsNull = compType == Type.NULL;
            }
        } else if (spec == CoreCollectionSpec.LIST
                && count == 2
                && n0 == null
                && "init".equals(n1)) {
            Type lenType = checker.check(args.get(0).expression(), Type.INT);
            checker.subsumes(args.get(0).expression(), lenType, Type.INT);
            BabbleParser.ExpressionContext initExpr = args.get(1).expression();
            Type initType = checker.check(initExpr, hint0);
            if (explicitArgs != null) {
                primaryType = explicitArgs.get(0);
                checker.subsumes(initExpr, initType, primaryType);
            } else if (hint0 != null
                    && StaticScalarBounds.isAssignable(checker, initExpr, initType, hint0)) {
                primaryType = hint0;
                checker.coerce(initExpr, initType, primaryType);
            } else {
                if (TypeChecker.isUnresolved(initType)) {
                    return Type.ERROR;
                }
                primaryType = Type.unrefined(initType);
            }
            Capability elemCap =
                    resolvedCaps != null && resolvedCaps.size() == 1 ? resolvedCaps.get(0) : null;
            if (elemCap != null && elemCap.isUnique() && !checker.isDeeplyImmutable(primaryType)) {
                checker.warn(
                        "Cannot initialize unique elements from a single init value: "
                                + new Type.JavaInstance(
                                        javaClass, List.of(primaryType), resolvedCaps),
                        initExpr);
                return Type.ERROR;
            }
        } else if (spec == CoreCollectionSpec.LIST
                && count == 2
                && n0 == null
                && n1 == null
                && isLambdaListInitCandidate(
                        args.get(0).expression(), args.get(1).expression(), hint0)) {
            BabbleParser.ExpressionContext arg0 = args.get(0).expression();
            BabbleParser.ExpressionContext fnExpr = args.get(1).expression();
            Type lenType = checker.check(arg0, explicitArgs != null ? Type.INT : null);
            if (explicitArgs == null
                    && !TypeChecker.isUnresolved(lenType)
                    && !checker.algebra.assignable(lenType, Type.INT)) {
                Type t1 = checker.check(fnExpr, hint0);
                primaryType = finishTwoElementListLiteral(args, explicitArgs, hint0, lenType, t1);
            } else {
                checker.subsumes(arg0, lenType, Type.INT);
                Type expectedFn =
                        hint0 != null
                                ? new Type.Function(
                                        List.of(new Type.Parameter("i", Type.INT, false)), hint0)
                                : new Type.Function(
                                        List.of(new Type.Parameter("i", Type.INT, false)),
                                        Type.NULLABLE_ANY);
                Type fnType = checker.check(fnExpr, expectedFn);
                if (TypeChecker.isUnresolved(fnType)) {
                    return hint0 != null
                            ? new Type.JavaInstance(javaClass, List.of(hint0))
                            : Type.ERROR;
                }
                Type retType = extractArrayInitFnReturn(fnType, fnExpr);
                if (retType == Type.ERROR) {
                    return Type.ERROR;
                }
                if (explicitArgs != null) {
                    primaryType = explicitArgs.get(0);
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
                if (ScopeAnalysis.callParamName(args.get(i)) != null) {
                    checker.warn(
                            "No such parameter: " + ScopeAnalysis.callParamName(args.get(i)), ctx);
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

        if (isSorted
                && (!hasComparator || comparatorIsNull)
                && !TypeChecker.isUnresolved(primaryType)) {
            if (!isNaturallyComparable(primaryType)) {
                checker.warn(
                        "Type error: " + primaryType + " is not Comparable (pass comparator: ...)",
                        ctx);
                return Type.ERROR;
            }
        }
        List<Type> resArgs = isMap ? List.of(primaryType, secondaryType) : List.of(primaryType);
        return resolvedCaps != null && resolvedCaps.size() == resArgs.size()
                ? new Type.JavaInstance(javaClass, resArgs, resolvedCaps)
                : new Type.JavaInstance(javaClass, resArgs);
    }

    private static boolean hintAllowsFunction(Type hint) {
        if (hint == null) {
            return false;
        }
        Type base = Type.withoutNull(hint);
        if (base instanceof Type.Function || base instanceof Type.Overloaded) {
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

    private static BabbleParser.NonOrExprContext unwrapNonOr(BabbleParser.ExpressionContext expr) {
        ParserRuleContext cur = expr;
        while (true) {
            ParserRuleContext unwrapped = ScopeAnalysis.unwrap(cur);
            if (unwrapped instanceof BabbleParser.BlockExpressionContext be
                    && be.block().expression().size() == 1) {
                cur = be.block().expression(0);
                continue;
            }
            return unwrapped instanceof BabbleParser.NonOrExprContext nonOr ? nonOr : null;
        }
    }

    private static boolean isLambdaListInitCandidate(
            BabbleParser.ExpressionContext arg0, BabbleParser.ExpressionContext arg1, Type hint0) {
        if (hintAllowsFunction(hint0)) {
            return false;
        }
        if (unwrapNonOr(arg0) instanceof BabbleParser.FunctionLiteralContext) {
            return false;
        }
        BabbleParser.NonOrExprContext inner = unwrapNonOr(arg1);
        if (!(inner instanceof BabbleParser.FunctionLiteralContext flc)) {
            return false;
        }
        List<BabbleParser.FnParamContext> params = flc.fnParameters().fnParam();
        if (params.isEmpty()) {
            return false;
        }
        int required = 0;
        for (int i = 0; i < params.size(); i++) {
            BabbleParser.FnParamContext p = params.get(i);
            if (p.rest != null) {
                return i == 0;
            }
            if (p.defaultValue == null) {
                required++;
            }
        }
        return required <= 1;
    }

    private Type tryExtractInitFnReturnSilent(Type fnType) {
        if (fnType instanceof Type.Function f) {
            if (f.typeParameters().isEmpty()
                    && f.parameters().size() == 1
                    && !f.parameters().get(0).rest()
                    && checker.algebra.assignable(Type.INT, f.parameters().get(0).type())) {
                return f.result();
            }
        } else if (fnType instanceof Type.Overloaded ov) {
            for (Type.Function f : ov.alternatives()) {
                if (f.typeParameters().isEmpty()
                        && f.parameters().size() == 1
                        && !f.parameters().get(0).rest()
                        && checker.algebra.assignable(Type.INT, f.parameters().get(0).type())) {
                    return f.result();
                }
            }
        }
        return null;
    }

    private Type tryCheckNonLambdaListTabulate(
            List<BabbleParser.CallParameterContext> args,
            List<Type> explicitArgs,
            Type hint0,
            BabbleParser.CallContext ctx) {
        BabbleParser.ExpressionContext arg0 = args.get(0).expression();
        BabbleParser.ExpressionContext arg1 = args.get(1).expression();
        // Fast skip when arg1 is obviously a scalar/string/null literal.
        BabbleParser.NonOrExprContext inner1 = unwrapNonOr(arg1);
        if (inner1 instanceof BabbleParser.IntegerContext
                || inner1 instanceof BabbleParser.LongLiteralContext
                || inner1 instanceof BabbleParser.FloatLiteralContext
                || inner1 instanceof BabbleParser.DoubleContext
                || inner1 instanceof BabbleParser.Float16LiteralContext
                || inner1 instanceof BabbleParser.Bfloat16LiteralContext
                || inner1 instanceof BabbleParser.StringContext
                || inner1 instanceof BabbleParser.CharLiteralContext
                || inner1 instanceof BabbleParser.BooleanContext
                || inner1 instanceof BabbleParser.NullContext) {
            return null;
        }
        Type t0 = checker.check(arg0, hint0);
        Type t1 = checker.check(arg1, hint0);
        Type retType = tryExtractInitFnReturnSilent(t1);
        if (retType != null) {
            // Re-check integer literal arg0 as int if hint0 narrowed/widened it (e.g. list of byte
            // (4, f)).
            if (unwrapNonOr(arg0) instanceof BabbleParser.IntegerContext
                    && Type.unrefined(t0) != Type.INT) {
                t0 = checker.check(arg0, Type.INT);
            }
            if (checker.algebra.assignable(t0, Type.INT)) {
                checker.subsumes(arg0, t0, Type.INT);
                Type elem;
                if (explicitArgs != null) {
                    elem = explicitArgs.get(0);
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
            List<BabbleParser.CallParameterContext> args,
            List<Type> explicitArgs,
            Type hint0,
            Type t0,
            Type t1) {
        BabbleParser.ExpressionContext arg0 = args.get(0).expression();
        BabbleParser.ExpressionContext arg1 = args.get(1).expression();
        List<BabbleParser.ExpressionContext> exprs = List.of(arg0, arg1);
        List<Type> actuals = List.of(t0, t1);
        Type elemType;
        if (explicitArgs != null) {
            elemType = explicitArgs.get(0);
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
            List<BabbleParser.CallParameterContext> args, List<Type> explicitArgs, Type hintT) {
        int count = args.size();
        List<BabbleParser.ExpressionContext> exprs = new ArrayList<>(count);
        List<Type> actuals = new ArrayList<>(count);
        for (BabbleParser.CallParameterContext arg : args) {
            exprs.add(arg.expression());
            actuals.add(checker.check(arg.expression(), hintT));
        }
        Type elemType;
        if (explicitArgs != null) {
            elemType = explicitArgs.get(0);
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
            elemType = Type.unrefined(actuals.get(0));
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
            List<BabbleParser.CallParameterContext> args,
            List<Type> explicitArgs,
            Type hintK,
            Type hintV) {
        int count = args.size();
        Type entryHint =
                (hintK != null && hintV != null)
                        ? new Type.JavaInstance(Map.Entry.class, List.of(hintK, hintV))
                        : null;
        List<BabbleParser.ExpressionContext> exprs = new ArrayList<>(count);
        List<Type> actuals = new ArrayList<>(count);
        for (BabbleParser.CallParameterContext arg : args) {
            exprs.add(arg.expression());
            actuals.add(checker.check(arg.expression(), entryHint));
        }
        if (explicitArgs != null) {
            Type expectedEntry = new Type.JavaInstance(Map.Entry.class, explicitArgs);
            for (int i = 0; i < count; i++) {
                checker.subsumes(exprs.get(i), actuals.get(i), expectedEntry);
            }
            return new Type[] {explicitArgs.get(0), explicitArgs.get(1)};
        }
        Type keyType = null;
        Type valType = null;
        for (int i = 0; i < count; i++) {
            Type argType = actuals.get(i);
            if (TypeChecker.isUnresolved(argType)) {
                return null;
            }
            Type projected = checker.algebra.projectToJava(argType, Map.Entry.class);
            if (!(projected instanceof Type.JavaInstance entryInst)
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

    private Type checkComparatorArg(
            BabbleParser.ExpressionContext compExpr,
            Type hintT,
            String kind,
            BabbleParser.CallContext ctx) {
        if (hintT != null) {
            Type compPattern = new Type.JavaInstance(Comparator.class, List.of(hintT));
            Type compType = checker.check(compExpr, compPattern);
            checker.subsumes(compExpr, compType, compPattern);
            return hintT;
        }
        Type.TypeVar tv = new Type.TypeVar(null, "T", 0);
        Set<Type.TypeVar> solving = Set.of(tv);
        Type compPattern = new Type.JavaInstance(Comparator.class, List.of(tv));
        ConstraintStore store = checker.algebra.store(solving, true);
        Type actualComp = checker.check(compExpr, compPattern);
        if (TypeChecker.isUnresolved(actualComp)) {
            return Type.ERROR;
        }
        checker.algebra.relate(actualComp, compPattern, TypeAlgebra.RelateMode.ASSIGNABLE, store);
        Type solved = store.solution(tv);
        if (solved == null) {
            checker.warn("Missing type: cannot infer type arguments for " + kind, ctx);
            return Type.ERROR;
        }
        checker.subsumes(
                compExpr, actualComp, new Type.JavaInstance(Comparator.class, List.of(solved)));
        return solved;
    }

    /**
     * Element type of an iterable: the elements of a {@code frozen} iterable are {@code frozen} too
     * (as for a spread, {@code CallSolver.extractSequenceElement}).
     */
    Type extractIterableElement(Type type) {
        if (TypeChecker.isUnresolved(type)) {
            return null;
        }
        Type projected = checker.algebra.projectToJava(type, Iterable.class);
        if (projected instanceof Type.JavaInstance ji && ji.typeArguments().size() == 1) {
            return ji.typeArguments().get(0);
        }
        return null;
    }

    private List<Type> extractMapEntries(Type type) {
        if (TypeChecker.isUnresolved(type)) {
            return null;
        }
        Type projected = checker.algebra.projectToJava(type, Map.class);
        if (projected instanceof Type.JavaInstance ji && ji.typeArguments().size() == 2) {
            return List.of(ji.typeArguments().get(0), ji.typeArguments().get(1));
        }
        return null;
    }

    private boolean checkFromElements(
            BabbleParser.ExpressionContext source,
            Type sourceType,
            boolean isMap,
            Type hint0,
            Type hint1) {
        if (TypeChecker.isUnresolved(sourceType)) {
            return true;
        }
        List<Type> actual =
                isMap ? extractMapEntries(sourceType) : asList(extractIterableElement(sourceType));
        List<Type> declared =
                isMap ? java.util.Arrays.asList(hint0, hint1) : java.util.Arrays.asList(hint0);
        if (actual == null) {
            return true;
        }
        for (int i = 0; i < declared.size(); i++) {
            Type want = declared.get(i);
            Type got = actual.get(i);
            if (want != null
                    && got != null
                    && !TypeChecker.isUnresolved(got)
                    && !checker.algebra.assignable(got, want)) {
                checker.warn("Type error: expected " + want + " elements, got " + got, source);
                return false;
            }
        }
        return true;
    }

    private static List<Type> asList(Type t) {
        return t == null ? null : java.util.Collections.singletonList(t);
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
        if (type instanceof Type.JavaInstance ji) {
            return Comparable.class.isAssignableFrom(ji.type());
        }
        if (type instanceof Type.Instance inst) {
            return TypeAlgebra.implementsJava(inst.descriptor(), Comparable.class);
        }
        return false;
    }

    private List<Capability> inferFromContainerCaps(Type fromType, boolean isMap) {
        if (TypeChecker.isUnresolved(fromType)) {
            return null;
        }
        if (isMap) {
            Type projected = checker.algebra.projectToJava(fromType, Map.class);
            if (projected instanceof Type.JavaInstance ji && ji.typeArgCapabilities().size() == 2) {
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
        if (base instanceof Type.JavaInstance ji && !ji.typeArgCapabilities().isEmpty()) {
            return ji.typeArgCapabilities().get(0);
        }
        if (base instanceof Type.CoreCollection cc && !cc.typeArgCapabilities().isEmpty()) {
            return cc.typeArgCapabilities().get(0);
        }
        return null;
    }
}
