package org.babblelang.backend.nativecpp;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.NominalRefTypes;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.nativecpp.CppProgramLinker.FunctionEntry;
import org.babblelang.backend.nativecpp.CppProgramLinker.ModuleEntry;
import org.babblelang.backend.nativecpp.CppTypes.BorrowFlavor;
import org.babblelang.backend.nativecpp.CppTypes.CppType;
import org.babblelang.common.ClassShape;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirConstructor;
import org.babblelang.ir.hir.HirEnumInfo;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirInterface;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirVar;

/**
 * Closed-world native C++17 object, {@code <= 32} B POD {@code record}, {@code interface} {@code
 * $ITable}, and runtime {@code BabbleTypeDesc} model ({@code BIP050-I2}, {@code BIP050-D2}, {@code
 * BIP050-D3}, {@code BIP050-D5}).
 */
final class CppObjectModel implements CppTypes.TypeResolver {

    record FieldInfo(
            int memberIndex,
            String name,
            String cppName,
            CppType type,
            Capability cap,
            boolean mutable,
            boolean needsDefFlag) {}

    record CaptureFieldInfo(
            HirVar var, String cppName, CppType storageType, boolean isCell, boolean isOuter) {}

    record CtorInfo(
            int index,
            HirConstructor hir,
            List<HirParam> params,
            List<CppType> paramTypes,
            boolean hasOptMask,
            String cppName,
            CppType returnType) {}

    record ITableSlot(
            int slotIdx,
            String slotKey,
            String memberName,
            int overloadAltIndex,
            LoweringTargets.FunctionSignature sig,
            CppType returnType,
            List<CppType> paramTypes,
            boolean hasOptMask,
            LoweringTargets.UnboxedCompanionSpec unboxedCompanion,
            String cppFieldName) {}

    static final class IfaceInfo {
        final int ifaceId;
        final ModuleEntry mod;
        final HirInterface hir;
        final String babbleTypeId;
        final String jvmName;
        final String itableStructName;
        final String classValName;
        final String staticInitFnName;
        final List<ITableSlot> slots = new ArrayList<>();
        final Map<String, ITableSlot> slotByKey = new LinkedHashMap<>();
        final Set<String> allSuperIfaceIds = new LinkedHashSet<>();
        final Map<String, String> staticFieldGlobals = new LinkedHashMap<>();
        final Map<String, CppType> staticFieldTypes = new LinkedHashMap<>();

        IfaceInfo(int ifaceId, ModuleEntry mod, HirInterface hir) {
            this.ifaceId = ifaceId;
            this.mod = mod;
            this.hir = hir;
            this.babbleTypeId = hir.typeId();
            this.jvmName = hir.jvmName();
            String clean = CppNameMangler.sanitize(hir.displayName());
            this.itableStructName = "ITable_m" + mod.index + "_i" + hir.id() + "_" + clean;
            this.classValName = "g_ifaceval_m" + mod.index + "_i" + hir.id() + "_" + clean;
            this.staticInitFnName = "iface_sinit_m" + mod.index + "_i" + hir.id() + "_" + clean;
        }
    }

    static final class ClassInfo {
        final int runtimeTypeId;
        final ModuleEntry mod;
        final HirClass hir;
        final ClassShape shape;
        final String babbleTypeId;
        final String jvmName;
        final String structName;
        final String podStructName; // non-null iff isPodRecord
        final boolean isPodRecord;
        final boolean acyclic;
        final boolean copyableValue;
        final String classValName;
        final String staticInitFnName;
        final String objectSingletonName;
        final String objectInitFnName;

        final List<FieldInfo> fields = new ArrayList<>();
        final Map<Integer, FieldInfo> fieldByMemberIdx = new LinkedHashMap<>();
        final Map<String, FieldInfo> fieldByName = new LinkedHashMap<>();
        final List<CaptureFieldInfo> captures = new ArrayList<>();
        final Map<Integer, CaptureFieldInfo> captureByVarId = new LinkedHashMap<>();
        final List<CtorInfo> ctors = new ArrayList<>();
        final Set<IfaceInfo> implementedIfaces = new LinkedHashSet<>();
        long[] ifaceWords = new long[0];

        final Map<String, String> staticFieldGlobals = new LinkedHashMap<>();
        final Map<String, CppType> staticFieldTypes = new LinkedHashMap<>();

        // Enum metadata (populated when hir.isEnum())
        String enumInitFnName;
        String enumConstArrayName;
        String enumValuesListName;
        CppType enumValueCppType = CppTypes.UNIT;

        ClassInfo(
                int runtimeTypeId,
                ModuleEntry mod,
                HirClass hir,
                boolean isPodRecord,
                boolean acyclic,
                boolean copyableValue) {
            this.runtimeTypeId = runtimeTypeId;
            this.mod = mod;
            this.hir = hir;
            this.shape = hir.shape();
            this.babbleTypeId = hir.typeId();
            this.jvmName = hir.jvmName();
            this.isPodRecord = isPodRecord;
            this.acyclic = acyclic;
            this.copyableValue = copyableValue;
            String clean = CppNameMangler.sanitize(hir.displayName());
            String tag = "m" + mod.index + "_c" + hir.id() + "_" + clean;
            this.structName = "Cls_" + tag;
            this.podStructName = isPodRecord ? "Pod_" + tag : null;
            this.classValName = "g_clsval_" + tag;
            this.staticInitFnName = "cls_sinit_" + tag;
            this.objectSingletonName = hir.isObject() ? "g_obj_" + tag : null;
            this.objectInitFnName = hir.isObject() ? "obj_init_" + tag : null;
            if (hir.isEnum()) {
                this.enumInitFnName = "enum_init_" + tag;
                this.enumConstArrayName = "g_enum_consts_" + tag;
                this.enumValuesListName = "g_enum_list_" + tag;
            }
        }

