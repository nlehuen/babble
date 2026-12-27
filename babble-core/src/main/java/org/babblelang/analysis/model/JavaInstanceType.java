package org.babblelang.analysis.model;

import java.util.List;

/** An instance of a Java class, as a constructor returns it ({@code BIP098-D2}). */
public record JavaInstanceType(
        Class<?> type, List<Type> typeArguments, List<Capability> typeArgCapabilities)
        implements Type {
    public JavaInstanceType {
        typeArguments = typeArguments != null ? List.copyOf(typeArguments) : List.of();
        typeArgCapabilities = Type.normalizeCaps(typeArguments, typeArgCapabilities);
    }

    public JavaInstanceType(Class<?> type) {
        this(type, List.of(), List.of());
    }

    public JavaInstanceType(Class<?> type, List<Type> typeArguments) {
        this(type, typeArguments, List.of());
    }

    public Capability typeArgCapability(int index) {
        return index >= 0 && index < typeArgCapabilities.size()
                ? typeArgCapabilities.get(index)
                : Capability.CONST_SHARED;
    }

    public JavaInstanceType withCapabilities(List<Capability> caps) {
        return new JavaInstanceType(type, typeArguments, caps);
    }

    @Override
    public String toString() {
        String name = coreCollectionDisplayName(type);
        return typeArguments.isEmpty()
                ? name
                : name + TypeWalk.formatTypeArgs(typeArguments, typeArgCapabilities);
    }

    private static String coreCollectionDisplayName(Class<?> type) {
        if (type == java.util.List.class) {
            return "list";
        }
        if (type == java.util.Set.class) {
            return "set";
        }
        if (type == java.util.SortedSet.class) {
            return "sortedset";
        }
        if (type == java.util.Map.class) {
            return "map";
        }
        if (type == java.util.SortedMap.class) {
            return "sortedmap";
        }
        if (type == java.util.Map.Entry.class) {
            return "entry";
        }
        if (type == org.babblelang.runtime.jvm.Range.class) {
            return "range";
        }
        if (type == org.babblelang.runtime.jvm.BabbleException.class) {
            return "exception";
        }
        return type.getName();
    }
}
