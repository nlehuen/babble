package org.babblelang.backend.wasm;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.backend.wasm.WasmLinearOwnerSpecializer.OwnedSubSpec;
import org.babblelang.backend.wasm.WasmLinearOwnerSpecializer.OwnerClassSpec;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.opt.HirRewriter;

/**
 * {@code BIP089-D12} / {@code BIP089-I8}: Owner-chain resolution, CSE linear-field & sub-object
 * alias collection, and forward-flow alias staleness verification for {@link
 * WasmLinearOwnerSpecializer}.
 */
final class WasmLinearOwnerAliasAnalysis {
    record ChainMatch(OwnerClassSpec spec, int rootSubMember) {}

    record AliasInfo(
            int varId,
            HirExpr ownerRecvExpr,
            OwnerClassSpec ownerSpec,
            int memberIndex,
            int rootSubMember) {}

    private WasmLinearOwnerAliasAnalysis() {}

    static ChainMatch resolveThisChain(
            HirExpr expr, OwnerClassSpec rootSpec, Map<Integer, ChainMatch> subAliases) {
        if (expr instanceof HirExpr.ThisRef t
                && (t.enclosingClassId() == rootSpec.ci().hir.id() || t.enclosingClassId() < 0)) {
            return new ChainMatch(rootSpec, -1);
        }
        if (expr instanceof HirExpr.VarRead vr && vr.var() != null) {
            ChainMatch sm = subAliases.get(vr.var().id());
            if (sm != null) return sm;
        }
        if (expr instanceof HirExpr.ThisFieldGet g) {
            ChainMatch parent = resolveThisChain(g.receiver(), rootSpec, subAliases);
            if (parent != null
                    && WasmLinearOwnerSpecializer.matchesClassField(
                            g.classId(), g.memberIndex(), g.memberName(), parent.spec().ci())) {
                OwnedSubSpec sub = parent.spec().ownedSubs().get(g.memberIndex());
                if (sub != null) {
                    int rootM =
                            parent.rootSubMember() >= 0 ? parent.rootSubMember() : g.memberIndex();
                    return new ChainMatch(sub.subSpec(), rootM);
                }
            }
        }
        return null;
    }

    static ChainMatch resolveVarChain(
            HirExpr expr, int varId, OwnerClassSpec rootSpec, Map<Integer, ChainMatch> subAliases) {
        if (expr instanceof HirExpr.VarRead vr && vr.var() != null) {
            if (vr.var().id() == varId) return new ChainMatch(rootSpec, -1);
            ChainMatch sm = subAliases.get(vr.var().id());
            if (sm != null) return sm;
        }
        if (expr instanceof HirExpr.ThisFieldGet g) {
            ChainMatch parent = resolveVarChain(g.receiver(), varId, rootSpec, subAliases);
            if (parent != null
                    && WasmLinearOwnerSpecializer.matchesClassField(
                            g.classId(), g.memberIndex(), g.memberName(), parent.spec().ci())) {
                OwnedSubSpec sub = parent.spec().ownedSubs().get(g.memberIndex());
                if (sub != null) {
                    int rootM =
                            parent.rootSubMember() >= 0 ? parent.rootSubMember() : g.memberIndex();
                    return new ChainMatch(sub.subSpec(), rootM);
                }
            }
        }
        return null;
    }

    static boolean isThisLinearFieldOrAlias(
            HirExpr expr,
            OwnerClassSpec rootSpec,
            Map<Integer, AliasInfo> aliases,
            Map<Integer, ChainMatch> subAliases) {
        if (expr instanceof HirExpr.VarRead vr
                && vr.var() != null
                && aliases.containsKey(vr.var().id())) {
            return true;
        }
        if (expr instanceof HirExpr.ThisFieldGet g) {
            ChainMatch cm = resolveThisChain(g.receiver(), rootSpec, subAliases);
            return cm != null
                    && WasmLinearOwnerSpecializer.matchesClassField(
                            g.classId(), g.memberIndex(), g.memberName(), cm.spec().ci())
                    && cm.spec().linearFields().containsKey(g.memberIndex());
        }
        return false;
    }

