package org.babblelang.analysis.model;

/**
 * Nullability classification of a Java type, return value, parameter, field, or array element
 * ({@code BIP011} §6.3, {@code BIP019} §2.4–§2.5, {@code BIP098-D3}).
 */
public enum Nullness {
    /** Explicitly non-null (e.g. {@code @NonNull}, {@code @NullMarked}, or curated non-null). */
    NON_NULL,
    /** Explicitly nullable (e.g. {@code @Nullable}, or curated nullable like {@code Map.get}). */
    NULLABLE,
    /**
     * Parametric nullness: preserves the substituted type argument's own nullability (e.g. {@code
     * List.get -> E}).
     */
    PARAMETRIC,
    /** Unannotated legacy Java reference type: conservatively treated as nullable ({@code T?}). */
    UNSPECIFIED
}
