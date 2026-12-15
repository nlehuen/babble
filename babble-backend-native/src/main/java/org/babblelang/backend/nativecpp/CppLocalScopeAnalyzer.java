package org.babblelang.backend.nativecpp;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.CppVal;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.EmitCtx;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.LocalSlot;
import org.babblelang.backend.nativecpp.CppProgramLinker.ModuleEntry;
import org.babblelang.backend.nativecpp.CppTypes.BorrowFlavor;
import org.babblelang.backend.nativecpp.CppTypes.CppType;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirPattern;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirRewriter;

/**
 * Identifies function locals that are strictly confined to their enclosing lexical {@code Block} or
 * function body after their single {@link HirExpr.Def} statement, allowing inline block-scoped
 * C++17 declarations instead of function-top prologue hoisting ({@code BIP050}).
 */
final class CppLocalScopeAnalyzer {
    private CppLocalScopeAnalyzer() {}

    static Set<Integer> collectBlockScopedVarIds(
            HirFunction fn, ModuleEntry me, Set<Integer> borrowedAnyVars) {
        if (fn == null || fn.body() == null || fn.body().isEmpty()) {
            return Set.of();
        }
        Set<Integer> excludedIds = new HashSet<>();
        for (HirParam p : fn.params()) {
            if (p.var() != null) {
                excludedIds.add(p.var().id());
            }
        }
        excludedIds.addAll(me.localFnAliasVars.keySet());
        excludedIds.addAll(me.localBuiltinAliasVars.keySet());
        if (borrowedAnyVars != null) {
            excludedIds.addAll(borrowedAnyVars);
        }
        collectModuleCapturedVarIds(me.input.hir(), excludedIds);

        Map<Integer, Integer> defCounts = new HashMap<>();
        Map<Integer, Integer> totalRefCounts = new HashMap<>();
        for (HirParam p : fn.params()) {
            scanNonStmtExpr(p.defaultValue(), defCounts, totalRefCounts);
        }
        for (HirExpr s : fn.body()) {
            scanNonStmtExpr(s, defCounts, totalRefCounts);
        }

        Set<Integer> result = new HashSet<>();
        collectFromStmtList(fn.body(), excludedIds, defCounts, totalRefCounts, result);
        return result.isEmpty() ? Set.of() : Set.copyOf(result);
    }

    static boolean tryEmitBlockScopedDefStmt(CppFunctionEmitter fe, EmitCtx ctx, HirExpr.Def d) {
        HirVar v = d.var();
        if (v == null
                || d.value() == null
                || ctx.blockScopedVars == null
                || !ctx.blockScopedVars.contains(v.id())) {
            return false;
        }
        CppType declared = CppTypes.fromExpr(d.value(), fe.linker.objects.forModule(ctx.module));
        LocalSlot slot = fe.ensureLocal(ctx, v, declared, false);
        CppVal val = fe.exprs.eval(ctx, d.value());
        CppVal coerced = fe.exprs.coerce(ctx, val, slot.type(), d.meta().line());
        ctx.emitLine(slot.type().cppName() + " " + slot.cppName() + " = " + coerced.expr() + ";");
        return true;
    }

