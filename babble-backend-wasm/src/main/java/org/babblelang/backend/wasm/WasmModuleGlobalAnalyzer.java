package org.babblelang.backend.wasm;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.NominalRefTypes;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.AnnotationOp;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirConstructor;
import org.babblelang.ir.hir.HirEnumInfo;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFlagSetMeta;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirInterface;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;

/**
 * Resolves WebAssembly 3.0 types and definite-initialization guards for module-level {@code def}
 * and {@code var} globals ({@code BIP071-D14}).
 *
 * <p>Each file-scope global {@code M<m>_g_<name>} takes its static Wasm value type ({@code i32},
 * {@code i64}, {@code f32}, {@code f64}, {@code (ref null $T)}, or {@code (ref null $Any)}). An
 * auxiliary {@code M<m>_gd_<name>} {@code (mut i32)} initialization flag is allocated only when
 * execution order can reach a non-definite read or write of {@code <name>} before its unique
 * unconditional top-level {@code def}/{@code var} finishes executing.
 */
final class WasmModuleGlobalAnalyzer {
    private WasmModuleGlobalAnalyzer() {}

    static void linkModuleGlobals(
            WasmProgramLinker linker, List<WasmProgramLinker.ModuleLinkInfo> linkedModules) {
        WasmModule mod = linker.module();
        WasmTypeSystem ts = linker.types();
        WasmObjectSystem objects = linker.objects();

        for (WasmProgramLinker.ModuleLinkInfo info : linkedModules) {
            HirModule hm = info.input.hir();
            String[] declNames = hm.topLevelDeclaredNames();
            Map<String, Integer> declIndexByName = new HashMap<>(declNames.length * 2);
            for (int i = 0; i < declNames.length; i++) {
                declIndexByName.putIfAbsent(declNames[i], i);
            }
            PrimitiveKind[] declKinds = hm.topLevelDeclaredKinds();
            String[] declDescs = hm.topLevelDeclaredDescriptors();
            HirFlagSetMeta[] declFlagSets = hm.topLevelDeclaredFlagSets();
            Set<String> needsFlag = computeNeedsInitFlag(linker, info);
            for (Map.Entry<String, Integer> e : info.topLevelGlobals.entrySet()) {
                String name = e.getKey();
                int gIdx = e.getValue();
                Integer di = declIndexByName.get(name);
                PrimitiveKind kind =
                        di != null && di < declKinds.length ? declKinds[di] : PrimitiveKind.NONE;
                String desc =
                        di != null && di < declDescs.length
                                ? declDescs[di]
                                : NominalRefTypes.OBJECT_DESC;
                HirFlagSetMeta flagSet =
                        di != null && di < declFlagSets.length ? declFlagSets[di] : null;

                int refTypeIdx = -1;
                WasmValType valType;
                if (kind.isPrimitive()) {
                    valType = ts.valTypeFor(kind);
                } else {
                    refTypeIdx = objects.nominalParamTypeIdx(desc);
                    valType = refTypeIdx >= 0 ? WasmValType.refNull(refTypeIdx) : ts.anyRef();
                }
                mod.updateGlobalType(gIdx, valType, ts.defaultConstExpr(valType));

                int flagIdx =
                        needsFlag.contains(name)
                                ? mod.addGlobal(
                                        "M"
                                                + info.index
                                                + "_gd_"
                                                + WasmProgramLinker.sanitizeName(name),
                                        WasmValType.I32,
                                        true,
                                        List.of(new WasmInstr.I32Const(0)))
                                : -1;
                info.moduleGlobals.put(
                        name,
                        new WasmProgramLinker.ModuleGlobal(
                                info.index, gIdx, kind, refTypeIdx, valType, flagSet, flagIdx));
            }
        }
    }

