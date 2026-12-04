package org.babblelang.analysis.typed;

import java.util.Objects;

/**
 * Lightweight structured join helper over {@link TypedExpr} flow states ({@code BIP053-I1}).
 *
 * <p>Provides null-safe lattice join for flow analyses (currently {@code FieldInitAnalysis}).
 */
public final class StructuredFlow<S> {

    /** Abstract lattice domain for flow state {@code S}. */
    public interface Domain<S> {
        S join(S a, S b);

        S copy(S state);
    }

    private final Domain<S> domain;

    public StructuredFlow(Domain<S> domain) {
        this.domain = Objects.requireNonNull(domain, "domain");
    }

    /** Joins two nullable states, treating {@code null} as bottom (unreachable). */
    public S joinNullable(S a, S b) {
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        return domain.join(a, b);
    }
}
