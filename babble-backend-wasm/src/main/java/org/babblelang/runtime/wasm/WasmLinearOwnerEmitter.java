package org.babblelang.runtime.wasm;

import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmFuncEmitter;
import org.babblelang.backend.wasm.WasmInstr.SimpleOp;
import org.babblelang.backend.wasm.WasmLinearOwnerSpecializer;
import org.babblelang.backend.wasm.WasmLinearOwnerSpecializer.LinearFieldSpec;
import org.babblelang.backend.wasm.WasmLinearOwnerSpecializer.OwnerClassSpec;
import org.babblelang.backend.wasm.WasmObjectSystem;
import org.babblelang.backend.wasm.WasmProgramLinker;
import org.babblelang.backend.wasm.WasmValType;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFieldTarget;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.runtime.wasm.WasmLinearArrayEmitter.LinearArraySlot;

/**
 * {@code BIP089-D12} / {@code BIP089-I8}: Emits linear-memory heap allocation, in-place {@code
 * lin_heap_realloc} for {@code copyOf}, GC materialization for value-position {@code copyOf}, and
 * deterministic {@code $drop__lin} cleanup for non-escaping local owner objects.
 */
public final class WasmLinearOwnerEmitter {
    private WasmLinearOwnerEmitter() {}

    /** Intercepts {@link HirExpr.FieldSet} targeting a linear field on an active owner. */
    public static boolean tryEmitLinearFieldAssign(
            WasmFuncEmitter fe,
            WasmObjectSystem.ClassInfo ci,
            HirExpr.FieldSet a,
            HirFieldTarget.ThisField tf) {
        var spec =
                org.babblelang.backend.wasm.WasmLinearSpecializer.resolveLinearOwnerExpr(
                        fe.ctx(), a.receiver());
        if (spec == null || spec.ci() != ci) {
            return false;
        }
        var lf = spec.linearField(tf.memberIndex());
        if (lf == null) {
            return false;
        }
        if (a.value() instanceof HirExpr.Intrinsic in) {
            if (in.op() instanceof HirIntrinsic.ArrayCreate) {
                emitLinearFieldAlloc(fe, a.receiver(), spec, lf, in, false);
                return true;
            }
            if (in.op() instanceof HirIntrinsic.ArrayOp ao
                    && ao.kind()
                            == org.babblelang.analysis.model.LoweringTargets.ArrayOpKind.COPY_OF) {
                emitLinearFieldRealloc(fe, a.receiver(), spec, lf, in);
                return true;
            }
        }
        return false;
    }

    /**
     * Emits {@code this.f = array of T (n)} for linear field {@code lf}: allocates new buffer first
     * (preserving OOM safety), frees any previous non-zero buffer, zero-fills, and stores {@code
     * (ptr, len)} into staged locals or struct fields.
     */
    public static void emitLinearFieldAlloc(
            WasmFuncEmitter fe,
            HirExpr recvExpr,
            OwnerClassSpec ownerSpec,
            LinearFieldSpec lf,
            HirExpr.Intrinsic ac,
            boolean isInit) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        WasmProgramLinker linker = fe.linker();
        WasmLinearMemoryGen lin = linker.linearMem();
        WasmArrayOpsGen arrOps = linker.arrays();
        int mem = lin.localMemoryIndex();
        int line = ac.meta().line();
        int shift = lf.elemShift();
        WasmObjectSystem.ClassInfo ci = ownerSpec.ci();

        int recvLocal = emitOwnerRecvLocal(fe, recvExpr, ownerSpec);
        int lenLocal = ctx.newLocal("$lfNewLen", WasmValType.I32);
        int bytesLocal = ctx.newLocal("$lfNewBytes", WasmValType.I32);
        int newPtrLocal = ctx.newLocal("$lfNewPtr", WasmValType.I32);

        fe.emitAs(ac.args().get(0), PrimitiveKind.INT);
        c.i32Const(line).call(arrOps.fnCheckNegSize).localSet(lenLocal);

        emitComputeByteLen(linker, c, lenLocal, bytesLocal, shift, line);

        // Allocate new block FIRST (if len == 0, ptr = 0 without touching the heap).
        c.localGet(bytesLocal).i32Const(0).op(SimpleOp.I32_GT_S).if_(WasmValType.I32);
        c.localGet(bytesLocal).call(lin.ensureHeapAlloc());
        c.else_().i32Const(0).end().localSet(newPtrLocal);

        // Zero-fill newly allocated bytes.
        c.localGet(newPtrLocal).if_();
        c.localGet(newPtrLocal).i32Const(0).localGet(bytesLocal).memoryFill(mem);
        c.end();

