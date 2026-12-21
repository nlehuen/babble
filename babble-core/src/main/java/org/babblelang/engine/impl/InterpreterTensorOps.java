package org.babblelang.engine.impl;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.babblelang.analysis.ScopeAnalysis;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.analysis.model.TensorCallPlan.OpKind;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.TensorShape.ShapeItem;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedParam;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.parser.BabbleParser;
import org.babblelang.runtime.jvm.Callable;
import org.babblelang.runtime.jvm.Namespace;
import org.babblelang.runtime.tensor.DType;
import org.babblelang.runtime.tensor.Tensor;
import org.babblelang.runtime.tensor.TensorBackend;
import org.babblelang.runtime.tensor.TensorBuilder;
import org.babblelang.runtime.tensor.TensorShapeException;

/**
 * Parse-tree interpreter execution for all {@code BIP033} tensor factories, views, elementwise
 * operators, reductions, contractions, and builders (matching compiled JVM & Wasm bit-for-bit).
 */
final class InterpreterTensorOps {
    private InterpreterTensorOps() {}

    static Object executeCall(
            Interpreter interp, BabbleParser.CallContext ctx, TensorCallPlan plan) {
        Object recv = evalReceiver(interp, ctx, plan);
        Object[] args = evalArgs(interp, ctx);
        int[] dims = resolveShape(interp.namespace(), plan.targetShape());
        DType dtype = plan.dtypeName() != null ? DType.fromBabbleName(plan.dtypeName()) : null;
        return dispatch(plan, recv, dims, args, dtype);
    }

    static Object executeUnary(TensorCallPlan plan, Object operand) {
        return ((Tensor) operand).neg();
    }

    static Object executeBinary(TensorCallPlan plan, Object left, Object right) {
        TensorBackend.BinaryOp bop = TensorBackend.BinaryOp.valueOf(plan.opDetail());
        if (plan.scalarOnLeft()) {
            return Tensor.binaryWithScalar(bop, (Tensor) right, left, true, false);
        }
        if (plan.scalarOnRight()) {
            return Tensor.binaryWithScalar(bop, (Tensor) left, right, false, false);
        }
        return Tensor.binaryAligned(
                bop,
                (Tensor) left,
                (Tensor) right,
                plan.leftBroadcastMap(),
                plan.rightBroadcastMap(),
                false);
    }

    private static Object evalReceiver(
            Interpreter interp, BabbleParser.CallContext ctx, TensorCallPlan plan) {
        OpKind k = plan.kind();
        if (k.name().startsWith("FACTORY_")) {
            return null;
        }
        BabbleParser.NonOrExprContext base = ctx.nonOrExpr();
        if (base instanceof BabbleParser.TypeApplyContext ta) {
            base = ta.nonOrExpr();
        }
        if (base instanceof BabbleParser.SelectorContext sel && sel.nonOrExpr() != null) {
            return interp.visit(sel.nonOrExpr());
        }
        return null;
    }

    private static Object[] evalArgs(Interpreter interp, BabbleParser.CallContext ctx) {
        List<BabbleParser.CallParameterContext> params = ctx.callParameters().callParameter();
        Object[] out = new Object[params.size()];
        for (int i = 0; i < params.size(); i++) {
            out[i] = interp.visit(params.get(i).expression());
        }
        return out;
    }

