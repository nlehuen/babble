package org.babblelang.runtime.wasm;

import java.util.List;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmInstr;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;

/**
 * Generates WebAssembly 3.0 WasmGC runtime operations for {@code tuple} ({@code BIP059-I4}): empty
 * singleton, construction from arrays/lists, bounds-checked indexing, slicing, iteration,
 * structural equality/same/hash, lexicographic comparison, and {@code tuple(...)} formatting.
 */
public final class WasmTupleOpsGen {
    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;
    private final WasmCollectionOpsGen cols;

    public final int gTupleEmpty;
    public final int fnTupleFromArr;
    public final int fnTupleFromList;
    public final int fnTupleSize;
    public final int fnTupleGet;
    public final int fnTupleSlice;
    public final int fnTupleIter;
    public final int fnTupleEq;
    public final int fnTupleSame;
    public final int fnTupleHash;
    public final int fnTupleCompare;
    public final int fnTupleFmt;

    public WasmTupleOpsGen(
            WasmModule mod, WasmTypeSystem ts, WasmRuntimeGen rt, WasmCollectionOpsGen cols) {
        this.ts = ts;
        this.rt = rt;
        this.cols = cols;

        WasmValType refAnyNull = WasmValType.refNull(ts.anyType);
        WasmValType refAnyArr = WasmValType.ref(ts.anyArrType);
        WasmValType refTuple = WasmValType.ref(ts.tupleType);
        WasmValType refList = WasmValType.ref(ts.listType);
        WasmValType refIter = WasmValType.ref(ts.collectionIterType);
        WasmValType refStr = WasmValType.ref(ts.stringType);

        this.gTupleEmpty =
                mod.addGlobal(
                        "G_TUPLE_EMPTY",
                        refTuple,
                        false,
                        List.of(
                                new WasmInstr.Idx2(
                                        WasmInstr.Idx2Op.ARRAY_NEW_FIXED, ts.anyArrType, 0),
                                new WasmInstr.Idx(WasmInstr.IdxOp.STRUCT_NEW, ts.tupleType)));

        WasmModule.FuncDef dFromArr =
                mod.addFunction(
                        "tuple_from_arr",
                        ts.internFuncType(List.of(refAnyArr), List.of(refTuple)),
                        List.of("arr"));
        WasmModule.FuncDef dFromList =
                mod.addFunction(
                        "tuple_from_list",
                        ts.internFuncType(List.of(refList), List.of(refTuple)),
                        List.of("l"));
        WasmModule.FuncDef dSize =
                mod.addFunction(
                        "tuple_size",
                        ts.internFuncType(List.of(refTuple), List.of(WasmValType.I32)),
                        List.of("t"));
        WasmModule.FuncDef dGet =
                mod.addFunction(
                        "tuple_get",
                        ts.internFuncType(
                                List.of(refTuple, WasmValType.I32, WasmValType.I32),
                                List.of(refAnyNull)),
                        List.of("t", "i", "line"));
        WasmModule.FuncDef dSlice =
                mod.addFunction(
                        "tuple_slice",
                        ts.internFuncType(List.of(refTuple, WasmValType.I32), List.of(refTuple)),
                        List.of("t", "from"));
        WasmModule.FuncDef dIter =
                mod.addFunction(
                        "tuple_iter",
                        ts.internFuncType(List.of(refTuple), List.of(refIter)),
                        List.of("t"));
        WasmModule.FuncDef dEq =
                mod.addFunction(
                        "tuple_equals",
                        ts.internFuncType(
                                List.of(refAnyNull, refAnyNull), List.of(WasmValType.I32)),
                        List.of("a", "b"));
        WasmModule.FuncDef dSame =
                mod.addFunction(
                        "tuple_same",
                        ts.internFuncType(
                                List.of(refAnyNull, refAnyNull), List.of(WasmValType.I32)),
                        List.of("a", "b"));
        WasmModule.FuncDef dHash =
                mod.addFunction(
                        "tuple_hash",
                        ts.internFuncType(List.of(refAnyNull), List.of(WasmValType.I32)),
                        List.of("a"));
        WasmModule.FuncDef dCmp =
                mod.addFunction(
                        "tuple_compare",
                        ts.internFuncType(
                                List.of(refTuple, refTuple, WasmValType.I32),
                                List.of(WasmValType.I32)),
                        List.of("a", "b", "line"));
        WasmModule.FuncDef dFmt =
                mod.addFunction(
                        "tuple_format",
                        ts.internFuncType(List.of(refAnyNull), List.of(refStr)),
                        List.of("a"));

        this.fnTupleFromArr = dFromArr.funcIndex();
        this.fnTupleFromList = dFromList.funcIndex();
        this.fnTupleSize = dSize.funcIndex();
        this.fnTupleGet = dGet.funcIndex();
        this.fnTupleSlice = dSlice.funcIndex();
        this.fnTupleIter = dIter.funcIndex();
        this.fnTupleEq = dEq.funcIndex();
        this.fnTupleSame = dSame.funcIndex();
        this.fnTupleHash = dHash.funcIndex();
        this.fnTupleCompare = dCmp.funcIndex();
        this.fnTupleFmt = dFmt.funcIndex();

        emitFromArr(dFromArr);
        emitFromList(dFromList);
        emitSize(dSize);
        emitGet(dGet);
        emitSlice(dSlice);
        emitIter(dIter);
        emitStructuralEq(dEq, rt.fnEquals);
        emitStructuralEq(dSame, rt.fnSame);
        emitHash(dHash);
        emitCompare(dCmp);
        emitFmt(dFmt);
    }

