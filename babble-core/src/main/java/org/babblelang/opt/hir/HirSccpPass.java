package org.babblelang.opt.hir;

import static org.babblelang.opt.HirEffectAnalysis.isPureNothrowTerminating;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.AnnotationOp;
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
import org.babblelang.opt.HirEffectAnalysis;
import org.babblelang.opt.HirPass;
import org.babblelang.opt.HirRewriter;
import org.babblelang.opt.PassContext;
import org.babblelang.opt.hir.SccpFlowState.Flow;
import org.babblelang.opt.hir.SccpLattice.Lat;
import org.babblelang.opt.hir.SccpLattice.LatState;
import org.babblelang.runtime.jvm.Truth;

/**
 * Structured Conditional Value-Range &amp; Constant Propagation ({@code HirSccpPass} / CVRP) over
 * typed {@link HirModule} ({@code BIP039-D6}, {@code BIP039-I3}, {@code BIP047-I2}, {@code
 * BIP047-D11}, {@code BIP091-D5}).
 *
 * <p>Thin structured control-flow driver delegating lattice ops to {@link SccpLattice}, flow
 * environments and symbolic array-length tracking to {@link SccpFlowState}, branch/logic refinement
 * to {@link SccpConditionRefiner}, match pattern refinement to {@link SccpPatternRefiner}, and
 * straight-line bounds transfer to {@link HirBoundsTransfer}.
 */
public final class HirSccpPass implements HirPass {
    private static final int MAX_LOOP_FIXPOINT_ITERS = 32;

    @Override
    public String name() {
        return "HirSccp";
    }

    @Override
    public Result run(HirModule module, PassContext context) {
        int[] rewrites = {0};
        var localConsts = CrossModuleInlineExporter.collectUnshadowedLocalConstDefs(module);
        Map<Integer, IntBounds> fnReturnBounds = new HashMap<>();
        // Pre-summarize return IntBounds for non-namespace discrete-integral functions
        // (BIP047-D17).
        for (HirFunction fn : module.functions().values()) {
            if (!fn.namespaceScope() && IntBounds.isDiscreteIntegral(fn.returnKind())) {
                Runner r = new Runner(module, localConsts, fnReturnBounds, rewrites);
                IntBounds rb = r.summarizeFunctionReturnBounds(fn);
                if (rb != null && !rb.isFull(fn.returnKind())) {
                    fnReturnBounds.put(fn.id(), rb);
                }
            }
        }
        HirModule updated =
                HirRewriter.rewriteModule(
                        module,
                        (ownerId, fnId, stmts) -> {
                            var bodyConsts = localConsts.forBody(ownerId, fnId);
                            Runner r = new Runner(module, bodyConsts, fnReturnBounds, rewrites);
                            HirFunction fn = fnId >= 0 ? module.function(fnId) : null;
                            if (fn != null
                                    && !fn.namespaceScope()
                                    && IntBounds.isDiscreteIntegral(fn.returnKind())) {
                                List<HirExpr> out = r.runFunctionBody(fn, stmts);
                                IntBounds rb = r.inferredReturnBounds(fn.returnKind());
                                if (rb != null && !rb.isFull(fn.returnKind())) {
                                    fnReturnBounds.put(fn.id(), rb);
                                } else {
                                    fnReturnBounds.remove(fn.id());
                                }
                                return out;
                            }
                            return (ownerId == 0 && fnId == -1)
                                    ? ModuleConstFolder.refreshIfChanged(
                                            module, stmts, r.runBody(stmts), localConsts)
                                    : r.runBody(stmts);
                        },
                        expr ->
                                new Runner(module, localConsts, fnReturnBounds, rewrites)
                                        .eval(expr, new Flow(), true)
                                        .expr(),
                        module::nextVarId);
        updated = HirBoundsTransfer.publishExportedReturnBounds(updated, fnReturnBounds);
        return updated == module ? Result.unchanged(module) : new Result(updated, rewrites[0]);
    }

    private static final class LoopCtx {
        Flow continueFlow = Flow.unreachable();
        Flow breakFlow = Flow.unreachable();
        Lat breakVal = Lat.TOP;
    }

    record Eval(HirExpr expr, Lat lat) {}

    private record StmtsEval(List<HirExpr> stmts, Lat lastLat) {}

    // ---------------------------------------------------------------- runner

    static final class Runner {
        private final HirModule module;
        private final ModuleConstFolder.LocalConstScope localConstDefs;
        private final Map<Integer, IntBounds> fnReturnBounds;
        private final int[] rewrites;
        private final Deque<LoopCtx> loops = new ArrayDeque<>();
        private final int[] nextGuardId = {1000};
        private PrimitiveKind trackingReturnKind;
        private IntBounds accReturnBounds;
        private boolean accReturnUnknown;
        private int literallyDepth;

        Runner(
                HirModule module,
                ModuleConstFolder.LocalConstScope localConstDefs,
                Map<Integer, IntBounds> fnReturnBounds,
                int[] rewrites) {
            this.module = module;
            this.localConstDefs = localConstDefs;
            this.fnReturnBounds = fnReturnBounds;
            this.rewrites = rewrites;
        }

        HirModule module() {
            return module;
        }

        int[] rewrites() {
            return rewrites;
        }

        int[] nextGuardId() {
            return nextGuardId;
        }

        int allocGuardId() {
            return nextGuardId[0]++;
        }

        List<HirExpr> runBody(List<HirExpr> stmts) {
            return evalStatements(stmts, new Flow(), true).stmts();
        }

        List<HirExpr> runFunctionBody(HirFunction fn, List<HirExpr> stmts) {
            trackingReturnKind = fn.returnKind();
            accReturnBounds = null;
            accReturnUnknown = false;
            Flow flow = new Flow();
            SccpFlowState.seedParamBounds(fn, flow);
            StmtsEval se = evalStatements(stmts, flow, true);
            if (flow.reachable) {
                recordReturnLat(se.lastLat(), fn.bodyWideningRank());
            }
            return se.stmts();
        }

