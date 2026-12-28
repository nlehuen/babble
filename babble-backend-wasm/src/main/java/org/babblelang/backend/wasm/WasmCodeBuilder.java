package org.babblelang.backend.wasm;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.babblelang.common.SourceSpan;
import org.babblelang.common.TestOnly;

/**
 * Fluent builder for WebAssembly 3.0 function bodies and constant expressions ({@code BIP025-I0}).
 */
public final class WasmCodeBuilder {
    /**
     * Source-location mark attached to an instruction index in this function body ({@code
     * BIP062-D9}).
     */
    public record SourceMark(int instrIndex, SourceSpan span) {}

    private final List<WasmInstr> instructions = new ArrayList<>();
    private List<SourceMark> sourceMarks;

    /**
     * {@code -1} while the next instruction is reachable; otherwise the depth of blocks opened
     * since the last unconditional transfer ({@code unreachable}, {@code return}, {@code br},
     * {@code br_table}, {@code throw}, {@code throw_ref}, {@code return_call}, {@code
     * return_call_ref}), whose instructions are dead and not recorded ({@code BIP071-D7}).
     */
    private int deadDepth = -1;

    /**
     * What a builder may know about the function it builds: the declared type of each local and the
     * module's subtype relation, so that casts a local's type already guarantees are dropped
     * ({@code BIP071-D11}).
     */
    public interface TypeOracle {
        /** The declared type of local {@code idx}, or {@code null} when unknown. */
        WasmValType localType(int idx);

        /** Whether heap type {@code sub} is {@code sup} or one of its subtypes. */
        boolean isSubtype(int sub, int sup);

        /** The declared type of field {@code field} of struct {@code struct}, or {@code null}. */
        WasmValType fieldType(int struct, int field);

        /**
         * The single result type of function {@code funcIndex}, or {@code null} when it has none,
         * several, or is not known yet ({@code BIP071-D13}).
         */
        WasmValType callResultType(int funcIndex);

        /** The declared type of global {@code globalIndex}, or {@code null} ({@code BIP073-D9}). */
        WasmValType globalType(int globalIndex);
    }

    private TypeOracle oracle;

    void setTypeOracle(TypeOracle oracle) {
        this.oracle = oracle;
    }

    public List<WasmInstr> build() {
        return List.copyOf(instructions);
    }

    /** Zero-copy unmodifiable view of the recorded instructions for read-only backend passes. */
    List<WasmInstr> instructionsView() {
        return Collections.unmodifiableList(instructions);
    }

    public int size() {
        return instructions.size();
    }

    /** Records a source-location mark at the next emitted instruction index. */
    public WasmCodeBuilder mark(SourceSpan span) {
        if (span != null && span.hasLocation() && deadDepth < 0) {
            if (sourceMarks == null) {
                sourceMarks = new ArrayList<>();
            }
            int idx = instructions.size();
            if (!sourceMarks.isEmpty()
                    && sourceMarks.get(sourceMarks.size() - 1).instrIndex() == idx) {
                sourceMarks.set(sourceMarks.size() - 1, new SourceMark(idx, span));
            } else {
                sourceMarks.add(new SourceMark(idx, span));
            }
        }
        return this;
    }

    /** Returns recorded source marks in instruction-index order (empty when none recorded). */
    public List<SourceMark> sourceMarks() {
        return sourceMarks != null ? Collections.unmodifiableList(sourceMarks) : List.of();
    }

