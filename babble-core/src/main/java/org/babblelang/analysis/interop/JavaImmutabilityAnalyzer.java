package org.babblelang.analysis.interop;

import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeModel;
import java.lang.classfile.FieldModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.ArrayStoreInstruction;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.MonitorInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.classfile.instruction.ThrowInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Proves structural deep immutability of a {@code final} Java class from its bytecode ({@code
 * BIP054} §3.1, §7.1).
 *
 * <p>A {@code final} non-array non-interface class is structurally deeply immutable when, across
 * its superclass chain up to {@code java.lang.Object}:
 *
 * <ol>
 *   <li>Every non-static field is {@code final} (in both reflection and class-file flags) and no
 *       method other than {@code <init>} executes {@code PUTFIELD} on that class.
 *   <li>Every non-static field's substituted type is a primitive, one of the target class's own
 *       type parameters, a deeply immutable non-raw class, or a {@link ParameterizedType} whose raw
 *       class is deeply immutable and whose type arguments recursively satisfy this rule.
 *   <li>No constructor leaks {@code this} (stores it into a field/static/array, returns/throws it,
 *       monitors it, captures it in {@code invokedynamic}, passes it as an argument, or invokes any
 *       method on it other than {@code INVOKESPECIAL <init>} on the declaring class or its
 *       superclass).
 * </ol>
 */
public final class JavaImmutabilityAnalyzer {
    private static final ConcurrentHashMap<Class<?>, Boolean> VERIFIED_CACHE =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Class<?>, Boolean> STANDARD_CACHE =
            new ConcurrentHashMap<>();

    private JavaImmutabilityAnalyzer() {}

    /**
     * Returns {@code true} iff {@code cls} is structurally deeply immutable with zero trusted
     * axioms ({@link AxiomRegistry#EMPTY}).
     */
    public static boolean isVerifiedImmutable(Class<?> cls, ClassLoader loader) {
        if (cls == null) {
            return false;
        }
        boolean cacheable = loader == null || cls.getClassLoader() == null;
        if (cacheable) {
            Boolean cached = VERIFIED_CACHE.get(cls);
            if (cached != null) {
                return cached;
            }
        }
        Checker checker = new Checker(AxiomRegistry.EMPTY, AxiomData.AxiomTable.EMPTY, loader);
        boolean result = checker.checkRoot(cls);
        if (cacheable && !checker.assumedCycle) {
            VERIFIED_CACHE.put(cls, result);
        }
        return result;
    }

    /**
     * Returns {@code true} iff {@code cls} is structurally deeply immutable, allowing field types
     * that are themselves deeply immutable under {@code axioms} or {@code localAxioms}.
     */
    public static boolean isImmutable(
            Class<?> cls,
            AxiomRegistry axioms,
            AxiomData.AxiomTable localAxioms,
            ClassLoader loader) {
        if (cls == null) {
            return false;
        }
        AxiomRegistry reg = axioms != null ? axioms : AxiomRegistry.EMPTY;
        AxiomData.AxiomTable local = localAxioms != null ? localAxioms : AxiomData.AxiomTable.EMPTY;
        if (reg == AxiomRegistry.EMPTY && local.isEmpty()) {
            return isVerifiedImmutable(cls, loader);
        }
        boolean useStandardCache =
                local.isEmpty()
                        && reg == AxiomRegistry.standard()
                        && (loader == null || cls.getClassLoader() == null);
        if (useStandardCache) {
            Boolean cached = STANDARD_CACHE.get(cls);
            if (cached != null) {
                return cached;
            }
        }
        Checker checker = new Checker(reg, local, loader);
        boolean result = checker.checkRoot(cls);
        if (useStandardCache && !checker.assumedCycle) {
            STANDARD_CACHE.put(cls, result);
        }
        return result;
    }

    private static final class Checker {
        private final AxiomRegistry axioms;
        private final AxiomData.AxiomTable localAxioms;
        private final ClassLoader loader;
        private final Set<Class<?>> visiting = new HashSet<>();
        boolean assumedCycle;

        Checker(AxiomRegistry axioms, AxiomData.AxiomTable localAxioms, ClassLoader loader) {
            this.axioms = axioms;
            this.localAxioms = localAxioms;
            this.loader = loader;
        }

