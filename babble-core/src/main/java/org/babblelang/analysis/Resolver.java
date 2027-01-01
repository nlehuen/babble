package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstPattern;
import org.babblelang.ast.AstType;

/**
 * Binds every name to its declaration at compile time (compiler phase 2, §7.1 of the design). It
 * runs after {@link BlockScopes} and {@link TypeChecks}, on the scope tree they built, and its
 * result is only used by the compiler: the interpreter keeps its namespaces.
 */
final class Resolver {
    /** Scopes compiled into a method of their own. */
    private static final Set<ScopeNode.Kind> METHODS =
            EnumSet.of(
                    ScopeNode.Kind.FILE,
                    ScopeNode.Kind.FUNCTION,
                    ScopeNode.Kind.CLASS_BODY,
                    ScopeNode.Kind.INIT_BODY);

    private final BlockScopes pass;
    private final Resolution resolution = new Resolution();
    private final Map<ScopeNode, Map<String, Resolution.Variable>> variables =
            new LinkedHashMap<>();

    Resolver(BlockScopes pass) {
        this.pass = pass;
    }

    Resolution run() {
        for (ScopeNode scope : pass.orderedScopes) {
            if (isNamespace(scope)) {
                resolution.namespaceScopes.add(scope.owner);
            } else {
                declareVariables(scope);
            }
        }
        for (BlockScopes.Occurrence occurrence : pass.occurrences) {
            bind(occurrence.ctx(), occurrence.name(), occurrence.scope());
        }
        for (BlockScopes.Occurrence occurrence : pass.dimPathOccurrences) {
            bindDimPathValue(occurrence.ctx(), occurrence.name(), occurrence.scope());
        }
        // Declarations bind to their own variable (each unnamed '_' gets a distinct frame slot).
        for (AstNode decl : pass.definitionOrder) {
            ScopeNode defScope = pass.definitionScopes.get(decl);
            Map<String, Resolution.Variable> declaredHere = variables.get(defScope);
            if (declaredHere != null) {
                String name = declarationName(decl);
                if ("_".equals(name)) {
                    VariableKind kind =
                            isDefinitionDecl(decl)
                                    ? VariableKind.DEFINITION
                                    : VariableKind.PARAMETER;
                    Resolution.Variable unnamed =
                            new Resolution.Variable("_", kind, method(defScope).owner, decl);
                    resolution.bindings.put(decl, unnamed);
                    resolution.declared.get(defScope.owner).add(unnamed);
                } else {
                    resolution.bindings.put(decl, declaredHere.get(name));
                }
            }
        }
        // Types in implements lists, and super calls' interfaces: their first name.
        for (TypeNode type : pass.types) {
            for (AstType parentType : type.parentTypes) {
                bind(parentType, firstName(parentType), type.scope);
            }
        }
        for (BlockScopes.PendingSuper pending : pass.supers) {
            AstType target = pass.analysis.hierarchy().superTarget(pending.ctx());
            bind(pending.ctx(), firstName(target), pending.scope());
            bind(pass.analysis.parent(pending.ctx()), "this", pending.scope());
        }
        // Any outer lexical variable captured by a parameterized `init (...) -> (...)` must also be
        // carried by the enclosing class's captured array (`BabbleClass.captured()`).
        for (TypeNode type : pass.types) {
            if (type.ctx instanceof AstExpr.ClassDef cls) {
                for (TypeNode.Constructor ctor : type.constructors) {
                    if (!ctor.isPrimary && ctor.ctx != null) {
                        Set<Resolution.Variable> initCaps = resolution.captured.get(ctor.ctx);
                        if (initCaps != null && !initCaps.isEmpty()) {
                            resolution
                                    .captured
                                    .computeIfAbsent(cls, k -> new LinkedHashSet<>())
                                    .addAll(initCaps);
                        }
                    }
                }
            }
        }
        EnumScopes.checkZeroCapture(pass, resolution);
        return resolution;
    }

    private static String declarationName(AstNode decl) {
        return switch (decl) {
            case AstExpr.Def def -> def.name();
            case AstPattern.DefTupleElem.Bind tb -> tb.name();
            case AstPattern.DefRecordElem.Bind rb -> rb.name();
            case AstExpr.For forExpr -> forExpr.name();
            case AstExpr.CatchClause cc -> cc.name();
            case AstPattern.Binding bp -> bp.name();
            case AstPattern.RestPattern rp -> rp.bindingName();
            case AstExpr.ElseClause ec -> ec.bindingName();
            default -> ScopeAnalysis.paramName(decl);
        };
    }

    private static boolean isDefinitionDecl(AstNode decl) {
        return decl instanceof AstExpr.Def
                || decl instanceof AstPattern.DefTupleElem.Bind
                || decl instanceof AstPattern.DefRecordElem.Bind;
    }

