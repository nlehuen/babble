package org.babblelang.runtime.jvm;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import org.babblelang.common.CallSite;

/**
 * Lazy {@link MethodHandle} adaptation for compiled Babble functions and class methods ({@code
 * BIP065-D3}).
 *
 * <p>Replaces compile-time {@code *$call} adapters, boxed-to-{@code $spec} forwarders, and {@code
 * FunctionBody}/{@code MethodBody} {@code LambdaMetafactory} hidden classes: every compiled
 * callable holds a single typed JVM {@link MethodHandle} (up to {@code 240} parameter slots and
 * {@code 64} optional parameters) and builds its dynamic {@code Object[]}/positional {@link
 * MethodHandle} adapters lazily only when invoked dynamically.
 */
public final class CallableHandles {
    private static final MethodHandles.Lookup LOOKUP = MethodHandles.lookup();
    private static final byte[] NO_WIDEN = new byte[0];

    private static final MethodHandle INVOKE_POSITIONAL_0;
    private static final MethodHandle INVOKE_POSITIONAL_1;
    private static final MethodHandle INVOKE_POSITIONAL_2;
    private static final MethodHandle ADAPT_REQUIRED_BOXED;
    private static final MethodHandle ADAPT_INT;
    private static final MethodHandle ADAPT_LONG;
    private static final MethodHandle ADAPT_DOUBLE;
    private static final MethodHandle ADAPT_BOOL;
    private static final MethodHandle ADAPT_BYTE;
    private static final MethodHandle ADAPT_SHORT;
    private static final MethodHandle ADAPT_FLOAT16;
    private static final MethodHandle ADAPT_BFLOAT16;
    private static final MethodHandle ADAPT_FLOAT;
    private static final MethodHandle ADAPT_CHAR;
    private static final MethodHandle BOX_FLOAT16;
    private static final MethodHandle BOX_BFLOAT16;
    private static final MethodHandle ADAPT_FLAGSET;
    private static final MethodHandle BOX_FLAGSET32;
    private static final MethodHandle BOX_FLAGSET64;
    private static final MethodHandle UNBOX_FLAGSET32;
    private static final MethodHandle UNBOX_FLAGSET64;

