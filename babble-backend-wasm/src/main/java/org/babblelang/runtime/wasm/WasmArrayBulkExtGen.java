package org.babblelang.runtime.wasm;

import java.util.List;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmFuncEmitter;
import org.babblelang.backend.wasm.WasmInstr.SimpleOp;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirIntrinsic;

/**
 * WebAssembly 3.0 WasmGC lowering for {@code BIP077-D6} explicit array bulk ops ({@code FILL_ALL},
 * {@code FILL_RANGE}, {@code COPY_OF}, {@code COPY_OF_STRICT}, {@code COPY_TO}) and direct LE/BE
 * {@code byte[]} binary reads/writes.
 */
final class WasmArrayBulkExtGen {
    private final WasmArrayOpsGen owner;
    private final WasmBulkArrayOpsGen leOps;
    private final WasmModule mod;
    private final WasmTypeSystem ts;

    private int fnGetU16BE = -1;
    private int fnGetI32BE = -1;
    private int fnGetI64BE = -1;
    private int fnSetI16BE = -1;
    private int fnSetI32BE = -1;
    private int fnSetI64BE = -1;

    WasmArrayBulkExtGen(
            WasmArrayOpsGen owner, WasmBulkArrayOpsGen leOps, WasmModule mod, WasmTypeSystem ts) {
        this.owner = owner;
        this.leOps = leOps;
        this.mod = mod;
        this.ts = ts;
    }

    void emitExtOp(WasmFuncEmitter fe, HirExpr.Intrinsic in, HirIntrinsic.ArrayOp op) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int line = in.meta().line();
        PrimitiveKind ek = op.elemKind();
        int wrapType = owner.wrapperTypeFor(ek);
        int backingType = owner.backingArrTypeFor(ek);