    private static String firstName(AstType type) {
        return ScopeAnalysis.simpleType(type).path().getFirst();
    }

    // ---------------------------------------------------------------- representation

    private static ScopeNode method(ScopeNode scope) {
        ScopeNode s = scope;
        while (!METHODS.contains(s.kind)) {
            s = s.parent;
        }
        return s;
    }

    private boolean isNamespace(ScopeNode scope) {
        return scope.kind == ScopeNode.Kind.FILE || scope.kind == ScopeNode.Kind.INTERFACE_BODY;
    }

    private void declareVariables(ScopeNode scope) {
        AstNode method = method(scope).owner;
        Map<String, Resolution.Variable> declaredHere = new LinkedHashMap<>();
        for (Map.Entry<String, AstNode> name : scope.names.entrySet()) {
            AstNode declNode = name.getValue();
            VariableKind kind =
                    isDefinitionDecl(declNode) ? VariableKind.DEFINITION : VariableKind.PARAMETER;
            declaredHere.put(
                    name.getKey(), new Resolution.Variable(name.getKey(), kind, method, declNode));
        }
        boolean hasThis =
                scope.kind == ScopeNode.Kind.CLASS_BODY
                        || scope.kind == ScopeNode.Kind.INIT_BODY
                        || scope.kind == ScopeNode.Kind.STATIC_BODY
                        || (scope.kind == ScopeNode.Kind.FUNCTION && scope.memberOf != null);
        if (hasThis) {
            declaredHere.put(
                    "this", new Resolution.Variable("this", VariableKind.THIS, method, null));
        }
        if (scope.kind == ScopeNode.Kind.FUNCTION) {
            declaredHere.put(
                    "$recurse",
                    new Resolution.Variable("$recurse", VariableKind.RECURSE, method, null));
        }
        variables.put(scope, declaredHere);
        resolution.declared.put(scope.owner, new ArrayList<>(declaredHere.values()));
    }

    // ---------------------------------------------------------------- binding

    private void bindDimPathValue(AstNode occurrence, String name, ScopeNode from) {
        for (ScopeNode s = from; s != null; s = s.parent) {
            Map<String, Resolution.Variable> declaredHere = variables.get(s);
            if (declaredHere != null) {
                Resolution.Variable variable = declaredHere.get(name);
                if (variable != null && !notBoundYet(occurrence, s, variable)) {
                    AstNode decl = variable.declaration();
                    if (!(decl instanceof AstExpr.Def def)
                            || !(def.value() instanceof AstExpr.ClassDef
                                    || def.value() instanceof AstExpr.InterfaceDef
                                    || def.value() instanceof AstExpr.EnumDef
                                    || def.value() instanceof AstExpr.TypeAlias)) {
                        use(variable, s, from);
                    }
                    return;
                }
            } else if (s.names.containsKey(name)) {
                return;
            }
        }
    }

    /**
     * Finds the declaration a name refers to from a scope. A name found in a namespace scope, or
     * nowhere, is resolved at runtime, through the namespace chain: the same namespace a static
     * walk would find, since frame scopes in between declare nothing in any namespace.
     */
    private void bind(AstNode occurrence, String name, ScopeNode from) {
        for (ScopeNode s = from; s != null; s = s.parent) {
            Map<String, Resolution.Variable> declaredHere = variables.get(s);
            if (declaredHere != null) {
                Resolution.Variable variable = declaredHere.get(name);
                if (variable != null && !notBoundYet(occurrence, s, variable)) {
                    use(variable, s, from);
                    resolution.bindings.put(occurrence, variable);
                    return;
                }
            } else if (s.names.containsKey(name)
                    || (name.equals("this")
                            && (s.kind == ScopeNode.Kind.CLASS_BODY
                                    || s.kind == ScopeNode.Kind.INIT_BODY
                                    || s.kind == ScopeNode.Kind.STATIC_BODY
                                    || (s.kind == ScopeNode.Kind.FUNCTION && s.memberOf != null)))
                    || (name.equals("$recurse") && s.kind == ScopeNode.Kind.FUNCTION)) {
                return;
            }
        }
    }

    /**
     * Parameters are bound in order, and a default value is evaluated before the parameters from
     * its own onwards are bound: those are not visible to it yet, and the name refers to whatever
     * an outer scope declares, as in the interpreter. A function literal in the default runs later,
     * and sees them.
     */
    private boolean notBoundYet(AstNode occurrence, ScopeNode scope, Resolution.Variable variable) {
        if (variable.kind() != VariableKind.PARAMETER) {
            return false;
        }
        for (AstNode p = occurrence; p != null && p != scope.owner; p = pass.analysis.parent(p)) {
            if (p instanceof AstExpr.Fn) {
                return false;
            }
            if (ScopeAnalysis.isParamDecl(p) && pass.analysis.parent(p) == scope.owner) {
                List<? extends AstNode> parameters = ownerParams(scope.owner);
                return indexOfIdentity(parameters, p)
                        <= indexOfIdentity(parameters, variable.declaration());
            }
        }
        return false;
    }

