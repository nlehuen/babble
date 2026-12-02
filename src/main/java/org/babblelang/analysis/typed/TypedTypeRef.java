package org.babblelang.analysis.typed;

import java.util.List;

/**
 * ANTLR-free nominal type reference for {@code implements}/{@code extends} clauses and {@code
 * super} targets ({@code BIP053-I1}).
 */
public record TypedTypeRef(int line, String text, List<String> path, BindingId rootBinding) {
    public TypedTypeRef {
        path = path != null ? List.copyOf(path) : List.of();
    }
}