        IntBounds summarizeFunctionReturnBounds(HirFunction fn) {
            trackingReturnKind = fn.returnKind();
            accReturnBounds = null;
            accReturnUnknown = false;
            Flow flow = new Flow();
            SccpFlowState.seedParamBounds(fn, flow);
            StmtsEval se = evalStatements(fn.body(), flow, false);
            if (flow.reachable) {
                recordReturnLat(se.lastLat(), fn.bodyWideningRank());
            }
            return inferredReturnBounds(fn.returnKind());
        }

        IntBounds inferredReturnBounds(PrimitiveKind rk) {
            if (accReturnUnknown || accReturnBounds == null || !IntBounds.isDiscreteIntegral(rk)) {
                return null;
            }
            return accReturnBounds.isFull(rk) ? null : accReturnBounds;
        }

        private void recordReturnLat(Lat raw, int wideningRank) {
            if (trackingReturnKind == null || accReturnUnknown) {
                return;
            }
            Lat coerced =
                    SccpLattice.coerceResultLat(
                            raw, wideningRank, ExprMeta.of(0, trackingReturnKind));
            if (coerced.state() == LatState.TOP) {
                return;
            }
            IntBounds b = coerced.bounds();
            if (b == null || b.isFull(trackingReturnKind)) {
                accReturnUnknown = true;
                accReturnBounds = null;
            } else {
                accReturnBounds = accReturnBounds == null ? b : IntBounds.join(accReturnBounds, b);
            }
        }

        private StmtsEval evalStatements(List<HirExpr> stmts, Flow flow, boolean rewriting) {
            List<HirExpr> copy = null;
            Lat lastLat = Lat.ofConst(null, PrimitiveKind.NONE);
            int liveCount = stmts.size();
            for (int i = 0; i < stmts.size(); i++) {
                if (!flow.reachable) {
                    liveCount = i;
                    break;
                }
                HirExpr old = stmts.get(i);
                Eval res = eval(old, flow, rewriting);
                lastLat = res.lat();
                if (rewriting && res.expr() != old) {
                    if (copy == null) copy = new ArrayList<>(stmts);
                    copy.set(i, res.expr());
                }
            }
            if (rewriting && liveCount < stmts.size()) {
                List<HirExpr> src = copy != null ? copy : stmts;
                rewrites[0] += stmts.size() - liveCount;
                return new StmtsEval(new ArrayList<>(src.subList(0, liveCount)), lastLat);
            }
            return new StmtsEval(copy != null ? copy : stmts, lastLat);
        }

