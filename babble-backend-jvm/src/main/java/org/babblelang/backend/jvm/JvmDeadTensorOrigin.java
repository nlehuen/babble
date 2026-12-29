package org.babblelang.backend.jvm;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.analysis.model.TensorCallPlan.OpKind;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.ir.hir.AnnotationOp;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirLiveness;

/**
 * Fresh-producer, non-escape, and non-aliasing origin analysis for {@link JvmDeadTensorDonator}
 * ({@code BIP092-I6}).
 */
final class JvmDeadTensorOrigin {

    private enum FlowSink {
        CONSUMED_READ,
        ASSIGNED_TO_VAR,
        UNKNOWN_SINK
    }

    private JvmDeadTensorOrigin() {}

    static void collectWrites(
            HirExpr expr, Map<Integer, List<HirExpr>> writesByVar, Set<Integer> invalidWriteVars) {
        if (expr == null) {
            return;
        }
        if (expr instanceof HirExpr.Def d && d.var() != null && d.value() != null) {
            writesByVar.computeIfAbsent(d.var().id(), k -> new ArrayList<>(2)).add(d.value());
        } else if (expr instanceof HirExpr.VarAssign a && a.var() != null) {
            if (a.operator() != null || a.value() == null) {
                invalidWriteVars.add(a.var().id());
            } else {
                writesByVar.computeIfAbsent(a.var().id(), k -> new ArrayList<>(2)).add(a.value());
            }
        }
        expr.forEachChild(c -> collectWrites(c, writesByVar, invalidWriteVars));
    }

    static boolean isLocalOwnedRhs(HirModule module, HirExpr expr, Set<Integer> candidates) {
        if (expr == null) {
            return false;
        }
        return switch (expr) {
            case HirExpr.Const c -> c.value() == null;
            case HirExpr.Throw _ -> true;
            case HirExpr.VarRead vr -> candidates.contains(vr.var().id());
            case HirExpr.Annotation a -> isLocalOwnedRhs(module, a.operand(), candidates);
            case HirExpr.Coerce c -> isLocalOwnedRhs(module, c.operand(), candidates);
            case HirExpr.As a when a.samTarget() == null ->
                    isLocalOwnedRhs(module, a.left(), candidates);
            case HirExpr.Literally l -> isLocalOwnedRhs(module, l.body(), candidates);
            case HirExpr.Block b ->
                    !b.statements().isEmpty()
                            && isLocalOwnedRhs(
                                    module,
                                    b.statements().get(b.statements().size() - 1),
                                    candidates);
            case HirExpr.If i ->
                    i.elseBranch() != null
                            && isLocalOwnedRhs(module, i.thenBranch(), candidates)
                            && isLocalOwnedRhs(module, i.elseBranch(), candidates);
            case HirExpr.TensorFusedKernel ignored -> true;
            case HirExpr.Intrinsic in when in.op() instanceof HirIntrinsic.TensorOp top -> {
                TensorCallPlan plan = top.plan();
                OpKind k = plan.kind();
                if (isMetaOrReadout(k) || isNonOwnedFactoryOrSpecial(k)) {
                    yield false;
                }
                if (plan.isView()
                        || k == OpKind.OP_MATMUL_MULTI_GET
                        || k == OpKind.OP_TENSOR_PAIR_GET) {
                    yield isLocalOwnedRhs(module, in.receiver(), candidates);
                }
                yield true;
            }
            case HirExpr.Call call -> isOwnedCallResult(module, call, candidates);
            default -> false;
        };
    }

    static void evictEscapingOrAliasing(
            HirModule module, HirFunction fn, Set<Integer> candidates, HirLiveness liveness) {
        new FlowChecker(module, candidates, liveness).checkStmtList(fn.body(), true);
    }

    private static boolean isMetaOrReadout(OpKind k) {
        return switch (k) {
            case META_RANK,
                    META_SIZE,
                    META_SHAPE,
                    META_DTYPE,
                    META_IS_CONTIGUOUS,
                    META_DIM,
                    OP_AT,
                    OP_GET,
                    OP_ITEM,
                    OP_TO_ARRAY,
                    OP_TO_LIST,
                    OP_COPY_TO,
                    OP_COPY_TO_SLICE,
                    OP_DOT_SCALAR ->
                    true;
            default -> false;
        };
    }

    private static boolean isNonOwnedFactoryOrSpecial(OpKind k) {
        return switch (k) {
            case FACTORY_FROM_MMAP,
                    FACTORY_BUILDER,
                    BUILDER_FILL,
                    BUILDER_SET,
                    BUILDER_SHAPE,
                    OP_WITH_DIMS,
                    OP_AS_SLICE,
                    OP_HOIST_CONTIG_FLOAT,
                    OP_GET_HOISTED_FLOAT ->
                    true;
            default -> false;
        };
    }

