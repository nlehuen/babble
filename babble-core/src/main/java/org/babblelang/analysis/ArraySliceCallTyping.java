package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import java.util.Set;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.SeqCallPlan;
import org.babblelang.analysis.model.SeqCallPlan.OpKind;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.TensorShape.ShapeItem;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.types.DimAlgebra;
import org.babblelang.analysis.types.PureOperatorRules;
import org.babblelang.analysis.types.TensorTypeAlgebra;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstText;
import org.babblelang.ast.AstType;
import org.babblelang.runtime.jvm.Range;

/**
 * Call-site typing, static {@code E0239}/{@code E0240} bounds and shape verification, and {@link
 * SeqCallPlan} construction for N-D {@code array} and strided {@code slice} ({@code BIP108}).
 */
final class ArraySliceCallTyping {
    private static final Set<String> BIP108_ONLY_1D_METHODS =
            Set.of(
                    "rank",
                    "dim",
                    "shape",
                    "isContiguous",
                    "asSliceMut",
                    "sliceAxis",
                    "sliceAxisMut",
                    "select",
                    "selectMut",
                    "transpose",
                    "transposeMut",
                    "permute",
                    "permuteMut",
                    "flattenView",
                    "flattenViewMut",
                    "reshapeView",
                    "reshapeViewMut",
                    "chunks",
                    "withDims");

    private static final Set<String> BIP108_GENERALIZED_1D_METHODS =
            Set.of("slice", "sliceMut", "splitAt", "splitAtMut", "chunksMut");

    private static final Set<String> ALL_SEQ_METHODS =
            Set.of(
                    "rank",
                    "dim",
                    "shape",
                    "size",
                    "isContiguous",
                    "asSlice",
                    "asSliceMut",
                    "at",
                    "get",
                    "set",
                    "slice",
                    "sliceMut",
                    "sliceAxis",
                    "sliceAxisMut",
                    "select",
                    "selectMut",
                    "transpose",
                    "transposeMut",
                    "permute",
                    "permuteMut",
                    "flattenView",
                    "flattenViewMut",
                    "reshapeView",
                    "reshapeViewMut",
                    "splitAt",
                    "splitAtMut",
                    "chunks",
                    "chunksMut",
                    "fill",
                    "copyTo",
                    "copyOf",
                    "toArray",
                    "dot",
                    "scale",
                    "axpy",
                    "gemv",
                    "ger",
                    "gemm",
                    "withDims",
                    "equals",
                    "hashCode",
                    "toString");

    private ArraySliceCallTyping() {}

    /**
     * Resolves {@code array of (T, D0, ...)} in expression position ({@link AstExpr.TypeApply}).
     */
    static Type applyTypesForArray(TypeChecker checker, AstExpr.TypeApply ctx) {
        AstType.TypeArgs ta = ctx.typeArgs();
        ScopeNode scope = checker.scopeOf(ctx);
        if (ta == null || ta.args().size() < 2) {
            return null;
        }
        AstType.TypeArg first = ta.args().getFirst();
        Type elem = TupleTypeAnnotations.resolveTypeArg(checker.annotator, first, scope);
        if (elem == Type.ERROR) {
            return Type.ERROR;
        }
        Capability cap =
                TupleTypeAnnotations.resolveTypeArgCapability(checker.annotator, first, scope);
        SliceTypeAnnotations.checkStoredTypeArg(checker.annotator, elem, first);
        TensorShape shape =
                TensorTypeAnnotations.parseShapeArgs(
                        checker.annotator, ta.args().subList(1, ta.args().size()), scope, ctx);
        if (shape == null) {
            return Type.ERROR;
        }
        return new Type.CoreArray(elem, shape, cap);
    }

    /**
     * Resolves {@code s.reshapeView of (D0, ...) ()} / {@code s.reshapeViewMut of (D0, ...) ()} on
     * {@link Type.Array} or {@link Type.Slice}.
     */
    static Type applySeqMethodTypes(
            TypeChecker checker,
            Type receiver,
            String methodName,
            AstType.TypeArgs ta,
            AstNode site) {
        if (!"reshapeView".equals(methodName) && !"reshapeViewMut".equals(methodName)) {
            return null;
        }
        ScopeNode scope = checker.scopeOf(site);
        TensorShape targetShape =
                TensorTypes.parseMethodShapeArgs(checker.annotator, ta, scope, site);
        if (targetShape == null) {
            return Type.ERROR;
        }
        if (targetShape.isScalar()) {
            checker.warn("reshapeView target shape must have rank >= 1", site);
            return Type.ERROR;
        }
        TensorShape srcShape =
                receiver instanceof Type.Array a ? a.shape() : ((Type.Slice) receiver).shape();
        if (!srcShape.hasDyn()
                && !targetShape.hasDyn()
                && !DimAlgebra.productsEqual(
                        srcShape, targetShape, checker.activeDimConstraints())) {
            checker.warn(
                    "reshapeView element-count mismatch: cannot reshape "
                            + srcShape
                            + " to "
                            + targetShape,
                    site);
            return Type.ERROR;
        }
        return new Type.SeqMethod(receiver, methodName, targetShape);
    }

    /** Member lookup on {@link Type.Array} or {@link Type.Slice} for BIP108 operations. */
    static Type seqMember(Type receiver, String name) {
        boolean isArray = receiver instanceof Type.Array;
        TensorShape shape =
                isArray ? ((Type.Array) receiver).shape() : ((Type.Slice) receiver).shape();
        boolean rank1 = shape.isFixedRank() && shape.fixedRank() == 1;
        if (isArray
                && ("toArray".equals(name)
                        || "dot".equals(name)
                        || "scale".equals(name)
                        || "axpy".equals(name)
                        || "gemv".equals(name)
                        || "ger".equals(name)
                        || "gemm".equals(name))) {
            return null;
        }
        if (!isArray && "copyOf".equals(name)) {
            return null;
        }
        if (!isArray
                && ("gemv".equals(name) || "ger".equals(name) || "gemm".equals(name))
                && isBlasFloatOrDouble(elemOf(receiver))) {
            return new Type.SeqMethod(receiver, name, null);
        }
        if (rank1) {
            if (BIP108_ONLY_1D_METHODS.contains(name)
                    || BIP108_GENERALIZED_1D_METHODS.contains(name)) {
                return new Type.SeqMethod(receiver, name, null);
            }
            return null;
        }
        // Rank >= 2 or dynamic-rank array/slice
        if ("dot".equals(name) && (shape.isFixedRank() || !isBlasFloatOrDouble(elemOf(receiver)))) {
            return null; // dot is 1-D float/double slice only
        }
        if (("gemv".equals(name) || "ger".equals(name) || "gemm".equals(name))
                && !isBlasFloatOrDouble(elemOf(receiver))) {
            return null;
        }
        if (("scale".equals(name) || "axpy".equals(name))
                && !isBlasFloatOrDouble(elemOf(receiver))) {
            return null;
        }
        if ("equals".equals(name)) {
            return new FunctionType(
                    List.of(new CallableParam("other", Type.NULLABLE_ANY, false)),
                    Type.BOOL,
                    TensorTypes.PURE_NOTHROW);
        }
        if ("hashCode".equals(name)) {
            return new FunctionType(List.of(), Type.INT, TensorTypes.PURE_NOTHROW);
        }
        if ("toString".equals(name)) {
            return new FunctionType(List.of(), Type.STRING, TensorTypes.PURE_NOTHROW);
        }
        if (ALL_SEQ_METHODS.contains(name)) {
            return new Type.SeqMethod(receiver, name, null);
        }
        return null;
    }

    /** Member lookup on applied {@code array of (T, D0, ...)}. */
    static Type coreArrayMember(Type.CoreArray ca, String name) {
        if ("of".equals(name)) {
            return new Type.ArrayOfFactory(ca.element(), ca.shape(), ca.elementCapability());
        }
        if ("rows".equals(name) && ca.shape().isFixedRank() && ca.shape().fixedRank() == 1) {
            return new Type.SeqMethod(ca, "rows", null);
        }
        return null;
    }

    // ---------------------------------------------------------------- Factory calls

