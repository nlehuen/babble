package org.babblelang.opt.hir.ad;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.babblelang.analysis.model.AutogradPlan.ParamTreeNode;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorCallPlan.OpKind;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFieldTarget;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirVar;

/**
 * Infers structural {@link ParamTreeNode} layouts for local {@link HirVar}s and intermediate {@link
 * HirExpr}s inside a differentiated function body, and builds zero / addition {@link HirExpr}s for
 * tangents and cotangents ({@code BIP107-I4}).
 */
final class HirAdTreeInferer {

    private static final ParamTreeNode GENERIC_FLOAT_TENSOR =
            new ParamTreeNode.FloatTensorLeaf(PrimitiveKind.FLOAT, TensorShape.DYN_RANK);

    /** The tree of a value that is not always a record of the same type. */
    private static final ParamTreeNode SEVERAL_TYPES =
            new ParamTreeNode.PassiveLeaf(PrimitiveKind.NONE);

    final Map<Integer, ParamTreeNode> varTrees;
    final IdentityHashMap<HirExpr, ParamTreeNode> exprTrees;
    final ParamTreeNode returnTree;

    private HirAdTreeInferer(
            Map<Integer, ParamTreeNode> varTrees,
            IdentityHashMap<HirExpr, ParamTreeNode> exprTrees,
            ParamTreeNode returnTree) {
        this.varTrees = varTrees;
        this.exprTrees = exprTrees;
        this.returnTree = returnTree;
    }

    ParamTreeNode treeOfVar(HirVar v) {
        if (v == null) {
            return null;
        }
        ParamTreeNode t = varTrees.get(v.id());
        if (t != null) {
            return t;
        }
        if (HirAdScalarRules.isFloatKind(v.primitiveKind())) {
            return new ParamTreeNode.FloatScalarLeaf(v.primitiveKind());
        }
        return null;
    }

    ParamTreeNode treeOfExpr(HirExpr e) {
        if (e == null) {
            return null;
        }
        ParamTreeNode t = exprTrees.get(e);
        if (t != null) {
            return t;
        }
        if (HirAdScalarRules.isFloatKind(e.meta().kind())) {
            return new ParamTreeNode.FloatScalarLeaf(e.meta().kind());
        }
        return e instanceof HirExpr.VarRead vr ? treeOfVar(vr.var()) : null;
    }

    private static Type floatType(PrimitiveKind kind) {
        return switch (kind) {
            case FLOAT -> Type.FLOAT;
            case FLOAT16 -> Type.FLOAT16;
            case BFLOAT16 -> Type.BFLOAT16;
            default -> Type.DOUBLE;
        };
    }

    static ParamTreeNode nonNull(ParamTreeNode tree) {
        return tree instanceof ParamTreeNode.NullableNode n ? nonNull(n.inner()) : tree;
    }

    static HirAdTreeInferer infer(
            HirAdContext ctx, HirFunction fn, Map<Integer, ParamTreeNode> seedParamTrees) {
        Map<Integer, ParamTreeNode> varTrees = new HashMap<>();
        for (int i = 0; i < fn.params().size(); i++) {
            HirParam p = fn.params().get(i);
            ParamTreeNode seed = seedParamTrees.get(i);
            if (seed == null && HirAdScalarRules.isFloatKind(p.kind())) {
                seed = new ParamTreeNode.FloatScalarLeaf(p.kind());
            }
            if (seed != null && p.var() != null) {
                varTrees.put(p.var().id(), seed);
            }
        }
        IdentityHashMap<HirExpr, ParamTreeNode> exprTrees = new IdentityHashMap<>();
        ParamTreeNode last = null;
        for (int round = 0; round < 3; round++) {
            for (HirExpr s : fn.body()) {
                last = eval(ctx, s, varTrees, exprTrees, 0);
            }
        }
        if (last == null && HirAdScalarRules.isFloatKind(fn.returnKind())) {
            last = new ParamTreeNode.FloatScalarLeaf(fn.returnKind());
        }
        return new HirAdTreeInferer(varTrees, exprTrees, last);
    }

