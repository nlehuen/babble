package org.babblelang.runtime.wasm;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmFuncEmitter;
import org.babblelang.backend.wasm.WasmInstr.SimpleOp;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;
import org.babblelang.ir.hir.HirExpr;

/**
 * WebAssembly 3.0 WasmGC lowering and lazy runtime helpers for {@code BIP064-I4} {@code COPY},
 * {@code FILL}, and little-endian {@code byte[]} multi-byte load/store {@link HirExpr.ArrayOp}s.
 *
 * <p>Uses Wasm 3.0 {@code array.fill} and {@code array.copy} on validated non-forward-overlapping
 * ranges, falling back to checked scalar byte/element accesses on out-of-bounds or overlapping LZ77
 * RLE forward self-copies so exception messages and partial mutations match JVM and {@code
 * Interpreter} byte for byte ({@code BIP032}).
 */
final class WasmBulkArrayOpsGen {
    private final WasmArrayOpsGen owner;
    private final WasmModule mod;
    private final WasmTypeSystem ts;

    private final Map<PrimitiveKind, Integer> fillHelpers = new EnumMap<>(PrimitiveKind.class);
    private final Map<PrimitiveKind, Integer> copyHelpers = new EnumMap<>(PrimitiveKind.class);
    private int fnGetU16LE = -1;
    private int fnGetI32LE = -1;
    private int fnGetI64LE = -1;
    private int fnSetI16LE = -1;
    private int fnSetI32LE = -1;
    private int fnSetI64LE = -1;

    WasmBulkArrayOpsGen(WasmArrayOpsGen owner, WasmModule mod, WasmTypeSystem ts) {
        this.owner = owner;
        this.mod = mod;
        this.ts = ts;
    }

    void emitBulkOrLeOp(WasmFuncEmitter fe, HirExpr.ArrayOp op) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int line = op.meta().line();
        PrimitiveKind ek = op.elemKind();
        int wrapType = owner.wrapperTypeFor(ek);

