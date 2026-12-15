package org.babblelang.backend.nativecpp;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.nativecpp.CppObjectModel.ClassInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.FieldInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.ITableSlot;
import org.babblelang.backend.nativecpp.CppObjectModel.IfaceInfo;
import org.babblelang.backend.nativecpp.CppProgramLinker.FunctionEntry;
import org.babblelang.backend.nativecpp.CppProgramLinker.GlobalEntry;
import org.babblelang.backend.nativecpp.CppProgramLinker.ModuleEntry;
import org.babblelang.backend.nativecpp.CppTypes.BorrowFlavor;
import org.babblelang.backend.nativecpp.CppTypes.CppType;
import org.babblelang.common.ClassShape;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirConstructor;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirInterface;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirRewriter;

/**
 * Module-scoped closed-world {@link CppTypes.TypeResolver} bridging HIR field, method, static
 * member, cross-module export, and operator-overload lookups into {@link CppObjectModel}.
 */
final class CppModuleTypeResolver implements CppTypes.TypeResolver {
    private final CppObjectModel objects;
    private final ModuleEntry me;

    CppModuleTypeResolver(CppObjectModel objects, ModuleEntry me) {
        this.objects = objects;
        this.me = me;
    }

    static void preScanNamespaceAndReassignments(ModuleEntry me) {
        HirModule hir = me.input.hir();
        for (HirExpr s : hir.topLevelStatements()) {
            scanNsAndAssigns(me, s, false);
        }
        for (HirFunction fn : hir.functions().values()) {
            for (HirParam p : fn.params()) {
                scanNsAndAssigns(me, p.defaultValue(), true);
            }
            for (HirExpr s : fn.body()) {
                scanNsAndAssigns(me, s, true);
            }
        }
        for (HirClass hc : hir.classes().values()) {
            for (HirParam p : hc.params()) scanNsAndAssigns(me, p.defaultValue(), true);
            for (HirExpr s : hc.body()) scanNsAndAssigns(me, s, true);
            for (HirConstructor ctor : hc.constructors()) {
                for (HirParam p : ctor.params()) scanNsAndAssigns(me, p.defaultValue(), true);
                for (HirExpr s : ctor.preDelegateBody()) scanNsAndAssigns(me, s, true);
                for (var a : ctor.delegateArgs()) scanNsAndAssigns(me, a.value(), true);
                for (HirExpr s : ctor.body()) scanNsAndAssigns(me, s, true);
            }
            if (hc.staticBlock() != null) {
                for (HirExpr s : hc.staticBlock().body()) scanNsAndAssigns(me, s, true);
            }
        }
        for (HirInterface hi : hir.interfaces().values()) {
            for (HirExpr s : hi.body()) scanNsAndAssigns(me, s, true);
            if (hi.staticBlock() != null) {
                for (HirExpr s : hi.staticBlock().body()) scanNsAndAssigns(me, s, true);
            }
        }
    }

    private static void scanNsAndAssigns(ModuleEntry me, HirExpr expr, boolean inInnerScope) {
        if (expr == null) return;
        boolean nextInner =
                inInnerScope || (expr instanceof HirExpr.Block b && b.opensNamespaceScope());
        if (expr instanceof HirExpr.NameAssign a) {
            me.reassignedGlobalNames.add(a.name());
        } else if (expr instanceof HirExpr.Def d
                && d.var() == null
                && nextInner
                && (d.target() == null || d.target().kind() == LoweringTargets.DefKind.LEXICAL)) {
            me.innerNamespaceDefNames.add(d.name());
        }
        HirRewriter.rewriteChildren(
                expr,
                child -> {
                    scanNsAndAssigns(me, child, nextInner);
                    return child;
                });
    }

