package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.ModuleDescriptor;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstFile;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstType;
import org.babblelang.ast.AstWalk;
import org.babblelang.common.SourceSpan;

/**
 * Root analysis record for a file: declared scope names, exports, diagnostics, parent index,
 * session/module links, and four focused sub-views ({@link #lowering()}, {@link #calls()}, {@link
 * #hierarchy()}, and {@link #effects()}) ({@code BIP027-D3}, {@code BIP015-D4}, {@code BIP015-D6}).
 */
public final class ScopeAnalysis {
    private static final String[] NONE = new String[0];
    private static final boolean[] NO_FINALS = new boolean[0];

    /** A warning or diagnostic, at a line, and at a column (from 1) when it has one, else -1. */
    public record Warning(String message, int line, int column) {}

    private final Map<AstNode, String[]> declared = new IdentityHashMap<>();
    private final Map<AstNode, boolean[]> declaredFinals = new IdentityHashMap<>();
    private Map<AstNode, AstNode> parents = Map.of();
    private final Set<String> exports = new LinkedHashSet<>();
    private final List<Warning> warnings = new ArrayList<>();
    private final List<Warning> typeDiagnostics = new ArrayList<>();
    private final List<org.babblelang.diagnostics.Diagnostic> structuredWarnings =
            new ArrayList<>();
    private final List<org.babblelang.diagnostics.Diagnostic> structuredErrors = new ArrayList<>();
    private String sourceName;
    private boolean importLoadFailed;
    private boolean importDiagnosticsAlreadyReported;
    private String resultType;
    private AnalysisSession session;
    private List<ModuleInterface> importedModules = List.of();
    private Resolution resolution;
    private ModuleInterface moduleInterface;
    private BlockScopes pass;
    private org.babblelang.analysis.typed.TypedProgramTree typedTree;

    private final LoweringMetadata lowering = new LoweringMetadata();
    private final CallMetadata calls = new CallMetadata();
    private final HierarchyMetadata hierarchy = new HierarchyMetadata(this);
    private final EffectMetadata effects = new EffectMetadata();

    void initParents(AstFile file) {
        this.parents = file != null ? AstWalk.indexParents(file) : Map.of();
    }

    Map<AstNode, AstNode> parentsMap() {
        return parents;
    }

    /** Immediate semantic parent of {@code node}, checking both the current file and session. */
    public AstNode parent(AstNode node) {
        if (node == null) {
            return null;
        }
        AstNode p = parents.get(node);
        if (p != null) {
            return p;
        }
        return session != null ? session.parents.get(node) : null;
    }

    void setTypedTree(org.babblelang.analysis.typed.TypedProgramTree typedTree) {
        this.typedTree = typedTree;
    }

    /** Canonical AST-free typed program tree ({@code BIP053-I1}). */
    public org.babblelang.analysis.typed.TypedProgramTree typedTree() {
        return typedTree;
    }

    public LoweringMetadata lowering() {
        return lowering;
    }

    public CallMetadata calls() {
        return calls;
    }

    public HierarchyMetadata hierarchy() {
        return hierarchy;
    }

    public EffectMetadata effects() {
        return effects;
    }

    void setSession(AnalysisSession session) {
        this.session = session;
    }

    public AnalysisSession session() {
        return session;
    }

    void setImportedModules(Collection<ModuleInterface> modules) {
        this.importedModules =
                modules != null && !modules.isEmpty() ? List.copyOf(modules) : List.of();
    }

    public List<ModuleInterface> importedModules() {
        return importedModules;
    }

    void setModuleInterface(ModuleInterface moduleInterface) {
        this.moduleInterface = moduleInterface;
    }

    /** What a file importing this one knows of it: its exports, and the interfaces among them. */
    public ModuleInterface moduleInterface() {
        return moduleInterface;
    }

    void setPass(BlockScopes pass) {
        this.pass = pass;
    }

    /** The pass that produced the analysis, for a session to remember. */
    BlockScopes pass() {
        return pass;
    }

