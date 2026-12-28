package org.babblelang.analysis.interop;

import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.attribute.CodeAttribute;
import java.lang.classfile.instruction.ArrayLoadInstruction;
import java.lang.classfile.instruction.ArrayStoreInstruction;
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.ConvertInstruction;
import java.lang.classfile.instruction.DiscontinuedInstruction;
import java.lang.classfile.instruction.ExceptionCatch;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.IncrementInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LabelTarget;
import java.lang.classfile.instruction.LoadInstruction;
import java.lang.classfile.instruction.LookupSwitchInstruction;
import java.lang.classfile.instruction.MonitorInstruction;
import java.lang.classfile.instruction.NewMultiArrayInstruction;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.lang.classfile.instruction.NewPrimitiveArrayInstruction;
import java.lang.classfile.instruction.NewReferenceArrayInstruction;
import java.lang.classfile.instruction.NopInstruction;
import java.lang.classfile.instruction.OperatorInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.classfile.instruction.StackInstruction;
import java.lang.classfile.instruction.StoreInstruction;
import java.lang.classfile.instruction.SwitchCase;
import java.lang.classfile.instruction.TableSwitchInstruction;
import java.lang.classfile.instruction.ThrowInstruction;
import java.lang.classfile.instruction.TypeCheckInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Forward abstract bytecode dataflow analyzer over JDK 25 {@link CodeModel} ({@code BIP018}).
 *
 * <p>A self-contained worklist fixpoint engine parameterized over a {@link ValueLattice}. Handles
 * all JVM stack operations (including category-2 {@code long}/{@code double} slots and {@code DUP*}
 * variants), control-flow merges, switches, and exception-handler ranges.
 */
public final class BytecodeDataflowAnalyzer<V> {
    private static final ClassDesc CD_THROWABLE = ClassDesc.ofInternalName("java/lang/Throwable");

    /** Abstract value lattice supplied by callers such as {@link BytecodeEffectAnalyzer}. */
    public interface ValueLattice<V> {
        int sizeOf(V value);

        V newParameterValue(boolean isInstanceMethod, int local, ClassDesc type);

        V newEmptyValue(int local);

        V newValue(ClassDesc type);

        V newOperation(Instruction insn);

        V copyOperation(Instruction insn, V value);

        V unaryOperation(Instruction insn, V value);

        V binaryOperation(Instruction insn, V value1, V value2);

        V ternaryOperation(Instruction insn, V value1, V value2, V value3);

        V naryOperation(Instruction insn, List<V> values);

        V merge(V value1, V value2);

        default void refineBranch(
                BranchInstruction insn, V condValue, Frame<V> takenFrame, Frame<V> fallthroughFrame)
                throws AnalysisException {}

        default V onSlotOverwritten(int clearedSlot, V value) {
            return value;
        }
    }

    /** Thrown when bytecode is malformed, uses unsupported JSR/RET, or exceeds stack bounds. */
    public static final class AnalysisException extends Exception {
        public AnalysisException(String message) {
            super(message);
        }
    }

    /** Abstract JVM local-variable and operand-stack state before a single {@link CodeElement}. */
    public static final class Frame<V> {
        private final Object[] locals;
        private final Object[] stack;
        private int top;
        private Map<Integer, Set<ClassDesc>> typeFacts;

        public Frame(int maxLocals, int maxStack) {
            this.locals = new Object[Math.max(0, maxLocals)];
            this.stack = new Object[Math.max(0, maxStack)];
            this.top = 0;
        }

        private Frame(Frame<V> other) {
            this.locals = Arrays.copyOf(other.locals, other.locals.length);
            this.stack = Arrays.copyOf(other.stack, other.stack.length);
            this.top = other.top;
            if (other.typeFacts != null && !other.typeFacts.isEmpty()) {
                this.typeFacts = new HashMap<>(other.typeFacts.size());
                for (Map.Entry<Integer, Set<ClassDesc>> e : other.typeFacts.entrySet()) {
                    this.typeFacts.put(e.getKey(), new HashSet<>(e.getValue()));
                }
            }
        }