    static boolean tryEmitBlockScopedMatchArm(
            CppFunctionEmitter fe,
            EmitCtx ctx,
            CppVal scrutVal,
            HirExpr.MatchArm arm,
            String doneLbl,
            String targetVar,
            CppType targetType) {
        if (arm.boundVars().size() != 1
                || !(arm.pattern() instanceof HirPattern.Bind b)
                || b.var() == null
                || ctx.blockScopedVars == null
                || !ctx.blockScopedVars.contains(b.var().id())) {
            return false;
        }
        ctx.emitLine("{");
        ctx.indent++;
        String patCond = b.inner() != null ? fe.emitPatternTest(ctx, scrutVal, b.inner()) : "true";
        ctx.emitLine("if (" + patCond + ") {");
        ctx.indent++;
        CppType bt =
                (b.inner() instanceof HirPattern.TypeTest tt && tt.descriptor() != null)
                        ? CppTypes.fromDescriptorAndChecked(
                                tt.descriptor(),
                                null,
                                false,
                                fe.linker.objects,
                                b.var().capability(),
                                BorrowFlavor.NONE)
                        : scrutVal.type();
        LocalSlot slot = fe.ensureLocal(ctx, b.var(), bt, false);
        CppVal bindVal =
                (!scrutVal.type().equals(slot.type())
                                && !(scrutVal.type() instanceof CppType.AnyRef)
                                && !(slot.type() instanceof CppType.AnyRef))
                        ? new CppVal(fe.exprs.boxToAnyExpr(ctx, scrutVal, b.line()), CppTypes.ANY)
                        : scrutVal;
        CppVal coerced = fe.exprs.coerce(ctx, bindVal, slot.type(), b.line());
        ctx.emitLine(slot.type().cppName() + " " + slot.cppName() + " = " + coerced.expr() + ";");
        if (arm.guard() != null) {
            CppVal gVal = fe.exprs.evalAsBool(ctx, arm.guard());
            ctx.emitLine("if (" + gVal.expr() + ") {");
            ctx.indent++;
            fe.emitExprInto(ctx, arm.body(), targetVar, targetType);
            ctx.emitLine("goto " + doneLbl + ";");
            ctx.indent--;
            ctx.emitLine("}");
        } else {
            fe.emitExprInto(ctx, arm.body(), targetVar, targetType);
            ctx.emitLine("goto " + doneLbl + ";");
        }
        ctx.indent--;
        ctx.emitLine("}");
        ctx.indent--;
        ctx.emitLine("}");
        return true;
    }

    private static void collectModuleCapturedVarIds(HirModule hir, Set<Integer> out) {
        for (HirFunction f : hir.functions().values()) {
            for (HirVar cv : f.capturedVars()) {
                out.add(cv.id());
            }
        }
        for (HirClass c : hir.classes().values()) {
            for (HirVar cv : c.capturedVars()) {
                out.add(cv.id());
            }
        }
    }

    private static void collectFromStmtList(
            List<HirExpr> stmts,
            Set<Integer> excludedIds,
            Map<Integer, Integer> defCounts,
            Map<Integer, Integer> totalRefCounts,
            Set<Integer> out) {
        if (stmts == null || stmts.isEmpty()) {
            return;
        }
        for (int i = 0; i < stmts.size(); i++) {
            HirExpr stmt = stmts.get(i);
            if (stmt instanceof HirExpr.Def d && isCandidateDef(d, excludedIds, defCounts)) {
                int vid = d.var().id();
                int refsInInit = countRefsInExpr(d.value(), vid);
                if (refsInInit == 0) {
                    int refsAfter = 0;
                    for (int j = i + 1; j < stmts.size(); j++) {
                        refsAfter += countRefsInExpr(stmts.get(j), vid);
                    }
                    if (refsAfter == totalRefCounts.getOrDefault(vid, 0)) {
                        out.add(vid);
                    }
                }
            }
            recurseIntoBlocks(stmt, excludedIds, defCounts, totalRefCounts, out);
        }
    }

    private static boolean isCandidateDef(
            HirExpr.Def d, Set<Integer> excludedIds, Map<Integer, Integer> defCounts) {
        HirVar v = d.var();
        if (v == null || d.value() == null) {
            return false;
        }
        if (d.target() != null && d.target().kind() != LoweringTargets.DefKind.LEXICAL) {
            return false;
        }
        return isCandidateVar(v, excludedIds, defCounts);
    }

    private static boolean isCandidateVar(
            HirVar v, Set<Integer> excludedIds, Map<Integer, Integer> defCounts) {
        if (v == null) {
            return false;
        }
        if (v.cell()
                || v.capturedByValue()
                || (v.mayBeUndefined() && !v.definitelyDefined())
                || "this".equals(v.name())
                || v.kind() == VariableKind.THIS
                || excludedIds.contains(v.id())) {
            return false;
        }
        return defCounts.getOrDefault(v.id(), 0) == 1;
    }

