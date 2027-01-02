package org.babblelang.opt.hir.ad;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirVar;

/**
 * Analytical JVP and VJP {@link HirExpr} lowering rules for tensor reductions ({@code sum}, {@code
 * mean}, {@code max}, {@code min}, {@code prod}) and contractions ({@code matmul}, {@code einsum})
 * ({@code BIP107-I4}).
 */
final class HirAdTensorContractionRules {

    private HirAdTensorContractionRules() {}

    static HirExpr reduceJvp(
            HirAdContext ctx,
            int fnId,
            List<HirVar> declVars,
            String op,
            HirExpr x,
            HirExpr dx,
            HirExpr y,
            int[] axes,
            boolean keepDims,
            String dt,
            PrimitiveKind ek,
            int line) {
        return switch (op) {
            case "SUM" -> HirAdContext.tensorReduce("SUM", dx, axes, keepDims, dt, line);
            case "MEAN" -> HirAdContext.tensorReduce("MEAN", dx, axes, keepDims, dt, line);
            case "MAX", "MIN", "PROD" -> {
                HirExpr onesY = HirAdContext.tensorOnesLike(y, ek, null, line);
                HirExpr w =
                        reduceVjp(
                                ctx, fnId, declVars, op, x, y, onesY, axes, keepDims, dt, ek, line);
                HirExpr prod = HirAdContext.tensorBinary("MUL", w, dx, dt, null, null, null, line);
                yield HirAdContext.tensorReduce("SUM", prod, axes, keepDims, dt, line);
            }
            default -> HirAdContext.tensorZerosLike(y, ek, null, line);
        };
    }

    static HirExpr reduceVjp(
            HirAdContext ctx,
            int fnId,
            List<HirVar> declVars,
            String op,
            HirExpr x,
            HirExpr y,
            HirExpr g,
            int[] axes,
            boolean keepDims,
            String dt,
            PrimitiveKind ek,
            int line) {
        List<HirExpr> stmts = new ArrayList<>();
        HirVar xVar = ctx.freshVar(fnId, "$rdX", PrimitiveKind.NONE, false, declVars);
        HirVar yVar = ctx.freshVar(fnId, "$rdY", PrimitiveKind.NONE, false, declVars);
        HirVar gVar = ctx.freshVar(fnId, "$rdG", PrimitiveKind.NONE, false, declVars);
        stmts.add(HirAdContext.def(xVar, x, line));
        stmts.add(HirAdContext.def(yVar, y, line));
        stmts.add(HirAdContext.def(gVar, g, line));
        HirExpr xRef = HirAdContext.varRead(xVar, line);
        HirExpr yRef = HirAdContext.varRead(yVar, line);
        HirExpr gRef = HirAdContext.varRead(gVar, line);

        HirExpr gExpanded = expandReducedToInput(gRef, xRef, axes, keepDims, dt, line);
        if ("SUM".equals(op)) {
            stmts.add(gExpanded);
            return HirAdContext.block(stmts, List.of(), PrimitiveKind.NONE, line);
        }
        if ("MEAN".equals(op)) {
            HirExpr countD = reducedCountAsDouble(xRef, axes, line);
            HirExpr scale =
                    HirAdContext.coerceToKind(
                            HirAdContext.scalarBin(
                                    HirExpr.BinaryOp.DIV,
                                    HirAdContext.constDouble(1.0, line),
                                    countD,
                                    PrimitiveKind.DOUBLE,
                                    line),
                            ek,
                            line);
            stmts.add(HirAdContext.tensorBinaryScalar("MUL", gExpanded, scale, dt, false, line));
            return HirAdContext.block(stmts, List.of(), PrimitiveKind.NONE, line);
        }
        HirExpr yExpanded = expandReducedToInput(yRef, xRef, axes, keepDims, dt, line);
        if ("MAX".equals(op) || "MIN".equals(op)) {
            HirExpr eqMask =
                    HirAdContext.tensorCast(
                            HirAdContext.tensorBinary(
                                    "EQ", xRef, yExpanded, "bool", null, null, null, line),
                            dt,
                            line);
            HirVar mVar = ctx.freshVar(fnId, "$rdM", PrimitiveKind.NONE, false, declVars);
            stmts.add(HirAdContext.def(mVar, eqMask, line));
            HirExpr tieSum =
                    HirAdContext.tensorReduce(
                            "SUM", HirAdContext.varRead(mVar, line), axes, keepDims, dt, line);
            HirExpr tieExp = expandReducedToInput(tieSum, xRef, axes, keepDims, dt, line);
            HirExpr normW =
                    HirAdContext.tensorBinary(
                            "DIV",
                            HirAdContext.varRead(mVar, line),
                            tieExp,
                            dt,
                            null,
                            null,
                            null,
                            line);
            stmts.add(
                    HirAdContext.tensorBinary("MUL", gExpanded, normW, dt, null, null, null, line));
            return HirAdContext.block(stmts, List.of(), PrimitiveKind.NONE, line);
        }
        if ("PROD".equals(op)) {
            HirExpr zero = HirAdContext.constFloatScalar(0.0, ek, line);
            HirExpr one = HirAdContext.constFloatScalar(1.0, ek, line);
            HirExpr isZero = HirAdContext.tensorBinaryScalar("EQ", xRef, zero, "bool", false, line);
            HirExpr safeX =
                    HirAdContext.tensorWhere(
                            isZero,
                            HirAdContext.tensorOnesLike(xRef, ek, null, line),
                            xRef,
                            dt,
                            line);
            HirExpr zCount =
                    expandReducedToInput(
                            HirAdContext.tensorReduce(
                                    "SUM",
                                    HirAdContext.tensorCast(isZero, dt, line),
                                    axes,
                                    keepDims,
                                    dt,
                                    line),
                            xRef,
                            axes,
                            keepDims,
                            dt,
                            line);
            HirExpr nonZeroProd =
                    expandReducedToInput(
                            HirAdContext.tensorReduce("PROD", safeX, axes, keepDims, dt, line),
                            xRef,
                            axes,
                            keepDims,
                            dt,
                            line);
            HirExpr caseNoZero =
                    HirAdContext.tensorBinary("DIV", yExpanded, safeX, dt, null, null, null, line);
            HirExpr singleZero =
                    HirAdContext.tensorWhere(
                            isZero,
                            nonZeroProd,
                            HirAdContext.tensorZerosLike(xRef, ek, null, line),
                            dt,
                            line);
            HirExpr deriv =
                    HirAdContext.tensorWhere(
                            HirAdContext.tensorBinaryScalar(
                                    "EQ", zCount, zero, "bool", false, line),
                            caseNoZero,
                            HirAdContext.tensorWhere(
                                    HirAdContext.tensorBinaryScalar(
                                            "EQ", zCount, one, "bool", false, line),
                                    singleZero,
                                    HirAdContext.tensorZerosLike(xRef, ek, null, line),
                                    dt,
                                    line),
                            dt,
                            line);
            stmts.add(
                    HirAdContext.tensorBinary("MUL", gExpanded, deriv, dt, null, null, null, line));
            return HirAdContext.block(stmts, List.of(), PrimitiveKind.NONE, line);
        }
        stmts.add(HirAdContext.tensorZerosLike(xRef, ek, null, line));
        return HirAdContext.block(stmts, List.of(), PrimitiveKind.NONE, line);
    }