    private static Object dispatch(
            TensorCallPlan plan, Object recv, int[] dims, Object[] args, DType dtype) {
        return switch (plan.kind()) {
            // Factories
            case FACTORY_ZEROS -> Tensor.zeros(dtype, dims);
            case FACTORY_ONES -> Tensor.ones(dtype, dims);
            case FACTORY_EYE -> Tensor.eye(dtype, dims.length > 0 ? dims[0] : 0);
            case FACTORY_FULL -> Tensor.full(dtype, args[0], dims);
            case FACTORY_OF -> {
                if (plan.nestedOf()) {
                    Tensor[] rows = new Tensor[args.length];
                    for (int i = 0; i < args.length; i++) rows[i] = (Tensor) args[i];
                    yield Tensor.stack(0, rows);
                }
                int[] actualDims =
                        (dims.length == 0 || hasNeg(dims)) ? new int[] {args.length} : dims;
                yield Tensor.ofFlat(dtype, actualDims, args);
            }
            case FACTORY_ARANGE -> {
                if (args.length == 1) {
                    yield Tensor.arange(0, ((Number) args[0]).intValue(), 1);
                } else if (args.length == 2) {
                    yield Tensor.arange(
                            ((Number) args[0]).intValue(), ((Number) args[1]).intValue(), 1);
                } else {
                    yield Tensor.arange(
                            ((Number) args[0]).intValue(),
                            ((Number) args[1]).intValue(),
                            ((Number) args[2]).intValue());
                }
            }
            case FACTORY_RAND -> {
                Random rng = args.length == 1 ? new Random(((Number) args[0]).longValue()) : null;
                yield Tensor.rand(dtype, rng, dims);
            }
            case FACTORY_FROM_ARRAY -> {
                int[] d =
                        (dims.length == 0 || hasNeg(dims))
                                ? new int[] {java.lang.reflect.Array.getLength(args[0])}
                                : dims;
                yield Tensor.fromArray(dtype, args[0], d);
            }
            case FACTORY_FROM_UNIQUE -> {
                int[] d =
                        (dims.length == 0 || hasNeg(dims))
                                ? new int[] {java.lang.reflect.Array.getLength(args[0])}
                                : dims;
                yield Tensor.fromUnique(dtype, args[0], d);
            }
            case FACTORY_FROM_MMAP -> {
                int[] d = dims;
                if (args.length > 3) {
                    d = new int[args.length - 3];
                    for (int i = 3; i < args.length; i++) {
                        d[i - 3] = ((Number) args[i]).intValue();
                    }
                }
                yield Tensor.fromMappedAny(
                        args[0], ((Number) args[1]).longValue(), args[2], dtype, d);
            }
            case FACTORY_BUILDER -> Tensor.builder(dtype, dims);
            case FACTORY_CONCAT -> {
                int ax = plan.resolvedAxes()[0];
                Tensor[] ts = new Tensor[args.length - 1];
                for (int i = 1; i < args.length; i++) ts[i - 1] = (Tensor) args[i];
                yield Tensor.concat(ax, ts);
            }
            case FACTORY_STACK -> {
                int ax = plan.resolvedAxes()[0];
                Tensor[] ts = new Tensor[args.length - 1];
                for (int i = 1; i < args.length; i++) ts[i - 1] = (Tensor) args[i];
                yield Tensor.stack(ax, ts);
            }
            case FACTORY_WHERE ->
                    Tensor.where((Tensor) args[0], (Tensor) args[1], (Tensor) args[2]);
            case FACTORY_EINSUM -> {
                // args can be (spec, t1, t2, ...) for einsum or (t1, t2, label1, ...) for contract
                List<Tensor> tensors = new java.util.ArrayList<>();
                for (Object a : args) {
                    if (a instanceof Tensor tt) tensors.add(tt);
                }
                yield Tensor.einsum(plan.opDetail(), tensors.toArray(Tensor[]::new));
            }
            // Metadata
            case META_RANK -> ((Tensor) recv).rank();
            case META_SIZE -> ((Tensor) recv).size();
            case META_SHAPE -> ((Tensor) recv).shape();
            case META_DTYPE -> ((Tensor) recv).dtype().babbleName();
            case META_IS_CONTIGUOUS -> ((Tensor) recv).isContiguous();
            case META_DIM -> {
                int ax =
                        plan.resolvedAxes() != null && plan.resolvedAxes()[0] >= 0
                                ? plan.resolvedAxes()[0]
                                : ((Number) args[0]).intValue();
                yield ((Tensor) recv).dim(ax);
            }
            // Views
            case VIEW_RELABEL -> recv;
            case VIEW_RESHAPE -> ((Tensor) recv).reshape(dims);
            case VIEW_FLATTEN ->
                    ((Tensor) recv).flatten(plan.resolvedAxes()[0], plan.resolvedAxes()[1]);
            case VIEW_TRANSPOSE ->
                    ((Tensor) recv).transpose(plan.resolvedAxes()[0], plan.resolvedAxes()[1]);
            case VIEW_PERMUTE -> ((Tensor) recv).permute(plan.resolvedAxes());
            case VIEW_UNSQUEEZE -> ((Tensor) recv).unsqueeze(plan.resolvedAxes()[0]);
            case VIEW_SQUEEZE -> ((Tensor) recv).squeeze(plan.resolvedAxes()[0]);
            case VIEW_BROADCAST -> ((Tensor) recv).broadcast(dims);
            case VIEW_SLICE -> {
                int ax = plan.resolvedAxes()[0];
                int start = ((Number) args[1]).intValue();
                int end = ((Number) args[2]).intValue();
                int step = args.length >= 4 ? ((Number) args[3]).intValue() : 1;
                yield ((Tensor) recv).slice(ax, start, end, step);
            }
            case VIEW_INDEX ->
                    ((Tensor) recv).index(plan.resolvedAxes()[0], ((Number) args[1]).intValue());
            case VIEW_UNFOLD ->
                    ((Tensor) recv)
                            .unfold(
                                    plan.resolvedAxes()[0],
                                    ((Number) args[1]).intValue(),
                                    ((Number) args[2]).intValue());
            // Readout & updates
            case OP_GET -> {
                int[] idx = new int[args.length];
                for (int i = 0; i < args.length; i++) idx[i] = ((Number) args[i]).intValue();
                yield ((Tensor) recv).get(idx);
            }
            case OP_ITEM -> ((Tensor) recv).item();
            case OP_CONTIGUOUS -> ((Tensor) recv).contiguous();
            case OP_REPEAT_INTERLEAVE ->
                    ((Tensor) recv)
                            .repeatInterleave(
                                    plan.resolvedAxes()[0], ((Number) args[1]).intValue());
            case OP_SLICE_UPDATE ->
                    ((Tensor) recv)
                            .sliceUpdate(
                                    plan.resolvedAxes()[0],
                                    ((Number) args[1]).intValue(),
                                    (Tensor) args[2]);
            case OP_WITH_DIMS ->
                    ((Callable) args[0])
                            .call(
                                    new Object[] {recv},
                                    null,
                                    new org.babblelang.common.CallSite(
                                            "<tensor>", 0, "withDims", new String[] {"x"}));
            // Math & comparisons
            case OP_UNARY -> evalUnary((Tensor) recv, plan.opDetail());
            case OP_BINARY -> executeBinary(plan, recv, args[0]);
            case OP_CLAMP ->
                    ((Tensor) recv)
                            .clamp(
                                    ((Number) args[0]).doubleValue(),
                                    ((Number) args[1]).doubleValue());
            case OP_CAST -> ((Tensor) recv).cast(dtype);
            // Reductions & selection
            case OP_REDUCE -> evalReduce((Tensor) recv, plan);
            case OP_TOPK ->
                    ((Tensor) recv).topk(plan.resolvedAxes()[0], ((Number) args[1]).intValue());
            case OP_GATHER -> ((Tensor) recv).gather(plan.resolvedAxes()[0], (Tensor) args[1]);
            // Contractions
            case OP_MATMUL -> ((Tensor) recv).matmul((Tensor) args[0]);
            case OP_MATMUL_ACCUM ->
                    ((Tensor) recv)
                            .matmulAccum(
                                    (Tensor) args[0], DType.fromBabbleName(plan.accumDtypeName()));
            case OP_DOT -> ((Tensor) recv).dot((Tensor) args[0]);
            case OP_DOT_SCALAR -> ((Tensor) recv).dotScalar((Tensor) args[0]);
            // Builder methods
            case BUILDER_FILL -> ((TensorBuilder) recv).fill(args[0]);
            case BUILDER_SET -> {
                int[] idx = new int[args.length - 1];
                for (int i = 0; i < idx.length; i++) idx[i] = ((Number) args[i]).intValue();
                yield ((TensorBuilder) recv).set(idx, args[args.length - 1]);
            }
            case BUILDER_BUILD -> ((TensorBuilder) recv).build();
            case BUILDER_SHAPE -> ((TensorBuilder) recv).shape();
        };
    }

