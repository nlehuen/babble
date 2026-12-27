package org.babblelang.analysis.model;

import java.util.Objects;

/**
 * A Babble generic type parameter declared on a class, interface, type alias, function def/literal,
 * or function type ({@code BIP098-D2}).
 */
public final class TypeVar implements Type {
    public enum Kind {
        TYPE,
        DIM,
        SHAPE
    }

    private final SymbolId owner;
    private final String name;
    private final int index;
    private final boolean variadic;
    private final Kind kind;
    private volatile Type bound;

    public TypeVar(SymbolId owner, String name, int index) {
        this(owner, name, index, null, false, Kind.TYPE);
    }

    public TypeVar(SymbolId owner, String name, int index, Type bound) {
        this(owner, name, index, bound, false, Kind.TYPE);
    }

    public TypeVar(SymbolId owner, String name, int index, Type bound, boolean variadic) {
        this(owner, name, index, bound, variadic, Kind.TYPE);
    }

    public TypeVar(
            SymbolId owner, String name, int index, Type bound, boolean variadic, Kind kind) {
        this.owner = owner;
        this.name = name;
        this.index = index;
        this.bound = bound;
        this.variadic = variadic;
        this.kind = kind != null ? kind : Kind.TYPE;
    }

    public Kind kind() {
        return kind;
    }

    public boolean isDim() {
        return kind == Kind.DIM;
    }

    public boolean isShape() {
        return kind == Kind.SHAPE;
    }

    public boolean isVariadic() {
        return variadic;
    }

    public SymbolId owner() {
        return owner;
    }

    public String name() {
        return name;
    }

    public int index() {
        return index;
    }

    /** Declared upper bound, or null when unbounded (effective bound {@link Type#NULLABLE_ANY}). */
    public Type bound() {
        return bound;
    }

    public Type effectiveBound() {
        return bound != null ? bound : Type.NULLABLE_ANY;
    }

    public void setBound(Type bound) {
        this.bound = bound;
    }

    @Override
    public boolean equals(Object o) {
        return this == o
                || (o instanceof TypeVar other
                        && index == other.index
                        && Objects.equals(owner, other.owner)
                        && Objects.equals(name, other.name));
    }

    @Override
    public int hashCode() {
        return Objects.hash(owner, name, index);
    }

    @Override
    public String toString() {
        return name;
    }
}