    private void emitFromArr(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int len = fn.addLocal("len", WasmValType.I32, 1);
        int copy = fn.addLocal("copy", WasmValType.refNull(ts.anyArrType), 1);
        c.localGet(0).arrayLen().localTee(len).op(WasmInstr.SimpleOp.I32_EQZ).if_();
        c.globalGet(gTupleEmpty).return_().end();
        c.localGet(len)
                .arrayNewDefault(ts.anyArrType)
                .localTee(copy)
                .i32Const(0)
                .localGet(0)
                .i32Const(0)
                .localGet(len)
                .arrayCopy(ts.anyArrType, ts.anyArrType);
        c.localGet(copy).refAsNonNull().structNew(ts.tupleType);
    }

    private void emitFromList(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int sz = fn.addLocal("sz", WasmValType.I32, 1);
        int out = fn.addLocal("out", WasmValType.refNull(ts.anyArrType), 1);
        c.localGet(0).structGet(ts.listType, 1).localTee(sz).op(WasmInstr.SimpleOp.I32_EQZ).if_();
        c.globalGet(gTupleEmpty).return_().end();
        c.localGet(sz)
                .arrayNewDefault(ts.anyArrType)
                .localTee(out)
                .i32Const(0)
                .localGet(0)
                .call(cols.fnListSnapshot)
                .i32Const(0)
                .localGet(sz)
                .arrayCopy(ts.anyArrType, ts.anyArrType);
        c.localGet(out).refAsNonNull().structNew(ts.tupleType);
    }

    private void emitSize(WasmModule.FuncDef fn) {
        fn.code().localGet(0).structGet(ts.tupleType, 0).arrayLen();
    }

    private void emitGet(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int arr = fn.addLocal("arr", WasmValType.refNull(ts.anyArrType), 3);
        int len = fn.addLocal("len", WasmValType.I32, 3);
        c.localGet(0).structGet(ts.tupleType, 0).localTee(arr).arrayLen().localSet(len);
        c.localGet(1)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .localGet(1)
                .localGet(len)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .op(WasmInstr.SimpleOp.I32_OR)
                .if_();
        rt.emitStringLit(c, "Index ");
        c.localGet(1).call(rt.fnIntToStr).call(rt.fnStrConcat);
        rt.emitStringLit(c, " out of bounds for length ");
        c.call(rt.fnStrConcat)
                .localGet(len)
                .call(rt.fnIntToStr)
                .call(rt.fnStrConcat)
                .localGet(2)
                .call(rt.fnThrowMsg)
                .unreachable()
                .end();
        c.localGet(arr).refAsNonNull().localGet(1).arrayGet(ts.anyArrType);
    }

    private void emitSlice(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int arr = fn.addLocal("arr", WasmValType.refNull(ts.anyArrType), 2);
        int len = fn.addLocal("len", WasmValType.I32, 2);
        int rem = fn.addLocal("rem", WasmValType.I32, 2);
        int out = fn.addLocal("out", WasmValType.refNull(ts.anyArrType), 2);
        c.localGet(0).structGet(ts.tupleType, 0).localTee(arr).arrayLen().localSet(len);
        c.localGet(1).i32Const(0).op(WasmInstr.SimpleOp.I32_LE_S).if_();
        c.localGet(0).return_().end();
        c.localGet(1).localGet(len).op(WasmInstr.SimpleOp.I32_GE_S).if_();
        c.globalGet(gTupleEmpty).return_().end();
        c.localGet(len)
                .localGet(1)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .localTee(rem)
                .arrayNewDefault(ts.anyArrType)
                .localTee(out)
                .i32Const(0)
                .localGet(arr)
                .refAsNonNull()
                .localGet(1)
                .localGet(rem)
                .arrayCopy(ts.anyArrType, ts.anyArrType);
        c.localGet(out).refAsNonNull().structNew(ts.tupleType);
    }

