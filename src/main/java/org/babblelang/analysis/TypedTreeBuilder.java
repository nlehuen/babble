package org.babblelang.analysis;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.ParseTree;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.BindingInfo;
import org.babblelang.analysis.typed.LoopId;
import org.babblelang.analysis.typed.SourceSpan;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedPattern;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.analysis.typed.TypedTypeDecl;
import org.babblelang.common.ClassShape;
import org.babblelang.parser.BabbleParser;
import org.babblelang.parser.StringLiterals;
import org.babblelang.runtime.jvm.Operators;

/**
 * Stage-1 builder translating a type-checked ANTLR4 {@link BabbleParser.FileContext} and its {@link
 * TypingResults} into a canonical, ANTLR-free {@link TypedProgramTree} ({@code BIP053-I1}).
 *
 * <p>Transitional for Stage 1: in Stage 2, emission folds directly into {@link TypeChecker} and
 * this builder alongside {@link TypedDeclBuilder}, {@link TypingResults}, and {@link TypedProgram}
 * are deleted.
 */
final class TypedTreeBuilder {
    /**
     * Stage-1 build output with transitional AST-to-Typed lookup maps for incremental migration.
     */
    record BuildResult(
            TypedProgramTree tree,
            Map<ParserRuleContext, Integer> callableIds,
            Map<ParserRuleContext, Integer> typeDeclIds,
            Map<ParserRuleContext, BindingId> declBindings,
            Map<ParserRuleContext, TypedExpr> exprByCtx) {
        TypedCallable callableOf(ParserRuleContext ctx) {
            Integer id = callableIds.get(ctx);
            return id != null ? tree.callable(id) : null;
        }

        TypedTypeDecl typeDeclOf(ParserRuleContext ctx) {
            Integer id = typeDeclIds.get(ctx);
            return id != null ? tree.typeDecl(id) : null;
        }
    }

    final BlockScopes pass;
    final TypeChecker checker;
    final TypingResults results;
    final Resolution resolution;
    final boolean captureAstOrigins;
    final TypedDeclBuilder decls;

    int nextNodeId = 1;
    int nextBindingId = 1;
    int nextCallableId = 1;
    int nextTypeDeclId = 1;
    int nextLoopId = 1;
    int nextPatternId = 1;
    int nextCatchId = 1;

    final Map<ParserRuleContext, Integer> callableIds = new IdentityHashMap<>();
    final Map<ParserRuleContext, Integer> typeDeclIds = new IdentityHashMap<>();
    final Map<TypeNode, Integer> typeNodeIds = new IdentityHashMap<>();
    final Map<Object, BindingId> bindingIds = new IdentityHashMap<>();
    final Map<ParserRuleContext, BindingId> declBindings = new IdentityHashMap<>();
    final Map<BindingId, BindingInfo> bindingInfos = new LinkedHashMap<>();
    final Map<BindingId, Integer> boundCallableIds = new LinkedHashMap<>();
    final Map<ParserRuleContext, TypedExpr> exprByCtx = new IdentityHashMap<>();

    final Map<Integer, Integer> exprWidenRanks = new java.util.HashMap<>();
    final Map<Integer, Object> resolvedLiterals = new java.util.HashMap<>();
    final Map<Integer, String> exprCallChecks = new java.util.HashMap<>();
    final Map<Integer, LoweringTargets.JavaSamTarget> exprSamTargets = new java.util.HashMap<>();
    final Map<Integer, LoweringTargets.OverloadSelection> exprOverloadSelections =
            new java.util.HashMap<>();
    final Map<Integer, org.babblelang.analysis.typed.TypedOverloadResolution>
            resolvedOverloadCalls = new java.util.HashMap<>();
    final Map<Integer, PrimitiveKind> resolvedRestKinds = new java.util.HashMap<>();
    final Map<Integer, LoweringTargets.SpreadAdapt[]> resolvedSpreadAdapts =
            new java.util.HashMap<>();
    final Map<Type.Function, Integer> functionLiteralIds = new IdentityHashMap<>();
    final java.util.Set<Integer> moduleImportNodeIds = new java.util.HashSet<>();
    final java.util.Set<Integer> nonCyclicStaticImportNodeIds = new java.util.HashSet<>();
    final Map<Integer, TypedExpr> exprByNodeId = new java.util.HashMap<>();
    final Map<BabbleParser.InitExpressionContext, Integer> initBlockCallableIds =
            new IdentityHashMap<>();

    final Map<ParserRuleContext, Type> inferredDefsSnapshot;
    final Map<ParserRuleContext, Type> inferredMembersSnapshot;
    final Map<ParserRuleContext, Type> inferredParamsSnapshot;

    final List<TypedTypeDecl> builtTypes = new ArrayList<>();
    final List<TypedCallable> builtCallables = new ArrayList<>();
    final Map<Integer, TypedCallable> callablesById = new LinkedHashMap<>();

    final Deque<LoopId> loopStack = new ArrayDeque<>();
    final Deque<Integer> callableStack = new ArrayDeque<>();
    final Deque<Integer> typeDeclStack = new ArrayDeque<>();
    int insideFunctionDepth = 0;

    private TypedTreeBuilder(BlockScopes pass, TypeChecker checker, boolean captureAstOrigins) {
        this.pass = pass;
        this.checker = checker;
        this.results = checker.typingResults();
        this.resolution = pass.analysis.resolution();
        this.captureAstOrigins = captureAstOrigins;
        this.inferredDefsSnapshot = checker.slots.inferredSnapshot(SlotInference.DEFS);
        this.inferredMembersSnapshot = checker.slots.inferredSnapshot(SlotInference.MEMBERS);
        this.inferredParamsSnapshot = checker.slots.inferredSnapshot(SlotInference.PARAMS);
        this.decls = new TypedDeclBuilder(this);
    }

    static BuildResult build(
            BlockScopes pass,
            TypeChecker checker,
            BabbleParser.FileContext file,
            boolean captureAstOrigins) {
        return new TypedTreeBuilder(pass, checker, captureAstOrigins).run(file);
    }

    private BuildResult run(BabbleParser.FileContext file) {
        for (TypeNode node : pass.types) {
            int tid = nextTypeDeclId++;
            typeNodeIds.put(node, tid);
            if (node.ctx != null) {
                typeDeclIds.put(node.ctx, tid);
            }
            for (TypeNode.Constructor ctor : node.constructors) {
                ParserRuleContext key = ctor.isPrimary ? node.ctx : ctor.initBlock;
                if (key != null && !callableIds.containsKey(key)) {
                    callableIds.put(key, nextCallableId++);
                }
            }
            if (node.objectInit != null && !callableIds.containsKey(node.objectInit)) {
                callableIds.put(node.objectInit, nextCallableId++);
            }
        }
        discoverFunctions(file);

        callableStack.push(0);
        List<TypedExpr> topLevelStmts = new ArrayList<>(file.expression().size());
        for (BabbleParser.ExpressionContext expr : file.expression()) {
            topLevelStmts.add(buildExpr(expr));
        }
        callableStack.pop();

        for (TypeNode node : pass.types) {
            decls.ensureTypeDeclBuilt(node);
        }
        for (Map.Entry<ParserRuleContext, Integer> entry : callableIds.entrySet()) {
            if (!callablesById.containsKey(entry.getValue())
                    && entry.getKey() instanceof BabbleParser.FunctionLiteralContext fn) {
                decls.buildFunctionCallable(fn, -1, null, false);
            }
        }
        for (Map.Entry<Type.Function, BabbleParser.FunctionLiteralContext> entry :
                results.functionLiterals.entrySet()) {
            BabbleParser.FunctionLiteralContext lit = entry.getValue();
            if (lit != null && checker.inFile(lit)) {
                int cid = callableIds.getOrDefault(lit, -1);
                if (cid > 0) {
                    functionLiteralIds.put(entry.getKey(), cid);
                }
            }
        }

        org.babblelang.analysis.typed.TypedTypingFacts typingFacts =
                new org.babblelang.analysis.typed.TypedTypingFacts(
                        exprWidenRanks,
                        resolvedLiterals,
                        exprCallChecks,
                        exprSamTargets,
                        exprOverloadSelections,
                        resolvedOverloadCalls,
                        resolvedRestKinds,
                        resolvedSpreadAdapts,
                        functionLiteralIds,
                        moduleImportNodeIds,
                        nonCyclicStaticImportNodeIds,
                        exprByNodeId);
        int fileStartLine = file.getStart() != null ? file.getStart().getLine() : 1;
        AnalysisSession session = pass.analysis.session();
        TypedProgramTree tree =
                new TypedProgramTree(
                        fileStartLine,
                        pass.analysis.moduleInterface(),
                        pass.analysis.importedModules(),
                        session != null ? session::typeHierarchy : null,
                        builtTypes,
                        builtCallables,
                        topLevelStmts,
                        resolveFrameBindings(file),
                        Arrays.asList(pass.analysis.declared(file)),
                        pass.analysis.declaredFinals(file),
                        List.of(pass.analysis.exports()),
                        bindingInfos,
                        boundCallableIds,
                        typingFacts);
        tree.lowering().setWasmImports(pass.analysis.lowering().wasmImports());
        return new BuildResult(tree, callableIds, typeDeclIds, declBindings, exprByCtx);
    }

