package org.babblelang.backend.wasm;

import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.runtime.wasm.WasmArrayOpsGen;
import org.babblelang.runtime.wasm.WasmCollectionOpsGen;
import org.babblelang.runtime.wasm.WasmRangeOpsGen;
import org.babblelang.runtime.wasm.WasmRuntimeGen;

/**
 * Emits {@code BIP013} {@code for} loops, {@code BIP031} first-class range literals, and
 * iterator-protocol dispatch helpers ({@code hasNext} / {@code next} / zero-arg member calls) for
 * the WebAssembly 3.0 backend.
 */
public final class WasmLoopEmitter {
    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;
    private final WasmArrayOpsGen arrays;
    private final WasmCollectionOpsGen cols;
    private final WasmRangeOpsGen ranges;
    private final WasmObjectSystem objects;
    private final WasmFuncEmitter fe;

    public WasmLoopEmitter(WasmProgramLinker linker, WasmFuncEmitter fe) {
        this.ts = linker.types();
        this.rt = linker.runtime();
        this.arrays = linker.arrays();
        this.cols = linker.collections();
        this.ranges = linker.ranges();
        this.objects = linker.objects();
        this.fe = fe;
    }

    // ---------------------------------------------------------------- BIP031 First-class ranges

    public void emitRange(HirExpr.Range r) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int incl = r.inclusive() ? 1 : 0;
        if (r.isEnum()) {
            WasmEnumSystem.EnumInfo ei = fe.linker().enums().byTypeId(r.enumTypeId());
            int sOrd = ctx.newLocal("$erS", WasmValType.I32);
            int eOrd = ctx.newLocal("$erE", WasmValType.I32);
            fe.emitBoxed(r.start());
            c.refCast(ei.ci.structTypeIdx)
                    .structGet(ei.ci.structTypeIdx, ei.ordinalFieldIdx)
                    .localSet(sOrd);
            fe.emitBoxed(r.end());
            c.refCast(ei.ci.structTypeIdx)
                    .structGet(ei.ci.structTypeIdx, ei.ordinalFieldIdx)
                    .localSet(eOrd);
            c.i32Const(WasmRangeOpsGen.KIND_ENUM)
                    .i32Const(incl)
                    .localGet(sOrd)
                    .localGet(eOrd)
                    .i32Const(1)
                    .i32Const(0)
                    .call(ei.fnValues())
                    .structNew(ts.enumRangeType);
            ctx.stackKind = PrimitiveKind.NONE;
            return;
        }
        PrimitiveKind ek = r.elemKind();
        switch (ek) {
            case BYTE, SHORT, INT, CHAR -> {
                c.i32Const(intRangeKind(ek)).i32Const(incl);
                fe.emitAs(r.start(), ek);
                fe.emitAs(r.end(), ek);
                c.i32Const(1).i32Const(0).structNew(ts.intRangeType);
            }
            case LONG -> {
                c.i32Const(WasmRangeOpsGen.KIND_LONG).i32Const(incl);
                fe.emitAs(r.start(), PrimitiveKind.LONG);
                fe.emitAs(r.end(), PrimitiveKind.LONG);
                c.i64Const(1L).i32Const(0).structNew(ts.longRangeType);
            }
            case FLOAT -> {
                c.i32Const(WasmRangeOpsGen.KIND_FLOAT).i32Const(incl);
                fe.emitAs(r.start(), PrimitiveKind.FLOAT);
                c.op(WasmInstr.SimpleOp.F64_PROMOTE_F32);
                fe.emitAs(r.end(), PrimitiveKind.FLOAT);
                c.op(WasmInstr.SimpleOp.F64_PROMOTE_F32);
                c.structNew(ts.doubleRangeType);
            }
            case DOUBLE -> {
                c.i32Const(WasmRangeOpsGen.KIND_DOUBLE).i32Const(incl);
                fe.emitAs(r.start(), PrimitiveKind.DOUBLE);
                fe.emitAs(r.end(), PrimitiveKind.DOUBLE);
                c.structNew(ts.doubleRangeType);
            }
            default -> {
                int s = ctx.newLocal("$rs", WasmValType.refNull(ts.stringType));
                int e = ctx.newLocal("$re", WasmValType.refNull(ts.stringType));
                fe.emitBoxed(r.start());
                c.refCast(ts.stringType).localSet(s);
                fe.emitBoxed(r.end());
                c.refCast(ts.stringType).localSet(e);
                c.i32Const(WasmRangeOpsGen.KIND_STRING)
                        .i32Const(incl)
                        .localGet(s)
                        .refAsNonNull()
                        .localGet(e)
                        .refAsNonNull()
                        .structNew(ts.stringRangeType);
            }
        }
        ctx.stackKind = PrimitiveKind.NONE;
    }

    private static int intRangeKind(PrimitiveKind kind) {
        return switch (kind) {
            case BYTE -> WasmRangeOpsGen.KIND_BYTE;
            case SHORT -> WasmRangeOpsGen.KIND_SHORT;
            case CHAR -> WasmRangeOpsGen.KIND_CHAR;
            default -> WasmRangeOpsGen.KIND_INT;
        };
    }

    // ---------------------------------------------------------------- BIP013 For loops

    /**
     * A {@code for} loop; with {@code discard}, its value is never materialized: no result local,
     * no block result, and the body is emitted for effect only ({@code BIP071-D1}).
     */
    public void emitFor(HirExpr.For f, boolean discard) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        PrimitiveKind resKind = discard ? PrimitiveKind.NONE : f.meta().kind();
        int line = f.meta().line();
        LoweringTargets.ForKind kind =
                f.target() != null ? f.target().kind() : LoweringTargets.ForKind.DYNAMIC_UNION;

        if (kind == LoweringTargets.ForKind.COUNTED_RANGE && f.countedRange() != null) {
            emitCountedRangeFor(f, resKind, discard, line);
            return;
        }

        // Evaluate iterable once
        fe.emitBoxed(f.iterable());
        int srcLocal = ctx.newLocal("$forSrc", ts.anyRef());
        c.localTee(srcLocal).refIsNull().if_();
        rt.emitStringLit(c, "Cannot iterate over null");
        c.i32Const(line).call(rt.fnThrowMsg).unreachable().end();

        // Dispatch fast path for ARRAY when statically known, or runtime-checked
        // array/collection/Babble iterable
        int resLocal = newResultLocal(resKind, discard);

        int breakDepth = ctx.pushBlock("for_brk");
        openResultBlock(resKind, discard);

        if (kind == LoweringTargets.ForKind.ARRAY) {
            emitForOverArray(f, srcLocal, breakDepth, resKind, resLocal, line);
        } else if (kind == LoweringTargets.ForKind.JAVA_ITERATOR
                || kind == LoweringTargets.ForKind.BABBLE_ITERATOR) {
            emitForOverIterator(f, srcLocal, breakDepth, resKind, resLocal, line);
        } else {
            // JAVA_ITERABLE, BABBLE_ITERABLE, BABBLE_TO_JAVA_ITERABLE, DYNAMIC_UNION:
            // Fast path for $List, $Set, $RangeBase, $CollectionIter, $RangeIter, $ArrayBase, else
            // call src.iterator()
            int itLocal = ctx.newLocal("$forIt", ts.anyRef());
            c.localGet(srcLocal).refTest(ts.listType).if_();
            ctx.pushBlock("for_is_list");
            c.localGet(srcLocal).refCast(ts.listType).call(cols.fnListIter).localSet(itLocal);
            c.else_();
            c.localGet(srcLocal).refTest(ts.tupleType).if_();
            ctx.pushBlock("for_is_tuple");
            c.localGet(srcLocal)
                    .refCast(ts.tupleType)
                    .call(fe.linker().tuples().fnTupleIter)
                    .localSet(itLocal);
            c.else_();
            c.localGet(srcLocal).refTest(ts.setType).if_();
            ctx.pushBlock("for_is_set");
            c.localGet(srcLocal).refCast(ts.setType).call(cols.fnSetIter).localSet(itLocal);
            c.else_();
            c.localGet(srcLocal).refTest(ts.rangeBaseType).if_();
            ctx.pushBlock("for_is_range");
            c.localGet(srcLocal)
                    .refCast(ts.rangeBaseType)
                    .i32Const(line)
                    .call(ranges.fnRangeIter)
                    .localSet(itLocal);
            c.else_();
            c.localGet(srcLocal)
                    .refTest(ts.collectionIterType)
                    .localGet(srcLocal)
                    .refTest(ts.rangeIterType)
                    .op(WasmInstr.SimpleOp.I32_OR)
                    .if_();
            ctx.pushBlock("for_is_iter");
            c.localGet(srcLocal).localSet(itLocal);
            c.else_();
            c.localGet(srcLocal).refTest(ts.arrayBaseType).if_();
            ctx.pushBlock("for_is_arr");
            var savedVars = new java.util.HashMap<>(ctx.vars);
            emitForOverArray(f, srcLocal, breakDepth, resKind, resLocal, line);
            ctx.vars.clear();
            ctx.vars.putAll(savedVars);
            if (!discard) {
                c.localGet(resLocal);
            }
            c.br(ctx.relDepth(breakDepth));
            c.else_();
            if (kind == LoweringTargets.ForKind.DYNAMIC_UNION) {
                // A union can hold Babble iterables and iterators: call iterator() only on an
                // object that has one, and iterate over any other directly (Members.hasMember on
                // the JVM).
                emitHasMember(srcLocal, "iterator");
                c.if_();
                ctx.pushBlock("for_has_iterator");
                emitCallZeroArgMember(srcLocal, "iterator", line);
                c.localSet(itLocal);
                c.else_();
                c.localGet(srcLocal).localSet(itLocal);
                ctx.popBlock();
                c.end();
            } else {
                // Babble iterable: call src.iterator() via VTable getMemberFn or direct method
                emitCallZeroArgMember(srcLocal, "iterator", line);
                c.localSet(itLocal);
            }
            for (int i = 0; i < 6; i++) {
                ctx.popBlock();
                c.end();
            }

            emitForOverIterator(f, itLocal, breakDepth, resKind, resLocal, line);
        }

        if (!discard) {
            c.localGet(resLocal);
        }
        ctx.popBlock();
        c.end(); // end for_brk
        ctx.stackKind = resKind;
    }

    /** The loop's result local, initialized to its default; {@code -1} when it is discarded. */
    private int newResultLocal(PrimitiveKind resKind, boolean discard) {
        if (discard) {
            return -1;
        }
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        int resLocal = ctx.newLocal("$forRes", ts.valTypeFor(resKind));
        ts.emitDefaultValue(ctx.code, ts.valTypeFor(resKind));
        ctx.code.localSet(resLocal);
        return resLocal;
    }

    private void openResultBlock(PrimitiveKind resKind, boolean discard) {
        if (discard) {
            fe.ctx().code.block();
        } else {
            fe.ctx().code.block(ts.valTypeFor(resKind));
        }
    }

    private void emitCountedRangeFor(
            HirExpr.For f, PrimitiveKind resKind, boolean discard, int line) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        HirExpr.CountedRangeLoop cr = f.countedRange();
        PrimitiveKind rk = cr.elemKind();
        boolean isLong = rk == PrimitiveKind.LONG;
        WasmValType loopType = isLong ? WasmValType.I64 : WasmValType.I32;
        PrimitiveKind loopKind = isLong ? PrimitiveKind.LONG : PrimitiveKind.INT;

        int startLocal = ctx.newLocal("$rStart", loopType);
        int endLocal = ctx.newLocal("$rEnd", loopType);
        fe.emitAs(cr.start(), rk);
        c.localSet(startLocal);
        fe.emitAs(cr.end(), rk);
        c.localSet(endLocal);

        long constStep = -1L;
        int stepLocal = -1;
        if (cr.step() == null) {
            constStep = 1L;
        } else if (cr.step() instanceof HirExpr.Const sc
                && sc.value() instanceof Number sn
                && sn.longValue() > 0L) {
            constStep = isLong ? sn.longValue() : sn.intValue();
        } else {
            stepLocal = ctx.newLocal("$rStep", loopType);
            fe.emitAs(cr.step(), loopKind);
            if (!WasmFuncEmitter.isProvenPositiveScalar(cr.step())) {
                c.i32Const(line)
                        .call(isLong ? ranges.fnValidateStepLong : ranges.fnValidateStepInt);
            }
            c.localSet(stepLocal);
        }

        int resLocal = newResultLocal(resKind, discard);

        int breakDepth = ctx.pushBlock("for_brk");
        openResultBlock(resKind, discard);

        // Empty range guard
        c.localGet(startLocal).localGet(endLocal);
        if (isLong) {
            c.op(cr.inclusive() ? WasmInstr.SimpleOp.I64_LE_S : WasmInstr.SimpleOp.I64_LT_S);
        } else {
            c.op(cr.inclusive() ? WasmInstr.SimpleOp.I32_LE_S : WasmInstr.SimpleOp.I32_LT_S);
        }
        c.if_();
        ctx.pushBlock("for_rng_nonempty");

        int lastLocal = ctx.newLocal("$rLast", loopType);
        if (constStep == 1L) {
            if (cr.inclusive()) {
                c.localGet(endLocal).localSet(lastLocal);
            } else if (isLong) {
                c.localGet(endLocal)
                        .i64Const(1L)
                        .op(WasmInstr.SimpleOp.I64_SUB)
                        .localSet(lastLocal);
            } else {
                c.localGet(endLocal).i32Const(1).op(WasmInstr.SimpleOp.I32_SUB).localSet(lastLocal);
            }
        } else {
            c.localGet(startLocal).localGet(endLocal).i32Const(cr.inclusive() ? 1 : 0);
            emitRangeStepValue(c, stepLocal, constStep, isLong);
            c.call(isLong ? ranges.fnLastLong : ranges.fnLastInt).localSet(lastLocal);
        }

        int idxLocal = ctx.newLocal("$rIdx", loopType);
        int stopLocal = cr.descending() ? startLocal : lastLocal;
        c.localGet(cr.descending() ? lastLocal : startLocal).localSet(idxLocal);

        int loopDepth = ctx.pushBlock("for_rng_loop");
        c.loop();

        int contStepDepth = ctx.pushBlock("for_rng_cont");
        c.block();

        emitBindForLoopVar(
                f,
                () -> {
                    c.localGet(idxLocal);
                    ctx.stackKind = rk;
                },
                line);

        ctx.loops.push(
                new WasmFuncEmitter.LoopFrame(breakDepth, contStepDepth, resKind, resLocal < 0));
        try {
            emitForBody(f, resLocal, resKind);
        } finally {
            ctx.loops.pop();
        }

        ctx.popBlock();
        c.end(); // end for_rng_cont

        // Exit if idx == stop (overflow-safe)
        c.localGet(idxLocal)
                .localGet(stopLocal)
                .op(isLong ? WasmInstr.SimpleOp.I64_NE : WasmInstr.SimpleOp.I32_NE)
                .if_();
        ctx.pushBlock("for_rng_step");
        c.localGet(idxLocal);
        emitRangeStepValue(c, stepLocal, constStep, isLong);
        if (isLong) {
            c.op(cr.descending() ? WasmInstr.SimpleOp.I64_SUB : WasmInstr.SimpleOp.I64_ADD);
        } else {
            c.op(cr.descending() ? WasmInstr.SimpleOp.I32_SUB : WasmInstr.SimpleOp.I32_ADD);
        }
        c.localSet(idxLocal);
        c.br(ctx.relDepth(loopDepth));
        ctx.popBlock();
        c.end(); // end step if

        ctx.popBlock();
        c.end(); // end loop

        ctx.popBlock();
        c.end(); // end nonempty if

        if (!discard) {
            c.localGet(resLocal);
        }
        ctx.popBlock();
        c.end(); // end for_brk
        ctx.stackKind = resKind;
    }

    private static void emitRangeStepValue(
            WasmCodeBuilder c, int stepLocal, long constStep, boolean isLong) {
        if (stepLocal >= 0) {
            c.localGet(stepLocal);
        } else if (isLong) {
            c.i64Const(constStep);
        } else {
            c.i32Const((int) constStep);
        }
    }

    private void emitForOverArray(
            HirExpr.For f,
            int arrAnyLocal,
            int breakDepth,
            PrimitiveKind resKind,
            int resLocal,
            int line) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int idxLocal = ctx.newLocal("$forIdx", WasmValType.I32);
        int lenLocal = ctx.newLocal("$forLen", WasmValType.I32);

        // Compute length across all array wrapper types
        c.localGet(arrAnyLocal)
                .refCast(ts.arrayBaseType)
                .call(arrays.fnArraySize)
                .localSet(lenLocal);
        c.i32Const(0).localSet(idxLocal);

        int loopDepth = ctx.pushBlock("for_arr_loop");
        c.loop();
        c.localGet(idxLocal).localGet(lenLocal).op(WasmInstr.SimpleOp.I32_LT_S).if_();
        ctx.pushBlock("for_arr_if");

        // Prepare loop body continue target: continue increments idx and loops back!
        int contStepDepth = ctx.pushBlock("for_arr_cont");
        c.block();

        // Bind element into f.loopVar()
        emitBindForLoopVar(
                f,
                () -> {
                    PrimitiveKind vk = f.loopVar().primitiveKind();
                    if (vk == PrimitiveKind.INT) {
                        emitArrayElementFastPath(
                                c,
                                arrAnyLocal,
                                idxLocal,
                                line,
                                ts.intArrayType,
                                ts.i32ArrType,
                                WasmValType.I32,
                                rt.fnUnboxInt);
                        ctx.stackKind = PrimitiveKind.INT;
                    } else if (vk == PrimitiveKind.DOUBLE) {
                        emitArrayElementFastPath(
                                c,
                                arrAnyLocal,
                                idxLocal,
                                line,
                                ts.doubleArrayType,
                                ts.f64ArrType,
                                WasmValType.F64,
                                rt.fnUnboxDouble);
                        ctx.stackKind = PrimitiveKind.DOUBLE;
                    } else {
                        c.localGet(arrAnyLocal)
                                .refCast(ts.arrayBaseType)
                                .localGet(idxLocal)
                                .i32Const(line)
                                .call(arrays.fnArrayGetBoxed);
                        ctx.stackKind = PrimitiveKind.NONE;
                    }
                },
                line);

        ctx.loops.push(
                new WasmFuncEmitter.LoopFrame(breakDepth, contStepDepth, resKind, resLocal < 0));
        try {
            emitForBody(f, resLocal, resKind);
        } finally {
            ctx.loops.pop();
        }

        ctx.popBlock();
        c.end(); // end for_arr_cont
        c.localGet(idxLocal).i32Const(1).op(WasmInstr.SimpleOp.I32_ADD).localSet(idxLocal);
        c.br(ctx.relDepth(loopDepth));

        ctx.popBlock();
        c.end(); // end if
        ctx.popBlock();
        c.end(); // end loop
    }

    private void emitArrayElementFastPath(
            WasmCodeBuilder c,
            int arrAnyLocal,
            int idxLocal,
            int line,
            int wrapperType,
            int rawArrType,
            WasmValType valType,
            int unboxFn) {
        c.localGet(arrAnyLocal)
                .refTest(wrapperType)
                .if_(valType)
                .localGet(arrAnyLocal)
                .refCast(wrapperType)
                .structGet(wrapperType, 1)
                .localGet(idxLocal)
                .arrayGet(rawArrType)
                .else_()
                .localGet(arrAnyLocal)
                .refCast(ts.arrayBaseType)
                .localGet(idxLocal)
                .i32Const(line)
                .call(arrays.fnArrayGetBoxed)
                .i32Const(line)
                .call(unboxFn)
                .end();
    }

    private void emitForOverIterator(
            HirExpr.For f,
            int itLocal,
            int breakDepth,
            PrimitiveKind resKind,
            int resLocal,
            int line) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;

        int loopDepth = ctx.pushBlock("for_it_loop");
        c.loop();

        emitIteratorHasNext(itLocal, line);
        c.if_();
        ctx.pushBlock("for_it_if");

        // Bind element via next()
        emitBindForLoopVar(
                f,
                () -> {
                    emitIteratorNext(itLocal, line);
                    ctx.stackKind = PrimitiveKind.NONE;
                },
                line);

        ctx.loops.push(new WasmFuncEmitter.LoopFrame(breakDepth, loopDepth, resKind, resLocal < 0));
        try {
            emitForBody(f, resLocal, resKind);
        } finally {
            ctx.loops.pop();
        }
        c.br(ctx.relDepth(loopDepth));

        ctx.popBlock();
        c.end(); // end if
        ctx.popBlock();
        c.end(); // end loop
    }

    private void emitBindForLoopVar(HirExpr.For f, Runnable emitElement, int line) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        // Allocate a fresh capture cell per iteration when loopVar is captured by a closure!
        HirVar lv = f.loopVar();
        if (lv.cell()) {
            ctx.vars.remove(lv.id());
        }
        fe.allocateLocalVar(lv);
        for (HirVar v : f.bodyDeclaredVars()) {
            if (v.id() != lv.id()) {
                if (v.cell()) {
                    ctx.vars.remove(v.id());
                }
                fe.allocateLocalVar(v);
            }
        }
        WasmFuncEmitter.VarSlot slot = ctx.vars.get(lv.id());
        emitElement.run();
        // The element's recorded widening, as the JVM LoopEmitter applies it: a boxed loop
        // variable (for x: long | double) has no primitive slot kind to convert to.
        fe.widenStackRank(f.meta().wideningRank(), line);
        fe.convertStack(ctx.stackKind, slot.kind(), line);
        fe.storeVarSlotAndKeep(slot, true);
        ctx.code.drop();
    }

    private void emitForBody(HirExpr.For f, int resLocal, PrimitiveKind resKind) {
        if (resLocal < 0) {
            for (HirExpr stmt : f.body()) {
                fe.emitVoid(stmt);
            }
            return;
        }
        fe.emitStmtList(f.body(), resKind);
        fe.ctx().code.localSet(resLocal);
    }

    // ---------------------------------------------------------------- Shared iterator helpers

    /**
     * Emits {@code it.hasNext() -> i32} for {@code $CollectionIter}, {@code $RangeIter}, or Babble.
     */
    void emitIteratorHasNext(int itLocal, int line) {
        WasmCodeBuilder c = fe.ctx().code;
        c.localGet(itLocal)
                .refTest(ts.collectionIterType)
                .if_(WasmValType.I32)
                .localGet(itLocal)
                .refCast(ts.collectionIterType)
                .call(cols.fnIterHasNext)
                .else_()
                .localGet(itLocal)
                .refTest(ts.rangeIterType)
                .if_(WasmValType.I32)
                .localGet(itLocal)
                .refCast(ts.rangeIterType)
                .call(ranges.fnRangeIterHasNext)
                .else_();
        emitCallZeroArgMember(itLocal, "hasNext", line);
        c.call(rt.fnTruth).end().end();
    }

    /**
     * Emits {@code it.next() -> anyref} for {@code $CollectionIter}, {@code $RangeIter}, or Babble.
     */
    void emitIteratorNext(int itLocal, int line) {
        WasmCodeBuilder c = fe.ctx().code;
        c.localGet(itLocal)
                .refTest(ts.collectionIterType)
                .if_(ts.anyRef())
                .localGet(itLocal)
                .refCast(ts.collectionIterType)
                .i32Const(line)
                .call(cols.fnIterNext)
                .else_()
                .localGet(itLocal)
                .refTest(ts.rangeIterType)
                .if_(ts.anyRef())
                .localGet(itLocal)
                .refCast(ts.rangeIterType)
                .i32Const(line)
                .call(ranges.fnRangeIterNext)
                .else_();
        emitCallZeroArgMember(itLocal, "next", line);
        c.end().end();
    }

    /**
     * Pushes whether the value in {@code recvLocal} is a Babble object with a member named {@code
     * name} (a field, a method, or an inherited interface default). The program is closed-world, so
     * the test compares the object's class id with those of the classes that have the member.
     */
    void emitHasMember(int recvLocal, String name) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        java.util.List<Integer> classIds = new java.util.ArrayList<>();
        for (WasmObjectSystem.ClassInfo ci : objects.allClasses()) {
            if (hasMember(ci, name)) {
                classIds.add(ci.classId);
            }
        }
        if (classIds.isEmpty()) {
            c.i32Const(0);
            return;
        }
        int classId = ctx.newLocal("$classId", WasmValType.I32);
        c.localGet(recvLocal).refTest(ts.objectType).if_(WasmValType.I32);
        c.localGet(recvLocal)
                .refCast(ts.objectType)
                .structGet(ts.objectType, 0)
                .structGet(ts.vtableType, 0)
                .localSet(classId);
        c.i32Const(0);
        for (int id : classIds) {
            c.localGet(classId)
                    .i32Const(id)
                    .op(WasmInstr.SimpleOp.I32_EQ)
                    .op(WasmInstr.SimpleOp.I32_OR);
        }
        c.else_().i32Const(0).end();
    }

    private static boolean hasMember(WasmObjectSystem.ClassInfo ci, String name) {
        for (int i = 0; i < ci.shape.memberCount(); i++) {
            if (name.equals(ci.shape.member(i))) {
                return true;
            }
        }
        java.util.List<Integer> overloads = ci.hir.overloadMethodFunctionIds().get(name);
        return ci.hir.methodFunctionIds().containsKey(name)
                || (overloads != null && !overloads.isEmpty());
    }

    void emitCallZeroArgMember(int recvLocal, String memberName, int line) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int fnTmp = ctx.newLocal("$itFn", WasmValType.refNull(ts.fnBaseType));
        c.localGet(recvLocal).refTest(ts.objectType).op(WasmInstr.SimpleOp.I32_EQZ).if_();
        rt.emitStringLit(c, "Expected iterable/iterator with ." + memberName + "()");
        c.i32Const(line).call(rt.fnThrowMsg).unreachable().end();

        c.localGet(recvLocal).refCast(ts.objectType);
        rt.emitStringLit(c, memberName);
        c.localGet(recvLocal)
                .refCast(ts.objectType)
                .structGet(ts.objectType, 0)
                .structGet(ts.vtableType, 9)
                .refAsNonNull()
                .callRef(ts.getMemFnSigType)
                .refCast(ts.fnBaseType)
                .localTee(fnTmp)
                .refAsNonNull()
                .arrayNewFixed(ts.anyArrType, 0)
                .refNull(ts.anyArrType)
                .localGet(fnTmp)
                .refAsNonNull()
                .structGet(ts.fnBaseType, 0)
                .callRef(ts.genericCallSigType);
    }
}
