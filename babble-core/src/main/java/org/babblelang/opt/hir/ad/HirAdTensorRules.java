package org.babblelang.opt.hir.ad;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.analysis.model.TensorCallPlan.OpKind;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.runtime.jvm.BabbleException;

/**
 * Analytical JVP and VJP {@link HirExpr} lowering rules for {@link HirIntrinsic.TensorOp}
 * elementwise, broadcasting, view, slice, gather/scatter, and indexing operations ({@code
 * BIP107-I4}), delegating reductions and contractions to {@link HirAdTensorContractionRules}.
 */
final class HirAdTensorRules {

    private static final double SQRT_2_OVER_PI = 0.7978845608028654;
    private static final double GELU_C = 0.044715;
    private static final double GELU_3C = 0.134145;

    private HirAdTensorRules() {}

    static boolean isFloatDtype(String dt) {
        return "float".equals(dt)
                || "double".equals(dt)
                || "float16".equals(dt)
                || "bfloat16".equals(dt);
    }

    static HirExpr tensorOpJvp(
            HirAdContext ctx,
            int fnId,
            List<HirVar> declVars,
            HirIntrinsic.TensorOp op,
            HirExpr recv,
            HirExpr dRecv,
            List<HirExpr> dims,
            List<HirExpr> args,
            List<HirExpr> dArgs,
            HirExpr primalOut,
            int line) {
        TensorCallPlan plan = op.plan();
        String dt = plan.dtypeName();
        PrimitiveKind ek = HirAdContext.primKindOfDtype(dt);
        return switch (plan.kind()) {
            case OP_SIGN -> HirAdContext.tensorZerosLike(primalOut, ek, plan.targetShape(), line);
            case OP_CONTIGUOUS, OP_HOIST_CONTIG_FLOAT, VIEW_RELABEL -> dRecv;
            case OP_CAST ->
                    isFloatDtype(dt)
                            ? HirAdContext.tensorCast(dRecv, dt, line)
                            : HirAdContext.constNull(line);
            case OP_UNARY -> unaryJvp(plan.opDetail(), recv, dRecv, primalOut, dt, ek, line);
            case OP_BINARY ->
                    binaryJvp(
                            ctx,
                            fnId,
                            declVars,
                            plan,
                            recv,
                            dRecv,
                            args.get(0),
                            dArgs.get(0),
                            primalOut,
                            dt,
                            ek,
                            line);
            case OP_CLAMP -> clampVjpX(dRecv, recv, args.get(0), args.get(1), dt, ek, line);
            case FACTORY_WHERE ->
                    HirAdContext.tensorWhere(args.get(0), dArgs.get(1), dArgs.get(2), dt, line);
            // Operations that move the elements of the receiver
            case VIEW_RESHAPE,
                    VIEW_BROADCAST,
                    VIEW_FLATTEN,
                    VIEW_TRANSPOSE,
                    VIEW_PERMUTE,
                    VIEW_UNSQUEEZE,
                    VIEW_SQUEEZE,
                    VIEW_SLICE,
                    VIEW_SLICE_MULTI,
                    VIEW_SLICE_AXIS,
                    VIEW_SELECT,
                    VIEW_INDEX,
                    VIEW_UNFOLD,
                    OP_REPEAT_INTERLEAVE,
                    OP_GATHER,
                    OP_ITEM,
                    OP_GET,
                    OP_AT,
                    OP_VIEW_BACKWARD,
                    OP_TAKE_ALONG,
                    OP_PUT_ALONG,
                    OP_RESHAPE_LIKE,
                    OP_SUM_TO ->
                    HirExpr.Intrinsic.tensorOp(plan, dRecv, dims, args, false, primalOut.meta());
            case OP_SLICE_UPDATE ->
                    HirAdContext.tensorSliceUpdate(
                            dRecv, plan.resolvedAxes()[0], args.get(1), dArgs.get(2), dt, line);
            case FACTORY_CONCAT, FACTORY_STACK -> {
                List<HirExpr> newArgs = new ArrayList<>(args.size());
                newArgs.add(args.get(0));
                for (int i = 1; i < dArgs.size(); i++) {
                    newArgs.add(dArgs.get(i));
                }
                yield HirExpr.Intrinsic.tensorOp(
                        plan,
                        null,
                        List.of(),
                        newArgs,
                        false,
                        HirAdContext.meta(line, PrimitiveKind.NONE).withUnique(true));
            }
            case OP_SCATTER_ADD ->
                    HirAdContext.tensorScatterAdd(
                            dRecv, plan.resolvedAxes()[0], args.get(1), dArgs.get(2), dt, line);
            case OP_TOPK -> {
                HirExpr topIdx = HirAdContext.tupleGet(primalOut, 1, PrimitiveKind.NONE, line);
                HirExpr dVals =
                        HirAdTensorOps.tensorTakeAlong(
                                dRecv, plan.resolvedAxes()[0], topIdx, dt, line);
                yield HirAdContext.tupleCreate(List.of(dVals, topIdx), line);
            }
            case OP_REDUCE ->
                    HirAdTensorContractionRules.reduceJvp(
                            ctx,
                            fnId,
                            declVars,
                            plan.opDetail(),
                            recv,
                            dRecv,
                            primalOut,
                            plan.resolvedAxes(),
                            plan.keepDims(),
                            dt,
                            ek,
                            line);
            case OP_MATMUL, OP_MATMUL_ACCUM -> {
                String accDt = plan.kind() == OpKind.OP_MATMUL_ACCUM ? plan.accumDtypeName() : null;
                HirExpr t1 = HirAdContext.tensorMatmul(dRecv, args.get(0), dt, accDt, line);
                HirExpr t2 = HirAdContext.tensorMatmul(recv, dArgs.get(0), dt, accDt, line);
                yield HirAdContext.tensorBinary(
                        "ADD", t1, t2, dt, plan.targetShape(), null, null, line);
            }
            case OP_DOT -> {
                TensorCallPlan dotPlan = TensorCallPlan.simple(OpKind.OP_DOT, dt, false);
                HirExpr t1 =
                        HirExpr.Intrinsic.tensorOp(
                                dotPlan,
                                dRecv,
                                List.of(),
                                List.of(args.get(0)),
                                false,
                                HirAdContext.meta(line, PrimitiveKind.NONE));
                HirExpr t2 =
                        HirExpr.Intrinsic.tensorOp(
                                dotPlan,
                                recv,
                                List.of(),
                                List.of(dArgs.get(0)),
                                false,
                                HirAdContext.meta(line, PrimitiveKind.NONE));
                yield HirAdContext.tensorBinary(
                        "ADD", t1, t2, dt, TensorShape.SCALAR, null, null, line);
            }
            case OP_DOT_SCALAR -> {
                TensorCallPlan dsPlan = TensorCallPlan.simple(OpKind.OP_DOT_SCALAR, dt, false);
                HirExpr t1 =
                        HirExpr.Intrinsic.tensorOp(
                                dsPlan,
                                dRecv,
                                List.of(),
                                List.of(args.get(0)),
                                false,
                                HirAdContext.meta(line, ek));
                HirExpr t2 =
                        HirExpr.Intrinsic.tensorOp(
                                dsPlan,
                                recv,
                                List.of(),
                                List.of(dArgs.get(0)),
                                false,
                                HirAdContext.meta(line, ek));
                yield HirAdContext.scalarBin(HirExpr.BinaryOp.ADD, t1, t2, ek, line);
            }
            case OP_MATMUL_INDEXED ->
                    HirAdContext.tensorBinary(
                            "ADD",
                            HirExpr.Intrinsic.tensorOp(
                                    plan, dRecv, dims, args, false, primalOut.meta()),
                            HirExpr.Intrinsic.tensorOp(
                                    plan,
                                    recv,
                                    dims,
                                    List.of(args.get(0), dArgs.get(1)),
                                    false,
                                    primalOut.meta()),
                            dt,
                            plan.targetShape(),
                            null,
                            null,
                            line);
            case FACTORY_EINSUM ->
                    HirAdTensorContractionRules.einsumJvp(plan.opDetail(), args, dArgs, dt, line);
            case FACTORY_FULL -> HirAdContext.tensorFull(dt, dArgs.get(0), dims, line);
            case FACTORY_OF -> HirAdContext.tensorOf(dt, dims, dArgs, line);
            default -> throw unsupported(plan, line);
        };
    }