        Eval eval(HirExpr expr, Flow flow, boolean rewriting) {
            if (expr == null) {
                return new Eval(null, Lat.ofConst(null, PrimitiveKind.NONE));
            }
            return switch (expr) {
                case HirExpr.Const c -> evalConst(c, rewriting);
                case HirExpr.NameRead nr -> evalNameRead(nr, rewriting);
                case HirExpr.VarRead v -> evalVarRead(v, flow, rewriting);
                case HirExpr.Def d -> evalDef(d, flow, rewriting);
                case HirExpr.VarAssign a -> evalVarAssign(a, flow, rewriting);
                case HirExpr.Block b -> evalBlock(b, flow, rewriting);
                case HirExpr.If i -> SccpConditionRefiner.evalIf(this, i, flow, rewriting);
                case HirExpr.Match m -> SccpPatternRefiner.evalMatch(this, m, flow, rewriting);
                case HirExpr.While w -> evalWhile(w, flow, rewriting);
                case HirExpr.For f -> evalFor(f, flow, rewriting);
                case HirExpr.Try t -> evalTry(t, flow, rewriting);
                case HirExpr.Logic l -> SccpConditionRefiner.evalLogic(this, l, flow, rewriting);
                case HirExpr.Return r -> evalReturn(r, flow, rewriting);
                case HirExpr.Throw th -> evalThrow(th, flow, rewriting);
                case HirExpr.Break br -> evalBreak(br, flow, rewriting);
                case HirExpr.Continue co -> evalContinue(co, flow);
                case HirExpr.Annotation a when a.op() instanceof AnnotationOp.Narrow n ->
                        evalNarrow(a, n, flow, rewriting);
                case HirExpr.Intrinsic in ->
                        switch (in.op()) {
                            case HirIntrinsic.Range r ->
                                    HirBoundsTransfer.evalRange(this, in, r, flow, rewriting);
                            case HirIntrinsic.ArrayCreate ac ->
                                    HirBoundsTransfer.evalArrayCreate(
                                            this, in, ac, flow, rewriting);
                            case HirIntrinsic.ArrayOp op ->
                                    HirBoundsTransfer.evalArrayOp(this, in, op, flow, rewriting);
                            case HirIntrinsic.SliceOp so ->
                                    HirBoundsTransfer.evalSliceOp(this, in, so, flow, rewriting);
                            case HirIntrinsic.EnumOp eo -> {
                                HirExpr.Intrinsic cur =
                                        (HirExpr.Intrinsic) evalChildren(in, flow, rewriting);
                                HirExpr f =
                                        rewriting
                                                ? HirIntrinsicFolder.tryFoldIntrinsic(cur, module)
                                                : null;
                                if (f != null) {
                                    rewrites[0]++;
                                    yield eval(f, flow, true);
                                }
                                IntBounds eb = HirBoundsTransfer.enumOpBounds(eo, module);
                                yield new Eval(
                                        cur,
                                        eb != null
                                                ? Lat.ofBounds(eb, cur.meta().kind())
                                                : Lat.BOTTOM);
                            }
                            case HirIntrinsic.FlagSetOp fo -> {
                                HirExpr.Intrinsic cur =
                                        (HirExpr.Intrinsic) evalChildren(in, flow, rewriting);
                                HirExpr f = HirIntrinsicFolder.tryFoldFlagSetOp(cur, fo, module);
                                if (f != null) {
                                    if (rewriting) {
                                        rewrites[0]++;
                                        yield eval(f, flow, true);
                                    }
                                    Eval fe = eval(f, flow, false);
                                    yield new Eval(cur, fe.lat());
                                }
                                org.babblelang.ir.hir.HirFlagSetMeta fs = fo.flagSet();
                                Lat lat = Lat.BOTTOM;
                                if (fo.kind() == HirIntrinsic.FlagSetIntrinsicKind.SIZE) {
                                    lat =
                                            Lat.ofBounds(
                                                    IntBounds.of(0L, fs.constantCount()),
                                                    PrimitiveKind.INT);
                                } else if (fo.kind() == HirIntrinsic.FlagSetIntrinsicKind.BITS) {
                                    long all = fs.allMask();
                                    if (!fs.isWide() && all <= Integer.MAX_VALUE) {
                                        lat =
                                                Lat.ofBounds(
                                                        IntBounds.of(0L, all), PrimitiveKind.INT);
                                    } else if (fs.isWide() && all >= 0L) {
                                        lat =
                                                Lat.ofBounds(
                                                        IntBounds.of(0L, all), PrimitiveKind.LONG);
                                    }
                                }
                                yield new Eval(cur, lat);
                            }
                            default -> new Eval(evalChildren(in, flow, rewriting), Lat.BOTTOM);
                        };
                case HirExpr.TensorFusedKernel fk -> {
                    List<HirExpr> ni = evalExprList(fk.inputs(), null, flow, rewriting);
                    HirExpr out =
                            rewriting && ni != fk.inputs()
                                    ? new HirExpr.TensorFusedKernel(
                                            fk.dtypeName(),
                                            fk.steps(),
                                            ni,
                                            fk.reuseFirstUnique(),
                                            fk.meta())
                                    : fk;
                    yield new Eval(out, Lat.BOTTOM);
                }
                case HirExpr.Unary u -> HirBoundsTransfer.evalUnary(this, u, flow, rewriting);
                case HirExpr.Binary b -> HirBoundsTransfer.evalBinary(this, b, flow, rewriting);
                case HirExpr.Coerce c -> HirBoundsTransfer.evalCoerce(this, c, flow, rewriting);
                case HirExpr.As a ->
                        HirBoundsTransfer.evalAsOp(a, eval(a.left(), flow, rewriting), rewriting);
                case HirExpr.Call c ->
                        switch (c.target()) {
                            case HirCallTarget.Safe _ -> evalSafeCall(c, flow, rewriting);
                            case HirCallTarget.JavaMethod jm ->
                                    HirBoundsTransfer.evalJavaMethodCall(
                                            this, c, jm, flow, rewriting);
                            case HirCallTarget.CoreMethod cm ->
                                    HirBoundsTransfer.evalCoreMethodCall(
                                            this, c, cm, flow, rewriting);
                            case HirCallTarget.DirectBabble db ->
                                    evalDirectCall(
                                            c,
                                            db.externalTarget(),
                                            db.targetFunctionId(),
                                            flow,
                                            rewriting);
                            case HirCallTarget.DirectStaticMethod ds ->
                                    evalDirectCall(
                                            c,
                                            ds.externalTarget(),
                                            ds.targetFunctionId(),
                                            flow,
                                            rewriting);
                            case HirCallTarget.DirectThisMethod dt ->
                                    evalDirectCall(c, null, dt.targetFunctionId(), flow, rewriting);
                            default -> new Eval(evalChildren(c, flow, rewriting), Lat.BOTTOM);
                        };
                case HirExpr.FieldGet fg
                        when fg.target() instanceof HirFieldTarget.ModuleExport me ->
                        evalModuleExportGet(fg, me, flow, rewriting);
                case HirExpr.Literally l -> evalLiterally(l, flow);
                default -> new Eval(evalChildren(expr, flow, rewriting), Lat.BOTTOM);
            };
        }

        /**
         * {@code literally (...)} ({@code BIP048-D5}, {@code D6}): its body is analyzed (so what it
         * does to the flow stays sound) but never rewritten, its value is unknown, every variable
         * it touches is forgotten afterwards, and a return inside it leaves the function's return
         * bounds unknown (see {@code evalReturn}).
         */
        private Eval evalLiterally(HirExpr.Literally l, Flow flow) {
            literallyDepth++;
            eval(l.body(), flow, false);
            literallyDepth--;
            Set<Integer> touched = new HashSet<>();
            HirEffectAnalysis.collectModifiedVars(l.body(), touched);
            flow.removeAll(touched);
            return new Eval(l, Lat.BOTTOM);
        }

        private Eval evalModuleExportGet(
                HirExpr.FieldGet g, HirFieldTarget.ModuleExport me, Flow flow, boolean rewriting) {
            Eval recv = eval(g.receiver(), flow, rewriting);
            HirExpr.FieldGet cur =
                    (rewriting && recv.expr() != g.receiver())
                            ? HirExpr.FieldGet.moduleExport(recv.expr(), me.target(), g.meta())
                            : g;
            HirExpr folded = ModuleConstFolder.tryFoldModuleExportGet(cur, module, 2);
            if (folded != null) {
                return commitFold(cur, folded, rewriting);
            }
            return new Eval(cur, Lat.BOTTOM);
        }

        private Eval evalConst(HirExpr.Const c, boolean rewriting) {
            if (c.meta().wideningRank() >= 0) {
                HirExpr.Const widened =
                        HirConstFolder.applyWidening(c.value(), c.meta().kind(), c.meta());
                if (widened != null) {
                    return commitFold(c, widened, rewriting);
                }
            }
            return new Eval(c, Lat.ofConst(c.value(), c.meta().kind()));
        }

        private Eval evalNameRead(HirExpr.NameRead nr, boolean rewriting) {
            HirExpr folded = ModuleConstFolder.tryFoldLocalNameRead(nr, localConstDefs, module);
            if (folded != null) {
                return commitFold(nr, folded, rewriting);
            }
            PrimitiveKind k = nr.meta().kind();
            if (IntBounds.isDiscreteIntegral(k)) {
                return new Eval(nr, Lat.ofBounds(IntBounds.full(k), k));
            }
            return new Eval(nr, Lat.BOTTOM);
        }

