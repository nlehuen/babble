package org.babblelang.runtime.wasm;

import java.util.List;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmInstr.SimpleOp;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;

/**
 * Core WebAssembly 3.0 WasmGC tensor runtime ({@code BIP033-I3}/{@code P4}): typed dense array
 * storage accessors, shape/stride utilities, factories, readouts, builder, iteration, equality,
 * hashing, formatting, and dynamic type checking.
 */
public final class WasmTensorCoreGen {
    public static final int DT_FLOAT = 0;
    public static final int DT_DOUBLE = 1;
    public static final int DT_FLOAT16 = 2;
    public static final int DT_BFLOAT16 = 3;
    public static final int DT_BYTE = 4;
    public static final int DT_SHORT = 5;
    public static final int DT_INT = 6;
    public static final int DT_LONG = 7;
    public static final int DT_BOOL = 8;

    public static final int FMT_F32 = 0;
    public static final int FMT_F64 = 1;
    public static final int FMT_F16 = 2;
    public static final int FMT_BF16 = 3;
    public static final int FMT_I8 = 4;
    public static final int FMT_I16 = 5;
    public static final int FMT_I32 = 6;
    public static final int FMT_I64 = 7;
    public static final int FMT_Q4_0 = 8;
    public static final int FMT_Q8_0 = 9;
    public static final int FMT_Q2_K = 10;
    public static final int FMT_Q4_K = 11;
    public static final int FMT_Q5_K = 12;
    public static final int FMT_Q6_K = 13;
    public static final int FMT_MXFP4 = 14;

    public static int dtypeCode(String name) {
        if (name == null) return DT_FLOAT;
        return switch (name) {
            case "float" -> DT_FLOAT;
            case "double" -> DT_DOUBLE;
            case "float16" -> DT_FLOAT16;
            case "bfloat16" -> DT_BFLOAT16;
            case "byte" -> DT_BYTE;
            case "short" -> DT_SHORT;
            case "int" -> DT_INT;
            case "long" -> DT_LONG;
            case "bool" -> DT_BOOL;
            default -> DT_FLOAT;
        };
    }

    public static int formatCode(String name) {
        if (name == null) return FMT_F32;
        return switch (name.toLowerCase(java.util.Locale.ROOT)) {
            case "f32", "float" -> FMT_F32;
            case "f64", "double" -> FMT_F64;
            case "f16", "float16" -> FMT_F16;
            case "bf16", "bfloat16" -> FMT_BF16;
            case "i8", "byte" -> FMT_I8;
            case "i16", "short" -> FMT_I16;
            case "i32", "int" -> FMT_I32;
            case "i64", "long" -> FMT_I64;
            case "q4_0" -> FMT_Q4_0;
            case "q8_0" -> FMT_Q8_0;
            case "q2_k" -> FMT_Q2_K;
            case "q4_k" -> FMT_Q4_K;
            case "q5_k" -> FMT_Q5_K;
            case "q6_k" -> FMT_Q6_K;
            case "mxfp4" -> FMT_MXFP4;
            default -> -1;
        };
    }

    final WasmTypeSystem ts;
    final WasmRuntimeGen rt;
    final WasmArrayOpsGen arrOps;
    final WasmValType refAnyNull;
    final WasmValType refAnyNonNull;
    final WasmValType refTensor;
    final WasmValType refBuilder;
    final WasmValType refI32Arr;
    final WasmValType refI64Arr;
    final WasmValType refAnyArr;
    final WasmValType refStr;

    public final int fnAllocStorage;
    public final int fnReadF64;
    public final int fnReadI64;
    public final int fnReadBoxed;
    public final int fnWriteF64;
    public final int fnWriteI64;
    public final int fnWriteBoxed;

    public final int fnContigStrides;
    public final int fnTotalSize;
    public final int fnFlatOffset;
    public final int fnIncCoords;
    public final int fnIsContig;
    public final int fnCloneI32Arr;

    public final int fnZeros;
    public final int fnOnes;
    public final int fnEye;
    public final int fnFull;
    public final int fnOf;
    public final int fnArange;
    public final int fnRand;
    public final int fnFromArray;
    public final int fnFromBytes;

    public final int fnShapeList;
    public final int fnDtypeName;
    public final int fnGet;
    public final int fnItem;
    public final int fnIter;

    public final int fnBuilderNew;
    public final int fnBuilderFill;
    public final int fnBuilderSet;
    public final int fnBuilderBuild;
    public final int fnBuilderShape;

    public final int fnTensorEq;
    public final int fnTensorHash;
    public final int fnTensorFmt;
    public final int fnTensorTypeCheck;
    public final int fnFormatShape;
    public final WasmQuantDequantGen quant;
    private final WasmGpuRuntimeGen gpuRuntime;

    public WasmGpuRuntimeGen gpuRuntime() {
        return gpuRuntime;
    }

    public WasmTensorCoreGen(
            WasmModule mod, WasmTypeSystem ts, WasmRuntimeGen rt, WasmArrayOpsGen arrOps) {
        this(mod, ts, rt, arrOps, null);
    }