        switch (op.kind()) {
            case FILL_ALL -> {
                int wrap = ctx.newLocal("$faWrap", WasmValType.ref(wrapType));
                int arr = ctx.newLocal("$faArr", WasmValType.ref(backingType));
                int val = ctx.newLocal("$faVal", ts.valTypeFor(ek));
                int len = ctx.newLocal("$faLen", WasmValType.I32);
                fe.emitBoxed(in.receiver());
                c.refCast(wrapType)
                        .localTee(wrap)
                        .structGet(wrapType, WasmTypeSystem.ARRAY_DATA_FIELD)
                        .refAsNonNull()
                        .localTee(arr)
                        .arrayLen()
                        .localSet(len);
                fe.emitAs(in.args().get(0), ek);
                c.localSet(val);
                c.localGet(len).i32Const(0).op(SimpleOp.I32_GT_S).if_();
                if (ek == PrimitiveKind.NONE) {
                    c.localGet(wrap).localGet(val).i32Const(line).call(owner.fnCheckRefStore);
                }
                c.localGet(arr).i32Const(0).localGet(val).localGet(len).arrayFill(backingType);
                c.end();
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case FILL_RANGE -> {
                int wrap = ctx.newLocal("$frWrap", WasmValType.ref(wrapType));
                int arr = ctx.newLocal("$frArr", WasmValType.ref(backingType));
                int start = ctx.newLocal("$frStart", WasmValType.I32);
                int end = ctx.newLocal("$frEnd", WasmValType.I32);
                int val = ctx.newLocal("$frVal", ts.valTypeFor(ek));
                int len = ctx.newLocal("$frLen", WasmValType.I32);
                fe.emitBoxed(in.receiver());
                c.refCast(wrapType)
                        .localTee(wrap)
                        .structGet(wrapType, WasmTypeSystem.ARRAY_DATA_FIELD)
                        .refAsNonNull()
                        .localTee(arr)
                        .arrayLen()
                        .localSet(len);
                fe.emitAs(in.args().get(0), PrimitiveKind.INT);
                c.localSet(start);
                fe.emitAs(in.args().get(1), PrimitiveKind.INT);
                c.localSet(end);
                fe.emitAs(in.args().get(2), ek);
                c.localSet(val);
                // Range check: start < 0 || end < start || end > len
                c.localGet(start)
                        .i32Const(0)
                        .op(SimpleOp.I32_LT_S)
                        .localGet(end)
                        .localGet(start)
                        .op(SimpleOp.I32_LT_S)
                        .op(SimpleOp.I32_OR)
                        .localGet(end)
                        .localGet(len)
                        .op(SimpleOp.I32_GT_S)
                        .op(SimpleOp.I32_OR)
                        .if_();
                emitRangeOobThrow(c, line);
                c.end();
                c.localGet(end).localGet(start).op(SimpleOp.I32_GT_S).if_();
                if (ek == PrimitiveKind.NONE) {
                    c.localGet(wrap).localGet(val).i32Const(line).call(owner.fnCheckRefStore);
                }
                c.localGet(arr)
                        .localGet(start)
                        .localGet(val)
                        .localGet(end)
                        .localGet(start)
                        .op(SimpleOp.I32_SUB)
                        .arrayFill(backingType);
                c.end();
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case COPY_OF, COPY_OF_STRICT -> {
                boolean strict =
                        op.kind()
                                == org.babblelang.analysis.model.LoweringTargets.ArrayOpKind
                                        .COPY_OF_STRICT;
                int srcWrap = ctx.newLocal("$coWrap", WasmValType.ref(wrapType));
                int srcArr = ctx.newLocal("$coSrc", WasmValType.ref(backingType));
                int srcLen = ctx.newLocal("$coSrcLen", WasmValType.I32);
                int newLen = ctx.newLocal("$coNewLen", WasmValType.I32);
                int dstArr = ctx.newLocal("$coDst", WasmValType.ref(backingType));
                int copyLen = ctx.newLocal("$coCopyLen", WasmValType.I32);
                fe.emitBoxed(in.receiver());
                c.refCast(wrapType)
                        .localTee(srcWrap)
                        .structGet(wrapType, WasmTypeSystem.ARRAY_DATA_FIELD)
                        .refAsNonNull()
                        .localTee(srcArr)
                        .arrayLen()
                        .localSet(srcLen);
                fe.emitAs(in.args().get(0), PrimitiveKind.INT);
                c.i32Const(line).call(owner.fnCheckNegSize).localSet(newLen);
                if (strict) {
                    c.localGet(newLen).localGet(srcLen).op(SimpleOp.I32_GT_S).if_();
                    owner.rt.emitStringLit(
                            c,
                            "java.lang.IllegalArgumentException: Cannot grow non-defaultable array");
                    c.i32Const(line).call(owner.rt.fnThrowJavaRuntime).unreachable().end();
                }
                c.localGet(newLen).arrayNewDefault(backingType).localSet(dstArr);
                c.localGet(srcLen)
                        .localGet(newLen)
                        .localGet(srcLen)
                        .localGet(newLen)
                        .op(SimpleOp.I32_LT_S)
                        .select()
                        .localSet(copyLen);
                c.localGet(copyLen).i32Const(0).op(SimpleOp.I32_GT_S).if_();
                c.localGet(dstArr)
                        .i32Const(0)
                        .localGet(srcArr)
                        .i32Const(0)
                        .localGet(copyLen)
                        .arrayCopy(backingType, backingType);
                c.end();
                c.localGet(srcWrap)
                        .structGet(wrapType, 0)
                        .i32Const(0)
                        .localGet(dstArr)
                        .structNew(wrapType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case COPY_TO -> {
                int srcWrap = ctx.newLocal("$ctSrcWrap", WasmValType.ref(wrapType));
                int srcArr = ctx.newLocal("$ctSrc", WasmValType.ref(backingType));
                int dstWrap = ctx.newLocal("$ctDstWrap", WasmValType.ref(wrapType));
                int dstArr = ctx.newLocal("$ctDst", WasmValType.ref(backingType));
                int dstOff = ctx.newLocal("$ctDstOff", WasmValType.I32);
                int srcOff = ctx.newLocal("$ctSrcOff", WasmValType.I32);
                int len = ctx.newLocal("$ctLen", WasmValType.I32);
                int srcLen = ctx.newLocal("$ctSrcLen", WasmValType.I32);
                int dstLen = ctx.newLocal("$ctDstLen", WasmValType.I32);
                fe.emitBoxed(in.receiver());
                c.refCast(wrapType)
                        .localTee(srcWrap)
                        .structGet(wrapType, WasmTypeSystem.ARRAY_DATA_FIELD)
                        .refAsNonNull()
                        .localTee(srcArr)
                        .arrayLen()
                        .localSet(srcLen);
                fe.emitBoxed(in.args().get(0));
                c.refCast(wrapType)
                        .localTee(dstWrap)
                        .structGet(wrapType, WasmTypeSystem.ARRAY_DATA_FIELD)
                        .refAsNonNull()
                        .localTee(dstArr)
                        .arrayLen()
                        .localSet(dstLen);
                fe.emitAs(in.args().get(1), PrimitiveKind.INT);
                c.localSet(dstOff);
                fe.emitAs(in.args().get(2), PrimitiveKind.INT);
                c.localSet(srcOff);
                fe.emitAs(in.args().get(3), PrimitiveKind.INT);
                c.localSet(len);
                // Bounds: len < 0 || srcOff < 0 || dstOff < 0 || srcOff > srcLen - len || dstOff >
                // dstLen - len
                c.localGet(len)
                        .i32Const(0)
                        .op(SimpleOp.I32_LT_S)
                        .localGet(srcOff)
                        .i32Const(0)
                        .op(SimpleOp.I32_LT_S)
                        .op(SimpleOp.I32_OR)
                        .localGet(dstOff)
                        .i32Const(0)
                        .op(SimpleOp.I32_LT_S)
                        .op(SimpleOp.I32_OR)
                        .localGet(srcOff)
                        .localGet(srcLen)
                        .localGet(len)
                        .op(SimpleOp.I32_SUB)
                        .op(SimpleOp.I32_GT_S)
                        .op(SimpleOp.I32_OR)
                        .localGet(dstOff)
                        .localGet(dstLen)
                        .localGet(len)
                        .op(SimpleOp.I32_SUB)
                        .op(SimpleOp.I32_GT_S)
                        .op(SimpleOp.I32_OR)
                        .if_();
                emitRangeOobThrow(c, line);
                c.end();
                c.localGet(len).i32Const(0).op(SimpleOp.I32_GT_S).if_();
                if (ek == PrimitiveKind.NONE) {
                    c.localGet(srcWrap)
                            .structGet(ts.refArrayType, 0)
                            .localGet(dstWrap)
                            .structGet(ts.refArrayType, 0)
                            .call(owner.fnTdSubtype)
                            .if_();
                    c.localGet(dstArr)
                            .localGet(dstOff)
                            .localGet(srcArr)
                            .localGet(srcOff)
                            .localGet(len)
                            .arrayCopy(backingType, backingType);
                    c.else_();
                    int idx = ctx.newLocal("$ctI", WasmValType.I32);
                    int elem = ctx.newLocal("$ctElem", ts.anyRef());
                    c.i32Const(0).localSet(idx);
                    c.block().loop();
                    c.localGet(idx).localGet(len).op(SimpleOp.I32_GE_S).brIf(1);
                    c.localGet(srcArr)
                            .localGet(srcOff)
                            .localGet(idx)
                            .op(SimpleOp.I32_ADD)
                            .arrayGet(backingType)
                            .localTee(elem);
                    c.localGet(dstWrap).localGet(elem).i32Const(line).call(owner.fnCheckRefStore);
                    c.localGet(idx).i32Const(1).op(SimpleOp.I32_ADD).localSet(idx).br(0);
                    c.end().end();
                    c.localGet(dstArr)
                            .localGet(dstOff)
                            .localGet(srcArr)
                            .localGet(srcOff)
                            .localGet(len)
                            .arrayCopy(backingType, backingType);
                    c.end();
                } else {
                    c.localGet(dstArr)
                            .localGet(dstOff)
                            .localGet(srcArr)
                            .localGet(srcOff)
                            .localGet(len)
                            .arrayCopy(backingType, backingType);
                }
                c.end();
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case GET_U8 -> {
                int arr = ctx.newLocal("$u8Arr", WasmValType.ref(ts.i8ArrType));
                int off = ctx.newLocal("$u8Off", WasmValType.I32);
                fe.emitBoxed(in.receiver());
                c.refCast(ts.byteArrayType)
                        .structGet(ts.byteArrayType, WasmTypeSystem.ARRAY_DATA_FIELD)
                        .refAsNonNull()
                        .localSet(arr);
                fe.emitAs(in.args().get(0), PrimitiveKind.INT);
                c.localSet(off);
                if (!op.inBounds()) {
                    c.localGet(off)
                            .localGet(arr)
                            .arrayLen()
                            .i32Const(line)
                            .call(owner.fnCheckBounds);
                }
                c.localGet(arr).localGet(off).arrayGetU(ts.i8ArrType);
                ctx.stackKind = PrimitiveKind.INT;
            }
            case GET_I16_LE -> {
                emitByteBufAndOff(fe, in);
                c.i32Const(line).call(leOps.ensureGetU16LE()).op(SimpleOp.I32_EXTEND16_S);
                ctx.stackKind = PrimitiveKind.INT;
            }
            case GET_I16_BE -> {
                emitByteBufAndOff(fe, in);
                c.i32Const(line).call(ensureGetU16BE()).op(SimpleOp.I32_EXTEND16_S);
                ctx.stackKind = PrimitiveKind.INT;
            }
            case GET_U16_BE -> {
                emitByteBufAndOff(fe, in);
                c.i32Const(line).call(ensureGetU16BE());
                ctx.stackKind = PrimitiveKind.INT;
            }
            case GET_I32_BE -> {
                emitByteBufAndOff(fe, in);
                c.i32Const(line).call(ensureGetI32BE());
                ctx.stackKind = PrimitiveKind.INT;
            }
            case GET_I64_BE -> {
                emitByteBufAndOff(fe, in);
                c.i32Const(line).call(ensureGetI64BE());
                ctx.stackKind = PrimitiveKind.LONG;
            }
            case GET_F32_LE -> {
                emitByteBufAndOff(fe, in);
                c.i32Const(line).call(leOps.ensureGetI32LE()).op(SimpleOp.F32_REINTERPRET_I32);
                ctx.stackKind = PrimitiveKind.FLOAT;
            }
            case GET_F32_BE -> {
                emitByteBufAndOff(fe, in);
                c.i32Const(line).call(ensureGetI32BE()).op(SimpleOp.F32_REINTERPRET_I32);
                ctx.stackKind = PrimitiveKind.FLOAT;
            }
            case GET_F64_LE -> {
                emitByteBufAndOff(fe, in);
                c.i32Const(line).call(leOps.ensureGetI64LE()).op(SimpleOp.F64_REINTERPRET_I64);
                ctx.stackKind = PrimitiveKind.DOUBLE;
            }
            case GET_F64_BE -> {
                emitByteBufAndOff(fe, in);
                c.i32Const(line).call(ensureGetI64BE()).op(SimpleOp.F64_REINTERPRET_I64);
                ctx.stackKind = PrimitiveKind.DOUBLE;
            }
            case SET_I16_BE -> {
                emitByteBufAndOff(fe, in);
                fe.emitAs(in.args().get(1), PrimitiveKind.INT);
                c.i32Const(line).call(ensureSetI16BE());
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case SET_I32_BE -> {
                emitByteBufAndOff(fe, in);
                fe.emitAs(in.args().get(1), PrimitiveKind.INT);
                c.i32Const(line).call(ensureSetI32BE());
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case SET_I64_BE -> {
                emitByteBufAndOff(fe, in);
                fe.emitAs(in.args().get(1), PrimitiveKind.LONG);
                c.i32Const(line).call(ensureSetI64BE());
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case SET_F32_LE -> {
                emitByteBufAndOff(fe, in);
                fe.emitAs(in.args().get(1), PrimitiveKind.FLOAT);
                c.op(SimpleOp.I32_REINTERPRET_F32).i32Const(line).call(leOps.ensureSetI32LE());
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case SET_F32_BE -> {
                emitByteBufAndOff(fe, in);
                fe.emitAs(in.args().get(1), PrimitiveKind.FLOAT);
                c.op(SimpleOp.I32_REINTERPRET_F32).i32Const(line).call(ensureSetI32BE());
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case SET_F64_LE -> {
                emitByteBufAndOff(fe, in);
                fe.emitAs(in.args().get(1), PrimitiveKind.DOUBLE);
                c.op(SimpleOp.I64_REINTERPRET_F64).i32Const(line).call(leOps.ensureSetI64LE());
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case SET_F64_BE -> {
                emitByteBufAndOff(fe, in);
                fe.emitAs(in.args().get(1), PrimitiveKind.DOUBLE);
                c.op(SimpleOp.I64_REINTERPRET_F64).i32Const(line).call(ensureSetI64BE());
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            default -> throw new IllegalStateException("Unexpected ext array op: " + op.kind());
        }
    }

    private void emitRangeOobThrow(WasmCodeBuilder c, int line) {
        owner.rt.emitStringLit(c, "java.lang.ArrayIndexOutOfBoundsException: Range out of bounds");
        c.i32Const(line).call(owner.rt.fnThrowJavaRuntime).unreachable();
    }

    private void emitByteBufAndOff(WasmFuncEmitter fe, HirExpr.Intrinsic in) {
        WasmCodeBuilder c = fe.ctx().code;
        fe.emitBoxed(in.receiver());
        c.refCast(ts.byteArrayType)
                .structGet(ts.byteArrayType, WasmTypeSystem.ARRAY_DATA_FIELD)
                .refAsNonNull();
        fe.emitAs(in.args().get(0), PrimitiveKind.INT);
    }

    // ---------------------------------------------------------------- Big-endian byte[] helpers

    private int ensureGetU16BE() {
        if (fnGetU16BE >= 0) return fnGetU16BE;
        int i8Arr = ts.i8ArrType;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "arr_get_u16_be",
                        ts.internFuncType(
                                List.of(WasmValType.ref(i8Arr), WasmValType.I32, WasmValType.I32),
                                List.of(WasmValType.I32)),
                        List.of("buf", "off", "line"));
        fnGetU16BE = fn.funcIndex();
        int len = fn.addLocal("len", WasmValType.I32, 3);
        WasmCodeBuilder c = fn.code();
        c.localGet(0).arrayLen().localSet(len);
        c.localGet(1)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .localGet(1)
                .localGet(len)
                .i32Const(2)
                .op(SimpleOp.I32_SUB)
                .op(SimpleOp.I32_GT_S)
                .op(SimpleOp.I32_OR)
                .if_();
        c.localGet(1).localGet(len).localGet(2).call(owner.fnCheckBounds);
        c.localGet(1)
                .i32Const(1)
                .op(SimpleOp.I32_ADD)
                .localGet(len)
                .localGet(2)
                .call(owner.fnCheckBounds);
        c.end();
        c.localGet(0)
                .localGet(1)
                .arrayGetU(i8Arr)
                .i32Const(8)
                .op(SimpleOp.I32_SHL)
                .localGet(0)
                .localGet(1)
                .i32Const(1)
                .op(SimpleOp.I32_ADD)
                .arrayGetU(i8Arr)
                .op(SimpleOp.I32_OR);
        return fnGetU16BE;
    }

    private int ensureGetI32BE() {
        if (fnGetI32BE >= 0) return fnGetI32BE;
        int u16 = ensureGetU16BE();
        int i8Arr = ts.i8ArrType;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "arr_get_i32_be",
                        ts.internFuncType(
                                List.of(WasmValType.ref(i8Arr), WasmValType.I32, WasmValType.I32),
                                List.of(WasmValType.I32)),
                        List.of("buf", "off", "line"));
        fnGetI32BE = fn.funcIndex();
        WasmCodeBuilder c = fn.code();
        c.localGet(0)
                .localGet(1)
                .localGet(2)
                .call(u16)
                .i32Const(16)
                .op(SimpleOp.I32_SHL)
                .localGet(0)
                .localGet(1)
                .i32Const(2)
                .op(SimpleOp.I32_ADD)
                .localGet(2)
                .call(u16)
                .op(SimpleOp.I32_OR);
        return fnGetI32BE;
    }

    private int ensureGetI64BE() {
        if (fnGetI64BE >= 0) return fnGetI64BE;
        int i32 = ensureGetI32BE();
        int i8Arr = ts.i8ArrType;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "arr_get_i64_be",
                        ts.internFuncType(
                                List.of(WasmValType.ref(i8Arr), WasmValType.I32, WasmValType.I32),
                                List.of(WasmValType.I64)),
                        List.of("buf", "off", "line"));
        fnGetI64BE = fn.funcIndex();
        WasmCodeBuilder c = fn.code();
        c.localGet(0)
                .localGet(1)
                .localGet(2)
                .call(i32)
                .op(SimpleOp.I64_EXTEND_I32_U)
                .i64Const(32L)
                .op(SimpleOp.I64_SHL)
                .localGet(0)
                .localGet(1)
                .i32Const(4)
                .op(SimpleOp.I32_ADD)
                .localGet(2)
                .call(i32)
                .op(SimpleOp.I64_EXTEND_I32_U)
                .op(SimpleOp.I64_OR);
        return fnGetI64BE;
    }

    private int ensureSetI16BE() {
        if (fnSetI16BE >= 0) return fnSetI16BE;
        int i8Arr = ts.i8ArrType;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "arr_set_i16_be",
                        ts.internFuncType(
                                List.of(
                                        WasmValType.ref(i8Arr),
                                        WasmValType.I32,
                                        WasmValType.I32,
                                        WasmValType.I32),
                                List.of()),
                        List.of("dst", "off", "val", "line"));
        fnSetI16BE = fn.funcIndex();
        int len = fn.addLocal("len", WasmValType.I32, 4);
        WasmCodeBuilder c = fn.code();
        c.localGet(0).arrayLen().localSet(len);
        c.localGet(1).localGet(len).localGet(3).call(owner.fnCheckBounds);
        c.localGet(0).localGet(1).localGet(2).i32Const(8).op(SimpleOp.I32_SHR_U).arraySet(i8Arr);
        c.localGet(1)
                .i32Const(1)
                .op(SimpleOp.I32_ADD)
                .localGet(len)
                .localGet(3)
                .call(owner.fnCheckBounds);
        c.localGet(0).localGet(1).i32Const(1).op(SimpleOp.I32_ADD).localGet(2).arraySet(i8Arr);
        return fnSetI16BE;
    }

    private int ensureSetI32BE() {
        if (fnSetI32BE >= 0) return fnSetI32BE;
        int set16 = ensureSetI16BE();
        int i8Arr = ts.i8ArrType;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "arr_set_i32_be",
                        ts.internFuncType(
                                List.of(
                                        WasmValType.ref(i8Arr),
                                        WasmValType.I32,
                                        WasmValType.I32,
                                        WasmValType.I32),
                                List.of()),
                        List.of("dst", "off", "val", "line"));
        fnSetI32BE = fn.funcIndex();
        WasmCodeBuilder c = fn.code();
        c.localGet(0)
                .localGet(1)
                .localGet(2)
                .i32Const(16)
                .op(SimpleOp.I32_SHR_U)
                .localGet(3)
                .call(set16);
        c.localGet(0)
                .localGet(1)
                .i32Const(2)
                .op(SimpleOp.I32_ADD)
                .localGet(2)
                .localGet(3)
                .call(set16);
        return fnSetI32BE;
    }

    private int ensureSetI64BE() {
        if (fnSetI64BE >= 0) return fnSetI64BE;
        int set32 = ensureSetI32BE();
        int i8Arr = ts.i8ArrType;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "arr_set_i64_be",
                        ts.internFuncType(
                                List.of(
                                        WasmValType.ref(i8Arr),
                                        WasmValType.I32,
                                        WasmValType.I64,
                                        WasmValType.I32),
                                List.of()),
                        List.of("dst", "off", "val", "line"));
        fnSetI64BE = fn.funcIndex();
        WasmCodeBuilder c = fn.code();
        c.localGet(0)
                .localGet(1)
                .localGet(2)
                .i64Const(32L)
                .op(SimpleOp.I64_SHR_U)
                .op(SimpleOp.I32_WRAP_I64)
                .localGet(3)
                .call(set32);
        c.localGet(0)
                .localGet(1)
                .i32Const(4)
                .op(SimpleOp.I32_ADD)
                .localGet(2)
                .op(SimpleOp.I32_WRAP_I64)
                .localGet(3)
                .call(set32);
        return fnSetI64BE;
    }
}
