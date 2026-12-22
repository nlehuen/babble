package org.babblelang.opt.hir;

import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.ModuleDescriptor;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.common.LogicalPaths;
import org.babblelang.ir.egraph.ENodeConstFolder;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirEnumInfo;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirInterface;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirStaticBlock;
import org.babblelang.opt.HirPurity;
import org.babblelang.opt.HirRewriter;
import org.babblelang.runtime.jvm.Module;

/**
 * Module-level constant propagation and static TDZ-safety prefix analysis ({@code BIP064-D5},
 * {@code BIP076-D2}).
 *
 * <p>Handles intra-module immutable top-level {@code def} propagation (bounded by a strict static
 * TDZ-safe prefix so no statement before a folded {@code def} can execute user code, throw, mutate
 * {@code var}, or escape) and cross-module {@link HirExpr.ModuleExportGet} folding across scalar
 * primitives (including {@code float16}/{@code bfloat16}), {@code string}, {@code null}, and
 * compiled {@code enum} constants.
 */
final class ModuleConstFolder {
    private ModuleConstFolder() {}

    static boolean isTrustedJavaPackagePrefix(String pkg) {
        return pkg != null
                && ("java".equals(pkg)
                        || pkg.startsWith("java.")
                        || "javax".equals(pkg)
                        || pkg.startsWith("javax.")
                        || "org.babblelang.runtime".equals(pkg)
                        || pkg.startsWith("org.babblelang.runtime."));
    }

    static HirExpr tryFoldModuleExportGet(
            HirExpr.ModuleExportGet g, HirModule module, int optLevel) {
        LoweringTargets.ModuleExportTarget target = g.target();
        Object val = target.constantValue();
        if (val == null
                || !target.definitelyInitialized()
                || g.meta().checkedType() != null
                || !HirPurity.isPureNothrowTerminating(g.receiver(), module)) {
            return null;
        }
        if (val == ModuleDescriptor.ExportedNullConstant.INSTANCE) {
            if (optLevel < 2
                    || g.meta().kind() != PrimitiveKind.NONE
                    || g.meta().wideningRank() >= 0) {
                return null;
            }
            return new HirExpr.Const(null, g.meta().withEffects(EffectSet.EMPTY));
        }
        if (val instanceof ModuleDescriptor.ExportedEnumConstant eec) {
            if (optLevel < 2
                    || g.meta().kind() != PrimitiveKind.NONE
                    || g.meta().wideningRank() >= 0) {
                return null;
            }
            return new HirExpr.EnumConstRef(
                    null,
                    -1,
                    eec.jvmName(),
                    eec.typeId(),
                    eec.enumName(),
                    eec.constantName(),
                    eec.ordinal(),
                    g.meta().withEffects(EffectSet.EMPTY));
        }
        if (val instanceof String s) {
            if (g.meta().kind() != PrimitiveKind.NONE
                    || g.meta().wideningRank() >= 0
                    || s.length() > ENodeConstFolder.MAX_FOLDED_STRING_LENGTH) {
                return null;
            }
            return new HirExpr.Const(s, stringConstMeta(g.meta()));
        }
        PrimitiveKind kind = HirConstFolder.primitiveKindOf(val);
        if (!kind.isPrimitive() || g.meta().kind() != kind) {
            return null;
        }
        return HirConstFolder.applyWidening(val, kind, g.meta().withEffects(EffectSet.EMPTY));
    }

    static final class LocalConstScope {
        private final Map<String, Object> prefixDefs;
        private final Map<String, Object> allDefs;
        private final boolean inTopLevel;

        private LocalConstScope(
                Map<String, Object> prefixDefs, Map<String, Object> allDefs, boolean inTopLevel) {
            this.prefixDefs = prefixDefs;
            this.allDefs = allDefs;
            this.inTopLevel = inTopLevel;
        }

        LocalConstScope forBody(int ownerId, int fnId) {
            boolean top = ownerId == 0 && fnId == -1;
            return top == inTopLevel ? this : new LocalConstScope(prefixDefs, allDefs, top);
        }
    }