    private static Set<String> computeNeedsInitFlag(
            WasmProgramLinker linker, WasmProgramLinker.ModuleLinkInfo info) {
        HirModule hm = info.input.hir();
        List<HirExpr> flatStmts = new ArrayList<>();
        flattenTopLevel(hm.topLevelStatements(), flatStmts);

        Map<String, Integer> fileScopeDefCounts = new HashMap<>();
        Set<String> fileScopeAssigned = new HashSet<>();
        for (HirExpr stmt : hm.topLevelStatements()) {
            countFileScopeDefsAndAssigns(stmt, fileScopeDefCounts, fileScopeAssigned);
        }

        Set<String> callableUnsafeNames = new HashSet<>();
        collectCallableUnsafeNames(hm, callableUnsafeNames, fileScopeAssigned);

        Map<String, Integer> uniqueFlatDefIdx = new HashMap<>();
        Map<String, List<Integer>> staticFnDefs = new HashMap<>();
        Map<String, Integer> staticClassDefs = new HashMap<>();
        for (int i = 0; i < flatStmts.size(); i++) {
            HirExpr stmt = flatStmts.get(i);
            if (isFileScopeLexicalDef(stmt) && stmt instanceof HirExpr.Def d && d.value() != null) {
                if (fileScopeDefCounts.getOrDefault(d.name(), 0) == 1) {
                    uniqueFlatDefIdx.put(d.name(), i);
                    if (!fileScopeAssigned.contains(d.name())) {
                        HirExpr val = unwrapAnnotations(d.value());
                        if (val instanceof HirExpr.FunctionRef fr) {
                            staticFnDefs.put(d.name(), List.of(fr.functionId()));
                        } else if (val instanceof HirExpr.MakeOverloadSet mos) {
                            List<Integer> ids = new ArrayList<>(mos.operands().size());
                            boolean allFns = true;
                            for (HirExpr op : mos.operands()) {
                                if (unwrapAnnotations(op) instanceof HirExpr.FunctionRef fr) {
                                    ids.add(fr.functionId());
                                } else {
                                    allFns = false;
                                    break;
                                }
                            }
                            if (allFns) {
                                staticFnDefs.put(d.name(), ids);
                            }
                        } else if (val instanceof HirExpr.ClassExpr ce) {
                            staticClassDefs.put(d.name(), ce.classId());
                        }
                    }
                }
            }
        }

        Set<String> needsFlag = new HashSet<>();
        for (String name : info.topLevelGlobals.keySet()) {
            Integer defIdx = uniqueFlatDefIdx.get(name);
            if (defIdx == null) {
                needsFlag.add(name);
                continue;
            }
            HirExpr.Def targetDef = (HirExpr.Def) flatStmts.get(defIdx);
            if (mentionsFileScopeNameInPrefix(flatStmts, defIdx, targetDef.value(), name)) {
                needsFlag.add(name);
                continue;
            }
            if (!callableUnsafeNames.contains(name)) {
                continue;
            }
            if (canReachBeforeDefinition(
                    linker,
                    info,
                    hm,
                    flatStmts,
                    defIdx,
                    targetDef.value(),
                    name,
                    uniqueFlatDefIdx,
                    staticFnDefs,
                    staticClassDefs)) {
                needsFlag.add(name);
            }
        }
        return needsFlag;
    }

    private static void flattenTopLevel(List<HirExpr> stmts, List<HirExpr> out) {
        for (HirExpr stmt : stmts) {
            if (stmt instanceof HirExpr.Block b && !b.opensNamespaceScope()) {
                flattenTopLevel(b.statements(), out);
            } else {
                out.add(stmt);
            }
        }
    }

    private static boolean isFileScopeLexicalDef(HirExpr expr) {
        return expr instanceof HirExpr.Def d
                && d.var() == null
                && (d.target() == null || d.target().kind() == LoweringTargets.DefKind.LEXICAL);
    }

