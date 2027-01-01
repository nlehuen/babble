package org.babblelang.analysis.interop;

import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeElement;
import java.lang.classfile.Instruction;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.classfile.instruction.ArrayLoadInstruction;
import java.lang.classfile.instruction.ArrayStoreInstruction;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.ConvertInstruction;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.OperatorInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.classfile.instruction.ThrowInstruction;
import java.lang.classfile.instruction.TypeCheckInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.DynamicConstantDesc;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Proves from bytecode that a Java method runs a callback only during the call ({@code BIP054-D9}).
 *
 * <p>The proof follows the callback through the method's own body and through every closed callee
 * that receives it. It fails as soon as the callback may outlive the call or reach another thread:
 * it is stored in a field or an array, returned, captured by a lambda, or passed to a native method
 * or to one that a subclass may override. Calling the callback, testing it and passing it to {@code
 * Objects.requireNonNull} keep the proof. The answer is about the body as written, so the caller
 * must know that this body runs ({@code BIP054-D8}).
 */
public final class CallbackLifetimes {
    private static final int MAX_METHODS = 64;
    private static final int RECEIVER = -1;

    private static final Map<Executable, Map<Integer, Boolean>> CACHE =
            Collections.synchronizedMap(new WeakHashMap<>());

    /** A parameter of a method that may hold the callback. The receiver is {@link #RECEIVER}. */
    private record Slot(String owner, String name, String descriptor, int index) {}

    /** An abstract value: whether it may be the callback, and its size on the stack. */
    private record Value(boolean callback, int size) {
        static final Value CALLBACK = new Value(true, 1);
        static final Value OTHER = new Value(false, 1);
        static final Value WIDE = new Value(false, 2);

        static Value of(TypeKind kind) {
            return kind.slotSize() == 2 ? WIDE : OTHER;
        }
    }

    private final ClassLoader loader;

    /** Whether calling an interface method on the value is harmless, as it runs the callback. */
    private final boolean callable;

    private final Deque<Slot> work = new ArrayDeque<>();
    private final Set<Slot> seen = new HashSet<>();

    private CallbackLifetimes(ClassLoader loader, boolean callable) {
        this.loader = loader;
        this.callable = callable;
    }

    /** Whether {@code exec} provably runs the callback in parameter {@code index} only inside. */
    public static boolean runsOnlyDuringCall(Executable exec, int index) {
        return CACHE.computeIfAbsent(exec, e -> new ConcurrentHashMap<>())
                .computeIfAbsent(index, i -> prove(exec, i));
    }

    /** Whether {@code constructor} provably lets nobody else see {@code this} before it ends. */
    static boolean keepsThisInside(Constructor<?> constructor) {
        return prove(constructor, RECEIVER);
    }

    private static boolean prove(Executable exec, int index) {
        String owner = JvmDescriptors.internalName(exec.getDeclaringClass());
        Slot root =
                exec instanceof Constructor<?> c
                        ? new Slot(owner, "<init>", JvmDescriptors.constructorDescriptor(c), index)
                        : new Slot(
                                owner,
                                exec.getName(),
                                JvmDescriptors.methodDescriptor((Method) exec),
                                index);
        var proof =
                new CallbackLifetimes(exec.getDeclaringClass().getClassLoader(), index != RECEIVER);
        proof.seen.add(root);
        proof.work.add(root);
        while (!proof.work.isEmpty()) {
            Slot slot = proof.work.poll();
            if (proof.seen.size() > MAX_METHODS || proof.mayOutlive(slot, slot == root)) {
                return false;
            }
        }
        return true;
    }

