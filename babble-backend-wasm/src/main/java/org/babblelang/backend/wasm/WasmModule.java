package org.babblelang.backend.wasm;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Self-contained WebAssembly 3.0 module IR ({@code BIP025-I0}).
 *
 * <p>Manages Wasm index spaces (types, imported + defined functions, tags, globals, passive data
 * segments, exports, and declarative function references) deterministically so repeated compiles of
 * the same Babble program yield identical {@code .wasm} bytes.
 */
public final class WasmModule {
    public enum ExportKind {
        FUNC(0x00, "func"),
        MEMORY(0x02, "memory"),
        GLOBAL(0x03, "global"),
        TAG(0x04, "tag");

        private final int code;
        private final String wat;

        ExportKind(int code, String wat) {
            this.code = code;
            this.wat = wat;
        }

        public int code() {
            return code;
        }

        public String wat() {
            return wat;
        }
    }

    public record FuncImport(
            int funcIndex, String module, String field, int typeIndex, String debugName) {}

    /** Linear memory limits in 64 KiB pages ({@code BIP089-D3}). */
    public record Limits(int minPages, int maxPages, boolean shared) {
        public Limits {
            if (minPages < 0) {
                throw new IllegalArgumentException("Negative minPages: " + minPages);
            }
            if (maxPages >= 0 && maxPages < minPages) {
                throw new IllegalArgumentException(
                        "maxPages (" + maxPages + ") < minPages (" + minPages + ")");
            }
            if (shared && maxPages < 0) {
                throw new IllegalArgumentException("Shared memory requires explicit maxPages");
            }
        }

        public static Limits unshared(int minPages) {
            return new Limits(minPages, -1, false);
        }

        public static Limits unshared(int minPages, int maxPages) {
            return new Limits(minPages, maxPages, false);
        }

        public static Limits shared(int minPages, int maxPages) {
            return new Limits(minPages, maxPages, true);
        }
    }

    public record MemoryImport(
            int memoryIndex, String module, String field, Limits limits, String debugName) {}

    public record MemoryDef(int memoryIndex, String name, Limits limits) {}

    /** Unified data segment representation (passive or active; {@code BIP089-D3}). */
    public sealed interface DataSegment permits PassiveData, ActiveData {
        byte[] bytes();
    }

    public record PassiveData(byte[] bytes) implements DataSegment {
        public PassiveData {
            bytes = bytes.clone();
        }

        @Override
        public byte[] bytes() {
            return bytes.clone();
        }
    }

    public record ActiveData(int memoryIndex, int offset, byte[] bytes) implements DataSegment {
        public ActiveData {
            if (memoryIndex < 0) {
                throw new IllegalArgumentException("Negative memoryIndex: " + memoryIndex);
            }
            if (offset < 0) {
                throw new IllegalArgumentException("Negative active data offset: " + offset);
            }
            bytes = bytes.clone();
        }

        @Override
        public byte[] bytes() {
            return bytes.clone();
        }
    }

    public record Local(String name, WasmValType type) {
        public Local {
            Objects.requireNonNull(type, "type");
        }
    }

    public static final class FuncDef {
        private int funcIndex;
        private final int typeIndex;
        private final String name;
        private final List<String> paramNames;
        private final List<Local> locals = new ArrayList<>();
        private final WasmCodeBuilder code = new WasmCodeBuilder();
        private final WasmModule owner;

        FuncDef(
                WasmModule owner,
                int funcIndex,
                int typeIndex,
                String name,
                List<String> paramNames) {
            this.owner = owner;
            this.funcIndex = funcIndex;
            this.typeIndex = typeIndex;
            this.name = name;
            this.paramNames = paramNames != null ? List.copyOf(paramNames) : List.of();
            code.setTypeOracle(
                    new WasmCodeBuilder.TypeOracle() {
                        @Override
                        public WasmValType localType(int idx) {
                            return FuncDef.this.localType(idx);
                        }

                        @Override
                        public boolean isSubtype(int sub, int sup) {
                            return owner.isSubtype(sub, sup);
                        }

                        @Override
                        public WasmValType fieldType(int struct, int field) {
                            return owner.fieldType(struct, field);
                        }

                        @Override
                        public WasmValType callResultType(int funcIndex) {
                            return owner.callResultType(funcIndex);
                        }

                        @Override
                        public WasmValType globalType(int globalIndex) {
                            return owner.globalType(globalIndex);
                        }
                    });
        }

