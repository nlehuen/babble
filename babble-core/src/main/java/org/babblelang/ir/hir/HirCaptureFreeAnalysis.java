package org.babblelang.ir.hir;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.opt.HirRewriter;

/**
 * Greatest-fixed-point analysis identifying capture-free static {@link HirFunction}s that never
 * access a closure {@link org.babblelang.runtime.jvm.Namespace}, {@code this}, or first-class
 * {@code recurse} ({@code BIP065-D3}).
 *
 * <p>Qualifying functions omit the leading {@code (CompiledFunction self, Object thiz)} JVM
 * parameters and compile to plain Java static methods invoked via direct {@code 3 B} {@code
 * INVOKESTATIC}.
 */
public final class HirCaptureFreeAnalysis {
    private HirCaptureFreeAnalysis() {}

    /**
     * Whether {@code callee} is a side-effect-free, statically proven initialized binding whose
     * evaluation may be omitted when calling a capture-free static function directly via {@code
     * INVOKESTATIC}.
     */
    public static boolean isPureDefinedStaticCallee(HirExpr callee) {
        if (callee instanceof HirExpr.NameRead nr) {
            return nr.finalBinding() && nr.definitelyDefined() && nr.meta().checkedType() == null;
        }
        if (callee instanceof HirExpr.ModuleExportGet meg) {
            return meg.target().definitelyInitialized()
                    && meg.meta().checkedType() == null
                    && isPureDefinedStaticCallee(meg.receiver());
        }
        return false;
    }

    /**
     * Whether {@code r.classRef()} is side-effect-free and guaranteed initialized, allowing {@code
     * DirectNew} on a {@code singletonBabbleClass} target to omit evaluating {@code classRef}
     * completely ({@code BIP065-D5}).
     */
    public static boolean canElideSingletonClassRef(HirExpr.DirectNew r) {
        if (r == null || !r.singletonBabbleClass() || r.classJvmName() == null) {
            return false;
        }
        HirExpr ref = r.classRef();
        if (ref == null || (ref instanceof HirExpr.Const c && c.value() == null)) {
            return true;
        }
        if (ref.meta().checkedType() != null) {
            return false;
        }
        if (ref instanceof HirExpr.ThisRef) {
            return true;
        }
        if (ref instanceof HirExpr.VarRead vr) {
            return vr.var().definitelyDefined() || !vr.var().mayBeUndefined();
        }
        return isPureDefinedStaticCallee(ref);
    }

    public static Set<Integer> compute(HirModule module) {
        return compute(
                module.topLevelStatements(),
                module.functions(),
                module.classes(),
                module.interfaces(),
                module.topLevelDeclaredNames(),
                module.topLevelDeclaredFinals());
    }

    public static Set<Integer> compute(
            List<HirExpr> topLevelStatements,
            Map<Integer, HirFunction> functions,
            Map<Integer, HirClass> classes,
            Map<Integer, HirInterface> interfaces,
            String[] topDeclared,
            boolean[] topFinals) {
        Set<Integer> staticBlockFunctionIds = collectStaticBlockFunctionIds(classes, interfaces);
        Map<String, Integer> topCaptureFreeClasses =
                collectTopLevelCaptureFreeClasses(
                        topLevelStatements, classes, topDeclared, topFinals);

        Set<Integer> candidates = new HashSet<>();
        for (HirFunction fn : functions.values()) {
            if (isInitialCandidate(fn, staticBlockFunctionIds)) {
                candidates.add(fn.id());
            }
        }
        if (candidates.isEmpty()) {
            return Set.of();
        }

        boolean changed = true;
        while (changed) {
            changed = false;
            var it = candidates.iterator();
            while (it.hasNext()) {
                int fnId = it.next();
                HirFunction fn = functions.get(fnId);
                if (fn == null || bodyNeedsClosure(fn, candidates, topCaptureFreeClasses)) {
                    it.remove();
                    changed = true;
                }
            }
        }
        return Set.copyOf(candidates);
    }