    static void discoverAllTopLevelBindings(CppProgramLinker linker) {
        Map<Integer, Map<String, HirExpr>> singleTopValues = new HashMap<>();
        for (ModuleEntry me : linker.modules) {
            Map<String, HirExpr> uniqueDefs = new HashMap<>();
            Set<String> seen = new HashSet<>();
            collectTopLevelSingleDefs(
                    me.input.hir().topLevelStatements(),
                    me.reassignedGlobalNames,
                    seen,
                    uniqueDefs);
            singleTopValues.put(me.index, uniqueDefs);
            HirModule hir = me.input.hir();
            for (Map.Entry<String, HirExpr> entry : uniqueDefs.entrySet()) {
                String name = entry.getKey();
                HirExpr rawVal = CppHirPredicates.unwrapCallee(entry.getValue());
                if (rawVal instanceof HirExpr.FunctionRef fr) {
                    HirFunction targetFn = hir.functions().get(fr.functionId());
                    if (targetFn != null
                            && targetFn.capturedVars().isEmpty()
                            && !linker.objects.isPerEvalStaticFn(me.index, fr.functionId())) {
                        me.topLevelFnBindings.put(name, fr.functionId());
                    }
                } else if (rawVal instanceof HirExpr.ClassExpr ce) {
                    ClassInfo ci = linker.objects.classInModule(me.index, ce.classId());
                    if (ci != null && !ci.hir.isObject() && !ci.perEval) {
                        me.topLevelClassBindings.put(name, ci);
                    }
                } else if (rawVal instanceof HirExpr.InterfaceExpr ie) {
                    IfaceInfo ii = linker.objects.ifaceInModule(me.index, ie.interfaceId());
                    if (ii != null && !ii.perEval) {
                        me.topLevelIfaceBindings.put(name, ii);
                    }
                }
            }
        }

        boolean changed = true;
        while (changed) {
            changed = false;
            for (ModuleEntry me : linker.modules) {
                Map<String, HirExpr> uniqueDefs = singleTopValues.get(me.index);
                for (Map.Entry<String, HirExpr> entry : uniqueDefs.entrySet()) {
                    String name = entry.getKey();
                    if (me.topLevelClassBindings.containsKey(name)
                            || me.topLevelIfaceBindings.containsKey(name)
                            || me.topLevelFnBindings.containsKey(name)) {
                        continue;
                    }
                    HirExpr rawVal = CppHirPredicates.unwrapCallee(entry.getValue());
                    if (rawVal instanceof HirExpr.NameRead nr) {
                        ClassInfo ci = me.topLevelClassBindings.get(nr.name());
                        if (ci != null) {
                            me.topLevelClassBindings.put(name, ci);
                            changed = true;
                            continue;
                        }
                        IfaceInfo ii = me.topLevelIfaceBindings.get(nr.name());
                        if (ii != null) {
                            me.topLevelIfaceBindings.put(name, ii);
                            changed = true;
                            continue;
                        }
                        Integer fnId = me.topLevelFnBindings.get(nr.name());
                        if (fnId != null) {
                            me.topLevelFnBindings.put(name, fnId);
                            changed = true;
                        }
                    } else if (rawVal instanceof HirExpr.ModuleExportGet eg
                            && eg.target() != null) {
                        ModuleEntry ext =
                                linker.findExternalModule(
                                        me, eg.target().moduleKey(), eg.target().moduleName());
                        if (ext == null) continue;
                        ClassInfo ci = ext.topLevelClassBindings.get(eg.target().name());
                        if (ci != null) {
                            me.topLevelClassBindings.put(name, ci);
                            changed = true;
                            continue;
                        }
                        IfaceInfo ii = ext.topLevelIfaceBindings.get(eg.target().name());
                        if (ii != null) {
                            me.topLevelIfaceBindings.put(name, ii);
                            changed = true;
                        }
                    }
                }
            }
        }
    }

    private static void collectTopLevelSingleDefs(
            List<HirExpr> stmts,
            Set<String> reassigned,
            Set<String> seen,
            Map<String, HirExpr> uniqueOut) {
        if (stmts == null) return;
        for (HirExpr stmt : stmts) {
            if (stmt == null) continue;
            if (stmt instanceof HirExpr.Block b && !b.opensNamespaceScope()) {
                collectTopLevelSingleDefs(b.statements(), reassigned, seen, uniqueOut);
            } else if (stmt instanceof HirExpr.Literally l) {
                collectTopLevelSingleDefs(List.of(l.body()), reassigned, seen, uniqueOut);
            } else if (stmt instanceof HirExpr.Def d && d.var() == null) {
                if (!seen.add(d.name()) || reassigned.contains(d.name()) || d.value() == null) {
                    uniqueOut.remove(d.name());
                } else {
                    uniqueOut.put(d.name(), d.value());
                }
            }
        }
    }

