package org.babblelang.runtime.wasm;

import java.util.List;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmInstr;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;

/**
 * Generates unboxed, zero-allocation WasmGC structural array runtime helpers ({@code
 * arr_deep_equals}, {@code arr_deep_hash}, {@code arr_contains}, {@code arr_format}, and {@code
 * arr_slice}) on behalf of {@link WasmArrayOpsGen} ({@code BIP073-D1}, {@code BIP073-D2}).
 */
final class WasmArrayStructOpsGen {
    private static final PrimitiveKind[] ARRAY_KINDS = {
        PrimitiveKind.INT,
        PrimitiveKind.DOUBLE,
        PrimitiveKind.NONE,
        PrimitiveKind.BYTE,
        PrimitiveKind.LONG,
        PrimitiveKind.FLOAT16,
        PrimitiveKind.BFLOAT16,
        PrimitiveKind.FLOAT,
        PrimitiveKind.BOOL,
        PrimitiveKind.SHORT,
        PrimitiveKind.CHAR
    };

    private final WasmArrayOpsGen owner;
    private final WasmModule mod;
    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;

    WasmArrayStructOpsGen(
            WasmArrayOpsGen owner, WasmModule mod, WasmTypeSystem ts, WasmRuntimeGen rt) {
        this.owner = owner;
        this.mod = mod;
        this.ts = ts;
        this.rt = rt;
    }

    // ---------------------------------------------------------------- arr_deep_equals

    void emitArrayDeepEquals(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int len = fn.addLocal("len", WasmValType.I32, 2);
        int i = fn.addLocal("i", WasmValType.I32, 2);

        // Reference identity fast path
        c.localGet(0).localGet(1).refEq().if_().i32Const(1).return_().end();

        // Match JVM ErrorFormat.deepEquals: arrays must have the same runtime wrapper type
        // (int[] != long[] != Object[]), and elements compare unboxed without $Box* allocations.
        for (PrimitiveKind k : ARRAY_KINDS) {
            int wt = owner.wrapperTypeFor(k);
            int bt = owner.backingArrTypeFor(k);
            int aArr = fn.addLocal("a_" + k.name(), WasmValType.ref(bt), 2);
            int bArr = fn.addLocal("b_" + k.name(), WasmValType.ref(bt), 2);

            c.block(WasmValType.ref(ts.arrayBaseType))
                    .localGet(0)
                    .brOnCastFail(0, false, false, ts.arrayBaseType, wt)
                    .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                    .localTee(aArr)
                    .arrayLen()
                    .localSet(len);

            // b must have the same wrapper type; otherwise immediately return 0.
            c.block(WasmValType.ref(wt))
                    .localGet(1)
                    .brOnCast(0, false, false, ts.arrayBaseType, wt)
                    .drop()
                    .i32Const(0)
                    .return_()
                    .end()
                    .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                    .localTee(bArr)
                    .arrayLen()
                    .localGet(len)
                    .op(WasmInstr.SimpleOp.I32_NE)
                    .if_()
                    .i32Const(0)
                    .return_()
                    .end();

            c.i32Const(0).localSet(i);
            c.block().loop().localGet(i).localGet(len).op(WasmInstr.SimpleOp.I32_GE_S).brIf(1);
            emitUnboxedElemNotEqual(c, k, bt, aArr, bArr, i);
            c.if_()
                    .i32Const(0)
                    .return_()
                    .end()
                    .localGet(i)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .localSet(i)
                    .br(0)
                    .end()
                    .end();
            c.i32Const(1).return_().end().drop();
        }
        c.i32Const(0);
    }

