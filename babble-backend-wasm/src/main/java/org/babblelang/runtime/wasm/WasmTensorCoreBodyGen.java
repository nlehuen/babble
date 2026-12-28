package org.babblelang.runtime.wasm;

import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmInstr.SimpleOp;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmValType;

/**
 * Function body emitters for tensor factories, readouts, builder, iteration, equality, hashing,
 * formatting, and dynamic type checks ({@code BIP033-I3}/{@code P4}).
 */
final class WasmTensorCoreBodyGen {
    private final WasmTensorCoreGen g;

    WasmTensorCoreBodyGen(WasmTensorCoreGen g) {
        this.g = g;
    }

    void emitZeros(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int sh = fn.addLocal("sh", g.refI32Arr, 2);
        int sz = fn.addLocal("sz", WasmValType.I32, 2);
        c.localGet(1).call(g.fnCloneI32Arr).localTee(sh).call(g.fnTotalSize).localSet(sz);
        c.localGet(0)
                .localGet(sh)
                .localGet(sh)
                .call(g.fnContigStrides)
                .i64Const(0L)
                .i32Const(0)
                .localGet(0)
                .localGet(sz)
                .call(g.fnAllocStorage)
                .structNew(g.ts.tensorType);
    }

    void emitOnes(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int t = fn.addLocal("t", g.refTensor, 2);
        int sz = fn.addLocal("sz", WasmValType.I32, 2);
        int data = fn.addLocal("data", g.refAnyNonNull, 2);
        int i = fn.addLocal("i", WasmValType.I32, 2);
        c.localGet(0).localGet(1).call(g.fnZeros).localTee(t);
        c.structGet(g.ts.tensorType, 5).localSet(data);
        c.localGet(1).call(g.fnTotalSize).localSet(sz);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(sz).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(0).localGet(data).localGet(i).f64Const(1.0).call(g.fnWriteF64);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(t);
    }

    void emitEye(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int t = fn.addLocal("t", g.refTensor, 2);
        int data = fn.addLocal("data", g.refAnyNonNull, 2);
        int rows = fn.addLocal("r", WasmValType.I32, 2);
        int cols = fn.addLocal("c", WasmValType.I32, 2);
        int lim = fn.addLocal("lim", WasmValType.I32, 2);
        int i = fn.addLocal("i", WasmValType.I32, 2);
        c.localGet(0)
                .localGet(1)
                .call(g.fnZeros)
                .localTee(t)
                .structGet(g.ts.tensorType, 5)
                .localSet(data);
        c.localGet(1).i32Const(0).arrayGet(g.ts.i32ArrType).localSet(rows);
        c.localGet(1).i32Const(1).arrayGet(g.ts.i32ArrType).localSet(cols);
        c.localGet(rows)
                .localGet(cols)
                .localGet(rows)
                .localGet(cols)
                .op(SimpleOp.I32_LT_S)
                .select()
                .localSet(lim);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(lim).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(0)
                .localGet(data)
                .localGet(i)
                .localGet(cols)
                .op(SimpleOp.I32_MUL)
                .localGet(i)
                .op(SimpleOp.I32_ADD)
                .f64Const(1.0)
                .call(g.fnWriteF64);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(t);
    }

    void emitFull(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int t = fn.addLocal("t", g.refTensor, 3);
        int sz = fn.addLocal("sz", WasmValType.I32, 3);
        int data = fn.addLocal("data", g.refAnyNonNull, 3);
        int i = fn.addLocal("i", WasmValType.I32, 3);
        c.localGet(0)
                .localGet(2)
                .call(g.fnZeros)
                .localTee(t)
                .structGet(g.ts.tensorType, 5)
                .localSet(data);
        c.localGet(2).call(g.fnTotalSize).localSet(sz);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(sz).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(0).localGet(data).localGet(i).localGet(1).call(g.fnWriteBoxed);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(t);
    }