    private static void countFileScopeDefsAndAssigns(
            HirExpr expr, Map<String, Integer> defCounts, Set<String> assigns) {
        if (expr == null) {
            return;
        }
        if (isFileScopeLexicalDef(expr) && expr instanceof HirExpr.Def d) {
            defCounts.merge(d.name(), 1, Integer::sum);
        } else if (expr instanceof HirExpr.NameAssign na) {
            assigns.add(na.name());
        }
        switch (expr) {
            case HirExpr.Block b -> {
                if (!b.opensNamespaceScope()) {
                    for (HirExpr s : b.statements()) {
                        countFileScopeDefsAndAssigns(s, defCounts, assigns);
                    }
                } else {
                    Set<String> shadowed = Set.of(b.declaredNames());
                    for (HirExpr s : b.statements()) {
                        collectUnshadowedAssignsOnly(s, shadowed, assigns);
                    }
                }
            }
            case HirExpr.Try t -> {
                if (!t.tryOpensNamespaceScope()) {
                    for (HirExpr s : t.tryBody()) {
                        countFileScopeDefsAndAssigns(s, defCounts, assigns);
                    }
                } else {
                    Set<String> shadowed = Set.of(t.tryDeclaredNames());
                    for (HirExpr s : t.tryBody()) {
                        collectUnshadowedAssignsOnly(s, shadowed, assigns);
                    }
                }
                for (HirExpr.HirCatch hc : t.catches()) {
                    if (!hc.opensNamespaceScope()) {
                        for (HirExpr s : hc.body()) {
                            countFileScopeDefsAndAssigns(s, defCounts, assigns);
                        }
                    } else {
                        Set<String> shadowed = Set.of(hc.declaredNames());
                        for (HirExpr s : hc.body()) {
                            collectUnshadowedAssignsOnly(s, shadowed, assigns);
                        }
                    }
                }
                if (t.hasFinally()) {
                    if (!t.finallyOpensNamespaceScope()) {
                        for (HirExpr s : t.finallyBody()) {
                            countFileScopeDefsAndAssigns(s, defCounts, assigns);
                        }
                    } else {
                        Set<String> shadowed = Set.of(t.finallyDeclaredNames());
                        for (HirExpr s : t.finallyBody()) {
                            collectUnshadowedAssignsOnly(s, shadowed, assigns);
                        }
                    }
                }
            }
            case HirExpr.Parallel p -> {
                for (HirExpr.ParallelBranch br : p.branches()) {
                    countFileScopeDefsAndAssigns(br.value(), defCounts, assigns);
                }
                if (p.hasJoin()) {
                    if (!p.joinOpensNamespaceScope()) {
                        for (HirExpr s : p.joinBody()) {
                            countFileScopeDefsAndAssigns(s, defCounts, assigns);
                        }
                    } else {
                        Set<String> shadowed = Set.of(p.joinDeclaredNames());
                        for (HirExpr s : p.joinBody()) {
                            collectUnshadowedAssignsOnly(s, shadowed, assigns);
                        }
                    }
                }
            }
            default -> expr.forEachChild(c -> countFileScopeDefsAndAssigns(c, defCounts, assigns));
        }
    }

    private static void collectUnshadowedAssignsOnly(
            HirExpr expr, Set<String> shadowed, Set<String> assigns) {
        if (expr == null) {
            return;
        }
        if (expr instanceof HirExpr.NameAssign na && !shadowed.contains(na.name())) {
            assigns.add(na.name());
        }
        forEachWithShadowing(
                expr,
                shadowed,
                (child, nextShadow) -> collectUnshadowedAssignsOnly(child, nextShadow, assigns));
    }