        public Frame<V> copy() {
            return new Frame<>(this);
        }

        @SuppressWarnings("unchecked")
        public V getLocal(int index) throws AnalysisException {
            if (index < 0 || index >= locals.length) {
                throw new AnalysisException("Local index out of bounds: " + index);
            }
            return (V) locals[index];
        }

        public void setLocal(int index, V value) throws AnalysisException {
            if (index < 0 || index >= locals.length) {
                throw new AnalysisException("Local index out of bounds: " + index);
            }
            locals[index] = value;
        }

        public int getStackSize() {
            return top;
        }

        @SuppressWarnings("unchecked")
        public V getStack(int index) {
            if (index < 0 || index >= top) {
                throw new IndexOutOfBoundsException("Stack index out of bounds: " + index);
            }
            return (V) stack[index];
        }

        public void push(V value) throws AnalysisException {
            if (top >= stack.length) {
                throw new AnalysisException("Operand stack overflow");
            }
            stack[top++] = value;
        }

        @SuppressWarnings("unchecked")
        public V pop() throws AnalysisException {
            if (top <= 0) {
                throw new AnalysisException("Operand stack underflow");
            }
            V value = (V) stack[--top];
            stack[top] = null;
            return value;
        }

        public void clearStack() {
            Arrays.fill(stack, 0, top, null);
            top = 0;
        }

        public boolean hasTypeFact(int slot, ClassDesc target) {
            if (typeFacts == null || target == null || slot < 0) {
                return false;
            }
            Set<ClassDesc> known = typeFacts.get(slot);
            return known != null && known.contains(target);
        }

        public void addTypeFact(int slot, ClassDesc target) {
            if (slot < 0 || target == null) {
                return;
            }
            if (typeFacts == null) {
                typeFacts = new HashMap<>(4);
            }
            typeFacts.computeIfAbsent(slot, k -> new HashSet<>(4)).add(target);
        }

        public void clearTypeFacts(int slot) {
            if (typeFacts != null) {
                typeFacts.remove(slot);
                if (typeFacts.isEmpty()) {
                    typeFacts = null;
                }
            }
        }

        @SuppressWarnings("unchecked")
        public boolean merge(Frame<V> other, ValueLattice<V> lattice) throws AnalysisException {
            if (this.top != other.top) {
                throw new AnalysisException(
                        "Incompatible stack heights: " + top + " vs " + other.top);
            }
            boolean changed = false;
            for (int i = 0; i < locals.length; i++) {
                V merged = lattice.merge((V) locals[i], (V) other.locals[i]);
                if (!merged.equals(locals[i])) {
                    locals[i] = merged;
                    changed = true;
                }
            }
            for (int i = 0; i < top; i++) {
                V merged = lattice.merge((V) stack[i], (V) other.stack[i]);
                if (!merged.equals(stack[i])) {
                    stack[i] = merged;
                    changed = true;
                }
            }
            if (this.typeFacts != null) {
                if (other.typeFacts == null) {
                    this.typeFacts = null;
                    changed = true;
                } else {
                    Iterator<Map.Entry<Integer, Set<ClassDesc>>> it =
                            this.typeFacts.entrySet().iterator();
                    while (it.hasNext()) {
                        Map.Entry<Integer, Set<ClassDesc>> e = it.next();
                        Set<ClassDesc> otherSet = other.typeFacts.get(e.getKey());
                        if (otherSet == null) {
                            it.remove();
                            changed = true;
                        } else if (e.getValue().retainAll(otherSet)) {
                            changed = true;
                            if (e.getValue().isEmpty()) {
                                it.remove();
                            }
                        }
                    }
                    if (this.typeFacts.isEmpty()) {
                        this.typeFacts = null;
                    }
                }
            }
            return changed;
        }
    }

    /** Converged analysis output for one method body. */
    public record AnalyzedCode<V>(
            CodeElement[] elements, Frame<V>[] frames, Map<Label, Integer> labelIndex) {}

    private record HandlerRange(int start, int end, int handler, ClassDesc catchType) {}

    private final ValueLattice<V> lattice;