    private static BabbleException unsupported(TensorCallPlan plan, int line) {
        return new BabbleException(
                "Cannot differentiate tensor operation " + plan.methodName() + " at line " + line);
    }

    @FunctionalInterface
    interface CotangentConsumer {
        void accumulate(int argSlot, Supplier<HirExpr> cotDelta);
    }

    static void emitTensorOpVjp(
            HirAdContext ctx,
            int fnId,
            List<HirVar> declVars,
            HirIntrinsic.TensorOp op,
            HirExpr recv,
            PrimitiveKind recvKind,
            TensorShape recvShape,
            List<HirExpr> args,
            TensorShape arg0Shape,
            HirExpr primalOut,
            HirExpr cotOut,
            List<HirExpr> bwdStmts,
            CotangentConsumer emitCot,
            int line) {
        TensorCallPlan plan = op.plan();
        String dt = plan.dtypeName();
        PrimitiveKind ek = HirAdContext.primKindOfDtype(dt);
        switch (plan.kind()) {
            case OP_SIGN -> {}
            case OP_CONTIGUOUS, OP_HOIST_CONTIG_FLOAT, VIEW_RELABEL -> {
                emitCot.accumulate(-1, () -> cotOut);
            }
            case OP_CAST -> {
                emitCot.accumulate(
                        -1,
                        () ->
                                HirAdContext.tensorCast(
                                        cotOut, HirAdTensorOps.dtypeNameOf(recvKind), line));
            }
            case OP_UNARY -> {
                emitCot.accumulate(
                        -1, () -> unaryVjp(plan.opDetail(), cotOut, recv, primalOut, dt, ek, line));
            }
            case OP_BINARY ->
                    emitBinaryVjp(
                            plan,
                            recv,
                            recvShape,
                            args.get(0),
                            arg0Shape,
                            primalOut,
                            cotOut,
                            dt,
                            ek,
                            emitCot,
                            line);
            case OP_CLAMP -> {
                emitCot.accumulate(
                        -1, () -> clampVjpX(cotOut, recv, args.get(0), args.get(1), dt, ek, line));
            }
            case FACTORY_WHERE -> {
                HirVar zVar = ctx.freshVar(fnId, "$wz", PrimitiveKind.NONE, false, declVars);
                bwdStmts.add(
                        HirAdContext.def(
                                zVar,
                                HirAdContext.tensorZerosLike(cotOut, ek, plan.targetShape(), line),
                                line));
                HirExpr rawA =
                        HirAdContext.tensorWhere(
                                args.get(0), cotOut, HirAdContext.varRead(zVar, line), dt, line);
                emitCot.accumulate(1, () -> unbroadcastToTarget(rawA, args.get(1), null, dt, line));
                HirExpr rawB =
                        HirAdContext.tensorWhere(
                                args.get(0), HirAdContext.varRead(zVar, line), cotOut, dt, line);
                emitCot.accumulate(2, () -> unbroadcastToTarget(rawB, args.get(2), null, dt, line));
            }
            case VIEW_RESHAPE, VIEW_FLATTEN, VIEW_SQUEEZE -> {
                emitCot.accumulate(
                        -1, () -> HirAdTensorOps.tensorReshapeLike(cotOut, recv, dt, line));
            }
            case VIEW_BROADCAST -> {
                emitCot.accumulate(-1, () -> unbroadcastToTarget(cotOut, recv, null, dt, line));
            }
            case VIEW_TRANSPOSE -> {
                emitCot.accumulate(
                        -1,
                        () ->
                                HirAdContext.tensorTranspose(
                                        cotOut,
                                        plan.resolvedAxes()[0],
                                        plan.resolvedAxes()[1],
                                        dt,
                                        line));
            }
            case VIEW_PERMUTE -> {
                int[] perm = plan.resolvedAxes();
                int[] inv = new int[perm.length];
                for (int i = 0; i < perm.length; i++) {
                    int p = perm[i] < 0 ? perm[i] + perm.length : perm[i];
                    inv[p] = i;
                }
                emitCot.accumulate(-1, () -> HirAdContext.tensorPermute(cotOut, inv, dt, line));
            }
            case VIEW_UNSQUEEZE -> {
                emitCot.accumulate(
                        -1,
                        () -> HirAdContext.tensorSqueeze(cotOut, plan.resolvedAxes()[0], dt, line));
            }
            case VIEW_SLICE,
                    VIEW_SLICE_MULTI,
                    VIEW_SLICE_AXIS,
                    VIEW_SELECT,
                    VIEW_INDEX,
                    VIEW_UNFOLD -> {
                emitCot.accumulate(
                        -1,
                        () -> HirAdTensorOps.tensorViewBackward(plan, recv, args, cotOut, line));
            }
            case OP_VIEW_BACKWARD -> {
                emitCot.accumulate(-1, () -> HirAdTensorOps.tensorViewOf(plan, cotOut, args, line));
            }
            case OP_TAKE_ALONG -> {
                emitCot.accumulate(
                        -1,
                        () ->
                                HirAdTensorOps.tensorPutAlong(
                                        cotOut,
                                        plan.resolvedAxes()[0],
                                        args.get(0),
                                        recv,
                                        dt,
                                        line));
            }
            case OP_PUT_ALONG -> {
                emitCot.accumulate(
                        -1,
                        () ->
                                HirAdTensorOps.tensorTakeAlong(
                                        cotOut, plan.resolvedAxes()[0], args.get(0), dt, line));
            }
            case OP_REPEAT_INTERLEAVE -> {
                // The copies of an element are a window of the output
                emitCot.accumulate(
                        -1,
                        () ->
                                HirAdContext.tensorReduce(
                                        "SUM",
                                        HirAdContext.tensorUnfold(
                                                cotOut,
                                                plan.resolvedAxes()[0],
                                                args.get(1),
                                                args.get(1),
                                                dt,
                                                line),
                                        new int[] {-1},
                                        false,
                                        dt,
                                        line));
            }
            case OP_RESHAPE_LIKE -> {
                emitCot.accumulate(
                        -1, () -> HirAdTensorOps.tensorReshapeLike(cotOut, recv, dt, line));
            }
            case OP_SUM_TO -> {
                emitCot.accumulate(-1, () -> broadcastToOut(cotOut, recv, null, dt, line));
            }
            case OP_SLICE_UPDATE -> {
                int ax = plan.resolvedAxes()[0];
                HirVar startVar = ctx.freshVar(fnId, "$suSt", PrimitiveKind.INT, false, declVars);
                HirVar endVar = ctx.freshVar(fnId, "$suEn", PrimitiveKind.INT, false, declVars);
                bwdStmts.add(
                        HirAdContext.def(
                                startVar, normalizeIndexExpr(recv, ax, args.get(1), line), line));
                bwdStmts.add(
                        HirAdContext.def(
                                endVar,
                                HirAdContext.intBin(
                                        HirExpr.BinaryOp.ADD,
                                        HirAdContext.varRead(startVar, line),
                                        HirAdContext.tensorDim(args.get(2), ax, line),
                                        line),
                                line));
                emitCot.accumulate(
                        -1,
                        () ->
                                HirAdContext.tensorSliceUpdate(
                                        cotOut,
                                        ax,
                                        HirAdContext.varRead(startVar, line),
                                        HirAdContext.tensorZerosLike(args.get(2), ek, null, line),
                                        dt,
                                        line));
                emitCot.accumulate(
                        2,
                        () ->
                                HirAdContext.tensorSlice(
                                        cotOut,
                                        ax,
                                        HirAdContext.varRead(startVar, line),
                                        HirAdContext.varRead(endVar, line),
                                        HirAdContext.constInt(1, line),
                                        dt,
                                        line));
            }
            case FACTORY_CONCAT, FACTORY_STACK ->
                    emitConcatOrStackVjp(
                            ctx,
                            fnId,
                            declVars,
                            plan.resolvedAxes()[0],
                            args,
                            cotOut,
                            dt,
                            plan.kind() == OpKind.FACTORY_STACK,
                            bwdStmts,
                            emitCot,
                            line);
            case OP_GATHER -> {
                emitCot.accumulate(
                        -1,
                        () ->
                                HirAdContext.tensorScatterAdd(
                                        HirAdContext.tensorZerosLike(recv, ek, null, line),
                                        plan.resolvedAxes()[0],
                                        args.get(1),
                                        cotOut,
                                        dt,
                                        line));
            }
            case OP_SCATTER_ADD -> {
                emitCot.accumulate(-1, () -> cotOut);
                emitCot.accumulate(
                        2,
                        () ->
                                HirAdContext.tensorGather(
                                        cotOut, plan.resolvedAxes()[0], args.get(1), dt, line));
            }
            case OP_TOPK -> {
                HirExpr gVals = HirAdContext.tupleGet(cotOut, 0, PrimitiveKind.NONE, line);
                HirExpr topIdx = HirAdContext.tupleGet(primalOut, 1, PrimitiveKind.NONE, line);
                emitCot.accumulate(
                        -1,
                        () ->
                                HirAdTensorOps.tensorPutAlong(
                                        gVals, plan.resolvedAxes()[0], topIdx, recv, dt, line));
            }
            case OP_REDUCE -> {
                emitCot.accumulate(
                        -1,
                        () ->
                                HirAdTensorContractionRules.reduceVjp(
                                        ctx,
                                        fnId,
                                        declVars,
                                        plan.opDetail(),
                                        recv,
                                        primalOut,
                                        cotOut,
                                        plan.resolvedAxes(),
                                        plan.keepDims(),
                                        dt,
                                        ek,
                                        line));
            }
            case OP_MATMUL, OP_MATMUL_ACCUM ->
                    HirAdTensorContractionRules.emitMatmulVjp(
                            recv,
                            recvShape,
                            args.get(0),
                            arg0Shape,
                            cotOut,
                            dt,
                            plan.accumDtypeName(),
                            emitCot,
                            line);
            case OP_MATMUL_INDEXED ->
                    HirAdTensorContractionRules.emitMatmulIndexedVjp(
                            recv, args.get(0), args.get(1), cotOut, ek, dt, emitCot, line);
            case OP_DOT -> {
                HirVar sVar = ctx.freshVar(fnId, "$dotG", ek, false, declVars);
                bwdStmts.add(
                        HirAdContext.def(sVar, HirAdContext.tensorItem(cotOut, ek, line), line));
                emitCot.accumulate(
                        -1,
                        () ->
                                HirAdContext.tensorBinaryScalar(
                                        "MUL",
                                        args.get(0),
                                        HirAdContext.varRead(sVar, line),
                                        dt,
                                        false,
                                        line));
                emitCot.accumulate(
                        0,
                        () ->
                                HirAdContext.tensorBinaryScalar(
                                        "MUL",
                                        recv,
                                        HirAdContext.varRead(sVar, line),
                                        dt,
                                        false,
                                        line));
            }
            case OP_DOT_SCALAR -> {
                emitCot.accumulate(
                        -1,
                        () ->
                                HirAdContext.tensorBinaryScalar(
                                        "MUL", args.get(0), cotOut, dt, false, line));
                emitCot.accumulate(
                        0,
                        () ->
                                HirAdContext.tensorBinaryScalar(
                                        "MUL", recv, cotOut, dt, false, line));
            }
            case FACTORY_EINSUM ->
                    HirAdTensorContractionRules.emitEinsumVjp(
                            plan.opDetail(), args, cotOut, dt, emitCot, line);
            case OP_ITEM -> {
                emitCot.accumulate(-1, () -> HirAdContext.tensorFull(dt, cotOut, List.of(), line));
            }
            case OP_GET, OP_AT -> {
                emitCot.accumulate(
                        -1,
                        () ->
                                buildGetOneHotVjp(
                                        ctx, fnId, declVars, recv, args, cotOut, dt, ek, line));
            }
            case FACTORY_FULL -> {
                emitCot.accumulate(
                        0,
                        () ->
                                HirAdContext.tensorItem(
                                        HirAdContext.tensorReduce(
                                                "SUM", cotOut, null, false, dt, line),
                                        ek,
                                        line));
            }
            case FACTORY_OF -> {
                HirVar flatG = ctx.freshVar(fnId, "$ofG", PrimitiveKind.NONE, false, declVars);
                bwdStmts.add(
                        HirAdContext.def(
                                flatG,
                                HirAdContext.tensorReshape(
                                        cotOut,
                                        List.of(HirAdContext.constInt(args.size(), line)),
                                        dt,
                                        line),
                                line));
                for (int k = 0; k < args.size(); k++) {
                    int i = k;
                    emitCot.accumulate(
                            i,
                            () ->
                                    HirAdContext.tensorGet(
                                            HirAdContext.varRead(flatG, line),
                                            List.of(HirAdContext.constInt(i, line)),
                                            ek,
                                            line));
                }
            }
            default -> throw unsupported(plan, line);
        }
    }

