package org.babblelang.analysis;

import static org.babblelang.analysis.types.TypeAlgebra.canBeNull;
import static org.babblelang.analysis.types.TypeAlgebra.containsFunction;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.lowering.LoweringAnalyzer;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.JavaMethodType;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.QualType;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.types.JavaTypeBridge;
import org.babblelang.analysis.types.OverloadSolver;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstText;
import org.babblelang.parser.NumericLiterals;
import org.babblelang.runtime.jvm.BabbleException;
import org.babblelang.runtime.jvm.Operators;
import org.babblelang.runtime.jvm.Range;

/**
 * Expression-level type-checking rules for {@link TypeChecker}: control flow, loops, selectors,
 * calls, blocks, operators, ranges, casts, function/overload literals, L-value assignments, and
 * scalar/numeric literals.
 */
final class ExpressionTyper {
    private final TypeChecker checker;

    ExpressionTyper(TypeChecker checker) {
        this.checker = checker;
    }

    Type typeOf(AstExpr expr, Type expected, TypeChecker.Role role, boolean borrowExpected) {
        return switch (expr) {
            case AstExpr.If c -> visitIfExpr(c, expected, role, borrowExpected);
            case AstExpr.Match c -> checker.matchTyper.typeMatch(c, expected, role, borrowExpected);
            case AstExpr.Def c -> visitDefExpression(c);
            case AstExpr.DefDestructure c -> DefDestructureTyper.typeDefDestructure(checker, c);
            case AstExpr.Init c -> visitInitExpression(c);
            case AstExpr.While c ->
                    LoopTyper.visitWhileExpression(checker, c, expected, role, borrowExpected);
            case AstExpr.TypeAlias c -> visitTypeAlias(c);
            case AstExpr.Axiom c -> {
                if (AxiomParser.isWasmImportAxiom(c)) {
                    checker.parseBabbleAxiom(c, checker.scopeOf(c), checker.checkingEffects);
                } else if (AxiomParser.isBabbleNameAxiom(c) && checker.checkingEffects) {
                    checker.parseBabbleAxiom(c, checker.scopeOf(c), true);
                }
                yield Type.NULL;
            }
            case AstExpr.For c ->
                    LoopTyper.visitForExpression(checker, c, expected, role, borrowExpected);
            case AstExpr.Try c -> checker.exceptionTyper.typeTry(c, expected, role, borrowExpected);
            case AstExpr.Parallel c -> visitParallelExpression(c, expected, role);
            case AstExpr.ClassDef c -> visitClassExpression(c);
            case AstExpr.InterfaceDef c -> visitInterfaceExpression(c);
            case AstExpr.EnumDef c -> visitEnumExpression(c);
            case AstExpr.This c -> visitThisExpression(c, role);
            case AstExpr.Super ignored -> Type.ERROR;
            case AstExpr.Ident c -> visitIdent(c, expected, role);
            case AstExpr.Select c -> visitSelect(c, expected, role);
            case AstExpr.NonNull c -> visitNonNullAssertion(c);
            case AstExpr.CoreScalar c -> visitCoreScalarRef(c);
            case AstExpr.TypeApply c -> visitTypeApply(c);
            case AstExpr.Call c -> {
                Type callType = visitCall(c, expected);
                checker.narrowing.afterCall(c);
                yield callType;
            }
            case AstExpr.Block c -> visitBlock(c, expected, role, borrowExpected);
            case AstExpr.Negate c -> visitNegate(c, expected);
            case AstExpr.BitNot c -> visitBitNot(c);
            case AstExpr.Not c -> {
                checker.synth(c.operand());
                yield Type.BOOL;
            }
            case AstExpr.Binary c ->
                    checker.operators.binaryOp(
                            c, checker.synth(c.left()), checker.synth(c.right()));
            case AstExpr.NullCoalesce c -> visitNullCoalesce(c, expected, role, borrowExpected);
            case AstExpr.Range c -> visitRangeExpression(c, expected);
            case AstExpr.Is c -> visitIsExpression(c);
            case AstExpr.In c -> checker.matchTyper.typeInExpression(c);
            case AstExpr.As c -> visitAsExpression(c);
            case AstExpr.BoolOpExpr c -> visitBooleanOp(c);
            case AstExpr.Fn c -> visitFunctionLiteral(c, expected);
            case AstExpr.Overload c -> visitOverloadExpression(c);
            case AstExpr.Assign c -> AssignTyper.visitAssignExpression(checker, c);
            case AstExpr.NullLit ignored -> Type.NULL;
            case AstExpr.BoolLit ignored -> Type.BOOL;
            case AstExpr.Recurse c -> visitRecurse(c, expected, role);
            case AstExpr.LongLit c -> checkLongLiteral(c, c.rawText(), false);
            case AstExpr.IntLit c -> checkIntLiteral(c, c.rawText(), false, expected);
            case AstExpr.Float16Lit c ->
                    HalfFloatTypes.checkFloat16Literal(checker, c, c.rawText(), false);
            case AstExpr.BFloat16Lit c ->
                    HalfFloatTypes.checkBFloat16Literal(checker, c, c.rawText(), false);
            case AstExpr.FloatLit c -> checkFloatLiteral(c, c.rawText(), false);
            case AstExpr.DoubleLit c -> checkDoubleLiteral(c, c.rawText(), false, expected);
            case AstExpr.CharLit ignored -> Type.CHAR;
            case AstExpr.StringLit ignored -> Type.STRING;
            case AstExpr.Return c -> visitReturnExpression(c);
            case AstExpr.Forever c ->
                    checker.type(c.body(), expected, blockRole(c.body(), role), borrowExpected);
            case AstExpr.Literally c ->
                    checker.type(c.body(), expected, blockRole(c.body(), role), borrowExpected);
            case AstExpr.Break c -> visitBreakExpression(c);
            case AstExpr.Continue ignored -> Type.NOTHING;
            case AstExpr.Throw c -> checker.exceptionTyper.typeThrow(c, expected, role);
        };
    }

    private Type visitIfExpr(
            AstExpr.If ctx, Type expected, TypeChecker.Role role, boolean borrowExpected) {
        checker.synth(ctx.test());
        TypeEnv.Refinement refinement = checker.narrowing.extractRefinement(ctx.test());
        TypeEnv baseEnv = checker.walk.env;

        checker.walk.env = baseEnv.apply(refinement.whenTrue(), refinement.whenTrueDims());
        Type thenType = checker.type(ctx.thenBlock(), expected, role, borrowExpected);
        TypeEnv thenEnv = checker.walk.env;

        AstExpr otherwise = ctx.elseBranch();
        Type elseType;
        TypeEnv elseEnv;
        if (otherwise != null) {
            checker.walk.env = baseEnv.apply(refinement.whenFalse(), refinement.whenFalseDims());
            elseType = checker.type(otherwise, expected, role, borrowExpected);
            elseEnv = checker.walk.env;
        } else {
            elseType = Type.NULL;
            elseEnv = baseEnv;
        }
        checker.walk.env = TypeEnv.joinBranches(baseEnv, thenEnv, elseEnv, checker.algebra);
        if (thenType == Type.NOTHING && elseType != Type.NOTHING) {
            Set<AstNode> assigned =
                    otherwise != null ? checker.narrowing.assignedLocals(otherwise) : Set.of();
            checker.walk.env =
                    checker.walk.env.apply(
                            StaticScalarBounds.filterScalarRefinements(
                                    refinement.whenFalse(), assigned),
                            refinement.whenFalseDims());
        } else if (elseType == Type.NOTHING && thenType != Type.NOTHING) {
            Set<AstNode> assigned = checker.narrowing.assignedLocals(ctx.thenBlock());
            checker.walk.env =
                    checker.walk.env.apply(
                            StaticScalarBounds.filterScalarRefinements(
                                    refinement.whenTrue(), assigned),
                            refinement.whenTrueDims());
        }

        boolean used = role.isUsed();
        if (expected != null && expected != Type.ERROR && used) {
            if (borrowExpected) {
                checker.subsumesBorrow(ctx.thenBlock(), thenType, expected);
            } else {
                checker.subsumes(ctx.thenBlock(), thenType, expected);
            }
            if (otherwise != null) {
                if (borrowExpected) {
                    checker.subsumesBorrow(otherwise, elseType, expected);
                } else {
                    checker.subsumes(otherwise, elseType, expected);
                }
            } else if (!checker.algebra.assignable(Type.NULL, expected)) {
                checker.warn("Type error: expected " + expected + ", got null", ctx);
            }
            return expected;
        }
        Type joinThen =
                StaticScalarBounds.refineForBranchJoin(
                        checker, ctx.thenBlock(), thenType, elseType, thenEnv);
        Type joinElse =
                otherwise != null
                        ? StaticScalarBounds.refineForBranchJoin(
                                checker, otherwise, elseType, thenType, elseEnv)
                        : elseType;
        Type joined = checker.algebra.join(joinThen, joinElse);
        if (joined == null) {
            if (!used) {
                return Type.NULL;
            }
            if (!Type.isUnresolved(thenType) && !Type.isUnresolved(elseType)) {
                checker.warn(
                        "Type error: the branches of if have different checker.walk.types: "
                                + thenType
                                + " and "
                                + elseType,
                        ctx);
            }
            return Type.ERROR;
        }
        checker.coerce(ctx.thenBlock(), thenType, joined);
        checker.coerce(otherwise, elseType, joined);
        return joined;
    }

