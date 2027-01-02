package org.babblelang.analysis.interop;

import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.classfile.instruction.TypeCheckInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Proves from bytecode when a closed or exact-receiver Java method always returns instances of a
 * single concrete class (or {@code null}) on every normal return path ({@code BIP054-D8}).
 */
public final class JavaExactReturnAnalyzer {
    private static final int MAX_CALL_DEPTH = 6;

    private JavaExactReturnAnalyzer() {}

    /**
     * Returns the exact concrete runtime class returned by every non-null normal return of {@code
     * method}, or {@code null} if unknown or polymorphic.
     */
    public static Class<?> exactReturnClass(
            Method method,
            boolean exactReceiver,
            Class<?> knownReceiverClass,
            Class<?>[] knownArgClasses,
            ClassLoader loader) {
        if (method == null) {
            return null;
        }
        Class<?> declaredRet = method.getReturnType();
        if (declaredRet.isPrimitive() || declaredRet == void.class) {
            return null;
        }
        if (Modifier.isFinal(declaredRet.getModifiers()) && !declaredRet.isArray()) {
            return declaredRet;
        }
        if (!(exactReceiver || JavaFactClassifier.isClosed(method))) {
            return null;
        }
        Class<?> targetOwner =
                knownReceiverClass != null ? knownReceiverClass : method.getDeclaringClass();
        String ownerInternal = JvmDescriptors.internalName(targetOwner);
        String desc = JvmDescriptors.methodDescriptor(method);
        Class<?>[] pts = method.getParameterTypes();
        String[] argExactNames = new String[pts.length];
        for (int i = 0; i < pts.length; i++) {
            if (knownArgClasses != null
                    && i < knownArgClasses.length
                    && knownArgClasses[i] != null) {
                argExactNames[i] = JvmDescriptors.internalName(knownArgClasses[i]);
            } else if (!pts[i].isPrimitive()
                    && !pts[i].isArray()
                    && Modifier.isFinal(pts[i].getModifiers())) {
                argExactNames[i] = JvmDescriptors.internalName(pts[i]);
            }
        }
        String recvExact =
                Modifier.isStatic(method.getModifiers())
                        ? null
                        : (knownReceiverClass != null
                                ? JvmDescriptors.internalName(knownReceiverClass)
                                : (Modifier.isFinal(method.getDeclaringClass().getModifiers())
                                        ? JvmDescriptors.internalName(method.getDeclaringClass())
                                        : null));
        Analyzer analyzer = new Analyzer(loader);
        ExactVal result =
                analyzer.analyze(
                        ownerInternal, method.getName(), desc, recvExact, argExactNames, 0);
        if (result.kind() != Kind.EXACT || result.internalName() == null) {
            return null;
        }
        Class<?> cls = BytecodeEffectAnalyzer.loadClass(result.internalName(), loader);
        if (cls != null
                && !cls.isInterface()
                && !Modifier.isAbstract(cls.getModifiers())
                && declaredRet.isAssignableFrom(cls)) {
            return cls;
        }
        return null;
    }

    private enum Kind {
        TOP,
        NULL,
        EXACT,
        UNKNOWN
    }

    private record ExactVal(Kind kind, String internalName, int size) {
        static final ExactVal TOP = new ExactVal(Kind.TOP, null, 1);
        static final ExactVal NULL = new ExactVal(Kind.NULL, null, 1);
        static final ExactVal UNKNOWN = new ExactVal(Kind.UNKNOWN, null, 1);
        static final ExactVal WIDE = new ExactVal(Kind.UNKNOWN, null, 2);

        static ExactVal exact(String internalName) {
            return new ExactVal(Kind.EXACT, internalName, 1);
        }

        static ExactVal of(ClassDesc desc) {
            return JvmDescriptors.slotSize(desc) == 2 ? WIDE : UNKNOWN;
        }

        static ExactVal join(ExactVal a, ExactVal b) {
            if (a.kind == Kind.TOP) {
                return b;
            }
            if (b.kind == Kind.TOP) {
                return a;
            }
            if (a.kind == Kind.NULL) {
                return b.kind == Kind.UNKNOWN ? UNKNOWN : b;
            }
            if (b.kind == Kind.NULL) {
                return a.kind == Kind.UNKNOWN ? UNKNOWN : a;
            }
            if (a.kind == Kind.EXACT
                    && b.kind == Kind.EXACT
                    && a.internalName.equals(b.internalName)) {
                return a;
            }
            return a.size == 2 && b.size == 2 ? WIDE : UNKNOWN;
        }
    }

    private static final class Analyzer {
        private final ClassLoader loader;
        private final Set<String> active = new HashSet<>();

        Analyzer(ClassLoader loader) {
            this.loader = loader;
        }

