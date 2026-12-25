package org.babblelang.runtime.jvm;

import java.util.List;

/**
 * Runtime contract implemented by interpreted Babble {@code enum} constants so {@link EnumRange}
 * and runtime helpers can read canonical ordinals and value lists uniformly alongside compiled
 * {@link Enum java.lang.Enum} classes ({@code BIP056-D12}, {@code BIP056-D15}).
 */
public interface BabbleEnumConstant {
    String name();

    int ordinal();

    List<?> enumValues();

    /** Bitmask for this constant in {@code flagset of E} ({@code BIP082-D1}). */
    default long enumFlagBit() {
        return 1L << ordinal();
    }
}
