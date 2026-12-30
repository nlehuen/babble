package org.babblelang.runtime.wasm;

import java.util.List;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmInstr.SimpleOp;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;

/**
 * Lazy WebAssembly 3.0 WasmGC runtime helpers for {@code BIP107} tensor adjoint primitives ({@code
 * sign}, {@code scatterAdd}, and the transposes of views and of {@code topk}).
 *
 * <p>Functions are emitted on demand via {@code ensure*()} so programs that do not use them keep
 * byte-identical {@code .wasm} and {@code .wat} outputs.
 */
public final class WasmTensorAdOpsGen {
    private final WasmModule mod;
    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;
    private final WasmTensorCoreGen core;
    private final WasmTensorViewGen views;
    private final WasmGpuTensorGen gpuTensor;

    private int fnSign = -1;
    private int fnScatterAdd = -1;
    private int fnAddIntoView = -1;
    private int fnMoveAlong = -1;
    private int fnZeroTangent = -1;
    private int fnSumTo = -1;

    public WasmTensorAdOpsGen(
            WasmModule mod,
            WasmTypeSystem ts,
            WasmRuntimeGen rt,
            WasmTensorCoreGen core,
            WasmTensorViewGen views,
            WasmGpuTensorGen gpuTensor) {
        this.mod = mod;
        this.ts = ts;
        this.rt = rt;
        this.core = core;
        this.views = views;
        this.gpuTensor = gpuTensor;
    }

    private void emitPrepareWritable(
            WasmCodeBuilder c, int dstParam, int reuseParam, int outLoc, int safeReuseLoc) {
        c.localGet(reuseParam);
        if (gpuTensor != null) {
            c.localSet(safeReuseLoc);
            c.localGet(dstParam).localGet(safeReuseLoc).call(gpuTensor.ensureCpuSafeReuse());
        }
        c.localGet(dstParam)
                .structGet(ts.tensorType, 4)
                .op(SimpleOp.I32_EQZ)
                .op(SimpleOp.I32_AND)
                .localGet(dstParam)
                .structGet(ts.tensorType, 3)
                .i64Const(0L)
                .op(SimpleOp.I64_EQ)
                .op(SimpleOp.I32_AND)
                .localGet(dstParam)
                .call(core.fnIsContig)
                .op(SimpleOp.I32_AND)
                .if_();
        c.localGet(dstParam).localSet(outLoc);
        c.else_();
        c.localGet(dstParam)
                .call(gpuTensor != null ? gpuTensor.ensureGpuContiguousOrCpu() : views.fnContiguous)
                .localSet(outLoc);
        c.end();
    }

    private void emitAddAt(
            WasmCodeBuilder c, int dtLoc, int outDataLoc, int dOffLoc, int srcParam, int sOffLoc) {
        c.localGet(dtLoc).i32Const(WasmTensorCoreGen.DT_BYTE).op(SimpleOp.I32_GE_S).if_();
        c.localGet(dtLoc)
                .localGet(outDataLoc)
                .localGet(dOffLoc)
                .localGet(dtLoc)
                .localGet(outDataLoc)
                .localGet(dOffLoc)
                .call(core.fnReadI64)
                .localGet(dtLoc)
                .localGet(srcParam)
                .structGet(ts.tensorType, 5)
                .localGet(sOffLoc)
                .call(core.fnReadI64)
                .op(SimpleOp.I64_ADD)
                .call(core.fnWriteI64);
        c.else_();
        c.localGet(dtLoc).i32Const(WasmTensorCoreGen.DT_DOUBLE).op(SimpleOp.I32_EQ).if_();
        c.localGet(dtLoc)
                .localGet(outDataLoc)
                .localGet(dOffLoc)
                .localGet(dtLoc)
                .localGet(outDataLoc)
                .localGet(dOffLoc)
                .call(core.fnReadF64)
                .localGet(dtLoc)
                .localGet(srcParam)
                .structGet(ts.tensorType, 5)
                .localGet(sOffLoc)
                .call(core.fnReadF64)
                .op(SimpleOp.F64_ADD)
                .call(core.fnWriteF64);
        c.else_();
        // float32 / float16 / bfloat16 accumulate in f32 rounding matching JVM TensorScatterKernels
        c.localGet(dtLoc)
                .localGet(outDataLoc)
                .localGet(dOffLoc)
                .localGet(dtLoc)
                .localGet(outDataLoc)
                .localGet(dOffLoc)
                .call(core.fnReadF64)
                .op(SimpleOp.F32_DEMOTE_F64)
                .localGet(dtLoc)
                .localGet(srcParam)
                .structGet(ts.tensorType, 5)
                .localGet(sOffLoc)
                .call(core.fnReadF64)
                .op(SimpleOp.F32_DEMOTE_F64)
                .op(SimpleOp.F32_ADD)
                .op(SimpleOp.F64_PROMOTE_F32)
                .call(core.fnWriteF64);
        c.end();
        c.end();
    }