    private static void recurseIntoBlocks(
            HirExpr expr,
            Set<Integer> excludedIds,
            Map<Integer, Integer> defCounts,
            Map<Integer, Integer> totalRefCounts,
            Set<Integer> out) {
        if (expr == null) {
            return;
        }
        if (expr instanceof HirExpr.Block b
                && !b.statements().isEmpty()
                && !b.isTransparentSingleExpr()) {
            collectFromStmtList(b.statements(), excludedIds, defCounts, totalRefCounts, out);
            return;
        }
        if (expr instanceof HirExpr.For f) {
            recurseIntoBlocks(f.iterable(), excludedIds, defCounts, totalRefCounts, out);
            if (f.countedRange() != null) {
                recurseIntoBlocks(
                        f.countedRange().start(), excludedIds, defCounts, totalRefCounts, out);
                recurseIntoBlocks(
                        f.countedRange().end(), excludedIds, defCounts, totalRefCounts, out);
                recurseIntoBlocks(
                        f.countedRange().step(), excludedIds, defCounts, totalRefCounts, out);
            }
            collectFromStmtList(f.body(), excludedIds, defCounts, totalRefCounts, out);
            return;
        }
        if (expr instanceof HirExpr.Try t) {
            collectFromStmtList(t.tryBody(), excludedIds, defCounts, totalRefCounts, out);
            for (HirExpr.HirCatch hc : t.catches()) {
                collectFromStmtList(hc.body(), excludedIds, defCounts, totalRefCounts, out);
            }
            collectFromStmtList(t.finallyBody(), excludedIds, defCounts, totalRefCounts, out);
            return;
        }
        if (expr instanceof HirExpr.Parallel p) {
            for (HirExpr.ParallelBranch br : p.branches()) {
                recurseIntoBlocks(br.value(), excludedIds, defCounts, totalRefCounts, out);
            }
            collectFromStmtList(p.joinBody(), excludedIds, defCounts, totalRefCounts, out);
            return;
        }
        if (expr instanceof HirExpr.Match m) {
            recurseIntoBlocks(m.scrutinee(), excludedIds, defCounts, totalRefCounts, out);
            for (HirExpr.MatchArm arm : m.arms()) {
                if (arm.boundVars().size() == 1
                        && arm.pattern() instanceof HirPattern.Bind b
                        && b.var() != null
                        && b.var().id() == arm.boundVars().get(0).id()
                        && isCandidateVar(b.var(), excludedIds, defCounts)) {
                    int vid = b.var().id();
                    int refsInArm =
                            countRefsInExpr(arm.guard(), vid) + countRefsInExpr(arm.body(), vid);
                    if (refsInArm == totalRefCounts.getOrDefault(vid, 0)) {
                        out.add(vid);
                    }
                }
                recurseIntoBlocks(arm.guard(), excludedIds, defCounts, totalRefCounts, out);
                recurseIntoBlocks(arm.body(), excludedIds, defCounts, totalRefCounts, out);
            }
            if (m.elseArm() != null) {
                recurseIntoBlocks(m.elseArm().body(), excludedIds, defCounts, totalRefCounts, out);
            }
            return;
        }
        HirRewriter.rewriteChildren(
                expr,
                child -> {
                    recurseIntoBlocks(child, excludedIds, defCounts, totalRefCounts, out);
                    return child;
                });
    }

