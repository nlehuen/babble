package org.babblelang.runtime.wasm;

import java.util.List;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmInstr.MemOpKind;
import org.babblelang.backend.wasm.WasmInstr.SimdLaneOp;
import org.babblelang.backend.wasm.WasmInstr.SimpleOp;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;

/**
 * {@code BIP089-D2} / {@code BIP089-D9} / {@code BIP089-P6}: Opt-in shared linear memory ({@code
 * $mem_shared}, {@code SharedArrayBuffer}-backed {@code WebAssembly.Memory}) and {@code Atomics}
 * coordination substrate for {@code BIP072} worker-pool parallelism.
 *
 * <p>Strictly lazy: modules that never invoke {@link #ensureSharedMemory(int, int)} emit zero
 * shared memory imports and zero atomic helpers.
 *
 * <p>Layout of {@code $mem_shared}:
 *
 * <ul>
 *   <li>{@code [0 .. 4095]} — 4 KiB atomic control header:
 *       <ul>
 *         <li>{@code 0}: {@code CTRL_CHUNK_COUNTER} ({@code i32}, dynamic work-stealing cursor)
 *         <li>{@code 4}: {@code CTRL_CANCEL_FLAG} ({@code i32}, cooperative cancellation latch)
 *         <li>{@code 8}: {@code CTRL_DONE_FUTEX} ({@code i32}, worker completion counter + futex)
 *         <li>{@code 12}: {@code CTRL_ERROR_LATCH} ({@code i32}, first worker failure latch)
 *         <li>{@code 16}: {@code CTRL_RO_SLAB_CURSOR} ({@code i32}, 16-byte aligned bump offset
 *             within {@code shared_ro_slab})
 *       </ul>
 *   <li>{@code [4096 .. ]} — {@code shared_ro_slab}: read-only staged {@code Sync} ({@code const
 *       shared}) primitive arrays and immutable tensors read directly by all workers (including
 *       {@code v128.load} SIMD) without per-worker WasmGC heap copies.
 * </ul>
 */
public final class WasmSharedMemGen {
    public static final String SHARED_IMPORT_MODULE = "babble_shared";
    public static final String SHARED_IMPORT_NAME = "memory";

    public static final int CTRL_CHUNK_COUNTER = 0;
    public static final int CTRL_CANCEL_FLAG = 4;
    public static final int CTRL_DONE_FUTEX = 8;
    public static final int CTRL_ERROR_LATCH = 12;
    public static final int CTRL_RO_SLAB_CURSOR = 16;
    public static final int RO_SLAB_BASE = 4096;

    public static final int DEFAULT_INITIAL_PAGES = 4;
    public static final int DEFAULT_MAX_PAGES = 256;

    private final WasmModule mod;
    private final WasmTypeSystem ts;

    private int sharedMemIdx = -1;
    private int fnClaimChunk = -1;
    private int fnSetCancel = -1;
    private int fnIsCancelled = -1;
    private int fnMarkDone = -1;
    private int fnWaitDone = -1;
    private int fnStageRoF32 = -1;
    private int fnSharedDotF32 = -1;

    public WasmSharedMemGen(WasmModule mod, WasmTypeSystem ts) {
        this.mod = mod;
        this.ts = ts;
    }

    public boolean hasSharedMemory() {
        return sharedMemIdx >= 0;
    }

    public int sharedMemoryIndex() {
        return sharedMemIdx;
    }

    /**
     * Imports {@code (import "babble_shared" "memory" (memory $mem_shared min max shared))} once
     * and returns its memory index.
     */
    public int ensureSharedMemory(int initialPages, int maxPages) {
        if (sharedMemIdx >= 0) {
            return sharedMemIdx;
        }
        int init = Math.max(1, initialPages);
        int max = Math.max(init, maxPages);
        sharedMemIdx =
                mod.addMemoryImport(
                        SHARED_IMPORT_MODULE,
                        SHARED_IMPORT_NAME,
                        WasmModule.Limits.shared(init, max),
                        "mem_shared");
        return sharedMemIdx;
    }

    public int ensureSharedMemory() {
        return ensureSharedMemory(DEFAULT_INITIAL_PAGES, DEFAULT_MAX_PAGES);
    }

    /**
     * Emits {@code shared_claim_chunk(chunkSize: i32) -> i32}: atomically advances {@code
     * CTRL_CHUNK_COUNTER} by {@code chunkSize} and returns the previous index.
     */
    public int ensureClaimChunk() {
        if (fnClaimChunk >= 0) return fnClaimChunk;
        int m = ensureSharedMemory();
        WasmValType i32 = WasmValType.I32;
        var fn =
                mod.addFunction(
                        "shared_claim_chunk",
                        ts.internFuncType(List.of(i32), List.of(i32)),
                        List.of("chunkSize"));
        fnClaimChunk = fn.funcIndex();
        fn.code()
                .i32Const(CTRL_CHUNK_COUNTER)
                .localGet(0)
                .memOp(MemOpKind.I32_ATOMIC_RMW_ADD, 2, 0, m);
        return fnClaimChunk;
    }