    private Type visitDefExpression(AstExpr.Def ctx) {
        EnumScopes.EnumConstBinding enumConst = checker.pass.enumConstantDefs.get(ctx);
        if (enumConst != null) {
            return new InstanceType(enumConst.owner().descriptor);
        }
        LoweringTargets.DefKind kind = checker.pass.analysis.lowering().defTarget(ctx).kind();
        if (kind == LoweringTargets.DefKind.REQUIRED) {
            if (ctx.typeAnnotation() != null) {
                QualType qt =
                        checker.annotator.qualAnnotation(
                                ctx.typeAnnotation(),
                                checker.scopeOf(ctx),
                                Capability.Position.STORED);
                checker.walk.declaredCapabilities.put(ctx, qt.capability());
                ScopeNode bodyScope = checker.scopeOf(ctx);
                if (bodyScope != null && bodyScope.type != null) {
                    TypeNode.Member member = bodyScope.type.members.get(ctx.name());
                    if (member != null && member.descriptor != null) {
                        member.descriptor.capability = qt.capability();
                    }
                }
            }
            return Type.NULL;
        }
        Type declared = null;
        Capability declaredCap = null;
        if (ctx.typeAnnotation() != null) {
            Capability.Position pos =
                    (kind == LoweringTargets.DefKind.MEMBER
                                    || kind == LoweringTargets.DefKind.STATIC
                                    || ctx.isExport())
                            ? ScopeAnalysis.fieldPosition(
                                    ctx, kind != LoweringTargets.DefKind.MEMBER)
                            : Capability.Position.ANNOTATED_LOCAL;
            QualType qt =
                    checker.annotator.qualAnnotation(
                            ctx.typeAnnotation(), checker.scopeOf(ctx), pos);
            declared = qt.type();
            declaredCap = qt.capability();
            checker.walk.declaredCapabilities.put(ctx, declaredCap);
            if (kind == LoweringTargets.DefKind.MEMBER) {
                UniqueFields.checkDeclaration(checker, ctx, ctx.name(), ctx.isVar(), qt);
            }
            if (kind == LoweringTargets.DefKind.MEMBER || kind == LoweringTargets.DefKind.STATIC) {
                ScopeNode bodyScope = checker.scopeOf(ctx);
                if (bodyScope != null && bodyScope.type != null) {
                    TypeNode.Member member =
                            kind == LoweringTargets.DefKind.STATIC
                                    ? bodyScope.type.statics.get(ctx.name())
                                    : bodyScope.type.members.get(ctx.name());
                    if (member != null && member.descriptor != null) {
                        member.descriptor.capability = qt.capability();
                    }
                }
            }
        }
        if (kind == LoweringTargets.DefKind.MEMBER && ctx.value() == null) {
            return declared != null ? declared : Type.ERROR;
        }
        Type value =
                ctx.value() != null
                        ? ((declaredCap != null && declaredCap.isConst())
                                ? checker.checkBorrow(ctx.value(), declared)
                                : checker.check(ctx.value(), declared))
                        : Type.NULL;
        AstNode errorSite = ctx.value() != null ? ctx.value() : ctx;
        if (declared != null) {
            AstExpr val = ctx.value();
            if (kind == LoweringTargets.DefKind.DEFAULT
                    && declared != Type.ERROR
                    && ((val instanceof AstExpr.Fn && !(declared instanceof FunctionType))
                            || (val instanceof AstExpr.Overload
                                    && !(declared instanceof Type.Overloaded)))) {
                if (checker.algebra.assignable(value, declared)) {
                    checker.warn(
                            "An interface default must have a function type: " + ctx.name(),
                            ctx.typeAnnotation());
                } else if (declaredCap != null && declaredCap.isConst()) {
                    checker.subsumesBorrow(errorSite, ctx, value, declared);
                } else {
                    checker.subsumes(errorSite, ctx, value, declared);
                }
                checker.walk.samTargets.remove(ctx);
                return Type.ERROR;
            }
            if (declaredCap != null && declaredCap.isConst()) {
                checker.subsumesBorrow(errorSite, ctx, value, declared);
            } else {
                checker.subsumes(errorSite, ctx, value, declared);
            }
            if ((kind == LoweringTargets.DefKind.MEMBER || kind == LoweringTargets.DefKind.STATIC)
                    && checker.walk.samTargets.containsKey(ctx)) {
                ScopeNode bodyScope = checker.scopeOf(ctx);
                if (bodyScope != null && bodyScope.type != null) {
                    boolean isStatic = kind == LoweringTargets.DefKind.STATIC;
                    TypeNode.Member member =
                            isStatic
                                    ? bodyScope.type.statics.get(ctx.name())
                                    : bodyScope.type.members.get(ctx.name());
                    if (member != null && member.isMethod()) {
                        checker.callableTyper.demoteMemberToField(
                                bodyScope.type, member, ctx, isStatic);
                        checker.pass
                                .analysis
                                .hierarchy()
                                .setShape(bodyScope.type.ctx, bodyScope.type.shape());
                        checker.needsReResolve = true;
                    }
                }
            }
        } else {
            Type flowValue =
                    (ctx.isVar() || checker.isReassigned(ctx))
                            ? DimRefinementAlgebra.stripRefinementsForMutableVar(value)
                            : value;
            checker.callableTyper.flowInto(
                    ctx,
                    kind == LoweringTargets.DefKind.MEMBER
                            || kind == LoweringTargets.DefKind.STATIC,
                    flowValue,
                    errorSite,
                    ctx);
        }
        if (!ctx.isVar() && !checker.isReassigned(ctx) && ctx.value() != null) {
            Type effectiveType = declared != null ? declared : value;
            if (effectiveType != null && effectiveType != Type.ERROR) {
                if (Type.isDimCompatible(effectiveType)) {
                    checker.pathDims.recordLocalDimEquality(
                            ctx, ctx.name(), checker.pathDims.exprToDimExpr(ctx.value()));
                } else if (effectiveType instanceof InstanceType inst) {
                    if (!inst.dimRefinements().isEmpty()
                            || !inst.descriptor().dimConstraints.isEmpty()) {
                        checker.pathDims.registerInstancePathConstraints(
                                checker.pathDims.canonicalDeclPath(ctx, ctx.name()), inst);
                    }
                    checker.pathDims.recordConstructorDefAliases(
                            ctx, ctx.name(), ctx.value(), inst);
                }
            }
        }
        if (kind == LoweringTargets.DefKind.LEXICAL
                && ScopeAnalysis.isBuiltinTypeName(ctx.name())
                && (value instanceof Type.ClassValue || value instanceof Type.TypeAlias)
                && !(ctx.value() instanceof AstExpr.ClassDef
                        || ctx.value() instanceof AstExpr.InterfaceDef
                        || ctx.value() instanceof AstExpr.EnumDef
                        || ctx.value() instanceof AstExpr.TypeAlias)) {
            checker.warn(
                    "Built-in type name '" + ctx.name() + "' cannot be redefined as a type", ctx);
        }
        return value;
    }

    private Type visitClassExpression(AstExpr.ClassDef ctx) {
        TypeNode node = checker.pass.typeNodes.get(ctx);
        if (node != null) {
            for (int i = 0; i < node.constructors.size(); i++) {
                checker.constructorParameters(node.descriptor, i);
            }
            if (!ctx.whereConstraints().isEmpty()) {
                DependentRecordChecker.resolveWhereConstraints(
                        checker, node.descriptor, ctx.whereConstraints(), checker.scopeOf(ctx));
            }
            checker.checkConstructorOverloadConflicts(node);
        }
        return new Type.ClassValue(node.descriptor);
    }

