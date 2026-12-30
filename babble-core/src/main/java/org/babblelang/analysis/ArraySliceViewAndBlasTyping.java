package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.SeqCallPlan;
import org.babblelang.analysis.model.SeqCallPlan.OpKind;
import org.babblelang.analysis.model.SymbolId;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.TensorShape.ShapeItem;
import org.babblelang.analysis.model.TupleElem;
import org.babblelang.analysis.model.TupleType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.types.ConstraintStore;
import org.babblelang.analysis.types.DimAlgebra;
import org.babblelang.analysis.types.TensorTypeAlgebra;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.runtime.jvm.Range;

/**
 * Call-site typing for N-D {@code array}/{@code slice} structural views, deterministic 2-D {@code
 * slice} BLAS-1/2/3 ({@code dot}, {@code scale}, {@code axpy}, {@code gemv}, {@code ger}, {@code
 * gemm}), {@code withDims}, and unified {@code tensor} {@code .slice}/{@code .sliceAxis}/{@code
 * .select}/{@code .at} ({@code BIP108-D6}, {@code BIP108-D7}, {@code BIP108-D8}).
 */
final class ArraySliceViewAndBlasTyping {
    private ArraySliceViewAndBlasTyping() {}

    static Type callSliceAxis(
            TypeChecker checker,
            Type elem,
            Capability elemCap,
            TensorShape shape,
            boolean mut,
            List<AstExpr.CallArg> args,
            AstExpr.Call ctx) {
        String name = mut ? "sliceAxisMut" : "sliceAxis";
        if (!ArraySliceCallTyping.requirePositionalArgs(checker, name, args, 2, 2, ctx)) {
            return Type.ERROR;
        }
        Integer ax =
                ArraySliceCallTyping.resolveSeqAxisAllowDynamic(
                        checker, args.get(0).value(), shape);
        if (ax == null) {
            return Type.ERROR;
        }
        ArraySliceCallTyping.SelectorResult sr =
                ArraySliceCallTyping.typeSelectorArg(
                        checker, args.get(1).value(), shape, ax >= 0 ? ax : -1, false);
        if (sr == null) {
            return Type.ERROR;
        }
        TensorShape outShape = shape;
        if (shape.isFixedRank()) {
            if (ax >= 0) {
                List<ShapeItem> items = new ArrayList<>(shape.items());
                ShapeItem.Axis orig = (ShapeItem.Axis) items.get(ax);
                items.set(ax, new ShapeItem.Axis(orig.label(), sr.outDim()));
                outShape = new TensorShape(items);
            } else {
                outShape = TensorTypeAlgebra.widenAxesToDyn(shape);
            }
        }
        checker.walk.seqPlans.put(
                ctx,
                new SeqCallPlan(
                        mut ? OpKind.VIEW_SLICE_AXIS_MUT : OpKind.VIEW_SLICE_AXIS,
                        elem,
                        outShape,
                        ax >= 0 ? new int[] {ax} : null,
                        null,
                        true,
                        false,
                        mut,
                        false));
        return new Type.Slice(elem, outShape, ArraySliceCallTyping.viewElemCap(elemCap, mut));
    }

    static Type callSelect(
            TypeChecker checker,
            boolean isArray,
            Type elem,
            Capability elemCap,
            TensorShape shape,
            boolean mut,
            List<AstExpr.CallArg> args,
            AstExpr.Call ctx) {
        String name = mut ? "selectMut" : "select";
        if (!ArraySliceCallTyping.requirePositionalArgs(checker, name, args, 2, 2, ctx)) {
            return Type.ERROR;
        }
        if (shape.isFixedRank() && shape.fixedRank() < 2) {
            TensorCallTyping.synthAll(checker, args);
            checker.warn(
                    (isArray ? "Array" : "Slice")
                            + " rank mismatch: ."
                            + name
                            + "() requires rank >= 2, got "
                            + shape
                            + " (use .at(i) on 1-D)",
                    ctx);
            return Type.ERROR;
        }
        Integer ax =
                ArraySliceCallTyping.resolveSeqAxisAllowDynamic(
                        checker, args.get(0).value(), shape);
        if (ax == null) {
            checker.synth(args.get(1).value());
            return Type.ERROR;
        }
        Type it = checker.check(args.get(1).value(), Type.INT);
        checker.subsumes(args.get(1).value(), it, Type.INT);
        if (ax >= 0) {
            ArraySliceCallTyping.checkStaticAxisIndex(
                    checker, isArray ? "Array" : "Slice", shape, ax, args.get(1).value(), it);
        }
        TensorShape outShape = TensorShape.DYN_RANK;
        if (shape.isFixedRank()) {
            if (ax >= 0) {
                List<ShapeItem> items = new ArrayList<>(shape.items());
                items.remove((int) ax);
                outShape = new TensorShape(items);
            } else {
                List<ShapeItem> items = new ArrayList<>(shape.fixedRank() - 1);
                for (int i = 0; i < shape.fixedRank() - 1; i++) {
                    items.add(new ShapeItem.Axis(null, TensorShape.DYN_DIM));
                }
                outShape = new TensorShape(items);
            }
        }
        checker.walk.seqPlans.put(
                ctx,
                new SeqCallPlan(
                        mut ? OpKind.VIEW_SELECT_MUT : OpKind.VIEW_SELECT,
                        elem,
                        outShape,
                        ax >= 0 ? new int[] {ax} : null,
                        null,
                        true,
                        false,
                        mut,
                        false));
        return new Type.Slice(elem, outShape, ArraySliceCallTyping.viewElemCap(elemCap, mut));
    }

    /**
     * Axes of a view when the rank is fixed; null when only the run-time rank can resolve them, in
     * which case the plan evaluates the axis arguments.
     */
    static int[] staticAxes(TensorShape shape, int... axes) {
        return shape.isFixedRank() ? axes : null;
    }

