package org.babblelang.analysis.model;

/**
 * A discrete integral or character scalar type refined by non-empty, non-full {@link IntBounds}
 * ({@code BIP047-D9}, {@code BIP047-D10}, {@code BIP098-D2}). Normalized via {@link
 * #of(Type.Simple, IntBounds)} so full bounds collapse to {@code base} ({@link Type#BYTE}, {@link
 * Type#SHORT}, {@link Type#CHAR}, {@link Type#INT}, {@link Type#LONG}).
 */
public record BoundedScalarType(Type.Simple base, PrimitiveKind kind, IntBounds bounds)
        implements Type {
    public BoundedScalarType {
        if (!IntBounds.isDiscreteIntegral(kind)) {
            throw new IllegalArgumentException("Not a discrete scalar kind: " + kind);
        }
        if (bounds == null || bounds.isFull(kind)) {
            throw new IllegalArgumentException(
                    "BoundedScalar requires non-null, non-full bounds for " + kind + ": " + bounds);
        }
        if (bounds.min() < IntBounds.minValue(kind) || bounds.max() > IntBounds.maxValue(kind)) {
            throw new IllegalArgumentException("Bounds " + bounds + " exceed range of " + kind);
        }
    }

    /** Returns the unrefined discrete scalar {@link Type.Simple} type for {@code kind}. */
    public static Type.Simple discreteSimpleOfKind(PrimitiveKind kind) {
        return switch (kind) {
            case BYTE -> Type.BYTE;
            case SHORT -> Type.SHORT;
            case CHAR -> Type.CHAR;
            case INT -> Type.INT;
            case LONG -> Type.LONG;
            default -> throw new IllegalArgumentException("Not a discrete scalar kind: " + kind);
        };
    }

    /**
     * Constructs a normalized bounded scalar over {@code base}: clamps {@code bounds} to {@code
     * base}'s range, returning {@link Type#NOTHING} when empty and {@code base} when full.
     */
    public static Type of(Type.Simple base, IntBounds bounds) {
        PrimitiveKind kind = PrimitiveKind.of(base);
        if (!IntBounds.isDiscreteIntegral(kind)) {
            throw new IllegalArgumentException("Not a discrete scalar base: " + base);
        }
        IntBounds clamped = IntBounds.meet(bounds, IntBounds.full(kind));
        if (clamped == null) {
            return Type.NOTHING;
        }
        if (clamped.isFull(kind)) {
            return base;
        }
        return new BoundedScalarType(base, kind, clamped);
    }

    /** Constructs a normalized bounded scalar for {@code kind}. */
    public static Type of(PrimitiveKind kind, IntBounds bounds) {
        return of(discreteSimpleOfKind(kind), bounds);
    }

    /**
     * Exact {@link IntBounds} of {@code type} when {@code type} is a discrete scalar, a {@link
     * BoundedScalarType}, or a non-null {@link Type.Union} of discrete scalars sharing one base
     * kind; otherwise {@code null}.
     */
    public static IntBounds effectiveIntBounds(Type type) {
        if (type instanceof BoundedScalarType bs) {
            return bs.bounds();
        }
        if (type instanceof Type.Simple) {
            PrimitiveKind kind = PrimitiveKind.of(type);
            return IntBounds.full(kind);
        }
        if (type instanceof Type.Union u && !u.members().isEmpty()) {
            PrimitiveKind shared = null;
            IntBounds acc = null;
            for (Type m : u.members()) {
                PrimitiveKind mk =
                        m instanceof BoundedScalarType bs
                                ? bs.kind()
                                : (m instanceof Type.Simple
                                        ? PrimitiveKind.of(m)
                                        : PrimitiveKind.NONE);
                if (!IntBounds.isDiscreteIntegral(mk)) {
                    return null;
                }
                if (shared == null) {
                    shared = mk;
                } else if (shared != mk) {
                    return null;
                }
                IntBounds mb = m instanceof BoundedScalarType bs ? bs.bounds() : IntBounds.full(mk);
                acc = acc == null ? mb : IntBounds.join(acc, mb);
            }
            return acc;
        }
        return null;
    }

    /**
     * Position in the strict widening chain {@code byte < short < int < long < float < double}, or
     * -1.
     */
    public static int numericRank(Type type) {
        type = Type.unrefined(type);
        if (type == Type.BYTE) return 0;
        if (type == Type.SHORT) return 1;
        if (type == Type.INT) return 2;
        if (type == Type.LONG) return 3;
        if (type == Type.FLOAT) return 4;
        if (type == Type.DOUBLE) return 5;
        return -1;
    }

    public static Type.Simple numericOfRank(int rank) {
        return switch (rank) {
            case 0 -> Type.BYTE;
            case 1 -> Type.SHORT;
            case 2 -> Type.INT;
            case 3 -> Type.LONG;
            case 4 -> Type.FLOAT;
            case 5 -> Type.DOUBLE;
            default -> throw new IllegalArgumentException("Invalid numeric rank: " + rank);
        };
    }

    /**
     * Whether {@code from} widens implicitly to {@code to} in the scalar DAG ({@code BIP033-D7}):
     * {@code byte -> short -> int -> long -> float -> double}, {@code float16 -> float -> double},
     * {@code bfloat16 -> float -> double}.
     */
    public static boolean isWideningNumeric(Type from, Type to) {
        from = Type.unrefined(from);
        to = Type.unrefined(to);
        if (from == to) {
            return Type.isNumericScalar(from);
        }
        if (from == Type.FLOAT16 || from == Type.BFLOAT16) {
            return to == Type.FLOAT || to == Type.DOUBLE;
        }
        int rf = numericRank(from);
        int rt = numericRank(to);
        return rf >= 0 && rt >= 0 && rf < rt;
    }

    public static boolean isDimCompatible(Type t) {
        return t instanceof BoundedScalarType bs
                && bs.kind() == PrimitiveKind.INT
                && bs.bounds().min() >= 0L;
    }

    public static boolean isHalfFloat(Type type) {
        type = Type.unrefined(type);
        return type == Type.FLOAT16 || type == Type.BFLOAT16;
    }

    public static boolean isFloatingScalar(Type type) {
        type = Type.unrefined(type);
        return type == Type.FLOAT16
                || type == Type.BFLOAT16
                || type == Type.FLOAT
                || type == Type.DOUBLE;
    }

    public static boolean isNumericScalar(Type type) {
        return numericRank(type) >= 0 || isHalfFloat(type);
    }

    public static boolean isIntegralScalar(Type type) {
        type = Type.unrefined(type);
        return type == Type.BYTE || type == Type.SHORT || type == Type.INT || type == Type.LONG;
    }

    public static boolean isDiscreteRangeElement(Type type) {
        type = Type.unrefined(type);
        return type == Type.BYTE
                || type == Type.SHORT
                || type == Type.INT
                || type == Type.LONG
                || type == Type.CHAR
                || (type instanceof InstanceType inst && inst.descriptor().isEnum());
    }

    public static Type rangeElement(Type type) {
        if (type instanceof JavaInstanceType ji
                && ji.type() == org.babblelang.runtime.jvm.Range.class) {
            return ji.typeArguments().isEmpty() ? Type.ANY : ji.typeArguments().get(0);
        }
        return null;
    }

    public static boolean isPrimitiveScalar(Type type) {
        type = Type.unrefined(type);
        return isNumericScalar(type) || type == Type.BOOL || type == Type.CHAR;
    }

    public static boolean isCoreScalar(Type type) {
        type = Type.unrefined(type);
        return isNumericScalar(type)
                || type == Type.BOOL
                || type == Type.CHAR
                || type == Type.STRING;
    }

    @Override
    public String toString() {
        return bounds.formatSurface(kind);
    }
}
