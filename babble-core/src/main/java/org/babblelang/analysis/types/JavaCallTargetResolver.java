package org.babblelang.analysis.types;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.List;
import org.babblelang.analysis.model.CoreMemberRegistry;
import org.babblelang.analysis.model.CoreOpId;
import org.babblelang.analysis.model.CoreOpSpec;
import org.babblelang.analysis.model.CoreTypeFamily;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.IntersectionType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.runtime.jvm.CharRange;
import org.babblelang.runtime.jvm.DoubleRange;
import org.babblelang.runtime.jvm.EnumRange;
import org.babblelang.runtime.jvm.IntRange;
import org.babblelang.runtime.jvm.JavaTypes;
import org.babblelang.runtime.jvm.LongRange;
import org.babblelang.runtime.jvm.Range;

/**
 * AST-free static resolution of Java field reads/writes, Java method/constructor calls, range
 * runtime methods, and fixed-schema {@code array}/{@code slice} core operations ({@code
 * BIP098-D6}).
 */
public final class JavaCallTargetResolver {
    private static final Method RANGE_INCLUSIVE = lookupMethod(Range.class, "inclusive");
    private static final Method RANGE_IS_EMPTY = lookupMethod(Range.class, "isEmpty");
    private static final Method OBJECT_EQUALS = lookupMethod(Object.class, "equals", Object.class);
    private static final Method OBJECT_HASH_CODE = lookupMethod(Object.class, "hashCode");
    private static final Method OBJECT_TO_STRING = lookupMethod(Object.class, "toString");

    private enum RangeOps {
        INT(IntRange.class, "Int", int.class, int.class, true),
        SUB_INT(IntRange.class, "Int", int.class, int.class, false),
        LONG(LongRange.class, "Long", long.class, long.class, true),
        CHAR(CharRange.class, "Char", char.class, int.class, true),
        DOUBLE(DoubleRange.class, "Double", double.class, null, true),
        FLOAT(DoubleRange.class, "Double", double.class, null, false),
        ENUM(EnumRange.class, "", Object.class, int.class, false),
        GENERIC(Range.class, "", Object.class, null, false);

        final Method start;
        final Method end;
        final Method contains;
        final Method step;
        final Method reversed;
        final Method iterator;

        RangeOps(
                Class<?> cls,
                String suffix,
                Class<?> containsParam,
                Class<?> stepParam,
                boolean exactBounds) {
            this.start =
                    exactBounds
                            ? lookupMethod(cls, "start" + suffix)
                            : lookupMethod(Range.class, "start");
            this.end =
                    exactBounds
                            ? lookupMethod(cls, "end" + suffix)
                            : lookupMethod(Range.class, "end");
            this.contains = lookupMethod(cls, "contains" + suffix, containsParam);
            this.step = stepParam != null ? lookupMethod(cls, "step", stepParam) : null;
            this.reversed = stepParam != null ? lookupMethod(cls, "reversed") : null;
            this.iterator = stepParam != null ? lookupMethod(cls, "iterator") : null;
        }

        static RangeOps of(Type elem) {
            elem = Type.unrefined(elem);
            if (elem == Type.INT) {
                return INT;
            }
            if (elem == Type.BYTE || elem == Type.SHORT) {
                return SUB_INT;
            }
            if (elem == Type.LONG) {
                return LONG;
            }
            if (elem == Type.CHAR) {
                return CHAR;
            }
            if (elem == Type.DOUBLE) {
                return DOUBLE;
            }
            if (elem == Type.FLOAT) {
                return FLOAT;
            }
            if (elem instanceof InstanceType inst && inst.descriptor().isEnum()) {
                return ENUM;
            }
            return GENERIC;
        }
    }

