package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.effects.EffectChecker;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.CallableSummary;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.ModuleSummary;
import org.babblelang.analysis.model.QualType;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.types.JavaTypeBridge;
import org.babblelang.analysis.types.OverloadSolver;
import org.babblelang.analysis.types.TuplePackAlgebra;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstText;

/**
 * Class/record constructor call typing, visibility enforcement, and delegating {@code this(...)}
 * dispatch ({@code BIP040}), extracted from {@link CallSolver}.
 */
final class ConstructorCallSolver {
    private final TypeChecker checker;
    private final CallSolver solver;
    private final OverloadCallResolver overloads;

    ConstructorCallSolver(TypeChecker checker, CallSolver solver, OverloadCallResolver overloads) {
        this.checker = checker;
        this.solver = solver;
        this.overloads = overloads;
    }

    Type callClassConstructor(
            TypeDescriptor node,
            List<Type> explicitTypeArgs,
            List<AstExpr.CallArg> arguments,
            AstExpr.Call ctx,
            Type expected,
            boolean delegating) {
        return callClassConstructor(
                node, explicitTypeArgs, List.of(), arguments, ctx, expected, delegating);
    }

    Type callClassConstructor(
            TypeDescriptor node,
            List<Type> explicitTypeArgs,
            List<Capability> explicitTypeArgCaps,
            List<AstExpr.CallArg> arguments,
            AstExpr.Call ctx,
            Type expected,
            boolean delegating) {
        int ctorCount = checker.constructorCount(node);
        List<TypeVar> classVars = checker.annotator.typeVarsOf(node);
        if (ctorCount <= 1) {
            checkConstructorVisibility(node, 0, ctx);
            checker.recordConstructorCall(ctx, 0, delegating);
            return bindSingleConstructor(
                    node,
                    0,
                    classVars,
                    explicitTypeArgs,
                    explicitTypeArgCaps,
                    arguments,
                    ctx,
                    expected);
        }
        Type res =
                overloads.overloadedConstructorCall(
                        node, classVars, explicitTypeArgs, arguments, ctx, expected, delegating);
        if (res instanceof InstanceType inst
                && explicitTypeArgCaps != null
                && explicitTypeArgCaps.size() == inst.typeArguments().size()) {
            return new InstanceType(inst.descriptor(), inst.typeArguments(), explicitTypeArgCaps);
        }
        return res;
    }

    Type callDelegatingConstructor(
            TypeDescriptor node, List<TypeVar> classVars, AstExpr.Call ctx, Type expected) {
        List<Type> rigidArgs = classVars.isEmpty() ? List.of() : List.copyOf(classVars);
        return callClassConstructor(node, rigidArgs, ctx.args(), ctx, expected, true);
    }

    void checkConstructorVisibility(TypeDescriptor node, int ctorIndex, AstExpr.Call ctx) {
        if (!checker.constructorIsPrivate(node, ctorIndex)) {
            return;
        }
        for (ScopeNode s = checker.occurrenceScopeOf(ctx); s != null; s = s.parent) {
            if ((s.type != null && s.type.descriptor == node)
                    || (s.memberOf != null && s.memberOf.descriptor == node)) {
                return;
            }
        }
        checker.warn("Constructor is private: " + node.name, ctx);
    }

    Type bindSingleConstructor(
            TypeDescriptor node,
            int ctorIndex,
            List<TypeVar> classVars,
            List<Type> explicitTypeArgs,
            List<AstExpr.CallArg> arguments,
            AstExpr.Call ctx,
            Type expected) {
        return bindSingleConstructor(
                node, ctorIndex, classVars, explicitTypeArgs, List.of(), arguments, ctx, expected);
    }