    public WasmTensorCoreGen(
            WasmModule mod,
            WasmTypeSystem ts,
            WasmRuntimeGen rt,
            WasmArrayOpsGen arrOps,
            WasmGpuRuntimeGen gpuRuntime) {
        this.ts = ts;
        this.rt = rt;
        this.arrOps = arrOps;
        this.gpuRuntime = gpuRuntime;
        this.quant = new WasmQuantDequantGen(mod, ts, rt, this);
        if (this.gpuRuntime != null) {
            this.gpuRuntime.setQuantDequant(this.quant);
        }
        this.refAnyNull = WasmValType.refNull(ts.anyType);
        this.refAnyNonNull = new WasmValType.Ref(WasmValType.HeapType.Abstract.ANY, false);
        this.refTensor = WasmValType.ref(ts.tensorType);
        this.refBuilder = WasmValType.ref(ts.tensorBuilderType);
        this.refI32Arr = WasmValType.ref(ts.i32ArrType);
        this.refI64Arr = WasmValType.ref(ts.i64ArrType);
        this.refAnyArr = WasmValType.ref(ts.anyArrType);
        this.refStr = WasmValType.ref(ts.stringType);

        WasmValType i32 = WasmValType.I32;
        WasmValType i64 = WasmValType.I64;
        WasmValType f64 = WasmValType.F64;

        var dAlloc =
                mod.addFunction(
                        "tensor_alloc_storage",
                        ts.internFuncType(List.of(i32, i32), List.of(refAnyNonNull)),
                        List.of("dt", "len"));
        var dReadF64 =
                mod.addFunction(
                        "tensor_read_f64",
                        ts.internFuncType(List.of(i32, refAnyNonNull, i32), List.of(f64)),
                        List.of("dt", "data", "idx"));
        var dReadI64 =
                mod.addFunction(
                        "tensor_read_i64",
                        ts.internFuncType(List.of(i32, refAnyNonNull, i32), List.of(i64)),
                        List.of("dt", "data", "idx"));
        var dReadBoxed =
                mod.addFunction(
                        "tensor_read_boxed",
                        ts.internFuncType(List.of(i32, refAnyNonNull, i32), List.of(refAnyNull)),
                        List.of("dt", "data", "idx"));
        var dWriteF64 =
                mod.addFunction(
                        "tensor_write_f64",
                        ts.internFuncType(List.of(i32, refAnyNonNull, i32, f64), List.of()),
                        List.of("dt", "data", "idx", "v"));
        var dWriteI64 =
                mod.addFunction(
                        "tensor_write_i64",
                        ts.internFuncType(List.of(i32, refAnyNonNull, i32, i64), List.of()),
                        List.of("dt", "data", "idx", "v"));
        var dWriteBoxed =
                mod.addFunction(
                        "tensor_write_boxed",
                        ts.internFuncType(List.of(i32, refAnyNonNull, i32, refAnyNull), List.of()),
                        List.of("dt", "data", "idx", "v"));

        var dStrides =
                mod.addFunction(
                        "tensor_contig_strides",
                        ts.internFuncType(List.of(refI32Arr), List.of(refI64Arr)),
                        List.of("shape"));
        var dTotal =
                mod.addFunction(
                        "tensor_total_size",
                        ts.internFuncType(List.of(refI32Arr), List.of(i32)),
                        List.of("shape"));
        var dFlat =
                mod.addFunction(
                        "tensor_flat_offset",
                        ts.internFuncType(List.of(refI32Arr, refI64Arr, i64), List.of(i32)),
                        List.of("coords", "strides", "off"));
        var dInc =
                mod.addFunction(
                        "tensor_inc_coords",
                        ts.internFuncType(List.of(refI32Arr, refI32Arr), List.of(i32)),
                        List.of("coords", "shape"));
        var dIsContig =
                mod.addFunction(
                        "tensor_is_contig",
                        ts.internFuncType(List.of(refTensor), List.of(i32)),
                        List.of("t"));
        var dCloneI32 =
                mod.addFunction(
                        "tensor_clone_i32arr",
                        ts.internFuncType(List.of(refI32Arr), List.of(refI32Arr)),
                        List.of("src"));

        var dZeros =
                mod.addFunction(
                        "tensor_zeros",
                        ts.internFuncType(List.of(i32, refI32Arr), List.of(refTensor)),
                        List.of("dt", "shape"));
        var dOnes =
                mod.addFunction(
                        "tensor_ones",
                        ts.internFuncType(List.of(i32, refI32Arr), List.of(refTensor)),
                        List.of("dt", "shape"));
        var dEye =
                mod.addFunction(
                        "tensor_eye",
                        ts.internFuncType(List.of(i32, refI32Arr), List.of(refTensor)),
                        List.of("dt", "shape"));
        var dFull =
                mod.addFunction(
                        "tensor_full",
                        ts.internFuncType(List.of(i32, refAnyNull, refI32Arr), List.of(refTensor)),
                        List.of("dt", "val", "shape"));
        var dOf =
                mod.addFunction(
                        "tensor_of",
                        ts.internFuncType(
                                List.of(i32, refI32Arr, refAnyArr, i32), List.of(refTensor)),
                        List.of("dt", "shape", "vals", "nested"));
        var dArange =
                mod.addFunction(
                        "tensor_arange",
                        ts.internFuncType(List.of(i32, i32, i32), List.of(refTensor)),
                        List.of("start", "end", "step"));
        var dRand =
                mod.addFunction(
                        "tensor_rand",
                        ts.internFuncType(List.of(i32, refI32Arr, refAnyNull), List.of(refTensor)),
                        List.of("dt", "shape", "seed"));
        var dFromArray =
                mod.addFunction(
                        "tensor_from_array",
                        ts.internFuncType(
                                List.of(i32, refAnyNull, refI32Arr, i32), List.of(refTensor)),
                        List.of("dt", "arr", "shape", "unique"));
        var dFromBytes =
                mod.addFunction(
                        "tensor_from_bytes",
                        ts.internFuncType(
                                List.of(i32, refStr, WasmValType.ref(ts.i8ArrType), refI32Arr),
                                List.of(refTensor)),
                        List.of("dt", "fmtStr", "bytes", "shape"));

        var dShapeList =
                mod.addFunction(
                        "tensor_shape_list",
                        ts.internFuncType(
                                List.of(refTensor), List.of(WasmValType.ref(ts.intArrayType))),
                        List.of("t"));
        var dDtypeName =
                mod.addFunction(
                        "tensor_dtype_name",
                        ts.internFuncType(List.of(i32), List.of(refStr)),
                        List.of("dt"));
        var dGet =
                mod.addFunction(
                        "tensor_get",
                        ts.internFuncType(List.of(refTensor, refI32Arr), List.of(refAnyNull)),
                        List.of("t", "idx"));
        var dItem =
                mod.addFunction(
                        "tensor_item",
                        ts.internFuncType(List.of(refTensor), List.of(refAnyNull)),
                        List.of("t"));
        var dIter =
                mod.addFunction(
                        "tensor_iter",
                        ts.internFuncType(
                                List.of(refTensor),
                                List.of(WasmValType.ref(ts.collectionIterType))),
                        List.of("t"));

        var dBNew =
                mod.addFunction(
                        "tensor_builder_new",
                        ts.internFuncType(List.of(i32, refI32Arr), List.of(refBuilder)),
                        List.of("dt", "shape"));
        var dBFill =
                mod.addFunction(
                        "tensor_builder_fill",
                        ts.internFuncType(List.of(refBuilder, refAnyNull), List.of(refBuilder)),
                        List.of("b", "v"));
        var dBSet =
                mod.addFunction(
                        "tensor_builder_set",
                        ts.internFuncType(
                                List.of(refBuilder, refI32Arr, refAnyNull), List.of(refBuilder)),
                        List.of("b", "idx", "v"));
        var dBBuild =
                mod.addFunction(
                        "tensor_builder_build",
                        ts.internFuncType(List.of(refBuilder), List.of(refTensor)),
                        List.of("b"));
        var dBShape =
                mod.addFunction(
                        "tensor_builder_shape",
                        ts.internFuncType(
                                List.of(refBuilder), List.of(WasmValType.ref(ts.intArrayType))),
                        List.of("b"));

        var dEq =
                mod.addFunction(
                        "tensor_equals",
                        ts.internFuncType(List.of(refAnyNull, refAnyNull), List.of(i32)),
                        List.of("a", "b"));
        var dHash =
                mod.addFunction(
                        "tensor_hash",
                        ts.internFuncType(List.of(refAnyNull), List.of(i32)),
                        List.of("a"));
        var dFmt =
                mod.addFunction(
                        "tensor_format",
                        ts.internFuncType(List.of(refAnyNull), List.of(refStr)),
                        List.of("a"));
        var dCheck =
                mod.addFunction(
                        "tensor_type_check",
                        ts.internFuncType(List.of(refAnyNull, i32, i32, refI32Arr), List.of(i32)),
                        List.of("v", "expDt", "expRank", "expDims"));
        var dFormatShape =
                mod.addFunction(
                        "tensor_format_shape",
                        ts.internFuncType(
                                List.of(refI32Arr), List.of(WasmValType.ref(ts.stringType))),
                        List.of("sh"));

        this.fnAllocStorage = dAlloc.funcIndex();
        this.fnReadF64 = dReadF64.funcIndex();
        this.fnReadI64 = dReadI64.funcIndex();
        this.fnReadBoxed = dReadBoxed.funcIndex();
        this.fnWriteF64 = dWriteF64.funcIndex();
        this.fnWriteI64 = dWriteI64.funcIndex();
        this.fnWriteBoxed = dWriteBoxed.funcIndex();
        this.fnContigStrides = dStrides.funcIndex();
        this.fnTotalSize = dTotal.funcIndex();
        this.fnFlatOffset = dFlat.funcIndex();
        this.fnIncCoords = dInc.funcIndex();
        this.fnIsContig = dIsContig.funcIndex();
        this.fnCloneI32Arr = dCloneI32.funcIndex();
        this.fnZeros = dZeros.funcIndex();
        this.fnOnes = dOnes.funcIndex();
        this.fnEye = dEye.funcIndex();
        this.fnFull = dFull.funcIndex();
        this.fnOf = dOf.funcIndex();
        this.fnArange = dArange.funcIndex();
        this.fnRand = dRand.funcIndex();
        this.fnFromArray = dFromArray.funcIndex();
        this.fnFromBytes = dFromBytes.funcIndex();
        this.fnShapeList = dShapeList.funcIndex();
        this.fnDtypeName = dDtypeName.funcIndex();
        this.fnGet = dGet.funcIndex();
        this.fnItem = dItem.funcIndex();
        this.fnIter = dIter.funcIndex();
        this.fnBuilderNew = dBNew.funcIndex();
        this.fnBuilderFill = dBFill.funcIndex();
        this.fnBuilderSet = dBSet.funcIndex();
        this.fnBuilderBuild = dBBuild.funcIndex();
        this.fnBuilderShape = dBShape.funcIndex();
        this.fnTensorEq = dEq.funcIndex();
        this.fnTensorHash = dHash.funcIndex();
        this.fnTensorFmt = dFmt.funcIndex();
        this.fnTensorTypeCheck = dCheck.funcIndex();
        this.fnFormatShape = dFormatShape.funcIndex();

        emitAllocStorage(dAlloc);
        emitReadF64(dReadF64);
        emitReadI64(dReadI64);
        emitReadBoxed(dReadBoxed);
        emitWriteF64(dWriteF64);
        emitWriteI64(dWriteI64);
        emitWriteBoxed(dWriteBoxed);
        emitContigStrides(dStrides);
        emitTotalSize(dTotal);
        emitFlatOffset(dFlat);
        emitIncCoords(dInc);
        emitIsContig(dIsContig);
        emitCloneI32Arr(dCloneI32);
        WasmTensorCoreBodyGen body = new WasmTensorCoreBodyGen(this);
        body.emitZeros(dZeros);
        body.emitOnes(dOnes);
        body.emitEye(dEye);
        body.emitFull(dFull);
        body.emitOf(dOf);
        body.emitArange(dArange);
        body.emitRand(dRand);
        body.emitFromArray(dFromArray);
        body.emitFromBytes(dFromBytes);
        body.emitShapeList(dShapeList);
        body.emitDtypeName(dDtypeName);
        body.emitGet(dGet);
        body.emitItem(dItem);
        body.emitIter(dIter);
        body.emitBuilderNew(dBNew);
        body.emitBuilderFill(dBFill);
        body.emitBuilderSet(dBSet);
        body.emitBuilderBuild(dBBuild);
        body.emitBuilderShape(dBShape);
        body.emitTensorEq(dEq);
        body.emitTensorHash(dHash);
        body.emitTensorFmt(dFmt);
        body.emitTensorTypeCheck(dCheck);
        emitFormatShape(dFormatShape);
    }

