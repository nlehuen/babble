package org.babblelang.analysis.interop;

import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.classfile.instruction.ArrayLoadInstruction;
import java.lang.classfile.instruction.ArrayStoreInstruction;
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.ConvertInstruction;
import java.lang.classfile.instruction.DiscontinuedInstruction;
import java.lang.classfile.instruction.ExceptionCatch;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LookupSwitchInstruction;
import java.lang.classfile.instruction.OperatorInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.classfile.instruction.SwitchCase;
import java.lang.classfile.instruction.TableSwitchInstruction;
import java.lang.classfile.instruction.ThrowInstruction;
import java.lang.classfile.instruction.TypeCheckInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.DynamicConstantDesc;
import java.lang.invoke.MethodType;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.babblelang.analysis.model.JavaCallProfile;
import org.babblelang.analysis.model.Nullness;

/**
 * Finds the axioms that the bytecode disproves ({@code BIP054-D5}).
 *
 * <p>{@link BytecodeEffectAnalyzer} over-approximates: what it reports may happen. This analysis
 * under-approximates: it only reports what happens on every path that returns normally, such as a
 * write to a receiver field in a method declared not to mutate it. An effect on some paths only
 * ({@code String.hashCode} filling its cache), an unknown callee, or code it cannot follow
 * disproves nothing.
 */
public final class AxiomDisproof {
    private static final int MAX_CALL_DEPTH = 8;

    /** Slot of the receiver in {@link Certain}'s maps; a parameter's slot is its index. */
    private static final int RECEIVER = -1;

    private final AxiomRegistry axioms;
    private final ClassLoader loader;
    private final Map<String, Certain> summaries = new HashMap<>();

    private AxiomDisproof(AxiomRegistry axioms, ClassLoader loader) {
        this.axioms = axioms;
        this.loader = loader;
    }

    /**
     * What a method certainly does whenever it returns normally; every text names the instruction.
     *
     * @param alwaysThrows why the method can only end by throwing, or null
     * @param staticWrite a write to a static field, or null
     * @param writes the writes to an object passed in, by its slot
     * @param kept the stores of an object passed in into a longer-lived one, by its slot
     * @param returned the one value every return gives back, or {@link Value#OTHER}
     */
    private record Certain(
            String alwaysThrows,
            String staticWrite,
            Map<Integer, String> writes,
            Map<Integer, String> kept,
            Value returned) {
        static final Certain NOTHING = new Certain(null, null, Map.of(), Map.of(), Value.OTHER);
    }

    /** The identity of a value, when every path gives it the same one. */
    private record Value(
            Kind kind, int slot, int size, List<Integer> capturedSlots, String capturedAt) {
        enum Kind {
            PASSED,
            NULL,
            CAPTURES,
            OTHER
        }

        static final Value OTHER = new Value(Kind.OTHER, 0, 1, List.of(), null);
        static final Value WIDE = new Value(Kind.OTHER, 0, 2, List.of(), null);
        static final Value NULL = new Value(Kind.NULL, 0, 1, List.of(), null);

        static Value passed(int slot) {
            return new Value(Kind.PASSED, slot, 1, List.of(), null);
        }

        static Value captures(List<Integer> slots, String at) {
            return new Value(Kind.CAPTURES, 0, 1, slots, at);
        }

        static Value of(ClassDesc type) {
            return JvmDescriptors.slotSize(type) == 2 ? WIDE : OTHER;
        }
    }

