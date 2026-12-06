package org.babblelang.backend.wasm;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.common.ClassShape;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirInterface;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirPattern;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.runtime.wasm.WasmRuntimeGen;
import org.babblelang.runtime.wasm.WasmRuntimeOpsGen;

/**
 * Closed-world WebAssembly 3.0 object model for Babble {@code class}, strictly immutable {@code
 * record} ({@code BIP025-D11}), {@code object} singletons, {@code interface}s, {@code
 * i64}/word-array interface bitsets ({@code is I} and single-mask {@code BIP022} {@code is (A &
 * B)}), typed closed-world {@code $ITable_I} structs, and single-implementer devirtualization
 * ({@code BIP025-I2}, {@code BIP025-D7}).
 */
public final class WasmObjectSystem {
    private final Map<HirClass, Integer> pendingMdefFields = new java.util.IdentityHashMap<>();

    public record ITableSlot(
            int slotIdx,
            String slotKey,
            String memberName,
            int overloadAltIndex,
            LoweringTargets.FunctionSignature sig,
            int wasmSigTypeIdx,
            boolean hasOptMask) {}

    public static final class IfaceInfo {
        public final int ifaceIdx;
        public final WasmProgramLinker.ModuleLinkInfo modInfo;
        public final HirInterface hir;
        public final List<ITableSlot> slots = new ArrayList<>();
        public final Map<String, ITableSlot> slotByName = new LinkedHashMap<>();
        public final List<ClassInfo> implementers = new ArrayList<>();
        public final Set<String> allSuperIfaceIds = new LinkedHashSet<>();
        public final Map<String, WasmProgramLinker.FuncInfo> immutableStaticMethods =
                new LinkedHashMap<>();
        public final List<HirVar> capturedVars = new ArrayList<>();
        public int capStructTypeIdx = -1;
        public int capSlotIdx = -1;
        public int latestCapEnvGlobalIdx = -1;
        public int itableStructType = -1;
        public int ifaceValGlobalIdx = -1;
        public int staticInitDoneGlobalIdx = -1;

        /** Evaluated more than once: each evaluation is a new interface value (BIP032). */
        public boolean perEval;

        IfaceInfo(int ifaceIdx, WasmProgramLinker.ModuleLinkInfo modInfo, HirInterface hir) {
            this.ifaceIdx = ifaceIdx;
            this.modInfo = modInfo;
            this.hir = hir;
        }

        public boolean hasCaptures() {
            return !capturedVars.isEmpty();
        }
    }

    public static final class ClassInfo {
        public final int classId;
        public final WasmProgramLinker.ModuleLinkInfo modInfo;
        public final HirClass hir;
        public final ClassShape shape;
        public final int structTypeIdx;
        public final int[] memberToStructField; // -1 if method
        public final PrimitiveKind[] memberKinds;
        public final boolean[] fieldMutable;
        public final boolean[] guaranteedDefinedAfterCtor;
        public final int defMaskFieldIdx; // -1 if none

        // Evaluated more than once: each evaluation is a new class value with its own
        // vtable/identity.
        public boolean perEval;

        public boolean perEvalVTable() {
            return hasCapturingIfaces || perEval;
        }

        // $mdef: how many method defs the constructor has run (-1 if none, BIP032).
        public int mdefFieldIdx = -1;
        // Member index to 1-based method def order, for $mdef checks.
        public Map<Integer, Integer> methodTdzOrdinals = Map.of();

        public final int captureBaseFieldIdx;
        public final int hiddenCellBaseFieldIdx;
        public final List<HirVar> hiddenCells;
        public final Map<Integer, Integer> valueHiddenVarToField = new LinkedHashMap<>();
        public final boolean hasCaptures;
        public final boolean hasCapturingIfaces;
        public final boolean localStagedCtor;
        public final long ifaceBits;
        public final long[] ifaceWords; // null if <= 64 interfaces
        public final Set<IfaceInfo> implementedIfaces = new LinkedHashSet<>();

        public int vtableGlobalIdx;
        public int classValGlobalIdx;
        public int classValStructType;
        public int staticInitDoneGlobalIdx = -1;

        public final List<WasmConstructorEmitter.CtorInfo> ctors = new ArrayList<>();
        public WasmModule.FuncDef directCtorDef;
        public int directCtorIdx;
        public WasmModule.FuncDef genericCtorDef;
        public int genericCtorIdx;
        public boolean ctorHasOptMask;

        public WasmModule.FuncDef equalsDef;
        public WasmModule.FuncDef sameDef;
        public WasmModule.FuncDef hashDef;
        public WasmModule.FuncDef toStringDef;
        public WasmModule.FuncDef getMemberDef;
        public WasmModule.FuncDef setMemberDef;
        public WasmModule.FuncDef opDef;
        public int[] staticFieldGlobals = new int[0];
        public final Map<String, WasmProgramLinker.FuncInfo> immutableStaticMethods =
                new LinkedHashMap<>();
        public final Set<String> immutableStaticFields = new LinkedHashSet<>();
        public final Map<String, Object> immutableStaticConsts = new LinkedHashMap<>();

        public final Map<String, Integer> boundMethodGenericFns = new LinkedHashMap<>();

        ClassInfo(
                int classId,
                WasmProgramLinker.ModuleLinkInfo modInfo,
                HirClass hir,
                int structTypeIdx,
                int[] memberToStructField,
                PrimitiveKind[] memberKinds,
                boolean[] fieldMutable,
                boolean[] guaranteedDefinedAfterCtor,
                int defMaskFieldIdx,
                int captureBaseFieldIdx,
                int hiddenCellBaseFieldIdx,
                List<HirVar> hiddenCells,
                boolean hasCapturingIfaces,
                boolean localStagedCtor,
                long ifaceBits,
                long[] ifaceWords) {
            this.classId = classId;
            this.modInfo = modInfo;
            this.hir = hir;
            this.shape = hir.shape();
            this.structTypeIdx = structTypeIdx;
            this.memberToStructField = memberToStructField;
            this.memberKinds = memberKinds;
            this.fieldMutable = fieldMutable;
            this.guaranteedDefinedAfterCtor = guaranteedDefinedAfterCtor;
            this.defMaskFieldIdx = defMaskFieldIdx;
            this.captureBaseFieldIdx = captureBaseFieldIdx;
            this.hiddenCellBaseFieldIdx = hiddenCellBaseFieldIdx;
            this.hiddenCells = List.copyOf(hiddenCells);
            for (int i = 0; i < this.hiddenCells.size(); i++) {
                HirVar hv = this.hiddenCells.get(i);
                if (WasmProgramLinker.isValueCapture(hv)) {
                    this.valueHiddenVarToField.put(hv.id(), hiddenCellBaseFieldIdx + i);
                }
            }
            this.hasCaptures = !hir.capturedVars().isEmpty();
            this.hasCapturingIfaces = hasCapturingIfaces;
            this.localStagedCtor = localStagedCtor;
            this.ifaceBits = ifaceBits;
            this.ifaceWords = ifaceWords;
        }
    }

    private final WasmProgramLinker linker;
    private final WasmModule mod;
    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;
    private final WasmRuntimeOpsGen ops;

    private final List<IfaceInfo> allIfaces = new ArrayList<>();
    private final Map<String, IfaceInfo> ifacesByTypeId = new LinkedHashMap<>();
    private final Map<String, IfaceInfo> ifacesByJvmName = new LinkedHashMap<>();
    private final Map<Long, IfaceInfo> ifacesByLocal = new LinkedHashMap<>();
    private int capturingIfaceCount = 0;

    private final List<ClassInfo> allClasses = new ArrayList<>();
    private final Map<String, ClassInfo> classesByTypeId = new LinkedHashMap<>();
    private final Map<String, ClassInfo> classesByJvmName = new LinkedHashMap<>();
    private final Map<Long, ClassInfo> classesByLocal = new LinkedHashMap<>();

    public final int gClassVals;
    private final WasmModule.FuncDef fnInitObjectsDef;
    public final int fnInitObjects;

    public WasmObjectSystem(WasmProgramLinker linker) {
        this.linker = linker;
        this.mod = linker.module();
        this.ts = linker.types();
        this.rt = linker.runtime();
        this.ops = linker.ops();
        this.gClassVals =
                mod.addGlobal(
                        "G_CLASS_VALS",
                        WasmValType.refNull(ts.anyArrType),
                        true,
                        ts.defaultConstExpr(WasmValType.refNull(ts.anyArrType)));
        this.fnInitObjectsDef =
                mod.addFunction("init_objects", ts.internFuncType(List.of(), List.of()));
        this.fnInitObjects = fnInitObjectsDef.funcIndex();
    }

    public int capturingIfaceCount() {
        return capturingIfaceCount;
    }

    public static long localKey(int modIdx, int id) {
        return (((long) modIdx) << 32) | (id & 0xFFFF_FFFFL);
    }

    public ClassInfo classByLocal(int modIdx, int classId) {
        return classesByLocal.get(localKey(modIdx, classId));
    }

    public ClassInfo classByTypeId(String typeId) {
        return typeId != null ? classesByTypeId.get(typeId) : null;
    }

    public ClassInfo classByJvmName(String jvmName) {
        return jvmName != null ? classesByJvmName.get(jvmName) : null;
    }

    public ClassInfo resolveClass(int modIdx, int classId, String typeId, String jvmName) {
        if (classId >= 0) {
            ClassInfo ci = classByLocal(modIdx, classId);
            if (ci != null) return ci;
        }
        if (typeId != null) {
            ClassInfo ci = classByTypeId(typeId);
            if (ci != null) return ci;
        }
        return classByJvmName(jvmName);
    }

