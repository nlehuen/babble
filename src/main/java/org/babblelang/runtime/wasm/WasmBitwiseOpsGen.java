package org.babblelang.runtime.wasm;

import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmInstr;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;

/** Generates dynamic WebAssembly 3.0 bitwise operator helpers ({@code BIP051-I0}). */
final class WasmBitwiseOpsGen {
    private WasmBitwiseOpsGen() {}

    static void emitDynBitwiseBinary(
            WasmTypeSystem ts,
            WasmRuntimeGen rt,
            WasmModule.FuncDef fn,
            String opMethod,
            WasmInstr.SimpleOp i32Op,
            WasmInstr.SimpleOp i64Op,
            boolean allowBool,
            boolean shift) {
        WasmCodeBuilder c = fn.code();
        int ra = fn.addLocal("ra", WasmValType.I32, 5);
        int rb = fn.addLocal("rb", WasmValType.I32, 5);
        int opFn = fn.addLocal("opFn", WasmValType.refNull(ts.opFnSigType), 5);

        c.localGet(0)
                .refTest(ts.objectType)
                .if_()
                .localGet(0)
                .refCast(ts.objectType)
                .structGet(ts.objectType, 0)
                .structGet(ts.vtableType, 11)
                .localTee(opFn)
                .refIsNull()
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .localGet(0)
                .refCast(ts.objectType);
        rt.emitStringLit(c, opMethod);
        c.localGet(1).localGet(opFn).refAsNonNull().callRef(ts.opFnSigType).return_().end().end();

        if (allowBool) {
            c.localGet(0)
                    .refTest(ts.boxBoolType)
                    .localGet(1)
                    .refTest(ts.boxBoolType)
                    .op(WasmInstr.SimpleOp.I32_AND)
                    .if_()
                    .localGet(0)
                    .refCast(ts.boxBoolType)
                    .structGet(ts.boxBoolType, 0)
                    .localGet(1)
                    .refCast(ts.boxBoolType)
                    .structGet(ts.boxBoolType, 0)
                    .op(i32Op)
                    .call(rt.fnBoxBool)
                    .return_()
                    .end();
        }

        c.localGet(0).call(rt.fnNumRank).localSet(ra);
        c.localGet(ra)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .localGet(ra)
                .i32Const(3)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .op(WasmInstr.SimpleOp.I32_OR)
                .if_();
        rt.emitStringLit(c, "Not an integer: ");
        c.localGet(2).call(rt.fnStrConcat).localGet(4).call(rt.fnThrowMsg).unreachable().end();

        c.localGet(1).call(rt.fnNumRank).localSet(rb);
        c.localGet(rb)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .localGet(rb)
                .i32Const(3)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .op(WasmInstr.SimpleOp.I32_OR)
                .if_();
        rt.emitStringLit(c, "Not an integer: ");
        c.localGet(3).call(rt.fnStrConcat).localGet(4).call(rt.fnThrowMsg).unreachable().end();

        if (shift) {
            c.localGet(ra).i32Const(2).op(WasmInstr.SimpleOp.I32_LE_S);
        } else {
            c.localGet(ra)
                    .i32Const(2)
                    .op(WasmInstr.SimpleOp.I32_LE_S)
                    .localGet(rb)
                    .i32Const(2)
                    .op(WasmInstr.SimpleOp.I32_LE_S)
                    .op(WasmInstr.SimpleOp.I32_AND);
        }
        c.if_()
                .localGet(0)
                .refAsNonNull()
                .call(rt.fnNumAsLong)
                .op(WasmInstr.SimpleOp.I32_WRAP_I64)
                .localGet(1)
                .refAsNonNull()
                .call(rt.fnNumAsLong)
                .op(WasmInstr.SimpleOp.I32_WRAP_I64)
                .op(i32Op)
                .call(rt.fnBoxInt)
                .return_()
                .end();

        c.localGet(0)
                .refAsNonNull()
                .call(rt.fnNumAsLong)
                .localGet(1)
                .refAsNonNull()
                .call(rt.fnNumAsLong)
                .op(i64Op)
                .call(rt.fnBoxLong);
    }

    static void emitDynBitNot(WasmTypeSystem ts, WasmRuntimeGen rt, WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int r = fn.addLocal("r", WasmValType.I32, 3);
        int opFn = fn.addLocal("opFn", WasmValType.refNull(ts.opFnSigType), 3);

        c.localGet(0)
                .refTest(ts.objectType)
                .if_()
                .localGet(0)
                .refCast(ts.objectType)
                .structGet(ts.objectType, 0)
                .structGet(ts.vtableType, 11)
                .localTee(opFn)
                .refIsNull()
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .localGet(0)
                .refCast(ts.objectType);
        rt.emitStringLit(c, "bitNot");
        c.refNull(ts.anyType)
                .localGet(opFn)
                .refAsNonNull()
                .callRef(ts.opFnSigType)
                .return_()
                .end()
                .end();

        c.localGet(0).call(rt.fnNumRank).localSet(r);
        c.localGet(r)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .localGet(r)
                .i32Const(3)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .op(WasmInstr.SimpleOp.I32_OR)
                .if_();
        rt.emitStringLit(c, "Not an integer: ");
        c.localGet(1).call(rt.fnStrConcat).localGet(2).call(rt.fnThrowMsg).unreachable().end();

        c.localGet(r)
                .i32Const(2)
                .op(WasmInstr.SimpleOp.I32_LE_S)
                .if_()
                .localGet(0)
                .refAsNonNull()
                .call(rt.fnNumAsLong)
                .op(WasmInstr.SimpleOp.I32_WRAP_I64)
                .i32Const(-1)
                .op(WasmInstr.SimpleOp.I32_XOR)
                .call(rt.fnBoxInt)
                .return_()
                .end();

        c.localGet(0)
                .refAsNonNull()
                .call(rt.fnNumAsLong)
                .i64Const(-1L)
                .op(WasmInstr.SimpleOp.I64_XOR)
                .call(rt.fnBoxLong);
    }
}
