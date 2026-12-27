package org.babblelang.backend.wasm;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.CoerceOp;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFlagSetMeta;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.runtime.wasm.WasmRuntimeGen;

/**
 * Closed-world WebAssembly 3.0 {@code flagset of E} code generator ({@code BIP082-D2}, {@code
 * BIP082-D3}): manages per-enum cached bit-to-constant tables, {@code $BoxFlagSet} boxing/unboxing,
 * unboxed flagset intrinsics ({@code ENUM_BIT}, {@code BITS}, {@code SIZE}, {@code FROM_BITS},
 * {@code FROM_BITS_TRUNCATING}, {@code TO_STRING}, {@code HASH_CODE}), and zero-allocation {@code
 * ctz} bit-scan {@code for} loops.
 */
public final class WasmFlagSetSystem {
    private final WasmModule mod;
    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;
    private final WasmEnumSystem enums;

    /** Cached {@code fnBitTable_<enumClassId>() -> (ref $AnyArr)} per enum typeId. */
    private final Map<String, Integer> bitTableFuncs = new LinkedHashMap<>();

    public WasmFlagSetSystem(WasmProgramLinker linker) {
        this.mod = linker.module();
        this.ts = linker.types();
        this.rt = linker.runtime();
        this.enums = linker.enums();
    }

    /** Returns the Wasm {@code classId} of the enum backing {@code fs}. */
    public int enumClassId(HirFlagSetMeta fs) {
        WasmEnumSystem.EnumInfo ei = enums.byTypeId(fs.enumTypeId());
        return ei != null ? ei.ci.classId : -1;
    }

    /**
     * Lazily declares and emits a cached {@code () -> (ref $AnyArr)} table mapping each bit index
     * {@code 0..31} (or {@code 0..63}) to the corresponding canonical enum constant.
     */
    public int ensureBitTableFunc(HirFlagSetMeta fs) {
        Integer existing = bitTableFuncs.get(fs.enumTypeId());
        if (existing != null) {
            return existing;
        }
        WasmEnumSystem.EnumInfo ei = enums.byTypeId(fs.enumTypeId());
        int tableLen = fs.isWide() ? 64 : 32;
        String suffix =
                (ei != null ? ("E" + ei.ci.classId + "_") : "")
                        + WasmProgramLinker.sanitizeName(fs.enumName());
        WasmValType refNullArr = WasmValType.refNull(ts.anyArrType);
        WasmValType refArr = WasmValType.ref(ts.anyArrType);
        int gTbl =
                mod.addGlobal(
                        "G_FS_TBL_" + suffix, refNullArr, true, ts.defaultConstExpr(refNullArr));
        int fnSig = ts.internFuncType(List.of(), List.of(refArr));
        WasmModule.FuncDef fn = mod.addFunction("fs_bittable_" + suffix, fnSig, List.of());
        WasmCodeBuilder c = fn.code();
        int tbl = fn.addLocal("tbl", refNullArr, 0);

        c.globalGet(gTbl).localTee(tbl).refIsNull().op(WasmInstr.SimpleOp.I32_EQZ).if_();
        c.localGet(tbl).refAsNonNull().return_().end();

        if (ei != null && ei.fnInitConstantsDef != null) {
            c.globalGet(ei.initDoneGlobal)
                    .op(WasmInstr.SimpleOp.I32_EQZ)
                    .if_()
                    .call(ei.fnInitConstantsDef.funcIndex())
                    .end();
        }
        c.refNull(ts.anyType).i32Const(tableLen).arrayNew(ts.anyArrType).localSet(tbl);
        if (ei != null) {
            int n = Math.min(fs.constantCount(), ei.constGlobals.length);
            for (int ord = 0; ord < n; ord++) {
                long bit = fs.bitOfOrdinal(ord);
                if (bit == 0L) {
                    continue;
                }
                int bitIdx = Long.numberOfTrailingZeros(bit);
                if (bitIdx >= 0 && bitIdx < tableLen) {
                    c.localGet(tbl)
                            .refAsNonNull()
                            .i32Const(bitIdx)
                            .globalGet(ei.constGlobals[ord])
                            .arraySet(ts.anyArrType);
                }
            }
        }
        c.localGet(tbl).globalSet(gTbl);
        c.localGet(tbl).refAsNonNull();

        int idx = fn.funcIndex();
        bitTableFuncs.put(fs.enumTypeId(), idx);
        return idx;
    }

