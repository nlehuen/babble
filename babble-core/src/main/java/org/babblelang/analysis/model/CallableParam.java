package org.babblelang.analysis.model;

/**
 * A parameter of a {@link FunctionType}: its name and 2×3 {@link Capability} are part of the type
 * ({@code BIP053-D10}, {@code BIP053-D14}, {@code BIP098-D2}).
 */
public record CallableParam(
        String name,
        Type type,
        boolean optional,
        boolean keywordOnly,
        boolean rest,
        boolean packRest,
        Capability capability) {
    public CallableParam {
        capability = capability != null ? capability : Capability.CONST_BORROWED;
    }

    public CallableParam(
            String name,
            Type type,
            boolean optional,
            boolean keywordOnly,
            boolean rest,
            Capability capability) {
        this(name, type, optional, keywordOnly, rest, false, capability);
    }

    public CallableParam(String name, Type type, boolean optional) {
        this(name, type, optional, false, false, false, Capability.CONST_BORROWED);
    }

    public CallableParam(
            String name,
            Type type,
            boolean optional,
            boolean keywordOnly,
            boolean rest,
            boolean mut,
            boolean borrow,
            boolean explicitShared,
            boolean unique) {
        this(
                name,
                type,
                optional,
                keywordOnly,
                rest,
                capabilityFromLegacyFlags(mut, borrow, explicitShared, unique));
    }

    public CallableParam(
            String name,
            Type type,
            boolean optional,
            boolean mut,
            boolean borrow,
            boolean explicitShared) {
        this(name, type, optional, false, false, mut, borrow, explicitShared, false);
    }

    public CallableParam(
            String name,
            Type type,
            boolean optional,
            boolean mut,
            boolean borrow,
            boolean explicitShared,
            boolean unique) {
        this(name, type, optional, false, false, mut, borrow, explicitShared, unique);
    }

    public CallableParam(
            String name,
            Type type,
            boolean optional,
            boolean keywordOnly,
            boolean mut,
            boolean borrow,
            boolean explicitShared,
            boolean unique) {
        this(name, type, optional, keywordOnly, false, mut, borrow, explicitShared, unique);
    }

    private static Capability capabilityFromLegacyFlags(
            boolean mut, boolean borrow, boolean explicitShared, boolean unique) {
        Capability.Mutability m = mut ? Capability.Mutability.MUT : Capability.Mutability.CONST;
        Capability.Ownership o =
                unique
                        ? Capability.Ownership.UNIQUE
                        : ((explicitShared || !borrow)
                                ? Capability.Ownership.SHARED
                                : Capability.Ownership.BORROWED);
        return Capability.of(m, o);
    }

    public boolean mut() {
        return capability.isMut();
    }

    public boolean borrow() {
        return capability.isBorrowed();
    }

    public boolean explicitShared() {
        return capability.isShared();
    }

    public boolean unique() {
        return capability.isUnique();
    }

    public boolean isAnyRest() {
        return rest || packRest;
    }

    public CallableParam withType(Type newType) {
        return new CallableParam(name, newType, optional, keywordOnly, rest, packRest, capability);
    }

    public CallableParam withCapability(Capability newCapability) {
        return newCapability == capability
                ? this
                : new CallableParam(
                        name, type, optional, keywordOnly, rest, packRest, newCapability);
    }

    public CallableParam withModifiers(boolean newMut, boolean newBorrow) {
        Capability.Mutability m = newMut ? Capability.Mutability.MUT : Capability.Mutability.CONST;
        Capability.Ownership o =
                capability.isUnique()
                        ? Capability.Ownership.UNIQUE
                        : (capability.isShared() || !newBorrow
                                ? Capability.Ownership.SHARED
                                : Capability.Ownership.BORROWED);
        return withCapability(Capability.of(m, o));
    }

    /**
     * This parameter with its ownership and mutation modes replaced, keeping its name, type,
     * optionality, keyword-only and {@code rest} flags.
     */
    public CallableParam withModes(
            boolean newMut, boolean newBorrow, boolean newExplicitShared, boolean newUnique) {
        return withCapability(
                capabilityFromLegacyFlags(newMut, newBorrow, newExplicitShared, newUnique));
    }

    private static String formatRestType(Type t) {
        if (t instanceof Type.Union u) {
            if (u.members().size() == 2 && u.members().get(1) == Type.NULL) {
                return t.toString();
            }
            return "(" + t + ")";
        }
        if (t instanceof IntersectionType || t instanceof FunctionType) {
            return "(" + t + ")";
        }
        return t.toString();
    }

    public String format(boolean showInferredShared) {
        String capPrefix =
                (showInferredShared || !capability.isShared() || capability.isShared())
                        ? capability.surfacePrefixNonStored()
                        : "";
        return name
                + (type == Type.ERROR
                        ? ""
                        : ": "
                                + capPrefix
                                + (rest || packRest ? formatRestType(type) + "..." : type))
                + (optional ? " = ..." : "");
    }

    @Override
    public String toString() {
        return format(false);
    }
}