        ExactVal analyze(
                String owner,
                String name,
                String desc,
                String recvExact,
                String[] argExacts,
                int depth) {
            if (depth > MAX_CALL_DEPTH) {
                return ExactVal.UNKNOWN;
            }
            String key = owner + "." + name + desc + "|" + recvExact;
            if (!active.add(key)) {
                return ExactVal.UNKNOWN;
            }
            try {
                BytecodeEffectAnalyzer.DeclaredMethod declared =
                        BytecodeEffectAnalyzer.findDeclaredMethod(owner, name, desc, loader);
                if (declared == null || declared.model().code().isEmpty()) {
                    return ExactVal.UNKNOWN;
                }
                MethodModel mm = declared.model();
                CodeModel code = mm.code().get();
                boolean isStatic = (mm.flags().flagsMask() & ClassFile.ACC_STATIC) != 0;
                Map<Integer, ExactVal> initialLocals = new HashMap<>();
                int local = 0;
                if (!isStatic) {
                    if (recvExact != null) {
                        initialLocals.put(local, ExactVal.exact(recvExact));
                    }
                    local++;
                }
                List<ClassDesc> descParams = mm.methodTypeSymbol().parameterList();
                for (int p = 0; p < descParams.size(); p++) {
                    if (argExacts != null && p < argExacts.length && argExacts[p] != null) {
                        initialLocals.put(local, ExactVal.exact(argExacts[p]));
                    } else {
                        String finalName = finalClassInternal(descParams.get(p));
                        if (finalName != null) {
                            initialLocals.put(local, ExactVal.exact(finalName));
                        }
                    }
                    local += JvmDescriptors.slotSize(descParams.get(p));
                }
                ExactLattice lattice = new ExactLattice(initialLocals, depth);
                BytecodeDataflowAnalyzer.AnalyzedCode<ExactVal> analyzed =
                        new BytecodeDataflowAnalyzer<>(lattice).analyze(declared.owner(), mm, code);
                CodeElement[] elements = analyzed.elements();
                var frames = analyzed.frames();
                ExactVal joined = ExactVal.TOP;
                boolean sawReturn = false;
                for (int i = 0; i < elements.length; i++) {
                    var frame = frames[i];
                    if (frame == null
                            || !(elements[i] instanceof ReturnInstruction ri)
                            || ri.opcode() != Opcode.ARETURN) {
                        continue;
                    }
                    sawReturn = true;
                    ExactVal retVal = frame.getStack(frame.getStackSize() - 1);
                    joined = ExactVal.join(joined, retVal);
                    if (joined.kind() == Kind.UNKNOWN) {
                        return ExactVal.UNKNOWN;
                    }
                }
                return sawReturn ? joined : ExactVal.UNKNOWN;
            } catch (BytecodeDataflowAnalyzer.AnalysisException e) {
                return ExactVal.UNKNOWN;
            } finally {
                active.remove(key);
            }
        }

        private String finalClassInternal(ClassDesc desc) {
            if (desc == null || desc.isPrimitive() || desc.isArray()) {
                return null;
            }
            String internal = JvmDescriptors.internalNameOf(desc);
            if (internal == null) {
                return null;
            }
            Class<?> cls = BytecodeEffectAnalyzer.loadClass(internal, loader);
            if (cls != null
                    && !cls.isInterface()
                    && !cls.isArray()
                    && !cls.isPrimitive()
                    && Modifier.isFinal(cls.getModifiers())) {
                return internal;
            }
            return null;
        }