    /** Calls {@code (array of (T, D0, ...))(...)} constructor. */
    static Type callCoreArray(
            TypeChecker checker, Type.CoreArray ca, AstExpr.Call ctx, Type expected) {
        Type elem = ca.element();
        Capability cap = ca.elementCapability();
        TensorShape shape = ca.shape();
        if (CollectionCallChecker.dependsOnTypeVar(elem)) {
            TensorCallTyping.synthAll(checker, ctx.args());
            checker.warn("Generic array creation: " + new Type.Array(elem, shape, cap), ctx);
            return Type.ERROR;
        }
        List<AstExpr.CallArg> args = ctx.args();
        boolean allAxesStatic = shape.isFixedRank() && !shape.hasDyn();
        if (!allAxesStatic) {
            // Shape has dyn axes (e.g. array of (float, dyn, 4)(rows, 4)): require rank dim args
            return callDimsAndInitFactory(checker, elem, cap, shape, args, ctx);
        }
        int rank = shape.fixedRank();
        if (args.isEmpty()) {
            if (!PureOperatorRules.hasDefaultElement(elem)) {
                reportNoDefaultElement(checker, elem, shape, cap, ctx);
                return Type.ERROR;
            }
            checker.walk.seqPlans.put(
                    ctx, SeqCallPlan.factory(OpKind.FACTORY_STATIC_SHAPE, elem, shape));
            return new Type.Array(elem, shape, cap);
        }
        if (args.size() == 1) {
            AstExpr.CallArg arg0 = args.getFirst();
            if ("init".equals(arg0.label())) {
                Type initT = checker.check(arg0.value(), elem);
                checker.subsumes(arg0.value(), initT, elem);
                checker.walk.seqPlans.put(
                        ctx, SeqCallPlan.factory(OpKind.FACTORY_STATIC_SHAPE, elem, shape));
                return new Type.Array(elem, shape, cap);
            }
            if (arg0.label() == null) {
                Type fnExpected = buildIndexCallbackType(rank, elem);
                Type fnActual = checker.check(arg0.value(), fnExpected);
                if (fnActual instanceof FunctionType) {
                    checker.subsumes(arg0.value(), fnActual, fnExpected);
                    checker.walk.seqPlans.put(
                            ctx, SeqCallPlan.factory(OpKind.FACTORY_INIT_FN, elem, shape));
                    return new Type.Array(elem, shape, cap);
                }
            }
        }
        TensorCallTyping.synthAll(checker, args);
        checker.warn(
                "Static-shaped "
                        + ca
                        + " constructor accepts (), (init: v), or a "
                        + rank
                        + "-index callback",
                ctx);
        return Type.ERROR;
    }

    /**
     * Calls multi-dimensional {@code (array of T)(d0, d1, ..., [init: v | fn])} when {@code (array
     * of T)} receives {@code >= 2} dimension arguments (or 1 dimension + multi-arg callback).
     */
    static Type callMultiDimArrayFactory(
            TypeChecker checker,
            Type explicitElem,
            Capability elemCap,
            AstExpr.Call ctx,
            Type expected) {
        List<AstExpr.CallArg> args = ctx.args();
        Capability cap = elemCap != null ? elemCap : Capability.CONST_SHARED;
        return callDimsAndInitFactory(checker, explicitElem, cap, null, args, ctx);
    }

    private static Type callDimsAndInitFactory(
            TypeChecker checker,
            Type explicitElem,
            Capability cap,
            TensorShape declaredShape,
            List<AstExpr.CallArg> args,
            AstExpr.Call ctx) {
        if (args.isEmpty()) {
            checker.warn("Missing parameter: size", ctx);
            return Type.ERROR;
        }
        AstExpr.CallArg last = args.getLast();
        boolean hasInitValue = "init".equals(last.label());
        boolean hasCallback = false;
        int dimCount = args.size();
        if (hasInitValue) {
            dimCount = args.size() - 1;
        } else if (args.size() >= 2 && last.label() == null) {
            AstExpr lastExpr = CallableTyper.unwrapSingleExprBlocks(last.value());
            if (lastExpr instanceof AstExpr.Fn) {
                hasCallback = true;
                dimCount = args.size() - 1;
            } else {
                // Probe type: if not integral, treat as callback
                Type probe = checker.synth(last.value());
                if (probe instanceof FunctionType || probe instanceof Type.Overloaded) {
                    hasCallback = true;
                    dimCount = args.size() - 1;
                } else if (!Type.isIntegralScalar(probe) && probe != Type.ERROR) {
                    hasCallback = true;
                    dimCount = args.size() - 1;
                }
            }
        }
        if (dimCount <= 0) {
            TensorCallTyping.synthAll(checker, args);
            checker.warn("Missing parameter: size", ctx);
            return Type.ERROR;
        }
        if (declaredShape != null
                && declaredShape.isFixedRank()
                && dimCount != declaredShape.fixedRank()) {
            TensorCallTyping.synthAll(checker, args);
            checker.warn(
                    "Array rank mismatch: expected "
                            + declaredShape.fixedRank()
                            + " dimension argument(s) for "
                            + declaredShape
                            + ", got "
                            + dimCount,
                    ctx);
            return Type.ERROR;
        }
        List<ShapeItem> items = new ArrayList<>(dimCount);
        for (int i = 0; i < dimCount; i++) {
            AstExpr.CallArg da = args.get(i);
            if (da.label() != null || da.spread()) {
                TensorCallTyping.synthAll(checker, args);
                checker.warn(
                        da.label() != null
                                ? "No such parameter: " + da.label()
                                : "Spread not allowed in array dimensions",
                        da);
                return Type.ERROR;
            }
            Type dt =
                    checker.walk.types.containsKey(da.value())
                            ? checker.walk.types.get(da.value())
                            : checker.check(da.value(), Type.INT);
            checker.subsumes(da.value(), dt, Type.INT);
            DimExpr dim = extractSeqDim(checker, da.value());
            String label = null;
            if (declaredShape != null && declaredShape.isFixedRank()) {
                ShapeItem.Axis declAx = (ShapeItem.Axis) declaredShape.items().get(i);
                label = declAx.label();
                if (!(declAx.dim() instanceof DimExpr.Dyn)) {
                    if (!(dim instanceof DimExpr.Dyn)
                            && !DimAlgebra.areEquivalent(
                                    dim, declAx.dim(), checker.activeDimConstraints())) {
                        checker.warn(
                                "Array shape mismatch: axis "
                                        + i
                                        + " expected "
                                        + declAx.dim()
                                        + ", got "
                                        + dim,
                                da.value());
                        return Type.ERROR;
                    }
                    dim = declAx.dim();
                }
            }
            items.add(new ShapeItem.Axis(label, dim));
        }
        TensorShape outShape = new TensorShape(items);
        Type elem = explicitElem;
        if (hasInitValue) {
            Type initT = checker.check(last.value(), explicitElem);
            if (elem == null) {
                elem = Type.unrefined(initT);
            } else {
                checker.subsumes(last.value(), initT, elem);
            }
        } else if (hasCallback) {
            Type fnHint =
                    buildIndexCallbackType(dimCount, explicitElem != null ? explicitElem : null);
            Type fnT =
                    checker.walk.types.containsKey(last.value())
                            ? checker.walk.types.get(last.value())
                            : checker.check(last.value(), fnHint);
            if (!(fnT instanceof FunctionType fn)) {
                if (fnT != Type.ERROR) {
                    checker.warn("Expected index initializer function, got " + fnT, last.value());
                }
                return Type.ERROR;
            }
            if (elem == null) {
                elem = Type.unrefined(fn.result());
            }
            Type expectedFn = buildIndexCallbackType(dimCount, elem);
            checker.subsumes(last.value(), fnT, expectedFn);
        } else {
            if (elem == null) {
                checker.warn("Missing type: cannot infer type arguments for array", ctx);
                return Type.ERROR;
            }
            if (!PureOperatorRules.hasDefaultElement(elem)) {
                reportNoDefaultElement(checker, elem, outShape, cap, ctx);
                return Type.ERROR;
            }
        }
        if (elem == null || Type.isUnresolved(elem)) {
            checker.warn("Missing type: cannot infer type arguments for array", ctx);
            return Type.ERROR;
        }
        if (CollectionCallChecker.dependsOnTypeVar(elem)) {
            checker.warn("Generic array creation: " + new Type.Array(elem, outShape, cap), ctx);
            return Type.ERROR;
        }
        OpKind kind =
                hasCallback
                        ? OpKind.FACTORY_INIT_FN
                        : (hasInitValue ? OpKind.FACTORY_DIMS_INIT : OpKind.FACTORY_DIMS);
        checker.walk.seqPlans.put(ctx, SeqCallPlan.factory(kind, elem, outShape));
        return new Type.Array(elem, outShape, cap);
    }