    private static void collectCallableUnsafeNames(
            HirModule hm, Set<String> unsafe, Set<String> assigns) {
        for (HirFunction fn : hm.functions().values()) {
            for (HirParam p : fn.params()) {
                scanCallableExpr(p.defaultValue(), Set.of(), unsafe, assigns);
            }
            for (HirExpr e : fn.body()) {
                scanCallableExpr(e, Set.of(), unsafe, assigns);
            }
        }
        for (HirClass cls : hm.classes().values()) {
            for (HirParam p : cls.params()) {
                scanCallableExpr(p.defaultValue(), Set.of(), unsafe, assigns);
            }
            for (HirExpr e : cls.body()) {
                scanCallableExpr(e, Set.of(), unsafe, assigns);
            }
            for (HirConstructor ctor : cls.constructors()) {
                for (HirParam p : ctor.params()) {
                    scanCallableExpr(p.defaultValue(), Set.of(), unsafe, assigns);
                }
                for (HirExpr e : ctor.preDelegateBody()) {
                    scanCallableExpr(e, Set.of(), unsafe, assigns);
                }
                for (HirCallArg a : ctor.delegateArgs()) {
                    scanCallableExpr(a.value(), Set.of(), unsafe, assigns);
                }
                for (HirExpr e : ctor.body()) {
                    scanCallableExpr(e, Set.of(), unsafe, assigns);
                }
            }
            if (cls.staticBlock() != null) {
                for (HirExpr e : cls.staticBlock().body()) {
                    scanCallableExpr(e, Set.of(), unsafe, assigns);
                }
            }
            if (cls.enumInfo() != null) {
                for (HirEnumInfo.HirEnumConstant ec : cls.enumInfo().constants()) {
                    scanCallableExpr(ec.initExpr(), Set.of(), unsafe, assigns);
                }
            }
        }
        for (HirInterface hi : hm.interfaces().values()) {
            for (HirExpr e : hi.body()) {
                scanCallableExpr(e, Set.of(), unsafe, assigns);
            }
            if (hi.staticBlock() != null) {
                for (HirExpr e : hi.staticBlock().body()) {
                    scanCallableExpr(e, Set.of(), unsafe, assigns);
                }
            }
        }
    }

    private static void scanCallableExpr(
            HirExpr expr, Set<String> shadowed, Set<String> unsafe, Set<String> assigns) {
        if (expr == null) {
            return;
        }
        if (expr instanceof HirExpr.NameRead nr
                && !nr.definitelyDefined()
                && !shadowed.contains(nr.name())) {
            unsafe.add(nr.name());
        } else if (expr instanceof HirExpr.NameAssign na && !shadowed.contains(na.name())) {
            unsafe.add(na.name());
            assigns.add(na.name());
        }
        forEachWithShadowing(
                expr,
                shadowed,
                (child, nextShadow) -> scanCallableExpr(child, nextShadow, unsafe, assigns));
    }

    private static boolean mentionsFileScopeNameInPrefix(
            List<HirExpr> flatStmts, int defIdx, HirExpr defValue, String targetName) {
        for (int i = 0; i < defIdx; i++) {
            if (mentionsUnshadowed(flatStmts.get(i), Set.of(), targetName, true)) {
                return true;
            }
        }
        return mentionsUnshadowed(defValue, Set.of(), targetName, true);
    }

    private static boolean mentionsUnshadowed(
            HirExpr expr, Set<String> shadowed, String targetName, boolean includeDefiniteReads) {
        if (expr == null) {
            return false;
        }
        if (expr instanceof HirExpr.NameRead nr
                && targetName.equals(nr.name())
                && !shadowed.contains(targetName)
                && (includeDefiniteReads || !nr.definitelyDefined())) {
            return true;
        }
        if (expr instanceof HirExpr.NameAssign na
                && targetName.equals(na.name())
                && !shadowed.contains(targetName)) {
            return true;
        }
        boolean[] hit = {false};
        forEachWithShadowing(
                expr,
                shadowed,
                (child, nextShadow) -> {
                    if (!hit[0]
                            && mentionsUnshadowed(
                                    child, nextShadow, targetName, includeDefiniteReads)) {
                        hit[0] = true;
                    }
                });
        return hit[0];
    }

