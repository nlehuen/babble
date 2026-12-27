package org.babblelang.analysis.model;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import org.babblelang.runtime.jvm.Range;

/**
 * Fixed-schema built-in type families whose members are declaratively registered in {@link
 * CoreMemberRegistry} ({@code BIP098-D5}).
 */
public enum CoreTypeFamily {
    ARRAY(null, null),
    SLICE(null, null),
    RANGE(Range.class, "range"),
    LIST(List.class, "list"),
    SET(Set.class, "set"),
    SORTED_SET(SortedSet.class, "sortedset"),
    MAP(Map.class, "map"),
    SORTED_MAP(SortedMap.class, "sortedmap"),
    FLAGSET(null, "flagset"),
    FLAGSET_FACTORY(null, "flagset"),
    SCALAR(null, null),
    SCALAR_STATIC(null, null);

    private final Class<?> backingInterface;
    private final String collectionKind;

    CoreTypeFamily(Class<?> backingInterface, String collectionKind) {
        this.backingInterface = backingInterface;
        this.collectionKind = collectionKind;
    }

    public Class<?> backingInterface() {
        return backingInterface;
    }

    public String collectionKind() {
        return collectionKind;
    }

    public boolean isJavaCollection() {
        return this == LIST
                || this == SET
                || this == SORTED_SET
                || this == MAP
                || this == SORTED_MAP;
    }

    /** Classifies a receiver {@link Type} into its {@link CoreTypeFamily}, or {@code null}. */
    public static CoreTypeFamily ofReceiver(Type receiver) {
        if (receiver == null) {
            return null;
        }
        return switch (receiver) {
            case Type.Array ignored -> ARRAY;
            case Type.Slice ignored -> SLICE;
            case Type.FlagSet ignored -> FLAGSET;
            case Type.CoreFlagSet ignored -> FLAGSET_FACTORY;
            case JavaInstanceType ji -> ofJavaClass(ji.type());
            default -> {
                Type base = Type.unrefined(receiver);
                yield (base == Type.BYTE || base == Type.SHORT || base == Type.INT) ? SCALAR : null;
            }
        };
    }

    /** Classifies a Java runtime class into a {@link CoreTypeFamily}, or {@code null}. */
    public static CoreTypeFamily ofJavaClass(Class<?> cls) {
        if (cls == null) {
            return null;
        }
        if (cls == Range.class || Range.class.isAssignableFrom(cls)) {
            return RANGE;
        }
        if (List.class.isAssignableFrom(cls)) {
            return LIST;
        }
        if (SortedSet.class.isAssignableFrom(cls)) {
            return SORTED_SET;
        }
        if (Set.class.isAssignableFrom(cls)) {
            return SET;
        }
        if (SortedMap.class.isAssignableFrom(cls)) {
            return SORTED_MAP;
        }
        if (Map.class.isAssignableFrom(cls)) {
            return MAP;
        }
        return null;
    }
}
