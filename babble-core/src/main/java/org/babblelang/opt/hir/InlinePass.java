package org.babblelang.opt.hir;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.CompilationTarget;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.common.ClassShape;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFieldTarget;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirInterface;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirStaticBlock;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirPass;
import org.babblelang.opt.HirRewriter;
import org.babblelang.opt.PassContext;

/**
 * {@code O8} — Small-Function, {@code record}/Class Method, and {@code borrow}-Lambda Inlining
 * ({@code BIP014-I2}, {@code BIP014-I4}, {@code BIP014-D2}, {@code BIP014-D5}).
 *
 * <p>Inlines:
 *
 * <ul>
 *   <li>Small ({@code <= 35} HIR nodes intra-module and cross-module), non-recursive, capture-free
 *       free functions ({@code DirectBabbleCall}).
 *   <li>Small, non-recursive, capture-free compiled {@code record}/class methods ({@code
 *       DirectThisMethodCall}), both intra-module and cross-module under {@code babblec} AOT.
 *   <li>{@code borrow} callable arguments supplied as capture-free {@code FunctionRef} literals,
 *       rewriting inlined {@code DynamicCall}s to {@code DirectBabbleCall}s so the next fixed-point
 *       round eliminates the closure allocation.
 * </ul>
 *
 * Preserves every expression's original {@link ExprMeta#line()} for exact error-line parity with
 * {@code Interpreter}.
 */
public final class InlinePass implements HirPass {
    /**
     * The system property overriding {@link #MAX_INLINE_NODES} (read once per JVM; {@code 0}
     * disables inlining).
     */
    public static final String MAX_NODES_PROPERTY = "babble.inlineNodes";

    /**
     * The largest callee body, in HIR nodes, inlined within a module. On argon, {@code 35} beat
     * {@code 0}, {@code 10} and {@code 60} (BIP014 §9.4): HotSpot's C2 inlines what is hot anyway,
     * so a larger limit only grows callers past C2's own size limits.
     */
    public static final int MAX_INLINE_NODES =
            Math.max(0, Integer.getInteger(MAX_NODES_PROPERTY, 35));

    /**
     * Cross-module inlining shares {@link #MAX_INLINE_NODES} ({@code 35} by default); cross-module
     * safety is enforced separately by {@code pure nothrow @TERMINATING} and self-containment
     * checks.
     */
    public static final int MAX_CROSS_MODULE_NODES = MAX_INLINE_NODES;

    /**
     * System property setting the target JVM caller bytecode budget (in bytes) protecting HotSpot
     * C2's {@code 325 B} {@code FreqInlineSize} cliff ({@code BIP063-D6}; {@code < 0} disables the
     * caller-byte cap for A/B benchmarking).
     */
    public static final String JVM_INLINE_BYTES_PROPERTY = "babble.jvmInlineBytes";

    /**
     * Default {@link #JVM_INLINE_BYTES_PROPERTY} budget ({@code 300 B}, ~8% below {@code 325 B}).
     */
    public static final int DEFAULT_JVM_INLINE_BYTES = 300;

    private static final int MAX_INLINES_PER_OWNER = 32;
    private static final int NO_THIS_CLASS_ID = Integer.MIN_VALUE;
    private static final String METHOD_KEY_PREFIX = CrossModuleInlineExporter.METHOD_KEY_PREFIX;

    record StaticMethodInlineInfo(
            HirFunction fn,
            HirStaticBlock staticBlock,
            int ownerId,
            int thisClassId,
            String memberName) {}

    record ResolvedCallSite(
            HirExpr callExpr,
            HirExpr calleeExpr,
            boolean keepCallee,
            HirExpr receiverExpr,
            String receiverText,
            HirClass receiverCls,
            List<HirExpr> args,
            ExprMeta callMeta,
            HirFunction calleeFn,
            int targetThisClassId) {}

    @Override
    public String name() {
        return "Inline";
    }

    @Override
    public Result run(HirModule module, PassContext context) {
        int[] nextVarId = {module.nextVarId()};
        int[] rewrites = {0};

        Set<String> definitelyInitializedTopFns =
                org.babblelang.opt.HirEffectAnalysis.findDefinitelyInitializedTopLevelFns(module);

        Map<Integer, HirFunction> inlineableFns = new HashMap<>();
        Map<Integer, HirFunction> inlineableMethods = new HashMap<>();
        for (HirFunction fn : module.functions().values()) {
            if (isInlineCandidate(fn)) {
                inlineableFns.put(fn.id(), fn);
            } else if (isMethodInlineCandidate(fn, module)) {
                inlineableMethods.put(fn.id(), fn);
            }
        }
        Map<Integer, StaticMethodInlineInfo> inlineableStaticMethods =
                collectSameModuleStaticMethods(module);
        Map<String, HirFunction> crossModule = context.exportedInlineFunctions();
        if (inlineableFns.isEmpty()
                && inlineableMethods.isEmpty()
                && inlineableStaticMethods.isEmpty()
                && crossModule.isEmpty()) {
            return Result.unchanged(module);
        }

        int jvmInlineBytes =
                Integer.getInteger(JVM_INLINE_BYTES_PROPERTY, DEFAULT_JVM_INLINE_BYTES);
        HirModule rewritten;
        if (context.target() == CompilationTarget.JVM && jvmInlineBytes >= 0) {
            rewritten =
                    JvmInlinePlanner.rewriteModuleCostAware(
                            this,
                            module,
                            jvmInlineBytes,
                            MAX_INLINES_PER_OWNER,
                            inlineableFns,
                            inlineableMethods,
                            inlineableStaticMethods,
                            crossModule,
                            definitelyInitializedTopFns,
                            nextVarId,
                            rewrites);
        } else {
            rewritten =
                    HirRewriter.rewriteModule(
                            module,
                            (ownerId, fnId, stmts) ->
                                    inlineList(
                                            stmts,
                                            ownerId,
                                            fnId,
                                            module,
                                            inlineableFns,
                                            inlineableMethods,
                                            inlineableStaticMethods,
                                            crossModule,
                                            definitelyInitializedTopFns,
                                            null,
                                            nextVarId,
                                            new int[] {MAX_INLINES_PER_OWNER},
                                            rewrites),
                            null,
                            () -> nextVarId[0]);
        }
        if (rewritten == module) {
            return Result.unchanged(module);
        }
        return new Result(rewritten, rewrites[0]);
    }

