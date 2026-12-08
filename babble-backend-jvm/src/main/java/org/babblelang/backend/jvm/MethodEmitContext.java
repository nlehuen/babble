package org.babblelang.backend.jvm;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirVar;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Per-method bytecode emission state passed across {@link HirEmitter} and its specialized
 * sub-emitters, replacing the 23 mutable per-method cursor fields formerly stored directly on
 * {@link HirEmitter} (BIP027-I2).
 */
final class MethodEmitContext {
    record LoopTarget(Label breakLabel, Label continueLabel, int resultSlot) {}

    record TailLoop(Label head, int[] paramSlots, int maskSlot) {}

    static final class ActiveFinally {
        final org.babblelang.ir.hir.HirExpr.Try tryNode;
        final int loopDepthAtEntry;
        final boolean hasFinally;
        final List<Label> rangeStarts = new ArrayList<>();
        final List<Label> rangeEnds = new ArrayList<>();
        Label currentStart;
        int currentStartInsn;

        ActiveFinally(
                org.babblelang.ir.hir.HirExpr.Try tryNode,
                int loopDepthAtEntry,
                Label start,
                int startInsn,
                boolean hasFinally) {
            this.tryNode = tryNode;
            this.loopDepthAtEntry = loopDepthAtEntry;
            this.currentStart = start;
            this.currentStartInsn = startInsn;
            this.hasFinally = hasFinally;
        }

        void splitBefore(MethodVisitor mv, int insnCount) {
            if (currentStart != null) {
                if (insnCount > currentStartInsn) {
                    Label end = new Label();
                    mv.visitLabel(end);
                    rangeStarts.add(currentStart);
                    rangeEnds.add(end);
                }
                currentStart = null;
            }
        }

        void resumeAfter(MethodVisitor mv, int insnCount) {
            currentStart = new Label();
            currentStartInsn = insnCount;
            mv.visitLabel(currentStart);
        }

        void close(MethodVisitor mv, int insnCount) {
            splitBefore(mv, insnCount);
        }
    }

    MethodVisitor mv;
    int methodOwnerId;
    int nsLocal;
    int nextLocal;
    int currentLine = -1;
    int insnCount;
    List<Runnable> deferred;
    Map<Integer, Integer> slots;
    Map<Integer, Integer> definedSlots;
    Map<Integer, Integer> preallocatedSlots;
    final java.util.Set<Integer> initializedSlots = new java.util.HashSet<>();
    static final String NULL_REF = "\0null";

    PrimitiveKind stackKind = PrimitiveKind.NONE;
    PrimitiveKind methodReturnKind = PrimitiveKind.NONE;
    String methodReturnRefDesc = "Ljava/lang/Object;";
    String stackRefInternalName;
    final Map<Integer, String> persistentSlotRefNames = new HashMap<>();
    final Map<Integer, String> blockSlotRefNames = new HashMap<>();
    final Map<Integer, String> immutableVarRefNames = new HashMap<>();
    List<HirVar> capturedVariables = List.of();
    int capturedLocal = -1;
    int staticTarget = -1;
    int selfLocal = -1;
    int thizLocal = -1;
    org.objectweb.asm.ClassWriter currentWriter;
    String currentMethodName;
    ClassGen methodClass;
    InterfaceGen methodInterface;
    ClassGen constructorClass;

    /** The loop head of the function body being emitted, for its self tail calls (BIP024). */
    TailLoop tailLoop;

    int typedThisLocal = -1;
    int frameNs = -1;
    final Deque<LoopTarget> loopTargets = new ArrayDeque<>();
    final Deque<ActiveFinally> activeFinallies = new ArrayDeque<>();
    final Set<Integer> nonNegativeVars = new HashSet<>();

    /**
     * Frame-local {@link HirVar} IDs already proven non-null in the current straight-line JVM basic
     * block (cleared automatically on any jump, switch, or non-line label).
     */
    final Set<Integer> checkedNonNullVars = new HashSet<>();

    private boolean emittingLineLabel;

