package org.babblelang.analysis;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.tree.ParseTree;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.parser.BabbleParser;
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

    boolean isExported(BabbleParser.DefExpressionContext def) {
        return def != null && checker.inFile(def) && def.EXPORT() != null;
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

    boolean isInferrableCallable(ParserRuleContext owner) {
        if (owner == null
                || !checker.inFile(owner)
                || checker.slots.escapingTargets.contains(owner)) {
            return false;
        }
        if (owner instanceof BabbleParser.InitExpressionContext initCtx) {
            ScopeNode initScope = checker.scopeOf(initCtx);
            if (initScope != null
                    && initScope.type != null
                    && initScope.type.constructors.size() == 1
                    && initScope.type.ctx instanceof BabbleParser.ClassExpressionContext cls) {
                return isInferrableCallable(cls);
            }
            return false;
        }
        if (owner instanceof BabbleParser.ClassExpressionContext cls) {
            TypeNode node = checker.pass.typeNodes.get(cls);
            if (node == null || checker.facts.exportedTypeNodes.contains(node)) {
                return false;
            }
            BabbleParser.DefExpressionContext def = TypeChecker.owningDefExpr(cls);
            return def != null && !ScopeAnalysis.isVar(def) && !isExported(def);
        }
        if (owner instanceof BabbleParser.FunctionLiteralContext fn) {
            ScopeNode fnScope = checker.scopeOf(fn);
            if (fnScope.memberOf != null) {
                if (fnScope.memberOf.isInterface()) {
                    return false;
                }
                if (!(ScopeAnalysis.parent(fn) instanceof BabbleParser.DefExpressionContext def
                        && ScopeAnalysis.isDefValue(def, fn))) {
                    return false;
                }
                String memberName = def.name.getText();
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
            BabbleParser.DefExpressionContext def = TypeChecker.owningDefExpr(fn);
            return def != null && !ScopeAnalysis.isVar(def) && !isExported(def);
        }
        return false;
    }

    List<Type.Parameter> functionParameters(BabbleParser.FunctionLiteralContext literal) {
        ScopeNode scope = checker.scopeOf(literal);
        CallableSummary summary = checker.visibleSummaryOf(literal);
        if (checker.effectModifiers != null && checker.checkingEffects && checker.inFile(literal)) {
            checker.effectModifiers.parseFunctionPrefix(literal, true);
        }
        boolean untyped =
                checker.effectModifiers != null
                        && checker.effectModifiers.isCompletelyUntyped(literal);
        List<BabbleParser.FnParamContext> decls = literal.fnParameters().fnParam();
        int kwStart = ScopeAnalysis.keywordOnlyStart(literal.fnParameters());
        List<Type.Parameter> result = new ArrayList<>(decls.size());
        for (int i = 0; i < decls.size(); i++) {
            BabbleParser.FnParamContext parameter = decls.get(i);
            boolean hasRest = ScopeAnalysis.isParamRest(parameter);
            boolean packRest = false;
            boolean rest = hasRest;
            Type type;
            org.babblelang.analysis.model.Capability cap;
            if (!hasRest && parameter.type() != null) {
                org.babblelang.analysis.model.QualType qt =
                        checker.annotator.qualAnnotation(
                                parameter.type(),
                                scope,
                                org.babblelang.analysis.model.Capability.Position.PARAM);
                type = qt.type();
                cap = qt.capability();
                checker.walk.declaredCapabilities.put(parameter, cap);
            } else {
                type =
                        hasRest
                                ? restElementType(parameter, scope)
                                : checker.parameterType(parameter, scope);
                if (hasRest && type instanceof Type.TypeVar tv && tv.isVariadic()) {
                    packRest =
                            TupleTypeAnnotations.isPackRestParam(
                                    checker.annotator,
                                    tv,
                                    parameter.rest,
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
                cap =
                        org.babblelang.analysis.model.Capability.of(
                                mut
                                        ? org.babblelang.analysis.model.Capability.Mutability.MUT
                                        : org.babblelang.analysis.model.Capability.Mutability.CONST,
                                unique
                                        ? org.babblelang.analysis.model.Capability.Ownership.UNIQUE
                                        : borrow
                                                ? org.babblelang.analysis.model.Capability.Ownership
                                                        .BORROWED
                                                : org.babblelang.analysis.model.Capability.Ownership
                                                        .SHARED);
            }
            if (summary != null && parameter.type() == null && i < summary.mutParams().length) {
                boolean mut = summary.mutParams()[i];
                boolean borrow = summary.borrowParams()[i];
                boolean unique = summary.uniqueParams()[i];
                cap =
                        org.babblelang.analysis.model.Capability.of(
                                mut
                                        ? org.babblelang.analysis.model.Capability.Mutability.MUT
                                        : org.babblelang.analysis.model.Capability.Mutability.CONST,
                                unique
                                        ? org.babblelang.analysis.model.Capability.Ownership.UNIQUE
                                        : borrow
                                                ? org.babblelang.analysis.model.Capability.Ownership
                                                        .BORROWED
                                                : org.babblelang.analysis.model.Capability.Ownership
                                                        .SHARED);
            }
            if (packRest && parameter.type() != null) {
                checker.pass.analysis.calls().markPackRest(literal, i);
                org.babblelang.analysis.model.QualType qt =
                        checker.annotator.qualAnnotation(
                                parameter.type(),
                                scope,
                                org.babblelang.analysis.model.Capability.Position.PARAM);
                cap = qt.capability();
                checker.walk.declaredCapabilities.put(parameter, cap);
            }
            String paramName = parameter.ident().getText();
            if (parameter.VAR() == null) {
                checker.pathDims.bindDepFnParam(i, paramName, type, parameter);
            }
            result.add(
                    new Type.Parameter(
                            paramName,
                            type,
                            parameter.defaultValue != null,
                            i >= kwStart,
                            rest,
                            packRest,
                            cap));
        }
        return result;
    }

    Type restElementType(BabbleParser.FnParamContext parameter, ScopeNode scope) {
        Type elem = checker.annotator.annotation(parameter.type(), scope);
        if (elem != Type.ERROR
                && !(elem instanceof Type.TypeVar tv && tv.isVariadic())
                && ScopeAnalysis.isParamRestNullable(parameter)) {
            elem = Type.nullable(elem);
        }
        return elem;
    }

    void typeDefaultValues(BabbleParser.FunctionLiteralContext literal) {
        ScopeNode scope = checker.scopeOf(literal);
        for (BabbleParser.FnParamContext parameter : literal.fnParameters().fnParam()) {
            if (parameter.defaultValue != null) {
                Type expected =
                        parameter.type() != null
                                ? checker.annotator.annotation(parameter.type(), scope)
                                : checker.walk.declarationTypes.get(parameter);
                if (!checker.walk.types.containsKey(parameter.defaultValue)) {
                    Type actual = checker.check(parameter.defaultValue, expected);
                    if (expected != null && expected != Type.ERROR) {
                        subsumes(parameter.defaultValue, null, actual, expected);
                        coerceSam(parameter.defaultValue, actual, expected);
                    }
                } else if (expected != null && expected != Type.ERROR) {
                    Type actual = checker.walk.types.get(parameter.defaultValue);
                    subsumes(parameter.defaultValue, null, actual, expected);
                    coerceSam(parameter.defaultValue, actual, expected);
                }
            }
        }
    }

    void applyContextualType(BabbleParser.FunctionLiteralContext literal, Type expected) {
        if (expected == null
                && ScopeAnalysis.parent(literal) instanceof BabbleParser.DefExpressionContext def
                && ScopeAnalysis.isDefValue(def, literal)
                && def.type() != null) {
            expected = checker.annotator.declaredType(def);
        }
        if (expected == null) {
            return;
        }
        Type base = Type.withoutNull(expected);
        List<Type> expectedParamTypes = null;
        Type expectedResult = null;
        if (base instanceof Type.Function fn) {
            expectedParamTypes = fn.parameters().stream().map(Type.Parameter::type).toList();
            expectedResult = fn.result();
        } else if (JavaTypeBridge.resolveJavaSam(base)
                instanceof JavaTypeBridge.JavaSamResolution.Valid valid) {
            Type.Function sam =
                    JavaTypeBridge.samFunctionType(valid.samType(), checker.effectChecker);
            if (sam != null) {
                expectedParamTypes = sam.parameters().stream().map(Type.Parameter::type).toList();
                expectedResult = sam.result();
            }
        }
        if (expectedParamTypes == null) {
            return;
        }
        List<BabbleParser.FnParamContext> params = literal.fnParameters().fnParam();
        int required = 0;
        boolean hasRest = false;
        for (BabbleParser.FnParamContext param : params) {
            if (param.rest != null) {
                hasRest = true;
            } else if (param.defaultValue == null) {
                required++;
            }
        }
        boolean appliedAny = false;
        if (required <= expectedParamTypes.size()
                && (hasRest || params.size() >= expectedParamTypes.size())) {
            int limit = Math.min(params.size(), expectedParamTypes.size());
            for (int i = 0; i < limit; i++) {
                BabbleParser.FnParamContext param = params.get(i);
                if (param.rest != null) {
                    break;
                }
                if (param.type() == null && !checker.walk.declarationTypes.containsKey(param)) {
                    Type paramType = expectedParamTypes.get(i);
                    if (paramType != null
                            && paramType != Type.ERROR
                            && !Type.hasSyntheticTypeVar(paramType)) {
                        checker.walk.declarationTypes.put(param, paramType);
                        appliedAny = true;
                    }
                }
            }
        }
        if (literal.type() == null
                && expectedResult != null
                && expectedResult != Type.NULL
                && !TypeChecker.isUnresolved(expectedResult)
                && !Type.hasSyntheticTypeVar(expectedResult)) {
            checker.walk.contextualReturnTypes.putIfAbsent(literal, expectedResult);
            appliedAny = true;
        }
        if (appliedAny
                && base instanceof Type.Function fn
                && !fn.typeParameters().isEmpty()
                && literal.typeParameters() == null
                && checker.annotator.typeVarsOf(TypeChecker.owningDef(literal)).isEmpty()) {
            checker.walk.contextualTypeParams.putIfAbsent(literal, fn.typeParameters());
        }
    }

    /**
     * Whether {@code fn} declares an explicit bare {@code : void} return type ({@code BIP077-D5}).
     * Distinguished from explicit {@code : null} so {@code fn (): void -> (...)} implicitly
     * discards its trailing body value while {@code fn (): null -> (1)} remains a type error.
     */
    public static boolean isExplicitVoidReturn(BabbleParser.FunctionLiteralContext fn) {
        if (fn == null || fn.type() == null) {
            return false;
        }
        return isBareVoidType(fn.type());
    }

    private static boolean isBareVoidType(BabbleParser.TypeContext type) {
        if (type == null || type.capPrefix() != null) {
            return false;
        }
        BabbleParser.UnionTypeContext union = type.unionType();
        if (union == null || union.intersectionType().size() != 1) {
            return false;
        }
        BabbleParser.IntersectionTypeContext inter = union.intersectionType(0);
        if (inter.nullableType().size() != 1) {
            return false;
        }
        BabbleParser.NullableTypeContext nullable = inter.nullableType(0);
        while (nullable instanceof BabbleParser.ParenTypeContext pt) {
            if (pt.nullMod != null) {
                return false;
            }
            return isBareVoidType(pt.type());
        }
        if (nullable instanceof BabbleParser.NonParenTypeContext npt
                && npt.nonParenNullableType() instanceof BabbleParser.NonParenSimpleContext nps) {
            BabbleParser.SimpleTypeContext st = nps.simpleType();
            return st.nullMod == null
                    && st.OF() == null
                    && st.typeName() != null
                    && st.typeName().VOID() != null;
        }
        return false;
    }

    Type expectedReturnType(BabbleParser.FunctionLiteralContext function) {
        if (function.type() != null) {
            Type raw =
                    checker.annotator
                            .qualAnnotation(
                                    function.type(),
                                    checker.scopeOf(function),
                                    org.babblelang.analysis.model.Capability.Position.RETURN)
                            .type();
            return checker.pathDims.instantiateBodyParams(function, raw);
        }
        return checker.walk.contextualReturnTypes.get(function);
    }

    /**
     * The inferred result of an unannotated function. A self-recursive function reads its own
     * result from its result cell, NOTHING at first: while the checker.slots converge, each
     * evaluation records the result it finds, waking the unit until the result is stable, and the
     * final walk checker.walk.types the body once against the converged result. A function whose
     * result comes only from its recursive calls has none.
     */
    Type inferFunctionResult(BabbleParser.FunctionLiteralContext literal) {
        if (literal.functionBlock == null) {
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
            result = computeBodyResult(literal, checker.walk.contextualReturnTypes.get(literal));
        } finally {
            checker.walk.env = savedEnv;
            checker.results.exit(literal);
        }
        // A function that never returns has the result nothing, which its calls then have (a
        // try around one takes its catch's type): only a stored value cannot be nothing. Turning
        // it into ERROR here hid it without a diagnostic, and ERROR relates to every type.
        boolean recursive = frame.recursive;
        Type candidate =
                result == Type.NOTHING && !recursive ? Type.NOTHING : checker.inferred(result);
        if (recursive) {
            if (candidate != Type.ERROR && mentionsOwnSignature(candidate, literal)) {
                // It returns itself (return recurse): its result would contain its own type, one
                // level deeper on every convergence round. Babble has no recursive types: none.
                // (A copy of its signature may lose the identity this sees; SlotInference.grows
                // catches the growth itself.)
                checker.slots.markDivergent(literal);
                checker.missingRecursiveType(literal);
                return Type.ERROR;
            } else if (candidate != Type.ERROR) {
                checker.slots.recordResult(literal, candidate);
            } else if (result != Type.NOTHING) {
                // Its result may only come from its recursive calls through a def they initialize
                // (def g = fn () -> ( a ); def a = g()): reported once every diagnostic is in, if
                // none explains it (TypeChecker.reportSilentRecursiveResults).
                checker.walk.silentRecursiveResults.add(literal);
            } else {
                BabbleParser.DefExpressionContext def = TypeChecker.owningDef(literal);
                if (def != null) {
                    checker.warn("Missing type: " + def.name.getText() + " (recursive)", def);
                    checker.walk.failedDefs.add(def);
                } else {
                    checker.warn("Missing type: function (recursive)", literal);
                }
            }
        }
        return candidate;
    }

    /** Whether {@code type} contains a function type {@code literal}'s own signature built. */
    private boolean mentionsOwnSignature(Type type, BabbleParser.FunctionLiteralContext literal) {
        return Type.anyMatch(
                type,
                t ->
                        t instanceof Type.Function fn
                                && checker.walk.functionLiterals.get(fn) == literal);
    }

    private Type computeBodyResult(
            BabbleParser.FunctionLiteralContext literal, Type expectedReturn) {
        List<org.babblelang.analysis.model.TensorShape.DimConstraint> dimCons =
                checker.annotator.dimConstraintsOf(literal);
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

    private Type computeBodyResultInScope(
            BabbleParser.FunctionLiteralContext literal, Type expectedReturn) {
        Type bodyType = checker.check(literal.functionBlock, expectedReturn);
        Type result = bodyType;
        List<BabbleParser.ReturnExpressionContext> returns =
                checker.facts.functionReturns.getOrDefault(literal, List.of());
        List<Type> returnTypes = new ArrayList<>(returns.size());
        for (BabbleParser.ReturnExpressionContext ret : returns) {
            Type retType =
                    ret.expression() != null
                            ? checker.check(ret.expression(), expectedReturn)
                            : Type.NULL;
            returnTypes.add(retType);
            Type next = checker.algebra.join(result, retType);
            if (next == null) {
                if (!TypeChecker.isUnresolved(result) && !TypeChecker.isUnresolved(retType)) {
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
        if (literal.type() == null) {
            ScopeNode fnScope = checker.scopeOf(literal);
            if (fnScope != null && !fnScope.names.isEmpty()) {
                Set<ParserRuleContext> localDecls =
                        Collections.newSetFromMap(new IdentityHashMap<>());
                for (ParserRuleContext d : fnScope.names.values()) {
                    if (!(d instanceof BabbleParser.FnParamContext)) {
                        localDecls.add(d);
                    }
                }
                result = checker.pathDims.widenDepartingLocals(result, localDecls, literal);
            }
            Type target =
                    expectedReturn != null && expectedReturn != Type.ERROR
                            ? expectedReturn
                            : result;
            coerce(literal.functionBlock, bodyType, target);
            for (int i = 0; i < returns.size(); i++) {
                BabbleParser.ReturnExpressionContext ret = returns.get(i);
                if (ret.expression() != null) {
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

    void clearSubtreeTypes(ParseTree tree) {
        if (tree instanceof ParserRuleContext ctx) {
            checker.walk.types.remove(ctx);
            checker.walk.contextualReturnTypes.remove(ctx);
            checker.walk.contextualTypeParams.remove(ctx);
            checker.walk.widened.remove(ctx);
            checker.walk.samTargets.remove(ctx);
            if (ctx instanceof BabbleParser.ForExpressionContext forCtx) {
                checker.walk.forElemSamTargets.remove(forCtx);
            }
            if (ctx instanceof BabbleParser.AsExpressionContext asCtx) {
                checker.walk.asSamTargets.remove(asCtx);
            }
            checker.walk.resolvedLiterals.remove(ctx);
            if (ctx instanceof BabbleParser.CatchClauseContext cc) {
                checker.walk.catchTargetTypes.remove(cc);
                checker.walk.declarationTypes.remove(cc);
            }
            if (ctx instanceof BabbleParser.BindingPatternContext
                    || ctx instanceof BabbleParser.DefTupleBindContext
                    || ctx instanceof BabbleParser.DefRecordBindContext
                    || ctx instanceof BabbleParser.RestPatternContext
                    || ctx instanceof BabbleParser.ElseClauseContext) {
                checker.walk.declarationTypes.remove(ctx);
            }
            if (ctx instanceof BabbleParser.DefRecordPatternContext rp) {
                checker.walk.defRecordInfos.remove(rp);
            }
            checker.matchTyper.clearSubtree(ctx);
            if (ctx instanceof BabbleParser.DefExpressionContext
                    || ScopeAnalysis.isParamDecl(ctx)) {
                checker.walk.declarationTypes.remove(ctx);
            }
        }
        for (int i = 0; i < tree.getChildCount(); i++) {
            clearSubtreeTypes(tree.getChild(i));
        }
    }

    static BabbleParser.FunctionLiteralContext unwrapFunctionLiteral(ParserRuleContext expr) {
        expr = ScopeAnalysis.unwrap(expr);
        while (expr instanceof BabbleParser.BlockExpressionContext block
                && block.block().expression().size() == 1) {
            expr = ScopeAnalysis.unwrap(block.block().expression(0));
        }
        return expr instanceof BabbleParser.FunctionLiteralContext literal ? literal : null;
    }

    boolean isGenericFunctionSelector(BabbleParser.SelectorContext selector) {
        if (selector.nonOrExpr() == null) {
            Object resolved =
                    TypeChecker.resolveName(
                            selector,
                            selector.ident().getText(),
                            checker.facts.occurrenceScopes.get(selector));
            if (resolved instanceof BabbleParser.DefExpressionContext def) {
                if (def.typeParameters() != null) {
                    return true;
                }
                BabbleParser.FunctionLiteralContext lit = unwrapFunctionLiteral(def.value);
                if (lit != null && lit.typeParameters() != null) {
                    return true;
                }
            }
            if (resolved instanceof ParserRuleContext decl) {
                Type declType = checker.annotator.declaredType(decl);
                return declType instanceof Type.Function fn && !fn.typeParameters().isEmpty();
            }
            return false;
        }
        if (selector.nonOrExpr() instanceof BabbleParser.SelectorContext) {
            Type t = checker.typer.selectUninstantiated(selector);
            return t instanceof Type.Function fn && !fn.typeParameters().isEmpty();
        }
        return false;
    }

    /** A function's value, its last statement, must match its annotated result. */
    void checkResult(BabbleParser.FunctionLiteralContext function) {
        if (function.type() == null) {
            return;
        }
        List<org.babblelang.analysis.model.TensorShape.DimConstraint> dimCons =
                checker.annotator.dimConstraintsOf(function);
        if (!dimCons.isEmpty()) {
            checker.dimConstraintStack.push(dimCons);
        }
        try {
            org.babblelang.analysis.model.QualType qt =
                    checker.annotator.qualAnnotation(
                            function.type(),
                            checker.scopeOf(function),
                            org.babblelang.analysis.model.Capability.Position.RETURN);
            Type expected = checker.pathDims.instantiateBodyParams(function, qt.type());
            boolean borrow =
                    qt.capability() == org.babblelang.analysis.model.Capability.CONST_BORROWED;
            List<BabbleParser.ExpressionContext> statements = function.functionBlock.expression();
            if (isExplicitVoidReturn(function)) {
                // BIP077-D5: explicit `: void` functions implicitly discard their trailing
                // expression value (while still type-checking it in statement position).
                if (!statements.isEmpty()) {
                    BabbleParser.ExpressionContext last = statements.get(statements.size() - 1);
                    checker.synth(last, TypeChecker.Role.STATEMENT);
                }
            } else if (statements.isEmpty()) {
                if (borrow) {
                    subsumesBorrow(function.functionBlock, null, Type.NULL, expected);
                } else {
                    subsumes(function.functionBlock, null, Type.NULL, expected);
                }
            } else {
                BabbleParser.ExpressionContext last = statements.get(statements.size() - 1);
                if (borrow) {
                    subsumesBorrow(last, function.functionBlock, checker.synth(last), expected);
                } else {
                    subsumes(last, function.functionBlock, checker.synth(last), expected);
                }
            }
        } finally {
            if (!dimCons.isEmpty()) {
                checker.dimConstraintStack.pop();
            }
        }
    }

    void subsumes(ParserRuleContext site, Type actual, Type expected) {
        subsumes(site, site, actual, expected);
    }

    void subsumes(
            ParserRuleContext errorSite, ParserRuleContext widenSite, Type actual, Type expected) {
        Type effActual =
                StaticScalarBounds.refineForTarget(checker, errorSite, actual, expected, false);
        if (effActual != Type.ERROR
                && expected != Type.ERROR
                && !checker.algebra.assignable(effActual, expected)) {
            reportTypeMismatch(actual, expected, errorSite);
        }
        coerce(widenSite, effActual, expected);
    }

    void subsumesBorrow(ParserRuleContext site, Type actual, Type expected) {
        subsumesBorrow(site, site, actual, expected);
    }

    void subsumesBorrow(
            ParserRuleContext errorSite, ParserRuleContext widenSite, Type actual, Type expected) {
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
     * The one coercion point: records that the value {@code site} produces is checker.walk.widened
     * numerically along {@code byte < short < int < long < float < double} where {@code target} is
     * expected.
     */
    void coerce(ParserRuleContext site, Type actual, Type target) {
        int targetRank = checker.algebra.wideningRank(actual, target);
        if (site != null && targetRank >= 0) {
            checker.walk.widened.merge(site, targetRank, Math::max);
            NumericAndBitwiseBugChecker.checkIntToLongWidening(checker, site, actual, target);
        }
        if (site != null && actual instanceof Type.Overloaded ov && target != null) {
            Type targetBase = Type.withoutNull(target);
            int idx = -1;
            if (targetBase instanceof Type.Function targetFn) {
                idx =
                        OverloadSolver.selectAlternativeForFunction(
                                checker.algebra, ov, targetFn, checker.checkingEffects);
            } else if (JavaTypeBridge.resolveJavaSam(targetBase)
                    instanceof JavaTypeBridge.JavaSamResolution.Valid valid) {
                idx = OverloadSolver.selectAlternativeForSam(checker.algebra, ov, valid.samType());
            }
            if (idx >= 0) {
                Type.Function chosen = ov.alternatives().get(idx);
                ParserRuleContext exprSite =
                        site instanceof BabbleParser.DefExpressionContext def && def.value != null
                                ? def.value
                                : site instanceof BabbleParser.AssignExpressionContext assign
                                                && assign.value != null
                                        ? assign.value
                                        : site instanceof BabbleParser.ReturnExpressionContext ret
                                                        && ret.expression() != null
                                                ? ret.expression()
                                                : site;
                boolean exactSet = isExactOverloadSetExpr(exprSite);
                checker.walk.overloadSelections.put(
                        exprSite,
                        new LoweringTargets.OverloadSelection(
                                idx, OverloadSolver.signatureKey(chosen), exactSet));
            }
        }
        coerceSam(site, actual, target);
    }

    void coerceSam(ParserRuleContext site, Type actual, Type target) {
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
                if (mb instanceof Type.Function
                        || mb instanceof Type.Overloaded
                        || mb == Type.ANY) {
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
                || !(member.declaration instanceof BabbleParser.DefExpressionContext def)
                || def.type() == null) {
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
                if (mb instanceof Type.Function
                        || mb instanceof Type.Overloaded
                        || mb == Type.ANY) {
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
            TypeNode owner,
            TypeNode.Member member,
            BabbleParser.DefExpressionContext def,
            boolean isStatic) {
        List<BabbleParser.FunctionLiteralContext> lits = new ArrayList<>();
        if (member.function != null) {
            lits.add(member.function);
        }
        lits.addAll(member.overloadFunctions);
        for (BabbleParser.FunctionLiteralContext lit : lits) {
            ScopeNode fnScope = checker.scopeOf(lit);
            if (fnScope != null) {
                fnScope.memberOf = null;
                fnScope.staticMethod = false;
                for (BlockScopes.PendingSuper pending : checker.pass.supers) {
                    if (isScopeInside(pending.scope(), fnScope)) {
                        checker.diagSink.demoteDiagnostics.add(
                                new TypeChecker.Diagnostic(
                                        pending.ctx().getStart().getLine(),
                                        pending.ctx().getStart().getCharPositionInLine() + 1,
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
                        int line =
                                owner.ctx != null
                                        ? owner.ctx.getStart().getLine()
                                        : def.getStart().getLine();
                        int col =
                                owner.ctx != null
                                        ? owner.ctx.getStart().getCharPositionInLine() + 1
                                        : 1;
                        checker.diagSink.demoteDiagnostics.add(
                                new TypeChecker.Diagnostic(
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
    boolean isExactOverloadSetExpr(ParserRuleContext expr) {
        return isExactOverloadSetExpr(expr, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private boolean isExactOverloadSetExpr(ParserRuleContext expr, Set<ParserRuleContext> seen) {
        expr = ScopeAnalysis.unwrap(expr);
        while (expr instanceof BabbleParser.BlockExpressionContext b
                && b.block().expression().size() == 1) {
            expr = ScopeAnalysis.unwrap(b.block().expression(0));
        }
        if (expr instanceof BabbleParser.OverloadExpressionContext) {
            return true;
        }
        if (expr instanceof BabbleParser.SelectorContext sel) {
            if (sel.nonOrExpr() == null) {
                ScopeNode scope = checker.facts.occurrenceScopes.get(sel);
                Object resolved =
                        scope != null
                                ? TypeChecker.resolveName(sel, sel.ident().getText(), scope)
                                : null;
                if (resolved instanceof BabbleParser.DefExpressionContext def
                        && !ScopeAnalysis.isVar(def)
                        && def.type() == null
                        && seen.add(def)) {
                    return isExactOverloadSetExpr(def.value, seen);
                }
                return false;
            }
            Type recv = checker.walk.types.get(sel.nonOrExpr());
            if (recv instanceof Type.Module mod) {
                return mod.module().isExactOverloadExport(ScopeAnalysis.selectorName(sel));
            }
            String memberName = ScopeAnalysis.selectorName(sel);
            TypeNode.Member member = null;
            if (recv instanceof Type.Instance inst && !inst.descriptor().isInterface()) {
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
            if (member != null
                    && member.declaration instanceof BabbleParser.DefExpressionContext def) {
                return def.type() == null
                        && seen.add(def)
                        && isExactOverloadSetExpr(def.value, seen);
            }
        }
        return false;
    }

    /**
     * Resolves the flattened list of local {@link BabbleParser.FunctionLiteralContext} alternatives
     * for an immutable local overload set expression (entries may be {@code null} for non-literal
     * or imported alternatives), or {@code null} if {@code expr} is not a known local overload set.
     */
    List<BabbleParser.FunctionLiteralContext> resolveOverloadLiterals(ParserRuleContext expr) {
        return resolveOverloadLiterals(expr, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private List<BabbleParser.FunctionLiteralContext> resolveOverloadLiterals(
            ParserRuleContext expr, Set<ParserRuleContext> seen) {
        expr = ScopeAnalysis.unwrap(expr);
        while (expr instanceof BabbleParser.BlockExpressionContext b
                && b.block().expression().size() == 1) {
            expr = ScopeAnalysis.unwrap(b.block().expression(0));
        }
        if (expr instanceof BabbleParser.OverloadExpressionContext ov) {
            return checker.walk.overloadAltLiterals.get(ov);
        }
        if (expr instanceof BabbleParser.SelectorContext sel) {
            if (sel.nonOrExpr() == null) {
                ScopeNode scope = checker.facts.occurrenceScopes.get(sel);
                Object resolved =
                        scope != null
                                ? TypeChecker.resolveName(sel, sel.ident().getText(), scope)
                                : null;
                if (resolved instanceof BabbleParser.DefExpressionContext def
                        && !ScopeAnalysis.isVar(def)
                        && def.type() == null
                        && checker.inFile(def)
                        && seen.add(def)) {
                    return resolveOverloadLiterals(def.value, seen);
                }
                return null;
            }
            Type recv = checker.walk.types.get(sel.nonOrExpr());
            String memberName = ScopeAnalysis.selectorName(sel);
            TypeNode.Member member = null;
            if (recv instanceof Type.Instance inst && !inst.descriptor().isInterface()) {
                TypeNode tn = checker.pass.typeNode(inst.descriptor());
                member = tn != null ? tn.members.get(memberName) : null;
            } else if (recv instanceof Type.ClassValue cv) {
                TypeNode tn = checker.pass.typeNode(cv.descriptor());
                member = tn != null ? tn.statics.get(memberName) : null;
            }
            if (member != null
                    && member.declaration instanceof BabbleParser.DefExpressionContext def
                    && def.type() == null
                    && checker.inFile(def)
                    && seen.add(def)) {
                return resolveOverloadLiterals(def.value, seen);
            }
        }
        return null;
    }

    /**
     * A value flowing into an unannotated def or member: recorded in its slot, and coerced to the
     * slot's type.
     */
    void flowInto(
            ParserRuleContext declaration,
            boolean member,
            Type value,
            ParserRuleContext errorSite,
            ParserRuleContext widenSite) {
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

    void reportTypeMismatch(Type actual, Type expected, ParserRuleContext at) {
        if (actual instanceof Type.Tensor got && expected instanceof Type.Tensor exp) {
            checker.warn(
                    TensorCallSolver.mismatchMessage(got, exp, checker.activeDimConstraints()), at);
            return;
        }
        if (TypeAlgebra.isCallable(actual)
                && JavaTypeBridge.resolveJavaSam(expected)
                        instanceof JavaTypeBridge.JavaSamResolution.NotFunctional nf) {
            checker.warn("Not a functional interface: " + nf.intersection(), at);
        } else if (actual instanceof Type.Function aFn
                && expected instanceof Type.Function eFn
                && (checker.algebra.assignableIgnoringEffects(aFn, eFn)
                        || !eFn.typeParameters().isEmpty()
                        || !aFn.typeParameters().isEmpty())) {
            checker.warn(
                    "Type error: expected "
                            + eFn.describeAgainst(eFn)
                            + ", got "
                            + aFn.describeAgainst(eFn),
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
        List<Type.TypeVar> vars = checker.annotator.typeVarsOf(thisScope.type);
        return vars.isEmpty()
                ? new Type.Instance(thisScope.type.descriptor)
                : new Type.Instance(thisScope.type.descriptor, List.copyOf(vars));
    }

    void recordInferredDef(ParserRuleContext decl, Type valueType, ParserRuleContext at) {
        // BIP047-D10: zero-friction widening on unannotated `var` / reassigned bindings.
        Type slotValue =
                (ScopeAnalysis.isVar(decl) || checker.isReassigned(decl))
                        ? Type.unrefined(valueType)
                        : valueType;
        checker.slots.contribute(SlotInference.DEFS, decl, slotValue, at);
    }

    void recordInferredMember(ParserRuleContext decl, Type valueType, ParserRuleContext at) {
        Type slotValue =
                (ScopeAnalysis.isVar(decl) || checker.isReassigned(decl))
                        ? Type.unrefined(valueType)
                        : valueType;
        checker.slots.contribute(SlotInference.MEMBERS, decl, slotValue, at);
    }

    void recordInferredParam(ParserRuleContext decl, Type valueType, ParserRuleContext at) {
        valueType = Type.unrefined(valueType);
        if (TypeChecker.isUnresolved(valueType)) {
            return;
        }
        if (containsUnresolved(valueType)) {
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
                                TypeChecker.isUnresolved(t)
                                        || (t instanceof Type.TypeVar tv && tv.owner() == null));
    }

    private boolean hasForeignTypeVar(Type type, ParserRuleContext decl) {
        return type != null
                && Type.anyMatch(
                        type, t -> t instanceof Type.TypeVar tv && !isTypeVarInScope(tv, decl));
    }

    private boolean isTypeVarInScope(Type.TypeVar tv, ParserRuleContext decl) {
        if (tv.owner() == null) {
            return false;
        }
        for (ParserRuleContext p = decl; p != null; p = p.getParent()) {
            if (p instanceof BabbleParser.DefExpressionContext def
                    && checker.annotator.symbolOf(def) == tv.owner()) {
                return true;
            }
            if (p.getParent() instanceof BabbleParser.ClassExpressionContext cls
                    && cls.staticBlock == p) {
                BabbleParser.DefExpressionContext owningDef = TypeChecker.owningDefExpr(cls);
                if (owningDef != null && checker.annotator.symbolOf(owningDef) == tv.owner()) {
                    return false;
                }
            }
        }
        return false;
    }

    private static BabbleParser.ClassExpressionContext unwrapClassExpression(
            ParserRuleContext expr) {
        expr = ScopeAnalysis.unwrap(expr);
        while (expr instanceof BabbleParser.BlockExpressionContext block
                && block.block().expression().size() == 1) {
            expr = ScopeAnalysis.unwrap(block.block().expression(0));
        }
        return expr instanceof BabbleParser.ClassExpressionContext cls ? cls : null;
    }

    void checkSelectorEscape(BabbleParser.SelectorContext ctx, Type result, TypeChecker.Role role) {
        boolean callee = role.isCallee();
        boolean classSafe = role.isClassSafe();
        if (!callee || !classSafe) {
            for (Type member : Type.membersOf(result)) {
                if (member instanceof Type.Function fn) {
                    BabbleParser.FunctionLiteralContext lit = checker.walk.functionLiterals.get(fn);
                    if (lit != null && checker.inFile(lit) && !callee) {
                        checker.walk.nextEscapingTargets.add(lit);
                    }
                } else if (member instanceof Type.ClassValue cv && !classSafe) {
                    TypeNode tn = checker.pass.typeNode(cv.descriptor());
                    if (tn != null
                            && tn.ctx instanceof BabbleParser.ClassExpressionContext cls
                            && checker.inFile(cls)) {
                        checker.walk.nextEscapingTargets.add(cls);
                    }
                }
            }
            if (result == Type.ERROR && ctx.nonOrExpr() == null) {
                Object resolved =
                        TypeChecker.resolveName(
                                ctx,
                                ctx.ident().getText(),
                                checker.facts.occurrenceScopes.get(ctx));
                if (resolved instanceof BabbleParser.DefExpressionContext def
                        && checker.inFile(def)) {
                    BabbleParser.FunctionLiteralContext lit = unwrapFunctionLiteral(def.value);
                    if (lit != null && !callee) {
                        checker.walk.nextEscapingTargets.add(lit);
                    }
                    BabbleParser.ClassExpressionContext cls = unwrapClassExpression(def.value);
                    if (cls != null && !classSafe) {
                        checker.walk.nextEscapingTargets.add(cls);
                    }
                }
            }
        }
    }
}