    private static boolean isOwnedCallResult(
            HirModule module, HirExpr.Call call, Set<Integer> candidates) {
        if (call.meta().unique()) {
            return true;
        }
        return switch (call.target()) {
            case HirCallTarget.CoreCollection cc when "tuple".equals(cc.collectionKind()) -> {
                for (HirCallArg arg : call.args()) {
                    HirExpr v = arg.value();
                    boolean ok =
                            !arg.spread()
                                    && v != null
                                    && (v.meta().kind().isPrimitive()
                                            || isNullConst(v)
                                            || isLocalOwnedRhs(module, v, candidates));
                    if (!ok) {
                        yield false;
                    }
                }
                yield !call.args().isEmpty();
            }
            case HirCallTarget.CoreMethod cm
                    when "tuple".equals(cm.coreKind()) && "get".equals(cm.memberName()) ->
                    call.args().size() == 1
                            && call.argExpr(0) instanceof HirExpr.Const c
                            && c.value() instanceof Integer
                            && isLocalOwnedRhs(module, call.receiver(), candidates);
            case HirCallTarget.DirectBabble db when db.targetFunctionId() >= 0 ->
                    calleeReturnsFreshOwned(module, module.function(db.targetFunctionId()), 0);
            case HirCallTarget.DirectStaticMethod dsm when dsm.targetFunctionId() >= 0 ->
                    calleeReturnsFreshOwned(module, module.function(dsm.targetFunctionId()), 0);
            case HirCallTarget.DirectThisMethod dtm when dtm.targetFunctionId() >= 0 ->
                    calleeReturnsFreshOwned(module, module.function(dtm.targetFunctionId()), 0);
            default -> false;
        };
    }

    private static boolean calleeReturnsFreshOwned(HirModule module, HirFunction fn, int depth) {
        if (fn == null || fn.namespaceScope() || fn.body().isEmpty() || depth > 2) {
            return false;
        }
        Map<Integer, List<HirExpr>> writesByVar = new HashMap<>();
        Set<Integer> invalidWriteVars = new HashSet<>();
        for (HirExpr s : fn.body()) {
            collectWrites(s, writesByVar, invalidWriteVars);
        }
        boolean[] bad = {false};
        for (HirExpr s : fn.body()) {
            scanReturnsFresh(module, s, writesByVar, invalidWriteVars, bad, depth);
            if (bad[0]) {
                return false;
            }
        }
        return exprProducesFresh(
                module,
                fn.body().get(fn.body().size() - 1),
                writesByVar,
                invalidWriteVars,
                new HashSet<>(),
                depth);
    }

    private static void scanReturnsFresh(
            HirModule module,
            HirExpr expr,
            Map<Integer, List<HirExpr>> writesByVar,
            Set<Integer> invalidWriteVars,
            boolean[] bad,
            int depth) {
        if (expr == null || bad[0]) {
            return;
        }
        if (expr instanceof HirExpr.Return r) {
            if (!exprProducesFresh(
                    module, r.value(), writesByVar, invalidWriteVars, new HashSet<>(), depth)) {
                bad[0] = true;
            }
            return;
        }
        expr.forEachChild(
                c -> scanReturnsFresh(module, c, writesByVar, invalidWriteVars, bad, depth));
    }