    /** Category-segregated free lists of reusable scratch temporary JVM local slots. */
    private final int[][] freeTemps = new int[5][8];

    private final int[] freeTempCounts = new int[5];

    /** Whether name reads go through caching {@code Bootstrap.name} sites (from {@code -O1}). */
    boolean cacheNameReads;

    /**
     * When {@code true} (and {@code nsLocal < 0}), namespace accesses reside exclusively in cold
     * {@code terminatesInThrow} branches and load {@code closure()} lazily onto the operand stack
     * without allocating or initializing a prologue {@code frameNs} slot ({@code BIP064-D5}).
     */
    boolean lazyFrameNs;

    Runnable onFinishDebug;
    int activeLineOverride;

    void reset(
            MethodVisitor rawMv, int ownerId, int firstFreeLocal, int ns, List<HirVar> captured) {
        this.mv =
                new MethodVisitor(Opcodes.ASM9, rawMv) {
                    @Override
                    public void visitLabel(Label label) {
                        if (!emittingLineLabel) {
                            checkedNonNullVars.clear();
                            stackRefInternalName = null;
                            blockSlotRefNames.clear();
                        }
                        super.visitLabel(label);
                    }

                    @Override
                    public void visitInsn(int opcode) {
                        insnCount++;
                        if (opcode == Opcodes.ACONST_NULL) {
                            stackRefInternalName = NULL_REF;
                        } else if (opcode != Opcodes.DUP) {
                            stackRefInternalName = null;
                        }
                        super.visitInsn(opcode);
                    }

                    @Override
                    public void visitIntInsn(int opcode, int operand) {
                        insnCount++;
                        if (opcode == Opcodes.NEWARRAY) {
                            stackRefInternalName =
                                    switch (operand) {
                                        case Opcodes.T_BOOLEAN -> "[Z";
                                        case Opcodes.T_CHAR -> "[C";
                                        case Opcodes.T_FLOAT -> "[F";
                                        case Opcodes.T_DOUBLE -> "[D";
                                        case Opcodes.T_BYTE -> "[B";
                                        case Opcodes.T_SHORT -> "[S";
                                        case Opcodes.T_INT -> "[I";
                                        case Opcodes.T_LONG -> "[J";
                                        default -> null;
                                    };
                        } else {
                            stackRefInternalName = null;
                        }
                        super.visitIntInsn(opcode, operand);
                    }

                    @Override
                    public void visitVarInsn(int opcode, int varIndex) {
                        insnCount++;
                        if (opcode == Opcodes.ALOAD) {
                            String known = persistentSlotRefNames.get(varIndex);
                            if (known == null) {
                                known = blockSlotRefNames.get(varIndex);
                            }
                            stackRefInternalName = known;
                        } else if (opcode == Opcodes.ASTORE) {
                            if (!persistentSlotRefNames.containsKey(varIndex)) {
                                if (stackRefInternalName != null) {
                                    blockSlotRefNames.put(varIndex, stackRefInternalName);
                                } else {
                                    blockSlotRefNames.remove(varIndex);
                                }
                            }
                            stackRefInternalName = null;
                        } else {
                            stackRefInternalName = null;
                        }
                        super.visitVarInsn(opcode, varIndex);
                    }

                    @Override
                    public void visitTypeInsn(int opcode, String type) {
                        insnCount++;
                        if (opcode == Opcodes.CHECKCAST) {
                            stackRefInternalName = type;
                        } else if (opcode == Opcodes.ANEWARRAY) {
                            stackRefInternalName =
                                    type.startsWith("[") ? "[" + type : "[L" + type + ";";
                        } else {
                            stackRefInternalName = null;
                        }
                        super.visitTypeInsn(opcode, type);
                    }

                    @Override
                    public void visitFieldInsn(
                            int opcode, String owner, String name, String descriptor) {
                        insnCount++;
                        if (opcode == Opcodes.GETFIELD || opcode == Opcodes.GETSTATIC) {
                            stackRefInternalName =
                                    JvmNominalTypes.internalNameOfDescriptor(descriptor);
                        } else {
                            stackRefInternalName = null;
                        }
                        super.visitFieldInsn(opcode, owner, name, descriptor);
                    }

                    @Override
                    public void visitMethodInsn(
                            int opcode,
                            String owner,
                            String name,
                            String descriptor,
                            boolean isInterface) {
                        insnCount++;
                        int paren = descriptor.indexOf(')');
                        stackRefInternalName =
                                paren >= 0
                                        ? JvmNominalTypes.internalNameOfDescriptor(
                                                descriptor.substring(paren + 1))
                                        : null;
                        super.visitMethodInsn(opcode, owner, name, descriptor, isInterface);
                    }

                    @Override
                    public void visitInvokeDynamicInsn(
                            String name,
                            String descriptor,
                            org.objectweb.asm.Handle bootstrapMethodHandle,
                            Object... bootstrapMethodArguments) {
                        insnCount++;
                        int paren = descriptor.indexOf(')');
                        stackRefInternalName =
                                paren >= 0
                                        ? JvmNominalTypes.internalNameOfDescriptor(
                                                descriptor.substring(paren + 1))
                                        : null;
                        super.visitInvokeDynamicInsn(
                                name, descriptor, bootstrapMethodHandle, bootstrapMethodArguments);
                    }

                    @Override
                    public void visitJumpInsn(int opcode, Label label) {
                        insnCount++;
                        checkedNonNullVars.clear();
                        stackRefInternalName = null;
                        blockSlotRefNames.clear();
                        super.visitJumpInsn(opcode, label);
                    }

                    @Override
                    public void visitLdcInsn(Object value) {
                        insnCount++;
                        if (value instanceof String) {
                            stackRefInternalName = "java/lang/String";
                        } else if (value instanceof org.objectweb.asm.Type t
                                && t.getSort() == org.objectweb.asm.Type.OBJECT) {
                            stackRefInternalName = "java/lang/Class";
                        } else {
                            stackRefInternalName = null;
                        }
                        super.visitLdcInsn(value);
                    }

                    @Override
                    public void visitIincInsn(int varIndex, int increment) {
                        insnCount++;
                        super.visitIincInsn(varIndex, increment);
                    }

                    @Override
                    public void visitTableSwitchInsn(int min, int max, Label dflt, Label... lbls) {
                        insnCount++;
                        checkedNonNullVars.clear();
                        stackRefInternalName = null;
                        blockSlotRefNames.clear();
                        super.visitTableSwitchInsn(min, max, dflt, lbls);
                    }

                    @Override
                    public void visitLookupSwitchInsn(Label dflt, int[] keys, Label[] labels) {
                        insnCount++;
                        checkedNonNullVars.clear();
                        stackRefInternalName = null;
                        blockSlotRefNames.clear();
                        super.visitLookupSwitchInsn(dflt, keys, labels);
                    }

                    @Override
                    public void visitMultiANewArrayInsn(String descriptor, int numDimensions) {
                        insnCount++;
                        stackRefInternalName = descriptor;
                        super.visitMultiANewArrayInsn(descriptor, numDimensions);
                    }

                    @Override
                    public void visitTryCatchBlock(
                            Label start, Label end, Label handler, String type) {
                        stackRefInternalName = null;
                        blockSlotRefNames.clear();
                        super.visitTryCatchBlock(start, end, handler, type);
                    }
                };
        this.insnCount = 0;
        this.methodOwnerId = ownerId;
        this.nsLocal = ns;
        this.frameNs = ns;
        this.nextLocal = firstFreeLocal;
        this.currentLine = -1;
        this.activeLineOverride = 0;
        this.deferred = new ArrayList<>();
        this.slots = new HashMap<>();
        this.definedSlots = new HashMap<>();
        this.preallocatedSlots = null;
        this.initializedSlots.clear();
        this.stackKind = PrimitiveKind.NONE;
        this.methodReturnKind = PrimitiveKind.NONE;
        this.methodReturnRefDesc = "Ljava/lang/Object;";
        this.stackRefInternalName = null;
        this.persistentSlotRefNames.clear();
        this.blockSlotRefNames.clear();
        this.immutableVarRefNames.clear();
        this.capturedVariables = captured != null ? captured : List.of();
        this.capturedLocal = -1;
        this.staticTarget = -1;
        this.selfLocal = HirEmitter.SELF;
        this.thizLocal = 1;
        this.currentWriter = null;
        this.currentMethodName = null;
        this.methodClass = null;
        this.methodInterface = null;
        this.constructorClass = null;
        this.tailLoop = null;
        this.typedThisLocal = -1;
        this.loopTargets.clear();
        this.activeFinallies.clear();
        this.nonNegativeVars.clear();
        this.checkedNonNullVars.clear();
        this.emittingLineLabel = false;
        java.util.Arrays.fill(this.freeTempCounts, 0);
        this.cacheNameReads = false;
        this.lazyFrameNs = false;
    }