    /** Whether the body of {@code slot}'s method may let go of the callback in that slot. */
    private boolean mayOutlive(Slot slot, boolean root) {
        BytecodeEffectAnalyzer.DeclaredMethod method =
                BytecodeEffectAnalyzer.findDeclaredMethod(
                        slot.owner(), slot.name(), slot.descriptor(), loader);
        if (method == null || method.model().code().isEmpty()) {
            return true;
        }
        boolean isStatic = (method.model().flags().flagsMask() & ClassFile.ACC_STATIC) != 0;
        int local = isStatic ? 0 : 1;
        List<ClassDesc> params = method.model().methodTypeSymbol().parameterList();
        for (int i = 0; i < slot.index(); i++) {
            local += JvmDescriptors.slotSize(params.get(i));
        }
        BytecodeDataflowAnalyzer.AnalyzedCode<Value> analyzed;
        try {
            analyzed =
                    new BytecodeDataflowAnalyzer<>(new Flow(slot.index() == RECEIVER ? 0 : local))
                            .analyze(method.owner(), method.model(), method.model().code().get());
        } catch (BytecodeDataflowAnalyzer.AnalysisException e) {
            return true;
        }
        CodeElement[] elements = analyzed.elements();
        for (int i = 0; i < elements.length; i++) {
            var frame = analyzed.frames()[i];
            if (frame != null
                    && elements[i] instanceof Instruction insn
                    && letsGo(insn, frame, root)) {
                return true;
            }
        }
        return false;
    }

    private boolean letsGo(
            Instruction insn, BytecodeDataflowAnalyzer.Frame<Value> frame, boolean root) {
        int top = frame.getStackSize() - 1;
        return switch (insn) {
            case FieldInstruction fi
                    when fi.opcode() == Opcode.PUTFIELD || fi.opcode() == Opcode.PUTSTATIC ->
                    frame.getStack(top).callback();
            case ArrayStoreInstruction _ -> frame.getStack(top).callback();
            case ThrowInstruction _ -> frame.getStack(top).callback();
            // A callee's result is followed in its caller instead.
            case ReturnInstruction ri when ri.opcode() == Opcode.ARETURN ->
                    root && frame.getStack(top).callback();
            case InvokeDynamicInstruction indy ->
                    holdsCallback(frame, indy.typeSymbol().parameterCount());
            case InvokeInstruction ii -> passedOn(ii, frame);
            default -> false;
        };
    }

    private static boolean holdsCallback(
            BytecodeDataflowAnalyzer.Frame<Value> frame, int operands) {
        for (int i = 0; i < operands; i++) {
            if (frame.getStack(frame.getStackSize() - 1 - i).callback()) {
                return true;
            }
        }
        return false;
    }

    /** Whether {@code ii} passes the callback to code that is not followed. */
    private boolean passedOn(InvokeInstruction ii, BytecodeDataflowAnalyzer.Frame<Value> frame) {
        int count = ii.typeSymbol().parameterCount();
        boolean hasReceiver = ii.opcode() != Opcode.INVOKESTATIC;
        if (!holdsCallback(frame, count + (hasReceiver ? 1 : 0))) {
            return false;
        }
        int first = frame.getStackSize() - count;
        if (hasReceiver && frame.getStack(first - 1).callback() && !isClosed(ii)) {
            return !callable || !callsAbstract(ii) || holdsCallback(frame, count);
        }
        if (!isClosed(ii)) {
            return true;
        }
        if (isGetClass(ii)) {
            return false;
        }
        for (int i = hasReceiver ? RECEIVER : 0; i < count; i++) {
            if (frame.getStack(first + i).callback()) {
                Slot next =
                        new Slot(
                                ii.owner().asInternalName(),
                                ii.name().stringValue(),
                                ii.type().stringValue(),
                                i);
                if (seen.add(next)) {
                    work.add(next);
                }
            }
        }
        return false;
    }

    private static boolean isGetClass(InvokeInstruction ii) {
        return "getClass".equals(ii.name().stringValue())
                && "()Ljava/lang/Class;".equals(ii.type().stringValue());
    }

    /** Whether {@code ii} calls the abstract method of an interface, which runs the callback. */
    private boolean callsAbstract(InvokeInstruction ii) {
        if (ii.opcode() != Opcode.INVOKEINTERFACE) {
            return false;
        }
        Method m = target(ii);
        return m != null && Modifier.isAbstract(m.getModifiers());
    }

    private Method target(InvokeInstruction ii) {
        Class<?> cls = BytecodeEffectAnalyzer.loadClass(ii.owner().asInternalName(), loader);
        return cls == null
                ? null
                : BytecodeEffectAnalyzer.findReflectedMethod(
                        cls, ii.name().stringValue(), ii.type().stringValue());
    }

    private boolean isClosed(InvokeInstruction ii) {
        return switch (ii.opcode()) {
            case INVOKESTATIC, INVOKESPECIAL -> true;
            case INVOKEVIRTUAL -> {
                Method m = target(ii);
                yield m != null
                        && (JavaFactClassifier.isClosed(m)
                                || Modifier.isFinal(
                                        BytecodeEffectAnalyzer.loadClass(
                                                        ii.owner().asInternalName(), loader)
                                                .getModifiers()));
            }
            default -> false;
        };
    }