    static Type callTranspose(
            TypeChecker checker,
            Type elem,
            Capability elemCap,
            TensorShape shape,
            boolean mut,
            List<AstExpr.CallArg> args,
            AstExpr.Call ctx) {
        String name = mut ? "transposeMut" : "transpose";
        if (!ArraySliceCallTyping.requirePositionalArgs(checker, name, args, 0, 2, ctx)) {
            return Type.ERROR;
        }
        int rank = shape.isFixedRank() ? shape.fixedRank() : -1;
        int a;
        int b;
        if (args.isEmpty()) {
            if (rank >= 0 && rank < 2) {
                checker.warn(
                        "Slice rank mismatch: " + name + "() requires rank >= 2, got " + shape,
                        ctx);
                return Type.ERROR;
            }
            a = rank >= 2 ? rank - 2 : -2;
            b = rank >= 2 ? rank - 1 : -1;
        } else if (args.size() == 2) {
            Integer aa = ArraySliceCallTyping.resolveSeqAxis(checker, args.get(0).value(), shape);
            Integer bb = ArraySliceCallTyping.resolveSeqAxis(checker, args.get(1).value(), shape);
            if (aa == null || bb == null) {
                return Type.ERROR;
            }
            a = aa;
            b = bb;
        } else {
            checker.warn(name + " expects 0 or 2 axis arguments, got 1", ctx);
            return Type.ERROR;
        }
        TensorShape outShape = shape;
        if (shape.isFixedRank()) {
            List<ShapeItem> items = new ArrayList<>(shape.items());
            ShapeItem tmp = items.get(a);
            items.set(a, items.get(b));
            items.set(b, tmp);
            outShape = new TensorShape(items);
        }
        checker.walk.seqPlans.put(
                ctx,
                new SeqCallPlan(
                        mut ? OpKind.VIEW_TRANSPOSE_MUT : OpKind.VIEW_TRANSPOSE,
                        elem,
                        outShape,
                        args.isEmpty() ? new int[] {a, b} : staticAxes(shape, a, b),
                        null,
                        true,
                        false,
                        mut,
                        args.isEmpty() && rank >= 2));
        return new Type.Slice(elem, outShape, ArraySliceCallTyping.viewElemCap(elemCap, mut));
    }

    static Type callPermute(
            TypeChecker checker,
            Type elem,
            Capability elemCap,
            TensorShape shape,
            boolean mut,
            List<AstExpr.CallArg> args,
            AstExpr.Call ctx) {
        String name = mut ? "permuteMut" : "permute";
        if (!ArraySliceCallTyping.requirePositionalArgs(checker, name, args, 1, 32, ctx)) {
            return Type.ERROR;
        }
        int[] perm = new int[args.size()];
        Set<Integer> seen = new LinkedHashSet<>();
        for (int i = 0; i < args.size(); i++) {
            Integer ax = ArraySliceCallTyping.resolveSeqAxis(checker, args.get(i).value(), shape);
            if (ax == null) {
                return Type.ERROR;
            }
            boolean known =
                    shape.isFixedRank()
                            || TensorCallTyping.extractConstInt(args.get(i).value()).isPresent();
            if (known && !seen.add(ax)) {
                checker.warn("Duplicate axis in " + name + ": " + ax, args.get(i));
                return Type.ERROR;
            }
            perm[i] = ax;
        }
        TensorShape outShape = TensorShape.DYN_RANK;
        if (shape.isFixedRank()) {
            if (perm.length != shape.fixedRank()) {
                checker.warn(
                        "Slice rank mismatch: "
                                + name
                                + " expects "
                                + shape.fixedRank()
                                + " axes, got "
                                + perm.length,
                        ctx);
                return Type.ERROR;
            }
            List<ShapeItem> items = new ArrayList<>(perm.length);
            for (int p : perm) {
                items.add(shape.items().get(p));
            }
            outShape = new TensorShape(items);
        }
        checker.walk.seqPlans.put(
                ctx,
                new SeqCallPlan(
                        mut ? OpKind.VIEW_PERMUTE_MUT : OpKind.VIEW_PERMUTE,
                        elem,
                        outShape,
                        staticAxes(shape, perm),
                        null,
                        true,
                        false,
                        mut,
                        false));
        return new Type.Slice(elem, outShape, ArraySliceCallTyping.viewElemCap(elemCap, mut));
    }

    static Type callFlattenView(
            TypeChecker checker,
            Type elem,
            Capability elemCap,
            TensorShape shape,
            boolean mut,
            List<AstExpr.CallArg> args,
            AstExpr.Call ctx) {
        String name = mut ? "flattenViewMut" : "flattenView";
        if (!ArraySliceCallTyping.requirePositionalArgs(checker, name, args, 0, 2, ctx)) {
            return Type.ERROR;
        }
        int rank = shape.isFixedRank() ? shape.fixedRank() : -1;
        int start = 0;
        int end = rank > 0 ? rank - 1 : -1;
        if (!args.isEmpty()) {
            Integer s = ArraySliceCallTyping.resolveSeqAxis(checker, args.get(0).value(), shape);
            if (s == null) return Type.ERROR;
            start = s;
        }
        if (args.size() == 2) {
            Integer e = ArraySliceCallTyping.resolveSeqAxis(checker, args.get(1).value(), shape);
            if (e == null) return Type.ERROR;
            end = e;
        }
        TensorShape outShape = TensorShape.DYN_RANK;
        if (shape.isFixedRank()) {
            if (start > end) {
                checker.warn(name + " start axis " + start + " > end axis " + end, ctx);
                return Type.ERROR;
            }
            List<ShapeItem> items = new ArrayList<>();
            for (int i = 0; i < start; i++) {
                items.add(shape.items().get(i));
            }
            DimExpr prod = ((ShapeItem.Axis) shape.items().get(start)).dim();
            for (int i = start + 1; i <= end; i++) {
                DimExpr next = ((ShapeItem.Axis) shape.items().get(i)).dim();
                prod =
                        (prod instanceof DimExpr.Dyn || next instanceof DimExpr.Dyn)
                                ? TensorShape.DYN_DIM
                                : DimAlgebra.simplify(new DimExpr.Mul(prod, next));
            }
            items.add(new ShapeItem.Axis(null, prod));
            for (int i = end + 1; i < rank; i++) {
                items.add(shape.items().get(i));
            }
            outShape = new TensorShape(items);
        }
        checker.walk.seqPlans.put(
                ctx,
                new SeqCallPlan(
                        mut ? OpKind.VIEW_FLATTEN_MUT : OpKind.VIEW_FLATTEN,
                        elem,
                        outShape,
                        args.isEmpty() ? new int[] {start, end} : staticAxes(shape, start, end),
                        null,
                        true,
                        false,
                        mut,
                        false));
        return new Type.Slice(elem, outShape, ArraySliceCallTyping.viewElemCap(elemCap, mut));
    }

