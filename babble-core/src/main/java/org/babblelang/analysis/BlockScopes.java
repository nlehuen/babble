package org.babblelang.analysis;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.common.ClassShape;
import org.babblelang.parser.BabbleBaseVisitor;
import org.babblelang.parser.BabbleParser;

/**
 * The analysis run on every file before either mode executes it. This first pass walks the scopes;
 * {@link TypeChecks} then resolves what needs the whole file.
 *
 * <ul>
 *   <li>It computes the names each scope defines, so that they can be declared when the scope is
 *       entered (hoisting), and the members of classes, objects and interfaces.
 *   <li>It rejects two definitions of one name in a scope, and a definition in a {@code while}
 *       test, which would run on every iteration.
 *   <li>It checks where {@code return}, {@code this}, {@code super}, {@code private} and header
 *       {@code def}s may appear.
 * </ul>
 *
 * Scopes are opened by the file, function literals (shared by the parameters and the top level of
 * the body), packages, class and object bodies, interface bodies, static blocks, and every other
 * block: a block expression, an {@code if} branch or a {@code while} body. The top-level {@code
 * def}s of a class, object, interface or static body declare members, which bind no unqualified
 * name.
 */
public final class BlockScopes extends BabbleBaseVisitor<Void> {
    enum ReturnTarget {
        NONE,
        FUNCTION,
        DEFAULT,
        CLASS_BODY,
        INIT_BODY,
        PARALLEL
    }

    record PendingSuper(
            BabbleParser.SuperExpressionContext ctx,
            TypeNode owner,
            ScopeNode scope,
            String member) {}

    record PendingAccess(
            ParserRuleContext ctx,
            ParserRuleContext receiver,
            String member,
            boolean assignment,
            ScopeNode scope) {}

    record PendingAssignment(
            BabbleParser.AssignExpressionContext ctx, String name, ScopeNode scope) {}

    /** {@code import("file.ba")}: a static import (BIP005 §4.2). */
    record PendingImport(BabbleParser.CallContext ctx, String name, ScopeNode scope) {}

    /**
     * A use of a lexical name: a plain name, an unqualified assignment, {@code this} or {@code
     * recurse}.
     */
    record Occurrence(ParserRuleContext ctx, String name, ScopeNode scope) {}

    record PendingAxiomExpr(BabbleParser.AxiomExpressionContext ctx, ScopeNode scope) {}

    final ScopeAnalysis analysis = new ScopeAnalysis();
    org.babblelang.analysis.typed.LoweringSink loweringSink =
            org.babblelang.analysis.typed.LoweringSink.NOOP;
    final List<TypeNode> types = new ArrayList<>();
    final Map<BabbleParser.DefExpressionContext, EnumScopes.EnumConstBinding> enumConstantDefs =
            new java.util.IdentityHashMap<>();

    final List<PendingSuper> supers = new ArrayList<>();
    final List<PendingAccess> accesses = new ArrayList<>();
    final List<PendingAssignment> assignments = new ArrayList<>();
    final Map<ParserRuleContext, ScopeNode> definitionScopes = new LinkedHashMap<>();
    final Map<ParserRuleContext, TypeNode> typeNodes = new HashMap<>();
    final Map<TypeDescriptor, TypeNode> nodesByDescriptor = new java.util.IdentityHashMap<>();
    final Map<TypeDescriptor.Member, TypeNode.Member> membersByDescriptor =
            new java.util.IdentityHashMap<>();

    TypeNode typeNode(TypeDescriptor descriptor) {
        return descriptor != null ? nodesByDescriptor.get(descriptor) : null;
    }

    TypeNode.Member memberNode(TypeDescriptor.Member descriptor) {
        return descriptor != null ? membersByDescriptor.get(descriptor) : null;
    }

    final Map<ParserRuleContext, ScopeNode> scopeNodes = new HashMap<>();
    final List<Occurrence> occurrences = new ArrayList<>();
    final List<PendingImport> imports = new ArrayList<>();
    final List<PendingAxiomExpr> axiomExpressions = new ArrayList<>();

    /**
     * Implicit prelude pure-Babble interfaces exported by {@code std/atoms} ({@code BIP051-D22}).
     */
    static final Set<String> PRELUDE_ATOM_TYPES = Set.of("Closer", "MemoryBuffer", "Allocator");

    static boolean isPreludeAtomType(String name) {
        return name != null && PRELUDE_ATOM_TYPES.contains(name);
    }

    /**
     * Zero-wrapper JVM/Wasm protocol aliases exposed in the implicit prelude ({@code BIP051-D22}).
     */
    static Class<?> preludeProtocolClass(String name) {
        return switch (name) {
            case "Iterable" -> java.lang.Iterable.class;
            case "Iterator" -> java.util.Iterator.class;
            case "Comparable" -> java.lang.Comparable.class;
            case "Comparator" -> java.util.Comparator.class;
            case "Appendable" -> java.lang.Appendable.class;
            default -> null;
        };
    }

    private record PendingPreludeAtom(String name, ScopeNode scope, int line) {}

    /** The interfaces of the files imported statically, by import call. */
    final Map<BabbleParser.CallContext, ModuleInterface> modules = new LinkedHashMap<>();

    /** Lazily loaded {@code std/atoms} module when a prelude atom type is referenced unshadowed. */
    ModuleInterface preludeAtoms;

    private final List<PendingPreludeAtom> preludeAtomRefs = new ArrayList<>();

    /** The interactive session the file is an input of, or null. */
    final AnalysisSession session;

    final HostEffects hostEffects;
    final Map<BabbleParser.SuperExpressionContext, TypeChecks.Provider> superProviders =
            new HashMap<>();

    /** The file's type and effect summary, once analysed (what a session keeps of it). */
    TypedModuleSummary summary;

    ScopeNode fileScope;

    private final Deque<ScopeNode> scopes = new ArrayDeque<>();
    private ReturnTarget returnTarget = ReturnTarget.NONE;
    private int loopDepth = 0;
    private boolean inFinally = false;
    private int finallyLoopFloor = 0;

    /**
     * The key of the module analysed, its types' ids derive from, or null: see {@link
     * ModuleLoader#moduleKey}.
     */
    private String moduleKey;

    /** How many types of each name the module has so far, for their ids. */
    private final Map<String, Integer> typeNames = new HashMap<>();

    private BlockScopes(AnalysisSession session, HostEffects hostEffects) {
        this.session = session;
        this.hostEffects = hostEffects != null ? hostEffects : HostEffects.DEFAULT;
        if (session != null) {
            // What earlier inputs defined is found like what the file defines.
            typeNodes.putAll(session.typeNodes);
            for (TypeNode tn : session.typeNodes.values()) {
                nodesByDescriptor.put(tn.descriptor, tn);
                for (TypeNode.Member m : tn.members.values()) {
                    membersByDescriptor.put(m.descriptor, m);
                }
                for (TypeNode.Member m : tn.statics.values()) {
                    membersByDescriptor.put(m.descriptor, m);
                }
            }
            definitionScopes.putAll(session.definitionScopes);
            modules.putAll(session.modules);
            preludeAtoms = session.preludeAtoms;
            if (session.scope != null) {
                scopes.push(session.scope);
            }
        }
    }

    public static ScopeAnalysis analyze(BabbleParser.FileContext file) {
        return analyze(file, null);
    }

    /**
     * @param session the interactive session the file is an input of, whose earlier inputs it sees
     *     the definitions of, or null. The session only changes when the result is {@link
     *     AnalysisSession#commit committed}.
     */
    public static ScopeAnalysis analyze(BabbleParser.FileContext file, AnalysisSession session) {
        return analyze(file, session, null);
    }

    /**
     * @param loader what loads the files the file imports statically, or null to leave every import
     *     to runtime
     */
    public static ScopeAnalysis analyze(
            BabbleParser.FileContext file, AnalysisSession session, ModuleLoader loader) {
        return analyze(file, session, loader, HostEffects.DEFAULT);
    }

    public static ScopeAnalysis analyze(
            BabbleParser.FileContext file,
            AnalysisSession session,
            ModuleLoader loader,
            HostEffects hostEffects) {
        return analyze(file, session, loader, hostEffects, null);
    }

