package org.babblelang.runtime.wasm;

import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmInstr;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;

/**
 * Emits WasmGC {@code Set}/{@code SortedSet}, {@code Entry}, {@code Map}/{@code SortedMap}, and
 * {@code Iterator} runtime operations for {@link WasmCollectionOpsGen}.
 */
final class WasmMapSetOpsGen {
    private final WasmCollectionOpsGen col;
    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;
    private final WasmListOpsGen listOps;
    private final WasmHashIndexGen hashIndex;

    WasmMapSetOpsGen(
            WasmCollectionOpsGen col,
            WasmTypeSystem ts,
            WasmRuntimeGen rt,
            WasmListOpsGen listOps,
            WasmHashIndexGen hashIndex) {
        this.col = col;
        this.ts = ts;
        this.rt = rt;
        this.listOps = listOps;
        this.hashIndex = hashIndex;
    }

    // ---------------------------------------------------------------- Set / SortedSet

    void emitSetOps(
            WasmModule.FuncDef dNew,
            WasmModule.FuncDef dAdd,
            WasmModule.FuncDef dContains,
            WasmModule.FuncDef dRem,
            WasmModule.FuncDef dClear,
            WasmModule.FuncDef dFirst,
            WasmModule.FuncDef dLast,
            WasmModule.FuncDef dAddAll,
            WasmModule.FuncDef dIter) {
        // set_new(sorted, cap)
        {
            WasmCodeBuilder c = dNew.code();
            int cap = dNew.addLocal("cap", WasmValType.I32, 2);
            c.i32Const(4)
                    .localGet(1)
                    .localGet(1)
                    .i32Const(4)
                    .op(WasmInstr.SimpleOp.I32_LT_S)
                    .select()
                    .localSet(cap);
            c.localGet(cap)
                    .arrayNewDefault(ts.anyArrType)
                    .i32Const(0)
                    .localGet(0)
                    .refNull(ts.mapType)
                    .refNull(ts.i32ArrType)
                    .localGet(0)
                    .if_(WasmValType.refNull(ts.i32ArrType))
                    .refNull(ts.i32ArrType)
                    .else_()
                    .localGet(cap)
                    .arrayNewDefault(ts.i32ArrType)
                    .end()
                    .structNew(ts.setType);
        }

        // set_contains(s, v)
        dContains
                .code()
                .localGet(0)
                .localGet(1)
                .call(hashIndex.fnSetLookup)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_GE_S);

        // set_add(s, v, line) -> 1 if added, 0 if already present
        {
            WasmCodeBuilder c = dAdd.code();
            int arr = dAdd.addLocal("arr", WasmValType.refNull(ts.anyArrType), 3);
            int sz = dAdd.addLocal("sz", WasmValType.I32, 3);
            int cap = dAdd.addLocal("cap", WasmValType.I32, 3);
            int lo = dAdd.addLocal("lo", WasmValType.I32, 3);
            int hi = dAdd.addLocal("hi", WasmValType.I32, 3);
            int mid = dAdd.addLocal("mid", WasmValType.I32, 3);
            int pos = dAdd.addLocal("pos", WasmValType.I32, 3);
            int cmp = dAdd.addLocal("cmp", WasmValType.I32, 3);
            int grown = dAdd.addLocal("grown", WasmValType.refNull(ts.anyArrType), 3);
            int h = dAdd.addLocal("h", WasmValType.I32, 3);
            int hashes = dAdd.addLocal("hashes", WasmValType.refNull(ts.i32ArrType), 3);
            int grownH = dAdd.addLocal("grownH", WasmValType.refNull(ts.i32ArrType), 3);

            // Map.keySet() views do not support add()
            c.localGet(0).structGet(ts.setType, 3).refIsNull().op(WasmInstr.SimpleOp.I32_EQZ).if_();
            rt.emitStringLit(c, "UnsupportedOperationException");
            c.localGet(2).call(rt.fnThrowMsg).unreachable().end();

            c.localGet(0).structGet(ts.setType, 0).localTee(arr).arrayLen().localSet(cap);
            c.localGet(0).structGet(ts.setType, 1).localSet(sz);

            // Find insertion position (or detect duplicate)
            c.localGet(0).structGet(ts.setType, 2).if_();
            // Sorted set: validate comparability even on the first element (matching TreeSet)
            c.localGet(sz).op(WasmInstr.SimpleOp.I32_EQZ).if_().localGet(1).localGet(1);
            rt.emitStringLit(c, "a");
            rt.emitStringLit(c, "b");
            c.localGet(2).call(rt.fnCompare).drop().end();
            // Sorted set: O(log n) binary search with rt.fnCompare (BIP073-D3)
            c.i32Const(0).localSet(lo).localGet(sz).localSet(hi);
            c.loop()
                    .localGet(lo)
                    .localGet(hi)
                    .op(WasmInstr.SimpleOp.I32_LT_S)
                    .if_()
                    .localGet(lo)
                    .localGet(hi)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_SHR_U)
                    .localSet(mid)
                    .localGet(1)
                    .localGet(arr)
                    .refAsNonNull()
                    .localGet(mid)
                    .arrayGet(ts.anyArrType);
            rt.emitStringLit(c, "a");
            rt.emitStringLit(c, "b");
            c.localGet(2)
                    .call(rt.fnCompare)
                    .localTee(cmp)
                    .op(WasmInstr.SimpleOp.I32_EQZ)
                    .if_()
                    .i32Const(0)
                    .return_()
                    .end()
                    .localGet(cmp)
                    .i32Const(0)
                    .op(WasmInstr.SimpleOp.I32_LT_S)
                    .if_()
                    .localGet(mid)
                    .localSet(hi)
                    .else_()
                    .localGet(mid)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .localSet(lo)
                    .end()
                    .br(1)
                    .end()
                    .end();
            c.localGet(lo).localSet(pos);
            c.else_();
            // Unsorted (insertion-ordered): duplicate check then append at sz
            c.localGet(1).call(hashIndex.fnKeyHash).localSet(h);
            c.localGet(0)
                    .localGet(1)
                    .localGet(h)
                    .call(hashIndex.fnSetFind)
                    .i32Const(0)
                    .op(WasmInstr.SimpleOp.I32_GE_S)
                    .if_()
                    .i32Const(0)
                    .return_()
                    .end();
            c.localGet(sz).localSet(pos);
            c.end();

