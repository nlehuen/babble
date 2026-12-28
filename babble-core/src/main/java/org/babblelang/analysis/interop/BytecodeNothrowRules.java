package org.babblelang.analysis.interop;

import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.Label;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.ConvertInstruction;
import java.lang.classfile.instruction.DiscontinuedInstruction;
import java.lang.classfile.instruction.ExceptionCatch;
import java.lang.classfile.instruction.LookupSwitchInstruction;
import java.lang.classfile.instruction.OperatorInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.classfile.instruction.SwitchCase;
import java.lang.classfile.instruction.TableSwitchInstruction;
import java.lang.classfile.instruction.ThrowInstruction;
import java.lang.constant.ClassDesc;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Sound {@code nothrow} refinement rules and lattice value representation for {@link
 * BytecodeEffectAnalyzer} ({@code BIP096-D10}): constant non-zero divisor tracking, {@code
 * instanceof}-guarded cast provenance, and universal {@code Throwable} catch-all handler
 * reachability.
 */
final class BytecodeNothrowRules {
    static final long PROV_THIS = 1L << 0;
    static final long PROV_FRESH = 1L << 1;
    static final long PROV_EXTERNAL = 1L << 2;
    static final long PROV_CONST = 1L << 3;
    static final long PROV_STORED_ELEM = 1L << 4;
    static final int PROV_PARAM_SHIFT = 5;
    static final int MAX_TRACKED_PARAMS = 58;

    private static final ClassDesc CD_THROWABLE = ClassDesc.ofInternalName("java/lang/Throwable");

    private record CatchAll(int start, int end, int handler) {}

    static final class ProvValue {
        static final ProvValue UNINITIALIZED = new ProvValue(1, 0L, true, false, -1, -1, null);
        static final ProvValue CONST_1 = new ProvValue(1, PROV_CONST, false, false, -1, -1, null);
        static final ProvValue CONST_2 = new ProvValue(2, PROV_CONST, false, false, -1, -1, null);
        static final ProvValue CONST_1_NZ = new ProvValue(1, PROV_CONST, false, true, -1, -1, null);
        static final ProvValue CONST_2_NZ = new ProvValue(2, PROV_CONST, false, true, -1, -1, null);
        static final ProvValue NULL_VAL = new ProvValue(1, PROV_CONST, true, false, -1, -1, null);
        static final ProvValue THIS_VAL = new ProvValue(1, PROV_THIS, false, false, -1, -1, null);
        static final ProvValue FRESH_VAL = new ProvValue(1, PROV_FRESH, false, false, -1, -1, null);
        static final ProvValue EXTERNAL_NULLABLE =
                new ProvValue(1, PROV_EXTERNAL, true, false, -1, -1, null);
        static final ProvValue EXTERNAL_NONNULL =
                new ProvValue(1, PROV_EXTERNAL, false, false, -1, -1, null);

        final int size;
        final long provBits;
        final boolean mayBeNull;
        final boolean knownNonZero;
        final int sourceLocalSlot;
        final int instanceOfSlot;
        final ClassDesc instanceOfTarget;

        ProvValue(
                int size,
                long provBits,
                boolean mayBeNull,
                boolean knownNonZero,
                int sourceLocalSlot,
                int instanceOfSlot,
                ClassDesc instanceOfTarget) {
            this.size = size;
            this.provBits = provBits;
            this.mayBeNull = mayBeNull;
            this.knownNonZero = knownNonZero;
            this.sourceLocalSlot = sourceLocalSlot;
            this.instanceOfSlot = instanceOfSlot;
            this.instanceOfTarget = instanceOfTarget;
        }

        static ProvValue of(int size, long provBits, boolean mayBeNull) {
            if (size == 2 && provBits == PROV_CONST && !mayBeNull) return CONST_2;
            if (size == 1 && provBits == PROV_CONST && !mayBeNull) return CONST_1;
            if (size == 1 && provBits == PROV_THIS && !mayBeNull) return THIS_VAL;
            if (size == 1 && provBits == PROV_FRESH && !mayBeNull) return FRESH_VAL;
            if (size == 1 && provBits == PROV_EXTERNAL)
                return mayBeNull ? EXTERNAL_NULLABLE : EXTERNAL_NONNULL;
            return new ProvValue(size, provBits, mayBeNull, false, -1, -1, null);
        }

        static ProvValue ofInstanceOf(int slot, ClassDesc target) {
            return new ProvValue(1, PROV_CONST, false, false, -1, slot, target);
        }

        ProvValue withSourceLocalSlot(int slot) {
            return sourceLocalSlot == slot
                    ? this
                    : new ProvValue(
                            size,
                            provBits,
                            mayBeNull,
                            knownNonZero,
                            slot,
                            instanceOfSlot,
                            instanceOfTarget);
        }