    /** Calls shaped {@code (array of (T, D0, ...)).of(e0, ..., e_{P-1})}. */
    static Type callShapedArrayOf(
            TypeChecker checker, Type.ArrayOfFactory factory, AstExpr.Call ctx) {
        List<AstExpr.CallArg> args = ctx.args();
        Type elem = factory.element();
        TensorShape shape = factory.shape();
        Capability cap = factory.elementCapability();
        if (CollectionCallChecker.dependsOnTypeVar(elem)) {
            TensorCallTyping.synthAll(checker, args);
            checker.warn("Generic array creation: " + new Type.Array(elem, shape, cap), ctx);
            return Type.ERROR;
        }
        for (AstExpr.CallArg arg : args) {
            if (arg.label() != null || arg.spread()) {
                TensorCallTyping.synthAll(checker, args);
                checker.warn(
                        arg.label() != null
                                ? "No such parameter: " + arg.label()
                                : "Spread not allowed in shaped array.of",
                        arg);
                return Type.ERROR;
            }
            Type at = checker.check(arg.value(), elem);
            checker.subsumes(arg.value(), at, elem);
        }
        OptionalLong staticCount = TensorCallTyping.staticElementCount(shape);
        if (staticCount.isEmpty()) {
            checker.warn(
                    "Array shape mismatch: shaped .of(...) requires static axis extents, got "
                            + shape,
                    ctx);
            return Type.ERROR;
        }
        if (staticCount.getAsLong() != args.size()) {
            checker.warn(
                    "Array shape mismatch: shape "
                            + shape
                            + " requires "
                            + staticCount.getAsLong()
                            + " elements, got "
                            + args.size(),
                    ctx);
            return Type.ERROR;
        }
        checker.walk.seqPlans.put(ctx, SeqCallPlan.factory(OpKind.FACTORY_SHAPED_OF, elem, shape));
        return new Type.Array(elem, shape, cap);
    }

    /** Calls {@code array.rows(r0, r1, ...)} or {@code (array of T).rows(r0, r1, ...)}. */
    static Type callArrayRows(
            TypeChecker checker,
            Type explicitElem,
            Capability explicitCap,
            List<AstExpr.CallArg> args,
            AstExpr.Call ctx,
            Type expected) {
        if (args.isEmpty()) {
            checker.warn("array.rows requires at least one row argument", ctx);
            return Type.ERROR;
        }
        Type expectedElem = explicitElem;
        if (expectedElem == null
                && expected != null
                && Type.withoutNull(expected) instanceof Type.Array expArr) {
            expectedElem = expArr.element();
        }
        Type rowHint =
                expectedElem != null
                        ? Type.union(new Type.Array(expectedElem), new Type.Slice(expectedElem))
                        : null;
        List<TensorShape> rowShapes = new ArrayList<>(args.size());
        Type joinedElem = explicitElem;
        Capability cap = explicitCap != null ? explicitCap : Capability.CONST_SHARED;
        for (int i = 0; i < args.size(); i++) {
            AstExpr.CallArg a = args.get(i);
            if (a.label() != null || a.spread()) {
                TensorCallTyping.synthAll(checker, args);
                checker.warn("Positional row arguments required in array.rows", a);
                return Type.ERROR;
            }
            Type rt = checker.check(a.value(), rowHint);
            Type rElem;
            TensorShape rShape;
            if (rt instanceof Type.Array ra) {
                rElem = ra.element();
                rShape = ra.shape();
            } else if (rt instanceof Type.Slice rs) {
                rElem = rs.element();
                rShape = rs.shape();
            } else {
                if (rt != Type.ERROR) {
                    checker.warn(
                            "array.rows arguments must be array or slice rows, got " + rt,
                            a.value());
                }
                return Type.ERROR;
            }
            if (explicitElem != null) {
                checker.subsumes(a.value(), rElem, explicitElem);
            } else if (joinedElem == null) {
                joinedElem = Type.unrefined(rElem);
            } else {
                joinedElem = checker.algebra.join(joinedElem, Type.unrefined(rElem));
                if (joinedElem == null) {
                    checker.warn("Incompatible row element types in array.rows", a.value());
                    return Type.ERROR;
                }
            }
            rowShapes.add(rShape);
        }
        if (joinedElem == null || Type.isUnresolved(joinedElem)) {
            checker.warn("Missing type: cannot infer element type for array.rows", ctx);
            return Type.ERROR;
        }
        if (CollectionCallChecker.dependsOnTypeVar(joinedElem)) {
            checker.warn("Generic array creation: array of " + joinedElem, ctx);
            return Type.ERROR;
        }
        TensorShape innerShape = rowShapes.getFirst();
        for (int i = 1; i < rowShapes.size(); i++) {
            TensorShape next = rowShapes.get(i);
            if (TensorTypeAlgebra.areSeqShapesDisjoint(innerShape, next)) {
                checker.warn(
                        "Array shape mismatch: ragged row shapes "
                                + innerShape
                                + " and "
                                + next
                                + " in array.rows",
                        args.get(i).value());
                return Type.ERROR;
            }
            innerShape =
                    TensorTypeAlgebra.joinSeqShapes(
                            innerShape, next, checker.activeDimConstraints());
        }
        List<ShapeItem> outItems = new ArrayList<>(1 + innerShape.items().size());
        outItems.add(new ShapeItem.Axis(null, new DimExpr.Const(args.size())));
        outItems.addAll(innerShape.items());
        TensorShape outShape = new TensorShape(outItems);
        checker.walk.seqPlans.put(
                ctx, SeqCallPlan.factory(OpKind.FACTORY_ROWS, joinedElem, outShape));
        return new Type.Array(joinedElem, outShape, cap);
    }

    // ---------------------------------------------------------------- Instance & static method
    // dispatch