        private boolean isClosedCall(InvokeInstruction ii, String recvExact) {
            return switch (ii.opcode()) {
                case INVOKESTATIC, INVOKESPECIAL -> true;
                case INVOKEVIRTUAL -> {
                    if (recvExact != null) {
                        yield true;
                    }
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
                case INVOKEINTERFACE -> recvExact != null;
                default -> false;
            };
        }

        private final class ExactLattice
                implements BytecodeDataflowAnalyzer.ValueLattice<ExactVal> {
            private final Map<Integer, ExactVal> initialLocals;
            private final int depth;

            ExactLattice(Map<Integer, ExactVal> initialLocals, int depth) {
                this.initialLocals = initialLocals;
                this.depth = depth;
            }

            @Override
            public int sizeOf(ExactVal value) {
                return value.size();
            }

            @Override
            public ExactVal newParameterValue(boolean isInstanceMethod, int local, ClassDesc type) {
                ExactVal init = initialLocals.get(local);
                return init != null ? init : ExactVal.of(type);
            }

            @Override
            public ExactVal newEmptyValue(int local) {
                return ExactVal.UNKNOWN;
            }

            @Override
            public ExactVal newValue(ClassDesc type) {
                String f = finalClassInternal(type);
                return f != null ? ExactVal.exact(f) : ExactVal.of(type);
            }

            @Override
            public ExactVal newOperation(Instruction insn) {
                if (insn instanceof NewObjectInstruction noi) {
                    String internal = JvmDescriptors.internalNameOf(noi.className().asSymbol());
                    return internal != null ? ExactVal.exact(internal) : ExactVal.UNKNOWN;
                }
                return switch (insn.opcode()) {
                    case ACONST_NULL -> ExactVal.NULL;
                    case LDC -> {
                        if (insn
                                instanceof
                                java.lang.classfile.instruction.ConstantInstruction
                                                .LoadConstantInstruction
                                        lci) {
                            Object val = lci.constantValue();
                            if (val instanceof String) {
                                yield ExactVal.exact("java/lang/String");
                            }
                            if (val instanceof ClassDesc) {
                                yield ExactVal.exact("java/lang/Class");
                            }
                        }
                        yield ExactVal.UNKNOWN;
                    }
                    case LCONST_0, LCONST_1, DCONST_0, DCONST_1, LDC2_W -> ExactVal.WIDE;
                    case GETSTATIC -> {
                        if (insn instanceof FieldInstruction fi) {
                            String f = finalClassInternal(fi.typeSymbol());
                            yield f != null ? ExactVal.exact(f) : ExactVal.of(fi.typeSymbol());
                        }
                        yield ExactVal.UNKNOWN;
                    }
                    default -> ExactVal.UNKNOWN;
                };
            }

            @Override
            public ExactVal copyOperation(Instruction insn, ExactVal value) {
                return value;
            }

            @Override
            public ExactVal unaryOperation(Instruction insn, ExactVal value) {
                if (insn instanceof TypeCheckInstruction tci && tci.opcode() == Opcode.CHECKCAST) {
                    String f = finalClassInternal(tci.type().asSymbol());
                    return f != null ? ExactVal.exact(f) : value;
                }
                return switch (insn.opcode()) {
                    case GETFIELD -> {
                        if (insn instanceof FieldInstruction fi) {
                            String f = finalClassInternal(fi.typeSymbol());
                            yield f != null ? ExactVal.exact(f) : ExactVal.of(fi.typeSymbol());
                        }
                        yield ExactVal.UNKNOWN;
                    }
                    case I2L, I2D, F2L, F2D, LNEG, DNEG -> ExactVal.WIDE;
                    default -> ExactVal.UNKNOWN;
                };
            }

            @Override
            public ExactVal binaryOperation(Instruction insn, ExactVal value1, ExactVal value2) {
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
                            ExactVal.WIDE;
                    default -> ExactVal.UNKNOWN;
                };
            }

            @Override
            public ExactVal ternaryOperation(
                    Instruction insn, ExactVal value1, ExactVal value2, ExactVal value3) {
                return ExactVal.UNKNOWN;
            }

            @Override
            public ExactVal naryOperation(Instruction insn, List<ExactVal> values) {
                if (insn instanceof InvokeInstruction ii) {
                    ClassDesc rt = ii.typeSymbol().returnType();
                    if (ConstantDescs.CD_void.equals(rt)) {
                        return ExactVal.UNKNOWN;
                    }
                    if (rt.isPrimitive()) {
                        return ExactVal.of(rt);
                    }
                    String f = finalClassInternal(rt);
                    if (f != null) {
                        return ExactVal.exact(f);
                    }
                    boolean isStatic = ii.opcode() == Opcode.INVOKESTATIC;
                    String recvExact =
                            !isStatic && !values.isEmpty() && values.get(0).kind() == Kind.EXACT
                                    ? values.get(0).internalName()
                                    : null;
                    if (isClosedCall(ii, recvExact)) {
                        int argOffset = isStatic ? 0 : 1;
                        String[] argExacts = new String[Math.max(0, values.size() - argOffset)];
                        for (int k = 0; k < argExacts.length; k++) {
                            ExactVal av = values.get(argOffset + k);
                            if (av.kind() == Kind.EXACT) {
                                argExacts[k] = av.internalName();
                            }
                        }
                        String targetOwner =
                                recvExact != null ? recvExact : ii.owner().asInternalName();
                        return analyze(
                                targetOwner,
                                ii.name().stringValue(),
                                ii.type().stringValue(),
                                recvExact,
                                argExacts,
                                depth + 1);
                    }
                    return ExactVal.UNKNOWN;
                }
                if (insn instanceof InvokeDynamicInstruction idi) {
                    ClassDesc rt = idi.typeSymbol().returnType();
                    if (ConstantDescs.CD_void.equals(rt)) {
                        return ExactVal.UNKNOWN;
                    }
                    String f = finalClassInternal(rt);
                    return f != null ? ExactVal.exact(f) : ExactVal.of(rt);
                }
                return ExactVal.UNKNOWN;
            }

            @Override
            public ExactVal merge(ExactVal value1, ExactVal value2) {
                return ExactVal.join(value1, value2);
            }
        }
    }
}
