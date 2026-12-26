package org.babblelang.analysis;

import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.lang.reflect.TypeVariable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.NominalRefTypes;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstText;
import org.babblelang.ast.AstType;
import org.babblelang.runtime.jvm.JavaTypes;

/**
 * Unified polymorphic call, operator, and function-value instantiation solver ({@code BIP010}
 * §4.3): argument binding, iterative {@code open -> closed} deferred lambda rounds, Spine-Local
 * {@code Peek}, and coalescing with {@code BIP010-D4} double-widening.
 *
 * <p>Core collection/array factories, Java reflection call solving, and overload-set resolution
 * live in {@link CollectionCallChecker}, {@link JavaCallSolver}, and {@link OverloadCallResolver}
 * (BIP027-I1).
 */
final class CallSolver {
    private List<DimConstraint> callDimConstraints = List.of();

    private static final Method LIST_TO_ARRAY_METHOD;

    static {
        try {
            LIST_TO_ARRAY_METHOD = List.class.getMethod("toArray");
        } catch (NoSuchMethodException e) {
            throw new AssertionError(e);
        }
    }

    private final TypeChecker checker;
    private final CollectionCallChecker collections;
    private final JavaCallSolver javaCalls;
    private final OverloadCallResolver overloads;
    private final ConstructorCallSolver constructors;

    /** The Java method or constructor each call resolved to (for effects and lowering). */
    private final Map<AstNode, Method> resolvedMethods = new IdentityHashMap<>();

    private final Map<AstNode, Constructor<?>> resolvedConstructors = new IdentityHashMap<>();
    private final Set<AstNode> resolvedVarArgs = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<AstNode, LoweringTargets.SpreadAdapt[]> resolvedSpreadAdapts =
            new IdentityHashMap<>();
    private final Map<AstNode, PrimitiveKind> resolvedRestKinds = new IdentityHashMap<>();

    CallSolver(TypeChecker checker) {
        this.checker = checker;
        this.collections = new CollectionCallChecker(checker);
        this.javaCalls = new JavaCallSolver(checker, this);
        this.overloads = new OverloadCallResolver(checker, this);
        this.constructors = new ConstructorCallSolver(checker, this, this.overloads);
    }

    ConstructorCallSolver constructors() {
        return constructors;
    }

    /** Forgets what a walk resolved, before the next one. */
    void reset() {
        resolvedMethods.clear();
        resolvedConstructors.clear();
        resolvedVarArgs.clear();
        resolvedSpreadAdapts.clear();
        resolvedRestKinds.clear();
    }

    void recordConstructor(Executable winner, boolean varArgs, AstNode ctx) {
        if (winner instanceof Constructor<?> constructor) {
            resolvedConstructors.put(ctx, constructor);
            if (varArgs) {
                resolvedVarArgs.add(ctx);
            }
        }
    }

    void recordMethod(Method winner, boolean varArgs, AstNode ctx) {
        resolvedMethods.put(ctx, winner);
        if (varArgs) {
            resolvedVarArgs.add(ctx);
        }
    }

    void recordSpreadAdapts(AstNode ctx, LoweringTargets.SpreadAdapt[] adapts) {
        resolvedSpreadAdapts.put(ctx, adapts);
    }

    Method resolvedMethod(AstNode call) {
        return resolvedMethods.get(call);
    }

    Constructor<?> resolvedConstructor(AstNode call) {
        return resolvedConstructors.get(call);
    }

    boolean isResolvedVarArgs(AstNode call) {
        return resolvedVarArgs.contains(call);
    }

    LoweringTargets.SpreadAdapt[] resolvedSpreadAdapts(AstNode call) {
        return resolvedSpreadAdapts.get(call);
    }

    PrimitiveKind resolvedRestKind(AstNode call) {
        return resolvedRestKinds.get(call);
    }

    /**
     * The type of a call of {@code callee}; {@code recordTarget} records the Java executable it
     * resolves to (not for a union member).
     */
    Type call(Type callee, AstExpr.Call ctx, Type expected, boolean recordTarget) {
        Type result = callInner(callee, ctx, expected, recordTarget);
        if (result == Type.ERROR && hasNothingArgument(ctx)) {
            // An argument never yields a value: the call is never made.
            return Type.NOTHING;
        }
        return result;
    }

    private boolean hasNothingArgument(AstExpr.Call ctx) {
        for (AstExpr.CallArg argument : ctx.args()) {
            if (checker.walk.types.get(argument.value()) == Type.NOTHING) {
                return true;
            }
        }
        return false;
    }