    static {
        try {
            INVOKE_POSITIONAL_0 =
                    LOOKUP.findStatic(
                            CallableHandles.class,
                            "invokePositional0",
                            MethodType.methodType(Object.class, Meta.class, Object[].class));
            INVOKE_POSITIONAL_1 =
                    LOOKUP.findStatic(
                            CallableHandles.class,
                            "invokePositional1",
                            MethodType.methodType(
                                    Object.class, Meta.class, Object.class, Object[].class));
            INVOKE_POSITIONAL_2 =
                    LOOKUP.findStatic(
                            CallableHandles.class,
                            "invokePositional2",
                            MethodType.methodType(
                                    Object.class,
                                    Meta.class,
                                    CompiledFunction.class,
                                    Object.class,
                                    Object[].class));
            ADAPT_REQUIRED_BOXED =
                    LOOKUP.findStatic(
                            CallableHandles.class,
                            "adaptRequiredBoxed",
                            MethodType.methodType(
                                    Object.class, String.class, byte.class, Object.class));
            ADAPT_INT =
                    LOOKUP.findStatic(
                            CallableHandles.class,
                            "adaptInt",
                            MethodType.methodType(
                                    int.class, String.class, byte.class, Object.class));
            ADAPT_LONG =
                    LOOKUP.findStatic(
                            CallableHandles.class,
                            "adaptLong",
                            MethodType.methodType(
                                    long.class, String.class, byte.class, Object.class));
            ADAPT_DOUBLE =
                    LOOKUP.findStatic(
                            CallableHandles.class,
                            "adaptDouble",
                            MethodType.methodType(
                                    double.class, String.class, byte.class, Object.class));
            ADAPT_BOOL =
                    LOOKUP.findStatic(
                            CallableHandles.class,
                            "adaptBool",
                            MethodType.methodType(boolean.class, String.class, Object.class));
            ADAPT_BYTE =
                    LOOKUP.findStatic(
                            CallableHandles.class,
                            "adaptByte",
                            MethodType.methodType(
                                    byte.class, String.class, byte.class, Object.class));
            ADAPT_SHORT =
                    LOOKUP.findStatic(
                            CallableHandles.class,
                            "adaptShort",
                            MethodType.methodType(
                                    short.class, String.class, byte.class, Object.class));
            ADAPT_FLOAT16 =
                    LOOKUP.findStatic(
                            CallableHandles.class,
                            "adaptFloat16",
                            MethodType.methodType(short.class, String.class, Object.class));
            ADAPT_BFLOAT16 =
                    LOOKUP.findStatic(
                            CallableHandles.class,
                            "adaptBFloat16",
                            MethodType.methodType(short.class, String.class, Object.class));
            ADAPT_FLOAT =
                    LOOKUP.findStatic(
                            CallableHandles.class,
                            "adaptFloat",
                            MethodType.methodType(
                                    float.class, String.class, byte.class, Object.class));
            ADAPT_CHAR =
                    LOOKUP.findStatic(
                            CallableHandles.class,
                            "adaptChar",
                            MethodType.methodType(char.class, String.class, Object.class));
            BOX_FLOAT16 =
                    LOOKUP.findStatic(
                            Float16.class,
                            "fromBits",
                            MethodType.methodType(Float16.class, short.class));
            BOX_BFLOAT16 =
                    LOOKUP.findStatic(
                            BFloat16.class,
                            "fromBits",
                            MethodType.methodType(BFloat16.class, short.class));
            ADAPT_FLAGSET =
                    LOOKUP.findStatic(
                            CallableHandles.class,
                            "adaptFlagSet",
                            MethodType.methodType(
                                    Object.class,
                                    FlagSetSpec.class,
                                    String.class,
                                    Class.class,
                                    Object.class));
            BOX_FLAGSET32 =
                    LOOKUP.findStatic(
                            BabbleFlagSet.class,
                            "box32",
                            MethodType.methodType(
                                    BabbleFlagSet.class,
                                    Class.class,
                                    String.class,
                                    String.class,
                                    boolean.class,
                                    int.class));
            BOX_FLAGSET64 =
                    LOOKUP.findStatic(
                            BabbleFlagSet.class,
                            "box64",
                            MethodType.methodType(
                                    BabbleFlagSet.class,
                                    Class.class,
                                    String.class,
                                    String.class,
                                    boolean.class,
                                    long.class));
            UNBOX_FLAGSET32 =
                    LOOKUP.findStatic(
                            BabbleFlagSet.class,
                            "unbox32",
                            MethodType.methodType(
                                    int.class, Object.class, String.class, String.class));
            UNBOX_FLAGSET64 =
                    LOOKUP.findStatic(
                            BabbleFlagSet.class,
                            "unbox64",
                            MethodType.methodType(
                                    long.class, Object.class, String.class, String.class));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private CallableHandles() {}

    /** Flag bit in {@code SiteConstants} bootstrap metadata: callable has a typed JVM entry. */
    public static final int FLAG_HAS_SPEC = 1;

    /** Flag bit in {@code SiteConstants} bootstrap metadata: variadic pack rest ({@code Tuple}). */
    public static final int FLAG_PACK_REST = 2;

    /** Flag bit in {@code SiteConstants} bootstrap metadata: omits {@code (self, thiz)} prefix. */
    public static final int FLAG_CAPTURE_FREE_STATIC = 4;

    /** Flag bit in {@code SiteConstants} bootstrap metadata: unboxed {@code float16} return. */
    public static final int FLAG_RET_FLOAT16 = 8;

    /** Flag bit in {@code SiteConstants} bootstrap metadata: unboxed {@code bfloat16} return. */
    public static final int FLAG_RET_BFLOAT16 = 16;

    /**
     * Parameter widen-rank marker for {@code float16} carried in JVM {@code short} ({@code '7'}).
     */
    public static final byte WIDEN_FLOAT16 = 6;

    /**
     * Parameter widen-rank marker for {@code bfloat16} carried in JVM {@code short} ({@code '8'}).
     */
    public static final byte WIDEN_BFLOAT16 = 7;

    /**
     * Decodes compact {@code '0'..'6'} widening ranks ({@code '0' -> -1}, {@code '1'..'6' ->
     * 0..5}).
     */
    public static byte[] unpackWidenRanks(String packed, int paramCount) {
        if (packed == null || packed.isEmpty()) {
            return NO_WIDEN;
        }
        byte[] out = new byte[paramCount];
        for (int i = 0; i < paramCount; i++) {
            out[i] = i < packed.length() ? (byte) (packed.charAt(i) - '1') : -1;
        }
        return out;
    }

    /**
     * Schema of an unboxed {@code flagset of E} parameter or return ({@code BIP082}): the typed JVM
     * entry holds a raw {@code int}/{@code long}, dynamic callers hold a {@link BabbleFlagSet}.
     */
    record FlagSetSpec(
            MethodHandles.Lookup lookup,
            String enumJvmName,
            String enumTypeId,
            String enumName,
            boolean sparse) {

        MethodHandle boxer(Class<?> storage) {
            Class<?> enumClass;
            try {
                enumClass =
                        Class.forName(
                                enumJvmName.replace('/', '.'),
                                false,
                                lookup.lookupClass().getClassLoader());
            } catch (ClassNotFoundException e) {
                throw new IllegalStateException(e);
            }
            return MethodHandles.insertArguments(
                    storage == long.class ? BOX_FLAGSET64 : BOX_FLAGSET32,
                    0,
                    enumClass,
                    enumTypeId,
                    enumName,
                    sparse);
        }

        MethodHandle unboxer(Class<?> storage) {
            return MethodHandles.insertArguments(
                    storage == long.class ? UNBOX_FLAGSET64 : UNBOX_FLAGSET32,
                    1,
                    enumTypeId,
                    display());
        }

        String display() {
            return "flagset of " + enumName;
        }

        Object unbox(Object raw, Class<?> storage) {
            if (storage == long.class) {
                return BabbleFlagSet.unbox64(raw, enumTypeId, display());
            }
            return BabbleFlagSet.unbox32(raw, enumTypeId, display());
        }

        MethodHandle requiredArgFilter(String paramName, Class<?> storage) {
            return MethodHandles.insertArguments(ADAPT_FLAGSET, 0, this, paramName, storage)
                    .asType(MethodType.methodType(storage, Object.class));
        }
    }

    /**
     * Decodes {@code ConstantPool.packFlagSets}: one entry per parameter plus a last one for the
     * return, or {@code null} when the callable has no unboxed flagset.
     */
    static FlagSetSpec[] unpackFlagSets(
            MethodHandles.Lookup lookup, String packed, int paramCount) {
        String[] parts = BabbleConstants.unpackStrings(packed);
        if (parts.length == 0) {
            return null;
        }
        FlagSetSpec[] out = new FlagSetSpec[paramCount + 1];
        for (int i = 0; i < parts.length; i += 5) {
            out[Integer.parseInt(parts[i])] =
                    new FlagSetSpec(
                            lookup,
                            parts[i + 1],
                            parts[i + 2],
                            parts[i + 3],
                            !parts[i + 4].isEmpty());
        }
        return out;
    }

    /**
     * Immutable per-declaration callable metadata shared across all closure instances of a compiled
     * function or class method.
     */
    public static final class Meta {
        private final MethodHandle target;
        private final boolean hasSpec;
        private final int prefixCount;
        private final boolean packRest;
        private final int required;
        private final int kwStart;
        private final int restIndex;
        private final String[] params;
        private final boolean[] optionalParams;
        private final int optionalCount;
        private final byte[] widenRanks;
        private final String[] paramChecks;
        private final String name;
        private final byte retHalfKind; // 0 = normal, 1 = float16, 2 = bfloat16
        private final FlagSetSpec[] flagSets; // null, or one per parameter plus the return

        private volatile MethodHandle spreader;
        private volatile MethodHandle arrayTarget;
        private volatile MethodHandle[] positionalCache;

        public Meta(
                MethodHandle target,
                boolean hasSpec,
                int prefixCount,
                boolean packRest,
                int required,
                int kwStart,
                int restIndex,
                String[] params,
                boolean[] optionalParams,
                byte[] widenRanks,
                String[] paramChecks,
                String name) {
            this(
                    target,
                    hasSpec,
                    prefixCount,
                    packRest,
                    required,
                    kwStart,
                    restIndex,
                    params,
                    optionalParams,
                    widenRanks,
                    paramChecks,
                    name,
                    (byte) 0,
                    null);
        }

        Meta(
                MethodHandle target,
                boolean hasSpec,
                int prefixCount,
                boolean packRest,
                int required,
                int kwStart,
                int restIndex,
                String[] params,
                boolean[] optionalParams,
                byte[] widenRanks,
                String[] paramChecks,
                String name,
                byte retHalfKind,
                FlagSetSpec[] flagSets) {
            this.target = target;
            this.hasSpec = hasSpec;
            this.prefixCount = prefixCount;
            this.packRest = packRest;
            this.required = required;
            this.kwStart = kwStart;
            this.restIndex = restIndex;
            this.params = params != null ? params : BabbleConstants.EMPTY_STRINGS;
            this.optionalParams =
                    optionalParams != null ? optionalParams : BabbleConstants.EMPTY_BOOLEANS;
            int opt = 0;
            for (boolean b : this.optionalParams) {
                if (b) {
                    opt++;
                }
            }
            this.optionalCount = opt;
            this.widenRanks = widenRanks != null ? widenRanks : NO_WIDEN;
            this.paramChecks = paramChecks != null && paramChecks.length > 0 ? paramChecks : null;
            this.name = name;
            this.retHalfKind = retHalfKind;
            this.flagSets = flagSets;
        }

        public MethodHandle target() {
            return target;
        }

        public boolean hasSpec() {
            return hasSpec;
        }

        public int prefixCount() {
            return prefixCount;
        }

        public boolean packRest() {
            return packRest;
        }

        public int required() {
            return required;
        }

        public int kwStart() {
            return kwStart;
        }

        public int restIndex() {
            return restIndex;
        }

        public String[] params() {
            return params;
        }

        public boolean[] optionalParams() {
            return optionalParams;
        }

        public int optionalCount() {
            return optionalCount;
        }

        public boolean isOptional(int index) {
            return index >= 0 && index < optionalParams.length && optionalParams[index];
        }

        public byte widenRank(int index) {
            return index >= 0 && index < widenRanks.length ? widenRanks[index] : -1;
        }

        public String[] paramChecks() {
            return paramChecks;
        }

        public String name() {
            return name;
        }

        public byte retHalfKind() {
            return retHalfKind;
        }

        /** Unboxed flagset schema of parameter {@code index}, or {@code null}. */
        FlagSetSpec flagSet(int index) {
            return flagSets != null ? flagSets[index] : null;
        }

        /** Unboxed flagset schema of the return value, or {@code null}. */
        FlagSetSpec returnFlagSet() {
            return flagSet(params.length);
        }

        MethodHandle boxReturn(MethodHandle h) {
            Class<?> ret = h.type().returnType();
            FlagSetSpec fs = returnFlagSet();
            if (fs != null && ret.isPrimitive()) {
                h = MethodHandles.filterReturnValue(h, fs.boxer(ret));
            } else if (retHalfKind == 1 && h.type().returnType() == short.class) {
                h = MethodHandles.filterReturnValue(h, BOX_FLOAT16);
            } else if (retHalfKind == 2 && h.type().returnType() == short.class) {
                h = MethodHandles.filterReturnValue(h, BOX_BFLOAT16);
            }
            return h.asType(h.type().changeReturnType(Object.class));
        }

        MethodHandle spreader() {
            MethodHandle h = spreader;
            if (h == null) {
                MethodType mt = target.type();
                h = boxReturn(target).asSpreader(Object[].class, mt.parameterCount());
                spreader = h;
            }
            return h;
        }

        MethodHandle arrayTarget() {
            MethodHandle h = arrayTarget;
            if (h == null) {
                if (prefixCount == 1) {
                    h =
                            target.asType(
                                    MethodType.methodType(
                                            Object.class,
                                            Object.class,
                                            Object[].class,
                                            String[].class,
                                            CallSite.class));
                } else {
                    h = target;
                }
                arrayTarget = h;
            }
            return h;
        }

        /**
         * Returns a positional {@code Object}-boxed {@link MethodHandle} for {@code arity} supplied
         * arguments (with {@code prefixCount} leading prefix parameters), or {@code null} when
         * variadic or out of arity bounds.
         */
        public MethodHandle positionalHandle(int arity) {
            if (!hasSpec || restIndex >= 0 || arity > params.length) {
                return null;
            }
            if (optionalCount == 0 && arity != params.length) {
                return null;
            }
            MethodHandle[] cache = positionalCache;
            if (cache == null) {
                synchronized (this) {
                    cache = positionalCache;
                    if (cache == null) {
                        cache = new MethodHandle[params.length + 1];
                        positionalCache = cache;
                    }
                }
            }
            MethodHandle h = cache[arity];
            if (h == null) {
                h = buildPositionalHandle(arity);
                cache[arity] = h;
            }
            return h;
        }

        private MethodHandle buildPositionalHandle(int arity) {
            if (optionalCount == 0) {
                // Pure zero-allocation direct filter chain for required-only callables.
                MethodType mt = target.type();
                MethodHandle h = target;
                if (prefixCount == 1 && mt.parameterType(0) != Object.class) {
                    h = h.asType(mt.changeParameterType(0, Object.class));
                    mt = h.type();
                }
                if (arity > 0) {
                    MethodHandle[] filters = new MethodHandle[arity];
                    for (int i = 0; i < arity; i++) {
                        Class<?> pType = mt.parameterType(prefixCount + i);
                        FlagSetSpec fs = flagSet(i);
                        filters[i] =
                                fs != null && pType.isPrimitive()
                                        ? fs.requiredArgFilter(params[i], pType)
                                        : buildRequiredArgFilter(params[i], pType, widenRank(i));
                    }
                    h = MethodHandles.filterArguments(h, prefixCount, filters);
                }
                return boxReturn(h);
            }
            MethodHandle base =
                    switch (prefixCount) {
                        case 0 -> INVOKE_POSITIONAL_0.bindTo(this);
                        case 1 -> INVOKE_POSITIONAL_1.bindTo(this);
                        default -> INVOKE_POSITIONAL_2.bindTo(this);
                    };
            if (arity == 0) {
                return MethodHandles.insertArguments(base, prefixCount, (Object) Arguments.NONE);
            }
            return base.asCollector(Object[].class, arity);
        }
    }

    private static MethodHandle buildRequiredArgFilter(
            String paramName, Class<?> paramType, byte widenRank) {
        if (paramType.isPrimitive()) {
            if (paramType == int.class) {
                return MethodHandles.insertArguments(ADAPT_INT, 0, paramName, widenRank);
            }
            if (paramType == double.class) {
                return MethodHandles.insertArguments(ADAPT_DOUBLE, 0, paramName, widenRank);
            }
            if (paramType == long.class) {
                return MethodHandles.insertArguments(ADAPT_LONG, 0, paramName, widenRank);
            }
            if (paramType == boolean.class) {
                return MethodHandles.insertArguments(ADAPT_BOOL, 0, paramName);
            }
            if (paramType == byte.class) {
                return MethodHandles.insertArguments(ADAPT_BYTE, 0, paramName, widenRank);
            }
            if (paramType == short.class) {
                if (widenRank == WIDEN_FLOAT16) {
                    return MethodHandles.insertArguments(ADAPT_FLOAT16, 0, paramName);
                }
                if (widenRank == WIDEN_BFLOAT16) {
                    return MethodHandles.insertArguments(ADAPT_BFLOAT16, 0, paramName);
                }
                return MethodHandles.insertArguments(ADAPT_SHORT, 0, paramName, widenRank);
            }
            if (paramType == float.class) {
                return MethodHandles.insertArguments(ADAPT_FLOAT, 0, paramName, widenRank);
            }
            if (paramType == char.class) {
                return MethodHandles.insertArguments(ADAPT_CHAR, 0, paramName);
            }
        }
        MethodHandle f =
                MethodHandles.insertArguments(ADAPT_REQUIRED_BOXED, 0, paramName, widenRank);
        return paramType == Object.class
                ? f
                : f.asType(MethodType.methodType(paramType, Object.class));
    }

    /** Dynamic invocation entry for {@link CompiledFunction#invoke}. */
    public static Object invokeFunction(
            Meta meta,
            CompiledFunction self,
            Object thiz,
            Object[] args,
            String[] names,
            CallSite site) {
        if (!meta.hasSpec()) {
            try {
                return meta.arrayTarget().invokeExact(self, thiz, args, names, site);
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Throwable t) {
                throw new BabbleException(t.getMessage(), t);
            }
        }
        return invokeSpread(meta, self, thiz, args, names, false);
    }

    /** Dynamic invocation entry for {@link CompiledMethod#invoke}. */
    public static Object invokeMethod(
            Meta meta, Object thiz, Object[] args, String[] names, CallSite site) {
        if (!meta.hasSpec()) {
            try {
                return meta.arrayTarget().invokeExact(thiz, args, names, site);
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Throwable t) {
                throw new BabbleException(t.getMessage(), t);
            }
        }
        return invokeSpread(meta, null, thiz, args, names, false);
    }

    /**
     * Dynamic invocation entry for compiled {@link BabbleClass} constructor handles ({@code
     * BIP065-I3}).
     */
    public static Object invokeConstructor(
            Meta meta, BabbleClass bc, Object[] args, String[] names) {
        return invokeSpread(meta, null, bc, args, names, true);
    }

    private static Object invokeSpread(
            Meta meta,
            CompiledFunction self,
            Object thiz,
            Object[] args,
            String[] names,
            boolean checkParamTypes) {
        String[] params = meta.params();
        int count = params.length;
        int restIndex = meta.restIndex();
        int kwStart = meta.kwStart();
        Arguments.Binder binder;
        if (restIndex >= 0) {
            binder =
                    meta.packRest()
                            ? Arguments.binderPackRest(params, kwStart, restIndex, args, names)
                            : Arguments.binder(params, kwStart, restIndex, args, names);
        } else if (kwStart < count) {
            binder = Arguments.binder(params, kwStart, args, names);
        } else {
            binder = Arguments.binder(params, args, names);
        }

        MethodType mt = meta.target().type();
        int prefix = meta.prefixCount();
        int optCount = meta.optionalCount();
        boolean hasMask = optCount > 0;
        Object[] fullArgs = new Object[prefix + count + (hasMask ? 1 : 0)];
        if (prefix == 1) {
            fullArgs[0] = thiz;
        } else if (prefix == 2) {
            fullArgs[0] = self;
            fullArgs[1] = thiz;
        }

        String[] checks = checkParamTypes ? meta.paramChecks() : null;
        long optMask = 0L;
        int optBit = 0;
        for (int i = 0; i < count; i++) {
            Object raw = binder.take(i);
            Class<?> pType = mt.parameterType(prefix + i);
            if (meta.isOptional(i)) {
                if (raw == Arguments.MISSING) {
                    optMask |= (1L << optBit);
                    fullArgs[prefix + i] = defaultValue(pType);
                } else {
                    raw = adaptAndCheckPresent(meta, raw, pType, checks, i);
                    fullArgs[prefix + i] = raw;
                }
                optBit++;
            } else {
                if (raw == Arguments.MISSING) {
                    throw Arguments.missing(params[i]);
                }
                raw = adaptAndCheckPresent(meta, raw, pType, checks, i);
                fullArgs[prefix + i] = raw;
            }
        }
        binder.rejectLeftovers();
        if (hasMask) {
            fullArgs[prefix + count] = boxMask(optMask, optCount);
        }
        try {
            return meta.spreader().invokeExact(fullArgs);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new BabbleException(t.getMessage(), t);
        }
    }

    private static Object adaptAndCheckPresent(
            Meta meta, Object raw, Class<?> pType, String[] checks, int index) {
        FlagSetSpec fs = meta.flagSet(index);
        if (fs != null && pType.isPrimitive()) {
            return fs.unbox(raw, pType);
        }
        byte widenRank = meta.widenRank(index);
        if (widenRank == WIDEN_FLOAT16 || widenRank == WIDEN_BFLOAT16) {
            if (checks != null && index < checks.length) {
                String desc = checks[index];
                if (desc != null && !desc.isEmpty()) {
                    raw = Types.check(raw, desc);
                }
            }
            if (!pType.isPrimitive()) {
                return raw;
            }
            return widenRank == WIDEN_FLOAT16
                    ? JavaTypes.unboxFloat16(raw)
                    : JavaTypes.unboxBFloat16(raw);
        }
        if (widenRank == 5) {
            raw = Values.toDouble(raw);
        } else if (widenRank >= 0) {
            raw = Values.widenNumeric(raw, widenRank);
        }
        if (checks != null && index < checks.length) {
            String desc = checks[index];
            if (desc != null && !desc.isEmpty()) {
                raw = Types.check(raw, desc);
            }
        }
        if (!pType.isPrimitive()) {
            return raw;
        }
        return adaptPresent(raw, pType, (byte) -1);
    }

    @SuppressWarnings("UnusedMethod") // Invoked via MethodHandle
    private static Object invokePositional0(Meta meta, Object[] args) {
        return invokePositional(meta, null, null, args);
    }

    @SuppressWarnings("UnusedMethod") // Invoked via MethodHandle
    private static Object invokePositional1(Meta meta, Object thiz, Object[] args) {
        return invokePositional(meta, null, thiz, args);
    }

    @SuppressWarnings("UnusedMethod") // Invoked via MethodHandle
    private static Object invokePositional2(
            Meta meta, CompiledFunction self, Object thiz, Object[] args) {
        return invokePositional(meta, self, thiz, args);
    }

    private static Object invokePositional(
            Meta meta, CompiledFunction self, Object thiz, Object[] args) {
        String[] params = meta.params();
        int count = params.length;
        MethodType mt = meta.target().type();
        int prefix = meta.prefixCount();
        int optCount = meta.optionalCount();
        boolean hasMask = optCount > 0;
        Object[] fullArgs = new Object[prefix + count + (hasMask ? 1 : 0)];
        if (prefix == 1) {
            fullArgs[0] = thiz;
        } else if (prefix == 2) {
            fullArgs[0] = self;
            fullArgs[1] = thiz;
        }
        long optMask = 0L;
        int optBit = 0;
        for (int i = 0; i < count; i++) {
            Object raw = i < args.length ? args[i] : Arguments.MISSING;
            Class<?> pType = mt.parameterType(prefix + i);
            if (meta.isOptional(i)) {
                if (raw == Arguments.MISSING) {
                    optMask |= (1L << optBit);
                    fullArgs[prefix + i] = defaultValue(pType);
                } else {
                    fullArgs[prefix + i] = adaptPresent(meta, i, raw, pType);
                }
                optBit++;
            } else {
                if (raw == Arguments.MISSING) {
                    throw Arguments.missing(params[i]);
                }
                fullArgs[prefix + i] = adaptPresent(meta, i, raw, pType);
            }
        }
        if (hasMask) {
            fullArgs[prefix + count] = boxMask(optMask, optCount);
        }
        try {
            return meta.spreader().invokeExact(fullArgs);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new BabbleException(t.getMessage(), t);
        }
    }

    private static Object adaptPresent(Meta meta, int index, Object raw, Class<?> pType) {
        FlagSetSpec fs = meta.flagSet(index);
        return fs != null && pType.isPrimitive()
                ? fs.unbox(raw, pType)
                : adaptPresent(raw, pType, meta.widenRank(index));
    }

    @SuppressWarnings("UnusedMethod") // Invoked via MethodHandle
    private static Object adaptFlagSet(
            FlagSetSpec fs, String paramName, Class<?> storage, Object raw) {
        if (raw == Arguments.MISSING) {
            throw Arguments.missing(paramName);
        }
        return fs.unbox(raw, storage);
    }

    private static Object adaptPresent(Object raw, Class<?> pType, byte widenRank) {
        if (widenRank == WIDEN_FLOAT16) {
            return pType == short.class ? JavaTypes.unboxFloat16(raw) : raw;
        }
        if (widenRank == WIDEN_BFLOAT16) {
            return pType == short.class ? JavaTypes.unboxBFloat16(raw) : raw;
        }
        if (widenRank == 5) {
            raw = Values.toDouble(raw);
        } else if (widenRank >= 0) {
            raw = Values.widenNumeric(raw, widenRank);
        }
        if (!pType.isPrimitive()) {
            return raw;
        }
        if (pType == int.class) return JavaTypes.unboxInt(raw);
        if (pType == double.class) return JavaTypes.unboxDouble(raw);
        if (pType == long.class) return JavaTypes.unboxLong(raw);
        if (pType == boolean.class) return JavaTypes.unboxBool(raw);
        if (pType == byte.class) return JavaTypes.unboxByte(raw);
        if (pType == short.class) return JavaTypes.unboxShort(raw);
        if (pType == float.class) return JavaTypes.unboxFloat(raw);
        if (pType == char.class) return JavaTypes.unboxChar(raw);
        return raw;
    }

    @SuppressWarnings("UnusedMethod") // Invoked via MethodHandle
    private static Object adaptRequiredBoxed(String paramName, byte widenRank, Object raw) {
        if (raw == Arguments.MISSING) {
            throw Arguments.missing(paramName);
        }
        if (widenRank == 5) {
            return Values.toDouble(raw);
        }
        if (widenRank >= 0) {
            return Values.widenNumeric(raw, widenRank);
        }
        return raw;
    }

    @SuppressWarnings("UnusedMethod") // Invoked via MethodHandle
    private static int adaptInt(String paramName, byte widenRank, Object raw) {
        if (raw == Arguments.MISSING) {
            throw Arguments.missing(paramName);
        }
        if (widenRank >= 0) {
            raw = Values.widenNumeric(raw, widenRank);
        }
        return JavaTypes.unboxInt(raw);
    }

    @SuppressWarnings("UnusedMethod") // Invoked via MethodHandle
    private static long adaptLong(String paramName, byte widenRank, Object raw) {
        if (raw == Arguments.MISSING) {
            throw Arguments.missing(paramName);
        }
        if (widenRank >= 0) {
            raw = Values.widenNumeric(raw, widenRank);
        }
        return JavaTypes.unboxLong(raw);
    }

    @SuppressWarnings("UnusedMethod") // Invoked via MethodHandle
    private static double adaptDouble(String paramName, byte widenRank, Object raw) {
        if (raw == Arguments.MISSING) {
            throw Arguments.missing(paramName);
        }
        if (widenRank == 5) {
            raw = Values.toDouble(raw);
        } else if (widenRank >= 0) {
            raw = Values.widenNumeric(raw, widenRank);
        }
        return JavaTypes.unboxDouble(raw);
    }

    @SuppressWarnings("UnusedMethod") // Invoked via MethodHandle
    private static boolean adaptBool(String paramName, Object raw) {
        if (raw == Arguments.MISSING) {
            throw Arguments.missing(paramName);
        }
        return JavaTypes.unboxBool(raw);
    }

    @SuppressWarnings("UnusedMethod") // Invoked via MethodHandle
    private static byte adaptByte(String paramName, byte widenRank, Object raw) {
        if (raw == Arguments.MISSING) {
            throw Arguments.missing(paramName);
        }
        if (widenRank >= 0) {
            raw = Values.widenNumeric(raw, widenRank);
        }
        return JavaTypes.unboxByte(raw);
    }

    @SuppressWarnings("UnusedMethod") // Invoked via MethodHandle
    private static short adaptShort(String paramName, byte widenRank, Object raw) {
        if (raw == Arguments.MISSING) {
            throw Arguments.missing(paramName);
        }
        if (widenRank >= 0) {
            raw = Values.widenNumeric(raw, widenRank);
        }
        return JavaTypes.unboxShort(raw);
    }

    @SuppressWarnings("UnusedMethod") // Invoked via MethodHandle
    private static short adaptFloat16(String paramName, Object raw) {
        if (raw == Arguments.MISSING) {
            throw Arguments.missing(paramName);
        }
        return JavaTypes.unboxFloat16(raw);
    }

    @SuppressWarnings("UnusedMethod") // Invoked via MethodHandle
    private static short adaptBFloat16(String paramName, Object raw) {
        if (raw == Arguments.MISSING) {
            throw Arguments.missing(paramName);
        }
        return JavaTypes.unboxBFloat16(raw);
    }

    @SuppressWarnings("UnusedMethod") // Invoked via MethodHandle
    private static float adaptFloat(String paramName, byte widenRank, Object raw) {
        if (raw == Arguments.MISSING) {
            throw Arguments.missing(paramName);
        }
        if (widenRank >= 0) {
            raw = Values.widenNumeric(raw, widenRank);
        }
        return JavaTypes.unboxFloat(raw);
    }

    @SuppressWarnings("UnusedMethod") // Invoked via MethodHandle
    private static char adaptChar(String paramName, Object raw) {
        if (raw == Arguments.MISSING) {
            throw Arguments.missing(paramName);
        }
        return JavaTypes.unboxChar(raw);
    }

    static Object boxMask(long mask, int optCount) {
        if (optCount <= 32) {
            return Integer.valueOf((int) mask);
        }
        return Long.valueOf(mask);
    }

    static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == int.class) return 0;
        if (type == double.class) return 0.0d;
        if (type == long.class) return 0L;
        if (type == boolean.class) return Boolean.FALSE;
        if (type == byte.class) return (byte) 0;
        if (type == short.class) return (short) 0;
        if (type == float.class) return 0.0f;
        if (type == char.class) return '\0';
        return null;
    }
}
