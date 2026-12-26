package org.babblelang.analysis;

import java.util.IdentityHashMap;
import java.util.Map;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstFile;
import org.babblelang.ast.AstNode;

/**
 * Static singletons ({@code RM003}): what an expression names when it can only ever be one class or
 * interface, or module — a top-level class or interface expression, through defs that are never
 * reassigned and module exports. {@code LoweringAnalyzer} turns {@code x is C} into {@code
 * INSTANCEOF} with them; module and session summaries keep them detached from the AST ({@link
 * #freeze}).
 */
final class StaticRefs {
    private final BlockScopes pass;
    private final TypeChecker checker;

    StaticRefs(BlockScopes pass, TypeChecker checker) {
        this.pass = pass;
        this.checker = checker;
    }

    Object resolve(AstNode expr, int depth) {
        if (expr == null || depth > 16) {
            return null;
        }
        AstNode current = expr;
        while (current instanceof AstExpr.Block block
                && block.expressions().size() == 1
                && !pass.analysis.opensScope(block)) {
            current = block.expressions().getFirst();
        }
        if (current instanceof AstExpr.ClassDef
                || current instanceof AstExpr.InterfaceDef
                || current instanceof AstExpr.EnumDef) {
            if (!isStaticTopLevelTypeExpr(pass.analysis, current)) {
                return null;
            }
            return pass.typeNodes.get(current);
        }
        if (current instanceof AstExpr.Call call) {
            return pass.modules.get(call);
        }
        if (current instanceof AstExpr.Ident id) {
            Object resolved = TypeChecker.resolveName(id, id.name(), checker.occurrenceScopeOf(id));
            if (resolved instanceof AstExpr.Def def) {
                if (checker.isReassigned(def)) {
                    return null;
                }
                if (!checker.inFile(def) && pass.session != null) {
                    return pass.session.staticSingletons.get(def);
                }
                return resolve(def.value(), depth + 1);
            }
            return null;
        }
        if (current instanceof AstExpr.Select sel) {
            if (sel.safe()) {
                return null;
            }
            Object recv = resolve(sel.target(), depth + 1);
            if (recv instanceof ModuleInterface mod) {
                TypedModuleSummary summary = mod.summary();
                if (summary == null || !mod.exports().contains(sel.member())) {
                    return null;
                }
                return summary.staticSingleton(sel.member());
            }
        }
        return null;
    }

    static boolean isStaticTopLevelTypeExpr(ScopeAnalysis analysis, AstNode typeExpr) {
        if (analysis == null) {
            return false;
        }
        AstNode cur = typeExpr;
        while (cur != null) {
            AstNode parent = analysis.parent(cur);
            if (parent instanceof AstFile) {
                return true;
            }
            if (parent instanceof AstExpr.Def def && def.value() == cur) {
                cur = def;
            } else if (parent instanceof AstExpr.Call call && call.callee() == cur) {
                cur = call;
            } else if (parent instanceof AstExpr.Block block
                    && block.expressions().size() == 1
                    && !(block.expressions().getFirst() instanceof AstExpr.Def)) {
                cur = block;
            } else {
                return false;
            }
        }
        return false;
    }

    Object freeze(Object ref) {
        if (ref instanceof TypeNode || ref instanceof ModuleInterface) {
            return ref;
        }
        return null;
    }

    /**
     * The static singleton each top-level def of this input names, detached from the AST, for the
     * session.
     */
    Map<AstNode, Object> frozenSingletons() {
        Map<AstNode, Object> frozen = new IdentityHashMap<>();
        for (AstNode decl : pass.definitionScopes.keySet()) {
            if (checker.inFile(decl)
                    && decl instanceof AstExpr.Def def
                    && !checker.isReassigned(def)) {
                Object ref = freeze(resolve(def.value(), 0));
                if (ref != null) {
                    frozen.put(def, ref);
                }
            }
        }
        return frozen;
    }
}