    Type bindSingleConstructor(
            TypeDescriptor node,
            int ctorIndex,
            List<TypeVar> classVars,
            List<Type> explicitTypeArgs,
            List<Capability> explicitTypeArgCaps,
            List<AstExpr.CallArg> arguments,
            AstExpr.Call ctx,
            Type expected) {
        List<CallableParam> parameters = checker.constructorParameters(node, ctorIndex);
        List<? extends AstNode> decls = constructorParamDecls(node, ctorIndex);
        Set<Integer> forwarded = constructorForwardedParams(node, ctorIndex, parameters);
        CallableSummary cs =
                checker.effectChecker != null
                        ? checker.effectChecker.constructorSummary(node, ctorIndex)
                        : null;
        boolean uniqueResult = cs != null && cs.effects().uniqueResult();
        if (explicitTypeArgs != null && !explicitTypeArgs.isEmpty()) {
            Map<TypeVar, Type> env = new HashMap<>();
            for (int i = 0; i < explicitTypeArgs.size() && i < classVars.size(); i++) {
                env.put(classVars.get(i), explicitTypeArgs.get(i));
            }
            List<CallableParam> substituted = new ArrayList<>(parameters.size());
            for (CallableParam p : parameters) {
                substituted.add(p.withType(checker.algebra.substitute(p.type(), env)));
            }
            DependentRecordChecker.DependentCtorResult dep =
                    DependentRecordChecker.prepareConstructorCall(
                            checker, node, substituted, arguments, ctx);
            recordWhereChecks(ctx, dep.runtimeChecks());
            InstanceType result =
                    explicitTypeArgCaps != null
                                    && explicitTypeArgCaps.size() == explicitTypeArgs.size()
                            ? new InstanceType(node, explicitTypeArgs, explicitTypeArgCaps)
                            : new InstanceType(node, explicitTypeArgs);
            solver.bind(dep.substitutedParams(), decls, arguments, ctx, true, forwarded);
            return result.withDimRefinements(dep.synthesizedRefinements());
        }
        if (classVars.isEmpty()) {
            DependentRecordChecker.DependentCtorResult dep =
                    DependentRecordChecker.prepareConstructorCall(
                            checker, node, parameters, arguments, ctx);
            recordWhereChecks(ctx, dep.runtimeChecks());
            InstanceType result = new InstanceType(node);
            solver.bind(dep.substitutedParams(), decls, arguments, ctx, true, forwarded);
            return result.withDimRefinements(dep.synthesizedRefinements());
        }
        DependentRecordChecker.DependentCtorResult dep =
                DependentRecordChecker.prepareConstructorCall(
                        checker, node, parameters, arguments, ctx);
        recordWhereChecks(ctx, dep.runtimeChecks());
        Type inferred =
                solver.genericBabbleCall(
                        classVars,
                        dep.substitutedParams(),
                        decls,
                        new InstanceType(node, List.copyOf(classVars)),
                        uniqueResult,
                        forwarded,
                        node,
                        arguments,
                        ctx,
                        node.name,
                        expected);
        if (inferred instanceof InstanceType inst) {
            if (expected != null
                    && Type.withoutNull(expected) instanceof InstanceType expInst
                    && expInst.descriptor() == inst.descriptor()
                    && expInst.typeArgCapabilities().size() == inst.typeArguments().size()) {
                List<Capability> inherited = new ArrayList<>(expInst.typeArgCapabilities().size());
                for (Capability c : expInst.typeArgCapabilities()) {
                    inherited.add(c.isBorrowed() ? Capability.CONST_SHARED : c);
                }
                inst = new InstanceType(inst.descriptor(), inst.typeArguments(), inherited);
            }
            return inst.withDimRefinements(dep.synthesizedRefinements());
        }
        return inferred;
    }

    private void recordWhereChecks(
            AstExpr.Call ctx, List<DependentRecordChecker.RuntimeWhereCheck> checks) {
        if (checks.isEmpty()) {
            checker.pass.analysis.lowering().setCtorWhereChecks(ctx, List.of());
            return;
        }
        checker.walk.ctorWhereChecks.put(ctx, checks);
        List<DimConstraint> dcs = new ArrayList<>(checks.size());
        for (DependentRecordChecker.RuntimeWhereCheck rc : checks) {
            dcs.add(new DimConstraint(rc.left(), rc.right()));
        }
        checker.pass.analysis.lowering().setCtorWhereChecks(ctx, dcs);
    }

