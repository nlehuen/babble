package org.babblelang.analysis.model;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import org.babblelang.runtime.jvm.BabbleException;
import org.babblelang.runtime.jvm.CharRange;
import org.babblelang.runtime.jvm.ComparableRange;
import org.babblelang.runtime.jvm.DoubleRange;
import org.babblelang.runtime.jvm.EnumRange;
import org.babblelang.runtime.jvm.IntRange;
import org.babblelang.runtime.jvm.LongRange;
import org.babblelang.runtime.jvm.Range;

/**
 * Target-neutral classification of Babble's core {@code exception} and {@code range} backing types
 * so backend-neutral passes and non-JVM backends (such as WebAssembly 3.0) never need to import or
 * hardcode {@code org.babblelang.runtime.jvm.*} classes or package names ({@code BIP098-D3}).
 */
public final class CoreRuntimeTypes {
    private CoreRuntimeTypes() {}

    /** Core language runtime type kinds recognized across backends. */
    public enum Kind {
        EXCEPTION(false),
        RANGE(true),
        INT_RANGE(true),
        CHAR_RANGE(true),
        LONG_RANGE(true),
        DOUBLE_RANGE(true),
        ENUM_RANGE(true),
        COMPARABLE_RANGE(true);

        private final boolean range;

        Kind(boolean range) {
            this.range = range;
        }

        public boolean isRange() {
            return range;
        }
    }

    private static final Map<Class<?>, Kind> BY_CLASS;
    private static final Map<String, Kind> BY_NAME;

    static {
        Map<Class<?>, Kind> byClass = new HashMap<>();
        byClass.put(BabbleException.class, Kind.EXCEPTION);
        byClass.put(Range.class, Kind.RANGE);
        byClass.put(IntRange.class, Kind.INT_RANGE);
        byClass.put(CharRange.class, Kind.CHAR_RANGE);
        byClass.put(LongRange.class, Kind.LONG_RANGE);
        byClass.put(DoubleRange.class, Kind.DOUBLE_RANGE);
        byClass.put(EnumRange.class, Kind.ENUM_RANGE);
        byClass.put(ComparableRange.class, Kind.COMPARABLE_RANGE);
        BY_CLASS = Collections.unmodifiableMap(byClass);

        Map<String, Kind> byName = new HashMap<>();
        for (Map.Entry<Class<?>, Kind> e : byClass.entrySet()) {
            byName.put(e.getKey().getName(), e.getValue());
        }
        BY_NAME = Collections.unmodifiableMap(byName);
    }

    public static Kind ofClass(Class<?> cls) {
        return BY_CLASS.get(cls);
    }

    public static Kind ofClassName(String fqcn) {
        return BY_NAME.get(fqcn);
    }

    public static boolean isException(Class<?> cls) {
        return BY_CLASS.get(cls) == Kind.EXCEPTION;
    }

    public static boolean isExceptionName(String fqcn) {
        return BY_NAME.get(fqcn) == Kind.EXCEPTION;
    }

    public static boolean isRange(Class<?> cls) {
        Kind k = BY_CLASS.get(cls);
        return k != null && k.isRange();
    }
}
