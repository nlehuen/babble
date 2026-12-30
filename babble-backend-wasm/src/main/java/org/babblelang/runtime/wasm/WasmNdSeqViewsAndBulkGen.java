package org.babblelang.runtime.wasm;

import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmInstr.SimpleOp;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;

/**
 * Emits multi-axis {@code slice}, structural view ({@code sliceAxis}, {@code select}, {@code
 * transpose}, {@code permute}, {@code flattenView}, {@code reshapeView}, {@code splitAt}, {@code
 * chunks}), and bulk ({@code fill}, {@code copyOf}, {@code copyTo}, {@code toArray}) WasmGC bodies
 * on behalf of {@link WasmNdSeqOpsGen} ({@code BIP108}).
 */
final class WasmNdSeqViewsAndBulkGen {
    private static final int ND_BACK = WasmNdSeqOpsGen.ND_BACK;
    private static final int ND_SH = WasmNdSeqOpsGen.ND_SH;
    private static final int NSL_BACK = WasmNdSeqOpsGen.NSL_BACK;
    private static final int NSL_OFF = WasmNdSeqOpsGen.NSL_OFF;
    private static final int NSL_SH = WasmNdSeqOpsGen.NSL_SH;
    private static final int NSL_ST = WasmNdSeqOpsGen.NSL_ST;
    private static final int NSL_CONTIG = WasmNdSeqOpsGen.NSL_CONTIG;

    private final WasmNdSeqOpsGen owner;
    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;
    private final WasmArrayOpsGen arrays;
    private final WasmCollectionOpsGen cols;
    private final WasmSliceOpsGen slices;
    private final WasmTensorCoreGen tensorCore;
    private final WasmNdSeqBlasGen ndBlas;

    WasmNdSeqViewsAndBulkGen(
            WasmNdSeqOpsGen owner,
            WasmTypeSystem ts,
            WasmRuntimeGen rt,
            WasmArrayOpsGen arrays,
            WasmCollectionOpsGen cols,
            WasmSliceOpsGen slices,
            WasmTensorCoreGen tensorCore,
            WasmNdSeqBlasGen ndBlas) {
        this.owner = owner;
        this.ts = ts;
        this.rt = rt;
        this.arrays = arrays;
        this.cols = cols;
        this.slices = slices;
        this.tensorCore = tensorCore;
        this.ndBlas = ndBlas;
    }

    void emitSliceMulti(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int ns = fn.addLocal("ns", WasmValType.refNull(ts.ndSliceType), 3);
        int sh = fn.addLocal("sh", WasmValType.refNull(ts.i32ArrType), 3);
        int st = fn.addLocal("st", WasmValType.refNull(ts.i32ArrType), 3);
        int rank = fn.addLocal("rank", WasmValType.I32, 3);
        int kept = fn.addLocal("kept", WasmValType.I32, 3);
        int k = fn.addLocal("k", WasmValType.I32, 3);
        int outAx = fn.addLocal("outAx", WasmValType.I32, 3);
        int sel = fn.addLocal("sel", ts.anyRef(), 3);
        int idx = fn.addLocal("idx", WasmValType.I32, 3);
        int bound = fn.addLocal("bound", WasmValType.I32, 3);
        int newOff = fn.addLocal("newOff", WasmValType.I32, 3);
        int newSh = fn.addLocal("newSh", WasmValType.refNull(ts.i32ArrType), 3);
        int newSt = fn.addLocal("newSt", WasmValType.refNull(ts.i32ArrType), 3);
        int rng3 = fn.addLocal("rng3", WasmValType.refNull(ts.i32ArrType), 3);

        c.localGet(0).localGet(2).call(owner.fnToNdSliceNorm).localSet(ns);
        c.localGet(ns).refAsNonNull().structGet(ts.ndSliceType, NSL_SH).localSet(sh);
        c.localGet(ns).refAsNonNull().structGet(ts.ndSliceType, NSL_ST).localSet(st);
        c.localGet(sh)
                .refAsNonNull()
                .arrayLen()
                .localTee(rank)
                .localGet(1)
                .arrayLen()
                .op(SimpleOp.I32_NE)
                .if_();
        owner.emitThrowJava(
                c, "java.lang.IllegalArgumentException: slice selector count mismatch", 2);
        c.end();

        c.i32Const(0).localSet(kept);
        c.i32Const(0).localSet(k);
        c.block().loop();
        c.localGet(k).localGet(rank).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(1).localGet(k).arrayGet(ts.anyArrType).localTee(sel);
        c.refIsNull().localGet(sel).refTest(ts.rangeBaseType).op(SimpleOp.I32_OR).if_();
        c.localGet(kept).i32Const(1).op(SimpleOp.I32_ADD).localSet(kept);
        c.end();
        c.localGet(k).i32Const(1).op(SimpleOp.I32_ADD).localSet(k);
        c.br(0).end().end();

        c.localGet(kept).op(SimpleOp.I32_EQZ).if_();
        owner.emitThrowJava(
                c, "java.lang.IllegalArgumentException: slice must keep at least one axis", 2);
        c.end();

        c.localGet(kept).arrayNewDefault(ts.i32ArrType).localSet(newSh);
        c.localGet(kept).arrayNewDefault(ts.i32ArrType).localSet(newSt);
        c.i32Const(3).arrayNewDefault(ts.i32ArrType).localSet(rng3);
        c.localGet(ns).refAsNonNull().structGet(ts.ndSliceType, NSL_OFF).localSet(newOff);
        c.i32Const(0).localSet(outAx);
        c.i32Const(0).localSet(k);
        c.block().loop();
        c.localGet(k).localGet(rank).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(1).localGet(k).arrayGet(ts.anyArrType).localSet(sel);
        c.localGet(sh).refAsNonNull().localGet(k).arrayGet(ts.i32ArrType).localSet(bound);
        c.localGet(sel)
                .refIsNull()
                .localGet(sel)
                .refTest(ts.rangeBaseType)
                .op(SimpleOp.I32_OR)
                .if_();
        c.localGet(sel)
                .localGet(bound)
                .localGet(rng3)
                .refAsNonNull()
                .localGet(2)
                .call(owner.fnParseRange);
        c.localGet(newOff)
                .localGet(rng3)
                .refAsNonNull()
                .i32Const(0)
                .arrayGet(ts.i32ArrType)
                .localGet(st)
                .refAsNonNull()
                .localGet(k)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localSet(newOff);
        c.localGet(newSh)
                .refAsNonNull()
                .localGet(outAx)
                .localGet(rng3)
                .refAsNonNull()
                .i32Const(1)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(newSt)
                .refAsNonNull()
                .localGet(outAx)
                .localGet(st)
                .refAsNonNull()
                .localGet(k)
                .arrayGet(ts.i32ArrType)
                .localGet(rng3)
                .refAsNonNull()
                .i32Const(2)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I32_MUL)
                .arraySet(ts.i32ArrType);
        c.localGet(outAx).i32Const(1).op(SimpleOp.I32_ADD).localSet(outAx);
        c.else_();
        c.localGet(sel).localGet(2).call(rt.unboxFuncFor(PrimitiveKind.INT)).localSet(idx);
        c.localGet(idx).localGet(bound).localGet(2).call(arrays.fnCheckBounds);
        c.localGet(newOff)
                .localGet(idx)
                .localGet(st)
                .refAsNonNull()
                .localGet(k)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localSet(newOff);
        c.end();
        c.localGet(k).i32Const(1).op(SimpleOp.I32_ADD).localSet(k);
        c.br(0).end().end();