        /**
         * The declared type of parameter or local {@code idx}, or {@code null} while the function's
         * type is not committed yet ({@code BIP071-D11}).
         */
        WasmValType localType(int idx) {
            if (idx < 0 || typeIndex >= owner.flatTypes.size()) {
                return null;
            }
            WasmTypeDef.SubType st = owner.flatTypes.get(typeIndex);
            if (st == null || !(st.body() instanceof WasmTypeDef.FuncType ft)) {
                return null;
            }
            int paramCount = ft.params().size();
            if (idx < paramCount) {
                return ft.params().get(idx);
            }
            int local = idx - paramCount;
            return local < locals.size() ? locals.get(local).type() : null;
        }

        public int funcIndex() {
            return funcIndex;
        }

        void setFuncIndex(int funcIndex) {
            this.funcIndex = funcIndex;
        }

        public int typeIndex() {
            return typeIndex;
        }

        public String name() {
            return name;
        }

        public List<String> paramNames() {
            return paramNames;
        }

        public List<Local> locals() {
            return Collections.unmodifiableList(locals);
        }

        public int addLocal(String localName, WasmValType type, int paramCount) {
            int idx = paramCount + locals.size();
            locals.add(new Local(localName, type));
            return idx;
        }

        public WasmCodeBuilder code() {
            return code;
        }

        /**
         * Removes the locals no instruction reads or writes, renumbering the others in order
         * ({@code BIP071-D7}); {@code paramCount} parameters precede the locals.
         */
        void pruneUnusedLocals(int paramCount) {
            boolean[] used = new boolean[locals.size()];
            code.forEachLocalIndex(idx -> {
                if (idx >= paramCount && idx - paramCount < used.length) {
                    used[idx - paramCount] = true;
                }
            });
            int[] newIndex = new int[locals.size()];
            List<Local> kept = new ArrayList<>(locals.size());
            for (int l = 0; l < locals.size(); l++) {
                newIndex[l] = paramCount + kept.size();
                if (used[l]) {
                    kept.add(locals.get(l));
                }
            }
            if (kept.size() == locals.size()) {
                return;
            }
            locals.clear();
            locals.addAll(kept);
            code.remapLocals(idx -> idx < paramCount ? idx : newIndex[idx - paramCount]);
        }
    }

    public record TagDef(int tagIndex, String name, int typeIndex) {}

    public record GlobalDef(
            int globalIndex, String name, WasmValType type, boolean mutable, List<WasmInstr> init) {
        public GlobalDef {
            Objects.requireNonNull(type, "type");
            init = List.copyOf(init);
        }
    }

    public record ExportDef(String name, ExportKind kind, int index) {}

    private String moduleName;
    private final List<WasmTypeDef.RecGroup> recGroups = new ArrayList<>();
    private final List<WasmTypeDef.SubType> flatTypes = new ArrayList<>();
    private final List<FuncImport> funcImports = new ArrayList<>();
    private final List<MemoryImport> memoryImports = new ArrayList<>();
    private final List<MemoryDef> definedMemories = new ArrayList<>();
    private final List<FuncDef> definedFuncs = new ArrayList<>();
    private final List<TagDef> tags = new ArrayList<>();
    private final List<GlobalDef> globals = new ArrayList<>();
    private final List<ExportDef> exports = new ArrayList<>();
    private final List<DataSegment> dataSegments = new ArrayList<>();
    private final Set<Integer> declaredFuncRefs = new LinkedHashSet<>();
    private int startFuncIndex = -1;
    private int userImportCount;
    private int programTypeStart;
    private int programFuncStart;
    private int programGlobalStart;
    private int programTagStart;

    public WasmModule() {}