    static Type callSplitAt(
            TypeChecker checker,
            Type recv,
            Type elem,
            Capability elemCap,
            TensorShape shape,
            boolean mut,
            List<AstExpr.CallArg> args,
            AstExpr.Call ctx) {
        String name = mut ? "splitAtMut" : "splitAt";
        if (shape.isFixedRank() && shape.fixedRank() == 1 && args.size() == 1) {
            Type coreFn = org.babblelang.analysis.model.CoreMemberRegistry.memberType(recv, name);
            if (coreFn != null) {
                checker.walk.types.put(ctx.callee(), coreFn);
                Type res = checker.callSolver.call(coreFn, ctx, null, true);
                if (res == Type.ERROR) {
                    return Type.ERROR;
                }
                AstExpr midE = args.get(0).value();
                DimExpr origDim = ((ShapeItem.Axis) shape.items().get(0)).dim();
                String origLbl = ((ShapeItem.Axis) shape.items().get(0)).label();
                DimExpr midDim = ArraySliceCallTyping.extractSeqDimOrNull(checker, midE);
                DimExpr leftDim = midDim != null ? midDim : TensorShape.DYN_DIM;
                DimExpr rightDim =
                        (midDim != null && !(origDim instanceof DimExpr.Dyn))
                                ? DimAlgebra.simplify(new DimExpr.Sub(origDim, midDim))
                                : TensorShape.DYN_DIM;
                Capability outCap = ArraySliceCallTyping.viewElemCap(elemCap, mut);
                Capability pCap = mut ? Capability.MUT_BORROWED : Capability.CONST_BORROWED;
                return new TupleType(
                        List.of(
                                new TupleElem(
                                        new Type.Slice(
                                                elem,
                                                new TensorShape(
                                                        List.of(
                                                                new ShapeItem.Axis(
                                                                        origLbl, leftDim))),
                                                outCap),
                                        pCap),
                                new TupleElem(
                                        new Type.Slice(
                                                elem,
                                                new TensorShape(
                                                        List.of(
                                                                new ShapeItem.Axis(
                                                                        origLbl, rightDim))),
                                                outCap),
                                        pCap)));
            }
        }
        if (!ArraySliceCallTyping.requirePositionalArgs(checker, name, args, 1, 2, ctx)) {
            return Type.ERROR;
        }
        int ax = 0;
        AstExpr midExpr;
        if (args.size() == 2) {
            Integer resolved =
                    ArraySliceCallTyping.resolveSeqAxisAllowDynamic(
                            checker, args.get(0).value(), shape);
            if (resolved == null) {
                checker.synth(args.get(1).value());
                return Type.ERROR;
            }
            ax = resolved;
            midExpr = args.get(1).value();
        } else {
            midExpr = args.get(0).value();
        }
        Type mt = checker.check(midExpr, Type.INT);
        checker.subsumes(midExpr, mt, Type.INT);
        Capability outElemCap = ArraySliceCallTyping.viewElemCap(elemCap, mut);
        Capability pairCap = mut ? Capability.MUT_BORROWED : Capability.CONST_BORROWED;
        Type.Slice leftSlice;
        Type.Slice rightSlice;
        if (shape.isFixedRank()) {
            if (ax >= 0) {
                DimExpr origDim = ((ShapeItem.Axis) shape.items().get(ax)).dim();
                String origLbl = ((ShapeItem.Axis) shape.items().get(ax)).label();
                DimExpr midDim = ArraySliceCallTyping.extractSeqDimOrNull(checker, midExpr);
                DimExpr leftDim = midDim != null ? midDim : TensorShape.DYN_DIM;
                DimExpr rightDim =
                        (midDim != null && !(origDim instanceof DimExpr.Dyn))
                                ? DimAlgebra.simplify(new DimExpr.Sub(origDim, midDim))
                                : TensorShape.DYN_DIM;
                List<ShapeItem> li = new ArrayList<>(shape.items());
                List<ShapeItem> ri = new ArrayList<>(shape.items());
                li.set(ax, new ShapeItem.Axis(origLbl, leftDim));
                ri.set(ax, new ShapeItem.Axis(origLbl, rightDim));
                leftSlice = new Type.Slice(elem, new TensorShape(li), outElemCap);
                rightSlice = new Type.Slice(elem, new TensorShape(ri), outElemCap);
            } else {
                TensorShape widened = TensorTypeAlgebra.widenAxesToDyn(shape);
                leftSlice = new Type.Slice(elem, widened, outElemCap);
                rightSlice = new Type.Slice(elem, widened, outElemCap);
            }
        } else {
            leftSlice = new Type.Slice(elem, TensorShape.DYN_RANK, outElemCap);
            rightSlice = new Type.Slice(elem, TensorShape.DYN_RANK, outElemCap);
        }
        checker.walk.seqPlans.put(
                ctx,
                new SeqCallPlan(
                        mut ? OpKind.VIEW_SPLIT_AT_MUT : OpKind.VIEW_SPLIT_AT,
                        elem,
                        leftSlice.shape(),
                        ax >= 0 ? new int[] {ax} : null,
                        null,
                        true,
                        false,
                        mut,
                        false));
        return new TupleType(
                List.of(new TupleElem(leftSlice, pairCap), new TupleElem(rightSlice, pairCap)));
    }

