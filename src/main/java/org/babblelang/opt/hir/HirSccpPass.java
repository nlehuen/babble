package org.babblelang.opt.hir;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.IntBounds;
import org.babblelang.analysis.IntBounds.CmpOp;
import org.babblelang.analysis.LoweringTargets;
import org.babblelang.analysis.PrimitiveKind;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirPattern;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirPass;
import org.babblelang.opt.HirPurity;
import org.babblelang.opt.HirRewriter;
import org.babblelang.opt.PassContext;
import org.babblelang.opt.hir.HirSccpBounds.Flow;
import org.babblelang.opt.hir.HirSccpBounds.Lat;
import org.babblelang.opt.hir.HirSccpBounds.LatState;
import org.babblelang.opt.hir.HirSccpBounds.PatternMatchResult;
import org.babblelang.runtime.jvm.Truth;

/**
 * Structured Conditional Value-Range &amp; Constant Propagation ({@code HirSccpPass} / CVRP) over
 * typed {@link HirModule} ({@code BIP039-D6}, {@code BIP039-I3}, {@code BIP047-I2}, {@code
 * BIP047-D11}).
 *
 * <p>Unifies constant propagation with the wraparound-sound {@link IntBounds} ({@code [min, max] \
 * holes}) domain, discrete {@code BIP031} range-literal bound derivation ({@link HirRangeBounds}),
 * and lightweight symbolic array-length upper bounds ({@code 0 <= i < arr.size()}) across branches,
 * {@code match} arms, loops (via threshold widening), and {@code try/catch/finally}.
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
        Map<Integer, IntBounds> fnReturnBounds = new HashMap<>();
        // Pre-summarize return IntBounds for non-namespace discrete-integral functions
        // (BIP047-D17).
        for (HirFunction fn : module.functions().values()) {
            if (!fn.namespaceScope() && IntBounds.isDiscreteIntegral(fn.returnKind())) {
                Runner r = new Runner(module, fnReturnBounds, rewrites);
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
                            Runner r = new Runner(module, fnReturnBounds, rewrites);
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
                            return r.runBody(stmts);
                        },
                        expr ->
                                new Runner(module, fnReturnBounds, rewrites)
                                        .eval(expr, new Flow(), true)
                                        .expr(),
                        module::nextVarId);
        updated = HirSccpBounds.publishExportedReturnBounds(updated, fnReturnBounds);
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

    private static final class Runner {
        private final HirModule module;
        private final Map<Integer, IntBounds> fnReturnBounds;
        private final int[] rewrites;
        private final Deque<LoopCtx> loops = new ArrayDeque<>();
        private final int[] nextGuardId = {1000};
        private PrimitiveKind trackingReturnKind;
        private IntBounds accReturnBounds;
        private boolean accReturnUnknown;

        Runner(HirModule module, Map<Integer, IntBounds> fnReturnBounds, int[] rewrites) {
            this.module = module;
            this.fnReturnBounds = fnReturnBounds;
            this.rewrites = rewrites;
        }

        List<HirExpr> runBody(List<HirExpr> stmts) {
            return evalStatements(stmts, new Flow(), true).stmts();
        }

        List<HirExpr> runFunctionBody(HirFunction fn, List<HirExpr> stmts) {
            trackingReturnKind = fn.returnKind();
            accReturnBounds = null;
            accReturnUnknown = false;
            Flow flow = new Flow();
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
                    HirSccpBounds.coerceResultLat(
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
                case HirExpr.VarRead v -> evalVarRead(v, flow, rewriting);
                case HirExpr.Def d -> evalDef(d, flow, rewriting);
                case HirExpr.VarAssign a -> evalVarAssign(a, flow, rewriting);
                case HirExpr.Block b -> evalBlock(b, flow, rewriting);
                case HirExpr.If i -> evalIf(i, flow, rewriting);
                case HirExpr.Match m -> evalMatch(m, flow, rewriting);
                case HirExpr.While w -> evalWhile(w, flow, rewriting);
                case HirExpr.For f -> evalFor(f, flow, rewriting);
                case HirExpr.Try t -> evalTry(t, flow, rewriting);
                case HirExpr.Logic l -> evalLogic(l, flow, rewriting);
                case HirExpr.SafeCall sc -> evalSafeCall(sc, flow, rewriting);
                case HirExpr.Return r -> evalReturn(r, flow, rewriting);
                case HirExpr.Throw th -> evalThrow(th, flow, rewriting);
                case HirExpr.Break br -> evalBreak(br, flow, rewriting);
                case HirExpr.Continue co -> evalContinue(co, flow);
                case HirExpr.Narrow n -> evalNarrow(n, flow, rewriting);
                case HirExpr.Range r -> evalRange(r, flow, rewriting);
                case HirExpr.ArrayCreate ac -> evalArrayCreate(ac, flow, rewriting);
                case HirExpr.ArrayOp op -> evalArrayOp(op, flow, rewriting);
                case HirExpr.Unary u -> evalUnary(u, flow, rewriting);
                case HirExpr.Binary b -> evalBinary(b, flow, rewriting);
                case HirExpr.Convert cv -> evalConvert(cv, flow, rewriting);
                case HirExpr.Widen w -> evalWiden(w, flow, rewriting);
                case HirExpr.JavaMethodCall jm -> evalJavaMethodCall(jm, flow, rewriting);
                case HirExpr.CoreMethodCall cm -> evalCoreMethodCall(cm, flow, rewriting);
                case HirExpr.DirectBabbleCall dc -> evalDirectBabbleCall(dc, flow, rewriting);
                case HirExpr.DirectStaticMethodCall sc ->
                        evalDirectStaticMethodCall(sc, flow, rewriting);
                case HirExpr.DirectThisMethodCall mc ->
                        evalDirectThisMethodCall(mc, flow, rewriting);
                case HirExpr.ModuleExportGet meg -> evalModuleExportGet(meg, flow, rewriting);
                case HirExpr.Literally l -> evalLiterally(l, flow);
                default -> new Eval(evalChildren(expr, flow, rewriting), Lat.BOTTOM);
            };
        }

        /**
         * {@code literally (...)} ({@code BIP048-D5}, {@code D6}): its body is analyzed (so what it
         * does to the flow stays sound) but never rewritten, its value is unknown, every variable
         * it touches is forgotten afterwards, and a return inside it leaves the function's return
         * bounds unknown.
         */
        private Eval evalLiterally(HirExpr.Literally l, Flow flow) {
            eval(l.body(), flow, false);
            Set<Integer> touched = new HashSet<>();
            HirPurity.collectModifiedVars(l.body(), touched);
            flow.removeAll(touched);
            if (containsReturn(l.body())) {
                accReturnUnknown = true;
            }
            return new Eval(l, Lat.BOTTOM);
        }

        private static boolean containsReturn(HirExpr expr) {
            if (expr == null) {
                return false;
            }
            if (expr instanceof HirExpr.Return) {
                return true;
            }
            boolean[] found = {false};
            HirRewriter.rewriteChildren(
                    expr,
                    c -> {
                        if (!found[0] && containsReturn(c)) {
                            found[0] = true;
                        }
                        return c;
                    });
            return found[0];
        }

        private Eval evalModuleExportGet(HirExpr.ModuleExportGet g, Flow flow, boolean rewriting) {
            Eval recv = eval(g.receiver(), flow, rewriting);
            HirExpr.ModuleExportGet cur =
                    (rewriting && recv.expr() != g.receiver())
                            ? new HirExpr.ModuleExportGet(recv.expr(), g.target(), g.meta())
                            : g;
            HirExpr.Const folded = HirConstFolder.tryFoldModuleExportGet(cur, module);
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

        private Eval evalVarRead(HirExpr.VarRead v, Flow flow, boolean rewriting) {
            if (v.meta().checkedType() == null && HirSccpBounds.isTrackable(v.var())) {
                Lat lat = flow.env.get(v.var().id());
                if (lat != null && lat.isConst() && lat.kind() == v.var().primitiveKind()) {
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
                    HirExpr annotated = HirSccpBounds.attachBounds(v, b, k, rewriting);
                    return new Eval(annotated, Lat.ofBounds(b, k));
                }
                if (lat != null) {
                    return new Eval(v, lat);
                }
            }
            PrimitiveKind k = v.meta().kind();
            if (IntBounds.isDiscreteIntegral(k)) {
                HirExpr clean = HirSccpBounds.attachBounds(v, null, k, rewriting);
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
            if (HirSccpBounds.isTrackable(d.var())) {
                flow.remove(d.var().id());
                boolean safeCheck =
                        d.meta().checkedType() == null || d.var().primitiveKind().isPrimitive();
                if (d.value() != null && safeCheck) {
                    HirSccpBounds.storeVarFact(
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
                                    && HirSccpBounds.isTrackable(var))
                            ? flow.env.get(var.id())
                            : null;
            IntBounds oldBounds =
                    (a.operator() != null
                                    && !"=".equals(a.operator())
                                    && HirSccpBounds.isTrackable(var)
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
            if (!HirSccpBounds.isTrackable(var)) {
                return new Eval(cur, Lat.BOTTOM);
            }
            boolean safeCheck = a.meta().checkedType() == null || var.primitiveKind().isPrimitive();
            if (a.operator() == null || "=".equals(a.operator())) {
                flow.remove(var.id());
                if (safeCheck) {
                    HirSccpBounds.storeVarFact(
                            var, rhs, a.meta().wideningRank(), a.meta().line(), flow);
                    Lat stored = flow.env.getOrDefault(var.id(), Lat.BOTTOM);
                    return new Eval(cur, stored);
                }
                return new Eval(cur, Lat.BOTTOM);
            }
            HirExpr.BinaryOp bop = HirSccpBounds.compoundBinaryOp(a.operator());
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
                            && HirPurity.isPureNothrowTerminating(rhs.expr(), module)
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
                    IntBounds nextB = HirSccpBounds.evalArithBounds(bop, oldBounds, rb, vk);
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
            Lat resLat =
                    HirSccpBounds.coerceResultLat(se.lastLat(), b.innerWideningRank(), b.meta());
            if (rewriting
                    && cur.isTransparentSingleExpr()
                    && cur.statements().get(0) instanceof HirExpr.Const c) {
                rewrites[0]++;
                return new Eval(c, latOfConst(c));
            }
            return new Eval(cur, resLat);
        }

        private Eval evalIf(HirExpr.If i, Flow flow, boolean rewriting) {
            Eval cond = eval(i.cond(), flow, rewriting);
            if (!flow.reachable) {
                return new Eval(
                        rewriting && cond.expr() != i.cond()
                                ? new HirExpr.If(
                                        cond.expr(), i.thenBranch(), i.elseBranch(), i.meta())
                                : i,
                        Lat.TOP);
            }
            if (cond.lat().isConst()) {
                return foldKnownIf(i, cond, Truth.test(cond.lat().value()), flow, rewriting);
            }

            int guardId = nextGuardId[0]++;
            Flow thenFlow = flow.copy();
            Flow elseFlow = flow.copy();
            HirSccpBounds.refineByCondition(cond.expr(), true, thenFlow, guardId);
            HirSccpBounds.refineByCondition(cond.expr(), false, elseFlow, guardId);
            if (!thenFlow.reachable && elseFlow.reachable) {
                return foldKnownIf(i, cond, false, flow, rewriting);
            }
            if (thenFlow.reachable && !elseFlow.reachable) {
                return foldKnownIf(i, cond, true, flow, rewriting);
            }

            Eval thenRes = eval(i.thenBranch(), thenFlow, rewriting);
            Eval elseRes =
                    i.elseBranch() != null
                            ? eval(i.elseBranch(), elseFlow, rewriting)
                            : new Eval(null, Lat.ofConst(null, PrimitiveKind.NONE));
            flow.copyFrom(Flow.join(thenFlow, elseFlow));
            Lat thenLat =
                    thenFlow.reachable
                            ? HirSccpBounds.coerceResultLat(thenRes.lat(), -1, i.meta())
                            : Lat.TOP;
            Lat elseLat =
                    elseFlow.reachable
                            ? HirSccpBounds.coerceResultLat(elseRes.lat(), -1, i.meta())
                            : Lat.TOP;
            Lat resLat = Lat.meet(thenLat, elseLat);
            if (!rewriting) return new Eval(i, resLat);
            HirExpr.If rebuilt =
                    (cond.expr() == i.cond()
                                    && thenRes.expr() == i.thenBranch()
                                    && elseRes.expr() == i.elseBranch())
                            ? i
                            : new HirExpr.If(cond.expr(), thenRes.expr(), elseRes.expr(), i.meta());
            if (resLat.isConst()
                    && i.meta().checkedType() == null
                    && HirPurity.isPureNothrowTerminating(rebuilt, module)) {
                HirExpr.Const folded =
                        HirConstFolder.convertConstToKind(
                                resLat.value(), resLat.kind(), i.meta().kind(), i.meta());
                if (folded != null) {
                    rewrites[0]++;
                    return new Eval(folded, latOfConst(folded));
                }
            }
            return new Eval(rebuilt, resLat);
        }

        private Eval foldKnownIf(
                HirExpr.If i, Eval cond, boolean takeThen, Flow flow, boolean rewriting) {
            HirExpr rawChosen = takeThen ? i.thenBranch() : i.elseBranch();
            Eval chosen =
                    rawChosen != null
                            ? eval(rawChosen, flow, rewriting)
                            : new Eval(null, Lat.ofConst(null, PrimitiveKind.NONE));
            Lat resLat = HirSccpBounds.coerceResultLat(chosen.lat(), -1, i.meta());
            if (!rewriting) return new Eval(i, resLat);
            HirExpr adapted = HirConstFolder.adaptIfBranch(chosen.expr(), i.meta());
            if (adapted != null) {
                if (cond.expr() instanceof HirExpr.Const
                        || HirPurity.isPureNothrowTerminating(cond.expr(), module)) {
                    rewrites[0]++;
                    return new Eval(adapted, resLat);
                }
                if (adapted.meta().kind() == i.meta().kind()
                        && adapted.meta().wideningRank() < 0
                        && i.meta().wideningRank() < 0) {
                    rewrites[0]++;
                    return new Eval(
                            new HirExpr.Block(
                                    List.of(cond.expr(), adapted),
                                    false,
                                    new String[0],
                                    List.of(),
                                    -1,
                                    i.meta()),
                            resLat);
                }
            }
            HirExpr nt = takeThen ? chosen.expr() : i.thenBranch();
            HirExpr ne = takeThen ? i.elseBranch() : chosen.expr();
            HirExpr.If rebuilt =
                    (cond.expr() == i.cond() && nt == i.thenBranch() && ne == i.elseBranch())
                            ? i
                            : new HirExpr.If(cond.expr(), nt, ne, i.meta());
            return new Eval(rebuilt, resLat);
        }

        private Eval evalMatch(HirExpr.Match m, Flow flow, boolean rewriting) {
            Eval scrut = eval(m.scrutinee(), flow, rewriting);
            if (!flow.reachable) return new Eval(m, Lat.TOP);
            if (scrut.lat().isConst()
                    && m.meta().checkedType() == null
                    && scrut.expr() instanceof HirExpr.Const) {
                HirExpr folded =
                        HirConstFolder.tryFoldConstMatch(
                                synthConst(scrut.lat(), m.meta().line()), m, module);
                if (folded != null && !(folded instanceof HirExpr.Match)) {
                    Eval armRes = eval(folded, flow, rewriting);
                    if (rewriting) rewrites[0]++;
                    return new Eval(
                            armRes.expr(),
                            HirSccpBounds.coerceResultLat(armRes.lat(), -1, m.meta()));
                }
            }

            PrimitiveKind scrutKind = m.scrutinee().meta().kind();
            boolean trackIntegral = IntBounds.isDiscreteIntegral(scrutKind);
            IntBounds remaining = trackIntegral ? scrut.lat().boundsFor(scrutKind) : null;
            HirExpr unwrappedScrut = HirRangeBounds.unwrap(scrut.expr());
            HirVar scrutVar =
                    (unwrappedScrut instanceof HirExpr.VarRead vr
                                    && HirSccpBounds.isTrackable(vr.var()))
                            ? vr.var()
                            : null;

            boolean changed = rewriting && scrut.expr() != m.scrutinee();
            List<HirExpr.MatchArm> narms = new ArrayList<>(m.arms().size());
            Flow joined = Flow.unreachable();
            Lat resLat = Lat.TOP;
            boolean exhaustivelyCovered = false;

            for (HirExpr.MatchArm arm : m.arms()) {
                if (exhaustivelyCovered) {
                    if (rewriting) {
                        changed = true;
                        rewrites[0]++;
                    }
                    continue;
                }
                HirPattern np =
                        HirRewriter.rewritePattern(
                                arm.pattern(), child -> eval(child, flow.copy(), rewriting).expr());
                PatternMatchResult cls =
                        trackIntegral
                                ? HirSccpBounds.classifyIntegralPattern(
                                        np, remaining, scrutKind, flow)
                                : PatternMatchResult.MAYBE;
                if (cls == PatternMatchResult.NEVER
                        && HirPurity.isPatternPureNothrowTerminating(np, module)) {
                    if (rewriting) {
                        changed = true;
                        rewrites[0]++;
                    }
                    continue;
                }

                int guardId = nextGuardId[0]++;
                Flow armFlow = flow.copy();
                for (HirVar bv : arm.boundVars()) armFlow.remove(bv.id());
                IntBounds armScrutBounds =
                        trackIntegral
                                ? HirSccpBounds.refineScrutineeByPattern(
                                        np, remaining, scrutKind, true, armFlow)
                                : null;
                if (trackIntegral && armScrutBounds != null) {
                    if (scrutVar != null && scrutVar.primitiveKind() == scrutKind) {
                        armFlow.putGuardedBounds(scrutVar.id(), armScrutBounds, scrutKind, guardId);
                    }
                    if (np instanceof HirPattern.Bind bp
                            && HirSccpBounds.isTrackable(bp.var())
                            && bp.var().primitiveKind() == scrutKind) {
                        armFlow.putGuardedBounds(bp.var().id(), armScrutBounds, scrutKind, guardId);
                    }
                }

                HirExpr ng = arm.guard();
                if (ng != null) {
                    Eval gRes = eval(ng, armFlow, rewriting);
                    ng = gRes.expr();
                    if (gRes.lat().isConst()) {
                        if (Truth.test(gRes.lat().value())) {
                            if (rewriting && HirPurity.isPureNothrowTerminating(ng, module)) {
                                ng = null;
                                changed = true;
                                rewrites[0]++;
                            }
                        } else if (HirPurity.isPatternPureNothrowTerminating(np, module)
                                && HirPurity.isPureNothrowTerminating(ng, module)) {
                            if (rewriting) {
                                changed = true;
                                rewrites[0]++;
                            }
                            continue;
                        }
                    } else {
                        HirSccpBounds.refineByCondition(ng, true, armFlow, guardId);
                    }
                }

                Eval bodyRes = eval(arm.body(), armFlow, rewriting);
                // If this unguarded arm is the first surviving arm and ALWAYS matches, fold match!
                if (cls == PatternMatchResult.ALWAYS
                        && ng == null
                        && narms.isEmpty()
                        && arm.boundVars().isEmpty()
                        && m.meta().checkedType() == null
                        && HirPurity.isPureNothrowTerminating(scrut.expr(), module)
                        && HirPurity.isPatternPureNothrowTerminating(np, module)) {
                    flow.copyFrom(armFlow);
                    Lat armLat =
                            HirSccpBounds.coerceResultLat(
                                    bodyRes.lat(), arm.bodyWideningRank(), m.meta());
                    if (rewriting) {
                        HirExpr adapted =
                                HirConstFolder.adaptMatchArmBody(
                                        bodyRes.expr(), arm.bodyWideningRank(), m.meta());
                        if (adapted != null) {
                            rewrites[0]++;
                            return new Eval(adapted, armLat);
                        }
                    }
                    return new Eval(m, armLat);
                }

                if (armFlow.reachable) {
                    joined = Flow.join(joined, armFlow);
                    resLat =
                            Lat.meet(
                                    resLat,
                                    HirSccpBounds.coerceResultLat(
                                            bodyRes.lat(), arm.bodyWideningRank(), m.meta()));
                }
                if (rewriting
                        && (np != arm.pattern()
                                || ng != arm.guard()
                                || bodyRes.expr() != arm.body())) {
                    changed = true;
                    narms.add(
                            new HirExpr.MatchArm(
                                    np,
                                    arm.boundVars(),
                                    ng,
                                    bodyRes.expr(),
                                    arm.bodyWideningRank(),
                                    arm.line()));
                } else {
                    narms.add(arm);
                }

                if (ng == null) {
                    if (cls == PatternMatchResult.ALWAYS) {
                        exhaustivelyCovered = true;
                    } else if (trackIntegral) {
                        remaining =
                                HirSccpBounds.refineScrutineeByPattern(
                                        np, remaining, scrutKind, false, flow);
                        if (remaining == null) {
                            exhaustivelyCovered = true;
                        }
                    }
                }
            }

            HirExpr.MatchElse ne = m.elseArm();
            if (exhaustivelyCovered) {
                if (ne != null && rewriting) {
                    ne = null;
                    changed = true;
                    rewrites[0]++;
                }
            } else if (ne != null) {
                int guardId = nextGuardId[0]++;
                Flow elseFlow = flow.copy();
                if (ne.var() != null) elseFlow.remove(ne.var().id());
                if (trackIntegral && remaining != null) {
                    if (scrutVar != null && scrutVar.primitiveKind() == scrutKind) {
                        elseFlow.putGuardedBounds(scrutVar.id(), remaining, scrutKind, guardId);
                    }
                    if (ne.var() != null
                            && HirSccpBounds.isTrackable(ne.var())
                            && ne.var().primitiveKind() == scrutKind) {
                        elseFlow.putGuardedBounds(ne.var().id(), remaining, scrutKind, guardId);
                    }
                }
                Eval ebRes = eval(ne.body(), elseFlow, rewriting);
                // If all arms were pruned and only `else` remains (with no binding), fold directly!
                if (narms.isEmpty()
                        && ne.var() == null
                        && m.meta().checkedType() == null
                        && HirPurity.isPureNothrowTerminating(scrut.expr(), module)) {
                    flow.copyFrom(elseFlow);
                    Lat eLat =
                            HirSccpBounds.coerceResultLat(
                                    ebRes.lat(), ne.bodyWideningRank(), m.meta());
                    if (rewriting) {
                        HirExpr adapted =
                                HirConstFolder.adaptMatchArmBody(
                                        ebRes.expr(), ne.bodyWideningRank(), m.meta());
                        if (adapted != null) {
                            rewrites[0]++;
                            return new Eval(adapted, eLat);
                        }
                    }
                    return new Eval(m, eLat);
                }
                if (elseFlow.reachable) {
                    joined = Flow.join(joined, elseFlow);
                    resLat =
                            Lat.meet(
                                    resLat,
                                    HirSccpBounds.coerceResultLat(
                                            ebRes.lat(), ne.bodyWideningRank(), m.meta()));
                }
                if (rewriting && ebRes.expr() != ne.body()) {
                    changed = true;
                    ne =
                            new HirExpr.MatchElse(
                                    ne.var(), ebRes.expr(), ne.bodyWideningRank(), ne.line());
                }
            } else if (!m.exhaustive()) {
                joined = Flow.join(joined, flow);
                resLat = Lat.meet(resLat, Lat.ofConst(null, PrimitiveKind.NONE));
            }
            flow.copyFrom(joined);
            if (!rewriting) return new Eval(m, resLat);
            HirExpr.Match rebuilt =
                    changed
                            ? new HirExpr.Match(
                                    scrut.expr(),
                                    m.scrutineeVar(),
                                    narms,
                                    ne,
                                    m.exhaustive() || exhaustivelyCovered,
                                    m.meta())
                            : m;
            HirExpr unwrapped = HirRewriter.unwrapTransparent(rebuilt.scrutinee());
            if (unwrapped instanceof HirExpr.Const sc && rebuilt.meta().checkedType() == null) {
                HirExpr folded = HirConstFolder.tryFoldConstMatch(sc, rebuilt, module);
                if (folded != null) {
                    rewrites[0]++;
                    return new Eval(folded, resLat);
                }
            }
            return new Eval(rebuilt, resLat);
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
                            || HirPurity.isPureNothrowTerminating(nc.expr(), module)) {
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
                HirSccpBounds.refineByCondition(w.cond(), true, bodyFlow, 0);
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
                HirPurity.collectModifiedVars(w.cond(), mod);
                HirPurity.collectModifiedVars(w.body(), mod);
                headerFlow.removeAll(mod);
            }

            Flow afterCond = headerFlow.copy();
            Eval nc = eval(w.cond(), afterCond, rewriting);
            int guardId = nextGuardId[0]++;
            Flow bodyFlow = afterCond.copy();
            HirSccpBounds.refineByCondition(nc.expr(), true, bodyFlow, guardId);
            LoopCtx lctx = new LoopCtx();
            loops.push(lctx);
            Eval nb = eval(w.body(), bodyFlow, rewriting);
            loops.pop();

            boolean alwaysTrue = nc.lat().isConst() && Truth.test(nc.lat().value());
            boolean alwaysFalse = nc.lat().isConst() && !Truth.test(nc.lat().value());
            Flow exitFlow = afterCond.copy();
            if (!alwaysTrue) {
                HirSccpBounds.refineByCondition(nc.expr(), false, exitFlow, guardId);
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
                    nk = HirSccpBounds.anchorIfGuarded(nk, cr.step(), flow, rewriting);
                }
                if (rewriting && (ns != cr.start() || ne != cr.end() || nk != cr.step())) {
                    ncr =
                            new HirExpr.CountedRangeLoop(
                                    ns, ne, nk, cr.inclusive(), cr.descending(), cr.elemKind());
                }
                if (flow.reachable && IntBounds.isDiscreteIntegral(cr.elemKind())) {
                    IntBounds loB = startEval.lat().boundsFor(cr.elemKind());
                    IntBounds hiB = endEval.lat().boundsFor(cr.elemKind());
                    Integer symArr =
                            HirRangeBounds.detectSymbolicArrayEnd(
                                    ne, cr.inclusive(), flow.arrayLenVar);
                    loopRangeBounds =
                            HirRangeBounds.of(loB, hiB, cr.inclusive(), stB, cr.elemKind(), symArr);
                    // Fold statically empty pure counted-range loops directly to null.
                    if (loopRangeBounds != null
                            && loopRangeBounds.guaranteedEmpty()
                            && (stB == null || stB.isPositive())
                            && f.meta().kind() == PrimitiveKind.NONE
                            && f.meta().wideningRank() < 0
                            && f.meta().checkedType() == null
                            && HirPurity.isPureNothrowTerminating(ns, module)
                            && HirPurity.isPureNothrowTerminating(ne, module)
                            && (nk == null || HirPurity.isPureNothrowTerminating(nk, module))) {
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
                HirSccpBounds.collectModifiedVars(f.body(), bodyAndStepMod);
                if (cr != null && cr.step() != null) {
                    HirSccpBounds.collectModifiedVarsExpr(cr.step(), bodyAndStepMod);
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
                HirSccpBounds.bindForLoopVar(f, loopRangeBounds, bodyFlow);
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
                HirSccpBounds.collectModifiedVars(f.body(), mod);
                headerFlow.removeAll(mod);
            }
            LoopCtx lctx = new LoopCtx();
            loops.push(lctx);
            Flow bodyFlow = headerFlow.copy();
            HirSccpBounds.bindForLoopVar(f, loopRangeBounds, bodyFlow);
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
            HirSccpBounds.collectModifiedVars(t.tryBody(), tryMod);
            Set<Integer> catchMod = new HashSet<>();
            for (HirExpr.HirCatch cc : t.catches())
                HirSccpBounds.collectModifiedVars(cc.body(), catchMod);
            Set<Integer> finMod = new HashSet<>();
            if (t.hasFinally()) HirSccpBounds.collectModifiedVars(t.finallyBody(), finMod);

            Flow tryFlow = flow.copy();
            StmtsEval ntb = evalStatements(t.tryBody(), tryFlow, rewriting);
            Flow joined = tryFlow.reachable ? tryFlow.copy() : Flow.unreachable();
            Lat resLat =
                    tryFlow.reachable
                            ? HirSccpBounds.coerceResultLat(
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
                                    HirSccpBounds.coerceResultLat(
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

        private Eval evalLogic(HirExpr.Logic l, Flow flow, boolean rewriting) {
            Eval left = eval(l.left(), flow, rewriting);
            if (!flow.reachable) return new Eval(l, Lat.TOP);
            if (left.lat().isConst()) {
                boolean lv = Truth.test(left.lat().value());
                boolean shortCircuit =
                        (l.op() == HirExpr.LogicOp.AND && !lv)
                                || (l.op() == HirExpr.LogicOp.OR && lv);
                if (shortCircuit) {
                    Lat resLat = Lat.ofConst(lv, PrimitiveKind.BOOL);
                    if (rewriting) {
                        HirExpr bc =
                                new HirExpr.Const(
                                        lv,
                                        l.meta().withKind(PrimitiveKind.BOOL).withWideningRank(-1));
                        if (left.expr() instanceof HirExpr.Const
                                || HirPurity.isPureNothrowTerminating(left.expr(), module)) {
                            rewrites[0]++;
                            return new Eval(bc, resLat);
                        }
                        if (l.meta().wideningRank() < 0) {
                            rewrites[0]++;
                            return new Eval(
                                    new HirExpr.Block(
                                            List.of(left.expr(), bc),
                                            false,
                                            new String[0],
                                            List.of(),
                                            -1,
                                            bc.meta()),
                                    resLat);
                        }
                    }
                    return new Eval(l, resLat);
                }
                Eval right = eval(l.right(), flow, rewriting);
                Lat resLat =
                        right.lat().isConst()
                                ? Lat.ofConst(Truth.test(right.lat().value()), PrimitiveKind.BOOL)
                                : Lat.BOTTOM;
                if (rewriting
                        && (left.expr() instanceof HirExpr.Const
                                || HirPurity.isPureNothrowTerminating(left.expr(), module))
                        && right.expr().meta().kind() == PrimitiveKind.BOOL
                        && l.meta().wideningRank() < 0) {
                    rewrites[0]++;
                    return new Eval(right.expr(), resLat);
                }
                HirExpr.Logic rebuilt =
                        (rewriting && (left.expr() != l.left() || right.expr() != l.right()))
                                ? new HirExpr.Logic(
                                        l.op(),
                                        left.expr(),
                                        right.expr(),
                                        l.rightNarrowed(),
                                        l.meta())
                                : l;
                return new Eval(rebuilt, resLat);
            }
            int guardId = nextGuardId[0]++;
            Flow rightFlow = flow.copy();
            HirSccpBounds.refineByCondition(
                    left.expr(), l.op() == HirExpr.LogicOp.AND, rightFlow, guardId);
            Eval right = eval(l.right(), rightFlow, rewriting);
            flow.copyFrom(Flow.join(flow, rightFlow));
            if (right.lat().isConst()
                    && l.meta().checkedType() == null
                    && l.meta().wideningRank() < 0) {
                boolean rv = Truth.test(right.lat().value());
                boolean neutral =
                        (l.op() == HirExpr.LogicOp.AND && rv)
                                || (l.op() == HirExpr.LogicOp.OR && !rv);
                boolean absorbing =
                        (l.op() == HirExpr.LogicOp.AND && !rv)
                                || (l.op() == HirExpr.LogicOp.OR && rv);
                if (neutral
                        && left.expr().meta().kind() == PrimitiveKind.BOOL
                        && (right.expr() instanceof HirExpr.Const
                                || HirPurity.isPureNothrowTerminating(right.expr(), module))) {
                    if (rewriting) {
                        rewrites[0]++;
                        return new Eval(left.expr(), left.lat());
                    }
                    return new Eval(l, left.lat());
                }
                if (absorbing
                        && (left.expr() instanceof HirExpr.Const
                                || HirPurity.isPureNothrowTerminating(left.expr(), module))
                        && (right.expr() instanceof HirExpr.Const
                                || HirPurity.isPureNothrowTerminating(right.expr(), module))) {
                    Lat resLat = Lat.ofConst(rv, PrimitiveKind.BOOL);
                    if (rewriting) {
                        rewrites[0]++;
                        return new Eval(
                                new HirExpr.Const(
                                        rv,
                                        l.meta().withKind(PrimitiveKind.BOOL).withWideningRank(-1)),
                                resLat);
                    }
                    return new Eval(l, resLat);
                }
            }
            HirExpr.Logic rebuilt =
                    (rewriting && (left.expr() != l.left() || right.expr() != l.right()))
                            ? new HirExpr.Logic(
                                    l.op(), left.expr(), right.expr(), l.rightNarrowed(), l.meta())
                            : l;
            return new Eval(rebuilt, Lat.BOTTOM);
        }

        private Eval evalSafeCall(HirExpr.SafeCall sc, Flow flow, boolean rewriting) {
            Eval recv = eval(sc.receiver(), flow, rewriting);
            if (!flow.reachable) return new Eval(sc, Lat.TOP);
            Flow argFlow = flow.copy();
            boolean changed = rewriting && recv.expr() != sc.receiver();
            List<HirCallArg> newArgs = null;
            for (int i = 0; i < sc.args().size(); i++) {
                HirCallArg a = sc.args().get(i);
                Eval av = eval(a.value(), argFlow, rewriting);
                if (rewriting && av.expr() != a.value()) {
                    changed = true;
                    if (newArgs == null) newArgs = new ArrayList<>(sc.args());
                    newArgs.set(i, a.withValue(av.expr()));
                }
            }
            flow.copyFrom(Flow.join(flow, argFlow));
            return new Eval(
                    changed
                            ? new HirExpr.SafeCall(
                                    recv.expr(),
                                    sc.receiverText(),
                                    sc.memberName(),
                                    sc.selectorLine(),
                                    sc.selectorCheckedType(),
                                    newArgs != null ? newArgs : sc.args(),
                                    sc.binding(),
                                    sc.babbleSig(),
                                    sc.callSite(),
                                    sc.meta())
                            : sc,
                    Lat.BOTTOM);
        }

        private Eval evalReturn(HirExpr.Return r, Flow flow, boolean rewriting) {
            Eval v = eval(r.value(), flow, rewriting);
            if (flow.reachable) {
                recordReturnLat(v.lat(), -1);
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

        private Eval evalNarrow(HirExpr.Narrow n, Flow flow, boolean rewriting) {
            // Re-evaluate previous BOUNDS anchors fresh from their operand so bounds never go
            // stale.
            if (n.narrowKind() == HirExpr.NarrowKind.BOUNDS) {
                Eval op = eval(n.operand(), flow, rewriting);
                if (rewriting
                        && op.expr() instanceof HirExpr.Narrow nn
                        && nn.narrowKind() == HirExpr.NarrowKind.BOUNDS
                        && nn.operand().equals(n.operand())
                        && nn.meta().equals(n.meta())) {
                    return new Eval(n, op.lat());
                }
                return op;
            }
            Eval op = eval(n.operand(), flow, rewriting);
            return new Eval(
                    rewriting && op.expr() != n.operand()
                            ? new HirExpr.Narrow(
                                    op.expr(),
                                    n.narrowKind(),
                                    n.guardId(),
                                    n.targetDesc(),
                                    n.meta())
                            : n,
                    Lat.BOTTOM);
        }

        private Eval evalRange(HirExpr.Range r, Flow flow, boolean rewriting) {
            Eval s = eval(r.start(), flow, rewriting);
            Eval e = eval(r.end(), flow, rewriting);
            HirExpr.Range cur =
                    (rewriting && (s.expr() != r.start() || e.expr() != r.end()))
                            ? new HirExpr.Range(
                                    s.expr(),
                                    e.expr(),
                                    r.inclusive(),
                                    r.elemKind(),
                                    r.stringElement(),
                                    r.meta())
                            : r;
            if (IntBounds.isDiscreteIntegral(r.elemKind())) {
                IntBounds loB = s.lat().boundsFor(r.elemKind());
                IntBounds hiB = e.lat().boundsFor(r.elemKind());
                Integer symArr =
                        HirRangeBounds.detectSymbolicArrayEnd(
                                cur.end(), r.inclusive(), flow.arrayLenVar);
                HirRangeBounds rb =
                        HirRangeBounds.of(loB, hiB, r.inclusive(), null, r.elemKind(), symArr);
                return new Eval(cur, Lat.ofRange(rb));
            }
            return new Eval(cur, Lat.BOTTOM);
        }

        private Eval evalArrayCreate(HirExpr.ArrayCreate ac, Flow flow, boolean rewriting) {
            List<HirExpr> newArgs = null;
            List<Eval> argEvals = new ArrayList<>(ac.args().size());
            for (int i = 0; i < ac.args().size(); i++) {
                HirExpr old = ac.args().get(i);
                Eval ev = eval(old, flow, rewriting);
                argEvals.add(ev);
                if (rewriting && ev.expr() != old) {
                    if (newArgs == null) newArgs = new ArrayList<>(ac.args());
                    newArgs.set(i, ev.expr());
                }
            }
            if (rewriting
                    && ac.kind() == LoweringTargets.ArrayCreationKind.SIZE
                    && ac.args().size() == 1) {
                IntBounds sb = argEvals.get(0).lat().boundsFor(PrimitiveKind.INT);
                if (sb != null && sb.isNonNegative()) {
                    HirExpr arg0 = newArgs != null ? newArgs.get(0) : ac.args().get(0);
                    HirExpr anchored =
                            HirSccpBounds.anchorIfGuarded(arg0, ac.args().get(0), flow, true);
                    if (anchored != arg0) {
                        if (newArgs == null) newArgs = new ArrayList<>(ac.args());
                        newArgs.set(0, anchored);
                    }
                }
            }
            HirExpr.ArrayCreate cur =
                    newArgs != null
                            ? new HirExpr.ArrayCreate(
                                    ac.kind(),
                                    ac.elemKind(),
                                    ac.elementType(),
                                    ac.componentInternalName(),
                                    ac.componentIsJavaInterface(),
                                    ac.componentClass(),
                                    newArgs,
                                    ac.meta())
                            : ac;
            // After array(n) succeeds, n >= 0 is guaranteed on surviving paths.
            if (flow.reachable
                    && cur.kind() == LoweringTargets.ArrayCreationKind.SIZE
                    && cur.args().size() == 1) {
                HirExpr su = HirRangeBounds.unwrap(cur.args().get(0));
                if (su instanceof HirExpr.VarRead sv
                        && HirSccpBounds.isTrackable(sv.var())
                        && sv.var().primitiveKind() == PrimitiveKind.INT) {
                    IntBounds curB = flow.boundsOfVar(sv.var());
                    IntBounds nonNeg = IntBounds.meet(curB, IntBounds.NON_NEGATIVE_INT);
                    flow.putGuardedBounds(
                            sv.var().id(), nonNeg, PrimitiveKind.INT, nextGuardId[0]++);
                }
            }
            return new Eval(cur, Lat.BOTTOM);
        }

        private Eval evalArrayOp(HirExpr.ArrayOp op, Flow flow, boolean rewriting) {
            Eval recv = eval(op.receiver(), flow, rewriting);
            boolean checkBounds =
                    (op.kind() == LoweringTargets.ArrayOpKind.GET
                                    || op.kind() == LoweringTargets.ArrayOpKind.SET)
                            && !op.args().isEmpty();
            // Capture receiver length before evaluating arguments, which may reassign the array
            // variable (`a.get((a = big; 3))`, BIP032 round 20).
            Flow preArgsFlow = checkBounds ? flow.copy() : null;
            List<HirExpr> newArgs = null;
            List<Eval> argEvals = new ArrayList<>(op.args().size());
            boolean provenInBounds = false;
            for (int i = 0; i < op.args().size(); i++) {
                HirExpr old = op.args().get(i);
                Eval ev = eval(old, flow, rewriting);
                argEvals.add(ev);
                if (rewriting && ev.expr() != old) {
                    if (newArgs == null) newArgs = new ArrayList<>(op.args());
                    newArgs.set(i, ev.expr());
                }
                if (checkBounds && i == 0) {
                    IntBounds idxB = ev.lat().boundsFor(PrimitiveKind.INT);
                    provenInBounds =
                            HirSccpBounds.isProvenArrayIndexInBounds(
                                    recv.expr(), ev.expr(), old, idxB, preArgsFlow, flow);
                    if (rewriting && provenInBounds) {
                        HirExpr anchoredIdx =
                                HirSccpBounds.anchorIfGuarded(ev.expr(), old, flow, true);
                        if (anchoredIdx != ev.expr()) {
                            if (newArgs == null) newArgs = new ArrayList<>(op.args());
                            newArgs.set(0, anchoredIdx);
                        }
                    }
                }
            }
            List<HirExpr> args = newArgs != null ? newArgs : op.args();
            HirExpr.ArrayOp cur =
                    (rewriting
                                    && (recv.expr() != op.receiver()
                                            || newArgs != null
                                            || provenInBounds != op.inBounds()))
                            ? new HirExpr.ArrayOp(
                                    op.kind(),
                                    recv.expr(),
                                    op.receiverText(),
                                    op.elemKind(),
                                    op.elementType(),
                                    op.arrayClass(),
                                    op.componentClass(),
                                    args,
                                    provenInBounds,
                                    op.meta())
                            : op;
            if (cur.kind() == LoweringTargets.ArrayOpKind.SIZE) {
                HirExpr ru = HirRangeBounds.unwrap(cur.receiver());
                if (ru instanceof HirExpr.VarRead vr && HirSccpBounds.isTrackable(vr.var())) {
                    Integer cl = flow.constArrayLen.get(vr.var().id());
                    if (cl != null) {
                        Lat cLat = Lat.ofConst(cl, PrimitiveKind.INT);
                        if (rewriting
                                && cur.meta().checkedType() == null
                                && cur.meta().wideningRank() < 0
                                && HirPurity.isPureNothrowTerminating(cur.receiver(), module)) {
                            HirExpr.Const folded =
                                    new HirExpr.Const(
                                            cl, ExprMeta.of(cur.meta().line(), PrimitiveKind.INT));
                            return commitFold(cur, folded, true);
                        }
                        return new Eval(cur, cLat);
                    }
                }
                HirExpr annotated =
                        HirSccpBounds.attachBounds(
                                cur, IntBounds.NON_NEGATIVE_INT, PrimitiveKind.INT, rewriting);
                return new Eval(
                        annotated, Lat.ofBounds(IntBounds.NON_NEGATIVE_INT, PrimitiveKind.INT));
            }
            PrimitiveKind rk = cur.meta().kind();
            if (IntBounds.isDiscreteIntegral(rk)) {
                return new Eval(cur, Lat.ofBounds(IntBounds.full(rk), rk));
            }
            return new Eval(cur, Lat.BOTTOM);
        }

        private Eval evalUnary(HirExpr.Unary u, Flow flow, boolean rewriting) {
            Eval op = eval(u.operand(), flow, rewriting);
            HirExpr.Unary cur =
                    (rewriting && op.expr() != u.operand())
                            ? new HirExpr.Unary(u.op(), op.expr(), u.operandText(), u.meta())
                            : u;
            HirExpr folded = HirConstFolder.tryFoldUnary(cur);
            if (folded instanceof HirExpr.Const fc) return commitFold(cur, fc, rewriting);
            if (op.lat().isConst()) {
                HirExpr sFold =
                        HirConstFolder.tryFoldUnary(
                                new HirExpr.Unary(
                                        u.op(),
                                        synthConst(op.lat(), u.meta().line()),
                                        "",
                                        u.meta()));
                if (sFold instanceof HirExpr.Const fc) return commitPureFold(cur, fc, rewriting);
            }
            if ((u.op() == HirExpr.UnaryOp.NEGATE || u.op() == HirExpr.UnaryOp.BIT_NOT)
                    && (cur.meta().kind() == PrimitiveKind.INT
                            || cur.meta().kind() == PrimitiveKind.LONG)) {
                IntBounds ob = op.lat().boundsFor(cur.operand().meta().kind());
                if (ob != null) {
                    IntBounds nb =
                            u.op() == HirExpr.UnaryOp.BIT_NOT
                                    ? IntBounds.bitNot(ob, cur.meta().kind())
                                    : IntBounds.negate(ob, cur.meta().kind());
                    HirExpr annotated =
                            HirSccpBounds.attachBounds(cur, nb, cur.meta().kind(), rewriting);
                    return new Eval(annotated, Lat.ofBounds(nb, cur.meta().kind()));
                }
            }
            return new Eval(cur, Lat.BOTTOM);
        }

        private Eval evalBinary(HirExpr.Binary b, Flow flow, boolean rewriting) {
            Eval l = eval(b.left(), flow, rewriting);
            Eval r = eval(b.right(), flow, rewriting);
            HirExpr.Binary cur =
                    (rewriting && (l.expr() != b.left() || r.expr() != b.right()))
                            ? new HirExpr.Binary(
                                    b.op(),
                                    l.expr(),
                                    r.expr(),
                                    b.leftText(),
                                    b.rightText(),
                                    b.meta())
                            : b;
            HirExpr folded = HirConstFolder.tryFoldBinary(cur, module);
            if (folded != null) {
                if (HirSccpBounds.endsInThrow(folded)) {
                    flow.reachable = false;
                    if (rewriting) {
                        rewrites[0]++;
                        return new Eval(folded, Lat.TOP);
                    }
                    return new Eval(cur, Lat.TOP);
                }
                if (folded instanceof HirExpr.Const fc) return commitFold(cur, fc, rewriting);
            }
            if (l.lat().isConst() && r.lat().isConst()) {
                HirExpr.Const lc =
                        new HirExpr.Const(
                                l.lat().value(),
                                b.left().meta().withKind(l.lat().kind()).withWideningRank(-1));
                HirExpr.Const rc =
                        new HirExpr.Const(
                                r.lat().value(),
                                b.right().meta().withKind(r.lat().kind()).withWideningRank(-1));
                HirExpr sFold =
                        HirConstFolder.tryFoldBinary(
                                new HirExpr.Binary(b.op(), lc, rc, "", "", b.meta()), module);
                if (sFold instanceof HirExpr.Const fc) return commitPureFold(cur, fc, rewriting);
            }

            PrimitiveKind lk = cur.left().meta().kind();
            PrimitiveKind rk = cur.right().meta().kind();
            if (b.op().isComparison()
                    && IntBounds.isDiscreteIntegral(lk)
                    && IntBounds.isDiscreteIntegral(rk)
                    && (lk == PrimitiveKind.CHAR) == (rk == PrimitiveKind.CHAR)
                    && cur.meta().checkedType() == null) {
                IntBounds lb = l.lat().boundsFor(lk);
                IntBounds rb = r.lat().boundsFor(rk);
                CmpOp cmp = HirSccpBounds.toCmpOp(b.op());
                Boolean res =
                        (lb != null && rb != null && cmp != null)
                                ? IntBounds.evalCmp(cmp, lb, rb)
                                : null;
                if (res != null) {
                    HirExpr.Const bc =
                            new HirExpr.Const(
                                    res,
                                    cur.meta().withKind(PrimitiveKind.BOOL).withWideningRank(-1));
                    return commitPureFold(cur, bc, rewriting);
                }
                return new Eval(cur, Lat.BOTTOM);
            }

            PrimitiveKind out = cur.meta().kind();
            if ((b.op().isArithmetic() || b.op().isBitwise())
                    && (out == PrimitiveKind.INT || out == PrimitiveKind.LONG)
                    && IntBounds.isDiscreteIntegral(lk)
                    && IntBounds.isDiscreteIntegral(rk)) {
                IntBounds lb = l.lat().boundsFor(lk);
                IntBounds rb = r.lat().boundsFor(rk);
                if (lb != null && rb != null) {
                    boolean isDivOrMod =
                            b.op() == HirExpr.BinaryOp.FLOOR_DIV || b.op() == HirExpr.BinaryOp.MOD;
                    if (isDivOrMod
                            && rb.isConstant()
                            && rb.min() == 0L
                            && HirPurity.isPureNothrowTerminating(cur.right(), module)) {
                        HirExpr.Const zeroC =
                                new HirExpr.Const(
                                        HirSccpBounds.boxedScalar(0L, out),
                                        ExprMeta.of(cur.meta().line(), out));
                        HirExpr throwFold =
                                HirConstFolder.tryFoldBinary(
                                        new HirExpr.Binary(
                                                b.op(),
                                                cur.left(),
                                                zeroC,
                                                cur.leftText(),
                                                cur.rightText(),
                                                cur.meta()),
                                        module);
                        if (throwFold != null && HirSccpBounds.endsInThrow(throwFold)) {
                            flow.reachable = false;
                            if (rewriting) {
                                rewrites[0]++;
                                return new Eval(throwFold, Lat.TOP);
                            }
                            return new Eval(cur, Lat.TOP);
                        }
                    }
                    // Range algebraic simplifications: 0 <= a < b (with b > 0) => a mod b == a, a
                    // // b == 0.
                    if (isDivOrMod
                            && rb.isPositive()
                            && lb.isNonNegative()
                            && lb.max() < rb.min()
                            && cur.meta().checkedType() == null
                            && cur.meta().wideningRank() < 0
                            && HirPurity.isPureNothrowTerminating(cur.right(), module)) {
                        if (b.op() == HirExpr.BinaryOp.MOD
                                && cur.left().meta().kind() == out
                                && cur.left().meta().wideningRank() < 0) {
                            if (rewriting) {
                                rewrites[0]++;
                                return new Eval(cur.left(), Lat.ofBounds(lb, out));
                            }
                            return new Eval(cur, Lat.ofBounds(lb, out));
                        }
                        if (b.op() == HirExpr.BinaryOp.FLOOR_DIV
                                && HirPurity.isPureNothrowTerminating(cur.left(), module)) {
                            HirExpr.Const zeroC =
                                    new HirExpr.Const(
                                            HirSccpBounds.boxedScalar(0L, out),
                                            cur.meta().withWideningRank(-1));
                            return commitFold(cur, zeroC, rewriting);
                        }
                    }
                    IntBounds resB = HirSccpBounds.evalArithBounds(b.op(), lb, rb, out);
                    if (isDivOrMod && rb.isNonZero() && rewriting) {
                        HirExpr anchoredR =
                                HirSccpBounds.anchorIfGuarded(cur.right(), b.right(), flow, true);
                        if (anchoredR != cur.right()) {
                            cur =
                                    new HirExpr.Binary(
                                            cur.op(),
                                            cur.left(),
                                            anchoredR,
                                            cur.leftText(),
                                            cur.rightText(),
                                            cur.meta());
                        }
                    }
                    // Post-division narrowing: surviving path guarantees divisor != 0!
                    if (isDivOrMod && flow.reachable) {
                        HirExpr ru = HirRangeBounds.unwrap(cur.right());
                        if (ru instanceof HirExpr.VarRead rv
                                && HirSccpBounds.isTrackable(rv.var())
                                && IntBounds.isDiscreteIntegral(rv.var().primitiveKind())) {
                            IntBounds nz = flow.boundsOfVar(rv.var()).excluding(0L);
                            flow.putGuardedBounds(
                                    rv.var().id(), nz, rv.var().primitiveKind(), nextGuardId[0]++);
                        }
                    }
                    if (resB == null) {
                        flow.reachable = false;
                        return new Eval(cur, Lat.TOP);
                    }
                    if (resB.isConstant()
                            && cur.meta().checkedType() == null
                            && cur.meta().wideningRank() < 0) {
                        HirExpr.Const c =
                                new HirExpr.Const(
                                        HirSccpBounds.boxedScalar(resB.min(), out),
                                        cur.meta().withWideningRank(-1));
                        return commitPureFold(cur, c, rewriting);
                    }
                    HirExpr annotated = HirSccpBounds.attachBounds(cur, resB, out, rewriting);
                    return new Eval(annotated, Lat.ofBounds(resB, out));
                }
            }
            return new Eval(cur, Lat.BOTTOM);
        }

        private Eval evalConvert(HirExpr.Convert cv, Flow flow, boolean rewriting) {
            Eval op = eval(cv.operand(), flow, rewriting);
            HirExpr.Convert cur =
                    (rewriting && op.expr() != cv.operand())
                            ? new HirExpr.Convert(op.expr(), cv.targetKind(), cv.meta())
                            : cv;
            HirExpr folded = HirConstFolder.tryFoldConvert(cur);
            if (folded != null) {
                Lat lat = folded instanceof HirExpr.Const fc ? latOfConst(fc) : op.lat();
                if (rewriting) {
                    rewrites[0]++;
                    return new Eval(folded, lat);
                }
                return new Eval(cur, lat);
            }
            if (op.lat().isConst() && cv.targetKind().isPrimitive()) {
                HirExpr sFold =
                        HirConstFolder.tryFoldConvert(
                                new HirExpr.Convert(
                                        synthConst(op.lat(), cv.meta().line()),
                                        cv.targetKind(),
                                        cv.meta()));
                if (sFold instanceof HirExpr.Const fc) return commitPureFold(cur, fc, rewriting);
            }
            if (IntBounds.isDiscreteIntegral(cv.targetKind())
                    && IntBounds.isDiscreteIntegral(cur.operand().meta().kind())) {
                IntBounds ob = op.lat().boundsFor(cur.operand().meta().kind());
                if (ob != null) {
                    IntBounds cb =
                            IntBounds.convert(ob, cur.operand().meta().kind(), cv.targetKind());
                    HirExpr annotated =
                            HirSccpBounds.attachBounds(cur, cb, cv.targetKind(), rewriting);
                    return new Eval(annotated, Lat.ofBounds(cb, cv.targetKind()));
                }
            }
            return new Eval(cur, Lat.BOTTOM);
        }

        private Eval evalWiden(HirExpr.Widen w, Flow flow, boolean rewriting) {
            Eval op = eval(w.operand(), flow, rewriting);
            HirExpr.Widen cur =
                    (rewriting && op.expr() != w.operand())
                            ? new HirExpr.Widen(op.expr(), w.wideningRank(), w.meta())
                            : w;
            HirExpr folded = HirConstFolder.tryFoldWiden(cur);
            if (folded != null) {
                Lat lat = folded instanceof HirExpr.Const fc ? latOfConst(fc) : op.lat();
                if (rewriting) {
                    rewrites[0]++;
                    return new Eval(folded, lat);
                }
                return new Eval(cur, lat);
            }
            if (op.lat().isConst()) {
                HirExpr sFold =
                        HirConstFolder.tryFoldWiden(
                                new HirExpr.Widen(
                                        synthConst(op.lat(), w.meta().line()),
                                        w.wideningRank(),
                                        w.meta()));
                if (sFold instanceof HirExpr.Const fc) return commitPureFold(cur, fc, rewriting);
            }
            PrimitiveKind target = PrimitiveKind.ofNumericRank(w.wideningRank());
            if (IntBounds.isDiscreteIntegral(target)
                    && IntBounds.isDiscreteIntegral(cur.operand().meta().kind())) {
                IntBounds ob = op.lat().boundsFor(cur.operand().meta().kind());
                if (ob != null) {
                    IntBounds wb = IntBounds.convert(ob, cur.operand().meta().kind(), target);
                    HirExpr annotated = HirSccpBounds.attachBounds(cur, wb, target, rewriting);
                    return new Eval(annotated, Lat.ofBounds(wb, target));
                }
            }
            return new Eval(cur, Lat.BOTTOM);
        }

        private Eval evalJavaMethodCall(HirExpr.JavaMethodCall jm, Flow flow, boolean rewriting) {
            Eval recvEval =
                    jm.receiver() != null && (!jm.target().isStatic() || !jm.pureStaticReceiver())
                            ? eval(jm.receiver(), flow, rewriting)
                            : new Eval(jm.receiver(), Lat.BOTTOM);
            List<Eval> argEvals = new ArrayList<>(jm.args().size());
            List<HirExpr> na = evalExprList(jm.args(), argEvals, flow, rewriting);
            HirExpr.JavaMethodCall call =
                    (rewriting && (recvEval.expr() != jm.receiver() || na != jm.args()))
                            ? new HirExpr.JavaMethodCall(
                                    recvEval.expr(),
                                    jm.receiverText(),
                                    jm.selectorLine(),
                                    jm.pureStaticReceiver(),
                                    jm.target(),
                                    na,
                                    jm.meta())
                            : jm;
            HirExpr folded = HirConstFolder.tryFoldJavaCall(call, module);
            if (folded != null) {
                Lat lat = folded instanceof HirExpr.Const fc ? latOfConst(fc) : Lat.BOTTOM;
                if (rewriting) {
                    rewrites[0]++;
                    return new Eval(folded, lat);
                }
                return new Eval(call, lat);
            }
            if (recvEval.lat().state() == LatState.RANGE_VAL) {
                Eval rangeRes =
                        HirSccpBounds.evalRangeMethodCall(
                                call,
                                call.target().method().getName(),
                                recvEval.lat().rangeBounds(),
                                argEvals,
                                flow,
                                module,
                                rewriting,
                                rewrites,
                                nextGuardId);
                if (rangeRes != null) return rangeRes;
            }
            Eval mathRes =
                    HirSccpBounds.evalIntegralMathCall(call, argEvals, module, rewriting, rewrites);
            if (mathRes != null) return mathRes;
            return finishIntegralMetaEval(call);
        }

        private Eval evalCoreMethodCall(HirExpr.CoreMethodCall cm, Flow flow, boolean rewriting) {
            Eval recvEval = eval(cm.receiver(), flow, rewriting);
            List<Eval> argEvals = new ArrayList<>(cm.args().size());
            List<HirExpr> na = evalExprList(cm.args(), argEvals, flow, rewriting);
            HirExpr.CoreMethodCall call =
                    (rewriting && (recvEval.expr() != cm.receiver() || na != cm.args()))
                            ? new HirExpr.CoreMethodCall(
                                    recvEval.expr(),
                                    cm.receiverText(),
                                    cm.selectorLine(),
                                    cm.coreKind(),
                                    cm.memberName(),
                                    na,
                                    cm.meta())
                            : cm;
            if (recvEval.lat().state() == LatState.RANGE_VAL) {
                Eval rangeRes =
                        HirSccpBounds.evalRangeMethodCall(
                                call,
                                call.memberName(),
                                recvEval.lat().rangeBounds(),
                                argEvals,
                                flow,
                                module,
                                rewriting,
                                rewrites,
                                nextGuardId);
                if (rangeRes != null) return rangeRes;
            }
            return finishIntegralMetaEval(call);
        }

        private Eval finishIntegralMetaEval(HirExpr call) {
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
                            HirSccpBounds.attachBounds(call, retB, rk, rewriting),
                            Lat.ofBounds(retB, rk));
                }
                return new Eval(call, Lat.ofBounds(IntBounds.full(rk), rk));
            }
            return new Eval(call, Lat.BOTTOM);
        }

        private Eval evalDirectBabbleCall(
                HirExpr.DirectBabbleCall dc, Flow flow, boolean rewriting) {
            Eval calleeEval = eval(dc.callee(), flow, rewriting);
            List<HirExpr> na = evalExprList(dc.args(), null, flow, rewriting);
            HirExpr.DirectBabbleCall call =
                    (rewriting && (calleeEval.expr() != dc.callee() || na != dc.args()))
                            ? new HirExpr.DirectBabbleCall(
                                    calleeEval.expr(),
                                    dc.targetFunctionId(),
                                    dc.externalTarget(),
                                    na,
                                    dc.binding(),
                                    dc.meta())
                            : dc;
            return finishDirectCallEval(
                    call, call.externalTarget(), call.targetFunctionId(), rewriting);
        }

        private Eval evalDirectStaticMethodCall(
                HirExpr.DirectStaticMethodCall sc, Flow flow, boolean rewriting) {
            Eval recvEval = eval(sc.receiver(), flow, rewriting);
            List<HirExpr> na = evalExprList(sc.args(), null, flow, rewriting);
            HirExpr.DirectStaticMethodCall call =
                    (rewriting && (recvEval.expr() != sc.receiver() || na != sc.args()))
                            ? new HirExpr.DirectStaticMethodCall(
                                    recvEval.expr(),
                                    sc.memberName(),
                                    sc.overloadAltIndex(),
                                    sc.targetFunctionId(),
                                    sc.externalTarget(),
                                    na,
                                    sc.binding(),
                                    sc.meta())
                            : sc;
            return finishDirectCallEval(
                    call, call.externalTarget(), call.targetFunctionId(), rewriting);
        }

        private Eval evalDirectThisMethodCall(
                HirExpr.DirectThisMethodCall mc, Flow flow, boolean rewriting) {
            Eval recvEval = eval(mc.receiver(), flow, rewriting);
            List<HirCallArg> newArgs = null;
            for (int i = 0; i < mc.args().size(); i++) {
                HirCallArg old = mc.args().get(i);
                Eval ev = eval(old.value(), flow, rewriting);
                if (rewriting && ev.expr() != old.value()) {
                    if (newArgs == null) newArgs = new ArrayList<>(mc.args());
                    newArgs.set(i, old.withValue(ev.expr()));
                }
            }
            HirExpr.DirectThisMethodCall call =
                    (rewriting && (recvEval.expr() != mc.receiver() || newArgs != null))
                            ? new HirExpr.DirectThisMethodCall(
                                    recvEval.expr(),
                                    mc.receiverText(),
                                    mc.classId(),
                                    mc.externalClassJvmName(),
                                    mc.classTypeId(),
                                    mc.memberName(),
                                    mc.overloadAltIndex(),
                                    mc.targetFunctionId(),
                                    mc.externalSignature(),
                                    newArgs != null ? newArgs : mc.args(),
                                    mc.binding(),
                                    mc.callSite(),
                                    mc.meta())
                            : mc;
            return finishDirectCallEval(call, null, call.targetFunctionId(), rewriting);
        }

        private Eval commitFold(HirExpr cur, HirExpr.Const fc, boolean rewriting) {
            Lat lat = latOfConst(fc);
            if (rewriting) {
                rewrites[0]++;
                return new Eval(fc, lat);
            }
            return new Eval(cur, lat);
        }

        private Eval commitPureFold(HirExpr cur, HirExpr.Const fc, boolean rewriting) {
            Lat lat = latOfConst(fc);
            if (rewriting && HirPurity.isPureNothrowTerminating(cur, module)) {
                rewrites[0]++;
                return new Eval(fc, lat);
            }
            return new Eval(cur, lat);
        }

        private HirExpr evalChildren(HirExpr expr, Flow flow, boolean rewriting) {
            return HirRewriter.rewriteChildren(
                    expr,
                    child -> {
                        Eval r = eval(child, flow, rewriting);
                        return rewriting ? r.expr() : child;
                    });
        }

        private static HirExpr.Const synthConst(Lat lat, int line) {
            return new HirExpr.Const(lat.value(), ExprMeta.of(line, lat.kind()));
        }

        private static Lat latOfConst(HirExpr.Const c) {
            return c != null ? Lat.ofConst(c.value(), c.meta().kind()) : Lat.BOTTOM;
        }
    }
}
