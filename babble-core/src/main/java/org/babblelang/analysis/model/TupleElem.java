package org.babblelang.analysis.model;

/**
 * One slot of a structural {@link TupleType}, either a single element or a spliced pack ({@code
 * BIP059}, {@code BIP098-D2}).
 */
public record TupleElem(Type type, Capability capability, boolean spread) {
    public TupleElem {
        capability = capability != null ? capability : Capability.CONST_SHARED;
    }

    public TupleElem(Type type) {
        this(type, Capability.CONST_SHARED, false);
    }

    public TupleElem(Type type, Capability capability) {
        this(type, capability, false);
    }

    public TupleElem withType(Type newType) {
        return newType == type ? this : new TupleElem(newType, capability, spread);
    }

    public TupleElem withCapability(Capability newCap) {
        return newCap == capability ? this : new TupleElem(type, newCap, spread);
    }

    @Override
    public String toString() {
        String prefix =
                capability == Capability.CONST_SHARED ? "" : capability.surfacePrefixStored();
        if (!spread) {
            return prefix + type;
        }
        boolean needsParens =
                type instanceof Type.Union
                        || type instanceof IntersectionType
                        || type instanceof FunctionType;
        return prefix + (needsParens ? "(" + type + ")" : type) + "...";
    }
}
