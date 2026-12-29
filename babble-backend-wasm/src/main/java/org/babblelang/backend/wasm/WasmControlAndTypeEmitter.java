package org.babblelang.backend.wasm;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.runtime.wasm.WasmArrayOpsGen;
import org.babblelang.runtime.wasm.WasmRuntimeGen;
import org.babblelang.runtime.wasm.WasmRuntimeOpsGen;

/**
 * Emits Wasm 3.0 runtime type checks/casts ({@code is}, {@code as}, {@code !}) and structured
 * control flow ({@code block}, {@code if}, {@code while}, {@code break}, {@code continue}, {@code
 * return}, {@code throw}, and 2-copy {@code try/catch/finally}) on behalf of {@link
 * WasmFuncEmitter}.
 */
final class WasmControlAndTypeEmitter {
    private final WasmFuncEmitter fn;
    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;
    private final WasmRuntimeOpsGen ops;
    private final WasmArrayOpsGen arrOps;
    private final WasmObjectSystem objects;

    WasmControlAndTypeEmitter(WasmProgramLinker linker, WasmFuncEmitter fn) {
        this.fn = fn;
        this.ts = linker.types();
        this.rt = linker.runtime();
        this.ops = linker.ops();
        this.arrOps = linker.arrays();
        this.objects = linker.objects();
    }

    // ---------------------------------------------------------------- is, as, non-null

    void emitIs(HirExpr.Is i) {
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        WasmCodeBuilder c = ctx.code;
        fn.emitBoxed(i.left());
        int valLocal = ctx.newLocal("$isVal", ts.anyRef());
        c.localSet(valLocal);
        if (i.descriptor() != null && !i.descriptor().isEmpty()) {
            emitDescCheck(c, valLocal, WasmTypeDesc.parse(i.descriptor()), false);
            ctx.stackKind = PrimitiveKind.BOOL;
            return;
        }
        if (i.target() != null && i.target().arrayDims() > 0) {
            arrOps.emitBabbleArrayTypeCheck(
                    fn, valLocal, i.target().typeId(), i.target().arrayDims());
            ctx.stackKind = PrimitiveKind.BOOL;
            return;
        }
        if (objects.emitNominalIsCheck(c, valLocal, i.target(), i.intersectionTargets())) {
            ctx.stackKind = PrimitiveKind.BOOL;
            return;
        }
        if (i.builtin() != null) {
            int bid = WasmRuntimeOpsGen.builtinId(i.builtin());
            if (bid >= 0) {
                emitBuiltinIsCheck(c, valLocal, bid);
                ctx.stackKind = PrimitiveKind.BOOL;
                return;
            }
        }
        // Null descriptor with no nominal/builtin target means `is any?` (Types.matches returns
        // true)
        c.i32Const(1);
        ctx.stackKind = PrimitiveKind.BOOL;
    }

    /**
     * Emits an i32 (0/1) type check for {@code valLocal} against a parsed {@link WasmTypeDesc}.
     * When {@code forAsCast} is true, numeric widening (e.g. {@code int} to {@code double}) is
     * accepted to match {@code org.babblelang.runtime.jvm.Types.Builtin#accepts}.
     */
    void emitDescCheck(WasmCodeBuilder c, int valLocal, WasmTypeDesc desc, boolean forAsCast) {
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        if (desc == null) {
            c.i32Const(1);
            return;
        }
        switch (desc.kind()) {
            case "null" -> c.localGet(valLocal).refIsNull();
            case "any" -> c.localGet(valLocal).refIsNull().op(WasmInstr.SimpleOp.I32_EQZ);
            case "nullable_any" -> c.i32Const(1);
            case "tuple" -> emitTupleDescCheck(c, valLocal, desc);
            case "ndarray" -> emitNdSeqDescCheck(c, valLocal, desc, false, forAsCast);
            case "slice" -> {
                if (desc.payload() != null && desc.payload().startsWith("#")) {
                    emitNdSeqDescCheck(c, valLocal, desc, true, forAsCast);
                } else {
                    c.localGet(valLocal).refTest(ts.sliceType).if_(WasmValType.I32);
                    if (desc.members().isEmpty()) {
                        c.i32Const(1);
                    } else {
                        int bLocal = ctx.newLocal("$slBack", ts.anyRef());
                        c.localGet(valLocal)
                                .refCast(ts.sliceType)
                                .structGet(
                                        ts.sliceType,
                                        org.babblelang.runtime.wasm.WasmSliceOpsGen
                                                .SLICE_BACKING_FIELD)
                                .localSet(bLocal);
                        emitDescCheck(c, bLocal, desc.members().get(0), forAsCast);
                    }
                    c.else_().i32Const(0).end();
                }
            }
            case "tensor" -> emitTensorDescCheck(c, valLocal, desc);
            case "flagset" -> {
                if (desc.payload() == null || desc.payload().isEmpty()) {
                    c.localGet(valLocal).refTest(ts.boxFlagSetType);
                } else {
                    WasmEnumSystem.EnumInfo ei = fn.linker().enums().byTypeId(desc.payload());
                    if (ei == null) {
                        c.i32Const(0);
                    } else {
                        c.localGet(valLocal).refTest(ts.boxFlagSetType).if_(WasmValType.I32);
                        c.localGet(valLocal)
                                .refCast(ts.boxFlagSetType)
                                .structGet(ts.boxFlagSetType, 0)
                                .i32Const(ei.ci.classId)
                                .op(WasmInstr.SimpleOp.I32_EQ);
                        c.else_().i32Const(0).end();
                    }
                }
            }
            case "bounded" -> emitBoundedDescCheck(c, valLocal, desc, forAsCast);
            case "fn" -> c.localGet(valLocal).refTest(ts.fnBaseType);
            case "babble" -> {
                if (!objects.emitNominalIsCheckById(c, valLocal, desc.payload())) {
                    c.i32Const(0);
                }
            }
            case "babble_array" -> {
                String p = desc.payload();
                int sep = p != null ? p.indexOf(':') : -1;
                if (sep > 0) {
                    int dims = Integer.parseInt(p.substring(0, sep));
                    arrOps.emitBabbleArrayTypeCheck(fn, valLocal, p.substring(sep + 1), dims);
                } else {
                    c.i32Const(0);
                }
            }
            case "union" -> {
                List<WasmTypeDesc> ms = desc.members();
                if (ms.isEmpty()) {
                    c.i32Const(0);
                    return;
                }
                for (int k = 0; k < ms.size(); k++) {
                    emitDescCheck(c, valLocal, ms.get(k), forAsCast);
                    if (k > 0) c.op(WasmInstr.SimpleOp.I32_OR);
                }
            }
            case "inter" -> {
                List<WasmTypeDesc> ms = desc.members();
                if (ms.isEmpty()) {
                    c.i32Const(1);
                    return;
                }
                List<LoweringTargets.IsTarget> targets = new ArrayList<>();
                boolean allNominal = true;
                for (WasmTypeDesc m : ms) {
                    if ("babble".equals(m.kind())) {
                        targets.add(
                                new LoweringTargets.IsTarget(
                                        m.payload(),
                                        org.babblelang.common.ClassShape.Kind.INTERFACE,
                                        null));
                    } else {
                        allNominal = false;
                        break;
                    }
                }
                if (allNominal && objects.emitNominalIsCheck(c, valLocal, null, targets)) {
                    return;
                }
                for (int k = 0; k < ms.size(); k++) {
                    emitDescCheck(c, valLocal, ms.get(k), forAsCast);
                    if (k > 0) c.op(WasmInstr.SimpleOp.I32_AND);
                }
            }
            case "java" -> {
                String fqcn = desc.payload();
                switch (fqcn) {
                    case "java.lang.String", "java.lang.CharSequence" ->
                            c.localGet(valLocal).refTest(ts.stringType);
                    case "java.lang.Object" ->
                            c.localGet(valLocal).refIsNull().op(WasmInstr.SimpleOp.I32_EQZ);
                    case "org.babblelang.runtime.jvm.Tuple" ->
                            c.localGet(valLocal).refTest(ts.tupleType);
                    case "org.babblelang.runtime.jvm.Slice" ->
                            c.localGet(valLocal).refTest(ts.sliceType);
                    case "org.babblelang.runtime.jvm.NdArray" ->
                            c.localGet(valLocal).refTest(ts.ndArrayType);
                    case "org.babblelang.runtime.jvm.NdSlice" ->
                            c.localGet(valLocal).refTest(ts.ndSliceType);
                    case "java.util.List" -> fn.linker().openCollections().emitIsList(c, valLocal);
                    case "java.util.Set" -> fn.linker().openCollections().emitIsSet(c, valLocal);
                    case "java.util.Collection" ->
                            fn.linker().openCollections().emitIsCollection(c, valLocal);
                    case "java.util.SortedSet" ->
                            fn.linker().openCollections().emitIsSortedSet(c, valLocal);
                    case "java.util.Map" -> fn.linker().openCollections().emitIsMap(c, valLocal);
                    case "java.util.SortedMap" ->
                            fn.linker().openCollections().emitIsSortedMap(c, valLocal);
                    case "java.util.Map$Entry" ->
                            fn.linker().openCollections().emitIsEntry(c, valLocal);
                    case "java.lang.Throwable",
                            "java.lang.Exception",
                            "java.lang.RuntimeException" ->
                            c.localGet(valLocal).refTest(ts.babbleExnType);
                    case "java.lang.Iterable" -> {
                        fn.linker().openCollections().emitIsCollection(c, valLocal);
                        c.localGet(valLocal)
                                .refTest(ts.intRangeType)
                                .op(WasmInstr.SimpleOp.I32_OR)
                                .localGet(valLocal)
                                .refTest(ts.longRangeType)
                                .op(WasmInstr.SimpleOp.I32_OR)
                                .localGet(valLocal)
                                .refTest(ts.enumRangeType)
                                .op(WasmInstr.SimpleOp.I32_OR)
                                .localGet(valLocal)
                                .refTest(ts.tupleType)
                                .op(WasmInstr.SimpleOp.I32_OR);
                        if (fn.linker().openCollections().hasAny()) {
                            for (WasmObjectSystem.ClassInfo ci : objects.allClasses()) {
                                if (ci.hir.javaInterfaces().contains(Iterable.class)) {
                                    c.localGet(valLocal)
                                            .refTest(ci.structTypeIdx)
                                            .op(WasmInstr.SimpleOp.I32_OR);
                                }
                            }
                        }
                    }
                    case "java.util.Comparator" -> {
                        c.localGet(valLocal).refTest(ts.fnBaseType);
                        for (WasmObjectSystem.ClassInfo ci : objects.allClasses()) {
                            if (ci.hir.javaInterfaces().contains(java.util.Comparator.class)) {
                                c.localGet(valLocal)
                                        .refTest(ci.structTypeIdx)
                                        .op(WasmInstr.SimpleOp.I32_OR);
                            }
                        }
                    }
                    case "java.lang.Comparable" -> {
                        c.localGet(valLocal)
                                .refTest(ts.stringType)
                                .localGet(valLocal)
                                .refTest(ts.boxBoolType)
                                .op(WasmInstr.SimpleOp.I32_OR)
                                .localGet(valLocal)
                                .refTest(ts.boxCharType)
                                .op(WasmInstr.SimpleOp.I32_OR)
                                .localGet(valLocal)
                                .refTest(ts.tupleType)
                                .op(WasmInstr.SimpleOp.I32_OR)
                                .localGet(valLocal)
                                .call(rt.fnNumRank)
                                .i32Const(0)
                                .op(WasmInstr.SimpleOp.I32_GE_S)
                                .op(WasmInstr.SimpleOp.I32_OR);
                        for (WasmObjectSystem.ClassInfo ci : objects.allClasses()) {
                            if (ci.hir.javaInterfaces().contains(Comparable.class)) {
                                c.localGet(valLocal)
                                        .refTest(ci.structTypeIdx)
                                        .op(WasmInstr.SimpleOp.I32_OR);
                            }
                        }
                    }
                    case "java.util.Iterator" -> {
                        c.localGet(valLocal)
                                .refTest(ts.collectionIterType)
                                .localGet(valLocal)
                                .refTest(ts.rangeIterType)
                                .op(WasmInstr.SimpleOp.I32_OR);
                        if (fn.linker().openCollections().hasAny()) {
                            for (WasmObjectSystem.ClassInfo ci : objects.allClasses()) {
                                if (ci.hir.javaInterfaces().contains(java.util.Iterator.class)) {
                                    c.localGet(valLocal)
                                            .refTest(ci.structTypeIdx)
                                            .op(WasmInstr.SimpleOp.I32_OR);
                                }
                            }
                        }
                    }
                    case "java.lang.Appendable" -> {
                        c.localGet(valLocal).refTest(ts.hostStreamType);
                        for (WasmObjectSystem.ClassInfo ci : objects.allClasses()) {
                            if (ci.hir.javaInterfaces().contains(Appendable.class)) {
                                c.localGet(valLocal)
                                        .refTest(ci.structTypeIdx)
                                        .op(WasmInstr.SimpleOp.I32_OR);
                            }
                        }
                    }
                    case "java.io.Writer", "java.io.PrintWriter" -> {
                        c.localGet(valLocal).refTest(ts.hostStreamType);
                    }
                    default -> {
                        org.babblelang.analysis.model.CoreRuntimeTypes.Kind coreKind =
                                org.babblelang.analysis.model.CoreRuntimeTypes.ofClassName(fqcn);
                        if (coreKind != null) {
                            switch (coreKind) {
                                case RANGE -> c.localGet(valLocal).refTest(ts.rangeBaseType);
                                case INT_RANGE, CHAR_RANGE ->
                                        c.localGet(valLocal).refTest(ts.intRangeType);
                                case LONG_RANGE -> c.localGet(valLocal).refTest(ts.longRangeType);
                                case DOUBLE_RANGE ->
                                        c.localGet(valLocal).refTest(ts.doubleRangeType);
                                case ENUM_RANGE -> c.localGet(valLocal).refTest(ts.enumRangeType);
                                case COMPARABLE_RANGE ->
                                        c.localGet(valLocal).refTest(ts.stringRangeType);
                                case EXCEPTION -> emitBabbleExnOnlyTest(c, valLocal);
                            }
                        } else if (fqcn.startsWith("[")) {
                            arrOps.emitArrayTypeCheck(fn, valLocal, fqcn);
                        } else {
                            c.i32Const(0);
                        }
                    }
                }
            }
            default -> {
                if (forAsCast && isNumericBuiltinKind(desc.kind())) {
                    int targetRank = numericRankOf(desc.kind());
                    // Accept any numeric type that widens to targetRank in the scalar DAG
                    // (float16=6 and bfloat16=7 widen to float=4 and double=5).
                    int rLocal = ctx.newLocal("$asRank", WasmValType.I32);
                    c.localGet(valLocal)
                            .call(rt.fnNumRank)
                            .localTee(rLocal)
                            .i32Const(0)
                            .op(WasmInstr.SimpleOp.I32_GE_S);
                    if (targetRank == 4) {
                        c.localGet(rLocal)
                                .i32Const(5)
                                .op(WasmInstr.SimpleOp.I32_NE)
                                .op(WasmInstr.SimpleOp.I32_AND);
                    } else if (targetRank < 4) {
                        c.localGet(rLocal)
                                .i32Const(targetRank)
                                .op(WasmInstr.SimpleOp.I32_LE_S)
                                .op(WasmInstr.SimpleOp.I32_AND);
                    }
                    return;
                }
                int bid = WasmRuntimeOpsGen.builtinId(desc.kind());
                if (bid >= 0) {
                    emitBuiltinIsCheck(c, valLocal, bid);
                } else if (desc.kind().startsWith("array")) {
                    arrOps.emitArrayTypeCheck(fn, valLocal, desc.payload());
                } else {
                    c.i32Const(0);
                }
            }
        }
    }

