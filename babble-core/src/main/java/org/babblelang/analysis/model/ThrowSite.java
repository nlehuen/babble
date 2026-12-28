package org.babblelang.analysis.model;

import java.util.List;
import java.util.Objects;
import org.babblelang.common.SourceSpan;

/**
 * AST-free provenance record explaining why a callable may throw ({@code BIP096-D11}).
 *
 * <p>Attached to {@code E0307} ({@code nothrow}) diagnostics as multi-span secondary locations and
 * {@code note:} lines, and surfaced by {@code -Dbabble.effects.report=true} / {@code babble
 * -effects}.
 */
public record ThrowSite(SourceSpan span, ThrowReason reason, String detail) {
    /** Maximum distinct throw sites retained per callable summary. */
    public static final int MAX_PER_CALLABLE = 5;

    /** Classification of a potentially throwing operation inside a callable body. */
    public enum ThrowReason {
        DIV_BY_ZERO,
        BOUNDS_CHECK,
        CALLEE,
        JAVA_CALL,
        OPAQUE_CALLBACK,
        EXPLICIT_THROW,
        NON_NULL_ASSERT,
        CAST,
        OTHER
    }

    public ThrowSite {
        span = span != null ? span : SourceSpan.UNKNOWN;
        Objects.requireNonNull(reason, "reason");
        detail = detail != null ? detail : "";
    }

    /** Short inline label placed under the secondary span underline. */
    public String shortLabel() {
        return switch (reason) {
            case DIV_BY_ZERO -> "may divide by zero";
            case BOUNDS_CHECK -> "index may be out of bounds";
            case CALLEE, JAVA_CALL ->
                    detail.isEmpty() ? "call may throw" : "call to '" + detail + "' may throw";
            case OPAQUE_CALLBACK ->
                    detail.isEmpty() ? "callback may throw" : "callback '" + detail + "' may throw";
            case EXPLICIT_THROW -> "explicit throw";
            case NON_NULL_ASSERT -> "non-null assertion '!' may throw";
            case CAST -> "cast 'as' may throw";
            case OTHER -> detail.isEmpty() ? "may throw" : detail + " may throw";
        };
    }

    /** Concise {@code = note:} explanation line for this throw site. */
    public String noteText() {
        return switch (reason) {
            case DIV_BY_ZERO ->
                    detail.isEmpty()
                            ? "integer division may divide by zero (divisor is not proven non-zero)"
                            : "integer division may divide by zero (divisor '"
                                    + detail
                                    + "' is not proven non-zero)";
            case BOUNDS_CHECK ->
                    detail.isEmpty()
                            ? "indexed access may throw IndexOutOfBoundsException"
                            : "'"
                                    + detail
                                    + "' may throw IndexOutOfBoundsException (index not proven in bounds)";
            case CALLEE ->
                    detail.isEmpty()
                            ? "called function is not nothrow"
                            : "call to '" + detail + "' is not nothrow";
            case JAVA_CALL ->
                    detail.isEmpty()
                            ? "Java call is not nothrow"
                            : "call to '" + detail + "' is not nothrow";
            case OPAQUE_CALLBACK ->
                    detail.isEmpty()
                            ? "callback is not declared nothrow"
                            : "callback '" + detail + "' is not declared nothrow";
            case EXPLICIT_THROW -> "explicit 'throw' is not caught locally";
            case NON_NULL_ASSERT -> "non-null assertion '!' throws if value is null";
            case CAST -> "runtime cast 'as' throws if value does not match target type";
            case OTHER ->
                    detail.isEmpty()
                            ? "operation is not proven nothrow"
                            : detail + " is not proven nothrow";
        };
    }

    /** Targeted {@code = help:} suggestion derived from the recorded throw sites, or null. */
    public static String helpFor(List<ThrowSite> sites) {
        if (sites == null || sites.isEmpty()) {
            return null;
        }
        boolean hasDiv = false;
        boolean hasBounds = false;
        boolean hasNonNull = false;
        boolean hasCast = false;
        boolean hasThrowOrCall = false;
        for (ThrowSite site : sites) {
            switch (site.reason()) {
                case DIV_BY_ZERO -> hasDiv = true;
                case BOUNDS_CHECK -> hasBounds = true;
                case NON_NULL_ASSERT -> hasNonNull = true;
                case CAST -> hasCast = true;
                case EXPLICIT_THROW, CALLEE, JAVA_CALL, OPAQUE_CALLBACK -> hasThrowOrCall = true;
                case OTHER -> {}
            }
        }
        if (hasDiv && hasBounds) {
            return "narrow divisor with 'int(!= 0)' or 'if x != 0', or iterate 'for i in 0..<xs.size()'";
        }
        if (hasDiv) {
            return "narrow divisor with 'int(!= 0)' or guard with 'if x != 0'";
        }
        if (hasBounds) {
            return "iterate with 'for i in 0..<xs.size()' or guard with 'if i >= 0 and i < xs.size()'";
        }
        if (hasNonNull) {
            return "check for null with 'if x != null' or use 'otherwise' instead of '!'";
        }
        if (hasCast) {
            return "guard with 'is' before casting or wrap in 'try ... catch'";
        }
        if (hasThrowOrCall) {
            return "handle exceptions locally with 'try ... catch' or remove 'nothrow'";
        }
        return null;
    }
}