    private static boolean canReachBeforeDefinition(
            WasmProgramLinker linker,
            WasmProgramLinker.ModuleLinkInfo info,
            HirModule hm,
            List<HirExpr> flatStmts,
            int defIdx,
            HirExpr defValue,
            String targetName,
            Map<String, Integer> uniqueFlatDefIdx,
            Map<String, List<Integer>> staticFnDefs,
            Map<String, Integer> staticClassDefs) {
        Set<Integer> visitedFns = new HashSet<>();
        Set<Integer> visitedClassInits = new HashSet<>();
        Set<Integer> visitedClassStatics = new HashSet<>();
        Set<Integer> visitedIfaceStatics = new HashSet<>();
        Deque<HirExpr> exprWork = new ArrayDeque<>();

        for (int i = 0; i < defIdx; i++) {
            HirExpr s = flatStmts.get(i);
            if (isFileScopeLexicalDef(s) && s instanceof HirExpr.Def d) {
                HirExpr v = unwrapAnnotations(d.value());
                if (v instanceof HirExpr.FunctionRef || v instanceof HirExpr.MakeOverloadSet) {
                    continue;
                }
            }
            exprWork.add(s);
        }
        if (defValue != null) {
            HirExpr v = unwrapAnnotations(defValue);
            if (!(v instanceof HirExpr.FunctionRef) && !(v instanceof HirExpr.MakeOverloadSet)) {
                exprWork.add(defValue);
            }
        }

        boolean[] failed = {false};
        while (!exprWork.isEmpty() && !failed[0]) {
            HirExpr root = exprWork.poll();
            walkReachable(
                    root,
                    Set.of(),
                    linker,
                    info,
                    hm,
                    defIdx,
                    targetName,
                    uniqueFlatDefIdx,
                    staticFnDefs,
                    staticClassDefs,
                    visitedFns,
                    visitedClassInits,
                    visitedClassStatics,
                    visitedIfaceStatics,
                    exprWork,
                    failed);
        }
        return failed[0];
    }

