package org.babblelang.opt.hir;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFieldTarget;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.ir.hir.HirMatchers;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirRewriter;

/**
 * {@code -O2} {@code std/func} {@code Seq} pipeline fusion rewriter ({@code BIP051-I3}, {@code
 * BIP042}).
 *
 * <p>Recognizes fluent {@code func.seq(src).<stages>...<terminal>(...)} chains rooted at an
 * imported {@code std/func} module and lowers them directly into a single tight, zero-allocation
 * {@link HirExpr.For} loop calling each lambda via {@link HirCallTarget.DirectBabble}. The
 * immediately following {@link InlinePass} inlines the callbacks and the next {@link
 * PipelineRewritePass} round lifts the resulting loop through {@link HirPipelineLifter} for full
 * {@code BIP042} E-graph algebraic optimization across both JVM and WebAssembly 3.0.
 */
final class HirStdFuncRewriter {

    private static final LoweringTargets.DefTarget LEXICAL_DEF =
            new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1);

    private static final LoweringTargets.JavaCallTarget LIST_ADD = resolveCollectionAdd(List.class);
    private static final LoweringTargets.JavaCallTarget SET_ADD = resolveCollectionAdd(Set.class);

    private static LoweringTargets.JavaCallTarget resolveCollectionAdd(Class<?> iface) {
        try {
            Method m = iface.getMethod("add", Object.class);
            return new LoweringTargets.JavaCallTarget(m, false, false);
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException(e);
        }
    }

    private final HirModule module;
    private final int ownerId;
    private final Set<Integer> stdFuncVarIds;
    private final Set<String> stdFuncNames;
    private final Set<Integer> stdFuncSeqVarIds;
    private final int[] nextVarId;
    private final int[] rewrites;
    private int tempSeq = 0;

    private HirStdFuncRewriter(
            HirModule module,
            int ownerId,
            Set<Integer> stdFuncVarIds,
            Set<String> stdFuncNames,
            Set<Integer> stdFuncSeqVarIds,
            int[] nextVarId,
            int[] rewrites) {
        this.module = module;
        this.ownerId = ownerId;
        this.stdFuncVarIds = stdFuncVarIds;
        this.stdFuncNames = stdFuncNames;
        this.stdFuncSeqVarIds = stdFuncSeqVarIds;
        this.nextVarId = nextVarId;
        this.rewrites = rewrites;
    }

    /**
     * Collects un-reassigned {@code std/func} import bindings across the module's top-level body.
     */
    static ModuleImports scanModuleImports(HirModule module) {
        Set<Integer> varIds = new HashSet<>();
        Set<String> names = new HashSet<>();
        Set<Integer> mutatedVarIds = new HashSet<>();
        Set<String> mutatedNames = new HashSet<>();
        scanStmtsForImports(
                module.topLevelStatements(), varIds, names, mutatedVarIds, mutatedNames);
        varIds.removeAll(mutatedVarIds);
        names.removeAll(mutatedNames);
        return new ModuleImports(varIds, names);
    }

    record ModuleImports(Set<Integer> varIds, Set<String> names) {}

    /**
     * Rewrites qualifying {@code func.seq(...)} pipelines in {@code stmts} into tight {@link
     * HirExpr.For} loops. Fast-skips when no {@code std/func} import is in scope.
     */
    static List<HirExpr> rewriteStatements(
            HirModule module,
            int ownerId,
            List<HirExpr> stmts,
            ModuleImports moduleImports,
            int[] nextVarId,
            int[] rewrites) {
        Set<Integer> localVars = new HashSet<>(moduleImports.varIds());
        Set<String> localNames = new HashSet<>(moduleImports.names());
        Set<Integer> mutatedVars = new HashSet<>();
        Set<String> mutatedNames = new HashSet<>();
        scanStmtsForImports(stmts, localVars, localNames, mutatedVars, mutatedNames);
        localVars.removeAll(mutatedVars);
        localNames.removeAll(mutatedNames);
        if (localVars.isEmpty() && localNames.isEmpty()) {
            return stmts;
        }
        Set<Integer> seqFnVarIds = new HashSet<>();
        scanStmtsForSeqAliases(stmts, localVars, localNames, seqFnVarIds, mutatedVars);
        HirStdFuncRewriter rw =
                new HirStdFuncRewriter(
                        module, ownerId, localVars, localNames, seqFnVarIds, nextVarId, rewrites);
        List<HirExpr> out = null;
        for (int i = 0; i < stmts.size(); i++) {
            HirExpr old = stmts.get(i);
            HirExpr nw = rw.rewriteExpr(old);
            if (nw != old) {
                if (out == null) {
                    out = new ArrayList<>(stmts);
                }
                out.set(i, nw);
            }
        }
        return out != null ? out : stmts;
    }

    private static void scanStmtsForImports(
            List<HirExpr> stmts,
            Set<Integer> varIds,
            Set<String> names,
            Set<Integer> mutatedVars,
            Set<String> mutatedNames) {
        for (HirExpr s : stmts) {
            HirPipelineAnalysis.walkExpr(
                    s,
                    e -> {
                        if (e instanceof HirExpr.Def d && isStdFuncImport(d.value())) {
                            if (d.var() != null && !d.var().mutable()) {
                                varIds.add(d.var().id());
                            } else if (d.var() == null && d.name() != null) {
                                names.add(d.name());
                            }
                        } else if (e instanceof HirExpr.VarAssign va && va.var() != null) {
                            mutatedVars.add(va.var().id());
                        } else if (e instanceof HirExpr.NameAssign na && na.name() != null) {
                            mutatedNames.add(na.name());
                        }
                    });
        }
    }

    private static void scanStmtsForSeqAliases(
            List<HirExpr> stmts,
            Set<Integer> funcVarIds,
            Set<String> funcNames,
            Set<Integer> seqFnVarIds,
            Set<Integer> mutatedVars) {
        for (HirExpr s : stmts) {
            HirPipelineAnalysis.walkExpr(
                    s,
                    e -> {
                        if (e instanceof HirExpr.Def d
                                && d.var() != null
                                && !d.var().mutable()
                                && !mutatedVars.contains(d.var().id())) {
                            HirExpr val = unwrapChain(d.value());
                            HirExpr recv = null;
                            String member = null;
                            if (val instanceof HirExpr.FieldGet fg) {
                                switch (fg.target()) {
                                    case HirFieldTarget.ModuleExport me -> {
                                        recv = unwrapChain(fg.receiver());
                                        member = me.target().name();
                                    }
                                    case HirFieldTarget.DynamicMember dm when !dm.safe() -> {
                                        recv = unwrapChain(fg.receiver());
                                        member = dm.memberName();
                                    }
                                    default -> {}
                                }
                            }
                            if ("seq".equals(member) && recv != null) {
                                if ((recv instanceof HirExpr.VarRead vr
                                                && funcVarIds.contains(vr.var().id()))
                                        || (recv instanceof HirExpr.NameRead nr
                                                && funcNames.contains(nr.name()))) {
                                    seqFnVarIds.add(d.var().id());
                                }
                            }
                        }
                    });
        }
    }

    private static boolean isStdFuncImport(HirExpr value) {
        HirExpr.Call dc = HirMatchers.asDynamicCall(HirRewriter.unwrapTransparent(value));
        if (dc != null
                && dc.receiver() instanceof HirExpr.NameRead nr
                && "import".equals(nr.name())
                && dc.args().size() == 1
                && dc.args().get(0).name() == null
                && !HirMatchers.isSpreadAdapt(dc.args().get(0).value())
                && HirRewriter.unwrapTransparent(dc.args().get(0).value())
                        instanceof HirExpr.Const c
                && "std/func".equals(c.value())) {
            return true;
        }
        return false;
    }

    private HirExpr rewriteExpr(HirExpr expr) {
        if (expr == null || expr instanceof HirExpr.Literally) {
            return expr; // BIP048-D5
        }
        HirExpr fused = tryFuseTerminal(expr);
        if (fused != null) {
            rewrites[0]++;
            return fused;
        }
        return HirRewriter.rewriteChildren(expr, this::rewriteExpr);
    }

    // ---------------------------------------------------------------- chain recognition

    private record MethodCallView(
            HirExpr receiver, String methodName, List<HirExpr> args, ExprMeta meta) {}

    private enum StageKind {
        FILTER,
        MAP,
        DISTINCT,
        TAKE_WHILE,
        TAKE,
        DROP,
        DROP_WHILE
    }

    private record Stage(
            StageKind kind, HirExpr.FunctionRef fnRef, HirFunction fn, HirExpr intArg, int line) {}

    private enum TerminalKind {
        REDUCE,
        FOR_EACH,
        TO_LIST,
        TO_SET,
        COUNT,
        ANY,
        ALL,
        NONE,
        FIRST,
        FIND
    }

    private static HirExpr unwrapChain(HirExpr expr) {
        HirExpr cur = expr;
        while (cur != null) {
            HirExpr next = HirRewriter.unwrapTransparent(cur);
            HirExpr.Annotation na = HirMatchers.asNarrow(next);
            HirExpr.Coerce cv;
            if (na != null) {
                cur = na.operand();
            } else if ((cv = HirMatchers.asConvert(next)) != null
                    && HirMatchers.convert(cv).targetKind() == PrimitiveKind.NONE) {
                cur = cv.operand();
            } else if (next != cur) {
                cur = next;
            } else {
                return cur;
            }
        }
        return null;
    }

    private static HirExpr unwrapCallee(HirExpr expr) {
        HirExpr cur = unwrapChain(expr);
        while (true) {
            if (HirMatchers.isTypeApply(cur)) {
                cur = unwrapChain(((HirExpr.Annotation) cur).operand());
            } else if (cur instanceof HirExpr.OverloadSelect os) {
                cur = unwrapChain(os.set());
            } else {
                return cur;
            }
        }
    }

    private MethodCallView asMethodCall(HirExpr expr) {
        HirExpr u = unwrapChain(expr);
        if (!(u instanceof HirExpr.Call call)) {
            return null;
        }
        if (call.target() instanceof HirCallTarget.DirectThisMethod dt) {
            List<HirExpr> args = extractPositionalArgs(call.args());
            if (args == null) {
                return null;
            }
            return new MethodCallView(call.receiver(), dt.memberName(), args, expr.meta());
        }
        if (call.target() instanceof HirCallTarget.Dynamic) {
            HirExpr callee = unwrapCallee(call.receiver());
            if (callee instanceof HirExpr.FieldGet fg) {
                String name =
                        switch (fg.target()) {
                            case HirFieldTarget.DynamicMember dm when !dm.safe() -> dm.memberName();
                            case HirFieldTarget.ModuleExport me -> me.target().name();
                            default -> null;
                        };
                if (name != null) {
                    List<HirExpr> args = extractPositionalArgs(call.args());
                    if (args != null) {
                        return new MethodCallView(fg.receiver(), name, args, expr.meta());
                    }
                }
            }
        }
        return null;
    }

    private static List<HirExpr> extractPositionalArgs(List<HirCallArg> callArgs) {
        List<HirExpr> out = new ArrayList<>(callArgs.size());
        for (HirCallArg a : callArgs) {
            if (a.name() != null || HirMatchers.isSpreadAdapt(a.value())) {
                return null;
            }
            out.add(a.value());
        }
        return out;
    }

    private HirExpr extractSeqRootSource(HirExpr expr) {
        HirExpr u = unwrapChain(expr);
        if (!(u instanceof HirExpr.Call call)) {
            return null;
        }
        if (call.target() instanceof HirCallTarget.DirectBabble db
                && db.externalTarget() != null
                && db.externalTarget().moduleKey() != null
                && db.externalTarget().moduleKey().startsWith("std:func@")
                && "seq".equals(db.externalTarget().exportName())
                && db.externalTarget().overloadAltIndex() <= 0
                && call.args().size() == 1) {
            return call.argExpr(0);
        }
        if (call.target() instanceof HirCallTarget.Dynamic) {
            HirExpr rawCallee = unwrapChain(call.receiver());
            while (HirMatchers.isTypeApply(rawCallee)) {
                rawCallee = unwrapChain(((HirExpr.Annotation) rawCallee).operand());
            }
            // BIP083-D5: std/func.seq is overloaded (arm #0 = Iterable, arms #1..#8 = array of T).
            // Only fuse the Iterable arm (#0); array overloads cannot lower to JAVA_ITERABLE.
            if (!(rawCallee instanceof HirExpr.OverloadSelect os) || os.index() != 0) {
                return null;
            }
            HirExpr callee = unwrapCallee(os.set());
            if (callee instanceof HirExpr.VarRead vr
                    && stdFuncSeqVarIds.contains(vr.var().id())
                    && call.args().size() == 1
                    && call.args().get(0).name() == null
                    && !HirMatchers.isSpreadAdapt(call.args().get(0).value())) {
                return call.args().get(0).value();
            }
            MethodCallView mv = asMethodCall(u);
            if (mv != null && "seq".equals(mv.methodName()) && mv.args().size() == 1) {
                HirExpr recv = HirRewriter.unwrapTransparent(mv.receiver());
                if (recv instanceof HirExpr.VarRead vr && stdFuncVarIds.contains(vr.var().id())) {
                    return mv.args().get(0);
                }
                if (recv instanceof HirExpr.NameRead nr && stdFuncNames.contains(nr.name())) {
                    return mv.args().get(0);
                }
            }
        }
        return null;
    }

    private HirFunction resolvableLambda(HirExpr expr, int expectedArity) {
        if (!(HirRewriter.unwrapTransparent(expr) instanceof HirExpr.FunctionRef fref)) {
            return null;
        }
        HirFunction fn = module.function(fref.functionId());
        if (fn == null
                || fn.isCompiledClassMethod()
                || fn.effectiveRestIndex() >= 0
                || fn.optionalParamBits() != 0
                || !fn.capturedVars().isEmpty()
                || fn.params().size() != expectedArity
                || !fn.hasSpec()) {
            return null;
        }
        return fn;
    }

    private HirExpr tryFuseTerminal(HirExpr expr) {
        MethodCallView term = asMethodCall(expr);
        if (term == null) {
            return null;
        }
        TerminalKind termKind =
                switch (term.methodName()) {
                    case "reduce", "fold" -> term.args().size() == 2 ? TerminalKind.REDUCE : null;
                    case "forEach" -> term.args().size() == 1 ? TerminalKind.FOR_EACH : null;
                    case "toList" -> term.args().isEmpty() ? TerminalKind.TO_LIST : null;
                    case "toSet" -> term.args().isEmpty() ? TerminalKind.TO_SET : null;
                    case "count" -> term.args().isEmpty() ? TerminalKind.COUNT : null;
                    case "any" -> term.args().size() == 1 ? TerminalKind.ANY : null;
                    case "all" -> term.args().size() == 1 ? TerminalKind.ALL : null;
                    case "none" -> term.args().size() == 1 ? TerminalKind.NONE : null;
                    case "first" -> term.args().isEmpty() ? TerminalKind.FIRST : null;
                    case "find" -> term.args().size() == 1 ? TerminalKind.FIND : null;
                    default -> null;
                };
        if (termKind == null) {
            return null;
        }

        // Validate terminal callback if any
        HirExpr.FunctionRef termFnRef = null;
        HirFunction termFn = null;
        HirExpr initExpr = null;
        switch (termKind) {
            case REDUCE -> {
                initExpr = term.args().get(0);
                termFn = resolvableLambda(term.args().get(1), 2);
                if (termFn == null) {
                    return null;
                }
                termFnRef = (HirExpr.FunctionRef) HirRewriter.unwrapTransparent(term.args().get(1));
            }
            case FOR_EACH, ANY, ALL, NONE, FIND -> {
                termFn = resolvableLambda(term.args().get(0), 1);
                if (termFn == null) {
                    return null;
                }
                termFnRef = (HirExpr.FunctionRef) HirRewriter.unwrapTransparent(term.args().get(0));
                if ((termKind == TerminalKind.ANY
                                || termKind == TerminalKind.ALL
                                || termKind == TerminalKind.NONE
                                || termKind == TerminalKind.FIND)
                        && termFn.returnKind() != PrimitiveKind.BOOL) {
                    return null;
                }
            }
            default -> {}
        }

        // Walk intermediate stages backward to func.seq(src)
        List<Stage> reversedStages = new ArrayList<>();
        HirExpr cur = term.receiver();
        HirExpr srcExpr = null;
        boolean hasShortCircuit =
                termKind == TerminalKind.ANY
                        || termKind == TerminalKind.ALL
                        || termKind == TerminalKind.NONE
                        || termKind == TerminalKind.FIRST
                        || termKind == TerminalKind.FIND;
        for (int depth = 0; depth < 16; depth++) {
            HirExpr root = extractSeqRootSource(cur);
            if (root != null) {
                srcExpr = root;
                break;
            }
            MethodCallView step = asMethodCall(cur);
            if (step == null) {
                return null;
            }
            int line = step.meta().line();
            Stage stage =
                    switch (step.methodName()) {
                        case "filter" -> {
                            if (step.args().size() != 1) yield null;
                            HirFunction fn = resolvableLambda(step.args().get(0), 1);
                            if (fn == null || fn.returnKind() != PrimitiveKind.BOOL) yield null;
                            yield new Stage(
                                    StageKind.FILTER,
                                    (HirExpr.FunctionRef)
                                            HirRewriter.unwrapTransparent(step.args().get(0)),
                                    fn,
                                    null,
                                    line);
                        }
                        case "map" -> {
                            if (step.args().size() != 1) yield null;
                            HirFunction fn = resolvableLambda(step.args().get(0), 1);
                            if (fn == null) yield null;
                            yield new Stage(
                                    StageKind.MAP,
                                    (HirExpr.FunctionRef)
                                            HirRewriter.unwrapTransparent(step.args().get(0)),
                                    fn,
                                    null,
                                    line);
                        }
                        case "distinct" -> {
                            if (!step.args().isEmpty()) yield null;
                            yield new Stage(StageKind.DISTINCT, null, null, null, line);
                        }
                        case "takeWhile" -> {
                            if (step.args().size() != 1) yield null;
                            HirFunction fn = resolvableLambda(step.args().get(0), 1);
                            if (fn == null || fn.returnKind() != PrimitiveKind.BOOL) yield null;
                            hasShortCircuit = true;
                            yield new Stage(
                                    StageKind.TAKE_WHILE,
                                    (HirExpr.FunctionRef)
                                            HirRewriter.unwrapTransparent(step.args().get(0)),
                                    fn,
                                    null,
                                    line);
                        }
                        case "dropWhile" -> {
                            if (step.args().size() != 1) yield null;
                            HirFunction fn = resolvableLambda(step.args().get(0), 1);
                            if (fn == null || fn.returnKind() != PrimitiveKind.BOOL) yield null;
                            yield new Stage(
                                    StageKind.DROP_WHILE,
                                    (HirExpr.FunctionRef)
                                            HirRewriter.unwrapTransparent(step.args().get(0)),
                                    fn,
                                    null,
                                    line);
                        }
                        case "take" -> {
                            if (step.args().size() != 1
                                    || step.args().get(0).meta().kind() != PrimitiveKind.INT) {
                                yield null;
                            }
                            hasShortCircuit = true;
                            yield new Stage(StageKind.TAKE, null, null, step.args().get(0), line);
                        }
                        case "drop" -> {
                            if (step.args().size() != 1
                                    || step.args().get(0).meta().kind() != PrimitiveKind.INT) {
                                yield null;
                            }
                            yield new Stage(StageKind.DROP, null, null, step.args().get(0), line);
                        }
                        default -> null;
                    };
            if (stage == null) {
                return null;
            }
            reversedStages.add(stage);
            cur = step.receiver();
        }
        if (srcExpr == null) {
            return null;
        }
        List<Stage> stages = reversedStages.reversed();

        // Soundness check for short-circuiting with lookahead iterators:
        // FilterIterator/TakeWhileIterator/DistinctIterator/DropWhileIterator eagerly advance
        // 1 element ahead, so only fuse when upstream callbacks are pure and nothrow.
        if (hasShortCircuit) {
            for (Stage st : stages) {
                if (st.fn() != null
                        && (!st.fn().effects().isPure() || !st.fn().effects().isNothrow())) {
                    return null;
                }
            }
        }

        // Determine source loop kind & element PrimitiveKind
        HirExpr unwrappedSrc = HirRewriter.unwrapTransparent(srcExpr);
        HirExpr.Intrinsic candRange = HirMatchers.asRange(unwrappedSrc);
        HirIntrinsic.Range candOp = candRange != null ? HirMatchers.range(candRange) : null;
        HirExpr.Intrinsic srcRangeIn =
                candOp != null
                                && (candOp.elemKind() == PrimitiveKind.INT
                                        || candOp.elemKind() == PrimitiveKind.LONG
                                        || candOp.elemKind() == PrimitiveKind.CHAR)
                        ? candRange
                        : null;
        HirIntrinsic.Range srcRange = srcRangeIn != null ? candOp : null;

        PrimitiveKind firstConsumerKind = inferFirstConsumerKind(stages, termKind, termFn);
        PrimitiveKind srcElemKind;
        if (srcRange != null) {
            srcElemKind = srcRange.elemKind();
            if (firstConsumerKind != PrimitiveKind.NONE && firstConsumerKind != srcElemKind) {
                return null;
            }
        } else {
            srcElemKind = firstConsumerKind;
        }

        // Verify adjacent stage primitive kinds match cleanly
        PrimitiveKind curKind = srcElemKind;
        for (Stage st : stages) {
            if (st.fn() != null) {
                PrimitiveKind paramKind = st.fn().params().get(0).kind();
                if (paramKind != PrimitiveKind.NONE && paramKind != curKind) {
                    return null;
                }
                if (st.kind() == StageKind.MAP) {
                    curKind = st.fn().returnKind();
                }
            }
        }
        if (termKind == TerminalKind.REDUCE) {
            PrimitiveKind accParamKind = termFn.params().get(0).kind();
            PrimitiveKind elemParamKind = termFn.params().get(1).kind();
            if (elemParamKind != PrimitiveKind.NONE && elemParamKind != curKind) {
                return null;
            }
            if (termFn.returnKind() != accParamKind) {
                return null;
            }
            if (accParamKind != PrimitiveKind.NONE && initExpr.meta().kind() != accParamKind) {
                return null;
            }
        } else if (termFn != null) {
            PrimitiveKind paramKind = termFn.params().get(0).kind();
            if (paramKind != PrimitiveKind.NONE && paramKind != curKind) {
                return null;
            }
        }

        return emitFusedLoop(
                term.meta(),
                srcExpr,
                srcRangeIn,
                srcRange,
                srcElemKind,
                stages,
                termKind,
                initExpr,
                termFnRef,
                termFn);
    }

    private static PrimitiveKind inferFirstConsumerKind(
            List<Stage> stages, TerminalKind termKind, HirFunction termFn) {
        for (Stage st : stages) {
            if (st.fn() != null) {
                return st.fn().params().get(0).kind();
            }
        }
        if (termKind == TerminalKind.REDUCE && termFn != null) {
            return termFn.params().get(1).kind();
        }
        if (termFn != null) {
            return termFn.params().get(0).kind();
        }
        return PrimitiveKind.NONE;
    }

    // ---------------------------------------------------------------- HIR synthesis

    private HirExpr emitFusedLoop(
            ExprMeta termMeta,
            HirExpr srcExpr,
            HirExpr.Intrinsic srcRangeIn,
            org.babblelang.ir.hir.HirIntrinsic.Range srcRange,
            PrimitiveKind srcElemKind,
            List<Stage> stages,
            TerminalKind termKind,
            HirExpr initExpr,
            HirExpr.FunctionRef termFnRef,
            HirFunction termFn) {
        int line = termMeta.line();
        List<HirExpr> outerStmts = new ArrayList<>();
        List<HirVar> outerVars = new ArrayList<>();

        // Hoist non-Range source once before stage arguments (exact left-to-right order)
        HirExpr loopIterable = null;
        HirExpr.CountedRangeLoop countedRange = null;
        LoweringTargets.ForLoopTarget forTarget;
        if (srcRange != null) {
            HirExpr startRef =
                    hoistRangeBound(
                            srcRange.start(srcRangeIn.args()), "$seqLo", outerStmts, outerVars);
            HirExpr endRef =
                    hoistRangeBound(
                            srcRange.end(srcRangeIn.args()), "$seqHi", outerStmts, outerVars);
            countedRange =
                    new HirExpr.CountedRangeLoop(
                            startRef,
                            endRef,
                            null,
                            srcRange.inclusive(),
                            false,
                            srcRange.elemKind());
            forTarget =
                    new LoweringTargets.ForLoopTarget(
                            LoweringTargets.ForKind.COUNTED_RANGE,
                            null,
                            srcElemKind,
                            null,
                            0,
                            null,
                            null,
                            null,
                            null,
                            null);
        } else {
            HirVar srcVar = freshDefVar("$seqSrc", PrimitiveKind.NONE);
            outerVars.add(srcVar);
            outerStmts.add(makeDef(srcVar, rewriteExpr(srcExpr), srcExpr.meta().line()));
            loopIterable = varRead(srcVar, srcExpr.meta().line());
            forTarget =
                    new LoweringTargets.ForLoopTarget(
                            LoweringTargets.ForKind.JAVA_ITERABLE,
                            null,
                            srcElemKind,
                            null,
                            0,
                            null,
                            null,
                            null,
                            null,
                            null);
        }

        // Pre-loop state for stateful stages (distinct, take, drop, dropWhile) in left-to-right
        // order
        Map<Integer, HirVar> stageStateVars = new HashMap<>();
        for (int i = 0; i < stages.size(); i++) {
            Stage st = stages.get(i);
            switch (st.kind()) {
                case DISTINCT -> {
                    HirVar seenVar = freshDefVar("$seqSeen", PrimitiveKind.NONE);
                    outerVars.add(seenVar);
                    outerStmts.add(
                            makeDef(
                                    seenVar,
                                    HirExpr.Call.coreCollection(
                                            "set",
                                            List.of(),
                                            ExprMeta.of(st.line(), PrimitiveKind.NONE)),
                                    st.line()));
                    stageStateVars.put(i, seenVar);
                }
                case TAKE, DROP -> {
                    HirVar cntVar = freshMutVar("$seqCnt", PrimitiveKind.INT);
                    outerVars.add(cntVar);
                    outerStmts.add(makeDef(cntVar, rewriteExpr(st.intArg()), st.line()));
                    stageStateVars.put(i, cntVar);
                }
                case DROP_WHILE -> {
                    HirVar dropVar = freshMutVar("$seqDrop", PrimitiveKind.BOOL);
                    outerVars.add(dropVar);
                    outerStmts.add(
                            makeDef(
                                    dropVar,
                                    new HirExpr.Const(
                                            Boolean.TRUE,
                                            ExprMeta.of(st.line(), PrimitiveKind.BOOL)),
                                    st.line()));
                    stageStateVars.put(i, dropVar);
                }
                default -> {}
            }
        }

        // Pre-loop state for terminal sink
        HirVar resultVar = null;
        switch (termKind) {
            case REDUCE -> {
                PrimitiveKind accKind = termFn.returnKind();
                resultVar = freshMutVar("$seqAcc", accKind);
                outerVars.add(resultVar);
                outerStmts.add(
                        makeDef(
                                resultVar,
                                adaptToKind(rewriteExpr(initExpr), accKind, line),
                                line));
            }
            case TO_LIST -> {
                resultVar = freshDefVar("$seqList", PrimitiveKind.NONE);
                outerVars.add(resultVar);
                outerStmts.add(
                        makeDef(
                                resultVar,
                                HirExpr.Call.coreCollection(
                                        "list", List.of(), ExprMeta.of(line, PrimitiveKind.NONE)),
                                line));
            }
            case TO_SET -> {
                resultVar = freshDefVar("$seqSet", PrimitiveKind.NONE);
                outerVars.add(resultVar);
                outerStmts.add(
                        makeDef(
                                resultVar,
                                HirExpr.Call.coreCollection(
                                        "set", List.of(), ExprMeta.of(line, PrimitiveKind.NONE)),
                                line));
            }
            case COUNT -> {
                resultVar = freshMutVar("$seqCount", PrimitiveKind.INT);
                outerVars.add(resultVar);
                outerStmts.add(
                        makeDef(
                                resultVar,
                                new HirExpr.Const(0, ExprMeta.of(line, PrimitiveKind.INT)),
                                line));
            }
            case ANY -> {
                resultVar = freshMutVar("$seqAny", PrimitiveKind.BOOL);
                outerVars.add(resultVar);
                outerStmts.add(
                        makeDef(
                                resultVar,
                                new HirExpr.Const(
                                        Boolean.FALSE, ExprMeta.of(line, PrimitiveKind.BOOL)),
                                line));
            }
            case ALL, NONE -> {
                resultVar = freshMutVar("$seqAll", PrimitiveKind.BOOL);
                outerVars.add(resultVar);
                outerStmts.add(
                        makeDef(
                                resultVar,
                                new HirExpr.Const(
                                        Boolean.TRUE, ExprMeta.of(line, PrimitiveKind.BOOL)),
                                line));
            }
            case FIRST, FIND -> {
                resultVar = freshMutVar("$seqFound", PrimitiveKind.NONE);
                outerVars.add(resultVar);
                outerStmts.add(
                        makeDef(
                                resultVar,
                                new HirExpr.Const(null, ExprMeta.of(line, PrimitiveKind.NONE)),
                                line));
            }
            case FOR_EACH -> {}
        }

        // Build loop body from outermost stage inward
        HirVar loopVar = freshDefVar("$seqEl", srcElemKind);
        List<HirVar> bodyVars = new ArrayList<>();
        bodyVars.add(loopVar);
        List<HirExpr> loopBody =
                buildStageBody(
                        stages,
                        0,
                        stageStateVars,
                        loopVar,
                        bodyVars,
                        termKind,
                        resultVar,
                        termFnRef,
                        termFn,
                        line);

        // If the first stage is take(n) with n <= 0, guard the loop cleanly or break on entry
        // (handled inside TAKE stage before decrementing; if loop has 0 elements, body never runs).
        HirExpr.For forLoop =
                new HirExpr.For(
                        loopIterable,
                        forTarget,
                        loopVar,
                        bodyVars,
                        loopBody,
                        0,
                        null,
                        countedRange,
                        ExprMeta.of(line, PrimitiveKind.NONE));
        outerStmts.add(forLoop);

        // Final expression of the block
        HirExpr resultExpr;
        if (resultVar != null) {
            resultExpr = adaptToKind(varRead(resultVar, line), termMeta.kind(), line);
        } else {
            resultExpr = new HirExpr.Const(null, ExprMeta.of(line, termMeta.kind()));
        }
        outerStmts.add(resultExpr);

        return new HirExpr.Block(
                outerStmts, false, null, outerVars, 0, ExprMeta.of(line, termMeta.kind()));
    }

    private List<HirExpr> buildStageBody(
            List<Stage> stages,
            int idx,
            Map<Integer, HirVar> stageStateVars,
            HirVar curVar,
            List<HirVar> bodyVars,
            TerminalKind termKind,
            HirVar resultVar,
            HirExpr.FunctionRef termFnRef,
            HirFunction termFn,
            int termLine) {
        if (idx == stages.size()) {
            return buildTerminalBody(curVar, termKind, resultVar, termFnRef, termFn, termLine);
        }
        Stage st = stages.get(idx);
        int line = st.line();
        return switch (st.kind()) {
            case FILTER -> {
                HirExpr predCall =
                        makeDirectCall(
                                st.fnRef(),
                                st.fn(),
                                List.of(
                                        adaptToKind(
                                                varRead(curVar, line),
                                                st.fn().params().get(0).kind(),
                                                line)),
                                line);
                List<HirExpr> inner =
                        buildStageBody(
                                stages,
                                idx + 1,
                                stageStateVars,
                                curVar,
                                bodyVars,
                                termKind,
                                resultVar,
                                termFnRef,
                                termFn,
                                termLine);
                yield List.of(
                        new HirExpr.If(
                                predCall,
                                asBlockExpr(inner, line),
                                null,
                                ExprMeta.of(line, PrimitiveKind.NONE)));
            }
            case MAP -> {
                PrimitiveKind outKind = st.fn().returnKind();
                HirExpr mapCall =
                        makeDirectCall(
                                st.fnRef(),
                                st.fn(),
                                List.of(
                                        adaptToKind(
                                                varRead(curVar, line),
                                                st.fn().params().get(0).kind(),
                                                line)),
                                line);
                HirVar mappedVar = freshDefVar("$seqMap", outKind);
                bodyVars.add(mappedVar);
                List<HirExpr> stmts = new ArrayList<>();
                stmts.add(makeDef(mappedVar, mapCall, line));
                stmts.addAll(
                        buildStageBody(
                                stages,
                                idx + 1,
                                stageStateVars,
                                mappedVar,
                                bodyVars,
                                termKind,
                                resultVar,
                                termFnRef,
                                termFn,
                                termLine));
                yield stmts;
            }
            case DISTINCT -> {
                HirVar seenVar = stageStateVars.get(idx);
                HirExpr addCall =
                        HirExpr.Call.javaMethod(
                                varRead(seenVar, line),
                                seenVar.name(),
                                line,
                                false,
                                SET_ADD,
                                List.of(
                                        adaptToKind(
                                                varRead(curVar, line), PrimitiveKind.NONE, line)),
                                ExprMeta.of(line, PrimitiveKind.BOOL));
                List<HirExpr> inner =
                        buildStageBody(
                                stages,
                                idx + 1,
                                stageStateVars,
                                curVar,
                                bodyVars,
                                termKind,
                                resultVar,
                                termFnRef,
                                termFn,
                                termLine);
                yield List.of(
                        new HirExpr.If(
                                addCall,
                                asBlockExpr(inner, line),
                                null,
                                ExprMeta.of(line, PrimitiveKind.NONE)));
            }
            case TAKE_WHILE -> {
                HirExpr predCall =
                        makeDirectCall(
                                st.fnRef(),
                                st.fn(),
                                List.of(
                                        adaptToKind(
                                                varRead(curVar, line),
                                                st.fn().params().get(0).kind(),
                                                line)),
                                line);
                List<HirExpr> inner =
                        buildStageBody(
                                stages,
                                idx + 1,
                                stageStateVars,
                                curVar,
                                bodyVars,
                                termKind,
                                resultVar,
                                termFnRef,
                                termFn,
                                termLine);
                yield List.of(
                        new HirExpr.If(
                                predCall,
                                asBlockExpr(inner, line),
                                new HirExpr.Break(null, ExprMeta.of(line, PrimitiveKind.NONE)),
                                ExprMeta.of(line, PrimitiveKind.NONE)));
            }
            case TAKE -> {
                HirVar cntVar = stageStateVars.get(idx);
                HirExpr leZero =
                        new HirExpr.Binary(
                                HirExpr.BinaryOp.LTE,
                                varRead(cntVar, line),
                                new HirExpr.Const(0, ExprMeta.of(line, PrimitiveKind.INT)),
                                null,
                                null,
                                ExprMeta.of(line, PrimitiveKind.BOOL));
                HirExpr dec =
                        makeAssign(
                                cntVar,
                                new HirExpr.Binary(
                                        HirExpr.BinaryOp.SUB,
                                        varRead(cntVar, line),
                                        new HirExpr.Const(1, ExprMeta.of(line, PrimitiveKind.INT)),
                                        null,
                                        null,
                                        ExprMeta.of(line, PrimitiveKind.INT)),
                                line);
                List<HirExpr> stmts = new ArrayList<>();
                stmts.add(
                        new HirExpr.If(
                                leZero,
                                new HirExpr.Break(null, ExprMeta.of(line, PrimitiveKind.NONE)),
                                null,
                                ExprMeta.of(line, PrimitiveKind.NONE)));
                stmts.add(dec);
                stmts.addAll(
                        buildStageBody(
                                stages,
                                idx + 1,
                                stageStateVars,
                                curVar,
                                bodyVars,
                                termKind,
                                resultVar,
                                termFnRef,
                                termFn,
                                termLine));
                yield stmts;
            }
            case DROP -> {
                HirVar cntVar = stageStateVars.get(idx);
                HirExpr gtZero =
                        new HirExpr.Binary(
                                HirExpr.BinaryOp.GT,
                                varRead(cntVar, line),
                                new HirExpr.Const(0, ExprMeta.of(line, PrimitiveKind.INT)),
                                null,
                                null,
                                ExprMeta.of(line, PrimitiveKind.BOOL));
                HirExpr dec =
                        makeAssign(
                                cntVar,
                                new HirExpr.Binary(
                                        HirExpr.BinaryOp.SUB,
                                        varRead(cntVar, line),
                                        new HirExpr.Const(1, ExprMeta.of(line, PrimitiveKind.INT)),
                                        null,
                                        null,
                                        ExprMeta.of(line, PrimitiveKind.INT)),
                                line);
                List<HirExpr> inner =
                        buildStageBody(
                                stages,
                                idx + 1,
                                stageStateVars,
                                curVar,
                                bodyVars,
                                termKind,
                                resultVar,
                                termFnRef,
                                termFn,
                                termLine);
                yield List.of(
                        new HirExpr.If(
                                gtZero,
                                dec,
                                asBlockExpr(inner, line),
                                ExprMeta.of(line, PrimitiveKind.NONE)));
            }
            case DROP_WHILE -> {
                HirVar dropVar = stageStateVars.get(idx);
                HirExpr predCall =
                        makeDirectCall(
                                st.fnRef(),
                                st.fn(),
                                List.of(
                                        adaptToKind(
                                                varRead(curVar, line),
                                                st.fn().params().get(0).kind(),
                                                line)),
                                line);
                HirExpr clearDrop =
                        makeAssign(
                                dropVar,
                                new HirExpr.Const(
                                        Boolean.FALSE, ExprMeta.of(line, PrimitiveKind.BOOL)),
                                line);
                HirExpr checkDrop =
                        new HirExpr.If(
                                varRead(dropVar, line),
                                new HirExpr.If(
                                        predCall,
                                        new HirExpr.Continue(ExprMeta.of(line, PrimitiveKind.NONE)),
                                        clearDrop,
                                        ExprMeta.of(line, PrimitiveKind.NONE)),
                                null,
                                ExprMeta.of(line, PrimitiveKind.NONE));
                List<HirExpr> stmts = new ArrayList<>();
                stmts.add(checkDrop);
                stmts.addAll(
                        buildStageBody(
                                stages,
                                idx + 1,
                                stageStateVars,
                                curVar,
                                bodyVars,
                                termKind,
                                resultVar,
                                termFnRef,
                                termFn,
                                termLine));
                yield stmts;
            }
        };
    }

    private List<HirExpr> buildTerminalBody(
            HirVar curVar,
            TerminalKind termKind,
            HirVar resultVar,
            HirExpr.FunctionRef termFnRef,
            HirFunction termFn,
            int line) {
        return switch (termKind) {
            case REDUCE -> {
                HirExpr call =
                        makeDirectCall(
                                termFnRef,
                                termFn,
                                List.of(
                                        varRead(resultVar, line),
                                        adaptToKind(
                                                varRead(curVar, line),
                                                termFn.params().get(1).kind(),
                                                line)),
                                line);
                yield List.of(makeAssign(resultVar, call, line));
            }
            case FOR_EACH ->
                    List.of(
                            makeDirectCall(
                                    termFnRef,
                                    termFn,
                                    List.of(
                                            adaptToKind(
                                                    varRead(curVar, line),
                                                    termFn.params().get(0).kind(),
                                                    line)),
                                    line));
            case TO_LIST ->
                    List.of(
                            HirExpr.Call.javaMethod(
                                    varRead(resultVar, line),
                                    resultVar.name(),
                                    line,
                                    false,
                                    LIST_ADD,
                                    List.of(
                                            adaptToKind(
                                                    varRead(curVar, line),
                                                    PrimitiveKind.NONE,
                                                    line)),
                                    ExprMeta.of(line, PrimitiveKind.BOOL)));
            case TO_SET ->
                    List.of(
                            HirExpr.Call.javaMethod(
                                    varRead(resultVar, line),
                                    resultVar.name(),
                                    line,
                                    false,
                                    SET_ADD,
                                    List.of(
                                            adaptToKind(
                                                    varRead(curVar, line),
                                                    PrimitiveKind.NONE,
                                                    line)),
                                    ExprMeta.of(line, PrimitiveKind.BOOL)));
            case COUNT ->
                    List.of(
                            makeAssign(
                                    resultVar,
                                    new HirExpr.Binary(
                                            HirExpr.BinaryOp.ADD,
                                            varRead(resultVar, line),
                                            new HirExpr.Const(
                                                    1, ExprMeta.of(line, PrimitiveKind.INT)),
                                            null,
                                            null,
                                            ExprMeta.of(line, PrimitiveKind.INT)),
                                    line));
            case ANY -> {
                HirExpr pred =
                        makeDirectCall(
                                termFnRef,
                                termFn,
                                List.of(
                                        adaptToKind(
                                                varRead(curVar, line),
                                                termFn.params().get(0).kind(),
                                                line)),
                                line);
                HirExpr hit =
                        asBlockExpr(
                                List.of(
                                        makeAssign(
                                                resultVar,
                                                new HirExpr.Const(
                                                        Boolean.TRUE,
                                                        ExprMeta.of(line, PrimitiveKind.BOOL)),
                                                line),
                                        new HirExpr.Break(
                                                null, ExprMeta.of(line, PrimitiveKind.NONE))),
                                line);
                yield List.of(
                        new HirExpr.If(pred, hit, null, ExprMeta.of(line, PrimitiveKind.NONE)));
            }
            case ALL -> {
                HirExpr pred =
                        makeDirectCall(
                                termFnRef,
                                termFn,
                                List.of(
                                        adaptToKind(
                                                varRead(curVar, line),
                                                termFn.params().get(0).kind(),
                                                line)),
                                line);
                HirExpr miss =
                        asBlockExpr(
                                List.of(
                                        makeAssign(
                                                resultVar,
                                                new HirExpr.Const(
                                                        Boolean.FALSE,
                                                        ExprMeta.of(line, PrimitiveKind.BOOL)),
                                                line),
                                        new HirExpr.Break(
                                                null, ExprMeta.of(line, PrimitiveKind.NONE))),
                                line);
                yield List.of(
                        new HirExpr.If(
                                new HirExpr.Unary(
                                        HirExpr.UnaryOp.NOT,
                                        pred,
                                        null,
                                        ExprMeta.of(line, PrimitiveKind.BOOL)),
                                miss,
                                null,
                                ExprMeta.of(line, PrimitiveKind.NONE)));
            }
            case NONE -> {
                HirExpr pred =
                        makeDirectCall(
                                termFnRef,
                                termFn,
                                List.of(
                                        adaptToKind(
                                                varRead(curVar, line),
                                                termFn.params().get(0).kind(),
                                                line)),
                                line);
                HirExpr hit =
                        asBlockExpr(
                                List.of(
                                        makeAssign(
                                                resultVar,
                                                new HirExpr.Const(
                                                        Boolean.FALSE,
                                                        ExprMeta.of(line, PrimitiveKind.BOOL)),
                                                line),
                                        new HirExpr.Break(
                                                null, ExprMeta.of(line, PrimitiveKind.NONE))),
                                line);
                yield List.of(
                        new HirExpr.If(pred, hit, null, ExprMeta.of(line, PrimitiveKind.NONE)));
            }
            case FIRST ->
                    List.of(
                            makeAssign(
                                    resultVar,
                                    adaptToKind(varRead(curVar, line), PrimitiveKind.NONE, line),
                                    line),
                            new HirExpr.Break(null, ExprMeta.of(line, PrimitiveKind.NONE)));
            case FIND -> {
                HirExpr pred =
                        makeDirectCall(
                                termFnRef,
                                termFn,
                                List.of(
                                        adaptToKind(
                                                varRead(curVar, line),
                                                termFn.params().get(0).kind(),
                                                line)),
                                line);
                HirExpr hit =
                        asBlockExpr(
                                List.of(
                                        makeAssign(
                                                resultVar,
                                                adaptToKind(
                                                        varRead(curVar, line),
                                                        PrimitiveKind.NONE,
                                                        line),
                                                line),
                                        new HirExpr.Break(
                                                null, ExprMeta.of(line, PrimitiveKind.NONE))),
                                line);
                yield List.of(
                        new HirExpr.If(pred, hit, null, ExprMeta.of(line, PrimitiveKind.NONE)));
            }
        };
    }

    // ---------------------------------------------------------------- helpers

    private HirExpr hoistRangeBound(
            HirExpr bound, String prefix, List<HirExpr> outerStmts, List<HirVar> outerVars) {
        HirExpr rw = rewriteExpr(bound);
        if (rw instanceof HirExpr.Const || rw instanceof HirExpr.VarRead) {
            return rw;
        }
        HirVar v = freshDefVar(prefix, rw.meta().kind());
        outerVars.add(v);
        outerStmts.add(makeDef(v, rw, rw.meta().line()));
        return varRead(v, rw.meta().line());
    }

    private static HirExpr makeDirectCall(
            HirExpr.FunctionRef fnRef, HirFunction fn, List<HirExpr> args, int line) {
        return HirExpr.Call.directBabble(
                fnRef, fnRef.functionId(), args, null, ExprMeta.of(line, fn.returnKind()));
    }

    private static HirExpr adaptToKind(HirExpr expr, PrimitiveKind targetKind, int line) {
        if (expr.meta().kind() == targetKind) {
            return expr;
        }
        return HirExpr.Coerce.convert(expr, targetKind, ExprMeta.of(line, targetKind));
    }

    private static HirExpr asBlockExpr(List<HirExpr> stmts, int line) {
        if (stmts.size() == 1) {
            return stmts.get(0);
        }
        return new HirExpr.Block(
                stmts, false, null, List.of(), 0, ExprMeta.of(line, PrimitiveKind.NONE));
    }

    private static HirExpr.VarAssign makeAssign(HirVar var, HirExpr value, int line) {
        return new HirExpr.VarAssign(
                var, null, value, null, null, ExprMeta.of(line, var.primitiveKind()));
    }

    private HirVar freshDefVar(String base, PrimitiveKind kind) {
        int id = nextVarId[0]++;
        return new HirVar(
                id,
                base + "#" + (tempSeq++),
                VariableKind.DEFINITION,
                ownerId,
                kind,
                false,
                true,
                false,
                true,
                false,
                false);
    }

    private HirVar freshMutVar(String base, PrimitiveKind kind) {
        int id = nextVarId[0]++;
        return new HirVar(
                id,
                base + "#" + (tempSeq++),
                VariableKind.DEFINITION,
                ownerId,
                kind,
                false,
                true,
                false,
                true,
                true,
                false);
    }

    private static HirExpr.Def makeDef(HirVar var, HirExpr rhs, int line) {
        return new HirExpr.Def(
                var.name(), LEXICAL_DEF, var, rhs, ExprMeta.of(line, var.primitiveKind()));
    }

    private static HirExpr.VarRead varRead(HirVar var, int line) {
        return new HirExpr.VarRead(var, ExprMeta.of(line, var.primitiveKind()));
    }
}
