package org.babblelang.runtime.wasm;

import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmFuncEmitter;
import org.babblelang.backend.wasm.WasmInstr.SimpleOp;
import org.babblelang.backend.wasm.WasmProgramLinker;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.runtime.wasm.WasmLinearArrayEmitter.LinearArraySlot;

/**
 * {@code BIP089-D11}: Linear-memory array/slice comparison ({@code equals}, {@code mismatch} with
 * 16-byte {@code v128} SIMD for bytes), scalarized local linear slices, and allocation-free
 * scalarized {@code arr.sliceLen(...).mismatch(arr.sliceLen(...))} lowering.
 */
public final class WasmLinearCompareAndSliceEmitter {
    private WasmLinearCompareAndSliceEmitter() {}

    /**
     * Emits {@code a.equals(b)} where at least one of {@code aSlot}, {@code bSlot} is a linear
     * array slot.
     */
    public static void emitArrayEquals(
            WasmFuncEmitter fe,
            HirExpr.ArrayOp op,
            LinearArraySlot aSlot,
            LinearArraySlot bSlot,
            WasmArrayOpsGen arrOps) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        WasmProgramLinker linker = fe.linker();
        WasmLinearMemoryGen lin = linker.linearMem();
        int mem = lin.localMemoryIndex();
        LinearArraySlot linSlot = aSlot != null ? aSlot : bSlot;
        PrimitiveKind ek = linSlot.elemKind();
        int shift = linSlot.elemShift();

        if (aSlot != null && bSlot != null) {
            if (ek == PrimitiveKind.BYTE) {
                int fEq = linker.linearByteKernels().ensureBytesEquals();
                c.localGet(aSlot.ptrLocal())
                        .localGet(aSlot.lenLocal())
                        .localGet(bSlot.ptrLocal())
                        .localGet(bSlot.lenLocal())
                        .call(fEq);
                ctx.stackKind = PrimitiveKind.BOOL;
                return;
            }
            emitLinLinEquals(
                    ctx,
                    linker,
                    c,
                    aSlot.ptrLocal(),
                    aSlot.lenLocal(),
                    bSlot.ptrLocal(),
                    bSlot.lenLocal(),
                    ek,
                    shift,
                    mem);
            ctx.stackKind = PrimitiveKind.BOOL;
            return;
        }