    public BytecodeDataflowAnalyzer(ValueLattice<V> lattice) {
        this.lattice = lattice;
    }

    public AnalyzedCode<V> analyze(String ownerInternalName, MethodModel method, CodeModel code)
            throws AnalysisException {
        List<CodeElement> elemList = code.elementList();
        CodeElement[] elements = elemList.toArray(CodeElement[]::new);
        int n = elements.length;
        Map<Label, Integer> labelIndex = new HashMap<>();
        for (int i = 0; i < n; i++) {
            if (elements[i] instanceof LabelTarget lt) {
                labelIndex.put(lt.label(), i);
            }
        }
        @SuppressWarnings("unchecked")
        Frame<V>[] frames = (Frame<V>[]) new Frame<?>[n];
        if (n == 0) {
            return new AnalyzedCode<>(elements, frames, labelIndex);
        }

        List<HandlerRange> handlers = buildHandlers(code, labelIndex, n);
        Frame<V> entry = buildEntryFrame(ownerInternalName, method, code);
        frames[0] = entry;

        Deque<Integer> worklist = new ArrayDeque<>();
        boolean[] inQueue = new boolean[n];
        worklist.add(0);
        inQueue[0] = true;

        int maxIterations = Math.max(10_000, n * 64);
        int iterations = 0;

        while (!worklist.isEmpty()) {
            if (++iterations > maxIterations) {
                throw new AnalysisException("Dataflow fixpoint exceeded iteration budget");
            }
            int idx = worklist.poll();
            inQueue[idx] = false;
            Frame<V> current = frames[idx];
            CodeElement elem = elements[idx];

            if (!(elem instanceof Instruction insn)) {
                if (idx + 1 < n) {
                    mergeInto(idx + 1, current, frames, worklist, inQueue);
                }
                continue;
            }

            // Propagate pre-instruction locals to any exception handler covering this instruction.
            for (HandlerRange hr : handlers) {
                if (idx >= hr.start && idx < hr.end) {
                    Frame<V> handlerFrame = current.copy();
                    handlerFrame.clearStack();
                    handlerFrame.push(lattice.newValue(hr.catchType));
                    mergeInto(hr.handler, handlerFrame, frames, worklist, inQueue);
                }
            }

            Frame<V> next = current.copy();
            V branchCond = null;
            if (insn instanceof BranchInstruction bi
                    && (bi.opcode() == Opcode.IFNE || bi.opcode() == Opcode.IFEQ)
                    && current.getStackSize() > 0) {
                branchCond = current.getStack(current.getStackSize() - 1);
            }
            boolean fallsThrough = execute(insn, next);

            if (insn instanceof BranchInstruction bi) {
                int target = resolveLabel(labelIndex, bi.target());
                if (branchCond != null) {
                    Frame<V> taken = next.copy();
                    lattice.refineBranch(bi, branchCond, taken, next);
                    mergeInto(target, taken, frames, worklist, inQueue);
                } else {
                    mergeInto(target, next, frames, worklist, inQueue);
                }
            } else if (insn instanceof TableSwitchInstruction tsi) {
                mergeInto(
                        resolveLabel(labelIndex, tsi.defaultTarget()),
                        next,
                        frames,
                        worklist,
                        inQueue);
                for (SwitchCase sc : tsi.cases()) {
                    mergeInto(
                            resolveLabel(labelIndex, sc.target()), next, frames, worklist, inQueue);
                }
            } else if (insn instanceof LookupSwitchInstruction lsi) {
                mergeInto(
                        resolveLabel(labelIndex, lsi.defaultTarget()),
                        next,
                        frames,
                        worklist,
                        inQueue);
                for (SwitchCase sc : lsi.cases()) {
                    mergeInto(
                            resolveLabel(labelIndex, sc.target()), next, frames, worklist, inQueue);
                }
            }

            if (fallsThrough && idx + 1 < n) {
                mergeInto(idx + 1, next, frames, worklist, inQueue);
            }
        }

        return new AnalyzedCode<>(elements, frames, labelIndex);
    }