    void setResolution(Resolution resolution) {
        this.resolution = resolution;
    }

    /** What each name refers to, for the compiler (phase 2). */
    public Resolution resolution() {
        return resolution;
    }

    void addExport(String name) {
        exports.add(name);
    }

    boolean exportsName(String name) {
        return exports.contains(name);
    }

    /** The names the file exports, in source order: what a module importing it can read. */
    public String[] exports() {
        return exports.toArray(NONE);
    }

    void setDeclared(AstNode owner, String[] names, boolean[] finals) {
        declared.put(owner, names);
        declaredFinals.put(owner, finals);
    }

    /**
     * The names defined in the scope that {@code owner} opens, which is the file, a function
     * literal or a block. Parameters are not included.
     */
    public String[] declared(AstNode owner) {
        String[] names = declared.get(owner);
        return names != null ? names : NONE;
    }

    /**
     * Parallel finality flags for {@link #declared(AstNode)} ({@code true} for {@code def}, {@code
     * false} for {@code var}).
     */
    public boolean[] declaredFinals(AstNode owner) {
        boolean[] finals = declaredFinals.get(owner);
        return finals != null ? finals : NO_FINALS;
    }

    /** Whether a block needs a namespace of its own (it defines names). */
    public boolean opensScope(AstExpr.Block block) {
        String[] names = declared.get(block);
        return names != null && names.length > 0;
    }

    void setSourceName(String sourceName) {
        this.sourceName = sourceName;
    }

    /** Canonical display source name of the analysed file, if known. */
    public String sourceName() {
        return sourceName;
    }

    void markImportLoadFailed() {
        this.importLoadFailed = true;
    }

    /** Whether static {@code import(...)} loading failed during Pass 1. */
    public boolean importLoadFailed() {
        return importLoadFailed;
    }

    void markImportDiagnosticsAlreadyReported() {
        this.importDiagnosticsAlreadyReported = true;
    }

    /**
     * Whether a failed static {@code import(...)} already emitted its own diagnostics ({@code
     * BIP099-D9}).
     */
    public boolean importDiagnosticsAlreadyReported() {
        return importDiagnosticsAlreadyReported;
    }

    void warn(String message, int line) {
        warn(message, line, -1);
    }

    void warn(String message, int line, int column) {
        warnings.add(new Warning(message, line, column));
    }

    public List<Warning> warnings() {
        return warnings;
    }

    void typeDiagnostic(String message, int line, int column) {
        typeDiagnostics.add(new Warning(message, line, column));
    }

    /** The type checker's diagnostics, reported as errors before execution. */
    public List<Warning> typeDiagnostics() {
        return typeDiagnostics;
    }

    void addStructuredDiagnostic(org.babblelang.diagnostics.Diagnostic diagnostic) {
        if (diagnostic == null) {
            return;
        }
        org.babblelang.diagnostics.Diagnostic normalized =
                sourceName != null ? diagnostic.withDefaultSourceName(sourceName) : diagnostic;
        if (normalized.severity() == org.babblelang.diagnostics.Severity.WARNING) {
            structuredWarnings.add(normalized);
        } else {
            structuredErrors.add(normalized);
        }
    }

    /** Structured warnings carrying full {@link SourceSpan}s and codes. */
    public List<org.babblelang.diagnostics.Diagnostic> structuredWarnings() {
        return structuredWarnings;
    }

    /** Structured errors carrying full {@link SourceSpan}s and codes. */
    public List<org.babblelang.diagnostics.Diagnostic> structuredErrors() {
        return structuredErrors;
    }

    /**
     * Records an error in both legacy {@link #typeDiagnostics()} and {@link #structuredErrors()}.
     */
    void recordError(org.babblelang.diagnostics.Diagnostic diagnostic) {
        if (diagnostic == null) {
            return;
        }
        org.babblelang.diagnostics.Diagnostic normalized =
                sourceName != null ? diagnostic.withDefaultSourceName(sourceName) : diagnostic;
        structuredErrors.add(normalized);
        SourceSpan sp = normalized.primarySpan();
        typeDiagnostics.add(
                new Warning(
                        normalized.message(),
                        sp.hasLocation() ? sp.line() : 0,
                        sp.hasColumn() ? sp.column() : -1));
    }

