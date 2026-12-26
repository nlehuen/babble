package org.babblelang.runtime.wasm;

import java.util.List;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmInstr;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;

/**
 * Emits the live {@code map.keySet()} and {@code map.entrySet()} views of WasmGC maps (BIP025).
 *
 * <p>A view is a {@code $Set} whose {@code parentMap} is its map. As in {@code java.util.HashMap},
 * its size, lookups and removals go straight to the map: an entry is looked up by its key, then
 * compared by value, so no view operation hashes a map's values. The {@code arr} and {@code size}
 * fields of a view are only a copy for the code that walks a set's elements, which must call {@link
 * #fnSync} first. Each sync fills a new array, so an iterator keeps the elements it started with.
 */
final class WasmMapViewGen {
    // Set: arr = 0, size = 1, sorted = 2, parentMap = 3, index = 4, hashes = 5, entries = 6.
    private static final int SET_PARENT_MAP = 3;
    private static final int SET_ENTRIES = 6;

    /** {@code set_sync(s)}: {@code s}, its elements copied from the map first if it is a view. */
    final int fnSync;

    /** {@code set_size(s)}: the current size of any set, without copying a view's elements. */
    final int fnSize;

    /** {@code view_lookup(s, v)}: the map position of a view's element {@code v}, or -1. */
    final int fnLookup;

    private final WasmCollectionOpsGen col;
    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;
    private final WasmHashIndexGen hashIndex;
    private final WasmModule.FuncDef dSync;
    private final WasmModule.FuncDef dSize;
    private final WasmModule.FuncDef dLookup;

    WasmMapViewGen(
            WasmCollectionOpsGen col,
            WasmModule mod,
            WasmTypeSystem ts,
            WasmRuntimeGen rt,
            WasmHashIndexGen hashIndex) {
        this.col = col;
        this.ts = ts;
        this.rt = rt;
        this.hashIndex = hashIndex;
        WasmValType set = WasmValType.ref(ts.setType);
        WasmValType i32 = WasmValType.I32;
        dSync =
                mod.addFunction(
                        "set_sync", ts.internFuncType(List.of(set), List.of(set)), List.of("s"));
        dSize =
                mod.addFunction(
                        "set_size", ts.internFuncType(List.of(set), List.of(i32)), List.of("s"));
        dLookup =
                mod.addFunction(
                        "view_lookup",
                        ts.internFuncType(List.of(set, ts.anyRef()), List.of(i32)),
                        List.of("s", "v"));
        fnSync = dSync.funcIndex();
        fnSize = dSize.funcIndex();
        fnLookup = dLookup.funcIndex();
    }

    void emit(WasmModule.FuncDef dKeySet, WasmModule.FuncDef dEntrySet) {
        emitNewView(dKeySet, false);
        emitNewView(dEntrySet, true);
        emitSync();
        emitSize();
        emitLookup();
    }

    /** Pushes whether the set in local 0 is a view, for an {@code if}. */
    void emitIsView(WasmCodeBuilder c) {
        c.localGet(0)
                .structGet(ts.setType, SET_PARENT_MAP)
                .refIsNull()
                .op(WasmInstr.SimpleOp.I32_EQZ);
    }

    /** Pushes the map of the view in local 0. */
    void emitMap(WasmCodeBuilder c) {
        c.localGet(0).structGet(ts.setType, SET_PARENT_MAP).refAsNonNull();
    }

    /** {@code map_keySet(m)} / {@code map_entrySet(m)}: an O(1) view, empty until synced. */
    private void emitNewView(WasmModule.FuncDef fn, boolean entries) {
        WasmCodeBuilder c = fn.code();
        c.i32Const(0).arrayNewDefault(ts.anyArrType).i32Const(0);
        if (entries) {
            c.i32Const(0);
        } else {
            c.localGet(0).structGet(ts.mapType, 3);
        }
        c.localGet(0)
                .refNull(ts.i32ArrType)
                .refNull(ts.i32ArrType)
                .i32Const(entries ? 1 : 0)
                .structNew(ts.setType);
    }