    static ModuleEntry findModule(
            List<ModuleEntry> discoveredModules,
            ModuleEntry caller,
            String moduleKey,
            String moduleName) {
        if (moduleKey != null) {
            for (ModuleEntry cand : discoveredModules) {
                if (moduleKey.equals(cand.input.key())) {
                    return cand;
                }
            }
        }
        if (caller != null && moduleName != null) {
            Integer idx = caller.staticImportTargets.get(moduleName);
            if (idx != null && idx >= 0 && idx < discoveredModules.size()) {
                return discoveredModules.get(idx);
            }
        }
        if (moduleName != null) {
            for (ModuleEntry cand : discoveredModules) {
                if (moduleName.equals(cand.input.displayName())) {
                    return cand;
                }
            }
        }
        return null;
    }

    static void refineImmutableStaticFieldTypes(CppObjectModel objects) {
        for (ClassInfo ci : objects.allClasses) {
            if (ci.perEval || ci.hir.isEnum()) continue;
            refineStaticTypesForOwner(
                    objects,
                    ci.mod,
                    ci.shape,
                    ci.hir.body(),
                    ci.hir.staticBlock() != null ? ci.hir.staticBlock().body() : List.of(),
                    ci.staticFieldTypes);
        }
        for (IfaceInfo ii : objects.allIfaces) {
            if (ii.perEval) continue;
            refineStaticTypesForOwner(
                    objects,
                    ii.mod,
                    ii.hir.shape(),
                    ii.hir.body(),
                    ii.hir.staticBlock() != null ? ii.hir.staticBlock().body() : List.of(),
                    ii.staticFieldTypes);
        }
    }

    private static void refineStaticTypesForOwner(
            CppObjectModel objects,
            ModuleEntry mod,
            ClassShape shape,
            List<HirExpr> body,
            List<HirExpr> staticBody,
            Map<String, CppType> staticFieldTypes) {
        if (shape == null || shape.staticCount() == 0) return;
        Map<String, List<HirExpr.Def>> defsByName = new HashMap<>();
        collectStaticDefs(body, defsByName);
        collectStaticDefs(staticBody, defsByName);
        if (defsByName.isEmpty()) return;
        CppModuleTypeResolver resolver = objects.forModule(mod);
        for (int s = 0; s < shape.staticCount(); s++) {
            if (shape.isStaticMethod(s) || shape.isStaticMutable(s)) continue;
            String sName = shape.staticMember(s);
            CppType cur = staticFieldTypes.get(sName);
            if (cur != null && !(cur instanceof CppType.AnyRef)) continue;
            List<HirExpr.Def> defs = defsByName.get(sName);
            if (defs == null || defs.isEmpty()) continue;
            CppType inferred = null;
            for (HirExpr.Def d : defs) {
                if (d.value() == null) {
                    inferred = CppTypes.ANY;
                    break;
                }
                HirExpr rawVal = CppHirPredicates.unwrapCallee(d.value());
                if (rawVal instanceof HirExpr.FunctionRef
                        || rawVal instanceof HirExpr.MakeOverloadSet
                        || rawVal instanceof HirExpr.InterfaceExpr
                        || (rawVal instanceof HirExpr.ClassExpr ce
                                && !objects.classInModule(mod.index, ce.classId())
                                        .hir
                                        .isObject())) {
                    inferred = CppTypes.ANY;
                    break;
                }
                CppType dt = CppTypes.fromExpr(d.value(), resolver);
                if (dt instanceof CppType.UnitType || dt instanceof CppType.Unsupported) {
                    inferred = CppTypes.ANY;
                    break;
                }
                if (dt instanceof CppType.HeapRef hr
                        && (hr.isRawPointer() || hr.isLoanPtr() || hr.isUniquePtr())) {
                    dt =
                            hr.withCapAndBorrow(
                                    hr.cap().isConst()
                                            ? Capability.CONST_SHARED
                                            : Capability.MUT_SHARED,
                                    BorrowFlavor.NONE);
                }
                if (!CppTypes.exprGuaranteesNonNull(d.value(), resolver)) {
                    dt = CppTypes.makeNullable(dt, objects);
                }
                inferred = inferred == null ? dt : (inferred.equals(dt) ? inferred : CppTypes.ANY);
            }
            if (inferred != null && !(inferred instanceof CppType.AnyRef)) {
                staticFieldTypes.put(sName, inferred);
            }
        }
    }