        c.localGet(ns)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_BACK)
                .localGet(newSh)
                .refAsNonNull()
                .call(tensorCore.fnTotalSize)
                .op(SimpleOp.I32_EQZ)
                .if_(WasmValType.I32)
                .i32Const(0)
                .else_()
                .localGet(newOff)
                .end()
                .localGet(newSh)
                .refAsNonNull()
                .localGet(newSt)
                .refAsNonNull()
                .localGet(newSh)
                .refAsNonNull()
                .localGet(newSt)
                .refAsNonNull()
                .call(owner.fnIsContig32)
                .structNew(ts.ndSliceType)
                .call(owner.fnCollapseRank1);
    }

    void emitSliceAxis(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int ns = fn.addLocal("ns", WasmValType.refNull(ts.ndSliceType), 4);
        int sh = fn.addLocal("sh", WasmValType.refNull(ts.i32ArrType), 4);
        int st = fn.addLocal("st", WasmValType.refNull(ts.i32ArrType), 4);
        int ax = fn.addLocal("ax", WasmValType.I32, 4);
        int rng3 = fn.addLocal("rng3", WasmValType.refNull(ts.i32ArrType), 4);
        int newOff = fn.addLocal("newOff", WasmValType.I32, 4);

        c.localGet(0).localGet(3).call(owner.fnToNdSliceNorm).localSet(ns);
        c.localGet(ns)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_SH)
                .call(tensorCore.fnCloneI32Arr)
                .localSet(sh);
        c.localGet(ns)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_ST)
                .call(tensorCore.fnCloneI32Arr)
                .localSet(st);
        c.localGet(1)
                .localGet(sh)
                .refAsNonNull()
                .arrayLen()
                .localGet(3)
                .call(owner.fnNormalizeAxis)
                .localSet(ax);
        c.localGet(2).refIsNull().if_();
        c.localGet(ns).refAsNonNull().call(owner.fnCollapseRank1).return_().end();

        c.i32Const(3).arrayNewDefault(ts.i32ArrType).localSet(rng3);
        c.localGet(2)
                .localGet(sh)
                .refAsNonNull()
                .localGet(ax)
                .arrayGet(ts.i32ArrType)
                .localGet(rng3)
                .refAsNonNull()
                .localGet(3)
                .call(owner.fnParseRange);
        c.localGet(ns)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_OFF)
                .localGet(rng3)
                .refAsNonNull()
                .i32Const(0)
                .arrayGet(ts.i32ArrType)
                .localGet(st)
                .refAsNonNull()
                .localGet(ax)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localSet(newOff);
        c.localGet(sh)
                .refAsNonNull()
                .localGet(ax)
                .localGet(rng3)
                .refAsNonNull()
                .i32Const(1)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(st)
                .refAsNonNull()
                .localGet(ax)
                .localGet(st)
                .refAsNonNull()
                .localGet(ax)
                .arrayGet(ts.i32ArrType)
                .localGet(rng3)
                .refAsNonNull()
                .i32Const(2)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I32_MUL)
                .arraySet(ts.i32ArrType);

        c.localGet(ns)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_BACK)
                .localGet(sh)
                .refAsNonNull()
                .call(tensorCore.fnTotalSize)
                .op(SimpleOp.I32_EQZ)
                .if_(WasmValType.I32)
                .i32Const(0)
                .else_()
                .localGet(newOff)
                .end()
                .localGet(sh)
                .refAsNonNull()
                .localGet(st)
                .refAsNonNull()
                .localGet(sh)
                .refAsNonNull()
                .localGet(st)
                .refAsNonNull()
                .call(owner.fnIsContig32)
                .structNew(ts.ndSliceType)
                .call(owner.fnCollapseRank1);
    }

    void emitSelect(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int ns = fn.addLocal("ns", WasmValType.refNull(ts.ndSliceType), 4);
        int sh = fn.addLocal("sh", WasmValType.refNull(ts.i32ArrType), 4);
        int st = fn.addLocal("st", WasmValType.refNull(ts.i32ArrType), 4);
        int rank = fn.addLocal("rank", WasmValType.I32, 4);
        int ax = fn.addLocal("ax", WasmValType.I32, 4);
        int newOff = fn.addLocal("newOff", WasmValType.I32, 4);
        int newSh = fn.addLocal("newSh", WasmValType.refNull(ts.i32ArrType), 4);
        int newSt = fn.addLocal("newSt", WasmValType.refNull(ts.i32ArrType), 4);
        int d = fn.addLocal("d", WasmValType.I32, 4);
        int j = fn.addLocal("j", WasmValType.I32, 4);

        c.localGet(0).localGet(3).call(owner.fnToNdSliceNorm).localSet(ns);
        c.localGet(ns).refAsNonNull().structGet(ts.ndSliceType, NSL_SH).localSet(sh);
        c.localGet(ns).refAsNonNull().structGet(ts.ndSliceType, NSL_ST).localSet(st);
        c.localGet(sh)
                .refAsNonNull()
                .arrayLen()
                .localTee(rank)
                .i32Const(2)
                .op(SimpleOp.I32_LT_S)
                .if_();
        owner.emitThrowJava(c, "java.lang.IllegalArgumentException: select requires rank >= 2", 3);
        c.end();
        c.localGet(1).localGet(rank).localGet(3).call(owner.fnNormalizeAxis).localSet(ax);
        c.localGet(2)
                .localGet(sh)
                .refAsNonNull()
                .localGet(ax)
                .arrayGet(ts.i32ArrType)
                .localGet(3)
                .call(arrays.fnCheckBounds);
        c.localGet(ns)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_OFF)
                .localGet(2)
                .localGet(st)
                .refAsNonNull()
                .localGet(ax)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localSet(newOff);
        c.localGet(rank)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .arrayNewDefault(ts.i32ArrType)
                .localSet(newSh);
        c.localGet(rank)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .arrayNewDefault(ts.i32ArrType)
                .localSet(newSt);
        c.i32Const(0).localSet(d);
        c.i32Const(0).localSet(j);
        c.block().loop();
        c.localGet(d).localGet(rank).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(d).localGet(ax).op(SimpleOp.I32_NE).if_();
        c.localGet(newSh)
                .refAsNonNull()
                .localGet(j)
                .localGet(sh)
                .refAsNonNull()
                .localGet(d)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(newSt)
                .refAsNonNull()
                .localGet(j)
                .localGet(st)
                .refAsNonNull()
                .localGet(d)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(j).i32Const(1).op(SimpleOp.I32_ADD).localSet(j);
        c.end();
        c.localGet(d).i32Const(1).op(SimpleOp.I32_ADD).localSet(d);
        c.br(0).end().end();

        c.localGet(ns)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_BACK)
                .localGet(newSh)
                .refAsNonNull()
                .call(tensorCore.fnTotalSize)
                .op(SimpleOp.I32_EQZ)
                .if_(WasmValType.I32)
                .i32Const(0)
                .else_()
                .localGet(newOff)
                .end()
                .localGet(newSh)
                .refAsNonNull()
                .localGet(newSt)
                .refAsNonNull()
                .localGet(newSh)
                .refAsNonNull()
                .localGet(newSt)
                .refAsNonNull()
                .call(owner.fnIsContig32)
                .structNew(ts.ndSliceType)
                .call(owner.fnCollapseRank1);
    }

    void emitTransposeLast2(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int ns = fn.addLocal("ns", WasmValType.refNull(ts.ndSliceType), 2);
        c.localGet(0).localGet(1).call(owner.fnToNdSliceNorm).localSet(ns);
        c.localGet(ns).refAsNonNull().structGet(ts.ndSliceType, NSL_SH).arrayLen();
        c.i32Const(2).op(SimpleOp.I32_LT_S).if_();
        owner.emitThrowJava(
                c, "java.lang.IllegalArgumentException: transpose requires rank >= 2", 1);
        c.end();
        c.localGet(ns).i32Const(-2).i32Const(-1).localGet(1).call(owner.fnTransposeAxes);
    }

    void emitTransposeAxes(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int ns = fn.addLocal("ns", WasmValType.refNull(ts.ndSliceType), 4);
        int sh = fn.addLocal("sh", WasmValType.refNull(ts.i32ArrType), 4);
        int st = fn.addLocal("st", WasmValType.refNull(ts.i32ArrType), 4);
        int rank = fn.addLocal("rank", WasmValType.I32, 4);
        int a0 = fn.addLocal("a0", WasmValType.I32, 4);
        int a1 = fn.addLocal("a1", WasmValType.I32, 4);
        int tmp = fn.addLocal("tmp", WasmValType.I32, 4);

        c.localGet(0).localGet(3).call(owner.fnToNdSliceNorm).localSet(ns);
        c.localGet(ns)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_SH)
                .call(tensorCore.fnCloneI32Arr)
                .localSet(sh);
        c.localGet(ns)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_ST)
                .call(tensorCore.fnCloneI32Arr)
                .localSet(st);
        c.localGet(sh).refAsNonNull().arrayLen().localSet(rank);
        c.localGet(1).localGet(rank).localGet(3).call(owner.fnNormalizeAxis).localSet(a0);
        c.localGet(2).localGet(rank).localGet(3).call(owner.fnNormalizeAxis).localSet(a1);
        c.localGet(a0).localGet(a1).op(SimpleOp.I32_EQ).if_();
        c.localGet(ns).refAsNonNull().call(owner.fnCollapseRank1).return_().end();

        c.localGet(sh).refAsNonNull().localGet(a0).arrayGet(ts.i32ArrType).localSet(tmp);
        c.localGet(sh)
                .refAsNonNull()
                .localGet(a0)
                .localGet(sh)
                .refAsNonNull()
                .localGet(a1)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(sh).refAsNonNull().localGet(a1).localGet(tmp).arraySet(ts.i32ArrType);

        c.localGet(st).refAsNonNull().localGet(a0).arrayGet(ts.i32ArrType).localSet(tmp);
        c.localGet(st)
                .refAsNonNull()
                .localGet(a0)
                .localGet(st)
                .refAsNonNull()
                .localGet(a1)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(st).refAsNonNull().localGet(a1).localGet(tmp).arraySet(ts.i32ArrType);

        c.localGet(ns)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_BACK)
                .localGet(ns)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_OFF)
                .localGet(sh)
                .refAsNonNull()
                .localGet(st)
                .refAsNonNull()
                .localGet(sh)
                .refAsNonNull()
                .localGet(st)
                .refAsNonNull()
                .call(owner.fnIsContig32)
                .structNew(ts.ndSliceType)
                .call(owner.fnCollapseRank1);
    }

    void emitPermute(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int ns = fn.addLocal("ns", WasmValType.refNull(ts.ndSliceType), 3);
        int sh = fn.addLocal("sh", WasmValType.refNull(ts.i32ArrType), 3);
        int st = fn.addLocal("st", WasmValType.refNull(ts.i32ArrType), 3);
        int rank = fn.addLocal("rank", WasmValType.I32, 3);
        int seen = fn.addLocal("seen", WasmValType.refNull(ts.i8ArrType), 3);
        int newSh = fn.addLocal("newSh", WasmValType.refNull(ts.i32ArrType), 3);
        int newSt = fn.addLocal("newSt", WasmValType.refNull(ts.i32ArrType), 3);
        int i = fn.addLocal("i", WasmValType.I32, 3);
        int p = fn.addLocal("p", WasmValType.I32, 3);

        c.localGet(0).localGet(2).call(owner.fnToNdSliceNorm).localSet(ns);
        c.localGet(ns).refAsNonNull().structGet(ts.ndSliceType, NSL_SH).localSet(sh);
        c.localGet(ns).refAsNonNull().structGet(ts.ndSliceType, NSL_ST).localSet(st);
        c.localGet(sh)
                .refAsNonNull()
                .arrayLen()
                .localTee(rank)
                .localGet(1)
                .arrayLen()
                .op(SimpleOp.I32_NE)
                .if_();
        owner.emitThrowJava(c, "java.lang.IllegalArgumentException: permute rank mismatch", 2);
        c.end();
        c.localGet(rank).arrayNewDefault(ts.i8ArrType).localSet(seen);
        c.localGet(rank).arrayNewDefault(ts.i32ArrType).localSet(newSh);
        c.localGet(rank).arrayNewDefault(ts.i32ArrType).localSet(newSt);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(rank).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(1)
                .localGet(i)
                .arrayGet(ts.i32ArrType)
                .localGet(rank)
                .localGet(2)
                .call(owner.fnNormalizeAxis)
                .localSet(p);
        c.localGet(seen).refAsNonNull().localGet(p).arrayGetU(ts.i8ArrType).if_();
        owner.emitThrowJava(c, "java.lang.IllegalArgumentException: Duplicate axis in permute", 2);
        c.end();
        c.localGet(seen).refAsNonNull().localGet(p).i32Const(1).arraySet(ts.i8ArrType);
        c.localGet(newSh)
                .refAsNonNull()
                .localGet(i)
                .localGet(sh)
                .refAsNonNull()
                .localGet(p)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(newSt)
                .refAsNonNull()
                .localGet(i)
                .localGet(st)
                .refAsNonNull()
                .localGet(p)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();

        c.localGet(ns)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_BACK)
                .localGet(ns)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_OFF)
                .localGet(newSh)
                .refAsNonNull()
                .localGet(newSt)
                .refAsNonNull()
                .localGet(newSh)
                .refAsNonNull()
                .localGet(newSt)
                .refAsNonNull()
                .call(owner.fnIsContig32)
                .structNew(ts.ndSliceType)
                .call(owner.fnCollapseRank1);
    }

    void emitFlattenView(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int ns = fn.addLocal("ns", WasmValType.refNull(ts.ndSliceType), 4);
        int sh = fn.addLocal("sh", WasmValType.refNull(ts.i32ArrType), 4);
        int st = fn.addLocal("st", WasmValType.refNull(ts.i32ArrType), 4);
        int rank = fn.addLocal("rank", WasmValType.I32, 4);
        int s = fn.addLocal("s", WasmValType.I32, 4);
        int e = fn.addLocal("e", WasmValType.I32, 4);
        int prod = fn.addLocal("prod", WasmValType.I32, 4);
        int baseSt = fn.addLocal("baseSt", WasmValType.I32, 4);
        int cur = fn.addLocal("cur", WasmValType.I32, 4);
        int i = fn.addLocal("i", WasmValType.I32, 4);
        int d = fn.addLocal("d", WasmValType.I32, 4);
        int newRank = fn.addLocal("newRank", WasmValType.I32, 4);
        int newSh = fn.addLocal("newSh", WasmValType.refNull(ts.i32ArrType), 4);
        int newSt = fn.addLocal("newSt", WasmValType.refNull(ts.i32ArrType), 4);
        int pos = fn.addLocal("pos", WasmValType.I32, 4);

        c.localGet(0).localGet(3).call(owner.fnToNdSliceNorm).localSet(ns);
        c.localGet(ns).refAsNonNull().structGet(ts.ndSliceType, NSL_SH).localSet(sh);
        c.localGet(ns).refAsNonNull().structGet(ts.ndSliceType, NSL_ST).localSet(st);
        c.localGet(sh).refAsNonNull().arrayLen().localSet(rank);
        c.localGet(1).localGet(rank).localGet(3).call(owner.fnNormalizeAxis).localSet(s);
        c.localGet(2).localGet(rank).localGet(3).call(owner.fnNormalizeAxis).localSet(e);
        c.localGet(s).localGet(e).op(SimpleOp.I32_GT_S).if_();
        owner.emitThrowJava(c, "java.lang.IllegalArgumentException: flattenView start > end", 3);
        c.end();

        c.localGet(s)
                .op(SimpleOp.I32_EQZ)
                .localGet(e)
                .localGet(rank)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_AND)
                .if_();
        c.localGet(ns)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_CONTIG)
                .op(SimpleOp.I32_EQZ)
                .if_();
        owner.emitThrowJava(
                c, "java.lang.IllegalStateException: flattenView requires a contiguous slice", 3);
        c.end();
        c.localGet(sh).refAsNonNull().call(tensorCore.fnTotalSize).localSet(prod);
        c.localGet(ns)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_BACK)
                .localGet(prod)
                .op(SimpleOp.I32_EQZ)
                .if_(WasmValType.I32)
                .i32Const(0)
                .else_()
                .localGet(ns)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_OFF)
                .end()
                .localGet(prod)
                .i32Const(1)
                .structNew(ts.sliceType)
                .return_()
                .end();

        c.i32Const(1).localSet(prod);
        c.localGet(s).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(e).op(SimpleOp.I32_GT_S).brIf(1);
        c.localGet(prod)
                .localGet(sh)
                .refAsNonNull()
                .localGet(i)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I32_MUL)
                .localSet(prod);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();

        c.localGet(st)
                .refAsNonNull()
                .localGet(e)
                .arrayGet(ts.i32ArrType)
                .localTee(baseSt)
                .localSet(cur);
        c.localGet(prod).i32Const(0).op(SimpleOp.I32_GT_S).if_();
        c.localGet(e).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(s).op(SimpleOp.I32_LT_S).brIf(1);
        c.localGet(sh).refAsNonNull().localGet(i).arrayGet(ts.i32ArrType).localTee(d);
        c.i32Const(1).op(SimpleOp.I32_GT_S).if_();
        c.localGet(st)
                .refAsNonNull()
                .localGet(i)
                .arrayGet(ts.i32ArrType)
                .localGet(cur)
                .op(SimpleOp.I32_NE)
                .if_();
        owner.emitThrowJava(
                c, "java.lang.IllegalStateException: flattenView requires contiguous axes", 3);
        c.end();
        c.localGet(cur).localGet(d).op(SimpleOp.I32_MUL).localSet(cur);
        c.end();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_SUB).localSet(i);
        c.br(0).end().end();
        c.end();

        c.localGet(rank)
                .localGet(e)
                .localGet(s)
                .op(SimpleOp.I32_SUB)
                .op(SimpleOp.I32_SUB)
                .localTee(newRank)
                .arrayNewDefault(ts.i32ArrType)
                .localSet(newSh);
        c.localGet(newRank).arrayNewDefault(ts.i32ArrType).localSet(newSt);
        c.i32Const(0).localSet(pos);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(s).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(newSh)
                .refAsNonNull()
                .localGet(pos)
                .localGet(sh)
                .refAsNonNull()
                .localGet(i)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(newSt)
                .refAsNonNull()
                .localGet(pos)
                .localGet(st)
                .refAsNonNull()
                .localGet(i)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(pos).i32Const(1).op(SimpleOp.I32_ADD).localSet(pos);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();

        c.localGet(newSh).refAsNonNull().localGet(pos).localGet(prod).arraySet(ts.i32ArrType);
        c.localGet(newSt).refAsNonNull().localGet(pos).localGet(baseSt).arraySet(ts.i32ArrType);
        c.localGet(pos).i32Const(1).op(SimpleOp.I32_ADD).localSet(pos);

        c.localGet(e).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(rank).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(newSh)
                .refAsNonNull()
                .localGet(pos)
                .localGet(sh)
                .refAsNonNull()
                .localGet(i)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(newSt)
                .refAsNonNull()
                .localGet(pos)
                .localGet(st)
                .refAsNonNull()
                .localGet(i)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(pos).i32Const(1).op(SimpleOp.I32_ADD).localSet(pos);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();

        c.localGet(ns)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_BACK)
                .localGet(newSh)
                .refAsNonNull()
                .call(tensorCore.fnTotalSize)
                .op(SimpleOp.I32_EQZ)
                .if_(WasmValType.I32)
                .i32Const(0)
                .else_()
                .localGet(ns)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_OFF)
                .end()
                .localGet(newSh)
                .refAsNonNull()
                .localGet(newSt)
                .refAsNonNull()
                .localGet(newSh)
                .refAsNonNull()
                .localGet(newSt)
                .refAsNonNull()
                .call(owner.fnIsContig32)
                .structNew(ts.ndSliceType)
                .call(owner.fnCollapseRank1);
    }

    void emitReshapeView(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int ns = fn.addLocal("ns", WasmValType.refNull(ts.ndSliceType), 3);
        int total = fn.addLocal("total", WasmValType.I32, 3);
        int n = fn.addLocal("n", WasmValType.I32, 3);
        int i = fn.addLocal("i", WasmValType.I32, 3);
        int d = fn.addLocal("d", WasmValType.I32, 3);
        int wc = fn.addLocal("wc", WasmValType.I32, 3);
        int known = fn.addLocal("known", WasmValType.I64, 3);
        int res = fn.addLocal("res", WasmValType.refNull(ts.i32ArrType), 3);

        c.localGet(0).localGet(2).call(owner.fnToNdSliceNorm).localSet(ns);
        c.localGet(ns)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_CONTIG)
                .op(SimpleOp.I32_EQZ)
                .if_();
        owner.emitThrowJava(
                c, "java.lang.IllegalStateException: reshapeView requires a contiguous slice", 2);
        c.end();
        c.localGet(ns)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_SH)
                .call(tensorCore.fnTotalSize)
                .localSet(total);
        c.localGet(1).arrayLen().localTee(n).op(SimpleOp.I32_EQZ).if_();
        owner.emitThrowJava(
                c, "java.lang.IllegalArgumentException: reshapeView requires rank >= 1", 2);
        c.end();

        c.i32Const(-1).localSet(wc);
        c.i64Const(1L).localSet(known);
        c.localGet(1).call(tensorCore.fnCloneI32Arr).localSet(res);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(n).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(1).localGet(i).arrayGet(ts.i32ArrType).localTee(d);
        c.i32Const(-1).op(SimpleOp.I32_EQ).if_();
        c.localGet(wc).i32Const(0).op(SimpleOp.I32_GE_S).if_();
        owner.emitThrowJava(
                c,
                "java.lang.IllegalArgumentException: At most one -1 wildcard allowed in reshapeView",
                2);
        c.end();
        c.localGet(i).localSet(wc);
        c.else_();
        c.localGet(d).i32Const(0).op(SimpleOp.I32_LT_S).if_();
        owner.emitThrowJava(
                c, "java.lang.IllegalArgumentException: Negative reshapeView dimension", 2);
        c.end();
        c.localGet(known)
                .localGet(d)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .op(SimpleOp.I64_MUL)
                .localSet(known);
        c.end();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();

        c.localGet(wc).i32Const(0).op(SimpleOp.I32_GE_S).if_();
        c.localGet(known)
                .op(SimpleOp.I64_EQZ)
                .if_(WasmValType.I32)
                .i32Const(1)
                .else_()
                .localGet(total)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .localGet(known)
                .op(SimpleOp.I64_REM_S)
                .i64Const(0L)
                .op(SimpleOp.I64_NE)
                .end()
                .if_();
        owner.emitThrowJava(
                c, "java.lang.IllegalArgumentException: Incompatible reshapeView size", 2);
        c.end();
        c.localGet(res)
                .refAsNonNull()
                .localGet(wc)
                .localGet(total)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .localGet(known)
                .op(SimpleOp.I64_DIV_S)
                .op(SimpleOp.I32_WRAP_I64)
                .arraySet(ts.i32ArrType);
        c.else_();
        c.localGet(known).localGet(total).op(SimpleOp.I64_EXTEND_I32_S).op(SimpleOp.I64_NE).if_();
        owner.emitThrowJava(
                c, "java.lang.IllegalArgumentException: Incompatible reshapeView size", 2);
        c.end();
        c.end();

        c.localGet(ns)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_BACK)
                .localGet(total)
                .op(SimpleOp.I32_EQZ)
                .if_(WasmValType.I32)
                .i32Const(0)
                .else_()
                .localGet(ns)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_OFF)
                .end()
                .localGet(res)
                .refAsNonNull()
                .localGet(res)
                .refAsNonNull()
                .call(owner.fnContigStrides32)
                .i32Const(1)
                .structNew(ts.ndSliceType)
                .call(owner.fnCollapseRank1);
    }

    void emitSplitAt(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int ns = fn.addLocal("ns", WasmValType.refNull(ts.ndSliceType), 4);
        int sh = fn.addLocal("sh", WasmValType.refNull(ts.i32ArrType), 4);
        int ax = fn.addLocal("ax", WasmValType.I32, 4);
        int bound = fn.addLocal("bound", WasmValType.I32, 4);
        int left = fn.addLocal("left", ts.anyRef(), 4);
        int right = fn.addLocal("right", ts.anyRef(), 4);

        c.localGet(0).localGet(3).call(owner.fnToNdSliceNorm).localSet(ns);
        c.localGet(ns).refAsNonNull().structGet(ts.ndSliceType, NSL_SH).localSet(sh);
        c.localGet(1)
                .localGet(sh)
                .refAsNonNull()
                .arrayLen()
                .localGet(3)
                .call(owner.fnNormalizeAxis)
                .localSet(ax);
        c.localGet(sh).refAsNonNull().localGet(ax).arrayGet(ts.i32ArrType).localSet(bound);
        c.localGet(2)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .localGet(2)
                .localGet(bound)
                .op(SimpleOp.I32_GT_S)
                .op(SimpleOp.I32_OR)
                .if_();
        owner.emitThrowJava(
                c, "java.lang.ArrayIndexOutOfBoundsException: Split index out of bounds", 3);
        c.end();

        c.localGet(ns)
                .localGet(ax)
                .i32Const(WasmRangeOpsGen.KIND_INT)
                .i32Const(0)
                .i32Const(0)
                .localGet(2)
                .i32Const(1)
                .i32Const(0)
                .structNew(ts.intRangeType)
                .localGet(3)
                .call(owner.fnSliceAxis)
                .localSet(left);
        c.localGet(ns)
                .localGet(ax)
                .i32Const(WasmRangeOpsGen.KIND_INT)
                .i32Const(0)
                .localGet(2)
                .localGet(bound)
                .i32Const(1)
                .i32Const(0)
                .structNew(ts.intRangeType)
                .localGet(3)
                .call(owner.fnSliceAxis)
                .localSet(right);
        c.localGet(left).localGet(right).arrayNewFixed(ts.anyArrType, 2).structNew(ts.tupleType);
    }

    void emitChunks(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int ns = fn.addLocal("ns", WasmValType.refNull(ts.ndSliceType), 4);
        int sh = fn.addLocal("sh", WasmValType.refNull(ts.i32ArrType), 4);
        int ax = fn.addLocal("ax", WasmValType.I32, 4);
        int bound = fn.addLocal("bound", WasmValType.I32, 4);
        int out = fn.addLocal("out", WasmValType.refNull(ts.listType), 4);
        int pos = fn.addLocal("pos", WasmValType.I32, 4);
        int end = fn.addLocal("end", WasmValType.I32, 4);

        c.localGet(0).localGet(3).call(owner.fnToNdSliceNorm).localSet(ns);
        c.localGet(ns).refAsNonNull().structGet(ts.ndSliceType, NSL_SH).localSet(sh);
        c.localGet(1)
                .localGet(sh)
                .refAsNonNull()
                .arrayLen()
                .localGet(3)
                .call(owner.fnNormalizeAxis)
                .localSet(ax);
        c.localGet(2).i32Const(0).op(SimpleOp.I32_LE_S).if_();
        owner.emitThrowJava(c, "java.lang.IllegalArgumentException: chunkSize must be positive", 3);
        c.end();
        c.localGet(sh).refAsNonNull().localGet(ax).arrayGet(ts.i32ArrType).localSet(bound);
        c.i32Const(4).call(cols.fnListNew).localSet(out);
        c.i32Const(0).localSet(pos);
        c.block().loop();
        c.localGet(pos).localGet(bound).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(pos).localGet(2).op(SimpleOp.I32_ADD).localTee(end);
        c.localGet(bound).op(SimpleOp.I32_GT_S).if_().localGet(bound).localSet(end).end();
        c.localGet(out)
                .refAsNonNull()
                .localGet(ns)
                .localGet(ax)
                .i32Const(WasmRangeOpsGen.KIND_INT)
                .i32Const(0)
                .localGet(pos)
                .localGet(end)
                .i32Const(1)
                .i32Const(0)
                .structNew(ts.intRangeType)
                .localGet(3)
                .call(owner.fnSliceAxis)
                .call(cols.fnListAdd)
                .drop();
        c.localGet(end).localSet(pos);
        c.br(0).end().end();
        c.localGet(out).refAsNonNull();
    }

    void emitFill(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int ns = fn.addLocal("ns", WasmValType.refNull(ts.ndSliceType), 3);
        int sh = fn.addLocal("sh", WasmValType.refNull(ts.i32ArrType), 3);
        int st = fn.addLocal("st", WasmValType.refNull(ts.i32ArrType), 3);
        int back = fn.addLocal("back", WasmValType.refNull(ts.arrayBaseType), 3);
        int total = fn.addLocal("total", WasmValType.I32, 3);
        int rank = fn.addLocal("rank", WasmValType.I32, 3);
        int baseOff = fn.addLocal("baseOff", WasmValType.I32, 3);
        int coords = fn.addLocal("coords", WasmValType.refNull(ts.i32ArrType), 3);
        int i = fn.addLocal("i", WasmValType.I32, 3);
        int k = fn.addLocal("k", WasmValType.I32, 3);
        int flat = fn.addLocal("flat", WasmValType.I32, 3);

        c.localGet(0).localGet(2).call(owner.fnToNdSliceNorm).localSet(ns);
        c.localGet(ns).refAsNonNull().structGet(ts.ndSliceType, NSL_SH).localSet(sh);
        c.localGet(sh).refAsNonNull().call(tensorCore.fnTotalSize).localTee(total);
        c.op(SimpleOp.I32_EQZ).if_().return_().end();
        c.localGet(ns).refAsNonNull().structGet(ts.ndSliceType, NSL_ST).localSet(st);
        c.localGet(ns).refAsNonNull().structGet(ts.ndSliceType, NSL_BACK).localSet(back);
        c.localGet(ns).refAsNonNull().structGet(ts.ndSliceType, NSL_OFF).localSet(baseOff);
        c.localGet(sh)
                .refAsNonNull()
                .arrayLen()
                .localTee(rank)
                .arrayNewDefault(ts.i32ArrType)
                .localSet(coords);

        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(total).op(SimpleOp.I32_GE_S).brIf(1);
        ndBlas.emitComputeFlat32(c, baseOff, coords, st, rank, k, flat);
        c.localGet(back)
                .refAsNonNull()
                .localGet(flat)
                .localGet(1)
                .localGet(2)
                .call(arrays.fnArraySetBoxed)
                .drop();
        c.localGet(coords)
                .refAsNonNull()
                .localGet(sh)
                .refAsNonNull()
                .call(tensorCore.fnIncCoords)
                .drop();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();
    }

    void emitCopyOf(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int nd = fn.addLocal("nd", WasmValType.refNull(ts.ndArrayType), 2);
        int back = fn.addLocal("back", WasmValType.refNull(ts.arrayBaseType), 2);
        int dst = fn.addLocal("dst", WasmValType.refNull(ts.arrayBaseType), 2);
        int len = fn.addLocal("len", WasmValType.I32, 2);
        int sh = fn.addLocal("sh", WasmValType.refNull(ts.i32ArrType), 2);

        c.localGet(0).refTest(ts.ndArrayType).if_();
        c.localGet(0).refCast(ts.ndArrayType).localSet(nd);
        c.localGet(nd)
                .refAsNonNull()
                .structGet(ts.ndArrayType, ND_BACK)
                .localTee(back)
                .refAsNonNull()
                .call(arrays.fnArraySize)
                .localSet(len);
        c.localGet(back)
                .refAsNonNull()
                .localGet(len)
                .localGet(1)
                .call(owner.fnCopyOf1D)
                .localSet(dst);
        c.localGet(nd)
                .refAsNonNull()
                .structGet(ts.ndArrayType, ND_SH)
                .call(tensorCore.fnCloneI32Arr)
                .localSet(sh);
        c.localGet(dst)
                .refAsNonNull()
                .localGet(sh)
                .refAsNonNull()
                .localGet(sh)
                .refAsNonNull()
                .call(owner.fnContigStrides32)
                .structNew(ts.ndArrayType)
                .return_()
                .end();

        c.localGet(0)
                .refCast(ts.arrayBaseType)
                .localTee(back)
                .refAsNonNull()
                .call(arrays.fnArraySize)
                .localSet(len);
        c.localGet(back).refAsNonNull().localGet(len).localGet(1).call(owner.fnCopyOf1D);
    }

    void emitCopyOf1D(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int src = fn.addLocal("src", WasmValType.refNull(ts.arrayBaseType), 3);
        int dst = fn.addLocal("dst", WasmValType.refNull(ts.arrayBaseType), 3);
        int srcLen = fn.addLocal("srcLen", WasmValType.I32, 3);
        int lim = fn.addLocal("lim", WasmValType.I32, 3);
        int i = fn.addLocal("i", WasmValType.I32, 3);

        c.localGet(1).localGet(2).call(arrays.fnCheckNegSize).drop();
        c.localGet(0)
                .refCast(ts.arrayBaseType)
                .localTee(src)
                .refAsNonNull()
                .call(arrays.fnArraySize)
                .localSet(srcLen);
        c.localGet(src).refAsNonNull().localGet(1).call(owner.fnCloneBackingEmpty).localSet(dst);
        c.localGet(srcLen)
                .localGet(1)
                .localGet(srcLen)
                .localGet(1)
                .op(SimpleOp.I32_LT_S)
                .select()
                .localSet(lim);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(lim).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(dst)
                .refAsNonNull()
                .localGet(i)
                .localGet(src)
                .refAsNonNull()
                .localGet(i)
                .localGet(2)
                .call(arrays.fnArrayGetBoxed)
                .localGet(2)
                .call(arrays.fnArraySetBoxed)
                .drop();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();
        c.localGet(dst).refAsNonNull();
    }

    void emitCopyTo(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int src = fn.addLocal("src", WasmValType.refNull(ts.ndSliceType), 3);
        int dst = fn.addLocal("dst", WasmValType.refNull(ts.ndSliceType), 3);
        int sSh = fn.addLocal("sSh", WasmValType.refNull(ts.i32ArrType), 3);
        int dSh = fn.addLocal("dSh", WasmValType.refNull(ts.i32ArrType), 3);
        int sSt = fn.addLocal("sSt", WasmValType.refNull(ts.i32ArrType), 3);
        int dSt = fn.addLocal("dSt", WasmValType.refNull(ts.i32ArrType), 3);
        int sBack = fn.addLocal("sBack", WasmValType.refNull(ts.arrayBaseType), 3);
        int dBack = fn.addLocal("dBack", WasmValType.refNull(ts.arrayBaseType), 3);
        int sOff = fn.addLocal("sOff", WasmValType.I32, 3);
        int dOff = fn.addLocal("dOff", WasmValType.I32, 3);
        int rank = fn.addLocal("rank", WasmValType.I32, 3);
        int total = fn.addLocal("total", WasmValType.I32, 3);
        int coords = fn.addLocal("coords", WasmValType.refNull(ts.i32ArrType), 3);
        int tmp = fn.addLocal("tmp", WasmValType.refNull(ts.anyArrType), 3);
        int i = fn.addLocal("i", WasmValType.I32, 3);
        int k = fn.addLocal("k", WasmValType.I32, 3);
        int sFlat = fn.addLocal("sFlat", WasmValType.I32, 3);
        int dFlat = fn.addLocal("dFlat", WasmValType.I32, 3);

        c.localGet(0).localGet(2).call(owner.fnToNdSliceNorm).localSet(src);
        c.localGet(1).localGet(2).call(owner.fnToNdSliceNorm).localSet(dst);
        c.localGet(src).refAsNonNull().structGet(ts.ndSliceType, NSL_SH).localSet(sSh);
        c.localGet(dst).refAsNonNull().structGet(ts.ndSliceType, NSL_SH).localSet(dSh);
        ndBlas.emitCheckShapesEqual(c, sSh, dSh, "Slice shape mismatch in copyTo", 2, rank, k);
        c.localGet(sSh).refAsNonNull().call(tensorCore.fnTotalSize).localTee(total);
        c.op(SimpleOp.I32_EQZ).if_().return_().end();

        c.localGet(src).refAsNonNull().structGet(ts.ndSliceType, NSL_ST).localSet(sSt);
        c.localGet(dst).refAsNonNull().structGet(ts.ndSliceType, NSL_ST).localSet(dSt);
        c.localGet(src).refAsNonNull().structGet(ts.ndSliceType, NSL_BACK).localSet(sBack);
        c.localGet(dst).refAsNonNull().structGet(ts.ndSliceType, NSL_BACK).localSet(dBack);
        c.localGet(src).refAsNonNull().structGet(ts.ndSliceType, NSL_OFF).localSet(sOff);
        c.localGet(dst).refAsNonNull().structGet(ts.ndSliceType, NSL_OFF).localSet(dOff);

        c.localGet(sBack).localGet(dBack).op(SimpleOp.REF_EQ).if_();
        c.localGet(total).arrayNewDefault(ts.anyArrType).localSet(tmp);
        c.localGet(rank).arrayNewDefault(ts.i32ArrType).localSet(coords);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(total).op(SimpleOp.I32_GE_S).brIf(1);
        ndBlas.emitComputeFlat32(c, sOff, coords, sSt, rank, k, sFlat);
        c.localGet(tmp)
                .refAsNonNull()
                .localGet(i)
                .localGet(sBack)
                .refAsNonNull()
                .localGet(sFlat)
                .localGet(2)
                .call(arrays.fnArrayGetBoxed)
                .arraySet(ts.anyArrType);
        c.localGet(coords)
                .refAsNonNull()
                .localGet(sSh)
                .refAsNonNull()
                .call(tensorCore.fnIncCoords)
                .drop();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();

        c.localGet(rank).arrayNewDefault(ts.i32ArrType).localSet(coords);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(total).op(SimpleOp.I32_GE_S).brIf(1);
        ndBlas.emitComputeFlat32(c, dOff, coords, dSt, rank, k, dFlat);
        c.localGet(dBack)
                .refAsNonNull()
                .localGet(dFlat)
                .localGet(tmp)
                .refAsNonNull()
                .localGet(i)
                .arrayGet(ts.anyArrType)
                .localGet(2)
                .call(arrays.fnArraySetBoxed)
                .drop();
        c.localGet(coords)
                .refAsNonNull()
                .localGet(dSh)
                .refAsNonNull()
                .call(tensorCore.fnIncCoords)
                .drop();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();
        c.else_();
        c.localGet(rank).arrayNewDefault(ts.i32ArrType).localSet(coords);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(total).op(SimpleOp.I32_GE_S).brIf(1);
        ndBlas.emitComputeFlat32(c, sOff, coords, sSt, rank, k, sFlat);
        ndBlas.emitComputeFlat32(c, dOff, coords, dSt, rank, k, dFlat);
        c.localGet(dBack)
                .refAsNonNull()
                .localGet(dFlat)
                .localGet(sBack)
                .refAsNonNull()
                .localGet(sFlat)
                .localGet(2)
                .call(arrays.fnArrayGetBoxed)
                .localGet(2)
                .call(arrays.fnArraySetBoxed)
                .drop();
        c.localGet(coords)
                .refAsNonNull()
                .localGet(sSh)
                .refAsNonNull()
                .call(tensorCore.fnIncCoords)
                .drop();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();
        c.end();
    }

    void emitToArray(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int ns = fn.addLocal("ns", WasmValType.refNull(ts.ndSliceType), 2);
        int sh = fn.addLocal("sh", WasmValType.refNull(ts.i32ArrType), 2);
        int total = fn.addLocal("total", WasmValType.I32, 2);
        int dstBack = fn.addLocal("dstBack", WasmValType.refNull(ts.arrayBaseType), 2);
        int outNd = fn.addLocal("outNd", WasmValType.refNull(ts.ndArrayType), 2);

        c.localGet(0).refTest(ts.sliceType).if_();
        c.localGet(0).refCast(ts.sliceType).call(slices.fnSliceToArray).return_().end();

        c.localGet(0).localGet(1).call(owner.fnToNdSliceNorm).localSet(ns);
        c.localGet(ns)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_SH)
                .call(tensorCore.fnCloneI32Arr)
                .localSet(sh);
        c.localGet(sh).refAsNonNull().call(tensorCore.fnTotalSize).localSet(total);
        c.localGet(ns)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_BACK)
                .localGet(total)
                .call(owner.fnCloneBackingEmpty)
                .localSet(dstBack);
        c.localGet(sh).refAsNonNull().arrayLen().i32Const(1).op(SimpleOp.I32_EQ).if_();
        c.localGet(ns)
                .refAsNonNull()
                .localGet(dstBack)
                .refAsNonNull()
                .localGet(1)
                .call(owner.fnCopyTo);
        c.localGet(dstBack).refAsNonNull().return_().end();

        c.localGet(dstBack)
                .refAsNonNull()
                .localGet(sh)
                .refAsNonNull()
                .localGet(sh)
                .refAsNonNull()
                .call(owner.fnContigStrides32)
                .structNew(ts.ndArrayType)
                .localSet(outNd);
        c.localGet(ns)
                .refAsNonNull()
                .localGet(outNd)
                .refAsNonNull()
                .localGet(1)
                .call(owner.fnCopyTo);
        c.localGet(outNd).refAsNonNull();
    }
}
