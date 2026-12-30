package org.babblelang.analysis;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.babblelang.analysis.effects.EffectChecker;
import org.babblelang.analysis.model.AnalysisDiagnostic;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.CallableSummary;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.QualType;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.types.JavaTypeBridge;
import org.babblelang.analysis.types.OverloadSolver;
import org.babblelang.analysis.types.TypeAlgebra;
import org.babblelang.analysis.types.TypeDisplay;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstPattern;
import org.babblelang.ast.AstType;
import org.babblelang.ast.AstWalk;
import org.babblelang.common.SourceSpan;
import org.babblelang.runtime.jvm.JavaTypes;

/**
 * Callable type inference, contextual typing, return-type synthesis, subsumption/coercion/SAM
 * adaptation, SAM member field demotion, and inferred-binding recording for {@link TypeChecker}.
 */
final class CallableTyper {
    private final TypeChecker checker;

    CallableTyper(TypeChecker checker) {
        this.checker = checker;
    }

    boolean isExported(AstExpr.Def def) {
        return def != null && checker.inFile(def) && def.isExport();
    }

    private static boolean implementsInterfaceMethod(TypeNode node, String name) {
        return implementsInterfaceMethod(
                node, name, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private static boolean implementsInterfaceMethod(
            TypeNode node, String name, Set<TypeNode> seen) {
        for (Object parent : node.parents) {
            if (parent instanceof TypeNode parentNode) {
                if (seen.add(parentNode)) {
                    if (parentNode.members.containsKey(name)
                            || implementsInterfaceMethod(parentNode, name, seen)) {
                        return true;
                    }
                }
            } else if (parent instanceof Class<?> javaIface) {
                if (JavaTypeBridge.hasJavaMethod(javaIface, name)) {
                    return true;
                }
            }
        }
        return false;
    }

    boolean isInferrableCallable(AstNode owner) {
        if (owner == null
                || !checker.inFile(owner)
                || checker.slots.escapingTargets.contains(owner)) {
            return false;
        }
        if (owner instanceof AstExpr.Init initCtx) {
            ScopeNode initScope = checker.scopeOf(initCtx);
            if (initScope != null
                    && initScope.type != null
                    && initScope.type.constructors.size() == 1
                    && initScope.type.ctx instanceof AstExpr.ClassDef cls) {
                return isInferrableCallable(cls);
            }
            return false;
        }
        if (owner instanceof AstExpr.ClassDef cls) {
            TypeNode node = checker.pass.typeNodes.get(cls);
            if (node == null || checker.facts.exportedTypeNodes.contains(node)) {
                return false;
            }
            AstExpr.Def def = checker.owningDefExpr(cls);
            return def != null && !def.isVar() && !isExported(def);
        }
        if (owner instanceof AstExpr.Fn fn) {
            ScopeNode fnScope = checker.scopeOf(fn);
            if (fnScope.memberOf != null) {
                if (fnScope.memberOf.isInterface()) {
                    return false;
                }
                if (!(checker.parent(fn) instanceof AstExpr.Def def
                        && ScopeAnalysis.isDefValue(def, fn))) {
                    return false;
                }
                String memberName = def.name();
                TypeNode.Member member =
                        fnScope.staticMethod
                                ? fnScope.memberOf.statics.get(memberName)
                                : fnScope.memberOf.members.get(memberName);
                boolean isPrivate = member != null && member.isPrivate();
                if (checker.facts.exportedTypeNodes.contains(fnScope.memberOf) && !isPrivate) {
                    return false;
                }
                if (!fnScope.staticMethod
                        && !isPrivate
                        && implementsInterfaceMethod(fnScope.memberOf, memberName)) {
                    return false;
                }
                return true;
            }
            AstExpr.Def def = checker.owningDefExpr(fn);
            return def != null && !def.isVar() && !isExported(def);
        }
        return false;
    }

    List<CallableParam> functionParameters(AstExpr.Fn literal) {
        ScopeNode scope = checker.scopeOf(literal);
        CallableSummary summary = checker.visibleSummaryOf(literal);
        if (checker.effectModifiers != null && checker.checkingEffects && checker.inFile(literal)) {
            checker.effectModifiers.parseFunctionPrefix(literal, true);
        }
        boolean untyped =
                checker.effectModifiers != null
                        && checker.effectModifiers.isCompletelyUntyped(literal);
        List<AstExpr.Param> decls = literal.params();
        int kwStart = ScopeAnalysis.keywordOnlyStart(decls, literal.kwOnlyStart());
        List<CallableParam> result = new ArrayList<>(decls.size());
        for (int i = 0; i < decls.size(); i++) {
            AstExpr.Param parameter = decls.get(i);
            boolean hasRest = ScopeAnalysis.isParamRest(parameter);
            boolean packRest = false;
            boolean rest = hasRest;
            Type type;
            Capability cap;
            if (!hasRest && parameter.type() != null) {
                QualType qt =
                        checker.annotator.qualAnnotation(
                                parameter.type(), scope, Capability.Position.PARAM);
                type = qt.type();
                cap = qt.capability();
                checker.walk.declaredCapabilities.put(parameter, cap);
            } else {
                type =
                        hasRest
                                ? restElementType(parameter, scope)
                                : checker.pathDims.abstractBodyParams(
                                        literal, checker.parameterType(parameter, scope));
                if (hasRest && type instanceof TypeVar tv && tv.isVariadic()) {
                    packRest =
                            TupleTypeAnnotations.isPackRestParam(
                                    checker.annotator,
                                    tv,
                                    parameter.restKind(),
                                    i == decls.size() - 1,
                                    parameter);
                    rest = false;
                }
                EffectChecker.ParamMods pm =
                        checker.effectModifiers != null
                                ? checker.effectModifiers.parseParamMods(
                                        parameter,
                                        checker.checkingEffects && checker.inFile(literal))
                                : EffectChecker.ParamMods.NONE;
                boolean mut =
                        (summary != null && i < summary.mutParams().length)
                                ? summary.mutParams()[i]
                                : pm.mut();
                boolean borrow =
                        (summary != null && i < summary.borrowParams().length)
                                ? summary.borrowParams()[i]
                                : (checker.effectChecker != null
                                        && !untyped
                                        && !pm.shared()
                                        && !pm.unique());
                boolean unique =
                        (summary != null && i < summary.uniqueParams().length)
                                ? summary.uniqueParams()[i]
                                : pm.unique();
                cap = capabilityOf(mut, unique, borrow);
            }
            if (summary != null && parameter.type() == null && i < summary.mutParams().length) {
                cap =
                        capabilityOf(
                                summary.mutParams()[i],
                                summary.uniqueParams()[i],
                                summary.borrowParams()[i]);
            }
            if (packRest && parameter.type() != null) {
                checker.pass.analysis.calls().markPackRest(literal, i);
                QualType qt =
                        checker.annotator.qualAnnotation(
                                parameter.type(), scope, Capability.Position.PARAM);
                cap = qt.capability();
                checker.walk.declaredCapabilities.put(parameter, cap);
            }
            String paramName = parameter.name();
            if (!parameter.isVar()) {
                checker.pathDims.bindDepFnParam(i, paramName, type, parameter);
            }
            result.add(
                    new CallableParam(
                            paramName,
                            type,
                            parameter.defaultValue() != null,
                            i >= kwStart,
                            rest,
                            packRest,
                            cap));
        }
        return result;
    }

    private static Capability capabilityOf(boolean mut, boolean unique, boolean borrow) {
        return Capability.of(
                mut ? Capability.Mutability.MUT : Capability.Mutability.CONST,
                unique
                        ? Capability.Ownership.UNIQUE
                        : borrow ? Capability.Ownership.BORROWED : Capability.Ownership.SHARED);
    }

    Type restElementType(AstExpr.Param parameter, ScopeNode scope) {
        Type elem = checker.annotator.annotation(parameter.type(), scope);
        if (elem != Type.ERROR
                && !(elem instanceof TypeVar tv && tv.isVariadic())
                && ScopeAnalysis.isParamRestNullable(parameter)) {
            elem = Type.nullable(elem);
        }
        return elem;
    }

    void typeDefaultValues(AstExpr.Fn literal) {
        ScopeNode scope = checker.scopeOf(literal);
        for (AstExpr.Param parameter : literal.params()) {
            AstExpr defVal = parameter.defaultValue();
            if (defVal != null) {
                Type expected =
                        parameter.type() != null
                                ? checker.annotator.annotation(parameter.type(), scope)
                                : checker.walk.declarationTypes.get(parameter);
                if (!checker.walk.types.containsKey(defVal)) {
                    Type actual = checker.check(defVal, expected);
                    if (expected != null && expected != Type.ERROR) {
                        subsumes(defVal, null, actual, expected);
                        coerceSam(defVal, actual, expected);
                    }
                } else if (expected != null && expected != Type.ERROR) {
                    Type actual = checker.walk.types.get(defVal);
                    subsumes(defVal, null, actual, expected);
                    coerceSam(defVal, actual, expected);
                }
            }
        }
    }

    void applyContextualType(AstExpr.Fn literal, Type expected) {
        if (expected == null
                && checker.parent(literal) instanceof AstExpr.Def def
                && ScopeAnalysis.isDefValue(def, literal)
                && def.typeAnnotation() != null) {
            expected = checker.annotator.declaredType(def);
        }
        if (expected == null) {
            return;
        }
        Type base = Type.withoutNull(expected);
        List<Type> expectedParamTypes = null;
        Type expectedResult = null;
        if (base instanceof FunctionType fn) {
            expectedParamTypes = fn.parameters().stream().map(CallableParam::type).toList();
            expectedResult = fn.result();
        } else if (JavaTypeBridge.resolveJavaSam(base)
                instanceof JavaTypeBridge.JavaSamResolution.Valid valid) {
            FunctionType sam =
                    JavaTypeBridge.samFunctionType(valid.samType(), checker.samEffectAdapter());
            if (sam != null) {
                expectedParamTypes = sam.parameters().stream().map(CallableParam::type).toList();
                expectedResult = sam.result();
            }
        }
        if (expectedParamTypes == null) {
            return;
        }
        List<AstExpr.Param> params = literal.params();
        int required = 0;
        boolean hasRest = false;
        for (AstExpr.Param param : params) {
            if (param.restKind() != AstType.RestKind.NONE) {
                hasRest = true;
            } else if (param.defaultValue() == null) {
                required++;
            }
        }
        boolean appliedAny = false;
        if (required <= expectedParamTypes.size()
                && (hasRest || params.size() >= expectedParamTypes.size())) {
            int limit = Math.min(params.size(), expectedParamTypes.size());
            for (int i = 0; i < limit; i++) {
                AstExpr.Param param = params.get(i);
                if (param.restKind() != AstType.RestKind.NONE) {
                    break;
                }
                if (param.type() == null && !checker.walk.declarationTypes.containsKey(param)) {
                    Type paramType = expectedParamTypes.get(i);
                    if (paramType != null
                            && paramType != Type.ERROR
                            && !Type.hasSyntheticTypeVar(paramType)) {
                        checker.walk.declarationTypes.put(
                                param, checker.pathDims.instantiateBodyParams(literal, paramType));
                        appliedAny = true;
                    }
                }
            }
        }
        if (literal.returnType() == null
                && expectedResult != null
                && expectedResult != Type.NULL
                && !Type.isUnresolved(expectedResult)
                && !Type.hasSyntheticTypeVar(expectedResult)) {
            checker.walk.contextualReturnTypes.putIfAbsent(literal, expectedResult);
            appliedAny = true;
        }
        if (appliedAny
                && base instanceof FunctionType fn
                && !fn.typeParameters().isEmpty()
                && literal.typeParams().isEmpty()
                && checker.annotator.typeVarsOf(checker.owningDef(literal)).isEmpty()) {
            checker.walk.contextualTypeParams.putIfAbsent(literal, fn.typeParameters());
        }
    }

    /**
     * Whether {@code fn} declares an explicit bare {@code : void} return type ({@code BIP077-D5}).
     * Distinguished from explicit {@code : null} so {@code fn (): void -> (...)} implicitly
     * discards its trailing body value while {@code fn (): null -> (1)} remains a type error.
     */
    public static boolean isExplicitVoidReturn(AstExpr.Fn fn) {
        return fn != null && fn.returnType() != null && isBareVoidType(fn.returnType());
    }

    private static boolean isBareVoidType(AstType type) {
        while (type instanceof AstType.Paren p) {
            if (p.nullMod() != AstType.NullMod.NONE) {
                return false;
            }
            type = p.inner();
        }
        return type instanceof AstType.Simple s
                && s.nullMod() == AstType.NullMod.NONE
                && s.typeArgs() == null
                && s.path().size() == 1
                && "void".equals(s.path().getFirst());
    }

    boolean expectedReturnIsBorrow(AstExpr.Fn function) {
        if (function == null || function.returnType() == null) {
            return false;
        }
        return checker.annotator
                        .qualAnnotation(
                                function.returnType(),
                                checker.scopeOf(function),
                                Capability.Position.RETURN)
                        .capability()
                == Capability.CONST_BORROWED;
    }

    Type expectedReturnType(AstExpr.Fn function) {
        if (function.returnType() != null) {
            Type raw =
                    checker.annotator
                            .qualAnnotation(
                                    function.returnType(),
                                    checker.scopeOf(function),
                                    Capability.Position.RETURN)
                            .type();
            return checker.pathDims.instantiateBodyParams(function, raw);
        }
        Type contextual = checker.walk.contextualReturnTypes.get(function);
        return contextual != null
                ? checker.pathDims.instantiateBodyParams(function, contextual)
                : null;
    }

    /**
     * The inferred result of an unannotated function. A self-recursive function reads its own
     * result from its result cell, NOTHING at first: while the checker.slots converge, each
     * evaluation records the result it finds, waking the unit until the result is stable, and the
     * final walk checker.walk.types the body once against the converged result. A function whose
     * result comes only from its recursive calls has none.
     */
    Type inferFunctionResult(AstExpr.Fn literal) {
        if (literal.body() == null) {
            return Type.ERROR;
        }
        if (checker.slots.diverges(literal)) {
            checker.missingRecursiveType(literal);
            return Type.ERROR;
        }
        Type converged = checker.slots.readResult(literal);
        boolean provisional = !checker.slots.converging() && converged != null;
        ResultInference.Frame frame =
                checker.results.enter(literal, provisional ? converged : null);
        TypeEnv savedEnv = checker.walk.env;
        checker.walk.env = savedEnv.enterCallable();
        Type result;
        try {
            result =
                    checker.pathDims.outsideSignatures(
                            () -> computeBodyResult(literal, expectedReturnType(literal)));
        } finally {
            checker.walk.env = savedEnv;
            checker.results.exit(literal);
        }
        result = checker.pathDims.abstractBodyParams(literal, result);
        boolean recursive = frame.recursive;
        Type candidate =
                result == Type.NOTHING && !recursive ? Type.NOTHING : checker.inferred(result);
        if (recursive) {
            if (candidate != Type.ERROR && mentionsOwnSignature(candidate, literal)) {
                checker.slots.markDivergent(literal);
                checker.missingRecursiveType(literal);
                return Type.ERROR;
            } else if (candidate != Type.ERROR) {
                checker.slots.recordResult(literal, candidate);
            } else if (result != Type.NOTHING) {
                checker.walk.silentRecursiveResults.add(literal);
            } else {
                AstExpr.Def def = checker.owningDef(literal);
                if (def != null) {
                    checker.warn("Missing type: " + def.name() + " (recursive)", def);
                    checker.walk.failedDefs.add(def);
                } else {
                    checker.warn("Missing type: function (recursive)", literal);
                }
            }
        }
        return candidate;
    }

    /** Whether {@code type} contains a function type {@code literal}'s own signature built. */
    private boolean mentionsOwnSignature(Type type, AstExpr.Fn literal) {
        return Type.anyMatch(
                type,
                t ->
                        t instanceof FunctionType fn
                                && checker.walk.functionLiterals.get(fn) == literal);
    }

    private Type computeBodyResult(AstExpr.Fn literal, Type expectedReturn) {
        List<DimConstraint> dimCons = checker.annotator.dimConstraintsOf(literal);
        if (!dimCons.isEmpty()) {
            checker.dimConstraintStack.push(dimCons);
        }
        try {
            return computeBodyResultInScope(literal, expectedReturn);
        } finally {
            if (!dimCons.isEmpty()) {
                checker.dimConstraintStack.pop();
            }
        }
    }

    private Type computeBodyResultInScope(AstExpr.Fn literal, Type expectedReturn) {
        boolean borrowRet = expectedReturnIsBorrow(literal);
        Type bodyType =
                borrowRet
                        ? checker.checkBorrow(literal.body(), expectedReturn)
                        : checker.check(literal.body(), expectedReturn);
        Type result = bodyType;
        List<AstExpr.Return> returns =
                checker.facts.functionReturns.getOrDefault(literal, List.of());
        List<Type> returnTypes = new ArrayList<>(returns.size());
        for (AstExpr.Return ret : returns) {
            Type retType =
                    ret.value() != null
                            ? (borrowRet
                                    ? checker.checkBorrow(ret.value(), expectedReturn)
                                    : checker.check(ret.value(), expectedReturn))
                            : Type.NULL;
            returnTypes.add(retType);
            Type next = checker.algebra.join(result, retType);
            if (next == null) {
                if (!Type.isUnresolved(result) && !Type.isUnresolved(retType)) {
                    checker.warn(
                            "Type error: incompatible return checker.walk.types: "
                                    + result
                                    + " and "
                                    + retType,
                            ret);
                }
                next = Type.ERROR;
            }
            result = next;
        }
        if (literal.returnType() == null) {
            ScopeNode fnScope = checker.scopeOf(literal);
            if (fnScope != null && !fnScope.names.isEmpty()) {
                Set<AstNode> localDecls = Collections.newSetFromMap(new IdentityHashMap<>());
                for (AstNode d : fnScope.names.values()) {
                    if (!(d instanceof AstExpr.Param)) {
                        localDecls.add(d);
                    }
                }
                result = checker.pathDims.widenDepartingLocals(result, localDecls, literal);
            }
            Type target =
                    expectedReturn != null && expectedReturn != Type.ERROR
                            ? expectedReturn
                            : result;
            coerce(literal.body(), bodyType, target);
            for (int i = 0; i < returns.size(); i++) {
                AstExpr.Return ret = returns.get(i);
                if (ret.value() != null) {
                    coerce(ret, returnTypes.get(i), target);
                }
            }
            if (expectedReturn != null && expectedReturn != Type.ERROR) {
                int targetRank = checker.algebra.wideningRank(result, expectedReturn);
                if (targetRank >= 0) {
                    result = widenNumericType(result, targetRank);
                }
            }
        }
        return result;
    }

    private static Type widenNumericType(Type type, int targetRank) {
        Type target = Type.numericOfRank(targetRank);
        if (Type.isWideningNumeric(type, target) && Type.unrefined(type) != target) {
            return target;
        }
        if (type instanceof Type.Union union) {
            List<Type> updated = new ArrayList<>(union.members().size());
            for (Type member : union.members()) {
                updated.add(
                        Type.isWideningNumeric(member, target) && Type.unrefined(member) != target
                                ? target
                                : member);
            }
            return Type.union(updated);
        }
        return type;
    }

    void clearSubtreeTypes(AstNode tree) {
        if (tree == null) {
            return;
        }
        checker.walk.types.remove(tree);
        if (tree instanceof AstExpr.Fn fn) {
            checker.walk.contextualReturnTypes.remove(fn);
            checker.walk.contextualTypeParams.remove(fn);
        }
        checker.walk.widened.remove(tree);
        checker.walk.samTargets.remove(tree);
        checker.walk.seqPlans.remove(tree);
        checker.walk.tensorCoercions.remove(tree);
        if (tree instanceof AstExpr.For forCtx) {
            checker.walk.forElemSamTargets.remove(forCtx);
            checker.walk.forElemTensorCoercions.remove(forCtx);
        }
        if (tree instanceof AstExpr.As asCtx) {
            checker.walk.asSamTargets.remove(asCtx);
        }
        checker.walk.resolvedLiterals.remove(tree);
        if (tree instanceof AstExpr.CatchClause cc) {
            checker.walk.catchTargetTypes.remove(cc);
            checker.walk.declarationTypes.remove(cc);
        }
        if (tree instanceof AstPattern.Binding
                || tree instanceof AstPattern.DefTupleElem.Bind
                || tree instanceof AstPattern.DefRecordElem.Bind
                || tree instanceof AstPattern.RestPattern
                || tree instanceof AstExpr.ElseClause) {
            checker.walk.declarationTypes.remove(tree);
        }
        if (tree instanceof AstPattern.DefDestrPattern.DefRecord rp) {
            checker.walk.defRecordInfos.remove(rp);
        }
        checker.matchTyper.clearSubtree(tree);
        if (tree instanceof AstExpr.Def || ScopeAnalysis.isParamDecl(tree)) {
            checker.walk.declarationTypes.remove(tree);
        }
        AstWalk.forEachChild(tree, this::clearSubtreeTypes);
    }

    static AstExpr unwrapSingleExprBlocks(AstExpr expr) {
        while (expr instanceof AstExpr.Block block && block.expressions().size() == 1) {
            expr = block.expressions().getFirst();
        }
        return expr;
    }

    static AstExpr.Fn unwrapFunctionLiteral(AstExpr expr) {
        return unwrapSingleExprBlocks(expr) instanceof AstExpr.Fn literal ? literal : null;
    }

    boolean isGenericFunctionSelector(AstExpr expr) {
        if (expr instanceof AstExpr.Ident id) {
            Object resolved =
                    TypeChecker.resolveName(id, id.name(), checker.facts.occurrenceScopes.get(id));
            if (resolved instanceof AstExpr.Def def) {
                if (!def.typeParams().isEmpty()) {
                    return true;
                }
                AstExpr.Fn lit = unwrapFunctionLiteral(def.value());
                if (lit != null && !lit.typeParams().isEmpty()) {
                    return true;
                }
            }
            if (resolved instanceof AstNode decl) {
                Type declType = checker.annotator.declaredType(decl);
                return declType instanceof FunctionType fn && !fn.typeParameters().isEmpty();
            }
            return false;
        }
        if (expr instanceof AstExpr.Select sel
                && (sel.target() instanceof AstExpr.Ident
                        || sel.target() instanceof AstExpr.Select)) {
            Type t = checker.typer.selectUninstantiated(sel);
            return t instanceof FunctionType fn && !fn.typeParameters().isEmpty();
        }
        return false;
    }

    /** A function's value, its last statement, must match its annotated result. */
    void checkResult(AstExpr.Fn function) {
        if (function.returnType() == null) {
            return;
        }
        List<DimConstraint> dimCons = checker.annotator.dimConstraintsOf(function);
        if (!dimCons.isEmpty()) {
            checker.dimConstraintStack.push(dimCons);
        }
        try {
            QualType qt =
                    checker.annotator.qualAnnotation(
                            function.returnType(),
                            checker.scopeOf(function),
                            Capability.Position.RETURN);
            Type expected = checker.pathDims.instantiateBodyParams(function, qt.type());
            boolean borrow = qt.capability() == Capability.CONST_BORROWED;
            List<AstExpr> statements = function.body().expressions();
            if (isExplicitVoidReturn(function)) {
                // BIP077-D5: explicit `: void` functions implicitly discard their trailing
                // expression value (while still type-checking it in statement position).
                if (!statements.isEmpty()) {
                    checker.synth(statements.getLast(), TypeChecker.Role.STATEMENT);
                }
            } else if (statements.isEmpty()) {
                if (borrow) {
                    subsumesBorrow(function.body(), null, Type.NULL, expected);
                } else {
                    subsumes(function.body(), null, Type.NULL, expected);
                }
            } else {
                AstExpr last = statements.getLast();
                if (borrow) {
                    subsumesBorrow(last, function.body(), checker.synth(last), expected);
                } else {
                    subsumes(last, function.body(), checker.synth(last), expected);
                }
            }
        } finally {
            if (!dimCons.isEmpty()) {
                checker.dimConstraintStack.pop();
            }
        }
    }

    void subsumes(AstNode site, Type actual, Type expected) {
        subsumes(site, site, actual, expected);
    }

    void subsumes(AstNode errorSite, AstNode widenSite, Type actual, Type expected) {
        Type effActual =
                StaticScalarBounds.refineForTarget(checker, errorSite, actual, expected, false);
        if (effActual != Type.ERROR
                && expected != Type.ERROR
                && !checker.algebra.assignable(effActual, expected)) {
            reportTypeMismatch(actual, expected, errorSite);
        }
        coerce(widenSite, effActual, expected);
    }

    void subsumesBorrow(AstNode site, Type actual, Type expected) {
        subsumesBorrow(site, site, actual, expected);
    }

    void subsumesBorrow(AstNode errorSite, AstNode widenSite, Type actual, Type expected) {
        Type effActual =
                StaticScalarBounds.refineForTarget(checker, errorSite, actual, expected, true);
        if (effActual != Type.ERROR
                && expected != Type.ERROR
                && !checker.algebra.borrowAssignable(effActual, expected)) {
            reportTypeMismatch(actual, expected, errorSite);
        }
        coerce(widenSite, effActual, expected);
    }

    /**
     * The one coercion point: records that the value {@code site} produces is widened numerically
     * along {@code byte < short < int < long < float < double} where {@code target} is expected.
     */
    void coerce(AstNode site, Type actual, Type target) {
        int targetRank = checker.algebra.wideningRank(actual, target);
        if (site != null && targetRank >= 0) {
            checker.walk.widened.merge(site, targetRank, Math::max);
            NumericAndBitwiseBugChecker.checkIntToLongWidening(checker, site, actual, target);
        }
        if (site != null && actual instanceof Type.Overloaded ov && target != null) {
            Type targetBase = Type.withoutNull(target);
            int idx = -1;
            if (targetBase instanceof FunctionType targetFn) {
                idx =
                        OverloadSolver.selectAlternativeForFunction(
                                checker.algebra, ov, targetFn, checker.checkingEffects);
            } else if (JavaTypeBridge.resolveJavaSam(targetBase)
                    instanceof JavaTypeBridge.JavaSamResolution.Valid valid) {
                idx = OverloadSolver.selectAlternativeForSam(checker.algebra, ov, valid.samType());
            }
            if (idx >= 0) {
                FunctionType chosen = ov.alternatives().get(idx);
                AstNode exprSite =
                        site instanceof AstExpr.Def def && def.value() != null
                                ? def.value()
                                : site instanceof AstExpr.Assign assign && assign.value() != null
                                        ? assign.value()
                                        : site instanceof AstExpr.Return ret && ret.value() != null
                                                ? ret.value()
                                                : site;
                boolean exactSet = isExactOverloadSetExpr(exprSite);
                checker.walk.overloadSelections.put(
                        exprSite,
                        new LoweringTargets.OverloadSelection(
                                idx, OverloadSolver.signatureKey(chosen), exactSet));
            }
        }
        coerceSam(site, actual, target);
        coerceTensor(site, actual, target);
    }

    void coerceTensor(AstNode site, Type actual, Type target) {
        if (site == null) {
            return;
        }
        Type.Tensor targetTensor = tensorCoercionTarget(actual, target);
        if (targetTensor == null) {
            return;
        }
        AstNode exprSite =
                site instanceof AstExpr.Def def && def.value() != null
                        ? def.value()
                        : site instanceof AstExpr.Assign assign && assign.value() != null
                                ? assign.value()
                                : site instanceof AstExpr.Return ret && ret.value() != null
                                        ? ret.value()
                                        : site;
        checker.walk.tensorCoercions.put(exprSite, targetTensor);
    }

    /**
     * The tensor type an {@code array} or {@code slice} value of type {@code actual} converts to
     * when it flows into {@code target}, or null when no conversion applies.
     */
    Type.Tensor tensorCoercionTarget(Type actual, Type target) {
        if (actual == null || target == null || actual == Type.ERROR || target == Type.ERROR) {
            return null;
        }
        if (!(Type.withoutNull(target) instanceof Type.Tensor targetTensor)) {
            return null;
        }
        for (Type m : TypeAlgebra.alternatives(actual)) {
            if (m instanceof Type.Array || m instanceof Type.Slice) {
                return checker.algebra.assignable(actual, target) ? targetTensor : null;
            }
        }
        return null;
    }

    void coerceSam(AstNode site, Type actual, Type target) {
        if (site == null || !TypeAlgebra.mayContainBabbleCallable(actual)) {
            return;
        }
        JavaTypeBridge.JavaSamResolution.Valid valid = resolveSamTargetForFlow(actual, target);
        if (valid != null) {
            checker.walk.samTargets.put(site, valid.toTarget());
        }
    }

    private static List<Type> callableAlternatives(Type type) {
        List<Type> result = new ArrayList<>();
        for (Type alt : TypeAlgebra.alternatives(type)) {
            if (TypeAlgebra.isCallable(alt) || alt == Type.ANY) {
                result.add(alt);
            }
        }
        return result;
    }

    JavaTypeBridge.JavaSamResolution.Valid resolveSamTargetForFlow(Type actual, Type target) {
        if (target == null || target == Type.ERROR || target == Type.NOTHING) {
            return null;
        }
        JavaTypeBridge.JavaSamResolution direct = JavaTypeBridge.resolveJavaSam(target);
        if (direct instanceof JavaTypeBridge.JavaSamResolution.Valid valid) {
            return valid;
        }
        if (Type.withoutNull(target) instanceof Type.Union u) {
            List<Type> callableAlts = callableAlternatives(actual);
            if (callableAlts.isEmpty()) {
                return null;
            }
            for (Type member : u.members()) {
                Type mb = Type.withoutNull(member);
                if (mb instanceof FunctionType || mb instanceof Type.Overloaded || mb == Type.ANY) {
                    for (Type c : callableAlts) {
                        if (checker.algebra.assignable(c, member)) {
                            return null;
                        }
                    }
                }
            }
            JavaTypeBridge.JavaSamResolution.Valid match = null;
            for (Type member : u.members()) {
                if (JavaTypeBridge.resolveJavaSam(member)
                        instanceof JavaTypeBridge.JavaSamResolution.Valid v) {
                    boolean matchesAny = false;
                    for (Type c : callableAlts) {
                        if (c == Type.ANY || checker.algebra.assignable(c, member)) {
                            matchesAny = true;
                            break;
                        }
                    }
                    if (matchesAny) {
                        if (match != null && !match.equals(v)) {
                            return null;
                        }
                        match = v;
                    }
                }
            }
            return match;
        }
        return null;
    }

    JavaTypeBridge.JavaSamResolution.Valid resolveSamTargetForAs(Type source, Type target) {
        if (target == null
                || target == Type.ERROR
                || target == Type.NOTHING
                || !TypeAlgebra.mayContainBabbleCallable(source)) {
            return null;
        }
        JavaTypeBridge.JavaSamResolution direct = JavaTypeBridge.resolveJavaSam(target);
        if (direct instanceof JavaTypeBridge.JavaSamResolution.Valid valid) {
            return valid;
        }
        if (Type.withoutNull(target) instanceof Type.Union u) {
            for (Type member : u.members()) {
                if (Type.withoutNull(member) == Type.ANY) {
                    return null;
                }
            }
            List<Type> callableAlts = callableAlternatives(source);
            if (callableAlts.isEmpty()) {
                return null;
            }
            JavaTypeBridge.JavaSamResolution.Valid match = null;
            for (Type member : u.members()) {
                if (JavaTypeBridge.resolveJavaSam(member)
                        instanceof JavaTypeBridge.JavaSamResolution.Valid v) {
                    boolean matchesAny = false;
                    for (Type c : callableAlts) {
                        if (c == Type.ANY || checker.algebra.assignable(c, member)) {
                            matchesAny = true;
                            break;
                        }
                    }
                    if (matchesAny) {
                        if (match != null && !match.equals(v)) {
                            return null;
                        }
                        match = v;
                    }
                }
            }
            return match;
        }
        return null;
    }

    boolean demoteSamMemberFields() {
        boolean demotedAny = false;
        for (TypeNode node : checker.pass.types) {
            if (node.ctx == null || !checker.inFile(node.ctx)) {
                continue;
            }
            boolean nodeDemoted = false;
            if (!node.isInterface()) {
                for (TypeNode.Member member : node.members.values()) {
                    if (maybeDemoteSamMember(node, member, false)) {
                        demotedAny = true;
                        nodeDemoted = true;
                    }
                }
            }
            for (TypeNode.Member member : node.statics.values()) {
                if (maybeDemoteSamMember(node, member, true)) {
                    demotedAny = true;
                    nodeDemoted = true;
                }
            }
            if (nodeDemoted) {
                checker.pass.analysis.hierarchy().setShape(node.ctx, node.shape());
            }
        }
        return demotedAny;
    }

    private boolean maybeDemoteSamMember(TypeNode owner, TypeNode.Member member, boolean isStatic) {
        if (!member.isMethod()
                || !(member.declaration instanceof AstExpr.Def def)
                || def.typeAnnotation() == null) {
            return false;
        }
        Type declared = checker.annotator.declaredType(def);
        if (!isSamAdapterFieldType(declared)) {
            return false;
        }
        demoteMemberToField(owner, member, def, isStatic);
        return true;
    }

    private boolean isSamAdapterFieldType(Type declared) {
        if (declared == null || declared == Type.ERROR || declared == Type.NOTHING) {
            return false;
        }
        JavaTypeBridge.JavaSamResolution res = JavaTypeBridge.resolveJavaSam(declared);
        if (res instanceof JavaTypeBridge.JavaSamResolution.Valid
                || res instanceof JavaTypeBridge.JavaSamResolution.NotFunctional) {
            return true;
        }
        if (Type.withoutNull(declared) instanceof Type.Union u) {
            boolean hasSam = false;
            for (Type member : u.members()) {
                Type mb = Type.withoutNull(member);
                if (mb instanceof FunctionType || mb instanceof Type.Overloaded || mb == Type.ANY) {
                    return false;
                }
                if (JavaTypeBridge.resolveJavaSam(member)
                        instanceof JavaTypeBridge.JavaSamResolution.Valid) {
                    hasSam = true;
                }
            }
            return hasSam;
        }
        return false;
    }

    void demoteMemberToField(
            TypeNode owner, TypeNode.Member member, AstExpr.Def def, boolean isStatic) {
        List<AstExpr.Fn> lits = new ArrayList<>();
        if (member.function != null) {
            lits.add(member.function);
        }
        lits.addAll(member.overloadFunctions);
        for (AstExpr.Fn lit : lits) {
            ScopeNode fnScope = checker.scopeOf(lit);
            if (fnScope != null) {
                fnScope.memberOf = null;
                fnScope.staticMethod = false;
                for (BlockScopes.PendingSuper pending : checker.pass.supers) {
                    if (isScopeInside(pending.scope(), fnScope)) {
                        SourceSpan sp = pending.ctx().span();
                        checker.diagSink.demoteDiagnostics.add(
                                new AnalysisDiagnostic(
                                        sp.line(),
                                        sp.hasColumn() ? sp.column() : 1,
                                        "super outside of a method"));
                    }
                }
            }
        }
        member.demoteSamField();
        if (!isStatic) {
            Set<Class<?>> javaParents = new LinkedHashSet<>();
            collectJavaParents(
                    owner, javaParents, Collections.newSetFromMap(new IdentityHashMap<>()));
            for (Class<?> jc : javaParents) {
                for (Method m : JavaTypes.abstractMethods(jc)) {
                    if (m.getName().equals(member.name)
                            && !hasBabbleDefault(
                                    owner,
                                    member.name,
                                    Collections.newSetFromMap(new IdentityHashMap<>()))) {
                        SourceSpan sp = owner.ctx != null ? owner.ctx.span() : def.span();
                        int line = sp.line();
                        int col = owner.ctx != null && sp.hasColumn() ? sp.column() : 1;
                        checker.diagSink.demoteDiagnostics.add(
                                new AnalysisDiagnostic(
                                        line,
                                        col,
                                        owner.name
                                                + " does not implement "
                                                + jc.getName()
                                                + "."
                                                + member.name));
                        break;
                    }
                }
            }
        }
    }

    private static boolean isScopeInside(ScopeNode inner, ScopeNode target) {
        for (ScopeNode s = inner; s != null; s = s.parent) {
            if (s == target) {
                return true;
            }
            if (s.kind == ScopeNode.Kind.CLASS_BODY
                    || s.kind == ScopeNode.Kind.INTERFACE_BODY
                    || s.kind == ScopeNode.Kind.STATIC_BODY) {
                return false;
            }
        }
        return false;
    }

    private static void collectJavaParents(TypeNode node, Set<Class<?>> out, Set<TypeNode> seen) {
        if (!seen.add(node)) {
            return;
        }
        for (Object parent : node.parents) {
            if (parent instanceof Class<?> jc) {
                out.add(jc);
            } else if (parent instanceof TypeNode pn) {
                collectJavaParents(pn, out, seen);
            }
        }
    }

    private static boolean hasBabbleDefault(TypeNode owner, String memberName, Set<TypeNode> seen) {
        for (Object parent : owner.parents) {
            if (parent instanceof TypeNode pn && seen.add(pn)) {
                if (pn.defaults != null && pn.defaults.containsKey(memberName)) {
                    return true;
                }
                if (hasBabbleDefault(pn, memberName, seen)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Whether {@code expr} is statically known to evaluate to the exact overload set of its static
     * type (rather than a wider runtime set passed through a set-typed parameter or interface
     * member).
     */
    boolean isExactOverloadSetExpr(AstNode expr) {
        return isExactOverloadSetExpr(expr, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private boolean isExactOverloadSetExpr(AstNode node, Set<AstNode> seen) {
        if (!(node instanceof AstExpr expr)) {
            return false;
        }
        expr = unwrapSingleExprBlocks(expr);
        if (expr instanceof AstExpr.Overload) {
            return true;
        }
        if (expr instanceof AstExpr.Ident id) {
            ScopeNode scope = checker.facts.occurrenceScopes.get(id);
            Object resolved = scope != null ? TypeChecker.resolveName(id, id.name(), scope) : null;
            if (resolved instanceof AstExpr.Def def
                    && !def.isVar()
                    && def.typeAnnotation() == null
                    && seen.add(def)) {
                return isExactOverloadSetExpr(def.value(), seen);
            }
            return false;
        }
        if (expr instanceof AstExpr.Select sel) {
            Type recv = checker.walk.types.get(sel.target());
            String memberName = sel.member();
            if (recv instanceof Type.Module mod) {
                return mod.module().isExactOverloadExport(memberName);
            }
            TypeNode.Member member = null;
            if (recv instanceof InstanceType inst && !inst.descriptor().isInterface()) {
                TypeNode tn = checker.pass.typeNode(inst.descriptor());
                if (tn == null) {
                    TypeDescriptor.Member dm = inst.descriptor().members.get(memberName);
                    return dm != null && dm.exactOverload;
                }
                member = tn.members.get(memberName);
            } else if (recv instanceof Type.ClassValue cv) {
                TypeNode tn = checker.pass.typeNode(cv.descriptor());
                if (tn == null) {
                    TypeDescriptor.Member dm = cv.descriptor().statics.get(memberName);
                    return dm != null && dm.exactOverload;
                }
                member = tn.statics.get(memberName);
            }
            if (member != null && member.declaration instanceof AstExpr.Def def) {
                return def.typeAnnotation() == null
                        && seen.add(def)
                        && isExactOverloadSetExpr(def.value(), seen);
            }
        }
        return false;
    }

    /**
     * Resolves the flattened list of local {@link AstExpr.Fn} alternatives for an immutable local
     * overload set expression (entries may be {@code null} for non-literal or imported
     * alternatives), or {@code null} if {@code expr} is not a known local overload set.
     */
    List<AstExpr.Fn> resolveOverloadLiterals(AstExpr expr) {
        return resolveOverloadLiterals(expr, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private List<AstExpr.Fn> resolveOverloadLiterals(AstExpr expr, Set<AstNode> seen) {
        expr = unwrapSingleExprBlocks(expr);
        if (expr instanceof AstExpr.Overload ov) {
            return checker.walk.overloadAltLiterals.get(ov);
        }
        if (expr instanceof AstExpr.Ident id) {
            ScopeNode scope = checker.facts.occurrenceScopes.get(id);
            Object resolved = scope != null ? TypeChecker.resolveName(id, id.name(), scope) : null;
            if (resolved instanceof AstExpr.Def def
                    && !def.isVar()
                    && def.typeAnnotation() == null
                    && checker.inFile(def)
                    && seen.add(def)) {
                return resolveOverloadLiterals(def.value(), seen);
            }
            return null;
        }
        if (expr instanceof AstExpr.Select sel) {
            Type recv = checker.walk.types.get(sel.target());
            String memberName = sel.member();
            TypeNode.Member member = null;
            if (recv instanceof InstanceType inst && !inst.descriptor().isInterface()) {
                TypeNode tn = checker.pass.typeNode(inst.descriptor());
                member = tn != null ? tn.members.get(memberName) : null;
            } else if (recv instanceof Type.ClassValue cv) {
                TypeNode tn = checker.pass.typeNode(cv.descriptor());
                member = tn != null ? tn.statics.get(memberName) : null;
            }
            if (member != null
                    && member.declaration instanceof AstExpr.Def def
                    && def.typeAnnotation() == null
                    && checker.inFile(def)
                    && seen.add(def)) {
                return resolveOverloadLiterals(def.value(), seen);
            }
        }
        return null;
    }

    /**
     * A value flowing into an unannotated def or member: recorded in its slot, and coerced to the
     * slot's type.
     */
    void flowInto(
            AstNode declaration, boolean member, Type value, AstNode errorSite, AstNode widenSite) {
        if (member) {
            recordInferredMember(declaration, value, errorSite);
        } else {
            recordInferredDef(declaration, value, errorSite);
        }
        Type inferred =
                checker.slots.inferredType(
                        member ? SlotInference.MEMBERS : SlotInference.DEFS, declaration);
        if (inferred != null) {
            coerce(widenSite, value, inferred);
        }
    }

    void reportTypeMismatch(Type actual, Type expected, AstNode at) {
        if (actual instanceof Type.Tensor got && expected instanceof Type.Tensor exp) {
            checker.warn(
                    TensorCallSolver.mismatchMessage(got, exp, checker.activeDimConstraints()), at);
            return;
        }
        if (TypeAlgebra.isCallable(actual)
                && JavaTypeBridge.resolveJavaSam(expected)
                        instanceof JavaTypeBridge.JavaSamResolution.NotFunctional nf) {
            checker.warn("Not a functional interface: " + nf.intersection(), at);
        } else if (actual instanceof FunctionType aFn
                && expected instanceof FunctionType eFn
                && (checker.algebra.assignableIgnoringEffects(aFn, eFn)
                        || !eFn.typeParameters().isEmpty()
                        || !aFn.typeParameters().isEmpty())) {
            checker.warn(
                    "Type error: expected "
                            + eFn.describeAgainst(eFn)
                            + ", got "
                            + aFn.describeAgainst(eFn),
                    at);
        } else if (TypeDisplay.isParameterizedType(expected)
                && TypeDisplay.isParameterizedType(actual)
                && (TypeDisplay.hasNonDefaultTypeArgCapability(expected)
                        || TypeDisplay.hasNonDefaultTypeArgCapability(actual))) {
            checker.warn(
                    "Type error: expected "
                            + TypeDisplay.formatWithExplicitCapabilities(
                                    expected, checker::isDeeplyImmutable)
                            + ", got "
                            + TypeDisplay.formatWithExplicitCapabilities(
                                    actual, checker::isDeeplyImmutable),
                    at);
        } else {
            checker.warn("Type error: expected " + expected + ", got " + actual, at);
        }
    }

    /**
     * The type of {@code this}: the class or interface whose body or method it is in, or the class
     * value in a static block.
     */
    Type thisType(ScopeNode scope) {
        ScopeNode thisScope = BlockScopes.thisScope(scope);
        if (thisScope == null) {
            return Type.ERROR;
        }
        if (thisScope.kind == ScopeNode.Kind.STATIC_BODY) {
            return new Type.ClassValue(thisScope.type.descriptor);
        }
        List<TypeVar> vars = checker.annotator.typeVarsOf(thisScope.type);
        return vars.isEmpty()
                ? new InstanceType(thisScope.type.descriptor)
                : new InstanceType(thisScope.type.descriptor, List.copyOf(vars));
    }

    void recordInferredDef(AstNode decl, Type valueType, AstNode at) {
        // BIP047-D10 & BIP108-D5: zero-friction widening on unannotated `var` / reassigned
        // bindings.
        Type slotValue =
                (ScopeAnalysis.isVar(decl) || checker.isReassigned(decl))
                        ? DimRefinementAlgebra.stripRefinementsForMutableVar(
                                Type.unrefined(valueType))
                        : valueType;
        checker.slots.contribute(SlotInference.DEFS, decl, slotValue, at);
    }

    void recordInferredMember(AstNode decl, Type valueType, AstNode at) {
        Type slotValue =
                (ScopeAnalysis.isVar(decl) || checker.isReassigned(decl))
                        ? DimRefinementAlgebra.stripRefinementsForMutableVar(
                                Type.unrefined(valueType))
                        : valueType;
        checker.slots.contribute(SlotInference.MEMBERS, decl, slotValue, at);
    }

    void recordInferredParam(AstNode decl, Type valueType, AstNode at) {
        valueType = DimRefinementAlgebra.stripRefinementsForMutableVar(Type.unrefined(valueType));
        if (Type.isUnresolved(valueType) || containsUnresolved(valueType)) {
            return;
        }
        if (hasForeignTypeVar(valueType, decl)) {
            Type currentInferred = checker.slots.inferredType(SlotInference.PARAMS, decl);
            if (currentInferred != null) {
                subsumes(at, null, valueType, currentInferred);
            }
            return;
        }
        checker.slots.contribute(SlotInference.PARAMS, decl, valueType, at);
    }

    private static boolean containsUnresolved(Type type) {
        return type == null
                || Type.anyMatch(
                        type,
                        t ->
                                Type.isUnresolved(t)
                                        || (t instanceof TypeVar tv && tv.owner() == null));
    }

    private boolean hasForeignTypeVar(Type type, AstNode decl) {
        return type != null
                && Type.anyMatch(type, t -> t instanceof TypeVar tv && !isTypeVarInScope(tv, decl));
    }

    private boolean isTypeVarInScope(TypeVar tv, AstNode decl) {
        if (tv.owner() == null) {
            return false;
        }
        for (AstNode p = decl; p != null; p = checker.parent(p)) {
            if (p instanceof AstExpr.Def def && checker.annotator.symbolOf(def) == tv.owner()) {
                return true;
            }
            if (checker.parent(p) instanceof AstExpr.ClassDef cls && cls.staticBody() == p) {
                AstExpr.Def owningDef = checker.owningDefExpr(cls);
                if (owningDef != null && checker.annotator.symbolOf(owningDef) == tv.owner()) {
                    return false;
                }
            }
        }
        return false;
    }

    private static AstExpr.ClassDef unwrapClassExpression(AstExpr expr) {
        return unwrapSingleExprBlocks(expr) instanceof AstExpr.ClassDef cls ? cls : null;
    }

    void checkSelectorEscape(AstExpr ctx, Type result, TypeChecker.Role role) {
        boolean callee = role.isCallee();
        boolean classSafe = role.isClassSafe();
        if (!callee || !classSafe) {
            for (Type member : Type.membersOf(result)) {
                if (member instanceof FunctionType fn) {
                    AstExpr.Fn lit = checker.walk.functionLiterals.get(fn);
                    if (lit != null && checker.inFile(lit) && !callee) {
                        checker.walk.nextEscapingTargets.add(lit);
                    }
                } else if (member instanceof Type.ClassValue cv && !classSafe) {
                    TypeNode tn = checker.pass.typeNode(cv.descriptor());
                    if (tn != null
                            && tn.ctx instanceof AstExpr.ClassDef cls
                            && checker.inFile(cls)) {
                        checker.walk.nextEscapingTargets.add(cls);
                    }
                }
            }
            if (result == Type.ERROR && ctx instanceof AstExpr.Ident id) {
                Object resolved =
                        TypeChecker.resolveName(
                                id, id.name(), checker.facts.occurrenceScopes.get(id));
                if (resolved instanceof AstExpr.Def def && checker.inFile(def)) {
                    AstExpr.Fn lit = unwrapFunctionLiteral(def.value());
                    if (lit != null && !callee) {
                        checker.walk.nextEscapingTargets.add(lit);
                    }
                    AstExpr.ClassDef cls = unwrapClassExpression(def.value());
                    if (cls != null && !classSafe) {
                        checker.walk.nextEscapingTargets.add(cls);
                    }
                }
            }
        }
    }
}
