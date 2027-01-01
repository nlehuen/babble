package org.babblelang.analysis;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.ForIterableInfo;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.ModuleDescriptor;
import org.babblelang.analysis.model.SymbolId;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.BindingInfo;
import org.babblelang.analysis.typed.LoopId;
import org.babblelang.analysis.typed.ResolvedTarget;
import org.babblelang.analysis.typed.SourceTokens;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedPattern;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.analysis.typed.TypedTypeDecl;
import org.babblelang.analysis.typed.TypedTypingFacts;
import org.babblelang.analysis.types.JavaCallTargetResolver;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstFile;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstPattern;
import org.babblelang.ast.AstText;
import org.babblelang.ast.AstType;
import org.babblelang.ast.AstWalk;
import org.babblelang.common.ClassShape;
import org.babblelang.common.SourceSpan;
import org.babblelang.parser.AstLexer;
import org.babblelang.parser.LexToken;
import org.babblelang.parser.NumericLiterals;
import org.babblelang.parser.TokenKind;
import org.babblelang.runtime.jvm.Operators;

/**
 * Canonical AST-to-{@link TypedProgramTree} emitter invoked directly by {@link TypeChecker} ({@code
 * BIP053-I1}, {@code BIP015-I4}).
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

    final Map<AstNode, Integer> callableIds = new IdentityHashMap<>();
    final Map<AstNode, Integer> typeDeclIds = new IdentityHashMap<>();
    final Map<TypeDescriptor, Integer> typeNodeIds = new IdentityHashMap<>();
    final Map<Integer, TypeDescriptor> typeDescById = new HashMap<>();
    final Map<Object, BindingId> bindingIds = new IdentityHashMap<>();
    final Map<AstNode, BindingId> declBindings = new IdentityHashMap<>();
    final Map<BindingId, BindingInfo> bindingInfos = new LinkedHashMap<>();
    final Map<BindingId, Integer> boundCallableIds = new LinkedHashMap<>();
    final Map<AstNode, TypedExpr> exprByCtx = new IdentityHashMap<>();
    private final Map<AstExpr.For, TypedExpr.For> forLoops = new IdentityHashMap<>();

    final Map<Integer, LoweringTargets.JavaSamTarget> exprSamTargets = new HashMap<>();
    final Map<Integer, LoweringTargets.OverloadSelection> exprOverloadSelections = new HashMap<>();
    final Map<FunctionType, Integer> functionLiteralIds = new IdentityHashMap<>();
    final Map<AstExpr.Init, Integer> initBlockCallableIds = new IdentityHashMap<>();

    final Map<AstNode, Type> inferredDefsSnapshot;
    final Map<AstNode, Type> inferredMembersSnapshot;
    final Map<AstNode, Type> inferredParamsSnapshot;

    final List<TypedTypeDecl> builtTypes = new ArrayList<>();
    final List<TypedCallable> builtCallables = new ArrayList<>();
    final Map<Integer, TypedCallable> callablesById = new LinkedHashMap<>();

    final Deque<LoopId> loopStack = new ArrayDeque<>();
    final Deque<Integer> callableStack = new ArrayDeque<>();
    final Deque<Integer> typeDeclStack = new ArrayDeque<>();
    int insideFunctionDepth = 0;
    SourceTokens sourceTokens;

    private TypedTreeEmitter(
            BlockScopes pass,
            TypeChecker checker,
            SourceTokens sourceTokens,
            boolean captureAstOrigins) {
        this.pass = pass;
        this.checker = checker;
        this.results = checker.walk;
        this.resolution = pass.analysis.resolution();
        this.sourceTokens = sourceTokens != null ? sourceTokens : SourceTokens.EMPTY;
        this.captureAstOrigins = captureAstOrigins;
        this.inferredDefsSnapshot = checker.slots.inferredSnapshot(SlotInference.DEFS);
        this.inferredMembersSnapshot = checker.slots.inferredSnapshot(SlotInference.MEMBERS);
        this.inferredParamsSnapshot = checker.slots.inferredSnapshot(SlotInference.PARAMS);
        this.decls = new TypedDeclEmitter(this);
        this.callsAndPatterns = new TypedCallAndPatternEmitter(this);
        this.bindings = new TypedBindingEmitter(this);
    }

    static TypedProgramTree emit(
            BlockScopes pass, TypeChecker checker, AstFile file, boolean captureAstOrigins) {
        return emit(pass, checker, file, sourceTokensOf(file.source()), captureAstOrigins);
    }

    static TypedProgramTree emit(
            BlockScopes pass,
            TypeChecker checker,
            AstFile file,
            SourceTokens sourceTokens,
            boolean captureAstOrigins) {
        return new TypedTreeEmitter(pass, checker, sourceTokens, captureAstOrigins).run(file);
    }

    private TypedProgramTree run(AstFile file) {
        for (TypeNode node : pass.types) {
            int tid = nextTypeDeclId++;
            typeNodeIds.put(node.descriptor, tid);
            typeDescById.put(tid, node.descriptor);
            if (node.ctx != null) {
                typeDeclIds.put(node.ctx, tid);
            }
            for (TypeNode.Constructor ctor : node.constructors) {
                AstNode key = ctor.isPrimary ? node.ctx : ctor.initBlock;
                if (key != null && !callableIds.containsKey(key)) {
                    callableIds.put(key, nextCallableId++);
                }
            }
        }
        discoverFunctions(file);

        callableStack.push(0);
        List<TypedExpr> topLevelStmts = new ArrayList<>(file.expressions().size());
        for (AstExpr expr : file.expressions()) {
            topLevelStmts.add(buildExpr(expr));
        }
        callableStack.pop();

        for (TypeNode node : pass.types) {
            decls.ensureTypeDeclBuilt(node);
        }
        for (Map.Entry<AstNode, Integer> entry : callableIds.entrySet()) {
            if (!callablesById.containsKey(entry.getValue())
                    && entry.getKey() instanceof AstExpr.Fn fn) {
                decls.buildFunctionCallable(fn, -1, null, false);
            }
        }
        for (Map.Entry<FunctionType, AstExpr.Fn> entry : results.functionLiterals.entrySet()) {
            AstExpr.Fn lit = entry.getValue();
            if (lit != null && checker.inFile(lit)) {
                int cid = callableIds.getOrDefault(lit, -1);
                if (cid > 0) {
                    functionLiteralIds.put(entry.getKey(), cid);
                }
            }
        }

        Map<BindingId, TensorShape.DimRoot> bindingDimRoots = new HashMap<>();
        for (Map.Entry<AstNode, SymbolId> e : checker.pathDims.declSymbols().entrySet()) {
            BindingId bid = declBindings.get(e.getKey());
            if (bid != null) {
                bindingDimRoots.put(bid, new TensorShape.DimRoot.Local(e.getValue(), bid.name()));
            }
        }

        TypedTypingFacts typingFacts =
                new TypedTypingFacts(
                        functionLiteralIds,
                        checker.pathDims.activePathConstraints(),
                        bindingDimRoots);
        int fileStartLine = file.line() > 0 ? file.line() : 1;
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
        exprSamTargets.forEach(tree.lowering()::setSamTarget);
        exprOverloadSelections.forEach(tree.lowering()::setOverloadSelection);
        if (session != null && session.laterInputsFollow()) {
            tree.markSessionInput();
        }
        if (session != null && !session.declarationCapabilities.isEmpty()) {
            Map<BindingId, Capability> sessionCaps = new HashMap<>();
            for (Map.Entry<AstNode, BindingId> e : declBindings.entrySet()) {
                BindingInfo info = bindingInfos.get(e.getValue());
                if (info != null && !info.inFile()) {
                    Capability cap = session.declarationCapabilities.get(e.getKey());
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
        for (Map.Entry<AstNode, TypedExpr> e : exprByCtx.entrySet()) {
            if (astLowering.isLogicRightNarrowed(e.getKey())) {
                TypedExpr ex = e.getValue();
                int nid = ex instanceof TypedExpr.Widen w ? w.expr().nodeId() : ex.nodeId();
                tree.lowering().markLogicRightNarrowed(nid);
            }
        }
        for (Map.Entry<AstNode, TensorCallPlan> e : results.tensorPlans.entrySet()) {
            astLowering.setTensorPlan(e.getKey(), e.getValue());
            TypedExpr ex = exprByCtx.get(e.getKey());
            if (ex != null) {
                int nid = ex instanceof TypedExpr.Widen w ? w.expr().nodeId() : ex.nodeId();
                tree.lowering().setTensorPlan(nid, e.getValue());
            }
        }
        for (Map.Entry<AstNode, org.babblelang.analysis.model.SeqCallPlan> e :
                results.seqPlans.entrySet()) {
            astLowering.setSeqPlan(e.getKey(), e.getValue());
            TypedExpr ex = exprByCtx.get(e.getKey());
            if (ex != null) {
                int nid = ex instanceof TypedExpr.Widen w ? w.expr().nodeId() : ex.nodeId();
                tree.lowering().setSeqPlan(nid, e.getValue());
            }
        }
        for (Map.Entry<AstNode, Type.Tensor> e : results.tensorCoercions.entrySet()) {
            astLowering.setTensorCoercion(e.getKey(), e.getValue());
        }
        for (Map.Entry<AstExpr.For, Type.Tensor> e : results.forElemTensorCoercions.entrySet()) {
            astLowering.setForElemTensorCoercion(e.getKey(), e.getValue());
            TypedExpr.For loop = forLoops.get(e.getKey());
            if (loop != null) {
                tree.lowering().setForElemTensorCoerce(loop.nodeId(), e.getValue());
            }
        }
        for (Map.Entry<AstNode, org.babblelang.analysis.model.AutogradPlan> e :
                results.autogradPlans.entrySet()) {
            astLowering.setAutogradPlan(e.getKey(), e.getValue());
            TypedExpr ex = exprByCtx.get(e.getKey());
            if (ex != null) {
                int nid = ex instanceof TypedExpr.Widen w ? w.expr().nodeId() : ex.nodeId();
                tree.lowering().setAutogradPlan(nid, e.getValue());
            }
        }
        for (AstNode listFnCtx : results.listInitFnCalls) {
            astLowering.markListInitFnCall(listFnCtx);
        }
        results.typedTree = tree;
        results.callableIds = callableIds;
        results.declBindings = declBindings;
        return tree;
    }

    private void discoverFunctions(AstNode node) {
        if (node instanceof AstExpr.Fn fn) {
            callableIds.computeIfAbsent(fn, k -> nextCallableId++);
        }
        AstWalk.forEachChild(node, this::discoverFunctions);
    }

    // ---------------------------------------------------------------- expressions

    TypedExpr buildExpr(AstExpr ctx) {
        if (ctx == null) {
            return new TypedExpr.Literal(
                    nextNodeId++,
                    TypedExpr.LiteralKind.NULL,
                    null,
                    null,
                    Type.NULL,
                    SourceSpan.UNKNOWN,
                    null);
        }
        TypedExpr cached = exprByCtx.get(ctx);
        if (cached != null) {
            return cached;
        }
        TypedExpr built = dispatchExpr(ctx);
        TypedExpr factTarget = built instanceof TypedExpr.Widen w ? w.expr() : built;
        recordExprFacts(ctx, factTarget);
        boolean convertsOwnValue =
                ctx instanceof AstExpr.Def
                        || (ctx instanceof AstExpr.Assign ac && !ac.op().isCompound());
        // The widening rank of a loop is that of its variable.
        if (!convertsOwnValue && !(ctx instanceof AstExpr.For)) {
            Integer rank = results.widened.get(ctx);
            if (rank != null && rank > 0) {
                if (!(built instanceof TypedExpr.Widen existing
                        && existing.targetRank() == rank
                        && Objects.equals(existing.astOrigin(), origin(ctx)))) {
                    built = maybeWrapWiden(built, rank, ctx);
                }
            }
        }
        if (!convertsOwnValue) {
            Type.Tensor coercedTensor = results.tensorCoercions.get(ctx);
            if (coercedTensor != null) {
                built = maybeWrapTensorCoerce(built, coercedTensor, ctx);
            }
        }
        exprByCtx.put(ctx, built);
        return built;
    }

    TypedExpr maybeWrapTensorCoerce(TypedExpr inner, Type.Tensor targetTensor, AstNode originCtx) {
        if (inner == null || targetTensor == null) {
            return inner;
        }
        Type innerNonNull = Type.withoutNull(inner.type());
        if (innerNonNull instanceof Type.Tensor) {
            return inner;
        }
        Type outType = Type.containsNull(inner.type()) ? Type.nullable(targetTensor) : targetTensor;
        return new TypedExpr.SeqOp(
                nextNodeId++,
                inner,
                org.babblelang.analysis.model.SeqCallPlan.coerceToTensor(
                        targetTensor.element(), targetTensor.shape()),
                List.of(),
                outType,
                inner.span(),
                origin(originCtx));
    }

    TypedExpr maybeWrapWiden(TypedExpr inner, int rank, AstNode originCtx) {
        if (inner == null || rank <= 0) {
            return inner;
        }
        Type widenedType = wideningRankToType(rank);
        if (widenedType == null) {
            return inner;
        }
        return new TypedExpr.Widen(
                nextNodeId++, inner, rank, widenedType, inner.span(), origin(originCtx));
    }

    private void recordExprFacts(AstNode ctx, TypedExpr node) {
        if (ctx == null || node == null || !checker.inFile(ctx)) {
            return;
        }
        int nid = node.nodeId();
        LoweringTargets.JavaSamTarget sam = results.samTargets.get(ctx);
        if (sam != null) {
            exprSamTargets.put(nid, sam);
        }
        LoweringTargets.OverloadSelection ovSel = results.overloadSelections.get(ctx);
        if (ovSel != null) {
            exprOverloadSelections.put(nid, ovSel);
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

    private TypedExpr dispatchExpr(AstExpr ctx) {
        return switch (ctx) {
            case AstExpr.If c -> buildIf(c);
            case AstExpr.Match c -> buildMatch(c);
            case AstExpr.Def c -> buildDef(c);
            case AstExpr.DefDestructure c -> DefDestructureTyper.emitDefDestructure(this, c);
            case AstExpr.Init c ->
                    new TypedExpr.NoOp(
                            nextNodeId++,
                            TypedExpr.NoOpKind.AXIOM,
                            initBlockCallableIds.getOrDefault(c, -1),
                            Type.NULL,
                            span(c),
                            origin(c));
            case AstExpr.TypeAlias c -> noOp(c, TypedExpr.NoOpKind.TYPE_ALIAS);
            case AstExpr.Axiom c -> noOp(c, TypedExpr.NoOpKind.AXIOM);
            case AstExpr.While c -> buildWhile(c);
            case AstExpr.For c -> buildFor(c);
            case AstExpr.Try c -> buildTry(c);
            case AstExpr.Parallel c -> buildParallel(c);
            case AstExpr.ClassDef c -> buildTypeDeclExpr(c);
            case AstExpr.InterfaceDef c -> buildTypeDeclExpr(c);
            case AstExpr.EnumDef c -> buildTypeDeclExpr(c);
            case AstExpr.Fn c -> buildLambdaExpr(c);
            case AstExpr.Overload c -> buildOverloadLiteral(c);
            case AstExpr.This c -> buildThis(c);
            case AstExpr.Super c -> buildSuper(c);
            case AstExpr.Ident c -> buildIdent(c);
            case AstExpr.Select c -> buildSelect(c);
            case AstExpr.NonNull c -> buildNonNullAssert(c);
            case AstExpr.CoreScalar c -> buildCoreScalarRef(c);
            case AstExpr.TypeApply c ->
                    new TypedExpr.TypeApplyExpr(
                            nextNodeId++,
                            buildExpr(c.target()),
                            List.of(),
                            results.overloadSelections.get(c),
                            typeOf(c),
                            span(c),
                            origin(c));
            case AstExpr.Call c -> callsAndPatterns.buildCall(c);
            case AstExpr.Block c -> buildBlock(c, true);
            case AstExpr.Negate c -> buildUnary(c, TypedExpr.UnaryKind.NEGATE, c.operand());
            case AstExpr.BitNot c -> buildUnary(c, TypedExpr.UnaryKind.BIT_NOT, c.operand());
            case AstExpr.Not c -> buildUnary(c, TypedExpr.UnaryKind.NOT, c.operand());
            case AstExpr.Binary c -> buildBinaryOp(c);
            case AstExpr.BoolOpExpr c ->
                    new TypedExpr.BooleanOp(
                            nextNodeId++,
                            c.op() == AstExpr.BoolOp.AND,
                            buildExpr(c.left()),
                            buildExpr(c.right()),
                            typeOf(c),
                            span(c),
                            origin(c));
            case AstExpr.NullCoalesce c -> buildNullCoalesce(c);
            case AstExpr.Range c -> buildRangeExpr(c);
            case AstExpr.Is c ->
                    new TypedExpr.TypeTest(
                            nextNodeId++,
                            buildExpr(c.expr()),
                            results.isTargetTypes.get(c),
                            pass.analysis.lowering().isBuiltin(c),
                            Type.BOOL,
                            span(c),
                            origin(c));
            case AstExpr.In c ->
                    new TypedExpr.In(
                            nextNodeId++,
                            buildExpr(c.left()),
                            buildExpr(c.right()),
                            c.negated(),
                            checker.matchTyper.membershipTargets().get(c),
                            Type.BOOL,
                            span(c),
                            origin(c));
            case AstExpr.As c ->
                    new TypedExpr.TypeCast(
                            nextNodeId++,
                            buildExpr(c.expr()),
                            typeOf(c),
                            results.declaredCapabilities.get(c),
                            results.asSamTargets.get(c),
                            typeOf(c),
                            span(c),
                            origin(c));
            case AstExpr.Assign c -> buildAssign(c);
            case AstExpr.NullLit c -> literal(c, TypedExpr.LiteralKind.NULL, null, "null");
            case AstExpr.BoolLit c ->
                    literal(c, TypedExpr.LiteralKind.BOOL, c.value(), c.value() ? "true" : "false");
            case AstExpr.Recurse c -> buildRecurse(c);
            case AstExpr.LongLit c ->
                    literal(c, TypedExpr.LiteralKind.LONG, decls.parseLongLit(c), c.rawText());
            case AstExpr.IntLit c -> {
                Object val = decls.parseIntLit(c);
                yield literal(c, literalKindForNumber(val, typeOf(c)), val, c.rawText());
            }
            case AstExpr.Float16Lit c ->
                    literal(
                            c,
                            TypedExpr.LiteralKind.FLOAT16,
                            decls.parseFloat16Lit(c),
                            c.rawText());
            case AstExpr.BFloat16Lit c ->
                    literal(
                            c,
                            TypedExpr.LiteralKind.BFLOAT16,
                            decls.parseBFloat16Lit(c),
                            c.rawText());
            case AstExpr.FloatLit c ->
                    literal(c, TypedExpr.LiteralKind.FLOAT, decls.parseFloatLit(c), c.rawText());
            case AstExpr.DoubleLit c -> {
                Object val = decls.parseDoubleLit(c);
                yield literal(c, literalKindForNumber(val, typeOf(c)), val, c.rawText());
            }
            case AstExpr.CharLit c ->
                    literal(c, TypedExpr.LiteralKind.CHAR, decls.parseCharLit(c), c.rawText());
            case AstExpr.StringLit c ->
                    literal(c, TypedExpr.LiteralKind.STRING, c.value(), c.rawText());
            case AstExpr.Return c ->
                    new TypedExpr.Return(
                            nextNodeId++,
                            currentCallableId(),
                            c.value() != null
                                    ? buildExpr(c.value())
                                    : literal(c, TypedExpr.LiteralKind.NULL, null, "null"),
                            Type.NOTHING,
                            span(c),
                            origin(c));
            case AstExpr.Forever c ->
                    new TypedExpr.Forever(
                            nextNodeId++,
                            buildBlock(c.body(), false),
                            typeOf(c),
                            span(c),
                            origin(c));
            case AstExpr.Literally c ->
                    new TypedExpr.Literally(
                            nextNodeId++,
                            buildBlock(c.body(), false),
                            typeOf(c),
                            span(c),
                            origin(c));
            case AstExpr.Break c ->
                    new TypedExpr.Break(
                            nextNodeId++,
                            loopStack.peek(),
                            c.value() != null ? buildExpr(c.value()) : null,
                            Type.NOTHING,
                            span(c),
                            origin(c));
            case AstExpr.Continue c ->
                    new TypedExpr.Continue(
                            nextNodeId++, loopStack.peek(), Type.NOTHING, span(c), origin(c));
            case AstExpr.Throw c ->
                    new TypedExpr.Throw(
                            nextNodeId++, buildExpr(c.value()), Type.NOTHING, span(c), origin(c));
        };
    }

    private TypedExpr buildCoreScalarRef(AstExpr.CoreScalar ctx) {
        String name = ctx.kind().keyword();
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

    TypedExpr buildBlock(AstExpr.Block block, boolean isExprBlock) {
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
        List<TypedExpr> stmts = new ArrayList<>(block.expressions().size());
        for (AstExpr e : block.expressions()) {
            stmts.add(buildExpr(e));
        }
        Type t = typeOf(block);
        List<BindingId> frameBindings = bindings.resolveFrameBindings(block);
        boolean opensScope = pass.analysis.opensScope(block);
        Type.Tensor blockCoerce = results.tensorCoercions.get(block);
        if (isExprBlock
                && stmts.size() == 1
                && !opensScope
                && frameBindings.isEmpty()
                && blockCoerce == null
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
                return inner;
            }
        }
        // buildExpr converts the value of an expression block.
        if (blockCoerce != null && !isExprBlock && !stmts.isEmpty()) {
            int lastIdx = stmts.size() - 1;
            stmts.set(lastIdx, maybeWrapTensorCoerce(stmts.get(lastIdx), blockCoerce, block));
        }
        TypedExpr.Block blk =
                new TypedExpr.Block(
                        nextNodeId++,
                        stmts,
                        isExprBlock,
                        opensScope,
                        frameBindings,
                        Arrays.asList(pass.analysis.declared(block)),
                        pass.analysis.declaredFinals(block),
                        resolution != null && resolution.isNamespaceScope(block),
                        t,
                        span(block),
                        origin(block));
        if (isExprBlock) {
            return blk;
        }
        recordExprFacts(block, blk);
        int innerWiden = results.widened.getOrDefault(block, 0);
        return maybeWrapWiden(blk, innerWiden, block);
    }

    private TypedExpr buildIf(AstExpr.If ctx) {
        TypedExpr cond = buildExpr(ctx.test());
        TypedExpr thenB = buildBlock(ctx.thenBlock(), false);
        TypedExpr elseB =
                switch (ctx.elseBranch()) {
                    case AstExpr.If elseIf -> buildExpr(elseIf);
                    case AstExpr.Block elseBlk -> buildBlock(elseBlk, false);
                    case null -> null;
                    default -> buildExpr(ctx.elseBranch());
                };
        return new TypedExpr.If(
                nextNodeId++, cond, thenB, elseB, typeOf(ctx), span(ctx), origin(ctx));
    }

    private TypedExpr buildWhile(AstExpr.While ctx) {
        LoopId lid = new LoopId(nextLoopId++);
        TypedExpr cond = buildExpr(ctx.test());
        loopStack.push(lid);
        TypedExpr body = buildBlock(ctx.body(), false);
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

    private boolean isAcknowledgedByForever(AstNode loop) {
        AstNode node = loop;
        while (true) {
            AstNode parent = checker.parent(node);
            if (parent instanceof AstExpr.Block b && b.expressions().size() == 1) {
                AstNode gp = checker.parent(b);
                if (gp instanceof AstExpr.Forever f && f.body() == b) {
                    return true;
                }
                if (gp instanceof AstExpr.Block) {
                    node = b;
                    continue;
                }
            }
            return false;
        }
    }

    private TypedExpr buildFor(AstExpr.For ctx) {
        LoopId lid = new LoopId(nextLoopId++);
        TypedExpr iterable = buildExpr(ctx.iterable());
        BindingId binding =
                bindings.registerBinding(ctx, ctx.name(), BindingId.BindingKind.FOR_VAR);
        ForIterableInfo info = results.forInfos.get(ctx);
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
        TypedExpr body = buildBlock(ctx.body(), false);
        loopStack.pop();
        TypedExpr.For loop =
                new TypedExpr.For(
                        nextNodeId++,
                        lid,
                        binding,
                        ctx.name(),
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
        forLoops.put(ctx, loop);
        return loop;
    }

    private TypedExpr buildTry(AstExpr.Try ctx) {
        TypedExpr tryBody = buildBlock(ctx.tryBlock(), false);
        List<TypedExpr.TypedCatch> catches = new ArrayList<>(ctx.catches().size());
        for (AstExpr.CatchClause cc : ctx.catches()) {
            BindingId b =
                    cc.name() != null
                            ? bindings.registerBinding(
                                    cc, cc.name(), BindingId.BindingKind.CATCH_VAR)
                            : null;
            catches.add(
                    new TypedExpr.TypedCatch(
                            nextCatchId++,
                            b,
                            cc.name(),
                            cc.type() != null,
                            results.catchTargetTypes.get(cc),
                            buildBlock(cc.body(), false),
                            span(cc),
                            origin(cc)));
        }
        TypedExpr fin = ctx.finallyBlock() != null ? buildBlock(ctx.finallyBlock(), false) : null;
        return new TypedExpr.Try(
                nextNodeId++, tryBody, catches, fin, typeOf(ctx), span(ctx), origin(ctx));
    }

    private TypedExpr buildParallel(AstExpr.Parallel ctx) {
        List<AstExpr> stmts = ctx.parallelBlock().expressions();
        List<TypedExpr.ParallelBranch> branches = new ArrayList<>(stmts.size());
        for (AstExpr stmt : stmts) {
            if (stmt instanceof AstExpr.Def def) {
                BindingId target =
                        bindings.registerBinding(def, def.name(), BindingId.BindingKind.LOCAL_DEF);
                Type declType = def.typeAnnotation() != null ? typeOf(def) : null;
                Capability declCap = results.declaredCapabilities.get(def);
                TypedExpr val = buildExpr(def.value());
                branches.add(
                        new TypedExpr.ParallelBranch(
                                target,
                                def.name(),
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
        TypedExpr join = ctx.joinBlock() != null ? buildBlock(ctx.joinBlock(), false) : null;
        return new TypedExpr.Parallel(
                nextNodeId++, branches, join, typeOf(ctx), spanOf(ctx), origin(ctx));
    }

    private TypedExpr buildMatch(AstExpr.Match ctx) {
        TypedExpr scrutinee = buildExpr(ctx.scrutinee());
        List<TypedExpr.TypedMatchArm> arms = new ArrayList<>(ctx.cases().size());
        for (AstExpr.CaseClause cc : ctx.cases()) {
            arms.add(
                    new TypedExpr.TypedMatchArm(
                            buildPattern(cc.pattern()),
                            bindings.resolveFrameBindings(cc),
                            cc.guard() != null ? buildExpr(cc.guard()) : null,
                            buildBlock(cc.body(), false),
                            span(cc),
                            origin(cc)));
        }
        TypedExpr.TypedMatchElse elseArm = null;
        if (ctx.elseClause() != null) {
            AstExpr.ElseClause ec = ctx.elseClause();
            BindingId eb =
                    ec.bindingName() != null
                            ? bindings.registerBinding(
                                    ec, ec.bindingName(), BindingId.BindingKind.PATTERN_VAR)
                            : null;
            elseArm =
                    new TypedExpr.TypedMatchElse(
                            eb, buildBlock(ec.body(), false), span(ec), origin(ec));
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

    private TypedPattern buildPattern(AstPattern ctx) {
        return callsAndPatterns.buildPattern(ctx);
    }

    private TypedExpr buildDef(AstExpr.Def ctx) {
        String name = ctx.name();
        if ("_".equals(name) && typeOf(ctx) == Type.NULL) {
            return literal(ctx, TypedExpr.LiteralKind.NULL, null, "_");
        }
        boolean isVar = ctx.isVar();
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
        TypedExpr init = ctx.value() != null ? buildExpr(ctx.value()) : null;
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
        Type.Tensor defCoerce = results.tensorCoercions.get(ctx);
        if (defCoerce != null && init != null) {
            init = maybeWrapTensorCoerce(init, defCoerce, ctx);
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
                ctx.isExport(),
                ctx.isPrivate(),
                init,
                ctx.value() != null ? span(ctx.value()) : null,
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

    private TypedExpr buildAssign(AstExpr.Assign ctx) {
        String compoundOp = ctx.op().isCompound() ? ctx.op().baseOp().symbol() : null;
        ScopeAnalysis.IndexedAssignTarget idxTarget = ScopeAnalysis.assignIndexTarget(ctx);
        if (idxTarget != null) {
            TypedExpr recv = buildExpr(idxTarget.receiver());
            List<TypedExpr> idxs = new ArrayList<>(idxTarget.indices().size());
            for (AstExpr ix : idxTarget.indices()) {
                idxs.add(buildExpr(ix));
            }
            TypedExpr rhs = buildExpr(ctx.value());
            if (compoundOp == null) {
                int assignWiden = results.widened.getOrDefault(ctx, 0);
                if (assignWiden > 0) {
                    rhs = maybeWrapWiden(rhs, assignWiden, ctx);
                }
                Type.Tensor assignCoerce = results.tensorCoercions.get(ctx);
                if (assignCoerce != null) {
                    rhs = maybeWrapTensorCoerce(rhs, assignCoerce, ctx);
                }
            }
            Type elemType;
            if (recv.type() instanceof Type.Array arr) {
                elemType = arr.element();
            } else if (recv.type() instanceof Type.Slice sl) {
                elemType = sl.element();
            } else if (recv.type() instanceof JavaInstanceType ji
                    && !ji.typeArguments().isEmpty()) {
                elemType = ji.typeArguments().get(0);
            } else if (recv.type() instanceof InstanceType
                    && checker.algebra.projectToJava(recv.type(), List.class)
                            instanceof JavaInstanceType pji
                    && !pji.typeArguments().isEmpty()) {
                elemType = pji.typeArguments().get(0);
            } else {
                elemType = typeOf(ctx);
            }
            String compoundMethodName = compoundOp != null ? Operators.method(compoundOp) : null;
            TypedExpr.ResolvedOperator resolvedOp =
                    bindings.resolveOperatorDispatch(
                            ctx, compoundMethodName, elemType, typeOf(ctx));
            return new TypedExpr.IndexWrite(
                    nextNodeId++,
                    recv,
                    idxs,
                    elemType,
                    compoundOp,
                    resolvedOp,
                    rhs,
                    span(idxTarget.receiver()),
                    span(idxTarget.index()),
                    span(ctx.value()),
                    typeOf(ctx),
                    span(ctx),
                    origin(ctx));
        }
        String name = ScopeAnalysis.assignName(ctx);
        AstExpr recvCtx = ScopeAnalysis.assignReceiver(ctx);
        SourceSpan valueSpan = span(ctx.value());
        SourceSpan recvSpan = recvCtx != null ? span(recvCtx) : null;
        TypedExpr rhs = buildExpr(ctx.value());
        if (compoundOp == null) {
            int assignWiden = results.widened.getOrDefault(ctx, 0);
            if (assignWiden > 0) {
                rhs = maybeWrapWiden(rhs, assignWiden, ctx);
            }
            Type.Tensor assignCoerce = results.tensorCoercions.get(ctx);
            if (assignCoerce != null) {
                rhs = maybeWrapTensorCoerce(rhs, assignCoerce, ctx);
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
        Type assignType = typeOf(ctx);
        ResolvedTarget.Member writeTarget = resolveFieldWriteTarget(recv, name, assignType);
        LoweringTargets.JavaFieldTarget jft =
                JavaCallTargetResolver.resolveFieldRead(recv.type(), name, checker.algebra);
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
                    writeTarget,
                    assignType,
                    span(ctx),
                    origin(ctx));
        }
        int ownerTid = -1;
        int fieldIdx = -1;
        List<Type> fieldLhsTypes = new ArrayList<>();
        if (Type.withoutNull(recv.type()) instanceof InstanceType inst) {
            ownerTid = typeNodeIds.getOrDefault(inst.descriptor(), -1);
            TypeDescriptor.Member m = MemberTypes.findMember(inst.descriptor(), name);
            fieldIdx = m != null ? m.index : -1;
        }
        if (compoundMethodName != null) {
            for (Type m : Type.membersOf(recv.type())) {
                if (m instanceof InstanceType inst) {
                    TypeDescriptor.Member mem = MemberTypes.findMember(inst.descriptor(), name);
                    if (mem != null) {
                        fieldLhsTypes.add(checker.memberType(inst.descriptor(), mem));
                    }
                }
            }
            fieldLhsTypes.add(assignType);
        }
        TypedExpr.ResolvedOperator resolvedOp =
                bindings.resolveOperatorDispatch(
                        ctx, compoundMethodName, fieldLhsTypes.toArray(new Type[0]));
        return new TypedExpr.FieldWrite(
                nextNodeId++,
                recv,
                recvCtx instanceof AstExpr.This,
                ownerTid,
                fieldIdx,
                name,
                compoundOp,
                resolvedOp,
                rhs,
                recvSpan,
                valueSpan,
                writeTarget,
                assignType,
                span(ctx),
                origin(ctx));
    }

    ResolvedTarget.Member resolveMemberReadTarget(TypedExpr recvExpr, String name) {
        if (recvExpr == null) {
            return null;
        }
        Type receiver = TypedExpr.rawType(recvExpr);
        if (receiver == null || receiver == Type.ERROR) {
            return null;
        }
        if (receiver instanceof Type.Module module) {
            ModuleDescriptor targetMod = module.module();
            int index = targetMod.exportIndex(name);
            if (targetMod.isTyped() && targetMod.exports().contains(name) && index >= 0) {
                return new ResolvedTarget.Member.ModuleExport(
                        targetMod, index, name, targetMod.exportedType(name));
            }
            return null;
        }
        if (receiver instanceof Type.ClassValue cv) {
            TypeDescriptor.Member sm = cv.descriptor().statics.get(name);
            if (sm != null && !sm.isPrivate() && !sm.isMutable()) {
                return new ResolvedTarget.Member.PublicStaticDef(cv.descriptor(), name);
            }
            return null;
        }
        LoweringTargets.JavaFieldTarget jft =
                JavaCallTargetResolver.resolveFieldRead(receiver, name, checker.algebra);
        if (jft != null) {
            return new ResolvedTarget.Member.JavaField(jft);
        }
        if (!(TypedExpr.unwrapWiden(recvExpr) instanceof TypedExpr.ThisRef)
                && receiver instanceof InstanceType inst
                && !inst.descriptor().isInterface()) {
            TypeDescriptor.Member member = inst.descriptor().members.get(name);
            if (member != null && !member.isMethod()) {
                return new ResolvedTarget.Member.ClassField(
                        inst.descriptor(), name, member.index, member.isMutable());
            }
        }
        return null;
    }

    private ResolvedTarget.Member resolveFieldWriteTarget(
            TypedExpr recvExpr, String fieldName, Type assignType) {
        if (recvExpr == null) {
            return null;
        }
        Type recvType = TypedExpr.rawType(recvExpr);
        if (recvType == null || recvType == Type.ERROR) {
            return null;
        }
        LoweringTargets.JavaFieldTarget jft =
                JavaCallTargetResolver.resolveFieldWrite(recvType, fieldName, assignType);
        if (jft != null) {
            return new ResolvedTarget.Member.JavaField(jft);
        }
        if (!(TypedExpr.unwrapWiden(recvExpr) instanceof TypedExpr.ThisRef)
                && recvType instanceof InstanceType inst
                && !inst.descriptor().isInterface()
                && inst.descriptor().kind == ClassShape.Kind.CLASS) {
            TypeDescriptor.Member member = inst.descriptor().members.get(fieldName);
            if (member != null && !member.isMethod() && member.isMutable()) {
                return new ResolvedTarget.Member.ClassField(
                        inst.descriptor(), fieldName, member.index, true);
            }
        }
        return null;
    }

    private TypedExpr buildThis(AstExpr.This ctx) {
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

    private TypedExpr buildSuper(AstExpr.Super ctx) {
        Type t = typeOf(ctx);
        LoweringTargets.SuperTargetInfo info = pass.analysis.hierarchy().superTargetInfo(ctx);
        int enclosingTid = -1;
        if (info != null && !info.ownerIsInterface()) {
            for (AstNode p = checker.parent(ctx); p != null; p = checker.parent(p)) {
                if (p instanceof AstExpr.ClassDef) {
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
                t instanceof InstanceType inst ? inst.descriptor() : null,
                t instanceof JavaInstanceType ji ? ji.type() : null,
                enclosingTid,
                info,
                decls.buildTypeRef(pass.analysis.hierarchy().superTarget(ctx), ctx),
                t,
                span(ctx),
                origin(ctx));
    }

    private TypedExpr buildRecurse(AstExpr.Recurse ctx) {
        return new TypedExpr.RecurseRef(
                nextNodeId++,
                currentCallableId(),
                bindings.resolveRefBinding(ctx, "recurse"),
                typeOf(ctx),
                span(ctx),
                origin(ctx));
    }

    private TypedExpr buildIdent(AstExpr.Ident ctx) {
        String name = ctx.name();
        if ("_".equals(name) && typeOf(ctx) == Type.NULL) {
            return literal(ctx, TypedExpr.LiteralKind.NULL, null, "_");
        }
        LoweringMetadata.BuiltinIdentKind builtinKind = pass.analysis.lowering().builtinIdent(ctx);
        if (builtinKind != null) {
            return switch (builtinKind) {
                case COLLECTION -> coreRef(ctx, TypedExpr.CoreRefKind.COLLECTION, name);
                case EXCEPTION -> coreRef(ctx, TypedExpr.CoreRefKind.EXCEPTION, "exception");
                case FLAGSET -> coreRef(ctx, TypedExpr.CoreRefKind.FLAGSET, "flagset");
            };
        }
        ScopeNode occScope = checker.occurrenceScopeOf(ctx);
        if (occScope != null
                && TypeChecker.resolveName(ctx, name, occScope) instanceof AstExpr.Def def) {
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
        BindingId binding = bindings.resolveRefBinding(ctx, name);
        boolean isFrame = binding != null && bindings.isFrameBinding(binding);
        TypedExpr.VarRefKind refKind = bindings.classifyVarRef(ctx, name, binding);
        Capability axiomCap = null;
        if (refKind == TypedExpr.VarRefKind.BABBLE_AXIOM) {
            ScopeNode scope = checker.occurrenceScopeOf(ctx);
            AstExpr.Axiom axNode =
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
                results.callChecks.get(ctx),
                typeOf(ctx),
                span(ctx),
                origin(ctx));
    }

    private TypedExpr buildSelect(AstExpr.Select ctx) {
        String name = ctx.member();
        TypedExpr recv = buildExpr(ctx.target());
        if (recv.type() instanceof Type.CoreFlagSet cf && cf.enumType() != null) {
            org.babblelang.analysis.model.CoreOpSpec spec =
                    org.babblelang.analysis.model.CoreMemberRegistry.lookup(cf, name);
            if (spec != null
                    && spec.loweringSpec()
                            instanceof
                            org.babblelang.analysis.model.CoreOpSpec.CoreLoweringSpec.FlagSetOp fsOp
                    && fsOp.isProperty()) {
                return new TypedExpr.FlagSetOp(
                        nextNodeId++,
                        fsOp.kind(),
                        new Type.FlagSet(cf.enumType()),
                        null,
                        List.of(),
                        false,
                        typeOf(ctx),
                        span(ctx),
                        origin(ctx));
            }
        }
        if (Type.withoutNull(recv.type()) instanceof Type.FlagSet fs) {
            org.babblelang.analysis.model.CoreOpSpec spec =
                    org.babblelang.analysis.model.CoreMemberRegistry.lookup(fs, name);
            if (spec != null
                    && spec.loweringSpec()
                            instanceof
                            org.babblelang.analysis.model.CoreOpSpec.CoreLoweringSpec.FlagSetOp fsOp
                    && fsOp.isProperty()) {
                return new TypedExpr.FlagSetOp(
                        nextNodeId++,
                        fsOp.kind(),
                        fs,
                        recv,
                        List.of(),
                        ctx.safe(),
                        typeOf(ctx),
                        span(ctx),
                        origin(ctx));
            }
        }
        boolean safe = ctx.safe();
        SourceSpan recvSpan = span(ctx.target());
        String checkedType = results.callChecks.get(ctx);
        ResolvedTarget.Member memberTarget = resolveMemberReadTarget(recv, name);
        if (!safe && memberTarget instanceof ResolvedTarget.Member.JavaField jf) {
            LoweringTargets.JavaFieldTarget jft = jf.target();
            return new TypedExpr.JavaFieldRead(
                    nextNodeId++,
                    recv,
                    false,
                    jft.field().getDeclaringClass(),
                    name,
                    jft.isStatic(),
                    recvSpan,
                    jf,
                    checkedType,
                    typeOf(ctx),
                    span(ctx),
                    origin(ctx));
        }
        TypeDescriptor ownerNode = null;
        int fieldIdx = -1;
        boolean isStatic = false;
        int methodCid = -1;
        boolean isMethod = false;
        Type recvType = Type.withoutNull(recv.type());
        TypeDescriptor.Member member = null;
        if (recvType instanceof InstanceType inst) {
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
                checker.parent(ctx) instanceof AstExpr.Call call && call.callee() == ctx;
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
                    memberTarget,
                    checkedType,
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
                memberTarget,
                checkedType,
                typeOf(ctx),
                span(ctx),
                origin(ctx));
    }

    private TypedExpr buildNonNullAssert(AstExpr.NonNull ctx) {
        return new TypedExpr.NonNullAssert(
                nextNodeId++,
                buildExpr(ctx.target()),
                pass.analysis.lowering().nonNullAssertionTarget(ctx),
                typeOf(ctx),
                span(ctx),
                origin(ctx));
    }

    private TypedExpr buildUnary(AstExpr ctx, TypedExpr.UnaryKind kind, AstExpr operandCtx) {
        if (kind == TypedExpr.UnaryKind.NEGATE) {
            Object folded = resolvedLit(ctx);
            if (folded != null) {
                return literal(
                        ctx,
                        TypedDeclEmitter.literalKindForValue(folded),
                        folded,
                        AstText.compact(ctx));
            }
            if (operandCtx instanceof AstExpr.IntLit lit) {
                String negText = "-" + lit.rawText();
                Integer parsed = null;
                try {
                    parsed = NumericLiterals.parseInt(lit.rawText(), true);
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

    private TypedExpr buildBinaryOp(AstExpr.Binary ctx) {
        String op = ctx.op().symbol();
        TypedExpr left = buildExpr(ctx.left());
        TypedExpr right = buildExpr(ctx.right());
        return new TypedExpr.BinaryOp(
                nextNodeId++,
                op,
                left,
                right,
                bindings.resolveOperatorDispatch(ctx, Operators.method(op), left.type()),
                span(ctx.left()),
                span(ctx.right()),
                typeOf(ctx),
                span(ctx),
                origin(ctx));
    }

    private TypedExpr buildNullCoalesce(AstExpr.NullCoalesce ctx) {
        TypedExpr rawLeft = buildExpr(ctx.left());
        TypedExpr left = rawLeft;
        int leftWidenRank = 0;
        if (rawLeft instanceof TypedExpr.Widen w) {
            left = w.expr();
            leftWidenRank = w.targetRank();
        }
        TypedExpr right = buildExpr(ctx.right());
        return new TypedExpr.NullCoalesce(
                nextNodeId++, left, right, leftWidenRank, typeOf(ctx), span(ctx), origin(ctx));
    }

    private TypedExpr buildRangeExpr(AstExpr.Range ctx) {
        Type t = typeOf(ctx);
        Type elem = Type.rangeElement(t);
        return new TypedExpr.RangeExpr(
                nextNodeId++,
                buildExpr(ctx.left()),
                buildExpr(ctx.right()),
                !ctx.inclusive(),
                elem != null ? elem : Type.INT,
                t,
                span(ctx),
                origin(ctx));
    }

    private TypedExpr buildLambdaExpr(AstExpr.Fn ctx) {
        int cid = callableIds.computeIfAbsent(ctx, k -> nextCallableId++);
        if (!callablesById.containsKey(cid)) {
            decls.buildFunctionCallable(ctx, -1, null, false);
        }
        return new TypedExpr.Lambda(nextNodeId++, cid, typeOf(ctx), span(ctx), origin(ctx));
    }

    private TypedExpr buildOverloadLiteral(AstExpr.Overload ctx) {
        List<TypedExpr> alts = new ArrayList<>(ctx.alternatives().size());
        List<Integer> altIds = new ArrayList<>(ctx.alternatives().size());
        for (AstExpr e : ctx.alternatives()) {
            TypedExpr alt = buildExpr(e);
            alts.add(alt);
            altIds.add(alt instanceof TypedExpr.Lambda lam ? lam.callableId() : -1);
        }
        return new TypedExpr.OverloadLiteral(
                nextNodeId++, alts, altIds, typeOf(ctx), span(ctx), origin(ctx));
    }

    private TypedExpr buildTypeDeclExpr(AstNode ctx) {
        TypeNode node = pass.typeNodes.get(ctx);
        int tid = node != null ? decls.ensureTypeDeclBuilt(node) : -1;
        return new TypedExpr.TypeDeclExpr(nextNodeId++, tid, typeOf(ctx), span(ctx), origin(ctx));
    }

    int currentCallableId() {
        return callableStack.isEmpty() ? 0 : callableStack.peek();
    }

    Type typeOf(AstNode ctx) {
        if (ctx == null) {
            return Type.ERROR;
        }
        Type t = results.typeOf(ctx);
        return t != null ? t : Type.ERROR;
    }

    Type declaredAnnotationType(AstNode declCtx) {
        if (declCtx == null) {
            return null;
        }
        Type declared = checker.annotator.declaredType(declCtx);
        if (declared != null) {
            return declared;
        }
        if (declCtx instanceof AstExpr.Def def && def.typeAnnotation() != null) {
            return checker.annotator.annotation(def.typeAnnotation(), checker.scopeOf(def));
        }
        if (ScopeAnalysis.isParamDecl(declCtx)) {
            AstType pt = ScopeAnalysis.paramType(declCtx);
            if (pt != null) {
                return checker.annotator.annotation(pt, checker.scopeOf(declCtx));
            }
        }
        return null;
    }

    Type declTypeOf(AstNode ctx) {
        if (ctx == null) {
            return Type.ERROR;
        }
        if (ctx instanceof AstExpr.Def def) {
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
                AstType pt = ScopeAnalysis.paramType(ctx);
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

    private Object resolvedLit(AstNode ctx) {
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

    private TypedExpr literal(
            AstNode ctx, TypedExpr.LiteralKind kind, Object value, String rawText) {
        return new TypedExpr.Literal(
                nextNodeId++,
                kind,
                value,
                rawText,
                results.resolvedLiterals.containsKey(ctx),
                typeOf(ctx),
                span(ctx),
                origin(ctx));
    }

    private TypedExpr noOp(AstNode ctx, TypedExpr.NoOpKind kind) {
        return new TypedExpr.NoOp(nextNodeId++, kind, -1, Type.NULL, span(ctx), origin(ctx));
    }

    private TypedExpr coreRef(AstNode ctx, TypedExpr.CoreRefKind kind, String name) {
        return new TypedExpr.CoreTypeRef(
                nextNodeId++, kind, name, false, false, false, typeOf(ctx), span(ctx), origin(ctx));
    }

    private static TypedExpr.ForProtocol mapForProtocol(ForIterableInfo info) {
        if (info == null || info.kind() == null) {
            return TypedExpr.ForProtocol.DYNAMIC;
        }
        return switch (info.kind()) {
            case COUNTED_RANGE -> TypedExpr.ForProtocol.RANGE;
            case ARRAY, SLICE, ND_SEQ -> TypedExpr.ForProtocol.ARRAY;
            case JAVA_ITERABLE, BABBLE_TO_JAVA_ITERABLE, BABBLE_ITERABLE, FLAGSET ->
                    TypedExpr.ForProtocol.ITERABLE;
            case JAVA_ITERATOR, BABBLE_ITERATOR -> TypedExpr.ForProtocol.ITERATOR;
            case DYNAMIC_UNION -> TypedExpr.ForProtocol.DYNAMIC;
        };
    }

    Object origin(AstNode ctx) {
        return captureAstOrigins ? ctx : null;
    }

    /** Builds {@link SourceTokens} from {@code source} and its {@link AstLexer} token stream. */
    static SourceTokens sourceTokensOf(String source, List<LexToken> tokens) {
        if (source == null || source.isEmpty() || tokens == null || tokens.isEmpty()) {
            return SourceTokens.EMPTY;
        }
        int count = 0;
        for (LexToken tok : tokens) {
            if (tok.kind() != TokenKind.EOF && tok.startIndex() >= 0) {
                count++;
            }
        }
        int[] starts = new int[count];
        int[] stops = new int[count];
        int idx = 0;
        for (LexToken tok : tokens) {
            if (tok.kind() != TokenKind.EOF && tok.startIndex() >= 0) {
                starts[idx] = tok.startIndex();
                stops[idx] = tok.stopIndex();
                idx++;
            }
        }
        return new SourceTokens(source, starts, stops);
    }

    /** Builds {@link SourceTokens} by lexing {@code source} with {@link AstLexer}. */
    static SourceTokens sourceTokensOf(String source) {
        if (source == null || source.isEmpty()) {
            return SourceTokens.EMPTY;
        }
        return sourceTokensOf(source, AstLexer.lex(source));
    }

    SourceSpan span(AstNode ctx) {
        return AstSpans.of(pass.analysis.sourceName(), ctx);
    }

    static SourceSpan spanOf(AstNode ctx) {
        return AstSpans.of(ctx);
    }
}
