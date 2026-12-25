package org.babblelang.opt.hir;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFieldTarget;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirEffectAnalysis;

/**
 * Field layout descriptor and shared lookup/purity helpers for {@code record} SROA sub-passes
 * ({@link ScalarReplacePass}, {@link RecordBetaReducer}, and {@link UnboxedBorrowSpecializer}).
 */
record RecordLayout(
        int classId,
        String classTypeId,
        String classJvmName,
        PrimitiveKind[] paramKinds,
        int[] memberIndices,
        String[] fieldNames) {

    int fieldCount() {
        return paramKinds.length;
    }

    int paramIndexForMember(int memberIndex) {
        for (int i = 0; i < memberIndices.length; i++) {
            if (memberIndices[i] == memberIndex) {
                return i;
            }
        }
        return -1;
    }

    boolean sameType(RecordLayout other) {
        return other != null
                && classTypeId.equals(other.classTypeId)
                && paramKinds.length == other.paramKinds.length;
    }

    static Map<String, RecordLayout> collectRecordLayouts(HirModule module) {
        Map<String, RecordLayout> out = new LinkedHashMap<>();
        for (HirClass cls : module.classes().values()) {
            if (!cls.fastRecord() || cls.params().isEmpty()) {
                continue;
            }
            int n = cls.params().size();
            PrimitiveKind[] kinds = new PrimitiveKind[n];
            int[] memberIndices = new int[n];
            String[] fieldNames = new String[n];
            for (int i = 0; i < n; i++) {
                HirParam p = cls.params().get(i);
                int mi = p.memberIndex();
                kinds[i] =
                        mi >= 0 && mi < cls.memberKinds().length ? cls.memberKinds()[mi] : p.kind();
                memberIndices[i] = mi;
                fieldNames[i] = p.name();
            }
            out.put(
                    cls.shape().id(),
                    new RecordLayout(
                            cls.id(),
                            cls.shape().id(),
                            cls.jvmName(),
                            kinds,
                            memberIndices,
                            fieldNames));
        }
        return out;
    }

    static RecordLayout layoutOf(
            HirExpr.DirectNew r, Map<String, RecordLayout> localLayouts, HirModule module) {
        if (!r.plainRecord() || r.ctorIndex() != 0) {
            return null;
        }
        RecordLayout local = localLayouts.get(r.classTypeId());
        if (local != null) {
            return local;
        }
        int n = r.paramKinds().length;
        if (n == 0) {
            return null;
        }
        int[] memberIndices = new int[n];
        String[] fieldNames = new String[n];
        for (int i = 0; i < n; i++) {
            memberIndices[i] = i;
            fieldNames[i] = "f" + i;
        }
        return new RecordLayout(
                r.classId(),
                r.classTypeId(),
                r.classJvmName(),
                r.paramKinds(),
                memberIndices,
                fieldNames);
    }

    /**
     * Maps parameter index {@code p} to source argument index in {@code r.args()}, or {@code null}
     * if unsupported.
     */
    static int[] resolveArgMapping(HirExpr.DirectNew r) {
        if (!r.plainRecord() || r.ctorIndex() != 0) {
            return null;
        }
        int n = r.paramKinds().length;
        LoweringTargets.ArgumentBinding b = r.binding();
        if (b == null || b.restParam() >= 0 || b.missingParamBits() != 0) {
            return null;
        }
        int[] p2a = b.paramToArg();
        if (p2a.length < n) {
            return null;
        }
        int[] map = new int[n];
        for (int i = 0; i < n; i++) {
            map[i] = p2a[i];
        }
        return map;
    }

    static boolean isPureClassRef(
            HirExpr classRef, boolean isInstance, HirModule module, Set<String> initBindings) {
        if (classRef instanceof HirExpr.NameRead nr) {
            return (nr.finalBinding() && nr.definitelyDefined())
                    || initBindings.contains(nr.name());
        }
        if (classRef instanceof HirExpr.ClassExpr) {
            return true;
        }
        if (classRef instanceof HirExpr.FieldGet meg
                && meg.target() instanceof HirFieldTarget.ModuleExport) {
            return meg.receiver() instanceof HirExpr.NameRead
                    || HirEffectAnalysis.isPureNothrowTerminating(meg.receiver(), module);
        }
        return HirEffectAnalysis.isPureNothrowTerminating(classRef, module);
    }

    static int matchingParamIndex(HirExpr.FieldGet g, RecordLayout layout) {
        if (g.meta().checkedType() != null
                || !(g.target() instanceof HirFieldTarget.ThisField tf)) {
            return -1;
        }
        boolean typeMatch =
                (layout.classId() >= 0 && tf.classId() == layout.classId())
                        || (tf.externalClassJvmName() != null
                                && tf.externalClassJvmName().equals(layout.classJvmName()));
        if (!typeMatch
                || (tf.receiverText() != null
                        && (!tf.immutableField() || !tf.definitelyDefined()))) {
            return -1;
        }
        return layout.paramIndexForMember(tf.memberIndex());
    }

    static HirExpr unwrapOwnership(HirExpr expr) {
        while (true) {
            if (expr instanceof HirExpr.Annotation a
                    && (a.op() instanceof org.babblelang.ir.hir.AnnotationOp.Move
                            || a.op() instanceof org.babblelang.ir.hir.AnnotationOp.Freeze)) {
                expr = a.operand();
            } else if (expr instanceof HirExpr.Block b
                    && b.isTransparentSingleExpr()
                    && b.meta().checkedType() == null) {
                expr = b.statements().get(0);
            } else {
                return expr;
            }
        }
    }

    record ForwardedClassRef(HirExpr expr, boolean isInstance) {}

    private record DirectClassRef(
            RecordLayout layout, HirExpr expr, boolean isInstance, Set<Integer> blockedLocalIds) {}

    static Map<Integer, ForwardedClassRef> collectForwardableClassRefs(
            HirFunction fn,
            Map<Integer, RecordLayout> candidates,
            Map<String, RecordLayout> localLayouts,
            HirModule module,
            Set<String> initBindings) {
        if (candidates.isEmpty()) {
            return Map.of();
        }
        Set<Integer> assignedVars = new java.util.HashSet<>();
        for (HirExpr s : fn.body()) {
            collectAssignedVars(s, assignedVars);
        }
        Map<Integer, DirectClassRef> directRefs = new LinkedHashMap<>();
        Map<Integer, HirExpr> localAliases = new LinkedHashMap<>();
        for (HirExpr s : fn.body()) {
            collectDirectClassRefs(
                    s, candidates, assignedVars, localLayouts, module, directRefs, localAliases);
        }
        if (directRefs.isEmpty()) {
            return Map.of();
        }
        Map<Integer, ForwardedClassRef> result = new LinkedHashMap<>();
        for (Map.Entry<Integer, DirectClassRef> e : directRefs.entrySet()) {
            DirectClassRef dr = e.getValue();
            HirExpr curExpr = dr.expr();
            boolean curIsInst = dr.isInstance();
            RecordLayout expected = dr.layout();
            Set<Integer> blocked = new java.util.HashSet<>(dr.blockedLocalIds());
            for (int depth = 0; depth < 16; depth++) {
                if (curIsInst
                        && curExpr instanceof HirExpr.VarRead vr
                        && candidates.containsKey(vr.var().id())) {
                    DirectClassRef next = directRefs.get(vr.var().id());
                    if (next == null || !expected.sameType(next.layout())) {
                        curExpr = vr;
                        break;
                    }
                    blocked.addAll(next.blockedLocalIds());
                    curExpr = next.expr();
                    curIsInst = next.isInstance();
                } else if (curIsInst
                        && curExpr instanceof HirExpr.VarRead vr
                        && localAliases.containsKey(vr.var().id())) {
                    curExpr = localAliases.get(vr.var().id());
                } else {
                    break;
                }
            }
            if (isForwardableRoot(
                    curExpr, curIsInst, candidates, assignedVars, blocked, module, initBindings)) {
                result.put(e.getKey(), new ForwardedClassRef(curExpr, curIsInst));
            }
        }
        return result;
    }

    private static void collectAssignedVars(HirExpr expr, Set<Integer> out) {
        if (expr == null) {
            return;
        }
        if (expr instanceof HirExpr.VarAssign a) {
            out.add(a.var().id());
        }
        expr.forEachChild(c -> collectAssignedVars(c, out));
    }

    private static void collectDirectClassRefs(
            HirExpr expr,
            Map<Integer, RecordLayout> candidates,
            Set<Integer> assignedVars,
            Map<String, RecordLayout> localLayouts,
            HirModule module,
            Map<Integer, DirectClassRef> out,
            Map<Integer, HirExpr> localAliases) {
        if (expr == null) {
            return;
        }
        if (expr instanceof HirExpr.Def d
                && d.var() != null
                && !d.var().mutable()
                && !d.var().cell()
                && !assignedVars.contains(d.var().id())
                && d.meta().checkedType() == null
                && d.value() != null) {
            if (!candidates.containsKey(d.var().id())) {
                HirExpr aliasTarget = unwrapSimpleAlias(d.value());
                if (aliasTarget != null) {
                    localAliases.put(d.var().id(), aliasTarget);
                }
            } else {
                RecordLayout expected = candidates.get(d.var().id());
                Set<Integer> blocked = new java.util.HashSet<>();
                HirExpr cur = d.value();
                while (cur != null && cur.meta().checkedType() == null) {
                    if (cur instanceof HirExpr.Annotation a
                            && (a.op() instanceof org.babblelang.ir.hir.AnnotationOp.Move
                                    || a.op()
                                            instanceof org.babblelang.ir.hir.AnnotationOp.Freeze)) {
                        cur = a.operand();
                    } else if (cur instanceof HirExpr.Block b
                            && !b.opensNamespaceScope()
                            && !b.statements().isEmpty()
                            && b.innerWideningRank() < 0
                            && b.meta().wideningRank() < 0) {
                        for (HirVar dv : b.declaredVars()) {
                            blocked.add(dv.id());
                        }
                        cur = b.statements().get(b.statements().size() - 1);
                    } else {
                        break;
                    }
                }
                if (cur instanceof HirExpr.DirectNew r && cur.meta().checkedType() == null) {
                    RecordLayout rl = layoutOf(r, localLayouts, module);
                    if (expected.sameType(rl) && resolveArgMapping(r) != null) {
                        out.put(
                                d.var().id(),
                                new DirectClassRef(
                                        expected, r.classRef(), r.classRefIsInstance(), blocked));
                    }
                } else if (cur instanceof HirExpr.VarRead vr && cur.meta().checkedType() == null) {
                    RecordLayout vrLayout = candidates.get(vr.var().id());
                    if (expected.sameType(vrLayout)) {
                        out.put(d.var().id(), new DirectClassRef(expected, vr, true, blocked));
                    }
                }
            }
        }
        expr.forEachChild(c -> {
            collectDirectClassRefs(
                    c, candidates, assignedVars, localLayouts, module, out, localAliases);
        });
    }

    private static HirExpr unwrapSimpleAlias(HirExpr expr) {
        HirExpr cur = expr;
        while (cur != null && cur.meta().checkedType() == null) {
            if (cur instanceof HirExpr.Annotation a
                    && (a.op() instanceof org.babblelang.ir.hir.AnnotationOp.Move
                            || a.op() instanceof org.babblelang.ir.hir.AnnotationOp.Freeze)) {
                cur = a.operand();
            } else {
                break;
            }
        }
        if (cur == null || cur.meta().checkedType() != null || cur.meta().wideningRank() >= 0) {
            return null;
        }
        if (cur instanceof HirExpr.VarRead
                || cur instanceof HirExpr.ThisRef
                || (cur instanceof HirExpr.FieldGet fg
                        && fg.target() instanceof HirFieldTarget.ThisField)) {
            return cur;
        }
        return null;
    }

    private static boolean isForwardableRoot(
            HirExpr expr,
            boolean isInstance,
            Map<Integer, RecordLayout> candidates,
            Set<Integer> assignedVars,
            Set<Integer> blockedLocalIds,
            HirModule module,
            Set<String> initBindings) {
        if (!isInstance) {
            if (expr == null) {
                return true;
            }
            if (expr.meta().checkedType() != null || expr.meta().wideningRank() >= 0) {
                return false;
            }
            if (expr instanceof HirExpr.ThisRef) {
                return true;
            }
            if (expr instanceof HirExpr.NameRead nr) {
                return (nr.finalBinding() && nr.definitelyDefined())
                        || initBindings.contains(nr.name());
            }
            if (expr instanceof HirExpr.FieldGet meg
                    && meg.target() instanceof HirFieldTarget.ModuleExport me) {
                return me.target().definitelyInitialized()
                        && isSafeStaticReceiver(
                                meg.receiver(),
                                candidates,
                                assignedVars,
                                blockedLocalIds,
                                module,
                                initBindings);
            }
            if (expr instanceof HirExpr.VarRead vr) {
                return isSafeImmutableVarRead(vr, candidates, assignedVars, blockedLocalIds);
            }
            return false;
        }
        return isSafeInstanceBase(expr, candidates, assignedVars, blockedLocalIds);
    }

    private static boolean isSafeStaticReceiver(
            HirExpr recv,
            Map<Integer, RecordLayout> candidates,
            Set<Integer> assignedVars,
            Set<Integer> blockedLocalIds,
            HirModule module,
            Set<String> initBindings) {
        if (recv instanceof HirExpr.NameRead nr) {
            return (nr.finalBinding() && nr.definitelyDefined())
                    || initBindings.contains(nr.name());
        }
        if (recv instanceof HirExpr.FieldGet meg
                && meg.target() instanceof HirFieldTarget.ModuleExport me) {
            return me.target().definitelyInitialized()
                    && isSafeStaticReceiver(
                            meg.receiver(),
                            candidates,
                            assignedVars,
                            blockedLocalIds,
                            module,
                            initBindings);
        }
        if (recv instanceof HirExpr.VarRead vr) {
            return isSafeImmutableVarRead(vr, candidates, assignedVars, blockedLocalIds);
        }
        return false;
    }

    private static boolean isSafeInstanceBase(
            HirExpr expr,
            Map<Integer, RecordLayout> candidates,
            Set<Integer> assignedVars,
            Set<Integer> blockedLocalIds) {
        if (expr == null || expr.meta().checkedType() != null || expr.meta().wideningRank() >= 0) {
            return false;
        }
        if (expr instanceof HirExpr.ThisRef) {
            return true;
        }
        if (expr instanceof HirExpr.VarRead vr) {
            return isSafeImmutableVarRead(vr, candidates, assignedVars, blockedLocalIds);
        }
        if (expr instanceof HirExpr.FieldGet g
                && g.target() instanceof HirFieldTarget.ThisField tf) {
            return tf.immutableField()
                    && tf.definitelyDefined()
                    && isSafeInstanceBase(g.receiver(), candidates, assignedVars, blockedLocalIds);
        }
        return false;
    }

    private static boolean isSafeImmutableVarRead(
            HirExpr.VarRead vr,
            Map<Integer, RecordLayout> candidates,
            Set<Integer> assignedVars,
            Set<Integer> blockedLocalIds) {
        HirVar v = vr.var();
        return v != null
                && !v.mutable()
                && !v.cell()
                && (!v.mayBeUndefined() || v.definitelyDefined())
                && !candidates.containsKey(v.id())
                && !assignedVars.contains(v.id())
                && !blockedLocalIds.contains(v.id());
    }
}