    private static List<HandlerRange> buildHandlers(
            CodeModel code, Map<Label, Integer> labelIndex, int elementCount)
            throws AnalysisException {
        List<ExceptionCatch> catches = code.exceptionHandlers();
        if (catches.isEmpty()) {
            return List.of();
        }
        List<HandlerRange> out = new ArrayList<>(catches.size());
        for (ExceptionCatch ec : catches) {
            int start = resolveLabel(labelIndex, ec.tryStart());
            int end = resolveLabel(labelIndex, ec.tryEnd());
            int handler = resolveLabel(labelIndex, ec.handler());
            if (start < 0 || end > elementCount || handler < 0 || handler >= elementCount) {
                throw new AnalysisException("Exception handler label out of range");
            }
            ClassDesc catchType = ec.catchType().map(c -> c.asSymbol()).orElse(CD_THROWABLE);
            out.add(new HandlerRange(start, end, handler, catchType));
        }
        return out;
    }

    private Frame<V> buildEntryFrame(String ownerInternalName, MethodModel method, CodeModel code)
            throws AnalysisException {
        int maxLocals = code instanceof CodeAttribute ca ? ca.maxLocals() : 64;
        int maxStack = code instanceof CodeAttribute ca ? ca.maxStack() : 64;
        Frame<V> frame = new Frame<>(maxLocals, maxStack);
        boolean isInstance = (method.flags().flagsMask() & ClassFile.ACC_STATIC) == 0;
        int slot = 0;
        if (isInstance) {
            ClassDesc ownerDesc = ClassDesc.ofInternalName(ownerInternalName);
            frame.setLocal(slot++, lattice.newParameterValue(true, 0, ownerDesc));
        }
        MethodTypeDesc mt = method.methodTypeSymbol();
        for (ClassDesc param : mt.parameterList()) {
            V val = lattice.newParameterValue(isInstance, slot, param);
            frame.setLocal(slot++, val);
            if (JvmDescriptors.slotSize(param) == 2) {
                frame.setLocal(slot++, lattice.newEmptyValue(slot - 1));
            }
        }
        while (slot < maxLocals) {
            frame.setLocal(slot, lattice.newEmptyValue(slot));
            slot++;
        }
        return frame;
    }

    private void mergeInto(
            int target,
            Frame<V> incoming,
            Frame<V>[] frames,
            Deque<Integer> worklist,
            boolean[] inQueue)
            throws AnalysisException {
        Frame<V> existing = frames[target];
        boolean changed;
        if (existing == null) {
            frames[target] = incoming.copy();
            changed = true;
        } else {
            changed = existing.merge(incoming, lattice);
        }
        if (changed && !inQueue[target]) {
            inQueue[target] = true;
            worklist.add(target);
        }
    }

    private static int resolveLabel(Map<Label, Integer> labelIndex, Label label)
            throws AnalysisException {
        Integer idx = labelIndex.get(label);
        if (idx == null) {
            throw new AnalysisException("Unbound label target");
        }
        return idx;
    }

