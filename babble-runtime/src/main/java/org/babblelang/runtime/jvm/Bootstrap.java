package org.babblelang.runtime.jvm;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.MutableCallSite;
import java.util.Arrays;
import org.babblelang.common.CallSite;
import org.babblelang.common.ClassShape;
import org.babblelang.runtime.jvm.natives.java.JavaClass;
import org.babblelang.runtime.jvm.natives.java.JavaLinker;
import org.babblelang.runtime.jvm.natives.java.JavaPackage;

/**
 * The bootstrap methods of compiled code's {@code invokedynamic} instructions (compiler phase 3):
 * calls and member selections, each site with its own inline cache.
 *
 * <p>A site starts unlinked. Each time it sees a receiver its cache doesn't cover, it does the work
 * the generic way, then adds a guarded fast path for that kind of receiver in front of what it had.
 * Past {@link #MAX_DEPTH} entries, or for a receiver no fast path applies to, it settles on the
 * generic path for good. Errors are never cached: a select that fails links nothing.
 */
public final class Bootstrap {
    /** The number of fast paths a site keeps before it goes generic. */
    static final int MAX_DEPTH = 4;

    private static final MethodHandles.Lookup LOOKUP = MethodHandles.lookup();
    private static final MethodHandle CALL_FALLBACK;
    private static final MethodHandle CALL_GENERIC;
    private static final MethodType CALL =
            MethodType.methodType(
                    Object.class,
                    ScriptRuntime.class,
                    Object[].class,
                    String[].class,
                    CallSite.class);
    private static final MethodHandle CALLABLE_CALL;
    private static final MethodHandle CURRENT_RUNTIME;
    private static final MethodHandle IS_FUNCTION;
    private static final MethodHandle IS_FUNCTION_SPEC;
    private static final MethodHandle IS_BOUND_FUNCTION;
    private static final MethodHandle IS_BOUND_FUNCTION_SPEC;
    private static final MethodHandle IS_BOUND_METHOD;
    private static final MethodHandle BOUND_FUNCTION;
    private static final MethodHandle RECEIVER;
    private static final MethodHandle TYPED_CALL_FALLBACK;
    private static final MethodHandle TYPED_CALL_GENERIC_OPT;
    private static final MethodHandle SELECT_FALLBACK;
    private static final MethodHandle SELECT_GENERIC;
    private static final MethodHandle IS_CLASS;
    private static final MethodHandle IS_SAME;
    private static final MethodHandle MEMBER;
    private static final MethodHandle METHOD;
    private static final MethodHandle BABBLE_FIELD;
    private static final MethodHandle REQUIRE_MEMBER_DEFINED;
    private static final MethodHandle EXPORT_AT;
    private static final MethodHandle NAME_LOOKUP;
    private static final MethodHandle NAME_FALLBACK;
    private static final MethodHandle IS_SAME_NS;
    private static final MethodHandle IS_SAME_NS_AND_EPOCH;
    private static final MethodHandle SLOT_GET;
    private static final MethodHandle BOX_FLOAT16;
    private static final MethodHandle BOX_BFLOAT16;
    private static final MethodHandle UNBOX_FLOAT16;
    private static final MethodHandle UNBOX_BFLOAT16;