    private static void collectStaticDefs(List<HirExpr> stmts, Map<String, List<HirExpr.Def>> out) {
        if (stmts == null) return;
        for (HirExpr s : stmts) {
            collectStaticDefsExpr(s, out);
        }
    }

    private static void collectStaticDefsExpr(HirExpr expr, Map<String, List<HirExpr.Def>> out) {
        if (expr == null) return;
        switch (expr) {
            case HirExpr.Def d -> {
                if (d.target() != null && d.target().kind() == LoweringTargets.DefKind.STATIC) {
                    out.computeIfAbsent(d.name(), k -> new ArrayList<>()).add(d);
                }
            }
            case HirExpr.Block b -> collectStaticDefs(b.statements(), out);
            case HirExpr.If i -> {
                collectStaticDefsExpr(i.thenBranch(), out);
                collectStaticDefsExpr(i.elseBranch(), out);
            }
            case HirExpr.Literally l -> collectStaticDefsExpr(l.body(), out);
            default -> {}
        }
    }

    @Override
    public CppType resolveByTypeId(
            String typeId, Capability cap, BorrowFlavor borrow, boolean nullable) {
        return objects.resolveByTypeId(typeId, cap, borrow, nullable);
    }

    @Override
    public CppType resolveByJvmDescriptor(
            String jvmDesc, Capability cap, BorrowFlavor borrow, boolean nullable) {
        return objects.resolveByJvmDescriptor(jvmDesc, cap, borrow, nullable);
    }

    @Override
    public CppType resolveClassInCurrentModule(
            int classId, Capability cap, BorrowFlavor borrow, boolean nullable) {
        ClassInfo ci = objects.classInModule(me.index, classId);
        return ci != null ? ci.instanceType(cap, borrow, nullable) : null;
    }

    @Override
    public CppType resolveFunctionInCurrentModule(int functionId) {
        return resolveFunctionReturnType(me, functionId);
    }

    ClassInfo resolveStaticClassExpr(HirExpr expr) {
        HirExpr cal = CppHirPredicates.unwrapCallee(expr);
        if (cal instanceof HirExpr.ClassExpr ce) {
            ClassInfo ci = objects.classInModule(me.index, ce.classId());
            return (ci != null && !ci.hir.isObject()) ? ci : null;
        }
        if (cal instanceof HirExpr.VarRead vr) {
            return me.localClassAliasVars.get(vr.var().id());
        }
        if (cal instanceof HirExpr.NameRead nr && !me.innerNamespaceDefNames.contains(nr.name())) {
            return me.topLevelClassBindings.get(nr.name());
        }
        if (cal instanceof HirExpr.ModuleExportGet eg && eg.target() != null) {
            ModuleEntry ext =
                    objects.findModule(me, eg.target().moduleKey(), eg.target().moduleName());
            return ext != null ? ext.topLevelClassBindings.get(eg.target().name()) : null;
        }
        if (cal instanceof HirExpr.ThisRef tr
                && tr.enclosingClassId() >= 0
                && tr.meta() != null
                && tr.meta().checkedType() != null
                && tr.meta().checkedType().startsWith("class|")) {
            ClassInfo ci = objects.classInModule(me.index, tr.enclosingClassId());
            return (ci != null && !ci.hir.isObject()) ? ci : null;
        }
        return null;
    }

    IfaceInfo resolveStaticIfaceExpr(HirExpr expr) {
        HirExpr cal = CppHirPredicates.unwrapCallee(expr);
        if (cal instanceof HirExpr.InterfaceExpr ie) {
            return objects.ifaceInModule(me.index, ie.interfaceId());
        }
        if (cal instanceof HirExpr.NameRead nr && !me.innerNamespaceDefNames.contains(nr.name())) {
            return me.topLevelIfaceBindings.get(nr.name());
        }
        if (cal instanceof HirExpr.ModuleExportGet eg && eg.target() != null) {
            ModuleEntry ext =
                    objects.findModule(me, eg.target().moduleKey(), eg.target().moduleName());
            return ext != null ? ext.topLevelIfaceBindings.get(eg.target().name()) : null;
        }
        return null;
    }

