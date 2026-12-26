package org.babblelang.ast;

import java.util.Objects;

/**
 * Lightweight identity-equality key wrapper for keying {@link
 * java.util.concurrent.ConcurrentHashMap} caches on immutable Java {@code record} AST nodes without
 * triggering recursive structural {@code equals}/{@code hashCode} ({@code BIP015-D6}).
 */
public final class IdentityKey<T> {
    private final T value;
    private final int hash;

    public IdentityKey(T value) {
        this.value = Objects.requireNonNull(value, "value");
        this.hash = System.identityHashCode(value);
    }

    public static <T> IdentityKey<T> of(T value) {
        return new IdentityKey<>(value);
    }

    public T value() {
        return value;
    }

    @Override
    public int hashCode() {
        return hash;
    }

    @Override
    public boolean equals(Object obj) {
        return obj instanceof IdentityKey<?> other && this.value == other.value;
    }
}
