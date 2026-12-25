package org.babblelang.backend.wasm;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirEnumInfo;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFieldTarget;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.runtime.wasm.WasmRuntimeGen;

/**
 * Closed-world WebAssembly 3.0 {@code enum} runtime and lowering helper ({@code BIP056-D12}):
 * manages canonical singleton globals, cached {@code values()} lists, {@code valueOf}/{@code
 * fromValue} helpers, runtime duplicate checking, and {@link HirExpr.EnumConstRef}/{@link
 * HirIntrinsic.EnumOp} emission.
 */
public final class WasmEnumSystem {
    public static final class EnumInfo {
        public final WasmObjectSystem.ClassInfo ci;
        public final HirEnumInfo hir;
        public final int nameFieldIdx;
        public final int ordinalFieldIdx;
        public final int valueFieldIdx;
        public final int[] constGlobals;
        public final int valuesListGlobal;
        public final int initDoneGlobal;

        WasmModule.FuncDef fnInitConstantsDef;
        WasmModule.FuncDef fnValuesDef;
        WasmModule.FuncDef fnValueOfDef;
        WasmModule.FuncDef fnFromValueDef;
        WasmModule.FuncDef fnFromValueBoxedDef;
        WasmModule.FuncDef fnCheckDupDef;
        WasmModule.FuncDef fnValuesGenericDef;
        WasmModule.FuncDef fnValueOfGenericDef;
        WasmModule.FuncDef fnFromValueGenericDef;

        EnumInfo(
                WasmObjectSystem.ClassInfo ci,
                HirEnumInfo hir,
                int nameFieldIdx,
                int ordinalFieldIdx,
                int valueFieldIdx,
                int[] constGlobals,
                int valuesListGlobal,
                int initDoneGlobal) {
            this.ci = ci;
            this.hir = hir;
            this.nameFieldIdx = nameFieldIdx;
            this.ordinalFieldIdx = ordinalFieldIdx;
            this.valueFieldIdx = valueFieldIdx;
            this.constGlobals = constGlobals;
            this.valuesListGlobal = valuesListGlobal;
            this.initDoneGlobal = initDoneGlobal;
        }

        public int fnValues() {
            return fnValuesDef.funcIndex();
        }
    }

    private final WasmModule mod;
    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;

    private final WasmObjectSystem objects;
    private final Map<String, EnumInfo> byTypeId = new LinkedHashMap<>();

    public WasmEnumSystem(WasmProgramLinker linker) {

        this.mod = linker.module();
        this.ts = linker.types();
        this.rt = linker.runtime();

        this.objects = linker.objects();
    }

    public EnumInfo byTypeId(String typeId) {
        return typeId != null ? byTypeId.get(typeId) : null;
    }

    public EnumInfo byClass(WasmObjectSystem.ClassInfo ci) {
        return ci != null && ci.hir.typeId() != null ? byTypeId.get(ci.hir.typeId()) : null;
    }

