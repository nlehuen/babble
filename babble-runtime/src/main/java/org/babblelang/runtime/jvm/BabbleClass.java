package org.babblelang.runtime.jvm;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.babblelang.common.CallSite;
import org.babblelang.common.ClassShape;

/**
 * The value of a {@code class} expression, or the anonymous class of an {@code object} literal.
 * Calling it constructs an instance.
 */
public final class BabbleClass extends BabbleType implements Callable {
    private final Namespace closure;
    private final Object[] captured;
    private final ClassBody body;
    private final ClassBody[] constructors;
    private final InstanceFactory factory;
    private final Object[] interfaces;
    private final Map<String, BabbleInterface> babbleInterfaces;
    private final Map<String, Callable> defaults = new LinkedHashMap<>();
    private final Class<?>[] javaInterfaces;
    private final boolean comparedByContents;
    private final int openCollectionMask;
    private final int readOnlyOpenMask;
    private final Map<String, List<Method>> javaDefaults = new ConcurrentHashMap<>();

    /**
     * Backing values, by ordinal, of a compiled enum whose values depend on the evaluation: this
     * evaluation's values, when this is the evaluation's {@code BabbleClass} (BIP056, BIP065-D5).
     */
    private volatile Object[] perEvalEnumValues;

    /**
     * @param factory creates the instances: the class the compiler generated for the class
     *     expression, or {@link InterpretedInstance} in the interpreter
     */
    public BabbleClass(
            ClassShape shape,
            Namespace closure,
            Object[] captured,
            ClassBody body,
            Object[] interfaces,
            InstanceFactory factory) {
        this(shape, closure, captured, body, null, interfaces, factory);
    }

    public BabbleClass(
            ClassShape shape,
            Namespace closure,
            Object[] captured,
            ClassBody body,
            ClassBody[] constructors,
            Object[] interfaces,
            InstanceFactory factory) {
        super(shape);
        this.closure = closure;
        this.captured = captured;
        this.body = body;
        this.constructors = constructors != null ? constructors.clone() : null;
        this.factory = factory;
        this.interfaces = interfaces;

        Map<String, BabbleInterface> byId = new LinkedHashMap<>();
        Map<String, Callable> inherited = new LinkedHashMap<>();
        Set<Class<?>> java = new LinkedHashSet<>();
        for (Object implemented : interfaces) {
            if (implemented instanceof BabbleInterface babble) {
                babble.collectBabbleInterfaces(byId);
                babble.collectDefaults(inherited);
                babble.collectJavaInterfaces(java);
            } else {
                java.add((Class<?>) implemented);
            }
        }
        this.babbleInterfaces = Map.copyOf(byId);
        int openMask = 0;
        for (BabbleInterface bi : byId.values()) {
            int bit = openSpecBit(bi);
            if (bit != 0) {
                openMask |= bit;
                java.add(openSpecJavaClass(bit));
            }
        }
        if ((openMask & OpenCollectionBridges.MASK_SORTEDSET) != 0) {
            openMask |= OpenCollectionBridges.MASK_SET;
        }
        if ((openMask & OpenCollectionBridges.MASK_SORTEDMAP) != 0) {
            openMask |= OpenCollectionBridges.MASK_MAP;
        }
        inherited.forEach((name, function) -> {
            if (shape.memberIndex(name) < 0) {
                defaults.put(name, function);
            }
        });
        this.javaInterfaces = java.toArray(new Class<?>[0]);
        this.comparedByContents = !shape.isEnum() && CollectionEquality.isByContents(java);
        this.openCollectionMask = openMask;
        this.readOnlyOpenMask = computeReadOnlyOpenMask(shape, byId, openMask);
    }

    private static int openSpecBit(BabbleInterface bi) {
        String id = bi.shape().id();
        if (id == null || !id.startsWith("std:internal/open_collections@")) {
            return 0;
        }
        return switch (bi.name()) {
            case "OpenList" -> OpenCollectionBridges.MASK_LIST;
            case "OpenSet" -> OpenCollectionBridges.MASK_SET;
            case "OpenSortedSet" -> OpenCollectionBridges.MASK_SORTEDSET;
            case "OpenMap" -> OpenCollectionBridges.MASK_MAP;
            case "OpenSortedMap" -> OpenCollectionBridges.MASK_SORTEDMAP;
            case "OpenEntry" -> OpenCollectionBridges.MASK_ENTRY;
            default -> 0;
        };
    }