    static boolean isVarLinearFieldOrAlias(
            HirExpr expr,
            int varId,
            OwnerClassSpec rootSpec,
            Map<Integer, AliasInfo> aliases,
            Map<Integer, ChainMatch> subAliases) {
        if (expr instanceof HirExpr.VarRead vr
                && vr.var() != null
                && aliases.containsKey(vr.var().id())) {
            return true;
        }
        if (expr instanceof HirExpr.ThisFieldGet g) {
            ChainMatch cm = resolveVarChain(g.receiver(), varId, rootSpec, subAliases);
            return cm != null
                    && WasmLinearOwnerSpecializer.matchesClassField(
                            g.classId(), g.memberIndex(), g.memberName(), cm.spec().ci())
                    && cm.spec().linearFields().containsKey(g.memberIndex());
        }
        return false;
    }

    static boolean sameOwnerExpr(HirExpr a, HirExpr b) {
        if (a == b) return true;
        if (a instanceof HirExpr.ThisRef ta && b instanceof HirExpr.ThisRef tb) {
            return ta.enclosingClassId() == tb.enclosingClassId();
        }
        if (a instanceof HirExpr.VarRead va && b instanceof HirExpr.VarRead vb) {
            return va.var() != null && vb.var() != null && va.var().id() == vb.var().id();
        }
        if (a instanceof HirExpr.ThisFieldGet ga && b instanceof HirExpr.ThisFieldGet gb) {
            return ga.memberIndex() == gb.memberIndex()
                    && sameOwnerExpr(ga.receiver(), gb.receiver());
        }
        return false;
    }

    static boolean matchesCopyOfSource(
            HirExpr copyRecv,
            HirExpr assignRecv,
            int memberIndex,
            Map<Integer, AliasInfo> aliases) {
        if (copyRecv instanceof HirExpr.ThisFieldGet tg
                && tg.memberIndex() == memberIndex
                && sameOwnerExpr(assignRecv, tg.receiver())) {
            return true;
        }
        if (copyRecv instanceof HirExpr.VarRead vr && vr.var() != null) {
            AliasInfo ai = aliases.get(vr.var().id());
            return ai != null
                    && ai.memberIndex() == memberIndex
                    && sameOwnerExpr(assignRecv, ai.ownerRecvExpr());
        }
        return false;
    }

    static void markAliasBad(AliasInfo ai, Set<Integer> badFields, Set<Integer> badSubs) {
        if (ai.rootSubMember() >= 0) {
            badSubs.add(ai.rootSubMember());
        } else {
            badFields.add(ai.memberIndex());
        }
    }

    static boolean containsVarOrAliasRead(
            HirExpr expr,
            int varId,
            Map<Integer, AliasInfo> aliases,
            Map<Integer, ChainMatch> subAliases) {
        if (expr == null) return false;
        boolean[] found = {false};
        walkFindVarOrAlias(expr, varId, aliases, subAliases, found);
        return found[0];
    }

    private static void walkFindVarOrAlias(
            HirExpr expr,
            int varId,
            Map<Integer, AliasInfo> aliases,
            Map<Integer, ChainMatch> subAliases,
            boolean[] found) {
        if (expr == null || found[0]) return;
        if (expr instanceof HirExpr.VarRead vr
                && vr.var() != null
                && (vr.var().id() == varId
                        || aliases.containsKey(vr.var().id())
                        || subAliases.containsKey(vr.var().id()))) {
            found[0] = true;
            return;
        }
        HirRewriter.rewriteChildren(
                expr,
                child -> {
                    walkFindVarOrAlias(child, varId, aliases, subAliases, found);
                    return child;
                });
    }

    static Map<Integer, ChainMatch> collectSubAliases(
            List<HirExpr> stmts, int varId, OwnerClassSpec spec) {
        if (spec.ownedSubs().isEmpty()) {
            return Map.of();
        }
        Map<Integer, Integer> defCounts = new HashMap<>();
        Set<Integer> assigned = new HashSet<>();
        Map<Integer, ChainMatch> out = new LinkedHashMap<>();
        boolean added = true;
        while (added) {
            added = false;
            defCounts.clear();
            assigned.clear();
            int prevSize = out.size();
            for (HirExpr s : stmts) {
                gatherSubAliasCands(s, varId, spec, defCounts, assigned, out);
            }
            out.entrySet()
                    .removeIf(e ->
                            assigned.contains(e.getKey())
                                    || defCounts.getOrDefault(e.getKey(), 0) != 1);
            if (out.size() > prevSize) {
                added = true;
            }
        }
        return out;
    }