    /** Refreshes {@code captureFreeStatic} on {@code module.ownExportedFunctions()} post-opt. */
    public static HirModule syncOwnExportedFunctions(HirModule module) {
        if (module.ownExportedFunctions().isEmpty()) {
            return module;
        }
        Set<Integer> captureFree = compute(module);
        Map<String, LoweringTargets.ExportedFunctionTarget> updated = null;
        for (Map.Entry<String, LoweringTargets.ExportedFunctionTarget> e :
                module.ownExportedFunctions().entrySet()) {
            LoweringTargets.ExportedFunctionTarget t = e.getValue();
            if (t.targetFunctionId() >= 0 && module.className().equals(t.ownerJvmName())) {
                boolean cf = !t.isStaticMethod() && captureFree.contains(t.targetFunctionId());
                if (cf != t.captureFreeStatic()) {
                    if (updated == null) {
                        updated = new LinkedHashMap<>(module.ownExportedFunctions());
                    }
                    updated.put(e.getKey(), t.withCaptureFreeStatic(cf));
                }
            }
        }
        return updated != null ? module.withOwnExportedFunctions(updated) : module;
    }

    private static boolean isInitialCandidate(HirFunction fn, Set<Integer> staticBlockFunctionIds) {
        if (fn.isCompiledClassMethod()
                || fn.isInterfaceDefault()
                || fn.namespaceScope()
                || !fn.capturedVars().isEmpty()
                || !fn.hasSpec()
                || staticBlockFunctionIds.contains(fn.id())) {
            return false;
        }
        for (HirParam p : fn.params()) {
            if (p.var() == null) {
                return false;
            }
        }
        for (HirVar v : fn.declaredVars()) {
            if (v.kind() == VariableKind.THIS && v.used()) {
                return false;
            }
            if (v.kind() == VariableKind.RECURSE
                    && v.used()
                    && (v.cell() || v.isCaptured() || bodyReadsVarOrRecurse(fn, v.id()))) {
                return false;
            }
        }
        return true;
    }

    public static boolean bodyReadsVarOrRecurse(HirFunction fn, int varId) {
        boolean[] found = {false};
        for (HirParam p : fn.params()) {
            if (p.defaultValue() != null) {
                scanVarOrRecurse(p.defaultValue(), varId, found);
                if (found[0]) {
                    return true;
                }
            }
        }
        for (HirExpr stmt : fn.body()) {
            scanVarOrRecurse(stmt, varId, found);
            if (found[0]) {
                return true;
            }
        }
        return false;
    }

    private static void scanVarOrRecurse(HirExpr expr, int varId, boolean[] found) {
        if (expr == null || found[0]) {
            return;
        }
        if (expr instanceof HirExpr.RecurseRef r && (r.var() == null || r.var().id() == varId)) {
            found[0] = true;
            return;
        }
        if (expr instanceof HirExpr.VarRead v && v.var().id() == varId) {
            found[0] = true;
            return;
        }
        HirRewriter.rewriteChildren(
                expr,
                child -> {
                    scanVarOrRecurse(child, varId, found);
                    return child;
                });
    }

    private static boolean bodyNeedsClosure(
            HirFunction fn, Set<Integer> captureFree, Map<String, Integer> topCaptureFreeClasses) {
        boolean[] needed = {false};
        for (HirParam p : fn.params()) {
            if (p.defaultValue() != null) {
                scanNeedsClosure(p.defaultValue(), captureFree, topCaptureFreeClasses, needed);
                if (needed[0]) {
                    return true;
                }
            }
        }
        for (HirExpr stmt : fn.body()) {
            scanNeedsClosure(stmt, captureFree, topCaptureFreeClasses, needed);
            if (needed[0]) {
                return true;
            }
        }
        return false;
    }