    /**
     * Appends {@code instr}, with two peepholes that never change what the function computes
     * ({@code BIP071-D7}): code after an unconditional transfer is dropped up to the {@code else}
     * or {@code end} that makes the next instruction reachable again, a {@code drop} right after a
     * {@code local.tee} turns the tee into a {@code local.set}, and a {@code drop} right after an
     * instruction that only pushes a value ({@code local.get}, {@code global.get}, a constant or
     * {@code ref.null}) removes both.
     */
    public WasmCodeBuilder add(WasmInstr instr) {
        if (deadDepth >= 0) {
            if (instr instanceof WasmInstr.Block || instr instanceof WasmInstr.TryTable) {
                deadDepth++;
                return this;
            }
            boolean end = isSimple(instr, WasmInstr.SimpleOp.END);
            boolean otherwise = isSimple(instr, WasmInstr.SimpleOp.ELSE);
            if (!end && !otherwise) {
                return this;
            }
            if (deadDepth > 0) {
                if (end) {
                    deadDepth--;
                }
                return this;
            }
            deadDepth = -1;
        }
        if (instr instanceof WasmInstr.RefTypeOp op && !markedAt(instructions.size())) {
            WasmValType.Ref known = localRefTypeOnTop();
            if (known != null
                    && known.heapType() instanceof WasmValType.HeapType.Indexed have
                    && op.heapType() instanceof WasmValType.HeapType.Indexed want
                    && oracle.isSubtype(have.typeIndex(), want.typeIndex())) {
                return addKnownRefTypeOp(op.kind(), known.nullable());
            }
        }
        if (isSimple(instr, WasmInstr.SimpleOp.REF_AS_NON_NULL) && !markedAt(instructions.size())) {
            WasmValType.Ref known = localRefTypeOnTop();
            if (known != null && !known.nullable()) {
                return this;
            }
        }
        if (derefsTop(instr)
                && !instructions.isEmpty()
                && isSimple(
                        instructions.get(instructions.size() - 1),
                        WasmInstr.SimpleOp.REF_AS_NON_NULL)
                && !markedAt(instructions.size() - 1)
                && !markedAt(instructions.size())) {
            // struct.get and array.len trap on null themselves (BIP071-D11).
            instructions.remove(instructions.size() - 1);
        }
        if (isSimple(instr, WasmInstr.SimpleOp.DROP)
                && !instructions.isEmpty()
                && instructions.get(instructions.size() - 1) instanceof WasmInstr.Idx tee
                && tee.op() == WasmInstr.IdxOp.LOCAL_TEE
                && !markedAt(instructions.size())) {
            instructions.set(
                    instructions.size() - 1,
                    new WasmInstr.Idx(WasmInstr.IdxOp.LOCAL_SET, tee.index()));
            return this;
        }
        if (isSimple(instr, WasmInstr.SimpleOp.DROP)
                && !instructions.isEmpty()
                && onlyPushes(instructions.get(instructions.size() - 1))
                && !markedAt(instructions.size() - 1)
                && !markedAt(instructions.size())) {
            instructions.remove(instructions.size() - 1);
            return this;
        }
        instructions.add(instr);
        if (endsReachability(instr)) {
            deadDepth = 0;
        }
        return this;
    }

    /**
     * The static reference type of the value the last instruction pushed, when it is a {@code
     * local.get}, {@code local.tee}, {@code global.get}, {@code struct.get}, {@code call}, or a
     * non-null {@code struct.new*} / {@code array.new*} allocation ({@code BIP071-D11}, {@code
     * BIP073-D9}).
     */
    private WasmValType.Ref localRefTypeOnTop() {
        if (oracle == null || instructions.isEmpty()) {
            return null;
        }
        WasmValType t =
                switch (instructions.get(instructions.size() - 1)) {
                    case WasmInstr.Idx get
                            when get.op() == WasmInstr.IdxOp.LOCAL_GET
                                    || get.op() == WasmInstr.IdxOp.LOCAL_TEE ->
                            oracle.localType(get.index());
                    case WasmInstr.Idx gget when gget.op() == WasmInstr.IdxOp.GLOBAL_GET ->
                            oracle.globalType(gget.index());
                    case WasmInstr.Idx alloc
                            when alloc.op() == WasmInstr.IdxOp.STRUCT_NEW
                                    || alloc.op() == WasmInstr.IdxOp.STRUCT_NEW_DEFAULT
                                    || alloc.op() == WasmInstr.IdxOp.ARRAY_NEW
                                    || alloc.op() == WasmInstr.IdxOp.ARRAY_NEW_DEFAULT ->
                            WasmValType.ref(alloc.index());
                    case WasmInstr.Idx2 get when get.op() == WasmInstr.Idx2Op.STRUCT_GET ->
                            oracle.fieldType(get.index1(), get.index2());
                    case WasmInstr.Idx2 alloc
                            when alloc.op() == WasmInstr.Idx2Op.ARRAY_NEW_FIXED
                                    || alloc.op() == WasmInstr.Idx2Op.ARRAY_NEW_DATA ->
                            WasmValType.ref(alloc.index1());
                    case WasmInstr.Idx call when call.op() == WasmInstr.IdxOp.CALL ->
                            oracle.callResultType(call.index());
                    default -> null;
                };
        return t instanceof WasmValType.Ref r ? r : null;
    }