    public static ScopeAnalysis analyze(
            BabbleParser.FileContext file,
            AnalysisSession session,
            ModuleLoader loader,
            HostEffects hostEffects,
            org.babblelang.analysis.typed.LoweringSink loweringSink) {
        BlockScopes pass = new BlockScopes(session, hostEffects);
        pass.loweringSink =
                loweringSink != null ? loweringSink : new AstScopeLoweringSink(pass.analysis);
        pass.moduleKey = loader != null ? loader.moduleKey() : null;
        pass.analysis.setSourceName(resolveSourceName(file, loader));
        pass.analysis.setPass(pass);
        if (session != null) {
            pass.analysis.setSession(session);
        }
        pass.fileScope =
                pass.inScope(ScopeNode.Kind.FILE, file, null, () -> pass.visitChildren(file));
        // The exported names are known: a file importing this one back, in a cycle, sees them.
        ModuleInterface self = new ModuleInterface(pass);
        if (loader != null) {
            loader.started(self);
            for (PendingImport pending : pass.imports) {
                // A script that defines its own import calls it, not the implicit one.
                if (TypeChecks.resolveName("import", pending.scope()) == null) {
                    try {
                        ModuleInterface imported =
                                loader.load(pending.name(), pending.ctx().getStart().getLine());
                        pass.modules.put(pending.ctx(), imported);
                        self.addDependency(imported);
                    } catch (AnalysisException e) {
                        pass.analysis.markImportLoadFailed();
                        pass.recordError(e.getMessage(), pending.ctx());
                    }
                }
            }
            if ((pass.moduleKey == null || !pass.moduleKey.startsWith("std:atoms@"))
                    && !pass.preludeAtomRefs.isEmpty()) {
                for (PendingPreludeAtom ref : pass.preludeAtomRefs) {
                    if (TypeChecks.resolveName(ref.name(), ref.scope()) == null) {
                        try {
                            pass.preludeAtoms = loader.load("std/atoms", ref.line());
                            self.addDependency(pass.preludeAtoms);
                        } catch (AnalysisException e) {
                            pass.analysis.recordError(
                                    DiagnosticHints.spanDiagnostic(
                                            e.getMessage(),
                                            org.babblelang.common.SourceSpan.lineOnly(
                                                    pass.analysis.sourceName(), e.getLine()),
                                            org.babblelang.diagnostics.Severity.ERROR,
                                            pass.analysis.sourceName()));
                        }
                        break;
                    }
                }
            }
        }
        if (!pass.analysis.typeDiagnostics().isEmpty()) {
            pass.analysis.setModuleInterface(self);
            return pass.analysis;
        }
        for (Occurrence occ : pass.occurrences) {
            if ("import".equals(occ.name())
                    && TypeChecks.resolveName("import", occ.scope()) == null) {
                if (occ.ctx().getParent() instanceof BabbleParser.CallContext call
                        && call.nonOrExpr() == occ.ctx()
                        && (pass.modules.containsKey(call) || isStaticJavaPackageImport(call))) {
                    continue;
                }
                self.markDynamicImport();
                break;
            }
        }
        if (pass.preludeAtoms != null) {
            List<ModuleInterface> allImported = new ArrayList<>(pass.modules.values());
            allImported.add(pass.preludeAtoms);
            pass.analysis.setImportedModules(allImported);
        } else {
            pass.analysis.setImportedModules(pass.modules.values());
        }
        TypeChecks checks = new TypeChecks(pass);
        checks.run();
        self.complete(checks);
        pass.analysis.setModuleInterface(self);
        if (!pass.analysis.typeDiagnostics().isEmpty()) {
            return pass.analysis;
        }
        pass.analysis.setResolution(new Resolver(pass).run());
        TypeChecker checker = new TypeChecker(pass);
        checker.run(file);
        pass.summary = checker.summary();
        self.typed(pass.summary);
        // The shapes now carry the declared types of members and statics.
        for (TypeNode type : pass.types) {
            pass.analysis.hierarchy().setShape(type.ctx, type.shape());
            if (session == null) {
                type.detachAst();
            }
        }
        if (pass.analysis.typedTree() != null) {
            var typedLowering = pass.analysis.typedTree().lowering();
            for (var decl : pass.analysis.typedTree().types()) {
                if (decl.typeDescriptor() != null) {
                    typedLowering.setShape(decl.id(), decl.typeDescriptor().shape());
                }
            }
        }
        return pass.analysis;
    }

    ScopeNode current() {
        return scopes.element();
    }

    ScopeNode inScope(ScopeNode.Kind kind, ParserRuleContext owner, TypeNode type, Runnable body) {
        return inScopeWithParent(kind, scopes.peek(), owner, type, body);
    }

    private ScopeNode inScopeWithParent(
            ScopeNode.Kind kind,
            ScopeNode parent,
            ParserRuleContext owner,
            TypeNode type,
            Runnable body) {
        ScopeNode scope = new ScopeNode(kind, parent, owner, type);
        if (kind == ScopeNode.Kind.INIT_BODY || kind == ScopeNode.Kind.INIT_BLOCK) {
            scope.memberOf = type;
        }
        scopeNodes.put(owner, scope);
        scopes.push(scope);
        try {
            body.run();
        } finally {
            scopes.pop();
        }
        boolean[] finals = new boolean[scope.declaredFinals.size()];
        for (int i = 0; i < finals.length; i++) {
            finals[i] = scope.declaredFinals.get(i);
        }
        analysis.setDeclared(owner, scope.declared.toArray(new String[0]), finals);
        return scope;
    }

    void inReturnTarget(ReturnTarget target, Runnable body) {
        ReturnTarget outer = returnTarget;
        int outerLoopDepth = loopDepth;
        boolean outerInFinally = inFinally;
        int outerFinallyLoopFloor = finallyLoopFloor;
        returnTarget = target;
        loopDepth = 0;
        inFinally = false;
        finallyLoopFloor = 0;
        try {
            body.run();
        } finally {
            returnTarget = outer;
            loopDepth = outerLoopDepth;
            inFinally = outerInFinally;
            finallyLoopFloor = outerFinallyLoopFloor;
        }
    }

    private void inLoop(Runnable body) {
        loopDepth++;
        try {
            body.run();
        } finally {
            loopDepth--;
        }
    }

    private static String resolveSourceName(BabbleParser.FileContext file, ModuleLoader loader) {
        if (loader != null && loader.sourceName() != null) {
            return loader.sourceName();
        }
        if (file != null && file.getStart() != null && file.getStart().getInputStream() != null) {
            String streamName = file.getStart().getInputStream().getSourceName();
            if (streamName != null
                    && !org.antlr.v4.runtime.IntStream.UNKNOWN_SOURCE_NAME.equals(streamName)) {
                return streamName;
            }
        }
        return null;
    }

    static AnalysisException error(String message, Token token) {
        return new AnalysisException(message, token.getLine());
    }

    static AnalysisException error(String message, ParserRuleContext ctx) {
        return new AnalysisException(message, ctx.getStart().getLine());
    }

    void recordError(String message, Token token) {
        String src = analysis.sourceName();
        analysis.recordError(
                DiagnosticHints.spanDiagnostic(
                        message,
                        AstSpans.of(src, token),
                        org.babblelang.diagnostics.Severity.ERROR,
                        src));
    }

    void recordError(String message, ParserRuleContext ctx) {
        String src = analysis.sourceName();
        analysis.recordError(
                DiagnosticHints.spanDiagnostic(
                        message,
                        AstSpans.of(src, ctx),
                        org.babblelang.diagnostics.Severity.ERROR,
                        src));
    }

    /** Declares a lexical name in the current scope (or records an unnamed {@code _} discard). */
    void declare(ParserRuleContext name, ParserRuleContext declaration, boolean hoisted) {
        declare(name.getStart(), declaration, hoisted);
    }

    /** Declares a lexical name in the current scope (or records an unnamed {@code _} discard). */
    void declare(Token name, ParserRuleContext declaration, boolean hoisted) {
        ScopeNode scope = current();
        String text = name.getText();
        if ("_".equals(text)) {
            definitionScopes.put(declaration, scope);
            return;
        }
        if (scope.names.containsKey(text)) {
            ParserRuleContext prev = scope.names.get(text);
            String src = analysis.sourceName();
            org.babblelang.diagnostics.Diagnostic.Builder db =
                    org.babblelang.diagnostics.Diagnostic.error(
                            org.babblelang.diagnostics.DiagnosticCode.E0102,
                            "Name already defined: " + text,
                            AstSpans.of(src, name));
            if (prev != null) {
                db.secondary(AstSpans.of(src, prev), "previous definition of '" + text + "' here");
            }
            analysis.recordError(db.build());
            return;
        }
        scope.names.put(text, declaration);
        definitionScopes.put(declaration, scope);
        if (hoisted) {
            scope.declared.add(text);
            scope.declaredFinals.add(!ScopeAnalysis.isVar(declaration));
        }
    }

    TypeNode.Member addMember(
            TypeNode owner,
            boolean isStatic,
            ParserRuleContext name,
            int flags,
            ParserRuleContext declaration,
            BabbleParser.FunctionLiteralContext function) {
        return addMember(
                owner, isStatic, name.getStart(), flags, declaration, function, false, List.of());
    }

    TypeNode.Member addMember(
            TypeNode owner,
            boolean isStatic,
            ParserRuleContext name,
            int flags,
            ParserRuleContext declaration,
            BabbleParser.FunctionLiteralContext function,
            boolean isOverload,
            List<BabbleParser.FunctionLiteralContext> overloadFunctions) {
        return addMember(
                owner,
                isStatic,
                name.getStart(),
                flags,
                declaration,
                function,
                isOverload,
                overloadFunctions);
    }