    private static ParamTreeNode eval(
            HirAdContext ctx,
            HirExpr expr,
            Map<Integer, ParamTreeNode> varTrees,
            IdentityHashMap<HirExpr, ParamTreeNode> exprTrees,
            int callDepth) {
        if (expr == null) {
            return null;
        }
        PrimitiveKind kind = expr.meta().kind();
        if (HirAdScalarRules.isFloatKind(kind)) {
            expr.forEachChild(c -> eval(ctx, c, varTrees, exprTrees, callDepth));
            ParamTreeNode leaf = new ParamTreeNode.FloatScalarLeaf(kind);
            exprTrees.put(expr, leaf);
            return leaf;
        }
        ParamTreeNode inferred =
                switch (expr) {
                    case HirExpr.VarRead vr -> varTrees.get(vr.var().id());
                    case HirExpr.Def d -> {
                        ParamTreeNode vt = eval(ctx, d.value(), varTrees, exprTrees, callDepth);
                        if (vt != null) {
                            varTrees.put(d.var().id(), mergeTrees(varTrees.get(d.var().id()), vt));
                        }
                        yield vt;
                    }
                    case HirExpr.VarAssign va -> {
                        ParamTreeNode vt = eval(ctx, va.value(), varTrees, exprTrees, callDepth);
                        if (vt != null) {
                            varTrees.put(
                                    va.var().id(), mergeTrees(varTrees.get(va.var().id()), vt));
                        }
                        yield vt;
                    }
                    case HirExpr.Annotation a -> {
                        ParamTreeNode op = eval(ctx, a.operand(), varTrees, exprTrees, callDepth);
                        yield nonNull(op);
                    }
                    case HirExpr.Coerce c -> {
                        ParamTreeNode op = eval(ctx, c.operand(), varTrees, exprTrees, callDepth);
                        yield nonNull(op);
                    }
                    case HirExpr.As a -> {
                        ParamTreeNode op = eval(ctx, a.left(), varTrees, exprTrees, callDepth);
                        yield nonNull(op);
                    }
                    case HirExpr.Block b -> {
                        ParamTreeNode last = null;
                        for (HirExpr s : b.statements()) {
                            last = eval(ctx, s, varTrees, exprTrees, callDepth);
                        }
                        yield last;
                    }
                    case HirExpr.If iff -> {
                        eval(ctx, iff.cond(), varTrees, exprTrees, callDepth);
                        ParamTreeNode t =
                                eval(ctx, iff.thenBranch(), varTrees, exprTrees, callDepth);
                        ParamTreeNode e =
                                eval(ctx, iff.elseBranch(), varTrees, exprTrees, callDepth);
                        ParamTreeNode both = mergeTrees(t, e);
                        yield both != null
                                        && (isConstNull(iff.thenBranch())
                                                || isConstNull(iff.elseBranch()))
                                ? nullable(both)
                                : both;
                    }
                    case HirExpr.Try tr -> {
                        ParamTreeNode merged = null;
                        for (HirExpr s : tr.tryBody()) {
                            merged = eval(ctx, s, varTrees, exprTrees, callDepth);
                        }
                        for (HirExpr.HirCatch c : tr.catches()) {
                            ParamTreeNode ct = null;
                            for (HirExpr s : c.body()) {
                                ct = eval(ctx, s, varTrees, exprTrees, callDepth);
                            }
                            merged = mergeTrees(merged, ct);
                        }
                        for (HirExpr s : tr.finallyBody()) {
                            eval(ctx, s, varTrees, exprTrees, callDepth);
                        }
                        yield merged;
                    }
                    case HirExpr.FieldGet fg
                            when fg.target() instanceof HirFieldTarget.ThisField tf -> {
                        ParamTreeNode rt =
                                nonNull(eval(ctx, fg.receiver(), varTrees, exprTrees, callDepth));
                        if (rt instanceof ParamTreeNode.RecordNode rec) {
                            int pos = findRecordFieldPos(rec, tf.memberIndex());
                            if (pos >= 0) {
                                yield rec.fields().get(pos);
                            }
                        }
                        yield null;
                    }
                    case HirExpr.DirectNew dn -> {
                        eval(ctx, dn.classRef(), varTrees, exprTrees, callDepth);
                        int n = dn.args().size();
                        List<ParamTreeNode> fTrees = new ArrayList<>(n);
                        List<String> fNames = new ArrayList<>(n);
                        int[] mIndices = new int[n];
                        HirClass cls = ctx.classOf(dn);
                        for (int i = 0; i < n; i++) {
                            ParamTreeNode at =
                                    eval(ctx, dn.args().get(i), varTrees, exprTrees, callDepth);
                            PrimitiveKind pk =
                                    i < dn.paramKinds().length
                                            ? dn.paramKinds()[i]
                                            : dn.args().get(i).meta().kind();
                            if (at == null) {
                                at =
                                        HirAdScalarRules.isFloatKind(pk)
                                                ? new ParamTreeNode.FloatScalarLeaf(pk)
                                                : new ParamTreeNode.PassiveLeaf(pk);
                            }
                            fTrees.add(at);
                            mIndices[i] = i;
                            fNames.add(cls.shape().member(i));
                        }
                        yield new ParamTreeNode.RecordNode(
                                null,
                                fNames,
                                mIndices,
                                fTrees,
                                null,
                                new ParamTreeNode.RecordNode.Construction(
                                        dn.classTypeId(),
                                        dn.classJvmName(),
                                        new TypeDescriptor.FastCtor(
                                                0,
                                                dn.paramKinds(),
                                                dn.optionalParamBits(),
                                                dn.plainRecord(),
                                                dn.paramNominalDescriptors(),
                                                dn.valueType(),
                                                dn.directJvmInit(),
                                                dn.singletonBabbleClass())));
                    }
                    case HirExpr.Intrinsic in
                            when in.op() instanceof HirIntrinsic.AutogradOp ao -> {
                        eval(ctx, in.receiver(), varTrees, exprTrees, callDepth);
                        for (HirExpr a : in.args()) {
                            eval(ctx, a, varTrees, exprTrees, callDepth);
                        }
                        yield switch (ao.plan().kind()) {
                            case CHECKPOINT, CUSTOM_VJP -> ao.plan().outputTree();
                            case TREE_SUM_SQ -> null;
                            default -> ao.plan().paramTree();
                        };
                    }
                    case HirExpr.Intrinsic in when in.op() instanceof HirIntrinsic.TensorOp to -> {
                        eval(ctx, in.receiver(), varTrees, exprTrees, callDepth);
                        for (HirExpr a : in.args()) {
                            eval(ctx, a, varTrees, exprTrees, callDepth);
                        }
                        String dt = to.plan().dtypeName();
                        if (to.plan().kind() == OpKind.OP_TOPK
                                && HirAdTensorRules.isFloatDtype(dt)) {
                            yield new ParamTreeNode.TupleNode(
                                    List.of(
                                            new ParamTreeNode.FloatTensorLeaf(
                                                    HirAdContext.primKindOfDtype(dt),
                                                    TensorShape.DYN_RANK),
                                            new ParamTreeNode.PassiveLeaf(PrimitiveKind.NONE)));
                        }
                        if (HirAdTensorRules.isFloatDtype(dt) && kind == PrimitiveKind.NONE) {
                            TensorShape sh =
                                    to.plan().targetShape() != null
                                            ? to.plan().targetShape()
                                            : TensorShape.DYN_RANK;
                            yield new ParamTreeNode.FloatTensorLeaf(
                                    HirAdContext.primKindOfDtype(dt), sh);
                        }
                        yield null;
                    }
                    case HirExpr.Intrinsic in
                            when in.op() instanceof HirIntrinsic.ArrayCreate ac -> {
                        for (HirExpr a : in.args()) {
                            eval(ctx, a, varTrees, exprTrees, callDepth);
                        }
                        yield HirAdScalarRules.isFloatKind(ac.elemKind())
                                ? new ParamTreeNode.ArrayNode(
                                        new ParamTreeNode.FloatScalarLeaf(ac.elemKind()),
                                        new Type.Array(floatType(ac.elemKind())))
                                : null;
                    }
                    case HirExpr.Intrinsic in when in.op() instanceof HirIntrinsic.ArrayOp ao -> {
                        ParamTreeNode rt =
                                nonNull(eval(ctx, in.receiver(), varTrees, exprTrees, callDepth));
                        List<ParamTreeNode> ats = new ArrayList<>(in.args().size());
                        for (HirExpr a : in.args()) {
                            ats.add(eval(ctx, a, varTrees, exprTrees, callDepth));
                        }
                        if (ao.kind()
                                        == org.babblelang.analysis.model.LoweringTargets.ArrayOpKind
                                                .SET
                                && ats.size() == 2
                                && ats.get(1) != null
                                && in.receiver() instanceof HirExpr.VarRead vr) {
                            Type elemType =
                                    ats.get(1).nodeType() != null
                                            ? ats.get(1).nodeType()
                                            : Type.ANY;
                            varTrees.putIfAbsent(
                                    vr.var().id(),
                                    new ParamTreeNode.ArrayNode(
                                            ats.get(1), new Type.Array(elemType)));
                        }
                        if (ao.kind()
                                        == org.babblelang.analysis.model.LoweringTargets.ArrayOpKind
                                                .GET
                                && rt instanceof ParamTreeNode.ArrayNode an) {
                            yield an.element();
                        }
                        yield null;
                    }
                    case HirExpr.Call c -> inferCall(ctx, c, varTrees, exprTrees, callDepth);
                    case HirExpr.Return r -> eval(ctx, r.value(), varTrees, exprTrees, callDepth);
                    default -> {
                        expr.forEachChild(ch -> eval(ctx, ch, varTrees, exprTrees, callDepth));
                        yield null;
                    }
                };
        if (inferred != null) {
            exprTrees.put(expr, inferred);
        }
        return inferred;
    }