    static Type call(TypeChecker checker, Type.SeqMethod sm, AstExpr.Call ctx, Type expected) {
        Type recv = sm.receiver();
        List<AstExpr.CallArg> args = ctx.args();
        if (recv instanceof Type.CoreCollection cc && "array".equals(cc.kind())) {
            if ("rows".equals(sm.name())) {
                Type explicitElem =
                        cc.typeArguments().isEmpty() ? null : cc.typeArguments().getFirst();
                Capability explicitCap =
                        cc.typeArgCapabilities().isEmpty()
                                ? null
                                : cc.typeArgCapabilities().getFirst();
                return callArrayRows(checker, explicitElem, explicitCap, args, ctx, expected);
            }
        }
        if (recv instanceof Type.CoreArray ca && "rows".equals(sm.name())) {
            return callArrayRows(
                    checker, ca.element(), ca.elementCapability(), args, ctx, expected);
        }
        boolean isArray = recv instanceof Type.Array;
        Type elem = elemOf(recv);
        Capability elemCap = elemCapOf(recv);
        TensorShape shape = shapeOf(recv);
        String name = sm.name();
        if ("reshapeView".equals(name) || "reshapeViewMut".equals(name)) {
            boolean mut = "reshapeViewMut".equals(name);
            if (!requirePositionalArgs(checker, name, args, 0, 0, ctx)) {
                return Type.ERROR;
            }
            TensorShape target = sm.explicitShape();
            if (target == null) {
                checker.warn(
                        name + " requires explicit target shape: x." + name + " of (...) ()", ctx);
                return Type.ERROR;
            }
            checker.walk.seqPlans.put(
                    ctx,
                    new SeqCallPlan(
                            mut ? OpKind.VIEW_RESHAPE_MUT : OpKind.VIEW_RESHAPE,
                            elem,
                            target,
                            null,
                            null,
                            true,
                            false,
                            mut,
                            false));
            return new Type.Slice(elem, target, viewElemCap(elemCap, mut));
        }
        return switch (name) {
            case "rank" -> {
                if (!requirePositionalArgs(checker, name, args, 0, 0, ctx)) yield Type.ERROR;
                checker.walk.seqPlans.put(ctx, metaPlan(OpKind.META_RANK, elem, shape, null));
                yield shape.isFixedRank()
                        ? Type.bounded(Type.INT, IntBounds.exact(shape.fixedRank()))
                        : Type.bounded(Type.INT, IntBounds.POSITIVE_INT);
            }
            case "size" -> {
                if (!requirePositionalArgs(checker, name, args, 0, 0, ctx)) yield Type.ERROR;
                checker.walk.seqPlans.put(ctx, metaPlan(OpKind.META_SIZE, elem, shape, null));
                OptionalLong prod = TensorCallTyping.staticElementCount(shape);
                yield prod.isPresent()
                        ? Type.bounded(Type.INT, IntBounds.exact(prod.getAsLong()))
                        : Type.NONNEG_INT;
            }
            case "shape" -> {
                if (!requirePositionalArgs(checker, name, args, 0, 0, ctx)) yield Type.ERROR;
                TensorShape resShape =
                        shape.isFixedRank()
                                ? new TensorShape(
                                        List.of(
                                                new ShapeItem.Axis(
                                                        null,
                                                        new DimExpr.Const(shape.fixedRank()))))
                                : TensorShape.DYN_1D;
                checker.walk.seqPlans.put(ctx, metaPlan(OpKind.META_SHAPE, elem, resShape, null));
                yield new Type.Array(Type.INT, resShape);
            }
            case "isContiguous" -> {
                if (!requirePositionalArgs(checker, name, args, 0, 0, ctx)) yield Type.ERROR;
                checker.walk.seqPlans.put(
                        ctx, metaPlan(OpKind.META_IS_CONTIGUOUS, elem, shape, null));
                yield Type.BOOL;
            }
            case "dim" -> {
                if (!requirePositionalArgs(checker, name, args, 1, 1, ctx)) yield Type.ERROR;
                Integer ax = resolveSeqAxis(checker, args.getFirst().value(), shape);
                if (ax == null) yield Type.ERROR;
                checker.walk.seqPlans.put(
                        ctx,
                        metaPlan(
                                OpKind.META_DIM,
                                elem,
                                shape,
                                ArraySliceViewAndBlasTyping.staticAxes(shape, ax)));
                if (shape.isFixedRank() && ax >= 0) {
                    DimExpr d = ((ShapeItem.Axis) shape.items().get(ax)).dim();
                    OptionalLong c = DimAlgebra.tryConstEval(d);
                    if (c.isPresent()) {
                        yield Type.bounded(Type.INT, IntBounds.exact(c.getAsLong()));
                    }
                }
                yield Type.NONNEG_INT;
            }
            case "asSlice", "asSliceMut" -> {
                boolean mut = "asSliceMut".equals(name);
                if (!requirePositionalArgs(checker, name, args, 0, 0, ctx)) yield Type.ERROR;
                checker.walk.seqPlans.put(
                        ctx,
                        new SeqCallPlan(
                                mut ? OpKind.VIEW_AS_SLICE_MUT : OpKind.VIEW_AS_SLICE,
                                elem,
                                shape,
                                null,
                                null,
                                true,
                                false,
                                mut,
                                true));
                yield new Type.Slice(elem, shape, viewElemCap(elemCap, mut));
            }
            case "at", "get" -> callAtOrGet(checker, isArray, elem, shape, name, args, ctx);
            case "set" -> callSet(checker, isArray, elem, shape, args, ctx);
            case "slice", "sliceMut" ->
                    callSlice(
                            checker,
                            isArray,
                            elem,
                            elemCap,
                            shape,
                            "sliceMut".equals(name),
                            args,
                            ctx);
            case "sliceAxis", "sliceAxisMut" ->
                    ArraySliceViewAndBlasTyping.callSliceAxis(
                            checker, elem, elemCap, shape, "sliceAxisMut".equals(name), args, ctx);
            case "select", "selectMut" ->
                    ArraySliceViewAndBlasTyping.callSelect(
                            checker,
                            isArray,
                            elem,
                            elemCap,
                            shape,
                            "selectMut".equals(name),
                            args,
                            ctx);
            case "transpose", "transposeMut" ->
                    ArraySliceViewAndBlasTyping.callTranspose(
                            checker, elem, elemCap, shape, "transposeMut".equals(name), args, ctx);
            case "permute", "permuteMut" ->
                    ArraySliceViewAndBlasTyping.callPermute(
                            checker, elem, elemCap, shape, "permuteMut".equals(name), args, ctx);
            case "flattenView", "flattenViewMut" ->
                    ArraySliceViewAndBlasTyping.callFlattenView(
                            checker,
                            elem,
                            elemCap,
                            shape,
                            "flattenViewMut".equals(name),
                            args,
                            ctx);
            case "splitAt", "splitAtMut" ->
                    ArraySliceViewAndBlasTyping.callSplitAt(
                            checker,
                            recv,
                            elem,
                            elemCap,
                            shape,
                            "splitAtMut".equals(name),
                            args,
                            ctx);
            case "chunks", "chunksMut" ->
                    ArraySliceViewAndBlasTyping.callChunks(
                            checker,
                            recv,
                            elem,
                            elemCap,
                            shape,
                            "chunksMut".equals(name),
                            args,
                            ctx);
            case "fill" -> {
                if (!requirePositionalArgs(checker, name, args, 1, 1, ctx)) yield Type.ERROR;
                Type vt = checker.check(args.getFirst().value(), elem);
                checker.subsumes(args.getFirst().value(), vt, elem);
                checker.walk.seqPlans.put(
                        ctx,
                        new SeqCallPlan(
                                OpKind.OP_FILL, elem, shape, null, null, false, true, false, true));
                yield Type.NULL;
            }
            case "copyOf" -> {
                if (!requirePositionalArgs(checker, name, args, 0, 1, ctx)) yield Type.ERROR;
                if (args.size() == 1) {
                    checker.warn(
                            "1-arg copyOf(newLength) is only supported on 1-D arrays; use 0-arg"
                                    + " copyOf() on N-D arrays",
                            ctx);
                    yield Type.ERROR;
                }
                checker.walk.seqPlans.put(
                        ctx,
                        new SeqCallPlan(
                                OpKind.OP_COPY_OF,
                                elem,
                                shape,
                                null,
                                null,
                                false,
                                false,
                                false,
                                true));
                yield new Type.Array(elem, shape, elemCap);
            }
            case "toArray" -> {
                if (!requirePositionalArgs(checker, name, args, 0, 0, ctx)) yield Type.ERROR;
                checker.walk.seqPlans.put(
                        ctx,
                        new SeqCallPlan(
                                OpKind.OP_TO_ARRAY,
                                elem,
                                shape,
                                null,
                                null,
                                false,
                                false,
                                false,
                                true));
                yield new Type.Array(elem, shape, storedCapFromView(elemCap));
            }
            case "copyTo" ->
                    ArraySliceViewAndBlasTyping.callCopyTo(
                            checker, elem, elemCap, shape, args, ctx);
            case "dot" -> ArraySliceViewAndBlasTyping.callBlasDot(checker, elem, shape, args, ctx);
            case "scale" ->
                    ArraySliceViewAndBlasTyping.callBlasScale(checker, elem, shape, args, ctx);
            case "axpy" ->
                    ArraySliceViewAndBlasTyping.callBlasAxpy(checker, elem, shape, args, ctx);
            case "gemv" ->
                    ArraySliceViewAndBlasTyping.callBlasGemv(checker, elem, shape, args, ctx);
            case "ger" -> ArraySliceViewAndBlasTyping.callBlasGer(checker, elem, shape, args, ctx);
            case "gemm" ->
                    ArraySliceViewAndBlasTyping.callBlasGemm(checker, elem, shape, args, ctx);
            case "withDims" ->
                    ArraySliceViewAndBlasTyping.callWithDims(checker, recv, args, ctx, expected);
            default -> {
                TensorCallTyping.synthAll(checker, args);
                checker.warn("No such name in " + recv + ": " + name, ctx);
                yield Type.ERROR;
            }
        };
    }

    // ---------------------------------------------------------------- Indexing & Views

    static Type crossSectionElementType(Type elem, Capability elemCap, TensorShape shape) {
        if (shape.isFixedRank()) {
            if (shape.fixedRank() == 1) {
                return elem;
            }
            TensorShape sub = new TensorShape(shape.items().subList(1, shape.items().size()));
            return new Type.Slice(elem, sub, viewElemCap(elemCap, false));
        }
        if (!shape.items().isEmpty() && shape.items().getFirst() instanceof ShapeItem.Axis) {
            TensorShape sub = new TensorShape(shape.items().subList(1, shape.items().size()));
            if (!sub.isScalar()) {
                return new Type.Slice(elem, sub, viewElemCap(elemCap, false));
            }
        }
        return Type.ANY;
    }

    private static Type callAtOrGet(
            TypeChecker checker,
            boolean isArray,
            Type elem,
            TensorShape shape,
            String name,
            List<AstExpr.CallArg> args,
            AstExpr.Call ctx) {
        String label = isArray ? "Array" : "Slice";
        if (args.isEmpty()) {
            checker.warn(name + "() requires at least 1 index argument", ctx);
            return Type.ERROR;
        }
        boolean allInBounds = shape.isFixedRank();
        for (int i = 0; i < args.size(); i++) {
            AstExpr.CallArg a = args.get(i);
            if (a.label() != null || a.spread()) {
                TensorCallTyping.synthAll(checker, args);
                checker.warn("Positional index arguments required in " + name, a);
                return Type.ERROR;
            }
            Type it = checker.check(a.value(), Type.INT);
            checker.subsumes(a.value(), it, Type.INT);
            if (!checkStaticAxisIndex(checker, label, shape, i, a.value(), it)) {
                allInBounds = false;
            }
        }
        if (shape.isFixedRank() && args.size() != shape.fixedRank()) {
            checker.warn(
                    label
                            + " rank mismatch: ."
                            + name
                            + "() expects "
                            + shape.fixedRank()
                            + " index argument(s) for "
                            + shape
                            + ", got "
                            + args.size(),
                    ctx);
            return Type.ERROR;
        }
        checker.walk.seqPlans.put(
                ctx,
                new SeqCallPlan(
                        OpKind.OP_AT, elem, shape, null, null, false, false, false, allInBounds));
        return elem;
    }