    private void emitIter(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int arr = fn.addLocal("arr", WasmValType.refNull(ts.anyArrType), 1);
        c.localGet(0)
                .structGet(ts.tupleType, 0)
                .localTee(arr)
                .refAsNonNull()
                .localGet(arr)
                .refAsNonNull()
                .arrayLen()
                .i32Const(0)
                .structNew(ts.collectionIterType);
    }

    private void emitStructuralEq(WasmModule.FuncDef fn, int elemEqFn) {
        WasmCodeBuilder c = fn.code();
        int aArr = fn.addLocal("aArr", WasmValType.refNull(ts.anyArrType), 2);
        int bArr = fn.addLocal("bArr", WasmValType.refNull(ts.anyArrType), 2);
        int len = fn.addLocal("len", WasmValType.I32, 2);
        int i = fn.addLocal("i", WasmValType.I32, 2);
        c.localGet(1).refTest(ts.tupleType).op(WasmInstr.SimpleOp.I32_EQZ).if_();
        c.i32Const(0).return_().end();
        c.localGet(0).refCast(ts.tupleType).structGet(ts.tupleType, 0).localSet(aArr);
        c.localGet(1).refCast(ts.tupleType).structGet(ts.tupleType, 0).localSet(bArr);
        c.localGet(aArr)
                .refAsNonNull()
                .arrayLen()
                .localTee(len)
                .localGet(bArr)
                .refAsNonNull()
                .arrayLen()
                .op(WasmInstr.SimpleOp.I32_NE)
                .if_();
        c.i32Const(0).return_().end();
        c.i32Const(0).localSet(i);
        c.block()
                .loop()
                .localGet(i)
                .localGet(len)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .brIf(1)
                .localGet(aArr)
                .refAsNonNull()
                .localGet(i)
                .arrayGet(ts.anyArrType)
                .localGet(bArr)
                .refAsNonNull()
                .localGet(i)
                .arrayGet(ts.anyArrType)
                .call(elemEqFn)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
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
        c.i32Const(1);
    }

    private void emitHash(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int arr = fn.addLocal("arr", WasmValType.refNull(ts.anyArrType), 1);
        int len = fn.addLocal("len", WasmValType.I32, 1);
        int h = fn.addLocal("h", WasmValType.I32, 1);
        int i = fn.addLocal("i", WasmValType.I32, 1);
        c.localGet(0)
                .refCast(ts.tupleType)
                .structGet(ts.tupleType, 0)
                .localTee(arr)
                .arrayLen()
                .localSet(len);
        c.i32Const(1).localSet(h).i32Const(0).localSet(i);
        c.block()
                .loop()
                .localGet(i)
                .localGet(len)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .brIf(1)
                .localGet(h)
                .i32Const(31)
                .op(WasmInstr.SimpleOp.I32_MUL)
                .localGet(arr)
                .refAsNonNull()
                .localGet(i)
                .arrayGet(ts.anyArrType)
                .call(rt.fnHashCode)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(h)
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(i)
                .br(0)
                .end()
                .end();
        c.localGet(h);
    }

