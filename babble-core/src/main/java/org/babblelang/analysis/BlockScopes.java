package org.babblelang.analysis;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.interop.HostEffects;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.OpenCollectionSpec;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstFile;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstType;
import org.babblelang.ast.AstWalk;
import org.babblelang.common.ClassShape;
import org.babblelang.common.SourceSpan;
import org.babblelang.parser.TokenKind;

/**
 * The analysis run on every file before either mode executes it. This first pass walks the scopes
 * over the pure-Java AST ({@code BIP015-I4}); {@link TypeChecks} then resolves what needs the whole
 * file.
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
 * the body), class and object bodies, interface bodies, static blocks, and every other block: a
 * block expression, an {@code if} branch or a {@code while} body. The top-level {@code def}s of a
 * class, object, interface or static body declare members, which bind no unqualified name.
 */
public final class BlockScopes {
    enum ReturnTarget {
        NONE,
        FUNCTION,
        DEFAULT,
        CLASS_BODY,
        INIT_BODY,
        PARALLEL
    }

    record PendingSuper(AstExpr.Super ctx, TypeNode owner, ScopeNode scope, String member) {}

    record PendingAccess(
            AstNode ctx, AstExpr receiver, String member, boolean assignment, ScopeNode scope) {}

    record PendingAssignment(AstExpr.Assign ctx, String name, ScopeNode scope) {}

    /** {@code import("file.ba")}: a static import (BIP005 §4.2). */
    record PendingImport(AstExpr.Call ctx, String name, ScopeNode scope) {}

    /**
     * A use of a lexical name: a plain name, an unqualified assignment, {@code this} or {@code
     * recurse}.
     */
    record Occurrence(AstNode ctx, String name, ScopeNode scope) {}

    record PendingAxiomExpr(AstExpr.Axiom ctx, ScopeNode scope) {}

    final ScopeAnalysis analysis = new ScopeAnalysis();
    org.babblelang.analysis.typed.LoweringSink loweringSink =
            org.babblelang.analysis.typed.LoweringSink.NOOP;
    final List<TypeNode> types = new ArrayList<>();
    final Map<AstExpr.Def, EnumScopes.EnumConstBinding> enumConstantDefs = new IdentityHashMap<>();

    final List<PendingSuper> supers = new ArrayList<>();
    final List<PendingAccess> accesses = new ArrayList<>();
    final List<PendingAssignment> assignments = new ArrayList<>();
    final Map<AstNode, ScopeNode> definitionScopes = new IdentityHashMap<>();
    final List<AstNode> definitionOrder = new ArrayList<>();
    final Map<AstNode, TypeNode> typeNodes = new IdentityHashMap<>();
    final Map<TypeDescriptor, TypeNode> nodesByDescriptor = new IdentityHashMap<>();
    final Map<TypeDescriptor.Member, TypeNode.Member> membersByDescriptor = new IdentityHashMap<>();

    TypeNode typeNode(TypeDescriptor descriptor) {
        return descriptor != null ? nodesByDescriptor.get(descriptor) : null;
    }

    TypeNode.Member memberNode(TypeDescriptor.Member descriptor) {
        return descriptor != null ? membersByDescriptor.get(descriptor) : null;
    }

    final Map<AstNode, ScopeNode> scopeNodes = new IdentityHashMap<>();
    final List<ScopeNode> orderedScopes = new ArrayList<>();
    final List<Occurrence> occurrences = new ArrayList<>();
    final List<Occurrence> dimPathOccurrences = new ArrayList<>();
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

    private record PendingOpenCollection(String name, ScopeNode scope, int line) {}

    /** The interfaces of the files imported statically, by import call. */
    final Map<AstExpr.Call, ModuleInterface> modules = new IdentityHashMap<>();

    /** Lazily loaded {@code std/atoms} module when a prelude atom type is referenced unshadowed. */
    ModuleInterface preludeAtoms;

    /**
     * Lazily loaded {@code std/internal/open_collections} module when an open collection interface
     * appears unshadowed in {@code implements}, {@code extends}, or {@code super(...)} ({@code
     * BIP106-D2}).
     */
    ModuleInterface openCollections;

    private final List<PendingPreludeAtom> preludeAtomRefs = new ArrayList<>();
    private final List<PendingOpenCollection> openCollectionRefs = new ArrayList<>();

    /** The interactive session the file is an input of, or null. */
    final AnalysisSession session;