    private static HirExpr unaryJvp(
            String op, HirExpr x, HirExpr dx, HirExpr y, String dt, PrimitiveKind ek, int line) {
        return "NEG".equals(op)
                ? HirAdContext.tensorUnary("NEG", dx, dt, line)
                : HirAdContext.tensorBinary(
                        "MUL",
                        dx,
                        unaryDerivativeFactor(op, x, y, dt, ek, line),
                        dt,
                        null,
                        null,
                        null,
                        line);
    }

    private static HirExpr unaryVjp(
            String op, HirExpr g, HirExpr x, HirExpr y, String dt, PrimitiveKind ek, int line) {
        return "NEG".equals(op)
                ? HirAdContext.tensorUnary("NEG", g, dt, line)
                : HirAdContext.tensorBinary(
                        "MUL",
                        g,
                        unaryDerivativeFactor(op, x, y, dt, ek, line),
                        dt,
                        null,
                        null,
                        null,
                        line);
    }

    private static HirExpr unaryDerivativeFactor(
            String op, HirExpr x, HirExpr y, String dt, PrimitiveKind ek, int line) {
        HirExpr zero = HirAdContext.constFloatScalar(0.0, ek, line);
        HirExpr one = HirAdContext.constFloatScalar(1.0, ek, line);
        HirExpr half = HirAdContext.constFloatScalar(0.5, ek, line);
        return switch (op) {
            case "ABS" -> HirAdContext.tensorUnary("SIGN", x, dt, line);
            case "EXP" -> y;
            case "LOG" -> HirAdContext.tensorBinaryScalar("DIV", x, one, dt, true, line);
            case "SQRT" ->
                    HirAdContext.tensorBinaryScalar(
                            "DIV",
                            HirAdContext.tensorBinaryScalar(
                                    "MUL",
                                    y,
                                    HirAdContext.constFloatScalar(2.0, ek, line),
                                    dt,
                                    false,
                                    line),
                            one,
                            dt,
                            true,
                            line);
            case "RSQRT" -> {
                HirExpr y2 = HirAdContext.tensorBinary("MUL", y, y, dt, null, null, null, line);
                HirExpr y3 = HirAdContext.tensorBinary("MUL", y2, y, dt, null, null, null, line);
                yield HirAdContext.tensorBinaryScalar(
                        "MUL", y3, HirAdContext.constFloatScalar(-0.5, ek, line), dt, false, line);
            }
            case "SIN" -> HirAdContext.tensorUnary("COS", x, dt, line);
            case "COS" ->
                    HirAdContext.tensorUnary(
                            "NEG", HirAdContext.tensorUnary("SIN", x, dt, line), dt, line);
            case "TANH" -> {
                HirExpr y2 = HirAdContext.tensorBinary("MUL", y, y, dt, null, null, null, line);
                yield HirAdContext.tensorBinaryScalar("SUB", y2, one, dt, true, line);
            }
            case "SIGMOID" ->
                    HirAdContext.tensorBinary(
                            "MUL",
                            y,
                            HirAdContext.tensorBinaryScalar("SUB", y, one, dt, true, line),
                            dt,
                            null,
                            null,
                            null,
                            line);
            case "SILU" -> {
                HirExpr sig = HirAdContext.tensorUnary("SIGMOID", x, dt, line);
                HirExpr omS = HirAdContext.tensorBinaryScalar("SUB", sig, one, dt, true, line);
                HirExpr inner =
                        HirAdContext.tensorBinaryScalar(
                                "ADD",
                                HirAdContext.tensorBinary(
                                        "MUL", x, omS, dt, null, null, null, line),
                                one,
                                dt,
                                false,
                                line);
                yield HirAdContext.tensorBinary("MUL", sig, inner, dt, null, null, null, line);
            }
            case "GELU" -> {
                HirExpr x2 = HirAdContext.tensorBinary("MUL", x, x, dt, null, null, null, line);
                HirExpr x3 = HirAdContext.tensorBinary("MUL", x2, x, dt, null, null, null, line);
                HirExpr inner =
                        HirAdContext.tensorBinaryScalar(
                                "MUL",
                                HirAdContext.tensorBinary(
                                        "ADD",
                                        x,
                                        HirAdContext.tensorBinaryScalar(
                                                "MUL",
                                                x3,
                                                HirAdContext.constFloatScalar(GELU_C, ek, line),
                                                dt,
                                                false,
                                                line),
                                        dt,
                                        null,
                                        null,
                                        null,
                                        line),
                                HirAdContext.constFloatScalar(SQRT_2_OVER_PI, ek, line),
                                dt,
                                false,
                                line);
                HirExpr t = HirAdContext.tensorUnary("TANH", inner, dt, line);
                HirExpr sech2 =
                        HirAdContext.tensorBinaryScalar(
                                "SUB",
                                HirAdContext.tensorBinary("MUL", t, t, dt, null, null, null, line),
                                one,
                                dt,
                                true,
                                line);
                HirExpr dInner =
                        HirAdContext.tensorBinaryScalar(
                                "MUL",
                                HirAdContext.tensorBinaryScalar(
                                        "ADD",
                                        HirAdContext.tensorBinaryScalar(
                                                "MUL",
                                                x2,
                                                HirAdContext.constFloatScalar(GELU_3C, ek, line),
                                                dt,
                                                false,
                                                line),
                                        one,
                                        dt,
                                        false,
                                        line),
                                HirAdContext.constFloatScalar(SQRT_2_OVER_PI, ek, line),
                                dt,
                                false,
                                line);
                HirExpr term1 =
                        HirAdContext.tensorBinaryScalar(
                                "MUL",
                                HirAdContext.tensorBinaryScalar("ADD", t, one, dt, false, line),
                                half,
                                dt,
                                false,
                                line);
                HirExpr term2 =
                        HirAdContext.tensorBinaryScalar(
                                "MUL",
                                HirAdContext.tensorBinary(
                                        "MUL",
                                        x,
                                        HirAdContext.tensorBinary(
                                                "MUL", sech2, dInner, dt, null, null, null, line),
                                        dt,
                                        null,
                                        null,
                                        null,
                                        line),
                                half,
                                dt,
                                false,
                                line);
                yield HirAdContext.tensorBinary("ADD", term1, term2, dt, null, null, null, line);
            }
            case "RELU" ->
                    HirAdContext.tensorCast(
                            HirAdContext.tensorBinaryScalar("GT", x, zero, "bool", false, line),
                            dt,
                            line);
            default -> HirAdContext.tensorZerosLike(x, ek, null, line);
        };
    }