        ProvValue withNonNull() {
            return !mayBeNull
                    ? this
                    : new ProvValue(
                            size,
                            provBits,
                            false,
                            knownNonZero,
                            sourceLocalSlot,
                            instanceOfSlot,
                            instanceOfTarget);
        }

        ProvValue clearSlotRef(int clearedSlot) {
            int nextSrc = sourceLocalSlot == clearedSlot ? -1 : sourceLocalSlot;
            int nextInst = instanceOfSlot == clearedSlot ? -1 : instanceOfSlot;
            ClassDesc nextTarget = nextInst >= 0 ? instanceOfTarget : null;
            return new ProvValue(
                    size, provBits, mayBeNull, knownNonZero, nextSrc, nextInst, nextTarget);
        }

        static ProvValue ofParam(int paramIndex, ClassDesc type) {
            int sz = JvmDescriptors.slotSize(type);
            if (type.isPrimitive()) {
                return sz == 2 ? CONST_2 : CONST_1;
            }
            long bit =
                    paramIndex < MAX_TRACKED_PARAMS
                            ? (1L << (PROV_PARAM_SHIFT + paramIndex))
                            : PROV_EXTERNAL;
            return new ProvValue(1, bit, true, false, -1, -1, null);
        }

        boolean isPurelyFresh() {
            return (provBits & ~(PROV_FRESH | PROV_CONST)) == 0 && (provBits & PROV_FRESH) != 0;
        }

        boolean hasThis() {
            return (provBits & PROV_THIS) != 0;
        }

        boolean hasExternal() {
            return (provBits & PROV_EXTERNAL) != 0;
        }