    private Type visitInitExpression(AstExpr.Init ctx) {
        ScopeNode initScope = checker.scopeOf(ctx);
        if (initScope != null && initScope.type != null) {
            for (TypeNode.Constructor c : initScope.type.constructors) {
                if (c.ctx == ctx) {
                    checker.constructorParameters(initScope.type.descriptor, c.index);
                    break;
                }
            }
        }
        TypeEnv saved = checker.walk.env;
        checker.walk.env = saved.enterCallable();
        try {
            checker.stmt(ctx.body());
        } finally {
            checker.walk.env = saved;
        }
        return Type.NULL;
    }

    private Type visitInterfaceExpression(AstExpr.InterfaceDef ctx) {
        TypeNode node = checker.pass.typeNodes.get(ctx);
        if (node != null && !ctx.whereConstraints().isEmpty()) {
            DependentRecordChecker.resolveWhereConstraints(
                    checker, node.descriptor, ctx.whereConstraints(), checker.scopeOf(ctx));
        }
        return new Type.ClassValue(node.descriptor);
    }

    private Type visitParallelExpression(
            AstExpr.Parallel ctx, Type expected, TypeChecker.Role role) {
        TypeEnv outerEnv = checker.walk.env;
        for (AstExpr stmt : ctx.parallelBlock().expressions()) {
            checker.setEnv(outerEnv);
            if (stmt instanceof AstExpr.Def def) {
                Type branchType = visitDefExpression(def);
                Type declared =
                        def.typeAnnotation() != null ? checker.annotator.declaredType(def) : null;
                Type resultType = declared != null ? declared : branchType;
                if (checker.checkingEffects
                        && resultType != Type.ERROR
                        && !checker.modalKinds.isSend(resultType)) {
                    checker.warn(
                            "Parallel branch result '"
                                    + def.name()
                                    + "' is not Send: "
                                    + resultType,
                            def.value());
                }
            } else {
                checker.synth(stmt);
            }
        }
        checker.setEnv(outerEnv);
        if (ctx.joinBlock() != null) {
            return checker.type(ctx.joinBlock(), expected, role);
        }
        return Type.NULL;
    }

    private Type visitEnumExpression(AstExpr.EnumDef ctx) {
        TypeNode node = checker.pass.typeNodes.get(ctx);
        EnumChecker.checkEnum(checker, node, ctx);
        return new Type.ClassValue(node.descriptor);
    }

    private Type visitThisExpression(AstExpr.This ctx, TypeChecker.Role role) {
        Type result = checker.callableTyper.thisType(checker.facts.occurrenceScopes.get(ctx));
        if (result instanceof Type.ClassValue cv && !role.isClassSafe()) {
            TypeNode tn = checker.pass.typeNode(cv.descriptor());
            if (tn != null && tn.ctx instanceof AstExpr.ClassDef cls && checker.inFile(cls)) {
                checker.walk.nextEscapingTargets.add(cls);
            }
        }
        return result;
    }

    /**
     * {@code def name = type T} (BIP023): only as a def's value, which takes no annotation of its
     * own.
     */
    private Type visitTypeAlias(AstExpr.TypeAlias ctx) {
        if (!(checker.parent(ctx) instanceof AstExpr.Def def) || def.value() != ctx) {
            checker.warn(
                    "A type alias is the value of a def: type " + AstText.compact(ctx.aliased()),
                    ctx);
            return Type.ERROR;
        }
        if (def.typeAnnotation() != null) {
            checker.warn("A type alias takes no annotation: " + def.name(), def.typeAnnotation());
            return Type.ERROR;
        }
        return checker.annotator.aliasOf(def);
    }

    private Type visitIdent(AstExpr.Ident ctx, Type expected, TypeChecker.Role role) {
        Type result = resolveIdentUninstantiated(ctx);
        if (result instanceof Type.TypeAlias) {
            checker.warn("A type alias is not a value: " + ctx.name(), ctx);
            return Type.ERROR;
        }
        checker.callableTyper.checkSelectorEscape(ctx, result, role);
        if (result instanceof FunctionType fn
                && !fn.typeParameters().isEmpty()
                && !role.isCallee()) {
            result = checker.callSolver.instantiateFunctionValue(fn, ctx, ctx.name(), expected);
        }
        return result;
    }

    private Type visitSelect(AstExpr.Select ctx, Type expected, TypeChecker.Role role) {
        Type result = selectMemberUninstantiated(ctx);
        if (result instanceof Type.TypeAlias) {
            checker.warn("A type alias is not a value: " + AstText.compact(ctx), ctx);
            return Type.ERROR;
        }
        if (result instanceof Type.SeqMethod sm && !role.isCallee()) {
            if ((sm.receiver() instanceof Type.Array a && a.isRank1())
                    || (sm.receiver() instanceof Type.Slice s && s.isRank1())) {
                Type core =
                        org.babblelang.analysis.model.CoreMemberRegistry.memberType(
                                sm.receiver(), sm.name());
                if (core != null) {
                    result = core;
                }
            }
            if (result instanceof Type.SeqMethod) {
                checker.warn(
                        "Method '"
                                + sm.name()
                                + "' on "
                                + sm.receiver()
                                + " must be called directly",
                        ctx);
                return Type.ERROR;
            }
        }
        checker.callableTyper.checkSelectorEscape(ctx, result, role);
        if (result instanceof FunctionType fn
                && !fn.typeParameters().isEmpty()
                && !role.isCallee()) {
            result = checker.callSolver.instantiateFunctionValue(fn, ctx, ctx.member(), expected);
        }
        if (ctx.safe() && !Type.isUnresolved(result)) {
            return Type.nullable(result);
        }
        return result;
    }

    Type selectUninstantiated(AstExpr ctx) {
        if (ctx instanceof AstExpr.Ident id) {
            return resolveIdentUninstantiated(id);
        }
        if (ctx instanceof AstExpr.Select sel) {
            return selectMemberUninstantiated(sel);
        }
        return Type.ERROR;
    }

    private Type resolveIdentUninstantiated(AstExpr.Ident ctx) {
        String name = ctx.name();
        ScopeNode scope = checker.facts.occurrenceScopes.get(ctx);
        Object resolved = TypeChecker.resolveName(ctx, name, scope);
        if (resolved instanceof AstNode declaration) {
            if (declaration instanceof AstExpr.Def defCtx) {
                EnumScopes.EnumConstBinding enumConst = checker.pass.enumConstantDefs.get(defCtx);
                if (enumConst != null) {
                    return new InstanceType(enumConst.owner().descriptor);
                }
            }
            Type narrowed = checker.narrowing.narrowedType(declaration);
            return narrowed != null ? narrowed : checker.typeOfDeclaration(declaration);
        }
        AstExpr.Axiom axNode = checker.resolveBabbleAxiomNode(name, scope);
        if (axNode != null) {
            Type babbleAx = checker.resolveBabbleAxiom(name, scope);
            if (babbleAx != null && babbleAx != Type.ERROR) {
                String desc = LoweringAnalyzer.descriptor(babbleAx);
                if (desc != null) {
                    checker.walk.callChecks.put(ctx, desc);
                }
                return babbleAx;
            }
            return Type.ERROR;
        }
        if ("wasm".equals(name)) {
            Type wasmNs = checker.resolveWasmNamespace(scope);
            if (wasmNs != null) {
                return wasmNs;
            }
        }
        if ("flagset".equals(name)) {
            checker.pass
                    .analysis
                    .lowering()
                    .setBuiltinIdent(ctx, LoweringMetadata.BuiltinIdentKind.FLAGSET);
            return Type.CoreFlagSet.BARE;
        }
        if ("exception".equals(name)) {
            checker.pass
                    .analysis
                    .lowering()
                    .setBuiltinIdent(ctx, LoweringMetadata.BuiltinIdentKind.EXCEPTION);
            return new Type.JavaClassValue(BabbleException.class);
        }
        if (ScopeAnalysis.isBuiltinFactoryName(name)) {
            checker.pass
                    .analysis
                    .lowering()
                    .setBuiltinIdent(ctx, LoweringMetadata.BuiltinIdentKind.COLLECTION);
            return new Type.CoreCollection(name);
        }
        Type implicit = checker.operators.implicitType(name);
        if (implicit != null) {
            return implicit;
        }
        if (checker.isHostBinding(name)) {
            return Type.ANY;
        }
        TypeVar dimVar = checker.annotator.resolveTypeVar(name, ctx, scope);
        if (dimVar != null && dimVar.isDim()) {
            return Type.INT;
        }
        checker.warn("No such name: " + name, ctx);
        return Type.ERROR;
    }

