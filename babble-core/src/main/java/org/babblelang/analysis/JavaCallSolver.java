package org.babblelang.analysis;

import java.lang.reflect.Executable;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Method;
import java.lang.reflect.TypeVariable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.Type;
import org.babblelang.parser.BabbleParser;

/**
 * Java reflection method, constructor, generic SAM, and varargs/spread call solver extracted from
 * {@link CallSolver} (BIP027-I1).
 */
final class JavaCallSolver {
    record JavaCallMatch<E extends Executable>(List<E> applicable, boolean varArgs) {}

    private final TypeChecker checker;
    private final CallSolver solver;

    JavaCallSolver(TypeChecker checker, CallSolver solver) {
        this.checker = checker;
        this.solver = solver;
    }

    Type javaGenericSamCall(
            Class<?> java,
            BabbleParser.ExpressionContext argExpr,
            BabbleParser.CallContext ctx,
            Type expected) {
        TypeVariable<?>[] typeParams = java.getTypeParameters();
        if (typeParams.length == 0) {
            Type expectedSam = new Type.JavaInstance(java);
            Type actualArg = checker.check(argExpr, expectedSam);
            if (TypeAlgebra.isCallable(actualArg)) {
                checkJavaSamCallable(argExpr, actualArg, (Type.JavaInstance) expectedSam);
                checker.coerce(argExpr, actualArg, expectedSam);
                return expectedSam;
            }
            return javaConstructorCall(
                    java, ctx.callParameters().callParameter(), ctx, expected, true);
        }
        List<Type.TypeVar> solvingList = new ArrayList<>(typeParams.length);
        for (int i = 0; i < typeParams.length; i++) {
            solvingList.add(new Type.TypeVar(null, typeParams[i].getName(), i));
        }
        Set<Type.TypeVar> solving = Set.copyOf(solvingList);
        Type.JavaInstance samPattern = new Type.JavaInstance(java, List.copyOf(solvingList));
        Type.Function samFn = JavaTypeBridge.samFunctionType(samPattern, checker.effectChecker);
        Map<Type.TypeVar, Type> retHints = solver.collectReturnHints(samPattern, expected, solving);
        ConstraintStore store = checker.algebra.store(solving, true);
        Type expectedForArg =
                checker.algebra.substitute(
                        samPattern, CallSolver.placeholderEnvWithHints(solving, store, retHints));
        Type actualArg = checker.check(argExpr, expectedForArg);
        if (TypeChecker.isUnresolved(actualArg)) {
            return Type.ERROR;
        }
        if (!TypeAlgebra.isCallable(actualArg)) {
            return javaConstructorCall(
                    java, ctx.callParameters().callParameter(), ctx, expected, true);
        }
        if (actualArg instanceof Type.Function actualFn && samFn != null) {
            checker.algebra.relate(actualFn, samFn, TypeAlgebra.RelateMode.ASSIGNABLE, store);
        }
        Map<Type.TypeVar, Type> inferred =
                solver.solveAll(
                        solvingList,
                        store,
                        retHints,
                        samFn != null ? List.of(samFn) : List.of(),
                        List.of(argExpr));
        if (inferred == null) {
            checker.warn(
                    "Missing type: cannot infer type arguments for " + java.getCanonicalName(),
                    ctx);
            return Type.ERROR;
        }
        List<Type> solvedArgs = new ArrayList<>(typeParams.length);
        Map<TypeVariable<?>, Type> env = new HashMap<>();
        for (int i = 0; i < typeParams.length; i++) {
            solvedArgs.add(inferred.get(solvingList.get(i)));
            env.put(typeParams[i], inferred.get(solvingList.get(i)));
        }
        for (int i = 0; i < typeParams.length; i++) {
            if (!JavaTypeBridge.satisfiesJavaBounds(
                    solvedArgs.get(i), typeParams[i], env, checker.algebra)) {
                checker.warn(
                        "Type error: type argument "
                                + solvedArgs.get(i)
                                + " does not satisfy bound "
                                + typeParams[i].getName()
                                + " of "
                                + java.getCanonicalName(),
                        argExpr);
                return Type.ERROR;
            }
        }
        JavaTypeBridge.BadJavaArrayTypeArg badArrSam =
                JavaTypeBridge.checkJavaClassArrayTypeArgs(java, solvedArgs, checker.algebra);
        if (badArrSam != null) {
            checker.warn(badArrSam.message(), argExpr);
            return Type.ERROR;
        }
        List<org.babblelang.analysis.model.Capability> solvedCaps =
                inferGenericSamTypeArgCaps(
                        java, solvingList, samFn, actualArg, solvedArgs, expected);
        Type.JavaInstance result =
                solvedCaps != null
                        ? new Type.JavaInstance(java, solvedArgs, solvedCaps)
                        : new Type.JavaInstance(java, solvedArgs);
        checkJavaSamCallable(argExpr, actualArg, result);
        checker.callableTyper.coerceSam(argExpr, actualArg, result);
        return result;
    }

    private List<org.babblelang.analysis.model.Capability> inferGenericSamTypeArgCaps(
            Class<?> java,
            List<Type.TypeVar> solvingList,
            Type.Function samFn,
            Type actualArg,
            List<Type> solvedArgs,
            Type expected) {
        if (expected != null
                && Type.withoutNull(expected) instanceof Type.JavaInstance expJi
                && expJi.type().isAssignableFrom(java)
                && expJi.typeArgCapabilities().size() == solvedArgs.size()) {
            return expJi.typeArgCapabilities();
        }
        if (!(actualArg instanceof Type.Function actualFn) || samFn == null) {
            return null;
        }
        org.babblelang.analysis.model.Capability[] caps =
                new org.babblelang.analysis.model.Capability[solvingList.size()];
        boolean anyNonDefault = false;
        if (Type.withoutNull(samFn.result()) instanceof Type.TypeVar rtv) {
            int idx = solvingList.indexOf(rtv);
            if (idx >= 0 && actualFn.returnCapability() != null) {
                org.babblelang.analysis.model.Capability c =
                        actualFn.returnCapability().isMut()
                                ? org.babblelang.analysis.model.Capability.MUT_SHARED
                                : org.babblelang.analysis.model.Capability.CONST_SHARED;
                caps[idx] = c;
                if (c != org.babblelang.analysis.model.Capability.CONST_SHARED) {
                    anyNonDefault = true;
                }
            }
        }
        int n = Math.min(samFn.parameters().size(), actualFn.parameters().size());
        for (int i = 0; i < n; i++) {
            if (Type.withoutNull(samFn.parameters().get(i).type()) instanceof Type.TypeVar ptv) {
                int idx = solvingList.indexOf(ptv);
                if (idx >= 0 && caps[idx] == null) {
                    org.babblelang.analysis.model.Capability pc =
                            actualFn.parameters().get(i).capability();
                    if (pc != null && pc.isMut()) {
                        caps[idx] = org.babblelang.analysis.model.Capability.MUT_SHARED;
                        anyNonDefault = true;
                    }
                }
            }
        }
        if (!anyNonDefault) {
            return null;
        }
        List<org.babblelang.analysis.model.Capability> out = new ArrayList<>(caps.length);
        for (int i = 0; i < caps.length; i++) {
            out.add(
                    caps[i] != null && !checker.isDeeplyImmutable(solvedArgs.get(i))
                            ? caps[i]
                            : org.babblelang.analysis.model.Capability.CONST_SHARED);
        }
        return out;
    }

