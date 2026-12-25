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
import org.babblelang.ir.hir.HirIntrinsic;

/**
 * WebAssembly 3.0 WasmGC lowering and lazy runtime helpers for {@code BIP064-I4} {@code COPY},
 * {@code FILL}, and little-endian {@code byte[]} multi-byte load/store {@link
 * HirIntrinsic.ArrayOp}s ({@code BIP073-D2}, {@code BIP073-Q2}).
 *
 * <p>Uses Wasm 3.0 {@code array.fill} and {@code array.copy} on validated ranges, including an
 * {@code array.fill} ({@code dist == 1}) and doubling non-overlapping {@code array.copy} ({@code
 * dist > 1}) fast path for LZ77 forward-overlapping self-copies, and inlines raw ops when {@code
 * -O2} proves {@code op.inBounds()}.
 */
final class WasmBulkArrayOpsGen {
    private final WasmArrayOpsGen owner;
    private final WasmModule mod;
    private final WasmTypeSystem ts;
    private final WasmArrayBulkExtGen ext;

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
        this.ext = new WasmArrayBulkExtGen(owner, this, mod, ts);
    }

    void emitBulkOrLeOp(WasmFuncEmitter fe, HirExpr.Intrinsic in, HirIntrinsic.ArrayOp op) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int line = in.meta().line();
        PrimitiveKind ek = op.elemKind();
        int wrapType = owner.wrapperTypeFor(ek);
        int backingType = owner.backingArrTypeFor(ek);

        switch (op.kind()) {
            case FILL -> {
                if (op.inBounds() && ek.isPrimitive()) {
                    int arr = ctx.newLocal("$fillArr", WasmValType.ref(backingType));
                    int off = ctx.newLocal("$fillOff", WasmValType.I32);
                    int len = ctx.newLocal("$fillLen", WasmValType.I32);
                    int val = ctx.newLocal("$fillVal", ts.valTypeFor(ek));
                    fe.emitBoxed(in.receiver());
                    c.refCast(wrapType)
                            .structGet(wrapType, WasmTypeSystem.ARRAY_DATA_FIELD)
                            .localSet(arr);
                    fe.emitAs(in.args().get(0), PrimitiveKind.INT);
                    c.localSet(off);
                    fe.emitAs(in.args().get(1), PrimitiveKind.INT);
                    c.localSet(len);
                    fe.emitAs(in.args().get(2), ek);
                    c.localSet(val);
                    c.localGet(len)
                            .i32Const(0)
                            .op(SimpleOp.I32_GT_S)
                            .if_()
                            .localGet(arr)
                            .localGet(off)
                            .localGet(val)
                            .localGet(len)
                            .arrayFill(backingType)
                            .end();
                    c.refNull(ts.anyType);
                    ctx.stackKind = PrimitiveKind.NONE;
                    return;
                }
                fe.emitBoxed(in.receiver());
                c.refCast(wrapType);
                fe.emitAs(in.args().get(0), PrimitiveKind.INT);
                fe.emitAs(in.args().get(1), PrimitiveKind.INT);
                fe.emitAs(in.args().get(2), ek);
                c.i32Const(line).call(ensureFillHelper(ek));
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case COPY -> {
                fe.emitBoxed(in.receiver());
                c.refCast(wrapType);
                fe.emitAs(in.args().get(0), PrimitiveKind.INT);
                fe.emitBoxed(in.args().get(1));
                c.refCast(wrapType);
                fe.emitAs(in.args().get(2), PrimitiveKind.INT);
                fe.emitAs(in.args().get(3), PrimitiveKind.INT);
                c.i32Const(line).call(ensureCopyHelper(ek));
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case GET_U16_LE -> {
                if (op.inBounds()) {
                    emitInlineGetU16LE(fe, in);
                    return;
                }
                fe.emitBoxed(in.receiver());
                c.refCast(ts.byteArrayType)
                        .structGet(ts.byteArrayType, WasmTypeSystem.ARRAY_DATA_FIELD)
                        .refAsNonNull();
                fe.emitAs(in.args().get(0), PrimitiveKind.INT);
                c.i32Const(line).call(ensureGetU16LE());
                ctx.stackKind = PrimitiveKind.INT;
            }
            case GET_I32_LE -> {
                if (op.inBounds()) {
                    emitInlineGetI32LE(fe, in);
                    return;
                }
                fe.emitBoxed(in.receiver());
                c.refCast(ts.byteArrayType)
                        .structGet(ts.byteArrayType, WasmTypeSystem.ARRAY_DATA_FIELD)
                        .refAsNonNull();
                fe.emitAs(in.args().get(0), PrimitiveKind.INT);
                c.i32Const(line).call(ensureGetI32LE());
                ctx.stackKind = PrimitiveKind.INT;
            }
            case GET_I64_LE -> {
                if (op.inBounds()) {
                    emitInlineGetI64LE(fe, in);
                    return;
                }
                fe.emitBoxed(in.receiver());
                c.refCast(ts.byteArrayType)
                        .structGet(ts.byteArrayType, WasmTypeSystem.ARRAY_DATA_FIELD)
                        .refAsNonNull();
                fe.emitAs(in.args().get(0), PrimitiveKind.INT);
                c.i32Const(line).call(ensureGetI64LE());
                ctx.stackKind = PrimitiveKind.LONG;
            }
            case SET_I16_LE -> {
                if (op.inBounds()) {
                    emitInlineSetI16LE(fe, in);
                    return;
                }
                fe.emitBoxed(in.receiver());
                c.refCast(ts.byteArrayType)
                        .structGet(ts.byteArrayType, WasmTypeSystem.ARRAY_DATA_FIELD)
                        .refAsNonNull();
                fe.emitAs(in.args().get(0), PrimitiveKind.INT);
                fe.emitAs(in.args().get(1), PrimitiveKind.INT);
                c.i32Const(line).call(ensureSetI16LE());
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case SET_I32_LE -> {
                if (op.inBounds()) {
                    emitInlineSetI32LE(fe, in);
                    return;
                }
                fe.emitBoxed(in.receiver());
                c.refCast(ts.byteArrayType)
                        .structGet(ts.byteArrayType, WasmTypeSystem.ARRAY_DATA_FIELD)
                        .refAsNonNull();
                fe.emitAs(in.args().get(0), PrimitiveKind.INT);
                fe.emitAs(in.args().get(1), PrimitiveKind.INT);
                c.i32Const(line).call(ensureSetI32LE());
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case SET_I64_LE -> {
                if (op.inBounds()) {
                    emitInlineSetI64LE(fe, in);
                    return;
                }
                fe.emitBoxed(in.receiver());
                c.refCast(ts.byteArrayType)
                        .structGet(ts.byteArrayType, WasmTypeSystem.ARRAY_DATA_FIELD)
                        .refAsNonNull();
                fe.emitAs(in.args().get(0), PrimitiveKind.INT);
                fe.emitAs(in.args().get(1), PrimitiveKind.LONG);
                c.i32Const(line).call(ensureSetI64LE());
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            default -> ext.emitExtOp(fe, in, op);
        }
    }

    // ---------------------------------------------------------------- Inline in-bounds LE ops

    private void emitInlineGetU16LE(WasmFuncEmitter fe, HirExpr.Intrinsic in) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int i8Arr = ts.i8ArrType;
        int buf = ctx.newLocal("$leBuf", WasmValType.ref(i8Arr));
        int off = ctx.newLocal("$leOff", WasmValType.I32);
        fe.emitBoxed(in.receiver());
        c.refCast(ts.byteArrayType)
                .structGet(ts.byteArrayType, WasmTypeSystem.ARRAY_DATA_FIELD)
                .localSet(buf);
        fe.emitAs(in.args().get(0), PrimitiveKind.INT);
        c.localSet(off);
        emitRawGetU16LE(c, i8Arr, buf, off);
        ctx.stackKind = PrimitiveKind.INT;
    }

    private void emitInlineGetI32LE(WasmFuncEmitter fe, HirExpr.Intrinsic in) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int i8Arr = ts.i8ArrType;
        int buf = ctx.newLocal("$leBuf", WasmValType.ref(i8Arr));
        int off = ctx.newLocal("$leOff", WasmValType.I32);
        fe.emitBoxed(in.receiver());
        c.refCast(ts.byteArrayType)
                .structGet(ts.byteArrayType, WasmTypeSystem.ARRAY_DATA_FIELD)
                .localSet(buf);
        fe.emitAs(in.args().get(0), PrimitiveKind.INT);
        c.localSet(off);
        emitRawGetI32LE(c, i8Arr, buf, off, 0);
        ctx.stackKind = PrimitiveKind.INT;
    }

    private void emitInlineGetI64LE(WasmFuncEmitter fe, HirExpr.Intrinsic in) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int i8Arr = ts.i8ArrType;
        int buf = ctx.newLocal("$leBuf", WasmValType.ref(i8Arr));
        int off = ctx.newLocal("$leOff", WasmValType.I32);
        fe.emitBoxed(in.receiver());
        c.refCast(ts.byteArrayType)
                .structGet(ts.byteArrayType, WasmTypeSystem.ARRAY_DATA_FIELD)
                .localSet(buf);
        fe.emitAs(in.args().get(0), PrimitiveKind.INT);
        c.localSet(off);
        emitRawGetI64LE(c, i8Arr, buf, off);
        ctx.stackKind = PrimitiveKind.LONG;
    }

    private void emitInlineSetI16LE(WasmFuncEmitter fe, HirExpr.Intrinsic in) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int i8Arr = ts.i8ArrType;
        int buf = ctx.newLocal("$leBuf", WasmValType.ref(i8Arr));
        int off = ctx.newLocal("$leOff", WasmValType.I32);
        int val = ctx.newLocal("$leVal", WasmValType.I32);
        fe.emitBoxed(in.receiver());
        c.refCast(ts.byteArrayType)
                .structGet(ts.byteArrayType, WasmTypeSystem.ARRAY_DATA_FIELD)
                .localSet(buf);
        fe.emitAs(in.args().get(0), PrimitiveKind.INT);
        c.localSet(off);
        fe.emitAs(in.args().get(1), PrimitiveKind.INT);
        c.localSet(val);
        emitRawSetI16LE(c, i8Arr, buf, off, val);
        c.refNull(ts.anyType);
        ctx.stackKind = PrimitiveKind.NONE;
    }

    private void emitInlineSetI32LE(WasmFuncEmitter fe, HirExpr.Intrinsic in) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int i8Arr = ts.i8ArrType;
        int buf = ctx.newLocal("$leBuf", WasmValType.ref(i8Arr));
        int off = ctx.newLocal("$leOff", WasmValType.I32);
        int val = ctx.newLocal("$leVal", WasmValType.I32);
        fe.emitBoxed(in.receiver());
        c.refCast(ts.byteArrayType)
                .structGet(ts.byteArrayType, WasmTypeSystem.ARRAY_DATA_FIELD)
                .localSet(buf);
        fe.emitAs(in.args().get(0), PrimitiveKind.INT);
        c.localSet(off);
        fe.emitAs(in.args().get(1), PrimitiveKind.INT);
        c.localSet(val);
        emitRawSetI32LE(c, i8Arr, buf, off, 0, val);
        c.refNull(ts.anyType);
        ctx.stackKind = PrimitiveKind.NONE;
    }

    private void emitInlineSetI64LE(WasmFuncEmitter fe, HirExpr.Intrinsic in) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int i8Arr = ts.i8ArrType;
        int buf = ctx.newLocal("$leBuf", WasmValType.ref(i8Arr));
        int off = ctx.newLocal("$leOff", WasmValType.I32);
        int val = ctx.newLocal("$leValL", WasmValType.I64);
        int lo = ctx.newLocal("$leLo", WasmValType.I32);
        int hi = ctx.newLocal("$leHi", WasmValType.I32);
        fe.emitBoxed(in.receiver());
        c.refCast(ts.byteArrayType)
                .structGet(ts.byteArrayType, WasmTypeSystem.ARRAY_DATA_FIELD)
                .localSet(buf);
        fe.emitAs(in.args().get(0), PrimitiveKind.INT);
        c.localSet(off);
        fe.emitAs(in.args().get(1), PrimitiveKind.LONG);
        c.localTee(val).op(SimpleOp.I32_WRAP_I64).localSet(lo);
        c.localGet(val).i64Const(32L).op(SimpleOp.I64_SHR_U).op(SimpleOp.I32_WRAP_I64).localSet(hi);
        emitRawSetI32LE(c, i8Arr, buf, off, 0, lo);
        emitRawSetI32LE(c, i8Arr, buf, off, 4, hi);
        c.refNull(ts.anyType);
        ctx.stackKind = PrimitiveKind.NONE;
    }

    private static void emitRawGetU16LE(WasmCodeBuilder c, int i8Arr, int buf, int off) {
        c.localGet(buf)
                .localGet(off)
                .arrayGetU(i8Arr)
                .localGet(buf)
                .localGet(off)
                .i32Const(1)
                .op(SimpleOp.I32_ADD)
                .arrayGetU(i8Arr)
                .i32Const(8)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_OR);
    }

    private static void emitRawGetI32LE(WasmCodeBuilder c, int i8Arr, int buf, int off, int delta) {
        emitIndexedByteU(c, i8Arr, buf, off, delta);
        emitIndexedByteU(c, i8Arr, buf, off, delta + 1);
        c.i32Const(8).op(SimpleOp.I32_SHL).op(SimpleOp.I32_OR);
        emitIndexedByteU(c, i8Arr, buf, off, delta + 2);
        c.i32Const(16).op(SimpleOp.I32_SHL).op(SimpleOp.I32_OR);
        emitIndexedByteU(c, i8Arr, buf, off, delta + 3);
        c.i32Const(24).op(SimpleOp.I32_SHL).op(SimpleOp.I32_OR);
    }

    private static void emitRawGetI64LE(WasmCodeBuilder c, int i8Arr, int buf, int off) {
        // Two 32-bit i32 lanes combined once into i64 (BIP073-D2)
        emitRawGetI32LE(c, i8Arr, buf, off, 0);
        c.op(SimpleOp.I64_EXTEND_I32_U);
        emitRawGetI32LE(c, i8Arr, buf, off, 4);
        c.op(SimpleOp.I64_EXTEND_I32_U).i64Const(32L).op(SimpleOp.I64_SHL).op(SimpleOp.I64_OR);
    }

    private static void emitIndexedByteU(
            WasmCodeBuilder c, int i8Arr, int buf, int off, int delta) {
        c.localGet(buf).localGet(off);
        if (delta != 0) {
            c.i32Const(delta).op(SimpleOp.I32_ADD);
        }
        c.arrayGetU(i8Arr);
    }

    private static void emitRawSetI16LE(WasmCodeBuilder c, int i8Arr, int buf, int off, int val) {
        c.localGet(buf).localGet(off).localGet(val).arraySet(i8Arr);
        c.localGet(buf)
                .localGet(off)
                .i32Const(1)
                .op(SimpleOp.I32_ADD)
                .localGet(val)
                .i32Const(8)
                .op(SimpleOp.I32_SHR_U)
                .arraySet(i8Arr);
    }

    private static void emitRawSetI32LE(
            WasmCodeBuilder c, int i8Arr, int buf, int off, int delta, int val) {
        for (int k = 0; k < 4; k++) {
            c.localGet(buf).localGet(off);
            if (delta + k != 0) {
                c.i32Const(delta + k).op(SimpleOp.I32_ADD);
            }
            c.localGet(val);
            if (k != 0) {
                c.i32Const(k * 8).op(SimpleOp.I32_SHR_U);
            }
            c.arraySet(i8Arr);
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
        int arr = fn.addLocal("arr", WasmValType.ref(backingType), 5);
        int alen = fn.addLocal("alen", WasmValType.I32, 5);
        int i = fn.addLocal("i", WasmValType.I32, 5);
        int idx = fn.addLocal("idx", WasmValType.I32, 5);
        WasmCodeBuilder c = fn.code();

        // if (len <= 0) return;
        c.localGet(2).i32Const(0).op(SimpleOp.I32_LE_S).if_().op(SimpleOp.RETURN).end();

        c.localGet(0)
                .structGet(wrapType, WasmTypeSystem.ARRAY_DATA_FIELD)
                .localTee(arr)
                .arrayLen()
                .localSet(alen);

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
        c.localGet(arr).localGet(idx).localGet(3).arraySet(backingType);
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
        int dstArr = fn.addLocal("dstArr", WasmValType.ref(backingType), 6);
        int srcArr = fn.addLocal("srcArr", WasmValType.ref(backingType), 6);
        int dstLen = fn.addLocal("dstLen", WasmValType.I32, 6);
        int srcLen = fn.addLocal("srcLen", WasmValType.I32, 6);
        int dist = fn.addLocal("dist", WasmValType.I32, 6);
        int copied = fn.addLocal("copied", WasmValType.I32, 6);
        int rem = fn.addLocal("rem", WasmValType.I32, 6);
        int step = fn.addLocal("step", WasmValType.I32, 6);
        int i = fn.addLocal("i", WasmValType.I32, 6);
        int sIdx = fn.addLocal("sIdx", WasmValType.I32, 6);
        int dIdx = fn.addLocal("dIdx", WasmValType.I32, 6);
        int val = fn.addLocal("val", elemValType, 6);
        WasmCodeBuilder c = fn.code();

        // if (len <= 0) return;
        c.localGet(4).i32Const(0).op(SimpleOp.I32_LE_S).if_().op(SimpleOp.RETURN).end();

        c.localGet(0)
                .structGet(wrapType, WasmTypeSystem.ARRAY_DATA_FIELD)
                .localTee(dstArr)
                .arrayLen()
                .localSet(dstLen);
        c.localGet(2)
                .structGet(wrapType, WasmTypeSystem.ARRAY_DATA_FIELD)
                .localTee(srcArr)
                .arrayLen()
                .localSet(srcLen);

        // Validate both ranges upfront (plus tdSubtype for RefArray)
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
        if (ek == PrimitiveKind.NONE) {
            c.localGet(2)
                    .structGet(ts.arrayBaseType, 0)
                    .localGet(0)
                    .structGet(ts.arrayBaseType, 0)
                    .call(owner.fnTdSubtype)
                    .op(SimpleOp.I32_AND);
        }
        c.if_();
        // In-bounds! Check if non-forward-overlapping: (!sameBacking || dstOff <= srcOff ||
        // dstOff - srcOff >= len)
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
                .localTee(dist)
                .localGet(4)
                .op(SimpleOp.I32_GE_S)
                .op(SimpleOp.I32_OR)
                .if_()
                .localGet(dstArr)
                .localGet(1)
                .localGet(srcArr)
                .localGet(3)
                .localGet(4)
                .arrayCopy(backingType, backingType)
                .op(SimpleOp.RETURN)
                .end();

        // Forward-overlapping in-bounds self-copy (LZ77 repeat match, BIP073-D2):
        // dist == dstOff - srcOff, with 1 <= dist < len.
        // Case 1: dist == 1 -> single array.fill repeating srcArr[srcOff] len times!
        c.localGet(dist)
                .i32Const(1)
                .op(SimpleOp.I32_EQ)
                .if_()
                .localGet(dstArr)
                .localGet(1)
                .localGet(dstArr)
                .localGet(3);
        emitBackingGet(c, ek, backingType);
        c.localGet(4).arrayFill(backingType).op(SimpleOp.RETURN).end();

        // Case 2: dist > 1 -> initial non-overlapping copy of `dist` elements, then doubling
        // non-overlapping array.copy from dstOff to dstOff + copied in O(log(len/dist)) ops!
        c.localGet(dstArr)
                .localGet(1)
                .localGet(dstArr)
                .localGet(3)
                .localGet(dist)
                .arrayCopy(backingType, backingType);
        c.localGet(dist).localSet(copied);
        c.block()
                .loop()
                .localGet(copied)
                .localGet(4)
                .op(SimpleOp.I32_GE_S)
                .brIf(1)
                .localGet(4)
                .localGet(copied)
                .op(SimpleOp.I32_SUB)
                .localTee(rem)
                .localGet(copied)
                .localGet(copied)
                .localGet(rem)
                .op(SimpleOp.I32_GT_S)
                .select()
                .localSet(step)
                .localGet(dstArr)
                .localGet(1)
                .localGet(copied)
                .op(SimpleOp.I32_ADD)
                .localGet(dstArr)
                .localGet(1)
                .localGet(step)
                .arrayCopy(backingType, backingType)
                .localGet(copied)
                .localGet(step)
                .op(SimpleOp.I32_ADD)
                .localSet(copied)
                .br(0)
                .end()
                .end();
        c.op(SimpleOp.RETURN).end();

        // Out-of-bounds or covariant RefArray store-check slow path: exact partial-write + error
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(4).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(3).localGet(i).op(SimpleOp.I32_ADD).localTee(sIdx);
        c.localGet(srcLen).localGet(5).call(owner.fnCheckBounds);
        c.localGet(srcArr).localGet(sIdx);
        emitBackingGet(c, ek, backingType);
        c.localSet(val);

        c.localGet(1).localGet(i).op(SimpleOp.I32_ADD).localTee(dIdx);
        c.localGet(dstLen).localGet(5).call(owner.fnCheckBounds);
        if (ek == PrimitiveKind.NONE) {
            c.localGet(0).localGet(val).localGet(5).call(owner.fnCheckRefStore);
        }
        c.localGet(dstArr).localGet(dIdx).localGet(val).arraySet(backingType);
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

    int ensureGetU16LE() {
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
        emitRawGetU16LE(c, i8Arr, 0, 1);
        return fnGetU16LE;
    }

    int ensureGetI32LE() {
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
        emitRawGetI32LE(c, i8Arr, 0, 1, 0);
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

    int ensureGetI64LE() {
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
        emitRawGetI64LE(c, i8Arr, 0, 1);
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

    int ensureSetI16LE() {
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
        emitRawSetI16LE(c, i8Arr, 0, 1, 2);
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

    int ensureSetI32LE() {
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
        emitRawSetI32LE(c, i8Arr, 0, 1, 0, 2);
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

    int ensureSetI64LE() {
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
        int lo = fn.addLocal("lo", WasmValType.I32, 4);
        int hi = fn.addLocal("hi", WasmValType.I32, 4);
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
        c.localGet(2).op(SimpleOp.I32_WRAP_I64).localSet(lo);
        c.localGet(2).i64Const(32L).op(SimpleOp.I64_SHR_U).op(SimpleOp.I32_WRAP_I64).localSet(hi);
        emitRawSetI32LE(c, i8Arr, 0, 1, 0, lo);
        emitRawSetI32LE(c, i8Arr, 0, 1, 4, hi);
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