        CppType instanceType(Capability cap, BorrowFlavor borrow, boolean nullable) {
            if (isPodRecord && !nullable) {
                return new CppType.PodRecord(
                        runtimeTypeId, babbleTypeId, podStructName, structName);
            }
            Capability effCap = cap;
            if (hir.isObject() && borrow == BorrowFlavor.NONE) {
                effCap = acyclic ? Capability.CONST_SHARED : Capability.MUT_SHARED;
            }
            return CppType.HeapRef.userType(
                    runtimeTypeId,
                    babbleTypeId,
                    structName,
                    effCap,
                    borrow,
                    nullable,
                    acyclic,
                    copyableValue);
        }
    }

    final List<IfaceInfo> allIfaces = new ArrayList<>();
    final List<ClassInfo> allClasses = new ArrayList<>();
    private final Map<Long, IfaceInfo> ifaceByModAndId = new HashMap<>();
    private final Map<String, IfaceInfo> ifaceByTypeId = new HashMap<>();
    private final Map<String, IfaceInfo> ifaceByJvm = new HashMap<>();
    private final Map<Long, ClassInfo> classByModAndId = new HashMap<>();
    private final Map<String, ClassInfo> classByTypeId = new HashMap<>();
    private final Map<String, ClassInfo> classByJvm = new HashMap<>();
    private final Map<Long, ClassInfo> staticFnOwnerClass = new HashMap<>();
    private final Map<Long, IfaceInfo> staticFnOwnerIface = new HashMap<>();
    private final Map<String, LoweringTargets.TypeHierarchyInfo> mergedHierarchies =
            new LinkedHashMap<>();

    CppObjectModel() {}

    private static long key(int modIdx, int id) {
        return (((long) modIdx) << 32) | (id & 0xFFFFFFFFL);
    }

    private static String stripJvmDesc(String desc) {
        if (desc != null && desc.startsWith("L") && desc.endsWith(";")) {
            return desc.substring(1, desc.length() - 1);
        }
        return desc;
    }

    ClassInfo classInModule(int modIdx, int classId) {
        return classByModAndId.get(key(modIdx, classId));
    }

    ClassInfo classByTypeId(String typeId) {
        return typeId != null ? classByTypeId.get(typeId) : null;
    }

    ClassInfo classByJvmName(String jvmName) {
        if (jvmName == null) return null;
        if (jvmName.startsWith(NominalRefTypes.CLASS_PREFIX) && jvmName.endsWith(";")) {
            String tid =
                    jvmName.substring(NominalRefTypes.CLASS_PREFIX.length(), jvmName.length() - 1);
            return classByTypeId.get(tid);
        }
        return classByJvm.get(stripJvmDesc(jvmName));
    }

    IfaceInfo ifaceInModule(int modIdx, int ifaceId) {
        return ifaceByModAndId.get(key(modIdx, ifaceId));
    }

    IfaceInfo ifaceByTypeId(String typeId) {
        return typeId != null ? ifaceByTypeId.get(typeId) : null;
    }

    IfaceInfo ifaceByJvmName(String jvmName) {
        if (jvmName == null) return null;
        if (jvmName.startsWith(NominalRefTypes.INTERFACE_PREFIX) && jvmName.endsWith(";")) {
            String tid =
                    jvmName.substring(
                            NominalRefTypes.INTERFACE_PREFIX.length(), jvmName.length() - 1);
            return ifaceByTypeId.get(tid);
        }
        return ifaceByJvm.get(stripJvmDesc(jvmName));
    }

    ClassInfo staticOwnerClassForFn(int modIdx, int fnId) {
        return staticFnOwnerClass.get(key(modIdx, fnId));
    }

    IfaceInfo staticOwnerIfaceForFn(int modIdx, int fnId) {
        return staticFnOwnerIface.get(key(modIdx, fnId));
    }

    @Override
    public CppType resolveByTypeId(
            String typeId, Capability cap, BorrowFlavor borrow, boolean nullable) {
        if (typeId == null) return null;
        ClassInfo ci = classByTypeId.get(typeId);
        if (ci != null) {
            return ci.instanceType(cap, borrow, nullable);
        }
        IfaceInfo ii = ifaceByTypeId.get(typeId);
        if (ii != null) {
            return nullable ? CppTypes.ANY : CppTypes.ANY_NON_NULL;
        }
        return null;
    }

    @Override
    public CppType resolveByJvmDescriptor(
            String jvmDesc, Capability cap, BorrowFlavor borrow, boolean nullable) {
        if (jvmDesc == null) return null;
        ClassInfo ci = classByJvmName(jvmDesc);
        if (ci != null) {
            return ci.instanceType(cap, borrow, nullable);
        }
        IfaceInfo ii = ifaceByJvmName(jvmDesc);
        if (ii != null) {
            return nullable ? CppTypes.ANY : CppTypes.ANY_NON_NULL;
        }
        return null;
    }