    /** Follows the callback from one local variable through the values of a method body. */
    private record Flow(int local) implements BytecodeDataflowAnalyzer.ValueLattice<Value> {
        @Override
        public int sizeOf(Value value) {
            return value.size();
        }

        @Override
        public Value newParameterValue(boolean isInstanceMethod, int slot, ClassDesc type) {
            return slot == local ? Value.CALLBACK : newValue(type);
        }

        @Override
        public Value newEmptyValue(int slot) {
            return Value.OTHER;
        }

        @Override
        public Value newValue(ClassDesc type) {
            return type != null && JvmDescriptors.slotSize(type) == 2 ? Value.WIDE : Value.OTHER;
        }

        @Override
        public Value newOperation(Instruction insn) {
            return switch (insn) {
                case ConstantInstruction ci
                        when ci.constantValue() instanceof DynamicConstantDesc<?> dcd ->
                        newValue(dcd.constantType());
                case ConstantInstruction ci -> Value.of(ci.typeKind());
                case FieldInstruction fi -> newValue(fi.typeSymbol());
                default -> Value.OTHER;
            };
        }

        @Override
        public Value copyOperation(Instruction insn, Value value) {
            return value;
        }

        @Override
        public Value unaryOperation(Instruction insn, Value value) {
            return switch (insn) {
                case TypeCheckInstruction tci when tci.opcode() == Opcode.CHECKCAST ->
                        neverBabble(tci.type().asSymbol()) ? Value.OTHER : value;
                case FieldInstruction fi when fi.opcode() == Opcode.GETFIELD ->
                        newValue(fi.typeSymbol());
                case OperatorInstruction oi -> Value.of(oi.typeKind());
                case ConvertInstruction ci -> Value.of(ci.toType());
                default -> Value.OTHER;
            };
        }

        /** Whether no function or object of Babble is a {@code type}: a final class of the JDK. */
        private boolean neverBabble(ClassDesc type) {
            if (type.isArray() || !type.packageName().startsWith("java.")) {
                return false;
            }
            Class<?> cls =
                    BytecodeEffectAnalyzer.loadClass(JvmDescriptors.internalNameOf(type), null);
            return cls != null && Modifier.isFinal(cls.getModifiers());
        }

        @Override
        public Value binaryOperation(Instruction insn, Value value1, Value value2) {
            return switch (insn) {
                case ArrayLoadInstruction ali -> Value.of(ali.typeKind());
                case OperatorInstruction oi ->
                        switch (oi.opcode()) {
                            case LCMP, FCMPL, FCMPG, DCMPL, DCMPG -> Value.OTHER;
                            default -> Value.of(oi.typeKind());
                        };
                default -> Value.OTHER;
            };
        }

        @Override
        public Value ternaryOperation(Instruction insn, Value v1, Value v2, Value v3) {
            return Value.OTHER;
        }

        @Override
        public Value naryOperation(Instruction insn, List<Value> values) {
            ClassDesc type =
                    switch (insn) {
                        case InvokeInstruction ii -> ii.typeSymbol().returnType();
                        case InvokeDynamicInstruction indy -> indy.typeSymbol().returnType();
                        default -> ConstantDescs.CD_Object;
                    };
            if (ConstantDescs.CD_void.equals(type)) {
                return null;
            }
            if (type.isPrimitive()
                    || neverBabble(type)
                    || !(insn instanceof InvokeInstruction ii)) {
                return newValue(type);
            }
            // Any callee may return an argument. Calling the callback does not return it.
            int receiver = ii.opcode() == Opcode.INVOKEINTERFACE ? 1 : 0;
            return values.subList(receiver, values.size()).contains(Value.CALLBACK)
                    ? Value.CALLBACK
                    : Value.OTHER;
        }

        @Override
        public Value merge(Value v1, Value v2) {
            if (v1.equals(v2)) {
                return v1;
            }
            return v1.callback() || v2.callback()
                    ? Value.CALLBACK
                    : v1.size() == 2 && v2.size() == 2 ? Value.WIDE : Value.OTHER;
        }
    }
}