    void emitOf(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int effSh = fn.addLocal("effSh", g.refI32Arr, 4);
        int shLen = fn.addLocal("shLen", WasmValType.I32, 4);
        int knownProd = fn.addLocal("knownProd", WasmValType.I32, 4);
        int negIdx = fn.addLocal("negIdx", WasmValType.I32, 4);
        int subSh = fn.addLocal("subSh", WasmValType.refNull(g.ts.i32ArrType), 4);
        int t = fn.addLocal("t", g.refTensor, 4);
        int data = fn.addLocal("data", g.refAnyNonNull, 4);
        int i = fn.addLocal("i", WasmValType.I32, 4);
        int n = fn.addLocal("n", WasmValType.I32, 4);
        int sub = fn.addLocal("sub", WasmValType.refNull(g.ts.tensorType), 4);
        int subSz = fn.addLocal("subSz", WasmValType.I32, 4);
        int subCoords = fn.addLocal("subCoords", WasmValType.refNull(g.ts.i32ArrType), 4);
        int j = fn.addLocal("j", WasmValType.I32, 4);
        int pos = fn.addLocal("pos", WasmValType.I32, 4);
        c.localGet(1).call(g.fnCloneI32Arr).localTee(effSh).arrayLen().localSet(shLen);
        c.localGet(2).arrayLen().localSet(n);
        // Infer -1 (dyn) dimensions from vals / sub0 before allocating storage
        c.localGet(3).if_();
        c.localGet(shLen).i32Const(0).op(SimpleOp.I32_GT_S).if_();
        c.localGet(effSh)
                .i32Const(0)
                .arrayGet(g.ts.i32ArrType)
                .i32Const(-1)
                .op(SimpleOp.I32_EQ)
                .if_();
        c.localGet(effSh).i32Const(0).localGet(n).arraySet(g.ts.i32ArrType);
        c.end();
        c.localGet(n).i32Const(0).op(SimpleOp.I32_GT_S).if_();
        c.localGet(2)
                .i32Const(0)
                .arrayGet(g.ts.anyArrType)
                .refCast(g.ts.tensorType)
                .structGet(g.ts.tensorType, 1)
                .localSet(subSh);
        c.i32Const(1).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(shLen).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(effSh)
                .localGet(i)
                .arrayGet(g.ts.i32ArrType)
                .i32Const(-1)
                .op(SimpleOp.I32_EQ)
                .localGet(i)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .localGet(subSh)
                .refAsNonNull()
                .arrayLen()
                .op(SimpleOp.I32_LT_S)
                .op(SimpleOp.I32_AND)
                .if_();
        c.localGet(effSh)
                .localGet(i)
                .localGet(subSh)
                .refAsNonNull()
                .localGet(i)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .arrayGet(g.ts.i32ArrType)
                .arraySet(g.ts.i32ArrType);
        c.end();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.end();
        c.end();
        c.else_();
        c.i32Const(1).localSet(knownProd);
        c.i32Const(-1).localSet(negIdx);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(shLen).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(effSh).localGet(i).arrayGet(g.ts.i32ArrType).localTee(j);
        c.i32Const(-1).op(SimpleOp.I32_EQ).if_();
        c.localGet(negIdx).i32Const(0).op(SimpleOp.I32_LT_S).if_();
        c.localGet(i).localSet(negIdx);
        c.end();
        c.else_();
        c.localGet(j).i32Const(0).op(SimpleOp.I32_GE_S).if_();
        c.localGet(knownProd).localGet(j).op(SimpleOp.I32_MUL).localSet(knownProd);
        c.end();
        c.end();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(negIdx)
                .i32Const(0)
                .op(SimpleOp.I32_GE_S)
                .localGet(knownProd)
                .i32Const(0)
                .op(SimpleOp.I32_GT_S)
                .op(SimpleOp.I32_AND)
                .if_();
        c.localGet(effSh)
                .localGet(negIdx)
                .localGet(n)
                .localGet(knownProd)
                .op(SimpleOp.I32_DIV_S)
                .arraySet(g.ts.i32ArrType);
        c.end();
        c.end();
        c.localGet(0)
                .localGet(effSh)
                .call(g.fnZeros)
                .localTee(t)
                .structGet(g.ts.tensorType, 5)
                .localSet(data);
        c.localGet(3).if_();
        // Nested: vals are sub-tensors stacked along axis 0
        c.i32Const(0).localSet(pos);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(n).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(2).localGet(i).arrayGet(g.ts.anyArrType).refCast(g.ts.tensorType).localSet(sub);
        c.localGet(sub)
                .refAsNonNull()
                .structGet(g.ts.tensorType, 1)
                .call(g.fnTotalSize)
                .localSet(subSz);
        c.localGet(sub)
                .refAsNonNull()
                .structGet(g.ts.tensorType, 1)
                .arrayLen()
                .arrayNewDefault(g.ts.i32ArrType)
                .localSet(subCoords);
        c.i32Const(0).localSet(j);
        c.block().loop();
        c.localGet(j).localGet(subSz).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(0)
                .localGet(data)
                .localGet(pos)
                .localGet(sub)
                .refAsNonNull()
                .structGet(g.ts.tensorType, 0)
                .localGet(sub)
                .refAsNonNull()
                .structGet(g.ts.tensorType, 5)
                .localGet(subCoords)
                .refAsNonNull()
                .localGet(sub)
                .refAsNonNull()
                .structGet(g.ts.tensorType, 2)
                .localGet(sub)
                .refAsNonNull()
                .structGet(g.ts.tensorType, 3)
                .call(g.fnFlatOffset)
                .call(g.fnReadBoxed)
                .call(g.fnWriteBoxed);
        c.localGet(pos).i32Const(1).op(SimpleOp.I32_ADD).localSet(pos);
        c.localGet(subCoords)
                .refAsNonNull()
                .localGet(sub)
                .refAsNonNull()
                .structGet(g.ts.tensorType, 1)
                .call(g.fnIncCoords)
                .drop();
        c.localGet(j).i32Const(1).op(SimpleOp.I32_ADD).localSet(j).br(0);
        c.end().end();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.else_();
        // Flat scalar values
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(n).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(0)
                .localGet(data)
                .localGet(i)
                .localGet(2)
                .localGet(i)
                .arrayGet(g.ts.anyArrType)
                .call(g.fnWriteBoxed);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.end();
        c.localGet(t);
    }

    void emitArange(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int len = fn.addLocal("len", WasmValType.I32, 3);
        int sh = fn.addLocal("sh", g.refI32Arr, 3);
        int t = fn.addLocal("t", g.refTensor, 3);
        int data = fn.addLocal("data", WasmValType.refNull(g.ts.i32ArrType), 3);
        int i = fn.addLocal("i", WasmValType.I32, 3);
        c.localGet(2).i32Const(0).op(SimpleOp.I32_LE_S).if_();
        g.rt.emitStringLit(c, "arange step must be > 0, got ");
        c.localGet(2)
                .call(g.rt.fnIntToStr)
                .call(g.rt.fnStrConcat)
                .i32Const(0)
                .call(g.rt.fnThrowMsg)
                .unreachable();
        c.end();
        // count = step > 0 ? max(0, (end - start + step - 1) / step) : max(0, (start - end - step -
        // 1) / -step)
        c.localGet(2).i32Const(0).op(SimpleOp.I32_GT_S).if_();
        c.localGet(1).localGet(0).op(SimpleOp.I32_LE_S).if_();
        c.i32Const(0).localSet(len);
        c.else_();
        c.localGet(1)
                .localGet(0)
                .op(SimpleOp.I32_SUB)
                .localGet(2)
                .op(SimpleOp.I32_ADD)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .localGet(2)
                .op(SimpleOp.I32_DIV_S)
                .localSet(len);
        c.end();
        c.else_();
        c.localGet(0).localGet(1).op(SimpleOp.I32_LE_S).if_();
        c.i32Const(0).localSet(len);
        c.else_();
        c.localGet(0)
                .localGet(1)
                .op(SimpleOp.I32_SUB)
                .localGet(2)
                .op(SimpleOp.I32_SUB)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .i32Const(0)
                .localGet(2)
                .op(SimpleOp.I32_SUB)
                .op(SimpleOp.I32_DIV_S)
                .localSet(len);
        c.end();
        c.end();
        c.localGet(len).arrayNewFixed(g.ts.i32ArrType, 1).localSet(sh);
        c.i32Const(WasmTensorCoreGen.DT_INT).localGet(sh).call(g.fnZeros).localTee(t);
        c.structGet(g.ts.tensorType, 5).refCast(g.ts.i32ArrType).localSet(data);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(len).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(data)
                .refAsNonNull()
                .localGet(i)
                .localGet(0)
                .localGet(i)
                .localGet(2)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .arraySet(g.ts.i32ArrType);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(t);
    }