    private static HirExpr expandReducedToInput(
            HirExpr reduced, HirExpr xRef, int[] axes, boolean keepDims, String dt, int line) {
        PrimitiveKind ek = HirAdContext.primKindOfDtype(dt);
        if (axes == null || axes.length == 0) {
            return HirAdTensorRules.expandScalarLike(
                    HirAdContext.tensorItem(reduced, ek, line), xRef, dt, line);
        }
        if (keepDims) {
            return HirAdTensorRules.broadcastToOut(reduced, xRef, null, dt, line);
        }
        // Axes from the front in ascending order, then those from the back in descending order
        int[] order = axes.clone();
        Arrays.sort(order);
        HirExpr cur = reduced;
        for (int a : order) {
            if (a >= 0) {
                cur = HirAdContext.tensorUnsqueeze(cur, a, dt, line);
            }
        }
        for (int i = order.length - 1; i >= 0; i--) {
            if (order[i] < 0) {
                cur = HirAdContext.tensorUnsqueeze(cur, order[i], dt, line);
            }
        }
        return HirAdTensorRules.broadcastToOut(cur, xRef, null, dt, line);
    }

    private static HirExpr reducedCountAsDouble(HirExpr xRef, int[] axes, int line) {
        if (axes == null || axes.length == 0) {
            return HirAdContext.coerceToKind(
                    HirAdContext.tensorSize(xRef, line), PrimitiveKind.DOUBLE, line);
        }
        HirExpr prod = HirAdContext.constDouble(1.0, line);
        for (int ax : axes) {
            HirExpr d =
                    HirAdContext.coerceToKind(
                            HirAdContext.tensorDim(xRef, ax, line), PrimitiveKind.DOUBLE, line);
            prod =
                    HirAdContext.scalarBin(
                            HirExpr.BinaryOp.MUL, prod, d, PrimitiveKind.DOUBLE, line);
        }
        return prod;
    }