    TypeNode.Member addMember(
            TypeNode owner,
            boolean isStatic,
            Token name,
            int flags,
            ParserRuleContext declaration,
            BabbleParser.FunctionLiteralContext function) {
        return addMember(owner, isStatic, name, flags, declaration, function, false, List.of());
    }

    TypeNode.Member addMember(
            TypeNode owner,
            boolean isStatic,
            Token name,
            int flags,
            ParserRuleContext declaration,
            BabbleParser.FunctionLiteralContext function,
            boolean isOverload,
            List<BabbleParser.FunctionLiteralContext> overloadFunctions) {
        Map<String, TypeNode.Member> members = isStatic ? owner.statics : owner.members;
        String text = name.getText();
        if ("_".equals(text)) {
            throw error("Member cannot be named '_'", name);
        }
        if (members.containsKey(text)) {
            TypeNode.Member prev = members.get(text);
            String src = analysis.sourceName();
            org.babblelang.diagnostics.Diagnostic.Builder db =
                    org.babblelang.diagnostics.Diagnostic.error(
                            org.babblelang.diagnostics.DiagnosticCode.E0102,
                            "Member already defined: " + text,
                            AstSpans.of(src, name));
            if (prev != null && prev.declaration != null) {
                db.secondary(
                        AstSpans.of(src, prev.declaration),
                        "previous definition of '" + text + "' here");
            }
            analysis.recordError(db.build());
            return prev;
        }
        TypeNode.Member member =
                new TypeNode.Member(
                        text,
                        flags,
                        members.size(),
                        declaration,
                        function,
                        isOverload,
                        overloadFunctions);
        if (isStatic) {
            owner.addStatic(member);
        } else {
            owner.addMember(member);
        }
        membersByDescriptor.put(member.descriptor, member);
        return member;
    }

    /**
     * Returns the enclosing {@code def m = ...} when {@code fn} is its direct RHS or inside its
     * {@code overload (...)}.
     */
    private static BabbleParser.DefExpressionContext owningMemberDef(
            BabbleParser.FunctionLiteralContext fn) {
        ParserRuleContext cur = fn;
        while (ScopeAnalysis.parent(cur) instanceof BabbleParser.OverloadExpressionContext ov) {
            cur = ov;
        }
        return ScopeAnalysis.parent(cur) instanceof BabbleParser.DefExpressionContext def
                        && ScopeAnalysis.isDefValue(def, cur)
                        && def.VAR() == null
                ? def
                : null;
    }

    /**
     * Collects direct function literal operands of an {@code overload (...)}; returns true if every
     * operand is a function literal.
     */
    private static boolean collectOverloadFunctions(
            BabbleParser.OverloadExpressionContext ov,
            List<BabbleParser.FunctionLiteralContext> out) {
        boolean allLiterals = true;
        for (BabbleParser.ExpressionContext rawOp : ov.expression()) {
            ParserRuleContext op = ScopeAnalysis.unwrap(rawOp);
            if (op instanceof BabbleParser.FunctionLiteralContext lit) {
                out.add(lit);
            } else if (op instanceof BabbleParser.OverloadExpressionContext nested) {
                if (!collectOverloadFunctions(nested, out)) {
                    allLiterals = false;
                }
            } else {
                allLiterals = false;
            }
        }
        return allLiterals;
    }

    static String typeName(ParserRuleContext ctx, String anonymous) {
        String name = ScopeAnalysis.definedName(ctx);
        return name != null ? name : anonymous;
    }

    /**
     * {@code lib/vec3.ba#Vec3}, then {@code lib/vec3.ba#Vec3#1} for a second type of that name, in
     * a module.
     */
    private String typeId(String name) {
        if (moduleKey == null) {
            return TypeNode.nextId();
        }
        int seen = typeNames.merge(name, 1, Integer::sum) - 1;
        return moduleKey + "#" + name + (seen > 0 ? "#" + seen : "");
    }

    TypeNode newType(
            ParserRuleContext ctx,
            ClassShape.Kind kind,
            String name,
            BabbleParser.TypeListContext typeList) {
        if (typeList != null) {
            visit(typeList);
        }
        List<BabbleParser.TypeContext> parentTypes = typeList != null ? typeList.type() : List.of();
        TypeNode type = new TypeNode(ctx, typeId(name), kind, name, current(), parentTypes);
        types.add(type);
        typeNodes.put(ctx, type);
        nodesByDescriptor.put(type.descriptor, type);
        return type;
    }

    // ---------------------------------------------------------------- scopes

    @Override
    public Void visitFunctionLiteral(BabbleParser.FunctionLiteralContext ctx) {
        TypeNode memberOf = null;
        boolean staticMethod = false;
        if (owningMemberDef(ctx) != null) {
            ScopeNode scope = current();
            if (scope.kind == ScopeNode.Kind.CLASS_BODY
                    || scope.kind == ScopeNode.Kind.INTERFACE_BODY) {
                memberOf = scope.type;
            } else if (scope.kind == ScopeNode.Kind.STATIC_BODY) {
                memberOf = scope.type;
                staticMethod = true;
            }
        }
        TypeNode owner = memberOf;
        boolean isStatic = staticMethod;
        inReturnTarget(
                ReturnTarget.FUNCTION,
                () -> {
                    inScope(
                            ScopeNode.Kind.FUNCTION,
                            ctx,
                            null,
                            () -> {
                                current().memberOf = owner;
                                current().staticMethod = isStatic;
                                if (ctx.typeParameters() != null) {
                                    visit(ctx.typeParameters());
                                }
                                List<String> parameters = new ArrayList<>();
                                int required = 0;
                                int kwStart = ScopeAnalysis.keywordOnlyStart(ctx.fnParameters());
                                int restIndex = -1;
                                boolean seenOptional = false;
                                List<BabbleParser.FnParamContext> fnParams =
                                        ctx.fnParameters().fnParam();
                                for (int i = 0; i < fnParams.size(); i++) {
                                    BabbleParser.FnParamContext parameter = fnParams.get(i);
                                    String pName = parameter.ident().getText();
                                    if ("_".equals(pName)) {
                                        if (parameter.VAR() != null) {
                                            recordError(
                                                    "Unnamed discard parameter '_' cannot be declared as var",
                                                    parameter.VAR().getSymbol());
                                        }
                                        if (i >= kwStart) {
                                            throw error(
                                                    "Keyword-only parameter cannot be unnamed '_'",
                                                    parameter.ident().getStart());
                                        }
                                    }
                                    declare(parameter.ident().getStart(), parameter, false);
                                    parameters.add(pName);
                                    if (parameter.type() != null) {
                                        visit(parameter.type());
                                    }
                                    if (parameter.rest != null) {
                                        if (restIndex >= 0 || ctx.fnParameters().kwSep != null) {
                                            throw error(
                                                    "More than one variadic parameter: "
                                                            + parameter.ident().getText(),
                                                    parameter.ident().getStart());
                                        }
                                        if (parameter.defaultValue != null) {
                                            throw error(
                                                    "Variadic parameter with a default: "
                                                            + parameter.ident().getText(),
                                                    parameter.ident().getStart());
                                        }
                                        restIndex = i;
                                    } else if (parameter.defaultValue != null) {
                                        if (i < kwStart) {
                                            seenOptional = true;
                                        }
                                        inReturnTarget(
                                                ReturnTarget.DEFAULT,
                                                () -> visit(parameter.defaultValue));
                                    } else {
                                        if (i < kwStart && seenOptional) {
                                            throw error(
                                                    "Required parameter after an optional one: "
                                                            + parameter.ident().getText(),
                                                    parameter.ident().getStart());
                                        }
                                        required++;
                                    }
                                }
                                if (ctx.type() != null) {
                                    visit(ctx.type());
                                }
                                analysis.calls()
                                        .setParameters(
                                                ctx,
                                                parameters.toArray(new String[0]),
                                                required,
                                                kwStart,
                                                restIndex);
                                visitChildren(ctx.functionBlock);
                            });
                });
        return null;
    }

    @Override
    public Void visitTypeParameters(BabbleParser.TypeParametersContext ctx) {
        Set<String> typeParameterNames = new HashSet<>();
        for (org.antlr.v4.runtime.tree.TerminalNode id : ScopeAnalysis.typeParamIds(ctx)) {
            if ("_".equals(id.getText())) {
                recordError("Type parameter cannot be named '_'", id.getSymbol());
            } else if (!typeParameterNames.add(id.getText())) {
                recordError("Name already defined: " + id.getText(), id.getSymbol());
            }
        }
        for (BabbleParser.NamedTypeParamContext tp : ScopeAnalysis.namedTypeParams(ctx)) {
            if (tp.type() != null) {
                visit(tp.type());
            }
        }
        return null;
    }