    private void discoverFunctions(ParseTree tree) {
        if (tree instanceof BabbleParser.FunctionLiteralContext fn) {
            callableIds.computeIfAbsent(fn, k -> nextCallableId++);
        }
        for (int i = 0; i < tree.getChildCount(); i++) {
            discoverFunctions(tree.getChild(i));
        }
    }

    // ---------------------------------------------------------------- expressions

    TypedExpr buildExpr(BabbleParser.ExpressionContext ctx) {
        if (ctx == null) {
            return new TypedExpr.Literal(
                    nextNodeId++,
                    TypedExpr.LiteralKind.NULL,
                    null,
                    null,
                    Type.NULL,
                    Capability.DEFAULT,
                    SourceSpan.UNKNOWN,
                    null);
        }
        TypedExpr cached = exprByCtx.get(ctx);
        if (cached != null) {
            return cached;
        }
        TypedExpr built = dispatchExpr(ctx);
        recordExprFacts(ctx, built);
        if (!(ctx instanceof BabbleParser.ForExpressionContext)) {
            Integer rank = results.widened.get(ctx);
            if (rank != null && rank > 0) {
                exprWidenRanks.put(built.nodeId(), rank);
                if (!(ctx instanceof BabbleParser.DefExpressionContext)
                        && !(ctx instanceof BabbleParser.AssignExpressionContext)) {
                    Type widenedType = wideningRankToType(rank);
                    if (widenedType != null) {
                        TypedExpr wrapped =
                                new TypedExpr.Widen(
                                        nextNodeId++,
                                        built,
                                        rank,
                                        widenedType,
                                        Capability.ofType(widenedType),
                                        built.span(),
                                        origin(ctx));
                        exprByNodeId.put(wrapped.nodeId(), wrapped);
                        exprWidenRanks.put(wrapped.nodeId(), rank);
                        built = wrapped;
                    }
                }
            }
        }
        exprByCtx.put(ctx, built);
        return built;
    }

    private void recordExprFacts(ParserRuleContext ctx, TypedExpr node) {
        if (ctx == null || node == null) {
            return;
        }
        int nid = node.nodeId();
        exprByNodeId.put(nid, node);
        Object rl = results.resolvedLiterals.get(ctx);
        if (rl != null) {
            resolvedLiterals.put(nid, rl);
        }
        String cc = results.callChecks.get(ctx);
        if (cc != null) {
            exprCallChecks.put(nid, cc);
        }
        LoweringTargets.JavaSamTarget sam = results.samTargets.get(ctx);
        if (sam != null) {
            exprSamTargets.put(nid, sam);
        }
        LoweringTargets.OverloadSelection ovSel = results.overloadSelections.get(ctx);
        if (ovSel != null) {
            exprOverloadSelections.put(nid, ovSel);
        }
        TypeChecker.ResolvedOverloadCall ov = results.resolvedOverloadCalls.get(ctx);
        if (ov != null) {
            resolvedOverloadCalls.put(nid, decls.toTypedOverloadResolution(ov));
        }
        if (ctx instanceof BabbleParser.CallContext call) {
            PrimitiveKind rk = checker.callSolver.resolvedRestKind(call);
            if (rk != null) {
                resolvedRestKinds.put(nid, rk);
            }
            LoweringTargets.SpreadAdapt[] sa = checker.callSolver.resolvedSpreadAdapts(call);
            if (sa != null) {
                resolvedSpreadAdapts.put(nid, sa);
            }
            if (pass.modules.containsKey(call)) {
                moduleImportNodeIds.add(nid);
            }
            if (pass.analysis.isNonCyclicStaticImport(call)) {
                nonCyclicStaticImportNodeIds.add(nid);
            }
        }
    }

    private static Type wideningRankToType(int rank) {
        return switch (rank) {
            case 1 -> Type.SHORT;
            case 2 -> Type.INT;
            case 3 -> Type.LONG;
            case 4 -> Type.FLOAT;
            case 5 -> Type.DOUBLE;
            default -> null;
        };
    }

    private TypedExpr dispatchExpr(BabbleParser.ExpressionContext ctx) {
        return switch (ctx) {
            case BabbleParser.IfExpressionContext c -> buildIf(c.ifExpr(), c);
            case BabbleParser.MatchExpressionContext c -> buildMatch(c);
            case BabbleParser.DefExpressionContext c -> buildDef(c);
            case BabbleParser.InitExpressionContext c ->
                    new TypedExpr.NoOp(
                            nextNodeId++,
                            TypedExpr.NoOpKind.AXIOM,
                            initBlockCallableIds.getOrDefault(c, -1),
                            Type.NULL,
                            Capability.DEFAULT,
                            spanOf(c),
                            origin(c));
            case BabbleParser.TypeAliasExpressionContext c ->
                    noOp(c, TypedExpr.NoOpKind.TYPE_ALIAS);
            case BabbleParser.AxiomExpressionContext c -> noOp(c, TypedExpr.NoOpKind.AXIOM);
            case BabbleParser.WhileExpressionContext c -> buildWhile(c);
            case BabbleParser.ForExpressionContext c -> buildFor(c);
            case BabbleParser.TryExpressionContext c -> buildTry(c);
            case BabbleParser.ClassExpressionContext c -> buildTypeDeclExpr(c);
            case BabbleParser.InterfaceExpressionContext c -> buildTypeDeclExpr(c);
            case BabbleParser.ObjectExpressionContext c -> buildTypeDeclExpr(c);
            case BabbleParser.FunctionLiteralContext c -> buildLambdaExpr(c);
            case BabbleParser.OverloadExpressionContext c -> buildOverloadLiteral(c);
            case BabbleParser.ThisExpressionContext c -> buildThis(c);
            case BabbleParser.SuperExpressionContext c -> buildSuper(c);
            case BabbleParser.SelectorContext c -> buildSelector(c);
            case BabbleParser.NonNullAssertionContext c -> buildNonNullAssert(c);
            case BabbleParser.CoreCollectionContext c ->
                    coreRef(
                            c,
                            TypedExpr.CoreRefKind.COLLECTION,
                            c.coreCollectionKeyword().getText());
            case BabbleParser.CoreScalarRefContext c -> buildCoreScalarRef(c);
            case BabbleParser.CoreExceptionRefContext c ->
                    coreRef(c, TypedExpr.CoreRefKind.EXCEPTION, "exception");
            case BabbleParser.TypeApplyContext c ->
                    new TypedExpr.TypeApplyExpr(
                            nextNodeId++,
                            buildExpr(c.expression()),
                            List.of(),
                            results.overloadSelections.get(c),
                            typeOf(c),
                            capOf(c),
                            spanOf(c),
                            origin(c));
            case BabbleParser.CallContext c -> buildCall(c);
            case BabbleParser.BlockExpressionContext c -> buildBlock(c.block(), c);
            case BabbleParser.NegateContext c -> buildUnary(c, TypedExpr.UnaryKind.NEGATE);
            case BabbleParser.BooleanNotContext c -> buildUnary(c, TypedExpr.UnaryKind.NOT);
            case BabbleParser.BinaryOpContext c -> buildBinaryOp(c);
            case BabbleParser.BooleanOpContext c ->
                    new TypedExpr.BooleanOp(
                            nextNodeId++,
                            c.op.getText().equals("and"),
                            buildExpr(c.left),
                            buildExpr(c.right),
                            typeOf(c),
                            capOf(c),
                            spanOf(c),
                            origin(c));
            case BabbleParser.RangeExpressionContext c -> buildRangeExpr(c);
            case BabbleParser.IsExpressionContext c ->
                    new TypedExpr.TypeTest(
                            nextNodeId++,
                            buildExpr(c.left),
                            results.isTargetTypes.get(c),
                            pass.analysis.lowering().isBuiltin(c),
                            Type.BOOL,
                            Capability.DEFAULT,
                            spanOf(c),
                            origin(c));
            case BabbleParser.InExpressionContext c ->
                    new TypedExpr.In(
                            nextNodeId++,
                            buildExpr(c.left),
                            buildExpr(c.right),
                            c.negated != null,
                            checker.matchTyper.membershipTargets().get(c),
                            Type.BOOL,
                            Capability.DEFAULT,
                            spanOf(c),
                            origin(c));
            case BabbleParser.AsExpressionContext c ->
                    new TypedExpr.TypeCast(
                            nextNodeId++,
                            buildExpr(c.left),
                            typeOf(c),
                            results.asSamTargets.get(c),
                            typeOf(c),
                            capOf(c),
                            spanOf(c),
                            origin(c));
            case BabbleParser.AssignExpressionContext c -> buildAssign(c);
            case BabbleParser.NullContext c -> literal(c, TypedExpr.LiteralKind.NULL, null);
            case BabbleParser.BooleanContext c ->
                    literal(c, TypedExpr.LiteralKind.BOOL, Boolean.parseBoolean(c.getText()));
            case BabbleParser.RecurseContext c -> buildRecurse(c);
            case BabbleParser.LongLiteralContext c ->
                    literal(c, TypedExpr.LiteralKind.LONG, decls.parseLongLit(c));
            case BabbleParser.IntegerContext c ->
                    new TypedExpr.Literal(
                            nextNodeId++,
                            integerKind(typeOf(c)),
                            decls.parseIntLit(c),
                            c.getText(),
                            typeOf(c),
                            capOf(c),
                            spanOf(c),
                            origin(c));
            case BabbleParser.FloatLiteralContext c ->
                    literal(c, TypedExpr.LiteralKind.FLOAT, decls.parseFloatLit(c));
            case BabbleParser.DoubleContext c ->
                    literal(
                            c,
                            typeOf(c) == Type.FLOAT
                                    ? TypedExpr.LiteralKind.FLOAT
                                    : TypedExpr.LiteralKind.DOUBLE,
                            decls.parseDoubleLit(c));
            case BabbleParser.CharLiteralContext c ->
                    literal(c, TypedExpr.LiteralKind.CHAR, decls.parseCharLit(c));
            case BabbleParser.StringContext c ->
                    literal(c, TypedExpr.LiteralKind.STRING, StringLiterals.decode(c));
            case BabbleParser.ReturnExpressionContext c ->
                    new TypedExpr.Return(
                            nextNodeId++,
                            currentCallableId(),
                            buildExpr(c.expression()),
                            Type.NOTHING,
                            Capability.DEFAULT,
                            spanOf(c),
                            origin(c));
            case BabbleParser.ForeverExpressionContext c ->
                    new TypedExpr.Forever(
                            nextNodeId++,
                            buildExpr(c.expression()),
                            typeOf(c),
                            capOf(c),
                            spanOf(c),
                            origin(c));
            case BabbleParser.BreakExpressionContext c ->
                    new TypedExpr.Break(
                            nextNodeId++,
                            loopStack.peek(),
                            c.expression() != null ? buildExpr(c.expression()) : null,
                            Type.NOTHING,
                            Capability.DEFAULT,
                            spanOf(c),
                            origin(c));
            case BabbleParser.ContinueExpressionContext c ->
                    new TypedExpr.Continue(
                            nextNodeId++,
                            loopStack.peek(),
                            Type.NOTHING,
                            Capability.DEFAULT,
                            spanOf(c),
                            origin(c));
            case BabbleParser.ThrowExpressionContext c ->
                    new TypedExpr.Throw(
                            nextNodeId++,
                            buildExpr(c.expression()),
                            Type.NOTHING,
                            Capability.DEFAULT,
                            spanOf(c),
                            origin(c));
            default -> literal(ctx, TypedExpr.LiteralKind.NULL, null);
        };
    }

