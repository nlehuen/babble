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
import org.babblelang.ir.hir.HirFieldTarget;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirIntrinsic;

/**
 * {@code BIP089-D8} / {@code BIP089-P5}: WebAssembly 3.0 shadow-stack linear-memory lowering for
 * escape-analyzed non-escaping {@code mut unique} primitive {@code array of T (n)} definitions
 * marked {@link HirIntrinsic.ArrayCreate#linearStackEligible()} by {@code HirLinearEscapePass}.
 *
 * <p>Allocates zero-initialized storage on {@code $mem_local}'s upward bump shadow stack (with
 * automatic heap fallback for allocations exceeding the stack budget), lowers element access,
 * unaligned LE/BE binary views, bulk {@code fill}/{@code copyTo}, and scalarized {@code
 * slice.dot}/{@code scale}/{@code axpy} directly to linear memory and {@code v128} SIMD, and
 * guarantees exception-safe {@code $g_sp} restoration and overflow freeing via {@code try_table}.
 */
public final class WasmLinearArrayEmitter {
    /** Per-variable shadow-stack or borrowed-parameter linear slot. */
    public record LinearArraySlot(
            int varId,
            int ptrLocal,
            int lenLocal,
            PrimitiveKind elemKind,
            int elemShift,
            boolean owned) {
        public LinearArraySlot(
                int varId, int ptrLocal, int lenLocal, PrimitiveKind elemKind, int elemShift) {
            this(varId, ptrLocal, lenLocal, elemKind, elemShift, true);
        }
    }

    private WasmLinearArrayEmitter() {}

    /**
     * Pre-scans {@code hf} for eligible {@link HirIntrinsic.ArrayCreate} defs (and
     * interprocedurally promoted local arrays/slices) and allocates their {@code ($ptr, $len)}
     * locals + {@code $linSavedSp} in {@code ctx}. Returns {@code true} if the function owns at
     * least one shadow-stack linear array requiring exit/unwind cleanup.
     */
    public static boolean prepareFunction(
            WasmProgramLinker linker, WasmFuncEmitter.EmitCtx ctx, HirFunction hf) {
        Map<Integer, PrimitiveKind> found = new LinkedHashMap<>();
        for (HirExpr stmt : hf.body()) {
            findEligibleDefs(stmt, found);
        }
        var spec = linker.linearSpecializer();
        if (spec != null && ctx.funcInfo != null) {
            found.putAll(spec.extraLocalDefs(ctx.funcInfo));
            Map<Integer, PrimitiveKind> slices = spec.linearSliceDefs(ctx.funcInfo);
            for (Map.Entry<Integer, PrimitiveKind> se : slices.entrySet()) {
                int vid = se.getKey();
                if (ctx.linearArrays.containsKey(vid) || found.containsKey(vid)) continue;
                PrimitiveKind ek = se.getValue();
                int ptrLocal = ctx.newLocal("$linSlPtr_" + vid, WasmValType.I32);
                int lenLocal = ctx.newLocal("$linSlLen_" + vid, WasmValType.I32);
                ctx.linearArrays.put(
                        vid,
                        new LinearArraySlot(vid, ptrLocal, lenLocal, ek, elemShift(ek), false));
            }
        }
        var ownSpec = linker.linearOwnerSpecializer();
        if (ownSpec != null && ctx.funcInfo != null) {
            for (var lod : ownSpec.localOwners(ctx.funcInfo).values()) {
                if (lod.spec().isActive()) {
                    ctx.ownedLinearVars.put(lod.varId(), lod.spec());
                }
            }
        }
        if (ctx.linearOwnerSpec != null
                || !ctx.ownedLinearVars.isEmpty()
                || !ctx.borrowedLinearOwnerVars.isEmpty()) {
            boolean subChanged = true;
            while (subChanged) {
                subChanged = false;
                for (HirExpr stmt : hf.body()) {
                    if (findLinearSubAliases(ctx, stmt)) {
                        subChanged = true;
                    }
                }
            }
            Map<Integer, PrimitiveKind> aliases = new LinkedHashMap<>();
            for (HirExpr stmt : hf.body()) {
                findLinearFieldAliases(ctx, stmt, aliases);
            }
            for (Map.Entry<Integer, PrimitiveKind> ae : aliases.entrySet()) {
                int vid = ae.getKey();
                if (ctx.linearArrays.containsKey(vid) || found.containsKey(vid)) continue;
                PrimitiveKind ek = ae.getValue();
                int ptrLocal = ctx.newLocal("$linFaPtr_" + vid, WasmValType.I32);
                int lenLocal = ctx.newLocal("$linFaLen_" + vid, WasmValType.I32);
                ctx.linearArrays.put(
                        vid,
                        new LinearArraySlot(vid, ptrLocal, lenLocal, ek, elemShift(ek), false));
            }
        }
        if (found.isEmpty() && ctx.ownedLinearVars.isEmpty()) {
            return false;
        }
        WasmLinearMemoryGen lin = linker.linearMem();
        lin.ensureLocalMemory();
        if (!found.isEmpty()) {
            ctx.linearSavedSpLocal = ctx.newLocal("$linSavedSp", WasmValType.I32);
            ctx.code.globalGet(lin.spGlobal()).localSet(ctx.linearSavedSpLocal);
            for (Map.Entry<Integer, PrimitiveKind> e : found.entrySet()) {
                int vid = e.getKey();
                PrimitiveKind ek = e.getValue();
                int ptrLocal = ctx.newLocal("$linPtr_" + vid, WasmValType.I32);
                int lenLocal = ctx.newLocal("$linLen_" + vid, WasmValType.I32);
                ctx.linearArrays.put(
                        vid, new LinearArraySlot(vid, ptrLocal, lenLocal, ek, elemShift(ek), true));
            }
        }
        return true;
    }