    private static Type callSet(
            TypeChecker checker,
            boolean isArray,
            Type elem,
            TensorShape shape,
            List<AstExpr.CallArg> args,
            AstExpr.Call ctx) {
        String label = isArray ? "Array" : "Slice";
        if (args.size() < 2) {
            TensorCallTyping.synthAll(checker, args);
            checker.warn("set() requires at least 1 index and 1 value argument", ctx);
            return Type.ERROR;
        }
        int idxCount = args.size() - 1;
        boolean allInBounds = shape.isFixedRank();
        for (int i = 0; i < idxCount; i++) {
            AstExpr.CallArg a = args.get(i);
            if (a.label() != null || a.spread()) {
                TensorCallTyping.synthAll(checker, args);
                checker.warn("Positional arguments required in set()", a);
                return Type.ERROR;
            }
            Type it = checker.check(a.value(), Type.INT);
            checker.subsumes(a.value(), it, Type.INT);
            if (!checkStaticAxisIndex(checker, label, shape, i, a.value(), it)) {
                allInBounds = false;
            }
        }
        AstExpr.CallArg valArg = args.getLast();
        if (valArg.label() != null || valArg.spread()) {
            checker.synth(valArg.value());
            checker.warn("Positional arguments required in set()", valArg);
            return Type.ERROR;
        }
        Type vt = checker.check(valArg.value(), elem);
        checker.subsumes(valArg.value(), vt, elem);
        if (shape.isFixedRank() && idxCount != shape.fixedRank()) {
            checker.warn(
                    label
                            + " rank mismatch: .set() expects "
                            + shape.fixedRank()
                            + " index argument(s) for "
                            + shape
                            + ", got "
                            + idxCount,
                    ctx);
            return Type.ERROR;
        }
        checker.walk.seqPlans.put(
                ctx,
                new SeqCallPlan(
                        OpKind.OP_SET, elem, shape, null, null, false, true, false, allInBounds));
        return Type.NULL;
    }

    /** Validates multi-index `.at(i0, ...) = v` L-value indices and static `E0239` bounds. */
    static boolean checkIndexedLValue(
            TypeChecker checker,
            boolean isArray,
            TensorShape shape,
            List<AstExpr> indices,
            AstNode errorSite) {
        String label = isArray ? "Array" : "Slice";
        for (int i = 0; i < indices.size(); i++) {
            AstExpr idx = indices.get(i);
            Type it = checker.check(idx, Type.INT);
            checker.subsumes(idx, it, Type.INT);
            checkStaticAxisIndex(checker, label, shape, i, idx, it);
        }
        if (shape.isFixedRank() && indices.size() != shape.fixedRank()) {
            checker.warn(
                    label
                            + " rank mismatch: .at() expects "
                            + shape.fixedRank()
                            + " index argument(s) for "
                            + shape
                            + ", got "
                            + indices.size(),
                    errorSite);
            return false;
        }
        return true;
    }

    static boolean checkStaticAxisIndex(
            TypeChecker checker,
            String ownerLabel,
            TensorShape shape,
            int axis,
            AstExpr indexExpr,
            Type indexType) {
        if (indexType == Type.ERROR
                || !shape.isFixedRank()
                || axis < 0
                || axis >= shape.fixedRank()) {
            return false;
        }
        DimExpr axisDim = ((ShapeItem.Axis) shape.items().get(axis)).dim();
        if (axisDim instanceof DimExpr.Dyn) {
            return false;
        }
        OptionalLong constIdx = TensorCallTyping.extractConstInt(indexExpr);
        IntBounds bounds = Type.effectiveIntBounds(indexType);
        if (constIdx.isPresent() && constIdx.getAsLong() < 0) {
            checker.warn(
                    ownerLabel
                            + " index out of bounds: negative index "
                            + constIdx.getAsLong()
                            + " on axis "
                            + axis,
                    indexExpr);
            return false;
        }
        if (bounds != null && bounds.max() < 0) {
            checker.warn(
                    ownerLabel
                            + " index out of bounds: negative index "
                            + bounds
                            + " on axis "
                            + axis,
                    indexExpr);
            return false;
        }
        OptionalLong extOpt = DimAlgebra.tryConstEval(axisDim);
        if (extOpt.isPresent()) {
            long ext = extOpt.getAsLong();
            if (constIdx.isPresent() && constIdx.getAsLong() >= ext) {
                checker.warn(
                        ownerLabel
                                + " index out of bounds: index "
                                + constIdx.getAsLong()
                                + " on axis "
                                + axis
                                + " of extent "
                                + ext,
                        indexExpr);
                return false;
            }
            if (bounds != null && bounds.min() >= ext) {
                checker.warn(
                        ownerLabel
                                + " index out of bounds: index "
                                + bounds
                                + " on axis "
                                + axis
                                + " of extent "
                                + ext,
                        indexExpr);
                return false;
            }
            return ext > 0L
                    && ((constIdx.isPresent() && constIdx.getAsLong() >= 0L)
                            || (bounds != null && bounds.min() >= 0L && bounds.max() < ext));
        }
        return false;
    }

    /**
     * Multi-axis {@code .slice(s0, ...)} / {@code .sliceMut(s0, ...)} supporting {@code _}, {@code
     * range of int}, and rank-reducing {@code int} selectors.
     */
    private static Type callSlice(
            TypeChecker checker,
            boolean isArray,
            Type elem,
            Capability elemCap,
            TensorShape shape,
            boolean mut,
            List<AstExpr.CallArg> args,
            AstExpr.Call ctx) {
        String name = mut ? "sliceMut" : "slice";
        if (args.isEmpty()) {
            checker.warn(name + "() requires at least 1 selector argument", ctx);
            return Type.ERROR;
        }
        for (AstExpr.CallArg a : args) {
            if (a.label() != null || a.spread()) {
                TensorCallTyping.synthAll(checker, args);
                checker.warn("Positional selector arguments required in " + name, a);
                return Type.ERROR;
            }
        }

        if (shape.isFixedRank() && args.size() != shape.fixedRank()) {
            for (AstExpr.CallArg a : args) {
                if (!isUnderscoreWildcard(checker, a.value())) {
                    typeSelectorArg(checker, a.value(), shape, -1, true);
                } else {
                    checker.walk.types.put(a.value(), Type.NULL);
                }
            }
            checker.warn(
                    (isArray ? "Array" : "Slice")
                            + " rank mismatch: ."
                            + name
                            + "() expects "
                            + shape.fixedRank()
                            + " selector(s) for "
                            + shape
                            + ", got "
                            + args.size()
                            + (shape.fixedRank() == 1 && args.size() == 2
                                    ? " (write a range: ." + name + "(start..<end))"
                                    : ""),
                    ctx);
            return Type.ERROR;
        }

        for (AstExpr.CallArg a : args) {
            if (isUnderscoreWildcard(checker, a.value())) {
                checker.walk.types.put(a.value(), Type.NULL);
            }
        }
        byte[] kinds = new byte[args.size()];
        List<ShapeItem> outItems = new ArrayList<>(args.size());
        int keptAxes = 0;
        for (int i = 0; i < args.size(); i++) {
            AstExpr sel = args.get(i).value();
            if (isUnderscoreWildcard(checker, sel)) {
                checker.walk.types.put(sel, Type.NULL);
                kinds[i] = SeqCallPlan.SEL_ALL;
                keptAxes++;
                if (shape.isFixedRank()) {
                    outItems.add(shape.items().get(i));
                }
                continue;
            }
            SelectorResult sr = typeSelectorArg(checker, sel, shape, i, true);
            if (sr == null) {
                return Type.ERROR;
            }
            kinds[i] = sr.kind;
            if (sr.kind == SeqCallPlan.SEL_RANGE) {
                keptAxes++;
                if (shape.isFixedRank()) {
                    ShapeItem.Axis orig = (ShapeItem.Axis) shape.items().get(i);
                    outItems.add(new ShapeItem.Axis(orig.label(), sr.outDim));
                }
            } else {
                checkStaticAxisIndex(
                        checker, isArray ? "Array" : "Slice", shape, i, sel, sr.selType);
            }
        }
        if (keptAxes == 0) {
            checker.warn(
                    "Slice rank mismatch: all-index ."
                            + name
                            + "() reduces all axes to a scalar; use .at(...) instead",
                    ctx);
            return Type.ERROR;
        }
        TensorShape outShape =
                shape.isFixedRank() ? new TensorShape(outItems) : TensorShape.DYN_RANK;
        checker.walk.seqPlans.put(
                ctx,
                new SeqCallPlan(
                        mut ? OpKind.VIEW_SLICE_MUT : OpKind.VIEW_SLICE,
                        elem,
                        outShape,
                        null,
                        kinds,
                        true,
                        false,
                        mut,
                        false));
        return new Type.Slice(elem, outShape, viewElemCap(elemCap, mut));
    }