            // Grow backing array if full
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
                    .structSet(ts.setType, 0)
                    .localGet(grown)
                    .localSet(arr)
                    .end();
            emitGrowHashes(c, hashes, grownH, sz, ts.setType, WasmHashIndexGen.SET_HASHES);
            // Shift right from pos via bulk array.copy (BIP073-D3)
            c.localGet(sz)
                    .localGet(pos)
                    .op(WasmInstr.SimpleOp.I32_GT_S)
                    .if_()
                    .localGet(arr)
                    .refAsNonNull()
                    .localGet(pos)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .localGet(arr)
                    .refAsNonNull()
                    .localGet(pos)
                    .localGet(sz)
                    .localGet(pos)
                    .op(WasmInstr.SimpleOp.I32_SUB)
                    .arrayCopy(ts.anyArrType, ts.anyArrType)
                    .end();
            c.localGet(arr).refAsNonNull().localGet(pos).localGet(1).arraySet(ts.anyArrType);
            c.localGet(0)
                    .localGet(sz)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .structSet(ts.setType, 1);
            emitRecordHash(c, hashes, h, sz, ts.setType, WasmHashIndexGen.SET_INDEX);
            c.i32Const(1);
        }

        // set_remove(s, v) — bulk array.copy shift + in-place hash-index maintenance (BIP073-D3)
        {
            WasmCodeBuilder c = dRem.code();
            int arr = dRem.addLocal("arr", WasmValType.refNull(ts.anyArrType), 2);
            int hashes = dRem.addLocal("hashes", WasmValType.refNull(ts.i32ArrType), 2);
            int sz = dRem.addLocal("sz", WasmValType.I32, 2);
            int k = dRem.addLocal("k", WasmValType.I32, 2);
            int remH = dRem.addLocal("remH", WasmValType.I32, 2);
            c.localGet(0)
                    .localGet(1)
                    .call(hashIndex.fnSetLookup)
                    .localTee(k)
                    .i32Const(0)
                    .op(WasmInstr.SimpleOp.I32_LT_S)
                    .if_()
                    .i32Const(0)
                    .return_()
                    .end();
            c.localGet(0).structGet(ts.setType, 0).localSet(arr);
            c.localGet(0)
                    .structGet(ts.setType, 1)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_SUB)
                    .localSet(sz);
            c.localGet(0)
                    .structGet(ts.setType, WasmHashIndexGen.SET_HASHES)
                    .localTee(hashes)
                    .refIsNull()
                    .op(WasmInstr.SimpleOp.I32_EQZ)
                    .if_()
                    .localGet(hashes)
                    .refAsNonNull()
                    .localGet(k)
                    .arrayGet(ts.i32ArrType)
                    .localSet(remH)
                    .end();
            emitShiftHashesLeft(c, ts.setType, WasmHashIndexGen.SET_HASHES, k, sz);
            c.localGet(sz)
                    .localGet(k)
                    .op(WasmInstr.SimpleOp.I32_GT_S)
                    .if_()
                    .localGet(arr)
                    .refAsNonNull()
                    .localGet(k)
                    .localGet(arr)
                    .refAsNonNull()
                    .localGet(k)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .localGet(sz)
                    .localGet(k)
                    .op(WasmInstr.SimpleOp.I32_SUB)
                    .arrayCopy(ts.anyArrType, ts.anyArrType)
                    .end();
            c.localGet(arr).refAsNonNull().localGet(sz).refNull(ts.anyType).arraySet(ts.anyArrType);
            c.localGet(0).localGet(sz).structSet(ts.setType, 1);
            // Maintain open-addressed index in place via backward-shift deletion (BIP073-Q6)
            c.localGet(0)
                    .localGet(0)
                    .structGet(ts.setType, WasmHashIndexGen.SET_INDEX)
                    .localGet(k)
                    .localGet(remH)
                    .localGet(sz)
                    .call(hashIndex.fnRemoved)
                    .structSet(ts.setType, WasmHashIndexGen.SET_INDEX);
            c.localGet(0)
                    .structGet(ts.setType, 3)
                    .refIsNull()
                    .op(WasmInstr.SimpleOp.I32_EQZ)
                    .if_()
                    .localGet(0)
                    .structGet(ts.setType, 3)
                    .refAsNonNull()
                    .localGet(1)
                    .call(col.fnMapRemove)
                    .drop()
                    .end();
            c.i32Const(1);
        }

        {
            WasmCodeBuilder c = dClear.code();
            int sz = dClear.addLocal("sz", WasmValType.I32, 1);
            c.localGet(0)
                    .structGet(ts.setType, 1)
                    .localTee(sz)
                    .i32Const(0)
                    .op(WasmInstr.SimpleOp.I32_GT_S)
                    .if_()
                    .localGet(0)
                    .structGet(ts.setType, 0)
                    .i32Const(0)
                    .refNull(ts.anyType)
                    .localGet(sz)
                    .arrayFill(ts.anyArrType)
                    .end();
            c.localGet(0)
                    .i32Const(0)
                    .structSet(ts.setType, 1)
                    .localGet(0)
                    .refNull(ts.i32ArrType)
                    .structSet(ts.setType, 4)
                    .localGet(0)
                    .structGet(ts.setType, 3)
                    .refIsNull()
                    .op(WasmInstr.SimpleOp.I32_EQZ)
                    .if_()
                    .localGet(0)
                    .structGet(ts.setType, 3)
                    .refAsNonNull()
                    .call(col.fnMapClear)
                    .end();
        }

        // set_first(s, line)
        {
            WasmCodeBuilder c = dFirst.code();
            c.localGet(0).structGet(ts.setType, 1).op(WasmInstr.SimpleOp.I32_EQZ).if_();
            rt.emitStringLit(c, "Empty set");
            c.localGet(1).call(rt.fnThrowMsg).unreachable().end();
            c.localGet(0).structGet(ts.setType, 0).i32Const(0).arrayGet(ts.anyArrType);
        }
        // set_last(s, line)
        {
            WasmCodeBuilder c = dLast.code();
            c.localGet(0).structGet(ts.setType, 1).op(WasmInstr.SimpleOp.I32_EQZ).if_();
            rt.emitStringLit(c, "Empty set");
            c.localGet(1).call(rt.fnThrowMsg).unreachable().end();
            c.localGet(0)
                    .structGet(ts.setType, 0)
                    .localGet(0)
                    .structGet(ts.setType, 1)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_SUB)
                    .arrayGet(ts.anyArrType);
        }

        listOps.emitCollectionAddAll(dAddAll, false);

        dIter.code()
                .localGet(0)
                .structGet(ts.setType, 0)
                .localGet(0)
                .structGet(ts.setType, 1)
                .i32Const(0)
                .structNew(ts.collectionIterType);
    }

    // ---------------------------------------------------------------- Entry & Map / SortedMap

    void emitEntryNew(WasmModule.FuncDef d) {
        d.code().localGet(0).localGet(1).refNull(ts.mapType).structNew(ts.entryType);
    }

    void emitEntrySetValue(WasmModule.FuncDef d) {
        WasmCodeBuilder c = d.code();
        int prev = d.addLocal("prev", ts.anyRef(), 3);
        c.localGet(0).structGet(ts.entryType, 1).localSet(prev);
        c.localGet(0).localGet(1).structSet(ts.entryType, 1);
        c.localGet(0)
                .structGet(ts.entryType, 2)
                .refIsNull()
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .localGet(0)
                .structGet(ts.entryType, 2)
                .refAsNonNull()
                .localGet(0)
                .structGet(ts.entryType, 0)
                .localGet(1)
                .localGet(2)
                .call(col.fnMapPut)
                .drop()
                .end();
        c.localGet(prev);
    }

    void emitMapOps(
            WasmModule.FuncDef dNew,
            WasmModule.FuncDef dPut,
            WasmModule.FuncDef dGet,
            WasmModule.FuncDef dGetDef,
            WasmModule.FuncDef dGetFill,
            WasmModule.FuncDef dHasK,
            WasmModule.FuncDef dHasV,
            WasmModule.FuncDef dRem,
            WasmModule.FuncDef dClear,
            WasmModule.FuncDef dKeys,
            WasmModule.FuncDef dVals,
            WasmModule.FuncDef dEntries,
            WasmModule.FuncDef dFirstK,
            WasmModule.FuncDef dLastK,
            WasmModule.FuncDef dPutAll) {
        // map_new(sorted, cap)
        {
            WasmCodeBuilder c = dNew.code();
            int cap = dNew.addLocal("cap", WasmValType.I32, 2);
            c.i32Const(4)
                    .localGet(1)
                    .localGet(1)
                    .i32Const(4)
                    .op(WasmInstr.SimpleOp.I32_LT_S)
                    .select()
                    .localSet(cap);
            c.localGet(cap)
                    .arrayNewDefault(ts.anyArrType)
                    .localGet(cap)
                    .arrayNewDefault(ts.anyArrType)
                    .i32Const(0)
                    .localGet(0)
                    .refNull(ts.i32ArrType)
                    .localGet(0)
                    .if_(WasmValType.refNull(ts.i32ArrType))
                    .refNull(ts.i32ArrType)
                    .else_()
                    .localGet(cap)
                    .arrayNewDefault(ts.i32ArrType)
                    .end()
                    .structNew(ts.mapType);
        }

        // map_put(m, k, v, line) -> previous value or null
        {
            WasmCodeBuilder c = dPut.code();
            int ks = dPut.addLocal("ks", WasmValType.refNull(ts.anyArrType), 4);
            int vs = dPut.addLocal("vs", WasmValType.refNull(ts.anyArrType), 4);
            int sz = dPut.addLocal("sz", WasmValType.I32, 4);
            int cap = dPut.addLocal("cap", WasmValType.I32, 4);
            int lo = dPut.addLocal("lo", WasmValType.I32, 4);
            int hi = dPut.addLocal("hi", WasmValType.I32, 4);
            int mid = dPut.addLocal("mid", WasmValType.I32, 4);
            int pos = dPut.addLocal("pos", WasmValType.I32, 4);
            int cmp = dPut.addLocal("cmp", WasmValType.I32, 4);
            int prev = dPut.addLocal("prev", ts.anyRef(), 4);
            int gKs = dPut.addLocal("gKs", WasmValType.refNull(ts.anyArrType), 4);
            int gVs = dPut.addLocal("gVs", WasmValType.refNull(ts.anyArrType), 4);
            int h = dPut.addLocal("h", WasmValType.I32, 4);
            int hashes = dPut.addLocal("hashes", WasmValType.refNull(ts.i32ArrType), 4);
            int grownH = dPut.addLocal("grownH", WasmValType.refNull(ts.i32ArrType), 4);

            c.localGet(0).structGet(ts.mapType, 0).localTee(ks).arrayLen().localSet(cap);
            c.localGet(0).structGet(ts.mapType, 1).localSet(vs);
            c.localGet(0).structGet(ts.mapType, 2).localSet(sz);

            c.localGet(0).structGet(ts.mapType, 3).if_();
            // Sorted map: validate key comparability even on first entry (matching TreeMap)
            c.localGet(sz).op(WasmInstr.SimpleOp.I32_EQZ).if_().localGet(1).localGet(1);
            rt.emitStringLit(c, "a");
            rt.emitStringLit(c, "b");
            c.localGet(3).call(rt.fnCompare).drop().end();
            // Sorted map: O(log n) binary search via rt.fnCompare (BIP073-D3)
            c.i32Const(0).localSet(lo).localGet(sz).localSet(hi);
            c.loop()
                    .localGet(lo)
                    .localGet(hi)
                    .op(WasmInstr.SimpleOp.I32_LT_S)
                    .if_()
                    .localGet(lo)
                    .localGet(hi)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_SHR_U)
                    .localSet(mid)
                    .localGet(1)
                    .localGet(ks)
                    .refAsNonNull()
                    .localGet(mid)
                    .arrayGet(ts.anyArrType);
            rt.emitStringLit(c, "a");
            rt.emitStringLit(c, "b");
            c.localGet(3)
                    .call(rt.fnCompare)
                    .localTee(cmp)
                    .op(WasmInstr.SimpleOp.I32_EQZ)
                    .if_()
                    .localGet(vs)
                    .refAsNonNull()
                    .localGet(mid)
                    .arrayGet(ts.anyArrType)
                    .localSet(prev)
                    .localGet(vs)
                    .refAsNonNull()
                    .localGet(mid)
                    .localGet(2)
                    .arraySet(ts.anyArrType)
                    .localGet(prev)
                    .return_()
                    .end()
                    .localGet(cmp)
                    .i32Const(0)
                    .op(WasmInstr.SimpleOp.I32_LT_S)
                    .if_()
                    .localGet(mid)
                    .localSet(hi)
                    .else_()
                    .localGet(mid)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .localSet(lo)
                    .end()
                    .br(1)
                    .end()
                    .end();
            c.localGet(lo).localSet(pos);
            c.else_();
            // Insertion-ordered map: replace an existing key's value in place
            c.localGet(1).call(hashIndex.fnKeyHash).localSet(h);
            c.localGet(0)
                    .localGet(1)
                    .localGet(h)
                    .call(hashIndex.fnMapFind)
                    .localTee(pos)
                    .i32Const(0)
                    .op(WasmInstr.SimpleOp.I32_GE_S)
                    .if_()
                    .localGet(vs)
                    .refAsNonNull()
                    .localGet(pos)
                    .arrayGet(ts.anyArrType)
                    .localSet(prev)
                    .localGet(vs)
                    .refAsNonNull()
                    .localGet(pos)
                    .localGet(2)
                    .arraySet(ts.anyArrType)
                    .localGet(prev)
                    .return_()
                    .end();
            c.localGet(sz).localSet(pos);
            c.end();

            // Grow if full, shift right if sorted, store (k, v) at pos, update size & hash index
            emitMapInsertAtPos(c, ks, vs, sz, cap, pos, 2, h, gKs, gVs, hashes, grownH);
            c.refNull(ts.anyType);
        }

        // map_get(m, k)
        {
            WasmCodeBuilder c = dGet.code();
            int i = dGet.addLocal("i", WasmValType.I32, 2);
            c.localGet(0)
                    .localGet(1)
                    .call(hashIndex.fnMapLookup)
                    .localTee(i)
                    .i32Const(0)
                    .op(WasmInstr.SimpleOp.I32_LT_S)
                    .if_()
                    .refNull(ts.anyType)
                    .return_()
                    .end();
            c.localGet(0).structGet(ts.mapType, 1).localGet(i).arrayGet(ts.anyArrType);
        }

        // map_getOrDefault(m, k, def)
        {
            WasmCodeBuilder c = dGetDef.code();
            int i = dGetDef.addLocal("i", WasmValType.I32, 3);
            c.localGet(0)
                    .localGet(1)
                    .call(hashIndex.fnMapLookup)
                    .localTee(i)
                    .i32Const(0)
                    .op(WasmInstr.SimpleOp.I32_LT_S)
                    .if_()
                    .localGet(2)
                    .return_()
                    .end();
            c.localGet(0).structGet(ts.mapType, 1).localGet(i).arrayGet(ts.anyArrType);
        }

        // map_getOrFill(m, k, fn, passKey, line) -> existing or newly inserted value (single
        // lookup)
        emitMapGetOrFill(dGetFill);

        // map_containsKey(m, k)
        dHasK.code()
                .localGet(0)
                .localGet(1)
                .call(hashIndex.fnMapLookup)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_GE_S);

        // map_containsValue(m, v)
        {
            WasmCodeBuilder c = dHasV.code();
            int vs = dHasV.addLocal("vs", WasmValType.refNull(ts.anyArrType), 2);
            int sz = dHasV.addLocal("sz", WasmValType.I32, 2);
            int i = dHasV.addLocal("i", WasmValType.I32, 2);
            c.localGet(0).structGet(ts.mapType, 1).localSet(vs);
            c.localGet(0).structGet(ts.mapType, 2).localSet(sz);
            c.i32Const(0).localSet(i);
            c.loop()
                    .localGet(i)
                    .localGet(sz)
                    .op(WasmInstr.SimpleOp.I32_LT_S)
                    .if_()
                    .localGet(vs)
                    .refAsNonNull()
                    .localGet(i)
                    .arrayGet(ts.anyArrType)
                    .localGet(1)
                    .call(rt.fnJavaEquals)
                    .if_()
                    .i32Const(1)
                    .return_()
                    .end()
                    .localGet(i)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .localSet(i)
                    .br(1)
                    .end()
                    .end();
            c.i32Const(0);
        }

        // map_remove(m, k) -> old val or null (bulk array.copy + in-place hash-index maintenance)
        {
            WasmCodeBuilder c = dRem.code();
            int ks = dRem.addLocal("ks", WasmValType.refNull(ts.anyArrType), 2);
            int vs = dRem.addLocal("vs", WasmValType.refNull(ts.anyArrType), 2);
            int hashes = dRem.addLocal("hashes", WasmValType.refNull(ts.i32ArrType), 2);
            int sz = dRem.addLocal("sz", WasmValType.I32, 2);
            int k = dRem.addLocal("k", WasmValType.I32, 2);
            int remH = dRem.addLocal("remH", WasmValType.I32, 2);
            int prev = dRem.addLocal("prev", ts.anyRef(), 2);
            c.localGet(0)
                    .localGet(1)
                    .call(hashIndex.fnMapLookup)
                    .localTee(k)
                    .i32Const(0)
                    .op(WasmInstr.SimpleOp.I32_LT_S)
                    .if_()
                    .refNull(ts.anyType)
                    .return_()
                    .end();
            c.localGet(0).structGet(ts.mapType, 0).localSet(ks);
            c.localGet(0).structGet(ts.mapType, 1).localSet(vs);
            c.localGet(0)
                    .structGet(ts.mapType, 2)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_SUB)
                    .localSet(sz);
            c.localGet(vs).refAsNonNull().localGet(k).arrayGet(ts.anyArrType).localSet(prev);
            c.localGet(0)
                    .structGet(ts.mapType, WasmHashIndexGen.MAP_HASHES)
                    .localTee(hashes)
                    .refIsNull()
                    .op(WasmInstr.SimpleOp.I32_EQZ)
                    .if_()
                    .localGet(hashes)
                    .refAsNonNull()
                    .localGet(k)
                    .arrayGet(ts.i32ArrType)
                    .localSet(remH)
                    .end();
            emitShiftHashesLeft(c, ts.mapType, WasmHashIndexGen.MAP_HASHES, k, sz);
            c.localGet(sz)
                    .localGet(k)
                    .op(WasmInstr.SimpleOp.I32_GT_S)
                    .if_()
                    .localGet(ks)
                    .refAsNonNull()
                    .localGet(k)
                    .localGet(ks)
                    .refAsNonNull()
                    .localGet(k)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .localGet(sz)
                    .localGet(k)
                    .op(WasmInstr.SimpleOp.I32_SUB)
                    .arrayCopy(ts.anyArrType, ts.anyArrType)
                    .localGet(vs)
                    .refAsNonNull()
                    .localGet(k)
                    .localGet(vs)
                    .refAsNonNull()
                    .localGet(k)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .localGet(sz)
                    .localGet(k)
                    .op(WasmInstr.SimpleOp.I32_SUB)
                    .arrayCopy(ts.anyArrType, ts.anyArrType)
                    .end();
            c.localGet(ks).refAsNonNull().localGet(sz).refNull(ts.anyType).arraySet(ts.anyArrType);
            c.localGet(vs).refAsNonNull().localGet(sz).refNull(ts.anyType).arraySet(ts.anyArrType);
            c.localGet(0).localGet(sz).structSet(ts.mapType, 2);
            // Maintain open-addressed index in place via backward-shift deletion (BIP073-Q6)
            c.localGet(0)
                    .localGet(0)
                    .structGet(ts.mapType, WasmHashIndexGen.MAP_INDEX)
                    .localGet(k)
                    .localGet(remH)
                    .localGet(sz)
                    .call(hashIndex.fnRemoved)
                    .structSet(ts.mapType, WasmHashIndexGen.MAP_INDEX);
            c.localGet(prev);
        }

        {
            WasmCodeBuilder c = dClear.code();
            int sz = dClear.addLocal("sz", WasmValType.I32, 1);
            c.localGet(0)
                    .structGet(ts.mapType, 2)
                    .localTee(sz)
                    .i32Const(0)
                    .op(WasmInstr.SimpleOp.I32_GT_S)
                    .if_()
                    .localGet(0)
                    .structGet(ts.mapType, 0)
                    .i32Const(0)
                    .refNull(ts.anyType)
                    .localGet(sz)
                    .arrayFill(ts.anyArrType)
                    .localGet(0)
                    .structGet(ts.mapType, 1)
                    .i32Const(0)
                    .refNull(ts.anyType)
                    .localGet(sz)
                    .arrayFill(ts.anyArrType)
                    .end();
            c.localGet(0)
                    .i32Const(0)
                    .structSet(ts.mapType, 2)
                    .localGet(0)
                    .refNull(ts.i32ArrType)
                    .structSet(ts.mapType, 4);
        }

        // map_keySet(m): a snapshot of the keys (and their stored hashes) whose removals write
        // through to the map
        {
            WasmCodeBuilder c = dKeys.code();
            int sz = dKeys.addLocal("sz", WasmValType.I32, 1);
            int cap = dKeys.addLocal("cap", WasmValType.I32, 1);
            int arr = dKeys.addLocal("arr", WasmValType.refNull(ts.anyArrType), 1);
            int hashes = dKeys.addLocal("hashes", WasmValType.refNull(ts.i32ArrType), 1);
            c.localGet(0).structGet(ts.mapType, 2).localTee(sz).localSet(cap);
            c.localGet(cap)
                    .i32Const(4)
                    .op(WasmInstr.SimpleOp.I32_LT_S)
                    .if_()
                    .i32Const(4)
                    .localSet(cap)
                    .end();
            c.localGet(cap)
                    .arrayNewDefault(ts.anyArrType)
                    .localTee(arr)
                    .i32Const(0)
                    .localGet(0)
                    .structGet(ts.mapType, 0)
                    .refAsNonNull()
                    .i32Const(0)
                    .localGet(sz)
                    .arrayCopy(ts.anyArrType, ts.anyArrType);
            c.localGet(0)
                    .structGet(ts.mapType, WasmHashIndexGen.MAP_HASHES)
                    .refIsNull()
                    .op(WasmInstr.SimpleOp.I32_EQZ)
                    .if_()
                    .localGet(cap)
                    .arrayNewDefault(ts.i32ArrType)
                    .localTee(hashes)
                    .i32Const(0)
                    .localGet(0)
                    .structGet(ts.mapType, WasmHashIndexGen.MAP_HASHES)
                    .refAsNonNull()
                    .i32Const(0)
                    .localGet(sz)
                    .arrayCopy(ts.i32ArrType, ts.i32ArrType)
                    .end();
            c.localGet(arr)
                    .refAsNonNull()
                    .localGet(sz)
                    .localGet(0)
                    .structGet(ts.mapType, 3)
                    .localGet(0)
                    .refNull(ts.i32ArrType)
                    .localGet(hashes)
                    .structNew(ts.setType);
        }

        // map_values(m) — single allocation + bulk array.copy (BIP073-D3)
        {
            WasmCodeBuilder c = dVals.code();
            int sz = dVals.addLocal("sz", WasmValType.I32, 1);
            int cap = dVals.addLocal("cap", WasmValType.I32, 1);
            int out = dVals.addLocal("out", WasmValType.refNull(ts.anyArrType), 1);
            c.localGet(0).structGet(ts.mapType, 2).localSet(sz);
            c.i32Const(4)
                    .localGet(sz)
                    .localGet(sz)
                    .i32Const(4)
                    .op(WasmInstr.SimpleOp.I32_LT_S)
                    .select()
                    .localTee(cap)
                    .arrayNewDefault(ts.anyArrType)
                    .localSet(out);
            c.localGet(sz)
                    .if_()
                    .localGet(out)
                    .refAsNonNull()
                    .i32Const(0)
                    .localGet(0)
                    .structGet(ts.mapType, 1)
                    .i32Const(0)
                    .localGet(sz)
                    .arrayCopy(ts.anyArrType, ts.anyArrType)
                    .end();
            c.localGet(out)
                    .refAsNonNull()
                    .localGet(sz)
                    .refNull(ts.listType)
                    .i32Const(0)
                    .structNew(ts.listType);
        }
        // map_entrySet(m) — direct pre-sized population without O(n) re-dedup (BIP073-D3)
        {
            WasmCodeBuilder c = dEntries.code();
            int i = dEntries.addLocal("i", WasmValType.I32, 1);
            int sz = dEntries.addLocal("sz", WasmValType.I32, 1);
            int cap = dEntries.addLocal("cap", WasmValType.I32, 1);
            int ks = dEntries.addLocal("ks", WasmValType.ref(ts.anyArrType), 1);
            int vs = dEntries.addLocal("vs", WasmValType.ref(ts.anyArrType), 1);
            int arr = dEntries.addLocal("arr", WasmValType.ref(ts.anyArrType), 1);
            int hashes = dEntries.addLocal("hashes", WasmValType.ref(ts.i32ArrType), 1);
            int ek = dEntries.addLocal("ek", ts.anyRef(), 1);
            int ev = dEntries.addLocal("ev", ts.anyRef(), 1);
            c.localGet(0).structGet(ts.mapType, 0).localSet(ks);
            c.localGet(0).structGet(ts.mapType, 1).localSet(vs);
            c.localGet(0).structGet(ts.mapType, 2).localSet(sz);
            c.i32Const(4)
                    .localGet(sz)
                    .localGet(sz)
                    .i32Const(4)
                    .op(WasmInstr.SimpleOp.I32_LT_S)
                    .select()
                    .localTee(cap)
                    .arrayNewDefault(ts.anyArrType)
                    .localSet(arr);
            c.localGet(cap).arrayNewDefault(ts.i32ArrType).localSet(hashes);
            c.i32Const(0).localSet(i);
            c.loop()
                    .localGet(i)
                    .localGet(sz)
                    .op(WasmInstr.SimpleOp.I32_LT_S)
                    .if_()
                    .localGet(ks)
                    .localGet(i)
                    .arrayGet(ts.anyArrType)
                    .localSet(ek)
                    .localGet(vs)
                    .localGet(i)
                    .arrayGet(ts.anyArrType)
                    .localSet(ev)
                    .localGet(arr)
                    .localGet(i)
                    .localGet(ek)
                    .localGet(ev)
                    .localGet(0)
                    .structNew(ts.entryType)
                    .arraySet(ts.anyArrType)
                    .localGet(hashes)
                    .localGet(i)
                    .localGet(ek)
                    .call(rt.fnJavaHash)
                    .localGet(ev)
                    .call(rt.fnJavaHash)
                    .op(WasmInstr.SimpleOp.I32_XOR)
                    .arraySet(ts.i32ArrType)
                    .localGet(i)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .localSet(i)
                    .br(1)
                    .end()
                    .end();
            c.localGet(arr)
                    .localGet(sz)
                    .i32Const(0)
                    .refNull(ts.mapType)
                    .refNull(ts.i32ArrType)
                    .localGet(hashes)
                    .structNew(ts.setType);
        }
        // map_firstKey / lastKey
        {
            WasmCodeBuilder c = dFirstK.code();
            c.localGet(0).structGet(ts.mapType, 2).op(WasmInstr.SimpleOp.I32_EQZ).if_();
            rt.emitStringLit(c, "Empty map");
            c.localGet(1).call(rt.fnThrowMsg).unreachable().end();
            c.localGet(0).structGet(ts.mapType, 0).i32Const(0).arrayGet(ts.anyArrType);
        }
        {
            WasmCodeBuilder c = dLastK.code();
            c.localGet(0).structGet(ts.mapType, 2).op(WasmInstr.SimpleOp.I32_EQZ).if_();
            rt.emitStringLit(c, "Empty map");
            c.localGet(1).call(rt.fnThrowMsg).unreachable().end();
            c.localGet(0)
                    .structGet(ts.mapType, 0)
                    .localGet(0)
                    .structGet(ts.mapType, 2)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_SUB)
                    .arrayGet(ts.anyArrType);
        }
        // map_putAll(m, src, line)
        {
            WasmCodeBuilder c = dPutAll.code();
            int i = dPutAll.addLocal("i", WasmValType.I32, 3);
            int sz = dPutAll.addLocal("sz", WasmValType.I32, 3);
            int sm = dPutAll.addLocal("sm", WasmValType.refNull(ts.mapType), 3);
            c.localGet(1).refIsNull().if_();
            rt.emitStringLit(c, "NullPointerException");
            c.localGet(2).call(rt.fnThrowMsg).unreachable().end();
            c.localGet(1)
                    .refTest(ts.mapType)
                    .if_()
                    .localGet(1)
                    .refCast(ts.mapType)
                    .localTee(sm)
                    .structGet(ts.mapType, 2)
                    .localSet(sz)
                    .i32Const(0)
                    .localSet(i)
                    .loop()
                    .localGet(i)
                    .localGet(sz)
                    .op(WasmInstr.SimpleOp.I32_LT_S)
                    .if_()
                    .localGet(0)
                    .localGet(sm)
                    .refAsNonNull()
                    .structGet(ts.mapType, 0)
                    .localGet(i)
                    .arrayGet(ts.anyArrType)
                    .localGet(sm)
                    .refAsNonNull()
                    .structGet(ts.mapType, 1)
                    .localGet(i)
                    .arrayGet(ts.anyArrType)
                    .localGet(2)
                    .call(col.fnMapPut)
                    .drop()
                    .localGet(i)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .localSet(i)
                    .br(1)
                    .end()
                    .end()
                    .end();
        }
    }

    // ---------------------------------------------------------------- Stored key hashes

    /**
     * Doubles the collection's {@code hashes} array (if any) when {@code sz} reaches its length,
     * leaving the current array in local {@code hashes}; local 0 is the collection.
     */
    private void emitGrowHashes(
            WasmCodeBuilder c, int hashes, int grown, int sz, int structType, int field) {
        c.localGet(0).structGet(structType, field).localSet(hashes);
        c.localGet(hashes)
                .refIsNull()
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .localGet(sz)
                .localGet(hashes)
                .refAsNonNull()
                .arrayLen()
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .if_()
                .localGet(hashes)
                .refAsNonNull()
                .arrayLen()
                .i32Const(2)
                .op(WasmInstr.SimpleOp.I32_MUL)
                .arrayNewDefault(ts.i32ArrType)
                .localTee(grown)
                .i32Const(0)
                .localGet(hashes)
                .refAsNonNull()
                .i32Const(0)
                .localGet(sz)
                .arrayCopy(ts.i32ArrType, ts.i32ArrType)
                .localGet(0)
                .localGet(grown)
                .structSet(structType, field)
                .localGet(grown)
                .localSet(hashes)
                .end()
                .end();
    }

    /**
     * Records hash {@code h} of the key just appended at {@code pos} in the {@code hashes} array
     * (null for sorted collections) and in the index; local 0 is the collection.
     */
    private void emitRecordHash(
            WasmCodeBuilder c, int hashes, int h, int pos, int structType, int indexField) {
        c.localGet(hashes)
                .refIsNull()
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .localGet(hashes)
                .refAsNonNull()
                .localGet(pos)
                .localGet(h)
                .arraySet(ts.i32ArrType)
                .localGet(0)
                .localGet(0)
                .structGet(structType, indexField)
                .localGet(h)
                .localGet(pos)
                .call(hashIndex.fnAppended)
                .structSet(structType, indexField)
                .end();
    }

    /**
     * Shifts the stored hashes after removed position {@code k} one slot left, where {@code sz} is
     * the size after removal; local 0 is the collection.
     */
    private void emitShiftHashesLeft(WasmCodeBuilder c, int structType, int field, int k, int sz) {
        c.localGet(sz)
                .localGet(k)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .if_()
                .localGet(0)
                .structGet(structType, field)
                .refIsNull()
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .localGet(0)
                .structGet(structType, field)
                .refAsNonNull()
                .localGet(k)
                .localGet(0)
                .structGet(structType, field)
                .refAsNonNull()
                .localGet(k)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localGet(sz)
                .localGet(k)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .arrayCopy(ts.i32ArrType, ts.i32ArrType)
                .end()
                .end();
    }

    /**
     * Grows {@code ks}/{@code vs}/{@code hashes} if {@code sz >= cap}, shifts right from {@code
     * pos} for sorted maps, writes {@code (local 1, valLocal)} at {@code pos}, increments size, and
     * records the already-computed hash {@code h}.
     */
    private void emitMapInsertAtPos(
            WasmCodeBuilder c,
            int ks,
            int vs,
            int sz,
            int cap,
            int pos,
            int valLocal,
            int h,
            int gKs,
            int gVs,
            int hashes,
            int grownH) {
        c.localGet(sz)
                .localGet(cap)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .if_()
                .localGet(cap)
                .i32Const(2)
                .op(WasmInstr.SimpleOp.I32_MUL)
                .arrayNewDefault(ts.anyArrType)
                .localTee(gKs)
                .i32Const(0)
                .localGet(ks)
                .refAsNonNull()
                .i32Const(0)
                .localGet(sz)
                .arrayCopy(ts.anyArrType, ts.anyArrType)
                .localGet(cap)
                .i32Const(2)
                .op(WasmInstr.SimpleOp.I32_MUL)
                .arrayNewDefault(ts.anyArrType)
                .localTee(gVs)
                .i32Const(0)
                .localGet(vs)
                .refAsNonNull()
                .i32Const(0)
                .localGet(sz)
                .arrayCopy(ts.anyArrType, ts.anyArrType)
                .localGet(0)
                .localGet(gKs)
                .refAsNonNull()
                .structSet(ts.mapType, 0)
                .localGet(0)
                .localGet(gVs)
                .refAsNonNull()
                .structSet(ts.mapType, 1)
                .localGet(gKs)
                .localSet(ks)
                .localGet(gVs)
                .localSet(vs)
                .end();
        emitGrowHashes(c, hashes, grownH, sz, ts.mapType, WasmHashIndexGen.MAP_HASHES);
        c.localGet(sz)
                .localGet(pos)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .if_()
                .localGet(ks)
                .refAsNonNull()
                .localGet(pos)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localGet(ks)
                .refAsNonNull()
                .localGet(pos)
                .localGet(sz)
                .localGet(pos)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .arrayCopy(ts.anyArrType, ts.anyArrType)
                .localGet(vs)
                .refAsNonNull()
                .localGet(pos)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localGet(vs)
                .refAsNonNull()
                .localGet(pos)
                .localGet(sz)
                .localGet(pos)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .arrayCopy(ts.anyArrType, ts.anyArrType)
                .end();
        c.localGet(ks).refAsNonNull().localGet(pos).localGet(1).arraySet(ts.anyArrType);
        c.localGet(vs).refAsNonNull().localGet(pos).localGet(valLocal).arraySet(ts.anyArrType);
        c.localGet(0)
                .localGet(sz)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .structSet(ts.mapType, 2);
        emitRecordHash(c, hashes, h, sz, ts.mapType, WasmHashIndexGen.MAP_INDEX);
    }

    /**
     * Single-lookup {@code map_getOrFill(m, k, fn, passKey, line)}: probes once (binary search for
     * sorted maps, hash index for insertion-ordered maps) and fills in place on a miss or {@code
     * null} entry without re-probing.
     */
    private void emitMapGetOrFill(WasmModule.FuncDef dGetFill) {
        WasmCodeBuilder c = dGetFill.code();
        int ks = dGetFill.addLocal("ks", WasmValType.refNull(ts.anyArrType), 5);
        int vs = dGetFill.addLocal("vs", WasmValType.refNull(ts.anyArrType), 5);
        int sz = dGetFill.addLocal("sz", WasmValType.I32, 5);
        int cap = dGetFill.addLocal("cap", WasmValType.I32, 5);
        int lo = dGetFill.addLocal("lo", WasmValType.I32, 5);
        int hi = dGetFill.addLocal("hi", WasmValType.I32, 5);
        int mid = dGetFill.addLocal("mid", WasmValType.I32, 5);
        int pos = dGetFill.addLocal("pos", WasmValType.I32, 5);
        int cmp = dGetFill.addLocal("cmp", WasmValType.I32, 5);
        int found = dGetFill.addLocal("found", WasmValType.I32, 5);
        int h = dGetFill.addLocal("h", WasmValType.I32, 5);
        int gKs = dGetFill.addLocal("gKs", WasmValType.refNull(ts.anyArrType), 5);
        int gVs = dGetFill.addLocal("gVs", WasmValType.refNull(ts.anyArrType), 5);
        int hashes = dGetFill.addLocal("hashes", WasmValType.refNull(ts.i32ArrType), 5);
        int grownH = dGetFill.addLocal("grownH", WasmValType.refNull(ts.i32ArrType), 5);
        int fnBase = dGetFill.addLocal("fnBase", WasmValType.refNull(ts.fnBaseType), 5);
        int argsArr = dGetFill.addLocal("argsArr", WasmValType.refNull(ts.anyArrType), 5);
        int val = dGetFill.addLocal("val", ts.anyRef(), 5);

        c.localGet(2).refTest(ts.fnBaseType).op(WasmInstr.SimpleOp.I32_EQZ).if_();
        rt.emitStringLit(c, "Not callable");
        c.localGet(4).call(rt.fnThrowMsg).unreachable().end();
        c.localGet(2).refCast(ts.fnBaseType).localSet(fnBase);

        c.localGet(0).structGet(ts.mapType, 0).localTee(ks).arrayLen().localSet(cap);
        c.localGet(0).structGet(ts.mapType, 1).localSet(vs);
        c.localGet(0).structGet(ts.mapType, 2).localSet(sz);

        c.localGet(0).structGet(ts.mapType, 3).if_();
        // Sorted map: single O(log n) binary search locating either match or insertion index
        c.i32Const(0).localSet(lo).localGet(sz).localSet(hi);
        c.block()
                .loop()
                .localGet(lo)
                .localGet(hi)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(lo)
                .localGet(hi)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SHR_U)
                .localSet(mid)
                .localGet(1)
                .localGet(ks)
                .refAsNonNull()
                .localGet(mid)
                .arrayGet(ts.anyArrType);
        rt.emitStringLit(c, "a");
        rt.emitStringLit(c, "b");
        c.localGet(4)
                .call(rt.fnCompare)
                .localTee(cmp)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .localGet(mid)
                .localSet(pos)
                .i32Const(1)
                .localSet(found)
                .br(3)
                .end()
                .localGet(cmp)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(mid)
                .localSet(hi)
                .else_()
                .localGet(mid)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(lo)
                .end()
                .br(1)
                .end()
                .end()
                .end();
        c.localGet(found).op(WasmInstr.SimpleOp.I32_EQZ).if_().localGet(lo).localSet(pos).end();
        c.else_();
        // Insertion-ordered map: single hash computation + hash index probe
        c.localGet(1).call(hashIndex.fnKeyHash).localSet(h);
        c.localGet(0)
                .localGet(1)
                .localGet(h)
                .call(hashIndex.fnMapFind)
                .localTee(pos)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .if_()
                .i32Const(1)
                .localSet(found)
                .else_()
                .localGet(sz)
                .localSet(pos)
                .end();
        c.end();

        // Hit fast path: return immediately if key exists with a non-null value
        c.localGet(found)
                .if_()
                .localGet(vs)
                .refAsNonNull()
                .localGet(pos)
                .arrayGet(ts.anyArrType)
                .localTee(val)
                .refIsNull()
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .localGet(val)
                .return_()
                .end()
                .end();

        // Invoke builder (0-arg or 1-arg)
        c.localGet(3)
                .if_(WasmValType.ref(ts.anyArrType))
                .localGet(1)
                .arrayNewFixed(ts.anyArrType, 1)
                .else_()
                .arrayNewFixed(ts.anyArrType, 0)
                .end()
                .localSet(argsArr);
        c.localGet(fnBase)
                .refAsNonNull()
                .localGet(argsArr)
                .refAsNonNull()
                .refNull(ts.anyArrType)
                .localGet(fnBase)
                .refAsNonNull()
                .structGet(ts.fnBaseType, 0)
                .callRef(ts.genericCallSigType)
                .localTee(val)
                .refIsNull()
                .if_()
                .refNull(ts.anyType)
                .return_()
                .end();

        // In-place fill: overwrite existing null entry or insert at already-located pos
        c.localGet(found)
                .if_()
                .localGet(vs)
                .refAsNonNull()
                .localGet(pos)
                .localGet(val)
                .arraySet(ts.anyArrType)
                .localGet(val)
                .return_()
                .end();
        c.localGet(0)
                .structGet(ts.mapType, 3)
                .localGet(sz)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .op(WasmInstr.SimpleOp.I32_AND)
                .if_()
                .localGet(1)
                .localGet(1);
        rt.emitStringLit(c, "a");
        rt.emitStringLit(c, "b");
        c.localGet(4).call(rt.fnCompare).drop().end();
        emitMapInsertAtPos(c, ks, vs, sz, cap, pos, val, h, gKs, gVs, hashes, grownH);
        c.localGet(val);
    }

    // ---------------------------------------------------------------- Iterator

    void emitIterOps(WasmModule.FuncDef dHas, WasmModule.FuncDef dNext) {
        dHas.code()
                .localGet(0)
                .structGet(ts.collectionIterType, 2)
                .localGet(0)
                .structGet(ts.collectionIterType, 1)
                .op(WasmInstr.SimpleOp.I32_LT_S);
        WasmCodeBuilder c = dNext.code();
        int p = dNext.addLocal("p", WasmValType.I32, 2);
        c.localGet(0)
                .structGet(ts.collectionIterType, 2)
                .localTee(p)
                .localGet(0)
                .structGet(ts.collectionIterType, 1)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .if_();
        rt.emitStringLit(c, "No such element");
        c.localGet(1).call(rt.fnThrowMsg).unreachable().end();
        c.localGet(0)
                .localGet(p)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .structSet(ts.collectionIterType, 2);
        c.localGet(0).structGet(ts.collectionIterType, 0).localGet(p).arrayGet(ts.anyArrType);
    }
}