    private TypedExpr buildCoreScalarRef(BabbleParser.CoreScalarRefContext ctx) {
        String name = ctx.coreScalarKeyword().getText();
        if (resolution != null) {
            Resolution.Variable v = resolution.variable(ctx);
            if (v != null) {
                BindingId binding = resolveResolutionVar(v, ctx);
                return new TypedExpr.VarRef(
                        nextNodeId++,
                        binding,
                        name,
                        binding.kind() == BindingId.BindingKind.PARAM
                                ? TypedExpr.VarRefKind.PARAM
                                : TypedExpr.VarRefKind.LOCAL,
                        false,
                        false,
                        false,
                        typeOf(ctx),
                        capOf(ctx),
                        spanOf(ctx),
                        origin(ctx));
            }
        }
        return new TypedExpr.CoreTypeRef(
                nextNodeId++,
                TypedExpr.CoreRefKind.SCALAR,
                name,
                pass.analysis.isFinalName(ctx, name),
                pass.analysis.isDefinitelyDefinedFromSessionOrPrelude(ctx, name),
                pass.analysis.resolvesToFileScope(ctx, name),
                typeOf(ctx),
                capOf(ctx),
                spanOf(ctx),
                origin(ctx));
    }

    TypedExpr buildBlock(BabbleParser.BlockContext block, ParserRuleContext wrapperCtx) {
        if (block == null) {
            return new TypedExpr.Block(
                    nextNodeId++,
                    List.of(),
                    false,
                    List.of(),
                    List.of(),
                    new boolean[0],
                    false,
                    Type.NULL,
                    Capability.DEFAULT,
                    SourceSpan.UNKNOWN,
                    null);
        }
        List<TypedExpr> stmts = new ArrayList<>(block.expression().size());
        for (BabbleParser.ExpressionContext e : block.expression()) {
            stmts.add(buildExpr(e));
        }
        ParserRuleContext originCtx = wrapperCtx != null ? wrapperCtx : block;
        Type t = typeOf(originCtx);
        if (t == Type.ERROR && wrapperCtx != null) {
            t = typeOf(block);
        }
        int innerWiden = results.widened.getOrDefault(block, 0);
        TypedExpr.Block blk =
                new TypedExpr.Block(
                        nextNodeId++,
                        stmts,
                        wrapperCtx != null,
                        innerWiden,
                        pass.analysis.opensScope(block),
                        resolveFrameBindings(block),
                        Arrays.asList(pass.analysis.declared(block)),
                        pass.analysis.declaredFinals(block),
                        resolution != null && resolution.isNamespaceScope(block),
                        t,
                        Capability.ofType(t),
                        spanOf(originCtx),
                        origin(originCtx));
        if (wrapperCtx == null) {
            recordExprFacts(block, blk);
            if (innerWiden > 0) {
                exprWidenRanks.put(blk.nodeId(), innerWiden);
            }
        }
        return blk;
    }

    private TypedExpr buildIf(BabbleParser.IfExprContext ctx, ParserRuleContext outer) {
        TypedExpr cond = buildExpr(ctx.test);
        TypedExpr thenB = buildBlock(ctx.thenBlock, null);
        TypedExpr elseB =
                ctx.elseIf != null
                        ? buildIf(ctx.elseIf, null)
                        : (ctx.elseBlock != null ? buildBlock(ctx.elseBlock, null) : null);
        ParserRuleContext originCtx = outer != null ? outer : ctx;
        Type t = typeOf(originCtx);
        TypedExpr.If node =
                new TypedExpr.If(
                        nextNodeId++,
                        cond,
                        thenB,
                        elseB,
                        t,
                        Capability.ofType(t),
                        spanOf(originCtx),
                        origin(originCtx));
        if (outer == null) {
            recordExprFacts(ctx, node);
        }
        int innerWiden = results.widened.getOrDefault(ctx, 0);
        if (innerWiden > 0) {
            exprWidenRanks.merge(node.nodeId(), innerWiden, Math::max);
        }
        return node;
    }

    private TypedExpr buildWhile(BabbleParser.WhileExpressionContext ctx) {
        LoopId lid = new LoopId(nextLoopId++);
        TypedExpr cond = buildExpr(ctx.test);
        loopStack.push(lid);
        TypedExpr body = buildBlock(ctx.whileBlock, null);
        loopStack.pop();
        return new TypedExpr.While(
                nextNodeId++,
                lid,
                cond,
                body,
                isAcknowledgedByForever(ctx),
                typeOf(ctx),
                capOf(ctx),
                spanOf(ctx),
                origin(ctx));
    }

    private static boolean isAcknowledgedByForever(ParserRuleContext loop) {
        ParserRuleContext node = loop;
        while (true) {
            ParserRuleContext parent = node.getParent();
            if (parent instanceof BabbleParser.ForeverExpressionContext) {
                return true;
            }
            if (parent instanceof BabbleParser.BlockContext b
                    && b.expression().size() == 1
                    && b.getParent() instanceof BabbleParser.BlockExpressionContext be) {
                node = be;
                continue;
            }
            return false;
        }
    }

    private TypedExpr buildFor(BabbleParser.ForExpressionContext ctx) {
        LoopId lid = new LoopId(nextLoopId++);
        TypedExpr iterable = buildExpr(ctx.iterable);
        BindingId binding = registerBinding(ctx, ctx.name.getText(), BindingId.BindingKind.FOR_VAR);
        TypeChecker.ForIterableInfo info = results.forInfos.get(ctx);
        TypedExpr.ForInfo forInfo =
                info != null
                        ? new TypedExpr.ForInfo(
                                info.kind(),
                                info.arrayClass(),
                                info.elemType(),
                                info.babbleIterable(),
                                info.babbleIterator(),
                                info.iteratorFn(),
                                info.hasNextFn(),
                                info.nextFn())
                        : null;
        loopStack.push(lid);
        TypedExpr body = buildBlock(ctx.forBlock, null);
        loopStack.pop();
        return new TypedExpr.For(
                nextNodeId++,
                lid,
                binding,
                ctx.name.getText(),
                declTypeOf(ctx),
                iterable,
                mapForProtocol(info),
                forInfo,
                info != null ? info.elemType() : Type.ANY,
                results.widened.getOrDefault(ctx, 0),
                results.forElemSamTargets.get(ctx),
                null,
                body,
                typeOf(ctx),
                capOf(ctx),
                spanOf(ctx),
                origin(ctx));
    }