    /**
     * Boxes an unboxed {@code i32} or {@code i64} flagset value already on top of the Wasm stack
     * into {@code (ref $BoxFlagSet)}.
     */
    public void emitBoxOnStack(WasmCodeBuilder c, WasmFuncEmitter.EmitCtx ctx, HirFlagSetMeta fs) {
        int bitsLocal = ctx.newLocal("$fsBoxBits", WasmValType.I64);
        if (fs.isWide()) {
            c.localSet(bitsLocal);
        } else {
            c.op(WasmInstr.SimpleOp.I64_EXTEND_I32_U).localSet(bitsLocal);
        }
        emitStructNewBox(c, fs, bitsLocal);
    }

    /**
     * Boxes an unboxed {@code i32} or {@code i64} flagset value already on top of the Wasm stack
     * using a caller-owned {@code WasmModule.FuncDef} (for trampolines / object hooks).
     */
    public void emitBoxOnStackInFunc(
            WasmCodeBuilder c, WasmModule.FuncDef fn, int paramCount, HirFlagSetMeta fs) {
        int bitsLocal = fn.addLocal("$fsBoxBits", WasmValType.I64, paramCount);
        if (fs.isWide()) {
            c.localSet(bitsLocal);
        } else {
            c.op(WasmInstr.SimpleOp.I64_EXTEND_I32_U).localSet(bitsLocal);
        }
        emitStructNewBox(c, fs, bitsLocal);
    }

    private void emitStructNewBox(WasmCodeBuilder c, HirFlagSetMeta fs, int bitsI64Local) {
        int cid = enumClassId(fs);
        int tblFn = ensureBitTableFunc(fs);
        c.i32Const(cid).localGet(bitsI64Local).i32Const(fs.isWide() ? 1 : 0).call(tblFn);
        rt.emitStringLit(c, fs.enumName());
        c.structNew(ts.boxFlagSetType);
    }

    /**
     * Unboxes a boxed {@code (ref null $Any)} already on top of the Wasm stack to {@code i32/i64}.
     */
    public void emitUnboxOnStack(WasmCodeBuilder c, HirFlagSetMeta fs, int line) {
        c.i32Const(enumClassId(fs));
        rt.emitStringLit(c, fs.display());
        c.i32Const(line).call(fs.isWide() ? rt.fnUnboxFlagSet64 : rt.fnUnboxFlagSet32);
    }