    static Type callChunks(
            TypeChecker checker,
            Type recv,
            Type elem,
            Capability elemCap,
            TensorShape shape,
            boolean mut,
            List<AstExpr.CallArg> args,
            AstExpr.Call ctx) {
        String name = mut ? "chunksMut" : "chunks";
        if (mut && shape.isFixedRank() && shape.fixedRank() == 1 && args.size() == 1) {
            Type coreFn = org.babblelang.analysis.model.CoreMemberRegistry.memberType(recv, name);
            if (coreFn != null) {
                checker.walk.types.put(ctx.callee(), coreFn);
                return checker.callSolver.call(coreFn, ctx, null, true);
            }
        }
        if (!ArraySliceCallTyping.requirePositionalArgs(checker, name, args, 1, 2, ctx)) {
            return Type.ERROR;
        }
        int ax = 0;
        AstExpr csExpr;
        if (args.size() == 2) {
            Integer resolved =
                    ArraySliceCallTyping.resolveSeqAxisAllowDynamic(
                            checker, args.get(0).value(), shape);
            if (resolved == null) {
                checker.synth(args.get(1).value());
                return Type.ERROR;
            }
            ax = resolved;
            csExpr = args.get(1).value();
        } else {
            csExpr = args.get(0).value();
        }
        Type ct = checker.check(csExpr, Type.INT);
        checker.subsumes(csExpr, ct, Type.INT);
        TensorShape chunkShape = TensorShape.DYN_RANK;
        if (shape.isFixedRank()) {
            if (ax >= 0) {
                List<ShapeItem> items = new ArrayList<>(shape.items());
                String lbl = ((ShapeItem.Axis) items.get(ax)).label();
                items.set(ax, new ShapeItem.Axis(lbl, TensorShape.DYN_DIM));
                chunkShape = new TensorShape(items);
            } else {
                chunkShape = TensorTypeAlgebra.widenAxesToDyn(shape);
            }
        }
        Type.Slice chunkSlice =
                new Type.Slice(elem, chunkShape, ArraySliceCallTyping.viewElemCap(elemCap, mut));
        Capability elemListCap = mut ? Capability.MUT_BORROWED : Capability.CONST_BORROWED;
        checker.walk.seqPlans.put(
                ctx,
                new SeqCallPlan(
                        mut ? OpKind.VIEW_CHUNKS_MUT : OpKind.VIEW_CHUNKS,
                        elem,
                        chunkShape,
                        ax >= 0 ? new int[] {ax} : null,
                        null,
                        true,
                        false,
                        mut,
                        false));
        return new JavaInstanceType(List.class, List.of(chunkSlice), List.of(elemListCap));
    }

    static Type callCopyTo(
            TypeChecker checker,
            Type elem,
            Capability elemCap,
            TensorShape shape,
            List<AstExpr.CallArg> args,
            AstExpr.Call ctx) {
        if (!ArraySliceCallTyping.requirePositionalArgs(checker, "copyTo", args, 1, 4, ctx)) {
            return Type.ERROR;
        }
        Type dstHint =
                Type.union(
                        new Type.Array(elem, TensorTypeAlgebra.widenAxesToDyn(shape), elemCap),
                        new Type.Slice(elem, TensorTypeAlgebra.widenAxesToDyn(shape), elemCap));
        Type dstType = checker.check(args.get(0).value(), dstHint);
        TensorShape dstShape = null;
        if (dstType instanceof Type.Array da) {
            checker.subsumes(
                    args.get(0).value(),
                    da.withShape(TensorShape.DYN_1D),
                    new Type.Array(elem, elemCap));
            dstShape = da.shape();
        } else if (dstType instanceof Type.Slice ds) {
            checker.subsumes(
                    args.get(0).value(),
                    ds.withShape(TensorShape.DYN_1D),
                    new Type.Slice(elem, elemCap));
            dstShape = ds.shape();
        } else if (dstType != Type.ERROR) {
            checker.warn(
                    "copyTo expects a mut array or mut slice destination, got " + dstType,
                    args.get(0));
            return Type.ERROR;
        }
        if (args.size() > 1) {
            TensorCallTyping.synthAll(checker, args.subList(1, args.size()));
            checker.warn(
                    "Offset/length arguments on copyTo are only supported on 1-D arrays/slices;"
                            + " slice N-D views first",
                    ctx);
            return Type.ERROR;
        } else if (dstShape != null
                && !ArraySliceCallTyping.checkCompatibleShapes(checker, shape, dstShape, ctx)) {
            return Type.ERROR;
        }
        checker.walk.seqPlans.put(
                ctx,
                new SeqCallPlan(
                        OpKind.OP_COPY_TO, elem, shape, null, null, false, false, false, false));
        return Type.NULL;
    }

    // ---------------------------------------------------------------- BLAS-1, BLAS-2 & BLAS-3

    private static boolean requireBlasFloat(
            TypeChecker checker, String name, Type elem, AstNode ctx) {
        if (elem == Type.FLOAT || elem == Type.DOUBLE) {
            return true;
        }
        checker.warn(name + " is only supported on slice of float or slice of double", ctx);
        return false;
    }

    private static TensorShape extractBlasArgShape(Type t, Type elem) {
        if (t instanceof Type.Slice s && s.element().equals(elem)) {
            return s.shape();
        }
        if (t instanceof Type.Array a && a.element().equals(elem)) {
            return a.shape();
        }
        return null;
    }

    static Type callBlasDot(
            TypeChecker checker,
            Type elem,
            TensorShape shape,
            List<AstExpr.CallArg> args,
            AstExpr.Call ctx) {
        if (!requireBlasFloat(checker, "dot", elem, ctx)
                || !ArraySliceCallTyping.requirePositionalArgs(checker, "dot", args, 1, 1, ctx)) {
            return Type.ERROR;
        }
        if (shape.isFixedRank() && shape.fixedRank() != 1) {
            checker.synth(args.getFirst().value());
            checker.warn("Slice rank mismatch: dot requires 1-D slices, got " + shape, ctx);
            return Type.ERROR;
        }
        Type otherT = checker.check(args.getFirst().value(), new Type.Slice(elem));
        TensorShape otherShape = extractBlasArgShape(otherT, elem);
        if (otherShape == null) {
            checker.subsumes(args.getFirst().value(), otherT, new Type.Slice(elem));
            return Type.ERROR;
        }
        if (!ArraySliceCallTyping.checkCompatibleShapes(checker, shape, otherShape, ctx)) {
            return Type.ERROR;
        }
        checker.walk.seqPlans.put(
                ctx, ArraySliceCallTyping.metaPlan(OpKind.BLAS_DOT, elem, shape, null));
        return elem;
    }

    static Type callBlasScale(
            TypeChecker checker,
            Type elem,
            TensorShape shape,
            List<AstExpr.CallArg> args,
            AstExpr.Call ctx) {
        if (!requireBlasFloat(checker, "scale", elem, ctx)
                || !ArraySliceCallTyping.requirePositionalArgs(checker, "scale", args, 1, 1, ctx)) {
            return Type.ERROR;
        }
        Type at = checker.check(args.getFirst().value(), elem);
        checker.subsumes(args.getFirst().value(), at, elem);
        checker.walk.seqPlans.put(
                ctx,
                new SeqCallPlan(
                        OpKind.BLAS_SCALE, elem, shape, null, null, false, true, false, true));
        return Type.NULL;
    }

