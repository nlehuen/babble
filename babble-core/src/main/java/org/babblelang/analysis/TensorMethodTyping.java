package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.SymbolId;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.analysis.model.TensorCallPlan.OpKind;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.TensorShape.ShapeItem;
import org.babblelang.analysis.model.TupleElem;
import org.babblelang.analysis.model.TupleType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.types.ConstraintStore;
import org.babblelang.analysis.types.DimAlgebra;
import org.babblelang.analysis.types.TensorTypeAlgebra;
import org.babblelang.analysis.types.TypeAlgebra;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;

/**
 * Instance-method typing for Babble tensors: metadata, views, readouts, updates, reductions,
 * contractions, and {@code withDims} ({@code BIP033-I3} & {@code P4}).
 */
final class TensorMethodTyping {
    private TensorMethodTyping() {}

    // ---------------------------------------------------------------- tensor instance methods

    static Type callTensorMethod(
            TypeChecker checker,
            Type.Tensor t,
            Type.TensorMethod tm,
            List<AstExpr.CallArg> args,
            AstExpr.Call ctx,
            Type expected) {
        String name = tm.name();
        String dt = TensorTypes.dtypeNameOf(t.element());
        return switch (name) {
            // Metadata
            case "rank" -> {
                TensorCallTyping.requireArgCount(checker, name, args, 0, 0, ctx);
                checker.walk.tensorPlans.put(
                        ctx,
                        new TensorCallPlan(
                                OpKind.META_RANK,
                                null,
                                dt,
                                null,
                                t.shape(),
                                null,
                                null,
                                null,
                                false,
                                false,
                                false,
                                false,
                                false,
                                false));
                yield Type.INT;
            }
            case "size" -> {
                TensorCallTyping.requireArgCount(checker, name, args, 0, 0, ctx);
                checker.walk.tensorPlans.put(
                        ctx,
                        new TensorCallPlan(
                                OpKind.META_SIZE,
                                null,
                                dt,
                                null,
                                t.shape(),
                                null,
                                null,
                                null,
                                false,
                                false,
                                false,
                                false,
                                false,
                                false));
                yield Type.LONG;
            }
            case "shape" -> {
                TensorCallTyping.requireArgCount(checker, name, args, 0, 0, ctx);
                checker.walk.tensorPlans.put(
                        ctx, TensorCallPlan.simple(OpKind.META_SHAPE, dt, false));
                yield new Type.Array(Type.INT);
            }
            case "dtype" -> {
                TensorCallTyping.requireArgCount(checker, name, args, 0, 0, ctx);
                checker.walk.tensorPlans.put(
                        ctx,
                        new TensorCallPlan(
                                OpKind.META_DTYPE,
                                null,
                                dt,
                                null,
                                t.shape(),
                                null,
                                null,
                                null,
                                false,
                                false,
                                false,
                                false,
                                false,
                                false));
                yield Type.STRING;
            }
            case "isContiguous" -> {
                TensorCallTyping.requireArgCount(checker, name, args, 0, 0, ctx);
                checker.walk.tensorPlans.put(
                        ctx, TensorCallPlan.simple(OpKind.META_IS_CONTIGUOUS, dt, false));
                yield Type.BOOL;
            }
            case "dim" -> {
                if (!TensorCallTyping.requireArgCount(checker, "dim", args, 1, 1, ctx)) {
                    yield Type.ERROR;
                }
                Integer ax =
                        TensorCallTyping.resolveAxis(checker, args.getFirst().value(), t.shape());
                if (ax == null) {
                    yield Type.ERROR;
                }
                checker.walk.tensorPlans.put(
                        ctx,
                        new TensorCallPlan(
                                OpKind.META_DIM,
                                null,
                                dt,
                                null,
                                t.shape(),
                                new int[] {ax},
                                null,
                                null,
                                false,
                                false,
                                false,
                                false,
                                false,
                                false));
                yield Type.NONNEG_INT;
            }
            // Explicit-of shape/dtype methods
            case "relabel" -> {
                TensorCallTyping.requireArgCount(checker, "relabel", args, 0, 0, ctx);
                TensorShape target = tm.explicitShape() != null ? tm.explicitShape() : t.shape();
                checker.walk.tensorPlans.put(
                        ctx,
                        new TensorCallPlan(
                                OpKind.VIEW_RELABEL,
                                null,
                                dt,
                                null,
                                target,
                                null,
                                null,
                                null,
                                false,
                                true,
                                false,
                                false,
                                false,
                                false));
                yield new Type.Tensor(t.element(), target);
            }
            case "reshape" -> {
                TensorCallTyping.requireArgCount(checker, "reshape", args, 0, 0, ctx);
                TensorShape target = tm.explicitShape();
                if (target == null) {
                    checker.warn(
                            "reshape requires explicit target shape: x.reshape of (...) ()", ctx);
                    yield Type.ERROR;
                }
                checker.walk.tensorPlans.put(
                        ctx,
                        new TensorCallPlan(
                                OpKind.VIEW_RESHAPE,
                                null,
                                dt,
                                null,
                                target,
                                null,
                                null,
                                null,
                                false,
                                true,
                                false,
                                false,
                                false,
                                false));
                yield new Type.Tensor(t.element(), target);
            }
            case "broadcast" -> {
                TensorCallTyping.requireArgCount(checker, "broadcast", args, 0, 0, ctx);
                TensorShape target = tm.explicitShape();
                if (target == null) {
                    checker.warn(
                            "broadcast requires explicit target shape: x.broadcast of (...) ()",
                            ctx);
                    yield Type.ERROR;
                }
                boolean staticBroadcastOk =
                        t.shape().isFixedRank()
                                && target.isFixedRank()
                                && !t.shape().hasDyn()
                                && !target.hasDyn();
                checker.walk.tensorPlans.put(
                        ctx,
                        new TensorCallPlan(
                                OpKind.VIEW_BROADCAST,
                                null,
                                dt,
                                staticBroadcastOk ? "static" : null,
                                target,
                                null,
                                null,
                                null,
                                false,
                                true,
                                false,
                                false,
                                false,
                                false));
                yield new Type.Tensor(t.element(), target);
            }
            case "cast" -> {
                TensorCallTyping.requireArgCount(checker, "cast", args, 0, 0, ctx);
                Type targetDType = tm.explicitDType();
                if (targetDType == null) {
                    checker.warn("cast requires explicit target dtype: x.cast of float ()", ctx);
                    yield Type.ERROR;
                }
                String targetDt = TensorTypes.dtypeNameOf(targetDType);
                checker.walk.tensorPlans.put(
                        ctx,
                        new TensorCallPlan(
                                OpKind.OP_CAST,
                                dt,
                                targetDt,
                                null,
                                t.shape(),
                                null,
                                null,
                                null,
                                false,
                                false,
                                false,
                                false,
                                false,
                                false));
                yield new Type.Tensor(targetDType, t.shape());
            }
            // Structural views
            case "flatten" -> callFlatten(checker, t, args, ctx);
            case "transpose" -> callTranspose(checker, t, args, ctx);
            case "permute" -> callPermute(checker, t, args, ctx);
            case "unsqueeze" -> callUnsqueeze(checker, t, args, ctx);
            case "squeeze" -> callSqueeze(checker, t, args, ctx);
            case "slice" -> callSlice(checker, t, args, ctx);
            case "sliceAxis" ->
                    ArraySliceViewAndBlasTyping.callTensorSliceAxis(checker, t, args, ctx);
            case "select" -> ArraySliceViewAndBlasTyping.callTensorSelect(checker, t, args, ctx);
            case "index" -> callIndex(checker, t, args, ctx);
            case "unfold" -> callUnfold(checker, t, args, ctx);
            // Element readout & updates
            case "at" -> ArraySliceViewAndBlasTyping.callTensorAt(checker, t, args, ctx);
            case "get" -> callGet(checker, t, args, ctx);
            case "item" -> {
                TensorCallTyping.requireArgCount(checker, "item", args, 0, 0, ctx);
                if (t.shape().isFixedRank() && t.shape().fixedRank() != 0) {
                    checker.warn("item() requires a 0-D scalar tensor, got " + t, ctx);
                    yield Type.ERROR;
                }
                checker.walk.tensorPlans.put(ctx, TensorCallPlan.simple(OpKind.OP_ITEM, dt, false));
                yield t.element();
            }
            case "contiguous" -> {
                TensorCallTyping.requireArgCount(checker, "contiguous", args, 0, 0, ctx);
                checker.walk.tensorPlans.put(
                        ctx, TensorCallPlan.simple(OpKind.OP_CONTIGUOUS, dt, false));
                yield t;
            }
            case "asSlice" -> {
                TensorCallTyping.requireArgCount(checker, "asSlice", args, 0, 0, ctx);
                if (t.shape().isFixedRank() && t.shape().fixedRank() == 0) {
                    checker.warn(
                            "Tensor rank mismatch: asSlice() requires rank >= 1, got " + t, ctx);
                    yield Type.ERROR;
                }
                checker.walk.tensorPlans.put(
                        ctx, TensorCallPlan.simple(OpKind.OP_AS_SLICE, dt, false));
                yield Type.nullable(new Type.Slice(t.element(), t.shape()));
            }
            case "toArray" -> {
                TensorCallTyping.requireArgCount(checker, "toArray", args, 0, 0, ctx);
                if (t.shape().isFixedRank() && t.shape().fixedRank() == 0) {
                    checker.warn(
                            "Tensor rank mismatch: toArray() requires rank >= 1, got "
                                    + t
                                    + " (use .item())",
                            ctx);
                    yield Type.ERROR;
                }
                checker.walk.tensorPlans.put(
                        ctx, TensorCallPlan.simple(OpKind.OP_TO_ARRAY, dt, false));
                yield new Type.Array(t.element(), t.shape());
            }
            case "toList" -> {
                TensorCallTyping.requireArgCount(checker, "toList", args, 0, 0, ctx);
                checker.walk.tensorPlans.put(
                        ctx, TensorCallPlan.simple(OpKind.OP_TO_LIST, dt, false));
                yield new JavaInstanceType(List.class, List.of(t.element()));
            }
            case "copyTo" -> {
                if (!TensorCallTyping.requireArgCount(checker, "copyTo", args, 1, 2, ctx)) {
                    yield Type.ERROR;
                }
                Type dstProbe = checker.synth(args.get(0).value());
                if (dstProbe instanceof Type.Slice dstSlice) {
                    if (args.size() != 1) {
                        checker.synth(args.get(1).value());
                        checker.warn(
                                "Offset argument is not supported when copying into a slice;"
                                        + " sub-slice the destination first",
                                ctx);
                        yield Type.ERROR;
                    }
                    if (!dstSlice.element().equals(t.element())) {
                        checker.reportTypeMismatch(
                                dstSlice,
                                new Type.Slice(t.element(), t.shape()),
                                args.get(0).value());
                        yield Type.ERROR;
                    }
                    if (!ArraySliceCallTyping.checkCompatibleShapes(
                            checker, t.shape(), dstSlice.shape(), ctx)) {
                        yield Type.ERROR;
                    }
                    checker.walk.tensorPlans.put(
                            ctx, TensorCallPlan.simple(OpKind.OP_COPY_TO_SLICE, dt, false));
                    yield Type.NULL;
                }
                if (dstProbe instanceof Type.Array dstArr && !dstArr.isRank1()) {
                    if (args.size() != 1) {
                        checker.synth(args.get(1).value());
                        checker.warn(
                                "Offset argument is only supported on 1-D destination arrays", ctx);
                        yield Type.ERROR;
                    }
                    if (!dstArr.element().equals(t.element())) {
                        checker.reportTypeMismatch(
                                dstArr,
                                new Type.Array(t.element(), t.shape()),
                                args.get(0).value());
                        yield Type.ERROR;
                    }
                    if (!ArraySliceCallTyping.checkCompatibleShapes(
                            checker, t.shape(), dstArr.shape(), ctx)) {
                        yield Type.ERROR;
                    }
                    checker.walk.tensorPlans.put(
                            ctx, TensorCallPlan.simple(OpKind.OP_COPY_TO_SLICE, dt, false));
                    yield Type.NULL;
                }
                Type expectedArr = new Type.Array(t.element());
                checker.subsumes(args.get(0).value(), dstProbe, expectedArr);
                if (args.size() == 2) {
                    Type offType = checker.check(args.get(1).value(), Type.INT);
                    checker.subsumes(args.get(1).value(), offType, Type.INT);
                }
                checker.walk.tensorPlans.put(
                        ctx, TensorCallPlan.simple(OpKind.OP_COPY_TO, dt, false));
                yield Type.NULL;
            }
            case "repeatInterleave" -> callRepeatInterleave(checker, t, args, ctx);
            case "sliceUpdate" -> callSliceUpdate(checker, t, args, ctx);
            case "withDims" -> callWithDims(checker, t, args, ctx, expected);
            // Math ufuncs
            case "exp",
                    "log",
                    "sqrt",
                    "rsqrt",
                    "abs",
                    "sin",
                    "cos",
                    "tanh",
                    "gelu",
                    "sigmoid",
                    "silu" -> {
                TensorCallTyping.requireArgCount(checker, name, args, 0, 0, ctx);
                checker.walk.tensorPlans.put(
                        ctx,
                        new TensorCallPlan(
                                OpKind.OP_UNARY,
                                name.toUpperCase(Locale.ROOT),
                                dt,
                                null,
                                t.shape(),
                                null,
                                null,
                                null,
                                false,
                                false,
                                false,
                                false,
                                false,
                                false));
                yield t;
            }
            case "sign" -> {
                TensorCallTyping.requireArgCount(checker, name, args, 0, 0, ctx);
                if (t.element() == Type.BOOL) {
                    checker.warn("sign() is not supported on bool tensor: " + t, ctx);
                    yield Type.ERROR;
                }
                checker.walk.tensorPlans.put(
                        ctx,
                        new TensorCallPlan(
                                OpKind.OP_SIGN,
                                null,
                                dt,
                                null,
                                t.shape(),
                                null,
                                null,
                                null,
                                false,
                                false,
                                false,
                                false,
                                false,
                                false));
                yield t;
            }
            case "clamp" -> {
                if (!TensorCallTyping.requireArgCount(checker, "clamp", args, 2, 2, ctx)) {
                    yield Type.ERROR;
                }
                Type lo = checker.check(args.get(0).value(), t.element());
                Type hi = checker.check(args.get(1).value(), t.element());
                TensorCallTyping.checkScalarForTensor(
                        checker, lo, t.element(), args.get(0).value());
                TensorCallTyping.checkScalarForTensor(
                        checker, hi, t.element(), args.get(1).value());
                checker.walk.tensorPlans.put(
                        ctx, TensorCallPlan.simple(OpKind.OP_CLAMP, dt, false));
                yield t;
            }
            // Elementwise comparisons & binary methods
            case "eq", "ne", "lt", "le", "gt", "ge" -> {
                if (!TensorCallTyping.requireArgCount(checker, name, args, 1, 1, ctx)) {
                    yield Type.ERROR;
                }
                Type rhs = checker.check(args.getFirst().value(), t.element());
                String opName = name.toUpperCase(Locale.ROOT);
                Type.Tensor rt =
                        TensorCallTyping.asOrCoerceTensor(checker, args.getFirst().value(), rhs);
                if (rt != null) {
                    yield TensorCallTyping.checkTensorTensorBinary(
                            checker, opName, t, rt, ctx, true);
                }
                TensorCallTyping.checkScalarForTensor(
                        checker, rhs, t.element(), args.getFirst().value());
                checker.walk.tensorPlans.put(
                        ctx,
                        new TensorCallPlan(
                                OpKind.OP_BINARY,
                                opName,
                                "bool",
                                null,
                                t.shape(),
                                null,
                                null,
                                null,
                                false,
                                false,
                                false,
                                false,
                                true,
                                false));
                yield new Type.Tensor(Type.BOOL, t.shape());
            }
            case "pow" -> {
                if (!TensorCallTyping.requireArgCount(checker, "pow", args, 1, 1, ctx)) {
                    yield Type.ERROR;
                }
                Type rhs = checker.check(args.getFirst().value(), t.element());
                Type.Tensor rt =
                        TensorCallTyping.asOrCoerceTensor(checker, args.getFirst().value(), rhs);
                if (rt != null) {
                    yield TensorCallTyping.checkTensorTensorBinary(
                            checker, "POW", t, rt, ctx, false);
                }
                TensorCallTyping.checkScalarForTensor(
                        checker, rhs, t.element(), args.getFirst().value());
                checker.walk.tensorPlans.put(
                        ctx,
                        new TensorCallPlan(
                                OpKind.OP_BINARY,
                                "POW",
                                dt,
                                null,
                                t.shape(),
                                null,
                                null,
                                null,
                                false,
                                false,
                                false,
                                false,
                                true,
                                false));
                yield t;
            }
            // Reductions (note: max/min also support binary elementwise if arg 0 is a Tensor!)
            case "sum", "mean", "max", "min", "prod", "argmax" ->
                    callReduceOrBinaryMinMax(checker, t, name, args, ctx);
            case "topk" -> callTopk(checker, t, args, ctx);
            case "gather" -> callGather(checker, t, args, ctx);
            case "scatterAdd" -> callScatterAdd(checker, t, args, ctx);
            case "matmul", "matmulAccum" -> callMatmul(checker, t, tm, args, ctx);
            case "matmulIndexed" -> callMatmulIndexed(checker, t, tm, args, ctx);
            case "dot", "dotScalar" -> callDot(checker, t, "dotScalar".equals(name), args, ctx);
            default -> {
                TensorCallTyping.synthAll(checker, args);
                checker.warn("No such member in " + t + ": " + name, ctx);
                yield Type.ERROR;
            }
        };
    }

