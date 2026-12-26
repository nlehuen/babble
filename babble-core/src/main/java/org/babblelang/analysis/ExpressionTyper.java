package org.babblelang.analysis;

import static org.babblelang.analysis.TypeAlgebra.canBeNull;
import static org.babblelang.analysis.TypeAlgebra.containsFunction;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.QualType;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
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

    private sealed interface LValue {
        record Local(AstNode declaration, Type declaredType, Type currentType, boolean inferred)
                implements LValue {}

        record Member(
                AstExpr.Def declaration, Type declaredType, Type currentType, boolean inferred)
                implements LValue {}

        record JavaField(JavaTypeBridge.AssignedField field, Type declaredType, Type currentType)
                implements LValue {}

        record Indexed(Type elemType) implements LValue {}

        record Implicit(Type currentType) implements LValue {}
    }

    Type typeOf(AstExpr expr, Type expected, TypeChecker.Role role, boolean borrowExpected) {
        return switch (expr) {
            case AstExpr.If c -> visitIfExpr(c, expected, role, borrowExpected);
            case AstExpr.Match c -> checker.matchTyper.typeMatch(c, expected, role, borrowExpected);
            case AstExpr.Def c -> visitDefExpression(c);
            case AstExpr.DefDestructure c -> DefDestructureTyper.typeDefDestructure(checker, c);
            case AstExpr.Init c -> visitInitExpression(c);
            case AstExpr.While c -> visitWhileExpression(c, expected, role, borrowExpected);
            case AstExpr.TypeAlias c -> visitTypeAlias(c);
            case AstExpr.Axiom c -> {
                if (AxiomParser.isWasmImportAxiom(c)) {
                    checker.parseBabbleAxiom(c, checker.scopeOf(c), checker.checkingEffects);
                } else if (AxiomParser.isBabbleNameAxiom(c) && checker.checkingEffects) {
                    checker.parseBabbleAxiom(c, checker.scopeOf(c), true);
                }
                yield Type.NULL;
            }
            case AstExpr.For c -> visitForExpression(c, expected, role, borrowExpected);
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
            case AstExpr.CoreCollection c -> new Type.CoreCollection(c.kind().keyword());
            case AstExpr.CoreException ignored -> new Type.JavaClassValue(BabbleException.class);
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
            case AstExpr.Assign c -> visitAssignExpression(c);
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
            if (!TypeChecker.isUnresolved(thenType) && !TypeChecker.isUnresolved(elseType)) {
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
            return new Type.Instance(enumConst.owner().descriptor);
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
                            ? Capability.Position.STORED
                            : Capability.Position.ANNOTATED_LOCAL;
            QualType qt =
                    checker.annotator.qualAnnotation(
                            ctx.typeAnnotation(), checker.scopeOf(ctx), pos);
            declared = qt.type();
            declaredCap = qt.capability();
            checker.walk.declaredCapabilities.put(ctx, declaredCap);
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
                    && ((val instanceof AstExpr.Fn && !(declared instanceof Type.Function))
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
                } else if (effectiveType instanceof Type.Instance inst) {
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
        return value;
    }

    private Type visitWhileExpression(
            AstExpr.While ctx, Type expected, TypeChecker.Role role, boolean borrowExpected) {
        checker.walk.env = checker.narrowing.evictForLoop(checker.walk.env, ctx);
        checker.synth(ctx.test());
        TypeEnv afterTest = checker.walk.env;
        TypeEnv.Refinement refinement = checker.narrowing.extractRefinement(ctx.test());
        Type blockExpected =
                (expected == Type.ANY || expected == Type.NULLABLE_ANY) ? expected : null;
        checker.walk.env = afterTest.apply(refinement.whenTrue(), refinement.whenTrueDims());
        TypeChecker.LoopContext loop =
                new TypeChecker.LoopContext(
                        expected != null && expected != Type.ERROR && role.isUsed()
                                ? expected
                                : null);
        checker.walk.loopStack.push(loop);
        Type bodyType;
        try {
            bodyType = checker.type(ctx.body(), blockExpected, role, borrowExpected);
        } finally {
            checker.walk.loopStack.pop();
        }
        checker.walk.env =
                TypeEnv.joinBranches(afterTest, checker.walk.env, afterTest, checker.algebra);
        return finishLoop(ctx, ctx.body(), "while", bodyType, loop, expected, role, borrowExpected);
    }

    private Type visitForExpression(
            AstExpr.For ctx, Type expected, TypeChecker.Role role, boolean borrowExpected) {
        Type iterType = checker.synth(ctx.iterable());
        TypeChecker.ForIterableInfo info = resolveIterableInfo(iterType, ctx);
        if (info != null) {
            checker.walk.forInfos.put(ctx, info);
        }
        Type elemType = info != null ? info.elemType() : Type.ERROR;
        Type loopVarType = elemType;
        if (ctx.varType() != null) {
            Type declared = checker.annotator.annotation(ctx.varType(), checker.scopeOf(ctx));
            if (declared != Type.ERROR) {
                if (elemType != Type.ERROR && !checker.algebra.assignable(elemType, declared)) {
                    checker.reportTypeMismatch(elemType, declared, ctx.varType());
                }
                int targetRank = checker.algebra.wideningRank(elemType, declared);
                if (targetRank >= 0) {
                    checker.walk.widened.merge(ctx, targetRank, Math::max);
                }
                if (TypeAlgebra.mayContainBabbleCallable(elemType)) {
                    JavaTypeBridge.JavaSamResolution.Valid valid =
                            checker.callableTyper.resolveSamTargetForFlow(elemType, declared);
                    if (valid != null) {
                        checker.walk.forElemSamTargets.put(ctx, valid.toTarget());
                    }
                }
                loopVarType = declared;
            } else {
                loopVarType = Type.ERROR;
            }
        }
        checker.walk.declarationTypes.put(ctx, loopVarType);
        checker.walk.env = checker.narrowing.evictForLoop(checker.walk.env, ctx);
        TypeEnv beforeLoop = checker.walk.env;
        Type blockExpected =
                (expected == Type.ANY || expected == Type.NULLABLE_ANY) ? expected : null;
        TypeChecker.LoopContext loop =
                new TypeChecker.LoopContext(
                        expected != null && expected != Type.ERROR && role.isUsed()
                                ? expected
                                : null);
        checker.walk.loopStack.push(loop);
        Type bodyType;
        try {
            bodyType = checker.type(ctx.body(), blockExpected, role, borrowExpected);
        } finally {
            checker.walk.loopStack.pop();
        }
        checker.walk.env =
                TypeEnv.joinBranches(beforeLoop, checker.walk.env, beforeLoop, checker.algebra);
        return finishLoop(ctx, ctx.body(), "for", bodyType, loop, expected, role, borrowExpected);
    }

    private Type finishLoop(
            AstNode loopCtx,
            AstExpr.Block loopBlock,
            String loopName,
            Type bodyType,
            TypeChecker.LoopContext loop,
            Type expected,
            TypeChecker.Role role,
            boolean borrowExpected) {
        boolean used = role.isUsed();
        if (expected != null && expected != Type.ERROR && used) {
            if (bodyType != Type.NOTHING) {
                if (borrowExpected) {
                    checker.subsumesBorrow(loopBlock, bodyType, expected);
                } else {
                    checker.subsumes(loopBlock, bodyType, expected);
                }
            }
            for (int i = 0; i < loop.breaks.size(); i++) {
                if (borrowExpected) {
                    checker.subsumesBorrow(
                            loop.breaks.get(i).value(), loop.breakTypes.get(i), expected);
                } else {
                    checker.subsumes(loop.breaks.get(i).value(), loop.breakTypes.get(i), expected);
                }
            }
            if (!checker.algebra.assignable(Type.NULL, expected)) {
                checker.warn("Type error: expected " + expected + ", got null", loopCtx);
            }
            return expected;
        }
        Type joined = Type.NULL;
        if (bodyType != Type.NOTHING) {
            joined = checker.algebra.join(bodyType, joined);
        }
        if (joined != null) {
            for (Type bt : loop.breakTypes) {
                joined = checker.algebra.join(bt, joined);
                if (joined == null) {
                    break;
                }
            }
        }
        if (joined == null) {
            if (!used) {
                return Type.NULL;
            }
            if (!TypeChecker.isUnresolved(bodyType)) {
                checker.warn(
                        "Type error: the branches of "
                                + loopName
                                + " have different checker.walk.types: "
                                + bodyType
                                + " and null",
                        loopCtx);
            }
            return Type.ERROR;
        }
        if (bodyType != Type.NOTHING) {
            checker.coerce(loopBlock, bodyType, joined);
        }
        for (int i = 0; i < loop.breaks.size(); i++) {
            checker.coerce(loop.breaks.get(i).value(), loop.breakTypes.get(i), joined);
        }
        return joined;
    }

    private TypeChecker.ForIterableInfo resolveIterableInfo(Type iterType, AstExpr.For ctx) {
        if (iterType == null || iterType == Type.ERROR || iterType == Type.NOTHING) {
            return null;
        }
        if (Type.containsNull(iterType)) {
            checker.warn(
                    "Type error: cannot iterate over nullable type " + iterType, ctx.iterable());
            return null;
        }
        TypeChecker.ForIterableInfo resolved = checker.members.resolveNonNullIterable(iterType);
        if (resolved == null) {
            if (Type.rangeElement(iterType) != null) {
                checker.warn(
                        "Not iterable: " + TypeDisplay.display(iterType) + " is not discrete",
                        ctx.iterable());
            } else {
                checker.warn("Not iterable: " + iterType, ctx.iterable());
            }
        }
        return resolved;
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
        if (result instanceof Type.Function fn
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
        checker.callableTyper.checkSelectorEscape(ctx, result, role);
        if (result instanceof Type.Function fn
                && !fn.typeParameters().isEmpty()
                && !role.isCallee()) {
            result = checker.callSolver.instantiateFunctionValue(fn, ctx, ctx.member(), expected);
        }
        if (ctx.safe() && !TypeChecker.isUnresolved(result)) {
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
                    return new Type.Instance(enumConst.owner().descriptor);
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
            return Type.CoreFlagSet.BARE;
        }
        Type implicit = checker.operators.implicitType(name);
        if (implicit != null) {
            return implicit;
        }
        if (checker.isHostBinding(name)) {
            return Type.ANY;
        }
        Type.TypeVar dimVar = checker.annotator.resolveTypeVar(name, ctx, scope);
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
                    if (selfType instanceof Type.Instance selfInst) {
                        Type projected =
                                checker.algebra.projectToBabble(selfInst, parentNode.descriptor);
                        if (projected instanceof Type.Instance projInst) {
                            return checker.algebra.substitute(
                                    fnType, checker.algebra.instanceEnv(projInst));
                        }
                    }
                    return fnType;
                }
                if (provider.owner() instanceof Class<?> javaInterface) {
                    Type projected = checker.algebra.projectToJava(selfType, javaInterface);
                    List<Type> typeArgs =
                            projected instanceof Type.JavaInstance ji
                                    ? ji.typeArguments()
                                    : List.of();
                    return new Type.JavaMethod(javaInterface, typeArgs, provider.name());
                }
            }
            return Type.ERROR;
        }
        if (ctx.safe()) {
            Type receiverType = checker.synth(receiver, TypeChecker.Role.SELECTOR_RECEIVER);
            if (TypeChecker.isUnresolved(receiverType)) {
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
            Type scalarStatic = ArrayMemberTypes.scalarStaticMember(sr.kind().keyword(), name);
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
        if (memberType != Type.ERROR && !TypeChecker.isUnresolved(memberType)) {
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
                    safeSelector,
                    TypeChecker.isUnresolved(callee) ? callee : Type.nullable(callee));
            Type result = TupleTypeChecker.tryCheckDirectTupleGet(checker, ctx);
            if (result == null) {
                result = checker.callSolver.call(callee, ctx, expected, true);
                for (AstExpr.CallArg argument : ctx.args()) {
                    checker.synth(argument.value());
                }
                return TypeChecker.isUnresolved(result) ? result : Type.nullable(result);
            }
            return result;
        }
        if (ctx.callee() instanceof AstExpr.This thisExpr) {
            ScopeNode initScope = BlockScopes.directInitScope(checker.occurrenceScopeOf(thisExpr));
            if (initScope != null && initScope.kind == ScopeNode.Kind.INIT_BODY) {
                TypeNode node = initScope.type;
                List<Type.TypeVar> vars = checker.annotator.typeVarsOf(node);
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
        if (operand instanceof Type.Instance) {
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
                            .allMatch(
                                    m -> m instanceof Type.Instance || OperatorTypes.isNumeric(m));
            if (!allNumericOrInstance) {
                checker.operators.number(operand, opExpr);
                return Type.ERROR;
            }
            List<Type> results = new ArrayList<>(union.members().size());
            for (Type m : union.members()) {
                if (m instanceof Type.Instance) {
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
        if (!checker.operators.number(operand, opExpr) || TypeChecker.isUnresolved(operand)) {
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
        if (operand instanceof Type.Instance) {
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
                                    m -> m instanceof Type.Instance || OperatorTypes.isIntegral(m));
            if (!allIntOrInstance) {
                checker.operators.integer(operand, AstText.compact(opExpr), opExpr);
                return Type.ERROR;
            }
            List<Type> results = new ArrayList<>(union.members().size());
            for (Type m : union.members()) {
                if (m instanceof Type.Instance) {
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
                || TypeChecker.isUnresolved(operand)) {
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

        Type nonNullLeft = leftType == Type.NULL ? Type.NOTHING : Type.withoutNull(leftType);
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
            if (MemberTypes.RANGE_MEMBER_NAMES.contains(mName)) {
                Type recvType = checker.synth(unparenSel.target());
                if (recvType != Type.ERROR
                        && !TypeChecker.isUnresolved(recvType)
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
                || TypeChecker.isUnresolved(left)
                || TypeChecker.isUnresolved(right)) {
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
        if (left instanceof Type.Instance li
                && right instanceof Type.Instance ri
                && li.descriptor().isEnum()
                && li.descriptor() == ri.descriptor()) {
            return new Type.JavaInstance(Range.class, List.of(left));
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
                return new Type.JavaInstance(Range.class, List.of(elem));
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
        if (!Type.containsNull(source)) {
            checker.analysisWarn("Redundant non-null assertion: " + source, ctx);
            return source;
        }
        Type nonNull = Type.withoutNull(source);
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
                        target,
                        t -> t instanceof Type.TypeVar tv && tv.kind() == Type.TypeVar.Kind.TYPE)) {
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
        if (targetBase instanceof Type.Instance inst && !inst.dimRefinements().isEmpty()) {
            checker.pass.analysis.lowering().setDimRefinements(ctx, inst.dimRefinements());
        } else if (targetBase instanceof Type.Tensor ten
                && PathDimTransforms.shapeHasPath(ten.shape())) {
            checker.pass.analysis.lowering().setTensorCheckShape(ctx, ten.shape());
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
        Type.Function sig;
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
        List<Type.Function> alts = new ArrayList<>();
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
                Type.Function sig = checker.signature(lit, null);
                checker.walk.types.put(lit, sig);
                alts.add(sig);
                flatLiterals.add(checker.inFile(lit) ? lit : null);
                pendingBodies.add(lit);
            } else {
                Type t = checker.synth(op);
                if (t == Type.ERROR) {
                    failed = true;
                } else if (t instanceof Type.Function fn) {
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

    private LValue resolveLValue(AstExpr.Assign ctx, boolean readCurrent) {
        ScopeAnalysis.IndexedAssignTarget idxTarget = ScopeAnalysis.assignIndexTarget(ctx);
        if (idxTarget != null) {
            Type receiver = checker.synth(idxTarget.receiver(), TypeChecker.Role.SELECTOR_RECEIVER);
            Type idxType = checker.check(idxTarget.index(), Type.INT);
            checker.subsumes(idxTarget.index(), idxType, Type.INT);
            if (TypeChecker.isUnresolved(receiver)) {
                return new LValue.Implicit(Type.ERROR);
            }
            if (receiver instanceof Type.Array arr) {
                return new LValue.Indexed(arr.element());
            }
            if (receiver instanceof Type.Slice sl) {
                return new LValue.Indexed(sl.element());
            }
            if (receiver instanceof Type.JavaInstance ji
                    && List.class.isAssignableFrom(ji.type())) {
                Type elem =
                        ji.typeArguments().isEmpty()
                                ? Type.NULLABLE_ANY
                                : ji.typeArguments().get(0);
                return new LValue.Indexed(elem);
            }
            checker.warn("Cannot assign to .at() on " + receiver, ctx.lhs());
            return new LValue.Implicit(Type.ERROR);
        }
        String name = ScopeAnalysis.assignName(ctx);
        AstExpr receiverExpr = ScopeAnalysis.assignReceiver(ctx);
        if (receiverExpr == null) {
            ScopeNode scope = checker.facts.occurrenceScopes.get(ctx);
            Object resolved = TypeChecker.resolveName(ctx, name, scope);
            if (resolved instanceof AstNode declaration) {
                Type current = Type.ERROR;
                if (readCurrent) {
                    Type narrowed = checker.narrowing.narrowedType(declaration);
                    current = narrowed != null ? narrowed : checker.typeOfDeclaration(declaration);
                }
                Type declared =
                        ScopeAnalysis.isParamDecl(declaration)
                                ? checker.typeOfDeclaration(declaration)
                                : checker.annotator.declaredType(declaration);
                return new LValue.Local(declaration, declared, current, declared == null);
            }
            if (checker.resolveBabbleAxiomNode(name, scope) != null) {
                checker.warn("Cannot assign to axiom: " + name, ctx.lhs());
                return new LValue.Implicit(Type.ERROR);
            }
            if (("wasm".equals(name) && checker.resolveWasmNamespace(scope) != null)
                    || checker.operators.implicitType(name) != null) {
                checker.warn("Cannot assign to def: " + name, ctx.lhs());
                return new LValue.Implicit(Type.ERROR);
            }
            if (checker.isHostBinding(name)) {
                checker.warn("Cannot assign to host binding: " + name, ctx.lhs());
                return new LValue.Implicit(Type.ERROR);
            }
            Type.TypeVar dimVar = checker.annotator.resolveTypeVar(name, ctx.lhs(), scope);
            if (dimVar != null && dimVar.isDim()) {
                checker.warn("Cannot reassign dim parameter: " + name, ctx.lhs());
                return new LValue.Implicit(Type.ERROR);
            }
            checker.warn("No such name: " + name, ctx.lhs());
            return new LValue.Implicit(Type.ERROR);
        }
        Type receiver = checker.synth(receiverExpr, TypeChecker.Role.SELECTOR_RECEIVER);
        Object field = JavaTypeBridge.assignedField(receiver, name);
        if (field instanceof String error) {
            checker.warn(error, ctx);
        } else if (field instanceof JavaTypeBridge.AssignedField assigned) {
            Type declared = assigned.type(receiver, false, checker.algebra);
            Type current = readCurrent ? assigned.type(receiver, true, checker.algebra) : declared;
            return new LValue.JavaField(assigned, declared, current);
        }
        boolean own = receiverExpr instanceof AstExpr.This;
        Type declared = checker.members.assignedMemberType(receiver, name, own, ctx);
        TypeDescriptor.Member member = MemberTypes.assignedBabbleMember(receiver, name, own);
        TypeNode.Member astMember = checker.pass.memberNode(member);
        if (astMember != null && astMember.function != null && checker.inFile(astMember.function)) {
            checker.walk.nextEscapingTargets.add(astMember.function);
        }
        TypeDescriptor ownerDesc =
                receiver instanceof Type.Instance inst
                        ? inst.descriptor()
                        : (receiver instanceof Type.ClassValue cv ? cv.descriptor() : null);
        Type current = Type.ERROR;
        if (readCurrent) {
            if (declared != null) {
                current = declared;
            } else if (member != null) {
                current =
                        receiver instanceof Type.Instance inst
                                ? checker.algebra.substitute(
                                        checker.memberType(ownerDesc, member),
                                        checker.algebra.instanceEnv(inst))
                                : checker.memberType(ownerDesc, member);
            }
        }
        if (declared == null
                && member != null
                && !member.hasFunction
                && astMember != null
                && astMember.declaration instanceof AstExpr.Def def
                && checker.isLocal(def)
                && checker.inFile(def)) {
            return new LValue.Member(def, null, current, true);
        }
        return new LValue.Member(null, declared, current, false);
    }

    private void writeLValue(AstExpr.Assign ctx, LValue target, Type value, AstNode errorSite) {
        switch (target) {
            case LValue.JavaField jf -> {
                checker.walk.env = checker.walk.env.evictVarField(ScopeAnalysis.assignName(ctx));
                String error = jf.field().functionError(value, ScopeAnalysis.assignName(ctx));
                if (error != null) {
                    checker.warn(error, errorSite);
                } else {
                    checker.subsumes(errorSite, ctx, value, jf.declaredType());
                }
            }
            case LValue.Local local -> {
                if (local.declaredType() != null) {
                    Capability localCap =
                            checker.walk.declaredCapabilities.get(local.declaration());
                    if (localCap != null && localCap.isConst()) {
                        checker.subsumesBorrow(errorSite, ctx, value, local.declaredType());
                    } else {
                        checker.subsumes(errorSite, ctx, value, local.declaredType());
                    }
                } else if (local.inferred()) {
                    checker.callableTyper.flowInto(
                            local.declaration(), false, value, errorSite, ctx);
                }
                checker.walk.env = checker.walk.env.evict(local.declaration());
            }
            case LValue.Member member -> {
                checker.walk.env = checker.walk.env.evictVarField(ScopeAnalysis.assignName(ctx));
                if (member.declaredType() != null) {
                    checker.subsumes(errorSite, ctx, value, member.declaredType());
                } else if (member.inferred() && member.declaration() != null) {
                    checker.callableTyper.flowInto(
                            member.declaration(), true, value, errorSite, ctx);
                }
            }
            case LValue.Indexed indexed ->
                    checker.subsumes(errorSite, ctx, value, indexed.elemType());
            case LValue.Implicit ignored -> {}
        }
    }

    private Type visitAssignExpression(AstExpr.Assign ctx) {
        if (ctx.op().isCompound()) {
            return compoundAssignment(ctx);
        }
        LValue target = resolveLValue(ctx, false);
        Type declared =
                switch (target) {
                    case LValue.JavaField jf -> jf.declaredType();
                    case LValue.Local local -> local.declaredType();
                    case LValue.Member member -> member.declaredType();
                    case LValue.Indexed indexed -> indexed.elemType();
                    case LValue.Implicit ignored -> null;
                };
        Type value = checker.check(ctx.value(), declared);
        writeLValue(ctx, target, value, ctx.value());
        // The assignment evaluates to what it stored, widened to the target's numeric type
        Coercion coercion = declared == null ? null : checker.algebra.coercion(value, declared);
        return coercion == null ? value : Coercion.resultType(value, coercion);
    }

    /**
     * {@code x op= v}: typed as {@code x = x op v}, the operator's result checked against what the
     * target declares.
     */
    private Type compoundAssignment(AstExpr.Assign ctx) {
        LValue target = resolveLValue(ctx, true);
        Type current =
                switch (target) {
                    case LValue.JavaField jf -> jf.currentType();
                    case LValue.Local local -> local.currentType();
                    case LValue.Member member -> member.currentType();
                    case LValue.Indexed indexed -> indexed.elemType();
                    case LValue.Implicit imp -> imp.currentType();
                };
        Type value = checker.synth(ctx.value());
        AstExpr.BinaryOp baseOp = ctx.op().baseOp();
        Type result =
                checker.operators.binaryOp(
                        baseOp,
                        baseOp.symbol(),
                        ctx,
                        SyntaxText.targetText(ctx),
                        ctx,
                        current,
                        AstText.compact(ctx.value()),
                        ctx.value(),
                        value);
        if (target instanceof LValue.JavaField jf) {
            checker.subsumes(ctx, result, jf.declaredType());
        } else {
            writeLValue(ctx, target, result, ctx);
        }
        return result;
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
        float val = NumericLiterals.parseFloat(raw, negated);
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
        double dv = NumericLiterals.parseDouble(raw, negated);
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
