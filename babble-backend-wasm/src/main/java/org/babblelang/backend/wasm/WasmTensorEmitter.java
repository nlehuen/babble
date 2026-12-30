package org.babblelang.backend.wasm;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.analysis.model.TensorCallPlan.OpKind;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.runtime.wasm.WasmGpuMatmulGen;
import org.babblelang.runtime.wasm.WasmGpuTensorGen;
import org.babblelang.runtime.wasm.WasmRuntimeGen;
import org.babblelang.runtime.wasm.WasmTensorAdOpsGen;
import org.babblelang.runtime.wasm.WasmTensorCoreGen;
import org.babblelang.runtime.wasm.WasmTensorOpsGen;
import org.babblelang.runtime.wasm.WasmTensorViewGen;

/**
 * Emits WebAssembly 3.0 WasmGC code for structured {@link HirIntrinsic.TensorOp} and {@link
 * HirExpr.TensorFusedKernel} nodes ({@code BIP033-I3}–{@code P5}).
 */
final class WasmTensorEmitter {
    /** Stands for {@code ...} in an einsum spec, as one character. */
    private static final String ELLIPSIS = "\u0001";

    private static final int NO_SYMBOL = -1;

    private final WasmFuncEmitter fn;
    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;
    private final org.babblelang.runtime.wasm.WasmArrayOpsGen arrOps;
    private final WasmTensorCoreGen core;
    private final WasmTensorViewGen views;
    private final WasmTensorOpsGen ops;
    private final org.babblelang.runtime.wasm.WasmNdSeqBridgeGen ndBridge;
    private final WasmGpuTensorGen gpuTensor;
    private final WasmGpuMatmulGen gpuMatmul;
    private final WasmTensorAdOpsGen adOps;

    WasmTensorEmitter(WasmProgramLinker linker, WasmFuncEmitter fn) {
        this.fn = fn;
        this.ts = linker.types();
        this.rt = linker.runtime();
        this.arrOps = linker.arrays();
        this.core = linker.tensorCore();
        this.views = linker.tensorViews();
        this.ops = linker.tensorOps();
        this.ndBridge = linker.ndSeqBridge();
        this.gpuTensor = linker.gpuTensor();
        this.gpuMatmul = linker.gpuMatmul();
        this.adOps = linker.tensorAdOps();
    }

