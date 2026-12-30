package org.babblelang.runtime.wasm;

import java.util.List;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmInstr.SimpleOp;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;

/**
 * WebAssembly 3.0 WasmGC zero-copy tensor views and structural producers ({@code BIP033-I3}/{@code
 * P4}): {@code reshape}, {@code broadcast}, {@code alignAxes}, {@code flatten}, {@code transpose},
 * {@code permute}, {@code unsqueeze}, {@code squeeze}, {@code slice}, {@code index}, {@code
 * unfold}, {@code contiguous}, {@code concat}, {@code stack}, {@code repeatInterleave}, {@code
 * sliceUpdate}, {@code where}, {@code gather}, and {@code cast}.
 */
public final class WasmTensorViewGen {
    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;
    private final WasmTensorCoreGen core;

    public final int fnContiguous;
    public final int fnReshape;
    public final int fnBroadcast;
    public final int fnAlignAxes;
    public final int fnFlatten;
    public final int fnTranspose;
    public final int fnPermute;
    public final int fnUnsqueeze;
    public final int fnSqueeze;
    public final int fnSlice;
    public final int fnIndex;
    public final int fnUnfold;
    public final int fnConcat;
    public final int fnStack;
    public final int fnRepeatInterleave;
    public final int fnSliceUpdate;
    public final int fnWhere;
    public final int fnGather;
    public final int fnCast;

    public WasmTensorViewGen(
            WasmModule mod, WasmTypeSystem ts, WasmRuntimeGen rt, WasmTensorCoreGen core) {
        this.ts = ts;
        this.rt = rt;
        this.core = core;

        WasmValType i32 = WasmValType.I32;
        WasmValType refT = core.refTensor;
        WasmValType refI32 = core.refI32Arr;
        WasmValType refAnyArr = core.refAnyArr;

        var dContig =
                mod.addFunction(
                        "tensor_contiguous",
                        ts.internFuncType(List.of(refT), List.of(refT)),
                        List.of("t"));
        var dReshape =
                mod.addFunction(
                        "tensor_reshape",
                        ts.internFuncType(List.of(refT, refI32), List.of(refT)),
                        List.of("t", "newShape"));
        var dBroadcast =
                mod.addFunction(
                        "tensor_broadcast",
                        ts.internFuncType(List.of(refT, refI32), List.of(refT)),
                        List.of("t", "target"));
        var dAlign =
                mod.addFunction(
                        "tensor_align_axes",
                        ts.internFuncType(List.of(refT, refI32, refI32), List.of(refT)),
                        List.of("t", "axisMap", "target"));
        var dFlatten =
                mod.addFunction(
                        "tensor_flatten",
                        ts.internFuncType(List.of(refT, i32, i32), List.of(refT)),
                        List.of("t", "s", "e"));
        var dTranspose =
                mod.addFunction(
                        "tensor_transpose",
                        ts.internFuncType(List.of(refT, i32, i32), List.of(refT)),
                        List.of("t", "a", "b"));
        var dPermute =
                mod.addFunction(
                        "tensor_permute",
                        ts.internFuncType(List.of(refT, refI32), List.of(refT)),
                        List.of("t", "perm"));
        var dUnsqueeze =
                mod.addFunction(
                        "tensor_unsqueeze",
                        ts.internFuncType(List.of(refT, i32), List.of(refT)),
                        List.of("t", "axis"));
        var dSqueeze =
                mod.addFunction(
                        "tensor_squeeze",
                        ts.internFuncType(List.of(refT, i32), List.of(refT)),
                        List.of("t", "axis"));
        var dSlice =
                mod.addFunction(
                        "tensor_slice",
                        ts.internFuncType(List.of(refT, i32, i32, i32, i32), List.of(refT)),
                        List.of("t", "axis", "start", "end", "step"));
        var dIndex =
                mod.addFunction(
                        "tensor_index",
                        ts.internFuncType(List.of(refT, i32, i32), List.of(refT)),
                        List.of("t", "axis", "idx"));
        var dUnfold =
                mod.addFunction(
                        "tensor_unfold",
                        ts.internFuncType(List.of(refT, i32, i32, i32), List.of(refT)),
                        List.of("t", "axis", "size", "step"));
        var dConcat =
                mod.addFunction(
                        "tensor_concat",
                        ts.internFuncType(List.of(i32, refAnyArr), List.of(refT)),
                        List.of("axis", "inputs"));
        var dStack =
                mod.addFunction(
                        "tensor_stack",
                        ts.internFuncType(List.of(i32, refAnyArr), List.of(refT)),
                        List.of("axis", "inputs"));
        var dRepeat =
                mod.addFunction(
                        "tensor_repeat_interleave",
                        ts.internFuncType(List.of(refT, i32, i32), List.of(refT)),
                        List.of("t", "axis", "reps"));
        var dSliceUpd =
                mod.addFunction(
                        "tensor_slice_update",
                        ts.internFuncType(List.of(refT, i32, i32, refT, i32), List.of(refT)),
                        List.of("t", "axis", "start", "val", "reuse"));
        var dWhere =
                mod.addFunction(
                        "tensor_where",
                        ts.internFuncType(List.of(refT, refT, refT), List.of(refT)),
                        List.of("cond", "x", "y"));
        var dGather =
                mod.addFunction(
                        "tensor_gather",
                        ts.internFuncType(List.of(refT, i32, refT), List.of(refT)),
                        List.of("t", "axis", "indices"));
        var dCast =
                mod.addFunction(
                        "tensor_cast",
                        ts.internFuncType(List.of(refT, i32), List.of(refT)),
                        List.of("t", "targetDt"));

        this.fnContiguous = dContig.funcIndex();
        this.fnReshape = dReshape.funcIndex();
        this.fnBroadcast = dBroadcast.funcIndex();
        this.fnAlignAxes = dAlign.funcIndex();
        this.fnFlatten = dFlatten.funcIndex();
        this.fnTranspose = dTranspose.funcIndex();
        this.fnPermute = dPermute.funcIndex();
        this.fnUnsqueeze = dUnsqueeze.funcIndex();
        this.fnSqueeze = dSqueeze.funcIndex();
        this.fnSlice = dSlice.funcIndex();
        this.fnIndex = dIndex.funcIndex();
        this.fnUnfold = dUnfold.funcIndex();
        this.fnConcat = dConcat.funcIndex();
        this.fnStack = dStack.funcIndex();
        this.fnRepeatInterleave = dRepeat.funcIndex();
        this.fnSliceUpdate = dSliceUpd.funcIndex();
        this.fnWhere = dWhere.funcIndex();
        this.fnGather = dGather.funcIndex();
        this.fnCast = dCast.funcIndex();

        emitContiguous(dContig);
        emitReshape(dReshape);
        emitBroadcast(dBroadcast);
        emitAlignAxes(dAlign);
        emitFlatten(dFlatten);
        emitTranspose(dTranspose);
        emitPermute(dPermute);
        emitUnsqueeze(dUnsqueeze);
        emitSqueeze(dSqueeze);
        emitSlice(dSlice);
        emitIndex(dIndex);
        emitUnfold(dUnfold);
        emitConcat(dConcat);
        emitStack(dStack);
        emitRepeatInterleave(dRepeat);
        emitSliceUpdate(dSliceUpd);
        emitWhere(dWhere);
        emitGather(dGather);
        emitCast(dCast);
    }

    private void emitThrow(WasmCodeBuilder c, String msg) {
        rt.emitStringLit(c, msg);
        c.i32Const(0).call(rt.fnThrowMsg).unreachable();
    }

    /** Appends {@code " to <shape>"} to the message on the stack and throws it. */
    private void emitThrowToShape(WasmCodeBuilder c, int shapeLocal) {
        rt.emitStringLit(c, " to ");
        c.call(rt.fnStrConcat);
        c.localGet(shapeLocal).call(core.fnFormatShape).call(rt.fnStrConcat);
        c.i32Const(0).call(rt.fnThrowMsg).unreachable();
    }

