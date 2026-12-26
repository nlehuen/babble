package org.babblelang.runtime.wasm;

import java.util.List;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmInstr;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;

/**
 * Emits key hashing and the open-addressing hash index behind insertion-ordered WasmGC {@code Map}
 * and {@code Set} lookups (BIP025).
 *
 * <p>Like {@code java.util.HashMap}, an insertion-ordered collection keeps the hash each key had
 * when it was added (the {@code hashes} array, parallel to the keys), and finds a key only where
 * that stored hash equals the probe's hash and {@code java_equals} holds. A key mutated after
 * insertion is therefore missed, as on the JVM. Sorted collections compare keys instead and never
 * hash them. A {@code map.entrySet()} starts without {@code hashes}: its first lookup fills them,
 * so that iterating it never hashes the map's values.
 *
 * <p>A key hashes as {@code java_hash} does, except that values compared by reference, {@code
 * $IdObject} class instances and arrays, take an identity hash: a counter value stored in the
 * object the first time it is hashed, where {@code java_hash} has a per-class constant or the
 * array's contents.
 *
 * <p>Once a collection reaches {@link #MIN_INDEXED_SIZE} entries, its {@code index} field holds
 * {@code (pos + 1, hash)} pairs probed linearly, built from the stored hashes, extended on append,
 * rebuilt past half load and dropped by {@code remove} and {@code clear}.
 */
final class WasmHashIndexGen {
    /** Collections smaller than this are scanned linearly, without building an index. */
    static final int MIN_INDEXED_SIZE = 8;

    /** Initial number of slots of a freshly built index (a power of two). */
    private static final int MIN_SLOTS = 16;

    /** Fibonacci hashing multiplier spreading Java's sequential small-integer hashes. */
    private static final int GOLDEN = 0x9E3779B1;

    // Map: keys = 0, size = 2, sorted = 3, index = 4, hashes = 5.
    static final int MAP_INDEX = 4;
    static final int MAP_HASHES = 5;
    // Set: arr = 0, size = 1, sorted = 2, parentMap = 3, index = 4, hashes = 5.
    static final int SET_INDEX = 4;
    static final int SET_HASHES = 5;

    final int fnKeyHash;
    final int fnAppended;
    final int fnRemoved;
    final int fnMapFind;
    final int fnSetFind;
    final int fnMapLookup;
    final int fnSetLookup;

    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;
    private final int gNextHash;
    private final int fnBuild;
    private final int fnFind;
    private final int fnInsert;
    private final WasmModule.FuncDef dKeyHash;
    private final WasmModule.FuncDef dBuild;
    private final WasmModule.FuncDef dFind;
    private final WasmModule.FuncDef dInsert;
    private final WasmModule.FuncDef dAppended;
    private final WasmModule.FuncDef dRemoved;
    private final WasmModule.FuncDef dMapFind;
    private final WasmModule.FuncDef dSetFind;
    private final WasmModule.FuncDef dMapLookup;
    private final WasmModule.FuncDef dSetLookup;

