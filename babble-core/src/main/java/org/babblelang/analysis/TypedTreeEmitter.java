package org.babblelang.analysis;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.ParseTree;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.ModuleDescriptor;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.BindingInfo;
import org.babblelang.analysis.typed.LoopId;
import org.babblelang.analysis.typed.SourceTokens;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedPattern;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.analysis.typed.TypedTypeDecl;
import org.babblelang.common.SourceSpan;
import org.babblelang.parser.BabbleParser;
import org.babblelang.parser.StringLiterals;
import org.babblelang.runtime.jvm.Operators;

/**
 * Canonical AST-to-{@link TypedProgramTree} emitter invoked directly by {@link TypingPass} ({@code
 * BIP053-I1}).
 */
final class TypedTreeEmitter {

    final BlockScopes pass;
    final TypeChecker checker;
    final TypingPass results;
    final Resolution resolution;
    final boolean captureAstOrigins;
    final TypedDeclEmitter decls;
    final TypedCallAndPatternEmitter callsAndPatterns;
    final TypedBindingEmitter bindings;

    int nextNodeId = 1;
    int nextBindingId = 1;
    int nextCallableId = 1;
    int nextTypeDeclId = 1;
    int nextLoopId = 1;
    int nextPatternId = 1;
    int nextCatchId = 1;

    final Map<ParserRuleContext, Integer> callableIds = new IdentityHashMap<>();
    final Map<ParserRuleContext, Integer> typeDeclIds = new IdentityHashMap<>();
    final Map<TypeDescriptor, Integer> typeNodeIds = new IdentityHashMap<>();
    final Map<Object, BindingId> bindingIds = new IdentityHashMap<>();
    final Map<ParserRuleContext, BindingId> declBindings = new IdentityHashMap<>();
    final Map<BindingId, BindingInfo> bindingInfos = new LinkedHashMap<>();
    final Map<BindingId, Integer> boundCallableIds = new LinkedHashMap<>();
    final Map<ParserRuleContext, TypedExpr> exprByCtx = new IdentityHashMap<>();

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
    final Map<Integer, ModuleDescriptor> staticImportedModules = new java.util.HashMap<>();
    final Map<Integer, LoweringTargets.JavaFieldTarget> exprJavaFieldTargets =
            new java.util.HashMap<>();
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
    SourceTokens sourceTokens = SourceTokens.EMPTY;

    private TypedTreeEmitter(BlockScopes pass, TypeChecker checker, boolean captureAstOrigins) {
        this.pass = pass;
        this.checker = checker;
        this.results = checker.walk;
        this.resolution = pass.analysis.resolution();
        this.captureAstOrigins = captureAstOrigins;
        this.inferredDefsSnapshot = checker.slots.inferredSnapshot(SlotInference.DEFS);
        this.inferredMembersSnapshot = checker.slots.inferredSnapshot(SlotInference.MEMBERS);
        this.inferredParamsSnapshot = checker.slots.inferredSnapshot(SlotInference.PARAMS);
        this.decls = new TypedDeclEmitter(this);
        this.callsAndPatterns = new TypedCallAndPatternEmitter(this);
        this.bindings = new TypedBindingEmitter(this);
    }

    static TypedProgramTree emit(
            BlockScopes pass,
            TypeChecker checker,
            BabbleParser.FileContext file,
            boolean captureAstOrigins) {
        return new TypedTreeEmitter(pass, checker, captureAstOrigins).run(file);
    }