    private static void gatherSubAliasCands(
            HirExpr expr,
            int varId,
            OwnerClassSpec spec,
            Map<Integer, Integer> defCounts,
            Set<Integer> assigned,
            Map<Integer, ChainMatch> out) {
        if (expr == null || expr instanceof HirExpr.Literally) return;
        if (expr instanceof HirExpr.Def d && d.var() != null) {
            int vid = d.var().id();
            defCounts.merge(vid, 1, Integer::sum);
            if (!out.containsKey(vid)
                    && !d.var().cell()
                    && !d.var().isCaptured()
                    && (d.target() == null || d.target().kind() == LoweringTargets.DefKind.LEXICAL)
                    && d.value() instanceof HirExpr.ThisFieldGet) {
                ChainMatch cm =
                        varId < 0
                                ? resolveThisChain(d.value(), spec, out)
                                : resolveVarChain(d.value(), varId, spec, out);
                if (cm != null && cm.rootSubMember() >= 0) {
                    out.put(vid, cm);
                }
            }
        } else if (expr instanceof HirExpr.VarAssign va && va.var() != null) {
            assigned.add(va.var().id());
        }
        HirRewriter.rewriteChildren(
                expr,
                child -> {
                    gatherSubAliasCands(child, varId, spec, defCounts, assigned, out);
                    return child;
                });
    }

    static Map<Integer, AliasInfo> collectSafeAliases(
            List<HirExpr> stmts,
            int varId,
            OwnerClassSpec spec,
            Map<Integer, ChainMatch> subAliases) {
        Map<Integer, Integer> defCounts = new HashMap<>();
        Set<Integer> assigned = new HashSet<>();
        Map<Integer, AliasInfo> cands = new LinkedHashMap<>();
        for (HirExpr s : stmts) {
            gatherAliasCands(s, varId, spec, subAliases, defCounts, assigned, cands);
        }
        cands.entrySet()
                .removeIf(e ->
                        assigned.contains(e.getKey())
                                || defCounts.getOrDefault(e.getKey(), 0) != 1);
        if (cands.isEmpty()) {
            return Map.of();
        }
        Set<Integer> bad = new HashSet<>();
        Set<Integer> defined = new HashSet<>();
        Set<Integer> stale = new HashSet<>();
        for (HirExpr s : stmts) {
            checkAliasStaleness(s, cands, defined, stale, bad);
        }
        cands.keySet().removeAll(bad);
        return cands;
    }

    private static void gatherAliasCands(
            HirExpr expr,
            int varId,
            OwnerClassSpec spec,
            Map<Integer, ChainMatch> subAliases,
            Map<Integer, Integer> defCounts,
            Set<Integer> assigned,
            Map<Integer, AliasInfo> cands) {
        if (expr == null || expr instanceof HirExpr.Literally) return;
        if (expr instanceof HirExpr.Def d && d.var() != null) {
            int vid = d.var().id();
            defCounts.merge(vid, 1, Integer::sum);
            if (!d.var().cell()
                    && !d.var().isCaptured()
                    && (d.target() == null || d.target().kind() == LoweringTargets.DefKind.LEXICAL)
                    && d.value() instanceof HirExpr.ThisFieldGet g) {
                ChainMatch cm =
                        varId < 0
                                ? resolveThisChain(g.receiver(), spec, subAliases)
                                : resolveVarChain(g.receiver(), varId, spec, subAliases);
                if (cm != null
                        && WasmLinearOwnerSpecializer.matchesClassField(
                                g.classId(), g.memberIndex(), g.memberName(), cm.spec().ci())
                        && cm.spec().linearFields().containsKey(g.memberIndex())) {
                    cands.put(
                            vid,
                            new AliasInfo(
                                    vid,
                                    g.receiver(),
                                    cm.spec(),
                                    g.memberIndex(),
                                    cm.rootSubMember()));
                }
            }
        } else if (expr instanceof HirExpr.VarAssign va && va.var() != null) {
            assigned.add(va.var().id());
        }
        HirRewriter.rewriteChildren(
                expr,
                child -> {
                    gatherAliasCands(child, varId, spec, subAliases, defCounts, assigned, cands);
                    return child;
                });
    }