    private static HirExpr clampVjpX(
            HirExpr g, HirExpr x, HirExpr lo, HirExpr hi, String dt, PrimitiveKind ek, int line) {
        HirExpr geLo =
                HirAdContext.tensorCast(
                        HirAdContext.tensorBinaryScalar(
                                "GE",
                                x,
                                HirAdContext.coerceToKind(lo, ek, line),
                                "bool",
                                false,
                                line),
                        dt,
                        line);
        HirExpr leHi =
                HirAdContext.tensorCast(
                        HirAdContext.tensorBinaryScalar(
                                "LE",
                                x,
                                HirAdContext.coerceToKind(hi, ek, line),
                                "bool",
                                false,
                                line),
                        dt,
                        line);
        return HirAdContext.tensorBinary(
                "MUL",
                g,
                HirAdContext.tensorBinary("MUL", geLo, leHi, dt, null, null, null, line),
                dt,
                null,
                null,
                null,
                line);
    }

    private static HirExpr binaryJvp(
            HirAdContext ctx,
            int fnId,
            List<HirVar> declVars,
            TensorCallPlan plan,
            HirExpr left,
            HirExpr dLeft,
            HirExpr right,
            HirExpr dRight,
            HirExpr y,
            String dt,
            PrimitiveKind ek,
            int line) {
        if (!isFloatDtype(dt)) {
            return HirAdContext.constNull(line);
        }
        List<HirExpr> stmts = new ArrayList<>();
        HirVar yVar = ctx.freshVar(fnId, "$bjY", PrimitiveKind.NONE, false, declVars);
        stmts.add(HirAdContext.def(yVar, y, line));
        HirExpr yRef = HirAdContext.varRead(yVar, line);
        HirExpr a =
                plan.scalarOnLeft()
                        ? expandScalarLike(left, yRef, dt, line)
                        : broadcastToOut(left, yRef, plan.leftBroadcastMap(), dt, line);
        HirExpr da =
                plan.scalarOnLeft()
                        ? expandScalarLike(dLeft, yRef, dt, line)
                        : broadcastToOut(dLeft, yRef, plan.leftBroadcastMap(), dt, line);
        HirExpr b =
                plan.scalarOnRight()
                        ? expandScalarLike(right, yRef, dt, line)
                        : broadcastToOut(right, yRef, plan.rightBroadcastMap(), dt, line);
        HirExpr db =
                plan.scalarOnRight()
                        ? expandScalarLike(dRight, yRef, dt, line)
                        : broadcastToOut(dRight, yRef, plan.rightBroadcastMap(), dt, line);
        HirExpr res =
                switch (plan.opDetail()) {
                    case "ADD" ->
                            HirAdContext.tensorBinary("ADD", da, db, dt, null, null, null, line);
                    case "SUB" ->
                            HirAdContext.tensorBinary("SUB", da, db, dt, null, null, null, line);
                    case "MUL" ->
                            HirAdContext.tensorBinary(
                                    "ADD",
                                    HirAdContext.tensorBinary(
                                            "MUL", da, b, dt, null, null, null, line),
                                    HirAdContext.tensorBinary(
                                            "MUL", a, db, dt, null, null, null, line),
                                    dt,
                                    null,
                                    null,
                                    null,
                                    line);
                    case "DIV" ->
                            HirAdContext.tensorBinary(
                                    "DIV",
                                    HirAdContext.tensorBinary(
                                            "SUB",
                                            HirAdContext.tensorBinary(
                                                    "MUL", da, b, dt, null, null, null, line),
                                            HirAdContext.tensorBinary(
                                                    "MUL", a, db, dt, null, null, null, line),
                                            dt,
                                            null,
                                            null,
                                            null,
                                            line),
                                    HirAdContext.tensorBinary(
                                            "MUL", b, b, dt, null, null, null, line),
                                    dt,
                                    null,
                                    null,
                                    null,
                                    line);
                    case "POW" ->
                            HirAdContext.tensorBinary(
                                    "ADD",
                                    HirAdContext.tensorBinary(
                                            "MUL",
                                            da,
                                            powPartialLeft(a, b, dt, ek, line),
                                            dt,
                                            null,
                                            null,
                                            null,
                                            line),
                                    HirAdContext.tensorBinary(
                                            "MUL",
                                            db,
                                            powPartialRight(a, yRef, dt, ek, line),
                                            dt,
                                            null,
                                            null,
                                            null,
                                            line),
                                    dt,
                                    null,
                                    null,
                                    null,
                                    line);
                    case "MAX", "MIN" -> {
                        HirExpr mL =
                                minMaxLeftWeight("MAX".equals(plan.opDetail()), a, b, dt, ek, line);
                        HirExpr mR =
                                HirAdContext.tensorBinaryScalar(
                                        "SUB",
                                        mL,
                                        HirAdContext.constFloatScalar(1.0, ek, line),
                                        dt,
                                        true,
                                        line);
                        yield HirAdContext.tensorBinary(
                                "ADD",
                                HirAdContext.tensorBinary(
                                        "MUL", da, mL, dt, null, null, null, line),
                                HirAdContext.tensorBinary(
                                        "MUL", db, mR, dt, null, null, null, line),
                                dt,
                                null,
                                null,
                                null,
                                line);
                    }
                    default -> HirAdContext.tensorZerosLike(yRef, ek, null, line);
                };
        stmts.add(res);
        return HirAdContext.block(stmts, List.of(), PrimitiveKind.NONE, line);
    }