    private Type callInner(Type callee, AstExpr.Call ctx, Type expected, boolean recordTarget) {
        List<AstExpr.CallArg> arguments = ctx.args();
        if (callee == Type.NOTHING) {
            // A callee that never yields a value: the call is never made.
            return Type.NOTHING;
        }
        if (callee == Type.ERROR) {
            return Type.ERROR;
        }
        if (callee instanceof Type.Union union) {
            if (Type.containsNull(union)) {
                checker.warn(AstText.compact(ctx.callee()) + " is not callable", ctx);
                return Type.ERROR;
            }
            for (Type member : union.members()) {
                if (!TypeAlgebra.isCallable(member)) {
                    checker.warn(AstText.compact(ctx.callee()) + " is not callable", ctx);
                    return Type.ERROR;
                }
            }
            List<Type> results = new ArrayList<>(union.members().size());
            for (Type member : union.members()) {
                Type r = call(member, ctx, expected, false);
                if (r == Type.ERROR) {
                    return Type.ERROR;
                }
                results.add(r);
            }
            return Type.union(results);
        }
        if (callee instanceof Type.CoreCollection cc) {
            return collections.coreCollectionCall(
                    cc.kind(),
                    cc.typeArguments().isEmpty() ? null : cc.typeArguments(),
                    cc.typeArgCapabilities().isEmpty() ? null : cc.typeArgCapabilities(),
                    ctx,
                    expected);
        }
        if (callee instanceof Type.ArrayOfFactory af) {
            return collections.arrayOfCall(af, ctx, expected);
        }
        if (callee instanceof Type.CoreFlagSet cf) {
            return FlagSetTypeAnnotations.callCoreFlagSet(checker, cf, ctx, expected);
        }
        if (callee instanceof Type.TensorMethod tm) {
            return TensorCallTyping.call(checker, tm, ctx, expected);
        }
        if (callee instanceof Type.Overloaded overloaded) {
            return overloads.overloadedCall(overloaded, arguments, ctx, expected);
        }
        if (callee instanceof Type.Function function) {
            function = checker.pathDims.instantiateDependentFunction(function, arguments, ctx);
            List<? extends AstNode> decls = checker.parameterDecls(function);
            // Under BIP053 §4.3.2, every const-borrowed parameter enables read-only covariance
            // (TypeVariance + Capability.view) regardless of return type.
            Set<Integer> relaxed =
                    withCapturedCallbacks(
                            function.forwardedEffectParams(),
                            function.parameters(),
                            function.result());
            if (function.typeParameters().isEmpty()) {
                bind(function.parameters(), decls, arguments, ctx, true, relaxed);
                return instantiateCapturedCallings(
                        function.result(), function.parameters(), arguments);
            }
            List<DimConstraint> prevCons = callDimConstraints;
            callDimConstraints = function.dimConstraints();
            Type result;
            try {
                result =
                        genericBabbleCall(
                                function.typeParameters(),
                                function.parameters(),
                                decls,
                                function.result(),
                                function.effects().uniqueResult(),
                                relaxed,
                                arguments,
                                ctx,
                                AstText.compact(ctx.callee()),
                                expected);
            } finally {
                callDimConstraints = prevCons;
            }
            return instantiateCapturedCallings(result, function.parameters(), arguments);
        }
        if (callee instanceof Type.ClassValue value && !value.descriptor().isInterface()) {
            if (value.descriptor().isEnum()) {
                String enumName = value.descriptor().name;
                checker.warn(
                        "Cannot instantiate enum: "
                                + enumName
                                + ". Use enum constants or "
                                + enumName
                                + ".fromValue(...)",
                        ctx);
                return Type.ERROR;
            }
            return constructors.callClassConstructor(
                    value.descriptor(),
                    value.typeArguments(),
                    value.typeArgCapabilities(),
                    arguments,
                    ctx,
                    expected,
                    false);
        }
        if (callee instanceof Type.JavaClassValue value) {
            Class<?> java = value.type();
            if (!value.typeArguments().isEmpty()) {
                List<Type> explicitTypeArgs = value.typeArguments();
                if (java.isInterface()
                        && arguments.size() == 1
                        && arguments.getFirst().label() == null
                        && JavaTypes.isFunctionalInterface(java)) {
                    Type.JavaInstance samTarget =
                            new Type.JavaInstance(
                                    java, explicitTypeArgs, value.typeArgCapabilities());
                    AstExpr argExpr = arguments.getFirst().value();
                    Type actualArg = checker.check(argExpr, samTarget);
                    checker.subsumes(argExpr, actualArg, samTarget);
                    return samTarget;
                }
                TypeVariable<?>[] classParams = java.getTypeParameters();
                Map<TypeVariable<?>, Type> env = new HashMap<>();
                for (int i = 0; i < classParams.length; i++) {
                    env.put(classParams[i], explicitTypeArgs.get(i));
                }
                List<Type> argumentTypes = new ArrayList<>();
                JavaCallSolver.JavaCallMatch<Executable> match =
                        javaCalls.javaCall(
                                Arrays.asList(java.getConstructors()),
                                java.getCanonicalName(),
                                env,
                                arguments,
                                ctx,
                                expected,
                                argumentTypes);
                List<Executable> matching = match.applicable();
                Executable winner =
                        matching.isEmpty()
                                ? null
                                : matching.size() == 1
                                        ? matching.getFirst()
                                        : JavaApplicability.mostSpecific(matching, match.varArgs());
                if (winner != null) {
                    if (recordTarget) {
                        recordConstructor(winner, match.varArgs(), ctx);
                    }
                    javaCalls.checkJavaArgumentWidening(
                            winner, env, arguments, argumentTypes, match.varArgs(), ctx);
                }
                return new Type.JavaInstance(java, explicitTypeArgs, value.typeArgCapabilities());
            }
            if (java.isInterface()
                    && arguments.size() == 1
                    && arguments.getFirst().label() == null
                    && JavaTypes.isFunctionalInterface(java)) {
                return javaCalls.javaGenericSamCall(
                        java, arguments.getFirst().value(), ctx, expected);
            }
            return javaCalls.javaConstructorCall(java, arguments, ctx, expected, recordTarget);
        }
        if (callee instanceof Type.JavaMethod method) {
            if ("toArray".equals(method.name())
                    && arguments.isEmpty()
                    && method.methodTypeArguments().isEmpty()
                    && List.class.isAssignableFrom(method.owner())
                    && method.typeArguments().size() == 1
                    && !CollectionCallChecker.dependsOnTypeVar(method.typeArguments().getFirst())) {
                if (recordTarget) {
                    recordMethod(LIST_TO_ARRAY_METHOD, false, ctx);
                }
                Type elem = method.typeArguments().getFirst();
                Capability elemCap =
                        method.typeArgCapabilities().size() == 1
                                ? method.typeArgCapabilities().getFirst()
                                : null;
                return elemCap != null ? new Type.Array(elem, elemCap) : new Type.Array(elem);
            }
            List<Method> all = JavaTypes.methods(method.owner(), method.name());
            Map<TypeVariable<?>, Type> receiverEnv =
                    method.typeArguments().isEmpty()
                            ? Map.of()
                            : JavaTypeBridge.javaTypeEnv(method.owner(), method.typeArguments());
            if (!method.methodTypeArguments().isEmpty()) {
                List<Type> explicitTypeArgs = method.methodTypeArguments();
                List<Method> candidates =
                        javaCalls.matchingGenericJavaMethods(all, receiverEnv, explicitTypeArgs);
                if (candidates.isEmpty()) {
                    checker.warn(AstText.compact(ctx.callee()) + " is not generic", ctx);
                    synthAll(arguments);
                    return Type.ERROR;
                }
                Map<TypeVariable<?>, Type> callEnv = new HashMap<>(receiverEnv);
                for (Method candidate : candidates) {
                    TypeVariable<?>[] mParams = candidate.getTypeParameters();
                    for (int i = 0; i < mParams.length; i++) {
                        callEnv.put(mParams[i], explicitTypeArgs.get(i));
                    }
                }
                List<Type> argumentTypes = new ArrayList<>();
                JavaCallSolver.JavaCallMatch<Method> match =
                        javaCalls.javaCall(
                                candidates,
                                method.owner().getCanonicalName() + "." + method.name(),
                                callEnv,
                                arguments,
                                ctx,
                                expected,
                                argumentTypes);
                List<Method> applicable = match.applicable();
                if (applicable.isEmpty()) {
                    return Type.ERROR;
                }
                Method best =
                        applicable.size() == 1
                                ? applicable.getFirst()
                                : JavaApplicability.mostSpecific(applicable, match.varArgs());
                if (best == null) {
                    return Type.ERROR;
                }
                if (recordTarget) {
                    recordMethod(best, match.varArgs(), ctx);
                }
                Map<TypeVariable<?>, Type> bestEnv = new HashMap<>(receiverEnv);
                TypeVariable<?>[] bestParams = best.getTypeParameters();
                for (int i = 0; i < bestParams.length; i++) {
                    bestEnv.put(bestParams[i], explicitTypeArgs.get(i));
                }
                javaCalls.checkJavaArgumentWidening(
                        best, bestEnv, arguments, argumentTypes, match.varArgs(), ctx);
                CollectionLookupChecker.checkJavaMethodCall(
                        checker, best, arguments, argumentTypes, ctx);
                return JavaTypeBridge.javaMethodResult(best, bestEnv, checker.algebra);
            }
            Map<TypeVariable<?>, Capability> receiverCapEnv =
                    method.typeArgCapabilities().isEmpty()
                            ? Map.of()
                            : JavaCapabilityEnv.build(method.owner(), method.typeArgCapabilities());
            return javaCalls.javaMethodCall(
                    all,
                    method.owner().getCanonicalName() + "." + method.name(),
                    receiverEnv,
                    receiverCapEnv,
                    arguments,
                    ctx,
                    expected,
                    recordTarget);
        }
        checker.warn(AstText.compact(ctx.callee()) + " is not callable", ctx);
        return Type.ERROR;
    }

    Type callDelegatingConstructor(
            TypeDescriptor node, List<Type.TypeVar> classVars, AstExpr.Call ctx, Type expected) {
        return constructors.callDelegatingConstructor(node, classVars, ctx, expected);
    }

    void checkConstructorVisibility(TypeDescriptor node, int ctorIndex, AstExpr.Call ctx) {
        constructors.checkConstructorVisibility(node, ctorIndex, ctx);
    }

    Type bindSingleConstructor(
            TypeDescriptor node,
            int ctorIndex,
            List<Type.TypeVar> classVars,
            List<Type> explicitTypeArgs,
            List<AstExpr.CallArg> arguments,
            AstExpr.Call ctx,
            Type expected) {
        return constructors.bindSingleConstructor(
                node, ctorIndex, classVars, explicitTypeArgs, arguments, ctx, expected);
    }

    /**
     * Instantiates an unapplied generic function value {@code fn} against a monomorphic function or
     * Java SAM {@code expected}, or preserves {@code fn} polymorphically otherwise ({@code
     * BIP021-D20}).
     */
    Type instantiateFunctionValue(Type.Function fn, AstExpr ctx, String name, Type expected) {
        if (expected == null
                || expected == Type.ERROR
                || expected == Type.ANY
                || expected == Type.NULLABLE_ANY) {
            return fn;
        }
        Type target = Type.withoutNull(expected);
        Type.Function expectedFn = null;
        if (target instanceof Type.Function f) {
            if (!f.typeParameters().isEmpty()) {
                return fn;
            }
            expectedFn = f;
        } else if (JavaTypeBridge.resolveJavaSam(target)
                instanceof JavaTypeBridge.JavaSamResolution.Valid valid) {
            expectedFn = JavaTypeBridge.samFunctionType(valid.samType(), checker.effectChecker);
        }
        if (expectedFn == null) {
            return fn;
        }
        Set<Type.TypeVar> solving = Set.copyOf(fn.typeParameters());
        Type.Function unparameterized =
                new Type.Function(
                        List.of(),
                        fn.parameters(),
                        fn.result(),
                        fn.returnCapability(),
                        fn.effects(),
                        fn.forwardedEffectParams(),
                        fn.capturedCallings());
        AstExpr.Fn lit = checker.walk.functionLiterals.get(fn);
        if (lit != null) {
            checker.walk.functionLiterals.put(unparameterized, lit);
        }
        ConstraintStore store = checker.algebra.store(solving, false);
        if (!checker.algebra.relate(
                unparameterized, expectedFn, TypeAlgebra.RelateMode.ASSIGNABLE, store)) {
            return fn;
        }
        Map<Type.TypeVar, Type> inferred =
                solveAll(fn.typeParameters(), store, Map.of(), List.of(), List.of());
        if (inferred == null) {
            checker.warn("Missing type: cannot infer type arguments for " + name, ctx);
            return Type.ERROR;
        }
        if (!checkBabbleBounds(fn.typeParameters(), inferred, ctx, null)) {
            return Type.ERROR;
        }
        if (checker.algebra.findPrimitiveArraySubstitution(unparameterized, inferred) != null) {
            return unparameterized;
        }
        return checker.algebra.substitute(unparameterized, inferred);
    }