    void emitArrayMismatch(
            org.babblelang.backend.wasm.WasmFuncEmitter fe,
            org.babblelang.ir.hir.HirExpr.Intrinsic in,
            org.babblelang.ir.hir.HirIntrinsic.ArrayOp op) {
        org.babblelang.backend.wasm.WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        PrimitiveKind k = op.elemKind();
        int wt = owner.wrapperTypeFor(k);
        int bt = owner.backingArrTypeFor(k);
        int aWrap = ctx.newLocal("$mmAWrap", WasmValType.ref(wt));
        int bWrap = ctx.newLocal("$mmBWrap", WasmValType.ref(wt));
        int aArr = ctx.newLocal("$mmAArr", WasmValType.ref(bt));
        int bArr = ctx.newLocal("$mmBArr", WasmValType.ref(bt));
        int aLen = ctx.newLocal("$mmALen", WasmValType.I32);
        int bLen = ctx.newLocal("$mmBLen", WasmValType.I32);
        int minLen = ctx.newLocal("$mmMin", WasmValType.I32);
        int i = ctx.newLocal("$mmI", WasmValType.I32);
        int res = ctx.newLocal("$mmRes", WasmValType.I32);

        fe.emitBoxed(in.receiver());
        c.refCast(wt).localSet(aWrap);
        fe.emitBoxed(in.args().get(0));
        c.refCast(wt).localSet(bWrap);

        c.i32Const(-1).localSet(res);
        c.localGet(aWrap).localGet(bWrap).refEq().op(WasmInstr.SimpleOp.I32_EQZ).if_();
        c.localGet(aWrap)
                .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                .refAsNonNull()
                .localTee(aArr)
                .arrayLen()
                .localSet(aLen);
        c.localGet(bWrap)
                .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                .refAsNonNull()
                .localTee(bArr)
                .arrayLen()
                .localSet(bLen);
        c.localGet(aLen)
                .localGet(bLen)
                .localGet(aLen)
                .localGet(bLen)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .select()
                .localSet(minLen);
        c.i32Const(0).localSet(i);
        c.block()
                .block()
                .loop()
                .localGet(i)
                .localGet(minLen)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .brIf(1);
        emitUnboxedElemNotEqual(c, k, bt, aArr, bArr, i);
        c.if_()
                .localGet(i)
                .localSet(res)
                .br(3)
                .end()
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(i)
                .br(0)
                .end()
                .end()
                .localGet(aLen)
                .localGet(bLen)
                .op(WasmInstr.SimpleOp.I32_NE)
                .if_()
                .localGet(minLen)
                .localSet(res)
                .end()
                .end();
        c.end();
        c.localGet(res);
        ctx.stackKind = PrimitiveKind.INT;
    }

    void emitUnboxedElemNotEqual(
            WasmCodeBuilder c, PrimitiveKind k, int bt, int aArr, int bArr, int i) {
        emitUnboxedElemNotEqualAt(c, k, bt, aArr, i, bArr, i);
    }

    void emitUnboxedElemNotEqualAt(
            WasmCodeBuilder c, PrimitiveKind k, int bt, int aArr, int aIdx, int bArr, int bIdx) {
        switch (k) {
            case BYTE, SHORT -> {
                c.localGet(aArr).localGet(aIdx).arrayGetS(bt);
                c.localGet(bArr).localGet(bIdx).arrayGetS(bt);
                c.op(WasmInstr.SimpleOp.I32_NE);
            }
            case BOOL, CHAR -> {
                c.localGet(aArr).localGet(aIdx).arrayGetU(bt);
                c.localGet(bArr).localGet(bIdx).arrayGetU(bt);
                c.op(WasmInstr.SimpleOp.I32_NE);
            }
            case INT -> {
                c.localGet(aArr).localGet(aIdx).arrayGet(bt);
                c.localGet(bArr).localGet(bIdx).arrayGet(bt);
                c.op(WasmInstr.SimpleOp.I32_NE);
            }
            case LONG -> {
                c.localGet(aArr).localGet(aIdx).arrayGet(bt);
                c.localGet(bArr).localGet(bIdx).arrayGet(bt);
                c.op(WasmInstr.SimpleOp.I64_NE);
            }
            case FLOAT16 -> {
                c.localGet(aArr)
                        .localGet(aIdx)
                        .arrayGetU(bt)
                        .call(rt.fnF16ToF32)
                        .op(WasmInstr.SimpleOp.F64_PROMOTE_F32);
                c.localGet(bArr)
                        .localGet(bIdx)
                        .arrayGetU(bt)
                        .call(rt.fnF16ToF32)
                        .op(WasmInstr.SimpleOp.F64_PROMOTE_F32);
                c.call(rt.fnF64Compare);
            }
            case BFLOAT16 -> {
                c.localGet(aArr)
                        .localGet(aIdx)
                        .arrayGetU(bt)
                        .call(rt.fnBf16ToF32)
                        .op(WasmInstr.SimpleOp.F64_PROMOTE_F32);
                c.localGet(bArr)
                        .localGet(bIdx)
                        .arrayGetU(bt)
                        .call(rt.fnBf16ToF32)
                        .op(WasmInstr.SimpleOp.F64_PROMOTE_F32);
                c.call(rt.fnF64Compare);
            }
            case FLOAT -> {
                // Match Double.compare / Float.compare: NaN == NaN, -0.0f != +0.0f
                c.localGet(aArr).localGet(aIdx).arrayGet(bt).op(WasmInstr.SimpleOp.F64_PROMOTE_F32);
                c.localGet(bArr).localGet(bIdx).arrayGet(bt).op(WasmInstr.SimpleOp.F64_PROMOTE_F32);
                c.call(rt.fnF64Compare);
            }
            case DOUBLE -> {
                c.localGet(aArr).localGet(aIdx).arrayGet(bt);
                c.localGet(bArr).localGet(bIdx).arrayGet(bt);
                c.call(rt.fnF64Compare);
            }
            case NONE -> {
                c.localGet(aArr).localGet(aIdx).arrayGet(bt);
                c.localGet(bArr).localGet(bIdx).arrayGet(bt);
                c.call(rt.fnEquals).op(WasmInstr.SimpleOp.I32_EQZ);
            }
        }
    }