    private List<? extends AstNode> constructorParamDecls(TypeDescriptor desc, int ctorIndex) {
        TypeNode node = checker.pass.typeNode(desc);
        if (node == null || ctorIndex < 0 || ctorIndex >= node.constructors.size()) {
            return null;
        }
        TypeNode.Constructor ctor = node.constructors.get(ctorIndex);
        if (ctor.isPrimary) {
            return node.ctx instanceof AstExpr.ClassDef cls ? cls.params() : List.of();
        }
        return ctor.initBlock != null ? ctor.initBlock.params() : List.of();
    }

    private Set<Integer> constructorForwardedParams(
            TypeDescriptor desc, int ctorIndex, List<CallableParam> parameters) {
        TypeNode node = checker.pass.typeNode(desc);
        if (node == null || ctorIndex < 0 || ctorIndex >= node.constructors.size()) {
            return Set.of();
        }
        TypeNode.Constructor ctor = node.constructors.get(ctorIndex);
        if (ctor.initBlock == null || ctor.initBlock.effects() == null) {
            return Set.of();
        }
        return TypeAnnotations.resolveForwardedParams(ctor.initBlock.effects(), parameters);
    }

    /** Parameters of constructor {@code ctorIndex} of {@code node} ({@code BIP040}). */
    List<CallableParam> constructorParameters(TypeDescriptor node, int ctorIndex) {
        if (node == null) {
            return List.of();
        }
        TypeNode tn = checker.pass.typeNode(node);
        if (tn == null || !(tn.ctx instanceof AstExpr.ClassDef cls) || !checker.isLocal(cls)) {
            List<ModuleSummary.ConstructorSignature> sigs =
                    checker.imported().constructorSignatures(node);
            if (sigs != null && ctorIndex >= 0 && ctorIndex < sigs.size()) {
                return sigs.get(ctorIndex).params();
            }
            if (ctorIndex == 0) {
                List<CallableParam> importedParams = checker.imported().constructorParams(node);
                return importedParams != null ? importedParams : List.of();
            }
            return List.of();
        }
        TypeNode.Constructor ctor =
                ctorIndex >= 0 && ctorIndex < tn.constructors.size()
                        ? tn.constructors.get(ctorIndex)
                        : null;
        if (ctor == null || ctor.isPrimary) {
            List<AstExpr.ClassParam> decls = cls.params();
            if (decls.isEmpty()) {
                return List.of();
            }
            ScopeNode scope = checker.scopeOf(cls);
            int kwStart = ScopeAnalysis.keywordOnlyStart(cls);
            List<CallableParam> result = new ArrayList<>(decls.size());
            checker.pathDims.pushDepHeader(node);
            try {
                for (int i = 0; i < decls.size(); i++) {
                    AstExpr.ClassParam parameter = decls.get(i);
                    boolean isFieldParam = cls.isRecord() || parameter.hasBinding();
                    Type type;
                    Capability cap;
                    if (parameter.type() != null) {
                        QualType qt =
                                checker.annotator.qualAnnotation(
                                        parameter.type(),
                                        scope,
                                        isFieldParam
                                                ? ScopeAnalysis.fieldPosition(parameter, false)
                                                : Capability.Position.PARAM);
                        type = qt.type();
                        cap = qt.capability();
                        if (isFieldParam) {
                            UniqueFields.checkDeclaration(
                                    checker, parameter, parameter.name(), parameter.isVar(), qt);
                        }
                    } else {
                        type = checker.parameterType(parameter, scope);
                        cap = isFieldParam ? Capability.CONST_SHARED : Capability.CONST_BORROWED;
                    }
                    checker.walk.declaredCapabilities.put(parameter, cap);
                    String paramName = parameter.name();
                    TypeDescriptor.Member memberDesc = node.members.get(paramName);
                    if (isFieldParam && memberDesc != null) {
                        memberDesc.capability = cap;
                    }
                    if (isFieldParam && !parameter.isVar()) {
                        checker.pathDims.bindDepHeaderField(paramName, type);
                    }
                    checkConstructorDefault(parameter.defaultValue(), type);
                    result.add(
                            new CallableParam(
                                    paramName,
                                    type,
                                    parameter.defaultValue() != null,
                                    i >= kwStart,
                                    false,
                                    cap));
                }
            } finally {
                checker.pathDims.popDepHeader();
            }
            return result;
        }
        // Parameterized `init (params) -> (...)` constructor:
        AstExpr.Init initCtx = ctor.initBlock;
        ScopeNode scope = checker.scopeOf(initCtx);
        CallableSummary cs =
                checker.effectChecker != null
                        ? checker.effectChecker.constructorSummary(node, ctorIndex)
                        : null;
        List<AstExpr.Param> decls = initCtx.params();
        int kwStart = ScopeAnalysis.keywordOnlyStart(decls, initCtx.kwOnlyStart());
        List<CallableParam> result = new ArrayList<>(decls.size());
        for (int i = 0; i < decls.size(); i++) {
            AstExpr.Param parameter = decls.get(i);
            boolean rest = ScopeAnalysis.isParamRest(parameter);
            Type type;
            Capability cap;
            if (!rest && parameter.type() != null) {
                QualType qt =
                        checker.annotator.qualAnnotation(
                                parameter.type(), scope, Capability.Position.PARAM);
                type = qt.type();
                cap = qt.capability();
                checker.walk.declaredCapabilities.put(parameter, cap);
            } else {
                type =
                        rest
                                ? checker.callableTyper.restElementType(parameter, scope)
                                : checker.parameterType(parameter, scope);
                EffectChecker.ParamMods pm =
                        checker.effectModifiers != null
                                ? checker.effectModifiers.parseParamMods(
                                        parameter,
                                        checker.checkingEffects && checker.inFile(initCtx))
                                : EffectChecker.ParamMods.NONE;
                CallableParam p =
                        constructorParameter(
                                parameter.name(),
                                type,
                                parameter.defaultValue() != null,
                                i >= kwStart,
                                rest,
                                i,
                                cs,
                                pm,
                                !pm.shared() && !pm.unique());
                cap = p.capability();
            }
            checkConstructorDefault(parameter.defaultValue(), type);
            result.add(
                    new CallableParam(
                            parameter.name(),
                            type,
                            parameter.defaultValue() != null,
                            i >= kwStart,
                            rest,
                            cap));
        }
        return result;
    }

