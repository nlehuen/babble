package org.babblelang.engine.impl;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.ScopeAnalysis;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.TensorShape.ShapeItem;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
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

    static Object executeCall(Interpreter interp, AstExpr.Call ctx, TensorCallPlan plan) {
        Object recv = evalReceiver(interp, ctx, plan);
        Object[] args = evalArgs(interp, ctx);
        Namespace ns = interp.namespace();
        Object result = dispatch(ns, plan, recv, args);
        if (!InterpreterAdTape.isTracing()) {
            return result;
        }
        if (recv == null) {
            return InterpreterAdRules.tensorCall(
                    plan, args, result, in -> dispatch(ns, plan, null, in));
        }
        Object[] operands = new Object[args.length + 1];
        operands[0] = recv;
        System.arraycopy(args, 0, operands, 1, args.length);
        return InterpreterAdRules.tensorCall(
                plan,
                operands,
                result,
                in -> dispatch(ns, plan, in[0], Arrays.copyOfRange(in, 1, in.length)));
    }

    static Object executeUnary(TensorCallPlan plan, Object operand) {
        return InterpreterAdRules.unary("NEG", operand);
    }

    static Object executeBinary(TensorCallPlan plan, Object left, Object right) {
        Object result = binary(plan, left, right);
        return InterpreterAdTape.isTracing()
                ? InterpreterAdRules.binaryCall(plan, left, right, (Tensor) result)
                : result;
    }

    private static Object binary(TensorCallPlan plan, Object left, Object right) {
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

    private static Object evalReceiver(Interpreter interp, AstExpr.Call ctx, TensorCallPlan plan) {
        if (plan.kind().name().startsWith("FACTORY_")) {
            return null;
        }
        AstExpr base = ctx.callee();
        if (base instanceof AstExpr.TypeApply ta) {
            base = ta.target();
        }
        return interp.eval(((AstExpr.Select) base).target());
    }

    private static Object[] evalArgs(Interpreter interp, AstExpr.Call ctx) {
        List<AstExpr.CallArg> params = ctx.args();
        Object[] out = new Object[params.size()];
        for (int i = 0; i < params.size(); i++) {
            AstExpr valExpr = params.get(i).value();
            if (isWildcardUnderscore(valExpr)) {
                out[i] = null;
            } else {
                out[i] = interp.widen(valExpr, interp.eval(valExpr));
            }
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
            case FACTORY_FROM_ARRAY, FACTORY_FROM_UNIQUE -> {
                int[] d;
                if (args.length > 1) {
                    d = new int[args.length - 1];
                    for (int i = 1; i < args.length; i++) {
                        d[i - 1] = ((Number) args[i]).intValue();
                    }
                } else {
                    d = resolveShape(ns, plan.targetShape());
                }
                yield TensorRuntimeBridge.fromArray(
                        dt, args[0], d, plan.kind() == TensorCallPlan.OpKind.FACTORY_FROM_UNIQUE);
            }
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
            case VIEW_SLICE_MULTI -> ((Tensor) recv).sliceMulti(args);
            case VIEW_SLICE_AXIS -> {
                int ax =
                        plan.resolvedAxes()[0] >= 0
                                ? plan.resolvedAxes()[0]
                                : ((Number) args[0]).intValue();
                yield ((Tensor) recv).sliceRangeStrict(ax, args[1]);
            }
            case VIEW_INDEX ->
                    ((Tensor) recv).index(plan.resolvedAxes()[0], ((Number) args[1]).intValue());
            case VIEW_SELECT -> {
                int ax =
                        plan.resolvedAxes()[0] >= 0
                                ? plan.resolvedAxes()[0]
                                : ((Number) args[0]).intValue();
                yield ((Tensor) recv).selectStrict(ax, ((Number) args[1]).intValue());
            }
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
            case OP_AT -> {
                int[] idx = new int[args.length];
                for (int i = 0; i < args.length; i++) idx[i] = ((Number) args[i]).intValue();
                yield ((Tensor) recv).at(idx);
            }
            case OP_ITEM -> ((Tensor) recv).item();
            case OP_CONTIGUOUS -> ((Tensor) recv).contiguous();
            case OP_AS_SLICE -> ((Tensor) recv).asSlice();
            case OP_TO_ARRAY -> ((Tensor) recv).toArray();
            case OP_TO_LIST -> ((Tensor) recv).toList();
            case OP_COPY_TO -> {
                int dstOff = args.length >= 2 ? ((Number) args[1]).intValue() : 0;
                ((Tensor) recv).copyTo(args[0], dstOff);
                yield null;
            }
            case OP_COPY_TO_SLICE -> {
                ((Tensor) recv).copyToSlice(args[0]);
                yield null;
            }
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
            case OP_BINARY -> binary(plan, recv, args[0]);
            case OP_SIGN -> ((Tensor) recv).sign();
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
            case OP_SCATTER_ADD ->
                    ((Tensor) recv)
                            .scatterAdd(plan.resolvedAxes()[0], (Tensor) args[1], (Tensor) args[2]);
            // Contractions
            case OP_MATMUL -> ((Tensor) recv).matmul((Tensor) args[0]);
            case OP_MATMUL_ACCUM ->
                    TensorRuntimeBridge.matmulAccum(
                            (Tensor) recv, (Tensor) args[0], plan.accumDtypeName());
            case OP_MATMUL_INDEXED ->
                    TensorRuntimeBridge.matmulIndexed(
                            (Tensor) recv,
                            (Tensor) args[0],
                            (Tensor) args[1],
                            plan.accumDtypeName());
            case OP_VIEW_BACKWARD,
                    OP_TAKE_ALONG,
                    OP_PUT_ALONG,
                    OP_RESHAPE_LIKE,
                    OP_SUM_TO,
                    OP_ZERO_TANGENT,
                    OP_MATMUL_MULTI,
                    OP_MATMUL_MULTI_GET,
                    OP_RMS_NORM,
                    OP_RMS_NORM_DIV,
                    OP_LAYER_NORM,
                    OP_SOFTMAX,
                    OP_ADD_RMS_NORM,
                    OP_ADD_RMS_NORM_DIV,
                    OP_ADD_RMS_NORM_PAIR,
                    OP_ADD_RMS_NORM_DIV_PAIR,
                    OP_ADD_LAYER_NORM,
                    OP_ADD_LAYER_NORM_PAIR,
                    OP_TENSOR_PAIR_GET,
                    OP_MATMUL_NT,
                    OP_MATMUL_TN,
                    OP_MATMUL_BIAS,
                    OP_MATMUL_SCALE,
                    OP_LOG_SOFTMAX,
                    OP_FLASH_ATTENTION,
                    OP_HOIST_CONTIG_FLOAT,
                    OP_GET_HOISTED_FLOAT ->
                    throw new IllegalStateException(
                            "Optimizer-only tensor op in interpreter: " + plan.kind());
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
        return evalDimWithThis(ns, dim, null);
    }

    static int evalDimWithThis(Namespace ns, DimExpr dim, Object thisOverride) {
        return switch (dim) {
            case DimExpr.Const c -> (int) c.value();
            case DimExpr.Dyn ignored -> -1;
            case DimExpr.Var v -> ((Number) ns.lookup(v.var().name())).intValue();
            case DimExpr.Path p -> evalPathDim(ns, p, thisOverride);
            case DimExpr.Add a ->
                    evalDimWithThis(ns, a.left(), thisOverride)
                            + evalDimWithThis(ns, a.right(), thisOverride);
            case DimExpr.Sub s ->
                    evalDimWithThis(ns, s.left(), thisOverride)
                            - evalDimWithThis(ns, s.right(), thisOverride);
            case DimExpr.Mul m ->
                    evalDimWithThis(ns, m.left(), thisOverride)
                            * evalDimWithThis(ns, m.right(), thisOverride);
            case DimExpr.Div d ->
                    Math.floorDiv(
                            evalDimWithThis(ns, d.left(), thisOverride),
                            evalDimWithThis(ns, d.right(), thisOverride));
        };
    }

    private static int evalPathDim(Namespace ns, DimExpr.Path p, Object thisOverride) {
        Object cur =
                p.root() instanceof TensorShape.DimRoot.This
                        ? (thisOverride != null ? thisOverride : ns.lookup("this"))
                        : ns.lookup(p.root().format());
        for (String field : p.fields()) {
            cur = org.babblelang.runtime.jvm.Members.select(cur, field, null);
        }
        return ((Number) cur).intValue();
    }

    static void checkWhereConstraints(
            Namespace ns, Object instance, java.util.List<TensorShape.DimConstraint> checks) {
        for (TensorShape.DimConstraint dc : checks) {
            int lhs = evalDimWithThis(ns, dc.left(), instance);
            int rhs = evalDimWithThis(ns, dc.right(), instance);
            if (lhs != rhs) {
                throw new org.babblelang.runtime.jvm.BabbleException(
                        "Dimension constraint failed: " + dc.format());
            }
        }
    }

    static boolean matchesDependentChecks(
            Namespace ns,
            Object value,
            org.babblelang.analysis.LoweringMetadata lowering,
            AstNode ctx) {
        if (!org.babblelang.runtime.jvm.Types.matches(value, lowering.checkedType(ctx))) {
            return false;
        }
        if (value == null) {
            return true;
        }
        var dimRefs = lowering.dimRefinements(ctx);
        if (!dimRefs.isEmpty() && !matchesDimRefinements(ns, value, dimRefs)) {
            return false;
        }
        var tenShape = lowering.tensorCheckShape(ctx);
        return tenShape == null || matchesRankedShape(ns, value, tenShape);
    }

    static Object checkDependentChecks(
            Namespace ns,
            Object value,
            org.babblelang.analysis.LoweringMetadata lowering,
            AstNode ctx) {
        String targetDesc = lowering.checkedType(ctx);
        Object checked = org.babblelang.runtime.jvm.Types.check(value, targetDesc);
        if (checked != null) {
            var dimRefs = lowering.dimRefinements(ctx);
            if (!dimRefs.isEmpty()) {
                checkDimRefinements(ns, checked, dimRefs, targetDesc);
            }
            var tenShape = lowering.tensorCheckShape(ctx);
            if (tenShape != null) {
                checkRankedShape(ns, checked, tenShape, targetDesc);
            }
        }
        return checked;
    }

    static boolean matchesDimRefinements(
            Namespace ns, Object instance, java.util.Map<String, DimExpr> refinements) {
        for (java.util.Map.Entry<String, DimExpr> e : refinements.entrySet()) {
            Object fieldVal = org.babblelang.runtime.jvm.Members.select(instance, e.getKey(), null);
            if (((Number) fieldVal).intValue() != evalDimWithThis(ns, e.getValue(), null)) {
                return false;
            }
        }
        return true;
    }

    static void checkDimRefinements(
            Namespace ns,
            Object instance,
            java.util.Map<String, DimExpr> refinements,
            String targetDesc) {
        for (java.util.Map.Entry<String, DimExpr> e : refinements.entrySet()) {
            Object fieldVal = org.babblelang.runtime.jvm.Members.select(instance, e.getKey(), null);
            if (((Number) fieldVal).intValue() != evalDimWithThis(ns, e.getValue(), null)) {
                throw new org.babblelang.runtime.jvm.BabbleException(
                        "Type error: expected "
                                + targetDesc
                                + " ("
                                + e.getKey()
                                + " == "
                                + e.getValue().format()
                                + ")");
            }
        }
    }

    /** A {@code _} selector. No scope ever declares the name {@code _}. */
    private static boolean isWildcardUnderscore(AstExpr expr) {
        return expr instanceof AstExpr.Ident id && "_".equals(id.name());
    }

    private static int rankedDimAt(Object val, int axis) {
        if (val instanceof Tensor t) {
            return t.dim(axis);
        }
        return org.babblelang.runtime.jvm.NdSeqRuntime.dim(val, axis);
    }

    static boolean matchesRankedShape(Namespace ns, Object val, TensorShape shape) {
        for (int i = 0; i < shape.fixedRank(); i++) {
            DimExpr d = ((ShapeItem.Axis) shape.items().get(i)).dim();
            if (!(d instanceof DimExpr.Dyn)
                    && rankedDimAt(val, i) != evalDimWithThis(ns, d, null)) {
                return false;
            }
        }
        return true;
    }

    static void checkRankedShape(Namespace ns, Object val, TensorShape shape, String targetDesc) {
        for (int i = 0; i < shape.fixedRank(); i++) {
            DimExpr d = ((ShapeItem.Axis) shape.items().get(i)).dim();
            if (!(d instanceof DimExpr.Dyn)
                    && rankedDimAt(val, i) != evalDimWithThis(ns, d, null)) {
                throw new org.babblelang.runtime.jvm.BabbleException(
                        "Type error: expected "
                                + targetDesc
                                + " (axis "
                                + i
                                + " == "
                                + d.format()
                                + ")");
            }
        }
    }

    /**
     * Binds runtime {@code int} values for parameter-derivable {@code dim} type variables of a
     * generic function activation ({@code BIP033} §9.3, {@code BIP108}).
     */
    static void bindDerivedDims(
            Namespace ns, ScopeAnalysis scopes, AstExpr.Fn definition, Object[] boundValues) {
        if (boundValues.length == 0) {
            return;
        }
        scopes.typedTree().callables().stream()
                .filter(c -> c.astOrigin() == definition)
                .findFirst()
                .ifPresent(c -> bindDerivedDims(ns, c, boundValues));
    }

    private static void bindDerivedDims(Namespace ns, TypedCallable c, Object[] boundValues) {
        List<TensorShape> shapes = new ArrayList<>();
        List<int[]> actuals = new ArrayList<>();
        int count = Math.min(c.params().size(), boundValues.length);
        for (int i = 0; i < count; i++) {
            Object bv = boundValues[i];
            if (bv == null) {
                continue;
            }
            Type pt = Type.withoutNull(c.params().get(i).type());
            if (pt instanceof Type.Tensor tensor) {
                shapes.add(tensor.shape());
                actuals.add(((Tensor) bv).shape());
            } else if (pt instanceof Type.Array arr) {
                shapes.add(arr.shape());
                actuals.add(org.babblelang.runtime.jvm.NdSeqRuntime.shape(bv));
            } else if (pt instanceof Type.Slice sl) {
                shapes.add(sl.shape());
                actuals.add(org.babblelang.runtime.jvm.NdSeqRuntime.shape(bv));
            }
        }
        for (Map.Entry<String, Integer> e :
                TensorShape.deriveDimValues(shapes, actuals).entrySet()) {
            if (!ns.isDeclared(e.getKey())) {
                ns.defineParameter(e.getKey(), e.getValue(), true);
            }
        }
    }
}
