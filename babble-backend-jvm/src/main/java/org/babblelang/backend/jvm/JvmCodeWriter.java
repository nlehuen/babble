package org.babblelang.backend.jvm;

import java.lang.classfile.CodeBuilder;
import java.lang.classfile.Label;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.classfile.instruction.ArrayLoadInstruction;
import java.lang.classfile.instruction.ArrayStoreInstruction;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.ConvertInstruction;
import java.lang.classfile.instruction.MonitorInstruction;
import java.lang.classfile.instruction.OperatorInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.classfile.instruction.StackInstruction;
import java.lang.classfile.instruction.SwitchCase;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDesc;
import java.lang.constant.DirectMethodHandleDesc;
import java.lang.constant.DynamicCallSiteDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.ArrayList;
import java.util.List;

/**
 * {@link CodeBuilder}-idiomatic buffered method bytecode writer with inline {@link
 * MethodEmitContext} basic-block tracking ({@code BIP018}).
 *
 * <p>Records compact bytecode ops referencing symbolic {@link JvmLabel}s so {@link HirEmitter} and
 * its sub-emitters can interleave emission across multiple open {@link JvmClassBuilder}s, then
 * replays directly into a JDK 25 {@link CodeBuilder} once when {@link
 * JvmClassBuilder#toByteArray()} runs.
 */
final class JvmCodeWriter {

    private sealed interface Op {
        void emit(CodeBuilder cb, Label[] labels);
    }

    private record ZeroOp(Opcode op) implements Op {
        @Override
        public void emit(CodeBuilder cb, Label[] labels) {
            switch (op.kind()) {
                case RETURN -> cb.with(ReturnInstruction.of(op));
                case OPERATOR -> cb.with(OperatorInstruction.of(op));
                case CONVERT -> cb.with(ConvertInstruction.of(op));
                case ARRAY_LOAD -> cb.with(ArrayLoadInstruction.of(op));
                case ARRAY_STORE -> cb.with(ArrayStoreInstruction.of(op));
                case STACK -> cb.with(StackInstruction.of(op));
                case CONSTANT -> cb.with(ConstantInstruction.ofIntrinsic(op));
                case THROW_EXCEPTION -> cb.athrow();
                case MONITOR -> cb.with(MonitorInstruction.of(op));
                case NOP -> cb.nop();
                default ->
                        throw new IllegalStateException("Unsupported zero-operand opcode: " + op);
            }
        }
    }

    private record LocalOp(boolean store, TypeKind kind, int slot) implements Op {
        @Override
        public void emit(CodeBuilder cb, Label[] labels) {
            if (store) {
                cb.storeLocal(kind, slot);
            } else {
                cb.loadLocal(kind, slot);
            }
        }
    }

    private record IincOp(int slot, int delta) implements Op {
        @Override
        public void emit(CodeBuilder cb, Label[] labels) {
            cb.iinc(slot, delta);
        }
    }

    private record IntConstOp(int value) implements Op {
        @Override
        public void emit(CodeBuilder cb, Label[] labels) {
            cb.loadConstant(value);
        }
    }

    private record LdcOp(ConstantDesc value) implements Op {
        @Override
        public void emit(CodeBuilder cb, Label[] labels) {
            cb.loadConstant(value);
        }
    }

    private record TypeOp(Opcode op, ClassDesc type) implements Op {
        @Override
        public void emit(CodeBuilder cb, Label[] labels) {
            switch (op) {
                case NEW -> cb.new_(type);
                case CHECKCAST -> cb.checkcast(type);
                case INSTANCEOF -> cb.instanceOf(type);
                case ANEWARRAY -> cb.anewarray(type);
                default -> throw new IllegalStateException("Unsupported type opcode: " + op);
            }
        }
    }

    private record NewPrimitiveArrayOp(TypeKind kind) implements Op {
        @Override
        public void emit(CodeBuilder cb, Label[] labels) {
            cb.newarray(kind);
        }
    }

    private record MultiANewArrayOp(ClassDesc arrayType, int dims) implements Op {
        @Override
        public void emit(CodeBuilder cb, Label[] labels) {
            cb.multianewarray(arrayType, dims);
        }
    }