    public WasmModule(String moduleName) {
        this.moduleName = moduleName;
    }

    public String moduleName() {
        return moduleName;
    }

    public void setModuleName(String moduleName) {
        this.moduleName = moduleName;
    }

    /**
     * Reserves a type index inside a future recursive group (for mutually recursive struct/func
     * types).
     */
    public int reserveTypeIndex() {
        int idx = flatTypes.size();
        flatTypes.add(null);
        return idx;
    }

    /**
     * Commits a recursive group whose subtypes were reserved contiguously starting at the first
     * uncommitted slot.
     */
    public void commitRecGroup(List<WasmTypeDef.SubType> subtypes) {
        if (subtypes == null || subtypes.isEmpty()) {
            throw new IllegalArgumentException("Rec group must not be empty");
        }
        int expected = 0;
        while (expected < flatTypes.size() && flatTypes.get(expected) != null) {
            expected++;
        }
        if (expected + subtypes.size() > flatTypes.size()) {
            throw new IllegalArgumentException("Rec group exceeds reserved type indices");
        }
        for (WasmTypeDef.SubType sub : subtypes) {
            if (sub == null || sub.index() != expected) {
                throw new IllegalArgumentException(
                        "Rec group subtypes must fill reserved indices contiguously starting at "
                                + expected
                                + ", got: "
                                + (sub != null ? sub.index() : "null"));
            }
            if (flatTypes.get(expected) != null) {
                throw new IllegalStateException(
                        "Duplicate Wasm type definition at index: " + expected);
            }
            expected++;
        }
        for (WasmTypeDef.SubType sub : subtypes) {
            flatTypes.set(sub.index(), sub);
        }
        recGroups.add(new WasmTypeDef.RecGroup(subtypes));
    }

    public int addType(String name, boolean isFinal, int superTypeIndex, WasmTypeDef body) {
        for (int i = 0; i < flatTypes.size(); i++) {
            if (flatTypes.get(i) == null) {
                throw new IllegalStateException(
                        "Cannot addType while reserved type index " + i + " is uncommitted");
            }
        }
        int idx = flatTypes.size();
        WasmTypeDef.SubType sub = new WasmTypeDef.SubType(idx, name, isFinal, superTypeIndex, body);
        flatTypes.add(sub);
        recGroups.add(new WasmTypeDef.RecGroup(List.of(sub)));
        return idx;
    }

    public int addFuncType(String name, List<WasmValType> params, List<WasmValType> results) {
        return addType(name, true, -1, new WasmTypeDef.FuncType(params, results));
    }

    public int addStructType(
            String name, boolean isFinal, int superTypeIndex, List<WasmTypeDef.Field> fields) {
        return addType(name, isFinal, superTypeIndex, new WasmTypeDef.StructType(fields));
    }

    /**
     * Appends extra fields to an already-declared {@link WasmTypeDef.StructType} before Phase 2
     * function body emission ({@code BIP089-D12}). Returns the starting field index of the appended
     * fields.
     */
    public int appendStructFields(int structTypeIdx, List<WasmTypeDef.Field> extraFields) {
        WasmTypeDef.SubType existing = flatTypes.get(structTypeIdx);
        if (existing == null || !(existing.body() instanceof WasmTypeDef.StructType st)) {
            throw new IllegalArgumentException(
                    "Type index " + structTypeIdx + " is not a struct type");
        }
        int startIdx = st.fields().size();
        if (extraFields.isEmpty()) {
            return startIdx;
        }
        List<WasmTypeDef.Field> merged = new ArrayList<>(startIdx + extraFields.size());
        merged.addAll(st.fields());
        merged.addAll(extraFields);
        WasmTypeDef.SubType updated =
                new WasmTypeDef.SubType(
                        existing.index(),
                        existing.name(),
                        existing.isFinal(),
                        existing.superTypeIndex(),
                        new WasmTypeDef.StructType(merged));
        flatTypes.set(structTypeIdx, updated);
        for (int g = 0; g < recGroups.size(); g++) {
            WasmTypeDef.RecGroup rg = recGroups.get(g);
            List<WasmTypeDef.SubType> subs = rg.types();
            for (int i = 0; i < subs.size(); i++) {
                if (subs.get(i).index() == structTypeIdx) {
                    List<WasmTypeDef.SubType> newSubs = new ArrayList<>(subs);
                    newSubs.set(i, updated);
                    recGroups.set(g, new WasmTypeDef.RecGroup(newSubs));
                    return startIdx;
                }
            }
        }
        return startIdx;
    }