    /**
     * {@code bounded|int(> 0)|int:1..2147483647} ({@code BIP047-I7}): {@code is} needs the exact
     * boxed kind, {@code as} also accepts narrower integral kinds; either way the (widened) value
     * must fall in one of the closed intervals.
     */
    private void emitBoundedDescCheck(
            WasmCodeBuilder c, int valLocal, WasmTypeDesc desc, boolean forAsCast) {
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        String payload = desc.payload();
        int sep = payload.indexOf(':');
        String base = payload.substring(0, sep);
        boolean isChar = "char".equals(base);
        if (forAsCast && !isChar) {
            int rLocal = ctx.newLocal("$bndRank", WasmValType.I32);
            c.localGet(valLocal)
                    .call(rt.fnNumRank)
                    .localTee(rLocal)
                    .i32Const(0)
                    .op(WasmInstr.SimpleOp.I32_GE_S)
                    .localGet(rLocal)
                    .i32Const(numericRankOf(base))
                    .op(WasmInstr.SimpleOp.I32_LE_S)
                    .op(WasmInstr.SimpleOp.I32_AND);
        } else {
            emitBuiltinIsCheck(c, valLocal, WasmRuntimeOpsGen.builtinId(base));
        }
        c.if_(WasmValType.I32);
        ctx.pushBlock("is_bounded");
        int vLocal = ctx.newLocal("$bndVal", WasmValType.I64);
        c.localGet(valLocal).i32Const(0);
        if (isChar) {
            c.call(rt.unboxFuncFor(PrimitiveKind.CHAR)).op(WasmInstr.SimpleOp.I64_EXTEND_I32_U);
        } else {
            c.call(rt.unboxFuncFor(PrimitiveKind.LONG));
        }
        c.localSet(vLocal);
        String[] parts = payload.substring(sep + 1).split(";", -1);
        for (int k = 0; k < parts.length; k++) {
            int dots = parts[k].indexOf("..", 1);
            long lo = Long.parseLong(parts[k].substring(0, dots));
            long hi = Long.parseLong(parts[k].substring(dots + 2));
            c.localGet(vLocal)
                    .i64Const(lo)
                    .op(WasmInstr.SimpleOp.I64_GE_S)
                    .localGet(vLocal)
                    .i64Const(hi)
                    .op(WasmInstr.SimpleOp.I64_LE_S)
                    .op(WasmInstr.SimpleOp.I32_AND);
            if (k > 0) {
                c.op(WasmInstr.SimpleOp.I32_OR);
            }
        }
        c.else_().i32Const(0);
        ctx.popBlock();
        c.end();
    }

