package org.babblelang.analysis.model;

/**
 * Unboxed JVM primitive storage/expression kind published by {@code LoweringAnalyzer} and consumed
 * across {@code ir.hir}, {@code opt}, and {@code compiler} with zero AST dependency (BIP027-D3).
 */
public enum PrimitiveKind {
    NONE,
    BYTE,
    SHORT,
    INT,
    LONG,
    FLOAT16,
    BFLOAT16,
    FLOAT,
    DOUBLE,
    BOOL,
    CHAR;

    public boolean isPrimitive() {
        return this != NONE;
    }

    public int slots() {
        return (this == LONG || this == DOUBLE) ? 2 : 1;
    }

    public boolean isHalfFloat() {
        return this == FLOAT16 || this == BFLOAT16;
    }

    public boolean isFloating() {
        return this == FLOAT16 || this == BFLOAT16 || this == FLOAT || this == DOUBLE;
    }

    public boolean isNumeric() {
        return numericRank() >= 0 || isHalfFloat();
    }

    /**
     * Linear widening chain rank for the 6 non-half numeric scalars ({@code byte..double} = {@code
     * 0..5}), or {@code -1} for non-numeric and half-float kinds (which sit on separate branches of
     * the {@code BIP033-D7} scalar widening DAG).
     */
    public int numericRank() {
        return switch (this) {
            case BYTE -> 0;
            case SHORT -> 1;
            case INT -> 2;
            case LONG -> 3;
            case FLOAT -> 4;
            case DOUBLE -> 5;
            default -> -1;
        };
    }

    /**
     * Whether {@code from} widens implicitly to {@code to} in the scalar DAG ({@code BIP033-D7}).
     */
    public static boolean isWidening(PrimitiveKind from, PrimitiveKind to) {
        if (from == to) {
            return from != NONE;
        }
        if (from.isHalfFloat()) {
            return to == FLOAT || to == DOUBLE;
        }
        int rf = from.numericRank();
        int rt = to.numericRank();
        return rf >= 0 && rt >= 0 && rf < rt;
    }

    public static PrimitiveKind ofNumericRank(int rank) {
        return switch (rank) {
            case 0 -> BYTE;
            case 1 -> SHORT;
            case 2 -> INT;
            case 3 -> LONG;
            case 4 -> FLOAT;
            case 5 -> DOUBLE;
            default -> NONE;
        };
    }

    /**
     * Binary arithmetic promotion over the scalar DAG ({@code BIP033-D7}): returns {@link #NONE}
     * for illegal {@code float16}/{@code bfloat16} mixing or non-numeric operands.
     */
    public static PrimitiveKind binaryPromote(PrimitiveKind a, PrimitiveKind b) {
        if ((a == FLOAT16 && b == BFLOAT16) || (a == BFLOAT16 && b == FLOAT16)) {
            return NONE;
        }
        if (a == FLOAT16 && b == FLOAT16) {
            return FLOAT16;
        }
        if (a == BFLOAT16 && b == BFLOAT16) {
            return BFLOAT16;
        }
        if (a.isHalfFloat() || b.isHalfFloat()) {
            PrimitiveKind other = a.isHalfFloat() ? b : a;
            if (!other.isNumeric()) {
                return NONE;
            }
            return other == DOUBLE ? DOUBLE : FLOAT;
        }
        int ra = a.numericRank();
        int rb = b.numericRank();
        if (ra < 0 || rb < 0) {
            return NONE;
        }
        int max = Math.max(ra, rb);
        return switch (max) {
            case 0, 1, 2 -> INT;
            case 3 -> LONG;
            case 4 -> FLOAT;
            default -> DOUBLE;
        };
    }

    public static PrimitiveKind promoteNumeric(PrimitiveKind a, PrimitiveKind b) {
        PrimitiveKind promoted = binaryPromote(a, b);
        return promoted != NONE ? promoted : DOUBLE;
    }

    /**
     * Common numeric kind for comparisons ({@code ==}, {@code !=}, {@code <}, {@code <=}, {@code
     * >}, {@code >=}), matching {@code Operators.compareNumbers}: mixed {@code int}/{@code long} vs
     * {@code float}/{@code float16}/{@code bfloat16} promotes to {@code double} so integral
     * operands are not lossily rounded to 24-bit {@code float}; half-floats widen to {@code float}.
     */
    public static PrimitiveKind comparisonKind(PrimitiveKind a, PrimitiveKind b) {
        PrimitiveKind effA = a.isHalfFloat() ? FLOAT : a;
        PrimitiveKind effB = b.isHalfFloat() ? FLOAT : b;
        if ((effA == FLOAT && (effB == INT || effB == LONG))
                || (effB == FLOAT && (effA == INT || effA == LONG))) {
            return DOUBLE;
        }
        return effA.numericRank() >= effB.numericRank() ? effA : effB;
    }

    public static PrimitiveKind ofJavaClass(Class<?> cls) {
        if (cls == int.class) return INT;
        if (cls == long.class) return LONG;
        if (cls == float.class) return FLOAT;
        if (cls == double.class) return DOUBLE;
        if (cls == boolean.class) return BOOL;
        if (cls == byte.class) return BYTE;
        if (cls == short.class) return SHORT;
        if (cls == char.class) return CHAR;
        return NONE;
    }

    public static PrimitiveKind of(Type type) {
        type = Type.unrefined(type);
        if (type == Type.BYTE) {
            return BYTE;
        }
        if (type == Type.SHORT) {
            return SHORT;
        }
        if (type == Type.INT) {
            return INT;
        }
        if (type == Type.LONG) {
            return LONG;
        }
        if (type == Type.FLOAT16) {
            return FLOAT16;
        }
        if (type == Type.BFLOAT16) {
            return BFLOAT16;
        }
        if (type == Type.FLOAT) {
            return FLOAT;
        }
        if (type == Type.DOUBLE) {
            return DOUBLE;
        }
        if (type == Type.BOOL) {
            return BOOL;
        }
        if (type == Type.CHAR) {
            return CHAR;
        }
        return NONE;
    }

    /**
     * Unboxed storage primitive kind for {@code type}: returns {@link #INT} or {@link #LONG} for
     * {@link Type.FlagSet} ({@code BIP082-D1}), and {@link #of(Type)} for all other types.
     */
    public static PrimitiveKind storageOf(Type type) {
        if (type instanceof Type.FlagSet fs) {
            FlagSetLayout layout = fs.layout();
            return layout != null ? layout.storageKind() : INT;
        }
        return of(type);
    }
}