    public int addArrayType(String name, WasmValType elementType, boolean mutable) {
        return addType(
                name,
                true,
                -1,
                new WasmTypeDef.ArrayType(new WasmTypeDef.Field("elem", elementType, mutable)));
    }

    public int addFuncImport(String module, String field, int typeIndex, String debugName) {
        if (!definedFuncs.isEmpty()) {
            throw new IllegalStateException(
                    "All function imports must be added before defined functions");
        }
        int idx = funcImports.size();
        funcImports.add(new FuncImport(idx, module, field, typeIndex, debugName));
        return idx;
    }

    public int addMemoryImport(String module, String field, Limits limits, String debugName) {
        if (!definedMemories.isEmpty()) {
            throw new IllegalStateException(
                    "All memory imports must be added before defined memories");
        }
        int idx = memoryImports.size();
        memoryImports.add(new MemoryImport(idx, module, field, limits, debugName));
        return idx;
    }

    public int addMemory(String name, Limits limits) {
        int idx = memoryImports.size() + definedMemories.size();
        definedMemories.add(new MemoryDef(idx, name, limits));
        return idx;
    }

    public FuncDef addFunction(String name, int typeIndex) {
        return addFunction(name, typeIndex, List.of());
    }

    /** Removes every defined function's unused locals ({@link FuncDef#pruneUnusedLocals}). */
    public void pruneUnusedLocals() {
        for (FuncDef fn : definedFuncs()) {
            WasmTypeDef.FuncType ft = (WasmTypeDef.FuncType) typeAt(fn.typeIndex()).body();
            fn.pruneUnusedLocals(ft.params().size());
        }
    }

    public FuncDef addFunction(String name, int typeIndex, List<String> paramNames) {
        int idx = funcImports.size() + definedFuncs.size();
        FuncDef fn = new FuncDef(this, idx, typeIndex, name, paramNames);
        definedFuncs.add(fn);
        return fn;
    }

    public int addTag(String name, int typeIndex) {
        int idx = tags.size();
        tags.add(new TagDef(idx, name, typeIndex));
        return idx;
    }

    public int addGlobal(String name, WasmValType type, boolean mutable, List<WasmInstr> init) {
        int idx = globals.size();
        globals.add(new GlobalDef(idx, name, type, mutable, init));
        return idx;
    }

    public void updateGlobalType(int globalIndex, WasmValType type, List<WasmInstr> init) {
        GlobalDef existing = globals.get(globalIndex);
        globals.set(
                globalIndex,
                new GlobalDef(
                        existing.globalIndex(), existing.name(), type, existing.mutable(), init));
    }

    public void addExport(String name, ExportKind kind, int index) {
        exports.add(new ExportDef(name, kind, index));
    }

    public int addPassiveData(byte[] bytes) {
        int idx = dataSegments.size();
        dataSegments.add(new PassiveData(bytes));
        return idx;
    }

    public int addActiveData(int memoryIndex, int offset, byte[] bytes) {
        int idx = dataSegments.size();
        dataSegments.add(new ActiveData(memoryIndex, offset, bytes));
        return idx;
    }

    /**
     * Marks a function index for emission in the declarative element segment (required for {@code
     * ref.func}).
     */
    public void declareFuncRef(int funcIndex) {
        declaredFuncRefs.add(funcIndex);
    }

    public void setStartFunc(int funcIndex) {
        this.startFuncIndex = funcIndex;
    }