    private void emitFormatShape(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int len = fn.addLocal("len", WasmValType.I32, 1);
        int i = fn.addLocal("i", WasmValType.I32, 1);
        int res = fn.addLocal("res", WasmValType.ref(ts.stringType), 1);
        rt.emitStringLit(c, "[");
        c.localSet(res);
        c.localGet(0).arrayLen().localSet(len);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(len).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(i).i32Const(0).op(SimpleOp.I32_GT_S).if_();
        c.localGet(res);
        rt.emitStringLit(c, ", ");
        c.call(rt.fnStrConcat).localSet(res);
        c.end();
        c.localGet(res)
                .localGet(0)
                .localGet(i)
                .arrayGet(ts.i32ArrType)
                .call(rt.fnIntToStr)
                .call(rt.fnStrConcat)
                .localSet(res);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(res);
        rt.emitStringLit(c, "]");
        c.call(rt.fnStrConcat);
    }

    void emitThrow(WasmCodeBuilder c, String msg) {
        rt.emitStringLit(c, msg);
        c.i32Const(0).call(rt.fnThrowMsg).unreachable();
    }

    void emitThrowIndexOutOfBounds(
            WasmCodeBuilder c, int rawIdxLocal, int axisLocal, int dimLocal) {
        rt.emitStringLit(c, "java.lang.IndexOutOfBoundsException: Index ");
        c.localGet(rawIdxLocal).call(rt.fnIntToStr).call(rt.fnStrConcat);
        rt.emitStringLit(c, " out of bounds for axis ");
        c.call(rt.fnStrConcat).localGet(axisLocal).call(rt.fnIntToStr).call(rt.fnStrConcat);
        rt.emitStringLit(c, " of size ");
        c.call(rt.fnStrConcat)
                .localGet(dimLocal)
                .call(rt.fnIntToStr)
                .call(rt.fnStrConcat)
                .i32Const(0)
                .call(rt.fnThrowJavaRuntime)
                .unreachable();
    }

