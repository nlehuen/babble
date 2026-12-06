package org.babblelang.runtime.jvm;

import java.util.List;
import org.babblelang.common.CallSite;
import org.babblelang.common.ClassShape;

/**
 * Immutable runtime singleton representing one canonical constant of an interpreted Babble {@code
 * enum} ({@code BIP056-D12}).
 *
 * <p>Implements {@link DynamicInstance}, {@link BabbleEnumConstant}, and {@link Comparable} so
 * {@link BabbleObjects}, {@link Types}, {@link Operators}, {@link EnumRange}, and {@link
 * MatchSupport} handle interpreted enums uniformly with compiled {@link Enum java.lang.Enum}
 * classes.
 */
public final class InterpretedEnumConstant
        implements DynamicInstance, BabbleEnumConstant, Comparable<InterpretedEnumConstant> {
    private static final CallSite TO_STRING_SITE =
            new CallSite("<toString>", -1, "toString", new String[0]);

    private final BabbleClass babbleClass;
    private final ScriptRuntime runtime;
    private final String name;
    private final int ordinal;
    private final Object value;
    private final boolean hasValue;
    private final Object[] members;
    private List<InterpretedEnumConstant> canonicalValues = List.of();
    private Object face;

    public InterpretedEnumConstant(
            BabbleClass babbleClass,
            ScriptRuntime runtime,
            String name,
            int ordinal,
            Object value,
            boolean hasValue,
            Object[] memberTemplate) {
        this.babbleClass = babbleClass;
        this.runtime = runtime;
        this.name = name;
        this.ordinal = ordinal;
        this.value = value;
        this.hasValue = hasValue;
        this.members = memberTemplate.clone();
        ClassShape shape = babbleClass.shape();
        int nameIdx = shape.memberIndex("name");
        if (nameIdx >= 0) {
            this.members[nameIdx] = name;
        }
        int ordIdx = shape.memberIndex("ordinal");
        if (ordIdx >= 0) {
            this.members[ordIdx] = ordinal;
        }
        if (hasValue) {
            int valIdx = shape.memberIndex("value");
            if (valIdx >= 0) {
                this.members[valIdx] = value;
            }
        }
    }

    public void setCanonicalValues(List<InterpretedEnumConstant> canonicalValues) {
        this.canonicalValues = canonicalValues;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public int ordinal() {
        return ordinal;
    }

    public Object value() {
        return value;
    }

    public boolean hasValue() {
        return hasValue;
    }

    @Override
    public List<?> enumValues() {
        return canonicalValues;
    }

    @Override
    public BabbleClass babbleClass() {
        return babbleClass;
    }

    @Override
    public ScriptRuntime runtime() {
        return runtime;
    }

    @Override
    public Object methodOrOverload(String memberName) {
        ClassShape shape = babbleClass.shape();
        int index = shape.memberIndex(memberName);
        if (index >= 0) {
            return shape.isMethod(index) ? members[index] : null;
        }
        if ("toString".equals(memberName)) {
            return (BabbleFunction) (thiz, rt, args, names, site) -> name;
        }
        if ("compareTo".equals(memberName)) {
            return (BabbleFunction)
                    (thiz, rt, args, names, site) -> {
                        if (args.length != 1) {
                            throw new BabbleException("compareTo expects 1 argument");
                        }
                        if (!(args[0] instanceof InterpretedEnumConstant other)
                                || other.babbleClass != babbleClass) {
                            throw new BabbleException(
                                    "Cannot compare "
                                            + babbleClass.name()
                                            + " and "
                                            + Types.describe(args[0]));
                        }
                        return Integer.compare(ordinal, other.ordinal);
                    };
        }
        return babbleClass.defaultMethod(memberName);
    }

    @Override
    public Object initMember(int index, Object val) {
        throw new BabbleException("Enum constants are immutable");
    }

    @Override
    public Object rawField(int index) {
        return members[index];
    }

    @Override
    public Object face() {
        Class<?>[] interfaces = babbleClass.javaInterfaces();
        if (interfaces.length == 0) {
            return this;
        }
        if (face == null) {
            face = Faces.create(this);
        }
        return face;
    }

    @Override
    public Object getMember(String memberName, boolean own) {
        ClassShape shape = babbleClass.shape();
        int index = shape.memberIndex(memberName);
        if (index >= 0) {
            if (shape.isPrivate(index) && !own) {
                throw Members.isPrivate(memberName);
            }
            Object v = members[index];
            if (shape.isMethod(index)) {
                if (v instanceof OverloadSet ov) {
                    return ov.bind(this);
                }
                return new BoundMethod((BabbleFunction) v, this);
            }
            return v;
        }
        if ("toString".equals(memberName)) {
            return new BoundMethod((thiz, rt, args, names, site) -> name, this);
        }
        if ("compareTo".equals(memberName)) {
            return new BoundMethod(
                    (thiz, rt, args, names, site) -> {
                        if (args.length != 1) {
                            throw new BabbleException("compareTo expects 1 argument");
                        }
                        if (!(args[0] instanceof InterpretedEnumConstant other)
                                || other.babbleClass != babbleClass) {
                            throw new BabbleException(
                                    "Cannot compare "
                                            + babbleClass.name()
                                            + " and "
                                            + Types.describe(args[0]));
                        }
                        return Integer.compare(ordinal, other.ordinal);
                    },
                    this);
        }
        Object def = babbleClass.defaultMethod(memberName);
        if (def instanceof OverloadSet ov) {
            return ov.bind(this);
        }
        if (def instanceof BabbleFunction bf) {
            return new BoundMethod(bf, this);
        }
        throw Members.noSuchMember(memberName);
    }

    @Override
    public void setMember(String memberName, Object val, boolean own) {
        ClassShape shape = babbleClass.shape();
        int index = shape.memberIndex(memberName);
        if (index >= 0) {
            if (shape.isMethod(index)) {
                throw Members.cannotAssignMethod(memberName);
            }
            throw Members.cannotAssignDef(memberName);
        }
        throw Members.noSuchMember(memberName);
    }

    @Override
    public int compareTo(InterpretedEnumConstant other) {
        if (other == null || other.babbleClass != babbleClass) {
            throw new BabbleException(
                    "Cannot compare " + babbleClass.name() + " and " + Types.describe(other));
        }
        return Integer.compare(this.ordinal, other.ordinal);
    }

    @Override
    public String toString() {
        ClassShape shape = babbleClass.shape();
        int idx = shape.memberIndex("toString");
        if (idx >= 0 && shape.isMethod(idx) && members[idx] instanceof BabbleFunction fn) {
            Object r = fn.invoke(this, runtime, Arguments.NONE, null, TO_STRING_SITE);
            return ErrorFormat.format(r);
        }
        return name;
    }

    @Override
    public boolean equals(Object o) {
        return this == o;
    }

    @Override
    public int hashCode() {
        return System.identityHashCode(this);
    }
}
