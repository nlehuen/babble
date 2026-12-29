package org.babblelang.backend.wasm;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;
import org.babblelang.common.ClassShape;
import org.babblelang.ir.hir.HirFlagSetMeta;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.runtime.wasm.WasmRuntimeGen;

/**
 * Closed-world {@code $ITable_I} slot layout, dispatch thunks, and inherited default lookup for
 * {@link WasmObjectSystem} ({@code BIP025-I2}).
 */
final class WasmITableGen {
    private final WasmObjectSystem objects;
    private final WasmProgramLinker linker;
    private final WasmModule mod;
    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;

    /** Per class, interface and slot: the function its itable slot holds, made once. */
    private final Map<String, Integer> entries = new HashMap<>();

    /** Per interface and slot: its class-id dispatcher (BIP025-D15). */
    private final Map<String, Integer> dispatchers = new HashMap<>();

    /** Per interface, field and result kind: its class-id getter (BIP025-D16). */
    private final Map<String, Integer> getters = new HashMap<>();

    WasmITableGen(WasmObjectSystem objects, WasmProgramLinker linker) {
        this.objects = objects;
        this.linker = linker;
        this.mod = linker.module();
        this.ts = linker.types();
        this.rt = linker.runtime();
    }

    int itableMethodSig(LoweringTargets.FunctionSignature sig) {
        List<WasmValType> params = new ArrayList<>();
        params.add(WasmValType.ref(ts.objectType));
        for (PrimitiveKind pk : sig.parameterKinds()) {
            params.add(ts.valTypeFor(pk));
        }
        if (sig.hasOptionalMask()) {
            params.add(sig.isLongOptionalMask() ? WasmValType.I64 : WasmValType.I32);
        }
        List<WasmValType> results = List.of(ts.valTypeFor(sig.returnKind()));
        return ts.internFuncType(params, results);
    }

    List<WasmTypeDef.Field> declareInterfaceITableSlots(
            List<WasmProgramLinker.ModuleLinkInfo> modules,
            WasmObjectSystem.IfaceInfo ii,
            LoweringTargets.TypeHierarchyInfo thi) {
        List<WasmTypeDef.Field> itableFields = new ArrayList<>();
        if (thi != null && thi.interfaceMembers() != null) {
            for (Map.Entry<String, LoweringTargets.MemberSpec> e :
                    thi.interfaceMembers().entrySet()) {
                LoweringTargets.MemberSpec ms = e.getValue();
                if (ms.callable() && ms.declaredSignature() != null) {
                    LoweringTargets.FunctionSignature sig = ms.declaredSignature();
                    int slotIdx = ii.slots.size();
                    int wasmSig = itableMethodSig(sig);
                    WasmObjectSystem.ITableSlot slot =
                            new WasmObjectSystem.ITableSlot(
                                    slotIdx,
                                    e.getKey(),
                                    e.getKey(),
                                    -1,
                                    sig,
                                    wasmSig,
                                    sig.hasOptionalMask());
                    ii.slots.add(slot);
                    ii.slotByName.put(e.getKey(), slot);
                    itableFields.add(
                            WasmTypeSystem.field(
                                    "m_" + e.getKey(), WasmValType.ref(wasmSig), false));

                    LoweringTargets.UnboxedCompanionSpec comp = ms.unboxedCompanion();
                    if (canResolveUnboxRecordsInModules(modules, comp)) {
                        String uKey = e.getKey() + LoweringTargets.UnboxedCompanionSpec.SUFFIX;
                        LoweringTargets.FunctionSignature uSig = comp.unboxedSignature();
                        int uSlotIdx = ii.slots.size();
                        int uWasmSig = itableMethodSig(uSig);
                        WasmObjectSystem.ITableSlot uSlot =
                                new WasmObjectSystem.ITableSlot(
                                        uSlotIdx,
                                        uKey,
                                        e.getKey(),
                                        -1,
                                        uSig,
                                        uWasmSig,
                                        false,
                                        comp);
                        ii.slots.add(uSlot);
                        ii.slotByName.put(uKey, uSlot);
                        itableFields.add(
                                WasmTypeSystem.field(
                                        "m_" + WasmProgramLinker.sanitizeName(uKey),
                                        WasmValType.ref(uWasmSig),
                                        false));
                    }
                } else if (ms.isOverloaded()) {
                    List<LoweringTargets.FunctionSignature> sigs = ms.overloadSignatures();
                    for (int k = 0; k < sigs.size(); k++) {
                        String slotKey = e.getKey() + "$" + k;
                        LoweringTargets.FunctionSignature sig = sigs.get(k);
                        int slotIdx = ii.slots.size();
                        int wasmSig = itableMethodSig(sig);
                        WasmObjectSystem.ITableSlot slot =
                                new WasmObjectSystem.ITableSlot(
                                        slotIdx,
                                        slotKey,
                                        e.getKey(),
                                        k,
                                        sig,
                                        wasmSig,
                                        sig.hasOptionalMask());
                        ii.slots.add(slot);
                        ii.slotByName.put(slotKey, slot);
                        itableFields.add(
                                WasmTypeSystem.field(
                                        "m_" + WasmProgramLinker.sanitizeName(slotKey),
                                        WasmValType.ref(wasmSig),
                                        false));
                    }
                }
            }
        }
        return itableFields;
    }

    private static void emitTestSlotOptBit(
            WasmCodeBuilder c,
            LoweringTargets.FunctionSignature sig,
            int maskLocal,
            int slotOptBit) {
        if (sig.isLongOptionalMask()) {
            c.localGet(maskLocal)
                    .i64Const(1L << slotOptBit)
                    .op(WasmInstr.SimpleOp.I64_AND)
                    .i64Const(0L)
                    .op(WasmInstr.SimpleOp.I64_NE);
        } else {
            c.localGet(maskLocal).i32Const(1 << slotOptBit).op(WasmInstr.SimpleOp.I32_AND);
        }
    }