    /** Emits {@code shared_set_cancel(flag: i32)}: atomically stores cancellation state. */
    public int ensureSetCancel() {
        if (fnSetCancel >= 0) return fnSetCancel;
        int m = ensureSharedMemory();
        WasmValType i32 = WasmValType.I32;
        var fn =
                mod.addFunction(
                        "shared_set_cancel",
                        ts.internFuncType(List.of(i32), List.of()),
                        List.of("flag"));
        fnSetCancel = fn.funcIndex();
        fn.code().i32Const(CTRL_CANCEL_FLAG).localGet(0).memOp(MemOpKind.I32_ATOMIC_STORE, 2, 0, m);
        return fnSetCancel;
    }

    /** Emits {@code shared_is_cancelled() -> i32}: atomically loads cancellation state. */
    public int ensureIsCancelled() {
        if (fnIsCancelled >= 0) return fnIsCancelled;
        int m = ensureSharedMemory();
        WasmValType i32 = WasmValType.I32;
        var fn =
                mod.addFunction(
                        "shared_is_cancelled",
                        ts.internFuncType(List.of(), List.of(i32)),
                        List.of());
        fnIsCancelled = fn.funcIndex();
        fn.code().i32Const(CTRL_CANCEL_FLAG).memOp(MemOpKind.I32_ATOMIC_LOAD, 2, 0, m);
        return fnIsCancelled;
    }

    /**
     * Emits {@code shared_mark_done() -> i32}: atomically increments {@code CTRL_DONE_FUTEX} and
     * notifies all waiters via {@code memory.atomic.notify}.
     */
    public int ensureMarkDone() {
        if (fnMarkDone >= 0) return fnMarkDone;
        int m = ensureSharedMemory();
        WasmValType i32 = WasmValType.I32;
        var fn =
                mod.addFunction(
                        "shared_mark_done", ts.internFuncType(List.of(), List.of(i32)), List.of());
        fnMarkDone = fn.funcIndex();
        int prev = fn.addLocal("prev", i32, 0);
        WasmCodeBuilder c = fn.code();
        c.i32Const(CTRL_DONE_FUTEX)
                .i32Const(1)
                .memOp(MemOpKind.I32_ATOMIC_RMW_ADD, 2, 0, m)
                .localSet(prev);
        c.i32Const(CTRL_DONE_FUTEX)
                .i32Const(1)
                .memOp(MemOpKind.MEMORY_ATOMIC_NOTIFY, 2, 0, m)
                .drop();
        c.localGet(prev).i32Const(1).op(SimpleOp.I32_ADD);
        return fnMarkDone;
    }

    /**
     * Emits {@code shared_wait_done(expected: i32, timeoutNs: i64) -> i32}: waits on {@code
     * CTRL_DONE_FUTEX} using {@code memory.atomic.wait32} until the counter reaches {@code
     * expected}.
     */
    public int ensureWaitDone() {
        if (fnWaitDone >= 0) return fnWaitDone;
        int m = ensureSharedMemory();
        WasmValType i32 = WasmValType.I32;
        WasmValType i64 = WasmValType.I64;
        var fn =
                mod.addFunction(
                        "shared_wait_done",
                        ts.internFuncType(List.of(i32, i64), List.of(i32)),
                        List.of("expected", "timeoutNs"));
        fnWaitDone = fn.funcIndex();
        int cur = fn.addLocal("cur", i32, 2);
        WasmCodeBuilder c = fn.code();
        c.block().loop();
        c.i32Const(CTRL_DONE_FUTEX).memOp(MemOpKind.I32_ATOMIC_LOAD, 2, 0, m).localSet(cur);
        c.localGet(cur).localGet(0).op(SimpleOp.I32_GE_S).brIf(1);
        c.i32Const(CTRL_DONE_FUTEX)
                .localGet(cur)
                .localGet(1)
                .memOp(MemOpKind.MEMORY_ATOMIC_WAIT32, 2, 0, m)
                .i32Const(2)
                .op(SimpleOp.I32_EQ)
                .brIf(1);
        c.br(0).end().end();
        c.localGet(cur);
        return fnWaitDone;
    }