    private static Type callFlatten(
            TypeChecker checker, Type.Tensor t, List<AstExpr.CallArg> args, AstExpr.Call ctx) {
        if (!TensorCallTyping.requireArgCount(checker, "flatten", args, 0, 2, ctx)) {
            return Type.ERROR;
        }
        int rank = t.shape().isFixedRank() ? t.shape().fixedRank() : -1;
        int start = 0;
        int end = rank > 0 ? rank - 1 : -1;
        if (!args.isEmpty()) {
            Integer s = TensorCallTyping.resolveAxis(checker, args.get(0).value(), t.shape());
            if (s == null) {
                return Type.ERROR;
            }
            start = s;
        }
        if (args.size() == 2) {
            Integer e = TensorCallTyping.resolveAxis(checker, args.get(1).value(), t.shape());
            if (e == null) {
                return Type.ERROR;
            }
            end = e;
        }
        TensorShape outShape = TensorShape.DYN_RANK;
        if (t.shape().isFixedRank()) {
            if (rank == 0) {
                outShape = new TensorShape(List.of(new ShapeItem.Axis(null, new DimExpr.Const(1))));
            } else {
                if (start > end) {
                    checker.warn("flatten start axis " + start + " > end axis " + end, ctx);
                    return Type.ERROR;
                }
                List<ShapeItem> items = new ArrayList<>();
                for (int i = 0; i < start; i++) {
                    items.add(t.shape().items().get(i));
                }
                DimExpr prod = ((ShapeItem.Axis) t.shape().items().get(start)).dim();
                for (int i = start + 1; i <= end; i++) {
                    DimExpr next = ((ShapeItem.Axis) t.shape().items().get(i)).dim();
                    prod =
                            (prod instanceof DimExpr.Dyn || next instanceof DimExpr.Dyn)
                                    ? TensorShape.DYN_DIM
                                    : DimAlgebra.simplify(new DimExpr.Mul(prod, next));
                }
                items.add(new ShapeItem.Axis(null, prod));
                for (int i = end + 1; i < rank; i++) {
                    items.add(t.shape().items().get(i));
                }
                outShape = new TensorShape(items);
            }
        }
        checker.walk.tensorPlans.put(
                ctx,
                new TensorCallPlan(
                        OpKind.VIEW_FLATTEN,
                        null,
                        TensorTypes.dtypeNameOf(t.element()),
                        null,
                        outShape,
                        new int[] {start, end},
                        null,
                        null,
                        false,
                        true,
                        false,
                        false,
                        false,
                        false));
        return new Type.Tensor(t.element(), outShape);
    }