    /**
     * Every fact of {@code axiom} that the bytecode of its class disproves, one message each, or an
     * empty list ({@code BIP054-D5}).
     */
    public static List<String> checkClass(
            AxiomData.ClassAxiom axiom, AxiomRegistry axioms, ClassLoader loader) {
        if (axiom == null || !axiom.immutable()) {
            return List.of();
        }
        Class<?> owner = axiom.targetClass();
        if (owner == null || owner.isInterface()) {
            return List.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (java.lang.reflect.Field f : owner.getFields()) {
            int mods = f.getModifiers();
            if (!Modifier.isStatic(mods) && !Modifier.isFinal(mods)) {
                out.add(
                        "axiom "
                                + owner.getName()
                                + " is disproved by the bytecode: declared immutable, but field "
                                + f.getName()
                                + " is not final");
            }
        }
        boolean instantiable =
                !Modifier.isAbstract(owner.getModifiers()) && owner.getConstructors().length > 0;
        if (instantiable) {
            AxiomDisproof disproof = new AxiomDisproof(axioms, loader);
            for (Method m : owner.getMethods()) {
                if (m.isBridge() || Modifier.isStatic(m.getModifiers())) {
                    continue;
                }
                Certain certain =
                        disproof.summaryOf(
                                JvmDescriptors.internalName(m.getDeclaringClass()),
                                m.getName(),
                                JvmDescriptors.methodDescriptor(m),
                                0);
                String at = certain.writes().get(RECEIVER);
                if (at != null) {
                    out.add(
                            "axiom "
                                    + owner.getName()
                                    + " is disproved by the bytecode: declared immutable, but "
                                    + m.getName()
                                    + " always runs "
                                    + at);
                }
            }
        }
        return List.copyOf(out);
    }

    /**
     * Every fact of {@code axiom} that the bytecode of a public method of its class disproves, one
     * message each, or an empty list. Only bodies the class itself declares or inherits are read,
     * and an overridable one only if some receiver can have exactly that class: {@code
     * InetAddress.getHostAddress} returns null, but no program can create a plain {@code
     * InetAddress}. {@code axioms} says which classes are immutable, and so harmless to keep.
     */
    public static List<String> check(
            AxiomData.MemberAxiom axiom, AxiomRegistry axioms, ClassLoader loader) {
        Set<String> out = new LinkedHashSet<>();
        AxiomDisproof disproof = new AxiomDisproof(axioms, loader);
        Class<?> owner = axiom.ownerClass();
        for (Constructor<?> c : owner.getConstructors()) {
            if (axiom.matches(c)) {
                disproof.check(axiom, c, out);
            }
        }
        boolean instantiable =
                !Modifier.isAbstract(owner.getModifiers()) && owner.getConstructors().length > 0;
        for (Method m : owner.getMethods()) {
            if (!m.isBridge()
                    && axiom.matches(m)
                    && (instantiable || JavaFactClassifier.isClosed(m))) {
                disproof.check(axiom, m, out);
            }
        }
        return List.copyOf(out);
    }

    private void check(AxiomData.MemberAxiom axiom, Executable exec, Set<String> out) {
        boolean isCtor = exec instanceof Constructor<?>;
        Certain certain =
                summaryOf(
                        JvmDescriptors.internalName(exec.getDeclaringClass()),
                        isCtor ? "<init>" : exec.getName(),
                        isCtor
                                ? JvmDescriptors.constructorDescriptor((Constructor<?>) exec)
                                : JvmDescriptors.methodDescriptor((Method) exec),
                        0);
        String label =
                "axiom "
                        + axiom.ownerClass().getName()
                        + "."
                        + (isCtor ? "new" : exec.getName())
                        + " is disproved by the bytecode: declared ";
        if (axiom.returnNullness() == Nullness.NON_NULL
                && certain.returned().kind() == Value.Kind.NULL) {
            out.add(label + "non-null, but every path returns null");
        }
        if (axiom.inferredEffects()) {
            return;
        }
        if (axiom.effects().isNothrow() && certain.alwaysThrows() != null) {
            out.add(label + "nothrow, but it always throws (" + certain.alwaysThrows() + ")");
        }
        for (int slot : axiom.callingParams()) {
            String at = certain.kept().get(slot);
            if (at != null) {
                out.add(label + "calling " + name(slot) + ", but it always runs " + at);
            } else if (certain.returned().kind() == Value.Kind.PASSED
                    && certain.returned().slot() == slot) {
                out.add(label + "calling " + name(slot) + ", but every path returns " + name(slot));
            }
        }
        if (!axiom.effects().isHermetic()) {
            return;
        }
        if (certain.staticWrite() != null) {
            out.add(label + "without io, but it always runs " + certain.staticWrite());
        }
        JavaCallProfile profile = axiom.toProfile(exec);
        certain.writes()
                .forEach((slot, at) -> {
                    if (slot == RECEIVER ? !profile.mutReceiver() : !profile.mutParams()[slot]) {
                        out.add(label + "without mut " + name(slot) + ", but it always runs " + at);
                    }
                });
        certain.kept()
                .forEach((slot, at) -> {
                    boolean borrowed =
                            slot == RECEIVER
                                    ? profile.borrowReceiver()
                                    : profile.borrowParams()[slot]
                                            && !isImmutable(exec.getParameterTypes()[slot]);
                    if (borrowed) {
                        out.add(
                                label
                                        + "without shared "
                                        + name(slot)
                                        + ", but it always runs "
                                        + at);
                    }
                });
        if (profile.fresh() && certain.returned().kind() == Value.Kind.PASSED) {
            out.add(label + "fresh, but every path returns " + name(certain.returned().slot()));
        }
    }

    /** Keeping a reference to an immutable object is harmless, and axioms do not mention it. */
    private boolean isImmutable(Class<?> type) {
        return type == String.class
                || MethodType.methodType(type).unwrap().returnType().isPrimitive()
                || axioms.isDeeplyImmutable(type)
                || JavaImmutabilityAnalyzer.isVerifiedImmutable(type, loader);
    }

    private static String name(int slot) {
        return slot == RECEIVER ? "receiver" : "parameter " + (slot + 1);
    }

    // ================================================================ Method summaries

    private Certain summaryOf(String owner, String name, String descriptor, int depth) {
        String key = owner + "." + name + descriptor;
        Certain known = summaries.get(key);
        if (known != null) {
            return known;
        }
        if (depth > MAX_CALL_DEPTH) {
            return Certain.NOTHING;
        }
        summaries.put(key, Certain.NOTHING); // a recursive call proves nothing
        Certain found = Certain.NOTHING;
        BytecodeEffectAnalyzer.DeclaredMethod method =
                BytecodeEffectAnalyzer.findDeclaredMethod(owner, name, descriptor, loader);
        if (method != null && method.model().code().isPresent()) {
            try {
                found = analyze(method.owner(), method.model(), method.model().code().get(), depth);
            } catch (BytecodeDataflowAnalyzer.AnalysisException e) {
                found = Certain.NOTHING;
            }
        }
        summaries.put(key, found);
        return found;
    }

    /**
     * What the call {@code ii} certainly does, or nothing if a subclass may override its target.
     */
    private Certain calleeOf(InvokeInstruction ii, int depth) {
        String owner = ii.owner().asInternalName();
        String name = ii.name().stringValue();
        String descriptor = ii.type().stringValue();
        boolean closed =
                switch (ii.opcode()) {
                    case INVOKESTATIC, INVOKESPECIAL -> true;
                    case INVOKEVIRTUAL -> {
                        Class<?> cls = BytecodeEffectAnalyzer.loadClass(owner, loader);
                        Method m =
                                cls == null
                                        ? null
                                        : BytecodeEffectAnalyzer.findReflectedMethod(
                                                cls, name, descriptor);
                        yield m != null
                                && (Modifier.isFinal(cls.getModifiers())
                                        || Modifier.isFinal(m.getModifiers())
                                        || Modifier.isPrivate(m.getModifiers()));
                    }
                    default -> false;
                };
        return closed ? summaryOf(owner, name, descriptor, depth + 1) : Certain.NOTHING;
    }

    private Certain analyze(String owner, MethodModel method, CodeModel code, int depth)
            throws BytecodeDataflowAnalyzer.AnalysisException {
        boolean isCtor = "<init>".equals(method.methodName().stringValue());
        boolean isStatic = (method.flags().flagsMask() & ClassFile.ACC_STATIC) != 0;
        var analyzed =
                new BytecodeDataflowAnalyzer<>(
                                new IdentityLattice(
                                        method.methodTypeSymbol().parameterList(), depth))
                        .analyze(owner, method, code);
        CodeElement[] elements = analyzed.elements();
        Flow flow = Flow.of(elements, analyzed.labelIndex(), code);
        if (flow == null) {
            return Certain.NOTHING;
        }
        Map<Integer, Certain> callees = new HashMap<>();
        for (int i = 0; i < elements.length; i++) {
            if (elements[i] instanceof InvokeInstruction ii) {
                Certain callee = calleeOf(ii, depth);
                callees.put(i, callee);
                if (callee.alwaysThrows() != null) {
                    flow.next[i] = new int[0];
                }
            }
        }
        boolean[] reachable = flow.reachableWithout(-1);
        if (!flow.returns(reachable)) {
            return new Certain(
                    flow.isAcyclic(reachable) ? firstThrow(elements, reachable, callees) : null,
                    null,
                    Map.of(),
                    Map.of(),
                    Value.OTHER);
        }

        String staticWrite = null;
        Map<Integer, String> writes = new TreeMap<>();
        Map<Integer, String> kept = new TreeMap<>();
        Value returned = null;
        for (int i = 0; i < elements.length; i++) {
            var frame = analyzed.frames()[i];
            if (!reachable[i] || frame == null || !(elements[i] instanceof Instruction insn)) {
                continue;
            }
            int top = frame.getStackSize();
            if (insn instanceof ReturnInstruction ri) {
                Value v = ri.opcode() == Opcode.ARETURN ? frame.getStack(top - 1) : Value.OTHER;
                returned = returned == null || returned.equals(v) ? v : Value.OTHER;
                continue;
            }
            boolean effectful =
                    insn instanceof FieldInstruction
                            || insn instanceof ArrayStoreInstruction
                            || insn instanceof InvokeInstruction;
            if (!effectful || flow.returns(flow.reachableWithout(i))) {
                continue;
            }
            switch (insn) {
                case FieldInstruction fi when fi.opcode() == Opcode.PUTSTATIC -> {
                    String at = describe(fi);
                    staticWrite = staticWrite == null ? at : staticWrite;
                    keep(frame.getStack(top - 1), at, kept);
                }
                case FieldInstruction fi when fi.opcode() == Opcode.PUTFIELD -> {
                    String at = describe(fi);
                    Value target = frame.getStack(top - 2);
                    Value stored = frame.getStack(top - 1);
                    boolean ownField =
                            target.kind() == Value.Kind.PASSED && target.slot() == RECEIVER;
                    if (target.kind() == Value.Kind.PASSED && !(isCtor && ownField)) {
                        writes.putIfAbsent(target.slot(), at);
                        if (!stored.equals(target)) {
                            keep(stored, at, kept);
                        }
                    }
                }
                case ArrayStoreInstruction asi -> {
                    Value target = frame.getStack(top - 3);
                    if (target.kind() == Value.Kind.PASSED) {
                        String at = asi.opcode().name().toLowerCase(Locale.ROOT);
                        writes.putIfAbsent(target.slot(), at);
                        keep(frame.getStack(top - 1), at, kept);
                    }
                }
                case InvokeInstruction ii -> {
                    Certain callee = callees.get(i);
                    int params = ii.typeSymbol().parameterCount();
                    String via =
                            " in "
                                    + ii.owner().asInternalName().replace('/', '.')
                                    + "."
                                    + ii.name().stringValue();
                    if (staticWrite == null && callee.staticWrite() != null) {
                        staticWrite = viaCall(callee.staticWrite(), via);
                    }
                    callee.writes()
                            .forEach((slot, at) -> {
                                Value arg = frame.getStack(top - params + slot);
                                if (arg.kind() == Value.Kind.PASSED
                                        && !(isCtor && arg.slot() == RECEIVER)) {
                                    writes.putIfAbsent(arg.slot(), viaCall(at, via));
                                }
                            });
                    callee.kept()
                            .forEach((slot, at) ->
                                    keep(
                                            frame.getStack(top - params + slot),
                                            viaCall(at, via),
                                            kept));
                }
                default -> {}
            }
        }
        if (isStatic) {
            writes.remove(RECEIVER);
        }
        if (returned != null && returned.kind() == Value.Kind.CAPTURES) {
            for (int s : returned.capturedSlots()) {
                kept.putIfAbsent(s, returned.capturedAt());
            }
        }
        return new Certain(
                null, staticWrite, writes, kept, returned == null ? Value.OTHER : returned);
    }

    private static void keep(Value stored, String at, Map<Integer, String> kept) {
        if (stored.kind() == Value.Kind.PASSED) {
            kept.putIfAbsent(stored.slot(), at);
        } else if (stored.kind() == Value.Kind.CAPTURES) {
            for (int s : stored.capturedSlots()) {
                kept.putIfAbsent(s, at);
            }
        }
    }

    /** Names the innermost method holding the instruction, not each call on the way to it. */
    private static String viaCall(String at, String via) {
        return at.contains(" in ") ? at : at + via;
    }

    private static String describe(FieldInstruction fi) {
        return fi.opcode().name().toLowerCase(Locale.ROOT)
                + " "
                + fi.owner().asInternalName().replace('/', '.')
                + "."
                + fi.name().stringValue();
    }

    private static String firstThrow(
            CodeElement[] elements, boolean[] reachable, Map<Integer, Certain> callees) {
        for (int i = 0; i < elements.length; i++) {
            if (!reachable[i]) {
                continue;
            }
            if (elements[i] instanceof ThrowInstruction) {
                return "athrow";
            }
            if (elements[i] instanceof InvokeInstruction ii
                    && callees.get(i).alwaysThrows() != null) {
                return viaCall(
                        callees.get(i).alwaysThrows(),
                        " in "
                                + ii.owner().asInternalName().replace('/', '.')
                                + "."
                                + ii.name().stringValue());
            }
        }
        return null;
    }

    // ================================================================ Control flow

    /** Successors of each code element: {@code next} when it completes, {@code onThrow} if not. */
    private static final class Flow {
        final int[][] next;
        final int[][] onThrow;
        private final boolean[] isReturn;

        private Flow(int n) {
            next = new int[n][];
            onThrow = new int[n][];
            isReturn = new boolean[n];
        }

        /** The control flow of {@code code}, or null if it uses {@code jsr}/{@code ret}. */
        static Flow of(CodeElement[] elements, Map<Label, Integer> labels, CodeModel code) {
            int n = elements.length;
            Flow flow = new Flow(n);
            List<ExceptionCatch> catches = code.exceptionHandlers();
            for (ExceptionCatch ec : catches) {
                if (!labels.keySet()
                        .containsAll(List.of(ec.tryStart(), ec.tryEnd(), ec.handler()))) {
                    return null;
                }
            }
            for (int i = 0; i < n; i++) {
                flow.next[i] =
                        switch (elements[i]) {
                            case BranchInstruction bi
                                    when bi.opcode() == Opcode.GOTO
                                            || bi.opcode() == Opcode.GOTO_W ->
                                    new int[] {labels.get(bi.target())};
                            case BranchInstruction bi -> new int[] {labels.get(bi.target()), i + 1};
                            case TableSwitchInstruction ts ->
                                    targets(ts.defaultTarget(), ts.cases(), labels);
                            case LookupSwitchInstruction ls ->
                                    targets(ls.defaultTarget(), ls.cases(), labels);
                            case ReturnInstruction _, ThrowInstruction _ -> new int[0];
                            case DiscontinuedInstruction _ -> null;
                            default -> i + 1 < n ? new int[] {i + 1} : new int[0];
                        };
                if (flow.next[i] == null) {
                    return null;
                }
                flow.isReturn[i] = elements[i] instanceof ReturnInstruction;
                List<Integer> handlers = new ArrayList<>();
                if (elements[i] instanceof Instruction) {
                    for (ExceptionCatch ec : catches) {
                        if (i >= labels.get(ec.tryStart()) && i < labels.get(ec.tryEnd())) {
                            handlers.add(labels.get(ec.handler()));
                        }
                    }
                }
                flow.onThrow[i] = handlers.stream().mapToInt(Integer::intValue).toArray();
            }
            return flow;
        }

        private static int[] targets(
                Label defaultTarget, List<SwitchCase> cases, Map<Label, Integer> labels) {
            int[] out = new int[cases.size() + 1];
            out[0] = labels.get(defaultTarget);
            for (int i = 0; i < cases.size(); i++) {
                out[i + 1] = labels.get(cases.get(i).target());
            }
            return out;
        }

        /** The elements reached when element {@code cut} never completes ({@code -1}: no cut). */
        boolean[] reachableWithout(int cut) {
            boolean[] seen = new boolean[next.length];
            if (next.length == 0) {
                return seen;
            }
            Deque<Integer> work = new ArrayDeque<>();
            seen[0] = true;
            work.add(0);
            while (!work.isEmpty()) {
                int i = work.poll();
                if (i != cut) {
                    visit(next[i], seen, work);
                }
                visit(onThrow[i], seen, work);
            }
            return seen;
        }

        private static void visit(int[] targets, boolean[] seen, Deque<Integer> work) {
            for (int t : targets) {
                if (!seen[t]) {
                    seen[t] = true;
                    work.add(t);
                }
            }
        }

        boolean returns(boolean[] reachable) {
            for (int i = 0; i < reachable.length; i++) {
                if (reachable[i] && isReturn[i]) {
                    return true;
                }
            }
            return false;
        }

        /** Whether no path within {@code reachable} repeats, so that each of them ends. */
        boolean isAcyclic(boolean[] reachable) {
            int[] incoming = new int[next.length];
            int left = 0;
            for (int i = 0; i < next.length; i++) {
                if (reachable[i]) {
                    left++;
                    for (int t : next[i]) incoming[t]++;
                    for (int t : onThrow[i]) incoming[t]++;
                }
            }
            Deque<Integer> ready = new ArrayDeque<>();
            for (int i = 0; i < next.length; i++) {
                if (reachable[i] && incoming[i] == 0) {
                    ready.add(i);
                }
            }
            while (!ready.isEmpty()) {
                int i = ready.poll();
                left--;
                for (int[] targets : new int[][] {next[i], onThrow[i]}) {
                    for (int t : targets) {
                        if (--incoming[t] == 0) {
                            ready.add(t);
                        }
                    }
                }
            }
            return left == 0;
        }
    }

    // ================================================================ Value identity

    private final class IdentityLattice implements BytecodeDataflowAnalyzer.ValueLattice<Value> {
        private final List<ClassDesc> params;
        private final int depth;

        IdentityLattice(List<ClassDesc> params, int depth) {
            this.params = params;
            this.depth = depth;
        }

        @Override
        public int sizeOf(Value value) {
            return value.size();
        }

        @Override
        public Value newParameterValue(boolean isInstanceMethod, int local, ClassDesc type) {
            if (isInstanceMethod && local == 0) {
                return Value.passed(RECEIVER);
            }
            if (type.isPrimitive()) {
                return Value.of(type);
            }
            int slot = isInstanceMethod ? 1 : 0;
            for (int i = 0; i < params.size(); i++) {
                if (slot == local) {
                    return Value.passed(i);
                }
                slot += JvmDescriptors.slotSize(params.get(i));
            }
            return Value.OTHER;
        }

        @Override
        public Value newEmptyValue(int local) {
            return Value.OTHER;
        }

        @Override
        public Value newValue(ClassDesc type) {
            if (ConstantDescs.CD_void.equals(type)) {
                return null;
            }
            return type == null ? Value.OTHER : Value.of(type);
        }

        @Override
        public Value newOperation(Instruction insn) {
            if (insn instanceof ConstantInstruction ci) {
                if (ci.opcode() == Opcode.ACONST_NULL) {
                    return Value.NULL;
                }
                boolean wide =
                        ci.typeKind() == TypeKind.LONG
                                || ci.typeKind() == TypeKind.DOUBLE
                                || (ci.constantValue() instanceof DynamicConstantDesc<?> dcd
                                        && JvmDescriptors.slotSize(dcd.constantType()) == 2);
                return wide ? Value.WIDE : Value.OTHER;
            }
            return insn instanceof FieldInstruction fi ? Value.of(fi.typeSymbol()) : Value.OTHER;
        }

        @Override
        public Value copyOperation(Instruction insn, Value value) {
            return value;
        }

        @Override
        public Value unaryOperation(Instruction insn, Value value) {
            return switch (insn) {
                case TypeCheckInstruction tci when tci.opcode() == Opcode.CHECKCAST -> value;
                case FieldInstruction fi when fi.opcode() == Opcode.GETFIELD ->
                        Value.of(fi.typeSymbol());
                case OperatorInstruction oi -> sized(oi.typeKind());
                case ConvertInstruction ci -> sized(ci.toType());
                default -> Value.OTHER;
            };
        }

        @Override
        public Value binaryOperation(Instruction insn, Value value1, Value value2) {
            return switch (insn) {
                case ArrayLoadInstruction ali -> sized(ali.typeKind());
                case OperatorInstruction oi ->
                        switch (oi.opcode()) {
                            case LCMP, FCMPL, FCMPG, DCMPL, DCMPG -> Value.OTHER;
                            default -> sized(oi.typeKind());
                        };
                default -> Value.OTHER;
            };
        }

        @Override
        public Value ternaryOperation(Instruction insn, Value v1, Value v2, Value v3) {
            return null;
        }

        @Override
        public Value naryOperation(Instruction insn, List<Value> values) {
            if (!(insn instanceof InvokeInstruction ii)) {
                if (insn instanceof InvokeDynamicInstruction indy) {
                    ClassDesc rt = indy.typeSymbol().returnType();
                    if (!ConstantDescs.CD_void.equals(rt)
                            && "java/lang/invoke/LambdaMetafactory"
                                    .equals(
                                            JvmDescriptors.internalNameOf(
                                                    indy.bootstrapMethod().owner()))) {
                        Set<Integer> slots = new LinkedHashSet<>();
                        for (Value v : values) {
                            if (v.kind() == Value.Kind.PASSED) {
                                slots.add(v.slot());
                            } else if (v.kind() == Value.Kind.CAPTURES) {
                                slots.addAll(v.capturedSlots());
                            }
                        }
                        if (!slots.isEmpty()) {
                            return Value.captures(
                                    List.copyOf(slots),
                                    "invokedynamic " + indy.name().stringValue());
                        }
                    }
                    return newValue(rt);
                }
                return Value.OTHER;
            }
            Value declared = newValue(ii.typeSymbol().returnType());
            if (declared == null || ii.typeSymbol().returnType().isPrimitive()) {
                return declared;
            }
            Value returned = calleeOf(ii, depth).returned();
            return switch (returned.kind()) {
                case NULL -> returned;
                case OTHER -> declared;
                case PASSED ->
                        values.get(returned.slot() + (ii.opcode() == Opcode.INVOKESTATIC ? 0 : 1));
                case CAPTURES -> {
                    int offset = ii.opcode() == Opcode.INVOKESTATIC ? 0 : 1;
                    Set<Integer> slots = new LinkedHashSet<>();
                    for (int s : returned.capturedSlots()) {
                        Value arg = values.get(s + offset);
                        if (arg.kind() == Value.Kind.PASSED) {
                            slots.add(arg.slot());
                        } else if (arg.kind() == Value.Kind.CAPTURES) {
                            slots.addAll(arg.capturedSlots());
                        }
                    }
                    yield slots.isEmpty()
                            ? declared
                            : Value.captures(List.copyOf(slots), returned.capturedAt());
                }
            };
        }

        private static Value sized(TypeKind kind) {
            return kind.slotSize() == 2 ? Value.WIDE : Value.OTHER;
        }

        @Override
        public Value merge(Value v1, Value v2) {
            if (v1.equals(v2)) {
                return v1;
            }
            if (v1.kind() == Value.Kind.CAPTURES && v2.kind() == Value.Kind.CAPTURES) {
                List<Integer> common = new ArrayList<>();
                for (int s : v1.capturedSlots()) {
                    if (v2.capturedSlots().contains(s)) {
                        common.add(s);
                    }
                }
                if (!common.isEmpty()) {
                    return Value.captures(List.copyOf(common), v1.capturedAt());
                }
            }
            return v1.size() == 2 && v2.size() == 2 ? Value.WIDE : Value.OTHER;
        }
    }
}
