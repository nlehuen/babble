package org.babblelang.analysis.model;

import com.google.errorprone.annotations.CheckReturnValue;

/**
 * Unified 2×3 reference capability system ({@code BIP053-I3}, {@code BIP053-D1}–{@code D4}, {@code
 * BIP053-D14}):
 *
 * <pre>
 *   {const, mut} × {unique, borrowed, shared}
 * </pre>
 *
 * <p>Kept orthogonal to {@link Type} inside {@code org.babblelang.analysis.model} (AST-free and
 * transitively isolated from front-end internals). Every operation in this class implements the
 * formal rules of {@code BIP053} §4.2–§4.7 directly:
 *
 * <ul>
 *   <li>{@link #transfer(Capability, Capability)} / {@link #implicitTransfer(Capability,
 *       Capability)}: binding-point transfer relation ({@code ⇒}, §4.3.1).
 *   <li>{@link #view(Capability, Capability)}: under-constructor view relation ({@code ≤:},
 *       §4.3.2).
 *   <li>{@link #join(Capability, Capability)}: branch/reassignment join ({@code ⊔}, §4.3.3).
 *   <li>{@link #adapt(Capability, Capability)}: viewpoint adaptation for field/element reads
 *       ({@code ▷}, §4.4).
 *   <li>{@link #resolve(Position, boolean, boolean, boolean)}: surface syntax position defaults
 *       (§4.7).
 * </ul>
 */
@CheckReturnValue
public enum Capability {
    /**
     * Sole owner, deeply immutable (surface: {@code unique T}; produced only by {@code freeze}).
     */
    CONST_UNIQUE(Mutability.CONST, Ownership.UNIQUE, "const unique"),
    /** Sole reference to root, mutable privately (surface: {@code mut unique T}). */
    MUT_UNIQUE(Mutability.MUT, Ownership.UNIQUE, "mut unique"),
    /** Frame-local read-only view (surface: bare {@code T} or {@code [const] borrowed T}). */
    CONST_BORROWED(Mutability.CONST, Ownership.BORROWED, "const borrowed"),
    /** Frame-local mutable loan with shallow call-site exclusivity ({@code mut [borrowed] T}). */
    MUT_BORROWED(Mutability.MUT, Ownership.BORROWED, "mut borrowed"),
    /**
     * Deeply immutable shared reference (surface: bare {@code T} stored, {@code shared T} else).
     */
    CONST_SHARED(Mutability.CONST, Ownership.SHARED, "const shared"),
    /** Aliased mutable reference (surface: {@code mut T} stored, {@code mut shared T} else). */
    MUT_SHARED(Mutability.MUT, Ownership.SHARED, "mut shared");

    /** Whether writes are permitted through this reference. */
    public enum Mutability {
        CONST,
        MUT
    }

    /**
     * Ownership axis ordered by {@code UNIQUE (0) ≤ SHARED (1) ≤ BORROWED (2)} ({@code BIP044}
     * §4.1, {@code BIP053} §4.3.1).
     */
    public enum Ownership {
        UNIQUE(0),
        SHARED(1),
        BORROWED(2);

        private final int rank;

        Ownership(int rank) {
            this.rank = rank;
        }

        public int rank() {
            return rank;
        }

        public boolean leq(Ownership other) {
            return this.rank <= other.rank;
        }

        public static Ownership max(Ownership a, Ownership b) {
            return a.rank >= b.rank ? a : b;
        }
    }

    /** Classification of an allowed binding-point transfer ({@code BIP053} §4.3.1). */
    public enum TransferKind {
        /** Source binding is invalidated ({@code @MOVED}); named bindings need {@code move(x)}. */
        MOVE,
        /** Source stays live, irreversibly retyped with the target's shared capability. */
        DEMOTE,
        /**
         * Source stays live; {@code BorrowLiveness} pins it against move/freeze while loan lives.
         */
        LOAN,
        /** Both source and target live with the same shared capability. */
        COPY,
        /**
         * One-way freeze ({@code mut unique ⇒ const unique} or {@code const shared}), gated by
         * {@code AliasHeap.isDeeplyUnique}; implicit on temporaries, {@code freeze(x)} on named
         * bindings.
         */
        FREEZE
    }

    /** Syntactic position determining default capability for bare/prefixed types (§4.7). */
    public enum Position {
        PARAM,
        RETURN,
        ANNOTATED_LOCAL,
        STORED,
        /** A {@code private} instance field, the only stored position that may own its value. */
        PRIVATE_FIELD,
        BORROWED_VIEW_ARG
    }