    private static Type callTranspose(
            TypeChecker checker, Type.Tensor t, List<AstExpr.CallArg> args, AstExpr.Call ctx) {
        if (!TensorCallTyping.requireArgCount(checker, "transpose", args, 0, 2, ctx)) {
            return Type.ERROR;
        }
        int rank = t.shape().isFixedRank() ? t.shape().fixedRank() : -1;
        int a;
        int b;
        if (args.isEmpty()) {
            if (rank >= 0 && rank < 2) {
                checker.warn("transpose() requires rank >= 2, got " + t.shape(), ctx);
                return Type.ERROR;
            }
            a = rank >= 2 ? rank - 2 : -2;
            b = rank >= 2 ? rank - 1 : -1;
        } else if (args.size() == 2) {
            Integer aa = TensorCallTyping.resolveAxis(checker, args.get(0).value(), t.shape());
            Integer bb = TensorCallTyping.resolveAxis(checker, args.get(1).value(), t.shape());
            if (aa == null || bb == null) {
                return Type.ERROR;
            }
            a = aa;
            b = bb;
        } else {
            TensorCallTyping.synthAll(checker, args);
            checker.warn("transpose expects 0 or 2 axis arguments, got " + args.size(), ctx);
            return Type.ERROR;
        }
        TensorShape outShape = t.shape();
        if (t.shape().isFixedRank()) {
            List<ShapeItem> items = new ArrayList<>(t.shape().items());
            ShapeItem tmp = items.get(a);
            items.set(a, items.get(b));
            items.set(b, tmp);
            outShape = new TensorShape(items);
        }
        checker.walk.tensorPlans.put(
                ctx,
                new TensorCallPlan(
                        OpKind.VIEW_TRANSPOSE,
                        null,
                        TensorTypes.dtypeNameOf(t.element()),
                        null,
                        outShape,
                        new int[] {a, b},
                        null,
                        null,
                        false,
                        true,
                        false,
                        false,
                        false,
                        false));
        return new Type.Tensor(t.element(), outShape);
    }

    private static Type callPermute(
            TypeChecker checker, Type.Tensor t, List<AstExpr.CallArg> args, AstExpr.Call ctx) {
        int[] perm = new int[args.size()];
        Set<Integer> seen = new LinkedHashSet<>();
        for (int i = 0; i < args.size(); i++) {
            Integer ax = TensorCallTyping.resolveAxis(checker, args.get(i).value(), t.shape());
            if (ax == null) {
                return Type.ERROR;
            }
            if (!seen.add(ax)) {
                checker.warn("Duplicate axis in permute: " + ax, args.get(i));
                return Type.ERROR;
            }
            perm[i] = ax;
        }
        TensorShape outShape = TensorShape.DYN_RANK;
        if (t.shape().isFixedRank()) {
            if (perm.length != t.shape().fixedRank()) {
                checker.warn(
                        "permute expects " + t.shape().fixedRank() + " axes, got " + perm.length,
                        ctx);
                return Type.ERROR;
            }
            List<ShapeItem> items = new ArrayList<>(perm.length);
            for (int p : perm) {
                items.add(t.shape().items().get(p));
            }
            outShape = new TensorShape(items);
        }
        checker.walk.tensorPlans.put(
                ctx,
                new TensorCallPlan(
                        OpKind.VIEW_PERMUTE,
                        null,
                        TensorTypes.dtypeNameOf(t.element()),
                        null,
                        outShape,
                        perm,
                        null,
                        null,
                        false,
                        true,
                        false,
                        false,
                        false,
                        false));
        return new Type.Tensor(t.element(), outShape);
    }

    private static Type callUnsqueeze(
            TypeChecker checker, Type.Tensor t, List<AstExpr.CallArg> args, AstExpr.Call ctx) {
        if (!TensorCallTyping.requireArgCount(checker, "unsqueeze", args, 1, 1, ctx)) {
            return Type.ERROR;
        }
        int rank = t.shape().isFixedRank() ? t.shape().fixedRank() : -1;
        Integer ax = TensorCallTyping.resolveInsertAxis(checker, args.getFirst().value(), rank);
        if (ax == null) {
            return Type.ERROR;
        }
        TensorShape outShape = TensorShape.DYN_RANK;
        if (t.shape().isFixedRank()) {
            List<ShapeItem> items = new ArrayList<>(t.shape().items());
            items.add(ax, new ShapeItem.Axis(null, new DimExpr.Const(1)));
            outShape = new TensorShape(items);
        }
        checker.walk.tensorPlans.put(
                ctx,
                new TensorCallPlan(
                        OpKind.VIEW_UNSQUEEZE,
                        null,
                        TensorTypes.dtypeNameOf(t.element()),
                        null,
                        outShape,
                        new int[] {ax},
                        null,
                        null,
                        false,
                        true,
                        false,
                        false,
                        false,
                        false));
        return new Type.Tensor(t.element(), outShape);
    }