    private Type selectMemberUninstantiated(AstExpr.Select ctx) {
        String name = ctx.member();
        AstExpr receiver = ctx.target();
        if (receiver instanceof AstExpr.Super superExpr) {
            TypeChecks.Provider provider = checker.pass.superProviders.get(superExpr);
            if (provider != null) {
                Type selfType =
                        checker.callableTyper.thisType(checker.facts.occurrenceScopes.get(ctx));
                if (provider.hasFunction() && provider.owner() instanceof TypeNode parentNode) {
                    TypeNode.Member defaultMember = parentNode.members.get(provider.name());
                    Type fnType =
                            defaultMember != null
                                    ? checker.memberType(parentNode, defaultMember)
                                    : Type.ERROR;
                    if (selfType instanceof InstanceType selfInst) {
                        Type projected =
                                checker.algebra.projectToBabble(selfInst, parentNode.descriptor);
                        if (projected instanceof InstanceType projInst) {
                            return checker.algebra.substitute(
                                    fnType, checker.algebra.instanceEnv(projInst));
                        }
                    }
                    return fnType;
                }
                if (provider.owner() instanceof Class<?> javaInterface) {
                    Type projected = checker.algebra.projectToJava(selfType, javaInterface);
                    List<Type> typeArgs =
                            projected instanceof JavaInstanceType ji
                                    ? ji.typeArguments()
                                    : List.of();
                    return new JavaMethodType(javaInterface, typeArgs, provider.name());
                }
            }
            return Type.ERROR;
        }
        if (ctx.safe()) {
            Type receiverType = checker.synth(receiver, TypeChecker.Role.SELECTOR_RECEIVER);
            if (Type.isUnresolved(receiverType)) {
                return receiverType == Type.NOTHING ? Type.NOTHING : Type.ERROR;
            }
            if (!canBeNull(receiverType)) {
                checker.warn("Not nullable: " + AstText.compact(receiver), ctx);
                return Type.ERROR;
            }
            Type target = receiverType == Type.NULL ? Type.NULL : Type.withoutNull(receiverType);
            return checker.members.member(
                    target, name, receiver instanceof AstExpr.This, ctx, receiver);
        }
        if (receiver instanceof AstExpr.CoreScalar sr) {
            Type scalarStatic =
                    org.babblelang.analysis.model.CoreMemberRegistry.scalarStaticMemberType(
                            sr.kind().keyword(), name);
            if (scalarStatic != null) {
                checker.synth(receiver, TypeChecker.Role.SELECTOR_RECEIVER);
                return scalarStatic;
            }
        }
        Type memberType =
                checker.members.member(
                        checker.synth(receiver, TypeChecker.Role.SELECTOR_RECEIVER),
                        name,
                        receiver instanceof AstExpr.This,
                        ctx,
                        receiver);
        if (memberType != Type.ERROR && !Type.isUnresolved(memberType)) {
            Type narrowed = checker.narrowing.narrowedFieldChain(ctx);
            if (narrowed != null) {
                return narrowed;
            }
        }
        return memberType;
    }

    private Type visitCall(AstExpr.Call ctx, Type expected) {
        if (ctx.callee() instanceof AstExpr.Select safeSelector && safeSelector.safe()) {
            Type callee = selectMemberUninstantiated(safeSelector);
            // A receiver that never yields a value: nothing, not nothing? (which is null).
            checker.walk.types.put(
                    safeSelector, Type.isUnresolved(callee) ? callee : Type.nullable(callee));
            Type result = TupleTypeChecker.tryCheckDirectTupleGet(checker, ctx);
            if (result == null) {
                result = checker.callSolver.call(callee, ctx, expected, true);
                for (AstExpr.CallArg argument : ctx.args()) {
                    checker.synth(argument.value());
                }
                return Type.isUnresolved(result) ? result : Type.nullable(result);
            }
            return result;
        }
        if (ctx.callee() instanceof AstExpr.This thisExpr) {
            ScopeNode initScope = BlockScopes.directInitScope(checker.occurrenceScopeOf(thisExpr));
            if (initScope != null && initScope.kind == ScopeNode.Kind.INIT_BODY) {
                TypeNode node = initScope.type;
                List<TypeVar> vars = checker.annotator.typeVarsOf(node);
                Type classVal =
                        vars.isEmpty()
                                ? new Type.ClassValue(node.descriptor)
                                : new Type.ClassValue(node.descriptor, List.copyOf(vars));
                checker.walk.types.put(thisExpr, classVal);
                Type result =
                        checker.callSolver.callDelegatingConstructor(
                                node.descriptor, vars, ctx, expected);
                for (AstExpr.CallArg argument : ctx.args()) {
                    checker.synth(argument.value());
                }
                return result;
            }
        }
        Type callee = checker.synth(ctx.callee(), TypeChecker.Role.CALLEE);
        ModuleInterface module = checker.pass.modules.get(ctx);
        Type result;
        if (module != null) {
            for (AstExpr.CallArg argument : ctx.args()) {
                checker.synth(argument.value());
            }
            result = new Type.Module(module.descriptor());
        } else if (isUnshadowedImport(ctx.callee())
                && ctx.args().size() == 1
                && ctx.args().getFirst().label() == null
                && !ctx.args().getFirst().spread()
                && ctx.args().getFirst().value() instanceof AstExpr.StringLit string) {
            checker.synth(string);
            String target = string.value();
            result =
                    org.babblelang.runtime.jvm.Module.isBabbleModulePath(target)
                            ? Type.ANY
                            : new Type.JavaPackage(target);
        } else {
            Type tupleGet = TupleTypeChecker.tryCheckDirectTupleGet(checker, ctx);
            if (tupleGet != null) {
                result = tupleGet;
            } else {
                result = checker.callSolver.call(callee, ctx, expected, true);
                for (AstExpr.CallArg argument : ctx.args()) {
                    checker.synth(argument.value());
                }
            }
        }
        result = ArraySliceCallTyping.postCheckRank1CoreCall(checker, ctx, result);
        return StaticScalarBounds.refineRangeStepCall(checker, ctx, result);
    }

    private boolean isUnshadowedImport(AstExpr expression) {
        if (expression instanceof AstExpr.Ident id) {
            String name = id.name();
            return (name.equals("import") || name.equals("importe"))
                    && TypeChecker.resolveName(id, name, checker.facts.occurrenceScopes.get(id))
                            == null;
        }
        return false;
    }

    /** The role of a parenthesized block's last expression: the block's own if it is alone. */
    private static TypeChecker.Role blockRole(AstExpr.Block block, TypeChecker.Role role) {
        return block.expressions().size() == 1
                ? role
                : (role == TypeChecker.Role.STATEMENT
                        ? TypeChecker.Role.STATEMENT
                        : TypeChecker.Role.VALUE);
    }

    private Type visitBlock(
            AstExpr.Block ctx, Type expected, TypeChecker.Role role, boolean borrowExpected) {
        List<AstExpr> statements = ctx.expressions();
        if (statements.isEmpty()) {
            return Type.NULL;
        }
        TypeEnv blockEntryEnv = checker.walk.env;
        TypeChecker.Role lastRole = blockRole(ctx, role);
        Type type = Type.NULL;
        try {
            for (int i = 0; i < statements.size(); i++) {
                AstExpr statement = statements.get(i);
                type =
                        i == statements.size() - 1
                                ? checker.type(statement, expected, lastRole, borrowExpected)
                                : checker.stmt(statement);
                if (i < statements.size() - 1 && statement instanceof AstExpr.If ifCtx) {
                    Type thenType = checker.walk.types.getOrDefault(ifCtx.thenBlock(), Type.ERROR);
                    AstExpr otherwise = ifCtx.elseBranch();
                    Type elseType =
                            otherwise != null
                                    ? checker.walk.types.getOrDefault(otherwise, Type.ERROR)
                                    : Type.NULL;
                    if (thenType == Type.NOTHING && elseType != Type.NOTHING) {
                        TypeEnv.Refinement ref = checker.narrowing.extractRefinement(ifCtx.test());
                        if (otherwise != null) {
                            ref = ref.without(checker.narrowing.assignedLocals(otherwise));
                        }
                        checker.walk.env =
                                checker.walk.env.apply(ref.whenFalse(), ref.whenFalseDims());
                    } else if (elseType == Type.NOTHING && thenType != Type.NOTHING) {
                        TypeEnv.Refinement ref =
                                checker.narrowing
                                        .extractRefinement(ifCtx.test())
                                        .without(
                                                checker.narrowing.assignedLocals(
                                                        ifCtx.thenBlock()));
                        checker.walk.env =
                                checker.walk.env.apply(ref.whenTrue(), ref.whenTrueDims());
                    }
                }
            }
            ScopeNode blockScope = checker.pass.scopeNodes.get(ctx);
            if (blockScope != null
                    && blockScope.kind == ScopeNode.Kind.BLOCK
                    && !blockScope.names.isEmpty()) {
                Set<AstNode> locals = Collections.newSetFromMap(new IdentityHashMap<>());
                locals.addAll(blockScope.names.values());
                type = checker.pathDims.widenDepartingLocals(type, locals, ctx);
            }
            return type;
        } finally {
            checker.walk.env =
                    TypeEnv.joinBranches(
                            blockEntryEnv, checker.walk.env, blockEntryEnv, checker.algebra);
        }
    }