    private TypedExpr buildTry(BabbleParser.TryExpressionContext ctx) {
        TypedExpr tryBody = buildBlock(ctx.tryBlock, null);
        List<TypedExpr.TypedCatch> catches = new ArrayList<>(ctx.catchClause().size());
        for (BabbleParser.CatchClauseContext cc : ctx.catchClause()) {
            BindingId b =
                    cc.name != null
                            ? registerBinding(
                                    cc, cc.name.getText(), BindingId.BindingKind.CATCH_VAR)
                            : null;
            catches.add(
                    new TypedExpr.TypedCatch(
                            nextCatchId++,
                            b,
                            cc.name != null ? cc.name.getText() : null,
                            cc.type() != null,
                            results.catchTargetTypes.get(cc),
                            buildBlock(cc.catchBlock, null),
                            spanOf(cc),
                            origin(cc)));
        }
        TypedExpr fin = ctx.finallyBlock != null ? buildBlock(ctx.finallyBlock, null) : null;
        return new TypedExpr.Try(
                nextNodeId++,
                tryBody,
                catches,
                fin,
                typeOf(ctx),
                capOf(ctx),
                spanOf(ctx),
                origin(ctx));
    }

    private TypedExpr buildMatch(BabbleParser.MatchExpressionContext ctx) {
        TypedExpr scrutinee = buildExpr(ctx.scrutinee);
        List<TypedExpr.TypedMatchArm> arms = new ArrayList<>(ctx.caseClause().size());
        for (BabbleParser.CaseClauseContext cc : ctx.caseClause()) {
            arms.add(
                    new TypedExpr.TypedMatchArm(
                            buildPattern(cc.pattern()),
                            resolveFrameBindings(cc),
                            cc.guard != null ? buildExpr(cc.guard) : null,
                            buildBlock(cc.armBlock, null),
                            results.widened.getOrDefault(cc.armBlock, 0),
                            spanOf(cc),
                            origin(cc)));
        }
        TypedExpr.TypedMatchElse elseArm = null;
        if (ctx.elseClause() != null) {
            BabbleParser.ElseClauseContext ec = ctx.elseClause();
            BindingId eb =
                    ec.name != null
                            ? registerBinding(
                                    ec, ec.name.getText(), BindingId.BindingKind.PATTERN_VAR)
                            : null;
            elseArm =
                    new TypedExpr.TypedMatchElse(
                            eb,
                            buildBlock(ec.elseBlock, null),
                            results.widened.getOrDefault(ec.elseBlock, 0),
                            spanOf(ec),
                            origin(ec));
        }
        boolean exhaustive = Boolean.TRUE.equals(checker.matchTyper.matchExhaustive().get(ctx));
        return new TypedExpr.Match(
                nextNodeId++,
                scrutinee,
                arms,
                elseArm,
                exhaustive,
                typeOf(ctx),
                capOf(ctx),
                spanOf(ctx),
                origin(ctx));
    }

    private TypedPattern buildPattern(BabbleParser.PatternContext ctx) {
        List<BabbleParser.AtomicPatternContext> atoms = ctx.atomicPattern();
        if (atoms.size() == 1) {
            return buildAtomicPattern(atoms.get(0));
        }
        List<TypedPattern> alts = new ArrayList<>(atoms.size());
        for (BabbleParser.AtomicPatternContext a : atoms) {
            alts.add(buildAtomicPattern(a));
        }
        return new TypedPattern.Or(nextPatternId++, alts, spanOf(ctx), origin(ctx));
    }

    private TypedPattern buildAtomicPattern(BabbleParser.AtomicPatternContext ctx) {
        return switch (ctx) {
            case BabbleParser.BindingPatternContext bp -> {
                String name = bp.name.getText();
                BindingId binding =
                        "_".equals(name)
                                ? null
                                : registerBinding(bp, name, BindingId.BindingKind.PATTERN_VAR);
                TypedPattern nested = buildDestructureIfPresent(bp, bp.patternArgs(), binding);
                if (nested != null) {
                    yield nested;
                }
                Type explicitTarget = checker.matchTyper.patternTargetTypes().get(bp);
                Type target = explicitTarget != null ? explicitTarget : declTypeOf(bp);
                yield new TypedPattern.Bind(
                        nextPatternId++,
                        binding,
                        name,
                        target,
                        explicitTarget != null && explicitTarget != Type.ERROR,
                        checker.matchTyper.patternBuiltins().get(bp),
                        Capability.ofType(target),
                        false,
                        null,
                        spanOf(bp),
                        origin(bp));
            }
            case BabbleParser.TypeOrDestructurePatternContext tp -> {
                TypedPattern destruct = buildDestructureIfPresent(tp, tp.patternArgs(), null);
                if (destruct != null) {
                    yield destruct;
                }
                Type target = checker.matchTyper.patternTargetTypes().get(tp);
                yield new TypedPattern.TypeTest(
                        nextPatternId++,
                        target,
                        checker.matchTyper.patternBuiltins().get(tp),
                        Capability.ofType(target),
                        false,
                        null,
                        spanOf(tp),
                        origin(tp));
            }
            case BabbleParser.RelationalPatternContext rp ->
                    new TypedPattern.Relational(
                            nextPatternId++,
                            rp.op.getText(),
                            buildExpr(rp.rhs),
                            null,
                            checker.matchTyper.relationalKinds().get(rp),
                            spanOf(rp),
                            origin(rp));
            case BabbleParser.MembershipPatternContext mp ->
                    new TypedPattern.InCollection(
                            nextPatternId++,
                            buildExpr(mp.container),
                            checker.matchTyper.membershipTargets().get(mp),
                            spanOf(mp),
                            origin(mp));
            case BabbleParser.ValuePatternContext vp -> {
                LoweringMetadata.RangePatternSource rps =
                        checker.matchTyper.rangePatterns().get(vp);
                if (rps != null) {
                    yield new TypedPattern.Range(
                            nextPatternId++,
                            buildExpr(rps.lo()),
                            buildExpr(rps.hi()),
                            rps.step() != null ? buildExpr(rps.step()) : null,
                            rps.inclusive(),
                            rps.elemKind(),
                            rps.stringElement(),
                            spanOf(vp),
                            origin(vp));
                }
                yield new TypedPattern.Value(
                        nextPatternId++,
                        buildExpr(vp.expr),
                        checker.matchTyper.patternConsts().get(vp),
                        spanOf(vp),
                        origin(vp));
            }
            default ->
                    new TypedPattern.Bind(
                            nextPatternId++,
                            null,
                            "_",
                            Type.ANY,
                            false,
                            null,
                            Capability.DEFAULT,
                            false,
                            null,
                            spanOf(ctx),
                            origin(ctx));
        };
    }

    private TypedPattern buildDestructureIfPresent(
            ParserRuleContext owner,
            BabbleParser.PatternArgsContext argsCtx,
            BindingId wholeBinding) {
        if (argsCtx == null) {
            return null;
        }
        String builtin = checker.matchTyper.patternBuiltins().get(owner);
        MatchTyper.RecordDestructureInfo rec = checker.matchTyper.recordDestructures().get(owner);
        if (rec != null) {
            List<BabbleParser.PatternArgContext> argList = argsCtx.patternArg();
            List<TypedPattern.FieldSubPattern> fields = new ArrayList<>(argList.size());
            for (int i = 0; i < argList.size(); i++) {
                String fname = i < rec.fieldNames().size() ? rec.fieldNames().get(i) : "";
                int fidx =
                        rec.babbleMemberIndices() != null && i < rec.babbleMemberIndices().length
                                ? rec.babbleMemberIndices()[i]
                                : i;
                Type ftype = i < rec.fieldTypes().size() ? rec.fieldTypes().get(i) : Type.ANY;
                fields.add(
                        new TypedPattern.FieldSubPattern(
                                fname, fidx, ftype, buildPattern(argList.get(i).pattern())));
            }
            return new TypedPattern.RecordDestructure(
                    nextPatternId++,
                    rec.babbleNode(),
                    rec.isJavaRecord(),
                    rec.javaRecordClass(),
                    rec.javaAccessors(),
                    rec.targetType(),
                    builtin,
                    Capability.ofType(rec.targetType()),
                    false,
                    wholeBinding,
                    fields,
                    spanOf(owner),
                    origin(owner));
        }
        MatchTyper.SequenceDestructureInfo seq =
                checker.matchTyper.sequenceDestructures().get(owner);
        if (seq != null) {
            List<TypedPattern> prefix = new ArrayList<>(argsCtx.patternArg().size());
            for (BabbleParser.PatternArgContext arg : argsCtx.patternArg()) {
                prefix.add(buildPattern(arg.pattern()));
            }
            BindingId restBinding =
                    argsCtx.restPattern() != null && argsCtx.restPattern().name != null
                            ? registerBinding(
                                    argsCtx.restPattern(),
                                    argsCtx.restPattern().name.getText(),
                                    BindingId.BindingKind.PATTERN_VAR)
                            : null;
            return new TypedPattern.SeqDestructure(
                    nextPatternId++,
                    seq.isArray(),
                    seq.arrayClass(),
                    seq.targetType(),
                    builtin,
                    seq.elemType(),
                    Capability.ofType(seq.targetType()),
                    false,
                    wholeBinding,
                    prefix,
                    seq.hasRest(),
                    restBinding,
                    spanOf(owner),
                    origin(owner));
        }
        return null;
    }

