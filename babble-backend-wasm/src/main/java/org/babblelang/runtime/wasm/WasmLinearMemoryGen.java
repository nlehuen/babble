package org.babblelang.runtime.wasm;

import java.util.List;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmInstr.MemOpKind;
import org.babblelang.backend.wasm.WasmInstr.SimpleOp;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;

/**
 * Opt-in WebAssembly 3.0 linear memory ({@code $mem_local}) runtime: memory layout, bump/shadow
 * stack ({@code $g_sp}), segregated free-list heap allocator (TLSF-lite with forward/backward
 * coalescing and {@code memory.grow} OOM handling), and bulk WasmGC ↔ linear-memory copy helpers
 * ({@code BIP089-D1}, {@code BIP089-D2}, {@code BIP089-D4}, {@code BIP089-D6}, {@code BIP089-D7}).
 *
 * <p>Strictly lazy: modules that never invoke {@link #ensureLocalMemory()} emit zero Wasm memory
 * sections, zero linear globals, and zero allocator helpers ({@code BIP025-D8}).
 */
public final class WasmLinearMemoryGen {
    public static final int PAGE_SIZE = 65536;

    /** Page 0 (0..65535) is reserved as an unallocated null/guard region ({@code BIP089-D7}). */
    public static final int BIN_TABLE_ADDR = 65536;

    /** 16-byte-aligned base of the upward-growing shadow/scratch stack. */
    public static final int STACK_BASE = 65536 + 256;

    /** 1 MiB shadow/scratch stack capacity (16 pages). */
    public static final int STACK_SIZE = 1024 * 1024;

    /** Exclusive upper bound of the shadow/scratch stack. */
    public static final int STACK_LIMIT = STACK_BASE + STACK_SIZE;

    /** 16-byte-aligned base of the upward-growing TLSF-lite heap. */
    public static final int HEAP_BASE = STACK_LIMIT;

    /** Initial pages: 1 guard + 16 stack + 1 initial heap = 18 pages (1,179,648 bytes). */
    public static final int INITIAL_PAGES = 18;

    /** Safe Wasm32 single-allocation cap (leaves headroom for header/alignment/page rounding). */
    public static final int MAX_ALLOC_BYTES = 0x7FFF_0000;

    private final WasmModule mod;
    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;

    private int memLocal = -1;
    private int gSp = -1;
    private int gHeapEnd = -1;
    private int gFreeBitmap = -1;
    private int gLastBlockSize = -1;

    private int fnBinInsert = -1;
    private int fnBinUnlink = -1;
    private int fnHeapAlloc = -1;
    private int fnHeapFree = -1;
    private int fnHeapRealloc = -1;
    private int fnScratchPush = -1;
    private int fnScratchPop = -1;
    private int fnBytesCopyToMem = -1;
    private int fnBytesCopyFromMem = -1;
    private int fnF32CopyToMem = -1;
    private int fnF32CopyFromMem = -1;
    private int fnF64CopyToMem = -1;
    private int fnF64CopyFromMem = -1;
    private int fnI32CopyToMem = -1;
    private int fnI32CopyFromMem = -1;
    private int fnI16CopyToMem = -1;
    private int fnI16CopyFromMem = -1;

    public WasmLinearMemoryGen(WasmModule mod, WasmTypeSystem ts, WasmRuntimeGen rt) {
        this.mod = mod;
        this.ts = ts;
        this.rt = rt;
    }

    /** Whether {@code $mem_local} has been initialized for this module. */
    public boolean hasLocalMemory() {
        return memLocal >= 0;
    }

    /** Lazily declares {@code $mem_local} and its layout globals, returning its memory index. */
    public int ensureLocalMemory() {
        if (memLocal >= 0) {
            return memLocal;
        }
        memLocal = mod.addMemory("mem_local", WasmModule.Limits.unshared(INITIAL_PAGES));
        gSp =
                mod.addGlobal(
                        "g_sp",
                        WasmValType.I32,
                        true,
                        List.of(new org.babblelang.backend.wasm.WasmInstr.I32Const(STACK_BASE)));
        gHeapEnd =
                mod.addGlobal(
                        "g_heap_end",
                        WasmValType.I32,
                        true,
                        List.of(new org.babblelang.backend.wasm.WasmInstr.I32Const(HEAP_BASE)));
        gFreeBitmap =
                mod.addGlobal(
                        "g_free_bitmap",
                        WasmValType.I32,
                        true,
                        List.of(new org.babblelang.backend.wasm.WasmInstr.I32Const(0)));
        gLastBlockSize =
                mod.addGlobal(
                        "g_last_blk_sz",
                        WasmValType.I32,
                        true,
                        List.of(new org.babblelang.backend.wasm.WasmInstr.I32Const(0)));
        return memLocal;
    }

    /** Returns the shadow/scratch stack pointer global index ({@code $g_sp}). */
    public int spGlobal() {
        ensureLocalMemory();
        return gSp;
    }

    /** Returns {@code mem_local} index (calling {@link #ensureLocalMemory()} if needed). */
    public int localMemoryIndex() {
        return ensureLocalMemory();
    }

    // ---------------------------------------------------------------- TLSF-lite heap allocator