    public void declareAll() {
        for (WasmObjectSystem.ClassInfo ci : objects.allClasses()) {
            if (!ci.hir.isEnum() || ci.hir.enumInfo() == null) {
                continue;
            }
            HirEnumInfo hir = ci.hir.enumInfo();
            String prefix =
                    "E" + ci.classId + "_" + WasmProgramLinker.sanitizeName(ci.shape.name());
            int nameIdx = ci.shape.memberIndex("name");
            int ordIdx = ci.shape.memberIndex("ordinal");
            int valIdx = hir.hasValue() ? ci.shape.memberIndex("value") : -1;
            int nameField = nameIdx >= 0 ? ci.memberToStructField[nameIdx] : 1;
            int ordField = ordIdx >= 0 ? ci.memberToStructField[ordIdx] : 2;
            int valField = valIdx >= 0 ? ci.memberToStructField[valIdx] : -1;

            int n = hir.constants().size();
            int[] constGlobals = new int[n];
            WasmValType refNullSelf = WasmValType.refNull(ci.structTypeIdx);
            for (int i = 0; i < n; i++) {
                String cname = WasmProgramLinker.sanitizeName(hir.constants().get(i).name());
                constGlobals[i] =
                        mod.addGlobal(
                                "G_" + prefix + "_" + cname,
                                refNullSelf,
                                true,
                                ts.defaultConstExpr(refNullSelf));
            }
            WasmValType refNullList = WasmValType.refNull(ts.listType);
            int valuesListGlobal =
                    mod.addGlobal(
                            "G_" + prefix + "_VALUES",
                            refNullList,
                            true,
                            ts.defaultConstExpr(refNullList));
            int initDoneGlobal =
                    mod.addGlobal(
                            "G_" + prefix + "_INIT",
                            WasmValType.I32,
                            true,
                            List.of(new WasmInstr.I32Const(0)));

            EnumInfo ei =
                    new EnumInfo(
                            ci,
                            hir,
                            nameField,
                            ordField,
                            valField,
                            constGlobals,
                            valuesListGlobal,
                            initDoneGlobal);

            ei.fnInitConstantsDef =
                    mod.addFunction(
                            prefix + "$initConsts", ts.internFuncType(List.of(), List.of()));
            ei.fnValuesDef =
                    mod.addFunction(
                            prefix + "$values",
                            ts.internFuncType(List.of(), List.of(WasmValType.ref(ts.listType))));
            ei.fnValueOfDef =
                    mod.addFunction(
                            prefix + "$valueOf",
                            ts.internFuncType(
                                    List.of(WasmValType.refNull(ts.stringType)),
                                    List.of(refNullSelf)),
                            List.of("name"));
            ei.fnValuesGenericDef =
                    mod.addFunction(
                            prefix + "$values$gen",
                            ts.genericCallSigType,
                            List.of("fn", "args", "names"));
            ei.fnValueOfGenericDef =
                    mod.addFunction(
                            prefix + "$valueOf$gen",
                            ts.genericCallSigType,
                            List.of("fn", "args", "names"));
            mod.declareFuncRef(ei.fnValuesGenericDef.funcIndex());
            mod.declareFuncRef(ei.fnValueOfGenericDef.funcIndex());

            if (hir.hasValue()) {
                ei.fnFromValueBoxedDef =
                        mod.addFunction(
                                prefix + "$fromValueBoxed",
                                ts.internFuncType(List.of(ts.anyRef()), List.of(refNullSelf)),
                                List.of("v"));
                ei.fnFromValueDef =
                        mod.addFunction(
                                prefix + "$fromValue",
                                ts.internFuncType(
                                        List.of(ts.valTypeFor(hir.valueKind())),
                                        List.of(refNullSelf)),
                                List.of("v"));
                ei.fnFromValueGenericDef =
                        mod.addFunction(
                                prefix + "$fromValue$gen",
                                ts.genericCallSigType,
                                List.of("fn", "args", "names"));
                mod.declareFuncRef(ei.fnFromValueGenericDef.funcIndex());
                if (hir.needsRuntimeDuplicateCheck()) {
                    ei.fnCheckDupDef =
                            mod.addFunction(
                                    prefix + "$checkDup",
                                    ts.internFuncType(List.of(WasmValType.I32), List.of()),
                                    List.of("line"));
                }
            }
            if (ci.hir.typeId() != null) {
                byTypeId.put(ci.hir.typeId(), ei);
            }
        }
    }

    public void emitAll() {
        for (EnumInfo ei : byTypeId.values()) {
            emitInitConstants(ei);
            emitValues(ei);
            emitValueOf(ei);
            emitGenericWrappers(ei);
            if (ei.hir.hasValue()) {
                emitFromValueBoxed(ei);
                emitFromValue(ei);
                if (ei.fnCheckDupDef != null) {
                    emitCheckDup(ei);
                }
            }
        }
    }

