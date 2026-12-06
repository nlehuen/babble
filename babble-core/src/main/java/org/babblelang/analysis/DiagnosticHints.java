package org.babblelang.analysis;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.common.SourceSpan;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.diagnostics.DiagnosticCode;
import org.babblelang.diagnostics.Levenshtein;
import org.babblelang.diagnostics.Severity;
import org.babblelang.parser.BabbleParser;

/**
 * Enriches front-end diagnostics with semantic {@link DiagnosticCode}s, exact expression {@link
 * SourceSpan}s, Levenshtein typo suggestions, and same-file or cross-module provenance secondary
 * spans ({@code BIP062-D13}).
 */
final class DiagnosticHints {
    private static final List<String> BUILTIN_TYPES =
            List.of(
                    "any", "bool", "byte", "char", "double", "float", "int", "long", "null",
                    "short", "string", "list", "set", "map", "array", "tuple", "range");

    private static final List<String> BUILTIN_NAMES =
            List.of(
                    "print",
                    "println",
                    "assert",
                    "import",
                    "same",
                    "classof",
                    "exception",
                    "true",
                    "false",
                    "null",
                    "int",
                    "long",
                    "double",
                    "float",
                    "byte",
                    "short",
                    "bool",
                    "char",
                    "string",
                    "list",
                    "set",
                    "map",
                    "array",
                    "tuple",
                    "range",
                    "move",
                    "freeze",
                    "clone");

    private DiagnosticHints() {}

    /** Builds an enriched structured {@link Diagnostic} for a type-checker error at an AST node. */
    static Diagnostic typeDiagnostic(String message, ParserRuleContext at, TypeChecker checker) {
        String sourceName = checker.pass.analysis.sourceName();
        SourceSpan span = AstSpans.of(sourceName, at);
        DiagnosticCode code = classify(message, Severity.ERROR);
        Diagnostic.Builder b = Diagnostic.error(code, message, span);

        if (code == DiagnosticCode.E0101 && message.startsWith("No such name: ")) {
            String missing = message.substring("No such name: ".length()).trim();
            suggestName(missing, at, checker, b);
        } else if (code == DiagnosticCode.E0203 && message.startsWith("Unknown type: ")) {
            String missing = message.substring("Unknown type: ".length()).trim();
            suggestType(missing, at, checker, b);
        } else if (code == DiagnosticCode.E0210 && message.startsWith("No such member: ")) {
            String missing = message.substring("No such member: ".length()).trim();
            suggestMember(missing, at, checker, b);
        } else if (code == DiagnosticCode.E0201) {
            attachTypeMismatchProvenance(at, checker, sourceName, b);
        } else if (code == DiagnosticCode.E0410) {
            attachMatchHelp(message, b);
        }

        return b.build();
    }

    /** Builds a structured {@link Diagnostic} from an AST-free {@link SourceSpan}. */
    static Diagnostic spanDiagnostic(
            String message, SourceSpan span, Severity severity, String defaultSourceName) {
        SourceSpan resolved =
                span != null
                        ? (span.sourceName() == null && defaultSourceName != null
                                ? span.withSourceName(defaultSourceName)
                                : span)
                        : SourceSpan.UNKNOWN;
        DiagnosticCode code = classify(message, severity);
        Diagnostic.Builder b =
                severity == Severity.WARNING
                        ? Diagnostic.warning(code, message, resolved)
                        : Diagnostic.error(code, message, resolved);
        if (code == DiagnosticCode.E0410) {
            attachMatchHelp(message, b);
        }
        return b.build();
    }

    /** Builds an enriched effect/capability diagnostic at an AST node. */
    static Diagnostic effectDiagnostic(String message, ParserRuleContext at, TypeChecker checker) {
        String sourceName = checker.pass.analysis.sourceName();
        SourceSpan span = AstSpans.of(sourceName, at);
        DiagnosticCode code = classify(message, Severity.ERROR);
        Diagnostic.Builder b = Diagnostic.error(code, message, span);
        if (code == DiagnosticCode.E0301
                || code == DiagnosticCode.E0302
                || code == DiagnosticCode.E0303
                || code == DiagnosticCode.E0307) {
            attachEnclosingCallableHeader(at, sourceName, b);
        }
        return b.build();
    }

    /**
     * Builds a structured scope/hierarchy error diagnostic for {@link BlockScopes}/{@link
     * TypeChecks}.
     */
    static Diagnostic scopeDiagnostic(
            DiagnosticCode code, String message, SourceSpan span, String help) {
        Diagnostic.Builder b = Diagnostic.error(code, message, span);
        if (help != null && !help.isEmpty()) {
            b.help(help);
        }
        return b.build();
    }

