package org.babblelang.runtime.wasm;

import java.util.List;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmInstr.SimpleOp;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;
import org.babblelang.gpu.wgsl.WgslKernelId;

/**
 * Emits lazy WebAssembly 3.0 WebGPU compute dispatch helpers for {@code cast}, {@code where},
 * {@code gather} (with atomic OOB latch), {@code sliceUpdate} (with zero-allocation {@code const
 * unique} KV-cache in-place update), axis {@code reduce}, and {@code topk} ({@code BIP092-I3}).
 */
public final class WasmGpuSelectionAndReduceGen {

    private final WasmGpuTensorGen base;
    private final WasmModule mod;
    private final WasmTypeSystem ts;
    private final WasmLinearMemoryGen linearMem;
    private final WasmGpuRuntimeGen gpu;
    private final WasmTensorCoreGen core;
    private final WasmTensorViewGen views;
    private final WasmTensorOpsGen ops;

    private int fnGpuCast = -1;
    private int fnGpuWhere = -1;
    private int fnGpuGather = -1;
    private int fnGpuSliceUpdate = -1;
    private int fnGpuReduce = -1;
    private int fnGpuTopk = -1;

    WasmGpuSelectionAndReduceGen(WasmGpuTensorGen base) {
        this.base = base;
        this.mod = base.mod;
        this.ts = base.ts;
        this.linearMem = base.linearMem;
        this.gpu = base.gpu;
        this.core = base.core;
        this.views = base.views;
        this.ops = base.ops;
    }

    public int ensureGpuCast() {
        if (fnGpuCast >= 0) {
            return fnGpuCast;
        }
        int ensureShader = gpu.ensureBuiltinShader(WgslKernelId.CAST);
        int memIdx = linearMem.ensureLocalMemory();
        int spGlobal = linearMem.spGlobal();
        int fnPush = linearMem.ensureScratchPush();
        int fnPop = linearMem.ensureScratchPop();
        int fnShould = gpu.ensureShouldUseGpu1();
        int fnContigGs = base.ensureContigGpuStorage();
        int fnDisp = base.ensureDispatch1D();
        int fnWrap = base.ensureWrapGpuTensor();

        WasmValType i32 = WasmValType.I32;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_tensor_cast",
                        ts.internFuncType(List.of(core.refTensor, i32), List.of(core.refTensor)),
                        List.of("t", "dstDt"));
        fnGpuCast = fn.funcIndex();

        int srcDt = fn.addLocal("srcDt", i32, 2);
        int sh = fn.addLocal("sh", core.refI32Arr, 2);
        int sz = fn.addLocal("sz", i32, 2);
        int gs = fn.addLocal("gs", WasmValType.refNull(gpu.gpuStorageType), 2);
        int rawOff = fn.addLocal("rawOff", i32, 2);
        int srcIs16 = fn.addLocal("srcIs16", i32, 2);
        int dstIs16 = fn.addLocal("dstIs16", i32, 2);
        int workItems = fn.addLocal("workItems", i32, 2);
        int outBytes = fn.addLocal("outBytes", i32, 2);
        int outFmt = fn.addLocal("outFmt", i32, 2);
        int outBuf = fn.addLocal("outBuf", i32, 2);
        int savedSp = fn.addLocal("savedSp", i32, 2);
        int ptr = fn.addLocal("ptr", i32, 2);

        WasmCodeBuilder c = fn.code();
        c.localGet(0).structGet(ts.tensorType, 0).localSet(srcDt);
        c.localGet(0).structGet(ts.tensorType, 1).localTee(sh).call(core.fnTotalSize).localSet(sz);

        emitIsGpuCastDtype(c, srcDt);
        emitIsGpuCastDtype(c, 1);
        c.op(SimpleOp.I32_AND)
                .localGet(0)
                .localGet(sz)
                .i32Const(gpu.elemOffloadThreshold())
                .call(fnShould)
                .op(SimpleOp.I32_AND)
                .op(SimpleOp.I32_EQZ)
                .if_()
                .localGet(0)
                .localGet(1)
                .call(views.fnCast)
                .return_()
                .end();