    private static Map<Integer, StaticMethodInlineInfo> collectSameModuleStaticMethods(
            HirModule module) {
        Map<Integer, StaticMethodInlineInfo> out = new HashMap<>();
        for (HirClass cls : module.classes().values()) {
            if (cls.staticBlock() != null && cls.capturedVars().isEmpty()) {
                collectStaticBlockInlineables(
                        module, cls.shape(), cls.staticBlock(), cls.id(), -1, out);
            }
        }
        for (HirInterface iface : module.interfaces().values()) {
            if (iface.staticBlock() != null) {
                collectStaticBlockInlineables(
                        module, iface.shape(), iface.staticBlock(), iface.id(), -1, out);
            }
        }
        return out;
    }

    private static void collectStaticBlockInlineables(
            HirModule module,
            ClassShape shape,
            HirStaticBlock staticBlock,
            int ownerId,
            int thisClassId,
            Map<Integer, StaticMethodInlineInfo> out) {
        if (shape == null || staticBlock == null) {
            return;
        }
        for (HirExpr stmt : staticBlock.body()) {
            HirExpr u = HirRewriter.unwrapTransparent(stmt);
            if (!(u instanceof HirExpr.Def sd)
                    || sd.target().kind() != LoweringTargets.DefKind.STATIC) {
                continue;
            }
            int sIdx = shape.staticIndex(sd.name());
            if (sIdx < 0 || !shape.isStaticMethod(sIdx) || shape.isStaticMutable(sIdx)) {
                continue;
            }
            HirExpr sv = HirRewriter.unwrapTransparent(sd.value());
            if (sv instanceof HirExpr.FunctionRef ref) {
                HirFunction fn = module.function(ref.functionId());
                if (isStaticMethodInlineCandidate(fn, thisClassId, MAX_INLINE_NODES)) {
                    out.put(
                            fn.id(),
                            new StaticMethodInlineInfo(
                                    fn, staticBlock, ownerId, thisClassId, sd.name()));
                }
            } else if (sv instanceof HirExpr.MakeOverloadSet mos) {
                for (HirExpr op : mos.operands()) {
                    HirExpr uop = HirRewriter.unwrapTransparent(op);
                    if (uop instanceof HirExpr.FunctionRef ref) {
                        HirFunction fn = module.function(ref.functionId());
                        if (isStaticMethodInlineCandidate(fn, thisClassId, MAX_INLINE_NODES)) {
                            out.put(
                                    fn.id(),
                                    new StaticMethodInlineInfo(
                                            fn, staticBlock, ownerId, thisClassId, sd.name()));
                        }
                    }
                }
            }
        }
    }

    public static Map<String, Object> collectExportedConstants(HirModule module) {
        return CrossModuleInlineExporter.collectExportedConstants(module);
    }

    public static Map<String, HirFunction> collectCrossModuleExports(
            HirModule module, String moduleKey) {
        return CrossModuleInlineExporter.collectCrossModuleExports(module, moduleKey);
    }

    /** Checks whether a free {@link HirFunction} is a safe, self-contained inline candidate. */
    public static boolean isInlineCandidate(HirFunction fn) {
        return isInlineCandidate(fn, MAX_INLINE_NODES);
    }

    static boolean isInlineCandidate(HirFunction fn, int maxNodes) {
        if (fn == null
                || fn.isCompiledClassMethod()
                || fn.namespaceScope()
                || !fn.capturedVars().isEmpty()
                || fn.effects().isIO()
                || fn.body().isEmpty()
                || (fn.name() != null && fn.name().startsWith("$ad_ckpt$"))) {
            return false;
        }
        return checkParamsAndBody(fn, NO_THIS_CLASS_ID, maxNodes);
    }

    static boolean isStaticMethodInlineCandidate(HirFunction fn, int thisClassId, int maxNodes) {
        if (fn == null
                || fn.isCompiledClassMethod()
                || fn.namespaceScope()
                || !fn.capturedVars().isEmpty()
                || fn.effects().isIO()
                || fn.body().isEmpty()) {
            return false;
        }
        return checkParamsAndBody(fn, thisClassId, maxNodes);
    }

    /**
     * Checks whether a compiled {@code record}/class method is a safe inline candidate ({@code
     * BIP014-I4}).
     */
    public static boolean isMethodInlineCandidate(HirFunction fn, HirModule module) {
        return isMethodInlineCandidate(fn, module, MAX_INLINE_NODES);
    }

    static boolean isMethodInlineCandidate(HirFunction fn, HirModule module, int maxNodes) {
        if (fn == null
                || !fn.isCompiledClassMethod()
                || fn.namespaceScope()
                || !fn.capturedVars().isEmpty()
                || fn.effects().isIO()
                || fn.body().isEmpty()) {
            return false;
        }
        HirClass cls = module.clazz(fn.ownerClassId());
        if (cls == null || !cls.hasCompiledClass() || !cls.capturedVars().isEmpty()) {
            return false;
        }
        return checkParamsAndBody(fn, fn.ownerClassId(), maxNodes);
    }