    private static Method lookupMethod(Class<?> owner, String name, Class<?>... params) {
        try {
            return owner.getMethod(name, params);
        } catch (NoSuchMethodException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    public record ResolvedArrayOp(CoreOpId opId, LoweringTargets.ArrayOpTarget target) {}

    public record ResolvedSliceOp(CoreOpId opId, LoweringTargets.SliceOpTarget target) {}

    private JavaCallTargetResolver() {}

    /**
     * Resolves the static target of reading the Java field {@code receiver.name}, or {@code null}
     * when it is not a statically accessible Java field.
     */
    public static LoweringTargets.JavaFieldTarget resolveFieldRead(
            Type receiver, String name, TypeAlgebra algebra) {
        JavaTypeBridge.JavaMember member;
        if (receiver instanceof Type.JavaClassValue value) {
            if (JavaTypeBridge.publicMemberClass(value.type(), name) != null) {
                return null;
            }
            member = JavaTypeBridge.javaMember(value.type(), List.of(), name, true, algebra);
        } else if (receiver instanceof JavaInstanceType instance) {
            member =
                    JavaTypeBridge.javaMember(
                            instance.type(), instance.typeArguments(), name, false, algebra);
        } else if (receiver instanceof Type.Array array && array.isRank1()) {
            member =
                    JavaTypeBridge.javaMember(
                            JavaTypeBridge.checkedArrayClass(array),
                            List.of(),
                            name,
                            false,
                            algebra);
        } else if (receiver instanceof IntersectionType inter) {
            for (Type m : inter.members()) {
                if (m instanceof JavaInstanceType ji) {
                    JavaTypeBridge.JavaMember jm =
                            JavaTypeBridge.javaMember(
                                    ji.type(), ji.typeArguments(), name, false, algebra);
                    if (jm.error() == null && jm.fieldTarget() != null) {
                        return jm.fieldTarget();
                    }
                }
            }
            return null;
        } else {
            return null;
        }
        return member.error() == null ? member.fieldTarget() : null;
    }

    /**
     * Resolves the static target of writing the Java field {@code receiver.name}, or {@code null}
     * when not statically assignable.
     */
    public static LoweringTargets.JavaFieldTarget resolveFieldWrite(
            Type receiver, String name, Type assignType) {
        if (JavaTypeBridge.assignedField(receiver, name)
                instanceof JavaTypeBridge.AssignedField field) {
            return field.target(assignType);
        }
        return null;
    }

    /** Resolves a specialized {@link Range} runtime method for {@code elem}. */
    public static Method resolveRangeJavaMethod(Type elem, String name, int argCount) {
        CoreOpSpec spec = CoreMemberRegistry.lookupRaw(CoreTypeFamily.RANGE, name);
        if (spec == null
                || !(spec.loweringSpec() instanceof CoreOpSpec.CoreLoweringSpec.RangeOp rangeOp)
                || rangeOp.arity() != argCount) {
            return null;
        }
        RangeOps ops = RangeOps.of(elem);
        Method m =
                switch (rangeOp.kind()) {
                    case START -> ops.start;
                    case END -> ops.end;
                    case INCLUSIVE -> RANGE_INCLUSIVE;
                    case IS_EMPTY -> RANGE_IS_EMPTY;
                    case CONTAINS -> ops.contains;
                    case STEP -> ops.step;
                    case REVERSED -> ops.reversed;
                    case ITERATOR -> ops.iterator;
                    case EQUALS -> OBJECT_EQUALS;
                    case HASH_CODE -> OBJECT_HASH_CODE;
                    case TO_STRING -> OBJECT_TO_STRING;
                };
        return m != null && m.getParameterCount() == argCount ? m : null;
    }

    /**
     * Resolves a fixed-schema {@code array of T} operation target when statically lowerable, or
     * {@code null}.
     */
    public static ResolvedArrayOp resolveArrayOp(
            Type rawRecv,
            boolean isSuperReceiver,
            String name,
            boolean hasSpread,
            boolean hasNamed,
            int argc) {
        if (isSuperReceiver
                || hasSpread
                || !(rawRecv instanceof Type.Array arr)
                || !arr.isRank1()) {
            return null;
        }
        CoreOpSpec spec = CoreMemberRegistry.lookup(arr, name);
        if (spec == null
                || !(spec.loweringSpec()
                        instanceof CoreOpSpec.CoreLoweringSpec.ArrayOp arrayLowering)) {
            return null;
        }
        Type elem = arr.element();
        LoweringTargets.ArrayOpKind kind =
                arrayLowering.resolve(hasNamed, argc, PureOperatorRules.hasDefaultElement(elem));
        if (kind == null) {
            return null;
        }
        Class<?> arrCls = JavaTypeBridge.checkedArrayClass(arr);
        return new ResolvedArrayOp(
                spec.id(),
                new LoweringTargets.ArrayOpTarget(
                        kind, PrimitiveKind.of(elem), arrCls, arrCls.getComponentType()));
    }

    /**
     * Resolves a fixed-schema {@code slice of T} operation (or {@code array}-to-{@code slice} view
     * operation) target when statically lowerable, or {@code null}.
     */
    public static ResolvedSliceOp resolveSliceOp(
            Type rawRecv,
            boolean isSuperReceiver,
            String name,
            boolean hasSpread,
            boolean hasNamed,
            int argc) {
        if (isSuperReceiver
                || hasSpread
                || (!(rawRecv instanceof Type.Array arr0 && arr0.isRank1())
                        && !(rawRecv instanceof Type.Slice sl0 && sl0.isRank1()))) {
            return null;
        }
        CoreOpSpec spec = CoreMemberRegistry.lookup(rawRecv, name);
        if (spec == null
                || !(spec.loweringSpec()
                        instanceof CoreOpSpec.CoreLoweringSpec.SliceOp sliceLowering)) {
            return null;
        }
        LoweringTargets.SliceOpKind kind = sliceLowering.resolve(hasNamed, argc);
        if (kind == null) {
            return null;
        }
        Type elem =
                rawRecv instanceof Type.Array arr
                        ? arr.element()
                        : ((Type.Slice) rawRecv).element();
        Type.Array backingArr = rawRecv instanceof Type.Array arr ? arr : new Type.Array(elem);
        Class<?> arrCls = JavaTypeBridge.checkedArrayClass(backingArr);
        return new ResolvedSliceOp(
                spec.id(),
                new LoweringTargets.SliceOpTarget(
                        kind, PrimitiveKind.of(elem), arrCls, arrCls.getComponentType()));
    }

    /**
     * Resolves a direct Java constructor target when accessible and statically applicable to {@code
     * rawArgTypes} ({@code null} when any call argument is named).
     */
    public static LoweringTargets.JavaConstructorTarget resolveConstructor(
            Constructor<?> ctor, boolean varArgs, List<Type> rawArgTypes) {
        if (ctor == null || rawArgTypes == null) {
            return null;
        }
        Class<?> java = ctor.getDeclaringClass();
        if (Modifier.isPublic(ctor.getModifiers())
                && Modifier.isPublic(java.getModifiers())
                && JavaTypes.isAccessible(java)
                && staticallyApplicable(ctor.getParameterTypes(), varArgs, rawArgTypes)) {
            return new LoweringTargets.JavaConstructorTarget(ctor, varArgs);
        }
        return null;
    }

    /**
     * Resolves a direct Java method target when accessible and statically applicable to {@code
     * rawArgTypes} ({@code null} when any call argument is named).
     */
    public static LoweringTargets.JavaCallTarget resolveMethod(
            Method best,
            boolean varArgs,
            Type rawReceiverType,
            boolean isSuperReceiver,
            List<Type> rawArgTypes) {
        if (best == null || rawReceiverType == null || isSuperReceiver || rawArgTypes == null) {
            return null;
        }
        Type receiverType = rawReceiverType;
        while (receiverType instanceof TypeVar tv
                && tv.bound() != null
                && tv.bound() != Type.ERROR) {
            receiverType = tv.bound();
        }
        boolean isJavaLike =
                receiverType instanceof Type.JavaClassValue
                        || receiverType instanceof JavaInstanceType
                        || receiverType instanceof Type.Array
                        || receiverType == Type.STRING;
        if (!isJavaLike && receiverType instanceof IntersectionType inter) {
            isJavaLike =
                    inter.members().stream()
                            .anyMatch(m ->
                                    m instanceof JavaInstanceType
                                            || (m instanceof InstanceType inst
                                                    && TypeAlgebra.implementsJava(
                                                            inst.descriptor(),
                                                            best.getDeclaringClass())));
        } else if (!isJavaLike && receiverType instanceof InstanceType inst) {
            isJavaLike = TypeAlgebra.implementsJava(inst.descriptor(), best.getDeclaringClass());
        }
        if (!isJavaLike) {
            return null;
        }
        Method accessible = JavaTypes.accessible(best);
        if (accessible == null
                || !Modifier.isPublic(accessible.getModifiers())
                || !Modifier.isPublic(accessible.getDeclaringClass().getModifiers())
                || !JavaTypes.isAccessible(accessible.getDeclaringClass())
                || !JavaTypeBridge.isBytecodeAccessible(accessible.getReturnType())) {
            return null;
        }
        boolean isStatic = Modifier.isStatic(accessible.getModifiers());
        if ((receiverType instanceof Type.JavaClassValue && !isStatic)
                || !staticallyApplicable(accessible.getParameterTypes(), varArgs, rawArgTypes)) {
            return null;
        }
        boolean unwrapReceiver = !isStatic && receiverType != Type.STRING;
        return new LoweringTargets.JavaCallTarget(accessible, isStatic, unwrapReceiver, varArgs);
    }

    private static boolean isApplicableJavaArg(Class<?> paramType, Type argType) {
        return JavaApplicability.guaranteedApplicable(paramType, argType)
                && JavaTypeBridge.supportedStaticJavaArg(paramType, argType);
    }

    private static boolean staticallyApplicable(
            Class<?>[] paramTypes, boolean varArgs, List<Type> argTypes) {
        if (!varArgs) {
            if (paramTypes.length != argTypes.size()) {
                return false;
            }
            for (int i = 0; i < paramTypes.length; i++) {
                if (!isApplicableJavaArg(paramTypes[i], argTypes.get(i))) {
                    return false;
                }
            }
            return true;
        }
        int fixed = paramTypes.length - 1;
        if (fixed < 0 || argTypes.size() < fixed || !paramTypes[fixed].isArray()) {
            return false;
        }
        Class<?> comp = paramTypes[fixed].getComponentType();
        if (!JavaTypeBridge.isBytecodeAccessible(comp)) {
            return false;
        }
        for (int i = 0; i < fixed; i++) {
            if (!isApplicableJavaArg(paramTypes[i], argTypes.get(i))) {
                return false;
            }
        }
        for (int i = fixed; i < argTypes.size(); i++) {
            if (!isApplicableJavaArg(comp, argTypes.get(i))) {
                return false;
            }
        }
        return true;
    }
}