    private static Class<?> openSpecJavaClass(int bit) {
        return switch (bit) {
            case OpenCollectionBridges.MASK_LIST -> List.class;
            case OpenCollectionBridges.MASK_SET -> Set.class;
            case OpenCollectionBridges.MASK_SORTEDSET -> java.util.SortedSet.class;
            case OpenCollectionBridges.MASK_MAP -> Map.class;
            case OpenCollectionBridges.MASK_SORTEDMAP -> java.util.SortedMap.class;
            case OpenCollectionBridges.MASK_ENTRY -> Map.Entry.class;
            default -> throw new IllegalArgumentException("Unknown open mask bit: " + bit);
        };
    }

    private static int computeReadOnlyOpenMask(
            ClassShape shape, Map<String, BabbleInterface> byId, int openMask) {
        if (openMask == 0) {
            return 0;
        }
        int ro = 0;
        if ((openMask & OpenCollectionBridges.MASK_LIST) != 0
                && (!hasUserImpl(shape, byId, "set")
                        || !hasUserImpl(shape, byId, "add")
                        || !hasUserImpl(shape, byId, "removeAt"))) {
            ro |= OpenCollectionBridges.MASK_LIST;
        }
        if ((openMask & OpenCollectionBridges.MASK_SET) != 0
                && (!hasUserImpl(shape, byId, "add") || !hasUserImpl(shape, byId, "remove"))) {
            ro |=
                    OpenCollectionBridges.MASK_SET
                            | (openMask & OpenCollectionBridges.MASK_SORTEDSET);
        }
        if ((openMask & OpenCollectionBridges.MASK_MAP) != 0
                && (!hasUserImpl(shape, byId, "put") || !hasUserImpl(shape, byId, "remove"))) {
            ro |=
                    OpenCollectionBridges.MASK_MAP
                            | (openMask & OpenCollectionBridges.MASK_SORTEDMAP);
        }
        if ((openMask & OpenCollectionBridges.MASK_ENTRY) != 0
                && !hasUserImpl(shape, byId, "setValue")) {
            ro |= OpenCollectionBridges.MASK_ENTRY;
        }
        return ro;
    }

    private static boolean hasUserImpl(
            ClassShape shape, Map<String, BabbleInterface> byId, String name) {
        int idx = shape.memberIndex(name);
        if (idx >= 0 && shape.isMethod(idx) && !shape.isPrivate(idx)) {
            return true;
        }
        for (BabbleInterface bi : byId.values()) {
            if (openSpecBit(bi) == 0) {
                int mIdx = bi.shape().memberIndex(name);
                if (mIdx >= 0 && bi.defaultAt(mIdx) != null) {
                    return true;
                }
            }
        }
        return false;
    }

    public int openCollectionMask() {
        return openCollectionMask;
    }

    public int readOnlyOpenMask() {
        return readOnlyOpenMask;
    }

    /**
     * When a mutable user {@code list} class defines only 2-arg {@code add(index, element)},
     * combines it with {@code OpenList}'s 1-arg {@code add(element)} default so both arities
     * resolve uniformly on the concrete class as well as through {@code list}.
     */
    Object augmentOpenMethod(String name, Object rawMethod) {
        if ("add".equals(name)
                && (openCollectionMask & OpenCollectionBridges.MASK_LIST) != 0
                && (readOnlyOpenMask & OpenCollectionBridges.MASK_LIST) == 0
                && rawMethod instanceof BabbleFunction bf
                && bf.minArity() >= 2) {
            for (BabbleInterface bi : babbleInterfaces.values()) {
                if (openSpecBit(bi) == OpenCollectionBridges.MASK_LIST) {
                    Callable openAdd = bi.defaultAt(bi.shape().memberIndex("add"));
                    if (openAdd instanceof OverloadSet ov && ov.size() >= 2) {
                        return ov.withAlternative(1, bf);
                    }
                }
            }
        }
        return rawMethod;
    }

    public Namespace closure() {
        return closure;
    }

    public Object[] captured() {
        return captured;
    }

    @Override
    public Object call(ScriptRuntime rt, Object[] args, String[] names, CallSite site) {
        if (shape.isEnum()) {
            throw EnumRuntime.cannotInstantiate(shape.name());
        }
        if (constructors != null && constructors.length > 1) {
            int chosen = selectDynamicConstructor(args, names);
            return constructWithIndex(chosen, rt, args, names, site);
        }
        return construct(rt, args, names, site);
    }

    public Object construct(ScriptRuntime rt, Object[] args, String[] names, CallSite site) {
        if (rt != null && rt != ScriptRuntime.currentOrNull()) {
            return ScriptRuntime.with(
                    rt,
                    () -> {
                        Object instance = factory != null ? factory.create(this) : null;
                        return body.construct(this, instance, args, names, site);
                    });
        }
        Object instance = factory != null ? factory.create(this) : null;
        return body.construct(this, instance, args, names, site);
    }