    private void emitContiguous(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int dt = fn.addLocal("dt", WasmValType.I32, 1);
        int sh = fn.addLocal("sh", core.refI32Arr, 1);
        int sz = fn.addLocal("sz", WasmValType.I32, 1);
        int out = fn.addLocal("out", core.refTensor, 1);
        int outData = fn.addLocal("outData", core.refAnyNonNull, 1);
        int coords = fn.addLocal("coords", core.refI32Arr, 1);
        int i = fn.addLocal("i", WasmValType.I32, 1);
        c.localGet(0).structGet(ts.tensorType, 0).localSet(dt);
        c.localGet(0).structGet(ts.tensorType, 1).localTee(sh).call(core.fnTotalSize).localSet(sz);
        c.localGet(dt).localGet(sh).call(core.fnZeros).localTee(out);
        c.structGet(ts.tensorType, 5).localSet(outData);
        c.localGet(sh).arrayLen().arrayNewDefault(ts.i32ArrType).localSet(coords);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(sz).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(dt)
                .localGet(outData)
                .localGet(i)
                .localGet(dt)
                .localGet(0)
                .structGet(ts.tensorType, 5)
                .localGet(coords)
                .localGet(0)
                .structGet(ts.tensorType, 2)
                .localGet(0)
                .structGet(ts.tensorType, 3)
                .call(core.fnFlatOffset)
                .call(core.fnReadBoxed)
                .call(core.fnWriteBoxed);
        c.localGet(coords).localGet(sh).call(core.fnIncCoords).drop();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(out);
    }

    private void emitReshape(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int curSz = fn.addLocal("curSz", WasmValType.I32, 2);
        int newSz = fn.addLocal("newSz", WasmValType.I32, 2);
        int sh = fn.addLocal("sh", core.refI32Arr, 2);
        int base = fn.addLocal("base", WasmValType.refNull(ts.tensorType), 2);
        int ri = fn.addLocal("ri", WasmValType.I32, 2);
        int negIdx = fn.addLocal("negIdx", WasmValType.I32, 2);
        int knownProd = fn.addLocal("knownProd", WasmValType.I32, 2);
        int d = fn.addLocal("d", WasmValType.I32, 2);
        c.localGet(0).structGet(ts.tensorType, 1).call(core.fnTotalSize).localSet(curSz);
        c.localGet(1).call(core.fnCloneI32Arr).localSet(sh);
        // Resolve a single -1 (dyn) dimension from curSz / knownProd
        c.i32Const(-1).localSet(negIdx);
        c.i32Const(1).localSet(knownProd);
        c.i32Const(0).localSet(ri);
        c.block().loop();
        c.localGet(ri).localGet(sh).arrayLen().op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(sh).localGet(ri).arrayGet(ts.i32ArrType).localTee(d);
        c.i32Const(0).op(SimpleOp.I32_LT_S).if_();
        c.localGet(negIdx).i32Const(0).op(SimpleOp.I32_GE_S).if_();
        emitThrow(c, "At most one -1 dimension allowed in reshape");
        c.end();
        c.localGet(ri).localSet(negIdx);
        c.else_();
        c.localGet(knownProd).localGet(d).op(SimpleOp.I32_MUL).localSet(knownProd);
        c.end();
        c.localGet(ri).i32Const(1).op(SimpleOp.I32_ADD).localSet(ri).br(0);
        c.end().end();
        c.localGet(negIdx).i32Const(0).op(SimpleOp.I32_GE_S).if_();
        // A zero known product must not reach i32.rem_s, which traps on it.
        c.localGet(knownProd).op(SimpleOp.I32_EQZ).if_(WasmValType.I32);
        c.i32Const(1);
        c.else_();
        c.localGet(curSz).localGet(knownProd).op(SimpleOp.I32_REM_S);
        c.end().if_();
        rt.emitStringLit(c, "Cannot reshape size ");
        c.localGet(curSz).call(rt.fnIntToStr).call(rt.fnStrConcat);
        emitThrowToShape(c, 1);
        c.end();
        c.localGet(sh)
                .localGet(negIdx)
                .localGet(curSz)
                .localGet(knownProd)
                .op(SimpleOp.I32_DIV_S)
                .arraySet(ts.i32ArrType);
        c.end();
        c.localGet(sh).call(core.fnTotalSize).localSet(newSz);
        c.localGet(curSz).localGet(newSz).op(SimpleOp.I32_NE).if_();
        rt.emitStringLit(c, "Cannot reshape ");
        c.localGet(0).structGet(ts.tensorType, 1);
        c.call(core.fnFormatShape).call(rt.fnStrConcat);
        emitThrowToShape(c, sh);
        c.end();
        c.localGet(0).call(core.fnIsContig).if_();
        c.localGet(0).localSet(base);
        c.else_();
        c.localGet(0).call(fnContiguous).localSet(base);
        c.end();
        c.localGet(base)
                .refAsNonNull()
                .structGet(ts.tensorType, 0)
                .localGet(sh)
                .localGet(sh)
                .call(core.fnContigStrides)
                .localGet(base)
                .refAsNonNull()
                .structGet(ts.tensorType, 3)
                .i32Const(1)
                .localGet(base)
                .refAsNonNull()
                .structGet(ts.tensorType, 5)
                .structNew(ts.tensorType);
    }

    private void emitBroadcast(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int srcSh = fn.addLocal("srcSh", core.refI32Arr, 2);
        int srcSt = fn.addLocal("srcSt", core.refI64Arr, 2);
        int srcR = fn.addLocal("srcR", WasmValType.I32, 2);
        int tgtR = fn.addLocal("tgtR", WasmValType.I32, 2);
        int outSt = fn.addLocal("outSt", core.refI64Arr, 2);
        int i = fn.addLocal("i", WasmValType.I32, 2);
        int si = fn.addLocal("si", WasmValType.I32, 2);
        int sd = fn.addLocal("sd", WasmValType.I32, 2);
        int td = fn.addLocal("td", WasmValType.I32, 2);
        c.localGet(0).structGet(ts.tensorType, 1).localTee(srcSh).arrayLen().localSet(srcR);
        c.localGet(0).structGet(ts.tensorType, 2).localSet(srcSt);
        c.localGet(1).arrayLen().localSet(tgtR);
        c.localGet(srcR).localGet(tgtR).op(SimpleOp.I32_GT_S).if_();
        emitThrow(c, "Cannot broadcast to lower rank");
        c.end();
        c.localGet(tgtR).arrayNewDefault(ts.i64ArrType).localSet(outSt);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(tgtR).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(i)
                .localGet(tgtR)
                .localGet(srcR)
                .op(SimpleOp.I32_SUB)
                .op(SimpleOp.I32_SUB)
                .localSet(si);
        c.localGet(si).i32Const(0).op(SimpleOp.I32_LT_S).if_();
        c.localGet(outSt).localGet(i).i64Const(0L).arraySet(ts.i64ArrType);
        c.else_();
        c.localGet(srcSh).localGet(si).arrayGet(ts.i32ArrType).localSet(sd);
        c.localGet(1).localGet(i).arrayGet(ts.i32ArrType).localSet(td);
        c.localGet(sd).localGet(td).op(SimpleOp.I32_EQ).if_();
        c.localGet(outSt)
                .localGet(i)
                .localGet(srcSt)
                .localGet(si)
                .arrayGet(ts.i64ArrType)
                .arraySet(ts.i64ArrType);
        c.else_();
        c.localGet(sd).i32Const(1).op(SimpleOp.I32_EQ).if_();
        c.localGet(outSt).localGet(i).i64Const(0L).arraySet(ts.i64ArrType);
        c.else_();
        emitThrow(c, "Incompatible broadcast dimension");
        c.end().end().end();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(0)
                .structGet(ts.tensorType, 0)
                .localGet(1)
                .call(core.fnCloneI32Arr)
                .localGet(outSt)
                .localGet(0)
                .structGet(ts.tensorType, 3)
                .i32Const(1)
                .localGet(0)
                .structGet(ts.tensorType, 5)
                .structNew(ts.tensorType);
    }