    /**
     * Executes one JVM instruction on {@code frame}; returns whether execution may fall through.
     */
    private boolean execute(Instruction insn, Frame<V> frame) throws AnalysisException {
        return switch (insn) {
            case NopInstruction _ -> true;
            case ConstantInstruction ci -> {
                frame.push(lattice.newOperation(ci));
                yield true;
            }
            case LoadInstruction li -> {
                V value = frame.getLocal(li.slot());
                frame.push(lattice.copyOperation(li, value));
                yield true;
            }
            case StoreInstruction si -> {
                V value = lattice.copyOperation(si, frame.pop());
                int slot = si.slot();
                frame.setLocal(slot, value);
                frame.clearTypeFacts(slot);
                invalidateSlotRefs(frame, slot);
                if (lattice.sizeOf(value) == 2 && slot + 1 < frame.locals.length) {
                    frame.setLocal(slot + 1, lattice.newEmptyValue(slot + 1));
                    frame.clearTypeFacts(slot + 1);
                    invalidateSlotRefs(frame, slot + 1);
                }
                if (slot > 0) {
                    V prev = frame.getLocal(slot - 1);
                    if (prev != null && lattice.sizeOf(prev) == 2) {
                        frame.setLocal(slot - 1, lattice.newEmptyValue(slot - 1));
                        frame.clearTypeFacts(slot - 1);
                        invalidateSlotRefs(frame, slot - 1);
                    }
                }
                yield true;
            }
            case IncrementInstruction ii -> {
                V updated = lattice.unaryOperation(ii, frame.getLocal(ii.slot()));
                frame.setLocal(ii.slot(), updated);
                frame.clearTypeFacts(ii.slot());
                invalidateSlotRefs(frame, ii.slot());
                yield true;
            }
            case StackInstruction si -> {
                executeStack(si, frame);
                yield true;
            }
            case ArrayLoadInstruction ali -> {
                V index = frame.pop();
                V array = frame.pop();
                frame.push(lattice.binaryOperation(ali, array, index));
                yield true;
            }
            case ArrayStoreInstruction asi -> {
                V val = frame.pop();
                V index = frame.pop();
                V array = frame.pop();
                lattice.ternaryOperation(asi, array, index, val);
                yield true;
            }
            case OperatorInstruction oi -> {
                if (isUnaryOperator(oi.opcode())) {
                    frame.push(lattice.unaryOperation(oi, frame.pop()));
                } else {
                    V v2 = frame.pop();
                    V v1 = frame.pop();
                    frame.push(lattice.binaryOperation(oi, v1, v2));
                }
                yield true;
            }
            case ConvertInstruction ci -> {
                frame.push(lattice.unaryOperation(ci, frame.pop()));
                yield true;
            }
            case FieldInstruction fi -> {
                switch (fi.opcode()) {
                    case GETSTATIC -> frame.push(lattice.newOperation(fi));
                    case PUTSTATIC -> lattice.unaryOperation(fi, frame.pop());
                    case GETFIELD -> frame.push(lattice.unaryOperation(fi, frame.pop()));
                    case PUTFIELD -> {
                        V val = frame.pop();
                        V obj = frame.pop();
                        lattice.binaryOperation(fi, obj, val);
                    }
                    default ->
                            throw new AnalysisException("Unexpected field opcode: " + fi.opcode());
                }
                yield true;
            }
            case InvokeInstruction ii -> {
                int argCount = ii.typeSymbol().parameterCount();
                int total = argCount + (ii.opcode() == Opcode.INVOKESTATIC ? 0 : 1);
                List<V> args = popN(frame, total);
                V ret = lattice.naryOperation(ii, args);
                if (!ConstantDescs.CD_void.equals(ii.typeSymbol().returnType()) && ret != null) {
                    frame.push(ret);
                }
                yield true;
            }
            case InvokeDynamicInstruction idi -> {
                List<V> args = popN(frame, idi.typeSymbol().parameterCount());
                V ret = lattice.naryOperation(idi, args);
                if (!ConstantDescs.CD_void.equals(idi.typeSymbol().returnType()) && ret != null) {
                    frame.push(ret);
                }
                yield true;
            }
            case NewObjectInstruction noi -> {
                frame.push(lattice.newOperation(noi));
                yield true;
            }
            case NewPrimitiveArrayInstruction npai -> {
                frame.push(lattice.unaryOperation(npai, frame.pop()));
                yield true;
            }
            case NewReferenceArrayInstruction nrai -> {
                frame.push(lattice.unaryOperation(nrai, frame.pop()));
                yield true;
            }
            case NewMultiArrayInstruction nmai -> {
                List<V> dims = popN(frame, nmai.dimensions());
                frame.push(lattice.naryOperation(nmai, dims));
                yield true;
            }
            case TypeCheckInstruction tci -> {
                frame.push(lattice.unaryOperation(tci, frame.pop()));
                yield true;
            }
            case MonitorInstruction mi -> {
                lattice.unaryOperation(mi, frame.pop());
                yield true;
            }
            case BranchInstruction bi -> executeBranch(bi, frame);
            case TableSwitchInstruction tsi -> {
                lattice.unaryOperation(tsi, frame.pop());
                yield false;
            }
            case LookupSwitchInstruction lsi -> {
                lattice.unaryOperation(lsi, frame.pop());
                yield false;
            }
            case ReturnInstruction ri -> {
                if (ri.opcode() != Opcode.RETURN) {
                    lattice.unaryOperation(ri, frame.pop());
                }
                yield false;
            }
            case ThrowInstruction ti -> {
                lattice.unaryOperation(ti, frame.pop());
                yield false;
            }
            case DiscontinuedInstruction di ->
                    throw new AnalysisException(
                            "Unsupported discontinued instruction: " + di.opcode());
        };
    }