    void emitRand(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int t = fn.addLocal("t", g.refTensor, 3);
        int data = fn.addLocal("data", g.refAnyNonNull, 3);
        int sz = fn.addLocal("sz", WasmValType.I32, 3);
        int state = fn.addLocal("state", WasmValType.I64, 3);
        int z = fn.addLocal("z", WasmValType.I64, 3);
        int i = fn.addLocal("i", WasmValType.I32, 3);
        c.localGet(0)
                .localGet(1)
                .call(g.fnZeros)
                .localTee(t)
                .structGet(g.ts.tensorType, 5)
                .localSet(data);
        c.localGet(1).call(g.fnTotalSize).localSet(sz);
        c.localGet(2).refIsNull().if_();
        c.i64Const(0x9E3779B97F4A7C15L).localSet(state);
        c.else_();
        c.localGet(2).refAsNonNull().call(g.rt.fnNumAsLong).localSet(state);
        c.end();
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(sz).op(SimpleOp.I32_GE_S).brIf(1);
        // SplitMix64 step -> uniform [0, 1)
        c.localGet(state)
                .i64Const(0x9E3779B97F4A7C15L)
                .op(SimpleOp.I64_ADD)
                .localTee(state)
                .localSet(z);
        c.localGet(z)
                .localGet(z)
                .i64Const(30L)
                .op(SimpleOp.I64_SHR_U)
                .op(SimpleOp.I64_XOR)
                .i64Const(0xBF58476D1CE4E5B9L)
                .op(SimpleOp.I64_MUL)
                .localSet(z);
        c.localGet(z)
                .localGet(z)
                .i64Const(27L)
                .op(SimpleOp.I64_SHR_U)
                .op(SimpleOp.I64_XOR)
                .i64Const(0x94D049BB133111EBL)
                .op(SimpleOp.I64_MUL)
                .localSet(z);
        c.localGet(z)
                .localGet(z)
                .i64Const(31L)
                .op(SimpleOp.I64_SHR_U)
                .op(SimpleOp.I64_XOR)
                .localSet(z);
        c.localGet(0)
                .localGet(data)
                .localGet(i)
                .localGet(z)
                .i64Const(11L)
                .op(SimpleOp.I64_SHR_U)
                .op(SimpleOp.F64_CONVERT_I64_S)
                .f64Const(0x1.0p-53)
                .op(SimpleOp.F64_MUL)
                .call(g.fnWriteF64);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(t);
    }

    void emitFromArray(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int dims = fn.addLocal("dims", g.refI32Arr, 4);
        int t = fn.addLocal("t", g.refTensor, 4);
        int data = fn.addLocal("data", g.refAnyNonNull, 4);
        int sz = fn.addLocal("sz", WasmValType.I32, 4);
        int i = fn.addLocal("i", WasmValType.I32, 4);
        // Resolve 1-D dyn shape ([ ] or [-1]) from source Babble array length
        c.localGet(2).localSet(dims);
        c.localGet(dims).arrayLen().i32Const(0).op(SimpleOp.I32_EQ).if_();
        c.localGet(1)
                .refCast(g.ts.arrayBaseType)
                .call(g.arrOps.fnArraySize)
                .arrayNewFixed(g.ts.i32ArrType, 1)
                .localSet(dims);
        c.else_();
        c.localGet(dims)
                .arrayLen()
                .i32Const(1)
                .op(SimpleOp.I32_EQ)
                .if_()
                .localGet(dims)
                .i32Const(0)
                .arrayGet(g.ts.i32ArrType)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .if_()
                .localGet(1)
                .refCast(g.ts.arrayBaseType)
                .call(g.arrOps.fnArraySize)
                .arrayNewFixed(g.ts.i32ArrType, 1)
                .localSet(dims)
                .end()
                .end();
        c.end();
        c.localGet(0)
                .localGet(dims)
                .call(g.fnZeros)
                .localTee(t)
                .structGet(g.ts.tensorType, 5)
                .localSet(data);
        c.localGet(dims).call(g.fnTotalSize).localSet(sz);
        // Validate source array length matches product(dims) (BIP077-D4)
        c.localGet(1)
                .refCast(g.ts.arrayBaseType)
                .call(g.arrOps.fnArraySize)
                .localGet(sz)
                .op(SimpleOp.I32_NE)
                .if_();
        g.rt.emitStringLit(c, "fromUnique length mismatch");
        c.i32Const(0).call(g.rt.fnThrowMsg).unreachable().end();
        // Copy from typed Babble array wrapper into tensor storage
        emitArrayCopyBranch(
                c, g.ts.floatArrayType, g.ts.f32ArrType, WasmTensorCoreGen.DT_FLOAT, data, sz, i);
        emitArrayCopyBranch(
                c, g.ts.doubleArrayType, g.ts.f64ArrType, WasmTensorCoreGen.DT_DOUBLE, data, sz, i);
        emitArrayCopyBranch(
                c, g.ts.intArrayType, g.ts.i32ArrType, WasmTensorCoreGen.DT_INT, data, sz, i);
        emitArrayCopyBranch(
                c, g.ts.longArrayType, g.ts.i64ArrType, WasmTensorCoreGen.DT_LONG, data, sz, i);
        emitArrayCopyBranch(
                c, g.ts.byteArrayType, g.ts.i8ArrType, WasmTensorCoreGen.DT_BYTE, data, sz, i);
        emitArrayCopyBranch(
                c, g.ts.shortArrayType, g.ts.i16ArrType, WasmTensorCoreGen.DT_SHORT, data, sz, i);
        emitArrayCopyBranch(
                c,
                g.ts.float16ArrayType,
                g.ts.i16ArrType,
                WasmTensorCoreGen.DT_FLOAT16,
                data,
                sz,
                i);
        emitArrayCopyBranch(
                c,
                g.ts.bfloat16ArrayType,
                g.ts.i16ArrType,
                WasmTensorCoreGen.DT_BFLOAT16,
                data,
                sz,
                i);
        emitArrayCopyBranch(
                c, g.ts.boolArrayType, g.ts.i8ArrType, WasmTensorCoreGen.DT_BOOL, data, sz, i);
        c.localGet(t);
    }