    @Override
    public Void visitFnTypeParameters(BabbleParser.FnTypeParametersContext ctx) {
        int kwStart = ScopeAnalysis.keywordOnlyStart(ctx);
        int restIndex = -1;
        boolean seenOptional = false;
        List<BabbleParser.FnTypeParamContext> params = ctx.fnTypeParam();
        for (int i = 0; i < params.size(); i++) {
            BabbleParser.FnTypeParamContext parameter = params.get(i);
            String name = parameter.ident() != null ? parameter.ident().getText() : "p" + i;
            Token tok =
                    parameter.ident() != null ? parameter.ident().getStart() : parameter.getStart();
            if (parameter.ident() != null && "_".equals(name) && i >= kwStart) {
                throw error("Keyword-only parameter cannot be unnamed '_'", tok);
            }
            if (parameter.rest != null) {
                if (restIndex >= 0 || ctx.kwSep != null) {
                    throw error("More than one variadic parameter: " + name, tok);
                }
                if (parameter.optional != null) {
                    throw error("Variadic parameter with a default: " + name, tok);
                }
                restIndex = i;
            } else if (parameter.optional != null) {
                if (i < kwStart) {
                    seenOptional = true;
                }
            } else if (i < kwStart && seenOptional) {
                throw error("Required parameter after an optional one: " + name, tok);
            }
            visit(parameter.type());
        }
        return null;
    }

    @Override
    public Void visitClassExpression(BabbleParser.ClassExpressionContext ctx) {
        boolean value = ctx.RECORD() != null;
        TypeNode type =
                newType(
                        ctx,
                        value ? ClassShape.Kind.VALUE_CLASS : ClassShape.Kind.CLASS,
                        typeName(ctx, "class"),
                        ctx.typeList());
        boolean isValue = value;
        ScopeNode outerScope = current();

        List<BabbleParser.DefExpressionContext> memberDefs = new ArrayList<>();
        BabbleParser.InitExpressionContext paramlessInit = null;
        List<BabbleParser.InitExpressionContext> paramInits = new ArrayList<>();
        if (ctx.classBlock != null) {
            for (BabbleParser.ExpressionContext stmt : ctx.classBlock.expression()) {
                if (stmt instanceof BabbleParser.DefExpressionContext def) {
                    memberDefs.add(def);
                } else if (stmt instanceof BabbleParser.InitExpressionContext initCtx) {
                    if (initCtx.fnParameters() == null) {
                        if (paramlessInit != null) {
                            throw error("Duplicate init initializer", initCtx);
                        }
                        paramlessInit = initCtx;
                    } else {
                        paramInits.add(initCtx);
                    }
                } else {
                    throw error(
                            "Executable statements in a "
                                    + (isValue ? "record" : "class")
                                    + " body must be inside an init block",
                            stmt);
                }
            }
        }
        boolean hasHeaderParams =
                ctx.classParameters() != null && !ctx.classParameters().classParam().isEmpty();
        if (!hasHeaderParams && !isValue && paramlessInit != null && !paramInits.isEmpty()) {
            throw error(
                    "Cannot mix parameterless init block with explicit init constructors on an empty class header",
                    paramlessInit);
        }

        final BabbleParser.InitExpressionContext primaryInitBlock = paramlessInit;
        inReturnTarget(
                ReturnTarget.CLASS_BODY,
                () -> {
                    inScope(
                            ScopeNode.Kind.CLASS_BODY,
                            ctx,
                            type,
                            () -> {
                                Set<String> parameterNames = new HashSet<>();
                                if (ctx.classParameters() != null) {
                                    int kwStart =
                                            ScopeAnalysis.keywordOnlyStart(ctx.classParameters());
                                    type.setKeywordOnlyStart(kwStart);
                                    boolean seenOptional = false;
                                    List<BabbleParser.ClassParamContext> classParams =
                                            ctx.classParameters().classParam();
                                    for (int i = 0; i < classParams.size(); i++) {
                                        BabbleParser.ClassParamContext parameter =
                                                classParams.get(i);
                                        Token name = parameter.ident().getStart();
                                        boolean isUnnamed = "_".equals(name.getText());
                                        if (!isUnnamed && !parameterNames.add(name.getText())) {
                                            throw error(
                                                    "Name already defined: " + name.getText(),
                                                    name);
                                        }
                                        boolean isVar = parameter.VAR() != null;
                                        if (isValue && isVar) {
                                            throw error(
                                                    "Value class members cannot be var: "
                                                            + name.getText(),
                                                    parameter.VAR().getSymbol());
                                        }
                                        boolean member =
                                                parameter.DEF() != null || isVar || isValue;
                                        if (isUnnamed && member) {
                                            throw error("Member cannot be named '_'", name);
                                        }
                                        if (isUnnamed && i >= kwStart) {
                                            throw error(
                                                    "Keyword-only parameter cannot be unnamed '_'",
                                                    name);
                                        }
                                        if (parameter.PRIVATE() != null && !member) {
                                            throw error(
                                                    "private only applies to members",
                                                    parameter.PRIVATE().getSymbol());
                                        }
                                        if (isValue && parameter.DEF() != null) {
                                            analysis.warn(
                                                    "def is redundant on a value class parameter: "
                                                            + name.getText(),
                                                    name.getLine());
                                        }
                                        if (parameter.type() != null) {
                                            visit(parameter.type());
                                        }
                                        type.parameters.add(name.getText());
                                        if (member) {
                                            int flags =
                                                    (parameter.PRIVATE() != null
                                                                    ? ClassShape.PRIVATE
                                                                    : 0)
                                                            | (isVar ? ClassShape.MUTABLE : 0);
                                            type.parameterMembers.add(
                                                    addMember(
                                                                    type, false, name, flags,
                                                                    parameter, null)
                                                            .index);
                                        } else {
                                            type.parameterMembers.add(-1);
                                            declare(name, parameter, false);
                                        }
                                        if (parameter.defaultValue != null) {
                                            if (i < kwStart) {
                                                seenOptional = true;
                                            }
                                            visit(parameter.defaultValue);
                                        } else {
                                            if (i < kwStart && seenOptional) {
                                                throw error(
                                                        "Required parameter after an optional one: "
                                                                + name.getText(),
                                                        name);
                                            }
                                            type.setRequiredParameters(
                                                    type.requiredParameters() + 1);
                                        }
                                    }
                                }
                                for (BabbleParser.DefExpressionContext def : memberDefs) {
                                    visit(def);
                                }
                                if (hasHeaderParams || isValue || paramInits.isEmpty()) {
                                    type.addConstructor(
                                            new TypeNode.Constructor(
                                                    0,
                                                    true,
                                                    primaryInitBlock != null
                                                            && primaryInitBlock.PRIVATE() != null,
                                                    type.parameters,
                                                    type.parameterMembers,
                                                    type.requiredParameters(),
                                                    type.keywordOnlyStart() >= 0
                                                            ? type.keywordOnlyStart()
                                                            : type.parameters.size(),
                                                    -1,
                                                    ctx,
                                                    primaryInitBlock,
                                                    ScopeAnalysis.paramsOf(ctx)));
                                }
                                if (primaryInitBlock != null) {
                                    inReturnTarget(
                                            ReturnTarget.INIT_BODY,
                                            () -> {
                                                ScopeNode initScope =
                                                        inScope(
                                                                ScopeNode.Kind.INIT_BLOCK,
                                                                primaryInitBlock.initBlock,
                                                                type,
                                                                () ->
                                                                        visitChildren(
                                                                                primaryInitBlock
                                                                                        .initBlock));
                                                scopeNodes.put(primaryInitBlock, initScope);
                                            });
                                }
                            });
                    for (BabbleParser.InitExpressionContext initCtx : paramInits) {
                        visitParameterizedInit(initCtx, type, outerScope);
                    }
                    if (type.constructors.size() == 1 && !type.constructors.get(0).isPrimary) {
                        TypeNode.Constructor only = type.constructors.get(0);
                        type.parameters.clear();
                        type.parameters.addAll(only.parameters);
                        type.parameterMembers.clear();
                        for (int i = 0; i < only.parameters.size(); i++) {
                            type.parameterMembers.add(-1);
                        }
                        type.setRequiredParameters(only.requiredParameters);
                        type.setKeywordOnlyStart(only.keywordOnlyStart);
                    }
                    if (ctx.staticBlock != null) {
                        inScope(
                                ScopeNode.Kind.STATIC_BODY,
                                ctx.staticBlock,
                                type,
                                () -> visitChildren(ctx.staticBlock));
                    }
                });

        if (!type.uninitializedFields.isEmpty() && !type.hasAnyInit()) {
            String first = type.uninitializedFields.iterator().next();
            throw error(
                    "Field requires an initializer or an init constructor: " + first,
                    type.members.get(first).declaration);
        }

        for (TypeNode.Member member : type.members.values()) {
            if (isValue && (member.name.equals("equals") || member.name.equals("hashCode"))) {
                throw error(member.name + " is generated for value classes", member.declaration);
            }
            if (!isValue && member.name.equals("equals")) {
                analysis.warn(
                        "equals has no effect on ==: use a value class",
                        member.declaration.getStart().getLine());
            }
        }
        return null;
    }