    record SelectorResult(byte kind, DimExpr outDim, Type selType) {}

    static boolean isUnderscoreWildcard(TypeChecker checker, AstExpr expr) {
        if (expr instanceof AstExpr.Ident id && "_".equals(id.name())) {
            ScopeNode scope = checker.facts.occurrenceScopes.get(id);
            return scope == null || TypeChecker.resolveName(id, "_", scope) == null;
        }
        return false;
    }

    /** Types a single slice selector (`range of int` or `int`), validating static range bounds. */
    static SelectorResult typeSelectorArg(
            TypeChecker checker, AstExpr sel, TensorShape shape, int axis, boolean allowIntIndex) {
        AstExpr unwrapped = CallableTyper.unwrapSingleExprBlocks(sel);
        if (isReversedCall(unwrapped)) {
            typeRangeSelectorAst(checker, unwrapped, shape, axis);
            checker.warn("Reversed range is not allowed in slice (strides must be >= 1)", sel);
            return null;
        }
        DimExpr rangeDim = tryTypeInlineRangeSelector(checker, unwrapped, shape, axis);
        if (rangeDim != null) {
            if (sel != unwrapped) {
                checker.walk.types.put(sel, new JavaInstanceType(Range.class, List.of(Type.INT)));
            }
            return new SelectorResult(SeqCallPlan.SEL_RANGE, rangeDim, checker.walk.types.get(sel));
        }
        Type t = checker.synth(sel);
        if (t == Type.ERROR) {
            return null;
        }
        if (t instanceof JavaInstanceType ji && ji.type() == Range.class) {
            Type re =
                    ji.typeArguments().isEmpty()
                            ? Type.NULLABLE_ANY
                            : ji.typeArguments().getFirst();
            if (!Type.isIntegralScalar(re) || Type.unrefined(re) == Type.LONG) {
                checker.warn("Slice range selector must be range of int, got " + t, sel);
                return null;
            }
            return new SelectorResult(SeqCallPlan.SEL_RANGE, TensorShape.DYN_DIM, t);
        }
        if (allowIntIndex && Type.isIntegralScalar(t) && checker.algebra.assignable(t, Type.INT)) {
            checker.coerce(sel, t, Type.INT);
            return new SelectorResult(SeqCallPlan.SEL_INDEX, null, t);
        }
        checker.warn(
                allowIntIndex
                        ? "Slice selector must be _, range of int, or int, got " + t
                        : "Slice range must be range of int, got " + t,
                sel);
        return null;
    }

    private static boolean isReversedCall(AstExpr expr) {
        if (expr instanceof AstExpr.Call c && c.callee() instanceof AstExpr.Select s && !s.safe()) {
            if ("reversed".equals(s.member()) && c.args().isEmpty()) {
                return true;
            }
            if ("step".equals(s.member()) && c.args().size() == 1) {
                return isReversedCall(CallableTyper.unwrapSingleExprBlocks(s.target()));
            }
        }
        return false;
    }

    private static void typeRangeSelectorAst(
            TypeChecker checker, AstExpr expr, TensorShape shape, int axis) {
        if (expr instanceof AstExpr.Call c && c.callee() instanceof AstExpr.Select s) {
            typeRangeSelectorAst(
                    checker, CallableTyper.unwrapSingleExprBlocks(s.target()), shape, axis);
            TensorCallTyping.synthAll(checker, c.args());
            checker.walk.types.put(expr, new JavaInstanceType(Range.class, List.of(Type.INT)));
            return;
        }
        if (expr instanceof AstExpr.Range rng) {
            tryTypeInlineRangeSelector(checker, rng, shape, axis);
        } else {
            checker.synth(expr);
        }
    }

    /**
     * Types an inline {@code lo..<hi}, {@code lo..hi}, or {@code (lo..<hi).step(k)} range selector
     * without triggering standalone empty-range {@code E0239} on {@code c..<c}, while enforcing
     * static slice bounds {@code 0 <= start <= end <= extent}.
     */
    static DimExpr tryTypeInlineRangeSelector(
            TypeChecker checker, AstExpr expr, TensorShape shape, int axis) {
        AstExpr stepArg = null;
        AstExpr.Call stepCall = null;
        AstExpr inner = expr;
        if (expr instanceof AstExpr.Call c
                && c.callee() instanceof AstExpr.Select s
                && !s.safe()
                && "step".equals(s.member())
                && c.args().size() == 1
                && c.args().getFirst().label() == null
                && !c.args().getFirst().spread()) {
            AstExpr target = CallableTyper.unwrapSingleExprBlocks(s.target());
            if (target instanceof AstExpr.Range) {
                stepCall = c;
                stepArg = c.args().getFirst().value();
                inner = target;
            }
        }
        if (!(inner instanceof AstExpr.Range rng)) {
            return null;
        }
        Type lt = checker.check(rng.left(), Type.INT);
        Type rt = checker.check(rng.right(), Type.INT);
        checker.subsumes(rng.left(), lt, Type.INT);
        checker.subsumes(rng.right(), rt, Type.INT);
        JavaInstanceType rangeInt = new JavaInstanceType(Range.class, List.of(Type.INT));
        checker.walk.types.put(rng, rangeInt);
        long stepConst = 1L;
        boolean stepKnown = true;
        if (stepCall != null) {
            AstExpr.Select stepSel = (AstExpr.Select) stepCall.callee();
            if (stepSel.target() != rng) {
                checker.walk.types.put(stepSel.target(), rangeInt);
            }
            Type stepFn =
                    org.babblelang.analysis.model.CoreMemberRegistry.lookupRaw(
                                    org.babblelang.analysis.model.CoreTypeFamily.RANGE, "step")
                            .instantiateType(rangeInt);
            checker.walk.types.put(stepSel, stepFn);
            Type st = checker.check(stepArg, Type.INT);
            checker.subsumes(stepArg, st, Type.INT);
            checker.walk.types.put(stepCall, rangeInt);
            OptionalLong sc = TensorCallTyping.extractConstInt(stepArg);
            IntBounds sb = Type.effectiveIntBounds(st);
            if (sc.isPresent()) {
                stepConst = sc.getAsLong();
                if (stepConst <= 0) {
                    checker.warn("Slice range step must be > 0, got " + stepConst, stepArg);
                }
            } else if (sb != null && sb.max() <= 0) {
                checker.warn("Slice range step must be > 0, got " + sb, stepArg);
                stepKnown = false;
            } else {
                stepKnown = false;
            }
        }
        // Static bounds check on lo / hi / axis extent
        OptionalLong loC = extractConstOrExactBound(rng.left(), lt);
        OptionalLong hiC = extractConstOrExactBound(rng.right(), rt);
        IntBounds loB = Type.effectiveIntBounds(lt);
        if (loC.isPresent() && loC.getAsLong() < 0) {
            checker.warn("Slice range out of bounds: start " + loC.getAsLong() + " < 0", rng);
        } else if (loB != null && loB.max() < 0) {
            checker.warn("Slice range out of bounds: start " + loB + " < 0", rng);
        }
        if (loC.isPresent() && hiC.isPresent()) {
            long lo = loC.getAsLong();
            long hi = hiC.getAsLong();
            if (lo > hi) {
                checker.warn("Slice range out of bounds: start " + lo + " > end " + hi, rng);
            }
        }
        if (axis >= 0 && shape.isFixedRank() && axis < shape.fixedRank()) {
            DimExpr axDim = ((ShapeItem.Axis) shape.items().get(axis)).dim();
            OptionalLong extC = DimAlgebra.tryConstEval(axDim);
            if (extC.isPresent()) {
                long ext = extC.getAsLong();
                if (hiC.isPresent()) {
                    long endExcl = rng.inclusive() ? hiC.getAsLong() + 1L : hiC.getAsLong();
                    if (endExcl > ext) {
                        checker.warn(
                                "Slice range out of bounds: end "
                                        + endExcl
                                        + " exceeds axis "
                                        + axis
                                        + " extent "
                                        + ext,
                                rng);
                    }
                }
            }
        }
        if (!stepKnown || stepConst <= 0) {
            return TensorShape.DYN_DIM;
        }
        return computeRangeSpanDim(checker, rng.left(), rng.right(), rng.inclusive(), stepConst);
    }