    private static Tensor evalUnary(Tensor t, String op) {
        return switch (op) {
            case "NEG" -> t.neg();
            case "EXP" -> t.exp();
            case "LOG" -> t.log();
            case "SQRT" -> t.sqrt();
            case "RSQRT" -> t.rsqrt();
            case "ABS" -> t.abs();
            case "SIN" -> t.sin();
            case "COS" -> t.cos();
            case "TANH" -> t.tanh();
            case "GELU" -> t.gelu();
            case "SIGMOID" -> t.sigmoid();
            case "SILU" -> t.silu();
            default -> throw new TensorShapeException("Unknown tensor unary op: " + op);
        };
    }

    private static Tensor evalReduce(Tensor t, TensorCallPlan plan) {
        int[] axes = plan.resolvedAxes();
        boolean kd = plan.keepDims();
        return switch (plan.opDetail()) {
            case "SUM" -> t.sum(axes, kd);
            case "MEAN" -> t.mean(axes, kd);
            case "MAX" -> t.max(axes, kd);
            case "MIN" -> t.min(axes, kd);
            case "PROD" -> t.prod(axes, kd);
            case "ARGMAX" -> t.argmax(axes, kd);
            default ->
                    throw new TensorShapeException("Unknown tensor reduce op: " + plan.opDetail());
        };
    }

