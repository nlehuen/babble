package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.analysis.model.TensorCallPlan.OpKind;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.TensorShape.ShapeItem;
import org.babblelang.analysis.model.Type;
import org.babblelang.parser.BabbleLexer;
import org.babblelang.parser.BabbleParser;

/**
 * Complete call-site and operator typing for Babble tensors ({@code BIP033-I3} & {@code P4}).
 *
 * <p>Resolves every factory, view, readout, update, reduction, contraction, einsum, builder, and
 * unary/binary tensor operator into a target-neutral {@link TensorCallPlan} stored in {@code
 * checker.walk.tensorPlans}.
 */
final class TensorCallTyping {
    private TensorCallTyping() {}

    static Type call(
            TypeChecker checker,
            Type.TensorMethod tm,
            BabbleParser.CallContext ctx,
            Type expected) {
        List<BabbleParser.CallParameterContext> args = ctx.callParameters().callParameter();
        if (tm.receiver() instanceof Type.CoreTensor ct) {
            return callCoreTensorFactory(checker, ct.element(), ct.shape(), tm.name(), args, ctx);
        }
        if (tm.receiver() instanceof Type.CoreCollection) {
            return callUnappliedStatic(checker, tm.name(), args, ctx, expected);
        }
        if (tm.receiver() instanceof Type.TensorBuilder tb) {
            return callBuilderMethod(checker, tb, tm.name(), args, ctx);
        }
        if (tm.receiver() instanceof Type.Tensor tensor) {
            return TensorMethodTyping.callTensorMethod(checker, tensor, tm, args, ctx, expected);
        }
        synthAll(checker, args);
        return Type.ERROR;
    }

    // ---------------------------------------------------------------- unary & binary operators