    boolean checkBabbleBoundsPublic(
            List<Type.TypeVar> vars,
            Map<Type.TypeVar, Type> env,
            AstNode ctx,
            AstType.TypeArgs typeArgsCtx) {
        return checkBabbleBounds(vars, env, ctx, typeArgsCtx);
    }

    /** Verifies every declared upper bound on {@code vars} against {@code env} (BIP021-D19). */
    private boolean checkBabbleBounds(
            List<Type.TypeVar> vars,
            Map<Type.TypeVar, Type> env,
            AstNode ctx,
            AstType.TypeArgs typeArgsCtx) {
        for (int i = 0; i < vars.size(); i++) {
            Type.TypeVar tv = vars.get(i);
            Type arg = env.get(tv);
            if (tv.isVariadic()
                    && arg != null
                    && !TypeChecker.isUnresolved(arg)
                    && !(arg instanceof Type.Tuple)
                    && !(arg instanceof Type.TypeVar av && av.isVariadic())) {
                AstNode errNode =
                        typeArgsCtx != null
                                ? TypeAnnotations.typeArgumentNode(typeArgsCtx, i)
                                : ctx;
                checker.warn(
                        "Type error: variadic type parameter "
                                + tv.name()
                                + " requires a tuple type argument, got "
                                + arg,
                        errNode);
                return false;
            }
            if (tv.bound() != null && tv.bound() != Type.ERROR) {
                Type subBound = checker.algebra.substitute(tv.bound(), env);
                boolean ok =
                        arg == null
                                || TypeChecker.isUnresolved(arg)
                                || subBound == Type.ERROR
                                || (tv.isVariadic()
                                        ? TuplePackAlgebra.satisfiesPackBound(
                                                checker.algebra, tv, arg, subBound)
                                        : checker.algebra.assignable(arg, subBound));
                if (!ok) {
                    AstNode errNode =
                            typeArgsCtx != null
                                    ? TypeAnnotations.typeArgumentNode(typeArgsCtx, i)
                                    : ctx;
                    checker.warn(
                            "Type error: type argument "
                                    + arg
                                    + " does not satisfy bound "
                                    + subBound,
                            errNode);
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * When a solved type variable with a Java SAM / SAM+markers bound holds a type that may contain
     * a Babble callable (directly, frozen, or inside a union/nullable), promotes it to the
     * substituted SAM bound (preserving non-nullness when {@code arg} is non-null).
     */
    Type promoteCallableToSamBound(Type arg, Type rawBound, Map<Type.TypeVar, Type> env) {
        if (arg == null
                || rawBound == null
                || rawBound == Type.ERROR
                || !TypeAlgebra.mayContainBabbleCallable(arg)) {
            return arg;
        }
        Type subBound = checker.algebra.substitute(rawBound, env);
        Type targetBound = Type.containsNull(arg) ? subBound : Type.withoutNull(subBound);
        if (JavaTypeBridge.resolveJavaSam(targetBound)
                        instanceof JavaTypeBridge.JavaSamResolution.Valid
                && checker.algebra.assignable(arg, targetBound)) {
            return targetBound;
        }
        return arg;
    }

    /**
     * {@code forwarded} plus the callback parameters the result captures and forwards ({@code
     * compose}'s {@code f} and {@code g}, BIP017-D5): like a {@code calling} parameter, they accept
     * a callback of any effects.
     */
    static Set<Integer> withCapturedCallbacks(
            Set<Integer> forwarded, List<Type.Parameter> parameters, Type result) {
        Set<String> captured = Type.Function.capturedCallingsOf(result);
        if (captured.isEmpty()) {
            return forwarded;
        }
        Set<Integer> relaxed = new LinkedHashSet<>(forwarded);
        for (int i = 0; i < parameters.size(); i++) {
            if (captured.contains(parameters.get(i).name())
                    && parameters.get(i).type() instanceof Type.Function) {
                relaxed.add(i);
            }
        }
        return relaxed;
    }

    /**
     * The result of a call, with the effects of the callbacks it was given folded into every
     * function type of the result that captures them (BIP017-D5): {@code compose(h, k)} of an
     * {@code io h} is an {@code io} function. A callback the call doesn't give stays captured.
     */
    Type instantiateCapturedCallings(
            Type result, List<Type.Parameter> parameters, List<AstExpr.CallArg> arguments) {
        if (result == Type.ERROR || Type.Function.capturedCallingsOf(result).isEmpty()) {
            return result;
        }
        Map<String, Type> given = new HashMap<>();
        Type.Parameter[] argParams = mapArgumentsToParameters(parameters, arguments);
        for (int i = 0; i < arguments.size(); i++) {
            if (argParams[i] != null) {
                given.put(argParams[i].name(), checker.synth(arguments.get(i).value()));
            }
        }
        return instantiateCapturedCallings(result, given);
    }

    private static Type instantiateCapturedCallings(Type type, Map<String, Type> given) {
        if (type instanceof Type.Union union) {
            List<Type> members = new ArrayList<>(union.members().size());
            for (Type member : union.members()) {
                members.add(instantiateCapturedCallings(member, given));
            }
            return Type.union(members);
        }
        if (!(type instanceof Type.Function fn)) {
            return type;
        }
        Type result = instantiateCapturedCallings(fn.result(), given);
        EffectSet effects = fn.effects();
        Set<String> remaining = new TreeSet<>();
        for (String name : fn.capturedCallings()) {
            Type callback = given.get(name);
            if (callback == null) {
                remaining.add(name);
                continue;
            }
            for (Type member : Type.membersOf(callback)) {
                if (member instanceof Type.Function cb) {
                    effects = effects.combineForwarded(cb.effects());
                } else if (member != Type.NULL && member != Type.ERROR) {
                    // A callback of unknown effects (a Java functional object): assume the worst.
                    effects = effects.combineForwarded(EffectSet.IO_DECLARED);
                }
            }
        }
        if (result == fn.result() && remaining.equals(fn.capturedCallings())) {
            return fn;
        }
        return new Type.Function(
                fn.typeParameters(),
                fn.parameters(),
                result,
                fn.returnCapability(),
                effects,
                fn.forwardedEffectParams(),
                remaining);
    }

    void bind(
            List<Type.Parameter> parameters,
            List<? extends AstNode> declarations,
            List<AstExpr.CallArg> arguments,
            AstNode ctx,
            boolean frozenBorrowSafe,
            Set<Integer> forwardedEffectParams) {
        if (TupleTypeChecker.tryBindWithTupleSpreadOrPack(
                checker,
                this,
                parameters,
                declarations,
                arguments,
                ctx,
                frozenBorrowSafe,
                forwardedEffectParams)) {
            return;
        }
        String[] names = argumentNames(arguments);
        ArgumentBinder.BindResult res = bindArguments(parameters, names);
        boolean bindingError = false;
        if (!res.unknownNames().isEmpty()) {
            checker.warn("No such parameter: " + String.join(", ", res.unknownNames()), ctx);
            bindingError = true;
        } else if (res.outOfPosition() != null) {
            checker.warn("Named argument out of position: " + res.outOfPosition(), ctx);
            bindingError = true;
        } else if (res.duplicate() != null) {
            checker.warn("Parameter given twice: " + res.duplicate(), ctx);
            bindingError = true;
        } else if (res.extraPositional() > 0) {
            int declared =
                    res.keywordOnlyStart() < parameters.size()
                            ? res.keywordOnlyStart()
                            : parameters.size();
            int given =
                    res.keywordOnlyStart() < parameters.size()
                            ? res.positionalCount()
                            : (res.distinctNameCount() > 0
                                    ? res.positionalCount() + res.distinctNameCount()
                                    : arguments.size());
            checker.warn(
                    "Too many parameters: " + declared + " declared, " + given + " given", ctx);
            bindingError = true;
        }
        int[] matched = res.paramToArg();
        boolean[] checked = new boolean[arguments.size()];
        LoweringTargets.SpreadAdapt[] adapts = null;
        for (int index = 0; index < parameters.size(); index++) {
            Type.Parameter parameter = parameters.get(index);
            if (parameter.rest()) {
                resolvedRestKinds.put(ctx, PrimitiveKind.of(parameter.type()));
                boolean borrowReadOnly = frozenBorrowSafe && !parameter.mut();
                Type expectedElem = parameter.type();
                if (forwardedEffectParams.contains(index)
                        && expectedElem instanceof Type.Function cbType) {
                    expectedElem =
                            cbType.withEffects(cbType.effects().relaxedForForwardedCallback());
                }
                for (int argIdx : res.restArgs()) {
                    checked[argIdx] = true;
                    AstExpr.CallArg argCtx = arguments.get(argIdx);
                    AstExpr argument = argCtx.value();
                    if (argCtx.spread()) {
                        Type actual = checker.check(argument, null);
                        if (!TypeChecker.isUnresolved(actual)) {
                            Type elem = extractSequenceElement(actual);
                            if (elem == null) {
                                checker.warn(
                                        "Type error: expected iterable or array, got " + actual,
                                        argument);
                            } else if (!TypeChecker.isUnresolved(elem)
                                    && !TypeChecker.isUnresolved(expectedElem)) {
                                LoweringTargets.JavaSamTarget elemSam =
                                        samTargetForElement(expectedElem);
                                boolean needsSamAdapt =
                                        elemSam != null
                                                && TypeAlgebra.mayContainBabbleCallable(elem);
                                TypeAlgebra.RelateMode mode =
                                        needsSamAdapt
                                                ? TypeAlgebra.RelateMode.ASSIGNABLE
                                                : TypeAlgebra.RelateMode.SUBTYPE;
                                boolean ok =
                                        checker.algebra.relate(
                                                elem,
                                                expectedElem,
                                                mode,
                                                null,
                                                borrowReadOnly,
                                                false);
                                if (!ok) {
                                    checker.warn(
                                            "Type error: expected "
                                                    + expectedElem
                                                    + " elements, got "
                                                    + elem,
                                            argument);
                                } else if (needsSamAdapt) {
                                    if (adapts == null) {
                                        adapts = new LoweringTargets.SpreadAdapt[arguments.size()];
                                    }
                                    adapts[argIdx] =
                                            LoweringTargets.SpreadAdapt.toIterable(elemSam);
                                } else if (!iteratesWithoutEffects(actual)) {
                                    // Materialize an arbitrary Iterable at the call site, as Wasm
                                    // does, so its iterator's effects belong to the caller
                                    // (BIP032 round 28).
                                    if (adapts == null) {
                                        adapts = new LoweringTargets.SpreadAdapt[arguments.size()];
                                    }
                                    adapts[argIdx] = LoweringTargets.SpreadAdapt.TO_LIST_COPY;
                                }
                            }
                        }
                    } else {
                        Type actual =
                                borrowReadOnly
                                        ? checker.checkBorrow(argument, expectedElem)
                                        : checker.check(argument, expectedElem);
                        bindArgument(null, actual, expectedElem, borrowReadOnly, argument);
                    }
                }
                continue;
            }
            int found = matched[index];
            if (found < 0) {
                if (!parameter.optional() && !bindingError) {
                    checker.warn("Missing parameter: " + parameter.name(), ctx);
                }
                continue;
            }
            checked[found] = true;
            AstExpr.CallArg argCtx = arguments.get(found);
            AstExpr argument = argCtx.value();
            AstNode decl =
                    declarations != null && index < declarations.size()
                            ? declarations.get(index)
                            : null;
            Type expectedParam = parameter.type();
            if (forwardedEffectParams.contains(index)
                    && expectedParam instanceof Type.Function cbType) {
                expectedParam = cbType.withEffects(cbType.effects().relaxedForForwardedCallback());
            }
            if (argCtx.spread()) {
                Type actual = checker.check(argument, null);
                boolean borrowReadOnly = frozenBorrowSafe && !parameter.mut();
                LoweringTargets.SpreadAdapt adapt =
                        checkSpreadIntoParam(
                                argument,
                                actual,
                                parameter.name(),
                                expectedParam,
                                parameter.borrow(),
                                parameter.mut(),
                                borrowReadOnly);
                if (adapt != null) {
                    if (adapts == null) {
                        adapts = new LoweringTargets.SpreadAdapt[arguments.size()];
                    }
                    adapts[found] = adapt;
                }
            } else {
                boolean borrowReadOnly = frozenBorrowSafe && !parameter.mut();
                Type actual =
                        borrowReadOnly
                                ? checker.checkBorrow(argument, expectedParam)
                                : checker.check(argument, expectedParam);
                bindArgument(decl, actual, expectedParam, borrowReadOnly, argument);
            }
        }
        if (adapts != null) {
            resolvedSpreadAdapts.put(ctx, adapts);
        }
        for (int i = 0; i < arguments.size(); i++) {
            if (!checked[i]) {
                checker.synth(arguments.get(i).value());
            }
        }
    }

    /**
     * Element type of an iterable or array (never a bare {@code Iterator} or nullable sequence).
     */
    Type extractSequenceElement(Type type) {
        if (type == null || TypeChecker.isUnresolved(type) || Type.containsNull(type)) {
            return null;
        }
        return type instanceof Type.Array arr
                ? arr.element()
                : collections.extractIterableElement(type);
    }

    /** Whether a parameter of type {@code target} accepts a spread argument ({@code BIP021-D7}). */
    boolean isSequenceTarget(Type target) {
        if (target == null || TypeChecker.isUnresolved(target)) {
            return false;
        }
        Type base = Type.withoutNull(target);
        if (base instanceof Type.Array) {
            return true;
        }
        return checker.algebra.projectToJava(base, Iterable.class) != null;
    }

    /**
     * Element type pattern of a sequence conversion target ({@code array}, {@code list}, or {@code
     * Iterable}).
     */
    Type sequenceTargetElement(Type target) {
        if (target == null || TypeChecker.isUnresolved(target)) {
            return null;
        }
        Type base = Type.withoutNull(target);
        if (base instanceof Type.Array arr) {
            return arr.element();
        }
        if (base instanceof Type.JavaInstance ji
                && ji.typeArguments().size() == 1
                && (ji.type() == Iterable.class || ji.type() == List.class)) {
            return ji.typeArguments().getFirst();
        }
        return null;
    }

    /**
     * True when spreading {@code source} cannot run user code: arrays, tuples, strings, Babble
     * collections and {@code java.*} collections. Any other {@code Iterable} (a Babble class) has
     * an iterator of its own.
     */
    private static boolean iteratesWithoutEffects(Type source) {
        for (Type m : Type.membersOf(Type.withoutNull(source))) {
            boolean builtin =
                    m instanceof Type.Array
                            || m instanceof Type.Tuple
                            || m instanceof Type.CoreCollection
                            || m == Type.STRING
                            || (m instanceof Type.JavaInstance ji
                                    && java.util.Collection.class.isAssignableFrom(ji.type())
                                    && ji.type().getName().startsWith("java."));
            if (!builtin) {
                return false;
            }
        }
        return true;
    }

    static LoweringTargets.JavaSamTarget samTargetForElement(Type elemType) {
        if (JavaTypeBridge.resolveJavaSam(elemType)
                instanceof JavaTypeBridge.JavaSamResolution.Valid valid) {
            return valid.toTarget();
        }
        return null;
    }

    /**
     * Classifies the adaptation needed to spread {@code sourceType} into a non-rest parameter of
     * type {@code targetParamType}, returning null if incompatible (without reporting errors).
     */
    LoweringTargets.SpreadAdapt classifySpread(
            Type sourceType,
            Type targetParamType,
            boolean targetBorrowed,
            boolean targetMut,
            boolean borrowReadOnly) {
        if (TypeChecker.isUnresolved(sourceType) || TypeChecker.isUnresolved(targetParamType)) {
            return null;
        }
        if (!isSequenceTarget(targetParamType)) {
            return null;
        }
        Type sourceElem = extractSequenceElement(sourceType);
        if (sourceElem == null) {
            return null;
        }
        Type targetElem = sequenceTargetElement(targetParamType);
        LoweringTargets.JavaSamTarget elemSam =
                targetElem != null ? samTargetForElement(targetElem) : null;
        boolean needsSamAdapt = elemSam != null && TypeAlgebra.mayContainBabbleCallable(sourceElem);
        if (!needsSamAdapt) {
            Capability srcElemCap = sequenceElementCapability(sourceType);
            Capability dstElemCap = sequenceElementCapability(targetParamType);
            if (dstElemCap != null
                    && dstElemCap.isMut()
                    && srcElemCap != null
                    && !srcElemCap.isMut()
                    && !checker.isDeeplyImmutable(sourceElem)) {
                return null;
            }
        }
        if (!needsSamAdapt
                && targetBorrowed
                && !targetMut
                && checker.algebra.relate(
                        sourceType,
                        targetParamType,
                        TypeAlgebra.RelateMode.ASSIGNABLE,
                        null,
                        borrowReadOnly,
                        true)) {
            return LoweringTargets.SpreadAdapt.AS_IS;
        }
        Type baseTarget = Type.withoutNull(targetParamType);
        if (baseTarget instanceof Type.JavaInstance ji
                && ji.type() == Iterable.class
                && ji.typeArguments().size() == 1) {
            if (checker.algebra.relate(
                    sourceElem,
                    targetElem,
                    TypeAlgebra.RelateMode.SUBTYPE,
                    null,
                    borrowReadOnly,
                    false)) {
                if (targetMut || !targetBorrowed) {
                    return LoweringTargets.SpreadAdapt.toList(
                            false, needsSamAdapt ? elemSam : null);
                }
                return LoweringTargets.SpreadAdapt.toIterable(needsSamAdapt ? elemSam : null);
            }
            return null;
        }
        if (baseTarget instanceof Type.JavaInstance ji
                && ji.type() == List.class
                && ji.typeArguments().size() == 1) {
            if (checker.algebra.relate(
                    sourceElem,
                    targetElem,
                    TypeAlgebra.RelateMode.SUBTYPE,
                    null,
                    borrowReadOnly,
                    false)) {
                if (!needsSamAdapt && sourceType instanceof Type.Array && borrowReadOnly) {
                    return LoweringTargets.SpreadAdapt.TO_LIST_BORROWED;
                }
                return LoweringTargets.SpreadAdapt.toList(false, needsSamAdapt ? elemSam : null);
            }
            return null;
        }
        if (baseTarget instanceof Type.Array arr) {
            if (checker.algebra.relate(
                    sourceElem,
                    targetElem,
                    TypeAlgebra.RelateMode.ASSIGNABLE,
                    null,
                    false,
                    false)) {
                Class<?> arrCls = JavaTypeBridge.checkedArrayClass(arr);
                Class<?> comp = arrCls != null ? arrCls.getComponentType() : Object.class;
                String compNominalDesc =
                        NominalRefTypes.encodeArrayComponentDescriptor(arr.element());
                return LoweringTargets.SpreadAdapt.toArray(
                        comp, needsSamAdapt ? elemSam : null, compNominalDesc);
            }
            return null;
        }
        return null;
    }

    /**
     * Validates a spread into a non-rest parameter, emitting {@code BIP021-D7} diagnostics on
     * failure.
     */
    private LoweringTargets.SpreadAdapt checkSpreadIntoParam(
            AstExpr argument,
            Type actual,
            String paramName,
            Type expectedParam,
            boolean targetBorrowed,
            boolean targetMut,
            boolean borrowReadOnly) {
        if (TypeChecker.isUnresolved(actual) || TypeChecker.isUnresolved(expectedParam)) {
            return null;
        }
        if (!isSequenceTarget(expectedParam)) {
            checker.warn("Spread into a parameter that takes no sequence: " + paramName, argument);
            return null;
        }
        Type sourceElem = extractSequenceElement(actual);
        if (sourceElem == null) {
            checker.warn("Type error: expected iterable or array, got " + actual, argument);
            return null;
        }
        LoweringTargets.SpreadAdapt adapt =
                classifySpread(actual, expectedParam, targetBorrowed, targetMut, borrowReadOnly);
        if (adapt != null) {
            return adapt;
        }
        Type targetElem = sequenceTargetElement(expectedParam);
        if (targetElem != null) {
            Capability dstElemCap = sequenceElementCapability(expectedParam);
            String expectedStr =
                    (dstElemCap != null
                                    && dstElemCap.isMut()
                                    && !checker.isDeeplyImmutable(targetElem))
                            ? ("mut " + targetElem)
                            : targetElem.toString();
            checker.warn(
                    "Type error: expected " + expectedStr + " elements, got " + sourceElem,
                    argument);
        } else {
            checker.subsumes(argument, actual, expectedParam);
        }
        return null;
    }

    private Capability sequenceElementCapability(Type seqType) {
        if (seqType == null || TypeChecker.isUnresolved(seqType)) {
            return null;
        }
        Capability joined = null;
        for (Type m : Type.membersOf(Type.withoutNull(seqType))) {
            Capability c = null;
            if (m instanceof Type.Array arr) {
                c = arr.elementCapability();
            } else if (m instanceof Type.JavaInstance ji && !ji.typeArgCapabilities().isEmpty()) {
                c = ji.typeArgCapabilities().getFirst();
            } else if (m instanceof Type.CoreCollection cc && !cc.typeArgCapabilities().isEmpty()) {
                c = cc.typeArgCapabilities().getFirst();
            }
            if (c != null) {
                joined = joined == null ? c : Capability.join(joined, c);
            }
        }
        return joined;
    }

    void bindArgument(
            AstNode decl,
            Type actual,
            Type expectedParam,
            boolean borrowReadOnly,
            AstNode argument) {
        if (decl != null && checker.walk.p7Params.contains(decl)) {
            Type inferredParam = checker.slots.inferredType(SlotInference.PARAMS, decl);
            boolean substitutedClassTypeVar =
                    inferredParam != null
                            && Type.hasTypeVar(inferredParam)
                            && !expectedParam.equals(inferredParam);
            if (substitutedClassTypeVar) {
                if (borrowReadOnly) {
                    checker.callableTyper.subsumesBorrow(argument, actual, expectedParam);
                } else {
                    checker.subsumes(argument, actual, expectedParam);
                }
            } else {
                checker.callableTyper.recordInferredParam(decl, actual, argument);
                Type latest = checker.slots.inferredType(SlotInference.PARAMS, decl);
                if (latest != null) {
                    checker.coerce(argument, actual, latest);
                }
            }
        } else if (borrowReadOnly) {
            checker.callableTyper.subsumesBorrow(argument, actual, expectedParam);
        } else {
            checker.subsumes(argument, actual, expectedParam);
        }
    }

    /**
     * {@code a + b}, or {@code -a}, on an instance of a class or interface: typed as the call of
     * its operator method, {@code a.plus(b)} ({@code argument} null for {@code a.neg()}).
     */
    Type operatorCall(
            Type receiver,
            String method,
            AstNode argument,
            Type argumentType,
            AstNode at,
            String receiverText) {
        Type callee = checker.members.member(receiver, method, false, at, receiverText);
        if (callee instanceof Type.Overloaded set) {
            return overloads.overloadedOperatorCall(
                    receiver, method, set, argument, argumentType, at, receiverText);
        }
        if (!(callee instanceof Type.Function function)) {
            if (!TypeChecker.isUnresolved(callee) && !TypeAlgebra.isCallable(callee)) {
                checker.warn(receiverText + "." + method + " is not callable", at);
            }
            return Type.ERROR;
        }
        List<Type.Parameter> parameters = function.parameters();
        int given = argument == null ? 0 : 1;
        if (given < parameters.size() && !parameters.get(given).optional()) {
            checker.warn("Missing parameter: " + parameters.get(given).name(), at);
            return function.result();
        }
        if (given > parameters.size()) {
            checker.warn(
                    "Too many parameters: " + parameters.size() + " declared, " + given + " given",
                    at);
            return function.result();
        }
        Type resultType = function.result();
        Type expectedParam = argument != null ? parameters.getFirst().type() : null;
        if (!function.typeParameters().isEmpty()) {
            Map<Type.TypeVar, Type> env = new LinkedHashMap<>();
            if (argument != null) {
                ConstraintStore store =
                        checker.algebra.store(Set.copyOf(function.typeParameters()), true);
                boolean borrowReadOnly = !parameters.getFirst().mut();
                checker.algebra.relate(
                        argumentType,
                        expectedParam,
                        TypeAlgebra.RelateMode.ASSIGNABLE,
                        store,
                        borrowReadOnly,
                        false);
                for (Type.TypeVar tv : function.typeParameters()) {
                    Type sol = store.solution(tv);
                    if (sol != null && sol != Type.ERROR) {
                        env.put(tv, sol);
                    }
                }
                for (Type.TypeVar tv : function.typeParameters()) {
                    Type arg = env.get(tv);
                    Type promoted = promoteCallableToSamBound(arg, tv.bound(), env);
                    if (promoted != arg) {
                        env.put(tv, promoted);
                    }
                }
                if (!checkBabbleBounds(function.typeParameters(), env, at, null)) {
                    return Type.ERROR;
                }
                String badArrayMsg =
                        findGenericBabbleArrayError(
                                function.typeParameters(), parameters, resultType, null, env);
                if (badArrayMsg != null) {
                    checker.warn(badArrayMsg, at);
                    return Type.ERROR;
                }
                expectedParam = checker.algebra.substitute(expectedParam, env);
                resultType = checker.algebra.substitute(resultType, env);
            }
            Set<Type.TypeVar> ownVars = Set.copyOf(function.typeParameters());
            if (Type.anyMatch(
                    resultType, t -> t instanceof Type.TypeVar tv && ownVars.contains(tv))) {
                checker.warn(
                        "Missing type: cannot infer type arguments for "
                                + receiverText
                                + "."
                                + method,
                        at);
                return Type.ERROR;
            }
        }
        if (argument != null) {
            List<? extends AstNode> decls = checker.parameterDecls(function);
            AstNode decl = decls != null && !decls.isEmpty() ? decls.getFirst() : null;
            bindArgument(decl, argumentType, expectedParam, !parameters.getFirst().mut(), argument);
        }
        return resultType;
    }

    Type genericBabbleCall(
            List<Type.TypeVar> solvingList,
            List<Type.Parameter> parameters,
            List<? extends AstNode> declarations,
            Type resultPattern,
            boolean uniqueResult,
            Set<Integer> forwardedEffectParams,
            List<AstExpr.CallArg> arguments,
            AstExpr.Call ctx,
            String description,
            Type expected) {
        return genericBabbleCall(
                solvingList,
                parameters,
                declarations,
                resultPattern,
                uniqueResult,
                forwardedEffectParams,
                null,
                arguments,
                ctx,
                description,
                expected);
    }

    Type genericBabbleCall(
            List<Type.TypeVar> solvingList,
            List<Type.Parameter> parameters,
            List<? extends AstNode> declarations,
            Type resultPattern,
            boolean uniqueResult,
            Set<Integer> forwardedEffectParams,
            TypeDescriptor ctorNode,
            List<AstExpr.CallArg> arguments,
            AstExpr.Call ctx,
            String description,
            Type expected) {
        Type packHandled =
                TupleTypeChecker.tryGenericPackOrTupleSpreadCall(
                        checker,
                        this,
                        solvingList,
                        parameters,
                        declarations,
                        resultPattern,
                        forwardedEffectParams,
                        ctorNode,
                        arguments,
                        ctx,
                        description,
                        expected);
        if (packHandled != null) {
            return packHandled;
        }
        Type.Parameter[] argParams = mapArgumentsToParameters(parameters, arguments);
        Set<Type.TypeVar> solving = Set.copyOf(solvingList);
        ConstraintStore store = checker.algebra.store(solving, true);
        Map<Type.TypeVar, Type> retHints = collectReturnHints(resultPattern, expected, solving);

        List<Type> paramPatterns = new ArrayList<>(arguments.size());
        List<AstExpr> argExprs = new ArrayList<>(arguments.size());
        for (int i = 0; i < arguments.size(); i++) {
            Type pattern = argParams[i] != null ? argParams[i].type() : null;
            if (pattern instanceof Type.Function cbPattern && !forwardedEffectParams.isEmpty()) {
                int pIdx = parameters.indexOf(argParams[i]);
                if (forwardedEffectParams.contains(pIdx)) {
                    pattern =
                            cbPattern.withEffects(
                                    cbPattern.effects().relaxedForForwardedCallback());
                }
            }
            paramPatterns.add(pattern);
            argExprs.add(arguments.get(i).value());
        }
        Type[] argTypes = new Type[arguments.size()];
        boolean[] argFailedRelate = new boolean[arguments.size()];
        boolean progress;
        do {
            progress = false;
            for (int i = 0; i < arguments.size(); i++) {
                if (argTypes[i] != null) {
                    continue;
                }
                Map<Type.TypeVar, Type> env = placeholderEnvWithHints(solving, store, retHints);
                Type paramPattern = paramPatterns.get(i);
                boolean spread = arguments.get(i).spread();
                Type expectedArg =
                        !spread && paramPattern != null
                                ? checker.algebra.substitute(paramPattern, env)
                                : null;
                if (!needsDeferredLambdaTyping(argExprs.get(i), expectedArg)) {
                    Type actual = checker.synthWithHint(argExprs.get(i), expectedArg);
                    argTypes[i] = actual;
                    if (paramPattern != null) {
                        boolean borrowReadOnly =
                                argParams[i] != null
                                        && argParams[i].borrow()
                                        && !argParams[i].mut();
                        if (!relateGenericArg(
                                        actual,
                                        paramPattern,
                                        argParams[i],
                                        spread,
                                        store,
                                        borrowReadOnly)
                                && !TypeChecker.isUnresolved(actual)) {
                            argFailedRelate[i] = true;
                        }
                    }
                    progress = true;
                }
            }
        } while (progress);

        Map<Type.TypeVar, Type> finalHintEnv = placeholderEnvWithHints(solving, store, retHints);
        for (int i = 0; i < arguments.size(); i++) {
            if (argTypes[i] == null) {
                Type paramPattern = paramPatterns.get(i);
                boolean spread = arguments.get(i).spread();
                Type expectedArg =
                        !spread && paramPattern != null
                                ? checker.algebra.substitute(paramPattern, finalHintEnv)
                                : null;
                Type actual = checker.synthWithHint(argExprs.get(i), expectedArg);
                argTypes[i] = actual;
                if (paramPattern != null) {
                    boolean borrowReadOnly = argParams[i] != null && !argParams[i].mut();
                    if (!relateGenericArg(
                                    actual,
                                    paramPattern,
                                    argParams[i],
                                    spread,
                                    store,
                                    borrowReadOnly)
                            && !TypeChecker.isUnresolved(actual)) {
                        argFailedRelate[i] = true;
                    }
                }
            }
        }
        int firstFailedArg = -1;
        for (int i = 0; i < argFailedRelate.length; i++) {
            if (argFailedRelate[i]) {
                firstFailedArg = i;
                break;
            }
        }
        Map<Type.TypeVar, Type> inferred =
                solveAll(solvingList, store, retHints, paramPatterns, argExprs);
        if (inferred == null) {
            if (Arrays.stream(argTypes).noneMatch(TypeChecker::isUnresolved)) {
                if (firstFailedArg >= 0) {
                    Map<Type.TypeVar, Type> partial = new HashMap<>();
                    for (Type.TypeVar tv : solvingList) {
                        Type s = store.solution(tv);
                        if (s != null) {
                            partial.put(tv, s);
                        }
                    }
                    Type expectedPat =
                            checker.algebra.substitute(paramPatterns.get(firstFailedArg), partial);
                    checker.warn(
                            "Type error: expected "
                                    + expectedPat
                                    + ", got "
                                    + argTypes[firstFailedArg],
                            argExprs.get(firstFailedArg));
                } else {
                    checker.warn(
                            "Missing type: cannot infer type arguments for " + description, ctx);
                }
            }
            return Type.ERROR;
        }
        for (Type.TypeVar tv : solvingList) {
            Type arg = inferred.get(tv);
            Type promoted = promoteCallableToSamBound(arg, tv.bound(), inferred);
            if (promoted != arg) {
                inferred.put(tv, promoted);
            }
        }
        if (!checkBabbleBounds(solvingList, inferred, ctx, null)) {
            return Type.ERROR;
        }
        if (!TensorCallSolver.checkDimConstraints(
                checker, callDimConstraints, inferred, store, ctx)) {
            return Type.ERROR;
        }
        String badArrayMsg =
                findGenericBabbleArrayError(
                        solvingList, parameters, resultPattern, ctorNode, inferred);
        if (badArrayMsg != null) {
            if (firstFailedArg >= 0) {
                checker.warn(
                        "Type error: expected "
                                + paramPatterns.get(firstFailedArg)
                                + ", got "
                                + argTypes[firstFailedArg],
                        argExprs.get(firstFailedArg));
            } else {
                checker.warn(badArrayMsg, ctx);
            }
            return Type.ERROR;
        }
        Type substitutedResult = checker.algebra.substitute(resultPattern, inferred);
        List<Type.Parameter> substitutedParams =
                TuplePackAlgebra.substituteFunctionParams(
                        checker.algebra, new Type.Function(parameters, resultPattern), inferred);
        bind(substitutedParams, declarations, arguments, ctx, true, forwardedEffectParams);
        return substitutedResult;
    }

    private boolean relateGenericArg(
            Type actual,
            Type paramPattern,
            Type.Parameter param,
            boolean spread,
            ConstraintStore store,
            boolean borrowReadOnly) {
        if (!spread) {
            return checker.algebra.relate(
                    actual, paramPattern, TypeAlgebra.RelateMode.ASSIGNABLE, store, borrowReadOnly);
        }
        Type sourceElem = extractSequenceElement(actual);
        if (sourceElem == null) {
            return false;
        }
        if (param != null && param.rest()) {
            LoweringTargets.JavaSamTarget elemSam = samTargetForElement(paramPattern);
            boolean needsSamAdapt =
                    elemSam != null && TypeAlgebra.mayContainBabbleCallable(sourceElem);
            TypeAlgebra.RelateMode mode =
                    needsSamAdapt
                            ? TypeAlgebra.RelateMode.ASSIGNABLE
                            : TypeAlgebra.RelateMode.SUBTYPE;
            return checker.algebra.relate(sourceElem, paramPattern, mode, store, borrowReadOnly);
        }
        Type targetElem = sequenceTargetElement(paramPattern);
        if (targetElem != null) {
            Type baseTarget = Type.withoutNull(paramPattern);
            TypeAlgebra.RelateMode mode =
                    baseTarget instanceof Type.Array
                            ? TypeAlgebra.RelateMode.ASSIGNABLE
                            : TypeAlgebra.RelateMode.SUBTYPE;
            return checker.algebra.relate(sourceElem, targetElem, mode, store, borrowReadOnly);
        }
        return checker.algebra.relate(
                actual, paramPattern, TypeAlgebra.RelateMode.ASSIGNABLE, store, borrowReadOnly);
    }

    private String findGenericBabbleArrayError(
            List<Type.TypeVar> solvingList,
            List<Type.Parameter> parameters,
            Type resultPattern,
            TypeDescriptor ctorNode,
            Map<Type.TypeVar, Type> inferred) {
        for (Type.Parameter p : parameters) {
            TypeAlgebra.BadArraySubstitution bad =
                    checker.algebra.findPrimitiveArraySubstitution(p.type(), inferred);
            if (bad != null) {
                return bad.message();
            }
            String nested = findNestedInstanceArrayError(p.type(), inferred);
            if (nested != null) {
                return nested;
            }
        }
        TypeAlgebra.BadArraySubstitution badRes =
                checker.algebra.findPrimitiveArraySubstitution(resultPattern, inferred);
        if (badRes != null) {
            return badRes.message();
        }
        String nestedRes = findNestedInstanceArrayError(resultPattern, inferred);
        if (nestedRes != null) {
            return nestedRes;
        }
        if (ctorNode != null) {
            List<Type> ordered = new ArrayList<>(solvingList.size());
            for (Type.TypeVar tv : solvingList) {
                ordered.add(inferred.get(tv));
            }
            JavaTypeBridge.BadJavaArrayTypeArg badNode =
                    checker.annotator.checkBabbleNodeArrayTypeArgs(ctorNode, ordered);
            if (badNode != null) {
                return badNode.message();
            }
        }
        return null;
    }

    private String findNestedInstanceArrayError(Type pattern, Map<Type.TypeVar, Type> inferred) {
        if (pattern == null || inferred == null || inferred.isEmpty()) {
            return null;
        }
        boolean anyPrimitive =
                inferred.values().stream().anyMatch(v -> v != null && Type.isPrimitiveScalar(v));
        if (!anyPrimitive) {
            return null;
        }
        String[] found = new String[1];
        Type.anyMatch(
                pattern,
                t -> {
                    if (t instanceof Type.Instance inst && !inst.typeArguments().isEmpty()) {
                        List<Type> subArgs = new ArrayList<>(inst.typeArguments().size());
                        for (Type a : inst.typeArguments()) {
                            subArgs.add(checker.algebra.substitute(a, inferred));
                        }
                        JavaTypeBridge.BadJavaArrayTypeArg bad =
                                checker.annotator.checkBabbleNodeArrayTypeArgs(
                                        inst.descriptor(), subArgs);
                        if (bad != null) {
                            found[0] = bad.message();
                            return true;
                        }
                    }
                    return false;
                });
        return found[0];
    }

    // ---------------------------------------------------------------- constraint helpers

    Map<Type.TypeVar, Type> collectReturnHints(
            Type resultPattern, Type actualExpected, Set<Type.TypeVar> solving) {
        if (resultPattern == null
                || actualExpected == null
                || actualExpected == Type.ERROR
                || resultPattern == Type.ERROR) {
            return Map.of();
        }
        Type patBase = resultPattern;
        Type expBase =
                Type.containsNull(resultPattern)
                        ? actualExpected
                        : Type.withoutNull(actualExpected);
        if (Type.containsNull(resultPattern) && Type.containsNull(actualExpected)) {
            patBase = Type.withoutNull(resultPattern);
            expBase = Type.withoutNull(actualExpected);
        }
        if (expBase == Type.NOTHING || patBase == Type.NOTHING || expBase instanceof Type.Union) {
            return Map.of();
        }
        ConstraintStore retStore = checker.algebra.store(solving, false);
        checker.algebra.relate(patBase, expBase, TypeAlgebra.RelateMode.SUBTYPE, retStore);
        Map<Type.TypeVar, Type> hints = new HashMap<>();
        for (Type.TypeVar tv : solving) {
            Type hint = retStore.solution(tv);
            if (hint != null) {
                hints.put(tv, hint);
            }
        }
        return hints;
    }

    /**
     * The solution of every variable of {@code variables} — its bounds, else the return hint,
     * promoted from {@code int} to {@code double} where the hint asks for it and every occurrence
     * can be coerced ({@code BIP010-D4}) — or null when one has none.
     */
    Map<Type.TypeVar, Type> solveAll(
            List<Type.TypeVar> variables,
            ConstraintStore store,
            Map<Type.TypeVar, Type> retHints,
            List<Type> paramPatterns,
            List<AstExpr> argExprs) {
        if (!TensorCallSolver.resolveDeferredDimEqs(store, checker.activeDimConstraints())) {
            return null;
        }
        Map<Type.TypeVar, Type> inferred =
                coalesceAndApplyDoubleWidening(variables, store, retHints, paramPatterns, argExprs);
        return inferred.keySet().containsAll(variables) ? inferred : null;
    }

    private Map<Type.TypeVar, Type> coalesceAndApplyDoubleWidening(
            List<Type.TypeVar> solvingList,
            ConstraintStore store,
            Map<Type.TypeVar, Type> retHints,
            List<Type> paramPatterns,
            List<AstExpr> argExprs) {
        Map<Type.TypeVar, Type> inferred = new HashMap<>();
        for (Type.TypeVar tv : solvingList) {
            Type resolved = store.solution(tv);
            if (resolved == null) {
                resolved = retHints.get(tv);
            }
            if (resolved != null) {
                inferred.put(tv, resolved);
            }
        }
        for (Map.Entry<Type.TypeVar, Type> entry : retHints.entrySet()) {
            Type.TypeVar tv = entry.getKey();
            Type hint = entry.getValue();
            Type current = inferred.get(tv);
            if (current != null
                    && isIntOrDouble(current)
                    && checker.algebra.needsDoubleWidening(current, hint)
                    && canWidenTypeVarToDouble(tv, paramPatterns, argExprs)) {
                inferred.put(
                        tv, Type.containsNull(current) ? Type.nullable(Type.DOUBLE) : Type.DOUBLE);
            }
        }
        return inferred;
    }

    private boolean canWidenTypeVarToDouble(
            Type.TypeVar tv, List<Type> paramPatterns, List<AstExpr> argExprs) {
        for (int i = 0; i < paramPatterns.size(); i++) {
            Type pat = paramPatterns.get(i);
            if (pat == null) {
                continue;
            }
            if (Type.withoutNull(pat).equals(tv)) {
                continue;
            }
            if (pat instanceof Type.Function fn
                    && Type.withoutNull(fn.result()).equals(tv)
                    && fn.parameters().stream().noneMatch(p -> Type.anyMatch(p.type(), tv::equals))
                    && i < argExprs.size()) {
                AstExpr.Fn lit = CallableTyper.unwrapFunctionLiteral(argExprs.get(i));
                if (lit != null && lit.returnType() == null) {
                    continue;
                }
            }
            if (Type.anyMatch(pat, tv::equals)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isIntOrDouble(Type type) {
        Type base = Type.unrefined(Type.withoutNull(type));
        return base == Type.INT || base == Type.DOUBLE;
    }

    private static String[] argumentNames(List<AstExpr.CallArg> arguments) {
        String[] names = new String[arguments.size()];
        for (int i = 0; i < names.length; i++) {
            names[i] = arguments.get(i).label();
        }
        return names;
    }

    static int keywordOnlyStart(List<Type.Parameter> parameters) {
        return ArgumentBinder.keywordOnlyStart(parameters);
    }

    static int restParamIndex(List<Type.Parameter> parameters) {
        return ArgumentBinder.restParamIndex(parameters);
    }

    static ArgumentBinder.BindResult bindArguments(
            List<Type.Parameter> parameters, String[] names) {
        return ArgumentBinder.bind(parameters, names);
    }

    static LoweringTargets.ArgumentBinding computeArgumentBinding(
            List<Type.Parameter> parameters,
            List<AstExpr.CallArg> arguments,
            PrimitiveKind restElementKind,
            LoweringTargets.SpreadAdapt[] argAdapts) {
        ArgumentBinder.BindResult res = bindArguments(parameters, argumentNames(arguments));
        if (res.hasErrors(parameters)) {
            return null;
        }
        PrimitiveKind rk = restElementKind;
        if (rk == null && res.restParam() >= 0) {
            rk = PrimitiveKind.of(parameters.get(res.restParam()).type());
        }
        boolean[] spreads = new boolean[arguments.size()];
        for (int i = 0; i < spreads.length; i++) {
            spreads[i] = arguments.get(i).spread();
        }
        return res.toArgumentBinding(arguments.size(), spreads, rk, argAdapts);
    }

    /** The parameter each argument binds to, or null. */
    static Type.Parameter[] mapArgumentsToParameters(
            List<Type.Parameter> parameters, List<AstExpr.CallArg> arguments) {
        Type.Parameter[] mapping = new Type.Parameter[arguments.size()];
        ArgumentBinder.BindResult res = bindArguments(parameters, argumentNames(arguments));
        int[] matched = res.paramToArg();
        for (int index = 0; index < matched.length; index++) {
            if (matched[index] >= 0) {
                mapping[matched[index]] = parameters.get(index);
            }
        }
        if (res.restParam() >= 0 && res.restArgs() != null) {
            Type.Parameter restParam = parameters.get(res.restParam());
            for (int argIdx : res.restArgs()) {
                mapping[argIdx] = restParam;
            }
        }
        return mapping;
    }

    static Map<Type.TypeVar, Type> placeholderEnvWithHints(
            Set<Type.TypeVar> solving, ConstraintStore store, Map<Type.TypeVar, Type> hints) {
        Map<Type.TypeVar, Type> env = new HashMap<>(solving.size());
        for (Type.TypeVar tv : solving) {
            Type resolved = store.solution(tv);
            if (resolved == null && hints != null) {
                resolved = hints.get(tv);
            }
            env.put(
                    tv,
                    resolved != null ? resolved : new Type.TypeVar(null, tv.name(), tv.index()));
        }
        return env;
    }

    boolean needsDeferredLambdaTyping(AstExpr argExpr, Type expectedArg) {
        AstExpr.Fn literal = CallableTyper.unwrapFunctionLiteral(argExpr);
        if (literal != null) {
            boolean hasUnannotated = false;
            for (AstExpr.Param p : literal.params()) {
                if (p.type() == null && p.defaultValue() == null) {
                    hasUnannotated = true;
                    break;
                }
            }
            if (!hasUnannotated) {
                return false;
            }
            if (expectedArg == null) {
                return true;
            }
            return paramInputHasSyntheticTypeVar(Type.withoutNull(expectedArg));
        }
        AstExpr unwrapped = CallableTyper.unwrapSingleExprBlocks(argExpr);
        if ((unwrapped instanceof AstExpr.Ident || unwrapped instanceof AstExpr.Select)
                && checker.callableTyper.isGenericFunctionSelector(unwrapped)
                && (expectedArg == null
                        || paramInputHasSyntheticTypeVar(Type.withoutNull(expectedArg)))) {
            return true;
        }
        return false;
    }

    private boolean paramInputHasSyntheticTypeVar(Type expectedBase) {
        if (expectedBase instanceof Type.Function fn) {
            for (Type.Parameter p : fn.parameters()) {
                if (p.type() != null && Type.hasSyntheticTypeVar(p.type())) {
                    return true;
                }
            }
            return false;
        }
        if (JavaTypeBridge.resolveJavaSam(expectedBase)
                instanceof JavaTypeBridge.JavaSamResolution.Valid valid) {
            Type.Function sam =
                    JavaTypeBridge.samFunctionType(valid.samType(), checker.effectChecker);
            if (sam != null) {
                return paramInputHasSyntheticTypeVar(sam);
            }
        }
        return expectedBase != null && Type.hasSyntheticTypeVar(expectedBase);
    }

    private void synthAll(List<AstExpr.CallArg> args) {
        for (AstExpr.CallArg arg : args) {
            checker.synth(arg.value());
        }
    }

    /** First-class generic type application {@code expr of typeArguments} (BIP012-D4). */
    Type applyTypes(AstExpr.TypeApply ctx, Type target) {
        if (target instanceof Type.CoreCollection cc && "tensor".equals(cc.kind())) {
            if (!cc.typeArguments().isEmpty()) {
                checker.warn(AstText.compact(ctx.target()) + " is not generic", ctx.typeArgs());
                return Type.ERROR;
            }
            return TensorTypeAnnotations.applyTypesForTensor(checker, ctx);
        }
        if (target instanceof Type.CoreFlagSet cf) {
            if (cf.enumType() != null) {
                checker.warn(AstText.compact(ctx.target()) + " is not generic", ctx.typeArgs());
                return Type.ERROR;
            }
            return FlagSetTypeAnnotations.applyFlagSetTypeArgs(checker, ctx);
        }
        List<Type> explicitTypeArgs =
                checker.annotator.resolveTypeArguments(ctx.typeArgs(), checker.scopeOf(ctx));
        boolean badTypeArg = explicitTypeArgs.contains(Type.ERROR);
        if (badTypeArg || target == Type.ERROR || target == Type.NOTHING) {
            return Type.ERROR;
        }
        if (target instanceof Type.Overloaded) {
            checker.warn(
                    "Cannot apply type arguments to an overload set: "
                            + AstText.compact(ctx.target()),
                    ctx.typeArgs());
            return Type.ERROR;
        }
        if (target instanceof Type.CoreCollection cc) {
            if (!cc.typeArguments().isEmpty()) {
                checker.warn(AstText.compact(ctx.target()) + " is not generic", ctx.typeArgs());
                return Type.ERROR;
            }
            if ("tuple".equals(cc.kind())) {
                return TupleTypeChecker.applyTypesForTuple(checker, ctx);
            }
            int expectedArity =
                    ("map".equals(cc.kind())
                                    || "sortedmap".equals(cc.kind())
                                    || "entry".equals(cc.kind()))
                            ? 2
                            : 1;
            if (explicitTypeArgs.size() != expectedArity) {
                checker.warn(
                        "Wrong number of type arguments: expected "
                                + expectedArity
                                + ", got "
                                + explicitTypeArgs.size(),
                        ctx.typeArgs());
                return Type.ERROR;
            }
            return new Type.CoreCollection(
                    cc.kind(),
                    explicitTypeArgs,
                    checker.annotator.resolveTypeArgumentCapabilities(
                            ctx.typeArgs(), checker.scopeOf(ctx)));
        }
        if (target instanceof Type.Function fn) {
            return TensorCallSolver.applyFunctionTypes(this, checker, ctx, fn, explicitTypeArgs);
        }
        if (target instanceof Type.ClassValue cv && !cv.descriptor().isInterface()) {
            return constructors.applyClassValueTypes(ctx, cv, explicitTypeArgs);
        }
        if (target instanceof Type.JavaClassValue jcv) {
            return javaCalls.applyJavaClassTypes(ctx, jcv, explicitTypeArgs);
        }
        if (target instanceof Type.JavaMethod method) {
            return javaCalls.applyJavaMethodTypes(ctx, method, explicitTypeArgs);
        }
        checker.warn(AstText.compact(ctx.target()) + " is not generic", ctx.typeArgs());
        return Type.ERROR;
    }
}