    private static ParamTreeNode inferCall(
            HirAdContext ctx,
            HirExpr.Call c,
            Map<Integer, ParamTreeNode> varTrees,
            IdentityHashMap<HirExpr, ParamTreeNode> exprTrees,
            int callDepth) {
        ParamTreeNode rt = nonNull(eval(ctx, c.receiver(), varTrees, exprTrees, callDepth));
        List<ParamTreeNode> ats = new ArrayList<>(c.args().size());
        for (var ca : c.args()) {
            ats.add(eval(ctx, ca.value(), varTrees, exprTrees, callDepth));
        }
        if (c.target() instanceof HirCallTarget.CoreCollection cc) {
            if ("tuple".equals(cc.collectionKind())) {
                List<ParamTreeNode> elems = new ArrayList<>(ats.size());
                for (int i = 0; i < ats.size(); i++) {
                    ParamTreeNode t = ats.get(i);
                    elems.add(
                            t != null
                                    ? t
                                    : new ParamTreeNode.PassiveLeaf(c.argExpr(i).meta().kind()));
                }
                return new ParamTreeNode.TupleNode(elems);
            }
            if ("list".equals(cc.collectionKind()) && !ats.isEmpty() && ats.get(0) != null) {
                return new ParamTreeNode.ListNode(ats.get(0));
            }
        }
        if (c.target() instanceof HirCallTarget.CoreMethod cm
                && "tuple".equals(cm.coreKind())
                && "get".equals(cm.memberName())
                && rt instanceof ParamTreeNode.TupleNode tup
                && !c.args().isEmpty()
                && c.argExpr(0) instanceof HirExpr.Const cst
                && cst.value() instanceof Integer idx
                && idx >= 0
                && idx < tup.elements().size()) {
            return tup.elements().get(idx);
        }
        if (c.target() instanceof HirCallTarget.JavaMethod jm) {
            String mName = jm.target().method().getName();
            if ("get".equals(mName) && rt instanceof ParamTreeNode.ListNode ln) {
                return ln.element();
            }
            if ("add".equals(mName)
                    && !ats.isEmpty()
                    && ats.get(0) != null
                    && c.receiver() instanceof HirExpr.VarRead vr) {
                varTrees.put(vr.var().id(), new ParamTreeNode.ListNode(ats.get(0)));
            }
            if ("set".equals(mName)
                    && ats.size() == 2
                    && ats.get(1) != null
                    && c.receiver() instanceof HirExpr.VarRead vr) {
                varTrees.putIfAbsent(vr.var().id(), new ParamTreeNode.ListNode(ats.get(1)));
            }
        }
        if (callDepth < 4) {
            HirFunction callee = ctx.resolveDirectCallee(c);
            int[] paramToArg = callee != null ? HirAdContext.argumentsOf(c, callee) : null;
            if (paramToArg != null) {
                Map<Integer, ParamTreeNode> subVars = new HashMap<>();
                IdentityHashMap<HirExpr, ParamTreeNode> subExprs = new IdentityHashMap<>();
                for (int p = 0; p < callee.params().size(); p++) {
                    ParamTreeNode s = paramToArg[p] >= 0 ? ats.get(paramToArg[p]) : null;
                    if (s == null && callee.params().get(p).defaultValue() != null) {
                        s =
                                eval(
                                        ctx,
                                        callee.params().get(p).defaultValue(),
                                        subVars,
                                        subExprs,
                                        callDepth + 1);
                    }
                    if (s != null && callee.params().get(p).var() != null) {
                        subVars.put(callee.params().get(p).var().id(), s);
                    }
                }
                ParamTreeNode ret = null;
                for (HirExpr st : callee.body()) {
                    ret = eval(ctx, st, subVars, subExprs, callDepth + 1);
                }
                return ret;
            }
        }
        return null;
    }