    @Override
    public CppType resolveDynamicCtorCall(
            HirExpr.DynamicCall dc, Capability cap, BorrowFlavor borrow, boolean nullable) {
        ClassInfo ci = resolveStaticClassExpr(dc.callee());
        if (ci != null && !ci.hir.isObject() && !ci.hir.isEnum()) {
            return ci.instanceType(cap, borrow, nullable);
        }
        return null;
    }

    @Override
    public CppType resolveDirectBabbleCall(HirExpr.DirectBabbleCall call) {
        ModuleEntry targetMod = null;
        int fnId = -1;
        if (call.targetFunctionId() >= 0) {
            targetMod = me;
            fnId = call.targetFunctionId();
        } else if (call.externalTarget() != null) {
            LoweringTargets.ExportedFunctionTarget ext = call.externalTarget();
            targetMod = objects.findModule(me, ext.moduleKey(), ext.moduleName());
            if (targetMod != null) {
                fnId = resolveModuleFunctionId(targetMod, ext.exportName(), ext.targetFunctionId());
            }
        }
        return resolveFunctionReturnType(targetMod, fnId);
    }

    @Override
    public CppType resolveDirectStaticMethodCall(HirExpr.DirectStaticMethodCall sc) {
        if (sc.targetFunctionId() >= 0) {
            return resolveFunctionReturnType(me, sc.targetFunctionId());
        }
        LoweringTargets.ExportedFunctionTarget ext = sc.externalTarget();
        if (ext == null) {
            return null;
        }
        if (ext.isStaticMethod() && ext.staticOwnerTypeId() != null) {
            ClassInfo ci = objects.classByTypeId(ext.staticOwnerTypeId());
            if (ci != null) {
                int fnId =
                        resolveStaticMemberFunctionId(
                                ci.mod, ext.staticMemberName(), ext.targetFunctionId());
                return resolveFunctionReturnType(ci.mod, fnId);
            }
            IfaceInfo ii = objects.ifaceByTypeId(ext.staticOwnerTypeId());
            if (ii != null) {
                int fnId =
                        resolveStaticMemberFunctionId(
                                ii.mod, ext.staticMemberName(), ext.targetFunctionId());
                return resolveFunctionReturnType(ii.mod, fnId);
            }
        }
        ModuleEntry targetMod = objects.findModule(me, ext.moduleKey(), ext.moduleName());
        if (targetMod == null) {
            return null;
        }
        int fnId = resolveModuleFunctionId(targetMod, ext.exportName(), ext.targetFunctionId());
        return resolveFunctionReturnType(targetMod, fnId);
    }

    @Override
    public CppType resolveDirectThisMethodCall(HirExpr.DirectThisMethodCall mc) {
        ClassInfo ci =
                resolveOwnerClass(
                        mc.classId(), mc.classTypeId(), mc.externalClassJvmName(), mc.receiver());
        if (ci != null) {
            if (mc.targetFunctionId() >= 0) {
                return resolveFunctionReturnType(ci.mod, mc.targetFunctionId());
            }
            return resolveClassOrDefaultMethodReturnType(
                    ci, mc.memberName(), mc.overloadAltIndex(), mc.externalSignature());
        }
        if (mc.targetFunctionId() >= 0) {
            return resolveFunctionReturnType(me, mc.targetFunctionId());
        }
        return null;
    }

    @Override
    public CppType resolveInterfaceCall(HirExpr.InterfaceCall ic) {
        ITableSlot slot = objects.findInterfaceCallSlot(ic);
        if (slot == null) {
            return null;
        }
        CppType rt = slot.returnType();
        if (ic.meta() != null && ic.meta().nonNull()) {
            rt = CppExprTypeResolver.stripNullability(rt, objects);
        }
        return rt;
    }

    @Override
    public CppType resolveFieldGet(HirExpr.ThisFieldGet fg) {
        ClassInfo ci =
                resolveOwnerClass(fg.classId(), null, fg.externalClassJvmName(), fg.receiver());
        if (ci == null) {
            return null;
        }
        FieldInfo fi =
                fg.memberIndex() >= 0
                        ? ci.fieldByMemberIdx.get(fg.memberIndex())
                        : ci.fieldByName.get(fg.memberName());
        return fi != null ? fi.type() : null;
    }