    private static Type callSqueeze(
            TypeChecker checker, Type.Tensor t, List<AstExpr.CallArg> args, AstExpr.Call ctx) {
        if (!TensorCallTyping.requireArgCount(checker, "squeeze", args, 1, 1, ctx)) {
            return Type.ERROR;
        }
        Integer ax = TensorCallTyping.resolveAxis(checker, args.getFirst().value(), t.shape());
        if (ax == null) {
            return Type.ERROR;
        }
        TensorShape outShape = TensorShape.DYN_RANK;
        if (t.shape().isFixedRank()) {
            ShapeItem.Axis axis = (ShapeItem.Axis) t.shape().items().get(ax);
            if (!(axis.dim() instanceof DimExpr.Dyn)
                    && !DimAlgebra.areEquivalent(
                            axis.dim(), new DimExpr.Const(1), checker.activeDimConstraints())) {
                checker.warn("Cannot squeeze axis " + ax + " of non-unit dim " + axis.dim(), ctx);
                return Type.ERROR;
            }
            List<ShapeItem> items = new ArrayList<>(t.shape().items());
            items.remove((int) ax);
            outShape = new TensorShape(items);
        }
        checker.walk.tensorPlans.put(
                ctx,
                new TensorCallPlan(
                        OpKind.VIEW_SQUEEZE,
                        null,
                        TensorTypes.dtypeNameOf(t.element()),
                        null,
                        outShape,
                        new int[] {ax},
                        null,
                        null,
                        false,
                        true,
                        false,
                        false,
                        false,
                        false));
        return new Type.Tensor(t.element(), outShape);
    }

    private static Type callSlice(
            TypeChecker checker, Type.Tensor t, List<AstExpr.CallArg> args, AstExpr.Call ctx) {
        if (ArraySliceViewAndBlasTyping.isMultiAxisTensorSlice(checker, args)) {
            return ArraySliceViewAndBlasTyping.callTensorMultiSlice(checker, t, args, ctx);
        }
        if (!TensorCallTyping.requireArgCount(checker, "slice", args, 3, 4, ctx)) {
            return Type.ERROR;
        }
        Integer ax = TensorCallTyping.resolveAxis(checker, args.get(0).value(), t.shape());
        if (ax == null) {
            return Type.ERROR;
        }
        for (int i = 1; i < args.size(); i++) {
            Type it = checker.check(args.get(i).value(), Type.INT);
            checker.subsumes(args.get(i).value(), it, Type.INT);
        }
        TensorShape outShape = t.shape();
        if (t.shape().isFixedRank()) {
            ShapeItem.Axis origAx = (ShapeItem.Axis) t.shape().items().get(ax);
            DimExpr start = TensorCallTyping.extractDimExpr(checker, args.get(1).value());
            DimExpr end = TensorCallTyping.extractDimExpr(checker, args.get(2).value());
            DimExpr step =
                    args.size() == 4
                            ? TensorCallTyping.extractDimExpr(checker, args.get(3).value())
                            : new DimExpr.Const(1);
            DimExpr newDim = TensorShape.DYN_DIM;
            if (start != null && end != null && step != null) {
                OptionalLong stc = DimAlgebra.tryConstEval(step);
                if (stc.isPresent() && stc.getAsLong() > 0) {
                    long sVal = stc.getAsLong();
                    OptionalLong sc = DimAlgebra.tryConstEval(start);
                    OptionalLong ec = DimAlgebra.tryConstEval(end);
                    if (sc.isPresent() && ec.isPresent()) {
                        long diff = ec.getAsLong() - sc.getAsLong();
                        newDim = new DimExpr.Const(diff <= 0 ? 0 : (diff + sVal - 1) / sVal);
                    } else if (sVal == 1L) {
                        newDim =
                                (sc.isPresent() && sc.getAsLong() == 0L)
                                        ? end
                                        : DimAlgebra.simplify(new DimExpr.Sub(end, start));
                    } else {
                        newDim =
                                DimAlgebra.simplify(
                                        new DimExpr.Div(
                                                new DimExpr.Add(
                                                        new DimExpr.Sub(end, start),
                                                        new DimExpr.Const(sVal - 1)),
                                                new DimExpr.Const(sVal)));
                    }
                }
            }
            List<ShapeItem> items = new ArrayList<>(t.shape().items());
            items.set(ax, new ShapeItem.Axis(origAx.label(), newDim));
            outShape = new TensorShape(items);
        }
        checker.walk.tensorPlans.put(
                ctx,
                new TensorCallPlan(
                        OpKind.VIEW_SLICE,
                        null,
                        TensorTypes.dtypeNameOf(t.element()),
                        null,
                        outShape,
                        new int[] {ax},
                        null,
                        null,
                        false,
                        true,
                        false,
                        false,
                        false,
                        false));
        return new Type.Tensor(t.element(), outShape);
    }

    private static Type callIndex(
            TypeChecker checker, Type.Tensor t, List<AstExpr.CallArg> args, AstExpr.Call ctx) {
        if (!TensorCallTyping.requireArgCount(checker, "index", args, 2, 2, ctx)) {
            return Type.ERROR;
        }
        Integer ax = TensorCallTyping.resolveAxis(checker, args.get(0).value(), t.shape());
        if (ax == null) {
            return Type.ERROR;
        }
        Type it = checker.check(args.get(1).value(), Type.INT);
        checker.subsumes(args.get(1).value(), it, Type.INT);
        TensorShape outShape = TensorShape.DYN_RANK;
        if (t.shape().isFixedRank()) {
            List<ShapeItem> items = new ArrayList<>(t.shape().items());
            items.remove((int) ax);
            outShape = new TensorShape(items);
        }
        checker.walk.tensorPlans.put(
                ctx,
                new TensorCallPlan(
                        OpKind.VIEW_INDEX,
                        null,
                        TensorTypes.dtypeNameOf(t.element()),
                        null,
                        outShape,
                        new int[] {ax},
                        null,
                        null,
                        false,
                        true,
                        false,
                        false,
                        false,
                        false));
        return new Type.Tensor(t.element(), outShape);
    }

    private static Type callUnfold(
            TypeChecker checker, Type.Tensor t, List<AstExpr.CallArg> args, AstExpr.Call ctx) {
        if (!TensorCallTyping.requireArgCount(checker, "unfold", args, 3, 3, ctx)) {
            return Type.ERROR;
        }
        Integer ax = TensorCallTyping.resolveAxis(checker, args.get(0).value(), t.shape());
        if (ax == null) {
            return Type.ERROR;
        }
        for (int i = 1; i < 3; i++) {
            Type it = checker.check(args.get(i).value(), Type.INT);
            checker.subsumes(args.get(i).value(), it, Type.INT);
        }
        TensorShape outShape = TensorShape.DYN_RANK;
        if (t.shape().isFixedRank()) {
            ShapeItem.Axis orig = (ShapeItem.Axis) t.shape().items().get(ax);
            DimExpr winSize = TensorCallTyping.extractDimExpr(checker, args.get(1).value());
            DimExpr step = TensorCallTyping.extractDimExpr(checker, args.get(2).value());
            DimExpr outWin = TensorShape.DYN_DIM;
            DimExpr sizeDim = winSize != null ? winSize : TensorShape.DYN_DIM;
            if (!(orig.dim() instanceof DimExpr.Dyn) && winSize != null && step != null) {
                outWin =
                        DimAlgebra.simplify(
                                new DimExpr.Add(
                                        new DimExpr.Div(new DimExpr.Sub(orig.dim(), winSize), step),
                                        new DimExpr.Const(1)));
            }
            List<ShapeItem> items = new ArrayList<>(t.shape().items());
            items.set(ax, new ShapeItem.Axis(orig.label(), outWin));
            items.add(ax + 1, new ShapeItem.Axis(null, sizeDim));
            outShape = new TensorShape(items);
        }
        checker.walk.tensorPlans.put(
                ctx,
                new TensorCallPlan(
                        OpKind.VIEW_UNFOLD,
                        null,
                        TensorTypes.dtypeNameOf(t.element()),
                        null,
                        outShape,
                        new int[] {ax},
                        null,
                        null,
                        false,
                        true,
                        false,
                        false,
                        false,
                        false));
        return new Type.Tensor(t.element(), outShape);
    }