    private static int[] resolveShape(Namespace ns, TensorShape shape) {
        if (shape == null || !shape.isFixedRank()) {
            return new int[0];
        }
        int[] out = new int[shape.fixedRank()];
        for (int i = 0; i < out.length; i++) {
            ShapeItem.Axis ax = (ShapeItem.Axis) shape.items().get(i);
            out[i] = evalDim(ns, ax.dim());
        }
        return out;
    }

    private static int evalDim(Namespace ns, DimExpr dim) {
        return switch (dim) {
            case DimExpr.Const c -> (int) c.value();
            case DimExpr.Dyn ignored -> -1;
            case DimExpr.Var v -> {
                Object val = ns.lookup(v.var().name());
                if (val instanceof Number n) {
                    yield n.intValue();
                }
                throw new TensorShapeException("Unbound runtime dimension: " + v.var().name());
            }
            case DimExpr.Add a -> evalDim(ns, a.left()) + evalDim(ns, a.right());
            case DimExpr.Sub s -> evalDim(ns, s.left()) - evalDim(ns, s.right());
            case DimExpr.Mul m -> evalDim(ns, m.left()) * evalDim(ns, m.right());
            case DimExpr.Div d -> Math.floorDiv(evalDim(ns, d.left()), evalDim(ns, d.right()));
        };
    }

    private static boolean hasNeg(int[] dims) {
        for (int d : dims) {
            if (d < 0) return true;
        }
        return false;
    }