    private void visitParameterizedInit(
            BabbleParser.InitExpressionContext initCtx, TypeNode type, ScopeNode outerScope) {
        inReturnTarget(
                ReturnTarget.INIT_BODY,
                () ->
                        inScopeWithParent(
                                ScopeNode.Kind.INIT_BODY,
                                outerScope,
                                initCtx,
                                type,
                                () -> {
                                    List<String> parameters = new ArrayList<>();
                                    List<Integer> paramMembers = new ArrayList<>();
                                    int required = 0;
                                    int kwStart =
                                            ScopeAnalysis.keywordOnlyStart(initCtx.fnParameters());
                                    int restIndex = -1;
                                    boolean seenOptional = false;
                                    List<BabbleParser.FnParamContext> fnParams =
                                            initCtx.fnParameters().fnParam();
                                    for (int i = 0; i < fnParams.size(); i++) {
                                        BabbleParser.FnParamContext parameter = fnParams.get(i);
                                        String pName = parameter.ident().getText();
                                        if ("_".equals(pName)) {
                                            if (parameter.VAR() != null) {
                                                recordError(
                                                        "Unnamed discard parameter '_' cannot be declared as var",
                                                        parameter.VAR().getSymbol());
                                            }
                                            if (i >= kwStart) {
                                                throw error(
                                                        "Keyword-only parameter cannot be unnamed '_'",
                                                        parameter.ident().getStart());
                                            }
                                        }
                                        if (parameter.type() != null) {
                                            visit(parameter.type());
                                        }
                                        declare(parameter.ident().getStart(), parameter, false);
                                        parameters.add(pName);
                                        paramMembers.add(-1);
                                        if (parameter.rest != null) {
                                            if (restIndex >= 0
                                                    || initCtx.fnParameters().kwSep != null) {
                                                throw error(
                                                        "More than one variadic parameter: "
                                                                + parameter.ident().getText(),
                                                        parameter.ident().getStart());
                                            }
                                            if (parameter.defaultValue != null) {
                                                throw error(
                                                        "Variadic parameter with a default: "
                                                                + parameter.ident().getText(),
                                                        parameter.ident().getStart());
                                            }
                                            restIndex = i;
                                        } else if (parameter.defaultValue != null) {
                                            if (i < kwStart) {
                                                seenOptional = true;
                                            }
                                            inReturnTarget(
                                                    ReturnTarget.DEFAULT,
                                                    () -> visit(parameter.defaultValue));
                                        } else {
                                            if (i < kwStart && seenOptional) {
                                                throw error(
                                                        "Required parameter after an optional one: "
                                                                + parameter.ident().getText(),
                                                        parameter.ident().getStart());
                                            }
                                            required++;
                                        }
                                    }
                                    type.addConstructor(
                                            new TypeNode.Constructor(
                                                    type.constructors.size(),
                                                    false,
                                                    initCtx.PRIVATE() != null,
                                                    parameters,
                                                    paramMembers,
                                                    required,
                                                    kwStart,
                                                    restIndex,
                                                    initCtx,
                                                    initCtx,
                                                    fnParams));
                                    visitChildren(initCtx.initBlock);
                                }));
    }

    @Override
    public Void visitObjectExpression(BabbleParser.ObjectExpressionContext ctx) {
        TypeNode type = newType(ctx, ClassShape.Kind.OBJECT, "object", ctx.typeList());
        List<BabbleParser.DefExpressionContext> memberDefs = new ArrayList<>();
        BabbleParser.InitExpressionContext objInit = null;
        for (BabbleParser.ExpressionContext stmt : ctx.createBlock.expression()) {
            if (stmt instanceof BabbleParser.DefExpressionContext def) {
                memberDefs.add(def);
            } else if (stmt instanceof BabbleParser.InitExpressionContext initCtx) {
                if (initCtx.fnParameters() != null) {
                    throw error(
                            "object literals cannot have parameterized init constructors", initCtx);
                }
                if (initCtx.PRIVATE() != null) {
                    throw error(
                            "private is not allowed on object init", initCtx.PRIVATE().getSymbol());
                }
                if (objInit != null) {
                    throw error("Duplicate init initializer", initCtx);
                }
                objInit = initCtx;
            } else {
                throw error(
                        "Executable statements in an object body must be inside an init block",
                        stmt);
            }
        }
        type.objectInit = objInit;
        final BabbleParser.InitExpressionContext initBlock = objInit;
        inReturnTarget(
                ReturnTarget.CLASS_BODY,
                () ->
                        inScope(
                                ScopeNode.Kind.CLASS_BODY,
                                ctx,
                                type,
                                () -> {
                                    for (BabbleParser.DefExpressionContext def : memberDefs) {
                                        visit(def);
                                    }
                                    if (initBlock != null) {
                                        inReturnTarget(
                                                ReturnTarget.INIT_BODY,
                                                () -> {
                                                    ScopeNode initScope =
                                                            inScope(
                                                                    ScopeNode.Kind.INIT_BLOCK,
                                                                    initBlock.initBlock,
                                                                    type,
                                                                    () ->
                                                                            visitChildren(
                                                                                    initBlock
                                                                                            .initBlock));
                                                    scopeNodes.put(initBlock, initScope);
                                                });
                                    }
                                }));
        if (!type.uninitializedFields.isEmpty() && type.objectInit == null) {
            String first = type.uninitializedFields.iterator().next();
            throw error(
                    "Field requires an initializer or an init constructor: " + first,
                    type.members.get(first).declaration);
        }
        return null;
    }

    @Override
    public Void visitInterfaceExpression(BabbleParser.InterfaceExpressionContext ctx) {
        TypeNode type =
                newType(ctx, ClassShape.Kind.INTERFACE, typeName(ctx, "interface"), ctx.typeList());
        inReturnTarget(
                ReturnTarget.CLASS_BODY,
                () -> {
                    inScope(
                            ScopeNode.Kind.INTERFACE_BODY,
                            ctx,
                            type,
                            () -> {
                                for (BabbleParser.ExpressionContext statement :
                                        ctx.interfaceBlock.expression()) {
                                    if (statement instanceof BabbleParser.InitExpressionContext) {
                                        throw error(
                                                "An interface cannot declare an init constructor",
                                                statement);
                                    }
                                    if (!(statement instanceof BabbleParser.DefExpressionContext)) {
                                        throw error(
                                                "An interface can only declare members", statement);
                                    }
                                    visit(statement);
                                }
                            });
                    if (ctx.staticBlock != null) {
                        inScope(
                                ScopeNode.Kind.STATIC_BODY,
                                ctx.staticBlock,
                                type,
                                () -> visitChildren(ctx.staticBlock));
                    }
                });
        return null;
    }

    @Override
    public Void visitEnumExpression(BabbleParser.EnumExpressionContext ctx) {
        EnumScopes.visitEnumExpression(this, ctx);
        return null;
    }

    @Override
    public Void visitInitExpression(BabbleParser.InitExpressionContext ctx) {
        throw error("init is only allowed in a class, record, or object body", ctx);
    }

    /**
     * Only reached for blocks that open a scope of their own: function, class, object and interface
     * bodies are visited through their owner.
     */
    @Override
    public Void visitBlock(BabbleParser.BlockContext ctx) {
        inScope(ScopeNode.Kind.BLOCK, ctx, null, () -> visitChildren(ctx));
        return null;
    }

    @Override
    public Void visitAxiomExpression(BabbleParser.AxiomExpressionContext ctx) {
        ScopeNode scope = current();
        if (scope.whileTests > 0) {
            throw error("Axiom declaration in a while test", ctx);
        }
        if (ctx.EXPORT() != null && scope.kind != ScopeNode.Kind.FILE) {
            throw error(
                    "export only applies to the top-level definitions of a file",
                    ctx.EXPORT().getSymbol());
        }
        if (AxiomParser.isBabbleNameAxiom(ctx)) {
            scope.babbleAxioms.put(AxiomParser.babbleName(ctx), ctx);
        } else if (AxiomParser.isWasmImportAxiom(ctx)) {
            scope.wasmAxioms
                    .computeIfAbsent(
                            AxiomParser.wasmImportModule(ctx), k -> new java.util.LinkedHashMap<>())
                    .put(AxiomParser.wasmImportName(ctx), ctx);
        }
        axiomExpressions.add(new PendingAxiomExpr(ctx, scope));
        return null;
    }

    // ---------------------------------------------------------------- definitions

    private static boolean isLocalIdentName(BabbleParser.MemberNameContext name) {
        return name.ID() != null
                || (name.effectModifier() != null && name.effectModifier().IO() != null);
    }