    private static boolean exprProducesFresh(
            HirModule module,
            HirExpr expr,
            Map<Integer, List<HirExpr>> writesByVar,
            Set<Integer> invalidWriteVars,
            Set<Integer> visitingVars,
            int depth) {
        if (expr == null) {
            return false;
        }
        return switch (expr) {
            case HirExpr.Throw _ -> true;
            case HirExpr.VarRead vr -> {
                HirVar v = vr.var();
                if (v == null
                        || v.kind() != VariableKind.DEFINITION
                        || invalidWriteVars.contains(v.id())
                        || !visitingVars.add(v.id())) {
                    yield false;
                }
                try {
                    List<HirExpr> writes = writesByVar.get(v.id());
                    if (writes == null || writes.isEmpty()) {
                        yield false;
                    }
                    for (HirExpr rhs : writes) {
                        if (!exprProducesFresh(
                                module, rhs, writesByVar, invalidWriteVars, visitingVars, depth)) {
                            yield false;
                        }
                    }
                    yield true;
                } finally {
                    visitingVars.remove(v.id());
                }
            }
            case HirExpr.Annotation a ->
                    exprProducesFresh(
                            module,
                            a.operand(),
                            writesByVar,
                            invalidWriteVars,
                            visitingVars,
                            depth);
            case HirExpr.Coerce c ->
                    exprProducesFresh(
                            module,
                            c.operand(),
                            writesByVar,
                            invalidWriteVars,
                            visitingVars,
                            depth);
            case HirExpr.As a when a.samTarget() == null ->
                    exprProducesFresh(
                            module, a.left(), writesByVar, invalidWriteVars, visitingVars, depth);
            case HirExpr.Literally l ->
                    exprProducesFresh(
                            module, l.body(), writesByVar, invalidWriteVars, visitingVars, depth);
            case HirExpr.Block b ->
                    !b.statements().isEmpty()
                            && exprProducesFresh(
                                    module,
                                    b.statements().get(b.statements().size() - 1),
                                    writesByVar,
                                    invalidWriteVars,
                                    visitingVars,
                                    depth);
            case HirExpr.If i ->
                    i.elseBranch() != null
                            && exprProducesFresh(
                                    module,
                                    i.thenBranch(),
                                    writesByVar,
                                    invalidWriteVars,
                                    visitingVars,
                                    depth)
                            && exprProducesFresh(
                                    module,
                                    i.elseBranch(),
                                    writesByVar,
                                    invalidWriteVars,
                                    visitingVars,
                                    depth);
            case HirExpr.TensorFusedKernel fk ->
                    !fk.reuseFirstUnique()
                            || (!fk.inputs().isEmpty()
                                    && exprProducesFresh(
                                            module,
                                            fk.inputs().get(0),
                                            writesByVar,
                                            invalidWriteVars,
                                            visitingVars,
                                            depth));
            case HirExpr.Intrinsic in when in.op() instanceof HirIntrinsic.TensorOp top -> {
                OpKind k = top.plan().kind();
                if (isMetaOrReadout(k) || isNonOwnedFactoryOrSpecial(k)) {
                    yield false;
                }
                if (top.plan().isView()
                        || k == OpKind.OP_MATMUL_MULTI_GET
                        || k == OpKind.OP_TENSOR_PAIR_GET) {
                    yield exprProducesFresh(
                            module,
                            in.receiver(),
                            writesByVar,
                            invalidWriteVars,
                            visitingVars,
                            depth);
                }
                yield !top.reuseFirstUnique()
                        || exprProducesFresh(
                                module,
                                in.receiver(),
                                writesByVar,
                                invalidWriteVars,
                                visitingVars,
                                depth);
            }
            case HirExpr.Call call -> {
                if (call.meta().unique()) {
                    yield true;
                }
                if (call.target() instanceof HirCallTarget.CoreCollection cc
                        && "tuple".equals(cc.collectionKind())) {
                    for (HirCallArg a : call.args()) {
                        if (a.spread()
                                || (!a.value().meta().kind().isPrimitive()
                                        && !exprProducesFresh(
                                                module,
                                                a.value(),
                                                writesByVar,
                                                invalidWriteVars,
                                                visitingVars,
                                                depth))) {
                            yield false;
                        }
                    }
                    yield !call.args().isEmpty();
                }
                if (call.target() instanceof HirCallTarget.CoreMethod cm
                        && "tuple".equals(cm.coreKind())
                        && "get".equals(cm.memberName())
                        && call.args().size() == 1
                        && call.argExpr(0) instanceof HirExpr.Const c
                        && c.value() instanceof Integer) {
                    yield exprProducesFresh(
                            module,
                            call.receiver(),
                            writesByVar,
                            invalidWriteVars,
                            visitingVars,
                            depth);
                }
                if (call.target() instanceof HirCallTarget.DirectBabble db
                        && db.targetFunctionId() >= 0) {
                    yield calleeReturnsFreshOwned(
                            module, module.function(db.targetFunctionId()), depth + 1);
                }
                if (call.target() instanceof HirCallTarget.DirectStaticMethod dsm
                        && dsm.targetFunctionId() >= 0) {
                    yield calleeReturnsFreshOwned(
                            module, module.function(dsm.targetFunctionId()), depth + 1);
                }
                if (call.target() instanceof HirCallTarget.DirectThisMethod dtm
                        && dtm.targetFunctionId() >= 0) {
                    yield calleeReturnsFreshOwned(
                            module, module.function(dtm.targetFunctionId()), depth + 1);
                }
                yield false;
            }
            default -> false;
        };
    }

    private static final class FlowChecker {
        private final HirModule module;
        private final Set<Integer> candidates;
        private final HirLiveness liveness;
        private final Map<Integer, Set<Integer>> multiGetIndices = new HashMap<>();
        private final Map<Integer, Set<Integer>> tupleGetIndices = new HashMap<>();

