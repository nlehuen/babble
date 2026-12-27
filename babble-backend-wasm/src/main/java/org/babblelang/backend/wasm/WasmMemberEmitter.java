package org.babblelang.backend.wasm;

import java.util.List;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFieldTarget;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirStaticBlock;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.runtime.wasm.WasmRuntimeGen;

/**
 * Emits HIR object-model expressions into WebAssembly 3.0 WasmGC: constructors, {@code ClassExpr},
 * {@code InterfaceExpr}, {@code ThisFieldGet}/{@code Assign}, {@code RecordNew}, {@code
 * DirectThisMethod}, {@code Interface} (with single-implementer devirtualization), {@code Super},
 * {@code ModuleExportGet}, {@code DynamicSelect}/{@code FieldAssign}, and {@code Safe} calls
 * ({@code BIP025-I2}, {@code BIP025-D7}, {@code BIP025-D11}).
 */
public final class WasmMemberEmitter {
    private final WasmProgramLinker linker;
    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;
    private final WasmObjectSystem objects;
    private final WasmFuncEmitter fe;
    private final WasmCallEmitter calls;

    public WasmMemberEmitter(WasmProgramLinker linker, WasmFuncEmitter fe, WasmCallEmitter calls) {
        this.linker = linker;
        this.ts = linker.types();
        this.rt = linker.runtime();
        this.objects = linker.objects();
        this.fe = fe;
        this.calls = calls;
    }

    // ---------------------------------------------------------------- ClassExpr & InterfaceExpr &
    // Static Blocks

    public void emitClassExpr(HirExpr.ClassExpr ce) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        WasmObjectSystem.ClassInfo ci = objects.classByLocal(ctx.modInfo.index, ce.classId());
        if (ci.hir.isEnum()) {
            linker.enums().emitEnumClassExpr(fe, this, ci, ce.meta().line());
            return;
        }
        if (ci.perEval) {
            emitPerEvalClassExpr(ci, ce.meta().line());
            return;
        }

        // Run static block once if present
        if (ci.hir.staticBlock() != null && !ci.hir.staticBlock().body().isEmpty()) {
            c.globalGet(ci.staticInitDoneGlobalIdx).op(WasmInstr.SimpleOp.I32_EQZ).if_();
            ctx.pushBlock("cls_sinit");
            c.i32Const(1).globalSet(ci.staticInitDoneGlobalIdx);
            int clsVal = ctx.newLocal("$clsStaticThis", ts.anyRef());
            int stArr = ctx.newLocal("$stArr", WasmValType.refNull(ts.anyArrType));
            c.globalGet(ci.classValGlobalIdx)
                    .refAsNonNull()
                    .localTee(clsVal)
                    .refCast(ts.classValType)
                    .structGet(ts.classValType, 5)
                    .localSet(stArr);
            emitStaticBlockBody(ci, ci.hir.staticBlock(), stArr, clsVal);
            ctx.popBlock();
            c.end();
        }

        if (ci.hasCaptures || ci.hasCapturingIfaces) {
            c.refFunc(ci.genericCtorIdx);
            rt.emitStringLit(c, ci.shape.name());
            c.i32Const(ci.classId).i32Const(ci.classId);
            if (ci.hasCapturingIfaces) {
                emitPerEvalVTable(ci, ce.meta().line());
            } else {
                c.globalGet(ci.vtableGlobalIdx).refAsNonNull();
            }
            c.globalGet(ci.classValGlobalIdx).refAsNonNull().structGet(ts.classValType, 5);
            if (ci.hasCaptures) {
                for (HirVar cv : ci.hir.capturedVars()) {
                    fe.emitCapturePush(cv, ce.meta().line());
                }
                c.structNew(ci.classValStructType);
            } else {
                c.structNew(ts.classValType);
            }
            ctx.stackKind = PrimitiveKind.NONE;
            return;
        }