    static {
        try {
            MethodType call =
                    MethodType.methodType(
                            Object.class,
                            Callable.class,
                            String[].class,
                            CallSite.class,
                            Object[].class);
            CURRENT_RUNTIME =
                    LOOKUP.findStatic(
                            ScriptRuntime.class,
                            "current",
                            MethodType.methodType(ScriptRuntime.class));
            NAME_LOOKUP =
                    LOOKUP.findVirtual(
                            NameCache.class,
                            "lookup",
                            MethodType.methodType(Object.class, Namespace.class));
            NAME_FALLBACK =
                    LOOKUP.findStatic(
                            Bootstrap.class,
                            "nameFallback",
                            MethodType.methodType(Object.class, NameCache.class, Namespace.class));
            IS_SAME_NS =
                    LOOKUP.findStatic(
                            Bootstrap.class,
                            "isSameNs",
                            MethodType.methodType(boolean.class, Namespace.class, Namespace.class));
            IS_SAME_NS_AND_EPOCH =
                    LOOKUP.findStatic(
                            Bootstrap.class,
                            "isSameNsAndEpoch",
                            MethodType.methodType(
                                    boolean.class, Namespace.class, int.class, Namespace.class));
            SLOT_GET = LOOKUP.findVirtual(Slot.class, "get", MethodType.methodType(Object.class));
            CALL_FALLBACK =
                    LOOKUP.findStatic(
                            Bootstrap.class,
                            "callFallback",
                            MethodType.methodType(Object.class, CallCache.class, Object[].class));
            CALL_GENERIC = LOOKUP.findStatic(Bootstrap.class, "callGeneric", call);
            CALLABLE_CALL = LOOKUP.findVirtual(Callable.class, "call", CALL);
            IS_FUNCTION =
                    LOOKUP.findStatic(
                            Bootstrap.class,
                            "isFunction",
                            MethodType.methodType(
                                    boolean.class, CallableHandles.Meta.class, Callable.class));
            IS_FUNCTION_SPEC = IS_FUNCTION;
            IS_BOUND_FUNCTION =
                    LOOKUP.findStatic(
                            Bootstrap.class,
                            "isBoundFunction",
                            MethodType.methodType(
                                    boolean.class, CallableHandles.Meta.class, Callable.class));
            IS_BOUND_FUNCTION_SPEC = IS_BOUND_FUNCTION;
            IS_BOUND_METHOD =
                    LOOKUP.findStatic(
                            Bootstrap.class,
                            "isBoundMethod",
                            MethodType.methodType(
                                    boolean.class, CompiledMethod.class, Callable.class));
            BOUND_FUNCTION =
                    LOOKUP.findStatic(
                            Bootstrap.class,
                            "boundFunction",
                            MethodType.methodType(CompiledFunction.class, Callable.class));
            RECEIVER =
                    LOOKUP.findStatic(
                            Bootstrap.class,
                            "receiver",
                            MethodType.methodType(Object.class, Callable.class));
            TYPED_CALL_FALLBACK =
                    LOOKUP.findStatic(
                            Bootstrap.class,
                            "typedCallFallback",
                            MethodType.methodType(
                                    Object.class, TypedCallCache.class, Object[].class));
            TYPED_CALL_GENERIC_OPT =
                    LOOKUP.findStatic(
                            Bootstrap.class,
                            "typedCallGenericOpt",
                            MethodType.methodType(
                                    Object.class,
                                    int.class,
                                    Callable.class,
                                    CallSite.class,
                                    Object[].class));
            SELECT_FALLBACK =
                    LOOKUP.findStatic(
                            Bootstrap.class,
                            "selectFallback",
                            MethodType.methodType(Object.class, SelectCache.class, Object.class));
            SELECT_GENERIC =
                    LOOKUP.findStatic(
                            Members.class,
                            "select",
                            MethodType.methodType(
                                    Object.class, Object.class, String.class, String.class));
            IS_CLASS =
                    LOOKUP.findStatic(
                            Bootstrap.class,
                            "isClass",
                            MethodType.methodType(boolean.class, Class.class, Object.class));
            IS_SAME =
                    LOOKUP.findStatic(
                            Bootstrap.class,
                            "isSame",
                            MethodType.methodType(boolean.class, Object.class, Object.class));
            MEMBER =
                    LOOKUP.findStatic(
                            Classes.class,
                            "member",
                            MethodType.methodType(Object.class, Object.class, String.class));
            METHOD =
                    LOOKUP.findStatic(
                            Bootstrap.class,
                            "method",
                            MethodType.methodType(
                                    Object.class, Object.class, Object.class, String.class));
            BABBLE_FIELD =
                    LOOKUP.findVirtual(
                            BabbleCompiledObject.class,
                            "$babble$field",
                            MethodType.methodType(Object.class, int.class));
            REQUIRE_MEMBER_DEFINED =
                    LOOKUP.findStatic(
                            Bootstrap.class,
                            "requireMemberDefined",
                            MethodType.methodType(
                                    void.class, Object.class, int.class, String.class));
            EXPORT_AT =
                    LOOKUP.findVirtual(
                            Module.class,
                            "exportAt",
                            MethodType.methodType(Object.class, int.class));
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
            UNBOX_FLOAT16 =
                    LOOKUP.findStatic(
                            JavaTypes.class,
                            "unboxFloat16",
                            MethodType.methodType(short.class, Object.class));
            UNBOX_BFLOAT16 =
                    LOOKUP.findStatic(
                            JavaTypes.class,
                            "unboxBFloat16",
                            MethodType.methodType(short.class, Object.class));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private Bootstrap() {}

    // ------------------------------------------------------------------ names

    /**
     * {@code name(Namespace ns) -> Object}: {@code ns.lookup(variable)}, inline-caching the
     * resolved slot or constant final value for the namespaces the site sees ({@code BIP014-I3},
     * {@code BIP034-I4}).
     *
     * <p>For initialized {@code def} slots ({@code slot.isFinal() && slot.isSet()}), the call site
     * links a guarded {@link MethodHandles#constant} so HotSpot C2 constant-folds the resolved
     * function, class, module, or constant directly. Mutable {@code var} slots link a guarded
     * direct {@link Slot#get()} handle. Past {@link #MAX_DEPTH} distinct namespaces/epochs, the
     * site settles on a 1-entry {@link Resolution} cache without degrading to uncached scope walks.
     * Uninitialized slots throw before linking and are never cached.
     */
    public static java.lang.invoke.CallSite name(
            MethodHandles.Lookup lookup, String name, MethodType type, String variable) {
        return new NameCache(type, variable);
    }

    static final class NameCache extends MutableCallSite {
        private final String name;
        private final MethodHandle polymorphic;
        private int depth;

        /**
         * Fallback 1-entry cache used once a site exceeds {@link #MAX_DEPTH} distinct namespaces.
         */
        private Resolution last;

        NameCache(MethodType type, String name) {
            super(type);
            this.name = name;
            this.polymorphic = NAME_LOOKUP.bindTo(this).asType(type);
            setTarget(NAME_FALLBACK.bindTo(this).asType(type));
        }

        private record Resolution(
                Namespace namespace,
                Slot<Object> slot,
                int epoch,
                boolean ownSlot,
                boolean constant,
                Object value) {}

        Object lookup(Namespace namespace) {
            Resolution r = last;
            if (r != null
                    && r.namespace == namespace
                    && (r.ownSlot || r.epoch == Namespace.epoch())) {
                return r.constant ? r.value : r.slot.get();
            }
            // A miss costs the walk the uncached lookup does, and the resolution it keeps.
            int epoch = Namespace.epoch();
            Slot<Object> slot = namespace.resolve(name);
            boolean ownSlot = namespace.isOwnSlot(name, slot);
            Object value = slot.get();
            last = new Resolution(namespace, slot, epoch, ownSlot, slot.isFinal(), value);
            return value;
        }

        synchronized void relink(Namespace namespace, Slot<Object> slot, int epoch, Object value) {
            boolean ownSlot = namespace.isOwnSlot(name, slot);
            if (depth > MAX_DEPTH || (!ownSlot && Namespace.epoch() != epoch)) {
                return;
            }
            if (++depth > MAX_DEPTH) {
                last = new Resolution(namespace, slot, epoch, ownSlot, slot.isFinal(), value);
                setTarget(polymorphic);
                return;
            }
            MethodHandle test =
                    ownSlot
                            ? MethodHandles.insertArguments(IS_SAME_NS, 0, namespace)
                            : MethodHandles.insertArguments(
                                    IS_SAME_NS_AND_EPOCH, 0, namespace, epoch);
            MethodHandle fast =
                    slot.isFinal()
                            ? MethodHandles.dropArguments(
                                    MethodHandles.constant(Object.class, value), 0, Namespace.class)
                            : MethodHandles.dropArguments(
                                    SLOT_GET.bindTo(slot), 0, Namespace.class);
            setTarget(MethodHandles.guardWithTest(test, fast.asType(type()), getTarget()));
        }
    }

    @SuppressWarnings("UnusedMethod") // Invoked via MethodHandles.Lookup
    private static Object nameFallback(NameCache cache, Namespace namespace) {
        int epoch = Namespace.epoch();
        Slot<Object> slot = namespace.resolve(cache.name);
        Object value = slot.get();
        cache.relink(namespace, slot, epoch, value);
        return value;
    }

    @SuppressWarnings("UnusedMethod") // Invoked via MethodHandles.Lookup
    private static boolean isSameNs(Namespace expected, Namespace actual) {
        return actual == expected;
    }

    @SuppressWarnings("UnusedMethod") // Invoked via MethodHandles.Lookup
    private static boolean isSameNsAndEpoch(
            Namespace expected, int expectedEpoch, Namespace actual) {
        return actual == expected && Namespace.epoch() == expectedEpoch;
    }

    // ------------------------------------------------------------------ calls

    /**
     * {@code call(Callable callee, ScriptRuntime rt, String[] names, CallSite site, Object a0,
     * ...)}: the arguments of the call, spread. The callee was checked callable before they were
     * evaluated.
     */
    public static java.lang.invoke.CallSite call(
            MethodHandles.Lookup lookup, String name, MethodType type) {
        return new CallCache(type);
    }

    static final class CallCache extends MutableCallSite {
        private final MethodHandle fallback;
        private final MethodHandle generic;
        private int depth;

        CallCache(MethodType type) {
            super(type);
            int arguments = type.parameterCount() - 3;
            fallback =
                    CALL_FALLBACK
                            .bindTo(this)
                            .asCollector(Object[].class, type.parameterCount())
                            .asType(type);
            generic =
                    (arguments == 0
                                    ? MethodHandles.insertArguments(
                                            CALL_GENERIC, 3, (Object) Arguments.NONE)
                                    : CALL_GENERIC.asCollector(Object[].class, arguments))
                            .asType(type);
            setTarget(fallback);
        }

        int arguments() {
            return type().parameterCount() - 3;
        }

        synchronized void relink(Callable callee, String[] names, Object[] args) {
            if (depth > MAX_DEPTH) {
                return;
            }
            if (++depth > MAX_DEPTH) {
                setTarget(generic);
                return;
            }
            MethodHandle test = names == null ? callTest(callee, arguments()) : null;
            MethodHandle[] java =
                    test == null && names == null ? JavaLinker.call(callee, args, type()) : null;
            MethodHandle fast;
            if (test != null) {
                fast =
                        MethodHandles.dropArguments(
                                callTarget(callee, arguments()), 1, String[].class, CallSite.class);
            } else if (java != null) {
                // A Java method, for arguments of these kinds: its method handle.
                test = java[0];
                fast = java[1];
            } else {
                // Any other callee: its own call method, for callees of its class only, so
                // that each site has its own profile instead of sharing callGeneric's.
                test =
                        IS_CLASS.bindTo(callee.getClass())
                                .asType(MethodType.methodType(boolean.class, Callable.class));
                fast = typedCall(callee.getClass(), arguments());
            }
            setTarget(MethodHandles.guardWithTest(test, fast.asType(type()), getTarget()));
        }
    }

    @SuppressWarnings("UnusedMethod") // Invoked via MethodHandles.Lookup
    private static Object callFallback(CallCache cache, Object[] all) {
        Callable callee = (Callable) all[0];
        String[] names = (String[]) all[1];
        CallSite site = (CallSite) all[2];
        Object[] args = all.length == 3 ? Arguments.NONE : Arrays.copyOfRange(all, 3, all.length);
        cache.relink(callee, names, args);
        return callee.call(ScriptRuntime.current(), args, names, site);
    }

    /**
     * {@code callee.call(ScriptRuntime.current(), args, names, site)} for a callee of that class,
     * as {@code (Callable callee, String[] names, CallSite site, Object a0, ...)}.
     */
    private static MethodHandle typedCall(Class<?> type, int arguments) {
        MethodHandle h;
        try {
            h = MethodHandles.publicLookup().findVirtual(type, "call", CALL);
        } catch (ReflectiveOperationException e) {
            // A class this can't name: through the interface, cast to the class all the same.
            h = CALLABLE_CALL.asType(CALL.insertParameterTypes(0, type));
        }
        h = MethodHandles.collectArguments(h, 1, CURRENT_RUNTIME);
        // (C, Object[], String[], CallSite) -> (C, String[], CallSite, Object[])
        h =
                MethodHandles.permuteArguments(
                        h,
                        MethodType.methodType(
                                Object.class, type, String[].class, CallSite.class, Object[].class),
                        0,
                        3,
                        1,
                        2);
        return arguments == 0
                ? MethodHandles.insertArguments(h, 3, (Object) Arguments.NONE)
                : h.asCollector(Object[].class, arguments);
    }

    @SuppressWarnings("UnusedMethod") // Invoked via MethodHandles.Lookup
    private static Object callGeneric(
            Callable callee, String[] names, CallSite site, Object[] args) {
        return callee.call(ScriptRuntime.current(), args, names, site);
    }

    /** The guard of a fast path for this callee, or null if none applies. */
    private static MethodHandle callTest(Callable callee, int arguments) {
        if (callee instanceof CompiledFunction f
                && f.meta().positionalHandle(arguments) != null
                && arguments >= f.minArity()
                && arguments <= f.maxArity()) {
            return IS_FUNCTION.bindTo(f.meta());
        }
        if (callee instanceof BoundMethod bound) {
            if (bound.function() instanceof CompiledFunction f
                    && f.meta().positionalHandle(arguments) != null
                    && arguments >= f.minArity()
                    && arguments <= f.maxArity()) {
                return IS_BOUND_FUNCTION.bindTo(f.meta());
            }
            if (bound.function() instanceof CompiledMethod m
                    && m.meta().positionalHandle(arguments) != null
                    && arguments >= m.minArity()
                    && arguments <= m.maxArity()) {
                return IS_BOUND_METHOD.bindTo(m);
            }
        }
        return null;
    }

    /**
     * The fast path for a callee that passed its guard: its positional {@link MethodHandle} entry
     * point taking {@code (Callable callee, Object a0, ...)}.
     */
    private static MethodHandle callTarget(Callable callee, int arguments) {
        if (callee instanceof CompiledFunction f) {
            MethodHandle h = f.meta().positionalHandle(arguments);
            if (f.meta().prefixCount() == 0) {
                return MethodHandles.dropArguments(h, 0, Callable.class);
            }
            h = MethodHandles.insertArguments(h, 1, Undefined.UNBOUND);
            return h.asType(h.type().changeParameterType(0, Callable.class));
        }
        BoundMethod bound = (BoundMethod) callee;
        if (bound.function() instanceof CompiledFunction f) {
            MethodHandle h = f.meta().positionalHandle(arguments);
            if (f.meta().prefixCount() == 0) {
                return MethodHandles.dropArguments(h, 0, Callable.class);
            }
            h = MethodHandles.filterArguments(h, 0, BOUND_FUNCTION, RECEIVER);
            int[] reorder = new int[h.type().parameterCount()];
            for (int i = 1; i < reorder.length; i++) {
                reorder[i] = i - 1;
            }
            return MethodHandles.permuteArguments(h, h.type().dropParameterTypes(0, 1), reorder);
        }
        CompiledMethod m = (CompiledMethod) bound.function();
        return MethodHandles.filterArguments(m.meta().positionalHandle(arguments), 0, RECEIVER);
    }

    /**
     * {@code typedCall(Callable callee, ScriptRuntime rt, CallSite site, <args...>)<ret>}: a
     * statically typed positional Babble call with primitive parameters or return value,
     * inline-caching the callee's {@code $spec} entry point.
     */
    public static java.lang.invoke.CallSite typedCall(
            MethodHandles.Lookup lookup, String name, MethodType type) {
        return new TypedCallCache(type, 0, null, null);
    }

    /**
     * {@code typedCallOpt(Callable callee, ScriptRuntime rt, CallSite site, <args...>)<ret>} with a
     * constant {@code missingBits} mask (bit {@code i} set when argument {@code i} was omitted and
     * uses its default, {@code BIP021-D3}).
     */
    public static java.lang.invoke.CallSite typedCallOpt(
            MethodHandles.Lookup lookup, String name, MethodType type, int missingBits) {
        return new TypedCallCache(type, missingBits, null, null);
    }

    /**
     * {@code typedCallTagged(Callable callee, CallSite site, <args...>)<ret>} with a constant
     * {@code missingBits} mask and a {@code tags} string ({@code tags.charAt(0)} for return, {@code
     * tags.charAt(1 + i)} for argument {@code i}: {@code 'h'} = {@code float16}, {@code 'b'} =
     * {@code bfloat16}, {@code '.'} = normal) so JVM {@code short}-carried half-floats box/unbox
     * through {@link Float16}/{@link BFloat16} instead of {@link Short} ({@code BIP033-D7}).
     */
    public static java.lang.invoke.CallSite typedCallTagged(
            MethodHandles.Lookup lookup,
            String name,
            MethodType type,
            int missingBits,
            String tags) {
        return new TypedCallCache(type, missingBits, tags, null);
    }

    /**
     * {@link #typedCallTagged} for a call that carries a {@code flagset of E} ({@code BIP082}) as a
     * raw {@code int}/{@code long} argument or result. A callee whose typed entry takes the same
     * carriers is still called without boxing; any other one gets and gives {@link BabbleFlagSet}s.
     */
    public static java.lang.invoke.CallSite typedCallFlagSets(
            MethodHandles.Lookup lookup,
            String name,
            MethodType type,
            int missingBits,
            String tags,
            String packedFlagSets) {
        return new TypedCallCache(
                type,
                missingBits,
                tags.isEmpty() ? null : tags,
                CallableHandles.unpackFlagSets(lookup, packedFlagSets, type.parameterCount() - 2));
    }

    static final class TypedCallCache extends MutableCallSite {
        private final MethodHandle generic;
        private final int missingBits;
        private final String tags;
        private final CallableHandles.FlagSetSpec[] flagSets;
        private int depth;

        TypedCallCache(
                MethodType type,
                int missingBits,
                String tags,
                CallableHandles.FlagSetSpec[] flagSets) {
            super(type);
            this.missingBits = missingBits;
            this.tags = tags;
            this.flagSets = flagSets;
            int arguments = type.parameterCount() - 2;
            MethodHandle rawFallback =
                    TYPED_CALL_FALLBACK
                            .bindTo(this)
                            .asCollector(Object[].class, type.parameterCount());
            MethodHandle fallback = adaptBoxedToCallType(rawFallback);
            MethodHandle rawGeneric;
            if (missingBits == 0) {
                MethodHandle noNames =
                        MethodHandles.insertArguments(CALL_GENERIC, 1, new Object[] {null});
                rawGeneric =
                        arguments == 0
                                ? MethodHandles.insertArguments(noNames, 2, (Object) Arguments.NONE)
                                : noNames.asCollector(Object[].class, arguments);
            } else {
                MethodHandle optGeneric =
                        MethodHandles.insertArguments(TYPED_CALL_GENERIC_OPT, 0, missingBits);
                rawGeneric = optGeneric.asCollector(Object[].class, arguments);
            }
            this.generic = adaptBoxedToCallType(rawGeneric);
            setTarget(fallback);
        }

        private MethodHandle adaptBoxedToCallType(MethodHandle h) {
            MethodType callType = type();
            if (tags == null && flagSets == null) {
                return h.asType(callType);
            }
            int arguments = callType.parameterCount() - 2;
            // Box half-float and flagset arguments before entering Object parameters.
            MethodHandle[] argFilters = null;
            for (int i = 0; i < arguments; i++) {
                Class<?> carried = callType.parameterType(2 + i);
                Class<?> boxed = h.type().parameterType(2 + i);
                if (!carried.isPrimitive() || boxed.isPrimitive()) {
                    continue;
                }
                char tag = tagAt(1 + i);
                MethodHandle box = null;
                if (tag == 'h' || tag == 'b') {
                    box = tag == 'h' ? BOX_FLOAT16 : BOX_BFLOAT16;
                } else if (flagSets != null && flagSets[i] != null) {
                    box = flagSets[i].boxer(carried);
                }
                if (box != null) {
                    if (argFilters == null) {
                        argFilters = new MethodHandle[arguments];
                    }
                    argFilters[i] = box.asType(MethodType.methodType(boxed, carried));
                }
            }
            MethodHandle adapted =
                    argFilters != null ? MethodHandles.filterArguments(h, 2, argFilters) : h;
            Class<?> ret = callType.returnType();
            char retTag = tagAt(0);
            MethodHandle unbox = null;
            if (retTag == 'h' || retTag == 'b') {
                unbox = retTag == 'h' ? UNBOX_FLOAT16 : UNBOX_BFLOAT16;
            } else if (flagSets != null && flagSets[arguments] != null) {
                unbox = flagSets[arguments].unboxer(ret);
            }
            if (unbox != null && ret.isPrimitive()) {
                adapted =
                        MethodHandles.filterReturnValue(
                                adapted.asType(adapted.type().changeReturnType(Object.class)),
                                unbox);
            }
            return adapted.asType(callType);
        }

        private char tagAt(int index) {
            return tags != null && index < tags.length() ? tags.charAt(index) : '.';
        }

        int arguments() {
            return type().parameterCount() - 2;
        }

        synchronized void relink(Callable callee) {
            if (depth > MAX_DEPTH) {
                return;
            }
            if (++depth > MAX_DEPTH) {
                setTarget(generic);
                return;
            }
            int arguments = arguments();
            MethodHandle test = null;
            MethodHandle fast = null;
            if (callee instanceof CompiledFunction f && f.spec() != null && f.restIndex() < 0) {
                MethodHandle adapted = adaptSpec(f.meta(), type(), missingBits, tags);
                if (adapted != null) {
                    test = IS_FUNCTION_SPEC.bindTo(f.meta());
                    if (f.meta().prefixCount() == 0) {
                        fast =
                                MethodHandles.dropArguments(
                                                adapted, 0, Callable.class, CallSite.class)
                                        .asType(type());
                    } else {
                        MethodHandle h =
                                MethodHandles.insertArguments(adapted, 1, Undefined.UNBOUND);
                        fast = MethodHandles.dropArguments(h, 1, CallSite.class).asType(type());
                    }
                }
            } else if (callee instanceof BoundMethod bound) {
                if (bound.function() instanceof CompiledMethod m
                        && m.spec() != null
                        && m.restIndex() < 0) {
                    MethodHandle adapted = adaptSpec(m.meta(), type(), missingBits, tags);
                    if (adapted != null) {
                        test = IS_BOUND_METHOD.bindTo(m);
                        MethodHandle h =
                                adapted.asType(adapted.type().changeParameterType(0, Object.class));
                        h = MethodHandles.filterArguments(h, 0, RECEIVER);
                        fast = MethodHandles.dropArguments(h, 1, CallSite.class).asType(type());
                    }
                } else if (bound.function() instanceof CompiledFunction f
                        && f.spec() != null
                        && f.restIndex() < 0) {
                    MethodHandle adapted = adaptSpec(f.meta(), type(), missingBits, tags);
                    if (adapted != null) {
                        test = IS_BOUND_FUNCTION_SPEC.bindTo(f.meta());
                        if (f.meta().prefixCount() == 0) {
                            fast =
                                    MethodHandles.dropArguments(
                                                    adapted, 0, Callable.class, CallSite.class)
                                            .asType(type());
                        } else {
                            MethodHandle h =
                                    MethodHandles.filterArguments(
                                            adapted, 0, BOUND_FUNCTION, RECEIVER);
                            int[] reorder = new int[h.type().parameterCount()];
                            for (int i = 1; i < reorder.length; i++) {
                                reorder[i] = i - 1;
                            }
                            h =
                                    MethodHandles.permuteArguments(
                                            h, h.type().dropParameterTypes(0, 1), reorder);
                            fast = MethodHandles.dropArguments(h, 1, CallSite.class).asType(type());
                        }
                    }
                }
            }
            if (test == null) {
                test = callTest(callee, arguments);
                if (test != null) {
                    MethodHandle target = callTarget(callee, arguments);
                    if (missingBits != 0) {
                        for (int i = 0; i < arguments && i < 32; i++) {
                            if ((missingBits & (1 << i)) != 0) {
                                target =
                                        MethodHandles.insertArguments(
                                                target, 1 + i, Arguments.MISSING);
                                target =
                                        MethodHandles.dropArguments(
                                                target, 1 + i, type().parameterType(2 + i));
                            }
                        }
                    }
                    fast =
                            adaptBoxedToCallType(
                                    MethodHandles.dropArguments(target, 1, CallSite.class));
                } else if (missingBits != 0) {
                    test =
                            IS_CLASS.bindTo(callee.getClass())
                                    .asType(MethodType.methodType(boolean.class, Callable.class));
                    fast = generic;
                } else {
                    test =
                            IS_CLASS.bindTo(callee.getClass())
                                    .asType(MethodType.methodType(boolean.class, Callable.class));
                    MethodHandle callWithRt =
                            MethodHandles.collectArguments(CALLABLE_CALL, 1, CURRENT_RUNTIME);
                    MethodHandle noNames =
                            MethodHandles.insertArguments(
                                    MethodHandles.permuteArguments(
                                            callWithRt,
                                            MethodType.methodType(
                                                    Object.class,
                                                    Callable.class,
                                                    String[].class,
                                                    CallSite.class,
                                                    Object[].class),
                                            0,
                                            3,
                                            1,
                                            2),
                                    1,
                                    new Object[] {null});
                    MethodHandle rawFast =
                            arguments == 0
                                    ? MethodHandles.insertArguments(
                                            noNames, 2, (Object) Arguments.NONE)
                                    : noNames.asCollector(Object[].class, arguments);
                    fast = adaptBoxedToCallType(rawFast);
                }
            }
            setTarget(MethodHandles.guardWithTest(test, fast, getTarget()));
        }

        private static MethodHandle adaptSpec(
                CallableHandles.Meta meta, MethodType callType, int missingBits, String tags) {
            MethodHandle spec = meta.target();
            MethodType specType = spec.type();
            int prefix = meta.prefixCount();
            int optCount = meta.optionalCount();
            boolean hasMask = optCount > 0;
            int k = callType.parameterCount() - 2;
            int n = specType.parameterCount() - prefix - (hasMask ? 1 : 0);
            if (k > n || !typesCompatible(specType.returnType(), callType.returnType())) {
                return null;
            }
            char retTag = (tags != null && !tags.isEmpty()) ? tags.charAt(0) : '.';
            byte expectedRetHalf = retTag == 'h' ? (byte) 1 : (retTag == 'b' ? (byte) 2 : (byte) 0);
            if (meta.retHalfKind() != expectedRetHalf) {
                return null;
            }
            if (!hasMask) {
                if (k != n || missingBits != 0) {
                    return null;
                }
            }
            for (int i = 0; i < k; i++) {
                boolean omitted = i < 32 && (missingBits & (1 << i)) != 0;
                if (omitted) {
                    if (!meta.isOptional(i)) {
                        return null;
                    }
                } else {
                    char argTag =
                            (tags != null && (1 + i) < tags.length()) ? tags.charAt(1 + i) : '.';
                    byte wRank = meta.widenRank(i);
                    boolean calleeHalf =
                            wRank == CallableHandles.WIDEN_FLOAT16
                                    || wRank == CallableHandles.WIDEN_BFLOAT16;
                    boolean callHalf = argTag == 'h' || argTag == 'b';
                    if (calleeHalf || callHalf) {
                        boolean match =
                                (argTag == 'h' && wRank == CallableHandles.WIDEN_FLOAT16)
                                        || (argTag == 'b'
                                                && wRank == CallableHandles.WIDEN_BFLOAT16);
                        if (!match
                                || specType.parameterType(prefix + i) != short.class
                                || callType.parameterType(2 + i) != short.class) {
                            return null;
                        }
                    } else if ((wRank >= 0 && !callType.parameterType(2 + i).isPrimitive())
                            || !typesCompatible(
                                    specType.parameterType(prefix + i),
                                    callType.parameterType(2 + i))) {
                        return null;
                    }
                }
            }
            for (int i = k; i < n; i++) {
                if (!meta.isOptional(i)) {
                    return null;
                }
            }
            MethodHandle h = spec;
            if (hasMask) {
                long calleeMask = 0L;
                int optBit = 0;
                for (int i = 0; i < n; i++) {
                    if (meta.isOptional(i)) {
                        if (i >= k || (i < 32 && (missingBits & (1 << i)) != 0)) {
                            calleeMask |= (1L << optBit);
                        }
                        optBit++;
                    }
                }
                Object maskArg = CallableHandles.boxMask(calleeMask, optCount);
                h = MethodHandles.insertArguments(h, prefix + n, maskArg);
            }
            if (k < n) {
                Object[] padValues = new Object[n - k];
                for (int i = k; i < n; i++) {
                    padValues[i - k] = defaultValue(specType.parameterType(prefix + i));
                }
                h = MethodHandles.insertArguments(h, prefix + k, padValues);
            }
            if (missingBits != 0) {
                for (int i = 0; i < k && i < 32; i++) {
                    if ((missingBits & (1 << i)) != 0) {
                        Class<?> expectedType = specType.parameterType(prefix + i);
                        Class<?> incomingType = callType.parameterType(2 + i);
                        if (expectedType != incomingType) {
                            h =
                                    MethodHandles.insertArguments(
                                            h,
                                            prefix + i,
                                            new Object[] {defaultValue(expectedType)});
                            h = MethodHandles.dropArguments(h, prefix + i, incomingType);
                        }
                    }
                }
            }
            return h;
        }

        private static boolean typesCompatible(Class<?> a, Class<?> b) {
            return a == b || (!a.isPrimitive() && !b.isPrimitive());
        }

        private static Object defaultValue(Class<?> type) {
            if (!type.isPrimitive()) {
                return null;
            }
            if (type == boolean.class) return Boolean.FALSE;
            if (type == byte.class) return (byte) 0;
            if (type == short.class) return (short) 0;
            if (type == char.class) return '\0';
            if (type == int.class) return 0;
            if (type == long.class) return 0L;
            if (type == float.class) return 0.0f;
            if (type == double.class) return 0.0d;
            return null;
        }
    }

    @SuppressWarnings("UnusedMethod") // Invoked via MethodHandles.Lookup
    private static Object typedCallGenericOpt(
            int missingBits, Callable callee, CallSite site, Object[] args) {
        if (missingBits != 0) {
            for (int i = 0; i < args.length && i < 32; i++) {
                if ((missingBits & (1 << i)) != 0) {
                    args[i] = Arguments.MISSING;
                }
            }
        }
        return callee.call(ScriptRuntime.current(), args, null, site);
    }

    @SuppressWarnings("UnusedMethod") // Invoked via MethodHandles.Lookup
    private static Object typedCallFallback(TypedCallCache cache, Object[] all) {
        Callable callee = (Callable) all[0];
        CallSite site = (CallSite) all[1];
        Object[] args = all.length == 2 ? Arguments.NONE : Arrays.copyOfRange(all, 2, all.length);
        if (cache.missingBits != 0) {
            for (int i = 0; i < args.length && i < 32; i++) {
                if ((cache.missingBits & (1 << i)) != 0) {
                    args[i] = Arguments.MISSING;
                }
            }
        }
        Object result = callee.call(ScriptRuntime.current(), args, null, site);
        cache.relink(callee);
        return result;
    }

    @SuppressWarnings("UnusedMethod") // Invoked via MethodHandles.Lookup
    private static boolean isFunction(CallableHandles.Meta meta, Callable callee) {
        return callee instanceof CompiledFunction f && f.meta() == meta;
    }

    @SuppressWarnings("UnusedMethod") // Invoked via MethodHandles.Lookup
    private static boolean isBoundFunction(CallableHandles.Meta meta, Callable callee) {
        return callee instanceof BoundMethod bound
                && bound.function() instanceof CompiledFunction f
                && f.meta() == meta;
    }

    @SuppressWarnings("UnusedMethod") // Invoked via MethodHandles.Lookup
    private static boolean isBoundMethod(CompiledMethod method, Callable callee) {
        return callee instanceof BoundMethod bound && bound.function() == method;
    }

    @SuppressWarnings("UnusedMethod") // Invoked via MethodHandles.Lookup
    private static CompiledFunction boundFunction(Callable callee) {
        return (CompiledFunction) ((BoundMethod) callee).function();
    }

    @SuppressWarnings("UnusedMethod") // Invoked via MethodHandles.Lookup
    private static Object receiver(Callable callee) {
        return ((BoundMethod) callee).receiver();
    }

    // ------------------------------------------------------------------ member selection

    /**
     * {@code select(Object target)Object}, for {@code target.name}: the member's name and the
     * target's source text, for errors, are static arguments.
     */
    public static java.lang.invoke.CallSite select(
            MethodHandles.Lookup lookup,
            String name,
            MethodType type,
            String member,
            String targetText) {
        return new SelectCache(type, member, targetText);
    }

    static final class SelectCache extends MutableCallSite {
        private final String member;
        private final MethodHandle generic;
        private int depth;

        SelectCache(MethodType type, String member, String targetText) {
            super(type);
            this.member = member;
            this.generic =
                    MethodHandles.insertArguments(SELECT_GENERIC, 1, member, targetText)
                            .asType(type);
            setTarget(SELECT_FALLBACK.bindTo(this).asType(type));
        }

        Object generic(Object target) throws Throwable {
            return generic.invoke(target);
        }

        synchronized void relink(Object target, Object result) {
            if (depth > MAX_DEPTH) {
                return;
            }
            MethodHandle test = null;
            MethodHandle fast = null;
            if (target instanceof JavaPackage
                    || (target instanceof JavaClass javaClass && javaClass.isConstant(member))) {
                // Their members never change, except a Java class's static fields that aren't
                // final.
                test = IS_SAME.bindTo(target);
                fast =
                        MethodHandles.dropArguments(
                                MethodHandles.constant(Object.class, result), 0, Object.class);
            } else if (target instanceof Module mod) {
                int index = mod.exportIndex(member);
                if (index >= 0) {
                    test = IS_SAME.bindTo(mod);
                    if (mod.isExportFinal(index)) {
                        // BIP034-D4: initialized final module export is constant for this Module
                        // instance.
                        fast =
                                MethodHandles.dropArguments(
                                        MethodHandles.constant(Object.class, result),
                                        0,
                                        Object.class);
                    } else {
                        fast =
                                MethodHandles.dropArguments(
                                        MethodHandles.insertArguments(
                                                EXPORT_AT.bindTo(mod), 0, index),
                                        0,
                                        Object.class);
                    }
                }
            } else if (target instanceof BabbleType bt) {
                ClassShape shape = bt.shape();
                int index = shape.staticIndex(member);
                if (index >= 0 && !shape.isStaticPrivate(index) && !shape.isStaticMutable(index)) {
                    // BIP034-D11: initialized public static def (value or bound static method) is
                    // constant forever for this BabbleType instance.
                    test = IS_SAME.bindTo(bt);
                    fast =
                            MethodHandles.dropArguments(
                                    MethodHandles.constant(Object.class, result), 0, Object.class);
                }
            } else if (BabbleObjects.isCompiledInstance(target)) {
                test = IS_CLASS.bindTo(target.getClass());
                fast = instanceMember(target, result);
            } else {
                // A Java object's method, bound to it.
                MethodHandle[] java = JavaLinker.select(target, result);
                if (java != null) {
                    test = java[0];
                    fast = java[1];
                }
            }
            if (fast == null || ++depth > MAX_DEPTH) {
                depth = MAX_DEPTH + 1;
                setTarget(generic);
                return;
            }
            setTarget(MethodHandles.guardWithTest(test, fast.asType(type()), getTarget()));
        }

        /**
         * A public member of a compiled class: a read of its field, checked defined, and for a
         * method, bound to the receiver. Null when the member isn't one of the class's own. The
         * field is looked up with access to the instance's class rather than the caller's: a class
         * another file compiled is in another class loader, whose package-private fields the caller
         * can't reach (an imported module's class).
         *
         * @param value what the member holds now, boxed
         */
        private MethodHandle instanceMember(Object instance, Object value) {
            ClassShape shape = BabbleObjects.babbleClass(instance).shape();
            int index = shape.memberIndex(member);
            if (index < 0 || shape.isPrivate(index)) {
                return null;
            }
            if (shape.isMethod(index)) {
                // Route through BabbleCompiledObject.$babble$field(index) (BIP065-D3), avoiding
                // per-method $m$<name>() synthetic accessors on every compiled class.
                MethodHandle accessor =
                        MethodHandles.insertArguments(BABBLE_FIELD, 1, index)
                                .asType(MethodType.methodType(Object.class, Object.class));
                // method(accessor(receiver), receiver, name)
                MethodHandle bind = MethodHandles.insertArguments(METHOD, 2, member);
                bind = MethodHandles.filterArguments(bind, 0, accessor);
                return MethodHandles.permuteArguments(
                        bind, MethodType.methodType(Object.class, Object.class), 0, 0);
            }
            Class<?> fieldType;
            try {
                fieldType = instance.getClass().getDeclaredField(member).getType();
            } catch (NoSuchFieldException | SecurityException e) {
                return null;
            }
            MethodHandle getter;
            try {
                getter =
                        MethodHandles.privateLookupIn(instance.getClass(), LOOKUP)
                                .findGetter(instance.getClass(), member, fieldType);
            } catch (ReflectiveOperationException | SecurityException e) {
                return null;
            }
            if (fieldType == short.class) {
                if (shape.isFloat16Field(index)) {
                    getter = MethodHandles.filterReturnValue(getter, BOX_FLOAT16);
                } else if (shape.isBFloat16Field(index)) {
                    getter = MethodHandles.filterReturnValue(getter, BOX_BFLOAT16);
                }
            }
            if (fieldType.isPrimitive() && value instanceof BabbleFlagSet) {
                // The raw bits don't say which enum they belong to: the class boxes them.
                getter = MethodHandles.insertArguments(BABBLE_FIELD, 1, index);
            }
            getter = getter.asType(MethodType.methodType(Object.class, Object.class));
            if (!shape.isMethod(index)) {
                if (fieldType.isPrimitive()) {
                    return MethodHandles.foldArguments(
                            getter,
                            MethodHandles.insertArguments(
                                    REQUIRE_MEMBER_DEFINED, 1, index, member));
                }
                return MethodHandles.filterReturnValue(
                        getter, MethodHandles.insertArguments(MEMBER, 1, member));
            }
            // method(getter(receiver), receiver, name)
            MethodHandle bind = MethodHandles.insertArguments(METHOD, 2, member);
            bind = MethodHandles.filterArguments(bind, 0, getter);
            return MethodHandles.permuteArguments(
                    bind, MethodType.methodType(Object.class, Object.class), 0, 0);
        }
    }

    @SuppressWarnings("UnusedMethod") // Invoked via MethodHandles.Lookup
    private static Object selectFallback(SelectCache cache, Object target) throws Throwable {
        Object result = cache.generic(target);
        cache.relink(target, result);
        return result;
    }

    @SuppressWarnings("UnusedMethod") // Invoked via MethodHandles.Lookup
    private static boolean isClass(Class<?> type, Object target) {
        return target != null && target.getClass() == type;
    }

    @SuppressWarnings("UnusedMethod") // Invoked via MethodHandles.Lookup
    private static boolean isSame(Object expected, Object target) {
        return target == expected;
    }

    @SuppressWarnings("UnusedMethod") // Invoked via MethodHandles.Lookup
    private static void requireMemberDefined(Object receiver, int index, String name) {
        if (!BabbleObjects.isMemberDefined(receiver, index)) {
            throw Members.usedBeforeDefinition(name);
        }
    }

    /** The value of a method member, selected through an instance: bound to it. */
    @SuppressWarnings("UnusedMethod") // Invoked via MethodHandles.Lookup
    private static Object method(Object value, Object receiver, String name) {
        Object member = Classes.member(value, name);
        if (member instanceof OverloadSet ov) {
            return ov.bind(receiver);
        }
        return new BoundMethod((BabbleFunction) member, receiver);
    }
}