    private static Type callGet(
            TypeChecker checker, Type.Tensor t, List<AstExpr.CallArg> args, AstExpr.Call ctx) {
        for (AstExpr.CallArg a : args) {
            Type it = checker.check(a.value(), Type.INT);
            checker.subsumes(a.value(), it, Type.INT);
        }
        if (t.shape().isFixedRank() && args.size() != t.shape().fixedRank()) {
            checker.warn(
                    "Tensor.get() expects "
                            + t.shape().fixedRank()
                            + " index argument(s) for "
                            + t.shape()
                            + ", got "
                            + args.size(),
                    ctx);
            return Type.ERROR;
        }
        checker.walk.tensorPlans.put(
                ctx,
                new TensorCallPlan(
                        OpKind.OP_GET,
                        null,
                        TensorTypes.dtypeNameOf(t.element()),
                        null,
                        t.shape(),
                        null,
                        null,
                        null,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false));
        return t.element();
    }

    private static Type callRepeatInterleave(
            TypeChecker checker, Type.Tensor t, List<AstExpr.CallArg> args, AstExpr.Call ctx) {
        if (!TensorCallTyping.requireArgCount(checker, "repeatInterleave", args, 2, 2, ctx)) {
            return Type.ERROR;
        }
        Integer ax = TensorCallTyping.resolveAxis(checker, args.get(0).value(), t.shape());
        if (ax == null) {
            return Type.ERROR;
        }
        Type rt = checker.check(args.get(1).value(), Type.INT);
        checker.subsumes(args.get(1).value(), rt, Type.INT);
        TensorShape outShape = t.shape();
        if (t.shape().isFixedRank()) {
            ShapeItem.Axis orig = (ShapeItem.Axis) t.shape().items().get(ax);
            DimExpr rep = TensorCallTyping.extractDimExpr(checker, args.get(1).value());
            DimExpr newDim =
                    (!(orig.dim() instanceof DimExpr.Dyn) && rep != null)
                            ? DimAlgebra.simplify(new DimExpr.Mul(orig.dim(), rep))
                            : TensorShape.DYN_DIM;
            List<ShapeItem> items = new ArrayList<>(t.shape().items());
            items.set(ax, new ShapeItem.Axis(orig.label(), newDim));
            outShape = new TensorShape(items);
        }
        checker.walk.tensorPlans.put(
                ctx,
                new TensorCallPlan(
                        OpKind.OP_REPEAT_INTERLEAVE,
                        null,
                        TensorTypes.dtypeNameOf(t.element()),
                        null,
                        outShape,
                        new int[] {ax},
                        null,
                        null,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false));
        return new Type.Tensor(t.element(), outShape);
    }

    private static Type callSliceUpdate(
            TypeChecker checker, Type.Tensor t, List<AstExpr.CallArg> args, AstExpr.Call ctx) {
        if (!TensorCallTyping.requireArgCount(checker, "sliceUpdate", args, 3, 3, ctx)) {
            return Type.ERROR;
        }
        Integer ax = TensorCallTyping.resolveAxis(checker, args.get(0).value(), t.shape());
        if (ax == null) {
            return Type.ERROR;
        }
        Type st = checker.check(args.get(1).value(), Type.INT);
        checker.subsumes(args.get(1).value(), st, Type.INT);
        Type vt = checker.synth(args.get(2).value());
        Type.Tensor val = TensorCallTyping.asOrCoerceTensor(checker, args.get(2).value(), vt);
        if (val == null) {
            checker.warn("sliceUpdate expects a tensor value, got " + vt, args.get(2));
            return Type.ERROR;
        }
        if (!val.element().equals(t.element())) {
            checker.warn(
                    "sliceUpdate dtype mismatch: " + t.element() + " vs " + val.element(),
                    args.get(2));
            return Type.ERROR;
        }
        if (t.shape().isFixedRank() && val.shape().isFixedRank()) {
            if (val.shape().fixedRank() != t.shape().fixedRank()) {
                checker.warn("sliceUpdate rank mismatch", args.get(2));
                return Type.ERROR;
            }
            for (int d = 0; d < t.shape().fixedRank(); d++) {
                if (d == ax) {
                    continue;
                }
                DimExpr da = ((ShapeItem.Axis) t.shape().items().get(d)).dim();
                DimExpr db = ((ShapeItem.Axis) val.shape().items().get(d)).dim();
                if (!(da instanceof DimExpr.Dyn)
                        && !(db instanceof DimExpr.Dyn)
                        && !DimAlgebra.areEquivalent(da, db, checker.activeDimConstraints())) {
                    checker.warn(
                            "sliceUpdate non-target axis " + d + " mismatch: " + da + " vs " + db,
                            args.get(2));
                    return Type.ERROR;
                }
            }
        }
        checker.walk.tensorPlans.put(
                ctx,
                new TensorCallPlan(
                        OpKind.OP_SLICE_UPDATE,
                        null,
                        TensorTypes.dtypeNameOf(t.element()),
                        null,
                        t.shape(),
                        new int[] {ax},
                        null,
                        null,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false));
        return t;
    }

    private static Type callWithDims(
            TypeChecker checker,
            Type.Tensor t,
            List<AstExpr.CallArg> args,
            AstExpr.Call ctx,
            Type expected) {
        if (!TensorCallTyping.requireArgCount(checker, "withDims", args, 1, 1, ctx)) {
            return Type.ERROR;
        }
        // Replace each `dyn` axis on `t` with a fresh existential dim TypeVar!
        List<TypeVar> freshDims = new ArrayList<>();
        List<ShapeItem> freshItems = new ArrayList<>(t.shape().items().size());
        SymbolId owner = new SymbolId("withDims@" + ctx.line());
        int idx = 0;
        for (ShapeItem item : t.shape().items()) {
            if (item instanceof ShapeItem.Axis ax && ax.dim() instanceof DimExpr.Dyn) {
                TypeVar fv = new TypeVar(owner, "$D" + idx, idx, null, false, TypeVar.Kind.DIM);
                freshDims.add(fv);
                freshItems.add(new ShapeItem.Axis(ax.label(), new DimExpr.Var(fv)));
                idx++;
            } else {
                freshItems.add(item);
            }
        }
        Type.Tensor instantiated = new Type.Tensor(t.element(), new TensorShape(freshItems));
        Type expectedFn =
                new FunctionType(
                        List.of(new CallableParam("x", instantiated, false)),
                        expected != null && expected != Type.ERROR ? expected : Type.ANY);
        Type fnType = checker.check(args.getFirst().value(), expectedFn);
        Type rawResult = Type.ERROR;
        if (fnType instanceof FunctionType fn) {
            if (fn.parameters().size() != 1) {
                checker.warn(
                        "withDims callback must accept exactly 1 tensor parameter",
                        args.getFirst());
                return Type.ERROR;
            }
            if (fn.typeParameters().isEmpty()) {
                checker.subsumes(
                        args.getFirst().value(), instantiated, fn.parameters().getFirst().type());
                rawResult = fn.result();
            } else {
                ConstraintStore store =
                        new ConstraintStore(
                                checker.algebra, new LinkedHashSet<>(fn.typeParameters()), false);
                boolean ok =
                        TensorCallSolver.relateTensor(
                                checker.algebra,
                                store,
                                instantiated,
                                (Type.Tensor) fn.parameters().getFirst().type(),
                                TypeAlgebra.RelateMode.ASSIGNABLE);
                if (!ok) {
                    checker.warn(
                            "withDims callback parameter shape does not match " + instantiated,
                            args.getFirst());
                    return Type.ERROR;
                }
                Map<TypeVar, Type> env = new HashMap<>();
                for (TypeVar tv : fn.typeParameters()) {
                    Type sol = store.solution(tv);
                    if (sol != null) {
                        env.put(tv, sol);
                    }
                }
                rawResult = checker.algebra.substitute(fn.result(), env);
            }
        } else if (fnType != Type.ERROR) {
            checker.warn("withDims expects a callback function, got " + fnType, args.getFirst());
            return Type.ERROR;
        }
        // Widen any escaping fresh existential dim vars back to `dyn` (BIP033-D4)!
        Type finalRes = rawResult;
        if (!freshDims.isEmpty() && rawResult != Type.ERROR) {
            Map<TypeVar, Type> widenEnv = new HashMap<>();
            for (TypeVar fv : freshDims) {
                widenEnv.put(fv, new Type.DimArg(TensorShape.DYN_DIM));
            }
            finalRes = checker.algebra.substitute(rawResult, widenEnv);
        }
        checker.walk.tensorPlans.put(
                ctx,
                TensorCallPlan.simple(
                        OpKind.OP_WITH_DIMS, TensorTypes.dtypeNameOf(t.element()), false));
        return finalRes;
    }