    private static boolean checkParamsAndBody(
            HirFunction fn, int allowedThisClassId, int maxNodes) {
        for (HirParam p : fn.params()) {
            if (p.var() == null || p.var().isCaptured() || p.samTarget() != null) {
                return false;
            }
        }
        for (HirVar v : fn.declaredVars()) {
            if (v.isCaptured()) {
                return false;
            }
        }
        int[] nodes = {0};
        boolean[] ok = {true};
        Map<HirVar, Integer> cseCosts = new HashMap<>();
        int lastIdx = fn.body().size() - 1;
        for (int i = 0; i < fn.body().size(); i++) {
            HirExpr stmt = fn.body().get(i);
            HirExpr check =
                    (i == lastIdx
                                    && stmt instanceof HirExpr.Return r
                                    && r.meta().wideningRank() < 0)
                            ? r.value()
                            : stmt;
            scanCalleeBody(check, fn.id(), allowedThisClassId, maxNodes, nodes, ok, cseCosts);
            if (!ok[0] || nodes[0] > maxNodes) {
                return false;
            }
        }
        return true;
    }

    private static void scanCalleeBody(
            HirExpr expr,
            int fnId,
            int allowedThisClassId,
            int maxNodes,
            int[] nodes,
            boolean[] ok,
            Map<HirVar, Integer> cseCosts) {
        if (expr == null || !ok[0]) return;
        // HirAeGraphPass common-subexpression temporaries are measured as the expressions they
        // replaced: the hoisting def is free and every read costs the shared expression, so a
        // callee measures the same before and after CSE (which at -O2 runs before InlinePass).
        if (expr instanceof HirExpr.Def d && d.var() != null && d.var().isCseTemp()) {
            int before = nodes[0];
            scanCalleeBody(
                    d.value(), fnId, allowedThisClassId, Integer.MAX_VALUE, nodes, ok, cseCosts);
            cseCosts.put(d.var(), Math.max(1, nodes[0] - before));
            nodes[0] = before;
            return;
        }
        if (expr instanceof HirExpr.VarRead v && v.var().isCseTemp()) {
            nodes[0] += cseCosts.getOrDefault(v.var(), 1);
            if (nodes[0] > maxNodes) {
                ok[0] = false;
            }
            return;
        }
        if (!expr.isZeroCostWrapper()) {
            nodes[0]++;
            if (nodes[0] > maxNodes) {
                ok[0] = false;
                return;
            }
        }
        switch (expr) {
            case HirExpr.Return r -> {
                ok[0] = false;
                return;
            }
            case HirExpr.Try t -> {
                ok[0] = false;
                return;
            }
            case HirExpr.Parallel p -> {
                ok[0] = false;
                return;
            }
            case HirExpr.SelfTailCall c -> {
                ok[0] = false;
                return;
            }
            case HirExpr.RecurseRef r -> {
                ok[0] = false;
                return;
            }
            case HirExpr.Call c -> {
                switch (c.target()) {
                    case HirCallTarget.SelfRecurse _, HirCallTarget.Super _ -> {
                        ok[0] = false;
                        return;
                    }
                    case HirCallTarget.DirectBabble db -> {
                        if (db.targetFunctionId() == fnId) {
                            ok[0] = false;
                            return;
                        }
                    }
                    case HirCallTarget.DirectStaticMethod ds -> {
                        if (ds.targetFunctionId() == fnId) {
                            ok[0] = false;
                            return;
                        }
                    }
                    case HirCallTarget.DirectThisMethod dt -> {
                        if (dt.targetFunctionId() == fnId) {
                            ok[0] = false;
                            return;
                        }
                    }
                    case HirCallTarget.JavaMethod jm -> {
                        if (jm.target().isStatic() && jm.pureStaticReceiver()) {
                            // Pure static Java receivers (e.g. java.lang.Math) emit zero
                            // bytecode/Wasm instructions; do not charge their phantom AST
                            // selector chain against the inline node budget.
                            for (HirCallArg arg : c.args()) {
                                scanCalleeBody(
                                        arg.value(),
                                        fnId,
                                        allowedThisClassId,
                                        maxNodes,
                                        nodes,
                                        ok,
                                        cseCosts);
                            }
                            return;
                        }
                    }
                    default -> {}
                }
            }
            case HirExpr.ThisRef t -> {
                if (allowedThisClassId == NO_THIS_CLASS_ID
                        || t.enclosingClassId() != allowedThisClassId) {
                    ok[0] = false;
                    return;
                }
            }
            case HirExpr.FieldSet a when a.target() instanceof HirFieldTarget.ThisFieldInit -> {
                ok[0] = false;
                return;
            }
            case HirExpr.FieldSet a when a.target() instanceof HirFieldTarget.ThisField tf -> {
                if (tf.receiverText() == null
                        && tf.externalClassJvmName() == null
                        && (allowedThisClassId == NO_THIS_CLASS_ID
                                || allowedThisClassId < 0
                                || tf.classId() != allowedThisClassId)) {
                    ok[0] = false;
                    return;
                }
                if (tf.classId() < 0 && tf.externalClassJvmName() == null) {
                    ok[0] = false;
                    return;
                }
            }
            case HirExpr.VarRead v -> {
                if (v.var().isCaptured()) {
                    ok[0] = false;
                    return;
                }
            }
            case HirExpr.VarAssign a -> {
                if (a.var().isCaptured()) {
                    ok[0] = false;
                    return;
                }
            }
            case HirExpr.FunctionRef f -> {
                ok[0] = false;
                return;
            }
            case HirExpr.ClassExpr c -> {
                ok[0] = false;
                return;
            }
            case HirExpr.InterfaceExpr i -> {
                ok[0] = false;
                return;
            }
            case HirExpr.Match m -> {
                if (m.scrutineeVar() != null && m.scrutineeVar().isCaptured()) {
                    ok[0] = false;
                    return;
                }
                for (HirExpr.MatchArm arm : m.arms()) {
                    for (HirVar bv : arm.boundVars()) {
                        if (bv.isCaptured()) {
                            ok[0] = false;
                            return;
                        }
                    }
                    nodes[0] += InlineSubstHelper.patternNodeCost(arm.pattern());
                    if (nodes[0] > maxNodes) {
                        ok[0] = false;
                        return;
                    }
                }
                if (m.elseArm() != null
                        && m.elseArm().var() != null
                        && m.elseArm().var().isCaptured()) {
                    ok[0] = false;
                    return;
                }
            }
            case HirExpr.Block b -> {
                if (b.opensNamespaceScope()) {
                    ok[0] = false;
                    return;
                }
                for (HirVar v : b.declaredVars()) {
                    if (v.isCaptured()) {
                        ok[0] = false;
                        return;
                    }
                }
            }
            case HirExpr.For f -> {
                if (f.loopVar() != null && f.loopVar().isCaptured()) {
                    ok[0] = false;
                    return;
                }
                for (HirVar v : f.bodyDeclaredVars()) {
                    if (v.isCaptured()) {
                        ok[0] = false;
                        return;
                    }
                }
            }
            default -> {}
        }
        expr.forEachChild(child ->
                scanCalleeBody(child, fnId, allowedThisClassId, maxNodes, nodes, ok, cseCosts));
    }

