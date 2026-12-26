package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.babblelang.analysis.model.ModuleDescriptor;
import org.babblelang.parser.BabbleLexer;
import org.babblelang.parser.BabbleParser;

/**
 * Root analysis record for a file: declared scope names, exports, diagnostics, session/module
 * links, and four focused sub-views ({@link #lowering()}, {@link #calls()}, {@link #hierarchy()},
 * and {@link #effects()}) (BIP027-D3).
 */
public final class ScopeAnalysis {
    private static final String[] NONE = new String[0];
    private static final boolean[] NO_FINALS = new boolean[0];

    /** A warning or diagnostic, at a line, and at a column (from 1) when it has one, else -1. */
    public record Warning(String message, int line, int column) {}

    private final Map<ParserRuleContext, String[]> declared = new IdentityHashMap<>();
    private final Map<ParserRuleContext, boolean[]> declaredFinals = new IdentityHashMap<>();
    private final Set<String> exports = new LinkedHashSet<>();
    private final List<Warning> warnings = new ArrayList<>();
    private final List<Warning> typeDiagnostics = new ArrayList<>();
    private final List<org.babblelang.diagnostics.Diagnostic> structuredWarnings =
            new ArrayList<>();
    private final List<org.babblelang.diagnostics.Diagnostic> structuredErrors = new ArrayList<>();
    private String sourceName;
    private boolean importLoadFailed;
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

    void setDeclared(ParserRuleContext owner, String[] names, boolean[] finals) {
        declared.put(owner, names);
        declaredFinals.put(owner, finals);
    }

    /**
     * The names defined in the scope that {@code owner} opens, which is the file, a function
     * literal or a block. Parameters are not included. Empty for a construct that opens no scope of
     * its own, and for class and interface bodies, whose defs are members rather than names.
     */
    public String[] declared(ParserRuleContext owner) {
        String[] names = declared.get(owner);
        return names != null ? names : NONE;
    }

    /**
     * Parallel finality flags for {@link #declared(ParserRuleContext)} ({@code true} for {@code
     * def}, {@code false} for {@code var}).
     */
    public boolean[] declaredFinals(ParserRuleContext owner) {
        boolean[] finals = declaredFinals.get(owner);
        return finals != null ? finals : NO_FINALS;
    }

    /**
     * Whether a block needs a namespace of its own: it is a scope, rather than the body of a
     * function, class or object, and it defines names. A block that defines nothing behaves the
     * same without one.
     */
    public boolean opensScope(BabbleParser.BlockContext block) {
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

    /** Structured warnings carrying full {@link org.babblelang.common.SourceSpan}s and codes. */
    public List<org.babblelang.diagnostics.Diagnostic> structuredWarnings() {
        return structuredWarnings;
    }

    /** Structured errors carrying full {@link org.babblelang.common.SourceSpan}s and codes. */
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
        org.babblelang.common.SourceSpan sp = normalized.primarySpan();
        typeDiagnostics.add(
                new Warning(
                        normalized.message(),
                        sp.hasLocation() ? sp.line() : 0,
                        sp.hasColumn() ? sp.column() : -1));
    }

    void setResultType(String type) {
        resultType = type;
    }

    /**
     * The static type of the file's last statement, as type diagnostics show it, or null for an
     * empty file: what {@code :type} shows in the interactive mode (BIP004 §9).
     */
    public String resultType() {
        return resultType;
    }

    /**
     * Unwraps transparent {@link BabbleParser.ValueExpressionContext} and {@link
     * BabbleParser.PlainNonOrExprContext} wrappers introduced by the {@code assignOrExpr} / {@code
     * nonOrExpr} grammar split ({@code BIP051-D21}).
     */
    public static ParserRuleContext unwrap(ParserRuleContext ctx) {
        ParserRuleContext cur = ctx;
        while (true) {
            if (cur instanceof BabbleParser.ValueExpressionContext v) {
                cur = v.assignOrExpr();
            } else if (cur instanceof BabbleParser.PlainNonOrExprContext p) {
                cur = p.nonOrExpr();
            } else {
                return cur;
            }
        }
    }