    static HirExpr tryFoldLocalNameRead(
            HirExpr.NameRead nr, LocalConstScope scope, HirModule module) {
        if ((scope.prefixDefs.isEmpty() && scope.allDefs.isEmpty())
                || !nr.finalBinding()
                || nr.meta().checkedType() != null) {
            return null;
        }
        Object val = scope.prefixDefs.get(nr.name());
        if (val == null && scope.inTopLevel && nr.definitelyDefined()) {
            val = scope.allDefs.get(nr.name());
        }
        if (val == null) {
            return null;
        }
        if (val == ModuleDescriptor.ExportedNullConstant.INSTANCE) {
            if (nr.meta().kind() != PrimitiveKind.NONE || nr.meta().wideningRank() >= 0) {
                return null;
            }
            return new HirExpr.Const(null, nr.meta().withEffects(EffectSet.EMPTY));
        }
        if (val instanceof ModuleDescriptor.ExportedEnumConstant eec) {
            if (nr.meta().kind() != PrimitiveKind.NONE || nr.meta().wideningRank() >= 0) {
                return null;
            }
            HirClass localCls = HirEnumOpt.findEnumClass(module, eec.typeId());
            int localClassId = localCls != null ? localCls.id() : -1;
            return new HirExpr.EnumConstRef(
                    null,
                    localClassId,
                    eec.jvmName(),
                    eec.typeId(),
                    eec.enumName(),
                    eec.constantName(),
                    eec.ordinal(),
                    nr.meta().withEffects(EffectSet.EMPTY));
        }
        if (val instanceof String s) {
            if (nr.meta().kind() != PrimitiveKind.NONE
                    || nr.meta().wideningRank() >= 0
                    || s.length() > ENodeConstFolder.MAX_FOLDED_STRING_LENGTH) {
                return null;
            }
            return new HirExpr.Const(s, stringConstMeta(nr.meta()));
        }
        PrimitiveKind kind = HirConstFolder.primitiveKindOf(val);
        if (!kind.isPrimitive() || nr.meta().kind() != kind) {
            return null;
        }
        return HirConstFolder.applyWidening(val, kind, nr.meta().withEffects(EffectSet.EMPTY));
    }

    private static ExprMeta stringConstMeta(ExprMeta meta) {
        return new ExprMeta(
                meta.span(),
                meta.inlineSite(),
                PrimitiveKind.NONE,
                -1,
                null,
                EffectSet.EMPTY,
                true,
                true,
                true,
                false,
                null,
                true,
                true,
                false);
    }

    static Map<String, Object> collectTopLevelConstDefs(
            HirModule module, List<HirExpr> topLevelStmts) {
        Map<String, Object> out = new LinkedHashMap<>();
        Set<String> immutableTopDefs = collectImmutableTopDefs(module);
        if (immutableTopDefs.isEmpty()) {
            return out;
        }
        Set<String> blocked = CrossModuleInlineExporter.collectBlockedConstNames(module, false);
        scanAllTopLevelConstDefs(
                module, topLevelStmts, immutableTopDefs, blocked, new HashSet<>(), out, false);
        return out;
    }

    static LocalConstScope collectLocalConstScope(HirModule module) {
        Map<String, Object> prefixDefs = new LinkedHashMap<>();
        Map<String, Object> allDefs = new LinkedHashMap<>();
        populateLocalConstScope(module, module.topLevelStatements(), prefixDefs, allDefs);
        return new LocalConstScope(prefixDefs, allDefs, false);
    }

    static List<HirExpr> refreshIfChanged(
            HirModule module,
            List<HirExpr> origStmts,
            List<HirExpr> newStmts,
            LocalConstScope scope) {
        if (newStmts != origStmts) {
            scope.prefixDefs.clear();
            scope.allDefs.clear();
            populateLocalConstScope(module, newStmts, scope.prefixDefs, scope.allDefs);
        }
        return newStmts;
    }

    private static Set<String> collectImmutableTopDefs(HirModule module) {
        Set<String> immutableTopDefs = new HashSet<>();
        String[] topNames = module.topLevelDeclaredNames();
        boolean[] topFinals = module.topLevelDeclaredFinals();
        for (int i = 0; i < topNames.length && i < topFinals.length; i++) {
            if (topFinals[i]) {
                immutableTopDefs.add(topNames[i]);
            }
        }
        return immutableTopDefs;
    }