    @Override
    public CppType resolveDynamicSelect(HirExpr.DynamicSelect ds) {
        if (!ds.safe()) {
            ClassInfo staticCi = resolveStaticClassExpr(ds.receiver());
            if (staticCi != null
                    && !staticCi.perEval
                    && staticCi.staticFieldTypes.containsKey(ds.memberName())) {
                return staticCi.staticFieldTypes.get(ds.memberName());
            }
            HirExpr rawRecv = CppHirPredicates.unwrapCallee(ds.receiver());
            if (rawRecv instanceof HirExpr.ThisRef tr && tr.enclosingClassId() >= 0) {
                ClassInfo trCi = objects.classInModule(me.index, tr.enclosingClassId());
                if (trCi != null
                        && !trCi.perEval
                        && !trCi.hir.isObject()
                        && trCi.shape.memberIndex(ds.memberName()) < 0
                        && trCi.staticFieldTypes.containsKey(ds.memberName())) {
                    return trCi.staticFieldTypes.get(ds.memberName());
                }
            }
            IfaceInfo staticIi = resolveStaticIfaceExpr(ds.receiver());
            if (staticIi != null
                    && !staticIi.perEval
                    && staticIi.staticFieldTypes.containsKey(ds.memberName())) {
                return staticIi.staticFieldTypes.get(ds.memberName());
            }
        }
        ITableSlot ifSlot = CppInterfacePropertySupport.resolveDynamicSelectSlot(objects, ds);
        if (ifSlot != null) {
            CppType propT =
                    CppInterfacePropertySupport.effectivePropertyTargetType(objects, ifSlot, ds);
            return ds.safe() ? CppTypes.makeNullable(propT, objects) : propT;
        }
        CppType recvT = CppTypes.fromExpr(ds.receiver(), this);
        ClassInfo recvCi = objects.userClassOfType(recvT);
        if (recvCi != null) {
            FieldInfo fi = recvCi.fieldByName.get(ds.memberName());
            if (fi != null) {
                return ds.safe() ? CppTypes.makeNullable(fi.type(), objects) : fi.type();
            }
        }
        return null;
    }

    @Override
    public CppType resolveGlobalRead(String name) {
        if (name == null || me.innerNamespaceDefNames.contains(name)) {
            return null;
        }
        GlobalEntry ge = me.globals.get(name);
        return ge != null ? ge.type() : null;
    }

    @Override
    public CppType resolveModuleExportGet(HirExpr.ModuleExportGet eg) {
        if (eg.target() == null) {
            return null;
        }
        ModuleEntry targetMod =
                objects.findModule(me, eg.target().moduleKey(), eg.target().moduleName());
        if (targetMod == null) {
            return null;
        }
        GlobalEntry ge = targetMod.globals.get(eg.target().name());
        return ge != null ? ge.type() : null;
    }

    @Override
    public CppType resolveUserUnaryOp(HirExpr.UnaryOp op, CppType operandType) {
        ClassInfo ci = objects.userClassOfType(operandType);
        if (ci == null) {
            return null;
        }
        String opMethod = op == HirExpr.UnaryOp.NEGATE ? "neg" : "bitNot";
        return resolveClassOrDefaultMethodReturnType(ci, opMethod, -1, null);
    }