    /**
     * Semantic parent, skipping transparent {@link BabbleParser.ValueExpressionContext} and {@link
     * BabbleParser.PlainNonOrExprContext} wrappers.
     */
    public static ParserRuleContext parent(ParserRuleContext ctx) {
        if (ctx == null) {
            return null;
        }
        ParserRuleContext p = ctx.getParent();
        while (p instanceof BabbleParser.ValueExpressionContext
                || p instanceof BabbleParser.PlainNonOrExprContext) {
            p = p.getParent();
        }
        return p;
    }

    /** True when {@code expr} (ignoring {@code ValueExpressionContext}) is {@code def.value}. */
    public static boolean isDefValue(
            BabbleParser.DefExpressionContext def, ParserRuleContext expr) {
        return def != null && def.value != null && unwrap(def.value) == unwrap(expr);
    }

    /** Identifier terminal of an {@code ident} ({@code ID | IO}) context. */
    public static TerminalNode identTerminal(BabbleParser.IdentContext ctx) {
        if (ctx == null) {
            return null;
        }
        return ctx.ID() != null ? ctx.ID() : ctx.IO();
    }

    /**
     * Name selected by a qualified ({@code expr.memberName}) or unqualified ({@code ident})
     * selector.
     */
    public static String selectorName(BabbleParser.SelectorContext ctx) {
        return ctx.memberName() != null ? ctx.memberName().getText() : ctx.ident().getText();
    }

    /** Token of the name selected by a qualified or unqualified selector. */
    public static Token selectorToken(BabbleParser.SelectorContext ctx) {
        return ctx.memberName() != null ? ctx.memberName().getStart() : ctx.ident().getStart();
    }

    /**
     * Parsed components of an indexed assignment target {@code recv.at(idx)} ({@code BIP077-D4}).
     */
    public record IndexedAssignTarget(
            ParserRuleContext receiver, ParserRuleContext index, BabbleParser.CallContext call) {}

    /**
     * Extracts {@code recv.at(idx)} when the LHS of {@code ctx} is a single-argument positional
     * {@code .at(idx)} call (not safe-navigated {@code ?.at}), or {@code null} otherwise.
     */
    public static IndexedAssignTarget assignIndexTarget(BabbleParser.AssignExpressionContext ctx) {
        if (unwrap(ctx.lhs) instanceof BabbleParser.CallContext call
                && call.nonOrExpr() instanceof BabbleParser.SelectorContext sel
                && sel.nonOrExpr() != null
                && sel.safe == null
                && "at".equals(selectorName(sel))) {
            List<BabbleParser.CallParameterContext> params = call.callParameters().callParameter();
            if (params.size() == 1
                    && params.get(0).spread == null
                    && params.get(0).memberName() == null) {
                return new IndexedAssignTarget(sel.nonOrExpr(), params.get(0).expression(), call);
            }
        }
        return null;
    }

    /**
     * True when the LHS of an assignment is a valid target ({@code x}, {@code expr.member}, or
     * {@code expr.at(idx)}, not {@code expr?.member}).
     */
    public static boolean isValidAssignTarget(BabbleParser.AssignExpressionContext ctx) {
        return (unwrap(ctx.lhs) instanceof BabbleParser.SelectorContext sel && sel.safe == null)
                || assignIndexTarget(ctx) != null;
    }

    /**
     * Receiver expression of a qualified assignment ({@code expr.member = v}), or {@code null} for
     * {@code x = v}.
     */
    public static ParserRuleContext assignReceiver(BabbleParser.AssignExpressionContext ctx) {
        return unwrap(ctx.lhs) instanceof BabbleParser.SelectorContext sel ? sel.nonOrExpr() : null;
    }

    /**
     * Target name of a qualified ({@code expr.member = v}) or unqualified ({@code x = v})
     * assignment.
     */
    public static String assignName(BabbleParser.AssignExpressionContext ctx) {
        return unwrap(ctx.lhs) instanceof BabbleParser.SelectorContext sel
                ? selectorName(sel)
                : null;
    }

    /** Token of the target name of an assignment. */
    public static Token assignToken(BabbleParser.AssignExpressionContext ctx) {
        return unwrap(ctx.lhs) instanceof BabbleParser.SelectorContext sel
                ? selectorToken(sel)
                : ctx.lhs.getStart();
    }

    /** True when {@code tree} is a parameter declaration in a class or function header. */
    public static boolean isParamDecl(ParseTree tree) {
        return tree instanceof BabbleParser.ClassParamContext
                || tree instanceof BabbleParser.FnParamContext;
    }