    List<HirExpr> inlineList(
            List<HirExpr> stmts,
            int ownerMethodId,
            int currentFnId,
            HirModule module,
            Map<Integer, HirFunction> inlineableFns,
            Map<Integer, HirFunction> inlineableMethods,
            Map<Integer, StaticMethodInlineInfo> inlineableStaticMethods,
            Map<String, HirFunction> crossModule,
            Set<String> defInitTopFns,
            Set<HirExpr> approvedSites,
            int[] nextVarId,
            int[] budget,
            int[] rewrites) {
        return HirRewriter.rewriteList(
                stmts,
                e ->
                        inlineExpr(
                                e,
                                ownerMethodId,
                                currentFnId,
                                module,
                                inlineableFns,
                                inlineableMethods,
                                inlineableStaticMethods,
                                crossModule,
                                defInitTopFns,
                                approvedSites,
                                nextVarId,
                                budget,
                                rewrites));
    }

    HirExpr inlineExpr(
            HirExpr expr,
            int ownerMethodId,
            int currentFnId,
            HirModule module,
            Map<Integer, HirFunction> inlineableFns,
            Map<Integer, HirFunction> inlineableMethods,
            Map<Integer, StaticMethodInlineInfo> inlineableStaticMethods,
            Map<String, HirFunction> crossModule,
            Set<String> defInitTopFns,
            Set<HirExpr> approvedSites,
            int[] nextVarId,
            int[] budget,
            int[] rewrites) {
        if (expr instanceof HirExpr.Literally) {
            return expr; // BIP048-D7: calls inside literally (...) are never inlined
        }
        // BIP063-D4 / §3.4D: check pre-scan identity BEFORE rewriting child arguments so nested
        // `f(g(x))` calls preserve `f`'s original approval decision when `g(x)` is rewritten.
        boolean approved = approvedSites == null || approvedSites.contains(expr);
        HirExpr cur =
                HirRewriter.rewriteChildren(
                        expr,
                        child ->
                                inlineExpr(
                                        child,
                                        ownerMethodId,
                                        currentFnId,
                                        module,
                                        inlineableFns,
                                        inlineableMethods,
                                        inlineableStaticMethods,
                                        crossModule,
                                        defInitTopFns,
                                        approvedSites,
                                        nextVarId,
                                        budget,
                                        rewrites));

        if (!approved || budget[0] <= 0) {
            return cur;
        }
        ResolvedCallSite site =
                tryResolveCallSite(
                        cur,
                        ownerMethodId,
                        currentFnId,
                        module,
                        inlineableFns,
                        inlineableMethods,
                        inlineableStaticMethods,
                        crossModule,
                        defInitTopFns);
        if (site == null) {
            return cur;
        }
        budget[0]--;
        rewrites[0]++;
        return performInline(
                site.calleeExpr(),
                site.keepCallee(),
                site.receiverExpr(),
                site.receiverText(),
                site.receiverCls(),
                site.args(),
                site.callMeta(),
                site.calleeFn(),
                site.targetThisClassId(),
                module,
                ownerMethodId,
                nextVarId);
    }