    private static boolean findLinearSubAliases(WasmFuncEmitter.EmitCtx ctx, HirExpr expr) {
        if (expr == null || expr instanceof HirExpr.Literally) {
            return false;
        }
        boolean[] added = {false};
        if (expr instanceof HirExpr.Def d
                && d.var() != null
                && !d.var().cell()
                && !d.var().isCaptured()
                && (d.target() == null || d.target().kind() == LoweringTargets.DefKind.LEXICAL)
                && !ctx.ownedLinearVars.containsKey(d.var().id())
                && !ctx.borrowedLinearOwnerVars.containsKey(d.var().id())
                && d.value() instanceof HirExpr.FieldGet fg
                && fg.target() instanceof HirFieldTarget.ThisField) {
            var subSpec =
                    org.babblelang.backend.wasm.WasmLinearSpecializer.resolveLinearOwnerExpr(
                            ctx, d.value());
            if (subSpec != null && subSpec.isActive()) {
                ctx.borrowedLinearOwnerVars.put(d.var().id(), subSpec);
                added[0] = true;
            }
        }
        expr.forEachChild(child -> {
            if (findLinearSubAliases(ctx, child)) {
                added[0] = true;
            }
        });
        return added[0];
    }

    private static void findLinearFieldAliases(
            WasmFuncEmitter.EmitCtx ctx, HirExpr expr, Map<Integer, PrimitiveKind> out) {
        if (expr == null || expr instanceof HirExpr.Literally) {
            return;
        }
        if (expr instanceof HirExpr.Def d
                && d.var() != null
                && !d.var().cell()
                && !d.var().isCaptured()
                && (d.target() == null || d.target().kind() == LoweringTargets.DefKind.LEXICAL)
                && d.value() instanceof HirExpr.FieldGet g
                && g.target() instanceof HirFieldTarget.ThisField tf) {
            var ownerSpec =
                    org.babblelang.backend.wasm.WasmLinearSpecializer.resolveLinearOwnerExpr(
                            ctx, g.receiver());
            if (ownerSpec != null
                    && org.babblelang.backend.wasm.WasmLinearOwnerSpecializer.matchesClassField(
                            tf.classId(), tf.memberIndex(), tf.memberName(), ownerSpec.ci())) {
                var lf = ownerSpec.linearField(tf.memberIndex());
                if (lf != null) {
                    out.put(d.var().id(), lf.elemKind());
                }
            }
        }
        expr.forEachChild(child -> findLinearFieldAliases(ctx, child, out));
    }