        // One linear, one GC expression (which may dynamically be null or a different type).
        int wt = arrOps.wrapperTypeFor(ek);
        int bt = arrOps.backingArrTypeFor(ek);
        int gcAny = ctx.newLocal("$leGcAny", linker.types().anyRef());
        int gcArr = ctx.newLocal("$leGcArr", WasmValType.ref(bt));
        int gcLen = ctx.newLocal("$leGcLen", WasmValType.I32);
        int zero = ctx.newLocal("$leZero", WasmValType.I32);
        HirExpr gcExpr = aSlot == null ? op.receiver() : op.args().get(0);
        fe.emitBoxed(gcExpr);
        c.localSet(gcAny);
        c.localGet(gcAny).refTest(wt).if_(WasmValType.I32);
        c.localGet(gcAny)
                .refCast(wt)
                .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                .refAsNonNull()
                .localTee(gcArr)
                .arrayLen()
                .localSet(gcLen);
        c.localGet(linSlot.lenLocal()).localGet(gcLen).op(SimpleOp.I32_NE).if_(WasmValType.I32);
        c.i32Const(0).else_();
        c.i32Const(0).localSet(zero);
        if (ek == PrimitiveKind.BYTE) {
            int fMis = linker.linearByteKernels().ensureBytesMismatchMixed();
            c.localGet(linSlot.ptrLocal())
                    .localGet(gcArr)
                    .i32Const(0)
                    .localGet(gcLen)
                    .call(fMis)
                    .i32Const(0)
                    .op(SimpleOp.I32_LT_S);
        } else {
            emitLinGcMismatchIdx(
                    ctx, linker, c, linSlot.ptrLocal(), gcArr, zero, gcLen, ek, shift, bt, mem);
            c.i32Const(0).op(SimpleOp.I32_LT_S);
        }
        c.end().else_().i32Const(0).end();
        ctx.stackKind = PrimitiveKind.BOOL;
    }

    /**
     * Emits {@code a.mismatch(b)} where at least one of {@code aSlot}, {@code bSlot} is a linear
     * array slot.
     */
    public static void emitArrayMismatch(
            WasmFuncEmitter fe,
            HirExpr.ArrayOp op,
            LinearArraySlot aSlot,
            LinearArraySlot bSlot,
            WasmArrayOpsGen arrOps) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        WasmProgramLinker linker = fe.linker();
        WasmLinearMemoryGen lin = linker.linearMem();
        int mem = lin.localMemoryIndex();
        LinearArraySlot linSlot = aSlot != null ? aSlot : bSlot;
        PrimitiveKind ek = linSlot.elemKind();
        int shift = linSlot.elemShift();

        if (aSlot != null && bSlot != null) {
            emitLinLinMismatch(
                    ctx,
                    linker,
                    c,
                    aSlot.ptrLocal(),
                    aSlot.lenLocal(),
                    bSlot.ptrLocal(),
                    bSlot.lenLocal(),
                    ek,
                    shift,
                    mem);
            ctx.stackKind = PrimitiveKind.INT;
            return;
        }

        int wt = arrOps.wrapperTypeFor(ek);
        int bt = arrOps.backingArrTypeFor(ek);
        int gcArr = ctx.newLocal("$lmGcArr", WasmValType.ref(bt));
        int gcLen = ctx.newLocal("$lmGcLen", WasmValType.I32);
        int zero = ctx.newLocal("$lmZero", WasmValType.I32);
        HirExpr gcExpr = aSlot == null ? op.receiver() : op.args().get(0);
        fe.emitBoxed(gcExpr);
        c.refCast(wt)
                .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                .refAsNonNull()
                .localTee(gcArr)
                .arrayLen()
                .localSet(gcLen);
        c.i32Const(0).localSet(zero);
        emitLinGcMismatchFull(
                ctx,
                linker,
                c,
                linSlot.ptrLocal(),
                linSlot.lenLocal(),
                gcArr,
                zero,
                gcLen,
                ek,
                shift,
                bt,
                mem);
        ctx.stackKind = PrimitiveKind.INT;
    }

    /**
     * Emits a local linear slice definition {@code def view = linArr.slice*(...)} directly into a
     * non-owned {@link LinearArraySlot} ({@code ptr = base.ptr + (off << shift), len = sliceLen}),
     * leaving a dummy {@code null} {@code $Any} on stack.
     */
    public static void emitLinearSliceDef(
            WasmFuncEmitter fe, LinearArraySlot dstSlot, HirExpr.SliceOp sliceOp) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        LinearArraySlot base = WasmLinearArrayEmitter.slotOf(ctx, sliceOp.receiver());
        int line = sliceOp.meta().line();
        emitSlicePtrLen(fe, base, sliceOp, dstSlot.ptrLocal(), dstSlot.lenLocal(), line);
        c.refNull(fe.linker().types().anyType);
        ctx.stackKind = PrimitiveKind.NONE;
    }

    /**
     * Attempts to emit {@link HirExpr.SliceOp} directly when its operands are linear array/slice
     * slots OR direct inline {@code sliceLen}/{@code slice} mismatch/equals pairs (eliminating
     * {@code $Slice} allocation even on GC arrays!).
     */
    public static boolean tryEmitLinearOrScalarizedSliceOp(
            WasmFuncEmitter fe, HirExpr.SliceOp op, WasmSliceOpsGen sliceOps) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmArrayOpsGen arrOps = fe.linker().arrays();

        // 1. Direct scalarized slice.mismatch(slice) / slice.equals(slice) for inline
        // OF_LEN/OF_RANGE/OF_ARRAY or linear slots (both linear-linear, linear-GC, and GC-GC!).
        if ((op.kind() == LoweringTargets.SliceOpKind.MISMATCH
                        || op.kind() == LoweringTargets.SliceOpKind.EQUALS)
                && isScalarizableSliceSource(ctx, op.receiver())
                && isScalarizableSliceSource(ctx, op.args().get(0))
                && org.babblelang.opt.hir.HirLinearEscapePass.isSupportedPrimitive(op.elemKind())) {
            emitScalarizedSliceCompare(
                    fe, op, op.kind() == LoweringTargets.SliceOpKind.EQUALS, arrOps);
            return true;
        }

        // 2. Direct ops on a scalarized linear slice slot (def view = linArr.slice*(...)) or
        // inline linArr.slice*(...).op(...), OR GC slice.copyTo(linearDst, ...).
        boolean recvLin = WasmLinearArrayEmitter.isLinearExpr(ctx, op.receiver());
        boolean copyDstLin =
                op.kind() == LoweringTargets.SliceOpKind.COPY_TO
                        && !op.args().isEmpty()
                        && WasmLinearArrayEmitter.isLinearExpr(ctx, op.args().get(0));
        boolean inlineRecvSlice =
                !recvLin
                        && op.receiver() instanceof HirExpr.SliceOp inner
                        && isSliceCreationKind(inner.kind())
                        && WasmLinearArrayEmitter.isLinearExpr(ctx, inner.receiver());
        if (!recvLin && !inlineRecvSlice) {
            if (copyDstLin) {
                LinearArraySlot copyDstSlot =
                        WasmLinearArrayEmitter.materializeSlot(fe, op.args().get(0));
                emitGcSliceCopyToLinear(fe, op, copyDstSlot, arrOps);
                return true;
            }
            return false;
        }
        // Only handle slice consumer ops here (creation ops are emitted via emitLinearSliceDef).
        if (isSliceCreationKind(op.kind())) {
            return false;
        }

        WasmCodeBuilder c = ctx.code;
        WasmProgramLinker linker = fe.linker();
        WasmTypeSystem ts = linker.types();
        int mem = linker.linearMem().localMemoryIndex();
        int line = op.meta().line();

        LinearArraySlot slot;
        if (recvLin) {
            slot = WasmLinearArrayEmitter.materializeSlot(fe, op.receiver());
        } else {
            HirExpr.SliceOp inner = (HirExpr.SliceOp) op.receiver();
            LinearArraySlot base = WasmLinearArrayEmitter.materializeSlot(fe, inner.receiver());
            int p = ctx.newLocal("$lslPtr", WasmValType.I32);
            int l = ctx.newLocal("$lslLen", WasmValType.I32);
            emitSlicePtrLen(fe, base, inner, p, l, inner.meta().line());
            slot = new LinearArraySlot(-1, p, l, base.elemKind(), base.elemShift(), false);
        }

        PrimitiveKind ek = slot.elemKind();
        int shift = slot.elemShift();

        switch (op.kind()) {
            case SIZE -> {
                c.localGet(slot.lenLocal());
                ctx.stackKind = PrimitiveKind.INT;
                return true;
            }
            case GET -> {
                int idx = ctx.newLocal("$lsIdx", WasmValType.I32);
                fe.emitAs(op.args().get(0), PrimitiveKind.INT);
                c.localSet(idx);
                c.localGet(idx).localGet(slot.lenLocal()).i32Const(line).call(arrOps.fnCheckBounds);
                WasmLinearArrayEmitter.emitAddrPublic(c, slot, idx, shift);
                WasmLinearArrayEmitter.emitLoadElemPublic(c, ek, mem);
                ctx.stackKind = ek;
                return true;
            }
            case SET -> {
                int idx = ctx.newLocal("$lsIdx", WasmValType.I32);
                int val = ctx.newLocal("$lsVal", ts.valTypeFor(ek));
                fe.emitAs(op.args().get(0), PrimitiveKind.INT);
                c.localSet(idx);
                fe.emitAs(op.args().get(1), ek);
                c.localSet(val);
                c.localGet(idx).localGet(slot.lenLocal()).i32Const(line).call(arrOps.fnCheckBounds);
                WasmLinearArrayEmitter.emitAddrPublic(c, slot, idx, shift);
                c.localGet(val);
                WasmLinearArrayEmitter.emitStoreElemPublic(c, ek, mem);
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case GET_U8,
                    GET_I16_LE,
                    GET_I16_BE,
                    GET_U16_LE,
                    GET_U16_BE,
                    GET_I32_LE,
                    GET_I32_BE,
                    GET_I64_LE,
                    GET_I64_BE,
                    GET_F32_LE,
                    GET_F32_BE,
                    GET_F64_LE,
                    GET_F64_BE -> {
                LoweringTargets.ArrayOpKind ak =
                        LoweringTargets.ArrayOpKind.valueOf(op.kind().name());
                HirExpr.ArrayOp synthetic =
                        new HirExpr.ArrayOp(
                                ak,
                                op.receiver(),
                                "",
                                ek,
                                null,
                                null,
                                null,
                                op.args(),
                                false,
                                op.meta());
                WasmLinearArrayEmitter.emitByteBinaryReadPublic(fe, synthetic, slot, mem);
                return true;
            }
            case SET_I16_LE,
                    SET_I16_BE,
                    SET_I32_LE,
                    SET_I32_BE,
                    SET_I64_LE,
                    SET_I64_BE,
                    SET_F32_LE,
                    SET_F32_BE,
                    SET_F64_LE,
                    SET_F64_BE -> {
                LoweringTargets.ArrayOpKind ak =
                        LoweringTargets.ArrayOpKind.valueOf(op.kind().name());
                HirExpr.ArrayOp synthetic =
                        new HirExpr.ArrayOp(
                                ak,
                                op.receiver(),
                                "",
                                ek,
                                null,
                                null,
                                null,
                                op.args(),
                                false,
                                op.meta());
                WasmLinearArrayEmitter.emitByteBinaryWritePublic(fe, synthetic, slot, mem);
                return true;
            }
            case FILL_ALL -> {
                int val = ctx.newLocal("$lsVal", ts.valTypeFor(ek));
                int zero = ctx.newLocal("$lsZero", WasmValType.I32);
                fe.emitAs(op.args().get(0), ek);
                c.localSet(val);
                c.i32Const(0).localSet(zero);
                WasmLinearArrayEmitter.emitFillLoopPublic(
                        ctx, c, slot, zero, slot.lenLocal(), val, mem);
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case FILL_RANGE -> {
                int val = ctx.newLocal("$lsVal", ts.valTypeFor(ek));
                int start = ctx.newLocal("$lsS", WasmValType.I32);
                int end = ctx.newLocal("$lsE", WasmValType.I32);
                int len = ctx.newLocal("$lsL", WasmValType.I32);
                fe.emitAs(op.args().get(0), ek);
                c.localSet(val);
                fe.emitAs(op.args().get(1), PrimitiveKind.INT);
                c.localSet(start);
                fe.emitAs(op.args().get(2), PrimitiveKind.INT);
                c.localSet(end);
                emitCheckSliceRange(linker, c, start, end, slot.lenLocal(), line);
                c.localGet(end).localGet(start).op(SimpleOp.I32_SUB).localSet(len);
                WasmLinearArrayEmitter.emitFillLoopPublic(ctx, c, slot, start, len, val, mem);
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case COPY_TO -> {
                LinearArraySlot dstSlot =
                        WasmLinearArrayEmitter.isLinearExpr(ctx, op.args().get(0))
                                ? WasmLinearArrayEmitter.materializeSlot(fe, op.args().get(0))
                                : null;
                HirExpr.ArrayOp synthetic =
                        new HirExpr.ArrayOp(
                                LoweringTargets.ArrayOpKind.COPY_TO,
                                op.receiver(),
                                "",
                                ek,
                                null,
                                null,
                                null,
                                op.args(),
                                false,
                                op.meta());
                WasmLinearArrayEmitter.emitCopyToPublic(fe, synthetic, slot, dstSlot, arrOps);
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    private static void emitGcSliceCopyToLinear(
            WasmFuncEmitter fe,
            HirExpr.SliceOp op,
            LinearArraySlot dstSlot,
            WasmArrayOpsGen arrOps) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        WasmProgramLinker linker = fe.linker();
        WasmTypeSystem ts = linker.types();
        WasmLinearMemoryGen lin = linker.linearMem();
        int mem = lin.localMemoryIndex();
        int line = op.meta().line();
        PrimitiveKind ek = dstSlot.elemKind();
        int shift = dstSlot.elemShift();
        int wt = arrOps.wrapperTypeFor(ek);
        int bt = arrOps.backingArrTypeFor(ek);

        int sl = ctx.newLocal("$gscSl", WasmValType.ref(ts.sliceType));
        int srcArr = ctx.newLocal("$gscArr", WasmValType.ref(bt));
        int slOff = ctx.newLocal("$gscSlOff", WasmValType.I32);
        int slLen = ctx.newLocal("$gscSlLen", WasmValType.I32);
        int dstOff = ctx.newLocal("$gscDOff", WasmValType.I32);
        int srcOff = ctx.newLocal("$gscSOff", WasmValType.I32);
        int len = ctx.newLocal("$gscLen", WasmValType.I32);

        fe.emitBoxed(op.receiver());
        c.refCast(ts.sliceType).localSet(sl);
        c.localGet(sl)
                .structGet(ts.sliceType, WasmSliceOpsGen.SLICE_BACKING_FIELD)
                .refCast(wt)
                .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                .refAsNonNull()
                .localSet(srcArr);
        c.localGet(sl).structGet(ts.sliceType, WasmSliceOpsGen.SLICE_OFFSET_FIELD).localSet(slOff);
        c.localGet(sl).structGet(ts.sliceType, WasmSliceOpsGen.SLICE_LENGTH_FIELD).localSet(slLen);

        // SliceOp COPY_TO args: [dst, dstOff, srcOff, len] (len may be omitted -> slLen - srcOff)
        fe.emitAs(op.args().get(1), PrimitiveKind.INT);
        c.localSet(dstOff);
        if (op.args().size() >= 3) {
            fe.emitAs(op.args().get(2), PrimitiveKind.INT);
            c.localSet(srcOff);
        } else {
            c.i32Const(0).localSet(srcOff);
        }
        if (op.args().size() >= 4) {
            fe.emitAs(op.args().get(3), PrimitiveKind.INT);
            c.localSet(len);
            // Negative len sentinel (-1) means slLen - srcOff (matches slice_copy_to convention)
            c.localGet(len)
                    .i32Const(0)
                    .op(SimpleOp.I32_LT_S)
                    .if_()
                    .localGet(slLen)
                    .localGet(srcOff)
                    .op(SimpleOp.I32_SUB)
                    .localSet(len)
                    .end();
        } else {
            c.localGet(slLen).localGet(srcOff).op(SimpleOp.I32_SUB).localSet(len);
        }

        // Bounds check: srcOff < 0 || dstOff < 0 || len < 0 || srcOff > slLen - len || dstOff >
        // dstLen - len
        c.localGet(srcOff)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .localGet(dstOff)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .op(SimpleOp.I32_OR)
                .localGet(len)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .op(SimpleOp.I32_OR)
                .localGet(srcOff)
                .localGet(slLen)
                .localGet(len)
                .op(SimpleOp.I32_SUB)
                .op(SimpleOp.I32_GT_S)
                .op(SimpleOp.I32_OR)
                .localGet(dstOff)
                .localGet(dstSlot.lenLocal())
                .localGet(len)
                .op(SimpleOp.I32_SUB)
                .op(SimpleOp.I32_GT_S)
                .op(SimpleOp.I32_OR)
                .if_();
        linker.runtime().emitStringLit(c, "Slice copyTo range out of bounds");
        c.i32Const(line).call(linker.runtime().fnThrowMsg).unreachable().end();

        c.localGet(len).i32Const(0).op(SimpleOp.I32_GT_S).if_();
        if (ek == PrimitiveKind.BYTE) {
            int fCopy = lin.ensureBytesCopyToMem();
            c.localGet(srcArr)
                    .localGet(slOff)
                    .localGet(srcOff)
                    .op(SimpleOp.I32_ADD)
                    .localGet(dstSlot.ptrLocal())
                    .localGet(dstOff)
                    .op(SimpleOp.I32_ADD)
                    .localGet(len)
                    .call(fCopy);
        } else {
            int i = ctx.newLocal("$gscI", WasmValType.I32);
            c.i32Const(0).localSet(i);
            c.block().loop();
            c.localGet(i).localGet(len).op(SimpleOp.I32_GE_S).brIf(1);
            c.localGet(dstSlot.ptrLocal()).localGet(dstOff).localGet(i).op(SimpleOp.I32_ADD);
            if (shift > 0) c.i32Const(shift).op(SimpleOp.I32_SHL);
            c.op(SimpleOp.I32_ADD);
            c.localGet(srcArr)
                    .localGet(slOff)
                    .localGet(srcOff)
                    .op(SimpleOp.I32_ADD)
                    .localGet(i)
                    .op(SimpleOp.I32_ADD);
            WasmLinearArrayEmitter.emitGcArrayGetPublic(c, ek, bt);
            WasmLinearArrayEmitter.emitStoreElemPublic(c, ek, mem);
            c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
            c.end().end();
        }
        c.end();
        c.refNull(ts.anyType);
        ctx.stackKind = PrimitiveKind.NONE;
    }

    public static boolean isSliceCreationKind(LoweringTargets.SliceOpKind k) {
        return k == LoweringTargets.SliceOpKind.OF_ARRAY
                || k == LoweringTargets.SliceOpKind.OF_RANGE
                || k == LoweringTargets.SliceOpKind.OF_LEN
                || k == LoweringTargets.SliceOpKind.SUB_RANGE
                || k == LoweringTargets.SliceOpKind.SUB_LEN;
    }

    public static boolean isSupportedLinearSliceConsumerKind(LoweringTargets.SliceOpKind k) {
        return switch (k) {
            case SIZE,
                    GET,
                    SET,
                    FILL_ALL,
                    FILL_RANGE,
                    COPY_TO,
                    EQUALS,
                    MISMATCH,
                    GET_U8,
                    GET_I16_LE,
                    GET_I16_BE,
                    GET_U16_LE,
                    GET_U16_BE,
                    GET_I32_LE,
                    GET_I32_BE,
                    GET_I64_LE,
                    GET_I64_BE,
                    GET_F32_LE,
                    GET_F32_BE,
                    GET_F64_LE,
                    GET_F64_BE,
                    SET_I16_LE,
                    SET_I16_BE,
                    SET_I32_LE,
                    SET_I32_BE,
                    SET_I64_LE,
                    SET_I64_BE,
                    SET_F32_LE,
                    SET_F32_BE,
                    SET_F64_LE,
                    SET_F64_BE ->
                    true;
            default -> false;
        };
    }

    private static boolean isScalarizableSliceSource(WasmFuncEmitter.EmitCtx ctx, HirExpr expr) {
        if (WasmLinearArrayEmitter.isLinearExpr(ctx, expr)) {
            return true;
        }
        if (expr instanceof HirExpr.SliceOp so) {
            return so.kind() == LoweringTargets.SliceOpKind.OF_LEN
                    || so.kind() == LoweringTargets.SliceOpKind.OF_RANGE
                    || so.kind() == LoweringTargets.SliceOpKind.OF_ARRAY;
        }
        return false;
    }

    private record EvalSlice(boolean isLinear, int linPtr, int gcArr, int gcOff, int lenLocal) {}

    private static EvalSlice evalSliceSource(
            WasmFuncEmitter fe, HirExpr expr, PrimitiveKind ek, WasmArrayOpsGen arrOps) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        WasmProgramLinker linker = fe.linker();
        if (WasmLinearArrayEmitter.isLinearExpr(ctx, expr)) {
            LinearArraySlot directSlot = WasmLinearArrayEmitter.materializeSlot(fe, expr);
            return new EvalSlice(true, directSlot.ptrLocal(), -1, -1, directSlot.lenLocal());
        }
        HirExpr.SliceOp so = (HirExpr.SliceOp) expr;
        int line = so.meta().line();
        if (WasmLinearArrayEmitter.isLinearExpr(ctx, so.receiver())) {
            LinearArraySlot baseLin = WasmLinearArrayEmitter.materializeSlot(fe, so.receiver());
            int p = ctx.newLocal("$scPtr", WasmValType.I32);
            int l = ctx.newLocal("$scLen", WasmValType.I32);
            emitSlicePtrLen(fe, baseLin, so, p, l, line);
            return new EvalSlice(true, p, -1, -1, l);
        }
        int wt = arrOps.wrapperTypeFor(ek);
        int bt = arrOps.backingArrTypeFor(ek);
        int arrLocal = ctx.newLocal("$scGcArr", WasmValType.ref(bt));
        int boundLocal = ctx.newLocal("$scGcBound", WasmValType.I32);
        int offLocal = ctx.newLocal("$scGcOff", WasmValType.I32);
        int lenLocal = ctx.newLocal("$scGcLen", WasmValType.I32);

        fe.emitBoxed(so.receiver());
        c.refCast(wt)
                .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                .refAsNonNull()
                .localTee(arrLocal)
                .arrayLen()
                .localSet(boundLocal);
        switch (so.kind()) {
            case OF_ARRAY -> {
                c.i32Const(0).localSet(offLocal);
                c.localGet(boundLocal).localSet(lenLocal);
            }
            case OF_LEN -> {
                fe.emitAs(so.args().get(0), PrimitiveKind.INT);
                c.localSet(offLocal);
                fe.emitAs(so.args().get(1), PrimitiveKind.INT);
                c.localSet(lenLocal);
                emitCheckSliceLen(linker, c, offLocal, lenLocal, boundLocal, line);
            }
            case OF_RANGE -> {
                int endLocal = ctx.newLocal("$scGcEnd", WasmValType.I32);
                fe.emitAs(so.args().get(0), PrimitiveKind.INT);
                c.localSet(offLocal);
                fe.emitAs(so.args().get(1), PrimitiveKind.INT);
                c.localSet(endLocal);
                emitCheckSliceRange(linker, c, offLocal, endLocal, boundLocal, line);
                c.localGet(endLocal).localGet(offLocal).op(SimpleOp.I32_SUB).localSet(lenLocal);
            }
            default -> throw new IllegalStateException("Unexpected slice kind: " + so.kind());
        }
        return new EvalSlice(false, -1, arrLocal, offLocal, lenLocal);
    }

    private static void emitScalarizedSliceCompare(
            WasmFuncEmitter fe, HirExpr.SliceOp op, boolean isEquals, WasmArrayOpsGen arrOps) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        WasmProgramLinker linker = fe.linker();
        PrimitiveKind ek = op.elemKind();
        int shift = WasmLinearArrayEmitter.elemShiftPublic(ek);
        int bt = arrOps.backingArrTypeFor(ek);

        EvalSlice a = evalSliceSource(fe, op.receiver(), ek, arrOps);
        EvalSlice b = evalSliceSource(fe, op.args().get(0), ek, arrOps);

        if (a.isLinear() && b.isLinear()) {
            int mem = linker.linearMem().localMemoryIndex();
            if (isEquals) {
                if (ek == PrimitiveKind.BYTE) {
                    int fEq = linker.linearByteKernels().ensureBytesEquals();
                    c.localGet(a.linPtr())
                            .localGet(a.lenLocal())
                            .localGet(b.linPtr())
                            .localGet(b.lenLocal())
                            .call(fEq);
                } else {
                    emitLinLinEquals(
                            ctx,
                            linker,
                            c,
                            a.linPtr(),
                            a.lenLocal(),
                            b.linPtr(),
                            b.lenLocal(),
                            ek,
                            shift,
                            mem);
                }
                ctx.stackKind = PrimitiveKind.BOOL;
            } else {
                emitLinLinMismatch(
                        ctx,
                        linker,
                        c,
                        a.linPtr(),
                        a.lenLocal(),
                        b.linPtr(),
                        b.lenLocal(),
                        ek,
                        shift,
                        mem);
                ctx.stackKind = PrimitiveKind.INT;
            }
            return;
        }

        if (a.isLinear() || b.isLinear()) {
            int mem = linker.linearMem().localMemoryIndex();
            EvalSlice linS = a.isLinear() ? a : b;
            EvalSlice gcS = a.isLinear() ? b : a;
            if (isEquals) {
                c.localGet(linS.lenLocal())
                        .localGet(gcS.lenLocal())
                        .op(SimpleOp.I32_NE)
                        .if_(WasmValType.I32)
                        .i32Const(0)
                        .else_();
                if (ek == PrimitiveKind.BYTE) {
                    int fMis = linker.linearByteKernels().ensureBytesMismatchMixed();
                    c.localGet(linS.linPtr())
                            .localGet(gcS.gcArr())
                            .localGet(gcS.gcOff())
                            .localGet(gcS.lenLocal())
                            .call(fMis)
                            .i32Const(0)
                            .op(SimpleOp.I32_LT_S);
                } else {
                    emitLinGcMismatchIdx(
                            ctx,
                            linker,
                            c,
                            linS.linPtr(),
                            gcS.gcArr(),
                            gcS.gcOff(),
                            gcS.lenLocal(),
                            ek,
                            shift,
                            bt,
                            mem);
                    c.i32Const(0).op(SimpleOp.I32_LT_S);
                }
                c.end();
                ctx.stackKind = PrimitiveKind.BOOL;
            } else {
                emitLinGcMismatchFull(
                        ctx,
                        linker,
                        c,
                        linS.linPtr(),
                        linS.lenLocal(),
                        gcS.gcArr(),
                        gcS.gcOff(),
                        gcS.lenLocal(),
                        ek,
                        shift,
                        bt,
                        mem);
                ctx.stackKind = PrimitiveKind.INT;
            }
            return;
        }

        // Both GC: allocation-free direct comparison (eliminates 2 $Slice structs!)
        int minLen = ctx.newLocal("$scMin", WasmValType.I32);
        int i = ctx.newLocal("$scI", WasmValType.I32);
        int aIdx = ctx.newLocal("$scAI", WasmValType.I32);
        int bIdx = ctx.newLocal("$scBI", WasmValType.I32);
        int res = ctx.newLocal("$scRes", WasmValType.I32);

        if (isEquals) {
            c.localGet(a.lenLocal())
                    .localGet(b.lenLocal())
                    .op(SimpleOp.I32_NE)
                    .if_(WasmValType.I32)
                    .i32Const(0)
                    .else_();
            c.i32Const(1).localSet(res);
            c.i32Const(0).localSet(i);
            c.block().block().loop();
            c.localGet(i).localGet(a.lenLocal()).op(SimpleOp.I32_GE_S).brIf(1);
            c.localGet(a.gcOff()).localGet(i).op(SimpleOp.I32_ADD).localSet(aIdx);
            c.localGet(b.gcOff()).localGet(i).op(SimpleOp.I32_ADD).localSet(bIdx);
            arrOps.emitUnboxedElemNotEqualAt(c, ek, bt, a.gcArr(), aIdx, b.gcArr(), bIdx);
            c.if_().i32Const(0).localSet(res).br(3).end();
            c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
            c.end().end().end();
            c.localGet(res).end();
            ctx.stackKind = PrimitiveKind.BOOL;
        } else {
            c.i32Const(-1).localSet(res);
            c.localGet(a.lenLocal())
                    .localGet(b.lenLocal())
                    .localGet(a.lenLocal())
                    .localGet(b.lenLocal())
                    .op(SimpleOp.I32_LT_S)
                    .select()
                    .localSet(minLen);
            c.i32Const(0).localSet(i);
            c.block().block().loop();
            c.localGet(i).localGet(minLen).op(SimpleOp.I32_GE_S).brIf(1);
            c.localGet(a.gcOff()).localGet(i).op(SimpleOp.I32_ADD).localSet(aIdx);
            c.localGet(b.gcOff()).localGet(i).op(SimpleOp.I32_ADD).localSet(bIdx);
            arrOps.emitUnboxedElemNotEqualAt(c, ek, bt, a.gcArr(), aIdx, b.gcArr(), bIdx);
            c.if_().localGet(i).localSet(res).br(3).end();
            c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
            c.end().end();
            c.localGet(a.lenLocal())
                    .localGet(b.lenLocal())
                    .op(SimpleOp.I32_NE)
                    .if_()
                    .localGet(minLen)
                    .localSet(res)
                    .end();
            c.end();
            c.localGet(res);
            ctx.stackKind = PrimitiveKind.INT;
        }
    }

    private static void emitSlicePtrLen(
            WasmFuncEmitter fe,
            LinearArraySlot base,
            HirExpr.SliceOp so,
            int dstPtr,
            int dstLen,
            int line) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        WasmProgramLinker linker = fe.linker();
        int shift = base.elemShift();
        switch (so.kind()) {
            case OF_ARRAY -> {
                c.localGet(base.ptrLocal()).localSet(dstPtr);
                c.localGet(base.lenLocal()).localSet(dstLen);
            }
            case OF_LEN, SUB_LEN -> {
                int off = ctx.newLocal("$slOff", WasmValType.I32);
                int len = ctx.newLocal("$slLen", WasmValType.I32);
                fe.emitAs(so.args().get(0), PrimitiveKind.INT);
                c.localSet(off);
                fe.emitAs(so.args().get(1), PrimitiveKind.INT);
                c.localSet(len);
                emitCheckSliceLen(linker, c, off, len, base.lenLocal(), line);
                c.localGet(base.ptrLocal()).localGet(off);
                if (shift > 0) c.i32Const(shift).op(SimpleOp.I32_SHL);
                c.op(SimpleOp.I32_ADD).localSet(dstPtr);
                c.localGet(len).localSet(dstLen);
            }
            case OF_RANGE, SUB_RANGE -> {
                int start = ctx.newLocal("$slS", WasmValType.I32);
                int end = ctx.newLocal("$slE", WasmValType.I32);
                fe.emitAs(so.args().get(0), PrimitiveKind.INT);
                c.localSet(start);
                fe.emitAs(so.args().get(1), PrimitiveKind.INT);
                c.localSet(end);
                emitCheckSliceRange(linker, c, start, end, base.lenLocal(), line);
                c.localGet(base.ptrLocal()).localGet(start);
                if (shift > 0) c.i32Const(shift).op(SimpleOp.I32_SHL);
                c.op(SimpleOp.I32_ADD).localSet(dstPtr);
                c.localGet(end).localGet(start).op(SimpleOp.I32_SUB).localSet(dstLen);
            }
            default -> throw new IllegalStateException("Unexpected slice def kind: " + so.kind());
        }
    }

    private static void emitCheckSliceLen(
            WasmProgramLinker linker, WasmCodeBuilder c, int off, int len, int bound, int line) {
        c.localGet(off)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .localGet(len)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .op(SimpleOp.I32_OR)
                .localGet(off)
                .localGet(bound)
                .localGet(len)
                .op(SimpleOp.I32_SUB)
                .op(SimpleOp.I32_GT_S)
                .op(SimpleOp.I32_OR)
                .if_();
        linker.runtime().emitStringLit(c, "Slice range out of bounds");
        c.i32Const(line).call(linker.runtime().fnThrowMsg).unreachable().end();
    }

    private static void emitCheckSliceRange(
            WasmProgramLinker linker, WasmCodeBuilder c, int start, int end, int bound, int line) {
        c.localGet(start)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .localGet(end)
                .localGet(start)
                .op(SimpleOp.I32_LT_S)
                .op(SimpleOp.I32_OR)
                .localGet(end)
                .localGet(bound)
                .op(SimpleOp.I32_GT_S)
                .op(SimpleOp.I32_OR)
                .if_();
        linker.runtime().emitStringLit(c, "Slice range out of bounds");
        c.i32Const(line).call(linker.runtime().fnThrowMsg).unreachable().end();
    }

    private static void emitLinLinEquals(
            WasmFuncEmitter.EmitCtx ctx,
            WasmProgramLinker linker,
            WasmCodeBuilder c,
            int aPtr,
            int aLen,
            int bPtr,
            int bLen,
            PrimitiveKind ek,
            int shift,
            int mem) {
        c.localGet(aLen)
                .localGet(bLen)
                .op(SimpleOp.I32_NE)
                .if_(WasmValType.I32)
                .i32Const(0)
                .else_();
        emitLinLinMismatchIdx(ctx, linker, c, aPtr, bPtr, aLen, ek, shift, mem);
        c.i32Const(0).op(SimpleOp.I32_LT_S).end();
    }

    private static void emitLinLinMismatch(
            WasmFuncEmitter.EmitCtx ctx,
            WasmProgramLinker linker,
            WasmCodeBuilder c,
            int aPtr,
            int aLen,
            int bPtr,
            int bLen,
            PrimitiveKind ek,
            int shift,
            int mem) {
        int minLen = ctx.newLocal("$lmMin", WasmValType.I32);
        int idx = ctx.newLocal("$lmIdx", WasmValType.I32);
        c.localGet(aLen)
                .localGet(bLen)
                .localGet(aLen)
                .localGet(bLen)
                .op(SimpleOp.I32_LT_S)
                .select()
                .localSet(minLen);
        if (ek == PrimitiveKind.BYTE) {
            int fMis = linker.linearByteKernels().ensureBytesMismatch();
            c.localGet(aPtr).localGet(bPtr).localGet(minLen).call(fMis).localSet(idx);
        } else {
            emitLinLinMismatchIdx(ctx, linker, c, aPtr, bPtr, minLen, ek, shift, mem);
            c.localSet(idx);
        }
        c.localGet(idx)
                .i32Const(0)
                .op(SimpleOp.I32_GE_S)
                .if_(WasmValType.I32)
                .localGet(idx)
                .else_()
                .localGet(aLen)
                .localGet(bLen)
                .op(SimpleOp.I32_NE)
                .if_(WasmValType.I32)
                .localGet(minLen)
                .else_()
                .i32Const(-1)
                .end()
                .end();
    }

    private static void emitLinLinMismatchIdx(
            WasmFuncEmitter.EmitCtx ctx,
            WasmProgramLinker linker,
            WasmCodeBuilder c,
            int aPtr,
            int bPtr,
            int countLocal,
            PrimitiveKind ek,
            int shift,
            int mem) {
        int i = ctx.newLocal("$lmI", WasmValType.I32);
        int off = ctx.newLocal("$lmOff", WasmValType.I32);
        int res = ctx.newLocal("$lmRes", WasmValType.I32);
        c.i32Const(-1).localSet(res);
        c.localGet(aPtr).localGet(bPtr).op(SimpleOp.I32_NE).if_();
        c.i32Const(0).localSet(i);
        c.block().block().loop();
        c.localGet(i).localGet(countLocal).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(i);
        if (shift > 0) c.i32Const(shift).op(SimpleOp.I32_SHL);
        c.localSet(off);
        c.localGet(aPtr).localGet(off).op(SimpleOp.I32_ADD);
        WasmLinearArrayEmitter.emitLoadElemPublic(c, ek, mem);
        if (ek == PrimitiveKind.FLOAT) c.op(SimpleOp.F64_PROMOTE_F32);
        c.localGet(bPtr).localGet(off).op(SimpleOp.I32_ADD);
        WasmLinearArrayEmitter.emitLoadElemPublic(c, ek, mem);
        if (ek == PrimitiveKind.FLOAT) c.op(SimpleOp.F64_PROMOTE_F32);
        emitElemNotEqualOnStack(linker, c, ek);
        c.if_().localGet(i).localSet(res).br(3).end();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end().end();
        c.end();
        c.localGet(res);
    }

    private static void emitLinGcMismatchFull(
            WasmFuncEmitter.EmitCtx ctx,
            WasmProgramLinker linker,
            WasmCodeBuilder c,
            int linPtr,
            int linLen,
            int gcArr,
            int gcOff,
            int gcLen,
            PrimitiveKind ek,
            int shift,
            int bt,
            int mem) {
        int minLen = ctx.newLocal("$lgMin", WasmValType.I32);
        int idx = ctx.newLocal("$lgIdx", WasmValType.I32);
        c.localGet(linLen)
                .localGet(gcLen)
                .localGet(linLen)
                .localGet(gcLen)
                .op(SimpleOp.I32_LT_S)
                .select()
                .localSet(minLen);
        if (ek == PrimitiveKind.BYTE) {
            int fMis = linker.linearByteKernels().ensureBytesMismatchMixed();
            c.localGet(linPtr)
                    .localGet(gcArr)
                    .localGet(gcOff)
                    .localGet(minLen)
                    .call(fMis)
                    .localSet(idx);
        } else {
            emitLinGcMismatchIdx(ctx, linker, c, linPtr, gcArr, gcOff, minLen, ek, shift, bt, mem);
            c.localSet(idx);
        }
        c.localGet(idx)
                .i32Const(0)
                .op(SimpleOp.I32_GE_S)
                .if_(WasmValType.I32)
                .localGet(idx)
                .else_()
                .localGet(linLen)
                .localGet(gcLen)
                .op(SimpleOp.I32_NE)
                .if_(WasmValType.I32)
                .localGet(minLen)
                .else_()
                .i32Const(-1)
                .end()
                .end();
    }

    private static void emitLinGcMismatchIdx(
            WasmFuncEmitter.EmitCtx ctx,
            WasmProgramLinker linker,
            WasmCodeBuilder c,
            int linPtr,
            int gcArr,
            int gcOff,
            int countLocal,
            PrimitiveKind ek,
            int shift,
            int bt,
            int mem) {
        int i = ctx.newLocal("$lgI", WasmValType.I32);
        int res = ctx.newLocal("$lgRes", WasmValType.I32);
        c.i32Const(-1).localSet(res);
        c.i32Const(0).localSet(i);
        c.block().block().loop();
        c.localGet(i).localGet(countLocal).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(linPtr).localGet(i);
        if (shift > 0) c.i32Const(shift).op(SimpleOp.I32_SHL);
        c.op(SimpleOp.I32_ADD);
        WasmLinearArrayEmitter.emitLoadElemPublic(c, ek, mem);
        if (ek == PrimitiveKind.FLOAT) c.op(SimpleOp.F64_PROMOTE_F32);
        c.localGet(gcArr).localGet(gcOff).localGet(i).op(SimpleOp.I32_ADD);
        WasmLinearArrayEmitter.emitGcArrayGetPublic(c, ek, bt);
        if (ek == PrimitiveKind.FLOAT) c.op(SimpleOp.F64_PROMOTE_F32);
        emitElemNotEqualOnStack(linker, c, ek);
        c.if_().localGet(i).localSet(res).br(3).end();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end().end();
        c.localGet(res);
    }

    private static void emitElemNotEqualOnStack(
            WasmProgramLinker linker, WasmCodeBuilder c, PrimitiveKind ek) {
        switch (ek) {
            case BYTE, SHORT, INT, BOOL, CHAR -> c.op(SimpleOp.I32_NE);
            case LONG -> c.op(SimpleOp.I64_NE);
            case FLOAT, DOUBLE -> c.call(linker.runtime().fnF64Compare);
            default -> throw new IllegalStateException("Unsupported linear elem kind: " + ek);
        }
    }
}
