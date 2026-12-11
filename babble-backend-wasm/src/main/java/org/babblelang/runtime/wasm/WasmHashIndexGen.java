package org.babblelang.runtime.wasm;

import java.util.List;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmInstr;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;

/**
 * Emits the open-addressing hash index behind insertion-ordered WasmGC {@code Map} and {@code Set}
 * lookups.
 *
 * <p>Entries stay in insertion order in the struct's parallel {@code any} arrays; the optional
 * {@code index} field ({@code (ref null $I32Arr)}) maps keys to their position. {@code null} means
 * not built yet, a zero-length array means some key is not a hashable scalar (lookups scan
 * linearly, as before), and any other array holds {@code (pos + 1, hash)} pairs probed linearly.
 * The index is built lazily once a collection reaches {@link #MIN_INDEXED_SIZE} entries, extended
 * on append, rebuilt past half load and dropped by {@code remove}/{@code clear}. Sorted collections
 * never build one.
 *
 * <p>Only {@code null}, numbers, strings, {@code bool} and {@code char} keys are hashed: for them
 * {@code java_hash} agrees with {@code java_equals} and the key cannot change after insertion. A
 * stored scalar never {@code java_equals} a non-scalar probe, but such a probe still takes the
 * linear scan so lookups answer exactly as the unindexed collection did.
 */
final class WasmHashIndexGen {
    /** Collections smaller than this are scanned linearly, without building an index. */
    static final int MIN_INDEXED_SIZE = 8;

    /** Initial number of slots of a freshly built index (a power of two). */
    private static final int MIN_SLOTS = 16;

    /** Fibonacci hashing multiplier spreading Java's sequential small-integer hashes. */
    private static final int GOLDEN = 0x9E3779B1;

    final int fnHashable;
    final int fnBuild;
    final int fnFind;
    final int fnInsert;
    final int fnAppended;
    final int fnMapFind;
    final int fnSetFind;

    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;
    private final WasmModule.FuncDef dHashable;
    private final WasmModule.FuncDef dBuild;
    private final WasmModule.FuncDef dFind;
    private final WasmModule.FuncDef dInsert;
    private final WasmModule.FuncDef dAppended;
    private final WasmModule.FuncDef dMapFind;
    private final WasmModule.FuncDef dSetFind;

    WasmHashIndexGen(WasmModule mod, WasmTypeSystem ts, WasmRuntimeGen rt) {
        this.ts = ts;
        this.rt = rt;
        WasmValType any = ts.anyRef();
        WasmValType arr = WasmValType.refNull(ts.anyArrType);
        WasmValType idx = WasmValType.refNull(ts.i32ArrType);
        WasmValType i32 = WasmValType.I32;
        dHashable =
                mod.addFunction(
                        "hidx_hashable",
                        ts.internFuncType(List.of(any), List.of(i32)),
                        List.of("k"));
        dBuild =
                mod.addFunction(
                        "hidx_build",
                        ts.internFuncType(List.of(arr, i32), List.of(idx)),
                        List.of("keys", "sz"));
        dFind =
                mod.addFunction(
                        "hidx_find",
                        ts.internFuncType(List.of(arr, idx, any, i32), List.of(i32)),
                        List.of("keys", "idx", "k", "h"));
        dInsert =
                mod.addFunction(
                        "hidx_insert",
                        ts.internFuncType(List.of(idx, i32, i32), List.of()),
                        List.of("idx", "h", "pos"));
        dAppended =
                mod.addFunction(
                        "hidx_appended",
                        ts.internFuncType(List.of(idx, any, i32), List.of(idx)),
                        List.of("idx", "k", "pos"));
        dMapFind =
                mod.addFunction(
                        "map_find",
                        ts.internFuncType(List.of(WasmValType.ref(ts.mapType), any), List.of(i32)),
                        List.of("m", "k"));
        dSetFind =
                mod.addFunction(
                        "set_find",
                        ts.internFuncType(List.of(WasmValType.ref(ts.setType), any), List.of(i32)),
                        List.of("s", "k"));
        fnHashable = dHashable.funcIndex();
        fnBuild = dBuild.funcIndex();
        fnFind = dFind.funcIndex();
        fnInsert = dInsert.funcIndex();
        fnAppended = dAppended.funcIndex();
        fnMapFind = dMapFind.funcIndex();
        fnSetFind = dSetFind.funcIndex();
    }

    void emit() {
        emitHashable(dHashable);
        emitInsert(dInsert);
        emitFind(dFind);
        emitBuild(dBuild);
        emitAppended(dAppended);
        // Map: keys = 0, size = 2, sorted = 3, index = 4.
        emitStructFind(dMapFind, ts.mapType, 0, 2, 3, 4);
        // Set: arr = 0, size = 1, sorted = 2, index = 4.
        emitStructFind(dSetFind, ts.setType, 0, 1, 2, 4);
    }