    private TypedProgramTree run(BabbleParser.FileContext file) {
        sourceTokens = sourceTokensOf(file);
        for (TypeNode node : pass.types) {
            int tid = nextTypeDeclId++;
            typeNodeIds.put(node.descriptor, tid);
            if (node.ctx != null) {
                typeDeclIds.put(node.ctx, tid);
            }
            for (TypeNode.Constructor ctor : node.constructors) {
                ParserRuleContext key = ctor.isPrimary ? node.ctx : ctor.initBlock;
                if (key != null && !callableIds.containsKey(key)) {
                    callableIds.put(key, nextCallableId++);
                }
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

        Map<BindingId, org.babblelang.analysis.model.TensorShape.DimRoot> bindingDimRoots =
                new java.util.HashMap<>();
        for (Map.Entry<ParserRuleContext, Type.SymbolId> e :
                checker.pathDims.declSymbols().entrySet()) {
            BindingId bid = declBindings.get(e.getKey());
            if (bid != null) {
                bindingDimRoots.put(
                        bid,
                        new org.babblelang.analysis.model.TensorShape.DimRoot.Local(
                                e.getValue(), bid.name()));
            }
        }

        org.babblelang.analysis.typed.TypedTypingFacts typingFacts =
                new org.babblelang.analysis.typed.TypedTypingFacts(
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
                        staticImportedModules,
                        exprJavaFieldTargets,
                        exprByNodeId,
                        checker.pathDims.activePathConstraints(),
                        bindingDimRoots);
        int fileStartLine = file.getStart() != null ? file.getStart().getLine() : 1;
        AnalysisSession session = pass.analysis.session();
        ModuleInterface selfMi = pass.analysis.moduleInterface();
        List<ModuleDescriptor> importedDescs =
                pass.analysis.importedModules().stream()
                        .map(m -> m != null ? m.descriptor() : null)
                        .toList();
        TypedProgramTree tree =
                new TypedProgramTree(
                        fileStartLine,
                        sourceTokens,
                        selfMi != null ? selfMi.descriptor() : null,
                        importedDescs,
                        session != null ? session::typeHierarchy : null,
                        builtTypes,
                        builtCallables,
                        topLevelStmts,
                        bindings.resolveFrameBindings(file),
                        Arrays.asList(pass.analysis.declared(file)),
                        pass.analysis.declaredFinals(file),
                        List.of(pass.analysis.exports()),
                        bindingInfos,
                        boundCallableIds,
                        typingFacts);
        tree.lowering().setWasmImports(pass.analysis.lowering().wasmImports());
        if (session != null && session.laterInputsFollow()) {
            tree.markSessionInput();
        }
        if (session != null && !session.declarationCapabilities.isEmpty()) {
            Map<BindingId, org.babblelang.analysis.model.Capability> sessionCaps =
                    new java.util.HashMap<>();
            for (Map.Entry<ParserRuleContext, BindingId> e : declBindings.entrySet()) {
                BindingInfo info = bindingInfos.get(e.getValue());
                if (info != null && !info.inFile()) {
                    org.babblelang.analysis.model.Capability cap =
                            session.declarationCapabilities.get(e.getKey());
                    if (cap != null) {
                        sessionCaps.put(e.getValue(), cap);
                    }
                }
            }
            if (!sessionCaps.isEmpty()) {
                tree.setSessionBindingCapabilities(sessionCaps);
            }
        }
        LoweringMetadata astLowering = pass.analysis.lowering();
        for (Map.Entry<ParserRuleContext, TypedExpr> e : exprByCtx.entrySet()) {
            if (astLowering.isLogicRightNarrowed(e.getKey())) {
                TypedExpr ex = e.getValue();
                int nid = ex instanceof TypedExpr.Widen w ? w.expr().nodeId() : ex.nodeId();
                tree.lowering().markLogicRightNarrowed(nid);
            }
        }
        for (Map.Entry<ParserRuleContext, org.babblelang.analysis.model.TensorCallPlan> e :
                results.tensorPlans.entrySet()) {
            astLowering.setTensorPlan(e.getKey(), e.getValue());
            TypedExpr ex = exprByCtx.get(e.getKey());
            if (ex != null) {
                int nid = ex instanceof TypedExpr.Widen w ? w.expr().nodeId() : ex.nodeId();
                tree.lowering().setTensorPlan(nid, e.getValue());
            }
        }
        for (ParserRuleContext listFnCtx : results.listInitFnCalls) {
            astLowering.markListInitFn(listFnCtx);
        }
        results.typedTree = tree;
        results.callableIds = callableIds;
        results.declBindings = declBindings;
        return tree;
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

    TypedExpr buildExpr(ParserRuleContext rawCtx) {
        if (rawCtx == null) {
            return new TypedExpr.Literal(
                    nextNodeId++,
                    TypedExpr.LiteralKind.NULL,
                    null,
                    null,
                    Type.NULL,
                    SourceSpan.UNKNOWN,
                    null);
        }
        TypedExpr cached = exprByCtx.get(rawCtx);
        if (cached != null) {
            return cached;
        }
        ParserRuleContext ctx = ScopeAnalysis.unwrap(rawCtx);
        if (ctx != rawCtx) {
            cached = exprByCtx.get(ctx);
            if (cached != null) {
                recordExprFacts(rawCtx, cached);
                exprByCtx.put(rawCtx, cached);
                return cached;
            }
        }
        TypedExpr built = dispatchExpr(ctx);
        TypedExpr factTarget = built instanceof TypedExpr.Widen w ? w.expr() : built;
        recordExprFacts(ctx, factTarget);
        if (ctx != rawCtx) {
            recordExprFacts(rawCtx, factTarget);
        }
        boolean selfHandledWiden =
                ctx instanceof BabbleParser.ForExpressionContext
                        || ctx instanceof BabbleParser.DefExpressionContext
                        || (ctx instanceof BabbleParser.AssignExpressionContext ac
                                && Operators.compound(ac.op.getText()) == null);
        if (!selfHandledWiden) {
            ParserRuleContext widenOrigin = ctx;
            Integer rank = results.widened.get(ctx);
            if ((rank == null || rank <= 0) && ctx != rawCtx) {
                rank = results.widened.get(rawCtx);
                widenOrigin = rawCtx;
            }
            if (rank != null && rank > 0) {
                if (!(built instanceof TypedExpr.Widen existing
                        && existing.targetRank() == rank
                        && Objects.equals(existing.astOrigin(), origin(widenOrigin)))) {
                    built = maybeWrapWiden(built, rank, widenOrigin);
                }
            }
        }
        exprByCtx.put(ctx, built);
        if (ctx != rawCtx) {
            exprByCtx.put(rawCtx, built);
        }
        return built;
    }

    TypedExpr maybeWrapWiden(TypedExpr inner, int rank, ParserRuleContext originCtx) {
        if (inner == null || rank <= 0) {
            return inner;
        }
        Type widenedType = wideningRankToType(rank);
        if (widenedType == null) {
            return inner;
        }
        TypedExpr wrapped =
                new TypedExpr.Widen(
                        nextNodeId++, inner, rank, widenedType, inner.span(), origin(originCtx));
        exprByNodeId.put(wrapped.nodeId(), wrapped);
        return wrapped;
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
            ModuleInterface importedMod = pass.modules.get(call);
            if (importedMod != null) {
                moduleImportNodeIds.add(nid);
                staticImportedModules.put(nid, importedMod.descriptor());
            }
            if (pass.analysis.isNonCyclicStaticImport(call)) {
                nonCyclicStaticImportNodeIds.add(nid);
            }
        } else if (ctx instanceof BabbleParser.SelectorContext sel && sel.nonOrExpr() != null) {
            Type recvType = typeOf(sel.nonOrExpr());
            LoweringTargets.JavaFieldTarget jft =
                    LoweringAnalyzer.fieldReadTarget(
                            recvType, ScopeAnalysis.selectorName(sel), checker.algebra);
            if (jft != null) {
                exprJavaFieldTargets.put(nid, jft);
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

    private TypedExpr dispatchExpr(ParserRuleContext ctx) {
        return switch (ctx) {
            case BabbleParser.IfExpressionContext c -> buildIf(c.ifExpr(), c);
            case BabbleParser.MatchExpressionContext c -> buildMatch(c);
            case BabbleParser.DefExpressionContext c -> buildDef(c);
            case BabbleParser.DefDestructureExpressionContext c ->
                    DefDestructureTyper.emitDefDestructure(this, c);
            case BabbleParser.InitExpressionContext c ->
                    new TypedExpr.NoOp(
                            nextNodeId++,
                            TypedExpr.NoOpKind.AXIOM,
                            initBlockCallableIds.getOrDefault(c, -1),
                            Type.NULL,
                            span(c),
                            origin(c));
            case BabbleParser.TypeAliasExpressionContext c ->
                    noOp(c, TypedExpr.NoOpKind.TYPE_ALIAS);
            case BabbleParser.AxiomExpressionContext c -> noOp(c, TypedExpr.NoOpKind.AXIOM);
            case BabbleParser.WhileExpressionContext c -> buildWhile(c);
            case BabbleParser.ForExpressionContext c -> buildFor(c);
            case BabbleParser.TryExpressionContext c -> buildTry(c);
            case BabbleParser.ParallelExpressionContext c -> buildParallel(c);
            case BabbleParser.ClassExpressionContext c -> buildTypeDeclExpr(c);
            case BabbleParser.InterfaceExpressionContext c -> buildTypeDeclExpr(c);
            case BabbleParser.EnumExpressionContext c -> buildTypeDeclExpr(c);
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
                            buildExpr(c.nonOrExpr()),
                            List.of(),
                            results.overloadSelections.get(c),
                            typeOf(c),
                            span(c),
                            origin(c));
            case BabbleParser.CallContext c -> callsAndPatterns.buildCall(c);
            case BabbleParser.BlockExpressionContext c -> buildBlock(c.block(), c);
            case BabbleParser.NegateContext c -> buildUnary(c, TypedExpr.UnaryKind.NEGATE);
            case BabbleParser.BitNotContext c -> buildUnary(c, TypedExpr.UnaryKind.BIT_NOT);
            case BabbleParser.BooleanNotContext c -> buildUnary(c, TypedExpr.UnaryKind.NOT);
            case BabbleParser.BinaryOpContext c -> buildBinaryOp(c);
            case BabbleParser.BooleanAndOpContext c ->
                    new TypedExpr.BooleanOp(
                            nextNodeId++,
                            true,
                            buildExpr(c.left),
                            buildExpr(c.right),
                            typeOf(c),
                            span(c),
                            origin(c));
            case BabbleParser.BooleanOrOpContext c ->
                    new TypedExpr.BooleanOp(
                            nextNodeId++,
                            false,
                            buildExpr(c.left),
                            buildExpr(c.right),
                            typeOf(c),
                            span(c),
                            origin(c));
            case BabbleParser.NullCoalesceContext c -> buildNullCoalesce(c);
            case BabbleParser.RangeExpressionContext c -> buildRangeExpr(c);
            case BabbleParser.IsExpressionContext c ->
                    new TypedExpr.TypeTest(
                            nextNodeId++,
                            buildExpr(c.left),
                            results.isTargetTypes.get(c),
                            pass.analysis.lowering().isBuiltin(c),
                            Type.BOOL,
                            span(c),
                            origin(c));
            case BabbleParser.InExpressionContext c ->
                    new TypedExpr.In(
                            nextNodeId++,
                            buildExpr(c.left),
                            buildExpr(c.right),
                            c.negated != null,
                            checker.matchTyper.membershipTargets().get(c),
                            Type.BOOL,
                            span(c),
                            origin(c));
            case BabbleParser.AsExpressionContext c ->
                    new TypedExpr.TypeCast(
                            nextNodeId++,
                            buildExpr(c.left),
                            typeOf(c),
                            results.declaredCapabilities.get(c),
                            results.asSamTargets.get(c),
                            typeOf(c),
                            span(c),
                            origin(c));
            case BabbleParser.AssignExpressionContext c -> buildAssign(c);
            case BabbleParser.NullContext c -> literal(c, TypedExpr.LiteralKind.NULL, null);
            case BabbleParser.BooleanContext c ->
                    literal(c, TypedExpr.LiteralKind.BOOL, Boolean.parseBoolean(c.getText()));
            case BabbleParser.RecurseContext c -> buildRecurse(c);
            case BabbleParser.LongLiteralContext c ->
                    literal(c, TypedExpr.LiteralKind.LONG, decls.parseLongLit(c));
            case BabbleParser.IntegerContext c -> {
                Object val = decls.parseIntLit(c);
                yield new TypedExpr.Literal(
                        nextNodeId++,
                        literalKindForNumber(val, typeOf(c)),
                        val,
                        c.getText(),
                        typeOf(c),
                        span(c),
                        origin(c));
            }
            case BabbleParser.Float16LiteralContext c ->
                    literal(c, TypedExpr.LiteralKind.FLOAT16, decls.parseFloat16Lit(c));
            case BabbleParser.Bfloat16LiteralContext c ->
                    literal(c, TypedExpr.LiteralKind.BFLOAT16, decls.parseBFloat16Lit(c));
            case BabbleParser.FloatLiteralContext c ->
                    literal(c, TypedExpr.LiteralKind.FLOAT, decls.parseFloatLit(c));
            case BabbleParser.DoubleContext c -> {
                Object val = decls.parseDoubleLit(c);
                yield literal(c, literalKindForNumber(val, typeOf(c)), val);
            }
            case BabbleParser.CharLiteralContext c ->
                    literal(c, TypedExpr.LiteralKind.CHAR, decls.parseCharLit(c));
            case BabbleParser.StringContext c ->
                    literal(c, TypedExpr.LiteralKind.STRING, StringLiterals.decode(c));
            case BabbleParser.ReturnExpressionContext c ->
                    new TypedExpr.Return(
                            nextNodeId++,
                            currentCallableId(),
                            c.expression() != null
                                    ? buildExpr(c.expression())
                                    : literal(c, TypedExpr.LiteralKind.NULL, null),
                            Type.NOTHING,
                            span(c),
                            origin(c));
            case BabbleParser.ForeverExpressionContext c ->
                    new TypedExpr.Forever(
                            nextNodeId++,
                            buildBlock(c.block(), null),
                            typeOf(c),
                            span(c),
                            origin(c));
            case BabbleParser.LiterallyExpressionContext c ->
                    new TypedExpr.Literally(
                            nextNodeId++,
                            buildBlock(c.block(), null),
                            typeOf(c),
                            span(c),
                            origin(c));
            case BabbleParser.BreakExpressionContext c ->
                    new TypedExpr.Break(
                            nextNodeId++,
                            loopStack.peek(),
                            c.expression() != null ? buildExpr(c.expression()) : null,
                            Type.NOTHING,
                            span(c),
                            origin(c));
            case BabbleParser.ContinueExpressionContext c ->
                    new TypedExpr.Continue(
                            nextNodeId++, loopStack.peek(), Type.NOTHING, span(c), origin(c));
            case BabbleParser.ThrowExpressionContext c ->
                    new TypedExpr.Throw(
                            nextNodeId++,
                            buildExpr(c.expression()),
                            Type.NOTHING,
                            span(c),
                            origin(c));
            default -> literal(ctx, TypedExpr.LiteralKind.NULL, null);
        };
    }

    private TypedExpr buildCoreScalarRef(BabbleParser.CoreScalarRefContext ctx) {
        String name = ctx.coreScalarKeyword().getText();
        if (resolution != null) {
            Resolution.Variable v = resolution.variable(ctx);
            if (v != null) {
                BindingId binding = bindings.resolveResolutionVar(v, ctx);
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
                        span(ctx),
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
                span(ctx),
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
        List<BindingId> frameBindings = bindings.resolveFrameBindings(block);
        boolean opensScope = pass.analysis.opensScope(block);
        int innerWiden = results.widened.getOrDefault(block, 0);
        if (wrapperCtx != null
                && stmts.size() == 1
                && !opensScope
                && frameBindings.isEmpty()
                && !results.widened.containsKey(wrapperCtx)
                && !results.samTargets.containsKey(wrapperCtx)
                && !results.overloadSelections.containsKey(wrapperCtx)
                && !results.callChecks.containsKey(wrapperCtx)
                && !results.samTargets.containsKey(block)
                && !results.overloadSelections.containsKey(block)
                && !results.callChecks.containsKey(block)) {
            TypedExpr inner = stmts.get(0);
            if (!(inner instanceof TypedExpr.LocalDecl
                    || inner instanceof TypedExpr.Assign
                    || inner instanceof TypedExpr.FieldWrite
                    || inner instanceof TypedExpr.IndexWrite
                    || inner instanceof TypedExpr.JavaFieldWrite
                    || inner instanceof TypedExpr.For
                    || inner instanceof TypedExpr.Return)) {
                TypedExpr factTarget = inner instanceof TypedExpr.Widen w ? w.expr() : inner;
                recordExprFacts(block, factTarget);
                return maybeWrapWiden(inner, innerWiden, block);
            }
        }
        TypedExpr.Block blk =
                new TypedExpr.Block(
                        nextNodeId++,
                        stmts,
                        wrapperCtx != null,
                        opensScope,
                        frameBindings,
                        Arrays.asList(pass.analysis.declared(block)),
                        pass.analysis.declaredFinals(block),
                        resolution != null && resolution.isNamespaceScope(block),
                        t,
                        span(originCtx),
                        origin(originCtx));
        if (wrapperCtx == null) {
            recordExprFacts(block, blk);
        }
        return maybeWrapWiden(blk, innerWiden, block);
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
                        nextNodeId++, cond, thenB, elseB, t, span(originCtx), origin(originCtx));
        if (outer == null) {
            recordExprFacts(ctx, node);
        }
        int innerWiden = results.widened.getOrDefault(ctx, 0);
        return maybeWrapWiden(node, innerWiden, ctx);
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
                span(ctx),
                origin(ctx));
    }

    private static boolean isAcknowledgedByForever(ParserRuleContext loop) {
        ParserRuleContext node = loop;
        while (true) {
            ParserRuleContext parent = ScopeAnalysis.parent(node);
            if (parent instanceof BabbleParser.BlockContext b && b.expression().size() == 1) {
                if (b.getParent() instanceof BabbleParser.ForeverExpressionContext) {
                    return true;
                }
                if (b.getParent() instanceof BabbleParser.BlockExpressionContext be) {
                    node = be;
                    continue;
                }
            }
            return false;
        }
    }

    private TypedExpr buildFor(BabbleParser.ForExpressionContext ctx) {
        LoopId lid = new LoopId(nextLoopId++);
        TypedExpr iterable = buildExpr(ctx.iterable);
        BindingId binding =
                bindings.registerBinding(ctx, ctx.name.getText(), BindingId.BindingKind.FOR_VAR);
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
                span(ctx),
                origin(ctx));
    }

    private TypedExpr buildTry(BabbleParser.TryExpressionContext ctx) {
        TypedExpr tryBody = buildBlock(ctx.tryBlock, null);
        List<TypedExpr.TypedCatch> catches = new ArrayList<>(ctx.catchClause().size());
        for (BabbleParser.CatchClauseContext cc : ctx.catchClause()) {
            BindingId b =
                    cc.name != null
                            ? bindings.registerBinding(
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
                            span(cc),
                            origin(cc)));
        }
        TypedExpr fin = ctx.finallyBlock != null ? buildBlock(ctx.finallyBlock, null) : null;
        return new TypedExpr.Try(
                nextNodeId++, tryBody, catches, fin, typeOf(ctx), span(ctx), origin(ctx));
    }

    private TypedExpr buildParallel(BabbleParser.ParallelExpressionContext ctx) {
        List<BabbleParser.ExpressionContext> stmts = ctx.parallelBlock.expression();
        List<TypedExpr.ParallelBranch> branches = new ArrayList<>(stmts.size());
        for (BabbleParser.ExpressionContext stmt : stmts) {
            if (stmt instanceof BabbleParser.DefExpressionContext def) {
                BindingId target =
                        bindings.registerBinding(
                                def, def.name.getText(), BindingId.BindingKind.LOCAL_DEF);
                Type declType = def.type() != null ? typeOf(def) : null;
                org.babblelang.analysis.model.Capability declCap =
                        results.declaredCapabilities.get(def);
                TypedExpr val = buildExpr(def.value);
                branches.add(
                        new TypedExpr.ParallelBranch(
                                target,
                                def.name.getText(),
                                declType,
                                declCap,
                                val,
                                spanOf(def),
                                origin(def)));
            } else {
                TypedExpr val = buildExpr(stmt);
                branches.add(
                        new TypedExpr.ParallelBranch(
                                null, null, null, null, val, spanOf(stmt), origin(stmt)));
            }
        }
        TypedExpr join = ctx.joinBlock != null ? buildBlock(ctx.joinBlock, null) : null;
        return new TypedExpr.Parallel(
                nextNodeId++, branches, join, typeOf(ctx), spanOf(ctx), origin(ctx));
    }

    private TypedExpr buildMatch(BabbleParser.MatchExpressionContext ctx) {
        TypedExpr scrutinee = buildExpr(ctx.scrutinee);
        List<TypedExpr.TypedMatchArm> arms = new ArrayList<>(ctx.caseClause().size());
        for (BabbleParser.CaseClauseContext cc : ctx.caseClause()) {
            arms.add(
                    new TypedExpr.TypedMatchArm(
                            buildPattern(cc.pattern()),
                            bindings.resolveFrameBindings(cc),
                            cc.guard != null ? buildExpr(cc.guard) : null,
                            buildBlock(cc.armBlock, null),
                            span(cc),
                            origin(cc)));
        }
        TypedExpr.TypedMatchElse elseArm = null;
        if (ctx.elseClause() != null) {
            BabbleParser.ElseClauseContext ec = ctx.elseClause();
            BindingId eb =
                    ec.name != null
                            ? bindings.registerBinding(
                                    ec, ec.name.getText(), BindingId.BindingKind.PATTERN_VAR)
                            : null;
            elseArm =
                    new TypedExpr.TypedMatchElse(
                            eb, buildBlock(ec.elseBlock, null), span(ec), origin(ec));
        }
        boolean exhaustive = Boolean.TRUE.equals(checker.matchTyper.matchExhaustive().get(ctx));
        return new TypedExpr.Match(
                nextNodeId++,
                scrutinee,
                arms,
                elseArm,
                exhaustive,
                typeOf(ctx),
                span(ctx),
                origin(ctx));
    }

    private TypedPattern buildPattern(BabbleParser.PatternContext ctx) {
        return callsAndPatterns.buildPattern(ctx);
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
        BindingId binding = bindings.registerBinding(ctx, name, kind);
        TypedExpr init = ctx.value != null ? buildExpr(ctx.value) : null;
        TypedExpr unwrappedInit = unwrapSingleExprBlock(init);
        if (binding != null
                && !checker.isReassigned(ctx)
                && unwrappedInit instanceof TypedExpr.Lambda lam) {
            boundCallableIds.put(binding, lam.callableId());
        }
        int defWiden = results.widened.getOrDefault(ctx, 0);
        if (defWiden > 0 && init != null) {
            init = maybeWrapWiden(init, defWiden, ctx);
        }
        return new TypedExpr.LocalDecl(
                nextNodeId++,
                binding,
                name,
                defKind,
                defTarget.index(),
                ownerTid,
                declaredType,
                results.declaredCapabilities.get(ctx),
                isVar,
                ctx.EXPORT() != null,
                ctx.PRIVATE() != null,
                init,
                ctx.value != null ? span(ctx.value) : null,
                typeOf(ctx),
                span(ctx),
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
        ScopeAnalysis.IndexedAssignTarget idxTarget = ScopeAnalysis.assignIndexTarget(ctx);
        if (idxTarget != null) {
            TypedExpr recv = buildExpr(idxTarget.receiver());
            TypedExpr idx = buildExpr(idxTarget.index());
            TypedExpr rhs = buildExpr(ctx.value);
            if (compoundOp == null) {
                int assignWiden = results.widened.getOrDefault(ctx, 0);
                if (assignWiden > 0) {
                    rhs = maybeWrapWiden(rhs, assignWiden, ctx);
                }
            }
            Type elemType =
                    recv.type() instanceof Type.Array arr
                            ? arr.element()
                            : (recv.type() instanceof Type.Slice sl
                                    ? sl.element()
                                    : (recv.type() instanceof Type.JavaInstance ji
                                                    && !ji.typeArguments().isEmpty()
                                            ? ji.typeArguments().get(0)
                                            : typeOf(ctx)));
            String compoundMethodName = compoundOp != null ? Operators.method(compoundOp) : null;
            TypedExpr.ResolvedOperator resolvedOp =
                    bindings.resolveOperatorDispatch(
                            ctx, compoundMethodName, elemType, typeOf(ctx));
            return new TypedExpr.IndexWrite(
                    nextNodeId++,
                    recv,
                    idx,
                    elemType,
                    compoundOp,
                    resolvedOp,
                    rhs,
                    span(idxTarget.receiver()),
                    span(idxTarget.index()),
                    span(ctx.value),
                    typeOf(ctx),
                    span(ctx),
                    origin(ctx));
        }
        String name = ScopeAnalysis.assignName(ctx);
        ParserRuleContext recvCtx = ScopeAnalysis.assignReceiver(ctx);
        SourceSpan valueSpan = span(ctx.value);
        SourceSpan recvSpan = recvCtx != null ? span(recvCtx) : null;
        TypedExpr rhs = buildExpr(ctx.value);
        if (compoundOp == null) {
            int assignWiden = results.widened.getOrDefault(ctx, 0);
            if (assignWiden > 0) {
                rhs = maybeWrapWiden(rhs, assignWiden, ctx);
            }
        }
        String compoundMethodName = compoundOp != null ? Operators.method(compoundOp) : null;
        if (recvCtx == null) {
            BindingId assignBinding = bindings.resolveRefBinding(ctx, name);
            BindingInfo bi = assignBinding != null ? bindingInfos.get(assignBinding) : null;
            Type lhsType = bi != null && bi.type() != null ? bi.type() : typeOf(ctx);
            TypedExpr.ResolvedOperator resolvedOp =
                    bindings.resolveOperatorDispatch(ctx, compoundMethodName, lhsType, typeOf(ctx));
            return new TypedExpr.Assign(
                    nextNodeId++,
                    assignBinding,
                    name,
                    compoundOp,
                    resolvedOp,
                    rhs,
                    valueSpan,
                    typeOf(ctx),
                    span(ctx),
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
                    recvSpan,
                    valueSpan,
                    typeOf(ctx),
                    span(ctx),
                    origin(ctx));
        }
        int ownerTid = -1;
        int fieldIdx = -1;
        List<Type> fieldLhsTypes = new ArrayList<>();
        if (Type.withoutNull(recv.type()) instanceof Type.Instance inst) {
            ownerTid = typeNodeIds.getOrDefault(inst.descriptor(), -1);
            TypeDescriptor.Member m = MemberTypes.findMember(inst.descriptor(), name);
            fieldIdx = m != null ? m.index : -1;
        }
        if (compoundMethodName != null) {
            for (Type m : Type.membersOf(recv.type())) {
                if (m instanceof Type.Instance inst) {
                    TypeDescriptor.Member mem = MemberTypes.findMember(inst.descriptor(), name);
                    if (mem != null) {
                        fieldLhsTypes.add(checker.memberType(inst.descriptor(), mem));
                    }
                }
            }
            fieldLhsTypes.add(typeOf(ctx));
        }
        TypedExpr.ResolvedOperator resolvedOp =
                bindings.resolveOperatorDispatch(
                        ctx, compoundMethodName, fieldLhsTypes.toArray(new Type[0]));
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
                recvSpan,
                valueSpan,
                typeOf(ctx),
                span(ctx),
                origin(ctx));
    }

    private TypedExpr buildThis(BabbleParser.ThisExpressionContext ctx) {
        BindingId binding =
                resolution != null
                        ? bindings.resolveResolutionVar(resolution.variable(ctx), ctx)
                        : null;
        return new TypedExpr.ThisRef(
                nextNodeId++,
                typeDeclStack.isEmpty() ? -1 : typeDeclStack.peek(),
                binding,
                insideFunctionDepth > 0,
                typeOf(ctx),
                span(ctx),
                origin(ctx));
    }

    private TypedExpr buildSuper(BabbleParser.SuperExpressionContext ctx) {
        Type t = typeOf(ctx);
        LoweringTargets.SuperTargetInfo info = pass.analysis.hierarchy().superTargetInfo(ctx);
        int enclosingTid = -1;
        if (info != null && !info.ownerIsInterface()) {
            for (ParserRuleContext p = ctx.getParent(); p != null; p = p.getParent()) {
                if (p instanceof BabbleParser.ClassExpressionContext) {
                    TypeNode node = pass.typeNodes.get(p);
                    if (node != null && node.id.equals(info.ownerTypeId())) {
                        enclosingTid = typeNodeIds.getOrDefault(node.descriptor, -1);
                        break;
                    }
                }
            }
        }
        return new TypedExpr.SuperRef(
                nextNodeId++,
                t,
                t instanceof Type.Instance inst ? inst.descriptor() : null,
                t instanceof Type.JavaInstance ji ? ji.type() : null,
                enclosingTid,
                info,
                decls.buildTypeRef(pass.analysis.hierarchy().superTarget(ctx), ctx),
                t,
                span(ctx),
                origin(ctx));
    }

    private TypedExpr buildRecurse(BabbleParser.RecurseContext ctx) {
        return new TypedExpr.RecurseRef(
                nextNodeId++,
                currentCallableId(),
                bindings.resolveRefBinding(ctx, "recurse"),
                typeOf(ctx),
                span(ctx),
                origin(ctx));
    }

    private TypedExpr buildSelector(BabbleParser.SelectorContext ctx) {
        String name = ScopeAnalysis.selectorName(ctx);
        if (ctx.nonOrExpr() == null) {
            ScopeNode occScope = checker.occurrenceScopeOf(ctx);
            if (occScope != null
                    && TypeChecker.resolveName(ctx, name, occScope)
                            instanceof BabbleParser.DefExpressionContext def) {
                EnumScopes.EnumConstBinding ecb = pass.enumConstantDefs.get(def);
                if (ecb != null) {
                    return new TypedExpr.BabbleEnumConstRef(
                            nextNodeId++,
                            null,
                            ecb.owner().descriptor,
                            ecb.canonicalName(),
                            ecb.ordinal(),
                            typeOf(ctx),
                            span(ctx),
                            origin(ctx));
                }
            }
            if (typeOf(ctx) instanceof Type.CoreFlagSet) {
                return coreRef(ctx, TypedExpr.CoreRefKind.FLAGSET, "flagset");
            }
            BindingId binding = bindings.resolveRefBinding(ctx, name);
            boolean isFrame = binding != null && bindings.isFrameBinding(binding);
            TypedExpr.VarRefKind refKind = bindings.classifyVarRef(ctx, name, binding);
            org.babblelang.analysis.model.Capability axiomCap = null;
            if (refKind == TypedExpr.VarRefKind.BABBLE_AXIOM) {
                ScopeNode scope = checker.occurrenceScopeOf(ctx);
                BabbleParser.AxiomExpressionContext axNode =
                        scope != null ? checker.resolveBabbleAxiomNode(name, scope) : null;
                if (axNode != null) {
                    axiomCap = results.declaredCapabilities.get(axNode);
                }
            }
            return new TypedExpr.VarRef(
                    nextNodeId++,
                    binding,
                    name,
                    refKind,
                    !isFrame && pass.analysis.isFinalName(ctx, name),
                    !isFrame && pass.analysis.isDefinitelyDefinedFromSessionOrPrelude(ctx, name),
                    !isFrame && pass.analysis.resolvesToFileScope(ctx, name),
                    axiomCap,
                    typeOf(ctx),
                    span(ctx),
                    origin(ctx));
        }
        TypedExpr recv = buildExpr(ctx.nonOrExpr());
        if (recv.type() instanceof Type.CoreFlagSet cf && cf.enumType() != null) {
            if ("empty".equals(name) || "all".equals(name)) {
                return new TypedExpr.FlagSetOp(
                        nextNodeId++,
                        "empty".equals(name)
                                ? LoweringTargets.FlagSetOpKind.EMPTY
                                : LoweringTargets.FlagSetOpKind.ALL,
                        new Type.FlagSet(cf.enumType()),
                        null,
                        List.of(),
                        false,
                        typeOf(ctx),
                        span(ctx),
                        origin(ctx));
            }
        }
        if (Type.withoutNull(recv.type()) instanceof Type.FlagSet fs && "bits".equals(name)) {
            return new TypedExpr.FlagSetOp(
                    nextNodeId++,
                    LoweringTargets.FlagSetOpKind.BITS,
                    fs,
                    recv,
                    List.of(),
                    ctx.safe != null,
                    typeOf(ctx),
                    span(ctx),
                    origin(ctx));
        }
        boolean safe = ctx.safe != null;
        SourceSpan recvSpan = span(ctx.nonOrExpr());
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
                        recvSpan,
                        typeOf(ctx),
                        span(ctx),
                        origin(ctx));
            }
        }
        TypeDescriptor ownerNode = null;
        int fieldIdx = -1;
        boolean isStatic = false;
        int methodCid = -1;
        boolean isMethod = false;
        Type recvType = Type.withoutNull(recv.type());
        TypeDescriptor.Member member = null;
        if (recvType instanceof Type.Instance inst) {
            ownerNode = inst.descriptor();
            member = MemberTypes.findMember(ownerNode, name);
        } else if (recvType instanceof Type.ClassValue cv) {
            ownerNode = cv.descriptor();
            isStatic = true;
            if (!safe && ownerNode.isEnum()) {
                TypeDescriptor.EnumConstant ec = ownerNode.enumConstantByName(name);
                if (ec != null) {
                    return new TypedExpr.BabbleEnumConstRef(
                            nextNodeId++,
                            recv,
                            ownerNode,
                            ec.name(),
                            ec.ordinal(),
                            typeOf(ctx),
                            span(ctx),
                            origin(ctx));
                }
            }
            member = ownerNode.statics.get(name);
        }
        if (member != null) {
            fieldIdx = member.index;
            isMethod = member.isMethod();
            TypeNode.Member astMem = pass.memberNode(member);
            if (astMem != null && astMem.function != null) {
                methodCid = callableIds.getOrDefault(astMem.function, -1);
            }
        }
        boolean isCalleeOfCall =
                ctx.getParent() instanceof BabbleParser.CallContext call && call.nonOrExpr() == ctx;
        if (isMethod && !isCalleeOfCall) {
            return new TypedExpr.BoundMethod(
                    nextNodeId++,
                    recv,
                    safe,
                    name,
                    ownerNode,
                    methodCid,
                    isStatic,
                    recvSpan,
                    typeOf(ctx),
                    span(ctx),
                    origin(ctx));
        }
        int ownerTid = ownerNode != null ? typeNodeIds.getOrDefault(ownerNode, -1) : -1;
        boolean isRecordField =
                !isStatic
                        && ownerNode != null
                        && ownerNode.isRecord()
                        && member != null
                        && !member.isMethod()
                        && !member.hasFunction;
        boolean isMutable = member != null && member.isMutable();
        boolean isPrivate = member != null && member.isPrivate();
        return new TypedExpr.FieldRead(
                nextNodeId++,
                recv,
                safe,
                name,
                ownerNode,
                ownerTid,
                fieldIdx,
                isStatic,
                false,
                isRecordField,
                isMutable,
                isPrivate,
                recvSpan,
                typeOf(ctx),
                span(ctx),
                origin(ctx));
    }

    private TypedExpr buildNonNullAssert(BabbleParser.NonNullAssertionContext ctx) {
        return new TypedExpr.NonNullAssert(
                nextNodeId++,
                buildExpr(ctx.nonOrExpr()),
                pass.analysis.lowering().nonNullAssertionTarget(ctx),
                typeOf(ctx),
                span(ctx),
                origin(ctx));
    }

    private TypedExpr buildUnary(ParserRuleContext ctx, TypedExpr.UnaryKind kind) {
        if (kind == TypedExpr.UnaryKind.NEGATE) {
            Object folded = resolvedLit(ctx);
            if (folded != null) {
                return literal(ctx, TypedDeclEmitter.literalKindForValue(folded), folded);
            }
            if (ctx instanceof BabbleParser.NegateContext neg
                    && neg.operand instanceof BabbleParser.IntegerContext lit) {
                String negText = "-" + lit.getText();
                Integer parsed = null;
                try {
                    parsed = org.babblelang.parser.NumericLiterals.parseInt(lit.getText(), true);
                } catch (NumberFormatException ignored) {
                    // Handled by IntParseFallback in HirBuilder.
                }
                return new TypedExpr.Literal(
                        nextNodeId++,
                        TypedExpr.LiteralKind.INT,
                        parsed,
                        negText,
                        typeOf(ctx),
                        span(ctx),
                        origin(ctx));
            }
        }
        ParserRuleContext operandCtx =
                ctx instanceof BabbleParser.NegateContext neg
                        ? neg.operand
                        : (ctx instanceof BabbleParser.BitNotContext bitNot
                                ? bitNot.operand
                                : ((BabbleParser.BooleanNotContext) ctx).nonOrExpr());
        String opMethod =
                switch (kind) {
                    case NEGATE -> Operators.NEGATE;
                    case BIT_NOT -> Operators.BIT_NOT;
                    case NOT -> null;
                };
        TypedExpr operand = buildExpr(operandCtx);
        return new TypedExpr.UnaryOp(
                nextNodeId++,
                kind,
                operand,
                bindings.resolveOperatorDispatch(ctx, opMethod, operand.type()),
                span(operandCtx),
                typeOf(ctx),
                span(ctx),
                origin(ctx));
    }

    private TypedExpr buildBinaryOp(BabbleParser.BinaryOpContext ctx) {
        String op = ctx.op.getText();
        TypedExpr left = buildExpr(ctx.left);
        TypedExpr right = buildExpr(ctx.right);
        return new TypedExpr.BinaryOp(
                nextNodeId++,
                op,
                left,
                right,
                bindings.resolveOperatorDispatch(ctx, Operators.method(op), left.type()),
                span(ctx.left),
                span(ctx.right),
                typeOf(ctx),
                span(ctx),
                origin(ctx));
    }

    private TypedExpr buildNullCoalesce(BabbleParser.NullCoalesceContext ctx) {
        TypedExpr rawLeft = buildExpr(ctx.left);
        TypedExpr left = rawLeft;
        int leftWidenRank = 0;
        if (rawLeft instanceof TypedExpr.Widen w) {
            left = w.expr();
            leftWidenRank = w.targetRank();
        }
        TypedExpr right = buildExpr(ctx.right);
        return new TypedExpr.NullCoalesce(
                nextNodeId++, left, right, leftWidenRank, typeOf(ctx), span(ctx), origin(ctx));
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
                span(ctx),
                origin(ctx));
    }

    private TypedExpr buildLambdaExpr(BabbleParser.FunctionLiteralContext ctx) {
        int cid = callableIds.computeIfAbsent(ctx, k -> nextCallableId++);
        if (!callablesById.containsKey(cid)) {
            decls.buildFunctionCallable(ctx, -1, null, false);
        }
        return new TypedExpr.Lambda(nextNodeId++, cid, typeOf(ctx), span(ctx), origin(ctx));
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
                nextNodeId++, alts, altIds, typeOf(ctx), span(ctx), origin(ctx));
    }

    private TypedExpr buildTypeDeclExpr(ParserRuleContext ctx) {
        TypeNode node = pass.typeNodes.get(ctx);
        int tid = node != null ? decls.ensureTypeDeclBuilt(node) : -1;
        return new TypedExpr.TypeDeclExpr(nextNodeId++, tid, typeOf(ctx), span(ctx), origin(ctx));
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
        Type declared = checker.annotator.declaredType(declCtx);
        if (declared != null) {
            return declared;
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
        return null;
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

    private Object resolvedLit(ParserRuleContext ctx) {
        return results.resolvedLiterals.get(ctx);
    }

    private static TypedExpr.LiteralKind literalKindForNumber(Object val, Type t) {
        if (val instanceof Byte) {
            return TypedExpr.LiteralKind.BYTE;
        }
        if (val instanceof Short) {
            return TypedExpr.LiteralKind.SHORT;
        }
        if (val instanceof Long) {
            return TypedExpr.LiteralKind.LONG;
        }
        if (val instanceof Float) {
            return TypedExpr.LiteralKind.FLOAT;
        }
        if (val instanceof Double) {
            return TypedExpr.LiteralKind.DOUBLE;
        }
        Type tu = Type.unrefined(t);
        if (tu == Type.BYTE) {
            return TypedExpr.LiteralKind.BYTE;
        }
        if (tu == Type.SHORT) {
            return TypedExpr.LiteralKind.SHORT;
        }
        if (tu == Type.LONG) {
            return TypedExpr.LiteralKind.LONG;
        }
        if (tu == Type.FLOAT16) {
            return TypedExpr.LiteralKind.FLOAT16;
        }
        if (tu == Type.BFLOAT16) {
            return TypedExpr.LiteralKind.BFLOAT16;
        }
        if (tu == Type.FLOAT) {
            return TypedExpr.LiteralKind.FLOAT;
        }
        if (tu == Type.DOUBLE) {
            return TypedExpr.LiteralKind.DOUBLE;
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
                span(ctx),
                origin(ctx));
    }

    private TypedExpr noOp(ParserRuleContext ctx, TypedExpr.NoOpKind kind) {
        return new TypedExpr.NoOp(nextNodeId++, kind, -1, Type.NULL, span(ctx), origin(ctx));
    }

    private TypedExpr coreRef(ParserRuleContext ctx, TypedExpr.CoreRefKind kind, String name) {
        return new TypedExpr.CoreTypeRef(
                nextNodeId++, kind, name, false, false, false, typeOf(ctx), span(ctx), origin(ctx));
    }

    private static TypedExpr.ForProtocol mapForProtocol(TypeChecker.ForIterableInfo info) {
        if (info == null || info.kind() == null) {
            return TypedExpr.ForProtocol.DYNAMIC;
        }
        return switch (info.kind()) {
            case COUNTED_RANGE -> TypedExpr.ForProtocol.RANGE;
            case ARRAY, SLICE -> TypedExpr.ForProtocol.ARRAY;
            case JAVA_ITERABLE, BABBLE_TO_JAVA_ITERABLE, BABBLE_ITERABLE, FLAGSET ->
                    TypedExpr.ForProtocol.ITERABLE;
            case JAVA_ITERATOR, BABBLE_ITERATOR -> TypedExpr.ForProtocol.ITERATOR;
            case DYNAMIC_UNION -> TypedExpr.ForProtocol.DYNAMIC;
        };
    }

    Object origin(ParserRuleContext ctx) {
        return captureAstOrigins ? ctx : null;
    }

    /** The source of {@code file} with the offsets of the tokens its parse tree kept. */
    static SourceTokens sourceTokensOf(BabbleParser.FileContext file) {
        Token first = file.getStart();
        if (first == null || first.getInputStream() == null || first.getInputStream().size() == 0) {
            return SourceTokens.EMPTY;
        }
        org.antlr.v4.runtime.CharStream cs = first.getInputStream();
        String source = cs.getText(org.antlr.v4.runtime.misc.Interval.of(0, cs.size() - 1));
        List<Token> tokens = new ArrayList<>();
        Deque<org.antlr.v4.runtime.tree.ParseTree> stack = new ArrayDeque<>();
        stack.push(file);
        while (!stack.isEmpty()) {
            org.antlr.v4.runtime.tree.ParseTree t = stack.pop();
            if (t instanceof org.antlr.v4.runtime.tree.TerminalNode terminal) {
                Token tok = terminal.getSymbol();
                if (tok.getType() != Token.EOF && tok.getStartIndex() >= 0) {
                    tokens.add(tok);
                }
            } else {
                for (int i = t.getChildCount() - 1; i >= 0; i--) {
                    stack.push(t.getChild(i));
                }
            }
        }
        int[] starts = new int[tokens.size()];
        int[] stops = new int[tokens.size()];
        for (int i = 0; i < starts.length; i++) {
            starts[i] = tokens.get(i).getStartIndex();
            stops[i] = tokens.get(i).getStopIndex();
        }
        return new SourceTokens(source, starts, stops);
    }

    SourceSpan span(ParserRuleContext ctx) {
        return AstSpans.of(pass.analysis.sourceName(), ctx);
    }

    static SourceSpan spanOf(ParserRuleContext ctx) {
        return AstSpans.of(ctx);
    }
}