    private static void findEligibleDefs(HirExpr expr, Map<Integer, PrimitiveKind> out) {
        if (expr == null || expr instanceof HirExpr.Literally) {
            return;
        }
        if (expr instanceof HirExpr.Def d
                && d.var() != null
                && d.value() instanceof HirExpr.Intrinsic in
                && in.op() instanceof HirIntrinsic.ArrayCreate ac
                && ac.linearStackEligible()) {
            out.put(d.var().id(), ac.elemKind());
        }
        expr.forEachChild(child -> findEligibleDefs(child, out));
    }

    /** Returns whether {@code ctx} owns linear arrays or linear-owner objects needing cleanup. */
    public static boolean hasLinearCleanup(WasmFuncEmitter.EmitCtx ctx) {
        return ctx.linearSavedSpLocal >= 0 || !ctx.ownedLinearVars.isEmpty();
    }

    /**
     * Emits net-zero-stack cleanup freeing any heap-fallback overflow pointers, restoring {@code
     * $g_sp = $linSavedSp}, and dropping any owned linear-field objects ({@code BIP089-D7}, {@code
     * BIP089-D12}).
     */
    public static void emitCleanup(WasmFuncEmitter.EmitCtx ctx, WasmLinearMemoryGen lin) {
        WasmCodeBuilder c = ctx.code;
        if (!ctx.ownedLinearVars.isEmpty()) {
            for (var e : ctx.ownedLinearVars.entrySet()) {
                WasmFuncEmitter.VarSlot vs = ctx.vars.get(e.getKey());
                if (vs != null && vs.localIdx() >= 0) {
                    int stType = e.getValue().ci().structTypeIdx;
                    c.localGet(vs.localIdx())
                            .refTest(stType)
                            .if_()
                            .localGet(vs.localIdx())
                            .refCastNull(stType)
                            .call(e.getValue().dropFuncIdx())
                            .refNull(stType)
                            .localSet(vs.localIdx())
                            .end();
                }
            }
        }
        if (ctx.linearSavedSpLocal < 0) {
            return;
        }
        int fFree = lin.ensureHeapFree();
        for (LinearArraySlot slot : ctx.linearArrays.values()) {
            if (!slot.owned()) continue;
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
            WasmFuncEmitter fe, LinearArraySlot slot, HirExpr.Intrinsic ac) {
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

    /** Pure predicate: whether {@code expr} is a linear local/param or linear-owner field read. */
    public static boolean isLinearExpr(WasmFuncEmitter.EmitCtx ctx, HirExpr expr) {
        if (slotOf(ctx, expr) != null) {
            return true;
        }
        if (expr instanceof HirExpr.FieldGet g
                && g.target() instanceof HirFieldTarget.ThisField tf) {
            var ownerSpec =
                    org.babblelang.backend.wasm.WasmLinearSpecializer.resolveLinearOwnerExpr(
                            ctx, g.receiver());
            if (ownerSpec != null
                    && org.babblelang.backend.wasm.WasmLinearOwnerSpecializer.matchesClassField(
                            tf.classId(), tf.memberIndex(), tf.memberName(), ownerSpec.ci())) {
                return ownerSpec.linearField(tf.memberIndex()) != null;
            }
        }
        return false;
    }

    /**
     * Materializes a {@link LinearArraySlot} for {@code expr} (zero instructions for local/param
     * {@code VarRead}; loads {@code (ptr, len)} into locals for linear-owner {@code FieldGet}).
     */
    public static LinearArraySlot materializeSlot(WasmFuncEmitter fe, HirExpr expr) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        LinearArraySlot direct = slotOf(ctx, expr);
        if (direct != null) {
            return direct;
        }
        if (expr instanceof HirExpr.FieldGet g
                && g.target() instanceof HirFieldTarget.ThisField tf) {
            var ownerSpec =
                    org.babblelang.backend.wasm.WasmLinearSpecializer.resolveLinearOwnerExpr(
                            ctx, g.receiver());
            if (ownerSpec != null
                    && org.babblelang.backend.wasm.WasmLinearOwnerSpecializer.matchesClassField(
                            tf.classId(), tf.memberIndex(), tf.memberName(), ownerSpec.ci())) {
                var lf = ownerSpec.linearField(tf.memberIndex());
                if (lf != null) {
                    return WasmLinearOwnerEmitter.loadFieldSlot(fe, g.receiver(), ownerSpec, lf);
                }
            }
        }
        return null;
    }

    /**
     * Intercepts {@link HirIntrinsic.ArrayOp} when its receiver (or {@code COPY_TO}/{@code
     * EQUALS}/{@code MISMATCH} operand) is a linear local/param array or linear-owner field.
     */
    public static boolean tryEmitArrayOp(
            WasmFuncEmitter fe,
            HirExpr.Intrinsic in,
            HirIntrinsic.ArrayOp op,
            WasmArrayOpsGen arrOps) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        boolean recvLin = isLinearExpr(ctx, in.receiver());
        boolean twoArgArray =
                (op.kind() == LoweringTargets.ArrayOpKind.COPY_TO
                                || op.kind() == LoweringTargets.ArrayOpKind.EQUALS
                                || op.kind() == LoweringTargets.ArrayOpKind.MISMATCH)
                        && !in.args().isEmpty();
        boolean dstLin = twoArgArray && isLinearExpr(ctx, in.args().get(0));
        if (!recvLin && !dstLin) {
            return false;
        }
        LinearArraySlot recvSlot = recvLin ? materializeSlot(fe, in.receiver()) : null;
        LinearArraySlot dstSlot = dstLin ? materializeSlot(fe, in.args().get(0)) : null;
        WasmCodeBuilder c = ctx.code;
        WasmProgramLinker linker = fe.linker();
        WasmTypeSystem ts = linker.types();
        WasmLinearMemoryGen lin = linker.linearMem();
        int mem = lin.localMemoryIndex();
        int line = in.meta().line();

        if (op.kind() == LoweringTargets.ArrayOpKind.COPY_TO) {
            emitCopyTo(fe, in, op, recvSlot, dstSlot, arrOps);
            return true;
        }
        if (op.kind() == LoweringTargets.ArrayOpKind.EQUALS) {
            WasmLinearCompareAndSliceEmitter.emitArrayEquals(fe, in, recvSlot, dstSlot, arrOps);
            return true;
        }
        if (op.kind() == LoweringTargets.ArrayOpKind.MISMATCH) {
            WasmLinearCompareAndSliceEmitter.emitArrayMismatch(fe, in, recvSlot, dstSlot, arrOps);
            return true;
        }
        if (op.kind() == LoweringTargets.ArrayOpKind.COPY_OF) {
            WasmLinearOwnerEmitter.emitCopyOfToGc(fe, in, recvSlot, arrOps);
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
                fe.emitAs(in.args().get(0), PrimitiveKind.INT);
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
                fe.emitAs(in.args().get(0), PrimitiveKind.INT);
                c.localSet(idx);
                fe.emitAs(in.args().get(1), ek);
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
                fe.emitAs(in.args().get(0), PrimitiveKind.INT);
                c.localSet(off);
                fe.emitAs(in.args().get(1), PrimitiveKind.INT);
                c.localSet(len);
                fe.emitAs(in.args().get(2), ek);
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
                fe.emitAs(in.args().get(0), ek);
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
                fe.emitAs(in.args().get(0), PrimitiveKind.INT);
                c.localSet(start);
                fe.emitAs(in.args().get(1), PrimitiveKind.INT);
                c.localSet(end);
                fe.emitAs(in.args().get(2), ek);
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
                    emitByteBinaryRead(fe, in, op, slot, mem);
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
                    emitByteBinaryWrite(fe, in, op, slot, mem);
            default -> {
                return false;
            }
        }
        return true;
    }