    // ---------------------------------------------------------------- arr_deep_hash

    void emitArrayDeepHash(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int len = fn.addLocal("len", WasmValType.I32, 1);
        int i = fn.addLocal("i", WasmValType.I32, 1);
        int h = fn.addLocal("h", WasmValType.I32, 1);
        int tmpL = fn.addLocal("tmpL", WasmValType.I64, 1);
        int tmpD = fn.addLocal("tmpD", WasmValType.F64, 1);
        int tmpF = fn.addLocal("tmpF", WasmValType.F32, 1);

        // Primitive arrays hash as Java Arrays.hashCode (unboxed, zero allocation);
        // reference arrays hash each element via Babble's fnHashCode (BIP032 round 17).
        for (PrimitiveKind k : ARRAY_KINDS) {
            int wt = owner.wrapperTypeFor(k);
            int bt = owner.backingArrTypeFor(k);
            int arr = fn.addLocal("arr_" + k.name(), WasmValType.ref(bt), 1);

            c.block(WasmValType.ref(ts.arrayBaseType))
                    .localGet(0)
                    .brOnCastFail(0, false, false, ts.arrayBaseType, wt)
                    .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                    .localTee(arr)
                    .arrayLen()
                    .localSet(len);
            c.i32Const(1).localSet(h);
            c.i32Const(0).localSet(i);
            c.block()
                    .loop()
                    .localGet(i)
                    .localGet(len)
                    .op(WasmInstr.SimpleOp.I32_GE_S)
                    .brIf(1)
                    .localGet(h)
                    .i32Const(31)
                    .op(WasmInstr.SimpleOp.I32_MUL);
            emitUnboxedElemHash(c, k, bt, arr, i, tmpL, tmpD, tmpF);
            c.op(WasmInstr.SimpleOp.I32_ADD)
                    .localSet(h)
                    .localGet(i)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .localSet(i)
                    .br(0)
                    .end()
                    .end();
            c.localGet(h).return_().end().drop();
        }
        c.i32Const(1);
    }

    private void emitUnboxedElemHash(
            WasmCodeBuilder c,
            PrimitiveKind k,
            int bt,
            int arr,
            int i,
            int tmpL,
            int tmpD,
            int tmpF) {
        switch (k) {
            case BYTE, SHORT -> c.localGet(arr).localGet(i).arrayGetS(bt);
            case CHAR -> c.localGet(arr).localGet(i).arrayGetU(bt);
            case INT -> c.localGet(arr).localGet(i).arrayGet(bt);
            case BOOL ->
                    c.i32Const(1231)
                            .i32Const(1237)
                            .localGet(arr)
                            .localGet(i)
                            .arrayGetU(bt)
                            .select();
            case LONG ->
                    c.localGet(arr)
                            .localGet(i)
                            .arrayGet(bt)
                            .localTee(tmpL)
                            .localGet(tmpL)
                            .i64Const(32L)
                            .op(WasmInstr.SimpleOp.I64_SHR_U)
                            .op(WasmInstr.SimpleOp.I64_XOR)
                            .op(WasmInstr.SimpleOp.I32_WRAP_I64);
            case FLOAT16 ->
                    c.localGet(arr)
                            .localGet(i)
                            .arrayGetU(bt)
                            .call(rt.fnBoxFloat16)
                            .call(rt.fnHashCode);
            case BFLOAT16 ->
                    c.localGet(arr)
                            .localGet(i)
                            .arrayGetU(bt)
                            .call(rt.fnBoxBFloat16)
                            .call(rt.fnHashCode);
            case FLOAT ->
                    c.localGet(arr)
                            .localGet(i)
                            .arrayGet(bt)
                            .localTee(tmpF)
                            .op(WasmInstr.SimpleOp.I32_REINTERPRET_F32)
                            .i32Const(0x7fc00000)
                            .localGet(tmpF)
                            .localGet(tmpF)
                            .op(WasmInstr.SimpleOp.F32_EQ)
                            .select();
            case DOUBLE ->
                    c.localGet(arr)
                            .localGet(i)
                            .arrayGet(bt)
                            .localTee(tmpD)
                            .op(WasmInstr.SimpleOp.I64_REINTERPRET_F64)
                            .i64Const(0x7ff8000000000000L)
                            .localGet(tmpD)
                            .localGet(tmpD)
                            .op(WasmInstr.SimpleOp.F64_EQ)
                            .select()
                            .localTee(tmpL)
                            .localGet(tmpL)
                            .i64Const(32L)
                            .op(WasmInstr.SimpleOp.I64_SHR_U)
                            .op(WasmInstr.SimpleOp.I64_XOR)
                            .op(WasmInstr.SimpleOp.I32_WRAP_I64);
            case NONE -> c.localGet(arr).localGet(i).arrayGet(bt).call(rt.fnHashCode);
        }
    }