        boolean hasStoredElem() {
            return (provBits & PROV_STORED_ELEM) != 0;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof ProvValue that)) return false;
            return size == that.size
                    && provBits == that.provBits
                    && mayBeNull == that.mayBeNull
                    && knownNonZero == that.knownNonZero
                    && sourceLocalSlot == that.sourceLocalSlot
                    && instanceOfSlot == that.instanceOfSlot
                    && Objects.equals(instanceOfTarget, that.instanceOfTarget);
        }

        @Override
        public int hashCode() {
            return Objects.hash(
                    size,
                    provBits,
                    mayBeNull,
                    knownNonZero,
                    sourceLocalSlot,
                    instanceOfSlot,
                    instanceOfTarget);
        }
    }

    private BytecodeNothrowRules() {}

    static boolean isNonZeroConstant(ConstantInstruction ci) {
        return switch (ci.opcode()) {
            case ICONST_M1, ICONST_1, ICONST_2, ICONST_3, ICONST_4, ICONST_5, LCONST_1 -> true;
            default ->
                    (ci.constantValue() instanceof Integer iv && iv != 0)
                            || (ci.constantValue() instanceof Long lv && lv != 0L);
        };
    }

    static boolean isNonZeroBinary(OperatorInstruction oi, boolean nz1, boolean nz2) {
        return switch (oi.opcode()) {
            case IOR, LOR -> nz1 || nz2;
            default -> false;
        };
    }

    static boolean isNonZeroConvert(ConvertInstruction ci, boolean nz) {
        return ci.opcode() == Opcode.I2L && nz;
    }

    /**
     * Returns {@code true} when every instruction marked in {@code mayThrowAt} is covered by a
     * universal {@code Throwable} (or {@code catch_type == 0}) handler whose reachable body is
     * itself {@code nothrow} without relying on cyclic self-protection.
     */
    static boolean allThrowsCaught(
            boolean[] mayThrowAt,
            CodeElement[] elements,
            BytecodeDataflowAnalyzer.Frame<?>[] frames,
            Map<Label, Integer> labelIndex,
            CodeModel code) {
        boolean anyThrow = false;
        for (boolean t : mayThrowAt) {
            if (t) {
                anyThrow = true;
                break;
            }
        }
        if (!anyThrow) {
            return true;
        }
        List<ExceptionCatch> catches = code.exceptionHandlers();
        if (catches.isEmpty()) {
            return false;
        }
        List<CatchAll> catchAlls = new ArrayList<>();
        for (ExceptionCatch ec : catches) {
            boolean isCatchAll =
                    ec.catchType().isEmpty()
                            || CD_THROWABLE.equals(ec.catchType().get().asSymbol());
            if (!isCatchAll) {
                continue;
            }
            Integer start = labelIndex.get(ec.tryStart());
            Integer end = labelIndex.get(ec.tryEnd());
            Integer handler = labelIndex.get(ec.handler());
            if (start == null
                    || end == null
                    || handler == null
                    || start < 0
                    || end > elements.length
                    || handler < 0
                    || handler >= elements.length) {
                return false;
            }
            if (start < end) {
                catchAlls.add(new CatchAll(start, end, handler));
            }
        }
        if (catchAlls.isEmpty()) {
            return false;
        }

        // Least-fixed-point: start with all catch-all handlers unsafe, then mark handlers whose
        // reachable CFG executes no uncaught throwing instruction (allowing strictly inner/disjoint
        // already-proven catch-all handlers, never self-protection).
        boolean[] handlerNothrow = new boolean[catchAlls.size()];
        for (int iter = 0; iter < catchAlls.size(); iter++) {
            boolean changed = false;
            for (int k = 0; k < catchAlls.size(); k++) {
                if (!handlerNothrow[k]
                        && isHandlerNothrow(
                                k,
                                catchAlls,
                                handlerNothrow,
                                mayThrowAt,
                                elements,
                                frames,
                                labelIndex)) {
                    handlerNothrow[k] = true;
                    changed = true;
                }
            }
            if (!changed) {
                break;
            }
        }

        for (int i = 0; i < mayThrowAt.length; i++) {
            if (!mayThrowAt[i]) {
                continue;
            }
            boolean covered = false;
            for (int k = 0; k < catchAlls.size(); k++) {
                if (handlerNothrow[k]) {
                    CatchAll ca = catchAlls.get(k);
                    if (i >= ca.start() && i < ca.end()) {
                        covered = true;
                        break;
                    }
                }
            }
            if (!covered) {
                return false;
            }
        }
        return true;
    }

    private static boolean isHandlerNothrow(
            int selfIdx,
            List<CatchAll> catchAlls,
            boolean[] handlerNothrow,
            boolean[] mayThrowAt,
            CodeElement[] elements,
            BytecodeDataflowAnalyzer.Frame<?>[] frames,
            Map<Label, Integer> labelIndex) {
        int n = elements.length;
        boolean[] visited = new boolean[n];
        Deque<Integer> work = new ArrayDeque<>();
        int entry = catchAlls.get(selfIdx).handler();
        visited[entry] = true;
        work.add(entry);

        while (!work.isEmpty()) {
            int idx = work.poll();
            if (frames[idx] == null) {
                continue;
            }
            CodeElement elem = elements[idx];
            if (!(elem instanceof Instruction insn)) {
                if (idx + 1 < n && !visited[idx + 1]) {
                    visited[idx + 1] = true;
                    work.add(idx + 1);
                }
                continue;
            }
            if (mayThrowAt[idx] && !isCoveredByOther(idx, selfIdx, catchAlls, handlerNothrow)) {
                return false;
            }
            switch (insn) {
                case BranchInstruction bi -> {
                    if (!enqueueLabel(bi.target(), labelIndex, n, visited, work)) {
                        return false;
                    }
                    if (bi.opcode() != Opcode.GOTO && bi.opcode() != Opcode.GOTO_W) {
                        if (idx + 1 >= n) {
                            return false;
                        }
                        if (!visited[idx + 1]) {
                            visited[idx + 1] = true;
                            work.add(idx + 1);
                        }
                    }
                }
                case TableSwitchInstruction tsi -> {
                    if (!enqueueLabel(tsi.defaultTarget(), labelIndex, n, visited, work)) {
                        return false;
                    }
                    for (SwitchCase sc : tsi.cases()) {
                        if (!enqueueLabel(sc.target(), labelIndex, n, visited, work)) {
                            return false;
                        }
                    }
                }
                case LookupSwitchInstruction lsi -> {
                    if (!enqueueLabel(lsi.defaultTarget(), labelIndex, n, visited, work)) {
                        return false;
                    }
                    for (SwitchCase sc : lsi.cases()) {
                        if (!enqueueLabel(sc.target(), labelIndex, n, visited, work)) {
                            return false;
                        }
                    }
                }
                case ReturnInstruction _, ThrowInstruction _ -> {}
                case DiscontinuedInstruction _ -> {
                    return false;
                }
                default -> {
                    if (idx + 1 >= n) {
                        return false;
                    }
                    if (!visited[idx + 1]) {
                        visited[idx + 1] = true;
                        work.add(idx + 1);
                    }
                }
            }
        }
        return true;
    }

    private static boolean isCoveredByOther(
            int insnIdx, int selfIdx, List<CatchAll> catchAlls, boolean[] handlerNothrow) {
        for (int m = 0; m < catchAlls.size(); m++) {
            if (m != selfIdx && handlerNothrow[m]) {
                CatchAll ca = catchAlls.get(m);
                if (insnIdx >= ca.start() && insnIdx < ca.end()) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean enqueueLabel(
            Label label,
            Map<Label, Integer> labelIndex,
            int n,
            boolean[] visited,
            Deque<Integer> work) {
        Integer target = labelIndex.get(label);
        if (target == null || target < 0 || target >= n) {
            return false;
        }
        if (!visited[target]) {
            visited[target] = true;
            work.add(target);
        }
        return true;
    }
}