    private void emitCompare(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int aArr = fn.addLocal("aArr", WasmValType.refNull(ts.anyArrType), 3);
        int bArr = fn.addLocal("bArr", WasmValType.refNull(ts.anyArrType), 3);
        int lenA = fn.addLocal("lenA", WasmValType.I32, 3);
        int lenB = fn.addLocal("lenB", WasmValType.I32, 3);
        int minLen = fn.addLocal("minLen", WasmValType.I32, 3);
        int i = fn.addLocal("i", WasmValType.I32, 3);
        int cmp = fn.addLocal("cmp", WasmValType.I32, 3);
        c.localGet(0).structGet(ts.tupleType, 0).localTee(aArr).arrayLen().localSet(lenA);
        c.localGet(1).structGet(ts.tupleType, 0).localTee(bArr).arrayLen().localSet(lenB);
        c.localGet(lenA)
                .localGet(lenB)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_(WasmValType.I32)
                .localGet(lenA)
                .else_()
                .localGet(lenB)
                .end()
                .localSet(minLen);
        c.i32Const(0).localSet(i);
        c.block()
                .loop()
                .localGet(i)
                .localGet(minLen)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .brIf(1)
                .localGet(aArr)
                .refAsNonNull()
                .localGet(i)
                .arrayGet(ts.anyArrType)
                .localGet(bArr)
                .refAsNonNull()
                .localGet(i)
                .arrayGet(ts.anyArrType);
        rt.emitStringLit(c, "tuple");
        rt.emitStringLit(c, "tuple");
        c.localGet(2)
                .call(rt.fnCompare)
                .localTee(cmp)
                .if_()
                .localGet(cmp)
                .return_()
                .end()
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(i)
                .br(0)
                .end()
                .end();
        c.localGet(lenA).localGet(lenB).op(WasmInstr.SimpleOp.I32_SUB);
    }

    private void emitFmt(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int arr = fn.addLocal("arr", WasmValType.ref(ts.anyArrType), 1);
        int len = fn.addLocal("len", WasmValType.I32, 1);
        int parts = fn.addLocal("parts", WasmValType.ref(ts.anyArrType), 1);
        int total = fn.addLocal("total", WasmValType.I32, 1);
        int out = fn.addLocal("out", WasmValType.ref(ts.charArrType), 1);
        int part = fn.addLocal("part", WasmValType.ref(ts.charArrType), 1);
        int plen = fn.addLocal("plen", WasmValType.I32, 1);
        int dst = fn.addLocal("dst", WasmValType.I32, 1);
        int i = fn.addLocal("i", WasmValType.I32, 1);
        c.localGet(0)
                .refCast(ts.tupleType)
                .structGet(ts.tupleType, 0)
                .localTee(arr)
                .arrayLen()
                .localTee(len)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_();
        rt.emitStringLit(c, "tuple()");
        c.return_().end();
        // Pass 1: format each element once and sum exact UTF-16 length (O(n), BIP073-D3).
        c.localGet(len).arrayNewDefault(ts.anyArrType).localSet(parts);
        // "tuple(" (6) + ")" (1) + 2 * (len - 1)
        c.i32Const(7)
                .localGet(len)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SHL)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(total);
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
                .structGet(ts.stringType, 0)
                .localTee(part)
                .arrayLen()
                .localGet(total)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(total)
                .localGet(parts)
                .localGet(i)
                .localGet(part)
                .i32Const(0)
                .i32Const(0)
                .structNew(ts.stringType)
                .arraySet(ts.anyArrType)
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(i)
                .br(0)
                .end()
                .end();
        // Pass 2: allocate exact $CharArr and assemble with array.copy.
        c.localGet(total).arrayNewDefault(ts.charArrType).localSet(out);
        c.localGet(out).i32Const(0).i32Const('t').arraySet(ts.charArrType);
        c.localGet(out).i32Const(1).i32Const('u').arraySet(ts.charArrType);
        c.localGet(out).i32Const(2).i32Const('p').arraySet(ts.charArrType);
        c.localGet(out).i32Const(3).i32Const('l').arraySet(ts.charArrType);
        c.localGet(out).i32Const(4).i32Const('e').arraySet(ts.charArrType);
        c.localGet(out).i32Const(5).i32Const('(').arraySet(ts.charArrType);
        c.i32Const(6).localSet(dst);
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
                .localGet(dst)
                .i32Const(',')
                .arraySet(ts.charArrType)
                .localGet(out)
                .localGet(dst)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .i32Const(' ')
                .arraySet(ts.charArrType)
                .localGet(dst)
                .i32Const(2)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(dst)
                .end()
                .localGet(parts)
                .localGet(i)
                .arrayGet(ts.anyArrType)
                .refCast(ts.stringType)
                .structGet(ts.stringType, 0)
                .localTee(part)
                .arrayLen()
                .localTee(plen)
                .if_()
                .localGet(out)
                .localGet(dst)
                .localGet(part)
                .i32Const(0)
                .localGet(plen)
                .arrayCopy(ts.charArrType, ts.charArrType)
                .localGet(dst)
                .localGet(plen)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(dst)
                .end()
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(i)
                .br(0)
                .end()
                .end();
        c.localGet(out).localGet(dst).i32Const(')').arraySet(ts.charArrType);
        c.localGet(out).i32Const(0).i32Const(0).structNew(ts.stringType);
    }
}