    // ---------------------------------------------------------------- arr_contains

    void emitArrayContains(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int len = fn.addLocal("len", WasmValType.I32, 2);
        int i = fn.addLocal("i", WasmValType.I32, 2);
        int rank = fn.addLocal("rank", WasmValType.I32, 2);
        int tgtI = fn.addLocal("tgtI", WasmValType.I32, 2);
        int tgtL = fn.addLocal("tgtL", WasmValType.I64, 2);
        int tgtD = fn.addLocal("tgtD", WasmValType.F64, 2);

        // Reference array: direct unboxed backing read + fnEquals
        {
            int arr = fn.addLocal("arr_REF", WasmValType.ref(ts.anyArrType), 2);
            c.block(WasmValType.ref(ts.arrayBaseType))
                    .localGet(0)
                    .brOnCastFail(0, false, false, ts.arrayBaseType, ts.refArrayType)
                    .structGet(ts.refArrayType, WasmTypeSystem.ARRAY_DATA_FIELD)
                    .localTee(arr)
                    .arrayLen()
                    .localSet(len);
            c.i32Const(0).localSet(i);
            c.block()
                    .loop()
                    .localGet(i)
                    .localGet(len)
                    .op(WasmInstr.SimpleOp.I32_GE_S)
                    .brIf(1)
                    .localGet(arr)
                    .localGet(i)
                    .arrayGet(ts.anyArrType)
                    .localGet(1)
                    .call(rt.fnEquals)
                    .if_()
                    .i32Const(1)
                    .return_()
                    .end()
                    .localGet(i)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .localSet(i)
                    .br(0)
                    .end()
                    .end();
            c.i32Const(0).return_().end().drop();
        }

        // Null can never match any primitive array element
        c.localGet(1).refIsNull().if_().i32Const(0).return_().end();

        // Bool and Char arrays: only equal same box type
        emitSimplePrimitiveContains(fn, c, PrimitiveKind.BOOL, ts.boxBoolType, len, i, tgtI);
        emitSimplePrimitiveContains(fn, c, PrimitiveKind.CHAR, ts.boxCharType, len, i, tgtI);

        // Numeric primitive arrays: extract target rank once (cross-type numeric equality matches
        // fnEquals: 1 == 1L == 1.0, NaN == NaN, -0.0 != +0.0)
        c.localGet(1).call(rt.fnNumRank).localTee(rank).i32Const(0).op(WasmInstr.SimpleOp.I32_LT_S);
        c.if_().i32Const(0).return_().end();

        for (PrimitiveKind k :
                new PrimitiveKind[] {
                    PrimitiveKind.INT, PrimitiveKind.BYTE, PrimitiveKind.SHORT, PrimitiveKind.LONG
                }) {
            int wt = owner.wrapperTypeFor(k);
            int bt = owner.backingArrTypeFor(k);
            int arr = fn.addLocal("arr_" + k.name(), WasmValType.ref(bt), 2);
            c.block(WasmValType.ref(ts.arrayBaseType))
                    .localGet(0)
                    .brOnCastFail(0, false, false, ts.arrayBaseType, wt)
                    .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                    .localTee(arr)
                    .arrayLen()
                    .localSet(len);
            c.localGet(rank).i32Const(3).op(WasmInstr.SimpleOp.I32_LE_S).if_();
            // Integral target -> compare in i64
            c.localGet(1).refAsNonNull().call(rt.fnNumAsLong).localSet(tgtL);
            c.i32Const(0).localSet(i);
            c.block().loop().localGet(i).localGet(len).op(WasmInstr.SimpleOp.I32_GE_S).brIf(1);
            emitLoadAsI64(c, k, bt, arr, i);
            c.localGet(tgtL)
                    .op(WasmInstr.SimpleOp.I64_EQ)
                    .if_()
                    .i32Const(1)
                    .return_()
                    .end()
                    .localGet(i)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .localSet(i)
                    .br(0)
                    .end()
                    .end();
            c.else_();
            // Floating-point target -> compare via fnF64Compare
            c.localGet(1).refAsNonNull().call(rt.fnNumAsDouble).localSet(tgtD);
            c.i32Const(0).localSet(i);
            c.block().loop().localGet(i).localGet(len).op(WasmInstr.SimpleOp.I32_GE_S).brIf(1);
            emitLoadAsF64(c, k, bt, arr, i);
            c.localGet(tgtD)
                    .call(rt.fnF64Compare)
                    .op(WasmInstr.SimpleOp.I32_EQZ)
                    .if_()
                    .i32Const(1)
                    .return_()
                    .end()
                    .localGet(i)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .localSet(i)
                    .br(0)
                    .end()
                    .end();
            c.end();
            c.i32Const(0).return_().end().drop();
        }

        // Float and Double arrays: compare against fnNumAsDouble(v) via fnF64Compare
        c.localGet(1).refAsNonNull().call(rt.fnNumAsDouble).localSet(tgtD);
        for (PrimitiveKind k :
                new PrimitiveKind[] {
                    PrimitiveKind.DOUBLE,
                    PrimitiveKind.FLOAT,
                    PrimitiveKind.FLOAT16,
                    PrimitiveKind.BFLOAT16
                }) {
            int wt = owner.wrapperTypeFor(k);
            int bt = owner.backingArrTypeFor(k);
            int arr = fn.addLocal("arr_" + k.name(), WasmValType.ref(bt), 2);
            c.block(WasmValType.ref(ts.arrayBaseType))
                    .localGet(0)
                    .brOnCastFail(0, false, false, ts.arrayBaseType, wt)
                    .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                    .localTee(arr)
                    .arrayLen()
                    .localSet(len);
            c.i32Const(0).localSet(i);
            c.block().loop().localGet(i).localGet(len).op(WasmInstr.SimpleOp.I32_GE_S).brIf(1);
            emitLoadAsF64(c, k, bt, arr, i);
            c.localGet(tgtD)
                    .call(rt.fnF64Compare)
                    .op(WasmInstr.SimpleOp.I32_EQZ)
                    .if_()
                    .i32Const(1)
                    .return_()
                    .end()
                    .localGet(i)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .localSet(i)
                    .br(0)
                    .end()
                    .end();
            c.i32Const(0).return_().end().drop();
        }
        c.i32Const(0);
    }