    private static boolean canResolveUnboxRecordsInModules(
            List<WasmProgramLinker.ModuleLinkInfo> modules,
            LoweringTargets.UnboxedCompanionSpec comp) {
        if (comp == null) {
            return false;
        }
        for (LoweringTargets.UnboxParamLayout up : comp.paramLayouts()) {
            if (up == null) {
                continue;
            }
            org.babblelang.ir.hir.HirClass hc = findRecordClass(modules, up.recordTypeId());
            if (hc == null || !hc.capturedVars().isEmpty()) {
                return false;
            }
            int ctorParamCount =
                    hc.constructors().isEmpty()
                            ? hc.params().size()
                            : hc.constructors().get(0).params().size();
            if (ctorParamCount != up.fieldCount()) {
                return false;
            }
        }
        return true;
    }

    private static org.babblelang.ir.hir.HirClass findRecordClass(
            List<WasmProgramLinker.ModuleLinkInfo> modules, String typeId) {
        if (modules == null || typeId == null) {
            return null;
        }
        for (WasmProgramLinker.ModuleLinkInfo m : modules) {
            for (org.babblelang.ir.hir.HirClass hc : m.input.hir().classes().values()) {
                if (typeId.equals(hc.typeId())) {
                    return hc;
                }
            }
        }
        return null;
    }

    /**
     * Returns the {@code $ITable_I} slot signature that class method {@code fn} matches exactly
     * ({@link #exactMatch}), or {@code -1}. A method's unboxed-record companion ({@code BIP061-I7})
     * is matched against the member's {@code $u0} slot. Such a method is declared with the slot's
     * signature, receiver erased to {@code (ref $Object)}, so the itable holds it directly instead
     * of a {@code thunk_C*} adapter ({@code BIP025-D7}).
     */
    int exactSlotSig(WasmObjectSystem.ClassInfo ci, HirFunction fn) {
        String member = fn.memberName();
        String slotKey = member;
        Integer own = member != null ? ci.hir.methodFunctionIds().get(member) : null;
        for (Map.Entry<String, Integer> e : ci.hir.unboxedMethodFunctionIds().entrySet()) {
            if (e.getValue() == fn.id()) {
                member = e.getKey();
                slotKey = member + LoweringTargets.UnboxedCompanionSpec.SUFFIX;
                own = e.getValue();
            }
        }
        if (own == null
                || own != fn.id()
                || ci.hir.overloadMethodFunctionIds().containsKey(member)) {
            return -1;
        }
        boolean companion = !slotKey.equals(member);
        for (WasmObjectSystem.IfaceInfo ii : ci.implementedIfaces) {
            WasmObjectSystem.ITableSlot slot = ii.slotByName.get(slotKey);
            if (slot != null
                    && (slot.unboxedCompanion() != null) == companion
                    && exactMatch(fn, slot)) {
                return slot.wasmSigTypeIdx();
            }
        }
        return -1;
    }

    /**
     * Whether {@code fn} can fill {@code slot} with no adapter: same parameter and return kinds, no
     * rest parameter or overload alternative, and either no optional parameter on both sides or the
     * same optional parameters passed through an identical {@code int} mask.
     */
    private static boolean exactMatch(HirFunction fn, WasmObjectSystem.ITableSlot slot) {
        LoweringTargets.FunctionSignature sig = slot.sig();
        if (slot.overloadAltIndex() >= 0
                || sig.restIndex() >= 0
                || fn.effectiveRestIndex() >= 0
                || fn.packRestIndex() >= 0
                || sig.returnKind() != fn.returnKind()
                || !sameKinds(sig.parameterKinds(), fn.params())) {
            return false;
        }
        boolean anyDefault = false;
        for (HirParam p : fn.params()) {
            anyDefault |= p.defaultValue() != null;
        }
        if (!anyDefault) {
            return !slot.hasOptMask();
        }
        if (fn.optionalMaskKind() != HirFunction.OptionalMaskKind.INT
                || !slot.hasOptMask()
                || sig.isLongOptionalMask()) {
            return false;
        }
        for (int p = 0; p < fn.params().size(); p++) {
            if (sig.isOptional(p) != (fn.params().get(p).defaultValue() != null)) {
                return false;
            }
        }
        return true;
    }

    private static boolean sameKinds(PrimitiveKind[] slotParams, List<HirParam> params) {
        if (slotParams.length != params.size()) {
            return false;
        }
        for (int p = 0; p < slotParams.length; p++) {
            if (slotParams[p] != params.get(p).kind()) {
                return false;
            }
        }
        return true;
    }

    void emitITableArray(WasmCodeBuilder c, WasmObjectSystem.ClassInfo ci) {
        List<WasmObjectSystem.IfaceInfo> allIfaces = objects.allIfaces();
        int ifaceCount = allIfaces.size();
        if (ifaceCount > 0 && !ci.implementedIfaces.isEmpty()) {
            for (int idx = 0; idx < ifaceCount; idx++) {
                WasmObjectSystem.IfaceInfo ii = allIfaces.get(idx);
                if (ci.implementedIfaces.contains(ii)) {
                    for (WasmObjectSystem.ITableSlot slot : ii.slots) {
                        c.refFunc(itableEntry(ci, ii, slot));
                    }
                    c.structNew(ii.itableStructType);
                } else {
                    c.refNull(ts.itableBaseType);
                }
            }
            c.arrayNewFixed(ts.itableArrType, ifaceCount);
        } else {
            c.refNull(ts.itableArrType);
        }
    }

    /**
     * The function an itable slot holds: the class method (or its unboxed-record companion) itself
     * when it was declared with the slot's exact signature ({@link #exactSlotSig}), an inherited
     * interface default method itself when it already has that signature, otherwise an adapting
     * thunk.
     */
    private int itableEntry(
            WasmObjectSystem.ClassInfo ci,
            WasmObjectSystem.IfaceInfo ii,
            WasmObjectSystem.ITableSlot slot) {
        String key = ci.classId + ":" + ii.ifaceIdx + ":" + slot.slotIdx();
        Integer known = entries.get(key);
        if (known != null) {
            return known;
        }
        int entry = makeITableEntry(ci, ii, slot);
        entries.put(key, entry);
        return entry;
    }