    static ResolvedCallSite tryResolveCallSite(
            HirExpr cur,
            int ownerMethodId,
            int currentFnId,
            HirModule module,
            Map<Integer, HirFunction> inlineableFns,
            Map<Integer, HirFunction> inlineableMethods,
            Map<Integer, StaticMethodInlineInfo> inlineableStaticMethods,
            Map<String, HirFunction> crossModule,
            Set<String> defInitTopFns) {
        if (!(cur instanceof HirExpr.Call call)) {
            return null;
        }
        return switch (call.target()) {
            case HirCallTarget.DirectBabble db -> {
                HirFunction calleeFn;
                if (db.externalTarget() != null) {
                    calleeFn = crossModule.get(db.externalTarget().canonicalKey());
                } else {
                    int targetId = db.targetFunctionId();
                    if (targetId == currentFnId) {
                        yield null;
                    }
                    calleeFn = inlineableFns.get(targetId);
                }
                if (calleeFn == null
                        || call.args().size() != calleeFn.params().size()
                        || (db.binding() != null && !db.binding().isIdentityPositional())
                        || !canInlineReturnKind(calleeFn, call.meta())) {
                    yield null;
                }
                boolean keepCallee = !isDefinitelyDefinedPureCallee(call.receiver(), defInitTopFns);
                yield new ResolvedCallSite(
                        call,
                        call.receiver(),
                        keepCallee,
                        null,
                        null,
                        null,
                        call.argExprs(),
                        call.meta(),
                        calleeFn,
                        calleeFn.ownerClassId());
            }
            case HirCallTarget.DirectStaticMethod ds -> {
                HirFunction calleeFn = null;
                int targetThisClassId = -1;
                if (ds.externalTarget() != null) {
                    calleeFn = crossModule.get(ds.externalTarget().canonicalKey());
                } else {
                    int targetId = ds.targetFunctionId();
                    if (targetId == currentFnId) {
                        yield null;
                    }
                    StaticMethodInlineInfo info = inlineableStaticMethods.get(targetId);
                    if (info != null
                            && isStaticMethodDefinitelyDefinedForInline(
                                    module,
                                    info.staticBlock(),
                                    info.memberName(),
                                    ownerMethodId,
                                    currentFnId,
                                    info.ownerId(),
                                    info.thisClassId())) {
                        calleeFn = info.fn();
                        targetThisClassId = info.thisClassId();
                    }
                }
                if (calleeFn == null
                        || call.args().size() != calleeFn.params().size()
                        || (ds.binding() != null && !ds.binding().isIdentityPositional())
                        || !canInlineReturnKind(calleeFn, call.meta())) {
                    yield null;
                }
                yield new ResolvedCallSite(
                        call,
                        null,
                        false,
                        call.receiver(),
                        null,
                        null,
                        call.argExprs(),
                        call.meta(),
                        calleeFn,
                        targetThisClassId);
            }
            case HirCallTarget.DirectThisMethod dt -> {
                HirFunction calleeFn = null;
                HirClass ownerCls = null;
                if (dt.externalClassJvmName() == null) {
                    int targetId = dt.targetFunctionId();
                    if (targetId == currentFnId) {
                        yield null;
                    }
                    HirClass candidateCls = module.clazz(dt.classId());
                    if (candidateCls != null
                            && isMethodDefinitelyDefinedForInline(
                                    module, candidateCls, dt.memberName(), ownerMethodId)) {
                        calleeFn = inlineableMethods.get(targetId);
                        ownerCls = candidateCls;
                    }
                } else if (!crossModule.isEmpty() && dt.classTypeId() != null) {
                    String key =
                            METHOD_KEY_PREFIX
                                    + dt.classTypeId()
                                    + "#"
                                    + dt.memberName()
                                    + (dt.overloadAltIndex() >= 0
                                            ? "$" + dt.overloadAltIndex()
                                            : "");
                    calleeFn = crossModule.get(key);
                }
                if (calleeFn == null
                        || call.args().size() != calleeFn.params().size()
                        || (dt.binding() != null && !dt.binding().isIdentityPositional())
                        || !canInlineReturnKind(calleeFn, call.meta())) {
                    yield null;
                }
                List<HirExpr> posArgs = extractPositionalArgs(call.args());
                if (posArgs == null) {
                    yield null;
                }
                yield new ResolvedCallSite(
                        call,
                        null,
                        false,
                        call.receiver(),
                        dt.receiverText(),
                        ownerCls,
                        posArgs,
                        call.meta(),
                        calleeFn,
                        calleeFn.ownerClassId());
            }
            case HirCallTarget.Dynamic dt -> {
                if (!crossModule.isEmpty()
                        && call.receiver() instanceof HirExpr.FieldGet fg
                        && fg.target() instanceof HirFieldTarget.ModuleExport exp
                        && (exp.target().moduleKey() != null
                                || exp.target().moduleName() != null)) {
                    String keyPrefix =
                            exp.target().moduleKey() != null
                                    ? exp.target().moduleKey()
                                    : exp.target().moduleName();
                    HirFunction calleeFn = crossModule.get(keyPrefix + "#" + exp.target().name());
                    if (calleeFn == null
                            || call.args().size() != calleeFn.params().size()
                            || (dt.binding() != null && !dt.binding().isIdentityPositional())
                            || !canInlineReturnKind(calleeFn, call.meta())) {
                        yield null;
                    }
                    List<HirExpr> posArgs = extractPositionalArgs(call.args());
                    if (posArgs == null) {
                        yield null;
                    }
                    boolean keepCallee = !isDefinitelyDefinedPureCallee(fg, defInitTopFns);
                    yield new ResolvedCallSite(
                            call,
                            fg,
                            keepCallee,
                            null,
                            null,
                            null,
                            posArgs,
                            call.meta(),
                            calleeFn,
                            calleeFn.ownerClassId());
                }
                yield null;
            }
            default -> null;
        };
    }

    private static List<HirExpr> extractPositionalArgs(List<HirCallArg> callArgs) {
        List<HirExpr> posArgs = new ArrayList<>(callArgs.size());
        for (HirCallArg a : callArgs) {
            if (a.name() != null) {
                return null;
            }
            posArgs.add(a.value());
        }
        return posArgs;
    }

    private static boolean canInlineReturnKind(HirFunction calleeFn, ExprMeta callMeta) {
        if (callMeta.checkedType() != null) {
            return false;
        }
        HirExpr lastRaw = calleeFn.body().get(calleeFn.body().size() - 1);
        HirExpr lastExpr = (lastRaw instanceof HirExpr.Return r) ? r.value() : lastRaw;
        if (calleeFn.returnKind() != callMeta.kind() && callMeta.kind().isPrimitive()) {
            return false;
        }
        return lastExpr.meta().kind() == calleeFn.returnKind() || calleeFn.bodyWideningRank() >= 0;
    }