    /** Emits {@link CoerceOp.BoxFlagSet}. */
    public void emitBoxFlagSet(WasmFuncEmitter fe, HirExpr.Coerce coerce, CoerceOp.BoxFlagSet op) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        HirFlagSetMeta fs = op.flagSet();
        fe.emitAs(coerce.operand(), fs.storageKind());
        emitBoxOnStack(ctx.code, ctx, fs);
        ctx.stackKind = PrimitiveKind.NONE;
        ctx.stackFlagSet = null;
    }

    /** Emits {@link CoerceOp.UnboxFlagSet}. */
    public void emitUnboxFlagSet(
            WasmFuncEmitter fe, HirExpr.Coerce coerce, CoerceOp.UnboxFlagSet op) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        HirFlagSetMeta fs = op.flagSet();
        HirExpr operand = coerce.operand();
        if (operand instanceof HirExpr.Coerce inner
                && inner.op() instanceof CoerceOp.BoxFlagSet bf
                && fs.enumTypeId().equals(bf.flagSet().enumTypeId())) {
            operand = inner.operand();
        }
        fe.emitExpr(operand);
        if (ctx.stackKind != fs.storageKind()) {
            fe.convertStack(ctx.stackKind, PrimitiveKind.NONE, coerce.meta().line());
            emitUnboxOnStack(ctx.code, fs, coerce.meta().line());
        }
        ctx.stackKind = fs.storageKind();
        ctx.stackFlagSet = fs;
    }

    /** Emits {@link HirIntrinsic.FlagSetOp}. */
    public void emitFlagSetOp(WasmFuncEmitter fe, HirExpr.Intrinsic in, HirIntrinsic.FlagSetOp fo) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        HirFlagSetMeta fs = fo.flagSet();
        boolean wide = fs.isWide();
        PrimitiveKind sk = fs.storageKind();
        WasmEnumSystem.EnumInfo ei = enums.byTypeId(fs.enumTypeId());

        switch (fo.kind()) {
            case ENUM_BIT -> {
                fe.emitBoxed(in.receiver());
                if (ei == null) {
                    c.drop();
                    if (wide) {
                        c.i64Const(0L);
                    } else {
                        c.i32Const(0);
                    }
                } else if (fs.isSparse()) {
                    c.refCast(ei.ci.structTypeIdx).structGet(ei.ci.structTypeIdx, ei.valueFieldIdx);
                } else {
                    int ordLocal = ctx.newLocal("$fsOrd", WasmValType.I32);
                    c.refCast(ei.ci.structTypeIdx)
                            .structGet(ei.ci.structTypeIdx, ei.ordinalFieldIdx)
                            .localSet(ordLocal);
                    if (wide) {
                        c.i64Const(1L)
                                .localGet(ordLocal)
                                .op(WasmInstr.SimpleOp.I64_EXTEND_I32_U)
                                .op(WasmInstr.SimpleOp.I64_SHL);
                    } else {
                        c.i32Const(1).localGet(ordLocal).op(WasmInstr.SimpleOp.I32_SHL);
                    }
                }
                ctx.stackKind = sk;
                ctx.stackFlagSet = fs;
            }
            case BITS -> {
                fe.emitAs(in.receiver(), sk);
                ctx.stackKind = sk;
                ctx.stackFlagSet = null;
            }
            case SIZE -> {
                fe.emitAs(in.receiver(), sk);
                if (wide) {
                    c.op(WasmInstr.SimpleOp.I64_POPCNT).op(WasmInstr.SimpleOp.I32_WRAP_I64);
                } else {
                    c.op(WasmInstr.SimpleOp.I32_POPCNT);
                }
                ctx.stackKind = PrimitiveKind.INT;
                ctx.stackFlagSet = null;
            }
            case FROM_BITS_TRUNCATING -> {
                fe.emitAs(in.args().get(0), sk);
                if (wide) {
                    if (fs.allMask() != -1L) {
                        c.i64Const(fs.allMask()).op(WasmInstr.SimpleOp.I64_AND);
                    }
                } else {
                    if (fs.intAllMask() != -1) {
                        c.i32Const(fs.intAllMask()).op(WasmInstr.SimpleOp.I32_AND);
                    }
                }
                ctx.stackKind = sk;
                ctx.stackFlagSet = fs;
            }
            case FROM_BITS -> {
                fe.emitAs(in.args().get(0), sk);
                int rawLocal = ctx.newLocal("$fsRaw", wide ? WasmValType.I64 : WasmValType.I32);
                c.localSet(rawLocal);
                boolean needsCheck = wide ? (fs.allMask() != -1L) : (fs.intAllMask() != -1);
                if (!needsCheck) {
                    int bits64 = ctx.newLocal("$fsBits64", WasmValType.I64);
                    c.localGet(rawLocal);
                    if (!wide) {
                        c.op(WasmInstr.SimpleOp.I64_EXTEND_I32_U);
                    }
                    c.localSet(bits64);
                    emitStructNewBox(c, fs, bits64);
                } else {
                    c.localGet(rawLocal);
                    if (wide) {
                        c.i64Const(~fs.allMask())
                                .op(WasmInstr.SimpleOp.I64_AND)
                                .i64Const(0L)
                                .op(WasmInstr.SimpleOp.I64_NE);
                    } else {
                        c.i32Const(~fs.intAllMask()).op(WasmInstr.SimpleOp.I32_AND);
                    }
                    c.if_(ts.anyRef());
                    c.refNull(ts.anyType);
                    c.else_();
                    int bits64 = ctx.newLocal("$fsBits64", WasmValType.I64);
                    c.localGet(rawLocal);
                    if (!wide) {
                        c.op(WasmInstr.SimpleOp.I64_EXTEND_I32_U);
                    }
                    c.localSet(bits64);
                    emitStructNewBox(c, fs, bits64);
                    c.end();
                }
                ctx.stackKind = PrimitiveKind.NONE;
                ctx.stackFlagSet = null;
            }
            case TO_STRING -> {
                fe.emitAs(in.receiver(), sk);
                if (!wide) {
                    c.op(WasmInstr.SimpleOp.I64_EXTEND_I32_U);
                }
                c.call(ensureBitTableFunc(fs)).call(rt.fnFormatFlagSet);
                ctx.stackKind = PrimitiveKind.NONE;
                ctx.stackFlagSet = null;
            }
            case HASH_CODE -> {
                fe.emitAs(in.receiver(), sk);
                if (wide) {
                    int l = ctx.newLocal("$fsHash", WasmValType.I64);
                    c.localTee(l)
                            .localGet(l)
                            .i64Const(32L)
                            .op(WasmInstr.SimpleOp.I64_SHR_U)
                            .op(WasmInstr.SimpleOp.I64_XOR)
                            .op(WasmInstr.SimpleOp.I32_WRAP_I64);
                }
                ctx.stackKind = PrimitiveKind.INT;
                ctx.stackFlagSet = null;
            }
        }
    }

    /**
     * Emits a zero-allocation {@code for e in fs} bit-scan loop using native Wasm {@code
     * i32.ctz}/{@code i64.ctz} and {@code m &= m - 1} ({@code BIP082-D3}).
     */
    public void emitForLoop(
            WasmFuncEmitter fe,
            WasmLoopEmitter loops,
            HirExpr.For f,
            PrimitiveKind resKind,
            boolean discard,
            int line) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        HirFlagSetMeta fs = f.iterable().meta().flagSet();
        boolean wide = fs.isWide();
        PrimitiveKind sk = fs.storageKind();

        int maskLocal = ctx.newLocal("$fsMask", wide ? WasmValType.I64 : WasmValType.I32);
        fe.emitAs(f.iterable(), sk);
        c.localSet(maskLocal);

        int tblLocal = ctx.newLocal("$fsTbl", WasmValType.ref(ts.anyArrType));
        c.call(ensureBitTableFunc(fs)).localSet(tblLocal);

        int tzLocal = ctx.newLocal("$fsTz", WasmValType.I32);
        int resLocal = loops.newResultLocal(resKind, discard);

        int breakDepth = ctx.pushBlock("for_fs_brk");
        loops.openResultBlock(resKind, discard);

        int loopDepth = ctx.pushBlock("for_fs_loop");
        c.loop();

        // Exit when mask == 0
        c.localGet(maskLocal);
        if (wide) {
            c.op(WasmInstr.SimpleOp.I64_EQZ);
        } else {
            c.op(WasmInstr.SimpleOp.I32_EQZ);
        }
        c.if_();
        ctx.pushBlock("for_fs_done");
        if (!discard) {
            c.localGet(resLocal);
        }
        c.br(ctx.relDepth(breakDepth));
        ctx.popBlock();
        c.end();

        // tz = ctz(mask); mask &= mask - 1 (before body so `continue` jumps straight to loop head!)
        c.localGet(maskLocal);
        if (wide) {
            c.op(WasmInstr.SimpleOp.I64_CTZ).op(WasmInstr.SimpleOp.I32_WRAP_I64).localSet(tzLocal);
            c.localGet(maskLocal)
                    .localGet(maskLocal)
                    .i64Const(1L)
                    .op(WasmInstr.SimpleOp.I64_SUB)
                    .op(WasmInstr.SimpleOp.I64_AND)
                    .localSet(maskLocal);
        } else {
            c.op(WasmInstr.SimpleOp.I32_CTZ).localSet(tzLocal);
            c.localGet(maskLocal)
                    .localGet(maskLocal)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_SUB)
                    .op(WasmInstr.SimpleOp.I32_AND)
                    .localSet(maskLocal);
        }

        loops.emitBindForLoopVar(
                f,
                () -> {
                    c.localGet(tblLocal).localGet(tzLocal).arrayGet(ts.anyArrType);
                    ctx.stackKind = PrimitiveKind.NONE;
                    ctx.stackFlagSet = null;
                },
                line);

        ctx.loops.push(new WasmFuncEmitter.LoopFrame(breakDepth, loopDepth, resKind, resLocal < 0));
        try {
            loops.emitForBody(f, resLocal, resKind);
        } finally {
            ctx.loops.pop();
        }
        c.br(ctx.relDepth(loopDepth));

        ctx.popBlock();
        c.end(); // end loop
        if (!discard) {
            c.localGet(resLocal);
        }
        ctx.popBlock();
        c.end(); // end break block
        ctx.stackKind = discard ? PrimitiveKind.NONE : resKind;
        ctx.stackFlagSet = discard ? null : f.meta().flagSet();
    }
}