    private static void emitBinaryVjp(
            TensorCallPlan plan,
            HirExpr left,
            TensorShape leftShape,
            HirExpr right,
            TensorShape rightShape,
            HirExpr y,
            HirExpr g,
            String dt,
            PrimitiveKind ek,
            CotangentConsumer emitCot,
            int line) {
        if (!isFloatDtype(dt)) {
            return;
        }
        String op = plan.opDetail();
        TensorShape outShape = plan.targetShape();
        boolean sameLeft =
                plan.leftBroadcastMap() == null && isStaticallySameShape(leftShape, outShape);
        boolean sameRight =
                plan.rightBroadcastMap() == null && isStaticallySameShape(rightShape, outShape);
        HirExpr aFull =
                plan.scalarOnLeft()
                        ? expandScalarLike(left, y, dt, line)
                        : (sameLeft
                                ? left
                                : broadcastToOut(left, y, plan.leftBroadcastMap(), dt, line));
        HirExpr bFull =
                plan.scalarOnRight()
                        ? expandScalarLike(right, y, dt, line)
                        : (sameRight
                                ? right
                                : broadcastToOut(right, y, plan.rightBroadcastMap(), dt, line));
        HirExpr dlRaw =
                switch (op) {
                    case "ADD", "SUB" -> g;
                    case "MUL" ->
                            HirAdContext.tensorBinary("MUL", g, bFull, dt, null, null, null, line);
                    case "DIV" ->
                            HirAdContext.tensorBinary("DIV", g, bFull, dt, null, null, null, line);
                    case "POW" ->
                            HirAdContext.tensorBinary(
                                    "MUL",
                                    g,
                                    powPartialLeft(aFull, bFull, dt, ek, line),
                                    dt,
                                    null,
                                    null,
                                    null,
                                    line);
                    case "MAX", "MIN" ->
                            HirAdContext.tensorBinary(
                                    "MUL",
                                    g,
                                    minMaxLeftWeight("MAX".equals(op), aFull, bFull, dt, ek, line),
                                    dt,
                                    null,
                                    null,
                                    null,
                                    line);
                    default -> HirAdContext.tensorZerosLike(g, ek, null, line);
                };
        emitCot.accumulate(
                -1,
                () ->
                        plan.scalarOnLeft()
                                ? HirAdContext.tensorItem(
                                        HirAdContext.tensorReduce(
                                                "SUM", dlRaw, null, false, dt, line),
                                        ek,
                                        line)
                                : (sameLeft
                                        ? dlRaw
                                        : unbroadcastToTarget(
                                                dlRaw, left, plan.leftBroadcastMap(), dt, line)));
        HirExpr drRaw =
                switch (op) {
                    case "ADD" -> g;
                    case "SUB" -> HirAdContext.tensorUnary("NEG", g, dt, line);
                    case "MUL" ->
                            HirAdContext.tensorBinary("MUL", g, aFull, dt, null, null, null, line);
                    case "DIV" ->
                            HirAdContext.tensorUnary(
                                    "NEG",
                                    HirAdContext.tensorBinary(
                                            "DIV",
                                            HirAdContext.tensorBinary(
                                                    "MUL", g, aFull, dt, null, null, null, line),
                                            HirAdContext.tensorBinary(
                                                    "MUL", bFull, bFull, dt, null, null, null,
                                                    line),
                                            dt,
                                            null,
                                            null,
                                            null,
                                            line),
                                    dt,
                                    line);
                    case "POW" ->
                            HirAdContext.tensorBinary(
                                    "MUL",
                                    g,
                                    powPartialRight(aFull, y, dt, ek, line),
                                    dt,
                                    null,
                                    null,
                                    null,
                                    line);
                    case "MAX", "MIN" -> {
                        HirExpr wL = minMaxLeftWeight("MAX".equals(op), aFull, bFull, dt, ek, line);
                        HirExpr wR =
                                HirAdContext.tensorBinaryScalar(
                                        "SUB",
                                        wL,
                                        HirAdContext.constFloatScalar(1.0, ek, line),
                                        dt,
                                        true,
                                        line);
                        yield HirAdContext.tensorBinary("MUL", g, wR, dt, null, null, null, line);
                    }
                    default -> HirAdContext.tensorZerosLike(g, ek, null, line);
                };
        emitCot.accumulate(
                0,
                () ->
                        plan.scalarOnRight()
                                ? HirAdContext.tensorItem(
                                        HirAdContext.tensorReduce(
                                                "SUM", drRaw, null, false, dt, line),
                                        ek,
                                        line)
                                : (sameRight
                                        ? drRaw
                                        : unbroadcastToTarget(
                                                drRaw, right, plan.rightBroadcastMap(), dt, line)));
    }