        c.localGet(srcDt)
                .i32Const(WasmTensorCoreGen.DT_FLOAT16)
                .op(SimpleOp.I32_EQ)
                .localGet(srcDt)
                .i32Const(WasmTensorCoreGen.DT_BFLOAT16)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_OR)
                .localSet(srcIs16);
        c.localGet(1)
                .i32Const(WasmTensorCoreGen.DT_FLOAT16)
                .op(SimpleOp.I32_EQ)
                .localGet(1)
                .i32Const(WasmTensorCoreGen.DT_BFLOAT16)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_OR)
                .localSet(dstIs16);

        c.localGet(0).call(fnContigGs).localSet(gs);
        c.localGet(gs)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawOff);

        c.localGet(dstIs16).if_();
        c.localGet(sz).i32Const(1).op(SimpleOp.I32_SHL).localSet(outBytes);
        c.localGet(sz)
                .i32Const(1)
                .op(SimpleOp.I32_ADD)
                .i32Const(1)
                .op(SimpleOp.I32_SHR_U)
                .localSet(workItems);
        c.localGet(1)
                .i32Const(WasmTensorCoreGen.DT_FLOAT16)
                .op(SimpleOp.I32_EQ)
                .if_(i32)
                .i32Const(WasmTensorCoreGen.FMT_F16)
                .else_()
                .i32Const(WasmTensorCoreGen.FMT_BF16)
                .end()
                .localSet(outFmt);
        c.else_();
        c.localGet(sz).i32Const(2).op(SimpleOp.I32_SHL).localSet(outBytes);
        c.localGet(sz).localSet(workItems);
        c.localGet(1)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_EQ)
                .if_(i32)
                .i32Const(WasmTensorCoreGen.FMT_F32)
                .else_()
                .i32Const(WasmTensorCoreGen.FMT_I32)
                .end()
                .localSet(outFmt);
        c.end();

        c.localGet(outBytes).i32Const(0).call(gpu.fnGpuAlloc).localSet(outBuf);

        c.globalGet(spGlobal).localSet(savedSp);
        c.i32Const(48).call(fnPush).localSet(ptr);
        c.localGet(ptr).i32Const(0).i32Const(48).memoryFill(memIdx);
        c.localGet(ptr).localGet(sz).i32Store(2, 0, memIdx);
        c.localGet(ptr).i32Const(WasmGpuTensorGen.WG_THREAD_STRIDE_1D).i32Store(2, 4, memIdx);
        c.localGet(ptr).localGet(srcDt).i32Store(2, 8, memIdx);
        c.localGet(ptr).localGet(1).i32Store(2, 12, memIdx);
        c.localGet(ptr)
                .localGet(rawOff)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .localGet(srcIs16)
                .if_(i32)
                .i32Const(1)
                .else_()
                .i32Const(2)
                .end()
                .op(SimpleOp.I32_SHR_U)
                .i32Store(2, 16, memIdx);
        c.localGet(ptr).localGet(workItems).i32Store(2, 20, memIdx);

        base.emitStoreBindingGs(c, ptr, 32, gs, rawOff, memIdx);
        WasmGpuTensorGen.emitStoreZeroOffBinding(c, ptr, 40, outBuf, memIdx);

        c.call(ensureShader);
        c.i32Const(WgslKernelId.CAST.id())
                .localGet(ptr)
                .i32Const(32)
                .localGet(ptr)
                .i32Const(32)
                .op(SimpleOp.I32_ADD)
                .i32Const(2)
                .localGet(workItems)
                .call(fnDisp);

        c.localGet(savedSp).localGet(ptr).call(fnPop);
        c.localGet(1)
                .localGet(sh)
                .localGet(outBuf)
                .localGet(outBytes)
                .localGet(outFmt)
                .call(fnWrap);
        return fnGpuCast;
    }

    private static void emitIsGpuCastDtype(WasmCodeBuilder c, int dtLoc) {
        c.localGet(dtLoc)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_EQ)
                .localGet(dtLoc)
                .i32Const(WasmTensorCoreGen.DT_FLOAT16)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_OR)
                .localGet(dtLoc)
                .i32Const(WasmTensorCoreGen.DT_BFLOAT16)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_OR)
                .localGet(dtLoc)
                .i32Const(WasmTensorCoreGen.DT_INT)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_OR);
    }

    public int ensureGpuWhere() {
        if (fnGpuWhere >= 0) {
            return fnGpuWhere;
        }
        int ensureShader = gpu.ensureBuiltinShader(WgslKernelId.WHERE_32);
        int memIdx = linearMem.ensureLocalMemory();
        int spGlobal = linearMem.spGlobal();
        int fnPush = linearMem.ensureScratchPush();
        int fnPop = linearMem.ensureScratchPop();
        int fnShould3 = gpu.ensureShouldUseGpu3();
        int fnContigGs = base.ensureContigGpuStorage();
        int fnDisp = base.ensureDispatch1D();
        int fnWrap = base.ensureWrapGpuTensor();

        WasmValType i32 = WasmValType.I32;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_tensor_where",
                        ts.internFuncType(
                                List.of(core.refTensor, core.refTensor, core.refTensor),
                                List.of(core.refTensor)),
                        List.of("cond", "x", "y"));
        fnGpuWhere = fn.funcIndex();

        int dt = fn.addLocal("dt", i32, 3);
        int outSh = fn.addLocal("outSh", core.refI32Arr, 3);
        int sz = fn.addLocal("sz", i32, 3);
        int gsC = fn.addLocal("gsC", WasmValType.refNull(gpu.gpuStorageType), 3);
        int gsX = fn.addLocal("gsX", WasmValType.refNull(gpu.gpuStorageType), 3);
        int gsY = fn.addLocal("gsY", WasmValType.refNull(gpu.gpuStorageType), 3);
        int rawC = fn.addLocal("rawC", i32, 3);
        int rawX = fn.addLocal("rawX", i32, 3);
        int rawY = fn.addLocal("rawY", i32, 3);
        int outBytes = fn.addLocal("outBytes", i32, 3);
        int outBuf = fn.addLocal("outBuf", i32, 3);
        int savedSp = fn.addLocal("savedSp", i32, 3);
        int ptr = fn.addLocal("ptr", i32, 3);

        WasmCodeBuilder c = fn.code();
        c.localGet(1).structGet(ts.tensorType, 0).localSet(dt);
        c.localGet(0)
                .structGet(ts.tensorType, 0)
                .i32Const(WasmTensorCoreGen.DT_BOOL)
                .op(SimpleOp.I32_EQ)
                .localGet(dt)
                .localGet(2)
                .structGet(ts.tensorType, 0)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_AND)
                .localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_EQ)
                .localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_INT)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_OR)
                .op(SimpleOp.I32_AND)
                .op(SimpleOp.I32_EQZ)
                .if_()
                .localGet(0)
                .localGet(1)
                .localGet(2)
                .call(views.fnWhere)
                .return_()
                .end();

        c.localGet(0)
                .structGet(ts.tensorType, 1)
                .localGet(1)
                .structGet(ts.tensorType, 1)
                .call(ops.norm.fnComputeBroadcastShape)
                .localGet(2)
                .structGet(ts.tensorType, 1)
                .call(ops.norm.fnComputeBroadcastShape)
                .localTee(outSh)
                .call(core.fnTotalSize)
                .localSet(sz);

        c.localGet(0)
                .localGet(1)
                .localGet(2)
                .localGet(sz)
                .i32Const(gpu.elemOffloadThreshold())
                .call(fnShould3)
                .op(SimpleOp.I32_EQZ)
                .if_()
                .localGet(0)
                .localGet(1)
                .localGet(2)
                .call(views.fnWhere)
                .return_()
                .end();

        c.localGet(0).localGet(outSh).call(views.fnBroadcast).call(fnContigGs).localSet(gsC);
        c.localGet(1).localGet(outSh).call(views.fnBroadcast).call(fnContigGs).localSet(gsX);
        c.localGet(2).localGet(outSh).call(views.fnBroadcast).call(fnContigGs).localSet(gsY);

        c.localGet(gsC)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawC);
        c.localGet(gsX)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawX);
        c.localGet(gsY)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawY);
        c.localGet(sz)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .localTee(outBytes)
                .i32Const(0)
                .call(gpu.fnGpuAlloc)
                .localSet(outBuf);

        c.globalGet(spGlobal).localSet(savedSp);
        c.i32Const(64).call(fnPush).localSet(ptr);
        c.localGet(ptr).i32Const(0).i32Const(64).memoryFill(memIdx);

        c.localGet(ptr).localGet(sz).i32Store(2, 0, memIdx);
        c.localGet(ptr).i32Const(WasmGpuTensorGen.WG_THREAD_STRIDE_1D).i32Store(2, 4, memIdx);
        c.localGet(ptr).localGet(rawC).i32Const(255).op(SimpleOp.I32_AND).i32Store(2, 8, memIdx);
        c.localGet(ptr)
                .localGet(rawX)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .i32Store(2, 12, memIdx);
        c.localGet(ptr)
                .localGet(rawY)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .i32Store(2, 16, memIdx);

        base.emitStoreBindingGs(c, ptr, 32, gsC, rawC, memIdx);
        base.emitStoreBindingGs(c, ptr, 40, gsX, rawX, memIdx);
        base.emitStoreBindingGs(c, ptr, 48, gsY, rawY, memIdx);
        WasmGpuTensorGen.emitStoreZeroOffBinding(c, ptr, 56, outBuf, memIdx);

        c.call(ensureShader);
        c.i32Const(WgslKernelId.WHERE_32.id())
                .localGet(ptr)
                .i32Const(32)
                .localGet(ptr)
                .i32Const(32)
                .op(SimpleOp.I32_ADD)
                .i32Const(4)
                .localGet(sz)
                .call(fnDisp);

        c.localGet(savedSp).localGet(ptr).call(fnPop);
        c.localGet(dt)
                .localGet(outSh)
                .localGet(outBuf)
                .localGet(outBytes)
                .localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_EQ)
                .if_(i32)
                .i32Const(WasmTensorCoreGen.FMT_F32)
                .else_()
                .i32Const(WasmTensorCoreGen.FMT_I32)
                .end()
                .call(fnWrap);
        return fnGpuWhere;
    }

    public int ensureGpuGather() {
        if (fnGpuGather >= 0) {
            return fnGpuGather;
        }
        int ensureShader = gpu.ensureBuiltinShader(WgslKernelId.GATHER_32);
        int memIdx = linearMem.ensureLocalMemory();
        int spGlobal = linearMem.spGlobal();
        int fnPush = linearMem.ensureScratchPush();
        int fnPop = linearMem.ensureScratchPop();
        int fnShould2 = gpu.ensureShouldUseGpu2();
        int fnContigGs = base.ensureContigGpuStorage();
        int fnDisp = base.ensureDispatch1D();
        int fnWrap = base.ensureWrapGpuTensor();
        int fnCheckLatch = gpu.ensureReadAndReleaseLatch();

        WasmValType i32 = WasmValType.I32;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_tensor_gather",
                        ts.internFuncType(
                                List.of(core.refTensor, i32, core.refTensor),
                                List.of(core.refTensor)),
                        List.of("table", "axis", "indices"));
        fnGpuGather = fn.funcIndex();

        int dt = fn.addLocal("dt", i32, 3);
        int tSh = fn.addLocal("tSh", core.refI32Arr, 3);
        int iSh = fn.addLocal("iSh", core.refI32Arr, 3);
        int tR = fn.addLocal("tR", i32, 3);
        int iR = fn.addLocal("iR", i32, 3);
        int ax = fn.addLocal("ax", i32, 3);
        int axisLen = fn.addLocal("axisLen", i32, 3);
        int idxLen = fn.addLocal("idxLen", i32, 3);
        int innerSz = fn.addLocal("innerSz", i32, 3);
        int outSh = fn.addLocal("outSh", core.refI32Arr, 3);
        int totalOut = fn.addLocal("totalOut", i32, 3);
        int k = fn.addLocal("k", i32, 3);
        int idxGpuRes = fn.addLocal("idxGpuRes", i32, 3);
        int iCoords = fn.addLocal("iCoords", WasmValType.refNull(ts.i32ArrType), 3);
        int rawIdx = fn.addLocal("rawIdx", WasmValType.I64, 3);
        int gsT = fn.addLocal("gsT", WasmValType.refNull(gpu.gpuStorageType), 3);
        int gsI = fn.addLocal("gsI", WasmValType.refNull(gpu.gpuStorageType), 3);
        int rawT = fn.addLocal("rawT", i32, 3);
        int rawI = fn.addLocal("rawI", i32, 3);
        int outBytes = fn.addLocal("outBytes", i32, 3);
        int outBuf = fn.addLocal("outBuf", i32, 3);
        int latchBuf = fn.addLocal("latchBuf", i32, 3);
        int savedSp = fn.addLocal("savedSp", i32, 3);
        int ptr = fn.addLocal("ptr", i32, 3);
        int quantRes = fn.addLocal("quantRes", WasmValType.refNull(ts.tensorType), 3);

        WasmCodeBuilder c = fn.code();
        c.localGet(0)
                .localGet(1)
                .localGet(2)
                .call(base.quant.ensureGpuQuantGather())
                .localTee(quantRes)
                .refIsNull()
                .op(SimpleOp.I32_EQZ)
                .if_()
                .localGet(quantRes)
                .refAsNonNull()
                .return_()
                .end();
        c.localGet(0).structGet(ts.tensorType, 0).localSet(dt);
        c.localGet(0).structGet(ts.tensorType, 1).localTee(tSh).arrayLen().localSet(tR);
        c.localGet(2).structGet(ts.tensorType, 1).localTee(iSh).arrayLen().localSet(iR);
        c.localGet(1).localSet(ax);
        c.localGet(ax)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .if_()
                .localGet(ax)
                .localGet(tR)
                .op(SimpleOp.I32_ADD)
                .localSet(ax)
                .end();

        c.localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_EQ)
                .localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_INT)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_OR)
                .localGet(2)
                .structGet(ts.tensorType, 0)
                .i32Const(WasmTensorCoreGen.DT_INT)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_AND)
                .localGet(ax)
                .i32Const(0)
                .op(SimpleOp.I32_GE_S)
                .op(SimpleOp.I32_AND)
                .localGet(ax)
                .localGet(tR)
                .op(SimpleOp.I32_LT_S)
                .op(SimpleOp.I32_AND)
                .op(SimpleOp.I32_EQZ)
                .if_()
                .localGet(0)
                .localGet(1)
                .localGet(2)
                .call(views.fnGather)
                .return_()
                .end();

        c.localGet(tR)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .localGet(iR)
                .op(SimpleOp.I32_ADD)
                .arrayNewDefault(ts.i32ArrType)
                .localSet(outSh);
        c.i32Const(0).localSet(k);
        c.block().loop();
        c.localGet(k).localGet(ax).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(outSh)
                .localGet(k)
                .localGet(tSh)
                .localGet(k)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(k).i32Const(1).op(SimpleOp.I32_ADD).localSet(k).br(0);
        c.end().end();
        c.i32Const(0).localSet(k);
        c.block().loop();
        c.localGet(k).localGet(iR).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(outSh)
                .localGet(ax)
                .localGet(k)
                .op(SimpleOp.I32_ADD)
                .localGet(iSh)
                .localGet(k)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(k).i32Const(1).op(SimpleOp.I32_ADD).localSet(k).br(0);
        c.end().end();
        c.i32Const(1).localSet(innerSz);
        c.localGet(ax).i32Const(1).op(SimpleOp.I32_ADD).localSet(k);
        c.block().loop();
        c.localGet(k).localGet(tR).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(outSh)
                .localGet(k)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .localGet(iR)
                .op(SimpleOp.I32_ADD)
                .localGet(tSh)
                .localGet(k)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(innerSz)
                .localGet(tSh)
                .localGet(k)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I32_MUL)
                .localSet(innerSz);
        c.localGet(k).i32Const(1).op(SimpleOp.I32_ADD).localSet(k).br(0);
        c.end().end();

        c.localGet(tSh).localGet(ax).arrayGet(ts.i32ArrType).localSet(axisLen);
        c.localGet(iSh).call(core.fnTotalSize).localSet(idxLen);
        c.localGet(outSh).call(core.fnTotalSize).localSet(totalOut);

        c.localGet(0)
                .localGet(2)
                .localGet(totalOut)
                .i32Const(gpu.elemOffloadThreshold())
                .call(fnShould2)
                .op(SimpleOp.I32_EQZ)
                .if_()
                .localGet(0)
                .localGet(1)
                .localGet(2)
                .call(views.fnGather)
                .return_()
                .end();

        c.localGet(2)
                .structGet(ts.tensorType, 5)
                .refTest(gpu.gpuStorageType)
                .localTee(idxGpuRes)
                .op(SimpleOp.I32_EQZ)
                .if_();
        c.localGet(iR).arrayNewDefault(ts.i32ArrType).localSet(iCoords);
        c.i32Const(0).localSet(k);
        c.block().loop();
        c.localGet(k).localGet(idxLen).op(SimpleOp.I32_GE_S).brIf(1);
        c.i32Const(WasmTensorCoreGen.DT_INT)
                .localGet(2)
                .structGet(ts.tensorType, 5)
                .localGet(iCoords)
                .refAsNonNull()
                .localGet(2)
                .structGet(ts.tensorType, 2)
                .localGet(2)
                .structGet(ts.tensorType, 3)
                .call(core.fnFlatOffset)
                .call(core.fnReadI64)
                .localTee(rawIdx)
                .i64Const(0L)
                .op(SimpleOp.I64_LT_S)
                .localGet(rawIdx)
                .localGet(axisLen)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .op(SimpleOp.I64_GE_S)
                .op(SimpleOp.I32_OR)
                .if_();
        core.emitThrow(c, "java.lang.IndexOutOfBoundsException: gather index out of bounds");
        c.end();
        c.localGet(iCoords).refAsNonNull().localGet(iSh).call(core.fnIncCoords).drop();
        c.localGet(k).i32Const(1).op(SimpleOp.I32_ADD).localSet(k).br(0);
        c.end().end();
        c.end();

        c.localGet(0).call(fnContigGs).localSet(gsT);
        c.localGet(2).call(fnContigGs).localSet(gsI);
        c.localGet(gsT)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawT);
        c.localGet(gsI)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawI);
        c.localGet(totalOut)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .localTee(outBytes)
                .i32Const(0)
                .call(gpu.fnGpuAlloc)
                .localSet(outBuf);

        c.localGet(idxGpuRes)
                .if_(i32)
                .i32Const(16)
                .i32Const(WasmGpuRuntimeGen.ALLOC_ZEROED)
                .call(gpu.fnGpuAlloc)
                .else_()
                .call(gpu.ensureDummyRwBuf())
                .end()
                .localSet(latchBuf);

        c.globalGet(spGlobal).localSet(savedSp);
        c.i32Const(64).call(fnPush).localSet(ptr);
        c.localGet(ptr).i32Const(0).i32Const(64).memoryFill(memIdx);

        c.localGet(ptr).localGet(totalOut).i32Store(2, 0, memIdx);
        c.localGet(ptr).i32Const(WasmGpuTensorGen.WG_THREAD_STRIDE_1D).i32Store(2, 4, memIdx);
        c.localGet(ptr).localGet(axisLen).i32Store(2, 8, memIdx);
        c.localGet(ptr).localGet(idxLen).i32Store(2, 12, memIdx);
        c.localGet(ptr).localGet(innerSz).i32Store(2, 16, memIdx);
        c.localGet(ptr)
                .localGet(rawT)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .i32Store(2, 20, memIdx);
        c.localGet(ptr)
                .localGet(rawI)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .i32Store(2, 24, memIdx);

        base.emitStoreBindingGs(c, ptr, 32, gsT, rawT, memIdx);
        base.emitStoreBindingGs(c, ptr, 40, gsI, rawI, memIdx);
        WasmGpuTensorGen.emitStoreZeroOffBinding(c, ptr, 48, outBuf, memIdx);
        WasmGpuTensorGen.emitStoreZeroOffBinding(c, ptr, 56, latchBuf, memIdx);

        c.call(ensureShader);
        c.i32Const(WgslKernelId.GATHER_32.id())
                .localGet(ptr)
                .i32Const(32)
                .localGet(ptr)
                .i32Const(32)
                .op(SimpleOp.I32_ADD)
                .i32Const(4)
                .localGet(totalOut)
                .call(fnDisp);

        c.localGet(savedSp).localGet(ptr).call(fnPop);
        c.localGet(idxGpuRes).if_();
        c.localGet(latchBuf).call(fnCheckLatch).if_();
        c.localGet(outBuf).call(gpu.fnGpuRelease);
        core.emitThrow(c, "java.lang.IndexOutOfBoundsException: gather index out of bounds");
        c.end();
        c.end();

        c.localGet(dt)
                .localGet(outSh)
                .localGet(outBuf)
                .localGet(outBytes)
                .localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_EQ)
                .if_(i32)
                .i32Const(WasmTensorCoreGen.FMT_F32)
                .else_()
                .i32Const(WasmTensorCoreGen.FMT_I32)
                .end()
                .call(fnWrap);
        return fnGpuGather;
    }

    public int ensureGpuSliceUpdate() {
        if (fnGpuSliceUpdate >= 0) {
            return fnGpuSliceUpdate;
        }
        int ensureShader = gpu.ensureBuiltinShader(WgslKernelId.SLICE_UPDATE_32);
        int memIdx = linearMem.ensureLocalMemory();
        int spGlobal = linearMem.spGlobal();
        int fnPush = linearMem.ensureScratchPush();
        int fnPop = linearMem.ensureScratchPop();
        int fnShould2 = gpu.ensureShouldUseGpu2();
        int fnContigGs = base.ensureContigGpuStorage();
        int fnCanDonate = base.ensureCanDonateInPlace();
        int fnDummyRo = gpu.ensureDummyRoBuf();
        int fnDisp = base.ensureDispatch1D();
        int fnWrap = base.ensureWrapGpuTensor();
        int fnSafeReuse = base.ensureCpuSafeReuse();

        WasmValType i32 = WasmValType.I32;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_tensor_slice_update",
                        ts.internFuncType(
                                List.of(core.refTensor, i32, i32, core.refTensor, i32),
                                List.of(core.refTensor)),
                        List.of("target", "axis", "start", "val", "reuse"));
        fnGpuSliceUpdate = fn.funcIndex();

        int dt = fn.addLocal("dt", i32, 5);
        int tSh = fn.addLocal("tSh", core.refI32Arr, 5);
        int vSh = fn.addLocal("vSh", core.refI32Arr, 5);
        int rank = fn.addLocal("rank", i32, 5);
        int ax = fn.addLocal("ax", i32, 5);
        int k = fn.addLocal("k", i32, 5);
        int innerSz = fn.addLocal("innerSz", i32, 5);
        int tTotal = fn.addLocal("tTotal", i32, 5);
        int vTotal = fn.addLocal("vTotal", i32, 5);
        int tBytes = fn.addLocal("tBytes", i32, 5);
        int gsT = fn.addLocal("gsT", WasmValType.refNull(gpu.gpuStorageType), 5);
        int gsV = fn.addLocal("gsV", WasmValType.refNull(gpu.gpuStorageType), 5);
        int rawT = fn.addLocal("rawT", i32, 5);
        int rawV = fn.addLocal("rawV", i32, 5);
        int donateBuf = fn.addLocal("donateBuf", i32, 5);
        int inPlace = fn.addLocal("inPlace", i32, 5);
        int outBuf = fn.addLocal("outBuf", i32, 5);
        int dispatchLen = fn.addLocal("dispatchLen", i32, 5);
        int savedSp = fn.addLocal("savedSp", i32, 5);
        int ptr = fn.addLocal("ptr", i32, 5);

        WasmCodeBuilder c = fn.code();
        Runnable fallback =
                () ->
                        c.localGet(0)
                                .localGet(1)
                                .localGet(2)
                                .localGet(3)
                                .localGet(0)
                                .localGet(4)
                                .call(fnSafeReuse)
                                .call(views.fnSliceUpdate)
                                .return_();

        c.localGet(0).structGet(ts.tensorType, 0).localSet(dt);
        c.localGet(0).structGet(ts.tensorType, 1).localTee(tSh).arrayLen().localSet(rank);
        c.localGet(3).structGet(ts.tensorType, 1).localSet(vSh);
        c.localGet(1).localSet(ax);
        c.localGet(ax)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .if_()
                .localGet(ax)
                .localGet(rank)
                .op(SimpleOp.I32_ADD)
                .localSet(ax)
                .end();

        c.localGet(dt)
                .localGet(3)
                .structGet(ts.tensorType, 0)
                .op(SimpleOp.I32_NE)
                .localGet(rank)
                .localGet(vSh)
                .arrayLen()
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_OR)
                .localGet(ax)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .op(SimpleOp.I32_OR)
                .localGet(ax)
                .localGet(rank)
                .op(SimpleOp.I32_GE_S)
                .op(SimpleOp.I32_OR)
                .localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_NE)
                .localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_INT)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_AND)
                .op(SimpleOp.I32_OR)
                .if_();
        fallback.run();
        c.end();

        c.localGet(2)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .localGet(2)
                .localGet(vSh)
                .localGet(ax)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I32_ADD)
                .localGet(tSh)
                .localGet(ax)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I32_GT_S)
                .op(SimpleOp.I32_OR)
                .if_();
        fallback.run();
        c.end();

        c.i32Const(1).localSet(innerSz);
        c.i32Const(0).localSet(k);
        c.block().loop();
        c.localGet(k).localGet(rank).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(k).localGet(ax).op(SimpleOp.I32_NE).if_();
        c.localGet(tSh)
                .localGet(k)
                .arrayGet(ts.i32ArrType)
                .localGet(vSh)
                .localGet(k)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I32_NE)
                .if_();
        fallback.run();
        c.end();
        c.end();
        c.localGet(k).localGet(ax).op(SimpleOp.I32_GT_S).if_();
        c.localGet(innerSz)
                .localGet(tSh)
                .localGet(k)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I32_MUL)
                .localSet(innerSz);
        c.end();
        c.localGet(k).i32Const(1).op(SimpleOp.I32_ADD).localSet(k).br(0);
        c.end().end();

        c.localGet(tSh).call(core.fnTotalSize).localSet(tTotal);
        c.localGet(vSh).call(core.fnTotalSize).localSet(vTotal);
        c.localGet(vTotal)
                .i32Const(0)
                .op(SimpleOp.I32_LE_S)
                .localGet(0)
                .localGet(3)
                .localGet(tTotal)
                .i32Const(gpu.elemOffloadThreshold())
                .call(fnShould2)
                .op(SimpleOp.I32_EQZ)
                .op(SimpleOp.I32_OR)
                .if_();
        fallback.run();
        c.end();

        c.localGet(tTotal).i32Const(2).op(SimpleOp.I32_SHL).localSet(tBytes);
        c.localGet(3).call(fnContigGs).localSet(gsV);
        c.localGet(gsV)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawV);

        c.localGet(4).if_();
        c.localGet(0).localGet(tBytes).call(fnCanDonate).localSet(donateBuf);
        c.localGet(donateBuf)
                .i32Const(0)
                .op(SimpleOp.I32_GT_S)
                .localGet(donateBuf)
                .localGet(gsV)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BUF_ID)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_AND)
                .localSet(inPlace);
        c.end();

        c.localGet(inPlace).if_();
        c.localGet(donateBuf).localSet(outBuf);
        c.localGet(vTotal).localSet(dispatchLen);
        c.localGet(0)
                .structGet(ts.tensorType, 5)
                .refCast(gpu.gpuStorageType)
                .refNull(WasmValType.HeapType.Abstract.ANY)
                .structSet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_HOST_CACHE);
        c.else_();
        c.localGet(0).call(fnContigGs).localSet(gsT);
        c.localGet(gsT)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawT);
        c.localGet(tBytes).i32Const(0).call(gpu.fnGpuAlloc).localSet(outBuf);
        c.localGet(tTotal).localSet(dispatchLen);
        c.end();

        c.globalGet(spGlobal).localSet(savedSp);
        c.i32Const(80).call(fnPush).localSet(ptr);
        c.localGet(ptr).i32Const(0).i32Const(80).memoryFill(memIdx);

        c.localGet(ptr).localGet(dispatchLen).i32Store(2, 0, memIdx);
        c.localGet(ptr).i32Const(WasmGpuTensorGen.WG_THREAD_STRIDE_1D).i32Store(2, 4, memIdx);
        c.localGet(ptr).localGet(tSh).localGet(ax).arrayGet(ts.i32ArrType).i32Store(2, 8, memIdx);
        c.localGet(ptr).localGet(vSh).localGet(ax).arrayGet(ts.i32ArrType).i32Store(2, 12, memIdx);
        c.localGet(ptr).localGet(2).i32Store(2, 16, memIdx);
        c.localGet(ptr).localGet(innerSz).i32Store(2, 20, memIdx);
        c.localGet(ptr)
                .localGet(inPlace)
                .if_(i32)
                .i32Const(0)
                .else_()
                .localGet(rawT)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .end()
                .i32Store(2, 24, memIdx);
        c.localGet(ptr)
                .localGet(rawV)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .i32Store(2, 28, memIdx);
        c.localGet(ptr).localGet(inPlace).i32Store(2, 36, memIdx);

        c.localGet(inPlace).if_();
        c.localGet(ptr).call(fnDummyRo).i32Store(2, 48, memIdx);
        c.localGet(ptr).i32Const(0).i32Store(2, 52, memIdx);
        c.else_();
        base.emitStoreBindingGs(c, ptr, 48, gsT, rawT, memIdx);
        c.end();
        base.emitStoreBindingGs(c, ptr, 56, gsV, rawV, memIdx);
        WasmGpuTensorGen.emitStoreZeroOffBinding(c, ptr, 64, outBuf, memIdx);

        c.call(ensureShader);
        c.i32Const(WgslKernelId.SLICE_UPDATE_32.id())
                .localGet(ptr)
                .i32Const(48)
                .localGet(ptr)
                .i32Const(48)
                .op(SimpleOp.I32_ADD)
                .i32Const(3)
                .localGet(dispatchLen)
                .call(fnDisp);

        c.localGet(savedSp).localGet(ptr).call(fnPop);
        c.localGet(inPlace).if_().localGet(0).return_().end();
        c.localGet(dt)
                .localGet(tSh)
                .localGet(outBuf)
                .localGet(tBytes)
                .localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_EQ)
                .if_(i32)
                .i32Const(WasmTensorCoreGen.FMT_F32)
                .else_()
                .i32Const(WasmTensorCoreGen.FMT_I32)
                .end()
                .call(fnWrap);
        return fnGpuSliceUpdate;
    }

    public int ensureGpuReduce() {
        if (fnGpuReduce >= 0) {
            return fnGpuReduce;
        }
        int ensureF32 = gpu.ensureBuiltinShader(WgslKernelId.REDUCE_AXIS_F32);
        int ensureI32 = gpu.ensureBuiltinShader(WgslKernelId.REDUCE_AXIS_I32);
        int memIdx = linearMem.ensureLocalMemory();
        int spGlobal = linearMem.spGlobal();
        int fnPush = linearMem.ensureScratchPush();
        int fnPop = linearMem.ensureScratchPop();
        int fnShould = gpu.ensureShouldUseGpu1();
        int fnContigGs = base.ensureContigGpuStorage();
        int fnDisp = base.ensureDispatch1D();
        int fnWrap = base.ensureWrapGpuTensor();

        WasmValType i32 = WasmValType.I32;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_tensor_reduce",
                        ts.internFuncType(
                                List.of(core.refTensor, i32, core.refI32Arr, i32),
                                List.of(core.refTensor)),
                        List.of("t", "op", "axes", "keepDims"));
        fnGpuReduce = fn.funcIndex();

        int dt = fn.addLocal("dt", i32, 4);
        int sh = fn.addLocal("sh", core.refI32Arr, 4);
        int rank = fn.addLocal("rank", i32, 4);
        int sz = fn.addLocal("sz", i32, 4);
        int ax = fn.addLocal("ax", i32, 4);
        int redLen = fn.addLocal("redLen", i32, 4);
        int innerSz = fn.addLocal("innerSz", i32, 4);
        int outLen = fn.addLocal("outLen", i32, 4);
        int outSh = fn.addLocal("outSh", WasmValType.refNull(ts.i32ArrType), 4);
        int k = fn.addLocal("k", i32, 4);
        int p = fn.addLocal("p", i32, 4);
        int gs = fn.addLocal("gs", WasmValType.refNull(gpu.gpuStorageType), 4);
        int rawOff = fn.addLocal("rawOff", i32, 4);
        int outDt = fn.addLocal("outDt", i32, 4);
        int outFmt = fn.addLocal("outFmt", i32, 4);
        int outBytes = fn.addLocal("outBytes", i32, 4);
        int outBuf = fn.addLocal("outBuf", i32, 4);
        int savedSp = fn.addLocal("savedSp", i32, 4);
        int ptr = fn.addLocal("ptr", i32, 4);

        WasmCodeBuilder c = fn.code();
        c.localGet(0).structGet(ts.tensorType, 0).localSet(dt);
        c.localGet(0).structGet(ts.tensorType, 1).localTee(sh).arrayLen().localSet(rank);
        c.localGet(sh).call(core.fnTotalSize).localSet(sz);

        c.localGet(2)
                .arrayLen()
                .i32Const(1)
                .op(SimpleOp.I32_EQ)
                .localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_EQ)
                .localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_INT)
                .op(SimpleOp.I32_EQ)
                .localGet(1)
                .i32Const(WasmTensorOpsGen.R_MEAN)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_AND)
                .op(SimpleOp.I32_OR)
                .op(SimpleOp.I32_AND)
                .op(SimpleOp.I32_EQZ)
                .if_()
                .localGet(0)
                .localGet(1)
                .localGet(2)
                .localGet(3)
                .call(ops.fnReduce)
                .return_()
                .end();

        c.localGet(2).i32Const(0).arrayGet(ts.i32ArrType).localSet(ax);
        c.localGet(ax)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .if_()
                .localGet(ax)
                .localGet(rank)
                .op(SimpleOp.I32_ADD)
                .localSet(ax)
                .end();
        c.localGet(ax)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .localGet(ax)
                .localGet(rank)
                .op(SimpleOp.I32_GE_S)
                .op(SimpleOp.I32_OR)
                .if_()
                .localGet(0)
                .localGet(1)
                .localGet(2)
                .localGet(3)
                .call(ops.fnReduce)
                .return_()
                .end();

        c.localGet(sh).localGet(ax).arrayGet(ts.i32ArrType).localSet(redLen);
        c.localGet(redLen)
                .i32Const(0)
                .op(SimpleOp.I32_LE_S)
                .localGet(0)
                .localGet(sz)
                .i32Const(gpu.elemOffloadThreshold())
                .call(fnShould)
                .op(SimpleOp.I32_EQZ)
                .op(SimpleOp.I32_OR)
                .if_()
                .localGet(0)
                .localGet(1)
                .localGet(2)
                .localGet(3)
                .call(ops.fnReduce)
                .return_()
                .end();

        c.i32Const(1).localSet(innerSz);
        c.localGet(3).if_();
        c.localGet(sh).call(core.fnCloneI32Arr).localSet(outSh);
        c.localGet(outSh).localGet(ax).i32Const(1).arraySet(ts.i32ArrType);
        c.else_();
        c.localGet(rank)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .arrayNewDefault(ts.i32ArrType)
                .localSet(outSh);
        c.i32Const(0).localSet(k);
        c.i32Const(0).localSet(p);
        c.block().loop();
        c.localGet(k).localGet(rank).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(k).localGet(ax).op(SimpleOp.I32_NE).if_();
        c.localGet(outSh)
                .localGet(p)
                .localGet(sh)
                .localGet(k)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(p).i32Const(1).op(SimpleOp.I32_ADD).localSet(p);
        c.end();
        c.localGet(k).i32Const(1).op(SimpleOp.I32_ADD).localSet(k).br(0);
        c.end().end();
        c.end();

        c.localGet(ax).i32Const(1).op(SimpleOp.I32_ADD).localSet(k);
        c.block().loop();
        c.localGet(k).localGet(rank).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(innerSz)
                .localGet(sh)
                .localGet(k)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I32_MUL)
                .localSet(innerSz);
        c.localGet(k).i32Const(1).op(SimpleOp.I32_ADD).localSet(k).br(0);
        c.end().end();

        c.localGet(sz).localGet(redLen).op(SimpleOp.I32_DIV_U).localSet(outLen);
        c.localGet(1)
                .i32Const(WasmTensorOpsGen.R_ARGMAX)
                .op(SimpleOp.I32_EQ)
                .if_()
                .i32Const(WasmTensorCoreGen.DT_INT)
                .localSet(outDt)
                .i32Const(WasmTensorCoreGen.FMT_I32)
                .localSet(outFmt)
                .else_()
                .localGet(dt)
                .localSet(outDt)
                .localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_EQ)
                .if_(i32)
                .i32Const(WasmTensorCoreGen.FMT_F32)
                .else_()
                .i32Const(WasmTensorCoreGen.FMT_I32)
                .end()
                .localSet(outFmt)
                .end();

        c.localGet(0).call(fnContigGs).localSet(gs);
        c.localGet(gs)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawOff);
        c.localGet(outLen)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .localTee(outBytes)
                .i32Const(0)
                .call(gpu.fnGpuAlloc)
                .localSet(outBuf);

        c.globalGet(spGlobal).localSet(savedSp);
        c.i32Const(48).call(fnPush).localSet(ptr);
        c.localGet(ptr).i32Const(0).i32Const(48).memoryFill(memIdx);

        int wgCoop = fn.addLocal("wgCoop", i32, 4);
        c.localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_EQ)
                .localGet(redLen)
                .i32Const(256)
                .op(SimpleOp.I32_GE_S)
                .op(SimpleOp.I32_AND)
                .localGet(outLen)
                .i32Const(4096)
                .op(SimpleOp.I32_LE_S)
                .op(SimpleOp.I32_AND)
                .localSet(wgCoop);

        c.localGet(ptr).localGet(outLen).i32Store(2, 0, memIdx);
        c.localGet(ptr)
                .localGet(wgCoop)
                .if_(i32)
                .i32Const(65_535)
                .else_()
                .i32Const(WasmGpuTensorGen.WG_THREAD_STRIDE_1D)
                .end()
                .i32Store(2, 4, memIdx);
        c.localGet(ptr).localGet(1).i32Store(2, 8, memIdx);
        c.localGet(ptr).localGet(redLen).i32Store(2, 12, memIdx);
        c.localGet(ptr).localGet(innerSz).i32Store(2, 16, memIdx);
        c.localGet(ptr)
                .localGet(rawOff)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .i32Store(2, 20, memIdx);
        c.localGet(ptr).localGet(wgCoop).i32Store(2, 28, memIdx);

        base.emitStoreBindingGs(c, ptr, 32, gs, rawOff, memIdx);
        WasmGpuTensorGen.emitStoreZeroOffBinding(c, ptr, 40, outBuf, memIdx);

        c.localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_EQ)
                .if_(i32)
                .call(ensureF32)
                .i32Const(WgslKernelId.REDUCE_AXIS_F32.id())
                .else_()
                .call(ensureI32)
                .i32Const(WgslKernelId.REDUCE_AXIS_I32.id())
                .end();
        c.localGet(ptr)
                .i32Const(32)
                .localGet(ptr)
                .i32Const(32)
                .op(SimpleOp.I32_ADD)
                .i32Const(2)
                .localGet(wgCoop)
                .if_(i32)
                .localGet(outLen)
                .i32Const(8)
                .op(SimpleOp.I32_SHL)
                .else_()
                .localGet(outLen)
                .end()
                .call(fnDisp);

        c.localGet(savedSp).localGet(ptr).call(fnPop);
        c.localGet(outDt)
                .localGet(outSh)
                .refAsNonNull()
                .localGet(outBuf)
                .localGet(outBytes)
                .localGet(outFmt)
                .call(fnWrap);
        return fnGpuReduce;
    }

    public int ensureGpuTopk() {
        if (fnGpuTopk >= 0) {
            return fnGpuTopk;
        }
        int ensureShader = gpu.ensureBuiltinShader(WgslKernelId.TOPK_F32);
        int memIdx = linearMem.ensureLocalMemory();
        int spGlobal = linearMem.spGlobal();
        int fnPush = linearMem.ensureScratchPush();
        int fnPop = linearMem.ensureScratchPop();
        int fnShould = gpu.ensureShouldUseGpu1();
        int fnContigGs = base.ensureContigGpuStorage();
        int fnDisp = base.ensureDispatch1D();
        int fnWrap = base.ensureWrapGpuTensor();

        WasmValType i32 = WasmValType.I32;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_tensor_topk",
                        ts.internFuncType(
                                List.of(core.refTensor, i32, i32),
                                List.of(WasmValType.ref(ts.tupleType))),
                        List.of("t", "axis", "k"));
        fnGpuTopk = fn.funcIndex();

        int sh = fn.addLocal("sh", core.refI32Arr, 3);
        int rank = fn.addLocal("rank", i32, 3);
        int sz = fn.addLocal("sz", i32, 3);
        int ax = fn.addLocal("ax", i32, 3);
        int axisLen = fn.addLocal("axisLen", i32, 3);
        int innerSz = fn.addLocal("innerSz", i32, 3);
        int sliceCount = fn.addLocal("sliceCount", i32, 3);
        int outSh = fn.addLocal("outSh", core.refI32Arr, 3);
        int d = fn.addLocal("d", i32, 3);
        int gs = fn.addLocal("gs", WasmValType.refNull(gpu.gpuStorageType), 3);
        int rawOff = fn.addLocal("rawOff", i32, 3);
        int outBytes = fn.addLocal("outBytes", i32, 3);
        int valBuf = fn.addLocal("valBuf", i32, 3);
        int idxBuf = fn.addLocal("idxBuf", i32, 3);
        int savedSp = fn.addLocal("savedSp", i32, 3);
        int ptr = fn.addLocal("ptr", i32, 3);

        WasmCodeBuilder c = fn.code();
        c.localGet(0).structGet(ts.tensorType, 1).localTee(sh).arrayLen().localSet(rank);
        c.localGet(sh).call(core.fnTotalSize).localSet(sz);
        c.localGet(1).localSet(ax);
        c.localGet(ax)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .if_()
                .localGet(ax)
                .localGet(rank)
                .op(SimpleOp.I32_ADD)
                .localSet(ax)
                .end();

        c.localGet(0)
                .structGet(ts.tensorType, 0)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_NE)
                .localGet(ax)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .op(SimpleOp.I32_OR)
                .localGet(ax)
                .localGet(rank)
                .op(SimpleOp.I32_GE_S)
                .op(SimpleOp.I32_OR)
                .localGet(2)
                .i32Const(0)
                .op(SimpleOp.I32_LE_S)
                .op(SimpleOp.I32_OR)
                .localGet(2)
                .i32Const(64)
                .op(SimpleOp.I32_GT_S)
                .op(SimpleOp.I32_OR)
                .if_()
                .localGet(0)
                .localGet(1)
                .localGet(2)
                .call(ops.fnTopk)
                .return_()
                .end();

        c.localGet(sh).localGet(ax).arrayGet(ts.i32ArrType).localSet(axisLen);
        c.localGet(2)
                .localGet(axisLen)
                .op(SimpleOp.I32_GT_S)
                .localGet(0)
                .localGet(sz)
                .i32Const(gpu.elemOffloadThreshold())
                .call(fnShould)
                .op(SimpleOp.I32_EQZ)
                .op(SimpleOp.I32_OR)
                .if_()
                .localGet(0)
                .localGet(1)
                .localGet(2)
                .call(ops.fnTopk)
                .return_()
                .end();

        c.localGet(sh).call(core.fnCloneI32Arr).localSet(outSh);
        c.localGet(outSh).localGet(ax).localGet(2).arraySet(ts.i32ArrType);
        c.i32Const(1).localSet(innerSz);
        c.localGet(ax).i32Const(1).op(SimpleOp.I32_ADD).localSet(d);
        c.block().loop();
        c.localGet(d).localGet(rank).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(innerSz)
                .localGet(sh)
                .localGet(d)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I32_MUL)
                .localSet(innerSz);
        c.localGet(d).i32Const(1).op(SimpleOp.I32_ADD).localSet(d).br(0);
        c.end().end();

        c.localGet(sz).localGet(axisLen).op(SimpleOp.I32_DIV_U).localSet(sliceCount);
        c.localGet(sliceCount)
                .localGet(2)
                .op(SimpleOp.I32_MUL)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .localSet(outBytes);
        c.localGet(0).call(fnContigGs).localSet(gs);
        c.localGet(gs)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawOff);
        c.localGet(outBytes).i32Const(0).call(gpu.fnGpuAlloc).localSet(valBuf);
        c.localGet(outBytes).i32Const(0).call(gpu.fnGpuAlloc).localSet(idxBuf);

        c.globalGet(spGlobal).localSet(savedSp);
        c.i32Const(64).call(fnPush).localSet(ptr);
        c.localGet(ptr).i32Const(0).i32Const(64).memoryFill(memIdx);

        int wgCoop = fn.addLocal("wgCoop", i32, 3);
        c.localGet(axisLen)
                .i32Const(256)
                .op(SimpleOp.I32_GE_S)
                .localGet(sliceCount)
                .i32Const(4096)
                .op(SimpleOp.I32_LE_S)
                .op(SimpleOp.I32_AND)
                .localSet(wgCoop);

        c.localGet(ptr).localGet(sliceCount).i32Store(2, 0, memIdx);
        c.localGet(ptr)
                .localGet(wgCoop)
                .if_(i32)
                .i32Const(65_535)
                .else_()
                .i32Const(WasmGpuTensorGen.WG_THREAD_STRIDE_1D)
                .end()
                .i32Store(2, 4, memIdx);
        c.localGet(ptr).localGet(axisLen).i32Store(2, 8, memIdx);
        c.localGet(ptr).localGet(2).i32Store(2, 12, memIdx);
        c.localGet(ptr).localGet(innerSz).i32Store(2, 16, memIdx);
        c.localGet(ptr)
                .localGet(rawOff)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .i32Store(2, 20, memIdx);
        c.localGet(ptr).localGet(wgCoop).i32Store(2, 24, memIdx);

        base.emitStoreBindingGs(c, ptr, 32, gs, rawOff, memIdx);
        WasmGpuTensorGen.emitStoreZeroOffBinding(c, ptr, 40, valBuf, memIdx);
        WasmGpuTensorGen.emitStoreZeroOffBinding(c, ptr, 48, idxBuf, memIdx);

        c.call(ensureShader);
        c.i32Const(WgslKernelId.TOPK_F32.id())
                .localGet(ptr)
                .i32Const(32)
                .localGet(ptr)
                .i32Const(32)
                .op(SimpleOp.I32_ADD)
                .i32Const(3)
                .localGet(wgCoop)
                .if_(i32)
                .localGet(sliceCount)
                .i32Const(8)
                .op(SimpleOp.I32_SHL)
                .else_()
                .localGet(sliceCount)
                .end()
                .call(fnDisp);

        c.localGet(savedSp).localGet(ptr).call(fnPop);
        c.i32Const(WasmTensorCoreGen.DT_FLOAT)
                .localGet(outSh)
                .localGet(valBuf)
                .localGet(outBytes)
                .i32Const(WasmTensorCoreGen.FMT_F32)
                .call(fnWrap)
                .i32Const(WasmTensorCoreGen.DT_INT)
                .localGet(outSh)
                .call(core.fnCloneI32Arr)
                .localGet(idxBuf)
                .localGet(outBytes)
                .i32Const(WasmTensorCoreGen.FMT_I32)
                .call(fnWrap)
                .arrayNewFixed(ts.anyArrType, 2)
                .structNew(ts.tupleType);
        return fnGpuTopk;
    }
}
