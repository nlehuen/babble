package org.babblelang.analysis.model;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;

/**
 * Declarative specification of Babble's core collection factories ({@code list}, {@code set},
 * {@code sortedset}, {@code map}, {@code sortedmap}, {@code entry}), shared between {@code
 * CollectionCallChecker} and {@code CollectionEffectAnalyzer}.
 *
 * <p>AST-free.
 */
public enum CoreCollectionSpec {
    LIST("list", List.class, 1, false, KeyProtocol.NONE, false),
    SET("set", Set.class, 1, false, KeyProtocol.HASH_EQ, false),
    SORTEDSET("sortedset", SortedSet.class, 1, false, KeyProtocol.COMPARE, true),
    MAP("map", Map.class, 2, true, KeyProtocol.HASH_EQ, false),
    SORTEDMAP("sortedmap", SortedMap.class, 2, true, KeyProtocol.COMPARE, true),
    ENTRY("entry", Map.Entry.class, 2, false, KeyProtocol.NONE, false),
    TUPLE("tuple", org.babblelang.runtime.jvm.Tuple.class, 0, false, KeyProtocol.NONE, false);

    public enum KeyProtocol {
        NONE,
        HASH_EQ,
        COMPARE
    }

    public final String kind;
    public final Class<?> backingInterface;
    public final int typeArity;
    public final boolean isMap;
    public final KeyProtocol keyProtocol;
    public final boolean throwsOnElements;

    CoreCollectionSpec(
            String kind,
            Class<?> backingInterface,
            int typeArity,
            boolean isMap,
            KeyProtocol keyProtocol,
            boolean throwsOnElements) {
        this.kind = kind;
        this.backingInterface = backingInterface;
        this.typeArity = typeArity;
        this.isMap = isMap;
        this.keyProtocol = keyProtocol;
        this.throwsOnElements = throwsOnElements;
    }

    public String kind() {
        return kind;
    }

    public boolean isSorted() {
        return keyProtocol == KeyProtocol.COMPARE;
    }

    public static CoreCollectionSpec of(String kind) {
        return switch (kind) {
            case "list" -> LIST;
            case "set" -> SET;
            case "sortedset" -> SORTEDSET;
            case "map" -> MAP;
            case "sortedmap" -> SORTEDMAP;
            case "entry" -> ENTRY;
            case "tuple" -> TUPLE;
            default -> throw new IllegalStateException("Unknown core collection: " + kind);
        };
    }
}