    void emitTensorOp(HirExpr.Intrinsic in, HirIntrinsic.TensorOp op) {
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        WasmCodeBuilder c = ctx.code;
        TensorCallPlan plan = op.plan();
        HirExpr target = in.receiver();
        List<HirExpr> dims = op.dims(in.args());
        List<HirExpr> args = op.callArgs(in.args());
        int line = in.meta().line();

        switch (plan.kind()) {
            case FACTORY_ZEROS -> {
                c.i32Const(WasmTensorCoreGen.dtypeCode(plan.dtypeName()));
                emitIntArray(dims);
                c.call(core.fnZeros);
            }
            case FACTORY_ONES -> {
                c.i32Const(WasmTensorCoreGen.dtypeCode(plan.dtypeName()));
                emitIntArray(dims);
                c.call(core.fnOnes);
            }
            case FACTORY_EYE -> {
                c.i32Const(WasmTensorCoreGen.dtypeCode(plan.dtypeName()));
                emitIntArray(dims);
                c.call(core.fnEye);
            }
            case FACTORY_FULL -> {
                c.i32Const(WasmTensorCoreGen.dtypeCode(plan.dtypeName()));
                fn.emitBoxed(args.get(0));
                emitIntArray(dims);
                c.call(core.fnFull);
            }
            case FACTORY_OF -> {
                c.i32Const(WasmTensorCoreGen.dtypeCode(plan.dtypeName()));
                emitIntArray(dims);
                emitBoxedArray(args);
                c.i32Const(plan.nestedOf() ? 1 : 0);
                c.call(core.fnOf);
            }
            case FACTORY_ARANGE -> {
                if (args.size() == 1) {
                    c.i32Const(0);
                    fn.emitAs(args.get(0), PrimitiveKind.INT);
                    c.i32Const(1);
                } else if (args.size() == 2) {
                    fn.emitAs(args.get(0), PrimitiveKind.INT);
                    fn.emitAs(args.get(1), PrimitiveKind.INT);
                    c.i32Const(1);
                } else {
                    fn.emitAs(args.get(0), PrimitiveKind.INT);
                    fn.emitAs(args.get(1), PrimitiveKind.INT);
                    fn.emitAs(args.get(2), PrimitiveKind.INT);
                }
                c.call(core.fnArange);
            }
            case FACTORY_RAND -> {
                c.i32Const(WasmTensorCoreGen.dtypeCode(plan.dtypeName()));
                emitIntArray(dims);
                if (args.isEmpty()) {
                    c.refNull(ts.anyType);
                } else {
                    fn.emitBoxed(args.get(0));
                }
                c.call(core.fnRand);
            }
            case FACTORY_FROM_ARRAY, FACTORY_FROM_UNIQUE -> {
                c.i32Const(WasmTensorCoreGen.dtypeCode(plan.dtypeName()));
                fn.emitBoxed(args.get(0));
                emitIntArray(dims);
                c.i32Const(plan.kind() == OpKind.FACTORY_FROM_UNIQUE ? 1 : 0);
                c.call(core.fnFromArray);
            }
            case FACTORY_FROM_MMAP -> emitFromMmap(dims, args, plan);
            case FACTORY_BUILDER -> {
                c.i32Const(WasmTensorCoreGen.dtypeCode(plan.dtypeName()));
                emitIntArray(dims);
                c.call(core.fnBuilderNew);
            }
            case FACTORY_CONCAT, FACTORY_STACK -> {
                c.i32Const(plan.resolvedAxes()[0]);
                emitBoxedArray(args.subList(1, args.size()));
                c.call(plan.kind() == OpKind.FACTORY_CONCAT ? views.fnConcat : views.fnStack);
            }
            case FACTORY_WHERE -> {
                emitTensor(args.get(0));
                emitTensor(args.get(1));
                emitTensor(args.get(2));
                c.call(gpuTensor != null ? gpuTensor.selectReduce.ensureGpuWhere() : views.fnWhere);
            }
            case FACTORY_EINSUM -> emitEinsum(args, plan);
            // Metadata
            case META_RANK -> {
                emitTensor(target);
                c.structGet(ts.tensorType, 1).arrayLen();
                ctx.stackKind = PrimitiveKind.INT;
                return;
            }
            case META_SIZE -> {
                emitTensor(target);
                c.structGet(ts.tensorType, 1)
                        .call(core.fnTotalSize)
                        .op(WasmInstr.SimpleOp.I64_EXTEND_I32_S);
                ctx.stackKind = PrimitiveKind.LONG;
                return;
            }
            case META_DIM -> {
                int ax = plan.resolvedAxes() != null ? plan.resolvedAxes()[0] : -999;
                int tLoc = ctx.newLocal("$tDim", WasmValType.ref(ts.tensorType));
                int shLoc = ctx.newLocal("$tDimSh", WasmValType.ref(ts.i32ArrType));
                int axLoc = ctx.newLocal("$tDimAx", WasmValType.I32);
                emitTensor(target);
                c.localTee(tLoc).structGet(ts.tensorType, 1).localSet(shLoc);
                if (ax != -999) {
                    c.i32Const(ax).localSet(axLoc);
                } else {
                    fn.emitAs(args.get(0), PrimitiveKind.INT);
                    c.localSet(axLoc);
                }
                c.localGet(axLoc).i32Const(0).op(WasmInstr.SimpleOp.I32_LT_S).if_();
                c.localGet(axLoc)
                        .localGet(shLoc)
                        .arrayLen()
                        .op(WasmInstr.SimpleOp.I32_ADD)
                        .localSet(axLoc)
                        .end();
                c.localGet(shLoc).localGet(axLoc).arrayGet(ts.i32ArrType);
                ctx.stackKind = PrimitiveKind.INT;
                return;
            }
            case META_SHAPE -> {
                emitTensor(target);
                c.call(core.fnShapeList);
            }
            case META_DTYPE -> {
                emitTensor(target);
                c.structGet(ts.tensorType, 0).call(core.fnDtypeName);
            }
            case META_IS_CONTIGUOUS -> {
                emitTensor(target);
                c.call(core.fnIsContig);
                ctx.stackKind = PrimitiveKind.BOOL;
                return;
            }
            // Views
            case VIEW_RELABEL -> emitTensor(target);
            case VIEW_RESHAPE -> {
                emitTensor(target);
                emitIntArray(dims);
                c.call(views.fnReshape);
            }
            case VIEW_BROADCAST -> {
                emitTensor(target);
                emitIntArray(dims);
                c.call(views.fnBroadcast);
            }
            case VIEW_FLATTEN -> {
                emitTensor(target);
                int[] axes = plan.resolvedAxes();
                c.i32Const(axes != null && axes.length >= 1 ? axes[0] : 0);
                c.i32Const(axes != null && axes.length >= 2 ? axes[1] : -1);
                c.call(views.fnFlatten);
            }
            case VIEW_TRANSPOSE -> {
                emitTensor(target);
                int[] axes = plan.resolvedAxes();
                c.i32Const(axes[0]).i32Const(axes[1]).call(views.fnTranspose);
            }
            case VIEW_PERMUTE -> {
                emitTensor(target);
                emitConstIntArray(plan.resolvedAxes());
                c.call(views.fnPermute);
            }
            case VIEW_UNSQUEEZE -> {
                emitTensor(target);
                c.i32Const(plan.resolvedAxes()[0]).call(views.fnUnsqueeze);
            }
            case VIEW_SQUEEZE -> {
                emitTensor(target);
                int ax =
                        plan.resolvedAxes() != null && plan.resolvedAxes().length > 0
                                ? plan.resolvedAxes()[0]
                                : -999;
                c.i32Const(ax).call(views.fnSqueeze);
            }
            case VIEW_SLICE,
                    VIEW_SLICE_MULTI,
                    VIEW_SLICE_AXIS,
                    VIEW_SELECT,
                    VIEW_INDEX,
                    VIEW_UNFOLD -> {
                emitTensor(target);
                emitViewOfStackTop(plan.kind(), plan.resolvedAxes(), args, line);
            }
            // Readout
            case OP_GET -> {
                emitTensor(target);
                emitIntArray(args);
                c.call(core.fnGet);
                unboxIfNeeded(in.meta().kind(), line);
                return;
            }
            case OP_AT -> {
                emitTensor(target);
                emitIntArray(args);
                c.i32Const(line).call(ndBridge.fnTensorAt);
                unboxIfNeeded(in.meta().kind(), line);
                return;
            }
            case OP_ITEM -> {
                emitTensor(target);
                c.call(core.fnItem);
                unboxIfNeeded(in.meta().kind(), line);
                return;
            }
            // Updates
            case OP_CONTIGUOUS -> {
                emitTensor(target);
                c.call(
                        gpuTensor != null
                                ? gpuTensor.ensureGpuContiguousOrCpu()
                                : views.fnContiguous);
            }
            case OP_AS_SLICE -> {
                emitTensor(target);
                c.call(ndBridge.fnTensorAsSlice);
            }
            case OP_TO_ARRAY -> emitTensorToArray(target, plan);
            case OP_TO_LIST -> emitTensorToList(target);
            case OP_COPY_TO -> emitTensorCopyTo(target, args, plan, line);
            case OP_COPY_TO_SLICE -> {
                emitTensor(target);
                fn.emitBoxed(args.get(0));
                c.i32Const(line).call(ndBridge.fnTensorCopyToSlice);
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
                return;
            }
            case OP_REPEAT_INTERLEAVE -> {
                emitTensor(target);
                c.i32Const(plan.resolvedAxes()[0]);
                fn.emitAs(args.get(1), PrimitiveKind.INT);
                c.call(views.fnRepeatInterleave);
            }
            case OP_SLICE_UPDATE -> {
                emitTensor(target);
                c.i32Const(plan.resolvedAxes()[0]);
                fn.emitAs(args.get(1), PrimitiveKind.INT);
                emitTensor(args.get(2));
                c.i32Const(op.reuseFirstUnique() ? 1 : 0);
                c.call(
                        gpuTensor != null
                                ? gpuTensor.selectReduce.ensureGpuSliceUpdate()
                                : views.fnSliceUpdate);
            }
            case OP_WITH_DIMS -> {
                int tLoc = ctx.newLocal("$wdT", WasmValType.ref(ts.tensorType));
                int fnLoc = ctx.newLocal("$wdFn", WasmValType.ref(ts.fnBaseType));
                emitTensor(target);
                c.localSet(tLoc);
                fn.emitBoxed(args.get(0));
                c.refCast(ts.fnBaseType).localSet(fnLoc);
                c.localGet(fnLoc)
                        .localGet(tLoc)
                        .arrayNewFixed(ts.anyArrType, 1)
                        .refNull(ts.anyArrType)
                        .localGet(fnLoc)
                        .structGet(ts.fnBaseType, 0)
                        .callRef(ts.genericCallSigType);
                unboxIfNeeded(in.meta().kind(), line);
                return;
            }
            // Elementwise & reductions & contractions
            case OP_UNARY -> {
                emitTensor(target);
                c.i32Const(WasmTensorOpsGen.unaryOpCode(plan.opDetail()));
                c.i32Const(op.reuseFirstUnique() ? 1 : 0);
                c.call(gpuTensor != null ? gpuTensor.ensureGpuUnary() : ops.fnUnary);
            }
            case OP_SIGN -> {
                emitTensor(target);
                c.i32Const(op.reuseFirstUnique() ? 1 : 0);
                c.call(adOps.ensureSign());
            }
            case OP_BINARY -> {
                int opCode = WasmTensorOpsGen.binaryOpCode(plan.opDetail());
                if (plan.scalarOnLeft() || plan.scalarOnRight()) {
                    if (plan.scalarOnLeft()) {
                        emitTensor(args.get(0));
                        fn.emitBoxed(target);
                    } else {
                        emitTensor(target);
                        fn.emitBoxed(args.get(0));
                    }
                    c.i32Const(opCode)
                            .i32Const(plan.scalarOnLeft() ? 1 : 0)
                            .i32Const(op.reuseFirstUnique() ? 1 : 0)
                            .call(
                                    gpuTensor != null
                                            ? gpuTensor.ensureGpuBinaryScalar()
                                            : ops.fnBinaryScalar);
                } else {
                    emitTensor(target);
                    emitTensor(args.get(0));
                    c.i32Const(opCode);
                    if (plan.leftBroadcastMap() != null) {
                        emitConstIntArray(plan.leftBroadcastMap());
                        emitConstIntArray(plan.rightBroadcastMap());
                        c.i32Const(plan.leftBroadcastMap().length);
                    } else {
                        c.refNull(ts.i32ArrType).refNull(ts.i32ArrType).i32Const(0);
                    }
                    c.i32Const(op.reuseFirstUnique() ? 1 : 0);
                    c.call(gpuTensor != null ? gpuTensor.ensureGpuBinary() : ops.fnBinary);
                }
            }
            case OP_CLAMP -> {
                emitTensor(target);
                fn.emitBoxed(args.get(0));
                fn.emitBoxed(args.get(1));
                c.i32Const(op.reuseFirstUnique() ? 1 : 0)
                        .call(gpuTensor != null ? gpuTensor.ensureGpuClamp() : ops.norm.fnClamp);
            }
            case OP_REDUCE -> {
                emitTensor(target);
                c.i32Const(WasmTensorOpsGen.reduceOpCode(plan.opDetail()));
                emitConstIntArray(plan.resolvedAxes() != null ? plan.resolvedAxes() : new int[0]);
                c.i32Const(plan.keepDims() ? 1 : 0);
                c.call(gpuTensor != null ? gpuTensor.selectReduce.ensureGpuReduce() : ops.fnReduce);
            }
            case OP_TOPK -> {
                emitTensor(target);
                c.i32Const(plan.resolvedAxes()[0]);
                fn.emitAs(args.get(1), PrimitiveKind.INT);
                c.call(gpuTensor != null ? gpuTensor.selectReduce.ensureGpuTopk() : ops.fnTopk);
            }
            case OP_GATHER -> {
                emitTensor(target);
                c.i32Const(plan.resolvedAxes()[0]);
                emitTensor(args.get(1));
                c.call(
                        gpuTensor != null
                                ? gpuTensor.selectReduce.ensureGpuGather()
                                : views.fnGather);
            }
            case OP_SCATTER_ADD -> {
                emitTensor(target);
                c.i32Const(plan.resolvedAxes()[0]);
                emitTensor(args.get(1));
                emitTensor(args.get(2));
                c.i32Const(op.reuseFirstUnique() ? 1 : 0);
                c.call(adOps.ensureScatterAdd());
            }
            case OP_VIEW_BACKWARD -> {
                int base = ctx.newLocal("$vbBase", WasmValType.ref(ts.tensorType));
                emitTensor(args.get(0));
                c.localTee(base).structGet(ts.tensorType, 0);
                c.localGet(base).structGet(ts.tensorType, 1).call(core.fnZeros).localTee(base);
                c.localGet(base);
                emitViewOfStackTop(
                        OpKind.valueOf(plan.opDetail()),
                        plan.resolvedAxes(),
                        args.subList(1, args.size()),
                        line);
                emitTensor(target);
                c.call(adOps.ensureAddIntoView());
            }
            case OP_TAKE_ALONG, OP_PUT_ALONG -> {
                emitTensor(target);
                emitTensor(args.get(args.size() - 1));
                c.structGet(ts.tensorType, 1);
                c.i32Const(plan.resolvedAxes()[0]);
                emitTensor(args.get(0));
                c.i32Const(plan.kind() == OpKind.OP_PUT_ALONG ? 1 : 0);
                c.call(adOps.ensureMoveAlong());
            }
            case OP_ZERO_TANGENT -> {
                fn.emitBoxed(args.get(0));
                c.call(adOps.ensureZeroTangent());
            }
            case OP_RESHAPE_LIKE -> {
                emitTensor(target);
                emitTensor(args.get(0));
                c.structGet(ts.tensorType, 1).call(views.fnReshape);
            }
            case OP_SUM_TO -> {
                emitTensor(target);
                emitTensor(args.get(0));
                c.structGet(ts.tensorType, 1);
                c.call(
                        adOps.ensureSumTo(
                                gpuTensor != null
                                        ? gpuTensor.selectReduce.ensureGpuReduce()
                                        : ops.fnReduce));
            }
            case OP_CAST -> {
                emitTensor(target);
                c.i32Const(WasmTensorCoreGen.dtypeCode(plan.dtypeName()));
                c.call(gpuTensor != null ? gpuTensor.selectReduce.ensureGpuCast() : views.fnCast);
            }
            case OP_MATMUL -> {
                ops.markMatmulUsed();
                emitTensor(target);
                emitTensor(args.get(0));
                c.i32Const(-1).call(gpuMatmul != null ? gpuMatmul.ensureGpuMatmul() : ops.fnMatmul);
            }
            case OP_MATMUL_ACCUM -> {
                ops.markMatmulUsed();
                emitTensor(target);
                emitTensor(args.get(0));
                c.i32Const(WasmTensorCoreGen.dtypeCode(plan.accumDtypeName()))
                        .call(gpuMatmul != null ? gpuMatmul.ensureGpuMatmul() : ops.fnMatmul);
            }
            case OP_MATMUL_INDEXED -> {
                ops.markMatmulUsed();
                emitTensor(target);
                emitTensor(args.get(0));
                emitTensor(args.get(1));
                c.i32Const(
                                plan.accumDtypeName() != null
                                        ? WasmTensorCoreGen.dtypeCode(plan.accumDtypeName())
                                        : -1)
                        .call(
                                gpuMatmul != null
                                        ? gpuMatmul.ensureGpuMatmulIndexed()
                                        : ops.norm.fnMatmulIndexed);
            }
            case OP_MATMUL_MULTI -> {
                ops.markMatmulUsed();
                boolean hasBiases = "biases".equals(plan.opDetail());
                int k = hasBiases ? args.size() / 2 : args.size();
                for (int i = 0; i < k; i++) {
                    emitTensor(args.get(i));
                }
                c.arrayNewFixed(ts.anyArrType, k);
                emitTensor(target);
                if (hasBiases) {
                    for (int i = k; i < args.size(); i++) {
                        HirExpr b = args.get(i);
                        if (b instanceof HirExpr.Const cst && cst.value() == null) {
                            c.refNull(ts.tensorType);
                        } else {
                            emitTensor(b);
                        }
                    }
                    c.arrayNewFixed(ts.anyArrType, k);
                } else {
                    c.refNull(ts.anyArrType);
                }
                c.i32Const(
                        plan.accumDtypeName() != null
                                ? WasmTensorCoreGen.dtypeCode(plan.accumDtypeName())
                                : -1);
                c.call(
                                gpuMatmul != null
                                        ? gpuMatmul.ensureGpuMatmulMulti()
                                        : ops.norm.fnMatmulMulti)
                        .structNew(ts.tupleType);
            }
            case OP_MATMUL_MULTI_GET -> {
                fn.emitBoxed(target);
                c.refCast(ts.tupleType).structGet(ts.tupleType, 0);
                fn.emitAs(args.get(0), PrimitiveKind.INT);
                c.arrayGet(ts.anyArrType).refCast(ts.tensorType);
            }
            case OP_DOT -> {
                ops.markMatmulUsed();
                emitTensor(target);
                emitTensor(args.get(0));
                c.call(ops.fnDot);
            }
            case OP_DOT_SCALAR -> {
                ops.markMatmulUsed();
                emitTensor(target);
                emitTensor(args.get(0));
                c.call(ops.fnDotScalar);
                unboxIfNeeded(in.meta().kind(), line);
                return;
            }
            case OP_RMS_NORM, OP_RMS_NORM_DIV -> {
                emitTensor(target);
                emitNullableTensor(args.get(0));
                fn.emitAs(args.get(1), PrimitiveKind.DOUBLE);
                emitConstIntArray(plan.resolvedAxes() != null ? plan.resolvedAxes() : new int[0]);
                c.i32Const(plan.keepDims() ? 1 : 0);
                c.i32Const("addsOne".equals(plan.opDetail()) ? 1 : 0);
                c.i32Const(plan.kind() == OpKind.OP_RMS_NORM_DIV ? 1 : 0);
                c.call(gpuMatmul != null ? gpuMatmul.norm.ensureGpuRmsNorm() : ops.norm.fnRmsNorm);
            }
            case OP_LAYER_NORM -> {
                emitTensor(target);
                emitNullableTensor(args.get(0));
                emitNullableTensor(args.get(1));
                fn.emitAs(args.get(2), PrimitiveKind.DOUBLE);
                emitConstIntArray(plan.resolvedAxes() != null ? plan.resolvedAxes() : new int[0]);
                c.i32Const(plan.keepDims() ? 1 : 0);
                c.i32Const("div".equals(plan.opDetail()) ? 1 : 0);
                c.call(
                        gpuMatmul != null
                                ? gpuMatmul.norm.ensureGpuLayerNorm()
                                : ops.norm.fnLayerNorm);
            }
            case OP_SOFTMAX -> {
                emitTensor(target);
                emitConstIntArray(plan.resolvedAxes() != null ? plan.resolvedAxes() : new int[0]);
                c.i32Const(plan.keepDims() ? 1 : 0);
                c.call(gpuMatmul != null ? gpuMatmul.norm.ensureGpuSoftmax() : ops.norm.fnSoftmax);
            }
            case OP_ADD_RMS_NORM, OP_ADD_RMS_NORM_DIV -> {
                emitTensor(target);
                emitTensor(args.get(0));
                emitNullableTensor(args.get(1));
                fn.emitAs(args.get(2), PrimitiveKind.DOUBLE);
                emitConstIntArray(plan.resolvedAxes() != null ? plan.resolvedAxes() : new int[0]);
                c.i32Const(plan.keepDims() ? 1 : 0);
                c.i32Const("addsOne".equals(plan.opDetail()) ? 1 : 0);
                c.i32Const(plan.kind() == OpKind.OP_ADD_RMS_NORM_DIV ? 1 : 0);
                c.i32Const(op.reuseFirstUnique() ? 1 : 0);
                c.call(
                        gpuMatmul != null
                                ? gpuMatmul.norm.ensureGpuAddRmsNorm()
                                : ops.fused.fnAddRmsNorm);
            }
            case OP_ADD_RMS_NORM_PAIR, OP_ADD_RMS_NORM_DIV_PAIR -> {
                emitTensor(target);
                emitTensor(args.get(0));
                emitNullableTensor(args.get(1));
                fn.emitAs(args.get(2), PrimitiveKind.DOUBLE);
                emitConstIntArray(plan.resolvedAxes() != null ? plan.resolvedAxes() : new int[0]);
                c.i32Const(plan.keepDims() ? 1 : 0);
                c.i32Const(TensorCallPlan.hasDetailFlag(plan.opDetail(), "addsOne") ? 1 : 0);
                c.i32Const(plan.kind() == OpKind.OP_ADD_RMS_NORM_DIV_PAIR ? 1 : 0);
                c.i32Const(op.reuseFirstUnique() ? 1 : 0);
                c.call(
                                gpuMatmul != null
                                        ? gpuMatmul.norm.ensureGpuAddRmsNormPair()
                                        : ops.fused.fnAddRmsNormPair)
                        .structNew(ts.tupleType);
            }
            case OP_ADD_LAYER_NORM -> {
                emitTensor(target);
                emitTensor(args.get(0));
                emitNullableTensor(args.get(1));
                emitNullableTensor(args.get(2));
                fn.emitAs(args.get(3), PrimitiveKind.DOUBLE);
                emitConstIntArray(plan.resolvedAxes() != null ? plan.resolvedAxes() : new int[0]);
                c.i32Const(plan.keepDims() ? 1 : 0);
                c.i32Const("div".equals(plan.opDetail()) ? 1 : 0);
                c.i32Const(op.reuseFirstUnique() ? 1 : 0);
                c.call(
                        gpuMatmul != null
                                ? gpuMatmul.norm.ensureGpuAddLayerNorm()
                                : ops.fused.fnAddLayerNorm);
            }
            case OP_ADD_LAYER_NORM_PAIR -> {
                emitTensor(target);
                emitTensor(args.get(0));
                emitNullableTensor(args.get(1));
                emitNullableTensor(args.get(2));
                fn.emitAs(args.get(3), PrimitiveKind.DOUBLE);
                emitConstIntArray(plan.resolvedAxes() != null ? plan.resolvedAxes() : new int[0]);
                c.i32Const(plan.keepDims() ? 1 : 0);
                c.i32Const("div".equals(plan.opDetail()) ? 1 : 0);
                c.i32Const(op.reuseFirstUnique() ? 1 : 0);
                c.call(
                                gpuMatmul != null
                                        ? gpuMatmul.norm.ensureGpuAddLayerNormPair()
                                        : ops.fused.fnAddLayerNormPair)
                        .structNew(ts.tupleType);
            }
            case OP_TENSOR_PAIR_GET -> {
                fn.emitBoxed(target);
                c.refCast(ts.tupleType).structGet(ts.tupleType, 0);
                fn.emitAs(args.get(0), PrimitiveKind.INT);
                c.arrayGet(ts.anyArrType).refCast(ts.tensorType);
            }
            case OP_MATMUL_NT -> {
                ops.markMatmulNtUsed();
                emitTensor(target);
                emitTensor(args.get(0));
                c.i32Const(
                        plan.accumDtypeName() != null
                                ? WasmTensorCoreGen.dtypeCode(plan.accumDtypeName())
                                : -1);
                c.call(gpuMatmul != null ? gpuMatmul.ensureGpuMatmulNT() : ops.fused.fnMatmulNT);
            }
            case OP_MATMUL_TN -> {
                ops.markMatmulUsed();
                emitTensor(target);
                emitTensor(args.get(0));
                c.i32Const(
                        plan.accumDtypeName() != null
                                ? WasmTensorCoreGen.dtypeCode(plan.accumDtypeName())
                                : -1);
                c.call(gpuMatmul != null ? gpuMatmul.ensureGpuMatmulTN() : ops.fused.fnMatmulTN);
            }
            case OP_MATMUL_BIAS -> {
                ops.markMatmulUsed();
                emitTensor(target);
                emitTensor(args.get(0));
                emitTensor(args.get(1));
                c.i32Const(
                        plan.accumDtypeName() != null
                                ? WasmTensorCoreGen.dtypeCode(plan.accumDtypeName())
                                : -1);
                c.call(
                        gpuMatmul != null
                                ? gpuMatmul.ensureGpuMatmulBias()
                                : ops.fused.fnMatmulBias);
            }
            case OP_MATMUL_SCALE -> {
                ops.markMatmulUsed();
                emitTensor(target);
                emitTensor(args.get(0));
                fn.emitBoxed(args.get(1));
                c.i32Const(
                        plan.accumDtypeName() != null
                                ? WasmTensorCoreGen.dtypeCode(plan.accumDtypeName())
                                : -1);
                c.call(
                        gpuMatmul != null
                                ? gpuMatmul.ensureGpuMatmulScale()
                                : ops.fused.fnMatmulScale);
            }
            case OP_LOG_SOFTMAX -> {
                emitTensor(target);
                emitConstIntArray(plan.resolvedAxes() != null ? plan.resolvedAxes() : new int[0]);
                c.i32Const(plan.keepDims() ? 1 : 0);
                c.i32Const("logOfSoftmax".equals(plan.opDetail()) ? 1 : 0);
                c.call(
                        gpuMatmul != null
                                ? gpuMatmul.norm.ensureGpuLogSoftmax()
                                : ops.fused.fnLogSoftmax);
            }
            case OP_FLASH_ATTENTION -> {
                ops.markMatmulNtUsed();
                emitTensor(target);
                emitTensor(args.get(0));
                emitTensor(args.get(1));
                emitNullableTensor(args.get(2));
                fn.emitBoxed(args.get(3));
                int scaleMode =
                        "preScaleQ".equals(plan.opDetail())
                                ? 1
                                : ("unscaled".equals(plan.opDetail()) ? 2 : 0);
                c.i32Const(scaleMode);
                c.call(
                        gpuMatmul != null
                                ? gpuMatmul.attn.ensureGpuFlashAttention()
                                : ops.fused.fnFlashAttention);
            }
            case OP_HOIST_CONTIG_FLOAT -> {
                int rank =
                        plan.resolvedAxes() != null && plan.resolvedAxes().length > 0
                                ? plan.resolvedAxes()[0]
                                : 1;
                int tLoc = ctx.newLocal("$hcT", WasmValType.ref(ts.tensorType));
                emitTensor(target);
                c.localSet(tLoc);
                c.localGet(tLoc)
                        .structGet(ts.tensorType, 0)
                        .i32Const(WasmTensorCoreGen.DT_FLOAT)
                        .op(WasmInstr.SimpleOp.I32_EQ)
                        .localGet(tLoc)
                        .structGet(ts.tensorType, 3)
                        .i64Const(0L)
                        .op(WasmInstr.SimpleOp.I64_EQ)
                        .op(WasmInstr.SimpleOp.I32_AND)
                        .localGet(tLoc)
                        .structGet(ts.tensorType, 1)
                        .arrayLen()
                        .i32Const(rank)
                        .op(WasmInstr.SimpleOp.I32_EQ)
                        .op(WasmInstr.SimpleOp.I32_AND)
                        .localGet(tLoc)
                        .call(core.fnIsContig)
                        .op(WasmInstr.SimpleOp.I32_AND);
                c.if_(ts.anyRef());
                c.globalGet(fn.linker().arrays().gTdFloat).refAsNonNull().i32Const(0);
                if (core.gpuRuntime() != null) {
                    c.i32Const(WasmTensorCoreGen.DT_FLOAT)
                            .localGet(tLoc)
                            .structGet(ts.tensorType, 5)
                            .call(core.gpuRuntime().ensureHostDataHelper())
                            .refCast(ts.f32ArrType);
                } else {
                    c.localGet(tLoc).structGet(ts.tensorType, 5).refCast(ts.f32ArrType);
                }
                c.structNew(ts.floatArrayType);
                c.else_();
                c.refNull(ts.anyType);
                c.end();
                ctx.stackKind = PrimitiveKind.NONE;
                return;
            }
            case OP_GET_HOISTED_FLOAT -> {
                emitGetHoistedFloat(target, args, plan, line);
                return;
            }
            // Builder
            case BUILDER_FILL -> {
                emitBuilder(target);
                fn.emitBoxed(args.get(0));
                c.call(core.fnBuilderFill);
            }
            case BUILDER_SET -> {
                emitBuilder(target);
                emitIntArray(args.subList(0, args.size() - 1));
                fn.emitBoxed(args.get(args.size() - 1));
                c.call(core.fnBuilderSet);
            }
            case BUILDER_BUILD -> {
                emitBuilder(target);
                c.call(core.fnBuilderBuild);
            }
            case BUILDER_SHAPE -> {
                emitBuilder(target);
                c.call(core.fnBuilderShape);
            }
        }
        ctx.stackKind = in.meta().kind();
    }