    /**
     * Replaces imports, defined functions, globals, exports, declared function refs, and markers
     * with their compacted post-pruning counterparts ({@code BIP073-D11}).
     */
    void applyPruned(
            List<FuncImport> newImports,
            List<MemoryImport> newMemoryImports,
            List<MemoryDef> newDefinedMemories,
            List<FuncDef> newDefined,
            List<GlobalDef> newGlobals,
            List<ExportDef> newExports,
            List<DataSegment> newDataSegments,
            Set<Integer> newDeclaredFuncRefs,
            int newStartFuncIndex,
            int newProgramFuncStart,
            int newProgramGlobalStart) {
        funcImports.clear();
        funcImports.addAll(newImports);
        memoryImports.clear();
        memoryImports.addAll(newMemoryImports);
        definedMemories.clear();
        definedMemories.addAll(newDefinedMemories);
        definedFuncs.clear();
        definedFuncs.addAll(newDefined);
        globals.clear();
        globals.addAll(newGlobals);
        exports.clear();
        exports.addAll(newExports);
        dataSegments.clear();
        dataSegments.addAll(newDataSegments);
        declaredFuncRefs.clear();
        declaredFuncRefs.addAll(newDeclaredFuncRefs);
        startFuncIndex = newStartFuncIndex;
        programFuncStart = newProgramFuncStart;
        programGlobalStart = newProgramGlobalStart;
    }

    /**
     * Marks the end of the program's own {@code wasm:import} functions, which the linker declares
     * before the shared runtime ({@code BIP029} {@code wat module} blocks).
     */
    public void markRuntimeStart() {
        userImportCount = funcImports.size();
    }

    /**
     * Marks the end of the shared runtime prelude: types, functions, globals and tags added from
     * now on are the program's own, or runtime helpers only the program demands ({@code BIP029}
     * {@code wat module} blocks).
     */
    public void markProgramStart() {
        programTypeStart = flatTypes.size();
        programFuncStart = definedFuncs.size();
        programGlobalStart = globals.size();
        programTagStart = tags.size();
    }

    /** Number of leading {@link #funcImports()} the program declares itself. */
    public int userImportCount() {
        return userImportCount;
    }

    /** First type index after the shared runtime prelude. */
    public int programTypeStart() {
        return programTypeStart;
    }

    /** Index in {@link #definedFuncs()} of the first function after the shared runtime prelude. */
    public int programFuncStart() {
        return programFuncStart;
    }

    /** Index in {@link #globals()} of the first global after the shared runtime prelude. */
    public int programGlobalStart() {
        return programGlobalStart;
    }

    /** Index in {@link #tags()} of the first tag after the shared runtime prelude. */
    public int programTagStart() {
        return programTagStart;
    }

    public List<WasmTypeDef.RecGroup> recGroups() {
        return Collections.unmodifiableList(recGroups);
    }

    public List<WasmTypeDef.SubType> flatTypes() {
        return Collections.unmodifiableList(flatTypes);
    }

    /**
     * Whether heap type {@code sub} is {@code sup} or declares it as a (transitive) supertype; a
     * type not committed yet is a subtype of itself only.
     */
    public boolean isSubtype(int sub, int sup) {
        for (int t = sub, guard = 0; t >= 0 && guard <= flatTypes.size(); guard++) {
            if (t == sup) {
                return true;
            }
            WasmTypeDef.SubType st = t < flatTypes.size() ? flatTypes.get(t) : null;
            if (st == null) {
                return false;
            }
            t = st.superTypeIndex();
        }
        return false;
    }

    /** The declared type of field {@code field} of struct type {@code struct}, or null. */
    WasmValType fieldType(int struct, int field) {
        WasmTypeDef.SubType st =
                struct >= 0 && struct < flatTypes.size() ? flatTypes.get(struct) : null;
        if (st != null
                && st.body() instanceof WasmTypeDef.StructType s
                && field >= 0
                && field < s.fields().size()) {
            return s.fields().get(field).type();
        }
        return null;
    }