    private int makeITableEntry(
            WasmObjectSystem.ClassInfo ci,
            WasmObjectSystem.IfaceInfo ii,
            WasmObjectSystem.ITableSlot slot) {
        WasmProgramLinker.FuncInfo impl;
        if (slot.unboxedCompanion() == null) {
            impl =
                    findClassOrDefaultImpl(
                            ci, ii, slot.memberName(), slot.overloadAltIndex(), slot.sig());
        } else {
            Integer unbId = ci.hir.unboxedMethodFunctionIds().get(slot.memberName());
            impl = unbId != null ? ci.modInfo.functions.get(unbId) : null;
        }
        boolean direct =
                impl != null
                        && (impl.ownerClass == ci
                                ? impl.erasedSlotSig == slot.wasmSigTypeIdx()
                                : impl.isInterfaceDefault
                                        && impl.directFuncDef.typeIndex() == slot.wasmSigTypeIdx()
                                        && exactMatch(impl.hir, slot));
        if (direct) {
            mod.declareFuncRef(impl.directFuncIdx);
            return impl.directFuncIdx;
        }
        return emitITableThunk(ci, ii, slot);
    }

    /**
     * The dispatcher of an interface method (BIP025-D15): it has the slot's signature, reads the
     * receiver's class id from its vtable, and jumps through a {@code br_table} to a direct tail
     * call of the function that class's itable slot holds. The closed world knows every
     * implementing class, so an interface call needs no itable load, no cast of the itable and no
     * {@code call_ref}, and the engine can inline each target. A class id outside the table falls
     * back to the itable, which keeps the old behaviour for anything unforeseen.
     */
    int dispatcher(WasmObjectSystem.IfaceInfo ii, WasmObjectSystem.ITableSlot slot) {
        String key = ii.ifaceIdx + ":" + slot.slotIdx();
        Integer known = dispatchers.get(key);
        if (known != null) {
            return known;
        }
        List<WasmObjectSystem.ClassInfo> impls = implementers(ii);
        int paramCount = 1 + slot.sig().parameterKinds().length + (slot.hasOptMask() ? 1 : 0);
        List<String> names = new ArrayList<>(paramCount);
        names.add("$recv");
        for (int p = 1; p < paramCount; p++) {
            names.add("$a" + p);
        }
        WasmModule.FuncDef fd =
                mod.addFunction(
                        "dispatch_I"
                                + ii.ifaceIdx
                                + "_"
                                + WasmProgramLinker.sanitizeName(
                                        ii.hir.shape().name() + "_" + slot.slotKey()),
                        slot.wasmSigTypeIdx(),
                        names);
        dispatchers.put(key, fd.funcIndex());
        int[] targets = new int[impls.size()];
        for (int k = 0; k < impls.size(); k++) {
            targets[k] = itableEntry(impls.get(k), ii, slot);
        }
        WasmCodeBuilder c = fd.code();
        emitClassIdSwitch(c, impls);
        for (int k = 0; k < impls.size(); k++) {
            c.end();
            for (int p = 0; p < paramCount; p++) {
                c.localGet(p);
            }
            c.returnCall(targets[k]);
        }
        c.end();
        for (int p = 0; p < paramCount; p++) {
            c.localGet(p);
        }
        c.localGet(0)
                .structGet(ts.objectType, 0)
                .structGet(ts.vtableType, 4)
                .refAsNonNull()
                .i32Const(ii.ifaceIdx)
                .arrayGet(ts.itableArrType)
                .refCast(ii.itableStructType)
                .structGet(ii.itableStructType, slot.slotIdx())
                .returnCallRef(slot.wasmSigTypeIdx());
        return fd.funcIndex();
    }

    /** The classes that implement {@code ii}, directly or through a sub-interface, by class id. */
    private List<WasmObjectSystem.ClassInfo> implementers(WasmObjectSystem.IfaceInfo ii) {
        List<WasmObjectSystem.ClassInfo> impls = new ArrayList<>();
        for (WasmObjectSystem.ClassInfo ci : objects.allClasses()) {
            if (ci.implementedIfaces.contains(ii)) {
                impls.add(ci);
            }
        }
        impls.sort((a, b) -> Integer.compare(a.classId, b.classId));
        return impls;
    }

    /**
     * Opens one block per class of {@code impls} plus an outer fallback block, and jumps on the
     * class id of the receiver in local 0: arm k is the code after the k-th {@code end}, and the
     * code after the last {@code end} is the fallback. The table spans the implementing class ids
     * only; an id below them wraps to a large unsigned index and takes the fallback.
     */
    private void emitClassIdSwitch(WasmCodeBuilder c, List<WasmObjectSystem.ClassInfo> impls) {
        int minClassId = impls.isEmpty() ? 0 : impls.get(0).classId;
        int maxClassId = impls.isEmpty() ? -1 : impls.get(impls.size() - 1).classId;
        c.block();
        for (int k = 0; k < impls.size(); k++) {
            c.block();
        }
        List<Integer> labels = new ArrayList<>();
        for (int id = minClassId; id <= maxClassId; id++) {
            labels.add(impls.size());
        }
        for (int k = 0; k < impls.size(); k++) {
            labels.set(impls.get(k).classId - minClassId, k);
        }
        c.localGet(0).structGet(ts.objectType, 0).structGet(ts.vtableType, 0);
        if (minClassId > 0) {
            c.i32Const(minClassId).op(WasmInstr.SimpleOp.I32_SUB);
        }
        c.brTable(labels, impls.size());
    }