    void emitTensorFusedKernel(HirExpr.TensorFusedKernel fk) {
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        WasmCodeBuilder c = ctx.code;
        int nInputs = fk.inputs().size();
        int[] inLocs = new int[nInputs];
        boolean[] isScalarIn = new boolean[nInputs];
        for (int i = 0; i < nInputs; i++) {
            HirExpr inExpr = fk.inputs().get(i);
            if (inExpr.meta().kind() != PrimitiveKind.NONE) {
                isScalarIn[i] = true;
                inLocs[i] = ctx.newLocal("$fkSc" + i, WasmValType.refNull(ts.anyType));
                fn.emitBoxed(inExpr);
                c.localSet(inLocs[i]);
            } else {
                inLocs[i] = ctx.newLocal("$fkIn" + i, WasmValType.ref(ts.tensorType));
                emitTensor(inExpr);
                c.localSet(inLocs[i]);
            }
        }
        Runnable emitSteps =
                () -> {
                    int fnUnary = gpuTensor != null ? gpuTensor.ensureGpuUnary() : ops.fnUnary;
                    int fnClamp = gpuTensor != null ? gpuTensor.ensureGpuClamp() : ops.norm.fnClamp;
                    int fnBinSc =
                            gpuTensor != null
                                    ? gpuTensor.ensureGpuBinaryScalar()
                                    : ops.fnBinaryScalar;
                    int fnBin = gpuTensor != null ? gpuTensor.ensureGpuBinary() : ops.fnBinary;
                    List<HirExpr.FusedTensorStep> steps = fk.steps();
                    int[] lastUse = new int[nInputs + steps.size()];
                    java.util.Arrays.fill(lastUse, -1);
                    for (int s = 0; s < steps.size(); s++) {
                        HirExpr.FusedTensorStep st = steps.get(s);
                        lastUse[st.leftRef()] = s;
                        if (!st.isUnary()) {
                            lastUse[st.rightRef()] = s;
                        }
                        if (st.isTernary()) {
                            lastUse[st.thirdRef()] = s;
                        }
                    }
                    int[] stepLocs = new int[steps.size()];
                    for (int s = 0; s < steps.size(); s++) {
                        HirExpr.FusedTensorStep st = steps.get(s);
                        stepLocs[s] = ctx.newLocal("$fkSt" + s, WasmValType.ref(ts.tensorType));
                        if (st.isUnary()) {
                            boolean isLastUse = lastUse[st.leftRef()] == s;
                            boolean reuse =
                                    isLastUse
                                            && (st.leftRef() >= nInputs
                                                    || (st.leftRef() == 0
                                                            && !isScalarIn[0]
                                                            && fk.reuseFirstUnique()));
                            loadStepRef(c, inLocs, stepLocs, st.leftRef());
                            c.i32Const(WasmTensorOpsGen.unaryOpCode(st.op()))
                                    .i32Const(reuse ? 1 : 0)
                                    .call(fnUnary)
                                    .localSet(stepLocs[s]);
                        } else if (st.isTernary() && "CLAMP".equals(st.op())) {
                            boolean isLastUse = lastUse[st.leftRef()] == s;
                            boolean reuse =
                                    isLastUse
                                            && (st.leftRef() >= nInputs
                                                    || (st.leftRef() == 0
                                                            && !isScalarIn[0]
                                                            && fk.reuseFirstUnique()));
                            loadStepRef(c, inLocs, stepLocs, st.leftRef());
                            c.localGet(inLocs[st.rightRef()])
                                    .localGet(inLocs[st.thirdRef()])
                                    .i32Const(reuse ? 1 : 0)
                                    .call(fnClamp)
                                    .localSet(stepLocs[s]);
                        } else {
                            boolean leftScalar = st.leftRef() < nInputs && isScalarIn[st.leftRef()];
                            boolean rightScalar =
                                    st.rightRef() < nInputs && isScalarIn[st.rightRef()];
                            if (leftScalar) {
                                boolean isLastUse = lastUse[st.rightRef()] == s;
                                boolean reuse =
                                        isLastUse
                                                && (st.rightRef() >= nInputs
                                                        || (st.rightRef() == 0
                                                                && !isScalarIn[0]
                                                                && fk.reuseFirstUnique()));
                                loadStepRef(c, inLocs, stepLocs, st.rightRef());
                                c.localGet(inLocs[st.leftRef()])
                                        .i32Const(WasmTensorOpsGen.binaryOpCode(st.op()))
                                        .i32Const(1)
                                        .i32Const(reuse ? 1 : 0)
                                        .call(fnBinSc)
                                        .localSet(stepLocs[s]);
                            } else if (rightScalar) {
                                boolean isLastUse = lastUse[st.leftRef()] == s;
                                boolean reuse =
                                        isLastUse
                                                && (st.leftRef() >= nInputs
                                                        || (st.leftRef() == 0
                                                                && !isScalarIn[0]
                                                                && fk.reuseFirstUnique()));
                                loadStepRef(c, inLocs, stepLocs, st.leftRef());
                                c.localGet(inLocs[st.rightRef()])
                                        .i32Const(WasmTensorOpsGen.binaryOpCode(st.op()))
                                        .i32Const(0)
                                        .i32Const(reuse ? 1 : 0)
                                        .call(fnBinSc)
                                        .localSet(stepLocs[s]);
                            } else {
                                boolean isLastUse =
                                        lastUse[st.leftRef()] == s && st.rightRef() != st.leftRef();
                                boolean reuse =
                                        isLastUse
                                                && (st.leftRef() >= nInputs
                                                        || (st.leftRef() == 0
                                                                && !isScalarIn[0]
                                                                && fk.reuseFirstUnique()));
                                loadStepRef(c, inLocs, stepLocs, st.leftRef());
                                loadStepRef(c, inLocs, stepLocs, st.rightRef());
                                c.i32Const(WasmTensorOpsGen.binaryOpCode(st.op()))
                                        .refNull(ts.i32ArrType)
                                        .refNull(ts.i32ArrType)
                                        .i32Const(0)
                                        .i32Const(reuse ? 1 : 0)
                                        .call(fnBin)
                                        .localSet(stepLocs[s]);
                            }
                        }
                    }
                    c.localGet(stepLocs[steps.size() - 1]);
                };
        if (gpuTensor != null) {
            gpuTensor.emitFusedKernelOrFallback(fn, fk, inLocs, isScalarIn, emitSteps);
            return;
        }
        emitSteps.run();
        ctx.stackKind = PrimitiveKind.NONE;
    }