    void finish() {
        for (int i = 0; i < deferred.size(); i++) {
            checkedNonNullVars.clear();
            stackRefInternalName = null;
            blockSlotRefNames.clear();
            deferred.get(i).run();
        }
        if (onFinishDebug != null) {
            onFinishDebug.run();
            onFinishDebug = null;
        }
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        mv = null;
    }

    void restoreNextLocal(int saved) {
        this.nextLocal = saved;
        for (int cat = 0; cat < freeTemps.length; cat++) {
            int keep = 0;
            int n = freeTempCounts[cat];
            int[] arr = freeTemps[cat];
            for (int i = 0; i < n; i++) {
                if (arr[i] < saved) {
                    arr[keep++] = arr[i];
                }
            }
            freeTempCounts[cat] = keep;
        }
    }

    int newLocal() {
        return nextLocal++;
    }

    int newLocal(PrimitiveKind kind) {
        int slot = nextLocal;
        nextLocal += kind.slots();
        return slot;
    }

    int acquireTemp() {
        return acquireTemp(PrimitiveKind.NONE);
    }

    int acquireTemp(PrimitiveKind kind) {
        int cat = slotCategory(kind);
        int count = freeTempCounts[cat];
        if (count > 0) {
            freeTempCounts[cat] = count - 1;
            return freeTemps[cat][count - 1];
        }
        return newLocal(kind);
    }