    /**
     * Emits what a {@code ref.test} or {@code ref.cast} reduces to when the operand's static type
     * is already a subtype of the target: only the null check, if any, remains.
     */
    private WasmCodeBuilder addKnownRefTypeOp(WasmInstr.RefTypeOpKind kind, boolean nullable) {
        return switch (kind) {
            case REF_CAST_NULL -> this;
            case REF_CAST -> nullable ? op(WasmInstr.SimpleOp.REF_AS_NON_NULL) : this;
            case REF_TEST_NULL -> drop().i32Const(1);
            case REF_TEST ->
                    nullable
                            ? op(WasmInstr.SimpleOp.REF_IS_NULL).op(WasmInstr.SimpleOp.I32_EQZ)
                            : drop().i32Const(1);
        };
    }

    private static boolean derefsTop(WasmInstr instr) {
        return switch (instr) {
            case WasmInstr.Idx2 i ->
                    i.op() == WasmInstr.Idx2Op.STRUCT_GET
                            || i.op() == WasmInstr.Idx2Op.STRUCT_GET_S
                            || i.op() == WasmInstr.Idx2Op.STRUCT_GET_U;
            case WasmInstr.Simple s -> s.op() == WasmInstr.SimpleOp.ARRAY_LEN;
            default -> false;
        };
    }

    private static boolean isSimple(WasmInstr instr, WasmInstr.SimpleOp op) {
        return instr instanceof WasmInstr.Simple s && s.op() == op;
    }

    private static boolean onlyPushes(WasmInstr instr) {
        return switch (instr) {
            case WasmInstr.Idx i ->
                    i.op() == WasmInstr.IdxOp.LOCAL_GET || i.op() == WasmInstr.IdxOp.GLOBAL_GET;
            case WasmInstr.I32Const ignored -> true;
            case WasmInstr.I64Const ignored -> true;
            case WasmInstr.F32Const ignored -> true;
            case WasmInstr.F64Const ignored -> true;
            case WasmInstr.V128Const ignored -> true;
            case WasmInstr.RefNull ignored -> true;
            default -> false;
        };
    }

    private static boolean endsReachability(WasmInstr instr) {
        return switch (instr) {
            case WasmInstr.Simple s ->
                    s.op() == WasmInstr.SimpleOp.UNREACHABLE
                            || s.op() == WasmInstr.SimpleOp.RETURN
                            || s.op() == WasmInstr.SimpleOp.THROW_REF;
            case WasmInstr.Idx i ->
                    i.op() == WasmInstr.IdxOp.BR
                            || i.op() == WasmInstr.IdxOp.THROW
                            || i.op() == WasmInstr.IdxOp.RETURN_CALL
                            || i.op() == WasmInstr.IdxOp.RETURN_CALL_REF;
            case WasmInstr.BrTable ignored -> true;
            default -> false;
        };
    }

    /** Calls {@code action} with the index of every local an instruction reads or writes. */
    void forEachLocalIndex(java.util.function.IntConsumer action) {
        for (WasmInstr instr : instructions) {
            if (instr instanceof WasmInstr.Idx i
                    && i.op().idxKind() == WasmInstr.IdxOp.IdxKind.LOCAL) {
                action.accept(i.index());
            }
        }
    }

    /** Rewrites every local index through {@code map}. */
    void remapLocals(java.util.function.IntUnaryOperator map) {
        for (int k = 0; k < instructions.size(); k++) {
            if (instructions.get(k) instanceof WasmInstr.Idx i
                    && i.op().idxKind() == WasmInstr.IdxOp.IdxKind.LOCAL) {
                instructions.set(k, new WasmInstr.Idx(i.op(), map.applyAsInt(i.index())));
            }
        }
    }

    /** Whether no instructions have been emitted into this code builder yet. */
    public boolean isEmpty() {
        return instructions.isEmpty();
    }

    /** Visits every emitted instruction in order ({@code BIP073-D11}). */
    void forEachInstruction(java.util.function.Consumer<WasmInstr> action) {
        for (WasmInstr instr : instructions) {
            action.accept(instr);
        }
    }

    /**
     * Rewrites every function, global, memory, and data-segment index ({@code BIP073-D11}, {@code
     * BIP089-D1}, {@code BIP092-D11}).
     */
    void remapFuncsGlobalsAndMemories(
            java.util.function.IntUnaryOperator funcMap,
            java.util.function.IntUnaryOperator globalMap,
            java.util.function.IntUnaryOperator memMap) {
        remapFuncsGlobalsMemoriesAndData(funcMap, globalMap, memMap, idx -> idx);
    }