    /**
     * Intercepts scalarized {@link HirIntrinsic.SliceOp} BLAS-1 ops ({@code DOT_RAW}, {@code
     * SCALE_RAW}, {@code AXPY_RAW}) involving a shadow-stack linear array, dispatching zero-copy to
     * {@code v128} SIMD kernels ({@code BIP089-D5}, {@code BIP089-D8}).
     */
    public static boolean tryEmitSliceOp(
            WasmFuncEmitter fe,
            HirExpr.Intrinsic in,
            HirIntrinsic.SliceOp op,
            WasmSliceOpsGen sliceOps) {
        if (WasmLinearCompareAndSliceEmitter.tryEmitLinearOrScalarizedSliceOp(
                fe, in, op, sliceOps)) {
            return true;
        }
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        WasmProgramLinker linker = fe.linker();
        WasmLinearMemoryGen lin = linker.linearMem();
        WasmSimdKernelsGen simd = linker.simdKernels();
        WasmTypeSystem ts = linker.types();
        int line = in.meta().line();
        boolean dbl = op.elemKind() == PrimitiveKind.DOUBLE;
        int shift = dbl ? 3 : 2;
        int wrapType = dbl ? ts.doubleArrayType : ts.floatArrayType;
        int arrType = dbl ? ts.f64ArrType : ts.f32ArrType;

        switch (op.kind()) {
            case SCALE_RAW -> {
                LinearArraySlot sA = slotOf(ctx, in.receiver());
                if (sA == null) return false;
                int offA = ctx.newLocal("$lsOff", WasmValType.I32);
                int lenA = ctx.newLocal("$lsLen", WasmValType.I32);
                int alpha = ctx.newLocal("$lsAlp", dbl ? WasmValType.F64 : WasmValType.F32);
                fe.emitAs(in.args().get(0), PrimitiveKind.INT);
                c.localSet(offA);
                fe.emitAs(in.args().get(1), PrimitiveKind.INT);
                c.localSet(lenA);
                fe.emitAs(in.args().get(2), dbl ? PrimitiveKind.DOUBLE : PrimitiveKind.FLOAT);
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
                LinearArraySlot sA = slotOf(ctx, in.receiver());
                LinearArraySlot sB = slotOf(ctx, in.args().get(2));
                if (sA == null && sB == null) return false;
                int offA = ctx.newLocal("$ldOffA", WasmValType.I32);
                int lenA = ctx.newLocal("$ldLenA", WasmValType.I32);
                int offB = ctx.newLocal("$ldOffB", WasmValType.I32);
                int lenB = ctx.newLocal("$ldLenB", WasmValType.I32);
                int gcArr = -1;
                fe.emitAs(in.args().get(0), PrimitiveKind.INT);
                c.localSet(offA);
                fe.emitAs(in.args().get(1), PrimitiveKind.INT);
                c.localSet(lenA);
                if (sB == null) {
                    gcArr = ctx.newLocal("$ldGcB", WasmValType.refNull(arrType));
                    fe.emitBoxed(in.args().get(2));
                    c.refCast(wrapType)
                            .structGet(wrapType, WasmTypeSystem.ARRAY_DATA_FIELD)
                            .localSet(gcArr);
                } else if (sA == null) {
                    gcArr = ctx.newLocal("$ldGcA", WasmValType.refNull(arrType));
                    fe.emitBoxed(in.receiver());
                    c.refCast(wrapType)
                            .structGet(wrapType, WasmTypeSystem.ARRAY_DATA_FIELD)
                            .localSet(gcArr);
                }
                fe.emitAs(in.args().get(3), PrimitiveKind.INT);
                c.localSet(offB);
                fe.emitAs(in.args().get(4), PrimitiveKind.INT);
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
                LinearArraySlot sY = slotOf(ctx, in.receiver());
                LinearArraySlot sX = slotOf(ctx, in.args().get(3));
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
                    fe.emitBoxed(in.receiver());
                    c.refCast(wrapType)
                            .structGet(wrapType, WasmTypeSystem.ARRAY_DATA_FIELD)
                            .localSet(gcY);
                }
                fe.emitAs(in.args().get(0), PrimitiveKind.INT);
                c.localSet(offY);
                fe.emitAs(in.args().get(1), PrimitiveKind.INT);
                c.localSet(lenY);
                fe.emitAs(in.args().get(2), dbl ? PrimitiveKind.DOUBLE : PrimitiveKind.FLOAT);
                c.localSet(alpha);
                if (sX == null) {
                    gcX = ctx.newLocal("$laGcX", WasmValType.refNull(arrType));
                    fe.emitBoxed(in.args().get(3));
                    c.refCast(wrapType)
                            .structGet(wrapType, WasmTypeSystem.ARRAY_DATA_FIELD)
                            .localSet(gcX);
                }
                fe.emitAs(in.args().get(4), PrimitiveKind.INT);
                c.localSet(offX);
                fe.emitAs(in.args().get(5), PrimitiveKind.INT);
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
            HirExpr.Intrinsic in,
            HirIntrinsic.ArrayOp op,
            LinearArraySlot srcSlot,
            LinearArraySlot dstSlot,
            WasmArrayOpsGen arrOps) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        WasmProgramLinker linker = fe.linker();
        WasmTypeSystem ts = linker.types();
        WasmLinearMemoryGen lin = linker.linearMem();
        int mem = lin.localMemoryIndex();
        int line = in.meta().line();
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
            fe.emitBoxed(in.receiver());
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
            fe.emitBoxed(in.args().get(0));
            c.refCast(wrapType)
                    .structGet(wrapType, WasmTypeSystem.ARRAY_DATA_FIELD)
                    .refAsNonNull()
                    .localTee(dstGc)
                    .arrayLen()
                    .localSet(dstLen);
        }
        fe.emitAs(in.args().get(1), PrimitiveKind.INT);
        c.localSet(dstOff);
        fe.emitAs(in.args().get(2), PrimitiveKind.INT);
        c.localSet(srcOff);
        fe.emitAs(in.args().get(3), PrimitiveKind.INT);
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
            WasmFuncEmitter fe,
            HirExpr.Intrinsic in,
            HirIntrinsic.ArrayOp op,
            LinearArraySlot slot,
            int mem) {
        WasmLinearByteIoEmitter.emitByteBinaryRead(fe, in, op, slot, mem);
    }

    private static void emitByteBinaryWrite(
            WasmFuncEmitter fe,
            HirExpr.Intrinsic in,
            HirIntrinsic.ArrayOp op,
            LinearArraySlot slot,
            int mem) {
        WasmLinearByteIoEmitter.emitByteBinaryWrite(fe, in, op, slot, mem);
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

    static void emitAddrPublic(WasmCodeBuilder c, LinearArraySlot slot, int idxLocal, int shift) {
        emitAddr(c, slot, idxLocal, shift);
    }

    static void emitLoadElemPublic(WasmCodeBuilder c, PrimitiveKind ek, int mem) {
        emitLoadElem(c, ek, mem);
    }

    static void emitStoreElemPublic(WasmCodeBuilder c, PrimitiveKind ek, int mem) {
        emitStoreElem(c, ek, mem);
    }

    static void emitGcArrayGetPublic(WasmCodeBuilder c, PrimitiveKind ek, int backingType) {
        emitGcArrayGet(c, ek, backingType);
    }

    static void emitByteBinaryReadPublic(
            WasmFuncEmitter fe,
            HirExpr.Intrinsic in,
            HirIntrinsic.ArrayOp op,
            LinearArraySlot slot,
            int mem) {
        emitByteBinaryRead(fe, in, op, slot, mem);
    }

    static void emitByteBinaryWritePublic(
            WasmFuncEmitter fe,
            HirExpr.Intrinsic in,
            HirIntrinsic.ArrayOp op,
            LinearArraySlot slot,
            int mem) {
        emitByteBinaryWrite(fe, in, op, slot, mem);
    }

    static void emitFillLoopPublic(
            WasmFuncEmitter.EmitCtx ctx,
            WasmCodeBuilder c,
            LinearArraySlot slot,
            int off,
            int len,
            int val,
            int mem) {
        emitFillLoop(ctx, c, slot, off, len, val, mem);
    }

    static void emitCopyToPublic(
            WasmFuncEmitter fe,
            HirExpr.Intrinsic in,
            HirIntrinsic.ArrayOp op,
            LinearArraySlot srcSlot,
            LinearArraySlot dstSlot,
            WasmArrayOpsGen arrOps) {
        emitCopyTo(fe, in, op, srcSlot, dstSlot, arrOps);
    }

    public static int elemShiftPublic(PrimitiveKind ek) {
        return elemShift(ek);
    }
}