    private void emitNdSeqDescCheck(
            WasmCodeBuilder c,
            int valLocal,
            WasmTypeDesc desc,
            boolean isSlice,
            boolean forAsCast) {
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        String payload = desc.payload() == null ? "" : desc.payload();
        String spec = isSlice && payload.startsWith("#") ? payload.substring(1) : payload;
        int c1 = spec.indexOf(':');
        int c2 = c1 >= 0 ? spec.indexOf(':', c1 + 1) : -1;
        int expRank = c1 > 0 ? Integer.parseInt(spec.substring(0, c1)) : -1;
        int[] expDims = new int[0];
        if (expRank > 0 && c2 > c1 + 1) {
            String[] ds = spec.substring(c1 + 1, c2).split(",", -1);
            expDims = new int[ds.length];
            for (int i = 0; i < ds.length; i++) {
                expDims[i] = Integer.parseInt(ds[i]);
            }
        }
        c.localGet(valLocal).i32Const(isSlice ? 1 : 0).i32Const(expRank);
        for (int d : expDims) {
            c.i32Const(d);
        }
        c.arrayNewFixed(ts.i32ArrType, expDims.length);
        c.call(fn.linker().ndSeqBridge().fnSeqTypeCheck);
        if (!desc.members().isEmpty()) {
            c.if_(WasmValType.I32);
            ctx.pushBlock("is_ndseq_el");
            int bLocal = ctx.newLocal("$ndBack", ts.anyRef());
            if (isSlice) {
                c.localGet(valLocal)
                        .refTest(ts.sliceType)
                        .if_(ts.anyRef())
                        .localGet(valLocal)
                        .refCast(ts.sliceType)
                        .structGet(
                                ts.sliceType,
                                org.babblelang.runtime.wasm.WasmSliceOpsGen.SLICE_BACKING_FIELD)
                        .else_()
                        .localGet(valLocal)
                        .refCast(ts.ndSliceType)
                        .structGet(ts.ndSliceType, 0)
                        .end()
                        .localSet(bLocal);
            } else {
                c.localGet(valLocal)
                        .refTest(ts.arrayBaseType)
                        .if_(ts.anyRef())
                        .localGet(valLocal)
                        .else_()
                        .localGet(valLocal)
                        .refCast(ts.ndArrayType)
                        .structGet(ts.ndArrayType, 0)
                        .end()
                        .localSet(bLocal);
            }
            emitDescCheck(c, bLocal, desc.members().get(0), forAsCast);
            c.else_().i32Const(0);
            ctx.popBlock();
            c.end();
        }
    }

    private void emitTensorDescCheck(WasmCodeBuilder c, int valLocal, WasmTypeDesc desc) {
        // payload format: <dtype>:<rank>:<dims> where dtype is '*' or name, rank is -1 or N
        String payload = desc.payload();
        int expDt = -1;
        int expRank = -1;
        int[] expDims = new int[0];
        if (payload != null && !payload.isEmpty()) {
            String[] parts = payload.split(":", -1);
            if (parts.length >= 1 && !"*".equals(parts[0]) && !parts[0].isEmpty()) {
                expDt = org.babblelang.runtime.wasm.WasmTensorCoreGen.dtypeCode(parts[0]);
            }
            if (parts.length >= 2 && !parts[1].isEmpty()) {
                expRank = Integer.parseInt(parts[1]);
            }
            if (parts.length >= 3 && !parts[2].isEmpty() && expRank > 0) {
                String[] ds = parts[2].split(",", -1);
                expDims = new int[ds.length];
                for (int i = 0; i < ds.length; i++) {
                    expDims[i] = Integer.parseInt(ds[i]);
                }
            }
        }
        c.localGet(valLocal).i32Const(expDt).i32Const(expRank);
        for (int d : expDims) {
            c.i32Const(d);
        }
        c.arrayNewFixed(ts.i32ArrType, expDims.length);
        c.call(fn.linker().tensorCore().fnTensorTypeCheck);
    }

    private void emitTupleDescCheck(WasmCodeBuilder c, int valLocal, WasmTypeDesc desc) {
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        List<WasmTypeDesc> elems = desc.members();
        c.localGet(valLocal).refTest(ts.tupleType).if_(WasmValType.I32);
        ctx.pushBlock("is_tup");
        int arrLocal = ctx.newLocal("$tupArr", WasmValType.refNull(ts.anyArrType));
        c.localGet(valLocal)
                .refCast(ts.tupleType)
                .structGet(ts.tupleType, 0)
                .localTee(arrLocal)
                .refAsNonNull()
                .arrayLen()
                .i32Const(elems.size())
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_(WasmValType.I32);
        ctx.pushBlock("is_tup_len");
        emitTupleElemDescChecks(c, arrLocal, elems, 0);
        c.else_().i32Const(0);
        ctx.popBlock();
        c.end();
        c.else_().i32Const(0);
        ctx.popBlock();
        c.end();
    }

    private void emitTupleElemDescChecks(
            WasmCodeBuilder c, int arrLocal, List<WasmTypeDesc> elems, int idx) {
        if (idx >= elems.size()) {
            c.i32Const(1);
            return;
        }
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        int eLocal = ctx.newLocal("$tupEl", ts.anyRef());
        c.localGet(arrLocal).refAsNonNull().i32Const(idx).arrayGet(ts.anyArrType).localSet(eLocal);
        emitDescCheck(c, eLocal, elems.get(idx), false);
        c.if_(WasmValType.I32);
        ctx.pushBlock("is_tup_el");
        emitTupleElemDescChecks(c, arrLocal, elems, idx + 1);
        c.else_().i32Const(0);
        ctx.popBlock();
        c.end();
    }

    private static boolean isNumericBuiltinKind(String k) {
        return switch (k) {
            case "byte", "short", "int", "long", "float", "double" -> true;
            default -> false;
        };
    }

    private static int numericRankOf(String k) {
        return switch (k) {
            case "byte" -> 0;
            case "short" -> 1;
            case "int" -> 2;
            case "long" -> 3;
            case "float" -> 4;
            case "double" -> 5;
            default -> -1;
        };
    }

    void emitAsExpr(HirExpr.As a) {
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        WasmCodeBuilder c = ctx.code;
        String descStr = a.targetDescriptor();
        WasmTypeDesc desc = descStr != null ? WasmTypeDesc.parse(descStr) : null;
        if (desc == null && a.target() != null) {
            desc =
                    a.target().arrayDims() > 0
                            ? new WasmTypeDesc(
                                    "babble_array",
                                    a.target().typeId(),
                                    a.target().arrayDims() + ":" + a.target().typeId(),
                                    List.of())
                            : new WasmTypeDesc(
                                    "babble", a.target().typeId(), a.target().typeId(), List.of());
        }
        if (desc == null) {
            fn.emitAs(a.left(), a.meta().kind());
            return;
        }
        fn.emitBoxed(a.left());
        int tmp = ctx.newLocal("$asTmp", ts.anyRef());
        c.localSet(tmp);
        emitDescCheck(c, tmp, desc, true);
        c.op(WasmInstr.SimpleOp.I32_EQZ).if_();
        if ("babble".equals(desc.kind()) && desc.payload() != null && !desc.payload().isEmpty()) {
            int gotStr = ctx.newLocal("$asGot", WasmValType.refNull(ts.stringType));
            c.localGet(tmp).call(ops.fnDescribeType).localTee(gotStr).refAsNonNull();
            rt.emitStringLit(c, desc.display());
            c.call(rt.fnStrEq)
                    .localGet(tmp)
                    .refTest(ts.objectType)
                    .op(WasmInstr.SimpleOp.I32_AND)
                    .if_();
            rt.emitStringLit(c, "Type error: expected " + desc.display() + ", got ");
            c.localGet(gotStr).refAsNonNull().call(rt.fnStrConcat);
            rt.emitStringLit(c, " (expected " + desc.payload() + ", got ");
            c.call(rt.fnStrConcat)
                    .localGet(tmp)
                    .refCast(ts.objectType)
                    .structGet(ts.objectType, 0)
                    .structGet(ts.vtableType, 12)
                    .call(rt.fnStrConcat);
            rt.emitStringLit(c, ")");
            c.call(rt.fnStrConcat)
                    .i32Const(a.meta().line())
                    .call(rt.fnThrowMsg)
                    .unreachable()
                    .end();
            rt.emitStringLit(c, "Type error: expected " + desc.display() + ", got ");
            c.localGet(gotStr)
                    .refAsNonNull()
                    .call(rt.fnStrConcat)
                    .i32Const(a.meta().line())
                    .call(rt.fnThrowMsg)
                    .unreachable();
        } else if ("tensor".equals(desc.kind())) {
            c.localGet(tmp).refTest(ts.tensorType).if_();
            rt.emitStringLit(c, "Tensor shape mismatch: expected " + desc.display() + ", got ");
            c.localGet(tmp).call(fn.linker().tensorCore().fnTensorFmt).call(rt.fnStrConcat);
            c.i32Const(fn.siteId(a)).call(rt.fnThrowMsg).unreachable();
            c.else_();
            rt.emitStringLit(c, "Type error: expected " + desc.display() + ", got ");
            c.localGet(tmp).call(ops.fnDescribeType).call(rt.fnStrConcat);
            c.i32Const(fn.siteId(a)).call(rt.fnThrowMsg).unreachable();
            c.end();
        } else {
            rt.emitStringLit(c, "Type error: expected " + desc.display() + ", got ");
            c.localGet(tmp).call(ops.fnDescribeType).call(rt.fnStrConcat);
            c.i32Const(fn.siteId(a)).call(rt.fnThrowMsg).unreachable();
        }
        c.end();

        // Direct unbox when the result feeds a primitive stack kind: emitDescCheck already
        // validated the type (and numeric widening rank), so skip intermediate fnWidenNumeric
        // box allocation (BIP073-D7).
        if (a.meta().flagSet() != null) {
            c.localGet(tmp);
            fn.linker().flagSets().emitUnboxOnStack(c, a.meta().flagSet(), a.meta().line());
            ctx.stackKind = a.meta().kind();
            ctx.stackFlagSet = a.meta().flagSet();
            return;
        }
        if (a.meta().kind().isPrimitive()) {
            c.localGet(tmp).i32Const(a.meta().line()).call(rt.unboxFuncFor(a.meta().kind()));
            ctx.stackKind = a.meta().kind();
            return;
        }

        // Numeric widening conversion when target is a numeric type or a union containing numeric
        // member(s)
        int[] unionNumRanks = numericTargetRanks(desc);
        if (unionNumRanks.length == 1 && unionNumRanks[0] > 0) {
            int rank = unionNumRanks[0];
            c.localGet(tmp)
                    .refIsNull()
                    .if_(ts.anyRef())
                    .refNull(ts.anyType)
                    .else_()
                    .localGet(tmp)
                    .call(rt.fnNumRank)
                    .i32Const(0)
                    .op(WasmInstr.SimpleOp.I32_GE_S)
                    .if_(ts.anyRef())
                    .localGet(tmp)
                    .i32Const(rank)
                    .call(rt.fnWidenNumeric)
                    .else_()
                    .localGet(tmp)
                    .end()
                    .end();
        } else if (unionNumRanks.length > 1) {
            // Multiple numeric members sorted ascending: widen to the smallest rank >= actual rank
            int rLocal = ctx.newLocal("$asURank", WasmValType.I32);
            c.localGet(tmp)
                    .call(rt.fnNumRank)
                    .localTee(rLocal)
                    .i32Const(0)
                    .op(WasmInstr.SimpleOp.I32_GE_S)
                    .if_(ts.anyRef());
            for (int ri = 0; ri < unionNumRanks.length; ri++) {
                int targetR = unionNumRanks[ri];
                if (ri < unionNumRanks.length - 1) {
                    c.localGet(rLocal)
                            .i32Const(targetR)
                            .op(WasmInstr.SimpleOp.I32_LE_S)
                            .if_(ts.anyRef())
                            .localGet(tmp)
                            .i32Const(targetR)
                            .call(rt.fnWidenNumeric)
                            .else_();
                } else {
                    c.localGet(tmp).i32Const(targetR).call(rt.fnWidenNumeric);
                }
            }
            for (int ri = 0; ri < unionNumRanks.length - 1; ri++) {
                c.end();
            }
            c.else_().localGet(tmp).end();
        } else {
            c.localGet(tmp);
        }
        ctx.stackKind = PrimitiveKind.NONE;
    }