    private static Type callReduceOrBinaryMinMax(
            TypeChecker checker,
            Type.Tensor t,
            String name,
            List<AstExpr.CallArg> args,
            AstExpr.Call ctx) {
        // Check if max(otherTensor) / min(otherTensor) is elementwise binary
        if (("max".equals(name) || "min".equals(name))
                && args.size() == 1
                && args.getFirst().label() == null) {
            Type arg0 = checker.synth(args.getFirst().value());
            Type.Tensor other =
                    TensorCallTyping.asOrCoerceTensor(checker, args.getFirst().value(), arg0);
            if (other != null) {
                return TensorCallTyping.checkTensorTensorBinary(
                        checker, name.toUpperCase(Locale.ROOT), t, other, ctx, false);
            }
            // Otherwise fall through to axis reduction (arg0 already synthesized!)
        }
        if (args.size() > 2) {
            TensorCallTyping.synthAll(checker, args);
            checker.warn(name + " accepts at most 2 arguments (axis, keepDims)", ctx);
            return Type.ERROR;
        }
        AstExpr axisExpr = null;
        AstExpr keepDimsExpr = null;
        for (AstExpr.CallArg a : args) {
            String pn = a.label();
            if ("axis".equals(pn)) {
                axisExpr = a.value();
            } else if ("keepDims".equals(pn)) {
                keepDimsExpr = a.value();
            } else if (pn != null) {
                TensorCallTyping.synthAll(checker, args);
                checker.warn("Unknown parameter '" + pn + "' on tensor." + name, a);
                return Type.ERROR;
            } else if (axisExpr == null) {
                axisExpr = a.value();
            } else {
                keepDimsExpr = a.value();
            }
        }
        boolean keepDims = false;
        if (keepDimsExpr != null) {
            Type kt = checker.check(keepDimsExpr, Type.BOOL);
            checker.subsumes(keepDimsExpr, kt, Type.BOOL);
            Boolean kd = TensorCallTyping.extractConstBool(keepDimsExpr);
            if (kd == null) {
                checker.warn("keepDims must be a compile-time boolean literal", keepDimsExpr);
                return Type.ERROR;
            }
            keepDims = kd;
        }
        Type resElem = "argmax".equals(name) ? Type.INT : t.element();
        String dt = TensorTypes.dtypeNameOf(resElem);
        if (axisExpr == null) {
            // Full reduction to 0-D scalar tensor
            TensorShape outShape =
                    keepDims && t.shape().isFixedRank()
                            ? TensorCallTyping.allOnesShape(t.shape())
                            : TensorShape.SCALAR;
            checker.walk.tensorPlans.put(
                    ctx,
                    new TensorCallPlan(
                            OpKind.OP_REDUCE,
                            name.toUpperCase(Locale.ROOT),
                            dt,
                            null,
                            outShape,
                            new int[0],
                            null,
                            null,
                            keepDims,
                            false,
                            false,
                            false,
                            false,
                            false));
            return new Type.Tensor(resElem, outShape);
        }
        Integer ax = TensorCallTyping.resolveAxis(checker, axisExpr, t.shape());
        if (ax == null) {
            return Type.ERROR;
        }
        TensorShape outShape = TensorShape.DYN_RANK;
        if (t.shape().isFixedRank()) {
            List<ShapeItem> items = new ArrayList<>(t.shape().items());
            if (keepDims) {
                ShapeItem.Axis orig = (ShapeItem.Axis) items.get(ax);
                items.set(ax, new ShapeItem.Axis(orig.label(), new DimExpr.Const(1)));
            } else {
                items.remove((int) ax);
            }
            outShape = new TensorShape(items);
        }
        checker.walk.tensorPlans.put(
                ctx,
                new TensorCallPlan(
                        OpKind.OP_REDUCE,
                        name.toUpperCase(Locale.ROOT),
                        dt,
                        null,
                        outShape,
                        new int[] {ax},
                        null,
                        null,
                        keepDims,
                        false,
                        false,
                        false,
                        false,
                        false));
        return new Type.Tensor(resElem, outShape);
    }

    private static Type callTopk(
            TypeChecker checker, Type.Tensor t, List<AstExpr.CallArg> args, AstExpr.Call ctx) {
        if (!TensorCallTyping.requireArgCount(checker, "topk", args, 2, 2, ctx)) {
            return Type.ERROR;
        }
        Integer ax = TensorCallTyping.resolveAxis(checker, args.get(0).value(), t.shape());
        if (ax == null) {
            return Type.ERROR;
        }
        Type kt = checker.check(args.get(1).value(), Type.INT);
        checker.subsumes(args.get(1).value(), kt, Type.INT);
        DimExpr kDim = TensorCallTyping.extractDimExpr(checker, args.get(1).value());
        if (kDim == null) {
            kDim = TensorShape.DYN_DIM;
        }
        TensorShape outShape = TensorShape.DYN_RANK;
        if (t.shape().isFixedRank()) {
            ShapeItem.Axis orig = (ShapeItem.Axis) t.shape().items().get(ax);
            OptionalLong oc = DimAlgebra.tryConstEval(orig.dim());
            OptionalLong kc = DimAlgebra.tryConstEval(kDim);
            if (oc.isPresent()
                    && kc.isPresent()
                    && (kc.getAsLong() < 0 || kc.getAsLong() > oc.getAsLong())) {
                checker.warn(
                        "topk k=" + kc.getAsLong() + " exceeds axis dimension " + oc.getAsLong(),
                        args.get(1));
                return Type.ERROR;
            }
            List<ShapeItem> items = new ArrayList<>(t.shape().items());
            items.set(ax, new ShapeItem.Axis(orig.label(), kDim));
            outShape = new TensorShape(items);
        }
        checker.walk.tensorPlans.put(
                ctx,
                new TensorCallPlan(
                        OpKind.OP_TOPK,
                        null,
                        TensorTypes.dtypeNameOf(t.element()),
                        null,
                        outShape,
                        new int[] {ax},
                        null,
                        null,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false));
        return new TupleType(
                List.of(
                        new TupleElem(new Type.Tensor(t.element(), outShape)),
                        new TupleElem(new Type.Tensor(Type.INT, outShape))));
    }

    private static Type callGather(
            TypeChecker checker, Type.Tensor t, List<AstExpr.CallArg> args, AstExpr.Call ctx) {
        if (!TensorCallTyping.requireArgCount(checker, "gather", args, 2, 2, ctx)) {
            return Type.ERROR;
        }
        Integer ax = TensorCallTyping.resolveAxis(checker, args.get(0).value(), t.shape());
        if (ax == null) {
            return Type.ERROR;
        }
        Type it = checker.synth(args.get(1).value());
        Type.Tensor idx = TensorCallTyping.asOrCoerceTensor(checker, args.get(1).value(), it);
        if (idx == null || (idx.element() != Type.INT && idx.element() != Type.LONG)) {
            checker.warn("gather requires an int or long index tensor, got " + it, args.get(1));
            return Type.ERROR;
        }
        TensorShape outShape = TensorShape.DYN_RANK;
        if (t.shape().isFixedRank() && idx.shape().isFixedRank()) {
            List<ShapeItem> items = new ArrayList<>();
            for (int i = 0; i < ax; i++) {
                items.add(t.shape().items().get(i));
            }
            items.addAll(idx.shape().items());
            for (int i = ax + 1; i < t.shape().fixedRank(); i++) {
                items.add(t.shape().items().get(i));
            }
            outShape = new TensorShape(items);
        }
        checker.walk.tensorPlans.put(
                ctx,
                new TensorCallPlan(
                        OpKind.OP_GATHER,
                        null,
                        TensorTypes.dtypeNameOf(t.element()),
                        null,
                        outShape,
                        new int[] {ax},
                        null,
                        null,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false));
        return new Type.Tensor(t.element(), outShape);
    }