    /**
     * Binds runtime {@code int} values for parameter-derivable {@code dim} type variables of a
     * generic function activation ({@code BIP033} §9.3).
     */
    static void bindDerivedDims(
            Namespace ns,
            ScopeAnalysis scopes,
            BabbleParser.FunctionLiteralContext definition,
            Object[] boundValues) {
        if (scopes == null || boundValues.length == 0) {
            return;
        }
        TypedProgramTree tree = scopes.typedTree();
        if (tree == null) {
            return;
        }
        TypedCallable callable = null;
        for (TypedCallable c : tree.callables()) {
            if (c.astOrigin() == definition) {
                callable = c;
                break;
            }
        }
        if (callable == null) {
            return;
        }
        Map<String, Integer> known = new LinkedHashMap<>();
        int count = Math.min(callable.params().size(), boundValues.length);
        // Pass 1: direct Var and linear/scaled with constant
        for (int i = 0; i < count; i++) {
            if (!(boundValues[i] instanceof Tensor t)) {
                continue;
            }
            TypedParam p = callable.params().get(i);
            if (!(Type.withoutNull(p.type()) instanceof Type.Tensor tensor)) {
                continue;
            }
            TensorShape shape = tensor.shape();
            if (!shape.isFixedRank() || shape.fixedRank() != t.rank()) {
                continue;
            }
            for (int a = 0; a < shape.fixedRank(); a++) {
                DimExpr d = ((ShapeItem.Axis) shape.items().get(a)).dim();
                int actual = t.dim(a);
                switch (d) {
                    case DimExpr.Var v -> known.putIfAbsent(v.var().name(), actual);
                    case DimExpr.Mul m
                            when m.left() instanceof DimExpr.Const c
                                    && m.right() instanceof DimExpr.Var v
                                    && c.value() > 0 ->
                            known.putIfAbsent(v.var().name(), actual / (int) c.value());
                    case DimExpr.Mul m
                            when m.right() instanceof DimExpr.Const c
                                    && m.left() instanceof DimExpr.Var v
                                    && c.value() > 0 ->
                            known.putIfAbsent(v.var().name(), actual / (int) c.value());
                    case DimExpr.Add add
                            when add.left() instanceof DimExpr.Var v
                                    && add.right() instanceof DimExpr.Const c ->
                            known.putIfAbsent(v.var().name(), actual - (int) c.value());
                    case DimExpr.Add add
                            when add.right() instanceof DimExpr.Var v
                                    && add.left() instanceof DimExpr.Const c ->
                            known.putIfAbsent(v.var().name(), actual - (int) c.value());
                    case DimExpr.Sub sub
                            when sub.left() instanceof DimExpr.Var v
                                    && sub.right() instanceof DimExpr.Const c ->
                            known.putIfAbsent(v.var().name(), actual + (int) c.value());
                    default -> {}
                }
            }
        }
        // Pass 2: binary products where one factor is already known (e.g., H * D)
        for (int i = 0; i < count; i++) {
            if (!(boundValues[i] instanceof Tensor t)) {
                continue;
            }
            TypedParam p = callable.params().get(i);
            if (!(Type.withoutNull(p.type()) instanceof Type.Tensor tensor)) {
                continue;
            }
            TensorShape shape = tensor.shape();
            if (!shape.isFixedRank() || shape.fixedRank() != t.rank()) {
                continue;
            }
            for (int a = 0; a < shape.fixedRank(); a++) {
                DimExpr d = ((ShapeItem.Axis) shape.items().get(a)).dim();
                if (d instanceof DimExpr.Mul m
                        && m.left() instanceof DimExpr.Var vl
                        && m.right() instanceof DimExpr.Var vr) {
                    Integer lv = known.get(vl.var().name());
                    Integer rv = known.get(vr.var().name());
                    int actual = t.dim(a);
                    if (lv != null && lv > 0 && rv == null) {
                        known.put(vr.var().name(), actual / lv);
                    } else if (rv != null && rv > 0 && lv == null) {
                        known.put(vl.var().name(), actual / rv);
                    }
                }
            }
        }
        for (Map.Entry<String, Integer> e : known.entrySet()) {
            if (!ns.isDeclared(e.getKey())) {
                ns.defineParameter(e.getKey(), e.getValue(), true);
            }
        }
    }
}