    /** {@code export def}: only for the top-level {@code def} names of the file itself. */
    private void export(
            org.antlr.v4.runtime.tree.TerminalNode export,
            ParserRuleContext nameCtx,
            BabbleParser.DefExpressionContext ctx) {
        Token name = nameCtx.getStart();
        if (export == null) {
            return;
        }
        if (current().kind != ScopeNode.Kind.FILE) {
            recordError(
                    "export only applies to the top-level definitions of a file: " + name.getText(),
                    export.getSymbol());
            return;
        }
        if (ctx != null && ctx.VAR() != null) {
            recordError("Cannot export a var: " + name.getText(), ctx.VAR().getSymbol());
            return;
        }
        if ("_".equals(name.getText())) {
            recordError("Cannot export unnamed discard binding '_'", export.getSymbol());
            return;
        }
        analysis.addExport(name.getText());
    }

    @Override
    public Void visitDefExpression(BabbleParser.DefExpressionContext ctx) {
        ScopeNode scope = current();
        if (scope.whileTests > 0) {
            recordError("Definition in a while test: " + ctx.name.getText(), ctx.name);
        }
        boolean isVar = ctx.VAR() != null;
        export(ctx.EXPORT(), ctx.name, ctx);
        boolean isPrivate = ctx.PRIVATE() != null;
        if (isVar && ctx.typeParameters() != null) {
            recordError(
                    "Type parameters only apply to def: " + ctx.name.getText(),
                    ctx.typeParameters());
        }
        if (isVar && ctx.value instanceof BabbleParser.TypeAliasExpressionContext) {
            recordError(
                    "Type alias must be declared with def: " + ctx.name.getText(),
                    ctx.VAR().getSymbol());
        }
        ParserRuleContext unwrappedValue = ScopeAnalysis.unwrap(ctx.value);
        BabbleParser.FunctionLiteralContext function =
                unwrappedValue instanceof BabbleParser.FunctionLiteralContext literal
                        ? literal
                        : null;
        BabbleParser.OverloadExpressionContext overload =
                unwrappedValue instanceof BabbleParser.OverloadExpressionContext ov ? ov : null;
        List<BabbleParser.FunctionLiteralContext> overloadFns = List.of();
        boolean allOverloadLiterals = false;
        if (overload != null) {
            List<BabbleParser.FunctionLiteralContext> collected = new ArrayList<>();
            allOverloadLiterals = collectOverloadFunctions(overload, collected);
            overloadFns = collected;
        }
        // BIP034-D5: `var f = fn ...` in a class/object/static body is a mutable field, not a
        // method.
        boolean isMethod = !isVar && (function != null || overload != null);
        int flags =
                (isMethod ? ClassShape.METHOD : 0)
                        | (isPrivate ? ClassShape.PRIVATE : 0)
                        | (isVar ? ClassShape.MUTABLE : 0);
        BabbleParser.FunctionLiteralContext memberFn = isMethod ? function : null;
        boolean memberOverload = isMethod && overload != null;
        boolean exactMemberOverload = memberOverload && ctx.type() == null;
        List<BabbleParser.FunctionLiteralContext> memberOverloadFns =
                isMethod ? overloadFns : List.of();

        if (ctx.typeParameters() != null) {
            visit(ctx.typeParameters());
            if (unwrappedValue instanceof BabbleParser.EnumExpressionContext) {
                recordError(
                        "Enum declarations cannot have type parameters: " + ctx.name.getText(),
                        ctx.typeParameters());
            }
            if (function != null && function.typeParameters() != null) {
                recordError(
                        "Type parameters declared twice: " + ctx.name.getText(),
                        function.typeParameters());
            }
            if (scope.kind != ScopeNode.Kind.INTERFACE_BODY
                    && !(unwrappedValue instanceof BabbleParser.FunctionLiteralContext
                            || unwrappedValue instanceof BabbleParser.ClassExpressionContext
                            || unwrappedValue instanceof BabbleParser.InterfaceExpressionContext
                            || unwrappedValue instanceof BabbleParser.TypeAliasExpressionContext)) {
                recordError(
                        "Type parameters only apply to functions, classes, interfaces, and type aliases: "
                                + ctx.name.getText(),
                        ctx.typeParameters());
            }
        }

        switch (scope.kind) {
            case CLASS_BODY -> {
                if (isVar && scope.type.kind == ClassShape.Kind.VALUE_CLASS) {
                    throw error(
                            "Value class members cannot be var: " + ctx.name.getText(),
                            ctx.VAR().getSymbol());
                }
                if (ctx.value == null) {
                    if (ctx.type() == null) {
                        throw error(
                                "Uninitialized field requires a type annotation: "
                                        + ctx.name.getText(),
                                ctx.name);
                    }
                    scope.type.uninitializedFields.add(ctx.name.getText());
                }
                TypeNode.Member member =
                        addMember(
                                scope.type,
                                false,
                                ctx.name,
                                flags,
                                ctx,
                                memberFn,
                                memberOverload,
                                memberOverloadFns);
                member.descriptor.exactOverload = exactMemberOverload;
                analysis.lowering()
                        .setDefTarget(
                                ctx,
                                new LoweringTargets.DefTarget(
                                        LoweringTargets.DefKind.MEMBER, member.index));
            }
            case STATIC_BODY -> {
                if (isVar && !isPrivate) {
                    throw error(
                            "Public static members cannot be var: " + ctx.name.getText(),
                            ctx.VAR().getSymbol());
                }
                if (ctx.value == null) {
                    throw error(
                            "Declaration requires an initializer: " + ctx.name.getText(), ctx.name);
                }
                TypeNode.Member member =
                        addMember(
                                scope.type,
                                true,
                                ctx.name,
                                flags,
                                ctx,
                                memberFn,
                                memberOverload,
                                memberOverloadFns);
                member.descriptor.exactOverload = exactMemberOverload;
                analysis.lowering()
                        .setDefTarget(
                                ctx,
                                new LoweringTargets.DefTarget(
                                        LoweringTargets.DefKind.STATIC, member.index));
            }
            case INTERFACE_BODY -> {
                if (isVar) {
                    throw error(
                            "Interface members cannot be var: " + ctx.name.getText(),
                            ctx.VAR().getSymbol());
                }
                if (isPrivate) {
                    throw error(
                            "Interface members cannot be private: " + ctx.name.getText(),
                            ctx.PRIVATE().getSymbol());
                }
                if (ctx.value != null
                        && function == null
                        && !(overload != null && allOverloadLiterals)) {
                    throw error(
                            "An interface default must be a function literal: "
                                    + ctx.name.getText(),
                            ctx.name);
                }
                TypeNode.Member member =
                        addMember(
                                scope.type,
                                false,
                                ctx.name,
                                flags,
                                ctx,
                                memberFn,
                                memberOverload,
                                memberOverloadFns);
                member.descriptor.exactOverload = exactMemberOverload;
                analysis.lowering()
                        .setDefTarget(
                                ctx,
                                new LoweringTargets.DefTarget(
                                        (function != null || overload != null)
                                                ? LoweringTargets.DefKind.DEFAULT
                                                : LoweringTargets.DefKind.REQUIRED,
                                        member.index));
            }
            default -> {
                if (isPrivate) {
                    throw error("private only applies to members", ctx.PRIVATE().getSymbol());
                }
                if (ctx.value == null) {
                    throw error(
                            "Declaration requires an initializer: " + ctx.name.getText(), ctx.name);
                }
                if (!(ctx.EXPORT() != null && scope.kind == ScopeNode.Kind.FILE)
                        && !isLocalIdentName(ctx.name)) {
                    recordError(
                            "Keyword '"
                                    + ctx.name.getText()
                                    + "' cannot be used as a local variable name",
                            ctx.name);
                }
                if ("_".equals(ctx.name.getText())) {
                    if (isVar) {
                        recordError(
                                "Unnamed discard binding '_' cannot be declared as var: use 'def _ = ...'",
                                ctx.VAR().getSymbol());
                    }
                    if (ctx.typeParameters() != null) {
                        recordError(
                                "Unnamed discard binding '_' cannot declare type parameters",
                                ctx.typeParameters());
                    }
                    if (unwrappedValue instanceof BabbleParser.TypeAliasExpressionContext) {
                        recordError("Type alias cannot be named '_'", ctx.name);
                    }
                }
                declare(ctx.name, ctx, true);
            }
        }
        if (ctx.type() != null) {
            visit(ctx.type());
        }
        if (ctx.value != null) {
            visit(ctx.value);
        }
        return null;
    }

    @Override
    public Void visitDefDestructureExpression(BabbleParser.DefDestructureExpressionContext ctx) {
        PatternScopes.visitDefDestructureExpression(this, ctx);
        return null;
    }

    @Override
    public Void visitWhileExpression(BabbleParser.WhileExpressionContext ctx) {
        ScopeNode scope = current();
        scope.whileTests++;
        try {
            visit(ctx.test);
        } finally {
            scope.whileTests--;
        }
        inLoop(() -> visit(ctx.whileBlock));
        return null;
    }