    private static Type callScatterAdd(
            TypeChecker checker, Type.Tensor t, List<AstExpr.CallArg> args, AstExpr.Call ctx) {
        if (!TensorCallTyping.requireArgCount(checker, "scatterAdd", args, 3, 3, ctx)) {
            return Type.ERROR;
        }
        if (t.element() == Type.BOOL) {
            TensorCallTyping.synthAll(checker, args);
            checker.warn("scatterAdd() is not supported on bool tensor: " + t, ctx);
            return Type.ERROR;
        }
        Integer ax = TensorCallTyping.resolveAxis(checker, args.get(0).value(), t.shape());
        if (ax == null) {
            checker.synth(args.get(1).value());
            checker.synth(args.get(2).value());
            return Type.ERROR;
        }
        Type it = checker.synth(args.get(1).value());
        Type st = checker.synth(args.get(2).value());
        if (!(it instanceof Type.Tensor idx)
                || (idx.element() != Type.INT && idx.element() != Type.LONG)) {
            checker.warn("scatterAdd requires an int or long index tensor, got " + it, args.get(1));
            return Type.ERROR;
        }
        if (!(st instanceof Type.Tensor src)) {
            checker.warn("scatterAdd requires a source tensor operand, got " + st, args.get(2));
            return Type.ERROR;
        }
        if (!src.element().equals(t.element())) {
            checker.warn(
                    "Tensor dtype mismatch in scatterAdd: " + t.element() + " vs " + src.element(),
                    args.get(2));
            return Type.ERROR;
        }
        if (t.shape().isFixedRank() && idx.shape().isFixedRank()) {
            if (t.shape().fixedRank() == 0) {
                checker.warn("scatterAdd requires a destination tensor of rank >= 1", ctx);
                return Type.ERROR;
            }
            List<ShapeItem> expectedItems = new ArrayList<>();
            for (int i = 0; i < ax; i++) {
                expectedItems.add(t.shape().items().get(i));
            }
            expectedItems.addAll(idx.shape().items());
            for (int i = ax + 1; i < t.shape().fixedRank(); i++) {
                expectedItems.add(t.shape().items().get(i));
            }
            TensorShape expectedSrc = new TensorShape(expectedItems);
            if (src.shape().isFixedRank()) {
                TensorTypeAlgebra.ShapeCheck sc =
                        TensorTypeAlgebra.checkShapeSubtype(
                                src.shape().stripLabels(),
                                expectedSrc.stripLabels(),
                                checker.activeDimConstraints());
                if (!sc.ok()) {
                    checker.warn(
                            "scatterAdd source shape mismatch: expected "
                                    + expectedSrc
                                    + ", got "
                                    + src.shape(),
                            args.get(2));
                    return Type.ERROR;
                }
            }
        }
        checker.walk.tensorPlans.put(
                ctx,
                new TensorCallPlan(
                        OpKind.OP_SCATTER_ADD,
                        null,
                        TensorTypes.dtypeNameOf(t.element()),
                        null,
                        t.shape(),
                        new int[] {ax},
                        null,
                        null,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false));
        return t;
    }

    private static Type callMatmul(
            TypeChecker checker,
            Type.Tensor left,
            Type.TensorMethod tm,
            List<AstExpr.CallArg> args,
            AstExpr.Call ctx) {
        if (!TensorCallTyping.requireArgCount(checker, tm.name(), args, 1, 1, ctx)) {
            return Type.ERROR;
        }
        Type rt = checker.synth(args.getFirst().value());
        Type.Tensor right = TensorCallTyping.asOrCoerceTensor(checker, args.getFirst().value(), rt);
        if (right == null) {
            checker.warn(tm.name() + " requires a tensor operand, got " + rt, args.getFirst());
            return Type.ERROR;
        }
        if (!left.element().equals(right.element())) {
            checker.warn(
                    "Tensor dtype mismatch in "
                            + tm.name()
                            + ": "
                            + left.element()
                            + " vs "
                            + right.element(),
                    ctx);
            return Type.ERROR;
        }
        TensorShape outShape = checkMatmulShape(checker, left.shape(), right.shape(), ctx);
        if (outShape == null) {
            return Type.ERROR;
        }
        boolean accum = "matmulAccum".equals(tm.name());
        String accumDt =
                accum && tm.explicitDType() != null
                        ? TensorTypes.dtypeNameOf(tm.explicitDType())
                        : null;
        checker.walk.tensorPlans.put(
                ctx,
                new TensorCallPlan(
                        accum ? OpKind.OP_MATMUL_ACCUM : OpKind.OP_MATMUL,
                        null,
                        TensorTypes.dtypeNameOf(left.element()),
                        accumDt,
                        outShape,
                        null,
                        null,
                        null,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false));
        return new Type.Tensor(left.element(), outShape);
    }

    private static Type callMatmulIndexed(
            TypeChecker checker,
            Type.Tensor weights,
            Type.TensorMethod tm,
            List<AstExpr.CallArg> args,
            AstExpr.Call ctx) {
        if (!TensorCallTyping.requireArgCount(checker, tm.name(), args, 2, 2, ctx)) {
            return Type.ERROR;
        }
        if (weights.element().equals(Type.BOOL)) {
            checker.warn("matmulIndexed requires a numeric tensor, got bool", ctx);
            return Type.ERROR;
        }
        Type idsT = checker.synth(args.get(0).value());
        Type.Tensor ids = TensorCallTyping.asOrCoerceTensor(checker, args.get(0).value(), idsT);
        if (ids == null) {
            checker.warn("matmulIndexed requires an integer ids tensor, got " + idsT, args.get(0));
            return Type.ERROR;
        }
        if (!ids.element().equals(Type.INT) && !ids.element().equals(Type.LONG)) {
            checker.warn(
                    "matmulIndexed ids tensor must have dtype int or long, got " + ids.element(),
                    args.get(0));
            return Type.ERROR;
        }
        Type xT = checker.synth(args.get(1).value());
        Type.Tensor x = TensorCallTyping.asOrCoerceTensor(checker, args.get(1).value(), xT);
        if (x == null) {
            checker.warn("matmulIndexed requires a tensor input, got " + xT, args.get(1));
            return Type.ERROR;
        }
        if (!weights.element().equals(x.element())) {
            checker.warn(
                    "Tensor dtype mismatch in matmulIndexed: "
                            + weights.element()
                            + " vs "
                            + x.element(),
                    ctx);
            return Type.ERROR;
        }
        TensorShape outShape =
                checkMatmulIndexedShape(checker, weights.shape(), ids.shape(), x.shape(), ctx);
        if (outShape == null) {
            return Type.ERROR;
        }
        String accumDt =
                tm.explicitDType() != null ? TensorTypes.dtypeNameOf(tm.explicitDType()) : null;
        checker.walk.tensorPlans.put(
                ctx,
                new TensorCallPlan(
                        OpKind.OP_MATMUL_INDEXED,
                        null,
                        TensorTypes.dtypeNameOf(weights.element()),
                        accumDt,
                        outShape,
                        null,
                        null,
                        null,
                        false,
                        false,
                        false,
                        false,
                        false,
                        true));
        return new Type.Tensor(weights.element(), outShape);
    }

    private static TensorShape checkMatmulIndexedShape(
            TypeChecker checker, TensorShape w, TensorShape ids, TensorShape x, AstNode ctx) {
        if (w.isFixedRank() && w.fixedRank() != 3) {
            checker.warn(
                    "matmulIndexed requires rank-3 weights tensor (E, M, K), got rank "
                            + w.fixedRank(),
                    ctx);
            return null;
        }
        if (ids.isFixedRank() && ids.fixedRank() != 1 && ids.fixedRank() != 2) {
            checker.warn(
                    "matmulIndexed requires 1-D (P) or 2-D (T, B) ids tensor, got rank "
                            + ids.fixedRank(),
                    ctx);
            return null;
        }
        if (!w.isFixedRank() || !ids.isFixedRank() || !x.isFixedRank()) {
            return TensorShape.DYN_RANK;
        }
        List<DimConstraint> cons = checker.activeDimConstraints();
        ShapeItem.Axis mAxis = (ShapeItem.Axis) w.items().get(1);
        ShapeItem.Axis kAxis = (ShapeItem.Axis) w.items().get(2);
        int rx = x.fixedRank();
        if (rx < 1) {
            checker.warn("matmulIndexed requires input tensor of rank >= 1, got rank 0", ctx);
            return null;
        }
        ShapeItem.Axis xK = (ShapeItem.Axis) x.items().get(0);
        if (!checkContractedAxes(checker, kAxis, xK, cons, ctx)) {
            return null;
        }
        int rIds = ids.fixedRank();
        if (rIds == 1) {
            ShapeItem.Axis pAxis = (ShapeItem.Axis) ids.items().get(0);
            if (rx == 1) {
                return new TensorShape(List.of(mAxis, pAxis));
            }
            if (rx == 2) {
                ShapeItem.Axis xP = (ShapeItem.Axis) x.items().get(1);
                if (!checkContractedAxes(checker, pAxis, xP, cons, ctx)) {
                    return null;
                }
                return new TensorShape(List.of(mAxis, pAxis));
            }
            checker.warn(
                    "matmulIndexed with 1-D ids (P) requires input of rank 1 (K) or 2 (K, P), got"
                            + " rank "
                            + rx,
                    ctx);
            return null;
        }
        // rIds == 2: ids (T, B)
        ShapeItem.Axis tAxis = (ShapeItem.Axis) ids.items().get(0);
        ShapeItem.Axis bAxis = (ShapeItem.Axis) ids.items().get(1);
        if (rx == 2) {
            ShapeItem.Axis xB = (ShapeItem.Axis) x.items().get(1);
            if (!checkContractedAxes(checker, bAxis, xB, cons, ctx)) {
                return null;
            }
            return new TensorShape(List.of(mAxis, tAxis, bAxis));
        }
        if (rx == 3) {
            ShapeItem.Axis xT = (ShapeItem.Axis) x.items().get(1);
            ShapeItem.Axis xB = (ShapeItem.Axis) x.items().get(2);
            if (!checkContractedAxes(checker, tAxis, xT, cons, ctx)
                    || !checkContractedAxes(checker, bAxis, xB, cons, ctx)) {
                return null;
            }
            return new TensorShape(List.of(mAxis, tAxis, bAxis));
        }
        checker.warn(
                "matmulIndexed with 2-D ids (T, B) requires input of rank 2 (K, B) or 3 (K, T, B),"
                        + " got rank "
                        + rx,
                ctx);
        return null;
    }