    private static OptionalLong extractConstOrExactBound(AstExpr expr, Type t) {
        OptionalLong c = TensorCallTyping.extractConstInt(expr);
        if (c.isPresent()) {
            return c;
        }
        IntBounds b = Type.effectiveIntBounds(t);
        if (b != null && b.isConstant()) {
            return OptionalLong.of(b.min());
        }
        return OptionalLong.empty();
    }

    static DimExpr computeRangeSpanDim(
            TypeChecker checker,
            AstExpr loExpr,
            AstExpr hiExpr,
            boolean inclusive,
            long stepConst) {
        DimExpr lo = extractSeqDimOrNull(checker, loExpr);
        DimExpr hi = extractSeqDimOrNull(checker, hiExpr);
        Long fixedDiff = trySyntacticFixedDiff(loExpr, hiExpr);
        if (fixedDiff != null) {
            long rawSpan = fixedDiff + (inclusive ? 1L : 0L);
            if (rawSpan >= 0) {
                long count = rawSpan == 0 ? 0L : (rawSpan + stepConst - 1L) / stepConst;
                return new DimExpr.Const(count);
            }
        }
        if (lo != null && hi != null) {
            DimExpr endExcl =
                    inclusive ? DimAlgebra.simplify(new DimExpr.Add(hi, new DimExpr.Const(1))) : hi;
            OptionalLong lc = DimAlgebra.tryConstEval(lo);
            OptionalLong ec = DimAlgebra.tryConstEval(endExcl);
            if (lc.isPresent() && ec.isPresent()) {
                long diff = ec.getAsLong() - lc.getAsLong();
                long count = diff <= 0 ? 0L : (diff + stepConst - 1L) / stepConst;
                return new DimExpr.Const(count);
            }
            if (lo.hasDyn() || endExcl.hasDyn()) {
                return TensorShape.DYN_DIM;
            }
            if (stepConst == 1L) {
                DimExpr diff =
                        (lc.isPresent() && lc.getAsLong() == 0L)
                                ? endExcl
                                : DimAlgebra.simplify(new DimExpr.Sub(endExcl, lo));
                return diff;
            }
            return DimAlgebra.simplify(
                    new DimExpr.Div(
                            new DimExpr.Add(
                                    new DimExpr.Sub(endExcl, lo),
                                    new DimExpr.Const(stepConst - 1L)),
                            new DimExpr.Const(stepConst)));
        }
        return TensorShape.DYN_DIM;
    }

    /** True if {@code expr} has the same value when it is read again right away. */
    private static boolean readsSameTwice(AstExpr expr) {
        return switch (CallableTyper.unwrapSingleExprBlocks(expr)) {
            case AstExpr.Ident _ -> true;
            case AstExpr.Select s -> !s.safe() && readsSameTwice(s.target());
            case AstExpr.Binary b -> readsSameTwice(b.left()) && readsSameTwice(b.right());
            case AstExpr e -> TensorCallTyping.extractConstInt(e).isPresent();
        };
    }