    private void emitSimplePrimitiveContains(
            WasmModule.FuncDef fn,
            WasmCodeBuilder c,
            PrimitiveKind k,
            int boxType,
            int len,
            int i,
            int tgtI) {
        int wt = owner.wrapperTypeFor(k);
        int bt = owner.backingArrTypeFor(k);
        int arr = fn.addLocal("arr_" + k.name(), WasmValType.ref(bt), 2);
        c.block(WasmValType.ref(ts.arrayBaseType))
                .localGet(0)
                .brOnCastFail(0, false, false, ts.arrayBaseType, wt)
                .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                .localTee(arr)
                .arrayLen()
                .localSet(len);
        c.block(WasmValType.ref(boxType))
                .localGet(1)
                .brOnCast(0, true, false, ts.anyType, boxType)
                .drop()
                .i32Const(0)
                .return_()
                .end()
                .structGet(boxType, 0)
                .localSet(tgtI);
        c.i32Const(0).localSet(i);
        c.block()
                .loop()
                .localGet(i)
                .localGet(len)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .brIf(1)
                .localGet(arr)
                .localGet(i)
                .arrayGetU(bt)
                .localGet(tgtI)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .i32Const(1)
                .return_()
                .end()
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(i)
                .br(0)
                .end()
                .end();
        c.i32Const(0).return_().end().drop();
    }

    private static void emitLoadAsI64(WasmCodeBuilder c, PrimitiveKind k, int bt, int arr, int i) {
        switch (k) {
            case BYTE, SHORT ->
                    c.localGet(arr)
                            .localGet(i)
                            .arrayGetS(bt)
                            .op(WasmInstr.SimpleOp.I64_EXTEND_I32_S);
            case INT ->
                    c.localGet(arr)
                            .localGet(i)
                            .arrayGet(bt)
                            .op(WasmInstr.SimpleOp.I64_EXTEND_I32_S);
            case LONG -> c.localGet(arr).localGet(i).arrayGet(bt);
            default -> throw new IllegalStateException("Unexpected integral kind: " + k);
        }
    }