    private void checkJavaSamCallable(
            BabbleParser.ExpressionContext argExpr, Type actualArg, Type.JavaInstance samTarget) {
        if (TypeChecker.isUnresolved(actualArg)) {
            return;
        }
        java.lang.reflect.Method sam =
                org.babblelang.runtime.jvm.JavaTypes.functionalMethod(samTarget.type());
        if (sam == null) {
            return;
        }
        Map<TypeVariable<?>, Type> samEnv =
                JavaTypeBridge.javaTypeEnv(samTarget.type(), samTarget.typeArguments());
        int paramCount = sam.getParameterCount();
        List<Type> javaParamTypes = new ArrayList<>(paramCount);
        List<Type> fallbackParamTypes = new ArrayList<>(paramCount);
        for (int i = 0; i < paramCount; i++) {
            Type pt = JavaTypeBridge.javaExecutableParamType(sam, i, samEnv);
            javaParamTypes.add(pt);
            JavaNullability.Nullness nullness = JavaNullability.parameterNullness(sam, i);
            fallbackParamTypes.add(
                    nullness == JavaNullability.Nullness.UNSPECIFIED && Type.containsNull(pt)
                            ? Type.withoutNull(pt)
                            : pt);
        }
        Type.Function javaSamFn = JavaTypeBridge.javaMethodFunctionType(sam, samEnv);
        Type javaRetType = sam.getReturnType() == void.class ? null : javaSamFn.result();
        List<Type.Function> sigs =
                actualArg instanceof Type.Function fn
                        ? List.of(fn)
                        : actualArg instanceof Type.Overloaded ov
                                ? ov.alternatives()
                                : checker.callableSignatures(actualArg);
        if (sigs == null || sigs.isEmpty()) {
            return;
        }
        boolean anyArityMatch = false;
        for (Type.Function implFn : sigs) {
            if (samArityMatches(implFn, paramCount)) {
                anyArityMatch = true;
                if (samSignatureMatches(
                        implFn, sam, javaParamTypes, fallbackParamTypes, javaRetType)) {
                    return;
                }
            }
        }
        // Let coerceSam report the specific arity diagnostic when no alternative fits the arity.
        if (anyArityMatch) {
            checker.reportTypeMismatch(actualArg, samTarget, argExpr);
        }
    }