    private static void populateLocalConstScope(
            HirModule module,
            List<HirExpr> topLevelStmts,
            Map<String, Object> prefixDefs,
            Map<String, Object> allDefs) {
        Set<String> immutableTopDefs = collectImmutableTopDefs(module);
        if (immutableTopDefs.isEmpty()) {
            return;
        }
        Set<String> blocked = CrossModuleInlineExporter.collectBlockedConstNames(module, true);
        Set<String> topDeclaredNames = Set.of(module.topLevelDeclaredNames());
        scanAllTopLevelConstDefs(
                module, topLevelStmts, immutableTopDefs, blocked, new HashSet<>(), allDefs, true);
        Set<String> rejected = new HashSet<>();
        Set<String> verifiedNonCyclicImports = collectVerifiedNonCyclicImports(module, rejected);
        Set<String> tdzSafeDefs = new HashSet<>();
        Set<String> trustedPkgDefs = new HashSet<>();
        boolean[] prefixSafe = {true};
        scanTdzSafePrefixConstDefs(
                module,
                topLevelStmts,
                immutableTopDefs,
                topDeclaredNames,
                blocked,
                new HashSet<>(),
                verifiedNonCyclicImports,
                rejected,
                tdzSafeDefs,
                trustedPkgDefs,
                prefixSafe,
                prefixDefs);
    }

    private static void scanAllTopLevelConstDefs(
            HirModule module,
            List<HirExpr> stmts,
            Set<String> immutableTopDefs,
            Set<String> blocked,
            Set<String> seenTopDefs,
            Map<String, Object> localConstDefs,
            boolean requireDefinitelyDefinedAlias) {
        for (HirExpr stmt : stmts) {
            if (isTransparentTopBlock(stmt)) {
                scanAllTopLevelConstDefs(
                        module,
                        ((HirExpr.Block) stmt).statements(),
                        immutableTopDefs,
                        blocked,
                        seenTopDefs,
                        localConstDefs,
                        requireDefinitelyDefinedAlias);
                continue;
            }
            HirExpr unwrapped = HirRewriter.unwrapTransparent(stmt);
            if (!(unwrapped instanceof HirExpr.Def d)
                    || d.var() != null
                    || d.target().kind() != LoweringTargets.DefKind.LEXICAL) {
                continue;
            }
            if (!seenTopDefs.add(d.name())) {
                localConstDefs.remove(d.name());
                blocked.add(d.name());
                continue;
            }
            if (d.value() == null
                    || d.meta().wideningRank() >= 0
                    || !immutableTopDefs.contains(d.name())
                    || blocked.contains(d.name())) {
                continue;
            }
            Object extracted =
                    extractConstantValue(
                            HirRewriter.unwrapTransparent(d.value()),
                            d,
                            module,
                            localConstDefs,
                            requireDefinitelyDefinedAlias);
            if (extracted != null) {
                localConstDefs.put(d.name(), extracted);
            }
        }
    }

    private static void scanTdzSafePrefixConstDefs(
            HirModule module,
            List<HirExpr> stmts,
            Set<String> immutableTopDefs,
            Set<String> topDeclaredNames,
            Set<String> blocked,
            Set<String> seenTopDefs,
            Set<String> verifiedNonCyclicImports,
            Set<String> rejected,
            Set<String> tdzSafeDefs,
            Set<String> trustedPkgDefs,
            boolean[] prefixSafe,
            Map<String, Object> localConstDefs) {
        for (HirExpr stmt : stmts) {
            if (!prefixSafe[0]) {
                return;
            }
            if (isTransparentTopBlock(stmt)) {
                scanTdzSafePrefixConstDefs(
                        module,
                        ((HirExpr.Block) stmt).statements(),
                        immutableTopDefs,
                        topDeclaredNames,
                        blocked,
                        seenTopDefs,
                        verifiedNonCyclicImports,
                        rejected,
                        tdzSafeDefs,
                        trustedPkgDefs,
                        prefixSafe,
                        localConstDefs);
                continue;
            }
            HirExpr unwrapped = HirRewriter.unwrapTransparent(stmt);
            if (unwrapped instanceof HirExpr.Const) {
                continue;
            }
            if (!(unwrapped instanceof HirExpr.Def d)
                    || d.var() != null
                    || d.target().kind() != LoweringTargets.DefKind.LEXICAL
                    || !immutableTopDefs.contains(d.name())) {
                prefixSafe[0] = false;
                return;
            }
            if (!isTdzSafeTopLevelInit(
                    d.value(),
                    d.name(),
                    module,
                    topDeclaredNames,
                    blocked,
                    tdzSafeDefs,
                    trustedPkgDefs,
                    verifiedNonCyclicImports,
                    rejected,
                    false)) {
                prefixSafe[0] = false;
                return;
            }
            tdzSafeDefs.add(d.name());
            if (isTrustedJavaPackageChain(d.value(), topDeclaredNames, blocked, trustedPkgDefs)) {
                trustedPkgDefs.add(d.name());
            }
            if (!seenTopDefs.add(d.name())) {
                localConstDefs.remove(d.name());
                blocked.add(d.name());
                continue;
            }
            if (d.value() == null || d.meta().wideningRank() >= 0 || blocked.contains(d.name())) {
                continue;
            }
            Object extracted =
                    extractConstantValue(
                            HirRewriter.unwrapTransparent(d.value()),
                            d,
                            module,
                            localConstDefs,
                            false);
            if (extracted != null) {
                localConstDefs.put(d.name(), extracted);
            }
        }
    }