    /**
     * As {@code Operators.negate}: byte/short/int -> int, long -> long, float -> float, double ->
     * double; folds negated literals.
     */
    private Type visitNegate(AstExpr.Negate ctx, Type expected) {
        AstExpr opExpr = ctx.operand();
        Type negatedLit =
                switch (opExpr) {
                    case AstExpr.IntLit l -> checkIntLiteral(ctx, l.rawText(), true, expected);
                    case AstExpr.LongLit l -> checkLongLiteral(ctx, l.rawText(), true);
                    case AstExpr.DoubleLit l ->
                            checkDoubleLiteral(ctx, l.rawText(), true, expected);
                    case AstExpr.Float16Lit l ->
                            HalfFloatTypes.checkFloat16Literal(checker, ctx, l.rawText(), true);
                    case AstExpr.BFloat16Lit l ->
                            HalfFloatTypes.checkBFloat16Literal(checker, ctx, l.rawText(), true);
                    case AstExpr.FloatLit l -> checkFloatLiteral(ctx, l.rawText(), true);
                    default -> null;
                };
        if (negatedLit != null) {
            checker.walk.types.put(opExpr, negatedLit);
            return negatedLit;
        }
        Type operand = checker.synth(opExpr);
        if (operand == Type.NOTHING) {
            return Type.NOTHING;
        }
        if (operand instanceof Type.Tensor) {
            return TensorCallTyping.unaryOp(checker, ctx, operand);
        }
        if (operand instanceof InstanceType) {
            return checker.operators.operatorCall(
                    operand, Operators.NEGATE, null, null, ctx, AstText.compact(opExpr));
        }
        if (operand instanceof Type.Union union) {
            if (Type.containsNull(union)) {
                checker.operators.number(operand, opExpr);
                return Type.ERROR;
            }
            boolean allNumericOrInstance =
                    union.members().stream()
                            .allMatch(m -> m instanceof InstanceType || OperatorTypes.isNumeric(m));
            if (!allNumericOrInstance) {
                checker.operators.number(operand, opExpr);
                return Type.ERROR;
            }
            List<Type> results = new ArrayList<>(union.members().size());
            for (Type m : union.members()) {
                if (m instanceof InstanceType) {
                    Type r =
                            checker.operators.operatorCall(
                                    m, Operators.NEGATE, null, null, ctx, AstText.compact(opExpr));
                    if (r == Type.ERROR) {
                        return Type.ERROR;
                    }
                    results.add(r);
                } else {
                    results.add(OperatorTypes.negateResult(m));
                }
            }
            return Type.union(results);
        }
        if (!checker.operators.number(operand, opExpr) || Type.isUnresolved(operand)) {
            return Type.ERROR;
        }
        return OperatorTypes.negateResult(operand);
    }

    /** {@code ~a}: byte/short/int -> int, long -> long, or instance {@code a.bitNot()}. */
    private Type visitBitNot(AstExpr.BitNot ctx) {
        AstExpr opExpr = ctx.operand();
        Type operand = checker.synth(opExpr);
        if (operand == Type.NOTHING) {
            return Type.NOTHING;
        }
        if (operand instanceof Type.FlagSet fs) {
            return fs;
        }
        if (operand instanceof InstanceType) {
            return checker.operators.operatorCall(
                    operand, Operators.BIT_NOT, null, null, ctx, AstText.compact(opExpr));
        }
        if (operand instanceof Type.Union union) {
            if (Type.containsNull(union)) {
                checker.operators.integer(operand, AstText.compact(opExpr), opExpr);
                return Type.ERROR;
            }
            boolean allIntOrInstance =
                    union.members().stream()
                            .allMatch(
                                    m -> m instanceof InstanceType || OperatorTypes.isIntegral(m));
            if (!allIntOrInstance) {
                checker.operators.integer(operand, AstText.compact(opExpr), opExpr);
                return Type.ERROR;
            }
            List<Type> results = new ArrayList<>(union.members().size());
            for (Type m : union.members()) {
                if (m instanceof InstanceType) {
                    Type r =
                            checker.operators.operatorCall(
                                    m, Operators.BIT_NOT, null, null, ctx, AstText.compact(opExpr));
                    if (r == Type.ERROR) {
                        return Type.ERROR;
                    }
                    results.add(r);
                } else {
                    results.add(OperatorTypes.integralUnaryResult(m));
                }
            }
            return Type.union(results);
        }
        if (!checker.operators.integer(operand, AstText.compact(opExpr), opExpr)
                || Type.isUnresolved(operand)) {
            return Type.ERROR;
        }
        return OperatorTypes.integralUnaryResult(operand);
    }

    private Type visitNullCoalesce(
            AstExpr.NullCoalesce ctx,
            Type expected,
            TypeChecker.Role role,
            boolean borrowExpected) {
        boolean used = role.isUsed();
        Type rightExpected =
                expected != null && expected != Type.ERROR && expected != Type.NOTHING && used
                        ? expected
                        : null;
        Type leftExpected = rightExpected != null ? Type.nullable(rightExpected) : null;
        Type leftType =
                checker.type(ctx.left(), leftExpected, TypeChecker.Role.VALUE, borrowExpected);
        TypeEnv baseEnv = checker.walk.env;
        if (leftType == Type.NOTHING) {
            checker.type(ctx.right(), rightExpected, role, borrowExpected);
            checker.walk.env = baseEnv;
            return Type.NOTHING;
        }
        if (leftType == Type.ERROR) {
            checker.type(ctx.right(), rightExpected, role, borrowExpected);
            checker.walk.env = baseEnv;
            return Type.ERROR;
        }
        if (!canBeNull(leftType)) {
            checker.warn("Not nullable: " + AstText.compact(ctx.left()), ctx);
            checker.type(ctx.right(), rightExpected, role, borrowExpected);
            checker.walk.env = baseEnv;
            return Type.ERROR;
        }
        if (leftType == Type.NULL) {
            checker.analysisWarn("Left-hand side of 'otherwise' is always null", ctx.left());
        }

        TypeEnv.PathKey lhsPath = checker.narrowing.narrowablePath(ctx.left());
        if (lhsPath != null && leftType != Type.NULL) {
            checker.walk.env = baseEnv.apply(Map.of(lhsPath, Type.NULL));
        }
        Type rightType = checker.type(ctx.right(), rightExpected, role, borrowExpected);
        TypeEnv rightEnv = checker.walk.env;

        Type nonNullLeft = leftType == Type.NULL ? Type.NOTHING : Type.knownNonNull(leftType);
        if (leftType == Type.NULL) {
            checker.walk.env = rightEnv;
        } else if (rightType == Type.NOTHING) {
            checker.walk.env = baseEnv;
            if (lhsPath != null && nonNullLeft != Type.NOTHING) {
                checker.walk.env = baseEnv.apply(Map.of(lhsPath, nonNullLeft));
            }
        } else {
            checker.walk.env = TypeEnv.joinBranches(baseEnv, baseEnv, rightEnv, checker.algebra);
        }

        if (rightType == Type.ERROR) {
            return Type.ERROR;
        }
        if (expected != null && expected != Type.ERROR && used) {
            if (leftType != Type.NULL) {
                if (borrowExpected) {
                    checker.subsumesBorrow(ctx.left(), nonNullLeft, expected);
                } else {
                    checker.subsumes(ctx.left(), nonNullLeft, expected);
                }
            }
            if (borrowExpected) {
                checker.subsumesBorrow(ctx.right(), rightType, expected);
            } else {
                checker.subsumes(ctx.right(), rightType, expected);
            }
            return expected;
        }
        if (leftType == Type.NULL) {
            return rightType;
        }
        if (rightType == Type.NOTHING) {
            return nonNullLeft;
        }
        Type joined = checker.algebra.join(nonNullLeft, rightType);
        if (joined == null) {
            if (!used) {
                return Type.NULL;
            }
            checker.warn(
                    "Type error: the branches of otherwise have different types: "
                            + nonNullLeft
                            + " and "
                            + rightType,
                    ctx);
            return Type.ERROR;
        }
        checker.coerce(ctx.left(), nonNullLeft, joined);
        checker.coerce(ctx.right(), rightType, joined);
        return joined;
    }