    private static boolean hasBoundedParameter(Type callable) {
        List<Type.Function> sigs =
                callable instanceof Type.Function fn
                        ? List.of(fn)
                        : callable instanceof Type.Overloaded ov ? ov.alternatives() : List.of();
        for (Type.Function fn : sigs) {
            for (Type.Parameter p : fn.parameters()) {
                if (Type.containsBoundedScalar(p.type())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean samArityMatches(Type.Function implFn, int paramCount) {
        int min = 0;
        int total = 0;
        boolean hasRest = false;
        for (Type.Parameter p : implFn.parameters()) {
            if (p.rest()) {
                hasRest = true;
            } else {
                total++;
                if (!p.optional()) {
                    min++;
                }
            }
        }
        return paramCount >= min && (hasRest || paramCount <= total);
    }

    private boolean samSignatureMatches(
            Type.Function implFn,
            java.lang.reflect.Method sam,
            List<Type> javaParamTypes,
            List<Type> fallbackParamTypes,
            Type javaRetType) {
        int paramCount = sam.getParameterCount();
        int min = 0;
        int total = 0;
        boolean hasRest = false;
        for (Type.Parameter p : implFn.parameters()) {
            if (p.rest()) {
                hasRest = true;
            } else {
                total++;
                if (!p.optional()) {
                    min++;
                }
            }
        }
        if (paramCount < min || (!hasRest && paramCount > total)) {
            return false;
        }
        List<Type.Parameter> params = implFn.parameters();
        for (int i = 0; i < paramCount; i++) {
            Type.Parameter p =
                    i < params.size()
                            ? params.get(i)
                            : (!params.isEmpty() && params.get(params.size() - 1).rest()
                                    ? params.get(params.size() - 1)
                                    : null);
            if (p == null) {
                break;
            }
            if (p.unique()) {
                return false;
            }
            Type expectedParam = p.type();
            if (p.rest() && sam.isVarArgs()) {
                expectedParam = new Type.Array(expectedParam);
            }
            if (TypeChecker.isUnresolved(expectedParam) || Type.hasTypeVar(expectedParam)) {
                continue;
            }
            boolean borrowOk = p.borrow() && !p.mut();
            Type jp = javaParamTypes.get(i);
            Type fp = fallbackParamTypes.get(i);
            boolean ok =
                    checker.algebra.relate(
                                    jp,
                                    expectedParam,
                                    TypeAlgebra.RelateMode.ASSIGNABLE,
                                    null,
                                    borrowOk,
                                    !p.mut())
                            || (!fp.equals(jp)
                                    && checker.algebra.relate(
                                            fp,
                                            expectedParam,
                                            TypeAlgebra.RelateMode.ASSIGNABLE,
                                            null,
                                            borrowOk,
                                            !p.mut()));
            if (!ok) {
                return false;
            }
        }
        if (javaRetType != null
                && !TypeChecker.isUnresolved(implFn.result())
                && !Type.hasTypeVar(implFn.result())
                && !TypeChecker.isUnresolved(javaRetType)) {
            Type res = implFn.result();
            // `any` / `any?` returns are only checked at runtime by `JavaTypes.convertResult`
            // when the erased JVM return type is concrete (not `Object.class`).
            boolean erasedObjectReturn =
                    sam.getReturnType() == Object.class
                            && javaRetType != Type.ANY
                            && !javaRetType.equals(Type.NULLABLE_ANY);
            if (!erasedObjectReturn && (res == Type.ANY || res.equals(Type.NULLABLE_ANY))) {
                return true;
            }
            return checker.algebra.assignable(res, javaRetType);
        }
        return true;
    }

    Type javaConstructorCall(
            Class<?> java,
            List<BabbleParser.CallParameterContext> arguments,
            BabbleParser.CallContext ctx,
            Type expected,
            boolean recordTarget) {
        List<Type> argumentTypes = new ArrayList<>();
        String description = java.getCanonicalName();
        JavaCallMatch<Executable> match =
                javaCall(
                        Arrays.asList(java.getConstructors()),
                        description,
                        Map.of(),
                        arguments,
                        ctx,
                        expected,
                        argumentTypes);
        if (java.getConstructors().length == 0) {
            for (Type argument : argumentTypes) {
                if (argument == Type.NOTHING) {
                    // An argument never yields a value: the call is never made.
                    return Type.NOTHING;
                }
                if (argument == Type.ERROR) {
                    // Already reported where it failed.
                    return Type.ERROR;
                }
            }
            if (org.babblelang.runtime.jvm.JavaTypes.isFunctionalInterface(java)
                    && arguments.size() == 1
                    && !ScopeAnalysis.isSpread(arguments.get(0))
                    && TypeAlgebra.mayContainBabbleCallable(argumentTypes.get(0))) {
                // A value that may be a callable at run time (any): the runtime converts it to
                // the interface, or fails, so its type arguments are unknown here.
                TypeVariable<?>[] params = java.getTypeParameters();
                return params.length == 0
                        ? new Type.JavaInstance(java)
                        : new Type.JavaInstance(
                                java, Collections.nCopies(params.length, Type.NULLABLE_ANY));
            }
            // An interface, or a class without a public constructor: the call always fails, as
            // the runtime reports. javaCall only reports candidates that do not apply.
            checker.warn(
                    "No applicable overload of "
                            + description
                            + " for "
                            + formatJavaArgTypes(arguments, argumentTypes),
                    ctx);
            return Type.ERROR;
        }
        List<Executable> matching = match.applicable();
        boolean varArgs = match.varArgs();
        TypeVariable<?>[] classParams = java.getTypeParameters();
        Executable winner =
                matching.isEmpty()
                        ? null
                        : matching.size() == 1
                                ? matching.get(0)
                                : JavaApplicability.mostSpecific(matching, varArgs);
        if (classParams.length == 0) {
            if (winner != null) {
                checkJavaArgumentWidening(winner, Map.of(), arguments, argumentTypes, varArgs, ctx);
                if (recordTarget) {
                    solver.recordConstructor(winner, varArgs, ctx);
                }
            }
            return new Type.JavaInstance(java);
        }
        if (winner == null) {
            return Type.ERROR;
        }
        List<TypeVariable<?>> variables = new ArrayList<>(Arrays.asList(classParams));
        variables.addAll(Arrays.asList(winner.getTypeParameters()));
        Map<TypeVariable<?>, Type> solved =
                solveJava(
                        winner,
                        variables,
                        Map.of(),
                        synthetic ->
                                new Type.JavaInstance(
                                        java,
                                        Arrays.stream(classParams)
                                                .map(tp -> (Type) synthetic.get(tp))
                                                .toList()),
                        arguments,
                        argumentTypes,
                        description,
                        ctx,
                        expected,
                        varArgs);
        if (solved == null) {
            return Type.ERROR;
        }
        if (recordTarget) {
            solver.recordConstructor(winner, varArgs, ctx);
        }
        List<Type> solvedArgs = Arrays.stream(classParams).map(solved::get).toList();
        if (expected != null
                && Type.withoutNull(expected) instanceof Type.JavaInstance expJi
                && expJi.type().isAssignableFrom(java)
                && expJi.typeArgCapabilities().size() == solvedArgs.size()) {
            List<org.babblelang.analysis.model.Capability> caps =
                    new ArrayList<>(solvedArgs.size());
            for (org.babblelang.analysis.model.Capability c : expJi.typeArgCapabilities()) {
                caps.add(
                        c.isBorrowed() ? org.babblelang.analysis.model.Capability.CONST_SHARED : c);
            }
            return new Type.JavaInstance(java, solvedArgs, caps);
        }
        return new Type.JavaInstance(java, solvedArgs);
    }

    Type javaMethodCall(
            List<Method> candidates,
            String description,
            Map<TypeVariable<?>, Type> receiverEnv,
            List<BabbleParser.CallParameterContext> arguments,
            BabbleParser.CallContext ctx,
            Type expected,
            boolean recordTarget) {
        return javaMethodCall(
                candidates,
                description,
                receiverEnv,
                Map.of(),
                arguments,
                ctx,
                expected,
                recordTarget);
    }

    Type javaMethodCall(
            List<Method> candidates,
            String description,
            Map<TypeVariable<?>, Type> receiverEnv,
            Map<TypeVariable<?>, org.babblelang.analysis.model.Capability> receiverCapEnv,
            List<BabbleParser.CallParameterContext> arguments,
            BabbleParser.CallContext ctx,
            Type expected,
            boolean recordTarget) {
        List<Type> argumentTypes = new ArrayList<>();
        JavaCallMatch<Method> match =
                javaCall(
                        candidates,
                        description,
                        receiverEnv,
                        arguments,
                        ctx,
                        expected,
                        argumentTypes);
        List<Method> applicable = match.applicable();
        boolean varArgs = match.varArgs();
        if (applicable.isEmpty()) {
            return Type.ERROR;
        }
        Method best = applicable.size() == 1 ? applicable.get(0) : null;
        if (best == null && argumentTypes.stream().noneMatch(TypeChecker::isUnresolved)) {
            best = JavaApplicability.mostSpecific(applicable, varArgs);
        }
        if (best == null) {
            Set<Class<?>> results =
                    applicable.stream().map(Method::getReturnType).collect(Collectors.toSet());
            if (results.size() == 1
                    && applicable.stream().allMatch(m -> m.getTypeParameters().length == 0)) {
                Type r =
                        JavaTypeBridge.javaMethodResult(
                                applicable.get(0), receiverEnv, checker.algebra);
                return JavaCapabilityEnv.applyCaps(
                        r, applicable.get(0).getGenericReturnType(), receiverCapEnv);
            }
            return Type.ERROR;
        }
        Map<TypeVariable<?>, Type> env = receiverEnv;
        if (best.getTypeParameters().length == 0) {
            checkJavaArgumentWidening(best, receiverEnv, arguments, argumentTypes, varArgs, ctx);
        } else {
            Method generic = best;
            env =
                    solveJava(
                            best,
                            Arrays.asList(best.getTypeParameters()),
                            receiverEnv,
                            synthetic -> {
                                Map<TypeVariable<?>, Type> patternEnv = new HashMap<>(receiverEnv);
                                patternEnv.putAll(synthetic);
                                return JavaTypeBridge.fromJavaType(
                                        generic.getGenericReturnType(),
                                        generic.getAnnotatedReturnType(),
                                        patternEnv,
                                        false,
                                        false,
                                        JavaNullability.returnNullness(generic),
                                        JavaNullability.isNullMarked(generic));
                            },
                            arguments,
                            argumentTypes,
                            description,
                            ctx,
                            expected,
                            varArgs);
            if (env == null) {
                return Type.ERROR;
            }
        }
        if (!receiverCapEnv.isEmpty()) {
            java.lang.reflect.Type[] genParams = best.getGenericParameterTypes();
            int checkLimit = Math.min(arguments.size(), genParams.length);
            for (int i = 0; i < checkLimit; i++) {
                Type rawPt = JavaTypeBridge.javaExecutableParamType(best, i, env);
                Type cappedPt = JavaCapabilityEnv.applyCaps(rawPt, genParams[i], receiverCapEnv);
                if ((cappedPt != rawPt
                                || JavaCapabilityEnv.mentionsAny(
                                        genParams[i], receiverCapEnv.keySet()))
                        && i < argumentTypes.size()) {
                    Type actual = argumentTypes.get(i);
                    if (!TypeChecker.isUnresolved(actual)
                            && !checker.algebra.assignable(actual, cappedPt)) {
                        checker.reportTypeMismatch(actual, cappedPt, arguments.get(i).expression());
                    }
                }
            }
            if (java.util.Collection.class.isAssignableFrom(best.getDeclaringClass())
                    && "toArray".equals(best.getName())
                    && arguments.size() == 1
                    && !argumentTypes.isEmpty()) {
                Type actual = Type.withoutNull(argumentTypes.get(0));
                if (actual instanceof Type.Array arr) {
                    TypeVariable<?>[] colParams = java.util.Collection.class.getTypeParameters();
                    org.babblelang.analysis.model.Capability recvElemCap =
                            colParams.length > 0 ? receiverCapEnv.get(colParams[0]) : null;
                    if (recvElemCap != null
                            && recvElemCap != arr.elementCapability()
                            && !checker.isDeeplyImmutable(arr.element())) {
                        Type expectedArr = new Type.Array(arr.element(), recvElemCap);
                        checker.reportTypeMismatch(
                                actual, expectedArr, arguments.get(0).expression());
                    }
                }
            }
        }
        Map<TypeVariable<?>, org.babblelang.analysis.model.Capability> resultCapEnv =
                receiverCapEnv;
        if (best.getTypeParameters().length > 0) {
            List<Integer> conflicts = new ArrayList<>();
            Map<TypeVariable<?>, org.babblelang.analysis.model.Capability> methodCapEnv =
                    JavaCapabilityEnv.inferMethodCaps(best, argumentTypes, varArgs, conflicts);
            for (int conflictIdx : conflicts) {
                if (conflictIdx < arguments.size() && conflictIdx < argumentTypes.size()) {
                    Type expectedPt =
                            JavaCapabilityEnv.applyCaps(
                                    JavaTypeBridge.javaExecutableParamType(best, conflictIdx, env),
                                    best.getGenericParameterTypes()[
                                            Math.min(
                                                    conflictIdx,
                                                    best.getGenericParameterTypes().length - 1)],
                                    methodCapEnv);
                    checker.reportTypeMismatch(
                            argumentTypes.get(conflictIdx),
                            expectedPt,
                            arguments.get(conflictIdx).expression());
                }
            }
            if (!methodCapEnv.isEmpty()) {
                resultCapEnv = new HashMap<>(receiverCapEnv);
                resultCapEnv.putAll(methodCapEnv);
            }
        }
        Type result =
                JavaCapabilityEnv.applyCaps(
                        JavaTypeBridge.javaMethodResult(best, env, checker.algebra),
                        best.getGenericReturnType(),
                        resultCapEnv);
        if (java.util.Map.class.isAssignableFrom(best.getDeclaringClass())
                && "entrySet".equals(best.getName())
                && result instanceof Type.JavaInstance ji
                && ji.typeArguments().size() == 1) {
            result =
                    ji.withCapabilities(
                            List.of(org.babblelang.analysis.model.Capability.MUT_SHARED));
        }
        if (!best.getReturnType().isPrimitive() && !Type.containsNull(result)) {
            String desc = LoweringAnalyzer.descriptor(result);
            if (desc != null) {
                checker.walk.callChecks.put(ctx, desc);
            }
        }
        if (recordTarget) {
            solver.recordMethod(best, varArgs, ctx);
        }
        CollectionLookupChecker.checkJavaMethodCall(checker, best, arguments, argumentTypes, ctx);
        return result;
    }

    /**
     * Solves the type {@code variables} of the winning Java {@code executable} (its class's and its
     * own) from the argument types and the expected result ({@code resultPattern} over their
     * synthetic variables), checks their bounds, and records the {@code int -> double} argument
     * widenings; the solved environment (with {@code knownEnv}), or null after reporting why not.
     */
    private Map<TypeVariable<?>, Type> solveJava(
            Executable executable,
            List<TypeVariable<?>> variables,
            Map<TypeVariable<?>, Type> knownEnv,
            java.util.function.Function<Map<TypeVariable<?>, Type.TypeVar>, Type> resultPattern,
            List<BabbleParser.CallParameterContext> arguments,
            List<Type> argumentTypes,
            String description,
            BabbleParser.CallContext ctx,
            Type expected,
            boolean varArgs) {
        Map<TypeVariable<?>, Type.TypeVar> synthetic = new HashMap<>();
        for (TypeVariable<?> tp : variables) {
            synthetic.putIfAbsent(tp, new Type.TypeVar(null, tp.getName(), synthetic.size()));
        }
        List<Type.TypeVar> solvingList = List.copyOf(synthetic.values());
        Set<Type.TypeVar> solving = Set.copyOf(solvingList);
        Map<TypeVariable<?>, Type> patternEnv = new HashMap<>(knownEnv);
        patternEnv.putAll(synthetic);
        ConstraintStore store = checker.algebra.store(solving, true);
        int fixed = executable.getParameterCount() - 1;
        List<Type> paramPatterns = new ArrayList<>(arguments.size());
        List<BabbleParser.ExpressionContext> argExprs = new ArrayList<>(arguments.size());
        boolean spreadIntoVarArgs =
                executable.isVarArgs()
                        && !varArgs
                        && arguments.size() == executable.getParameterCount()
                        && !arguments.isEmpty()
                        && ScopeAnalysis.isSpread(arguments.get(arguments.size() - 1));
        boolean anyRelateFailed = false;
        for (int i = 0; i < arguments.size(); i++) {
            Type paramPat =
                    varArgs
                            ? JavaTypeBridge.javaVarArgParamType(executable, i, patternEnv)
                            : JavaTypeBridge.javaExecutableParamType(executable, i, patternEnv);
            paramPatterns.add(paramPat);
            argExprs.add(arguments.get(i).expression());
            int pIdx = varArgs ? Math.min(i, fixed) : i;
            boolean ok;
            if (ScopeAnalysis.isSpread(arguments.get(i))) {
                Type sourceElem = solver.extractSequenceElement(argumentTypes.get(i));
                Type patElem = solver.sequenceTargetElement(paramPat);
                if (sourceElem != null && patElem != null) {
                    boolean isArr = executable.getParameterTypes()[pIdx].isArray();
                    ok =
                            checker.algebra.relate(
                                    sourceElem,
                                    patElem,
                                    isArr
                                            ? TypeAlgebra.RelateMode.ASSIGNABLE
                                            : TypeAlgebra.RelateMode.SUBTYPE,
                                    store,
                                    false,
                                    false);
                } else {
                    ok =
                            checker.algebra.relate(
                                    argumentTypes.get(i),
                                    paramPat,
                                    TypeAlgebra.RelateMode.ASSIGNABLE,
                                    store,
                                    isJavaParamBorrow(executable, pIdx),
                                    !isJavaParamMut(executable, pIdx));
                }
            } else {
                ok =
                        checker.algebra.relate(
                                argumentTypes.get(i),
                                paramPat,
                                TypeAlgebra.RelateMode.ASSIGNABLE,
                                store,
                                isJavaParamBorrow(executable, pIdx),
                                !isJavaParamMut(executable, pIdx));
            }
            if (!ok) {
                anyRelateFailed = true;
            }
        }
        Map<Type.TypeVar, Type> retHints =
                solver.collectReturnHints(resultPattern.apply(synthetic), expected, solving);
        Map<Type.TypeVar, Type> inferred =
                solver.solveAll(solvingList, store, retHints, paramPatterns, argExprs);
        if (inferred == null) {
            if (argumentTypes.stream().noneMatch(TypeChecker::isUnresolved)) {
                checker.warn("Missing type: cannot infer type arguments for " + description, ctx);
            }
            return null;
        }
        Map<TypeVariable<?>, Type> solved = new HashMap<>(knownEnv);
        synthetic.forEach((tp, tv) -> solved.put(tp, inferred.get(tv)));
        for (TypeVariable<?> tp : variables) {
            Type resolved = solved.get(tp);
            if (resolved != null && TypeAlgebra.mayContainBabbleCallable(resolved)) {
                Type bound = JavaTypeBridge.translateTypeVarBounds(tp, solved);
                Type targetBound = Type.containsNull(resolved) ? bound : Type.withoutNull(bound);
                JavaTypeBridge.JavaSamResolution samRes =
                        JavaTypeBridge.resolveJavaSam(targetBound);
                if (samRes instanceof JavaTypeBridge.JavaSamResolution.Valid) {
                    if (checker.algebra.assignable(resolved, targetBound)) {
                        solved.put(tp, targetBound);
                        resolved = targetBound;
                    } else if (TypeAlgebra.isCallable(resolved)) {
                        checker.reportTypeMismatch(resolved, targetBound, ctx);
                        return null;
                    }
                } else if (samRes instanceof JavaTypeBridge.JavaSamResolution.NotFunctional
                        && TypeAlgebra.isCallable(resolved)) {
                    checker.reportTypeMismatch(resolved, targetBound, ctx);
                    return null;
                }
            }
            if (!JavaTypeBridge.satisfiesJavaBounds(resolved, tp, solved, checker.algebra)) {
                checker.warn(
                        "Type error: type argument "
                                + resolved
                                + " does not satisfy bound "
                                + tp.getName()
                                + " of "
                                + description,
                        ctx);
                return null;
            }
        }
        JavaTypeBridge.BadJavaArrayTypeArg badArrJava =
                JavaTypeBridge.checkJavaExecutableArrayTypeArgs(
                        executable,
                        variables,
                        solved,
                        checker.algebra,
                        varArgs || spreadIntoVarArgs);
        if (badArrJava != null) {
            checker.warn(badArrJava.message(), ctx);
            return null;
        }
        // Re-check non-spread arguments when constraint solving hit a conflict (e.g.
        // `Collections.replaceAll(strList, "a", 42)`) so invariant generic containers cannot be
        // silently polluted (BIP032 T1).
        if (anyRelateFailed) {
            Set<TypeVariable<?>> solvedVarSet = Set.copyOf(variables);
            for (int i = 0; i < arguments.size() && i < argumentTypes.size(); i++) {
                BabbleParser.CallParameterContext argCtx = arguments.get(i);
                if (ScopeAnalysis.isSpread(argCtx)) {
                    continue;
                }
                int pIdx = varArgs ? Math.min(i, fixed) : i;
                java.lang.reflect.Type rawGenParam = executable.getGenericParameterTypes()[pIdx];
                if (!javaTypeMentionsAny(rawGenParam, solvedVarSet)) {
                    continue;
                }
                Type argType = argumentTypes.get(i);
                if (TypeChecker.isUnresolved(argType)) {
                    continue;
                }
                Type solvedParam =
                        varArgs
                                ? JavaTypeBridge.javaVarArgParamType(executable, i, solved)
                                : JavaTypeBridge.javaExecutableParamType(executable, i, solved);
                if (TypeChecker.isUnresolved(solvedParam)) {
                    continue;
                }
                if (TypeAlgebra.isCallable(argType)) {
                    Type unwrappedParam = Type.withoutNull(solvedParam);
                    if (unwrappedParam instanceof Type.JavaInstance ji
                            && org.babblelang.runtime.jvm.JavaTypes.isFunctionalInterface(
                                    ji.type())) {
                        checkJavaSamCallable(argCtx.expression(), argType, ji);
                        continue;
                    }
                }
                if (!checker.algebra.relate(
                        argType,
                        solvedParam,
                        TypeAlgebra.RelateMode.ASSIGNABLE,
                        null,
                        isJavaParamBorrow(executable, pIdx),
                        !isJavaParamMut(executable, pIdx))) {
                    checker.subsumes(argCtx.expression(), argType, solvedParam);
                    return null;
                }
            }
        }
        checkJavaArgumentWidening(executable, solved, arguments, argumentTypes, varArgs, ctx);
        return solved;
    }

    private static boolean javaTypeMentionsAny(
            java.lang.reflect.Type gt, Set<TypeVariable<?>> vars) {
        if (gt instanceof TypeVariable<?> tv) {
            return vars.contains(tv);
        }
        if (gt instanceof java.lang.reflect.ParameterizedType pt) {
            for (java.lang.reflect.Type arg : pt.getActualTypeArguments()) {
                if (javaTypeMentionsAny(arg, vars)) {
                    return true;
                }
            }
        } else if (gt instanceof java.lang.reflect.GenericArrayType gat) {
            return javaTypeMentionsAny(gat.getGenericComponentType(), vars);
        } else if (gt instanceof java.lang.reflect.WildcardType wt) {
            for (java.lang.reflect.Type b : wt.getUpperBounds()) {
                if (javaTypeMentionsAny(b, vars)) {
                    return true;
                }
            }
            for (java.lang.reflect.Type b : wt.getLowerBounds()) {
                if (javaTypeMentionsAny(b, vars)) {
                    return true;
                }
            }
        }
        return false;
    }

    <E extends Executable> JavaCallMatch<E> javaCall(
            List<E> candidates,
            String description,
            Map<TypeVariable<?>, Type> receiverEnv,
            List<BabbleParser.CallParameterContext> arguments,
            ParserRuleContext ctx,
            Type expected,
            List<Type> outArgumentTypes) {
        boolean anySpread = false;
        for (BabbleParser.CallParameterContext arg : arguments) {
            if (ScopeAnalysis.isSpread(arg)) {
                anySpread = true;
                break;
            }
        }
        List<E> fixedCandidates = new ArrayList<>();
        List<E> varArgCandidates = new ArrayList<>();
        for (E candidate : candidates) {
            if (candidate.getParameterCount() == arguments.size()) {
                fixedCandidates.add(candidate);
            }
            if (!anySpread
                    && candidate.isVarArgs()
                    && candidate.getParameterCount() > 0
                    && arguments.size() >= candidate.getParameterCount() - 1) {
                varArgCandidates.add(candidate);
            }
        }
        boolean varArgs = !anySpread && fixedCandidates.isEmpty() && !varArgCandidates.isEmpty();
        List<E> matching = new ArrayList<>(varArgs ? varArgCandidates : fixedCandidates);
        Type[] argTypes = new Type[arguments.size()];
        boolean[] deferred = new boolean[arguments.size()];
        for (int i = 0; i < arguments.size(); i++) {
            BabbleParser.CallParameterContext argCtx = arguments.get(i);
            BabbleParser.ExpressionContext argument = argCtx.expression();
            boolean spread = ScopeAnalysis.isSpread(argCtx);
            if (spread) {
                Type actual = checker.check(argument, null);
                argTypes[i] = actual;
                final int index = i;
                matching.removeIf(candidate ->
                        !applicableJavaSpread(
                                candidate,
                                index,
                                actual,
                                receiverEnv,
                                isJavaParamBorrow(candidate, index),
                                isJavaParamMut(candidate, index)));
                continue;
            }
            boolean isLambda = CallableTyper.unwrapFunctionLiteral(argument) != null;
            Type argExpected =
                    JavaApplicability.expectedGenericJavaArgumentType(
                            matching, i, isLambda, receiverEnv, varArgs);
            if (solver.needsDeferredLambdaTyping(argument, argExpected)) {
                deferred[i] = true;
                continue;
            }
            Type actual = checker.check(argument, argExpected);
            argTypes[i] = actual;
            final int index = i;
            final boolean va = varArgs;
            matching.removeIf(candidate -> {
                int pIdx = va ? Math.min(index, candidate.getParameterCount() - 1) : index;
                return !JavaApplicability.applicableGeneric(
                        candidate,
                        index,
                        actual,
                        receiverEnv,
                        checker.algebra,
                        isJavaParamBorrow(candidate, pIdx),
                        isJavaParamMut(candidate, pIdx),
                        va);
            });
        }
        for (int i = 0; i < arguments.size(); i++) {
            if (!deferred[i]) {
                continue;
            }
            BabbleParser.ExpressionContext argument = arguments.get(i).expression();
            Map<TypeVariable<?>, Type> refinedEnv =
                    refineJavaEnvFromArgs(
                            matching,
                            receiverEnv,
                            arguments,
                            argTypes,
                            deferred,
                            expected,
                            varArgs);
            boolean isLambda = CallableTyper.unwrapFunctionLiteral(argument) != null;
            Type argExpected =
                    JavaApplicability.expectedGenericJavaArgumentType(
                            matching, i, isLambda, refinedEnv, varArgs);
            Type actual = checker.check(argument, argExpected);
            argTypes[i] = actual;
            final int index = i;
            final boolean va = varArgs;
            matching.removeIf(candidate -> {
                int pIdx = va ? Math.min(index, candidate.getParameterCount() - 1) : index;
                return !JavaApplicability.applicableGeneric(
                        candidate,
                        index,
                        actual,
                        refinedEnv,
                        checker.algebra,
                        isJavaParamBorrow(candidate, pIdx),
                        isJavaParamMut(candidate, pIdx),
                        va);
            });
        }
        // Phase 3 fallback (BIP021-D8): if fixed-arity phase 1-2 found nothing, try variable-arity
        // candidates.
        if (!anySpread && !varArgs && matching.isEmpty() && !varArgCandidates.isEmpty()) {
            List<E> vaMatching = new ArrayList<>(varArgCandidates);
            for (int i = 0; i < argTypes.length; i++) {
                final int index = i;
                final Type actual = argTypes[i];
                vaMatching.removeIf(candidate -> {
                    int pIdx = Math.min(index, candidate.getParameterCount() - 1);
                    return !JavaApplicability.applicableGeneric(
                            candidate,
                            index,
                            actual,
                            receiverEnv,
                            checker.algebra,
                            isJavaParamBorrow(candidate, pIdx),
                            isJavaParamMut(candidate, pIdx),
                            true);
                });
            }
            if (!vaMatching.isEmpty()) {
                matching = vaMatching;
                varArgs = true;
            }
        }
        outArgumentTypes.clear();
        for (Type t : argTypes) {
            outArgumentTypes.add(t);
        }
        if (matching.isEmpty() && !candidates.isEmpty()) {
            String nonSeqParam =
                    anySpread
                            ? findNonSequenceJavaSpreadParam(fixedCandidates, arguments, argTypes)
                            : null;
            if (nonSeqParam != null) {
                checker.warn("Spread into a parameter that takes no sequence: " + nonSeqParam, ctx);
            } else {
                checker.warn(
                        "No applicable overload of "
                                + description
                                + " for "
                                + formatJavaArgTypes(arguments, outArgumentTypes),
                        ctx);
            }
        } else if (matching.size() > 1
                && outArgumentTypes.stream().noneMatch(TypeChecker::isUnresolved)
                && JavaApplicability.mostSpecific(matching, varArgs) == null) {
            checker.warn(
                    "Ambiguous call to "
                            + description
                            + " for "
                            + formatJavaArgTypes(arguments, outArgumentTypes),
                    ctx);
        }
        return new JavaCallMatch<>(matching, varArgs);
    }

    private static String formatJavaArgTypes(
            List<BabbleParser.CallParameterContext> arguments, List<Type> argTypes) {
        StringBuilder sb = new StringBuilder("(");
        for (int i = 0; i < argTypes.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            if (i < arguments.size() && ScopeAnalysis.isSpread(arguments.get(i))) {
                sb.append("...");
            }
            sb.append(argTypes.get(i));
        }
        sb.append(')');
        return sb.toString();
    }

    private <E extends Executable> String findNonSequenceJavaSpreadParam(
            List<E> fixedCandidates,
            List<BabbleParser.CallParameterContext> arguments,
            Type[] argTypes) {
        if (fixedCandidates.isEmpty()) {
            return null;
        }
        for (int i = 0; i < arguments.size(); i++) {
            if (!ScopeAnalysis.isSpread(arguments.get(i))
                    || solver.extractSequenceElement(argTypes[i]) == null) {
                continue;
            }
            boolean anySeq = false;
            for (E c : fixedCandidates) {
                Class<?> raw = c.getParameterTypes()[i];
                if (raw.isArray() || Iterable.class.isAssignableFrom(raw)) {
                    anySeq = true;
                    break;
                }
            }
            if (!anySeq) {
                return fixedCandidates.get(0).getParameters()[i].getName();
            }
        }
        return null;
    }

    private boolean applicableJavaSpread(
            Executable candidate,
            int index,
            Type actual,
            Map<TypeVariable<?>, Type> receiverEnv,
            boolean borrow,
            boolean mut) {
        if (TypeChecker.isUnresolved(actual)) {
            return true;
        }
        Type sourceElem = solver.extractSequenceElement(actual);
        if (sourceElem == null) {
            return false;
        }
        Class<?> rawParam = candidate.getParameterTypes()[index];
        if (!rawParam.isArray() && !Iterable.class.isAssignableFrom(rawParam)) {
            return false;
        }
        Map<TypeVariable<?>, Type.TypeVar> tvToSyn =
                JavaApplicability.candidateSolvingVars(candidate);
        Map<TypeVariable<?>, Type> patternEnv = new HashMap<>(receiverEnv);
        patternEnv.putAll(tvToSyn);
        Type paramPat = JavaTypeBridge.javaExecutableParamType(candidate, index, patternEnv);
        if (!Type.anyMatch(paramPat, t -> t instanceof Type.TypeVar tv && tv.owner() == null)) {
            java.lang.reflect.Type genericParam = candidate.getGenericParameterTypes()[index];
            return classifyJavaSpread(actual, paramPat, rawParam, genericParam, borrow, mut)
                    != null;
        }
        Set<Type.TypeVar> solving = Set.copyOf(tvToSyn.values());
        ConstraintStore store = checker.algebra.store(solving, true);
        Type patElem = solver.sequenceTargetElement(paramPat);
        if (patElem != null) {
            return checker.algebra.relate(
                    sourceElem,
                    patElem,
                    rawParam.isArray()
                            ? TypeAlgebra.RelateMode.ASSIGNABLE
                            : TypeAlgebra.RelateMode.SUBTYPE,
                    store,
                    false,
                    false);
        }
        return checker.algebra.relate(
                actual, paramPat, TypeAlgebra.RelateMode.ASSIGNABLE, store, borrow, !mut);
    }

    private LoweringTargets.SpreadAdapt classifyJavaSpread(
            Type sourceType,
            Type paramType,
            Class<?> rawParam,
            java.lang.reflect.Type genericParam,
            boolean borrow,
            boolean mut) {
        if (TypeChecker.isUnresolved(sourceType) || TypeChecker.isUnresolved(paramType)) {
            return null;
        }
        if (rawParam.isArray()) {
            Type sourceElem = solver.extractSequenceElement(sourceType);
            if (sourceElem == null) {
                return null;
            }
            Type baseParam = Type.withoutNull(paramType);
            Type targetElem =
                    baseParam instanceof Type.Array arr
                            ? arr.element()
                            : JavaTypeBridge.fromJava(rawParam.getComponentType());
            if (!checker.algebra.relate(
                    sourceElem,
                    targetElem,
                    TypeAlgebra.RelateMode.ASSIGNABLE,
                    null,
                    false,
                    false)) {
                return null;
            }
            // Spreading an array into a mut or non-borrowed Java array parameter (e.g.
            // `Arrays.fill`, `Arrays.asList`) requires invariant element types and matching
            // nullability so the callee cannot pollute the caller's backing array (BIP032 T2).
            if ((mut || !borrow)
                    && sourceType instanceof Type.Array
                    && (Type.containsNull(sourceElem) != Type.containsNull(targetElem)
                            || !checker.algebra.relate(
                                    targetElem,
                                    sourceElem,
                                    TypeAlgebra.RelateMode.ASSIGNABLE,
                                    null,
                                    false,
                                    false))) {
                return null;
            }
            LoweringTargets.JavaSamTarget elemSam = CallSolver.samTargetForElement(targetElem);
            if (elemSam == null && genericParam != null) {
                java.lang.reflect.Type compGen = null;
                if (genericParam instanceof GenericArrayType gat) {
                    compGen = gat.getGenericComponentType();
                } else if (genericParam instanceof Class<?> c && c.isArray()) {
                    compGen = c.getComponentType();
                }
                if (compGen instanceof TypeVariable<?> tv) {
                    elemSam =
                            CallSolver.samTargetForElement(
                                    JavaTypeBridge.translateTypeVarBounds(tv, Map.of()));
                } else if (compGen != null) {
                    elemSam =
                            CallSolver.samTargetForElement(
                                    JavaTypeBridge.fromJavaType(compGen, Map.of(), false, true));
                }
            }
            boolean needsSamAdapt =
                    elemSam != null && TypeAlgebra.mayContainBabbleCallable(sourceElem);
            String compNominalDesc =
                    !needsSamAdapt && baseParam instanceof Type.Array dstArr
                            ? org.babblelang.analysis.model.NominalRefTypes
                                    .encodeArrayComponentDescriptor(dstArr.element())
                            : null;
            Class<?> comp = rawParam.getComponentType();
            if (!needsSamAdapt && baseParam instanceof Type.Array dstArr) {
                Class<?> dstCls = JavaTypeBridge.checkedArrayClass(dstArr);
                if (dstCls != null && rawParam.isAssignableFrom(dstCls)) {
                    comp = dstCls.getComponentType();
                }
            }
            if (!needsSamAdapt && sourceType instanceof Type.Array srcArr) {
                Class<?> srcCls = JavaTypeBridge.checkedArrayClass(srcArr);
                boolean compatibleRaw = srcCls != null && rawParam.isAssignableFrom(srcCls);
                boolean compatibleSolved = true;
                if (baseParam instanceof Type.Array dstArr) {
                    Class<?> dstCls = JavaTypeBridge.checkedArrayClass(dstArr);
                    compatibleSolved =
                            dstCls != null
                                    && srcCls != null
                                    && dstCls.isAssignableFrom(srcCls)
                                    && (compNominalDesc == null
                                            || compNominalDesc.equals(
                                                    org.babblelang.analysis.model.NominalRefTypes
                                                            .OBJECT_DESC)
                                            || compNominalDesc.equals(
                                                    org.babblelang.analysis.model.NominalRefTypes
                                                            .encodeArrayComponentDescriptor(
                                                                    srcArr.element())));
                }
                if (compatibleRaw && compatibleSolved) {
                    return LoweringTargets.SpreadAdapt.AS_IS;
                }
            }
            return LoweringTargets.SpreadAdapt.toArray(
                    comp, needsSamAdapt ? elemSam : null, compNominalDesc);
        }
        return solver.classifySpread(sourceType, paramType, borrow, mut, borrow && !mut);
    }

    private <E extends Executable> Map<TypeVariable<?>, Type> refineJavaEnvFromArgs(
            List<E> matching,
            Map<TypeVariable<?>, Type> receiverEnv,
            List<BabbleParser.CallParameterContext> arguments,
            Type[] argTypes,
            boolean[] deferred,
            Type expected,
            boolean varArgs) {
        if (matching.size() != 1) {
            return receiverEnv;
        }
        E cand = matching.get(0);
        Map<TypeVariable<?>, Type.TypeVar> tvToSyn = JavaApplicability.candidateSolvingVars(cand);
        if (tvToSyn.isEmpty()) {
            return receiverEnv;
        }
        Set<Type.TypeVar> solving = Set.copyOf(tvToSyn.values());
        Map<TypeVariable<?>, Type> patternEnv = new HashMap<>(receiverEnv);
        patternEnv.putAll(tvToSyn);
        ConstraintStore store = checker.algebra.store(solving, true);
        int fixed = cand.getParameterCount() - 1;
        for (int i = 0; i < argTypes.length; i++) {
            if (!deferred[i] && argTypes[i] != null) {
                Type paramPat =
                        varArgs
                                ? JavaTypeBridge.javaVarArgParamType(cand, i, patternEnv)
                                : JavaTypeBridge.javaExecutableParamType(cand, i, patternEnv);
                int pIdx = varArgs ? Math.min(i, fixed) : i;
                if (ScopeAnalysis.isSpread(arguments.get(i))) {
                    Type sourceElem = solver.extractSequenceElement(argTypes[i]);
                    Type patElem = solver.sequenceTargetElement(paramPat);
                    if (sourceElem != null && patElem != null) {
                        boolean isArr = cand.getParameterTypes()[pIdx].isArray();
                        checker.algebra.relate(
                                sourceElem,
                                patElem,
                                isArr
                                        ? TypeAlgebra.RelateMode.ASSIGNABLE
                                        : TypeAlgebra.RelateMode.SUBTYPE,
                                store,
                                false,
                                false);
                        continue;
                    }
                }
                checker.algebra.relate(
                        argTypes[i],
                        paramPat,
                        TypeAlgebra.RelateMode.ASSIGNABLE,
                        store,
                        isJavaParamBorrow(cand, pIdx),
                        !isJavaParamMut(cand, pIdx));
            }
        }
        Type ctxExpected = expected;
        Map<Type.TypeVar, Type> retHints = Map.of();
        if (ctxExpected != null && ctxExpected != Type.ERROR) {
            Type retPat;
            if (cand instanceof Method m) {
                retPat =
                        JavaTypeBridge.fromJavaType(
                                m.getGenericReturnType(),
                                m.getAnnotatedReturnType(),
                                patternEnv,
                                false,
                                false,
                                JavaNullability.returnNullness(m),
                                JavaNullability.isNullMarked(m));
            } else {
                Class<?> cls = cand.getDeclaringClass();
                List<Type> clsVars =
                        Arrays.stream(cls.getTypeParameters())
                                .map(tp -> (Type) tvToSyn.get(tp))
                                .toList();
                retPat = new Type.JavaInstance(cls, clsVars);
            }
            retHints = solver.collectReturnHints(retPat, ctxExpected, solving);
        }
        Map<TypeVariable<?>, Type> refined = new HashMap<>(receiverEnv);
        Map<Type.TypeVar, Type> finalHints = retHints;
        tvToSyn.forEach((tv, syn) -> {
            Type solved = store.solution(syn);
            if (solved == null) {
                solved = finalHints.get(syn);
            }
            if (solved != null) {
                refined.put(tv, solved);
            }
        });
        return refined;
    }

    void checkJavaArgumentWidening(
            Executable candidate,
            Map<TypeVariable<?>, Type> env,
            List<BabbleParser.CallParameterContext> arguments,
            List<Type> argumentTypes,
            boolean varArgs,
            ParserRuleContext ctx) {
        LoweringTargets.SpreadAdapt[] adapts = null;
        for (int i = 0; i < arguments.size(); i++) {
            if (i < argumentTypes.size()) {
                BabbleParser.CallParameterContext argCtx = arguments.get(i);
                BabbleParser.ExpressionContext argExpr = argCtx.expression();
                Type argType = argumentTypes.get(i);
                Type paramType =
                        varArgs
                                ? JavaTypeBridge.javaVarArgParamType(candidate, i, env)
                                : JavaTypeBridge.javaExecutableParamType(candidate, i, env);
                if (ScopeAnalysis.isSpread(argCtx)) {
                    int pIdx = varArgs ? Math.min(i, candidate.getParameterCount() - 1) : i;
                    LoweringTargets.SpreadAdapt adapt =
                            classifyJavaSpread(
                                    argType,
                                    paramType,
                                    candidate.getParameterTypes()[pIdx],
                                    candidate.getGenericParameterTypes()[pIdx],
                                    isJavaParamBorrow(candidate, pIdx),
                                    isJavaParamMut(candidate, pIdx));
                    if (adapt != null) {
                        if (adapts == null) {
                            adapts = new LoweringTargets.SpreadAdapt[arguments.size()];
                        }
                        adapts[i] = adapt;
                    }
                    continue;
                }
                if ((!Type.containsNull(paramType)
                                && Type.containsNull(argType)
                                && !TypeChecker.isUnresolved(argType))
                        || (Type.containsBoundedScalar(paramType)
                                && !TypeChecker.isUnresolved(argType))) {
                    // Axiom parameter bounds (`fn (i: int(!= 0))`) are preconditions the axiom's
                    // return bounds may rely on, so callers must satisfy them (BIP047-I6).
                    checker.subsumes(argExpr, argType, paramType);
                }
                if (hasBoundedParameter(argType)
                        && Type.withoutNull(paramType) instanceof Type.JavaInstance samJi
                        && org.babblelang.runtime.jvm.JavaTypes.isFunctionalInterface(
                                samJi.type())) {
                    // Java calls the converted function with any value of the SAM's parameter
                    // types, so `fn (x: int(> 0))` cannot implement IntUnaryOperator (BIP047-I7).
                    checkJavaSamCallable(argExpr, argType, samJi);
                }
                checker.coerce(argExpr, argType, paramType);
            }
        }
        if (adapts != null) {
            solver.recordSpreadAdapts(ctx, adapts);
        }
    }

    List<Method> matchingGenericJavaMethods(
            List<Method> all, Map<TypeVariable<?>, Type> receiverEnv, List<Type> explicitTypeArgs) {
        List<Method> candidates = new ArrayList<>();
        for (Method m : all) {
            TypeVariable<?>[] mParams = m.getTypeParameters();
            if (mParams.length != explicitTypeArgs.size()) {
                continue;
            }
            Map<TypeVariable<?>, Type> env = new HashMap<>(receiverEnv);
            for (int i = 0; i < mParams.length; i++) {
                env.put(mParams[i], explicitTypeArgs.get(i));
            }
            boolean boundsOk = true;
            for (int i = 0; i < mParams.length; i++) {
                if (!JavaTypeBridge.satisfiesJavaBounds(
                        explicitTypeArgs.get(i), mParams[i], env, checker.algebra)) {
                    boundsOk = false;
                    break;
                }
            }
            if (boundsOk
                    && JavaTypeBridge.checkJavaExecutableArrayTypeArgs(
                                    m, Arrays.asList(mParams), env, checker.algebra)
                            == null) {
                candidates.add(m);
            }
        }
        return candidates;
    }

    JavaTypeBridge.BadJavaArrayTypeArg firstJavaMethodArrayError(
            List<Method> all, Map<TypeVariable<?>, Type> receiverEnv, List<Type> explicitTypeArgs) {
        for (Method m : all) {
            TypeVariable<?>[] mParams = m.getTypeParameters();
            if (mParams.length != explicitTypeArgs.size()) {
                continue;
            }
            Map<TypeVariable<?>, Type> env = new HashMap<>(receiverEnv);
            for (int i = 0; i < mParams.length; i++) {
                env.put(mParams[i], explicitTypeArgs.get(i));
            }
            JavaTypeBridge.BadJavaArrayTypeArg bad =
                    JavaTypeBridge.checkJavaExecutableArrayTypeArgs(
                            m, Arrays.asList(mParams), env, checker.algebra);
            if (bad != null) {
                return bad;
            }
        }
        return null;
    }

    private JavaCallProfile javaProfile(Executable exec) {
        EffectChecker ec = checker.effectChecker;
        if (ec == null || exec == null) {
            return null;
        }
        if (exec instanceof java.lang.reflect.Constructor<?> ctor) {
            return ec.javaResolver().resolveJavaConstructorProfile(ctor.getDeclaringClass(), ctor);
        }
        if (exec instanceof Method m) {
            return ec.javaResolver()
                    .resolveJavaMethodProfile(m.getDeclaringClass(), m.getName(), m);
        }
        return null;
    }

    private boolean isJavaParamMut(Executable exec, int index) {
        JavaCallProfile profile = javaProfile(exec);
        if (profile == null) {
            return true;
        }
        if (index < profile.mutParams().length && profile.mutParams()[index]) {
            return true;
        }
        // Abstract/unconstrained Java methods (e.g. Collection.toArray(T[])) may write into array
        // arguments even when their inferred mutParams[] array is empty.
        return java.lang.reflect.Modifier.isAbstract(exec.getModifiers())
                && !profile.effects().axiomatic();
    }

    private boolean isJavaParamBorrow(Executable exec, int index) {
        JavaCallProfile profile = javaProfile(exec);
        return profile != null
                && index < profile.borrowParams().length
                && profile.borrowParams()[index]
                && (index >= profile.mutParams().length || !profile.mutParams()[index]);
    }
}
