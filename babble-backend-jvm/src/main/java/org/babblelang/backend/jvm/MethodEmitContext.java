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

/**
 * Per-method bytecode emission state passed across {@link HirEmitter} and its specialized
 * sub-emitters, replacing the 23 mutable per-method cursor fields formerly stored directly on
 * {@link HirEmitter} (BIP027-I2, BIP018).
 */
final class MethodEmitContext {
    record LoopTarget(JvmLabel breakLabel, JvmLabel continueLabel, int resultSlot) {}

    record TailLoop(JvmLabel head, int[] paramSlots, int maskSlot) {}

    static final class ActiveFinally {
        final org.babblelang.ir.hir.HirExpr.Try tryNode;
        final Runnable customFinallyAction;
        final int loopDepthAtEntry;
        final boolean hasFinally;
        final List<JvmLabel> rangeStarts = new ArrayList<>();
        final List<JvmLabel> rangeEnds = new ArrayList<>();
        JvmLabel currentStart;
        int currentStartInsn;

        ActiveFinally(
                org.babblelang.ir.hir.HirExpr.Try tryNode,
                int loopDepthAtEntry,
                JvmLabel start,
                int startInsn,
                boolean hasFinally) {
            this(tryNode, null, loopDepthAtEntry, start, startInsn, hasFinally);
        }

        ActiveFinally(
                org.babblelang.ir.hir.HirExpr.Try tryNode,
                Runnable customFinallyAction,
                int loopDepthAtEntry,
                JvmLabel start,
                int startInsn,
                boolean hasFinally) {
            this.tryNode = tryNode;
            this.customFinallyAction = customFinallyAction;
            this.loopDepthAtEntry = loopDepthAtEntry;
            this.currentStart = start;
            this.currentStartInsn = startInsn;
            this.hasFinally = hasFinally;
        }

        void splitBefore(JvmCodeWriter mv, int insnCount) {
            if (currentStart != null) {
                if (insnCount > currentStartInsn) {
                    JvmLabel end = new JvmLabel();
                    mv.labelBinding(end);
                    rangeStarts.add(currentStart);
                    rangeEnds.add(end);
                }
                currentStart = null;
            }
        }

        void resumeAfter(JvmCodeWriter mv, int insnCount) {
            currentStart = new JvmLabel();
            currentStartInsn = insnCount;
            mv.labelBinding(currentStart);
        }

        void close(JvmCodeWriter mv, int insnCount) {
            splitBefore(mv, insnCount);
        }
    }

    JvmCodeWriter mv;
    int methodOwnerId;
    int nsLocal;
    int nextLocal;
    int currentLine = -1;
    int insnCount;
    List<Runnable> deferred;
    Map<Integer, Integer> slots;
    Map<Integer, Integer> definedSlots;
    Map<Integer, Integer> preallocatedSlots;
    JvmDeadTensorDonator.Plan deadTensorPlan;
    final Set<Integer> initializedSlots = new HashSet<>();
    static final String NULL_REF = "\0null";

    PrimitiveKind stackKind = PrimitiveKind.NONE;
    org.babblelang.ir.hir.HirFlagSetMeta stackFlagSet;
    PrimitiveKind methodReturnKind = PrimitiveKind.NONE;
    org.babblelang.ir.hir.HirFlagSetMeta methodReturnFlagSet;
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
    JvmClassBuilder currentWriter;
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

    void onControlLabel() {
        checkedNonNullVars.clear();
        stackRefInternalName = null;
        blockSlotRefNames.clear();
    }

    void onAload(int varIndex) {
        String known = persistentSlotRefNames.get(varIndex);
        if (known == null) {
            known = blockSlotRefNames.get(varIndex);
        }
        stackRefInternalName = known;
    }

    void onAstore(int varIndex) {
        if (!persistentSlotRefNames.containsKey(varIndex)) {
            if (stackRefInternalName != null) {
                blockSlotRefNames.put(varIndex, stackRefInternalName);
            } else {
                blockSlotRefNames.remove(varIndex);
            }
        }
        stackRefInternalName = null;
    }

    void onReturnDescriptor(String descriptor) {
        int paren = descriptor.indexOf(')');
        stackRefInternalName =
                paren >= 0
                        ? JvmNominalTypes.internalNameOfDescriptor(descriptor.substring(paren + 1))
                        : null;
    }

    void reset(
            JvmCodeWriter writer, int ownerId, int firstFreeLocal, int ns, List<HirVar> captured) {
        this.mv = writer;
        writer.attachContext(this);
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
        this.deadTensorPlan = null;
        this.initializedSlots.clear();
        this.stackKind = PrimitiveKind.NONE;
        this.stackFlagSet = null;
        this.methodReturnKind = PrimitiveKind.NONE;
        this.methodReturnFlagSet = null;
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
        mv.attachContext(null);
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
            case BYTE, SHORT, FLOAT16, BFLOAT16, INT, BOOL, CHAR -> 0;
            case FLOAT -> 1;
            case NONE -> 2;
            case LONG -> 3;
            case DOUBLE -> 4;
        };
    }

    void visitDebugLabel(JvmLabel label) {
        mv.debugLabelBinding(label);
    }

    void line(int lineNumber) {
        emitRawLine(activeLineOverride > 0 ? activeLineOverride : lineNumber);
    }

    void emitRawLine(int lineNumber) {
        if (lineNumber > 0 && lineNumber != currentLine) {
            currentLine = lineNumber;
            mv.lineNumber(lineNumber);
        }
    }

    void beginTailLoop(int[] paramSlots, int maskSlot) {
        tailLoop = new TailLoop(new JvmLabel(), paramSlots, maskSlot);
        mv.labelBinding(tailLoop.head());
    }
}