    void releaseTemp(int slot) {
        releaseTemp(slot, PrimitiveKind.NONE);
    }

    void releaseTemp(int slot, PrimitiveKind kind) {
        int cat = slotCategory(kind);
        int count = freeTempCounts[cat];
        if (count == freeTemps[cat].length) {
            freeTemps[cat] = java.util.Arrays.copyOf(freeTemps[cat], count * 2);
        }
        freeTemps[cat][count] = slot;
        freeTempCounts[cat] = count + 1;
    }

    private static int slotCategory(PrimitiveKind kind) {
        return switch (kind) {
            case BYTE, SHORT, INT, BOOL, CHAR -> 0;
            case FLOAT -> 1;
            case NONE -> 2;
            case LONG -> 3;
            case DOUBLE -> 4;
        };
    }

    void visitDebugLabel(Label label) {
        emittingLineLabel = true;
        try {
            mv.visitLabel(label);
        } finally {
            emittingLineLabel = false;
        }
    }

    void line(int lineNumber) {
        emitRawLine(activeLineOverride > 0 ? activeLineOverride : lineNumber);
    }

    void emitRawLine(int lineNumber) {
        if (lineNumber > 0 && lineNumber != currentLine) {
            currentLine = lineNumber;
            Label label = new Label();
            emittingLineLabel = true;
            try {
                mv.visitLabel(label);
            } finally {
                emittingLineLabel = false;
            }
            mv.visitLineNumber(lineNumber, label);
        }
    }

    void beginTailLoop(int[] paramSlots, int maskSlot) {
        tailLoop = new TailLoop(new Label(), paramSlots, maskSlot);
        mv.visitLabel(tailLoop.head());
    }
}