    private static void scanNeedsClosure(
            HirExpr expr,
            Set<Integer> captureFree,
            Map<String, Integer> topCaptureFreeClasses,
            boolean[] needed) {
        if (expr == null || needed[0]) {
            return;
        }
        switch (expr) {
            case HirExpr.NameRead ignored -> {
                needed[0] = true;
                return;
            }
            case HirExpr.NameAssign ignored -> {
                needed[0] = true;
                return;
            }
            case HirExpr.Def d -> {
                if (d.var() == null && d.target().kind() != LoweringTargets.DefKind.STATIC) {
                    needed[0] = true;
                    return;
                }
            }
            case HirExpr.DirectBabbleCall dc -> {
                boolean calleeIsPureStatic =
                        isPureDefinedStaticCallee(dc.callee())
                                && (dc.externalTarget() != null
                                        ? dc.externalTarget().captureFreeStatic()
                                        : captureFree.contains(dc.targetFunctionId()));
                if (!calleeIsPureStatic) {
                    scanNeedsClosure(dc.callee(), captureFree, topCaptureFreeClasses, needed);
                }
                for (HirExpr arg : dc.args()) {
                    scanNeedsClosure(arg, captureFree, topCaptureFreeClasses, needed);
                }
                return;
            }
            case HirExpr.DirectNew rn -> {
                if (!canElideSingletonClassRef(rn)
                        && !canUseStaticRecordClass(rn, topCaptureFreeClasses)) {
                    scanNeedsClosure(rn.classRef(), captureFree, topCaptureFreeClasses, needed);
                }
                for (HirExpr arg : rn.args()) {
                    scanNeedsClosure(arg, captureFree, topCaptureFreeClasses, needed);
                }
                return;
            }
            case HirExpr.JavaMethodCall jm -> {
                if (jm.receiver() != null
                        && (!jm.target().isStatic() || !jm.pureStaticReceiver())) {
                    scanNeedsClosure(jm.receiver(), captureFree, topCaptureFreeClasses, needed);
                }
                for (HirExpr arg : jm.args()) {
                    scanNeedsClosure(arg, captureFree, topCaptureFreeClasses, needed);
                }
                return;
            }
            case HirExpr.JavaConstructorCall jc -> {
                if (jc.callee() != null && !jc.pureStaticCallee()) {
                    scanNeedsClosure(jc.callee(), captureFree, topCaptureFreeClasses, needed);
                }
                for (HirExpr arg : jc.args()) {
                    scanNeedsClosure(arg, captureFree, topCaptureFreeClasses, needed);
                }
                return;
            }
            case HirExpr.JavaFieldGet jg -> {
                if (jg.receiver() != null
                        && (!jg.target().isStatic() || !jg.pureStaticReceiver())) {
                    scanNeedsClosure(jg.receiver(), captureFree, topCaptureFreeClasses, needed);
                }
                return;
            }
            case HirExpr.JavaFieldAssign ja -> {
                if (ja.receiver() != null
                        && (!ja.target().isStatic() || !ja.pureStaticReceiver())) {
                    scanNeedsClosure(ja.receiver(), captureFree, topCaptureFreeClasses, needed);
                }
                scanNeedsClosure(ja.value(), captureFree, topCaptureFreeClasses, needed);
                return;
            }
            case HirExpr.ThisRef ignored -> {
                needed[0] = true;
                return;
            }
            case HirExpr.RecurseRef ignored -> {
                needed[0] = true;
                return;
            }
            case HirExpr.SuperCall c -> {
                if (c.thisVar() == null
                        || (c.superTypeRef() != null && c.superTypeRef().rootVar() == null)) {
                    needed[0] = true;
                    return;
                }
            }
            case HirExpr.Block b -> {
                if (b.declaredVars().isEmpty() && b.opensNamespaceScope()) {
                    needed[0] = true;
                    return;
                }
            }
            case HirExpr.Try t -> {
                if ((t.tryDeclaredVars().isEmpty() && t.tryOpensNamespaceScope())
                        || (t.finallyDeclaredVars().isEmpty() && t.finallyOpensNamespaceScope())) {
                    needed[0] = true;
                    return;
                }
                for (HirExpr.HirCatch cc : t.catches()) {
                    if (cc.declaredVars().isEmpty() && cc.opensNamespaceScope()) {
                        needed[0] = true;
                        return;
                    }
                }
            }
            case HirExpr.FunctionRef fr -> {
                // Capture-free non-closure FunctionRef uses SiteConstants.compiledFunction condy
                // without loading a Namespace! Only non-capture-free FunctionRefs need frameNs!
                if (!captureFree.contains(fr.functionId())) {
                    needed[0] = true;
                    return;
                }
            }
            case HirExpr.ClassExpr ignored -> {
                needed[0] = true;
                return;
            }
            case HirExpr.InterfaceExpr ignored -> {
                needed[0] = true;
                return;
            }
            default -> {}
        }
        HirRewriter.rewriteChildren(
                expr,
                child -> {
                    scanNeedsClosure(child, captureFree, topCaptureFreeClasses, needed);
                    return child;
                });
    }