    void remapFuncsGlobalsMemoriesAndData(
            java.util.function.IntUnaryOperator funcMap,
            java.util.function.IntUnaryOperator globalMap,
            java.util.function.IntUnaryOperator memMap,
            java.util.function.IntUnaryOperator dataMap) {
        for (int k = 0; k < instructions.size(); k++) {
            WasmInstr cur = instructions.get(k);
            if (cur instanceof WasmInstr.Idx i) {
                WasmInstr.IdxOp.IdxKind kind = i.op().idxKind();
                if (kind == WasmInstr.IdxOp.IdxKind.FUNC) {
                    instructions.set(k, new WasmInstr.Idx(i.op(), funcMap.applyAsInt(i.index())));
                } else if (kind == WasmInstr.IdxOp.IdxKind.GLOBAL) {
                    instructions.set(k, new WasmInstr.Idx(i.op(), globalMap.applyAsInt(i.index())));
                } else if (kind == WasmInstr.IdxOp.IdxKind.MEMORY) {
                    instructions.set(k, new WasmInstr.Idx(i.op(), memMap.applyAsInt(i.index())));
                } else if (kind == WasmInstr.IdxOp.IdxKind.DATA) {
                    instructions.set(k, new WasmInstr.Idx(i.op(), dataMap.applyAsInt(i.index())));
                }
            } else if (cur instanceof WasmInstr.Idx2 i2) {
                if (i2.op() == WasmInstr.Idx2Op.MEMORY_COPY) {
                    instructions.set(
                            k,
                            new WasmInstr.Idx2(
                                    i2.op(),
                                    memMap.applyAsInt(i2.index1()),
                                    memMap.applyAsInt(i2.index2())));
                } else if (i2.op() == WasmInstr.Idx2Op.MEMORY_INIT) {
                    instructions.set(
                            k,
                            new WasmInstr.Idx2(
                                    i2.op(),
                                    dataMap.applyAsInt(i2.index1()),
                                    memMap.applyAsInt(i2.index2())));
                } else if (i2.op() == WasmInstr.Idx2Op.ARRAY_NEW_DATA) {
                    instructions.set(
                            k,
                            new WasmInstr.Idx2(
                                    i2.op(), i2.index1(), dataMap.applyAsInt(i2.index2())));
                }
            } else if (cur instanceof WasmInstr.MemOp m) {
                int mapped = memMap.applyAsInt(m.memArg().memoryIndex());
                if (mapped != m.memArg().memoryIndex()) {
                    instructions.set(
                            k,
                            new WasmInstr.MemOp(
                                    m.op(),
                                    new WasmInstr.MemArg(
                                            m.memArg().alignLog2(), m.memArg().offset(), mapped)));
                }
            }
        }
    }

    /** Whether a source mark points at instruction {@code index}. */
    private boolean markedAt(int index) {
        return sourceMarks != null
                && !sourceMarks.isEmpty()
                && sourceMarks.get(sourceMarks.size() - 1).instrIndex() == index;
    }

    public WasmCodeBuilder op(WasmInstr.SimpleOp op) {
        return add(new WasmInstr.Simple(op));
    }

    // ---------------------------------------------------------------- control flow

    public WasmCodeBuilder unreachable() {
        return op(WasmInstr.SimpleOp.UNREACHABLE);
    }

    public WasmCodeBuilder nop() {
        return op(WasmInstr.SimpleOp.NOP);
    }

    public WasmCodeBuilder block() {
        return add(new WasmInstr.Block(WasmInstr.BlockKind.BLOCK, WasmInstr.BlockType.EMPTY));
    }

    public WasmCodeBuilder block(WasmValType result) {
        return add(new WasmInstr.Block(WasmInstr.BlockKind.BLOCK, WasmInstr.BlockType.of(result)));
    }

    public WasmCodeBuilder blockType(int funcTypeIdx) {
        return add(
                new WasmInstr.Block(
                        WasmInstr.BlockKind.BLOCK, new WasmInstr.BlockType.TypeIdx(funcTypeIdx)));
    }

    public WasmCodeBuilder loop() {
        return add(new WasmInstr.Block(WasmInstr.BlockKind.LOOP, WasmInstr.BlockType.EMPTY));
    }

    public WasmCodeBuilder loop(WasmValType result) {
        return add(new WasmInstr.Block(WasmInstr.BlockKind.LOOP, WasmInstr.BlockType.of(result)));
    }

    public WasmCodeBuilder if_() {
        return add(new WasmInstr.Block(WasmInstr.BlockKind.IF, WasmInstr.BlockType.EMPTY));
    }