        FlowChecker(HirModule module, Set<Integer> candidates, HirLiveness liveness) {
            this.module = module;
            this.candidates = candidates;
            this.liveness = liveness;
        }

        void checkStmtList(List<HirExpr> stmts, boolean tailIsReturn) {
            int last = stmts.size() - 1;
            for (int i = 0; i <= last; i++) {
                checkStmt(stmts.get(i), tailIsReturn && i == last);
            }
        }

        void checkStmt(HirExpr stmt, boolean isReturn) {
            if (stmt == null) {
                return;
            }
            switch (stmt) {
                case HirExpr.Block b -> checkStmtList(b.statements(), isReturn);
                case HirExpr.If i -> {
                    unknown(i.cond());
                    checkStmt(i.thenBranch(), isReturn);
                    if (i.elseBranch() != null) {
                        checkStmt(i.elseBranch(), isReturn);
                    }
                }
                case HirExpr.While w -> {
                    unknown(w.cond());
                    checkStmt(w.body(), false);
                }
                case HirExpr.For f -> {
                    if (f.countedRange() != null) {
                        HirExpr.CountedRangeLoop cr = f.countedRange();
                        unknown(cr.start());
                        unknown(cr.end());
                        unknown(cr.step());
                    } else {
                        unknown(f.iterable());
                    }
                    checkStmtList(f.body(), false);
                }
                case HirExpr.Try t -> {
                    checkStmtList(t.tryBody(), isReturn);
                    for (HirExpr.HirCatch cc : t.catches()) {
                        checkStmtList(cc.body(), isReturn);
                    }
                    if (t.hasFinally()) {
                        checkStmtList(t.finallyBody(), false);
                    }
                }
                case HirExpr.Parallel p -> {
                    for (HirExpr.ParallelBranch br : p.branches()) {
                        unknown(br.value());
                    }
                    if (p.hasJoin()) {
                        checkStmtList(p.joinBody(), isReturn);
                    }
                }
                case HirExpr.Match m -> {
                    unknown(m.scrutinee());
                    for (HirExpr.MatchArm arm : m.arms()) {
                        unknown(arm.guard());
                        checkStmt(arm.body(), isReturn);
                    }
                    if (m.elseArm() != null) {
                        checkStmt(m.elseArm().body(), isReturn);
                    }
                }
                case HirExpr.Literally l -> checkStmt(l.body(), isReturn);
                case HirExpr.Def d -> {
                    int lhs =
                            (!isReturn && d.var() != null && candidates.contains(d.var().id()))
                                    ? d.var().id()
                                    : -1;
                    checkExpr(
                            d.value(),
                            lhs >= 0 ? FlowSink.ASSIGNED_TO_VAR : FlowSink.UNKNOWN_SINK,
                            lhs,
                            d,
                            false);
                }
                case HirExpr.VarAssign a -> {
                    int lhs =
                            (!isReturn
                                            && a.operator() == null
                                            && a.var() != null
                                            && candidates.contains(a.var().id()))
                                    ? a.var().id()
                                    : -1;
                    checkExpr(
                            a.value(),
                            lhs >= 0 ? FlowSink.ASSIGNED_TO_VAR : FlowSink.UNKNOWN_SINK,
                            lhs,
                            a,
                            false);
                }
                case HirExpr.Return r -> checkExpr(r.value(), FlowSink.UNKNOWN_SINK, -1, r, false);
                default -> checkExpr(stmt, FlowSink.UNKNOWN_SINK, -1, stmt, false);
            }
        }

        private void unknown(HirExpr expr) {
            if (expr != null) {
                checkExpr(expr, FlowSink.UNKNOWN_SINK, -1, null, true);
            }
        }