    private TypedExpr buildDef(BabbleParser.DefExpressionContext ctx) {
        String name = ctx.name.getText();
        boolean isVar = ScopeAnalysis.isVar(ctx);
        LoweringTargets.DefTarget defTarget = pass.analysis.lowering().defTarget(ctx);
        LoweringTargets.DefKind defKind = defTarget.kind();
        int ownerTid =
                (defKind == LoweringTargets.DefKind.MEMBER
                                        || defKind == LoweringTargets.DefKind.STATIC)
                                && !typeDeclStack.isEmpty()
                        ? typeDeclStack.peek()
                        : -1;
        Type declaredType = declaredAnnotationType(ctx);
        BindingId.BindingKind kind =
                currentCallableId() == 0
                        ? (isVar
                                ? BindingId.BindingKind.GLOBAL_VAR
                                : BindingId.BindingKind.GLOBAL_DEF)
                        : (isVar
                                ? BindingId.BindingKind.LOCAL_VAR
                                : BindingId.BindingKind.LOCAL_DEF);
        BindingId binding = registerBinding(ctx, name, kind);
        TypedExpr init = ctx.value != null ? buildExpr(ctx.value) : null;
        TypedExpr unwrappedInit = unwrapSingleExprBlock(init);
        if (binding != null
                && !checker.isReassigned(ctx)
                && unwrappedInit instanceof TypedExpr.Lambda lam) {
            boundCallableIds.put(binding, lam.callableId());
        }
        return new TypedExpr.LocalDecl(
                nextNodeId++,
                binding,
                name,
                defKind,
                defTarget.index(),
                ownerTid,
                declaredType,
                isVar,
                ctx.EXPORT() != null,
                ctx.PRIVATE() != null,
                init,
                ctx.value != null ? ctx.value.getText() : null,
                typeOf(ctx),
                capOf(ctx),
                spanOf(ctx),
                origin(ctx));
    }

    private static TypedExpr unwrapSingleExprBlock(TypedExpr expr) {
        TypedExpr cur = expr;
        while (cur instanceof TypedExpr.Block b && b.statements().size() == 1) {
            cur = b.statements().get(0);
        }
        return cur;
    }

    private TypedExpr buildAssign(BabbleParser.AssignExpressionContext ctx) {
        String compoundOp = Operators.compound(ctx.op.getText());
        String name = ScopeAnalysis.assignName(ctx);
        BabbleParser.ExpressionContext recvCtx = ScopeAnalysis.assignReceiver(ctx);
        String targetText = SyntaxText.targetText(ctx);
        String valueText = ctx.value.getText();
        TypedExpr rhs = buildExpr(ctx.value);
        TypedExpr.ResolvedOperator resolvedOp = resolveOperatorDispatch(ctx, compoundOp);

        if (recvCtx == null) {
            return new TypedExpr.Assign(
                    nextNodeId++,
                    resolveRefBinding(ctx, name),
                    name,
                    compoundOp,
                    resolvedOp,
                    rhs,
                    targetText,
                    valueText,
                    typeOf(ctx),
                    capOf(ctx),
                    spanOf(ctx),
                    origin(ctx));
        }
        TypedExpr recv = buildExpr(recvCtx);
        LoweringTargets.JavaFieldTarget jft =
                LoweringAnalyzer.fieldReadTarget(recv.type(), name, checker.algebra);
        if (jft != null) {
            return new TypedExpr.JavaFieldWrite(
                    nextNodeId++,
                    recv,
                    jft.field().getDeclaringClass(),
                    name,
                    jft.isStatic(),
                    compoundOp,
                    rhs,
                    targetText,
                    valueText,
                    typeOf(ctx),
                    capOf(ctx),
                    spanOf(ctx),
                    origin(ctx));
        }
        int ownerTid = -1;
        int fieldIdx = -1;
        if (Type.withoutNull(recv.type()) instanceof Type.Instance inst) {
            ownerTid = typeNodeIds.getOrDefault(inst.node(), -1);
            TypeNode.Member m = MemberTypes.findMember(inst.node(), name);
            fieldIdx = m != null ? m.index : -1;
        }
        return new TypedExpr.FieldWrite(
                nextNodeId++,
                recv,
                recvCtx instanceof BabbleParser.ThisExpressionContext,
                ownerTid,
                fieldIdx,
                name,
                compoundOp,
                resolvedOp,
                rhs,
                targetText,
                valueText,
                typeOf(ctx),
                capOf(ctx),
                spanOf(ctx),
                origin(ctx));
    }

    private TypedExpr buildThis(BabbleParser.ThisExpressionContext ctx) {
        BindingId binding =
                resolution != null ? resolveResolutionVar(resolution.variable(ctx), ctx) : null;
        return new TypedExpr.ThisRef(
                nextNodeId++,
                typeDeclStack.isEmpty() ? -1 : typeDeclStack.peek(),
                binding,
                insideFunctionDepth > 0,
                typeOf(ctx),
                capOf(ctx),
                spanOf(ctx),
                origin(ctx));
    }

    private TypedExpr buildSuper(BabbleParser.SuperExpressionContext ctx) {
        Type t = typeOf(ctx);
        LoweringTargets.SuperTargetInfo info = pass.analysis.hierarchy().superTargetInfo(ctx);
        int enclosingTid = -1;
        if (info != null && !info.ownerIsInterface()) {
            for (ParserRuleContext p = ctx.getParent(); p != null; p = p.getParent()) {
                if (p instanceof BabbleParser.ClassExpressionContext
                        || p instanceof BabbleParser.ObjectExpressionContext) {
                    TypeNode node = pass.typeNodes.get(p);
                    if (node != null && node.id.equals(info.ownerTypeId())) {
                        enclosingTid = typeNodeIds.getOrDefault(node, -1);
                        break;
                    }
                }
            }
        }
        return new TypedExpr.SuperRef(
                nextNodeId++,
                t,
                t instanceof Type.Instance inst ? inst.node() : null,
                t instanceof Type.JavaInstance ji ? ji.type() : null,
                enclosingTid,
                info,
                decls.buildTypeRef(pass.analysis.hierarchy().superTarget(ctx), ctx),
                t,
                capOf(ctx),
                spanOf(ctx),
                origin(ctx));
    }

    private TypedExpr buildRecurse(BabbleParser.RecurseContext ctx) {
        return new TypedExpr.RecurseRef(
                nextNodeId++,
                currentCallableId(),
                resolveRefBinding(ctx, "recurse"),
                typeOf(ctx),
                capOf(ctx),
                spanOf(ctx),
                origin(ctx));
    }

    private TypedExpr buildSelector(BabbleParser.SelectorContext ctx) {
        String name = ScopeAnalysis.selectorName(ctx);
        if (ctx.expression() == null) {
            BindingId binding = resolveRefBinding(ctx, name);
            boolean isFrame = binding != null && isFrameBinding(binding);
            return new TypedExpr.VarRef(
                    nextNodeId++,
                    binding,
                    name,
                    classifyVarRef(ctx, name, binding),
                    !isFrame && pass.analysis.isFinalName(ctx, name),
                    !isFrame && pass.analysis.isDefinitelyDefinedFromSessionOrPrelude(ctx, name),
                    !isFrame && pass.analysis.resolvesToFileScope(ctx, name),
                    typeOf(ctx),
                    capOf(ctx),
                    spanOf(ctx),
                    origin(ctx));
        }
        TypedExpr recv = buildExpr(ctx.expression());
        boolean safe = ctx.safe != null;
        String recvText = ctx.expression().getText();
        if (!safe) {
            LoweringTargets.JavaFieldTarget jft =
                    LoweringAnalyzer.fieldReadTarget(recv.type(), name, checker.algebra);
            if (jft != null) {
                return new TypedExpr.JavaFieldRead(
                        nextNodeId++,
                        recv,
                        false,
                        jft.field().getDeclaringClass(),
                        name,
                        jft.isStatic(),
                        recvText,
                        typeOf(ctx),
                        capOf(ctx),
                        spanOf(ctx),
                        origin(ctx));
            }
        }
        TypeNode ownerNode = null;
        int fieldIdx = -1;
        boolean isStatic = false;
        int methodCid = -1;
        boolean isMethod = false;
        Type recvType = TypeAlgebra.unwrapFrozen(Type.withoutNull(recv.type()));
        TypeNode.Member member = null;
        if (recvType instanceof Type.Instance inst) {
            ownerNode = inst.node();
            member = MemberTypes.findMember(ownerNode, name);
        } else if (recvType instanceof Type.ClassValue cv) {
            ownerNode = cv.node();
            isStatic = true;
            member = ownerNode.statics.get(name);
        }
        if (member != null) {
            fieldIdx = member.index;
            isMethod = member.isMethod();
            if (member.function != null) {
                methodCid = callableIds.getOrDefault(member.function, -1);
            }
        }
        boolean isCalleeOfCall =
                ctx.getParent() instanceof BabbleParser.CallContext call
                        && call.expression() == ctx;
        if (isMethod && !isCalleeOfCall) {
            return new TypedExpr.BoundMethod(
                    nextNodeId++,
                    recv,
                    safe,
                    name,
                    ownerNode,
                    methodCid,
                    isStatic,
                    recvText,
                    typeOf(ctx),
                    capOf(ctx),
                    spanOf(ctx),
                    origin(ctx));
        }
        return new TypedExpr.FieldRead(
                nextNodeId++,
                recv,
                safe,
                name,
                ownerNode,
                fieldIdx,
                isStatic,
                pass.analysis.isPublicStaticDefSelect(ctx),
                recvText,
                typeOf(ctx),
                capOf(ctx),
                spanOf(ctx),
                origin(ctx));
    }