    void emitArrayCopyBranch(
            WasmCodeBuilder c,
            int wrapType,
            int rawArrType,
            int expectedDt,
            int dataLocal,
            int szLocal,
            int iLocal) {
        c.localGet(1).refTest(wrapType).if_();
        // Check array length == sz
        c.localGet(1)
                .refCast(wrapType)
                .structGet(wrapType, 2)
                .arrayLen()
                .localGet(szLocal)
                .op(SimpleOp.I32_NE)
                .if_();
        g.emitThrow(c, "Tensor.fromArray length mismatch");
        c.end();
        c.localGet(0).i32Const(expectedDt).op(SimpleOp.I32_EQ).if_();
        c.localGet(dataLocal)
                .refCast(rawArrType)
                .i32Const(0)
                .localGet(1)
                .refCast(wrapType)
                .structGet(wrapType, 2)
                .i32Const(0)
                .localGet(szLocal)
                .arrayCopy(rawArrType, rawArrType);
        c.else_();
        // Fallback element-by-element conversion via read/write
        c.i32Const(0).localSet(iLocal);
        c.block().loop();
        c.localGet(iLocal).localGet(szLocal).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(0)
                .localGet(dataLocal)
                .localGet(iLocal)
                .i32Const(expectedDt)
                .localGet(1)
                .refCast(wrapType)
                .structGet(wrapType, 2)
                .localGet(iLocal)
                .call(g.fnReadBoxed)
                .call(g.fnWriteBoxed);
        c.localGet(iLocal).i32Const(1).op(SimpleOp.I32_ADD).localSet(iLocal).br(0);
        c.end().end();
        c.end();
        c.end();
    }