    private record FieldOp(Opcode op, ClassDesc owner, String name, ClassDesc desc) implements Op {
        @Override
        public void emit(CodeBuilder cb, Label[] labels) {
            cb.fieldAccess(op, owner, name, desc);
        }
    }

    private record InvokeOp(
            Opcode op, ClassDesc owner, String name, MethodTypeDesc desc, boolean isInterface)
            implements Op {
        @Override
        public void emit(CodeBuilder cb, Label[] labels) {
            cb.invoke(op, owner, name, desc, isInterface);
        }
    }

    private record InvokeDynamicOp(DynamicCallSiteDesc callSite) implements Op {
        @Override
        public void emit(CodeBuilder cb, Label[] labels) {
            cb.invokedynamic(callSite);
        }
    }

    private record BindLabelOp(int labelId) implements Op {
        @Override
        public void emit(CodeBuilder cb, Label[] labels) {
            cb.labelBinding(labels[labelId]);
        }
    }

    private record BranchOp(Opcode op, int labelId) implements Op {
        @Override
        public void emit(CodeBuilder cb, Label[] labels) {
            cb.branch(op, labels[labelId]);
        }
    }

    private record TableSwitchOp(int min, int max, int defaultId, int[] targetIds) implements Op {
        @Override
        public void emit(CodeBuilder cb, Label[] labels) {
            List<SwitchCase> cases = new ArrayList<>(targetIds.length);
            for (int i = 0; i < targetIds.length; i++) {
                cases.add(SwitchCase.of(min + i, labels[targetIds[i]]));
            }
            cb.tableswitch(min, max, labels[defaultId], cases);
        }
    }

    private record LookupSwitchOp(int defaultId, int[] keys, int[] targetIds) implements Op {
        @Override
        public void emit(CodeBuilder cb, Label[] labels) {
            List<SwitchCase> cases = new ArrayList<>(keys.length);
            for (int i = 0; i < keys.length; i++) {
                cases.add(SwitchCase.of(keys[i], labels[targetIds[i]]));
            }
            cb.lookupswitch(labels[defaultId], cases);
        }
    }

    private record CatchOp(int startId, int endId, int handlerId, ClassDesc catchType)
            implements Op {
        @Override
        public void emit(CodeBuilder cb, Label[] labels) {
            if (catchType == null) {
                cb.exceptionCatchAll(labels[startId], labels[endId], labels[handlerId]);
            } else {
                cb.exceptionCatch(labels[startId], labels[endId], labels[handlerId], catchType);
            }
        }
    }

    private record LineOp(int line) implements Op {
        @Override
        public void emit(CodeBuilder cb, Label[] labels) {
            cb.lineNumber(line);
        }
    }

    private record LocalVarOp(int slot, String name, ClassDesc desc, int startId, int endId)
            implements Op {
        @Override
        public void emit(CodeBuilder cb, Label[] labels) {
            cb.localVariable(slot, name, desc, labels[startId], labels[endId]);
        }
    }

    private final List<Op> ops = new ArrayList<>();
    private int labelCount;
    private boolean hasLocalVars;
    private boolean markedGenerated;
    private MethodEmitContext tracker;

    void attachContext(MethodEmitContext ctx) {
        this.tracker = ctx;
    }

    void markGenerated() {
        this.markedGenerated = true;
    }

    boolean isMarkedGenerated() {
        return markedGenerated;
    }

    private int idOf(JvmLabel label) {
        if (label.id < 0) {
            label.id = labelCount++;
        }
        return label.id;
    }

    void replay(CodeBuilder cb) {
        Label[] labels = new Label[labelCount];
        for (int i = 0; i < labelCount; i++) {
            labels[i] = cb.newLabel();
        }
        boolean[] reachableLabel = hasLocalVars ? computeReachableLabels() : null;
        for (Op op : ops) {
            if (op instanceof LocalVarOp lvo
                    && reachableLabel != null
                    && !reachableLabel[lvo.startId()]) {
                continue;
            }
            op.emit(cb, labels);
        }
    }

