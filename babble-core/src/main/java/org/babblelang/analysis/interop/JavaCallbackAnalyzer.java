package org.babblelang.analysis.interop;

import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.ArrayStoreInstruction;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.classfile.instruction.ThrowInstruction;
import java.lang.classfile.instruction.TypeCheckInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.effects.Effect;
import org.babblelang.runtime.jvm.JavaTypes;

/**
 * Proves from bytecode which functional-interface (SAM) parameters of a Java executable run only
 * during the call on the calling thread ({@code BIP054-D9}).
 *
 * <p>A SAM parameter is proven during-call when every value carrying it is only:
 *
 * <ul>
 *   <li>invoked synchronously on its own functional method or read-only {@code Object} methods,
 *   <li>passed to a closed helper parameter that neither stores nor escapes it (while propagating
 *       returned parameters back into the caller's dataflow lattice, so {@code
 *       Objects.requireNonNull(cb)} popped by the caller does not mark {@code cb} retained),
 *   <li>passed to a trusted single-threaded curated {@code calling} parameter (only when {@code
 *       axioms != AxiomRegistry.EMPTY}), or
 *   <li>narrowed via {@code CHECKCAST} to a {@code final} non-interface non-array Java class (no
 *       Babble closure or SAM class can pass that cast, as in {@code LocalDate.with}).
 * </ul>
 *
 * <p>Any store to a field/static/array, capture by {@code invokedynamic} ({@code
 * LambdaMetafactory}), {@code athrow}, {@code areturn} from the root executable, or open/native
 * call marks the callback retained.
 */
public final class JavaCallbackAnalyzer {
    private static final int MAX_CALL_DEPTH = 6;
    private static final int MAX_TRACKED_SLOTS = 63;
    private static final Set<String> OBJECT_READ_METHODS =
            Set.of("getClass", "hashCode", "equals", "toString");

    private JavaCallbackAnalyzer() {}