    private void emitAllocStorage(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        // dt: 0=f32, 1=f64, 2=f16(i16), 3=bf16(i16), 4=i8, 5=i16, 6=i32, 7=i64, 8=bool(i8)
        c.localGet(0).i32Const(DT_FLOAT).op(SimpleOp.I32_EQ).if_();
        c.localGet(1).arrayNewDefault(ts.f32ArrType).return_().end();
        c.localGet(0).i32Const(DT_DOUBLE).op(SimpleOp.I32_EQ).if_();
        c.localGet(1).arrayNewDefault(ts.f64ArrType).return_().end();
        c.localGet(0)
                .i32Const(DT_FLOAT16)
                .op(SimpleOp.I32_EQ)
                .localGet(0)
                .i32Const(DT_BFLOAT16)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_OR)
                .localGet(0)
                .i32Const(DT_SHORT)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_OR)
                .if_();
        c.localGet(1).arrayNewDefault(ts.i16ArrType).return_().end();
        c.localGet(0)
                .i32Const(DT_BYTE)
                .op(SimpleOp.I32_EQ)
                .localGet(0)
                .i32Const(DT_BOOL)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_OR)
                .if_();
        c.localGet(1).arrayNewDefault(ts.i8ArrType).return_().end();
        c.localGet(0).i32Const(DT_LONG).op(SimpleOp.I32_EQ).if_();
        c.localGet(1).arrayNewDefault(ts.i64ArrType).return_().end();
        c.localGet(1).arrayNewDefault(ts.i32ArrType);
    }

    private void emitReadF64(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        if (gpuRuntime != null) {
            c.localGet(0).localGet(1).call(gpuRuntime.ensureHostDataHelper()).localSet(1);
        }
        c.localGet(0).i32Const(DT_FLOAT).op(SimpleOp.I32_EQ).if_();
        c.localGet(1)
                .refCast(ts.f32ArrType)
                .localGet(2)
                .arrayGet(ts.f32ArrType)
                .op(SimpleOp.F64_PROMOTE_F32)
                .return_()
                .end();
        c.localGet(0).i32Const(DT_DOUBLE).op(SimpleOp.I32_EQ).if_();
        c.localGet(1).refCast(ts.f64ArrType).localGet(2).arrayGet(ts.f64ArrType).return_().end();
        c.localGet(0).i32Const(DT_FLOAT16).op(SimpleOp.I32_EQ).if_();
        c.localGet(1)
                .refCast(ts.i16ArrType)
                .localGet(2)
                .arrayGetS(ts.i16ArrType)
                .call(rt.fnF16ToF32)
                .op(SimpleOp.F64_PROMOTE_F32)
                .return_()
                .end();
        c.localGet(0).i32Const(DT_BFLOAT16).op(SimpleOp.I32_EQ).if_();
        c.localGet(1)
                .refCast(ts.i16ArrType)
                .localGet(2)
                .arrayGetS(ts.i16ArrType)
                .call(rt.fnBf16ToF32)
                .op(SimpleOp.F64_PROMOTE_F32)
                .return_()
                .end();
        c.localGet(0).i32Const(DT_BYTE).op(SimpleOp.I32_EQ).if_();
        c.localGet(1)
                .refCast(ts.i8ArrType)
                .localGet(2)
                .arrayGetS(ts.i8ArrType)
                .op(SimpleOp.F64_CONVERT_I32_S)
                .return_()
                .end();
        c.localGet(0).i32Const(DT_SHORT).op(SimpleOp.I32_EQ).if_();
        c.localGet(1)
                .refCast(ts.i16ArrType)
                .localGet(2)
                .arrayGetS(ts.i16ArrType)
                .op(SimpleOp.F64_CONVERT_I32_S)
                .return_()
                .end();
        c.localGet(0).i32Const(DT_LONG).op(SimpleOp.I32_EQ).if_();
        c.localGet(1)
                .refCast(ts.i64ArrType)
                .localGet(2)
                .arrayGet(ts.i64ArrType)
                .op(SimpleOp.F64_CONVERT_I64_S)
                .return_()
                .end();
        c.localGet(0).i32Const(DT_BOOL).op(SimpleOp.I32_EQ).if_();
        c.localGet(1)
                .refCast(ts.i8ArrType)
                .localGet(2)
                .arrayGetU(ts.i8ArrType)
                .i32Const(0)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.F64_CONVERT_I32_S)
                .return_()
                .end();
        c.localGet(1)
                .refCast(ts.i32ArrType)
                .localGet(2)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.F64_CONVERT_I32_S);
    }

    private void emitReadI64(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        if (gpuRuntime != null) {
            c.localGet(0).localGet(1).call(gpuRuntime.ensureHostDataHelper()).localSet(1);
        }
        c.localGet(0).i32Const(DT_INT).op(SimpleOp.I32_EQ).if_();
        c.localGet(1)
                .refCast(ts.i32ArrType)
                .localGet(2)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .return_()
                .end();
        c.localGet(0).i32Const(DT_LONG).op(SimpleOp.I32_EQ).if_();
        c.localGet(1).refCast(ts.i64ArrType).localGet(2).arrayGet(ts.i64ArrType).return_().end();
        c.localGet(0).i32Const(DT_BYTE).op(SimpleOp.I32_EQ).if_();
        c.localGet(1)
                .refCast(ts.i8ArrType)
                .localGet(2)
                .arrayGetS(ts.i8ArrType)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .return_()
                .end();
        c.localGet(0).i32Const(DT_SHORT).op(SimpleOp.I32_EQ).if_();
        c.localGet(1)
                .refCast(ts.i16ArrType)
                .localGet(2)
                .arrayGetS(ts.i16ArrType)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .return_()
                .end();
        c.localGet(0).i32Const(DT_BOOL).op(SimpleOp.I32_EQ).if_();
        c.localGet(1)
                .refCast(ts.i8ArrType)
                .localGet(2)
                .arrayGetU(ts.i8ArrType)
                .i32Const(0)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .return_()
                .end();
        c.localGet(0).localGet(1).localGet(2).call(fnReadF64).op(SimpleOp.I64_TRUNC_SAT_F64_S);
    }

    private void emitReadBoxed(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        if (gpuRuntime != null) {
            c.localGet(0).localGet(1).call(gpuRuntime.ensureHostDataHelper()).localSet(1);
        }
        c.localGet(0).i32Const(DT_FLOAT).op(SimpleOp.I32_EQ).if_();
        c.localGet(1)
                .refCast(ts.f32ArrType)
                .localGet(2)
                .arrayGet(ts.f32ArrType)
                .call(rt.fnBoxFloat)
                .return_()
                .end();
        c.localGet(0).i32Const(DT_DOUBLE).op(SimpleOp.I32_EQ).if_();
        c.localGet(1)
                .refCast(ts.f64ArrType)
                .localGet(2)
                .arrayGet(ts.f64ArrType)
                .call(rt.fnBoxDouble)
                .return_()
                .end();
        c.localGet(0).i32Const(DT_FLOAT16).op(SimpleOp.I32_EQ).if_();
        c.localGet(1)
                .refCast(ts.i16ArrType)
                .localGet(2)
                .arrayGetS(ts.i16ArrType)
                .call(rt.fnBoxFloat16)
                .return_()
                .end();
        c.localGet(0).i32Const(DT_BFLOAT16).op(SimpleOp.I32_EQ).if_();
        c.localGet(1)
                .refCast(ts.i16ArrType)
                .localGet(2)
                .arrayGetS(ts.i16ArrType)
                .call(rt.fnBoxBFloat16)
                .return_()
                .end();
        c.localGet(0).i32Const(DT_BYTE).op(SimpleOp.I32_EQ).if_();
        c.localGet(1)
                .refCast(ts.i8ArrType)
                .localGet(2)
                .arrayGetS(ts.i8ArrType)
                .call(rt.fnBoxByte)
                .return_()
                .end();
        c.localGet(0).i32Const(DT_SHORT).op(SimpleOp.I32_EQ).if_();
        c.localGet(1)
                .refCast(ts.i16ArrType)
                .localGet(2)
                .arrayGetS(ts.i16ArrType)
                .call(rt.fnBoxShort)
                .return_()
                .end();
        c.localGet(0).i32Const(DT_LONG).op(SimpleOp.I32_EQ).if_();
        c.localGet(1)
                .refCast(ts.i64ArrType)
                .localGet(2)
                .arrayGet(ts.i64ArrType)
                .call(rt.fnBoxLong)
                .return_()
                .end();
        c.localGet(0).i32Const(DT_BOOL).op(SimpleOp.I32_EQ).if_();
        c.localGet(1)
                .refCast(ts.i8ArrType)
                .localGet(2)
                .arrayGetU(ts.i8ArrType)
                .i32Const(0)
                .op(SimpleOp.I32_NE)
                .call(rt.fnBoxBool)
                .return_()
                .end();
        c.localGet(1).refCast(ts.i32ArrType).localGet(2).arrayGet(ts.i32ArrType).call(rt.fnBoxInt);
    }

    private void emitWriteF64(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        c.localGet(0).i32Const(DT_FLOAT).op(SimpleOp.I32_EQ).if_();
        c.localGet(1)
                .refCast(ts.f32ArrType)
                .localGet(2)
                .localGet(3)
                .op(SimpleOp.F32_DEMOTE_F64)
                .arraySet(ts.f32ArrType)
                .return_()
                .end();
        c.localGet(0).i32Const(DT_DOUBLE).op(SimpleOp.I32_EQ).if_();
        c.localGet(1)
                .refCast(ts.f64ArrType)
                .localGet(2)
                .localGet(3)
                .arraySet(ts.f64ArrType)
                .return_()
                .end();
        c.localGet(0).i32Const(DT_FLOAT16).op(SimpleOp.I32_EQ).if_();
        c.localGet(1)
                .refCast(ts.i16ArrType)
                .localGet(2)
                .localGet(3)
                .call(rt.fnF64ToF16)
                .arraySet(ts.i16ArrType)
                .return_()
                .end();
        c.localGet(0).i32Const(DT_BFLOAT16).op(SimpleOp.I32_EQ).if_();
        c.localGet(1)
                .refCast(ts.i16ArrType)
                .localGet(2)
                .localGet(3)
                .call(rt.fnF64ToBf16)
                .arraySet(ts.i16ArrType)
                .return_()
                .end();
        c.localGet(0).i32Const(DT_BYTE).op(SimpleOp.I32_EQ).if_();
        c.localGet(1)
                .refCast(ts.i8ArrType)
                .localGet(2)
                .localGet(3)
                .op(SimpleOp.I32_TRUNC_SAT_F64_S)
                .arraySet(ts.i8ArrType)
                .return_()
                .end();
        c.localGet(0).i32Const(DT_SHORT).op(SimpleOp.I32_EQ).if_();
        c.localGet(1)
                .refCast(ts.i16ArrType)
                .localGet(2)
                .localGet(3)
                .op(SimpleOp.I32_TRUNC_SAT_F64_S)
                .arraySet(ts.i16ArrType)
                .return_()
                .end();
        c.localGet(0).i32Const(DT_LONG).op(SimpleOp.I32_EQ).if_();
        c.localGet(1)
                .refCast(ts.i64ArrType)
                .localGet(2)
                .localGet(3)
                .op(SimpleOp.I64_TRUNC_SAT_F64_S)
                .arraySet(ts.i64ArrType)
                .return_()
                .end();
        c.localGet(0).i32Const(DT_BOOL).op(SimpleOp.I32_EQ).if_();
        c.localGet(1)
                .refCast(ts.i8ArrType)
                .localGet(2)
                .localGet(3)
                .f64Const(0.0)
                .op(SimpleOp.F64_NE)
                .arraySet(ts.i8ArrType)
                .return_()
                .end();
        c.localGet(1)
                .refCast(ts.i32ArrType)
                .localGet(2)
                .localGet(3)
                .op(SimpleOp.I32_TRUNC_SAT_F64_S)
                .arraySet(ts.i32ArrType);
    }

    private void emitWriteI64(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        c.localGet(0).i32Const(DT_INT).op(SimpleOp.I32_EQ).if_();
        c.localGet(1)
                .refCast(ts.i32ArrType)
                .localGet(2)
                .localGet(3)
                .op(SimpleOp.I32_WRAP_I64)
                .arraySet(ts.i32ArrType)
                .return_()
                .end();
        c.localGet(0).i32Const(DT_LONG).op(SimpleOp.I32_EQ).if_();
        c.localGet(1)
                .refCast(ts.i64ArrType)
                .localGet(2)
                .localGet(3)
                .arraySet(ts.i64ArrType)
                .return_()
                .end();
        c.localGet(0).i32Const(DT_BYTE).op(SimpleOp.I32_EQ).if_();
        c.localGet(1)
                .refCast(ts.i8ArrType)
                .localGet(2)
                .localGet(3)
                .op(SimpleOp.I32_WRAP_I64)
                .arraySet(ts.i8ArrType)
                .return_()
                .end();
        c.localGet(0).i32Const(DT_SHORT).op(SimpleOp.I32_EQ).if_();
        c.localGet(1)
                .refCast(ts.i16ArrType)
                .localGet(2)
                .localGet(3)
                .op(SimpleOp.I32_WRAP_I64)
                .arraySet(ts.i16ArrType)
                .return_()
                .end();
        c.localGet(0).i32Const(DT_BOOL).op(SimpleOp.I32_EQ).if_();
        c.localGet(1)
                .refCast(ts.i8ArrType)
                .localGet(2)
                .localGet(3)
                .i64Const(0L)
                .op(SimpleOp.I64_NE)
                .arraySet(ts.i8ArrType)
                .return_()
                .end();
        c.localGet(0)
                .localGet(1)
                .localGet(2)
                .localGet(3)
                .op(SimpleOp.F64_CONVERT_I64_S)
                .call(fnWriteF64);
    }

    private void emitWriteBoxed(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        c.localGet(0).i32Const(DT_BOOL).op(SimpleOp.I32_EQ).if_();
        c.localGet(1)
                .refCast(ts.i8ArrType)
                .localGet(2)
                .localGet(3)
                .call(rt.fnTruth)
                .arraySet(ts.i8ArrType)
                .return_()
                .end();
        c.localGet(0)
                .i32Const(DT_LONG)
                .op(SimpleOp.I32_EQ)
                .localGet(0)
                .i32Const(DT_INT)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_OR)
                .localGet(0)
                .i32Const(DT_SHORT)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_OR)
                .localGet(0)
                .i32Const(DT_BYTE)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_OR)
                .if_();
        c.localGet(0)
                .localGet(1)
                .localGet(2)
                .localGet(3)
                .refAsNonNull()
                .call(rt.fnNumAsLong)
                .call(fnWriteI64)
                .return_()
                .end();
        c.localGet(0)
                .localGet(1)
                .localGet(2)
                .localGet(3)
                .refAsNonNull()
                .call(rt.fnNumAsDouble)
                .call(fnWriteF64);
    }

    private void emitContigStrides(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int rank = fn.addLocal("rank", WasmValType.I32, 1);
        int out = fn.addLocal("out", refI64Arr, 1);
        int s = fn.addLocal("s", WasmValType.I64, 1);
        int i = fn.addLocal("i", WasmValType.I32, 1);
        c.localGet(0).arrayLen().localTee(rank).arrayNewDefault(ts.i64ArrType).localSet(out);
        c.i64Const(1L).localSet(s);
        c.localGet(rank).i32Const(1).op(SimpleOp.I32_SUB).localSet(i);
        c.block().loop();
        c.localGet(i).i32Const(0).op(SimpleOp.I32_LT_S).brIf(1);
        c.localGet(out).localGet(i).localGet(s).arraySet(ts.i64ArrType);
        c.localGet(s)
                .localGet(0)
                .localGet(i)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .op(SimpleOp.I64_MUL)
                .localSet(s);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_SUB).localSet(i).br(0);
        c.end().end();
        c.localGet(out);
    }

    private void emitTotalSize(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int rank = fn.addLocal("rank", WasmValType.I32, 1);
        int total = fn.addLocal("total", WasmValType.I32, 1);
        int i = fn.addLocal("i", WasmValType.I32, 1);
        int d = fn.addLocal("d", WasmValType.I32, 1);
        c.localGet(0).arrayLen().localSet(rank);
        c.i32Const(1).localSet(total);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(rank).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(0).localGet(i).arrayGet(ts.i32ArrType).localTee(d);
        c.i32Const(0).op(SimpleOp.I32_LT_S).if_();
        emitThrow(c, "Negative tensor dimension");
        c.end();
        c.localGet(total).localGet(d).op(SimpleOp.I32_MUL).localSet(total);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(total);
    }

    private void emitFlatOffset(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int rank = fn.addLocal("rank", WasmValType.I32, 3);
        int acc = fn.addLocal("acc", WasmValType.I64, 3);
        int i = fn.addLocal("i", WasmValType.I32, 3);
        c.localGet(0).arrayLen().localSet(rank);
        c.localGet(2).localSet(acc);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(rank).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(acc)
                .localGet(0)
                .localGet(i)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .localGet(1)
                .localGet(i)
                .arrayGet(ts.i64ArrType)
                .op(SimpleOp.I64_MUL)
                .op(SimpleOp.I64_ADD)
                .localSet(acc);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(acc).op(SimpleOp.I32_WRAP_I64);
    }

    private void emitIncCoords(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int i = fn.addLocal("i", WasmValType.I32, 2);
        int v = fn.addLocal("v", WasmValType.I32, 2);
        c.localGet(0).arrayLen().i32Const(1).op(SimpleOp.I32_SUB).localSet(i);
        c.block().loop();
        c.localGet(i).i32Const(0).op(SimpleOp.I32_LT_S).brIf(1);
        c.localGet(0)
                .localGet(i)
                .arrayGet(ts.i32ArrType)
                .i32Const(1)
                .op(SimpleOp.I32_ADD)
                .localSet(v);
        c.localGet(v).localGet(1).localGet(i).arrayGet(ts.i32ArrType).op(SimpleOp.I32_LT_S).if_();
        c.localGet(0).localGet(i).localGet(v).arraySet(ts.i32ArrType).i32Const(1).return_().end();
        c.localGet(0).localGet(i).i32Const(0).arraySet(ts.i32ArrType);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_SUB).localSet(i).br(0);
        c.end().end();
        c.i32Const(0);
    }

    private void emitIsContig(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int sh = fn.addLocal("sh", refI32Arr, 1);
        int st = fn.addLocal("st", refI64Arr, 1);
        int expected = fn.addLocal("exp", WasmValType.I64, 1);
        int i = fn.addLocal("i", WasmValType.I32, 1);
        int d = fn.addLocal("d", WasmValType.I32, 1);
        c.localGet(0).structGet(ts.tensorType, 1).localSet(sh);
        c.localGet(0).structGet(ts.tensorType, 2).localSet(st);
        c.i64Const(1L).localSet(expected);
        c.localGet(sh).arrayLen().i32Const(1).op(SimpleOp.I32_SUB).localSet(i);
        c.block().loop();
        c.localGet(i).i32Const(0).op(SimpleOp.I32_LT_S).brIf(1);
        c.localGet(sh).localGet(i).arrayGet(ts.i32ArrType).localTee(d);
        c.i32Const(1).op(SimpleOp.I32_GT_S).if_();
        c.localGet(st)
                .localGet(i)
                .arrayGet(ts.i64ArrType)
                .localGet(expected)
                .op(SimpleOp.I64_NE)
                .if_();
        c.i32Const(0).return_().end();
        c.localGet(expected)
                .localGet(d)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .op(SimpleOp.I64_MUL)
                .localSet(expected);
        c.end();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_SUB).localSet(i).br(0);
        c.end().end();
        c.i32Const(1);
    }

    private void emitCloneI32Arr(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int n = fn.addLocal("n", WasmValType.I32, 1);
        int out = fn.addLocal("out", refI32Arr, 1);
        c.localGet(0).arrayLen().localTee(n).arrayNewDefault(ts.i32ArrType).localSet(out);
        c.localGet(out)
                .i32Const(0)
                .localGet(0)
                .i32Const(0)
                .localGet(n)
                .arrayCopy(ts.i32ArrType, ts.i32ArrType);
        c.localGet(out);
    }
}