    public WasmCodeBuilder if_(WasmValType result) {
        return add(new WasmInstr.Block(WasmInstr.BlockKind.IF, WasmInstr.BlockType.of(result)));
    }

    public WasmCodeBuilder else_() {
        return op(WasmInstr.SimpleOp.ELSE);
    }

    public WasmCodeBuilder end() {
        return op(WasmInstr.SimpleOp.END);
    }

    public WasmCodeBuilder br(int label) {
        return add(new WasmInstr.Idx(WasmInstr.IdxOp.BR, label));
    }

    public WasmCodeBuilder brIf(int label) {
        return add(new WasmInstr.Idx(WasmInstr.IdxOp.BR_IF, label));
    }

    public WasmCodeBuilder brTable(List<Integer> labels, int defaultLabel) {
        return add(new WasmInstr.BrTable(labels, defaultLabel));
    }

    public WasmCodeBuilder return_() {
        return op(WasmInstr.SimpleOp.RETURN);
    }

    public WasmCodeBuilder call(int funcIdx) {
        return add(new WasmInstr.Idx(WasmInstr.IdxOp.CALL, funcIdx));
    }

    public WasmCodeBuilder returnCall(int funcIdx) {
        return add(new WasmInstr.Idx(WasmInstr.IdxOp.RETURN_CALL, funcIdx));
    }

    public WasmCodeBuilder callRef(int typeIdx) {
        return add(new WasmInstr.Idx(WasmInstr.IdxOp.CALL_REF, typeIdx));
    }

    public WasmCodeBuilder returnCallRef(int typeIdx) {
        return add(new WasmInstr.Idx(WasmInstr.IdxOp.RETURN_CALL_REF, typeIdx));
    }

    public WasmCodeBuilder throw_(int tagIdx) {
        return add(new WasmInstr.Idx(WasmInstr.IdxOp.THROW, tagIdx));
    }

    public WasmCodeBuilder throwRef() {
        return op(WasmInstr.SimpleOp.THROW_REF);
    }

    @TestOnly
    public WasmCodeBuilder tryTable(WasmValType result, List<WasmInstr.CatchClause> catches) {
        return add(new WasmInstr.TryTable(WasmInstr.BlockType.of(result), catches));
    }

    public WasmCodeBuilder tryTableType(int funcTypeIdx, List<WasmInstr.CatchClause> catches) {
        return add(new WasmInstr.TryTable(new WasmInstr.BlockType.TypeIdx(funcTypeIdx), catches));
    }

    public WasmCodeBuilder tryTable(List<WasmInstr.CatchClause> catches) {
        return add(new WasmInstr.TryTable(WasmInstr.BlockType.EMPTY, catches));
    }

    // ---------------------------------------------------------------- parametric, locals, globals

    public WasmCodeBuilder drop() {
        return op(WasmInstr.SimpleOp.DROP);
    }

    public WasmCodeBuilder select() {
        return op(WasmInstr.SimpleOp.SELECT);
    }

    public WasmCodeBuilder select(WasmValType type) {
        return add(new WasmInstr.SelectTyped(type));
    }

    public WasmCodeBuilder localGet(int idx) {
        return add(new WasmInstr.Idx(WasmInstr.IdxOp.LOCAL_GET, idx));
    }

    public WasmCodeBuilder localSet(int idx) {
        return add(new WasmInstr.Idx(WasmInstr.IdxOp.LOCAL_SET, idx));
    }

    public WasmCodeBuilder localTee(int idx) {
        return add(new WasmInstr.Idx(WasmInstr.IdxOp.LOCAL_TEE, idx));
    }

    public WasmCodeBuilder globalGet(int idx) {
        return add(new WasmInstr.Idx(WasmInstr.IdxOp.GLOBAL_GET, idx));
    }

    public WasmCodeBuilder globalSet(int idx) {
        return add(new WasmInstr.Idx(WasmInstr.IdxOp.GLOBAL_SET, idx));
    }

    // ---------------------------------------------------------------- constants

    public WasmCodeBuilder i32Const(int v) {
        return add(new WasmInstr.I32Const(v));
    }

    public WasmCodeBuilder i64Const(long v) {
        return add(new WasmInstr.I64Const(v));
    }

    public WasmCodeBuilder f32Const(float v) {
        return add(new WasmInstr.F32Const(v));
    }

    public WasmCodeBuilder f64Const(double v) {
        return add(new WasmInstr.F64Const(v));
    }

    // ---------------------------------------------------------------- references & WasmGC