    /**
     * The getter of a field an interface declares (BIP025-D16): it takes the receiver as {@code
     * (ref $Object)} and jumps on its class id, like {@link #dispatcher}. A class that keeps the
     * field in its struct, defined once constructed, reads it with one {@code struct.get}; any
     * other class answers through its own {@code getMember}, and a class id outside the table
     * through the vtable's. The result has {@code kind} when every struct field read can produce it
     * without boxing, and is boxed otherwise; {@link #getterKind} says which. A boxed result of a
     * field the interface declares with a {@code string}, class, enum, interface or array type has
     * that type's heap type ({@code BIP071-D13}): every implementation holds a value of the
     * declared type, so the cast after a read the field's own type does not guarantee never fails.
     */
    int getter(WasmObjectSystem.IfaceInfo ii, String member, PrimitiveKind kind) {
        PrimitiveKind rk = getterKind(ii, member, kind);
        String key = ii.ifaceIdx + ":" + member + ":" + rk;
        Integer known = getters.get(key);
        if (known != null) {
            return known;
        }
        List<WasmObjectSystem.ClassInfo> impls = implementers(ii);
        int refType = rk.isPrimitive() ? -1 : getterRefType(ii, member);
        WasmValType result = refType >= 0 ? WasmValType.refNull(refType) : ts.valTypeFor(rk);
        int sig = ts.internFuncType(List.of(WasmValType.ref(ts.objectType)), List.of(result));
        WasmModule.FuncDef fd =
                mod.addFunction(
                        "get_I"
                                + ii.ifaceIdx
                                + "_"
                                + WasmProgramLinker.sanitizeName(
                                        ii.hir.shape().name() + "_" + member)
                                + (rk.isPrimitive()
                                        ? "_" + rk.name().toLowerCase(Locale.ROOT)
                                        : ""),
                        sig,
                        List.of("$recv"));
        getters.put(key, fd.funcIndex());
        WasmCodeBuilder c = fd.code();
        emitClassIdSwitch(c, impls);
        for (WasmObjectSystem.ClassInfo ci : impls) {
            c.end();
            int i = ci.shape.memberIndex(member);
            if (isDirectField(ci, i)) {
                c.localGet(0)
                        .refCast(ci.structTypeIdx)
                        .structGet(ci.structTypeIdx, ci.memberToStructField[i]);
                if (ci.memberKinds[i] != rk) {
                    org.babblelang.ir.hir.HirFlagSetMeta mfs = ci.hir.memberFlagSet(i);
                    if (mfs != null) {
                        linker.flagSets().emitBoxOnStackInFunc(c, fd, 1, mfs);
                    } else {
                        c.call(rt.boxFuncFor(ci.memberKinds[i]));
                    }
                }
            } else {
                c.localGet(0);
                rt.emitStringLit(c, member);
                c.call(ci.getMemberDef.funcIndex());
                unboxTo(c, rk, ci.hir.line());
            }
            castTo(c, refType);
            c.return_();
        }
        c.end();
        c.localGet(0);
        rt.emitStringLit(c, member);
        c.localGet(0)
                .structGet(ts.objectType, 0)
                .structGet(ts.vtableType, 9)
                .refAsNonNull()
                .callRef(ts.getMemFnSigType);
        unboxTo(c, rk, 0);
        castTo(c, refType);
        return fd.funcIndex();
    }

    /**
     * The heap type of the type an interface declares field {@code member} with, or -1 for {@code
     * $Any} ({@code BIP071-D13}): as for a parameter ({@code BIP071-D11}), a {@code string}, class,
     * enum, interface or array type.
     */
    private int getterRefType(WasmObjectSystem.IfaceInfo ii, String member) {
        return objects.nominalParamTypeIdx(ii.hir.fieldNominalDescriptors().get(member));
    }

    /** Casts the reference on the stack to {@code (ref null refType)}, unless it is -1. */
    private static void castTo(WasmCodeBuilder c, int refType) {
        if (refType >= 0) {
            c.refCastNull(refType);
        }
    }

    /**
     * The result kind of {@link #getter}: {@code kind} when it is a primitive kind and every class
     * that keeps the field in its struct keeps it as {@code kind}, and a boxed reference otherwise.
     */
    PrimitiveKind getterKind(WasmObjectSystem.IfaceInfo ii, String member, PrimitiveKind kind) {
        if (!kind.isPrimitive()) {
            return PrimitiveKind.NONE;
        }
        for (WasmObjectSystem.ClassInfo ci : implementers(ii)) {
            int i = ci.shape.memberIndex(member);
            if (isDirectField(ci, i)
                    && (ci.memberKinds[i] != kind || ci.hir.memberFlagSet(i) != null)) {
                return PrimitiveKind.NONE;
            }
        }
        return kind;
    }

    /** Member {@code i} of {@code ci} is a struct field that is defined once constructed. */
    private static boolean isDirectField(WasmObjectSystem.ClassInfo ci, int i) {
        return i >= 0
                && i < ci.memberToStructField.length
                && ci.memberToStructField[i] >= 0
                && !(ci.fieldMutable[i] && !ci.guaranteedDefinedAfterCtor[i]);
    }

    private void unboxTo(WasmCodeBuilder c, PrimitiveKind kind, int line) {
        if (kind.isPrimitive()) {
            c.i32Const(line).call(rt.unboxFuncFor(kind));
        }
    }

