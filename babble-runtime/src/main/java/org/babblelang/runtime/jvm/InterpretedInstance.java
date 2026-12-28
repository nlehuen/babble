package org.babblelang.runtime.jvm;

import java.util.Arrays;
import org.babblelang.common.CallSite;
import org.babblelang.common.ClassShape;

/**
 * An instance of a Babble class in the interpreter: its class value, and its member values in an
 * array indexed through the class's shape. Compiled classes are plain JVM classes with fields of
 * their own (BIP020-D18).
 */
// Comparable<Object>, not of InterpretedInstance: see compareTo.
@SuppressWarnings("ComparableType")
public final class InterpretedInstance implements DynamicInstance, Comparable<Object> {
    private static final CallSite TO_STRING =
            new CallSite("<toString>", -1, "toString", new String[0]);

    private final BabbleClass babbleClass;
    private final Object[] values;
    private final ScriptRuntime runtime;
    private volatile Object face;
    private volatile boolean initializing = true;

    public InterpretedInstance(BabbleClass babbleClass) {
        this(babbleClass, ScriptRuntime.current());
    }

    public InterpretedInstance(BabbleClass babbleClass, ScriptRuntime runtime) {
        this.babbleClass = babbleClass;
        this.values = new Object[babbleClass.shape().memberCount()];
        this.runtime = runtime;
        Arrays.fill(values, Undefined.UNDEFINED);
    }

    public void finishInit() {
        this.initializing = false;
    }

    @Override
    public BabbleClass babbleClass() {
        return babbleClass;
    }

    /** The runtime of the eval that created the instance, for calls coming from Java. */
    @Override
    public ScriptRuntime runtime() {
        return runtime;
    }

    /** Runs the definition of a member: a {@code def} in the body, or a header member. */
    @Override
    public Object initMember(int index, Object value) {
        values[index] = value;
        return value;
    }

    @Override
    public Object rawField(int index) {
        return values[index];
    }

    @Override
    public Object getMember(String name, boolean own) {
        ClassShape shape = babbleClass.shape();
        int index = shape.memberIndex(name);
        if (index < 0) {
            Callable inherited = babbleClass.defaultMethod(name);
            if (inherited != null) {
                if (inherited instanceof OverloadSet ov) {
                    return ov.bind(this);
                }
                return new BoundMethod((BabbleFunction) inherited, this);
            }
            if (!babbleClass.javaDefaultMethods(name).isEmpty()) {
                return new JavaDefaultCall(
                        this,
                        babbleClass.javaDefaultMethods(name),
                        babbleClass.name() + "." + name);
            }
            BoundMethod objectMethod = BabbleObjects.objectMethod(this, name);
            if (objectMethod != null) {
                return objectMethod;
            }
            Callable synthetic = Members.syntheticCollectionMember(this, name);
            if (synthetic != null) {
                return synthetic;
            }
            throw Members.noSuchMember(name);
        }
        if (shape.isPrivate(index) && !own) {
            throw Members.isPrivate(name);
        }
        Object value = values[index];
        if (value == Undefined.UNDEFINED) {
            throw Members.usedBeforeDefinition(name);
        }
        if (shape.isMethod(index)) {
            value = babbleClass.augmentOpenMethod(name, value);
            if (value instanceof OverloadSet ov) {
                return ov.bind(this);
            }
            return new BoundMethod((BabbleFunction) value, this);
        }
        return value;
    }

    @Override
    public void setMember(String name, Object value, boolean own) {
        ClassShape shape = babbleClass.shape();
        int index = shape.memberIndex(name);
        if (index < 0) {
            if (babbleClass.defaultMethod(name) != null
                    || !babbleClass.javaDefaultMethods(name).isEmpty()) {
                throw Members.cannotAssignMethod(name);
            }
            throw Members.noSuchMember(name);
        }
        if (shape.isPrivate(index) && !own) {
            throw Members.isPrivate(name);
        }
        if (shape.isMethod(index)) {
            throw Members.cannotAssignMethod(name);
        }
        if (own && initializing) {
            values[index] = Types.check(value, shape.memberType(index));
            return;
        }
        if (shape.isValue()) {
            throw Members.readOnly(name);
        }
        if (!shape.isMutable(index)) {
            throw Members.cannotAssignDef(name);
        }
        if (values[index] == Undefined.UNDEFINED) {
            throw Members.usedBeforeDefinition(name);
        }
        values[index] = Types.check(value, shape.memberType(index));
    }