    private void loadStepRef(WasmCodeBuilder c, int[] inLocs, int[] stepLocs, int ref) {
        if (ref < inLocs.length) {
            c.localGet(inLocs[ref]);
        } else {
            c.localGet(stepLocs[ref - inLocs.length]);
        }
    }

    private void emitFromMmap(List<HirExpr> dims, List<HirExpr> args, TensorCallPlan plan) {
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        WasmCodeBuilder c = ctx.code;
        int regLoc = ctx.newLocal("$mmReg", ts.anyRef());
        int offLoc = ctx.newLocal("$mmOff", WasmValType.I64);
        int fmtLoc = ctx.newLocal("$mmFmt", WasmValType.ref(ts.stringType));
        int shLoc = ctx.newLocal("$mmSh", WasmValType.ref(ts.i32ArrType));
        int szLoc = ctx.newLocal("$mmSz", WasmValType.I32);
        int fnLoc = ctx.newLocal("$mmFn", WasmValType.refNull(ts.fnBaseType));
        int byteLenLoc = ctx.newLocal("$mmBLen", WasmValType.I32);
        int rawBytes = ctx.newLocal("$mmRaw", WasmValType.ref(ts.i8ArrType));
        int bytesWrap = ctx.newLocal("$mmBytes", WasmValType.ref(ts.byteArrayType));

        fn.emitBoxed(args.get(0));
        c.localSet(regLoc);
        fn.emitAs(args.get(1), PrimitiveKind.LONG);
        c.localSet(offLoc);
        fn.emitBoxed(args.get(2));
        c.refCast(ts.stringType).localSet(fmtLoc);
        emitIntArray(dims);
        c.localTee(shLoc).call(core.fnTotalSize).localSet(szLoc);

        // Compute exact byte size across dense and GGML block-quantized formats
        c.localGet(fmtLoc)
                .call(core.quant.ensureFormatCodeFromStr())
                .localGet(szLoc)
                .call(core.quant.ensureFormatByteLen())
                .localTee(byteLenLoc);
        c.arrayNewDefault(ts.i8ArrType).localSet(rawBytes);
        c.globalGet(fn.linker().arrays().gTdByte)
                .refAsNonNull()
                .i32Const(0)
                .localGet(rawBytes)
                .structNew(ts.byteArrayType)
                .localSet(bytesWrap);

        // Call reg.readBytes(offset, bytesWrap, 0, byteLen)
        c.localGet(regLoc).refCast(ts.objectType);
        rt.emitStringLit(c, "readBytes");
        c.localGet(regLoc)
                .refCast(ts.objectType)
                .structGet(ts.objectType, 0)
                .structGet(ts.vtableType, 9)
                .refAsNonNull()
                .callRef(ts.getMemFnSigType)
                .refCast(ts.fnBaseType)
                .localTee(fnLoc)
                .refAsNonNull()
                .localGet(offLoc)
                .call(rt.fnBoxLong)
                .localGet(bytesWrap)
                .i32Const(0)
                .call(rt.fnBoxInt)
                .localGet(byteLenLoc)
                .call(rt.fnBoxInt)
                .arrayNewFixed(ts.anyArrType, 4)
                .refNull(ts.anyArrType)
                .localGet(fnLoc)
                .refAsNonNull()
                .structGet(ts.fnBaseType, 0)
                .callRef(ts.genericCallSigType)
                .drop();

        c.i32Const(WasmTensorCoreGen.dtypeCode(plan.dtypeName()))
                .localGet(fmtLoc)
                .localGet(rawBytes)
                .localGet(shLoc)
                .call(core.fnFromBytes);
    }

