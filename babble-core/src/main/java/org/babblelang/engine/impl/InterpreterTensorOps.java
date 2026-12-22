package org.babblelang.engine.impl;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.ScopeAnalysis;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.TensorShape.ShapeItem;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.parser.BabbleParser;
import org.babblelang.runtime.jvm.Namespace;
import org.babblelang.runtime.tensor.Tensor;
import org.babblelang.runtime.tensor.TensorBuilder;
import org.babblelang.runtime.tensor.TensorRuntimeBridge;

/**
 * Parse-tree interpreter execution for all {@code BIP033} tensor factories, views, elementwise
 * operators, reductions, contractions, and builders (sharing {@link TensorRuntimeBridge} with the
 * JVM backend for bit-identical parity).
 */
final class InterpreterTensorOps {
    private InterpreterTensorOps() {}

    static Object executeCall(
            Interpreter interp, BabbleParser.CallContext ctx, TensorCallPlan plan) {
        Object recv = evalReceiver(interp, ctx, plan);
        Object[] args = evalArgs(interp, ctx);
        return dispatch(interp.namespace(), plan, recv, args);
    }

    static Object executeUnary(TensorCallPlan plan, Object operand) {
        return ((Tensor) operand).neg();
    }

    static Object executeBinary(TensorCallPlan plan, Object left, Object right) {
        if (plan.scalarOnLeft()) {
            return TensorRuntimeBridge.binaryScalar(
                    (Tensor) right, left, plan.opDetail(), true, false);
        }
        if (plan.scalarOnRight()) {
            return TensorRuntimeBridge.binaryScalar(
                    (Tensor) left, right, plan.opDetail(), false, false);
        }
        return TensorRuntimeBridge.binary(
                (Tensor) left,
                (Tensor) right,
                plan.opDetail(),
                plan.leftBroadcastMap(),
                plan.rightBroadcastMap(),
                false);
    }

    private static Object evalReceiver(
            Interpreter interp, BabbleParser.CallContext ctx, TensorCallPlan plan) {
        if (plan.kind().name().startsWith("FACTORY_")) {
            return null;
        }
        BabbleParser.NonOrExprContext base = ctx.nonOrExpr();
        if (base instanceof BabbleParser.TypeApplyContext ta) {
            base = ta.nonOrExpr();
        }
        return interp.visit(((BabbleParser.SelectorContext) base).nonOrExpr());
    }

    private static Object[] evalArgs(Interpreter interp, BabbleParser.CallContext ctx) {
        List<BabbleParser.CallParameterContext> params = ctx.callParameters().callParameter();
        Object[] out = new Object[params.size()];
        for (int i = 0; i < params.size(); i++) {
            out[i] = interp.visit(params.get(i).expression());
        }
        return out;
    }

