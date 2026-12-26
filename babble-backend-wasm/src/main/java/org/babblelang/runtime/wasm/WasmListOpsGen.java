package org.babblelang.runtime.wasm;

import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmInstr;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;

/**
 * Emits WasmGC {@code List} runtime operations and shared {@code addAll} for {@link
 * WasmCollectionOpsGen}.
 */
final class WasmListOpsGen {
    private final WasmCollectionOpsGen col;
    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;
    private final WasmRangeOpsGen ranges;

    WasmListOpsGen(
            WasmCollectionOpsGen col,
            WasmTypeSystem ts,
            WasmRuntimeGen rt,
            WasmRangeOpsGen ranges) {
        this.col = col;
        this.ts = ts;
        this.rt = rt;
        this.ranges = ranges;
    }

    // ---------------------------------------------------------------- List

    void emitListOps(
            WasmModule.FuncDef dNew,
            WasmModule.FuncDef dAdd,
            WasmModule.FuncDef dAddAt,
            WasmModule.FuncDef dGet,
            WasmModule.FuncDef dSet,
            WasmModule.FuncDef dRemAt,
            WasmModule.FuncDef dRemVal,
            WasmModule.FuncDef dIdx,
            WasmModule.FuncDef dLastIdx,
            WasmModule.FuncDef dContains,
            WasmModule.FuncDef dClear,
            WasmModule.FuncDef dRemRange,
            WasmModule.FuncDef dAddAll,
            WasmModule.FuncDef dSub,
            WasmModule.FuncDef dSlice,
            WasmModule.FuncDef dIter,
            WasmModule.FuncDef dSnap) {
        // list_new(cap)
        {
            WasmCodeBuilder c = dNew.code();
            int cap = dNew.addLocal("c", WasmValType.I32, 1);
            c.localGet(0)
                    .i32Const(4)
                    .op(WasmInstr.SimpleOp.I32_LT_S)
                    .if_(WasmValType.I32)
                    .i32Const(4)
                    .else_()
                    .localGet(0)
                    .end()
                    .localSet(cap);
            c.localGet(cap)
                    .arrayNewDefault(ts.anyArrType)
                    .i32Const(0)
                    .refNull(ts.listType)
                    .i32Const(0)
                    .structNew(ts.listType);
        }
        // list_add(l, v) -> i32 (1)
        {
            WasmCodeBuilder c = dAdd.code();
            int arr = dAdd.addLocal("arr", WasmValType.refNull(ts.anyArrType), 2);
            int sz = dAdd.addLocal("sz", WasmValType.I32, 2);
            int cap = dAdd.addLocal("cap", WasmValType.I32, 2);
            int grown = dAdd.addLocal("grown", WasmValType.refNull(ts.anyArrType), 2);
            c.localGet(0).structGet(ts.listType, 1).localSet(sz);
            // If subList view, delegate directly to parent and bump view size
            c.localGet(0)
                    .structGet(ts.listType, 2)
                    .refIsNull()
                    .op(WasmInstr.SimpleOp.I32_EQZ)
                    .if_()
                    .localGet(0)
                    .structGet(ts.listType, 2)
                    .refAsNonNull()
                    .localGet(0)
                    .structGet(ts.listType, 3)
                    .localGet(sz)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .localGet(1)
                    .i32Const(0)
                    .call(col.fnListAddAt)
                    .localGet(0)
                    .localGet(sz)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .structSet(ts.listType, 1)
                    .i32Const(1)
                    .return_()
                    .end();
            c.localGet(0).structGet(ts.listType, 0).localTee(arr).arrayLen().localSet(cap);
            c.localGet(sz)
                    .localGet(cap)
                    .op(WasmInstr.SimpleOp.I32_GE_S)
                    .if_()
                    .localGet(cap)
                    .i32Const(2)
                    .op(WasmInstr.SimpleOp.I32_MUL)
                    .arrayNewDefault(ts.anyArrType)
                    .localTee(grown)
                    .i32Const(0)
                    .localGet(arr)
                    .refAsNonNull()
                    .i32Const(0)
                    .localGet(sz)
                    .arrayCopy(ts.anyArrType, ts.anyArrType)
                    .localGet(0)
                    .localGet(grown)
                    .refAsNonNull()
                    .structSet(ts.listType, 0)
                    .localGet(grown)
                    .localSet(arr)
                    .end();
            c.localGet(arr).refAsNonNull().localGet(sz).localGet(1).arraySet(ts.anyArrType);
            c.localGet(0)
                    .localGet(sz)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .structSet(ts.listType, 1);
            c.i32Const(1);
        }
        // list_addAt(l, i, v, line)
        {
            WasmCodeBuilder c = dAddAt.code();
            int sz = dAddAt.addLocal("sz", WasmValType.I32, 4);
            int cap = dAddAt.addLocal("cap", WasmValType.I32, 4);
            int arr = dAddAt.addLocal("arr", WasmValType.refNull(ts.anyArrType), 4);
            int grown = dAddAt.addLocal("grown", WasmValType.refNull(ts.anyArrType), 4);
            c.localGet(0).structGet(ts.listType, 1).localSet(sz);
            c.localGet(1)
                    .i32Const(0)
                    .op(WasmInstr.SimpleOp.I32_LT_S)
                    .localGet(1)
                    .localGet(sz)
                    .op(WasmInstr.SimpleOp.I32_GT_S)
                    .op(WasmInstr.SimpleOp.I32_OR)
                    .if_();
            rt.emitStringLit(c, "Index out of bounds");
            c.localGet(3).call(rt.fnThrowMsg).unreachable().end();
            c.localGet(0)
                    .structGet(ts.listType, 2)
                    .refIsNull()
                    .op(WasmInstr.SimpleOp.I32_EQZ)
                    .if_()
                    .localGet(0)
                    .structGet(ts.listType, 2)
                    .refAsNonNull()
                    .localGet(0)
                    .structGet(ts.listType, 3)
                    .localGet(1)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .localGet(2)
                    .localGet(3)
                    .call(col.fnListAddAt)
                    .localGet(0)
                    .localGet(sz)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .structSet(ts.listType, 1)
                    .return_()
                    .end();
            c.localGet(0).structGet(ts.listType, 0).localTee(arr).arrayLen().localSet(cap);
            c.localGet(sz)
                    .localGet(cap)
                    .op(WasmInstr.SimpleOp.I32_GE_S)
                    .if_()
                    .localGet(cap)
                    .i32Const(2)
                    .op(WasmInstr.SimpleOp.I32_MUL)
                    .arrayNewDefault(ts.anyArrType)
                    .localTee(grown)
                    .i32Const(0)
                    .localGet(arr)
                    .refAsNonNull()
                    .i32Const(0)
                    .localGet(sz)
                    .arrayCopy(ts.anyArrType, ts.anyArrType)
                    .localGet(0)
                    .localGet(grown)
                    .refAsNonNull()
                    .structSet(ts.listType, 0)
                    .localGet(grown)
                    .localSet(arr)
                    .end();
            // Shift right from i via bulk array.copy (BIP073-D3)
            c.localGet(sz)
                    .localGet(1)
                    .op(WasmInstr.SimpleOp.I32_GT_S)
                    .if_()
                    .localGet(arr)
                    .refAsNonNull()
                    .localGet(1)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .localGet(arr)
                    .refAsNonNull()
                    .localGet(1)
                    .localGet(sz)
                    .localGet(1)
                    .op(WasmInstr.SimpleOp.I32_SUB)
                    .arrayCopy(ts.anyArrType, ts.anyArrType)
                    .end();
            c.localGet(arr).refAsNonNull().localGet(1).localGet(2).arraySet(ts.anyArrType);
            c.localGet(0)
                    .localGet(sz)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .structSet(ts.listType, 1);
        }
        // list_get(l, i, line)
        {
            WasmCodeBuilder c = dGet.code();
            c.localGet(1)
                    .i32Const(0)
                    .op(WasmInstr.SimpleOp.I32_LT_S)
                    .localGet(1)
                    .localGet(0)
                    .structGet(ts.listType, 1)
                    .op(WasmInstr.SimpleOp.I32_GE_S)
                    .op(WasmInstr.SimpleOp.I32_OR)
                    .if_();
            rt.emitStringLit(c, "Index out of bounds");
            c.localGet(2).call(rt.fnThrowMsg).unreachable().end();
            c.localGet(0)
                    .structGet(ts.listType, 2)
                    .refIsNull()
                    .op(WasmInstr.SimpleOp.I32_EQZ)
                    .if_()
                    .localGet(0)
                    .structGet(ts.listType, 2)
                    .refAsNonNull()
                    .localGet(0)
                    .structGet(ts.listType, 3)
                    .localGet(1)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .localGet(2)
                    .call(col.fnListGet)
                    .return_()
                    .end();
            c.localGet(0).structGet(ts.listType, 0).localGet(1).arrayGet(ts.anyArrType);
        }
        // list_set(l, i, v, line) -> prev
        {
            WasmCodeBuilder c = dSet.code();
            int prev = dSet.addLocal("prev", ts.anyRef(), 4);
            c.localGet(1)
                    .i32Const(0)
                    .op(WasmInstr.SimpleOp.I32_LT_S)
                    .localGet(1)
                    .localGet(0)
                    .structGet(ts.listType, 1)
                    .op(WasmInstr.SimpleOp.I32_GE_S)
                    .op(WasmInstr.SimpleOp.I32_OR)
                    .if_();
            rt.emitStringLit(c, "Index out of bounds");
            c.localGet(3).call(rt.fnThrowMsg).unreachable().end();
            c.localGet(0)
                    .structGet(ts.listType, 2)
                    .refIsNull()
                    .op(WasmInstr.SimpleOp.I32_EQZ)
                    .if_()
                    .localGet(0)
                    .structGet(ts.listType, 2)
                    .refAsNonNull()
                    .localGet(0)
                    .structGet(ts.listType, 3)
                    .localGet(1)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .localGet(2)
                    .localGet(3)
                    .call(col.fnListSet)
                    .return_()
                    .end();
            c.localGet(0)
                    .structGet(ts.listType, 0)
                    .localGet(1)
                    .arrayGet(ts.anyArrType)
                    .localSet(prev);
            c.localGet(0).structGet(ts.listType, 0).localGet(1).localGet(2).arraySet(ts.anyArrType);
            c.localGet(prev);
        }
        // list_removeAt(l, i, line) -> prev
        {
            WasmCodeBuilder c = dRemAt.code();
            int sz = dRemAt.addLocal("sz", WasmValType.I32, 3);
            int arr = dRemAt.addLocal("arr", WasmValType.refNull(ts.anyArrType), 3);
            int prev = dRemAt.addLocal("prev", ts.anyRef(), 3);
            c.localGet(0).structGet(ts.listType, 1).localSet(sz);
            c.localGet(1)
                    .i32Const(0)
                    .op(WasmInstr.SimpleOp.I32_LT_S)
                    .localGet(1)
                    .localGet(sz)
                    .op(WasmInstr.SimpleOp.I32_GE_S)
                    .op(WasmInstr.SimpleOp.I32_OR)
                    .if_();
            rt.emitStringLit(c, "Index out of bounds");
            c.localGet(2).call(rt.fnThrowMsg).unreachable().end();
            c.localGet(0)
                    .structGet(ts.listType, 2)
                    .refIsNull()
                    .op(WasmInstr.SimpleOp.I32_EQZ)
                    .if_()
                    .localGet(0)
                    .structGet(ts.listType, 2)
                    .refAsNonNull()
                    .localGet(0)
                    .structGet(ts.listType, 3)
                    .localGet(1)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .localGet(2)
                    .call(col.fnListRemoveAt)
                    .localSet(prev)
                    .localGet(0)
                    .localGet(sz)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_SUB)
                    .structSet(ts.listType, 1)
                    .localGet(prev)
                    .return_()
                    .end();
            c.localGet(0)
                    .structGet(ts.listType, 0)
                    .localTee(arr)
                    .localGet(1)
                    .arrayGet(ts.anyArrType)
                    .localSet(prev);
            c.localGet(sz).i32Const(1).op(WasmInstr.SimpleOp.I32_SUB).localSet(sz);
            c.localGet(sz)
                    .localGet(1)
                    .op(WasmInstr.SimpleOp.I32_GT_S)
                    .if_()
                    .localGet(arr)
                    .refAsNonNull()
                    .localGet(1)
                    .localGet(arr)
                    .refAsNonNull()
                    .localGet(1)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .localGet(sz)
                    .localGet(1)
                    .op(WasmInstr.SimpleOp.I32_SUB)
                    .arrayCopy(ts.anyArrType, ts.anyArrType)
                    .end();
            c.localGet(arr).refAsNonNull().localGet(sz).refNull(ts.anyType).arraySet(ts.anyArrType);
            c.localGet(0).localGet(sz).structSet(ts.listType, 1);
            c.localGet(prev);
        }
        // list_indexOf(l, v) — hoisted backing array & offset (BIP073-D3)
        {
            WasmCodeBuilder c = dIdx.code();
            int sz = dIdx.addLocal("sz", WasmValType.I32, 2);
            int i = dIdx.addLocal("i", WasmValType.I32, 2);
            int arr = dIdx.addLocal("arr", WasmValType.refNull(ts.anyArrType), 2);
            int off = dIdx.addLocal("off", WasmValType.I32, 2);
            int cur = dIdx.addLocal("cur", WasmValType.refNull(ts.listType), 2);
            int par = dIdx.addLocal("par", WasmValType.refNull(ts.listType), 2);
            c.localGet(0).structGet(ts.listType, 1).localSet(sz);
            emitResolveList(c, 0, cur, par, arr, off);
            c.i32Const(0).localSet(i);
            c.loop()
                    .localGet(i)
                    .localGet(sz)
                    .op(WasmInstr.SimpleOp.I32_LT_S)
                    .if_()
                    .localGet(arr)
                    .refAsNonNull()
                    .localGet(off)
                    .localGet(i)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .arrayGet(ts.anyArrType)
                    .localGet(1)
                    .call(rt.fnJavaEquals)
                    .if_()
                    .localGet(i)
                    .return_()
                    .end()
                    .localGet(i)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .localSet(i)
                    .br(1)
                    .end()
                    .end();
            c.i32Const(-1);
        }
        // list_lastIndexOf(l, v) — hoisted backing array & offset (BIP073-D3)
        {
            WasmCodeBuilder c = dLastIdx.code();
            int i = dLastIdx.addLocal("i", WasmValType.I32, 2);
            int arr = dLastIdx.addLocal("arr", WasmValType.refNull(ts.anyArrType), 2);
            int off = dLastIdx.addLocal("off", WasmValType.I32, 2);
            int cur = dLastIdx.addLocal("cur", WasmValType.refNull(ts.listType), 2);
            int par = dLastIdx.addLocal("par", WasmValType.refNull(ts.listType), 2);
            emitResolveList(c, 0, cur, par, arr, off);
            c.localGet(0)
                    .structGet(ts.listType, 1)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_SUB)
                    .localSet(i);
            c.loop()
                    .localGet(i)
                    .i32Const(0)
                    .op(WasmInstr.SimpleOp.I32_GE_S)
                    .if_()
                    .localGet(arr)
                    .refAsNonNull()
                    .localGet(off)
                    .localGet(i)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .arrayGet(ts.anyArrType)
                    .localGet(1)
                    .call(rt.fnJavaEquals)
                    .if_()
                    .localGet(i)
                    .return_()
                    .end()
                    .localGet(i)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_SUB)
                    .localSet(i)
                    .br(1)
                    .end()
                    .end();
            c.i32Const(-1);
        }
        // list_contains(l, v)
        dContains
                .code()
                .localGet(0)
                .localGet(1)
                .call(col.fnListIndexOf)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_GE_S);
        // list_removeVal(l, v)
        {
            WasmCodeBuilder c = dRemVal.code();
            int idx = dRemVal.addLocal("idx", WasmValType.I32, 2);
            c.localGet(0)
                    .localGet(1)
                    .call(col.fnListIndexOf)
                    .localTee(idx)
                    .i32Const(0)
                    .op(WasmInstr.SimpleOp.I32_LT_S)
                    .if_()
                    .i32Const(0)
                    .return_()
                    .end();
            c.localGet(0).localGet(idx).i32Const(0).call(col.fnListRemoveAt).drop().i32Const(1);
        }
        // list_removeRange(l, from, count) — O(n) single shift + array.fill null (BIP073-D3)
        {
            WasmCodeBuilder c = dRemRange.code();
            int sz = dRemRange.addLocal("sz", WasmValType.I32, 3);
            int newSz = dRemRange.addLocal("newSz", WasmValType.I32, 3);
            int tail = dRemRange.addLocal("tail", WasmValType.I32, 3);
            int arr = dRemRange.addLocal("arr", WasmValType.refNull(ts.anyArrType), 3);
            c.localGet(2).i32Const(0).op(WasmInstr.SimpleOp.I32_LE_S).if_().return_().end();
            c.localGet(0).structGet(ts.listType, 1).localSet(sz);
            c.localGet(0)
                    .structGet(ts.listType, 2)
                    .refIsNull()
                    .op(WasmInstr.SimpleOp.I32_EQZ)
                    .if_()
                    .localGet(0)
                    .structGet(ts.listType, 2)
                    .refAsNonNull()
                    .localGet(0)
                    .structGet(ts.listType, 3)
                    .localGet(1)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .localGet(2)
                    .call(col.fnListRemoveRange)
                    .localGet(0)
                    .localGet(sz)
                    .localGet(2)
                    .op(WasmInstr.SimpleOp.I32_SUB)
                    .structSet(ts.listType, 1)
                    .return_()
                    .end();
            c.localGet(0).structGet(ts.listType, 0).localSet(arr);
            c.localGet(sz).localGet(2).op(WasmInstr.SimpleOp.I32_SUB).localSet(newSz);
            c.localGet(newSz)
                    .localGet(1)
                    .op(WasmInstr.SimpleOp.I32_SUB)
                    .localTee(tail)
                    .i32Const(0)
                    .op(WasmInstr.SimpleOp.I32_GT_S)
                    .if_()
                    .localGet(arr)
                    .refAsNonNull()
                    .localGet(1)
                    .localGet(arr)
                    .refAsNonNull()
                    .localGet(1)
                    .localGet(2)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .localGet(tail)
                    .arrayCopy(ts.anyArrType, ts.anyArrType)
                    .end();
            c.localGet(arr)
                    .refAsNonNull()
                    .localGet(newSz)
                    .refNull(ts.anyType)
                    .localGet(2)
                    .arrayFill(ts.anyArrType);
            c.localGet(0).localGet(newSz).structSet(ts.listType, 1);
        }
        // list_clear(l) — array.fill null for GC, single-shift subList.clear() (BIP073-D3)
        {
            WasmCodeBuilder c = dClear.code();
            int sz = dClear.addLocal("sz", WasmValType.I32, 1);
            c.localGet(0).structGet(ts.listType, 1).localTee(sz);
            c.op(WasmInstr.SimpleOp.I32_EQZ).if_().return_().end();
            c.localGet(0)
                    .structGet(ts.listType, 2)
                    .refIsNull()
                    .op(WasmInstr.SimpleOp.I32_EQZ)
                    .if_()
                    .localGet(0)
                    .structGet(ts.listType, 2)
                    .refAsNonNull()
                    .localGet(0)
                    .structGet(ts.listType, 3)
                    .localGet(sz)
                    .call(col.fnListRemoveRange)
                    .else_()
                    .localGet(0)
                    .structGet(ts.listType, 0)
                    .i32Const(0)
                    .refNull(ts.anyType)
                    .localGet(sz)
                    .arrayFill(ts.anyArrType)
                    .end();
            c.localGet(0).i32Const(0).structSet(ts.listType, 1);
        }
        // list_addAll(l, src, line)
        emitCollectionAddAll(dAddAll, true);
        // list_subList(l, from, to, line) -> live backed view over parent list l
        {
            WasmCodeBuilder c = dSub.code();
            int sz = dSub.addLocal("sz", WasmValType.I32, 4);
            c.localGet(0).structGet(ts.listType, 1).localSet(sz);
            c.localGet(1).i32Const(0).op(WasmInstr.SimpleOp.I32_LT_S).if_();
            rt.emitStringLit(c, "java.lang.IndexOutOfBoundsException: fromIndex = ");
            c.localGet(1)
                    .call(rt.fnIntToStr)
                    .call(rt.fnStrConcat)
                    .localGet(3)
                    .call(rt.fnThrowJavaRuntime)
                    .unreachable()
                    .end();
            c.localGet(2).localGet(sz).op(WasmInstr.SimpleOp.I32_GT_S).if_();
            rt.emitStringLit(c, "java.lang.IndexOutOfBoundsException: toIndex = ");
            c.localGet(2)
                    .call(rt.fnIntToStr)
                    .call(rt.fnStrConcat)
                    .localGet(3)
                    .call(rt.fnThrowJavaRuntime)
                    .unreachable()
                    .end();
            c.localGet(1).localGet(2).op(WasmInstr.SimpleOp.I32_GT_S).if_();
            rt.emitStringLit(c, "java.lang.IllegalArgumentException: fromIndex(");
            c.localGet(1).call(rt.fnIntToStr).call(rt.fnStrConcat);
            rt.emitStringLit(c, ") > toIndex(");
            c.call(rt.fnStrConcat).localGet(2).call(rt.fnIntToStr).call(rt.fnStrConcat);
            rt.emitStringLit(c, ")");
            c.call(rt.fnStrConcat).localGet(3).call(rt.fnThrowJavaRuntime).unreachable().end();
            c.i32Const(0)
                    .arrayNewDefault(ts.anyArrType)
                    .localGet(2)
                    .localGet(1)
                    .op(WasmInstr.SimpleOp.I32_SUB)
                    .localGet(0)
                    .localGet(1)
                    .structNew(ts.listType);
        }
        // list_slice(l, from) -> fresh independent $List via bulk array.copy (BIP073-D3)
        {
            WasmCodeBuilder c = dSlice.code();
            int sz = dSlice.addLocal("sz", WasmValType.I32, 2);
            int n = dSlice.addLocal("n", WasmValType.I32, 2);
            int cap = dSlice.addLocal("cap", WasmValType.I32, 2);
            int srcArr = dSlice.addLocal("srcArr", WasmValType.refNull(ts.anyArrType), 2);
            int srcOff = dSlice.addLocal("srcOff", WasmValType.I32, 2);
            int out = dSlice.addLocal("out", WasmValType.refNull(ts.anyArrType), 2);
            int cur = dSlice.addLocal("cur", WasmValType.refNull(ts.listType), 2);
            int par = dSlice.addLocal("par", WasmValType.refNull(ts.listType), 2);
            c.localGet(0)
                    .structGet(ts.listType, 1)
                    .localTee(sz)
                    .localGet(1)
                    .op(WasmInstr.SimpleOp.I32_SUB)
                    .localTee(n)
                    .i32Const(0)
                    .op(WasmInstr.SimpleOp.I32_LT_S)
                    .if_()
                    .i32Const(0)
                    .localSet(n)
                    .end();
            c.i32Const(4)
                    .localGet(n)
                    .localGet(n)
                    .i32Const(4)
                    .op(WasmInstr.SimpleOp.I32_LT_S)
                    .select()
                    .localTee(cap)
                    .arrayNewDefault(ts.anyArrType)
                    .localSet(out);
            c.localGet(n).i32Const(0).op(WasmInstr.SimpleOp.I32_GT_S).if_();
            emitResolveList(c, 0, cur, par, srcArr, srcOff);
            c.localGet(out)
                    .refAsNonNull()
                    .i32Const(0)
                    .localGet(srcArr)
                    .refAsNonNull()
                    .localGet(srcOff)
                    .localGet(1)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .localGet(n)
                    .arrayCopy(ts.anyArrType, ts.anyArrType)
                    .end();
            c.localGet(out)
                    .refAsNonNull()
                    .localGet(n)
                    .refNull(ts.listType)
                    .i32Const(0)
                    .structNew(ts.listType);
        }
        // list_iter(l)
        dIter.code()
                .localGet(0)
                .call(col.fnListSnapshot)
                .localGet(0)
                .structGet(ts.listType, 1)
                .i32Const(0)
                .structNew(ts.collectionIterType);
        // list_snapshot(l) -> backing $AnyArr (zero-copy for root list; bulk array.copy for
        // subList)
        {
            WasmCodeBuilder c = dSnap.code();
            int sz = dSnap.addLocal("sz", WasmValType.I32, 1);
            int out = dSnap.addLocal("out", WasmValType.refNull(ts.anyArrType), 1);
            int srcArr = dSnap.addLocal("srcArr", WasmValType.refNull(ts.anyArrType), 1);
            int srcOff = dSnap.addLocal("srcOff", WasmValType.I32, 1);
            int cur = dSnap.addLocal("cur", WasmValType.refNull(ts.listType), 1);
            int par = dSnap.addLocal("par", WasmValType.refNull(ts.listType), 1);
            c.localGet(0)
                    .structGet(ts.listType, 2)
                    .refIsNull()
                    .if_()
                    .localGet(0)
                    .structGet(ts.listType, 0)
                    .return_()
                    .end();
            c.localGet(0)
                    .structGet(ts.listType, 1)
                    .localTee(sz)
                    .arrayNewDefault(ts.anyArrType)
                    .localSet(out);
            c.localGet(sz).i32Const(0).op(WasmInstr.SimpleOp.I32_GT_S).if_();
            emitResolveList(c, 0, cur, par, srcArr, srcOff);
            c.localGet(out)
                    .refAsNonNull()
                    .i32Const(0)
                    .localGet(srcArr)
                    .refAsNonNull()
                    .localGet(srcOff)
                    .localGet(sz)
                    .arrayCopy(ts.anyArrType, ts.anyArrType)
                    .end();
            c.localGet(out).refAsNonNull();
        }
    }

    private void emitResolveList(
            WasmCodeBuilder c, int paramIdx, int cur, int par, int arrOut, int offOut) {
        c.localGet(paramIdx).localSet(cur);
        c.i32Const(0).localSet(offOut);
        c.block()
                .loop()
                .localGet(cur)
                .refAsNonNull()
                .structGet(ts.listType, 2)
                .localTee(par)
                .refIsNull()
                .brIf(1)
                .localGet(offOut)
                .localGet(cur)
                .refAsNonNull()
                .structGet(ts.listType, 3)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(offOut)
                .localGet(par)
                .localSet(cur)
                .br(0)
                .end()
                .end();
        c.localGet(cur).refAsNonNull().structGet(ts.listType, 0).localSet(arrOut);
    }

    void emitCollectionAddAll(WasmModule.FuncDef fn, boolean isList) {
        WasmCodeBuilder c = fn.code();
        int changed = fn.addLocal("ch", WasmValType.I32, 3);
        int i = fn.addLocal("i", WasmValType.I32, 3);
        int sz = fn.addLocal("sz", WasmValType.I32, 3);
        int srcArr = fn.addLocal("srcArr", WasmValType.refNull(ts.anyArrType), 3);

        // Reject null source (Java addAll throws NullPointerException)
        c.localGet(1).refIsNull().if_();
        rt.emitStringLit(c, "NullPointerException");
        c.localGet(2).call(rt.fnThrowMsg).unreachable().end();

        // From $List
        c.localGet(1)
                .refTest(ts.listType)
                .if_()
                .localGet(1)
                .refCast(ts.listType)
                .call(col.fnListSnapshot)
                .localSet(srcArr)
                .localGet(1)
                .refCast(ts.listType)
                .structGet(ts.listType, 1)
                .localSet(sz);
        emitLoopPushFromAnyArr(c, fn, isList, srcArr, sz, i, changed);
        c.localGet(changed).return_().end();

        // From $Tuple
        c.localGet(1)
                .refTest(ts.tupleType)
                .if_()
                .localGet(1)
                .refCast(ts.tupleType)
                .structGet(ts.tupleType, 0)
                .localTee(srcArr)
                .arrayLen()
                .localSet(sz);
        emitLoopPushFromAnyArr(c, fn, isList, srcArr, sz, i, changed);
        c.localGet(changed).return_().end();

        // From $Set
        c.localGet(1)
                .refTest(ts.setType)
                .if_()
                .localGet(1)
                .refCast(ts.setType)
                .call(col.fnSetSync)
                .structGet(ts.setType, 0)
                .localSet(srcArr)
                .localGet(1)
                .refCast(ts.setType)
                .structGet(ts.setType, 1)
                .localSet(sz);
        emitLoopPushFromAnyArr(c, fn, isList, srcArr, sz, i, changed);
        c.localGet(changed).return_().end();

        // From $RefArray
        c.localGet(1)
                .refTest(ts.refArrayType)
                .if_()
                .localGet(1)
                .refCast(ts.refArrayType)
                .structGet(ts.refArrayType, WasmTypeSystem.ARRAY_DATA_FIELD)
                .localTee(srcArr)
                .arrayLen()
                .localSet(sz);
        emitLoopPushFromAnyArr(c, fn, isList, srcArr, sz, i, changed);
        c.localGet(changed).return_().end();

        // From primitive arrays
        emitPrimArrayAddAll(
                c,
                isList,
                ts.intArrayType,
                ts.i32ArrType,
                rt.fnBoxInt,
                false,
                false,
                sz,
                i,
                changed);
        emitPrimArrayAddAll(
                c,
                isList,
                ts.doubleArrayType,
                ts.f64ArrType,
                rt.fnBoxDouble,
                false,
                false,
                sz,
                i,
                changed);
        emitPrimArrayAddAll(
                c,
                isList,
                ts.longArrayType,
                ts.i64ArrType,
                rt.fnBoxLong,
                false,
                false,
                sz,
                i,
                changed);
        emitPrimArrayAddAll(
                c,
                isList,
                ts.floatArrayType,
                ts.f32ArrType,
                rt.fnBoxFloat,
                false,
                false,
                sz,
                i,
                changed);
        emitPrimArrayAddAll(
                c,
                isList,
                ts.byteArrayType,
                ts.i8ArrType,
                rt.fnBoxByte,
                true,
                false,
                sz,
                i,
                changed);
        emitPrimArrayAddAll(
                c,
                isList,
                ts.shortArrayType,
                ts.i16ArrType,
                rt.fnBoxShort,
                true,
                false,
                sz,
                i,
                changed);
        emitPrimArrayAddAll(
                c,
                isList,
                ts.boolArrayType,
                ts.i8ArrType,
                rt.fnBoxBool,
                false,
                true,
                sz,
                i,
                changed);
        emitPrimArrayAddAll(
                c,
                isList,
                ts.charArrayType,
                ts.charArrType,
                rt.fnBoxChar,
                false,
                true,
                sz,
                i,
                changed);

        // From $RangeBase
        int rIt = fn.addLocal("rIt", WasmValType.refNull(ts.rangeIterType), 3);
        c.localGet(1)
                .refTest(ts.rangeBaseType)
                .if_()
                .localGet(1)
                .refCast(ts.rangeBaseType)
                .localGet(2)
                .call(ranges.fnRangeIter)
                .localSet(rIt)
                .loop()
                .localGet(rIt)
                .refAsNonNull()
                .call(ranges.fnRangeIterHasNext)
                .if_()
                .localGet(0)
                .localGet(rIt)
                .refAsNonNull()
                .localGet(2)
                .call(ranges.fnRangeIterNext);
        if (isList) {
            c.call(col.fnListAdd);
        } else {
            c.localGet(2).call(col.fnSetAdd);
        }
        c.localGet(changed)
                .op(WasmInstr.SimpleOp.I32_OR)
                .localSet(changed)
                .br(1)
                .end()
                .end()
                .localGet(changed)
                .return_()
                .end();

        // From Babble $Object implementing iterator()
        int itAny = fn.addLocal("itAny", ts.anyRef(), 3);
        int fnTmp = fn.addLocal("fnTmp", WasmValType.refNull(ts.fnBaseType), 3);
        c.localGet(1).refTest(ts.objectType).if_();
        // Call src.iterator()
        c.localGet(1).refCast(ts.objectType);
        rt.emitStringLit(c, "iterator");
        c.localGet(1)
                .refCast(ts.objectType)
                .structGet(ts.objectType, 0)
                .structGet(ts.vtableType, 9)
                .refAsNonNull()
                .callRef(ts.getMemFnSigType)
                .refCast(ts.fnBaseType)
                .localTee(fnTmp)
                .refAsNonNull()
                .globalGet(rt.gEmptyArgs)
                .refNull(ts.anyArrType)
                .localGet(fnTmp)
                .refAsNonNull()
                .structGet(ts.fnBaseType, 0)
                .callRef(ts.genericCallSigType)
                .localSet(itAny);
        // If iterator is $CollectionIter
        c.localGet(itAny)
                .refTest(ts.collectionIterType)
                .if_()
                .loop()
                .localGet(itAny)
                .refCast(ts.collectionIterType)
                .call(col.fnIterHasNext)
                .if_()
                .localGet(0)
                .localGet(itAny)
                .refCast(ts.collectionIterType)
                .localGet(2)
                .call(col.fnIterNext);
        if (isList) {
            c.call(col.fnListAdd);
        } else {
            c.localGet(2).call(col.fnSetAdd);
        }
        c.localGet(changed)
                .op(WasmInstr.SimpleOp.I32_OR)
                .localSet(changed)
                .br(1)
                .end()
                .end()
                .localGet(changed)
                .return_()
                .end();
        // If iterator is $RangeIter
        c.localGet(itAny)
                .refTest(ts.rangeIterType)
                .if_()
                .loop()
                .localGet(itAny)
                .refCast(ts.rangeIterType)
                .call(ranges.fnRangeIterHasNext)
                .if_()
                .localGet(0)
                .localGet(itAny)
                .refCast(ts.rangeIterType)
                .localGet(2)
                .call(ranges.fnRangeIterNext);
        if (isList) {
            c.call(col.fnListAdd);
        } else {
            c.localGet(2).call(col.fnSetAdd);
        }
        c.localGet(changed)
                .op(WasmInstr.SimpleOp.I32_OR)
                .localSet(changed)
                .br(1)
                .end()
                .end()
                .localGet(changed)
                .return_()
                .end();
        // Else Babble iterator object with hasNext() / next()
        c.localGet(itAny)
                .refTest(ts.objectType)
                .if_()
                .loop()
                .localGet(itAny)
                .refCast(ts.objectType);
        rt.emitStringLit(c, "hasNext");
        c.localGet(itAny)
                .refCast(ts.objectType)
                .structGet(ts.objectType, 0)
                .structGet(ts.vtableType, 9)
                .refAsNonNull()
                .callRef(ts.getMemFnSigType)
                .refCast(ts.fnBaseType)
                .localTee(fnTmp)
                .refAsNonNull()
                .globalGet(rt.gEmptyArgs)
                .refNull(ts.anyArrType)
                .localGet(fnTmp)
                .refAsNonNull()
                .structGet(ts.fnBaseType, 0)
                .callRef(ts.genericCallSigType)
                .call(rt.fnTruth)
                .if_()
                .localGet(0)
                .localGet(itAny)
                .refCast(ts.objectType);
        rt.emitStringLit(c, "next");
        c.localGet(itAny)
                .refCast(ts.objectType)
                .structGet(ts.objectType, 0)
                .structGet(ts.vtableType, 9)
                .refAsNonNull()
                .callRef(ts.getMemFnSigType)
                .refCast(ts.fnBaseType)
                .localTee(fnTmp)
                .refAsNonNull()
                .globalGet(rt.gEmptyArgs)
                .refNull(ts.anyArrType)
                .localGet(fnTmp)
                .refAsNonNull()
                .structGet(ts.fnBaseType, 0)
                .callRef(ts.genericCallSigType);
        if (isList) {
            c.call(col.fnListAdd);
        } else {
            c.localGet(2).call(col.fnSetAdd);
        }
        c.localGet(changed).op(WasmInstr.SimpleOp.I32_OR).localSet(changed).br(1).end().end().end();
        c.end();
        c.localGet(changed);
    }

    void emitLoopPushFromAnyArr(
            WasmCodeBuilder c,
            WasmModule.FuncDef fn,
            boolean isList,
            int srcArr,
            int sz,
            int i,
            int changed) {
        if (isList) {
            // Fast path for root $List: grow once + bulk array.copy (BIP073-D3).
            int dstSz = fn.addLocal("dstSz", WasmValType.I32, 3);
            int dstCap = fn.addLocal("dstCap", WasmValType.I32, 3);
            int need = fn.addLocal("need", WasmValType.I32, 3);
            int newCap = fn.addLocal("newCap", WasmValType.I32, 3);
            int dstArr = fn.addLocal("dstArr", WasmValType.refNull(ts.anyArrType), 3);
            int grown = fn.addLocal("grown", WasmValType.refNull(ts.anyArrType), 3);
            c.localGet(sz)
                    .i32Const(0)
                    .op(WasmInstr.SimpleOp.I32_LE_S)
                    .if_()
                    .i32Const(0)
                    .return_()
                    .end();
            c.localGet(0).structGet(ts.listType, 2).refIsNull().if_();
            c.localGet(0).structGet(ts.listType, 0).localTee(dstArr).arrayLen().localSet(dstCap);
            c.localGet(0).structGet(ts.listType, 1).localSet(dstSz);
            c.localGet(dstSz)
                    .localGet(sz)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .localTee(need)
                    .localGet(dstCap)
                    .op(WasmInstr.SimpleOp.I32_GT_S)
                    .if_()
                    .localGet(dstCap)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_SHL)
                    .localTee(newCap)
                    .localGet(need)
                    .op(WasmInstr.SimpleOp.I32_LT_S)
                    .if_()
                    .localGet(need)
                    .localSet(newCap)
                    .end()
                    .localGet(newCap)
                    .arrayNewDefault(ts.anyArrType)
                    .localSet(grown)
                    .localGet(dstSz)
                    .if_()
                    .localGet(grown)
                    .refAsNonNull()
                    .i32Const(0)
                    .localGet(dstArr)
                    .refAsNonNull()
                    .i32Const(0)
                    .localGet(dstSz)
                    .arrayCopy(ts.anyArrType, ts.anyArrType)
                    .end()
                    .localGet(0)
                    .localGet(grown)
                    .refAsNonNull()
                    .structSet(ts.listType, 0)
                    .localGet(grown)
                    .localSet(dstArr)
                    .end();
            c.localGet(dstArr)
                    .refAsNonNull()
                    .localGet(dstSz)
                    .localGet(srcArr)
                    .refAsNonNull()
                    .i32Const(0)
                    .localGet(sz)
                    .arrayCopy(ts.anyArrType, ts.anyArrType);
            c.localGet(0).localGet(need).structSet(ts.listType, 1);
            c.i32Const(1).return_().end();
        }
        c.i32Const(0).localSet(i);
        c.loop()
                .localGet(i)
                .localGet(sz)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(0)
                .localGet(srcArr)
                .refAsNonNull()
                .localGet(i)
                .arrayGet(ts.anyArrType);
        if (isList) {
            c.call(col.fnListAdd);
        } else {
            c.localGet(2).call(col.fnSetAdd);
        }
        c.localGet(changed)
                .op(WasmInstr.SimpleOp.I32_OR)
                .localSet(changed)
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(i)
                .br(1)
                .end()
                .end();
    }

    void emitPrimArrayAddAll(
            WasmCodeBuilder c,
            boolean isList,
            int wrapType,
            int dataArrType,
            int boxFn,
            boolean signed,
            boolean unsigned,
            int sz,
            int i,
            int changed) {
        c.localGet(1)
                .refTest(wrapType)
                .if_()
                .localGet(1)
                .refCast(wrapType)
                .structGet(wrapType, WasmTypeSystem.ARRAY_DATA_FIELD)
                .arrayLen()
                .localSet(sz)
                .i32Const(0)
                .localSet(i)
                .loop()
                .localGet(i)
                .localGet(sz)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(0)
                .localGet(1)
                .refCast(wrapType)
                .structGet(wrapType, WasmTypeSystem.ARRAY_DATA_FIELD)
                .localGet(i);
        if (signed) c.arrayGetS(dataArrType);
        else if (unsigned) c.arrayGetU(dataArrType);
        else c.arrayGet(dataArrType);
        c.call(boxFn);
        if (isList) c.call(col.fnListAdd);
        else c.localGet(2).call(col.fnSetAdd);
        c.localGet(changed)
                .op(WasmInstr.SimpleOp.I32_OR)
                .localSet(changed)
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(i)
                .br(1)
                .end()
                .end()
                .localGet(changed)
                .return_()
                .end();
    }
}