    private static void scanNonStmtExpr(
            HirExpr expr, Map<Integer, Integer> defCounts, Map<Integer, Integer> refCounts) {
        if (expr == null) {
            return;
        }
        switch (expr) {
            case HirExpr.Def d -> {
                if (d.var() != null) {
                    defCounts.merge(d.var().id(), 1, Integer::sum);
                }
            }
            case HirExpr.For f -> {
                if (f.loopVar() != null) {
                    defCounts.merge(f.loopVar().id(), 1, Integer::sum);
                }
            }
            case HirExpr.Parallel p -> {
                for (HirExpr.ParallelBranch br : p.branches()) {
                    if (br.target() != null) {
                        defCounts.merge(br.target().id(), 1, Integer::sum);
                    }
                }
            }
            case HirExpr.Try t -> {
                for (HirExpr.HirCatch hc : t.catches()) {
                    if (hc.var() != null) {
                        defCounts.merge(hc.var().id(), 1, Integer::sum);
                    }
                }
            }
            case HirExpr.Match m -> {
                if (m.scrutineeVar() != null) {
                    defCounts.merge(m.scrutineeVar().id(), 1, Integer::sum);
                }
                for (HirExpr.MatchArm arm : m.arms()) {
                    for (HirVar bv : arm.boundVars()) {
                        defCounts.merge(bv.id(), 1, Integer::sum);
                    }
                }
                if (m.elseArm() != null && m.elseArm().var() != null) {
                    defCounts.merge(m.elseArm().var().id(), 1, Integer::sum);
                }
            }
            case HirExpr.VarRead vr -> recordRef(vr.var(), refCounts);
            case HirExpr.VarAssign va -> recordRef(va.var(), refCounts);
            case HirExpr.ThisRef tr -> recordRef(tr.var(), refCounts);
            case HirExpr.RecurseRef rr -> recordRef(rr.var(), refCounts);
            case HirExpr.Move mv -> recordRef(mv.var(), refCounts);
            case HirExpr.SuperCall sc -> recordRef(sc.thisVar(), refCounts);
            case HirExpr.ClassExpr ce -> {
                for (HirVar tv : ce.typeRefVars()) {
                    recordRef(tv, refCounts);
                }
            }
            case HirExpr.InterfaceExpr ie -> {
                for (HirVar tv : ie.typeRefVars()) {
                    recordRef(tv, refCounts);
                }
            }
            default -> {}
        }
        HirRewriter.rewriteChildren(
                expr,
                child -> {
                    scanNonStmtExpr(child, defCounts, refCounts);
                    return child;
                });
    }

    private static void recordRef(HirVar v, Map<Integer, Integer> refCounts) {
        if (v != null) {
            refCounts.merge(v.id(), 1, Integer::sum);
        }
    }

    private static int countRefsInExpr(HirExpr expr, int targetVarId) {
        if (expr == null) {
            return 0;
        }
        int[] count = new int[1];
        countRefsWalk(expr, targetVarId, count);
        return count[0];
    }

    private static void countRefsWalk(HirExpr expr, int targetVarId, int[] count) {
        if (expr == null) {
            return;
        }
        switch (expr) {
            case HirExpr.VarRead vr -> {
                if (vr.var() != null && vr.var().id() == targetVarId) count[0]++;
            }
            case HirExpr.VarAssign va -> {
                if (va.var() != null && va.var().id() == targetVarId) count[0]++;
            }
            case HirExpr.ThisRef tr -> {
                if (tr.var() != null && tr.var().id() == targetVarId) count[0]++;
            }
            case HirExpr.RecurseRef rr -> {
                if (rr.var() != null && rr.var().id() == targetVarId) count[0]++;
            }
            case HirExpr.Move mv -> {
                if (mv.var() != null && mv.var().id() == targetVarId) count[0]++;
            }
            case HirExpr.SuperCall sc -> {
                if (sc.thisVar() != null && sc.thisVar().id() == targetVarId) count[0]++;
            }
            case HirExpr.ClassExpr ce -> {
                for (HirVar tv : ce.typeRefVars()) {
                    if (tv.id() == targetVarId) count[0]++;
                }
            }
            case HirExpr.InterfaceExpr ie -> {
                for (HirVar tv : ie.typeRefVars()) {
                    if (tv.id() == targetVarId) count[0]++;
                }
            }
            default -> {}
        }
        HirRewriter.rewriteChildren(
                expr,
                child -> {
                    countRefsWalk(child, targetVarId, count);
                    return child;
                });
    }
}