    void setResultType(String type) {
        resultType = type;
    }

    /** The static type of the file's last statement, or null for an empty file (BIP004 §9). */
    public String resultType() {
        return resultType;
    }

    // --- AST shape & predicate helpers ---

    public static boolean isDefValue(AstExpr.Def def, AstNode expr) {
        return def != null && def.value() != null && def.value() == expr;
    }

    /**
     * Parsed components of an indexed assignment target {@code recv.at(i0, ...)} ({@code
     * BIP077-D4}, {@code BIP108-D6}).
     */
    public record IndexedAssignTarget(AstExpr receiver, List<AstExpr> indices, AstExpr.Call call) {
        public AstExpr index() {
            return indices.getFirst();
        }
    }

    /**
     * Extracts {@code recv.at(i0, ...)} when the LHS of {@code ctx} is a non-empty positional
     * {@code .at(...)} call (not safe-navigated {@code ?.at}), or {@code null} otherwise.
     */
    public static IndexedAssignTarget assignIndexTarget(AstExpr.Assign ctx) {
        if (ctx.lhs() instanceof AstExpr.Call call
                && call.callee() instanceof AstExpr.Select sel
                && !sel.safe()
                && "at".equals(sel.member())
                && !call.args().isEmpty()) {
            List<AstExpr> idxs = new ArrayList<>(call.args().size());
            for (AstExpr.CallArg arg : call.args()) {
                if (arg.spread() || arg.label() != null) {
                    return null;
                }
                idxs.add(arg.value());
            }
            return new IndexedAssignTarget(sel.target(), List.copyOf(idxs), call);
        }
        return null;
    }

    /**
     * True when the LHS of an assignment is a valid target ({@code x}, {@code expr.member}, or
     * {@code expr.at(idx)}, not {@code expr?.member}).
     */
    public static boolean isValidAssignTarget(AstExpr.Assign ctx) {
        return ctx.lhs() instanceof AstExpr.Ident
                || (ctx.lhs() instanceof AstExpr.Select sel && !sel.safe())
                || assignIndexTarget(ctx) != null;
    }

    /** Receiver expression of a qualified assignment ({@code expr.member = v}), or {@code null}. */
    public static AstExpr assignReceiver(AstExpr.Assign ctx) {
        return ctx.lhs() instanceof AstExpr.Select sel ? sel.target() : null;
    }

    /** Target name of a qualified ({@code expr.member = v}) or unqualified ({@code x = v}) LHS. */
    public static String assignName(AstExpr.Assign ctx) {
        if (ctx.lhs() instanceof AstExpr.Ident id) {
            return id.name();
        }
        if (ctx.lhs() instanceof AstExpr.Select sel) {
            return sel.member();
        }
        return null;
    }

    /** Span of the target name of an assignment. */
    public static SourceSpan assignSpan(AstExpr.Assign ctx) {
        if (ctx.lhs() instanceof AstExpr.Select sel) {
            return sel.memberSpan();
        }
        return ctx.lhs().span();
    }

    /** True when {@code node} is a parameter declaration in a class or function header. */
    public static boolean isParamDecl(AstNode node) {
        return node instanceof AstExpr.ClassParam || node instanceof AstExpr.Param;
    }

    /** Index of the variadic rest parameter in a function parameter list, or {@code -1}. */
    public static int restParamIndex(List<AstExpr.Param> params) {
        for (int i = 0; i < params.size(); i++) {
            if (params.get(i).restKind() != AstType.RestKind.NONE) {
                return i;
            }
        }
        return -1;
    }