    private static void walkReachable(
            HirExpr expr,
            Set<String> shadowed,
            WasmProgramLinker linker,
            WasmProgramLinker.ModuleLinkInfo info,
            HirModule hm,
            int defIdx,
            String targetName,
            Map<String, Integer> uniqueFlatDefIdx,
            Map<String, List<Integer>> staticFnDefs,
            Map<String, Integer> staticClassDefs,
            Set<Integer> visitedFns,
            Set<Integer> visitedClassInits,
            Set<Integer> visitedClassStatics,
            Set<Integer> visitedIfaceStatics,
            Deque<HirExpr> exprWork,
            boolean[] failed) {
        if (expr == null || failed[0]) {
            return;
        }
        if (expr instanceof HirExpr.NameRead nr
                && targetName.equals(nr.name())
                && !nr.definitelyDefined()
                && !shadowed.contains(targetName)) {
            failed[0] = true;
            return;
        }
        if (expr instanceof HirExpr.NameAssign na
                && targetName.equals(na.name())
                && !shadowed.contains(targetName)) {
            failed[0] = true;
            return;
        }
        switch (expr) {
            case HirExpr.NameRead nr -> {
                if (!shadowed.contains(nr.name())) {
                    Integer fnDefIdx = uniqueFlatDefIdx.get(nr.name());
                    List<Integer> fnIds = staticFnDefs.get(nr.name());
                    if (fnDefIdx != null && fnDefIdx < defIdx && fnIds != null) {
                        for (int fid : fnIds) {
                            if (!enqueueLocalFn(hm, fid, visitedFns, exprWork)) {
                                failed[0] = true;
                                return;
                            }
                        }
                    }
                }
            }
            case HirExpr.FunctionRef fr -> {
                if (!enqueueLocalFn(hm, fr.functionId(), visitedFns, exprWork)) {
                    failed[0] = true;
                }
                return;
            }
            case HirExpr.ClassExpr ce -> {
                if (visitedClassStatics.add(ce.classId())) {
                    HirClass cls = hm.clazz(ce.classId());
                    if (cls != null) {
                        if (cls.staticBlock() != null) {
                            exprWork.addAll(cls.staticBlock().body());
                        }
                        if (cls.enumInfo() != null) {
                            for (HirEnumInfo.HirEnumConstant ec : cls.enumInfo().constants()) {
                                if (ec.initExpr() != null) {
                                    exprWork.add(ec.initExpr());
                                }
                            }
                        }
                    }
                }
                return;
            }
            case HirExpr.InterfaceExpr ie -> {
                if (visitedIfaceStatics.add(ie.interfaceId())) {
                    HirInterface hi = hm.iface(ie.interfaceId());
                    if (hi != null && hi.staticBlock() != null) {
                        exprWork.addAll(hi.staticBlock().body());
                    }
                }
                return;
            }
            case HirExpr.DirectNew dn -> {
                HirClass cls = hm.clazz(dn.classId());
                if (cls == null && dn.classTypeId() != null) {
                    for (HirClass cand : hm.classes().values()) {
                        if (dn.classTypeId().equals(cand.typeId())) {
                            cls = cand;
                            break;
                        }
                    }
                }
                if (cls != null) {
                    enqueueClassInit(cls, visitedClassInits, exprWork);
                } else if (!exprsCannotCarryLocalCallbacks(dn.args())) {
                    failed[0] = true;
                    return;
                }
            }
            case HirExpr.Unary u -> {
                if (!u.operand().meta().kind().isPrimitive()) {
                    failed[0] = true;
                    return;
                }
            }
            case HirExpr.Binary b -> {
                PrimitiveKind lk = b.left().meta().kind();
                PrimitiveKind rk = b.right().meta().kind();
                boolean primOrStr =
                        (lk.isPrimitive() && rk.isPrimitive())
                                || b.op() == HirExpr.BinaryOp.EQ
                                || b.op() == HirExpr.BinaryOp.NEQ
                                || (b.op() == HirExpr.BinaryOp.ADD
                                        && (b.left().meta().stringType()
                                                || b.right().meta().stringType()));
                if (!primOrStr) {
                    failed[0] = true;
                    return;
                }
            }
            case HirExpr.VarAssign va -> {
                if (isCustomCompoundOp(va.operator(), va.meta().kind(), va.meta().stringType())) {
                    failed[0] = true;
                    return;
                }
            }
            case HirExpr.NameAssign na -> {
                if (isCustomCompoundOp(na.operator(), na.meta().kind(), na.meta().stringType())) {
                    failed[0] = true;
                    return;
                }
            }
            case HirExpr.FieldSet fs -> {
                if (isCustomCompoundOp(fs.operator(), fs.meta().kind(), fs.meta().stringType())) {
                    failed[0] = true;
                    return;
                }
            }
            case HirExpr.For f -> {
                if (f.countedRange() == null && f.target() != null) {
                    switch (f.target().kind()) {
                        case ARRAY, SLICE, FLAGSET, COUNTED_RANGE -> {}
                        default -> {
                            failed[0] = true;
                            return;
                        }
                    }
                }
            }
            case HirExpr.Call call -> {
                if (!handleCallReachability(
                        call,
                        shadowed,
                        linker,
                        info,
                        hm,
                        defIdx,
                        uniqueFlatDefIdx,
                        staticFnDefs,
                        staticClassDefs,
                        visitedFns,
                        visitedClassInits,
                        exprWork)) {
                    failed[0] = true;
                    return;
                }
            }
            default -> {}
        }
        forEachWithShadowing(
                expr,
                shadowed,
                (child, nextShadow) ->
                        walkReachable(
                                child,
                                nextShadow,
                                linker,
                                info,
                                hm,
                                defIdx,
                                targetName,
                                uniqueFlatDefIdx,
                                staticFnDefs,
                                staticClassDefs,
                                visitedFns,
                                visitedClassInits,
                                visitedClassStatics,
                                visitedIfaceStatics,
                                exprWork,
                                failed));
    }

    private static boolean isCustomCompoundOp(
            String operator, PrimitiveKind kind, boolean stringType) {
        if (operator == null || "=".equals(operator)) {
            return false;
        }
        if (kind.isPrimitive()) {
            return false;
        }
        return !("+=".equals(operator) && stringType);
    }