    private static int[] numericTargetRanks(WasmTypeDesc desc) {
        if (isNumericBuiltinKind(desc.kind())) {
            return new int[] {numericRankOf(desc.kind())};
        }
        if ("bounded".equals(desc.kind())) {
            String base = desc.payload().substring(0, desc.payload().indexOf(':'));
            return isNumericBuiltinKind(base) ? new int[] {numericRankOf(base)} : new int[0];
        }
        if ("union".equals(desc.kind())) {
            java.util.TreeSet<Integer> ranks = new java.util.TreeSet<>();
            collectNumericUnionRanks(desc, ranks);
            if (!ranks.isEmpty()) {
                return ranks.stream().mapToInt(Integer::intValue).toArray();
            }
        }
        return new int[0];
    }

    private static void collectNumericUnionRanks(WasmTypeDesc desc, java.util.Set<Integer> out) {
        if (isNumericBuiltinKind(desc.kind())) {
            out.add(numericRankOf(desc.kind()));
        } else if ("union".equals(desc.kind())) {
            for (WasmTypeDesc m : desc.members()) {
                collectNumericUnionRanks(m, out);
            }
        }
    }

    void emitNonNull(HirExpr.Coerce expr, org.babblelang.ir.hir.CoerceOp.NonNull n) {
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        WasmCodeBuilder c = ctx.code;
        fn.emitBoxed(expr.operand());
        int tmp = ctx.newLocal("$nnTmp", ts.anyRef());
        c.localTee(tmp).refIsNull().if_();
        rt.emitStringLit(
                c,
                "Type error: expected "
                        + (n.expectedType() != null ? n.expectedType() : "any")
                        + ", got null");
        c.i32Const(fn.siteId(expr)).call(rt.fnThrowMsg).unreachable().end();
        c.localGet(tmp);
        ctx.stackKind = PrimitiveKind.NONE;
        if (expr.meta().kind().isPrimitive()) {
            fn.convertStack(PrimitiveKind.NONE, expr.meta().kind(), expr.meta().line());
        }
    }

    // ---------------------------------------------------------------- control flow: block, if,
    // while, break, continue, return

    void emitBlock(HirExpr.Block b) {
        emitBlock(b, false);
    }

    /** Emits a block; with {@code discard}, every statement is emitted for effect only. */
    void emitBlock(HirExpr.Block b, boolean discard) {
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        if (b.opensNamespaceScope()) {
            Map<String, Integer> scope = new HashMap<>();
            for (String name : b.declaredNames()) {
                int local = ctx.newLocal("ns_" + name, ts.anyRef());
                ctx.code.globalGet(rt.gUndefined).localSet(local);
                scope.put(name, local);
            }
            ctx.nsScopes.add(scope);
        }
        for (HirVar v : b.declaredVars()) {
            fn.allocateLocalVar(v);
        }
        try {
            if (discard) {
                for (HirExpr stmt : b.statements()) {
                    fn.emitVoid(stmt);
                }
            } else {
                fn.emitStmtList(b.statements(), b.meta().kind());
                fn.widenStackRank(b.innerWideningRank(), b.meta().line());
            }
        } finally {
            if (b.opensNamespaceScope()) {
                ctx.nsScopes.remove(ctx.nsScopes.size() - 1);
            }
        }
    }

    /** Deterministic sequential lowering of {@code parallel (...) [then (...)]} on Wasm 3.0. */
    void emitParallel(HirExpr.Parallel p) {
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        WasmCodeBuilder c = ctx.code;
        int n = p.branches().size();
        int[] branchResultLocals = new int[n];
        PrimitiveKind[] branchKinds = new PrimitiveKind[n];
        // Evaluate every branch sequentially left-to-right BEFORE entering join scope so
        // sibling branches cannot observe each other's bindings.
        for (int i = 0; i < n; i++) {
            HirExpr.ParallelBranch br = p.branches().get(i);
            if (br.target() != null) {
                PrimitiveKind tk = br.target().primitiveKind();
                branchKinds[i] = tk;
                fn.emitAs(br.value(), tk);
                int tmp = ctx.newLocal("par_br_" + i, ts.valTypeFor(tk));
                c.localSet(tmp);
                branchResultLocals[i] = tmp;
            } else if (br.name() != null && p.hasJoin()) {
                branchKinds[i] = PrimitiveKind.NONE;
                fn.emitBoxed(br.value());
                int tmp = ctx.newLocal("par_br_" + i, ts.anyRef());
                c.localSet(tmp);
                branchResultLocals[i] = tmp;
            } else {
                branchKinds[i] = PrimitiveKind.NONE;
                fn.emitBoxed(br.value());
                c.drop();
                branchResultLocals[i] = -1;
            }
        }
        if (!p.hasJoin()) {
            c.refNull(ts.anyType);
            ctx.stackKind = PrimitiveKind.NONE;
            return;
        }
        Map<String, Integer> nsScope = null;
        if (p.joinOpensNamespaceScope()) {
            nsScope = new HashMap<>();
            for (String name : p.joinDeclaredNames()) {
                int local = ctx.newLocal("ns_" + name, ts.anyRef());
                c.globalGet(rt.gUndefined).localSet(local);
                nsScope.put(name, local);
            }
            ctx.nsScopes.add(nsScope);
        }
        for (HirVar v : p.joinDeclaredVars()) {
            fn.allocateLocalVar(v);
        }
        for (int i = 0; i < n; i++) {
            HirExpr.ParallelBranch br = p.branches().get(i);
            if (branchResultLocals[i] < 0) {
                continue;
            }
            if (br.target() != null) {
                fn.allocateLocalVar(br.target());
                WasmFuncEmitter.VarSlot slot = ctx.vars.get(br.target().id());
                c.localGet(branchResultLocals[i]);
                ctx.stackKind = branchKinds[i];
                fn.storeVarSlotAndKeep(slot, true);
                c.drop();
            } else if (nsScope != null && br.name() != null) {
                Integer local = nsScope.get(br.name());
                if (local != null) {
                    c.localGet(branchResultLocals[i]).localSet(local);
                }
            }
        }
        try {
            fn.emitStmtList(p.joinBody(), p.meta().kind());
        } finally {
            if (nsScope != null) {
                ctx.nsScopes.remove(ctx.nsScopes.size() - 1);
            }
        }
    }

    void emitIf(HirExpr.If i) {
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        WasmCodeBuilder c = ctx.code;
        PrimitiveKind resKind = i.meta().kind();
        if (resKind == PrimitiveKind.DOUBLE && tryEmitF64Trunc(i)) {
            return;
        }
        fn.emitTruthValue(i.cond());
        c.if_(ts.valTypeFor(resKind));
        ctx.pushBlock("if");
        fn.emitAs(i.thenBranch(), resKind);
        c.else_();
        if (i.elseBranch() != null) {
            fn.emitAs(i.elseBranch(), resKind);
        } else {
            ts.emitDefaultValue(c, ts.valTypeFor(resKind));
        }
        ctx.popBlock();
        c.end();
        ctx.stackKind = resKind;
    }

