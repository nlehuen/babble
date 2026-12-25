package org.babblelang.analysis.model;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Validated bitmask layout for a {@code flagset of E} type ({@code BIP082-D1}).
 *
 * <p>For symbolic enums ({@code <= 64} constants), constant {@code i} occupies bit {@code 1L << i},
 * lowering to {@link PrimitiveKind#INT} when {@code N <= 32} and {@link PrimitiveKind#LONG} when
 * {@code 33 <= N <= 64}. For value-backed {@code enum of int} and {@code enum of long}, every
 * canonical constant must have a distinct compile-time single-bit power-of-two value, and constant
 * {@code e} occupies its exact backing bit {@code e.value}.
 */
public final class FlagSetLayout {
    public static final int MAX_FLAGS = 64;

    private final TypeDescriptor enumDescriptor;
    private final PrimitiveKind storageKind;
    private final boolean sparse;
    private final long allMask;
    private final long[] ordinalBits;

    private FlagSetLayout(
            TypeDescriptor enumDescriptor,
            PrimitiveKind storageKind,
            boolean sparse,
            long allMask,
            long[] ordinalBits) {
        this.enumDescriptor = enumDescriptor;
        this.storageKind = storageKind;
        this.sparse = sparse;
        this.allMask = allMask;
        this.ordinalBits = ordinalBits;
    }

    public record Validation(FlagSetLayout layout, String error) {
        public boolean isValid() {
            return layout != null;
        }
    }

    /**
     * Validates {@code desc} as a {@code flagset of E} enum and computes its bitmask layout, or
     * returns a descriptive error message when invalid ({@code BIP082-D1}).
     */
    public static Validation validate(TypeDescriptor desc) {
        if (desc == null || !desc.isEnum()) {
            return new Validation(
                    null,
                    "flagset type argument must be a Babble enum"
                            + (desc != null ? ": " + desc.name : ""));
        }
        List<TypeDescriptor.EnumConstant> consts = desc.enumConstants;
        int n = consts.size();
        if (n > MAX_FLAGS) {
            return new Validation(
                    null,
                    "flagset enum cannot have more than 64 constants: " + desc.name + " has " + n);
        }
        if (!desc.hasEnumValue()) {
            PrimitiveKind kind = n <= 32 ? PrimitiveKind.INT : PrimitiveKind.LONG;
            long[] bits = new long[n];
            for (int i = 0; i < n; i++) {
                bits[i] = 1L << i;
            }
            long allMask = n == 0 ? 0L : (n == 64 ? -1L : ((1L << n) - 1L));
            return new Validation(new FlagSetLayout(desc, kind, false, allMask, bits), null);
        }
        Type backing = Type.unrefined(desc.enumValueType);
        if (backing != Type.INT && backing != Type.LONG) {
            return new Validation(
                    null,
                    "flagset enum backing type must be int or long: "
                            + desc.name
                            + " is enum of "
                            + (desc.enumValueType != null ? desc.enumValueType : "<unknown>"));
        }
        boolean wide = backing == Type.LONG;
        PrimitiveKind kind = wide ? PrimitiveKind.LONG : PrimitiveKind.INT;
        long[] bits = new long[n];
        long allMask = 0L;
        for (int i = 0; i < n; i++) {
            TypeDescriptor.EnumConstant c = consts.get(i);
            if (!c.hasConstValue()
                    || c.hasConstNull()
                    || !(c.constScalarValue() instanceof Number num)) {
                return new Validation(
                        null,
                        "flagset enum constant must have a compile-time power-of-two "
                                + (wide ? "long" : "int")
                                + " value: "
                                + desc.name
                                + "."
                                + c.name());
            }
            long bit;
            if (!wide) {
                int iv = num.intValue();
                if (iv == 0 || (iv & (iv - 1)) != 0) {
                    return new Validation(
                            null,
                            "flagset enum constant value must be a single-bit power of two: "
                                    + desc.name
                                    + "."
                                    + c.name()
                                    + " = "
                                    + iv);
                }
                bit = Integer.toUnsignedLong(iv);
            } else {
                long lv = num.longValue();
                if (lv == 0L || (lv & (lv - 1L)) != 0L) {
                    return new Validation(
                            null,
                            "flagset enum constant value must be a single-bit power of two: "
                                    + desc.name
                                    + "."
                                    + c.name()
                                    + " = "
                                    + lv
                                    + "L");
                }
                bit = lv;
            }
            if ((allMask & bit) != 0L) {
                return new Validation(
                        null,
                        "flagset enum constants must have distinct bit values: "
                                + desc.name
                                + "."
                                + c.name());
            }
            bits[i] = bit;
            allMask |= bit;
        }
        return new Validation(new FlagSetLayout(desc, kind, true, allMask, bits), null);
    }

    /** Returns the validated layout for {@code desc}, or {@code null} if invalid. */
    public static FlagSetLayout ofOrNull(TypeDescriptor desc) {
        return validate(desc).layout();
    }

    public TypeDescriptor enumDescriptor() {
        return enumDescriptor;
    }

    public PrimitiveKind storageKind() {
        return storageKind;
    }

    public boolean isWide() {
        return storageKind == PrimitiveKind.LONG;
    }

    public boolean isSparse() {
        return sparse;
    }

    /**
     * Bitwise OR of all canonical constant bits; stored unsigned in the low 32 bits when {@code
     * !isWide()}.
     */
    public long allMask() {
        return allMask;
    }

    public int intAllMask() {
        return (int) allMask;
    }

    public int constantCount() {
        return ordinalBits.length;
    }

    public long bitOfOrdinal(int ordinal) {
        return ordinalBits[ordinal];
    }

    public long[] ordinalBitsCopy() {
        return ordinalBits.clone();
    }

    public Type bitsType() {
        return isWide() ? Type.LONG : Type.INT;
    }

    /** Static {@code BIP047} bounds for {@code fs.size()}: always {@code 0..N}. */
    public Type sizeType() {
        return Type.bounded(Type.INT, IntBounds.of(0L, ordinalBits.length));
    }

    /**
     * Static {@code BIP047} bounds for {@code fs.bits} when non-negative, else {@code int/long}.
     */
    public Type boundedBitsType() {
        if (!isWide()) {
            if (allMask <= Integer.MAX_VALUE) {
                return Type.bounded(Type.INT, IntBounds.of(0L, allMask));
            }
            return Type.INT;
        }
        if (allMask >= 0L) {
            return Type.bounded(Type.LONG, IntBounds.of(0L, allMask));
        }
        return Type.LONG;
    }

    @Override
    public boolean equals(Object obj) {
        return obj instanceof FlagSetLayout other
                && enumDescriptor == other.enumDescriptor
                && storageKind == other.storageKind
                && sparse == other.sparse
                && allMask == other.allMask
                && Arrays.equals(ordinalBits, other.ordinalBits);
    }

    @Override
    public int hashCode() {
        return Objects.hash(enumDescriptor.id, storageKind, sparse, allMask);
    }
}