    static int findRecordFieldPos(ParamTreeNode.RecordNode rec, int memberIdx) {
        for (int i = 0; i < rec.fields().size(); i++) {
            if (rec.memberIndices()[i] == memberIdx) {
                return i;
            }
        }
        return -1;
    }

    static boolean isConstNull(HirExpr e) {
        if (e == null) {
            return true;
        }
        HirExpr u = HirAdContext.unwrapAnnotations(e);
        return u instanceof HirExpr.Const c && c.value() == null;
    }

    static String treeMapSignature(Map<Integer, ParamTreeNode> paramTrees) {
        if (paramTrees == null || paramTrees.isEmpty()) {
            return "";
        }
        List<Integer> keys = new ArrayList<>(paramTrees.keySet());
        java.util.Collections.sort(keys);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < keys.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            int k = keys.get(i);
            sb.append(k).append('=').append(treeSignature(paramTrees.get(k)));
        }
        return sb.toString();
    }

    static String treeSignature(ParamTreeNode node) {
        if (node == null) {
            return "_";
        }
        return switch (node) {
            case ParamTreeNode.FloatScalarLeaf s -> "S:" + s.kind();
            case ParamTreeNode.FloatTensorLeaf t -> "T:" + t.elemKind() + ":" + t.shape();
            case ParamTreeNode.PassiveLeaf p -> "P:" + p.storageKind();
            case ParamTreeNode.NullableNode n -> "N(" + treeSignature(n.inner()) + ")";
            case ParamTreeNode.TupleNode tup -> {
                StringBuilder sb = new StringBuilder("U(");
                for (int i = 0; i < tup.elements().size(); i++) {
                    if (i > 0) {
                        sb.append(',');
                    }
                    sb.append(treeSignature(tup.elements().get(i)));
                }
                yield sb.append(')').toString();
            }
            case ParamTreeNode.RecordNode rec -> {
                StringBuilder sb =
                        new StringBuilder("R:")
                                .append(rec.shapeId() != null ? rec.shapeId() : "?")
                                .append('(');
                for (int i = 0; i < rec.fields().size(); i++) {
                    if (i > 0) {
                        sb.append(',');
                    }
                    sb.append(treeSignature(rec.fields().get(i)));
                }
                yield sb.append(')').toString();
            }
            case ParamTreeNode.ListNode ln -> "L(" + treeSignature(ln.element()) + ")";
            case ParamTreeNode.ArrayNode an ->
                    "A:" + an.arrayType() + "(" + treeSignature(an.element()) + ")";
            case ParamTreeNode.DynamicTreeNode _ -> "D";
        };
    }

    private static ParamTreeNode mergeTrees(ParamTreeNode a, ParamTreeNode b) {
        if (a == null || b == null) {
            return a != null ? a : b;
        }
        if (a instanceof ParamTreeNode.NullableNode || b instanceof ParamTreeNode.NullableNode) {
            return nullable(mergeTrees(nonNull(a), nonNull(b)));
        }
        if (a == SEVERAL_TYPES || b == SEVERAL_TYPES) {
            return SEVERAL_TYPES;
        }
        return a instanceof ParamTreeNode.RecordNode ra
                        && b instanceof ParamTreeNode.RecordNode rb
                        && !Objects.equals(ra.shapeId(), rb.shapeId())
                ? SEVERAL_TYPES
                : a;
    }

    private static ParamTreeNode nullable(ParamTreeNode tree) {
        return tree instanceof ParamTreeNode.NullableNode
                ? tree
                : new ParamTreeNode.NullableNode(tree);
    }

    static HirExpr buildZero(
            HirAdContext ctx,
            int fnId,
            List<HirVar> declVars,
            ParamTreeNode tree,
            HirExpr primalLike,
            PrimitiveKind kindHint,
            int line) {
        if (HirAdScalarRules.isFloatKind(kindHint)) {
            return HirAdContext.constFloatScalar(0.0, kindHint, line);
        }
        if (tree instanceof ParamTreeNode.PassiveLeaf || kindHint != PrimitiveKind.NONE) {
            return primalLike;
        }
        if (tree instanceof ParamTreeNode.FloatScalarLeaf s) {
            return HirAdContext.constFloatScalar(0.0, s.kind(), line);
        }
        if (tree instanceof ParamTreeNode.NullableNode) {
            return HirTreeIntrinsicLowerer.buildZerosOrOnes(
                    ctx, fnId, declVars, tree, primalLike, false, line);
        }
        if (isConstNull(primalLike)) {
            return HirAdContext.constNull(line);
        }
        if (tree == null) {
            return HirAdTensorOps.zeroTangent(primalLike, line);
        }
        List<HirExpr> stmts = new ArrayList<>();
        HirVar pv = ctx.freshVar(fnId, "$dzP", PrimitiveKind.NONE, false, declVars);
        stmts.add(HirAdContext.def(pv, primalLike, line));
        HirExpr pRef = HirAdContext.varRead(pv, line);
        HirExpr nonNullZero =
                HirTreeIntrinsicLowerer.buildZerosOrOnes(
                        ctx, fnId, declVars, tree, pRef, false, line);
        stmts.add(
                new HirExpr.If(
                        HirAdContext.refEqNull(pRef, line),
                        HirAdContext.constNull(line),
                        HirAdContext.coerceToKind(nonNullZero, PrimitiveKind.NONE, line),
                        HirAdContext.meta(line, PrimitiveKind.NONE)));
        return HirAdContext.block(stmts, List.of(), PrimitiveKind.NONE, line);
    }

    static HirExpr buildAdd(
            HirAdContext ctx,
            int fnId,
            List<HirVar> declVars,
            ParamTreeNode tree,
            HirExpr a,
            HirExpr b,
            PrimitiveKind kindHint,
            int line) {
        if (tree != null) {
            return HirTreeIntrinsicLowerer.buildTreeAdd(ctx, fnId, declVars, tree, a, b, line);
        }
        if (HirAdScalarRules.isFloatKind(kindHint)) {
            return HirAdContext.scalarBin(HirExpr.BinaryOp.ADD, a, b, kindHint, line);
        }
        return HirTreeIntrinsicLowerer.buildTreeAdd(
                ctx, fnId, declVars, GENERIC_FLOAT_TENSOR, a, b, line);
    }
}