    /** Types a constructor parameter's default against the parameter, once. */
    private void checkConstructorDefault(AstExpr defaultValue, Type type) {
        if (defaultValue != null && !checker.walk.types.containsKey(defaultValue)) {
            Type actual = checker.check(defaultValue, type != Type.ERROR ? type : null);
            if (type != Type.ERROR) {
                checker.subsumes(defaultValue, null, actual, type);
                checker.callableTyper.coerceSam(defaultValue, actual, type);
            }
        }
    }

    /**
     * Constructor parameter {@code i}: its modifiers from the constructor's inferred summary where
     * it has one, else from its declaration ({@code borrowByDefault} when undeclared).
     */
    private static CallableParam constructorParameter(
            String name,
            Type type,
            boolean optional,
            boolean keywordOnly,
            boolean rest,
            int i,
            CallableSummary cs,
            EffectChecker.ParamMods pm,
            boolean borrowByDefault) {
        boolean mut = (cs != null && i < cs.mutParams().length) ? cs.mutParams()[i] : pm.mut();
        boolean borrow =
                (cs != null && i < cs.borrowParams().length)
                        ? cs.borrowParams()[i]
                        : borrowByDefault;
        boolean unique =
                (cs != null && i < cs.uniqueParams().length) ? cs.uniqueParams()[i] : pm.unique();
        return new CallableParam(
                name, type, optional, keywordOnly, rest, mut, borrow, pm.shared(), unique);
    }