    private static boolean isTransparentTopBlock(HirExpr stmt) {
        return stmt instanceof HirExpr.Block b
                && !b.opensNamespaceScope()
                && b.declaredVars().isEmpty()
                && b.innerWideningRank() < 0
                && b.meta().wideningRank() < 0
                && b.meta().checkedType() == null;
    }

    private static Object extractConstantValue(
            HirExpr val,
            HirExpr.Def d,
            HirModule module,
            Map<String, Object> localConstDefs,
            boolean requireDefinitelyDefinedAlias) {
        if (val instanceof HirExpr.Const c
                && c.meta().checkedType() == null
                && c.meta().wideningRank() < 0
                && d.value().meta().wideningRank() < 0) {
            if (c.value() == null) {
                return c.meta().kind() == PrimitiveKind.NONE
                        ? ModuleDescriptor.ExportedNullConstant.INSTANCE
                        : null;
            }
            if (c.value() instanceof String s) {
                return (c.meta().kind() == PrimitiveKind.NONE
                                && s.length() <= ENodeConstFolder.MAX_FOLDED_STRING_LENGTH)
                        ? s
                        : null;
            }
            PrimitiveKind pk = HirConstFolder.primitiveKindOf(c.value());
            return (pk.isPrimitive() && c.meta().kind() == pk) ? c.value() : null;
        }
        if (val instanceof HirExpr.EnumConstRef ecr
                && ecr.meta().checkedType() == null
                && ecr.meta().wideningRank() < 0
                && d.value().meta().wideningRank() < 0
                && HirEnumOpt.isPureEnumRef(ecr, module)) {
            return toExportedEnumConstant(ecr, module);
        }
        if (val instanceof HirExpr.NameRead nr
                && nr.finalBinding()
                && (!requireDefinitelyDefinedAlias || nr.definitelyDefined())
                && nr.meta().checkedType() == null
                && nr.meta().wideningRank() < 0
                && d.value().meta().wideningRank() < 0) {
            Object aliased = localConstDefs.get(nr.name());
            if (aliased == null) {
                return null;
            }
            if (aliased == ModuleDescriptor.ExportedNullConstant.INSTANCE
                    || aliased instanceof ModuleDescriptor.ExportedEnumConstant
                    || aliased instanceof String) {
                return nr.meta().kind() == PrimitiveKind.NONE ? aliased : null;
            }
            PrimitiveKind pk = HirConstFolder.primitiveKindOf(aliased);
            return (pk.isPrimitive() && nr.meta().kind() == pk) ? aliased : null;
        }
        return null;
    }