    /**
     * Lowers {@code if x < 0.0 then (Math.ceil(x)) else (Math.floor(x))} (including {@code
     * std/math.trunc}, whether direct or cross-module inlined) to a single {@code f64.trunc}
     * instruction ({@code BIP073-D8}, {@code BIP073-Q7}).
     */
    private boolean tryEmitF64Trunc(HirExpr.If i) {
        if (i.elseBranch() == null) {
            return false;
        }
        HirExpr cond = unwrapTransparent(i.cond());
        if (!(cond instanceof HirExpr.Binary b) || b.op() != HirExpr.BinaryOp.LT) {
            return false;
        }
        if (!(unwrapTransparent(b.left()) instanceof HirExpr.VarRead vr)
                || vr.meta().kind() != PrimitiveKind.DOUBLE) {
            return false;
        }
        if (!(unwrapTransparent(b.right()) instanceof HirExpr.Const rc)
                || !(rc.value() instanceof Double d)
                || d != 0.0) {
            return false;
        }
        if (!isMathUnaryOnVar(unwrapTransparent(i.thenBranch()), "ceil", vr.var().id())
                || !isMathUnaryOnVar(unwrapTransparent(i.elseBranch()), "floor", vr.var().id())) {
            return false;
        }
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        fn.emitAs(vr, PrimitiveKind.DOUBLE);
        ctx.code.op(WasmInstr.SimpleOp.F64_TRUNC);
        ctx.stackKind = PrimitiveKind.DOUBLE;
        return true;
    }

    private static HirExpr unwrapTransparent(HirExpr e) {
        while (e instanceof HirExpr.Block blk && blk.isTransparentSingleExpr()) {
            e = blk.statements().get(0);
        }
        return e;
    }

    private static boolean isMathUnaryOnVar(HirExpr expr, String methodName, int varId) {
        if (!(expr instanceof HirExpr.Call call)
                || !(call.target() instanceof HirCallTarget.JavaMethod jm)
                || !jm.pureStaticReceiver()
                || call.args().size() != 1) {
            return false;
        }
        if (jm.target().method() == null) {
            return false;
        }
        String owner = jm.target().method().getDeclaringClass().getName();
        if (!"java.lang.Math".equals(owner) && !"java.lang.StrictMath".equals(owner)) {
            return false;
        }
        if (!methodName.equals(jm.target().method().getName())) {
            return false;
        }
        return unwrapTransparent(call.argExpr(0)) instanceof HirExpr.VarRead vr
                && vr.var().id() == varId;
    }

    /** A statement-position {@code if}: no result type, branches emitted for effect only. */
    void emitIfVoid(HirExpr.If i) {
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        WasmCodeBuilder c = ctx.code;
        fn.emitTruthValue(i.cond());
        c.if_();
        ctx.pushBlock("if");
        fn.emitVoid(i.thenBranch());
        if (i.elseBranch() != null) {
            c.else_();
            fn.emitVoid(i.elseBranch());
        }
        ctx.popBlock();
        c.end();
        ctx.stackKind = PrimitiveKind.NONE;
    }

    /** A {@code while} loop; with {@code discard}, its value is never materialized. */
    void emitWhile(HirExpr.While w, boolean discard) {
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        WasmCodeBuilder c = ctx.code;
        PrimitiveKind resKind = discard ? PrimitiveKind.NONE : w.meta().kind();
        int resLocal = -1;
        if (!discard) {
            resLocal = ctx.newLocal("$whileRes", ts.valTypeFor(resKind));
            ts.emitDefaultValue(c, ts.valTypeFor(resKind));
            c.localSet(resLocal);
        }
        int breakDepth = ctx.pushBlock("while_brk");
        if (discard) {
            c.block();
        } else {
            c.block(ts.valTypeFor(resKind));
        }
        int contDepth = ctx.pushBlock("while_loop");
        c.loop();
        WasmFuncEmitter.LoopFrame loop =
                new WasmFuncEmitter.LoopFrame(breakDepth, contDepth, resKind, discard);
        ctx.loops.push(loop);
        try {
            fn.emitTruthValue(w.cond());
            c.if_();
            ctx.pushBlock("while_if");
            if (discard) {
                fn.emitVoid(w.body());
            } else {
                fn.emitAs(w.body(), resKind);
                c.localSet(resLocal);
            }
            c.br(ctx.relDepth(contDepth));
            ctx.popBlock();
            c.end();
        } finally {
            ctx.loops.pop();
        }
        ctx.popBlock();
        c.end(); // end loop
        if (!discard) {
            c.localGet(resLocal);
        }
        ctx.popBlock();
        c.end(); // end block
        ctx.stackKind = resKind;
    }

    void emitBreak(HirExpr.Break b) {
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        WasmCodeBuilder c = ctx.code;
        WasmFuncEmitter.LoopFrame targetLoop = ctx.loops.peek();
        if (targetLoop == null) {
            rt.emitStringLit(c, "break outside of loop");
            c.i32Const(fn.siteId(b)).call(rt.fnThrowMsg).unreachable();
            ctx.stackKind = PrimitiveKind.NONE;
            return;
        }
        WasmFuncEmitter.FinallyFrame innerFin = innermostFinallyInside(targetLoop);
        if (targetLoop.discard()) {
            if (b.value() != null) {
                fn.emitVoid(b.value());
            }
            if (innerFin != null) {
                c.i32Const(2)
                        .localSet(innerFin.exitKindLocal())
                        .br(ctx.relDepth(innerFin.normalDepth()));
            } else {
                c.br(ctx.relDepth(targetLoop.breakDepth()));
            }
            ctx.stackKind = b.meta().kind();
            return;
        }
        if (b.value() != null) {
            fn.emitAs(b.value(), targetLoop.resultKind());
        } else {
            ts.emitDefaultValue(c, ts.valTypeFor(targetLoop.resultKind()));
        }
        if (innerFin != null) {
            fn.convertRawValue(targetLoop.resultKind(), innerFin.brkKind(), b.meta().line());
            c.localSet(innerFin.brkValLocal())
                    .i32Const(2)
                    .localSet(innerFin.exitKindLocal())
                    .br(ctx.relDepth(innerFin.normalDepth()));
        } else {
            c.br(ctx.relDepth(targetLoop.breakDepth()));
        }
        ctx.stackKind = b.meta().kind();
    }

    void emitContinue() {
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        WasmCodeBuilder c = ctx.code;
        WasmFuncEmitter.LoopFrame targetLoop = ctx.loops.peek();
        if (targetLoop == null) {
            rt.emitStringLit(c, "continue outside of loop");
            c.i32Const(0).call(rt.fnThrowMsg).unreachable();
            ctx.stackKind = PrimitiveKind.NONE;
            return;
        }
        WasmFuncEmitter.FinallyFrame innerFin = innermostFinallyInside(targetLoop);
        if (innerFin != null) {
            c.i32Const(3)
                    .localSet(innerFin.exitKindLocal())
                    .br(ctx.relDepth(innerFin.normalDepth()));
        } else {
            c.br(ctx.relDepth(targetLoop.continueDepth()));
        }
        ctx.stackKind = PrimitiveKind.NONE;
    }

    void emitReturn(HirExpr.Return r) {
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        WasmCodeBuilder c = ctx.code;
        if (r.value() != null) {
            fn.emitAndWiden(r.value());
            fn.widenStackRank(r.meta().wideningRank(), r.meta().line());
            fn.convertStack(ctx.stackKind, ctx.fnReturnKind, r.meta().line(), ctx.fnReturnFlagSet);
        } else {
            ts.emitDefaultValue(c, ts.valTypeFor(ctx.fnReturnKind));
        }
        WasmFuncEmitter.FinallyFrame innerFin = ctx.finallies.peek();
        if (innerFin != null) {
            c.localSet(innerFin.retValLocal())
                    .i32Const(1)
                    .localSet(innerFin.exitKindLocal())
                    .br(ctx.relDepth(innerFin.normalDepth()));
        } else {
            if (org.babblelang.runtime.wasm.WasmLinearArrayEmitter.hasLinearCleanup(ctx)) {
                int retTmp = ctx.newLocal("$linRetTmp", ts.valTypeFor(ctx.fnReturnKind));
                c.localSet(retTmp);
                org.babblelang.runtime.wasm.WasmLinearArrayEmitter.emitCleanup(
                        ctx, fn.linker().linearMem());
                c.localGet(retTmp);
            }
            c.return_();
        }
        ctx.stackKind = r.meta().kind();
    }

    private static final int EXIT_RETURN = 1;
    private static final int EXIT_BREAK = 2;
    private static final int EXIT_CONTINUE = 4;

    /**
     * The exits ({@link #EXIT_RETURN}, {@link #EXIT_BREAK}, {@link #EXIT_CONTINUE}) that code in
     * {@code t} may take through its {@code finally}, over-approximated: any {@code return}, and
     * any {@code break} or {@code continue} outside the body (or {@code while} condition) of a loop
     * nested in {@code t} ({@code BIP071-D7}).
     */
    private static int finallyExits(HirExpr t) {
        int[] exits = {0};
        scanExits(t, false, exits);
        return exits[0];
    }

    private static void scanExits(HirExpr e, boolean inLoop, int[] exits) {
        switch (e) {
            case HirExpr.Return ignored -> exits[0] |= EXIT_RETURN;
            case HirExpr.Break ignored -> exits[0] |= inLoop ? 0 : EXIT_BREAK;
            case HirExpr.Continue ignored -> exits[0] |= inLoop ? 0 : EXIT_CONTINUE;
            default -> {}
        }
        e.forEachChild(child -> {
            if (child != null) {
                scanExits(child, inLoop || isLoopInterior(e, child), exits);
            }
        });
    }

    /** Whether {@code child} of {@code e} runs with {@code e}'s loop as the break target. */
    private static boolean isLoopInterior(HirExpr e, HirExpr child) {
        if (e instanceof HirExpr.While w) {
            return child == w.body() || child == w.cond();
        }
        if (e instanceof HirExpr.For f) {
            for (HirExpr stmt : f.body()) {
                if (stmt == child) {
                    return true;
                }
            }
        }
        return false;
    }