    /**
     * Emits {@code shared_stage_ro_f32(src: (ref $F32Arr), srcOff: i32, count: i32) -> i32}:
     * atomically reserves a 16-byte aligned slice in {@code shared_ro_slab}, copies {@code count}
     * floats once, issues {@code atomic.fence}, and returns the byte offset in {@code $mem_shared}.
     */
    public int ensureStageRoF32() {
        if (fnStageRoF32 >= 0) return fnStageRoF32;
        int m = ensureSharedMemory();
        WasmValType i32 = WasmValType.I32;
        WasmValType refF32 = WasmValType.ref(ts.f32ArrType);
        var fn =
                mod.addFunction(
                        "shared_stage_ro_f32",
                        ts.internFuncType(List.of(refF32, i32, i32), List.of(i32)),
                        List.of("src", "srcOff", "count"));
        fnStageRoF32 = fn.funcIndex();
        int bytes = fn.addLocal("bytes", i32, 3);
        int base = fn.addLocal("base", i32, 3);
        int i = fn.addLocal("i", i32, 3);
        WasmCodeBuilder c = fn.code();

        c.localGet(2)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .i32Const(15)
                .op(SimpleOp.I32_ADD)
                .i32Const(-16)
                .op(SimpleOp.I32_AND)
                .localSet(bytes);
        c.i32Const(CTRL_RO_SLAB_CURSOR)
                .localGet(bytes)
                .memOp(MemOpKind.I32_ATOMIC_RMW_ADD, 2, 0, m)
                .i32Const(RO_SLAB_BASE)
                .op(SimpleOp.I32_ADD)
                .localSet(base);

        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(2).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(base)
                .localGet(i)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_ADD)
                .localGet(0)
                .localGet(1)
                .localGet(i)
                .op(SimpleOp.I32_ADD)
                .arrayGet(ts.f32ArrType)
                .memOp(MemOpKind.F32_STORE, 2, 0, m);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.atomicFence();
        c.localGet(base);
        return fnStageRoF32;
    }

    /**
     * Emits {@code shared_simd_dot_f32(ptrA: i32, ptrB: i32, len: i32) -> f32}: bit-exact 4-way
     * {@code f32x4} {@code v128} SIMD dot product reading directly from {@code $mem_shared}'s
     * {@code shared_ro_slab} without copying into the worker's WasmGC heap ({@code BIP089-D9}).
     */
    public int ensureSharedSimdDotF32() {
        if (fnSharedDotF32 >= 0) return fnSharedDotF32;
        int m = ensureSharedMemory();
        WasmValType i32 = WasmValType.I32;
        WasmValType f32 = WasmValType.F32;
        WasmValType v128 = WasmValType.V128;
        var fn =
                mod.addFunction(
                        "shared_simd_dot_f32",
                        ts.internFuncType(List.of(i32, i32, i32), List.of(f32)),
                        List.of("ptrA", "ptrB", "len"));
        fnSharedDotF32 = fn.funcIndex();
        int i = fn.addLocal("i", i32, 3);
        int lim = fn.addLocal("lim", i32, 3);
        int off = fn.addLocal("off", i32, 3);
        int acc = fn.addLocal("acc", v128, 3);
        int sum = fn.addLocal("sum", f32, 3);
        WasmCodeBuilder c = fn.code();

        c.f32Const(0.0f).op(SimpleOp.F32X4_SPLAT).localSet(acc);
        c.localGet(2).i32Const(-4).op(SimpleOp.I32_AND).localSet(lim);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(lim).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(i).i32Const(2).op(SimpleOp.I32_SHL).localSet(off);
        c.localGet(acc);
        c.localGet(0).localGet(off).op(SimpleOp.I32_ADD).v128Load(2, 0, m);
        c.localGet(1).localGet(off).op(SimpleOp.I32_ADD).v128Load(2, 0, m);
        c.op(SimpleOp.F32X4_MUL).op(SimpleOp.F32X4_ADD).localSet(acc);
        c.localGet(i).i32Const(4).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();

        c.localGet(acc)
                .simdLane(SimdLaneOp.F32X4_EXTRACT_LANE, 0)
                .localGet(acc)
                .simdLane(SimdLaneOp.F32X4_EXTRACT_LANE, 1)
                .op(SimpleOp.F32_ADD)
                .localGet(acc)
                .simdLane(SimdLaneOp.F32X4_EXTRACT_LANE, 2)
                .localGet(acc)
                .simdLane(SimdLaneOp.F32X4_EXTRACT_LANE, 3)
                .op(SimpleOp.F32_ADD)
                .op(SimpleOp.F32_ADD)
                .localSet(sum);

        c.block().loop();
        c.localGet(i).localGet(2).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(i).i32Const(2).op(SimpleOp.I32_SHL).localSet(off);
        c.localGet(sum);
        c.localGet(0).localGet(off).op(SimpleOp.I32_ADD).memOp(MemOpKind.F32_LOAD, 2, 0, m);
        c.localGet(1).localGet(off).op(SimpleOp.I32_ADD).memOp(MemOpKind.F32_LOAD, 2, 0, m);
        c.op(SimpleOp.F32_MUL).op(SimpleOp.F32_ADD).localSet(sum);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();

        c.localGet(sum);
        return fnSharedDotF32;
    }
}
