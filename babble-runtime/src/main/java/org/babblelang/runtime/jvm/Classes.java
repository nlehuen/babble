package org.babblelang.runtime.jvm;

import org.babblelang.common.ClassShape;

/**
 * What both modes call to evaluate class, object and interface expressions.
 *
 * <p>A class body runs in a namespace where {@code this} is the instance under construction; a
 * static block in one where {@code this} is the class or interface value; an interface body in one
 * that holds the interface value, which its defaults are stored into.
 */
public final class Classes {
    private static final String INTERFACE = "$interface";

    private Classes() {}

    public static BabbleClass newClass(
            ClassShape shape,
            Namespace closure,
            Object[] captured,
            ClassBody body,
            Object[] interfaces,
            InstanceFactory factory) {
        return new BabbleClass(shape, closure, captured, body, interfaces, factory);
    }

    public static BabbleClass newClass(
            ClassShape shape,
            Namespace closure,
            Object[] captured,
            ClassBody[] constructors,
            Object[] interfaces,
            InstanceFactory factory) {
        ClassBody primary =
                constructors != null && constructors.length > 0 ? constructors[0] : null;
        return new BabbleClass(
                shape, closure, captured, primary, constructors, interfaces, factory);
    }

    public static BabbleClass chooseSingleton(BabbleClass created, BabbleClass existing) {
        return existing != null ? existing : created;
    }

    public static BabbleClass publishSingleton(
            BabbleClass created, BabbleClass existing, Class<?> jvmClass) {
        BabbleClass chosen = existing != null ? existing : created;
        ScriptRuntime.registerCompiledClass(jvmClass, chosen);
        return chosen;
    }

    /**
     * Reads a member field of a compiled class directly ({@code this.x}): using it before its def
     * has run is an error, as through {@link Members}.
     */
    public static Object member(Object value, String name) {
        if (value == Undefined.UNDEFINED) {
            throw Members.usedBeforeDefinition(name);
        }
        return value;
    }

    public static BabbleInterface newInterface(ClassShape shape, Object[] parents) {
        return new BabbleInterface(shape, parents);
    }

    /**
     * Resolves an unshadowed implicit-prelude {@code std/atoms} interface ({@code Closer}, {@code
     * MemoryBuffer}, {@code Allocator}) at runtime ({@code BIP051-D22}).
     */
    public static Object preludeAtomType(String name, String sourceName) {
        return preludeAtomType(ScriptRuntime.current(), name, sourceName);
    }

    public static Object preludeAtomType(ScriptRuntime rt, String name, String sourceName) {
        if (rt == null || rt.modules() == null) {
            throw new BabbleException("Cannot resolve prelude type " + name + ": no modules");
        }
        Module atoms = rt.modules().load("std/atoms", sourceName, rt);
        return type(atoms.getMember(name, false), name);
    }

    /**
     * Resolves an unshadowed open collection keyword ({@code list}, {@code set}, {@code sortedset},
     * {@code map}, {@code sortedmap}, {@code entry}) in {@code implements}, {@code extends}, or
     * {@code super(...)} to its canonical {@code std/internal/open_collections} {@link
     * BabbleInterface} ({@code BIP106-D2}).
     */
    public static Object openCollectionType(String keyword, String sourceName) {
        return openCollectionType(ScriptRuntime.current(), keyword, sourceName);
    }

    public static Object openCollectionType(ScriptRuntime rt, String keyword, String sourceName) {
        if (rt == null || rt.modules() == null) {
            throw new BabbleException("Cannot resolve open collection " + keyword + ": no modules");
        }
        String exportName =
                switch (keyword) {
                    case "list" -> "OpenList";
                    case "set" -> "OpenSet";
                    case "sortedset" -> "OpenSortedSet";
                    case "map" -> "OpenMap";
                    case "sortedmap" -> "OpenSortedMap";
                    case "entry" -> "OpenEntry";
                    default -> throw new BabbleException("Not an open collection: " + keyword);
                };
        Module mod = rt.modules().load("std/internal/open_collections", sourceName, rt);
        return type(mod.getMember(exportName, false), keyword);
    }

    /**
     * An entry of an implements or extends list, as the analysis resolved it: a Babble interface,
     * or a Java interface given as its class.
     */
    public static Object type(Object value, String text) {
        if (value instanceof BabbleInterface) {
            return value;
        }
        if (value instanceof JavaType java && java.javaClass().isInterface()) {
            return java.javaClass();
        }
        throw new BabbleException("Not an interface: " + text);
    }

    /** The namespace of a constructor call, a child of the class's closure. */
    public static Namespace constructorScope(BabbleClass babbleClass, Object instance) {
        Namespace namespace = babbleClass.closure().enter();
        namespace.define("this", true).set(instance);
        return namespace;
    }

    public static Namespace staticScope(Namespace outer, BabbleType type) {
        Namespace namespace = outer.enter();
        namespace.define("this", true).set(type);
        return namespace;
    }

    public static Namespace interfaceScope(Namespace outer, BabbleInterface type) {
        Namespace namespace = outer.enter();
        namespace.define(INTERFACE, true).set(type);
        return namespace;
    }

    public static Object initMember(Namespace namespace, int index, Object value) {
        return ((DynamicInstance) namespace.lookup("this")).initMember(index, value);
    }

    public static Object initStatic(Namespace namespace, int index, Object value) {
        return ((BabbleType) namespace.lookup("this")).initStatic(index, value);
    }

    public static Object setDefault(Namespace namespace, int index, Object value) {
        return ((BabbleInterface) namespace.lookup(INTERFACE)).setDefault(index, value);
    }

    public static BabbleFunction interfaceDefault(
            Object instance, String ifaceTypeId, int memberIndex) {
        return (BabbleFunction)
                BabbleObjects.babbleClass(instance).interfaceDefault(ifaceTypeId, memberIndex);
    }

    public static BabbleFunction interfaceDefaultAlt(
            Object instance, String ifaceTypeId, int memberIndex, int altIndex) {
        Callable def =
                BabbleObjects.babbleClass(instance).interfaceDefault(ifaceTypeId, memberIndex);
        if (def instanceof OverloadSet ov) {
            return (BabbleFunction) ov.member(altIndex);
        }
        return (BabbleFunction) def;
    }

    public static BabbleFunction interfaceDefault(
            Object instance, String ifaceTypeId, String memberName) {
        return (BabbleFunction)
                BabbleObjects.babbleClass(instance).interfaceDefault(ifaceTypeId, memberName);
    }
}