    private WasmFuncEmitter.FinallyFrame innermostFinallyInside(WasmFuncEmitter.LoopFrame loop) {
        WasmFuncEmitter.FinallyFrame top = fn.ctx().finallies.peek();
        if (top != null && top.enclosingLoop() == loop) {
            return top;
        }
        return null;
    }

    // ---------------------------------------------------------------- BIP028 try / catch / 2-copy
    // finally / throw (BIP025-D13)

    void emitThrow(HirExpr.Throw t) {
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        WasmCodeBuilder c = ctx.code;
        fn.emitBoxed(t.value());
        int tmp = ctx.newLocal("$throwVal", ts.anyRef());
        int site = fn.siteId(t);
        c.localTee(tmp).refIsNull().if_();
        rt.emitStringLit(c, "Cannot throw null");
        c.i32Const(site).call(rt.fnThrowMsg).unreachable().end();
        if (rt.impCaptureStack >= 0) {
            c.localGet(tmp).refTest(ts.babbleExnType).op(WasmInstr.SimpleOp.I32_EQZ).if_();
            c.call(rt.impCaptureStack);
            c.end();
        }
        c.localGet(tmp).refAsNonNull().i32Const(site).throw_(rt.babbleExnTag);
        ctx.stackKind = t.meta().kind();
    }

    void emitTry(HirExpr.Try t) {
        boolean hasNonEmptyFinally = t.hasFinally() && !t.finallyBody().isEmpty();
        if (!hasNonEmptyFinally) {
            emitTryCatchOnly(t, t.meta().kind());
            return;
        }
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        WasmCodeBuilder c = ctx.code;
        PrimitiveKind resKind = t.meta().kind();
        int resLocal = ctx.newLocal("$tryRes", ts.valTypeFor(resKind));
        int exitKindLocal = ctx.newLocal("$exitKind", WasmValType.I32);
        int retValLocal = ctx.newLocal("$finRet", ts.valTypeFor(ctx.fnReturnKind));
        WasmFuncEmitter.LoopFrame enclosingLoop = ctx.loops.peek();
        PrimitiveKind brkKind =
                enclosingLoop != null ? enclosingLoop.resultKind() : PrimitiveKind.NONE;
        int brkValLocal = ctx.newLocal("$finBrk", ts.valTypeFor(brkKind));

        int exnValLocal = ctx.newLocal("$finExnVal", ts.anyRef());
        int exnLineLocal = ctx.newLocal("$finExnLine", WasmValType.I32);
        int exnRefLocal = ctx.newLocal("$finExnRef", WasmValType.EXNREF);

        int exits = finallyExits(t);
        if (exits != 0) {
            c.i32Const(0).localSet(exitKindLocal);
        }

        // Structured 2-copy finally (BIP025-D13):
        //   block $done (result R)
        //     block $unwind (result (ref $Any) i32 (ref exn))
        //       block $normal
        //         try_table (catch_ref $babble_exn $unwind)
        //           <try + catches -> resLocal>
        //         end
        //       end ;; $normal (normal completion OR intercepted return/break/continue!)
        //       <Copy 1: finallyBody>
        //       <dispatch exitKindLocal: 1=return, 2=break, 3=continue, 0=br $done with resLocal>
        //     end ;; $unwind -> stack: (ref $Any) i32 (ref exn)
        //     local.set $exnRef; local.set $exnLine; local.set $exnVal
        //     <Copy 2: finallyBody (with try_table addSuppressed if !finallyNothrow)>
        //     local.get $exnRef; throw_ref
        //   end ;; $done
        int doneDepth = ctx.pushBlock("try_done");
        c.block(ts.valTypeFor(resKind));

        int unwindDepth = ctx.pushBlock("try_unwind");
        c.blockType(ts.exnCatchRefTripleType);

        int normalDepth = ctx.pushBlock("try_normal");
        c.block();

        WasmFuncEmitter.FinallyFrame finFrame =
                new WasmFuncEmitter.FinallyFrame(
                        normalDepth,
                        exitKindLocal,
                        retValLocal,
                        brkValLocal,
                        brkKind,
                        enclosingLoop);
        ctx.finallies.push(finFrame);
        try {
            int unwindRel = ctx.relDepth(unwindDepth);
            ctx.pushBlock("try_fin_tbl");
            c.tryTable(List.of(WasmInstr.CatchClause.catchRefTag(rt.babbleExnTag, unwindRel)));
            if (t.catches().isEmpty()) {
                emitTryBodyScoped(t, resKind);
            } else {
                emitTryCatchOnly(t, resKind);
            }
            c.localSet(resLocal);
            ctx.popBlock();
            c.end(); // end try_table
        } finally {
            ctx.finallies.pop();
        }

        ctx.popBlock();
        c.end(); // end $normal

        // Copy 1: finally body on normal & control-transfer paths
        Map<Integer, WasmFuncEmitter.VarSlot> savedVarsBeforeFinally = new HashMap<>(ctx.vars);
        emitFinallyBodyScoped(t);

        // Dispatch exitKindLocal: 1=return, 2=break, 3=continue, 0=normal; only the exits the
        // try can take get an arm ({@code BIP071-D7}).
        if ((exits & EXIT_RETURN) != 0) {
            c.localGet(exitKindLocal).i32Const(1).op(WasmInstr.SimpleOp.I32_EQ).if_();
            ctx.pushBlock("fin_ret");
            WasmFuncEmitter.FinallyFrame outerFin = ctx.finallies.peek();
            if (outerFin != null) {
                c.localGet(retValLocal)
                        .localSet(outerFin.retValLocal())
                        .i32Const(1)
                        .localSet(outerFin.exitKindLocal())
                        .br(ctx.relDepth(outerFin.normalDepth()));
            } else if (ctx.ownerClass != null && ctx.funcInfo == null) {
                c.unreachable();
            } else {
                if (org.babblelang.runtime.wasm.WasmLinearArrayEmitter.hasLinearCleanup(ctx)) {
                    org.babblelang.runtime.wasm.WasmLinearArrayEmitter.emitCleanup(
                            ctx, fn.linker().linearMem());
                }
                c.localGet(retValLocal).return_();
            }
            ctx.popBlock();
            c.end();
        }

        if (enclosingLoop != null && (exits & EXIT_BREAK) != 0) {
            c.localGet(exitKindLocal).i32Const(2).op(WasmInstr.SimpleOp.I32_EQ).if_();
            ctx.pushBlock("fin_brk");
            WasmFuncEmitter.FinallyFrame outerLoopFin = innermostFinallyInside(enclosingLoop);
            if (outerLoopFin != null) {
                c.localGet(brkValLocal)
                        .localSet(outerLoopFin.brkValLocal())
                        .i32Const(2)
                        .localSet(outerLoopFin.exitKindLocal())
                        .br(ctx.relDepth(outerLoopFin.normalDepth()));
            } else if (enclosingLoop.discard()) {
                c.br(ctx.relDepth(enclosingLoop.breakDepth()));
            } else {
                c.localGet(brkValLocal).br(ctx.relDepth(enclosingLoop.breakDepth()));
            }
            ctx.popBlock();
            c.end();
        }
        if (enclosingLoop != null && (exits & EXIT_CONTINUE) != 0) {
            WasmFuncEmitter.FinallyFrame outerLoopFin = innermostFinallyInside(enclosingLoop);
            c.localGet(exitKindLocal).i32Const(3).op(WasmInstr.SimpleOp.I32_EQ).if_();
            ctx.pushBlock("fin_cont");
            if (outerLoopFin != null) {
                c.i32Const(3)
                        .localSet(outerLoopFin.exitKindLocal())
                        .br(ctx.relDepth(outerLoopFin.normalDepth()));
            } else {
                c.br(ctx.relDepth(enclosingLoop.continueDepth()));
            }
            ctx.popBlock();
            c.end();
        }

        // Normal completion: branch to $done with resLocal
        c.localGet(resLocal).br(ctx.relDepth(doneDepth));

        ctx.popBlock();
        c.end(); // end $unwind -> stack: (ref $Any) i32 (ref exn)

        c.localSet(exnRefLocal).localSet(exnLineLocal).localSet(exnValLocal);

        // Copy 2: finally body on exception unwind path (restore ctx.vars so declared locals/cells
        // allocate cleanly!)
        ctx.vars.clear();
        ctx.vars.putAll(savedVarsBeforeFinally);
        if (t.finallyNothrow()) {
            // BIP028-D5: statically nothrow finally elides inner try_table & addSuppressed!
            emitFinallyBodyScoped(t);
        } else {
            int secVal = ctx.newLocal("$secExnVal", ts.anyRef());
            int secLine = ctx.newLocal("$secExnLine", WasmValType.I32);
            int suppDone = ctx.pushBlock("supp_done");
            c.block();
            int suppCatch = ctx.pushBlock("supp_catch");
            c.blockType(ts.exnCatchPairType);
            int suppRel = ctx.relDepth(suppCatch);
            ctx.pushBlock("supp_tbl");
            c.tryTable(List.of(WasmInstr.CatchClause.catchTag(rt.babbleExnTag, suppRel)));
            emitFinallyBodyScoped(t);
            ctx.popBlock();
            c.end(); // end try_table
            c.br(ctx.relDepth(suppDone));
            ctx.popBlock();
            c.end(); // end $supp_catch -> stack: (ref $Any) i32
            c.localSet(secLine).localSet(secVal);
            c.localGet(exnValLocal)
                    .refAsNonNull()
                    .localGet(secVal)
                    .refAsNonNull()
                    .call(rt.fnAddSuppressed);
            ctx.popBlock();
            c.end(); // end $supp_done
        }
        ctx.vars.clear();
        ctx.vars.putAll(savedVarsBeforeFinally);
        c.localGet(exnRefLocal).refAsNonNull().throwRef();

        ctx.popBlock();
        c.end(); // end $done
        ctx.stackKind = resKind;
    }