    private static HirExpr performInline(
            HirExpr calleeExpr,
            boolean keepCallee,
            HirExpr receiverExpr,
            String receiverText,
            HirClass receiverCls,
            List<HirExpr> args,
            ExprMeta callMeta,
            HirFunction calleeFn,
            int targetThisClassId,
            HirModule module,
            int ownerMethodId,
            int[] nextVarId) {
        Set<Integer> assignedInCallee = new HashSet<>();
        for (HirExpr s : calleeFn.body()) {
            InlineSubstHelper.collectAssignedVars(s, assignedInCallee);
        }
        Set<Integer> assignedInCallArgs = new HashSet<>();
        for (HirExpr a : args) {
            InlineSubstHelper.collectAssignedVars(a, assignedInCallArgs);
        }
        // BIP048-D7: a parameter read inside literally (...) is bound to a fresh local, never
        // replaced by its argument there.
        Set<Integer> readInLiterally = new HashSet<>();
        for (HirExpr s : calleeFn.body()) {
            InlineSubstHelper.collectVarReadsInLiterally(s, false, readInLiterally);
        }

        List<HirVar> blockDeclared = new ArrayList<>();
        List<HirExpr> stmts = new ArrayList<>();

        if (keepCallee && calleeExpr != null) {
            stmts.add(calleeExpr);
        }

        // Bind or substitute `this` for method inlining.
        HirExpr thisSubst = null;
        if (receiverExpr != null) {
            HirExpr unwrappedRecv = HirRewriter.unwrapTransparent(receiverExpr);
            if (unwrappedRecv instanceof HirExpr.ThisRef) {
                thisSubst = unwrappedRecv;
            } else if (unwrappedRecv instanceof HirExpr.NameRead nr
                    && nr.finalBinding()
                    && nr.definitelyDefined()) {
                thisSubst = nr;
            } else if (unwrappedRecv instanceof HirExpr.VarRead vr
                    && !vr.var().cell()
                    && (!vr.var().mayBeUndefined() || vr.var().definitelyDefined())
                    && !assignedInCallArgs.contains(vr.var().id())
                    && !assignedInCallee.contains(vr.var().id())) {
                thisSubst = vr;
            } else if (calleeFn.effects().isPure()
                    && unwrappedRecv instanceof HirExpr.FieldGet g
                    && g.target() instanceof HirFieldTarget.ThisField tf
                    && g.meta().checkedType() == null
                    && tf.immutableField()
                    && tf.definitelyDefined()
                    && InlineSubstHelper.isSafeDirectFieldReceiver(
                            g.receiver(), assignedInCallArgs, assignedInCallee)
                    && InlineSubstHelper.countThisUsesOutsideLoops(
                                    calleeFn.body(), targetThisClassId)
                            <= 1) {
                thisSubst = g;
            } else {
                HirVar freshThis =
                        new HirVar(
                                        nextVarId[0]++,
                                        "$this",
                                        VariableKind.DEFINITION,
                                        ownerMethodId,
                                        PrimitiveKind.NONE,
                                        false,
                                        true,
                                        false,
                                        true)
                                .withNonNullSlot(
                                        org.babblelang.opt.HirEffectAnalysis.isNonNull(
                                                receiverExpr));
                blockDeclared.add(freshThis);
                ExprMeta defMeta =
                        new ExprMeta(
                                receiverExpr.meta().line(),
                                PrimitiveKind.NONE,
                                -1,
                                null,
                                receiverExpr.meta().effects(),
                                receiverExpr.meta().deeplyImmutable(),
                                false,
                                receiverExpr.meta().frozen(),
                                receiverExpr.meta().unique(),
                                null,
                                receiverExpr.meta().valueIdentity(),
                                receiverExpr.meta().nonNull());
                stmts.add(
                        new HirExpr.Def(
                                "$this",
                                new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1),
                                freshThis,
                                receiverExpr,
                                defMeta));
                thisSubst =
                        new HirExpr.VarRead(
                                freshThis,
                                ExprMeta.of(
                                                receiverExpr.meta().line(),
                                                PrimitiveKind.NONE,
                                                receiverExpr.meta().deeplyImmutable(),
                                                false)
                                        .withFrozen(receiverExpr.meta().frozen())
                                        .withValueIdentity(receiverExpr.meta().valueIdentity())
                                        .withNonNull(receiverExpr.meta().nonNull()));
            }
        }