    CppTypes.TypeResolver forModule(ModuleEntry me) {
        return new CppTypes.TypeResolver() {
            @Override
            public CppType resolveByTypeId(
                    String typeId, Capability cap, BorrowFlavor borrow, boolean nullable) {
                return CppObjectModel.this.resolveByTypeId(typeId, cap, borrow, nullable);
            }

            @Override
            public CppType resolveByJvmDescriptor(
                    String jvmDesc, Capability cap, BorrowFlavor borrow, boolean nullable) {
                return CppObjectModel.this.resolveByJvmDescriptor(jvmDesc, cap, borrow, nullable);
            }

            @Override
            public CppType resolveClassInCurrentModule(
                    int classId, Capability cap, BorrowFlavor borrow, boolean nullable) {
                ClassInfo ci = classInModule(me.index, classId);
                return ci != null ? ci.instanceType(cap, borrow, nullable) : null;
            }

            @Override
            public CppType resolveDynamicCtorCall(
                    HirExpr.DynamicCall dc, Capability cap, BorrowFlavor borrow, boolean nullable) {
                HirExpr cal = dc.callee();
                while (cal instanceof HirExpr.Narrow n) cal = n.operand();
                Integer cid = null;
                if (cal instanceof HirExpr.ClassExpr ce) {
                    cid = ce.classId();
                } else if (cal instanceof HirExpr.VarRead vr) {
                    cid = me.localClassAliasVars.get(vr.var().id());
                } else if (cal instanceof HirExpr.NameRead nr) {
                    cid = me.topLevelClassBindings.get(nr.name());
                }
                if (cid != null) {
                    ClassInfo ci = classInModule(me.index, cid);
                    if (ci != null && !ci.hir.isObject() && !ci.hir.isEnum()) {
                        return ci.instanceType(cap, borrow, nullable);
                    }
                }
                return null;
            }
        };
    }

    void discoverAll(List<ModuleEntry> modules) {
        for (ModuleEntry me : modules) {
            HirModule hir = me.input.hir();
            mergedHierarchies.putAll(hir.typeHierarchies());
            for (HirInterface hi : hir.interfaces().values()) {
                IfaceInfo ii = new IfaceInfo(allIfaces.size(), me, hi);
                allIfaces.add(ii);
                ifaceByModAndId.put(key(me.index, hi.id()), ii);
                if (ii.babbleTypeId != null) {
                    ifaceByTypeId.putIfAbsent(ii.babbleTypeId, ii);
                }
                if (ii.jvmName != null) {
                    ifaceByJvm.putIfAbsent(stripJvmDesc(ii.jvmName), ii);
                }
            }
            for (HirClass hc : hir.classes().values()) {
                boolean pod = qualifiesAsPodRecord(hc);
                boolean hasCellCap =
                        hc.params().stream().anyMatch(p -> p.var() != null && p.var().cell())
                                || hc.declaredVars().stream().anyMatch(HirVar::cell);
                boolean acyclic =
                        (hc.acyclic() && !hasCellCap) || hc.shape().isValue() || hc.isEnum();
                boolean copyable = hc.shape().isValue() || hc.isEnum();
                int rtid = 64 + allClasses.size();
                ClassInfo ci = new ClassInfo(rtid, me, hc, pod, acyclic, copyable);
                allClasses.add(ci);
                classByModAndId.put(key(me.index, hc.id()), ci);
                if (ci.babbleTypeId != null) {
                    classByTypeId.putIfAbsent(ci.babbleTypeId, ci);
                }
                if (ci.jvmName != null) {
                    classByJvm.putIfAbsent(stripJvmDesc(ci.jvmName), ci);
                }
            }
        }
    }