        // Free old buffer (if non-zero) ONLY after new allocation succeeded.
        if (!isInit) {
            int oldPtrLocal = ctx.newLocal("$lfOldPtr", WasmValType.I32);
            emitReadFieldPtr(ctx, c, ci, lf, recvLocal);
            c.localTee(oldPtrLocal).if_();
            c.localGet(oldPtrLocal).call(lin.ensureHeapFree());
            c.end();
        }

        emitWriteFieldPtrLen(ctx, c, ci, lf, recvLocal, newPtrLocal, lenLocal);
        c.refNull(linker.types().anyType);
        ctx.stackKind = PrimitiveKind.NONE;
    }

    /**
     * Emits {@code recv.f = recv.f.copyOf(newCap)} via in-place {@code lin_heap_realloc},
     * zero-filling any grown tail {@code [oldLen..newCap)}.
     */
    public static void emitLinearFieldRealloc(
            WasmFuncEmitter fe,
            HirExpr recvExpr,
            OwnerClassSpec ownerSpec,
            LinearFieldSpec lf,
            HirExpr.Intrinsic copyOfOp) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        WasmProgramLinker linker = fe.linker();
        WasmLinearMemoryGen lin = linker.linearMem();
        WasmArrayOpsGen arrOps = linker.arrays();
        int mem = lin.localMemoryIndex();
        int line = copyOfOp.meta().line();
        int shift = lf.elemShift();
        WasmObjectSystem.ClassInfo ci = ownerSpec.ci();

        int recvLocal = emitOwnerRecvLocal(fe, recvExpr, ownerSpec);
        int newLen = ctx.newLocal("$lfrNewLen", WasmValType.I32);
        int newBytes = ctx.newLocal("$lfrNewBytes", WasmValType.I32);
        int oldPtr = ctx.newLocal("$lfrOldPtr", WasmValType.I32);
        int oldLen = ctx.newLocal("$lfrOldLen", WasmValType.I32);
        int newPtr = ctx.newLocal("$lfrNewPtr", WasmValType.I32);

        fe.emitAs(copyOfOp.args().get(0), PrimitiveKind.INT);
        c.i32Const(line).call(arrOps.fnCheckNegSize).localSet(newLen);
        emitComputeByteLen(linker, c, newLen, newBytes, shift, line);

        emitReadFieldPtr(ctx, c, ci, lf, recvLocal);
        c.localSet(oldPtr);
        emitReadFieldLen(ctx, c, ci, lf, recvLocal);
        c.localSet(oldLen);

        c.localGet(newBytes).i32Const(0).op(SimpleOp.I32_EQ).if_();
        c.localGet(oldPtr).if_();
        c.localGet(oldPtr).call(lin.ensureHeapFree());
        c.end();
        c.i32Const(0).localSet(newPtr);
        c.else_();
        c.localGet(oldPtr).localGet(newBytes).call(lin.ensureHeapRealloc()).localSet(newPtr);
        // Zero-fill grown tail [oldLen..newLen)
        c.localGet(newLen).localGet(oldLen).op(SimpleOp.I32_GT_S).if_();
        c.localGet(newPtr).localGet(oldLen);
        if (shift > 0) c.i32Const(shift).op(SimpleOp.I32_SHL);
        c.op(SimpleOp.I32_ADD);
        c.i32Const(0);
        c.localGet(newLen).localGet(oldLen).op(SimpleOp.I32_SUB);
        if (shift > 0) c.i32Const(shift).op(SimpleOp.I32_SHL);
        c.memoryFill(mem);
        c.end();
        c.end();

        emitWriteFieldPtrLen(ctx, c, ci, lf, recvLocal, newPtr, newLen);
        c.refNull(linker.types().anyType);
        ctx.stackKind = PrimitiveKind.NONE;
    }

    /**
     * Emits value-position {@code linArr.copyOf(newLen)} by allocating a fresh WasmGC primitive
     * array wrapper and bulk-copying {@code min(oldLen, newLen)} elements from linear memory.
     */
    public static void emitCopyOfToGc(
            WasmFuncEmitter fe,
            HirExpr.Intrinsic op,
            LinearArraySlot srcSlot,
            WasmArrayOpsGen arrOps) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        WasmProgramLinker linker = fe.linker();
        WasmLinearMemoryGen lin = linker.linearMem();
        int mem = lin.localMemoryIndex();
        int line = op.meta().line();
        PrimitiveKind ek = srcSlot.elemKind();
        int shift = srcSlot.elemShift();
        int wt = arrOps.wrapperTypeFor(ek);
        int bt = arrOps.backingArrTypeFor(ek);

        int newLen = ctx.newLocal("$lcoNewLen", WasmValType.I32);
        int copyLen = ctx.newLocal("$lcoCopyLen", WasmValType.I32);
        int dstArr = ctx.newLocal("$lcoDst", WasmValType.ref(bt));

        fe.emitAs(op.args().get(0), PrimitiveKind.INT);
        c.i32Const(line).call(arrOps.fnCheckNegSize).localSet(newLen);
        c.localGet(newLen).arrayNewDefault(bt).localSet(dstArr);

        c.localGet(srcSlot.lenLocal())
                .localGet(newLen)
                .localGet(srcSlot.lenLocal())
                .localGet(newLen)
                .op(SimpleOp.I32_LT_S)
                .select()
                .localSet(copyLen);

        c.localGet(copyLen).i32Const(0).op(SimpleOp.I32_GT_S).if_();
        if (ek == PrimitiveKind.BYTE) {
            c.localGet(dstArr)
                    .i32Const(0)
                    .localGet(srcSlot.ptrLocal())
                    .localGet(copyLen)
                    .call(lin.ensureBytesCopyFromMem());
        } else {
            int i = ctx.newLocal("$lcoI", WasmValType.I32);
            c.i32Const(0).localSet(i);
            c.block().loop();
            c.localGet(i).localGet(copyLen).op(SimpleOp.I32_GE_S).brIf(1);
            c.localGet(dstArr).localGet(i);
            c.localGet(srcSlot.ptrLocal()).localGet(i);
            if (shift > 0) c.i32Const(shift).op(SimpleOp.I32_SHL);
            c.op(SimpleOp.I32_ADD);
            WasmLinearArrayEmitter.emitLoadElemPublic(c, ek, mem);
            c.arraySet(bt);
            c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
            c.end().end();
        }
        c.end();

        c.globalGet(arrOps.primTypeDescGlobal(ek))
                .refAsNonNull()
                .i32Const(0)
                .localGet(dstArr)
                .structNew(wt);
        ctx.stackKind = PrimitiveKind.NONE;
    }

    /**
     * Materializes a {@link LinearArraySlot} for {@code recvExpr.field} on an active linear-owner
     * receiver ({@code this}, local owner, owner param, or chained owned sub-object).
     */
    public static LinearArraySlot loadFieldSlot(
            WasmFuncEmitter fe, HirExpr recvExpr, OwnerClassSpec ownerSpec, LinearFieldSpec lf) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int recvLocal = emitOwnerRecvLocal(fe, recvExpr, ownerSpec);
        int ptrLocal = ctx.newLocal("$lfgPtr", WasmValType.I32);
        int lenLocal = ctx.newLocal("$lfgLen", WasmValType.I32);
        emitReadFieldPtr(ctx, c, ownerSpec.ci(), lf, recvLocal);
        c.localSet(ptrLocal);
        emitReadFieldLen(ctx, c, ownerSpec.ci(), lf, recvLocal);
        c.localSet(lenLocal);
        return new LinearArraySlot(-1, ptrLocal, lenLocal, lf.elemKind(), lf.elemShift(), false);
    }

    /**
     * Emits {@code $C$drop__lin(this: (ref null $C))} freeing all owned buffers and sub-objects.
     */
    public static void emitDropFunction(WasmProgramLinker linker, OwnerClassSpec spec) {
        WasmLinearMemoryGen lin = linker.linearMem();
        int fFree = lin.ensureHeapFree();
        WasmObjectSystem.ClassInfo ci = spec.ci();
        var fn = spec.dropFuncDef();
        WasmCodeBuilder c = fn.code();
        int ptrTmp = fn.addLocal("p", WasmValType.I32, 1);

        c.localGet(0).refIsNull().if_().return_().end();
        for (LinearFieldSpec lf : spec.linearFields().values()) {
            c.localGet(0)
                    .refAsNonNull()
                    .structGet(ci.structTypeIdx, lf.ptrFieldIdx())
                    .localTee(ptrTmp);
            c.if_();
            c.localGet(ptrTmp).call(fFree);
            c.localGet(0).refAsNonNull().i32Const(0).structSet(ci.structTypeIdx, lf.ptrFieldIdx());
            c.localGet(0).refAsNonNull().i32Const(0).structSet(ci.structTypeIdx, lf.lenFieldIdx());
            c.end();
        }
        for (WasmLinearOwnerSpecializer.OwnedSubSpec sub : spec.ownedSubs().values()) {
            int subFieldIdx = ci.memberToStructField[sub.memberIndex()];
            int subRefType = ci.memberRefTypeIdx[sub.memberIndex()];
            c.localGet(0).refAsNonNull().structGet(ci.structTypeIdx, subFieldIdx);
            if (subRefType != sub.subSpec().ci().structTypeIdx) {
                c.refCastNull(sub.subSpec().ci().structTypeIdx);
            }
            c.call(sub.subSpec().dropFuncIdx());
        }
    }

    private static void emitComputeByteLen(
            WasmProgramLinker linker,
            WasmCodeBuilder c,
            int lenLocal,
            int bytesLocal,
            int shift,
            int line) {
        if (shift == 0) {
            c.localGet(lenLocal).localSet(bytesLocal);
        } else {
            int maxElems = WasmLinearMemoryGen.MAX_ALLOC_BYTES >>> shift;
            c.localGet(lenLocal).i32Const(maxElems).op(SimpleOp.I32_GT_U).if_();
            linker.runtime().emitStringLit(c, "OutOfMemoryError: linear array size overflow");
            c.i32Const(line).call(linker.runtime().fnThrowMsg).unreachable().end();
            c.localGet(lenLocal).i32Const(shift).op(SimpleOp.I32_SHL).localSet(bytesLocal);
        }
    }

    /**
     * Returns {@code -1} when using direct {@code thisLocal} / staged locals, else a cast local.
     */
    private static int emitOwnerRecvLocal(
            WasmFuncEmitter fe, HirExpr recvExpr, OwnerClassSpec ownerSpec) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        if (recvExpr == null
                || (recvExpr instanceof HirExpr.ThisRef && ctx.linearOwnerSpec == ownerSpec)) {
            return -1;
        }
        WasmCodeBuilder c = ctx.code;
        fe.emitBoxed(recvExpr);
        int recvLocal = ctx.newLocal("$lfRecv", WasmValType.refNull(ownerSpec.ci().structTypeIdx));
        c.refCast(ownerSpec.ci().structTypeIdx).localSet(recvLocal);
        return recvLocal;
    }

    private static void emitReadFieldPtr(
            WasmFuncEmitter.EmitCtx ctx,
            WasmCodeBuilder c,
            WasmObjectSystem.ClassInfo ci,
            LinearFieldSpec lf,
            int recvLocal) {
        if (recvLocal < 0
                && ctx.stagedLinearPtrLocals != null
                && ctx.stagedLinearPtrLocals[lf.memberIndex()] >= 0) {
            c.localGet(ctx.stagedLinearPtrLocals[lf.memberIndex()]);
        } else {
            int rl = recvLocal >= 0 ? recvLocal : ctx.thisLocal;
            c.localGet(rl).refAsNonNull().structGet(ci.structTypeIdx, lf.ptrFieldIdx());
        }
    }

    private static void emitReadFieldLen(
            WasmFuncEmitter.EmitCtx ctx,
            WasmCodeBuilder c,
            WasmObjectSystem.ClassInfo ci,
            LinearFieldSpec lf,
            int recvLocal) {
        if (recvLocal < 0
                && ctx.stagedLinearLenLocals != null
                && ctx.stagedLinearLenLocals[lf.memberIndex()] >= 0) {
            c.localGet(ctx.stagedLinearLenLocals[lf.memberIndex()]);
        } else {
            int rl = recvLocal >= 0 ? recvLocal : ctx.thisLocal;
            c.localGet(rl).refAsNonNull().structGet(ci.structTypeIdx, lf.lenFieldIdx());
        }
    }

    private static void emitWriteFieldPtrLen(
            WasmFuncEmitter.EmitCtx ctx,
            WasmCodeBuilder c,
            WasmObjectSystem.ClassInfo ci,
            LinearFieldSpec lf,
            int recvLocal,
            int ptrLocal,
            int lenLocal) {
        if (recvLocal < 0
                && ctx.stagedLinearPtrLocals != null
                && ctx.stagedLinearPtrLocals[lf.memberIndex()] >= 0) {
            c.localGet(ptrLocal).localSet(ctx.stagedLinearPtrLocals[lf.memberIndex()]);
            c.localGet(lenLocal).localSet(ctx.stagedLinearLenLocals[lf.memberIndex()]);
        } else {
            int rl = recvLocal >= 0 ? recvLocal : ctx.thisLocal;
            c.localGet(rl)
                    .refAsNonNull()
                    .localGet(ptrLocal)
                    .structSet(ci.structTypeIdx, lf.ptrFieldIdx());
            c.localGet(rl)
                    .refAsNonNull()
                    .localGet(lenLocal)
                    .structSet(ci.structTypeIdx, lf.lenFieldIdx());
        }
    }
}