        private Eval evalVarRead(HirExpr.VarRead v, Flow flow, boolean rewriting) {
            if (v.meta().checkedType() == null && SccpFlowState.isTrackable(v.var())) {
                Lat lat = flow.env.get(v.var().id());
                if (lat != null
                        && lat.isConst()
                        && lat.kind() == v.var().primitiveKind()
                        && lat.kind() == v.meta().kind()) {
                    HirExpr.Const folded =
                            HirConstFolder.applyWidening(lat.value(), lat.kind(), v.meta());
                    if (folded != null) {
                        return commitFold(v, folded, rewriting);
                    }
                }
                if (lat != null && lat.state() == LatState.RANGE_VAL) {
                    return new Eval(v, lat);
                }
                PrimitiveKind k = v.meta().kind();
                if (IntBounds.isDiscreteIntegral(k)) {
                    IntBounds b =
                            lat != null && lat.bounds() != null
                                    ? IntBounds.convert(lat.bounds(), v.var().primitiveKind(), k)
                                    : IntBounds.full(k);
                    HirExpr annotated = SccpFlowState.attachBounds(v, b, k, rewriting);
                    return new Eval(annotated, Lat.ofBounds(b, k));
                }
                if (lat != null) {
                    return new Eval(v, lat);
                }
            }
            PrimitiveKind k = v.meta().kind();
            if (IntBounds.isDiscreteIntegral(k)) {
                HirExpr clean = SccpFlowState.attachBounds(v, null, k, rewriting);
                return new Eval(clean, Lat.ofBounds(IntBounds.full(k), k));
            }
            return new Eval(v, Lat.BOTTOM);
        }

        private Eval evalDef(HirExpr.Def d, Flow flow, boolean rewriting) {
            Eval rhs = eval(d.value(), flow, rewriting);
            HirExpr.Def cur =
                    (rewriting && rhs.expr() != d.value())
                            ? new HirExpr.Def(d.name(), d.target(), d.var(), rhs.expr(), d.meta())
                            : d;
            if (SccpFlowState.isTrackable(d.var())) {
                flow.remove(d.var().id());
                boolean safeCheck =
                        d.meta().checkedType() == null || d.var().primitiveKind().isPrimitive();
                if (d.value() != null && safeCheck) {
                    SccpFlowState.storeVarFact(
                            d.var(), rhs, d.meta().wideningRank(), d.meta().line(), flow);
                }
            }
            return new Eval(cur, d.value() != null ? rhs.lat() : Lat.BOTTOM);
        }

        private Eval evalVarAssign(HirExpr.VarAssign a, Flow flow, boolean rewriting) {
            HirVar var = a.var();
            // Compound assignment evaluates the LHS value before evaluating RHS (e.g. x += (x = 10;
            // 2)).
            Lat oldLat =
                    (a.operator() != null
                                    && !"=".equals(a.operator())
                                    && SccpFlowState.isTrackable(var))
                            ? flow.env.get(var.id())
                            : null;
            IntBounds oldBounds =
                    (a.operator() != null
                                    && !"=".equals(a.operator())
                                    && SccpFlowState.isTrackable(var)
                                    && IntBounds.isDiscreteIntegral(var.primitiveKind()))
                            ? flow.boundsOfVar(var)
                            : null;
            Eval rhs = eval(a.value(), flow, rewriting);
            HirExpr.VarAssign cur =
                    (rewriting && rhs.expr() != a.value())
                            ? new HirExpr.VarAssign(
                                    var,
                                    a.operator(),
                                    rhs.expr(),
                                    a.targetText(),
                                    a.valueText(),
                                    a.meta())
                            : a;
            if (!flow.reachable) {
                return new Eval(cur, Lat.TOP);
            }
            if (!SccpFlowState.isTrackable(var)) {
                return new Eval(cur, Lat.BOTTOM);
            }
            boolean safeCheck = a.meta().checkedType() == null || var.primitiveKind().isPrimitive();
            if (a.operator() == null || "=".equals(a.operator())) {
                flow.remove(var.id());
                if (safeCheck) {
                    SccpFlowState.storeVarFact(
                            var, rhs, a.meta().wideningRank(), a.meta().line(), flow);
                    Lat stored = flow.env.getOrDefault(var.id(), Lat.BOTTOM);
                    return new Eval(cur, stored);
                }
                return new Eval(cur, Lat.BOTTOM);
            }
            HirExpr.BinaryOp bop = HirBoundsTransfer.compoundBinaryOp(a.operator());
            if (bop != null
                    && oldLat != null
                    && oldLat.isConst()
                    && rhs.lat().isConst()
                    && safeCheck
                    && oldLat.kind() == var.primitiveKind()) {
                ExprMeta binMeta = ExprMeta.of(a.meta().line(), var.primitiveKind());
                HirExpr folded =
                        HirConstFolder.tryFoldBinary(
                                new HirExpr.Binary(
                                        bop,
                                        synthConst(oldLat, a.meta().line()),
                                        synthConst(rhs.lat(), a.meta().line()),
                                        "",
                                        "",
                                        binMeta),
                                module);
                if (folded instanceof HirExpr.Const fc) {
                    flow.remove(var.id());
                    Lat stored = latOfConst(fc);
                    flow.putLat(var.id(), stored);
                    if (rewriting
                            && isPureNothrowTerminating(rhs.expr(), module)
                            && a.meta().wideningRank() < 0
                            && fc.meta().kind() == var.primitiveKind()) {
                        rewrites[0]++;
                        return new Eval(
                                new HirExpr.VarAssign(
                                        var, null, fc, a.targetText(), a.valueText(), a.meta()),
                                stored);
                    }
                    return new Eval(cur, stored);
                }
            }
            // Interval transfer for compound assignments on INT/LONG (e.g. `i += 1`).
            PrimitiveKind vk = var.primitiveKind();
            if (bop != null
                    && safeCheck
                    && oldBounds != null
                    && (vk == PrimitiveKind.INT || vk == PrimitiveKind.LONG)) {
                IntBounds rb = rhs.lat().boundsFor(cur.value().meta().kind());
                if (rb != null) {
                    IntBounds nextB = HirBoundsTransfer.evalArithBounds(bop, oldBounds, rb, vk);
                    flow.remove(var.id());
                    if (nextB == null) {
                        flow.reachable = false;
                        return new Eval(cur, Lat.TOP);
                    }
                    Lat stored = Lat.ofBounds(nextB, vk);
                    flow.putLat(var.id(), stored);
                    return new Eval(cur, stored);
                }
            }
            flow.remove(var.id());
            return new Eval(cur, Lat.BOTTOM);
        }