    static void emitMatmulVjp(
            HirExpr a,
            TensorShape aShape,
            HirExpr b,
            TensorShape bShape,
            HirExpr g,
            String dt,
            String accDt,
            HirAdTensorRules.CotangentConsumer emitCot,
            int line) {
        boolean matrices = sameBatchMatrices(aShape, bShape);
        // A vector counts as a matrix of one row on the left, and of one column on the right
        HirExpr left = ifVector(a, aShape, v -> HirAdContext.tensorUnsqueeze(v, 0, dt, line), line);
        HirExpr right =
                ifVector(b, bShape, v -> HirAdContext.tensorUnsqueeze(v, 1, dt, line), line);
        HirExpr columns =
                chooseRank(b, bShape, 1, HirAdContext.tensorUnsqueeze(g, -1, dt, line), g, line);
        HirExpr grad =
                chooseRank(
                        a,
                        aShape,
                        1,
                        HirAdContext.tensorUnsqueeze(columns, -2, dt, line),
                        columns,
                        line);
        Supplier<HirExpr> da =
                () ->
                        HirAdContext.tensorMatmul(
                                grad, transposeMatrix(right, bShape, dt, line), dt, accDt, line);
        emitCot.accumulate(
                -1, () -> matrices ? da.get() : matmulCotangent(da.get(), left, a, dt, line));
        Supplier<HirExpr> db =
                () ->
                        HirAdContext.tensorMatmul(
                                transposeMatrix(left, aShape, dt, line), grad, dt, accDt, line);
        emitCot.accumulate(
                0, () -> matrices ? db.get() : matmulCotangent(db.get(), right, b, dt, line));
    }