    private static ModuleDescriptor.ExportedEnumConstant toExportedEnumConstant(
            HirExpr.EnumConstRef ecr, HirModule module) {
        if (ecr.typeId() == null || ecr.constantName() == null || ecr.ordinal() < 0) {
            return null;
        }
        String jvmName = ecr.externalEnumJvmName();
        if (ecr.classId() >= 0) {
            HirClass cls = module.clazz(ecr.classId());
            if (cls == null
                    || !cls.isEnum()
                    || cls.isObject()
                    || !cls.hasCompiledClass()
                    || cls.jvmName() == null) {
                return null;
            }
            if (jvmName == null) {
                jvmName = cls.jvmName();
            }
        } else {
            HirClass cls = HirEnumOpt.findEnumClass(module, ecr.typeId());
            if (cls != null) {
                if (!cls.isEnum()
                        || cls.isObject()
                        || !cls.hasCompiledClass()
                        || cls.jvmName() == null) {
                    return null;
                }
                if (jvmName == null) {
                    jvmName = cls.jvmName();
                }
            } else if (jvmName == null) {
                jvmName = module.allClassJvmNames().get(ecr.typeId());
            }
        }
        if (jvmName == null) {
            return null;
        }
        return new ModuleDescriptor.ExportedEnumConstant(
                ecr.typeId(), ecr.enumName(), jvmName, ecr.constantName(), ecr.ordinal());
    }

    private static Set<String> collectVerifiedNonCyclicImports(
            HirModule module, Set<String> rejected) {
        Set<String> nonCyclic = new HashSet<>();
        for (HirExpr s : module.topLevelStatements()) {
            scanModuleExportTargets(s, nonCyclic, rejected);
        }
        for (var fn : module.functions().values()) {
            for (var p : fn.params()) {
                scanModuleExportTargets(p.defaultValue(), nonCyclic, rejected);
            }
            for (HirExpr s : fn.body()) {
                scanModuleExportTargets(s, nonCyclic, rejected);
            }
        }
        for (HirClass cls : module.classes().values()) {
            for (var p : cls.params()) {
                scanModuleExportTargets(p.defaultValue(), nonCyclic, rejected);
            }
            for (HirExpr s : cls.body()) {
                scanModuleExportTargets(s, nonCyclic, rejected);
            }
            for (var ctor : cls.constructors()) {
                for (var p : ctor.params()) {
                    scanModuleExportTargets(p.defaultValue(), nonCyclic, rejected);
                }
                for (HirExpr s : ctor.preDelegateBody()) {
                    scanModuleExportTargets(s, nonCyclic, rejected);
                }
                for (HirCallArg a : ctor.delegateArgs()) {
                    scanModuleExportTargets(a.value(), nonCyclic, rejected);
                }
                for (HirExpr s : ctor.body()) {
                    scanModuleExportTargets(s, nonCyclic, rejected);
                }
            }
            if (cls.staticBlock() != null) {
                for (HirExpr s : cls.staticBlock().body()) {
                    scanModuleExportTargets(s, nonCyclic, rejected);
                }
            }
        }
        for (HirInterface iface : module.interfaces().values()) {
            for (HirExpr s : iface.body()) {
                scanModuleExportTargets(s, nonCyclic, rejected);
            }
            if (iface.staticBlock() != null) {
                for (HirExpr s : iface.staticBlock().body()) {
                    scanModuleExportTargets(s, nonCyclic, rejected);
                }
            }
        }
        nonCyclic.removeAll(rejected);
        return nonCyclic;
    }

    private static void scanModuleExportTargets(
            HirExpr expr, Set<String> nonCyclic, Set<String> rejected) {
        if (expr == null) {
            return;
        }
        if (expr instanceof HirExpr.ModuleExportGet meg
                && HirRewriter.unwrapTransparent(meg.receiver()) instanceof HirExpr.NameRead nr
                && nr.finalBinding()) {
            if (meg.target().definitelyInitialized()) {
                nonCyclic.add(nr.name());
            } else {
                rejected.add(nr.name());
            }
        }
        HirRewriter.rewriteChildren(
                expr,
                child -> {
                    scanModuleExportTargets(child, nonCyclic, rejected);
                    return child;
                });
    }

    private static boolean isTdzSafeStaticBlock(
            HirStaticBlock sb,
            HirModule module,
            Set<String> topDeclaredNames,
            Set<String> blocked,
            Set<String> tdzSafeDefs,
            Set<String> trustedPkgDefs,
            Set<String> verifiedNonCyclicImports,
            Set<String> rejected) {
        if (sb == null) {
            return true;
        }
        for (HirExpr stmt : sb.body()) {
            HirExpr u = HirRewriter.unwrapTransparent(stmt);
            if (u instanceof HirExpr.Const) {
                continue;
            }
            if (u instanceof HirExpr.Def d
                    && isTdzSafeTopLevelInit(
                            d.value(),
                            null,
                            module,
                            topDeclaredNames,
                            blocked,
                            tdzSafeDefs,
                            trustedPkgDefs,
                            verifiedNonCyclicImports,
                            rejected,
                            true)) {
                continue;
            }
            return false;
        }
        return true;
    }

