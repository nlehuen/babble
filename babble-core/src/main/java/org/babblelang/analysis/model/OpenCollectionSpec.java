package org.babblelang.analysis.model;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;

/**
 * Declarative specification of Babble's six open built-in collection interfaces ({@code BIP106-D1}
 * – {@code BIP106-D4}, {@code BIP106-D9}): {@code list}, {@code set}, {@code sortedset}, {@code
 * map}, {@code sortedmap}, and {@code entry}.
 *
 * <p>AST-free.
 */
public enum OpenCollectionSpec {
    LIST(
            "list",
            "OpenList",
            List.class,
            1,
            List.of("size", "get"),
            List.of("set", "add", "removeAt"),
            Set.of(
                    "set",
                    "add",
                    "removeAt",
                    "remove",
                    "addAll",
                    "clear",
                    "replaceAll",
                    "sort",
                    "removeIf",
                    "addFirst",
                    "addLast",
                    "removeFirst",
                    "removeLast")),
    SET(
            "set",
            "OpenSet",
            Set.class,
            1,
            List.of("size", "contains", "iterator"),
            List.of("add", "remove"),
            Set.of("add", "remove", "addAll", "clear", "removeIf", "removeAll", "retainAll")),
    SORTEDSET(
            "sortedset",
            "OpenSortedSet",
            SortedSet.class,
            1,
            List.of("size", "contains", "iterator", "comparator"),
            List.of("add", "remove"),
            Set.of("add", "remove", "addAll", "clear", "removeIf", "removeAll", "retainAll")),
    MAP(
            "map",
            "OpenMap",
            Map.class,
            2,
            List.of("size", "get", "containsKey", "entrySet"),
            List.of("put", "remove"),
            Set.of(
                    "put",
                    "remove",
                    "putAll",
                    "clear",
                    "getOrFill",
                    "putIfAbsent",
                    "replace",
                    "replaceAll",
                    "compute",
                    "computeIfAbsent",
                    "computeIfPresent",
                    "merge")),
    SORTEDMAP(
            "sortedmap",
            "OpenSortedMap",
            SortedMap.class,
            2,
            List.of("size", "get", "containsKey", "entrySet", "comparator"),
            List.of("put", "remove"),
            Set.of(
                    "put",
                    "remove",
                    "putAll",
                    "clear",
                    "getOrFill",
                    "putIfAbsent",
                    "replace",
                    "replaceAll",
                    "compute",
                    "computeIfAbsent",
                    "computeIfPresent",
                    "merge")),
    ENTRY(
            "entry",
            "OpenEntry",
            Map.Entry.class,
            2,
            List.of("getKey", "getValue"),
            List.of("setValue"),
            Set.of("setValue"));

    /** Internal stdlib module holding the canonical pure-Babble interface definitions. */
    public static final String MODULE_PATH = "std/internal/open_collections";

    /** Object protocol methods locked to contents semantics ({@code BIP106-D9}). */
    public static final Set<String> LOCKED_OBJECT_METHODS =
            Set.of("equals", "hashCode", "toString");

    private static final Set<String> CLOSED_BUILTIN_TYPES =
            Set.of(
                    "array",
                    "slice",
                    "tensor",
                    "tuple",
                    "flagset",
                    "range",
                    "exception",
                    "any",
                    "nothing",
                    "void",
                    "null",
                    "bool",
                    "byte",
                    "short",
                    "int",
                    "long",
                    "char",
                    "float16",
                    "bfloat16",
                    "float",
                    "double",
                    "string",
                    "dim");

    public final String keyword;
    public final String exportName;
    public final Class<?> javaInterface;
    public final int typeArity;
    public final List<String> requiredReadMembers;
    public final List<String> requiredWriteMembers;
    public final Set<String> changingMembers;

    OpenCollectionSpec(
            String keyword,
            String exportName,
            Class<?> javaInterface,
            int typeArity,
            List<String> requiredReadMembers,
            List<String> requiredWriteMembers,
            Set<String> changingMembers) {
        this.keyword = keyword;
        this.exportName = exportName;
        this.javaInterface = javaInterface;
        this.typeArity = typeArity;
        this.requiredReadMembers = requiredReadMembers;
        this.requiredWriteMembers = requiredWriteMembers;
        this.changingMembers = changingMembers;
    }

    public OpenCollectionSpec parentSpec() {
        return switch (this) {
            case SORTEDSET -> SET;
            case SORTEDMAP -> MAP;
            default -> null;
        };
    }

    /** Whether {@code this} is equal to or a sub-interface of {@code target}. */
    public boolean isSubSpecOf(OpenCollectionSpec target) {
        return this == target || parentSpec() == target;
    }

    public static OpenCollectionSpec byKeyword(String name) {
        if (name == null) {
            return null;
        }
        return switch (name) {
            case "list" -> LIST;
            case "set" -> SET;
            case "sortedset" -> SORTEDSET;
            case "map" -> MAP;
            case "sortedmap" -> SORTEDMAP;
            case "entry" -> ENTRY;
            default -> null;
        };
    }

    public static OpenCollectionSpec byExportName(String exportName) {
        if (exportName == null) {
            return null;
        }
        return switch (exportName) {
            case "OpenList" -> LIST;
            case "OpenSet" -> SET;
            case "OpenSortedSet" -> SORTEDSET;
            case "OpenMap" -> MAP;
            case "OpenSortedMap" -> SORTEDMAP;
            case "OpenEntry" -> ENTRY;
            default -> null;
        };
    }

    public static OpenCollectionSpec byJavaInterface(Class<?> cls) {
        if (cls == null) {
            return null;
        }
        if (cls == List.class) {
            return LIST;
        }
        if (cls == SortedSet.class) {
            return SORTEDSET;
        }
        if (cls == Set.class) {
            return SET;
        }
        if (cls == SortedMap.class) {
            return SORTEDMAP;
        }
        if (cls == Map.class) {
            return MAP;
        }
        if (cls == Map.Entry.class) {
            return ENTRY;
        }
        return null;
    }

    /**
     * Most specific open collection spec assignable to {@code cls} (e.g. {@code SortedSet.class ->
     * SORTEDSET}, {@code Collection.class -> null}).
     */
    public static OpenCollectionSpec forTargetJavaType(Class<?> cls) {
        if (cls == null) {
            return null;
        }
        if (SortedSet.class.isAssignableFrom(cls)) {
            return SORTEDSET;
        }
        if (Set.class.isAssignableFrom(cls)) {
            return SET;
        }
        if (List.class.isAssignableFrom(cls)) {
            return LIST;
        }
        if (SortedMap.class.isAssignableFrom(cls)) {
            return SORTEDMAP;
        }
        if (Map.class.isAssignableFrom(cls)) {
            return MAP;
        }
        if (Map.Entry.class.isAssignableFrom(cls)) {
            return ENTRY;
        }
        return null;
    }

    /** Whether {@code name} names a closed built-in type rejected in {@code implements}. */
    public static boolean isClosedBuiltinType(String name) {
        return name != null && CLOSED_BUILTIN_TYPES.contains(name);
    }
}