    @Override
    public Void visitForExpression(BabbleParser.ForExpressionContext ctx) {
        if (ctx.type() != null) {
            visit(ctx.type());
        }
        visit(ctx.iterable);
        inLoop(() ->
                inScope(
                        ScopeNode.Kind.BLOCK,
                        ctx.forBlock,
                        null,
                        () -> {
                            declare(ctx.name, ctx, false);
                            visitChildren(ctx.forBlock);
                        }));
        return null;
    }

    @Override
    public Void visitParallelExpression(BabbleParser.ParallelExpressionContext ctx) {
        List<BabbleParser.DefExpressionContext> branchDefs = new ArrayList<>();
        Set<String> seenNames = new HashSet<>();
        int savedLoopDepth = loopDepth;
        boolean savedInFinally = inFinally;
        int savedFinallyLoopFloor = finallyLoopFloor;
        ReturnTarget savedReturnTarget = returnTarget;
        try {
            for (BabbleParser.ExpressionContext stmt : ctx.parallelBlock.expression()) {
                loopDepth = 0;
                inFinally = false;
                finallyLoopFloor = 0;
                returnTarget = ReturnTarget.PARALLEL;
                if (stmt instanceof BabbleParser.DefExpressionContext def) {
                    if (def.VAR() != null) {
                        throw error(
                                "var is not allowed as a parallel branch binding: use def",
                                def.VAR().getSymbol());
                    }
                    if (def.EXPORT() != null) {
                        throw error(
                                "export is not allowed inside parallel", def.EXPORT().getSymbol());
                    }
                    if (def.PRIVATE() != null) {
                        throw error(
                                "private is not allowed inside parallel",
                                def.PRIVATE().getSymbol());
                    }
                    if (def.typeParameters() != null) {
                        throw error(
                                "Type parameters are not allowed on a parallel branch binding",
                                def.typeParameters());
                    }
                    if (def.value == null) {
                        throw error(
                                "Declaration requires an initializer: " + def.name.getText(),
                                def.name);
                    }
                    if (!isLocalIdentName(def.name)) {
                        throw error(
                                "Keyword '"
                                        + def.name.getText()
                                        + "' cannot be used as a local variable name",
                                def.name);
                    }
                    if ("_".equals(def.name.getText())) {
                        throw error(
                                "Unnamed parallel branch should omit 'def _ =': write the branch expression directly",
                                def.name);
                    }
                    if (!seenNames.add(def.name.getText())) {
                        throw error(
                                "Duplicate parallel branch name: " + def.name.getText(), def.name);
                    }
                    branchDefs.add(def);
                    inScope(
                            ScopeNode.Kind.BLOCK,
                            def.value,
                            null,
                            () -> {
                                if (def.type() != null) {
                                    visit(def.type());
                                }
                                visit(def.value);
                            });
                } else {
                    inScope(ScopeNode.Kind.BLOCK, stmt, null, () -> visit(stmt));
                }
            }
        } finally {
            loopDepth = savedLoopDepth;
            inFinally = savedInFinally;
            finallyLoopFloor = savedFinallyLoopFloor;
            returnTarget = savedReturnTarget;
        }
        if (ctx.joinBlock != null) {
            inScope(
                    ScopeNode.Kind.BLOCK,
                    ctx.joinBlock,
                    null,
                    () -> {
                        for (BabbleParser.DefExpressionContext def : branchDefs) {
                            declare(def.name, def, true);
                        }
                        visitChildren(ctx.joinBlock);
                    });
        } else if (!branchDefs.isEmpty()) {
            inScope(
                    ScopeNode.Kind.BLOCK,
                    ctx.parallelBlock,
                    null,
                    () -> {
                        for (BabbleParser.DefExpressionContext def : branchDefs) {
                            declare(def.name, def, true);
                        }
                    });
        }
        return null;
    }

    @Override
    public Void visitTryExpression(BabbleParser.TryExpressionContext ctx) {
        visit(ctx.tryBlock);
        for (BabbleParser.CatchClauseContext clause : ctx.catchClause()) {
            if (clause.type() != null) {
                visit(clause.type());
            }
            inScope(
                    ScopeNode.Kind.BLOCK,
                    clause.catchBlock,
                    null,
                    () -> {
                        if (clause.name != null) {
                            declare(clause.name, clause, false);
                        }
                        visitChildren(clause.catchBlock);
                    });
        }
        if (ctx.finallyBlock != null) {
            boolean outerInFinally = inFinally;
            int outerFinallyLoopFloor = finallyLoopFloor;
            inFinally = true;
            finallyLoopFloor = loopDepth;
            try {
                visit(ctx.finallyBlock);
            } finally {
                inFinally = outerInFinally;
                finallyLoopFloor = outerFinallyLoopFloor;
            }
        }
        return null;
    }

    @Override
    public Void visitMatchExpression(BabbleParser.MatchExpressionContext ctx) {
        PatternScopes.visitMatchExpression(this, ctx);
        return null;
    }

    static boolean isWildcardExpr(ParserRuleContext expr) {
        return PatternScopes.isWildcardExpr(expr);
    }

    @Override
    public Void visitReturnExpression(BabbleParser.ReturnExpressionContext ctx) {
        switch (returnTarget) {
            case NONE -> recordError("return outside of a function", ctx);
            case DEFAULT -> recordError("return in a parameter default", ctx);
            case CLASS_BODY -> recordError("return in a class body", ctx);
            case INIT_BODY -> recordError("return in an init constructor", ctx);
            case PARALLEL -> recordError("Cannot return out of a parallel branch", ctx);
            case FUNCTION -> {
                if (inFinally) {
                    recordError("Cannot return from a finally block", ctx);
                }
                if (ctx.expression() != null) {
                    visit(ctx.expression());
                }
            }
        }
        return null;
    }

    @Override
    public Void visitBreakExpression(BabbleParser.BreakExpressionContext ctx) {
        if (loopDepth == 0) {
            recordError("break outside of a loop", ctx);
        } else if (inFinally && loopDepth <= finallyLoopFloor) {
            recordError("Cannot break out of a finally block", ctx);
        }
        if (ctx.expression() != null) {
            visit(ctx.expression());
        }
        return null;
    }

    @Override
    public Void visitContinueExpression(BabbleParser.ContinueExpressionContext ctx) {
        if (loopDepth == 0) {
            recordError("continue outside of a loop", ctx);
        } else if (inFinally && loopDepth <= finallyLoopFloor) {
            recordError("Cannot continue out of a finally block", ctx);
        }
        return null;
    }

    // ---------------------------------------------------------------- this, super, members

    /**
     * The scope that gives {@code this} its meaning: a class, object, init, interface or static
     * body.
     */
    static ScopeNode thisScope(ScopeNode scope) {
        for (ScopeNode s = scope; s != null; s = s.parent) {
            if (s.kind == ScopeNode.Kind.CLASS_BODY
                    || s.kind == ScopeNode.Kind.INIT_BLOCK
                    || s.kind == ScopeNode.Kind.INIT_BODY
                    || s.kind == ScopeNode.Kind.INTERFACE_BODY
                    || s.kind == ScopeNode.Kind.STATIC_BODY) {
                return s;
            }
        }
        return null;
    }

    /**
     * The directly enclosing {@code init} scope ({@code INIT_BLOCK} or {@code INIT_BODY}), stopping
     * at any intervening {@code FUNCTION} literal, or {@code null}.
     */
    static ScopeNode directInitScope(ScopeNode scope) {
        for (ScopeNode s = scope; s != null; s = s.parent) {
            if (s.kind == ScopeNode.Kind.INIT_BLOCK || s.kind == ScopeNode.Kind.INIT_BODY) {
                return s;
            }
            if (s.kind == ScopeNode.Kind.FUNCTION
                    || s.kind == ScopeNode.Kind.CLASS_BODY
                    || s.kind == ScopeNode.Kind.STATIC_BODY
                    || s.kind == ScopeNode.Kind.INTERFACE_BODY
                    || s.kind == ScopeNode.Kind.FILE) {
                return null;
            }
        }
        return null;
    }

    static boolean isInDirectInit(ScopeNode scope) {
        return directInitScope(scope) != null;
    }

    @Override
    public Void visitRecurse(BabbleParser.RecurseContext ctx) {
        if (returnTarget == ReturnTarget.INIT_BODY) {
            recordError("recurse cannot be used in an init constructor", ctx);
            return null;
        }
        if (returnTarget == ReturnTarget.PARALLEL) {
            ScopeNode s = current();
            while (s != null && s.kind != ScopeNode.Kind.FUNCTION) {
                if (s.kind == ScopeNode.Kind.INIT_BODY || s.kind == ScopeNode.Kind.INIT_BLOCK) {
                    throw error("recurse cannot be used in an init constructor", ctx);
                }
                if (s.kind == ScopeNode.Kind.CLASS_BODY
                        || s.kind == ScopeNode.Kind.INTERFACE_BODY) {
                    throw error("recurse outside of a function", ctx);
                }
                s = s.parent;
            }
            if (s == null) {
                throw error("recurse outside of a function", ctx);
            }
            occurrences.add(new Occurrence(ctx, "$recurse", current()));
            return null;
        }
        if (returnTarget != ReturnTarget.FUNCTION) {
            recordError("recurse outside of a function", ctx);
            return null;
        }
        occurrences.add(new Occurrence(ctx, "$recurse", current()));
        return null;
    }