    private TypedExpr buildNonNullAssert(BabbleParser.NonNullAssertionContext ctx) {
        return new TypedExpr.NonNullAssert(
                nextNodeId++,
                buildExpr(ctx.expression()),
                pass.analysis.lowering().nonNullAssertionTarget(ctx),
                typeOf(ctx),
                capOf(ctx),
                spanOf(ctx),
                origin(ctx));
    }

    private TypedExpr buildCall(BabbleParser.CallContext ctx) {
        List<TypedExpr.CallArg> args = buildCallArgs(ctx);
        LoweringTargets.ArgumentBinding argBinding = pass.analysis.calls().argumentBinding(ctx);
        String checkedType = results.callChecks.get(ctx);
        Type callType = typeOf(ctx);
        Capability callCap = capOf(ctx);
        String calleeText = ctx.expression().getText();
        int calleeLine = ctx.expression().getStart().getLine();
        String calleeCheckedType = results.callChecks.get(ctx.expression());

        Type calleeType = typeOf(ctx.expression());
        if (ctx.expression() instanceof BabbleParser.SelectorContext sel
                && sel.expression() instanceof BabbleParser.SuperExpressionContext sup) {
            BindingId selBinding =
                    resolution != null && resolution.variable(sel) != null
                            ? resolveResolutionVar(resolution.variable(sel), sel)
                            : null;
            return new TypedExpr.CallSuper(
                    nextNodeId++,
                    (TypedExpr.SuperRef) buildExpr(sup),
                    ScopeAnalysis.selectorName(sel),
                    selBinding,
                    calleeText,
                    calleeType,
                    origin(sel),
                    args,
                    callType,
                    callCap,
                    spanOf(ctx),
                    origin(ctx));
        }

        Method javaMethod = checker.callSolver.resolvedMethod(ctx);
        Constructor<?> javaCtor = checker.callSolver.resolvedConstructor(ctx);
        if (javaMethod != null || javaCtor != null) {
            TypedExpr recv = null;
            boolean hasRecvSel = false;
            boolean safe = false;
            String recvText = null;
            if (javaMethod != null
                    && ctx.expression() instanceof BabbleParser.SelectorContext sel
                    && sel.expression() != null) {
                recv = buildExpr(sel.expression());
                hasRecvSel = true;
                safe = sel.safe != null;
                recvText = sel.expression().getText();
            } else {
                recv = buildExpr(ctx.expression());
                recvText = calleeText;
            }
            TypedExpr.JavaMemberRef ref =
                    javaMethod != null
                            ? new TypedExpr.JavaMemberRef(
                                    javaMethod.getDeclaringClass(),
                                    javaMethod.getName(),
                                    javaMethod,
                                    null,
                                    Modifier.isStatic(javaMethod.getModifiers()))
                            : new TypedExpr.JavaMemberRef(
                                    javaCtor.getDeclaringClass(), "<init>", null, javaCtor, false);
            return new TypedExpr.CallJava(
                    nextNodeId++,
                    recv,
                    hasRecvSel,
                    safe,
                    ref,
                    checker.callSolver.isResolvedVarArgs(ctx),
                    calleeType,
                    origin(ctx.expression()),
                    calleeText,
                    calleeLine,
                    calleeCheckedType,
                    args,
                    checkedType,
                    recvText,
                    callType,
                    callCap,
                    spanOf(ctx),
                    origin(ctx));
        }

        if (calleeType instanceof Type.ArrayOfFactory aof) {
            return new TypedExpr.ArrayNew(
                    nextNodeId++,
                    aof.element(),
                    true,
                    buildExpr(ctx.expression()),
                    calleeType,
                    origin(ctx.expression()),
                    calleeText,
                    pass.analysis.lowering().arrayCreationTarget(ctx),
                    args,
                    callType,
                    callCap,
                    spanOf(ctx),
                    origin(ctx));
        }
        if (calleeType instanceof Type.CoreCollection cc) {
            if ("array".equals(cc.kind())) {
                Type elem = cc.typeArguments().isEmpty() ? Type.ANY : cc.typeArguments().get(0);
                return new TypedExpr.ArrayNew(
                        nextNodeId++,
                        elem,
                        false,
                        buildExpr(ctx.expression()),
                        calleeType,
                        origin(ctx.expression()),
                        calleeText,
                        pass.analysis.lowering().arrayCreationTarget(ctx),
                        args,
                        callType,
                        callCap,
                        spanOf(ctx),
                        origin(ctx));
            }
            BabbleParser.ExpressionContext directCallee =
                    ctx.expression() instanceof BabbleParser.TypeApplyContext ta
                            ? ta.expression()
                            : ctx.expression();
            if (directCallee instanceof BabbleParser.CoreCollectionContext) {
                CoreCollectionSpec spec = CoreCollectionSpec.of(cc.kind());
                if (spec != null) {
                    return new TypedExpr.CollectionNew(
                            nextNodeId++,
                            spec,
                            cc.typeArguments(),
                            calleeText,
                            args,
                            callType,
                            callCap,
                            spanOf(ctx),
                            origin(ctx));
                }
            }
        }
        if (pass.analysis.calls().isDelegatingThisCall(ctx)) {
            int ctorIdx = results.resolvedConstructorIndices.getOrDefault(ctx, 0);
            int ownerTid = typeDeclStack.isEmpty() ? -1 : typeDeclStack.peek();
            return new TypedExpr.CallBabble(
                    nextNodeId++,
                    -1,
                    buildExpr(ctx.expression()),
                    calleeText,
                    false,
                    true,
                    ctorIdx,
                    ownerTid,
                    args,
                    argBinding,
                    List.of(),
                    callType,
                    callCap,
                    spanOf(ctx),
                    origin(ctx));
        }
        if (calleeType instanceof Type.ClassValue cv) {
            int ctorIdx = results.resolvedConstructorIndices.getOrDefault(ctx, 0);
            return new TypedExpr.NewBabble(
                    nextNodeId++,
                    cv.node(),
                    typeNodeIds.getOrDefault(cv.node(), -1),
                    ctorIdx,
                    cv.node().kind == ClassShape.Kind.VALUE_CLASS,
                    buildExpr(ctx.expression()),
                    calleeText,
                    args,
                    argBinding,
                    cv.typeArguments(),
                    callType,
                    callCap,
                    spanOf(ctx),
                    origin(ctx));
        }
        if (ctx.expression() instanceof BabbleParser.SelectorContext sel
                && sel.expression() != null) {
            TypedExpr recv = buildExpr(sel.expression());
            String mName = ScopeAnalysis.selectorName(sel);
            Type recvNonNull = TypeAlgebra.unwrapFrozen(Type.withoutNull(recv.type()));
            TypeNode ownerNode = null;
            TypeNode.Member m = null;
            boolean isStatic = false;
            if (recvNonNull instanceof Type.Instance inst) {
                ownerNode = inst.node();
                m = MemberTypes.findMember(ownerNode, mName);
            } else if (recvNonNull instanceof Type.ClassValue cv) {
                ownerNode = cv.node();
                isStatic = true;
                m = ownerNode.statics.get(mName);
            }
            if (m != null && m.isMethod()) {
                int targetCid = m.function != null ? callableIds.getOrDefault(m.function, -1) : -1;
                return new TypedExpr.CallMethod(
                        nextNodeId++,
                        recv,
                        sel.safe != null,
                        mName,
                        ownerNode,
                        targetCid,
                        isStatic,
                        pass.analysis.isPublicStaticDefSelect(sel),
                        calleeType,
                        origin(sel),
                        calleeText,
                        calleeLine,
                        calleeCheckedType,
                        args,
                        argBinding,
                        List.of(),
                        sel.expression().getText(),
                        callType,
                        callCap,
                        spanOf(ctx),
                        origin(ctx));
            }
        }
        TypedExpr callee = buildExpr(ctx.expression());
        int targetCid = -1;
        if (calleeType instanceof Type.Function fn) {
            BabbleParser.FunctionLiteralContext lit = results.literalOf(fn);
            if (lit != null) {
                targetCid = callableIds.getOrDefault(lit, -1);
            }
        }
        if (targetCid > 0) {
            return new TypedExpr.CallBabble(
                    nextNodeId++,
                    targetCid,
                    callee,
                    calleeText,
                    targetCid == currentCallableId(),
                    false,
                    -1,
                    -1,
                    args,
                    argBinding,
                    List.of(),
                    callType,
                    callCap,
                    spanOf(ctx),
                    origin(ctx));
        }
        return new TypedExpr.InvokeValue(
                nextNodeId++,
                callee,
                calleeText,
                calleeLine,
                calleeCheckedType,
                args,
                argBinding,
                checkedType,
                callType,
                callCap,
                spanOf(ctx),
                origin(ctx));
    }