        private Eval evalBlock(HirExpr.Block b, Flow flow, boolean rewriting) {
            StmtsEval se = evalStatements(b.statements(), flow, rewriting);
            HirExpr.Block cur =
                    (rewriting && se.stmts() != b.statements())
                            ? new HirExpr.Block(
                                    se.stmts(),
                                    b.opensNamespaceScope(),
                                    b.declaredNames(),
                                    b.declaredVars(),
                                    b.innerWideningRank(),
                                    b.meta())
                            : b;
            Lat resLat = SccpLattice.coerceResultLat(se.lastLat(), b.innerWideningRank(), b.meta());
            if (rewriting
                    && cur.isTransparentSingleExpr()
                    && cur.statements().get(0) instanceof HirExpr.Const c) {
                rewrites[0]++;
                return new Eval(c, latOfConst(c));
            }
            PrimitiveKind bk = cur.meta().kind();
            HirExpr annotated =
                    SccpFlowState.attachBounds(cur, resLat.boundsFor(bk), bk, rewriting);
            return new Eval(annotated, resLat);
        }

        private Eval evalWhile(HirExpr.While w, Flow flow, boolean rewriting) {
            Eval entryCond = eval(w.cond(), flow.copy(), false);
            if (entryCond.lat().isConst() && !Truth.test(entryCond.lat().value())) {
                Eval nc = eval(w.cond(), flow, rewriting);
                Lat nullLat = Lat.ofConst(null, PrimitiveKind.NONE);
                if (rewriting
                        && w.meta().kind() == PrimitiveKind.NONE
                        && w.meta().wideningRank() < 0) {
                    HirExpr nullConst = new HirExpr.Const(null, w.meta());
                    rewrites[0]++;
                    if (nc.expr() instanceof HirExpr.Const
                            || isPureNothrowTerminating(nc.expr(), module)) {
                        return new Eval(nullConst, nullLat);
                    }
                    return new Eval(
                            new HirExpr.Block(
                                    List.of(nc.expr(), nullConst),
                                    false,
                                    new String[0],
                                    List.of(),
                                    -1,
                                    w.meta()),
                            nullLat);
                }
                return new Eval(w, nullLat);
            }

            Flow headerFlow = flow.copy();
            boolean converged = false;
            for (int iter = 0; iter < MAX_LOOP_FIXPOINT_ITERS; iter++) {
                Flow afterCond = headerFlow.copy();
                Eval cEval = eval(w.cond(), afterCond, false);
                if (cEval.lat().isConst() && !Truth.test(cEval.lat().value())) {
                    converged = true;
                    break;
                }
                Flow bodyFlow = afterCond.copy();
                SccpConditionRefiner.refineByCondition(w.cond(), true, bodyFlow, 0);
                if (!bodyFlow.reachable) {
                    converged = true;
                    break;
                }
                LoopCtx lctx = new LoopCtx();
                loops.push(lctx);
                eval(w.body(), bodyFlow, false);
                loops.pop();
                Flow backedge = Flow.join(bodyFlow, lctx.continueFlow);
                if (!backedge.reachable || !Flow.widenHeader(headerFlow, backedge)) {
                    converged = true;
                    break;
                }
            }
            if (!converged) {
                Set<Integer> mod = new HashSet<>();
                HirEffectAnalysis.collectModifiedVars(w.cond(), mod);
                HirEffectAnalysis.collectModifiedVars(w.body(), mod);
                headerFlow.removeAll(mod);
            }

            Flow afterCond = headerFlow.copy();
            Eval nc = eval(w.cond(), afterCond, rewriting);
            int guardId = nextGuardId[0]++;
            Flow bodyFlow = afterCond.copy();
            SccpConditionRefiner.refineByCondition(nc.expr(), true, bodyFlow, guardId);
            LoopCtx lctx = new LoopCtx();
            loops.push(lctx);
            Eval nb = eval(w.body(), bodyFlow, rewriting);
            loops.pop();

            boolean alwaysTrue = nc.lat().isConst() && Truth.test(nc.lat().value());
            boolean alwaysFalse = nc.lat().isConst() && !Truth.test(nc.lat().value());
            Flow exitFlow = afterCond.copy();
            if (!alwaysTrue) {
                SccpConditionRefiner.refineByCondition(nc.expr(), false, exitFlow, guardId);
            }
            flow.copyFrom(alwaysTrue ? lctx.breakFlow : Flow.join(exitFlow, lctx.breakFlow));
            Lat normalLat =
                    alwaysFalse
                            ? Lat.ofConst(null, PrimitiveKind.NONE)
                            : Lat.meet(Lat.ofConst(null, PrimitiveKind.NONE), nb.lat());
            Lat resLat =
                    lctx.breakFlow.reachable
                            ? (alwaysTrue ? lctx.breakVal : Lat.meet(normalLat, lctx.breakVal))
                            : normalLat;
            HirExpr.While rebuilt =
                    (rewriting && (nc.expr() != w.cond() || nb.expr() != w.body()))
                            ? new HirExpr.While(nc.expr(), nb.expr(), w.meta())
                            : w;
            return new Eval(rebuilt, resLat);
        }