    private static HirExpr powPartialLeft(
            HirExpr a, HirExpr b, String dt, PrimitiveKind ek, int line) {
        HirExpr bm1 =
                HirAdContext.tensorBinaryScalar(
                        "ADD", b, HirAdContext.constFloatScalar(-1.0, ek, line), dt, false, line);
        return HirAdContext.tensorBinary(
                "MUL",
                b,
                HirAdContext.tensorBinary("POW", a, bm1, dt, null, null, null, line),
                dt,
                null,
                null,
                null,
                line);
    }

    private static HirExpr powPartialRight(
            HirExpr a, HirExpr y, String dt, PrimitiveKind ek, int line) {
        HirExpr zero = HirAdContext.constFloatScalar(0.0, ek, line);
        HirExpr pos = HirAdContext.tensorBinaryScalar("GT", a, zero, "bool", false, line);
        HirExpr safeA =
                HirAdContext.tensorWhere(
                        pos, a, HirAdContext.tensorOnesLike(a, ek, null, line), dt, line);
        HirExpr safeLog =
                HirAdContext.tensorWhere(
                        pos,
                        HirAdContext.tensorUnary("LOG", safeA, dt, line),
                        HirAdContext.tensorZerosLike(a, ek, null, line),
                        dt,
                        line);
        return HirAdContext.tensorBinary("MUL", y, safeLog, dt, null, null, null, line);
    }