        // Decide which parameters can be substituted directly (Const, read-only VarRead, single-use
        // immutable field, single-use unconditional pure primitive expr, or borrow FunctionRef).
        Map<Integer, HirExpr> substExprs = new HashMap<>();
        Set<Integer> substParamIds = new HashSet<>();
        for (int i = 0; i < calleeFn.params().size(); i++) {
            HirParam p = calleeFn.params().get(i);
            HirExpr arg = HirRewriter.unwrapTransparent(args.get(i));
            boolean noOpParamWiden =
                    p.wideningRank() < 0
                            || InlineSubstHelper.isNoOpWidening(p.kind(), p.wideningRank());
            boolean noOpArgWiden =
                    arg.meta().wideningRank() < 0
                            || InlineSubstHelper.isNoOpWidening(
                                    arg.meta().kind(), arg.meta().wideningRank());
            if (p.var() != null
                    && !assignedInCallee.contains(p.var().id())
                    && !readInLiterally.contains(p.var().id())
                    && (p.kind().isPrimitive()
                            || !InlineSubstHelper.hasFlowNarrowedPrimitiveRead(
                                    calleeFn.body(), p.var().id()))
                    && noOpParamWiden
                    && noOpArgWiden
                    && arg.meta().kind() == p.kind()) {
                if (arg.meta().checkedType() == null && arg instanceof HirExpr.Const) {
                    substExprs.put(p.var().id(), arg);
                    substParamIds.add(p.var().id());
                } else if (arg.meta().checkedType() == null
                        && arg instanceof HirExpr.VarRead vr
                        && !vr.var().cell()
                        && (!vr.var().mayBeUndefined() || vr.var().definitelyDefined())
                        && !assignedInCallArgs.contains(vr.var().id())) {
                    substExprs.put(p.var().id(), vr);
                    substParamIds.add(p.var().id());
                } else if (arg.meta().checkedType() == null
                        && arg instanceof HirExpr.FieldGet g
                        && g.target() instanceof HirFieldTarget.ThisField tf
                        && tf.immutableField()
                        && tf.definitelyDefined()
                        && InlineSubstHelper.isSafeDirectFieldReceiver(
                                g.receiver(), assignedInCallArgs, assignedInCallee)
                        && InlineSubstHelper.countParamUsesOutsideLoops(
                                        calleeFn.body(), p.var().id())
                                <= 1) {
                    substExprs.put(p.var().id(), g);
                    substParamIds.add(p.var().id());
                } else if (p.isBorrow() && arg instanceof HirExpr.FunctionRef fref) {
                    HirFunction lambda = module.function(fref.functionId());
                    if (lambda != null
                            && !lambda.isCompiledClassMethod()
                            && lambda.capturedVars().isEmpty()) {
                        substExprs.put(p.var().id(), fref);
                        substParamIds.add(p.var().id());
                    }
                } else if (InlineSubstHelper.isSafeSingleUsePureArg(
                        calleeFn, p, arg, args, i, assignedInCallArgs, assignedInCallee, module)) {
                    substExprs.put(p.var().id(), arg);
                    substParamIds.add(p.var().id());
                }
            }
        }

        // Alpha-rename remaining declared variables (parameters + body locals) of calleeFn.
        Map<Integer, HirVar> varMap = new HashMap<>();
        for (HirVar v : calleeFn.declaredVars()) {
            if (v.kind() == VariableKind.THIS || v.kind() == VariableKind.RECURSE) {
                continue;
            }
            if (substParamIds.contains(v.id())) {
                continue;
            }
            HirVar fresh =
                    new HirVar(
                                    nextVarId[0]++,
                                    v.name(),
                                    VariableKind.DEFINITION,
                                    ownerMethodId,
                                    v.primitiveKind(),
                                    false,
                                    v.used(),
                                    v.mayBeUndefined(),
                                    v.definitelyDefined(),
                                    v.mutable())
                            .withFlagSet(v.flagSet())
                            .withNonNullSlot(v.nonNullSlot());
            varMap.put(v.id(), fresh);
            blockDeclared.add(fresh);
        }