    private static boolean handleCallReachability(
            HirExpr.Call call,
            Set<String> shadowed,
            WasmProgramLinker linker,
            WasmProgramLinker.ModuleLinkInfo info,
            HirModule hm,
            int defIdx,
            Map<String, Integer> uniqueFlatDefIdx,
            Map<String, List<Integer>> staticFnDefs,
            Map<String, Integer> staticClassDefs,
            Set<Integer> visitedFns,
            Set<Integer> visitedClassInits,
            Deque<HirExpr> exprWork) {
        return switch (call.target()) {
            case HirCallTarget.CoreCollection ignored -> true;
            case HirCallTarget.CoreMethod ignored -> true;
            case HirCallTarget.SelfRecurse sr ->
                    enqueueLocalFn(hm, sr.functionId(), visitedFns, exprWork);
            case HirCallTarget.DirectBabble db -> {
                if (db.externalTarget() == null) {
                    yield enqueueLocalFn(hm, db.targetFunctionId(), visitedFns, exprWork);
                }
                yield argsCannotCarryLocalCallbacks(call.args());
            }
            case HirCallTarget.DirectStaticMethod dsm -> {
                if (dsm.externalTarget() == null) {
                    yield enqueueLocalFn(hm, dsm.targetFunctionId(), visitedFns, exprWork);
                }
                yield argsCannotCarryLocalCallbacks(call.args());
            }
            case HirCallTarget.DirectThisMethod dtm -> {
                if (dtm.externalClassJvmName() == null && dtm.targetFunctionId() >= 0) {
                    yield enqueueLocalFn(hm, dtm.targetFunctionId(), visitedFns, exprWork);
                }
                yield false;
            }
            case HirCallTarget.Dynamic ignored -> {
                WasmProgramLinker.ModuleLinkInfo imported =
                        linker.resolveStaticImportExpr(info, call);
                if (imported != null) {
                    yield linker.isAcyclicDependency(info, imported);
                }
                HirExpr recv = unwrapAnnotations(call.receiver());
                if (recv instanceof HirExpr.NameRead nr && !shadowed.contains(nr.name())) {
                    Integer fnOrClsDefIdx = uniqueFlatDefIdx.get(nr.name());
                    if (fnOrClsDefIdx != null && fnOrClsDefIdx < defIdx) {
                        List<Integer> fnIds = staticFnDefs.get(nr.name());
                        if (fnIds != null) {
                            for (int fid : fnIds) {
                                if (!enqueueLocalFn(hm, fid, visitedFns, exprWork)) {
                                    yield false;
                                }
                            }
                            yield true;
                        }
                        Integer cid = staticClassDefs.get(nr.name());
                        if (cid != null) {
                            HirClass cls = hm.clazz(cid);
                            if (cls != null) {
                                enqueueClassInit(cls, visitedClassInits, exprWork);
                                yield true;
                            }
                        }
                    }
                    if (!info.topLevelGlobals.containsKey(nr.name())
                            && isPureScalarBuiltin(nr.name())) {
                        yield true;
                    }
                }
                yield false;
            }
            case HirCallTarget.Super ignored -> false;
            case HirCallTarget.Interface ignored -> false;
            case HirCallTarget.JavaConstructor ignored ->
                    argsCannotCarryLocalCallbacks(call.args());
            case HirCallTarget.JavaMethod ignored -> argsCannotCarryLocalCallbacks(call.args());
            case HirCallTarget.Safe ignored -> false;
            case HirCallTarget.OverloadDispatch ignored -> false;
        };
    }

    private static boolean isPureScalarBuiltin(String name) {
        return switch (name) {
            case "assert",
                    "byte",
                    "short",
                    "int",
                    "long",
                    "float16",
                    "bfloat16",
                    "float",
                    "double",
                    "bool",
                    "char",
                    "typeof",
                    "classof" ->
                    true;
            default -> false;
        };
    }

    private static boolean argsCannotCarryLocalCallbacks(List<HirCallArg> args) {
        for (HirCallArg a : args) {
            if (!a.spread() && isCallbackFreeScalarExpr(a.value())) {
                continue;
            }
            return false;
        }
        return true;
    }

    private static boolean exprsCannotCarryLocalCallbacks(List<HirExpr> exprs) {
        for (HirExpr e : exprs) {
            if (isCallbackFreeScalarExpr(e)) {
                continue;
            }
            return false;
        }
        return true;
    }

    private static boolean isCallbackFreeScalarExpr(HirExpr e) {
        return e.meta().kind().isPrimitive()
                || e.meta().stringType()
                || (e instanceof HirExpr.Const cst && cst.value() == null);
    }