        switch (op.kind()) {
            case FILL -> {
                fe.emitBoxed(op.receiver());
                c.refCast(wrapType);
                fe.emitAs(op.args().get(0), PrimitiveKind.INT);
                fe.emitAs(op.args().get(1), PrimitiveKind.INT);
                fe.emitAs(op.args().get(2), ek);
                c.i32Const(line).call(ensureFillHelper(ek));
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case COPY -> {
                fe.emitBoxed(op.receiver());
                c.refCast(wrapType);
                fe.emitAs(op.args().get(0), PrimitiveKind.INT);
                fe.emitBoxed(op.args().get(1));
                c.refCast(wrapType);
                fe.emitAs(op.args().get(2), PrimitiveKind.INT);
                fe.emitAs(op.args().get(3), PrimitiveKind.INT);
                c.i32Const(line).call(ensureCopyHelper(ek));
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case GET_U16_LE -> {
                fe.emitBoxed(op.receiver());
                c.refCast(ts.byteArrayType).structGet(ts.byteArrayType, 1).refAsNonNull();
                fe.emitAs(op.args().get(0), PrimitiveKind.INT);
                c.i32Const(line).call(ensureGetU16LE());
                ctx.stackKind = PrimitiveKind.INT;
            }
            case GET_I32_LE -> {
                fe.emitBoxed(op.receiver());
                c.refCast(ts.byteArrayType).structGet(ts.byteArrayType, 1).refAsNonNull();
                fe.emitAs(op.args().get(0), PrimitiveKind.INT);
                c.i32Const(line).call(ensureGetI32LE());
                ctx.stackKind = PrimitiveKind.INT;
            }
            case GET_I64_LE -> {
                fe.emitBoxed(op.receiver());
                c.refCast(ts.byteArrayType).structGet(ts.byteArrayType, 1).refAsNonNull();
                fe.emitAs(op.args().get(0), PrimitiveKind.INT);
                c.i32Const(line).call(ensureGetI64LE());
                ctx.stackKind = PrimitiveKind.LONG;
            }
            case SET_I16_LE -> {
                fe.emitBoxed(op.receiver());
                c.refCast(ts.byteArrayType).structGet(ts.byteArrayType, 1).refAsNonNull();
                fe.emitAs(op.args().get(0), PrimitiveKind.INT);
                fe.emitAs(op.args().get(1), PrimitiveKind.INT);
                c.i32Const(line).call(ensureSetI16LE());
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case SET_I32_LE -> {
                fe.emitBoxed(op.receiver());
                c.refCast(ts.byteArrayType).structGet(ts.byteArrayType, 1).refAsNonNull();
                fe.emitAs(op.args().get(0), PrimitiveKind.INT);
                fe.emitAs(op.args().get(1), PrimitiveKind.INT);
                c.i32Const(line).call(ensureSetI32LE());
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case SET_I64_LE -> {
                fe.emitBoxed(op.receiver());
                c.refCast(ts.byteArrayType).structGet(ts.byteArrayType, 1).refAsNonNull();
                fe.emitAs(op.args().get(0), PrimitiveKind.INT);
                fe.emitAs(op.args().get(1), PrimitiveKind.LONG);
                c.i32Const(line).call(ensureSetI64LE());
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            default -> throw new IllegalStateException("Unexpected bulk/LE op: " + op.kind());
        }
    }

    // ---------------------------------------------------------------- FILL helper

    private int ensureFillHelper(PrimitiveKind ek) {
        Integer existing = fillHelpers.get(ek);
        if (existing != null) {
            return existing;
        }
        int wrapType = owner.wrapperTypeFor(ek);
        int backingType = owner.backingArrTypeFor(ek);
        WasmValType valType = ts.valTypeFor(ek);
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "arr_fill_" + ek.name().toLowerCase(java.util.Locale.ROOT),
                        ts.internFuncType(
                                List.of(
                                        WasmValType.ref(wrapType),
                                        WasmValType.I32,
                                        WasmValType.I32,
                                        valType,
                                        WasmValType.I32),
                                List.of()),
                        List.of("wrap", "off", "len", "val", "line"));
        fillHelpers.put(ek, fn.funcIndex());

        // params: 0=wrap, 1=off, 2=len, 3=val, 4=line
        int arr = fn.addLocal("arr", WasmValType.refNull(backingType), 5);
        int alen = fn.addLocal("alen", WasmValType.I32, 5);
        int i = fn.addLocal("i", WasmValType.I32, 5);
        int idx = fn.addLocal("idx", WasmValType.I32, 5);
        WasmCodeBuilder c = fn.code();

        // if (len <= 0) return;
        c.localGet(2).i32Const(0).op(SimpleOp.I32_LE_S).if_().op(SimpleOp.RETURN).end();

        c.localGet(0).structGet(wrapType, 1).localTee(arr).refAsNonNull().arrayLen().localSet(alen);

        // Fast path: off >= 0 && len <= alen - off
        c.localGet(1)
                .i32Const(0)
                .op(SimpleOp.I32_GE_S)
                .localGet(2)
                .localGet(alen)
                .localGet(1)
                .op(SimpleOp.I32_SUB)
                .op(SimpleOp.I32_LE_S)
                .op(SimpleOp.I32_AND)
                .if_();
        if (ek == PrimitiveKind.NONE) {
            c.localGet(0).localGet(3).localGet(4).call(owner.fnCheckRefStore);
        }
        c.localGet(arr)
                .refAsNonNull()
                .localGet(1)
                .localGet(3)
                .localGet(2)
                .arrayFill(backingType)
                .op(SimpleOp.RETURN)
                .end();

        // Slow path: checked scalar fill for partial-write + exact OOB index parity
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(2).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(1).localGet(i).op(SimpleOp.I32_ADD).localTee(idx);
        c.localGet(alen).localGet(4).call(owner.fnCheckBounds);
        if (ek == PrimitiveKind.NONE) {
            c.localGet(0).localGet(3).localGet(4).call(owner.fnCheckRefStore);
        }
        c.localGet(arr).refAsNonNull().localGet(idx).localGet(3).arraySet(backingType);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        return fn.funcIndex();
    }

    // ---------------------------------------------------------------- COPY helper

    private int ensureCopyHelper(PrimitiveKind ek) {
        Integer existing = copyHelpers.get(ek);
        if (existing != null) {
            return existing;
        }
        int wrapType = owner.wrapperTypeFor(ek);
        int backingType = owner.backingArrTypeFor(ek);
        WasmValType elemValType = ts.valTypeFor(ek);
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "arr_copy_fwd_" + ek.name().toLowerCase(java.util.Locale.ROOT),
                        ts.internFuncType(
                                List.of(
                                        WasmValType.ref(wrapType),
                                        WasmValType.I32,
                                        WasmValType.ref(wrapType),
                                        WasmValType.I32,
                                        WasmValType.I32,
                                        WasmValType.I32),
                                List.of()),
                        List.of("dstWrap", "dstOff", "srcWrap", "srcOff", "len", "line"));
        copyHelpers.put(ek, fn.funcIndex());

        // params: 0=dstWrap, 1=dstOff, 2=srcWrap, 3=srcOff, 4=len, 5=line
        int dstArr = fn.addLocal("dstArr", WasmValType.refNull(backingType), 6);
        int srcArr = fn.addLocal("srcArr", WasmValType.refNull(backingType), 6);
        int dstLen = fn.addLocal("dstLen", WasmValType.I32, 6);
        int srcLen = fn.addLocal("srcLen", WasmValType.I32, 6);
        int i = fn.addLocal("i", WasmValType.I32, 6);
        int sIdx = fn.addLocal("sIdx", WasmValType.I32, 6);
        int dIdx = fn.addLocal("dIdx", WasmValType.I32, 6);
        int val = fn.addLocal("val", elemValType, 6);
        WasmCodeBuilder c = fn.code();

        // if (len <= 0) return;
        c.localGet(4).i32Const(0).op(SimpleOp.I32_LE_S).if_().op(SimpleOp.RETURN).end();

        c.localGet(0)
                .structGet(wrapType, 1)
                .localTee(dstArr)
                .refAsNonNull()
                .arrayLen()
                .localSet(dstLen);
        c.localGet(2)
                .structGet(wrapType, 1)
                .localTee(srcArr)
                .refAsNonNull()
                .arrayLen()
                .localSet(srcLen);

        // Fast path: in-bounds && (!sameBacking || dstOff <= srcOff || dstOff - srcOff >= len)
        // (plus tdSubtype(src.td, dst.td) when RefArray)
        c.localGet(3)
                .i32Const(0)
                .op(SimpleOp.I32_GE_S)
                .localGet(4)
                .localGet(srcLen)
                .localGet(3)
                .op(SimpleOp.I32_SUB)
                .op(SimpleOp.I32_LE_S)
                .op(SimpleOp.I32_AND);
        c.localGet(1)
                .i32Const(0)
                .op(SimpleOp.I32_GE_S)
                .op(SimpleOp.I32_AND)
                .localGet(4)
                .localGet(dstLen)
                .localGet(1)
                .op(SimpleOp.I32_SUB)
                .op(SimpleOp.I32_LE_S)
                .op(SimpleOp.I32_AND);
        // (!ref.eq(srcArr, dstArr)) || (dstOff <= srcOff) || (dstOff - srcOff >= len)
        c.localGet(srcArr)
                .localGet(dstArr)
                .op(SimpleOp.REF_EQ)
                .op(SimpleOp.I32_EQZ)
                .localGet(1)
                .localGet(3)
                .op(SimpleOp.I32_LE_S)
                .op(SimpleOp.I32_OR)
                .localGet(1)
                .localGet(3)
                .op(SimpleOp.I32_SUB)
                .localGet(4)
                .op(SimpleOp.I32_GE_S)
                .op(SimpleOp.I32_OR)
                .op(SimpleOp.I32_AND);
        if (ek == PrimitiveKind.NONE) {
            c.localGet(2)
                    .structGet(ts.arrayBaseType, 0)
                    .refAsNonNull()
                    .localGet(0)
                    .structGet(ts.arrayBaseType, 0)
                    .refAsNonNull()
                    .call(owner.fnTdSubtype)
                    .op(SimpleOp.I32_AND);
        }
        c.if_()
                .localGet(dstArr)
                .refAsNonNull()
                .localGet(1)
                .localGet(srcArr)
                .refAsNonNull()
                .localGet(3)
                .localGet(4)
                .arrayCopy(backingType, backingType)
                .op(SimpleOp.RETURN)
                .end();

        // Slow path: forward scalar copy (handles LZ77 RLE self-overlap + exact OOB/store checks)
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(4).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(3).localGet(i).op(SimpleOp.I32_ADD).localTee(sIdx);
        c.localGet(srcLen).localGet(5).call(owner.fnCheckBounds);
        c.localGet(srcArr).refAsNonNull().localGet(sIdx);
        emitBackingGet(c, ek, backingType);
        c.localSet(val);

        c.localGet(1).localGet(i).op(SimpleOp.I32_ADD).localTee(dIdx);
        c.localGet(dstLen).localGet(5).call(owner.fnCheckBounds);
        if (ek == PrimitiveKind.NONE) {
            c.localGet(0).localGet(val).localGet(5).call(owner.fnCheckRefStore);
        }
        c.localGet(dstArr).refAsNonNull().localGet(dIdx).localGet(val).arraySet(backingType);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        return fn.funcIndex();
    }

    private static void emitBackingGet(WasmCodeBuilder c, PrimitiveKind ek, int backingType) {
        switch (ek) {
            case BYTE, SHORT -> c.arrayGetS(backingType);
            case BOOL, CHAR -> c.arrayGetU(backingType);
            default -> c.arrayGet(backingType);
        }
    }

    // ---------------------------------------------------------------- Little-endian byte[] helpers

    private int ensureGetU16LE() {
        if (fnGetU16LE >= 0) {
            return fnGetU16LE;
        }
        int i8Arr = ts.i8ArrType;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "arr_get_u16_le",
                        ts.internFuncType(
                                List.of(WasmValType.ref(i8Arr), WasmValType.I32, WasmValType.I32),
                                List.of(WasmValType.I32)),
                        List.of("buf", "off", "line"));
        fnGetU16LE = fn.funcIndex();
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
                .localGet(0)
                .localGet(1)
                .i32Const(1)
                .op(SimpleOp.I32_ADD)
                .arrayGetU(i8Arr)
                .i32Const(8)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_OR);
        return fnGetU16LE;
    }