    public WasmCodeBuilder refNull(WasmValType.HeapType ht) {
        return add(new WasmInstr.RefNull(ht));
    }

    public WasmCodeBuilder refNull(int typeIdx) {
        return add(new WasmInstr.RefNull(new WasmValType.HeapType.Indexed(typeIdx)));
    }

    public WasmCodeBuilder refIsNull() {
        return op(WasmInstr.SimpleOp.REF_IS_NULL);
    }

    public WasmCodeBuilder refFunc(int funcIdx) {
        return add(new WasmInstr.Idx(WasmInstr.IdxOp.REF_FUNC, funcIdx));
    }

    public WasmCodeBuilder refEq() {
        return op(WasmInstr.SimpleOp.REF_EQ);
    }

    public WasmCodeBuilder refAsNonNull() {
        return op(WasmInstr.SimpleOp.REF_AS_NON_NULL);
    }

    public WasmCodeBuilder brOnNull(int label) {
        return add(new WasmInstr.Idx(WasmInstr.IdxOp.BR_ON_NULL, label));
    }

    public WasmCodeBuilder brOnNonNull(int label) {
        return add(new WasmInstr.Idx(WasmInstr.IdxOp.BR_ON_NON_NULL, label));
    }

    public WasmCodeBuilder brOnCast(
            int label, boolean srcNullable, boolean dstNullable, int srcTypeIdx, int dstTypeIdx) {
        return add(
                new WasmInstr.BrOnCast(
                        false,
                        label,
                        srcNullable,
                        dstNullable,
                        new WasmValType.HeapType.Indexed(srcTypeIdx),
                        new WasmValType.HeapType.Indexed(dstTypeIdx)));
    }

    public WasmCodeBuilder brOnCastFail(
            int label, boolean srcNullable, boolean dstNullable, int srcTypeIdx, int dstTypeIdx) {
        return add(
                new WasmInstr.BrOnCast(
                        true,
                        label,
                        srcNullable,
                        dstNullable,
                        new WasmValType.HeapType.Indexed(srcTypeIdx),
                        new WasmValType.HeapType.Indexed(dstTypeIdx)));
    }

    public WasmCodeBuilder structNew(int typeIdx) {
        return add(new WasmInstr.Idx(WasmInstr.IdxOp.STRUCT_NEW, typeIdx));
    }

    public WasmCodeBuilder structNewDefault(int typeIdx) {
        return add(new WasmInstr.Idx(WasmInstr.IdxOp.STRUCT_NEW_DEFAULT, typeIdx));
    }

    public WasmCodeBuilder structGet(int typeIdx, int fieldIdx) {
        return add(new WasmInstr.Idx2(WasmInstr.Idx2Op.STRUCT_GET, typeIdx, fieldIdx));
    }

    public WasmCodeBuilder structGetS(int typeIdx, int fieldIdx) {
        return add(new WasmInstr.Idx2(WasmInstr.Idx2Op.STRUCT_GET_S, typeIdx, fieldIdx));
    }

    public WasmCodeBuilder structGetU(int typeIdx, int fieldIdx) {
        return add(new WasmInstr.Idx2(WasmInstr.Idx2Op.STRUCT_GET_U, typeIdx, fieldIdx));
    }

    public WasmCodeBuilder structSet(int typeIdx, int fieldIdx) {
        return add(new WasmInstr.Idx2(WasmInstr.Idx2Op.STRUCT_SET, typeIdx, fieldIdx));
    }

    public WasmCodeBuilder arrayNew(int typeIdx) {
        return add(new WasmInstr.Idx(WasmInstr.IdxOp.ARRAY_NEW, typeIdx));
    }

    public WasmCodeBuilder arrayNewDefault(int typeIdx) {
        return add(new WasmInstr.Idx(WasmInstr.IdxOp.ARRAY_NEW_DEFAULT, typeIdx));
    }

    public WasmCodeBuilder arrayNewFixed(int typeIdx, int count) {
        return add(new WasmInstr.Idx2(WasmInstr.Idx2Op.ARRAY_NEW_FIXED, typeIdx, count));
    }

    public WasmCodeBuilder arrayNewData(int typeIdx, int dataIdx) {
        return add(new WasmInstr.Idx2(WasmInstr.Idx2Op.ARRAY_NEW_DATA, typeIdx, dataIdx));
    }

    public WasmCodeBuilder arrayGet(int typeIdx) {
        return add(new WasmInstr.Idx(WasmInstr.IdxOp.ARRAY_GET, typeIdx));
    }