    private static TensorShape checkMatmulShape(
            TypeChecker checker, TensorShape a, TensorShape b, AstNode ctx) {
        if (a.isDynRank() || b.isDynRank()) {
            return TensorShape.DYN_RANK;
        }
        List<DimConstraint> cons = checker.activeDimConstraints();
        // Fixed-rank or trailing-axis spread forms
        List<ShapeItem> ai = a.items();
        List<ShapeItem> bi = b.items();
        if (a.isFixedRank() && b.isFixedRank()) {
            int ra = a.fixedRank();
            int rb = b.fixedRank();
            if (ra == 0 || rb == 0) {
                checker.warn("matmul requires operands of rank >= 1", ctx);
                return null;
            }
            if (ra == 1 && rb == 1) {
                ShapeItem.Axis ka = (ShapeItem.Axis) ai.getFirst();
                ShapeItem.Axis kb = (ShapeItem.Axis) bi.getFirst();
                if (!checkContractedAxes(checker, ka, kb, cons, ctx)) {
                    return null;
                }
                return TensorShape.SCALAR;
            }
            if (ra >= 2 && rb == 1) {
                ShapeItem.Axis ka = (ShapeItem.Axis) ai.get(ra - 1);
                ShapeItem.Axis kb = (ShapeItem.Axis) bi.getFirst();
                if (!checkContractedAxes(checker, ka, kb, cons, ctx)) {
                    return null;
                }
                return new TensorShape(ai.subList(0, ra - 1));
            }
            if (ra == 1 && rb >= 2) {
                ShapeItem.Axis ka = (ShapeItem.Axis) ai.getFirst();
                ShapeItem.Axis kb = (ShapeItem.Axis) bi.get(rb - 2);
                if (!checkContractedAxes(checker, ka, kb, cons, ctx)) {
                    return null;
                }
                List<ShapeItem> out = new ArrayList<>(bi.subList(0, rb - 2));
                out.add(bi.get(rb - 1));
                return new TensorShape(out);
            }
            // ra >= 2 && rb >= 2
            ShapeItem.Axis ka = (ShapeItem.Axis) ai.get(ra - 1);
            ShapeItem.Axis kb = (ShapeItem.Axis) bi.get(rb - 2);
            if (!checkContractedAxes(checker, ka, kb, cons, ctx)) {
                return null;
            }
            List<ShapeItem> batchA = ai.subList(0, ra - 2);
            List<ShapeItem> batchB = bi.subList(0, rb - 2);
            List<ShapeItem> outBatch;
            if (batchB.isEmpty()) {
                outBatch = batchA;
            } else if (batchA.isEmpty()) {
                outBatch = batchB;
            } else if (batchA.size() == batchB.size()) {
                TensorTypeAlgebra.ShapeCheck bc =
                        TensorTypeAlgebra.checkShapeSubtype(
                                new TensorShape(batchA), new TensorShape(batchB), cons);
                if (!bc.ok()) {
                    checker.warn("matmul batch shape mismatch: " + bc.reason(), ctx);
                    return null;
                }
                outBatch = batchA;
            } else {
                checker.warn("matmul batch rank mismatch: " + a + " vs " + b, ctx);
                return null;
            }
            List<ShapeItem> out = new ArrayList<>(outBatch);
            out.add(ai.get(ra - 2));
            out.add(bi.get(rb - 1));
            return new TensorShape(out);
        }
        // Rank-polymorphic (Batch..., M, K) x (K, N) or (Batch..., M, K) x (Batch..., K, N)
        if (ai.size() >= 2
                && bi.size() >= 2
                && ai.get(ai.size() - 1) instanceof ShapeItem.Axis ka
                && bi.get(bi.size() - 2) instanceof ShapeItem.Axis kb) {
            if (!checkContractedAxes(checker, ka, kb, cons, ctx)) {
                return null;
            }
            List<ShapeItem> out = new ArrayList<>(ai.subList(0, ai.size() - 1));
            out.add(bi.get(bi.size() - 1));
            return new TensorShape(out);
        }
        return TensorShape.DYN_RANK;
    }

    private static boolean checkContractedAxes(
            TypeChecker checker,
            ShapeItem.Axis ka,
            ShapeItem.Axis kb,
            List<DimConstraint> cons,
            AstNode ctx) {
        if (ka.label() != null && kb.label() != null && !ka.label().equals(kb.label())) {
            checker.warn(
                    "matmul inner axis label mismatch: '"
                            + ka.label()
                            + "' vs '"
                            + kb.label()
                            + "'",
                    ctx);
            return false;
        }
        if (!(ka.dim() instanceof DimExpr.Dyn)
                && !(kb.dim() instanceof DimExpr.Dyn)
                && !DimAlgebra.areEquivalent(ka.dim(), kb.dim(), cons)) {
            checker.warn("matmul inner dimension mismatch: " + ka.dim() + " vs " + kb.dim(), ctx);
            return false;
        }
        return true;
    }

    private static Type callDot(
            TypeChecker checker,
            Type.Tensor left,
            boolean scalar,
            List<AstExpr.CallArg> args,
            AstExpr.Call ctx) {
        String name = scalar ? "dotScalar" : "dot";
        if (!TensorCallTyping.requireArgCount(checker, name, args, 1, 1, ctx)) {
            return Type.ERROR;
        }
        Type rt = checker.synth(args.getFirst().value());
        Type.Tensor right = TensorCallTyping.asOrCoerceTensor(checker, args.getFirst().value(), rt);
        if (right == null) {
            checker.warn(name + " requires a 1-D tensor operand, got " + rt, args.getFirst());
            return Type.ERROR;
        }
        if (!left.element().equals(right.element())) {
            checker.warn("Tensor dtype mismatch in " + name, ctx);
            return Type.ERROR;
        }
        if (left.shape().isFixedRank() && left.shape().fixedRank() != 1) {
            checker.warn(name + " requires 1-D tensors, got " + left.shape(), ctx);
            return Type.ERROR;
        }
        if (right.shape().isFixedRank() && right.shape().fixedRank() != 1) {
            checker.warn(name + " requires 1-D tensors, got " + right.shape(), ctx);
            return Type.ERROR;
        }
        if (left.shape().isFixedRank() && right.shape().isFixedRank()) {
            ShapeItem.Axis ka = (ShapeItem.Axis) left.shape().items().getFirst();
            ShapeItem.Axis kb = (ShapeItem.Axis) right.shape().items().getFirst();
            if (!checkContractedAxes(checker, ka, kb, checker.activeDimConstraints(), ctx)) {
                return Type.ERROR;
            }
        }
        checker.walk.tensorPlans.put(
                ctx,
                TensorCallPlan.simple(
                        scalar ? OpKind.OP_DOT_SCALAR : OpKind.OP_DOT,
                        TensorTypes.dtypeNameOf(left.element()),
                        false));
        return scalar ? left.element() : new Type.Tensor(left.element(), TensorShape.SCALAR);
    }
}