    private void emitLoadAsF64(WasmCodeBuilder c, PrimitiveKind k, int bt, int arr, int i) {
        switch (k) {
            case BYTE, SHORT ->
                    c.localGet(arr)
                            .localGet(i)
                            .arrayGetS(bt)
                            .op(WasmInstr.SimpleOp.F64_CONVERT_I32_S);
            case INT ->
                    c.localGet(arr)
                            .localGet(i)
                            .arrayGet(bt)
                            .op(WasmInstr.SimpleOp.F64_CONVERT_I32_S);
            case LONG ->
                    c.localGet(arr)
                            .localGet(i)
                            .arrayGet(bt)
                            .op(WasmInstr.SimpleOp.F64_CONVERT_I64_S);
            case FLOAT16 ->
                    c.localGet(arr)
                            .localGet(i)
                            .arrayGetU(bt)
                            .call(rt.fnF16ToF32)
                            .op(WasmInstr.SimpleOp.F64_PROMOTE_F32);
            case BFLOAT16 ->
                    c.localGet(arr)
                            .localGet(i)
                            .arrayGetU(bt)
                            .call(rt.fnBf16ToF32)
                            .op(WasmInstr.SimpleOp.F64_PROMOTE_F32);
            case FLOAT ->
                    c.localGet(arr).localGet(i).arrayGet(bt).op(WasmInstr.SimpleOp.F64_PROMOTE_F32);
            case DOUBLE -> c.localGet(arr).localGet(i).arrayGet(bt);
            default -> throw new IllegalStateException("Unexpected numeric kind: " + k);
        }
    }

    // ---------------------------------------------------------------- arr_format (2-pass linear)