    private void emitInitConstants(EnumInfo ei) {
        WasmCodeBuilder c = ei.fnInitConstantsDef.code();
        WasmObjectSystem.ClassInfo ci = ei.ci;
        List<HirEnumInfo.HirEnumConstant> consts = ei.hir.constants();
        int n = consts.size();

        // 1. Allocate canonical enum constant structs.
        for (int i = 0; i < n; i++) {
            HirEnumInfo.HirEnumConstant ec = consts.get(i);
            c.globalGet(ci.vtableGlobalIdx).refAsNonNull();
            rt.emitStringLit(c, ec.name());
            c.i32Const(ec.ordinal());
            if (ei.hir.hasValue()) {
                ts.emitDefaultValue(c, ts.valTypeFor(ei.hir.valueKind()));
            }
            c.structNew(ci.structTypeIdx).globalSet(ei.constGlobals[i]);
        }

        // 2. Build immutable canonical values list.
        for (int i = 0; i < n; i++) {
            c.globalGet(ei.constGlobals[i]).refAsNonNull();
        }
        c.arrayNewFixed(ts.anyArrType, n)
                .i32Const(n)
                .refNull(ts.listType)
                .i32Const(0)
                .structNew(ts.listType)
                .globalSet(ei.valuesListGlobal);

        // 3. Populate ClassVal static slots (both staticFieldGlobals and stArr).
        int stArr = ei.fnInitConstantsDef.addLocal("stArr", WasmValType.refNull(ts.anyArrType), 0);
        c.globalGet(ci.classValGlobalIdx)
                .refAsNonNull()
                .structGet(ts.classValType, 5)
                .localSet(stArr);

        emitStoreStaticClosure(c, ci, stArr, "values", ei.fnValuesGenericDef.funcIndex());
        emitStoreStaticClosure(c, ci, stArr, "valueOf", ei.fnValueOfGenericDef.funcIndex());
        if (ei.hir.hasValue()) {
            emitStoreStaticClosure(c, ci, stArr, "fromValue", ei.fnFromValueGenericDef.funcIndex());
        }
        for (int i = 0; i < n; i++) {
            int ord = i;
            int sIdx = ci.shape.staticIndex(consts.get(i).name());
            if (sIdx >= 0) {
                emitStoreStaticVal(c, ci, stArr, sIdx, () -> c.globalGet(ei.constGlobals[ord]));
            }
        }
        for (Map.Entry<String, Integer> a : ei.hir.aliases().entrySet()) {
            int sIdx = ci.shape.staticIndex(a.getKey());
            int ord = a.getValue();
            if (sIdx >= 0) {
                emitStoreStaticVal(c, ci, stArr, sIdx, () -> c.globalGet(ei.constGlobals[ord]));
            }
        }
    }

    private void emitStoreStaticClosure(
            WasmCodeBuilder c,
            WasmObjectSystem.ClassInfo ci,
            int stArrLocal,
            String name,
            int genericFnIdx) {
        int sIdx = ci.shape.staticIndex(name);
        if (sIdx < 0) return;
        emitStoreStaticVal(
                c,
                ci,
                stArrLocal,
                sIdx,
                () -> {
                    c.refFunc(genericFnIdx);
                    rt.emitStringLit(c, name);
                    c.i32Const(-1).structNew(ts.fnBaseType);
                });
    }

    private void emitStoreStaticVal(
            WasmCodeBuilder c,
            WasmObjectSystem.ClassInfo ci,
            int stArrLocal,
            int sIdx,
            Runnable pushVal) {
        pushVal.run();
        c.globalSet(ci.staticFieldGlobals[sIdx]);
        c.localGet(stArrLocal).refIsNull().op(WasmInstr.SimpleOp.I32_EQZ).if_();
        c.localGet(stArrLocal).refAsNonNull().i32Const(sIdx);
        c.globalGet(ci.staticFieldGlobals[sIdx]);
        c.arraySet(ts.anyArrType).end();
    }

    private void emitValues(EnumInfo ei) {
        ei.fnValuesDef.code().globalGet(ei.valuesListGlobal).refAsNonNull();
    }

    private void emitValueOf(EnumInfo ei) {
        WasmCodeBuilder c = ei.fnValueOfDef.code();
        c.localGet(0).refIsNull().if_().refNull(ei.ci.structTypeIdx).return_().end();
        for (HirEnumInfo.HirEnumConstant ec : ei.hir.constants()) {
            c.localGet(0).refAsNonNull();
            rt.emitStringLit(c, ec.name());
            c.call(rt.fnStrEq).if_().globalGet(ei.constGlobals[ec.ordinal()]).return_().end();
        }
        for (Map.Entry<String, Integer> a : ei.hir.aliases().entrySet()) {
            c.localGet(0).refAsNonNull();
            rt.emitStringLit(c, a.getKey());
            c.call(rt.fnStrEq).if_().globalGet(ei.constGlobals[a.getValue()]).return_().end();
        }
        c.refNull(ei.ci.structTypeIdx);
    }

