package org.babblelang.diagnostics;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Permanent semantic diagnostic codes partitioned by subsystem ({@code BIP062-D11}).
 *
 * <p>Codes are never reused once assigned; retired codes are retained as {@code @Deprecated}.
 */
public enum DiagnosticCode {
    // ---------------------------------------------------------------- E0001–E0099: Lexer & Parser
    E0001(Severity.ERROR, DiagnosticCategory.LEX, "Unexpected character"),
    E0002(Severity.ERROR, DiagnosticCategory.LEX, "Unterminated literal or block comment"),
    E0003(Severity.ERROR, DiagnosticCategory.LEX, "Invalid escape sequence"),
    E0004(Severity.ERROR, DiagnosticCategory.LEX, "Malformed numeric literal"),
    E0005(Severity.ERROR, DiagnosticCategory.LEX, "Bidirectional Unicode control character"),
    E0006(Severity.ERROR, DiagnosticCategory.PARSE, "Non-associative operator chaining"),
    E0007(Severity.ERROR, DiagnosticCategory.LEX, "Leading zero on decimal literal"),
    E0008(Severity.ERROR, DiagnosticCategory.LEX, "Invalid Unicode code point escape"),
    E0010(Severity.ERROR, DiagnosticCategory.PARSE, "Unexpected token"),
    E0011(Severity.ERROR, DiagnosticCategory.PARSE, "Unclosed delimiter"),
    E0012(Severity.ERROR, DiagnosticCategory.PARSE, "Expected expression"),
    E0013(Severity.ERROR, DiagnosticCategory.PARSE, "Expected type annotation"),

    // ---------------------------------------------------------------- E0100–E0199: Scope, Modules,
    // Hierarchy
    E0101(Severity.ERROR, DiagnosticCategory.SCOPE, "Undefined name"),
    E0102(Severity.ERROR, DiagnosticCategory.SCOPE, "Duplicate declaration in scope"),
    E0103(Severity.ERROR, DiagnosticCategory.SCOPE, "Cannot reassign immutable def"),
    E0104(
            Severity.ERROR,
            DiagnosticCategory.SCOPE,
            "Control flow statement outside enclosing construct"),
    E0105(Severity.ERROR, DiagnosticCategory.SCOPE, "Name used before definition"),
    E0106(Severity.ERROR, DiagnosticCategory.SCOPE, "Invalid this or super reference"),
    E0107(Severity.ERROR, DiagnosticCategory.SCOPE, "Invalid declaration placement or modifier"),
    E0108(Severity.ERROR, DiagnosticCategory.SCOPE, "Invalid overload declaration"),
    E0109(Severity.ERROR, DiagnosticCategory.SCOPE, "Invalid export or visibility modifier"),
    E0110(Severity.ERROR, DiagnosticCategory.IMPORT, "Module not found or import failure"),
    E0111(Severity.ERROR, DiagnosticCategory.IMPORT, "No such export or invalid export assignment"),
    E0112(Severity.ERROR, DiagnosticCategory.IMPORT, "Invalid standard library import path"),
    E0120(Severity.ERROR, DiagnosticCategory.SCOPE, "Cyclic inheritance or module dependency"),
    E0121(
            Severity.ERROR,
            DiagnosticCategory.SCOPE,
            "Missing or conflicting interface implementation"),
    E0122(Severity.ERROR, DiagnosticCategory.SCOPE, "Invalid super call or superclass hierarchy"),
    E0123(Severity.ERROR, DiagnosticCategory.SCOPE, "Invalid enum or record declaration"),
    E0124(Severity.ERROR, DiagnosticCategory.SCOPE, "Invalid operator method declaration"),
    E0125(
            Severity.ERROR,
            DiagnosticCategory.SCOPE,
            "Exported signature exposes non-exported local type"),
    E0126(Severity.ERROR, DiagnosticCategory.SCOPE, "Keyword used as local variable name"),