    /**
     * Builds {@code $ITable_I} thunk function adapting {@code (ref $Object)} -> {@code (ref
     * $Struct_C)} and invoking the implementation.
     */
    private int emitITableThunk(
            WasmObjectSystem.ClassInfo ci,
            WasmObjectSystem.IfaceInfo ii,
            WasmObjectSystem.ITableSlot slot) {
        if (slot.unboxedCompanion() != null) {
            return emitUnboxedITableThunk(ci, ii, slot);
        }
        // Find implementing method: either C's own method/overload or most-specific default method
        WasmProgramLinker.FuncInfo impl =
                findClassOrDefaultImpl(
                        ci, ii, slot.memberName(), slot.overloadAltIndex(), slot.sig());
        WasmModule.FuncDef thunk =
                mod.addFunction(
                        "thunk_C"
                                + ci.classId
                                + "_I"
                                + ii.ifaceIdx
                                + "_"
                                + WasmProgramLinker.sanitizeName(slot.slotKey()),
                        slot.wasmSigTypeIdx());
        mod.declareFuncRef(thunk.funcIndex());
        WasmCodeBuilder c = thunk.code();
        PrimitiveKind[] slotParams = slot.sig().parameterKinds();
        if (impl == null) {
            // Check field-holding-function implementation (e.g. `def run = func`)
            int mIdx = shapeIndexOf(ci.shape, slot.memberName());
            if (mIdx >= 0 && ci.memberToStructField[mIdx] >= 0) {
                int fi = ci.memberToStructField[mIdx];
                int paramCount = 1 + slotParams.length + (slot.hasOptMask() ? 1 : 0);
                int rawLocal = thunk.addLocal("fldRaw", ts.anyRef(), paramCount);
                int fnLocal =
                        thunk.addLocal("fldFn", WasmValType.refNull(ts.fnBaseType), paramCount);
                c.localGet(0)
                        .refCast(ci.structTypeIdx)
                        .structGet(ci.structTypeIdx, fi)
                        .localTee(rawLocal)
                        .globalGet(rt.gUndefined)
                        .refEq()
                        .if_();
                rt.emitStringLit(c, "Member used before definition: " + slot.memberName());
                c.i32Const(ci.hir.line()).call(rt.fnThrowMsg).unreachable().end();
                c.localGet(rawLocal).refCast(ts.fnBaseType).localTee(fnLocal).refAsNonNull();
                int slotOptBit = 0;
                for (int p = 0; p < slotParams.length; p++) {
                    boolean slotOpt = slot.hasOptMask() && slot.sig().isOptional(p);
                    if (slotOpt) {
                        emitTestSlotOptBit(c, slot.sig(), 1 + slotParams.length, slotOptBit);
                        c.if_(ts.anyRef()).globalGet(rt.gMissing).else_().localGet(1 + p);
                        emitConvertValue(
                                c,
                                thunk,
                                slot,
                                slotParams[p],
                                PrimitiveKind.NONE,
                                flagSet(null, slot.sig().flagSet(p)),
                                ci.hir.line());
                        c.end();
                        slotOptBit++;
                    } else {
                        c.localGet(1 + p);
                        emitConvertValue(
                                c,
                                thunk,
                                slot,
                                slotParams[p],
                                PrimitiveKind.NONE,
                                flagSet(null, slot.sig().flagSet(p)),
                                ci.hir.line());
                    }
                }
                c.arrayNewFixed(ts.anyArrType, slotParams.length)
                        .refNull(ts.anyArrType)
                        .localGet(fnLocal)
                        .refAsNonNull()
                        .structGet(ts.fnBaseType, 0)
                        .callRef(ts.genericCallSigType);
                emitConvertValue(
                        c,
                        thunk,
                        slot,
                        PrimitiveKind.NONE,
                        slot.sig().returnKind(),
                        flagSet(null, slot.sig().returnFlagSet()),
                        ci.hir.line());
                return thunk.funcIndex();
            }
            rt.emitStringLit(
                    c,
                    "Unimplemented interface method: "
                            + ii.hir.shape().name()
                            + "."
                            + slot.memberName());
            c.i32Const(ci.hir.line()).call(rt.fnThrowMsg).unreachable();
            return thunk.funcIndex();
        }

        // Receiver: class method expects (ref $Struct_C); interface default expects (ref $Object)
        if (impl.hir.ownerClassId() >= 0) {
            c.localGet(0).refCast(ci.structTypeIdx);
        } else {
            c.localGet(0);
        }
        int implRest = impl.hir.effectiveRestIndex();
        int slotRest = slot.sig().restIndex();
        if (implRest >= 0 && slotRest < 0) {
            int restLocal =
                    thunk.addLocal(
                            "restL",
                            WasmValType.ref(ts.listType),
                            1 + slotParams.length + (slot.hasOptMask() ? 1 : 0));
            int slotOptBit = 0;
            for (int p = 0; p < impl.hir.params().size(); p++) {
                HirParam hp = impl.hir.params().get(p);
                PrimitiveKind implPk = hp.kind();
                boolean slotOpt =
                        p < slotParams.length && slot.hasOptMask() && slot.sig().isOptional(p);
                if (p == implRest) {
                    c.i32Const(Math.max(4, slotParams.length - implRest))
                            .call(linker.collections().fnListNew)
                            .localTee(restLocal);
                    for (int k = implRest; k < slotParams.length; k++) {
                        c.localGet(restLocal).localGet(1 + k);
                        emitConvertValue(
                                c,
                                thunk,
                                slot,
                                slotParams[k],
                                PrimitiveKind.NONE,
                                flagSet(null, slot.sig().flagSet(k)),
                                ci.hir.line());
                        c.call(linker.collections().fnListAdd).drop();
                    }
                } else if (p < slotParams.length) {
                    boolean boxedOpt = impl.hasBoxedMissingOptParams && hp.defaultValue() != null;
                    if (boxedOpt && slotOpt) {
                        emitTestSlotOptBit(c, slot.sig(), 1 + slotParams.length, slotOptBit);
                        c.if_(ts.anyRef()).globalGet(rt.gMissing).else_().localGet(1 + p);
                        emitConvertValue(
                                c,
                                thunk,
                                slot,
                                slotParams[p],
                                PrimitiveKind.NONE,
                                flagSet(null, slot.sig().flagSet(p)),
                                ci.hir.line());
                        c.end();
                    } else {
                        c.localGet(1 + p);
                        emitConvertValue(
                                c,
                                thunk,
                                slot,
                                slotParams[p],
                                boxedOpt ? PrimitiveKind.NONE : implPk,
                                flagSet(hp.flagSet(), slot.sig().flagSet(p)),
                                ci.hir.line());
                        if (!boxedOpt) {
                            impl.castArg(c, p);
                        }
                    }
                } else if (impl.hasBoxedMissingOptParams && hp.defaultValue() != null) {
                    c.globalGet(rt.gMissing);
                } else {
                    ts.emitDefaultValue(c, ts.valTypeFor(implPk));
                    impl.castArg(c, p);
                }
                if (slotOpt) slotOptBit++;
            }
        } else {
            int slotOptBit = 0;
            for (int p = 0; p < impl.hir.params().size(); p++) {
                HirParam hp = impl.hir.params().get(p);
                PrimitiveKind implPk = hp.kind();
                boolean slotOpt =
                        p < slotParams.length && slot.hasOptMask() && slot.sig().isOptional(p);
                if (p < slotParams.length) {
                    boolean boxedOpt = impl.hasBoxedMissingOptParams && hp.defaultValue() != null;
                    if (boxedOpt && slotOpt) {
                        emitTestSlotOptBit(c, slot.sig(), 1 + slotParams.length, slotOptBit);
                        c.if_(ts.anyRef()).globalGet(rt.gMissing).else_().localGet(1 + p);
                        emitConvertValue(
                                c,
                                thunk,
                                slot,
                                slotParams[p],
                                PrimitiveKind.NONE,
                                flagSet(null, slot.sig().flagSet(p)),
                                ci.hir.line());
                        c.end();
                    } else {
                        c.localGet(1 + p);
                        emitConvertValue(
                                c,
                                thunk,
                                slot,
                                slotParams[p],
                                boxedOpt ? PrimitiveKind.NONE : implPk,
                                flagSet(hp.flagSet(), slot.sig().flagSet(p)),
                                ci.hir.line());
                        if (!boxedOpt) {
                            impl.castArg(c, p);
                        }
                    }
                } else if (impl.hasBoxedMissingOptParams && hp.defaultValue() != null) {
                    c.globalGet(rt.gMissing);
                } else {
                    ts.emitDefaultValue(c, ts.valTypeFor(implPk));
                    impl.castArg(c, p);
                }
                if (slotOpt) slotOptBit++;
            }
        }
        if (impl.hasOptMaskParam) {
            int implParamCount = impl.hir.params().size();
            int extraMask = 0;
            int optBit = 0;
            for (int p = 0; p < implParamCount; p++) {
                if (impl.hir.params().get(p).defaultValue() != null) {
                    if (p >= slotParams.length) {
                        extraMask |= (1 << optBit);
                    }
                    optBit++;
                }
            }
            if (slot.hasOptMask()) {
                int outMask = thunk.addLocal("outMask", WasmValType.I32, 1 + slotParams.length + 1);
                c.i32Const(extraMask).localSet(outMask);
                int slotOptBit = 0;
                int implOptBit = 0;
                for (int p = 0; p < slotParams.length && p < implParamCount; p++) {
                    boolean slotOpt = slot.sig().isOptional(p);
                    boolean implOpt = impl.hir.params().get(p).defaultValue() != null;
                    if (slotOpt && implOpt) {
                        emitTestSlotOptBit(c, slot.sig(), 1 + slotParams.length, slotOptBit);
                        c.if_()
                                .localGet(outMask)
                                .i32Const(1 << implOptBit)
                                .op(WasmInstr.SimpleOp.I32_OR)
                                .localSet(outMask)
                                .end();
                    }
                    if (slotOpt) slotOptBit++;
                    if (implOpt) implOptBit++;
                }
                c.localGet(outMask);
            } else {
                c.i32Const(extraMask);
            }
        }
        c.call(impl.directFuncIdx);
        emitConvertValue(
                c,
                thunk,
                slot,
                impl.hir.returnKind(),
                slot.sig().returnKind(),
                flagSet(impl.hir.returnFlagSet(), slot.sig().returnFlagSet()),
                ci.hir.line());
        return thunk.funcIndex();
    }