    private static boolean canUseStaticRecordClass(
            HirExpr.DirectNew r, Map<String, Integer> topLevelCaptureFreeClasses) {
        if (r.classJvmName() == null || r.classRefIsInstance()) {
            return false;
        }
        if (r.classRef() == null
                || (r.classRef() instanceof HirExpr.Const c && c.value() == null)) {
            return true;
        }
        return r.classId() >= 0
                && r.classRef() instanceof HirExpr.NameRead nr
                && nr.finalBinding()
                && nr.definitelyDefined()
                && nr.meta().checkedType() == null
                && Integer.valueOf(r.classId()).equals(topLevelCaptureFreeClasses.get(nr.name()));
    }

    private static Set<Integer> collectStaticBlockFunctionIds(
            Map<Integer, HirClass> classes, Map<Integer, HirInterface> interfaces) {
        Set<Integer> ids = new HashSet<>();
        for (HirClass cls : classes.values()) {
            collectStaticBlockFns(cls.staticBlock(), ids);
        }
        for (HirInterface iface : interfaces.values()) {
            collectStaticBlockFns(iface.staticBlock(), ids);
        }
        return ids;
    }

    private static void collectStaticBlockFns(HirStaticBlock block, Set<Integer> out) {
        if (block == null) {
            return;
        }
        for (HirExpr stmt : block.body()) {
            HirExpr u = HirRewriter.unwrapTransparent(stmt);
            if (u instanceof HirExpr.Def d && d.target().kind() == LoweringTargets.DefKind.STATIC) {
                HirExpr val = HirRewriter.unwrapTransparent(d.value());
                if (val instanceof HirExpr.FunctionRef ref) {
                    out.add(ref.functionId());
                } else if (val instanceof HirExpr.MakeOverloadSet mos) {
                    for (HirExpr op : mos.operands()) {
                        if (HirRewriter.unwrapTransparent(op) instanceof HirExpr.FunctionRef ref) {
                            out.add(ref.functionId());
                        }
                    }
                }
            }
        }
    }

    public static Map<String, Integer> collectTopLevelCaptureFreeClasses(
            List<HirExpr> topLevelStatements,
            Map<Integer, HirClass> classes,
            String[] topDeclared,
            boolean[] topFinals) {
        if (topDeclared == null || topFinals == null) {
            return Map.of();
        }
        Set<String> immutable = new HashSet<>();
        for (int i = 0; i < topDeclared.length && i < topFinals.length; i++) {
            if (topFinals[i]) {
                immutable.add(topDeclared[i]);
            }
        }
        Map<String, Integer> out = new HashMap<>();
        for (HirExpr stmt : topLevelStatements) {
            HirExpr u = HirRewriter.unwrapTransparent(stmt);
            if (u instanceof HirExpr.Def d
                    && d.var() == null
                    && d.target().kind() == LoweringTargets.DefKind.LEXICAL
                    && immutable.contains(d.name())
                    && HirRewriter.unwrapTransparent(d.value()) instanceof HirExpr.ClassExpr ce) {
                HirClass cls = classes.get(ce.classId());
                if (cls != null
                        && !cls.isObject()
                        && !cls.isEnum()
                        && cls.hasCompiledClass()
                        && cls.capturedVars().isEmpty()) {
                    out.put(d.name(), cls.id());
                }
            }
        }
        return out;
    }
}