    /** Index of the variadic rest parameter in a function-type parameter list, or {@code -1}. */
    public static int restParamIndex(AstType.FnTypeParams params) {
        List<AstType.FnTypeParam> list = params.params();
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).restKind() != AstType.RestKind.NONE) {
                return i;
            }
        }
        return -1;
    }

    /** Effective first keyword-only parameter index for a function or init header. */
    public static int keywordOnlyStart(List<AstExpr.Param> params, int explicitKwStart) {
        int rest = restParamIndex(params);
        if (rest >= 0) {
            return rest + 1;
        }
        return explicitKwStart >= 0 ? explicitKwStart : params.size();
    }

    /** Effective first keyword-only parameter index for a class/record header. */
    public static int keywordOnlyStart(AstExpr.ClassDef cls) {
        return cls.kwOnlyStart() >= 0 ? cls.kwOnlyStart() : cls.params().size();
    }

    /** Effective first keyword-only parameter index for a function type. */
    public static int keywordOnlyStart(AstType.FnTypeParams params) {
        int rest = restParamIndex(params);
        if (rest >= 0) {
            return rest + 1;
        }
        return params.kwOnlyStart() >= 0 ? params.kwOnlyStart() : params.params().size();
    }

    /** Whether a function or function-type parameter is variadic ({@code T...} / {@code T?...}). */
    public static boolean isParamRest(AstNode param) {
        if (param instanceof AstExpr.Param fp) {
            return fp.restKind() != AstType.RestKind.NONE;
        }
        if (param instanceof AstType.FnTypeParam ftp) {
            return ftp.restKind() != AstType.RestKind.NONE;
        }
        return false;
    }

    /** Whether a variadic parameter uses {@code ?...} (nullable elements). */
    public static boolean isParamRestNullable(AstNode param) {
        if (param instanceof AstExpr.Param fp) {
            return fp.restKind() == AstType.RestKind.OPTIONAL_VARIADIC;
        }
        if (param instanceof AstType.FnTypeParam ftp) {
            return ftp.restKind() == AstType.RestKind.OPTIONAL_VARIADIC;
        }
        return false;
    }

    public static List<AstType.TypeParam.Named> namedTypeParams(List<AstType.TypeParam> params) {
        if (params == null || params.isEmpty()) {
            return List.of();
        }
        List<AstType.TypeParam.Named> out = new ArrayList<>();
        for (AstType.TypeParam tp : params) {
            if (tp instanceof AstType.TypeParam.Named ntp) {
                out.add(ntp);
            }
        }
        return out;
    }

    public static List<AstType.TypeParam.Constraint> dimConstraintParams(
            List<AstType.TypeParam> params) {
        if (params == null || params.isEmpty()) {
            return List.of();
        }
        List<AstType.TypeParam.Constraint> out = new ArrayList<>();
        for (AstType.TypeParam tp : params) {
            if (tp instanceof AstType.TypeParam.Constraint dcp) {
                out.add(dcp);
            }
        }
        return out;
    }

    public static List<String> typeParamNames(List<AstType.TypeParam> params) {
        List<AstType.TypeParam.Named> named = namedTypeParams(params);
        if (named.isEmpty()) {
            return List.of();
        }
        List<String> names = new ArrayList<>(named.size());
        for (AstType.TypeParam.Named tp : named) {
            names.add(tp.name());
        }
        return names;
    }

    public static AstType typeParamBound(List<AstType.TypeParam> params, int index) {
        List<AstType.TypeParam.Named> named = namedTypeParams(params);
        return index >= 0 && index < named.size() ? named.get(index).bound() : null;
    }

    public static boolean isTypeParamVariadic(List<AstType.TypeParam> params, int index) {
        List<AstType.TypeParam.Named> named = namedTypeParams(params);
        return index >= 0 && index < named.size() && named.get(index).variadic();
    }

    public static AstType typeArgType(AstType.TypeArg ta) {
        return ta instanceof AstType.TypeArg.TypeOrDimRef r ? r.type() : null;
    }

    public static boolean isTypeArgPack(AstType.TypeArg ta) {
        return ta instanceof AstType.TypeArg.TypeOrDimRef r && r.pack();
    }

    /** Name of a class, function, or function-type parameter. */
    public static String paramName(AstNode param) {
        if (param instanceof AstExpr.ClassParam cp) {
            return cp.name();
        }
        if (param instanceof AstExpr.Param fp) {
            return fp.name();
        }
        if (param instanceof AstType.FnTypeParam ftp) {
            return ftp.name();
        }
        throw new IllegalArgumentException("Not a parameter node: " + param);
    }

    /** Name span of a class, function, or function-type parameter. */
    public static SourceSpan paramNameSpan(AstNode param) {
        if (param instanceof AstExpr.ClassParam cp) {
            return cp.nameSpan();
        }
        if (param instanceof AstExpr.Param fp) {
            return fp.nameSpan();
        }
        if (param instanceof AstType.FnTypeParam ftp) {
            return ftp.nameSpan();
        }
        throw new IllegalArgumentException("Not a parameter node: " + param);
    }

    /** Optional type annotation of a class, function, or function-type parameter. */
    public static AstType paramType(AstNode param) {
        if (param instanceof AstExpr.ClassParam cp) {
            return cp.type();
        }
        if (param instanceof AstExpr.Param fp) {
            return fp.type();
        }
        if (param instanceof AstType.FnTypeParam ftp) {
            return ftp.type();
        }
        throw new IllegalArgumentException("Not a parameter node: " + param);
    }

    /** Optional default value expression of a class or function parameter. */
    public static AstExpr paramDefault(AstNode param) {
        if (param instanceof AstExpr.ClassParam cp) {
            return cp.defaultValue();
        }
        if (param instanceof AstExpr.Param fp) {
            return fp.defaultValue();
        }
        return null;
    }

    /** Top-level {@link AstType.CapPrefix} of {@code type}, or {@code null}. */
    public static AstType.CapPrefix capPrefixOf(AstType type) {
        return type instanceof AstType.Qualified q ? q.cap() : null;
    }

    /** Strips a leading {@link AstType.Qualified} capability wrapper, if present. */
    public static AstType stripCapPrefix(AstType type) {
        return type instanceof AstType.Qualified q ? q.inner() : type;
    }

    /** Capability prefix on a parameter's type annotation, or {@code null}. */
    public static AstType.CapPrefix paramCapPrefix(AstNode param) {
        return capPrefixOf(paramType(param));
    }

    /** Resolves a {@link AstType.CapPrefix} in {@code pos}. */
    public static Capability resolveCapPrefix(AstType.CapPrefix cap, Capability.Position pos) {
        boolean explicitConst = cap != null && cap.isConst();
        boolean mut = cap != null && cap.isMut();
        boolean shared = cap != null && cap.isShared();
        boolean unique = cap != null && cap.isUnique();
        boolean borrowed = cap != null && cap.isBorrowed();
        return Capability.resolve(pos, explicitConst, mut, shared, unique, borrowed);
    }

    /**
     * Position of a field's type annotation: a {@code private} instance field may be {@code unique}
     * ({@code BIP109}), any other stored position may not.
     */
    public static Capability.Position fieldPosition(AstNode decl, boolean isStatic) {
        boolean isPrivate =
                (decl instanceof AstExpr.Def def && def.isPrivate())
                        || (decl instanceof AstExpr.ClassParam cp && cp.isPrivate());
        return isPrivate && !isStatic
                ? Capability.Position.PRIVATE_FIELD
                : Capability.Position.STORED;
    }

    /** True when a class parameter declares a member field ({@code def} or {@code var}). */
    public static boolean paramIsMember(AstNode param) {
        return param instanceof AstExpr.ClassParam cp && cp.hasBinding();
    }

    /**
     * True when a declaration ({@code Def}, {@code ClassParam}, or {@code Param}) is {@code var}.
     */
    public static boolean isVar(AstNode node) {
        if (node instanceof AstExpr.Def def) {
            return def.isVar();
        }
        if (node instanceof AstExpr.ClassParam cp) {
            return cp.isVar();
        }
        if (node instanceof AstExpr.Param fp) {
            return fp.isVar();
        }
        return false;
    }

    /** Canonical 13 contextual built-in type names ({@code BIP102-D1}). */
    public static final Set<String> BUILTIN_TYPE_NAMES =
            Set.of(
                    "list",
                    "set",
                    "sortedset",
                    "map",
                    "sortedmap",
                    "entry",
                    "array",
                    "slice",
                    "range",
                    "tuple",
                    "tensor",
                    "flagset",
                    "exception");

    /** Whether {@code name} is one of the 13 built-in type names ({@code BIP102-D1}). */
    public static boolean isBuiltinTypeName(String name) {
        return name != null && BUILTIN_TYPE_NAMES.contains(name);
    }

    /**
     * Whether {@code name} is one of the 11 built-in expression-position factory names ({@code
     * BIP102-D1}, {@code BIP102-D2}): all {@link #isBuiltinTypeName} except {@code range} and
     * {@code slice}.
     */
    public static boolean isBuiltinFactoryName(String name) {
        return isBuiltinTypeName(name) && !"range".equals(name) && !"slice".equals(name);
    }

    /** Whether {@code simple} names a built-in core type keyword rather than a user identifier. */
    public static boolean isCoreTypeKeyword(AstType.Simple simple) {
        if (simple.isCoreScalar()) {
            return true;
        }
        if (simple.path().size() != 1) {
            return false;
        }
        String name = simple.path().getFirst();
        return isBuiltinTypeName(name) || "any".equals(name) || "void".equals(name);
    }

    /**
     * Unwraps a type that names a single non-nullable nominal type (ignoring capability qualifiers
     * and non-nullable grouping parentheses), or returns {@code null}.
     */
    public static AstType.Simple simpleType(AstType type) {
        AstType cur = type;
        while (cur != null) {
            if (cur instanceof AstType.Qualified q) {
                cur = q.inner();
            } else if (cur instanceof AstType.Paren p) {
                if (p.nullMod() == AstType.NullMod.NULLABLE) {
                    return null;
                }
                cur = p.inner();
            } else if (cur instanceof AstType.Simple s) {
                return s.nullMod() == AstType.NullMod.NULLABLE ? null : s;
            } else {
                return null;
            }
        }
        return null;
    }

    /** The name a function literal or class expression is defined with, or null if anonymous. */
    public String definedName(AstNode expression) {
        if (parent(expression) instanceof AstExpr.Def def && def.value() == expression) {
            return def.name();
        }
        return null;
    }

    public static boolean isExplicitVoidReturn(AstExpr.Fn function) {
        return CallableTyper.isExplicitVoidReturn(function);
    }

    public String functionName(AstExpr.Fn function) {
        AstNode cur = function;
        while (parent(cur) instanceof AstExpr.Overload ov) {
            cur = ov;
        }
        return definedName(cur);
    }

    /** Resolves {@code name} at {@code occurrence} to determine whether the binding is final. */
    public boolean isFinalName(AstNode occurrence, String name) {
        if (pass == null) {
            return org.babblelang.runtime.jvm.Implicits.isImplicit(name);
        }
        ScopeNode scope = enclosingScopeOf(occurrence);
        for (ScopeNode s = scope; s != null; s = s.parent) {
            AstNode decl = s.names.get(name);
            if (decl != null) {
                return !isVar(decl);
            }
        }
        return org.babblelang.runtime.jvm.Implicits.isImplicit(name);
    }

    /**
     * Whether {@code name} at {@code occurrence} is guaranteed initialized before the current file
     * executes (prelude implicit or cleanly completed earlier REPL input).
     */
    public boolean isDefinitelyDefinedFromSessionOrPrelude(AstNode occurrence, String name) {
        if (pass == null) {
            return org.babblelang.runtime.jvm.Implicits.isImplicit(name);
        }
        ScopeNode scope = enclosingScopeOf(occurrence);
        for (ScopeNode s = scope; s != null; s = s.parent) {
            AstNode decl = s.names.get(name);
            if (decl != null) {
                if (s == pass.fileScope) {
                    return false;
                }
                return s.kind == ScopeNode.Kind.FILE && session != null && session.isCleanScope(s);
            }
        }
        return org.babblelang.runtime.jvm.Implicits.isImplicit(name);
    }

    /** Whether {@code name} at {@code occurrence} resolves directly to the current file scope. */
    public boolean resolvesToFileScope(AstNode occurrence, String name) {
        if (pass == null) {
            return false;
        }
        ScopeNode scope = enclosingScopeOf(occurrence);
        for (ScopeNode s = scope; s != null; s = s.parent) {
            AstNode decl = s.names.get(name);
            if (decl != null) {
                return s == pass.fileScope;
            }
        }
        return false;
    }

    boolean isNonCyclicModule(ModuleDescriptor imported) {
        ModuleDescriptor selfDesc = moduleInterface != null ? moduleInterface.descriptor() : null;
        return imported != null && imported.isTyped() && !imported.transitivelyDependsOn(selfDesc);
    }

    boolean isNonCyclicNonDynamicTarget(ModuleDescriptor imported) {
        return isNonCyclicModule(imported) && !imported.transitivelyHasDynamicImport();
    }

    boolean isNonCyclicModule(ModuleInterface imported) {
        return imported != null && isNonCyclicModule(imported.descriptor());
    }

    boolean isNonCyclicNonDynamicTarget(ModuleInterface imported) {
        return imported != null && isNonCyclicNonDynamicTarget(imported.descriptor());
    }

    /**
     * Whether {@code call} is a static {@code import("...")} that cannot transitively depend on the
     * current module ({@code BIP034-D6}).
     */
    public boolean isNonCyclicStaticImport(AstExpr.Call call) {
        if (pass == null || call == null) {
            return false;
        }
        ModuleInterface imported = pass.modules.get(call);
        if (imported != null) {
            return !transitivelyDependsOn(imported, moduleInterface);
        }
        if (call.callee() instanceof AstExpr.Ident id
                && "import".equals(id.name())
                && call.args().size() == 1) {
            AstExpr.CallArg arg = call.args().getFirst();
            if (arg.label() == null
                    && !arg.spread()
                    && arg.value() instanceof AstExpr.StringLit str
                    && resolveLexicalDecl(id, "import") == null) {
                return !org.babblelang.runtime.jvm.Module.isBabbleModulePath(str.value());
            }
        }
        return false;
    }

    private AstNode resolveLexicalDecl(AstNode occurrence, String name) {
        for (ScopeNode s = enclosingScopeOf(occurrence); s != null; s = s.parent) {
            AstNode decl = s.names.get(name);
            if (decl != null) {
                return decl;
            }
        }
        return null;
    }

    private ScopeNode enclosingScopeOf(AstNode node) {
        for (AstNode p = node; p != null; p = parent(p)) {
            ScopeNode sn = pass.scopeNodes.get(p);
            if (sn != null) {
                return sn;
            }
        }
        return pass.fileScope;
    }

    private static boolean transitivelyDependsOn(ModuleInterface start, ModuleInterface target) {
        if (start == null || target == null) {
            return false;
        }
        if (start == target) {
            return true;
        }
        java.util.ArrayDeque<ModuleInterface> work = new java.util.ArrayDeque<>();
        Set<ModuleInterface> visited = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        work.add(start);
        visited.add(start);
        while (!work.isEmpty()) {
            ModuleInterface cur = work.poll();
            for (ModuleInterface dep : cur.dependencies()) {
                if (dep == target) {
                    return true;
                }
                if (visited.add(dep)) {
                    work.add(dep);
                }
            }
        }
        return false;
    }
}