    /**
     * Computes which symbolic labels are reachable from method entry so {@code LocalVariableTable}
     * entries whose defining store lies in dead code (patched out by {@code PATCH_DEAD_CODE}) are
     * omitted instead of referencing slots beyond {@code maxLocals}.
     */
    private boolean[] computeReachableLabels() {
        int n = ops.size();
        int[] labelPos = new int[labelCount];
        java.util.Arrays.fill(labelPos, -1);
        for (int i = 0; i < n; i++) {
            if (ops.get(i) instanceof BindLabelOp b) {
                labelPos[b.labelId()] = i;
            }
        }
        boolean[] visited = new boolean[n];
        boolean[] reachableLabel = new boolean[labelCount];
        java.util.ArrayDeque<Integer> work = new java.util.ArrayDeque<>();
        if (n > 0) {
            visited[0] = true;
            work.add(0);
        }
        List<CatchOp> catches = new ArrayList<>();
        for (Op op : ops) {
            if (op instanceof CatchOp c) {
                catches.add(c);
            }
        }
        boolean changed = true;
        while (changed) {
            changed = false;
            while (!work.isEmpty()) {
                int idx = work.poll();
                Op op = ops.get(idx);
                if (op instanceof BindLabelOp b) {
                    reachableLabel[b.labelId()] = true;
                }
                boolean fallsThrough = true;
                if (op instanceof BranchOp br) {
                    int target = labelPos[br.labelId()];
                    if (target >= 0 && !visited[target]) {
                        visited[target] = true;
                        work.add(target);
                    }
                    if (br.op() == Opcode.GOTO || br.op() == Opcode.GOTO_W) {
                        fallsThrough = false;
                    }
                } else if (op instanceof TableSwitchOp ts) {
                    fallsThrough = false;
                    enqueueLabel(labelPos[ts.defaultId()], visited, work);
                    for (int tid : ts.targetIds()) {
                        enqueueLabel(labelPos[tid], visited, work);
                    }
                } else if (op instanceof LookupSwitchOp ls) {
                    fallsThrough = false;
                    enqueueLabel(labelPos[ls.defaultId()], visited, work);
                    for (int tid : ls.targetIds()) {
                        enqueueLabel(labelPos[tid], visited, work);
                    }
                } else if (op instanceof ZeroOp zo) {
                    Opcode.Kind k = zo.op().kind();
                    if (k == Opcode.Kind.RETURN || k == Opcode.Kind.THROW_EXCEPTION) {
                        fallsThrough = false;
                    }
                }
                if (fallsThrough && idx + 1 < n && !visited[idx + 1]) {
                    visited[idx + 1] = true;
                    work.add(idx + 1);
                }
            }
            for (CatchOp c : catches) {
                int h = labelPos[c.handlerId()];
                if (h < 0 || visited[h]) {
                    continue;
                }
                int s = labelPos[c.startId()];
                int e = labelPos[c.endId()];
                if (s >= 0 && e > s) {
                    for (int i = s; i < e; i++) {
                        if (visited[i]) {
                            visited[h] = true;
                            work.add(h);
                            changed = true;
                            break;
                        }
                    }
                }
            }
        }
        return reachableLabel;
    }

    private static void enqueueLabel(
            int pos, boolean[] visited, java.util.ArrayDeque<Integer> work) {
        if (pos >= 0 && !visited[pos]) {
            visited[pos] = true;
            work.add(pos);
        }
    }

    // ---------------------------------------------------------------- labels & debug

    void labelBinding(JvmLabel label) {
        if (tracker != null) {
            tracker.onControlLabel();
        }
        ops.add(new BindLabelOp(idOf(label)));
    }

    void debugLabelBinding(JvmLabel label) {
        ops.add(new BindLabelOp(idOf(label)));
    }

    void lineNumber(int line) {
        ops.add(new LineOp(line));
    }

    void localVariable(int slot, String name, String descriptor, JvmLabel start, JvmLabel end) {
        this.hasLocalVars = true;
        ops.add(
                new LocalVarOp(
                        slot, name, ClassDesc.ofDescriptor(descriptor), idOf(start), idOf(end)));
    }

    // ---------------------------------------------------------------- zero-operand instructions