        void checkExpr(
                HirExpr expr, FlowSink sink, int targetId, HirExpr assignStmt, boolean opaque) {
            if (expr == null) {
                return;
            }
            switch (expr) {
                case HirExpr.VarRead vr -> {
                    int id = vr.var().id();
                    if (sink == FlowSink.UNKNOWN_SINK) {
                        candidates.remove(id);
                    } else if (sink == FlowSink.ASSIGNED_TO_VAR) {
                        if (targetId < 0 || !candidates.contains(targetId)) {
                            candidates.remove(id);
                        } else if (id != targetId
                                && assignStmt != null
                                && liveness.isLiveOut(assignStmt, id)) {
                            candidates.remove(id);
                            candidates.remove(targetId);
                        }
                    }
                }
                case HirExpr.Annotation a -> {
                    if (a.op() instanceof AnnotationOp.Move
                            && sink != FlowSink.ASSIGNED_TO_VAR
                            && sink != FlowSink.CONSUMED_READ) {
                        unknown(a.operand());
                        return;
                    }
                    checkExpr(a.operand(), sink, targetId, assignStmt, opaque);
                }
                case HirExpr.Coerce c -> checkExpr(c.operand(), sink, targetId, assignStmt, opaque);
                case HirExpr.As a when a.samTarget() == null ->
                        checkExpr(a.left(), sink, targetId, assignStmt, opaque);
                case HirExpr.Literally l -> checkExpr(l.body(), sink, targetId, assignStmt, opaque);
                case HirExpr.Block b -> {
                    int last = b.statements().size() - 1;
                    for (int i = 0; i < last; i++) {
                        checkStmt(b.statements().get(i), false);
                    }
                    if (last >= 0) {
                        checkExpr(b.statements().get(last), sink, targetId, assignStmt, opaque);
                    }
                }
                case HirExpr.If i -> {
                    unknown(i.cond());
                    checkExpr(i.thenBranch(), sink, targetId, assignStmt, opaque);
                    if (i.elseBranch() != null) {
                        checkExpr(i.elseBranch(), sink, targetId, assignStmt, opaque);
                    }
                }
                case HirExpr.Binary bin
                        when (bin.op() == HirExpr.BinaryOp.EQ || bin.op() == HirExpr.BinaryOp.NEQ)
                                && (isNullConst(bin.left()) || isNullConst(bin.right())) -> {
                    checkExpr(bin.left(), FlowSink.CONSUMED_READ, -1, null, opaque);
                    checkExpr(bin.right(), FlowSink.CONSUMED_READ, -1, null, opaque);
                }
                case HirExpr.Throw t -> t.forEachChild(this::unknown);
                case HirExpr.TensorFusedKernel fk -> {
                    List<HirExpr> ins = fk.inputs();
                    for (int i = 0; i < ins.size(); i++) {
                        FlowSink s =
                                (i == 0 && fk.reuseFirstUnique() && opaque)
                                        ? FlowSink.UNKNOWN_SINK
                                        : FlowSink.CONSUMED_READ;
                        checkExpr(ins.get(i), s, -1, null, opaque);
                    }
                }
                case HirExpr.Intrinsic in when in.op() instanceof HirIntrinsic.TensorOp top ->
                        checkTensorOp(in, top, sink, targetId, assignStmt, opaque);
                case HirExpr.Call call -> checkCall(call, sink, targetId, assignStmt, opaque);
                default -> expr.forEachChild(this::unknown);
            }
        }

        private void checkTensorOp(
                HirExpr.Intrinsic in,
                HirIntrinsic.TensorOp top,
                FlowSink sink,
                int targetId,
                HirExpr assignStmt,
                boolean opaque) {
            TensorCallPlan plan = top.plan();
            OpKind k = plan.kind();
            // A slice aliases the tensor's storage and is not itself tracked here (BIP108-D7).
            if (k == OpKind.OP_WITH_DIMS || k == OpKind.OP_AS_SLICE) {
                in.forEachChild(this::unknown);
                return;
            }
            if (isMetaOrReadout(k)) {
                if (in.receiver() != null) {
                    checkExpr(in.receiver(), FlowSink.CONSUMED_READ, -1, null, opaque);
                }
                for (HirExpr a : in.args()) {
                    unknown(a);
                }
                return;
            }
            if (plan.isView()) {
                checkExpr(in.receiver(), sink, targetId, assignStmt, opaque);
                for (HirExpr a : in.args()) {
                    unknown(a);
                }
                return;
            }
            if (k == OpKind.OP_MATMUL_MULTI_GET || k == OpKind.OP_TENSOR_PAIR_GET) {
                List<HirExpr> cArgs = top.callArgs(in.args());
                if (sink == FlowSink.ASSIGNED_TO_VAR
                        && !opaque
                        && targetId >= 0
                        && in.receiver() instanceof HirExpr.VarRead vr
                        && cArgs.size() == 1
                        && cArgs.get(0) instanceof HirExpr.Const c
                        && c.value() instanceof Integer idx) {
                    int arrId = vr.var().id();
                    if (!multiGetIndices.computeIfAbsent(arrId, x -> new HashSet<>()).add(idx)) {
                        candidates.remove(arrId);
                        candidates.remove(targetId);
                    }
                    return;
                }
                unknown(in.receiver());
                return;
            }
            if (in.receiver() != null) {
                FlowSink rs =
                        (top.reuseFirstUnique() && opaque)
                                ? FlowSink.UNKNOWN_SINK
                                : FlowSink.CONSUMED_READ;
                checkExpr(in.receiver(), rs, -1, null, opaque);
            }
            for (HirExpr a : in.args()) {
                checkExpr(a, FlowSink.CONSUMED_READ, -1, null, opaque);
            }
        }