    public WasmCodeBuilder arrayGetS(int typeIdx) {
        return add(new WasmInstr.Idx(WasmInstr.IdxOp.ARRAY_GET_S, typeIdx));
    }

    public WasmCodeBuilder arrayGetU(int typeIdx) {
        return add(new WasmInstr.Idx(WasmInstr.IdxOp.ARRAY_GET_U, typeIdx));
    }

    public WasmCodeBuilder arraySet(int typeIdx) {
        return add(new WasmInstr.Idx(WasmInstr.IdxOp.ARRAY_SET, typeIdx));
    }

    public WasmCodeBuilder arrayLen() {
        return op(WasmInstr.SimpleOp.ARRAY_LEN);
    }

    public WasmCodeBuilder arrayFill(int typeIdx) {
        return add(new WasmInstr.Idx(WasmInstr.IdxOp.ARRAY_FILL, typeIdx));
    }

    public WasmCodeBuilder arrayCopy(int dstTypeIdx, int srcTypeIdx) {
        return add(new WasmInstr.Idx2(WasmInstr.Idx2Op.ARRAY_COPY, dstTypeIdx, srcTypeIdx));
    }

    public WasmCodeBuilder refTest(int typeIdx) {
        return add(
                new WasmInstr.RefTypeOp(
                        WasmInstr.RefTypeOpKind.REF_TEST,
                        new WasmValType.HeapType.Indexed(typeIdx)));
    }

    public WasmCodeBuilder refTestNull(int typeIdx) {
        return add(
                new WasmInstr.RefTypeOp(
                        WasmInstr.RefTypeOpKind.REF_TEST_NULL,
                        new WasmValType.HeapType.Indexed(typeIdx)));
    }

    public WasmCodeBuilder refCast(int typeIdx) {
        return add(
                new WasmInstr.RefTypeOp(
                        WasmInstr.RefTypeOpKind.REF_CAST,
                        new WasmValType.HeapType.Indexed(typeIdx)));
    }

    public WasmCodeBuilder refCastNull(int typeIdx) {
        return add(
                new WasmInstr.RefTypeOp(
                        WasmInstr.RefTypeOpKind.REF_CAST_NULL,
                        new WasmValType.HeapType.Indexed(typeIdx)));
    }

    public WasmCodeBuilder anyConvertExtern() {
        return op(WasmInstr.SimpleOp.ANY_CONVERT_EXTERN);
    }

    public WasmCodeBuilder externConvertAny() {
        return op(WasmInstr.SimpleOp.EXTERN_CONVERT_ANY);
    }

    // ---------------------------------------------------------------- linear memory, SIMD &
    // atomics

    public WasmCodeBuilder memOp(WasmInstr.MemOpKind op, int alignLog2, int offset, int memIdx) {
        return add(new WasmInstr.MemOp(op, WasmInstr.MemArg.of(alignLog2, offset, memIdx)));
    }

    public WasmCodeBuilder memOp(WasmInstr.MemOpKind op, int alignLog2, int offset) {
        return memOp(op, alignLog2, offset, 0);
    }

    public WasmCodeBuilder memOp(WasmInstr.MemOpKind op, int offset) {
        return memOp(op, op.naturalAlignLog2(), offset, 0);
    }

    public WasmCodeBuilder memOp(WasmInstr.MemOpKind op) {
        return memOp(op, op.naturalAlignLog2(), 0, 0);
    }

    public WasmCodeBuilder i32Load(int offset) {
        return memOp(WasmInstr.MemOpKind.I32_LOAD, 2, offset, 0);
    }

    public WasmCodeBuilder i32Load(int alignLog2, int offset, int memIdx) {
        return memOp(WasmInstr.MemOpKind.I32_LOAD, alignLog2, offset, memIdx);
    }

    public WasmCodeBuilder i64Load(int offset) {
        return memOp(WasmInstr.MemOpKind.I64_LOAD, 3, offset, 0);
    }

    public WasmCodeBuilder i64Load(int alignLog2, int offset, int memIdx) {
        return memOp(WasmInstr.MemOpKind.I64_LOAD, alignLog2, offset, memIdx);
    }

    public WasmCodeBuilder f32Load(int offset) {
        return memOp(WasmInstr.MemOpKind.F32_LOAD, 2, offset, 0);
    }

    public WasmCodeBuilder f64Load(int offset) {
        return memOp(WasmInstr.MemOpKind.F64_LOAD, 3, offset, 0);
    }