        private Eval evalFor(HirExpr.For f, Flow flow, boolean rewriting) {
            Eval iterEval = f.iterable() != null ? eval(f.iterable(), flow, rewriting) : null;
            HirExpr ni = iterEval != null ? iterEval.expr() : null;
            HirExpr.CountedRangeLoop cr = f.countedRange();
            HirExpr.CountedRangeLoop ncr = cr;
            HirRangeBounds loopRangeBounds = null;
            if (cr != null) {
                Eval startEval = eval(cr.start(), flow, rewriting);
                Eval endEval = eval(cr.end(), flow, rewriting);
                Eval stepEval = cr.step() != null ? eval(cr.step(), flow, rewriting) : null;
                HirExpr ns = startEval.expr();
                HirExpr ne = endEval.expr();
                HirExpr nk = stepEval != null ? stepEval.expr() : null;
                PrimitiveKind stepKind =
                        cr.elemKind() == PrimitiveKind.LONG
                                ? PrimitiveKind.LONG
                                : PrimitiveKind.INT;
                IntBounds stB = stepEval != null ? stepEval.lat().boundsFor(stepKind) : null;
                if (nk != null && stB != null && stB.isPositive()) {
                    nk = SccpFlowState.anchorIfGuarded(nk, cr.step(), flow, rewriting);
                }
                if (rewriting && (ns != cr.start() || ne != cr.end() || nk != cr.step())) {
                    ncr =
                            new HirExpr.CountedRangeLoop(
                                    ns, ne, nk, cr.inclusive(), cr.descending(), cr.elemKind());
                }
                if (flow.reachable && IntBounds.isDiscreteIntegral(cr.elemKind())) {
                    IntBounds loB = startEval.lat().boundsFor(cr.elemKind());
                    IntBounds hiB = endEval.lat().boundsFor(cr.elemKind());
                    HirRangeBounds.ArrayEndMargin endM =
                            HirRangeBounds.detectSymbolicArrayEndMargin(
                                    ne, cr.inclusive(), flow.arrayLenVar);
                    loopRangeBounds =
                            HirRangeBounds.of(
                                    loB,
                                    hiB,
                                    cr.inclusive(),
                                    stB,
                                    cr.elemKind(),
                                    endM != null ? endM.arrVarId() : null,
                                    endM != null ? endM.margin() : 0L);
                    // Fold statically empty pure counted-range loops directly to null.
                    if (loopRangeBounds != null
                            && loopRangeBounds.guaranteedEmpty()
                            && (stB == null || stB.isPositive())
                            && f.meta().kind() == PrimitiveKind.NONE
                            && f.meta().wideningRank() < 0
                            && f.meta().checkedType() == null
                            && isPureNothrowTerminating(ns, module)
                            && isPureNothrowTerminating(ne, module)
                            && (nk == null || isPureNothrowTerminating(nk, module))) {
                        Lat nullLat = Lat.ofConst(null, PrimitiveKind.NONE);
                        if (rewriting) {
                            rewrites[0]++;
                            return new Eval(new HirExpr.Const(null, f.meta()), nullLat);
                        }
                        return new Eval(f, nullLat);
                    }
                }
            } else if (iterEval != null && iterEval.lat().state() == LatState.RANGE_VAL) {
                loopRangeBounds = iterEval.lat().rangeBounds();
            }
            if (!flow.reachable) return new Eval(f, Lat.TOP);
            if (loopRangeBounds != null && loopRangeBounds.symbolicArrVarId() != null) {
                Set<Integer> bodyAndStepMod = new HashSet<>();
                SccpFlowState.collectModifiedVars(f.body(), bodyAndStepMod);
                if (cr != null && cr.step() != null) {
                    SccpFlowState.collectModifiedVarsExpr(cr.step(), bodyAndStepMod);
                }
                if (bodyAndStepMod.contains(loopRangeBounds.symbolicArrVarId())) {
                    loopRangeBounds = loopRangeBounds.withoutSymbolicArr();
                }
            }

            Flow headerFlow = flow.copy();
            if (f.loopVar() != null) headerFlow.remove(f.loopVar().id());
            boolean converged = false;
            for (int iter = 0; iter < MAX_LOOP_FIXPOINT_ITERS; iter++) {
                LoopCtx lctx = new LoopCtx();
                loops.push(lctx);
                Flow bodyFlow = headerFlow.copy();
                SccpFlowState.bindForLoopVar(f, loopRangeBounds, bodyFlow);
                evalStatements(f.body(), bodyFlow, false);
                loops.pop();
                Flow backedge = Flow.join(bodyFlow, lctx.continueFlow);
                if (!backedge.reachable || !Flow.widenHeader(headerFlow, backedge)) {
                    converged = true;
                    break;
                }
            }
            if (!converged) {
                Set<Integer> mod = new HashSet<>();
                SccpFlowState.collectModifiedVars(f.body(), mod);
                headerFlow.removeAll(mod);
            }
            LoopCtx lctx = new LoopCtx();
            loops.push(lctx);
            Flow bodyFlow = headerFlow.copy();
            SccpFlowState.bindForLoopVar(f, loopRangeBounds, bodyFlow);
            StmtsEval nb = evalStatements(f.body(), bodyFlow, rewriting);
            loops.pop();
            flow.copyFrom(Flow.join(headerFlow, lctx.breakFlow));
            HirExpr.For rebuilt =
                    (rewriting && (ni != f.iterable() || ncr != cr || nb.stmts() != f.body()))
                            ? new HirExpr.For(
                                    ni,
                                    f.target(),
                                    f.loopVar(),
                                    f.bodyDeclaredVars(),
                                    nb.stmts(),
                                    f.bodyWideningRank(),
                                    f.elemSamTarget(),
                                    ncr,
                                    f.meta())
                            : f;
            return new Eval(rebuilt, Lat.BOTTOM);
        }