    private int ensureBinInsert() {
        if (fnBinInsert >= 0) return fnBinInsert;
        int m = ensureLocalMemory();
        WasmValType i32 = WasmValType.I32;
        var fn =
                mod.addFunction(
                        "lin_bin_insert",
                        ts.internFuncType(List.of(i32, i32), List.of()),
                        List.of("blk", "sz"));
        fnBinInsert = fn.funcIndex();
        int bin = fn.addLocal("bin", i32, 2);
        int headAddr = fn.addLocal("headAddr", i32, 2);
        int oldHead = fn.addLocal("oldHead", i32, 2);
        WasmCodeBuilder c = fn.code();

        // bin = 31 - clz(sz)
        c.i32Const(31).localGet(1).op(SimpleOp.I32_CLZ).op(SimpleOp.I32_SUB).localSet(bin);
        c.i32Const(BIN_TABLE_ADDR)
                .localGet(bin)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_ADD)
                .localTee(headAddr);
        c.memOp(MemOpKind.I32_LOAD, 2, 0, m).localSet(oldHead);
        // blk.nextFree = oldHead; blk.prevFree = 0
        c.localGet(0).localGet(oldHead).memOp(MemOpKind.I32_STORE, 2, 8, m);
        c.localGet(0).i32Const(0).memOp(MemOpKind.I32_STORE, 2, 12, m);
        // if oldHead != 0: oldHead.prevFree = blk
        c.localGet(oldHead).if_();
        c.localGet(oldHead).localGet(0).memOp(MemOpKind.I32_STORE, 2, 12, m);
        c.end();
        // binHead[bin] = blk; gFreeBitmap |= (1 << bin)
        c.localGet(headAddr).localGet(0).memOp(MemOpKind.I32_STORE, 2, 0, m);
        c.globalGet(gFreeBitmap)
                .i32Const(1)
                .localGet(bin)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_OR)
                .globalSet(gFreeBitmap);
        return fnBinInsert;
    }

    private int ensureBinUnlink() {
        if (fnBinUnlink >= 0) return fnBinUnlink;
        int m = ensureLocalMemory();
        WasmValType i32 = WasmValType.I32;
        var fn =
                mod.addFunction(
                        "lin_bin_unlink",
                        ts.internFuncType(List.of(i32, i32), List.of()),
                        List.of("blk", "sz"));
        fnBinUnlink = fn.funcIndex();
        int bin = fn.addLocal("bin", i32, 2);
        int next = fn.addLocal("next", i32, 2);
        int prev = fn.addLocal("prev", i32, 2);
        WasmCodeBuilder c = fn.code();

        c.i32Const(31).localGet(1).op(SimpleOp.I32_CLZ).op(SimpleOp.I32_SUB).localSet(bin);
        c.localGet(0).memOp(MemOpKind.I32_LOAD, 2, 8, m).localSet(next);
        c.localGet(0).memOp(MemOpKind.I32_LOAD, 2, 12, m).localSet(prev);
        // if prev != 0 { prev.next = next } else { binHead[bin] = next; if next == 0 clear bit }
        c.localGet(prev).if_();
        c.localGet(prev).localGet(next).memOp(MemOpKind.I32_STORE, 2, 8, m);
        c.else_();
        c.i32Const(BIN_TABLE_ADDR)
                .localGet(bin)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_ADD)
                .localGet(next)
                .memOp(MemOpKind.I32_STORE, 2, 0, m);
        c.localGet(next).op(SimpleOp.I32_EQZ).if_();
        c.globalGet(gFreeBitmap)
                .i32Const(1)
                .localGet(bin)
                .op(SimpleOp.I32_SHL)
                .i32Const(-1)
                .op(SimpleOp.I32_XOR)
                .op(SimpleOp.I32_AND)
                .globalSet(gFreeBitmap);
        c.end();
        c.end();
        // if next != 0 { next.prev = prev }
        c.localGet(next).if_();
        c.localGet(next).localGet(prev).memOp(MemOpKind.I32_STORE, 2, 12, m);
        c.end();
        return fnBinUnlink;
    }

    /** Lazily emits {@code lin_heap_alloc(reqSize: i32) -> ptr: i32} (16-byte aligned). */
    public int ensureHeapAlloc() {
        if (fnHeapAlloc >= 0) return fnHeapAlloc;
        int m = ensureLocalMemory();
        int fInsert = ensureBinInsert();
        int fUnlink = ensureBinUnlink();
        WasmValType i32 = WasmValType.I32;
        var fn =
                mod.addFunction(
                        "lin_heap_alloc",
                        ts.internFuncType(List.of(i32), List.of(i32)),
                        List.of("reqSize"));
        fnHeapAlloc = fn.funcIndex();
        int totalSize = fn.addLocal("totalSize", i32, 1);
        int bin = fn.addLocal("bin", i32, 1);
        int blk = fn.addLocal("blk", i32, 1);
        int blkSize = fn.addLocal("blkSize", i32, 1);
        int steps = fn.addLocal("steps", i32, 1);
        int hiMask = fn.addLocal("hiMask", i32, 1);
        int rem = fn.addLocal("rem", i32, 1);
        int remBlk = fn.addLocal("remBlk", i32, 1);
        int newEnd = fn.addLocal("newEnd", i32, 1);
        int needPages = fn.addLocal("needPages", i32, 1);
        int curPages = fn.addLocal("curPages", i32, 1);
        WasmCodeBuilder c = fn.code();

        // Guard negative or huge allocation size
        c.localGet(0).i32Const(MAX_ALLOC_BYTES).op(SimpleOp.I32_GT_U).if_();
        rt.emitStringLit(c, "OutOfMemoryError: Linear memory allocation size invalid");
        c.i32Const(0).call(rt.fnThrowMsg).unreachable().end();

        // totalSize = max(32, (reqSize + 31) & -16)
        c.localGet(0)
                .i32Const(31)
                .op(SimpleOp.I32_ADD)
                .i32Const(-16)
                .op(SimpleOp.I32_AND)
                .localTee(totalSize);
        c.i32Const(32).op(SimpleOp.I32_LT_U).if_();
        c.i32Const(32).localSet(totalSize);
        c.end();

        // bin = 31 - clz(totalSize)
        c.i32Const(31).localGet(totalSize).op(SimpleOp.I32_CLZ).op(SimpleOp.I32_SUB).localSet(bin);

        // Scan up to 4 blocks in own bin
        c.i32Const(BIN_TABLE_ADDR)
                .localGet(bin)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.I32_LOAD, 2, 0, m)
                .localSet(blk);
        c.i32Const(0).localSet(steps);
        c.block().loop();
        c.localGet(blk).op(SimpleOp.I32_EQZ).brIf(1);
        c.localGet(steps).i32Const(4).op(SimpleOp.I32_GE_S).if_();
        c.i32Const(0).localSet(blk).br(2);
        c.end();
        c.localGet(blk)
                .memOp(MemOpKind.I32_LOAD, 2, 0, m)
                .i32Const(-16)
                .op(SimpleOp.I32_AND)
                .localTee(blkSize);
        c.localGet(totalSize).op(SimpleOp.I32_GE_U).brIf(1);
        c.localGet(blk).memOp(MemOpKind.I32_LOAD, 2, 8, m).localSet(blk);
        c.localGet(steps).i32Const(1).op(SimpleOp.I32_ADD).localSet(steps);
        c.br(0).end().end();

        // If not found in own bin, check lowest non-empty higher bin in O(1)
        c.localGet(blk).op(SimpleOp.I32_EQZ).if_();
        c.globalGet(gFreeBitmap)
                .i32Const(-1)
                .localGet(bin)
                .i32Const(1)
                .op(SimpleOp.I32_ADD)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_AND)
                .localTee(hiMask);
        c.if_();
        c.i32Const(BIN_TABLE_ADDR)
                .localGet(hiMask)
                .op(SimpleOp.I32_CTZ)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.I32_LOAD, 2, 0, m)
                .localTee(blk);
        c.memOp(MemOpKind.I32_LOAD, 2, 0, m).i32Const(-16).op(SimpleOp.I32_AND).localSet(blkSize);
        c.end();
        c.end();

        // Found reusable free block?
        c.localGet(blk).if_();
        c.localGet(blk).localGet(blkSize).call(fUnlink);
        c.localGet(blkSize).localGet(totalSize).op(SimpleOp.I32_SUB).localTee(rem);
        c.i32Const(32).op(SimpleOp.I32_GE_U).if_();
        // Split off remainder block
        c.localGet(blk).localGet(totalSize).op(SimpleOp.I32_ADD).localTee(remBlk);
        c.localGet(rem).memOp(MemOpKind.I32_STORE, 2, 0, m);
        c.localGet(remBlk).localGet(totalSize).memOp(MemOpKind.I32_STORE, 2, 4, m);
        // Update physically following block's prevSize, or gLastBlockSize if at heap end
        c.localGet(blk)
                .localGet(blkSize)
                .op(SimpleOp.I32_ADD)
                .globalGet(gHeapEnd)
                .op(SimpleOp.I32_LT_U)
                .if_();
        c.localGet(blk)
                .localGet(blkSize)
                .op(SimpleOp.I32_ADD)
                .localGet(rem)
                .memOp(MemOpKind.I32_STORE, 2, 4, m);
        c.else_();
        c.localGet(rem).globalSet(gLastBlockSize);
        c.end();
        c.localGet(remBlk).localGet(rem).call(fInsert);
        c.localGet(totalSize).localSet(blkSize);
        c.end();
        // Mark allocated and return payload pointer (blk + 16)
        c.localGet(blk)
                .localGet(blkSize)
                .i32Const(1)
                .op(SimpleOp.I32_OR)
                .memOp(MemOpKind.I32_STORE, 2, 0, m);
        c.localGet(blk).i32Const(16).op(SimpleOp.I32_ADD).return_();
        c.end();

        // Bump-allocate from gHeapEnd
        c.globalGet(gHeapEnd).localSet(blk);
        c.localGet(blk).localGet(totalSize).op(SimpleOp.I32_ADD).localSet(newEnd);
        // Overflow guard: newEnd < blk (unsigned) or > 0x7FFF_FFE0
        c.localGet(newEnd)
                .localGet(blk)
                .op(SimpleOp.I32_LT_U)
                .localGet(newEnd)
                .i32Const(0x7FFF_0000)
                .op(SimpleOp.I32_GT_U)
                .op(SimpleOp.I32_OR)
                .if_();
        rt.emitStringLit(c, "OutOfMemoryError: Linear memory address space exhausted");
        c.i32Const(0).call(rt.fnThrowMsg).unreachable().end();

        // Grow memory if needed
        c.localGet(newEnd)
                .i32Const(65535)
                .op(SimpleOp.I32_ADD)
                .i32Const(16)
                .op(SimpleOp.I32_SHR_U)
                .localSet(needPages);
        c.memorySize(m).localSet(curPages);
        c.localGet(needPages).localGet(curPages).op(SimpleOp.I32_GT_U).if_();
        c.localGet(needPages)
                .localGet(curPages)
                .op(SimpleOp.I32_SUB)
                .memoryGrow(m)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .if_();
        rt.emitStringLit(c, "OutOfMemoryError: WebAssembly linear memory.grow failed");
        c.i32Const(0).call(rt.fnThrowMsg).unreachable().end();
        c.end();

        // Initialize header and advance gHeapEnd
        c.localGet(blk)
                .localGet(totalSize)
                .i32Const(1)
                .op(SimpleOp.I32_OR)
                .memOp(MemOpKind.I32_STORE, 2, 0, m);
        c.localGet(blk).globalGet(gLastBlockSize).memOp(MemOpKind.I32_STORE, 2, 4, m);
        c.localGet(totalSize).globalSet(gLastBlockSize);
        c.localGet(newEnd).globalSet(gHeapEnd);
        c.localGet(blk).i32Const(16).op(SimpleOp.I32_ADD);
        return fnHeapAlloc;
    }

    /** Lazily emits {@code lin_heap_free(ptr: i32)} with forward &amp; backward coalescing. */
    public int ensureHeapFree() {
        if (fnHeapFree >= 0) return fnHeapFree;
        int m = ensureLocalMemory();
        int fInsert = ensureBinInsert();
        int fUnlink = ensureBinUnlink();
        WasmValType i32 = WasmValType.I32;
        var fn =
                mod.addFunction(
                        "lin_heap_free",
                        ts.internFuncType(List.of(i32), List.of()),
                        List.of("ptr"));
        fnHeapFree = fn.funcIndex();
        int blk = fn.addLocal("blk", i32, 1);
        int sf = fn.addLocal("sf", i32, 1);
        int totalSize = fn.addLocal("totalSize", i32, 1);
        int next = fn.addLocal("next", i32, 1);
        int nsf = fn.addLocal("nsf", i32, 1);
        int nsz = fn.addLocal("nsz", i32, 1);
        int prevSize = fn.addLocal("prevSize", i32, 1);
        int prev = fn.addLocal("prev", i32, 1);
        int psf = fn.addLocal("psf", i32, 1);
        int after = fn.addLocal("after", i32, 1);
        WasmCodeBuilder c = fn.code();

        // Ignore null/non-heap pointers
        c.localGet(0).i32Const(HEAP_BASE + 16).op(SimpleOp.I32_LT_U).if_().return_().end();
        c.localGet(0).i32Const(16).op(SimpleOp.I32_SUB).localSet(blk);
        c.localGet(blk).memOp(MemOpKind.I32_LOAD, 2, 0, m).localSet(sf);
        c.localGet(sf).i32Const(1).op(SimpleOp.I32_AND).op(SimpleOp.I32_EQZ).if_().return_().end();
        c.localGet(sf).i32Const(-16).op(SimpleOp.I32_AND).localSet(totalSize);

        // Forward coalesce with physically next block if free
        c.localGet(blk).localGet(totalSize).op(SimpleOp.I32_ADD).localTee(next);
        c.globalGet(gHeapEnd).op(SimpleOp.I32_LT_U).if_();
        c.localGet(next).memOp(MemOpKind.I32_LOAD, 2, 0, m).localSet(nsf);
        c.localGet(nsf).i32Const(1).op(SimpleOp.I32_AND).op(SimpleOp.I32_EQZ).if_();
        c.localGet(nsf).i32Const(-16).op(SimpleOp.I32_AND).localSet(nsz);
        c.localGet(next).localGet(nsz).call(fUnlink);
        c.localGet(totalSize).localGet(nsz).op(SimpleOp.I32_ADD).localSet(totalSize);
        c.end();
        c.end();

        // Backward coalesce with physically previous block if free
        c.localGet(blk).memOp(MemOpKind.I32_LOAD, 2, 4, m).localTee(prevSize);
        c.if_();
        c.localGet(blk).localGet(prevSize).op(SimpleOp.I32_SUB).localSet(prev);
        c.localGet(prev).memOp(MemOpKind.I32_LOAD, 2, 0, m).localSet(psf);
        c.localGet(psf).i32Const(1).op(SimpleOp.I32_AND).op(SimpleOp.I32_EQZ).if_();
        c.localGet(prev).localGet(prevSize).call(fUnlink);
        c.localGet(prev).localSet(blk);
        c.localGet(totalSize).localGet(prevSize).op(SimpleOp.I32_ADD).localSet(totalSize);
        c.end();
        c.end();

        // Write coalesced free header & update next.prevSize or gLastBlockSize
        c.localGet(blk).localGet(totalSize).memOp(MemOpKind.I32_STORE, 2, 0, m);
        c.localGet(blk).localGet(totalSize).op(SimpleOp.I32_ADD).localTee(after);
        c.globalGet(gHeapEnd).op(SimpleOp.I32_LT_U).if_();
        c.localGet(after).localGet(totalSize).memOp(MemOpKind.I32_STORE, 2, 4, m);
        c.else_();
        c.localGet(totalSize).globalSet(gLastBlockSize);
        c.end();
        c.localGet(blk).localGet(totalSize).call(fInsert);
        return fnHeapFree;
    }

    /** Lazily emits {@code lin_heap_realloc(ptr: i32, newSize: i32) -> newPtr: i32}. */
    public int ensureHeapRealloc() {
        if (fnHeapRealloc >= 0) return fnHeapRealloc;
        int m = ensureLocalMemory();
        int fAlloc = ensureHeapAlloc();
        int fFree = ensureHeapFree();
        WasmValType i32 = WasmValType.I32;
        var fn =
                mod.addFunction(
                        "lin_heap_realloc",
                        ts.internFuncType(List.of(i32, i32), List.of(i32)),
                        List.of("ptr", "newSize"));
        fnHeapRealloc = fn.funcIndex();
        int oldCap = fn.addLocal("oldCap", i32, 2);
        int newPtr = fn.addLocal("newPtr", i32, 2);
        int copyLen = fn.addLocal("copyLen", i32, 2);
        WasmCodeBuilder c = fn.code();

        c.localGet(0).op(SimpleOp.I32_EQZ).if_();
        c.localGet(1).call(fAlloc).return_();
        c.end();
        c.localGet(1).i32Const(MAX_ALLOC_BYTES).op(SimpleOp.I32_GT_U).if_();
        rt.emitStringLit(c, "OutOfMemoryError: Linear memory realloc size invalid");
        c.i32Const(0).call(rt.fnThrowMsg).unreachable().end();

        c.localGet(0)
                .i32Const(16)
                .op(SimpleOp.I32_SUB)
                .memOp(MemOpKind.I32_LOAD, 2, 0, m)
                .i32Const(-16)
                .op(SimpleOp.I32_AND)
                .i32Const(16)
                .op(SimpleOp.I32_SUB)
                .localSet(oldCap);
        c.localGet(1).localGet(oldCap).op(SimpleOp.I32_LE_U).if_();
        c.localGet(0).return_();
        c.end();

        c.localGet(1).call(fAlloc).localSet(newPtr);
        c.localGet(oldCap)
                .localGet(1)
                .localGet(oldCap)
                .localGet(1)
                .op(SimpleOp.I32_LT_U)
                .select()
                .localSet(copyLen);
        c.localGet(copyLen).if_();
        c.localGet(newPtr).localGet(0).localGet(copyLen).memoryCopy(m, m);
        c.end();
        c.localGet(0).call(fFree);
        c.localGet(newPtr);
        return fnHeapRealloc;
    }

    // ---------------------------------------------------------------- scratch / shadow stack

    /**
     * Lazily emits {@code lin_scratch_push(byteLen: i32) -> ptr: i32}: 16-byte-aligned bump on
     * {@code $g_sp}, falling back to {@code lin_heap_alloc} when {@code byteLen} exceeds stack
     * headroom ({@code BIP089-D5}, {@code BIP089-D8}).
     */
    public int ensureScratchPush() {
        if (fnScratchPush >= 0) return fnScratchPush;
        ensureLocalMemory();
        int fAlloc = ensureHeapAlloc();
        WasmValType i32 = WasmValType.I32;
        var fn =
                mod.addFunction(
                        "lin_scratch_push",
                        ts.internFuncType(List.of(i32), List.of(i32)),
                        List.of("byteLen"));
        fnScratchPush = fn.funcIndex();
        int aligned = fn.addLocal("aligned", i32, 1);
        int sp = fn.addLocal("sp", i32, 1);
        WasmCodeBuilder c = fn.code();

        c.localGet(0).i32Const(0).op(SimpleOp.I32_LE_S).if_();
        c.i32Const(STACK_BASE).return_();
        c.end();
        c.localGet(0)
                .i32Const(15)
                .op(SimpleOp.I32_ADD)
                .i32Const(-16)
                .op(SimpleOp.I32_AND)
                .localSet(aligned);
        c.globalGet(gSp).localSet(sp);
        c.localGet(aligned)
                .i32Const(STACK_LIMIT)
                .localGet(sp)
                .op(SimpleOp.I32_SUB)
                .op(SimpleOp.I32_LE_U)
                .if_();
        c.localGet(sp).localGet(aligned).op(SimpleOp.I32_ADD).globalSet(gSp);
        c.localGet(sp).return_();
        c.end();
        c.localGet(0).call(fAlloc);
        return fnScratchPush;
    }

    /**
     * Lazily emits {@code lin_scratch_pop(savedSp: i32, ptr: i32)}: frees {@code ptr} if it came
     * from the heap fallback and restores {@code $g_sp = savedSp} ({@code BIP089-D7}).
     */
    public int ensureScratchPop() {
        if (fnScratchPop >= 0) return fnScratchPop;
        ensureLocalMemory();
        int fFree = ensureHeapFree();
        WasmValType i32 = WasmValType.I32;
        var fn =
                mod.addFunction(
                        "lin_scratch_pop",
                        ts.internFuncType(List.of(i32, i32), List.of()),
                        List.of("savedSp", "ptr"));
        fnScratchPop = fn.funcIndex();
        WasmCodeBuilder c = fn.code();

        c.localGet(1).i32Const(HEAP_BASE).op(SimpleOp.I32_GE_U).if_();
        c.localGet(1).call(fFree);
        c.end();
        c.localGet(0).globalSet(gSp);
        return fnScratchPop;
    }

    // ---------------------------------------------------------------- bulk WasmGC <-> linear
    // copies

    /**
     * Copies {@code len} bytes from WasmGC {@code $I8Arr} into {@code $mem_local} at {@code
     * dstPtr}, packing 8 bytes per {@code i64.store} ({@code BIP089-D13}).
     */
    public int ensureBytesCopyToMem() {
        if (fnBytesCopyToMem >= 0) return fnBytesCopyToMem;
        int m = ensureLocalMemory();
        WasmValType i32 = WasmValType.I32;
        WasmValType refI8 = WasmValType.ref(ts.i8ArrType);
        var fn =
                mod.addFunction(
                        "lin_bytes_copy_to_mem",
                        ts.internFuncType(List.of(refI8, i32, i32, i32), List.of()),
                        List.of("src", "srcOff", "dstPtr", "len"));
        fnBytesCopyToMem = fn.funcIndex();
        int i = fn.addLocal("i", i32, 4);
        int lim = fn.addLocal("lim", i32, 4);
        int s = fn.addLocal("s", i32, 4);
        WasmCodeBuilder c = fn.code();

        c.localGet(3).i32Const(7).op(SimpleOp.I32_SUB).localSet(lim);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(lim).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(1).localGet(i).op(SimpleOp.I32_ADD).localSet(s);
        c.localGet(2).localGet(i).op(SimpleOp.I32_ADD);
        emitPack4BytesI32(c, s, 0);
        c.op(SimpleOp.I64_EXTEND_I32_U);
        emitPack4BytesI32(c, s, 4);
        c.op(SimpleOp.I64_EXTEND_I32_U).i64Const(32).op(SimpleOp.I64_SHL).op(SimpleOp.I64_OR);
        c.i64Store(0, 0, m);
        c.localGet(i).i32Const(8).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();

        c.block().loop();
        c.localGet(i).localGet(3).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(2).localGet(i).op(SimpleOp.I32_ADD);
        c.localGet(0).localGet(1).localGet(i).op(SimpleOp.I32_ADD).arrayGetU(ts.i8ArrType);
        c.memOp(MemOpKind.I32_STORE8, 0, 0, m);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();
        return fnBytesCopyToMem;
    }

    private void emitPack4BytesI32(WasmCodeBuilder c, int baseLocal, int baseOff) {
        c.localGet(0).localGet(baseLocal);
        if (baseOff > 0) c.i32Const(baseOff).op(SimpleOp.I32_ADD);
        c.arrayGetU(ts.i8ArrType);
        for (int k = 1; k < 4; k++) {
            c.localGet(0)
                    .localGet(baseLocal)
                    .i32Const(baseOff + k)
                    .op(SimpleOp.I32_ADD)
                    .arrayGetU(ts.i8ArrType)
                    .i32Const(k * 8)
                    .op(SimpleOp.I32_SHL)
                    .op(SimpleOp.I32_OR);
        }
    }

    /**
     * Copies {@code len} bytes from {@code $mem_local} at {@code srcPtr} into WasmGC {@code
     * $I8Arr}, unpacking 8 bytes per {@code i64.load} ({@code BIP089-D13}).
     */
    public int ensureBytesCopyFromMem() {
        if (fnBytesCopyFromMem >= 0) return fnBytesCopyFromMem;
        int m = ensureLocalMemory();
        WasmValType i32 = WasmValType.I32;
        WasmValType refI8 = WasmValType.ref(ts.i8ArrType);
        var fn =
                mod.addFunction(
                        "lin_bytes_copy_from_mem",
                        ts.internFuncType(List.of(refI8, i32, i32, i32), List.of()),
                        List.of("dst", "dstOff", "srcPtr", "len"));
        fnBytesCopyFromMem = fn.funcIndex();
        int i = fn.addLocal("i", i32, 4);
        int lim = fn.addLocal("lim", i32, 4);
        int d = fn.addLocal("d", i32, 4);
        int w64 = fn.addLocal("w64", WasmValType.I64, 4);
        int w = fn.addLocal("w", i32, 4);
        WasmCodeBuilder c = fn.code();

        c.localGet(3).i32Const(7).op(SimpleOp.I32_SUB).localSet(lim);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(lim).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(1).localGet(i).op(SimpleOp.I32_ADD).localSet(d);
        c.localGet(2).localGet(i).op(SimpleOp.I32_ADD).i64Load(0, 0, m).localTee(w64);
        c.op(SimpleOp.I32_WRAP_I64).localSet(w);
        emitUnpack4BytesI32(c, d, w, 0);
        c.localGet(w64).i64Const(32).op(SimpleOp.I64_SHR_U).op(SimpleOp.I32_WRAP_I64).localSet(w);
        emitUnpack4BytesI32(c, d, w, 4);
        c.localGet(i).i32Const(8).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();

        c.block().loop();
        c.localGet(i).localGet(3).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(0)
                .localGet(1)
                .localGet(i)
                .op(SimpleOp.I32_ADD)
                .localGet(2)
                .localGet(i)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.I32_LOAD8_U, 0, 0, m)
                .arraySet(ts.i8ArrType);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();
        return fnBytesCopyFromMem;
    }

    private void emitUnpack4BytesI32(WasmCodeBuilder c, int dstLocal, int wordLocal, int baseOff) {
        for (int k = 0; k < 4; k++) {
            c.localGet(0).localGet(dstLocal);
            if (baseOff + k > 0) c.i32Const(baseOff + k).op(SimpleOp.I32_ADD);
            c.localGet(wordLocal);
            if (k > 0) c.i32Const(k * 8).op(SimpleOp.I32_SHR_U);
            c.arraySet(ts.i8ArrType);
        }
    }

    /** Copies {@code count} f32 elements from WasmGC {@code $F32Arr} into {@code $mem_local}. */
    public int ensureF32CopyToMem() {
        if (fnF32CopyToMem >= 0) return fnF32CopyToMem;
        int m = ensureLocalMemory();
        WasmValType i32 = WasmValType.I32;
        WasmValType refF32 = WasmValType.ref(ts.f32ArrType);
        var fn =
                mod.addFunction(
                        "lin_f32_copy_to_mem",
                        ts.internFuncType(List.of(refF32, i32, i32, i32), List.of()),
                        List.of("src", "srcOff", "dstPtr", "count"));
        fnF32CopyToMem = fn.funcIndex();
        int i = fn.addLocal("i", i32, 4);
        int lim = fn.addLocal("lim", i32, 4);
        int s = fn.addLocal("s", i32, 4);
        int p = fn.addLocal("p", i32, 4);
        WasmCodeBuilder c = fn.code();

        c.localGet(3).i32Const(3).op(SimpleOp.I32_SUB).localSet(lim);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(lim).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(1).localGet(i).op(SimpleOp.I32_ADD).localSet(s);
        c.localGet(2).localGet(i).i32Const(2).op(SimpleOp.I32_SHL).op(SimpleOp.I32_ADD).localSet(p);
        for (int k = 0; k < 4; k++) {
            c.localGet(p);
            c.localGet(0).localGet(s);
            if (k > 0) c.i32Const(k).op(SimpleOp.I32_ADD);
            c.arrayGet(ts.f32ArrType);
            c.memOp(MemOpKind.F32_STORE, 2, k * 4, m);
        }
        c.localGet(i).i32Const(4).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();

        c.block().loop();
        c.localGet(i).localGet(3).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(2)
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
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();
        return fnF32CopyToMem;
    }

    /**
     * Copies {@code count} f32 elements from {@code $mem_local} back into WasmGC {@code $F32Arr}.
     */
    public int ensureF32CopyFromMem() {
        if (fnF32CopyFromMem >= 0) return fnF32CopyFromMem;
        int m = ensureLocalMemory();
        WasmValType i32 = WasmValType.I32;
        WasmValType refF32 = WasmValType.ref(ts.f32ArrType);
        var fn =
                mod.addFunction(
                        "lin_f32_copy_from_mem",
                        ts.internFuncType(List.of(refF32, i32, i32, i32), List.of()),
                        List.of("dst", "dstOff", "srcPtr", "count"));
        fnF32CopyFromMem = fn.funcIndex();
        int i = fn.addLocal("i", i32, 4);
        int lim = fn.addLocal("lim", i32, 4);
        int d = fn.addLocal("d", i32, 4);
        int p = fn.addLocal("p", i32, 4);
        WasmCodeBuilder c = fn.code();

        c.localGet(3).i32Const(3).op(SimpleOp.I32_SUB).localSet(lim);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(lim).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(1).localGet(i).op(SimpleOp.I32_ADD).localSet(d);
        c.localGet(2).localGet(i).i32Const(2).op(SimpleOp.I32_SHL).op(SimpleOp.I32_ADD).localSet(p);
        for (int k = 0; k < 4; k++) {
            c.localGet(0).localGet(d);
            if (k > 0) c.i32Const(k).op(SimpleOp.I32_ADD);
            c.localGet(p).memOp(MemOpKind.F32_LOAD, 2, k * 4, m);
            c.arraySet(ts.f32ArrType);
        }
        c.localGet(i).i32Const(4).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();

        c.block().loop();
        c.localGet(i).localGet(3).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(0)
                .localGet(1)
                .localGet(i)
                .op(SimpleOp.I32_ADD)
                .localGet(2)
                .localGet(i)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.F32_LOAD, 2, 0, m)
                .arraySet(ts.f32ArrType);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();
        return fnF32CopyFromMem;
    }

    /** Copies {@code count} f64 elements from WasmGC {@code $F64Arr} into {@code $mem_local}. */
    public int ensureF64CopyToMem() {
        if (fnF64CopyToMem >= 0) return fnF64CopyToMem;
        int m = ensureLocalMemory();
        WasmValType i32 = WasmValType.I32;
        WasmValType refF64 = WasmValType.ref(ts.f64ArrType);
        var fn =
                mod.addFunction(
                        "lin_f64_copy_to_mem",
                        ts.internFuncType(List.of(refF64, i32, i32, i32), List.of()),
                        List.of("src", "srcOff", "dstPtr", "count"));
        fnF64CopyToMem = fn.funcIndex();
        int i = fn.addLocal("i", i32, 4);
        int lim = fn.addLocal("lim", i32, 4);
        int s = fn.addLocal("s", i32, 4);
        int p = fn.addLocal("p", i32, 4);
        WasmCodeBuilder c = fn.code();

        c.localGet(3).i32Const(1).op(SimpleOp.I32_SUB).localSet(lim);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(lim).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(1).localGet(i).op(SimpleOp.I32_ADD).localSet(s);
        c.localGet(2).localGet(i).i32Const(3).op(SimpleOp.I32_SHL).op(SimpleOp.I32_ADD).localSet(p);
        for (int k = 0; k < 2; k++) {
            c.localGet(p);
            c.localGet(0).localGet(s);
            if (k > 0) c.i32Const(k).op(SimpleOp.I32_ADD);
            c.arrayGet(ts.f64ArrType);
            c.memOp(MemOpKind.F64_STORE, 3, k * 8, m);
        }
        c.localGet(i).i32Const(2).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();

        c.block().loop();
        c.localGet(i).localGet(3).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(2)
                .localGet(i)
                .i32Const(3)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_ADD)
                .localGet(0)
                .localGet(1)
                .localGet(i)
                .op(SimpleOp.I32_ADD)
                .arrayGet(ts.f64ArrType)
                .memOp(MemOpKind.F64_STORE, 3, 0, m);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();
        return fnF64CopyToMem;
    }

    /**
     * Copies {@code count} f64 elements from {@code $mem_local} back into WasmGC {@code $F64Arr}.
     */
    public int ensureF64CopyFromMem() {
        if (fnF64CopyFromMem >= 0) return fnF64CopyFromMem;
        int m = ensureLocalMemory();
        WasmValType i32 = WasmValType.I32;
        WasmValType refF64 = WasmValType.ref(ts.f64ArrType);
        var fn =
                mod.addFunction(
                        "lin_f64_copy_from_mem",
                        ts.internFuncType(List.of(refF64, i32, i32, i32), List.of()),
                        List.of("dst", "dstOff", "srcPtr", "count"));
        fnF64CopyFromMem = fn.funcIndex();
        int i = fn.addLocal("i", i32, 4);
        int lim = fn.addLocal("lim", i32, 4);
        int d = fn.addLocal("d", i32, 4);
        int p = fn.addLocal("p", i32, 4);
        WasmCodeBuilder c = fn.code();

        c.localGet(3).i32Const(1).op(SimpleOp.I32_SUB).localSet(lim);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(lim).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(1).localGet(i).op(SimpleOp.I32_ADD).localSet(d);
        c.localGet(2).localGet(i).i32Const(3).op(SimpleOp.I32_SHL).op(SimpleOp.I32_ADD).localSet(p);
        for (int k = 0; k < 2; k++) {
            c.localGet(0).localGet(d);
            if (k > 0) c.i32Const(k).op(SimpleOp.I32_ADD);
            c.localGet(p).memOp(MemOpKind.F64_LOAD, 3, k * 8, m);
            c.arraySet(ts.f64ArrType);
        }
        c.localGet(i).i32Const(2).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();

        c.block().loop();
        c.localGet(i).localGet(3).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(0)
                .localGet(1)
                .localGet(i)
                .op(SimpleOp.I32_ADD)
                .localGet(2)
                .localGet(i)
                .i32Const(3)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.F64_LOAD, 3, 0, m)
                .arraySet(ts.f64ArrType);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();
        return fnF64CopyFromMem;
    }

    /** Copies {@code count} i32 elements from WasmGC {@code $I32Arr} into {@code $mem_local}. */
    public int ensureI32CopyToMem() {
        if (fnI32CopyToMem >= 0) return fnI32CopyToMem;
        int m = ensureLocalMemory();
        var fn =
                mod.addFunction(
                        "lin_i32_copy_to_mem",
                        ts.internFuncType(
                                List.of(
                                        WasmValType.ref(ts.i32ArrType),
                                        WasmValType.I32,
                                        WasmValType.I32,
                                        WasmValType.I32),
                                List.of()),
                        List.of("src", "srcOff", "dstPtr", "count"));
        fnI32CopyToMem = fn.funcIndex();
        int i = fn.addLocal("i", WasmValType.I32, 4);
        WasmCodeBuilder c = fn.code();
        c.block().loop();
        c.localGet(i).localGet(3).op(SimpleOp.I32_GE_U).brIf(1);
        c.localGet(2)
                .localGet(i)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_ADD)
                .localGet(0)
                .localGet(1)
                .localGet(i)
                .op(SimpleOp.I32_ADD)
                .arrayGet(ts.i32ArrType)
                .i32Store(2, 0, m);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        return fnI32CopyToMem;
    }

    /**
     * Copies {@code count} i32 elements from {@code $mem_local} back into WasmGC {@code $I32Arr}.
     */
    public int ensureI32CopyFromMem() {
        if (fnI32CopyFromMem >= 0) return fnI32CopyFromMem;
        int m = ensureLocalMemory();
        var fn =
                mod.addFunction(
                        "lin_i32_copy_from_mem",
                        ts.internFuncType(
                                List.of(
                                        WasmValType.ref(ts.i32ArrType),
                                        WasmValType.I32,
                                        WasmValType.I32,
                                        WasmValType.I32),
                                List.of()),
                        List.of("dst", "dstOff", "srcPtr", "count"));
        fnI32CopyFromMem = fn.funcIndex();
        int i = fn.addLocal("i", WasmValType.I32, 4);
        WasmCodeBuilder c = fn.code();
        c.block().loop();
        c.localGet(i).localGet(3).op(SimpleOp.I32_GE_U).brIf(1);
        c.localGet(0)
                .localGet(1)
                .localGet(i)
                .op(SimpleOp.I32_ADD)
                .localGet(2)
                .localGet(i)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.I32_LOAD, 2, 0, m)
                .arraySet(ts.i32ArrType);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        return fnI32CopyFromMem;
    }

    /** Copies {@code count} i16 elements from WasmGC {@code $I16Arr} into {@code $mem_local}. */
    public int ensureI16CopyToMem() {
        if (fnI16CopyToMem >= 0) return fnI16CopyToMem;
        int m = ensureLocalMemory();
        var fn =
                mod.addFunction(
                        "lin_i16_copy_to_mem",
                        ts.internFuncType(
                                List.of(
                                        WasmValType.ref(ts.i16ArrType),
                                        WasmValType.I32,
                                        WasmValType.I32,
                                        WasmValType.I32),
                                List.of()),
                        List.of("src", "srcOff", "dstPtr", "count"));
        fnI16CopyToMem = fn.funcIndex();
        int i = fn.addLocal("i", WasmValType.I32, 4);
        WasmCodeBuilder c = fn.code();
        c.block().loop();
        c.localGet(i).localGet(3).op(SimpleOp.I32_GE_U).brIf(1);
        c.localGet(2)
                .localGet(i)
                .i32Const(1)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_ADD)
                .localGet(0)
                .localGet(1)
                .localGet(i)
                .op(SimpleOp.I32_ADD)
                .arrayGetU(ts.i16ArrType)
                .memOp(MemOpKind.I32_STORE16, 1, 0, m);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        return fnI16CopyToMem;
    }

    /**
     * Copies {@code count} i16 elements from {@code $mem_local} back into WasmGC {@code $I16Arr}.
     */
    public int ensureI16CopyFromMem() {
        if (fnI16CopyFromMem >= 0) return fnI16CopyFromMem;
        int m = ensureLocalMemory();
        var fn =
                mod.addFunction(
                        "lin_i16_copy_from_mem",
                        ts.internFuncType(
                                List.of(
                                        WasmValType.ref(ts.i16ArrType),
                                        WasmValType.I32,
                                        WasmValType.I32,
                                        WasmValType.I32),
                                List.of()),
                        List.of("dst", "dstOff", "srcPtr", "count"));
        fnI16CopyFromMem = fn.funcIndex();
        int i = fn.addLocal("i", WasmValType.I32, 4);
        WasmCodeBuilder c = fn.code();
        c.block().loop();
        c.localGet(i).localGet(3).op(SimpleOp.I32_GE_U).brIf(1);
        c.localGet(0)
                .localGet(1)
                .localGet(i)
                .op(SimpleOp.I32_ADD)
                .localGet(2)
                .localGet(i)
                .i32Const(1)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.I32_LOAD16_S, 1, 0, m)
                .arraySet(ts.i16ArrType);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        return fnI16CopyFromMem;
    }
}