    private void emitTryCatchOnly(HirExpr.Try t, PrimitiveKind resKind) {
        if (t.catches().isEmpty()) {
            emitTryBodyScoped(t, resKind);
            return;
        }
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        WasmCodeBuilder c = ctx.code;
        int exnValLocal = ctx.newLocal("$catchVal", ts.anyRef());
        int exnLineLocal = ctx.newLocal("$catchLine", WasmValType.I32);

        int doneDepth = ctx.pushBlock("tc_done");
        c.block(ts.valTypeFor(resKind));

        int catchDepth = ctx.pushBlock("tc_catch");
        c.blockType(ts.exnCatchPairType);

        int tryValLocal = ctx.newLocal("$tcVal", ts.valTypeFor(resKind));
        int catchRel = ctx.relDepth(catchDepth);
        ctx.pushBlock("tc_tbl");
        // Always use the 1-byte empty blocktype (0x40) on try_table and pass the result through a
        // local: one uniform encoding, and V8 Liftoff once miscomputed the instruction length of
        // try_table with 2-byte blocktypes (e.g. (ref null $t) or s33 >= 64).
        c.tryTable(List.of(WasmInstr.CatchClause.catchTag(rt.babbleExnTag, catchRel)));
        emitTryBodyScoped(t, resKind);
        c.localSet(tryValLocal);
        ctx.popBlock();
        c.end(); // end try_table
        c.localGet(tryValLocal).br(ctx.relDepth(doneDepth));

        ctx.popBlock();
        c.end(); // end $tc_catch -> stack: (ref $Any) i32
        c.localSet(exnLineLocal).localSet(exnValLocal);

        // Dispatch catches sequentially
        for (HirExpr.HirCatch hc : t.catches()) {
            emitCatchMatchTest(exnValLocal, hc.target());
            c.if_();
            ctx.pushBlock("catch_body");
            emitCatchBodyScoped(hc, exnValLocal, resKind);
            c.br(ctx.relDepth(doneDepth));
            ctx.popBlock();
            c.end();
        }
        // No catch matched: rethrow!
        c.localGet(exnValLocal).refAsNonNull().localGet(exnLineLocal).throw_(rt.babbleExnTag);

        ctx.popBlock();
        c.end(); // end $tc_done
        ctx.stackKind = resKind;
    }

    private void emitCatchMatchTest(int exnValLocal, LoweringTargets.CatchTarget target) {
        WasmCodeBuilder c = fn.ctx().code;
        if (target == null || target.catchesNonErrorAny() || target.catchesJavaThrowable()) {
            c.i32Const(1);
            return;
        }
        if (target.typeDescriptor() != null && !target.typeDescriptor().isEmpty()) {
            emitDescCheck(c, exnValLocal, WasmTypeDesc.parse(target.typeDescriptor()), false);
            return;
        }
        boolean hasTargets = target.babbleTargets() != null && !target.babbleTargets().isEmpty();
        if (hasTargets) {
            boolean first = true;
            for (LoweringTargets.IsTarget bt : target.babbleTargets()) {
                objects.emitNominalIsCheck(c, exnValLocal, bt, List.of());
                if (!first) {
                    c.op(WasmInstr.SimpleOp.I32_OR);
                }
                first = false;
            }
            return;
        }
        if (target.catchesBabble()) {
            emitBabbleExnOnlyTest(c, exnValLocal);
            return;
        }
        c.i32Const(1);
    }

    private void emitBuiltinIsCheck(WasmCodeBuilder c, int valLocal, int bid) {
        switch (bid) {
            case WasmRuntimeOpsGen.BUILTIN_ANY ->
                    c.localGet(valLocal).refIsNull().op(WasmInstr.SimpleOp.I32_EQZ);
            case WasmRuntimeOpsGen.BUILTIN_BYTE -> c.localGet(valLocal).refTest(ts.boxByteType);
            case WasmRuntimeOpsGen.BUILTIN_SHORT -> c.localGet(valLocal).refTest(ts.boxShortType);
            case WasmRuntimeOpsGen.BUILTIN_INT -> c.localGet(valLocal).refTest(ts.boxIntType);
            case WasmRuntimeOpsGen.BUILTIN_LONG -> c.localGet(valLocal).refTest(ts.boxLongType);
            case WasmRuntimeOpsGen.BUILTIN_FLOAT16 ->
                    c.localGet(valLocal).refTest(ts.boxFloat16Type);
            case WasmRuntimeOpsGen.BUILTIN_BFLOAT16 ->
                    c.localGet(valLocal).refTest(ts.boxBFloat16Type);
            case WasmRuntimeOpsGen.BUILTIN_FLOAT -> c.localGet(valLocal).refTest(ts.boxFloatType);
            case WasmRuntimeOpsGen.BUILTIN_DOUBLE -> c.localGet(valLocal).refTest(ts.boxDoubleType);
            case WasmRuntimeOpsGen.BUILTIN_BOOL -> c.localGet(valLocal).refTest(ts.boxBoolType);
            case WasmRuntimeOpsGen.BUILTIN_CHAR -> c.localGet(valLocal).refTest(ts.boxCharType);
            case WasmRuntimeOpsGen.BUILTIN_FLAGSET ->
                    c.localGet(valLocal).refTest(ts.boxFlagSetType);
            case WasmRuntimeOpsGen.BUILTIN_STRING -> c.localGet(valLocal).refTest(ts.stringType);
            case WasmRuntimeOpsGen.BUILTIN_LIST ->
                    fn.linker().openCollections().emitIsList(c, valLocal);
            case WasmRuntimeOpsGen.BUILTIN_SET ->
                    fn.linker().openCollections().emitIsSet(c, valLocal);
            case WasmRuntimeOpsGen.BUILTIN_SORTEDSET ->
                    fn.linker().openCollections().emitIsSortedSet(c, valLocal);
            case WasmRuntimeOpsGen.BUILTIN_MAP ->
                    fn.linker().openCollections().emitIsMap(c, valLocal);
            case WasmRuntimeOpsGen.BUILTIN_SORTEDMAP ->
                    fn.linker().openCollections().emitIsSortedMap(c, valLocal);
            case WasmRuntimeOpsGen.BUILTIN_ENTRY ->
                    fn.linker().openCollections().emitIsEntry(c, valLocal);
            case WasmRuntimeOpsGen.BUILTIN_RANGE -> c.localGet(valLocal).refTest(ts.rangeBaseType);
            case WasmRuntimeOpsGen.BUILTIN_TUPLE -> c.localGet(valLocal).refTest(ts.tupleType);
            case WasmRuntimeOpsGen.BUILTIN_EXCEPTION -> emitBabbleExnOnlyTest(c, valLocal);
            default -> c.localGet(valLocal).i32Const(bid).call(ops.fnIsBuiltin);
        }
    }

    private void emitBabbleExnOnlyTest(WasmCodeBuilder c, int valLocal) {
        c.localGet(valLocal)
                .refTest(ts.babbleExnType)
                .if_(WasmValType.I32)
                .localGet(valLocal)
                .refCast(ts.babbleExnType)
                .structGet(ts.babbleExnType, 5)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .else_()
                .i32Const(0)
                .end();
    }

    private void emitTryBodyScoped(HirExpr.Try t, PrimitiveKind resKind) {
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        if (t.tryOpensNamespaceScope()) {
            pushNsScope(t.tryDeclaredNames());
        }
        for (HirVar v : t.tryDeclaredVars()) {
            fn.allocateLocalVar(v);
        }
        try {
            fn.emitStmtList(t.tryBody(), resKind);
            fn.widenStackRank(t.tryWideningRank(), t.meta().line());
            fn.convertStack(ctx.stackKind, resKind, t.meta().line());
        } finally {
            if (t.tryOpensNamespaceScope()) {
                ctx.nsScopes.remove(ctx.nsScopes.size() - 1);
            }
        }
    }

    private void emitCatchBodyScoped(HirExpr.HirCatch hc, int exnValLocal, PrimitiveKind resKind) {
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        if (hc.opensNamespaceScope()) {
            pushNsScope(hc.declaredNames());
        }
        for (HirVar v : hc.declaredVars()) {
            fn.allocateLocalVar(v);
        }
        if (hc.var() != null) {
            fn.allocateLocalVar(hc.var());
            WasmFuncEmitter.VarSlot slot = ctx.vars.get(hc.var().id());
            ctx.code.localGet(exnValLocal);
            fn.convertRawValue(PrimitiveKind.NONE, slot.kind(), hc.line());
            fn.storeVarSlotAndKeep(slot, true);
            ctx.code.drop();
        }
        try {
            fn.emitStmtList(hc.body(), resKind);
            fn.widenStackRank(hc.wideningRank(), hc.line());
            fn.convertStack(ctx.stackKind, resKind, hc.line());
        } finally {
            if (hc.opensNamespaceScope()) {
                ctx.nsScopes.remove(ctx.nsScopes.size() - 1);
            }
        }
    }

    private void emitFinallyBodyScoped(HirExpr.Try t) {
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        if (t.finallyOpensNamespaceScope()) {
            pushNsScope(t.finallyDeclaredNames());
        }
        for (HirVar v : t.finallyDeclaredVars()) {
            fn.allocateLocalVar(v);
        }
        try {
            for (HirExpr stmt : t.finallyBody()) {
                fn.emitVoid(stmt);
            }
        } finally {
            if (t.finallyOpensNamespaceScope()) {
                ctx.nsScopes.remove(ctx.nsScopes.size() - 1);
            }
        }
    }