    private Type visitRangeExpression(AstExpr.Range ctx, Type expected) {
        Type expectedElem = null;
        if (expected != null && expected != Type.ERROR && expected != Type.NOTHING) {
            expectedElem = Type.rangeElement(Type.withoutNull(expected));
        }
        Type left =
                expectedElem != null
                        ? checker.check(ctx.left(), expectedElem)
                        : checker.synth(ctx.left());
        // §3.4: `1..10.step(5)` / `0..<n.reversed()` parses as `1..(10.step(5))` because member
        // access binds tighter than `..`/`..<`. When the bound's receiver lacks the member and
        // `range of T` has it, suggest parenthesizing the range.
        AstExpr.Select unparenSel = findUnparenthesizedRangeSelector(ctx.right());
        if (unparenSel != null) {
            String mName = unparenSel.member();
            if (org.babblelang.analysis.model.CoreMemberRegistry.isRangeSpecificMember(mName)) {
                Type recvType = checker.synth(unparenSel.target());
                if (recvType != Type.ERROR
                        && !Type.isUnresolved(recvType)
                        && !checker.members.hasMember(recvType, mName)) {
                    String recvText = AstText.compact(unparenSel.target());
                    String rightText = AstText.compact(ctx.right());
                    int dotIdx =
                            recvText.length() < rightText.length()
                                            && rightText.charAt(recvText.length()) == '.'
                                    ? recvText.length()
                                    : rightText.indexOf("." + mName);
                    String suffix =
                            dotIdx >= 0 && dotIdx < rightText.length()
                                    ? rightText.substring(dotIdx)
                                    : "." + mName;
                    String opText = ctx.inclusive() ? ".." : "..<";
                    String suggestion =
                            "(" + AstText.compact(ctx.left()) + opText + recvText + ")" + suffix;
                    checker.warn(
                            "No such member: " + mName + ". Parenthesize the range: " + suggestion,
                            ctx.right());
                    AstExpr mark = ctx.right();
                    while (mark != null) {
                        checker.walk.types.put(mark, Type.ERROR);
                        if (mark == unparenSel) {
                            break;
                        }
                        if (mark instanceof AstExpr.Call c) {
                            mark = c.callee();
                        } else if (mark instanceof AstExpr.Select s) {
                            mark = s.target();
                        } else {
                            break;
                        }
                    }
                    return Type.ERROR;
                }
            }
        }
        Type right =
                expectedElem != null
                        ? checker.check(ctx.right(), expectedElem)
                        : checker.synth(ctx.right());
        if (left == Type.ERROR
                || right == Type.ERROR
                || Type.isUnresolved(left)
                || Type.isUnresolved(right)) {
            return Type.ERROR;
        }
        if (Type.containsNull(left)) {
            checker.warn("Range bound cannot be null: " + left, ctx.left());
            return Type.ERROR;
        }
        if (Type.containsNull(right)) {
            checker.warn("Range bound cannot be null: " + right, ctx.right());
            return Type.ERROR;
        }
        if (Type.isNumericScalar(left) && Type.isNumericScalar(right)) {
            Type.Simple elem = HalfFloatTypes.commonRangeNumeric(left, right);
            checker.coerce(ctx.left(), left, elem);
            checker.coerce(ctx.right(), right, elem);
            return StaticScalarBounds.refineDiscreteRangeType(checker, ctx, elem);
        }
        if (Type.unrefined(left) == Type.CHAR && Type.unrefined(right) == Type.CHAR) {
            return StaticScalarBounds.refineDiscreteRangeType(checker, ctx, Type.CHAR);
        }
        if (left instanceof InstanceType li
                && right instanceof InstanceType ri
                && li.descriptor().isEnum()
                && li.descriptor() == ri.descriptor()) {
            return new JavaInstanceType(Range.class, List.of(left));
        }
        if (OperatorTypes.comparable(left, right)) {
            Type elem;
            if (left.equals(right)) {
                elem = left;
            } else if (checker.algebra.assignable(left, right)) {
                elem = right;
            } else if (checker.algebra.assignable(right, left)) {
                elem = left;
            } else {
                elem = checker.algebra.join(left, right);
            }
            if (elem != null && elem != Type.ERROR) {
                return new JavaInstanceType(Range.class, List.of(elem));
            }
        }
        checker.warn("Not comparable: " + left + " and " + right, ctx);
        return Type.ERROR;
    }

    private static AstExpr.Select findUnparenthesizedRangeSelector(AstExpr expr) {
        AstExpr cur = expr;
        AstExpr.Select innermost = null;
        while (true) {
            if (cur instanceof AstExpr.Call call) {
                cur = call.callee();
            } else if (cur instanceof AstExpr.Select sel && !sel.safe()) {
                innermost = sel;
                cur = sel.target();
            } else {
                break;
            }
        }
        return innermost;
    }

    private Type visitIsExpression(AstExpr.Is ctx) {
        Type source = checker.synth(ctx.expr());
        Type target = checker.diag.resolveIsTarget(ctx);
        if (target != Type.ERROR && checker.diag.isUncheckedArrayCheck(source, target)) {
            checker.analysisWarn("Unchecked cast: " + target, ctx);
        } else {
            EqualityAndTestChecks.checkIsTest(checker, ctx, source, target);
        }
        return Type.BOOL;
    }

    private Type visitNonNullAssertion(AstExpr.NonNull ctx) {
        Type source = checker.synth(ctx.target());
        if (source == Type.ERROR || source == Type.NOTHING) {
            return source;
        }
        if (source == Type.NULL) {
            checker.warn("Type error: expected any, got null", ctx.target());
            return Type.ERROR;
        }
        if (!Type.admitsNull(source)) {
            checker.analysisWarn("Redundant non-null assertion: " + source, ctx);
            return source;
        }
        Type nonNull = Type.knownNonNull(source);
        checker.pass.analysis.lowering().setNonNullAssertionTarget(ctx, nonNull.toString());
        return nonNull;
    }

    private Type visitCoreScalarRef(AstExpr.CoreScalar ctx) {
        String name = ctx.kind().keyword();
        ScopeNode scope = checker.scopeOf(ctx);
        if (checker.resolveBabbleAxiomNode(name, scope) != null) {
            Type babbleAx = checker.resolveBabbleAxiom(name, scope);
            return babbleAx != null ? babbleAx : Type.ERROR;
        }
        Type implicit = checker.operators.implicitType(name);
        if (implicit != null) {
            return implicit;
        }
        if (checker.isHostBinding(name)) {
            return Type.ANY;
        }
        checker.warn("No such name: " + name, ctx);
        return Type.ERROR;
    }

    private Type visitAsExpression(AstExpr.As ctx) {
        Type source = checker.synth(ctx.expr());
        Type target = checker.annotator.annotation(ctx.targetType(), checker.scopeOf(ctx), true);
        if (target == Type.ERROR) {
            return Type.ERROR;
        }
        boolean hasExplicitCap =
                ScopeAnalysis.capPrefixOf(ctx.targetType()) != null
                        || checker.annotator.aliasCapability(ctx.targetType(), checker.scopeOf(ctx))
                                != null;
        if (hasExplicitCap) {
            Capability cap =
                    checker.annotator.resolveTypeCapability(
                            ctx.targetType(),
                            target,
                            checker.scopeOf(ctx),
                            Capability.Position.ANNOTATED_LOCAL);
            checker.walk.declaredCapabilities.put(ctx, cap);
        }
        if (TypeCheckDiagnostics.findErasedGenericName(target) != null) {
            checker.warn("Cannot cast to parameterized type: " + target, ctx.targetType());
            return Type.ERROR;
        }
        if (target != null
                && Type.anyMatch(
                        target, t -> t instanceof TypeVar tv && tv.kind() == TypeVar.Kind.TYPE)) {
            checker.warn("Cannot cast to type parameter: " + target, ctx.targetType());
            return Type.ERROR;
        }
        if (Type.containsParallelMarker(target)) {
            checker.warn("Cannot cast to erased parallelism marker: " + target, ctx.targetType());
            return Type.ERROR;
        }
        if (containsFunction(target)) {
            checker.warn("Cannot cast to a function type", ctx.targetType());
            return target;
        }
        if (!checker.algebra.canCast(source, target)) {
            checker.reportTypeMismatch(source, target, ctx.expr());
        } else {
            if (checker.algebra.alwaysIs(source, target) && !hasExplicitCap) {
                checker.analysisWarn("Redundant cast: " + target, ctx);
            } else if (checker.diag.isUncheckedArrayCheck(source, target)) {
                checker.analysisWarn("Unchecked cast: " + target, ctx);
            }
            JavaTypeBridge.JavaSamResolution.Valid valid =
                    checker.callableTyper.resolveSamTargetForAs(source, target);
            if (valid != null) {
                checker.walk.asSamTargets.put(ctx, valid.toTarget());
            }
        }
        checker.pass.analysis.lowering().setCheckedType(ctx, LoweringAnalyzer.descriptor(target));
        Type targetBase = Type.withoutNull(target);
        if (targetBase instanceof InstanceType inst && !inst.dimRefinements().isEmpty()) {
            checker.pass.analysis.lowering().setDimRefinements(ctx, inst.dimRefinements());
        } else if (targetBase instanceof Type.Tensor ten
                && PathDimTransforms.shapeHasPath(ten.shape())) {
            checker.pass.analysis.lowering().setTensorCheckShape(ctx, ten.shape());
        } else if (targetBase instanceof Type.Array arr
                && PathDimTransforms.shapeHasPath(arr.shape())) {
            checker.pass.analysis.lowering().setTensorCheckShape(ctx, arr.shape());
        } else if (targetBase instanceof Type.Slice sl
                && PathDimTransforms.shapeHasPath(sl.shape())) {
            checker.pass.analysis.lowering().setTensorCheckShape(ctx, sl.shape());
        }
        return target;
    }