    void emitArrayFormat(WasmModule.FuncDef fn) {
        int gStack =
                mod.addGlobal(
                        "G_ARR_FMT_STACK",
                        WasmValType.refNull(ts.anyArrType),
                        true,
                        ts.defaultConstExpr(WasmValType.refNull(ts.anyArrType)));
        int gDepth =
                mod.addGlobal(
                        "G_ARR_FMT_DEPTH",
                        WasmValType.I32,
                        true,
                        List.of(new WasmInstr.I32Const(0)));

        WasmCodeBuilder c = fn.code();
        int len = fn.addLocal("len", WasmValType.I32, 1);
        int i = fn.addLocal("i", WasmValType.I32, 1);
        int totalLen = fn.addLocal("totalLen", WasmValType.I32, 1);
        int parts = fn.addLocal("parts", WasmValType.refNull(ts.anyArrType), 1);
        int s = fn.addLocal("s", WasmValType.refNull(ts.stringType), 1);
        int out = fn.addLocal("out", WasmValType.ref(ts.charArrType), 1);
        int pos = fn.addLocal("pos", WasmValType.I32, 1);
        int plen = fn.addLocal("plen", WasmValType.I32, 1);
        int depth = fn.addLocal("depth", WasmValType.I32, 1);
        int stack = fn.addLocal("stack", WasmValType.refNull(ts.anyArrType), 1);
        int exn = fn.addLocal("exn", WasmValType.EXNREF, 1);

        // Outer block: each array arm fills (parts, len, totalLen) and breaks here for pass 2.
        c.block();

        // $RefArray arm (only array type that can contain cycles or throwing toString())
        {
            int arr = fn.addLocal("arr_REF", WasmValType.ref(ts.anyArrType), 1);
            c.block(WasmValType.ref(ts.arrayBaseType))
                    .localGet(0)
                    .brOnCastFail(0, false, false, ts.arrayBaseType, ts.refArrayType)
                    .structGet(ts.refArrayType, WasmTypeSystem.ARRAY_DATA_FIELD)
                    .localTee(arr)
                    .arrayLen()
                    .localSet(len);

            // Empty ref array fast return (no cycle possible)
            c.localGet(len).op(WasmInstr.SimpleOp.I32_EQZ).if_();
            rt.emitStringLit(c, "[]");
            c.return_().end();

            // Lazy-init visited stack (capacity 64)
            c.globalGet(gStack)
                    .refIsNull()
                    .if_()
                    .i32Const(64)
                    .arrayNewDefault(ts.anyArrType)
                    .globalSet(gStack)
                    .end();
            c.globalGet(gStack).localSet(stack);
            c.globalGet(gDepth).localSet(depth);

            // Cycle check: if self is already in stack[0..depth), return "[...]"
            c.i32Const(0).localSet(i);
            c.block()
                    .loop()
                    .localGet(i)
                    .localGet(depth)
                    .op(WasmInstr.SimpleOp.I32_GE_S)
                    .brIf(1)
                    .localGet(stack)
                    .refAsNonNull()
                    .localGet(i)
                    .arrayGet(ts.anyArrType)
                    .localGet(0)
                    .refEq()
                    .if_();
            rt.emitStringLit(c, "[...]");
            c.return_()
                    .end()
                    .localGet(i)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .localSet(i)
                    .br(0)
                    .end()
                    .end();

            // Push self onto visited stack
            c.localGet(depth)
                    .i32Const(64)
                    .op(WasmInstr.SimpleOp.I32_LT_S)
                    .if_()
                    .localGet(stack)
                    .refAsNonNull()
                    .localGet(depth)
                    .localGet(0)
                    .arraySet(ts.anyArrType)
                    .localGet(depth)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .globalSet(gDepth)
                    .end();

            // Guard pass 1 with try_table so throwing toString() restores G_ARR_FMT_DEPTH
            c.block(); // done
            c.block(WasmValType.EXNREF); // catch_exn
            c.tryTable(List.of(WasmInstr.CatchClause.catchAllRef(0)));
            c.localGet(len).arrayNewDefault(ts.anyArrType).localSet(parts);
            // totalLen = 2 + (len - 1) * 2 = len * 2
            c.localGet(len).i32Const(1).op(WasmInstr.SimpleOp.I32_SHL).localSet(totalLen);
            c.i32Const(0).localSet(i);
            c.block()
                    .loop()
                    .localGet(i)
                    .localGet(len)
                    .op(WasmInstr.SimpleOp.I32_GE_S)
                    .brIf(1)
                    .localGet(arr)
                    .localGet(i)
                    .arrayGet(ts.anyArrType)
                    .call(rt.fnFormat)
                    .localTee(s)
                    .structGet(ts.stringType, 0)
                    .arrayLen()
                    .localGet(totalLen)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .localSet(totalLen)
                    .localGet(parts)
                    .refAsNonNull()
                    .localGet(i)
                    .localGet(s)
                    .arraySet(ts.anyArrType)
                    .localGet(i)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .localSet(i)
                    .br(0)
                    .end()
                    .end();
            c.end(); // end try_table
            c.br(1); // normal completion -> done
            c.end(); // end catch_exn
            c.localSet(exn);
            c.localGet(depth)
                    .i32Const(64)
                    .op(WasmInstr.SimpleOp.I32_LT_S)
                    .if_()
                    .localGet(stack)
                    .refAsNonNull()
                    .localGet(depth)
                    .refNull(ts.anyType)
                    .arraySet(ts.anyArrType)
                    .end();
            c.localGet(depth).globalSet(gDepth);
            c.localGet(exn).refAsNonNull().throwRef();
            c.end(); // end done

            // Pop visited stack and clear slot
            c.localGet(depth)
                    .i32Const(64)
                    .op(WasmInstr.SimpleOp.I32_LT_S)
                    .if_()
                    .localGet(stack)
                    .refAsNonNull()
                    .localGet(depth)
                    .refNull(ts.anyType)
                    .arraySet(ts.anyArrType)
                    .end();
            c.localGet(depth).globalSet(gDepth);
            c.br(1); // break to pass 2 assembly
            c.end().drop();
        }

        // Primitive arrays: unboxed pass 1 with zero $Box* allocations and no visited stack
        for (PrimitiveKind k : ARRAY_KINDS) {
            if (k == PrimitiveKind.NONE) {
                continue;
            }
            int wt = owner.wrapperTypeFor(k);
            int bt = owner.backingArrTypeFor(k);
            int arr = fn.addLocal("arr_" + k.name(), WasmValType.ref(bt), 1);

            c.block(WasmValType.ref(ts.arrayBaseType))
                    .localGet(0)
                    .brOnCastFail(0, false, false, ts.arrayBaseType, wt)
                    .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                    .localTee(arr)
                    .arrayLen()
                    .localSet(len);

            c.localGet(len).op(WasmInstr.SimpleOp.I32_EQZ).if_();
            rt.emitStringLit(c, "[]");
            c.return_().end();

            c.localGet(len).arrayNewDefault(ts.anyArrType).localSet(parts);
            c.localGet(len).i32Const(1).op(WasmInstr.SimpleOp.I32_SHL).localSet(totalLen);
            c.i32Const(0).localSet(i);
            c.block().loop().localGet(i).localGet(len).op(WasmInstr.SimpleOp.I32_GE_S).brIf(1);
            emitFormatPrimitiveElem(c, k, bt, arr, i);
            c.localTee(s)
                    .structGet(ts.stringType, 0)
                    .arrayLen()
                    .localGet(totalLen)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .localSet(totalLen)
                    .localGet(parts)
                    .refAsNonNull()
                    .localGet(i)
                    .localGet(s)
                    .arraySet(ts.anyArrType)
                    .localGet(i)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .localSet(i)
                    .br(0)
                    .end()
                    .end();
            c.br(1); // break to pass 2 assembly
            c.end().drop();
        }

        // Unreachable fallback
        rt.emitStringLit(c, "[]");
        c.return_();

        c.end(); // end outer dispatch block -> Pass 2 exact-size assembly

        c.localGet(totalLen).arrayNewDefault(ts.charArrType).localSet(out);
        c.localGet(out).i32Const(0).i32Const('[').arraySet(ts.charArrType);
        c.i32Const(1).localSet(pos);
        c.i32Const(0).localSet(i);
        c.block()
                .loop()
                .localGet(i)
                .localGet(len)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .brIf(1)
                .localGet(i)
                .if_()
                .localGet(out)
                .localGet(pos)
                .i32Const(',')
                .arraySet(ts.charArrType)
                .localGet(out)
                .localGet(pos)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .i32Const(' ')
                .arraySet(ts.charArrType)
                .localGet(pos)
                .i32Const(2)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(pos)
                .end()
                .localGet(parts)
                .refAsNonNull()
                .localGet(i)
                .arrayGet(ts.anyArrType)
                .refCast(ts.stringType)
                .localTee(s)
                .structGet(ts.stringType, 0)
                .arrayLen()
                .localSet(plen)
                .localGet(out)
                .localGet(pos)
                .localGet(s)
                .refAsNonNull()
                .structGet(ts.stringType, 0)
                .i32Const(0)
                .localGet(plen)
                .arrayCopy(ts.charArrType, ts.charArrType)
                .localGet(pos)
                .localGet(plen)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(pos)
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(i)
                .br(0)
                .end()
                .end();
        c.localGet(out).localGet(pos).i32Const(']').arraySet(ts.charArrType);
        c.localGet(out).i32Const(0).i32Const(0).structNew(ts.stringType);
    }