    private static boolean isTdzSafeEnumInits(
            HirEnumInfo enumInfo,
            HirModule module,
            Set<String> topDeclaredNames,
            Set<String> blocked,
            Set<String> tdzSafeDefs,
            Set<String> trustedPkgDefs,
            Set<String> verifiedNonCyclicImports,
            Set<String> rejected) {
        if (enumInfo == null) {
            return true;
        }
        for (HirEnumInfo.HirEnumConstant c : enumInfo.constants()) {
            if (c.initExpr() != null
                    && !isTdzSafeTopLevelInit(
                            c.initExpr(),
                            null,
                            module,
                            topDeclaredNames,
                            blocked,
                            tdzSafeDefs,
                            trustedPkgDefs,
                            verifiedNonCyclicImports,
                            rejected,
                            true)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isTdzSafeTopLevelInit(
            HirExpr expr,
            String enclosingDefName,
            HirModule module,
            Set<String> topDeclaredNames,
            Set<String> blocked,
            Set<String> tdzSafeDefs,
            Set<String> trustedPkgDefs,
            Set<String> verifiedNonCyclicImports,
            Set<String> rejected,
            boolean inStaticBlock) {
        if (expr == null) {
            return true;
        }
        if (isTrustedJavaPackageChain(expr, topDeclaredNames, blocked, trustedPkgDefs)) {
            return true;
        }
        return switch (expr) {
            case HirExpr.Const ignored -> true;
            case HirExpr.FunctionRef ignored -> true;
            case HirExpr.CoreCollectionRef ignored -> true;
            case HirExpr.CoreExceptionRef ignored -> true;
            case HirExpr.ThisRef ignored -> inStaticBlock;
            case HirExpr.Literally ignored -> false;
            case HirExpr.MakeOverloadSet m -> {
                for (HirExpr op : m.operands()) {
                    if (!isTdzSafeTopLevelInit(
                            op,
                            null,
                            module,
                            topDeclaredNames,
                            blocked,
                            tdzSafeDefs,
                            trustedPkgDefs,
                            verifiedNonCyclicImports,
                            rejected,
                            inStaticBlock)) {
                        yield false;
                    }
                }
                yield true;
            }
            case HirExpr.NameRead nr -> nr.definitelyDefined() || tdzSafeDefs.contains(nr.name());
            case HirExpr.ModuleExportGet meg ->
                    meg.target().definitelyInitialized()
                            && isTdzSafeTopLevelInit(
                                    meg.receiver(),
                                    null,
                                    module,
                                    topDeclaredNames,
                                    blocked,
                                    tdzSafeDefs,
                                    trustedPkgDefs,
                                    verifiedNonCyclicImports,
                                    rejected,
                                    inStaticBlock);
            case HirExpr.EnumConstRef ecr ->
                    ecr.receiver() == null
                            || isTdzSafeTopLevelInit(
                                    ecr.receiver(),
                                    null,
                                    module,
                                    topDeclaredNames,
                                    blocked,
                                    tdzSafeDefs,
                                    trustedPkgDefs,
                                    verifiedNonCyclicImports,
                                    rejected,
                                    inStaticBlock);
            case HirExpr.Widen w ->
                    isTdzSafeTopLevelInit(
                            w.operand(),
                            null,
                            module,
                            topDeclaredNames,
                            blocked,
                            tdzSafeDefs,
                            trustedPkgDefs,
                            verifiedNonCyclicImports,
                            rejected,
                            inStaticBlock);
            case HirExpr.ProvenConvert pv ->
                    isTdzSafeTopLevelInit(
                            pv.operand(),
                            null,
                            module,
                            topDeclaredNames,
                            blocked,
                            tdzSafeDefs,
                            trustedPkgDefs,
                            verifiedNonCyclicImports,
                            rejected,
                            inStaticBlock);
            case HirExpr.Convert cv ->
                    !cv.isChecked()
                            && isTdzSafeTopLevelInit(
                                    cv.operand(),
                                    null,
                                    module,
                                    topDeclaredNames,
                                    blocked,
                                    tdzSafeDefs,
                                    trustedPkgDefs,
                                    verifiedNonCyclicImports,
                                    rejected,
                                    inStaticBlock);
            case HirExpr.JavaFieldGet jf ->
                    jf.target().isStatic()
                            && Modifier.isFinal(jf.target().field().getModifiers())
                            && (jf.pureStaticReceiver()
                                    || isTdzSafeTopLevelInit(
                                            jf.receiver(),
                                            null,
                                            module,
                                            topDeclaredNames,
                                            blocked,
                                            tdzSafeDefs,
                                            trustedPkgDefs,
                                            verifiedNonCyclicImports,
                                            rejected,
                                            inStaticBlock));
            case HirExpr.Unary u ->
                    u.meta().kind().isPrimitive()
                            && HirPurity.isPureNothrowTerminating(u, module)
                            && isTdzSafeTopLevelInit(
                                    u.operand(),
                                    null,
                                    module,
                                    topDeclaredNames,
                                    blocked,
                                    tdzSafeDefs,
                                    trustedPkgDefs,
                                    verifiedNonCyclicImports,
                                    rejected,
                                    inStaticBlock);
            case HirExpr.Binary b ->
                    (b.meta().kind().isPrimitive()
                                    || (b.op() == HirExpr.BinaryOp.ADD
                                            && b.left().meta().stringType()
                                            && b.right().meta().stringType()))
                            && HirPurity.isPureNothrowTerminating(b, module)
                            && isTdzSafeTopLevelInit(
                                    b.left(),
                                    null,
                                    module,
                                    topDeclaredNames,
                                    blocked,
                                    tdzSafeDefs,
                                    trustedPkgDefs,
                                    verifiedNonCyclicImports,
                                    rejected,
                                    inStaticBlock)
                            && isTdzSafeTopLevelInit(
                                    b.right(),
                                    null,
                                    module,
                                    topDeclaredNames,
                                    blocked,
                                    tdzSafeDefs,
                                    trustedPkgDefs,
                                    verifiedNonCyclicImports,
                                    rejected,
                                    inStaticBlock);
            case HirExpr.Logic l ->
                    isTdzSafeTopLevelInit(
                                    l.left(),
                                    null,
                                    module,
                                    topDeclaredNames,
                                    blocked,
                                    tdzSafeDefs,
                                    trustedPkgDefs,
                                    verifiedNonCyclicImports,
                                    rejected,
                                    inStaticBlock)
                            && isTdzSafeTopLevelInit(
                                    l.right(),
                                    null,
                                    module,
                                    topDeclaredNames,
                                    blocked,
                                    tdzSafeDefs,
                                    trustedPkgDefs,
                                    verifiedNonCyclicImports,
                                    rejected,
                                    inStaticBlock);
            case HirExpr.Is i ->
                    isTdzSafeTopLevelInit(
                            i.left(),
                            null,
                            module,
                            topDeclaredNames,
                            blocked,
                            tdzSafeDefs,
                            trustedPkgDefs,
                            verifiedNonCyclicImports,
                            rejected,
                            inStaticBlock);
            case HirExpr.TypeApply t ->
                    isTdzSafeTopLevelInit(
                            t.inner(),
                            null,
                            module,
                            topDeclaredNames,
                            blocked,
                            tdzSafeDefs,
                            trustedPkgDefs,
                            verifiedNonCyclicImports,
                            rejected,
                            inStaticBlock);
            case HirExpr.Block b -> {
                if (!b.declaredVars().isEmpty() || b.opensNamespaceScope()) {
                    yield false;
                }
                for (HirExpr s : b.statements()) {
                    if (!isTdzSafeTopLevelInit(
                            s,
                            null,
                            module,
                            topDeclaredNames,
                            blocked,
                            tdzSafeDefs,
                            trustedPkgDefs,
                            verifiedNonCyclicImports,
                            rejected,
                            inStaticBlock)) {
                        yield false;
                    }
                }
                yield true;
            }
            case HirExpr.ClassExpr ce -> {
                HirClass cls = module.clazz(ce.classId());
                yield cls != null
                        && !cls.isObject()
                        && isTdzSafeStaticBlock(
                                cls.staticBlock(),
                                module,
                                topDeclaredNames,
                                blocked,
                                tdzSafeDefs,
                                trustedPkgDefs,
                                verifiedNonCyclicImports,
                                rejected)
                        && isTdzSafeEnumInits(
                                cls.enumInfo(),
                                module,
                                topDeclaredNames,
                                blocked,
                                tdzSafeDefs,
                                trustedPkgDefs,
                                verifiedNonCyclicImports,
                                rejected);
            }
            case HirExpr.InterfaceExpr ie -> {
                HirInterface iface = module.iface(ie.interfaceId());
                yield iface != null
                        && isTdzSafeStaticBlock(
                                iface.staticBlock(),
                                module,
                                topDeclaredNames,
                                blocked,
                                tdzSafeDefs,
                                trustedPkgDefs,
                                verifiedNonCyclicImports,
                                rejected);
            }
            case HirExpr.DynamicCall dc ->
                    isVerifiedNonCyclicModuleImport(
                            dc,
                            enclosingDefName,
                            module,
                            topDeclaredNames,
                            blocked,
                            verifiedNonCyclicImports,
                            rejected);
            default -> false;
        };
    }

    private static boolean isVerifiedNonCyclicModuleImport(
            HirExpr.DynamicCall dc,
            String enclosingDefName,
            HirModule module,
            Set<String> topDeclaredNames,
            Set<String> blocked,
            Set<String> verifiedNonCyclicImports,
            Set<String> rejected) {
        if (enclosingDefName == null
                || rejected.contains(enclosingDefName)
                || dc.args().size() != 1
                || topDeclaredNames.contains("import")
                || blocked.contains("import")) {
            return false;
        }
        HirCallArg arg = dc.args().get(0);
        if (arg.spread() || arg.name() != null) {
            return false;
        }
        if (!(HirRewriter.unwrapTransparent(dc.callee()) instanceof HirExpr.NameRead nr
                && "import".equals(nr.name())
                && HirRewriter.unwrapTransparent(arg.value()) instanceof HirExpr.Const c
                && c.value() instanceof String path
                && Module.isBabbleModulePath(path))) {
            return false;
        }
        if (verifiedNonCyclicImports.contains(enclosingDefName)) {
            return true;
        }
        String src = module.sourceName();
        return LogicalPaths.isStdPath(path) && (src == null || !LogicalPaths.isStdPath(src));
    }

    private static boolean isTrustedJavaPackageChain(
            HirExpr expr,
            Set<String> topDeclaredNames,
            Set<String> blocked,
            Set<String> trustedPkgDefs) {
        HirExpr u = HirRewriter.unwrapTransparent(expr);
        if (u instanceof HirExpr.DynamicSelect ds) {
            return !ds.safe()
                    && ds.staticFieldSlotIndex() < 0
                    && ds.interfaceTypeId() == null
                    && isTrustedJavaPackageChain(
                            ds.receiver(), topDeclaredNames, blocked, trustedPkgDefs);
        }
        if (u instanceof HirExpr.DynamicCall dc) {
            if (dc.args().size() != 1) {
                return false;
            }
            HirCallArg arg = dc.args().get(0);
            if (arg.spread() || arg.name() != null) {
                return false;
            }
            return !topDeclaredNames.contains("import")
                    && !blocked.contains("import")
                    && HirRewriter.unwrapTransparent(dc.callee()) instanceof HirExpr.NameRead nr
                    && "import".equals(nr.name())
                    && HirRewriter.unwrapTransparent(arg.value()) instanceof HirExpr.Const c
                    && c.value() instanceof String pkg
                    && !Module.isBabbleModulePath(pkg)
                    && isTrustedJavaPackagePrefix(pkg);
        }
        if (u instanceof HirExpr.NameRead nr) {
            return (nr.definitelyDefined()
                            && ("java".equals(nr.name()) || "javax".equals(nr.name()))
                            && !topDeclaredNames.contains(nr.name())
                            && !blocked.contains(nr.name()))
                    || trustedPkgDefs.contains(nr.name());
        }
        return false;
    }
}