    /** Returns whether {@code exec} has any non-varargs functional-interface parameter. */
    public static boolean hasSamParam(Executable exec) {
        if (exec == null) {
            return false;
        }
        Class<?>[] pts = exec.getParameterTypes();
        java.lang.reflect.Type[] gpts = exec.getGenericParameterTypes();
        int limit = exec.isVarArgs() ? pts.length - 1 : pts.length;
        for (int i = 0; i < Math.min(limit, MAX_TRACKED_SLOTS); i++) {
            java.lang.reflect.Type gpt = i < gpts.length ? gpts[i] : pts[i];
            if (samInterfaceOf(gpt, pts[i]) != null) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns the 0-based parameter indices of {@code exec} whose SAM callback argument is proven
     * to run only during the call on the calling thread.
     */
    public static Set<Integer> duringCallSamParams(
            Executable exec, AxiomRegistry axioms, ClassLoader loader) {
        if (!hasSamParam(exec)) {
            return Set.of();
        }
        Class<?>[] pts = exec.getParameterTypes();
        java.lang.reflect.Type[] gpts = exec.getGenericParameterTypes();
        int limit = Math.min(exec.isVarArgs() ? pts.length - 1 : pts.length, MAX_TRACKED_SLOTS);
        long candidateMask = 0L;
        Class<?>[] samClasses = new Class<?>[limit];
        Method[] samMethods = new Method[limit];
        for (int i = 0; i < limit; i++) {
            java.lang.reflect.Type gpt = i < gpts.length ? gpts[i] : pts[i];
            Class<?> samCls = samInterfaceOf(gpt, pts[i]);
            if (samCls != null) {
                Method sam = JavaTypes.functionalMethod(samCls);
                if (sam != null) {
                    candidateMask |= 1L << i;
                    samClasses[i] = samCls;
                    samMethods[i] = sam;
                }
            }
        }
        if (candidateMask == 0L) {
            return Set.of();
        }
        boolean isCtor = exec instanceof Constructor<?>;
        String owner = JvmDescriptors.internalName(exec.getDeclaringClass());
        String name = isCtor ? "<init>" : exec.getName();
        String desc =
                isCtor
                        ? JvmDescriptors.constructorDescriptor((Constructor<?>) exec)
                        : JvmDescriptors.methodDescriptor((Method) exec);
        BytecodeEffectAnalyzer.DeclaredMethod declared =
                BytecodeEffectAnalyzer.findDeclaredMethod(owner, name, desc, loader);
        if (declared == null || declared.model().code().isEmpty()) {
            return Set.of();
        }
        Analyzer analyzer = new Analyzer(axioms != null ? axioms : AxiomRegistry.EMPTY, loader);
        HelperSummary summary =
                analyzer.analyzeRoot(
                        declared.owner(),
                        declared.model(),
                        declared.model().code().get(),
                        samClasses,
                        samMethods,
                        candidateMask);
        long provenMask = candidateMask & ~(summary.retainedMask() | summary.returnedMask());
        if (provenMask == 0L) {
            return Set.of();
        }
        Set<Integer> out = new LinkedHashSet<>();
        for (int i = 0; i < limit; i++) {
            if ((provenMask & (1L << i)) != 0L) {
                out.add(i);
            }
        }
        return Set.copyOf(out);
    }

    private static Class<?> samInterfaceOf(
            java.lang.reflect.Type genericType, Class<?> rawFallback) {
        if (genericType instanceof Class<?> cls) {
            return JavaTypes.isFunctionalInterface(cls) ? cls : null;
        }
        if (genericType instanceof java.lang.reflect.ParameterizedType pt
                && pt.getRawType() instanceof Class<?> raw) {
            return JavaTypes.isFunctionalInterface(raw) ? raw : null;
        }
        if (genericType instanceof java.lang.reflect.TypeVariable<?> tv) {
            Class<?> sam = null;
            Method samMethod = null;
            for (java.lang.reflect.Type bound : tv.getBounds()) {
                if (bound == Object.class) {
                    continue;
                }
                Class<?> bClass = null;
                if (bound instanceof Class<?> c) {
                    bClass = c;
                } else if (bound instanceof java.lang.reflect.ParameterizedType pt
                        && pt.getRawType() instanceof Class<?> raw) {
                    bClass = raw;
                }
                if (bClass == null || !bClass.isInterface()) {
                    return null;
                }
                if (JavaTypes.abstractMethods(bClass).isEmpty()) {
                    continue;
                }
                Method m = JavaTypes.functionalMethod(bClass);
                if (m == null) {
                    return null;
                }
                if (sam == null) {
                    sam = bClass;
                    samMethod = m;
                } else if (!sameSamSignature(samMethod, m)) {
                    return null;
                }
            }
            return sam;
        }
        return rawFallback != null && JavaTypes.isFunctionalInterface(rawFallback)
                ? rawFallback
                : null;
    }

    private static boolean sameSamSignature(Method a, Method b) {
        return a.getName().equals(b.getName()) && a.getParameterCount() == b.getParameterCount();
    }

    private record HelperSummary(long retainedMask, long returnedMask) {
        static final HelperSummary ESCAPES_ALL = new HelperSummary(-1L, 0L);
    }

    private record SamVal(long bits, int size) {
        static final SamVal NONE = new SamVal(0L, 1);
        static final SamVal WIDE = new SamVal(0L, 2);

        static SamVal of(long bits, int size) {
            if (bits == 0L) {
                return size == 2 ? WIDE : NONE;
            }
            return new SamVal(bits, size);
        }

        static SamVal ofDesc(ClassDesc desc) {
            return JvmDescriptors.slotSize(desc) == 2 ? WIDE : NONE;
        }
    }

    private static final class Analyzer {
        private final AxiomRegistry axioms;
        private final ClassLoader loader;
        private final Map<String, HelperSummary> summaryCache = new HashMap<>();

        Analyzer(AxiomRegistry axioms, ClassLoader loader) {
            this.axioms = axioms;
            this.loader = loader;
        }

        HelperSummary analyzeRoot(
                String owner,
                MethodModel method,
                CodeModel code,
                Class<?>[] paramTypes,
                Method[] samMethods,
                long candidateMask) {
            boolean isStatic = (method.flags().flagsMask() & ClassFile.ACC_STATIC) != 0;
            Map<Integer, Long> localBits = new HashMap<>();
            int local = isStatic ? 0 : 1;
            List<ClassDesc> descParams = method.methodTypeSymbol().parameterList();
            for (int p = 0; p < descParams.size(); p++) {
                if (p < samMethods.length && (candidateMask & (1L << p)) != 0L) {
                    localBits.put(local, 1L << p);
                }
                local += JvmDescriptors.slotSize(descParams.get(p));
            }
            return runAnalysis(
                    owner, method, code, localBits, paramTypes, samMethods, candidateMask, 0);
        }

        private HelperSummary helperSummary(String owner, String name, String desc, int depth) {
            String key = owner + "." + name + desc;
            HelperSummary cached = summaryCache.get(key);
            if (cached != null) {
                return cached;
            }
            if (depth > MAX_CALL_DEPTH) {
                return HelperSummary.ESCAPES_ALL;
            }
            BytecodeEffectAnalyzer.DeclaredMethod declared =
                    BytecodeEffectAnalyzer.findDeclaredMethod(owner, name, desc, loader);
            if (declared == null || declared.model().code().isEmpty()) {
                return HelperSummary.ESCAPES_ALL;
            }
            MethodModel mm = declared.model();
            boolean isStatic = (mm.flags().flagsMask() & ClassFile.ACC_STATIC) != 0;
            List<ClassDesc> descParams = mm.methodTypeSymbol().parameterList();
            int totalSlots = descParams.size() + (isStatic ? 0 : 1);
            if (totalSlots > MAX_TRACKED_SLOTS) {
                return HelperSummary.ESCAPES_ALL;
            }
            summaryCache.put(key, HelperSummary.ESCAPES_ALL);
            Map<Integer, Long> localBits = new HashMap<>();
            int local = 0;
            int slotIdx = 0;
            if (!isStatic) {
                localBits.put(local++, 1L << slotIdx++);
            }
            for (ClassDesc pt : descParams) {
                localBits.put(local, 1L << slotIdx++);
                local += JvmDescriptors.slotSize(pt);
            }
            HelperSummary result =
                    runAnalysis(
                            declared.owner(),
                            mm,
                            mm.code().get(),
                            localBits,
                            null,
                            null,
                            0L,
                            depth);
            summaryCache.put(key, result);
            return result;
        }

        private HelperSummary runAnalysis(
                String owner,
                MethodModel method,
                CodeModel code,
                Map<Integer, Long> localBits,
                Class<?>[] rootParamTypes,
                Method[] rootSamMethods,
                long rootCandidateMask,
                int depth) {
            SamLattice lattice = new SamLattice(localBits, depth);
            BytecodeDataflowAnalyzer.AnalyzedCode<SamVal> analyzed;
            try {
                analyzed = new BytecodeDataflowAnalyzer<>(lattice).analyze(owner, method, code);
            } catch (BytecodeDataflowAnalyzer.AnalysisException e) {
                return HelperSummary.ESCAPES_ALL;
            }
            long retainedMask = 0L;
            long returnedMask = 0L;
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
                            retainedMask |= frame.getStack(top - 1).bits();
                        }
                    }
                    case ArrayStoreInstruction ignored ->
                            retainedMask |= frame.getStack(top - 1).bits();
                    case ReturnInstruction ri -> {
                        if (ri.opcode() == Opcode.ARETURN) {
                            returnedMask |= frame.getStack(top - 1).bits();
                        }
                    }
                    case ThrowInstruction ignored -> retainedMask |= frame.getStack(top - 1).bits();
                    case InvokeDynamicInstruction idi -> {
                        int params = idi.typeSymbol().parameterCount();
                        for (int k = 0; k < params; k++) {
                            retainedMask |= frame.getStack(top - params + k).bits();
                        }
                    }
                    case InvokeInstruction ii -> {
                        int params = ii.typeSymbol().parameterCount();
                        boolean isStatic = ii.opcode() == Opcode.INVOKESTATIC;
                        int base = top - params - (isStatic ? 0 : 1);
                        SamVal recv = isStatic ? SamVal.NONE : frame.getStack(base);
                        long argBitsUnion = 0L;
                        for (int k = 0; k < params; k++) {
                            argBitsUnion |= frame.getStack(base + (isStatic ? 0 : 1) + k).bits();
                        }
                        if (recv.bits() == 0L && argBitsUnion == 0L) {
                            break;
                        }
                        // Object.getClass() is final native and never retains its receiver.
                        if (ii.opcode() == Opcode.INVOKEVIRTUAL
                                && "getClass".equals(ii.name().stringValue())
                                && "()Ljava/lang/Class;".equals(ii.type().stringValue())) {
                            retainedMask |= argBitsUnion;
                            break;
                        }
                        // Case 1: direct synchronous invocation on a root SAM parameter.
                        if (!isStatic
                                && rootSamMethods != null
                                && recv.bits() != 0L
                                && (recv.bits() & ~rootCandidateMask) == 0L
                                && isDirectSamCall(
                                        ii, recv.bits(), rootParamTypes, rootSamMethods, params)) {
                            retainedMask |= argBitsUnion;
                            break;
                        }
                        // Case 2: closed helper call.
                        if (isClosedCall(ii)) {
                            HelperSummary callee =
                                    helperSummary(
                                            ii.owner().asInternalName(),
                                            ii.name().stringValue(),
                                            ii.type().stringValue(),
                                            depth + 1);
                            if (callee == HelperSummary.ESCAPES_ALL) {
                                retainedMask |= recv.bits() | argBitsUnion;
                            } else {
                                if (!isStatic && (callee.retainedMask() & 1L) != 0L) {
                                    retainedMask |= recv.bits();
                                }
                                int slotOffset = isStatic ? 0 : 1;
                                for (int k = 0; k < params; k++) {
                                    if ((callee.retainedMask() & (1L << (slotOffset + k))) != 0L) {
                                        retainedMask |=
                                                frame.getStack(base + slotOffset + k).bits();
                                    }
                                }
                            }
                            break;
                        }
                        // Case 3: trusted single-threaded curated calling axiom.
                        AxiomData.MemberAxiom trusted = lookupTrustedCallingAxiom(ii);
                        if (trusted != null) {
                            if (!isStatic && !trusted.borrowReceiver()) {
                                retainedMask |= recv.bits();
                            }
                            boolean[] borrowParams = trusted.borrowParams();
                            Set<Integer> calling = trusted.callingParams();
                            int slotOffset = isStatic ? 0 : 1;
                            for (int k = 0; k < params; k++) {
                                boolean safeParam =
                                        (borrowParams != null
                                                        && k < borrowParams.length
                                                        && borrowParams[k])
                                                || calling.contains(k);
                                if (!safeParam) {
                                    retainedMask |= frame.getStack(base + slotOffset + k).bits();
                                }
                            }
                            break;
                        }
                        // Case 4: any other call conservatively retains all passed callbacks.
                        retainedMask |= recv.bits() | argBitsUnion;
                    }
                    default -> {}
                }
            }
            return new HelperSummary(retainedMask, returnedMask);
        }

        private boolean isDirectSamCall(
                InvokeInstruction ii,
                long recvBits,
                Class<?>[] rootParamTypes,
                Method[] rootSamMethods,
                int argCount) {
            if (ii.opcode() != Opcode.INVOKEINTERFACE && ii.opcode() != Opcode.INVOKEVIRTUAL) {
                return false;
            }
            String mName = ii.name().stringValue();
            String ownerInternal = ii.owner().asInternalName();
            if ("java/lang/Object".equals(ownerInternal) && OBJECT_READ_METHODS.contains(mName)) {
                return true;
            }
            Class<?> callOwner = BytecodeEffectAnalyzer.loadClass(ownerInternal, loader);
            if (callOwner == null) {
                return false;
            }
            long bits = recvBits;
            while (bits != 0L) {
                int p = Long.numberOfTrailingZeros(bits);
                bits &= bits - 1;
                if (p >= rootSamMethods.length || rootSamMethods[p] == null) {
                    return false;
                }
                Method sam = rootSamMethods[p];
                Class<?> paramCls = rootParamTypes[p];
                if (!callOwner.isAssignableFrom(paramCls)) {
                    return false;
                }
                boolean matchesObject = OBJECT_READ_METHODS.contains(mName);
                boolean matchesSam =
                        sam.getName().equals(mName) && sam.getParameterCount() == argCount;
                if (!matchesObject && !matchesSam) {
                    return false;
                }
            }
            return true;
        }

        private boolean isClosedCall(InvokeInstruction ii) {
            return switch (ii.opcode()) {
                case INVOKESTATIC, INVOKESPECIAL -> true;
                case INVOKEVIRTUAL -> {
                    Class<?> cls =
                            BytecodeEffectAnalyzer.loadClass(ii.owner().asInternalName(), loader);
                    Method m =
                            cls == null
                                    ? null
                                    : BytecodeEffectAnalyzer.findReflectedMethod(
                                            cls, ii.name().stringValue(), ii.type().stringValue());
                    yield m != null
                            && (Modifier.isFinal(cls.getModifiers())
                                    || Modifier.isFinal(m.getModifiers())
                                    || Modifier.isPrivate(m.getModifiers()));
                }
                default -> false;
            };
        }

        private AxiomData.MemberAxiom lookupTrustedCallingAxiom(InvokeInstruction ii) {
            if (axioms == AxiomRegistry.EMPTY) {
                return null;
            }
            Class<?> cls = BytecodeEffectAnalyzer.loadClass(ii.owner().asInternalName(), loader);
            if (cls == null) {
                return null;
            }
            String mName = ii.name().stringValue();
            String desc = ii.type().stringValue();
            AxiomData.MemberAxiom ax;
            if ("<init>".equals(mName)) {
                Constructor<?> c = BytecodeEffectAnalyzer.findReflectedConstructor(cls, desc);
                ax = c != null ? axioms.constructorAxiom(cls, c) : null;
            } else {
                Method m = BytecodeEffectAnalyzer.findReflectedMethod(cls, mName, desc);
                ax = m != null ? axioms.methodAxiom(cls, mName, m) : null;
            }
            if (ax == null || ax.inferredEffects()) {
                return null;
            }
            // Do not treat explicitly threadsafe parallel helpers (ParallelSupport) as
            // calling-thread synchronous.
            if (ax.effects().hasExplicitAnnotations()
                    && ax.effects().declared().contains(Effect.THREADSAFE)) {
                return null;
            }
            return ax;
        }

        private boolean isFinalConcreteClass(String internalName) {
            Class<?> cls = BytecodeEffectAnalyzer.loadClass(internalName, loader);
            return cls != null
                    && !cls.isInterface()
                    && !cls.isArray()
                    && !cls.isPrimitive()
                    && Modifier.isFinal(cls.getModifiers());
        }

        private final class SamLattice implements BytecodeDataflowAnalyzer.ValueLattice<SamVal> {
            private final Map<Integer, Long> localBits;
            private final int depth;

            SamLattice(Map<Integer, Long> localBits, int depth) {
                this.localBits = localBits;
                this.depth = depth;
            }

            @Override
            public int sizeOf(SamVal value) {
                return value.size();
            }

            @Override
            public SamVal newParameterValue(boolean isInstanceMethod, int local, ClassDesc type) {
                long bits = localBits.getOrDefault(local, 0L);
                return SamVal.of(bits, JvmDescriptors.slotSize(type));
            }

            @Override
            public SamVal newEmptyValue(int local) {
                return SamVal.NONE;
            }

            @Override
            public SamVal newValue(ClassDesc type) {
                return SamVal.ofDesc(type);
            }

            @Override
            public SamVal newOperation(Instruction insn) {
                return switch (insn.opcode()) {
                    case LCONST_0, LCONST_1, DCONST_0, DCONST_1, LDC2_W -> SamVal.WIDE;
                    case GETSTATIC ->
                            insn instanceof FieldInstruction fi
                                    ? SamVal.ofDesc(fi.typeSymbol())
                                    : SamVal.NONE;
                    default -> SamVal.NONE;
                };
            }

            @Override
            public SamVal copyOperation(Instruction insn, SamVal value) {
                return value;
            }

            @Override
            public SamVal unaryOperation(Instruction insn, SamVal value) {
                if (insn instanceof TypeCheckInstruction tci && tci.opcode() == Opcode.CHECKCAST) {
                    String target = JvmDescriptors.internalNameOf(tci.type().asSymbol());
                    if (target != null && isFinalConcreteClass(target)) {
                        return SamVal.NONE;
                    }
                    return value;
                }
                return switch (insn.opcode()) {
                    case GETFIELD ->
                            insn instanceof FieldInstruction fi
                                    ? SamVal.ofDesc(fi.typeSymbol())
                                    : SamVal.NONE;
                    case I2L, I2D, F2L, F2D, LNEG, DNEG -> SamVal.WIDE;
                    default -> SamVal.NONE;
                };
            }

            @Override
            public SamVal binaryOperation(Instruction insn, SamVal value1, SamVal value2) {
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
                            SamVal.WIDE;
                    default -> SamVal.NONE;
                };
            }

            @Override
            public SamVal ternaryOperation(
                    Instruction insn, SamVal value1, SamVal value2, SamVal value3) {
                return SamVal.NONE;
            }

            @Override
            public SamVal naryOperation(Instruction insn, List<SamVal> values) {
                if (insn instanceof InvokeInstruction ii) {
                    ClassDesc rt = ii.typeSymbol().returnType();
                    if (ConstantDescs.CD_void.equals(rt)) {
                        return SamVal.NONE;
                    }
                    int retSize = JvmDescriptors.slotSize(rt);
                    if (rt.isPrimitive()) {
                        return SamVal.of(0L, retSize);
                    }
                    if (isClosedCall(ii)) {
                        HelperSummary callee =
                                helperSummary(
                                        ii.owner().asInternalName(),
                                        ii.name().stringValue(),
                                        ii.type().stringValue(),
                                        depth + 1);
                        if (callee != HelperSummary.ESCAPES_ALL) {
                            long retBits = 0L;
                            for (int s = 0; s < values.size() && s < MAX_TRACKED_SLOTS; s++) {
                                if ((callee.returnedMask() & (1L << s)) != 0L) {
                                    retBits |= values.get(s).bits();
                                }
                            }
                            return SamVal.of(retBits, retSize);
                        }
                    }
                    return SamVal.of(0L, retSize);
                }
                if (insn instanceof InvokeDynamicInstruction idi) {
                    ClassDesc rt = idi.typeSymbol().returnType();
                    return ConstantDescs.CD_void.equals(rt) ? SamVal.NONE : SamVal.ofDesc(rt);
                }
                return SamVal.NONE;
            }

            @Override
            public SamVal merge(SamVal value1, SamVal value2) {
                long bits = value1.bits() | value2.bits();
                int size = bits != 0L ? 1 : (value1.size() == 2 && value2.size() == 2 ? 2 : 1);
                return SamVal.of(bits, size);
            }
        }
    }
}