        private void checkCall(
                HirExpr.Call call,
                FlowSink sink,
                int targetId,
                HirExpr assignStmt,
                boolean opaque) {
            if (call.target() instanceof HirCallTarget.CoreCollection cc
                    && "tuple".equals(cc.collectionKind())) {
                FlowSink es =
                        (sink == FlowSink.ASSIGNED_TO_VAR && !opaque)
                                ? FlowSink.ASSIGNED_TO_VAR
                                : FlowSink.UNKNOWN_SINK;
                Set<Integer> seen = new HashSet<>();
                for (HirCallArg arg : call.args()) {
                    if (arg.spread()) {
                        es = FlowSink.UNKNOWN_SINK;
                    }
                    HirVar rv = unwrapDirectVar(arg.value());
                    if (rv != null && !seen.add(rv.id())) {
                        candidates.remove(rv.id());
                    }
                    checkExpr(arg.value(), es, targetId, assignStmt, opaque);
                }
                return;
            }
            if (call.target() instanceof HirCallTarget.CoreMethod cm
                    && "tuple".equals(cm.coreKind())
                    && "get".equals(cm.memberName())) {
                if (sink == FlowSink.ASSIGNED_TO_VAR
                        && !opaque
                        && targetId >= 0
                        && call.receiver() instanceof HirExpr.VarRead vr
                        && call.args().size() == 1
                        && call.argExpr(0) instanceof HirExpr.Const c
                        && c.value() instanceof Integer idx) {
                    int tupId = vr.var().id();
                    if (!tupleGetIndices.computeIfAbsent(tupId, x -> new HashSet<>()).add(idx)) {
                        candidates.remove(tupId);
                        candidates.remove(targetId);
                    }
                    return;
                }
                unknown(call.receiver());
                for (HirCallArg arg : call.args()) {
                    unknown(arg.value());
                }
                return;
            }
            if (!opaque) {
                int localFnId = -1;
                LoweringTargets.ArgumentBinding argBind = null;
                LoweringTargets.ExportedFunctionTarget ext = null;
                LoweringTargets.FunctionSignature extSig = null;
                boolean hasBind = false;
                if (call.target() instanceof HirCallTarget.DirectBabble db) {
                    localFnId = db.targetFunctionId();
                    argBind = db.binding();
                    ext = db.externalTarget();
                    extSig = ext != null ? ext.signature() : null;
                    hasBind = true;
                } else if (call.target() instanceof HirCallTarget.DirectStaticMethod dsm) {
                    localFnId = dsm.targetFunctionId();
                    argBind = dsm.binding();
                    ext = dsm.externalTarget();
                    extSig = ext != null ? ext.signature() : null;
                    hasBind = true;
                } else if (call.target() instanceof HirCallTarget.DirectThisMethod dtm) {
                    localFnId = dtm.targetFunctionId();
                    argBind = dtm.binding();
                    extSig = dtm.externalSignature();
                    hasBind = true;
                } else if (call.target() instanceof HirCallTarget.Interface iface) {
                    argBind = iface.binding();
                    extSig = iface.signature();
                    hasBind = true;
                } else if (call.target() instanceof HirCallTarget.Dynamic dyn
                        && dyn.constructorIndex() < 0) {
                    argBind = dyn.binding();
                    extSig = dyn.babbleSig();
                    hasBind = true;
                }
                if (hasBind && isSimplePositionalArgs(call.args(), argBind)) {
                    if (localFnId >= 0) {
                        HirFunction callee = module.function(localFnId);
                        if (callee != null) {
                            boolean transparentRet = calleeHasTransparentReturn(callee);
                            boolean nonAliasingRet =
                                    callee.returnKind().isPrimitive()
                                            || call.meta().unique()
                                            || calleeReturnsFreshOwned(module, callee, 0);
                            if (transparentRet || nonAliasingRet) {
                                unknown(call.receiver());
                                for (int i = 0; i < call.args().size(); i++) {
                                    HirExpr av = call.argExpr(i);
                                    HirParam p =
                                            i < callee.params().size()
                                                    ? callee.params().get(i)
                                                    : null;
                                    boolean constBorrowedProof =
                                            p != null
                                                    && nonAliasingRet
                                                    && p.isBorrow()
                                                    && !p.isMut()
                                                    && !p.isUnique();
                                    boolean bodyProof =
                                            p != null
                                                    && transparentRet
                                                    && !p.isUnique()
                                                    && !p.isMut()
                                                    && calleeParamNeverEscapes(callee, p.var());
                                    boolean ro =
                                            !isExplicitMove(av)
                                                    && (constBorrowedProof || bodyProof);
                                    checkExpr(
                                            av,
                                            ro ? FlowSink.CONSUMED_READ : FlowSink.UNKNOWN_SINK,
                                            -1,
                                            null,
                                            !ro);
                                }
                                return;
                            }
                        }
                    } else if (extSig != null) {
                        boolean nonAliasingRet =
                                extSig.returnKind().isPrimitive() || call.meta().unique();
                        boolean legacyPureTransparent =
                                ext != null
                                        && !ext.hasMutParam()
                                        && !ext.effects().isIO()
                                        && isTransparentReturnDesc(extSig.returnJvmDescriptor());
                        if (nonAliasingRet || legacyPureTransparent) {
                            unknown(call.receiver());
                            for (int i = 0; i < call.args().size(); i++) {
                                HirExpr av = call.argExpr(i);
                                boolean ro =
                                        !isExplicitMove(av)
                                                && (legacyPureTransparent
                                                        || (nonAliasingRet
                                                                && extSig.isConstBorrowedParam(i)));
                                checkExpr(
                                        av,
                                        ro ? FlowSink.CONSUMED_READ : FlowSink.UNKNOWN_SINK,
                                        -1,
                                        null,
                                        !ro);
                            }
                            return;
                        }
                    }
                }
            }
            unknown(call.receiver());
            for (HirCallArg arg : call.args()) {
                unknown(arg.value());
            }
        }
    }

