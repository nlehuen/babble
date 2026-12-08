package org.babblelang.runtime.jvm;

import java.lang.invoke.MethodHandles;

/**
 * Direct runtime interface implemented by every compiled Babble class, record, object, and enum
 * ({@code BIP061-I6}). Replaces per-class {@code ClassValue} / {@code MethodHandle} reflection in
 * {@link BabbleObjects} while preserving {@link Object} (or {@link Enum}) as the direct superclass
 * ({@code BIP020-D18}).
 */
public interface BabbleCompiledObject {
    BabbleClass $babble$class();

    default ScriptRuntime $babble$rt() {
        return null;
    }

    default Object $babble$field(int index) {
        return null;
    }

    default void $babble$setField(int index, Object value) {
        throw new UnsupportedOperationException("Fields are immutable");
    }

    default boolean $babble$isDefined(int index) {
        return true;
    }

    default MethodHandles.Lookup $babble$lookup() {
        return null;
    }
}