    void insn(Opcode op) {
        if (tracker != null) {
            tracker.insnCount++;
            if (op == Opcode.ACONST_NULL) {
                tracker.stackRefInternalName = MethodEmitContext.NULL_REF;
            } else if (op != Opcode.DUP) {
                tracker.stackRefInternalName = null;
            }
        }
        ops.add(new ZeroOp(op));
    }

    void aconst_null() {
        insn(Opcode.ACONST_NULL);
    }

    void iconst_0() {
        insn(Opcode.ICONST_0);
    }

    void iconst_1() {
        insn(Opcode.ICONST_1);
    }

    void lconst_0() {
        insn(Opcode.LCONST_0);
    }

    void lconst_1() {
        insn(Opcode.LCONST_1);
    }

    void fconst_0() {
        insn(Opcode.FCONST_0);
    }

    void dconst_0() {
        insn(Opcode.DCONST_0);
    }

    void dup() {
        insn(Opcode.DUP);
    }

    void dup_x1() {
        insn(Opcode.DUP_X1);
    }

    void dup2() {
        insn(Opcode.DUP2);
    }

    void pop() {
        insn(Opcode.POP);
    }

    void pop2() {
        insn(Opcode.POP2);
    }

    void swap() {
        insn(Opcode.SWAP);
    }

    void aaload() {
        insn(Opcode.AALOAD);
    }

    void aastore() {
        insn(Opcode.AASTORE);
    }

    void bastore() {
        insn(Opcode.BASTORE);
    }

    void arraylength() {
        insn(Opcode.ARRAYLENGTH);
    }

    void return_() {
        insn(Opcode.RETURN);
    }

    void areturn() {
        insn(Opcode.ARETURN);
    }

    void ireturn() {
        insn(Opcode.IRETURN);
    }

    void athrow() {
        insn(Opcode.ATHROW);
    }

    // ---------------------------------------------------------------- locals & constants

    void loadLocal(TypeKind kind, int slot) {
        if (tracker != null) {
            tracker.insnCount++;
            if (kind == TypeKind.REFERENCE) {
                tracker.onAload(slot);
            } else {
                tracker.stackRefInternalName = null;
            }
        }
        ops.add(new LocalOp(false, kind, slot));
    }

    void storeLocal(TypeKind kind, int slot) {
        if (tracker != null) {
            tracker.insnCount++;
            if (kind == TypeKind.REFERENCE) {
                tracker.onAstore(slot);
            } else {
                tracker.stackRefInternalName = null;
            }
        }
        ops.add(new LocalOp(true, kind, slot));
    }

    void aload(int slot) {
        loadLocal(TypeKind.REFERENCE, slot);
    }

    void astore(int slot) {
        storeLocal(TypeKind.REFERENCE, slot);
    }

    void iload(int slot) {
        loadLocal(TypeKind.INT, slot);
    }

    void istore(int slot) {
        storeLocal(TypeKind.INT, slot);
    }

    void lload(int slot) {
        loadLocal(TypeKind.LONG, slot);
    }

    void lstore(int slot) {
        storeLocal(TypeKind.LONG, slot);
    }

    void fload(int slot) {
        loadLocal(TypeKind.FLOAT, slot);
    }

    void fstore(int slot) {
        storeLocal(TypeKind.FLOAT, slot);
    }

    void dload(int slot) {
        loadLocal(TypeKind.DOUBLE, slot);
    }

    void dstore(int slot) {
        storeLocal(TypeKind.DOUBLE, slot);
    }

    void iinc(int slot, int delta) {
        if (tracker != null) {
            tracker.insnCount++;
        }
        ops.add(new IincOp(slot, delta));
    }

    void loadConstant(int value) {
        if (tracker != null) {
            tracker.insnCount++;
            tracker.stackRefInternalName = null;
        }
        ops.add(new IntConstOp(value));
    }

    void ldc(ConstantDesc value) {
        if (tracker != null) {
            tracker.insnCount++;
            if (value instanceof String) {
                tracker.stackRefInternalName = "java/lang/String";
            } else if (value instanceof ClassDesc cd && !cd.isPrimitive() && !cd.isArray()) {
                tracker.stackRefInternalName = "java/lang/Class";
            } else {
                tracker.stackRefInternalName = null;
            }
        }
        ops.add(new LdcOp(value));
    }