        private boolean isTrustedFieldClass(Class<?> cls) {
            if (!localAxioms.isEmpty()
                    && AxiomData.lookupClassFlag(
                            cls, localAxioms::directClassAxiom, AxiomData.ClassAxiom::immutable)) {
                return true;
            }
            return axioms.isDeeplyImmutable(cls);
        }

        boolean checkRoot(Class<?> cls) {
            if (cls == null
                    || cls.isPrimitive()
                    || cls.isInterface()
                    || cls.isArray()
                    || cls == Object.class
                    || !Modifier.isFinal(cls.getModifiers())) {
                return false;
            }
            if (!visiting.add(cls)) {
                assumedCycle = true;
                return true;
            }
            try {
                return checkChain(cls);
            } finally {
                visiting.remove(cls);
            }
        }

        private boolean checkFieldClass(Class<?> cls) {
            if (isTrustedFieldClass(cls)) {
                return true;
            }
            boolean emptyAxioms = axioms == AxiomRegistry.EMPTY && localAxioms.isEmpty();
            if (emptyAxioms && (loader == null || cls.getClassLoader() == null)) {
                Boolean cached = VERIFIED_CACHE.get(cls);
                if (cached != null) {
                    return cached;
                }
            } else if (localAxioms.isEmpty()
                    && axioms == AxiomRegistry.standard()
                    && (loader == null || cls.getClassLoader() == null)) {
                Boolean cached = STANDARD_CACHE.get(cls);
                if (cached != null) {
                    return cached;
                }
            }
            return checkRoot(cls);
        }

        private boolean checkChain(Class<?> root) {
            Map<TypeVariable<?>, Type> env = new HashMap<>();
            Set<String> ownerChain = new HashSet<>();
            Class<?> c0 = root;
            while (c0 != null && c0 != Object.class) {
                ownerChain.add(JvmDescriptors.internalName(c0));
                c0 = c0.getSuperclass();
            }
            Class<?> cur = root;
            while (cur != null && cur != Object.class) {
                String internalName = JvmDescriptors.internalName(cur);
                ClassModel cm = BytecodeEffectAnalyzer.loadClassModel(internalName, loader);
                if (cm == null) {
                    return false;
                }
                for (FieldModel fm : cm.fields()) {
                    int flags = fm.flags().flagsMask();
                    if ((flags & ClassFile.ACC_STATIC) == 0 && (flags & ClassFile.ACC_FINAL) == 0) {
                        return false;
                    }
                }
                Field[] declaredFields;
                try {
                    declaredFields = cur.getDeclaredFields();
                } catch (Throwable t) {
                    return false;
                }
                for (Field f : declaredFields) {
                    int mods = f.getModifiers();
                    if (Modifier.isStatic(mods)) {
                        continue;
                    }
                    if (!Modifier.isFinal(mods)) {
                        return false;
                    }
                    if (!isImmutableFieldType(f.getGenericType(), root, env)) {
                        return false;
                    }
                }
                String superInternal = cm.superclass().map(c -> c.asInternalName()).orElse(null);
                for (MethodModel mm : cm.methods()) {
                    String mName = mm.methodName().stringValue();
                    if ("<init>".equals(mName)) {
                        if (mm.code().isEmpty()) {
                            return false;
                        }
                        if (!doesNotLeakThis(internalName, superInternal, mm, mm.code().get())) {
                            return false;
                        }
                    } else if (mm.code().isPresent()) {
                        if (writesOwnField(ownerChain, mm.code().get())) {
                            return false;
                        }
                    }
                }
                Type sup = cur.getGenericSuperclass();
                if (sup instanceof ParameterizedType pt
                        && pt.getRawType() instanceof Class<?> rawSup) {
                    TypeVariable<?>[] supParams = rawSup.getTypeParameters();
                    Type[] actuals = pt.getActualTypeArguments();
                    Map<TypeVariable<?>, Type> nextEnv = new HashMap<>(env);
                    for (int i = 0; i < Math.min(supParams.length, actuals.length); i++) {
                        nextEnv.put(supParams[i], substitute(actuals[i], env));
                    }
                    env = nextEnv;
                    cur = rawSup;
                } else if (sup instanceof Class<?> rawSup) {
                    cur = rawSup;
                } else {
                    break;
                }
            }
            return true;
        }