    // ---------------------------------------------------------------- E0200–E0299: Types,
    // Generics, Members, Overloads
    E0201(Severity.ERROR, DiagnosticCategory.TYPE, "Type mismatch"),
    E0202(Severity.ERROR, DiagnosticCategory.TYPE, "Missing required type annotation"),
    E0203(Severity.ERROR, DiagnosticCategory.TYPE, "Unknown type name"),
    E0204(Severity.ERROR, DiagnosticCategory.TYPE, "Wrong number of type arguments"),
    E0205(Severity.ERROR, DiagnosticCategory.TYPE, "Type argument violates bound"),
    E0206(Severity.ERROR, DiagnosticCategory.TYPE, "Cannot infer type argument"),
    E0207(Severity.ERROR, DiagnosticCategory.TYPE, "Invalid type alias or recursive type"),
    E0208(Severity.ERROR, DiagnosticCategory.TYPE, "Invalid operator operand type"),
    E0209(Severity.ERROR, DiagnosticCategory.TYPE, "Invalid tuple or variadic type pack"),
    E0210(Severity.ERROR, DiagnosticCategory.TYPE, "No such member"),
    E0211(Severity.ERROR, DiagnosticCategory.TYPE, "Private member access"),
    E0212(Severity.ERROR, DiagnosticCategory.TYPE, "Nullable dereference or call"),
    E0213(Severity.ERROR, DiagnosticCategory.TYPE, "Cannot assign to read-only member"),
    E0214(Severity.ERROR, DiagnosticCategory.TYPE, "Value is not callable or indexable"),
    E0220(
            Severity.ERROR,
            DiagnosticCategory.OVERLOAD,
            "Wrong argument count or invalid named argument"),
    E0221(Severity.ERROR, DiagnosticCategory.OVERLOAD, "Ambiguous or unmatched overload"),
    E0222(Severity.ERROR, DiagnosticCategory.OVERLOAD, "Invalid spread argument"),
    E0230(Severity.ERROR, DiagnosticCategory.TYPE, "Invalid is or as type target"),
    E0231(Severity.ERROR, DiagnosticCategory.TYPE, "Invalid exception or catch type"),
    E0232(
            Severity.ERROR,
            DiagnosticCategory.TYPE,
            "Invalid collection, range, or array expression"),
    E0233(Severity.ERROR, DiagnosticCategory.TYPE, "Invalid Java interop usage"),
    E0234(
            Severity.ERROR,
            DiagnosticCategory.TYPE,
            "Incompatible equality or impossible null comparison"),
    E0235(
            Severity.ERROR,
            DiagnosticCategory.TYPE,
            "Incompatible collection lookup or self-modification"),
    E0236(Severity.ERROR, DiagnosticCategory.TYPE, "Comparison with NaN"),
    E0237(Severity.ERROR, DiagnosticCategory.TYPE, "Shift distance out of range"),
    E0238(
            Severity.ERROR,
            DiagnosticCategory.TYPE,
            "Out-of-range comparison or constant integer overflow"),
    E0239(Severity.ERROR, DiagnosticCategory.TYPE, "Invalid or empty scalar bound"),
    E0240(Severity.ERROR, DiagnosticCategory.TYPE, "Tensor shape, rank, or dimension mismatch"),
    E0241(Severity.ERROR, DiagnosticCategory.TYPE, "Tensor axis label mismatch or invalid label"),
    E0242(
            Severity.ERROR,
            DiagnosticCategory.TYPE,
            "Invalid tensor dtype or half-precision float operation"),
    E0243(
            Severity.ERROR,
            DiagnosticCategory.TYPE,
            "Invalid tensor dimension constraint or einsum specification"),
    E0244(
            Severity.ERROR,
            DiagnosticCategory.TYPE,
            "Invalid path-dependent dimension or dim refinement"),
    E0245(
            Severity.ERROR,
            DiagnosticCategory.TYPE,
            "Invalid dependent parameter or escaping local dimension"),
    E0246(
            Severity.ERROR,
            DiagnosticCategory.TYPE,
            "Invalid autograd parameter, loss, or tangent type"),
    E0247(
            Severity.ERROR,
            DiagnosticCategory.TYPE,
            "Non-differentiable call or effectful expression in autograd"),