    private boolean executeBranch(BranchInstruction bi, Frame<V> frame) throws AnalysisException {
        return switch (bi.opcode()) {
            case GOTO, GOTO_W -> false;
            case IFEQ, IFNE, IFLT, IFGE, IFGT, IFLE, IFNULL, IFNONNULL -> {
                lattice.unaryOperation(bi, frame.pop());
                yield true;
            }
            case IF_ICMPEQ,
                    IF_ICMPNE,
                    IF_ICMPLT,
                    IF_ICMPGE,
                    IF_ICMPGT,
                    IF_ICMPLE,
                    IF_ACMPEQ,
                    IF_ACMPNE -> {
                V v2 = frame.pop();
                V v1 = frame.pop();
                lattice.binaryOperation(bi, v1, v2);
                yield true;
            }
            default -> throw new AnalysisException("Unexpected branch opcode: " + bi.opcode());
        };
    }

    private void executeStack(StackInstruction si, Frame<V> frame) throws AnalysisException {
        switch (si.opcode()) {
            case POP -> {
                if (lattice.sizeOf(frame.pop()) == 2) {
                    throw new AnalysisException("Illegal POP on category-2 value");
                }
            }
            case POP2 -> {
                if (lattice.sizeOf(frame.pop()) == 1 && lattice.sizeOf(frame.pop()) != 1) {
                    throw new AnalysisException("Illegal POP2 stack shape");
                }
            }
            case DUP -> {
                V v1 = frame.pop();
                if (lattice.sizeOf(v1) != 1) {
                    throw new AnalysisException("Illegal DUP on category-2 value");
                }
                frame.push(v1);
                frame.push(lattice.copyOperation(si, v1));
            }
            case DUP_X1 -> {
                V v1 = frame.pop();
                V v2 = frame.pop();
                if (lattice.sizeOf(v1) != 1 || lattice.sizeOf(v2) != 1) {
                    throw new AnalysisException("Illegal DUP_X1 stack shape");
                }
                frame.push(lattice.copyOperation(si, v1));
                frame.push(v2);
                frame.push(v1);
            }
            case DUP_X2 -> {
                V v1 = frame.pop();
                if (lattice.sizeOf(v1) != 1) {
                    throw new AnalysisException("Illegal DUP_X2 on category-2 top");
                }
                V v2 = frame.pop();
                if (lattice.sizeOf(v2) == 2) {
                    frame.push(lattice.copyOperation(si, v1));
                    frame.push(v2);
                    frame.push(v1);
                } else {
                    V v3 = frame.pop();
                    if (lattice.sizeOf(v3) != 1) {
                        throw new AnalysisException("Illegal DUP_X2 stack shape");
                    }
                    frame.push(lattice.copyOperation(si, v1));
                    frame.push(v3);
                    frame.push(v2);
                    frame.push(v1);
                }
            }
            case DUP2 -> {
                V v1 = frame.pop();
                if (lattice.sizeOf(v1) == 2) {
                    frame.push(v1);
                    frame.push(lattice.copyOperation(si, v1));
                } else {
                    V v2 = frame.pop();
                    if (lattice.sizeOf(v2) != 1) {
                        throw new AnalysisException("Illegal DUP2 stack shape");
                    }
                    frame.push(v2);
                    frame.push(v1);
                    frame.push(lattice.copyOperation(si, v2));
                    frame.push(lattice.copyOperation(si, v1));
                }
            }
            case DUP2_X1 -> {
                V v1 = frame.pop();
                if (lattice.sizeOf(v1) == 2) {
                    V v2 = frame.pop();
                    if (lattice.sizeOf(v2) != 1) {
                        throw new AnalysisException("Illegal DUP2_X1 form-2 stack shape");
                    }
                    frame.push(lattice.copyOperation(si, v1));
                    frame.push(v2);
                    frame.push(v1);
                } else {
                    V v2 = frame.pop();
                    V v3 = frame.pop();
                    if (lattice.sizeOf(v2) != 1 || lattice.sizeOf(v3) != 1) {
                        throw new AnalysisException("Illegal DUP2_X1 form-1 stack shape");
                    }
                    frame.push(lattice.copyOperation(si, v2));
                    frame.push(lattice.copyOperation(si, v1));
                    frame.push(v3);
                    frame.push(v2);
                    frame.push(v1);
                }
            }
            case DUP2_X2 -> {
                V v1 = frame.pop();
                if (lattice.sizeOf(v1) == 2) {
                    V v2 = frame.pop();
                    if (lattice.sizeOf(v2) == 2) {
                        frame.push(lattice.copyOperation(si, v1));
                        frame.push(v2);
                        frame.push(v1);
                    } else {
                        V v3 = frame.pop();
                        if (lattice.sizeOf(v3) != 1) {
                            throw new AnalysisException("Illegal DUP2_X2 form-2 stack shape");
                        }
                        frame.push(lattice.copyOperation(si, v1));
                        frame.push(v3);
                        frame.push(v2);
                        frame.push(v1);
                    }
                } else {
                    V v2 = frame.pop();
                    if (lattice.sizeOf(v2) != 1) {
                        throw new AnalysisException("Illegal DUP2_X2 stack shape");
                    }
                    V v3 = frame.pop();
                    if (lattice.sizeOf(v3) == 2) {
                        frame.push(lattice.copyOperation(si, v2));
                        frame.push(lattice.copyOperation(si, v1));
                        frame.push(v3);
                        frame.push(v2);
                        frame.push(v1);
                    } else {
                        V v4 = frame.pop();
                        if (lattice.sizeOf(v4) != 1) {
                            throw new AnalysisException("Illegal DUP2_X2 form-1 stack shape");
                        }
                        frame.push(lattice.copyOperation(si, v2));
                        frame.push(lattice.copyOperation(si, v1));
                        frame.push(v4);
                        frame.push(v3);
                        frame.push(v2);
                        frame.push(v1);
                    }
                }
            }
            case SWAP -> {
                V v1 = frame.pop();
                V v2 = frame.pop();
                if (lattice.sizeOf(v1) != 1 || lattice.sizeOf(v2) != 1) {
                    throw new AnalysisException("Illegal SWAP on category-2 value");
                }
                frame.push(v1);
                frame.push(v2);
            }
            default -> throw new AnalysisException("Unexpected stack opcode: " + si.opcode());
        }
    }

    @SuppressWarnings("unchecked")
    private void invalidateSlotRefs(Frame<V> frame, int clearedSlot) {
        for (int i = 0; i < frame.locals.length; i++) {
            V v = (V) frame.locals[i];
            if (v != null) {
                V next = lattice.onSlotOverwritten(clearedSlot, v);
                if (next != v) {
                    frame.locals[i] = next;
                }
            }
        }
        for (int i = 0; i < frame.top; i++) {
            V v = (V) frame.stack[i];
            if (v != null) {
                V next = lattice.onSlotOverwritten(clearedSlot, v);
                if (next != v) {
                    frame.stack[i] = next;
                }
            }
        }
    }

    private List<V> popN(Frame<V> frame, int count) throws AnalysisException {
        if (count == 0) {
            return List.of();
        }
        @SuppressWarnings("unchecked")
        V[] values = (V[]) new Object[count];
        for (int i = count - 1; i >= 0; i--) {
            values[i] = frame.pop();
        }
        return Arrays.asList(values);
    }

    private static boolean isUnaryOperator(Opcode opcode) {
        return switch (opcode) {
            case INEG, LNEG, FNEG, DNEG, ARRAYLENGTH -> true;
            default -> false;
        };
    }
}
