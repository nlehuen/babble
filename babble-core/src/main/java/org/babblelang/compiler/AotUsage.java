package org.babblelang.compiler;

import java.util.Set;

/**
 * Static summary of root implicit and {@code import} usage observed in the final compiled HIR, used
 * by {@link Babblec} to generate a minimal {@code babble/$Implicits} and tree-shake unused runtime
 * classes ({@code BIP006}, {@code BIP055-I1}).
 */
public record AotUsage(boolean hasDynamicImport, boolean hasJavaImport, Set<String> usedImplicits) {
    public static final AotUsage EMPTY = new AotUsage(false, false, Set.of());

    public AotUsage {
        usedImplicits = usedImplicits != null ? Set.copyOf(usedImplicits) : Set.of();
    }
}