    /**
     * The method a name designates, defined by the class or inherited from an interface, or null.
     * Private methods are included: this is for the instance's own use.
     */
    BabbleFunction method(String name) {
        Object m = methodOrOverload(name);
        return m instanceof BabbleFunction bf ? bf : null;
    }

    @Override
    public Object methodOrOverload(String name) {
        ClassShape shape = babbleClass.shape();
        int index = shape.memberIndex(name);
        if (index >= 0) {
            if (!shape.isMethod(index)) {
                return null;
            }
            Object v = babbleClass.augmentOpenMethod(name, values[index]);
            return (v instanceof BabbleFunction || v instanceof OverloadSet) ? v : null;
        }
        return babbleClass.defaultMethod(name);
    }

    /**
     * What Java sees of this instance: itself when it already is every Java interface its class
     * implements (none, or {@code Comparable}), so that Java can store it in a Babble array (BIP032
     * round 28), otherwise a cached proxy implementing them.
     */
    @Override
    public Object face() {
        for (Class<?> iface : babbleClass.javaInterfaces()) {
            if (!iface.isInstance(this)) {
                return proxy();
            }
        }
        return this;
    }

    /** The proxy implementing the Java interfaces of this instance's class through its methods. */
    private Object proxy() {
        if (face == null) {
            face = Faces.create(this);
        }
        return face;
    }

    /**
     * Java's natural order, for a class implementing {@code java.lang.Comparable}: an interpreted
     * Babble array holds the instances themselves, not their faces, and {@code Arrays.sort} casts
     * its elements as it does those of a compiled one (BIP032 round 28). The type argument is
     * {@code Object}, so that {@code HashMap} does not order keys of other classes by it. For them,
     * the cast Java makes fails, as it does in compiled code.
     */
    @Override
    @SuppressWarnings("unchecked")
    public int compareTo(Object o) {
        if (!babbleClass.isJava(Comparable.class)) {
            throw new ClassCastException(
                    "class "
                            + babbleClass.name()
                            + " cannot be cast to class java.lang.Comparable");
        }
        return ((Comparable<Object>) proxy()).compareTo(o);
    }

    @Override
    public boolean equals(Object o) {
        o = Values.fromJava(o);
        if (babbleClass.comparedByContents()) {
            return CollectionEquality.equal(this, o);
        }
        if (!babbleClass.shape().isValue()) {
            return this == o;
        }
        if (!(o instanceof InterpretedInstance other) || other.babbleClass != babbleClass) {
            return false;
        }
        ClassShape shape = babbleClass.shape();
        for (int i = 0; i < shape.memberCount(); i++) {
            if (!shape.isMethod(i) && !Operators.structuralEqual(values[i], other.values[i])) {
                return false;
            }
        }
        return true;
    }

    @Override
    public int hashCode() {
        if (babbleClass.comparedByContents()) {
            return CollectionEquality.hash(this);
        }
        if (!babbleClass.shape().isValue()) {
            return System.identityHashCode(this);
        }
        ClassShape shape = babbleClass.shape();
        int hash = 1;
        for (int i = 0; i < shape.memberCount(); i++) {
            if (!shape.isMethod(i)) {
                hash = 31 * hash + Values.hash(values[i]);
            }
        }
        return hash;
    }

    /**
     * A zero-parameter method {@code toString} when the class has one; otherwise the public fields
     * of a value, or the class name and an identity hash.
     */
    @Override
    public String toString() {
        Object ts = methodOrOverload("toString");
        if (ts instanceof BabbleFunction toString && toString.minArity() == 0) {
            return String.valueOf(toString.invoke(this, runtime, Arguments.NONE, null, TO_STRING));
        }
        if (ts instanceof OverloadSet ov && ov.acceptsZeroArgs()) {
            return String.valueOf(ov.bind(this).call(runtime, Arguments.NONE, null, TO_STRING));
        }
        if (babbleClass.comparedByContents()) {
            return CollectionEquality.format(this);
        }
        ClassShape shape = babbleClass.shape();
        if (!shape.isValue()) {
            return babbleClass.name() + "@" + Integer.toHexString(System.identityHashCode(this));
        }
        StringBuilder result = new StringBuilder(babbleClass.name()).append('(');
        boolean first = true;
        for (int i = 0; i < shape.memberCount(); i++) {
            if (!shape.isMethod(i) && !shape.isPrivate(i)) {
                if (!first) {
                    result.append(", ");
                }
                result.append(shape.member(i)).append(": ").append(ArraySupport.format(values[i]));
                first = false;
            }
        }
        return result.append(')').toString();
    }
}