    FunctionType constructorFunctionType(
            TypeDescriptor node,
            int ctorIndex,
            List<TypeVar> classVars,
            List<Type> explicitTypeArgs) {
        List<CallableParam> params = constructorParameters(node, ctorIndex);
        Type result;
        List<TypeVar> freeVars;
        if (explicitTypeArgs != null && !explicitTypeArgs.isEmpty()) {
            Map<TypeVar, Type> env = new HashMap<>();
            for (int i = 0; i < explicitTypeArgs.size() && i < classVars.size(); i++) {
                env.put(classVars.get(i), explicitTypeArgs.get(i));
            }
            params =
                    TuplePackAlgebra.substituteFunctionParams(
                            checker.algebra, new FunctionType(params, Type.ANY), env);
            freeVars = List.of();
            result = new InstanceType(node, explicitTypeArgs);
        } else if (classVars.isEmpty()) {
            freeVars = List.of();
            result = new InstanceType(node);
        } else {
            freeVars = classVars;
            result = new InstanceType(node, List.copyOf(classVars));
        }
        CallableSummary cs =
                checker.effectChecker != null
                        ? checker.effectChecker.constructorSummary(node, ctorIndex)
                        : null;
        EffectSet effs = cs != null ? cs.effects() : EffectSet.EMPTY;
        Set<Integer> forwarded = constructorForwardedParams(node, ctorIndex, params);
        Capability retCap =
                checker.isDeeplyImmutable(result) ? Capability.CONST_SHARED : Capability.MUT_UNIQUE;
        return new FunctionType(freeVars, params, result, retCap, effs, forwarded, Set.of());
    }

    void checkConstructorOverloadConflicts(TypeNode node) {
        if (node == null || node.constructors.size() < 2) {
            return;
        }
        List<TypeVar> classVars = checker.annotator.typeVarsOf(node.descriptor);
        List<FunctionType> alts = new ArrayList<>(node.constructors.size());
        for (int i = 0; i < node.constructors.size(); i++) {
            alts.add(constructorFunctionType(node.descriptor, i, classVars, List.of()));
        }
        String err = OverloadSolver.checkWellFormed(checker.algebra, node.name, alts);
        if (err != null) {
            AstNode at = node.constructors.get(1).ctx;
            checker.warn(err, at != null ? at : node.ctx);
        }
    }

    Type applyClassValueTypes(
            AstExpr.TypeApply ctx, Type.ClassValue cv, List<Type> explicitTypeArgs) {
        if (!cv.typeArguments().isEmpty()) {
            checker.warn(AstText.compact(ctx.target()) + " is not generic", ctx.typeArgs());
            return Type.ERROR;
        }
        TypeDescriptor node = cv.descriptor();
        List<TypeVar> classVars = checker.annotator.typeVarsOf(node);
        if (classVars.size() != explicitTypeArgs.size()) {
            checker.warn(
                    "Wrong number of type arguments: expected "
                            + classVars.size()
                            + ", got "
                            + explicitTypeArgs.size(),
                    ctx.typeArgs());
            return Type.ERROR;
        }
        Map<TypeVar, Type> classEnv = new HashMap<>();
        for (int i = 0; i < explicitTypeArgs.size(); i++) {
            classEnv.put(classVars.get(i), explicitTypeArgs.get(i));
        }
        if (!solver.checkBabbleBoundsPublic(classVars, classEnv, ctx, ctx.typeArgs())) {
            return Type.ERROR;
        }
        JavaTypeBridge.BadJavaArrayTypeArg badClsArr =
                checker.annotator.checkBabbleNodeArrayTypeArgs(node, explicitTypeArgs);
        if (badClsArr != null) {
            checker.warn(
                    badClsArr.message(),
                    TypeAnnotations.typeArgumentNode(ctx.typeArgs(), badClsArr.index()));
            return Type.ERROR;
        }
        return new Type.ClassValue(
                node,
                explicitTypeArgs,
                checker.annotator.resolveTypeArgumentCapabilities(
                        ctx.typeArgs(), checker.scopeOf(ctx)));
    }
}
