package org.babblelang.analysis;

/**
 * Orthogonal 2x3 reference capability ({@code BIP053-D3}): {@code {CONST, MUT} x {UNIQUE, BORROWED,
 * SHARED}}.
 *
 * <p>Introduced passively in {@code BIP053-I1} on {@code TypedExpr} so {@code BIP053-P3} can
 * activate full capability checking without changing {@code TypedTree} node signatures.
 */
public record Capability(Mutability mutability, Ownership ownership) {
    public enum Mutability {
        CONST,
        MUT
    }

    public enum Ownership {
        UNIQUE,
        BORROWED,
        SHARED
    }

    public static final Capability CONST_UNIQUE =
            new Capability(Mutability.CONST, Ownership.UNIQUE);
    public static final Capability MUT_UNIQUE = new Capability(Mutability.MUT, Ownership.UNIQUE);
    public static final Capability CONST_BORROWED =
            new Capability(Mutability.CONST, Ownership.BORROWED);
    public static final Capability MUT_BORROWED =
            new Capability(Mutability.MUT, Ownership.BORROWED);
    public static final Capability CONST_SHARED =
            new Capability(Mutability.CONST, Ownership.SHARED);
    public static final Capability MUT_SHARED = new Capability(Mutability.MUT, Ownership.SHARED);

    /**
     * Passive default capability prior to {@code BIP053-P3} enforcement (non-frozen references).
     */
    public static final Capability DEFAULT = MUT_SHARED;

    /**
     * Best-effort pre-{@code BIP053-P3} mapping from a static {@link Type} (maps {@link
     * Type.Frozen} to {@link #CONST_SHARED} and other types to {@link #DEFAULT}).
     */
    public static Capability ofType(Type type) {
        if (type instanceof Type.Frozen) {
            return CONST_SHARED;
        }
        return DEFAULT;
    }

    /**
     * Maps current {@code mut}/{@code shared}/{@code unique} parameter modifiers to a capability.
     */
    public static Capability ofParamModifiers(boolean mut, boolean shared, boolean unique) {
        if (unique) {
            return MUT_UNIQUE;
        }
        if (shared) {
            return mut ? MUT_SHARED : CONST_SHARED;
        }
        return mut ? MUT_BORROWED : CONST_BORROWED;
    }

    public boolean isConst() {
        return mutability == Mutability.CONST;
    }

    public boolean isMut() {
        return mutability == Mutability.MUT;
    }

    public boolean isUnique() {
        return ownership == Ownership.UNIQUE;
    }

    public boolean isBorrowed() {
        return ownership == Ownership.BORROWED;
    }

    public boolean isShared() {
        return ownership == Ownership.SHARED;
    }
}