    public int ensureSign() {
        if (fnSign >= 0) {
            return fnSign;
        }
        WasmValType i32 = WasmValType.I32;
        WasmValType refT = core.refTensor;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "tensor_sign",
                        ts.internFuncType(List.of(refT, i32), List.of(refT)),
                        List.of("x", "reuse"));
        fnSign = fn.funcIndex();
        WasmCodeBuilder c = fn.code();
        int src = fn.addLocal("src", refT, 2);
        int dt = fn.addLocal("dt", i32, 2);
        int sh = fn.addLocal("sh", core.refI32Arr, 2);
        int sz = fn.addLocal("sz", i32, 2);
        int out = fn.addLocal("out", WasmValType.refNull(ts.tensorType), 2);
        int outData = fn.addLocal("outData", core.refAnyNonNull, 2);
        int coords = fn.addLocal("coords", core.refI32Arr, 2);
        int i = fn.addLocal("i", i32, 2);
        int ix = fn.addLocal("ix", i32, 2);
        int safeReuse = fn.addLocal("sr", i32, 2);
        int iv = fn.addLocal("iv", WasmValType.I64, 2);
        int fv = fn.addLocal("fv", WasmValType.F64, 2);

        if (gpuTensor != null) {
            c.localGet(0).call(gpuTensor.ensureGpuContiguousOrCpu()).localSet(src);
        } else {
            c.localGet(0).localSet(src);
        }
        c.localGet(src).structGet(ts.tensorType, 0).localSet(dt);
        c.localGet(src)
                .structGet(ts.tensorType, 1)
                .localTee(sh)
                .call(core.fnTotalSize)
                .localSet(sz);
        emitPrepareWritable(c, 0, 1, out, safeReuse);
        c.localGet(out).refAsNonNull().structGet(ts.tensorType, 5).localSet(outData);
        c.localGet(sh).arrayLen().arrayNewDefault(ts.i32ArrType).localSet(coords);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(sz).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(coords)
                .localGet(src)
                .structGet(ts.tensorType, 2)
                .localGet(src)
                .structGet(ts.tensorType, 3)
                .call(core.fnFlatOffset)
                .localSet(ix);
        c.localGet(dt).i32Const(WasmTensorCoreGen.DT_BYTE).op(SimpleOp.I32_GE_S).if_();
        c.localGet(dt)
                .localGet(src)
                .structGet(ts.tensorType, 5)
                .localGet(ix)
                .call(core.fnReadI64)
                .localSet(iv);
        c.localGet(dt).localGet(outData).localGet(i);
        c.localGet(iv).i64Const(0L).op(SimpleOp.I64_GT_S).if_(WasmValType.I64);
        c.i64Const(1L);
        c.else_();
        c.localGet(iv).i64Const(0L).op(SimpleOp.I64_LT_S).if_(WasmValType.I64);
        c.i64Const(-1L);
        c.else_();
        c.i64Const(0L);
        c.end();
        c.end();
        c.call(core.fnWriteI64);
        c.else_();
        c.localGet(dt)
                .localGet(src)
                .structGet(ts.tensorType, 5)
                .localGet(ix)
                .call(core.fnReadF64)
                .localSet(fv);
        c.localGet(dt).localGet(outData).localGet(i);
        // NaN check: fv != fv -> preserve NaN
        c.localGet(fv).localGet(fv).op(SimpleOp.F64_NE).if_(WasmValType.F64);
        c.localGet(fv);
        c.else_();
        c.localGet(fv).f64Const(0.0).op(SimpleOp.F64_GT).if_(WasmValType.F64);
        c.f64Const(1.0);
        c.else_();
        c.localGet(fv).f64Const(0.0).op(SimpleOp.F64_LT).if_(WasmValType.F64);
        c.f64Const(-1.0);
        c.else_();
        c.f64Const(0.0);
        c.end();
        c.end();
        c.end();
        c.call(core.fnWriteF64);
        c.end();
        c.localGet(coords).localGet(sh).call(core.fnIncCoords).drop();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(out).refAsNonNull();
        return fnSign;
    }

    public int ensureScatterAdd() {
        if (fnScatterAdd >= 0) {
            return fnScatterAdd;
        }
        WasmValType i32 = WasmValType.I32;
        WasmValType refT = core.refTensor;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "tensor_scatter_add",
                        ts.internFuncType(List.of(refT, i32, refT, refT, i32), List.of(refT)),
                        List.of("dst", "axis", "indices", "src", "reuse"));
        fnScatterAdd = fn.funcIndex();
        WasmCodeBuilder c = fn.code();
        int idxT = fn.addLocal("idxT", refT, 5);
        int srcT = fn.addLocal("srcT", refT, 5);
        int dt = fn.addLocal("dt", i32, 5);
        int dSh = fn.addLocal("dSh", core.refI32Arr, 5);
        int iSh = fn.addLocal("iSh", core.refI32Arr, 5);
        int sSh = fn.addLocal("sSh", core.refI32Arr, 5);
        int dR = fn.addLocal("dR", i32, 5);
        int iR = fn.addLocal("iR", i32, 5);
        int sR = fn.addLocal("sR", i32, 5);
        int ax = fn.addLocal("ax", i32, 5);
        int axisDim = fn.addLocal("axisDim", i32, 5);
        int out = fn.addLocal("out", WasmValType.refNull(ts.tensorType), 5);
        int outData = fn.addLocal("outData", core.refAnyNonNull, 5);
        int outSt = fn.addLocal("outSt", core.refI64Arr, 5);
        int srcSz = fn.addLocal("srcSz", i32, 5);
        int sCoords = fn.addLocal("sCoords", core.refI32Arr, 5);
        int iCoords = fn.addLocal("iCoords", core.refI32Arr, 5);
        int dCoords = fn.addLocal("dCoords", core.refI32Arr, 5);
        int i = fn.addLocal("i", i32, 5);
        int j = fn.addLocal("j", i32, 5);
        int gIdx = fn.addLocal("gIdx", i32, 5);
        int dOff = fn.addLocal("dOff", i32, 5);
        int sOff = fn.addLocal("sOff", i32, 5);
        int safeReuse = fn.addLocal("sr", i32, 5);

        if (gpuTensor != null) {
            c.localGet(2).call(gpuTensor.ensureGpuContiguousOrCpu()).localSet(idxT);
            c.localGet(3).call(gpuTensor.ensureGpuContiguousOrCpu()).localSet(srcT);
        } else {
            c.localGet(2).localSet(idxT);
            c.localGet(3).localSet(srcT);
        }
        c.localGet(0).structGet(ts.tensorType, 0).localSet(dt);
        c.localGet(0).structGet(ts.tensorType, 1).localTee(dSh).arrayLen().localSet(dR);
        c.localGet(idxT).structGet(ts.tensorType, 1).localTee(iSh).arrayLen().localSet(iR);
        c.localGet(srcT).structGet(ts.tensorType, 1).localTee(sSh).arrayLen().localSet(sR);

        c.localGet(dR).op(SimpleOp.I32_EQZ).if_();
        rt.emitStringLit(c, "scatterAdd requires a destination of rank >= 1");
        c.i32Const(0).call(rt.fnThrowMsg).unreachable();
        c.end();

        c.localGet(1).localSet(ax);
        c.localGet(ax)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .if_()
                .localGet(ax)
                .localGet(dR)
                .op(SimpleOp.I32_ADD)
                .localSet(ax)
                .end();
        c.localGet(ax)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .localGet(ax)
                .localGet(dR)
                .op(SimpleOp.I32_GE_S)
                .op(SimpleOp.I32_OR)
                .if_();
        rt.emitStringLit(c, "scatterAdd axis out of range");
        c.i32Const(0).call(rt.fnThrowMsg).unreachable();
        c.end();

        // Validate src rank & dimensions
        c.localGet(dR)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .localGet(iR)
                .op(SimpleOp.I32_ADD)
                .localGet(sR)
                .op(SimpleOp.I32_NE)
                .if_();
        rt.emitStringLit(c, "scatterAdd src rank mismatch");
        c.i32Const(0).call(rt.fnThrowMsg).unreachable();
        c.end();

        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(ax).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(sSh)
                .localGet(i)
                .arrayGet(ts.i32ArrType)
                .localGet(dSh)
                .localGet(i)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I32_NE)
                .if_();
        rt.emitStringLit(c, "scatterAdd prefix shape mismatch");
        c.i32Const(0).call(rt.fnThrowMsg).unreachable();
        c.end();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();

        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(iR).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(sSh)
                .localGet(ax)
                .localGet(i)
                .op(SimpleOp.I32_ADD)
                .arrayGet(ts.i32ArrType)
                .localGet(iSh)
                .localGet(i)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I32_NE)
                .if_();
        rt.emitStringLit(c, "scatterAdd index-window shape mismatch");
        c.i32Const(0).call(rt.fnThrowMsg).unreachable();
        c.end();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();

        c.localGet(ax).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(dR).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(sSh)
                .localGet(i)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .localGet(iR)
                .op(SimpleOp.I32_ADD)
                .arrayGet(ts.i32ArrType)
                .localGet(dSh)
                .localGet(i)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I32_NE)
                .if_();
        rt.emitStringLit(c, "scatterAdd suffix shape mismatch");
        c.i32Const(0).call(rt.fnThrowMsg).unreachable();
        c.end();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();

        c.localGet(dSh).localGet(ax).arrayGet(ts.i32ArrType).localSet(axisDim);
        emitPrepareWritable(c, 0, 4, out, safeReuse);
        c.localGet(out).refAsNonNull().structGet(ts.tensorType, 5).localSet(outData);
        c.localGet(out).refAsNonNull().structGet(ts.tensorType, 2).localSet(outSt);
        c.localGet(sSh).call(core.fnTotalSize).localSet(srcSz);
        c.localGet(sR).arrayNewDefault(ts.i32ArrType).localSet(sCoords);
        c.localGet(iR).arrayNewDefault(ts.i32ArrType).localSet(iCoords);
        c.localGet(dR).arrayNewDefault(ts.i32ArrType).localSet(dCoords);

        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(srcSz).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(dCoords)
                .i32Const(0)
                .localGet(sCoords)
                .i32Const(0)
                .localGet(ax)
                .arrayCopy(ts.i32ArrType, ts.i32ArrType);
        c.localGet(iCoords)
                .i32Const(0)
                .localGet(sCoords)
                .localGet(ax)
                .localGet(iR)
                .arrayCopy(ts.i32ArrType, ts.i32ArrType);
        c.localGet(idxT)
                .structGet(ts.tensorType, 0)
                .localGet(idxT)
                .structGet(ts.tensorType, 5)
                .localGet(iCoords)
                .localGet(idxT)
                .structGet(ts.tensorType, 2)
                .localGet(idxT)
                .structGet(ts.tensorType, 3)
                .call(core.fnFlatOffset)
                .call(core.fnReadI64)
                .op(SimpleOp.I32_WRAP_I64)
                .localSet(gIdx);
        c.localGet(gIdx)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .localGet(gIdx)
                .localGet(axisDim)
                .op(SimpleOp.I32_GE_S)
                .op(SimpleOp.I32_OR)
                .if_();
        rt.emitStringLit(c, "java.lang.IndexOutOfBoundsException: scatterAdd index out of bounds");
        c.i32Const(0).call(rt.fnThrowMsg).unreachable();
        c.end();
        c.localGet(dCoords).localGet(ax).localGet(gIdx).arraySet(ts.i32ArrType);
        c.localGet(ax).i32Const(1).op(SimpleOp.I32_ADD).localSet(j);
        c.block().loop();
        c.localGet(j).localGet(dR).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(dCoords)
                .localGet(j)
                .localGet(sCoords)
                .localGet(j)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .localGet(iR)
                .op(SimpleOp.I32_ADD)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(j).i32Const(1).op(SimpleOp.I32_ADD).localSet(j).br(0);
        c.end().end();

        c.localGet(dCoords).localGet(outSt).i64Const(0L).call(core.fnFlatOffset).localSet(dOff);
        c.localGet(sCoords)
                .localGet(srcT)
                .structGet(ts.tensorType, 2)
                .localGet(srcT)
                .structGet(ts.tensorType, 3)
                .call(core.fnFlatOffset)
                .localSet(sOff);
        emitAddAt(c, dt, outData, dOff, srcT, sOff);
        c.localGet(sCoords).localGet(sSh).call(core.fnIncCoords).drop();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(out).refAsNonNull();
        return fnScatterAdd;
    }

    /** {@code add_into_view(base, view, grad)}: adds grad to a view of base and returns base. */
    public int ensureAddIntoView() {
        if (fnAddIntoView >= 0) {
            return fnAddIntoView;
        }
        WasmValType refT = core.refTensor;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "tensor_add_into_view",
                        ts.internFuncType(List.of(refT, refT, refT), List.of(refT)),
                        List.of("base", "view", "grad"));
        fnAddIntoView = fn.funcIndex();
        WasmCodeBuilder c = fn.code();
        int grad = fn.addLocal("gradT", refT, 3);
        int dt = fn.addLocal("dt", WasmValType.I32, 3);
        int data = fn.addLocal("data", core.refAnyNonNull, 3);
        int at = fn.addLocal("at", core.refI32Arr, 3);
        int left = fn.addLocal("left", WasmValType.I32, 3);
        int to = fn.addLocal("to", WasmValType.I32, 3);
        int from = fn.addLocal("from", WasmValType.I32, 3);
        emitOnCpu(c, 2, grad);
        c.localGet(1).structGet(ts.tensorType, 0).localSet(dt);
        c.localGet(1).structGet(ts.tensorType, 5).localSet(data);
        c.localGet(1).structGet(ts.tensorType, 1).arrayLen();
        c.arrayNewDefault(ts.i32ArrType).localSet(at);
        c.localGet(1).structGet(ts.tensorType, 1).call(core.fnTotalSize).localSet(left);
        c.block().loop();
        c.localGet(left).op(SimpleOp.I32_EQZ).brIf(1);
        emitOffset(c, at, 1, to);
        emitOffset(c, at, grad, from);
        emitAddAt(c, dt, data, to, grad, from);
        c.localGet(at).localGet(1).structGet(ts.tensorType, 1).call(core.fnIncCoords).drop();
        c.localGet(left).i32Const(1).op(SimpleOp.I32_SUB).localSet(left).br(0);
        c.end().end();
        c.localGet(0);
        return fnAddIntoView;
    }

    /**
     * {@code move_along(x, shape, axis, indices, put)}: the elements of x at indices along axis, or
     * if put is set, zeros of shape with the elements of x added at indices along axis.
     */
    public int ensureMoveAlong() {
        if (fnMoveAlong >= 0) {
            return fnMoveAlong;
        }
        WasmValType i32 = WasmValType.I32;
        WasmValType refT = core.refTensor;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "tensor_move_along",
                        ts.internFuncType(
                                List.of(refT, core.refI32Arr, i32, refT, i32), List.of(refT)),
                        List.of("x", "shape", "axis", "indices", "put"));
        fnMoveAlong = fn.funcIndex();
        WasmCodeBuilder c = fn.code();
        int x = fn.addLocal("xT", refT, 5);
        int idx = fn.addLocal("idx", refT, 5);
        int dt = fn.addLocal("dt", i32, 5);
        int out = fn.addLocal("out", refT, 5);
        int data = fn.addLocal("data", core.refAnyNonNull, 5);
        int at = fn.addLocal("at", core.refI32Arr, 5);
        int moved = fn.addLocal("moved", core.refI32Arr, 5);
        int left = fn.addLocal("left", i32, 5);
        int to = fn.addLocal("to", i32, 5);
        int from = fn.addLocal("from", i32, 5);
        int rank = fn.addLocal("rank", i32, 5);
        emitOnCpu(c, 0, x);
        emitOnCpu(c, 3, idx);
        c.localGet(x).structGet(ts.tensorType, 0).localTee(dt);
        c.localGet(1).call(core.fnZeros).localTee(out);
        c.structGet(ts.tensorType, 5).localSet(data);
        c.localGet(1).arrayLen().localTee(rank).arrayNewDefault(ts.i32ArrType).localSet(at);
        c.localGet(rank).arrayNewDefault(ts.i32ArrType).localSet(moved);
        c.localGet(2).i32Const(0).op(SimpleOp.I32_LT_S).if_();
        c.localGet(2).localGet(rank).op(SimpleOp.I32_ADD).localSet(2).end();
        c.localGet(idx).structGet(ts.tensorType, 1).call(core.fnTotalSize).localSet(left);
        c.block().loop();
        c.localGet(left).op(SimpleOp.I32_EQZ).brIf(1);
        c.localGet(moved).i32Const(0).localGet(at).i32Const(0).localGet(rank);
        c.arrayCopy(ts.i32ArrType, ts.i32ArrType);
        emitOffset(c, at, idx, from);
        c.localGet(moved).localGet(2);
        c.localGet(idx).structGet(ts.tensorType, 0).localGet(idx).structGet(ts.tensorType, 5);
        c.localGet(from).call(core.fnReadI64).op(SimpleOp.I32_WRAP_I64).arraySet(ts.i32ArrType);
        c.localGet(4).if_();
        emitOffset(c, moved, out, to);
        emitOffset(c, at, x, from);
        c.else_();
        emitOffset(c, at, out, to);
        emitOffset(c, moved, x, from);
        c.end();
        emitAddAt(c, dt, data, to, x, from);
        c.localGet(at).localGet(idx).structGet(ts.tensorType, 1).call(core.fnIncCoords).drop();
        c.localGet(left).i32Const(1).op(SimpleOp.I32_SUB).localSet(left).br(0);
        c.end().end();
        c.localGet(out);
        return fnMoveAlong;
    }

    /** {@code zero_tangent(x)}: zeros like x if it is a tensor of floats, else x itself. */
    public int ensureZeroTangent() {
        if (fnZeroTangent >= 0) {
            return fnZeroTangent;
        }
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "tensor_zero_tangent",
                        ts.internFuncType(List.of(core.refAnyNull), List.of(core.refAnyNull)),
                        List.of("x"));
        fnZeroTangent = fn.funcIndex();
        WasmCodeBuilder c = fn.code();
        int t = fn.addLocal("t", WasmValType.refNull(ts.tensorType), 1);
        c.localGet(0).refTest(ts.tensorType).if_();
        c.localGet(0).refCast(ts.tensorType).localTee(t).refAsNonNull();
        c.structGet(ts.tensorType, 0).i32Const(WasmTensorCoreGen.DT_BYTE);
        c.op(SimpleOp.I32_LT_S).if_();
        c.localGet(t).refAsNonNull().structGet(ts.tensorType, 0);
        c.localGet(t).refAsNonNull().structGet(ts.tensorType, 1).call(core.fnZeros).return_();
        c.end().end();
        c.localGet(0);
        return fnZeroTangent;
    }

    private void emitOnCpu(WasmCodeBuilder c, int from, int to) {
        c.localGet(from);
        if (gpuTensor != null) {
            c.call(gpuTensor.ensureGpuContiguousOrCpu());
        }
        c.localSet(to);
    }

    /** Sets {@code to} to where the element of {@code tensor} at {@code coords} is stored. */
    private void emitOffset(WasmCodeBuilder c, int coords, int tensor, int to) {
        c.localGet(coords);
        c.localGet(tensor).structGet(ts.tensorType, 2).localGet(tensor).structGet(ts.tensorType, 3);
        c.call(core.fnFlatOffset).localSet(to);
    }

    /** {@code sum_to(x, shape)}: sums over the axes that a broadcast from {@code shape} changed. */
    public int ensureSumTo(int fnReduce) {
        if (fnSumTo >= 0) {
            return fnSumTo;
        }
        WasmValType i32 = WasmValType.I32;
        WasmValType refT = core.refTensor;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "tensor_sum_to",
                        ts.internFuncType(List.of(refT, core.refI32Arr), List.of(refT)),
                        List.of("x", "shape"));
        fnSumTo = fn.funcIndex();
        WasmCodeBuilder c = fn.code();
        int out = fn.addLocal("out", refT, 2);
        int axis = fn.addLocal("axis", i32, 2);
        c.localGet(0).localSet(out);

        // Axes that the broadcast added come first
        c.block().loop();
        c.localGet(out).structGet(ts.tensorType, 1).arrayLen();
        c.localGet(1).arrayLen().op(SimpleOp.I32_LE_S).brIf(1);
        emitSumAxis(c, out, fnReduce, () -> c.i32Const(0), 0);
        c.br(0).end().end();

        c.block().loop();
        c.localGet(axis).localGet(1).arrayLen().op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(1).localGet(axis).arrayGet(ts.i32ArrType);
        c.localGet(out).structGet(ts.tensorType, 1).localGet(axis).arrayGet(ts.i32ArrType);
        c.op(SimpleOp.I32_NE).if_();
        emitSumAxis(c, out, fnReduce, () -> c.localGet(axis), 1);
        c.end();
        c.localGet(axis).i32Const(1).op(SimpleOp.I32_ADD).localSet(axis).br(0);
        c.end().end();
        c.localGet(out);
        return fnSumTo;
    }

    private void emitSumAxis(
            WasmCodeBuilder c, int out, int fnReduce, Runnable axis, int keepDims) {
        c.localGet(out).i32Const(WasmTensorOpsGen.reduceOpCode("SUM"));
        axis.run();
        c.arrayNewFixed(ts.i32ArrType, 1).i32Const(keepDims).call(fnReduce).localSet(out);
    }
}