    void emitFromBytes(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int fnFmtCode = g.quant.ensureFormatCodeFromStr();
        int fnDeqF32 = g.quant.ensureDequantBytesToF32();
        int fmtCode = fn.addLocal("fmtCode", WasmValType.I32, 4);
        int t = fn.addLocal("t", WasmValType.refNull(g.ts.tensorType), 4);
        int data =
                fn.addLocal(
                        "data", new WasmValType.Ref(WasmValType.HeapType.Abstract.ANY, true), 4);
        int sz = fn.addLocal("sz", WasmValType.I32, 4);
        int i = fn.addLocal("i", WasmValType.I32, 4);
        int p = fn.addLocal("p", WasmValType.I32, 4);
        int bits = fn.addLocal("bits", WasmValType.I32, 4);
        int bits64 = fn.addLocal("bits64", WasmValType.I64, 4);

        c.localGet(1).call(fnFmtCode).localSet(fmtCode);
        c.localGet(3).call(g.fnTotalSize).localSet(sz);

        if (g.gpuRuntime() != null) {
            WasmGpuRuntimeGen gpu = g.gpuRuntime();
            int fnUploadQuant = gpu.ensureUploadRawQuantBytes(g);
            c.localGet(0).i32Const(WasmTensorCoreGen.DT_FLOAT).op(SimpleOp.I32_EQ);
            WasmGpuQuantGen.emitIsQuantOrHalfFormat(c, fmtCode);
            c.op(SimpleOp.I32_AND)
                    .globalGet(gpu.forceCpuDepthGlobal())
                    .op(SimpleOp.I32_EQZ)
                    .op(SimpleOp.I32_AND)
                    .call(gpu.fnGpuAvailable)
                    .i32Const(0)
                    .op(SimpleOp.I32_NE)
                    .op(SimpleOp.I32_AND)
                    .if_()
                    .localGet(2)
                    .localGet(fmtCode)
                    .localGet(3)
                    .call(fnUploadQuant)
                    .return_()
                    .end();
        }

        // Fast CPU dequantization for DT_FLOAT + (Q4_0..MXFP4 / F16 / BF16)
        c.localGet(0).i32Const(WasmTensorCoreGen.DT_FLOAT).op(SimpleOp.I32_EQ);
        WasmGpuQuantGen.emitIsQuantOrHalfFormat(c, fmtCode);
        c.op(SimpleOp.I32_AND)
                .if_()
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .localGet(3)
                .call(g.fnCloneI32Arr)
                .localGet(3)
                .call(g.fnContigStrides)
                .i64Const(0L)
                .i32Const(0)
                .localGet(fmtCode)
                .localGet(2)
                .localGet(sz)
                .call(fnDeqF32)
                .structNew(g.ts.tensorType)
                .return_()
                .end();

        c.localGet(0)
                .localGet(3)
                .call(g.fnZeros)
                .localTee(t)
                .structGet(g.ts.tensorType, 5)
                .localSet(data);

        // Quantized block formats into non-DT_FLOAT logical dtype
        c.localGet(fmtCode).i32Const(WasmTensorCoreGen.FMT_Q4_0).op(SimpleOp.I32_GE_S).if_();
        int fnDeqElem = g.quant.ensureDequantElem();
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(sz).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(0)
                .localGet(data)
                .refAsNonNull()
                .localGet(i)
                .localGet(fmtCode)
                .localGet(2)
                .localGet(i)
                .call(fnDeqElem)
                .op(SimpleOp.F64_PROMOTE_F32)
                .call(g.fnWriteF64);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(t).refAsNonNull().return_().end();

        // f32
        c.localGet(fmtCode).i32Const(WasmTensorCoreGen.FMT_F32).op(SimpleOp.I32_EQ).if_();
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(sz).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(i).i32Const(2).op(SimpleOp.I32_SHL).localSet(p);
        emitReadLe32(c, 2, p, bits);
        c.localGet(0)
                .localGet(data)
                .refAsNonNull()
                .localGet(i)
                .localGet(bits)
                .op(SimpleOp.F32_REINTERPRET_I32)
                .op(SimpleOp.F64_PROMOTE_F32)
                .call(g.fnWriteF64);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(t).refAsNonNull().return_().end();
        // f64
        c.localGet(fmtCode).i32Const(WasmTensorCoreGen.FMT_F64).op(SimpleOp.I32_EQ).if_();
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(sz).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(i).i32Const(3).op(SimpleOp.I32_SHL).localSet(p);
        emitReadLe64(c, 2, p, bits64);
        c.localGet(0)
                .localGet(data)
                .refAsNonNull()
                .localGet(i)
                .localGet(bits64)
                .op(SimpleOp.F64_REINTERPRET_I64)
                .call(g.fnWriteF64);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(t).refAsNonNull().return_().end();
        // f16
        c.localGet(fmtCode).i32Const(WasmTensorCoreGen.FMT_F16).op(SimpleOp.I32_EQ).if_();
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(sz).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_SHL).localSet(p);
        emitReadLe16(c, 2, p, bits);
        c.localGet(0)
                .localGet(data)
                .refAsNonNull()
                .localGet(i)
                .localGet(bits)
                .call(g.rt.fnF16ToF32)
                .op(SimpleOp.F64_PROMOTE_F32)
                .call(g.fnWriteF64);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(t).refAsNonNull().return_().end();
        // bf16
        c.localGet(fmtCode).i32Const(WasmTensorCoreGen.FMT_BF16).op(SimpleOp.I32_EQ).if_();
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(sz).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_SHL).localSet(p);
        emitReadLe16(c, 2, p, bits);
        c.localGet(0)
                .localGet(data)
                .refAsNonNull()
                .localGet(i)
                .localGet(bits)
                .call(g.rt.fnBf16ToF32)
                .op(SimpleOp.F64_PROMOTE_F32)
                .call(g.fnWriteF64);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(t).refAsNonNull().return_().end();
        // i64
        c.localGet(fmtCode).i32Const(WasmTensorCoreGen.FMT_I64).op(SimpleOp.I32_EQ).if_();
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(sz).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(i).i32Const(3).op(SimpleOp.I32_SHL).localSet(p);
        emitReadLe64(c, 2, p, bits64);
        c.localGet(0).localGet(data).refAsNonNull().localGet(i).localGet(bits64).call(g.fnWriteI64);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(t).refAsNonNull().return_().end();
        // i32
        c.localGet(fmtCode).i32Const(WasmTensorCoreGen.FMT_I32).op(SimpleOp.I32_EQ).if_();
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(sz).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(i).i32Const(2).op(SimpleOp.I32_SHL).localSet(p);
        emitReadLe32(c, 2, p, bits);
        c.localGet(0)
                .localGet(data)
                .refAsNonNull()
                .localGet(i)
                .localGet(bits)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .call(g.fnWriteI64);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(t).refAsNonNull().return_().end();
        // i16
        c.localGet(fmtCode).i32Const(WasmTensorCoreGen.FMT_I16).op(SimpleOp.I32_EQ).if_();
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(sz).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_SHL).localSet(p);
        emitReadLe16(c, 2, p, bits);
        c.localGet(0)
                .localGet(data)
                .refAsNonNull()
                .localGet(i)
                .localGet(bits)
                .op(SimpleOp.I32_EXTEND16_S)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .call(g.fnWriteI64);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(t).refAsNonNull().return_().end();
        // i8 fallback
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(sz).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(0)
                .localGet(data)
                .refAsNonNull()
                .localGet(i)
                .localGet(2)
                .localGet(i)
                .arrayGetS(g.ts.i8ArrType)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .call(g.fnWriteI64);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(t).refAsNonNull();
    }

    void emitFmtMatch(WasmCodeBuilder c, int fmtLocal, String lower, String upper) {
        c.localGet(fmtLocal);
        g.rt.emitStringLit(c, lower);
        c.call(g.rt.fnStrEq);
        c.localGet(fmtLocal);
        g.rt.emitStringLit(c, upper);
        c.call(g.rt.fnStrEq).op(SimpleOp.I32_OR);
    }

    void emitReadLe16(WasmCodeBuilder c, int bytesLocal, int posLocal, int dstLocal) {
        c.localGet(bytesLocal).localGet(posLocal).arrayGetU(g.ts.i8ArrType);
        c.localGet(bytesLocal)
                .localGet(posLocal)
                .i32Const(1)
                .op(SimpleOp.I32_ADD)
                .arrayGetU(g.ts.i8ArrType)
                .i32Const(8)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_OR)
                .localSet(dstLocal);
    }

    void emitReadLe32(WasmCodeBuilder c, int bytesLocal, int posLocal, int dstLocal) {
        c.localGet(bytesLocal).localGet(posLocal).arrayGetU(g.ts.i8ArrType);
        for (int b = 1; b < 4; b++) {
            c.localGet(bytesLocal)
                    .localGet(posLocal)
                    .i32Const(b)
                    .op(SimpleOp.I32_ADD)
                    .arrayGetU(g.ts.i8ArrType)
                    .i32Const(b * 8)
                    .op(SimpleOp.I32_SHL)
                    .op(SimpleOp.I32_OR);
        }
        c.localSet(dstLocal);
    }

    void emitReadLe64(WasmCodeBuilder c, int bytesLocal, int posLocal, int dstLocal) {
        c.localGet(bytesLocal)
                .localGet(posLocal)
                .arrayGetU(g.ts.i8ArrType)
                .op(SimpleOp.I64_EXTEND_I32_U);
        for (int b = 1; b < 8; b++) {
            c.localGet(bytesLocal)
                    .localGet(posLocal)
                    .i32Const(b)
                    .op(SimpleOp.I32_ADD)
                    .arrayGetU(g.ts.i8ArrType)
                    .op(SimpleOp.I64_EXTEND_I32_U)
                    .i64Const(b * 8L)
                    .op(SimpleOp.I64_SHL)
                    .op(SimpleOp.I64_OR);
        }
        c.localSet(dstLocal);
    }

    void emitShapeList(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        c.globalGet(g.arrOps.gTdInt)
                .refAsNonNull()
                .i32Const(0)
                .localGet(0)
                .structGet(g.ts.tensorType, 1)
                .call(g.fnCloneI32Arr)
                .structNew(g.ts.intArrayType);
    }

    void emitDtypeName(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        String[] names = {
            "float", "double", "float16", "bfloat16", "byte", "short", "int", "long", "bool"
        };
        for (int k = 0; k < names.length - 1; k++) {
            c.localGet(0).i32Const(k).op(SimpleOp.I32_EQ).if_();
            g.rt.emitStringLit(c, names[k]);
            c.return_().end();
        }
        g.rt.emitStringLit(c, names[names.length - 1]);
    }

    void emitGet(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int sh = fn.addLocal("sh", g.refI32Arr, 2);
        int st = fn.addLocal("st", g.refI64Arr, 2);
        int rank = fn.addLocal("rank", WasmValType.I32, 2);
        int off = fn.addLocal("off", WasmValType.I64, 2);
        int i = fn.addLocal("i", WasmValType.I32, 2);
        int idx = fn.addLocal("idx", WasmValType.I32, 2);
        int rawIdx = fn.addLocal("rawIdx", WasmValType.I32, 2);
        int dim = fn.addLocal("dim", WasmValType.I32, 2);
        c.localGet(0).structGet(g.ts.tensorType, 1).localTee(sh).arrayLen().localSet(rank);
        c.localGet(1).arrayLen().localGet(rank).op(SimpleOp.I32_NE).if_();
        g.emitThrow(c, "Tensor.get index count mismatch");
        c.end();
        c.localGet(0).structGet(g.ts.tensorType, 2).localSet(st);
        c.localGet(0).structGet(g.ts.tensorType, 3).localSet(off);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(rank).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(1).localGet(i).arrayGet(g.ts.i32ArrType).localTee(rawIdx).localSet(idx);
        c.localGet(sh).localGet(i).arrayGet(g.ts.i32ArrType).localSet(dim);
        c.localGet(idx).i32Const(0).op(SimpleOp.I32_LT_S).if_();
        c.localGet(idx).localGet(dim).op(SimpleOp.I32_ADD).localSet(idx).end();
        c.localGet(idx)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .localGet(idx)
                .localGet(dim)
                .op(SimpleOp.I32_GE_S)
                .op(SimpleOp.I32_OR)
                .if_();
        g.emitThrowIndexOutOfBounds(c, rawIdx, i, dim);
        c.end();
        c.localGet(off)
                .localGet(idx)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .localGet(st)
                .localGet(i)
                .arrayGet(g.ts.i64ArrType)
                .op(SimpleOp.I64_MUL)
                .op(SimpleOp.I64_ADD)
                .localSet(off);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(0)
                .structGet(g.ts.tensorType, 0)
                .localGet(0)
                .structGet(g.ts.tensorType, 5)
                .localGet(off)
                .op(SimpleOp.I32_WRAP_I64)
                .call(g.fnReadBoxed);
    }

    void emitItem(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        c.localGet(0)
                .structGet(g.ts.tensorType, 1)
                .call(g.fnTotalSize)
                .i32Const(1)
                .op(SimpleOp.I32_NE)
                .if_();
        g.emitThrow(c, "item() requires a 1-element tensor");
        c.end();
        c.localGet(0)
                .structGet(g.ts.tensorType, 0)
                .localGet(0)
                .structGet(g.ts.tensorType, 5)
                .localGet(0)
                .structGet(g.ts.tensorType, 3)
                .op(SimpleOp.I32_WRAP_I64)
                .call(g.fnReadBoxed);
    }

    void emitIter(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int sh = fn.addLocal("sh", g.refI32Arr, 1);
        int st = fn.addLocal("st", g.refI64Arr, 1);
        int rank = fn.addLocal("rank", WasmValType.I32, 1);
        int n = fn.addLocal("n", WasmValType.I32, 1);
        int arr = fn.addLocal("arr", g.refAnyArr, 1);
        int i = fn.addLocal("i", WasmValType.I32, 1);
        int subSh = fn.addLocal("subSh", WasmValType.refNull(g.ts.i32ArrType), 1);
        int subSt = fn.addLocal("subSt", WasmValType.refNull(g.ts.i64ArrType), 1);
        c.localGet(0).structGet(g.ts.tensorType, 1).localTee(sh).arrayLen().localSet(rank);
        c.localGet(rank).i32Const(0).op(SimpleOp.I32_EQ).if_();
        g.emitThrow(c, "Cannot iterate over 0-D scalar tensor");
        c.end();
        c.localGet(0).structGet(g.ts.tensorType, 2).localSet(st);
        c.localGet(sh).i32Const(0).arrayGet(g.ts.i32ArrType).localTee(n);
        c.arrayNewDefault(g.ts.anyArrType).localSet(arr);
        c.localGet(rank).i32Const(1).op(SimpleOp.I32_EQ).if_();
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(n).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(arr)
                .localGet(i)
                .localGet(0)
                .structGet(g.ts.tensorType, 0)
                .localGet(0)
                .structGet(g.ts.tensorType, 5)
                .localGet(0)
                .structGet(g.ts.tensorType, 3)
                .localGet(i)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .localGet(st)
                .i32Const(0)
                .arrayGet(g.ts.i64ArrType)
                .op(SimpleOp.I64_MUL)
                .op(SimpleOp.I64_ADD)
                .op(SimpleOp.I32_WRAP_I64)
                .call(g.fnReadBoxed)
                .arraySet(g.ts.anyArrType);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.else_();
        // Yield (R-1)-D zero-copy slice views
        c.localGet(rank)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .arrayNewDefault(g.ts.i32ArrType)
                .localSet(subSh);
        c.localGet(rank)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .arrayNewDefault(g.ts.i64ArrType)
                .localSet(subSt);
        c.localGet(subSh)
                .refAsNonNull()
                .i32Const(0)
                .localGet(sh)
                .i32Const(1)
                .localGet(rank)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .arrayCopy(g.ts.i32ArrType, g.ts.i32ArrType);
        c.localGet(subSt)
                .refAsNonNull()
                .i32Const(0)
                .localGet(st)
                .i32Const(1)
                .localGet(rank)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .arrayCopy(g.ts.i64ArrType, g.ts.i64ArrType);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(n).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(arr)
                .localGet(i)
                .localGet(0)
                .structGet(g.ts.tensorType, 0)
                .localGet(subSh)
                .refAsNonNull()
                .localGet(subSt)
                .refAsNonNull()
                .localGet(0)
                .structGet(g.ts.tensorType, 3)
                .localGet(i)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .localGet(st)
                .i32Const(0)
                .arrayGet(g.ts.i64ArrType)
                .op(SimpleOp.I64_MUL)
                .op(SimpleOp.I64_ADD)
                .i32Const(1)
                .localGet(0)
                .structGet(g.ts.tensorType, 5)
                .structNew(g.ts.tensorType)
                .arraySet(g.ts.anyArrType);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.end();
        c.localGet(arr).localGet(n).i32Const(0).structNew(g.ts.collectionIterType);
    }

    void emitBuilderNew(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int sh = fn.addLocal("sh", g.refI32Arr, 2);
        int sz = fn.addLocal("sz", WasmValType.I32, 2);
        c.localGet(1).call(g.fnCloneI32Arr).localTee(sh).call(g.fnTotalSize).localSet(sz);
        c.localGet(0)
                .localGet(sh)
                .localGet(sh)
                .call(g.fnContigStrides)
                .localGet(0)
                .localGet(sz)
                .call(g.fnAllocStorage)
                .i32Const(0)
                .structNew(g.ts.tensorBuilderType);
    }

    void emitBuilderFill(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int sz = fn.addLocal("sz", WasmValType.I32, 2);
        int i = fn.addLocal("i", WasmValType.I32, 2);
        c.localGet(0).structGet(g.ts.tensorBuilderType, 4).if_();
        g.emitThrow(c, "TensorBuilder already built");
        c.end();
        c.localGet(0).structGet(g.ts.tensorBuilderType, 1).call(g.fnTotalSize).localSet(sz);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(sz).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(0)
                .structGet(g.ts.tensorBuilderType, 0)
                .localGet(0)
                .structGet(g.ts.tensorBuilderType, 3)
                .localGet(i)
                .localGet(1)
                .call(g.fnWriteBoxed);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(0);
    }

    void emitBuilderSet(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int off = fn.addLocal("off", WasmValType.I32, 3);
        c.localGet(0).structGet(g.ts.tensorBuilderType, 4).if_();
        g.emitThrow(c, "TensorBuilder already built");
        c.end();
        c.localGet(1)
                .localGet(0)
                .structGet(g.ts.tensorBuilderType, 2)
                .i64Const(0L)
                .call(g.fnFlatOffset)
                .localSet(off);
        c.localGet(0)
                .structGet(g.ts.tensorBuilderType, 0)
                .localGet(0)
                .structGet(g.ts.tensorBuilderType, 3)
                .localGet(off)
                .localGet(2)
                .call(g.fnWriteBoxed);
        c.localGet(0);
    }

    void emitBuilderBuild(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        c.localGet(0).structGet(g.ts.tensorBuilderType, 4).if_();
        g.emitThrow(c, "TensorBuilder already built");
        c.end();
        c.localGet(0).i32Const(1).structSet(g.ts.tensorBuilderType, 4);
        c.localGet(0)
                .structGet(g.ts.tensorBuilderType, 0)
                .localGet(0)
                .structGet(g.ts.tensorBuilderType, 1)
                .localGet(0)
                .structGet(g.ts.tensorBuilderType, 2)
                .i64Const(0L)
                .i32Const(0)
                .localGet(0)
                .structGet(g.ts.tensorBuilderType, 3)
                .structNew(g.ts.tensorType);
    }

    void emitBuilderShape(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        c.globalGet(g.arrOps.gTdInt)
                .refAsNonNull()
                .i32Const(0)
                .localGet(0)
                .structGet(g.ts.tensorBuilderType, 1)
                .call(g.fnCloneI32Arr)
                .structNew(g.ts.intArrayType);
    }

    void emitTensorEq(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int a = fn.addLocal("a", WasmValType.refNull(g.ts.tensorType), 2);
        int b = fn.addLocal("b", WasmValType.refNull(g.ts.tensorType), 2);
        int sa = fn.addLocal("sa", WasmValType.refNull(g.ts.i32ArrType), 2);
        int sb = fn.addLocal("sb", WasmValType.refNull(g.ts.i32ArrType), 2);
        int rank = fn.addLocal("rank", WasmValType.I32, 2);
        int i = fn.addLocal("i", WasmValType.I32, 2);
        int sz = fn.addLocal("sz", WasmValType.I32, 2);
        int coords = fn.addLocal("coords", WasmValType.refNull(g.ts.i32ArrType), 2);
        c.localGet(1)
                .refTest(g.ts.tensorType)
                .op(SimpleOp.I32_EQZ)
                .if_()
                .i32Const(0)
                .return_()
                .end();
        c.localGet(0).refCast(g.ts.tensorType).localSet(a);
        c.localGet(1).refCast(g.ts.tensorType).localSet(b);
        c.localGet(a)
                .refAsNonNull()
                .structGet(g.ts.tensorType, 0)
                .localGet(b)
                .refAsNonNull()
                .structGet(g.ts.tensorType, 0)
                .op(SimpleOp.I32_NE)
                .if_()
                .i32Const(0)
                .return_()
                .end();
        c.localGet(a).refAsNonNull().structGet(g.ts.tensorType, 1).localSet(sa);
        c.localGet(b).refAsNonNull().structGet(g.ts.tensorType, 1).localSet(sb);
        c.localGet(sa).refAsNonNull().arrayLen().localTee(rank);
        c.localGet(sb)
                .refAsNonNull()
                .arrayLen()
                .op(SimpleOp.I32_NE)
                .if_()
                .i32Const(0)
                .return_()
                .end();
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(rank).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(sa)
                .refAsNonNull()
                .localGet(i)
                .arrayGet(g.ts.i32ArrType)
                .localGet(sb)
                .refAsNonNull()
                .localGet(i)
                .arrayGet(g.ts.i32ArrType)
                .op(SimpleOp.I32_NE)
                .if_()
                .i32Const(0)
                .return_()
                .end();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(sa).refAsNonNull().call(g.fnTotalSize).localSet(sz);
        c.localGet(rank).arrayNewDefault(g.ts.i32ArrType).localSet(coords);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(sz).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(a)
                .refAsNonNull()
                .structGet(g.ts.tensorType, 0)
                .localGet(a)
                .refAsNonNull()
                .structGet(g.ts.tensorType, 5)
                .localGet(coords)
                .refAsNonNull()
                .localGet(a)
                .refAsNonNull()
                .structGet(g.ts.tensorType, 2)
                .localGet(a)
                .refAsNonNull()
                .structGet(g.ts.tensorType, 3)
                .call(g.fnFlatOffset)
                .call(g.fnReadBoxed);
        c.localGet(b)
                .refAsNonNull()
                .structGet(g.ts.tensorType, 0)
                .localGet(b)
                .refAsNonNull()
                .structGet(g.ts.tensorType, 5)
                .localGet(coords)
                .refAsNonNull()
                .localGet(b)
                .refAsNonNull()
                .structGet(g.ts.tensorType, 2)
                .localGet(b)
                .refAsNonNull()
                .structGet(g.ts.tensorType, 3)
                .call(g.fnFlatOffset)
                .call(g.fnReadBoxed);
        c.call(g.rt.fnEquals).op(SimpleOp.I32_EQZ).if_().i32Const(0).return_().end();
        c.localGet(coords).refAsNonNull().localGet(sa).refAsNonNull().call(g.fnIncCoords).drop();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.i32Const(1);
    }

    void emitTensorHash(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int t = fn.addLocal("t", WasmValType.refNull(g.ts.tensorType), 1);
        int sh = fn.addLocal("sh", WasmValType.refNull(g.ts.i32ArrType), 1);
        int h = fn.addLocal("h", WasmValType.I32, 1);
        int sz = fn.addLocal("sz", WasmValType.I32, 1);
        int i = fn.addLocal("i", WasmValType.I32, 1);
        int coords = fn.addLocal("coords", WasmValType.refNull(g.ts.i32ArrType), 1);
        c.localGet(0).refCast(g.ts.tensorType).localSet(t);
        c.localGet(t).refAsNonNull().structGet(g.ts.tensorType, 1).localSet(sh);
        c.localGet(t).refAsNonNull().structGet(g.ts.tensorType, 0).localSet(h);
        c.localGet(sh).refAsNonNull().call(g.fnTotalSize).localSet(sz);
        c.localGet(sh).refAsNonNull().arrayLen().arrayNewDefault(g.ts.i32ArrType).localSet(coords);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(sz).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(h).i32Const(31).op(SimpleOp.I32_MUL);
        c.localGet(t)
                .refAsNonNull()
                .structGet(g.ts.tensorType, 0)
                .localGet(t)
                .refAsNonNull()
                .structGet(g.ts.tensorType, 5)
                .localGet(coords)
                .refAsNonNull()
                .localGet(t)
                .refAsNonNull()
                .structGet(g.ts.tensorType, 2)
                .localGet(t)
                .refAsNonNull()
                .structGet(g.ts.tensorType, 3)
                .call(g.fnFlatOffset)
                .call(g.fnReadBoxed)
                .call(g.rt.fnHashCode)
                .op(SimpleOp.I32_ADD)
                .localSet(h);
        c.localGet(coords).refAsNonNull().localGet(sh).refAsNonNull().call(g.fnIncCoords).drop();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(h);
    }

    void emitTensorFmt(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int t = fn.addLocal("t", WasmValType.refNull(g.ts.tensorType), 1);
        int sh = fn.addLocal("sh", WasmValType.refNull(g.ts.i32ArrType), 1);
        int res = fn.addLocal("res", WasmValType.refNull(g.ts.stringType), 1);
        int i = fn.addLocal("i", WasmValType.I32, 1);
        int rank = fn.addLocal("rank", WasmValType.I32, 1);
        c.localGet(0).refCast(g.ts.tensorType).localSet(t);
        c.localGet(t).refAsNonNull().structGet(g.ts.tensorType, 1).localSet(sh);
        c.localGet(sh).refAsNonNull().arrayLen().localSet(rank);
        g.rt.emitStringLit(c, "tensor of (");
        c.localGet(t)
                .refAsNonNull()
                .structGet(g.ts.tensorType, 0)
                .call(g.fnDtypeName)
                .call(g.rt.fnStrConcat)
                .localSet(res);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(rank).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(res).refAsNonNull();
        g.rt.emitStringLit(c, ", ");
        c.call(g.rt.fnStrConcat);
        c.localGet(sh).refAsNonNull().localGet(i).arrayGet(g.ts.i32ArrType).call(g.rt.fnIntToStr);
        c.call(g.rt.fnStrConcat).localSet(res);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(res).refAsNonNull();
        g.rt.emitStringLit(c, ")");
        c.call(g.rt.fnStrConcat);
    }

    void emitTensorTypeCheck(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int t = fn.addLocal("t", WasmValType.refNull(g.ts.tensorType), 4);
        int sh = fn.addLocal("sh", WasmValType.refNull(g.ts.i32ArrType), 4);
        int i = fn.addLocal("i", WasmValType.I32, 4);
        int exp = fn.addLocal("exp", WasmValType.I32, 4);
        c.localGet(0)
                .refTest(g.ts.tensorType)
                .op(SimpleOp.I32_EQZ)
                .if_()
                .i32Const(0)
                .return_()
                .end();
        c.localGet(0).refCast(g.ts.tensorType).localSet(t);
        c.localGet(1).i32Const(0).op(SimpleOp.I32_GE_S).if_();
        c.localGet(t)
                .refAsNonNull()
                .structGet(g.ts.tensorType, 0)
                .localGet(1)
                .op(SimpleOp.I32_NE)
                .if_();
        c.i32Const(0).return_().end().end();
        c.localGet(2).i32Const(0).op(SimpleOp.I32_GE_S).if_();
        c.localGet(t).refAsNonNull().structGet(g.ts.tensorType, 1).localSet(sh);
        c.localGet(sh).refAsNonNull().arrayLen().localGet(2).op(SimpleOp.I32_NE).if_();
        c.i32Const(0).return_().end();
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(2).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(3).localGet(i).arrayGet(g.ts.i32ArrType).localTee(exp);
        c.i32Const(0).op(SimpleOp.I32_GE_S).if_();
        c.localGet(sh)
                .refAsNonNull()
                .localGet(i)
                .arrayGet(g.ts.i32ArrType)
                .localGet(exp)
                .op(SimpleOp.I32_NE)
                .if_();
        c.i32Const(0).return_().end().end();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end().end();
        c.i32Const(1);
    }
}