    @Override
    public CppType resolveUserBinaryOp(HirExpr.BinaryOp op, CppType lhsType, CppType rhsType) {
        ClassInfo ci = objects.userClassOfType(lhsType);
        String opMethod = CppOperatorEmitter.operatorMethodName(op);
        if (ci == null || opMethod == null) {
            return null;
        }
        Integer singleId = ci.hir.methodFunctionIds().get(opMethod);
        if (singleId != null) {
            return resolveFunctionReturnType(ci.mod, singleId);
        }
        List<Integer> ovIds = ci.hir.overloadMethodFunctionIds().get(opMethod);
        if (ovIds != null && !ovIds.isEmpty()) {
            boolean rhsIsScalar =
                    rhsType instanceof CppType.Scalar || rhsType instanceof CppType.OptScalar;
            ClassInfo rhsCi = objects.userClassOfType(rhsType);
            for (int fid : ovIds) {
                HirFunction hf = ci.mod.input.hir().functions().get(fid);
                if (hf == null || hf.params().isEmpty()) continue;
                HirParam p0 = hf.params().get(0);
                if (p0.kind().isPrimitive()) {
                    if (rhsIsScalar) {
                        return resolveFunctionReturnType(ci.mod, fid);
                    }
                    continue;
                }
                CppType p0Type = CppTypes.fromParam(p0, objects, false);
                if (p0Type.equals(rhsType)) {
                    return resolveFunctionReturnType(ci.mod, fid);
                }
                ClassInfo p0Ci = objects.userClassOfType(p0Type);
                if (rhsCi != null && p0Ci == rhsCi) {
                    return resolveFunctionReturnType(ci.mod, fid);
                }
            }
        }
        return resolveClassOrDefaultMethodReturnType(ci, opMethod, -1, null);
    }

    @Override
    public CppType resolveLocalVar(HirVar v) {
        return v != null ? objects.resolveVarPayloadType(me, v) : null;
    }

    @Override
    public Capability resolveActiveThisCapability(HirExpr.ThisRef tr) {
        if (me.activeThisCap != null) {
            return me.activeThisCap;
        }
        return tr != null && tr.meta() != null && tr.meta().frozen()
                ? Capability.CONST_BORROWED
                : Capability.MUT_BORROWED;
    }

    private CppType resolveFunctionReturnType(ModuleEntry targetMod, int fnId) {
        if (targetMod == null || fnId < 0) {
            return null;
        }
        FunctionEntry existing = targetMod.functions.get(fnId);
        if (existing != null) {
            return existing.returnType();
        }
        HirFunction hf = targetMod.input.hir().functions().get(fnId);
        if (hf == null) {
            return null;
        }
        if (hf.returnKind().isPrimitive()) {
            return new CppType.Scalar(hf.returnKind());
        }
        long k = CppObjectModel.key(targetMod.index, fnId);
        if (!objects.resolvingFnReturns.add(k)) {
            String desc = hf.returnNominalDescriptor();
            if (desc != null && !desc.isEmpty() && !"Ljava/lang/Object;".equals(desc)) {
                Capability cap = hf.returnCapability();
                BorrowFlavor borrow = cap.isBorrowed() ? BorrowFlavor.LOAN : BorrowFlavor.NONE;
                CppType cycRet =
                        CppTypes.fromDescriptorAndChecked(null, desc, false, objects, cap, borrow);
                return CppTypes.collapseNonBorrowingCopyableReturn(
                        hf, cycRet, objects.forModule(targetMod));
            }
            return CppTypes.UNIT;
        }
        try {
            return CppTypes.fromFunctionReturn(hf, objects.forModule(targetMod));
        } finally {
            objects.resolvingFnReturns.remove(k);
        }
    }

    private static int resolveModuleFunctionId(
            ModuleEntry targetMod, String exportName, int targetFnId) {
        if (targetFnId >= 0) {
            return targetFnId;
        }
        if (exportName != null) {
            Integer bound = targetMod.topLevelFnBindings.get(exportName);
            if (bound != null) {
                return bound;
            }
            for (FunctionEntry fe : targetMod.functions.values()) {
                if (exportName.equals(fe.babbleName())) {
                    return fe.fnId();
                }
            }
            for (HirFunction hf : targetMod.input.hir().functions().values()) {
                if (exportName.equals(hf.name())) {
                    return hf.id();
                }
            }
        }
        return -1;
    }

    private static int resolveStaticMemberFunctionId(
            ModuleEntry ownerMod, String staticMemberName, int targetFnId) {
        if (targetFnId >= 0) {
            return targetFnId;
        }
        if (staticMemberName != null) {
            for (FunctionEntry fe : ownerMod.functions.values()) {
                if (staticMemberName.equals(fe.babbleName())) {
                    return fe.fnId();
                }
            }
            for (HirFunction hf : ownerMod.input.hir().functions().values()) {
                if (staticMemberName.equals(hf.name())
                        || staticMemberName.equals(hf.memberName())) {
                    return hf.id();
                }
            }
        }
        return -1;
    }