    // ---------------------------------------------------------------- E0300–E0399: Effects,
    // Capabilities, Ownership, Termination
    E0301(Severity.ERROR, DiagnosticCategory.EFFECT, "io effect in pure context"),
    E0302(Severity.ERROR, DiagnosticCategory.EFFECT, "volatile effect in pure context"),
    E0303(Severity.ERROR, DiagnosticCategory.CAPABILITY, "Mutation of non-mut or read-only target"),
    E0304(Severity.ERROR, DiagnosticCategory.CAPABILITY, "shared capture or escape violation"),
    E0305(Severity.ERROR, DiagnosticCategory.CAPABILITY, "Use after move of unique value"),
    E0306(Severity.ERROR, DiagnosticCategory.CAPABILITY, "Aliasing or borrow-conflict violation"),
    E0307(Severity.ERROR, DiagnosticCategory.EFFECT, "nothrow function may throw"),
    E0308(Severity.ERROR, DiagnosticCategory.EFFECT, "Non-terminating recursion or loop"),
    E0309(Severity.ERROR, DiagnosticCategory.EFFECT, "Algebraic property contract violation"),
    E0310(Severity.ERROR, DiagnosticCategory.EFFECT, "Top-level io disallowed"),
    E0311(
            Severity.ERROR,
            DiagnosticCategory.EFFECT,
            "Effect contract mismatch in override or callback"),
    E0312(
            Severity.ERROR,
            DiagnosticCategory.CAPABILITY,
            "Invalid capability annotation or conversion"),
    E0313(Severity.ERROR, DiagnosticCategory.CAPABILITY, "Frozen or immutable value mutation"),
    E0314(
            Severity.ERROR,
            DiagnosticCategory.EFFECT,
            "Unused pure expression or unthrown exception"),

    // ---------------------------------------------------------------- E0400–E0499: Constructors
    // (init) & Pattern Matching (match)
    E0401(Severity.ERROR, DiagnosticCategory.INIT, "Uninitialized field in constructor"),
    E0402(
            Severity.ERROR,
            DiagnosticCategory.INIT,
            "Duplicate assignment to def field in constructor"),
    E0403(Severity.ERROR, DiagnosticCategory.INIT, "Invalid this access or constructor delegation"),
    E0410(Severity.ERROR, DiagnosticCategory.MATCH, "Non-exhaustive match expression"),
    E0411(Severity.ERROR, DiagnosticCategory.MATCH, "Unreachable match arm"),
    E0412(Severity.ERROR, DiagnosticCategory.MATCH, "Invalid match pattern"),

    // ---------------------------------------------------------------- E0500–E0599: Axioms,
    // Portability & Codegen
    E0501(Severity.ERROR, DiagnosticCategory.AXIOM, "Malformed or disallowed axiom declaration"),
    E0502(
            Severity.ERROR,
            DiagnosticCategory.PORTABILITY,
            "Java interop unsupported on WebAssembly target"),
    E0503(
            Severity.ERROR,
            DiagnosticCategory.PORTABILITY,
            "Dynamic import unsupported on WebAssembly target"),
    E0504(
            Severity.ERROR,
            DiagnosticCategory.PORTABILITY,
            "Feature unsupported on WebAssembly target"),
    E0510(Severity.ERROR, DiagnosticCategory.CODEGEN, "Code generation limit exceeded"),

    // ---------------------------------------------------------------- E0600–E0699: Runtime Errors
    E0601(Severity.ERROR, DiagnosticCategory.RUNTIME, "Integer division or modulo by zero"),
    E0602(Severity.ERROR, DiagnosticCategory.RUNTIME, "Null pointer or null unwrap failure"),
    E0603(Severity.ERROR, DiagnosticCategory.RUNTIME, "Index out of bounds or negative array size"),
    E0604(Severity.ERROR, DiagnosticCategory.RUNTIME, "Failed runtime cast or array store"),
    E0605(Severity.ERROR, DiagnosticCategory.RUNTIME, "Assertion failed"),
    E0606(Severity.ERROR, DiagnosticCategory.RUNTIME, "Uncaught thrown value"),
    E0607(Severity.ERROR, DiagnosticCategory.RUNTIME, "Runtime arithmetic or range error"),
    E0608(Severity.ERROR, DiagnosticCategory.RUNTIME, "Host Java exception across interop"),
    E0609(Severity.ERROR, DiagnosticCategory.RUNTIME, "Dynamic module import runtime failure"),
    E0610(Severity.ERROR, DiagnosticCategory.RUNTIME, "Stack overflow"),
    E0611(Severity.ERROR, DiagnosticCategory.RUNTIME, "Runtime tensor shape or dimension mismatch"),