    private int emitUnboxedITableThunk(
            WasmObjectSystem.ClassInfo ci,
            WasmObjectSystem.IfaceInfo ii,
            WasmObjectSystem.ITableSlot slot) {
        WasmModule.FuncDef thunk =
                mod.addFunction(
                        "thunk_C"
                                + ci.classId
                                + "_I"
                                + ii.ifaceIdx
                                + "_"
                                + WasmProgramLinker.sanitizeName(slot.slotKey()),
                        slot.wasmSigTypeIdx());
        mod.declareFuncRef(thunk.funcIndex());
        WasmCodeBuilder c = thunk.code();
        PrimitiveKind[] slotParams = slot.sig().parameterKinds();

        Integer unbId = ci.hir.unboxedMethodFunctionIds().get(slot.memberName());
        WasmProgramLinker.FuncInfo ufi = unbId != null ? ci.modInfo.functions.get(unbId) : null;
        if (ufi != null
                && ufi.hir.params().size() == slotParams.length
                && !ufi.hasOptMaskParam
                && !ufi.hasBoxedMissingOptParams
                && ufi.hir.effectiveRestIndex() < 0
                && !ci.hir.overloadMethodFunctionIds().containsKey(slot.memberName())) {
            c.localGet(0).refCast(ci.structTypeIdx);
            for (int p = 0; p < slotParams.length; p++) {
                c.localGet(1 + p);
                emitConvertValue(
                        c,
                        thunk,
                        slot,
                        slotParams[p],
                        ufi.hir.params().get(p).kind(),
                        flagSet(ufi.hir.params().get(p).flagSet(), slot.sig().flagSet(p)),
                        ci.hir.line());
                ufi.castArg(c, p);
            }
            c.call(ufi.directFuncIdx);
            emitConvertValue(
                    c,
                    thunk,
                    slot,
                    ufi.hir.returnKind(),
                    slot.sig().returnKind(),
                    flagSet(ufi.hir.returnFlagSet(), slot.sig().returnFlagSet()),
                    ci.hir.line());
            return thunk.funcIndex();
        }

        WasmObjectSystem.ITableSlot boxedSlot = ii.slotByName.get(slot.memberName());
        LoweringTargets.UnboxParamLayout[] layouts = slot.unboxedCompanion().paramLayouts();
        PrimitiveKind[] boxedParamKinds = boxedSlot.sig().parameterKinds();
        c.localGet(0);
        int flatIdx = 0;
        for (int i = 0; i < layouts.length; i++) {
            LoweringTargets.UnboxParamLayout up = layouts[i];
            if (up == null) {
                c.localGet(1 + flatIdx);
                emitConvertValue(
                        c,
                        thunk,
                        slot,
                        slotParams[flatIdx],
                        boxedParamKinds[i],
                        flagSet(null, boxedSlot.sig().flagSet(i)),
                        ci.hir.line());
                flatIdx++;
            } else {
                WasmObjectSystem.ClassInfo rci = objects.classByTypeId(up.recordTypeId());
                WasmConstructorEmitter.CtorInfo rctor = rci.ctors.get(0);
                if (rci.perEvalVTable()) {
                    c.globalGet(rci.vtableGlobalIdx).refAsNonNull();
                }
                for (int f = 0; f < up.fieldCount(); f++) {
                    c.localGet(1 + flatIdx);
                    emitConvertValue(
                            c,
                            thunk,
                            slot,
                            slotParams[flatIdx],
                            rctor.params.get(f).kind(),
                            rctor.params.get(f).flagSet(),
                            ci.hir.line());
                    flatIdx++;
                }
                if (rci.ctorHasOptMask) {
                    c.i32Const(0);
                }
                c.call(rci.directCtorIdx);
                emitConvertValue(
                        c,
                        thunk,
                        slot,
                        PrimitiveKind.NONE,
                        boxedParamKinds[i],
                        null,
                        ci.hir.line());
            }
        }
        if (boxedSlot.hasOptMask()) {
            if (boxedSlot.sig().isLongOptionalMask()) {
                c.i64Const(0L);
            } else {
                c.i32Const(0);
            }
        }
        // The thunk belongs to class ci, whose struct is final, so the boxed slot of the
        // receiver's itable holds ci's own entry: call it directly (BIP071-D3).
        int boxedEntry = itableEntry(ci, ii, boxedSlot);
        if (boxedSlot.sig().returnKind() == slot.sig().returnKind()) {
            c.returnCall(boxedEntry);
        } else {
            c.call(boxedEntry);
            emitConvertValue(
                    c,
                    thunk,
                    slot,
                    boxedSlot.sig().returnKind(),
                    slot.sig().returnKind(),
                    flagSet(null, slot.sig().returnFlagSet()),
                    ci.hir.line());
        }
        return thunk.funcIndex();
    }