        private static Type substitute(Type type, Map<TypeVariable<?>, Type> env) {
            if (type instanceof TypeVariable<?> tv) {
                Type mapped = env.get(tv);
                return mapped != null ? mapped : tv;
            }
            return type;
        }

        private boolean isImmutableFieldType(
                Type rawType, Class<?> root, Map<TypeVariable<?>, Type> env) {
            Type t = substitute(rawType, env);
            if (t instanceof Class<?> c) {
                if (c.isPrimitive()) {
                    return true;
                }
                if (c.isArray() || c.getTypeParameters().length > 0) {
                    return false;
                }
                return checkFieldClass(c);
            }
            if (t instanceof TypeVariable<?> tv) {
                return root.equals(tv.getGenericDeclaration());
            }
            if (t instanceof ParameterizedType pt && pt.getRawType() instanceof Class<?> raw) {
                if (!checkFieldClass(raw)) {
                    return false;
                }
                for (Type arg : pt.getActualTypeArguments()) {
                    if (!isImmutableFieldType(arg, root, env)) {
                        return false;
                    }
                }
                return true;
            }
            return false;
        }
    }

    private static boolean writesOwnField(Set<String> ownerChain, CodeModel code) {
        for (CodeElement elem : code.elementList()) {
            if (elem instanceof FieldInstruction fi
                    && fi.opcode() == Opcode.PUTFIELD
                    && ownerChain.contains(fi.owner().asInternalName())) {
                return true;
            }
        }
        return false;
    }

    private record ThisVal(boolean carriesThis, int size) {
        static final ThisVal OTHER = new ThisVal(false, 1);
        static final ThisVal WIDE = new ThisVal(false, 2);
        static final ThisVal THIS = new ThisVal(true, 1);

        static ThisVal of(ClassDesc desc) {
            return JvmDescriptors.slotSize(desc) == 2 ? WIDE : OTHER;
        }
    }

    private static final class ThisLattice
            implements BytecodeDataflowAnalyzer.ValueLattice<ThisVal> {
        @Override
        public int sizeOf(ThisVal value) {
            return value.size();
        }

        @Override
        public ThisVal newParameterValue(boolean isInstanceMethod, int local, ClassDesc type) {
            if (isInstanceMethod && local == 0) {
                return ThisVal.THIS;
            }
            return ThisVal.of(type);
        }

        @Override
        public ThisVal newEmptyValue(int local) {
            return ThisVal.OTHER;
        }

        @Override
        public ThisVal newValue(ClassDesc type) {
            return ThisVal.of(type);
        }

        @Override
        public ThisVal newOperation(Instruction insn) {
            return switch (insn.opcode()) {
                case LCONST_0, LCONST_1, DCONST_0, DCONST_1, LDC2_W -> ThisVal.WIDE;
                case GETSTATIC ->
                        insn instanceof FieldInstruction fi
                                ? ThisVal.of(fi.typeSymbol())
                                : ThisVal.OTHER;
                default -> ThisVal.OTHER;
            };
        }

        @Override
        public ThisVal copyOperation(Instruction insn, ThisVal value) {
            return value;
        }

        @Override
        public ThisVal unaryOperation(Instruction insn, ThisVal value) {
            return switch (insn.opcode()) {
                case CHECKCAST -> value;
                case GETFIELD ->
                        insn instanceof FieldInstruction fi
                                ? ThisVal.of(fi.typeSymbol())
                                : ThisVal.OTHER;
                case I2L, I2D, F2L, F2D, LNEG, DNEG -> ThisVal.WIDE;
                default -> ThisVal.OTHER;
            };
        }

        @Override
        public ThisVal binaryOperation(Instruction insn, ThisVal value1, ThisVal value2) {
            return switch (insn.opcode()) {
                case LALOAD,
                        DALOAD,
                        LADD,
                        DADD,
                        LSUB,
                        DSUB,
                        LMUL,
                        DMUL,
                        LDIV,
                        DDIV,
                        LREM,
                        DREM,
                        LSHL,
                        LSHR,
                        LUSHR,
                        LAND,
                        LOR,
                        LXOR ->
                        ThisVal.WIDE;
                default -> ThisVal.OTHER;
            };
        }

        @Override
        public ThisVal ternaryOperation(
                Instruction insn, ThisVal value1, ThisVal value2, ThisVal value3) {
            return ThisVal.OTHER;
        }

        @Override
        public ThisVal naryOperation(Instruction insn, List<ThisVal> values) {
            if (insn instanceof InvokeInstruction ii) {
                ClassDesc rt = ii.typeSymbol().returnType();
                return ConstantDescs.CD_void.equals(rt) ? ThisVal.OTHER : ThisVal.of(rt);
            }
            if (insn instanceof InvokeDynamicInstruction idi) {
                ClassDesc rt = idi.typeSymbol().returnType();
                return ConstantDescs.CD_void.equals(rt) ? ThisVal.OTHER : ThisVal.of(rt);
            }
            return ThisVal.OTHER;
        }

        @Override
        public ThisVal merge(ThisVal value1, ThisVal value2) {
            boolean carries = value1.carriesThis() || value2.carriesThis();
            if (carries) {
                return ThisVal.THIS;
            }
            return value1.size() == 2 && value2.size() == 2 ? ThisVal.WIDE : ThisVal.OTHER;
        }
    }