    private static void suggestName(
            String missing, ParserRuleContext at, TypeChecker checker, Diagnostic.Builder b) {
        Set<String> candidates = new LinkedHashSet<>(BUILTIN_NAMES);
        ScopeNode scope = checker.occurrenceScopeOf(at);
        while (scope != null) {
            candidates.addAll(scope.names.keySet());
            scope = scope.parent;
        }
        Levenshtein.suggest(missing, candidates)
                .ifPresent(s -> b.help("did you mean '" + s + "'?"));
    }

    private static void suggestType(
            String missing, ParserRuleContext at, TypeChecker checker, Diagnostic.Builder b) {
        Set<String> candidates = new LinkedHashSet<>(BUILTIN_TYPES);
        ScopeNode scope = checker.occurrenceScopeOf(at);
        while (scope != null) {
            candidates.addAll(scope.names.keySet());
            scope = scope.parent;
        }
        Levenshtein.suggest(missing, candidates)
                .ifPresent(s -> b.help("did you mean '" + s + "'?"));
    }

    private static void suggestMember(
            String missing, ParserRuleContext at, TypeChecker checker, Diagnostic.Builder b) {
        if (!(at instanceof BabbleParser.SelectorContext sel) || sel.nonOrExpr() == null) {
            return;
        }
        Type recvType = checker.walk.types.get(sel.nonOrExpr());
        Set<String> candidates = new LinkedHashSet<>();
        if (recvType instanceof Type.Instance inst && inst.descriptor() != null) {
            candidates.addAll(inst.descriptor().members.keySet());
        } else if (recvType instanceof Type.Module mod && mod.module() != null) {
            candidates.addAll(mod.module().exports());
        } else if (recvType instanceof Type.ClassValue ct && ct.descriptor() != null) {
            candidates.addAll(ct.descriptor().statics.keySet());
        }
        Levenshtein.suggest(missing, candidates)
                .ifPresent(s -> b.help("did you mean '" + s + "'?"));
    }

    private static void attachTypeMismatchProvenance(
            ParserRuleContext at, TypeChecker checker, String sourceName, Diagnostic.Builder b) {
        ParserRuleContext parent = ScopeAnalysis.parent(at);
        if (parent instanceof BabbleParser.DefExpressionContext def && def.type() != null) {
            SourceSpan declSpan = AstSpans.of(sourceName, def.type());
            if (declSpan.hasLocation() && !declSpan.equals(AstSpans.of(sourceName, at))) {
                b.secondary(declSpan, "expected type declared here");
            }
            return;
        }
        if (parent instanceof BabbleParser.AssignExpressionContext assign
                && ScopeAnalysis.unwrap(at) == ScopeAnalysis.unwrap(assign.value)) {
            String name = ScopeAnalysis.assignName(assign);
            if (name != null && ScopeAnalysis.assignReceiver(assign) == null) {
                ScopeNode scope = checker.occurrenceScopeOf(assign);
                if (scope != null
                        && checker.resolveName(assign, name, scope)
                                instanceof ParserRuleContext decl
                        && checker.inFile(decl)) {
                    SourceSpan declSpan = AstSpans.of(sourceName, decl);
                    if (declSpan.hasLocation() && declSpan.line() != at.getStart().getLine()) {
                        b.secondary(declSpan, "'" + name + "' declared here");
                    }
                }
            }
            return;
        }
        // Check cross-module call target provenance when argument mismatches a module export.
        ParserRuleContext cur = parent;
        while (cur != null && !(cur instanceof BabbleParser.CallContext)) {
            if (cur instanceof BabbleParser.BlockContext) {
                break;
            }
            cur = cur.getParent();
        }
        if (cur instanceof BabbleParser.CallContext call
                && call.nonOrExpr() instanceof BabbleParser.SelectorContext sel
                && sel.nonOrExpr() != null) {
            Type recvType = checker.walk.types.get(sel.nonOrExpr());
            String memberName = ScopeAnalysis.selectorName(sel);
            if (recvType instanceof Type.Module mod) {
                for (ModuleInterface mi : checker.pass.analysis.importedModules()) {
                    if (mi != null && mi.descriptor() == mod.module() && mi.summary() != null) {
                        SourceSpan exportSpan = mi.summary().exportSpan(memberName);
                        if (exportSpan != null && exportSpan.hasLocation()) {
                            b.secondary(exportSpan, "'" + memberName + "' declared here");
                        }
                        break;
                    }
                }
            } else if (recvType instanceof Type.Instance inst && inst.descriptor() != null) {
                SourceSpan memberSpan = findMemberSpan(inst.descriptor(), memberName, checker);
                if (memberSpan != null && memberSpan.hasLocation()) {
                    b.secondary(memberSpan, "'" + memberName + "' declared here");
                }
            }
        }
    }