    /**
     * Converts the value on the stack of {@code thunk}. The raw bits of a {@code flagset of E}
     * ({@code BIP082}) box to a {@code $BoxFlagSet}: {@code flagSet} is null for other values.
     */
    private void emitConvertValue(
            WasmCodeBuilder c,
            WasmModule.FuncDef thunk,
            WasmObjectSystem.ITableSlot slot,
            PrimitiveKind from,
            PrimitiveKind to,
            HirFlagSetMeta flagSet,
            int line) {
        if (from == to) return;
        if (flagSet != null && to == PrimitiveKind.NONE) {
            int paramCount = 1 + slot.sig().parameterKinds().length + (slot.hasOptMask() ? 1 : 0);
            linker.flagSets().emitBoxOnStackInFunc(c, thunk, paramCount, flagSet);
        } else if (flagSet != null && from == PrimitiveKind.NONE) {
            linker.flagSets().emitUnboxOnStack(c, flagSet, line);
        } else if (to == PrimitiveKind.NONE) {
            c.call(rt.boxFuncFor(from));
        } else if (from == PrimitiveKind.NONE) {
            c.i32Const(line).call(rt.unboxFuncFor(to));
        } else if (!WasmFuncEmitter.emitPrimitiveWidening(c, from, to)) {
            c.call(rt.boxFuncFor(from)).i32Const(line).call(rt.unboxFuncFor(to));
        }
    }

    /** The first flagset that is not null: the kinds of either side may be the unboxed one. */
    private static HirFlagSetMeta flagSet(HirFlagSetMeta impl, Type.FlagSet declared) {
        return impl != null ? impl : HirFlagSetMeta.from(declared, -1);
    }

