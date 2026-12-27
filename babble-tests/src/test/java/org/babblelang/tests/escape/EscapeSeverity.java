package org.babblelang.tests.escape;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Severity classification ({@code S0}–{@code S3}) and canonical short soundness surface identifiers
 * for {@code BIP032} (§4.1, §4.3).
 */
public enum EscapeSeverity {
    /**
     * Critical: silent data corruption, cross-mode behavioral divergence, IR/bytecode/Wasm verifier
     * failure, or internal compiler crash.
     */
    S0("Critical: wrong code, cross-mode divergence, verifier failure, or compiler crash"),

    /**
     * High: unexpected {@code ClassCastException}, {@code NullPointerException} on statically
     * non-null {@code T}, {@code ArrayStoreException}, or silent heap pollution in cast-free code.
     */
    S1("High: type-soundness runtime crash or heap pollution"),

    /**
     * High: silent escape of {@code io}, {@code volatile}, {@code mut}, or synchronous throw across
     * a pure/{@code nothrow}/{@code calling} contract; {@code borrowed}, {@code freeze}, {@code
     * unique}, or {@code mut}-exclusivity violation; or false Java axiom/bytecode claim.
     */
    S2("High: effect, capability, ownership, or Java axiom escape"),

    /**
     * Medium: {@code AlgebraicVerifier} or {@code SizeChangeTermination} certifying a falsifiable
     * law or non-terminating function, or a white-box static-algebra law violation.
     */
    S3("Medium: algebraic/termination verifier or static-algebra inconsistency");

    private final String summary;

    EscapeSeverity(String summary) {
        this.summary = summary;
    }

    public String summary() {
        return summary;
    }

    /**
     * The six canonical short lowercase soundness surface identifiers ({@code BIP032-D2}, §4.1).
     * Surfaces are never referenced by number so they never collide with {@code S0}–{@code S3}.
     */
    public enum Surface {
        TYPES("types"),
        EFFECTS("effects"),
        OWNERSHIP("ownership"),
        OPT("opt"),
        INTEROP("interop"),
        VERIFIERS("verifiers");

        private static final Set<Surface> ALL_SURFACES =
                Collections.unmodifiableSet(EnumSet.allOf(Surface.class));

        private final String id;

        Surface(String id) {
            this.id = id;
        }

        public String id() {
            return id;
        }

        public static Set<Surface> all() {
            return ALL_SURFACES;
        }

        public static Surface parse(String raw) {
            Objects.requireNonNull(raw, "surface");
            String norm = raw.trim().toLowerCase(Locale.ROOT);
            for (Surface s : values()) {
                if (s.id.equals(norm)) {
                    return s;
                }
            }
            throw new IllegalArgumentException(
                    "Unknown soundness surface '"
                            + raw
                            + "' (expected canonical id in: types, effects, ownership, opt, interop, verifiers)");
        }

        public static Set<Surface> parseSet(String csv) {
            if (csv == null || csv.isBlank() || "all".equalsIgnoreCase(csv.trim())) {
                return ALL_SURFACES;
            }
            EnumSet<Surface> out = EnumSet.noneOf(Surface.class);
            for (String token : csv.split(",")) {
                String trimmed = token.trim();
                if (!trimmed.isEmpty()) {
                    out.add(parse(trimmed));
                }
            }
            if (out.isEmpty()) {
                throw new IllegalArgumentException("Empty soundness surface filter: '" + csv + "'");
            }
            return Collections.unmodifiableSet(out);
        }

        @Override
        public String toString() {
            return id;
        }
    }
}