    // ---------------------------------------------------------------- types & arrays

    void new_(String internalName) {
        typeOp(Opcode.NEW, internalName);
    }

    void checkcast(String internalOrArray) {
        typeOp(Opcode.CHECKCAST, internalOrArray);
    }

    void instanceof_(String internalOrArray) {
        typeOp(Opcode.INSTANCEOF, internalOrArray);
    }

    void anewarray(String internalOrArray) {
        typeOp(Opcode.ANEWARRAY, internalOrArray);
    }

    void typeOp(Opcode op, String internalOrArray) {
        if (tracker != null) {
            tracker.insnCount++;
            if (op == Opcode.CHECKCAST) {
                tracker.stackRefInternalName = internalOrArray;
            } else if (op == Opcode.ANEWARRAY) {
                tracker.stackRefInternalName =
                        internalOrArray.startsWith("[")
                                ? "[" + internalOrArray
                                : "[L" + internalOrArray + ";";
            } else {
                tracker.stackRefInternalName = null;
            }
        }
        ops.add(new TypeOp(op, JvmClassHierarchy.classDescOf(internalOrArray)));
    }

    void newarray(TypeKind elementKind) {
        if (tracker != null) {
            tracker.insnCount++;
            tracker.stackRefInternalName =
                    switch (elementKind) {
                        case BOOLEAN -> "[Z";
                        case CHAR -> "[C";
                        case FLOAT -> "[F";
                        case DOUBLE -> "[D";
                        case BYTE -> "[B";
                        case SHORT -> "[S";
                        case INT -> "[I";
                        case LONG -> "[J";
                        default -> null;
                    };
        }
        ops.add(new NewPrimitiveArrayOp(elementKind));
    }

    void multianewarray(String arrayDescriptor, int numDimensions) {
        if (tracker != null) {
            tracker.insnCount++;
            tracker.stackRefInternalName = arrayDescriptor;
        }
        ops.add(new MultiANewArrayOp(ClassDesc.ofDescriptor(arrayDescriptor), numDimensions));
    }

    // ---------------------------------------------------------------- fields & calls

    void fieldAccess(Opcode op, String owner, String name, String descriptor) {
        if (tracker != null) {
            tracker.insnCount++;
            if (op == Opcode.GETFIELD || op == Opcode.GETSTATIC) {
                tracker.stackRefInternalName = JvmNominalTypes.internalNameOfDescriptor(descriptor);
            } else {
                tracker.stackRefInternalName = null;
            }
        }
        ops.add(
                new FieldOp(
                        op,
                        JvmClassHierarchy.classDescOf(owner),
                        name,
                        ClassDesc.ofDescriptor(descriptor)));
    }

    void getfield(String owner, String name, String descriptor) {
        fieldAccess(Opcode.GETFIELD, owner, name, descriptor);
    }

    void putfield(String owner, String name, String descriptor) {
        fieldAccess(Opcode.PUTFIELD, owner, name, descriptor);
    }

    void getstatic(String owner, String name, String descriptor) {
        fieldAccess(Opcode.GETSTATIC, owner, name, descriptor);
    }

    void putstatic(String owner, String name, String descriptor) {
        fieldAccess(Opcode.PUTSTATIC, owner, name, descriptor);
    }

    void invoke(Opcode op, String owner, String name, String descriptor, boolean isInterface) {
        if (tracker != null) {
            tracker.insnCount++;
            tracker.onReturnDescriptor(descriptor);
        }
        ops.add(
                new InvokeOp(
                        op,
                        JvmClassHierarchy.classDescOf(owner),
                        name,
                        MethodTypeDesc.ofDescriptor(descriptor),
                        isInterface));
    }

    void invokevirtual(String owner, String name, String descriptor) {
        invoke(Opcode.INVOKEVIRTUAL, owner, name, descriptor, false);
    }

    void invokestatic(String owner, String name, String descriptor) {
        invoke(Opcode.INVOKESTATIC, owner, name, descriptor, false);
    }