    private static SourceSpan findMemberSpan(
            TypeDescriptor desc, String memberName, TypeChecker checker) {
        TypeNode node = checker.pass.typeNode(desc);
        if (node != null && node.members.containsKey(memberName)) {
            TypeNode.Member m = node.members.get(memberName);
            if (m.declaration != null && checker.inFile(m.declaration)) {
                return AstSpans.of(checker.pass.analysis.sourceName(), m.declaration);
            }
        }
        for (ModuleInterface mi : checker.pass.analysis.importedModules()) {
            if (mi != null && mi.summary() != null) {
                SourceSpan sp = mi.summary().memberSpan(desc, memberName);
                if (sp != null && sp.hasLocation()) {
                    return sp;
                }
            }
        }
        return null;
    }

    private static void attachEnclosingCallableHeader(
            ParserRuleContext at, String sourceName, Diagnostic.Builder b) {
        ParserRuleContext cur = at != null ? at.getParent() : null;
        while (cur != null) {
            if (cur instanceof BabbleParser.FunctionLiteralContext fn) {
                SourceSpan header = AstSpans.of(sourceName, fn.getStart());
                if (header.hasLocation() && header.line() != at.getStart().getLine()) {
                    b.secondary(header, "enclosing function declared here");
                }
                return;
            }
            cur = cur.getParent();
        }
    }

    private static void attachMatchHelp(String message, Diagnostic.Builder b) {
        int idx = message.indexOf("missing ");
        if (idx >= 0) {
            String rest = message.substring(idx + "missing ".length()).trim();
            if (!rest.isEmpty()) {
                b.help("add a matching arm for " + rest + " or an 'else' branch");
            }
        }
    }