        // Bind each non-substituted argument expression once into the alpha-renamed parameter
        // variable.
        for (int i = 0; i < calleeFn.params().size(); i++) {
            HirParam p = calleeFn.params().get(i);
            if (substParamIds.contains(p.var().id())) {
                continue;
            }
            HirVar freshParam = varMap.get(p.var().id());
            if (freshParam == null) {
                freshParam =
                        new HirVar(
                                        nextVarId[0]++,
                                        p.name(),
                                        VariableKind.DEFINITION,
                                        ownerMethodId,
                                        p.kind(),
                                        false,
                                        true,
                                        false,
                                        true)
                                .withFlagSet(p.flagSet())
                                .withNonNullSlot(p.var() != null && p.var().nonNullSlot());
                varMap.put(p.var().id(), freshParam);
                blockDeclared.add(freshParam);
            }
            HirExpr arg = args.get(i);
            ExprMeta defMeta =
                    new ExprMeta(
                            arg.meta().line(),
                            freshParam.primitiveKind(),
                            p.wideningRank(),
                            null,
                            arg.meta().effects(),
                            arg.meta().deeplyImmutable(),
                            arg.meta().stringType(),
                            arg.meta().frozen(),
                            arg.meta().unique(),
                            null,
                            arg.meta().valueIdentity(),
                            freshParam.primitiveKind().isPrimitive() || arg.meta().nonNull());
            stmts.add(
                    new HirExpr.Def(
                            p.name(),
                            new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1),
                            freshParam,
                            arg,
                            defMeta));
        }

        // Clone & alpha-rename callee body statements, stamping InlineSite provenance (BIP062-D7).
        String calleeMod = InlineMetaRewriter.calleeModuleOf(calleeFn, module);
        String calleeSym = InlineMetaRewriter.calleeSymbolOf(calleeFn, module);
        int lastIdx = calleeFn.body().size() - 1;
        for (int i = 0; i < calleeFn.body().size(); i++) {
            HirExpr s = calleeFn.body().get(i);
            if (i == lastIdx && s instanceof HirExpr.Return r) {
                s = r.value();
            }
            HirExpr cloned =
                    InlineSubstHelper.alphaRename(
                            s,
                            varMap,
                            substExprs,
                            thisSubst,
                            receiverText,
                            receiverCls,
                            targetThisClassId,
                            module,
                            ownerMethodId,
                            nextVarId);
            stmts.add(
                    InlineMetaRewriter.stamp(
                            cloned, calleeMod, calleeSym, callMeta.span(), callMeta.inlineSite()));
        }

        if (blockDeclared.isEmpty()
                && stmts.size() == 1
                && (calleeFn.bodyWideningRank() < 0
                        || InlineSubstHelper.isNoOpWidening(
                                stmts.get(0).meta().kind(), calleeFn.bodyWideningRank()))
                && (callMeta.wideningRank() < 0
                        || InlineSubstHelper.isNoOpWidening(
                                stmts.get(0).meta().kind(), callMeta.wideningRank()))
                && callMeta.checkedType() == null
                && stmts.get(0).meta().kind() == callMeta.kind()) {
            return stmts.get(0);
        }
        return new HirExpr.Block(
                stmts, false, new String[0], blockDeclared, calleeFn.bodyWideningRank(), callMeta);
    }

    private static boolean isMethodDefinitelyDefinedForInline(
            HirModule module, HirClass cls, String memberName, int callerOwnerId) {
        if (cls.fastRecord()) {
            return true;
        }
        // Inside the class's own constructor body, a method defined later in the body may not be
        // initialized yet.
        if (callerOwnerId == cls.id()) {
            return false;
        }
        // Outside the constructor body, every method is defined once construction returns—unless an
        // earlier constructor statement passed `this` out to a call or captured `this` in a closure
        // before `def memberName` ran (BIP032 round 20).
        for (HirExpr stmt : cls.body()) {
            if (stmt instanceof HirExpr.Def d
                    && d.target().kind() == LoweringTargets.DefKind.MEMBER
                    && memberName.equals(d.name())) {
                return true;
            }
            if (stmt instanceof HirExpr.Def d
                    && d.target().kind() == LoweringTargets.DefKind.MEMBER
                    && (d.value() instanceof HirExpr.FunctionRef
                            || d.value() instanceof HirExpr.MakeOverloadSet)) {
                // Defining a method itself does not run its body during construction unless
                // something else invokes it.
                continue;
            }
            if (mayInvokeWithThis(module, stmt, cls.id())) {
                return false;
            }
        }
        return false;
    }

    private static boolean mayInvokeWithThis(HirModule module, HirExpr expr, int clsId) {
        if (expr == null) {
            return false;
        }
        boolean[] leaked = {false};
        scanThisLeak(module, expr, clsId, new HashSet<>(), leaked);
        return leaked[0];
    }

    private static void scanThisLeak(
            HirModule module, HirExpr expr, int clsId, Set<Integer> visitedFns, boolean[] leaked) {
        if (expr == null || leaked[0]) {
            return;
        }
        if (expr instanceof HirExpr.FunctionRef fr) {
            if (visitedFns.add(fr.functionId())) {
                HirFunction fn = module.function(fr.functionId());
                if (fn != null) {
                    for (HirExpr stmt : fn.body()) {
                        scanThisLeak(module, stmt, clsId, visitedFns, leaked);
                    }
                    for (var p : fn.params()) {
                        scanThisLeak(module, p.defaultValue(), clsId, visitedFns, leaked);
                    }
                }
            }
            return;
        }
        if (expr instanceof HirExpr.FieldGet g
                && g.target() instanceof HirFieldTarget.ThisField
                && g.receiver() instanceof HirExpr.ThisRef tr
                && tr.enclosingClassId() == clsId
                && (g.meta().kind().isPrimitive() || g.meta().stringType())) {
            return;
        }
        if (expr instanceof HirExpr.ThisRef tr && tr.enclosingClassId() == clsId) {
            leaked[0] = true;
            return;
        }
        expr.forEachChild(child -> scanThisLeak(module, child, clsId, visitedFns, leaked));
    }

    private static boolean isStaticMethodDefinitelyDefinedForInline(
            HirModule module,
            HirStaticBlock staticBlock,
            String memberName,
            int callerOwnerId,
            int currentFnId,
            int staticOwnerId,
            int thisClassId) {
        if (staticBlock == null) {
            return false;
        }
        // Inside the class/interface's own body or static block, a static method defined later
        // may not have been initialized yet.
        if (callerOwnerId == staticOwnerId && currentFnId < 0) {
            return false;
        }
        for (HirExpr stmt : staticBlock.body()) {
            HirExpr u = HirRewriter.unwrapTransparent(stmt);
            if (u instanceof HirExpr.Def d
                    && d.target().kind() == LoweringTargets.DefKind.STATIC
                    && memberName.equals(d.name())) {
                return true;
            }
            if (u instanceof HirExpr.Def d && d.target().kind() == LoweringTargets.DefKind.STATIC) {
                HirExpr sv = HirRewriter.unwrapTransparent(d.value());
                if (sv instanceof HirExpr.FunctionRef || sv instanceof HirExpr.MakeOverloadSet) {
                    continue;
                }
            }
            if (mayInvokeWithThis(module, u, thisClassId)) {
                return false;
            }
        }
        return false;
    }

    private static boolean isDefinitelyDefinedPureCallee(
            HirExpr callee, Set<String> defInitTopFns) {
        HirExpr u = HirRewriter.unwrapTransparent(callee);
        if (u instanceof HirExpr.FunctionRef) {
            return true;
        }
        if (u instanceof HirExpr.VarRead v) {
            return !v.var().mayBeUndefined() || v.var().definitelyDefined();
        }
        if (u instanceof HirExpr.NameRead n) {
            return (n.finalBinding() && n.definitelyDefined()) || defInitTopFns.contains(n.name());
        }
        if (u instanceof HirExpr.FieldGet g
                && g.target() instanceof HirFieldTarget.ModuleExport me) {
            return me.target().definitelyInitialized()
                    && isDefinitelyDefinedPureCallee(g.receiver(), defInitTopFns);
        }
        if (u instanceof HirExpr.OverloadSelect s && s.exactSet()) {
            return isDefinitelyDefinedPureCallee(s.set(), defInitTopFns);
        }
        return false;
    }
}
