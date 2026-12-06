package org.babblelang.runtime.jvm;

import java.util.List;
import java.util.function.Function;
import org.babblelang.common.ClassShape;

/**
 * Runtime helpers used by compiled Babble {@code enum} classes ({@code BIP056-D12}): instantiation
 * rejection, runtime backing-value uniqueness checking, and registering built-in static members on
 * the singleton {@link BabbleClass}.
 */
public final class EnumRuntime {
    private EnumRuntime() {}

    /** Singleton {@link ClassBody} that rejects direct construction of a Babble {@code enum}. */
    public static final ClassBody CANNOT_INSTANTIATE =
            (bc, inst, rt, args, names, site) -> {
                throw cannotInstantiate(bc.name());
            };

    public static BabbleException cannotInstantiate(String name) {
        return new BabbleException(
                "Cannot instantiate enum: "
                        + name
                        + ". Use enum constants or "
                        + name
                        + ".fromValue(...)");
    }

    /**
     * Checks that all backing values are distinct under Babble {@code ==} ({@link
     * Operators#equal}), throwing {@link BabbleException} on the first duplicate.
     */
    public static void checkUniqueValues(Object[] values) {
        for (int i = 0; i < values.length; i++) {
            Object v = values[i];
            for (int j = 0; j < i; j++) {
                if (Operators.equal(values[j], v)) {
                    throw new BabbleException("Duplicate enum value: " + ErrorFormat.format(v));
                }
            }
        }
    }

    /**
     * Populates static slots on {@code enumClass} for {@code values}, {@code valueOf}, optional
     * {@code fromValue}, canonical constants, and aliases.
     */
    public static void registerEnumStatics(
            BabbleClass enumClass,
            List<?> valuesList,
            String[] canonicalNames,
            String[] aliasNames,
            int[] aliasOrdinals,
            Function<String, Object> valueOfFn,
            Function<Object, Object> fromValueFn) {
        ClassShape shape = enumClass.shape();
        int valuesIdx = shape.staticIndex("values");
        if (valuesIdx >= 0) {
            BabbleFunction fn = (thiz, rt, args, names, site) -> valuesList;
            enumClass.initStatic(valuesIdx, fn);
        }
        int valueOfIdx = shape.staticIndex("valueOf");
        if (valueOfIdx >= 0) {
            BabbleFunction fn =
                    (thiz, rt, args, names, site) -> {
                        String key = args.length > 0 && args[0] instanceof String s ? s : null;
                        return key != null ? valueOfFn.apply(key) : null;
                    };
            enumClass.initStatic(valueOfIdx, fn);
        }
        if (fromValueFn != null) {
            int fromValueIdx = shape.staticIndex("fromValue");
            if (fromValueIdx >= 0) {
                BabbleFunction fn =
                        (thiz, rt, args, names, site) -> {
                            Object arg = args.length > 0 ? args[0] : null;
                            return fromValueFn.apply(arg);
                        };
                enumClass.initStatic(fromValueIdx, fn);
            }
        }
        for (int i = 0; i < canonicalNames.length; i++) {
            int sIdx = shape.staticIndex(canonicalNames[i]);
            if (sIdx >= 0) {
                enumClass.initStatic(sIdx, valuesList.get(i));
            }
        }
        for (int i = 0; i < aliasNames.length; i++) {
            int sIdx = shape.staticIndex(aliasNames[i]);
            if (sIdx >= 0) {
                enumClass.initStatic(sIdx, valuesList.get(aliasOrdinals[i]));
            }
        }
    }
}
