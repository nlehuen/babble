package org.babblelang.runtime.wasm;

import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmInstr;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;

/**
 * Runtime WasmGC helpers for boxed and unboxed {@code flagset of E} values ({@code BIP082-D2},
 * {@code BIP082-D3}): deterministic {@code toString}, checked unboxing, and membership testing.
 */
final class WasmFlagSetRuntimeGen {
    private final WasmRuntimeGen rt;
    private final WasmTypeSystem ts;

    WasmFlagSetRuntimeGen(WasmRuntimeGen rt, WasmTypeSystem ts) {
        this.rt = rt;
        this.ts = ts;
    }

    /**
     * {@code format_flagset(bits: i64, bitTable: (ref null $AnyArr)) -> (ref $String)}: formats
     * {@code flagset()} or {@code flagset(A, B)} in ascending bit-index order.
     */
    void emitFormatFlagSet(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int m = fn.addLocal("m", WasmValType.I64, 2);
        int out = fn.addLocal("out", WasmValType.refNull(ts.stringType), 2);
        int first = fn.addLocal("first", WasmValType.I32, 2);
        int tz = fn.addLocal("tz", WasmValType.I32, 2);
        int elem = fn.addLocal("elem", WasmValType.refNull(ts.anyType), 2);
        int tbl = fn.addLocal("tbl", WasmValType.refNull(ts.anyArrType), 2);

        // If bits == 0, return "flagset()" immediately.
        c.localGet(0).op(WasmInstr.SimpleOp.I64_EQZ).if_();
        rt.emitStringLit(c, "flagset()");
        c.return_().end();

        c.localGet(0).localSet(m);
        c.localGet(1).localSet(tbl);
        rt.emitStringLit(c, "flagset(");
        c.localSet(out);
        c.i32Const(1).localSet(first);

        c.block();
        c.loop();
        c.localGet(m).op(WasmInstr.SimpleOp.I64_EQZ).brIf(1);

        // tz = i32.wrap_i64(i64.ctz(m))
        c.localGet(m)
                .op(WasmInstr.SimpleOp.I64_CTZ)
                .op(WasmInstr.SimpleOp.I32_WRAP_I64)
                .localSet(tz);

        // if (!first) out = concat(out, ", ") else first = 0
        c.localGet(first).if_();
        c.i32Const(0).localSet(first);
        c.else_();
        c.localGet(out).refAsNonNull();
        rt.emitStringLit(c, ", ");
        c.call(rt.fnStrConcat).localSet(out);
        c.end();

        // elem = tbl != null && tz < len(tbl) ? tbl[tz] : null
        c.localGet(tbl).refIsNull().if_();
        c.localGet(out)
                .refAsNonNull()
                .localGet(tz)
                .call(rt.fnIntToStr)
                .call(rt.fnStrConcat)
                .localSet(out);
        c.else_();
        c.localGet(tbl).refAsNonNull().localGet(tz).arrayGet(ts.anyArrType).localTee(elem);
        c.refIsNull().if_();
        c.localGet(out)
                .refAsNonNull()
                .localGet(tz)
                .call(rt.fnIntToStr)
                .call(rt.fnStrConcat)
                .localSet(out);
        c.else_();
        c.localGet(out)
                .refAsNonNull()
                .localGet(elem)
                .call(rt.fnFormat)
                .call(rt.fnStrConcat)
                .localSet(out);
        c.end();
        c.end();

        // m = m & (m - 1)
        c.localGet(m)
                .localGet(m)
                .i64Const(1L)
                .op(WasmInstr.SimpleOp.I64_SUB)
                .op(WasmInstr.SimpleOp.I64_AND)
                .localSet(m);
        c.br(0);
        c.end();
        c.end();

        c.localGet(out).refAsNonNull();
        rt.emitStringLit(c, ")");
        c.call(rt.fnStrConcat);
    }

    /**
     * {@code unbox_flagset32/64(val: (ref null $Any), enumClassId: i32, display: (ref $String),
     * line: i32) -> i32|i64}.
     */
    void emitUnboxFlagSet(WasmModule.FuncDef fn, boolean wide) {
        WasmCodeBuilder c = fn.code();
        int fs = fn.addLocal("fs", WasmValType.refNull(ts.boxFlagSetType), 4);

        c.localGet(0).refTest(ts.boxFlagSetType).if_();
        c.localGet(0).refCast(ts.boxFlagSetType).localTee(fs);
        c.structGet(ts.boxFlagSetType, 0).localGet(1).op(WasmInstr.SimpleOp.I32_EQ).if_();
        c.localGet(fs).refAsNonNull().structGet(ts.boxFlagSetType, 1);
        if (!wide) {
            c.op(WasmInstr.SimpleOp.I32_WRAP_I64);
        }
        c.return_().end().end();

        rt.emitStringLit(c, "Type error: expected ");
        c.localGet(2).call(rt.fnStrConcat);
        c.localGet(3).call(rt.fnThrowMsg).unreachable();
    }

    /**
     * {@code flagset_contains(fs: (ref $BoxFlagSet), elem: (ref null $Any)) -> i32}: tests whether
     * {@code elem} is one of the enum constants currently set in {@code fs}.
     */
    void emitFlagSetContains(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int m = fn.addLocal("m", WasmValType.I64, 2);
        int tbl = fn.addLocal("tbl", WasmValType.refNull(ts.anyArrType), 2);
        int tz = fn.addLocal("tz", WasmValType.I32, 2);

        c.localGet(1).refIsNull().if_().i32Const(0).return_().end();
        c.localGet(0).structGet(ts.boxFlagSetType, 1).localTee(m);
        c.op(WasmInstr.SimpleOp.I64_EQZ).if_().i32Const(0).return_().end();
        c.localGet(0).structGet(ts.boxFlagSetType, 3).localTee(tbl);
        c.refIsNull().if_().i32Const(0).return_().end();

        c.block();
        c.loop();
        c.localGet(m).op(WasmInstr.SimpleOp.I64_EQZ).brIf(1);
        c.localGet(m)
                .op(WasmInstr.SimpleOp.I64_CTZ)
                .op(WasmInstr.SimpleOp.I32_WRAP_I64)
                .localSet(tz);
        c.localGet(tbl)
                .refAsNonNull()
                .localGet(tz)
                .arrayGet(ts.anyArrType)
                .localGet(1)
                .refEq()
                .if_()
                .i32Const(1)
                .return_()
                .end();
        c.localGet(m)
                .localGet(m)
                .i64Const(1L)
                .op(WasmInstr.SimpleOp.I64_SUB)
                .op(WasmInstr.SimpleOp.I64_AND)
                .localSet(m);
        c.br(0);
        c.end();
        c.end();
        c.i32Const(0);
    }
}