    private final Mutability mutability;
    private final Ownership ownership;
    private final String display;

    Capability(Mutability mutability, Ownership ownership, String display) {
        this.mutability = mutability;
        this.ownership = ownership;
        this.display = display;
    }

    public Mutability mutability() {
        return mutability;
    }

    public Ownership ownership() {
        return ownership;
    }

    public boolean isMut() {
        return mutability == Mutability.MUT;
    }

    public boolean isConst() {
        return mutability == Mutability.CONST;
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

    /**
     * Whether this capability guarantees deep immutability of the reachable graph (driving HIR
     * {@code ExprMeta.frozen} / {@code IrEffect.AliasClass.Frozen}, {@code BIP053} §4.9). Never
     * true for {@link #CONST_BORROWED}.
     */
    public boolean guaranteesDeepImmutability() {
        return this == CONST_UNIQUE || this == CONST_SHARED;
    }

    /** Diagnostic label ({@code const borrowed}, {@code mut unique}, {@code const shared}, ...). */
    public String display() {
        return display;
    }

    /** Canonical surface prefix in non-stored positions (parameters, returns, annotated locals). */
    public String surfacePrefixNonStored() {
        return switch (this) {
            case CONST_BORROWED -> "";
            case MUT_BORROWED -> "mut ";
            case CONST_SHARED -> "shared ";
            case MUT_SHARED -> "mut shared ";
            case CONST_UNIQUE -> "unique ";
            case MUT_UNIQUE -> "mut unique ";
        };
    }

    /** Canonical surface prefix in stored heap positions (fields, concrete collection args). */
    public String surfacePrefixStored() {
        return switch (this) {
            case CONST_SHARED -> "";
            case MUT_SHARED -> "mut ";
            case CONST_BORROWED -> "borrowed ";
            case MUT_BORROWED -> "mut borrowed ";
            default -> surfacePrefixNonStored();
        };
    }

    /** Returns the capability with the given axes. */
    public static Capability of(Mutability mutability, Ownership ownership) {
        return switch (ownership) {
            case UNIQUE -> mutability == Mutability.CONST ? CONST_UNIQUE : MUT_UNIQUE;
            case BORROWED -> mutability == Mutability.CONST ? CONST_BORROWED : MUT_BORROWED;
            case SHARED -> mutability == Mutability.CONST ? CONST_SHARED : MUT_SHARED;
        };
    }

    /**
     * Implicit binding-point transfer relation ({@code s ⇒ t} without {@code freeze}, §4.3.1):
     *
     * <pre>
     *   own(s) ≤ own(t) ∧ (mut(s) == mut(t) ∨ (mut(s) ∧ t == CONST_BORROWED))
     * </pre>
     *
     * <p>Returns the {@link TransferKind} ({@code MOVE}, {@code DEMOTE}, {@code LOAN}, or {@code
     * COPY}), or {@code null} if forbidden ({@code ❌}). Used for function-type subtyping and joins.
     */
    public static TransferKind implicitTransfer(Capability source, Capability target) {
        if (!source.ownership.leq(target.ownership)) {
            return null;
        }
        boolean mutOk =
                source.mutability == target.mutability
                        || (source.isMut() && target == CONST_BORROWED);
        if (!mutOk) {
            return null;
        }
        if (target.isBorrowed()) {
            return TransferKind.LOAN;
        }
        if (source.isUnique()) {
            return target.isUnique() ? TransferKind.MOVE : TransferKind.DEMOTE;
        }
        return TransferKind.COPY;
    }

    /**
     * Full binding-point transfer relation ({@code s ⇒ t} including {@code freeze}, §4.3.1).
     *
     * <p>Adds the explicit freeze cells ({@code MUT_UNIQUE ⇒ CONST_UNIQUE} and {@code MUT_UNIQUE ⇒
     * CONST_SHARED}, both returning {@link TransferKind#FREEZE} and gated by {@code
     * AliasHeap.isDeeplyUnique}) to {@link #implicitTransfer(Capability, Capability)}. Returns
     * {@code null} if forbidden ({@code ❌}, notably {@code MUT_SHARED ⇒ CONST_SHARED} and all 9
     * {@code CONST_* ⇒ MUT_*} cells).
     */
    public static TransferKind transfer(Capability source, Capability target) {
        if (source == MUT_UNIQUE && (target == CONST_UNIQUE || target == CONST_SHARED)) {
            return TransferKind.FREEZE;
        }
        return implicitTransfer(source, target);
    }

    /**
     * Under-constructor view relation ({@code s ≤: t}, §4.3.2):
     *
     * <pre>
     *   s == t ∨ (own(t) == BORROWED ∧ (mut(s) == mut(t) ∨ !mut(t)))
     * </pre>
     *
     * <p>Keeps only identity and loans — never moves, demotes, or freezes in place. Used for
     * read-only-covariant generic type arguments under a {@link #CONST_BORROWED} outer reference
     * ({@code BIP053-D11}) and explicit capability targets on {@code as} casts (§4.10).
     */
    public static boolean view(Capability source, Capability target) {
        if (source == target) {
            return true;
        }
        return target.isBorrowed() && (source.mutability == target.mutability || target.isConst());
    }

    /**
     * Branch/reassignment join ({@code a ⊔ b}, §4.3.3): least upper bound of {@code a} and {@code
     * b} in the {@link #implicitTransfer} partial order, with {@link #CONST_BORROWED} as top. Never
     * freezes.
     */
    public static Capability join(Capability a, Capability b) {
        if (a == b) {
            return a;
        }
        if (a.mutability != b.mutability) {
            return CONST_BORROWED;
        }
        return of(a.mutability, Ownership.max(a.ownership, b.ownership));
    }

    /**
     * Viewpoint adaptation for field and collection-element reads ({@code base ▷ member}, §4.4).
     *
     * <p>{@code member} must be a valid field or collection-element capability ({@link
     * #CONST_SHARED}, {@link #MUT_SHARED}, {@link #CONST_BORROWED} for an element of a borrowed
     * collection view, or {@link #CONST_UNIQUE} / {@link #MUT_UNIQUE} for an owned private field).
     * An owned field is only ever lent: its reads are never storable through a base that is not
     * itself deeply immutable ({@code BIP109}).
     */
    public static Capability adapt(Capability base, Capability member) {
        return switch (member) {
            case CONST_SHARED -> CONST_SHARED;
            case CONST_BORROWED -> CONST_BORROWED;
            case MUT_SHARED ->
                    base.isMut()
                            ? MUT_SHARED
                            : (base == CONST_BORROWED ? CONST_BORROWED : CONST_SHARED);
            case CONST_UNIQUE -> base.guaranteesDeepImmutability() ? CONST_SHARED : CONST_BORROWED;
            case MUT_UNIQUE ->
                    base.isMut()
                            ? MUT_BORROWED
                            : (base == CONST_BORROWED ? CONST_BORROWED : CONST_SHARED);
            case MUT_BORROWED ->
                    throw new IllegalArgumentException(
                            "Invalid member capability for viewpoint adaptation: "
                                    + member.display());
        };
    }

    /**
     * Resolves a surface capability prefix ({@code [const | mut] [unique | borrowed | shared]}) in
     * the given syntactic {@link Position} (§4.7). Returns {@code null} when the combination is
     * illegal in that position ({@code const + mut}, multiple ownership words, {@code unique} or
     * {@code borrowed} in a stored position, or {@code unique} / {@code mut borrowed} in a
     * borrowed-view type argument position).
     */
    public static Capability resolve(Position pos, boolean mut, boolean shared, boolean unique) {
        return resolve(pos, false, mut, shared, unique, false);
    }

    public static Capability resolve(
            Position pos,
            boolean explicitConst,
            boolean mut,
            boolean shared,
            boolean unique,
            boolean borrowed) {
        if (explicitConst && mut) {
            return null;
        }
        int ownCount = (shared ? 1 : 0) + (unique ? 1 : 0) + (borrowed ? 1 : 0);
        if (ownCount > 1) {
            return null;
        }
        return switch (pos) {
            case PARAM, RETURN, ANNOTATED_LOCAL -> {
                Ownership own =
                        unique
                                ? Ownership.UNIQUE
                                : (shared ? Ownership.SHARED : Ownership.BORROWED);
                yield of(mut ? Mutability.MUT : Mutability.CONST, own);
            }
            case STORED -> {
                if (unique || borrowed) {
                    yield null;
                }
                yield mut ? MUT_SHARED : CONST_SHARED;
            }
            case PRIVATE_FIELD -> {
                if (borrowed) {
                    yield null;
                }
                yield of(
                        mut ? Mutability.MUT : Mutability.CONST,
                        unique ? Ownership.UNIQUE : Ownership.SHARED);
            }
            case BORROWED_VIEW_ARG -> {
                if (unique || (mut && borrowed)) {
                    yield null;
                }
                if (mut) {
                    yield MUT_SHARED;
                }
                yield shared ? CONST_SHARED : CONST_BORROWED;
            }
        };
    }
}
