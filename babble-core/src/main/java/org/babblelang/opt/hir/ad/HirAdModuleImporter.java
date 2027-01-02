package org.babblelang.opt.hir.ad;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.AutogradPlan;
import org.babblelang.analysis.model.AutogradPlan.ParamTreeNode;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFieldTarget;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.ir.hir.IrEffect;
import org.babblelang.opt.HirEffectAnalysis;
import org.babblelang.opt.HirRewriter;

/**
 * Alpha-clones local {@link HirFunction}s and imports cross-module pure Babble functions from
 * pre-AD {@link HirModule} snapshots so {@link HirAdPass} can differentiate across module
 * boundaries (including {@code std/nn.crossEntropyLoss}'s {@code customVjp} and {@code
 * llm/lora.ba}'s {@code checkpoint}) ({@code BIP107}).
 */
final class HirAdModuleImporter {

    private HirAdModuleImporter() {}

    static Set<String> collectFinalTopNames(HirModule mod) {
        Set<String> out = new HashSet<>();
        String[] names = mod.topLevelDeclaredNames();
        boolean[] finals = mod.topLevelDeclaredFinals();
        for (int i = 0; i < names.length && i < finals.length; i++) {
            if (finals[i]) {
                out.add(names[i]);
            }
        }
        return out;
    }

    /**
     * Alpha-clones {@code src} and replaces every {@link ParamTreeNode.DynamicTreeNode} inside its
     * {@link HirIntrinsic.AutogradOp} plans with {@code concreteTree}.
     */
    static HirFunction specializeTreeFunction(
            HirAdContext ctx, HirFunction src, ParamTreeNode concreteTree) {
        String key = src.id() + "::spec::" + HirAdTreeInferer.treeSignature(concreteTree);
        Integer cached = ctx.specFnCache.get(key);
        if (cached != null) {
            return ctx.functions.get(cached);
        }
        HirFunction cloned =
                cloneLocalFunction(
                        ctx,
                        src,
                        "$ad_spec$" + (src.name() != null ? src.name() : ("fn" + src.id())));
        List<HirExpr> specBody =
                HirRewriter.rewriteList(
                        cloned.body(), s -> replaceDynamicTreesInExpr(ctx, s, concreteTree));
        HirFunction updated = cloned.withBody(specBody);
        ctx.functions.put(updated.id(), updated);
        ctx.specFnCache.put(key, updated.id());
        return updated;
    }

    private static HirExpr replaceDynamicTreesInExpr(
            HirAdContext ctx, HirExpr expr, ParamTreeNode concreteTree) {
        if (expr == null) {
            return null;
        }
        HirExpr walked = expr.mapChildren(c -> replaceDynamicTreesInExpr(ctx, c, concreteTree));
        if (walked instanceof HirExpr.Intrinsic in
                && in.op() instanceof HirIntrinsic.AutogradOp ao) {
            AutogradPlan p = ao.plan();
            ParamTreeNode pt = substituteDynamicTree(p.paramTree(), concreteTree);
            ParamTreeNode ot = substituteDynamicTree(p.outputTree(), concreteTree);
            return HirExpr.Intrinsic.autogradOp(
                    new AutogradPlan(p.kind(), pt, ot), in.receiver(), in.args(), in.meta());
        }
        return walked;
    }

    /** The trees of a generic function are its type parameter, or that or null. */
    private static ParamTreeNode substituteDynamicTree(
            ParamTreeNode node, ParamTreeNode concreteTree) {
        return switch (node) {
            case ParamTreeNode.DynamicTreeNode _ -> concreteTree;
            case ParamTreeNode.NullableNode n ->
                    new ParamTreeNode.NullableNode(substituteDynamicTree(n.inner(), concreteTree));
            case null, default -> node;
        };
    }

    /**
     * Copies a function of the module under compilation under {@code newName}. Its captured
     * variables stay the same.
     */
    static HirFunction cloneLocalFunction(HirAdContext ctx, HirFunction src, String newName) {
        return HirAdCloner.cloneFunction(ctx, null, src, newName, ctx.nextOwnerId++, Map.of());
    }

    /**
     * The local copy of a function that another module exports, or null when it has no source here,
     * is a function of std/math with its own rule, or uses something that only its own module can
     * reach.
     */
    static HirFunction importCrossModuleFunction(
            HirAdContext ctx,
            String moduleKey,
            String moduleName,
            String exportName,
            int overloadAlt) {
        if (HirAdScalarRules.isElementary(moduleName, exportName)) {
            return null;
        }
        HirModule extMod = ctx.importedRawHirs.get(moduleKey);
        if (extMod == null) {
            return null;
        }
        String cacheKey = extMod.className() + "#" + exportName + "$" + overloadAlt;
        Integer cached = ctx.importedFnCache.get(cacheKey);
        if (cached != null) {
            return cached >= 0 ? ctx.functions.get(cached) : null;
        }
        ImportedModule ext = ImportedModule.of(extMod);
        String name = ext.resolve(exportName);
        HirFieldTarget.ModuleExport reexport = ext.reexports().get(name);
        HirFunction target;
        if (reexport != null) {
            target =
                    importCrossModuleFunction(
                            ctx,
                            reexport.target().moduleKey(),
                            reexport.target().moduleName(),
                            reexport.target().name(),
                            overloadAlt);
        } else {
            Integer srcId = ext.functionId(name, overloadAlt);
            Map<String, Integer> before = new HashMap<>(ctx.importedFnCache);
            try {
                target =
                        srcId != null
                                ? ctx.functions.get(importFunction(ctx, ext, srcId, Map.of()))
                                : null;
            } catch (NotImportable e) {
                ctx.importedFnCache.clear();
                ctx.importedFnCache.putAll(before);
                target = null;
            }
        }
        ctx.importedFnCache.put(cacheKey, target != null ? target.id() : -1);
        return target;
    }