    /** Parameter declarations of a class expression (empty if omitted). */
    public static List<? extends ParserRuleContext> paramsOf(
            BabbleParser.ClassExpressionContext ctx) {
        return ctx.classParameters() == null ? List.of() : ctx.classParameters().classParam();
    }

    /** Index of the variadic rest parameter in a function parameter list, or {@code -1}. */
    public static int restParamIndex(BabbleParser.FnParametersContext ctx) {
        List<BabbleParser.FnParamContext> params = ctx.fnParam();
        for (int i = 0; i < params.size(); i++) {
            if (params.get(i).rest != null) {
                return i;
            }
        }
        return -1;
    }

    /** Index of the variadic rest parameter in a function-type parameter list, or {@code -1}. */
    public static int restParamIndex(BabbleParser.FnTypeParametersContext ctx) {
        List<BabbleParser.FnTypeParamContext> params = ctx.fnTypeParam();
        for (int i = 0; i < params.size(); i++) {
            if (params.get(i).rest != null) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Index of the first keyword-only parameter in a function parameter list (or total count if
     * none).
     */
    public static int keywordOnlyStart(BabbleParser.FnParametersContext ctx) {
        int rest = restParamIndex(ctx);
        if (rest >= 0) {
            return rest + 1;
        }
        int total = ctx.fnParam().size();
        return ctx.kwSep == null ? total : total - ctx.kwParam.size();
    }

    /**
     * Index of the first keyword-only parameter in a class parameter list (or total count if none).
     */
    public static int keywordOnlyStart(BabbleParser.ClassParametersContext ctx) {
        if (ctx == null) {
            return 0;
        }
        int total = ctx.classParam().size();
        return ctx.kwSep == null ? total : total - ctx.kwParam.size();
    }

    /**
     * Index of the first keyword-only parameter in a function-type parameter list (or total count
     * if none).
     */
    public static int keywordOnlyStart(BabbleParser.FnTypeParametersContext ctx) {
        int rest = restParamIndex(ctx);
        if (rest >= 0) {
            return rest + 1;
        }
        int total = ctx.fnTypeParam().size();
        return ctx.kwSep == null ? total : total - ctx.kwParam.size();
    }

    /** Whether a function or function-type parameter is variadic ({@code T...} / {@code T?...}). */
    public static boolean isParamRest(ParserRuleContext param) {
        if (param instanceof BabbleParser.FnParamContext fp) {
            return fp.rest != null;
        }
        if (param instanceof BabbleParser.FnTypeParamContext ftp) {
            return ftp.rest != null;
        }
        return false;
    }

    /**
     * Whether a variadic parameter's rest token is {@code ?...} (making the element type nullable).
     */
    public static boolean isParamRestNullable(ParserRuleContext param) {
        if (param instanceof BabbleParser.FnParamContext fp) {
            return fp.rest != null && fp.rest.getType() == BabbleLexer.Q_ELLIPSIS;
        }
        if (param instanceof BabbleParser.FnTypeParamContext ftp) {
            return ftp.rest != null && ftp.rest.getType() == BabbleLexer.Q_ELLIPSIS;
        }
        return false;
    }

    /** Whether a call argument is a spread ({@code ...e}). */
    public static boolean isSpread(BabbleParser.CallParameterContext arg) {
        return arg != null && arg.spread != null;
    }

    /**
     * Identifier terminals of a {@code typeParameters} clause (either bare {@code ID} or
     * parenthesized {@code typeParam} list).
     */
    public static List<BabbleParser.NamedTypeParamContext> namedTypeParams(
            BabbleParser.TypeParametersContext ctx) {
        if (ctx == null || ctx.ID() != null) {
            return List.of();
        }
        List<BabbleParser.NamedTypeParamContext> out = new ArrayList<>();
        for (BabbleParser.TypeParamContext tp : ctx.typeParam()) {
            if (tp instanceof BabbleParser.NamedTypeParamContext ntp) {
                out.add(ntp);
            }
        }
        return out;
    }

    public static List<BabbleParser.DimConstraintParamContext> dimConstraintParams(
            BabbleParser.TypeParametersContext ctx) {
        if (ctx == null || ctx.ID() != null) {
            return List.of();
        }
        List<BabbleParser.DimConstraintParamContext> out = new ArrayList<>();
        for (BabbleParser.TypeParamContext tp : ctx.typeParam()) {
            if (tp instanceof BabbleParser.DimConstraintParamContext dcp) {
                out.add(dcp);
            }
        }
        return out;
    }

    public static BabbleParser.TypeContext typeArgType(BabbleParser.TypeArgContext ta) {
        return ta instanceof BabbleParser.TypeOrDimRefArgContext r ? r.type() : null;
    }

    public static boolean isTypeArgPack(BabbleParser.TypeArgContext ta) {
        return ta instanceof BabbleParser.TypeOrDimRefArgContext r && r.pack != null;
    }

    public static List<TerminalNode> typeParamIds(BabbleParser.TypeParametersContext ctx) {
        if (ctx == null) {
            return List.of();
        }
        if (ctx.ID() != null) {
            return List.of(ctx.ID());
        }
        List<BabbleParser.NamedTypeParamContext> params = namedTypeParams(ctx);
        List<TerminalNode> ids = new ArrayList<>(params.size());
        for (BabbleParser.NamedTypeParamContext tp : params) {
            ids.add(tp.ID());
        }
        return ids;
    }

    /**
     * Optional upper-bound type context of the {@code index}-th parameter in {@code
     * typeParameters}, or null.
     */
    public static BabbleParser.TypeContext typeParamBound(
            BabbleParser.TypeParametersContext ctx, int index) {
        if (ctx == null || ctx.ID() != null) {
            return null;
        }
        List<BabbleParser.NamedTypeParamContext> params = namedTypeParams(ctx);
        return index >= 0 && index < params.size() ? params.get(index).type() : null;
    }

    /** Whether the {@code index}-th type parameter in {@code typeParameters} is variadic. */
    public static boolean isTypeParamVariadic(BabbleParser.TypeParametersContext ctx, int index) {
        if (ctx == null || ctx.ID() != null || index < 0) {
            return false;
        }
        List<BabbleParser.NamedTypeParamContext> params = namedTypeParams(ctx);
        return index < params.size() && params.get(index).rest != null;
    }

    /** Identifier terminal of a class, function, or function-type parameter. */
    public static TerminalNode paramId(ParserRuleContext param) {
        if (param instanceof BabbleParser.ClassParamContext cp) {
            return identTerminal(cp.ident());
        }
        if (param instanceof BabbleParser.FnParamContext fp) {
            return identTerminal(fp.ident());
        }
        if (param instanceof BabbleParser.FnTypeParamContext ftp) {
            return identTerminal(ftp.ident());
        }
        throw new IllegalArgumentException("Not a parameter context: " + param);
    }

    /** Optional type annotation of a class, function, or function-type parameter. */
    public static BabbleParser.TypeContext paramType(ParserRuleContext param) {
        if (param instanceof BabbleParser.ClassParamContext cp) {
            return cp.type();
        }
        if (param instanceof BabbleParser.FnParamContext fp) {
            return fp.type();
        }
        if (param instanceof BabbleParser.FnTypeParamContext ftp) {
            return ftp.type();
        }
        throw new IllegalArgumentException("Not a parameter context: " + param);
    }

    /**
     * Optional default value expression of a class or function parameter (null for function-type
     * parameters).
     */
    public static BabbleParser.ExpressionContext paramDefault(ParserRuleContext param) {
        if (param instanceof BabbleParser.ClassParamContext cp) {
            return cp.defaultValue;
        }
        if (param instanceof BabbleParser.FnParamContext fp) {
            return fp.defaultValue;
        }
        return null;
    }

    /**
     * Capability prefix on the type annotation of a class, function, or function-type parameter, or
     * {@code null} if unannotated or bare ({@code BIP053-D10}).
     */
    public static BabbleParser.CapPrefixContext paramCapPrefix(ParserRuleContext param) {
        BabbleParser.TypeContext tc = paramType(param);
        return tc != null ? tc.capPrefix() : null;
    }

    /**
     * Returns the resolved capability from a {@link BabbleParser.CapPrefixContext} in {@code pos}.
     */
    public static org.babblelang.analysis.model.Capability resolveCapPrefix(
            BabbleParser.CapPrefixContext cap,
            org.babblelang.analysis.model.Capability.Position pos) {
        boolean explicitConst = cap != null && cap.CONST() != null;
        boolean mut = cap != null && cap.MUT() != null;
        boolean shared = cap != null && cap.SHARED() != null;
        boolean unique = cap != null && cap.UNIQUE() != null;
        boolean borrowed = cap != null && cap.BORROWED() != null;
        return org.babblelang.analysis.model.Capability.resolve(
                pos, explicitConst, mut, shared, unique, borrowed);
    }

    /** True when a class parameter declares a member field ({@code def} or {@code var}). */
    public static boolean paramIsMember(ParserRuleContext param) {
        return param instanceof BabbleParser.ClassParamContext cp
                && (cp.DEF() != null || cp.VAR() != null);
    }

    /**
     * True when a declaration ({@code defExpression}, {@code classParam}, or {@code fnParam}) is
     * marked {@code var}.
     */
    public static boolean isVar(ParseTree tree) {
        if (tree instanceof BabbleParser.DefExpressionContext def) {
            return def.VAR() != null;
        }
        if (tree instanceof BabbleParser.ClassParamContext cp) {
            return cp.VAR() != null;
        }
        if (tree instanceof BabbleParser.FnParamContext fp) {
            return fp.VAR() != null;
        }
        return false;
    }

    /** Named argument label on a call parameter, or {@code null} if positional. */
    public static String callParamName(BabbleParser.CallParameterContext ctx) {
        return ctx.memberName() != null ? ctx.memberName().getText() : null;
    }

    /** Whether {@code ctx} begins with a core type keyword rather than a user identifier path. */
    public static boolean isCoreTypeKeyword(BabbleParser.SimpleTypeContext ctx) {
        return ctx.scalar != null || (ctx.typeName() != null && ctx.typeName().ident() == null);
    }

    /** Raw type head text of {@code ctx} (without bounds, type arguments, or nullability). */
    public static String simpleTypeNameText(BabbleParser.SimpleTypeContext ctx) {
        return ctx.scalar != null ? ctx.scalar.getText() : ctx.typeName().getText();
    }

    /**
     * Path segments of a {@code simpleType} ({@code coreTypeKeyword} or {@code ID ('.'
     * memberName)*}).
     */
    public static List<String> simpleTypePath(BabbleParser.SimpleTypeContext ctx) {
        if (ctx.scalar != null) {
            return List.of(ctx.scalar.getText());
        }
        BabbleParser.TypeNameContext name = ctx.typeName();
        if (name.ident() == null) {
            return List.of(name.getText());
        }
        List<String> path = new ArrayList<>();
        path.add(name.ident().getText());
        for (BabbleParser.MemberNameContext m : name.memberName()) {
            path.add(m.getText());
        }
        return path;
    }

    /**
     * The name a function literal or a class expression is defined with, for display, or null if it
     * is anonymous.
     */
    public static String definedName(ParserRuleContext expression) {
        if (parent(expression) instanceof BabbleParser.DefExpressionContext def
                && isDefValue(def, expression)) {
            return def.name.getText();
        }
        return null;
    }

    public static boolean isExplicitVoidReturn(BabbleParser.FunctionLiteralContext function) {
        return CallableTyper.isExplicitVoidReturn(function);
    }

    public static String functionName(BabbleParser.FunctionLiteralContext function) {
        ParserRuleContext cur = function;
        while (parent(cur) instanceof BabbleParser.OverloadExpressionContext ov) {
            cur = ov;
        }
        return definedName(cur);
    }

    /**
     * Unwraps a type that names a single nominal type (with optional grouping parentheses), or
     * returns {@code null} for unions, nullable types, function types, or {@code null}.
     */
    public static BabbleParser.SimpleTypeContext simpleType(BabbleParser.TypeContext type) {
        while (type != null) {
            if (type.unionType().intersectionType().size() != 1) {
                return null;
            }
            BabbleParser.IntersectionTypeContext inter = type.unionType().intersectionType(0);
            if (inter.nullableType().size() != 1) {
                return null;
            }
            BabbleParser.NullableTypeContext nullable = inter.nullableType(0);
            if (nullable instanceof BabbleParser.NonParenTypeContext nonParen) {
                if (nonParen.nonParenNullableType()
                        instanceof BabbleParser.NonParenSimpleContext nonParenSimple) {
                    BabbleParser.SimpleTypeContext simple = nonParenSimple.simpleType();
                    return simple.nullMod != null
                                    && simple.nullMod.getType() == BabbleLexer.QUESTION
                            ? null
                            : simple;
                }
                return null;
            }
            if (nullable instanceof BabbleParser.ParenTypeContext paren) {
                if (paren.nullMod != null && paren.nullMod.getType() == BabbleLexer.QUESTION) {
                    return null;
                }
                type = paren.type();
            } else {
                return null;
            }
        }
        return null;
    }

    /**
     * Resolves {@code name} at {@code occurrence} to determine whether the binding is immutable
     * ({@code def} / prelude implicit / parameter) for {@code BIP034-I3} HIR/MIR purity.
     */
    public boolean isFinalName(ParserRuleContext occurrence, String name) {
        if (pass == null) {
            return org.babblelang.runtime.jvm.Implicits.isImplicit(name);
        }
        ScopeNode scope = enclosingScopeOf(occurrence);
        for (ScopeNode s = scope; s != null; s = s.parent) {
            ParserRuleContext decl = s.names.get(name);
            if (decl != null) {
                return !isVar(decl);
            }
        }
        return org.babblelang.runtime.jvm.Implicits.isImplicit(name);
    }

    /**
     * Whether {@code name} at {@code occurrence} is guaranteed initialized before the current file
     * executes (either a prelude implicit or a binding from a cleanly completed earlier REPL
     * input).
     */
    public boolean isDefinitelyDefinedFromSessionOrPrelude(
            ParserRuleContext occurrence, String name) {
        if (pass == null) {
            return org.babblelang.runtime.jvm.Implicits.isImplicit(name);
        }
        ScopeNode scope = enclosingScopeOf(occurrence);
        for (ScopeNode s = scope; s != null; s = s.parent) {
            ParserRuleContext decl = s.names.get(name);
            if (decl != null) {
                if (s == pass.fileScope) {
                    return false;
                }
                return s.kind == ScopeNode.Kind.FILE && session != null && session.isCleanScope(s);
            }
        }
        return org.babblelang.runtime.jvm.Implicits.isImplicit(name);
    }

    /**
     * Whether {@code name} at {@code occurrence} resolves directly to the current file's top-level
     * scope.
     */
    public boolean resolvesToFileScope(ParserRuleContext occurrence, String name) {
        if (pass == null) {
            return false;
        }
        ScopeNode scope = enclosingScopeOf(occurrence);
        for (ScopeNode s = scope; s != null; s = s.parent) {
            ParserRuleContext decl = s.names.get(name);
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
     * Whether {@code call} is a static {@code import("...")} that cannot transitively depend on
     * (and therefore cannot invoke or observe callables of) the current module ({@code BIP034-D6}).
     */
    public boolean isNonCyclicStaticImport(BabbleParser.CallContext call) {
        if (pass == null || call == null) {
            return false;
        }
        ModuleInterface imported = pass.modules.get(call);
        if (imported != null) {
            return !transitivelyDependsOn(imported, moduleInterface);
        }
        // Static Java package import `import("java...")`: no Babble module code executes.
        if (call.nonOrExpr() instanceof BabbleParser.SelectorContext sel
                && sel.nonOrExpr() == null
                && "import".equals(selectorName(sel))
                && call.callParameters().callParameter().size() == 1) {
            BabbleParser.CallParameterContext arg = call.callParameters().callParameter(0);
            if (arg.memberName() == null
                    && arg.spread == null
                    && unwrap(arg.expression()) instanceof BabbleParser.StringContext string
                    && resolveLexicalDecl(sel, "import") == null) {
                // Only treat as Java package import when it did NOT resolve to a Babble module.
                String lit = org.babblelang.parser.StringLiterals.decode(string);
                return !org.babblelang.runtime.jvm.Module.isBabbleModulePath(lit);
            }
        }
        return false;
    }

    private ParserRuleContext resolveLexicalDecl(ParserRuleContext occurrence, String name) {
        for (ScopeNode s = enclosingScopeOf(occurrence); s != null; s = s.parent) {
            ParserRuleContext decl = s.names.get(name);
            if (decl != null) {
                return decl;
            }
        }
        return null;
    }

    private ScopeNode enclosingScopeOf(ParserRuleContext ctx) {
        for (ParserRuleContext p = ctx; p != null; p = p.getParent()) {
            ScopeNode node = pass.scopeNodes.get(p);
            if (node != null) {
                return node;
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
        Set<ModuleInterface> visited =
                java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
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
