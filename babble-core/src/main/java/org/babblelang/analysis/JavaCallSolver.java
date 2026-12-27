package org.babblelang.analysis;

import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.babblelang.analysis.effects.EffectChecker;
import org.babblelang.analysis.interop.JavaCapabilityEnv;
import org.babblelang.analysis.interop.JavaNullability;
import org.babblelang.analysis.lowering.LoweringAnalyzer;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.JavaCallProfile;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.JavaMethodType;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.NominalRefTypes;
import org.babblelang.analysis.model.Nullness;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.types.ConstraintStore;
import org.babblelang.analysis.types.JavaApplicability;
import org.babblelang.analysis.types.JavaTypeBridge;
import org.babblelang.analysis.types.TypeAlgebra;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstText;
import org.babblelang.runtime.jvm.JavaTypes;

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

    Type javaGenericSamCall(Class<?> java, AstExpr argExpr, AstExpr.Call ctx, Type expected) {
        TypeVariable<?>[] typeParams = java.getTypeParameters();
        if (typeParams.length == 0) {
            Type expectedSam = new JavaInstanceType(java);
            Type actualArg = checker.check(argExpr, expectedSam);
            if (TypeAlgebra.isCallable(actualArg)) {
                checkJavaSamCallable(argExpr, actualArg, (JavaInstanceType) expectedSam);
                checker.coerce(argExpr, actualArg, expectedSam);
                return expectedSam;
            }
            return javaConstructorCall(java, ctx.args(), ctx, expected, true);
        }
        List<TypeVar> solvingList = new ArrayList<>(typeParams.length);
        for (int i = 0; i < typeParams.length; i++) {
            solvingList.add(new TypeVar(null, typeParams[i].getName(), i));
        }
        Set<TypeVar> solving = Set.copyOf(solvingList);
        JavaInstanceType samPattern = new JavaInstanceType(java, List.copyOf(solvingList));
        FunctionType samFn = JavaTypeBridge.samFunctionType(samPattern, checker.samEffectAdapter());
        Map<TypeVar, Type> retHints = solver.collectReturnHints(samPattern, expected, solving);
        ConstraintStore store = checker.algebra.store(solving, true);
        Type expectedForArg =
                checker.algebra.substitute(
                        samPattern, CallSolver.placeholderEnvWithHints(solving, store, retHints));
        Type actualArg = checker.check(argExpr, expectedForArg);
        if (Type.isUnresolved(actualArg)) {
            return Type.ERROR;
        }
        if (!TypeAlgebra.isCallable(actualArg)) {
            return javaConstructorCall(java, ctx.args(), ctx, expected, true);
        }
        if (actualArg instanceof FunctionType actualFn && samFn != null) {
            checker.algebra.relate(actualFn, samFn, TypeAlgebra.RelateMode.ASSIGNABLE, store);
        }
        Map<TypeVar, Type> inferred =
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
        List<Capability> solvedCaps =
                inferGenericSamTypeArgCaps(
                        java, solvingList, samFn, actualArg, solvedArgs, expected);
        JavaInstanceType result =
                solvedCaps != null
                        ? new JavaInstanceType(java, solvedArgs, solvedCaps)
                        : new JavaInstanceType(java, solvedArgs);
        checkJavaSamCallable(argExpr, actualArg, result);
        checker.callableTyper.coerceSam(argExpr, actualArg, result);
        return result;
    }

    private List<Capability> inferGenericSamTypeArgCaps(
            Class<?> java,
            List<TypeVar> solvingList,
            FunctionType samFn,
            Type actualArg,
            List<Type> solvedArgs,
            Type expected) {
        if (expected != null
                && Type.withoutNull(expected) instanceof JavaInstanceType expJi
                && expJi.type().isAssignableFrom(java)
                && expJi.typeArgCapabilities().size() == solvedArgs.size()) {
            return expJi.typeArgCapabilities();
        }
        if (!(actualArg instanceof FunctionType actualFn) || samFn == null) {
            return null;
        }
        Capability[] caps = new Capability[solvingList.size()];
        boolean anyNonDefault = false;
        if (Type.withoutNull(samFn.result()) instanceof TypeVar rtv) {
            int idx = solvingList.indexOf(rtv);
            if (idx >= 0 && actualFn.returnCapability() != null) {
                Capability c =
                        actualFn.returnCapability().isMut()
                                ? Capability.MUT_SHARED
                                : Capability.CONST_SHARED;
                caps[idx] = c;
                if (c != Capability.CONST_SHARED) {
                    anyNonDefault = true;
                }
            }
        }
        int n = Math.min(samFn.parameters().size(), actualFn.parameters().size());
        for (int i = 0; i < n; i++) {
            if (Type.withoutNull(samFn.parameters().get(i).type()) instanceof TypeVar ptv) {
                int idx = solvingList.indexOf(ptv);
                if (idx >= 0 && caps[idx] == null) {
                    Capability pc = actualFn.parameters().get(i).capability();
                    if (pc != null && pc.isMut()) {
                        caps[idx] = Capability.MUT_SHARED;
                        anyNonDefault = true;
                    }
                }
            }
        }
        if (!anyNonDefault) {
            return null;
        }
        List<Capability> out = new ArrayList<>(caps.length);
        for (int i = 0; i < caps.length; i++) {
            out.add(
                    caps[i] != null && !checker.isDeeplyImmutable(solvedArgs.get(i))
                            ? caps[i]
                            : Capability.CONST_SHARED);
        }
        return out;
    }

    private void checkJavaSamCallable(AstExpr argExpr, Type actualArg, JavaInstanceType samTarget) {
        if (Type.isUnresolved(actualArg)) {
            return;
        }
        Method sam = JavaTypes.functionalMethod(samTarget.type());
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
            Nullness nullness = JavaNullability.parameterNullness(sam, i);
            fallbackParamTypes.add(
                    nullness == Nullness.UNSPECIFIED && Type.containsNull(pt)
                            ? Type.withoutNull(pt)
                            : pt);
        }
        FunctionType javaSamFn = JavaTypeBridge.javaMethodFunctionType(sam, samEnv);
        Type javaRetType = sam.getReturnType() == void.class ? null : javaSamFn.result();
        List<FunctionType> sigs =
                actualArg instanceof FunctionType fn
                        ? List.of(fn)
                        : actualArg instanceof Type.Overloaded ov
                                ? ov.alternatives()
                                : checker.callableSignatures(actualArg);
        if (sigs == null || sigs.isEmpty()) {
            return;
        }
        boolean anyArityMatch = false;
        for (FunctionType implFn : sigs) {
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
        List<FunctionType> sigs =
                callable instanceof FunctionType fn
                        ? List.of(fn)
                        : callable instanceof Type.Overloaded ov ? ov.alternatives() : List.of();
        for (FunctionType fn : sigs) {
            for (CallableParam p : fn.parameters()) {
                if (Type.containsBoundedScalar(p.type())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean samArityMatches(FunctionType implFn, int paramCount) {
        int min = 0;
        int total = 0;
        boolean hasRest = false;
        for (CallableParam p : implFn.parameters()) {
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
            FunctionType implFn,
            Method sam,
            List<Type> javaParamTypes,
            List<Type> fallbackParamTypes,
            Type javaRetType) {
        int paramCount = sam.getParameterCount();
        int min = 0;
        int total = 0;
        boolean hasRest = false;
        for (CallableParam p : implFn.parameters()) {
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
        List<CallableParam> params = implFn.parameters();
        for (int i = 0; i < paramCount; i++) {
            CallableParam p =
                    i < params.size()
                            ? params.get(i)
                            : (!params.isEmpty() && params.getLast().rest()
                                    ? params.getLast()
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
            if (Type.isUnresolved(expectedParam) || Type.hasTypeVar(expectedParam)) {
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
                && !Type.isUnresolved(implFn.result())
                && !Type.hasTypeVar(implFn.result())
                && !Type.isUnresolved(javaRetType)) {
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
            List<AstExpr.CallArg> arguments,
            AstExpr.Call ctx,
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
                    return Type.NOTHING;
                }
                if (argument == Type.ERROR) {
                    return Type.ERROR;
                }
            }
            if (JavaTypes.isFunctionalInterface(java)
                    && arguments.size() == 1
                    && !arguments.getFirst().spread()
                    && TypeAlgebra.mayContainBabbleCallable(argumentTypes.getFirst())) {
                TypeVariable<?>[] params = java.getTypeParameters();
                return params.length == 0
                        ? new JavaInstanceType(java)
                        : new JavaInstanceType(
                                java, Collections.nCopies(params.length, Type.NULLABLE_ANY));
            }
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
                                ? matching.getFirst()
                                : JavaApplicability.mostSpecific(matching, varArgs);
        if (classParams.length == 0) {
            if (winner != null) {
                checkJavaArgumentWidening(winner, Map.of(), arguments, argumentTypes, varArgs, ctx);
                if (recordTarget) {
                    solver.recordConstructor(winner, varArgs, ctx);
                }
            }
            return new JavaInstanceType(java);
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
                                new JavaInstanceType(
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
                && Type.withoutNull(expected) instanceof JavaInstanceType expJi
                && expJi.type().isAssignableFrom(java)
                && expJi.typeArgCapabilities().size() == solvedArgs.size()) {
            List<Capability> caps = new ArrayList<>(solvedArgs.size());
            for (Capability c : expJi.typeArgCapabilities()) {
                caps.add(c.isBorrowed() ? Capability.CONST_SHARED : c);
            }
            return new JavaInstanceType(java, solvedArgs, caps);
        }
        return new JavaInstanceType(java, solvedArgs);
    }

    Type javaMethodCall(
            List<Method> candidates,
            String description,
            Map<TypeVariable<?>, Type> receiverEnv,
            List<AstExpr.CallArg> arguments,
            AstExpr.Call ctx,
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
            Map<TypeVariable<?>, Capability> receiverCapEnv,
            List<AstExpr.CallArg> arguments,
            AstExpr.Call ctx,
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
        Method best = applicable.size() == 1 ? applicable.getFirst() : null;
        if (best == null && argumentTypes.stream().noneMatch(Type::isUnresolved)) {
            best = JavaApplicability.mostSpecific(applicable, varArgs);
        }
        if (best == null) {
            Set<Class<?>> results =
                    applicable.stream().map(Method::getReturnType).collect(Collectors.toSet());
            if (results.size() == 1
                    && applicable.stream().allMatch(m -> m.getTypeParameters().length == 0)) {
                Type r =
                        JavaTypeBridge.javaMethodResult(
                                applicable.getFirst(), receiverEnv, checker.algebra);
                return JavaCapabilityEnv.applyCaps(
                        r, applicable.getFirst().getGenericReturnType(), receiverCapEnv);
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
                    if (!Type.isUnresolved(actual)
                            && !checker.algebra.assignable(actual, cappedPt)) {
                        checker.reportTypeMismatch(actual, cappedPt, arguments.get(i).value());
                    }
                }
            }
            if (Collection.class.isAssignableFrom(best.getDeclaringClass())
                    && "toArray".equals(best.getName())
                    && arguments.size() == 1
                    && !argumentTypes.isEmpty()) {
                Type actual = Type.withoutNull(argumentTypes.getFirst());
                if (actual instanceof Type.Array arr) {
                    TypeVariable<?>[] colParams = Collection.class.getTypeParameters();
                    Capability recvElemCap =
                            colParams.length > 0 ? receiverCapEnv.get(colParams[0]) : null;
                    if (recvElemCap != null
                            && recvElemCap != arr.elementCapability()
                            && !checker.isDeeplyImmutable(arr.element())) {
                        Type expectedArr = new Type.Array(arr.element(), recvElemCap);
                        checker.reportTypeMismatch(
                                actual, expectedArr, arguments.getFirst().value());
                    }
                }
            }
        }
        Map<TypeVariable<?>, Capability> resultCapEnv = receiverCapEnv;
        if (best.getTypeParameters().length > 0) {
            List<Integer> conflicts = new ArrayList<>();
            Map<TypeVariable<?>, Capability> methodCapEnv =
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
                            arguments.get(conflictIdx).value());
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
        if (Map.class.isAssignableFrom(best.getDeclaringClass())
                && "entrySet".equals(best.getName())
                && result instanceof JavaInstanceType ji
                && ji.typeArguments().size() == 1) {
            result = ji.withCapabilities(List.of(Capability.MUT_SHARED));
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
            Function<Map<TypeVariable<?>, TypeVar>, Type> resultPattern,
            List<AstExpr.CallArg> arguments,
            List<Type> argumentTypes,
            String description,
            AstExpr.Call ctx,
            Type expected,
            boolean varArgs) {
        Map<TypeVariable<?>, TypeVar> synthetic = new HashMap<>();
        for (TypeVariable<?> tp : variables) {
            synthetic.putIfAbsent(tp, new TypeVar(null, tp.getName(), synthetic.size()));
        }
        List<TypeVar> solvingList = List.copyOf(synthetic.values());
        Set<TypeVar> solving = Set.copyOf(solvingList);
        Map<TypeVariable<?>, Type> patternEnv = new HashMap<>(knownEnv);
        patternEnv.putAll(synthetic);
        ConstraintStore store = checker.algebra.store(solving, true);
        int fixed = executable.getParameterCount() - 1;
        List<Type> paramPatterns = new ArrayList<>(arguments.size());
        List<AstExpr> argExprs = new ArrayList<>(arguments.size());
        boolean spreadIntoVarArgs =
                executable.isVarArgs()
                        && !varArgs
                        && arguments.size() == executable.getParameterCount()
                        && !arguments.isEmpty()
                        && arguments.getLast().spread();
        boolean anyRelateFailed = false;
        for (int i = 0; i < arguments.size(); i++) {
            Type paramPat =
                    varArgs
                            ? JavaTypeBridge.javaVarArgParamType(executable, i, patternEnv)
                            : JavaTypeBridge.javaExecutableParamType(executable, i, patternEnv);
            paramPatterns.add(paramPat);
            argExprs.add(arguments.get(i).value());
            int pIdx = varArgs ? Math.min(i, fixed) : i;
            boolean ok;
            if (arguments.get(i).spread()) {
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
        Map<TypeVar, Type> retHints =
                solver.collectReturnHints(resultPattern.apply(synthetic), expected, solving);
        Map<TypeVar, Type> inferred =
                solver.solveAll(solvingList, store, retHints, paramPatterns, argExprs);
        if (inferred == null) {
            if (argumentTypes.stream().noneMatch(Type::isUnresolved)) {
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
                AstExpr.CallArg argCtx = arguments.get(i);
                if (argCtx.spread()) {
                    continue;
                }
                int pIdx = varArgs ? Math.min(i, fixed) : i;
                java.lang.reflect.Type rawGenParam = executable.getGenericParameterTypes()[pIdx];
                if (!javaTypeMentionsAny(rawGenParam, solvedVarSet)) {
                    continue;
                }
                Type argType = argumentTypes.get(i);
                if (Type.isUnresolved(argType)) {
                    continue;
                }
                Type solvedParam =
                        varArgs
                                ? JavaTypeBridge.javaVarArgParamType(executable, i, solved)
                                : JavaTypeBridge.javaExecutableParamType(executable, i, solved);
                if (Type.isUnresolved(solvedParam)) {
                    continue;
                }
                if (TypeAlgebra.isCallable(argType)) {
                    Type unwrappedParam = Type.withoutNull(solvedParam);
                    if (unwrappedParam instanceof JavaInstanceType ji
                            && JavaTypes.isFunctionalInterface(ji.type())) {
                        checkJavaSamCallable(argCtx.value(), argType, ji);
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
                    checker.subsumes(argCtx.value(), argType, solvedParam);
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
        if (gt instanceof ParameterizedType pt) {
            for (java.lang.reflect.Type arg : pt.getActualTypeArguments()) {
                if (javaTypeMentionsAny(arg, vars)) {
                    return true;
                }
            }
        } else if (gt instanceof GenericArrayType gat) {
            return javaTypeMentionsAny(gat.getGenericComponentType(), vars);
        } else if (gt instanceof WildcardType wt) {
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
            List<AstExpr.CallArg> arguments,
            AstNode ctx,
            Type expected,
            List<Type> outArgumentTypes) {
        boolean anySpread = false;
        for (AstExpr.CallArg arg : arguments) {
            if (arg.spread()) {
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
            AstExpr.CallArg argCtx = arguments.get(i);
            AstExpr argument = argCtx.value();
            if (argCtx.spread()) {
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
            AstExpr argument = arguments.get(i).value();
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
        Collections.addAll(outArgumentTypes, argTypes);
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
                && outArgumentTypes.stream().noneMatch(Type::isUnresolved)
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

    private static String formatJavaArgTypes(List<AstExpr.CallArg> arguments, List<Type> argTypes) {
        StringBuilder sb = new StringBuilder("(");
        for (int i = 0; i < argTypes.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            if (i < arguments.size() && arguments.get(i).spread()) {
                sb.append("...");
            }
            sb.append(argTypes.get(i));
        }
        sb.append(')');
        return sb.toString();
    }

    private <E extends Executable> String findNonSequenceJavaSpreadParam(
            List<E> fixedCandidates, List<AstExpr.CallArg> arguments, Type[] argTypes) {
        if (fixedCandidates.isEmpty()) {
            return null;
        }
        for (int i = 0; i < arguments.size(); i++) {
            if (!arguments.get(i).spread() || solver.extractSequenceElement(argTypes[i]) == null) {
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
                return fixedCandidates.getFirst().getParameters()[i].getName();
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
        if (Type.isUnresolved(actual)) {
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
        Map<TypeVariable<?>, TypeVar> tvToSyn = JavaApplicability.candidateSolvingVars(candidate);
        Map<TypeVariable<?>, Type> patternEnv = new HashMap<>(receiverEnv);
        patternEnv.putAll(tvToSyn);
        Type paramPat = JavaTypeBridge.javaExecutableParamType(candidate, index, patternEnv);
        if (!Type.anyMatch(paramPat, t -> t instanceof TypeVar tv && tv.owner() == null)) {
            java.lang.reflect.Type genericParam = candidate.getGenericParameterTypes()[index];
            return classifyJavaSpread(actual, paramPat, rawParam, genericParam, borrow, mut)
                    != null;
        }
        Set<TypeVar> solving = Set.copyOf(tvToSyn.values());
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
        if (Type.isUnresolved(sourceType) || Type.isUnresolved(paramType)) {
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
                            ? NominalRefTypes.encodeArrayComponentDescriptor(dstArr.element())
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
                                            || compNominalDesc.equals(NominalRefTypes.OBJECT_DESC)
                                            || compNominalDesc.equals(
                                                    NominalRefTypes.encodeArrayComponentDescriptor(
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
            List<AstExpr.CallArg> arguments,
            Type[] argTypes,
            boolean[] deferred,
            Type expected,
            boolean varArgs) {
        if (matching.size() != 1) {
            return receiverEnv;
        }
        E cand = matching.getFirst();
        Map<TypeVariable<?>, TypeVar> tvToSyn = JavaApplicability.candidateSolvingVars(cand);
        if (tvToSyn.isEmpty()) {
            return receiverEnv;
        }
        Set<TypeVar> solving = Set.copyOf(tvToSyn.values());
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
                if (arguments.get(i).spread()) {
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
        Map<TypeVar, Type> retHints = Map.of();
        if (expected != null && expected != Type.ERROR) {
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
                retPat = new JavaInstanceType(cls, clsVars);
            }
            retHints = solver.collectReturnHints(retPat, expected, solving);
        }
        Map<TypeVariable<?>, Type> refined = new HashMap<>(receiverEnv);
        Map<TypeVar, Type> finalHints = retHints;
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
            List<AstExpr.CallArg> arguments,
            List<Type> argumentTypes,
            boolean varArgs,
            AstNode ctx) {
        LoweringTargets.SpreadAdapt[] adapts = null;
        for (int i = 0; i < arguments.size(); i++) {
            if (i < argumentTypes.size()) {
                AstExpr.CallArg argCtx = arguments.get(i);
                AstExpr argExpr = argCtx.value();
                Type argType = argumentTypes.get(i);
                Type paramType =
                        varArgs
                                ? JavaTypeBridge.javaVarArgParamType(candidate, i, env)
                                : JavaTypeBridge.javaExecutableParamType(candidate, i, env);
                if (argCtx.spread()) {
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
                                && !Type.isUnresolved(argType))
                        || (Type.containsBoundedScalar(paramType) && !Type.isUnresolved(argType))) {
                    // Axiom parameter bounds (`fn (i: int(!= 0))`) are preconditions the axiom's
                    // return bounds may rely on, so callers must satisfy them (BIP047-I6).
                    checker.subsumes(argExpr, argType, paramType);
                }
                if (hasBoundedParameter(argType)
                        && Type.withoutNull(paramType) instanceof JavaInstanceType samJi
                        && JavaTypes.isFunctionalInterface(samJi.type())) {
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
        if (exec instanceof Constructor<?> ctor) {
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
        return Modifier.isAbstract(exec.getModifiers()) && !profile.effects().axiomatic();
    }

    private boolean isJavaParamBorrow(Executable exec, int index) {
        JavaCallProfile profile = javaProfile(exec);
        return profile != null
                && index < profile.borrowParams().length
                && profile.borrowParams()[index]
                && (index >= profile.mutParams().length || !profile.mutParams()[index]);
    }

    Type applyJavaClassTypes(
            AstExpr.TypeApply ctx, Type.JavaClassValue jcv, List<Type> explicitTypeArgs) {
        if (!jcv.typeArguments().isEmpty()) {
            checker.warn(AstText.compact(ctx.target()) + " is not generic", ctx.typeArgs());
            return Type.ERROR;
        }
        Class<?> java = jcv.type();
        TypeVariable<?>[] classParams = java.getTypeParameters();
        if (classParams.length != explicitTypeArgs.size()) {
            checker.warn(
                    "Wrong number of type arguments: expected "
                            + classParams.length
                            + ", got "
                            + explicitTypeArgs.size(),
                    ctx.typeArgs());
            return Type.ERROR;
        }
        Map<TypeVariable<?>, Type> env = new HashMap<>();
        for (int i = 0; i < classParams.length; i++) {
            env.put(classParams[i], explicitTypeArgs.get(i));
        }
        for (int i = 0; i < classParams.length; i++) {
            if (!JavaTypeBridge.satisfiesJavaBounds(
                    explicitTypeArgs.get(i), classParams[i], env, checker.algebra)) {
                checker.warn(
                        "Type error: type argument "
                                + explicitTypeArgs.get(i)
                                + " does not satisfy bound "
                                + classParams[i].getName()
                                + " of "
                                + java.getCanonicalName(),
                        TypeAnnotations.typeArgumentNode(ctx.typeArgs(), i));
                return Type.ERROR;
            }
        }
        JavaTypeBridge.BadJavaArrayTypeArg badJavaClsArr =
                JavaTypeBridge.checkJavaClassArrayTypeArgs(java, explicitTypeArgs, checker.algebra);
        if (badJavaClsArr != null) {
            checker.warn(
                    badJavaClsArr.message(),
                    TypeAnnotations.typeArgumentNode(ctx.typeArgs(), badJavaClsArr.index()));
            return Type.ERROR;
        }
        List<Capability> explicitCaps =
                checker.annotator.resolveTypeArgumentCapabilities(
                        ctx.typeArgs(), checker.scopeOf(ctx));
        return new Type.JavaClassValue(java, explicitTypeArgs, explicitCaps);
    }

    Type applyJavaMethodTypes(
            AstExpr.TypeApply ctx, JavaMethodType method, List<Type> explicitTypeArgs) {
        if (!method.methodTypeArguments().isEmpty()) {
            checker.warn(AstText.compact(ctx.target()) + " is not generic", ctx.typeArgs());
            return Type.ERROR;
        }
        List<Method> all = JavaTypes.methods(method.owner(), method.name());
        Map<TypeVariable<?>, Type> receiverEnv =
                method.typeArguments().isEmpty()
                        ? Map.of()
                        : JavaTypeBridge.javaTypeEnv(method.owner(), method.typeArguments());
        List<Method> candidates = matchingGenericJavaMethods(all, receiverEnv, explicitTypeArgs);
        if (candidates.isEmpty()) {
            JavaTypeBridge.BadJavaArrayTypeArg badM =
                    firstJavaMethodArrayError(all, receiverEnv, explicitTypeArgs);
            if (badM != null) {
                checker.warn(
                        badM.message(),
                        TypeAnnotations.typeArgumentNode(ctx.typeArgs(), badM.index()));
                return Type.ERROR;
            }
            checker.warn(AstText.compact(ctx.target()) + " is not generic", ctx.typeArgs());
            return Type.ERROR;
        }
        return new JavaMethodType(
                method.owner(), method.typeArguments(), method.name(), explicitTypeArgs);
    }

    private static final Method LIST_TO_ARRAY_METHOD;

    static {
        try {
            LIST_TO_ARRAY_METHOD = List.class.getMethod("toArray");
        } catch (NoSuchMethodException e) {
            throw new AssertionError(e);
        }
    }

    Type callJavaClassValue(
            Type.JavaClassValue value,
            List<AstExpr.CallArg> arguments,
            AstExpr.Call ctx,
            Type expected,
            boolean recordTarget) {
        Class<?> java = value.type();
        if (!value.typeArguments().isEmpty()) {
            List<Type> explicitTypeArgs = value.typeArguments();
            if (java.isInterface()
                    && arguments.size() == 1
                    && arguments.getFirst().label() == null
                    && JavaTypes.isFunctionalInterface(java)) {
                JavaInstanceType samTarget =
                        new JavaInstanceType(java, explicitTypeArgs, value.typeArgCapabilities());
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
            JavaCallMatch<Executable> match =
                    javaCall(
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
                    solver.recordConstructor(winner, match.varArgs(), ctx);
                }
                checkJavaArgumentWidening(
                        winner, env, arguments, argumentTypes, match.varArgs(), ctx);
            }
            return new JavaInstanceType(java, explicitTypeArgs, value.typeArgCapabilities());
        }
        if (java.isInterface()
                && arguments.size() == 1
                && arguments.getFirst().label() == null
                && JavaTypes.isFunctionalInterface(java)) {
            return javaGenericSamCall(java, arguments.getFirst().value(), ctx, expected);
        }
        return javaConstructorCall(java, arguments, ctx, expected, recordTarget);
    }

    Type callJavaMethod(
            JavaMethodType method,
            List<AstExpr.CallArg> arguments,
            AstExpr.Call ctx,
            Type expected,
            boolean recordTarget) {
        if ("toArray".equals(method.name())
                && arguments.isEmpty()
                && method.methodTypeArguments().isEmpty()
                && List.class.isAssignableFrom(method.owner())
                && method.typeArguments().size() == 1
                && !CollectionCallChecker.dependsOnTypeVar(method.typeArguments().getFirst())) {
            if (recordTarget) {
                solver.recordMethod(LIST_TO_ARRAY_METHOD, false, ctx);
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
                    matchingGenericJavaMethods(all, receiverEnv, explicitTypeArgs);
            if (candidates.isEmpty()) {
                checker.warn(AstText.compact(ctx.callee()) + " is not generic", ctx);
                solver.synthAll(arguments);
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
            JavaCallMatch<Method> match =
                    javaCall(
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
                solver.recordMethod(best, match.varArgs(), ctx);
            }
            Map<TypeVariable<?>, Type> bestEnv = new HashMap<>(receiverEnv);
            TypeVariable<?>[] bestParams = best.getTypeParameters();
            for (int i = 0; i < bestParams.length; i++) {
                bestEnv.put(bestParams[i], explicitTypeArgs.get(i));
            }
            checkJavaArgumentWidening(
                    best, bestEnv, arguments, argumentTypes, match.varArgs(), ctx);
            CollectionLookupChecker.checkJavaMethodCall(
                    checker, best, arguments, argumentTypes, ctx);
            return JavaTypeBridge.javaMethodResult(best, bestEnv, checker.algebra);
        }
        Map<TypeVariable<?>, Capability> receiverCapEnv =
                method.typeArgCapabilities().isEmpty()
                        ? Map.of()
                        : JavaCapabilityEnv.build(method.owner(), method.typeArgCapabilities());
        return javaMethodCall(
                all,
                method.owner().getCanonicalName() + "." + method.name(),
                receiverEnv,
                receiverCapEnv,
                arguments,
                ctx,
                expected,
                recordTarget);
    }
}
