package org.babblelang.analysis;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.types.TypeDisplay;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstPattern;
import org.babblelang.ast.AstType;
import org.babblelang.common.SourceSpan;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.diagnostics.DiagnosticCode;
import org.babblelang.diagnostics.LabeledSpan;
import org.babblelang.diagnostics.Levenshtein;
import org.babblelang.diagnostics.Severity;

/**
 * Enriches front-end diagnostics with semantic {@link DiagnosticCode}s, exact expression {@link
 * SourceSpan}s, Levenshtein typo suggestions, and same-file or cross-module provenance secondary
 * spans ({@code BIP062-D13}).
 */
public final class DiagnosticHints {
    private static final List<String> BUILTIN_TYPES =
            List.of(
                    "any",
                    "bool",
                    "byte",
                    "char",
                    "double",
                    "float",
                    "int",
                    "long",
                    "null",
                    "short",
                    "float16",
                    "bfloat16",
                    "string",
                    "list",
                    "set",
                    "sortedset",
                    "map",
                    "sortedmap",
                    "entry",
                    "array",
                    "slice",
                    "tuple",
                    "tensor",
                    "range",
                    "flagset",
                    "exception");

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
                    "sortedset",
                    "map",
                    "sortedmap",
                    "entry",
                    "array",
                    "tuple",
                    "tensor",
                    "flagset",
                    "move",
                    "freeze",
                    "clone");

    /**
     * Public exports of {@code std/math} ({@code BIP101-D5}). Kept in sync with {@code std/math.ba}
     * by {@code DiagnosticHintsStdMathTestCase}.
     */
    private static final Set<String> STD_MATH_EXPORTS =
            Set.of(
                    "DOUBLE_MAX",
                    "E",
                    "FLOAT_MAX",
                    "HALF_PI",
                    "INFINITY",
                    "INT_MAX",
                    "INT_MIN",
                    "LONG_MAX",
                    "LONG_MIN",
                    "NAN",
                    "NEG_INFINITY",
                    "PI",
                    "SQRT2",
                    "TAU",
                    "U32_MAX",
                    "abs",
                    "acos",
                    "alignUp",
                    "angleDiff",
                    "approxEqual",
                    "asin",
                    "atan",
                    "atan2",
                    "bilerp",
                    "bitCount",
                    "bitLength",
                    "bitsToDouble",
                    "bitsToFloat",
                    "cbrt",
                    "ceil",
                    "ceilDiv",
                    "clamp",
                    "compareUnsigned",
                    "copySign",
                    "cos",
                    "cosh",
                    "doubleToBits",
                    "doubleToRawBits",
                    "exp",
                    "expm1",
                    "fastExp",
                    "floatToBits",
                    "floatToRawBits",
                    "floor",
                    "floorDiv",
                    "floorMod",
                    "fma",
                    "fract",
                    "highestBit",
                    "hypot",
                    "isFinite",
                    "isInfinite",
                    "isNaN",
                    "isPowerOfTwo",
                    "leadingZeros",
                    "lerp",
                    "log",
                    "log10",
                    "log1p",
                    "log2",
                    "max",
                    "min",
                    "nextPowerOfTwo",
                    "pow",
                    "rint",
                    "rotateLeft",
                    "rotateRight",
                    "round",
                    "rsqrt",
                    "saturate",
                    "signum",
                    "sin",
                    "sinh",
                    "smootherstep",
                    "smoothstep",
                    "sqrt",
                    "tan",
                    "tanh",
                    "toDegrees",
                    "toRadians",
                    "trailingZeros",
                    "trunc",
                    "wrapAngle",
                    "wrapAnglePositive");

    /** Returns the unmodifiable set of {@code std/math} exports recognized for {@code E0101}. */
    public static Set<String> stdMathExports() {
        return STD_MATH_EXPORTS;
    }

    private DiagnosticHints() {}

    /** Builds an enriched structured {@link Diagnostic} for a type-checker error at an AST node. */
    static Diagnostic typeDiagnostic(String message, AstNode at, TypeChecker checker) {
        String sourceName = checker.pass.analysis.sourceName();
        SourceSpan span =
                at instanceof org.babblelang.ast.AstPattern.DefDestrPattern.DefRecord rp
                                && message.startsWith("No such name:")
                        ? AstSpans.of(sourceName, rp.targetSpan())
                        : at instanceof AstExpr.Def def
                                        && message.startsWith("Built-in type name '")
                                ? AstSpans.of(sourceName, def.nameSpan())
                                : AstSpans.of(sourceName, at);
        DiagnosticCode code = classify(message, Severity.ERROR);
        Diagnostic.Builder b = Diagnostic.error(code, message, span);

        if (code == DiagnosticCode.E0101) {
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
            attachNullableGenericMismatchHint(message, at, checker, b);
        } else if (code == DiagnosticCode.E0212 && message.startsWith("Not nullable: ")) {
            attachNotNullableGenericHint(at, checker, b);
        } else if (code == DiagnosticCode.E0212
                && message.startsWith("Not a scope: ")
                && at instanceof AstExpr.Select select) {
            attachPrimitiveMemberHint(select, checker, b);
        } else if (code == DiagnosticCode.E0410) {
            attachMatchHelp(message, b);
        } else if (code == DiagnosticCode.E0238 && message.startsWith("Integer out of range: ")) {
            String raw = message.substring("Integer out of range: ".length()).trim();
            boolean neg = raw.startsWith("-");
            String unsigned = neg ? raw.substring(1) : raw;
            if (org.babblelang.parser.NumericLiterals.fitsInLong(unsigned, neg)) {
                b.help("append 'L' for a 64-bit long literal: " + raw + "L");
            }
        }
        if (code == DiagnosticCode.E0214 || message.endsWith(" is not generic")) {
            attachShadowedBuiltinFactoryHint(at, checker, sourceName, b);
        }

        return b.build();
    }

    private static void attachShadowedBuiltinFactoryHint(
            AstNode at, TypeChecker checker, String sourceName, Diagnostic.Builder b) {
        AstExpr.Ident id = null;
        if (at instanceof AstExpr.Call call) {
            AstExpr callee = call.callee();
            while (callee instanceof AstExpr.TypeApply ta) {
                callee = ta.target();
            }
            if (callee instanceof AstExpr.Ident ident) {
                id = ident;
            }
        } else if (at instanceof AstType.TypeArgs
                && checker.parent(at) instanceof AstExpr.TypeApply ta
                && ta.target() instanceof AstExpr.Ident ident) {
            id = ident;
        }
        if (id == null || !ScopeAnalysis.isBuiltinFactoryName(id.name())) {
            return;
        }
        ScopeNode scope = checker.occurrenceScopeOf(id);
        if (scope == null) {
            return;
        }
        Object decl = TypeChecker.resolveName(id, id.name(), scope);
        if (!(decl instanceof AstNode declNode)) {
            return;
        }
        SourceSpan declSpan = AstSpans.of(sourceName, declNameSpan(declNode));
        if (checker.inFile(declNode) && declSpan.hasLocation()) {
            b.secondary(declSpan, "'" + id.name() + "' defined here");
        }
        b.note("'" + id.name() + "' hides the built-in '" + id.name() + "' factory in this scope");
    }

    private static SourceSpan declNameSpan(AstNode declNode) {
        return switch (declNode) {
            case AstExpr.Def d -> d.nameSpan();
            case AstExpr.Param p -> p.nameSpan();
            case AstExpr.ClassParam cp -> cp.nameSpan();
            case AstExpr.For f -> f.nameSpan();
            case AstExpr.CatchClause cc -> cc.nameSpan();
            case AstPattern.Binding pb -> pb.nameSpan();
            case AstExpr.ElseClause ec -> ec.bindingSpan();
            case AstPattern.DefTupleElem.Bind tb -> tb.nameSpan();
            case AstPattern.DefRecordElem.Bind rb -> rb.nameSpan();
            case AstPattern.RestPattern rp -> rp.bindingSpan();
            default -> declNode.span();
        };
    }

    /** Builds a structured {@link Diagnostic} from an AST-free {@link SourceSpan}. */
    static Diagnostic spanDiagnostic(
            String message, SourceSpan span, Severity severity, String defaultSourceName) {
        return spanDiagnostic(message, span, severity, defaultSourceName, null);
    }

    /** As above, with an optional {@code help:} line. */
    static Diagnostic spanDiagnostic(
            String message,
            SourceSpan span,
            Severity severity,
            String defaultSourceName,
            String help) {
        return spanDiagnostic(message, span, severity, defaultSourceName, null, null, help);
    }

    /** As above, with optional secondary spans, notes, and a {@code help:} line. */
    static Diagnostic spanDiagnostic(
            String message,
            SourceSpan span,
            Severity severity,
            String defaultSourceName,
            List<LabeledSpan> secondary,
            List<String> notes,
            String help) {
        SourceSpan resolved =
                span.sourceName() == null && defaultSourceName != null
                        ? span.withSourceName(defaultSourceName)
                        : span;
        DiagnosticCode code = classify(message, severity);
        Diagnostic.Builder b =
                severity == Severity.WARNING
                        ? Diagnostic.warning(code, message, resolved)
                        : Diagnostic.error(code, message, resolved);
        if (secondary != null) {
            for (LabeledSpan ls : secondary) {
                if (ls != null && ls.span() != null && ls.span().hasLocation()) {
                    SourceSpan secSpan =
                            ls.span().sourceName() == null && defaultSourceName != null
                                    ? ls.span().withSourceName(defaultSourceName)
                                    : ls.span();
                    b.secondary(secSpan, ls.label());
                }
            }
        }
        if (notes != null) {
            for (String note : notes) {
                if (note != null && !note.isEmpty()) {
                    b.note(note);
                }
            }
        }
        if (code == DiagnosticCode.E0410) {
            attachMatchHelp(message, b);
        }
        if (help != null) {
            b.help(help);
        }
        return b.build();
    }

    /**
     * When {@code type} is a non-nullable generic whose type arguments include a nullable type
     * (e.g. {@code list of long?} written where {@code list? of long} was intended, {@code
     * BIP099-D7}), returns a targeted {@code help:} suggestion; otherwise {@code null}.
     */
    static String nullableGenericArgHint(Type type) {
        if (type == null || type == Type.ERROR || Type.containsNull(type)) {
            return null;
        }
        String kind;
        List<Type> args;
        List<org.babblelang.analysis.model.Capability> caps;
        switch (type) {
            case Type.CoreCollection cc when !cc.typeArguments().isEmpty() -> {
                kind = cc.kind();
                args = cc.typeArguments();
                caps = cc.typeArgCapabilities();
            }
            case Type.Array arr -> {
                kind = "array";
                args = List.of(arr.element());
                caps = List.of(arr.elementCapability());
            }
            case Type.Slice sl -> {
                kind = "slice";
                args = List.of(sl.element());
                caps = List.of(sl.elementCapability());
            }
            case InstanceType inst when !inst.typeArguments().isEmpty() -> {
                kind = inst.descriptor().name;
                args = inst.typeArguments();
                caps = inst.typeArgCapabilities();
            }
            case JavaInstanceType ji when !ji.typeArguments().isEmpty() -> {
                kind = TypeDisplay.display(new JavaInstanceType(ji.type(), List.of()));
                args = ji.typeArguments();
                caps = ji.typeArgCapabilities();
            }
            default -> {
                return null;
            }
        }
        boolean hasNullableArg = false;
        List<Type> stripped = new java.util.ArrayList<>(args.size());
        for (Type arg : args) {
            if (arg != Type.NULL && Type.containsNull(arg)) {
                hasNullableArg = true;
                stripped.add(Type.withoutNull(arg));
            } else {
                stripped.add(arg);
            }
        }
        if (!hasNullableArg) {
            return null;
        }
        Type suggestedBase =
                switch (type) {
                    case Type.CoreCollection cc ->
                            new Type.CoreCollection(cc.kind(), stripped, caps);
                    case Type.Array arr ->
                            new Type.Array(stripped.getFirst(), arr.elementCapability());
                    case Type.Slice sl ->
                            new Type.Slice(stripped.getFirst(), sl.elementCapability());
                    case InstanceType inst ->
                            new InstanceType(
                                    inst.descriptor(), stripped, caps, inst.dimRefinements());
                    case JavaInstanceType ji -> new JavaInstanceType(ji.type(), stripped, caps);
                    default -> type;
                };
        String actualDisp = TypeDisplay.display(type);
        String suggestedDisp = TypeDisplay.display(Type.nullable(suggestedBase));
        return "'"
                + actualDisp
                + "' is a non-nullable "
                + kind
                + " of nullable elements; did you mean '"
                + suggestedDisp
                + "' (a nullable "
                + kind
                + ")?";
    }

    private static void attachNotNullableGenericHint(
            AstNode at, TypeChecker checker, Diagnostic.Builder b) {
        Type targetType = null;
        if (at instanceof AstExpr.Select sel) {
            targetType = checker.walk.types.get(sel.target());
        } else if (at instanceof AstExpr.NullCoalesce nc) {
            targetType = checker.walk.types.get(nc.left());
        }
        String hint = nullableGenericArgHint(targetType);
        if (hint != null) {
            b.help(hint);
        }
    }

    /** The conversion that replaces each {@code java.lang} wrapper method a primitive lacks. */
    private static final Map<String, String> PRIMITIVE_CONVERSIONS =
            Map.of(
                    "byteValue", "byte",
                    "shortValue", "short",
                    "intValue", "int",
                    "longValue", "long",
                    "floatValue", "float",
                    "doubleValue", "double",
                    "booleanValue", "bool",
                    "charValue", "char",
                    "toString", "string");

    /**
     * Says why {@code x} is not a scope when it is a primitive ({@code BIP011-D5}), and which
     * conversion to write instead of a wrapper method such as {@code intValue}.
     */
    private static void attachPrimitiveMemberHint(
            AstExpr.Select select, TypeChecker checker, Diagnostic.Builder b) {
        Type receiver = checker.walk.types.get(select.target());
        if (receiver == null || !Type.isPrimitiveScalar(receiver)) {
            return;
        }
        String type = Type.unrefined(receiver).toString();
        String article = type.equals("int") ? "an " : "a ";
        b.primaryLabel(article + type + " has no member '" + select.member() + "'");
        String conversion = PRIMITIVE_CONVERSIONS.get(select.member());
        if (type.equals(conversion)) {
            b.help("remove '." + select.member() + "()': the value is already " + article + type);
        } else if (conversion != null) {
            b.help("write '" + conversion + "(x)' instead of 'x." + select.member() + "()'");
        }
    }

    private static void attachNullableGenericMismatchHint(
            String message, AstNode at, TypeChecker checker, Diagnostic.Builder b) {
        if (!message.endsWith(", got null")) {
            return;
        }
        Type expected = null;
        AstNode p = checker.parent(at);
        if (p instanceof AstExpr.Def def && def.typeAnnotation() != null) {
            expected = checker.annotator.declaredType(def);
        } else if (p instanceof AstExpr.Return) {
            AstExpr.Fn fn = checker.enclosingFunction(p);
            expected = fn != null ? checker.callableTyper.expectedReturnType(fn) : null;
        } else if (p instanceof AstExpr.Block) {
            AstExpr.Fn fn = checker.enclosingFunction(at);
            if (fn != null && fn.body() == p) {
                expected = checker.callableTyper.expectedReturnType(fn);
            }
        }
        String hint = nullableGenericArgHint(expected);
        if (hint != null) {
            b.help(hint);
        }
    }

    /** Builds an enriched effect/capability diagnostic at an AST node. */
    static Diagnostic effectDiagnostic(String message, AstNode at, TypeChecker checker) {
        String sourceName = checker.pass.analysis.sourceName();
        SourceSpan span =
                at instanceof org.babblelang.ast.AstPattern.DefDestrPattern.DefRecord rp
                                && message.startsWith("No such name:")
                        ? AstSpans.of(sourceName, rp.targetSpan())
                        : at instanceof AstExpr.Def def
                                        && message.startsWith("Built-in type name '")
                                ? AstSpans.of(sourceName, def.nameSpan())
                                : AstSpans.of(sourceName, at);
        DiagnosticCode code = classify(message, Severity.ERROR);
        Diagnostic.Builder b = Diagnostic.error(code, message, span);
        if (code == DiagnosticCode.E0301
                || code == DiagnosticCode.E0302
                || code == DiagnosticCode.E0303
                || code == DiagnosticCode.E0307) {
            attachEnclosingCallableHeader(at, checker, sourceName, b);
        }
        return b.build();
    }

    private static void suggestName(
            String missing, AstNode at, TypeChecker checker, Diagnostic.Builder b) {
        if (STD_MATH_EXPORTS.contains(missing)) {
            b.help(
                    "'"
                            + missing
                            + "' is in std/math; add 'def math = import(\"std/math\")' and use"
                            + " 'math."
                            + missing
                            + "'");
            return;
        }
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
            String missing, AstNode at, TypeChecker checker, Diagnostic.Builder b) {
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
            String missing, AstNode at, TypeChecker checker, Diagnostic.Builder b) {
        if (!(at instanceof AstExpr.Select sel)) {
            return;
        }
        Type recvType = checker.walk.types.get(sel.target());
        Set<String> candidates = new LinkedHashSet<>();
        if (recvType instanceof InstanceType inst && inst.descriptor() != null) {
            candidates.addAll(inst.descriptor().members.keySet());
        } else if (recvType instanceof Type.ClassValue ct && ct.descriptor() != null) {
            candidates.addAll(ct.descriptor().statics.keySet());
        }
        Levenshtein.suggest(missing, candidates)
                .ifPresent(s -> b.help("did you mean '" + s + "'?"));
    }

    private static void attachTypeMismatchProvenance(
            AstNode at, TypeChecker checker, String sourceName, Diagnostic.Builder b) {
        AstNode parent = checker.parent(at);
        if (parent instanceof AstExpr.Def def && def.typeAnnotation() != null) {
            SourceSpan declSpan = AstSpans.of(sourceName, def.typeAnnotation());
            if (declSpan.hasLocation() && !declSpan.equals(AstSpans.of(sourceName, at))) {
                b.secondary(declSpan, "expected type declared here");
            }
            return;
        }
        if (parent instanceof AstExpr.Assign assign && at == assign.value()) {
            String name = ScopeAnalysis.assignName(assign);
            if (name != null && ScopeAnalysis.assignReceiver(assign) == null) {
                ScopeNode scope = checker.occurrenceScopeOf(assign);
                if (scope != null
                        && TypeChecker.resolveName(assign, name, scope) instanceof AstNode decl
                        && checker.inFile(decl)) {
                    SourceSpan declSpan = AstSpans.of(sourceName, decl);
                    if (declSpan.hasLocation() && declSpan.line() != at.line()) {
                        b.secondary(declSpan, "'" + name + "' declared here");
                    }
                }
            }
            return;
        }
        // Check cross-module call target provenance when argument mismatches a module export.
        AstNode cur = parent;
        while (cur != null && !(cur instanceof AstExpr.Call)) {
            if (cur instanceof AstExpr.Block) {
                break;
            }
            cur = checker.parent(cur);
        }
        if (cur instanceof AstExpr.Call call && call.callee() instanceof AstExpr.Select sel) {
            Type recvType = checker.walk.types.get(sel.target());
            String memberName = sel.member();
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
            } else if (recvType instanceof InstanceType inst && inst.descriptor() != null) {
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
            AstNode at, TypeChecker checker, String sourceName, Diagnostic.Builder b) {
        AstNode cur = checker.parent(at);
        while (cur != null) {
            if (cur instanceof AstExpr.Fn fn) {
                SourceSpan fnSpan = AstSpans.of(sourceName, fn);
                SourceSpan header = SourceSpan.point(sourceName, fnSpan.line(), fnSpan.column());
                if (header.hasLocation() && header.line() != at.line()) {
                    b.secondary(header, "enclosing function declared here");
                }
                return;
            }
            cur = checker.parent(cur);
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

    private static boolean containsAny(String s, String... needles) {
        for (String n : needles) {
            if (s.contains(n)) {
                return true;
            }
        }
        return false;
    }

    private static boolean startsWithAny(String s, String... prefixes) {
        for (String p : prefixes) {
            if (s.startsWith(p)) {
                return true;
            }
        }
        return false;
    }

    /** Classifies any front-end diagnostic message into its semantic {@link DiagnosticCode}. */
    public static DiagnosticCode classify(String message, Severity severity) {
        if (message == null) {
            return severity == Severity.WARNING ? DiagnosticCode.W0001 : DiagnosticCode.E0201;
        }
        if (severity == Severity.WARNING) {
            if (message.contains("else") && message.contains("match")) {
                return DiagnosticCode.W0002;
            }
            if (message.contains("Unchecked cast")) {
                return DiagnosticCode.W0003;
            }
            if (containsAny(
                    message,
                    "Redundant cast",
                    "Redundant non-null assertion",
                    "Redundant type test",
                    "Impossible type test",
                    "Redundant size comparison:",
                    "Impossible size comparison:",
                    "Redundant move(",
                    "Redundant freeze(",
                    "always",
                    "never null")) {
                return DiagnosticCode.W0004;
            }
            if (message.contains("catch")) {
                return DiagnosticCode.W0005;
            }
            if (message.startsWith("Ambiguous list.remove")) {
                return DiagnosticCode.W0006;
            }
            if (startsWithAny(message, "Duplicate map key", "Duplicate set element")) {
                return DiagnosticCode.W0007;
            }
            if (message.startsWith("Negative integer zero")) {
                return DiagnosticCode.W0008;
            }
            if (message.startsWith("Floating-point literal ")) {
                return DiagnosticCode.W0009;
            }
            if (message.startsWith("Expression of type int ")) {
                return DiagnosticCode.W0010;
            }
            if (startsWithAny(
                    message,
                    "Bitwise AND with 0",
                    "Impossible bitmask comparison:",
                    "Operator '^' is bitwise XOR")) {
                return DiagnosticCode.W0011;
            }
            if (message.startsWith("Add explicit parentheses")) {
                return DiagnosticCode.W0012;
            }
            if (startsWithAny(
                    message, "Self-comparison ", "Identical operands ", "Self-assignment ")) {
                return DiagnosticCode.W0013;
            }
            if (startsWithAny(
                    message, "Duplicate if/else branches:", "Duplicate adjacent match arms:")) {
                return DiagnosticCode.W0014;
            }
            if (startsWithAny(
                    message,
                    "Unreachable statement",
                    "Throwing an exception from a 'finally'",
                    "Empty 'catch' block")) {
                return DiagnosticCode.W0015;
            }
            if (startsWithAny(
                    message,
                    "Unused local variable ",
                    "Unused loop variable ",
                    "Unused catch variable ",
                    "Unused pattern variable ",
                    "Unused parameter ",
                    "Unused private field ")) {
                return DiagnosticCode.W0016;
            }
            if (startsWithAny(message, "Variable '", "Collection or builder '", "Private field '")
                    && containsAny(message, "never read", "never read or returned")) {
                return DiagnosticCode.W0017;
            }
            if (containsAny(message, "is never reassigned:")) {
                return DiagnosticCode.W0018;
            }
            if (startsWithAny(
                    message,
                    "Unused import ",
                    "Unused function ",
                    "Unused private method ",
                    "Unused type declaration ",
                    "Unused type alias ")) {
                return DiagnosticCode.W0019;
            }
            if (message.startsWith("Type parameter '") && message.contains(" shadows ")) {
                return DiagnosticCode.W0021;
            }
            if (message.startsWith("Field '") && message.contains(" hides ")) {
                return DiagnosticCode.W0022;
            }
            if (startsWithAny(message, "Arguments '", "Chaining constructor parameter '")) {
                return DiagnosticCode.W0023;
            }
            if (startsWithAny(message, "Unused type parameter ", "Type parameter '")) {
                return DiagnosticCode.W0020;
            }
            return DiagnosticCode.W0001;
        }
        if (message.startsWith("Autograd type error:")) {
            return DiagnosticCode.E0246;
        }
        if (message.startsWith("Autograd differentiability error:")) {
            return DiagnosticCode.E0247;
        }
        if ((message.startsWith("Exported declaration '")
                        || message.startsWith("Exported sealed interface "))
                && message.contains("exposes non-exported")) {
            return DiagnosticCode.E0125;
        }
        if (message.contains("bidirectional Unicode control character")) {
            return DiagnosticCode.E0005;
        }
        if (message.startsWith("Comparison with NaN")) {
            return DiagnosticCode.E0236;
        }
        if (message.startsWith("Shift distance ")) {
            return DiagnosticCode.E0237;
        }
        if (startsWithAny(
                message,
                "Out-of-range comparison:",
                "Constant integer overflow",
                "Integer out of range:",
                "Out of long range:",
                "Out of byte range:",
                "Out of short range:")) {
            return DiagnosticCode.E0238;
        }
        if (startsWithAny(
                message, "Incompatible equality comparison:", "Impossible null comparison:")) {
            return DiagnosticCode.E0234;
        }
        if (startsWithAny(
                        message,
                        "Incompatible element type for ",
                        "Incompatible key type for ",
                        "Incompatible value type for ")
                || message.startsWith("Modifying collection with itself")) {
            return DiagnosticCode.E0235;
        }
        // Callability, generic target, and unambiguous name/scope errors before substring
        // heuristics
        if (startsWithAny(message, "this ", "super ")) {
            return DiagnosticCode.E0106;
        }
        if (message.contains("not callable")) {
            return DiagnosticCode.E0214;
        }
        if (message.endsWith(" is not generic")) {
            return DiagnosticCode.E0230;
        }
        if (message.startsWith("No such name:")) {
            return DiagnosticCode.E0101;
        }
        if (message.startsWith("Unknown type")) {
            return DiagnosticCode.E0203;
        }
        if (message.startsWith("No such member:") || message.contains("is not a member of")) {
            return DiagnosticCode.E0210;
        }
        if (message.startsWith("Name already defined:")) {
            return DiagnosticCode.E0102;
        }
        if (startsWithAny(
                message,
                "Cannot assign to def:",
                "Cannot assign method:",
                "Cannot assign to expression")) {
            return DiagnosticCode.E0103;
        }
        if (message.startsWith("Name used before definition:")) {
            return DiagnosticCode.E0105;
        }
        if (startsWithAny(message, "Built-in type name '", "Cannot redefine built-in type")) {
            return DiagnosticCode.E0107;
        }
        // Scope & declarations
        if (message.contains("closed built-in type:")) {
            return DiagnosticCode.E0122;
        }
        if (message.startsWith("Spread ")
                || containsAny(message, "spread", "pack expansion ...", "?...")) {
            return DiagnosticCode.E0222;
        }
        if (containsAny(message, "tuple", "variadic", "pack")) {
            return DiagnosticCode.E0209;
        }
        if (message.startsWith("Duplicate ")) {
            return DiagnosticCode.E0102;
        }
        if (message.startsWith("Cannot assign to def field:")) {
            return DiagnosticCode.E0402;
        }
        if (containsAny(
                message,
                "outside of a loop",
                "outside of a function",
                "from a finally",
                "out of a finally",
                "return in ",
                "recurse ")) {
            return DiagnosticCode.E0104;
        }
        if (message.startsWith("Keyword '")
                && message.contains("cannot be used as a local variable name")) {
            return DiagnosticCode.E0126;
        }
        if (startsWithAny(
                message,
                "Definition in a while test:",
                "Unnamed discard ",
                "Member cannot be named '_'",
                "Type parameter cannot be named '_'",
                "Type alias cannot be named '_'",
                "Keyword-only parameter cannot be unnamed '_'",
                "Unnamed parallel branch ")) {
            return DiagnosticCode.E0107;
        }
        if (containsAny(
                message,
                "Cannot export a var",
                "Cannot export unnamed discard",
                "export is only allowed")) {
            return DiagnosticCode.E0109;
        }
        if (startsWithAny(message, "Cannot import ", "Dynamic import")) {
            return DiagnosticCode.E0110;
        }
        if (message.startsWith("Use import(")) {
            return DiagnosticCode.E0112;
        }
        if (message.startsWith("No such export:")
                || (message.contains("export") && !message.startsWith("Cannot freeze "))) {
            return DiagnosticCode.E0111;
        }
        if (message.contains("constructor delegation")) {
            return DiagnosticCode.E0403;
        }
        if (containsAny(message, "extends itself", "cycle")) {
            return DiagnosticCode.E0120;
        }
        if (containsAny(message, "sealed interface", "closed built-in type:")) {
            return DiagnosticCode.E0122;
        }
        if (containsAny(message, "does not implement", "cannot implement", " cannot override ")) {
            return DiagnosticCode.E0121;
        }
        if (containsAny(
                message, "No default ", "has no default", "implements needs", "Ambiguous super")) {
            return DiagnosticCode.E0122;
        }
        if (message.contains("Enum ") || (message.contains("enum") && message.contains("cannot"))) {
            return DiagnosticCode.E0123;
        }
        if (message.contains("operator") || message.startsWith("Operator ")) {
            return DiagnosticCode.E0124;
        }
        if (message.contains("nothrow") && containsAny(message, "violates", "guarantee")) {
            return DiagnosticCode.E0307;
        }
        // Axioms
        if (containsAny(message, "axiom", "Axiom")) {
            return DiagnosticCode.E0501;
        }
        // Init & Match
        if (containsAny(message, "may not be initialized", "before initialization")) {
            return DiagnosticCode.E0401;
        }
        if (containsAny(message, "this(", "init ")) {
            return DiagnosticCode.E0403;
        }
        if (containsAny(message, "Non-exhaustive", "non-exhaustive")) {
            return DiagnosticCode.E0410;
        }
        if (containsAny(message, "Unreachable", "unreachable")) {
            return DiagnosticCode.E0411;
        }
        if (containsAny(message, "pattern", "Pattern")) {
            return DiagnosticCode.E0412;
        }
        // Type aliases (before borrow/alias check)
        if (containsAny(message, "Type alias", "type alias")) {
            return DiagnosticCode.E0207;
        }
        // Effects & capabilities
        if (startsWithAny(
                message, "Unused pure expression", "Dead exception:", "Unused constructed ")) {
            return DiagnosticCode.E0314;
        }
        // Before the effect words, which the quoted source of an argument may contain.
        if (message.startsWith("Exclusivity error: mut target")) {
            return DiagnosticCode.E0306;
        }
        if (containsAny(message, "violates pure", "mark function as io")) {
            return DiagnosticCode.E0301;
        }
        if (containsAny(message, "volatile", "deterministic")) {
            return DiagnosticCode.E0302;
        }
        if (message.contains("move") && containsAny(message, "already", "moved")) {
            return DiagnosticCode.E0305;
        }
        if (containsAny(message, "borrow", "alias")) {
            return DiagnosticCode.E0306;
        }
        if (message.contains("Cannot assign to field") && message.contains("shared")) {
            return DiagnosticCode.E0313;
        }
        if (message.contains("shared")
                && containsAny(message, "capture", "escape", "requires a receiver")) {
            return DiagnosticCode.E0304;
        }
        if (message.contains("nothrow")) {
            return DiagnosticCode.E0307;
        }
        if (message.contains("forever")) {
            return DiagnosticCode.E0308;
        }
        if (containsAny(
                message, "associative", "commutative", "idempotent", "injective", "monotone")) {
            return DiagnosticCode.E0309;
        }
        if (startsWithAny(
                message, "Callback passed to ", "Callback adapted to ", "Callback stored in ")) {
            return DiagnosticCode.E0311;
        }
        if (containsAny(message, "Effect", "effect")
                || (message.startsWith("Type error: expected ")
                        && containsAny(message, ", got io ", ", got volatile ", ", got mut "))) {
            return DiagnosticCode.E0311;
        }
        if (containsAny(
                message,
                "unique",
                "capability",
                "shared",
                "Cannot use read-only ",
                " on read-only ")) {
            return DiagnosticCode.E0312;
        }
        if (containsAny(message, "Value members are read-only", "Cannot assign final field")) {
            return DiagnosticCode.E0213;
        }
        if (startsWithAny(
                message,
                "Path-dependent dimension ",
                "Dimension path ",
                "Cannot use 'this' in dimension",
                "Cannot select dimension field ",
                "No such dimension field ",
                "No such field for dim refinement ",
                "Duplicate dim refinement ",
                "Dim refinement ",
                "Positional type arguments must come before named dim refinements")) {
            return DiagnosticCode.E0244;
        }
        if (startsWithAny(
                message,
                "Dependent argument ",
                "Forward or cyclic dependent parameter reference:",
                "Local dimension cannot escape inside invariant type:")) {
            return DiagnosticCode.E0245;
        }
        // "permute" is a method name, not a mutability error
        if (message.replace("permute", "").contains("mut")) {
            return DiagnosticCode.E0303;
        }
        // Types, generics, members, overloads
        if (containsAny(message, "cannot infer type", "Cannot infer type")) {
            return DiagnosticCode.E0206;
        }
        if (message.startsWith("Missing type")) {
            return DiagnosticCode.E0202;
        }
        if (message.contains("type argument") && message.contains("expected")) {
            return DiagnosticCode.E0204;
        }
        if (startsWithAny(
                message,
                "Cannot mix float16 and bfloat16",
                "Float16 literal overflows",
                "Invalid tensor dtype:",
                "Tensor dtype mismatch:")) {
            return DiagnosticCode.E0242;
        }
        if (startsWithAny(
                message,
                "Axis label mismatch:",
                "Missing axis label:",
                "Duplicate axis label in tensor shape:",
                "Unknown axis label:")) {
            return DiagnosticCode.E0241;
        }
        if (startsWithAny(
                message,
                "Dimension mismatch:",
                "Tensor rank mismatch:",
                "Tensor shape mismatch:",
                "Tensor reshape element-count mismatch:",
                "Array rank mismatch:",
                "Array shape mismatch:",
                "Slice rank mismatch:",
                "Slice shape mismatch",
                "permute expects ",
                "reshapeView element-count mismatch:",
                "reshapeView target shape must have rank >= 1",
                "Sequence pattern destructuring requires a 1-D array",
                "Cannot broadcast tensor shape",
                "Invalid relabel:",
                "Negative tensor dimension:",
                "Division by zero in tensor dimension",
                "At most one shape spread",
                "tensor requires at least a dtype argument:",
                "Cannot unify distinct dyn dimensions")) {
            return DiagnosticCode.E0240;
        }
        if (startsWithAny(
                message,
                "Dimension constraint failed:",
                "Dimension equality constraint",
                "Expected dimension argument",
                "Expected shape argument",
                "Expected dim parameter",
                "Shape parameter ",
                "Unknown dimension")) {
            return DiagnosticCode.E0243;
        }
        if (message.startsWith("Cannot reassign dim parameter:")) {
            return DiagnosticCode.E0103;
        }
        if (startsWithAny(
                message,
                "Tensor is immutable and cannot be mut:",
                "Unique var field must be nullable:")) {
            return DiagnosticCode.E0312;
        }
        if (startsWithAny(
                message,
                "Empty scalar bound:",
                "Empty discrete range:",
                "Invalid scalar bound:",
                "Scalar bounds ",
                "Array index out of bounds:",
                "Slice index out of bounds:",
                "Tensor index out of bounds:",
                "Slice range out of bounds:",
                "Slice range step must be > 0",
                "Reversed range is not allowed in slice")) {
            return DiagnosticCode.E0239;
        }
        if (containsAny(message, "bound", "does not satisfy")) {
            return DiagnosticCode.E0205;
        }
        if (startsWithAny(message, "Not a number", "Cannot apply")) {
            return DiagnosticCode.E0208;
        }
        if (message.contains(" is private")) {
            return DiagnosticCode.E0211;
        }
        if (message.contains("nullable") || message.startsWith("Not a scope:")) {
            return DiagnosticCode.E0212;
        }
        if (message.startsWith("Ambiguous overloads of ")) {
            return DiagnosticCode.E0108;
        }
        if (containsAny(message, "overload", "Ambiguous")) {
            return DiagnosticCode.E0221;
        }
        if (containsAny(message, "spread", "...")) {
            return DiagnosticCode.E0222;
        }
        if (containsAny(message, " is ", " as ", "Cannot cast", "Cannot test")) {
            return DiagnosticCode.E0230;
        }
        if (containsAny(message, "argument", "parameter")) {
            return DiagnosticCode.E0220;
        }
        if (containsAny(message, "catch", "throw")) {
            return DiagnosticCode.E0231;
        }
        if (containsAny(message, "range", "array") || message.startsWith("Not comparable:")) {
            return DiagnosticCode.E0232;
        }
        if (containsAny(message, "Java", "expected java.")) {
            return DiagnosticCode.E0233;
        }
        return DiagnosticCode.E0201;
    }
}