    private void emitAlignAxes(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int srcSh = fn.addLocal("srcSh", core.refI32Arr, 3);
        int srcSt = fn.addLocal("srcSt", core.refI64Arr, 3);
        int tgtR = fn.addLocal("tgtR", WasmValType.I32, 3);
        int outSt = fn.addLocal("outSt", core.refI64Arr, 3);
        int i = fn.addLocal("i", WasmValType.I32, 3);
        int ax = fn.addLocal("ax", WasmValType.I32, 3);
        int sd = fn.addLocal("sd", WasmValType.I32, 3);
        int td = fn.addLocal("td", WasmValType.I32, 3);
        c.localGet(0).structGet(ts.tensorType, 1).localSet(srcSh);
        c.localGet(0).structGet(ts.tensorType, 2).localSet(srcSt);
        c.localGet(2).arrayLen().localTee(tgtR).arrayNewDefault(ts.i64ArrType).localSet(outSt);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(tgtR).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(1).localGet(i).arrayGet(ts.i32ArrType).localTee(ax);
        c.i32Const(0).op(SimpleOp.I32_LT_S).if_();
        c.localGet(outSt).localGet(i).i64Const(0L).arraySet(ts.i64ArrType);
        c.else_();
        c.localGet(srcSh).localGet(ax).arrayGet(ts.i32ArrType).localSet(sd);
        c.localGet(2).localGet(i).arrayGet(ts.i32ArrType).localSet(td);
        c.localGet(sd).localGet(td).op(SimpleOp.I32_EQ).if_();
        c.localGet(outSt)
                .localGet(i)
                .localGet(srcSt)
                .localGet(ax)
                .arrayGet(ts.i64ArrType)
                .arraySet(ts.i64ArrType);
        c.else_();
        c.localGet(sd).i32Const(1).op(SimpleOp.I32_EQ).if_();
        c.localGet(outSt).localGet(i).i64Const(0L).arraySet(ts.i64ArrType);
        c.else_();
        emitThrow(c, "Incompatible labeled broadcast dimension");
        c.end().end().end();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(0)
                .structGet(ts.tensorType, 0)
                .localGet(2)
                .call(core.fnCloneI32Arr)
                .localGet(outSt)
                .localGet(0)
                .structGet(ts.tensorType, 3)
                .i32Const(1)
                .localGet(0)
                .structGet(ts.tensorType, 5)
                .structNew(ts.tensorType);
    }