    static Type callBlasAxpy(
            TypeChecker checker,
            Type elem,
            TensorShape shape,
            List<AstExpr.CallArg> args,
            AstExpr.Call ctx) {
        if (!requireBlasFloat(checker, "axpy", elem, ctx)
                || !ArraySliceCallTyping.requirePositionalArgs(checker, "axpy", args, 2, 2, ctx)) {
            return Type.ERROR;
        }
        Type at = checker.check(args.get(0).value(), elem);
        checker.subsumes(args.get(0).value(), at, elem);
        Type xt =
                checker.check(
                        args.get(1).value(),
                        new Type.Slice(elem, TensorTypeAlgebra.widenAxesToDyn(shape)));
        TensorShape xShape = extractBlasArgShape(xt, elem);
        if (xShape == null) {
            checker.subsumes(args.get(1).value(), xt, new Type.Slice(elem));
            return Type.ERROR;
        }
        if (!ArraySliceCallTyping.checkCompatibleShapes(checker, shape, xShape, ctx)) {
            return Type.ERROR;
        }
        checker.walk.seqPlans.put(
                ctx,
                new SeqCallPlan(
                        OpKind.BLAS_AXPY, elem, shape, null, null, false, true, false, false));
        return Type.NULL;
    }

    static Type callBlasGemv(
            TypeChecker checker,
            Type elem,
            TensorShape yShape,
            List<AstExpr.CallArg> args,
            AstExpr.Call ctx) {
        if (!requireBlasFloat(checker, "gemv", elem, ctx)
                || !ArraySliceCallTyping.requirePositionalArgs(checker, "gemv", args, 4, 4, ctx)) {
            return Type.ERROR;
        }
        if (yShape.isFixedRank() && yShape.fixedRank() != 1) {
            TensorCallTyping.synthAll(checker, args);
            checker.warn(
                    "Slice rank mismatch: gemv receiver y must be 1-D (M), got " + yShape, ctx);
            return Type.ERROR;
        }
        Type alphaT = checker.check(args.get(0).value(), elem);
        checker.subsumes(args.get(0).value(), alphaT, elem);
        TensorShape dyn2D =
                new TensorShape(
                        List.of(
                                new ShapeItem.Axis(null, TensorShape.DYN_DIM),
                                new ShapeItem.Axis(null, TensorShape.DYN_DIM)));
        Type aT = checker.check(args.get(1).value(), new Type.Slice(elem, dyn2D));
        Type xT = checker.check(args.get(2).value(), new Type.Slice(elem, TensorShape.DYN_1D));
        Type betaT = checker.check(args.get(3).value(), elem);
        checker.subsumes(args.get(3).value(), betaT, elem);
        TensorShape aShape = extractBlasArgShape(aT, elem);
        if (aShape == null) {
            checker.subsumes(args.get(1).value(), aT, new Type.Slice(elem, dyn2D));
            return Type.ERROR;
        }
        TensorShape xShape = extractBlasArgShape(xT, elem);
        if (xShape == null) {
            checker.subsumes(args.get(2).value(), xT, new Type.Slice(elem, TensorShape.DYN_1D));
            return Type.ERROR;
        }
        if (aShape.isFixedRank() && aShape.fixedRank() != 2) {
            checker.warn(
                    "Slice rank mismatch: gemv matrix a must be 2-D (M, K), got " + aShape,
                    args.get(1));
            return Type.ERROR;
        }
        if (xShape.isFixedRank() && xShape.fixedRank() != 1) {
            checker.warn(
                    "Slice rank mismatch: gemv vector x must be 1-D (K), got " + xShape,
                    args.get(2));
            return Type.ERROR;
        }
        if (yShape.isFixedRank() && aShape.isFixedRank()) {
            if (!ArraySliceCallTyping.checkDimMatch(
                    checker,
                    "gemv row dimension M",
                    ((ShapeItem.Axis) yShape.items().get(0)).dim(),
                    ((ShapeItem.Axis) aShape.items().get(0)).dim(),
                    ctx)) {
                return Type.ERROR;
            }
        }
        if (aShape.isFixedRank() && xShape.isFixedRank()) {
            if (!ArraySliceCallTyping.checkDimMatch(
                    checker,
                    "gemv inner dimension K",
                    ((ShapeItem.Axis) aShape.items().get(1)).dim(),
                    ((ShapeItem.Axis) xShape.items().get(0)).dim(),
                    ctx)) {
                return Type.ERROR;
            }
        }
        checker.walk.seqPlans.put(
                ctx,
                new SeqCallPlan(
                        OpKind.BLAS_GEMV, elem, yShape, null, null, false, true, false, false));
        return Type.NULL;
    }

