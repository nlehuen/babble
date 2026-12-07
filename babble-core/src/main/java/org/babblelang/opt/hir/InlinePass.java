package org.babblelang.opt.hir;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.common.ClassShape;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirInterface;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirPattern;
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

    private static final int MAX_INLINES_PER_OWNER = 32;
    private static final int NO_THIS_CLASS_ID = Integer.MIN_VALUE;
    private static final String METHOD_KEY_PREFIX = CrossModuleInlineExporter.METHOD_KEY_PREFIX;

    private record StaticMethodInlineInfo(
            HirFunction fn,
            HirStaticBlock staticBlock,
            int ownerId,
            int thisClassId,
            String memberName) {}

    @Override
    public String name() {
        return "Inline";
    }

    @Override
    public Result run(HirModule module, PassContext context) {
        int[] nextVarId = {module.nextVarId()};
        int[] rewrites = {0};

        Set<String> definitelyInitializedTopFns =
                org.babblelang.opt.HirPurity.findDefinitelyInitializedTopLevelFns(module);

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

        HirModule rewritten =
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
                                        nextVarId,
                                        new int[] {MAX_INLINES_PER_OWNER},
                                        rewrites),
                        null,
                        () -> nextVarId[0]);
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

    public static boolean isCrossModuleInlineCandidate(HirFunction fn, HirModule module) {
        return CrossModuleInlineExporter.isCrossModuleInlineCandidate(fn, module);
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
                || fn.body().isEmpty()) {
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
        int lastIdx = fn.body().size() - 1;
        for (int i = 0; i < fn.body().size(); i++) {
            HirExpr stmt = fn.body().get(i);
            HirExpr check =
                    (i == lastIdx
                                    && stmt instanceof HirExpr.Return r
                                    && r.meta().wideningRank() < 0)
                            ? r.value()
                            : stmt;
            scanCalleeBody(check, fn.id(), allowedThisClassId, maxNodes, nodes, ok);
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
            boolean[] ok) {
        if (expr == null || !ok[0]) return;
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
            case HirExpr.SelfRecurseCall c -> {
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
            case HirExpr.SuperCall c -> {
                ok[0] = false;
                return;
            }
            case HirExpr.ThisRef t -> {
                if (allowedThisClassId == NO_THIS_CLASS_ID
                        || t.enclosingClassId() != allowedThisClassId) {
                    ok[0] = false;
                    return;
                }
            }
            case HirExpr.ThisFieldInit a -> {
                ok[0] = false;
                return;
            }
            case HirExpr.ThisFieldAssign a -> {
                if (allowedThisClassId == NO_THIS_CLASS_ID
                        || allowedThisClassId < 0
                        || a.classId() != allowedThisClassId) {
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
            case HirExpr.DirectBabbleCall c -> {
                if (c.targetFunctionId() == fnId) {
                    ok[0] = false;
                    return;
                }
            }
            case HirExpr.DirectStaticMethodCall c -> {
                if (c.targetFunctionId() == fnId) {
                    ok[0] = false;
                    return;
                }
            }
            case HirExpr.DirectThisMethodCall c -> {
                if (c.targetFunctionId() == fnId) {
                    ok[0] = false;
                    return;
                }
            }
            case HirExpr.JavaMethodCall c -> {
                if (c.target().isStatic() && c.pureStaticReceiver()) {
                    // Pure static Java receivers (e.g. java.lang.Math) emit zero bytecode/Wasm
                    // instructions; do not charge their phantom AST selector chain against the
                    // inline node budget.
                    for (HirExpr arg : c.args()) {
                        scanCalleeBody(arg, fnId, allowedThisClassId, maxNodes, nodes, ok);
                    }
                    return;
                }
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
                    nodes[0] += patternNodeCost(arm.pattern());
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
        HirRewriter.rewriteChildren(
                expr,
                child -> {
                    scanCalleeBody(child, fnId, allowedThisClassId, maxNodes, nodes, ok);
                    return child;
                });
    }

    private List<HirExpr> inlineList(
            List<HirExpr> stmts,
            int ownerMethodId,
            int currentFnId,
            HirModule module,
            Map<Integer, HirFunction> inlineableFns,
            Map<Integer, HirFunction> inlineableMethods,
            Map<Integer, StaticMethodInlineInfo> inlineableStaticMethods,
            Map<String, HirFunction> crossModule,
            Set<String> defInitTopFns,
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
                                nextVarId,
                                budget,
                                rewrites));
    }

    private HirExpr inlineExpr(
            HirExpr expr,
            int ownerMethodId,
            int currentFnId,
            HirModule module,
            Map<Integer, HirFunction> inlineableFns,
            Map<Integer, HirFunction> inlineableMethods,
            Map<Integer, StaticMethodInlineInfo> inlineableStaticMethods,
            Map<String, HirFunction> crossModule,
            Set<String> defInitTopFns,
            int[] nextVarId,
            int[] budget,
            int[] rewrites) {
        if (expr instanceof HirExpr.Literally) {
            return expr; // BIP048-D7: calls inside literally (...) are never inlined
        }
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
                                        nextVarId,
                                        budget,
                                        rewrites));

        if (budget[0] <= 0) {
            return cur;
        }
        if (cur instanceof HirExpr.DirectBabbleCall call) {
            HirFunction calleeFn;
            if (call.externalTarget() != null) {
                calleeFn = crossModule.get(call.externalTarget().canonicalKey());
            } else {
                int targetId = call.targetFunctionId();
                if (targetId == currentFnId) {
                    return cur;
                }
                calleeFn = inlineableFns.get(targetId);
            }
            if (calleeFn == null
                    || call.args().size() != calleeFn.params().size()
                    || (call.binding() != null && !call.binding().isIdentityPositional())
                    || !canInlineReturnKind(calleeFn, call.meta())) {
                return cur;
            }
            budget[0]--;
            rewrites[0]++;
            boolean keepCallee = !isDefinitelyDefinedPureCallee(call.callee(), defInitTopFns);
            return performInline(
                    call.callee(),
                    keepCallee,
                    null,
                    null,
                    null,
                    call.args(),
                    call.meta(),
                    calleeFn,
                    calleeFn.ownerClassId(),
                    module,
                    ownerMethodId,
                    nextVarId);
        }
        if (cur instanceof HirExpr.DirectStaticMethodCall call) {
            HirFunction calleeFn = null;
            int targetThisClassId = -1;
            if (call.externalTarget() != null) {
                calleeFn = crossModule.get(call.externalTarget().canonicalKey());
            } else {
                int targetId = call.targetFunctionId();
                if (targetId == currentFnId) {
                    return cur;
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
                    || (call.binding() != null && !call.binding().isIdentityPositional())
                    || !canInlineReturnKind(calleeFn, call.meta())) {
                return cur;
            }
            budget[0]--;
            rewrites[0]++;
            return performInline(
                    null,
                    false,
                    call.receiver(),
                    null,
                    null,
                    call.args(),
                    call.meta(),
                    calleeFn,
                    targetThisClassId,
                    module,
                    ownerMethodId,
                    nextVarId);
        }
        if (cur instanceof HirExpr.DirectThisMethodCall call) {
            HirFunction calleeFn = null;
            HirClass ownerCls = null;
            if (call.externalClassJvmName() == null) {
                int targetId = call.targetFunctionId();
                if (targetId == currentFnId) {
                    return cur;
                }
                HirClass candidateCls = module.clazz(call.classId());
                if (candidateCls != null
                        && isMethodDefinitelyDefinedForInline(
                                module, candidateCls, call.memberName(), ownerMethodId)) {
                    calleeFn = inlineableMethods.get(targetId);
                    ownerCls = candidateCls;
                }
            } else if (!crossModule.isEmpty() && call.classTypeId() != null) {
                String key =
                        METHOD_KEY_PREFIX
                                + call.classTypeId()
                                + "#"
                                + call.memberName()
                                + (call.overloadAltIndex() >= 0
                                        ? "$" + call.overloadAltIndex()
                                        : "");
                calleeFn = crossModule.get(key);
            }
            if (calleeFn == null
                    || call.args().size() != calleeFn.params().size()
                    || (call.binding() != null && !call.binding().isIdentityPositional())
                    || !canInlineReturnKind(calleeFn, call.meta())) {
                return cur;
            }
            List<HirExpr> posArgs = new ArrayList<>(call.args().size());
            for (HirCallArg a : call.args()) {
                if (a.name() != null) {
                    return cur;
                }
                posArgs.add(a.value());
            }
            budget[0]--;
            rewrites[0]++;
            return performInline(
                    null,
                    false,
                    call.receiver(),
                    call.receiverText(),
                    ownerCls,
                    posArgs,
                    call.meta(),
                    calleeFn,
                    calleeFn.ownerClassId(),
                    module,
                    ownerMethodId,
                    nextVarId);
        }
        if (!crossModule.isEmpty()
                && cur instanceof HirExpr.DynamicCall call
                && call.callee() instanceof HirExpr.ModuleExportGet exp
                && (exp.target().moduleKey() != null || exp.target().moduleName() != null)) {
            String keyPrefix =
                    exp.target().moduleKey() != null
                            ? exp.target().moduleKey()
                            : exp.target().moduleName();
            HirFunction calleeFn = crossModule.get(keyPrefix + "#" + exp.target().name());
            if (calleeFn == null
                    || call.args().size() != calleeFn.params().size()
                    || (call.binding() != null && !call.binding().isIdentityPositional())
                    || !canInlineReturnKind(calleeFn, call.meta())) {
                return cur;
            }
            List<HirExpr> posArgs = new ArrayList<>(call.args().size());
            for (HirCallArg a : call.args()) {
                if (a.name() != null) {
                    return cur;
                }
                posArgs.add(a.value());
            }
            budget[0]--;
            rewrites[0]++;
            boolean keepCallee = !isDefinitelyDefinedPureCallee(exp, defInitTopFns);
            return performInline(
                    exp,
                    keepCallee,
                    null,
                    null,
                    null,
                    posArgs,
                    call.meta(),
                    calleeFn,
                    calleeFn.ownerClassId(),
                    module,
                    ownerMethodId,
                    nextVarId);
        }
        return cur;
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
            collectAssignedVars(s, assignedInCallee);
        }
        Set<Integer> assignedInCallArgs = new HashSet<>();
        for (HirExpr a : args) {
            collectAssignedVars(a, assignedInCallArgs);
        }
        // BIP048-D7: a parameter read inside literally (...) is bound to a fresh local, never
        // replaced by its argument there.
        Set<Integer> readInLiterally = new HashSet<>();
        for (HirExpr s : calleeFn.body()) {
            collectVarReadsInLiterally(s, false, readInLiterally);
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
                                true);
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
                                receiverExpr.meta().valueIdentity());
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
                                        .withValueIdentity(receiverExpr.meta().valueIdentity()));
            }
        }

        // Decide which parameters can be substituted directly (Const, read-only VarRead, or borrow
        // FunctionRef).
        Map<Integer, HirExpr> substExprs = new HashMap<>();
        Set<Integer> substParamIds = new HashSet<>();
        for (int i = 0; i < calleeFn.params().size(); i++) {
            HirParam p = calleeFn.params().get(i);
            HirExpr arg = HirRewriter.unwrapTransparent(args.get(i));
            boolean noOpParamWiden =
                    p.wideningRank() < 0 || isNoOpWidening(p.kind(), p.wideningRank());
            if (p.var() != null
                    && !assignedInCallee.contains(p.var().id())
                    && !readInLiterally.contains(p.var().id())
                    && noOpParamWiden
                    && arg.meta().wideningRank() < 0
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
                        && arg instanceof HirExpr.ThisFieldGet g
                        && g.immutableField()
                        && g.definitelyDefined()
                        && isSafeDirectFieldReceiver(
                                g.receiver(), assignedInCallArgs, assignedInCallee)
                        && countParamUsesOutsideLoops(calleeFn.body(), p.var().id()) <= 1) {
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
                            v.mutable());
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
                                true);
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
                            arg.meta().valueIdentity());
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
                    alphaRename(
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
                && calleeFn.bodyWideningRank() < 0
                && callMeta.wideningRank() < 0
                && callMeta.checkedType() == null
                && stmts.get(0).meta().kind() == callMeta.kind()) {
            return stmts.get(0);
        }
        return new HirExpr.Block(
                stmts, false, new String[0], blockDeclared, calleeFn.bodyWideningRank(), callMeta);
    }

    private static boolean isSafeDirectFieldReceiver(
            HirExpr receiver, Set<Integer> assignedInCallArgs, Set<Integer> assignedInCallee) {
        HirExpr u = HirRewriter.unwrapTransparent(receiver);
        if (u instanceof HirExpr.ThisRef) {
            return true;
        }
        return u instanceof HirExpr.VarRead vr
                && !vr.var().cell()
                && (!vr.var().mayBeUndefined() || vr.var().definitelyDefined())
                && !assignedInCallArgs.contains(vr.var().id())
                && !assignedInCallee.contains(vr.var().id());
    }

    /**
     * Counts reads of {@code varId} in {@code stmts}, returning {@code 2} immediately if any read
     * occurs inside a loop ({@code while}/{@code for}) or more than once.
     */
    private static int countParamUsesOutsideLoops(List<HirExpr> stmts, int varId) {
        int[] count = {0};
        for (HirExpr s : stmts) {
            countParamUses(s, varId, false, count);
            if (count[0] > 1) {
                return 2;
            }
        }
        return count[0];
    }

    private static void countParamUses(HirExpr expr, int varId, boolean inLoop, int[] count) {
        if (expr == null || count[0] > 1) {
            return;
        }
        if (expr instanceof HirExpr.VarRead vr && vr.var().id() == varId) {
            count[0] = inLoop ? 2 : count[0] + 1;
            return;
        }
        boolean childInLoop =
                inLoop || expr instanceof HirExpr.While || expr instanceof HirExpr.For;
        HirRewriter.rewriteChildren(
                expr,
                child -> {
                    countParamUses(child, varId, childInLoop, count);
                    return child;
                });
    }

    private static boolean isNoOpWidening(PrimitiveKind kind, int rank) {
        return rank >= 1 && kind.numericRank() == rank;
    }

    private static void collectVarReadsInLiterally(
            HirExpr expr, boolean inLiterally, Set<Integer> out) {
        if (expr == null) {
            return;
        }
        if (inLiterally && expr instanceof HirExpr.VarRead vr) {
            out.add(vr.var().id());
        }
        boolean childIn = inLiterally || expr instanceof HirExpr.Literally;
        HirRewriter.rewriteChildren(
                expr,
                child -> {
                    collectVarReadsInLiterally(child, childIn, out);
                    return child;
                });
    }

    private static void collectAssignedVars(HirExpr expr, Set<Integer> out) {
        if (expr == null) return;
        if (expr instanceof HirExpr.VarAssign a) {
            out.add(a.var().id());
        }
        HirRewriter.rewriteChildren(
                expr,
                child -> {
                    collectAssignedVars(child, out);
                    return child;
                });
    }

    private static HirExpr alphaRename(
            HirExpr expr,
            Map<Integer, HirVar> varMap,
            Map<Integer, HirExpr> substExprs,
            HirExpr thisSubst,
            String receiverText,
            HirClass receiverCls,
            int calleeOwnerClsId,
            HirModule module,
            int ownerMethodId,
            int[] nextVarId) {
        if (expr == null) {
            return null;
        }
        return switch (expr) {
            case HirExpr.ThisRef t -> {
                if (thisSubst != null && t.enclosingClassId() == calleeOwnerClsId) {
                    yield thisSubst;
                }
                yield t;
            }
            case HirExpr.ThisFieldGet g -> {
                HirExpr nr =
                        alphaRename(
                                g.receiver(),
                                varMap,
                                substExprs,
                                thisSubst,
                                receiverText,
                                receiverCls,
                                calleeOwnerClsId,
                                module,
                                ownerMethodId,
                                nextVarId);
                if (thisSubst != null
                        && g.receiver() instanceof HirExpr.ThisRef tr
                        && tr.enclosingClassId() == calleeOwnerClsId) {
                    if (g.externalClassJvmName() != null) {
                        String rt = receiverText != null ? receiverText : g.receiverText();
                        yield new HirExpr.ThisFieldGet(
                                nr,
                                rt,
                                -1,
                                g.externalClassJvmName(),
                                g.memberIndex(),
                                g.memberName(),
                                g.fieldKind(),
                                g.immutableField(),
                                g.definitelyDefined(),
                                g.meta());
                    }
                    if (receiverCls != null
                            && g.classId() == receiverCls.id()
                            && g.memberIndex() >= 0) {
                        PrimitiveKind fk = receiverCls.memberKinds()[g.memberIndex()];
                        boolean isImm =
                                receiverCls.shape().isValue()
                                        || !receiverCls.shape().isMutable(g.memberIndex());
                        boolean isDef =
                                (receiverCls.shape().isHeaderParameterMember(g.memberIndex())
                                                || (isImm && receiverCls.allDefFieldsFinalSafe()))
                                        && (receiverCls.allDefFieldsFinalSafe()
                                                || g.memberIndex()
                                                        >= receiverCls.primDefBits().length
                                                || receiverCls.primDefBits()[g.memberIndex()] < 0);
                        String rt = receiverText != null ? receiverText : g.receiverText();
                        yield new HirExpr.ThisFieldGet(
                                nr,
                                rt,
                                g.classId(),
                                null,
                                g.memberIndex(),
                                g.memberName(),
                                fk,
                                isImm,
                                isDef,
                                g.meta());
                    }
                }
                yield nr == g.receiver()
                        ? g
                        : new HirExpr.ThisFieldGet(
                                nr,
                                g.receiverText(),
                                g.classId(),
                                g.externalClassJvmName(),
                                g.memberIndex(),
                                g.memberName(),
                                g.fieldKind(),
                                g.immutableField(),
                                g.definitelyDefined(),
                                g.meta());
            }
            case HirExpr.VarRead v -> {
                HirExpr subst = substExprs.get(v.var().id());
                if (subst != null) {
                    if (v.meta().wideningRank() >= 0) {
                        if (subst instanceof HirExpr.Const c) {
                            yield new HirExpr.Const(
                                    c.value(), c.meta().withWideningRank(v.meta().wideningRank()));
                        }
                        if (subst instanceof HirExpr.VarRead vr) {
                            yield new HirExpr.VarRead(
                                    vr.var(), vr.meta().withWideningRank(v.meta().wideningRank()));
                        }
                    }
                    yield subst;
                }
                HirVar mapped = varMap.get(v.var().id());
                yield mapped == null ? v : new HirExpr.VarRead(mapped, v.meta());
            }
            case HirExpr.Move m -> {
                HirExpr no =
                        alphaRename(
                                m.operand(),
                                varMap,
                                substExprs,
                                thisSubst,
                                receiverText,
                                receiverCls,
                                calleeOwnerClsId,
                                module,
                                ownerMethodId,
                                nextVarId);
                HirVar mv =
                        no instanceof HirExpr.VarRead vr
                                ? vr.var()
                                : (m.var() != null
                                        ? varMap.getOrDefault(m.var().id(), m.var())
                                        : null);
                yield new HirExpr.Move(mv, no, m.meta());
            }
            case HirExpr.DynamicCall dc -> {
                HirExpr nc =
                        alphaRename(
                                dc.callee(),
                                varMap,
                                substExprs,
                                thisSubst,
                                receiverText,
                                receiverCls,
                                calleeOwnerClsId,
                                module,
                                ownerMethodId,
                                nextVarId);
                List<HirCallArg> na =
                        HirRewriter.rewriteCallArgs(
                                dc.args(),
                                c ->
                                        alphaRename(
                                                c,
                                                varMap,
                                                substExprs,
                                                thisSubst,
                                                receiverText,
                                                receiverCls,
                                                calleeOwnerClsId,
                                                module,
                                                ownerMethodId,
                                                nextVarId));
                // borrow-lambda devirtualization: DynamicCall(FunctionRef(lambda), args) ->
                // DirectBabbleCall!
                if (nc instanceof HirExpr.FunctionRef fref
                        && dc.meta().checkedType() == null
                        && (dc.binding() == null || dc.binding().isIdentityPositional())) {
                    HirFunction lambda = module.function(fref.functionId());
                    if (lambda != null
                            && !lambda.isCompiledClassMethod()
                            && lambda.effectiveRestIndex() < 0
                            && lambda.params().size() == na.size()
                            && allPositionalArgs(na)
                            && (lambda.hasSpec() || lambda.isSpread())) {
                        List<HirExpr> posArgs = new ArrayList<>(na.size());
                        for (HirCallArg a : na) {
                            posArgs.add(a.value());
                        }
                        yield new HirExpr.DirectBabbleCall(
                                fref, fref.functionId(), posArgs, dc.binding(), dc.meta());
                    }
                }
                yield (nc == dc.callee() && na == dc.args())
                        ? dc
                        : new HirExpr.DynamicCall(
                                nc,
                                na,
                                dc.binding(),
                                dc.babbleSig(),
                                dc.callSite(),
                                dc.constructorIndex(),
                                dc.meta());
            }
            case HirExpr.Def d -> {
                HirVar mapped = d.var() != null ? varMap.get(d.var().id()) : null;
                HirExpr nv =
                        alphaRename(
                                d.value(),
                                varMap,
                                substExprs,
                                thisSubst,
                                receiverText,
                                receiverCls,
                                calleeOwnerClsId,
                                module,
                                ownerMethodId,
                                nextVarId);
                yield (mapped == null && nv == d.value())
                        ? d
                        : new HirExpr.Def(
                                d.name(),
                                d.target(),
                                mapped != null ? mapped : d.var(),
                                nv,
                                d.meta());
            }
            case HirExpr.VarAssign a -> {
                HirVar mapped = varMap.get(a.var().id());
                HirExpr nv =
                        alphaRename(
                                a.value(),
                                varMap,
                                substExprs,
                                thisSubst,
                                receiverText,
                                receiverCls,
                                calleeOwnerClsId,
                                module,
                                ownerMethodId,
                                nextVarId);
                yield (mapped == null && nv == a.value())
                        ? a
                        : new HirExpr.VarAssign(
                                mapped != null ? mapped : a.var(),
                                a.operator(),
                                nv,
                                a.targetText(),
                                a.valueText(),
                                a.meta());
            }
            case HirExpr.Block b -> {
                Map<Integer, HirVar> innerMap = new HashMap<>(varMap);
                List<HirVar> freshDecls = new ArrayList<>(b.declaredVars().size());
                for (HirVar dv : b.declaredVars()) {
                    HirVar fresh = dv.withIdAndOwner(nextVarId[0]++, ownerMethodId);
                    innerMap.put(dv.id(), fresh);
                    freshDecls.add(fresh);
                }
                List<HirExpr> ns = new ArrayList<>(b.statements().size());
                for (HirExpr s : b.statements()) {
                    ns.add(
                            alphaRename(
                                    s,
                                    innerMap,
                                    substExprs,
                                    thisSubst,
                                    receiverText,
                                    receiverCls,
                                    calleeOwnerClsId,
                                    module,
                                    ownerMethodId,
                                    nextVarId));
                }
                yield new HirExpr.Block(
                        ns,
                        b.opensNamespaceScope(),
                        b.declaredNames(),
                        freshDecls,
                        b.innerWideningRank(),
                        b.meta());
            }
            case HirExpr.For f -> {
                HirExpr ni =
                        f.iterable() != null
                                ? alphaRename(
                                        f.iterable(),
                                        varMap,
                                        substExprs,
                                        thisSubst,
                                        receiverText,
                                        receiverCls,
                                        calleeOwnerClsId,
                                        module,
                                        ownerMethodId,
                                        nextVarId)
                                : null;
                HirExpr.CountedRangeLoop cr = f.countedRange();
                if (cr != null) {
                    cr =
                            new HirExpr.CountedRangeLoop(
                                    alphaRename(
                                            cr.start(),
                                            varMap,
                                            substExprs,
                                            thisSubst,
                                            receiverText,
                                            receiverCls,
                                            calleeOwnerClsId,
                                            module,
                                            ownerMethodId,
                                            nextVarId),
                                    alphaRename(
                                            cr.end(),
                                            varMap,
                                            substExprs,
                                            thisSubst,
                                            receiverText,
                                            receiverCls,
                                            calleeOwnerClsId,
                                            module,
                                            ownerMethodId,
                                            nextVarId),
                                    cr.step() != null
                                            ? alphaRename(
                                                    cr.step(),
                                                    varMap,
                                                    substExprs,
                                                    thisSubst,
                                                    receiverText,
                                                    receiverCls,
                                                    calleeOwnerClsId,
                                                    module,
                                                    ownerMethodId,
                                                    nextVarId)
                                            : null,
                                    cr.inclusive(),
                                    cr.descending(),
                                    cr.elemKind());
                }
                Map<Integer, HirVar> innerMap = new HashMap<>(varMap);
                HirVar freshLoop =
                        f.loopVar() != null
                                ? f.loopVar().withIdAndOwner(nextVarId[0]++, ownerMethodId)
                                : null;
                if (freshLoop != null) {
                    innerMap.put(f.loopVar().id(), freshLoop);
                }
                List<HirVar> freshDecls = new ArrayList<>(f.bodyDeclaredVars().size());
                for (HirVar dv : f.bodyDeclaredVars()) {
                    HirVar fresh =
                            innerMap.computeIfAbsent(
                                    dv.id(), k -> dv.withIdAndOwner(nextVarId[0]++, ownerMethodId));
                    freshDecls.add(fresh);
                }
                List<HirExpr> nb = new ArrayList<>(f.body().size());
                for (HirExpr s : f.body()) {
                    nb.add(
                            alphaRename(
                                    s,
                                    innerMap,
                                    substExprs,
                                    thisSubst,
                                    receiverText,
                                    receiverCls,
                                    calleeOwnerClsId,
                                    module,
                                    ownerMethodId,
                                    nextVarId));
                }
                yield new HirExpr.For(
                        ni,
                        f.target(),
                        freshLoop,
                        freshDecls,
                        nb,
                        f.bodyWideningRank(),
                        f.elemSamTarget(),
                        cr,
                        f.meta());
            }
            case HirExpr.Match m -> {
                HirExpr ns =
                        alphaRename(
                                m.scrutinee(),
                                varMap,
                                substExprs,
                                thisSubst,
                                receiverText,
                                receiverCls,
                                calleeOwnerClsId,
                                module,
                                ownerMethodId,
                                nextVarId);
                HirVar freshScrut =
                        m.scrutineeVar() != null
                                ? m.scrutineeVar().withIdAndOwner(nextVarId[0]++, ownerMethodId)
                                : null;
                List<HirExpr.MatchArm> narms = new ArrayList<>(m.arms().size());
                for (HirExpr.MatchArm arm : m.arms()) {
                    Map<Integer, HirVar> armMap = new HashMap<>(varMap);
                    List<HirVar> freshBound = new ArrayList<>(arm.boundVars().size());
                    for (HirVar bv : arm.boundVars()) {
                        HirVar fb = bv.withIdAndOwner(nextVarId[0]++, ownerMethodId);
                        armMap.put(bv.id(), fb);
                        freshBound.add(fb);
                    }
                    HirPattern np =
                            alphaRenamePattern(
                                    arm.pattern(),
                                    armMap,
                                    substExprs,
                                    thisSubst,
                                    receiverText,
                                    receiverCls,
                                    calleeOwnerClsId,
                                    module,
                                    ownerMethodId,
                                    nextVarId);
                    HirExpr ng =
                            arm.guard() != null
                                    ? alphaRename(
                                            arm.guard(),
                                            armMap,
                                            substExprs,
                                            thisSubst,
                                            receiverText,
                                            receiverCls,
                                            calleeOwnerClsId,
                                            module,
                                            ownerMethodId,
                                            nextVarId)
                                    : null;
                    HirExpr nb =
                            alphaRename(
                                    arm.body(),
                                    armMap,
                                    substExprs,
                                    thisSubst,
                                    receiverText,
                                    receiverCls,
                                    calleeOwnerClsId,
                                    module,
                                    ownerMethodId,
                                    nextVarId);
                    narms.add(
                            new HirExpr.MatchArm(
                                    np, freshBound, ng, nb, arm.bodyWideningRank(), arm.line()));
                }
                HirExpr.MatchElse ne = null;
                if (m.elseArm() != null) {
                    Map<Integer, HirVar> elseMap = new HashMap<>(varMap);
                    HirVar freshElse =
                            m.elseArm().var() != null
                                    ? m.elseArm()
                                            .var()
                                            .withIdAndOwner(nextVarId[0]++, ownerMethodId)
                                    : null;
                    if (freshElse != null) {
                        elseMap.put(m.elseArm().var().id(), freshElse);
                    }
                    HirExpr neb =
                            alphaRename(
                                    m.elseArm().body(),
                                    elseMap,
                                    substExprs,
                                    thisSubst,
                                    receiverText,
                                    receiverCls,
                                    calleeOwnerClsId,
                                    module,
                                    ownerMethodId,
                                    nextVarId);
                    ne =
                            new HirExpr.MatchElse(
                                    freshElse,
                                    neb,
                                    m.elseArm().bodyWideningRank(),
                                    m.elseArm().line());
                }
                yield new HirExpr.Match(ns, freshScrut, narms, ne, m.exhaustive(), m.meta());
            }
            default ->
                    HirRewriter.rewriteChildren(
                            expr,
                            child ->
                                    alphaRename(
                                            child,
                                            varMap,
                                            substExprs,
                                            thisSubst,
                                            receiverText,
                                            receiverCls,
                                            calleeOwnerClsId,
                                            module,
                                            ownerMethodId,
                                            nextVarId));
        };
    }

    private static HirPattern alphaRenamePattern(
            HirPattern pat,
            Map<Integer, HirVar> varMap,
            Map<Integer, HirExpr> substExprs,
            HirExpr thisSubst,
            String receiverText,
            HirClass receiverCls,
            int calleeOwnerClsId,
            HirModule module,
            int ownerMethodId,
            int[] nextVarId) {
        if (pat == null) {
            return null;
        }
        return switch (pat) {
            case HirPattern.Const c -> c;
            case HirPattern.BabbleEnumConst e -> e;
            case HirPattern.Wildcard w -> w;
            case HirPattern.TypeTest t -> t;
            case HirPattern.ValueExpr v ->
                    new HirPattern.ValueExpr(
                            alphaRename(
                                    v.expr(),
                                    varMap,
                                    substExprs,
                                    thisSubst,
                                    receiverText,
                                    receiverCls,
                                    calleeOwnerClsId,
                                    module,
                                    ownerMethodId,
                                    nextVarId),
                            v.line());
            case HirPattern.Bind b -> {
                HirVar mapped = varMap.getOrDefault(b.var().id(), b.var());
                HirPattern ni =
                        alphaRenamePattern(
                                b.inner(),
                                varMap,
                                substExprs,
                                thisSubst,
                                receiverText,
                                receiverCls,
                                calleeOwnerClsId,
                                module,
                                ownerMethodId,
                                nextVarId);
                yield new HirPattern.Bind(mapped, ni, b.line());
            }
            case HirPattern.Or o -> {
                List<HirPattern> nalts = new ArrayList<>(o.alternatives().size());
                for (HirPattern a : o.alternatives()) {
                    nalts.add(
                            alphaRenamePattern(
                                    a,
                                    varMap,
                                    substExprs,
                                    thisSubst,
                                    receiverText,
                                    receiverCls,
                                    calleeOwnerClsId,
                                    module,
                                    ownerMethodId,
                                    nextVarId));
                }
                yield new HirPattern.Or(nalts, o.line());
            }
            case HirPattern.Relational r ->
                    new HirPattern.Relational(
                            r.op(),
                            alphaRename(
                                    r.rhs(),
                                    varMap,
                                    substExprs,
                                    thisSubst,
                                    receiverText,
                                    receiverCls,
                                    calleeOwnerClsId,
                                    module,
                                    ownerMethodId,
                                    nextVarId),
                            r.scrutineeKind(),
                            r.line());
            case HirPattern.RangeTest r ->
                    new HirPattern.RangeTest(
                            alphaRename(
                                    r.lo(),
                                    varMap,
                                    substExprs,
                                    thisSubst,
                                    receiverText,
                                    receiverCls,
                                    calleeOwnerClsId,
                                    module,
                                    ownerMethodId,
                                    nextVarId),
                            alphaRename(
                                    r.hi(),
                                    varMap,
                                    substExprs,
                                    thisSubst,
                                    receiverText,
                                    receiverCls,
                                    calleeOwnerClsId,
                                    module,
                                    ownerMethodId,
                                    nextVarId),
                            r.step() != null
                                    ? alphaRename(
                                            r.step(),
                                            varMap,
                                            substExprs,
                                            thisSubst,
                                            receiverText,
                                            receiverCls,
                                            calleeOwnerClsId,
                                            module,
                                            ownerMethodId,
                                            nextVarId)
                                    : null,
                            r.inclusive(),
                            r.elemKind(),
                            r.stringElement(),
                            r.enumTypeId(),
                            r.line());
            case HirPattern.Membership m ->
                    new HirPattern.Membership(
                            alphaRename(
                                    m.container(),
                                    varMap,
                                    substExprs,
                                    thisSubst,
                                    receiverText,
                                    receiverCls,
                                    calleeOwnerClsId,
                                    module,
                                    ownerMethodId,
                                    nextVarId),
                            m.kind(),
                            m.elemKind(),
                            m.line());
            case HirPattern.RecordDestructure rd -> {
                List<HirPattern> nfps = new ArrayList<>(rd.fieldPatterns().size());
                for (HirPattern fp : rd.fieldPatterns()) {
                    nfps.add(
                            alphaRenamePattern(
                                    fp,
                                    varMap,
                                    substExprs,
                                    thisSubst,
                                    receiverText,
                                    receiverCls,
                                    calleeOwnerClsId,
                                    module,
                                    ownerMethodId,
                                    nextVarId));
                }
                yield new HirPattern.RecordDestructure(
                        rd.typeTest(),
                        rd.isJavaRecord(),
                        rd.babbleClassId(),
                        rd.babbleTypeId(),
                        rd.babbleJvmName(),
                        rd.javaRecordClass(),
                        rd.fieldNames(),
                        rd.babbleMemberIndices(),
                        rd.fieldKinds(),
                        rd.javaAccessors(),
                        nfps,
                        rd.line());
            }
            case HirPattern.SequenceDestructure sd -> {
                List<HirPattern> neps = new ArrayList<>(sd.elemPatterns().size());
                for (HirPattern ep : sd.elemPatterns()) {
                    neps.add(
                            alphaRenamePattern(
                                    ep,
                                    varMap,
                                    substExprs,
                                    thisSubst,
                                    receiverText,
                                    receiverCls,
                                    calleeOwnerClsId,
                                    module,
                                    ownerMethodId,
                                    nextVarId));
                }
                HirVar mappedRest =
                        sd.restVar() != null
                                ? varMap.getOrDefault(sd.restVar().id(), sd.restVar())
                                : null;
                yield new HirPattern.SequenceDestructure(
                        sd.typeTest(),
                        sd.isArray(),
                        sd.isTuple(),
                        sd.arrayClass(),
                        sd.elemKind(),
                        sd.elemKinds(),
                        neps,
                        sd.hasRest(),
                        mappedRest,
                        sd.line());
            }
        };
    }

    private static int patternNodeCost(HirPattern pat) {
        if (pat == null) {
            return 0;
        }
        return switch (pat) {
            case HirPattern.Const ignored -> 1;
            case HirPattern.BabbleEnumConst ignored -> 1;
            case HirPattern.Wildcard ignored -> 0;
            case HirPattern.TypeTest ignored -> 1;
            case HirPattern.ValueExpr ignored -> 1;
            case HirPattern.Bind b -> 1 + patternNodeCost(b.inner());
            case HirPattern.Or o -> {
                int sum = 0;
                for (HirPattern a : o.alternatives()) {
                    sum += patternNodeCost(a);
                }
                yield sum;
            }
            case HirPattern.Relational ignored -> 1;
            case HirPattern.RangeTest ignored -> 2;
            case HirPattern.Membership ignored -> 2;
            case HirPattern.RecordDestructure rd -> {
                int sum = 1;
                for (HirPattern fp : rd.fieldPatterns()) {
                    sum += patternNodeCost(fp);
                }
                yield sum;
            }
            case HirPattern.SequenceDestructure sd -> {
                int sum = 2;
                for (HirPattern ep : sd.elemPatterns()) {
                    sum += patternNodeCost(ep);
                }
                yield sum;
            }
        };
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
        if (expr instanceof HirExpr.ThisFieldGet g
                && g.receiver() instanceof HirExpr.ThisRef tr
                && tr.enclosingClassId() == clsId
                && (g.meta().kind().isPrimitive() || g.meta().stringType())) {
            return;
        }
        if (expr instanceof HirExpr.ThisRef tr && tr.enclosingClassId() == clsId) {
            leaked[0] = true;
            return;
        }
        HirRewriter.rewriteChildren(
                expr,
                child -> {
                    scanThisLeak(module, child, clsId, visitedFns, leaked);
                    return child;
                });
    }

    private static boolean allPositionalArgs(List<HirCallArg> args) {
        for (HirCallArg a : args) {
            if (a.name() != null || a.spread()) {
                return false;
            }
        }
        return true;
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
        if (u instanceof HirExpr.ModuleExportGet g) {
            return g.target().definitelyInitialized()
                    && isDefinitelyDefinedPureCallee(g.receiver(), defInitTopFns);
        }
        if (u instanceof HirExpr.OverloadSelect s && s.exactSet()) {
            return isDefinitelyDefinedPureCallee(s.set(), defInitTopFns);
        }
        return false;
    }
}