    private static boolean isSimplePositionalArgs(
            List<HirCallArg> args, LoweringTargets.ArgumentBinding binding) {
        for (HirCallArg a : args) {
            if (a.spread() || a.name() != null) {
                return false;
            }
        }
        return binding == null
                || (!binding.reordered()
                        && binding.restParam() < 0
                        && binding.missingParamBits() == 0);
    }

    private static boolean isTransparentReturnDesc(String desc) {
        return desc != null
                && (desc.length() == 1
                        || JvmTensorEmitter.TENSOR_DESC.equals(desc)
                        || ("[" + JvmTensorEmitter.TENSOR_DESC).equals(desc)
                        || "Lorg/babblelang/runtime/jvm/Tuple;".equals(desc));
    }

    private static boolean calleeHasTransparentReturn(HirFunction callee) {
        if (isTransparentReturnDesc(callee.returnNominalDescriptor()) || callee.body().isEmpty()) {
            return true;
        }
        boolean[] opaque = {false};
        for (HirExpr s : callee.body()) {
            scanReturnTransparency(s, opaque);
            if (opaque[0]) {
                return false;
            }
        }
        return isTransparentReturnExpr(callee.body().get(callee.body().size() - 1));
    }

    private static void scanReturnTransparency(HirExpr expr, boolean[] opaque) {
        if (expr == null || opaque[0]) {
            return;
        }
        if (expr instanceof HirExpr.Return r) {
            if (!isTransparentReturnExpr(r.value())) {
                opaque[0] = true;
            }
            return;
        }
        expr.forEachChild(c -> scanReturnTransparency(c, opaque));
    }

    private static boolean isTransparentReturnExpr(HirExpr expr) {
        if (expr == null || expr.meta().kind().isPrimitive()) {
            return true;
        }
        return switch (expr) {
            case HirExpr.Const c -> c.value() == null;
            case HirExpr.Annotation a -> isTransparentReturnExpr(a.operand());
            case HirExpr.Coerce c -> isTransparentReturnExpr(c.operand());
            case HirExpr.As a when a.samTarget() == null -> isTransparentReturnExpr(a.left());
            case HirExpr.Literally l -> isTransparentReturnExpr(l.body());
            case HirExpr.Block b ->
                    b.statements().isEmpty()
                            || isTransparentReturnExpr(
                                    b.statements().get(b.statements().size() - 1));
            case HirExpr.If i ->
                    isTransparentReturnExpr(i.thenBranch())
                            && (i.elseBranch() == null || isTransparentReturnExpr(i.elseBranch()));
            case HirExpr.TensorFusedKernel ignored -> true;
            case HirExpr.Intrinsic in when in.op() instanceof HirIntrinsic.TensorOp -> true;
            case HirExpr.Call call
                    when call.target() instanceof HirCallTarget.CoreCollection cc
                            && "tuple".equals(cc.collectionKind()) -> {
                for (HirCallArg a : call.args()) {
                    if (a.spread()) {
                        yield false;
                    }
                }
                yield true;
            }
            default -> false;
        };
    }