    private int ensureGetI32LE() {
        if (fnGetI32LE >= 0) {
            return fnGetI32LE;
        }
        int u16Fn = ensureGetU16LE();
        int i8Arr = ts.i8ArrType;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "arr_get_i32_le",
                        ts.internFuncType(
                                List.of(WasmValType.ref(i8Arr), WasmValType.I32, WasmValType.I32),
                                List.of(WasmValType.I32)),
                        List.of("buf", "off", "line"));
        fnGetI32LE = fn.funcIndex();
        int len = fn.addLocal("len", WasmValType.I32, 3);
        WasmCodeBuilder c = fn.code();
        c.localGet(0).arrayLen().localSet(len);
        c.localGet(1)
                .i32Const(0)
                .op(SimpleOp.I32_GE_S)
                .localGet(1)
                .localGet(len)
                .i32Const(4)
                .op(SimpleOp.I32_SUB)
                .op(SimpleOp.I32_LE_S)
                .op(SimpleOp.I32_AND)
                .if_(WasmValType.I32);
        c.localGet(0)
                .localGet(1)
                .arrayGetU(i8Arr)
                .localGet(0)
                .localGet(1)
                .i32Const(1)
                .op(SimpleOp.I32_ADD)
                .arrayGetU(i8Arr)
                .i32Const(8)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_OR)
                .localGet(0)
                .localGet(1)
                .i32Const(2)
                .op(SimpleOp.I32_ADD)
                .arrayGetU(i8Arr)
                .i32Const(16)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_OR)
                .localGet(0)
                .localGet(1)
                .i32Const(3)
                .op(SimpleOp.I32_ADD)
                .arrayGetU(i8Arr)
                .i32Const(24)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_OR);
        c.else_();
        c.localGet(0)
                .localGet(1)
                .localGet(2)
                .call(u16Fn)
                .localGet(0)
                .localGet(1)
                .i32Const(2)
                .op(SimpleOp.I32_ADD)
                .localGet(2)
                .call(u16Fn)
                .i32Const(16)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_OR);
        c.end();
        return fnGetI32LE;
    }

    private int ensureGetI64LE() {
        if (fnGetI64LE >= 0) {
            return fnGetI64LE;
        }
        int i32Fn = ensureGetI32LE();
        int i8Arr = ts.i8ArrType;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "arr_get_i64_le",
                        ts.internFuncType(
                                List.of(WasmValType.ref(i8Arr), WasmValType.I32, WasmValType.I32),
                                List.of(WasmValType.I64)),
                        List.of("buf", "off", "line"));
        fnGetI64LE = fn.funcIndex();
        int len = fn.addLocal("len", WasmValType.I32, 3);
        WasmCodeBuilder c = fn.code();
        c.localGet(0).arrayLen().localSet(len);
        c.localGet(1)
                .i32Const(0)
                .op(SimpleOp.I32_GE_S)
                .localGet(1)
                .localGet(len)
                .i32Const(8)
                .op(SimpleOp.I32_SUB)
                .op(SimpleOp.I32_LE_S)
                .op(SimpleOp.I32_AND)
                .if_(WasmValType.I64);
        c.localGet(0).localGet(1).arrayGetU(i8Arr).op(SimpleOp.I64_EXTEND_I32_U);
        for (int k = 1; k < 8; k++) {
            c.localGet(0)
                    .localGet(1)
                    .i32Const(k)
                    .op(SimpleOp.I32_ADD)
                    .arrayGetU(i8Arr)
                    .op(SimpleOp.I64_EXTEND_I32_U)
                    .i64Const(k * 8L)
                    .op(SimpleOp.I64_SHL)
                    .op(SimpleOp.I64_OR);
        }
        c.else_();
        c.localGet(0)
                .localGet(1)
                .localGet(2)
                .call(i32Fn)
                .op(SimpleOp.I64_EXTEND_I32_U)
                .localGet(0)
                .localGet(1)
                .i32Const(4)
                .op(SimpleOp.I32_ADD)
                .localGet(2)
                .call(i32Fn)
                .op(SimpleOp.I64_EXTEND_I32_U)
                .i64Const(32L)
                .op(SimpleOp.I64_SHL)
                .op(SimpleOp.I64_OR);
        c.end();
        return fnGetI64LE;
    }

    private int ensureSetI16LE() {
        if (fnSetI16LE >= 0) {
            return fnSetI16LE;
        }
        int i8Arr = ts.i8ArrType;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "arr_set_i16_le",
                        ts.internFuncType(
                                List.of(
                                        WasmValType.ref(i8Arr),
                                        WasmValType.I32,
                                        WasmValType.I32,
                                        WasmValType.I32),
                                List.of()),
                        List.of("dst", "off", "val", "line"));
        fnSetI16LE = fn.funcIndex();
        int len = fn.addLocal("len", WasmValType.I32, 4);
        WasmCodeBuilder c = fn.code();
        c.localGet(0).arrayLen().localSet(len);
        c.localGet(1)
                .i32Const(0)
                .op(SimpleOp.I32_GE_S)
                .localGet(1)
                .localGet(len)
                .i32Const(2)
                .op(SimpleOp.I32_SUB)
                .op(SimpleOp.I32_LE_S)
                .op(SimpleOp.I32_AND)
                .if_();
        c.localGet(0).localGet(1).localGet(2).arraySet(i8Arr);
        c.localGet(0)
                .localGet(1)
                .i32Const(1)
                .op(SimpleOp.I32_ADD)
                .localGet(2)
                .i32Const(8)
                .op(SimpleOp.I32_SHR_U)
                .arraySet(i8Arr);
        c.else_();
        c.localGet(1).localGet(len).localGet(3).call(owner.fnCheckBounds);
        c.localGet(0).localGet(1).localGet(2).arraySet(i8Arr);
        c.localGet(1)
                .i32Const(1)
                .op(SimpleOp.I32_ADD)
                .localGet(len)
                .localGet(3)
                .call(owner.fnCheckBounds);
        c.localGet(0)
                .localGet(1)
                .i32Const(1)
                .op(SimpleOp.I32_ADD)
                .localGet(2)
                .i32Const(8)
                .op(SimpleOp.I32_SHR_U)
                .arraySet(i8Arr);
        c.end();
        return fnSetI16LE;
    }

    private int ensureSetI32LE() {
        if (fnSetI32LE >= 0) {
            return fnSetI32LE;
        }
        int set16Fn = ensureSetI16LE();
        int i8Arr = ts.i8ArrType;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "arr_set_i32_le",
                        ts.internFuncType(
                                List.of(
                                        WasmValType.ref(i8Arr),
                                        WasmValType.I32,
                                        WasmValType.I32,
                                        WasmValType.I32),
                                List.of()),
                        List.of("dst", "off", "val", "line"));
        fnSetI32LE = fn.funcIndex();
        int len = fn.addLocal("len", WasmValType.I32, 4);
        WasmCodeBuilder c = fn.code();
        c.localGet(0).arrayLen().localSet(len);
        c.localGet(1)
                .i32Const(0)
                .op(SimpleOp.I32_GE_S)
                .localGet(1)
                .localGet(len)
                .i32Const(4)
                .op(SimpleOp.I32_SUB)
                .op(SimpleOp.I32_LE_S)
                .op(SimpleOp.I32_AND)
                .if_();
        c.localGet(0).localGet(1).localGet(2).arraySet(i8Arr);
        for (int k = 1; k < 4; k++) {
            c.localGet(0)
                    .localGet(1)
                    .i32Const(k)
                    .op(SimpleOp.I32_ADD)
                    .localGet(2)
                    .i32Const(k * 8)
                    .op(SimpleOp.I32_SHR_U)
                    .arraySet(i8Arr);
        }
        c.else_();
        c.localGet(0).localGet(1).localGet(2).localGet(3).call(set16Fn);
        c.localGet(0)
                .localGet(1)
                .i32Const(2)
                .op(SimpleOp.I32_ADD)
                .localGet(2)
                .i32Const(16)
                .op(SimpleOp.I32_SHR_U)
                .localGet(3)
                .call(set16Fn);
        c.end();
        return fnSetI32LE;
    }

    private int ensureSetI64LE() {
        if (fnSetI64LE >= 0) {
            return fnSetI64LE;
        }
        int set32Fn = ensureSetI32LE();
        int i8Arr = ts.i8ArrType;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "arr_set_i64_le",
                        ts.internFuncType(
                                List.of(
                                        WasmValType.ref(i8Arr),
                                        WasmValType.I32,
                                        WasmValType.I64,
                                        WasmValType.I32),
                                List.of()),
                        List.of("dst", "off", "val", "line"));
        fnSetI64LE = fn.funcIndex();
        int len = fn.addLocal("len", WasmValType.I32, 4);
        WasmCodeBuilder c = fn.code();
        c.localGet(0).arrayLen().localSet(len);
        c.localGet(1)
                .i32Const(0)
                .op(SimpleOp.I32_GE_S)
                .localGet(1)
                .localGet(len)
                .i32Const(8)
                .op(SimpleOp.I32_SUB)
                .op(SimpleOp.I32_LE_S)
                .op(SimpleOp.I32_AND)
                .if_();
        c.localGet(0).localGet(1).localGet(2).op(SimpleOp.I32_WRAP_I64).arraySet(i8Arr);
        for (int k = 1; k < 8; k++) {
            c.localGet(0)
                    .localGet(1)
                    .i32Const(k)
                    .op(SimpleOp.I32_ADD)
                    .localGet(2)
                    .i64Const(k * 8L)
                    .op(SimpleOp.I64_SHR_U)
                    .op(SimpleOp.I32_WRAP_I64)
                    .arraySet(i8Arr);
        }
        c.else_();
        c.localGet(0).localGet(1).localGet(2).op(SimpleOp.I32_WRAP_I64).localGet(3).call(set32Fn);
        c.localGet(0)
                .localGet(1)
                .i32Const(4)
                .op(SimpleOp.I32_ADD)
                .localGet(2)
                .i64Const(32L)
                .op(SimpleOp.I64_SHR_U)
                .op(SimpleOp.I32_WRAP_I64)
                .localGet(3)
                .call(set32Fn);
        c.end();
        return fnSetI64LE;
    }
}