    private void emitEinsum(List<HirExpr> args, TensorCallPlan plan) {
        WasmCodeBuilder c = fn.ctx().code;
        List<HirExpr> tensorArgs = new ArrayList<>();
        for (HirExpr a : args) {
            if (!(a instanceof HirExpr.Const cst && cst.value() instanceof String)) {
                tensorArgs.add(a);
            }
        }
        String spec = plan.opDetail().replace(" ", "");
        int arrow = spec.indexOf("->");
        String lhs = arrow >= 0 ? spec.substring(0, arrow) : spec;
        String rhs = arrow >= 0 ? spec.substring(arrow + 2) : "";
        if (rhs.contains("...") && plan.targetShape() != null && plan.targetShape().isFixedRank()) {
            int batchRank = plan.targetShape().fixedRank() - (rhs.length() - 3);
            StringBuilder dots = new StringBuilder(Math.max(0, batchRank));
            for (int b = 0; b < batchRank; b++) {
                dots.append((char) ('\u0100' + b));
            }
            lhs = lhs.replace("...", dots.toString());
            rhs = rhs.replace("...", dots.toString());
        }
        // Axes whose number is only known at run time become one symbol each time: ELLIPSIS
        boolean runTimeAxes = lhs.contains("...") || rhs.contains("...");
        lhs = lhs.replace("...", ELLIPSIS);
        rhs = rhs.replace("...", ELLIPSIS);
        String[] inSpecs = lhs.split(",", -1);

        // Assign symbol IDs: output symbols get 0..outRank-1, contracted symbols get
        // outRank..totalSyms-1
        Map<Character, Integer> symIds = new LinkedHashMap<>();
        symIds.put(ELLIPSIS.charAt(0), NO_SYMBOL);
        int nextId = 0;
        for (int i = 0; i < rhs.length(); i++) {
            char ch = rhs.charAt(i);
            if (!symIds.containsKey(ch)) {
                symIds.put(ch, nextId++);
            }
        }
        int[] outSyms = rhs.chars().map(ch -> symIds.get((char) ch)).toArray();
        for (String inSpec : inSpecs) {
            for (int i = 0; i < inSpec.length(); i++) {
                char ch = inSpec.charAt(i);
                if (!symIds.containsKey(ch)) {
                    symIds.put(ch, nextId++);
                }
            }
        }
        int totalSyms = nextId;
        if (runTimeAxes) {
            emitEinsumWithRunTimeAxes(tensorArgs, inSpecs, outSyms, symIds, totalSyms);
            return;
        }
        int[] offsets = new int[inSpecs.length];
        List<Integer> axisSyms = new ArrayList<>();
        for (int k = 0; k < inSpecs.length; k++) {
            offsets[k] = axisSyms.size();
            for (int i = 0; i < inSpecs[k].length(); i++) {
                axisSyms.add(symIds.get(inSpecs[k].charAt(i)));
            }
        }
        int[] axisArr = axisSyms.stream().mapToInt(Integer::intValue).toArray();

        emitBoxedArray(tensorArgs);
        emitConstIntArray(axisArr);
        emitConstIntArray(offsets);
        ops.markMatmulUsed();
        emitConstIntArray(outSyms);
        c.i32Const(totalSyms).call(ops.fnEinsumCompiled);
    }