        private Eval evalTry(HirExpr.Try t, Flow flow, boolean rewriting) {
            Set<Integer> tryMod = new HashSet<>();
            SccpFlowState.collectModifiedVars(t.tryBody(), tryMod);
            Set<Integer> catchMod = new HashSet<>();
            for (HirExpr.HirCatch cc : t.catches())
                SccpFlowState.collectModifiedVars(cc.body(), catchMod);
            Set<Integer> finMod = new HashSet<>();
            if (t.hasFinally()) SccpFlowState.collectModifiedVars(t.finallyBody(), finMod);

            Flow tryFlow = flow.copy();
            StmtsEval ntb = evalStatements(t.tryBody(), tryFlow, rewriting);
            Flow joined = tryFlow.reachable ? tryFlow.copy() : Flow.unreachable();
            Lat resLat =
                    tryFlow.reachable
                            ? SccpLattice.coerceResultLat(
                                    ntb.lastLat(), t.tryWideningRank(), t.meta())
                            : Lat.TOP;

            List<HirExpr.HirCatch> ncs = null;
            for (int idx = 0; idx < t.catches().size(); idx++) {
                HirExpr.HirCatch cc = t.catches().get(idx);
                Flow catchFlow = flow.copy();
                catchFlow.removeAll(tryMod);
                if (cc.var() != null) catchFlow.remove(cc.var().id());
                StmtsEval ncb = evalStatements(cc.body(), catchFlow, rewriting);
                if (catchFlow.reachable) {
                    joined = Flow.join(joined, catchFlow);
                    resLat =
                            Lat.meet(
                                    resLat,
                                    SccpLattice.coerceResultLat(
                                            ncb.lastLat(), cc.wideningRank(), t.meta()));
                }
                if (rewriting && ncb.stmts() != cc.body()) {
                    if (ncs == null) ncs = new ArrayList<>(t.catches());
                    ncs.set(
                            idx,
                            new HirExpr.HirCatch(
                                    cc.var(),
                                    cc.target(),
                                    ncb.stmts(),
                                    cc.declaredVars(),
                                    cc.opensNamespaceScope(),
                                    cc.declaredNames(),
                                    cc.wideningRank(),
                                    cc.line()));
                }
            }

            List<HirExpr> nfb = t.finallyBody();
            if (t.hasFinally()) {
                Flow finIn = flow.copy();
                finIn.removeAll(tryMod);
                finIn.removeAll(catchMod);
                StmtsEval finEval = evalStatements(t.finallyBody(), finIn, rewriting);
                nfb = finEval.stmts();
                if (!finMod.isEmpty()) {
                    for (LoopCtx lc : loops) {
                        lc.breakFlow.removeAll(finMod);
                        lc.continueFlow.removeAll(finMod);
                    }
                }
                if (!finIn.reachable) {
                    flow.reachable = false;
                    flow.env.clear();
                } else {
                    joined.removeAll(finMod);
                    for (int id : finMod) {
                        Lat fv = finIn.env.get(id);
                        if (fv != null && fv.state() != LatState.BOTTOM) joined.putLat(id, fv);
                    }
                    flow.copyFrom(joined);
                }
            } else {
                flow.copyFrom(joined);
            }

            HirExpr.Try rebuilt =
                    (rewriting
                                    && (ntb.stmts() != t.tryBody()
                                            || ncs != null
                                            || nfb != t.finallyBody()))
                            ? new HirExpr.Try(
                                    ntb.stmts(),
                                    t.tryDeclaredVars(),
                                    t.tryOpensNamespaceScope(),
                                    t.tryDeclaredNames(),
                                    t.tryWideningRank(),
                                    ncs != null ? ncs : t.catches(),
                                    nfb,
                                    t.finallyDeclaredVars(),
                                    t.finallyOpensNamespaceScope(),
                                    t.finallyDeclaredNames(),
                                    t.finallyNothrow(),
                                    t.hasFinally(),
                                    t.meta())
                            : t;
            return new Eval(rebuilt, resLat);
        }

        private Eval evalSafeCall(HirExpr.Call sc, Flow flow, boolean rewriting) {
            Eval recv = eval(sc.receiver(), flow, rewriting);
            if (!flow.reachable) return new Eval(sc, Lat.TOP);
            Flow argFlow = flow.copy();
            List<HirCallArg> newArgs = null;
            for (int i = 0; i < sc.args().size(); i++) {
                HirCallArg a = sc.args().get(i);
                Eval av = eval(a.value(), argFlow, rewriting);
                if (rewriting && av.expr() != a.value()) {
                    if (newArgs == null) newArgs = new ArrayList<>(sc.args());
                    newArgs.set(i, a.withValue(av.expr()));
                }
            }
            flow.copyFrom(Flow.join(flow, argFlow));
            HirExpr out =
                    rewriting
                            ? sc.withReceiverAndArgs(
                                    recv.expr(), newArgs != null ? newArgs : sc.args())
                            : sc;
            return new Eval(out, Lat.BOTTOM);
        }

        private Eval evalReturn(HirExpr.Return r, Flow flow, boolean rewriting) {
            Eval v = eval(r.value(), flow, rewriting);
            if (flow.reachable) {
                recordReturnLat(v.lat(), -1);
                accReturnUnknown |= literallyDepth > 0; // BIP048-D5: no bounds out of literally
            }
            flow.reachable = false;
            return new Eval(
                    rewriting && v.expr() != r.value() ? new HirExpr.Return(v.expr(), r.meta()) : r,
                    Lat.TOP);
        }

        private Eval evalThrow(HirExpr.Throw th, Flow flow, boolean rewriting) {
            Eval v = eval(th.value(), flow, rewriting);
            flow.reachable = false;
            return new Eval(
                    rewriting && v.expr() != th.value()
                            ? new HirExpr.Throw(v.expr(), th.isJavaThrowable(), th.meta())
                            : th,
                    Lat.TOP);
        }

        private Eval evalBreak(HirExpr.Break br, Flow flow, boolean rewriting) {
            Eval v = br.value() != null ? eval(br.value(), flow, rewriting) : null;
            if (!loops.isEmpty() && flow.reachable) {
                LoopCtx lc = loops.peek();
                lc.breakFlow = Flow.join(lc.breakFlow, flow);
                lc.breakVal =
                        Lat.meet(
                                lc.breakVal,
                                v != null ? v.lat() : Lat.ofConst(null, PrimitiveKind.NONE));
            }
            flow.reachable = false;
            return new Eval(
                    rewriting && v != null && v.expr() != br.value()
                            ? new HirExpr.Break(v.expr(), br.meta())
                            : br,
                    Lat.TOP);
        }

