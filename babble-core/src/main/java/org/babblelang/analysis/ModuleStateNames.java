package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.analysis.model.Type;
import org.babblelang.parser.BabbleParser;

/**
 * Whether a class, record or object names mutable module state: a {@code FILE}-scope {@code var},
 * or a {@code FILE}-scope {@code def} holding a value that is neither deeply immutable nor {@code
 * const shared}. Its instances then reach that state through their methods, so they are not deeply
 * immutable ({@code BIP053} §4.9, {@code BIP032} round 30), although the resolver reads module defs
 * as globals rather than as captures.
 *
 * <p>Classes, modules, Java classes and packages are namespaces: naming them does not count. Naming
 * a module function counts when the function names mutable module state.
 */
final class ModuleStateNames {
    private final TypeChecker checker;

    /** The occurrences that name a module def, with the def each one names. */
    private Map<ParserRuleContext, BabbleParser.DefExpressionContext> moduleDefOccurrences;

    /** The module defs each type names: the parse tree does not change. */
    private final Map<ParserRuleContext, List<BabbleParser.DefExpressionContext>> namedByType =
            new IdentityHashMap<>();

    /** Types whose answer is being computed: a type naming a def of its own type is not state. */
    private final Set<ParserRuleContext> inProgress = new HashSet<>();

    ModuleStateNames(TypeChecker checker) {
        this.checker = checker;
    }

    /** Whether the type, or function value, {@code typeCtx} declares names mutable module state. */
    boolean namesModuleState(ParserRuleContext typeCtx) {
        if (typeCtx == null || !inProgress.add(typeCtx)) {
            return false;
        }
        try {
            for (BabbleParser.DefExpressionContext def : defsNamedIn(typeCtx)) {
                if (isState(def)) {
                    return true;
                }
            }
            return false;
        } finally {
            inProgress.remove(typeCtx);
        }
    }

    private boolean isState(BabbleParser.DefExpressionContext def) {
        if (def.VAR() != null) {
            return true;
        }
        BabbleParser.CapPrefixContext cap = def.type() != null ? def.type().capPrefix() : null;
        boolean mutPrefix = cap != null && cap.MUT() != null;
        boolean sharedPrefix = cap != null && cap.SHARED() != null && !mutPrefix;
        boolean constUnique = cap != null && cap.CONST() != null && cap.UNIQUE() != null;
        // An export is a stored position: bare, it is const shared.
        if (sharedPrefix || constUnique || (def.EXPORT() != null && !mutPrefix)) {
            return false;
        }
        Type type = checker.walk.declarationTypes.get(def);
        if (type == null) {
            // An unannotated def's type is its converged slot: read without becoming a dependency.
            type = checker.slots.inferredType(SlotInference.DEFS, def);
        }
        if (type == null
                || type == Type.ERROR
                || type instanceof Type.Module
                || type instanceof Type.ClassValue
                || type instanceof Type.JavaClassValue
                || type instanceof Type.JavaPackage) {
            return false;
        }
        if (type instanceof Type.Function || type instanceof Type.Overloaded) {
            // A module function is state when the closure it holds names state itself.
            return def.value != null && namesModuleState(def.value);
        }
        return !checker.isDeeplyImmutable(type);
    }

    private List<BabbleParser.DefExpressionContext> defsNamedIn(ParserRuleContext typeCtx) {
        List<BabbleParser.DefExpressionContext> cached = namedByType.get(typeCtx);
        if (cached != null) {
            return cached;
        }
        if (moduleDefOccurrences == null) {
            moduleDefOccurrences = new IdentityHashMap<>();
            for (BlockScopes.Occurrence occurrence : checker.pass.occurrences) {
                BabbleParser.DefExpressionContext def =
                        moduleDef(occurrence.name(), occurrence.scope());
                if (def != null) {
                    moduleDefOccurrences.put(occurrence.ctx(), def);
                }
            }
        }
        List<BabbleParser.DefExpressionContext> named = new ArrayList<>();
        for (Map.Entry<ParserRuleContext, BabbleParser.DefExpressionContext> e :
                moduleDefOccurrences.entrySet()) {
            if (isWithin(e.getKey(), typeCtx)) {
                named.add(e.getValue());
            }
        }
        namedByType.put(typeCtx, named);
        return named;
    }

    /** The module def a name refers to from {@code from}, or null when a nearer scope binds it. */
    private static BabbleParser.DefExpressionContext moduleDef(String name, ScopeNode from) {
        for (ScopeNode s = from; s != null; s = s.parent) {
            ParserRuleContext decl = s.names.get(name);
            if (decl != null) {
                return s.kind == ScopeNode.Kind.FILE
                                && decl instanceof BabbleParser.DefExpressionContext def
                        ? def
                        : null;
            }
        }
        return null;
    }

    private static boolean isWithin(ParserRuleContext ctx, ParserRuleContext ancestor) {
        for (ParserRuleContext c = ctx; c != null; c = c.getParent()) {
            if (c == ancestor) {
                return true;
            }
        }
        return false;
    }
}