    private Type visitBooleanOp(AstExpr.BoolOpExpr ctx) {
        Type leftType = checker.synth(ctx.left());
        TypeEnv saved = checker.walk.env;
        TypeEnv.Refinement leftRef = checker.narrowing.extractRefinement(ctx.left());
        Map<TypeEnv.PathKey, Type> rightGuard =
                ctx.op() == AstExpr.BoolOp.AND ? leftRef.whenTrue() : leftRef.whenFalse();
        if (!StaticScalarBounds.isBoundsOnlyRefinement(checker, rightGuard, saved)
                && checker.inFile(ctx)) {
            checker.pass.analysis.lowering().markLogicRightNarrowed(ctx);
        }
        checker.walk.env = saved.apply(rightGuard);
        try {
            checker.synth(ctx.right());
        } finally {
            checker.walk.env =
                    TypeEnv.joinBranches(saved, checker.walk.env, saved, checker.algebra);
        }
        NumericAndBitwiseBugChecker.checkOperatorPrecedence(
                checker, ctx.op(), ctx, ctx.left(), ctx.right(), leftType);
        return Type.BOOL;
    }

    private Type visitFunctionLiteral(AstExpr.Fn ctx, Type expected) {
        checker.recordFunction(ctx);
        TypeEnv saved = checker.walk.env;
        checker.walk.env = saved.enterCallable();
        List<DimConstraint> dimCons = checker.annotator.dimConstraintsOf(ctx);
        if (!dimCons.isEmpty()) {
            checker.dimConstraintStack.push(dimCons);
        }
        FunctionType sig;
        try {
            sig = checker.signature(ctx, expected);
            checker.walk.types.put(ctx, sig);
            if (ctx.body() != null
                    && !checker.walk.types.containsKey(ctx.body())
                    && (ctx.returnType() == null || checker.results.isEmpty())) {
                if (CallableTyper.isExplicitVoidReturn(ctx)) {
                    checker.synth(ctx.body(), TypeChecker.Role.STATEMENT);
                } else if (checker.callableTyper.expectedReturnIsBorrow(ctx)) {
                    checker.checkBorrow(ctx.body(), checker.callableTyper.expectedReturnType(ctx));
                } else {
                    checker.check(ctx.body(), checker.callableTyper.expectedReturnType(ctx));
                }
            }
        } finally {
            if (!dimCons.isEmpty()) {
                checker.dimConstraintStack.pop();
            }
            checker.walk.env = saved;
        }
        return sig;
    }

    private Type visitOverloadExpression(AstExpr.Overload ctx) {
        String ownerName = overloadExprOwnerName(ctx);
        List<FunctionType> alts = new ArrayList<>();
        List<AstExpr.Fn> flatLiterals = new ArrayList<>();
        List<AstExpr.Fn> pendingBodies = new ArrayList<>();
        boolean failed = false;
        for (AstExpr op : ctx.alternatives()) {
            if (op instanceof AstExpr.Fn lit) {
                checker.recordFunction(lit);
                boolean litMissing = false;
                for (AstExpr.Param param : lit.params()) {
                    if (param.type() == null) {
                        checker.warn("Missing type: " + param.name(), param);
                        litMissing = true;
                    }
                }
                if (lit.returnType() == null) {
                    checker.warn("Missing type: return type of overload alternative", lit);
                    litMissing = true;
                }
                if (litMissing) {
                    failed = true;
                    continue;
                }
                FunctionType sig = checker.signature(lit, null);
                checker.walk.types.put(lit, sig);
                alts.add(sig);
                flatLiterals.add(checker.inFile(lit) ? lit : null);
                pendingBodies.add(lit);
            } else {
                Type t = checker.synth(op);
                if (t == Type.ERROR) {
                    failed = true;
                } else if (t instanceof FunctionType fn) {
                    alts.add(fn);
                    AstExpr.Fn lit = checker.walk.functionLiterals.get(fn);
                    flatLiterals.add(lit != null && checker.inFile(lit) ? lit : null);
                } else if (t instanceof Type.Overloaded nested) {
                    alts.addAll(nested.alternatives());
                    List<AstExpr.Fn> nestedLits = checker.callableTyper.resolveOverloadLiterals(op);
                    if (nestedLits != null && nestedLits.size() == nested.alternatives().size()) {
                        flatLiterals.addAll(nestedLits);
                    } else {
                        for (int i = 0; i < nested.alternatives().size(); i++) {
                            flatLiterals.add(null);
                        }
                    }
                } else {
                    checker.warn("Type error: expected function, got " + t, op);
                    failed = true;
                }
            }
        }
        Type result = Type.ERROR;
        if (!failed) {
            String ambig = OverloadSolver.checkWellFormed(checker.algebra, ownerName, alts);
            if (ambig != null) {
                checker.warn(ambig, ctx);
            } else {
                Type.Overloaded ovType = new Type.Overloaded(alts);
                checker.walk.types.put(ctx, ovType);
                checker.walk.overloadAltLiterals.put(
                        ctx, Collections.unmodifiableList(flatLiterals));
                result = ovType;
            }
        }
        // Type literal bodies after registering the overload set type so recursive calls to the
        // set resolve.
        for (AstExpr.Fn lit : pendingBodies) {
            if (lit.body() != null && !checker.walk.types.containsKey(lit.body())) {
                typeFunctionBody(lit);
            }
        }
        return result;
    }

    private void typeFunctionBody(AstExpr.Fn lit) {
        TypeEnv saved = checker.walk.env;
        checker.walk.env = saved.enterCallable();
        List<DimConstraint> dimCons = checker.annotator.dimConstraintsOf(lit);
        if (!dimCons.isEmpty()) {
            checker.dimConstraintStack.push(dimCons);
        }
        try {
            if (CallableTyper.isExplicitVoidReturn(lit)) {
                checker.synth(lit.body(), TypeChecker.Role.STATEMENT);
            } else {
                if (checker.callableTyper.expectedReturnIsBorrow(lit)) {
                    checker.checkBorrow(lit.body(), checker.callableTyper.expectedReturnType(lit));
                } else {
                    checker.check(lit.body(), checker.callableTyper.expectedReturnType(lit));
                }
            }
        } finally {
            if (!dimCons.isEmpty()) {
                checker.dimConstraintStack.pop();
            }
            checker.walk.env = saved;
        }
    }

    private String overloadExprOwnerName(AstExpr.Overload ctx) {
        if (checker.parent(ctx) instanceof AstExpr.Def def && ScopeAnalysis.isDefValue(def, ctx)) {
            return def.name();
        }
        return "overload";
    }

    private Type visitRecurse(AstExpr.Recurse ctx, Type expected, TypeChecker.Role role) {
        AstExpr.Fn function = checker.enclosingFunction(ctx);
        if (function == null) {
            return Type.ERROR;
        }
        if (checker.inFile(function) && !role.isCallee()) {
            checker.walk.nextEscapingTargets.add(function);
        }
        if (checker.results.isInferring(function)) {
            return checker.recursiveSignature(function);
        }
        return checker.signature(function, expected);
    }