    private void emitSync() {
        WasmCodeBuilder c = dSync.code();
        int m = dSync.addLocal("m", WasmValType.refNull(ts.mapType), 1);
        int sz = dSync.addLocal("sz", WasmValType.I32, 1);
        int arr = dSync.addLocal("arr", WasmValType.refNull(ts.anyArrType), 1);
        int ks = dSync.addLocal("ks", WasmValType.refNull(ts.anyArrType), 1);
        int vs = dSync.addLocal("vs", WasmValType.refNull(ts.anyArrType), 1);
        int i = dSync.addLocal("i", WasmValType.I32, 1);
        c.localGet(0).structGet(ts.setType, SET_PARENT_MAP).localTee(m).refIsNull().if_();
        c.localGet(0).return_().end();
        c.localGet(m).refAsNonNull().structGet(ts.mapType, 2).localTee(sz);
        c.arrayNewDefault(ts.anyArrType).localSet(arr);
        c.localGet(m).refAsNonNull().structGet(ts.mapType, 0).localSet(ks);
        c.localGet(0).structGet(ts.setType, SET_ENTRIES).if_();
        c.localGet(m).refAsNonNull().structGet(ts.mapType, 1).localSet(vs);
        c.i32Const(0).localSet(i);
        c.loop()
                .localGet(i)
                .localGet(sz)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(arr)
                .refAsNonNull()
                .localGet(i)
                .localGet(ks)
                .refAsNonNull()
                .localGet(i)
                .arrayGet(ts.anyArrType)
                .localGet(vs)
                .refAsNonNull()
                .localGet(i)
                .arrayGet(ts.anyArrType)
                .localGet(m)
                .structNew(ts.entryType)
                .arraySet(ts.anyArrType)
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(i)
                .br(1)
                .end()
                .end();
        c.else_();
        c.localGet(arr)
                .refAsNonNull()
                .i32Const(0)
                .localGet(ks)
                .refAsNonNull()
                .i32Const(0)
                .localGet(sz)
                .arrayCopy(ts.anyArrType, ts.anyArrType);
        c.end();
        c.localGet(0).localGet(arr).refAsNonNull().structSet(ts.setType, 0);
        c.localGet(0).localGet(sz).structSet(ts.setType, 1);
        c.localGet(0);
    }

    private void emitSize() {
        WasmCodeBuilder c = dSize.code();
        emitIsView(c);
        c.if_();
        emitMap(c);
        c.structGet(ts.mapType, 2).return_().end();
        c.localGet(0).structGet(ts.setType, 1);
    }

    private void emitLookup() {
        WasmCodeBuilder c = dLookup.code();
        int e = dLookup.addLocal("e", WasmValType.refNull(ts.entryType), 2);
        int k = dLookup.addLocal("k", WasmValType.I32, 2);
        c.localGet(0).structGet(ts.setType, SET_ENTRIES).op(WasmInstr.SimpleOp.I32_EQZ).if_();
        emitMap(c);
        c.localGet(1).call(hashIndex.fnMapLookup).return_().end();
        c.localGet(1).refTest(ts.entryType).op(WasmInstr.SimpleOp.I32_EQZ).if_();
        c.i32Const(-1).return_().end();
        c.localGet(1).refCast(ts.entryType).localSet(e);
        emitMap(c);
        c.localGet(e).refAsNonNull().structGet(ts.entryType, 0);
        c.call(hashIndex.fnMapLookup).localTee(k);
        c.i32Const(0).op(WasmInstr.SimpleOp.I32_LT_S).if_().i32Const(-1).return_().end();
        // An entry of this very map stands for its key's current value, as a HashMap node does
        c.localGet(e).refAsNonNull().structGet(ts.entryType, 2);
        c.localGet(0).structGet(ts.setType, SET_PARENT_MAP).refEq();
        c.if_().localGet(k).return_().end();
        emitMap(c);
        c.structGet(ts.mapType, 1).localGet(k).arrayGet(ts.anyArrType);
        c.localGet(e).refAsNonNull().structGet(ts.entryType, 1).call(rt.fnJavaEquals);
        c.if_(WasmValType.I32).localGet(k).else_().i32Const(-1).end();
    }

    /** Removes the element in local 1 from the map of the view in local 0 and returns 1 or 0. */
    void emitRemove(WasmCodeBuilder c, int k) {
        c.localGet(0).localGet(1).call(fnLookup).localTee(k);
        c.i32Const(0).op(WasmInstr.SimpleOp.I32_LT_S).if_().i32Const(0).return_().end();
        emitMap(c);
        emitMap(c);
        c.structGet(ts.mapType, 0).localGet(k).arrayGet(ts.anyArrType);
        c.call(col.fnMapRemove).drop().i32Const(1).return_();
    }
}
