package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.parser.BabbleParser;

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
        for (ScopeNode scope : pass.scopeNodes.values()) {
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
        for (Map.Entry<ParserRuleContext, ScopeNode> definition :
                pass.definitionScopes.entrySet()) {
            ScopeNode defScope = definition.getValue();
            Map<String, Resolution.Variable> declaredHere = variables.get(defScope);
            if (declaredHere != null) {
                ParserRuleContext decl = definition.getKey();
                String name =
                        decl instanceof BabbleParser.DefExpressionContext def
                                ? def.name.getText()
                                : decl instanceof BabbleParser.DefTupleBindContext tb
                                        ? tb.name.getText()
                                        : decl instanceof BabbleParser.DefRecordBindContext rb
                                                ? rb.name.getText()
                                                : decl
                                                                instanceof
                                                                BabbleParser.ForExpressionContext
                                                                        forExpr
                                                        ? forExpr.name.getText()
                                                        : decl
                                                                        instanceof
                                                                        BabbleParser
                                                                                        .CatchClauseContext
                                                                                cc
                                                                ? cc.name.getText()
                                                                : decl
                                                                                instanceof
                                                                                BabbleParser
                                                                                                .BindingPatternContext
                                                                                        bp
                                                                        ? bp.name.getText()
                                                                        : decl
                                                                                        instanceof
                                                                                        BabbleParser
                                                                                                        .RestPatternContext
                                                                                                rp
                                                                                ? rp.name.getText()
                                                                                : decl
                                                                                                instanceof
                                                                                                BabbleParser
                                                                                                                .ElseClauseContext
                                                                                                        ec
                                                                                        ? ec.name
                                                                                                .getText()
                                                                                        : ScopeAnalysis
                                                                                                .paramId(
                                                                                                        decl)
                                                                                                .getText();
                if ("_".equals(name)) {
                    VariableKind kind =
                            (decl instanceof BabbleParser.DefExpressionContext
                                            || decl instanceof BabbleParser.DefTupleBindContext
                                            || decl instanceof BabbleParser.DefRecordBindContext)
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
            for (BabbleParser.TypeContext parentType : type.parentTypes) {
                bind(parentType, firstName(parentType), type.scope);
            }
        }
        for (BlockScopes.PendingSuper pending : pass.supers) {
            BabbleParser.TypeContext target = pass.analysis.hierarchy().superTarget(pending.ctx());
            bind(pending.ctx(), firstName(target), pending.scope());
            bind(pending.ctx().getParent(), "this", pending.scope());
        }
        // Any outer lexical variable captured by a parameterized `init (...) -> (...)` must also be
        // carried by the enclosing class's captured array (`BabbleClass.captured()`).
        for (TypeNode type : pass.types) {
            if (type.ctx instanceof BabbleParser.ClassExpressionContext cls) {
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

    private static String firstName(BabbleParser.TypeContext type) {
        return ScopeAnalysis.simpleTypePath(ScopeAnalysis.simpleType(type)).get(0);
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
        ParserRuleContext method = method(scope).owner;
        Map<String, Resolution.Variable> declaredHere = new LinkedHashMap<>();
        for (Map.Entry<String, ParserRuleContext> name : scope.names.entrySet()) {
            ParserRuleContext declNode = name.getValue();
            VariableKind kind =
                    (declNode instanceof BabbleParser.DefExpressionContext
                                    || declNode instanceof BabbleParser.DefTupleBindContext
                                    || declNode instanceof BabbleParser.DefRecordBindContext)
                            ? VariableKind.DEFINITION
                            : VariableKind.PARAMETER;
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

    private void bindDimPathValue(ParserRuleContext occurrence, String name, ScopeNode from) {
        for (ScopeNode s = from; s != null; s = s.parent) {
            Map<String, Resolution.Variable> declaredHere = variables.get(s);
            if (declaredHere != null) {
                Resolution.Variable variable = declaredHere.get(name);
                if (variable != null && !notBoundYet(occurrence, s, variable)) {
                    ParserRuleContext decl = variable.declaration();
                    if (!(decl instanceof BabbleParser.DefExpressionContext def)
                            || !(ScopeAnalysis.unwrap(def.value)
                                            instanceof BabbleParser.ClassExpressionContext
                                    || ScopeAnalysis.unwrap(def.value)
                                            instanceof BabbleParser.InterfaceExpressionContext
                                    || ScopeAnalysis.unwrap(def.value)
                                            instanceof BabbleParser.EnumExpressionContext
                                    || ScopeAnalysis.unwrap(def.value)
                                            instanceof BabbleParser.TypeAliasExpressionContext)) {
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
    private void bind(ParserRuleContext occurrence, String name, ScopeNode from) {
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
    private static boolean notBoundYet(
            ParserRuleContext occurrence, ScopeNode scope, Resolution.Variable variable) {
        if (variable.kind() != VariableKind.PARAMETER) {
            return false;
        }
        for (ParserRuleContext p = occurrence; p != null && p != scope.owner; p = p.getParent()) {
            if (p instanceof BabbleParser.FunctionLiteralContext) {
                return false;
            }
            if (ScopeAnalysis.isParamDecl(p) && p.getParent().getParent() == scope.owner) {
                List<? extends ParserRuleContext> parameters =
                        p instanceof BabbleParser.ClassParamContext
                                ? ((BabbleParser.ClassParametersContext) p.getParent()).classParam()
                                : ((BabbleParser.FnParametersContext) p.getParent()).fnParam();
                return parameters.indexOf(p) <= parameters.indexOf(variable.declaration());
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
        }
    }

    private static boolean canCaptureByValue(
            Resolution.Variable variable, ScopeNode declScope, ParserRuleContext captureSite) {
        VariableKind kind = variable.kind();
        if (kind == VariableKind.THIS || kind == VariableKind.RECURSE) {
            return true;
        }
        ParserRuleContext decl = variable.declaration();
        if (decl == null || ScopeAnalysis.isVar(decl)) {
            return false;
        }
        if (kind == VariableKind.PARAMETER) {
            if (decl instanceof BabbleParser.ForExpressionContext
                    || decl instanceof BabbleParser.CatchClauseContext
                    || decl instanceof BabbleParser.BindingPatternContext
                    || decl instanceof BabbleParser.RestPatternContext
                    || decl instanceof BabbleParser.ElseClauseContext) {
                return true;
            }
            if (ScopeAnalysis.isParamDecl(decl)) {
                for (ParserRuleContext p = captureSite;
                        p != null && p != declScope.owner;
                        p = p.getParent()) {
                    if (ScopeAnalysis.isParamDecl(p)
                            && p.getParent().getParent() == declScope.owner) {
                        List<? extends ParserRuleContext> parameters =
                                p instanceof BabbleParser.ClassParamContext
                                        ? ((BabbleParser.ClassParametersContext) p.getParent())
                                                .classParam()
                                        : ((BabbleParser.FnParametersContext) p.getParent())
                                                .fnParam();
                        return parameters.indexOf(decl) < parameters.indexOf(p);
                    }
                }
                return true;
            }
            return false;
        }
        if (kind == VariableKind.DEFINITION) {
            if (decl instanceof BabbleParser.DefExpressionContext) {
                return strictlyPrecedesInScope(decl, captureSite, declScope);
            }
            if (decl instanceof BabbleParser.DefTupleBindContext
                    || decl instanceof BabbleParser.DefRecordBindContext) {
                ParserRuleContext stmt = decl;
                while (stmt != null
                        && !(stmt instanceof BabbleParser.DefDestructureExpressionContext)) {
                    stmt = stmt.getParent();
                }
                return stmt != null && strictlyPrecedesInScope(stmt, captureSite, declScope);
            }
        }
        return false;
    }

    private static boolean strictlyPrecedesInScope(
            ParserRuleContext decl, ParserRuleContext captureSite, ScopeNode declScope) {
        List<? extends ParserRuleContext> stmts = scopeStatements(declScope.owner);
        if (stmts.isEmpty()) {
            return false;
        }
        int declIdx = -1;
        for (int i = 0; i < stmts.size(); i++) {
            if (stmts.get(i) == decl) {
                declIdx = i;
                break;
            }
        }
        if (declIdx < 0) {
            return false;
        }
        for (ParserRuleContext p = captureSite;
                p != null && p != declScope.owner;
                p = p.getParent()) {
            for (int i = 0; i < stmts.size(); i++) {
                if (stmts.get(i) == p) {
                    return declIdx < i;
                }
            }
        }
        return false;
    }

    private static List<? extends ParserRuleContext> scopeStatements(ParserRuleContext owner) {
        if (owner instanceof BabbleParser.BlockContext b) {
            return b.expression();
        }
        if (owner instanceof BabbleParser.FunctionLiteralContext fn && fn.block() != null) {
            return fn.block().expression();
        }
        if (owner instanceof BabbleParser.ClassExpressionContext cls && cls.classBlock != null) {
            return cls.classBlock.expression();
        }
        if (owner instanceof BabbleParser.EnumExpressionContext en && en.enumBlock != null) {
            return en.enumBlock.expression();
        }
        return List.of();
    }
}