    private CppType resolveClassOrDefaultMethodReturnType(
            ClassInfo ci,
            String memberName,
            int overloadAltIndex,
            LoweringTargets.FunctionSignature sig) {
        FunctionEntry ready =
                objects.findClassOrDefaultMethod(ci, memberName, overloadAltIndex, sig);
        if (ready != null) {
            return ready.returnType();
        }
        int ownFnId =
                findMethodFnIdInMap(
                        ci.mod,
                        ci.hir.methodFunctionIds(),
                        ci.hir.unboxedMethodFunctionIds(),
                        ci.hir.overloadMethodFunctionIds(),
                        memberName,
                        overloadAltIndex,
                        sig);
        if (ownFnId >= 0) {
            return resolveFunctionReturnType(ci.mod, ownFnId);
        }
        if (overloadAltIndex < 0 && ci.fieldByName.containsKey(memberName)) {
            return null;
        }
        IfaceInfo bestIface = null;
        int bestFnId = -1;
        for (IfaceInfo cand : ci.implementedIfaces) {
            int fnId =
                    findMethodFnIdInMap(
                            cand.mod,
                            cand.hir.defaultFunctionIds(),
                            Map.of(),
                            cand.hir.defaultOverloadFunctionIds(),
                            memberName,
                            overloadAltIndex,
                            sig);
            if (fnId < 0) continue;
            if (bestIface == null
                    || (bestIface.babbleTypeId != null
                            && cand.allSuperIfaceIds.contains(bestIface.babbleTypeId))) {
                bestIface = cand;
                bestFnId = fnId;
            }
        }
        return bestIface != null ? resolveFunctionReturnType(bestIface.mod, bestFnId) : null;
    }

    private static int findMethodFnIdInMap(
            ModuleEntry mod,
            Map<String, Integer> singleMap,
            Map<String, Integer> unboxedMap,
            Map<String, List<Integer>> overloadMap,
            String memberName,
            int overloadAltIndex,
            LoweringTargets.FunctionSignature targetSig) {
        boolean hasOverloads = overloadMap.containsKey(memberName);
        if (overloadAltIndex < 0 && !hasOverloads) {
            Integer fnId = singleMap.get(memberName);
            if (fnId != null && fnId >= 0) return fnId;
            Integer unbId = unboxedMap.get(memberName);
            if (unbId != null && unbId >= 0) return unbId;
        }
        List<Integer> ovs = overloadMap.get(memberName);
        if (ovs != null && !ovs.isEmpty()) {
            if (overloadAltIndex >= 0 && overloadAltIndex < ovs.size()) {
                int id = ovs.get(overloadAltIndex);
                if (id >= 0) return id;
            }
            if (targetSig != null) {
                PrimitiveKind[] tParams = targetSig.parameterKinds();
                for (int id : ovs) {
                    HirFunction hf = id >= 0 ? mod.input.hir().functions().get(id) : null;
                    if (hf == null || hf.params().size() != tParams.length) continue;
                    boolean exact = true;
                    for (int i = 0; i < tParams.length; i++) {
                        if (hf.params().get(i).kind() != tParams[i]) {
                            exact = false;
                            break;
                        }
                    }
                    if (exact) return id;
                }
            }
            for (int id : ovs) {
                if (id >= 0) return id;
            }
        }
        if (overloadAltIndex >= 0 && !hasOverloads) {
            Integer fnId = singleMap.get(memberName);
            if (fnId != null && fnId >= 0) return fnId;
        }
        return -1;
    }

    private ClassInfo resolveOwnerClass(
            int classId, String typeId, String jvmName, HirExpr receiver) {
        ClassInfo ci = objects.classByTypeId(typeId);
        if (ci == null && classId >= 0) {
            ci = objects.classInModule(me.index, classId);
        }
        if (ci == null && jvmName != null) {
            ci = objects.classByJvmName(jvmName);
        }
        if (ci == null && receiver != null) {
            if (receiver.meta() != null && receiver.meta().checkedType() != null) {
                ci = objects.userClassOfType(CppTypes.fromMeta(receiver.meta(), objects));
            }
            if (ci == null) {
                ci = objects.userClassOfType(CppTypes.fromExpr(receiver, this));
            }
        }
        return ci;
    }
}