    static Type callBlasGer(
            TypeChecker checker,
            Type elem,
            TensorShape aShape,
            List<AstExpr.CallArg> args,
            AstExpr.Call ctx) {
        if (!requireBlasFloat(checker, "ger", elem, ctx)
                || !ArraySliceCallTyping.requirePositionalArgs(checker, "ger", args, 3, 3, ctx)) {
            return Type.ERROR;
        }
        if (aShape.isFixedRank() && aShape.fixedRank() != 2) {
            TensorCallTyping.synthAll(checker, args);
            checker.warn(
                    "Slice rank mismatch: ger receiver a must be 2-D (M, N), got " + aShape, ctx);
            return Type.ERROR;
        }
        Type alphaT = checker.check(args.get(0).value(), elem);
        checker.subsumes(args.get(0).value(), alphaT, elem);
        Type xT = checker.check(args.get(1).value(), new Type.Slice(elem, TensorShape.DYN_1D));
        Type yT = checker.check(args.get(2).value(), new Type.Slice(elem, TensorShape.DYN_1D));
        TensorShape xShape = extractBlasArgShape(xT, elem);
        if (xShape == null) {
            checker.subsumes(args.get(1).value(), xT, new Type.Slice(elem, TensorShape.DYN_1D));
            return Type.ERROR;
        }
        TensorShape yShape = extractBlasArgShape(yT, elem);
        if (yShape == null) {
            checker.subsumes(args.get(2).value(), yT, new Type.Slice(elem, TensorShape.DYN_1D));
            return Type.ERROR;
        }
        if (xShape.isFixedRank() && xShape.fixedRank() != 1) {
            checker.warn(
                    "Slice rank mismatch: ger vector x must be 1-D (M), got " + xShape,
                    args.get(1));
            return Type.ERROR;
        }
        if (yShape.isFixedRank() && yShape.fixedRank() != 1) {
            checker.warn(
                    "Slice rank mismatch: ger vector y must be 1-D (N), got " + yShape,
                    args.get(2));
            return Type.ERROR;
        }
        if (aShape.isFixedRank() && xShape.isFixedRank()) {
            if (!ArraySliceCallTyping.checkDimMatch(
                    checker,
                    "ger row dimension M",
                    ((ShapeItem.Axis) aShape.items().get(0)).dim(),
                    ((ShapeItem.Axis) xShape.items().get(0)).dim(),
                    ctx)) {
                return Type.ERROR;
            }
        }
        if (aShape.isFixedRank() && yShape.isFixedRank()) {
            if (!ArraySliceCallTyping.checkDimMatch(
                    checker,
                    "ger column dimension N",
                    ((ShapeItem.Axis) aShape.items().get(1)).dim(),
                    ((ShapeItem.Axis) yShape.items().get(0)).dim(),
                    ctx)) {
                return Type.ERROR;
            }
        }
        checker.walk.seqPlans.put(
                ctx,
                new SeqCallPlan(
                        OpKind.BLAS_GER, elem, aShape, null, null, false, true, false, false));
        return Type.NULL;
    }

    static Type callBlasGemm(
            TypeChecker checker,
            Type elem,
            TensorShape cShape,
            List<AstExpr.CallArg> args,
            AstExpr.Call ctx) {
        if (!requireBlasFloat(checker, "gemm", elem, ctx)
                || !ArraySliceCallTyping.requirePositionalArgs(checker, "gemm", args, 4, 4, ctx)) {
            return Type.ERROR;
        }
        if (cShape.isFixedRank() && cShape.fixedRank() != 2) {
            TensorCallTyping.synthAll(checker, args);
            checker.warn(
                    "Slice rank mismatch: gemm receiver c must be 2-D (M, N), got " + cShape, ctx);
            return Type.ERROR;
        }
        TensorShape dyn2D =
                new TensorShape(
                        List.of(
                                new ShapeItem.Axis(null, TensorShape.DYN_DIM),
                                new ShapeItem.Axis(null, TensorShape.DYN_DIM)));
        Type alphaT = checker.check(args.get(0).value(), elem);
        checker.subsumes(args.get(0).value(), alphaT, elem);
        Type aT = checker.check(args.get(1).value(), new Type.Slice(elem, dyn2D));
        Type bT = checker.check(args.get(2).value(), new Type.Slice(elem, dyn2D));
        Type betaT = checker.check(args.get(3).value(), elem);
        checker.subsumes(args.get(3).value(), betaT, elem);
        TensorShape aShape = extractBlasArgShape(aT, elem);
        if (aShape == null) {
            checker.subsumes(args.get(1).value(), aT, new Type.Slice(elem, dyn2D));
            return Type.ERROR;
        }
        TensorShape bShape = extractBlasArgShape(bT, elem);
        if (bShape == null) {
            checker.subsumes(args.get(2).value(), bT, new Type.Slice(elem, dyn2D));
            return Type.ERROR;
        }
        if (aShape.isFixedRank() && aShape.fixedRank() != 2) {
            checker.warn(
                    "Slice rank mismatch: gemm matrix a must be 2-D (M, K), got " + aShape,
                    args.get(1));
            return Type.ERROR;
        }
        if (bShape.isFixedRank() && bShape.fixedRank() != 2) {
            checker.warn(
                    "Slice rank mismatch: gemm matrix b must be 2-D (K, N), got " + bShape,
                    args.get(2));
            return Type.ERROR;
        }
        if (cShape.isFixedRank() && aShape.isFixedRank()) {
            if (!ArraySliceCallTyping.checkDimMatch(
                    checker,
                    "gemm row dimension M",
                    ((ShapeItem.Axis) cShape.items().get(0)).dim(),
                    ((ShapeItem.Axis) aShape.items().get(0)).dim(),
                    ctx)) {
                return Type.ERROR;
            }
        }
        if (cShape.isFixedRank() && bShape.isFixedRank()) {
            if (!ArraySliceCallTyping.checkDimMatch(
                    checker,
                    "gemm column dimension N",
                    ((ShapeItem.Axis) cShape.items().get(1)).dim(),
                    ((ShapeItem.Axis) bShape.items().get(1)).dim(),
                    ctx)) {
                return Type.ERROR;
            }
        }
        if (aShape.isFixedRank() && bShape.isFixedRank()) {
            if (!ArraySliceCallTyping.checkDimMatch(
                    checker,
                    "gemm inner dimension K",
                    ((ShapeItem.Axis) aShape.items().get(1)).dim(),
                    ((ShapeItem.Axis) bShape.items().get(0)).dim(),
                    ctx)) {
                return Type.ERROR;
            }
        }
        checker.walk.seqPlans.put(
                ctx,
                new SeqCallPlan(
                        OpKind.BLAS_GEMM, elem, cShape, null, null, false, true, false, false));
        return Type.NULL;
    }

    // ---------------------------------------------------------------- withDims