    private void emitFormatPrimitiveElem(
            WasmCodeBuilder c, PrimitiveKind k, int bt, int arr, int i) {
        switch (k) {
            case BYTE, SHORT -> c.localGet(arr).localGet(i).arrayGetS(bt).call(rt.fnIntToStr);
            case INT -> c.localGet(arr).localGet(i).arrayGet(bt).call(rt.fnIntToStr);
            case LONG -> c.localGet(arr).localGet(i).arrayGet(bt).call(rt.fnLongToStr);
            case FLOAT16 ->
                    c.localGet(arr)
                            .localGet(i)
                            .arrayGetU(bt)
                            .call(rt.fnF16ToF32)
                            .call(rt.fnFloatToStr);
            case BFLOAT16 ->
                    c.localGet(arr)
                            .localGet(i)
                            .arrayGetU(bt)
                            .call(rt.fnBf16ToF32)
                            .call(rt.fnFloatToStr);
            case FLOAT -> c.localGet(arr).localGet(i).arrayGet(bt).call(rt.fnFloatToStr);
            case DOUBLE -> c.localGet(arr).localGet(i).arrayGet(bt).call(rt.fnDoubleToStr);
            case BOOL -> {
                c.localGet(arr).localGet(i).arrayGetU(bt).if_(WasmValType.ref(ts.stringType));
                rt.emitStringLit(c, "true");
                c.else_();
                rt.emitStringLit(c, "false");
                c.end();
            }
            case CHAR ->
                    c.localGet(arr)
                            .localGet(i)
                            .arrayGetU(bt)
                            .arrayNewFixed(ts.charArrType, 1)
                            .i32Const(0)
                            .i32Const(0)
                            .structNew(ts.stringType);
            default -> throw new IllegalStateException("Unexpected primitive kind: " + k);
        }
    }

    // ---------------------------------------------------------------- arr_slice

    void emitArraySlice(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int len = fn.addLocal("len", WasmValType.I32, 2);
        int n = fn.addLocal("n", WasmValType.I32, 2);
        for (PrimitiveKind k : ARRAY_KINDS) {
            int wt = owner.wrapperTypeFor(k);
            int bt = owner.backingArrTypeFor(k);
            int src = fn.addLocal("src_" + k.name(), WasmValType.ref(bt), 2);
            int dst = fn.addLocal("dst_" + k.name(), WasmValType.ref(bt), 2);
            c.block(WasmValType.ref(ts.arrayBaseType))
                    .localGet(0)
                    .brOnCastFail(0, false, false, ts.arrayBaseType, wt)
                    .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                    .localTee(src)
                    .arrayLen()
                    .localTee(len)
                    .localGet(1)
                    .op(WasmInstr.SimpleOp.I32_SUB)
                    .localTee(n)
                    .i32Const(0)
                    .op(WasmInstr.SimpleOp.I32_LT_S)
                    .if_()
                    .i32Const(0)
                    .localSet(n)
                    .end()
                    .localGet(n)
                    .arrayNewDefault(bt)
                    .localTee(dst)
                    .drop()
                    .localGet(n)
                    .if_()
                    .localGet(dst)
                    .i32Const(0)
                    .localGet(src)
                    .localGet(1)
                    .localGet(n)
                    .arrayCopy(bt, bt)
                    .end()
                    .localGet(0)
                    .structGet(ts.arrayBaseType, 0)
                    .i32Const(0)
                    .localGet(dst)
                    .structNew(wt)
                    .return_()
                    .end()
                    .drop();
        }
        c.localGet(0);
    }
}
