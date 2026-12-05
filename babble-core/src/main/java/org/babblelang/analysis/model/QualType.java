package org.babblelang.analysis.model;

/**
 * Capability-qualified type pair {@code (Type, Capability)} used at binding, expression, and type
 * annotation boundaries ({@code BIP053-D14}). Keeps {@link Type} pure capability-free data types
 * while carrying the 2×3 {@link Capability} orthogonally.
 */
public record QualType(Type type, Capability capability) {
    public QualType {
        if (type == null) {
            throw new IllegalArgumentException("type must not be null");
        }
        if (capability == null) {
            throw new IllegalArgumentException("capability must not be null");
        }
    }

    public QualType withType(Type newType) {
        return newType == type ? this : new QualType(newType, capability);
    }

    public QualType withCapability(Capability newCapability) {
        return newCapability == capability ? this : new QualType(type, newCapability);
    }

    /** Viewpoint-adapts this member/element's capability through {@code base} (§4.4). */
    public QualType adaptThrough(Capability base) {
        return withCapability(Capability.adapt(base, capability));
    }

    /** Formats as a diagnostic label ({@code const @BORROWED Box}, {@code mut unique Box}, ...). */
    public String display() {
        return capability.display() + " " + type;
    }
}