        private Eval evalContinue(HirExpr.Continue co, Flow flow) {
            if (!loops.isEmpty() && flow.reachable) {
                loops.peek().continueFlow = Flow.join(loops.peek().continueFlow, flow);
            }
            flow.reachable = false;
            return new Eval(co, Lat.TOP);
        }

        private Eval evalNarrow(
                HirExpr.Annotation a, AnnotationOp.Narrow n, Flow flow, boolean rewriting) {
            // Re-evaluate previous BOUNDS anchors fresh from their operand so bounds never go
            // stale.
            if (n.narrowKind() == HirExpr.NarrowKind.BOUNDS) {
                Eval op = eval(a.operand(), flow, rewriting);
                HirExpr.Annotation oa = rewriting ? HirMatchers.asNarrow(op.expr()) : null;
                if (oa != null
                        && HirMatchers.narrow(oa).narrowKind() == HirExpr.NarrowKind.BOUNDS
                        && oa.operand().equals(a.operand())
                        && oa.meta().equals(a.meta())) {
                    return new Eval(a, op.lat());
                }
                return op;
            }
            Eval op = eval(a.operand(), flow, rewriting);
            return new Eval(
                    rewriting && op.expr() != a.operand() ? a.withOperand(op.expr()) : a,
                    Lat.BOTTOM);
        }

        Eval finishIntegralMetaEval(HirExpr call) {
            PrimitiveKind rk = call.meta().kind();
            if (IntBounds.isDiscreteIntegral(rk)) {
                IntBounds axB = call.meta().bounds();
                return new Eval(call, Lat.ofBounds(axB != null ? axB : IntBounds.full(rk), rk));
            }
            return new Eval(call, Lat.BOTTOM);
        }

        private List<HirExpr> evalExprList(
                List<HirExpr> args, List<Eval> outEvals, Flow flow, boolean rewriting) {
            List<HirExpr> newArgs = null;
            for (int i = 0; i < args.size(); i++) {
                HirExpr old = args.get(i);
                Eval ev = eval(old, flow, rewriting);
                if (outEvals != null) outEvals.add(ev);
                if (rewriting && ev.expr() != old) {
                    if (newArgs == null) newArgs = new ArrayList<>(args);
                    newArgs.set(i, ev.expr());
                }
            }
            return newArgs != null ? newArgs : args;
        }

        List<HirCallArg> evalCallArgList(
                List<HirCallArg> args, List<Eval> outEvals, Flow flow, boolean rewriting) {
            List<HirCallArg> newArgs = null;
            for (int i = 0; i < args.size(); i++) {
                HirCallArg old = args.get(i);
                Eval ev = eval(old.value(), flow, rewriting);
                if (outEvals != null) outEvals.add(ev);
                if (rewriting && ev.expr() != old.value()) {
                    if (newArgs == null) newArgs = new ArrayList<>(args);
                    newArgs.set(i, old.withValue(ev.expr()));
                }
            }
            return newArgs != null ? newArgs : args;
        }

        private Eval finishDirectCallEval(
                HirExpr call,
                LoweringTargets.ExportedFunctionTarget ext,
                int targetFnId,
                boolean rewriting) {
            PrimitiveKind rk = call.meta().kind();
            if (IntBounds.isDiscreteIntegral(rk) && call.meta().wideningRank() < 0) {
                IntBounds retB =
                        ext != null
                                ? ext.returnBounds()
                                : (targetFnId >= 0 ? fnReturnBounds.get(targetFnId) : null);
                if (retB == null) retB = call.meta().bounds();
                if (retB != null) {
                    return new Eval(
                            SccpFlowState.attachBounds(call, retB, rk, rewriting),
                            Lat.ofBounds(retB, rk));
                }
                return new Eval(call, Lat.ofBounds(IntBounds.full(rk), rk));
            }
            return new Eval(call, Lat.BOTTOM);
        }

        private Eval evalDirectCall(
                HirExpr.Call c,
                LoweringTargets.ExportedFunctionTarget ext,
                int targetFnId,
                Flow flow,
                boolean rewriting) {
            HirExpr newRecv =
                    c.receiver() != null ? eval(c.receiver(), flow, rewriting).expr() : null;
            List<HirCallArg> na = evalCallArgList(c.args(), null, flow, rewriting);
            HirExpr.Call call = rewriting ? c.withReceiverAndArgs(newRecv, na) : c;
            return finishDirectCallEval(call, ext, targetFnId, rewriting);
        }

        Eval commitFold(HirExpr cur, HirExpr fc, boolean rewriting) {
            Lat lat = fc instanceof HirExpr.Const c ? latOfConst(c) : Lat.BOTTOM;
            if (rewriting) {
                rewrites[0]++;
                return new Eval(fc, lat);
            }
            return new Eval(cur, lat);
        }

        Eval commitPureFold(HirExpr cur, HirExpr.Const fc, boolean rewriting) {
            if (rewriting && isPureNothrowTerminating(cur, module)) {
                rewrites[0]++;
                return new Eval(fc, latOfConst(fc));
            }
            return new Eval(cur, latOfConst(fc));
        }

        private HirExpr evalChildren(HirExpr expr, Flow flow, boolean rewriting) {
            if (!rewriting) {
                expr.forEachChild(c -> eval(c, flow, false));
                return expr;
            }
            return expr.mapChildren(c -> eval(c, flow, true).expr());
        }

        static HirExpr.Const synthConst(Lat lat, int line) {
            return new HirExpr.Const(lat.value(), ExprMeta.of(line, lat.kind()));
        }

        static Lat latOfConst(HirExpr.Const c) {
            return c != null ? Lat.ofConst(c.value(), c.meta().kind()) : Lat.BOTTOM;
        }
    }
}
