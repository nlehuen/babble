package org.babblelang.runtime.wasm;

import java.util.LinkedHashMap;
import java.util.Map;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmFuncEmitter;
import org.babblelang.backend.wasm.WasmInstr.MemOpKind;
import org.babblelang.backend.wasm.WasmInstr.SimpleOp;
import org.babblelang.backend.wasm.WasmProgramLinker;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.opt.HirRewriter;

/**
 * {@code BIP089-D8} / {@code BIP089-P5}: WebAssembly 3.0 shadow-stack linear-memory lowering for
 * escape-analyzed non-escaping {@code mut unique} primitive {@code array of T (n)} definitions
 * marked {@link HirExpr.ArrayCreate#linearStackEligible()} by {@code HirLinearEscapePass}.
 *
 * <p>Allocates zero-initialized storage on {@code $mem_local}'s upward bump shadow stack (with
 * automatic heap fallback for allocations exceeding the stack budget), lowers element access,
 * unaligned LE/BE binary views, bulk {@code fill}/{@code copyTo}, and scalarized {@code
 * slice.dot}/{@code scale}/{@code axpy} directly to linear memory and {@code v128} SIMD, and
 * guarantees exception-safe {@code $g_sp} restoration and overflow freeing via {@code try_table}.
 */
public final class WasmLinearArrayEmitter {
    /** Per-variable shadow-stack slot allocated at function entry. */
    public record LinearArraySlot(
            int varId, int ptrLocal, int lenLocal, PrimitiveKind elemKind, int elemShift) {}

    private WasmLinearArrayEmitter() {}

    /**
     * Pre-scans {@code hf} for eligible {@link HirExpr.ArrayCreate} defs and allocates their {@code
     * ($ptr, $len)} locals + {@code $linSavedSp} in {@code ctx}. Returns {@code true} if the
     * function contains at least one shadow-stack linear array.
     */
    public static boolean prepareFunction(
            WasmProgramLinker linker, WasmFuncEmitter.EmitCtx ctx, HirFunction hf) {
        Map<Integer, PrimitiveKind> found = new LinkedHashMap<>();
        for (HirExpr stmt : hf.body()) {
            findEligibleDefs(stmt, found);
        }
        if (found.isEmpty()) {
            return false;
        }
        WasmLinearMemoryGen lin = linker.linearMem();
        lin.ensureLocalMemory();
        ctx.linearSavedSpLocal = ctx.newLocal("$linSavedSp", WasmValType.I32);
        ctx.code.globalGet(lin.spGlobal()).localSet(ctx.linearSavedSpLocal);
        for (Map.Entry<Integer, PrimitiveKind> e : found.entrySet()) {
            int vid = e.getKey();
            PrimitiveKind ek = e.getValue();
            int ptrLocal = ctx.newLocal("$linPtr_" + vid, WasmValType.I32);
            int lenLocal = ctx.newLocal("$linLen_" + vid, WasmValType.I32);
            ctx.linearArrays.put(
                    vid, new LinearArraySlot(vid, ptrLocal, lenLocal, ek, elemShift(ek)));
        }
        return true;
    }

    private static void findEligibleDefs(HirExpr expr, Map<Integer, PrimitiveKind> out) {
        if (expr == null || expr instanceof HirExpr.Literally) {
            return;
        }
        if (expr instanceof HirExpr.Def d
                && d.var() != null
                && d.value() instanceof HirExpr.ArrayCreate ac
                && ac.linearStackEligible()) {
            out.put(d.var().id(), ac.elemKind());
        }
        HirRewriter.rewriteChildren(
                expr,
                child -> {
                    findEligibleDefs(child, out);
                    return child;
                });
    }

    /**
     * Emits net-zero-stack cleanup freeing any heap-fallback overflow pointers and restoring {@code
     * $g_sp = $linSavedSp} ({@code BIP089-D7}).
     */
    public static void emitCleanup(WasmFuncEmitter.EmitCtx ctx, WasmLinearMemoryGen lin) {
        if (ctx.linearSavedSpLocal < 0) {
            return;
        }
        WasmCodeBuilder c = ctx.code;
        int fFree = lin.ensureHeapFree();
        for (LinearArraySlot slot : ctx.linearArrays.values()) {
            c.localGet(slot.ptrLocal())
                    .i32Const(WasmLinearMemoryGen.HEAP_BASE)
                    .op(SimpleOp.I32_GE_U)
                    .if_()
                    .localGet(slot.ptrLocal())
                    .call(fFree)
                    .end();
        }
        c.localGet(ctx.linearSavedSpLocal).globalSet(lin.spGlobal());
    }

    /**
     * Emits initialization for {@code def v = array of T (n)} backed by {@code slot}. Leaves a
     * dummy {@code null} {@code $Any} on stack (matches void-position {@code Def} convention).
     */
    public static void emitLinearArrayDef(
            WasmFuncEmitter fe, LinearArraySlot slot, HirExpr.ArrayCreate ac) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        WasmProgramLinker linker = fe.linker();
        WasmLinearMemoryGen lin = linker.linearMem();
        WasmTypeSystem ts = linker.types();
        WasmArrayOpsGen arrOps = linker.arrays();
        int mem = lin.localMemoryIndex();
        int line = ac.meta().line();

        fe.emitAs(ac.args().get(0), PrimitiveKind.INT);
        c.i32Const(line).call(arrOps.fnCheckNegSize).localSet(slot.lenLocal());

        int byteLenLocal = ctx.newLocal("$linBytes", WasmValType.I32);
        if (slot.elemShift() == 0) {
            c.localGet(slot.lenLocal()).localSet(byteLenLocal);
        } else {
            int maxElems = WasmLinearMemoryGen.MAX_ALLOC_BYTES >>> slot.elemShift();
            c.localGet(slot.lenLocal()).i32Const(maxElems).op(SimpleOp.I32_GT_U).if_();
            linker.runtime().emitStringLit(c, "OutOfMemoryError: linear array size overflow");
            c.i32Const(line).call(linker.runtime().fnThrowMsg).unreachable().end();
            c.localGet(slot.lenLocal())
                    .i32Const(slot.elemShift())
                    .op(SimpleOp.I32_SHL)
                    .localSet(byteLenLocal);
        }

        c.localGet(byteLenLocal).call(lin.ensureScratchPush()).localSet(slot.ptrLocal());
        // Babble guarantees zero-initialized arrays.
        c.localGet(byteLenLocal)
                .i32Const(0)
                .op(SimpleOp.I32_GT_S)
                .if_()
                .localGet(slot.ptrLocal())
                .i32Const(0)
                .localGet(byteLenLocal)
                .memoryFill(mem)
                .end();