    /**
     * Counts the axes of each {@code ...} from the ranks of the inputs, and gives them the symbols
     * from {@code totalSyms} on. The last axes are shared when the counts differ.
     */
    private void emitEinsumWithRunTimeAxes(
            List<HirExpr> tensorArgs,
            String[] inSpecs,
            int[] outSyms,
            Map<Character, Integer> symIds,
            int totalSyms) {
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        WasmCodeBuilder c = ctx.code;
        int inputs = ctx.newLocal("$einIn", WasmValType.refNull(ts.anyArrType));
        int most = ctx.newLocal("$einMost", WasmValType.I32);
        int syms = ctx.newLocal("$einSyms", WasmValType.refNull(ts.i32ArrType));
        int out = ctx.newLocal("$einOut", WasmValType.refNull(ts.i32ArrType));
        int[] counts = new int[inSpecs.length];
        int[] starts = new int[inSpecs.length];
        emitBoxedArray(tensorArgs);
        c.localSet(inputs);
        c.i32Const(0).localSet(most);
        for (int k = 0; k < inSpecs.length; k++) {
            counts[k] = ctx.newLocal("$einCount" + k, WasmValType.I32);
            starts[k] = ctx.newLocal("$einStart" + k, WasmValType.I32);
            if (!inSpecs[k].contains(ELLIPSIS)) {
                c.i32Const(0).localSet(counts[k]);
                continue;
            }
            c.localGet(inputs).refAsNonNull().i32Const(k).arrayGet(ts.anyArrType);
            c.refCast(ts.tensorType).structGet(ts.tensorType, 1).arrayLen();
            c.i32Const(inSpecs[k].length() - 1).op(WasmInstr.SimpleOp.I32_SUB);
            c.localSet(counts[k]);
            c.localGet(counts[k]).localGet(most);
            c.localGet(counts[k]).localGet(most).op(WasmInstr.SimpleOp.I32_GT_S);
            c.select().localSet(most);
        }

        int named = 0;
        for (String inSpec : inSpecs) {
            named += inSpec.replace(ELLIPSIS, "").length();
        }
        c.i32Const(named);
        for (int count : counts) {
            c.localGet(count).op(WasmInstr.SimpleOp.I32_ADD);
        }
        c.arrayNewDefault(ts.i32ArrType).localSet(syms);
        for (int k = 0; k < inSpecs.length; k++) {
            if (k == 0) {
                c.i32Const(0);
            }
            c.localSet(starts[k]);
            c.localGet(syms).refAsNonNull().localGet(starts[k]);
            emitConstIntArray(inSpecs[k].chars().map(ch -> symIds.get((char) ch)).toArray());
            c.i32Const(NO_SYMBOL);
            c.i32Const(totalSyms).localGet(most).op(WasmInstr.SimpleOp.I32_ADD);
            c.localGet(counts[k]).op(WasmInstr.SimpleOp.I32_SUB);
            c.localGet(counts[k]).call(ops.fnEinsumSymbols);
        }
        c.drop();

        long outDots = Arrays.stream(outSyms).filter(s -> s == NO_SYMBOL).count();
        c.i32Const(outSyms.length - (int) outDots);
        if (outDots > 0) {
            c.localGet(most).op(WasmInstr.SimpleOp.I32_ADD);
        }
        c.arrayNewDefault(ts.i32ArrType).localSet(out);
        c.localGet(out).refAsNonNull().i32Const(0);
        emitConstIntArray(outSyms);
        c.i32Const(NO_SYMBOL).i32Const(totalSyms).localGet(most).call(ops.fnEinsumSymbols).drop();

        ops.markMatmulUsed();
        c.localGet(inputs).refAsNonNull().localGet(syms).refAsNonNull();
        for (int start : starts) {
            c.localGet(start);
        }
        c.arrayNewFixed(ts.i32ArrType, starts.length);
        c.localGet(out).refAsNonNull();
        c.i32Const(totalSyms).localGet(most).op(WasmInstr.SimpleOp.I32_ADD);
        c.call(ops.fnEinsumCompiled);
    }