    /**
     * The single result type of function {@code funcIndex}, or null when it has none or several, or
     * its type is not committed yet ({@code BIP071-D13}).
     */
    WasmValType callResultType(int funcIndex) {
        if (funcIndex < 0 || funcIndex >= totalFuncCount()) {
            return null;
        }
        int type = funcTypeIndex(funcIndex);
        WasmTypeDef.SubType st = type >= 0 && type < flatTypes.size() ? flatTypes.get(type) : null;
        if (st != null
                && st.body() instanceof WasmTypeDef.FuncType ft
                && ft.results().size() == 1) {
            return ft.results().get(0);
        }
        return null;
    }

    /** The declared type of global {@code globalIndex}, or null ({@code BIP073-D9}). */
    WasmValType globalType(int globalIndex) {
        if (globalIndex < 0 || globalIndex >= globals.size()) {
            return null;
        }
        return globals.get(globalIndex).type();
    }

    public WasmTypeDef.SubType typeAt(int index) {
        return flatTypes.get(index);
    }

    public List<FuncImport> funcImports() {
        return Collections.unmodifiableList(funcImports);
    }

    public List<MemoryImport> memoryImports() {
        return Collections.unmodifiableList(memoryImports);
    }

    public List<MemoryDef> definedMemories() {
        return Collections.unmodifiableList(definedMemories);
    }

    public int totalMemoryCount() {
        return memoryImports.size() + definedMemories.size();
    }

    public String memoryName(int memoryIndex) {
        if (memoryIndex < memoryImports.size()) {
            MemoryImport imp = memoryImports.get(memoryIndex);
            return imp.debugName() != null ? imp.debugName() : imp.module() + "." + imp.field();
        }
        return definedMemories.get(memoryIndex - memoryImports.size()).name();
    }

    public boolean hasImports() {
        return !funcImports.isEmpty() || !memoryImports.isEmpty();
    }

    public List<FuncDef> definedFuncs() {
        return Collections.unmodifiableList(definedFuncs);
    }

    public int totalFuncCount() {
        return funcImports.size() + definedFuncs.size();
    }

    public int funcTypeIndex(int funcIndex) {
        if (funcIndex < funcImports.size()) {
            return funcImports.get(funcIndex).typeIndex();
        }
        return definedFuncs.get(funcIndex - funcImports.size()).typeIndex();
    }

    public String funcName(int funcIndex) {
        if (funcIndex < funcImports.size()) {
            FuncImport imp = funcImports.get(funcIndex);
            return imp.debugName() != null ? imp.debugName() : imp.module() + "." + imp.field();
        }
        return definedFuncs.get(funcIndex - funcImports.size()).name();
    }

    public List<TagDef> tags() {
        return Collections.unmodifiableList(tags);
    }

    public List<GlobalDef> globals() {
        return Collections.unmodifiableList(globals);
    }

    public List<ExportDef> exports() {
        return Collections.unmodifiableList(exports);
    }

    public List<DataSegment> dataSegments() {
        return Collections.unmodifiableList(dataSegments);
    }

    public List<byte[]> passiveDatas() {
        List<byte[]> out = new ArrayList<>();
        for (DataSegment seg : dataSegments) {
            if (seg instanceof PassiveData p) {
                out.add(p.bytes());
            }
        }
        return Collections.unmodifiableList(out);
    }

    public Set<Integer> declaredFuncRefs() {
        return Collections.unmodifiableSet(declaredFuncRefs);
    }

    public int startFuncIndex() {
        return startFuncIndex;
    }

    /**
     * Collects every function index referenced via {@code ref.func} in code or global initializers.
     */
    public Set<Integer> allReferencedFuncIndices() {
        Set<Integer> refs = new LinkedHashSet<>(declaredFuncRefs);
        for (GlobalDef g : globals) {
            collectFuncRefs(g.init(), refs);
        }
        for (FuncDef fn : definedFuncs) {
            collectFuncRefs(fn.code().instructionsView(), refs);
        }
        return refs;
    }

    private static void collectFuncRefs(List<WasmInstr> instrs, Set<Integer> out) {
        for (WasmInstr ins : instrs) {
            if (ins instanceof WasmInstr.Idx idx && idx.op() == WasmInstr.IdxOp.REF_FUNC) {
                out.add(idx.index());
            }
        }
    }
}
