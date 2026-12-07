package org.babblelang.opt.hir;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.ModuleDescriptor;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.common.ClassShape;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirConstructor;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirInterface;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirPattern;
import org.babblelang.ir.hir.HirStaticBlock;
import org.babblelang.opt.HirRewriter;
import org.babblelang.runtime.jvm.JavaTypes;

/**
 * Collects self-contained, pure {@code nothrow @TERMINATING} cross-module inline snapshots for
 * {@link InlinePass}: exported free functions, exported {@code overload (...)} alternatives,
 * exported {@code fastRecord} instance methods, and top-level class/record/interface static
 * methods.
 */
final class CrossModuleInlineExporter {
    static final String METHOD_KEY_PREFIX = "@method:";

    private CrossModuleInlineExporter() {}

    static Map<String, Object> collectExportedConstants(HirModule module) {
        Set<String> exports = Set.of(module.exports());
        if (exports.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> localConstDefs = collectTopLevelConstDefs(module, false);
        if (localConstDefs.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> result = new LinkedHashMap<>();
        for (String exp : exports) {
            Object val = localConstDefs.get(exp);
            if (val != null) {
                result.put(exp, val);
            }
        }
        return result.isEmpty() ? Map.of() : result;
    }

    /**
     * Collects top-level immutable primitive and {@link String} {@code def} constants that are
     * uniquely defined, never targeted by {@link HirExpr.NameAssign}, and never shadowed by any
     * child lexical {@code Namespace} declaration anywhere in {@code module} ({@code BIP064-D5}).
     */
    static Map<String, Object> collectUnshadowedLocalConstDefs(HirModule module) {
        return collectTopLevelConstDefs(module, true);
    }

    private static Map<String, Object> collectTopLevelConstDefs(
            HirModule module, boolean excludeChildNamespaceNames) {
        Set<String> immutableTopDefs = new HashSet<>();
        String[] topNames = module.topLevelDeclaredNames();
        boolean[] topFinals = module.topLevelDeclaredFinals();
        for (int i = 0; i < topNames.length && i < topFinals.length; i++) {
            if (topFinals[i]) {
                immutableTopDefs.add(topNames[i]);
            }
        }
        if (immutableTopDefs.isEmpty()) {
            return Map.of();
        }
        Set<String> blocked = collectBlockedConstNames(module, excludeChildNamespaceNames);
        Set<String> seenTopDefs = new HashSet<>();
        Map<String, Object> localConstDefs = new LinkedHashMap<>();
        scanTopLevelConstStatements(
                module.topLevelStatements(),
                immutableTopDefs,
                blocked,
                seenTopDefs,
                excludeChildNamespaceNames,
                localConstDefs);
        return localConstDefs.isEmpty() ? Map.of() : localConstDefs;
    }

    private static void scanTopLevelConstStatements(
            List<HirExpr> stmts,
            Set<String> immutableTopDefs,
            Set<String> blocked,
            Set<String> seenTopDefs,
            boolean allowStrings,
            Map<String, Object> localConstDefs) {
        for (HirExpr stmt : stmts) {
            if (stmt instanceof HirExpr.Block b
                    && !b.opensNamespaceScope()
                    && b.innerWideningRank() < 0
                    && b.meta().wideningRank() < 0
                    && b.meta().checkedType() == null) {
                scanTopLevelConstStatements(
                        b.statements(),
                        immutableTopDefs,
                        blocked,
                        seenTopDefs,
                        allowStrings,
                        localConstDefs);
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
                continue;
            }
            if (d.value() == null
                    || d.meta().wideningRank() >= 0
                    || !immutableTopDefs.contains(d.name())
                    || blocked.contains(d.name())) {
                continue;
            }
            HirExpr val = HirRewriter.unwrapTransparent(d.value());
            if (val instanceof HirExpr.Const c
                    && c.value() != null
                    && c.meta().checkedType() == null
                    && c.meta().wideningRank() < 0
                    && d.value().meta().wideningRank() < 0) {
                if (c.meta().kind().isPrimitive()
                        && HirConstFolder.primitiveKindOf(c.value()) == c.meta().kind()) {
                    localConstDefs.put(d.name(), c.value());
                } else if (allowStrings
                        && c.value() instanceof String
                        && c.meta().kind() == PrimitiveKind.NONE) {
                    localConstDefs.put(d.name(), c.value());
                }
            } else if (val instanceof HirExpr.NameRead nr
                    && nr.finalBinding()
                    && nr.meta().checkedType() == null
                    && nr.meta().wideningRank() < 0
                    && d.value().meta().wideningRank() < 0) {
                Object aliased = localConstDefs.get(nr.name());
                if (aliased != null) {
                    if (nr.meta().kind().isPrimitive()
                            && HirConstFolder.primitiveKindOf(aliased) == nr.meta().kind()) {
                        localConstDefs.put(d.name(), aliased);
                    } else if (allowStrings
                            && aliased instanceof String
                            && nr.meta().kind() == PrimitiveKind.NONE) {
                        localConstDefs.put(d.name(), aliased);
                    }
                }
            }
        }
    }

    private static Set<String> collectBlockedConstNames(
            HirModule module, boolean excludeChildNamespaceNames) {
        Set<String> blocked = new HashSet<>();
        for (HirExpr s : module.topLevelStatements()) {
            scanBlockedConstExpr(s, true, excludeChildNamespaceNames, blocked);
        }
        for (HirFunction fn : module.functions().values()) {
            if (excludeChildNamespaceNames && fn.namespaceScope()) {
                for (String n : fn.declaredNames()) {
                    blocked.add(n);
                }
            }
            for (HirParam p : fn.params()) {
                if (excludeChildNamespaceNames && p.var() == null && p.name() != null) {
                    blocked.add(p.name());
                }
                scanBlockedConstExpr(p.defaultValue(), false, excludeChildNamespaceNames, blocked);
            }
            for (HirExpr s : fn.body()) {
                scanBlockedConstExpr(s, false, excludeChildNamespaceNames, blocked);
            }
        }
        for (HirClass cls : module.classes().values()) {
            for (HirParam p : cls.params()) {
                if (excludeChildNamespaceNames && p.var() == null && p.name() != null) {
                    blocked.add(p.name());
                }
                scanBlockedConstExpr(p.defaultValue(), false, excludeChildNamespaceNames, blocked);
            }
            for (HirExpr s : cls.body()) {
                scanBlockedConstExpr(s, false, excludeChildNamespaceNames, blocked);
            }
            for (HirConstructor ctor : cls.constructors()) {
                for (HirParam p : ctor.params()) {
                    if (excludeChildNamespaceNames && p.var() == null && p.name() != null) {
                        blocked.add(p.name());
                    }
                    scanBlockedConstExpr(
                            p.defaultValue(), false, excludeChildNamespaceNames, blocked);
                }
                for (HirExpr s : ctor.preDelegateBody()) {
                    scanBlockedConstExpr(s, false, excludeChildNamespaceNames, blocked);
                }
                for (org.babblelang.ir.hir.HirCallArg a : ctor.delegateArgs()) {
                    scanBlockedConstExpr(a.value(), false, excludeChildNamespaceNames, blocked);
                }
                for (HirExpr s : ctor.body()) {
                    scanBlockedConstExpr(s, false, excludeChildNamespaceNames, blocked);
                }
            }
            if (cls.staticBlock() != null) {
                for (HirExpr s : cls.staticBlock().body()) {
                    scanBlockedConstExpr(s, false, excludeChildNamespaceNames, blocked);
                }
            }
        }
        for (HirInterface iface : module.interfaces().values()) {
            for (HirExpr s : iface.body()) {
                scanBlockedConstExpr(s, false, excludeChildNamespaceNames, blocked);
            }
            if (iface.staticBlock() != null) {
                for (HirExpr s : iface.staticBlock().body()) {
                    scanBlockedConstExpr(s, false, excludeChildNamespaceNames, blocked);
                }
            }
        }
        return blocked;
    }

    private static void scanBlockedConstExpr(
            HirExpr expr, boolean topLevel, boolean excludeChildNamespaceNames, Set<String> out) {
        if (expr == null) {
            return;
        }
        switch (expr) {
            case HirExpr.NameAssign a -> out.add(a.name());
            case HirExpr.Def d -> {
                if (excludeChildNamespaceNames
                        && !topLevel
                        && d.var() == null
                        && d.target().kind() == LoweringTargets.DefKind.LEXICAL) {
                    out.add(d.name());
                }
                scanBlockedConstExpr(d.value(), false, excludeChildNamespaceNames, out);
                return;
            }
            case HirExpr.Block b -> {
                if (excludeChildNamespaceNames && b.opensNamespaceScope()) {
                    for (String n : b.declaredNames()) {
                        out.add(n);
                    }
                }
                boolean childTop = topLevel && !b.opensNamespaceScope();
                for (HirExpr s : b.statements()) {
                    scanBlockedConstExpr(s, childTop, excludeChildNamespaceNames, out);
                }
                return;
            }
            case HirExpr.Try t -> {
                if (excludeChildNamespaceNames) {
                    if (t.tryOpensNamespaceScope()) {
                        for (String n : t.tryDeclaredNames()) {
                            out.add(n);
                        }
                    }
                    for (HirExpr.HirCatch cc : t.catches()) {
                        if (cc.opensNamespaceScope()) {
                            for (String n : cc.declaredNames()) {
                                out.add(n);
                            }
                        }
                    }
                    if (t.finallyOpensNamespaceScope()) {
                        for (String n : t.finallyDeclaredNames()) {
                            out.add(n);
                        }
                    }
                }
            }
            default -> {}
        }
        HirRewriter.rewriteChildren(
                expr,
                child -> {
                    scanBlockedConstExpr(child, false, excludeChildNamespaceNames, out);
                    return child;
                });
    }

    private record DetachableTopTypes(Map<String, Integer> records, Map<String, Integer> enums) {}

    private static DetachableTopTypes collectDetachableTopTypes(
            HirModule module, Set<String> immutableTopDefs) {
        if (immutableTopDefs.isEmpty()) {
            return new DetachableTopTypes(Map.of(), Map.of());
        }
        Set<String> blocked = collectBlockedConstNames(module, true);
        Set<String> seenTopDefs = new HashSet<>();
        Map<String, Integer> records = new LinkedHashMap<>();
        Map<String, Integer> enums = new LinkedHashMap<>();
        scanDetachableTopTypes(
                module.topLevelStatements(),
                module,
                immutableTopDefs,
                blocked,
                seenTopDefs,
                records,
                enums);
        return new DetachableTopTypes(
                records.isEmpty() ? Map.of() : Map.copyOf(records),
                enums.isEmpty() ? Map.of() : Map.copyOf(enums));
    }

    private static void scanDetachableTopTypes(
            List<HirExpr> stmts,
            HirModule module,
            Set<String> immutableTopDefs,
            Set<String> blocked,
            Set<String> seenTopDefs,
            Map<String, Integer> records,
            Map<String, Integer> enums) {
        for (HirExpr stmt : stmts) {
            if (stmt instanceof HirExpr.Block b && !b.opensNamespaceScope()) {
                scanDetachableTopTypes(
                        b.statements(),
                        module,
                        immutableTopDefs,
                        blocked,
                        seenTopDefs,
                        records,
                        enums);
                continue;
            }
            HirExpr u = HirRewriter.unwrapTransparent(stmt);
            if (!(u instanceof HirExpr.Def d)
                    || d.var() != null
                    || d.target().kind() != LoweringTargets.DefKind.LEXICAL) {
                continue;
            }
            if (!seenTopDefs.add(d.name())) {
                records.remove(d.name());
                enums.remove(d.name());
                continue;
            }
            if (!immutableTopDefs.contains(d.name()) || blocked.contains(d.name())) {
                continue;
            }
            HirExpr val = HirRewriter.unwrapTransparent(d.value());
            if (val instanceof HirExpr.ClassExpr ce) {
                HirClass cls = module.clazz(ce.classId());
                if (cls != null
                        && !cls.isObject()
                        && cls.jvmName() != null
                        && cls.capturedVars().isEmpty()
                        && cls.implementedTypes().isEmpty()) {
                    if (cls.isEnum()) {
                        enums.put(d.name(), ce.classId());
                    } else if (cls.hasFastConstructors()) {
                        records.put(d.name(), ce.classId());
                    }
                }
            }
        }
    }

    static Map<String, HirFunction> collectCrossModuleExports(HirModule module, String moduleKey) {
        Set<String> exports = Set.of(module.exports());
        if (exports.isEmpty()) {
            return Map.of();
        }
        String keyPrefix = moduleKey != null ? moduleKey : module.sourceName();
        Set<String> immutableTopDefs = new HashSet<>();
        String[] topNames = module.topLevelDeclaredNames();
        boolean[] topFinals = module.topLevelDeclaredFinals();
        for (int i = 0; i < topNames.length && i < topFinals.length; i++) {
            if (topFinals[i]) {
                immutableTopDefs.add(topNames[i]);
            }
        }
        DetachableTopTypes topTypes = collectDetachableTopTypes(module, immutableTopDefs);
        Map<String, HirFunction> localFns = new LinkedHashMap<>();
        Map<String, Map<Integer, HirFunction>> localOverloads = new LinkedHashMap<>();
        Map<String, String> localAliases = new LinkedHashMap<>();
        Map<String, HirFunction> result = new LinkedHashMap<>();
        scanTopLevelExports(
                module.topLevelStatements(),
                module,
                exports,
                immutableTopDefs,
                topTypes,
                localFns,
                localOverloads,
                localAliases,
                result);
        for (String exp : exports) {
            String resolved = resolveLocalAlias(exp, localFns, localOverloads, localAliases);
            HirFunction fn = resolved != null ? localFns.get(resolved) : null;
            if (fn != null) {
                result.put(
                        keyPrefix + "#" + exp, prepareCrossModuleFreeFn(fn, exp, module, topTypes));
            }
            Map<Integer, HirFunction> ovs = resolved != null ? localOverloads.get(resolved) : null;
            if (ovs != null) {
                for (Map.Entry<Integer, HirFunction> oe : ovs.entrySet()) {
                    result.put(
                            keyPrefix + "#" + exp + "$" + oe.getKey(),
                            prepareCrossModuleFreeFn(oe.getValue(), exp, module, topTypes));
                }
            }
        }
        return result;
    }

    private static void scanTopLevelExports(
            List<HirExpr> stmts,
            HirModule module,
            Set<String> exports,
            Set<String> immutableTopDefs,
            DetachableTopTypes topTypes,
            Map<String, HirFunction> localFns,
            Map<String, Map<Integer, HirFunction>> localOverloads,
            Map<String, String> localAliases,
            Map<String, HirFunction> result) {
        for (HirExpr stmt : stmts) {
            if (stmt instanceof HirExpr.Block b && !b.opensNamespaceScope()) {
                scanTopLevelExports(
                        b.statements(),
                        module,
                        exports,
                        immutableTopDefs,
                        topTypes,
                        localFns,
                        localOverloads,
                        localAliases,
                        result);
                continue;
            }
            HirExpr unwrapped = HirRewriter.unwrapTransparent(stmt);
            if (!(unwrapped instanceof HirExpr.Def d)
                    || d.var() != null
                    || !immutableTopDefs.contains(d.name())) {
                continue;
            }
            HirExpr val = HirRewriter.unwrapTransparent(d.value());
            if (val instanceof HirExpr.FunctionRef ref) {
                HirFunction fn = module.function(ref.functionId());
                if (isCrossModuleInlineCandidate(fn, module, topTypes)) {
                    localFns.put(d.name(), fn);
                }
            } else if (val instanceof HirExpr.MakeOverloadSet mos) {
                for (int alt = 0; alt < mos.operands().size(); alt++) {
                    HirExpr op = HirRewriter.unwrapTransparent(mos.operands().get(alt));
                    if (op instanceof HirExpr.FunctionRef ref) {
                        HirFunction fn = module.function(ref.functionId());
                        if (isCrossModuleInlineCandidate(fn, module, topTypes)) {
                            localOverloads
                                    .computeIfAbsent(d.name(), k -> new LinkedHashMap<>())
                                    .put(alt, fn);
                        }
                    }
                }
            } else if (val instanceof HirExpr.NameRead nr && immutableTopDefs.contains(nr.name())) {
                localAliases.put(d.name(), nr.name());
            } else if (val instanceof HirExpr.ClassExpr ce) {
                HirClass cls = module.clazz(ce.classId());
                if (cls != null) {
                    if (exports.contains(d.name())
                            && (cls.hasFastConstructors()
                                    || (!cls.isObject()
                                            && cls.hasCompiledClass()
                                            && cls.capturedVars().isEmpty()))
                            && cls.allDefFieldsFinalSafe()
                            && cls.jvmName() != null) {
                        collectCrossModuleRecordMethods(cls, module, topTypes, result);
                    }
                    if (cls.staticBlock() != null && cls.capturedVars().isEmpty()) {
                        collectCrossModuleStaticMethods(
                                cls.shape(), cls.staticBlock(), cls, module, topTypes, result);
                    }
                }
            } else if (val instanceof HirExpr.InterfaceExpr ie) {
                HirInterface iface = module.iface(ie.interfaceId());
                if (iface != null && iface.staticBlock() != null) {
                    collectCrossModuleStaticMethods(
                            iface.shape(), iface.staticBlock(), null, module, topTypes, result);
                }
            }
        }
    }

    private static String resolveLocalAlias(
            String name,
            Map<String, HirFunction> localFns,
            Map<String, Map<Integer, HirFunction>> localOverloads,
            Map<String, String> localAliases) {
        if (localFns.containsKey(name) || localOverloads.containsKey(name)) {
            return name;
        }
        String cur = localAliases.get(name);
        int steps = 0;
        while (cur != null
                && !localFns.containsKey(cur)
                && !localOverloads.containsKey(cur)
                && localAliases.containsKey(cur)
                && steps++ < 16) {
            cur = localAliases.get(cur);
        }
        return cur;
    }

    private static void collectCrossModuleRecordMethods(
            HirClass cls,
            HirModule module,
            DetachableTopTypes topTypes,
            Map<String, HirFunction> out) {
        for (Map.Entry<String, Integer> entry : cls.methodFunctionIds().entrySet()) {
            HirFunction fn = module.function(entry.getValue());
            HirFunction exported = prepareCrossModuleMethod(fn, cls, module, topTypes);
            if (exported != null) {
                out.put(METHOD_KEY_PREFIX + cls.shape().id() + "#" + entry.getKey(), exported);
            }
        }
        for (Map.Entry<String, List<Integer>> entry : cls.overloadMethodFunctionIds().entrySet()) {
            List<Integer> ids = entry.getValue();
            for (int alt = 0; alt < ids.size(); alt++) {
                int fnId = ids.get(alt);
                if (fnId >= 0) {
                    HirFunction fn = module.function(fnId);
                    HirFunction exported = prepareCrossModuleMethod(fn, cls, module, topTypes);
                    if (exported != null) {
                        out.put(
                                METHOD_KEY_PREFIX
                                        + cls.shape().id()
                                        + "#"
                                        + entry.getKey()
                                        + "$"
                                        + alt,
                                exported);
                    }
                }
            }
        }
    }

    private static void collectCrossModuleStaticMethods(
            ClassShape shape,
            HirStaticBlock staticBlock,
            HirClass ownerCls,
            HirModule module,
            DetachableTopTypes topTypes,
            Map<String, HirFunction> out) {
        if (shape == null || staticBlock == null) {
            return;
        }
        for (HirExpr stmt : staticBlock.body()) {
            HirExpr u = HirRewriter.unwrapTransparent(stmt);
            if (!(u instanceof HirExpr.Def sd)
                    || sd.target().kind() != LoweringTargets.DefKind.STATIC) {
                continue;
            }
            int sIdx = shape.staticIndex(sd.name());
            if (sIdx < 0
                    || !shape.isStaticMethod(sIdx)
                    || shape.isStaticPrivate(sIdx)
                    || shape.isStaticMutable(sIdx)) {
                continue;
            }
            HirExpr sv = HirRewriter.unwrapTransparent(sd.value());
            if (sv instanceof HirExpr.FunctionRef ref) {
                HirFunction fn = module.function(ref.functionId());
                HirFunction exported =
                        prepareCrossModuleStaticMethod(fn, ownerCls, module, topTypes);
                if (exported != null) {
                    out.put(
                            ModuleDescriptor.staticMethodExportKey(shape.id(), sd.name(), -1),
                            exported);
                }
            } else if (sv instanceof HirExpr.MakeOverloadSet mos) {
                for (int alt = 0; alt < mos.operands().size(); alt++) {
                    HirExpr op = HirRewriter.unwrapTransparent(mos.operands().get(alt));
                    if (!(op instanceof HirExpr.FunctionRef ref)) {
                        continue;
                    }
                    HirFunction fn = module.function(ref.functionId());
                    HirFunction exported =
                            prepareCrossModuleStaticMethod(fn, ownerCls, module, topTypes);
                    if (exported != null) {
                        out.put(
                                ModuleDescriptor.staticMethodExportKey(shape.id(), sd.name(), alt),
                                exported);
                    }
                }
            }
        }
    }

    private static HirFunction prepareCrossModuleFreeFn(
            HirFunction fn, String exportName, HirModule module, DetachableTopTypes topTypes) {
        List<HirExpr> detachedBody =
                HirRewriter.rewriteList(
                        fn.body(), e -> detachTopRecordAndEnum(e, module, topTypes));
        String sym = fn.name() != null && !fn.name().isEmpty() ? fn.name() : exportName;
        return fn.withBody(detachedBody).withSourceIdentity(sym, module.sourceName());
    }

    private static HirFunction prepareCrossModuleMethod(
            HirFunction fn, HirClass cls, HirModule module, DetachableTopTypes topTypes) {
        if (!InlinePass.isMethodInlineCandidate(fn, module, InlinePass.MAX_CROSS_MODULE_NODES)) {
            return null;
        }
        if (cls == null
                || cls.isObject()
                || !(cls.hasFastConstructors()
                        || (cls.hasCompiledClass() && cls.capturedVars().isEmpty()))
                || !cls.allDefFieldsFinalSafe()
                || cls.jvmName() == null) {
            return null;
        }
        boolean[] ok = {true};
        for (HirExpr stmt : fn.body()) {
            scanCrossModuleSelfContained(stmt, cls.id(), module, topTypes, ok);
            if (!ok[0]) {
                return null;
            }
        }
        List<HirExpr> detachedBody =
                HirRewriter.rewriteList(
                        fn.body(), e -> detachMethodExprForCrossModule(e, cls, module, topTypes));
        String sym = cls.shape().name() + "." + fn.memberName();
        return fn.withBody(detachedBody).withSourceIdentity(sym, module.sourceName());
    }

    private static HirFunction prepareCrossModuleStaticMethod(
            HirFunction fn, HirClass ownerCls, HirModule module, DetachableTopTypes topTypes) {
        if (!InlinePass.isStaticMethodInlineCandidate(fn, -1, InlinePass.MAX_CROSS_MODULE_NODES)) {
            return null;
        }
        boolean fastRec =
                ownerCls != null
                        && ownerCls.hasFastConstructors()
                        && ownerCls.allDefFieldsFinalSafe()
                        && ownerCls.jvmName() != null;
        int allowedClassId = fastRec ? ownerCls.id() : -1;
        boolean[] ok = {true};
        for (HirExpr stmt : fn.body()) {
            scanCrossModuleSelfContained(stmt, allowedClassId, module, topTypes, ok);
            if (!ok[0]) {
                return null;
            }
        }
        HirClass detachCls = fastRec ? ownerCls : null;
        List<HirExpr> detachedBody =
                HirRewriter.rewriteList(
                        fn.body(),
                        e -> detachStaticMethodExprForCrossModule(e, detachCls, module, topTypes));
        String sym =
                ownerCls != null && fn.name() != null
                        ? ownerCls.shape().name() + "." + fn.name()
                        : fn.name();
        return fn.withBody(detachedBody).withSourceIdentity(sym, module.sourceName());
    }

    private static HirExpr detachTopRecordAndEnum(
            HirExpr expr, HirModule module, DetachableTopTypes topTypes) {
        if (expr == null) {
            return null;
        }
        if (expr instanceof HirExpr.RecordNew r && isDetachableTopRecord(r, topTypes)) {
            HirClass rec = module.clazz(r.classId());
            List<HirExpr> detachedArgs =
                    HirRewriter.rewriteList(
                            r.args(), a -> detachTopRecordAndEnum(a, module, topTypes));
            return new HirExpr.RecordNew(
                    -1,
                    r.classTypeId(),
                    rec.jvmName(),
                    r.ctorIndex(),
                    r.plainRecord(),
                    new HirExpr.Const(null, ExprMeta.of(r.meta().line(), PrimitiveKind.NONE)),
                    false,
                    r.paramKinds(),
                    r.optionalParamBits(),
                    detachedArgs,
                    r.binding(),
                    r.meta(),
                    r.paramNominalDescriptors());
        }
        if (expr instanceof HirExpr.EnumConstRef e
                && isDetachableTopEnumConst(e, module, topTypes)) {
            HirClass enumCls = module.clazz(e.classId());
            return new HirExpr.EnumConstRef(
                    null,
                    -1,
                    enumCls.jvmName(),
                    e.typeId(),
                    e.enumName(),
                    e.constantName(),
                    e.ordinal(),
                    e.meta());
        }
        return HirRewriter.rewriteChildren(
                expr, child -> detachTopRecordAndEnum(child, module, topTypes));
    }

    private static HirExpr detachMethodExprForCrossModule(
            HirExpr expr, HirClass cls, HirModule module, DetachableTopTypes topTypes) {
        if (expr == null) {
            return null;
        }
        if (expr instanceof HirExpr.RecordNew r
                && r.classId() != cls.id()
                && isDetachableTopRecord(r, topTypes)) {
            HirClass rec = module.clazz(r.classId());
            List<HirExpr> detachedArgs =
                    HirRewriter.rewriteList(
                            r.args(),
                            a -> detachMethodExprForCrossModule(a, cls, module, topTypes));
            return new HirExpr.RecordNew(
                    -1,
                    r.classTypeId(),
                    rec.jvmName(),
                    r.ctorIndex(),
                    r.plainRecord(),
                    new HirExpr.Const(null, ExprMeta.of(r.meta().line(), PrimitiveKind.NONE)),
                    false,
                    r.paramKinds(),
                    r.optionalParamBits(),
                    detachedArgs,
                    r.binding(),
                    r.meta(),
                    r.paramNominalDescriptors());
        }
        if (expr instanceof HirExpr.EnumConstRef e
                && isDetachableTopEnumConst(e, module, topTypes)) {
            HirClass enumCls = module.clazz(e.classId());
            return new HirExpr.EnumConstRef(
                    null,
                    -1,
                    enumCls.jvmName(),
                    e.typeId(),
                    e.enumName(),
                    e.constantName(),
                    e.ordinal(),
                    e.meta());
        }
        HirExpr cur =
                HirRewriter.rewriteChildren(
                        expr,
                        child -> detachMethodExprForCrossModule(child, cls, module, topTypes));
        if (cur instanceof HirExpr.ThisFieldGet g && g.externalClassJvmName() == null) {
            HirClass targetCls = g.classId() == cls.id() ? cls : module.clazz(g.classId());
            if (targetCls != null
                    && targetCls.jvmName() != null
                    && g.memberIndex() >= 0
                    && g.memberIndex() < targetCls.memberKinds().length) {
                PrimitiveKind fk = targetCls.memberKinds()[g.memberIndex()];
                return new HirExpr.ThisFieldGet(
                        g.receiver(),
                        g.receiverText() != null ? g.receiverText() : "this",
                        -1,
                        targetCls.jvmName(),
                        g.memberIndex(),
                        g.memberName(),
                        fk,
                        targetCls.shape().isValue()
                                || !targetCls.shape().isMutable(g.memberIndex()),
                        true,
                        g.meta(),
                        targetCls.memberNominalDescriptor(g.memberIndex()));
            }
        }
        if (cur instanceof HirExpr.ThisFieldAssign a && a.externalClassJvmName() == null) {
            HirClass targetCls = a.classId() == cls.id() ? cls : module.clazz(a.classId());
            if (targetCls != null
                    && targetCls.jvmName() != null
                    && a.memberIndex() >= 0
                    && a.memberIndex() < targetCls.memberKinds().length) {
                PrimitiveKind fk = targetCls.memberKinds()[a.memberIndex()];
                return new HirExpr.ThisFieldAssign(
                        a.receiver(),
                        a.receiverText() != null ? a.receiverText() : "this",
                        -1,
                        targetCls.jvmName(),
                        a.memberIndex(),
                        a.memberName(),
                        a.operator(),
                        a.value(),
                        a.targetText(),
                        a.valueText(),
                        fk,
                        targetCls.memberNominalDescriptor(a.memberIndex()),
                        true,
                        a.meta());
            }
        }
        if (cur instanceof HirExpr.RecordNew r && r.classId() == cls.id()) {
            HirExpr thisRef =
                    new HirExpr.ThisRef(
                            null, cls.id(), ExprMeta.of(r.meta().line(), PrimitiveKind.NONE));
            return new HirExpr.RecordNew(
                    -1,
                    r.classTypeId(),
                    cls.jvmName(),
                    r.ctorIndex(),
                    r.plainRecord(),
                    thisRef,
                    true,
                    r.paramKinds(),
                    r.optionalParamBits(),
                    r.args(),
                    r.binding(),
                    r.meta(),
                    r.paramNominalDescriptors());
        }
        return cur;
    }

    private static HirExpr detachStaticMethodExprForCrossModule(
            HirExpr expr, HirClass fastCls, HirModule module, DetachableTopTypes topTypes) {
        if (expr == null) {
            return null;
        }
        if (expr instanceof HirExpr.RecordNew r
                && (fastCls == null || r.classId() != fastCls.id())
                && isDetachableTopRecord(r, topTypes)) {
            HirClass rec = module.clazz(r.classId());
            List<HirExpr> detachedArgs =
                    HirRewriter.rewriteList(
                            r.args(),
                            a ->
                                    detachStaticMethodExprForCrossModule(
                                            a, fastCls, module, topTypes));
            return new HirExpr.RecordNew(
                    -1,
                    r.classTypeId(),
                    rec.jvmName(),
                    r.ctorIndex(),
                    r.plainRecord(),
                    new HirExpr.Const(null, ExprMeta.of(r.meta().line(), PrimitiveKind.NONE)),
                    false,
                    r.paramKinds(),
                    r.optionalParamBits(),
                    detachedArgs,
                    r.binding(),
                    r.meta(),
                    r.paramNominalDescriptors());
        }
        if (expr instanceof HirExpr.EnumConstRef e
                && isDetachableTopEnumConst(e, module, topTypes)) {
            HirClass enumCls = module.clazz(e.classId());
            return new HirExpr.EnumConstRef(
                    null,
                    -1,
                    enumCls.jvmName(),
                    e.typeId(),
                    e.enumName(),
                    e.constantName(),
                    e.ordinal(),
                    e.meta());
        }
        HirExpr cur =
                HirRewriter.rewriteChildren(
                        expr,
                        child ->
                                detachStaticMethodExprForCrossModule(
                                        child, fastCls, module, topTypes));
        if (cur instanceof HirExpr.ThisRef t) {
            return new HirExpr.ThisRef(t.var(), -1, t.meta());
        }
        if (cur instanceof HirExpr.ThisFieldGet g && g.externalClassJvmName() == null) {
            HirClass targetCls =
                    (fastCls != null && g.classId() == fastCls.id())
                            ? fastCls
                            : module.clazz(g.classId());
            if (targetCls != null
                    && targetCls.jvmName() != null
                    && g.memberIndex() >= 0
                    && g.memberIndex() < targetCls.memberKinds().length) {
                PrimitiveKind fk = targetCls.memberKinds()[g.memberIndex()];
                return new HirExpr.ThisFieldGet(
                        g.receiver(),
                        g.receiverText() != null ? g.receiverText() : "this",
                        -1,
                        targetCls.jvmName(),
                        g.memberIndex(),
                        g.memberName(),
                        fk,
                        targetCls.shape().isValue()
                                || !targetCls.shape().isMutable(g.memberIndex()),
                        true,
                        g.meta(),
                        targetCls.memberNominalDescriptor(g.memberIndex()));
            }
        }
        if (cur instanceof HirExpr.ThisFieldAssign a && a.externalClassJvmName() == null) {
            HirClass targetCls = module.clazz(a.classId());
            if (targetCls != null
                    && targetCls.jvmName() != null
                    && a.memberIndex() >= 0
                    && a.memberIndex() < targetCls.memberKinds().length) {
                PrimitiveKind fk = targetCls.memberKinds()[a.memberIndex()];
                return new HirExpr.ThisFieldAssign(
                        a.receiver(),
                        a.receiverText() != null ? a.receiverText() : "this",
                        -1,
                        targetCls.jvmName(),
                        a.memberIndex(),
                        a.memberName(),
                        a.operator(),
                        a.value(),
                        a.targetText(),
                        a.valueText(),
                        fk,
                        targetCls.memberNominalDescriptor(a.memberIndex()),
                        true,
                        a.meta());
            }
        }
        if (fastCls != null && cur instanceof HirExpr.RecordNew r && r.classId() == fastCls.id()) {
            return new HirExpr.RecordNew(
                    -1,
                    r.classTypeId(),
                    fastCls.jvmName(),
                    r.ctorIndex(),
                    r.plainRecord(),
                    new HirExpr.Const(null, ExprMeta.of(r.meta().line(), PrimitiveKind.NONE)),
                    false,
                    r.paramKinds(),
                    r.optionalParamBits(),
                    r.args(),
                    r.binding(),
                    r.meta(),
                    r.paramNominalDescriptors());
        }
        return cur;
    }

    static boolean isCrossModuleInlineCandidate(HirFunction fn, HirModule module) {
        Set<String> immutableTopDefs = new HashSet<>();
        String[] topNames = module.topLevelDeclaredNames();
        boolean[] topFinals = module.topLevelDeclaredFinals();
        for (int i = 0; i < topNames.length && i < topFinals.length; i++) {
            if (topFinals[i]) {
                immutableTopDefs.add(topNames[i]);
            }
        }
        return isCrossModuleInlineCandidate(
                fn, module, collectDetachableTopTypes(module, immutableTopDefs));
    }

    private static boolean isCrossModuleInlineCandidate(
            HirFunction fn, HirModule module, DetachableTopTypes topTypes) {
        if (!InlinePass.isInlineCandidate(fn, InlinePass.MAX_CROSS_MODULE_NODES)) {
            return false;
        }
        boolean[] ok = {true};
        for (HirExpr stmt : fn.body()) {
            scanCrossModuleSelfContained(stmt, -1, module, topTypes, ok);
            if (!ok[0]) {
                return false;
            }
        }
        return true;
    }

    private static boolean isDetachableTopRecord(HirExpr.RecordNew r, DetachableTopTypes topTypes) {
        return r.classId() >= 0
                && !r.classRefIsInstance()
                && r.classRef() instanceof HirExpr.NameRead nr
                && nr.finalBinding()
                && nr.definitelyDefined()
                && nr.meta().checkedType() == null
                && Integer.valueOf(r.classId()).equals(topTypes.records().get(nr.name()));
    }

    private static boolean isDetachableTopEnumConst(
            HirExpr.EnumConstRef e, HirModule module, DetachableTopTypes topTypes) {
        if (e.classId() < 0) {
            return false;
        }
        HirClass cls = module.clazz(e.classId());
        if (cls == null || !cls.isEnum() || cls.jvmName() == null) {
            return false;
        }
        return e.receiver() == null
                || (e.receiver() instanceof HirExpr.NameRead nr
                        && nr.finalBinding()
                        && nr.definitelyDefined()
                        && nr.meta().checkedType() == null
                        && Integer.valueOf(e.classId()).equals(topTypes.enums().get(nr.name())));
    }

    private static void scanCrossModuleSelfContained(
            HirExpr expr,
            int allowedClassId,
            HirModule module,
            DetachableTopTypes topTypes,
            boolean[] ok) {
        if (expr == null || !ok[0]) {
            return;
        }
        switch (expr) {
            case HirExpr.NameRead n -> {
                if (!"java".equals(n.name()) && !"javax".equals(n.name())) {
                    ok[0] = false;
                    return;
                }
            }
            case HirExpr.NameAssign a -> {
                ok[0] = false;
                return;
            }
            case HirExpr.Def d -> {
                if (d.var() == null) {
                    ok[0] = false;
                    return;
                }
            }
            case HirExpr.DirectBabbleCall c -> {
                ok[0] = false;
                return;
            }
            case HirExpr.DirectStaticMethodCall c -> {
                ok[0] = false;
                return;
            }
            case HirExpr.DirectThisMethodCall c -> {
                ok[0] = false;
                return;
            }
            case HirExpr.InterfaceCall c -> {
                ok[0] = false;
                return;
            }
            case HirExpr.ModuleExportGet g -> {
                ok[0] = false;
                return;
            }
            case HirExpr.MakeOverloadSet m -> {
                ok[0] = false;
                return;
            }
            case HirExpr.ThisFieldInit a -> {
                ok[0] = false;
                return;
            }
            case HirExpr.ThisFieldAssign a -> {
                if (a.externalClassJvmName() == null) {
                    boolean ownThisField =
                            allowedClassId >= 0
                                    && a.classId() == allowedClassId
                                    && a.receiver() instanceof HirExpr.ThisRef t
                                    && t.enclosingClassId() == allowedClassId;
                    if (!ownThisField) {
                        HirClass targetCls = a.classId() >= 0 ? module.clazz(a.classId()) : null;
                        if (a.receiverText() == null
                                || !a.definitelyDefined()
                                || targetCls == null
                                || !targetCls.hasCompiledClass()
                                || targetCls.jvmName() == null
                                || a.memberIndex() < 0
                                || a.memberIndex() >= targetCls.memberKinds().length) {
                            ok[0] = false;
                            return;
                        }
                    }
                }
            }
            case HirExpr.SuperCall c -> {
                ok[0] = false;
                return;
            }
            case HirExpr.RecordReuse r -> {
                ok[0] = false;
                return;
            }
            case HirExpr.ThisFieldGet g -> {
                if (g.externalClassJvmName() == null
                        && !(allowedClassId >= 0 && g.classId() == allowedClassId)) {
                    HirClass targetCls = g.classId() >= 0 ? module.clazz(g.classId()) : null;
                    if (g.receiverText() == null
                            || !g.definitelyDefined()
                            || targetCls == null
                            || !targetCls.hasCompiledClass()
                            || targetCls.jvmName() == null
                            || g.memberIndex() < 0
                            || g.memberIndex() >= targetCls.memberKinds().length) {
                        ok[0] = false;
                        return;
                    }
                }
            }
            case HirExpr.RecordNew r -> {
                if (r.classId() >= 0) {
                    boolean selfRec = allowedClassId >= 0 && r.classId() == allowedClassId;
                    if (!selfRec && !isDetachableTopRecord(r, topTypes)) {
                        ok[0] = false;
                        return;
                    }
                    // Do not scan r.classRef() since detachment replaces it with ThisRef or
                    // Const(null).
                    for (HirExpr a : r.args()) {
                        scanCrossModuleSelfContained(a, allowedClassId, module, topTypes, ok);
                    }
                    return;
                }
            }
            case HirExpr.ArrayCreate c -> {
                if (c.componentClass() == null && !c.elemKind().isPrimitive()) {
                    ok[0] = false;
                    return;
                }
            }
            case HirExpr.JavaSamAdapt j -> {
                if (!isSamTargetCrossModuleAccessible(j.target())) {
                    ok[0] = false;
                    return;
                }
            }
            case HirExpr.As a -> {
                if (a.samTarget() != null && !isSamTargetCrossModuleAccessible(a.samTarget())) {
                    ok[0] = false;
                    return;
                }
            }
            case HirExpr.For f -> {
                if (f.elemSamTarget() != null
                        && !isSamTargetCrossModuleAccessible(f.elemSamTarget())) {
                    ok[0] = false;
                    return;
                }
            }
            case HirExpr.Match m -> {
                for (HirExpr.MatchArm arm : m.arms()) {
                    if (!isPatternCrossModuleSelfContained(arm.pattern())) {
                        ok[0] = false;
                        return;
                    }
                }
            }
            case HirExpr.EnumConstRef e -> {
                if (e.externalEnumJvmName() != null && e.receiver() == null) {
                    return;
                }
                if (!isDetachableTopEnumConst(e, module, topTypes)) {
                    ok[0] = false;
                }
                return;
            }
            case HirExpr.EnumOp ignored -> {
                ok[0] = false;
                return;
            }
            case HirExpr.Range r -> {
                if (r.isEnum()) {
                    ok[0] = false;
                    return;
                }
            }
            default -> {}
        }
        HirRewriter.rewriteChildren(
                expr,
                child -> {
                    scanCrossModuleSelfContained(child, allowedClassId, module, topTypes, ok);
                    return child;
                });
    }

    private static boolean isSamTargetCrossModuleAccessible(LoweringTargets.JavaSamTarget target) {
        if (target == null || !JavaTypes.isAccessible(target.samInterface())) {
            return false;
        }
        for (Class<?> m : target.markers()) {
            if (!JavaTypes.isAccessible(m)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isPatternCrossModuleSelfContained(HirPattern pat) {
        if (pat == null) {
            return true;
        }
        return switch (pat) {
            case HirPattern.Const ignored -> true;
            case HirPattern.BabbleEnumConst ignored -> false;
            case HirPattern.Wildcard ignored -> true;
            case HirPattern.ValueExpr ignored -> true;
            case HirPattern.Relational ignored -> true;
            case HirPattern.RangeTest r -> !r.isEnum();
            case HirPattern.Membership ignored -> true;
            case HirPattern.TypeTest t ->
                    t.builtin() != null
                            || (t.target() == null && t.intersectionTargets().isEmpty());
            case HirPattern.Bind b -> isPatternCrossModuleSelfContained(b.inner());
            case HirPattern.Or o -> {
                for (HirPattern a : o.alternatives()) {
                    if (!isPatternCrossModuleSelfContained(a)) {
                        yield false;
                    }
                }
                yield true;
            }
            case HirPattern.RecordDestructure rd -> false;
            case HirPattern.SequenceDestructure sd -> {
                if (sd.typeTest() != null && sd.typeTest().target() != null) {
                    yield false;
                }
                for (HirPattern ep : sd.elemPatterns()) {
                    if (!isPatternCrossModuleSelfContained(ep)) {
                        yield false;
                    }
                }
                yield true;
            }
        };
    }
}