        c.globalGet(ci.classValGlobalIdx).refAsNonNull();
        ctx.stackKind = PrimitiveKind.NONE;
    }

    /**
     * A class expression evaluated more than once is a new class value every time, as on the JVM
     * (BIP032 round 19): a vtable of its own (instances compare their class by it, and {@code
     * classof} returns its {@code classVal}), a fresh statics array its static block fills again,
     * and, for an object literal, the instance built with that vtable.
     */
    private void emitPerEvalClassExpr(WasmObjectSystem.ClassInfo ci, int line) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int vt = ctx.newLocal("$evVt", WasmValType.refNull(ts.vtableType));
        int cv = ctx.newLocal("$evCls", ts.anyRef());
        if (ci.hasCapturingIfaces) {
            emitPerEvalVTable(ci, line);
        } else {
            int baseVt = ctx.newLocal("$evBaseVt", WasmValType.refNull(ts.vtableType));
            c.globalGet(ci.vtableGlobalIdx).refAsNonNull().localTee(baseVt);
            c.structGet(ts.vtableType, 0);
            for (int f = 1; f <= 13; f++) {
                c.localGet(baseVt).refAsNonNull().structGet(ts.vtableType, f);
            }
            c.refNull(ts.anyType)
                    .localGet(baseVt)
                    .refAsNonNull()
                    .structGet(ts.vtableType, 15)
                    .structNew(ts.vtableType);
        }
        c.localSet(vt);
        c.refFunc(ci.genericCtorIdx);
        rt.emitStringLit(c, ci.shape.name());
        c.i32Const(ci.classId).i32Const(ci.classId).localGet(vt).refAsNonNull();
        int csc = ci.shape.staticCount();
        if (csc > 0) {
            for (int s = 0; s < csc; s++) {
                c.globalGet(rt.gUndefined);
            }
            c.arrayNewFixed(ts.anyArrType, csc);
        } else {
            c.refNull(ts.anyArrType);
        }
        if (ci.hasCaptures) {
            for (HirVar cv0 : ci.hir.capturedVars()) {
                fe.emitCapturePush(cv0, line);
            }
            c.structNew(ci.classValStructType);
        } else {
            c.structNew(ts.classValType);
        }
        c.localSet(cv);
        c.localGet(vt).refAsNonNull().localGet(cv).structSet(ts.vtableType, 14);
        if (ci.hir.staticBlock() != null && !ci.hir.staticBlock().body().isEmpty()) {
            int stArr = ctx.newLocal("$evStArr", WasmValType.refNull(ts.anyArrType));
            c.localGet(cv).refCast(ts.classValType).structGet(ts.classValType, 5).localSet(stArr);
            emitStaticBlockBody(ci, ci.hir.staticBlock(), stArr, cv);
        }
        c.localGet(cv);
        ctx.stackKind = PrimitiveKind.NONE;
    }

    /** Clones {@code G_VT_C} with a fresh {@code ifaceCaps} array capturing live interface envs. */
    private void emitPerEvalVTable(WasmObjectSystem.ClassInfo ci, int line) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int capArr = ctx.newLocal("$vtCapArr", WasmValType.refNull(ts.anyArrType));
        int capCnt = objects.capturingIfaceCount();
        c.i32Const(capCnt).arrayNewDefault(ts.anyArrType).localSet(capArr);
        for (WasmObjectSystem.IfaceInfo ii : ci.implementedIfaces) {
            if (!ii.hasCaptures()) continue;
            c.localGet(capArr)
                    .refAsNonNull()
                    .i32Const(ii.capSlotIdx)
                    .globalGet(ii.latestCapEnvGlobalIdx)
                    .arraySet(ts.anyArrType);
        }
        // Also check direct implementedTypes rootVars (in case an $IfaceVal was passed via local
        // variable)
        for (org.babblelang.ir.hir.HirTypeRef tr : ci.hir.implementedTypes()) {
            if (tr.rootVar() != null
                    && tr.path().size() == 1
                    && ctx.vars.containsKey(tr.rootVar().id())) {
                int ivTmp = ctx.newLocal("$trIv", ts.anyRef());
                fe.emitVarRead(tr.rootVar(), line);
                c.localTee(ivTmp).refTest(ts.ifaceValType).if_();
                int ivCast = ctx.newLocal("$trIvC", WasmValType.refNull(ts.ifaceValType));
                c.localGet(ivTmp).refCast(ts.ifaceValType).localSet(ivCast);
                for (WasmObjectSystem.IfaceInfo ii : ci.implementedIfaces) {
                    if (!ii.hasCaptures()) continue;
                    c.localGet(ivCast)
                            .refAsNonNull()
                            .structGet(ts.ifaceValType, 0)
                            .i32Const(ii.ifaceIdx)
                            .op(WasmInstr.SimpleOp.I32_EQ)
                            .if_()
                            .localGet(capArr)
                            .refAsNonNull()
                            .i32Const(ii.capSlotIdx)
                            .localGet(ivCast)
                            .refAsNonNull()
                            .structGet(ts.ifaceValType, 3)
                            .arraySet(ts.anyArrType)
                            .end();
                }
                c.end();
            }
        }
        int baseVt = ctx.newLocal("$baseVt", WasmValType.refNull(ts.vtableType));
        c.globalGet(ci.vtableGlobalIdx).refAsNonNull().localTee(baseVt).structGet(ts.vtableType, 0);
        for (int f = 1; f <= 12; f++) {
            c.localGet(baseVt).refAsNonNull().structGet(ts.vtableType, f);
        }
        c.localGet(capArr)
                .refNull(ts.anyType)
                .localGet(baseVt)
                .refAsNonNull()
                .structGet(ts.vtableType, 15)
                .structNew(ts.vtableType);
    }

    public void emitInterfaceExpr(HirExpr.InterfaceExpr ie) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        WasmObjectSystem.IfaceInfo ii = objects.ifaceByLocal(ctx.modInfo.index, ie.interfaceId());
        if (ii.perEval) {
            emitPerEvalInterfaceExpr(ii, ie.meta().line());
            return;
        }

        if (ii.hir.staticBlock() != null && !ii.hir.staticBlock().body().isEmpty()) {
            c.globalGet(ii.staticInitDoneGlobalIdx).op(WasmInstr.SimpleOp.I32_EQZ).if_();
            ctx.pushBlock("if_sinit");
            c.i32Const(1).globalSet(ii.staticInitDoneGlobalIdx);
            int ifVal = ctx.newLocal("$ifStaticThis", ts.anyRef());
            int stArr = ctx.newLocal("$ifStArr", WasmValType.refNull(ts.anyArrType));
            c.globalGet(ii.ifaceValGlobalIdx)
                    .refAsNonNull()
                    .localTee(ifVal)
                    .refCast(ts.ifaceValType)
                    .structGet(ts.ifaceValType, 2)
                    .localSet(stArr);
            emitStaticBlockBody(null, ii.hir.staticBlock(), stArr, ifVal);
            ctx.popBlock();
            c.end();
        }
        if (ii.hasCaptures()) {
            int capLocal = ctx.newLocal("$ifCap", WasmValType.refNull(ii.capStructTypeIdx));
            for (HirVar cv : ii.capturedVars) {
                fe.emitCapturePush(cv, ie.meta().line());
            }
            c.structNew(ii.capStructTypeIdx).localTee(capLocal).globalSet(ii.latestCapEnvGlobalIdx);
            c.i32Const(ii.ifaceIdx);
            rt.emitStringLit(c, ii.hir.shape().name());
            c.globalGet(ii.ifaceValGlobalIdx)
                    .refAsNonNull()
                    .structGet(ts.ifaceValType, 2)
                    .localGet(capLocal)
                    .structNew(ts.ifaceValType);
            ctx.stackKind = PrimitiveKind.NONE;
            return;
        }
        c.globalGet(ii.ifaceValGlobalIdx).refAsNonNull();
        ctx.stackKind = PrimitiveKind.NONE;
    }

    /**
     * An interface expression evaluated more than once is a new interface value every time, with
     * statics of its own (BIP032 round 19).
     */
    private void emitPerEvalInterfaceExpr(WasmObjectSystem.IfaceInfo ii, int line) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int iv = ctx.newLocal("$evIface", ts.anyRef());
        c.i32Const(ii.ifaceIdx);
        rt.emitStringLit(c, ii.hir.shape().name());
        int isc = ii.hir.shape().staticCount();
        if (isc > 0) {
            for (int s = 0; s < isc; s++) {
                c.globalGet(rt.gUndefined);
            }
            c.arrayNewFixed(ts.anyArrType, isc);
        } else {
            c.refNull(ts.anyArrType);
        }
        if (ii.hasCaptures()) {
            int capLocal = ctx.newLocal("$ifCap", WasmValType.refNull(ii.capStructTypeIdx));
            for (HirVar cv : ii.capturedVars) {
                fe.emitCapturePush(cv, line);
            }
            c.structNew(ii.capStructTypeIdx).localTee(capLocal).globalSet(ii.latestCapEnvGlobalIdx);
            c.localGet(capLocal);
        } else {
            c.refNull(ts.anyType);
        }
        c.structNew(ts.ifaceValType).localSet(iv);
        if (ii.hir.staticBlock() != null && !ii.hir.staticBlock().body().isEmpty()) {
            int stArr = ctx.newLocal("$evIfStArr", WasmValType.refNull(ts.anyArrType));
            c.localGet(iv).refCast(ts.ifaceValType).structGet(ts.ifaceValType, 2).localSet(stArr);
            emitStaticBlockBody(null, ii.hir.staticBlock(), stArr, iv);
        }
        c.localGet(iv);
        ctx.stackKind = PrimitiveKind.NONE;
    }

    void emitStaticBlockBody(
            WasmObjectSystem.ClassInfo staticOwner,
            HirStaticBlock sb,
            int staticArrLocal,
            int typeValLocal) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        int prevSt = ctx.staticArrayLocal;
        int prevThis = ctx.thisLocal;
        WasmObjectSystem.ClassInfo prevOwner = ctx.staticOwnerClass;
        ctx.staticArrayLocal = staticArrLocal;
        ctx.thisLocal = typeValLocal;
        ctx.staticOwnerClass = staticOwner;
        for (HirVar v : sb.declaredVars()) {
            fe.allocateLocalVar(v);
            if (v.kind() == org.babblelang.analysis.model.VariableKind.THIS) {
                WasmFuncEmitter.VarSlot slot = ctx.vars.get(v.id());
                if (slot != null) {
                    ctx.code.localGet(typeValLocal);
                    fe.storeVarSlotAndKeep(slot);
                    ctx.code.drop();
                }
            }
        }
        try {
            for (HirExpr stmt : sb.body()) {
                fe.emitVoid(stmt);
            }
        } finally {
            ctx.staticArrayLocal = prevSt;
            ctx.thisLocal = prevThis;
            ctx.staticOwnerClass = prevOwner;
        }
    }

    // ---------------------------------------------------------------- RecordNew

    /** Emits a {@code DirectNew} targeting the {@code BIP089-D12} linear-owner constructor. */
    public void emitLinearRecordNew(
            HirExpr.DirectNew rn, WasmLinearOwnerSpecializer.OwnerClassSpec ownerSpec) {
        emitRecordNewInternal(rn, ownerSpec);
    }

    public void emitRecordNew(HirExpr.DirectNew rn) {
        emitRecordNewInternal(rn, null);
    }

    private void emitRecordNewInternal(
            HirExpr.DirectNew rn, WasmLinearOwnerSpecializer.OwnerClassSpec ownerSpec) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        WasmObjectSystem.ClassInfo ci =
                ownerSpec != null
                        ? ownerSpec.ci()
                        : objects.resolveClass(
                                ctx.modInfo.index,
                                rn.classId(),
                                rn.classTypeId(),
                                rn.classJvmName());
        if (ci == null) {
            rt.emitStringLit(c, "Unknown record class: " + rn.classTypeId());
            c.i32Const(rn.meta().line()).call(rt.fnThrowMsg).unreachable();
            ctx.stackKind = PrimitiveKind.NONE;
            return;
        }
        boolean hasClassRef =
                rn.classRef() != null
                        && !(rn.classRef() instanceof HirExpr.Const cst && cst.value() == null);
        if (ownerSpec == null && ci.perEvalVTable()) {
            if (hasClassRef) {
                fe.emitBoxed(rn.classRef());
                if (rn.classRefIsInstance()) {
                    c.refCast(ts.objectType).structGet(ts.objectType, 0);
                } else {
                    c.refCast(ts.classValType).structGet(ts.classValType, 4);
                }
            } else if (ci.hasCapturingIfaces) {
                emitPerEvalVTable(ci, rn.meta().line());
            } else {
                c.globalGet(ci.vtableGlobalIdx).refAsNonNull();
            }
        } else if (hasClassRef && !calls.isGuaranteedDefinedPureRef(rn.classRef())) {
            fe.emitVoid(rn.classRef());
        }
        if (ownerSpec == null) {
            for (HirVar cv : ci.hir.capturedVars()) {
                fe.emitCapturePush(cv, rn.meta().line());
            }
        }
        WasmConstructorEmitter.CtorInfo ctor = ci.ctors.get(rn.ctorIndex());
        int targetIdx =
                ownerSpec != null
                        ? linker.linearOwnerSpecializer()
                                .requestLinearCtor(ownerSpec, rn.ctorIndex())
                                .funcIndex()
                        : ctor.directFuncIdx;
        emitBoundParams(
                ctor.params,
                ctor.hasOptMask,
                false,
                rn.args(),
                null,
                rn.binding(),
                rn.meta().line());
        c.call(targetIdx);
        ctx.stackKind = PrimitiveKind.NONE;
    }

    // ---------------------------------------------------------------- ThisFieldGet &
    // ThisFieldAssign

    private boolean isDirectOwnerThis(HirExpr receiver, WasmObjectSystem.ClassInfo ci) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        if (ctx.thisLocal < 0
                || ctx.ownerClass == null
                || ctx.ownerClass.structTypeIdx != ci.structTypeIdx) {
            return false;
        }
        if (!(receiver instanceof HirExpr.ThisRef t)) {
            return false;
        }
        if (ctx.stagedFieldLocals != null) {
            return t.enclosingClassId() == ci.hir.id() || t.enclosingClassId() < 0;
        }
        if (t.var() == null) {
            return true;
        }
        WasmFuncEmitter.VarSlot slot = ctx.vars.get(t.var().id());
        return slot == null
                || (!slot.isCell() && !slot.isCapturedField() && slot.localIdx() == ctx.thisLocal);
    }

    public void emitThisFieldGet(HirExpr.FieldGet g, HirFieldTarget.ThisField tf) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        WasmObjectSystem.ClassInfo ci =
                objects.resolveClass(
                        ctx.modInfo.index, tf.classId(), null, tf.externalClassJvmName());
        if (ci == null) {
            HirExpr.FieldGet dyn =
                    HirExpr.FieldGet.dynamicSelect(
                            g.receiver(), tf.receiverText(), tf.memberName(), false, g.meta());
            emitDynamicSelect(dyn, (HirFieldTarget.DynamicMember) dyn.target());
            return;
        }
        int fi =
                tf.memberIndex() >= 0 && tf.memberIndex() < ci.memberToStructField.length
                        ? ci.memberToStructField[tf.memberIndex()]
                        : -1;
        if (fi < 0) {
            // Method selected as value
            fe.emitBoxed(g.receiver());
            c.refCast(ts.objectType);
            rt.emitStringLit(c, tf.memberName());
            c.call(ci.getMemberDef.funcIndex());
            ctx.stackKind = PrimitiveKind.NONE;
            return;
        }
        boolean directThis = isDirectOwnerThis(g.receiver(), ci);
        if (directThis
                && ctx.stagedFieldLocals != null
                && tf.memberIndex() >= 0
                && tf.memberIndex() < ctx.stagedFieldLocals.length
                && ctx.stagedFieldLocals[tf.memberIndex()] >= 0) {
            c.localGet(ctx.stagedFieldLocals[tf.memberIndex()]);
            ctx.stackKind = ci.memberKinds[tf.memberIndex()];
            ctx.stackFlagSet = ci.hir.memberFlagSet(tf.memberIndex());
            return;
        }
        if (directThis) {
            c.localGet(ctx.thisLocal);
        } else {
            fe.emitBoxed(g.receiver());
            c.refCast(ci.structTypeIdx);
        }
        PrimitiveKind mk = ci.memberKinds[tf.memberIndex()];
        int getRefIdx =
                tf.memberIndex() < ci.memberRefTypeIdx.length
                        ? ci.memberRefTypeIdx[tf.memberIndex()]
                        : -1;
        boolean inOwnCtor = ctx.funcInfo == null && ctx.ownerClass == ci;
        boolean needsCheck =
                !tf.definitelyDefined()
                        && ci.fieldMutable[tf.memberIndex()]
                        && getRefIdx < 0
                        && (inOwnCtor || !ci.guaranteedDefinedAfterCtor[tf.memberIndex()]);
        if (needsCheck
                && ci.defMaskFieldIdx >= 0
                && tf.memberIndex() < ci.hir.primDefBits().length
                && ci.hir.primDefBits()[tf.memberIndex()] >= 0) {
            int recv = ctx.newLocal("$tfGetR", WasmValType.refNull(ci.structTypeIdx));
            int bit = 1 << ci.hir.primDefBits()[tf.memberIndex()];
            c.localTee(recv)
                    .structGet(ci.structTypeIdx, ci.defMaskFieldIdx)
                    .i32Const(bit)
                    .op(WasmInstr.SimpleOp.I32_AND)
                    .op(WasmInstr.SimpleOp.I32_EQZ)
                    .if_();
            rt.emitStringLit(c, "Member used before definition: " + tf.memberName());
            c.i32Const(g.meta().line()).call(rt.fnThrowMsg).unreachable().end();
            c.localGet(recv).refAsNonNull().structGet(ci.structTypeIdx, fi);
        } else if (needsCheck && mk == PrimitiveKind.NONE) {
            int tmp = ctx.newLocal("$tfGetV", ts.anyRef());
            c.structGet(ci.structTypeIdx, fi).localTee(tmp).globalGet(rt.gUndefined).refEq().if_();
            rt.emitStringLit(c, "Member used before definition: " + tf.memberName());
            c.i32Const(g.meta().line()).call(rt.fnThrowMsg).unreachable().end();
            c.localGet(tmp);
        } else {
            c.structGet(ci.structTypeIdx, fi);
        }
        ctx.stackKind = mk;
        ctx.stackFlagSet = ci.hir.memberFlagSet(tf.memberIndex());
    }

    public void emitThisFieldAssign(HirExpr.FieldSet a, HirFieldTarget.ThisField tf) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        WasmObjectSystem.ClassInfo ci =
                objects.resolveClass(
                        ctx.modInfo.index, tf.classId(), null, tf.externalClassJvmName());
        if (ci == null) {
            HirExpr.FieldSet dyn =
                    HirExpr.FieldSet.dynamic(
                            a.receiver(),
                            null,
                            tf.memberName(),
                            a.operator(),
                            a.value(),
                            tf.targetText(),
                            tf.valueText(),
                            a.meta());
            emitDynamicFieldAssign(dyn, (HirFieldTarget.DynamicMember) dyn.target());
            return;
        }
        int fi = ci.memberToStructField[tf.memberIndex()];
        PrimitiveKind fk = ci.memberKinds[tf.memberIndex()];
        org.babblelang.ir.hir.HirFlagSetMeta ffs =
                ci.hir.memberFlagSet(tf.memberIndex()) != null
                        ? ci.hir.memberFlagSet(tf.memberIndex())
                        : a.meta().flagSet();
        if (org.babblelang.runtime.wasm.WasmLinearOwnerEmitter.tryEmitLinearFieldAssign(
                fe, ci, a, tf)) {
            return;
        }
        if (ctx.stagedFieldLocals != null
                && isDirectOwnerThis(a.receiver(), ci)
                && tf.memberIndex() >= 0
                && tf.memberIndex() < ctx.stagedFieldLocals.length
                && ctx.stagedFieldLocals[tf.memberIndex()] >= 0) {
            int stagedLocal = ctx.stagedFieldLocals[tf.memberIndex()];
            if (a.operator() == null || "=".equals(a.operator())) {
                fe.emitAndWiden(a.value());
                fe.widenStackRank(a.meta().wideningRank(), a.meta().line());
                fe.convertStack(ctx.stackKind, fk, a.meta().line(), ffs);
            } else {
                fe.emitCompoundValue(
                        fk,
                        () -> {
                            c.localGet(stagedLocal);
                            ctx.stackKind = fk;
                            ctx.stackFlagSet = ffs;
                        },
                        a.operator(),
                        a.value(),
                        tf.targetText(),
                        tf.valueText(),
                        a.meta().line());
                fe.widenStackRank(a.meta().wideningRank(), a.meta().line());
                fe.convertStack(ctx.stackKind, fk, a.meta().line(), ffs);
            }
            c.localTee(stagedLocal);
            ctx.stackKind = fk;
            ctx.stackFlagSet = ffs;
            return;
        }
        if (!ci.fieldMutable[tf.memberIndex()]) {
            String msg =
                    ci.shape.isValue()
                            ? "Cannot reassign field of record "
                                    + ci.shape.name()
                                    + ": "
                                    + tf.memberName()
                            : "Cannot assign to def member: " + tf.memberName();
            rt.emitStringLit(c, msg);
            c.i32Const(a.meta().line()).call(rt.fnThrowMsg).unreachable();
            ctx.stackKind = fk;
            ctx.stackFlagSet = ffs;
            return;
        }
        int recv;
        if (isDirectOwnerThis(a.receiver(), ci)) {
            recv = ctx.thisLocal;
        } else {
            fe.emitBoxed(a.receiver());
            recv = ctx.newLocal("$tfRecv", WasmValType.refNull(ci.structTypeIdx));
            c.refCast(ci.structTypeIdx).localSet(recv);
        }

        // Reject assignment to a field before its `def` has run during construction
        int refIdx =
                tf.memberIndex() < ci.memberRefTypeIdx.length
                        ? ci.memberRefTypeIdx[tf.memberIndex()]
                        : -1;
        boolean inOwnCtor = ctx.funcInfo == null && ctx.ownerClass == ci;
        boolean needsCheck =
                !tf.definitelyDefined()
                        && (inOwnCtor || !ci.guaranteedDefinedAfterCtor[tf.memberIndex()]);
        if (needsCheck
                && ci.defMaskFieldIdx >= 0
                && tf.memberIndex() < ci.hir.primDefBits().length
                && ci.hir.primDefBits()[tf.memberIndex()] >= 0) {
            int bit = 1 << ci.hir.primDefBits()[tf.memberIndex()];
            c.localGet(recv)
                    .refAsNonNull()
                    .structGet(ci.structTypeIdx, ci.defMaskFieldIdx)
                    .i32Const(bit)
                    .op(WasmInstr.SimpleOp.I32_AND)
                    .op(WasmInstr.SimpleOp.I32_EQZ)
                    .if_();
            rt.emitStringLit(c, "Member used before definition: " + tf.memberName());
            c.i32Const(a.meta().line()).call(rt.fnThrowMsg).unreachable().end();
        } else if (needsCheck && fk == PrimitiveKind.NONE && refIdx < 0) {
            c.localGet(recv)
                    .refAsNonNull()
                    .structGet(ci.structTypeIdx, fi)
                    .globalGet(rt.gUndefined)
                    .refEq()
                    .if_();
            rt.emitStringLit(c, "Member used before definition: " + tf.memberName());
            c.i32Const(a.meta().line()).call(rt.fnThrowMsg).unreachable().end();
        }

        if (a.operator() == null || "=".equals(a.operator())) {
            fe.emitAndWiden(a.value());
            fe.widenStackRank(a.meta().wideningRank(), a.meta().line());
            fe.convertStack(ctx.stackKind, fk, a.meta().line(), ffs);
        } else {
            fe.emitCompoundValue(
                    fk,
                    () -> {
                        c.localGet(recv).refAsNonNull().structGet(ci.structTypeIdx, fi);
                        ctx.stackKind = fk;
                        ctx.stackFlagSet = ffs;
                    },
                    a.operator(),
                    a.value(),
                    tf.targetText(),
                    tf.valueText(),
                    a.meta().line());
            fe.widenStackRank(a.meta().wideningRank(), a.meta().line());
            fe.convertStack(ctx.stackKind, fk, a.meta().line(), ffs);
        }
        WasmValType fieldValType = refIdx >= 0 ? WasmValType.refNull(refIdx) : ts.valTypeFor(fk);
        if (refIdx >= 0) {
            c.refCastNull(refIdx);
        }
        int valTmp = ctx.newLocal("$tfVal", fieldValType);
        c.localTee(valTmp);
        c.localGet(recv).refAsNonNull().localGet(valTmp).structSet(ci.structTypeIdx, fi);
        // Mark defined bit if primitive field uses defMask
        if (ci.defMaskFieldIdx >= 0
                && tf.memberIndex() < ci.hir.primDefBits().length
                && ci.hir.primDefBits()[tf.memberIndex()] >= 0) {
            int bit = 1 << ci.hir.primDefBits()[tf.memberIndex()];
            c.localGet(recv)
                    .refAsNonNull()
                    .localGet(recv)
                    .refAsNonNull()
                    .structGet(ci.structTypeIdx, ci.defMaskFieldIdx)
                    .i32Const(bit)
                    .op(WasmInstr.SimpleOp.I32_OR)
                    .structSet(ci.structTypeIdx, ci.defMaskFieldIdx);
        }
        ctx.stackKind = fk;
        ctx.stackFlagSet = ffs;
    }

    // ---------------------------------------------------------------- DirectThisMethod,
    // Interface, Super

    public void emitDirectThisMethodCall(HirExpr.Call call, HirCallTarget.DirectThisMethod dtm) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        WasmObjectSystem.ClassInfo ci =
                objects.resolveClass(
                        ctx.modInfo.index,
                        dtm.classId(),
                        dtm.classTypeId(),
                        dtm.externalClassJvmName());
        if (ci == null) {
            emitDynamicMethodCall(
                    call.receiver(),
                    dtm.memberName(),
                    call.args(),
                    call.meta().kind(),
                    call.meta().line());
            return;
        }
        int fnId = dtm.targetFunctionId();
        WasmProgramLinker.FuncInfo mfi = null;
        if (fnId >= 0) {
            mfi = ci.modInfo.functions.get(fnId);
        }
        if (mfi == null && dtm.overloadAltIndex() >= 0) {
            List<Integer> ovIds = ci.hir.overloadMethodFunctionIds().get(dtm.memberName());
            if (ovIds != null && dtm.overloadAltIndex() < ovIds.size()) {
                mfi = ci.modInfo.functions.get(ovIds.get(dtm.overloadAltIndex()));
            }
        }
        if (mfi == null) {
            Integer mId = ci.hir.methodFunctionIds().get(dtm.memberName());
            if (mId != null) {
                mfi = ci.modInfo.functions.get(mId);
            }
        }
        if (mfi == null) {
            // Check most-specific inherited interface default method
            mfi =
                    objects.findClassOrDefaultImpl(
                            ci,
                            null,
                            dtm.memberName(),
                            dtm.overloadAltIndex(),
                            dtm.externalSignature());
        }
        if (mfi == null || mfi.hir.packRestIndex() >= 0) {
            emitDynamicMethodCall(
                    call.receiver(),
                    dtm.memberName(),
                    call.args(),
                    call.meta().kind(),
                    call.meta().line());
            return;
        }

        fe.emitBoxed(call.receiver());
        // Set before it is read, so non-null (BIP071-D11).
        int recvLocal =
                ctx.newLocal(
                        "$mRecv",
                        WasmValType.ref(mfi.ownerClass != null ? ci.structTypeIdx : ts.objectType));
        if (mfi.ownerClass != null) {
            c.refCast(ci.structTypeIdx).localSet(recvLocal);
            // The JVM reads the method member before evaluating the arguments (BIP032 round 18).
            WasmConstructorEmitter.emitMethodTdzCheck(
                    rt,
                    c,
                    ci,
                    recvLocal,
                    ci.shape.memberIndex(dtm.memberName()),
                    call.meta().line());
        } else {
            c.refCast(ts.objectType).localSet(recvLocal);
        }

        var recvOwnerSpec = WasmLinearSpecializer.resolveLinearOwnerExpr(ctx, call.receiver());
        boolean ownerThis =
                recvOwnerSpec != null
                        && recvOwnerSpec.ci() == ci
                        && recvOwnerSpec.isLinearSafeMethod(mfi);
        var ct =
                WasmLinearSpecializer.resolveCallTarget(
                        linker, ctx, mfi, null, call.args(), dtm.binding(), ownerThis);
        c.localGet(recvLocal).refAsNonNull();
        emitBoundParams(
                mfi.hir.params(),
                mfi.hasOptMaskParam,
                mfi.hasBoxedMissingOptParams,
                null,
                call.args(),
                dtm.binding(),
                call.meta().line(),
                mfi.paramRefTypes,
                ct.linMask());
        c.call(ct.funcIdx());
        ctx.stackKind = mfi.hir.returnKind();
    }

    /**
     * Emits {@link HirCallTarget.Interface}: single-implementer devirtualization ({@code
     * BIP025-D7}) when the closed-world interface has exactly one concrete implementer, otherwise
     * typed {@code $ITable_I} {@code call_ref}.
     */
    public void emitInterfaceCall(HirExpr.Call call, HirCallTarget.Interface ic) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        WasmObjectSystem.IfaceInfo ii = objects.ifaceByTypeId(ic.interfaceTypeId());
        if (ii == null) {
            emitDynamicMethodCallExprs(
                    call.receiver(),
                    ic.memberName(),
                    call.argExprs(),
                    call.meta().kind(),
                    call.meta().line());
            return;
        }
        WasmObjectSystem.ITableSlot slot = ii.slotByName.get(ic.memberName());
        if (slot == null) {
            // Inherited interface method declared on a super-interface (e.g. OvSub inheriting
            // OvBase.pick$0)
            for (String supId : ii.allSuperIfaceIds) {
                WasmObjectSystem.IfaceInfo sup = objects.ifaceByTypeId(supId);
                if (sup != null && sup.slotByName.containsKey(ic.memberName())) {
                    ii = sup;
                    slot = sup.slotByName.get(ic.memberName());
                    break;
                }
            }
        }
        if (slot == null) {
            emitDynamicMethodCallExprs(
                    call.receiver(),
                    ic.memberName(),
                    call.argExprs(),
                    call.meta().kind(),
                    call.meta().line());
            return;
        }

        // BIP025-D7: Single-implementer devirtualization -> direct Wasm `call` (zero itable
        // lookup!)
        if (ii.implementers.size() == 1) {
            WasmObjectSystem.ClassInfo onlyImpl = ii.implementers.get(0);
            WasmProgramLinker.FuncInfo mfi = null;
            if (slot.unboxedCompanion() != null) {
                Integer unbId = onlyImpl.hir.unboxedMethodFunctionIds().get(slot.memberName());
                if (unbId != null) {
                    mfi = onlyImpl.modInfo.functions.get(unbId);
                }
            } else {
                mfi =
                        objects.findClassOrDefaultImpl(
                                onlyImpl,
                                ii,
                                slot.memberName(),
                                slot.overloadAltIndex(),
                                slot.sig());
            }
            if (mfi != null
                    && mfi.hir.packRestIndex() < 0
                    && mfi.hir.effectiveRestIndex() == slot.sig().restIndex()) {
                var ct =
                        WasmLinearSpecializer.resolveCallTarget(
                                linker, ctx, mfi, null, call.args(), ic.binding(), false);
                fe.emitBoxed(call.receiver());
                c.refCast(mfi.ownerClass != null ? onlyImpl.structTypeIdx : ts.objectType);
                emitBoundParams(
                        mfi.hir.params(),
                        mfi.hasOptMaskParam,
                        mfi.hasBoxedMissingOptParams,
                        null,
                        call.args(),
                        ic.binding(),
                        call.meta().line(),
                        mfi.paramRefTypes,
                        ct.linMask());
                c.call(ct.funcIdx());
                ctx.stackKind = mfi.hir.returnKind();
                return;
            }
        }

        // General typed $ITable_I indirect call via call_ref
        fe.emitBoxed(call.receiver());
        PrimitiveKind[] pKinds = slot.sig().parameterKinds();
        int srcCount = call.args().size();
        LoweringTargets.ArgumentBinding binding = ic.binding();
        c.refCast(ts.objectType);
        if ((binding == null || (binding.isIdentityPositional() && !binding.hasRest()))
                && srcCount <= pKinds.length) {
            // Arguments already in parameter order are pushed after the receiver, with no
            // temporaries (BIP071-D11).
            for (int p = 0; p < pKinds.length; p++) {
                if (p < srcCount) {
                    fe.emitAs(call.argExpr(p), pKinds[p]);
                } else {
                    ts.emitDefaultValue(c, ts.valTypeFor(pKinds[p]));
                }
            }
            emitInterfaceDispatch(ii, slot, binding);
            return;
        }
        // Set before it is read, so non-null (BIP071-D11).
        int recvLocal = ctx.newLocal("$ifRecv", WasmValType.ref(ts.objectType));
        c.localSet(recvLocal);

        // Evaluate arguments into param order matching slot.sig()
        int[] argLocals = new int[srcCount];
        PrimitiveKind[] argKinds = new PrimitiveKind[srcCount];
        for (int a = 0; a < srcCount; a++) {
            PrimitiveKind tk = PrimitiveKind.NONE;
            if (binding == null || (binding.isIdentityPositional() && !binding.hasRest())) {
                tk = a < pKinds.length ? pKinds[a] : PrimitiveKind.NONE;
            } else {
                for (int p = 0; p < binding.paramToArg().length && p < pKinds.length; p++) {
                    if (p != binding.restParam() && binding.paramToArg()[p] == a) {
                        tk = pKinds[p];
                        break;
                    }
                }
            }
            fe.emitAs(call.argExpr(a), tk);
            argKinds[a] = tk;
            argLocals[a] = ctx.newLocal("$ifArg" + a, ts.valTypeFor(tk));
            c.localSet(argLocals[a]);
        }

        c.localGet(recvLocal).refAsNonNull();
        for (int p = 0; p < pKinds.length; p++) {
            if (binding != null && p == binding.restParam()) {
                emitRestListFromLocals(binding, argLocals, argKinds, call.meta().line());
                continue;
            }
            int srcIdx =
                    (binding == null || (binding.isIdentityPositional() && !binding.hasRest()))
                            ? (p < srcCount ? p : -1)
                            : (p < binding.paramToArg().length ? binding.paramToArg()[p] : -1);
            if (srcIdx >= 0 && srcIdx < srcCount) {
                c.localGet(argLocals[srcIdx]);
                fe.convertRawValue(argKinds[srcIdx], pKinds[p], call.meta().line());
            } else {
                ts.emitDefaultValue(c, ts.valTypeFor(pKinds[p]));
            }
        }
        emitInterfaceDispatch(ii, slot, binding);
    }

    /** Pushes the optional-argument mask, if the slot takes one, and calls its dispatcher. */
    private void emitInterfaceDispatch(
            WasmObjectSystem.IfaceInfo ii,
            WasmObjectSystem.ITableSlot slot,
            LoweringTargets.ArgumentBinding binding) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        if (slot.hasOptMask()) {
            long mask = binding != null ? binding.specMaskFor(slot.sig().optionalParams()) : 0L;
            if (slot.sig().isLongOptionalMask()) {
                c.i64Const(mask);
            } else {
                c.i32Const((int) mask);
            }
        }
        c.call(objects.interfaceDispatcher(ii, slot));
        ctx.stackKind = slot.sig().returnKind();
    }

    public void emitSuperCall(HirExpr.Call call, HirCallTarget.Super sup) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int line = call.meta().line();
        String provId = sup.targetInfo() != null ? sup.targetInfo().providerBabbleTypeId() : null;
        if (provId == null && sup.targetInfo() != null) {
            provId = sup.targetInfo().directBabbleTypeId();
        }
        WasmObjectSystem.IfaceInfo ii = objects.ifaceByTypeId(provId);
        if (ii == null) {
            // Overloaded super calls may have targetInfo == null: resolve from enclosing
            // class/interface hierarchy
            String targetRefName = sup.superTypeRef() != null ? sup.superTypeRef().text() : null;
            WasmObjectSystem.ClassInfo oc = ctx.ownerClass;
            if (oc == null && sup.ownerClassId() >= 0) {
                oc = objects.classByLocal(ctx.modInfo.index, sup.ownerClassId());
            }
            List<WasmObjectSystem.IfaceInfo> cands = new java.util.ArrayList<>();
            if (oc != null) {
                for (WasmObjectSystem.IfaceInfo imp : oc.implementedIfaces) {
                    if (targetRefName != null && !targetRefName.equals(imp.hir.shape().name()))
                        continue;
                    if (imp.hir.defaultFunctionIds().containsKey(sup.memberName())
                            || imp.hir.defaultOverloadFunctionIds().containsKey(sup.memberName())) {
                        cands.add(imp);
                    }
                }
            } else if (ctx.funcInfo != null && ctx.funcInfo.ownerIface != null) {
                WasmObjectSystem.IfaceInfo oi = ctx.funcInfo.ownerIface;
                for (String supId : oi.allSuperIfaceIds) {
                    if (supId.equals(oi.hir.typeId())) continue;
                    WasmObjectSystem.IfaceInfo supIface = objects.ifaceByTypeId(supId);
                    if (supIface == null) continue;
                    if (targetRefName != null && !targetRefName.equals(supIface.hir.shape().name()))
                        continue;
                    if (supIface.hir.defaultFunctionIds().containsKey(sup.memberName())
                            || supIface.hir
                                    .defaultOverloadFunctionIds()
                                    .containsKey(sup.memberName())) {
                        cands.add(supIface);
                    }
                }
            }
            if (!cands.isEmpty()) {
                ii = cands.get(0);
                for (WasmObjectSystem.IfaceInfo cand : cands) {
                    String cid = cand.hir.typeId();
                    boolean overridden = false;
                    if (cid != null) {
                        for (WasmObjectSystem.IfaceInfo other : cands) {
                            if (other != cand && other.allSuperIfaceIds.contains(cid)) {
                                overridden = true;
                                break;
                            }
                        }
                    }
                    if (!overridden) {
                        ii = cand;
                        break;
                    }
                }
            }
        }
        if (ii != null) {
            Integer defFnId = ii.hir.defaultFunctionIds().get(sup.memberName());
            if (defFnId != null) {
                WasmProgramLinker.FuncInfo dfi = ii.modInfo.functions.get(defFnId);
                if (dfi != null) {
                    emitSuperThisPush(call, sup);
                    emitBoundParams(
                            dfi.hir.params(),
                            dfi.hasOptMaskParam,
                            dfi.hasBoxedMissingOptParams,
                            null,
                            call.args(),
                            sup.binding(),
                            line,
                            dfi.paramRefTypes,
                            0);
                    c.call(dfi.directFuncIdx);
                    ctx.stackKind = dfi.hir.returnKind();
                    return;
                }
            }
            // Overloaded interface default method (e.g. `super.calc(u)` or `super.calc(x: u)`)
            List<Integer> ovIds = ii.hir.defaultOverloadFunctionIds().get(sup.memberName());
            if (ovIds != null && !ovIds.isEmpty()) {
                emitOverloadedSuperCall(ii, ovIds, call, sup);
                return;
            }
        }
        rt.emitStringLit(c, "Cannot resolve super method: " + sup.memberName());
        c.i32Const(line).call(rt.fnThrowMsg).unreachable();
        ctx.stackKind = PrimitiveKind.NONE;
    }

    private void emitSuperThisPush(HirExpr.Call call, HirCallTarget.Super sup) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        if (sup.thisVar() != null && ctx.vars.containsKey(sup.thisVar().id())) {
            fe.emitVarRead(sup.thisVar(), call.meta().line());
            c.refCast(ts.objectType);
        } else {
            c.localGet(ctx.thisLocal).refAsNonNull();
        }
    }

    private void emitOverloadedSuperCall(
            WasmObjectSystem.IfaceInfo ii,
            List<Integer> ovIds,
            HirExpr.Call call,
            HirCallTarget.Super sup) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int line = call.meta().line();
        PrimitiveKind resKind = call.meta().kind();

        // Find matching MakeOverloadSet metas in ii.hir.body() for precise runtime param
        // descriptors
        List<LoweringTargets.OverloadAltMetaInfo> metas = null;
        for (HirExpr stmt : ii.hir.body()) {
            if (stmt instanceof HirExpr.Def d
                    && sup.memberName().equals(d.name())
                    && d.value() instanceof HirExpr.MakeOverloadSet mos) {
                metas = mos.metas();
                break;
            }
        }

        // Evaluate $this and all source args once
        int thisL = ctx.newLocal("$supThis", WasmValType.refNull(ts.objectType));
        emitSuperThisPush(call, sup);
        c.localSet(thisL);

        int n = call.args().size();
        int[] argLocals = new int[n];
        for (int i = 0; i < n; i++) {
            fe.emitBoxed(call.args().get(i).value());
            argLocals[i] = ctx.newLocal("$supArg" + i, ts.anyRef());
            c.localSet(argLocals[i]);
        }

        int doneDepth = ctx.pushBlock("sup_ov_done");
        c.block(ts.valTypeFor(resKind));

        for (int k = 0; k < ovIds.size(); k++) {
            int fnId = ovIds.get(k);
            if (fnId < 0) continue;
            WasmProgramLinker.FuncInfo altFi = ii.modInfo.functions.get(fnId);
            if (altFi == null) continue;
            List<HirParam> params = altFi.hir.params();
            int pCount = params.size();
            // Statically bind call.args() (positional + named) to altFi's params
            int[] boundIdx = new int[pCount];
            java.util.Arrays.fill(boundIdx, -1);
            boolean namesMatch = true;
            for (int a = 0; a < n; a++) {
                String argName = call.args().get(a).name();
                if (argName == null) {
                    if (a >= pCount || boundIdx[a] >= 0) {
                        namesMatch = false;
                        break;
                    }
                    boundIdx[a] = a;
                } else {
                    int found = -1;
                    for (int p = 0; p < pCount; p++) {
                        if (argName.equals(params.get(p).name())) {
                            found = p;
                            break;
                        }
                    }
                    if (found < 0 || boundIdx[found] >= 0) {
                        namesMatch = false;
                        break;
                    }
                    boundIdx[found] = a;
                }
            }
            if (!namesMatch) continue;
            for (int p = 0; p < pCount; p++) {
                if (boundIdx[p] < 0 && params.get(p).defaultValue() == null) {
                    namesMatch = false;
                    break;
                }
            }
            if (!namesMatch) continue;

            // Emit runtime type checks on bound args
            String[] paramDescs =
                    (metas != null && k < metas.size()) ? metas.get(k).paramDescriptors() : null;
            boolean hasCheck = false;
            for (int p = 0; p < pCount; p++) {
                if (boundIdx[p] < 0) continue;
                String desc = (paramDescs != null && p < paramDescs.length) ? paramDescs[p] : null;
                if (desc != null && !desc.isEmpty()) {
                    fe.emitDescCheck(c, argLocals[boundIdx[p]], WasmTypeDesc.parse(desc), false);
                } else if (params.get(p).kind().isPrimitive()) {
                    c.localGet(argLocals[boundIdx[p]]).refTest(ts.boxTypeFor(params.get(p).kind()));
                } else {
                    continue;
                }
                if (hasCheck) {
                    c.op(WasmInstr.SimpleOp.I32_AND);
                }
                hasCheck = true;
            }
            if (hasCheck) {
                c.if_();
                ctx.pushBlock("sup_ov_br");
            }
            c.localGet(thisL).refAsNonNull();
            int optMask = 0;
            int optBit = 0;
            for (int p = 0; p < pCount; p++) {
                HirParam hp = params.get(p);
                boolean boxedOpt = altFi.hasBoxedMissingOptParams && hp.defaultValue() != null;
                if (boundIdx[p] >= 0) {
                    c.localGet(argLocals[boundIdx[p]]);
                    fe.convertRawValue(
                            PrimitiveKind.NONE, boxedOpt ? PrimitiveKind.NONE : hp.kind(), line);
                    if (!boxedOpt) {
                        altFi.castArg(c, p);
                    }
                } else if (boxedOpt) {
                    c.globalGet(rt.gMissing);
                } else {
                    ts.emitDefaultValue(c, ts.valTypeFor(hp.kind()));
                    altFi.castArg(c, p);
                    if (hp.defaultValue() != null) optMask |= (1 << optBit);
                }
                if (hp.defaultValue() != null) optBit++;
            }
            if (altFi.hasOptMaskParam) {
                c.i32Const(optMask);
            }
            c.call(altFi.directFuncIdx);
            fe.convertRawValue(altFi.hir.returnKind(), resKind, line);
            c.br(ctx.relDepth(doneDepth));
            if (hasCheck) {
                ctx.popBlock();
                c.end();
            }
        }

        rt.emitStringLit(c, "No matching overload");
        c.i32Const(line).call(rt.fnThrowMsg).unreachable();
        ctx.popBlock();
        c.end();
        ctx.stackKind = resKind;
    }

    // ---------------------------------------------------------------- ModuleExportGet,
    // DynamicSelect, DynamicFieldAssign, Safe call

    public void emitModuleExportGet(HirExpr.FieldGet g, HirFieldTarget.ModuleExport me) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        if (g.receiver() instanceof HirExpr.NameRead nr
                && nr.definitelyDefined()
                && !fe.isShadowedInNsScope(nr.name())) {
            WasmProgramLinker.ModuleLinkInfo targetMod =
                    ctx.modInfo.immutableModuleImports.get(nr.name());
            if (targetMod != null) {
                String exportName = me.target().name();
                if (targetMod.immutableTopLevelConsts.containsKey(exportName)) {
                    fe.emitConstValue(
                            targetMod.immutableTopLevelConsts.get(exportName), g.meta().line());
                    if (g.meta().kind().isPrimitive() && ctx.stackKind != g.meta().kind()) {
                        fe.convertStack(
                                ctx.stackKind,
                                g.meta().kind(),
                                g.meta().line(),
                                g.meta().flagSet());
                    }
                    return;
                }
                if (targetMod.topLevelDefIndex.containsKey(exportName)
                        && targetMod.immutableTopLevelNames.contains(exportName)) {
                    WasmProgramLinker.ModuleGlobal tmg = targetMod.moduleGlobals.get(exportName);
                    if (tmg != null) {
                        c.globalGet(tmg.globalIdx());
                        ctx.stackKind = tmg.kind();
                        ctx.stackFlagSet = tmg.flagSet();
                        if (g.meta().flagSet() != null && ctx.stackKind == PrimitiveKind.NONE) {
                            fe.linker()
                                    .flagSets()
                                    .emitUnboxOnStack(c, g.meta().flagSet(), g.meta().line());
                            ctx.stackKind = g.meta().kind();
                            ctx.stackFlagSet = g.meta().flagSet();
                        } else if (g.meta().kind().isPrimitive()
                                && ctx.stackKind != g.meta().kind()) {
                            fe.convertStack(
                                    ctx.stackKind,
                                    g.meta().kind(),
                                    g.meta().line(),
                                    g.meta().flagSet());
                        }
                        return;
                    }
                }
            }
        }
        fe.emitBoxed(g.receiver());
        c.refCast(ts.moduleValType)
                .structGet(ts.moduleValType, 2)
                .i32Const(me.target().index())
                .arrayGet(ts.anyArrType);
        ctx.stackKind = PrimitiveKind.NONE;
        if (g.meta().kind().isPrimitive()) {
            fe.convertStack(
                    PrimitiveKind.NONE, g.meta().kind(), g.meta().line(), g.meta().flagSet());
        }
    }

    public void emitDynamicSelect(HirExpr.FieldGet s, HirFieldTarget.DynamicMember dm) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        if (!dm.safe() && ctx.staticArrayLocal < 0) {
            WasmObjectSystem.ClassInfo ci = resolveDirectImmutableClass(s.receiver());
            if (ci != null && ci.immutableStaticFields.contains(dm.memberName())) {
                if (ci.immutableStaticConsts.containsKey(dm.memberName())) {
                    fe.emitConstValue(
                            ci.immutableStaticConsts.get(dm.memberName()), s.meta().line());
                    if (s.meta().kind().isPrimitive() && ctx.stackKind != s.meta().kind()) {
                        fe.convertStack(
                                ctx.stackKind,
                                s.meta().kind(),
                                s.meta().line(),
                                s.meta().flagSet());
                    }
                    return;
                }
                int sIdx = ci.shape.staticIndex(dm.memberName());
                if (sIdx >= 0 && sIdx < ci.staticFieldGlobals.length) {
                    c.globalGet(ci.staticFieldGlobals[sIdx]);
                    ctx.stackKind = PrimitiveKind.NONE;
                    if (s.meta().kind().isPrimitive()) {
                        fe.convertStack(
                                PrimitiveKind.NONE,
                                s.meta().kind(),
                                s.meta().line(),
                                s.meta().flagSet());
                    }
                    return;
                }
            }
        }
        fe.emitBoxed(s.receiver());
        int recv = ctx.newLocal("$selRecv", ts.anyRef());
        c.localTee(recv);
        if (dm.safe()) {
            c.refIsNull().if_(ts.anyRef()).refNull(ts.anyType).else_();
            ctx.pushBlock("safe_sel");
        } else {
            c.refIsNull().if_();
            rt.emitStringLit(c, "Null receiver for ." + dm.memberName());
            c.i32Const(s.meta().line()).call(rt.fnThrowMsg).unreachable().end();
        }
        WasmObjectSystem.IfaceInfo ii =
                dm.interfaceTypeId() != null ? objects.ifaceByTypeId(dm.interfaceTypeId()) : null;
        PrimitiveKind readKind = PrimitiveKind.NONE;
        if (ii != null) {
            // Field of a static interface: jump on the receiver's class id (BIP025-D16).
            PrimitiveKind want = dm.safe() ? PrimitiveKind.NONE : s.meta().kind();
            readKind = objects.interfaceGetterKind(ii, dm.memberName(), want);
            c.localGet(recv).refCast(ts.objectType);
            c.call(objects.interfaceGetter(ii, dm.memberName(), want));
        } else {
            emitDynamicMemberRead(recv, dm.memberName(), s.meta().line());
        }
        if (dm.safe()) {
            ctx.popBlock();
            c.end();
        }
        ctx.stackKind = readKind;
        ctx.stackFlagSet = readKind.isPrimitive() ? s.meta().flagSet() : null;
        if (!dm.safe() && s.meta().kind().isPrimitive() && readKind != s.meta().kind()) {
            fe.convertStack(readKind, s.meta().kind(), s.meta().line(), s.meta().flagSet());
        }
    }

    public void emitDynamicMemberRead(int recvLocal, String memberName, int line) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int done = ctx.pushBlock("sel_done");
        c.block(ts.anyRef());

        // 1. Babble $Object -> vtable.getMemberFn
        c.localGet(recvLocal).refTest(ts.objectType).if_();
        ctx.pushBlock("sel_obj");
        c.localGet(recvLocal).refCast(ts.objectType);
        rt.emitStringLit(c, memberName);
        c.localGet(recvLocal)
                .refCast(ts.objectType)
                .structGet(ts.objectType, 0)
                .structGet(ts.vtableType, 9)
                .refAsNonNull()
                .callRef(ts.getMemFnSigType)
                .br(ctx.relDepth(done));
        ctx.popBlock();
        c.end();

        // 2. $ModuleVal -> lookup export by name
        c.localGet(recvLocal).refTest(ts.moduleValType).if_();
        ctx.pushBlock("sel_mod");
        int mv = ctx.newLocal("$mv", WasmValType.refNull(ts.moduleValType));
        int mnames = ctx.newLocal("$mnames", WasmValType.refNull(ts.anyArrType));
        int mlen = ctx.newLocal("$mlen", WasmValType.I32);
        int mi = ctx.newLocal("$mi", WasmValType.I32);
        c.localGet(recvLocal)
                .refCast(ts.moduleValType)
                .localTee(mv)
                .structGet(ts.moduleValType, 3)
                .localTee(mnames)
                .arrayLen()
                .localSet(mlen);
        c.i32Const(0).localSet(mi);
        int mloop = ctx.pushBlock("sel_mloop");
        c.loop();
        c.localGet(mi).localGet(mlen).op(WasmInstr.SimpleOp.I32_LT_S).if_();
        ctx.pushBlock("sel_mif");
        c.localGet(mnames)
                .refAsNonNull()
                .localGet(mi)
                .arrayGet(ts.anyArrType)
                .refCast(ts.stringType);
        rt.emitStringLit(c, memberName);
        c.call(rt.fnStrEq).if_();
        ctx.pushBlock("sel_mhit");
        c.localGet(mv)
                .refAsNonNull()
                .structGet(ts.moduleValType, 2)
                .localGet(mi)
                .arrayGet(ts.anyArrType)
                .br(ctx.relDepth(done));
        ctx.popBlock();
        c.end();
        c.localGet(mi)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(mi)
                .br(ctx.relDepth(mloop));
        ctx.popBlock();
        c.end();
        ctx.popBlock();
        c.end();
        ctx.popBlock();
        c.end();

        // 3. $ClassVal statics lookup
        c.localGet(recvLocal).refTest(ts.classValType).if_();
        ctx.pushBlock("sel_cls");
        for (WasmObjectSystem.ClassInfo ci : objects.allClasses()) {
            int sIdx = ci.shape.staticIndex(memberName);
            if (sIdx < 0) continue;
            c.localGet(recvLocal)
                    .refCast(ts.classValType)
                    .structGet(ts.classValType, 3)
                    .i32Const(ci.classId)
                    .op(WasmInstr.SimpleOp.I32_EQ)
                    .if_();
            ctx.pushBlock("sel_cls_hit");
            int stVal = ctx.newLocal("$clsStV", ts.anyRef());
            c.localGet(recvLocal)
                    .refCast(ts.classValType)
                    .structGet(ts.classValType, 5)
                    .refAsNonNull()
                    .i32Const(sIdx)
                    .arrayGet(ts.anyArrType)
                    .localTee(stVal)
                    .globalGet(rt.gUndefined)
                    .refEq()
                    .if_();
            rt.emitStringLit(c, "Member used before definition: " + memberName);
            c.i32Const(line).call(rt.fnThrowMsg).unreachable().end();
            c.localGet(stVal).br(ctx.relDepth(done));
            ctx.popBlock();
            c.end();
        }
        ctx.popBlock();
        c.end();

        // 4. $IfaceVal statics lookup
        c.localGet(recvLocal).refTest(ts.ifaceValType).if_();
        ctx.pushBlock("sel_iface");
        for (WasmObjectSystem.IfaceInfo ii : objects.allIfaces()) {
            int sIdx = ii.hir.shape().staticIndex(memberName);
            if (sIdx < 0) continue;
            c.localGet(recvLocal)
                    .refCast(ts.ifaceValType)
                    .structGet(ts.ifaceValType, 0)
                    .i32Const(ii.ifaceIdx)
                    .op(WasmInstr.SimpleOp.I32_EQ)
                    .if_();
            ctx.pushBlock("sel_if_hit");
            int stVal = ctx.newLocal("$ifStV", ts.anyRef());
            c.localGet(recvLocal)
                    .refCast(ts.ifaceValType)
                    .structGet(ts.ifaceValType, 2)
                    .refAsNonNull()
                    .i32Const(sIdx)
                    .arrayGet(ts.anyArrType)
                    .localTee(stVal)
                    .globalGet(rt.gUndefined)
                    .refEq()
                    .if_();
            rt.emitStringLit(c, "Member used before definition: " + memberName);
            c.i32Const(line).call(rt.fnThrowMsg).unreachable().end();
            c.localGet(stVal).br(ctx.relDepth(done));
            ctx.popBlock();
            c.end();
        }
        ctx.popBlock();
        c.end();

        // 5. $BabbleException message/cause
        if ("message".equals(memberName) || "cause".equals(memberName)) {
            c.localGet(recvLocal).refTest(ts.babbleExnType).if_();
            ctx.pushBlock("sel_exn");
            c.localGet(recvLocal)
                    .refCast(ts.babbleExnType)
                    .structGet(ts.babbleExnType, "message".equals(memberName) ? 0 : 1)
                    .br(ctx.relDepth(done));
            ctx.popBlock();
            c.end();
        }

        rt.emitStringLit(c, "No such member: " + memberName);
        c.i32Const(line).call(rt.fnThrowMsg).unreachable();
        ctx.popBlock();
        c.end();
    }

    public void emitDynamicFieldAssign(HirExpr.FieldSet a, HirFieldTarget.DynamicMember dm) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        fe.emitBoxed(a.receiver());
        int recv = ctx.newLocal("$dfRecv", ts.anyRef());
        c.localSet(recv);

        org.babblelang.ir.hir.HirFlagSetMeta ffs = a.meta().flagSet();
        if (a.operator() == null || "=".equals(a.operator())) {
            fe.emitAndWiden(a.value());
            fe.widenStackRank(a.meta().wideningRank(), a.meta().line());
            fe.convertStack(ctx.stackKind, PrimitiveKind.NONE, a.meta().line(), ffs);
        } else if (ffs != null) {
            PrimitiveKind fsk = ffs.storageKind();
            fe.emitCompoundValue(
                    fsk,
                    () -> {
                        emitDynamicMemberRead(recv, dm.memberName(), a.meta().line());
                        fe.convertStack(PrimitiveKind.NONE, fsk, a.meta().line(), ffs);
                    },
                    a.operator(),
                    a.value(),
                    dm.targetText(),
                    dm.valueText(),
                    a.meta().line());
            fe.widenStackRank(a.meta().wideningRank(), a.meta().line());
            fe.convertStack(ctx.stackKind, PrimitiveKind.NONE, a.meta().line(), ffs);
        } else {
            fe.emitCompoundValue(
                    PrimitiveKind.NONE,
                    () -> {
                        emitDynamicMemberRead(recv, dm.memberName(), a.meta().line());
                        ctx.stackKind = PrimitiveKind.NONE;
                    },
                    a.operator(),
                    a.value(),
                    dm.targetText(),
                    dm.valueText(),
                    a.meta().line());
            fe.widenStackRank(a.meta().wideningRank(), a.meta().line());
            fe.convertStack(ctx.stackKind, PrimitiveKind.NONE, a.meta().line());
        }
        int val = ctx.newLocal("$dfVal", ts.anyRef());
        c.localSet(val);

        c.localGet(recv).refTest(ts.objectType).if_();
        c.localGet(recv).refCast(ts.objectType);
        rt.emitStringLit(c, dm.memberName());
        c.localGet(val)
                .localGet(recv)
                .refCast(ts.objectType)
                .structGet(ts.objectType, 0)
                .structGet(ts.vtableType, 10)
                .refAsNonNull()
                .callRef(ts.setMemFnSigType)
                .drop();
        c.else_();
        // Check $ClassVal static assignment
        c.localGet(recv).refTest(ts.classValType).if_();
        for (WasmObjectSystem.ClassInfo ci : objects.allClasses()) {
            int sIdx = ci.shape.staticIndex(dm.memberName());
            if (sIdx >= 0) {
                emitStaticSlotAssignArm(
                        c,
                        recv,
                        val,
                        ts.classValType,
                        3,
                        ci.classId,
                        5,
                        sIdx,
                        ci.shape.isStaticMethod(sIdx),
                        dm.memberName(),
                        a.meta().line());
            }
        }
        c.else_();
        // Check $IfaceVal static assignment
        c.localGet(recv).refTest(ts.ifaceValType).if_();
        for (WasmObjectSystem.IfaceInfo ii : objects.allIfaces()) {
            int sIdx = ii.hir.shape().staticIndex(dm.memberName());
            if (sIdx >= 0) {
                emitStaticSlotAssignArm(
                        c,
                        recv,
                        val,
                        ts.ifaceValType,
                        0,
                        ii.ifaceIdx,
                        2,
                        sIdx,
                        ii.hir.shape().isStaticMethod(sIdx),
                        dm.memberName(),
                        a.meta().line());
            }
        }
        c.else_();
        // Check $ModuleVal assignment -> exact Module.setMember diagnostics
        c.localGet(recv).refTest(ts.moduleValType).if_();
        int mv = ctx.newLocal("$dfMv", WasmValType.refNull(ts.moduleValType));
        int mnames = ctx.newLocal("$dfMNames", WasmValType.refNull(ts.anyArrType));
        int mlen = ctx.newLocal("$dfMLen", WasmValType.I32);
        int mi = ctx.newLocal("$dfMI", WasmValType.I32);
        c.localGet(recv)
                .refCast(ts.moduleValType)
                .localTee(mv)
                .structGet(ts.moduleValType, 3)
                .localTee(mnames)
                .arrayLen()
                .localSet(mlen);
        c.i32Const(0).localSet(mi);
        c.block()
                .loop()
                .localGet(mi)
                .localGet(mlen)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .brIf(1)
                .localGet(mnames)
                .refAsNonNull()
                .localGet(mi)
                .arrayGet(ts.anyArrType)
                .refCast(ts.stringType);
        rt.emitStringLit(c, dm.memberName());
        c.call(rt.fnStrEq).if_();
        rt.emitStringLit(c, "Cannot assign to an export: " + dm.memberName());
        c.i32Const(a.meta().line())
                .call(rt.fnThrowMsg)
                .unreachable()
                .end()
                .localGet(mi)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(mi)
                .br(0)
                .end()
                .end();
        rt.emitStringLit(c, "No such export: " + dm.memberName() + " in ");
        c.localGet(mv)
                .refAsNonNull()
                .structGet(ts.moduleValType, 1)
                .call(rt.fnStrConcat)
                .i32Const(a.meta().line())
                .call(rt.fnThrowMsg)
                .unreachable();
        c.else_();
        rt.emitStringLit(c, "Cannot assign member: " + dm.memberName());
        c.i32Const(a.meta().line()).call(rt.fnThrowMsg).unreachable();
        c.end().end().end().end();

        c.localGet(val);
        ctx.stackKind = PrimitiveKind.NONE;
    }

    private void emitStaticSlotAssignArm(
            WasmCodeBuilder c,
            int recv,
            int val,
            int holderType,
            int idField,
            int idVal,
            int slotsField,
            int sIdx,
            boolean isMethod,
            String memberName,
            int line) {
        c.localGet(recv)
                .refCast(holderType)
                .structGet(holderType, idField)
                .i32Const(idVal)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_();
        if (isMethod) {
            rt.emitStringLit(c, "Cannot assign method: " + memberName);
            c.i32Const(line).call(rt.fnThrowMsg).unreachable();
        } else {
            c.localGet(recv)
                    .refCast(holderType)
                    .structGet(holderType, slotsField)
                    .refAsNonNull()
                    .i32Const(sIdx)
                    .arrayGet(ts.anyArrType)
                    .globalGet(rt.gUndefined)
                    .refEq()
                    .if_();
            rt.emitStringLit(c, "Member used before definition: " + memberName);
            c.i32Const(line).call(rt.fnThrowMsg).unreachable().end();
            c.localGet(recv)
                    .refCast(holderType)
                    .structGet(holderType, slotsField)
                    .refAsNonNull()
                    .i32Const(sIdx)
                    .localGet(val)
                    .arraySet(ts.anyArrType);
        }
        c.end();
    }

    private void emitDynamicMethodCall(
            HirExpr receiver,
            String memberName,
            List<HirCallArg> args,
            PrimitiveKind expectedKind,
            int line) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        fe.emitBoxed(receiver);
        int recv = ctx.newLocal("$dmRecv", ts.anyRef());
        c.localSet(recv);
        calls.emitDynamicMethodOnReceiverLocal(recv, memberName, args, null, line);
        ctx.stackKind = PrimitiveKind.NONE;
        if (expectedKind.isPrimitive()) fe.convertStack(PrimitiveKind.NONE, expectedKind, line);
    }

    private void emitDynamicMethodCallExprs(
            HirExpr receiver,
            String memberName,
            List<HirExpr> args,
            PrimitiveKind expectedKind,
            int line) {
        List<HirCallArg> callArgs = new java.util.ArrayList<>(args.size());
        for (HirExpr a : args) {
            callArgs.add(new HirCallArg(null, a));
        }
        emitDynamicMethodCall(receiver, memberName, callArgs, expectedKind, line);
    }

    /**
     * Resolves an expression to a definitely-defined immutable top-level class (local or imported).
     */
    public WasmObjectSystem.ClassInfo resolveDirectImmutableClass(HirExpr expr) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        HirExpr u = expr;
        while (u instanceof HirExpr.Annotation a
                && a.op() instanceof org.babblelang.ir.hir.AnnotationOp.TypeApply) {
            u = a.operand();
        }
        if (u instanceof HirExpr.ThisRef && ctx.staticOwnerClass != null) {
            // A class evaluated more than once keeps its statics in each evaluation's value.
            return ctx.staticOwnerClass.perEval ? null : ctx.staticOwnerClass;
        }
        if (u instanceof HirExpr.NameRead nr && !fe.isShadowedInNsScope(nr.name())) {
            boolean defined =
                    nr.definitelyDefined()
                            || (ctx.currentTopLevelStmtIdx >= 0
                                    && ctx.modInfo.topLevelDefIndex.getOrDefault(
                                                    nr.name(), Integer.MAX_VALUE)
                                            < ctx.currentTopLevelStmtIdx);
            if (defined) {
                return ctx.modInfo.immutableTopLevelClasses.get(nr.name());
            }
        } else if (u instanceof HirExpr.FieldGet meg
                && meg.target() instanceof HirFieldTarget.ModuleExport me
                && meg.receiver() instanceof HirExpr.NameRead modNr
                && !fe.isShadowedInNsScope(modNr.name())) {
            boolean defined =
                    modNr.definitelyDefined()
                            || (ctx.currentTopLevelStmtIdx >= 0
                                    && ctx.modInfo.topLevelDefIndex.getOrDefault(
                                                    modNr.name(), Integer.MAX_VALUE)
                                            < ctx.currentTopLevelStmtIdx);
            if (defined) {
                WasmProgramLinker.ModuleLinkInfo targetMod =
                        ctx.modInfo.immutableModuleImports.get(modNr.name());
                if (targetMod != null) {
                    return targetMod.immutableTopLevelClasses.get(me.target().name());
                }
            }
        }
        return null;
    }

    /** Shared helper: binds positional/named/optional arguments for a parameter list. */
    public void emitBoundParams(
            List<HirParam> params,
            boolean hasOptMask,
            boolean hasBoxedMissingOpt,
            List<HirExpr> plainArgs,
            List<HirCallArg> callArgs,
            LoweringTargets.ArgumentBinding binding,
            int line) {
        emitBoundParams(
                params,
                hasOptMask,
                hasBoxedMissingOpt,
                plainArgs,
                callArgs,
                binding,
                line,
                null,
                0);
    }

    /**
     * Like {@link #emitBoundParams(List, boolean, boolean, List, List,
     * LoweringTargets.ArgumentBinding, int)}, casting each argument to {@code refTypes} ({@code
     * BIP071-D11}) and passing linear {@code (ptr, len)} pairs for bits set in {@code linMask}.
     */
    public void emitBoundParams(
            List<HirParam> params,
            boolean hasOptMask,
            boolean hasBoxedMissingOpt,
            List<HirExpr> plainArgs,
            List<HirCallArg> callArgs,
            LoweringTargets.ArgumentBinding binding,
            int line,
            int[] refTypes,
            int linMask) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int paramCount = params.size();
        int srcCount = plainArgs != null ? plainArgs.size() : callArgs.size();

        boolean[] optFlags = null;
        if (hasOptMask) {
            optFlags = new boolean[paramCount];
            for (int p = 0; p < paramCount; p++) {
                optFlags[p] = params.get(p).defaultValue() != null;
            }
        }

        if (binding == null || (binding.isIdentityPositional() && !binding.hasRest())) {
            for (int p = 0; p < paramCount; p++) {
                HirParam hp = params.get(p);
                boolean boxedOpt = hasBoxedMissingOpt && hp.defaultValue() != null;
                if (p < srcCount) {
                    HirExpr argExpr =
                            plainArgs != null ? plainArgs.get(p) : callArgs.get(p).value();
                    if (linMask != 0 && (linMask & (1 << p)) != 0) {
                        var slot =
                                org.babblelang.runtime.wasm.WasmLinearArrayEmitter.materializeSlot(
                                        fe, argExpr);
                        c.localGet(slot.ptrLocal()).localGet(slot.lenLocal());
                    } else if (boxedOpt) {
                        fe.emitBoxed(argExpr);
                    } else {
                        fe.emitAs(argExpr, hp.kind());
                        castToParam(c, refTypes, p);
                    }
                } else if (boxedOpt) {
                    c.globalGet(rt.gMissing);
                } else {
                    ts.emitDefaultValue(c, ts.valTypeFor(hp.kind()));
                    castToParam(c, refTypes, p);
                }
            }
            if (hasOptMask) {
                int mask = 0;
                int optBit = 0;
                for (int p = 0; p < paramCount; p++) {
                    if (params.get(p).defaultValue() != null) {
                        if (p >= srcCount) mask |= (1 << optBit);
                        optBit++;
                    }
                }
                c.i32Const(mask);
            }
            return;
        }

        int[] argLocals = new int[srcCount];
        PrimitiveKind[] argKinds = new PrimitiveKind[srcCount];
        for (int a = 0; a < srcCount; a++) {
            HirExpr argExpr = plainArgs != null ? plainArgs.get(a) : callArgs.get(a).value();
            PrimitiveKind tk = PrimitiveKind.NONE;
            for (int p = 0; p < binding.paramToArg().length && p < paramCount; p++) {
                if (p != binding.restParam() && binding.paramToArg()[p] == a) {
                    HirParam hp = params.get(p);
                    tk =
                            (hasBoxedMissingOpt && hp.defaultValue() != null)
                                    ? PrimitiveKind.NONE
                                    : hp.kind();
                    break;
                }
            }
            fe.emitAs(argExpr, tk);
            argKinds[a] = tk;
            argLocals[a] = ctx.newLocal("$bp" + a, ts.valTypeFor(tk));
            c.localSet(argLocals[a]);
        }
        for (int p = 0; p < paramCount; p++) {
            HirParam hp = params.get(p);
            boolean boxedOpt = hasBoxedMissingOpt && hp.defaultValue() != null;
            if (p == binding.restParam()) {
                emitRestListFromLocals(binding, argLocals, argKinds, line);
                if (binding.isPackRest()) {
                    c.call(linker.tuples().fnTupleFromList);
                }
                continue;
            }
            int srcIdx = p < binding.paramToArg().length ? binding.paramToArg()[p] : -1;
            if (srcIdx >= 0 && srcIdx < srcCount) {
                c.localGet(argLocals[srcIdx]);
                fe.convertRawValue(
                        argKinds[srcIdx], boxedOpt ? PrimitiveKind.NONE : hp.kind(), line);
                if (!boxedOpt) {
                    castToParam(c, refTypes, p);
                }
            } else if (boxedOpt) {
                c.globalGet(rt.gMissing);
            } else {
                ts.emitDefaultValue(c, ts.valTypeFor(hp.kind()));
                castToParam(c, refTypes, p);
            }
        }
        if (hasOptMask) {
            c.i32Const((int) binding.specMaskFor(optFlags));
        }
    }

    private static void castToParam(WasmCodeBuilder c, int[] refTypes, int p) {
        if (refTypes != null && p < refTypes.length && refTypes[p] >= 0) {
            c.refCastNull(refTypes[p]);
        }
    }

    private void emitRestListFromLocals(
            LoweringTargets.ArgumentBinding binding,
            int[] argLocals,
            PrimitiveKind[] argKinds,
            int line) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int[] rArgs = binding.restArgs();
        boolean[] rSpreads = binding.restArgIsSpread();
        int restL = ctx.newLocal("$bpRestL", WasmValType.ref(ts.listType));
        c.i32Const(Math.max(4, rArgs.length)).call(linker.collections().fnListNew).localSet(restL);
        for (int i = 0; i < rArgs.length; i++) {
            int ai = rArgs[i];
            c.localGet(restL).localGet(argLocals[ai]);
            fe.convertRawValue(argKinds[ai], PrimitiveKind.NONE, line);
            if (i < rSpreads.length && rSpreads[i]) {
                c.i32Const(line).call(linker.collections().fnListAddAll).drop();
            } else {
                c.call(linker.collections().fnListAdd).drop();
            }
        }
        c.localGet(restL);
    }
}