    private void emitGetHoistedFloat(
            HirExpr target, List<HirExpr> args, TensorCallPlan plan, int line) {
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        WasmCodeBuilder c = ctx.code;
        int arity =
                plan.resolvedAxes() != null && plan.resolvedAxes().length > 0
                        ? plan.resolvedAxes()[0]
                        : 1;
        int inBoundsMask =
                plan.resolvedAxes() != null && plan.resolvedAxes().length > 1
                        ? plan.resolvedAxes()[1]
                        : 0;
        int arrRefLoc = ctx.newLocal("$hgArr", ts.anyRef());
        fn.emitBoxed(target);
        c.localSet(arrRefLoc);

        if (arity == 2) {
            int rLoc = ctx.newLocal("$hgR", WasmValType.I32);
            int cLoc = ctx.newLocal("$hgC", WasmValType.I32);
            int dim0Loc = ctx.newLocal("$hgD0", WasmValType.I32);
            int dim1Loc = ctx.newLocal("$hgD1", WasmValType.I32);
            fn.emitAs(args.get(1), PrimitiveKind.INT);
            c.localSet(rLoc);
            fn.emitAs(args.get(2), PrimitiveKind.INT);
            c.localSet(cLoc);

            c.localGet(arrRefLoc).refIsNull().if_(WasmValType.F32);
            emitTensor(args.get(0));
            c.localGet(rLoc).localGet(cLoc).arrayNewFixed(ts.i32ArrType, 2).call(core.fnGet);
            unboxIfNeeded(PrimitiveKind.FLOAT, line);
            c.else_();
            fn.emitAs(args.get(4), PrimitiveKind.INT);
            c.localSet(dim1Loc);
            if ((inBoundsMask & 3) == 3) {
                c.localGet(arrRefLoc)
                        .refCast(ts.floatArrayType)
                        .structGet(ts.floatArrayType, WasmTypeSystem.ARRAY_DATA_FIELD)
                        .localGet(rLoc)
                        .localGet(dim1Loc)
                        .op(WasmInstr.SimpleOp.I32_MUL)
                        .localGet(cLoc)
                        .op(WasmInstr.SimpleOp.I32_ADD)
                        .arrayGet(ts.f32ArrType);
            } else {
                fn.emitAs(args.get(3), PrimitiveKind.INT);
                c.localSet(dim0Loc);
                c.localGet(rLoc)
                        .i32Const(0)
                        .op(WasmInstr.SimpleOp.I32_GE_S)
                        .localGet(rLoc)
                        .localGet(dim0Loc)
                        .op(WasmInstr.SimpleOp.I32_LT_S)
                        .op(WasmInstr.SimpleOp.I32_AND)
                        .localGet(cLoc)
                        .i32Const(0)
                        .op(WasmInstr.SimpleOp.I32_GE_S)
                        .op(WasmInstr.SimpleOp.I32_AND)
                        .localGet(cLoc)
                        .localGet(dim1Loc)
                        .op(WasmInstr.SimpleOp.I32_LT_S)
                        .op(WasmInstr.SimpleOp.I32_AND)
                        .if_(WasmValType.F32);
                c.localGet(arrRefLoc)
                        .refCast(ts.floatArrayType)
                        .structGet(ts.floatArrayType, WasmTypeSystem.ARRAY_DATA_FIELD)
                        .localGet(rLoc)
                        .localGet(dim1Loc)
                        .op(WasmInstr.SimpleOp.I32_MUL)
                        .localGet(cLoc)
                        .op(WasmInstr.SimpleOp.I32_ADD)
                        .arrayGet(ts.f32ArrType);
                c.else_();
                emitTensor(args.get(0));
                c.localGet(rLoc).localGet(cLoc).arrayNewFixed(ts.i32ArrType, 2).call(core.fnGet);
                unboxIfNeeded(PrimitiveKind.FLOAT, line);
                c.end();
            }
            c.end();
        } else {
            int idxLoc = ctx.newLocal("$hgIdx", WasmValType.I32);
            int dim0Loc = ctx.newLocal("$hgD0", WasmValType.I32);
            fn.emitAs(args.get(1), PrimitiveKind.INT);
            c.localSet(idxLoc);

            c.localGet(arrRefLoc).refIsNull().if_(WasmValType.F32);
            emitTensor(args.get(0));
            c.localGet(idxLoc).arrayNewFixed(ts.i32ArrType, 1).call(core.fnGet);
            unboxIfNeeded(PrimitiveKind.FLOAT, line);
            c.else_();
            if ((inBoundsMask & 1) != 0) {
                c.localGet(arrRefLoc)
                        .refCast(ts.floatArrayType)
                        .structGet(ts.floatArrayType, WasmTypeSystem.ARRAY_DATA_FIELD)
                        .localGet(idxLoc)
                        .arrayGet(ts.f32ArrType);
            } else {
                fn.emitAs(args.get(2), PrimitiveKind.INT);
                c.localSet(dim0Loc);
                c.localGet(idxLoc)
                        .i32Const(0)
                        .op(WasmInstr.SimpleOp.I32_GE_S)
                        .localGet(idxLoc)
                        .localGet(dim0Loc)
                        .op(WasmInstr.SimpleOp.I32_LT_S)
                        .op(WasmInstr.SimpleOp.I32_AND)
                        .if_(WasmValType.F32);
                c.localGet(arrRefLoc)
                        .refCast(ts.floatArrayType)
                        .structGet(ts.floatArrayType, WasmTypeSystem.ARRAY_DATA_FIELD)
                        .localGet(idxLoc)
                        .arrayGet(ts.f32ArrType);
                c.else_();
                emitTensor(args.get(0));
                c.localGet(idxLoc).arrayNewFixed(ts.i32ArrType, 1).call(core.fnGet);
                unboxIfNeeded(PrimitiveKind.FLOAT, line);
                c.end();
            }
            c.end();
        }
        ctx.stackKind = PrimitiveKind.FLOAT;
    }

    private void emitTensor(HirExpr e) {
        fn.emitBoxed(e);
        fn.ctx().code.refCast(ts.tensorType);
    }

    private void emitNullableTensor(HirExpr e) {
        if (e == null || (e instanceof HirExpr.Const cst && cst.value() == null)) {
            fn.ctx().code.refNull(ts.tensorType);
        } else {
            fn.emitBoxed(e);
            fn.ctx().code.refCastNull(ts.tensorType);
        }
    }

    private void emitBuilder(HirExpr e) {
        fn.emitBoxed(e);
        fn.ctx().code.refCast(ts.tensorBuilderType);
    }

    private void emitIntArray(List<HirExpr> exprs) {
        WasmCodeBuilder c = fn.ctx().code;
        for (HirExpr e : exprs) {
            fn.emitAs(e, PrimitiveKind.INT);
        }
        c.arrayNewFixed(ts.i32ArrType, exprs.size());
    }

    private void emitConstIntArray(int[] vals) {
        WasmCodeBuilder c = fn.ctx().code;
        for (int v : vals) {
            c.i32Const(v);
        }
        c.arrayNewFixed(ts.i32ArrType, vals.length);
    }

    private void emitBoxedArray(List<HirExpr> exprs) {
        WasmCodeBuilder c = fn.ctx().code;
        for (HirExpr e : exprs) {
            fn.emitBoxed(e);
        }
        c.arrayNewFixed(ts.anyArrType, exprs.size());
    }