    private Type contextualNumericTarget(Type expected) {
        if (expected == null || expected == Type.ERROR) {
            return null;
        }
        Type base = Type.unrefined(Type.withoutNull(expected));
        return Type.isNumericScalar(base) ? base : null;
    }

    private Type checkIntLiteral(AstNode ctx, String digits, boolean negated, Type expected) {
        if (negated && NumericLiterals.isZeroInteger(digits)) {
            NumericAndBitwiseBugChecker.checkNegativeZeroInt(checker, ctx, false);
        }
        String full = negated ? "-" + digits : digits;
        Type target = contextualNumericTarget(expected);
        if (target == Type.BYTE) {
            try {
                checker.walk.resolvedLiterals.put(ctx, NumericLiterals.parseByte(digits, negated));
            } catch (NumberFormatException e) {
                checker.warn("Out of byte range: " + full, ctx);
            }
            return Type.BYTE;
        }
        if (target == Type.SHORT) {
            try {
                checker.walk.resolvedLiterals.put(ctx, NumericLiterals.parseShort(digits, negated));
            } catch (NumberFormatException e) {
                checker.warn("Out of short range: " + full, ctx);
            }
            return Type.SHORT;
        }
        if (target == Type.FLOAT16 || target == Type.BFLOAT16) {
            return HalfFloatTypes.adaptIntLiteral(checker, ctx, digits, negated, target);
        }
        if (target == Type.LONG) {
            if (!negated && ctx instanceof AstExpr.IntLit lit && lit.valid()) {
                checker.walk.resolvedLiterals.put(ctx, (long) lit.parsed());
                return Type.LONG;
            }
            if (NumericLiterals.isNonDecimal(digits)) {
                try {
                    int intVal = NumericLiterals.parseInt(digits, negated);
                    checker.walk.resolvedLiterals.put(ctx, (long) intVal);
                } catch (NumberFormatException e) {
                    checker.warn("Integer out of range: " + full, ctx);
                }
            } else {
                try {
                    checker.walk.resolvedLiterals.put(
                            ctx, NumericLiterals.parseLong(digits, negated));
                } catch (NumberFormatException e) {
                    checker.warn("Out of long range: " + full, ctx);
                }
            }
            return Type.LONG;
        }
        if (!negated && ctx instanceof AstExpr.IntLit lit) {
            if (!lit.valid()) {
                checker.warn("Integer out of range: " + full, ctx);
            }
            return Type.INT;
        }
        try {
            int val = NumericLiterals.parseInt(digits, negated);
            if (negated) {
                checker.walk.resolvedLiterals.put(ctx, val);
            }
        } catch (NumberFormatException e) {
            checker.warn("Integer out of range: " + full, ctx);
        }
        return Type.INT;
    }

    private Type checkLongLiteral(AstNode ctx, String raw, boolean negated) {
        if (!negated && ctx instanceof AstExpr.LongLit lit) {
            if (!lit.valid()) {
                checker.warn("Out of long range: " + raw, ctx);
            }
            return Type.LONG;
        }
        try {
            long val = NumericLiterals.parseLong(raw, negated);
            if (negated) {
                checker.walk.resolvedLiterals.put(ctx, val);
                if (val == 0L) {
                    NumericAndBitwiseBugChecker.checkNegativeZeroInt(checker, ctx, true);
                }
            }
        } catch (NumberFormatException e) {
            checker.warn("Out of long range: " + (negated ? "-" : "") + raw, ctx);
        }
        return Type.LONG;
    }

    private Type checkFloatLiteral(AstNode ctx, String raw, boolean negated) {
        String digits = NumericLiterals.stripUnderscores(raw.substring(0, raw.length() - 1));
        String full = negated ? "-" + digits : digits;
        float val =
                !negated && ctx instanceof AstExpr.FloatLit lit
                        ? lit.parsed()
                        : NumericLiterals.parseFloat(raw, negated);
        if (Float.isInfinite(val)) {
            checker.warn("Out of float range: " + (negated ? "-" : "") + raw, ctx);
        } else {
            if (negated) {
                checker.walk.resolvedLiterals.put(ctx, val);
            }
            NumericAndBitwiseBugChecker.checkFloatPrecision(checker, ctx, full, val, true);
        }
        return Type.FLOAT;
    }

    private Type checkDoubleLiteral(AstNode ctx, String raw, boolean negated, Type expected) {
        boolean explicitDouble = raw.endsWith("d") || raw.endsWith("D");
        String digits =
                NumericLiterals.stripUnderscores(
                        explicitDouble ? raw.substring(0, raw.length() - 1) : raw);
        String full = negated ? "-" + digits : digits;
        Type target = !explicitDouble ? contextualNumericTarget(expected) : null;
        if (target == Type.FLOAT16 || target == Type.BFLOAT16) {
            return HalfFloatTypes.adaptDoubleLiteral(checker, ctx, raw, negated, target);
        }
        if (target == Type.FLOAT) {
            float fv = NumericLiterals.parseFloat(raw, negated);
            if (Float.isInfinite(fv)) {
                checker.warn("Out of float range: " + (negated ? "-" : "") + raw, ctx);
            } else {
                checker.walk.resolvedLiterals.put(ctx, fv);
                NumericAndBitwiseBugChecker.checkFloatPrecision(checker, ctx, full, fv, false);
            }
            return Type.FLOAT;
        }
        double dv =
                !negated && ctx instanceof AstExpr.DoubleLit lit
                        ? lit.parsed()
                        : NumericLiterals.parseDouble(raw, negated);
        if (Double.isInfinite(dv)) {
            checker.warn("Out of double range: " + (negated ? "-" : "") + raw, ctx);
        } else {
            if (negated) {
                checker.walk.resolvedLiterals.put(ctx, dv);
            }
            NumericAndBitwiseBugChecker.checkDoublePrecision(
                    checker, ctx, full, dv, explicitDouble);
        }
        return Type.DOUBLE;
    }

    private Type visitReturnExpression(AstExpr.Return ctx) {
        AstExpr.Fn function = checker.enclosingFunction(ctx);
        Type returnType =
                function != null ? checker.callableTyper.expectedReturnType(function) : null;
        boolean borrowRet = checker.callableTyper.expectedReturnIsBorrow(function);
        Type value =
                ctx.value() != null
                        ? (borrowRet
                                ? checker.checkBorrow(ctx.value(), returnType)
                                : checker.check(ctx.value(), returnType))
                        : Type.NULL;
        if (function != null && function.returnType() != null) {
            QualType qt =
                    checker.annotator.qualAnnotation(
                            function.returnType(),
                            checker.scopeOf(function),
                            Capability.Position.RETURN);
            Type expectedRet = checker.pathDims.instantiateBodyParams(function, qt.type());
            AstNode site = ctx.value() != null ? ctx.value() : ctx;
            if (qt.capability() == Capability.CONST_BORROWED) {
                checker.subsumesBorrow(site, ctx, value, expectedRet);
            } else {
                checker.subsumes(site, ctx, value, expectedRet);
            }
        }
        return Type.NOTHING;
    }

    private Type visitTypeApply(AstExpr.TypeApply c) {
        if (c.target() instanceof AstExpr.Select sel && !sel.safe()) {
            Type recv = checker.synth(sel.target(), TypeChecker.Role.SELECTOR_RECEIVER);
            if (recv instanceof Type.Tensor tensor) {
                Type applied =
                        TensorTypes.applyTensorMethodTypes(
                                checker, tensor, sel.member(), c.typeArgs(), c);
                if (applied != null) {
                    return applied;
                }
            }
            if (recv instanceof Type.Array || recv instanceof Type.Slice) {
                Type applied =
                        ArraySliceCallTyping.applySeqMethodTypes(
                                checker, recv, sel.member(), c.typeArgs(), c);
                if (applied != null) {
                    checker.walk.types.put(sel, applied);
                    return applied;
                }
            }
        }
        return checker.callSolver.applyTypes(c, checker.synth(c.target(), TypeChecker.Role.CALLEE));
    }

    private Type visitBreakExpression(AstExpr.Break ctx) {
        TypeChecker.LoopContext loop = checker.walk.loopStack.peek();
        if (ctx.value() != null) {
            Type value = checker.check(ctx.value(), loop != null ? loop.expected : null);
            if (loop != null) {
                loop.breaks.add(ctx);
                loop.breakTypes.add(value);
            }
        } else if (loop != null) {
            loop.hasBareBreak = true;
        }
        return Type.NOTHING;
    }
}