    public Object constructWithIndex(int ctorIndex, Object[] args, String[] names, CallSite site) {
        return constructWithIndex(ctorIndex, ScriptRuntime.currentOrNull(), args, names, site);
    }

    public Object constructWithIndex(
            int ctorIndex, ScriptRuntime rt, Object[] args, String[] names, CallSite site) {
        ClassBody chosen =
                constructors != null && ctorIndex >= 0 && ctorIndex < constructors.length
                        ? constructors[ctorIndex]
                        : body;
        if (rt != null && rt != ScriptRuntime.currentOrNull()) {
            return ScriptRuntime.with(
                    rt,
                    () -> {
                        Object instance = factory != null ? factory.create(this) : null;
                        return chosen.construct(this, instance, args, names, site);
                    });
        }
        Object instance = factory != null ? factory.create(this) : null;
        return chosen.construct(this, instance, args, names, site);
    }

    public Object[] perEvalEnumValues() {
        return perEvalEnumValues;
    }

    public void bindPerEvalEnumValues(Object[] values) {
        this.perEvalEnumValues = values;
    }

    private int selectDynamicConstructor(Object[] args, String[] names) {
        int count = shape.constructorCount();
        for (int k = 0; k < count; k++) {
            ClassShape.ConstructorShape cs = shape.constructor(k);
            if (matchesConstructorShape(cs, args, names)) {
                return k;
            }
        }
        throw new BabbleException("No applicable constructor of " + name());
    }

    private static boolean matchesConstructorShape(
            ClassShape.ConstructorShape cs, Object[] args, String[] names) {
        String[] params = cs.parameters();
        Arguments.Binder binder;
        try {
            binder =
                    cs.restIndex() >= 0
                            ? Arguments.binder(
                                    params, cs.keywordOnlyStart(), cs.restIndex(), args, names)
                            : Arguments.binder(params, cs.keywordOnlyStart(), args, names);
            for (int i = 0; i < params.length; i++) {
                Object val = binder.take(i);
                if (val == Arguments.MISSING) {
                    if (i < cs.requiredParameters()) {
                        return false;
                    }
                    continue;
                }
                String desc = i < cs.paramTypes().length ? cs.paramTypes()[i] : null;
                if (desc != null && i != cs.restIndex() && !Types.matches(val, desc)) {
                    return false;
                }
            }
            binder.rejectLeftovers();
            return true;
        } catch (BabbleException ignored) {
            return false;
        }
    }

    /** The default method an implemented interface provides for a name the class doesn't define. */
    public Callable defaultMethod(String name) {
        return defaults.get(name);
    }

    /**
     * Own default method at {@code memberIndex} of the implemented Babble interface {@code typeId}.
     */
    public Callable interfaceDefault(String typeId, int memberIndex) {
        BabbleInterface iface = babbleInterfaces.get(typeId);
        return iface != null ? iface.defaultAt(memberIndex) : null;
    }

    /** Own default method {@code memberName} of the implemented Babble interface {@code typeId}. */
    public Callable interfaceDefault(String typeId, String memberName) {
        BabbleInterface iface = babbleInterfaces.get(typeId);
        return iface != null ? iface.defaultAt(iface.shape().memberIndex(memberName)) : null;
    }

    /** The Java default methods of that name, inherited from the implemented Java interfaces. */
    List<Method> javaDefaultMethods(String name) {
        return javaDefaults.computeIfAbsent(
                name,
                n -> {
                    List<Method> result = new ArrayList<>();
                    for (Class<?> java : javaInterfaces) {
                        for (Method method : java.getMethods()) {
                            if (method.isDefault() && method.getName().equals(n)) {
                                result.add(method);
                            }
                        }
                    }
                    return result;
                });
    }

    /** Every Java interface the class implements, directly or through a Babble interface. */
    public Class<?>[] javaInterfaces() {
        return javaInterfaces;
    }

    /** Whether instances are compared by contents ({@link CollectionEquality}). */
    boolean comparedByContents() {
        return comparedByContents;
    }

    /** Whether instances can be passed where Java expects {@code type}. */
    public boolean isJava(Class<?> type) {
        if (type == Object.class) {
            return true;
        }
        for (Class<?> java : javaInterfaces) {
            if (type.isAssignableFrom(java)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether instances have the type a class or interface expression defines, by its shape's id:
     * they were created by it, or implement an interface it created.
     */
    public boolean conformsTo(String typeId) {
        if (shape().id().equals(typeId)) {
            return true;
        }
        for (Object implemented : interfaces) {
            if (implemented instanceof BabbleInterface babble && babble.extendsId(typeId)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public String toString() {
        return "class " + name();
    }
}