    /** {@code hidx_hashable(k)}: 1 for {@code null}, numbers, strings, bools and chars. */
    private void emitHashable(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        c.localGet(0).refIsNull().if_().i32Const(1).return_().end();
        c.localGet(0)
                .call(rt.fnNumRank)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .localGet(0)
                .refTest(ts.stringType)
                .op(WasmInstr.SimpleOp.I32_OR)
                .localGet(0)
                .refTest(ts.boxBoolType)
                .op(WasmInstr.SimpleOp.I32_OR)
                .localGet(0)
                .refTest(ts.boxCharType)
                .op(WasmInstr.SimpleOp.I32_OR);
    }

    /** Leaves {@code (len(idx) >>> 1) - 1}, the slot mask, in {@code mask}. */
    private void emitMask(WasmCodeBuilder c, int idx, int mask) {
        c.localGet(idx)
                .refAsNonNull()
                .arrayLen()
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SHR_U)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .localSet(mask);
    }

    /** Leaves the home slot of hash {@code h} in {@code slot}. */
    private void emitHome(WasmCodeBuilder c, int h, int mask, int slot) {
        c.localGet(h)
                .i32Const(GOLDEN)
                .op(WasmInstr.SimpleOp.I32_MUL)
                .localTee(slot)
                .localGet(slot)
                .i32Const(16)
                .op(WasmInstr.SimpleOp.I32_SHR_U)
                .op(WasmInstr.SimpleOp.I32_XOR)
                .localGet(mask)
                .op(WasmInstr.SimpleOp.I32_AND)
                .localSet(slot);
    }

    /** {@code slot = (slot + 1) & mask}. */
    private static void emitNextSlot(WasmCodeBuilder c, int mask, int slot) {
        c.localGet(slot)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localGet(mask)
                .op(WasmInstr.SimpleOp.I32_AND)
                .localSet(slot);
    }

    /** Pushes {@code idx[2 * slot + field]}. */
    private void emitSlotGet(WasmCodeBuilder c, int idx, int slot, int field) {
        c.localGet(idx).refAsNonNull().localGet(slot).i32Const(1).op(WasmInstr.SimpleOp.I32_SHL);
        if (field != 0) {
            c.i32Const(field).op(WasmInstr.SimpleOp.I32_ADD);
        }
        c.arrayGet(ts.i32ArrType);
    }

    /** {@code hidx_insert(idx, h, pos)}: records an absent key's position. */
    private void emitInsert(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int mask = fn.addLocal("mask", WasmValType.I32, 3);
        int slot = fn.addLocal("slot", WasmValType.I32, 3);
        emitMask(c, 0, mask);
        emitHome(c, 1, mask, slot);
        c.loop();
        emitSlotGet(c, 0, slot, 0);
        c.if_();
        emitNextSlot(c, mask, slot);
        c.br(1).end().end();
        c.localGet(0)
                .refAsNonNull()
                .localGet(slot)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SHL)
                .localGet(2)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .arraySet(ts.i32ArrType);
        c.localGet(0)
                .refAsNonNull()
                .localGet(slot)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SHL)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localGet(1)
                .arraySet(ts.i32ArrType);
    }

    /** {@code hidx_find(keys, idx, k, h)}: the position of {@code k}, or -1. */
    private void emitFind(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int mask = fn.addLocal("mask", WasmValType.I32, 4);
        int slot = fn.addLocal("slot", WasmValType.I32, 4);
        int e = fn.addLocal("e", WasmValType.I32, 4);
        emitMask(c, 1, mask);
        emitHome(c, 3, mask, slot);
        c.loop();
        emitSlotGet(c, 1, slot, 0);
        c.localTee(e).op(WasmInstr.SimpleOp.I32_EQZ).if_().i32Const(-1).return_().end();
        emitSlotGet(c, 1, slot, 1);
        c.localGet(3).op(WasmInstr.SimpleOp.I32_EQ).if_();
        c.localGet(0)
                .refAsNonNull()
                .localGet(e)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .arrayGet(ts.anyArrType)
                .localGet(2)
                .call(rt.fnJavaEquals)
                .if_()
                .localGet(e)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .return_()
                .end();
        c.end();
        emitNextSlot(c, mask, slot);
        c.br(0).end();
        c.i32Const(-1);
    }

    /**
     * {@code hidx_build(keys, sz)}: a fresh index at most a quarter full, or a zero-length array
     * when a key is not hashable.
     */
    private void emitBuild(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int i = fn.addLocal("i", WasmValType.I32, 2);
        int slots = fn.addLocal("slots", WasmValType.I32, 2);
        int idx = fn.addLocal("idx", WasmValType.refNull(ts.i32ArrType), 2);
        c.i32Const(0).localSet(i);
        c.loop()
                .localGet(i)
                .localGet(1)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(0)
                .refAsNonNull()
                .localGet(i)
                .arrayGet(ts.anyArrType)
                .call(fnHashable)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .i32Const(0)
                .arrayNewDefault(ts.i32ArrType)
                .return_()
                .end()
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(i)
                .br(1)
                .end()
                .end();
        // slots = the smallest power of two >= max(MIN_SLOTS, 4 * sz)
        c.i32Const(MIN_SLOTS).localSet(slots);
        c.loop()
                .localGet(slots)
                .localGet(1)
                .i32Const(2)
                .op(WasmInstr.SimpleOp.I32_SHL)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(slots)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SHL)
                .localSet(slots)
                .br(1)
                .end()
                .end();
        c.localGet(slots)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SHL)
                .arrayNewDefault(ts.i32ArrType)
                .localSet(idx);
        c.i32Const(0).localSet(i);
        c.loop()
                .localGet(i)
                .localGet(1)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(idx)
                .localGet(0)
                .refAsNonNull()
                .localGet(i)
                .arrayGet(ts.anyArrType)
                .call(rt.fnJavaHash)
                .localGet(i)
                .call(fnInsert)
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(i)
                .br(1)
                .end()
                .end();
        c.localGet(idx);
    }

    /**
     * {@code hidx_appended(idx, k, pos)}: the index to store after {@code k} was appended at {@code
     * pos}, extended in place, dropped past half load, or marked unhashable.
     */
    private void emitAppended(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        c.localGet(0).refIsNull().if_().refNull(ts.i32ArrType).return_().end();
        c.localGet(0).refAsNonNull().arrayLen().op(WasmInstr.SimpleOp.I32_EQZ);
        c.if_().localGet(0).return_().end();
        c.localGet(1).call(fnHashable).op(WasmInstr.SimpleOp.I32_EQZ);
        c.if_().i32Const(0).arrayNewDefault(ts.i32ArrType).return_().end();
        // (pos + 1) entries in len / 2 slots: rebuild lazily once more than half full
        c.localGet(2)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .i32Const(2)
                .op(WasmInstr.SimpleOp.I32_SHL)
                .localGet(0)
                .refAsNonNull()
                .arrayLen()
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .if_()
                .refNull(ts.i32ArrType)
                .return_()
                .end();
        c.localGet(0).localGet(1).call(rt.fnJavaHash).localGet(2).call(fnInsert);
        c.localGet(0);
    }

    /**
     * {@code map_find(m, k)} / {@code set_find(s, k)}: the position of {@code k} among the
     * collection's keys, or -1, through the hash index when one applies.
     */
    private void emitStructFind(
            WasmModule.FuncDef fn,
            int structType,
            int keysField,
            int sizeField,
            int sortedField,
            int indexField) {
        WasmCodeBuilder c = fn.code();
        int ks = fn.addLocal("ks", WasmValType.refNull(ts.anyArrType), 2);
        int sz = fn.addLocal("sz", WasmValType.I32, 2);
        int idx = fn.addLocal("idx", WasmValType.refNull(ts.i32ArrType), 2);
        int i = fn.addLocal("i", WasmValType.I32, 2);
        c.localGet(0).structGet(structType, keysField).localSet(ks);
        c.localGet(0).structGet(structType, sizeField).localSet(sz);
        c.localGet(0)
                .structGet(structType, sortedField)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .localGet(sz)
                .i32Const(MIN_INDEXED_SIZE)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .op(WasmInstr.SimpleOp.I32_AND)
                .localGet(1)
                .call(fnHashable)
                .op(WasmInstr.SimpleOp.I32_AND)
                .if_();
        c.localGet(0).structGet(structType, indexField).localTee(idx).refIsNull().if_();
        c.localGet(ks).localGet(sz).call(fnBuild).localSet(idx);
        c.localGet(0).localGet(idx).structSet(structType, indexField);
        c.end();
        c.localGet(idx).refAsNonNull().arrayLen().if_();
        c.localGet(ks)
                .localGet(idx)
                .localGet(1)
                .localGet(1)
                .call(rt.fnJavaHash)
                .call(fnFind)
                .return_();
        c.end();
        c.end();
        c.i32Const(0).localSet(i);
        c.loop()
                .localGet(i)
                .localGet(sz)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(ks)
                .refAsNonNull()
                .localGet(i)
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
}