    private List<TypedExpr.CallArg> buildCallArgs(BabbleParser.CallContext ctx) {
        List<BabbleParser.CallParameterContext> rawArgs = ctx.callParameters().callParameter();
        LoweringTargets.SpreadAdapt[] adapts = checker.callSolver.resolvedSpreadAdapts(ctx);
        List<TypedExpr.CallArg> out = new ArrayList<>(rawArgs.size());
        for (int i = 0; i < rawArgs.size(); i++) {
            BabbleParser.CallParameterContext cp = rawArgs.get(i);
            out.add(
                    new TypedExpr.CallArg(
                            ScopeAnalysis.callParamName(cp),
                            cp.spread != null,
                            buildExpr(cp.expression()),
                            cp.expression().getText(),
                            adapts != null && i < adapts.length ? adapts[i] : null,
                            results.widened.getOrDefault(cp.expression(), 0),
                            results.samTargets.get(cp.expression()),
                            results.callChecks.get(cp.expression()),
                            origin(cp)));
        }
        return out;
    }

    private TypedExpr buildUnary(ParserRuleContext ctx, TypedExpr.UnaryKind kind) {
        if (kind == TypedExpr.UnaryKind.NEGATE) {
            Object folded = resolvedLit(ctx);
            if (folded != null) {
                return literal(ctx, TypedDeclBuilder.literalKindForValue(folded), folded);
            }
            if (ctx instanceof BabbleParser.NegateContext neg
                    && neg.operand instanceof BabbleParser.IntegerContext lit) {
                String negText = "-" + lit.getText();
                Integer parsed = null;
                try {
                    parsed = Integer.parseInt(negText);
                } catch (NumberFormatException ignored) {
                    // Handled by IntParseFallback in HirBuilder.
                }
                return new TypedExpr.Literal(
                        nextNodeId++,
                        TypedExpr.LiteralKind.INT,
                        parsed,
                        negText,
                        typeOf(ctx),
                        capOf(ctx),
                        spanOf(ctx),
                        origin(ctx));
            }
        }
        BabbleParser.ExpressionContext operandCtx =
                ctx instanceof BabbleParser.NegateContext neg
                        ? neg.operand
                        : ((BabbleParser.BooleanNotContext) ctx).expression();
        String opStr = kind == TypedExpr.UnaryKind.NEGATE ? "-" : "not";
        return new TypedExpr.UnaryOp(
                nextNodeId++,
                kind,
                buildExpr(operandCtx),
                resolveOperatorDispatch(ctx, opStr),
                operandCtx.getText(),
                typeOf(ctx),
                capOf(ctx),
                spanOf(ctx),
                origin(ctx));
    }

    private TypedExpr buildBinaryOp(BabbleParser.BinaryOpContext ctx) {
        String op = ctx.op.getText();
        return new TypedExpr.BinaryOp(
                nextNodeId++,
                op,
                buildExpr(ctx.left),
                buildExpr(ctx.right),
                resolveOperatorDispatch(ctx, op),
                ctx.left.getText(),
                ctx.right.getText(),
                typeOf(ctx),
                capOf(ctx),
                spanOf(ctx),
                origin(ctx));
    }

    private TypedExpr buildRangeExpr(BabbleParser.RangeExpressionContext ctx) {
        Type t = typeOf(ctx);
        Type elem = Type.rangeElement(t);
        return new TypedExpr.RangeExpr(
                nextNodeId++,
                buildExpr(ctx.left),
                buildExpr(ctx.right),
                ctx.op.getText().equals("..<"),
                elem != null ? elem : Type.INT,
                t,
                capOf(ctx),
                spanOf(ctx),
                origin(ctx));
    }

    private TypedExpr buildLambdaExpr(BabbleParser.FunctionLiteralContext ctx) {
        int cid = callableIds.computeIfAbsent(ctx, k -> nextCallableId++);
        if (!callablesById.containsKey(cid)) {
            decls.buildFunctionCallable(ctx, -1, null, false);
        }
        return new TypedExpr.Lambda(
                nextNodeId++, cid, typeOf(ctx), capOf(ctx), spanOf(ctx), origin(ctx));
    }

    private TypedExpr buildOverloadLiteral(BabbleParser.OverloadExpressionContext ctx) {
        List<TypedExpr> alts = new ArrayList<>(ctx.expression().size());
        List<Integer> altIds = new ArrayList<>(ctx.expression().size());
        for (BabbleParser.ExpressionContext e : ctx.expression()) {
            TypedExpr alt = buildExpr(e);
            alts.add(alt);
            altIds.add(alt instanceof TypedExpr.Lambda lam ? lam.callableId() : -1);
        }
        return new TypedExpr.OverloadLiteral(
                nextNodeId++, alts, altIds, typeOf(ctx), capOf(ctx), spanOf(ctx), origin(ctx));
    }

    private TypedExpr buildTypeDeclExpr(ParserRuleContext ctx) {
        TypeNode node = pass.typeNodes.get(ctx);
        int tid = node != null ? decls.ensureTypeDeclBuilt(node) : -1;
        return new TypedExpr.TypeDeclExpr(
                nextNodeId++, tid, typeOf(ctx), capOf(ctx), spanOf(ctx), origin(ctx));
    }

    // ---------------------------------------------------------------- bindings & helpers

    BindingId registerBinding(ParserRuleContext declCtx, String name, BindingId.BindingKind kind) {
        if (declCtx == null) {
            return null;
        }
        BindingId existing = declBindings.get(declCtx);
        if (existing != null) {
            return existing;
        }
        Resolution.Variable v = resolution != null ? resolution.variable(declCtx) : null;
        Object key = v != null ? v : declCtx;
        BindingId id = bindingIds.get(key);
        if (id == null) {
            id = new BindingId(nextBindingId++, name, kind);
            bindingIds.put(key, id);
        }
        declBindings.put(declCtx, id);
        if (!bindingInfos.containsKey(id)) {
            Type dt = declTypeOf(declCtx);
            Type declared = declaredAnnotationType(declCtx);
            boolean isExport =
                    declCtx instanceof BabbleParser.DefExpressionContext def
                            && checker.callableTyper.isExported(def);
            boolean isPrivate =
                    (declCtx instanceof BabbleParser.DefExpressionContext def
                                    && def.PRIVATE() != null)
                            || (declCtx instanceof BabbleParser.ClassParamContext cp
                                    && cp.PRIVATE() != null);
            int ownerTid =
                    v != null && v.method() != null ? typeDeclIds.getOrDefault(v.method(), -1) : -1;
            int ownerCid =
                    ownerTid > 0
                            ? 0
                            : (v != null && v.method() != null
                                    ? callableIds.getOrDefault(v.method(), 0)
                                    : currentCallableId());
            bindingInfos.put(
                    id,
                    new BindingInfo(
                            id,
                            dt,
                            declared,
                            Capability.ofType(dt),
                            PrimitiveKind.of(dt),
                            ScopeAnalysis.isVar(declCtx),
                            checker.isReassigned(declCtx),
                            isExport,
                            isPrivate,
                            checker.inFile(declCtx),
                            false,
                            ownerCid,
                            ownerTid,
                            v != null,
                            v != null ? v.kind() : Resolution.Variable.Kind.DEFINITION,
                            v != null && v.isCell(),
                            v != null && v.isCapturedByValue(),
                            v != null && v.isUsed(),
                            spanOf(declCtx),
                            origin(declCtx)));
        }
        return id;
    }

    BindingId resolveRefBinding(ParserRuleContext occurrence, String name) {
        if (resolution != null) {
            Resolution.Variable v = resolution.variable(occurrence);
            if (v != null) {
                return resolveResolutionVar(v, occurrence);
            }
        }
        ScopeNode scope = checker.occurrenceScopeOf(occurrence);
        Object resolved = scope != null ? TypeChecker.resolveName(null, name, scope) : null;
        if (resolved instanceof ParserRuleContext declCtx) {
            return registerBinding(declCtx, name, BindingId.BindingKind.GLOBAL_DEF);
        }
        return null;
    }

    BindingId resolveResolutionVar(Resolution.Variable v, ParserRuleContext occurrence) {
        if (v == null) {
            return null;
        }
        BindingId existing = bindingIds.get(v);
        if (existing != null) {
            return existing;
        }
        if (v.declaration() != null) {
            return registerBinding(
                    v.declaration(),
                    v.name(),
                    v.kind() == Resolution.Variable.Kind.PARAMETER
                            ? BindingId.BindingKind.PARAM
                            : BindingId.BindingKind.LOCAL_DEF);
        }
        BindingId.BindingKind kind =
                v.kind() == Resolution.Variable.Kind.THIS
                        ? BindingId.BindingKind.THIS
                        : v.kind() == Resolution.Variable.Kind.RECURSE
                                ? BindingId.BindingKind.RECURSE
                                : BindingId.BindingKind.LOCAL_DEF;
        BindingId synthetic = new BindingId(nextBindingId++, v.name(), kind);
        bindingIds.put(v, synthetic);
        Type t = typeOf(occurrence);
        int ownerTid = v.method() != null ? typeDeclIds.getOrDefault(v.method(), -1) : -1;
        int ownerCid =
                ownerTid > 0
                        ? 0
                        : (v.method() != null ? callableIds.getOrDefault(v.method(), 0) : 0);
        bindingInfos.put(
                synthetic,
                new BindingInfo(
                        synthetic,
                        t,
                        null,
                        Capability.ofType(t),
                        PrimitiveKind.of(t),
                        false,
                        false,
                        false,
                        false,
                        true,
                        false,
                        ownerCid,
                        ownerTid,
                        true,
                        v.kind(),
                        v.isCell(),
                        v.isCapturedByValue(),
                        v.isUsed(),
                        spanOf(occurrence),
                        null));
        return synthetic;
    }