    public IfaceInfo ifaceByLocal(int modIdx, int ifaceId) {
        return ifacesByLocal.get(localKey(modIdx, ifaceId));
    }

    public IfaceInfo ifaceByTypeId(String typeId) {
        return typeId != null ? ifacesByTypeId.get(typeId) : null;
    }

    public IfaceInfo ifaceByJvmName(String jvmName) {
        return jvmName != null ? ifacesByJvmName.get(jvmName) : null;
    }

    public List<ClassInfo> allClasses() {
        return allClasses;
    }

    public List<IfaceInfo> allIfaces() {
        return allIfaces;
    }

    // ---------------------------------------------------------------- Phase 1: Declare all
    // interfaces & classes

    public void declareAll(List<WasmProgramLinker.ModuleLinkInfo> modules) {
        // Step 1: Assign dense ifaceIdx to every HirInterface across all modules
        for (WasmProgramLinker.ModuleLinkInfo m : modules) {
            for (HirInterface hi : m.input.hir().interfaces().values()) {
                int idx = allIfaces.size();
                IfaceInfo ii = new IfaceInfo(idx, m, hi);
                ii.perEval = !WasmConstructorEmitter.evaluatedOnce(m).contains(hi.id());
                allIfaces.add(ii);
                if (hi.typeId() != null) ifacesByTypeId.put(hi.typeId(), ii);
                if (hi.jvmName() != null) ifacesByJvmName.put(hi.jvmName(), ii);
                ifacesByLocal.put(localKey(m.index, hi.id()), ii);
            }
        }

        // Step 2: Build $ITable_I structs, super-interface sets, and capture structs for each
        // interface
        for (IfaceInfo ii : allIfaces) {
            LoweringTargets.TypeHierarchyInfo thi = findHierarchy(modules, ii.hir.typeId());
            if (thi != null && thi.allBabbleInterfaceIds() != null) {
                ii.allSuperIfaceIds.addAll(thi.allBabbleInterfaceIds());
            }
            List<WasmTypeDef.Field> itableFields = new ArrayList<>();
            if (thi != null && thi.interfaceMembers() != null) {
                for (Map.Entry<String, LoweringTargets.MemberSpec> e :
                        thi.interfaceMembers().entrySet()) {
                    LoweringTargets.MemberSpec ms = e.getValue();
                    if (ms.callable() && ms.declaredSignature() != null) {
                        LoweringTargets.FunctionSignature sig = ms.declaredSignature();
                        int slotIdx = ii.slots.size();
                        int wasmSig = itableMethodSig(sig);
                        ITableSlot slot =
                                new ITableSlot(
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
                    } else if (ms.isOverloaded()) {
                        List<LoweringTargets.FunctionSignature> sigs = ms.overloadSignatures();
                        for (int k = 0; k < sigs.size(); k++) {
                            String slotKey = e.getKey() + "$" + k;
                            LoweringTargets.FunctionSignature sig = sigs.get(k);
                            int slotIdx = ii.slots.size();
                            int wasmSig = itableMethodSig(sig);
                            ITableSlot slot =
                                    new ITableSlot(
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
            // Collect captured variables across all default methods of this interface
            Set<Integer> seenCapIds = new LinkedHashSet<>();
            for (int fnId : ii.hir.defaultFunctionIds().values()) {
                HirFunction dfn = ii.modInfo.input.hir().functions().get(fnId);
                if (dfn != null) {
                    for (HirVar cv : dfn.capturedVars()) {
                        if (seenCapIds.add(cv.id())) ii.capturedVars.add(cv);
                    }
                }
            }
            for (List<Integer> fnIds : ii.hir.defaultOverloadFunctionIds().values()) {
                for (int fnId : fnIds) {
                    HirFunction dfn = ii.modInfo.input.hir().functions().get(fnId);
                    if (dfn != null) {
                        for (HirVar cv : dfn.capturedVars()) {
                            if (seenCapIds.add(cv.id())) ii.capturedVars.add(cv);
                        }
                    }
                }
            }
            if (!ii.capturedVars.isEmpty()) {
                ii.capSlotIdx = capturingIfaceCount++;
                List<WasmTypeDef.Field> capFields = new ArrayList<>();
                for (int ci = 0; ci < ii.capturedVars.size(); ci++) {
                    HirVar cv = ii.capturedVars.get(ci);
                    WasmValType capType =
                            WasmProgramLinker.isValueCapture(cv)
                                    ? ts.valTypeFor(cv.primitiveKind())
                                    : WasmValType.ref(ts.cellTypeFor(cv.primitiveKind()));
                    capFields.add(WasmTypeSystem.field("$icap" + ci, capType, false));
                }
                ii.capStructTypeIdx =
                        mod.addStructType("IfaceCap_" + ii.ifaceIdx, true, ts.anyType, capFields);
                ii.latestCapEnvGlobalIdx =
                        mod.addGlobal(
                                "G_IFACE_CAP_" + ii.ifaceIdx,
                                WasmValType.refNull(ii.capStructTypeIdx),
                                true,
                                ts.defaultConstExpr(WasmValType.refNull(ii.capStructTypeIdx)));
            }

            ii.itableStructType =
                    mod.addStructType(
                            "ITable_"
                                    + ii.ifaceIdx
                                    + "_"
                                    + WasmProgramLinker.sanitizeName(ii.hir.shape().name()),
                            true,
                            ts.itableBaseType,
                            itableFields);
            ii.ifaceValGlobalIdx =
                    mod.addGlobal(
                            "G_IFACE_" + ii.ifaceIdx,
                            WasmValType.refNull(ts.ifaceValType),
                            true,
                            ts.defaultConstExpr(WasmValType.refNull(ts.ifaceValType)));
            ii.staticInitDoneGlobalIdx =
                    mod.addGlobal(
                            "G_IFACE_INIT_" + ii.ifaceIdx,
                            WasmValType.I32,
                            true,
                            List.of(new WasmInstr.I32Const(0)));
        }

        // Step 3: Declare every HirClass struct inside ONE WasmGC rec group so classes with
        // identical field layouts (e.g. Circle(r: double) vs Square(s: double), or empty error
        // classes)
        // remain 100% nominally distinct under WasmGC iso-recursive type canonicalization!
        List<WasmTypeDef.SubType> classRecGroup = new ArrayList<>();
        record PendingClass(
                WasmProgramLinker.ModuleLinkInfo modInfo,
                HirClass hc,
                int classId,
                int structTypeIdx,
                int[] memberToField,
                PrimitiveKind[] memberKinds,
                boolean[] fieldMutable,
                int defMaskField,
                int capBase,
                int hiddenBase,
                List<HirVar> hiddenCells,
                boolean localStagedCtor,
                String cname) {}
        List<PendingClass> pending = new ArrayList<>();
        for (WasmProgramLinker.ModuleLinkInfo m : modules) {
            for (HirClass hc : m.input.hir().classes().values()) {
                int classId = pending.size();
                ClassShape shape = hc.shape();
                boolean isRecord = shape.isValue();
                boolean localStaged = WasmConstructorEmitter.canLocalStageClass(hc);

                boolean[] isParamMember = new boolean[shape.memberCount()];
                for (int p = 0; p < shape.parameters().length; p++) {
                    int mi = shape.parameterMember(p);
                    if (mi >= 0 && mi < isParamMember.length) {
                        isParamMember[mi] = true;
                    }
                }

                List<WasmTypeDef.Field> structFields = new ArrayList<>();
                structFields.add(
                        WasmTypeSystem.field("vtable", WasmValType.ref(ts.vtableType), false));

                int[] memberToField = new int[shape.memberCount()];
                PrimitiveKind[] memberKinds = new PrimitiveKind[shape.memberCount()];
                boolean[] fieldMutable = new boolean[shape.memberCount()];
                for (int i = 0; i < shape.memberCount(); i++) {
                    PrimitiveKind mk =
                            i < hc.memberKinds().length && hc.memberKinds()[i] != null
                                    ? hc.memberKinds()[i]
                                    : PrimitiveKind.NONE;
                    memberKinds[i] = mk;
                    String mname = shape.member(i);
                    List<Integer> ovIds = hc.overloadMethodFunctionIds().get(mname);
                    boolean isCompiledMethod =
                            shape.isMethod(i)
                                    && (hc.methodFunctionIds().containsKey(mname)
                                            || (ovIds != null
                                                    && !ovIds.isEmpty()
                                                    && ovIds.stream().allMatch(id -> id >= 0)));
                    if (isCompiledMethod) {
                        memberToField[i] = -1;
                        fieldMutable[i] = false;
                    } else {
                        memberToField[i] = structFields.size();
                        // BIP025-D11 + BIP034-I5 + BIP040-D10: record fields, header `def` fields,
                        // and local-staged body `def` fields are initialized in struct.new and
                        // strictly immutable in WasmGC!
                        boolean immutableHeaderParam = isParamMember[i] && !shape.isMutable(i);
                        boolean immutableStagedDef = localStaged && !shape.isMutable(i);
                        boolean mut =
                                hc.isEnum()
                                        ? "value".equals(mname)
                                        : (!immutableHeaderParam
                                                && !immutableStagedDef
                                                && !(isRecord && hc.fastRecord()));
                        fieldMutable[i] = mut;
                        structFields.add(
                                WasmTypeSystem.field("f_" + mname, ts.valTypeFor(mk), mut));
                    }
                }

                int defMaskField = -1;
                if (!isRecord && hc.primDefCount() > 0) {
                    boolean needsDefMask = false;
                    for (int i = 0; i < shape.memberCount(); i++) {
                        if (fieldMutable[i]
                                && i < hc.primDefBits().length
                                && hc.primDefBits()[i] >= 0) {
                            needsDefMask = true;
                            break;
                        }
                    }
                    if (needsDefMask) {
                        defMaskField = structFields.size();
                        structFields.add(WasmTypeSystem.field("$defMask", WasmValType.I32, true));
                    }
                }
                Map<Integer, Integer> tdz = WasmConstructorEmitter.methodTdzOrdinals(hc);
                if (!tdz.isEmpty()) {
                    pendingMdefFields.put(hc, structFields.size());
                    structFields.add(WasmTypeSystem.field("$mdef", WasmValType.I32, true));
                }

                int capBase = structFields.size();
                for (int i = 0; i < hc.capturedVars().size(); i++) {
                    HirVar cv = hc.capturedVars().get(i);
                    WasmValType capType =
                            WasmProgramLinker.isValueCapture(cv)
                                    ? ts.valTypeFor(cv.primitiveKind())
                                    : WasmValType.ref(ts.cellTypeFor(cv.primitiveKind()));
                    structFields.add(WasmTypeSystem.field("$cap" + i, capType, false));
                }

                int hiddenBase = structFields.size();
                List<HirVar> hiddenCells = new ArrayList<>();
                Set<Integer> seenHidden = new LinkedHashSet<>();
                for (HirParam p : hc.params()) {
                    if (p.var() != null
                            && (p.var().cell() || p.var().capturedByValue())
                            && seenHidden.add(p.var().id())) {
                        hiddenCells.add(p.var());
                    }
                }
                for (HirVar dv : hc.declaredVars()) {
                    if ((dv.cell() || dv.capturedByValue()) && seenHidden.add(dv.id())) {
                        hiddenCells.add(dv);
                    }
                }
                for (int i = 0; i < hiddenCells.size(); i++) {
                    HirVar hv = hiddenCells.get(i);
                    WasmValType hvt =
                            WasmProgramLinker.isValueCapture(hv)
                                    ? ts.valTypeFor(hv.primitiveKind())
                                    : WasmValType.refNull(ts.cellTypeFor(hv.primitiveKind()));
                    structFields.add(WasmTypeSystem.field("$hc" + i, hvt, true));
                }

                String cname = "C" + classId + "_" + WasmProgramLinker.sanitizeName(shape.name());
                int structTypeIdx = mod.reserveTypeIndex();
                classRecGroup.add(
                        new WasmTypeDef.SubType(
                                structTypeIdx,
                                cname,
                                true,
                                ts.objectType,
                                new WasmTypeDef.StructType(structFields)));
                pending.add(
                        new PendingClass(
                                m,
                                hc,
                                classId,
                                structTypeIdx,
                                memberToField,
                                memberKinds,
                                fieldMutable,
                                defMaskField,
                                capBase,
                                hiddenBase,
                                hiddenCells,
                                localStaged,
                                cname));
            }
        }
        if (!classRecGroup.isEmpty()) {
            mod.commitRecGroup(classRecGroup);
        }
        for (PendingClass pc : pending) {
            finishDeclareClass(
                    modules,
                    pc.modInfo,
                    pc.hc,
                    pc.classId,
                    pc.structTypeIdx,
                    pc.memberToField,
                    pc.memberKinds,
                    pc.fieldMutable,
                    pc.defMaskField,
                    pc.capBase,
                    pc.hiddenBase,
                    pc.hiddenCells,
                    pc.localStagedCtor,
                    pc.cname);
        }
    }

    private LoweringTargets.TypeHierarchyInfo findHierarchy(
            List<WasmProgramLinker.ModuleLinkInfo> modules, String typeId) {
        if (typeId == null) return null;
        for (WasmProgramLinker.ModuleLinkInfo m : modules) {
            LoweringTargets.TypeHierarchyInfo info = m.input.hir().typeHierarchy(typeId);
            if (info != null) return info;
        }
        return null;
    }

    private int itableMethodSig(LoweringTargets.FunctionSignature sig) {
        List<WasmValType> params = new ArrayList<>();
        params.add(WasmValType.ref(ts.objectType));
        for (PrimitiveKind pk : sig.parameterKinds()) {
            params.add(ts.valTypeFor(pk));
        }
        if (sig.hasOptionalMask()) {
            params.add(WasmValType.I32);
        }
        List<WasmValType> results = List.of(ts.valTypeFor(sig.returnKind()));
        return ts.internFuncType(params, results);
    }

    private void finishDeclareClass(
            List<WasmProgramLinker.ModuleLinkInfo> modules,
            WasmProgramLinker.ModuleLinkInfo m,
            HirClass hc,
            int classId,
            int structTypeIdx,
            int[] memberToField,
            PrimitiveKind[] memberKinds,
            boolean[] fieldMutable,
            int defMaskField,
            int capBase,
            int hiddenBase,
            List<HirVar> hiddenCells,
            boolean localStagedCtor,
            String cname) {
        ClassShape shape = hc.shape();

        // Compute transitive interface bitset (BIP025-D7)
        long bits = 0L;
        int wordCount = allIfaces.size() > 64 ? (allIfaces.size() + 63) / 64 : 0;
        long[] words = wordCount > 0 ? new long[wordCount] : null;
        Set<IfaceInfo> implSet = new LinkedHashSet<>();
        boolean hasCapIfaces = false;
        LoweringTargets.TypeHierarchyInfo thi = findHierarchy(modules, hc.typeId());
        if (thi != null && thi.allBabbleInterfaceIds() != null) {
            for (String iid : thi.allBabbleInterfaceIds()) {
                IfaceInfo ii = ifacesByTypeId.get(iid);
                if (ii != null) {
                    implSet.add(ii);
                    if (ii.hasCaptures()) hasCapIfaces = true;
                    if (ii.ifaceIdx < 64) {
                        bits |= (1L << ii.ifaceIdx);
                    }
                    if (words != null) {
                        words[ii.ifaceIdx / 64] |= (1L << (ii.ifaceIdx % 64));
                    }
                }
            }
        }

        boolean[] guaranteedDefinedAfterCtor =
                computeGuaranteedDefinedAfterCtor(hc, memberToField, fieldMutable);

        ClassInfo ci =
                new ClassInfo(
                        classId,
                        m,
                        hc,
                        structTypeIdx,
                        memberToField,
                        memberKinds,
                        fieldMutable,
                        guaranteedDefinedAfterCtor,
                        defMaskField,
                        capBase,
                        hiddenBase,
                        hiddenCells,
                        hasCapIfaces,
                        localStagedCtor,
                        bits,
                        words);
        ci.perEval = !hc.isEnum() && !WasmConstructorEmitter.evaluatedOnce(m).contains(hc.id());
        Integer mdef = pendingMdefFields.get(hc);
        if (mdef != null) {
            ci.mdefFieldIdx = mdef;
            ci.methodTdzOrdinals = WasmConstructorEmitter.methodTdzOrdinals(hc);
        }
        ci.implementedIfaces.addAll(implSet);
        for (IfaceInfo ii : implSet) {
            ii.implementers.add(ci);
        }

        ci.vtableGlobalIdx =
                mod.addGlobal(
                        "G_VT_" + cname,
                        WasmValType.refNull(ts.vtableType),
                        true,
                        ts.defaultConstExpr(WasmValType.refNull(ts.vtableType)));
        ci.classValGlobalIdx =
                mod.addGlobal(
                        "G_CLS_" + cname,
                        WasmValType.refNull(ts.classValType),
                        true,
                        ts.defaultConstExpr(WasmValType.refNull(ts.classValType)));
        if (ci.hasCaptures && !hc.isObject()) {
            List<WasmTypeDef.Field> cvFields = new ArrayList<>();
            cvFields.add(
                    WasmTypeSystem.field(
                            "genericCall", WasmValType.ref(ts.genericCallSigType), false));
            cvFields.add(WasmTypeSystem.field("name", WasmValType.ref(ts.stringType), false));
            cvFields.add(WasmTypeSystem.field("fnId", WasmValType.I32, false));
            cvFields.add(WasmTypeSystem.field("classId", WasmValType.I32, false));
            cvFields.add(WasmTypeSystem.field("vtable", WasmValType.ref(ts.vtableType), false));
            cvFields.add(
                    WasmTypeSystem.field("statics", WasmValType.refNull(ts.anyArrType), false));
            for (int i = 0; i < hc.capturedVars().size(); i++) {
                HirVar cv = hc.capturedVars().get(i);
                WasmValType capVt =
                        WasmProgramLinker.isValueCapture(cv)
                                ? ts.valTypeFor(cv.primitiveKind())
                                : WasmValType.ref(ts.cellTypeFor(cv.primitiveKind()));
                cvFields.add(WasmTypeSystem.field("$cap" + i, capVt, false));
            }
            ci.classValStructType =
                    mod.addStructType(cname + "_ClassVal", true, ts.classValType, cvFields);
        } else {
            ci.classValStructType = ts.classValType;
        }
        ci.staticInitDoneGlobalIdx =
                mod.addGlobal(
                        "G_CLS_INIT_" + cname,
                        WasmValType.I32,
                        true,
                        List.of(new WasmInstr.I32Const(0)));
        int staticCount = shape.staticCount();
        if (staticCount > 0) {
            ci.staticFieldGlobals = new int[staticCount];
            for (int s = 0; s < staticCount; s++) {
                ci.staticFieldGlobals[s] =
                        mod.addGlobal(
                                "G_ST_"
                                        + cname
                                        + "_"
                                        + WasmProgramLinker.sanitizeName(shape.staticMember(s)),
                                ts.anyRef(),
                                true,
                                ts.defaultConstExpr(ts.anyRef()));
            }
        }
        // Constructor signatures (BIP040)
        WasmConstructorEmitter.declareConstructors(linker, ci, cname);

        // VTable virtual hooks
        ci.equalsDef = mod.addFunction(cname + "$equals", ts.eqFnSigType, List.of("self", "other"));
        if (ci.shape.isValue()) {
            ci.sameDef = mod.addFunction(cname + "$same", ts.eqFnSigType, List.of("self", "other"));
            mod.declareFuncRef(ci.sameDef.funcIndex());
        }
        ci.hashDef = mod.addFunction(cname + "$hashCode", ts.hashFnSigType, List.of("self"));
        ci.toStringDef = mod.addFunction(cname + "$toString", ts.toStrFnSigType, List.of("self"));
        ci.getMemberDef =
                mod.addFunction(cname + "$getMember", ts.getMemFnSigType, List.of("self", "name"));
        ci.setMemberDef =
                mod.addFunction(
                        cname + "$setMember", ts.setMemFnSigType, List.of("self", "name", "val"));
        ci.opDef = mod.addFunction(cname + "$op", ts.opFnSigType, List.of("self", "op", "rhs"));
        mod.declareFuncRef(ci.equalsDef.funcIndex());
        mod.declareFuncRef(ci.hashDef.funcIndex());
        mod.declareFuncRef(ci.toStringDef.funcIndex());
        mod.declareFuncRef(ci.getMemberDef.funcIndex());
        mod.declareFuncRef(ci.setMemberDef.funcIndex());
        mod.declareFuncRef(ci.opDef.funcIndex());

        allClasses.add(ci);
        if (hc.typeId() != null) classesByTypeId.put(hc.typeId(), ci);
        if (hc.jvmName() != null) classesByJvmName.put(hc.jvmName(), ci);
        classesByLocal.put(localKey(m.index, hc.id()), ci);
    }

    private static boolean[] computeGuaranteedDefinedAfterCtor(
            HirClass hc, int[] memberToField, boolean[] fieldMutable) {
        ClassShape shape = hc.shape();
        boolean[] guaranteed = new boolean[shape.memberCount()];
        if (hc.isEnum()) {
            java.util.Arrays.fill(guaranteed, true);
            return guaranteed;
        }
        for (int i = 0; i < shape.memberCount(); i++) {
            if (memberToField[i] >= 0
                    && (!fieldMutable[i]
                            || shape.isHeaderParameterMember(i)
                            || (hc.allDefFieldsFinalSafe() && !shape.isMutable(i)))) {
                guaranteed[i] = true;
            }
        }
        boolean escapesThis = false;
        for (HirExpr stmt : hc.body()) {
            if (stmt instanceof HirExpr.Def d
                    && d.target() != null
                    && d.target().kind() == LoweringTargets.DefKind.MEMBER
                    && d.target().index() >= 0
                    && d.target().index() < memberToField.length
                    && memberToField[d.target().index()] < 0) {
                continue; // compiled method declaration, not evaluated during construction
            }
            if (exprEscapesThis(stmt)) {
                escapesThis = true;
                break;
            }
        }
        if (!escapesThis) {
            for (HirExpr stmt : hc.body()) {
                if (stmt instanceof HirExpr.Def d
                        && d.target() != null
                        && d.target().kind() == LoweringTargets.DefKind.MEMBER
                        && d.value() != null) {
                    int mIdx = d.target().index();
                    if (mIdx >= 0 && mIdx < guaranteed.length && memberToField[mIdx] >= 0) {
                        guaranteed[mIdx] = true;
                    }
                }
            }
        }
        return guaranteed;
    }

    private static boolean exprEscapesThis(HirExpr e) {
        if (e == null
                || e instanceof HirExpr.Const
                || e instanceof HirExpr.IntParseFallback
                || e instanceof HirExpr.CoreExceptionRef
                || e instanceof HirExpr.CoreCollectionRef
                || e instanceof HirExpr.NameRead
                || e instanceof HirExpr.RecurseRef) return false;
        return switch (e) {
            case HirExpr.VarRead v ->
                    v.var() != null
                            && (v.var().kind() == VariableKind.THIS
                                    || "this".equals(v.var().name()));
            case HirExpr.ThisRef ignored -> true;
            case HirExpr.ThisFieldGet g ->
                    !(g.receiver() instanceof HirExpr.ThisRef) && exprEscapesThis(g.receiver());
            case HirExpr.Def d -> exprEscapesThis(d.value());
            case HirExpr.Unary u -> exprEscapesThis(u.operand());
            case HirExpr.Binary b -> exprEscapesThis(b.left()) || exprEscapesThis(b.right());
            case HirExpr.Range r -> exprEscapesThis(r.start()) || exprEscapesThis(r.end());
            case HirExpr.Logic l -> exprEscapesThis(l.left()) || exprEscapesThis(l.right());
            case HirExpr.ModuleExportGet g -> exprEscapesThis(g.receiver());
            case HirExpr.DynamicSelect s -> exprEscapesThis(s.receiver());
            case HirExpr.RecordNew r -> exprEscapesThis(r.classRef()) || anyEscapesThis(r.args());
            case HirExpr.DynamicCall c ->
                    exprEscapesThis(c.callee()) || anyCallArgsEscapeThis(c.args());
            case HirExpr.DirectBabbleCall c ->
                    exprEscapesThis(c.callee()) || anyEscapesThis(c.args());
            case HirExpr.DirectStaticMethodCall c ->
                    exprEscapesThis(c.receiver()) || anyEscapesThis(c.args());
            case HirExpr.DirectThisMethodCall c ->
                    exprEscapesThis(c.receiver()) || anyCallArgsEscapeThis(c.args());
            case HirExpr.CoreMethodCall c ->
                    exprEscapesThis(c.receiver()) || anyEscapesThis(c.args());
            case HirExpr.CoreCollectionCall c -> anyCallArgsEscapeThis(c.args());
            case HirExpr.ArrayCreate a -> anyEscapesThis(a.args());
            case HirExpr.ArrayOp a -> exprEscapesThis(a.receiver()) || anyEscapesThis(a.args());
            case HirExpr.If i ->
                    exprEscapesThis(i.cond())
                            || exprEscapesThis(i.thenBranch())
                            || exprEscapesThis(i.elseBranch());
            case HirExpr.Block b -> anyEscapesThis(b.statements());
            case HirExpr.TypeApply t -> exprEscapesThis(t.inner());
            case HirExpr.Is i -> exprEscapesThis(i.left());
            case HirExpr.As a -> exprEscapesThis(a.left());
            case HirExpr.NonNull n -> exprEscapesThis(n.operand());
            case HirExpr.Move m -> exprEscapesThis(m.operand());
            case HirExpr.Freeze f -> exprEscapesThis(f.operand());
            case HirExpr.Literally l -> exprEscapesThis(l.body());
            case HirExpr.Narrow n -> exprEscapesThis(n.operand());
            case HirExpr.Convert cv -> exprEscapesThis(cv.operand());
            case HirExpr.Widen w -> exprEscapesThis(w.operand());
            case HirExpr.SpreadAdapt s -> exprEscapesThis(s.value());
            case HirExpr.JavaMethodCall c ->
                    exprEscapesThis(c.receiver()) || anyEscapesThis(c.args());
            case HirExpr.JavaConstructorCall c -> anyEscapesThis(c.args());
            case HirExpr.JavaFieldGet f -> exprEscapesThis(f.receiver());
            case HirExpr.Match m -> {
                if (exprEscapesThis(m.scrutinee())) yield true;
                for (HirExpr.MatchArm arm : m.arms()) {
                    if (patternEscapesThis(arm.pattern())
                            || exprEscapesThis(arm.guard())
                            || exprEscapesThis(arm.body())) {
                        yield true;
                    }
                }
                yield m.elseArm() != null && exprEscapesThis(m.elseArm().body());
            }
            case HirExpr.EnumConstRef ec -> exprEscapesThis(ec.receiver());
            case HirExpr.EnumOp eo -> exprEscapesThis(eo.receiver()) || exprEscapesThis(eo.arg());
            default -> true;
        };
    }

    private static boolean patternEscapesThis(HirPattern p) {
        if (p == null) return false;
        return switch (p) {
            case HirPattern.Const ignored -> false;
            case HirPattern.BabbleEnumConst ignored -> false;
            case HirPattern.TypeTest ignored -> false;
            case HirPattern.Wildcard ignored -> false;
            case HirPattern.Bind b -> patternEscapesThis(b.inner());
            case HirPattern.ValueExpr v -> exprEscapesThis(v.expr());
            case HirPattern.Or o -> anyPatternEscapesThis(o.alternatives());
            case HirPattern.Relational r -> exprEscapesThis(r.rhs());
            case HirPattern.RangeTest rt ->
                    exprEscapesThis(rt.lo())
                            || exprEscapesThis(rt.hi())
                            || exprEscapesThis(rt.step());
            case HirPattern.Membership m -> exprEscapesThis(m.container());
            case HirPattern.RecordDestructure rd -> anyPatternEscapesThis(rd.fieldPatterns());
            case HirPattern.SequenceDestructure sd -> anyPatternEscapesThis(sd.elemPatterns());
        };
    }

    private static boolean anyPatternEscapesThis(List<HirPattern> ps) {
        for (HirPattern p : ps) if (patternEscapesThis(p)) return true;
        return false;
    }

    private static boolean anyEscapesThis(List<HirExpr> exprs) {
        for (HirExpr x : exprs) {
            if (exprEscapesThis(x)) return true;
        }
        return false;
    }

    private static boolean anyCallArgsEscapeThis(List<HirCallArg> args) {
        for (HirCallArg a : args) {
            if (exprEscapesThis(a.value())) return true;
        }
        return false;
    }

    // ---------------------------------------------------------------- Phase 2: Emit constructors,
    // vtable hooks, itables, init_objects

    public void emitAll(WasmFuncEmitter fe, WasmCallEmitter ce) {
        for (ClassInfo ci : allClasses) {
            emitClassBoundMethods(ci, ce);
            fe.constructors().emitClassConstructors(ci);
            fe.constructors().emitGenericCtorTrampoline(ci);
            emitEqualsHook(ci);
            if (ci.sameDef != null) {
                emitRecordCompare(ci, ci.sameDef, rt.fnSame);
            }
            emitHashCodeHook(ci);
            emitToStringHook(ci);
            emitGetMemberHook(ci);
            emitSetMemberHook(ci);
            WasmObjectOpHooks.emitOpHook(ts, rt, ci);
        }
        emitInitObjects();
    }

    private void emitClassBoundMethods(ClassInfo ci, WasmCallEmitter ce) {
        for (Map.Entry<String, Integer> e : ci.hir.methodFunctionIds().entrySet()) {
            WasmProgramLinker.FuncInfo mfi = ci.modInfo.functions.get(e.getValue());
            if (mfi == null) continue;
            WasmModule.FuncDef bm =
                    mod.addFunction(
                            "C" + ci.classId + "_bm_" + WasmProgramLinker.sanitizeName(e.getKey()),
                            ts.genericCallSigType,
                            List.of("self", "args", "names"));
            mod.declareFuncRef(bm.funcIndex());
            ce.emitBoundMethodTrampoline(bm, ci, mfi);
            ci.boundMethodGenericFns.put(e.getKey(), bm.funcIndex());
        }
        for (Map.Entry<String, List<Integer>> e : ci.hir.overloadMethodFunctionIds().entrySet()) {
            if (ci.boundMethodGenericFns.containsKey(e.getKey()) || e.getValue().isEmpty())
                continue;
            // Pick 1-arg reference overload if present (e.g. Appendable.append(CharSequence)), else
            // alt 0
            WasmProgramLinker.FuncInfo mfi = ci.modInfo.functions.get(e.getValue().get(0));
            for (int id : e.getValue()) {
                WasmProgramLinker.FuncInfo cand = ci.modInfo.functions.get(id);
                if (cand != null
                        && cand.hir.params().size() == 1
                        && !cand.hir.params().get(0).kind().isPrimitive()) {
                    mfi = cand;
                    break;
                }
            }
            if (mfi == null) continue;
            WasmModule.FuncDef bm =
                    mod.addFunction(
                            "C" + ci.classId + "_bm_" + WasmProgramLinker.sanitizeName(e.getKey()),
                            ts.genericCallSigType,
                            List.of("self", "args", "names"));
            mod.declareFuncRef(bm.funcIndex());
            ce.emitBoundMethodTrampoline(bm, ci, mfi);
            ci.boundMethodGenericFns.put(e.getKey(), bm.funcIndex());
        }
        // Inherited interface default methods (accessible via this.m / obj.m)
        for (IfaceInfo ii : ci.implementedIfaces) {
            for (String defName : ii.hir.defaultFunctionIds().keySet()) {
                if (ci.boundMethodGenericFns.containsKey(defName)
                        || hasShapeMember(ci.shape, defName)) {
                    continue;
                }
                WasmProgramLinker.FuncInfo dfi =
                        findClassOrDefaultImpl(ci, null, defName, -1, null);
                if (dfi == null) continue;
                WasmModule.FuncDef bm =
                        mod.addFunction(
                                "C"
                                        + ci.classId
                                        + "_bm_def_"
                                        + WasmProgramLinker.sanitizeName(defName),
                                ts.genericCallSigType,
                                List.of("self", "args", "names"));
                mod.declareFuncRef(bm.funcIndex());
                ce.emitBoundMethodTrampoline(bm, ci, dfi);
                ci.boundMethodGenericFns.put(defName, bm.funcIndex());
            }
        }
        if (ci.hir.isEnum()) {
            if (!ci.boundMethodGenericFns.containsKey("toString")
                    && !hasShapeMember(ci.shape, "toString")) {
                WasmModule.FuncDef bmTs =
                        mod.addFunction(
                                "C" + ci.classId + "_bm_enum_toString",
                                ts.genericCallSigType,
                                List.of("self", "args", "names"));
                mod.declareFuncRef(bmTs.funcIndex());
                WasmCodeBuilder tsCode = bmTs.code();
                tsCode.localGet(1).arrayLen().if_();
                rt.emitStringLit(tsCode, "toString expects 0 arguments");
                tsCode.i32Const(ci.hir.line()).call(rt.fnThrowMsg).unreachable().end();
                tsCode.localGet(0)
                        .refCast(ts.boundMethodType)
                        .structGet(ts.boundMethodType, 3)
                        .refCast(ts.objectType)
                        .call(ci.toStringDef.funcIndex());
                ci.boundMethodGenericFns.put("toString", bmTs.funcIndex());
            }
            if (!ci.boundMethodGenericFns.containsKey("compareTo")
                    && !hasShapeMember(ci.shape, "compareTo")) {
                WasmModule.FuncDef bmCmp =
                        mod.addFunction(
                                "C" + ci.classId + "_bm_enum_compareTo",
                                ts.genericCallSigType,
                                List.of("self", "args", "names"));
                mod.declareFuncRef(bmCmp.funcIndex());
                WasmCodeBuilder c = bmCmp.code();
                int arg0 = bmCmp.addLocal("arg0", ts.anyRef(), 3);
                c.localGet(1).arrayLen().i32Const(1).op(WasmInstr.SimpleOp.I32_NE).if_();
                rt.emitStringLit(c, "compareTo expects 1 argument");
                c.i32Const(ci.hir.line()).call(rt.fnThrowMsg).unreachable().end();
                c.localGet(1).i32Const(0).arrayGet(ts.anyArrType).localTee(arg0);
                c.refTest(ci.structTypeIdx).op(WasmInstr.SimpleOp.I32_EQZ).if_();
                rt.emitStringLit(c, "Cannot compare " + ci.shape.name() + " and ");
                c.localGet(arg0)
                        .call(rt.fnFormat)
                        .call(rt.fnStrConcat)
                        .i32Const(ci.hir.line())
                        .call(rt.fnThrowMsg)
                        .unreachable()
                        .end();
                int ordIdx = ci.shape.memberIndex("ordinal");
                int ordField = ordIdx >= 0 ? ci.memberToStructField[ordIdx] : 2;
                c.localGet(0)
                        .refCast(ts.boundMethodType)
                        .structGet(ts.boundMethodType, 3)
                        .refCast(ci.structTypeIdx)
                        .structGet(ci.structTypeIdx, ordField)
                        .localGet(arg0)
                        .refCast(ci.structTypeIdx)
                        .structGet(ci.structTypeIdx, ordField)
                        .op(WasmInstr.SimpleOp.I32_SUB)
                        .call(rt.fnBoxInt);
                ci.boundMethodGenericFns.put("compareTo", bmCmp.funcIndex());
            }
        }
    }

    private static boolean hasShapeMember(ClassShape shape, String name) {
        return shapeIndexOf(shape, name) >= 0;
    }

    private static int shapeIndexOf(ClassShape shape, String name) {
        for (int i = 0; i < shape.memberCount(); i++) {
            if (name.equals(shape.member(i))) return i;
        }
        return -1;
    }

    private void emitEqualsHook(ClassInfo ci) {
        WasmCodeBuilder c = ci.equalsDef.code();
        if (!ci.shape.isValue()) {
            c.localGet(0).localGet(1).refEq();
            return;
        }
        // Custom equals(other) method on a value class?
        Integer eqMethodId = ci.hir.methodFunctionIds().get("equals");
        if (eqMethodId != null) {
            WasmProgramLinker.FuncInfo mfi = ci.modInfo.functions.get(eqMethodId);
            if (mfi != null && mfi.hir.params().size() == 1) {
                c.localGet(0).refCast(ci.structTypeIdx);
                c.localGet(1);
                if (mfi.hir.params().get(0).kind().isPrimitive()) {
                    c.i32Const(ci.hir.line()).call(rt.unboxFuncFor(mfi.hir.params().get(0).kind()));
                }
                if (mfi.hasOptMaskParam) c.i32Const(0);
                c.call(mfi.directFuncIdx);
                if (mfi.hir.returnKind() == PrimitiveKind.NONE) {
                    c.call(rt.fnTruth);
                }
                return;
            }
        }
        emitRecordCompare(ci, ci.equalsDef, rt.fnEquals);
    }

    private void emitRecordCompare(ClassInfo ci, WasmModule.FuncDef fn, int refCmpFn) {
        WasmCodeBuilder c = fn.code();
        c.localGet(0).localGet(1).refEq().if_().i32Const(1).return_().end();
        // Structural record comparison (equals uses rt.fnEquals, same uses rt.fnSame)
        c.localGet(1)
                .refTest(ci.structTypeIdx)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .i32Const(0)
                .return_()
                .end();
        if (ci.perEval) {
            WasmConstructorEmitter.emitSameEvaluationCheck(c, ts);
        }
        int a = fn.addLocal("a", WasmValType.refNull(ci.structTypeIdx), 2);
        int b = fn.addLocal("b", WasmValType.refNull(ci.structTypeIdx), 2);
        c.localGet(0).refCast(ci.structTypeIdx).localSet(a);
        c.localGet(1).refCast(ci.structTypeIdx).localSet(b);
        for (int i = 0; i < ci.shape.memberCount(); i++) {
            int fi = ci.memberToStructField[i];
            if (fi < 0) continue;
            PrimitiveKind mk = ci.memberKinds[i];
            c.localGet(a)
                    .refAsNonNull()
                    .structGet(ci.structTypeIdx, fi)
                    .localGet(b)
                    .refAsNonNull()
                    .structGet(ci.structTypeIdx, fi);
            switch (mk) {
                case BYTE, SHORT, INT, BOOL, CHAR -> c.op(WasmInstr.SimpleOp.I32_NE);
                case LONG -> c.op(WasmInstr.SimpleOp.I64_NE);
                case FLOAT -> c.call(rt.fnF32Compare).i32Const(0).op(WasmInstr.SimpleOp.I32_NE);
                case DOUBLE -> c.call(rt.fnF64Compare).i32Const(0).op(WasmInstr.SimpleOp.I32_NE);
                case NONE -> c.call(refCmpFn).op(WasmInstr.SimpleOp.I32_EQZ);
            }
            c.if_().i32Const(0).return_().end();
        }
        c.i32Const(1);
    }

    private void emitHashCodeHook(ClassInfo ci) {
        WasmCodeBuilder c = ci.hashDef.code();
        Integer hMethodId = ci.hir.methodFunctionIds().get("hashCode");
        if (hMethodId != null) {
            WasmProgramLinker.FuncInfo mfi = ci.modInfo.functions.get(hMethodId);
            if (mfi != null && mfi.hir.params().isEmpty()) {
                c.localGet(0).refCast(ci.structTypeIdx);
                if (mfi.hasOptMaskParam) c.i32Const(0);
                c.call(mfi.directFuncIdx);
                if (mfi.hir.returnKind() == PrimitiveKind.NONE) {
                    c.i32Const(ci.hir.line()).call(rt.fnUnboxInt);
                }
                return;
            }
        }
        if (ci.hir.isEnum()) {
            c.localGet(0)
                    .refCast(ci.structTypeIdx)
                    .structGet(ci.structTypeIdx, 2)
                    .i32Const(31)
                    .op(WasmInstr.SimpleOp.I32_MUL)
                    .i32Const(ci.classId + 17)
                    .op(WasmInstr.SimpleOp.I32_ADD);
            return;
        }
        if (!ci.shape.isValue()) {
            c.i32Const(ci.classId * 31 + 17);
            return;
        }
        int self = ci.hashDef.addLocal("s", WasmValType.refNull(ci.structTypeIdx), 1);
        int h = ci.hashDef.addLocal("h", WasmValType.I32, 1);
        c.localGet(0).refCast(ci.structTypeIdx).localSet(self);
        c.i32Const(1).localSet(h);
        for (int i = 0; i < ci.shape.memberCount(); i++) {
            int fi = ci.memberToStructField[i];
            if (fi < 0) continue;
            PrimitiveKind mk = ci.memberKinds[i];
            c.localGet(h).i32Const(31).op(WasmInstr.SimpleOp.I32_MUL);
            c.localGet(self).refAsNonNull().structGet(ci.structTypeIdx, fi);
            if (mk.isPrimitive()) {
                c.call(rt.boxFuncFor(mk));
            }
            c.call(rt.fnHashCode).op(WasmInstr.SimpleOp.I32_ADD).localSet(h);
        }
        c.localGet(h);
    }

    private void emitToStringHook(ClassInfo ci) {
        WasmCodeBuilder c = ci.toStringDef.code();
        WasmProgramLinker.FuncInfo tsMfi = null;
        Integer tsMethodId = ci.hir.methodFunctionIds().get("toString");
        if (tsMethodId != null) {
            WasmProgramLinker.FuncInfo cand = ci.modInfo.functions.get(tsMethodId);
            if (cand != null && WasmObjectOpHooks.acceptsArity(cand, 0)) {
                tsMfi = cand;
            }
        } else {
            List<Integer> ovIds = ci.hir.overloadMethodFunctionIds().get("toString");
            if (ovIds != null) {
                for (int altId : ovIds) {
                    WasmProgramLinker.FuncInfo cand = ci.modInfo.functions.get(altId);
                    if (cand != null && WasmObjectOpHooks.acceptsArity(cand, 0)) {
                        tsMfi = cand;
                        break;
                    }
                }
            }
        }
        if (tsMfi != null) {
            c.localGet(0).refCast(ci.structTypeIdx);
            WasmObjectOpHooks.emitTrailingMissingParams(ts, rt, c, tsMfi, 0);
            c.call(tsMfi.directFuncIdx);
            if (tsMfi.hir.returnKind().isPrimitive()) {
                c.call(rt.boxFuncFor(tsMfi.hir.returnKind()));
            }
            c.call(rt.fnFormat);
            return;
        }
        if (ci.hir.isEnum()) {
            c.localGet(0)
                    .refCast(ci.structTypeIdx)
                    .structGet(ci.structTypeIdx, 1)
                    .refCast(ts.stringType);
            return;
        }
        if (!ci.shape.isValue()) {
            rt.emitStringLit(c, ci.shape.name());
            return;
        }
        // Record format matching BabbleObjects.toString: Name(f0: v0, f1: v1)
        int self = ci.toStringDef.addLocal("s", WasmValType.refNull(ci.structTypeIdx), 1);
        int acc = ci.toStringDef.addLocal("acc", WasmValType.refNull(ts.stringType), 1);
        c.localGet(0).refCast(ci.structTypeIdx).localSet(self);
        rt.emitStringLit(c, ci.shape.name() + "(");
        c.localSet(acc);
        boolean first = true;
        for (int i = 0; i < ci.shape.memberCount(); i++) {
            int fi = ci.memberToStructField[i];
            if (fi < 0 || ci.shape.isPrivate(i)) continue;
            c.localGet(acc).refAsNonNull();
            rt.emitStringLit(c, (first ? "" : ", ") + ci.shape.member(i) + ": ");
            c.call(rt.fnStrConcat);
            c.localGet(self).refAsNonNull().structGet(ci.structTypeIdx, fi);
            PrimitiveKind mk = ci.memberKinds[i];
            if (mk.isPrimitive()) {
                c.call(rt.boxFuncFor(mk));
            }
            c.call(rt.fnFormat).call(rt.fnStrConcat).localSet(acc);
            first = false;
        }
        c.localGet(acc).refAsNonNull();
        rt.emitStringLit(c, ")");
        c.call(rt.fnStrConcat);
    }

    private void emitGetMemberHook(ClassInfo ci) {
        WasmCodeBuilder c = ci.getMemberDef.code();
        int self = ci.getMemberDef.addLocal("s", WasmValType.refNull(ci.structTypeIdx), 2);
        int tmp = ci.getMemberDef.addLocal("v", ts.anyRef(), 2);
        c.localGet(0).refCast(ci.structTypeIdx).localSet(self);
        for (int i = 0; i < ci.shape.memberCount(); i++) {
            String mname = ci.shape.member(i);
            c.localGet(1);
            rt.emitStringLit(c, mname);
            c.call(rt.fnStrEq).if_();
            int fi = ci.memberToStructField[i];
            if (fi >= 0) {
                boolean needsCheck = ci.fieldMutable[i] && !ci.guaranteedDefinedAfterCtor[i];
                if (needsCheck
                        && ci.defMaskFieldIdx >= 0
                        && i < ci.hir.primDefBits().length
                        && ci.hir.primDefBits()[i] >= 0) {
                    int bit = 1 << ci.hir.primDefBits()[i];
                    c.localGet(self)
                            .refAsNonNull()
                            .structGet(ci.structTypeIdx, ci.defMaskFieldIdx)
                            .i32Const(bit)
                            .op(WasmInstr.SimpleOp.I32_AND)
                            .op(WasmInstr.SimpleOp.I32_EQZ)
                            .if_();
                    rt.emitStringLit(c, "Member used before definition: " + mname);
                    c.i32Const(ci.hir.line()).call(rt.fnThrowMsg).unreachable().end();
                }
                c.localGet(self).refAsNonNull().structGet(ci.structTypeIdx, fi);
                if (ci.memberKinds[i].isPrimitive()) {
                    c.call(rt.boxFuncFor(ci.memberKinds[i]));
                } else if (needsCheck) {
                    c.localTee(tmp).globalGet(rt.gUndefined).refEq().if_();
                    rt.emitStringLit(c, "Member used before definition: " + mname);
                    c.i32Const(ci.hir.line()).call(rt.fnThrowMsg).unreachable().end();
                    c.localGet(tmp);
                }
                c.return_();
            } else {
                WasmConstructorEmitter.emitMethodTdzCheck(rt, c, ci, self, i, ci.hir.line());
                Integer bmFn = ci.boundMethodGenericFns.get(mname);
                if (bmFn != null) {
                    c.refFunc(bmFn);
                    rt.emitStringLit(c, mname);
                    c.i32Const(i).localGet(0).structNew(ts.boundMethodType).return_();
                }
            }
            c.end();
        }
        // Check inherited interface default methods not declared directly on the class
        for (Map.Entry<String, Integer> e : ci.boundMethodGenericFns.entrySet()) {
            if (hasShapeMember(ci.shape, e.getKey())) continue;
            c.localGet(1);
            rt.emitStringLit(c, e.getKey());
            c.call(rt.fnStrEq).if_();
            c.refFunc(e.getValue());
            rt.emitStringLit(c, e.getKey());
            c.i32Const(-1).localGet(0).structNew(ts.boundMethodType).return_();
            c.end();
        }
        rt.emitStringLit(c, "No such member in " + ci.shape.name() + ": ");
        c.localGet(1)
                .call(rt.fnStrConcat)
                .i32Const(ci.hir.line())
                .call(rt.fnThrowMsg)
                .unreachable();
    }

    private void emitSetMemberHook(ClassInfo ci) {
        WasmCodeBuilder c = ci.setMemberDef.code();
        int self = ci.setMemberDef.addLocal("s", WasmValType.refNull(ci.structTypeIdx), 3);
        c.localGet(0).refCast(ci.structTypeIdx).localSet(self);
        for (int i = 0; i < ci.shape.memberCount(); i++) {
            String mname = ci.shape.member(i);
            int fi = ci.memberToStructField[i];
            c.localGet(1);
            rt.emitStringLit(c, mname);
            c.call(rt.fnStrEq).if_();
            if (fi < 0) {
                rt.emitStringLit(c, "Cannot assign method: " + mname);
                c.i32Const(ci.hir.line()).call(rt.fnThrowMsg).unreachable();
            } else if (!ci.fieldMutable[i]) {
                String msg =
                        ci.shape.isValue()
                                ? "Cannot reassign field of record "
                                        + ci.shape.name()
                                        + ": "
                                        + mname
                                : "Cannot assign to def member: " + mname;
                rt.emitStringLit(c, msg);
                c.i32Const(ci.hir.line()).call(rt.fnThrowMsg).unreachable();
            } else {
                // Reject writes to fields that have not been defined yet during construction
                if (ci.defMaskFieldIdx >= 0
                        && i < ci.hir.primDefBits().length
                        && ci.hir.primDefBits()[i] >= 0) {
                    int bit = 1 << ci.hir.primDefBits()[i];
                    c.localGet(self)
                            .refAsNonNull()
                            .structGet(ci.structTypeIdx, ci.defMaskFieldIdx)
                            .i32Const(bit)
                            .op(WasmInstr.SimpleOp.I32_AND)
                            .op(WasmInstr.SimpleOp.I32_EQZ)
                            .if_();
                    rt.emitStringLit(c, "Member used before definition: " + mname);
                    c.i32Const(ci.hir.line()).call(rt.fnThrowMsg).unreachable().end();
                } else if (ci.memberKinds[i] == PrimitiveKind.NONE) {
                    c.localGet(self)
                            .refAsNonNull()
                            .structGet(ci.structTypeIdx, fi)
                            .globalGet(rt.gUndefined)
                            .refEq()
                            .if_();
                    rt.emitStringLit(c, "Member used before definition: " + mname);
                    c.i32Const(ci.hir.line()).call(rt.fnThrowMsg).unreachable().end();
                }
                c.localGet(self).refAsNonNull().localGet(2);
                if (ci.memberKinds[i].isPrimitive()) {
                    c.i32Const(ci.hir.line()).call(rt.unboxFuncFor(ci.memberKinds[i]));
                }
                c.structSet(ci.structTypeIdx, fi);
                c.localGet(2).return_();
            }
            c.end();
        }
        for (String defName : ci.boundMethodGenericFns.keySet()) {
            if (hasShapeMember(ci.shape, defName)) continue;
            c.localGet(1);
            rt.emitStringLit(c, defName);
            c.call(rt.fnStrEq).if_();
            rt.emitStringLit(c, "Cannot assign method: " + defName);
            c.i32Const(ci.hir.line()).call(rt.fnThrowMsg).unreachable().end();
        }
        rt.emitStringLit(c, "No such member in " + ci.shape.name() + ": ");
        c.localGet(1)
                .call(rt.fnStrConcat)
                .i32Const(ci.hir.line())
                .call(rt.fnThrowMsg)
                .unreachable();
    }

    /**
     * Builds `$ITable_I` thunk function adapting `(ref $Object)` -> `(ref $Struct_C)` and invoking
     * the implementation.
     */
    private int emitITableThunk(ClassInfo ci, IfaceInfo ii, ITableSlot slot) {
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
                        c.localGet(1 + slotParams.length)
                                .i32Const(1 << slotOptBit)
                                .op(WasmInstr.SimpleOp.I32_AND)
                                .if_(ts.anyRef())
                                .globalGet(rt.gMissing)
                                .else_()
                                .localGet(1 + p);
                        emitConvertValue(c, slotParams[p], PrimitiveKind.NONE, ci.hir.line());
                        c.end();
                        slotOptBit++;
                    } else {
                        c.localGet(1 + p);
                        emitConvertValue(c, slotParams[p], PrimitiveKind.NONE, ci.hir.line());
                    }
                }
                c.arrayNewFixed(ts.anyArrType, slotParams.length)
                        .refNull(ts.anyArrType)
                        .localGet(fnLocal)
                        .refAsNonNull()
                        .structGet(ts.fnBaseType, 0)
                        .callRef(ts.genericCallSigType);
                emitConvertValue(c, PrimitiveKind.NONE, slot.sig().returnKind(), ci.hir.line());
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
                        emitConvertValue(c, slotParams[k], PrimitiveKind.NONE, ci.hir.line());
                        c.call(linker.collections().fnListAdd).drop();
                    }
                } else if (p < slotParams.length) {
                    boolean boxedOpt = impl.hasBoxedMissingOptParams && hp.defaultValue() != null;
                    if (boxedOpt && slotOpt) {
                        c.localGet(1 + slotParams.length)
                                .i32Const(1 << slotOptBit)
                                .op(WasmInstr.SimpleOp.I32_AND)
                                .if_(ts.anyRef())
                                .globalGet(rt.gMissing)
                                .else_()
                                .localGet(1 + p);
                        emitConvertValue(c, slotParams[p], PrimitiveKind.NONE, ci.hir.line());
                        c.end();
                    } else {
                        c.localGet(1 + p);
                        emitConvertValue(
                                c,
                                slotParams[p],
                                boxedOpt ? PrimitiveKind.NONE : implPk,
                                ci.hir.line());
                    }
                } else if (impl.hasBoxedMissingOptParams && hp.defaultValue() != null) {
                    c.globalGet(rt.gMissing);
                } else {
                    ts.emitDefaultValue(c, ts.valTypeFor(implPk));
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
                        c.localGet(1 + slotParams.length)
                                .i32Const(1 << slotOptBit)
                                .op(WasmInstr.SimpleOp.I32_AND)
                                .if_(ts.anyRef())
                                .globalGet(rt.gMissing)
                                .else_()
                                .localGet(1 + p);
                        emitConvertValue(c, slotParams[p], PrimitiveKind.NONE, ci.hir.line());
                        c.end();
                    } else {
                        c.localGet(1 + p);
                        emitConvertValue(
                                c,
                                slotParams[p],
                                boxedOpt ? PrimitiveKind.NONE : implPk,
                                ci.hir.line());
                    }
                } else if (impl.hasBoxedMissingOptParams && hp.defaultValue() != null) {
                    c.globalGet(rt.gMissing);
                } else {
                    ts.emitDefaultValue(c, ts.valTypeFor(implPk));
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
                        c.localGet(1 + slotParams.length)
                                .i32Const(1 << slotOptBit)
                                .op(WasmInstr.SimpleOp.I32_AND)
                                .if_()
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
        emitConvertValue(c, impl.hir.returnKind(), slot.sig().returnKind(), ci.hir.line());
        return thunk.funcIndex();
    }

    private void emitConvertValue(
            WasmCodeBuilder c, PrimitiveKind from, PrimitiveKind to, int line) {
        if (from == to) return;
        if (to == PrimitiveKind.NONE) {
            c.call(rt.boxFuncFor(from));
        } else if (from == PrimitiveKind.NONE) {
            c.i32Const(line).call(rt.unboxFuncFor(to));
        } else if (!WasmFuncEmitter.emitPrimitiveWidening(c, from, to)) {
            c.call(rt.boxFuncFor(from)).i32Const(line).call(rt.unboxFuncFor(to));
        }
    }

    public WasmProgramLinker.FuncInfo findClassOrDefaultImpl(
            ClassInfo ci, IfaceInfo ii, String memberName) {
        return findClassOrDefaultImpl(ci, ii, memberName, -1, null);
    }

    public WasmProgramLinker.FuncInfo findClassOrDefaultImpl(
            ClassInfo ci,
            IfaceInfo ii,
            String memberName,
            int overloadAltIndex,
            LoweringTargets.FunctionSignature targetSig) {
        // 1. Class's own single method
        if (overloadAltIndex < 0) {
            Integer mId = ci.hir.methodFunctionIds().get(memberName);
            if (mId != null) {
                return ci.modInfo.functions.get(mId);
            }
        }
        // 2. Class's own overloaded method (matching overloadAltIndex or targetSig)
        List<Integer> clsOvIds = ci.hir.overloadMethodFunctionIds().get(memberName);
        if (clsOvIds != null && !clsOvIds.isEmpty()) {
            WasmProgramLinker.FuncInfo matched =
                    matchOverloadCandidate(ci.modInfo, clsOvIds, overloadAltIndex, targetSig);
            if (matched != null) return matched;
        }
        // 3. Most-specific inherited interface default method (sub-interface overrides
        // super-interface!)
        List<IfaceInfo> cands = new ArrayList<>();
        for (IfaceInfo imp : ci.implementedIfaces) {
            if (!ifaceProvidesDefault(imp, memberName, overloadAltIndex)) continue;
            if (ii == null
                    || imp == ii
                    || (ii.hir.typeId() != null
                            && imp.allSuperIfaceIds.contains(ii.hir.typeId()))) {
                cands.add(imp);
            }
        }
        if (cands.isEmpty()) {
            for (IfaceInfo imp : ci.implementedIfaces) {
                if (ifaceProvidesDefault(imp, memberName, overloadAltIndex)) {
                    cands.add(imp);
                }
            }
        }
        IfaceInfo winner = pickMostSpecificIface(cands);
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

    private static boolean ifaceProvidesDefault(
            IfaceInfo imp, String memberName, int overloadAltIndex) {
        if (overloadAltIndex < 0 && imp.hir.defaultFunctionIds().containsKey(memberName)) {
            return true;
        }
        List<Integer> ovIds = imp.hir.defaultOverloadFunctionIds().get(memberName);
        return ovIds != null && !ovIds.isEmpty();
    }

    private static IfaceInfo pickMostSpecificIface(List<IfaceInfo> cands) {
        if (cands.isEmpty()) return null;
        if (cands.size() == 1) return cands.get(0);
        for (IfaceInfo cand : cands) {
            String candId = cand.hir.typeId();
            boolean overridden = false;
            if (candId != null) {
                for (IfaceInfo other : cands) {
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
                int req = fi.hir.requiredParams();
                int max =
                        fi.hir.effectiveRestIndex() >= 0
                                ? Integer.MAX_VALUE
                                : fi.hir.params().size();
                if (tParams.length >= req && tParams.length <= max) {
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

    private void emitInitObjects() {
        WasmCodeBuilder c = fnInitObjectsDef.code();

        // 1. Initialize $IfaceVal globals (statics slots initialized to $G_UNDEFINED)
        for (IfaceInfo ii : allIfaces) {
            c.i32Const(ii.ifaceIdx);
            rt.emitStringLit(c, ii.hir.shape().name());
            int sc = ii.hir.shape().staticCount();
            if (sc > 0) {
                for (int s = 0; s < sc; s++) {
                    c.globalGet(rt.gUndefined);
                }
                c.arrayNewFixed(ts.anyArrType, sc);
            } else {
                c.refNull(ts.anyArrType);
            }
            c.refNull(ts.anyType); // capEnv (field 3)
            c.structNew(ts.ifaceValType).globalSet(ii.ifaceValGlobalIdx);
        }

        // 2. Initialize $VTable & $ClassVal globals for all classes
        int ifaceCount = allIfaces.size();
        for (ClassInfo ci : allClasses) {
            c.i32Const(ci.classId);
            rt.emitStringLit(c, ci.shape.name());
            c.i64Const(ci.ifaceBits);
            if (ci.ifaceWords != null) {
                for (long w : ci.ifaceWords) c.i64Const(w);
                c.arrayNewFixed(ts.i64ConstArrType, ci.ifaceWords.length);
            } else {
                c.refNull(ts.i64ConstArrType);
            }
            if (ifaceCount > 0 && !ci.implementedIfaces.isEmpty()) {
                for (int idx = 0; idx < ifaceCount; idx++) {
                    IfaceInfo ii = allIfaces.get(idx);
                    if (ci.implementedIfaces.contains(ii)) {
                        for (ITableSlot slot : ii.slots) {
                            int thunkIdx = emitITableThunk(ci, ii, slot);
                            c.refFunc(thunkIdx);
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
            c.i32Const(ci.shape.isValue() ? 1 : 0)
                    .refFunc(ci.equalsDef.funcIndex())
                    .refFunc(ci.hashDef.funcIndex())
                    .refFunc(ci.toStringDef.funcIndex())
                    .refFunc(ci.getMemberDef.funcIndex())
                    .refFunc(ci.setMemberDef.funcIndex())
                    .refFunc(ci.opDef.funcIndex());
            rt.emitStringLit(c, ci.shape.id() != null ? ci.shape.id() : ci.shape.name());
            c.refNull(ts.anyArrType); // ifaceCaps (field 13)
            c.refNull(ts.anyType); // classVal (field 14)
            if (ci.sameDef != null) {
                c.refFunc(ci.sameDef.funcIndex()); // sameFn (field 15)
            } else {
                c.refNull(ts.eqFnSigType);
            }
            c.structNew(ts.vtableType).globalSet(ci.vtableGlobalIdx);

            // $ClassVal (statics slots initialized to $G_UNDEFINED)
            c.refFunc(ci.genericCtorIdx);
            rt.emitStringLit(c, ci.shape.name());
            c.i32Const(ci.classId)
                    .i32Const(ci.classId)
                    .globalGet(ci.vtableGlobalIdx)
                    .refAsNonNull();
            int csc = ci.shape.staticCount();
            if (csc > 0) {
                for (int s = 0; s < csc; s++) {
                    c.globalGet(rt.gUndefined).globalSet(ci.staticFieldGlobals[s]);
                }
                for (int s = 0; s < csc; s++) {
                    c.globalGet(rt.gUndefined);
                }
                c.arrayNewFixed(ts.anyArrType, csc);
            } else {
                c.refNull(ts.anyArrType);
            }
            c.structNew(ts.classValType).globalSet(ci.classValGlobalIdx);
        }

        // 3. Populate G_CLASS_VALS for O(1) classof(x)
        if (!allClasses.isEmpty()) {
            for (ClassInfo ci : allClasses) {
                c.globalGet(ci.classValGlobalIdx);
            }
            c.arrayNewFixed(ts.anyArrType, allClasses.size()).globalSet(gClassVals);
        }
    }

    // ---------------------------------------------------------------- Interface bitset `is` &
    // intersection `A & B` (BIP025-D7)

    /**
     * Emits {@code x is target} or single-mask {@code x is (A & B & ...)} leaving {@code i32} (0/1)
     * on stack. Consumes the boxed {@code (ref null $Any)} currently stored in {@code valLocal}.
     */
    public boolean emitNominalIsCheck(
            WasmCodeBuilder c,
            int valLocal,
            LoweringTargets.IsTarget target,
            List<LoweringTargets.IsTarget> intersectionTargets) {
        if (intersectionTargets != null && !intersectionTargets.isEmpty()) {
            // Fast single-mask i64.and + i64.eq when all members are interfaces with idx < 64
            // (BIP025-D7)!
            long mask = 0L;
            boolean allSmallIfaces = true;
            for (LoweringTargets.IsTarget t : intersectionTargets) {
                IfaceInfo ii = ifaceByTypeId(t.typeId());
                if (ii == null || ii.ifaceIdx >= 64) {
                    allSmallIfaces = false;
                    break;
                }
                mask |= (1L << ii.ifaceIdx);
            }
            if (allSmallIfaces && mask != 0L) {
                c.localGet(valLocal)
                        .refTest(ts.objectType)
                        .if_(WasmValType.I32)
                        .localGet(valLocal)
                        .refCast(ts.objectType)
                        .structGet(ts.objectType, 0)
                        .structGet(ts.vtableType, 2)
                        .i64Const(mask)
                        .op(WasmInstr.SimpleOp.I64_AND)
                        .i64Const(mask)
                        .op(WasmInstr.SimpleOp.I64_EQ)
                        .else_()
                        .i32Const(0)
                        .end();
                return true;
            }
            // General intersection: AND each member check
            for (int i = 0; i < intersectionTargets.size(); i++) {
                emitSingleTargetCheck(c, valLocal, intersectionTargets.get(i));
                if (i > 0) c.op(WasmInstr.SimpleOp.I32_AND);
            }
            return true;
        }
        if (target != null) {
            return emitSingleTargetCheck(c, valLocal, target);
        }
        return false;
    }

    /**
     * Emits a nominal class/interface {@code is} check by {@code typeId} (for descriptor-driven
     * {@code is}/{@code as}).
     */
    public boolean emitNominalIsCheckById(WasmCodeBuilder c, int valLocal, String typeId) {
        if (typeId == null) {
            return false;
        }
        IfaceInfo ii = ifaceByTypeId(typeId);
        if (ii != null) {
            return emitSingleTargetCheck(
                    c,
                    valLocal,
                    new LoweringTargets.IsTarget(typeId, ClassShape.Kind.INTERFACE, null));
        }
        ClassInfo ci = classByTypeId(typeId);
        if (ci != null) {
            return emitSingleTargetCheck(
                    c, valLocal, new LoweringTargets.IsTarget(typeId, ClassShape.Kind.CLASS, null));
        }
        return false;
    }

    private boolean emitSingleTargetCheck(
            WasmCodeBuilder c, int valLocal, LoweringTargets.IsTarget target) {
        if (target.kind() == ClassShape.Kind.INTERFACE) {
            IfaceInfo ii = ifaceByTypeId(target.typeId());
            if (ii == null && target.jvmInternalName() != null)
                ii = ifaceByJvmName(target.jvmInternalName());
            if (ii == null) {
                c.i32Const(0);
                return true;
            }
            c.localGet(valLocal).refTest(ts.objectType).if_(WasmValType.I32);
            if (ii.ifaceIdx < 64) {
                c.localGet(valLocal)
                        .refCast(ts.objectType)
                        .structGet(ts.objectType, 0)
                        .structGet(ts.vtableType, 2)
                        .i64Const(1L << ii.ifaceIdx)
                        .op(WasmInstr.SimpleOp.I64_AND)
                        .i64Const(0L)
                        .op(WasmInstr.SimpleOp.I64_NE);
            } else {
                c.localGet(valLocal)
                        .refCast(ts.objectType)
                        .structGet(ts.objectType, 0)
                        .structGet(ts.vtableType, 3)
                        .refAsNonNull()
                        .i32Const(ii.ifaceIdx / 64)
                        .arrayGet(ts.i64ConstArrType)
                        .i64Const(1L << (ii.ifaceIdx % 64))
                        .op(WasmInstr.SimpleOp.I64_AND)
                        .i64Const(0L)
                        .op(WasmInstr.SimpleOp.I64_NE);
            }
            c.else_().i32Const(0).end();
            return true;
        }
        ClassInfo ci = classByTypeId(target.typeId());
        if (ci == null && target.jvmInternalName() != null)
            ci = classByJvmName(target.jvmInternalName());
        if (ci == null) {
            c.i32Const(0);
            return true;
        }
        c.localGet(valLocal).refTest(ci.structTypeIdx);
        return true;
    }
}