    private static boolean enqueueLocalFn(
            HirModule hm, int fnId, Set<Integer> visitedFns, Deque<HirExpr> exprWork) {
        if (fnId < 0) {
            return false;
        }
        HirFunction fn = hm.function(fnId);
        if (fn == null) {
            return false;
        }
        if (visitedFns.add(fnId)) {
            for (HirParam p : fn.params()) {
                if (p.defaultValue() != null) {
                    exprWork.add(p.defaultValue());
                }
            }
            exprWork.addAll(fn.body());
        }
        return true;
    }

    private static void enqueueClassInit(
            HirClass cls, Set<Integer> visitedClassInits, Deque<HirExpr> exprWork) {
        if (visitedClassInits.add(cls.id())) {
            for (HirParam p : cls.params()) {
                if (p.defaultValue() != null) {
                    exprWork.add(p.defaultValue());
                }
            }
            exprWork.addAll(cls.body());
            for (HirConstructor ctor : cls.constructors()) {
                for (HirParam p : ctor.params()) {
                    if (p.defaultValue() != null) {
                        exprWork.add(p.defaultValue());
                    }
                }
                exprWork.addAll(ctor.preDelegateBody());
                for (HirCallArg a : ctor.delegateArgs()) {
                    exprWork.add(a.value());
                }
                exprWork.addAll(ctor.body());
            }
        }
    }

    private interface ShadowChildConsumer {
        void accept(HirExpr child, Set<String> shadowed);
    }

    private static void forEachWithShadowing(
            HirExpr expr, Set<String> shadowed, ShadowChildConsumer consumer) {
        switch (expr) {
            case HirExpr.Block b -> {
                Set<String> next =
                        b.opensNamespaceScope()
                                ? extendShadow(shadowed, b.declaredNames())
                                : shadowed;
                for (HirExpr s : b.statements()) {
                    consumer.accept(s, next);
                }
            }
            case HirExpr.Try t -> {
                Set<String> tryShadow =
                        t.tryOpensNamespaceScope()
                                ? extendShadow(shadowed, t.tryDeclaredNames())
                                : shadowed;
                for (HirExpr s : t.tryBody()) {
                    consumer.accept(s, tryShadow);
                }
                for (HirExpr.HirCatch hc : t.catches()) {
                    Set<String> catchShadow =
                            hc.opensNamespaceScope()
                                    ? extendShadow(shadowed, hc.declaredNames())
                                    : shadowed;
                    for (HirExpr s : hc.body()) {
                        consumer.accept(s, catchShadow);
                    }
                }
                if (t.hasFinally()) {
                    Set<String> finShadow =
                            t.finallyOpensNamespaceScope()
                                    ? extendShadow(shadowed, t.finallyDeclaredNames())
                                    : shadowed;
                    for (HirExpr s : t.finallyBody()) {
                        consumer.accept(s, finShadow);
                    }
                }
            }
            case HirExpr.Parallel p -> {
                for (HirExpr.ParallelBranch br : p.branches()) {
                    consumer.accept(br.value(), shadowed);
                }
                if (p.hasJoin()) {
                    Set<String> joinShadow =
                            p.joinOpensNamespaceScope()
                                    ? extendShadow(shadowed, p.joinDeclaredNames())
                                    : shadowed;
                    for (HirExpr s : p.joinBody()) {
                        consumer.accept(s, joinShadow);
                    }
                }
            }
            default -> expr.forEachChild(c -> consumer.accept(c, shadowed));
        }
    }

    private static Set<String> extendShadow(Set<String> base, String[] names) {
        if (names == null || names.length == 0) {
            return base;
        }
        Set<String> out = new HashSet<>(base);
        for (String n : names) {
            out.add(n);
        }
        return out;
    }

    private static HirExpr unwrapAnnotations(HirExpr expr) {
        HirExpr cur = expr;
        while (true) {
            if (cur instanceof HirExpr.Annotation a
                    && (a.op() instanceof AnnotationOp.TypeApply
                            || a.op() instanceof AnnotationOp.Narrow)) {
                cur = a.operand();
            } else if (cur instanceof HirExpr.OverloadSelect os) {
                cur = os.set();
            } else {
                return cur;
            }
        }
    }
}
