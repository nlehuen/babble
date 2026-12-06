package org.babblelang.backend.jvm;

import static org.babblelang.backend.jvm.JvmPrimitives.cellClass;
import static org.babblelang.backend.jvm.JvmPrimitives.jvmDescriptor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirVar;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;

/**
 * Emits non-overlapping JVM {@code LocalVariableTable} entries synchronized with {@link
 * HirSlotAllocator} slot-coloring live ranges when {@code debug} is enabled ({@code BIP062-D8}).
 *
 * <p>Unnamed compiler temporaries (names starting with {@code $}) are omitted. Every recorded range
 * closes strictly before any re-colored variable writes the same physical JVM slot, guaranteeing
 * ASM {@code CheckClassAdapter} validity across {@code -O0}, {@code -O1}, and {@code -O2}.
 */
final class JvmLocalVarEmitter {
    private record PendingEntry(String name, String descriptor, Label start, Label end, int slot) {}

    private static final class ActiveSlot {
        final int varId;
        final String name;
        final String descriptor;
        final Label start;
        final int slot;
        final int width;

        ActiveSlot(int varId, String name, String descriptor, Label start, int slot, int width) {
            this.varId = varId;
            this.name = name;
            this.descriptor = descriptor;
            this.start = start;
            this.slot = slot;
            this.width = width;
        }
    }

    private final boolean debug;
    private final Map<Integer, ActiveSlot> activeBySlot = new LinkedHashMap<>();
    private final List<PendingEntry> completed = new ArrayList<>();
    private Label methodStart;

    JvmLocalVarEmitter(boolean debug) {
        this.debug = debug;
    }

    boolean isDebug() {
        return debug;
    }

    /** Begins tracking locals for a newly started method right after {@code visitCode()}. */
    void beginMethod(MethodEmitContext ctx) {
        activeBySlot.clear();
        completed.clear();
        methodStart = null;
        if (!debug) {
            return;
        }
        methodStart = new Label();
        ctx.visitDebugLabel(methodStart);
    }

    /**
     * Records a method parameter (such as {@code this} or a named Babble parameter) live across the
     * method.
     */
    void recordParam(String name, String descriptor, int slot, MethodEmitContext ctx) {
        if (!debug || !isUserName(name) || descriptor == null || slot < 0 || methodStart == null) {
            return;
        }
        int width = ("J".equals(descriptor) || "D".equals(descriptor)) ? 2 : 1;
        closeOverlappingSlots(slot, width, ctx);
        activeBySlot.put(slot, new ActiveSlot(-1, name, descriptor, methodStart, slot, width));
    }

    /** Records a parameter backed by a {@link HirVar} (cell or direct slot). */
    void recordParamVar(HirVar var, int slot, MethodEmitContext ctx) {
        if (!debug || var == null || !isUserName(var.name()) || slot < 0) {
            return;
        }
        recordParam(var.name(), descriptorOf(var), slot, ctx);
    }

    /**
     * Records that {@code var} has just been initialized in physical JVM {@code slot}. Closes any
     * previously active re-colored variable occupying {@code slot} first so ranges never overlap.
     */
    void onVarDefined(HirVar var, int slot, MethodEmitContext ctx) {
        if (!debug || var == null || !isUserName(var.name()) || slot < 0) {
            return;
        }
        String desc = descriptorOf(var);
        int width = ("J".equals(desc) || "D".equals(desc)) ? 2 : 1;
        ActiveSlot existing = activeBySlot.get(slot);
        if (existing != null
                && existing.varId == var.id()
                && existing.name.equals(var.name())
                && existing.descriptor.equals(desc)) {
            return;
        }
        closeOverlappingSlots(slot, width, ctx);
        Label start = new Label();
        ctx.visitDebugLabel(start);
        activeBySlot.put(slot, new ActiveSlot(var.id(), var.name(), desc, start, slot, width));
    }

    /** Closes all open entries at method end and emits every {@code visitLocalVariable} entry. */
    void finishMethod(MethodEmitContext ctx) {
        if (!debug || methodStart == null) {
            activeBySlot.clear();
            completed.clear();
            return;
        }
        Label end = new Label();
        ctx.visitDebugLabel(end);
        for (ActiveSlot active : activeBySlot.values()) {
            completed.add(
                    new PendingEntry(
                            active.name, active.descriptor, active.start, end, active.slot));
        }
        activeBySlot.clear();

        MethodVisitor mv = ctx.mv;
        for (PendingEntry e : completed) {
            mv.visitLocalVariable(e.name(), e.descriptor(), null, e.start(), e.end(), e.slot());
        }
        completed.clear();
        methodStart = null;
    }

    private void closeOverlappingSlots(int slot, int width, MethodEmitContext ctx) {
        closeSlotIfOccupied(slot, ctx);
        if (width == 2) {
            closeSlotIfOccupied(slot + 1, ctx);
        }
        if (slot > 0) {
            ActiveSlot prev = activeBySlot.get(slot - 1);
            if (prev != null && prev.width == 2) {
                closeSlotIfOccupied(slot - 1, ctx);
            }
        }
    }

    private void closeSlotIfOccupied(int slot, MethodEmitContext ctx) {
        ActiveSlot prev = activeBySlot.remove(slot);
        if (prev != null) {
            Label end = new Label();
            ctx.visitDebugLabel(end);
            completed.add(new PendingEntry(prev.name, prev.descriptor, prev.start, end, prev.slot));
        }
    }

    private static boolean isUserName(String name) {
        if (name == null || name.isEmpty() || name.startsWith("$")) {
            return false;
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == '.' || c == ';' || c == '[' || c == '/' || c == '<' || c == '>') {
                return false;
            }
        }
        return true;
    }

    private static String descriptorOf(HirVar var) {
        PrimitiveKind kind = var.primitiveKind();
        if (var.cell()) {
            return "L" + cellClass(kind) + ";";
        }
        return jvmDescriptor(kind);
    }
}