    private static boolean sameBatchMatrices(TensorShape a, TensorShape b) {
        if (a == null
                || b == null
                || !a.isFixedRank()
                || !b.isFixedRank()
                || a.fixedRank() < 2
                || a.fixedRank() != b.fixedRank()) {
            return false;
        }
        for (int i = 0; i < a.fixedRank() - 2; i++) {
            if (!(a.items().get(i) instanceof TensorShape.ShapeItem.Axis axA)
                    || !(b.items().get(i) instanceof TensorShape.ShapeItem.Axis axB)
                    || !(axA.dim() instanceof TensorShape.DimExpr.Const cA)
                    || !(axB.dim() instanceof TensorShape.DimExpr.Const cB)
                    || cA.value() != cB.value()) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasRank(TensorShape shape, int rank) {
        return shape != null && shape.isFixedRank() && shape.fixedRank() == rank;
    }

    private static HirExpr transposeMatrix(HirExpr t, TensorShape shape, String dt, int line) {
        return hasRank(shape, 2)
                ? HirAdContext.tensorTranspose(t, 0, 1, dt, line)
                : HirAdContext.tensorTranspose(t, -2, -1, dt, line);
    }

    /** Brings {@code d}, a cotangent of {@code matrix}, to the shape of {@code operand}. */
    private static HirExpr matmulCotangent(
            HirExpr d, HirExpr matrix, HirExpr operand, String dt, int line) {
        HirExpr summed = HirAdTensorOps.tensorSumTo(d, matrix, dt, line);
        return matrix == operand
                ? summed
                : HirAdTensorOps.tensorReshapeLike(summed, operand, dt, line);
    }

    private static HirExpr ifVector(
            HirExpr t, TensorShape shape, UnaryOperator<HirExpr> f, int line) {
        return chooseRank(t, shape, 1, f.apply(t), t, line);
    }

    /** {@code then} if {@code t} has that rank, else {@code other}, at run time if need be. */
    private static HirExpr chooseRank(
            HirExpr t, TensorShape shape, int rank, HirExpr then, HirExpr other, int line) {
        if (shape != null && shape.isFixedRank()) {
            return shape.fixedRank() == rank ? then : other;
        }
        return new HirExpr.If(
                HirAdContext.intBin(
                        HirExpr.BinaryOp.EQ,
                        HirAdContext.tensorRank(t, line),
                        HirAdContext.constInt(rank, line),
                        line),
                then,
                other,
                HirAdContext.meta(line, PrimitiveKind.NONE));
    }

    /** Each row of {@code x} is multiplied by the matrix of {@code w} that {@code ids} names. */
    static void emitMatmulIndexedVjp(
            HirExpr w,
            HirExpr ids,
            HirExpr x,
            HirExpr g,
            PrimitiveKind ek,
            String dt,
            HirAdTensorRules.CotangentConsumer emitCot,
            int line) {
        // The letters of ids, then those of x, whose vectors may be shared by the rows of ids
        BiFunction<String, String, HirExpr> wSpec =
                (at, v) ->
                        HirAdContext.tensorEinsum(
                                "m" + at + "," + v + "->" + at + "mk", List.of(g, x), dt, line);
        emitCot.accumulate(
                -1,
                () ->
                        HirAdContext.tensorScatterAdd(
                                HirAdContext.tensorZerosLike(w, ek, null, line),
                                0,
                                ids,
                                indexedSpec(ids, x, wSpec, line),
                                dt,
                                line));
        HirExpr matrices = HirAdContext.tensorGather(w, 0, ids, dt, line);
        BiFunction<String, String, HirExpr> xSpec =
                (at, v) ->
                        HirAdContext.tensorEinsum(
                                at + "mk,m" + at + "->" + v, List.of(matrices, g), dt, line);
        emitCot.accumulate(1, () -> indexedSpec(ids, x, xSpec, line));
    }

    private static HirExpr indexedSpec(
            HirExpr ids, HirExpr x, BiFunction<String, String, HirExpr> spec, int line) {
        return chooseRank(
                ids,
                null,
                1,
                chooseRank(x, null, 1, spec.apply("p", "k"), spec.apply("p", "kp"), line),
                chooseRank(x, null, 2, spec.apply("tb", "kb"), spec.apply("tb", "ktb"), line),
                line);
    }

    static HirExpr einsumJvp(
            String spec, List<HirExpr> args, List<HirExpr> dArgs, String dt, int line) {
        int offset =
                !args.isEmpty()
                                && args.get(0) instanceof HirExpr.Const c
                                && c.value() instanceof String
                        ? 1
                        : 0;
        int n = args.size() - offset;
        HirExpr sum = null;
        for (int k = 0; k < n; k++) {
            List<HirExpr> termOps = new ArrayList<>(n);
            for (int j = 0; j < n; j++) {
                termOps.add(j == k ? dArgs.get(offset + j) : args.get(offset + j));
            }
            HirExpr term = HirAdContext.tensorEinsum(spec, termOps, dt, line);
            sum =
                    sum == null
                            ? term
                            : HirAdContext.tensorBinary(
                                    "ADD", sum, term, dt, null, null, null, line);
        }
        return sum != null ? sum : HirAdContext.constNull(line);
    }

    static void emitEinsumVjp(
            String spec,
            List<HirExpr> args,
            HirExpr g,
            String dt,
            HirAdTensorRules.CotangentConsumer emitCot,
            int line) {
        int offset =
                !args.isEmpty()
                                && args.get(0) instanceof HirExpr.Const c
                                && c.value() instanceof String
                        ? 1
                        : 0;
        String clean = spec.replace(" ", "");
        int arrow = clean.indexOf("->");
        if (arrow < 0) {
            return;
        }
        String[] inSpecs = clean.substring(0, arrow).split(",", -1);
        String outSpec = clean.substring(arrow + 2);
        int n = inSpecs.length;
        for (int k = 0; k < n && (offset + k) < args.size(); k++) {
            String targetLabels = inSpecs[k];
            StringBuilder adjSb = new StringBuilder();
            List<HirExpr> adjOps = new ArrayList<>(n);
            for (int j = 0; j < n; j++) {
                if (j > 0) {
                    adjSb.append(',');
                }
                if (j == k) {
                    adjSb.append(outSpec);
                    adjOps.add(g);
                } else {
                    adjSb.append(inSpecs[j]);
                    adjOps.add(args.get(offset + j));
                }
            }
            adjSb.append("->").append(targetLabels);
            String adjSpec = adjSb.toString();
            String lhsChars = adjSpec.substring(0, adjSpec.indexOf("->"));
            boolean allCovered = true;
            for (int ci = 0; ci < targetLabels.length(); ci++) {
                if (lhsChars.indexOf(targetLabels.charAt(ci)) < 0) {
                    allCovered = false;
                    break;
                }
            }
            if (allCovered) {
                emitCot.accumulate(
                        offset + k, () -> HirAdContext.tensorEinsum(adjSpec, adjOps, dt, line));
            } else {
                PrimitiveKind ek = HirAdContext.primKindOfDtype(dt);
                StringBuilder reducedTarget = new StringBuilder();
                for (int ci = 0; ci < targetLabels.length(); ci++) {
                    char ch = targetLabels.charAt(ci);
                    if (lhsChars.indexOf(ch) >= 0) {
                        reducedTarget.append(ch);
                    }
                }
                HirExpr subGrad =
                        HirAdContext.tensorEinsum(
                                lhsChars + "->" + reducedTarget, adjOps, dt, line);
                HirExpr ones = HirAdContext.tensorOnesLike(args.get(offset + k), ek, null, line);
                emitCot.accumulate(
                        offset + k,
                        () ->
                                HirAdContext.tensorEinsum(
                                        reducedTarget + "," + targetLabels + "->" + targetLabels,
                                        List.of(subGrad, ones),
                                        dt,
                                        line));
            }
        }
    }
}