    static Type callWithDims(
            TypeChecker checker,
            Type recv,
            List<AstExpr.CallArg> args,
            AstExpr.Call ctx,
            Type expected) {
        if (!ArraySliceCallTyping.requirePositionalArgs(checker, "withDims", args, 1, 1, ctx)) {
            return Type.ERROR;
        }
        boolean isArray = recv instanceof Type.Array;
        Type elem = ArraySliceCallTyping.elemOf(recv);
        Capability elemCap = ArraySliceCallTyping.elemCapOf(recv);
        TensorShape shape = ArraySliceCallTyping.shapeOf(recv);
        List<TypeVar> freshDims = new ArrayList<>();
        List<ShapeItem> freshItems = new ArrayList<>(shape.items().size());
        SymbolId owner = new SymbolId("seqWithDims@" + ctx.line());
        int idx = 0;
        for (ShapeItem item : shape.items()) {
            if (item instanceof ShapeItem.Axis ax && ax.dim() instanceof DimExpr.Dyn) {
                TypeVar fv = new TypeVar(owner, "$D" + idx, idx, null, false, TypeVar.Kind.DIM);
                freshDims.add(fv);
                freshItems.add(new ShapeItem.Axis(ax.label(), new DimExpr.Var(fv)));
                idx++;
            } else {
                freshItems.add(item);
            }
        }
        TensorShape instShape = new TensorShape(freshItems);
        Type instantiated =
                isArray
                        ? new Type.Array(elem, instShape, elemCap)
                        : new Type.Slice(elem, instShape, elemCap);
        Type expectedFn =
                new FunctionType(
                        List.of(new CallableParam("x", instantiated, false)),
                        expected != null && expected != Type.ERROR ? expected : Type.ANY);
        Type fnType = checker.check(args.getFirst().value(), expectedFn);
        Type rawResult = Type.ERROR;
        if (fnType instanceof FunctionType fn) {
            if (fn.parameters().size() != 1) {
                checker.warn("withDims callback must accept exactly 1 parameter", args.getFirst());
                return Type.ERROR;
            }
            if (fn.typeParameters().isEmpty()) {
                checker.subsumesBorrow(
                        args.getFirst().value(), instantiated, fn.parameters().getFirst().type());
                rawResult = fn.result();
            } else {
                ConstraintStore store =
                        new ConstraintStore(
                                checker.algebra, new LinkedHashSet<>(fn.typeParameters()), false);
                Type paramT = fn.parameters().getFirst().type();
                TensorShape targetShape =
                        paramT instanceof Type.Array pa
                                ? pa.shape()
                                : paramT instanceof Type.Slice ps ? ps.shape() : null;
                boolean ok =
                        targetShape != null
                                && ((isArray && paramT instanceof Type.Array)
                                        || (!isArray && paramT instanceof Type.Slice))
                                && TensorTypeAlgebra.relateSeqShape(
                                        checker.algebra, store, instShape, targetShape);
                if (!ok) {
                    checker.warn(
                            "withDims callback parameter does not match " + instantiated,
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
        Type finalRes = rawResult;
        if (!freshDims.isEmpty() && rawResult != Type.ERROR) {
            Map<TypeVar, Type> widenEnv = new HashMap<>();
            for (TypeVar fv : freshDims) {
                widenEnv.put(fv, new Type.DimArg(TensorShape.DYN_DIM));
            }
            finalRes = checker.algebra.substitute(rawResult, widenEnv);
        }
        checker.walk.seqPlans.put(
                ctx, ArraySliceCallTyping.metaPlan(OpKind.OP_WITH_DIMS, elem, shape, null));
        return finalRes;
    }

    // ---------------------------------------------------------------- Tensor BIP108 unified views

    static boolean isMultiAxisTensorSlice(TypeChecker checker, List<AstExpr.CallArg> args) {
        if (args.isEmpty()) {
            return false;
        }
        for (AstExpr.CallArg a : args) {
            AstExpr v = CallableTyper.unwrapSingleExprBlocks(a.value());
            if (ArraySliceCallTyping.isUnderscoreWildcard(checker, v)
                    || v instanceof AstExpr.Range) {
                return true;
            }
            if (v instanceof AstExpr.Call c
                    && c.callee() instanceof AstExpr.Select s
                    && ("step".equals(s.member()) || "reversed".equals(s.member()))) {
                return true;
            }
        }
        return args.size() != 3 && args.size() != 4;
    }

    static Type callTensorMultiSlice(
            TypeChecker checker, Type.Tensor t, List<AstExpr.CallArg> args, AstExpr.Call ctx) {
        if (args.isEmpty()) {
            checker.warn("slice() requires at least 1 selector argument", ctx);
            return Type.ERROR;
        }
        if (t.shape().isFixedRank() && args.size() != t.shape().fixedRank()) {
            for (AstExpr.CallArg a : args) {
                if (ArraySliceCallTyping.isUnderscoreWildcard(checker, a.value())) {
                    checker.walk.types.put(a.value(), Type.NULL);
                } else {
                    ArraySliceCallTyping.typeSelectorArg(checker, a.value(), t.shape(), -1, true);
                }
            }
            checker.warn(
                    "Tensor rank mismatch: .slice() expects "
                            + t.shape().fixedRank()
                            + " selector(s) for "
                            + t.shape()
                            + ", got "
                            + args.size(),
                    ctx);
            return Type.ERROR;
        }
        for (AstExpr.CallArg a : args) {
            if (ArraySliceCallTyping.isUnderscoreWildcard(checker, a.value())) {
                checker.walk.types.put(a.value(), Type.NULL);
            }
        }
        int[] selKinds = new int[args.size()];
        List<ShapeItem> outItems = new ArrayList<>(args.size());
        int kept = 0;
        for (int i = 0; i < args.size(); i++) {
            AstExpr sel = args.get(i).value();
            if (ArraySliceCallTyping.isUnderscoreWildcard(checker, sel)) {
                checker.walk.types.put(sel, Type.NULL);
                selKinds[i] = SeqCallPlan.SEL_ALL;
                kept++;
                if (t.shape().isFixedRank()) {
                    outItems.add(t.shape().items().get(i));
                }
                continue;
            }
            AstExpr unwrapped = CallableTyper.unwrapSingleExprBlocks(sel);
            DimExpr inlineDim =
                    ArraySliceCallTyping.tryTypeInlineRangeSelector(
                            checker, unwrapped, t.shape(), i);
            if (inlineDim != null) {
                if (sel != unwrapped) {
                    checker.walk.types.put(
                            sel, new JavaInstanceType(Range.class, List.of(Type.INT)));
                }
                selKinds[i] = SeqCallPlan.SEL_RANGE;
                kept++;
                if (t.shape().isFixedRank()) {
                    ShapeItem.Axis orig = (ShapeItem.Axis) t.shape().items().get(i);
                    outItems.add(new ShapeItem.Axis(orig.label(), inlineDim));
                }
                continue;
            }
            if (unwrapped instanceof AstExpr.Call rc
                    && rc.callee() instanceof AstExpr.Select rs
                    && "reversed".equals(rs.member())) {
                checker.synth(rs.target());
                checker.warn("Reversed range is not allowed in slice (strides must be >= 1)", sel);
                return Type.ERROR;
            }
            Type st = checker.synth(sel);
            if (st == Type.ERROR) {
                return Type.ERROR;
            }
            if (st instanceof JavaInstanceType ji && ji.type() == Range.class) {
                selKinds[i] = SeqCallPlan.SEL_RANGE;
                kept++;
                if (t.shape().isFixedRank()) {
                    ShapeItem.Axis orig = (ShapeItem.Axis) t.shape().items().get(i);
                    outItems.add(new ShapeItem.Axis(orig.label(), TensorShape.DYN_DIM));
                }
            } else if (Type.isIntegralScalar(st) && checker.algebra.assignable(st, Type.INT)) {
                checker.coerce(sel, st, Type.INT);
                ArraySliceCallTyping.checkStaticAxisIndex(checker, "Tensor", t.shape(), i, sel, st);
                selKinds[i] = SeqCallPlan.SEL_INDEX;
            } else {
                checker.warn("Slice selector must be _, range of int, or int, got " + st, sel);
                return Type.ERROR;
            }
        }
        if (kept == 0) {
            checker.warn(
                    "Tensor rank mismatch: all-index .slice() reduces all axes to a scalar; use .at(...) instead",
                    ctx);
            return Type.ERROR;
        }
        TensorShape outShape =
                t.shape().isFixedRank() ? new TensorShape(outItems) : TensorShape.DYN_RANK;
        checker.walk.tensorPlans.put(
                ctx,
                new TensorCallPlan(
                        TensorCallPlan.OpKind.VIEW_SLICE_MULTI,
                        null,
                        TensorTypes.dtypeNameOf(t.element()),
                        null,
                        outShape,
                        selKinds,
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

    static Type callTensorSliceAxis(
            TypeChecker checker, Type.Tensor t, List<AstExpr.CallArg> args, AstExpr.Call ctx) {
        if (!TensorCallTyping.requireArgCount(checker, "sliceAxis", args, 2, 2, ctx)) {
            return Type.ERROR;
        }
        Integer ax = TensorCallTyping.resolveAxis(checker, args.get(0).value(), t.shape());
        if (ax == null) {
            checker.synth(args.get(1).value());
            return Type.ERROR;
        }
        AstExpr rngExpr = args.get(1).value();
        AstExpr unwrapped = CallableTyper.unwrapSingleExprBlocks(rngExpr);
        if (unwrapped instanceof AstExpr.Call rc
                && rc.callee() instanceof AstExpr.Select rs
                && "reversed".equals(rs.member())) {
            checker.synth(rs.target());
            checker.warn("Reversed range is not allowed in slice (strides must be >= 1)", rngExpr);
            return Type.ERROR;
        }
        DimExpr outDim =
                ArraySliceCallTyping.tryTypeInlineRangeSelector(
                        checker, unwrapped, t.shape(), ax >= 0 ? ax : -1);
        if (outDim != null) {
            if (rngExpr != unwrapped) {
                checker.walk.types.put(
                        rngExpr, new JavaInstanceType(Range.class, List.of(Type.INT)));
            }
        } else {
            JavaInstanceType rInt = new JavaInstanceType(Range.class, List.of(Type.INT));
            Type rt = checker.check(rngExpr, rInt);
            checker.subsumes(rngExpr, rt, rInt);
            outDim = TensorShape.DYN_DIM;
        }
        TensorShape outShape = t.shape();
        if (t.shape().isFixedRank() && ax >= 0) {
            List<ShapeItem> items = new ArrayList<>(t.shape().items());
            ShapeItem.Axis orig = (ShapeItem.Axis) items.get(ax);
            items.set(ax, new ShapeItem.Axis(orig.label(), outDim));
            outShape = new TensorShape(items);
        }
        checker.walk.tensorPlans.put(
                ctx,
                new TensorCallPlan(
                        TensorCallPlan.OpKind.VIEW_SLICE_AXIS,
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

    static Type callTensorSelect(
            TypeChecker checker, Type.Tensor t, List<AstExpr.CallArg> args, AstExpr.Call ctx) {
        if (!TensorCallTyping.requireArgCount(checker, "select", args, 2, 2, ctx)) {
            return Type.ERROR;
        }
        Integer ax = TensorCallTyping.resolveAxis(checker, args.get(0).value(), t.shape());
        if (ax == null) {
            checker.synth(args.get(1).value());
            return Type.ERROR;
        }
        Type it = checker.check(args.get(1).value(), Type.INT);
        checker.subsumes(args.get(1).value(), it, Type.INT);
        if (ax >= 0) {
            ArraySliceCallTyping.checkStaticAxisIndex(
                    checker, "Tensor", t.shape(), ax, args.get(1).value(), it);
        }
        TensorShape outShape = TensorShape.DYN_RANK;
        if (t.shape().isFixedRank() && ax >= 0) {
            List<ShapeItem> items = new ArrayList<>(t.shape().items());
            items.remove((int) ax);
            outShape = new TensorShape(items);
        }
        checker.walk.tensorPlans.put(
                ctx,
                new TensorCallPlan(
                        TensorCallPlan.OpKind.VIEW_SELECT,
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

    static Type callTensorAt(
            TypeChecker checker, Type.Tensor t, List<AstExpr.CallArg> args, AstExpr.Call ctx) {
        if (t.shape().isFixedRank() && t.shape().fixedRank() == 0) {
            TensorCallTyping.synthAll(checker, args);
            checker.warn(
                    "Tensor rank mismatch: at() requires rank >= 1, got " + t + " (use .item())",
                    ctx);
            return Type.ERROR;
        }
        if (args.isEmpty()) {
            checker.warn("Tensor.at() requires at least 1 index argument", ctx);
            return Type.ERROR;
        }
        for (int i = 0; i < args.size(); i++) {
            AstExpr idxExpr = args.get(i).value();
            Type it = checker.check(idxExpr, Type.INT);
            checker.subsumes(idxExpr, it, Type.INT);
            ArraySliceCallTyping.checkStaticAxisIndex(checker, "Tensor", t.shape(), i, idxExpr, it);
        }
        if (t.shape().isFixedRank() && args.size() != t.shape().fixedRank()) {
            checker.warn(
                    "Tensor rank mismatch: Tensor.at() expects "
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
                        TensorCallPlan.OpKind.OP_AT,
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
}