    private static boolean doesNotLeakThis(
            String ownerInternal, String superInternal, MethodModel method, CodeModel code) {
        BytecodeDataflowAnalyzer.AnalyzedCode<ThisVal> analyzed;
        try {
            analyzed =
                    new BytecodeDataflowAnalyzer<>(new ThisLattice())
                            .analyze(ownerInternal, method, code);
        } catch (BytecodeDataflowAnalyzer.AnalysisException e) {
            return false;
        }
        CodeElement[] elements = analyzed.elements();
        var frames = analyzed.frames();
        for (int i = 0; i < elements.length; i++) {
            var frame = frames[i];
            if (frame == null || !(elements[i] instanceof Instruction insn)) {
                continue;
            }
            int top = frame.getStackSize();
            switch (insn) {
                case FieldInstruction fi -> {
                    if (fi.opcode() == Opcode.PUTFIELD || fi.opcode() == Opcode.PUTSTATIC) {
                        if (frame.getStack(top - 1).carriesThis()) {
                            return false;
                        }
                    }
                }
                case ArrayStoreInstruction ignored -> {
                    if (frame.getStack(top - 1).carriesThis()
                            || frame.getStack(top - 3).carriesThis()) {
                        return false;
                    }
                }
                case ReturnInstruction ri -> {
                    if (ri.opcode() == Opcode.ARETURN && frame.getStack(top - 1).carriesThis()) {
                        return false;
                    }
                }
                case ThrowInstruction ignored -> {
                    if (frame.getStack(top - 1).carriesThis()) {
                        return false;
                    }
                }
                case MonitorInstruction ignored -> {
                    if (frame.getStack(top - 1).carriesThis()) {
                        return false;
                    }
                }
                case InvokeDynamicInstruction idi -> {
                    int params = idi.typeSymbol().parameterCount();
                    for (int k = 0; k < params; k++) {
                        if (frame.getStack(top - params + k).carriesThis()) {
                            return false;
                        }
                    }
                }
                case InvokeInstruction ii -> {
                    int params = ii.typeSymbol().parameterCount();
                    for (int k = 0; k < params; k++) {
                        if (frame.getStack(top - params + k).carriesThis()) {
                            return false;
                        }
                    }
                    if (ii.opcode() != Opcode.INVOKESTATIC) {
                        ThisVal recv = frame.getStack(top - params - 1);
                        if (recv.carriesThis()) {
                            boolean allowedInit =
                                    ii.opcode() == Opcode.INVOKESPECIAL
                                            && "<init>".equals(ii.name().stringValue())
                                            && (ownerInternal.equals(ii.owner().asInternalName())
                                                    || (superInternal != null
                                                            && superInternal.equals(
                                                                    ii.owner().asInternalName())));
                            if (!allowedInit) {
                                return false;
                            }
                        }
                    }
                }
                default -> {}
            }
        }
        return true;
    }
}