        c.refNull(ts.anyType);
        ctx.stackKind = PrimitiveKind.NONE;
    }

    /** Returns the {@link LinearArraySlot} if {@code expr} is a direct read of a linear array. */
    public static LinearArraySlot slotOf(WasmFuncEmitter.EmitCtx ctx, HirExpr expr) {
        if (expr instanceof HirExpr.VarRead vr && vr.var() != null) {
            return ctx.linearArrays.get(vr.var().id());
        }
        return null;
    }

    /**
     * Intercepts {@link HirExpr.ArrayOp} when its receiver (or {@code COPY_TO} destination) is a
     * shadow-stack linear array.
     */
    public static boolean tryEmitArrayOp(
            WasmFuncEmitter fe, HirExpr.ArrayOp op, WasmArrayOpsGen arrOps) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        LinearArraySlot recvSlot = slotOf(ctx, op.receiver());
        LinearArraySlot dstSlot =
                op.kind() == LoweringTargets.ArrayOpKind.COPY_TO && !op.args().isEmpty()
                        ? slotOf(ctx, op.args().get(0))
                        : null;
        if (recvSlot == null && dstSlot == null) {
            return false;
        }
        WasmCodeBuilder c = ctx.code;
        WasmProgramLinker linker = fe.linker();
        WasmTypeSystem ts = linker.types();
        WasmLinearMemoryGen lin = linker.linearMem();
        int mem = lin.localMemoryIndex();
        int line = op.meta().line();

        if (op.kind() == LoweringTargets.ArrayOpKind.COPY_TO) {
            emitCopyTo(fe, op, recvSlot, dstSlot, arrOps);
            return true;
        }

        LinearArraySlot slot = recvSlot;
        PrimitiveKind ek = slot.elemKind();
        int shift = slot.elemShift();

        switch (op.kind()) {
            case SIZE -> {
                c.localGet(slot.lenLocal());
                ctx.stackKind = PrimitiveKind.INT;
            }
            case GET -> {
                int idx = ctx.newLocal("$lIdx", WasmValType.I32);
                fe.emitAs(op.args().get(0), PrimitiveKind.INT);
                c.localSet(idx);
                if (!op.inBounds()) {
                    c.localGet(idx)
                            .localGet(slot.lenLocal())
                            .i32Const(line)
                            .call(arrOps.fnCheckBounds);
                }
                emitAddr(c, slot, idx, shift);
                emitLoadElem(c, ek, mem);
                ctx.stackKind = ek;
            }
            case SET -> {
                int idx = ctx.newLocal("$lIdx", WasmValType.I32);
                int val = ctx.newLocal("$lVal", ts.valTypeFor(ek));
                fe.emitAs(op.args().get(0), PrimitiveKind.INT);
                c.localSet(idx);
                fe.emitAs(op.args().get(1), ek);
                c.localSet(val);
                if (!op.inBounds()) {
                    c.localGet(idx)
                            .localGet(slot.lenLocal())
                            .i32Const(line)
                            .call(arrOps.fnCheckBounds);
                }
                emitAddr(c, slot, idx, shift);
                c.localGet(val);
                emitStoreElem(c, ek, mem);
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case FILL -> {
                int off = ctx.newLocal("$lfOff", WasmValType.I32);
                int len = ctx.newLocal("$lfLen", WasmValType.I32);
                int val = ctx.newLocal("$lfVal", ts.valTypeFor(ek));
                fe.emitAs(op.args().get(0), PrimitiveKind.INT);
                c.localSet(off);
                fe.emitAs(op.args().get(1), PrimitiveKind.INT);
                c.localSet(len);
                fe.emitAs(op.args().get(2), ek);
                c.localSet(val);
                if (!op.inBounds()) {
                    emitRangeCheckOffLen(linker, c, off, len, slot.lenLocal(), line);
                }
                emitFillLoop(ctx, c, slot, off, len, val, mem);
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case FILL_ALL -> {
                int val = ctx.newLocal("$lfVal", ts.valTypeFor(ek));
                int zero = ctx.newLocal("$lfZero", WasmValType.I32);
                fe.emitAs(op.args().get(0), ek);
                c.localSet(val);
                c.i32Const(0).localSet(zero);
                emitFillLoop(ctx, c, slot, zero, slot.lenLocal(), val, mem);
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case FILL_RANGE -> {
                int start = ctx.newLocal("$lfrStart", WasmValType.I32);
                int end = ctx.newLocal("$lfrEnd", WasmValType.I32);
                int val = ctx.newLocal("$lfrVal", ts.valTypeFor(ek));
                int cnt = ctx.newLocal("$lfrCnt", WasmValType.I32);
                fe.emitAs(op.args().get(0), PrimitiveKind.INT);
                c.localSet(start);
                fe.emitAs(op.args().get(1), PrimitiveKind.INT);
                c.localSet(end);
                fe.emitAs(op.args().get(2), ek);
                c.localSet(val);
                c.localGet(start)
                        .i32Const(0)
                        .op(SimpleOp.I32_LT_S)
                        .localGet(end)
                        .localGet(start)
                        .op(SimpleOp.I32_LT_S)
                        .op(SimpleOp.I32_OR)
                        .localGet(end)
                        .localGet(slot.lenLocal())
                        .op(SimpleOp.I32_GT_S)
                        .op(SimpleOp.I32_OR)
                        .if_();
                linker.runtime().emitStringLit(c, "Array fill range out of bounds");
                c.i32Const(line).call(linker.runtime().fnThrowMsg).unreachable().end();
                c.localGet(end).localGet(start).op(SimpleOp.I32_SUB).localSet(cnt);
                emitFillLoop(ctx, c, slot, start, cnt, val, mem);
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case GET_U8,
                    GET_I16_LE,
                    GET_U16_LE,
                    GET_I32_LE,
                    GET_I64_LE,
                    GET_F32_LE,
                    GET_F64_LE,
                    GET_I16_BE,
                    GET_U16_BE,
                    GET_I32_BE,
                    GET_I64_BE,
                    GET_F32_BE,
                    GET_F64_BE ->
                    emitByteBinaryRead(fe, op, slot, mem);
            case SET_I16_LE,
                    SET_I32_LE,
                    SET_I64_LE,
                    SET_F32_LE,
                    SET_F64_LE,
                    SET_I16_BE,
                    SET_I32_BE,
                    SET_I64_BE,
                    SET_F32_BE,
                    SET_F64_BE ->
                    emitByteBinaryWrite(fe, op, slot, mem);
            default -> {
                return false;
            }
        }
        return true;
    }

    /**
     * Intercepts scalarized {@link HirExpr.SliceOp} BLAS-1 ops ({@code DOT_RAW}, {@code SCALE_RAW},
     * {@code AXPY_RAW}) involving a shadow-stack linear array, dispatching zero-copy to {@code
     * v128} SIMD kernels ({@code BIP089-D5}, {@code BIP089-D8}).
     */
    public static boolean tryEmitSliceOp(
            WasmFuncEmitter fe, HirExpr.SliceOp op, WasmSliceOpsGen sliceOps) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        WasmProgramLinker linker = fe.linker();
        WasmLinearMemoryGen lin = linker.linearMem();
        WasmSimdKernelsGen simd = linker.simdKernels();
        WasmTypeSystem ts = linker.types();
        int line = op.meta().line();
        boolean dbl = op.elemKind() == PrimitiveKind.DOUBLE;
        int shift = dbl ? 3 : 2;
        int wrapType = dbl ? ts.doubleArrayType : ts.floatArrayType;
        int arrType = dbl ? ts.f64ArrType : ts.f32ArrType;

        switch (op.kind()) {
            case SCALE_RAW -> {
                LinearArraySlot sA = slotOf(ctx, op.receiver());
                if (sA == null) return false;
                int offA = ctx.newLocal("$lsOff", WasmValType.I32);
                int lenA = ctx.newLocal("$lsLen", WasmValType.I32);
                int alpha = ctx.newLocal("$lsAlp", dbl ? WasmValType.F64 : WasmValType.F32);
                fe.emitAs(op.args().get(0), PrimitiveKind.INT);
                c.localSet(offA);
                fe.emitAs(op.args().get(1), PrimitiveKind.INT);
                c.localSet(lenA);
                fe.emitAs(op.args().get(2), dbl ? PrimitiveKind.DOUBLE : PrimitiveKind.FLOAT);
                c.localSet(alpha);
                c.localGet(sA.ptrLocal())
                        .localGet(offA)
                        .i32Const(shift)
                        .op(SimpleOp.I32_SHL)
                        .op(SimpleOp.I32_ADD)
                        .localGet(lenA)
                        .localGet(alpha)
                        .call(dbl ? simd.ensureLinScaleF64() : simd.ensureLinScaleF32());
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case DOT_RAW -> {
                LinearArraySlot sA = slotOf(ctx, op.receiver());
                LinearArraySlot sB = slotOf(ctx, op.args().get(2));
                if (sA == null && sB == null) return false;
                int offA = ctx.newLocal("$ldOffA", WasmValType.I32);
                int lenA = ctx.newLocal("$ldLenA", WasmValType.I32);
                int offB = ctx.newLocal("$ldOffB", WasmValType.I32);
                int lenB = ctx.newLocal("$ldLenB", WasmValType.I32);
                int gcArr = -1;
                fe.emitAs(op.args().get(0), PrimitiveKind.INT);
                c.localSet(offA);
                fe.emitAs(op.args().get(1), PrimitiveKind.INT);
                c.localSet(lenA);
                if (sB == null) {
                    gcArr = ctx.newLocal("$ldGcB", WasmValType.refNull(arrType));
                    fe.emitBoxed(op.args().get(2));
                    c.refCast(wrapType)
                            .structGet(wrapType, WasmTypeSystem.ARRAY_DATA_FIELD)
                            .localSet(gcArr);
                } else if (sA == null) {
                    gcArr = ctx.newLocal("$ldGcA", WasmValType.refNull(arrType));
                    fe.emitBoxed(op.receiver());
                    c.refCast(wrapType)
                            .structGet(wrapType, WasmTypeSystem.ARRAY_DATA_FIELD)
                            .localSet(gcArr);
                }
                fe.emitAs(op.args().get(3), PrimitiveKind.INT);
                c.localSet(offB);
                fe.emitAs(op.args().get(4), PrimitiveKind.INT);
                c.localSet(lenB);

                emitSliceLenMatchCheck(linker, c, lenA, lenB, line);

                if (sA != null && sB != null) {
                    c.localGet(sA.ptrLocal())
                            .localGet(offA)
                            .i32Const(shift)
                            .op(SimpleOp.I32_SHL)
                            .op(SimpleOp.I32_ADD)
                            .localGet(sB.ptrLocal())
                            .localGet(offB)
                            .i32Const(shift)
                            .op(SimpleOp.I32_SHL)
                            .op(SimpleOp.I32_ADD)
                            .localGet(lenA)
                            .call(dbl ? simd.ensureLinDotF64() : simd.ensureLinDotF32());
                } else {
                    // One side linear, one side GC: stage the GC operand onto scratch stack.
                    int savedSp = ctx.newLocal("$ldSp", WasmValType.I32);
                    int tmpPtr = ctx.newLocal("$ldTmp", WasmValType.I32);
                    int res = ctx.newLocal("$ldRes", dbl ? WasmValType.F64 : WasmValType.F32);
                    int gcOff = (sA == null) ? offA : offB;
                    LinearArraySlot linSlot = (sA != null) ? sA : sB;
                    int linOff = (sA != null) ? offA : offB;
                    c.globalGet(lin.spGlobal()).localSet(savedSp);
                    c.localGet(lenA)
                            .i32Const(shift)
                            .op(SimpleOp.I32_SHL)
                            .call(lin.ensureScratchPush())
                            .localSet(tmpPtr);
                    c.localGet(gcArr)
                            .refAsNonNull()
                            .localGet(gcOff)
                            .localGet(tmpPtr)
                            .localGet(lenA)
                            .call(dbl ? lin.ensureF64CopyToMem() : lin.ensureF32CopyToMem());
                    if (sA != null) {
                        c.localGet(linSlot.ptrLocal())
                                .localGet(linOff)
                                .i32Const(shift)
                                .op(SimpleOp.I32_SHL)
                                .op(SimpleOp.I32_ADD)
                                .localGet(tmpPtr);
                    } else {
                        c.localGet(tmpPtr)
                                .localGet(linSlot.ptrLocal())
                                .localGet(linOff)
                                .i32Const(shift)
                                .op(SimpleOp.I32_SHL)
                                .op(SimpleOp.I32_ADD);
                    }
                    c.localGet(lenA)
                            .call(dbl ? simd.ensureLinDotF64() : simd.ensureLinDotF32())
                            .localSet(res);
                    c.localGet(savedSp).localGet(tmpPtr).call(lin.ensureScratchPop());
                    c.localGet(res);
                }
                ctx.stackKind = dbl ? PrimitiveKind.DOUBLE : PrimitiveKind.FLOAT;
                return true;
            }
            case AXPY_RAW -> {
                LinearArraySlot sY = slotOf(ctx, op.receiver());
                LinearArraySlot sX = slotOf(ctx, op.args().get(3));
                if (sY == null && sX == null) return false;
                int offY = ctx.newLocal("$laOffY", WasmValType.I32);
                int lenY = ctx.newLocal("$laLenY", WasmValType.I32);
                int alpha = ctx.newLocal("$laAlp", dbl ? WasmValType.F64 : WasmValType.F32);
                int offX = ctx.newLocal("$laOffX", WasmValType.I32);
                int lenX = ctx.newLocal("$laLenX", WasmValType.I32);
                int gcY = -1;
                int gcX = -1;
                if (sY == null) {
                    gcY = ctx.newLocal("$laGcY", WasmValType.refNull(arrType));
                    fe.emitBoxed(op.receiver());
                    c.refCast(wrapType)
                            .structGet(wrapType, WasmTypeSystem.ARRAY_DATA_FIELD)
                            .localSet(gcY);
                }
                fe.emitAs(op.args().get(0), PrimitiveKind.INT);
                c.localSet(offY);
                fe.emitAs(op.args().get(1), PrimitiveKind.INT);
                c.localSet(lenY);
                fe.emitAs(op.args().get(2), dbl ? PrimitiveKind.DOUBLE : PrimitiveKind.FLOAT);
                c.localSet(alpha);
                if (sX == null) {
                    gcX = ctx.newLocal("$laGcX", WasmValType.refNull(arrType));
                    fe.emitBoxed(op.args().get(3));
                    c.refCast(wrapType)
                            .structGet(wrapType, WasmTypeSystem.ARRAY_DATA_FIELD)
                            .localSet(gcX);
                }
                fe.emitAs(op.args().get(4), PrimitiveKind.INT);
                c.localSet(offX);
                fe.emitAs(op.args().get(5), PrimitiveKind.INT);
                c.localSet(lenX);

                emitSliceLenMatchCheck(linker, c, lenY, lenX, line);

                if (sY != null && sX != null) {
                    c.localGet(sY.ptrLocal())
                            .localGet(offY)
                            .i32Const(shift)
                            .op(SimpleOp.I32_SHL)
                            .op(SimpleOp.I32_ADD)
                            .localGet(lenY)
                            .localGet(alpha)
                            .localGet(sX.ptrLocal())
                            .localGet(offX)
                            .i32Const(shift)
                            .op(SimpleOp.I32_SHL)
                            .op(SimpleOp.I32_ADD)
                            .call(dbl ? simd.ensureLinAxpyF64() : simd.ensureLinAxpyF32());
                } else if (sY != null) {
                    // Y linear, X GC: stage X into scratch, run SIMD axpy in place on Y.
                    int savedSp = ctx.newLocal("$laSp", WasmValType.I32);
                    int tmpX = ctx.newLocal("$laTmpX", WasmValType.I32);
                    c.globalGet(lin.spGlobal()).localSet(savedSp);
                    c.localGet(lenY)
                            .i32Const(shift)
                            .op(SimpleOp.I32_SHL)
                            .call(lin.ensureScratchPush())
                            .localSet(tmpX);
                    c.localGet(gcX)
                            .refAsNonNull()
                            .localGet(offX)
                            .localGet(tmpX)
                            .localGet(lenY)
                            .call(dbl ? lin.ensureF64CopyToMem() : lin.ensureF32CopyToMem());
                    c.localGet(sY.ptrLocal())
                            .localGet(offY)
                            .i32Const(shift)
                            .op(SimpleOp.I32_SHL)
                            .op(SimpleOp.I32_ADD)
                            .localGet(lenY)
                            .localGet(alpha)
                            .localGet(tmpX)
                            .call(dbl ? simd.ensureLinAxpyF64() : simd.ensureLinAxpyF32());
                    c.localGet(savedSp).localGet(tmpX).call(lin.ensureScratchPop());
                } else {
                    // Y GC, X linear: stage Y, run SIMD axpy, write Y back.
                    int savedSp = ctx.newLocal("$laSp", WasmValType.I32);
                    int tmpY = ctx.newLocal("$laTmpY", WasmValType.I32);
                    c.globalGet(lin.spGlobal()).localSet(savedSp);
                    c.localGet(lenY)
                            .i32Const(shift)
                            .op(SimpleOp.I32_SHL)
                            .call(lin.ensureScratchPush())
                            .localSet(tmpY);
                    c.localGet(gcY)
                            .refAsNonNull()
                            .localGet(offY)
                            .localGet(tmpY)
                            .localGet(lenY)
                            .call(dbl ? lin.ensureF64CopyToMem() : lin.ensureF32CopyToMem());
                    c.localGet(tmpY)
                            .localGet(lenY)
                            .localGet(alpha)
                            .localGet(sX.ptrLocal())
                            .localGet(offX)
                            .i32Const(shift)
                            .op(SimpleOp.I32_SHL)
                            .op(SimpleOp.I32_ADD)
                            .call(dbl ? simd.ensureLinAxpyF64() : simd.ensureLinAxpyF32());
                    c.localGet(gcY)
                            .refAsNonNull()
                            .localGet(offY)
                            .localGet(tmpY)
                            .localGet(lenY)
                            .call(dbl ? lin.ensureF64CopyFromMem() : lin.ensureF32CopyFromMem());
                    c.localGet(savedSp).localGet(tmpY).call(lin.ensureScratchPop());
                }
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    // ---------------------------------------------------------------- internals

    private static void emitCopyTo(
            WasmFuncEmitter fe,
            HirExpr.ArrayOp op,
            LinearArraySlot srcSlot,
            LinearArraySlot dstSlot,
            WasmArrayOpsGen arrOps) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        WasmProgramLinker linker = fe.linker();
        WasmTypeSystem ts = linker.types();
        WasmLinearMemoryGen lin = linker.linearMem();
        int mem = lin.localMemoryIndex();
        int line = op.meta().line();
        PrimitiveKind ek = op.elemKind();
        int shift = elemShift(ek);
        int wrapType = arrOps.wrapperTypeFor(ek);
        int backingType = arrOps.backingArrTypeFor(ek);

        int srcGc = -1;
        int dstGc = -1;
        int srcLen = ctx.newLocal("$lctSrcLen", WasmValType.I32);
        int dstLen = ctx.newLocal("$lctDstLen", WasmValType.I32);
        int dstOff = ctx.newLocal("$lctDstOff", WasmValType.I32);
        int srcOff = ctx.newLocal("$lctSrcOff", WasmValType.I32);
        int len = ctx.newLocal("$lctLen", WasmValType.I32);

        if (srcSlot != null) {
            c.localGet(srcSlot.lenLocal()).localSet(srcLen);
        } else {
            srcGc = ctx.newLocal("$lctSrcGc", WasmValType.ref(backingType));
            fe.emitBoxed(op.receiver());
            c.refCast(wrapType)
                    .structGet(wrapType, WasmTypeSystem.ARRAY_DATA_FIELD)
                    .refAsNonNull()
                    .localTee(srcGc)
                    .arrayLen()
                    .localSet(srcLen);
        }
        if (dstSlot != null) {
            c.localGet(dstSlot.lenLocal()).localSet(dstLen);
        } else {
            dstGc = ctx.newLocal("$lctDstGc", WasmValType.ref(backingType));
            fe.emitBoxed(op.args().get(0));
            c.refCast(wrapType)
                    .structGet(wrapType, WasmTypeSystem.ARRAY_DATA_FIELD)
                    .refAsNonNull()
                    .localTee(dstGc)
                    .arrayLen()
                    .localSet(dstLen);
        }
        fe.emitAs(op.args().get(1), PrimitiveKind.INT);
        c.localSet(dstOff);
        fe.emitAs(op.args().get(2), PrimitiveKind.INT);
        c.localSet(srcOff);
        fe.emitAs(op.args().get(3), PrimitiveKind.INT);
        c.localSet(len);

        // Bounds check: len < 0 || srcOff < 0 || dstOff < 0 || srcOff > srcLen - len || dstOff >
        // dstLen - len
        c.localGet(len)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .localGet(srcOff)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .op(SimpleOp.I32_OR)
                .localGet(dstOff)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .op(SimpleOp.I32_OR)
                .localGet(srcOff)
                .localGet(srcLen)
                .localGet(len)
                .op(SimpleOp.I32_SUB)
                .op(SimpleOp.I32_GT_S)
                .op(SimpleOp.I32_OR)
                .localGet(dstOff)
                .localGet(dstLen)
                .localGet(len)
                .op(SimpleOp.I32_SUB)
                .op(SimpleOp.I32_GT_S)
                .op(SimpleOp.I32_OR)
                .if_();
        linker.runtime().emitStringLit(c, "Array copyTo out of bounds");
        c.i32Const(line).call(linker.runtime().fnThrowMsg).unreachable().end();

        c.localGet(len).i32Const(0).op(SimpleOp.I32_GT_S).if_();
        if (srcSlot != null && dstSlot != null) {
            // Linear -> linear: native overlapping memory.copy!
            emitAddr(c, dstSlot, dstOff, shift);
            emitAddr(c, srcSlot, srcOff, shift);
            if (shift == 0) {
                c.localGet(len);
            } else {
                c.localGet(len).i32Const(shift).op(SimpleOp.I32_SHL);
            }
            c.memoryCopy(mem, mem);
        } else if (srcSlot != null) {
            // Linear -> GC
            if (ek == PrimitiveKind.BYTE) {
                c.localGet(dstGc)
                        .localGet(dstOff)
                        .localGet(srcSlot.ptrLocal())
                        .localGet(srcOff)
                        .op(SimpleOp.I32_ADD)
                        .localGet(len)
                        .call(lin.ensureBytesCopyFromMem());
            } else if (ek == PrimitiveKind.FLOAT) {
                c.localGet(dstGc).localGet(dstOff);
                emitAddr(c, srcSlot, srcOff, shift);
                c.localGet(len).call(lin.ensureF32CopyFromMem());
            } else if (ek == PrimitiveKind.DOUBLE) {
                c.localGet(dstGc).localGet(dstOff);
                emitAddr(c, srcSlot, srcOff, shift);
                c.localGet(len).call(lin.ensureF64CopyFromMem());
            } else {
                int i = ctx.newLocal("$lctI", WasmValType.I32);
                c.i32Const(0).localSet(i);
                c.block().loop();
                c.localGet(i).localGet(len).op(SimpleOp.I32_GE_S).brIf(1);
                c.localGet(dstGc).localGet(dstOff).localGet(i).op(SimpleOp.I32_ADD);
                c.localGet(srcSlot.ptrLocal()).localGet(srcOff).localGet(i).op(SimpleOp.I32_ADD);
                if (shift > 0) c.i32Const(shift).op(SimpleOp.I32_SHL);
                c.op(SimpleOp.I32_ADD);
                emitLoadElem(c, ek, mem);
                c.arraySet(backingType);
                c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
                c.end().end();
            }
        } else {
            // GC -> linear
            if (ek == PrimitiveKind.BYTE) {
                c.localGet(srcGc)
                        .localGet(srcOff)
                        .localGet(dstSlot.ptrLocal())
                        .localGet(dstOff)
                        .op(SimpleOp.I32_ADD)
                        .localGet(len)
                        .call(lin.ensureBytesCopyToMem());
            } else if (ek == PrimitiveKind.FLOAT) {
                c.localGet(srcGc).localGet(srcOff);
                emitAddr(c, dstSlot, dstOff, shift);
                c.localGet(len).call(lin.ensureF32CopyToMem());
            } else if (ek == PrimitiveKind.DOUBLE) {
                c.localGet(srcGc).localGet(srcOff);
                emitAddr(c, dstSlot, dstOff, shift);
                c.localGet(len).call(lin.ensureF64CopyToMem());
            } else {
                int i = ctx.newLocal("$lctI", WasmValType.I32);
                c.i32Const(0).localSet(i);
                c.block().loop();
                c.localGet(i).localGet(len).op(SimpleOp.I32_GE_S).brIf(1);
                c.localGet(dstSlot.ptrLocal()).localGet(dstOff).localGet(i).op(SimpleOp.I32_ADD);
                if (shift > 0) c.i32Const(shift).op(SimpleOp.I32_SHL);
                c.op(SimpleOp.I32_ADD);
                c.localGet(srcGc).localGet(srcOff).localGet(i).op(SimpleOp.I32_ADD);
                emitGcArrayGet(c, ek, backingType);
                emitStoreElem(c, ek, mem);
                c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
                c.end().end();
            }
        }
        c.end();
        c.refNull(ts.anyType);
        ctx.stackKind = PrimitiveKind.NONE;
    }

    private static void emitByteBinaryRead(
            WasmFuncEmitter fe, HirExpr.ArrayOp op, LinearArraySlot slot, int mem) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        WasmProgramLinker linker = fe.linker();
        int line = op.meta().line();
        int width = byteOpWidth(op.kind());
        int off = ctx.newLocal("$lbOff", WasmValType.I32);
        fe.emitAs(op.args().get(0), PrimitiveKind.INT);
        c.localSet(off);
        if (!op.inBounds()) {
            emitByteWidthCheck(linker, c, off, width, slot.lenLocal(), line);
        }
        int addr = ctx.newLocal("$lbAddr", WasmValType.I32);
        c.localGet(slot.ptrLocal()).localGet(off).op(SimpleOp.I32_ADD).localSet(addr);
        switch (op.kind()) {
            case GET_U8 -> {
                c.localGet(addr).memOp(MemOpKind.I32_LOAD8_U, 0, 0, mem);
                ctx.stackKind = PrimitiveKind.INT;
            }
            case GET_U16_LE -> {
                c.localGet(addr).memOp(MemOpKind.I32_LOAD16_U, 0, 0, mem);
                ctx.stackKind = PrimitiveKind.INT;
            }
            case GET_I16_LE -> {
                c.localGet(addr).memOp(MemOpKind.I32_LOAD16_S, 0, 0, mem);
                ctx.stackKind = PrimitiveKind.INT;
            }
            case GET_I32_LE -> {
                c.localGet(addr).i32Load(0, 0, mem);
                ctx.stackKind = PrimitiveKind.INT;
            }
            case GET_I64_LE -> {
                c.localGet(addr).i64Load(0, 0, mem);
                ctx.stackKind = PrimitiveKind.LONG;
            }
            case GET_F32_LE -> {
                c.localGet(addr).memOp(MemOpKind.F32_LOAD, 0, 0, mem);
                ctx.stackKind = PrimitiveKind.FLOAT;
            }
            case GET_F64_LE -> {
                c.localGet(addr).memOp(MemOpKind.F64_LOAD, 0, 0, mem);
                ctx.stackKind = PrimitiveKind.DOUBLE;
            }
            case GET_U16_BE -> {
                emitLoadU16BE(c, addr, mem);
                ctx.stackKind = PrimitiveKind.INT;
            }
            case GET_I16_BE -> {
                emitLoadU16BE(c, addr, mem);
                c.op(SimpleOp.I32_EXTEND16_S);
                ctx.stackKind = PrimitiveKind.INT;
            }
            case GET_I32_BE -> {
                emitLoadI32BE(c, addr, mem);
                ctx.stackKind = PrimitiveKind.INT;
            }
            case GET_I64_BE -> {
                emitLoadI64BE(c, addr, mem);
                ctx.stackKind = PrimitiveKind.LONG;
            }
            case GET_F32_BE -> {
                emitLoadI32BE(c, addr, mem);
                c.op(SimpleOp.F32_REINTERPRET_I32);
                ctx.stackKind = PrimitiveKind.FLOAT;
            }
            case GET_F64_BE -> {
                emitLoadI64BE(c, addr, mem);
                c.op(SimpleOp.F64_REINTERPRET_I64);
                ctx.stackKind = PrimitiveKind.DOUBLE;
            }
            default -> throw new IllegalStateException("Unexpected read op: " + op.kind());
        }
    }

    private static void emitByteBinaryWrite(
            WasmFuncEmitter fe, HirExpr.ArrayOp op, LinearArraySlot slot, int mem) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        WasmProgramLinker linker = fe.linker();
        WasmTypeSystem ts = linker.types();
        int line = op.meta().line();
        int width = byteOpWidth(op.kind());
        int off = ctx.newLocal("$lbOff", WasmValType.I32);
        fe.emitAs(op.args().get(0), PrimitiveKind.INT);
        c.localSet(off);

        PrimitiveKind valKind =
                switch (op.kind()) {
                    case SET_I64_LE, SET_I64_BE -> PrimitiveKind.LONG;
                    case SET_F32_LE, SET_F32_BE -> PrimitiveKind.FLOAT;
                    case SET_F64_LE, SET_F64_BE -> PrimitiveKind.DOUBLE;
                    default -> PrimitiveKind.INT;
                };
        int val = ctx.newLocal("$lbVal", ts.valTypeFor(valKind));
        fe.emitAs(op.args().get(1), valKind);
        c.localSet(val);

        if (!op.inBounds()) {
            boolean prefixWrite =
                    op.kind() == LoweringTargets.ArrayOpKind.SET_I16_LE
                            || op.kind() == LoweringTargets.ArrayOpKind.SET_I32_LE
                            || op.kind() == LoweringTargets.ArrayOpKind.SET_I64_LE;
            if (prefixWrite) {
                emitLePrefixWriteOnOob(
                        ctx,
                        linker,
                        c,
                        slot,
                        off,
                        val,
                        valKind == PrimitiveKind.LONG,
                        width,
                        mem,
                        line);
            } else {
                emitByteWidthCheck(linker, c, off, width, slot.lenLocal(), line);
            }
        }
        int addr = ctx.newLocal("$lbAddr", WasmValType.I32);
        c.localGet(slot.ptrLocal()).localGet(off).op(SimpleOp.I32_ADD).localSet(addr);
        switch (op.kind()) {
            case SET_I16_LE ->
                    c.localGet(addr).localGet(val).memOp(MemOpKind.I32_STORE16, 0, 0, mem);
            case SET_I32_LE -> c.localGet(addr).localGet(val).i32Store(0, 0, mem);
            case SET_I64_LE -> c.localGet(addr).localGet(val).i64Store(0, 0, mem);
            case SET_F32_LE -> c.localGet(addr).localGet(val).memOp(MemOpKind.F32_STORE, 0, 0, mem);
            case SET_F64_LE -> c.localGet(addr).localGet(val).memOp(MemOpKind.F64_STORE, 0, 0, mem);
            case SET_I16_BE -> {
                c.localGet(addr)
                        .localGet(val)
                        .i32Const(8)
                        .op(SimpleOp.I32_SHR_U)
                        .memOp(MemOpKind.I32_STORE8, 0, 0, mem);
                c.localGet(addr).localGet(val).memOp(MemOpKind.I32_STORE8, 0, 1, mem);
            }
            case SET_I32_BE -> emitStoreI32BE(c, addr, val, mem);
            case SET_I64_BE -> emitStoreI64BE(c, addr, val, mem);
            case SET_F32_BE -> {
                int bits = ctx.newLocal("$lbF32B", WasmValType.I32);
                c.localGet(val).op(SimpleOp.I32_REINTERPRET_F32).localSet(bits);
                emitStoreI32BE(c, addr, bits, mem);
            }
            case SET_F64_BE -> {
                int bits = ctx.newLocal("$lbF64B", WasmValType.I64);
                c.localGet(val).op(SimpleOp.I64_REINTERPRET_F64).localSet(bits);
                emitStoreI64BE(c, addr, bits, mem);
            }
            default -> throw new IllegalStateException("Unexpected write op: " + op.kind());
        }
        c.refNull(ts.anyType);
        ctx.stackKind = PrimitiveKind.NONE;
    }

    private static void emitLoadU16BE(WasmCodeBuilder c, int addr, int mem) {
        c.localGet(addr)
                .memOp(MemOpKind.I32_LOAD8_U, 0, 0, mem)
                .i32Const(8)
                .op(SimpleOp.I32_SHL)
                .localGet(addr)
                .memOp(MemOpKind.I32_LOAD8_U, 0, 1, mem)
                .op(SimpleOp.I32_OR);
    }

    private static void emitLoadI32BE(WasmCodeBuilder c, int addr, int mem) {
        c.localGet(addr)
                .memOp(MemOpKind.I32_LOAD8_U, 0, 0, mem)
                .i32Const(24)
                .op(SimpleOp.I32_SHL)
                .localGet(addr)
                .memOp(MemOpKind.I32_LOAD8_U, 0, 1, mem)
                .i32Const(16)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_OR)
                .localGet(addr)
                .memOp(MemOpKind.I32_LOAD8_U, 0, 2, mem)
                .i32Const(8)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_OR)
                .localGet(addr)
                .memOp(MemOpKind.I32_LOAD8_U, 0, 3, mem)
                .op(SimpleOp.I32_OR);
    }

    private static void emitLoadI64BE(WasmCodeBuilder c, int addr, int mem) {
        emitLoadI32BE(c, addr, mem);
        c.op(SimpleOp.I64_EXTEND_I32_U).i64Const(32).op(SimpleOp.I64_SHL);
        c.localGet(addr)
                .memOp(MemOpKind.I32_LOAD8_U, 0, 4, mem)
                .i32Const(24)
                .op(SimpleOp.I32_SHL)
                .localGet(addr)
                .memOp(MemOpKind.I32_LOAD8_U, 0, 5, mem)
                .i32Const(16)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_OR)
                .localGet(addr)
                .memOp(MemOpKind.I32_LOAD8_U, 0, 6, mem)
                .i32Const(8)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_OR)
                .localGet(addr)
                .memOp(MemOpKind.I32_LOAD8_U, 0, 7, mem)
                .op(SimpleOp.I32_OR)
                .op(SimpleOp.I64_EXTEND_I32_U)
                .op(SimpleOp.I64_OR);
    }

    private static void emitStoreI32BE(WasmCodeBuilder c, int addr, int val, int mem) {
        c.localGet(addr)
                .localGet(val)
                .i32Const(24)
                .op(SimpleOp.I32_SHR_U)
                .memOp(MemOpKind.I32_STORE8, 0, 0, mem);
        c.localGet(addr)
                .localGet(val)
                .i32Const(16)
                .op(SimpleOp.I32_SHR_U)
                .memOp(MemOpKind.I32_STORE8, 0, 1, mem);
        c.localGet(addr)
                .localGet(val)
                .i32Const(8)
                .op(SimpleOp.I32_SHR_U)
                .memOp(MemOpKind.I32_STORE8, 0, 2, mem);
        c.localGet(addr).localGet(val).memOp(MemOpKind.I32_STORE8, 0, 3, mem);
    }

    private static void emitStoreI64BE(WasmCodeBuilder c, int addr, int val, int mem) {
        for (int b = 0; b < 8; b++) {
            int shift = (7 - b) * 8;
            c.localGet(addr).localGet(val);
            if (shift > 0) c.i64Const(shift).op(SimpleOp.I64_SHR_U);
            c.op(SimpleOp.I32_WRAP_I64).memOp(MemOpKind.I32_STORE8, 0, b, mem);
        }
    }

    private static void emitFillLoop(
            WasmFuncEmitter.EmitCtx ctx,
            WasmCodeBuilder c,
            LinearArraySlot slot,
            int off,
            int len,
            int val,
            int mem) {
        PrimitiveKind ek = slot.elemKind();
        int shift = slot.elemShift();
        c.localGet(len).i32Const(0).op(SimpleOp.I32_GT_S).if_();
        if (shift == 0) {
            c.localGet(slot.ptrLocal())
                    .localGet(off)
                    .op(SimpleOp.I32_ADD)
                    .localGet(val)
                    .localGet(len)
                    .memoryFill(mem);
        } else {
            int i = ctx.newLocal("$lfI", WasmValType.I32);
            c.i32Const(0).localSet(i);
            c.block().loop();
            c.localGet(i).localGet(len).op(SimpleOp.I32_GE_S).brIf(1);
            c.localGet(slot.ptrLocal())
                    .localGet(off)
                    .localGet(i)
                    .op(SimpleOp.I32_ADD)
                    .i32Const(shift)
                    .op(SimpleOp.I32_SHL)
                    .op(SimpleOp.I32_ADD)
                    .localGet(val);
            emitStoreElem(c, ek, mem);
            c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
            c.end().end();
        }
        c.end();
    }

    private static void emitRangeCheckOffLen(
            WasmProgramLinker linker, WasmCodeBuilder c, int off, int len, int arrLen, int line) {
        c.localGet(off)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .localGet(len)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .op(SimpleOp.I32_OR)
                .localGet(off)
                .localGet(arrLen)
                .localGet(len)
                .op(SimpleOp.I32_SUB)
                .op(SimpleOp.I32_GT_S)
                .op(SimpleOp.I32_OR)
                .if_();
        linker.runtime().emitStringLit(c, "Array fill range out of bounds");
        c.i32Const(line).call(linker.runtime().fnThrowMsg).unreachable().end();
    }

    private static void emitLePrefixWriteOnOob(
            WasmFuncEmitter.EmitCtx ctx,
            WasmProgramLinker linker,
            WasmCodeBuilder c,
            LinearArraySlot slot,
            int off,
            int val,
            boolean isLong,
            int width,
            int mem,
            int line) {
        c.localGet(off)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .localGet(off)
                .localGet(slot.lenLocal())
                .i32Const(width)
                .op(SimpleOp.I32_SUB)
                .op(SimpleOp.I32_GT_S)
                .op(SimpleOp.I32_OR)
                .if_();
        // Match HirArrayIdiomPass prefix-write semantics: write in-bounds bytes 0..k-1 before
        // throwing on the first OOB byte (BIP064-I4, BIP032).
        int k = ctx.newLocal("$lbK", WasmValType.I32);
        c.localGet(off).i32Const(0).op(SimpleOp.I32_GE_S).if_();
        c.i32Const(0).localSet(k);
        c.block().loop();
        c.localGet(k).i32Const(width).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(off)
                .localGet(k)
                .op(SimpleOp.I32_ADD)
                .localGet(slot.lenLocal())
                .op(SimpleOp.I32_GE_S)
                .brIf(1);
        c.localGet(slot.ptrLocal())
                .localGet(off)
                .localGet(k)
                .op(SimpleOp.I32_ADD)
                .op(SimpleOp.I32_ADD);
        if (isLong) {
            c.localGet(val)
                    .localGet(k)
                    .i32Const(3)
                    .op(SimpleOp.I32_SHL)
                    .op(SimpleOp.I64_EXTEND_I32_U)
                    .op(SimpleOp.I64_SHR_U)
                    .op(SimpleOp.I32_WRAP_I64);
        } else {
            c.localGet(val).localGet(k).i32Const(3).op(SimpleOp.I32_SHL).op(SimpleOp.I32_SHR_U);
        }
        c.memOp(MemOpKind.I32_STORE8, 0, 0, mem);
        c.localGet(k).i32Const(1).op(SimpleOp.I32_ADD).localSet(k).br(0);
        c.end().end();
        c.end();
        linker.runtime().emitStringLit(c, "Array index out of bounds");
        c.i32Const(line).call(linker.runtime().fnThrowMsg).unreachable().end();
    }

    private static void emitByteWidthCheck(
            WasmProgramLinker linker, WasmCodeBuilder c, int off, int width, int arrLen, int line) {
        c.localGet(off)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .localGet(off)
                .localGet(arrLen)
                .i32Const(width)
                .op(SimpleOp.I32_SUB)
                .op(SimpleOp.I32_GT_S)
                .op(SimpleOp.I32_OR)
                .if_();
        linker.runtime().emitStringLit(c, "Array index out of bounds");
        c.i32Const(line).call(linker.runtime().fnThrowMsg).unreachable().end();
    }

    private static void emitSliceLenMatchCheck(
            WasmProgramLinker linker, WasmCodeBuilder c, int lenA, int lenB, int line) {
        c.localGet(lenA).localGet(lenB).op(SimpleOp.I32_NE).if_();
        linker.runtime().emitStringLit(c, "Slice lengths must match");
        c.i32Const(line).call(linker.runtime().fnThrowMsg).unreachable().end();
    }

    private static void emitAddr(WasmCodeBuilder c, LinearArraySlot slot, int idxLocal, int shift) {
        c.localGet(slot.ptrLocal()).localGet(idxLocal);
        if (shift > 0) {
            c.i32Const(shift).op(SimpleOp.I32_SHL);
        }
        c.op(SimpleOp.I32_ADD);
    }

    private static void emitLoadElem(WasmCodeBuilder c, PrimitiveKind ek, int mem) {
        switch (ek) {
            case BYTE -> c.memOp(MemOpKind.I32_LOAD8_S, 0, 0, mem);
            case BOOL -> c.memOp(MemOpKind.I32_LOAD8_U, 0, 0, mem);
            case SHORT -> c.memOp(MemOpKind.I32_LOAD16_S, 1, 0, mem);
            case CHAR -> c.memOp(MemOpKind.I32_LOAD16_U, 1, 0, mem);
            case INT -> c.i32Load(2, 0, mem);
            case LONG -> c.i64Load(3, 0, mem);
            case FLOAT -> c.memOp(MemOpKind.F32_LOAD, 2, 0, mem);
            case DOUBLE -> c.memOp(MemOpKind.F64_LOAD, 3, 0, mem);
            default -> throw new IllegalStateException("Unsupported linear element kind: " + ek);
        }
    }

    private static void emitStoreElem(WasmCodeBuilder c, PrimitiveKind ek, int mem) {
        switch (ek) {
            case BYTE, BOOL -> c.memOp(MemOpKind.I32_STORE8, 0, 0, mem);
            case SHORT, CHAR -> c.memOp(MemOpKind.I32_STORE16, 1, 0, mem);
            case INT -> c.i32Store(2, 0, mem);
            case LONG -> c.i64Store(3, 0, mem);
            case FLOAT -> c.memOp(MemOpKind.F32_STORE, 2, 0, mem);
            case DOUBLE -> c.memOp(MemOpKind.F64_STORE, 3, 0, mem);
            default -> throw new IllegalStateException("Unsupported linear element kind: " + ek);
        }
    }

    private static void emitGcArrayGet(WasmCodeBuilder c, PrimitiveKind ek, int backingType) {
        switch (ek) {
            case BYTE, SHORT -> c.arrayGetS(backingType);
            case BOOL, CHAR -> c.arrayGetU(backingType);
            default -> c.arrayGet(backingType);
        }
    }

    private static int elemShift(PrimitiveKind ek) {
        return switch (ek) {
            case BYTE, BOOL -> 0;
            case SHORT, CHAR -> 1;
            case INT, FLOAT -> 2;
            case LONG, DOUBLE -> 3;
            default -> throw new IllegalStateException("Unsupported linear element kind: " + ek);
        };
    }

    private static int byteOpWidth(LoweringTargets.ArrayOpKind kind) {
        return switch (kind) {
            case GET_U8 -> 1;
            case GET_I16_LE, GET_U16_LE, GET_I16_BE, GET_U16_BE, SET_I16_LE, SET_I16_BE -> 2;
            case GET_I32_LE,
                    GET_I32_BE,
                    GET_F32_LE,
                    GET_F32_BE,
                    SET_I32_LE,
                    SET_I32_BE,
                    SET_F32_LE,
                    SET_F32_BE ->
                    4;
            case GET_I64_LE,
                    GET_I64_BE,
                    GET_F64_LE,
                    GET_F64_BE,
                    SET_I64_LE,
                    SET_I64_BE,
                    SET_F64_LE,
                    SET_F64_BE ->
                    8;
            default -> throw new IllegalStateException("Not a byte binary op: " + kind);
        };
    }
}