    static Type unaryOp(TypeChecker checker, int op, ParserRuleContext ctx, Type operand) {
        if (!(operand instanceof Type.Tensor t)) {
            return null;
        }
        if (op == BabbleLexer.MINUS) {
            if (t.element() == Type.BOOL) {
                checker.warn("Cannot negate bool tensor: " + t, ctx);
                return Type.ERROR;
            }
            String dt = TensorTypes.dtypeNameOf(t.element());
            checker.walk.tensorPlans.put(
                    ctx,
                    new TensorCallPlan(
                            OpKind.OP_UNARY,
                            "NEG",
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
            return t;
        }
        return null;
    }

    static Type binaryOp(
            TypeChecker checker,
            int op,
            String opText,
            ParserRuleContext ctx,
            ParserRuleContext leftAt,
            Type left,
            ParserRuleContext rightAt,
            Type right) {
        boolean leftIsTensor = left instanceof Type.Tensor;
        boolean rightIsTensor = right instanceof Type.Tensor;
        if (!leftIsTensor && !rightIsTensor) {
            return null;
        }
        String binKind =
                switch (op) {
                    case BabbleLexer.PLUS -> "ADD";
                    case BabbleLexer.MINUS -> "SUB";
                    case BabbleLexer.MUL -> "MUL";
                    case BabbleLexer.DIV -> "DIV";
                    default -> null;
                };
        if (binKind == null) {
            checker.warn("Unsupported tensor operator '" + opText + "'", ctx);
            return Type.ERROR;
        }
        if (leftIsTensor && rightIsTensor) {
            return checkTensorTensorBinary(
                    checker, binKind, (Type.Tensor) left, (Type.Tensor) right, ctx, false);
        }
        // Tensor op scalar or scalar op Tensor: contextual literal adaptation + matching scalar
        Type.Tensor tensor = leftIsTensor ? (Type.Tensor) left : (Type.Tensor) right;
        Type scalar = leftIsTensor ? right : left;
        ParserRuleContext scalarAt = leftIsTensor ? rightAt : leftAt;
        if (tensor.element() == Type.BOOL) {
            checker.warn("Arithmetic operator '" + opText + "' not allowed on bool tensor", ctx);
            return Type.ERROR;
        }
        if (!checkScalarForTensor(checker, scalar, tensor.element(), scalarAt)) {
            return Type.ERROR;
        }
        String dt = TensorTypes.dtypeNameOf(tensor.element());
        checker.walk.tensorPlans.put(
                ctx,
                new TensorCallPlan(
                        OpKind.OP_BINARY,
                        binKind,
                        dt,
                        null,
                        tensor.shape(),
                        null,
                        null,
                        null,
                        false,
                        false,
                        false,
                        !leftIsTensor,
                        leftIsTensor,
                        false));
        return tensor;
    }

    static Type checkTensorTensorBinary(
            TypeChecker checker,
            String binKind,
            Type.Tensor left,
            Type.Tensor right,
            ParserRuleContext ctx,
            boolean returnsBool) {
        if (!returnsBool && left.element() == Type.BOOL) {
            checker.warn("Arithmetic operator not allowed on bool tensor", ctx);
            return Type.ERROR;
        }
        if (!left.element().equals(right.element())) {
            checker.warn(
                    "Tensor dtype mismatch: "
                            + left.element()
                            + " vs "
                            + right.element()
                            + " (use .cast of "
                            + left.element()
                            + " ())",
                    ctx);
            return Type.ERROR;
        }
        TensorBroadcast.Result bc =
                TensorBroadcast.broadcast(
                        left.shape(), right.shape(), checker.activeDimConstraints());
        if (!bc.ok()) {
            checker.warn(bc.error(), ctx);
            return Type.ERROR;
        }
        Type resElem = returnsBool ? Type.BOOL : left.element();
        String dt = TensorTypes.dtypeNameOf(resElem);
        boolean staticShapeOk =
                left.shape().isFixedRank()
                        && right.shape().isFixedRank()
                        && !left.shape().hasDyn()
                        && !right.shape().hasDyn();
        checker.walk.tensorPlans.put(
                ctx,
                new TensorCallPlan(
                        OpKind.OP_BINARY,
                        binKind,
                        dt,
                        staticShapeOk ? "static" : null,
                        bc.shape(),
                        null,
                        bc.leftMap(),
                        bc.rightMap(),
                        false,
                        false,
                        false,
                        false,
                        false,
                        false));
        return new Type.Tensor(resElem, bc.shape());
    }

    static boolean checkScalarForTensor(
            TypeChecker checker, Type scalar, Type elemType, ParserRuleContext scalarAt) {
        if (scalar == Type.ERROR || scalar == Type.NOTHING) {
            return false;
        }
        if (checker.algebra.assignable(scalar, elemType)) {
            return true;
        }
        // Contextual numeric literal adaptation (e.g., `t * 0.5` where t is bfloat16/float/float16)
        if (scalarAt instanceof BabbleParser.ExpressionContext exprCtx
                && isNumericLiteralExpr(exprCtx)) {
            Type rechecked = checker.check(exprCtx, elemType);
            if (rechecked != Type.ERROR && checker.algebra.assignable(rechecked, elemType)) {
                return true;
            }
        }
        // Allow numeric literal widening/conversion to float/double/float16/bfloat16
        if (isNumericScalar(scalar) && isNumericScalar(elemType)) {
            if ((scalar == Type.FLOAT16 && elemType == Type.BFLOAT16)
                    || (scalar == Type.BFLOAT16 && elemType == Type.FLOAT16)) {
                checker.warn(HalfFloatTypes.MIXED_HALF_FLOAT_ERROR, scalarAt);
                return false;
            }
            if (checker.algebra.assignable(scalar, elemType)) {
                return true;
            }
            // Contextual numeric literal like 0.5 (double) with float/bfloat16/float16 tensor
            if (isNumericLiteralExpr(scalarAt)) {
                return true;
            }
        }
        checker.reportTypeMismatch(scalar, elemType, scalarAt);
        return false;
    }

    // ---------------------------------------------------------------- factories

    static Type callUnappliedStatic(
            TypeChecker checker,
            String name,
            List<BabbleParser.CallParameterContext> args,
            BabbleParser.CallContext ctx,
            Type expected) {
        return switch (name) {
            case "zeros", "ones", "eye", "full", "rand", "fromMmap", "builder" -> {
                Type.Tensor exp = TensorTypes.extractExpectedTensor(expected);
                if (exp == null) {
                    synthAll(checker, args);
                    checker.warn(
                            "Missing tensor type: specify (tensor of (dtype, ...))."
                                    + name
                                    + "(...) or annotate target type",
                            ctx);
                    yield Type.ERROR;
                }
                yield callCoreTensorFactory(checker, exp.element(), exp.shape(), name, args, ctx);
            }
            case "of" -> callUnappliedOf(checker, args, ctx, expected);
            case "arange" -> callArange(checker, args, ctx);
            case "fromArray", "fromUnique" ->
                    callUnappliedFromArray(checker, name, args, ctx, expected);
            case "concat" -> callConcatOrStack(checker, false, args, ctx);
            case "stack" -> callConcatOrStack(checker, true, args, ctx);
            case "where" -> callWhere(checker, args, ctx);
            case "einsum" -> callEinsum(checker, args, ctx);
            case "contract" -> callContract(checker, args, ctx);
            default -> {
                synthAll(checker, args);
                checker.warn("Unknown tensor static method: " + name, ctx);
                yield Type.ERROR;
            }
        };
    }

    static Type callCoreTensorFactory(
            TypeChecker checker,
            Type elem,
            TensorShape shape,
            String name,
            List<BabbleParser.CallParameterContext> args,
            BabbleParser.CallContext ctx) {
        String dt = TensorTypes.dtypeNameOf(elem);
        Type.Tensor res = new Type.Tensor(elem, shape);
        return switch (name) {
            case "zeros" -> {
                requireArgCount(checker, "zeros", args, 0, 0, ctx);
                checker.walk.tensorPlans.put(
                        ctx, TensorCallPlan.factory(OpKind.FACTORY_ZEROS, dt, shape));
                yield res;
            }
            case "ones" -> {
                requireArgCount(checker, "ones", args, 0, 0, ctx);
                checker.walk.tensorPlans.put(
                        ctx, TensorCallPlan.factory(OpKind.FACTORY_ONES, dt, shape));
                yield res;
            }
            case "eye" -> {
                requireArgCount(checker, "eye", args, 0, 0, ctx);
                if (shape.isFixedRank() && shape.fixedRank() != 2) {
                    checker.warn("tensor.eye() requires a 2-D square shape, got " + shape, ctx);
                    yield Type.ERROR;
                }
                checker.walk.tensorPlans.put(
                        ctx, TensorCallPlan.factory(OpKind.FACTORY_EYE, dt, shape));
                yield res;
            }
            case "full" -> {
                if (!requireArgCount(checker, "full", args, 1, 1, ctx)) {
                    yield Type.ERROR;
                }
                Type vt = checker.check(args.get(0).expression(), elem);
                checkScalarForTensor(checker, vt, elem, args.get(0).expression());
                checker.walk.tensorPlans.put(
                        ctx, TensorCallPlan.factory(OpKind.FACTORY_FULL, dt, shape));
                yield res;
            }
            case "rand" -> {
                if (!requireArgCount(checker, "rand", args, 0, 1, ctx)) {
                    yield Type.ERROR;
                }
                if (args.size() == 1) {
                    Type st = checker.check(args.get(0).expression(), Type.LONG);
                    checker.subsumes(args.get(0).expression(), st, Type.LONG);
                }
                checker.walk.tensorPlans.put(
                        ctx, TensorCallPlan.factory(OpKind.FACTORY_RAND, dt, shape));
                yield res;
            }
            case "of" -> {
                for (BabbleParser.CallParameterContext a : args) {
                    Type at = checker.check(a.expression(), elem);
                    checkScalarForTensor(checker, at, elem, a.expression());
                }
                OptionalLong staticCount = staticElementCount(shape);
                if (staticCount.isPresent() && staticCount.getAsLong() != args.size()) {
                    checker.warn(
                            "Tensor .of() element count mismatch: shape "
                                    + shape
                                    + " requires "
                                    + staticCount.getAsLong()
                                    + " elements, got "
                                    + args.size(),
                            ctx);
                    yield Type.ERROR;
                }
                checker.walk.tensorPlans.put(
                        ctx, TensorCallPlan.factory(OpKind.FACTORY_OF, dt, shape));
                yield res;
            }
            case "fromArray", "fromUnique" -> {
                int maxArgs = shape.isFixedRank() ? 1 + shape.fixedRank() : 16;
                if (!requireArgCount(checker, name, args, 1, maxArgs, ctx)) {
                    yield Type.ERROR;
                }
                Type expectedArr = new Type.Array(elem);
                Type at = checker.check(args.get(0).expression(), expectedArr);
                checker.subsumes(args.get(0).expression(), at, expectedArr);
                if (args.size() == 1) {
                    boolean hasDyn = false;
                    if (shape.isFixedRank() && shape.fixedRank() > 1) {
                        for (ShapeItem item : shape.items()) {
                            if (item instanceof ShapeItem.Axis ax
                                    && ax.dim() instanceof DimExpr.Dyn) {
                                hasDyn = true;
                                break;
                            }
                        }
                    }
                    if (hasDyn) {
                        checker.warn(
                                name
                                        + " requires "
                                        + shape.fixedRank()
                                        + " dimension argument(s) for dynamic shape "
                                        + shape,
                                ctx);
                        yield Type.ERROR;
                    }
                } else {
                    if (shape.isFixedRank() && args.size() != 1 + shape.fixedRank()) {
                        checker.warn(
                                name
                                        + " expects "
                                        + shape.fixedRank()
                                        + " dimension argument(s) for shape "
                                        + shape
                                        + ", got "
                                        + (args.size() - 1),
                                ctx);
                        yield Type.ERROR;
                    }
                    for (int i = 1; i < args.size(); i++) {
                        Type dtArg = checker.check(args.get(i).expression(), Type.INT);
                        checker.subsumes(args.get(i).expression(), dtArg, Type.INT);
                    }
                }
                OpKind k =
                        "fromUnique".equals(name)
                                ? OpKind.FACTORY_FROM_UNIQUE
                                : OpKind.FACTORY_FROM_ARRAY;
                checker.walk.tensorPlans.put(ctx, TensorCallPlan.factory(k, dt, shape));
                yield res;
            }
            case "fromMmap" -> {
                int maxArgs = shape.isFixedRank() ? 3 + shape.fixedRank() : 16;
                if (!requireArgCount(checker, "fromMmap", args, 3, maxArgs, ctx)) {
                    yield Type.ERROR;
                }
                checker.synth(
                        args.get(0).expression()); // MappedRegion / MappedFile / array of byte
                Type offType = checker.check(args.get(1).expression(), Type.LONG);
                checker.subsumes(args.get(1).expression(), offType, Type.LONG);
                checker.synth(args.get(2).expression()); // StorageFormat or string name
                for (int i = 3; i < args.size(); i++) {
                    Type dtArg = checker.check(args.get(i).expression(), Type.INT);
                    checker.subsumes(args.get(i).expression(), dtArg, Type.INT);
                }
                checker.walk.tensorPlans.put(
                        ctx, TensorCallPlan.factory(OpKind.FACTORY_FROM_MMAP, dt, shape));
                yield res;
            }
            case "builder" -> {
                requireArgCount(checker, "builder", args, 0, 0, ctx);
                checker.walk.tensorPlans.put(
                        ctx, TensorCallPlan.factory(OpKind.FACTORY_BUILDER, dt, shape));
                yield new Type.TensorBuilder(elem, shape);
            }
            default -> {
                synthAll(checker, args);
                checker.warn("Unknown tensor factory: " + name, ctx);
                yield Type.ERROR;
            }
        };
    }

    static Type callUnappliedOf(
            TypeChecker checker,
            List<BabbleParser.CallParameterContext> args,
            BabbleParser.CallContext ctx,
            Type expected) {
        Type.Tensor exp = TensorTypes.extractExpectedTensor(expected);
        if (args.isEmpty()) {
            if (exp != null) {
                return callCoreTensorFactory(checker, exp.element(), exp.shape(), "of", args, ctx);
            }
            checker.warn(
                    "tensor.of() requires at least one element or an expected tensor type", ctx);
            return Type.ERROR;
        }
        Type hint = exp != null ? exp.element() : null;
        Type first = checker.check(args.get(0).expression(), hint);
        if (first instanceof Type.Tensor firstTensor) {
            // Nested tensor.of(row1, row2, ...)
            for (int i = 1; i < args.size(); i++) {
                Type next = checker.synth(args.get(i).expression());
                if (!(next instanceof Type.Tensor nt)) {
                    checker.warn(
                            "Nested tensor.of() requires all arguments to be tensors", args.get(i));
                    return Type.ERROR;
                }
                if (!nt.element().equals(firstTensor.element())) {
                    checker.warn("Nested tensor.of() dtype mismatch", args.get(i));
                    return Type.ERROR;
                }
                TensorTypeAlgebra.ShapeCheck sc =
                        TensorTypeAlgebra.checkShapeSubtype(
                                nt.shape(), firstTensor.shape(), checker.activeDimConstraints());
                if (!sc.ok()) {
                    checker.warn(
                            "Nested tensor.of() inner shape mismatch: " + sc.reason(), args.get(i));
                    return Type.ERROR;
                }
            }
            List<ShapeItem> items = new ArrayList<>();
            items.add(new ShapeItem.Axis(null, new DimExpr.Const(args.size())));
            items.addAll(firstTensor.shape().items());
            TensorShape outShape = new TensorShape(items);
            String dt = TensorTypes.dtypeNameOf(firstTensor.element());
            checker.walk.tensorPlans.put(
                    ctx,
                    new TensorCallPlan(
                            OpKind.FACTORY_OF,
                            null,
                            dt,
                            null,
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
            return new Type.Tensor(firstTensor.element(), outShape);
        }
        // Flat 1-D tensor.of(e0, e1, ...)
        Type elem = Type.unrefined(first);
        for (int i = 1; i < args.size(); i++) {
            Type at = checker.check(args.get(i).expression(), hint != null ? hint : elem);
            if (elem != Type.ERROR && at != Type.ERROR && !elem.equals(Type.unrefined(at))) {
                Type joined = checker.algebra.join(elem, Type.unrefined(at));
                if (joined != null && TensorShape.isValidTensorDType(joined)) {
                    elem = joined;
                }
            }
        }
        if (exp != null && TensorShape.isValidTensorDType(exp.element())) {
            elem = exp.element();
        }
        if (!TensorShape.isValidTensorDType(elem)) {
            checker.warn("Invalid tensor element type inferred in tensor.of(): " + elem, ctx);
            return Type.ERROR;
        }
        TensorShape outShape =
                exp != null && exp.shape().isFixedRank()
                        ? exp.shape()
                        : new TensorShape(
                                List.of(new ShapeItem.Axis(null, new DimExpr.Const(args.size()))));
        String dt = TensorTypes.dtypeNameOf(elem);
        checker.walk.tensorPlans.put(ctx, TensorCallPlan.factory(OpKind.FACTORY_OF, dt, outShape));
        return new Type.Tensor(elem, outShape);
    }

    static Type callArange(
            TypeChecker checker,
            List<BabbleParser.CallParameterContext> args,
            BabbleParser.CallContext ctx) {
        if (!requireArgCount(checker, "arange", args, 1, 3, ctx)) {
            return Type.ERROR;
        }
        for (BabbleParser.CallParameterContext a : args) {
            Type t = checker.check(a.expression(), Type.INT);
            checker.subsumes(a.expression(), t, Type.INT);
        }
        DimExpr lenDim = TensorShape.DYN_DIM;
        if (args.size() == 1) {
            DimExpr end = extractDimExpr(checker, args.get(0).expression());
            if (end != null) lenDim = end;
        } else if (args.size() == 2) {
            DimExpr start = extractDimExpr(checker, args.get(0).expression());
            DimExpr end = extractDimExpr(checker, args.get(1).expression());
            if (start != null && end != null) {
                OptionalLong sc = DimAlgebra.tryConstEval(start);
                if (sc.isPresent() && sc.getAsLong() == 0L) {
                    lenDim = end;
                } else {
                    OptionalLong ec = DimAlgebra.tryConstEval(end);
                    if (sc.isPresent() && ec.isPresent()) {
                        lenDim = new DimExpr.Const(Math.max(0L, ec.getAsLong() - sc.getAsLong()));
                    } else {
                        lenDim = new DimExpr.Sub(end, start);
                    }
                }
            }
        } else {
            DimExpr start = extractDimExpr(checker, args.get(0).expression());
            DimExpr end = extractDimExpr(checker, args.get(1).expression());
            DimExpr step = extractDimExpr(checker, args.get(2).expression());
            OptionalLong sc = start != null ? DimAlgebra.tryConstEval(start) : OptionalLong.empty();
            OptionalLong ec = end != null ? DimAlgebra.tryConstEval(end) : OptionalLong.empty();
            OptionalLong stc = step != null ? DimAlgebra.tryConstEval(step) : OptionalLong.empty();
            if (sc.isPresent() && ec.isPresent() && stc.isPresent() && stc.getAsLong() > 0) {
                long diff = ec.getAsLong() - sc.getAsLong();
                long len = diff <= 0 ? 0 : (diff + stc.getAsLong() - 1) / stc.getAsLong();
                lenDim = new DimExpr.Const(len);
            }
        }
        TensorShape shape = new TensorShape(List.of(new ShapeItem.Axis(null, lenDim)));
        checker.walk.tensorPlans.put(
                ctx, TensorCallPlan.factory(OpKind.FACTORY_ARANGE, "int", shape));
        return new Type.Tensor(Type.INT, shape);
    }

    static Type callUnappliedFromArray(
            TypeChecker checker,
            String name,
            List<BabbleParser.CallParameterContext> args,
            BabbleParser.CallContext ctx,
            Type expected) {
        Type.Tensor exp = TensorTypes.extractExpectedTensor(expected);
        if (exp != null) {
            return callCoreTensorFactory(checker, exp.element(), exp.shape(), name, args, ctx);
        }
        if (!requireArgCount(checker, name, args, 1, 1, ctx)) {
            return Type.ERROR;
        }
        Type at = checker.synth(args.get(0).expression());
        if (!(at instanceof Type.Array arr) || !TensorShape.isValidTensorDType(arr.element())) {
            checker.warn(name + " expects an array of valid tensor dtype, got " + at, ctx);
            return Type.ERROR;
        }
        TensorShape shape = new TensorShape(List.of(new ShapeItem.Axis(null, TensorShape.DYN_DIM)));
        String dt = TensorTypes.dtypeNameOf(arr.element());
        OpKind k =
                "fromUnique".equals(name) ? OpKind.FACTORY_FROM_UNIQUE : OpKind.FACTORY_FROM_ARRAY;
        checker.walk.tensorPlans.put(ctx, TensorCallPlan.factory(k, dt, shape));
        return new Type.Tensor(arr.element(), shape);
    }

    static Type callConcatOrStack(
            TypeChecker checker,
            boolean isStack,
            List<BabbleParser.CallParameterContext> args,
            BabbleParser.CallContext ctx) {
        String name = isStack ? "stack" : "concat";
        if (args.size() < 2) {
            synthAll(checker, args);
            checker.warn("tensor." + name + " requires an axis and at least one tensor", ctx);
            return Type.ERROR;
        }
        checker.synth(args.get(0).expression());
        List<Type.Tensor> tensors = new ArrayList<>(args.size() - 1);
        for (int i = 1; i < args.size(); i++) {
            Type t = checker.synth(args.get(i).expression());
            if (!(t instanceof Type.Tensor tt)) {
                checker.warn("tensor." + name + " requires tensor operands, got " + t, args.get(i));
                return Type.ERROR;
            }
            tensors.add(tt);
        }
        Type.Tensor first = tensors.get(0);
        for (int i = 1; i < tensors.size(); i++) {
            if (!tensors.get(i).element().equals(first.element())) {
                checker.warn("tensor." + name + " dtype mismatch", args.get(i + 1));
                return Type.ERROR;
            }
        }
        int rank = first.shape().isFixedRank() ? first.shape().fixedRank() : -1;
        Integer axis =
                isStack
                        ? resolveInsertAxis(checker, args.get(0).expression(), rank)
                        : resolveAxis(checker, args.get(0).expression(), first.shape());
        if (axis == null) {
            return Type.ERROR;
        }
        TensorShape outShape;
        if (first.shape().isFixedRank()) {
            List<DimConstraint> cons = checker.activeDimConstraints();
            if (isStack) {
                for (int i = 1; i < tensors.size(); i++) {
                    TensorTypeAlgebra.ShapeCheck sc =
                            TensorTypeAlgebra.checkShapeSubtype(
                                    tensors.get(i).shape(), first.shape(), cons);
                    if (!sc.ok()) {
                        checker.warn(
                                "tensor.stack shape mismatch: " + sc.reason(), args.get(i + 1));
                        return Type.ERROR;
                    }
                }
                List<ShapeItem> items = new ArrayList<>(first.shape().items());
                items.add(axis, new ShapeItem.Axis(null, new DimExpr.Const(tensors.size())));
                outShape = new TensorShape(items);
            } else {
                ShapeItem.Axis firstAx = (ShapeItem.Axis) first.shape().items().get(axis);
                DimExpr sumDim = firstAx.dim();
                for (int i = 1; i < tensors.size(); i++) {
                    TensorShape ts = tensors.get(i).shape();
                    if (!ts.isFixedRank() || ts.fixedRank() != rank) {
                        checker.warn("tensor.concat rank mismatch", args.get(i + 1));
                        return Type.ERROR;
                    }
                    for (int d = 0; d < rank; d++) {
                        if (d == axis) continue;
                        DimExpr da = ((ShapeItem.Axis) first.shape().items().get(d)).dim();
                        DimExpr db = ((ShapeItem.Axis) ts.items().get(d)).dim();
                        if (!(da instanceof DimExpr.Dyn)
                                && !(db instanceof DimExpr.Dyn)
                                && !DimAlgebra.areEquivalent(da, db, cons)) {
                            checker.warn(
                                    "tensor.concat non-concat axis "
                                            + d
                                            + " mismatch: "
                                            + da
                                            + " vs "
                                            + db,
                                    args.get(i + 1));
                            return Type.ERROR;
                        }
                    }
                    DimExpr nextAx = ((ShapeItem.Axis) ts.items().get(axis)).dim();
                    sumDim =
                            (sumDim instanceof DimExpr.Dyn || nextAx instanceof DimExpr.Dyn)
                                    ? TensorShape.DYN_DIM
                                    : DimAlgebra.simplify(new DimExpr.Add(sumDim, nextAx));
                }
                List<ShapeItem> items = new ArrayList<>(first.shape().items());
                items.set(axis, new ShapeItem.Axis(firstAx.label(), sumDim));
                outShape = new TensorShape(items);
            }
        } else {
            outShape = TensorShape.DYN_RANK;
        }
        String dt = TensorTypes.dtypeNameOf(first.element());
        checker.walk.tensorPlans.put(
                ctx,
                new TensorCallPlan(
                        isStack ? OpKind.FACTORY_STACK : OpKind.FACTORY_CONCAT,
                        null,
                        dt,
                        null,
                        outShape,
                        new int[] {axis},
                        null,
                        null,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false));
        return new Type.Tensor(first.element(), outShape);
    }

    static Type callWhere(
            TypeChecker checker,
            List<BabbleParser.CallParameterContext> args,
            BabbleParser.CallContext ctx) {
        if (!requireArgCount(checker, "where", args, 3, 3, ctx)) {
            return Type.ERROR;
        }
        Type ct = checker.synth(args.get(0).expression());
        Type xt = checker.synth(args.get(1).expression());
        Type yt = checker.synth(args.get(2).expression());
        if (!(ct instanceof Type.Tensor cond) || cond.element() != Type.BOOL) {
            checker.warn("tensor.where expects a bool tensor condition, got " + ct, args.get(0));
            return Type.ERROR;
        }
        if (!(xt instanceof Type.Tensor x) || !(yt instanceof Type.Tensor y)) {
            checker.warn("tensor.where expects tensor branches", ctx);
            return Type.ERROR;
        }
        if (!x.element().equals(y.element())) {
            checker.warn(
                    "tensor.where branch dtype mismatch: " + x.element() + " vs " + y.element(),
                    ctx);
            return Type.ERROR;
        }
        TensorBroadcast.Result bc1 =
                TensorBroadcast.broadcast(x.shape(), y.shape(), checker.activeDimConstraints());
        if (!bc1.ok()) {
            checker.warn(bc1.error(), ctx);
            return Type.ERROR;
        }
        TensorBroadcast.Result bc2 =
                TensorBroadcast.broadcast(
                        cond.shape(), bc1.shape(), checker.activeDimConstraints());
        if (!bc2.ok()) {
            checker.warn(bc2.error(), ctx);
            return Type.ERROR;
        }
        String dt = TensorTypes.dtypeNameOf(x.element());
        checker.walk.tensorPlans.put(
                ctx, TensorCallPlan.factory(OpKind.FACTORY_WHERE, dt, bc2.shape()));
        return new Type.Tensor(x.element(), bc2.shape());
    }

    static Type callEinsum(
            TypeChecker checker,
            List<BabbleParser.CallParameterContext> args,
            BabbleParser.CallContext ctx) {
        if (args.size() < 2) {
            synthAll(checker, args);
            checker.warn(
                    "tensor.einsum requires a constant spec string and at least one tensor", ctx);
            return Type.ERROR;
        }
        String spec = extractConstString(args.get(0).expression());
        List<Type.Tensor> inputs = new ArrayList<>(args.size() - 1);
        for (int i = 1; i < args.size(); i++) {
            Type t = checker.synth(args.get(i).expression());
            if (!(t instanceof Type.Tensor tt)) {
                checker.warn("tensor.einsum expects tensor operands, got " + t, args.get(i));
                return Type.ERROR;
            }
            inputs.add(tt);
        }
        if (spec == null) {
            checker.warn("tensor.einsum spec must be a compile-time constant string", args.get(0));
            return Type.ERROR;
        }
        Type elem = inputs.get(0).element();
        for (int i = 1; i < inputs.size(); i++) {
            if (!inputs.get(i).element().equals(elem)) {
                checker.warn(
                        "tensor.einsum dtype mismatch: " + elem + " vs " + inputs.get(i).element(),
                        args.get(i + 1));
                return Type.ERROR;
            }
        }
        EinsumChecker.CheckResult res =
                EinsumChecker.checkEinsum(spec, inputs, checker.activeDimConstraints());
        if (!res.ok()) {
            checker.warn(res.error(), ctx);
            return Type.ERROR;
        }
        String dt = TensorTypes.dtypeNameOf(elem);
        checker.walk.tensorPlans.put(
                ctx,
                new TensorCallPlan(
                        OpKind.FACTORY_EINSUM,
                        res.canonicalSpec(),
                        dt,
                        null,
                        res.outShape(),
                        null,
                        null,
                        null,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false));
        return new Type.Tensor(elem, res.outShape());
    }

    static Type callContract(
            TypeChecker checker,
            List<BabbleParser.CallParameterContext> args,
            BabbleParser.CallContext ctx) {
        if (args.size() < 3) {
            synthAll(checker, args);
            checker.warn(
                    "tensor.contract requires two labeled tensors and at least one axis label",
                    ctx);
            return Type.ERROR;
        }
        Type ta = checker.synth(args.get(0).expression());
        Type tb = checker.synth(args.get(1).expression());
        List<String> labels = new ArrayList<>(args.size() - 2);
        for (int i = 2; i < args.size(); i++) {
            String lbl = extractConstString(args.get(i).expression());
            if (lbl == null) {
                checker.warn(
                        "tensor.contract axis label must be a compile-time constant string",
                        args.get(i));
                return Type.ERROR;
            }
            labels.add(lbl);
        }
        if (!(ta instanceof Type.Tensor a) || !(tb instanceof Type.Tensor b)) {
            checker.warn("tensor.contract requires tensor operands", ctx);
            return Type.ERROR;
        }
        if (!a.element().equals(b.element())) {
            checker.warn(
                    "tensor.contract dtype mismatch: " + a.element() + " vs " + b.element(), ctx);
            return Type.ERROR;
        }
        EinsumChecker.CheckResult res =
                EinsumChecker.checkContract(a, b, labels, checker.activeDimConstraints());
        if (!res.ok()) {
            checker.warn(res.error(), ctx);
            return Type.ERROR;
        }
        String dt = TensorTypes.dtypeNameOf(a.element());
        checker.walk.tensorPlans.put(
                ctx,
                new TensorCallPlan(
                        OpKind.FACTORY_EINSUM,
                        res.canonicalSpec(),
                        dt,
                        null,
                        res.outShape(),
                        null,
                        null,
                        null,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false));
        return new Type.Tensor(a.element(), res.outShape());
    }

    // ---------------------------------------------------------------- builder methods

    static Type callBuilderMethod(
            TypeChecker checker,
            Type.TensorBuilder tb,
            String name,
            List<BabbleParser.CallParameterContext> args,
            BabbleParser.CallContext ctx) {
        String dt = TensorTypes.dtypeNameOf(tb.element());
        return switch (name) {
            case "fill" -> {
                if (!requireArgCount(checker, "fill", args, 1, 1, ctx)) {
                    yield Type.ERROR;
                }
                Type vt = checker.check(args.get(0).expression(), tb.element());
                checkScalarForTensor(checker, vt, tb.element(), args.get(0).expression());
                checker.walk.tensorPlans.put(
                        ctx, TensorCallPlan.simple(OpKind.BUILDER_FILL, dt, false));
                yield tb;
            }
            case "set" -> {
                int expectedRank = tb.shape().isFixedRank() ? tb.shape().fixedRank() : -1;
                if (expectedRank >= 0 && args.size() != expectedRank + 1) {
                    synthAll(checker, args);
                    checker.warn(
                            "TensorBuilder.set expects "
                                    + expectedRank
                                    + " indices + 1 value, got "
                                    + args.size(),
                            ctx);
                    yield Type.ERROR;
                }
                if (args.isEmpty()) {
                    checker.warn("TensorBuilder.set requires at least a value argument", ctx);
                    yield Type.ERROR;
                }
                for (int i = 0; i < args.size() - 1; i++) {
                    Type it = checker.check(args.get(i).expression(), Type.INT);
                    checker.subsumes(args.get(i).expression(), it, Type.INT);
                }
                BabbleParser.ExpressionContext valExpr = args.get(args.size() - 1).expression();
                Type vt = checker.check(valExpr, tb.element());
                checkScalarForTensor(checker, vt, tb.element(), valExpr);
                checker.walk.tensorPlans.put(
                        ctx, TensorCallPlan.simple(OpKind.BUILDER_SET, dt, false));
                yield tb;
            }
            case "build" -> {
                requireArgCount(checker, "build", args, 0, 0, ctx);
                checker.walk.tensorPlans.put(
                        ctx, TensorCallPlan.factory(OpKind.BUILDER_BUILD, dt, tb.shape()));
                yield new Type.Tensor(tb.element(), tb.shape());
            }
            case "shape" -> {
                requireArgCount(checker, "shape", args, 0, 0, ctx);
                checker.walk.tensorPlans.put(
                        ctx, TensorCallPlan.simple(OpKind.BUILDER_SHAPE, "int", false));
                yield new Type.Array(Type.INT);
            }
            default -> {
                synthAll(checker, args);
                yield Type.ERROR;
            }
        };
    }

    // ---------------------------------------------------------------- axis & constant helpers

    static Integer resolveAxis(
            TypeChecker checker, BabbleParser.ExpressionContext expr, TensorShape shape) {
        Type t = checker.synth(expr);
        if (t == Type.STRING) {
            String lbl = extractConstString(expr);
            if (lbl == null) {
                checker.warn("Axis label must be a compile-time constant string", expr);
                return null;
            }
            if (!shape.isFixedRank()) {
                checker.warn(
                        "Cannot resolve axis label '" + lbl + "' on dynamic-rank shape " + shape,
                        expr);
                return null;
            }
            for (int i = 0; i < shape.fixedRank(); i++) {
                ShapeItem.Axis ax = (ShapeItem.Axis) shape.items().get(i);
                if (lbl.equals(ax.label())) {
                    return i;
                }
            }
            checker.warn("Unknown axis label: " + lbl + " in " + shape, expr);
            return null;
        }
        checker.subsumes(expr, t, Type.INT);
        OptionalLong c = extractConstInt(expr);
        if (c.isEmpty()) {
            if (shape.isFixedRank()) {
                checker.warn(
                        "Axis index must be a compile-time constant int or string label", expr);
                return null;
            }
            return -1;
        }
        int raw = (int) c.getAsLong();
        if (shape.isFixedRank()) {
            int rank = shape.fixedRank();
            int norm = raw < 0 ? raw + rank : raw;
            if (norm < 0 || norm >= rank) {
                checker.warn("Axis " + raw + " out of bounds for rank " + rank, expr);
                return null;
            }
            return norm;
        }
        return raw;
    }

    static Integer resolveInsertAxis(
            TypeChecker checker, BabbleParser.ExpressionContext expr, int rank) {
        Type t = checker.check(expr, Type.INT);
        checker.subsumes(expr, t, Type.INT);
        OptionalLong c = extractConstInt(expr);
        if (c.isEmpty()) {
            checker.warn("Axis index must be a compile-time constant int", expr);
            return null;
        }
        int raw = (int) c.getAsLong();
        if (rank >= 0) {
            int norm = raw < 0 ? raw + rank + 1 : raw;
            if (norm < 0 || norm > rank) {
                checker.warn("Insert axis " + raw + " out of bounds for rank " + rank, expr);
                return null;
            }
            return norm;
        }
        return raw;
    }

    static OptionalLong extractConstInt(ParserRuleContext expr) {
        ParserRuleContext cur = unwrapParens(expr);
        if (cur instanceof BabbleParser.IntegerContext ic) {
            try {
                return OptionalLong.of(Long.parseLong(ic.getText().replace("_", "")));
            } catch (NumberFormatException ignored) {
                return OptionalLong.empty();
            }
        }
        if (cur instanceof BabbleParser.NegateContext neg) {
            OptionalLong inner = extractConstInt(neg.operand);
            return inner.isPresent() ? OptionalLong.of(-inner.getAsLong()) : OptionalLong.empty();
        }
        return OptionalLong.empty();
    }

    static DimExpr extractDimExpr(TypeChecker checker, ParserRuleContext expr) {
        ParserRuleContext cur = unwrapParens(expr);
        OptionalLong ci = extractConstInt(cur);
        if (ci.isPresent()) {
            return new DimExpr.Const(ci.getAsLong());
        }
        if (cur instanceof BabbleParser.SelectorContext sel && sel.nonOrExpr() == null) {
            String name = ScopeAnalysis.selectorName(sel);
            Type.TypeVar dv = checker.annotator.resolveTypeVar(name, sel, checker.scopeOf(sel));
            if (dv != null && dv.isDim()) {
                return new DimExpr.Var(dv);
            }
        }
        if (cur instanceof BabbleParser.BinaryOpContext bin) {
            DimExpr l = extractDimExpr(checker, bin.left);
            DimExpr r = extractDimExpr(checker, bin.right);
            if (l != null && r != null) {
                return switch (bin.op.getType()) {
                    case BabbleLexer.PLUS -> DimAlgebra.simplify(new DimExpr.Add(l, r));
                    case BabbleLexer.MINUS -> DimAlgebra.simplify(new DimExpr.Sub(l, r));
                    case BabbleLexer.MUL -> DimAlgebra.simplify(new DimExpr.Mul(l, r));
                    case BabbleLexer.DIV, BabbleLexer.FLOOR_DIV ->
                            DimAlgebra.simplify(new DimExpr.Div(l, r));
                    default -> null;
                };
            }
        }
        return null;
    }

    static String extractConstString(ParserRuleContext expr) {
        ParserRuleContext cur = unwrapParens(expr);
        if (cur instanceof BabbleParser.StringContext sc) {
            String text = sc.getText();
            if (text.length() >= 2
                    && text.charAt(0) == '"'
                    && text.charAt(text.length() - 1) == '"') {
                return text.substring(1, text.length() - 1);
            }
        }
        return null;
    }

    static Boolean extractConstBool(ParserRuleContext expr) {
        ParserRuleContext cur = unwrapParens(expr);
        if (cur instanceof BabbleParser.BooleanContext bc) {
            return Boolean.parseBoolean(bc.getText());
        }
        return null;
    }

    static ParserRuleContext unwrapParens(ParserRuleContext ctx) {
        ParserRuleContext cur = ctx;
        while (true) {
            if (cur instanceof BabbleParser.ExpressionContext e
                    && e.getChildCount() == 1
                    && e.getChild(0) instanceof ParserRuleContext inner) {
                cur = inner;
            } else if (cur instanceof BabbleParser.BlockExpressionContext be
                    && be.block().expression().size() == 1) {
                cur = be.block().expression(0);
            } else {
                return cur;
            }
        }
    }

    static OptionalLong staticElementCount(TensorShape shape) {
        if (shape == null || !shape.isFixedRank()) {
            return OptionalLong.empty();
        }
        long prod = 1L;
        for (ShapeItem item : shape.items()) {
            ShapeItem.Axis ax = (ShapeItem.Axis) item;
            OptionalLong c = DimAlgebra.tryConstEval(ax.dim());
            if (c.isEmpty()) return OptionalLong.empty();
            prod *= c.getAsLong();
        }
        return OptionalLong.of(prod);
    }

    static boolean isNumericLiteralExpr(ParserRuleContext ctx) {
        ParserRuleContext cur = unwrapParens(ctx);
        if (cur instanceof BabbleParser.NegateContext neg) {
            cur = unwrapParens(neg.operand);
        }
        return cur instanceof BabbleParser.IntegerContext
                || cur instanceof BabbleParser.LongLiteralContext
                || cur instanceof BabbleParser.Float16LiteralContext
                || cur instanceof BabbleParser.Bfloat16LiteralContext
                || cur instanceof BabbleParser.FloatLiteralContext
                || cur instanceof BabbleParser.DoubleContext;
    }

    static boolean isNumericScalar(Type t) {
        Type u = Type.unrefined(t);
        return u == Type.BYTE
                || u == Type.SHORT
                || u == Type.INT
                || u == Type.LONG
                || u == Type.FLOAT16
                || u == Type.BFLOAT16
                || u == Type.FLOAT
                || u == Type.DOUBLE;
    }

    static TensorShape allOnesShape(TensorShape shape) {
        List<ShapeItem> items = new ArrayList<>(shape.fixedRank());
        for (ShapeItem it : shape.items()) {
            ShapeItem.Axis ax = (ShapeItem.Axis) it;
            items.add(new ShapeItem.Axis(ax.label(), new DimExpr.Const(1)));
        }
        return new TensorShape(items);
    }

    static boolean requireArgCount(
            TypeChecker checker,
            String name,
            List<BabbleParser.CallParameterContext> args,
            int min,
            int max,
            ParserRuleContext ctx) {
        if (args.size() < min || args.size() > max) {
            synthAll(checker, args);
            String expected = min == max ? String.valueOf(min) : min + ".." + max;
            checker.warn(
                    "Wrong number of arguments for tensor."
                            + name
                            + ": expected "
                            + expected
                            + ", got "
                            + args.size(),
                    ctx);
            return false;
        }
        return true;
    }

    static void synthAll(TypeChecker checker, List<BabbleParser.CallParameterContext> args) {
        for (BabbleParser.CallParameterContext a : args) {
            checker.synth(a.expression());
        }
    }
}