    private static boolean calleeParamNeverEscapes(HirFunction callee, HirVar paramVar) {
        if (paramVar == null || paramVar.cell() || paramVar.isCaptured()) {
            return false;
        }
        int targetId = paramVar.id();
        boolean[] escapes = {false};
        int last = callee.body().size() - 1;
        for (int i = 0; i <= last; i++) {
            scanParamHeapEscape(callee.body().get(i), targetId, false, escapes);
            if (escapes[0]) {
                return false;
            }
        }
        return true;
    }

    private static void scanParamHeapEscape(
            HirExpr expr, int paramVarId, boolean safeRead, boolean[] escapes) {
        if (expr == null || escapes[0]) {
            return;
        }
        switch (expr) {
            case HirExpr.VarRead vr -> {
                if (vr.var().id() == paramVarId && !safeRead) {
                    escapes[0] = true;
                }
            }
            case HirExpr.Annotation a -> {
                boolean next = safeRead && !(a.op() instanceof AnnotationOp.Move);
                scanParamHeapEscape(a.operand(), paramVarId, next, escapes);
            }
            case HirExpr.Coerce c ->
                    scanParamHeapEscape(c.operand(), paramVarId, safeRead, escapes);
            case HirExpr.As a when a.samTarget() == null ->
                    scanParamHeapEscape(a.left(), paramVarId, safeRead, escapes);
            case HirExpr.Literally l ->
                    scanParamHeapEscape(l.body(), paramVarId, safeRead, escapes);
            case HirExpr.Block b -> {
                int last = b.statements().size() - 1;
                for (int i = 0; i < last; i++) {
                    scanParamHeapEscape(b.statements().get(i), paramVarId, false, escapes);
                }
                if (last >= 0) {
                    scanParamHeapEscape(b.statements().get(last), paramVarId, safeRead, escapes);
                }
            }
            case HirExpr.If i -> {
                scanParamHeapEscape(i.cond(), paramVarId, false, escapes);
                scanParamHeapEscape(i.thenBranch(), paramVarId, safeRead, escapes);
                if (i.elseBranch() != null) {
                    scanParamHeapEscape(i.elseBranch(), paramVarId, safeRead, escapes);
                }
            }
            case HirExpr.TensorFusedKernel fk -> {
                for (HirExpr in : fk.inputs()) {
                    scanParamHeapEscape(in, paramVarId, true, escapes);
                }
            }
            case HirExpr.Intrinsic in when in.op() instanceof HirIntrinsic.TensorOp top -> {
                OpKind k = top.plan().kind();
                boolean recvSafe = k != OpKind.OP_WITH_DIMS && (!top.plan().isView() || safeRead);
                if (in.receiver() != null) {
                    scanParamHeapEscape(in.receiver(), paramVarId, recvSafe, escapes);
                }
                for (HirExpr a : in.args()) {
                    scanParamHeapEscape(
                            a,
                            paramVarId,
                            k != OpKind.OP_WITH_DIMS && !top.plan().isView(),
                            escapes);
                }
            }
            case HirExpr.Return r -> scanParamHeapEscape(r.value(), paramVarId, false, escapes);
            default -> expr.forEachChild(c -> scanParamHeapEscape(c, paramVarId, false, escapes));
        }
    }

    private static boolean isExplicitMove(HirExpr expr) {
        HirExpr cur = expr;
        while (cur instanceof HirExpr.Coerce c) {
            cur = c.operand();
        }
        return cur instanceof HirExpr.Annotation a && a.op() instanceof AnnotationOp.Move;
    }

    private static HirVar unwrapDirectVar(HirExpr expr) {
        HirExpr cur = expr;
        while (cur != null) {
            if (cur instanceof HirExpr.VarRead vr) {
                return vr.var();
            }
            if (cur instanceof HirExpr.Annotation a) {
                cur = a.operand();
            } else if (cur instanceof HirExpr.Coerce c) {
                cur = c.operand();
            } else if (cur instanceof HirExpr.As a && a.samTarget() == null) {
                cur = a.left();
            } else if (cur instanceof HirExpr.Intrinsic in
                    && in.op() instanceof HirIntrinsic.TensorOp top
                    && top.plan().isView()) {
                cur = in.receiver();
            } else {
                return null;
            }
        }
        return null;
    }

    private static boolean isNullConst(HirExpr expr) {
        return expr instanceof HirExpr.Const c && c.value() == null;
    }
}