    private void emitFromValueBoxed(EnumInfo ei) {
        WasmCodeBuilder c = ei.fnFromValueBoxedDef.code();
        PrimitiveKind vk = ei.hir.valueKind();
        for (int i = 0; i < ei.constGlobals.length; i++) {
            c.globalGet(ei.constGlobals[i])
                    .refAsNonNull()
                    .structGet(ei.ci.structTypeIdx, ei.valueFieldIdx);
            if (vk.isPrimitive()) {
                c.call(rt.boxFuncFor(vk));
            }
            c.localGet(0).call(rt.fnEquals).if_().globalGet(ei.constGlobals[i]).return_().end();
        }
        c.refNull(ei.ci.structTypeIdx);
    }

    private void emitFromValue(EnumInfo ei) {
        WasmCodeBuilder c = ei.fnFromValueDef.code();
        PrimitiveKind vk = ei.hir.valueKind();
        if (vk == PrimitiveKind.BYTE
                || vk == PrimitiveKind.SHORT
                || vk == PrimitiveKind.INT
                || vk == PrimitiveKind.CHAR
                || vk == PrimitiveKind.BOOL) {
            for (int i = 0; i < ei.constGlobals.length; i++) {
                c.globalGet(ei.constGlobals[i])
                        .refAsNonNull()
                        .structGet(ei.ci.structTypeIdx, ei.valueFieldIdx)
                        .localGet(0)
                        .op(WasmInstr.SimpleOp.I32_EQ)
                        .if_()
                        .globalGet(ei.constGlobals[i])
                        .return_()
                        .end();
            }
            c.refNull(ei.ci.structTypeIdx);
        } else if (vk == PrimitiveKind.LONG) {
            for (int i = 0; i < ei.constGlobals.length; i++) {
                c.globalGet(ei.constGlobals[i])
                        .refAsNonNull()
                        .structGet(ei.ci.structTypeIdx, ei.valueFieldIdx)
                        .localGet(0)
                        .op(WasmInstr.SimpleOp.I64_EQ)
                        .if_()
                        .globalGet(ei.constGlobals[i])
                        .return_()
                        .end();
            }
            c.refNull(ei.ci.structTypeIdx);
        } else if (vk == PrimitiveKind.NONE && allConstStrings(ei.hir.constants())) {
            emitFromStringValue(ei);
        } else {
            c.localGet(0).call(ei.fnFromValueBoxedDef.funcIndex());
        }
    }

    private static boolean allConstStrings(List<HirEnumInfo.HirEnumConstant> consts) {
        boolean sawString = false;
        for (HirEnumInfo.HirEnumConstant c : consts) {
            if (!c.hasConstValue()) {
                return false;
            }
            if (c.hasConstNull()) {
                continue;
            }
            if (!(c.constScalarValue() instanceof String)) {
                return false;
            }
            sawString = true;
        }
        return sawString;
    }

    private void emitFromStringValue(EnumInfo ei) {
        WasmCodeBuilder c = ei.fnFromValueDef.code();
        int nullConstOrd = -1;
        TreeMap<Integer, List<HirEnumInfo.HirEnumConstant>> buckets = new TreeMap<>();
        for (HirEnumInfo.HirEnumConstant ec : ei.hir.constants()) {
            if (ec.hasConstNull()) {
                nullConstOrd = ec.ordinal();
            } else {
                String s = (String) ec.constScalarValue();
                buckets.computeIfAbsent(s.hashCode(), h -> new ArrayList<>()).add(ec);
            }
        }
        c.localGet(0).refIsNull().if_();
        if (nullConstOrd >= 0) {
            c.globalGet(ei.constGlobals[nullConstOrd]).return_();
        } else {
            c.refNull(ei.ci.structTypeIdx).return_();
        }
        c.end();

        c.localGet(0)
                .refTest(ts.stringType)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .refNull(ei.ci.structTypeIdx)
                .return_()
                .end();

        int strLocal = ei.fnFromValueDef.addLocal("s", WasmValType.ref(ts.stringType), 1);
        int hashLocal = ei.fnFromValueDef.addLocal("h", WasmValType.I32, 1);
        c.localGet(0)
                .refCast(ts.stringType)
                .localTee(strLocal)
                .call(rt.fnStrHash)
                .localSet(hashLocal);

        for (Map.Entry<Integer, List<HirEnumInfo.HirEnumConstant>> b : buckets.entrySet()) {
            c.localGet(hashLocal).i32Const(b.getKey()).op(WasmInstr.SimpleOp.I32_EQ).if_();
            for (HirEnumInfo.HirEnumConstant ec : b.getValue()) {
                c.localGet(strLocal);
                rt.emitStringLit(c, (String) ec.constScalarValue());
                c.call(rt.fnStrEq).if_().globalGet(ei.constGlobals[ec.ordinal()]).return_().end();
            }
            c.end();
        }
        c.refNull(ei.ci.structTypeIdx);
    }

