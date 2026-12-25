package org.babblelang.opt.hir;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.common.ClassShape;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirConstructor;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFieldTarget;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirLiterally;
import org.babblelang.opt.HirRewriter;

/**
 * Sub-pass 4 of {@link ScalarReplacePass}: scalar replacement of aggregates (SROA) for non-escaping
 * local {@code class} instances ({@code BIP077-D3}), including classes with body-initialized {@code
 * def}/{@code var} fields and inlined {@code mut} methods (e.g., scratch bundles and local
 * iterators).
 */
final class ClassSroaHelper {
    private static final LoweringTargets.DefTarget LEXICAL_DEF =
            new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1);

    private ClassSroaHelper() {}

    private record ClassLayout(
            HirClass cls,
            HirConstructor ctor,
            int[] fieldMemberIndices,
            Map<Integer, Integer> memberToSlot,
            PrimitiveKind[] slotKinds,
            String[] slotNames,
            String[] slotRefInternalNames) {}

    static HirModule scalarizeLocalClasses(
            HirModule module, Set<String> initBindings, int[] nextVarId, int[] rewrites) {
        Map<Integer, ClassLayout> layouts = collectClassLayouts(module);
        if (layouts.isEmpty()) {
            return module;
        }
        boolean changed = false;
        Map<Integer, HirFunction> newFns = new LinkedHashMap<>();
        for (Map.Entry<Integer, HirFunction> e : module.functions().entrySet()) {
            HirFunction fn = e.getValue();
            if (!fn.namespaceScope()) {
                HirFunction updated =
                        scalarizeInFunction(fn, module, layouts, initBindings, nextVarId, rewrites);
                if (updated != fn) {
                    changed = true;
                    fn = updated;
                }
            }
            newFns.put(e.getKey(), fn);
        }
        if (!changed) {
            return module;
        }
        return module.withUpdates(
                module.topLevelStatements(),
                newFns,
                module.classes(),
                module.interfaces(),
                nextVarId[0],
                module.nextOwnerId());
    }

    private static Map<Integer, ClassLayout> collectClassLayouts(HirModule module) {
        Map<Integer, ClassLayout> out = new LinkedHashMap<>();
        for (HirClass cls : module.classes().values()) {
            ClassLayout layout = buildLayout(cls);
            if (layout != null) {
                out.put(cls.id(), layout);
            }
        }
        return out;
    }

    private static ClassLayout buildLayout(HirClass cls) {
        if (cls.isEnum() || cls.fastRecord() || !cls.capturedVars().isEmpty()) {
            return null;
        }
        HirConstructor ctor = null;
        if (!cls.constructors().isEmpty()) {
            HirConstructor c0 = cls.constructors().get(0);
            if (c0.index() != 0 || c0.isDelegating()) {
                return null;
            }
            ctor = c0;
        }
        ClassShape shape = cls.shape();
        int memberCount = shape.memberCount();
        List<Integer> fieldMembers = new ArrayList<>();
        Map<Integer, Integer> memberToSlot = new HashMap<>();
        for (int m = 0; m < memberCount; m++) {
            if (!shape.isMethod(m)) {
                memberToSlot.put(m, fieldMembers.size());
                fieldMembers.add(m);
            }
        }
        if (fieldMembers.isEmpty()) {
            return null;
        }
        // Verify constructor body + init body are SROA-safe (no escaping ThisRef, no closures,
        // and every field is definitely initialized before completion).
        Set<Integer> initialized = new HashSet<>();
        List<HirParam> ctorParams = ctor != null ? ctor.params() : cls.params();
        for (HirParam p : ctorParams) {
            if (p.memberIndex() >= 0 && memberToSlot.containsKey(p.memberIndex())) {
                initialized.add(p.memberIndex());
            }
        }
        if (!verifyClassBody(cls.id(), shape, cls.body(), memberToSlot, initialized)) {
            return null;
        }
        if (ctor != null && !verifyInitBody(cls.id(), ctor.body(), memberToSlot, initialized)) {
            return null;
        }
        if (initialized.size() != fieldMembers.size()) {
            return null;
        }
        int n = fieldMembers.size();
        int[] indices = new int[n];
        PrimitiveKind[] kinds = new PrimitiveKind[n];
        String[] names = new String[n];
        String[] refNames = new String[n];
        for (int i = 0; i < n; i++) {
            int m = fieldMembers.get(i);
            indices[i] = m;
            PrimitiveKind pk =
                    m < cls.memberKinds().length ? cls.memberKinds()[m] : PrimitiveKind.NONE;
            kinds[i] = pk;
            names[i] = shape.member(m);
            refNames[i] = descriptorToRefInternalName(cls.memberNominalDescriptor(m), pk);
        }
        return new ClassLayout(cls, ctor, indices, memberToSlot, kinds, names, refNames);
    }

    private static String descriptorToRefInternalName(String desc, PrimitiveKind pk) {
        if (pk != PrimitiveKind.NONE || desc == null || desc.isEmpty()) {
            return null;
        }
        if (desc.startsWith("[")) {
            return desc;
        }
        if (desc.startsWith("L") && desc.endsWith(";") && !"Ljava/lang/Object;".equals(desc)) {
            return desc.substring(1, desc.length() - 1);
        }
        return null;
    }

    private static boolean verifyClassBody(
            int clsId,
            ClassShape shape,
            List<HirExpr> body,
            Map<Integer, Integer> memberToSlot,
            Set<Integer> initialized) {
        for (HirExpr stmt : body) {
            if (stmt instanceof HirExpr.Def d
                    && d.target() != null
                    && d.target().kind() == LoweringTargets.DefKind.MEMBER) {
                int m = d.target().index();
                if (m >= 0 && m < shape.memberCount() && shape.isMethod(m)) {
                    continue;
                }
                if (!memberToSlot.containsKey(m) || d.value() == null) {
                    return false;
                }
                if (!verifyCtorExpr(d.value(), clsId, memberToSlot, initialized, false)) {
                    return false;
                }
                initialized.add(m);
            } else {
                if (!verifyCtorExpr(stmt, clsId, memberToSlot, initialized, false)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean verifyInitBody(
            int clsId,
            List<HirExpr> body,
            Map<Integer, Integer> memberToSlot,
            Set<Integer> initialized) {
        for (HirExpr stmt : body) {
            if (stmt instanceof HirExpr.FieldSet fs
                    && fs.target() instanceof HirFieldTarget.ThisFieldInit tfi) {
                if (tfi.classId() != clsId
                        || !memberToSlot.containsKey(tfi.memberIndex())
                        || !verifyCtorExpr(fs.value(), clsId, memberToSlot, initialized, false)) {
                    return false;
                }
                initialized.add(tfi.memberIndex());
            } else if (!verifyCtorExpr(stmt, clsId, memberToSlot, initialized, false)) {
                return false;
            }
        }
        return true;
    }

    private static boolean verifyCtorExpr(
            HirExpr expr,
            int clsId,
            Map<Integer, Integer> memberToSlot,
            Set<Integer> initialized,
            boolean inLoop) {
        if (expr == null) {
            return true;
        }
        return switch (expr) {
            case HirExpr.ThisRef ignored -> false;
            case HirExpr.FunctionRef ignored -> false;
            case HirExpr.ClassExpr ignored -> false;
            case HirExpr.InterfaceExpr ignored -> false;
            case HirExpr.Literally ignored -> false;
            case HirExpr.Parallel ignored -> false;
            case HirExpr.Try ignored -> false;
            case HirExpr.Return ignored -> false;
            case HirExpr.Break ignored -> inLoop;
            case HirExpr.Continue ignored -> inLoop;
            case HirExpr.FieldSet fs when fs.target() instanceof HirFieldTarget.ThisFieldInit tfi ->
                    tfi.classId() == clsId
                            && memberToSlot.containsKey(tfi.memberIndex())
                            && verifyCtorExpr(fs.value(), clsId, memberToSlot, initialized, inLoop);
            case HirExpr.FieldGet g when g.target() instanceof HirFieldTarget.ThisField tf ->
                    (g.receiver() instanceof HirExpr.ThisRef tr && tr.enclosingClassId() == clsId)
                            ? (tf.classId() == clsId
                                    && g.meta().checkedType() == null
                                    && memberToSlot.containsKey(tf.memberIndex())
                                    && initialized.contains(tf.memberIndex()))
                            : verifyCtorExpr(
                                    g.receiver(), clsId, memberToSlot, initialized, inLoop);
            case HirExpr.FieldSet a when a.target() instanceof HirFieldTarget.ThisField tf ->
                    (a.receiver() instanceof HirExpr.ThisRef tr && tr.enclosingClassId() == clsId)
                            ? (tf.classId() == clsId
                                    && a.meta().checkedType() == null
                                    && memberToSlot.containsKey(tf.memberIndex())
                                    && (a.operator() == null
                                            || initialized.contains(tf.memberIndex()))
                                    && verifyCtorExpr(
                                            a.value(), clsId, memberToSlot, initialized, inLoop))
                            : (verifyCtorExpr(
                                            a.receiver(), clsId, memberToSlot, initialized, inLoop)
                                    && verifyCtorExpr(
                                            a.value(), clsId, memberToSlot, initialized, inLoop));
            case HirExpr.While w ->
                    verifyCtorExpr(w.cond(), clsId, memberToSlot, initialized, inLoop)
                            && verifyCtorExpr(w.body(), clsId, memberToSlot, initialized, true);
            case HirExpr.For f -> {
                boolean ok = true;
                if (f.countedRange() != null) {
                    ok =
                            verifyCtorExpr(
                                            f.countedRange().start(),
                                            clsId,
                                            memberToSlot,
                                            initialized,
                                            inLoop)
                                    && verifyCtorExpr(
                                            f.countedRange().end(),
                                            clsId,
                                            memberToSlot,
                                            initialized,
                                            inLoop)
                                    && verifyCtorExpr(
                                            f.countedRange().step(),
                                            clsId,
                                            memberToSlot,
                                            initialized,
                                            inLoop);
                } else {
                    ok = verifyCtorExpr(f.iterable(), clsId, memberToSlot, initialized, inLoop);
                }
                if (ok) {
                    for (HirExpr s : f.body()) {
                        if (!verifyCtorExpr(s, clsId, memberToSlot, initialized, true)) {
                            ok = false;
                            break;
                        }
                    }
                }
                yield ok;
            }
            default -> {
                boolean[] ok = {true};
                expr.forEachChild(c -> {
                    if (ok[0] && !verifyCtorExpr(c, clsId, memberToSlot, initialized, inLoop)) {
                        ok[0] = false;
                    }
                });
                yield ok[0];
            }
        };
    }

    // ---------------------------------------------------------------- per-function class SROA

    private static HirFunction scalarizeInFunction(
            HirFunction fn,
            HirModule module,
            Map<Integer, ClassLayout> layouts,
            Set<String> initBindings,
            int[] nextVarId,
            int[] rewrites) {
        Map<Integer, HirVar> localVars = new LinkedHashMap<>();
        collectEligibleLocalVars(fn, localVars);
        if (localVars.isEmpty()) {
            return fn;
        }
        Map<Integer, ClassLayout> candidates = new LinkedHashMap<>();
        Set<Integer> disqualified = new HashSet<>();
        for (HirExpr s : fn.body()) {
            scanCandidates(s, localVars, layouts, candidates, disqualified);
        }
        for (int bad : disqualified) {
            candidates.remove(bad);
        }
        if (candidates.isEmpty()) {
            return fn;
        }

        // Fixed-point escape verification.
        while (!candidates.isEmpty()) {
            Set<Integer> bad = new HashSet<>();
            verifyStmts(fn.body(), true, candidates, bad);
            if (bad.isEmpty()) {
                break;
            }
            for (int id : bad) {
                candidates.remove(id);
            }
        }
        if (candidates.isEmpty()) {
            return fn;
        }

        Map<Integer, HirVar[]> scalarVars = new LinkedHashMap<>();
        for (Map.Entry<Integer, ClassLayout> e : candidates.entrySet()) {
            HirVar orig = localVars.get(e.getKey());
            ClassLayout layout = e.getValue();
            int n = layout.fieldMemberIndices().length;
            HirVar[] scalars = new HirVar[n];
            for (int i = 0; i < n; i++) {
                scalars[i] =
                        new HirVar(
                                nextVarId[0]++,
                                "$cs_" + orig.name() + "_" + layout.slotNames()[i],
                                VariableKind.DEFINITION,
                                fn.id(),
                                layout.slotKinds()[i],
                                false,
                                true,
                                false,
                                true,
                                true,
                                false,
                                layout.slotRefInternalNames()[i]);
            }
            scalarVars.put(e.getKey(), scalars);
        }

        List<HirVar> newDecls = expandDeclaredVars(fn.declaredVars(), scalarVars);
        List<HirExpr> newBody =
                rewriteStmts(
                        fn.body(),
                        fn.id(),
                        candidates,
                        scalarVars,
                        module,
                        initBindings,
                        nextVarId);
        rewrites[0] += candidates.size();
        return fn.withBodyAndDeclaredVars(newBody, newDecls);
    }

    private static void collectEligibleLocalVars(HirFunction fn, Map<Integer, HirVar> out) {
        Set<Integer> paramIds = new HashSet<>();
        for (HirParam p : fn.params()) {
            if (p.var() != null) {
                paramIds.add(p.var().id());
            }
        }
        addEligibleVars(fn.declaredVars(), paramIds, out);
        for (HirExpr s : fn.body()) {
            collectBlockVars(s, out);
        }
    }

    private static void addEligibleVars(
            List<HirVar> vars, Set<Integer> exclude, Map<Integer, HirVar> out) {
        for (HirVar v : vars) {
            if (!v.isCaptured()
                    && v.kind() == VariableKind.DEFINITION
                    && (exclude == null || !exclude.contains(v.id()))
                    && (!v.mayBeUndefined() || v.definitelyDefined())) {
                out.put(v.id(), v);
            }
        }
    }

    private static void collectBlockVars(HirExpr expr, Map<Integer, HirVar> out) {
        if (expr == null) {
            return;
        }
        if (expr instanceof HirExpr.Block b) {
            addEligibleVars(b.declaredVars(), null, out);
        } else if (expr instanceof HirExpr.For f) {
            addEligibleVars(f.bodyDeclaredVars(), null, out);
        } else if (expr instanceof HirExpr.Try t) {
            addEligibleVars(t.tryDeclaredVars(), null, out);
            for (HirExpr.HirCatch cc : t.catches()) {
                addEligibleVars(cc.declaredVars(), null, out);
            }
            addEligibleVars(t.finallyDeclaredVars(), null, out);
        }
        expr.forEachChild(c -> collectBlockVars(c, out));
    }

    private static void scanCandidates(
            HirExpr expr,
            Map<Integer, HirVar> localVars,
            Map<Integer, ClassLayout> layouts,
            Map<Integer, ClassLayout> candidates,
            Set<Integer> disqualified) {
        if (expr == null) {
            return;
        }
        if (expr instanceof HirExpr.Def d
                && d.var() != null
                && localVars.containsKey(d.var().id())) {
            int vid = d.var().id();
            HirExpr unwrapped = d.value() != null ? RecordLayout.unwrapOwnership(d.value()) : null;
            if (unwrapped instanceof HirExpr.DirectNew r
                    && r.ctorIndex() == 0
                    && r.meta().checkedType() == null
                    && resolveClassArgMapping(r, layouts.get(r.classId())) != null) {
                ClassLayout layout = layouts.get(r.classId());
                if (candidates.containsKey(vid)) {
                    disqualified.add(vid);
                } else {
                    candidates.put(vid, layout);
                }
            } else {
                disqualified.add(vid);
            }
        } else if (expr instanceof HirExpr.VarAssign a && localVars.containsKey(a.var().id())) {
            disqualified.add(a.var().id());
        }
        expr.forEachChild(c -> scanCandidates(c, localVars, layouts, candidates, disqualified));
    }

    private static int[] resolveClassArgMapping(HirExpr.DirectNew r, ClassLayout layout) {
        if (layout == null || r.ctorIndex() != 0) {
            return null;
        }
        List<HirParam> params =
                layout.ctor() != null ? layout.ctor().params() : layout.cls().params();
        int n = params.size();
        LoweringTargets.ArgumentBinding b = r.binding();
        if (n == 0) {
            return r.args().isEmpty() ? new int[0] : null;
        }
        if (b == null || b.restParam() >= 0 || b.missingParamBits() != 0) {
            return null;
        }
        int[] p2a = b.paramToArg();
        if (p2a.length < n) {
            return null;
        }
        int[] map = new int[n];
        System.arraycopy(p2a, 0, map, 0, n);
        return map;
    }

    private static void verifyStmts(
            List<HirExpr> stmts,
            boolean lastValueUsed,
            Map<Integer, ClassLayout> candidates,
            Set<Integer> bad) {
        int last = stmts.size() - 1;
        for (int i = 0; i < stmts.size(); i++) {
            verifyExpr(stmts.get(i), i == last && lastValueUsed, candidates, bad);
        }
    }

    private static void verifyExpr(
            HirExpr expr,
            boolean valueUsed,
            Map<Integer, ClassLayout> candidates,
            Set<Integer> bad) {
        if (expr == null) {
            return;
        }
        switch (expr) {
            case HirExpr.Def d -> {
                if (d.var() != null && candidates.containsKey(d.var().id())) {
                    int vid = d.var().id();
                    if (valueUsed || d.value() == null || d.meta().checkedType() != null) {
                        bad.add(vid);
                    }
                    HirExpr unwrapped =
                            d.value() != null ? RecordLayout.unwrapOwnership(d.value()) : null;
                    if (unwrapped instanceof HirExpr.DirectNew r) {
                        verifyExpr(r.classRef(), true, candidates, bad);
                        for (HirExpr arg : r.args()) {
                            verifyExpr(arg, true, candidates, bad);
                        }
                    } else {
                        bad.add(vid);
                        verifyExpr(d.value(), true, candidates, bad);
                    }
                    return;
                }
                verifyExpr(d.value(), true, candidates, bad);
            }
            case HirExpr.FieldGet g when g.target() instanceof HirFieldTarget.ThisField tf -> {
                if (g.receiver() instanceof HirExpr.VarRead vr
                        && candidates.containsKey(vr.var().id())) {
                    ClassLayout layout = candidates.get(vr.var().id());
                    if (tf.classId() != layout.cls().id()
                            || g.meta().checkedType() != null
                            || !layout.memberToSlot().containsKey(tf.memberIndex())) {
                        bad.add(vr.var().id());
                    }
                    return;
                }
                verifyExpr(g.receiver(), true, candidates, bad);
            }
            case HirExpr.FieldSet a when a.target() instanceof HirFieldTarget.ThisField tf -> {
                if (a.receiver() instanceof HirExpr.VarRead vr
                        && candidates.containsKey(vr.var().id())) {
                    ClassLayout layout = candidates.get(vr.var().id());
                    if (tf.classId() != layout.cls().id()
                            || a.meta().checkedType() != null
                            || !layout.memberToSlot().containsKey(tf.memberIndex())) {
                        bad.add(vr.var().id());
                    }
                    verifyExpr(a.value(), true, candidates, bad);
                    return;
                }
                verifyExpr(a.receiver(), true, candidates, bad);
                verifyExpr(a.value(), true, candidates, bad);
            }
            case HirExpr.VarRead vr -> {
                if (candidates.containsKey(vr.var().id())) {
                    bad.add(vr.var().id());
                }
            }
            case HirExpr.Block b -> verifyStmts(b.statements(), valueUsed, candidates, bad);
            case HirExpr.If i -> {
                verifyExpr(i.cond(), true, candidates, bad);
                verifyExpr(i.thenBranch(), valueUsed, candidates, bad);
                if (i.elseBranch() != null) {
                    verifyExpr(i.elseBranch(), valueUsed, candidates, bad);
                }
            }
            case HirExpr.While w -> {
                verifyExpr(w.cond(), true, candidates, bad);
                verifyExpr(w.body(), false, candidates, bad);
            }
            case HirExpr.For f -> {
                if (f.countedRange() != null) {
                    verifyExpr(f.countedRange().start(), true, candidates, bad);
                    verifyExpr(f.countedRange().end(), true, candidates, bad);
                    verifyExpr(f.countedRange().step(), true, candidates, bad);
                } else {
                    verifyExpr(f.iterable(), true, candidates, bad);
                }
                verifyStmts(f.body(), false, candidates, bad);
            }
            case HirExpr.Try t -> {
                verifyStmts(t.tryBody(), valueUsed, candidates, bad);
                for (HirExpr.HirCatch cc : t.catches()) {
                    verifyStmts(cc.body(), valueUsed, candidates, bad);
                }
                verifyStmts(t.finallyBody(), false, candidates, bad);
            }
            case HirExpr.Parallel p -> {
                Set<Integer> touched = new HashSet<>();
                for (HirExpr.ParallelBranch br : p.branches()) {
                    HirLiterally.collectVarIds(br.value(), touched);
                }
                for (Integer vid : touched) {
                    if (candidates.containsKey(vid)) {
                        bad.add(vid);
                    }
                }
                if (p.hasJoin()) {
                    verifyStmts(p.joinBody(), valueUsed, candidates, bad);
                }
            }
            case HirExpr.Literally l -> {
                Set<Integer> touched = new HashSet<>();
                HirLiterally.collectVarIds(l.body(), touched);
                for (Integer vid : touched) {
                    if (candidates.containsKey(vid)) {
                        bad.add(vid);
                    }
                }
            }
            default -> expr.forEachChild(c -> verifyExpr(c, true, candidates, bad));
        }
    }

    // ---------------------------------------------------------------- rewriting

    private static List<HirVar> expandDeclaredVars(
            List<HirVar> orig, Map<Integer, HirVar[]> scalarVars) {
        if (orig.isEmpty()) {
            return orig;
        }
        boolean any = false;
        for (HirVar v : orig) {
            if (scalarVars.containsKey(v.id())) {
                any = true;
                break;
            }
        }
        if (!any) {
            return orig;
        }
        List<HirVar> out = new ArrayList<>();
        for (HirVar v : orig) {
            HirVar[] scalars = scalarVars.get(v.id());
            if (scalars != null) {
                for (HirVar sv : scalars) {
                    out.add(sv);
                }
            } else {
                out.add(v);
            }
        }
        return out;
    }

    private static List<HirExpr> rewriteStmts(
            List<HirExpr> stmts,
            int ownerFnId,
            Map<Integer, ClassLayout> candidates,
            Map<Integer, HirVar[]> scalarVars,
            HirModule module,
            Set<String> initBindings,
            int[] nextVarId) {
        List<HirExpr> out = new ArrayList<>(stmts.size());
        for (HirExpr s : stmts) {
            out.add(
                    rewriteExpr(
                            s, ownerFnId, candidates, scalarVars, module, initBindings, nextVarId));
        }
        return out;
    }

    private static HirExpr rewriteExpr(
            HirExpr expr,
            int ownerFnId,
            Map<Integer, ClassLayout> candidates,
            Map<Integer, HirVar[]> scalarVars,
            HirModule module,
            Set<String> initBindings,
            int[] nextVarId) {
        if (expr == null || expr instanceof HirExpr.Literally) {
            return expr;
        }
        if (expr instanceof HirExpr.FieldGet g
                && g.target() instanceof HirFieldTarget.ThisField tf
                && g.receiver() instanceof HirExpr.VarRead vr) {
            HirVar[] scalars = scalarVars.get(vr.var().id());
            if (scalars != null) {
                ClassLayout layout = candidates.get(vr.var().id());
                int slot = layout.memberToSlot().get(tf.memberIndex());
                return new HirExpr.VarRead(scalars[slot], g.meta());
            }
        }
        if (expr instanceof HirExpr.FieldSet a
                && a.target() instanceof HirFieldTarget.ThisField tf
                && a.receiver() instanceof HirExpr.VarRead vr) {
            HirVar[] scalars = scalarVars.get(vr.var().id());
            if (scalars != null) {
                ClassLayout layout = candidates.get(vr.var().id());
                int slot = layout.memberToSlot().get(tf.memberIndex());
                HirExpr newVal =
                        rewriteExpr(
                                a.value(),
                                ownerFnId,
                                candidates,
                                scalarVars,
                                module,
                                initBindings,
                                nextVarId);
                return new HirExpr.VarAssign(
                        scalars[slot],
                        a.operator(),
                        newVal,
                        tf.targetText(),
                        tf.valueText(),
                        a.meta());
            }
        }
        if (expr instanceof HirExpr.Def d
                && d.var() != null
                && scalarVars.containsKey(d.var().id())) {
            HirExpr.DirectNew r = (HirExpr.DirectNew) RecordLayout.unwrapOwnership(d.value());
            return inlineCtor(
                    r,
                    candidates.get(d.var().id()),
                    scalarVars.get(d.var().id()),
                    d.meta().line(),
                    ownerFnId,
                    candidates,
                    scalarVars,
                    module,
                    initBindings,
                    nextVarId);
        }
        if (expr instanceof HirExpr.Block b) {
            List<HirVar> newDecls = expandDeclaredVars(b.declaredVars(), scalarVars);
            List<HirExpr> newStmts =
                    rewriteStmts(
                            b.statements(),
                            ownerFnId,
                            candidates,
                            scalarVars,
                            module,
                            initBindings,
                            nextVarId);
            return new HirExpr.Block(
                    newStmts,
                    b.opensNamespaceScope(),
                    b.declaredNames(),
                    newDecls,
                    b.innerWideningRank(),
                    b.meta());
        }
        if (expr instanceof HirExpr.For f) {
            HirExpr iter =
                    f.iterable() != null
                            ? rewriteExpr(
                                    f.iterable(),
                                    ownerFnId,
                                    candidates,
                                    scalarVars,
                                    module,
                                    initBindings,
                                    nextVarId)
                            : null;
            HirExpr.CountedRangeLoop cr = f.countedRange();
            if (cr != null) {
                cr =
                        new HirExpr.CountedRangeLoop(
                                rewriteExpr(
                                        cr.start(),
                                        ownerFnId,
                                        candidates,
                                        scalarVars,
                                        module,
                                        initBindings,
                                        nextVarId),
                                rewriteExpr(
                                        cr.end(),
                                        ownerFnId,
                                        candidates,
                                        scalarVars,
                                        module,
                                        initBindings,
                                        nextVarId),
                                cr.step() != null
                                        ? rewriteExpr(
                                                cr.step(),
                                                ownerFnId,
                                                candidates,
                                                scalarVars,
                                                module,
                                                initBindings,
                                                nextVarId)
                                        : null,
                                cr.inclusive(),
                                cr.descending(),
                                cr.elemKind());
            }
            List<HirVar> newDecls = expandDeclaredVars(f.bodyDeclaredVars(), scalarVars);
            List<HirExpr> newBody =
                    rewriteStmts(
                            f.body(),
                            ownerFnId,
                            candidates,
                            scalarVars,
                            module,
                            initBindings,
                            nextVarId);
            return new HirExpr.For(
                    iter,
                    f.target(),
                    f.loopVar(),
                    newDecls,
                    newBody,
                    f.bodyWideningRank(),
                    f.elemSamTarget(),
                    cr,
                    f.meta());
        }
        if (expr instanceof HirExpr.Try t) {
            List<HirVar> newTryDecls = expandDeclaredVars(t.tryDeclaredVars(), scalarVars);
            List<HirExpr> newTryBody =
                    rewriteStmts(
                            t.tryBody(),
                            ownerFnId,
                            candidates,
                            scalarVars,
                            module,
                            initBindings,
                            nextVarId);
            List<HirExpr.HirCatch> newCatches = new ArrayList<>(t.catches().size());
            for (HirExpr.HirCatch cc : t.catches()) {
                newCatches.add(
                        new HirExpr.HirCatch(
                                cc.var(),
                                cc.target(),
                                rewriteStmts(
                                        cc.body(),
                                        ownerFnId,
                                        candidates,
                                        scalarVars,
                                        module,
                                        initBindings,
                                        nextVarId),
                                expandDeclaredVars(cc.declaredVars(), scalarVars),
                                cc.opensNamespaceScope(),
                                cc.declaredNames(),
                                cc.wideningRank(),
                                cc.line()));
            }
            List<HirVar> newFinDecls = expandDeclaredVars(t.finallyDeclaredVars(), scalarVars);
            List<HirExpr> newFinBody =
                    rewriteStmts(
                            t.finallyBody(),
                            ownerFnId,
                            candidates,
                            scalarVars,
                            module,
                            initBindings,
                            nextVarId);
            return new HirExpr.Try(
                    newTryBody,
                    newTryDecls,
                    t.tryOpensNamespaceScope(),
                    t.tryDeclaredNames(),
                    t.tryWideningRank(),
                    newCatches,
                    newFinBody,
                    newFinDecls,
                    t.finallyOpensNamespaceScope(),
                    t.finallyDeclaredNames(),
                    t.finallyNothrow(),
                    t.hasFinally(),
                    t.meta());
        }
        return HirRewriter.rewriteChildren(
                expr,
                c ->
                        rewriteExpr(
                                c,
                                ownerFnId,
                                candidates,
                                scalarVars,
                                module,
                                initBindings,
                                nextVarId));
    }

    private static HirExpr inlineCtor(
            HirExpr.DirectNew r,
            ClassLayout layout,
            HirVar[] scalars,
            int line,
            int ownerFnId,
            Map<Integer, ClassLayout> candidates,
            Map<Integer, HirVar[]> scalarVars,
            HirModule module,
            Set<String> initBindings,
            int[] nextVarId) {
        List<HirExpr> stmts = new ArrayList<>();
        List<HirVar> blockDecls = new ArrayList<>();

        if (!RecordLayout.isPureClassRef(
                r.classRef(), r.classRefIsInstance(), module, initBindings)) {
            stmts.add(
                    rewriteExpr(
                            r.classRef(),
                            ownerFnId,
                            candidates,
                            scalarVars,
                            module,
                            initBindings,
                            nextVarId));
        }

        // Evaluate constructor arguments left-to-right into temporaries.
        List<HirExpr> rewrittenArgs =
                rewriteStmts(
                        r.args(),
                        ownerFnId,
                        candidates,
                        scalarVars,
                        module,
                        initBindings,
                        nextVarId);
        HirVar[] argTmps = new HirVar[rewrittenArgs.size()];
        for (int i = 0; i < rewrittenArgs.size(); i++) {
            HirExpr a = rewrittenArgs.get(i);
            PrimitiveKind ak = a.meta().kind();
            HirVar tmp =
                    new HirVar(
                            nextVarId[0]++,
                            "$ca" + i,
                            VariableKind.DEFINITION,
                            ownerFnId,
                            ak,
                            false,
                            true,
                            false,
                            true);
            blockDecls.add(tmp);
            argTmps[i] = tmp;
            stmts.add(new HirExpr.Def(tmp.name(), LEXICAL_DEF, tmp, a, a.meta()));
        }

        // Clone constructor declaredVars + params into fresh locals.
        Map<Integer, HirVar> varMap = new HashMap<>();
        List<HirVar> ctorDecls = new ArrayList<>(layout.cls().declaredVars());
        if (layout.ctor() != null) {
            ctorDecls.addAll(layout.ctor().declaredVars());
        }
        for (HirVar v : ctorDecls) {
            if (v.kind() == VariableKind.THIS || v.kind() == VariableKind.RECURSE) {
                continue;
            }
            if (!varMap.containsKey(v.id())) {
                HirVar cloned = cloneVar(v, ownerFnId, nextVarId);
                varMap.put(v.id(), cloned);
                blockDecls.add(cloned);
            }
        }
        List<HirParam> params =
                layout.ctor() != null ? layout.ctor().params() : layout.cls().params();
        int[] p2a = resolveClassArgMapping(r, layout);
        for (int i = 0; i < params.size(); i++) {
            HirParam p = params.get(i);
            HirVar argTmp = argTmps[p2a[i]];
            ExprMeta readMeta = ExprMeta.of(line, argTmp.primitiveKind());
            HirExpr argRead = new HirExpr.VarRead(argTmp, readMeta);
            if (p.var() != null) {
                HirVar pv = varMap.get(p.var().id());
                if (pv == null) {
                    pv = cloneVar(p.var(), ownerFnId, nextVarId);
                    varMap.put(p.var().id(), pv);
                    blockDecls.add(pv);
                }
                stmts.add(
                        new HirExpr.Def(
                                pv.name(), LEXICAL_DEF, pv, argRead, ExprMeta.of(line, p.kind())));
                argRead = new HirExpr.VarRead(pv, ExprMeta.of(line, p.kind()));
            }
            if (p.memberIndex() >= 0 && layout.memberToSlot().containsKey(p.memberIndex())) {
                int slot = layout.memberToSlot().get(p.memberIndex());
                stmts.add(
                        new HirExpr.VarAssign(
                                scalars[slot],
                                null,
                                argRead,
                                scalars[slot].name(),
                                p.name(),
                                ExprMeta.of(line, layout.slotKinds()[slot])));
            }
        }

        // Emit cloned class body (field initializers + side-effecting statements; skip methods).
        ClassShape shape = layout.cls().shape();
        for (HirExpr stmt : layout.cls().body()) {
            if (stmt instanceof HirExpr.Def d
                    && d.target() != null
                    && d.target().kind() == LoweringTargets.DefKind.MEMBER) {
                int m = d.target().index();
                if (m >= 0 && m < shape.memberCount() && shape.isMethod(m)) {
                    continue;
                }
                int slot = layout.memberToSlot().get(m);
                HirExpr val =
                        cloneCtorExpr(d.value(), layout, scalars, varMap, ownerFnId, nextVarId);
                stmts.add(
                        new HirExpr.VarAssign(
                                scalars[slot],
                                null,
                                val,
                                scalars[slot].name(),
                                d.name(),
                                ExprMeta.of(d.meta().line(), layout.slotKinds()[slot])));
            } else {
                stmts.add(cloneCtorExpr(stmt, layout, scalars, varMap, ownerFnId, nextVarId));
            }
        }
        if (layout.ctor() != null) {
            for (HirExpr stmt : layout.ctor().body()) {
                stmts.add(cloneCtorExpr(stmt, layout, scalars, varMap, ownerFnId, nextVarId));
            }
        }
        ExprMeta nullMeta =
                new ExprMeta(line, PrimitiveKind.NONE, -1, null, EffectSet.EMPTY, false, false);
        stmts.add(new HirExpr.Const(null, nullMeta));
        return new HirExpr.Block(stmts, false, new String[0], blockDecls, -1, nullMeta);
    }

    private static HirVar cloneVar(HirVar v, int ownerFnId, int[] nextVarId) {
        return new HirVar(
                nextVarId[0]++,
                v.name(),
                VariableKind.DEFINITION,
                ownerFnId,
                v.primitiveKind(),
                v.cell(),
                v.used(),
                v.mayBeUndefined(),
                v.definitelyDefined(),
                v.mutable(),
                false,
                v.refInternalName());
    }

    private static List<HirVar> cloneVarList(
            List<HirVar> vars, Map<Integer, HirVar> varMap, int ownerFnId, int[] nextVarId) {
        if (vars.isEmpty()) {
            return vars;
        }
        List<HirVar> out = new ArrayList<>(vars.size());
        for (HirVar v : vars) {
            HirVar cloned = varMap.computeIfAbsent(v.id(), k -> cloneVar(v, ownerFnId, nextVarId));
            out.add(cloned);
        }
        return out;
    }

    private static HirExpr cloneCtorExpr(
            HirExpr expr,
            ClassLayout layout,
            HirVar[] scalars,
            Map<Integer, HirVar> varMap,
            int ownerFnId,
            int[] nextVarId) {
        if (expr == null) {
            return null;
        }
        int clsId = layout.cls().id();
        return switch (expr) {
            case HirExpr.FieldSet fs
                    when fs.target() instanceof HirFieldTarget.ThisFieldInit tfi -> {
                int slot = layout.memberToSlot().get(tfi.memberIndex());
                HirExpr val =
                        cloneCtorExpr(fs.value(), layout, scalars, varMap, ownerFnId, nextVarId);
                yield new HirExpr.VarAssign(
                        scalars[slot],
                        null,
                        val,
                        scalars[slot].name(),
                        tfi.memberName(),
                        ExprMeta.of(fs.meta().line(), layout.slotKinds()[slot]));
            }
            case HirExpr.FieldGet g
                    when g.target() instanceof HirFieldTarget.ThisField tf
                            && g.receiver() instanceof HirExpr.ThisRef tr
                            && tr.enclosingClassId() == clsId -> {
                int slot = layout.memberToSlot().get(tf.memberIndex());
                yield new HirExpr.VarRead(scalars[slot], g.meta());
            }
            case HirExpr.FieldSet a
                    when a.target() instanceof HirFieldTarget.ThisField tf
                            && a.receiver() instanceof HirExpr.ThisRef tr
                            && tr.enclosingClassId() == clsId -> {
                int slot = layout.memberToSlot().get(tf.memberIndex());
                HirExpr val =
                        cloneCtorExpr(a.value(), layout, scalars, varMap, ownerFnId, nextVarId);
                yield new HirExpr.VarAssign(
                        scalars[slot],
                        a.operator(),
                        val,
                        scalars[slot].name(),
                        tf.valueText(),
                        a.meta());
            }
            case HirExpr.VarRead vr -> {
                HirVar mapped = varMap.get(vr.var().id());
                yield mapped != null ? new HirExpr.VarRead(mapped, vr.meta()) : vr;
            }
            case HirExpr.Def d -> {
                HirVar mapped = d.var() != null ? varMap.get(d.var().id()) : null;
                HirExpr val =
                        cloneCtorExpr(d.value(), layout, scalars, varMap, ownerFnId, nextVarId);
                yield new HirExpr.Def(
                        d.name(), d.target(), mapped != null ? mapped : d.var(), val, d.meta());
            }
            case HirExpr.VarAssign a -> {
                HirVar mapped = varMap.get(a.var().id());
                HirExpr val =
                        cloneCtorExpr(a.value(), layout, scalars, varMap, ownerFnId, nextVarId);
                yield new HirExpr.VarAssign(
                        mapped != null ? mapped : a.var(),
                        a.operator(),
                        val,
                        a.targetText(),
                        a.valueText(),
                        a.meta());
            }
            case HirExpr.Block b -> {
                List<HirVar> decls = cloneVarList(b.declaredVars(), varMap, ownerFnId, nextVarId);
                List<HirExpr> stmts = new ArrayList<>(b.statements().size());
                for (HirExpr s : b.statements()) {
                    stmts.add(cloneCtorExpr(s, layout, scalars, varMap, ownerFnId, nextVarId));
                }
                yield new HirExpr.Block(
                        stmts,
                        b.opensNamespaceScope(),
                        b.declaredNames(),
                        decls,
                        b.innerWideningRank(),
                        b.meta());
            }
            case HirExpr.For f -> {
                HirExpr iter =
                        cloneCtorExpr(f.iterable(), layout, scalars, varMap, ownerFnId, nextVarId);
                HirExpr.CountedRangeLoop cr = f.countedRange();
                if (cr != null) {
                    cr =
                            new HirExpr.CountedRangeLoop(
                                    cloneCtorExpr(
                                            cr.start(),
                                            layout,
                                            scalars,
                                            varMap,
                                            ownerFnId,
                                            nextVarId),
                                    cloneCtorExpr(
                                            cr.end(), layout, scalars, varMap, ownerFnId,
                                            nextVarId),
                                    cloneCtorExpr(
                                            cr.step(), layout, scalars, varMap, ownerFnId,
                                            nextVarId),
                                    cr.inclusive(),
                                    cr.descending(),
                                    cr.elemKind());
                }
                HirVar lv =
                        f.loopVar() != null
                                ? varMap.computeIfAbsent(
                                        f.loopVar().id(),
                                        k -> cloneVar(f.loopVar(), ownerFnId, nextVarId))
                                : null;
                List<HirVar> decls =
                        cloneVarList(f.bodyDeclaredVars(), varMap, ownerFnId, nextVarId);
                List<HirExpr> body = new ArrayList<>(f.body().size());
                for (HirExpr s : f.body()) {
                    body.add(cloneCtorExpr(s, layout, scalars, varMap, ownerFnId, nextVarId));
                }
                yield new HirExpr.For(
                        iter,
                        f.target(),
                        lv,
                        decls,
                        body,
                        f.bodyWideningRank(),
                        f.elemSamTarget(),
                        cr,
                        f.meta());
            }
            default ->
                    HirRewriter.rewriteChildren(
                            expr,
                            c -> cloneCtorExpr(c, layout, scalars, varMap, ownerFnId, nextVarId));
        };
    }
}
