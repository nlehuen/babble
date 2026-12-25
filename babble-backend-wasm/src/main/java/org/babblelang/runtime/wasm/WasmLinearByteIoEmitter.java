package org.babblelang.runtime.wasm;

import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmFuncEmitter;
import org.babblelang.backend.wasm.WasmInstr.MemOpKind;
import org.babblelang.backend.wasm.WasmInstr.SimpleOp;
import org.babblelang.backend.wasm.WasmProgramLinker;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.runtime.wasm.WasmLinearArrayEmitter.LinearArraySlot;

/**
 * {@code BIP089-D7} / {@code BIP089-D10}: Typed multi-byte little-endian and big-endian binary
 * reads/writes on linear-memory {@code array of byte} and {@code slice of byte} slots.
 */
final class WasmLinearByteIoEmitter {
    private WasmLinearByteIoEmitter() {}

    static void emitByteBinaryRead(
            WasmFuncEmitter fe,
            HirExpr.Intrinsic in,
            HirIntrinsic.ArrayOp op,
            LinearArraySlot slot,
            int mem) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        WasmProgramLinker linker = fe.linker();
        int line = in.meta().line();
        int width = byteOpWidth(op.kind());
        int off = ctx.newLocal("$lbOff", WasmValType.I32);
        fe.emitAs(in.args().get(0), PrimitiveKind.INT);
        c.localSet(off);
        if (!op.inBounds()) {
            emitByteWidthCheck(linker, c, off, width, slot.lenLocal(), line);
        }
        int addr = ctx.newLocal("$lbAddr", WasmValType.I32);
        c.localGet(slot.ptrLocal()).localGet(off).op(SimpleOp.I32_ADD).localSet(addr);
        switch (op.kind()) {
            case GET_U8 -> {
                c.localGet(addr).memOp(MemOpKind.I32_LOAD8_U, 0, 0, mem);
                ctx.stackKind = PrimitiveKind.INT;
            }
            case GET_U16_LE -> {
                c.localGet(addr).memOp(MemOpKind.I32_LOAD16_U, 0, 0, mem);
                ctx.stackKind = PrimitiveKind.INT;
            }
            case GET_I16_LE -> {
                c.localGet(addr).memOp(MemOpKind.I32_LOAD16_S, 0, 0, mem);
                ctx.stackKind = PrimitiveKind.INT;
            }
            case GET_I32_LE -> {
                c.localGet(addr).i32Load(0, 0, mem);
                ctx.stackKind = PrimitiveKind.INT;
            }
            case GET_I64_LE -> {
                c.localGet(addr).i64Load(0, 0, mem);
                ctx.stackKind = PrimitiveKind.LONG;
            }
            case GET_F32_LE -> {
                c.localGet(addr).memOp(MemOpKind.F32_LOAD, 0, 0, mem);
                ctx.stackKind = PrimitiveKind.FLOAT;
            }
            case GET_F64_LE -> {
                c.localGet(addr).memOp(MemOpKind.F64_LOAD, 0, 0, mem);
                ctx.stackKind = PrimitiveKind.DOUBLE;
            }
            case GET_U16_BE -> {
                emitLoadU16BE(c, addr, mem);
                ctx.stackKind = PrimitiveKind.INT;
            }
            case GET_I16_BE -> {
                emitLoadU16BE(c, addr, mem);
                c.op(SimpleOp.I32_EXTEND16_S);
                ctx.stackKind = PrimitiveKind.INT;
            }
            case GET_I32_BE -> {
                emitLoadI32BE(c, addr, mem);
                ctx.stackKind = PrimitiveKind.INT;
            }
            case GET_I64_BE -> {
                emitLoadI64BE(c, addr, mem);
                ctx.stackKind = PrimitiveKind.LONG;
            }
            case GET_F32_BE -> {
                emitLoadI32BE(c, addr, mem);
                c.op(SimpleOp.F32_REINTERPRET_I32);
                ctx.stackKind = PrimitiveKind.FLOAT;
            }
            case GET_F64_BE -> {
                emitLoadI64BE(c, addr, mem);
                c.op(SimpleOp.F64_REINTERPRET_I64);
                ctx.stackKind = PrimitiveKind.DOUBLE;
            }
            default -> throw new IllegalStateException("Unexpected read op: " + op.kind());
        }
    }

    static void emitByteBinaryWrite(
            WasmFuncEmitter fe,
            HirExpr.Intrinsic in,
            HirIntrinsic.ArrayOp op,
            LinearArraySlot slot,
            int mem) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        WasmProgramLinker linker = fe.linker();
        WasmTypeSystem ts = linker.types();
        int line = in.meta().line();
        int width = byteOpWidth(op.kind());
        int off = ctx.newLocal("$lbOff", WasmValType.I32);
        fe.emitAs(in.args().get(0), PrimitiveKind.INT);
        c.localSet(off);

        PrimitiveKind valKind =
                switch (op.kind()) {
                    case SET_I64_LE, SET_I64_BE -> PrimitiveKind.LONG;
                    case SET_F32_LE, SET_F32_BE -> PrimitiveKind.FLOAT;
                    case SET_F64_LE, SET_F64_BE -> PrimitiveKind.DOUBLE;
                    default -> PrimitiveKind.INT;
                };
        int val = ctx.newLocal("$lbVal", ts.valTypeFor(valKind));
        fe.emitAs(in.args().get(1), valKind);
        c.localSet(val);

        if (!op.inBounds()) {
            boolean prefixWrite =
                    op.kind() == LoweringTargets.ArrayOpKind.SET_I16_LE
                            || op.kind() == LoweringTargets.ArrayOpKind.SET_I32_LE
                            || op.kind() == LoweringTargets.ArrayOpKind.SET_I64_LE;
            if (prefixWrite) {
                emitLePrefixWriteOnOob(
                        ctx,
                        linker,
                        c,
                        slot,
                        off,
                        val,
                        valKind == PrimitiveKind.LONG,
                        width,
                        mem,
                        line);
            } else {
                emitByteWidthCheck(linker, c, off, width, slot.lenLocal(), line);
            }
        }
        int addr = ctx.newLocal("$lbAddr", WasmValType.I32);
        c.localGet(slot.ptrLocal()).localGet(off).op(SimpleOp.I32_ADD).localSet(addr);
        switch (op.kind()) {
            case SET_I16_LE ->
                    c.localGet(addr).localGet(val).memOp(MemOpKind.I32_STORE16, 0, 0, mem);
            case SET_I32_LE -> c.localGet(addr).localGet(val).i32Store(0, 0, mem);
            case SET_I64_LE -> c.localGet(addr).localGet(val).i64Store(0, 0, mem);
            case SET_F32_LE -> c.localGet(addr).localGet(val).memOp(MemOpKind.F32_STORE, 0, 0, mem);
            case SET_F64_LE -> c.localGet(addr).localGet(val).memOp(MemOpKind.F64_STORE, 0, 0, mem);
            case SET_I16_BE -> {
                c.localGet(addr)
                        .localGet(val)
                        .i32Const(8)
                        .op(SimpleOp.I32_SHR_U)
                        .memOp(MemOpKind.I32_STORE8, 0, 0, mem);
                c.localGet(addr).localGet(val).memOp(MemOpKind.I32_STORE8, 0, 1, mem);
            }
            case SET_I32_BE -> emitStoreI32BE(c, addr, val, mem);
            case SET_I64_BE -> emitStoreI64BE(c, addr, val, mem);
            case SET_F32_BE -> {
                int bits = ctx.newLocal("$lbF32B", WasmValType.I32);
                c.localGet(val).op(SimpleOp.I32_REINTERPRET_F32).localSet(bits);
                emitStoreI32BE(c, addr, bits, mem);
            }
            case SET_F64_BE -> {
                int bits = ctx.newLocal("$lbF64B", WasmValType.I64);
                c.localGet(val).op(SimpleOp.I64_REINTERPRET_F64).localSet(bits);
                emitStoreI64BE(c, addr, bits, mem);
            }
            default -> throw new IllegalStateException("Unexpected write op: " + op.kind());
        }
        c.refNull(ts.anyType);
        ctx.stackKind = PrimitiveKind.NONE;
    }

    private static void emitLoadU16BE(WasmCodeBuilder c, int addr, int mem) {
        c.localGet(addr)
                .memOp(MemOpKind.I32_LOAD8_U, 0, 0, mem)
                .i32Const(8)
                .op(SimpleOp.I32_SHL)
                .localGet(addr)
                .memOp(MemOpKind.I32_LOAD8_U, 0, 1, mem)
                .op(SimpleOp.I32_OR);
    }

    private static void emitLoadI32BE(WasmCodeBuilder c, int addr, int mem) {
        c.localGet(addr)
                .memOp(MemOpKind.I32_LOAD8_U, 0, 0, mem)
                .i32Const(24)
                .op(SimpleOp.I32_SHL)
                .localGet(addr)
                .memOp(MemOpKind.I32_LOAD8_U, 0, 1, mem)
                .i32Const(16)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_OR)
                .localGet(addr)
                .memOp(MemOpKind.I32_LOAD8_U, 0, 2, mem)
                .i32Const(8)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_OR)
                .localGet(addr)
                .memOp(MemOpKind.I32_LOAD8_U, 0, 3, mem)
                .op(SimpleOp.I32_OR);
    }

    private static void emitLoadI64BE(WasmCodeBuilder c, int addr, int mem) {
        emitLoadI32BE(c, addr, mem);
        c.op(SimpleOp.I64_EXTEND_I32_U).i64Const(32).op(SimpleOp.I64_SHL);
        c.localGet(addr)
                .memOp(MemOpKind.I32_LOAD8_U, 0, 4, mem)
                .i32Const(24)
                .op(SimpleOp.I32_SHL)
                .localGet(addr)
                .memOp(MemOpKind.I32_LOAD8_U, 0, 5, mem)
                .i32Const(16)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_OR)
                .localGet(addr)
                .memOp(MemOpKind.I32_LOAD8_U, 0, 6, mem)
                .i32Const(8)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_OR)
                .localGet(addr)
                .memOp(MemOpKind.I32_LOAD8_U, 0, 7, mem)
                .op(SimpleOp.I32_OR)
                .op(SimpleOp.I64_EXTEND_I32_U)
                .op(SimpleOp.I64_OR);
    }

    private static void emitStoreI32BE(WasmCodeBuilder c, int addr, int val, int mem) {
        c.localGet(addr)
                .localGet(val)
                .i32Const(24)
                .op(SimpleOp.I32_SHR_U)
                .memOp(MemOpKind.I32_STORE8, 0, 0, mem);
        c.localGet(addr)
                .localGet(val)
                .i32Const(16)
                .op(SimpleOp.I32_SHR_U)
                .memOp(MemOpKind.I32_STORE8, 0, 1, mem);
        c.localGet(addr)
                .localGet(val)
                .i32Const(8)
                .op(SimpleOp.I32_SHR_U)
                .memOp(MemOpKind.I32_STORE8, 0, 2, mem);
        c.localGet(addr).localGet(val).memOp(MemOpKind.I32_STORE8, 0, 3, mem);
    }

    private static void emitStoreI64BE(WasmCodeBuilder c, int addr, int val, int mem) {
        for (int b = 0; b < 8; b++) {
            int shift = (7 - b) * 8;
            c.localGet(addr).localGet(val);
            if (shift > 0) c.i64Const(shift).op(SimpleOp.I64_SHR_U);
            c.op(SimpleOp.I32_WRAP_I64).memOp(MemOpKind.I32_STORE8, 0, b, mem);
        }
    }

    private static void emitLePrefixWriteOnOob(
            WasmFuncEmitter.EmitCtx ctx,
            WasmProgramLinker linker,
            WasmCodeBuilder c,
            LinearArraySlot slot,
            int off,
            int val,
            boolean isLong,
            int width,
            int mem,
            int line) {
        c.localGet(off)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .localGet(off)
                .localGet(slot.lenLocal())
                .i32Const(width)
                .op(SimpleOp.I32_SUB)
                .op(SimpleOp.I32_GT_S)
                .op(SimpleOp.I32_OR)
                .if_();
        int k = ctx.newLocal("$lbK", WasmValType.I32);
        c.localGet(off).i32Const(0).op(SimpleOp.I32_GE_S).if_();
        c.i32Const(0).localSet(k);
        c.block().loop();
        c.localGet(k).i32Const(width).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(off)
                .localGet(k)
                .op(SimpleOp.I32_ADD)
                .localGet(slot.lenLocal())
                .op(SimpleOp.I32_GE_S)
                .brIf(1);
        c.localGet(slot.ptrLocal())
                .localGet(off)
                .localGet(k)
                .op(SimpleOp.I32_ADD)
                .op(SimpleOp.I32_ADD);
        if (isLong) {
            c.localGet(val)
                    .localGet(k)
                    .i32Const(3)
                    .op(SimpleOp.I32_SHL)
                    .op(SimpleOp.I64_EXTEND_I32_U)
                    .op(SimpleOp.I64_SHR_U)
                    .op(SimpleOp.I32_WRAP_I64);
        } else {
            c.localGet(val).localGet(k).i32Const(3).op(SimpleOp.I32_SHL).op(SimpleOp.I32_SHR_U);
        }
        c.memOp(MemOpKind.I32_STORE8, 0, 0, mem);
        c.localGet(k).i32Const(1).op(SimpleOp.I32_ADD).localSet(k).br(0);
        c.end().end();
        c.end();
        linker.runtime().emitStringLit(c, "Array index out of bounds");
        c.i32Const(line).call(linker.runtime().fnThrowMsg).unreachable().end();
    }

    private static void emitByteWidthCheck(
            WasmProgramLinker linker, WasmCodeBuilder c, int off, int width, int arrLen, int line) {
        c.localGet(off)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .localGet(off)
                .localGet(arrLen)
                .i32Const(width)
                .op(SimpleOp.I32_SUB)
                .op(SimpleOp.I32_GT_S)
                .op(SimpleOp.I32_OR)
                .if_();
        linker.runtime().emitStringLit(c, "Array index out of bounds");
        c.i32Const(line).call(linker.runtime().fnThrowMsg).unreachable().end();
    }

    private static int byteOpWidth(LoweringTargets.ArrayOpKind kind) {
        return switch (kind) {
            case GET_U8 -> 1;
            case GET_I16_LE, GET_U16_LE, GET_I16_BE, GET_U16_BE, SET_I16_LE, SET_I16_BE -> 2;
            case GET_I32_LE,
                    GET_I32_BE,
                    GET_F32_LE,
                    GET_F32_BE,
                    SET_I32_LE,
                    SET_I32_BE,
                    SET_F32_LE,
                    SET_F32_BE ->
                    4;
            case GET_I64_LE,
                    GET_I64_BE,
                    GET_F64_LE,
                    GET_F64_BE,
                    SET_I64_LE,
                    SET_I64_BE,
                    SET_F64_LE,
                    SET_F64_BE ->
                    8;
            default -> throw new IllegalStateException("Not a byte binary op: " + kind);
        };
    }
}