    private void emitCheckDup(EnumInfo ei) {
        WasmCodeBuilder c = ei.fnCheckDupDef.code();
        PrimitiveKind vk = ei.hir.valueKind();
        int vi = ei.fnCheckDupDef.addLocal("vi", ts.anyRef(), 1);
        int n = ei.constGlobals.length;
        for (int i = 1; i < n; i++) {
            c.globalGet(ei.constGlobals[i])
                    .refAsNonNull()
                    .structGet(ei.ci.structTypeIdx, ei.valueFieldIdx);
            if (vk.isPrimitive()) {
                c.call(rt.boxFuncFor(vk));
            }
            c.localSet(vi);
            for (int j = 0; j < i; j++) {
                c.globalGet(ei.constGlobals[j])
                        .refAsNonNull()
                        .structGet(ei.ci.structTypeIdx, ei.valueFieldIdx);
                if (vk.isPrimitive()) {
                    c.call(rt.boxFuncFor(vk));
                }
                c.localGet(vi).call(rt.fnEquals).if_();
                rt.emitStringLit(c, "Duplicate enum value: ");
                c.localGet(vi)
                        .call(rt.fnFormat)
                        .call(rt.fnStrConcat)
                        .localGet(0)
                        .call(rt.fnThrowMsg)
                        .unreachable()
                        .end();
            }
        }
    }