    private static HirExpr minMaxLeftWeight(
            boolean isMax, HirExpr a, HirExpr b, String dt, PrimitiveKind ek, int line) {
        HirExpr strict =
                HirAdContext.tensorCast(
                        HirAdContext.tensorBinary(
                                isMax ? "GT" : "LT", a, b, "bool", null, null, null, line),
                        dt,
                        line);
        HirExpr tie =
                HirAdContext.tensorBinaryScalar(
                        "MUL",
                        HirAdContext.tensorCast(
                                HirAdContext.tensorBinary(
                                        "EQ", a, b, "bool", null, null, null, line),
                                dt,
                                line),
                        HirAdContext.constFloatScalar(0.5, ek, line),
                        dt,
                        false,
                        line);
        return HirAdContext.tensorBinary("ADD", strict, tie, dt, null, null, null, line);
    }

    static HirExpr expandScalarLike(HirExpr scalar, HirExpr likeTensor, String dt, int line) {
        PrimitiveKind ek = HirAdContext.primKindOfDtype(dt);
        return HirAdContext.tensorBinaryScalar(
                "ADD",
                HirAdContext.tensorZerosLike(likeTensor, ek, null, line),
                scalar,
                dt,
                false,
                line);
    }

    static boolean isStaticallySameShape(TensorShape a, TensorShape b) {
        if (a == null
                || b == null
                || !a.isFixedRank()
                || !b.isFixedRank()
                || a.fixedRank() != b.fixedRank()) {
            return false;
        }
        for (int i = 0; i < a.fixedRank(); i++) {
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

    static HirExpr broadcastToOut(
            HirExpr val, HirExpr outLike, int[] bcastMap, String dt, int line) {
        PrimitiveKind ek = HirAdContext.primKindOfDtype(dt);
        int[] leftIdMap = null;
        if (bcastMap != null) {
            leftIdMap = new int[bcastMap.length];
            for (int i = 0; i < bcastMap.length; i++) {
                leftIdMap[i] = i;
            }
        }
        return HirAdContext.tensorBinary(
                "ADD",
                HirAdContext.tensorZerosLike(outLike, ek, null, line),
                val,
                dt,
                null,
                leftIdMap,
                bcastMap,
                line);
    }

    /** Sums {@code grad} over the axes that a broadcast of {@code target} added or stretched. */
    static HirExpr unbroadcastToTarget(
            HirExpr grad, HirExpr target, int[] axisMap, String dt, int line) {
        HirExpr cur = grad;
        if (axisMap != null) {
            // axisMap[i] is the axis of target that axis i of grad comes from, or -1
            int[] order = new int[axisMap.length];
            int kept = 0;
            for (int ax = axisMap.length - 1; ax >= 0; ax--) {
                if (axisMap[ax] < 0) {
                    cur = HirAdContext.tensorReduce("SUM", cur, new int[] {ax}, false, dt, line);
                }
            }
            for (int from : axisMap) {
                if (from >= 0) {
                    order[from] = kept++;
                }
            }
            order = Arrays.copyOf(order, kept);
            if (!isIdentity(order)) {
                cur = HirAdContext.tensorPermute(cur, order, dt, line);
            }
        }
        return HirAdTensorOps.tensorSumTo(cur, target, dt, line);
    }

    private static boolean isIdentity(int[] order) {
        for (int i = 0; i < order.length; i++) {
            if (order[i] != i) {
                return false;
            }
        }
        return true;
    }

    private static HirExpr normalizeIndexExpr(HirExpr tensor, int axis, HirExpr idx, int line) {
        return new HirExpr.If(
                HirAdContext.intBin(HirExpr.BinaryOp.LT, idx, HirAdContext.constInt(0, line), line),
                HirAdContext.intBin(
                        HirExpr.BinaryOp.ADD,
                        idx,
                        HirAdContext.tensorDim(tensor, axis, line),
                        line),
                HirAdContext.coerceToKind(idx, PrimitiveKind.INT, line),
                HirAdContext.meta(line, PrimitiveKind.INT));
    }

    private static void emitConcatOrStackVjp(
            HirAdContext ctx,
            int fnId,
            List<HirVar> declVars,
            int axis,
            List<HirExpr> args,
            HirExpr cotOut,
            String dt,
            boolean isStack,
            List<HirExpr> bwdStmts,
            CotangentConsumer emitCot,
            int line) {
        if (isStack) {
            for (int k = 1; k < args.size(); k++) {
                int i = k;
                emitCot.accumulate(
                        i,
                        () ->
                                HirAdContext.tensorIndex(
                                        cotOut,
                                        axis,
                                        HirAdContext.constInt(i - 1, line),
                                        dt,
                                        line));
            }
            return;
        }
        HirVar off = ctx.freshVar(fnId, "$catOff", PrimitiveKind.INT, true, declVars);
        bwdStmts.add(HirAdContext.def(off, HirAdContext.constInt(0, line), line));
        for (int k = 1; k < args.size(); k++) {
            int i = k;
            HirVar nextOff = ctx.freshVar(fnId, "$catNxt", PrimitiveKind.INT, false, declVars);
            bwdStmts.add(
                    HirAdContext.def(
                            nextOff,
                            HirAdContext.intBin(
                                    HirExpr.BinaryOp.ADD,
                                    HirAdContext.varRead(off, line),
                                    HirAdContext.tensorDim(args.get(i), axis, line),
                                    line),
                            line));
            emitCot.accumulate(
                    i,
                    () ->
                            HirAdContext.tensorSlice(
                                    cotOut,
                                    axis,
                                    HirAdContext.varRead(off, line),
                                    HirAdContext.varRead(nextOff, line),
                                    HirAdContext.constInt(1, line),
                                    dt,
                                    line));
            bwdStmts.add(HirAdContext.assign(off, HirAdContext.varRead(nextOff, line), line));
        }
    }

    private static HirExpr buildGetOneHotVjp(
            HirAdContext ctx,
            int fnId,
            List<HirVar> declVars,
            HirExpr recv,
            List<HirExpr> coords,
            HirExpr cotScalar,
            String dt,
            PrimitiveKind ek,
            int line) {
        List<HirExpr> stmts = new ArrayList<>();
        HirVar rVar = ctx.freshVar(fnId, "$goR", PrimitiveKind.NONE, false, declVars);
        stmts.add(HirAdContext.def(rVar, recv, line));
        HirExpr rRef = HirAdContext.varRead(rVar, line);
        HirExpr flat = HirAdContext.constInt(0, line);
        for (int d = 0; d < coords.size(); d++) {
            HirExpr normC = normalizeIndexExpr(rRef, d, coords.get(d), line);
            flat =
                    d == 0
                            ? normC
                            : HirAdContext.intBin(
                                    HirExpr.BinaryOp.ADD,
                                    HirAdContext.intBin(
                                            HirExpr.BinaryOp.MUL,
                                            flat,
                                            HirAdContext.tensorDim(rRef, d, line),
                                            line),
                                    normC,
                                    line);
        }
        HirVar flatIdx = ctx.freshVar(fnId, "$goIdx", PrimitiveKind.INT, false, declVars);
        stmts.add(HirAdContext.def(flatIdx, flat, line));
        HirExpr z1d =
                HirAdContext.tensorZeros(
                        dt,
                        List.of(
                                HirAdContext.coerceToKind(
                                        HirAdContext.tensorSize(rRef, line),
                                        PrimitiveKind.INT,
                                        line)),
                        line);
        HirExpr idxT =
                HirAdContext.tensorOf(
                        "int",
                        List.of(HirAdContext.constInt(1, line)),
                        List.of(HirAdContext.varRead(flatIdx, line)),
                        line);
        HirExpr srcT =
                HirAdContext.tensorOf(
                        dt,
                        List.of(HirAdContext.constInt(1, line)),
                        List.of(HirAdContext.coerceToKind(cotScalar, ek, line)),
                        line);
        HirExpr scattered1d = HirAdContext.tensorScatterAdd(z1d, 0, idxT, srcT, dt, line);
        List<HirExpr> rDims = new ArrayList<>(coords.size());
        for (int d = 0; d < coords.size(); d++) {
            rDims.add(HirAdContext.tensorDim(rRef, d, line));
        }
        stmts.add(
                coords.isEmpty()
                        ? HirAdContext.tensorFull(dt, cotScalar, List.of(), line)
                        : HirAdContext.tensorReshape(scattered1d, rDims, dt, line));
        return HirAdContext.block(stmts, List.of(), PrimitiveKind.NONE, line);
    }
}