    /** Classifies any front-end diagnostic message into its semantic {@link DiagnosticCode}. */
    static DiagnosticCode classify(String message, Severity severity) {
        if (severity == Severity.WARNING) {
            if (message == null) {
                return DiagnosticCode.W0001;
            }
            if (message.contains("else") && message.contains("match")) {
                return DiagnosticCode.W0002;
            }
            if (message.contains("array")
                    && (message.contains("unchecked") || message.contains("erased"))) {
                return DiagnosticCode.W0003;
            }
            if (message.contains("always")
                    || message.contains("redundant null")
                    || message.contains("never null")) {
                return DiagnosticCode.W0004;
            }
            if (message.contains("catch")) {
                return DiagnosticCode.W0005;
            }
            return DiagnosticCode.W0001;
        }
        if (message == null) {
            return DiagnosticCode.E0201;
        }
        // Scope & declarations
        if (message.startsWith("No such name:")) {
            return DiagnosticCode.E0101;
        }
        if (message.startsWith("Name already defined:")
                || message.startsWith("Member already defined:")
                || message.startsWith("Duplicate ")) {
            return DiagnosticCode.E0102;
        }
        if (message.startsWith("Cannot assign to def:")
                || message.startsWith("Cannot assign to ")
                || message.startsWith("Cannot assign method:")) {
            return DiagnosticCode.E0103;
        }
        if (message.contains("outside a loop")
                || message.contains("outside a function")
                || message.contains("outside of a function")
                || message.contains("in a finally")
                || message.contains("return in ")) {
            return DiagnosticCode.E0104;
        }
        if (message.startsWith("Name used before definition:")) {
            return DiagnosticCode.E0105;
        }
        if (message.startsWith("this ") || message.startsWith("super ")) {
            return DiagnosticCode.E0106;
        }
        if (message.startsWith("Cannot import ") || message.startsWith("Dynamic import")) {
            return message.contains("WebAssembly") ? DiagnosticCode.E0503 : DiagnosticCode.E0110;
        }
        if (message.startsWith("Use import(")) {
            return DiagnosticCode.E0112;
        }
        if (message.startsWith("No such export:") || message.contains("export")) {
            return DiagnosticCode.E0111;
        }
        if (message.contains("extends itself")
                || message.contains("Cyclic")
                || message.contains("cycle")) {
            return DiagnosticCode.E0120;
        }
        if (message.contains("does not implement") || message.contains("conflicting default")) {
            return DiagnosticCode.E0121;
        }
        if (message.contains("No default ")
                || message.contains("has no default")
                || message.contains("implements needs")) {
            return DiagnosticCode.E0122;
        }
        if (message.contains("enum")
                && (message.contains("cannot")
                        || message.contains("must")
                        || message.contains("generated"))) {
            return DiagnosticCode.E0123;
        }
        if (message.contains("operator")) {
            return DiagnosticCode.E0124;
        }
        // Portability & axioms
        if (message.contains("WebAssembly") || message.contains("Wasm")) {
            if (message.contains("Java") || message.contains("java")) {
                return DiagnosticCode.E0502;
            }
            if (message.contains("import")) {
                return DiagnosticCode.E0503;
            }
            return DiagnosticCode.E0504;
        }
        if (message.contains("axiom") || message.contains("Axiom")) {
            return DiagnosticCode.E0501;
        }
        // Init & Match
        if (message.contains("not initialized")
                || message.contains("uninitialized")
                || message.contains("before initialization")) {
            return DiagnosticCode.E0401;
        }
        if (message.contains("already initialized")
                || message.contains("assigned more than once")) {
            return DiagnosticCode.E0402;
        }
        if (message.contains("this(")
                || message.contains("constructor delegation")
                || message.contains("init ")) {
            return DiagnosticCode.E0403;
        }
        if (message.contains("Non-exhaustive") || message.contains("non-exhaustive")) {
            return DiagnosticCode.E0410;
        }
        if (message.contains("Unreachable") || message.contains("unreachable")) {
            return DiagnosticCode.E0411;
        }
        if (message.contains("pattern") || message.contains("Pattern")) {
            return DiagnosticCode.E0412;
        }
        // Effects & capabilities
        if (message.contains("Top-level") && message.contains("io")) {
            return DiagnosticCode.E0310;
        }
        if (message.contains("io effect")
                || message.contains("performs io")
                || message.contains("requires io")
                || message.contains("pure function cannot call io")) {
            return DiagnosticCode.E0301;
        }
        if (message.contains("volatile")) {
            return DiagnosticCode.E0302;
        }
        if (message.contains("move")
                && (message.contains("after")
                        || message.contains("consumed")
                        || message.contains("already"))) {
            return DiagnosticCode.E0305;
        }
        if (message.contains("borrow") || message.contains("alias")) {
            return DiagnosticCode.E0306;
        }
        if (message.contains("shared")) {
            return DiagnosticCode.E0304;
        }
        if (message.contains("nothrow")) {
            return DiagnosticCode.E0307;
        }
        if (message.contains("TERMINATING")
                || message.contains("termination")
                || message.contains("forever")) {
            return DiagnosticCode.E0308;
        }
        if (message.contains("associative")
                || message.contains("commutative")
                || message.contains("idempotent")
                || message.contains("injective")
                || message.contains("monotone")) {
            return DiagnosticCode.E0309;
        }
        if (message.contains("frozen")) {
            return DiagnosticCode.E0313;
        }
        if (message.contains("mut")
                || message.contains("read-only")
                || message.contains("immutable")) {
            return DiagnosticCode.E0303;
        }
        // Types, generics, members, overloads
        if (message.startsWith("Missing type")) {
            return DiagnosticCode.E0202;
        }
        if (message.startsWith("Unknown type")) {
            return DiagnosticCode.E0203;
        }
        if (message.contains("type argument")
                && (message.contains("expected") || message.contains("expects"))) {
            return DiagnosticCode.E0204;
        }
        if (message.contains("bound") || message.contains("does not satisfy")) {
            return DiagnosticCode.E0205;
        }
        if (message.contains("Cannot infer type")) {
            return DiagnosticCode.E0206;
        }
        if (message.contains("Type alias") || message.contains("recursive type")) {
            return DiagnosticCode.E0207;
        }
        if (message.startsWith("Not a number") || message.startsWith("Cannot apply")) {
            return DiagnosticCode.E0208;
        }
        if (message.contains("tuple") || message.contains("variadic") || message.contains("pack")) {
            return DiagnosticCode.E0209;
        }
        if (message.startsWith("No such member:")) {
            return DiagnosticCode.E0210;
        }
        if (message.contains(" is private")) {
            return DiagnosticCode.E0211;
        }
        if (message.contains("nullable")
                || message.contains("may be null")
                || message.startsWith("Not nullable")) {
            return DiagnosticCode.E0212;
        }
        if (message.contains("Not callable")
                || message.contains("not callable")
                || message.contains("indexable")) {
            return DiagnosticCode.E0214;
        }
        if (message.contains("overload") || message.contains("Ambiguous")) {
            return DiagnosticCode.E0221;
        }
        if (message.contains("argument") || message.contains("parameter")) {
            return DiagnosticCode.E0220;
        }
        if (message.contains("spread") || message.contains("...")) {
            return DiagnosticCode.E0222;
        }
        if (message.contains(" is ") || message.contains(" as ")) {
            return DiagnosticCode.E0230;
        }
        if (message.contains("catch") || message.contains("throw")) {
            return DiagnosticCode.E0231;
        }
        return DiagnosticCode.E0201;
    }
}