    private static PrimitiveKind primitiveKindOfDtype(String dtypeName) {
        if (dtypeName == null) {
            return PrimitiveKind.FLOAT;
        }
        return switch (dtypeName) {
            case "float" -> PrimitiveKind.FLOAT;
            case "double" -> PrimitiveKind.DOUBLE;
            case "float16" -> PrimitiveKind.FLOAT16;
            case "bfloat16" -> PrimitiveKind.BFLOAT16;
            case "byte" -> PrimitiveKind.BYTE;
            case "short" -> PrimitiveKind.SHORT;
            case "int" -> PrimitiveKind.INT;
            case "long" -> PrimitiveKind.LONG;
            case "bool" -> PrimitiveKind.BOOL;
            default -> PrimitiveKind.FLOAT;
        };
    }

    private void emitTensorToArray(HirExpr target, TensorCallPlan plan) {
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        WasmCodeBuilder c = ctx.code;
        int dt = WasmTensorCoreGen.dtypeCode(plan.dtypeName());
        emitTensor(target);
        if (gpuTensor != null) {
            c.call(gpuTensor.ensureGpuContiguousOrCpu());
        }
        c.i32Const(dt).call(ndBridge.fnTensorToArrayShaped);
        ctx.stackKind = PrimitiveKind.NONE;
    }

    private void emitTensorToList(HirExpr target) {
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        WasmCodeBuilder c = ctx.code;
        int ct = ctx.newLocal("$ttlT", WasmValType.ref(ts.tensorType));
        int dt = ctx.newLocal("$ttlDt", WasmValType.I32);
        int data =
                ctx.newLocal(
                        "$ttlData", new WasmValType.Ref(WasmValType.HeapType.Abstract.ANY, false));
        int sz = ctx.newLocal("$ttlSz", WasmValType.I32);
        int cap = ctx.newLocal("$ttlCap", WasmValType.I32);
        int arr = ctx.newLocal("$ttlArr", WasmValType.ref(ts.anyArrType));
        int i = ctx.newLocal("$ttlI", WasmValType.I32);
        emitTensor(target);
        c.call(views.fnContiguous).localTee(ct);
        c.structGet(ts.tensorType, 0).localSet(dt);
        c.localGet(ct).structGet(ts.tensorType, 5).localSet(data);
        c.localGet(ct).structGet(ts.tensorType, 1).call(core.fnTotalSize).localSet(sz);
        c.localGet(sz)
                .i32Const(4)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_(WasmValType.I32)
                .i32Const(4)
                .else_()
                .localGet(sz)
                .end()
                .localSet(cap);
        c.localGet(cap).arrayNewDefault(ts.anyArrType).localSet(arr);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(sz).op(WasmInstr.SimpleOp.I32_GE_S).brIf(1);
        c.localGet(arr)
                .localGet(i)
                .localGet(dt)
                .localGet(data)
                .localGet(i)
                .call(core.fnReadBoxed)
                .arraySet(ts.anyArrType);
        c.localGet(i).i32Const(1).op(WasmInstr.SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(arr).localGet(sz).refNull(ts.listType).i32Const(0).structNew(ts.listType);
        ctx.stackKind = PrimitiveKind.NONE;
    }

    private void emitTensorCopyTo(
            HirExpr target, List<HirExpr> args, TensorCallPlan plan, int line) {
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        WasmCodeBuilder c = ctx.code;
        PrimitiveKind pk = primitiveKindOfDtype(plan.dtypeName());
        int wt = arrOps.wrapperTypeFor(pk);
        int bt = arrOps.backingArrTypeFor(pk);
        int tLoc = ctx.newLocal("$tctT", WasmValType.ref(ts.tensorType));
        int ct = ctx.newLocal("$tctCt", WasmValType.ref(ts.tensorType));
        int srcArr = ctx.newLocal("$tctSrc", WasmValType.ref(bt));
        int dstArr = ctx.newLocal("$tctDst", WasmValType.ref(bt));
        int dstOff = ctx.newLocal("$tctOff", WasmValType.I32);
        int sz = ctx.newLocal("$tctSz", WasmValType.I32);
        int dstLen = ctx.newLocal("$tctDstLen", WasmValType.I32);

        emitTensor(target);
        c.localSet(tLoc);
        fn.emitBoxed(args.get(0));
        c.refCast(wt)
                .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                .refAsNonNull()
                .localTee(dstArr)
                .arrayLen()
                .localSet(dstLen);
        if (args.size() >= 2) {
            fn.emitAs(args.get(1), PrimitiveKind.INT);
            c.localSet(dstOff);
        } else {
            c.i32Const(0).localSet(dstOff);
        }
        c.localGet(tLoc).call(views.fnContiguous).localTee(ct);
        c.structGet(ts.tensorType, 1).call(core.fnTotalSize).localSet(sz);
        c.localGet(ct).structGet(ts.tensorType, 5).refCast(bt).localSet(srcArr);
        c.localGet(dstOff)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .localGet(dstOff)
                .localGet(dstLen)
                .localGet(sz)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .op(WasmInstr.SimpleOp.I32_OR)
                .if_();
        rt.emitStringLit(
                c, "java.lang.ArrayIndexOutOfBoundsException: Tensor.copyTo out of bounds");
        c.i32Const(line).call(rt.fnThrowJavaRuntime).unreachable().end();
        c.localGet(sz).i32Const(0).op(WasmInstr.SimpleOp.I32_GT_S).if_();
        c.localGet(dstArr)
                .localGet(dstOff)
                .localGet(srcArr)
                .i32Const(0)
                .localGet(sz)
                .arrayCopy(bt, bt);
        c.end();
        c.refNull(ts.anyType);
        ctx.stackKind = PrimitiveKind.NONE;
    }

    private void unboxIfNeeded(PrimitiveKind kind, int line) {
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        if (kind.isPrimitive()) {
            ctx.code.i32Const(line).call(rt.unboxFuncFor(kind));
            ctx.stackKind = kind;
        } else {
            ctx.stackKind = PrimitiveKind.NONE;
        }
    }

    /** Replaces the tensor on the stack by a view of it. */
    private void emitViewOfStackTop(OpKind kind, int[] axes, List<HirExpr> args, int line) {
        WasmCodeBuilder c = fn.ctx().code;
        switch (kind) {
            case VIEW_SLICE -> {
                c.i32Const(axes[0]);
                fn.emitAs(args.get(1), PrimitiveKind.INT);
                fn.emitAs(args.get(2), PrimitiveKind.INT);
                if (args.size() >= 4) {
                    fn.emitAs(args.get(3), PrimitiveKind.INT);
                } else {
                    c.i32Const(1);
                }
                c.call(views.fnSlice);
            }
            case VIEW_SLICE_MULTI -> {
                emitBoxedArray(args);
                c.i32Const(line).call(ndBridge.fnTensorSliceMulti);
            }
            case VIEW_SLICE_AXIS -> {
                if (axes != null && axes[0] >= 0) {
                    fn.emitVoid(args.get(0));
                    c.i32Const(axes[0]);
                } else {
                    fn.emitAs(args.get(0), PrimitiveKind.INT);
                }
                fn.emitBoxed(args.get(1));
                c.i32Const(line).call(ndBridge.fnTensorSliceAxis);
            }
            case VIEW_SELECT -> {
                if (axes != null && axes[0] >= 0) {
                    fn.emitVoid(args.get(0));
                    c.i32Const(axes[0]);
                } else {
                    fn.emitAs(args.get(0), PrimitiveKind.INT);
                }
                fn.emitAs(args.get(1), PrimitiveKind.INT);
                c.i32Const(line).call(ndBridge.fnTensorSelect);
            }
            case VIEW_INDEX -> {
                c.i32Const(axes[0]);
                fn.emitAs(args.get(1), PrimitiveKind.INT);
                c.call(views.fnIndex);
            }
            case VIEW_UNFOLD -> {
                c.i32Const(axes[0]);
                fn.emitAs(args.get(1), PrimitiveKind.INT);
                fn.emitAs(args.get(2), PrimitiveKind.INT);
                c.call(views.fnUnfold);
            }
            default -> throw new IllegalStateException("Not a view: " + kind);
        }
    }
}