    private static boolean hasInternalMethodCaptures(HirClass hc) {
        for (HirParam p : hc.params()) {
            if (p.var() != null && (p.var().cell() || p.var().capturedByValue())) {
                return true;
            }
        }
        for (HirVar dv : hc.declaredVars()) {
            if (dv.cell() || dv.capturedByValue()) {
                return true;
            }
        }
        for (HirConstructor ctor : hc.constructors()) {
            for (HirParam p : ctor.params()) {
                if (p.var() != null && (p.var().cell() || p.var().capturedByValue())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean qualifiesAsPodRecord(HirClass hc) {
        if (!hc.shape().isValue()
                || hc.isEnum()
                || hc.isObject()
                || !hc.fastRecord()
                || !hc.capturedVars().isEmpty()
                || hasInternalMethodCaptures(hc)
                || hc.constructors().size() > 1) {
            return false;
        }
        ClassShape shape = hc.shape();
        PrimitiveKind[] kinds = hc.memberKinds();
        int offset = 0;
        int maxAlign = 1;
        for (int m = 0; m < shape.memberCount(); m++) {
            if (shape.isMethod(m)) {
                continue;
            }
            PrimitiveKind k = m < kinds.length ? kinds[m] : PrimitiveKind.NONE;
            if (!k.isPrimitive()) {
                return false;
            }
            int sz = CppTypes.scalarByteSize(k);
            maxAlign = Math.max(maxAlign, sz);
            offset = (offset + (sz - 1)) & ~(sz - 1);
            offset += sz;
        }
        int totalAligned = (offset + (maxAlign - 1)) & ~(maxAlign - 1);
        return totalAligned <= 32;
    }

    void resolveLayoutsAndITables() {
        int ifaceWordCount = (allIfaces.size() + 63) >>> 6;

        // 1. Interface super-hierarchy & $ITable slot layouts
        for (IfaceInfo ii : allIfaces) {
            LoweringTargets.TypeHierarchyInfo thi =
                    ii.babbleTypeId != null ? mergedHierarchies.get(ii.babbleTypeId) : null;
            if (thi != null && thi.allBabbleInterfaceIds() != null) {
                ii.allSuperIfaceIds.addAll(thi.allBabbleInterfaceIds());
            }
            if (ii.babbleTypeId != null) {
                ii.allSuperIfaceIds.add(ii.babbleTypeId);
            }
            buildInterfaceSlots(ii, thi);
            populateStaticFields(
                    ii.hir.shape(),
                    "g_istatic_m" + ii.mod.index + "_i" + ii.hir.id(),
                    ii.staticFieldGlobals,
                    ii.staticFieldTypes);
        }

        // 2. Class fields, captures, constructors, enum backing types, and interface bitsets
        for (ClassInfo ci : allClasses) {
            HirClass hc = ci.hir;
            ClassShape shape = ci.shape;
            populateStaticFields(
                    shape,
                    "g_cstatic_m" + ci.mod.index + "_c" + hc.id(),
                    ci.staticFieldGlobals,
                    ci.staticFieldTypes);

            if (hc.isEnum() && hc.enumInfo() != null && hc.enumInfo().hasValue()) {
                HirEnumInfo ei = hc.enumInfo();
                if (ei.valueKind().isPrimitive()) {
                    ci.enumValueCppType = new CppType.Scalar(ei.valueKind());
                } else {
                    ci.enumValueCppType =
                            CppTypes.fromDescriptorAndChecked(
                                    null,
                                    ei.valueJvmDesc(),
                                    true,
                                    this,
                                    Capability.CONST_SHARED,
                                    BorrowFlavor.NONE);
                }
            }

            if (!hc.isEnum()) {
                for (int m = 0; m < shape.memberCount(); m++) {
                    if (shape.isMethod(m)) {
                        continue;
                    }
                    String mName = shape.member(m);
                    PrimitiveKind pk =
                            m < hc.memberKinds().length ? hc.memberKinds()[m] : PrimitiveKind.NONE;
                    Capability fCap = hc.memberCapability(m);
                    CppType fType;
                    if (pk.isPrimitive()) {
                        fType = new CppType.Scalar(pk);
                    } else {
                        String mChecked = shape.memberType(m);
                        String mNom = hc.memberNominalDescriptor(m);
                        boolean allowNull =
                                mChecked == null
                                        || !mChecked.startsWith("instance|")
                                        || shape.isMutable(m)
                                        || !hc.allDefFieldsFinalSafe();
                        fType =
                                CppTypes.fromDescriptorAndChecked(
                                        mChecked, mNom, allowNull, this, fCap, BorrowFlavor.NONE);
                        if (fType instanceof CppType.UnitType) {
                            fType = CppTypes.ANY;
                        }
                    }
                    boolean mutable = shape.isMutable(m);
                    boolean needsDef = !hc.allDefFieldsFinalSafe() && !ci.isPodRecord;
                    FieldInfo fi =
                            new FieldInfo(
                                    m,
                                    mName,
                                    "f_" + m + "_" + CppNameMangler.sanitize(mName),
                                    fType,
                                    fCap,
                                    mutable,
                                    needsDef);
                    ci.fields.add(fi);
                    ci.fieldByMemberIdx.put(m, fi);
                    ci.fieldByName.put(mName, fi);
                }
            }

            Set<Integer> seenCapIds = new LinkedHashSet<>();
            for (HirVar cv : hc.capturedVars()) {
                if (!seenCapIds.add(cv.id())) continue;
                CppType baseT = resolveVarPayloadType(ci.mod, cv);
                CaptureFieldInfo cfi =
                        new CaptureFieldInfo(
                                cv,
                                "cap_" + cv.id() + "_" + CppNameMangler.sanitize(cv.name()),
                                baseT,
                                cv.cell(),
                                true);
                ci.captures.add(cfi);
                ci.captureByVarId.put(cv.id(), cfi);
            }
            List<HirVar> internalCand = new ArrayList<>();
            for (HirParam p : hc.params()) {
                if (p.var() != null) internalCand.add(p.var());
            }
            internalCand.addAll(hc.declaredVars());
            for (HirConstructor ctor : hc.constructors()) {
                for (HirParam p : ctor.params()) {
                    if (p.var() != null) internalCand.add(p.var());
                }
                internalCand.addAll(ctor.declaredVars());
            }
            for (HirVar hv : internalCand) {
                if ("this".equals(hv.name())
                        || hv.kind() == org.babblelang.analysis.model.VariableKind.THIS) {
                    continue;
                }
                if ((hv.cell() || hv.capturedByValue()) && seenCapIds.add(hv.id())) {
                    CppType baseT = resolveVarPayloadType(ci.mod, hv);
                    CaptureFieldInfo cfi =
                            new CaptureFieldInfo(
                                    hv,
                                    "hcap_" + hv.id() + "_" + CppNameMangler.sanitize(hv.name()),
                                    baseT,
                                    hv.cell(),
                                    false);
                    ci.captures.add(cfi);
                    ci.captureByVarId.put(hv.id(), cfi);
                }
            }

            // Transitive implemented interfaces & bitset words
            LoweringTargets.TypeHierarchyInfo thi =
                    ci.babbleTypeId != null ? mergedHierarchies.get(ci.babbleTypeId) : null;
            if (thi != null && thi.allBabbleInterfaceIds() != null) {
                for (String iid : thi.allBabbleInterfaceIds()) {
                    IfaceInfo ii = ifaceByTypeId.get(iid);
                    if (ii != null) {
                        ci.implementedIfaces.add(ii);
                    }
                }
            }
            for (String iJvm : hc.implementedJvmInterfaces()) {
                IfaceInfo ii = ifaceByJvmName(iJvm);
                if (ii != null) {
                    ci.implementedIfaces.add(ii);
                    for (String supId : ii.allSuperIfaceIds) {
                        IfaceInfo sup = ifaceByTypeId.get(supId);
                        if (sup != null) {
                            ci.implementedIfaces.add(sup);
                        }
                    }
                }
            }
            if (ifaceWordCount > 0 && !ci.implementedIfaces.isEmpty()) {
                ci.ifaceWords = new long[ifaceWordCount];
                for (IfaceInfo ii : ci.implementedIfaces) {
                    ci.ifaceWords[ii.ifaceId >>> 6] |= (1L << (ii.ifaceId & 63));
                }
            }

            // Constructors
            buildClassConstructors(ci);

            // Index static-method & static-block functions (and nested lambdas) for static `this`
            for (HirExpr s : hc.body()) {
                if (s instanceof HirExpr.Def d
                        && d.target() != null
                        && d.target().kind() == LoweringTargets.DefKind.STATIC) {
                    markStaticOwnerExpr(ci.mod, d.value(), ci, null);
                }
            }
            if (hc.staticBlock() != null) {
                for (HirExpr s : hc.staticBlock().body()) {
                    markStaticOwnerExpr(ci.mod, s, ci, null);
                }
            }
        }
        for (IfaceInfo ii : allIfaces) {
            for (HirExpr s : ii.hir.body()) {
                if (s instanceof HirExpr.Def d
                        && d.target() != null
                        && d.target().kind() == LoweringTargets.DefKind.STATIC) {
                    markStaticOwnerExpr(ii.mod, d.value(), null, ii);
                }
            }
        }
    }

    private void markStaticOwnerExpr(ModuleEntry mod, HirExpr e, ClassInfo ci, IfaceInfo ii) {
        if (e == null) return;
        switch (e) {
            case HirExpr.FunctionRef fr -> {
                long k = key(mod.index, fr.functionId());
                boolean added =
                        ci != null
                                ? staticFnOwnerClass.putIfAbsent(k, ci) == null
                                : staticFnOwnerIface.putIfAbsent(k, ii) == null;
                if (added) {
                    HirFunction hf = mod.input.hir().functions().get(fr.functionId());
                    if (hf != null) {
                        for (HirParam p : hf.params()) {
                            markStaticOwnerExpr(mod, p.defaultValue(), ci, ii);
                        }
                        for (HirExpr b : hf.body()) {
                            markStaticOwnerExpr(mod, b, ci, ii);
                        }
                    }
                }
            }
            case HirExpr.Def d -> markStaticOwnerExpr(mod, d.value(), ci, ii);
            case HirExpr.Block b ->
                    b.statements().forEach(s -> markStaticOwnerExpr(mod, s, ci, ii));
            case HirExpr.If i -> {
                markStaticOwnerExpr(mod, i.cond(), ci, ii);
                markStaticOwnerExpr(mod, i.thenBranch(), ci, ii);
                markStaticOwnerExpr(mod, i.elseBranch(), ci, ii);
            }
            case HirExpr.MakeOverloadSet mos ->
                    mos.operands().forEach(a -> markStaticOwnerExpr(mod, a, ci, ii));
            default -> {}
        }
    }

    private void populateStaticFields(
            ClassShape shape,
            String prefix,
            Map<String, String> globalsOut,
            Map<String, CppType> typesOut) {
        if (shape == null) return;
        for (int s = 0; s < shape.staticCount(); s++) {
            String sName = shape.staticMember(s);
            String sDesc = shape.staticType(s);
            CppType st =
                    sDesc != null
                            ? CppTypes.fromDescriptorAndChecked(
                                    sDesc,
                                    null,
                                    true,
                                    this,
                                    Capability.MUT_SHARED,
                                    BorrowFlavor.NONE)
                            : CppTypes.ANY;
            if (st instanceof CppType.UnitType) {
                st = CppTypes.ANY;
            }
            globalsOut.put(sName, prefix + "_" + s + "_" + CppNameMangler.sanitize(sName));
            typesOut.put(sName, st);
        }
    }

    CppType resolveVarPayloadType(ModuleEntry mod, HirVar v) {
        if (v.primitiveKind().isPrimitive()) {
            return new CppType.Scalar(v.primitiveKind());
        }
        if (mod.inferredOptVars.containsKey(v.id())) {
            return new CppType.OptScalar(mod.inferredOptVars.get(v.id()));
        }
        CppType hint = mod.inferredVarTypes.get(v.id());
        if (hint != null && !(hint instanceof CppType.UnitType)) {
            if (v.cell() && hint instanceof CppType.HeapRef hr) {
                return hr.withCapAndBorrow(
                        hr.copyableValue() ? Capability.CONST_SHARED : Capability.MUT_SHARED,
                        BorrowFlavor.NONE);
            }
            return hint;
        }
        return CppTypes.ANY;
    }

    private void buildInterfaceSlots(IfaceInfo ii, LoweringTargets.TypeHierarchyInfo thi) {
        if (thi == null || thi.interfaceMembers() == null) {
            return;
        }
        for (Map.Entry<String, LoweringTargets.MemberSpec> e : thi.interfaceMembers().entrySet()) {
            String mName = e.getKey();
            LoweringTargets.MemberSpec ms = e.getValue();
            if (!ms.callable()) {
                continue;
            }
            if (ms.isOverloaded()) {
                List<LoweringTargets.FunctionSignature> ovSigs = ms.overloadSignatures();
                for (int a = 0; a < ovSigs.size(); a++) {
                    String slotKey = mName + "$" + a;
                    addITableSlot(ii, slotKey, mName, a, ovSigs.get(a), null);
                }
            } else if (ms.declaredSignature() != null) {
                addITableSlot(ii, mName, mName, -1, ms.declaredSignature(), null);
                LoweringTargets.UnboxedCompanionSpec comp = ms.unboxedCompanion();
                if (comp != null && canResolveCompanionRecords(comp)) {
                    addITableSlot(
                            ii,
                            mName + LoweringTargets.UnboxedCompanionSpec.SUFFIX,
                            mName,
                            -1,
                            comp.unboxedSignature(),
                            comp);
                }
            }
        }
    }

    private boolean canResolveCompanionRecords(LoweringTargets.UnboxedCompanionSpec comp) {
        for (LoweringTargets.UnboxParamLayout up : comp.paramLayouts()) {
            if (up != null && classByTypeId(up.recordTypeId()) == null) {
                return false;
            }
        }
        return true;
    }

    private void addITableSlot(
            IfaceInfo ii,
            String slotKey,
            String memberName,
            int overloadAltIdx,
            LoweringTargets.FunctionSignature sig,
            LoweringTargets.UnboxedCompanionSpec companion) {
        CppType retT = signatureReturnType(sig);
        List<CppType> pTypes = new ArrayList<>(sig.parameterKinds().length);
        for (int i = 0; i < sig.parameterKinds().length; i++) {
            pTypes.add(signatureParamType(sig, i));
        }
        boolean hasOptMask = companion == null && sig.optionalCount() > 0;
        int idx = ii.slots.size();
        String cppField = "m_" + idx + "_" + CppNameMangler.sanitize(slotKey);
        ITableSlot slot =
                new ITableSlot(
                        idx,
                        slotKey,
                        memberName,
                        overloadAltIdx,
                        sig,
                        retT,
                        List.copyOf(pTypes),
                        hasOptMask,
                        companion,
                        cppField);
        ii.slots.add(slot);
        ii.slotByKey.put(slotKey, slot);
    }

    CppType signatureReturnType(LoweringTargets.FunctionSignature sig) {
        if (sig.returnKind().isPrimitive()) {
            return new CppType.Scalar(sig.returnKind());
        }
        String rDesc = sig.returnJvmDescriptor();
        if ("V".equals(rDesc)) {
            return CppTypes.UNIT;
        }
        // Interface slots use nullable/shared heap return representation so any implementer can
        // return null or a concrete value without representation mismatch.
        CppType t =
                CppTypes.parseJvmDescriptor(
                        rDesc, true, this, Capability.MUT_SHARED, BorrowFlavor.NONE);
        return (t == null || t instanceof CppType.UnitType) ? CppTypes.ANY : t;
    }

    CppType signatureParamType(LoweringTargets.FunctionSignature sig, int idx) {
        PrimitiveKind pk = sig.parameterKinds()[idx];
        if (pk.isPrimitive()) {
            return new CppType.Scalar(pk);
        }
        String pDesc = sig.parameterJvmDescriptor(idx);
        CppType t =
                CppTypes.parseJvmDescriptor(
                        pDesc, true, this, Capability.MUT_SHARED, BorrowFlavor.NONE);
        return (t == null || t instanceof CppType.UnitType) ? CppTypes.ANY : t;
    }

    private void buildClassConstructors(ClassInfo ci) {
        HirClass hc = ci.hir;
        if (hc.isEnum()) {
            return;
        }
        CppType ctorRet;
        if (ci.isPodRecord) {
            ctorRet =
                    new CppType.PodRecord(
                            ci.runtimeTypeId, ci.babbleTypeId, ci.podStructName, ci.structName);
        } else if (hc.isObject()) {
            ctorRet = ci.instanceType(Capability.MUT_SHARED, BorrowFlavor.NONE, false);
        } else if (ci.copyableValue) {
            ctorRet = ci.instanceType(Capability.CONST_SHARED, BorrowFlavor.NONE, false);
        } else {
            ctorRet = ci.instanceType(Capability.MUT_UNIQUE, BorrowFlavor.NONE, false);
        }

        List<HirConstructor> hirCtors = hc.constructors();
        if (hirCtors.isEmpty()) {
            List<HirParam> params = hc.params();
            List<CppType> pTypes = resolveCtorParamTypes(ci, params);
            boolean hasOpt = params.stream().anyMatch(p -> p.defaultValue() != null);
            String fnName =
                    "ctor_m"
                            + ci.mod.index
                            + "_c"
                            + hc.id()
                            + "_0_"
                            + CppNameMangler.sanitize(hc.displayName());
            ci.ctors.add(new CtorInfo(0, null, params, pTypes, hasOpt, fnName, ctorRet));
            return;
        }
        for (HirConstructor ctor : hirCtors) {
            List<HirParam> params = ctor.params();
            List<CppType> pTypes = resolveCtorParamTypes(ci, params);
            boolean hasOpt = params.stream().anyMatch(p -> p.defaultValue() != null);
            String fnName =
                    "ctor_m"
                            + ci.mod.index
                            + "_c"
                            + hc.id()
                            + "_"
                            + ctor.index()
                            + "_"
                            + CppNameMangler.sanitize(hc.displayName());
            ci.ctors.add(new CtorInfo(ctor.index(), ctor, params, pTypes, hasOpt, fnName, ctorRet));
        }
    }

    private List<CppType> resolveCtorParamTypes(ClassInfo ci, List<HirParam> params) {
        List<CppType> out = new ArrayList<>(params.size());
        for (HirParam p : params) {
            if (p.memberIndex() >= 0 && ci.fieldByMemberIdx.containsKey(p.memberIndex())) {
                out.add(ci.fieldByMemberIdx.get(p.memberIndex()).type());
            } else {
                boolean allowNull =
                        (p.defaultValue() != null
                                        && !CppTypes.exprGuaranteesNonNull(p.defaultValue()))
                                || (p.var() != null
                                        && ci.mod.nullableVarIds.contains(p.var().id()));
                CppType pt = CppTypes.fromParam(p, this, allowNull);
                if (pt instanceof CppType.HeapRef hr && hr.isRawPointer()) {
                    // Constructor params stored or used inside init keep owned/shared handle
                    pt =
                            hr.withCapAndBorrow(
                                    p.capability().isConst()
                                            ? Capability.CONST_SHARED
                                            : Capability.MUT_SHARED,
                                    BorrowFlavor.NONE);
                }
                out.add(pt);
            }
        }
        return Collections.unmodifiableList(out);
    }

    void emitStructsAndGlobals(StringBuilder sb) {
        if (allClasses.isEmpty() && allIfaces.isEmpty()) {
            return;
        }
        // 1. Forward declarations
        for (ClassInfo ci : allClasses) {
            if (ci.isPodRecord) {
                sb.append("struct ").append(ci.podStructName).append(";\n");
            }
            sb.append("struct ").append(ci.structName).append(";\n");
        }
        for (IfaceInfo ii : allIfaces) {
            sb.append("struct ").append(ii.itableStructName).append(";\n");
        }
        sb.append('\n');

        // 2. <= 32B POD record value structs (topologically ordered so nested POD fields precede
        // outer structs, though POD records contain only primitive scalars so all are independent!)
        for (ClassInfo ci : allClasses) {
            if (!ci.isPodRecord) continue;
            sb.append("struct ").append(ci.podStructName).append(" {\n");
            for (FieldInfo fi : ci.fields) {
                sb.append("    ")
                        .append(fi.type().cppName())
                        .append(' ')
                        .append(fi.cppName())
                        .append('{')
                        .append(fi.type().defaultInitExpr())
                        .append("};\n");
            }
            sb.append("    bool operator==(const ")
                    .append(ci.podStructName)
                    .append("& o) const noexcept {\n");
            if (ci.fields.isEmpty()) {
                sb.append("        (void)o; return true;\n");
            } else {
                sb.append("        return ");
                for (int i = 0; i < ci.fields.size(); i++) {
                    if (i > 0) sb.append(" && ");
                    FieldInfo fi = ci.fields.get(i);
                    PrimitiveKind pk = ((CppType.Scalar) fi.type()).kind();
                    if (pk == PrimitiveKind.DOUBLE) {
                        sb.append("babble::bb_f64_total_cmp(")
                                .append(fi.cppName())
                                .append(", o.")
                                .append(fi.cppName())
                                .append(") == 0");
                    } else if (pk == PrimitiveKind.FLOAT) {
                        sb.append("babble::bb_f32_total_cmp(")
                                .append(fi.cppName())
                                .append(", o.")
                                .append(fi.cppName())
                                .append(") == 0");
                    } else {
                        sb.append(fi.cppName()).append(" == o.").append(fi.cppName());
                    }
                }
                sb.append(";\n");
            }
            sb.append("    }\n");
            sb.append("    bool operator!=(const ")
                    .append(ci.podStructName)
                    .append("& o) const noexcept { return !(*this == o); }\n");
            sb.append("};\n\n");
        }

        // 3. Heap class/record/object/enum structs (topologically emit any class embedding a
        // PodRecord after step 2, which is already complete!)
        for (ClassInfo ci : allClasses) {
            sb.append("struct ").append(ci.structName).append(" {\n");
            sb.append("    static constexpr bool kIsAcyclic = ")
                    .append(ci.acyclic ? "true" : "false")
                    .append(";\n");
            sb.append("    babble::BabbleHeader hdr;\n");
            if (ci.hir.isEnum()) {
                sb.append("    babble::RcStr enum_name;\n");
                sb.append("    int32_t enum_ordinal{0};\n");
                if (ci.hir.enumInfo() != null && ci.hir.enumInfo().hasValue()) {
                    sb.append("    ")
                            .append(ci.enumValueCppType.cppName())
                            .append(" enum_value{")
                            .append(ci.enumValueCppType.defaultInitExpr())
                            .append("};\n");
                }
            } else {
                for (FieldInfo fi : ci.fields) {
                    sb.append("    ")
                            .append(fi.type().cppName())
                            .append(' ')
                            .append(fi.cppName())
                            .append('{')
                            .append(fi.type().defaultInitExpr())
                            .append("};\n");
                    if (fi.needsDefFlag()) {
                        sb.append("    bool ").append(fi.cppName()).append("_def{false};\n");
                    }
                }
                for (CaptureFieldInfo cfi : ci.captures) {
                    String capType =
                            cfi.isCell()
                                    ? "babble::mut_shared_ptr<babble::BabbleCell<"
                                            + cfi.storageType().cppName()
                                            + ">>"
                                    : cfi.storageType().cppName();
                    sb.append("    ")
                            .append(capType)
                            .append(' ')
                            .append(cfi.cppName())
                            .append("{};\n");
                }
            }
            if (ci.isPodRecord) {
                sb.append("    ").append(ci.podStructName).append(" to_pod() const noexcept {\n");
                sb.append("        return ").append(ci.podStructName).append("{");
                for (int i = 0; i < ci.fields.size(); i++) {
                    if (i > 0) sb.append(", ");
                    sb.append(ci.fields.get(i).cppName());
                }
                sb.append("};\n    }\n");
                sb.append("    static babble::shared_ptr<const ")
                        .append(ci.structName)
                        .append("> box(const ")
                        .append(ci.podStructName)
                        .append("& p) {\n");
                sb.append("        auto* b = babble::bb_alloc_raw<")
                        .append(ci.structName)
                        .append(">(")
                        .append(ci.runtimeTypeId)
                        .append(");\n");
                for (FieldInfo fi : ci.fields) {
                    sb.append("        b->")
                            .append(fi.cppName())
                            .append(" = p.")
                            .append(fi.cppName())
                            .append(";\n");
                }
                sb.append("        return babble::shared_ptr<const ")
                        .append(ci.structName)
                        .append(">::adopt(b);\n    }\n");
                sb.append("    static babble::BabbleAny box_any(const ")
                        .append(ci.podStructName)
                        .append("& p) {\n");
                sb.append("        return babble::BabbleAny(box(p));\n    }\n");
            }
            sb.append("};\n\n");
        }

        // 4. $ITable structs
        for (IfaceInfo ii : allIfaces) {
            sb.append("struct ").append(ii.itableStructName).append(" {\n");
            for (ITableSlot slot : ii.slots) {
                sb.append("    ")
                        .append(slot.returnType().cppName())
                        .append(" (*")
                        .append(slot.cppFieldName())
                        .append(")(const babble::BabbleHeader*");
                for (CppType pt : slot.paramTypes()) {
                    sb.append(", ").append(pt.cppName());
                }
                if (slot.hasOptMask()) {
                    sb.append(", uint64_t");
                }
                sb.append(");\n");
            }
            sb.append("};\n\n");
        }

        // 5. Class/interface static globals, singleton globals, enum globals, and BabbleClassVal
        // singletons
        for (IfaceInfo ii : allIfaces) {
            sb.append("static uint8_t ").append(ii.staticInitFnName).append("_state = 0;\n");
            for (Map.Entry<String, String> se : ii.staticFieldGlobals.entrySet()) {
                CppType st = ii.staticFieldTypes.get(se.getKey());
                sb.append("static ")
                        .append(st.cppName())
                        .append(' ')
                        .append(se.getValue())
                        .append(" = ")
                        .append(st.defaultInitExpr())
                        .append(";\n");
                sb.append("static bool ").append(se.getValue()).append("_def = false;\n");
            }
        }
        for (ClassInfo ci : allClasses) {
            sb.append("static uint8_t ").append(ci.staticInitFnName).append("_state = 0;\n");
            for (Map.Entry<String, String> se : ci.staticFieldGlobals.entrySet()) {
                CppType st = ci.staticFieldTypes.get(se.getKey());
                sb.append("static ")
                        .append(st.cppName())
                        .append(' ')
                        .append(se.getValue())
                        .append(" = ")
                        .append(st.defaultInitExpr())
                        .append(";\n");
                sb.append("static bool ").append(se.getValue()).append("_def = false;\n");
            }
            if (ci.hir.isObject()) {
                CppType objT = ci.instanceType(Capability.MUT_SHARED, BorrowFlavor.NONE, true);
                sb.append("static uint8_t ").append(ci.objectInitFnName).append("_state = 0;\n");
                sb.append("static ")
                        .append(objT.cppName())
                        .append(' ')
                        .append(ci.objectSingletonName)
                        .append(" = ")
                        .append(objT.defaultInitExpr())
                        .append(";\n");
            }
            if (ci.hir.isEnum()) {
                int count = ci.hir.enumInfo() != null ? ci.hir.enumInfo().constants().size() : 0;
                sb.append("static uint8_t ").append(ci.enumInitFnName).append("_state = 0;\n");
                sb.append("static babble::shared_ptr<const ")
                        .append(ci.structName)
                        .append("> ")
                        .append(ci.enumConstArrayName)
                        .append('[')
                        .append(Math.max(1, count))
                        .append("];\n");
                sb.append("static babble::mut_shared_ptr<babble::BabbleList> ")
                        .append(ci.enumValuesListName)
                        .append(";\n");
            }
        }
        sb.append('\n');
    }

    FunctionEntry findMethodFunction(ClassInfo ci, String memberName, int overloadAltIndex) {
        if (overloadAltIndex >= 0) {
            List<Integer> ovs = ci.hir.overloadMethodFunctionIds().get(memberName);
            if (ovs != null && overloadAltIndex < ovs.size()) {
                return ci.mod.functions.get(ovs.get(overloadAltIndex));
            }
        }
        Integer fnId = ci.hir.methodFunctionIds().get(memberName);
        if (fnId != null) {
            return ci.mod.functions.get(fnId);
        }
        Integer unbId = ci.hir.unboxedMethodFunctionIds().get(memberName);
        if (unbId != null) {
            return ci.mod.functions.get(unbId);
        }
        return null;
    }

    FunctionEntry findClassOrDefaultMethod(
            ClassInfo ci,
            String memberName,
            int overloadAltIndex,
            LoweringTargets.FunctionSignature sig) {
        FunctionEntry own = findMethodFunction(ci, memberName, overloadAltIndex);
        if (own != null) {
            return own;
        }
        // Search implemented interfaces in reverse / specificity order for default method
        IfaceInfo bestIface = null;
        FunctionEntry bestFn = null;
        for (IfaceInfo cand : ci.implementedIfaces) {
            FunctionEntry fn = findInterfaceDefaultMethod(cand, memberName, overloadAltIndex, sig);
            if (fn == null) continue;
            if (bestIface == null
                    || (bestIface.babbleTypeId != null
                            && cand.allSuperIfaceIds.contains(bestIface.babbleTypeId))) {
                bestIface = cand;
                bestFn = fn;
            }
        }
        return bestFn;
    }

    FunctionEntry findInterfaceDefaultMethod(
            IfaceInfo ii,
            String memberName,
            int overloadAltIndex,
            LoweringTargets.FunctionSignature sig) {
        if (overloadAltIndex >= 0) {
            List<Integer> ovs = ii.hir.defaultOverloadFunctionIds().get(memberName);
            if (ovs != null && overloadAltIndex < ovs.size()) {
                return ii.mod.functions.get(ovs.get(overloadAltIndex));
            }
        }
        Integer fnId = ii.hir.defaultFunctionIds().get(memberName);
        if (fnId != null) {
            return ii.mod.functions.get(fnId);
        }
        List<Integer> ovs = ii.hir.defaultOverloadFunctionIds().get(memberName);
        if (ovs != null && sig != null) {
            for (int id : ovs) {
                FunctionEntry fe = ii.mod.functions.get(id);
                if (fe != null && fe.hir().params().size() == sig.parameterKinds().length) {
                    return fe;
                }
            }
        }
        return null;
    }
}