    private static Object dispatch(Namespace ns, TensorCallPlan plan, Object recv, Object[] args) {
        String dt = plan.dtypeName();
        return switch (plan.kind()) {
            // Factories
            case FACTORY_ZEROS ->
                    TensorRuntimeBridge.zeros(dt, resolveShape(ns, plan.targetShape()));
            case FACTORY_ONES -> TensorRuntimeBridge.ones(dt, resolveShape(ns, plan.targetShape()));
            case FACTORY_EYE -> TensorRuntimeBridge.eye(dt, resolveShape(ns, plan.targetShape()));
            case FACTORY_FULL ->
                    TensorRuntimeBridge.full(dt, args[0], resolveShape(ns, plan.targetShape()));
            case FACTORY_OF ->
                    TensorRuntimeBridge.of(
                            dt, resolveShape(ns, plan.targetShape()), args, plan.nestedOf());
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
            case FACTORY_RAND ->
                    TensorRuntimeBridge.rand(
                            dt,
                            resolveShape(ns, plan.targetShape()),
                            args.length == 1 ? args[0] : null);
            case FACTORY_FROM_ARRAY ->
                    TensorRuntimeBridge.fromArray(
                            dt, args[0], resolveShape(ns, plan.targetShape()), false);
            case FACTORY_FROM_UNIQUE ->
                    TensorRuntimeBridge.fromArray(
                            dt, args[0], resolveShape(ns, plan.targetShape()), true);
            case FACTORY_FROM_MMAP -> {
                int[] d;
                if (args.length > 3) {
                    d = new int[args.length - 3];
                    for (int i = 3; i < args.length; i++) {
                        d[i - 3] = ((Number) args[i]).intValue();
                    }
                } else {
                    d = resolveShape(ns, plan.targetShape());
                }
                yield TensorRuntimeBridge.fromMmap(
                        args[0], ((Number) args[1]).longValue(), args[2], dt, d);
            }
            case FACTORY_BUILDER ->
                    TensorRuntimeBridge.builder(dt, resolveShape(ns, plan.targetShape()));
            case FACTORY_CONCAT -> {
                Tensor[] ts = new Tensor[args.length - 1];
                for (int i = 1; i < args.length; i++) ts[i - 1] = (Tensor) args[i];
                yield Tensor.concat(plan.resolvedAxes()[0], ts);
            }
            case FACTORY_STACK -> {
                Tensor[] ts = new Tensor[args.length - 1];
                for (int i = 1; i < args.length; i++) ts[i - 1] = (Tensor) args[i];
                yield Tensor.stack(plan.resolvedAxes()[0], ts);
            }
            case FACTORY_WHERE ->
                    Tensor.where((Tensor) args[0], (Tensor) args[1], (Tensor) args[2]);
            case FACTORY_EINSUM -> {
                List<Tensor> tensors = new ArrayList<>();
                for (Object a : args) {
                    if (a instanceof Tensor tt) tensors.add(tt);
                }
                yield Tensor.einsum(plan.opDetail(), tensors.toArray(Tensor[]::new));
            }
            // Metadata
            case META_RANK -> ((Tensor) recv).rank();
            case META_SIZE -> ((Tensor) recv).size();
            case META_SHAPE -> ((Tensor) recv).shape();
            case META_DTYPE -> TensorRuntimeBridge.dtypeName((Tensor) recv);
            case META_IS_CONTIGUOUS -> ((Tensor) recv).isContiguous();
            case META_DIM -> ((Tensor) recv).dim(plan.resolvedAxes()[0]);
            // Views
            case VIEW_RELABEL -> recv;
            case VIEW_RESHAPE -> ((Tensor) recv).reshape(resolveShape(ns, plan.targetShape()));
            case VIEW_FLATTEN ->
                    ((Tensor) recv).flatten(plan.resolvedAxes()[0], plan.resolvedAxes()[1]);
            case VIEW_TRANSPOSE ->
                    ((Tensor) recv).transpose(plan.resolvedAxes()[0], plan.resolvedAxes()[1]);
            case VIEW_PERMUTE -> ((Tensor) recv).permute(plan.resolvedAxes());
            case VIEW_UNSQUEEZE -> ((Tensor) recv).unsqueeze(plan.resolvedAxes()[0]);
            case VIEW_SQUEEZE -> ((Tensor) recv).squeeze(plan.resolvedAxes()[0]);
            case VIEW_BROADCAST -> ((Tensor) recv).broadcast(resolveShape(ns, plan.targetShape()));
            case VIEW_SLICE ->
                    ((Tensor) recv)
                            .slice(
                                    plan.resolvedAxes()[0],
                                    ((Number) args[1]).intValue(),
                                    ((Number) args[2]).intValue(),
                                    args.length >= 4 ? ((Number) args[3]).intValue() : 1);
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
            case OP_WITH_DIMS -> TensorRuntimeBridge.withDims((Tensor) recv, args[0]);
            // Math & comparisons
            case OP_UNARY -> TensorRuntimeBridge.unary((Tensor) recv, plan.opDetail(), false);
            case OP_BINARY -> executeBinary(plan, recv, args[0]);
            case OP_CLAMP ->
                    ((Tensor) recv)
                            .clamp(
                                    ((Number) args[0]).doubleValue(),
                                    ((Number) args[1]).doubleValue());
            case OP_CAST -> TensorRuntimeBridge.cast((Tensor) recv, dt);
            // Reductions & selection
            case OP_REDUCE ->
                    TensorRuntimeBridge.reduce(
                            (Tensor) recv, plan.opDetail(), plan.resolvedAxes(), plan.keepDims());
            case OP_TOPK ->
                    ((Tensor) recv).topk(plan.resolvedAxes()[0], ((Number) args[1]).intValue());
            case OP_GATHER -> ((Tensor) recv).gather(plan.resolvedAxes()[0], (Tensor) args[1]);
            // Contractions
            case OP_MATMUL -> ((Tensor) recv).matmul((Tensor) args[0]);
            case OP_MATMUL_ACCUM ->
                    TensorRuntimeBridge.matmulAccum(
                            (Tensor) recv, (Tensor) args[0], plan.accumDtypeName());
            case OP_MATMUL_MULTI -> {
                Tensor[] weights = new Tensor[args.length];
                for (int i = 0; i < args.length; i++) {
                    weights[i] = (Tensor) args[i];
                }
                yield TensorRuntimeBridge.matmulMulti(
                        weights, (Tensor) recv, plan.accumDtypeName());
            }
            case OP_MATMUL_MULTI_GET -> ((Tensor[]) recv)[((Number) args[0]).intValue()];
            case OP_DOT -> ((Tensor) recv).dot((Tensor) args[0]);
            case OP_DOT_SCALAR -> ((Tensor) recv).dotScalar((Tensor) args[0]);
            case OP_RMS_NORM, OP_RMS_NORM_DIV ->
                    TensorRuntimeBridge.rmsNorm(
                            (Tensor) recv,
                            (Tensor) args[0],
                            ((Number) args[1]).doubleValue(),
                            plan.resolvedAxes(),
                            plan.keepDims(),
                            "addsOne".equals(plan.opDetail()),
                            plan.kind() == TensorCallPlan.OpKind.OP_RMS_NORM_DIV);
            case OP_LAYER_NORM ->
                    TensorRuntimeBridge.layerNorm(
                            (Tensor) recv,
                            (Tensor) args[0],
                            (Tensor) args[1],
                            ((Number) args[2]).doubleValue(),
                            plan.resolvedAxes(),
                            plan.keepDims(),
                            "div".equals(plan.opDetail()));
            case OP_SOFTMAX ->
                    TensorRuntimeBridge.softmax(
                            (Tensor) recv, plan.resolvedAxes(), plan.keepDims());
            case OP_HOIST_CONTIG_FLOAT -> {
                int rank =
                        plan.resolvedAxes() != null && plan.resolvedAxes().length > 0
                                ? plan.resolvedAxes()[0]
                                : 1;
                yield TensorRuntimeBridge.hoistContigFloat((Tensor) recv, rank);
            }
            case OP_GET_HOISTED_FLOAT -> {
                int arity =
                        plan.resolvedAxes() != null && plan.resolvedAxes().length > 0
                                ? plan.resolvedAxes()[0]
                                : 1;
                float[] arr = (float[]) recv;
                Tensor t = (Tensor) args[0];
                if (arity == 2) {
                    int r = ((Number) args[1]).intValue();
                    int c = ((Number) args[2]).intValue();
                    int dim0 = ((Number) args[3]).intValue();
                    int dim1 = ((Number) args[4]).intValue();
                    if (arr != null && r >= 0 && r < dim0 && c >= 0 && c < dim1) {
                        yield arr[r * dim1 + c];
                    }
                    yield t.getFloat2D(r, c);
                }
                int idx = ((Number) args[1]).intValue();
                int dim0 = ((Number) args[2]).intValue();
                if (arr != null && idx >= 0 && idx < dim0) {
                    yield arr[idx];
                }
                yield t.getFloat1D(idx);
            }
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

    private static int[] resolveShape(Namespace ns, TensorShape shape) {
        if (!shape.isFixedRank()) {
            return new int[0];
        }
        int[] out = new int[shape.fixedRank()];
        for (int i = 0; i < out.length; i++) {
            out[i] = evalDim(ns, ((ShapeItem.Axis) shape.items().get(i)).dim());
        }
        return out;
    }

    private static int evalDim(Namespace ns, DimExpr dim) {
        return switch (dim) {
            case DimExpr.Const c -> (int) c.value();
            case DimExpr.Dyn ignored -> -1;
            case DimExpr.Var v -> ((Number) ns.lookup(v.var().name())).intValue();
            case DimExpr.Add a -> evalDim(ns, a.left()) + evalDim(ns, a.right());
            case DimExpr.Sub s -> evalDim(ns, s.left()) - evalDim(ns, s.right());
            case DimExpr.Mul m -> evalDim(ns, m.left()) * evalDim(ns, m.right());
            case DimExpr.Div d -> Math.floorDiv(evalDim(ns, d.left()), evalDim(ns, d.right()));
        };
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
        if (boundValues.length == 0) {
            return;
        }
        TypedProgramTree tree = scopes.typedTree();
        for (TypedCallable c : tree.callables()) {
            if (c.astOrigin() != definition) {
                continue;
            }
            List<TensorShape> shapes = new ArrayList<>();
            List<int[]> actuals = new ArrayList<>();
            int count = Math.min(c.params().size(), boundValues.length);
            for (int i = 0; i < count; i++) {
                if (boundValues[i] instanceof Tensor t
                        && Type.withoutNull(c.params().get(i).type())
                                instanceof Type.Tensor tensor) {
                    shapes.add(tensor.shape());
                    actuals.add(t.shape());
                }
            }
            for (Map.Entry<String, Integer> e :
                    TensorShape.deriveDimValues(shapes, actuals).entrySet()) {
                if (!ns.isDeclared(e.getKey())) {
                    ns.defineParameter(e.getKey(), e.getValue(), true);
                }
            }
            return;
        }
    }
}