    // ---------------------------------------------------------------- W0001–W0099: Warnings
    W0001(
            Severity.WARNING,
            DiagnosticCategory.SCOPE,
            "Redundant or ineffective declaration modifier"),
    W0002(Severity.WARNING, DiagnosticCategory.MATCH, "Redundant else arm in exhaustive match"),
    W0003(Severity.WARNING, DiagnosticCategory.TYPE, "Unchecked erased array cast or test"),
    W0004(
            Severity.WARNING,
            DiagnosticCategory.TYPE,
            "Redundant null check or always-true type test"),
    W0005(Severity.WARNING, DiagnosticCategory.TYPE, "Dead catch arm"),
    W0006(Severity.WARNING, DiagnosticCategory.OVERLOAD, "Ambiguous list.remove(int) call"),
    W0007(
            Severity.WARNING,
            DiagnosticCategory.TYPE,
            "Duplicate constant key or element in collection"),
    W0008(Severity.WARNING, DiagnosticCategory.LEX, "Negative integer zero literal"),
    W0009(Severity.WARNING, DiagnosticCategory.LEX, "Floating-point literal loses precision"),
    W0010(Severity.WARNING, DiagnosticCategory.TYPE, "int expression widened to long may overflow"),
    W0011(
            Severity.WARNING,
            DiagnosticCategory.TYPE,
            "Suspicious bitwise mask or XOR power expression"),
    W0012(
            Severity.WARNING,
            DiagnosticCategory.PARSE,
            "Ambiguous unparenthesized operator precedence"),
    W0013(
            Severity.WARNING,
            DiagnosticCategory.TYPE,
            "Self-comparison, identical binary operands, or self-assignment"),
    W0014(
            Severity.WARNING,
            DiagnosticCategory.MATCH,
            "Identical if/else branches or duplicate match arm bodies"),
    W0015(
            Severity.WARNING,
            DiagnosticCategory.EFFECT,
            "Unreachable statement, abrupt throw in finally, or empty catch"),
    W0016(
            Severity.WARNING,
            DiagnosticCategory.SCOPE,
            "Unused variable, parameter, or private field"),
    W0017(
            Severity.WARNING,
            DiagnosticCategory.SCOPE,
            "Variable or collection modified but never read"),
    W0018(
            Severity.WARNING,
            DiagnosticCategory.SCOPE,
            "Mutable var binding or private field never reassigned"),
    W0019(
            Severity.WARNING,
            DiagnosticCategory.SCOPE,
            "Unused private callable, local type, or import"),
    W0020(
            Severity.WARNING,
            DiagnosticCategory.TYPE,
            "Unused or return-only generic type parameter"),
    W0021(
            Severity.WARNING,
            DiagnosticCategory.SCOPE,
            "Type parameter shadows enclosing type parameter or nominal type"),
    W0022(Severity.WARNING, DiagnosticCategory.SCOPE, "Field hides inherited or enclosing field"),
    W0023(
            Severity.WARNING,
            DiagnosticCategory.OVERLOAD,
            "Swapped positional arguments or ignored chaining constructor parameter");

    private static final Map<String, DiagnosticCode> BY_CODE = new HashMap<>();

    static {
        for (DiagnosticCode c : values()) {
            BY_CODE.put(c.name(), c);
        }
    }

    private final Severity severity;
    private final DiagnosticCategory category;
    private final String title;

    DiagnosticCode(Severity severity, DiagnosticCategory category, String title) {
        this.severity = severity;
        this.category = category;
        this.title = title;
    }

    /** Stable code string (e.g. {@code "E0201"}, {@code "W0001"}). */
    public String code() {
        return name();
    }

    public Severity severity() {
        return severity;
    }

    public DiagnosticCategory category() {
        return category;
    }

    public String title() {
        return title;
    }

    public static Optional<DiagnosticCode> parse(String code) {
        if (code == null || code.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(BY_CODE.get(code.trim().toUpperCase(Locale.ROOT)));
    }
}