    final HostEffects hostEffects;
    final Map<AstExpr.Super, TypeChecks.Provider> superProviders = new IdentityHashMap<>();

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
    String moduleKey;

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
            openCollections = session.openCollections;
            if (session.scope != null) {
                scopes.push(session.scope);
            }
        }
    }

    public static ScopeAnalysis analyze(AstFile file) {
        return analyze(file, null);
    }

    /**
     * @param session the interactive session the file is an input of, whose earlier inputs it sees
     *     the definitions of, or null. The session only changes when the result is {@link
     *     AnalysisSession#commit committed}.
     */
    public static ScopeAnalysis analyze(AstFile file, AnalysisSession session) {
        return analyze(file, session, null);
    }

    /**
     * @param loader what loads the files the file imports statically, or null to leave every import
     *     to runtime
     */
    public static ScopeAnalysis analyze(
            AstFile file, AnalysisSession session, ModuleLoader loader) {
        return analyze(file, session, loader, HostEffects.DEFAULT);
    }

    public static ScopeAnalysis analyze(
            AstFile file, AnalysisSession session, ModuleLoader loader, HostEffects hostEffects) {
        return analyze(file, session, loader, hostEffects, null);
    }

    public static ScopeAnalysis analyze(
            AstFile file,
            AnalysisSession session,
            ModuleLoader loader,
            HostEffects hostEffects,
            org.babblelang.analysis.typed.LoweringSink loweringSink) {
        BlockScopes pass = new BlockScopes(session, hostEffects);
        pass.analysis.initParents(file);
        pass.loweringSink =
                loweringSink != null ? loweringSink : new AstScopeLoweringSink(pass.analysis);
        pass.moduleKey = loader != null ? loader.moduleKey() : null;
        pass.analysis.setSourceName(resolveSourceName(file, loader));
        pass.analysis.setPass(pass);
        if (session != null) {
            pass.analysis.setSession(session);
        }
        pass.fileScope =
                pass.inScope(
                        ScopeNode.Kind.FILE,
                        file,
                        null,
                        () -> {
                            for (AstExpr expr : file.expressions()) {
                                pass.visitExpr(expr);
                            }
                        });
        // The exported names are known: a file importing this one back, in a cycle, sees them.
        ModuleInterface self = new ModuleInterface(pass);
        if (loader != null) {
            loader.started(self);
            for (PendingImport pending : pass.imports) {
                // A script that defines its own import calls it, not the implicit one.
                if (TypeChecks.resolveName("import", pending.scope()) == null) {
                    try {
                        ModuleInterface imported =
                                loader.load(pending.name(), pending.ctx().line());
                        pass.modules.put(pending.ctx(), imported);
                        self.addDependency(imported);
                    } catch (AnalysisException e) {
                        pass.analysis.markImportLoadFailed();
                        if (e.isAlreadyReported()) {
                            pass.analysis.markImportDiagnosticsAlreadyReported();
                        }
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
                                            SourceSpan.lineOnly(
                                                    pass.analysis.sourceName(), e.getLine()),
                                            org.babblelang.diagnostics.Severity.ERROR,
                                            pass.analysis.sourceName()));
                        }
                        break;
                    }
                }
            }
            if ((pass.moduleKey == null
                            || !pass.moduleKey.startsWith("std:internal/open_collections@"))
                    && !pass.openCollectionRefs.isEmpty()) {
                for (PendingOpenCollection ref : pass.openCollectionRefs) {
                    if (TypeChecks.resolveName(ref.name(), ref.scope()) == null) {
                        try {
                            pass.openCollections =
                                    loader.load(OpenCollectionSpec.MODULE_PATH, ref.line());
                            self.addDependency(pass.openCollections);
                        } catch (AnalysisException e) {
                            pass.analysis.recordError(
                                    DiagnosticHints.spanDiagnostic(
                                            e.getMessage(),
                                            SourceSpan.lineOnly(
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
                if (pass.analysis.parent(occ.ctx()) instanceof AstExpr.Call call
                        && call.callee() == occ.ctx()
                        && (pass.modules.containsKey(call) || isStaticJavaPackageImport(call))) {
                    continue;
                }
                self.markDynamicImport();
                break;
            }
        }
        if (pass.preludeAtoms != null || pass.openCollections != null) {
            List<ModuleInterface> allImported = new ArrayList<>(pass.modules.values());
            if (pass.preludeAtoms != null) {
                allImported.add(pass.preludeAtoms);
            }
            if (pass.openCollections != null) {
                allImported.add(pass.openCollections);
            }
            pass.analysis.setImportedModules(allImported);
        } else {
            pass.analysis.setImportedModules(pass.modules.values());
        }
        TypeChecks checks = new TypeChecks(pass);
        checks.run();
        self.complete(checks.exportTable());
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

    ScopeNode inScope(ScopeNode.Kind kind, AstNode owner, TypeNode type, Runnable body) {
        return inScopeWithParent(kind, scopes.peek(), owner, type, body);
    }

    private ScopeNode inScopeWithParent(
            ScopeNode.Kind kind, ScopeNode parent, AstNode owner, TypeNode type, Runnable body) {
        ScopeNode scope = new ScopeNode(kind, parent, owner, type);
        if (kind == ScopeNode.Kind.INIT_BODY || kind == ScopeNode.Kind.INIT_BLOCK) {
            scope.memberOf = type;
        }
        scopeNodes.put(owner, scope);
        orderedScopes.add(scope);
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

    private static String resolveSourceName(AstFile file, ModuleLoader loader) {
        if (loader != null && loader.sourceName() != null) {
            return loader.sourceName();
        }
        if (file != null && file.span() != null && file.span().sourceName() != null) {
            return file.span().sourceName();
        }
        return null;
    }

    static AnalysisException error(String message, SourceSpan span) {
        return new AnalysisException(message, span != null ? span.line() : 0);
    }

    static AnalysisException error(String message, AstNode ctx) {
        return new AnalysisException(message, ctx != null ? ctx.line() : 0);
    }

    void recordError(String message, SourceSpan span) {
        String src = analysis.sourceName();
        analysis.recordError(
                DiagnosticHints.spanDiagnostic(
                        message,
                        AstSpans.of(src, span),
                        org.babblelang.diagnostics.Severity.ERROR,
                        src));
    }

    void recordError(String message, AstNode ctx) {
        String src = analysis.sourceName();
        analysis.recordError(
                DiagnosticHints.spanDiagnostic(
                        message,
                        AstSpans.of(src, ctx),
                        org.babblelang.diagnostics.Severity.ERROR,
                        src));
    }

    /** Declares a lexical name in the current scope (or records an unnamed {@code _} discard). */
    void declare(String text, SourceSpan nameSpan, AstNode declaration, boolean hoisted) {
        ScopeNode scope = current();
        if ("_".equals(text)) {
            if (definitionScopes.put(declaration, scope) == null) {
                definitionOrder.add(declaration);
            }
            return;
        }
        if (scope.names.containsKey(text)) {
            AstNode prev = scope.names.get(text);
            String src = analysis.sourceName();
            org.babblelang.diagnostics.Diagnostic.Builder db =
                    org.babblelang.diagnostics.Diagnostic.error(
                            org.babblelang.diagnostics.DiagnosticCode.E0102,
                            "Name already defined: " + text,
                            AstSpans.of(src, nameSpan));
            if (prev != null) {
                db.secondary(AstSpans.of(src, prev), "previous definition of '" + text + "' here");
            }
            analysis.recordError(db.build());
            return;
        }
        scope.names.put(text, declaration);
        if (definitionScopes.put(declaration, scope) == null) {
            definitionOrder.add(declaration);
        }
        if (hoisted) {
            scope.declared.add(text);
            scope.declaredFinals.add(!ScopeAnalysis.isVar(declaration));
        }
    }

    TypeNode.Member addMember(
            TypeNode owner,
            boolean isStatic,
            String text,
            SourceSpan nameSpan,
            int flags,
            AstNode declaration,
            AstExpr.Fn function,
            boolean isOverload,
            List<AstExpr.Fn> overloadFunctions) {
        Map<String, TypeNode.Member> members = isStatic ? owner.statics : owner.members;
        if ("_".equals(text)) {
            throw error("Member cannot be named '_'", nameSpan);
        }
        if (members.containsKey(text)) {
            TypeNode.Member prev = members.get(text);
            String src = analysis.sourceName();
            org.babblelang.diagnostics.Diagnostic.Builder db =
                    org.babblelang.diagnostics.Diagnostic.error(
                            org.babblelang.diagnostics.DiagnosticCode.E0102,
                            "Member already defined: " + text,
                            AstSpans.of(src, nameSpan));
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
    private AstExpr.Def owningMemberDef(AstExpr.Fn fn) {
        AstNode cur = fn;
        while (analysis.parent(cur) instanceof AstExpr.Overload ov) {
            cur = ov;
        }
        return analysis.parent(cur) instanceof AstExpr.Def def
                        && ScopeAnalysis.isDefValue(def, cur)
                        && !def.isVar()
                ? def
                : null;
    }

    /**
     * Collects direct function literal operands of an {@code overload (...)}; returns true if every
     * operand is a function literal.
     */
    private static boolean collectOverloadFunctions(AstExpr.Overload ov, List<AstExpr.Fn> out) {
        boolean allLiterals = true;
        for (AstExpr op : ov.alternatives()) {
            if (op instanceof AstExpr.Fn lit) {
                out.add(lit);
            } else if (op instanceof AstExpr.Overload nested) {
                if (!collectOverloadFunctions(nested, out)) {
                    allLiterals = false;
                }
            } else {
                allLiterals = false;
            }
        }
        return allLiterals;
    }

    String typeName(AstNode ctx, String anonymous) {
        String name = analysis.definedName(ctx);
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

    TypeNode newType(AstNode ctx, ClassShape.Kind kind, String name, List<AstType> parentTypes) {
        for (AstType pt : parentTypes) {
            recordOpenCollectionTypeRef(pt);
            visitTypeTree(pt);
        }
        TypeNode type = newTypeNode(ctx, kind, name, parentTypes);
        types.add(type);
        typeNodes.put(ctx, type);
        nodesByDescriptor.put(type.descriptor, type);
        return type;
    }

    private TypeNode newTypeNode(
            AstNode ctx, ClassShape.Kind kind, String name, List<AstType> parentTypes) {
        TypeNode type =
                new TypeNode(analysis, ctx, typeId(name), kind, name, current(), parentTypes);
        type.descriptor.declaringModuleKey = moduleKey != null ? moduleKey : analysis.sourceName();
        return type;
    }

    private void recordOpenCollectionTypeRef(AstType pt) {
        AstType.Simple simple = ScopeAnalysis.simpleType(pt);
        if (simple != null
                && simple.path().size() == 1
                && OpenCollectionSpec.byKeyword(simple.path().getFirst()) != null
                && !scopes.isEmpty()) {
            openCollectionRefs.add(
                    new PendingOpenCollection(simple.path().getFirst(), current(), pt.line()));
        }
    }

    private static boolean hasOpenCollectionParentSyntax(List<AstType> parents) {
        for (AstType pt : parents) {
            AstType.Simple simple = ScopeAnalysis.simpleType(pt);
            if (simple != null
                    && simple.path().size() == 1
                    && OpenCollectionSpec.byKeyword(simple.path().getFirst()) != null) {
                return true;
            }
        }
        return false;
    }

    private static SourceSpan spanOf(List<? extends AstNode> nodes) {
        return nodes.getFirst().span().merge(nodes.getLast().span());
    }

    // ---------------------------------------------------------------- exhaustive AST dispatch

    void visit(AstNode node) {
        if (node == null) {
            return;
        }
        if (node instanceof AstExpr expr) {
            visitExpr(expr);
        } else if (node instanceof AstFile file) {
            for (AstExpr expr : file.expressions()) {
                visitExpr(expr);
            }
        } else {
            visitTypeTree(node);
        }
    }

    private void visitBlockExpressions(AstExpr.Block block) {
        for (AstExpr expr : block.expressions()) {
            visitExpr(expr);
        }
    }

    private void visitExpr(AstExpr expr) {
        if (expr == null) {
            return;
        }
        switch (expr) {
            case AstExpr.Fn fn -> visitFunctionLiteral(fn);
            case AstExpr.ClassDef cls -> visitClassExpression(cls);
            case AstExpr.InterfaceDef iface -> visitInterfaceExpression(iface);
            case AstExpr.EnumDef en -> EnumScopes.visitEnumExpression(this, en);
            case AstExpr.Init init ->
                    throw error("init is only allowed in a class, record, or object body", init);
            case AstExpr.Block block ->
                    inScope(ScopeNode.Kind.BLOCK, block, null, () -> visitBlockExpressions(block));
            case AstExpr.Axiom ax -> visitAxiomExpression(ax);
            case AstExpr.Def def -> visitDefExpression(def);
            case AstExpr.DefDestructure dd -> PatternScopes.visitDefDestructureExpression(this, dd);
            case AstExpr.While w -> visitWhileExpression(w);
            case AstExpr.For f -> visitForExpression(f);
            case AstExpr.Parallel p -> visitParallelExpression(p);
            case AstExpr.Try t -> visitTryExpression(t);
            case AstExpr.Match m -> PatternScopes.visitMatchExpression(this, m);
            case AstExpr.Return r -> visitReturnExpression(r);
            case AstExpr.Break b -> visitBreakExpression(b);
            case AstExpr.Continue c -> visitContinueExpression(c);
            case AstExpr.Recurse r -> visitRecurse(r);
            case AstExpr.This t -> visitThisExpression(t);
            case AstExpr.Super s -> visitSuperExpression(s);
            case AstExpr.Call c -> visitCall(c);
            case AstExpr.Ident id -> occurrences.add(new Occurrence(id, id.name(), current()));
            case AstExpr.Select sel -> visitSelect(sel);
            case AstExpr.Assign assign -> visitAssignExpression(assign);
            case AstExpr.As as -> {
                visitExpr(as.expr());
                visitTypeTree(as.targetType());
            }
            case AstExpr.Is is -> {
                visitExpr(is.expr());
                visitTypeTree(is.targetType());
            }
            case AstExpr.TypeAlias ta -> visitTypeTree(ta.aliased());
            case AstExpr.Throw t -> visitExpr(t.value());
            case AstExpr.If i -> {
                visitExpr(i.test());
                visitExpr(i.thenBlock());
                visitExpr(i.elseBranch());
            }
            case AstExpr.Forever f -> visitExpr(f.body());
            case AstExpr.Literally l -> visitExpr(l.body());
            case AstExpr.Overload ov -> {
                for (AstExpr alt : ov.alternatives()) {
                    visitExpr(alt);
                }
            }
            case AstExpr.NonNull nn -> visitExpr(nn.target());
            case AstExpr.TypeApply ta -> {
                visitExpr(ta.target());
                visitTypeTree(ta.typeArgs());
            }
            case AstExpr.Negate n -> visitExpr(n.operand());
            case AstExpr.BitNot bn -> visitExpr(bn.operand());
            case AstExpr.Not n -> visitExpr(n.operand());
            case AstExpr.Binary bin -> {
                visitExpr(bin.left());
                visitExpr(bin.right());
            }
            case AstExpr.BoolOpExpr bo -> {
                visitExpr(bo.left());
                visitExpr(bo.right());
            }
            case AstExpr.NullCoalesce nc -> {
                visitExpr(nc.left());
                visitExpr(nc.right());
            }
            case AstExpr.Range rng -> {
                visitExpr(rng.left());
                visitExpr(rng.right());
            }
            case AstExpr.In in -> {
                visitExpr(in.left());
                visitExpr(in.right());
            }
            case AstExpr.CoreScalar ignored -> {}
            case AstExpr.NullLit ignored -> {}
            case AstExpr.BoolLit ignored -> {}
            case AstExpr.IntLit ignored -> {}
            case AstExpr.LongLit ignored -> {}
            case AstExpr.Float16Lit ignored -> {}
            case AstExpr.BFloat16Lit ignored -> {}
            case AstExpr.FloatLit ignored -> {}
            case AstExpr.DoubleLit ignored -> {}
            case AstExpr.CharLit ignored -> {}
            case AstExpr.StringLit ignored -> {}
        }
    }

    private void visitTypeTree(AstNode node) {
        if (node == null) {
            return;
        }
        switch (node) {
            case AstType.Simple s -> visitSimpleType(s);
            case AstType.Function fn -> {
                if (!fn.typeParams().isEmpty()) {
                    visitTypeParameters(fn.typeParams());
                }
                visitFnTypeParameters(fn.params());
                visitTypeTree(fn.returnType());
            }
            case AstType.FnTypeParams ftp -> visitFnTypeParameters(ftp);
            case AstType.DimExpr.Path p -> {
                if (!scopes.isEmpty() && isRuntimeDimTypePosition(p)) {
                    dimPathOccurrences.add(new Occurrence(p, p.segments().getFirst(), current()));
                }
            }
            default -> AstWalk.forEachChild(node, this::visitTypeTree);
        }
    }

    // ---------------------------------------------------------------- scopes

    private record ParsedFnParams(List<String> names, int required, int kwStart, int restIndex) {}

    private ParsedFnParams visitFnParams(List<AstExpr.Param> fnParams, int explicitKwStart) {
        List<String> parameters = new ArrayList<>(fnParams.size());
        int required = 0;
        int kwStart = ScopeAnalysis.keywordOnlyStart(fnParams, explicitKwStart);
        int restIndex = -1;
        boolean seenOptional = false;
        for (int i = 0; i < fnParams.size(); i++) {
            AstExpr.Param parameter = fnParams.get(i);
            String pName = parameter.name();
            if ("_".equals(pName)) {
                if (parameter.isVar()) {
                    recordError(
                            "Unnamed discard parameter '_' cannot be declared as var", parameter);
                }
                if (i >= kwStart) {
                    throw error(
                            "Keyword-only parameter cannot be unnamed '_'", parameter.nameSpan());
                }
            }
            if (parameter.type() != null) {
                visitTypeTree(parameter.type());
            }
            declare(pName, parameter.nameSpan(), parameter, false);
            parameters.add(pName);
            if (parameter.restKind() != AstType.RestKind.NONE) {
                if (restIndex >= 0 || explicitKwStart >= 0) {
                    throw error("More than one variadic parameter: " + pName, parameter.nameSpan());
                }
                if (parameter.defaultValue() != null) {
                    throw error(
                            "Variadic parameter with a default: " + pName, parameter.nameSpan());
                }
                restIndex = i;
            } else if (parameter.defaultValue() != null) {
                if (i < kwStart) {
                    seenOptional = true;
                }
                inReturnTarget(ReturnTarget.DEFAULT, () -> visitExpr(parameter.defaultValue()));
            } else {
                if (i < kwStart && seenOptional) {
                    throw error(
                            "Required parameter after an optional one: " + pName,
                            parameter.nameSpan());
                }
                required++;
            }
        }
        return new ParsedFnParams(parameters, required, kwStart, restIndex);
    }

    private void visitFunctionLiteral(AstExpr.Fn ctx) {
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
                () ->
                        inScope(
                                ScopeNode.Kind.FUNCTION,
                                ctx,
                                null,
                                () -> {
                                    current().memberOf = owner;
                                    current().staticMethod = isStatic;
                                    if (!ctx.typeParams().isEmpty()) {
                                        visitTypeParameters(ctx.typeParams());
                                    }
                                    ParsedFnParams parsed =
                                            visitFnParams(ctx.params(), ctx.kwOnlyStart());
                                    visitTypeTree(ctx.returnType());
                                    analysis.calls()
                                            .setParameters(
                                                    ctx,
                                                    parsed.names().toArray(new String[0]),
                                                    parsed.required(),
                                                    parsed.kwStart(),
                                                    parsed.restIndex());
                                    visitBlockExpressions(ctx.body());
                                }));
    }

    private void visitTypeParameters(List<AstType.TypeParam> params) {
        Set<String> typeParameterNames = new HashSet<>();
        for (AstType.TypeParam.Named tp : ScopeAnalysis.namedTypeParams(params)) {
            if ("_".equals(tp.name())) {
                recordError("Type parameter cannot be named '_'", tp.nameSpan());
            } else if (ScopeAnalysis.isBuiltinTypeName(tp.name())) {
                recordError(
                        "Built-in type name '" + tp.name() + "' cannot be used as a type parameter",
                        tp.nameSpan());
            } else if (!typeParameterNames.add(tp.name())) {
                recordError("Name already defined: " + tp.name(), tp.nameSpan());
            }
            visitTypeTree(tp.bound());
            visitTypeTree(tp.boundEqDim());
        }
        for (AstType.TypeParam.Constraint tc : ScopeAnalysis.dimConstraintParams(params)) {
            visitTypeTree(tc.left());
            visitTypeTree(tc.right());
        }
    }

    private void visitFnTypeParameters(AstType.FnTypeParams ctx) {
        int kwStart = ScopeAnalysis.keywordOnlyStart(ctx);
        int restIndex = -1;
        boolean seenOptional = false;
        List<AstType.FnTypeParam> params = ctx.params();
        for (int i = 0; i < params.size(); i++) {
            AstType.FnTypeParam parameter = params.get(i);
            String name = parameter.name() != null ? parameter.name() : "p" + i;
            SourceSpan span =
                    parameter.nameSpan() != null ? parameter.nameSpan() : parameter.span();
            if (parameter.name() != null && "_".equals(name) && i >= kwStart) {
                throw error("Keyword-only parameter cannot be unnamed '_'", span);
            }
            if (parameter.restKind() != AstType.RestKind.NONE) {
                if (restIndex >= 0 || ctx.kwOnlyStart() >= 0) {
                    throw error("More than one variadic parameter: " + name, span);
                }
                if (parameter.optional()) {
                    throw error("Variadic parameter with a default: " + name, span);
                }
                restIndex = i;
            } else if (parameter.optional()) {
                if (i < kwStart) {
                    seenOptional = true;
                }
            } else if (i < kwStart && seenOptional) {
                throw error("Required parameter after an optional one: " + name, span);
            }
            visitTypeTree(parameter.type());
        }
    }

    private void visitClassExpression(AstExpr.ClassDef ctx) {
        boolean isValue = ctx.isRecord();
        TypeNode type =
                newType(
                        ctx,
                        isValue ? ClassShape.Kind.VALUE_CLASS : ClassShape.Kind.CLASS,
                        typeName(ctx, "class"),
                        ctx.implementsList());
        ScopeNode outerScope = current();

        List<AstExpr.Def> memberDefs = new ArrayList<>();
        AstExpr.Init paramlessInit = null;
        List<AstExpr.Init> paramInits = new ArrayList<>();
        if (ctx.body() != null) {
            for (AstExpr stmt : ctx.body().expressions()) {
                if (stmt instanceof AstExpr.Def def) {
                    memberDefs.add(def);
                } else if (stmt instanceof AstExpr.Init initCtx) {
                    if (!initCtx.hasParams()) {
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
        boolean hasHeaderParams = !ctx.params().isEmpty();
        if (!hasHeaderParams && !isValue && paramlessInit != null && !paramInits.isEmpty()) {
            throw error(
                    "Cannot mix parameterless init block with explicit init constructors on an empty class header",
                    paramlessInit);
        }

        final AstExpr.Init primaryInitBlock = paramlessInit;
        inReturnTarget(
                ReturnTarget.CLASS_BODY,
                () -> {
                    inScope(
                            ScopeNode.Kind.CLASS_BODY,
                            ctx,
                            type,
                            () -> {
                                Set<String> parameterNames = new HashSet<>();
                                if (!ctx.params().isEmpty() || ctx.kwOnlyStart() >= 0) {
                                    int kwStart = ScopeAnalysis.keywordOnlyStart(ctx);
                                    type.setKeywordOnlyStart(kwStart);
                                    boolean seenOptional = false;
                                    List<AstExpr.ClassParam> classParams = ctx.params();
                                    for (int i = 0; i < classParams.size(); i++) {
                                        AstExpr.ClassParam parameter = classParams.get(i);
                                        String name = parameter.name();
                                        SourceSpan nameSpan = parameter.nameSpan();
                                        boolean isUnnamed = "_".equals(name);
                                        if (!isUnnamed && !parameterNames.add(name)) {
                                            throw error("Name already defined: " + name, nameSpan);
                                        }
                                        boolean isVar = parameter.isVar();
                                        if (isValue && isVar) {
                                            throw error(
                                                    "Value class members cannot be var: " + name,
                                                    parameter);
                                        }
                                        boolean member = parameter.hasBinding() || isValue;
                                        if (isUnnamed && member) {
                                            throw error("Member cannot be named '_'", nameSpan);
                                        }
                                        if (isUnnamed && i >= kwStart) {
                                            throw error(
                                                    "Keyword-only parameter cannot be unnamed '_'",
                                                    nameSpan);
                                        }
                                        if (parameter.isPrivate() && !member) {
                                            throw error(
                                                    "private only applies to members", parameter);
                                        }
                                        if (isValue && parameter.isDef()) {
                                            analysis.warn(
                                                    "def is redundant on a value class parameter: "
                                                            + name,
                                                    nameSpan.line());
                                        }
                                        visitTypeTree(parameter.type());
                                        type.parameters.add(name);
                                        if (member) {
                                            int flags =
                                                    (parameter.isPrivate() ? ClassShape.PRIVATE : 0)
                                                            | (isVar ? ClassShape.MUTABLE : 0);
                                            type.parameterMembers.add(
                                                    addMember(
                                                                    type, false, name, nameSpan,
                                                                    flags, parameter, null, false,
                                                                    List.of())
                                                            .index);
                                        } else {
                                            type.parameterMembers.add(-1);
                                            declare(name, nameSpan, parameter, false);
                                        }
                                        if (parameter.defaultValue() != null) {
                                            if (i < kwStart) {
                                                seenOptional = true;
                                            }
                                            visitExpr(parameter.defaultValue());
                                        } else {
                                            if (i < kwStart && seenOptional) {
                                                throw error(
                                                        "Required parameter after an optional one: "
                                                                + name,
                                                        nameSpan);
                                            }
                                            type.setRequiredParameters(
                                                    type.requiredParameters() + 1);
                                        }
                                    }
                                }
                                for (AstExpr.Def def : memberDefs) {
                                    visitDefExpression(def);
                                }
                                if (hasHeaderParams || isValue || paramInits.isEmpty()) {
                                    type.addConstructor(
                                            new TypeNode.Constructor(
                                                    0,
                                                    true,
                                                    primaryInitBlock != null
                                                            && primaryInitBlock.isPrivate(),
                                                    type.parameters,
                                                    type.parameterMembers,
                                                    type.requiredParameters(),
                                                    type.keywordOnlyStart() >= 0
                                                            ? type.keywordOnlyStart()
                                                            : type.parameters.size(),
                                                    -1,
                                                    ctx,
                                                    primaryInitBlock,
                                                    ctx.params()));
                                }
                                if (primaryInitBlock != null) {
                                    inReturnTarget(
                                            ReturnTarget.INIT_BODY,
                                            () -> {
                                                ScopeNode initScope =
                                                        inScope(
                                                                ScopeNode.Kind.INIT_BLOCK,
                                                                primaryInitBlock.body(),
                                                                type,
                                                                () ->
                                                                        visitBlockExpressions(
                                                                                primaryInitBlock
                                                                                        .body()));
                                                scopeNodes.put(primaryInitBlock, initScope);
                                            });
                                }
                            });
                    for (AstExpr.Init initCtx : paramInits) {
                        visitParameterizedInit(initCtx, type, outerScope);
                    }
                    if (type.constructors.size() == 1 && !type.constructors.getFirst().isPrimary) {
                        TypeNode.Constructor only = type.constructors.getFirst();
                        type.parameters.clear();
                        type.parameters.addAll(only.parameters);
                        type.parameterMembers.clear();
                        for (int i = 0; i < only.parameters.size(); i++) {
                            type.parameterMembers.add(-1);
                        }
                        type.setRequiredParameters(only.requiredParameters);
                        type.setKeywordOnlyStart(only.keywordOnlyStart);
                    }
                    if (ctx.staticBody() != null) {
                        inScope(
                                ScopeNode.Kind.STATIC_BODY,
                                ctx.staticBody(),
                                type,
                                () -> visitBlockExpressions(ctx.staticBody()));
                    }
                });

        if (!type.uninitializedFields.isEmpty() && !type.hasAnyInit()) {
            String first = type.uninitializedFields.iterator().next();
            throw error(
                    "Field requires an initializer or an init constructor: " + first,
                    type.members.get(first).declaration);
        }

        for (TypeNode.Member member : type.members.values()) {
            if (isValue
                    && !hasOpenCollectionParentSyntax(ctx.implementsList())
                    && (member.name.equals("equals") || member.name.equals("hashCode"))) {
                throw error(member.name + " is generated for value classes", member.declaration);
            }
            if (!isValue
                    && member.name.equals("equals")
                    && !hasOpenCollectionParentSyntax(ctx.implementsList())) {
                analysis.warn(
                        "equals has no effect on ==: use a value class", member.declaration.line());
            }
        }
    }

    private void visitParameterizedInit(AstExpr.Init initCtx, TypeNode type, ScopeNode outerScope) {
        inReturnTarget(
                ReturnTarget.INIT_BODY,
                () ->
                        inScopeWithParent(
                                ScopeNode.Kind.INIT_BODY,
                                outerScope,
                                initCtx,
                                type,
                                () -> {
                                    ParsedFnParams parsed =
                                            visitFnParams(initCtx.params(), initCtx.kwOnlyStart());
                                    List<Integer> paramMembers =
                                            new ArrayList<>(parsed.names().size());
                                    for (int i = 0; i < parsed.names().size(); i++) {
                                        paramMembers.add(-1);
                                    }
                                    type.addConstructor(
                                            new TypeNode.Constructor(
                                                    type.constructors.size(),
                                                    false,
                                                    initCtx.isPrivate(),
                                                    parsed.names(),
                                                    paramMembers,
                                                    parsed.required(),
                                                    parsed.kwStart(),
                                                    parsed.restIndex(),
                                                    initCtx,
                                                    initCtx,
                                                    initCtx.params()));
                                    visitBlockExpressions(initCtx.body());
                                }));
    }

    private void visitInterfaceExpression(AstExpr.InterfaceDef ctx) {
        TypeNode type =
                newType(
                        ctx,
                        ClassShape.Kind.INTERFACE,
                        typeName(ctx, "interface"),
                        ctx.extendsList());
        type.descriptor.isSealed = ctx.isSealed();
        inReturnTarget(
                ReturnTarget.CLASS_BODY,
                () -> {
                    inScope(
                            ScopeNode.Kind.INTERFACE_BODY,
                            ctx,
                            type,
                            () -> {
                                for (AstExpr statement : ctx.body().expressions()) {
                                    if (statement instanceof AstExpr.Init) {
                                        throw error(
                                                "An interface cannot declare an init constructor",
                                                statement);
                                    }
                                    if (!(statement instanceof AstExpr.Def)) {
                                        throw error(
                                                "An interface can only declare members", statement);
                                    }
                                    visitExpr(statement);
                                }
                            });
                    if (ctx.staticBody() != null) {
                        inScope(
                                ScopeNode.Kind.STATIC_BODY,
                                ctx.staticBody(),
                                type,
                                () -> visitBlockExpressions(ctx.staticBody()));
                    }
                });
    }

    private void visitAxiomExpression(AstExpr.Axiom ctx) {
        ScopeNode scope = current();
        if (scope.whileTests > 0) {
            throw error("Axiom declaration in a while test", ctx);
        }
        if (ctx.isExport() && scope.kind != ScopeNode.Kind.FILE) {
            throw error("export only applies to the top-level definitions of a file", ctx);
        }
        if (AxiomParser.isBabbleNameAxiom(ctx)) {
            scope.babbleAxioms.put(AxiomParser.babbleName(ctx), ctx);
        } else if (AxiomParser.isWasmImportAxiom(ctx)) {
            scope.wasmAxioms
                    .computeIfAbsent(AxiomParser.wasmImportModule(ctx), k -> new LinkedHashMap<>())
                    .put(AxiomParser.wasmImportName(ctx), ctx);
        }
        axiomExpressions.add(new PendingAxiomExpr(ctx, scope));
    }

    // ---------------------------------------------------------------- definitions

    private static boolean isLocalIdentName(String name) {
        return TokenKind.lookupKeyword(name).isIdent();
    }

    /** {@code export def}: only for the top-level {@code def} names of the file itself. */
    private void export(AstExpr.Def ctx) {
        if (!ctx.isExport()) {
            return;
        }
        String name = ctx.name();
        if (current().kind != ScopeNode.Kind.FILE) {
            recordError(
                    "export only applies to the top-level definitions of a file: " + name,
                    ctx.visibilitySpan() != null ? ctx.visibilitySpan() : ctx.span());
            return;
        }
        if (ctx.isVar()) {
            recordError("Cannot export a var: " + name, ctx.keywordSpan());
            return;
        }
        if ("_".equals(name)) {
            recordError("Cannot export unnamed discard binding '_'", ctx);
            return;
        }
        analysis.addExport(name);
    }

    private void visitDefExpression(AstExpr.Def ctx) {
        ScopeNode scope = current();
        String name = ctx.name();
        SourceSpan nameSpan = ctx.nameSpan();
        if (scope.whileTests > 0) {
            recordError("Definition in a while test: " + name, nameSpan);
        }
        boolean isVar = ctx.isVar();
        export(ctx);
        boolean isPrivate = ctx.isPrivate();
        if (isVar && !ctx.typeParams().isEmpty()) {
            recordError("Type parameters only apply to def: " + name, spanOf(ctx.typeParams()));
        }
        if (isVar && ctx.value() instanceof AstExpr.TypeAlias) {
            recordError("Type alias must be declared with def: " + name, ctx.keywordSpan());
        }
        AstExpr value = ctx.value();
        AstExpr.Fn function = value instanceof AstExpr.Fn literal ? literal : null;
        AstExpr.Overload overload = value instanceof AstExpr.Overload ov ? ov : null;
        List<AstExpr.Fn> overloadFns = List.of();
        boolean allOverloadLiterals = false;
        if (overload != null) {
            List<AstExpr.Fn> collected = new ArrayList<>();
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
        AstExpr.Fn memberFn = isMethod ? function : null;
        boolean memberOverload = isMethod && overload != null;
        boolean exactMemberOverload = memberOverload && ctx.typeAnnotation() == null;
        List<AstExpr.Fn> memberOverloadFns = isMethod ? overloadFns : List.of();

        if (!ctx.typeParams().isEmpty()) {
            visitTypeParameters(ctx.typeParams());
            SourceSpan tpSpan = spanOf(ctx.typeParams());
            if (value instanceof AstExpr.EnumDef) {
                recordError("Enum declarations cannot have type parameters: " + name, tpSpan);
            }
            if (function != null && !function.typeParams().isEmpty()) {
                recordError(
                        "Type parameters declared twice: " + name, spanOf(function.typeParams()));
            }
            if (scope.kind != ScopeNode.Kind.INTERFACE_BODY
                    && !(value instanceof AstExpr.Fn
                            || value instanceof AstExpr.ClassDef
                            || value instanceof AstExpr.InterfaceDef
                            || value instanceof AstExpr.TypeAlias)) {
                recordError(
                        "Type parameters only apply to functions, classes, interfaces, and type aliases: "
                                + name,
                        tpSpan);
            }
        }

        switch (scope.kind) {
            case CLASS_BODY -> {
                if (isVar && scope.type.kind == ClassShape.Kind.VALUE_CLASS) {
                    throw error("Value class members cannot be var: " + name, ctx);
                }
                if (value == null) {
                    if (ctx.typeAnnotation() == null) {
                        throw error(
                                "Uninitialized field requires a type annotation: " + name,
                                nameSpan);
                    }
                    scope.type.uninitializedFields.add(name);
                }
                TypeNode.Member member =
                        addMember(
                                scope.type,
                                false,
                                name,
                                nameSpan,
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
                    throw error("Public static members cannot be var: " + name, ctx);
                }
                if (value == null) {
                    throw error("Declaration requires an initializer: " + name, nameSpan);
                }
                TypeNode.Member member =
                        addMember(
                                scope.type,
                                true,
                                name,
                                nameSpan,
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
                    throw error("Interface members cannot be var: " + name, ctx);
                }
                if (isPrivate) {
                    throw error("Interface members cannot be private: " + name, ctx);
                }
                if (value != null
                        && function == null
                        && !(overload != null && allOverloadLiterals)) {
                    throw error(
                            "An interface default must be a function literal: " + name, nameSpan);
                }
                TypeNode.Member member =
                        addMember(
                                scope.type,
                                false,
                                name,
                                nameSpan,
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
                    throw error("private only applies to members", ctx);
                }
                if (value == null) {
                    throw error("Declaration requires an initializer: " + name, nameSpan);
                }
                if (!(ctx.isExport() && scope.kind == ScopeNode.Kind.FILE)
                        && !isLocalIdentName(name)) {
                    recordError(
                            "Keyword '" + name + "' cannot be used as a local variable name",
                            nameSpan);
                }
                if ("_".equals(name)) {
                    if (isVar) {
                        recordError(
                                "Unnamed discard binding '_' cannot be declared as var: use 'def _ = ...'",
                                ctx);
                    }
                    if (!ctx.typeParams().isEmpty()) {
                        recordError(
                                "Unnamed discard binding '_' cannot declare type parameters",
                                spanOf(ctx.typeParams()));
                    }
                    if (value instanceof AstExpr.TypeAlias) {
                        recordError("Type alias cannot be named '_'", nameSpan);
                    }
                }
                if (ScopeAnalysis.isBuiltinTypeName(name)
                        && (value instanceof AstExpr.ClassDef
                                || value instanceof AstExpr.InterfaceDef
                                || value instanceof AstExpr.EnumDef
                                || value instanceof AstExpr.TypeAlias)) {
                    recordError(
                            "Built-in type name '" + name + "' cannot be redefined as a type",
                            nameSpan);
                }
                declare(name, nameSpan, ctx, true);
            }
        }
        visitTypeTree(ctx.typeAnnotation());
        visitExpr(value);
    }

    private void visitWhileExpression(AstExpr.While ctx) {
        ScopeNode scope = current();
        scope.whileTests++;
        try {
            visitExpr(ctx.test());
        } finally {
            scope.whileTests--;
        }
        inLoop(() -> visitExpr(ctx.body()));
    }

    private void visitForExpression(AstExpr.For ctx) {
        visitTypeTree(ctx.varType());
        visitExpr(ctx.iterable());
        inLoop(() ->
                inScope(
                        ScopeNode.Kind.BLOCK,
                        ctx.body(),
                        null,
                        () -> {
                            declare(ctx.name(), ctx.nameSpan(), ctx, false);
                            visitBlockExpressions(ctx.body());
                        }));
    }

    private void visitParallelExpression(AstExpr.Parallel ctx) {
        List<AstExpr.Def> branchDefs = new ArrayList<>();
        Set<String> seenNames = new HashSet<>();
        int savedLoopDepth = loopDepth;
        boolean savedInFinally = inFinally;
        int savedFinallyLoopFloor = finallyLoopFloor;
        ReturnTarget savedReturnTarget = returnTarget;
        try {
            for (AstExpr stmt : ctx.parallelBlock().expressions()) {
                loopDepth = 0;
                inFinally = false;
                finallyLoopFloor = 0;
                returnTarget = ReturnTarget.PARALLEL;
                if (stmt instanceof AstExpr.Def def) {
                    if (def.isVar()) {
                        throw error(
                                "var is not allowed as a parallel branch binding: use def", def);
                    }
                    if (def.isExport()) {
                        throw error("export is not allowed inside parallel", def);
                    }
                    if (def.isPrivate()) {
                        throw error("private is not allowed inside parallel", def);
                    }
                    if (!def.typeParams().isEmpty()) {
                        throw error(
                                "Type parameters are not allowed on a parallel branch binding",
                                spanOf(def.typeParams()));
                    }
                    if (def.value() == null) {
                        throw error(
                                "Declaration requires an initializer: " + def.name(),
                                def.nameSpan());
                    }
                    if (!isLocalIdentName(def.name())) {
                        throw error(
                                "Keyword '"
                                        + def.name()
                                        + "' cannot be used as a local variable name",
                                def.nameSpan());
                    }
                    if ("_".equals(def.name())) {
                        throw error(
                                "Unnamed parallel branch should omit 'def _ =': write the branch expression directly",
                                def.nameSpan());
                    }
                    if (!seenNames.add(def.name())) {
                        throw error(
                                "Duplicate parallel branch name: " + def.name(), def.nameSpan());
                    }
                    if (ScopeAnalysis.isBuiltinTypeName(def.name())
                            && (def.value() instanceof AstExpr.ClassDef
                                    || def.value() instanceof AstExpr.InterfaceDef
                                    || def.value() instanceof AstExpr.EnumDef
                                    || def.value() instanceof AstExpr.TypeAlias)) {
                        recordError(
                                "Built-in type name '"
                                        + def.name()
                                        + "' cannot be redefined as a type",
                                def.nameSpan());
                    }
                    branchDefs.add(def);
                    inScope(
                            ScopeNode.Kind.BLOCK,
                            def.value(),
                            null,
                            () -> {
                                visitTypeTree(def.typeAnnotation());
                                visitExpr(def.value());
                            });
                } else {
                    inScope(ScopeNode.Kind.BLOCK, stmt, null, () -> visitExpr(stmt));
                }
            }
        } finally {
            loopDepth = savedLoopDepth;
            inFinally = savedInFinally;
            finallyLoopFloor = savedFinallyLoopFloor;
            returnTarget = savedReturnTarget;
        }
        if (ctx.joinBlock() != null) {
            inScope(
                    ScopeNode.Kind.BLOCK,
                    ctx.joinBlock(),
                    null,
                    () -> {
                        for (AstExpr.Def def : branchDefs) {
                            declare(def.name(), def.nameSpan(), def, true);
                        }
                        visitBlockExpressions(ctx.joinBlock());
                    });
        } else if (!branchDefs.isEmpty()) {
            inScope(
                    ScopeNode.Kind.BLOCK,
                    ctx.parallelBlock(),
                    null,
                    () -> {
                        for (AstExpr.Def def : branchDefs) {
                            declare(def.name(), def.nameSpan(), def, true);
                        }
                    });
        }
    }

    private void visitTryExpression(AstExpr.Try ctx) {
        visitExpr(ctx.tryBlock());
        for (AstExpr.CatchClause clause : ctx.catches()) {
            visitTypeTree(clause.type());
            inScope(
                    ScopeNode.Kind.BLOCK,
                    clause.body(),
                    null,
                    () -> {
                        if (clause.name() != null) {
                            declare(clause.name(), clause.nameSpan(), clause, false);
                        }
                        visitBlockExpressions(clause.body());
                    });
        }
        if (ctx.finallyBlock() != null) {
            boolean outerInFinally = inFinally;
            int outerFinallyLoopFloor = finallyLoopFloor;
            inFinally = true;
            finallyLoopFloor = loopDepth;
            try {
                visitExpr(ctx.finallyBlock());
            } finally {
                inFinally = outerInFinally;
                finallyLoopFloor = outerFinallyLoopFloor;
            }
        }
    }

    static boolean isWildcardExpr(AstExpr expr) {
        return PatternScopes.isWildcardExpr(expr);
    }

    private void visitReturnExpression(AstExpr.Return ctx) {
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
                if (ctx.value() != null) {
                    visitExpr(ctx.value());
                }
            }
        }
    }

    private void visitBreakExpression(AstExpr.Break ctx) {
        if (loopDepth == 0) {
            recordError("break outside of a loop", ctx);
        } else if (inFinally && loopDepth <= finallyLoopFloor) {
            recordError("Cannot break out of a finally block", ctx);
        }
        if (ctx.value() != null) {
            visitExpr(ctx.value());
        }
    }

    private void visitContinueExpression(AstExpr.Continue ctx) {
        if (loopDepth == 0) {
            recordError("continue outside of a loop", ctx);
        } else if (inFinally && loopDepth <= finallyLoopFloor) {
            recordError("Cannot continue out of a finally block", ctx);
        }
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

    private void visitRecurse(AstExpr.Recurse ctx) {
        if (returnTarget == ReturnTarget.INIT_BODY) {
            recordError("recurse cannot be used in an init constructor", ctx);
            return;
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
            return;
        }
        if (returnTarget != ReturnTarget.FUNCTION) {
            recordError("recurse outside of a function", ctx);
            return;
        }
        occurrences.add(new Occurrence(ctx, "$recurse", current()));
    }

    private void visitThisExpression(AstExpr.This ctx) {
        occurrences.add(new Occurrence(ctx, "this", current()));
        if (thisScope(current()) == null) {
            recordError("this outside of a class", ctx);
            return;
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
    }

    private boolean isFieldAssignTarget(AstExpr.This ctx) {
        return analysis.parent(ctx) instanceof AstExpr.Select selector
                && selector.target() == ctx
                && !selector.safe()
                && analysis.parent(selector) instanceof AstExpr.Assign assign
                && assign.lhs() == selector;
    }

    boolean isDelegatingThisCall(AstExpr.This ctx) {
        return analysis.parent(ctx) instanceof AstExpr.Call call && call.callee() == ctx;
    }

    /** {@code this.x}, not called: or the target of an assignment, reported as read-only later. */
    private boolean isFieldRead(AstExpr.This ctx) {
        return analysis.parent(ctx) instanceof AstExpr.Select selector
                && selector.target() == ctx
                && !(analysis.parent(selector) instanceof AstExpr.Call call
                        && call.callee() == selector);
    }

    private void visitSuperExpression(AstExpr.Super ctx) {
        if (!(analysis.parent(ctx) instanceof AstExpr.Select selector
                && selector.target() == ctx
                && !selector.safe()
                && analysis.parent(selector) instanceof AstExpr.Call call
                && call.callee() == selector)) {
            recordError("super must be called directly", ctx);
            return;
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
            return;
        }
        if (ctx.qualifier() != null) {
            recordOpenCollectionTypeRef(ctx.qualifier());
            visitTypeTree(ctx.qualifier());
        }
        supers.add(new PendingSuper(ctx, owner, current(), selector.member()));
    }

    private void visitCall(AstExpr.Call ctx) {
        String name = staticImport(ctx);
        if (name != null) {
            imports.add(new PendingImport(ctx, name, current()));
        }
        visitExpr(ctx.callee());
        for (AstExpr.CallArg arg : ctx.args()) {
            visitExpr(arg.value());
        }
    }

    String moduleKey() {
        return moduleKey;
    }

    /**
     * The file a call imports statically: {@code import("….ba")} with a string literal, or null.
     */
    static String staticImport(AstExpr.Call call) {
        String name = staticImportLiteral(call);
        return name != null && org.babblelang.runtime.jvm.Module.isBabbleModulePath(name)
                ? name
                : null;
    }

    private static boolean isStaticJavaPackageImport(AstExpr.Call call) {
        String name = staticImportLiteral(call);
        return name != null && !org.babblelang.runtime.jvm.Module.isBabbleModulePath(name);
    }

    private static String staticImportLiteral(AstExpr.Call call) {
        if (call.callee() instanceof AstExpr.Ident callee
                && "import".equals(callee.name())
                && call.args().size() == 1) {
            AstExpr.CallArg arg = call.args().getFirst();
            if (arg.label() == null
                    && !arg.spread()
                    && arg.value() instanceof AstExpr.StringLit str) {
                return str.value();
            }
        }
        return null;
    }

    private void visitSimpleType(AstType.Simple ctx) {
        if (!ScopeAnalysis.isCoreTypeKeyword(ctx)) {
            List<String> path = ctx.path();
            if (path.size() == 1 && isPreludeAtomType(path.getFirst()) && !scopes.isEmpty()) {
                preludeAtomRefs.add(new PendingPreludeAtom(path.getFirst(), current(), ctx.line()));
            }
            if (!path.isEmpty()
                    && ctx.typeArgs() == null
                    && !scopes.isEmpty()
                    && isRuntimeDimTypePosition(ctx)) {
                dimPathOccurrences.add(new Occurrence(ctx, path.getFirst(), current()));
            }
        }
        visitTypeTree(ctx.typeArgs());
    }

    private boolean isRuntimeDimTypePosition(AstNode ctx) {
        for (AstNode p = analysis.parent(ctx); p != null; p = analysis.parent(p)) {
            if (p instanceof AstExpr.TypeApply
                    || p instanceof AstExpr.As
                    || p instanceof AstExpr.Is) {
                return true;
            }
            if (p instanceof AstExpr.Def
                    || p instanceof AstExpr.Param
                    || p instanceof AstExpr.Fn
                    || p instanceof AstExpr.ClassParam
                    || p instanceof AstType.DimConstraint) {
                return false;
            }
        }
        return false;
    }

    private void visitSelect(AstExpr.Select ctx) {
        if (!(ctx.target() instanceof AstExpr.Super)) {
            accesses.add(new PendingAccess(ctx, ctx.target(), ctx.member(), false, current()));
        }
        visitExpr(ctx.target());
    }

    private void visitAssignExpression(AstExpr.Assign ctx) {
        if (!ScopeAnalysis.isValidAssignTarget(ctx)) {
            recordError("Cannot assign to expression", ctx.lhs());
            visitExpr(ctx.lhs());
            visitExpr(ctx.value());
            return;
        }
        ScopeAnalysis.IndexedAssignTarget idxTarget = ScopeAnalysis.assignIndexTarget(ctx);
        if (idxTarget != null) {
            visitExpr(idxTarget.receiver());
            for (AstExpr ix : idxTarget.indices()) {
                visitExpr(ix);
            }
            visitExpr(ctx.value());
            return;
        }
        AstExpr receiver = ScopeAnalysis.assignReceiver(ctx);
        String name = ScopeAnalysis.assignName(ctx);
        if (receiver == null) {
            assignments.add(new PendingAssignment(ctx, name, current()));
            occurrences.add(new Occurrence(ctx, name, current()));
        } else {
            accesses.add(new PendingAccess(ctx, receiver, name, true, current()));
            visitExpr(receiver);
        }
        visitExpr(ctx.value());
    }
}