    WasmProgramLinker.FuncInfo findClassOrDefaultImpl(
            WasmObjectSystem.ClassInfo ci,
            WasmObjectSystem.IfaceInfo ii,
            String memberName,
            int overloadAltIndex,
            LoweringTargets.FunctionSignature targetSig) {
        // 1. Class's own single method
        List<Integer> clsOvIds = ci.hir.overloadMethodFunctionIds().get(memberName);
        if (overloadAltIndex < 0) {
            Integer mId = ci.hir.methodFunctionIds().get(memberName);
            if (mId != null) {
                return ci.modInfo.functions.get(mId);
            }
        } else if (clsOvIds == null || clsOvIds.isEmpty()) {
            // A class implementing an overloaded interface method with a single non-overloaded
            // method (e.g., mutable user list defining 2-arg `add(i, v)` and inheriting 1-arg
            // `add(v)` default from OpenList).
            Integer mId = ci.hir.methodFunctionIds().get(memberName);
            if (mId != null && targetSig != null) {
                WasmProgramLinker.FuncInfo single = ci.modInfo.functions.get(mId);
                if (single != null && matchesSingleMethodToSlot(single, targetSig)) {
                    return single;
                }
            }
        }
        // 2. Class's own overloaded method (using front-end resolved babbleBridgeOverloads index
        // first so reordered or same-erasure overload arms dispatch identically to JVM ClassGen)
        if (clsOvIds != null && !clsOvIds.isEmpty()) {
            LoweringTargets.TypeHierarchyInfo ciThi =
                    ci.hir.typeId() != null
                            ? ci.modInfo.input.hir().typeHierarchy(ci.hir.typeId())
                            : null;
            Integer resolvedAlt =
                    overloadAltIndex >= 0 && ciThi != null && ciThi.babbleBridgeOverloads() != null
                            ? ciThi.babbleBridgeOverloads().get(memberName + "$" + overloadAltIndex)
                            : null;
            int effectiveAlt = resolvedAlt != null ? resolvedAlt : overloadAltIndex;
            WasmProgramLinker.FuncInfo matched =
                    matchOverloadCandidate(ci.modInfo, clsOvIds, effectiveAlt, targetSig);
            if (matched != null) return matched;
        }
        // 2b. Class's own field-holding-function shadows inherited interface default methods
        if (overloadAltIndex < 0) {
            int ownIdx = shapeIndexOf(ci.shape, memberName);
            if (ownIdx >= 0 && ci.memberToStructField[ownIdx] >= 0) {
                return null;
            }
        }
        // 3. Most-specific inherited interface default method (sub-interface overrides
        // super-interface!)
        List<WasmObjectSystem.IfaceInfo> cands = new ArrayList<>();
        for (WasmObjectSystem.IfaceInfo imp : ci.implementedIfaces) {
            if (!ifaceProvidesDefault(imp, memberName, overloadAltIndex)) continue;
            if (ii == null
                    || imp == ii
                    || (ii.hir.typeId() != null
                            && imp.allSuperIfaceIds.contains(ii.hir.typeId()))) {
                cands.add(imp);
            }
        }
        if (cands.isEmpty()) {
            for (WasmObjectSystem.IfaceInfo imp : ci.implementedIfaces) {
                if (ifaceProvidesDefault(imp, memberName, overloadAltIndex)) {
                    cands.add(imp);
                }
            }
        }
        WasmObjectSystem.IfaceInfo winner = pickMostSpecificIface(cands);
        if (winner != null) {
            if (overloadAltIndex < 0) {
                Integer dId = winner.hir.defaultFunctionIds().get(memberName);
                if (dId != null) {
                    return winner.modInfo.functions.get(dId);
                }
            }
            List<Integer> defOvIds = winner.hir.defaultOverloadFunctionIds().get(memberName);
            if (defOvIds != null && !defOvIds.isEmpty()) {
                WasmProgramLinker.FuncInfo matched =
                        matchOverloadCandidate(
                                winner.modInfo, defOvIds, overloadAltIndex, targetSig);
                if (matched != null) return matched;
            }
        }
        return null;
    }

    private static boolean matchesSingleMethodToSlot(
            WasmProgramLinker.FuncInfo fi, LoweringTargets.FunctionSignature targetSig) {
        int slotArity = targetSig.parameterKinds().length;
        int req = fi.hir.requiredParams();
        int max = fi.hir.effectiveRestIndex() >= 0 ? Integer.MAX_VALUE : fi.hir.params().size();
        if (slotArity < req || slotArity > max) {
            return false;
        }
        if (fi.hir.params().size() == slotArity && fi.hir.effectiveRestIndex() < 0) {
            for (int i = 0; i < slotArity; i++) {
                PrimitiveKind implK = fi.hir.params().get(i).kind();
                PrimitiveKind slotK = targetSig.parameterKinds()[i];
                if (implK.isPrimitive() && slotK.isPrimitive() && implK != slotK) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean ifaceProvidesDefault(
            WasmObjectSystem.IfaceInfo imp, String memberName, int overloadAltIndex) {
        if (overloadAltIndex < 0 && imp.hir.defaultFunctionIds().containsKey(memberName)) {
            return true;
        }
        List<Integer> ovIds = imp.hir.defaultOverloadFunctionIds().get(memberName);
        return ovIds != null && !ovIds.isEmpty();
    }

    private static WasmObjectSystem.IfaceInfo pickMostSpecificIface(
            List<WasmObjectSystem.IfaceInfo> cands) {
        if (cands.isEmpty()) return null;
        if (cands.size() == 1) return cands.get(0);
        for (WasmObjectSystem.IfaceInfo cand : cands) {
            String candId = cand.hir.typeId();
            boolean overridden = false;
            if (candId != null) {
                for (WasmObjectSystem.IfaceInfo other : cands) {
                    if (other != cand && other.allSuperIfaceIds.contains(candId)) {
                        overridden = true;
                        break;
                    }
                }
            }
            if (!overridden) return cand;
        }
        return cands.get(0);
    }

    private static WasmProgramLinker.FuncInfo matchOverloadCandidate(
            WasmProgramLinker.ModuleLinkInfo modInfo,
            List<Integer> fnIds,
            int overloadAltIndex,
            LoweringTargets.FunctionSignature targetSig) {
        if (overloadAltIndex >= 0 && overloadAltIndex < fnIds.size()) {
            int id = fnIds.get(overloadAltIndex);
            if (id >= 0) {
                WasmProgramLinker.FuncInfo fi = modInfo.functions.get(id);
                if (fi != null) return fi;
            }
        }
        if (targetSig != null) {
            PrimitiveKind[] tParams = targetSig.parameterKinds();
            // Exact param count & primitive kind match first
            for (int id : fnIds) {
                if (id < 0) continue;
                WasmProgramLinker.FuncInfo fi = modInfo.functions.get(id);
                if (fi == null || fi.hir.params().size() != tParams.length) continue;
                boolean exact = true;
                for (int i = 0; i < tParams.length; i++) {
                    if (fi.hir.params().get(i).kind() != tParams[i]) {
                        exact = false;
                        break;
                    }
                }
                if (exact) return fi;
            }
            // Compatible arity (with optional/rest params)
            for (int id : fnIds) {
                if (id < 0) continue;
                WasmProgramLinker.FuncInfo fi = modInfo.functions.get(id);
                if (fi == null) continue;
                if (matchesSingleMethodToSlot(fi, targetSig)) {
                    return fi;
                }
            }
        }
        for (int id : fnIds) {
            if (id >= 0) {
                WasmProgramLinker.FuncInfo fi = modInfo.functions.get(id);
                if (fi != null) return fi;
            }
        }
        return null;
    }

    private static int shapeIndexOf(ClassShape shape, String name) {
        for (int i = 0; i < shape.memberCount(); i++) {
            if (shape.member(i).equals(name)) {
                return i;
            }
        }
        return -1;
    }
}
