package org.babblelang.runtime.jvm;

import java.lang.invoke.MethodHandle;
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
            (bc, inst, args, names, site) -> {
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
    /**
     * The backing values of a per-evaluation enum for the current evaluation (or, outside any, the
     * latest one), or {@code null} before any evaluation has computed them.
     */
    public static Object[] perEvalValues(Class<?> enumJvmClass, BabbleClass latest) {
        BabbleClass bc = ScriptRuntime.compiledClass(enumJvmClass, latest);
        return bc != null ? bc.perEvalEnumValues() : null;
    }

    public static void checkUniqueValues(Object[] values) {
        for (int i = 0; i < values.length; i++) {
            Object v = values[i];
            for (int j = 0; j < i; j++) {
                if (Operators.structuralEqual(values[j], v)) {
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
            MethodHandle valueOfMh,
            MethodHandle fromValueMh) {
        MethodHandle exactValueOf =
                valueOfMh.asType(
                        java.lang.invoke.MethodType.methodType(Object.class, String.class));
        MethodHandle exactFromValue =
                fromValueMh != null
                        ? fromValueMh.asType(
                                java.lang.invoke.MethodType.methodType(Object.class, Object.class))
                        : null;
        registerEnumStatics(
                enumClass,
                valuesList,
                canonicalNames,
                aliasNames,
                aliasOrdinals,
                s -> {
                    try {
                        return exactValueOf.invokeExact(s);
                    } catch (RuntimeException | Error e) {
                        throw e;
                    } catch (Throwable t) {
                        throw new BabbleException(t.getMessage(), t);
                    }
                },
                exactFromValue == null
                        ? null
                        : v -> {
                            try {
                                return exactFromValue.invokeExact(v);
                            } catch (RuntimeException | Error e) {
                                throw e;
                            } catch (Throwable t) {
                                throw new BabbleException(t.getMessage(), t);
                            }
                        });
    }

    public static void registerEnumStatics(
            BabbleClass enumClass,
            List<?> valuesList,
            String[] canonicalNames,
            String[] aliasNames,
            int[] aliasOrdinals,
            Function<String, Object> valueOfFn,
            Function<Object, Object> fromValueFn) {
        ClassShape shape = enumClass.shape();
        enumClass.initStatic(
                shape.staticIndex("values"),
                (BabbleFunction) (thiz, rt, args, names, site) -> valuesList);
        enumClass.initStatic(
                shape.staticIndex("valueOf"),
                (BabbleFunction)
                        (thiz, rt, args, names, site) ->
                                args.length > 0 && args[0] instanceof String s
                                        ? valueOfFn.apply(s)
                                        : null);
        if (fromValueFn != null) {
            enumClass.initStatic(
                    shape.staticIndex("fromValue"),
                    (BabbleFunction)
                            (thiz, rt, args, names, site) ->
                                    fromValueFn.apply(args.length > 0 ? args[0] : null));
        }
        for (int i = 0; i < canonicalNames.length; i++) {
            enumClass.initStatic(shape.staticIndex(canonicalNames[i]), valuesList.get(i));
        }
        for (int i = 0; i < aliasNames.length; i++) {
            enumClass.initStatic(
                    shape.staticIndex(aliasNames[i]), valuesList.get(aliasOrdinals[i]));
        }
    }
}