    /**
     * Copies function {@code id} of {@code ext} and returns the id of the copy. {@code vars} maps
     * the variables of the function around it.
     */
    static int importFunction(
            HirAdContext ctx, ImportedModule ext, int id, Map<Integer, HirVar> vars) {
        HirFunction src = ext.module().function(id);
        if (src == null || src.isCompiledClassMethod()) {
            throw new NotImportable();
        }
        // A function that captures nothing is copied once, also when it calls itself.
        String key = ext.module().className() + "::fn#" + id;
        Integer prev = ctx.importedFnCache.get(key);
        if (prev != null) {
            return prev;
        }
        int newId = ctx.nextOwnerId++;
        if (src.capturedVars().isEmpty()) {
            ctx.importedFnCache.put(key, newId);
        }
        String name = "$imp$" + (src.name() != null ? src.name() : ("fn" + id));
        HirAdCloner.cloneFunction(ctx, ext, src, name, newId, vars);
        return newId;
    }

    /** Thrown when a function reads something that only its own module can reach. */
    static final class NotImportable extends RuntimeException {
        private static final long serialVersionUID = 1L;

        NotImportable() {
            super(null, null, false, false);
        }
    }

    /** The final top-level definitions of another module. */
    record ImportedModule(
            HirModule module,
            Map<String, Integer> functions,
            Map<String, Map<Integer, Integer>> overloads,
            Map<String, String> aliases,
            Map<String, HirFieldTarget.ModuleExport> reexports,
            Map<String, HirExpr> constants,
            Set<String> imports) {

        static ImportedModule of(HirModule module) {
            ImportedModule out =
                    new ImportedModule(
                            module,
                            new HashMap<>(),
                            new HashMap<>(),
                            new HashMap<>(),
                            new HashMap<>(),
                            new HashMap<>(),
                            new HashSet<>());
            out.scan(module.topLevelStatements(), collectFinalTopNames(module));
            return out;
        }

        String resolve(String name) {
            Set<String> seen = new HashSet<>();
            while (aliases.containsKey(name) && seen.add(name)) {
                name = aliases.get(name);
            }
            return name;
        }

        Integer functionId(String name, int overloadAlt) {
            String resolved = resolve(name);
            return overloadAlt >= 0
                    ? overloads.getOrDefault(resolved, Map.of()).get(overloadAlt)
                    : functions.get(resolved);
        }

        HirExpr constant(String name) {
            return constants.get(resolve(name));
        }

        boolean isImport(String name) {
            return imports.contains(resolve(name));
        }

        private void scan(List<HirExpr> stmts, Set<String> finals) {
            for (HirExpr s : stmts) {
                if (s instanceof HirExpr.Block b && !b.opensNamespaceScope()) {
                    scan(b.statements(), finals);
                } else if (s instanceof HirExpr.Def d
                        && d.var() == null
                        && finals.contains(d.name())) {
                    define(d.name(), HirRewriter.unwrapTransparent(d.value()));
                }
            }
        }

        private void define(String name, HirExpr value) {
            switch (value) {
                case HirExpr.FunctionRef fr -> functions.put(name, fr.functionId());
                case HirExpr.MakeOverloadSet mos -> {
                    Map<Integer, Integer> alts = new HashMap<>();
                    for (int alt = 0; alt < mos.operands().size(); alt++) {
                        if (HirRewriter.unwrapTransparent(mos.operands().get(alt))
                                instanceof HirExpr.FunctionRef fr) {
                            alts.put(alt, fr.functionId());
                        }
                    }
                    overloads.put(name, alts);
                }
                case HirExpr.FieldGet fg
                        when fg.target() instanceof HirFieldTarget.ModuleExport me ->
                        reexports.put(name, me);
                case HirExpr.Call c
                        when c.receiver() instanceof HirExpr.NameRead nr
                                && nr.name().equals("import") ->
                        imports.add(name);
                case HirExpr.NameRead nr -> aliases.put(name, nr.name());
                default -> {
                    // A value that is always the same can be computed again where it is read
                    if ((HirEffectAnalysis.isPureNothrowTerminating(value, module) || isPure(value))
                            && HirEffectAnalysis.isDeterministic(value, module)) {
                        constants.put(name, value);
                    }
                }
            }
        }

        /** That it does not throw and that it ends was seen when its module started. */
        private boolean isPure(HirExpr value) {
            IrEffect effect = HirEffectAnalysis.forModule(module).shallowEffectOf(value);
            boolean[] pure = {effect.kind() == IrEffect.Kind.PURE};
            value.forEachChild(child -> pure[0] = pure[0] && isPure(child));
            return pure[0];
        }
    }
}