    /**
     * A variable used from another method than its own is captured, and every method between the
     * use and the declaration carries it. Immutable variables that are definitely initialized
     * before every capture site are captured by value ({@code BIP034-I5}); mutable {@code var}s and
     * forward/self-recursive captures use a heap {@code Cell}.
     */
    private void use(Resolution.Variable variable, ScopeNode declScope, ScopeNode from) {
        variable.markUsed();
        ScopeNode method = method(from);
        ScopeNode captureSite = null;
        while (method.owner != variable.method()) {
            captureSite = method;
            resolution
                    .captured
                    .computeIfAbsent(method.owner, m -> new LinkedHashSet<>())
                    .add(variable);
            method = method(method.parent);
        }
        if (captureSite != null) {
            if (!variable.isCell() && canCaptureByValue(variable, declScope, captureSite.owner)) {
                variable.markCapturedByValue();
            } else {
                variable.markCell();
            }
            if (captureSite.memberOf != null) {
                variable.markKept();
            }
        }
    }

    private boolean canCaptureByValue(
            Resolution.Variable variable, ScopeNode declScope, AstNode captureSite) {
        VariableKind kind = variable.kind();
        if (kind == VariableKind.THIS || kind == VariableKind.RECURSE) {
            return true;
        }
        AstNode decl = variable.declaration();
        if (decl == null || ScopeAnalysis.isVar(decl)) {
            return false;
        }
        if (kind == VariableKind.PARAMETER) {
            if (decl instanceof AstExpr.For
                    || decl instanceof AstExpr.CatchClause
                    || decl instanceof AstPattern.Binding
                    || decl instanceof AstPattern.RestPattern
                    || decl instanceof AstExpr.ElseClause) {
                return true;
            }
            if (ScopeAnalysis.isParamDecl(decl)) {
                for (AstNode p = captureSite;
                        p != null && p != declScope.owner;
                        p = pass.analysis.parent(p)) {
                    if (ScopeAnalysis.isParamDecl(p)
                            && pass.analysis.parent(p) == declScope.owner) {
                        List<? extends AstNode> parameters = ownerParams(declScope.owner);
                        return indexOfIdentity(parameters, decl) < indexOfIdentity(parameters, p);
                    }
                }
                return true;
            }
            return false;
        }
        if (kind == VariableKind.DEFINITION) {
            if (decl instanceof AstExpr.Def) {
                return strictlyPrecedesInScope(decl, captureSite, declScope);
            }
            if (decl instanceof AstPattern.DefTupleElem.Bind
                    || decl instanceof AstPattern.DefRecordElem.Bind) {
                AstNode stmt = decl;
                while (stmt != null && !(stmt instanceof AstExpr.DefDestructure)) {
                    stmt = pass.analysis.parent(stmt);
                }
                return stmt != null && strictlyPrecedesInScope(stmt, captureSite, declScope);
            }
        }
        return false;
    }

    private boolean strictlyPrecedesInScope(
            AstNode decl, AstNode captureSite, ScopeNode declScope) {
        List<AstExpr> stmts = scopeStatements(declScope.owner);
        if (stmts.isEmpty()) {
            return false;
        }
        int declIdx = indexOfIdentity(stmts, decl);
        if (declIdx < 0) {
            return false;
        }
        for (AstNode p = captureSite;
                p != null && p != declScope.owner;
                p = pass.analysis.parent(p)) {
            int siteIdx = indexOfIdentity(stmts, p);
            if (siteIdx >= 0) {
                return declIdx < siteIdx;
            }
        }
        return false;
    }

    private static List<AstExpr> scopeStatements(AstNode owner) {
        return switch (owner) {
            case AstExpr.Block b -> b.expressions();
            case AstExpr.Fn fn -> fn.body() != null ? fn.body().expressions() : List.of();
            case AstExpr.ClassDef cls -> cls.body() != null ? cls.body().expressions() : List.of();
            case AstExpr.Init init -> init.body() != null ? init.body().expressions() : List.of();
            case AstExpr.EnumDef en -> en.body() != null ? en.body().expressions() : List.of();
            default -> List.of();
        };
    }

    private static List<? extends AstNode> ownerParams(AstNode owner) {
        return switch (owner) {
            case AstExpr.ClassDef cls -> cls.params();
            case AstExpr.Fn fn -> fn.params();
            case AstExpr.Init init -> init.params();
            default -> List.of();
        };
    }

    private static int indexOfIdentity(List<? extends AstNode> list, AstNode target) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i) == target) {
                return i;
            }
        }
        return -1;
    }
}
