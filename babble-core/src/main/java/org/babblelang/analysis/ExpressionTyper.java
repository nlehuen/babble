package org.babblelang.analysis;

import static org.babblelang.analysis.TypeAlgebra.canBeNull;
import static org.babblelang.analysis.TypeAlgebra.containsFunction;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.parser.BabbleLexer;
import org.babblelang.parser.BabbleParser;
import org.babblelang.runtime.jvm.Operators;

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
        record Local(
                ParserRuleContext declaration,
                Type declaredType,
                Type currentType,
                boolean inferred)
                implements LValue {}

        record Member(
                BabbleParser.DefExpressionContext declaration,
                Type declaredType,
                Type currentType,
                boolean inferred)
                implements LValue {}

        record JavaField(JavaTypeBridge.AssignedField field, Type declaredType, Type currentType)
                implements LValue {}

        record Indexed(Type elemType) implements LValue {}

        record Implicit(Type currentType) implements LValue {}
    }

    Type typeOf(ParserRuleContext ctx, Type expected, TypeChecker.Role role) {
        return switch (ctx) {
            case BabbleParser.ValueExpressionContext c ->
                    checker.type(c.assignOrExpr(), expected, role);
            case BabbleParser.PlainNonOrExprContext c ->
                    checker.type(c.nonOrExpr(), expected, role);
            case BabbleParser.IfExpressionContext c -> checker.type(c.ifExpr(), expected, role);
            case BabbleParser.IfExprContext c -> visitIfExpr(c, expected, role);
            case BabbleParser.MatchExpressionContext c ->
                    checker.matchTyper.typeMatch(c, expected, role);
            case BabbleParser.DefExpressionContext c -> visitDefExpression(c);
            case BabbleParser.DefDestructureExpressionContext c ->
                    DefDestructureTyper.typeDefDestructure(checker, c);
            case BabbleParser.InitExpressionContext c -> visitInitExpression(c);
            case BabbleParser.WhileExpressionContext c -> visitWhileExpression(c, expected, role);
            case BabbleParser.TypeAliasExpressionContext c -> visitTypeAlias(c);
            case BabbleParser.AxiomExpressionContext c -> {
                if (AxiomParser.isWasmImportAxiom(c)) {
                    checker.parseBabbleAxiom(c, checker.scopeOf(c), checker.checkingEffects);
                } else if (AxiomParser.isBabbleNameAxiom(c) && checker.checkingEffects) {
                    checker.parseBabbleAxiom(c, checker.scopeOf(c), true);
                }
                yield Type.NULL;
            }
            case BabbleParser.ForExpressionContext c -> visitForExpression(c, expected, role);
            case BabbleParser.TryExpressionContext c ->
                    checker.exceptionTyper.typeTry(c, expected, role);
            case BabbleParser.ParallelExpressionContext c ->
                    visitParallelExpression(c, expected, role);
            case BabbleParser.ClassExpressionContext c -> visitClassExpression(c);
            case BabbleParser.InterfaceExpressionContext c -> visitInterfaceExpression(c);
            case BabbleParser.EnumExpressionContext c -> visitEnumExpression(c);
            case BabbleParser.ThisExpressionContext c -> visitThisExpression(c, role);
            case BabbleParser.SuperExpressionContext c -> visitSuperExpression();
            case BabbleParser.SelectorContext c -> visitSelector(c, expected, role);
            case BabbleParser.NonNullAssertionContext c -> visitNonNullAssertion(c);
            case BabbleParser.CoreScalarRefContext c -> visitCoreScalarRef(c);
            case BabbleParser.CoreCollectionContext c ->
                    new Type.CoreCollection(c.coreCollectionKeyword().getText());
            case BabbleParser.CoreExceptionRefContext c ->
                    new Type.JavaClassValue(org.babblelang.runtime.jvm.BabbleException.class);
            case BabbleParser.TypeApplyContext c -> visitTypeApply(c);
            case BabbleParser.CallContext c -> visitCall(c, expected);
            case BabbleParser.BlockExpressionContext c -> visitBlockExpression(c, expected, role);
            case BabbleParser.BlockContext c -> visitBlock(c, expected, role);
            case BabbleParser.NegateContext c -> visitNegate(c, expected);
            case BabbleParser.BitNotContext c -> visitBitNot(c);
            case BabbleParser.BooleanNotContext c -> {
                checker.synth(c.nonOrExpr());
                yield Type.BOOL;
            }
            case BabbleParser.BinaryOpContext c ->
                    checker.operators.binaryOp(c, checker.synth(c.left), checker.synth(c.right));
            case BabbleParser.NullCoalesceContext c -> visitNullCoalesce(c, expected, role);
            case BabbleParser.RangeExpressionContext c -> visitRangeExpression(c, expected);
            case BabbleParser.IsExpressionContext c -> visitIsExpression(c);
            case BabbleParser.InExpressionContext c -> checker.matchTyper.typeInExpression(c);
            case BabbleParser.AsExpressionContext c -> visitAsExpression(c);
            case BabbleParser.BooleanAndOpContext c -> visitBooleanOp(c, c.op, c.left, c.right);
            case BabbleParser.BooleanOrOpContext c -> visitBooleanOp(c, c.op, c.left, c.right);
            case BabbleParser.FunctionLiteralContext c -> visitFunctionLiteral(c, expected);
            case BabbleParser.OverloadExpressionContext c -> visitOverloadExpression(c);
            case BabbleParser.AssignExpressionContext c -> visitAssignExpression(c);
            case BabbleParser.NullContext c -> Type.NULL;
            case BabbleParser.BooleanContext c -> Type.BOOL;
            case BabbleParser.RecurseContext c -> visitRecurse(c, expected, role);
            case BabbleParser.LongLiteralContext c -> checkLongLiteral(c, c.getText(), false);
            case BabbleParser.IntegerContext c -> checkIntLiteral(c, c.getText(), false, expected);
            case BabbleParser.Float16LiteralContext c ->
                    HalfFloatTypes.checkFloat16Literal(checker, c, c.getText(), false);
            case BabbleParser.Bfloat16LiteralContext c ->
                    HalfFloatTypes.checkBFloat16Literal(checker, c, c.getText(), false);
            case BabbleParser.FloatLiteralContext c -> checkFloatLiteral(c, c.getText(), false);
            case BabbleParser.DoubleContext c ->
                    checkDoubleLiteral(c, c.getText(), false, expected);
            case BabbleParser.CharLiteralContext c -> Type.CHAR;
            case BabbleParser.StringContext c -> Type.STRING;
            case BabbleParser.ReturnExpressionContext c -> visitReturnExpression(c);
            case BabbleParser.ForeverExpressionContext c ->
                    checker.type(c.block(), expected, blockRole(c.block(), role));
            case BabbleParser.LiterallyExpressionContext c ->
                    checker.type(c.block(), expected, blockRole(c.block(), role));
            case BabbleParser.BreakExpressionContext c -> visitBreakExpression(c);
            case BabbleParser.ContinueExpressionContext c -> Type.NOTHING;
            case BabbleParser.ThrowExpressionContext c ->
                    checker.exceptionTyper.typeThrow(c, expected, role);
            default -> {
                Type last = null;
                for (int i = 0; i < ctx.getChildCount(); i++) {
                    last =
                            ctx.getChild(i) instanceof ParserRuleContext child
                                    ? typeOf(child, expected, role)
                                    : null;
                }
                yield last;
            }
        };
    }

    private Type visitIfExpr(BabbleParser.IfExprContext ctx, Type expected, TypeChecker.Role role) {
        checker.synth(ctx.test);
        TypeEnv.Refinement refinement = checker.narrowing.extractRefinement(ctx.test);
        TypeEnv baseEnv = checker.walk.env;

        checker.walk.env = baseEnv.apply(refinement.whenTrue(), refinement.whenTrueDims());
        Type thenType = checker.type(ctx.thenBlock, expected, role);
        TypeEnv thenEnv = checker.walk.env;

        ParserRuleContext otherwise = ctx.elseBlock != null ? ctx.elseBlock : ctx.elseIf;
        Type elseType;
        TypeEnv elseEnv;
        if (otherwise != null) {
            checker.walk.env = baseEnv.apply(refinement.whenFalse(), refinement.whenFalseDims());
            elseType = checker.type(otherwise, expected, role);
            elseEnv = checker.walk.env;
        } else {
            elseType = Type.NULL;
            elseEnv = baseEnv;
        }
        checker.walk.env = TypeEnv.joinBranches(baseEnv, thenEnv, elseEnv, checker.algebra);
        if (thenType == Type.NOTHING && elseType != Type.NOTHING) {
            Set<ParserRuleContext> assigned =
                    otherwise != null ? checker.narrowing.assignedLocals(otherwise) : Set.of();
            checker.walk.env =
                    checker.walk.env.apply(
                            StaticScalarBounds.filterScalarRefinements(
                                    refinement.whenFalse(), assigned),
                            refinement.whenFalseDims());
        } else if (elseType == Type.NOTHING && thenType != Type.NOTHING) {
            Set<ParserRuleContext> assigned = checker.narrowing.assignedLocals(ctx.thenBlock);
            checker.walk.env =
                    checker.walk.env.apply(
                            StaticScalarBounds.filterScalarRefinements(
                                    refinement.whenTrue(), assigned),
                            refinement.whenTrueDims());
        }

        boolean used = role.isUsed();
        if (expected != null && expected != Type.ERROR && used) {
            checker.subsumes(ctx.thenBlock, thenType, expected);
            if (otherwise != null) {
                checker.subsumes(otherwise, elseType, expected);
            } else if (!checker.algebra.assignable(Type.NULL, expected)) {
                checker.warn("Type error: expected " + expected + ", got null", ctx);
            }
            return expected;
        }
        Type joined = checker.algebra.join(thenType, elseType);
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
        checker.coerce(ctx.thenBlock, thenType, joined);
        checker.coerce(otherwise, elseType, joined);
        return joined;
    }

    private Type visitDefExpression(BabbleParser.DefExpressionContext ctx) {
        EnumScopes.EnumConstBinding enumConst = checker.pass.enumConstantDefs.get(ctx);
        if (enumConst != null) {
            return new Type.Instance(enumConst.owner().descriptor);
        }
        LoweringTargets.DefKind kind = checker.pass.analysis.lowering().defTarget(ctx).kind();
        if (kind == LoweringTargets.DefKind.REQUIRED) {
            if (ctx.type() != null) {
                org.babblelang.analysis.model.QualType qt =
                        checker.annotator.qualAnnotation(
                                ctx.type(),
                                checker.scopeOf(ctx),
                                org.babblelang.analysis.model.Capability.Position.STORED);
                checker.walk.declaredCapabilities.put(ctx, qt.capability());
                ScopeNode bodyScope = checker.scopeOf(ctx);
                if (bodyScope != null && bodyScope.type != null) {
                    TypeNode.Member member = bodyScope.type.members.get(ctx.name.getText());
                    if (member != null && member.descriptor != null) {
                        member.descriptor.capability = qt.capability();
                    }
                }
            }
            return Type.NULL;
        }
        Type declared = null;
        org.babblelang.analysis.model.Capability declaredCap = null;
        if (ctx.type() != null) {
            org.babblelang.analysis.model.Capability.Position pos =
                    (kind == LoweringTargets.DefKind.MEMBER
                                    || kind == LoweringTargets.DefKind.STATIC
                                    || ctx.EXPORT() != null)
                            ? org.babblelang.analysis.model.Capability.Position.STORED
                            : org.babblelang.analysis.model.Capability.Position.ANNOTATED_LOCAL;
            org.babblelang.analysis.model.QualType qt =
                    checker.annotator.qualAnnotation(ctx.type(), checker.scopeOf(ctx), pos);
            declared = qt.type();
            declaredCap = qt.capability();
            checker.walk.declaredCapabilities.put(ctx, declaredCap);
            if (kind == LoweringTargets.DefKind.MEMBER || kind == LoweringTargets.DefKind.STATIC) {
                ScopeNode bodyScope = checker.scopeOf(ctx);
                if (bodyScope != null && bodyScope.type != null) {
                    TypeNode.Member member =
                            kind == LoweringTargets.DefKind.STATIC
                                    ? bodyScope.type.statics.get(ctx.name.getText())
                                    : bodyScope.type.members.get(ctx.name.getText());
                    if (member != null && member.descriptor != null) {
                        member.descriptor.capability = qt.capability();
                    }
                }
            }
        }
        if (kind == LoweringTargets.DefKind.MEMBER && ctx.value == null) {
            return declared != null ? declared : Type.ERROR;
        }
        Type value = ctx.value != null ? checker.check(ctx.value, declared) : Type.NULL;
        ParserRuleContext errorSite = ctx.value != null ? ctx.value : ctx;
        if (declared != null) {
            ParserRuleContext unwrappedVal = ScopeAnalysis.unwrap(ctx.value);
            if (kind == LoweringTargets.DefKind.DEFAULT
                    && declared != Type.ERROR
                    && ((unwrappedVal instanceof BabbleParser.FunctionLiteralContext
                                    && !(declared instanceof Type.Function))
                            || (unwrappedVal instanceof BabbleParser.OverloadExpressionContext
                                    && !(declared instanceof Type.Overloaded)))) {
                if (checker.algebra.assignable(value, declared)) {
                    checker.warn(
                            "An interface default must have a function type: " + ctx.name.getText(),
                            ctx.type());
                } else {
                    if (declaredCap != null && declaredCap.isConst()) {
                        checker.subsumesBorrow(errorSite, ctx, value, declared);
                    } else {
                        checker.subsumes(errorSite, ctx, value, declared);
                    }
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
                                    ? bodyScope.type.statics.get(ctx.name.getText())
                                    : bodyScope.type.members.get(ctx.name.getText());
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
                    (ScopeAnalysis.isVar(ctx) || checker.isReassigned(ctx))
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
        if (ctx.VAR() == null && !checker.isReassigned(ctx) && ctx.value != null) {
            Type effectiveType = declared != null ? declared : value;
            if (effectiveType != null && effectiveType != Type.ERROR) {
                if (Type.isDimCompatible(effectiveType)) {
                    checker.pathDims.recordLocalDimEquality(
                            ctx, ctx.name.getText(), checker.pathDims.exprToDimExpr(ctx.value));
                } else if (effectiveType instanceof Type.Instance inst) {
                    if (!inst.dimRefinements().isEmpty()
                            || !inst.descriptor().dimConstraints.isEmpty()) {
                        checker.pathDims.registerInstancePathConstraints(
                                checker.pathDims.canonicalDeclPath(ctx, ctx.name.getText()), inst);
                    }
                    checker.pathDims.recordConstructorDefAliases(
                            ctx, ctx.name.getText(), ctx.value, inst);
                }
            }
        }
        return value;
    }

    private Type visitWhileExpression(
            BabbleParser.WhileExpressionContext ctx, Type expected, TypeChecker.Role role) {
        checker.walk.env = checker.walk.env.evictAll(checker.narrowing.assignedLocals(ctx));
        checker.synth(ctx.test);
        TypeEnv afterTest = checker.walk.env;
        TypeEnv.Refinement refinement = checker.narrowing.extractRefinement(ctx.test);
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
            bodyType = checker.type(ctx.whileBlock, blockExpected, role);
        } finally {
            checker.walk.loopStack.pop();
        }
        checker.walk.env =
                TypeEnv.joinBranches(afterTest, checker.walk.env, afterTest, checker.algebra);
        return finishLoop(ctx, ctx.whileBlock, "while", bodyType, loop, expected, role);
    }

    private Type visitForExpression(
            BabbleParser.ForExpressionContext ctx, Type expected, TypeChecker.Role role) {
        Type iterType = checker.synth(ctx.iterable);
        TypeChecker.ForIterableInfo info = resolveIterableInfo(iterType, ctx);
        if (info != null) {
            checker.walk.forInfos.put(ctx, info);
        }
        Type elemType = info != null ? info.elemType() : Type.ERROR;
        Type loopVarType = elemType;
        if (ctx.type() != null) {
            Type declared = checker.annotator.annotation(ctx.type(), checker.scopeOf(ctx));
            if (declared != Type.ERROR) {
                if (elemType != Type.ERROR && !checker.algebra.assignable(elemType, declared)) {
                    checker.reportTypeMismatch(elemType, declared, ctx.type());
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
        checker.walk.env = checker.walk.env.evictAll(checker.narrowing.assignedLocals(ctx));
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
            bodyType = checker.type(ctx.forBlock, blockExpected, role);
        } finally {
            checker.walk.loopStack.pop();
        }
        checker.walk.env =
                TypeEnv.joinBranches(beforeLoop, checker.walk.env, beforeLoop, checker.algebra);
        return finishLoop(ctx, ctx.forBlock, "for", bodyType, loop, expected, role);
    }

    private Type finishLoop(
            ParserRuleContext loopCtx,
            BabbleParser.BlockContext loopBlock,
            String loopName,
            Type bodyType,
            TypeChecker.LoopContext loop,
            Type expected,
            TypeChecker.Role role) {
        boolean used = role.isUsed();
        if (expected != null && expected != Type.ERROR && used) {
            if (bodyType != Type.NOTHING) {
                checker.subsumes(loopBlock, bodyType, expected);
            }
            for (int i = 0; i < loop.breaks.size(); i++) {
                checker.subsumes(loop.breaks.get(i).expression(), loop.breakTypes.get(i), expected);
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
            checker.coerce(loop.breaks.get(i).expression(), loop.breakTypes.get(i), joined);
        }
        return joined;
    }

    private TypeChecker.ForIterableInfo resolveIterableInfo(
            Type iterType, BabbleParser.ForExpressionContext ctx) {
        if (iterType == null || iterType == Type.ERROR || iterType == Type.NOTHING) {
            return null;
        }
        if (Type.containsNull(iterType)) {
            checker.warn("Type error: cannot iterate over nullable type " + iterType, ctx.iterable);
            return null;
        }
        TypeChecker.ForIterableInfo resolved = checker.members.resolveNonNullIterable(iterType);
        if (resolved == null) {
            if (Type.rangeElement(iterType) != null) {
                checker.warn(
                        "Not iterable: " + TypeDisplay.display(iterType) + " is not discrete",
                        ctx.iterable);
            } else {
                checker.warn("Not iterable: " + iterType, ctx.iterable);
            }
        }
        return resolved;
    }

    private Type visitClassExpression(BabbleParser.ClassExpressionContext ctx) {
        TypeNode node = checker.pass.typeNodes.get(ctx);
        if (node != null) {
            for (int i = 0; i < node.constructors.size(); i++) {
                checker.constructorParameters(node.descriptor, i);
            }
            if (ctx.whereClause() != null) {
                DependentRecordChecker.resolveWhereConstraints(
                        checker, node.descriptor, ctx.whereClause(), checker.scopeOf(ctx));
            }
            checker.checkConstructorOverloadConflicts(node);
        }
        return new Type.ClassValue(node.descriptor);
    }

    private Type visitInitExpression(BabbleParser.InitExpressionContext ctx) {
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
            checker.stmt(ctx.initBlock);
        } finally {
            checker.walk.env = saved;
        }
        return Type.NULL;
    }

    private Type visitInterfaceExpression(BabbleParser.InterfaceExpressionContext ctx) {
        TypeNode node = checker.pass.typeNodes.get(ctx);
        if (node != null && ctx.whereClause() != null) {
            DependentRecordChecker.resolveWhereConstraints(
                    checker, node.descriptor, ctx.whereClause(), checker.scopeOf(ctx));
        }
        return new Type.ClassValue(node.descriptor);
    }

    private Type visitParallelExpression(
            BabbleParser.ParallelExpressionContext ctx, Type expected, TypeChecker.Role role) {
        TypeEnv outerEnv = checker.walk.env;
        for (BabbleParser.ExpressionContext stmt : ctx.parallelBlock.expression()) {
            checker.setEnv(outerEnv);
            if (stmt instanceof BabbleParser.DefExpressionContext def) {
                Type branchType = visitDefExpression(def);
                Type declared = def.type() != null ? checker.annotator.declaredType(def) : null;
                Type resultType = declared != null ? declared : branchType;
                if (checker.checkingEffects
                        && resultType != Type.ERROR
                        && !checker.modalKinds.isSend(resultType)) {
                    checker.warn(
                            "Parallel branch result '"
                                    + def.name.getText()
                                    + "' is not Send: "
                                    + resultType,
                            def.value);
                }
            } else {
                checker.synth(stmt);
            }
        }
        checker.setEnv(outerEnv);
        if (ctx.joinBlock != null) {
            return checker.type(ctx.joinBlock, expected, role);
        }
        return Type.NULL;
    }

    private Type visitEnumExpression(BabbleParser.EnumExpressionContext ctx) {
        TypeNode node = checker.pass.typeNodes.get(ctx);
        EnumChecker.checkEnum(checker, node, ctx);
        return new Type.ClassValue(node.descriptor);
    }

    private Type visitThisExpression(
            BabbleParser.ThisExpressionContext ctx, TypeChecker.Role role) {
        Type result = checker.callableTyper.thisType(checker.facts.occurrenceScopes.get(ctx));
        if (result instanceof Type.ClassValue cv && !role.isClassSafe()) {
            TypeNode tn = checker.pass.typeNode(cv.descriptor());
            if (tn != null
                    && tn.ctx instanceof BabbleParser.ClassExpressionContext cls
                    && checker.inFile(cls)) {
                checker.walk.nextEscapingTargets.add(cls);
            }
        }
        return result;
    }

    private Type visitSuperExpression() {
        return Type.ERROR;
    }

    /**
     * {@code def name = type T} (BIP023): only as a def's value, which takes no annotation of its
     * own.
     */
    private Type visitTypeAlias(BabbleParser.TypeAliasExpressionContext ctx) {
        if (!(ctx.getParent() instanceof BabbleParser.DefExpressionContext def)
                || def.value != ctx) {
            checker.warn(
                    "A type alias is the value of a def: "
                            + ctx.getText().replaceFirst("^type", "type "),
                    ctx);
            return Type.ERROR;
        }
        if (def.type() != null) {
            checker.warn("A type alias takes no annotation: " + def.name.getText(), def.type());
            return Type.ERROR;
        }
        return checker.annotator.aliasOf(def);
    }

    private Type visitSelector(
            BabbleParser.SelectorContext ctx, Type expected, TypeChecker.Role role) {
        Type result = selectUninstantiated(ctx);
        if (result instanceof Type.TypeAlias) {
            checker.warn("A type alias is not a value: " + ctx.getText(), ctx);
            return Type.ERROR;
        }
        checker.callableTyper.checkSelectorEscape(ctx, result, role);
        if (result instanceof Type.Function fn
                && !fn.typeParameters().isEmpty()
                && !role.isCallee()) {
            result = checker.callSolver.instantiateFunctionValue(fn, ctx, expected);
        }
        if (ctx.safe != null && !TypeChecker.isUnresolved(result)) {
            return Type.nullable(result);
        }
        return result;
    }

    Type selectUninstantiated(BabbleParser.SelectorContext ctx) {
        String name = ScopeAnalysis.selectorName(ctx);
        ParserRuleContext receiver = ctx.nonOrExpr();
        if (receiver == null) {
            ScopeNode scope = checker.facts.occurrenceScopes.get(ctx);
            Object resolved = TypeChecker.resolveName(ctx, name, scope);
            if (resolved instanceof ParserRuleContext declaration) {
                if (declaration instanceof BabbleParser.DefExpressionContext defCtx) {
                    EnumScopes.EnumConstBinding enumConst =
                            checker.pass.enumConstantDefs.get(defCtx);
                    if (enumConst != null) {
                        return new Type.Instance(enumConst.owner().descriptor);
                    }
                }
                Type narrowed = checker.narrowing.narrowedType(declaration);
                return narrowed != null ? narrowed : checker.typeOfDeclaration(declaration);
            }
            BabbleParser.AxiomExpressionContext axNode =
                    checker.resolveBabbleAxiomNode(name, scope);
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
        if (receiver instanceof BabbleParser.SuperExpressionContext superExpr) {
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
        if (ctx.safe != null) {
            Type receiverType = checker.synth(receiver, TypeChecker.Role.SELECTOR_RECEIVER);
            if (TypeChecker.isUnresolved(receiverType)) {
                return receiverType == Type.NOTHING ? Type.NOTHING : Type.ERROR;
            }
            if (!canBeNull(receiverType)) {
                checker.warn("Not nullable: " + receiver.getText(), ctx);
                return Type.ERROR;
            }
            Type target = receiverType == Type.NULL ? Type.NULL : Type.withoutNull(receiverType);
            return checker.members.member(
                    target,
                    name,
                    receiver instanceof BabbleParser.ThisExpressionContext,
                    ctx,
                    receiver);
        }
        if (receiver instanceof BabbleParser.CoreScalarRefContext sr && ctx.safe == null) {
            Type scalarStatic =
                    ArrayMemberTypes.scalarStaticMember(sr.coreScalarKeyword().getText(), name);
            if (scalarStatic != null) {
                checker.synth(receiver, TypeChecker.Role.SELECTOR_RECEIVER);
                return scalarStatic;
            }
        }
        Type memberType =
                checker.members.member(
                        checker.synth(receiver, TypeChecker.Role.SELECTOR_RECEIVER),
                        name,
                        receiver instanceof BabbleParser.ThisExpressionContext,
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

    private Type visitCall(BabbleParser.CallContext ctx, Type expected) {
        if (ctx.nonOrExpr() instanceof BabbleParser.SelectorContext safeSelector
                && safeSelector.safe != null) {
            Type callee = this.selectUninstantiated(safeSelector);
            // A receiver that never yields a value: nothing, not nothing? (which is null).
            checker.walk.types.put(
                    safeSelector,
                    TypeChecker.isUnresolved(callee) ? callee : Type.nullable(callee));
            Type result = TupleTypeChecker.tryCheckDirectTupleGet(checker, ctx);
            if (result == null) {
                result = checker.callSolver.call(callee, ctx, expected, true);
                for (BabbleParser.CallParameterContext argument :
                        ctx.callParameters().callParameter()) {
                    checker.synth(argument.expression());
                }
                return TypeChecker.isUnresolved(result) ? result : Type.nullable(result);
            }
            return result;
        }
        if (ctx.nonOrExpr() instanceof BabbleParser.ThisExpressionContext thisExpr) {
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
                for (BabbleParser.CallParameterContext argument :
                        ctx.callParameters().callParameter()) {
                    checker.synth(argument.expression());
                }
                return result;
            }
        }
        Type callee = checker.synth(ctx.nonOrExpr(), TypeChecker.Role.CALLEE);
        ModuleInterface module = checker.pass.modules.get(ctx);
        Type result;
        if (module != null) {
            for (BabbleParser.CallParameterContext argument :
                    ctx.callParameters().callParameter()) {
                checker.synth(argument.expression());
            }
            result = new Type.Module(module.descriptor());
        } else if (isUnshadowedImport(ctx.nonOrExpr())
                && ctx.callParameters().callParameter().size() == 1
                && ScopeAnalysis.callParamName(ctx.callParameters().callParameter(0)) == null
                && ScopeAnalysis.unwrap(ctx.callParameters().callParameter(0).expression())
                        instanceof BabbleParser.StringContext string) {
            checker.synth(string);
            String target = org.babblelang.parser.StringLiterals.decode(string);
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
                for (BabbleParser.CallParameterContext argument :
                        ctx.callParameters().callParameter()) {
                    checker.synth(argument.expression());
                }
            }
        }
        return StaticScalarBounds.refineRangeStepCall(checker, ctx, result);
    }

    private boolean isUnshadowedImport(ParserRuleContext expression) {
        expression = ScopeAnalysis.unwrap(expression);
        if (expression instanceof BabbleParser.SelectorContext sel && sel.nonOrExpr() == null) {
            String name = sel.ident().getText();
            return (name.equals("import") || name.equals("importe"))
                    && TypeChecker.resolveName(sel, name, checker.facts.occurrenceScopes.get(sel))
                            == null;
        }
        return false;
    }

    private Type visitBlockExpression(
            BabbleParser.BlockExpressionContext ctx, Type expected, TypeChecker.Role role) {
        return checker.type(ctx.block(), expected, blockRole(ctx.block(), role));
    }

    /** The role of a parenthesized block's last expression: the block's own if it is alone. */
    private static TypeChecker.Role blockRole(
            BabbleParser.BlockContext block, TypeChecker.Role role) {
        return block.expression().size() == 1
                ? role
                : (role == TypeChecker.Role.STATEMENT
                        ? TypeChecker.Role.STATEMENT
                        : TypeChecker.Role.VALUE);
    }

    private Type visitBlock(BabbleParser.BlockContext ctx, Type expected, TypeChecker.Role role) {
        List<BabbleParser.ExpressionContext> statements = ctx.expression();
        if (statements.isEmpty()) {
            return Type.NULL;
        }
        TypeEnv blockEntryEnv = checker.walk.env;
        Type type = Type.NULL;
        try {
            for (int i = 0; i < statements.size(); i++) {
                BabbleParser.ExpressionContext statement = statements.get(i);
                type =
                        i == statements.size() - 1
                                ? checker.type(statement, expected, role)
                                : checker.stmt(statement);
                if (i < statements.size() - 1
                        && ScopeAnalysis.unwrap(statement)
                                instanceof BabbleParser.IfExpressionContext ifExprCtx) {
                    BabbleParser.IfExprContext ifCtx = ifExprCtx.ifExpr();
                    Type thenType = checker.walk.types.getOrDefault(ifCtx.thenBlock, Type.ERROR);
                    ParserRuleContext otherwise =
                            ifCtx.elseBlock != null ? ifCtx.elseBlock : ifCtx.elseIf;
                    Type elseType =
                            otherwise != null
                                    ? checker.walk.types.getOrDefault(otherwise, Type.ERROR)
                                    : Type.NULL;
                    if (thenType == Type.NOTHING && elseType != Type.NOTHING) {
                        TypeEnv.Refinement ref = checker.narrowing.extractRefinement(ifCtx.test);
                        if (otherwise != null) {
                            ref = ref.without(checker.narrowing.assignedLocals(otherwise));
                        }
                        checker.walk.env =
                                checker.walk.env.apply(ref.whenFalse(), ref.whenFalseDims());
                    } else if (elseType == Type.NOTHING && thenType != Type.NOTHING) {
                        TypeEnv.Refinement ref =
                                checker.narrowing
                                        .extractRefinement(ifCtx.test)
                                        .without(checker.narrowing.assignedLocals(ifCtx.thenBlock));
                        checker.walk.env =
                                checker.walk.env.apply(ref.whenTrue(), ref.whenTrueDims());
                    }
                }
            }
            ScopeNode blockScope = checker.pass.scopeNodes.get(ctx);
            if (blockScope != null
                    && blockScope.kind == ScopeNode.Kind.BLOCK
                    && !blockScope.names.isEmpty()) {
                type =
                        checker.pathDims.widenDepartingLocals(
                                type, Set.copyOf(blockScope.names.values()), ctx);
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
    private Type visitNegate(BabbleParser.NegateContext ctx, Type expected) {
        if (ctx.operand instanceof BabbleParser.IntegerContext literal) {
            Type resolved = checkIntLiteral(ctx, literal.getText(), true, expected);
            checker.walk.types.put(literal, resolved);
            return resolved;
        }
        if (ctx.operand instanceof BabbleParser.LongLiteralContext literal) {
            Type resolved = checkLongLiteral(ctx, literal.getText(), true);
            checker.walk.types.put(literal, resolved);
            return resolved;
        }
        if (ctx.operand instanceof BabbleParser.DoubleContext literal) {
            Type resolved = checkDoubleLiteral(ctx, literal.getText(), true, expected);
            checker.walk.types.put(literal, resolved);
            return resolved;
        }
        if (ctx.operand instanceof BabbleParser.Float16LiteralContext literal) {
            Type resolved =
                    HalfFloatTypes.checkFloat16Literal(checker, ctx, literal.getText(), true);
            checker.walk.types.put(literal, resolved);
            return resolved;
        }
        if (ctx.operand instanceof BabbleParser.Bfloat16LiteralContext literal) {
            Type resolved =
                    HalfFloatTypes.checkBFloat16Literal(checker, ctx, literal.getText(), true);
            checker.walk.types.put(literal, resolved);
            return resolved;
        }
        if (ctx.operand instanceof BabbleParser.FloatLiteralContext literal) {
            Type resolved = checkFloatLiteral(ctx, literal.getText(), true);
            checker.walk.types.put(literal, resolved);
            return resolved;
        }
        Type operand = checker.synth(ctx.operand);
        if (operand == Type.NOTHING) {
            return Type.NOTHING;
        }
        if (operand instanceof Type.Tensor) {
            return TensorCallTyping.unaryOp(checker, BabbleLexer.MINUS, ctx, operand);
        }
        if (operand instanceof Type.Instance) {
            return checker.operators.operatorCall(
                    operand, Operators.NEGATE, null, null, ctx, ctx.operand.getText());
        }
        if (operand instanceof Type.Union union) {
            if (Type.containsNull(union)) {
                checker.operators.number(operand, ctx.operand);
                return Type.ERROR;
            }
            boolean allNumericOrInstance =
                    union.members().stream()
                            .allMatch(
                                    m -> m instanceof Type.Instance || OperatorTypes.isNumeric(m));
            if (!allNumericOrInstance) {
                checker.operators.number(operand, ctx.operand);
                return Type.ERROR;
            }
            List<Type> results = new ArrayList<>(union.members().size());
            for (Type m : union.members()) {
                if (m instanceof Type.Instance) {
                    Type r =
                            checker.operators.operatorCall(
                                    m, Operators.NEGATE, null, null, ctx, ctx.operand.getText());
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
        if (!checker.operators.number(operand, ctx.operand) || TypeChecker.isUnresolved(operand)) {
            return Type.ERROR;
        }
        return OperatorTypes.negateResult(operand);
    }

    /** {@code ~a}: byte/short/int -> int, long -> long, or instance {@code a.bitNot()}. */
    private Type visitBitNot(BabbleParser.BitNotContext ctx) {
        Type operand = checker.synth(ctx.operand);
        if (operand == Type.NOTHING) {
            return Type.NOTHING;
        }
        if (operand instanceof Type.FlagSet fs) {
            return fs;
        }
        if (operand instanceof Type.Instance) {
            return checker.operators.operatorCall(
                    operand, Operators.BIT_NOT, null, null, ctx, ctx.operand.getText());
        }
        if (operand instanceof Type.Union union) {
            if (Type.containsNull(union)) {
                checker.operators.integer(operand, ctx.operand.getText(), ctx.operand);
                return Type.ERROR;
            }
            boolean allIntOrInstance =
                    union.members().stream()
                            .allMatch(
                                    m -> m instanceof Type.Instance || OperatorTypes.isIntegral(m));
            if (!allIntOrInstance) {
                checker.operators.integer(operand, ctx.operand.getText(), ctx.operand);
                return Type.ERROR;
            }
            List<Type> results = new ArrayList<>(union.members().size());
            for (Type m : union.members()) {
                if (m instanceof Type.Instance) {
                    Type r =
                            checker.operators.operatorCall(
                                    m, Operators.BIT_NOT, null, null, ctx, ctx.operand.getText());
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
        if (!checker.operators.integer(operand, ctx.operand.getText(), ctx.operand)
                || TypeChecker.isUnresolved(operand)) {
            return Type.ERROR;
        }
        return OperatorTypes.integralUnaryResult(operand);
    }

    private Type visitNullCoalesce(
            BabbleParser.NullCoalesceContext ctx, Type expected, TypeChecker.Role role) {
        boolean used = role.isUsed();
        Type rightExpected =
                expected != null && expected != Type.ERROR && expected != Type.NOTHING && used
                        ? expected
                        : null;
        Type leftExpected = rightExpected != null ? Type.nullable(rightExpected) : null;
        Type leftType = checker.type(ctx.left, leftExpected, TypeChecker.Role.VALUE);
        TypeEnv baseEnv = checker.walk.env;
        if (leftType == Type.NOTHING) {
            checker.type(ctx.right, rightExpected, role);
            checker.walk.env = baseEnv;
            return Type.NOTHING;
        }
        if (leftType == Type.ERROR) {
            checker.type(ctx.right, rightExpected, role);
            checker.walk.env = baseEnv;
            return Type.ERROR;
        }
        if (!canBeNull(leftType)) {
            checker.warn("Not nullable: " + ctx.left.getText(), ctx);
            checker.type(ctx.right, rightExpected, role);
            checker.walk.env = baseEnv;
            return Type.ERROR;
        }
        if (leftType == Type.NULL) {
            checker.analysisWarn("Left-hand side of 'otherwise' is always null", ctx.left);
        }

        TypeEnv.PathKey lhsPath = checker.narrowing.narrowablePath(ctx.left);
        if (lhsPath != null && leftType != Type.NULL) {
            checker.walk.env = baseEnv.apply(java.util.Map.of(lhsPath, Type.NULL));
        }
        Type rightType = checker.type(ctx.right, rightExpected, role);
        TypeEnv rightEnv = checker.walk.env;

        Type nonNullLeft = leftType == Type.NULL ? Type.NOTHING : Type.withoutNull(leftType);
        if (leftType == Type.NULL) {
            checker.walk.env = rightEnv;
        } else if (rightType == Type.NOTHING) {
            checker.walk.env = baseEnv;
            if (lhsPath != null && nonNullLeft != Type.NOTHING) {
                checker.walk.env = baseEnv.apply(java.util.Map.of(lhsPath, nonNullLeft));
            }
        } else {
            checker.walk.env = TypeEnv.joinBranches(baseEnv, baseEnv, rightEnv, checker.algebra);
        }

        if (rightType == Type.ERROR) {
            return Type.ERROR;
        }
        if (expected != null && expected != Type.ERROR && used) {
            if (leftType != Type.NULL) {
                checker.subsumes(ctx.left, nonNullLeft, expected);
            }
            checker.subsumes(ctx.right, rightType, expected);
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
        checker.coerce(ctx.left, nonNullLeft, joined);
        checker.coerce(ctx.right, rightType, joined);
        return joined;
    }

    private Type visitRangeExpression(BabbleParser.RangeExpressionContext ctx, Type expected) {
        Type expectedElem = null;
        if (expected != null && expected != Type.ERROR && expected != Type.NOTHING) {
            expectedElem = Type.rangeElement(Type.withoutNull(expected));
        }
        Type left =
                expectedElem != null
                        ? checker.check(ctx.left, expectedElem)
                        : checker.synth(ctx.left);
        // §3.4: `1..10.step(5)` / `0..<n.reversed()` parses as `1..(10.step(5))` because
        // member
        // access binds tighter than `..`/`..<`. When the bound's receiver lacks the member and
        // `range of T` has it, suggest parenthesizing the range.
        BabbleParser.SelectorContext unparenSel = findUnparenthesizedRangeSelector(ctx.right);
        if (unparenSel != null) {
            String mName = ScopeAnalysis.selectorName(unparenSel);
            if (MemberTypes.RANGE_MEMBER_NAMES.contains(mName)) {
                Type recvType = checker.synth(unparenSel.nonOrExpr());
                if (recvType != Type.ERROR
                        && !TypeChecker.isUnresolved(recvType)
                        && !checker.members.hasMember(recvType, mName)) {
                    String recvText = unparenSel.nonOrExpr().getText();
                    String rightText = ctx.right.getText();
                    int dotIdx =
                            unparenSel.getChild(1).getText().equals(".")
                                    ? recvText.length()
                                    : rightText.indexOf("." + mName);
                    String suffix =
                            dotIdx >= 0 && dotIdx < rightText.length()
                                    ? rightText.substring(dotIdx)
                                    : "." + mName;
                    String suggestion =
                            "(" + ctx.left.getText() + ctx.op.getText() + recvText + ")" + suffix;
                    checker.warn(
                            "No such member: " + mName + ". Parenthesize the range: " + suggestion,
                            ctx.right);
                    ParserRuleContext mark = ctx.right;
                    while (mark != null) {
                        checker.walk.types.put(mark, Type.ERROR);
                        if (mark == unparenSel) break;
                        if (mark instanceof BabbleParser.CallContext c) mark = c.nonOrExpr();
                        else if (mark instanceof BabbleParser.SelectorContext s)
                            mark = s.nonOrExpr();
                        else break;
                    }
                    return Type.ERROR;
                }
            }
        }
        Type right =
                expectedElem != null
                        ? checker.check(ctx.right, expectedElem)
                        : checker.synth(ctx.right);
        if (left == Type.ERROR
                || right == Type.ERROR
                || TypeChecker.isUnresolved(left)
                || TypeChecker.isUnresolved(right)) {
            return Type.ERROR;
        }
        if (Type.containsNull(left)) {
            checker.warn("Range bound cannot be null: " + left, ctx.left);
            return Type.ERROR;
        }
        if (Type.containsNull(right)) {
            checker.warn("Range bound cannot be null: " + right, ctx.right);
            return Type.ERROR;
        }
        if (Type.isNumericScalar(left) && Type.isNumericScalar(right)) {
            Type.Simple elem = HalfFloatTypes.commonRangeNumeric(left, right);
            checker.coerce(ctx.left, left, elem);
            checker.coerce(ctx.right, right, elem);
            return StaticScalarBounds.refineDiscreteRangeType(checker, ctx, elem);
        }
        if (Type.unrefined(left) == Type.CHAR && Type.unrefined(right) == Type.CHAR) {
            return StaticScalarBounds.refineDiscreteRangeType(checker, ctx, Type.CHAR);
        }
        if (left instanceof Type.Instance li
                && right instanceof Type.Instance ri
                && li.descriptor().isEnum()
                && li.descriptor() == ri.descriptor()) {
            return new Type.JavaInstance(org.babblelang.runtime.jvm.Range.class, List.of(left));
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
                return new Type.JavaInstance(org.babblelang.runtime.jvm.Range.class, List.of(elem));
            }
        }
        checker.warn("Not comparable: " + left + " and " + right, ctx);
        return Type.ERROR;
    }

    private static BabbleParser.SelectorContext findUnparenthesizedRangeSelector(
            ParserRuleContext expr) {
        ParserRuleContext cur = ScopeAnalysis.unwrap(expr);
        BabbleParser.SelectorContext innermost = null;
        while (true) {
            if (cur instanceof BabbleParser.CallContext call) {
                cur = call.nonOrExpr();
            } else if (cur instanceof BabbleParser.SelectorContext sel
                    && sel.nonOrExpr() != null
                    && sel.safe == null) {
                innermost = sel;
                cur = sel.nonOrExpr();
            } else {
                break;
            }
        }
        return innermost;
    }

    private Type visitIsExpression(BabbleParser.IsExpressionContext ctx) {
        Type source = checker.synth(ctx.left);
        Type target = checker.diag.resolveIsTarget(ctx);
        if (target != Type.ERROR && checker.diag.isUncheckedArrayCheck(source, target)) {
            checker.analysisWarn("Unchecked cast: " + target, ctx);
        } else {
            EqualityAndTestChecks.checkIsTest(checker, ctx, source, target);
        }
        return Type.BOOL;
    }

    private Type visitNonNullAssertion(BabbleParser.NonNullAssertionContext ctx) {
        Type source = checker.synth(ctx.nonOrExpr());
        if (source == Type.ERROR || source == Type.NOTHING) {
            return source;
        }
        if (source == Type.NULL) {
            checker.warn("Type error: expected any, got null", ctx.nonOrExpr());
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

    private Type visitCoreScalarRef(BabbleParser.CoreScalarRefContext ctx) {
        String name = ctx.coreScalarKeyword().getText();
        ScopeNode scope = checker.scopeOf(ctx);
        BabbleParser.AxiomExpressionContext axNode = checker.resolveBabbleAxiomNode(name, scope);
        if (axNode != null) {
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

    private Type visitAsExpression(BabbleParser.AsExpressionContext ctx) {
        Type source = checker.synth(ctx.left);
        Type target = checker.annotator.annotation(ctx.right, checker.scopeOf(ctx), true);
        if (target == Type.ERROR) {
            return Type.ERROR;
        }
        boolean hasExplicitCap =
                ctx.right.capPrefix() != null
                        || checker.annotator.aliasCapability(ctx.right, checker.scopeOf(ctx))
                                != null;
        if (hasExplicitCap) {
            org.babblelang.analysis.model.Capability cap =
                    checker.annotator.resolveTypeCapability(
                            ctx.right,
                            target,
                            checker.scopeOf(ctx),
                            org.babblelang.analysis.model.Capability.Position.ANNOTATED_LOCAL);
            checker.walk.declaredCapabilities.put(ctx, cap);
        }
        if (TypeCheckDiagnostics.findErasedGenericName(target) != null) {
            checker.warn("Cannot cast to parameterized type: " + target, ctx.right);
            return Type.ERROR;
        }
        if (target != null
                && Type.anyMatch(
                        target,
                        t -> t instanceof Type.TypeVar tv && tv.kind() == Type.TypeVar.Kind.TYPE)) {
            checker.warn("Cannot cast to type parameter: " + target, ctx.right);
            return Type.ERROR;
        }
        if (Type.containsParallelMarker(target)) {
            checker.warn("Cannot cast to erased parallelism marker: " + target, ctx.right);
            return Type.ERROR;
        }
        if (containsFunction(target)) {
            checker.warn("Cannot cast to a function type", ctx.right);
            return target;
        }
        if (!checker.algebra.canCast(source, target)) {
            checker.reportTypeMismatch(source, target, ctx.left);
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

    private Type visitBooleanOp(
            ParserRuleContext ctx,
            org.antlr.v4.runtime.Token op,
            ParserRuleContext left,
            ParserRuleContext right) {
        Type leftType = checker.synth(left);
        TypeEnv saved = checker.walk.env;
        TypeEnv.Refinement leftRef = checker.narrowing.extractRefinement(left);
        Map<TypeEnv.PathKey, Type> rightGuard =
                op.getType() == BabbleLexer.AND ? leftRef.whenTrue() : leftRef.whenFalse();
        if (!StaticScalarBounds.isBoundsOnlyRefinement(checker, rightGuard, saved)
                && checker.inFile(ctx)) {
            checker.pass.analysis.lowering().markLogicRightNarrowed(ctx);
        }
        checker.walk.env = saved.apply(rightGuard);
        try {
            checker.synth(right);
        } finally {
            checker.walk.env =
                    TypeEnv.joinBranches(saved, checker.walk.env, saved, checker.algebra);
        }
        NumericAndBitwiseBugChecker.checkOperatorPrecedence(
                checker, op.getType(), ctx, left, right, leftType);
        return Type.BOOL;
    }

    private Type visitFunctionLiteral(BabbleParser.FunctionLiteralContext ctx, Type expected) {
        if (checker.inFile(ctx)) {
            checker.walk.functions.add(ctx);
        }
        TypeEnv saved = checker.walk.env;
        checker.walk.env = saved.enterCallable();
        List<org.babblelang.analysis.model.TensorShape.DimConstraint> dimCons =
                checker.annotator.dimConstraintsOf(ctx);
        if (!dimCons.isEmpty()) {
            checker.dimConstraintStack.push(dimCons);
        }
        Type.Function sig;
        try {
            sig = checker.signature(ctx, expected);
            checker.walk.types.put(ctx, sig);
            if (ctx.functionBlock != null
                    && !checker.walk.types.containsKey(ctx.functionBlock)
                    && (ctx.type() == null || checker.results.isEmpty())) {
                if (CallableTyper.isExplicitVoidReturn(ctx)) {
                    checker.synth(ctx.functionBlock, TypeChecker.Role.STATEMENT);
                } else {
                    checker.check(ctx.functionBlock, checker.callableTyper.expectedReturnType(ctx));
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

    private Type visitOverloadExpression(BabbleParser.OverloadExpressionContext ctx) {
        String ownerName = overloadExprOwnerName(ctx);
        List<Type.Function> alts = new ArrayList<>();
        List<BabbleParser.FunctionLiteralContext> flatLiterals = new ArrayList<>();
        List<BabbleParser.FunctionLiteralContext> pendingBodies = new ArrayList<>();
        boolean failed = false;
        for (BabbleParser.ExpressionContext rawOp : ctx.expression()) {
            ParserRuleContext op = ScopeAnalysis.unwrap(rawOp);
            if (op instanceof BabbleParser.FunctionLiteralContext lit) {
                if (checker.inFile(lit)) {
                    checker.walk.functions.add(lit);
                }
                boolean litMissing = false;
                for (BabbleParser.FnParamContext param : lit.fnParameters().fnParam()) {
                    if (param.type() == null) {
                        checker.warn("Missing type: " + param.ident().getText(), param);
                        litMissing = true;
                    }
                }
                if (lit.type() == null) {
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
                    BabbleParser.FunctionLiteralContext lit = checker.walk.functionLiterals.get(fn);
                    flatLiterals.add(lit != null && checker.inFile(lit) ? lit : null);
                } else if (t instanceof Type.Overloaded nested) {
                    alts.addAll(nested.alternatives());
                    List<BabbleParser.FunctionLiteralContext> nestedLits =
                            checker.callableTyper.resolveOverloadLiterals(op);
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
        for (BabbleParser.FunctionLiteralContext lit : pendingBodies) {
            if (lit.functionBlock != null && !checker.walk.types.containsKey(lit.functionBlock)) {
                TypeEnv saved = checker.walk.env;
                checker.walk.env = saved.enterCallable();
                List<org.babblelang.analysis.model.TensorShape.DimConstraint> dimCons =
                        checker.annotator.dimConstraintsOf(lit);
                if (!dimCons.isEmpty()) {
                    checker.dimConstraintStack.push(dimCons);
                }
                try {
                    if (CallableTyper.isExplicitVoidReturn(lit)) {
                        checker.synth(lit.functionBlock, TypeChecker.Role.STATEMENT);
                    } else {
                        checker.check(
                                lit.functionBlock, checker.callableTyper.expectedReturnType(lit));
                    }
                } finally {
                    if (!dimCons.isEmpty()) {
                        checker.dimConstraintStack.pop();
                    }
                    checker.walk.env = saved;
                }
            }
        }
        return result;
    }

    private String overloadExprOwnerName(BabbleParser.OverloadExpressionContext ctx) {
        if (ScopeAnalysis.parent(ctx) instanceof BabbleParser.DefExpressionContext def
                && ScopeAnalysis.isDefValue(def, ctx)) {
            return def.name.getText();
        }
        return "overload";
    }

    private LValue resolveLValue(BabbleParser.AssignExpressionContext ctx, boolean readCurrent) {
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
                    && java.util.List.class.isAssignableFrom(ji.type())) {
                Type elem =
                        ji.typeArguments().isEmpty()
                                ? Type.NULLABLE_ANY
                                : ji.typeArguments().get(0);
                return new LValue.Indexed(elem);
            }
            checker.warn("Cannot assign to .at() on " + receiver, ctx.lhs);
            return new LValue.Implicit(Type.ERROR);
        }
        String name = ScopeAnalysis.assignName(ctx);
        ParserRuleContext receiverExpr = ScopeAnalysis.assignReceiver(ctx);
        if (receiverExpr == null) {
            ScopeNode scope = checker.facts.occurrenceScopes.get(ctx);
            Object resolved = TypeChecker.resolveName(ctx, name, scope);
            if (resolved instanceof ParserRuleContext declaration) {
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
                checker.warn("Cannot assign to axiom: " + name, ctx.lhs);
                return new LValue.Implicit(Type.ERROR);
            }
            if (("wasm".equals(name) && checker.resolveWasmNamespace(scope) != null)
                    || checker.operators.implicitType(name) != null) {
                checker.warn("Cannot assign to def: " + name, ctx.lhs);
                return new LValue.Implicit(Type.ERROR);
            }
            if (checker.isHostBinding(name)) {
                checker.warn("Cannot assign to host binding: " + name, ctx.lhs);
                return new LValue.Implicit(Type.ERROR);
            }
            Type.TypeVar dimVar = checker.annotator.resolveTypeVar(name, ctx.lhs, scope);
            if (dimVar != null && dimVar.isDim()) {
                checker.warn("Cannot reassign dim parameter: " + name, ctx.lhs);
                return new LValue.Implicit(Type.ERROR);
            }
            checker.warn("No such name: " + name, ctx.lhs);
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
        boolean own = receiverExpr instanceof BabbleParser.ThisExpressionContext;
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
                && astMember.declaration instanceof BabbleParser.DefExpressionContext def
                && checker.isLocal(def)
                && checker.inFile(def)) {
            return new LValue.Member(def, null, current, true);
        }
        return new LValue.Member(null, declared, current, false);
    }

    private void writeLValue(
            BabbleParser.AssignExpressionContext ctx,
            LValue target,
            Type value,
            ParserRuleContext errorSite) {
        switch (target) {
            case LValue.JavaField jf -> {
                String error = jf.field().functionError(value, ScopeAnalysis.assignName(ctx));
                if (error != null) {
                    checker.warn(error, errorSite);
                } else {
                    checker.subsumes(errorSite, ctx, value, jf.declaredType());
                }
            }
            case LValue.Local local -> {
                if (local.declaredType() != null) {
                    org.babblelang.analysis.model.Capability localCap =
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

    private Type visitAssignExpression(BabbleParser.AssignExpressionContext ctx) {
        String operator = Operators.compound(ctx.op.getText());
        if (operator != null) {
            return compoundAssignment(ctx, operator);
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
        Type value = checker.check(ctx.value, declared);
        writeLValue(ctx, target, value, ctx.value);
        // The assignment evaluates to what it stored, widened to the target's numeric type
        Coercion coercion = declared == null ? null : checker.algebra.coercion(value, declared);
        return coercion == null ? value : Coercion.resultType(value, coercion);
    }

    /**
     * {@code x op= v}: typed as {@code x = x op v}, the operator's result checked against what the
     * target declares.
     */
    private Type compoundAssignment(BabbleParser.AssignExpressionContext ctx, String operator) {
        LValue target = resolveLValue(ctx, true);
        Type current =
                switch (target) {
                    case LValue.JavaField jf -> jf.currentType();
                    case LValue.Local local -> local.currentType();
                    case LValue.Member member -> member.currentType();
                    case LValue.Indexed indexed -> indexed.elemType();
                    case LValue.Implicit imp -> imp.currentType();
                };
        Type value = checker.synth(ctx.value);
        Type result =
                checker.operators.binaryOp(
                        OperatorTypes.arithmeticToken(operator),
                        operator,
                        ctx,
                        SyntaxText.targetText(ctx),
                        ctx,
                        current,
                        ctx.value.getText(),
                        ctx.value,
                        value);
        if (target instanceof LValue.JavaField jf) {
            checker.subsumes(ctx, result, jf.declaredType());
        } else {
            writeLValue(ctx, target, result, ctx);
        }
        return result;
    }

    private Type visitRecurse(
            BabbleParser.RecurseContext ctx, Type expected, TypeChecker.Role role) {
        BabbleParser.FunctionLiteralContext function = TypeChecker.enclosingFunction(ctx);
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

    private Type checkIntLiteral(
            ParserRuleContext ctx, String digits, boolean negated, Type expected) {
        if (negated && org.babblelang.parser.NumericLiterals.isZeroInteger(digits)) {
            NumericAndBitwiseBugChecker.checkNegativeZeroInt(checker, ctx, false);
        }
        String full = negated ? "-" + digits : digits;
        Type target = contextualNumericTarget(expected);
        if (target == Type.BYTE) {
            try {
                checker.walk.resolvedLiterals.put(
                        ctx, org.babblelang.parser.NumericLiterals.parseByte(digits, negated));
            } catch (NumberFormatException e) {
                checker.warn("Out of byte range: " + full, ctx);
            }
            return Type.BYTE;
        }
        if (target == Type.SHORT) {
            try {
                checker.walk.resolvedLiterals.put(
                        ctx, org.babblelang.parser.NumericLiterals.parseShort(digits, negated));
            } catch (NumberFormatException e) {
                checker.warn("Out of short range: " + full, ctx);
            }
            return Type.SHORT;
        }
        if (target == Type.FLOAT16 || target == Type.BFLOAT16) {
            return HalfFloatTypes.adaptIntLiteral(checker, ctx, digits, negated, target);
        }
        if (target == Type.LONG) {
            if (org.babblelang.parser.NumericLiterals.isNonDecimal(digits)) {
                try {
                    int intVal = org.babblelang.parser.NumericLiterals.parseInt(digits, negated);
                    checker.walk.resolvedLiterals.put(ctx, (long) intVal);
                } catch (NumberFormatException e) {
                    checker.warn("Integer out of range: " + full, ctx);
                }
            } else {
                try {
                    checker.walk.resolvedLiterals.put(
                            ctx, org.babblelang.parser.NumericLiterals.parseLong(digits, negated));
                } catch (NumberFormatException e) {
                    checker.warn("Out of long range: " + full, ctx);
                }
            }
            return Type.LONG;
        }
        try {
            int val = org.babblelang.parser.NumericLiterals.parseInt(digits, negated);
            if (negated) {
                checker.walk.resolvedLiterals.put(ctx, val);
            }
        } catch (NumberFormatException e) {
            checker.warn("Integer out of range: " + full, ctx);
        }
        return Type.INT;
    }

    private Type checkLongLiteral(ParserRuleContext ctx, String raw, boolean negated) {
        try {
            long val = org.babblelang.parser.NumericLiterals.parseLong(raw, negated);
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

    private Type checkFloatLiteral(ParserRuleContext ctx, String raw, boolean negated) {
        String digits =
                org.babblelang.parser.NumericLiterals.stripUnderscores(
                        raw.substring(0, raw.length() - 1));
        String full = negated ? "-" + digits : digits;
        float val = org.babblelang.parser.NumericLiterals.parseFloat(raw, negated);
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

    private Type checkDoubleLiteral(
            ParserRuleContext ctx, String raw, boolean negated, Type expected) {
        boolean explicitDouble = raw.endsWith("d") || raw.endsWith("D");
        String digits =
                org.babblelang.parser.NumericLiterals.stripUnderscores(
                        explicitDouble ? raw.substring(0, raw.length() - 1) : raw);
        String full = negated ? "-" + digits : digits;
        Type target = !explicitDouble ? contextualNumericTarget(expected) : null;
        if (target == Type.FLOAT16 || target == Type.BFLOAT16) {
            return HalfFloatTypes.adaptDoubleLiteral(checker, ctx, raw, negated, target);
        }
        if (target == Type.FLOAT) {
            float fv = org.babblelang.parser.NumericLiterals.parseFloat(raw, negated);
            if (Float.isInfinite(fv)) {
                checker.warn("Out of float range: " + (negated ? "-" : "") + raw, ctx);
            } else {
                checker.walk.resolvedLiterals.put(ctx, fv);
                NumericAndBitwiseBugChecker.checkFloatPrecision(checker, ctx, full, fv, false);
            }
            return Type.FLOAT;
        }
        double dv = org.babblelang.parser.NumericLiterals.parseDouble(raw, negated);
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

    private Type visitReturnExpression(BabbleParser.ReturnExpressionContext ctx) {
        BabbleParser.FunctionLiteralContext function = TypeChecker.enclosingFunction(ctx);
        Type returnType =
                function != null ? checker.callableTyper.expectedReturnType(function) : null;
        Type value =
                ctx.expression() != null ? checker.check(ctx.expression(), returnType) : Type.NULL;
        if (function != null && function.type() != null) {
            org.babblelang.analysis.model.QualType qt =
                    checker.annotator.qualAnnotation(
                            function.type(),
                            checker.scopeOf(function),
                            org.babblelang.analysis.model.Capability.Position.RETURN);
            Type expectedRet = checker.pathDims.instantiateBodyParams(function, qt.type());
            ParserRuleContext site = ctx.expression() != null ? ctx.expression() : ctx;
            if (qt.capability() == org.babblelang.analysis.model.Capability.CONST_BORROWED) {
                checker.subsumesBorrow(site, ctx, value, expectedRet);
            } else {
                checker.subsumes(site, ctx, value, expectedRet);
            }
        }
        return Type.NOTHING;
    }

    private Type visitTypeApply(BabbleParser.TypeApplyContext c) {
        if (c.nonOrExpr() instanceof BabbleParser.SelectorContext sel
                && sel.nonOrExpr() != null
                && sel.safe == null) {
            Type recv = checker.synth(sel.nonOrExpr(), TypeChecker.Role.SELECTOR_RECEIVER);
            if (recv instanceof Type.Tensor tensor) {
                Type applied =
                        TensorTypes.applyTensorMethodTypes(
                                checker, tensor, sel.memberName().getText(), c.typeArguments(), c);
                if (applied != null) {
                    return applied;
                }
            }
        }
        return checker.callSolver.applyTypes(
                c, checker.synth(c.nonOrExpr(), TypeChecker.Role.CALLEE));
    }

    private Type visitBreakExpression(BabbleParser.BreakExpressionContext ctx) {
        TypeChecker.LoopContext loop = checker.walk.loopStack.peek();
        if (ctx.expression() != null) {
            Type value = checker.check(ctx.expression(), loop != null ? loop.expected : null);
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