    public WasmCodeBuilder i32Load8S(int offset) {
        return memOp(WasmInstr.MemOpKind.I32_LOAD8_S, 0, offset, 0);
    }

    public WasmCodeBuilder i32Load8U(int offset) {
        return memOp(WasmInstr.MemOpKind.I32_LOAD8_U, 0, offset, 0);
    }

    public WasmCodeBuilder i32Load16S(int offset) {
        return memOp(WasmInstr.MemOpKind.I32_LOAD16_S, 1, offset, 0);
    }

    public WasmCodeBuilder i32Load16U(int offset) {
        return memOp(WasmInstr.MemOpKind.I32_LOAD16_U, 1, offset, 0);
    }

    public WasmCodeBuilder i32Store(int offset) {
        return memOp(WasmInstr.MemOpKind.I32_STORE, 2, offset, 0);
    }

    public WasmCodeBuilder i32Store(int alignLog2, int offset, int memIdx) {
        return memOp(WasmInstr.MemOpKind.I32_STORE, alignLog2, offset, memIdx);
    }

    public WasmCodeBuilder i64Store(int offset) {
        return memOp(WasmInstr.MemOpKind.I64_STORE, 3, offset, 0);
    }

    public WasmCodeBuilder i64Store(int alignLog2, int offset, int memIdx) {
        return memOp(WasmInstr.MemOpKind.I64_STORE, alignLog2, offset, memIdx);
    }

    public WasmCodeBuilder f32Store(int offset) {
        return memOp(WasmInstr.MemOpKind.F32_STORE, 2, offset, 0);
    }

    public WasmCodeBuilder f64Store(int offset) {
        return memOp(WasmInstr.MemOpKind.F64_STORE, 3, offset, 0);
    }

    public WasmCodeBuilder i32Store8(int offset) {
        return memOp(WasmInstr.MemOpKind.I32_STORE8, 0, offset, 0);
    }

    public WasmCodeBuilder i32Store16(int offset) {
        return memOp(WasmInstr.MemOpKind.I32_STORE16, 1, offset, 0);
    }

    public WasmCodeBuilder memorySize(int memIdx) {
        return add(new WasmInstr.Idx(WasmInstr.IdxOp.MEMORY_SIZE, memIdx));
    }

    public WasmCodeBuilder memoryGrow(int memIdx) {
        return add(new WasmInstr.Idx(WasmInstr.IdxOp.MEMORY_GROW, memIdx));
    }

    public WasmCodeBuilder memoryFill(int memIdx) {
        return add(new WasmInstr.Idx(WasmInstr.IdxOp.MEMORY_FILL, memIdx));
    }

    public WasmCodeBuilder memoryCopy(int dstMemIdx, int srcMemIdx) {
        return add(new WasmInstr.Idx2(WasmInstr.Idx2Op.MEMORY_COPY, dstMemIdx, srcMemIdx));
    }

    public WasmCodeBuilder memoryInit(int dataIdx, int memIdx) {
        return add(new WasmInstr.Idx2(WasmInstr.Idx2Op.MEMORY_INIT, dataIdx, memIdx));
    }

    public WasmCodeBuilder dataDrop(int dataIdx) {
        return add(new WasmInstr.Idx(WasmInstr.IdxOp.DATA_DROP, dataIdx));
    }

    public WasmCodeBuilder v128Load(int alignLog2, int offset, int memIdx) {
        return memOp(WasmInstr.MemOpKind.V128_LOAD, alignLog2, offset, memIdx);
    }

    public WasmCodeBuilder v128Load(int offset) {
        return memOp(WasmInstr.MemOpKind.V128_LOAD, 4, offset, 0);
    }

    public WasmCodeBuilder v128Store(int alignLog2, int offset, int memIdx) {
        return memOp(WasmInstr.MemOpKind.V128_STORE, alignLog2, offset, memIdx);
    }

    public WasmCodeBuilder v128Store(int offset) {
        return memOp(WasmInstr.MemOpKind.V128_STORE, 4, offset, 0);
    }

    public WasmCodeBuilder v128Const(byte[] bytes) {
        return add(new WasmInstr.V128Const(bytes));
    }

    public WasmCodeBuilder v128Shuffle(byte[] lanes) {
        return add(new WasmInstr.V128Shuffle(lanes));
    }

    public WasmCodeBuilder simdLane(WasmInstr.SimdLaneOp op, int lane) {
        return add(new WasmInstr.SimdLane(op, lane));
    }

    public WasmCodeBuilder atomicFence() {
        return add(new WasmInstr.AtomicFence());
    }
}