    WasmHashIndexGen(WasmModule mod, WasmTypeSystem ts, WasmRuntimeGen rt) {
        this.ts = ts;
        this.rt = rt;
        WasmValType any = ts.anyRef();
        WasmValType arr = WasmValType.refNull(ts.anyArrType);
        WasmValType idx = WasmValType.refNull(ts.i32ArrType);
        WasmValType i32 = WasmValType.I32;
        WasmValType map = WasmValType.ref(ts.mapType);
        WasmValType set = WasmValType.ref(ts.setType);
        gNextHash = mod.addGlobal("G_NEXT_IHASH", i32, true, ts.defaultConstExpr(WasmValType.I32));
        dKeyHash =
                mod.addFunction(
                        "hidx_key_hash",
                        ts.internFuncType(List.of(any), List.of(i32)),
                        List.of("k"));
        dBuild =
                mod.addFunction(
                        "hidx_build",
                        ts.internFuncType(List.of(idx, i32), List.of(idx)),
                        List.of("hashes", "sz"));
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
                        ts.internFuncType(List.of(idx, i32, i32), List.of(idx)),
                        List.of("idx", "h", "pos"));
        dRemoved =
                mod.addFunction(
                        "hidx_removed",
                        ts.internFuncType(List.of(idx, i32, i32, i32), List.of(idx)),
                        List.of("idx", "pos", "h", "newSz"));
        dMapFind =
                mod.addFunction(
                        "map_find",
                        ts.internFuncType(List.of(map, any, i32), List.of(i32)),
                        List.of("m", "k", "h"));
        dSetFind =
                mod.addFunction(
                        "set_find",
                        ts.internFuncType(List.of(set, any, i32), List.of(i32)),
                        List.of("s", "k", "h"));
        dMapLookup =
                mod.addFunction(
                        "map_lookup",
                        ts.internFuncType(List.of(map, any), List.of(i32)),
                        List.of("m", "k"));
        dSetLookup =
                mod.addFunction(
                        "set_lookup",
                        ts.internFuncType(List.of(set, any), List.of(i32)),
                        List.of("s", "k"));
        fnKeyHash = dKeyHash.funcIndex();
        fnBuild = dBuild.funcIndex();
        fnFind = dFind.funcIndex();
        fnInsert = dInsert.funcIndex();
        fnAppended = dAppended.funcIndex();
        fnRemoved = dRemoved.funcIndex();
        fnMapFind = dMapFind.funcIndex();
        fnSetFind = dSetFind.funcIndex();
        fnMapLookup = dMapLookup.funcIndex();
        fnSetLookup = dSetLookup.funcIndex();
    }

    void emit() {
        emitKeyHash(dKeyHash);
        emitInsert(dInsert);
        emitFind(dFind);
        emitBuild(dBuild);
        emitAppended(dAppended);
        emitRemoved(dRemoved);
        emitStructFind(dMapFind, ts.mapType, 0, 2, MAP_INDEX, MAP_HASHES);
        emitStructFind(dSetFind, ts.setType, 0, 1, SET_INDEX, SET_HASHES);
        emitStructLookup(dMapLookup, ts.mapType, 0, 2, 3, fnMapFind);
        emitStructLookup(dSetLookup, ts.setType, 0, 1, 2, fnSetFind);
    }

    /**
     * {@code hidx_key_hash(k)}: hot key fast paths ({@code $String}, {@code $BoxInt}), then the
     * identity hash of an {@code $IdObject} or {@code $ArrayBase} (assigned from {@code
     * G_NEXT_IHASH}, never 0, on first use), or else {@code java_hash(k)} ({@code BIP073-D4}).
     */
    private void emitKeyHash(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int h = fn.addLocal("h", WasmValType.I32, 1);
        // Hot keys: string and boxed int (bypass identity-hash checks).
        c.block(WasmValType.refNull(ts.anyType))
                .localGet(0)
                .brOnCastFail(0, true, false, ts.anyType, ts.stringType)
                .call(rt.fnStrHash)
                .return_()
                .end()
                .drop();
        c.block(WasmValType.refNull(ts.anyType))
                .localGet(0)
                .brOnCastFail(0, true, false, ts.anyType, ts.boxIntType)
                .structGet(ts.boxIntType, 0)
                .return_()
                .end()
                .drop();
        emitIdentityHash(c, fn, h, ts.idObjectType, WasmTypeSystem.OBJECT_IHASH_FIELD);
        emitIdentityHash(c, fn, h, ts.arrayBaseType, WasmTypeSystem.ARRAY_IHASH_FIELD);
        c.localGet(0).call(rt.fnJavaHash);
    }

    /** Returns the identity hash in {@code field} when {@code k} is a {@code type}. */
    private void emitIdentityHash(
            WasmCodeBuilder c, WasmModule.FuncDef fn, int h, int type, int field) {
        int obj = fn.addLocal("id_" + type, WasmValType.ref(type), 1);
        c.block(WasmValType.refNull(ts.anyType))
                .localGet(0)
                .brOnCastFail(0, true, false, ts.anyType, type)
                .localTee(obj)
                .structGet(type, field)
                .localTee(h)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .globalGet(gNextHash)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localTee(h)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .i32Const(1)
                .localSet(h)
                .end()
                .localGet(h)
                .globalSet(gNextHash)
                .localGet(obj)
                .localGet(h)
                .structSet(type, field)
                .end()
                .localGet(h)
                .return_()
                .end()
                .drop();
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

    /** {@code hidx_find(keys, idx, k, h)}: the position of {@code k} stored with hash {@code h}. */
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

    /** {@code hidx_build(hashes, sz)}: a fresh index at most a quarter full. */
    private void emitBuild(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int i = fn.addLocal("i", WasmValType.I32, 2);
        int slots = fn.addLocal("slots", WasmValType.I32, 2);
        int idx = fn.addLocal("idx", WasmValType.refNull(ts.i32ArrType), 2);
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
                .arrayGet(ts.i32ArrType)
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
     * {@code hidx_appended(idx, h, pos)}: the index to store once a key hashing to {@code h} was
     * appended at {@code pos}, extended in place or dropped past half load.
     */
    private void emitAppended(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        c.localGet(0).refIsNull().if_().refNull(ts.i32ArrType).return_().end();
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
        c.localGet(0).localGet(1).localGet(2).call(fnInsert);
        c.localGet(0);
    }

    /**
     * {@code hidx_removed(idx, pos, h, newSz)}: maintains the open-addressed index in place after
     * removing dense entry {@code pos} (with hash {@code h}), using backward-shift deletion and
     * decrementing dense positions {@code > pos} ({@code BIP073-D3}, {@code BIP073-Q6}).
     */
    private void emitRemoved(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int len = fn.addLocal("len", WasmValType.I32, 4);
        int mask = fn.addLocal("mask", WasmValType.I32, 4);
        int hole = fn.addLocal("hole", WasmValType.I32, 4);
        int cur = fn.addLocal("cur", WasmValType.I32, 4);
        int target = fn.addLocal("target", WasmValType.I32, 4);
        int e = fn.addLocal("e", WasmValType.I32, 4);
        int hc = fn.addLocal("hc", WasmValType.I32, 4);
        int home = fn.addLocal("home", WasmValType.I32, 4);
        int p = fn.addLocal("p", WasmValType.I32, 4);

        c.localGet(0).refIsNull().if_().refNull(ts.i32ArrType).return_().end();
        // Drop index if collection shrank below MIN_INDEXED_SIZE or below 1/8 load (shrink lazily).
        c.localGet(3)
                .i32Const(MIN_INDEXED_SIZE)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .refNull(ts.i32ArrType)
                .return_()
                .end();
        c.localGet(0).refAsNonNull().arrayLen().localTee(len);
        c.i32Const(MIN_SLOTS * 2)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .localGet(3)
                .i32Const(4)
                .op(WasmInstr.SimpleOp.I32_SHL)
                .localGet(len)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .op(WasmInstr.SimpleOp.I32_AND)
                .if_()
                .refNull(ts.i32ArrType)
                .return_()
                .end();

        c.localGet(len)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SHR_U)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .localSet(mask);
        c.localGet(1).i32Const(1).op(WasmInstr.SimpleOp.I32_ADD).localSet(target);
        emitHome(c, 2, mask, hole);

        // Step 1: locate the slot holding target = pos + 1
        c.block().loop();
        emitSlotGet(c, 0, hole, 0);
        c.localTee(e).op(WasmInstr.SimpleOp.I32_EQZ).if_().refNull(ts.i32ArrType).return_().end();
        c.localGet(e).localGet(target).op(WasmInstr.SimpleOp.I32_EQ).brIf(1);
        emitNextSlot(c, mask, hole);
        c.br(0).end().end();

        // Step 2: backward-shift subsequent probe-chain entries into hole
        c.localGet(hole).localSet(cur);
        emitNextSlot(c, mask, cur);
        c.block().loop();
        emitSlotGet(c, 0, cur, 0);
        c.localTee(e).op(WasmInstr.SimpleOp.I32_EQZ).brIf(1);
        emitSlotGet(c, 0, cur, 1);
        c.localSet(hc);
        emitHome(c, hc, mask, home);
        // Move cur into hole iff ((hole - home) & mask) < ((cur - home) & mask)
        c.localGet(hole)
                .localGet(home)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .localGet(mask)
                .op(WasmInstr.SimpleOp.I32_AND)
                .localGet(cur)
                .localGet(home)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .localGet(mask)
                .op(WasmInstr.SimpleOp.I32_AND)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(0)
                .refAsNonNull()
                .localGet(hole)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SHL)
                .localGet(e)
                .arraySet(ts.i32ArrType)
                .localGet(0)
                .refAsNonNull()
                .localGet(hole)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SHL)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localGet(hc)
                .arraySet(ts.i32ArrType)
                .localGet(cur)
                .localSet(hole)
                .end();
        emitNextSlot(c, mask, cur);
        c.br(0).end().end();

        // Clear vacated final hole slot
        c.localGet(0)
                .refAsNonNull()
                .localGet(hole)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SHL)
                .i32Const(0)
                .arraySet(ts.i32ArrType);
        c.localGet(0)
                .refAsNonNull()
                .localGet(hole)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SHL)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .i32Const(0)
                .arraySet(ts.i32ArrType);

        // Step 3: decrement dense positions > pos + 1 (skipped completely on O(1) tail removal!)
        c.localGet(1)
                .localGet(3)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .i32Const(0)
                .localSet(p)
                .loop()
                .localGet(p)
                .localGet(len)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(0)
                .refAsNonNull()
                .localGet(p)
                .arrayGet(ts.i32ArrType)
                .localTee(e)
                .localGet(target)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .if_()
                .localGet(0)
                .refAsNonNull()
                .localGet(p)
                .localGet(e)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .arraySet(ts.i32ArrType)
                .end()
                .localGet(p)
                .i32Const(2)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(p)
                .br(1)
                .end()
                .end()
                .end();

        c.localGet(0);
    }

    /**
     * {@code map_find(m, k, h)} / {@code set_find(s, k, h)}: the position of the key of an
     * insertion-ordered collection stored with hash {@code h} that {@code java_equals} {@code k},
     * or -1. Fills the {@code hashes} array first when the collection has none yet.
     */
    private void emitStructFind(
            WasmModule.FuncDef fn,
            int structType,
            int keysField,
            int sizeField,
            int indexField,
            int hashesField) {
        WasmCodeBuilder c = fn.code();
        int ks = fn.addLocal("ks", WasmValType.refNull(ts.anyArrType), 3);
        int hs = fn.addLocal("hs", WasmValType.refNull(ts.i32ArrType), 3);
        int sz = fn.addLocal("sz", WasmValType.I32, 3);
        int idx = fn.addLocal("idx", WasmValType.refNull(ts.i32ArrType), 3);
        int i = fn.addLocal("i", WasmValType.I32, 3);
        c.localGet(0).structGet(structType, keysField).localSet(ks);
        c.localGet(0).structGet(structType, sizeField).localSet(sz);
        c.localGet(0).structGet(structType, hashesField).localTee(hs).refIsNull().if_();
        c.localGet(ks).refAsNonNull().arrayLen().arrayNewDefault(ts.i32ArrType).localSet(hs);
        c.i32Const(0).localSet(i);
        c.loop().localGet(i).localGet(sz).op(WasmInstr.SimpleOp.I32_LT_S).if_();
        c.localGet(hs)
                .refAsNonNull()
                .localGet(i)
                .localGet(ks)
                .refAsNonNull()
                .localGet(i)
                .arrayGet(ts.anyArrType)
                .call(fnKeyHash)
                .arraySet(ts.i32ArrType);
        c.localGet(i).i32Const(1).op(WasmInstr.SimpleOp.I32_ADD).localSet(i).br(1).end().end();
        c.localGet(0).localGet(hs).structSet(structType, hashesField);
        c.end();
        c.localGet(sz).i32Const(MIN_INDEXED_SIZE).op(WasmInstr.SimpleOp.I32_GE_S).if_();
        c.localGet(0).structGet(structType, indexField).localTee(idx).refIsNull().if_();
        c.localGet(hs).localGet(sz).call(fnBuild).localSet(idx);
        c.localGet(0).localGet(idx).structSet(structType, indexField);
        c.end();
        c.localGet(ks).localGet(idx).localGet(1).localGet(2).call(fnFind).return_();
        c.end();
        c.i32Const(0).localSet(i);
        c.loop()
                .localGet(i)
                .localGet(sz)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(hs)
                .refAsNonNull()
                .localGet(i)
                .arrayGet(ts.i32ArrType)
                .localGet(2)
                .op(WasmInstr.SimpleOp.I32_EQ)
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

    /**
     * {@code map_lookup(m, k)} / {@code set_lookup(s, k)}: the position of {@code k}, or -1, by
     * hash in an insertion-ordered collection and by {@code O(log n)} binary search in a sorted one
     * ({@code BIP073-D3}).
     */
    private void emitStructLookup(
            WasmModule.FuncDef fn,
            int structType,
            int keysField,
            int sizeField,
            int sortedField,
            int findFn) {
        WasmCodeBuilder c = fn.code();
        int ks = fn.addLocal("ks", WasmValType.ref(ts.anyArrType), 2);
        int lo = fn.addLocal("lo", WasmValType.I32, 2);
        int hi = fn.addLocal("hi", WasmValType.I32, 2);
        int mid = fn.addLocal("mid", WasmValType.I32, 2);
        int cmp = fn.addLocal("cmp", WasmValType.I32, 2);
        c.localGet(0).structGet(structType, sortedField).op(WasmInstr.SimpleOp.I32_EQZ).if_();
        c.localGet(0).localGet(1).localGet(1).call(fnKeyHash).call(findFn).return_();
        c.end();
        c.localGet(0).structGet(structType, keysField).localSet(ks);
        c.i32Const(0).localSet(lo);
        c.localGet(0).structGet(structType, sizeField).localSet(hi);
        // Binary search with rt.fnCompare; catch incomparable-type exceptions and return -1.
        c.block(); // done (depth 1 from try_table)
        c.block(WasmValType.EXNREF); // catch_incomp (depth 0 from try_table)
        c.tryTable(List.of(WasmInstr.CatchClause.catchAllRef(0)));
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
                .localGet(mid)
                .arrayGet(ts.anyArrType);
        rt.emitStringLit(c, "a");
        rt.emitStringLit(c, "b");
        c.i32Const(0)
                .call(rt.fnCompare)
                .localTee(cmp)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .localGet(ks)
                .localGet(mid)
                .arrayGet(ts.anyArrType)
                .localGet(1)
                .call(rt.fnJavaEquals)
                .if_()
                .localGet(mid)
                .return_()
                .end()
                .i32Const(-1)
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
        c.end(); // end try_table
        c.br(1); // normal completion -> jump past catch_incomp
        c.end(); // end catch_incomp -> stack: exnref
        c.drop();
        c.end(); // end done
        c.i32Const(-1);
    }
}