    private void emitFlatten(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int sh = fn.addLocal("sh", core.refI32Arr, 3);
        int rank = fn.addLocal("rank", WasmValType.I32, 3);
        int s = fn.addLocal("s", WasmValType.I32, 3);
        int e = fn.addLocal("e", WasmValType.I32, 3);
        int prod = fn.addLocal("prod", WasmValType.I32, 3);
        int newR = fn.addLocal("newR", WasmValType.I32, 3);
        int outSh = fn.addLocal("outSh", core.refI32Arr, 3);
        int i = fn.addLocal("i", WasmValType.I32, 3);
        int j = fn.addLocal("j", WasmValType.I32, 3);
        c.localGet(0).structGet(ts.tensorType, 1).localTee(sh).arrayLen().localSet(rank);
        c.localGet(1).localSet(s);
        c.localGet(2).localSet(e);
        c.localGet(s).i32Const(0).op(SimpleOp.I32_LT_S).if_();
        c.localGet(s).localGet(rank).op(SimpleOp.I32_ADD).localSet(s).end();
        c.localGet(e).i32Const(0).op(SimpleOp.I32_LT_S).if_();
        c.localGet(e).localGet(rank).op(SimpleOp.I32_ADD).localSet(e).end();
        c.i32Const(1).localSet(prod);
        c.localGet(s).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(e).op(SimpleOp.I32_GT_S).brIf(1);
        c.localGet(prod)
                .localGet(sh)
                .localGet(i)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I32_MUL)
                .localSet(prod);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(rank)
                .localGet(e)
                .localGet(s)
                .op(SimpleOp.I32_SUB)
                .op(SimpleOp.I32_SUB)
                .localTee(newR);
        c.arrayNewDefault(ts.i32ArrType).localSet(outSh);
        c.i32Const(0).localSet(i);
        c.i32Const(0).localSet(j);
        c.block().loop();
        c.localGet(i).localGet(s).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(outSh)
                .localGet(j)
                .localGet(sh)
                .localGet(i)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.localGet(j).i32Const(1).op(SimpleOp.I32_ADD).localSet(j).br(0);
        c.end().end();
        c.localGet(outSh).localGet(j).localGet(prod).arraySet(ts.i32ArrType);
        c.localGet(j).i32Const(1).op(SimpleOp.I32_ADD).localSet(j);
        c.localGet(e).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(rank).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(outSh)
                .localGet(j)
                .localGet(sh)
                .localGet(i)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.localGet(j).i32Const(1).op(SimpleOp.I32_ADD).localSet(j).br(0);
        c.end().end();
        c.localGet(0).localGet(outSh).call(fnReshape);
    }

    private void emitTranspose(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int sh = fn.addLocal("sh", core.refI32Arr, 3);
        int st = fn.addLocal("st", core.refI64Arr, 3);
        int rank = fn.addLocal("rank", WasmValType.I32, 3);
        int a = fn.addLocal("a", WasmValType.I32, 3);
        int b = fn.addLocal("b", WasmValType.I32, 3);
        int nSh = fn.addLocal("nSh", core.refI32Arr, 3);
        int nSt = fn.addLocal("nSt", core.refI64Arr, 3);
        c.localGet(0).structGet(ts.tensorType, 1).localTee(sh).arrayLen().localSet(rank);
        c.localGet(0).structGet(ts.tensorType, 2).localSet(st);
        c.localGet(1).localSet(a);
        c.localGet(2).localSet(b);
        c.localGet(a)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .if_()
                .localGet(a)
                .localGet(rank)
                .op(SimpleOp.I32_ADD)
                .localSet(a)
                .end();
        c.localGet(b)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .if_()
                .localGet(b)
                .localGet(rank)
                .op(SimpleOp.I32_ADD)
                .localSet(b)
                .end();
        c.localGet(sh).call(core.fnCloneI32Arr).localSet(nSh);
        c.localGet(rank).arrayNewDefault(ts.i64ArrType).localSet(nSt);
        c.localGet(nSt)
                .i32Const(0)
                .localGet(st)
                .i32Const(0)
                .localGet(rank)
                .arrayCopy(ts.i64ArrType, ts.i64ArrType);
        c.localGet(nSh)
                .localGet(a)
                .localGet(sh)
                .localGet(b)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(nSh)
                .localGet(b)
                .localGet(sh)
                .localGet(a)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(nSt)
                .localGet(a)
                .localGet(st)
                .localGet(b)
                .arrayGet(ts.i64ArrType)
                .arraySet(ts.i64ArrType);
        c.localGet(nSt)
                .localGet(b)
                .localGet(st)
                .localGet(a)
                .arrayGet(ts.i64ArrType)
                .arraySet(ts.i64ArrType);
        c.localGet(0)
                .structGet(ts.tensorType, 0)
                .localGet(nSh)
                .localGet(nSt)
                .localGet(0)
                .structGet(ts.tensorType, 3)
                .i32Const(1)
                .localGet(0)
                .structGet(ts.tensorType, 5)
                .structNew(ts.tensorType);
    }

    private void emitPermute(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int sh = fn.addLocal("sh", core.refI32Arr, 2);
        int st = fn.addLocal("st", core.refI64Arr, 2);
        int rank = fn.addLocal("rank", WasmValType.I32, 2);
        int nSh = fn.addLocal("nSh", core.refI32Arr, 2);
        int nSt = fn.addLocal("nSt", core.refI64Arr, 2);
        int i = fn.addLocal("i", WasmValType.I32, 2);
        int p = fn.addLocal("p", WasmValType.I32, 2);
        c.localGet(0).structGet(ts.tensorType, 1).localTee(sh).arrayLen().localSet(rank);
        c.localGet(0).structGet(ts.tensorType, 2).localSet(st);
        c.localGet(rank).arrayNewDefault(ts.i32ArrType).localSet(nSh);
        c.localGet(rank).arrayNewDefault(ts.i64ArrType).localSet(nSt);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(rank).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(1).localGet(i).arrayGet(ts.i32ArrType).localSet(p);
        c.localGet(p)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .if_()
                .localGet(p)
                .localGet(rank)
                .op(SimpleOp.I32_ADD)
                .localSet(p)
                .end();
        c.localGet(nSh)
                .localGet(i)
                .localGet(sh)
                .localGet(p)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(nSt)
                .localGet(i)
                .localGet(st)
                .localGet(p)
                .arrayGet(ts.i64ArrType)
                .arraySet(ts.i64ArrType);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(0)
                .structGet(ts.tensorType, 0)
                .localGet(nSh)
                .localGet(nSt)
                .localGet(0)
                .structGet(ts.tensorType, 3)
                .i32Const(1)
                .localGet(0)
                .structGet(ts.tensorType, 5)
                .structNew(ts.tensorType);
    }

    private void emitUnsqueeze(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int sh = fn.addLocal("sh", core.refI32Arr, 2);
        int st = fn.addLocal("st", core.refI64Arr, 2);
        int rank = fn.addLocal("rank", WasmValType.I32, 2);
        int ax = fn.addLocal("ax", WasmValType.I32, 2);
        int nSh = fn.addLocal("nSh", core.refI32Arr, 2);
        int nSt = fn.addLocal("nSt", core.refI64Arr, 2);
        int i = fn.addLocal("i", WasmValType.I32, 2);
        c.localGet(0).structGet(ts.tensorType, 1).localTee(sh).arrayLen().localSet(rank);
        c.localGet(0).structGet(ts.tensorType, 2).localSet(st);
        c.localGet(1).localSet(ax);
        c.localGet(ax).i32Const(0).op(SimpleOp.I32_LT_S).if_();
        c.localGet(ax)
                .localGet(rank)
                .i32Const(1)
                .op(SimpleOp.I32_ADD)
                .op(SimpleOp.I32_ADD)
                .localSet(ax)
                .end();
        c.localGet(rank)
                .i32Const(1)
                .op(SimpleOp.I32_ADD)
                .arrayNewDefault(ts.i32ArrType)
                .localSet(nSh);
        c.localGet(rank)
                .i32Const(1)
                .op(SimpleOp.I32_ADD)
                .arrayNewDefault(ts.i64ArrType)
                .localSet(nSt);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(ax).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(nSh)
                .localGet(i)
                .localGet(sh)
                .localGet(i)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(nSt)
                .localGet(i)
                .localGet(st)
                .localGet(i)
                .arrayGet(ts.i64ArrType)
                .arraySet(ts.i64ArrType);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(nSh).localGet(ax).i32Const(1).arraySet(ts.i32ArrType);
        c.localGet(nSt).localGet(ax).i64Const(0L).arraySet(ts.i64ArrType);
        c.localGet(ax).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(rank).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(nSh)
                .localGet(i)
                .i32Const(1)
                .op(SimpleOp.I32_ADD)
                .localGet(sh)
                .localGet(i)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(nSt)
                .localGet(i)
                .i32Const(1)
                .op(SimpleOp.I32_ADD)
                .localGet(st)
                .localGet(i)
                .arrayGet(ts.i64ArrType)
                .arraySet(ts.i64ArrType);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(0)
                .structGet(ts.tensorType, 0)
                .localGet(nSh)
                .localGet(nSt)
                .localGet(0)
                .structGet(ts.tensorType, 3)
                .i32Const(1)
                .localGet(0)
                .structGet(ts.tensorType, 5)
                .structNew(ts.tensorType);
    }

    private void emitSqueeze(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int sh = fn.addLocal("sh", core.refI32Arr, 2);
        int st = fn.addLocal("st", core.refI64Arr, 2);
        int rank = fn.addLocal("rank", WasmValType.I32, 2);
        int ax = fn.addLocal("ax", WasmValType.I32, 2);
        int cnt = fn.addLocal("cnt", WasmValType.I32, 2);
        int nSh = fn.addLocal("nSh", WasmValType.refNull(ts.i32ArrType), 2);
        int nSt = fn.addLocal("nSt", WasmValType.refNull(ts.i64ArrType), 2);
        int i = fn.addLocal("i", WasmValType.I32, 2);
        int j = fn.addLocal("j", WasmValType.I32, 2);
        c.localGet(0).structGet(ts.tensorType, 1).localTee(sh).arrayLen().localSet(rank);
        c.localGet(0).structGet(ts.tensorType, 2).localSet(st);
        c.localGet(1).i32Const(-999).op(SimpleOp.I32_EQ).if_();
        // Squeeze all axes with dim == 1
        c.i32Const(0).localSet(cnt);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(rank).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(sh).localGet(i).arrayGet(ts.i32ArrType).i32Const(1).op(SimpleOp.I32_NE).if_();
        c.localGet(cnt).i32Const(1).op(SimpleOp.I32_ADD).localSet(cnt).end();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(cnt).arrayNewDefault(ts.i32ArrType).localSet(nSh);
        c.localGet(cnt).arrayNewDefault(ts.i64ArrType).localSet(nSt);
        c.i32Const(0).localSet(i);
        c.i32Const(0).localSet(j);
        c.block().loop();
        c.localGet(i).localGet(rank).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(sh).localGet(i).arrayGet(ts.i32ArrType).i32Const(1).op(SimpleOp.I32_NE).if_();
        c.localGet(nSh)
                .refAsNonNull()
                .localGet(j)
                .localGet(sh)
                .localGet(i)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(nSt)
                .refAsNonNull()
                .localGet(j)
                .localGet(st)
                .localGet(i)
                .arrayGet(ts.i64ArrType)
                .arraySet(ts.i64ArrType);
        c.localGet(j).i32Const(1).op(SimpleOp.I32_ADD).localSet(j).end();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.else_();
        c.localGet(1).localSet(ax);
        c.localGet(ax)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .if_()
                .localGet(ax)
                .localGet(rank)
                .op(SimpleOp.I32_ADD)
                .localSet(ax)
                .end();
        c.localGet(sh).localGet(ax).arrayGet(ts.i32ArrType).i32Const(1).op(SimpleOp.I32_NE).if_();
        emitThrow(c, "Cannot squeeze axis of size != 1");
        c.end();
        c.localGet(rank)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .arrayNewDefault(ts.i32ArrType)
                .localSet(nSh);
        c.localGet(rank)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .arrayNewDefault(ts.i64ArrType)
                .localSet(nSt);
        c.i32Const(0).localSet(i);
        c.i32Const(0).localSet(j);
        c.block().loop();
        c.localGet(i).localGet(rank).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(i).localGet(ax).op(SimpleOp.I32_NE).if_();
        c.localGet(nSh)
                .refAsNonNull()
                .localGet(j)
                .localGet(sh)
                .localGet(i)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(nSt)
                .refAsNonNull()
                .localGet(j)
                .localGet(st)
                .localGet(i)
                .arrayGet(ts.i64ArrType)
                .arraySet(ts.i64ArrType);
        c.localGet(j).i32Const(1).op(SimpleOp.I32_ADD).localSet(j).end();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.end();
        c.localGet(0)
                .structGet(ts.tensorType, 0)
                .localGet(nSh)
                .refAsNonNull()
                .localGet(nSt)
                .refAsNonNull()
                .localGet(0)
                .structGet(ts.tensorType, 3)
                .i32Const(1)
                .localGet(0)
                .structGet(ts.tensorType, 5)
                .structNew(ts.tensorType);
    }

    private void emitSlice(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int sh = fn.addLocal("sh", core.refI32Arr, 5);
        int st = fn.addLocal("st", core.refI64Arr, 5);
        int rank = fn.addLocal("rank", WasmValType.I32, 5);
        int ax = fn.addLocal("ax", WasmValType.I32, 5);
        int dim = fn.addLocal("dim", WasmValType.I32, 5);
        int s = fn.addLocal("s", WasmValType.I32, 5);
        int e = fn.addLocal("e", WasmValType.I32, 5);
        int len = fn.addLocal("len", WasmValType.I32, 5);
        int nSh = fn.addLocal("nSh", core.refI32Arr, 5);
        int nSt = fn.addLocal("nSt", core.refI64Arr, 5);
        c.localGet(4).i32Const(0).op(SimpleOp.I32_LE_S).if_();
        rt.emitStringLit(c, "slice step must be > 0, got ");
        c.localGet(4)
                .call(rt.fnIntToStr)
                .call(rt.fnStrConcat)
                .i32Const(0)
                .call(rt.fnThrowMsg)
                .unreachable();
        c.end();
        c.localGet(0).structGet(ts.tensorType, 1).localTee(sh).arrayLen().localSet(rank);
        c.localGet(0).structGet(ts.tensorType, 2).localSet(st);
        c.localGet(1).localSet(ax);
        c.localGet(ax)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .if_()
                .localGet(ax)
                .localGet(rank)
                .op(SimpleOp.I32_ADD)
                .localSet(ax)
                .end();
        c.localGet(sh).localGet(ax).arrayGet(ts.i32ArrType).localSet(dim);
        c.localGet(2).localSet(s);
        c.localGet(3).localSet(e);
        c.localGet(s)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .if_()
                .localGet(s)
                .localGet(dim)
                .op(SimpleOp.I32_ADD)
                .localSet(s)
                .end();
        c.localGet(e)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .if_()
                .localGet(e)
                .localGet(dim)
                .op(SimpleOp.I32_ADD)
                .localSet(e)
                .end();
        c.localGet(s).i32Const(0).op(SimpleOp.I32_LT_S).if_().i32Const(0).localSet(s).end();
        c.localGet(s).localGet(dim).op(SimpleOp.I32_GT_S).if_().localGet(dim).localSet(s).end();
        c.localGet(e).i32Const(0).op(SimpleOp.I32_LT_S).if_().i32Const(0).localSet(e).end();
        c.localGet(e).localGet(dim).op(SimpleOp.I32_GT_S).if_().localGet(dim).localSet(e).end();
        c.localGet(e).localGet(s).op(SimpleOp.I32_LE_S).if_();
        c.i32Const(0).localSet(len);
        c.else_();
        c.localGet(e)
                .localGet(s)
                .op(SimpleOp.I32_SUB)
                .localGet(4)
                .op(SimpleOp.I32_ADD)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .localGet(4)
                .op(SimpleOp.I32_DIV_S)
                .localSet(len);
        c.end();
        c.localGet(sh).call(core.fnCloneI32Arr).localSet(nSh);
        c.localGet(rank).arrayNewDefault(ts.i64ArrType).localSet(nSt);
        c.localGet(nSt)
                .i32Const(0)
                .localGet(st)
                .i32Const(0)
                .localGet(rank)
                .arrayCopy(ts.i64ArrType, ts.i64ArrType);
        c.localGet(nSh).localGet(ax).localGet(len).arraySet(ts.i32ArrType);
        c.localGet(nSt)
                .localGet(ax)
                .localGet(st)
                .localGet(ax)
                .arrayGet(ts.i64ArrType)
                .localGet(4)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .op(SimpleOp.I64_MUL)
                .arraySet(ts.i64ArrType);
        c.localGet(0)
                .structGet(ts.tensorType, 0)
                .localGet(nSh)
                .localGet(nSt)
                .localGet(0)
                .structGet(ts.tensorType, 3)
                .localGet(s)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .localGet(st)
                .localGet(ax)
                .arrayGet(ts.i64ArrType)
                .op(SimpleOp.I64_MUL)
                .op(SimpleOp.I64_ADD)
                .i32Const(1)
                .localGet(0)
                .structGet(ts.tensorType, 5)
                .structNew(ts.tensorType);
    }

    private void emitIndex(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int sh = fn.addLocal("sh", core.refI32Arr, 3);
        int st = fn.addLocal("st", core.refI64Arr, 3);
        int rank = fn.addLocal("rank", WasmValType.I32, 3);
        int ax = fn.addLocal("ax", WasmValType.I32, 3);
        int idx = fn.addLocal("idx", WasmValType.I32, 3);
        int dim = fn.addLocal("dim", WasmValType.I32, 3);
        int nSh = fn.addLocal("nSh", core.refI32Arr, 3);
        int nSt = fn.addLocal("nSt", core.refI64Arr, 3);
        int i = fn.addLocal("i", WasmValType.I32, 3);
        int j = fn.addLocal("j", WasmValType.I32, 3);
        c.localGet(0).structGet(ts.tensorType, 1).localTee(sh).arrayLen().localSet(rank);
        c.localGet(0).structGet(ts.tensorType, 2).localSet(st);
        c.localGet(1).localSet(ax);
        c.localGet(ax)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .if_()
                .localGet(ax)
                .localGet(rank)
                .op(SimpleOp.I32_ADD)
                .localSet(ax)
                .end();
        c.localGet(sh).localGet(ax).arrayGet(ts.i32ArrType).localSet(dim);
        c.localGet(2).localSet(idx);
        c.localGet(idx)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .if_()
                .localGet(idx)
                .localGet(dim)
                .op(SimpleOp.I32_ADD)
                .localSet(idx)
                .end();
        c.localGet(idx)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .localGet(idx)
                .localGet(dim)
                .op(SimpleOp.I32_GE_S)
                .op(SimpleOp.I32_OR)
                .if_();
        core.emitThrowIndexOutOfBounds(c, 2, ax, dim);
        c.end();
        c.localGet(rank)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .arrayNewDefault(ts.i32ArrType)
                .localSet(nSh);
        c.localGet(rank)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .arrayNewDefault(ts.i64ArrType)
                .localSet(nSt);
        c.i32Const(0).localSet(i);
        c.i32Const(0).localSet(j);
        c.block().loop();
        c.localGet(i).localGet(rank).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(i).localGet(ax).op(SimpleOp.I32_NE).if_();
        c.localGet(nSh)
                .localGet(j)
                .localGet(sh)
                .localGet(i)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(nSt)
                .localGet(j)
                .localGet(st)
                .localGet(i)
                .arrayGet(ts.i64ArrType)
                .arraySet(ts.i64ArrType);
        c.localGet(j).i32Const(1).op(SimpleOp.I32_ADD).localSet(j).end();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(0)
                .structGet(ts.tensorType, 0)
                .localGet(nSh)
                .localGet(nSt)
                .localGet(0)
                .structGet(ts.tensorType, 3)
                .localGet(idx)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .localGet(st)
                .localGet(ax)
                .arrayGet(ts.i64ArrType)
                .op(SimpleOp.I64_MUL)
                .op(SimpleOp.I64_ADD)
                .i32Const(1)
                .localGet(0)
                .structGet(ts.tensorType, 5)
                .structNew(ts.tensorType);
    }

    private void emitUnfold(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int sh = fn.addLocal("sh", core.refI32Arr, 4);
        int st = fn.addLocal("st", core.refI64Arr, 4);
        int rank = fn.addLocal("rank", WasmValType.I32, 4);
        int ax = fn.addLocal("ax", WasmValType.I32, 4);
        int dim = fn.addLocal("dim", WasmValType.I32, 4);
        int numWin = fn.addLocal("numWin", WasmValType.I32, 4);
        int nSh = fn.addLocal("nSh", core.refI32Arr, 4);
        int nSt = fn.addLocal("nSt", core.refI64Arr, 4);
        c.localGet(0).structGet(ts.tensorType, 1).localTee(sh).arrayLen().localSet(rank);
        c.localGet(0).structGet(ts.tensorType, 2).localSet(st);
        c.localGet(1).localSet(ax);
        c.localGet(ax)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .if_()
                .localGet(ax)
                .localGet(rank)
                .op(SimpleOp.I32_ADD)
                .localSet(ax)
                .end();
        c.localGet(sh).localGet(ax).arrayGet(ts.i32ArrType).localSet(dim);
        c.localGet(2).localGet(dim).op(SimpleOp.I32_GT_S).if_();
        rt.emitStringLit(c, "unfold window size ");
        c.localGet(2).call(rt.fnIntToStr).call(rt.fnStrConcat);
        rt.emitStringLit(c, " exceeds axis dim ");
        c.call(rt.fnStrConcat)
                .localGet(dim)
                .call(rt.fnIntToStr)
                .call(rt.fnStrConcat)
                .i32Const(0)
                .call(rt.fnThrowMsg)
                .unreachable();
        c.end();
        c.localGet(dim)
                .localGet(2)
                .op(SimpleOp.I32_SUB)
                .localGet(3)
                .op(SimpleOp.I32_DIV_S)
                .i32Const(1)
                .op(SimpleOp.I32_ADD)
                .localSet(numWin);
        c.localGet(rank)
                .i32Const(1)
                .op(SimpleOp.I32_ADD)
                .arrayNewDefault(ts.i32ArrType)
                .localSet(nSh);
        c.localGet(rank)
                .i32Const(1)
                .op(SimpleOp.I32_ADD)
                .arrayNewDefault(ts.i64ArrType)
                .localSet(nSt);
        c.localGet(nSh)
                .i32Const(0)
                .localGet(sh)
                .i32Const(0)
                .localGet(rank)
                .arrayCopy(ts.i32ArrType, ts.i32ArrType);
        c.localGet(nSt)
                .i32Const(0)
                .localGet(st)
                .i32Const(0)
                .localGet(rank)
                .arrayCopy(ts.i64ArrType, ts.i64ArrType);
        c.localGet(nSh).localGet(ax).localGet(numWin).arraySet(ts.i32ArrType);
        c.localGet(nSt)
                .localGet(ax)
                .localGet(st)
                .localGet(ax)
                .arrayGet(ts.i64ArrType)
                .localGet(3)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .op(SimpleOp.I64_MUL)
                .arraySet(ts.i64ArrType);
        c.localGet(nSh).localGet(rank).localGet(2).arraySet(ts.i32ArrType);
        c.localGet(nSt)
                .localGet(rank)
                .localGet(st)
                .localGet(ax)
                .arrayGet(ts.i64ArrType)
                .arraySet(ts.i64ArrType);
        c.localGet(0)
                .structGet(ts.tensorType, 0)
                .localGet(nSh)
                .localGet(nSt)
                .localGet(0)
                .structGet(ts.tensorType, 3)
                .i32Const(1)
                .localGet(0)
                .structGet(ts.tensorType, 5)
                .structNew(ts.tensorType);
    }

    private void emitConcat(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int first = fn.addLocal("first", WasmValType.refNull(ts.tensorType), 2);
        int dt = fn.addLocal("dt", WasmValType.I32, 2);
        int rank = fn.addLocal("rank", WasmValType.I32, 2);
        int ax = fn.addLocal("ax", WasmValType.I32, 2);
        int n = fn.addLocal("n", WasmValType.I32, 2);
        int outSh = fn.addLocal("outSh", core.refI32Arr, 2);
        int sumAx = fn.addLocal("sumAx", WasmValType.I32, 2);
        int i = fn.addLocal("i", WasmValType.I32, 2);
        int cur = fn.addLocal("cur", WasmValType.refNull(ts.tensorType), 2);
        int out = fn.addLocal("out", core.refTensor, 2);
        int outData = fn.addLocal("outData", core.refAnyNonNull, 2);
        int outSt = fn.addLocal("outSt", core.refI64Arr, 2);
        int axOff = fn.addLocal("axOff", WasmValType.I32, 2);
        int curSz = fn.addLocal("curSz", WasmValType.I32, 2);
        int coords = fn.addLocal("coords", core.refI32Arr, 2);
        int outCoords = fn.addLocal("outCoords", core.refI32Arr, 2);
        int j = fn.addLocal("j", WasmValType.I32, 2);
        c.localGet(1).arrayLen().localSet(n);
        c.localGet(1).i32Const(0).arrayGet(ts.anyArrType).refCast(ts.tensorType).localSet(first);
        c.localGet(first).refAsNonNull().structGet(ts.tensorType, 0).localSet(dt);
        c.localGet(first)
                .refAsNonNull()
                .structGet(ts.tensorType, 1)
                .call(core.fnCloneI32Arr)
                .localTee(outSh)
                .arrayLen()
                .localSet(rank);
        c.localGet(0).localSet(ax);
        c.localGet(ax)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .if_()
                .localGet(ax)
                .localGet(rank)
                .op(SimpleOp.I32_ADD)
                .localSet(ax)
                .end();
        c.i32Const(0).localSet(sumAx);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(n).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(sumAx)
                .localGet(1)
                .localGet(i)
                .arrayGet(ts.anyArrType)
                .refCast(ts.tensorType)
                .structGet(ts.tensorType, 1)
                .localGet(ax)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I32_ADD)
                .localSet(sumAx);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(outSh).localGet(ax).localGet(sumAx).arraySet(ts.i32ArrType);
        c.localGet(dt).localGet(outSh).call(core.fnZeros).localTee(out);
        c.structGet(ts.tensorType, 5).localSet(outData);
        c.localGet(out).structGet(ts.tensorType, 2).localSet(outSt);
        c.localGet(rank).arrayNewDefault(ts.i32ArrType).localSet(coords);
        c.localGet(rank).arrayNewDefault(ts.i32ArrType).localSet(outCoords);
        c.i32Const(0).localSet(axOff);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(n).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(1).localGet(i).arrayGet(ts.anyArrType).refCast(ts.tensorType).localSet(cur);
        c.localGet(cur)
                .refAsNonNull()
                .structGet(ts.tensorType, 1)
                .call(core.fnTotalSize)
                .localSet(curSz);
        c.localGet(coords).i32Const(0).i32Const(0).localGet(rank).arrayFill(ts.i32ArrType);
        c.i32Const(0).localSet(j);
        c.block().loop();
        c.localGet(j).localGet(curSz).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(outCoords)
                .i32Const(0)
                .localGet(coords)
                .i32Const(0)
                .localGet(rank)
                .arrayCopy(ts.i32ArrType, ts.i32ArrType);
        c.localGet(outCoords)
                .localGet(ax)
                .localGet(coords)
                .localGet(ax)
                .arrayGet(ts.i32ArrType)
                .localGet(axOff)
                .op(SimpleOp.I32_ADD)
                .arraySet(ts.i32ArrType);
        c.localGet(dt)
                .localGet(outData)
                .localGet(outCoords)
                .localGet(outSt)
                .i64Const(0L)
                .call(core.fnFlatOffset)
                .localGet(dt)
                .localGet(cur)
                .refAsNonNull()
                .structGet(ts.tensorType, 5)
                .localGet(coords)
                .localGet(cur)
                .refAsNonNull()
                .structGet(ts.tensorType, 2)
                .localGet(cur)
                .refAsNonNull()
                .structGet(ts.tensorType, 3)
                .call(core.fnFlatOffset)
                .call(core.fnReadBoxed)
                .call(core.fnWriteBoxed);
        c.localGet(coords)
                .localGet(cur)
                .refAsNonNull()
                .structGet(ts.tensorType, 1)
                .call(core.fnIncCoords)
                .drop();
        c.localGet(j).i32Const(1).op(SimpleOp.I32_ADD).localSet(j).br(0);
        c.end().end();
        c.localGet(axOff)
                .localGet(cur)
                .refAsNonNull()
                .structGet(ts.tensorType, 1)
                .localGet(ax)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I32_ADD)
                .localSet(axOff);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(out);
    }

    private void emitStack(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int n = fn.addLocal("n", WasmValType.I32, 2);
        int arr = fn.addLocal("arr", core.refAnyArr, 2);
        int i = fn.addLocal("i", WasmValType.I32, 2);
        c.localGet(1).arrayLen().localTee(n).arrayNewDefault(ts.anyArrType).localSet(arr);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(n).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(arr)
                .localGet(i)
                .localGet(1)
                .localGet(i)
                .arrayGet(ts.anyArrType)
                .refCast(ts.tensorType)
                .localGet(0)
                .call(fnUnsqueeze)
                .arraySet(ts.anyArrType);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(0).localGet(arr).call(fnConcat);
    }

    private void emitRepeatInterleave(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int dt = fn.addLocal("dt", WasmValType.I32, 3);
        int sh = fn.addLocal("sh", core.refI32Arr, 3);
        int rank = fn.addLocal("rank", WasmValType.I32, 3);
        int ax = fn.addLocal("ax", WasmValType.I32, 3);
        int outSh = fn.addLocal("outSh", core.refI32Arr, 3);
        int out = fn.addLocal("out", core.refTensor, 3);
        int outData = fn.addLocal("outData", core.refAnyNonNull, 3);
        int sz = fn.addLocal("sz", WasmValType.I32, 3);
        int coords = fn.addLocal("coords", core.refI32Arr, 3);
        int srcCoords = fn.addLocal("srcCoords", core.refI32Arr, 3);
        int i = fn.addLocal("i", WasmValType.I32, 3);
        c.localGet(2).i32Const(1).op(SimpleOp.I32_LT_S).if_();
        rt.emitStringLit(c, "repeatInterleave requires repeats >= 1, got ");
        c.localGet(2)
                .call(rt.fnIntToStr)
                .call(rt.fnStrConcat)
                .i32Const(0)
                .call(rt.fnThrowMsg)
                .unreachable();
        c.end();
        c.localGet(0).structGet(ts.tensorType, 0).localSet(dt);
        c.localGet(0).structGet(ts.tensorType, 1).localTee(sh).arrayLen().localSet(rank);
        c.localGet(1).localSet(ax);
        c.localGet(ax)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .if_()
                .localGet(ax)
                .localGet(rank)
                .op(SimpleOp.I32_ADD)
                .localSet(ax)
                .end();
        c.localGet(sh).call(core.fnCloneI32Arr).localSet(outSh);
        c.localGet(outSh)
                .localGet(ax)
                .localGet(sh)
                .localGet(ax)
                .arrayGet(ts.i32ArrType)
                .localGet(2)
                .op(SimpleOp.I32_MUL)
                .arraySet(ts.i32ArrType);
        c.localGet(dt)
                .localGet(outSh)
                .call(core.fnZeros)
                .localTee(out)
                .structGet(ts.tensorType, 5)
                .localSet(outData);
        c.localGet(outSh).call(core.fnTotalSize).localSet(sz);
        c.localGet(rank).arrayNewDefault(ts.i32ArrType).localSet(coords);
        c.localGet(rank).arrayNewDefault(ts.i32ArrType).localSet(srcCoords);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(sz).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(srcCoords)
                .i32Const(0)
                .localGet(coords)
                .i32Const(0)
                .localGet(rank)
                .arrayCopy(ts.i32ArrType, ts.i32ArrType);
        c.localGet(srcCoords)
                .localGet(ax)
                .localGet(coords)
                .localGet(ax)
                .arrayGet(ts.i32ArrType)
                .localGet(2)
                .op(SimpleOp.I32_DIV_S)
                .arraySet(ts.i32ArrType);
        c.localGet(dt)
                .localGet(outData)
                .localGet(i)
                .localGet(dt)
                .localGet(0)
                .structGet(ts.tensorType, 5)
                .localGet(srcCoords)
                .localGet(0)
                .structGet(ts.tensorType, 2)
                .localGet(0)
                .structGet(ts.tensorType, 3)
                .call(core.fnFlatOffset)
                .call(core.fnReadBoxed)
                .call(core.fnWriteBoxed);
        c.localGet(coords).localGet(outSh).call(core.fnIncCoords).drop();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(out);
    }

    private void emitSliceUpdate(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int dt = fn.addLocal("dt", WasmValType.I32, 5);
        int sh = fn.addLocal("sh", core.refI32Arr, 5);
        int rank = fn.addLocal("rank", WasmValType.I32, 5);
        int ax = fn.addLocal("ax", WasmValType.I32, 5);
        int out = fn.addLocal("out", WasmValType.refNull(ts.tensorType), 5);
        int outData = fn.addLocal("outData", core.refAnyNonNull, 5);
        int outSt = fn.addLocal("outSt", core.refI64Arr, 5);
        int valSh = fn.addLocal("valSh", core.refI32Arr, 5);
        int valSz = fn.addLocal("valSz", WasmValType.I32, 5);
        int vCoords = fn.addLocal("vCoords", core.refI32Arr, 5);
        int oCoords = fn.addLocal("oCoords", core.refI32Arr, 5);
        int i = fn.addLocal("i", WasmValType.I32, 5);
        c.localGet(0).structGet(ts.tensorType, 0).localSet(dt);
        c.localGet(0).structGet(ts.tensorType, 1).localTee(sh).arrayLen().localSet(rank);
        c.localGet(1).localSet(ax);
        c.localGet(ax)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .if_()
                .localGet(ax)
                .localGet(rank)
                .op(SimpleOp.I32_ADD)
                .localSet(ax)
                .end();
        // Reuse in-place if reuse==1 and !isView and contiguous and offset==0
        c.localGet(4)
                .localGet(0)
                .structGet(ts.tensorType, 4)
                .op(SimpleOp.I32_EQZ)
                .op(SimpleOp.I32_AND)
                .localGet(0)
                .structGet(ts.tensorType, 3)
                .i64Const(0L)
                .op(SimpleOp.I64_EQ)
                .op(SimpleOp.I32_AND)
                .localGet(0)
                .call(core.fnIsContig)
                .op(SimpleOp.I32_AND)
                .if_();
        c.localGet(0).localSet(out);
        c.else_();
        c.localGet(0).call(fnContiguous).localSet(out);
        c.end();
        c.localGet(out).refAsNonNull().structGet(ts.tensorType, 5).localSet(outData);
        c.localGet(out).refAsNonNull().structGet(ts.tensorType, 2).localSet(outSt);
        c.localGet(3)
                .structGet(ts.tensorType, 1)
                .localTee(valSh)
                .call(core.fnTotalSize)
                .localSet(valSz);
        c.localGet(rank).arrayNewDefault(ts.i32ArrType).localSet(vCoords);
        c.localGet(rank).arrayNewDefault(ts.i32ArrType).localSet(oCoords);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(valSz).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(oCoords)
                .i32Const(0)
                .localGet(vCoords)
                .i32Const(0)
                .localGet(rank)
                .arrayCopy(ts.i32ArrType, ts.i32ArrType);
        c.localGet(oCoords)
                .localGet(ax)
                .localGet(vCoords)
                .localGet(ax)
                .arrayGet(ts.i32ArrType)
                .localGet(2)
                .op(SimpleOp.I32_ADD)
                .arraySet(ts.i32ArrType);
        c.localGet(dt)
                .localGet(outData)
                .localGet(oCoords)
                .localGet(outSt)
                .i64Const(0L)
                .call(core.fnFlatOffset)
                .localGet(dt)
                .localGet(3)
                .structGet(ts.tensorType, 5)
                .localGet(vCoords)
                .localGet(3)
                .structGet(ts.tensorType, 2)
                .localGet(3)
                .structGet(ts.tensorType, 3)
                .call(core.fnFlatOffset)
                .call(core.fnReadBoxed)
                .call(core.fnWriteBoxed);
        c.localGet(vCoords).localGet(valSh).call(core.fnIncCoords).drop();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(out).refAsNonNull();
    }

    private void emitWhere(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int dt = fn.addLocal("dt", WasmValType.I32, 3);
        int sh = fn.addLocal("sh", core.refI32Arr, 3);
        int sz = fn.addLocal("sz", WasmValType.I32, 3);
        int out = fn.addLocal("out", core.refTensor, 3);
        int outData = fn.addLocal("outData", core.refAnyNonNull, 3);
        int coords = fn.addLocal("coords", core.refI32Arr, 3);
        int i = fn.addLocal("i", WasmValType.I32, 3);
        c.localGet(1).structGet(ts.tensorType, 0).localSet(dt);
        c.localGet(0).structGet(ts.tensorType, 1).localTee(sh).call(core.fnTotalSize).localSet(sz);
        c.localGet(dt)
                .localGet(sh)
                .call(core.fnZeros)
                .localTee(out)
                .structGet(ts.tensorType, 5)
                .localSet(outData);
        c.localGet(sh).arrayLen().arrayNewDefault(ts.i32ArrType).localSet(coords);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(sz).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(dt).localGet(outData).localGet(i);
        c.localGet(0)
                .structGet(ts.tensorType, 0)
                .localGet(0)
                .structGet(ts.tensorType, 5)
                .localGet(coords)
                .localGet(0)
                .structGet(ts.tensorType, 2)
                .localGet(0)
                .structGet(ts.tensorType, 3)
                .call(core.fnFlatOffset)
                .call(core.fnReadI64)
                .i64Const(0L)
                .op(SimpleOp.I64_NE)
                .if_(core.refAnyNull);
        c.localGet(dt)
                .localGet(1)
                .structGet(ts.tensorType, 5)
                .localGet(coords)
                .localGet(1)
                .structGet(ts.tensorType, 2)
                .localGet(1)
                .structGet(ts.tensorType, 3)
                .call(core.fnFlatOffset)
                .call(core.fnReadBoxed);
        c.else_();
        c.localGet(dt)
                .localGet(2)
                .structGet(ts.tensorType, 5)
                .localGet(coords)
                .localGet(2)
                .structGet(ts.tensorType, 2)
                .localGet(2)
                .structGet(ts.tensorType, 3)
                .call(core.fnFlatOffset)
                .call(core.fnReadBoxed);
        c.end();
        c.call(core.fnWriteBoxed);
        c.localGet(coords).localGet(sh).call(core.fnIncCoords).drop();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(out);
    }

    private void emitGather(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int dt = fn.addLocal("dt", WasmValType.I32, 3);
        int srcSh = fn.addLocal("srcSh", core.refI32Arr, 3);
        int idxSh = fn.addLocal("idxSh", core.refI32Arr, 3);
        int srcR = fn.addLocal("srcR", WasmValType.I32, 3);
        int idxR = fn.addLocal("idxR", WasmValType.I32, 3);
        int ax = fn.addLocal("ax", WasmValType.I32, 3);
        int outR = fn.addLocal("outR", WasmValType.I32, 3);
        int outSh = fn.addLocal("outSh", core.refI32Arr, 3);
        int out = fn.addLocal("out", core.refTensor, 3);
        int outData = fn.addLocal("outData", core.refAnyNonNull, 3);
        int sz = fn.addLocal("sz", WasmValType.I32, 3);
        int oCoords = fn.addLocal("oCoords", core.refI32Arr, 3);
        int sCoords = fn.addLocal("sCoords", core.refI32Arr, 3);
        int iCoords = fn.addLocal("iCoords", core.refI32Arr, 3);
        int i = fn.addLocal("i", WasmValType.I32, 3);
        int j = fn.addLocal("j", WasmValType.I32, 3);
        int gIdx = fn.addLocal("gIdx", WasmValType.I32, 3);
        c.localGet(0).structGet(ts.tensorType, 0).localSet(dt);
        c.localGet(0).structGet(ts.tensorType, 1).localTee(srcSh).arrayLen().localSet(srcR);
        c.localGet(2).structGet(ts.tensorType, 1).localTee(idxSh).arrayLen().localSet(idxR);
        c.localGet(1).localSet(ax);
        c.localGet(ax)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .if_()
                .localGet(ax)
                .localGet(srcR)
                .op(SimpleOp.I32_ADD)
                .localSet(ax)
                .end();
        c.localGet(srcR)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .localGet(idxR)
                .op(SimpleOp.I32_ADD)
                .localTee(outR);
        c.arrayNewDefault(ts.i32ArrType).localSet(outSh);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(ax).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(outSh)
                .localGet(i)
                .localGet(srcSh)
                .localGet(i)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(idxR).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(outSh)
                .localGet(ax)
                .localGet(i)
                .op(SimpleOp.I32_ADD)
                .localGet(idxSh)
                .localGet(i)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(ax).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(srcR).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(outSh)
                .localGet(i)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .localGet(idxR)
                .op(SimpleOp.I32_ADD)
                .localGet(srcSh)
                .localGet(i)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(dt)
                .localGet(outSh)
                .call(core.fnZeros)
                .localTee(out)
                .structGet(ts.tensorType, 5)
                .localSet(outData);
        c.localGet(outSh).call(core.fnTotalSize).localSet(sz);
        c.localGet(outR).arrayNewDefault(ts.i32ArrType).localSet(oCoords);
        c.localGet(srcR).arrayNewDefault(ts.i32ArrType).localSet(sCoords);
        c.localGet(idxR).arrayNewDefault(ts.i32ArrType).localSet(iCoords);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(sz).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(sCoords)
                .i32Const(0)
                .localGet(oCoords)
                .i32Const(0)
                .localGet(ax)
                .arrayCopy(ts.i32ArrType, ts.i32ArrType);
        c.localGet(iCoords)
                .i32Const(0)
                .localGet(oCoords)
                .localGet(ax)
                .localGet(idxR)
                .arrayCopy(ts.i32ArrType, ts.i32ArrType);
        c.localGet(2)
                .structGet(ts.tensorType, 0)
                .localGet(2)
                .structGet(ts.tensorType, 5)
                .localGet(iCoords)
                .localGet(2)
                .structGet(ts.tensorType, 2)
                .localGet(2)
                .structGet(ts.tensorType, 3)
                .call(core.fnFlatOffset)
                .call(core.fnReadI64)
                .op(SimpleOp.I32_WRAP_I64)
                .localSet(gIdx);
        c.localGet(gIdx).i32Const(0).op(SimpleOp.I32_LT_S).if_();
        c.localGet(gIdx)
                .localGet(srcSh)
                .localGet(ax)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I32_ADD)
                .localSet(gIdx)
                .end();
        c.localGet(sCoords).localGet(ax).localGet(gIdx).arraySet(ts.i32ArrType);
        c.localGet(ax).i32Const(1).op(SimpleOp.I32_ADD).localSet(j);
        c.block().loop();
        c.localGet(j).localGet(srcR).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(sCoords)
                .localGet(j)
                .localGet(oCoords)
                .localGet(j)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .localGet(idxR)
                .op(SimpleOp.I32_ADD)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(j).i32Const(1).op(SimpleOp.I32_ADD).localSet(j).br(0);
        c.end().end();
        c.localGet(dt)
                .localGet(outData)
                .localGet(i)
                .localGet(dt)
                .localGet(0)
                .structGet(ts.tensorType, 5)
                .localGet(sCoords)
                .localGet(0)
                .structGet(ts.tensorType, 2)
                .localGet(0)
                .structGet(ts.tensorType, 3)
                .call(core.fnFlatOffset)
                .call(core.fnReadBoxed)
                .call(core.fnWriteBoxed);
        c.localGet(oCoords).localGet(outSh).call(core.fnIncCoords).drop();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(out);
    }

    private void emitCast(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int sh = fn.addLocal("sh", core.refI32Arr, 2);
        int sz = fn.addLocal("sz", WasmValType.I32, 2);
        int out = fn.addLocal("out", core.refTensor, 2);
        int outData = fn.addLocal("outData", core.refAnyNonNull, 2);
        int coords = fn.addLocal("coords", core.refI32Arr, 2);
        int i = fn.addLocal("i", WasmValType.I32, 2);
        int srcDt = fn.addLocal("srcDt", WasmValType.I32, 2);
        c.localGet(0).structGet(ts.tensorType, 0).localSet(srcDt);
        c.localGet(0).structGet(ts.tensorType, 1).localTee(sh).call(core.fnTotalSize).localSet(sz);
        c.localGet(1)
                .localGet(sh)
                .call(core.fnZeros)
                .localTee(out)
                .structGet(ts.tensorType, 5)
                .localSet(outData);
        c.localGet(sh).arrayLen().arrayNewDefault(ts.i32ArrType).localSet(coords);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(sz).op(SimpleOp.I32_GE_S).brIf(1);
        // Preserve exact integer precision for integer-to-integer casts
        c.localGet(srcDt)
                .i32Const(WasmTensorCoreGen.DT_BYTE)
                .op(SimpleOp.I32_GE_S)
                .localGet(1)
                .i32Const(WasmTensorCoreGen.DT_BYTE)
                .op(SimpleOp.I32_GE_S)
                .op(SimpleOp.I32_AND)
                .if_();
        c.localGet(1)
                .localGet(outData)
                .localGet(i)
                .localGet(srcDt)
                .localGet(0)
                .structGet(ts.tensorType, 5)
                .localGet(coords)
                .localGet(0)
                .structGet(ts.tensorType, 2)
                .localGet(0)
                .structGet(ts.tensorType, 3)
                .call(core.fnFlatOffset)
                .call(core.fnReadI64)
                .call(core.fnWriteI64);
        c.else_();
        c.localGet(1)
                .localGet(outData)
                .localGet(i)
                .localGet(srcDt)
                .localGet(0)
                .structGet(ts.tensorType, 5)
                .localGet(coords)
                .localGet(0)
                .structGet(ts.tensorType, 2)
                .localGet(0)
                .structGet(ts.tensorType, 3)
                .call(core.fnFlatOffset)
                .call(core.fnReadF64)
                .call(core.fnWriteF64);
        c.end();
        c.localGet(coords).localGet(sh).call(core.fnIncCoords).drop();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(out);
    }
}