    @Override
    public Void visitThisExpression(BabbleParser.ThisExpressionContext ctx) {
        occurrences.add(new Occurrence(ctx, "this", current()));
        if (thisScope(current()) == null) {
            recordError("this outside of a class", ctx);
            return null;
        }
        // A value class under construction must not let "this" escape: outside of its
        // methods, it may only read fields, initialize derived fields in init, or delegate via
        // `this(...)` in a secondary init (checked in detail by FieldInitAnalysis). A closure
        // inside an inline initializer or `init` block (`s.memberOf == null`) captures `this` and
        // can create cyclic records (BIP032 round 20), so keep walking past non-method functions.
        boolean crossedClosure = false;
        for (ScopeNode s = current(); s != null; s = s.parent) {
            if (s.kind == ScopeNode.Kind.FUNCTION) {
                if (s.memberOf != null) {
                    break;
                }
                crossedClosure = true;
                continue;
            }
            if (s.kind == ScopeNode.Kind.INIT_BLOCK || s.kind == ScopeNode.Kind.INIT_BODY) {
                if (s.type.kind == ClassShape.Kind.VALUE_CLASS
                        && (crossedClosure
                                || (!isFieldRead(ctx)
                                        && !isFieldAssignTarget(ctx)
                                        && !(s.kind == ScopeNode.Kind.INIT_BODY
                                                && isDelegatingThisCall(ctx))))) {
                    throw error("this cannot escape a value class under construction", ctx);
                }
                break;
            }
            if (s.kind == ScopeNode.Kind.CLASS_BODY) {
                if (s.type.kind == ClassShape.Kind.VALUE_CLASS
                        && (crossedClosure || !isFieldRead(ctx))) {
                    throw error("this cannot escape a value class under construction", ctx);
                }
                break;
            }
            if (s.kind == ScopeNode.Kind.STATIC_BODY || s.kind == ScopeNode.Kind.INTERFACE_BODY) {
                break;
            }
        }
        return null;
    }

    private static boolean isFieldAssignTarget(BabbleParser.ThisExpressionContext ctx) {
        return ctx.getParent() instanceof BabbleParser.SelectorContext selector
                && selector.nonOrExpr() == ctx
                && selector.safe == null
                && ScopeAnalysis.parent(selector)
                        instanceof BabbleParser.AssignExpressionContext assign
                && ScopeAnalysis.unwrap(assign.lhs) == selector;
    }

    static boolean isDelegatingThisCall(BabbleParser.ThisExpressionContext ctx) {
        return ctx.getParent() instanceof BabbleParser.CallContext call && call.nonOrExpr() == ctx;
    }

    /** {@code this.x}, not called: or the target of an assignment, reported as read-only later. */
    private static boolean isFieldRead(BabbleParser.ThisExpressionContext ctx) {
        return ctx.getParent() instanceof BabbleParser.SelectorContext selector
                && selector.nonOrExpr() == ctx
                && !(selector.getParent() instanceof BabbleParser.CallContext call
                        && call.nonOrExpr() == selector);
    }

    @Override
    public Void visitSuperExpression(BabbleParser.SuperExpressionContext ctx) {
        if (!(ctx.getParent() instanceof BabbleParser.SelectorContext selector
                && selector.nonOrExpr() == ctx
                && selector.safe == null
                && selector.getParent() instanceof BabbleParser.CallContext call
                && call.nonOrExpr() == selector)) {
            recordError("super must be called directly", ctx);
            return null;
        }
        // The outermost function literal before the type body must be one of its methods.
        ScopeNode function = null;
        TypeNode owner = null;
        for (ScopeNode s = current(); s != null; s = s.parent) {
            if (s.kind == ScopeNode.Kind.FUNCTION) {
                function = s;
            } else if (s.kind == ScopeNode.Kind.CLASS_BODY
                    || s.kind == ScopeNode.Kind.INTERFACE_BODY) {
                if (function != null
                        && function.parent == s
                        && function.memberOf == s.type
                        && !function.staticMethod) {
                    owner = s.type;
                }
                break;
            } else if (s.kind == ScopeNode.Kind.STATIC_BODY) {
                break;
            }
        }
        if (owner == null) {
            recordError("super outside of a method", ctx);
            return null;
        }
        supers.add(new PendingSuper(ctx, owner, current(), ScopeAnalysis.selectorName(selector)));
        return null;
    }

    @Override
    public Void visitCall(BabbleParser.CallContext ctx) {
        String name = staticImport(ctx);
        if (name != null) {
            imports.add(new PendingImport(ctx, name, current()));
        }
        return visitChildren(ctx);
    }

    String moduleKey() {
        return moduleKey;
    }

    /**
     * The file a call imports statically: {@code import("….ba")} with a string literal, or null.
     */
    static String staticImport(BabbleParser.CallContext call) {
        if (call.nonOrExpr() instanceof BabbleParser.SelectorContext callee
                && callee.nonOrExpr() == null
                && callee.ident().getText().equals("import")
                && call.callParameters().callParameter().size() == 1
                && ScopeAnalysis.callParamName(call.callParameters().callParameter(0)) == null
                && ScopeAnalysis.unwrap(call.callParameters().callParameter(0).expression())
                        instanceof BabbleParser.StringContext string) {
            String name = org.babblelang.parser.StringLiterals.decode(string);
            return org.babblelang.runtime.jvm.Module.isBabbleModulePath(name) ? name : null;
        }
        return null;
    }

    private static boolean isStaticJavaPackageImport(BabbleParser.CallContext call) {
        if (call.nonOrExpr() instanceof BabbleParser.SelectorContext callee
                && callee.nonOrExpr() == null
                && callee.ident().getText().equals("import")
                && call.callParameters().callParameter().size() == 1
                && ScopeAnalysis.callParamName(call.callParameters().callParameter(0)) == null
                && ScopeAnalysis.unwrap(call.callParameters().callParameter(0).expression())
                        instanceof BabbleParser.StringContext string) {
            String name = org.babblelang.parser.StringLiterals.decode(string);
            return !org.babblelang.runtime.jvm.Module.isBabbleModulePath(name);
        }
        return false;
    }

    @Override
    public Void visitSimpleType(BabbleParser.SimpleTypeContext ctx) {
        if (!ScopeAnalysis.isCoreTypeKeyword(ctx)) {
            List<String> path = ScopeAnalysis.simpleTypePath(ctx);
            if (path.size() == 1 && isPreludeAtomType(path.get(0)) && !scopes.isEmpty()) {
                preludeAtomRefs.add(
                        new PendingPreludeAtom(path.get(0), current(), ctx.getStart().getLine()));
            }
        }
        return super.visitSimpleType(ctx);
    }

    @Override
    public Void visitSelector(BabbleParser.SelectorContext ctx) {
        ParserRuleContext receiver = ctx.nonOrExpr();
        if (receiver == null) {
            occurrences.add(new Occurrence(ctx, ctx.ident().getText(), current()));
        }
        if (receiver != null && !(receiver instanceof BabbleParser.SuperExpressionContext)) {
            accesses.add(
                    new PendingAccess(
                            ctx, receiver, ScopeAnalysis.selectorName(ctx), false, current()));
        }
        return visitChildren(ctx);
    }

    @Override
    public Void visitAssignExpression(BabbleParser.AssignExpressionContext ctx) {
        if (!ScopeAnalysis.isValidAssignTarget(ctx)) {
            recordError("Cannot assign to expression", ctx.lhs);
            visit(ctx.lhs);
            visit(ctx.value);
            return null;
        }
        ScopeAnalysis.IndexedAssignTarget idxTarget = ScopeAnalysis.assignIndexTarget(ctx);
        if (idxTarget != null) {
            visit(idxTarget.receiver());
            visit(idxTarget.index());
            visit(ctx.value);
            return null;
        }
        ParserRuleContext receiver = ScopeAnalysis.assignReceiver(ctx);
        String name = ScopeAnalysis.assignName(ctx);
        if (receiver == null) {
            assignments.add(new PendingAssignment(ctx, name, current()));
            occurrences.add(new Occurrence(ctx, name, current()));
        } else {
            accesses.add(new PendingAccess(ctx, receiver, name, true, current()));
            visit(receiver);
        }
        visit(ctx.value);
        return null;
    }

    @Override
    public Void visitAsExpression(BabbleParser.AsExpressionContext ctx) {
        visit(ctx.left);
        if (ctx.type() != null) {
            visit(ctx.type());
        }
        return null;
    }
}