    private void emitGenericWrappers(EnumInfo ei) {
        // values()
        ei.fnValuesGenericDef.code().call(ei.fnValuesDef.funcIndex());

        // valueOf(name)
        WasmCodeBuilder vc = ei.fnValueOfGenericDef.code();
        int arg0 = ei.fnValueOfGenericDef.addLocal("a0", ts.anyRef(), 3);
        vc.localGet(1)
                .arrayLen()
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .refNull(ts.anyType)
                .return_()
                .end();
        vc.localGet(1).i32Const(0).arrayGet(ts.anyArrType).localTee(arg0);
        vc.refTest(ts.stringType)
                .if_()
                .localGet(arg0)
                .refCastNull(ts.stringType)
                .call(ei.fnValueOfDef.funcIndex())
                .return_()
                .end();
        vc.refNull(ts.anyType);

        // fromValue(v)
        if (ei.hir.hasValue()) {
            WasmCodeBuilder fc = ei.fnFromValueGenericDef.code();
            fc.localGet(1)
                    .arrayLen()
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_LT_S)
                    .if_()
                    .refNull(ts.anyType)
                    .return_()
                    .end();
            fc.localGet(1)
                    .i32Const(0)
                    .arrayGet(ts.anyArrType)
                    .call(ei.fnFromValueBoxedDef.funcIndex());
        }
    }

    // ---------------------------------------------------------------- expression emission

    public void emitEnumClassExpr(
            WasmFuncEmitter fe,
            WasmMemberEmitter members,
            WasmObjectSystem.ClassInfo ci,
            int line) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        EnumInfo ei = byClass(ci);
        c.globalGet(ei.initDoneGlobal).op(WasmInstr.SimpleOp.I32_EQZ).if_();
        ctx.pushBlock("enum_init");
        c.call(ei.fnInitConstantsDef.funcIndex());
        if (ei.hir.hasValue()) {
            PrimitiveKind vk = ei.hir.valueKind();
            for (HirEnumInfo.HirEnumConstant ec : ei.hir.constants()) {
                if (ec.initExpr() != null) {
                    c.globalGet(ei.constGlobals[ec.ordinal()]).refAsNonNull();
                    fe.emitAs(ec.initExpr(), vk);
                    c.structSet(ci.structTypeIdx, ei.valueFieldIdx);
                }
            }
            if (ei.fnCheckDupDef != null) {
                c.i32Const(line).call(ei.fnCheckDupDef.funcIndex());
            }
        }
        if (ci.hir.staticBlock() != null && !ci.hir.staticBlock().body().isEmpty()) {
            int clsVal = ctx.newLocal("$enumStaticThis", ts.anyRef());
            int stArr = ctx.newLocal("$enumStArr", WasmValType.refNull(ts.anyArrType));
            c.globalGet(ci.classValGlobalIdx)
                    .refAsNonNull()
                    .localTee(clsVal)
                    .refCast(ts.classValType)
                    .structGet(ts.classValType, 5)
                    .localSet(stArr);
            members.emitStaticBlockBody(ci, ci.hir.staticBlock(), stArr, clsVal);
        }
        c.i32Const(1).globalSet(ei.initDoneGlobal);
        ctx.popBlock();
        c.end();
        c.globalGet(ci.classValGlobalIdx).refAsNonNull();
        ctx.stackKind = PrimitiveKind.NONE;
    }

    private static boolean isPureEnumTypeReceiver(HirExpr recv) {
        return recv == null
                || (recv instanceof HirExpr.NameRead nr && nr.definitelyDefined())
                || recv instanceof HirExpr.VarRead
                || (recv instanceof HirExpr.FieldGet fg
                        && fg.target() instanceof HirFieldTarget.ModuleExport);
    }

    public void emitEnumConstRef(WasmFuncEmitter fe, HirExpr.EnumConstRef e) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        if (e.receiver() != null && !isPureEnumTypeReceiver(e.receiver())) {
            fe.emitExpr(e.receiver());
            c.drop();
        }
        EnumInfo ei = byTypeId(e.typeId());
        c.globalGet(ei.constGlobals[e.ordinal()]).refAsNonNull();
        ctx.stackKind = PrimitiveKind.NONE;
    }

    public void emitEnumOp(WasmFuncEmitter fe, HirExpr.Intrinsic in, HirIntrinsic.EnumOp e) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        EnumInfo ei = byTypeId(e.typeId());
        HirExpr receiver = in.receiver();
        HirExpr arg = e.arg(in.args());
        switch (e.op()) {
            case NAME -> {
                fe.emitBoxed(receiver);
                c.refCast(ei.ci.structTypeIdx).structGet(ei.ci.structTypeIdx, ei.nameFieldIdx);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case ORDINAL -> {
                fe.emitBoxed(receiver);
                c.refCast(ei.ci.structTypeIdx).structGet(ei.ci.structTypeIdx, ei.ordinalFieldIdx);
                ctx.stackKind = PrimitiveKind.INT;
            }
            case VALUE -> {
                fe.emitBoxed(receiver);
                c.refCast(ei.ci.structTypeIdx).structGet(ei.ci.structTypeIdx, ei.valueFieldIdx);
                ctx.stackKind = e.valueKind();
            }
            case VALUES -> {
                if (receiver != null && !isPureEnumTypeReceiver(receiver)) {
                    fe.emitExpr(receiver);
                    c.drop();
                }
                c.call(ei.fnValuesDef.funcIndex());
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case VALUE_OF -> {
                if (receiver != null && !isPureEnumTypeReceiver(receiver)) {
                    fe.emitExpr(receiver);
                    c.drop();
                }
                fe.emitBoxed(arg);
                c.refCastNull(ts.stringType).call(ei.fnValueOfDef.funcIndex());
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case FROM_VALUE -> {
                if (receiver != null && !isPureEnumTypeReceiver(receiver)) {
                    fe.emitExpr(receiver);
                    c.drop();
                }
                fe.emitAs(arg, e.valueKind());
                c.call(ei.fnFromValueDef.funcIndex());
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case COMPARE_TO -> {
                fe.emitBoxed(receiver);
                c.refCast(ei.ci.structTypeIdx).structGet(ei.ci.structTypeIdx, ei.ordinalFieldIdx);
                fe.emitBoxed(arg);
                c.refCast(ei.ci.structTypeIdx).structGet(ei.ci.structTypeIdx, ei.ordinalFieldIdx);
                c.op(WasmInstr.SimpleOp.I32_SUB);
                ctx.stackKind = PrimitiveKind.INT;
            }
        }
    }
}