    private void pushNsScope(String[] declaredNames) {
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        Map<String, Integer> scope = new HashMap<>();
        for (String name : declaredNames) {
            int local = ctx.newLocal("ns_" + name, ts.anyRef());
            ctx.code.globalGet(rt.gUndefined).localSet(local);
            scope.put(name, local);
        }
        ctx.nsScopes.add(scope);
    }

    /**
     * Emits {@code literally (...)} ({@code BIP048}, {@code BIP092-D8}): when WebGPU is enabled and
     * the body can invoke tensor operations, dynamically increments {@code $g_gpu_force_cpu_depth}
     * around the body and restores it across normal completion, early control transfers, and
     * exception unwinds.
     */
    void emitLiterally(HirExpr.Literally l) {
        org.babblelang.runtime.wasm.WasmGpuRuntimeGen gpu = fn.linker().gpuRuntime();
        if (gpu == null || !needsLiterallyGpuBarrier(l.body())) {
            fn.emitAndWiden(l.body());
            return;
        }
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        WasmCodeBuilder c = ctx.code;
        int gForce = gpu.forceCpuDepthGlobal();
        int savedDepth = ctx.newLocal("$litGpuDepth", WasmValType.I32);

        PrimitiveKind resKind = l.body().meta().kind();
        int wRank = l.body().meta().wideningRank();
        if (wRank >= 0) {
            resKind =
                    switch (wRank) {
                        case 1 -> PrimitiveKind.SHORT;
                        case 2 -> PrimitiveKind.INT;
                        case 3 -> PrimitiveKind.LONG;
                        case 4 -> PrimitiveKind.FLOAT;
                        case 5 -> PrimitiveKind.DOUBLE;
                        default -> PrimitiveKind.NONE;
                    };
        }
        int resLocal = ctx.newLocal("$litRes", ts.valTypeFor(resKind));
        int exitKindLocal = ctx.newLocal("$litExit", WasmValType.I32);
        int retValLocal = ctx.newLocal("$litRet", ts.valTypeFor(ctx.fnReturnKind));
        WasmFuncEmitter.LoopFrame enclosingLoop = ctx.loops.peek();
        PrimitiveKind brkKind =
                enclosingLoop != null ? enclosingLoop.resultKind() : PrimitiveKind.NONE;
        int brkValLocal = ctx.newLocal("$litBrk", ts.valTypeFor(brkKind));
        int exnRefLocal = ctx.newLocal("$litExn", WasmValType.EXNREF);

        c.i32Const(0).localSet(exitKindLocal);
        c.globalGet(gForce)
                .localTee(savedDepth)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .globalSet(gForce);

        int doneDepth = ctx.pushBlock("lit_done");
        c.block(ts.valTypeFor(resKind));
        int unwindDepth = ctx.pushBlock("lit_unwind");
        c.block(WasmValType.EXNREF);
        int normalDepth = ctx.pushBlock("lit_normal");
        c.block();

        WasmFuncEmitter.FinallyFrame finFrame =
                new WasmFuncEmitter.FinallyFrame(
                        normalDepth,
                        exitKindLocal,
                        retValLocal,
                        brkValLocal,
                        brkKind,
                        enclosingLoop);
        ctx.finallies.push(finFrame);
        try {
            int unwindRel = ctx.relDepth(unwindDepth);
            ctx.pushBlock("lit_tbl");
            c.tryTable(List.of(WasmInstr.CatchClause.catchAllRef(unwindRel)));
            fn.emitAs(l.body(), resKind);
            c.localSet(resLocal);
            ctx.popBlock();
            c.end();
        } finally {
            ctx.finallies.pop();
        }
        ctx.popBlock();
        c.end(); // end $lit_normal

        c.localGet(savedDepth).globalSet(gForce);

        c.localGet(exitKindLocal).i32Const(1).op(WasmInstr.SimpleOp.I32_EQ).if_();
        ctx.pushBlock("lit_ret");
        WasmFuncEmitter.FinallyFrame outerFin = ctx.finallies.peek();
        if (outerFin != null) {
            c.localGet(retValLocal)
                    .localSet(outerFin.retValLocal())
                    .i32Const(1)
                    .localSet(outerFin.exitKindLocal())
                    .br(ctx.relDepth(outerFin.normalDepth()));
        } else if (ctx.ownerClass != null && ctx.funcInfo == null) {
            c.unreachable();
        } else {
            if (org.babblelang.runtime.wasm.WasmLinearArrayEmitter.hasLinearCleanup(ctx)) {
                org.babblelang.runtime.wasm.WasmLinearArrayEmitter.emitCleanup(
                        ctx, fn.linker().linearMem());
            }
            c.localGet(retValLocal).return_();
        }
        ctx.popBlock();
        c.end();

        if (enclosingLoop != null) {
            c.localGet(exitKindLocal).i32Const(2).op(WasmInstr.SimpleOp.I32_EQ).if_();
            ctx.pushBlock("lit_brk");
            WasmFuncEmitter.FinallyFrame outerLoopFin = innermostFinallyInside(enclosingLoop);
            if (outerLoopFin != null) {
                c.localGet(brkValLocal)
                        .localSet(outerLoopFin.brkValLocal())
                        .i32Const(2)
                        .localSet(outerLoopFin.exitKindLocal())
                        .br(ctx.relDepth(outerLoopFin.normalDepth()));
            } else if (enclosingLoop.discard()) {
                c.br(ctx.relDepth(enclosingLoop.breakDepth()));
            } else {
                c.localGet(brkValLocal).br(ctx.relDepth(enclosingLoop.breakDepth()));
            }
            ctx.popBlock();
            c.end();

            c.localGet(exitKindLocal).i32Const(3).op(WasmInstr.SimpleOp.I32_EQ).if_();
            ctx.pushBlock("lit_cont");
            if (outerLoopFin != null) {
                c.i32Const(3)
                        .localSet(outerLoopFin.exitKindLocal())
                        .br(ctx.relDepth(outerLoopFin.normalDepth()));
            } else {
                c.br(ctx.relDepth(enclosingLoop.continueDepth()));
            }
            ctx.popBlock();
            c.end();
        }

        c.localGet(resLocal).br(ctx.relDepth(doneDepth));
        ctx.popBlock();
        c.end(); // end $lit_unwind -> exnref

        c.localSet(exnRefLocal);
        c.localGet(savedDepth).globalSet(gForce);
        c.localGet(exnRefLocal).refAsNonNull().throwRef();

        ctx.popBlock();
        c.end(); // end $lit_done
        ctx.stackKind = resKind;
    }

    private static boolean needsLiterallyGpuBarrier(HirExpr root) {
        if (root == null) {
            return false;
        }
        boolean[] flags = new boolean[2]; // [0] = mayRunTensorOrCall, [1] = hasSelfTailCall
        scanLiterallyBody(root, flags);
        return flags[0] && !flags[1];
    }

    private static void scanLiterallyBody(HirExpr e, boolean[] flags) {
        if (e == null || flags[1]) {
            return;
        }
        switch (e) {
            case HirExpr.SelfTailCall ignored -> flags[1] = true;
            case HirExpr.TensorFusedKernel ignored -> flags[0] = true;
            case HirExpr.Intrinsic in -> {
                if (in.op() instanceof org.babblelang.ir.hir.HirIntrinsic.TensorOp) {
                    flags[0] = true;
                }
                scanLiterallyBody(in.receiver(), flags);
                for (HirExpr a : in.args()) {
                    scanLiterallyBody(a, flags);
                }
            }
            case HirExpr.Call c -> {
                flags[0] = true;
                scanLiterallyBody(c.receiver(), flags);
                for (var a : c.args()) {
                    scanLiterallyBody(a.value(), flags);
                }
            }
            case HirExpr.Block b -> {
                for (HirExpr s : b.statements()) {
                    scanLiterallyBody(s, flags);
                }
            }
            case HirExpr.If i -> {
                scanLiterallyBody(i.cond(), flags);
                scanLiterallyBody(i.thenBranch(), flags);
                scanLiterallyBody(i.elseBranch(), flags);
            }
            case HirExpr.While w -> {
                scanLiterallyBody(w.cond(), flags);
                scanLiterallyBody(w.body(), flags);
            }
            case HirExpr.For f -> {
                scanLiterallyBody(f.iterable(), flags);
                for (HirExpr s : f.body()) {
                    scanLiterallyBody(s, flags);
                }
            }
            case HirExpr.Def d -> scanLiterallyBody(d.value(), flags);
            case HirExpr.VarAssign a -> scanLiterallyBody(a.value(), flags);
            case HirExpr.NameAssign a -> scanLiterallyBody(a.value(), flags);
            case HirExpr.Unary u -> scanLiterallyBody(u.operand(), flags);
            case HirExpr.Binary b -> {
                scanLiterallyBody(b.left(), flags);
                scanLiterallyBody(b.right(), flags);
            }
            case HirExpr.Logic l -> {
                scanLiterallyBody(l.left(), flags);
                scanLiterallyBody(l.right(), flags);
            }
            case HirExpr.Coerce c -> scanLiterallyBody(c.operand(), flags);
            case HirExpr.Annotation a -> scanLiterallyBody(a.operand(), flags);
            case HirExpr.Literally l -> scanLiterallyBody(l.body(), flags);
            case HirExpr.Try t -> {
                for (HirExpr s : t.tryBody()) {
                    scanLiterallyBody(s, flags);
                }
                for (var hc : t.catches()) {
                    for (HirExpr s : hc.body()) {
                        scanLiterallyBody(s, flags);
                    }
                }
                for (HirExpr s : t.finallyBody()) {
                    scanLiterallyBody(s, flags);
                }
            }
            default -> {}
        }
    }
}