    boolean isFrameBinding(BindingId id) {
        BindingInfo bi = bindingInfos.get(id);
        return bi != null && bi.isFrameVar();
    }

    private TypedExpr.VarRefKind classifyVarRef(
            BabbleParser.SelectorContext ctx, String name, BindingId binding) {
        if (binding != null) {
            return switch (binding.kind()) {
                case PARAM -> TypedExpr.VarRefKind.PARAM;
                case GLOBAL_DEF, GLOBAL_VAR -> TypedExpr.VarRefKind.GLOBAL;
                default -> TypedExpr.VarRefKind.LOCAL;
            };
        }
        Type t = typeOf(ctx);
        if (t instanceof Type.ClassValue) {
            return TypedExpr.VarRefKind.CLASS_REF;
        }
        if (t instanceof Type.JavaClassValue || t instanceof Type.JavaPackage) {
            return TypedExpr.VarRefKind.JAVA_CLASS;
        }
        ScopeNode scope = checker.occurrenceScopeOf(ctx);
        if (scope != null
                && AxiomData.isBabbleValueAxiom(checker.resolveBabbleAxiomNode(name, scope))) {
            return TypedExpr.VarRefKind.BABBLE_AXIOM;
        }
        return TypedExpr.VarRefKind.IMPLICIT;
    }

    List<BindingId> resolveFrameBindings(ParserRuleContext owner) {
        return resolution == null || owner == null
                ? List.of()
                : mapResolutionVars(resolution.declared(owner));
    }

    List<BindingId> resolveCapturedBindings(ParserRuleContext owner) {
        return resolution == null || owner == null
                ? List.of()
                : mapResolutionVars(resolution.captured(owner));
    }

    private List<BindingId> mapResolutionVars(List<Resolution.Variable> vars) {
        if (vars.isEmpty()) {
            return List.of();
        }
        List<BindingId> out = new ArrayList<>(vars.size());
        for (Resolution.Variable v : vars) {
            BindingId id = bindingIds.get(v);
            if (id == null && v.declaration() != null) {
                id =
                        registerBinding(
                                v.declaration(),
                                v.name(),
                                v.kind() == Resolution.Variable.Kind.PARAMETER
                                        ? BindingId.BindingKind.PARAM
                                        : BindingId.BindingKind.LOCAL_DEF);
            }
            if (id != null) {
                out.add(id);
            }
        }
        return out;
    }

    private TypedExpr.ResolvedOperator resolveOperatorDispatch(ParserRuleContext ctx, String op) {
        if (op == null) {
            return null;
        }
        TypeChecker.ResolvedOverloadCall ov = results.resolvedOverloadCalls.get(ctx);
        if (ov != null) {
            int cid =
                    ov.directTarget() != null
                            ? callableIds.getOrDefault(ov.directTarget(), -1)
                            : -1;
            return new TypedExpr.ResolvedOperator(
                    Operators.method(op), cid, true, ov.altIndex(), null, null);
        }
        Method jm = checker.callSolver.resolvedMethod(ctx);
        if (jm != null) {
            return new TypedExpr.ResolvedOperator(jm.getName(), -1, false, -1, null, jm);
        }
        return null;
    }

    boolean isInterfaceOwner(int typeDeclId) {
        for (Map.Entry<TypeNode, Integer> e : typeNodeIds.entrySet()) {
            if (e.getValue() == typeDeclId) {
                return e.getKey().isInterface();
            }
        }
        return false;
    }

    int currentCallableId() {
        return callableStack.isEmpty() ? 0 : callableStack.peek();
    }

    Type typeOf(ParserRuleContext ctx) {
        if (ctx == null) {
            return Type.ERROR;
        }
        Type t = results.typeOf(ctx);
        return t != null ? t : Type.ERROR;
    }

    Type declaredAnnotationType(ParserRuleContext declCtx) {
        if (declCtx == null) {
            return null;
        }
        if (declCtx instanceof BabbleParser.DefExpressionContext def && def.type() != null) {
            return checker.annotator.annotation(def.type(), checker.scopeOf(def));
        }
        if (ScopeAnalysis.isParamDecl(declCtx)) {
            BabbleParser.TypeContext pt = ScopeAnalysis.paramType(declCtx);
            if (pt != null) {
                return checker.annotator.annotation(pt, checker.scopeOf(declCtx));
            }
        }
        return checker.annotator.declaredType(declCtx);
    }

    Type declTypeOf(ParserRuleContext ctx) {
        if (ctx == null) {
            return Type.ERROR;
        }
        if (ctx instanceof BabbleParser.DefExpressionContext def) {
            Type declared = checker.annotator.declaredType(def);
            if (declared != null) {
                return declared;
            }
            LoweringTargets.DefKind defKind = pass.analysis.lowering().defTarget(def).kind();
            Type inferred =
                    (defKind == LoweringTargets.DefKind.MEMBER
                                    || defKind == LoweringTargets.DefKind.STATIC)
                            ? inferredMembersSnapshot.get(def)
                            : inferredDefsSnapshot.get(def);
            if (inferred != null) {
                return inferred;
            }
        } else if (ScopeAnalysis.isParamDecl(ctx)) {
            if (ScopeAnalysis.isParamRest(ctx)) {
                return results.declarationTypes.get(ctx);
            }
            Type t = results.declarationTypes.get(ctx);
            if (t == null) {
                BabbleParser.TypeContext pt = ScopeAnalysis.paramType(ctx);
                if (pt != null) {
                    t = checker.annotations().get(pt);
                }
            }
            if (t == null) {
                t = inferredParamsSnapshot.get(ctx);
            }
            if (t != null) {
                return t;
            }
        }
        Type t = checker.typeOfDeclaration(ctx);
        return t != null ? t : Type.ERROR;
    }

    Capability capOf(ParserRuleContext ctx) {
        return Capability.ofType(typeOf(ctx));
    }

    private Object resolvedLit(ParserRuleContext ctx) {
        return results.resolvedLiterals.get(ctx);
    }

    private TypedExpr.LiteralKind integerKind(Type t) {
        if (t == Type.BYTE) {
            return TypedExpr.LiteralKind.BYTE;
        }
        if (t == Type.SHORT) {
            return TypedExpr.LiteralKind.SHORT;
        }
        if (t == Type.LONG) {
            return TypedExpr.LiteralKind.LONG;
        }
        return TypedExpr.LiteralKind.INT;
    }

    private TypedExpr literal(ParserRuleContext ctx, TypedExpr.LiteralKind kind, Object value) {
        return new TypedExpr.Literal(
                nextNodeId++,
                kind,
                value,
                ctx != null ? ctx.getText() : null,
                typeOf(ctx),
                capOf(ctx),
                spanOf(ctx),
                origin(ctx));
    }

    private TypedExpr noOp(ParserRuleContext ctx, TypedExpr.NoOpKind kind) {
        return new TypedExpr.NoOp(
                nextNodeId++, kind, -1, Type.NULL, Capability.DEFAULT, spanOf(ctx), origin(ctx));
    }

    private TypedExpr coreRef(ParserRuleContext ctx, TypedExpr.CoreRefKind kind, String name) {
        return new TypedExpr.CoreTypeRef(
                nextNodeId++,
                kind,
                name,
                false,
                false,
                false,
                typeOf(ctx),
                capOf(ctx),
                spanOf(ctx),
                origin(ctx));
    }

    private static TypedExpr.ForProtocol mapForProtocol(TypeChecker.ForIterableInfo info) {
        if (info == null || info.kind() == null) {
            return TypedExpr.ForProtocol.DYNAMIC;
        }
        return switch (info.kind()) {
            case COUNTED_RANGE -> TypedExpr.ForProtocol.RANGE;
            case ARRAY -> TypedExpr.ForProtocol.ARRAY;
            case JAVA_ITERABLE, BABBLE_TO_JAVA_ITERABLE, BABBLE_ITERABLE ->
                    TypedExpr.ForProtocol.ITERABLE;
            case JAVA_ITERATOR, BABBLE_ITERATOR -> TypedExpr.ForProtocol.ITERATOR;
            case DYNAMIC_UNION -> TypedExpr.ForProtocol.DYNAMIC;
        };
    }

    Object origin(ParserRuleContext ctx) {
        return captureAstOrigins ? ctx : null;
    }

    static SourceSpan spanOf(ParserRuleContext ctx) {
        if (ctx == null || ctx.getStart() == null) {
            return SourceSpan.UNKNOWN;
        }
        Token s = ctx.getStart();
        Token e = ctx.getStop() != null ? ctx.getStop() : s;
        return new SourceSpan(
                s.getLine(),
                s.getCharPositionInLine() + 1,
                e.getLine(),
                e.getCharPositionInLine() + 1,
                s.getStartIndex(),
                e.getStopIndex());
    }
}