    private static void checkAliasStaleness(
            HirExpr expr,
            Map<Integer, AliasInfo> cands,
            Set<Integer> defined,
            Set<Integer> stale,
            Set<Integer> bad) {
        if (expr == null) return;
        switch (expr) {
            case HirExpr.Def d -> {
                checkAliasStaleness(d.value(), cands, defined, stale, bad);
                if (d.var() != null && cands.containsKey(d.var().id())) {
                    defined.add(d.var().id());
                    stale.remove(d.var().id());
                }
            }
            case HirExpr.VarRead vr -> {
                if (vr.var() != null && stale.contains(vr.var().id())) {
                    bad.add(vr.var().id());
                }
            }
            case HirExpr.ThisFieldAssign a -> {
                checkAliasStaleness(a.receiver(), cands, defined, stale, bad);
                checkAliasStaleness(a.value(), cands, defined, stale, bad);
                for (AliasInfo ai : cands.values()) {
                    if (defined.contains(ai.varId())
                            && ai.memberIndex() == a.memberIndex()
                            && sameOwnerExpr(a.receiver(), ai.ownerRecvExpr())) {
                        stale.add(ai.varId());
                    }
                }
            }
            case HirExpr.DirectThisMethodCall call -> {
                checkAliasStaleness(call.receiver(), cands, defined, stale, bad);
                for (HirCallArg a : call.args()) {
                    checkAliasStaleness(a.value(), cands, defined, stale, bad);
                }
                stale.addAll(defined);
            }
            case HirExpr.DirectBabbleCall call -> {
                checkAliasStaleness(call.callee(), cands, defined, stale, bad);
                for (HirExpr a : call.args()) {
                    checkAliasStaleness(a, cands, defined, stale, bad);
                }
                stale.addAll(defined);
            }
            case HirExpr.DirectStaticMethodCall call -> {
                checkAliasStaleness(call.receiver(), cands, defined, stale, bad);
                for (HirExpr a : call.args()) {
                    checkAliasStaleness(a, cands, defined, stale, bad);
                }
                stale.addAll(defined);
            }
            case HirExpr.InterfaceCall call -> {
                checkAliasStaleness(call.receiver(), cands, defined, stale, bad);
                for (HirExpr a : call.args()) {
                    checkAliasStaleness(a, cands, defined, stale, bad);
                }
                stale.addAll(defined);
            }
            case HirExpr.DynamicCall call -> {
                checkAliasStaleness(call.callee(), cands, defined, stale, bad);
                for (HirCallArg a : call.args()) {
                    checkAliasStaleness(a.value(), cands, defined, stale, bad);
                }
                stale.addAll(defined);
            }
            case HirExpr.SelfRecurseCall call -> {
                for (HirExpr a : call.args()) {
                    checkAliasStaleness(a, cands, defined, stale, bad);
                }
                stale.addAll(defined);
            }
            case HirExpr.SelfTailCall call -> {
                for (HirCallArg a : call.args()) {
                    checkAliasStaleness(a.value(), cands, defined, stale, bad);
                }
                stale.addAll(defined);
            }
            case HirExpr.Block b -> {
                for (HirExpr s : b.statements()) {
                    checkAliasStaleness(s, cands, defined, stale, bad);
                }
            }
            case HirExpr.If iff -> {
                checkAliasStaleness(iff.cond(), cands, defined, stale, bad);
                Set<Integer> defT = new HashSet<>(defined);
                Set<Integer> stT = new HashSet<>(stale);
                checkAliasStaleness(iff.thenBranch(), cands, defT, stT, bad);
                Set<Integer> defE = new HashSet<>(defined);
                Set<Integer> stE = new HashSet<>(stale);
                if (iff.elseBranch() != null) {
                    checkAliasStaleness(iff.elseBranch(), cands, defE, stE, bad);
                }
                defined.addAll(defT);
                defined.addAll(defE);
                stale.addAll(stT);
                stale.addAll(stE);
            }
            case HirExpr.While w -> {
                int before = stale.size();
                checkAliasStaleness(w.cond(), cands, defined, stale, bad);
                checkAliasStaleness(w.body(), cands, defined, stale, bad);
                if (stale.size() > before) {
                    checkAliasStaleness(w.cond(), cands, defined, stale, bad);
                    checkAliasStaleness(w.body(), cands, defined, stale, bad);
                }
            }
            case HirExpr.For f -> {
                checkAliasStaleness(f.iterable(), cands, defined, stale, bad);
                int before = stale.size();
                for (HirExpr s : f.body()) {
                    checkAliasStaleness(s, cands, defined, stale, bad);
                }
                if (stale.size() > before) {
                    for (HirExpr s : f.body()) {
                        checkAliasStaleness(s, cands, defined, stale, bad);
                    }
                }
            }
            default ->
                    HirRewriter.rewriteChildren(
                            expr,
                            child -> {
                                checkAliasStaleness(child, cands, defined, stale, bad);
                                return child;
                            });
        }
    }
}