    void invokestatic(String owner, String name, String descriptor, boolean isInterface) {
        invoke(Opcode.INVOKESTATIC, owner, name, descriptor, isInterface);
    }

    void invokespecial(String owner, String name, String descriptor) {
        invoke(Opcode.INVOKESPECIAL, owner, name, descriptor, false);
    }

    void invokespecial(String owner, String name, String descriptor, boolean isInterface) {
        invoke(Opcode.INVOKESPECIAL, owner, name, descriptor, isInterface);
    }

    void invokeinterface(String owner, String name, String descriptor) {
        invoke(Opcode.INVOKEINTERFACE, owner, name, descriptor, true);
    }

    void invokedynamic(
            String name, String descriptor, DirectMethodHandleDesc bsm, ConstantDesc... bsmArgs) {
        if (tracker != null) {
            tracker.insnCount++;
            tracker.onReturnDescriptor(descriptor);
        }
        ops.add(
                new InvokeDynamicOp(
                        DynamicCallSiteDesc.of(
                                bsm, name, MethodTypeDesc.ofDescriptor(descriptor), bsmArgs)));
    }

    // ---------------------------------------------------------------- branches, switches, catches

    void branch(Opcode op, JvmLabel target) {
        if (tracker != null) {
            tracker.insnCount++;
            tracker.onControlLabel();
        }
        ops.add(new BranchOp(op, idOf(target)));
    }

    void goto_(JvmLabel target) {
        branch(Opcode.GOTO, target);
    }

    void ifeq(JvmLabel target) {
        branch(Opcode.IFEQ, target);
    }

    void ifne(JvmLabel target) {
        branch(Opcode.IFNE, target);
    }

    void ifnull(JvmLabel target) {
        branch(Opcode.IFNULL, target);
    }

    void ifnonnull(JvmLabel target) {
        branch(Opcode.IFNONNULL, target);
    }

    void if_icmpeq(JvmLabel target) {
        branch(Opcode.IF_ICMPEQ, target);
    }

    void if_icmpne(JvmLabel target) {
        branch(Opcode.IF_ICMPNE, target);
    }

    void if_icmplt(JvmLabel target) {
        branch(Opcode.IF_ICMPLT, target);
    }

    void if_icmpge(JvmLabel target) {
        branch(Opcode.IF_ICMPGE, target);
    }

    void if_icmpgt(JvmLabel target) {
        branch(Opcode.IF_ICMPGT, target);
    }

    void if_icmple(JvmLabel target) {
        branch(Opcode.IF_ICMPLE, target);
    }

    void if_acmpeq(JvmLabel target) {
        branch(Opcode.IF_ACMPEQ, target);
    }

    void if_acmpne(JvmLabel target) {
        branch(Opcode.IF_ACMPNE, target);
    }

    void tableswitch(int min, int max, JvmLabel dflt, JvmLabel... targets) {
        if (tracker != null) {
            tracker.insnCount++;
            tracker.onControlLabel();
        }
        int[] ids = new int[targets.length];
        for (int i = 0; i < targets.length; i++) {
            ids[i] = idOf(targets[i]);
        }
        ops.add(new TableSwitchOp(min, max, idOf(dflt), ids));
    }

    void lookupswitch(JvmLabel dflt, int[] keys, JvmLabel[] targets) {
        if (tracker != null) {
            tracker.insnCount++;
            tracker.onControlLabel();
        }
        int[] ids = new int[targets.length];
        for (int i = 0; i < targets.length; i++) {
            ids[i] = idOf(targets[i]);
        }
        ops.add(new LookupSwitchOp(idOf(dflt), keys, ids));
    }

    void exceptionCatch(JvmLabel start, JvmLabel end, JvmLabel handler, String catchTypeOrNull) {
        if (tracker != null) {
            tracker.stackRefInternalName = null;
            tracker.blockSlotRefNames.clear();
        }
        ClassDesc catchDesc =
                catchTypeOrNull != null ? ClassDesc.ofInternalName(catchTypeOrNull) : null;
        ops.add(new CatchOp(idOf(start), idOf(end), idOf(handler), catchDesc));
    }
}