    /** Recognizes `(base + C)` vs `base` even when `base` is an unrefined `int` expression. */
    private static Long trySyntacticFixedDiff(AstExpr loExpr, AstExpr hiExpr) {
        AstExpr lo = CallableTyper.unwrapSingleExprBlocks(loExpr);
        AstExpr hi = CallableTyper.unwrapSingleExprBlocks(hiExpr);
        if (!readsSameTwice(lo)) {
            return null;
        }
        String loText = AstText.compact(lo);
        if (hi instanceof AstExpr.Binary bin && bin.op() == AstExpr.BinaryOp.ADD) {
            OptionalLong rc = TensorCallTyping.extractConstInt(bin.right());
            if (rc.isPresent() && AstText.compact(bin.left()).equals(loText)) {
                return rc.getAsLong();
            }
            OptionalLong lc = TensorCallTyping.extractConstInt(bin.left());
            if (lc.isPresent() && AstText.compact(bin.right()).equals(loText)) {
                return lc.getAsLong();
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- Shared utilities

    static Type elemOf(Type r) {
        return r instanceof Type.Array a ? a.element() : ((Type.Slice) r).element();
    }

    static Capability elemCapOf(Type r) {
        return r instanceof Type.Array a
                ? a.elementCapability()
                : ((Type.Slice) r).elementCapability();
    }

    static TensorShape shapeOf(Type r) {
        return r instanceof Type.Array a ? a.shape() : ((Type.Slice) r).shape();
    }

    static Capability viewElemCap(Capability srcCap, boolean mutView) {
        if (mutView) {
            return srcCap;
        }
        return srcCap.isMut() ? Capability.CONST_BORROWED : srcCap;
    }

    private static Capability storedCapFromView(Capability cap) {
        return cap.isBorrowed() ? Capability.CONST_SHARED : cap;
    }

    private static boolean isBlasFloatOrDouble(Type elem) {
        return elem == Type.FLOAT || elem == Type.DOUBLE;
    }

    /**
     * Whether the function that declares {@code elem} names an {@code array of elem} in its
     * signature. Calls then reject a primitive for {@code elem}, which a slice alone would let
     * through, and the elements of the copy are objects.
     */
    private static boolean canMakeArrayOf(TypeChecker checker, TypeVar elem, AstNode at) {
        for (AstExpr.Fn fn = checker.enclosingFunction(at);
                fn != null;
                fn = checker.enclosingFunction(fn)) {
            List<AstType.TypeParam> typeParams =
                    fn.typeParams().isEmpty() && checker.parent(fn) instanceof AstExpr.Def def
                            ? def.typeParams()
                            : fn.typeParams();
            boolean declares =
                    typeParams.stream()
                            .anyMatch(p ->
                                    p instanceof AstType.TypeParam.Named n
                                            && n.name().equals(elem.name()));
            if (!declares) {
                continue;
            }
            ScopeNode scope = checker.scopeOf(fn.body());
            return (fn.returnType() != null
                            && namesArrayOf(
                                    checker.annotator.annotation(fn.returnType(), scope), elem))
                    || fn.params().stream()
                            .filter(p -> p.type() != null)
                            .anyMatch(p ->
                                    namesArrayOf(
                                            checker.annotator.annotation(p.type(), scope), elem));
        }
        return false;
    }

    private static boolean namesArrayOf(Type type, TypeVar elem) {
        return Type.anyMatch(
                type, t -> t instanceof Type.Array a && a.isRank1() && a.element().equals(elem));
    }

    /**
     * Post-processes 1-D {@link org.babblelang.analysis.model.CoreMemberRegistry} calls on {@link
     * Type.Array} and {@link Type.Slice} to enforce {@code BIP108-D6} static {@code E0239} bounds
     * checks, {@code BIP108-D8} static {@code E0240} 1-D shape checks on {@code dot}/{@code
     * axpy}/1-arg {@code copyTo}, {@code BIP108-D9} constant {@code size()} bounds, and 1-arg
     * {@code copyOf(newLength)} shape synthesis.
     */
    static Type postCheckRank1CoreCall(TypeChecker checker, AstExpr.Call ctx, Type result) {
        if (result == Type.ERROR || !(ctx.callee() instanceof AstExpr.Select sel)) {
            return result;
        }
        Type rawRecv = Type.withoutNull(checker.walk.types.get(sel.target()));
        if (rawRecv instanceof Type.Slice
                && Type.withoutNull(result) instanceof Type.Array copy
                && copy.isRank1()
                && copy.element() instanceof TypeVar elemVar
                && !canMakeArrayOf(checker, elemVar, ctx)) {
            checker.warn("Generic array creation: array of " + elemVar.name(), ctx);
            return Type.ERROR;
        }
        if (checker.walk.seqPlans.containsKey(ctx)) {
            return result;
        }
        boolean isArray;
        TensorShape shape;
        Type elem;
        Capability elemCap;
        if (rawRecv instanceof Type.Array a && a.isRank1()) {
            isArray = true;
            shape = a.shape();
            elem = a.element();
            elemCap = a.elementCapability();
        } else if (rawRecv instanceof Type.Slice s && s.isRank1()) {
            isArray = false;
            shape = s.shape();
            elem = s.element();
            elemCap = s.elementCapability();
        } else {
            return result;
        }
        String name = sel.member();
        List<AstExpr.CallArg> args = ctx.args();
        switch (name) {
            case "size" -> {
                if (args.isEmpty() && !sel.safe()) {
                    OptionalLong c =
                            DimAlgebra.tryConstEval(((ShapeItem.Axis) shape.items().get(0)).dim());
                    if (c.isPresent() && c.getAsLong() >= 0 && c.getAsLong() <= Integer.MAX_VALUE) {
                        return new org.babblelang.analysis.model.BoundedScalarType(
                                Type.INT,
                                org.babblelang.analysis.model.PrimitiveKind.INT,
                                IntBounds.of(c.getAsLong(), c.getAsLong()));
                    }
                }
            }
            case "at", "get" -> {
                if (args.size() == 1 && !args.get(0).spread()) {
                    AstExpr idx = args.get(0).value();
                    checkStaticAxisIndex(
                            checker,
                            isArray ? "Array" : "Slice",
                            shape,
                            0,
                            idx,
                            checker.walk.types.get(idx));
                }
            }
            case "set" -> {
                if (args.size() == 2 && !args.get(0).spread() && !args.get(1).spread()) {
                    AstExpr idx =
                            "value".equals(args.get(0).label())
                                    ? args.get(1).value()
                                    : args.get(0).value();
                    checkStaticAxisIndex(
                            checker,
                            isArray ? "Array" : "Slice",
                            shape,
                            0,
                            idx,
                            checker.walk.types.get(idx));
                }
            }
            case "copyOf" -> {
                if (isArray && args.size() == 1 && !args.get(0).spread()) {
                    DimExpr newDim = extractSeqDim(checker, args.get(0).value());
                    TensorShape outShape =
                            new TensorShape(List.of(new ShapeItem.Axis(null, newDim)));
                    if (sel.safe()) {
                        return Type.nullable(new Type.Array(elem, outShape, elemCap));
                    }
                    return new Type.Array(elem, outShape, elemCap);
                }
            }
            case "dot" -> {
                if (!isArray && args.size() == 1 && !args.get(0).spread()) {
                    TensorShape other = seqShapeOf(checker.walk.types.get(args.get(0).value()));
                    if (other != null && !checkCompatibleShapes(checker, shape, other, ctx)) {
                        return Type.ERROR;
                    }
                }
            }
            case "axpy" -> {
                if (!isArray && args.size() == 2 && !args.get(1).spread()) {
                    AstExpr xExpr =
                            "x".equals(args.get(0).label())
                                    ? args.get(0).value()
                                    : args.get(1).value();
                    TensorShape other = seqShapeOf(checker.walk.types.get(xExpr));
                    if (other != null && !checkCompatibleShapes(checker, shape, other, ctx)) {
                        return Type.ERROR;
                    }
                }
            }
            default -> {}
        }
        return result;
    }

    static TensorShape seqShapeOf(Type t) {
        if (t instanceof Type.Array a) {
            return a.shape();
        }
        if (t instanceof Type.Slice s) {
            return s.shape();
        }
        return null;
    }

    static SeqCallPlan metaPlan(OpKind kind, Type elem, TensorShape outShape, int[] axes) {
        boolean nothrow =
                kind == OpKind.META_RANK
                        || kind == OpKind.META_SIZE
                        || kind == OpKind.META_SHAPE
                        || kind == OpKind.META_IS_CONTIGUOUS
                        || (kind == OpKind.META_DIM
                                && axes != null
                                && axes.length == 1
                                && axes[0] >= 0);
        return new SeqCallPlan(kind, elem, outShape, axes, null, false, false, false, nothrow);
    }

    static DimExpr extractSeqDim(TypeChecker checker, AstExpr expr) {
        DimExpr d = extractSeqDimOrNull(checker, expr);
        return d != null ? d : TensorShape.DYN_DIM;
    }

    static DimExpr extractSeqDimOrNull(TypeChecker checker, AstExpr expr) {
        OptionalLong rawConst = TensorCallTyping.extractConstInt(expr);
        if (rawConst.isPresent()) {
            return rawConst.getAsLong() >= 0 ? new DimExpr.Const(rawConst.getAsLong()) : null;
        }
        DimExpr viaPath = checker.pathDims.exprToDimExpr(expr);
        if (viaPath != null && !(viaPath instanceof DimExpr.Dyn)) {
            OptionalLong c = DimAlgebra.tryConstEval(viaPath);
            if (c.isPresent() && c.getAsLong() < 0) {
                return null;
            }
            return viaPath;
        }
        DimExpr viaTensor = TensorCallTyping.extractDimExpr(checker, expr);
        if (viaTensor != null && !(viaTensor instanceof DimExpr.Dyn)) {
            OptionalLong c = DimAlgebra.tryConstEval(viaTensor);
            if (c.isPresent() && c.getAsLong() < 0) {
                return null;
            }
            return viaTensor;
        }
        Type t = checker.walk.types.get(expr);
        IntBounds b = t != null ? Type.effectiveIntBounds(t) : null;
        if (b != null && b.isConstant() && b.min() >= 0) {
            return new DimExpr.Const(b.min());
        }
        return null;
    }

    private static FunctionType buildIndexCallbackType(int rank, Type resultType) {
        List<CallableParam> params = new ArrayList<>(rank);
        for (int i = 0; i < rank; i++) {
            params.add(new CallableParam("i" + i, Type.INT, false));
        }
        return new FunctionType(params, resultType != null ? resultType : Type.ANY);
    }

    static void reportNoDefaultElement(
            TypeChecker checker, Type elem, TensorShape shape, Capability cap, AstNode ctx) {
        Type.Array arr = new Type.Array(elem, shape, cap);
        if (elem instanceof org.babblelang.analysis.model.BoundedScalarType) {
            checker.warn("No default element: " + arr + " does not include 0", ctx);
        } else {
            checker.warn("No default element: " + arr + " has non-null elements", ctx);
        }
    }

    static Integer resolveSeqAxis(TypeChecker checker, AstExpr expr, TensorShape shape) {
        return TensorCallTyping.resolveAxis(checker, expr, shape);
    }

    static Integer resolveSeqAxisAllowDynamic(
            TypeChecker checker, AstExpr expr, TensorShape shape) {
        Type t = checker.synth(expr);
        if (t == Type.STRING) {
            return TensorCallTyping.resolveAxis(checker, expr, shape);
        }
        checker.subsumes(expr, t, Type.INT);
        OptionalLong c = TensorCallTyping.extractConstInt(expr);
        if (c.isEmpty()) {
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
        return -1;
    }

    static boolean checkCompatibleShapes(
            TypeChecker checker, TensorShape a, TensorShape b, AstNode ctx) {
        if (!a.isFixedRank() || !b.isFixedRank()) {
            return true;
        }
        if (a.fixedRank() != b.fixedRank()) {
            checker.warn(
                    "Slice rank mismatch: expected rank "
                            + a.fixedRank()
                            + " "
                            + a
                            + ", got rank "
                            + b.fixedRank()
                            + " "
                            + b,
                    ctx);
            return false;
        }
        List<DimConstraint> cons = checker.activeDimConstraints();
        for (int i = 0; i < a.fixedRank(); i++) {
            DimExpr da = ((ShapeItem.Axis) a.items().get(i)).dim();
            DimExpr db = ((ShapeItem.Axis) b.items().get(i)).dim();
            if (!(da instanceof DimExpr.Dyn)
                    && !(db instanceof DimExpr.Dyn)
                    && !DimAlgebra.areEquivalent(da, db, cons)) {
                checker.warn("Slice shape mismatch: axis " + i + " has " + da + " vs " + db, ctx);
                return false;
            }
        }
        return true;
    }

    static boolean checkDimMatch(
            TypeChecker checker, String role, DimExpr a, DimExpr b, AstNode ctx) {
        if (!(a instanceof DimExpr.Dyn)
                && !(b instanceof DimExpr.Dyn)
                && !DimAlgebra.areEquivalent(a, b, checker.activeDimConstraints())) {
            checker.warn("Slice shape mismatch in " + role + ": " + a + " vs " + b, ctx);
            return false;
        }
        return true;
    }

    static boolean requirePositionalArgs(
            TypeChecker checker,
            String name,
            List<AstExpr.CallArg> args,
            int min,
            int max,
            AstNode ctx) {
        for (AstExpr.CallArg a : args) {
            if (a.label() != null || a.spread()) {
                TensorCallTyping.synthAll(checker, args);
                checker.warn("Positional arguments required in " + name, a);
                return false;
            }
        }
        if (args.size() < min || args.size() > max) {
            TensorCallTyping.synthAll(checker, args);
            String exp = min == max ? String.valueOf(min) : min + ".." + max;
            checker.warn(
                    "Wrong number of arguments for "
                            + name
                            + ": expected "
                            + exp
                            + ", got "
                            + args.size(),
                    ctx);
            return false;
        }
        return true;
    }
}
