package org.babblelang.backend.wasm;

import java.util.List;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirInterface;
import org.babblelang.runtime.wasm.WasmCollectionOpsGen;
import org.babblelang.runtime.wasm.WasmRangeOpsGen;
import org.babblelang.runtime.wasm.WasmRuntimeGen;
import org.babblelang.runtime.wasm.WasmRuntimeOpsGen;

/**
 * Closed-world WebAssembly 3.0 guarded dispatch and contents protocol ({@code ==}, {@code
 * hashCode}, {@code toString}) for user implementations of Babble's six open collection interfaces
 * ({@code BIP106-D7}, {@code BIP106-D9}).
 *
 * <p>When no linked user class implements an open collection interface ({@link Flags#hasAny()} is
 * {@code false}), zero Wasm functions, globals, or branch guards are emitted so generated {@code
 * .wasm}/{@code .wat} output remains byte-for-byte unchanged.
 */
public final class WasmOpenCollectionGen {
    private static final String OPEN_MOD_PREFIX = "std:internal/open_collections@";

    public static final int KIND_NONE = 0;
    public static final int KIND_LIST = 1;
    public static final int KIND_SET = 2;
    public static final int KIND_MAP = 3;
    public static final int KIND_ENTRY = 4;

    /** Closed-world presence flags for user implementations of each open collection interface. */
    public record Flags(
            boolean hasList,
            boolean hasSet,
            boolean hasSortedSet,
            boolean hasMap,
            boolean hasSortedMap,
            boolean hasEntry) {
        public static final Flags NONE = new Flags(false, false, false, false, false, false);

        public boolean hasAny() {
            return hasList || hasSet || hasSortedSet || hasMap || hasSortedMap || hasEntry;
        }

        public static Flags analyze(List<WasmProgramLinker.ModuleInput> inputs) {
            boolean openModuleLinked = false;
            for (WasmProgramLinker.ModuleInput in : inputs) {
                for (HirInterface hi : in.hir().interfaces().values()) {
                    if (isOpenModTypeId(hi.typeId())) {
                        openModuleLinked = true;
                        break;
                    }
                }
                if (openModuleLinked) {
                    break;
                }
            }
            if (!openModuleLinked) {
                return NONE;
            }
            boolean list = false;
            boolean set = false;
            boolean sortedSet = false;
            boolean map = false;
            boolean sortedMap = false;
            boolean entry = false;
            for (WasmProgramLinker.ModuleInput in : inputs) {
                for (HirClass hc : in.hir().classes().values()) {
                    String cid = hc.shape().id();
                    if (isOpenModTypeId(cid)) {
                        continue;
                    }
                    LoweringTargets.TypeHierarchyInfo thi =
                            cid != null ? in.hir().typeHierarchy(cid) : null;
                    if (thi == null || thi.allBabbleInterfaceIds() == null) {
                        continue;
                    }
                    for (String ifaceId : thi.allBabbleInterfaceIds()) {
                        String openName = extractOpenExportName(ifaceId);
                        if (openName == null) {
                            continue;
                        }
                        switch (openName) {
                            case "OpenList" -> list = true;
                            case "OpenSet" -> set = true;
                            case "OpenSortedSet" -> sortedSet = true;
                            case "OpenMap" -> map = true;
                            case "OpenSortedMap" -> sortedMap = true;
                            case "OpenEntry" -> entry = true;
                            default -> {}
                        }
                    }
                }
            }
            if (sortedMap) {
                map = true;
            }
            if (sortedSet) {
                set = true;
            }
            if (map) {
                // OpenMap.keySet() constructs KeySetView (OpenSet) and values() constructs
                // ValuesView (OpenList).
                set = true;
                list = true;
            }
            return new Flags(list, set, sortedSet, map, sortedMap, entry);
        }
    }

    private static boolean isOpenModTypeId(String typeId) {
        return typeId != null
                && (typeId.startsWith(OPEN_MOD_PREFIX)
                        || (typeId.startsWith("std-file:")
                                && typeId.contains("internal/open_collections@")));
    }

    static String extractOpenExportName(String typeId) {
        if (!isOpenModTypeId(typeId)) {
            return null;
        }
        int hash = typeId.indexOf('#');
        return hash >= 0 ? typeId.substring(hash + 1) : null;
    }

    static boolean isOpenCollectionIfaceId(String typeId) {
        String name = extractOpenExportName(typeId);
        return "OpenList".equals(name)
                || "OpenSet".equals(name)
                || "OpenSortedSet".equals(name)
                || "OpenMap".equals(name)
                || "OpenSortedMap".equals(name)
                || "OpenEntry".equals(name);
    }

    private final WasmProgramLinker linker;
    private final WasmModule mod;
    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;
    private final Flags flags;

    public final int fnOpenColEq;
    public final int fnOpenColHash;
    public final int fnOpenColFmt;
    public final int fnOpenMapPutAll;
    public final int fnIsOpenBuiltin;
    public final int fnIsOpenCoreElem;
    public final int fnOpenEntryKey;
    public final int fnOpenEntryVal;
    public final int fnAnyListSize;
    public final int fnAnyListGet;
    public final int fnAnyListSlice;
    public final int fnAnyListContains;
    public final int fnAnySetContains;
    public final int fnAnyMapContainsKey;

    private final int gFmtStack;
    private final int gFmtDepth;
    private final WasmModule.FuncDef dOpenColEq;
    private final WasmModule.FuncDef dOpenColHash;
    private final WasmModule.FuncDef dOpenColFmt;
    private final WasmModule.FuncDef dOpenMapPutAll;
    private final WasmModule.FuncDef dIsOpenBuiltin;
    private final WasmModule.FuncDef dIsOpenCoreElem;
    private final WasmModule.FuncDef dOpenEntryKey;
    private final WasmModule.FuncDef dOpenEntryVal;
    private final WasmModule.FuncDef dClassifyOpen;
    private final WasmModule.FuncDef dAnyIter;
    private final WasmModule.FuncDef dAnyIterHasNext;
    private final WasmModule.FuncDef dAnyIterNext;
    private final WasmModule.FuncDef dAnyListSize;
    private final WasmModule.FuncDef dAnyListGet;
    private final WasmModule.FuncDef dAnyListSlice;
    private final WasmModule.FuncDef dAnyListContains;
    private final WasmModule.FuncDef dAnySetSize;
    private final WasmModule.FuncDef dAnySetContains;
    private final WasmModule.FuncDef dAnyMapSize;
    private final WasmModule.FuncDef dAnyMapGet;
    private final WasmModule.FuncDef dAnyMapContainsKey;
    private final WasmModule.FuncDef dAnyMapEntrySet;
    private final WasmModule.FuncDef dBmEquals;
    private final WasmModule.FuncDef dBmHashCode;
    private final WasmModule.FuncDef dBmToString;

    private WasmObjectSystem.IfaceInfo openList;
    private WasmObjectSystem.IfaceInfo openSet;
    private WasmObjectSystem.IfaceInfo openSortedSet;
    private WasmObjectSystem.IfaceInfo openMap;
    private WasmObjectSystem.IfaceInfo openSortedMap;
    private WasmObjectSystem.IfaceInfo openEntry;

    public WasmOpenCollectionGen(
            WasmProgramLinker linker,
            WasmModule mod,
            WasmTypeSystem ts,
            WasmRuntimeGen rt,
            Flags flags) {
        this.linker = linker;
        this.mod = mod;
        this.ts = ts;
        this.rt = rt;
        this.flags = flags;

        if (!flags.hasAny()) {
            this.fnOpenColEq = -1;
            this.fnOpenColHash = -1;
            this.fnOpenColFmt = -1;
            this.fnOpenMapPutAll = -1;
            this.fnIsOpenBuiltin = -1;
            this.fnIsOpenCoreElem = -1;
            this.fnOpenEntryKey = -1;
            this.fnOpenEntryVal = -1;
            this.fnAnyListSize = -1;
            this.fnAnyListGet = -1;
            this.fnAnyListSlice = -1;
            this.fnAnyListContains = -1;
            this.fnAnySetContains = -1;
            this.fnAnyMapContainsKey = -1;
            this.gFmtStack = -1;
            this.gFmtDepth = -1;
            this.dOpenColEq = null;
            this.dOpenColHash = null;
            this.dOpenColFmt = null;
            this.dOpenMapPutAll = null;
            this.dIsOpenBuiltin = null;
            this.dIsOpenCoreElem = null;
            this.dOpenEntryKey = null;
            this.dOpenEntryVal = null;
            this.dClassifyOpen = null;
            this.dAnyIter = null;
            this.dAnyIterHasNext = null;
            this.dAnyIterNext = null;
            this.dAnyListSize = null;
            this.dAnyListGet = null;
            this.dAnyListSlice = null;
            this.dAnyListContains = null;
            this.dAnySetSize = null;
            this.dAnySetContains = null;
            this.dAnyMapSize = null;
            this.dAnyMapGet = null;
            this.dAnyMapContainsKey = null;
            this.dAnyMapEntrySet = null;
            this.dBmEquals = null;
            this.dBmHashCode = null;
            this.dBmToString = null;
            return;
        }

        this.gFmtStack =
                mod.addGlobal(
                        "G_OPEN_FMT_STACK",
                        WasmValType.refNull(ts.anyArrType),
                        true,
                        ts.defaultConstExpr(WasmValType.refNull(ts.anyArrType)));
        this.gFmtDepth =
                mod.addGlobal(
                        "G_OPEN_FMT_DEPTH",
                        WasmValType.I32,
                        true,
                        List.of(new WasmInstr.I32Const(0)));

        WasmValType refAny = ts.anyRef();
        WasmValType refStr = WasmValType.ref(ts.stringType);
        WasmValType refMap = WasmValType.ref(ts.mapType);
        WasmValType refList = WasmValType.ref(ts.listType);

        this.dOpenColEq =
                mod.addFunction(
                        "open_col_eq",
                        ts.internFuncType(List.of(refAny, refAny), List.of(WasmValType.I32)),
                        List.of("a", "b"));
        this.dOpenColHash =
                mod.addFunction(
                        "open_col_hash",
                        ts.internFuncType(List.of(refAny), List.of(WasmValType.I32)),
                        List.of("v"));
        this.dOpenColFmt =
                mod.addFunction(
                        "open_col_fmt",
                        ts.internFuncType(List.of(refAny), List.of(refStr)),
                        List.of("v"));
        this.dOpenMapPutAll =
                mod.addFunction(
                        "open_map_putAll",
                        ts.internFuncType(List.of(refMap, refAny, WasmValType.I32), List.of()),
                        List.of("m", "src", "line"));
        this.dIsOpenBuiltin =
                mod.addFunction(
                        "is_open_builtin",
                        ts.internFuncType(
                                List.of(refAny, WasmValType.I32), List.of(WasmValType.I32)),
                        List.of("v", "kind"));
        this.dIsOpenCoreElem =
                mod.addFunction(
                        "is_open_core_elem",
                        ts.internFuncType(
                                List.of(refAny, WasmValType.I32), List.of(WasmValType.I32)),
                        List.of("v", "id"));
        this.dOpenEntryKey =
                mod.addFunction(
                        "open_entry_key",
                        ts.internFuncType(List.of(refAny), List.of(refAny)),
                        List.of("e"));
        this.dOpenEntryVal =
                mod.addFunction(
                        "open_entry_val",
                        ts.internFuncType(List.of(refAny), List.of(refAny)),
                        List.of("e"));
        this.dClassifyOpen =
                mod.addFunction(
                        "open_classify",
                        ts.internFuncType(List.of(refAny), List.of(WasmValType.I32)),
                        List.of("v"));
        this.dAnyIter =
                mod.addFunction(
                        "open_any_iter",
                        ts.internFuncType(List.of(refAny), List.of(refAny)),
                        List.of("v"));
        this.dAnyIterHasNext =
                mod.addFunction(
                        "open_any_hasNext",
                        ts.internFuncType(List.of(refAny), List.of(WasmValType.I32)),
                        List.of("it"));
        this.dAnyIterNext =
                mod.addFunction(
                        "open_any_next",
                        ts.internFuncType(List.of(refAny, WasmValType.I32), List.of(refAny)),
                        List.of("it", "line"));
        this.dAnyListSize =
                mod.addFunction(
                        "open_list_size",
                        ts.internFuncType(List.of(refAny), List.of(WasmValType.I32)),
                        List.of("l"));
        this.dAnyListGet =
                mod.addFunction(
                        "open_list_get",
                        ts.internFuncType(
                                List.of(refAny, WasmValType.I32, WasmValType.I32), List.of(refAny)),
                        List.of("l", "i", "line"));
        this.dAnyListSlice =
                mod.addFunction(
                        "open_list_slice",
                        ts.internFuncType(
                                List.of(refAny, WasmValType.I32, WasmValType.I32),
                                List.of(refList)),
                        List.of("l", "from", "line"));
        this.dAnyListContains =
                mod.addFunction(
                        "open_list_contains",
                        ts.internFuncType(List.of(refAny, refAny), List.of(WasmValType.I32)),
                        List.of("l", "v"));
        this.dAnySetSize =
                mod.addFunction(
                        "open_set_size",
                        ts.internFuncType(List.of(refAny), List.of(WasmValType.I32)),
                        List.of("s"));
        this.dAnySetContains =
                mod.addFunction(
                        "open_set_contains",
                        ts.internFuncType(List.of(refAny, refAny), List.of(WasmValType.I32)),
                        List.of("s", "v"));
        this.dAnyMapSize =
                mod.addFunction(
                        "open_map_size",
                        ts.internFuncType(List.of(refAny), List.of(WasmValType.I32)),
                        List.of("m"));
        this.dAnyMapGet =
                mod.addFunction(
                        "open_map_get",
                        ts.internFuncType(List.of(refAny, refAny), List.of(refAny)),
                        List.of("m", "k"));
        this.dAnyMapContainsKey =
                mod.addFunction(
                        "open_map_containsKey",
                        ts.internFuncType(List.of(refAny, refAny), List.of(WasmValType.I32)),
                        List.of("m", "k"));
        this.dAnyMapEntrySet =
                mod.addFunction(
                        "open_map_entrySet",
                        ts.internFuncType(List.of(refAny), List.of(refAny)),
                        List.of("m"));
        this.dBmEquals =
                mod.addFunction(
                        "open_bm_equals", ts.genericCallSigType, List.of("self", "args", "names"));
        this.dBmHashCode =
                mod.addFunction(
                        "open_bm_hashCode",
                        ts.genericCallSigType,
                        List.of("self", "args", "names"));
        this.dBmToString =
                mod.addFunction(
                        "open_bm_toString",
                        ts.genericCallSigType,
                        List.of("self", "args", "names"));

        this.fnOpenColEq = dOpenColEq.funcIndex();
        this.fnOpenColHash = dOpenColHash.funcIndex();
        this.fnOpenColFmt = dOpenColFmt.funcIndex();
        this.fnOpenMapPutAll = dOpenMapPutAll.funcIndex();
        this.fnIsOpenBuiltin = dIsOpenBuiltin.funcIndex();
        this.fnIsOpenCoreElem = dIsOpenCoreElem.funcIndex();
        this.fnOpenEntryKey = dOpenEntryKey.funcIndex();
        this.fnOpenEntryVal = dOpenEntryVal.funcIndex();
        this.fnAnyListSize = dAnyListSize.funcIndex();
        this.fnAnyListGet = dAnyListGet.funcIndex();
        this.fnAnyListSlice = dAnyListSlice.funcIndex();
        this.fnAnyListContains = dAnyListContains.funcIndex();
        this.fnAnySetContains = dAnySetContains.funcIndex();
        this.fnAnyMapContainsKey = dAnyMapContainsKey.funcIndex();
    }

    public Flags flags() {
        return flags;
    }

    public boolean hasAny() {
        return flags.hasAny();
    }

    public boolean hasList() {
        return flags.hasList();
    }

    public boolean hasSet() {
        return flags.hasSet();
    }

    public boolean hasSortedSet() {
        return flags.hasSortedSet();
    }

    public boolean hasMap() {
        return flags.hasMap();
    }

    public boolean hasSortedMap() {
        return flags.hasSortedMap();
    }

    public boolean hasEntry() {
        return flags.hasEntry();
    }

    public WasmObjectSystem.IfaceInfo openList() {
        return openList;
    }

    public WasmObjectSystem.IfaceInfo openSet() {
        return openSet;
    }

    public WasmObjectSystem.IfaceInfo openMap() {
        return openMap;
    }

    public void registerObjectBoundMethods(java.util.Map<String, Integer> boundMethods) {
        if (!flags.hasAny()) {
            return;
        }
        mod.declareFuncRef(dBmEquals.funcIndex());
        mod.declareFuncRef(dBmHashCode.funcIndex());
        mod.declareFuncRef(dBmToString.funcIndex());
        boundMethods.putIfAbsent("equals", dBmEquals.funcIndex());
        boundMethods.putIfAbsent("hashCode", dBmHashCode.funcIndex());
        boundMethods.putIfAbsent("toString", dBmToString.funcIndex());
    }

    /** Binds the six canonical {@link WasmObjectSystem.IfaceInfo} records after Phase 1b. */
    public void bindInterfaces(WasmObjectSystem objects) {
        if (!flags.hasAny()) {
            return;
        }
        for (WasmObjectSystem.IfaceInfo ii : objects.allIfaces()) {
            String name = extractOpenExportName(ii.hir.typeId());
            if (name == null) {
                continue;
            }
            switch (name) {
                case "OpenList" -> openList = ii;
                case "OpenSet" -> openSet = ii;
                case "OpenSortedSet" -> openSortedSet = ii;
                case "OpenMap" -> openMap = ii;
                case "OpenSortedMap" -> openSortedMap = ii;
                case "OpenEntry" -> openEntry = ii;
                default -> {}
            }
        }
    }

    /**
     * Returns {@link #KIND_LIST}, {@link #KIND_SET}, {@link #KIND_MAP}, {@link #KIND_ENTRY}, or
     * {@link #KIND_NONE} for {@code ci}.
     */
    public int openKindOf(WasmObjectSystem.ClassInfo ci) {
        if (!flags.hasAny() || ci == null) {
            return KIND_NONE;
        }
        if (openList != null && ci.implementedIfaces.contains(openList)) {
            return KIND_LIST;
        }
        if (openSet != null && ci.implementedIfaces.contains(openSet)) {
            return KIND_SET;
        }
        if (openMap != null && ci.implementedIfaces.contains(openMap)) {
            return KIND_MAP;
        }
        if (openEntry != null && ci.implementedIfaces.contains(openEntry)) {
            return KIND_ENTRY;
        }
        return KIND_NONE;
    }

    /** Whether {@code ci} satisfies core Java array element id {@code coreElemId} (2..7, 9, 10). */
    public boolean classImplementsCoreJavaElem(WasmObjectSystem.ClassInfo ci, int coreElemId) {
        if (!flags.hasAny() || ci == null) {
            return false;
        }
        return switch (coreElemId) {
            case 2 -> openList != null && ci.implementedIfaces.contains(openList);
            case 3 -> openSet != null && ci.implementedIfaces.contains(openSet);
            case 4 -> openSortedSet != null && ci.implementedIfaces.contains(openSortedSet);
            case 5 -> openMap != null && ci.implementedIfaces.contains(openMap);
            case 6 -> openSortedMap != null && ci.implementedIfaces.contains(openSortedMap);
            case 7 -> openEntry != null && ci.implementedIfaces.contains(openEntry);
            case 9 ->
                    (openList != null && ci.implementedIfaces.contains(openList))
                            || (openSet != null && ci.implementedIfaces.contains(openSet));
            case 10 ->
                    (openList != null && ci.implementedIfaces.contains(openList))
                            || (openSet != null && ci.implementedIfaces.contains(openSet))
                            || ci.hir.javaInterfaces().contains(Iterable.class);
            case 11 -> ci.hir.javaInterfaces().contains(java.util.Iterator.class);
            default -> false;
        };
    }

    /** Whether {@code ii} satisfies core Java array element id {@code coreElemId} (2..7, 9, 10). */
    public boolean ifaceExtendsCoreJavaElem(WasmObjectSystem.IfaceInfo ii, int coreElemId) {
        if (!flags.hasAny() || ii == null) {
            return false;
        }
        return switch (coreElemId) {
            case 2 -> hasSuper(ii, openList);
            case 3 -> hasSuper(ii, openSet);
            case 4 -> hasSuper(ii, openSortedSet);
            case 5 -> hasSuper(ii, openMap);
            case 6 -> hasSuper(ii, openSortedMap);
            case 7 -> hasSuper(ii, openEntry);
            case 9, 10 -> hasSuper(ii, openList) || hasSuper(ii, openSet);
            default -> false;
        };
    }

    private static boolean hasSuper(
            WasmObjectSystem.IfaceInfo sub, WasmObjectSystem.IfaceInfo target) {
        return sub != null
                && target != null
                && (sub == target
                        || (target.hir.typeId() != null
                                && sub.allSuperIfaceIds.contains(target.hir.typeId())));
    }

    // ---------------------------------------------------------------- Inline `is` & method
    // dispatch helpers

    public void emitIsOpenIface(
            WasmCodeBuilder c, int valLocal, WasmObjectSystem.IfaceInfo targetIface) {
        if (targetIface == null) {
            c.i32Const(0);
            return;
        }
        linker.objects()
                .emitNominalIsCheck(
                        c,
                        valLocal,
                        new LoweringTargets.IsTarget(
                                targetIface.hir.typeId(),
                                org.babblelang.common.ClassShape.Kind.INTERFACE,
                                null),
                        List.of());
    }

    public void emitIsList(WasmCodeBuilder c, int valLocal) {
        c.localGet(valLocal).refTest(ts.listType);
        if (flags.hasList() && openList != null) {
            emitIsOpenIface(c, valLocal, openList);
            c.op(WasmInstr.SimpleOp.I32_OR);
        }
    }

    public void emitIsSet(WasmCodeBuilder c, int valLocal) {
        c.localGet(valLocal).refTest(ts.setType);
        if (flags.hasSet() && openSet != null) {
            emitIsOpenIface(c, valLocal, openSet);
            c.op(WasmInstr.SimpleOp.I32_OR);
        }
    }

    public void emitIsSortedSet(WasmCodeBuilder c, int valLocal) {
        c.localGet(valLocal)
                .refTest(ts.setType)
                .if_(WasmValType.I32)
                .localGet(valLocal)
                .refCast(ts.setType)
                .structGet(ts.setType, 2)
                .else_();
        if (flags.hasSortedSet() && openSortedSet != null) {
            emitIsOpenIface(c, valLocal, openSortedSet);
        } else {
            c.i32Const(0);
        }
        c.end();
    }

    public void emitIsMap(WasmCodeBuilder c, int valLocal) {
        c.localGet(valLocal).refTest(ts.mapType);
        if (flags.hasMap() && openMap != null) {
            emitIsOpenIface(c, valLocal, openMap);
            c.op(WasmInstr.SimpleOp.I32_OR);
        }
    }

    public void emitIsSortedMap(WasmCodeBuilder c, int valLocal) {
        c.localGet(valLocal)
                .refTest(ts.mapType)
                .if_(WasmValType.I32)
                .localGet(valLocal)
                .refCast(ts.mapType)
                .structGet(ts.mapType, 3)
                .else_();
        if (flags.hasSortedMap() && openSortedMap != null) {
            emitIsOpenIface(c, valLocal, openSortedMap);
        } else {
            c.i32Const(0);
        }
        c.end();
    }

    public void emitIsEntry(WasmCodeBuilder c, int valLocal) {
        c.localGet(valLocal).refTest(ts.entryType);
        if (flags.hasEntry() && openEntry != null) {
            emitIsOpenIface(c, valLocal, openEntry);
            c.op(WasmInstr.SimpleOp.I32_OR);
        }
    }

    public void emitIsCollection(WasmCodeBuilder c, int valLocal) {
        emitIsList(c, valLocal);
        emitIsSet(c, valLocal);
        c.op(WasmInstr.SimpleOp.I32_OR);
    }

    /**
     * Dispatches a portable {@code list} method on {@code recvObjLocal} ({@code $Object}
     * implementing {@code OpenList}).
     */
    public boolean emitOpenListMethod(
            WasmFuncEmitter fe, String name, int recvObjLocal, List<HirExpr> args, int line) {
        if (openList == null) {
            return false;
        }
        String slotKey =
                switch (name) {
                    case "size",
                            "isEmpty",
                            "get",
                            "at",
                            "getFirst",
                            "getLast",
                            "set",
                            "removeAt",
                            "indexOf",
                            "lastIndexOf",
                            "contains",
                            "clear",
                            "subList",
                            "iterator" ->
                            name;
                    case "add" -> args.size() == 2 ? "add$1" : "add$0";
                    case "addAll" -> args.size() == 2 ? "addAll$1" : "addAll$0";
                    case "remove" -> {
                        PrimitiveKind ak = args.get(0).meta().kind();
                        yield (ak == PrimitiveKind.INT
                                        || ak == PrimitiveKind.BYTE
                                        || ak == PrimitiveKind.SHORT)
                                ? "remove$0"
                                : "remove$1";
                    }
                    default -> null;
                };
        return slotKey != null && emitSlotCall(fe, openList, slotKey, recvObjLocal, args);
    }

    /**
     * Dispatches a portable {@code set}/{@code sortedset} method on {@code recvObjLocal} ({@code
     * $Object} implementing {@code OpenSet}/{@code OpenSortedSet}).
     */
    public boolean emitOpenSetMethod(
            WasmFuncEmitter fe, String name, int recvObjLocal, List<HirExpr> args, int line) {
        WasmObjectSystem.IfaceInfo owner =
                switch (name) {
                    case "size",
                            "isEmpty",
                            "add",
                            "contains",
                            "remove",
                            "clear",
                            "addAll",
                            "iterator" ->
                            openSet;
                    case "first", "getFirst", "last", "getLast", "comparator" -> openSortedSet;
                    default -> null;
                };
        return owner != null && emitSlotCall(fe, owner, name, recvObjLocal, args);
    }

    /**
     * Dispatches a portable {@code map}/{@code sortedmap} method on {@code recvObjLocal} ({@code
     * $Object} implementing {@code OpenMap}/{@code OpenSortedMap}).
     */
    public boolean emitOpenMapMethod(
            WasmFuncEmitter fe, String name, int recvObjLocal, List<HirExpr> args, int line) {
        WasmObjectSystem.IfaceInfo owner =
                switch (name) {
                    case "size",
                            "isEmpty",
                            "put",
                            "get",
                            "getOrDefault",
                            "containsKey",
                            "containsValue",
                            "remove",
                            "clear",
                            "keySet",
                            "values",
                            "entrySet",
                            "putAll" ->
                            openMap;
                    case "firstKey", "lastKey", "comparator" -> openSortedMap;
                    default -> null;
                };
        return owner != null && emitSlotCall(fe, owner, name, recvObjLocal, args);
    }

    /**
     * Dispatches a portable {@code entry} method on {@code recvObjLocal} ({@code $Object}
     * implementing {@code OpenEntry}).
     */
    public boolean emitOpenEntryMethod(
            WasmFuncEmitter fe, String name, int recvObjLocal, List<HirExpr> args, int line) {
        return openEntry != null
                && ("getKey".equals(name) || "getValue".equals(name) || "setValue".equals(name))
                && emitSlotCall(fe, openEntry, name, recvObjLocal, args);
    }

    /**
     * Emits {@code map$fill0} / {@code map$fill1} ({@code m.getOrFill(k, builder)}) when {@code m}
     * may be either {@code $Map} or an {@code $Object} implementing {@code OpenMap}.
     */
    public void emitMapGetOrFill(
            WasmFuncEmitter fe,
            HirExpr mapExpr,
            HirExpr keyExpr,
            HirExpr builderExpr,
            boolean passKey,
            int line) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        WasmCollectionOpsGen cols = linker.collections();
        fe.emitBoxed(mapExpr);
        int mLocal = ctx.newLocal("$mFillRecv", ts.anyRef());
        c.localSet(mLocal);
        fe.emitBoxed(keyExpr);
        int kLocal = ctx.newLocal("$mFillKey", ts.anyRef());
        c.localSet(kLocal);
        fe.emitBoxed(builderExpr);
        int fnLocal = ctx.newLocal("$mFillFn", ts.anyRef());
        c.localSet(fnLocal);

        c.localGet(mLocal)
                .refTest(ts.mapType)
                .if_(ts.anyRef())
                .localGet(mLocal)
                .refCast(ts.mapType)
                .localGet(kLocal)
                .localGet(fnLocal)
                .i32Const(passKey ? 1 : 0)
                .i32Const(line)
                .call(cols.fnMapGetOrFill)
                .else_();
        int vLocal = ctx.newLocal("$mFillVal", ts.anyRef());
        int fnBase = ctx.newLocal("$mFillFnB", WasmValType.refNull(ts.fnBaseType));
        c.localGet(fnLocal).refTest(ts.fnBaseType).op(WasmInstr.SimpleOp.I32_EQZ).if_();
        rt.emitStringLit(c, "Not callable");
        c.i32Const(line).call(rt.fnThrowMsg).unreachable().end();
        c.localGet(fnLocal).refCast(ts.fnBaseType).localSet(fnBase);
        c.localGet(mLocal)
                .localGet(kLocal)
                .call(dAnyMapGet.funcIndex())
                .localTee(vLocal)
                .refIsNull()
                .if_(ts.anyRef())
                .localGet(fnBase)
                .refAsNonNull();
        if (passKey) {
            c.localGet(kLocal).arrayNewFixed(ts.anyArrType, 1);
        } else {
            c.arrayNewFixed(ts.anyArrType, 0);
        }
        c.refNull(ts.anyArrType)
                .localGet(fnBase)
                .refAsNonNull()
                .structGet(ts.fnBaseType, 0)
                .callRef(ts.genericCallSigType)
                .localTee(vLocal)
                .refIsNull()
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_();
        emitRawSlotCall(
                c,
                openMap,
                "put",
                () -> c.localGet(mLocal).refCast(ts.objectType).localGet(kLocal).localGet(vLocal));
        c.drop().end().localGet(vLocal).else_().localGet(vLocal).end();
        c.end();
        ctx.stackKind = PrimitiveKind.NONE;
    }

    private boolean emitSlotCall(
            WasmFuncEmitter fe,
            WasmObjectSystem.IfaceInfo ii,
            String slotKey,
            int recvObjLocal,
            List<HirExpr> args) {
        WasmObjectSystem.ITableSlot slot = findSlot(ii, slotKey);
        if (slot == null) {
            return false;
        }
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        c.localGet(recvObjLocal).refCast(ts.objectType);
        PrimitiveKind[] pKinds = slot.sig().parameterKinds();
        for (int i = 0; i < pKinds.length; i++) {
            if (i < args.size()) {
                fe.emitAs(args.get(i), pKinds[i]);
            } else {
                ts.emitDefaultValue(c, ts.valTypeFor(pKinds[i]));
            }
        }
        if (slot.hasOptMask()) {
            if (slot.sig().isLongOptionalMask()) {
                c.i64Const(0L);
            } else {
                c.i32Const(0);
            }
        }
        c.call(linker.objects().interfaceDispatcher(ii, slot));
        ctx.stackKind = slot.sig().returnKind();
        return true;
    }

    private PrimitiveKind emitRawSlotCall(
            WasmCodeBuilder c,
            WasmObjectSystem.IfaceInfo ii,
            String slotKey,
            Runnable pushRecvAndArgs) {
        WasmObjectSystem.ITableSlot slot = findSlot(ii, slotKey);
        if (slot == null) {
            rt.emitStringLit(c, "Missing open collection slot: " + slotKey);
            c.i32Const(0).call(rt.fnThrowMsg).unreachable();
            return PrimitiveKind.NONE;
        }
        pushRecvAndArgs.run();
        if (slot.hasOptMask()) {
            if (slot.sig().isLongOptionalMask()) {
                c.i64Const(0L);
            } else {
                c.i32Const(0);
            }
        }
        c.call(linker.objects().interfaceDispatcher(ii, slot));
        return slot.sig().returnKind();
    }

    private WasmObjectSystem.ITableSlot findSlot(WasmObjectSystem.IfaceInfo ii, String slotKey) {
        if (ii == null) {
            return null;
        }
        WasmObjectSystem.ITableSlot s = ii.slotByName.get(slotKey);
        if (s != null) {
            return s;
        }
        for (String supId : ii.allSuperIfaceIds) {
            WasmObjectSystem.IfaceInfo sup = linker.objects().ifaceByTypeId(supId);
            if (sup != null && sup.slotByName.containsKey(slotKey)) {
                return sup.slotByName.get(slotKey);
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- Phase 2: Emit runtime
    // helper bodies

    public void emitBodies() {
        if (!flags.hasAny()) {
            return;
        }
        emitIsOpenBuiltinBody();
        emitIsOpenCoreElemBody();
        emitClassifyOpenBody();
        emitEntryAccessors();
        emitAnyIterBodies();
        emitAnyListBodies();
        emitAnySetBodies();
        emitAnyMapBodies();
        emitOpenMapPutAllBody();
        emitOpenColEqBody();
        emitOpenColHashBody();
        emitOpenColFmtBody();
        emitObjectBoundMethodBodies();
    }

    private void emitObjectBoundMethodBodies() {
        {
            WasmCodeBuilder c = dBmEquals.code();
            c.localGet(1).arrayLen().i32Const(1).op(WasmInstr.SimpleOp.I32_NE).if_();
            rt.emitStringLit(c, "equals expects 1 argument");
            c.i32Const(0).call(rt.fnThrowMsg).unreachable().end();
            c.localGet(0)
                    .refCast(ts.boundMethodType)
                    .structGet(ts.boundMethodType, 3)
                    .localGet(1)
                    .i32Const(0)
                    .arrayGet(ts.anyArrType)
                    .call(fnOpenColEq)
                    .call(rt.fnBoxBool);
        }
        {
            WasmCodeBuilder c = dBmHashCode.code();
            c.localGet(1).arrayLen().if_();
            rt.emitStringLit(c, "hashCode expects 0 arguments");
            c.i32Const(0).call(rt.fnThrowMsg).unreachable().end();
            c.localGet(0)
                    .refCast(ts.boundMethodType)
                    .structGet(ts.boundMethodType, 3)
                    .call(fnOpenColHash)
                    .call(rt.fnBoxInt);
        }
        {
            WasmCodeBuilder c = dBmToString.code();
            c.localGet(1).arrayLen().if_();
            rt.emitStringLit(c, "toString expects 0 arguments");
            c.i32Const(0).call(rt.fnThrowMsg).unreachable().end();
            c.localGet(0)
                    .refCast(ts.boundMethodType)
                    .structGet(ts.boundMethodType, 3)
                    .call(fnOpenColFmt);
        }
    }

    private void emitIsOpenBuiltinBody() {
        WasmCodeBuilder c = dIsOpenBuiltin.code();
        c.localGet(0).refTest(ts.objectType).op(WasmInstr.SimpleOp.I32_EQZ).if_();
        c.i32Const(0).return_().end();
        int[][] cases = {
            {WasmRuntimeOpsGen.BUILTIN_LIST, openList != null ? 0 : -1},
            {WasmRuntimeOpsGen.BUILTIN_SET, openSet != null ? 1 : -1},
            {WasmRuntimeOpsGen.BUILTIN_SORTEDSET, openSortedSet != null ? 2 : -1},
            {WasmRuntimeOpsGen.BUILTIN_MAP, openMap != null ? 3 : -1},
            {WasmRuntimeOpsGen.BUILTIN_SORTEDMAP, openSortedMap != null ? 4 : -1},
            {WasmRuntimeOpsGen.BUILTIN_ENTRY, openEntry != null ? 5 : -1}
        };
        WasmObjectSystem.IfaceInfo[] ifaces = {
            openList, openSet, openSortedSet, openMap, openSortedMap, openEntry
        };
        for (int[] cs : cases) {
            if (cs[1] < 0) continue;
            c.localGet(1).i32Const(cs[0]).op(WasmInstr.SimpleOp.I32_EQ).if_();
            emitIsOpenIface(c, 0, ifaces[cs[1]]);
            c.return_().end();
        }
        c.i32Const(0);
    }

    private void emitIsOpenCoreElemBody() {
        WasmCodeBuilder c = dIsOpenCoreElem.code();
        c.localGet(0).refTest(ts.objectType).op(WasmInstr.SimpleOp.I32_EQZ).if_();
        c.i32Const(0).return_().end();
        WasmObjectSystem.IfaceInfo[] byCore = {
            null, null, openList, openSet, openSortedSet, openMap, openSortedMap, openEntry
        };
        for (int id = 2; id <= 7; id++) {
            if (byCore[id] == null) continue;
            c.localGet(1).i32Const(id).op(WasmInstr.SimpleOp.I32_EQ).if_();
            emitIsOpenIface(c, 0, byCore[id]);
            c.return_().end();
        }
        // 9 = Collection, 10 = Iterable
        c.localGet(1).i32Const(9).op(WasmInstr.SimpleOp.I32_EQ).if_();
        emitIsOpenIface(c, 0, openList);
        emitIsOpenIface(c, 0, openSet);
        c.op(WasmInstr.SimpleOp.I32_OR).return_().end();

        c.localGet(1).i32Const(10).op(WasmInstr.SimpleOp.I32_EQ).if_();
        emitIsOpenIface(c, 0, openList);
        emitIsOpenIface(c, 0, openSet);
        c.op(WasmInstr.SimpleOp.I32_OR);
        for (WasmObjectSystem.ClassInfo ci : linker.objects().allClasses()) {
            if (ci.hir.javaInterfaces().contains(Iterable.class)) {
                c.localGet(0).refTest(ci.structTypeIdx).op(WasmInstr.SimpleOp.I32_OR);
            }
        }
        c.return_().end();

        // 11 = Iterator
        c.localGet(1).i32Const(11).op(WasmInstr.SimpleOp.I32_EQ).if_();
        c.i32Const(0);
        for (WasmObjectSystem.ClassInfo ci : linker.objects().allClasses()) {
            if (ci.hir.javaInterfaces().contains(java.util.Iterator.class)) {
                c.localGet(0).refTest(ci.structTypeIdx).op(WasmInstr.SimpleOp.I32_OR);
            }
        }
        c.return_().end();
        c.i32Const(0);
    }

    private void emitClassifyOpenBody() {
        WasmCodeBuilder c = dClassifyOpen.code();
        c.localGet(0).refIsNull().if_().i32Const(KIND_NONE).return_().end();
        c.localGet(0).refTest(ts.listType).if_().i32Const(KIND_LIST).return_().end();
        c.localGet(0).refTest(ts.setType).if_().i32Const(KIND_SET).return_().end();
        c.localGet(0).refTest(ts.mapType).if_().i32Const(KIND_MAP).return_().end();
        c.localGet(0).refTest(ts.entryType).if_().i32Const(KIND_ENTRY).return_().end();
        c.localGet(0).refTest(ts.objectType).if_();
        if (openList != null) {
            emitIsOpenIface(c, 0, openList);
            c.if_().i32Const(KIND_LIST).return_().end();
        }
        if (openSet != null) {
            emitIsOpenIface(c, 0, openSet);
            c.if_().i32Const(KIND_SET).return_().end();
        }
        if (openMap != null) {
            emitIsOpenIface(c, 0, openMap);
            c.if_().i32Const(KIND_MAP).return_().end();
        }
        if (openEntry != null) {
            emitIsOpenIface(c, 0, openEntry);
            c.if_().i32Const(KIND_ENTRY).return_().end();
        }
        c.end();
        c.i32Const(KIND_NONE);
    }

    private void emitEntryAccessors() {
        // open_entry_key(e)
        {
            WasmCodeBuilder c = dOpenEntryKey.code();
            c.localGet(0)
                    .refTest(ts.entryType)
                    .if_(ts.anyRef())
                    .localGet(0)
                    .refCast(ts.entryType)
                    .structGet(ts.entryType, 0)
                    .else_();
            PrimitiveKind rk =
                    emitRawSlotCall(
                            c, openEntry, "getKey", () -> c.localGet(0).refCast(ts.objectType));
            if (rk.isPrimitive()) {
                c.call(rt.boxFuncFor(rk));
            }
            c.end();
        }
        // open_entry_val(e)
        {
            WasmCodeBuilder c = dOpenEntryVal.code();
            c.localGet(0)
                    .refTest(ts.entryType)
                    .if_(ts.anyRef())
                    .localGet(0)
                    .refCast(ts.entryType)
                    .structGet(ts.entryType, 1)
                    .else_();
            PrimitiveKind rk =
                    emitRawSlotCall(
                            c, openEntry, "getValue", () -> c.localGet(0).refCast(ts.objectType));
            if (rk.isPrimitive()) {
                c.call(rt.boxFuncFor(rk));
            }
            c.end();
        }
    }

    private void emitAnyIterBodies() {
        WasmCollectionOpsGen cols = linker.collections();
        WasmRangeOpsGen ranges = linker.ranges();
        // open_any_iter(v)
        {
            WasmCodeBuilder c = dAnyIter.code();
            int fnTmp = dAnyIter.addLocal("fn", WasmValType.refNull(ts.fnBaseType), 1);
            c.localGet(0)
                    .refTest(ts.listType)
                    .if_()
                    .localGet(0)
                    .refCast(ts.listType)
                    .call(cols.fnListIter)
                    .return_()
                    .end();
            c.localGet(0)
                    .refTest(ts.setType)
                    .if_()
                    .localGet(0)
                    .refCast(ts.setType)
                    .call(cols.fnSetIter)
                    .return_()
                    .end();
            if (openList != null) {
                emitIsOpenIface(c, 0, openList);
                c.if_();
                emitRawSlotCall(
                        c, openList, "iterator", () -> c.localGet(0).refCast(ts.objectType));
                c.return_().end();
            }
            if (openSet != null) {
                emitIsOpenIface(c, 0, openSet);
                c.if_();
                emitRawSlotCall(c, openSet, "iterator", () -> c.localGet(0).refCast(ts.objectType));
                c.return_().end();
            }
            c.localGet(0).refCast(ts.objectType);
            rt.emitStringLit(c, "iterator");
            c.localGet(0)
                    .refCast(ts.objectType)
                    .structGet(ts.objectType, 0)
                    .structGet(ts.vtableType, 9)
                    .refAsNonNull()
                    .callRef(ts.getMemFnSigType)
                    .refCast(ts.fnBaseType)
                    .localTee(fnTmp)
                    .refAsNonNull()
                    .globalGet(rt.gEmptyArgs)
                    .refNull(ts.anyArrType)
                    .localGet(fnTmp)
                    .refAsNonNull()
                    .structGet(ts.fnBaseType, 0)
                    .callRef(ts.genericCallSigType);
        }
        // open_any_hasNext(it)
        {
            WasmCodeBuilder c = dAnyIterHasNext.code();
            int fnTmp = dAnyIterHasNext.addLocal("fn", WasmValType.refNull(ts.fnBaseType), 1);
            c.localGet(0)
                    .refTest(ts.collectionIterType)
                    .if_()
                    .localGet(0)
                    .refCast(ts.collectionIterType)
                    .call(cols.fnIterHasNext)
                    .return_()
                    .end();
            c.localGet(0)
                    .refTest(ts.rangeIterType)
                    .if_()
                    .localGet(0)
                    .refCast(ts.rangeIterType)
                    .call(ranges.fnRangeIterHasNext)
                    .return_()
                    .end();
            c.localGet(0).refCast(ts.objectType);
            rt.emitStringLit(c, "hasNext");
            c.localGet(0)
                    .refCast(ts.objectType)
                    .structGet(ts.objectType, 0)
                    .structGet(ts.vtableType, 9)
                    .refAsNonNull()
                    .callRef(ts.getMemFnSigType)
                    .refCast(ts.fnBaseType)
                    .localTee(fnTmp)
                    .refAsNonNull()
                    .globalGet(rt.gEmptyArgs)
                    .refNull(ts.anyArrType)
                    .localGet(fnTmp)
                    .refAsNonNull()
                    .structGet(ts.fnBaseType, 0)
                    .callRef(ts.genericCallSigType)
                    .i32Const(0)
                    .call(rt.fnUnboxBool);
        }
        // open_any_next(it, line)
        {
            WasmCodeBuilder c = dAnyIterNext.code();
            int fnTmp = dAnyIterNext.addLocal("fn", WasmValType.refNull(ts.fnBaseType), 2);
            c.localGet(0)
                    .refTest(ts.collectionIterType)
                    .if_()
                    .localGet(0)
                    .refCast(ts.collectionIterType)
                    .localGet(1)
                    .call(cols.fnIterNext)
                    .return_()
                    .end();
            c.localGet(0)
                    .refTest(ts.rangeIterType)
                    .if_()
                    .localGet(0)
                    .refCast(ts.rangeIterType)
                    .localGet(1)
                    .call(ranges.fnRangeIterNext)
                    .return_()
                    .end();
            c.localGet(0).refCast(ts.objectType);
            rt.emitStringLit(c, "next");
            c.localGet(0)
                    .refCast(ts.objectType)
                    .structGet(ts.objectType, 0)
                    .structGet(ts.vtableType, 9)
                    .refAsNonNull()
                    .callRef(ts.getMemFnSigType)
                    .refCast(ts.fnBaseType)
                    .localTee(fnTmp)
                    .refAsNonNull()
                    .globalGet(rt.gEmptyArgs)
                    .refNull(ts.anyArrType)
                    .localGet(fnTmp)
                    .refAsNonNull()
                    .structGet(ts.fnBaseType, 0)
                    .callRef(ts.genericCallSigType);
        }
    }

    private void emitAnyListBodies() {
        WasmCollectionOpsGen cols = linker.collections();
        // open_list_size(l)
        {
            WasmCodeBuilder c = dAnyListSize.code();
            c.localGet(0)
                    .refTest(ts.listType)
                    .if_(WasmValType.I32)
                    .localGet(0)
                    .refCast(ts.listType)
                    .structGet(ts.listType, 1)
                    .else_();
            emitRawSlotCall(c, openList, "size", () -> c.localGet(0).refCast(ts.objectType));
            c.end();
        }
        // open_list_get(l, i, line)
        {
            WasmCodeBuilder c = dAnyListGet.code();
            c.localGet(0)
                    .refTest(ts.listType)
                    .if_(ts.anyRef())
                    .localGet(0)
                    .refCast(ts.listType)
                    .localGet(1)
                    .localGet(2)
                    .call(cols.fnListGet)
                    .else_();
            emitRawSlotCall(
                    c, openList, "get", () -> c.localGet(0).refCast(ts.objectType).localGet(1));
            c.end();
        }
        // open_list_slice(l, from, line)
        {
            WasmCodeBuilder c = dAnyListSlice.code();
            int sz = dAnyListSlice.addLocal("sz", WasmValType.I32, 3);
            int i = dAnyListSlice.addLocal("i", WasmValType.I32, 3);
            int out = dAnyListSlice.addLocal("out", WasmValType.refNull(ts.listType), 3);
            c.localGet(0)
                    .refTest(ts.listType)
                    .if_()
                    .localGet(0)
                    .refCast(ts.listType)
                    .localGet(1)
                    .call(cols.fnListSlice)
                    .return_()
                    .end();
            c.localGet(0).call(fnAnyListSize).localSet(sz);
            c.i32Const(4).call(cols.fnListNew).localSet(out);
            c.localGet(1).localSet(i);
            c.block()
                    .loop()
                    .localGet(i)
                    .localGet(sz)
                    .op(WasmInstr.SimpleOp.I32_GE_S)
                    .brIf(1)
                    .localGet(out)
                    .refAsNonNull()
                    .localGet(0)
                    .localGet(i)
                    .localGet(2)
                    .call(fnAnyListGet)
                    .call(cols.fnListAdd)
                    .drop()
                    .localGet(i)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .localSet(i)
                    .br(0)
                    .end()
                    .end();
            c.localGet(out).refAsNonNull();
        }
        // open_list_contains(l, v)
        {
            WasmCodeBuilder c = dAnyListContains.code();
            c.localGet(0)
                    .refTest(ts.listType)
                    .if_(WasmValType.I32)
                    .localGet(0)
                    .refCast(ts.listType)
                    .localGet(1)
                    .call(cols.fnListContains)
                    .else_();
            emitRawSlotCall(
                    c,
                    openList,
                    "contains",
                    () -> c.localGet(0).refCast(ts.objectType).localGet(1));
            c.end();
        }
    }

    private void emitAnySetBodies() {
        WasmCollectionOpsGen cols = linker.collections();
        // open_set_size(s)
        {
            WasmCodeBuilder c = dAnySetSize.code();
            c.localGet(0)
                    .refTest(ts.setType)
                    .if_(WasmValType.I32)
                    .localGet(0)
                    .refCast(ts.setType)
                    .call(cols.fnSetSize)
                    .else_();
            emitRawSlotCall(c, openSet, "size", () -> c.localGet(0).refCast(ts.objectType));
            c.end();
        }
        // open_set_contains(s, v)
        {
            WasmCodeBuilder c = dAnySetContains.code();
            c.localGet(0)
                    .refTest(ts.setType)
                    .if_(WasmValType.I32)
                    .localGet(0)
                    .refCast(ts.setType)
                    .localGet(1)
                    .call(cols.fnSetContains)
                    .else_();
            emitRawSlotCall(
                    c, openSet, "contains", () -> c.localGet(0).refCast(ts.objectType).localGet(1));
            c.end();
        }
    }

    private void emitAnyMapBodies() {
        WasmCollectionOpsGen cols = linker.collections();
        // open_map_size(m)
        {
            WasmCodeBuilder c = dAnyMapSize.code();
            c.localGet(0)
                    .refTest(ts.mapType)
                    .if_(WasmValType.I32)
                    .localGet(0)
                    .refCast(ts.mapType)
                    .structGet(ts.mapType, 2)
                    .else_();
            emitRawSlotCall(c, openMap, "size", () -> c.localGet(0).refCast(ts.objectType));
            c.end();
        }
        // open_map_get(m, k)
        {
            WasmCodeBuilder c = dAnyMapGet.code();
            c.localGet(0)
                    .refTest(ts.mapType)
                    .if_(ts.anyRef())
                    .localGet(0)
                    .refCast(ts.mapType)
                    .localGet(1)
                    .call(cols.fnMapGet)
                    .else_();
            emitRawSlotCall(
                    c, openMap, "get", () -> c.localGet(0).refCast(ts.objectType).localGet(1));
            c.end();
        }
        // open_map_containsKey(m, k)
        {
            WasmCodeBuilder c = dAnyMapContainsKey.code();
            c.localGet(0)
                    .refTest(ts.mapType)
                    .if_(WasmValType.I32)
                    .localGet(0)
                    .refCast(ts.mapType)
                    .localGet(1)
                    .call(cols.fnMapContainsKey)
                    .else_();
            emitRawSlotCall(
                    c,
                    openMap,
                    "containsKey",
                    () -> c.localGet(0).refCast(ts.objectType).localGet(1));
            c.end();
        }
        // open_map_entrySet(m)
        {
            WasmCodeBuilder c = dAnyMapEntrySet.code();
            c.localGet(0)
                    .refTest(ts.mapType)
                    .if_(ts.anyRef())
                    .localGet(0)
                    .refCast(ts.mapType)
                    .call(cols.fnMapEntrySet)
                    .else_();
            emitRawSlotCall(c, openMap, "entrySet", () -> c.localGet(0).refCast(ts.objectType));
            c.end();
        }
    }

    private void emitOpenMapPutAllBody() {
        WasmCollectionOpsGen cols = linker.collections();
        WasmCodeBuilder c = dOpenMapPutAll.code();
        int it = dOpenMapPutAll.addLocal("it", ts.anyRef(), 3);
        int ent = dOpenMapPutAll.addLocal("ent", ts.anyRef(), 3);
        c.localGet(1).refTest(ts.objectType).if_();
        c.localGet(1).call(dAnyMapEntrySet.funcIndex()).call(dAnyIter.funcIndex()).localSet(it);
        c.block()
                .loop()
                .localGet(it)
                .call(dAnyIterHasNext.funcIndex())
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .brIf(1)
                .localGet(it)
                .localGet(2)
                .call(dAnyIterNext.funcIndex())
                .localSet(ent)
                .localGet(0)
                .localGet(ent)
                .call(fnOpenEntryKey)
                .localGet(ent)
                .call(fnOpenEntryVal)
                .localGet(2)
                .call(cols.fnMapPut)
                .drop()
                .br(0)
                .end()
                .end();
        c.end();
    }

    private void emitOpenColEqBody() {
        WasmCodeBuilder c = dOpenColEq.code();
        int ka = dOpenColEq.addLocal("ka", WasmValType.I32, 2);
        int kb = dOpenColEq.addLocal("kb", WasmValType.I32, 2);
        int itA = dOpenColEq.addLocal("itA", ts.anyRef(), 2);
        int itB = dOpenColEq.addLocal("itB", ts.anyRef(), 2);
        int ha = dOpenColEq.addLocal("ha", WasmValType.I32, 2);
        int hb = dOpenColEq.addLocal("hb", WasmValType.I32, 2);
        int ent = dOpenColEq.addLocal("ent", ts.anyRef(), 2);
        int k = dOpenColEq.addLocal("k", ts.anyRef(), 2);
        int v = dOpenColEq.addLocal("v", ts.anyRef(), 2);
        int bv = dOpenColEq.addLocal("bv", ts.anyRef(), 2);

        c.localGet(0).localGet(1).refEq().if_().i32Const(1).return_().end();
        c.localGet(0)
                .call(dClassifyOpen.funcIndex())
                .localTee(ka)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .i32Const(0)
                .return_()
                .end();
        c.localGet(1)
                .call(dClassifyOpen.funcIndex())
                .localTee(kb)
                .localGet(ka)
                .op(WasmInstr.SimpleOp.I32_NE)
                .if_()
                .i32Const(0)
                .return_()
                .end();

        // ENTRY
        c.localGet(ka)
                .i32Const(KIND_ENTRY)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(0)
                .call(fnOpenEntryKey)
                .localGet(1)
                .call(fnOpenEntryKey)
                .call(rt.fnJavaEquals)
                .if_(WasmValType.I32)
                .localGet(0)
                .call(fnOpenEntryVal)
                .localGet(1)
                .call(fnOpenEntryVal)
                .call(rt.fnJavaEquals)
                .else_()
                .i32Const(0)
                .end()
                .return_()
                .end();

        // LIST (iterator-driven step-by-step comparison matching AbstractList.equals)
        c.localGet(ka).i32Const(KIND_LIST).op(WasmInstr.SimpleOp.I32_EQ).if_();
        c.localGet(0).call(dAnyIter.funcIndex()).localSet(itA);
        c.localGet(1).call(dAnyIter.funcIndex()).localSet(itB);
        c.block()
                .loop()
                .localGet(itA)
                .call(dAnyIterHasNext.funcIndex())
                .localSet(ha)
                .localGet(itB)
                .call(dAnyIterHasNext.funcIndex())
                .localTee(hb)
                .localGet(ha)
                .op(WasmInstr.SimpleOp.I32_NE)
                .if_()
                .i32Const(0)
                .return_()
                .end()
                .localGet(ha)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .brIf(1)
                .localGet(itA)
                .i32Const(0)
                .call(dAnyIterNext.funcIndex())
                .localGet(itB)
                .i32Const(0)
                .call(dAnyIterNext.funcIndex())
                .call(rt.fnJavaEquals)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .i32Const(0)
                .return_()
                .end()
                .br(0)
                .end()
                .end();
        c.i32Const(1).return_().end();

        // SET
        c.localGet(ka).i32Const(KIND_SET).op(WasmInstr.SimpleOp.I32_EQ).if_();
        c.localGet(0)
                .call(dAnySetSize.funcIndex())
                .localGet(1)
                .call(dAnySetSize.funcIndex())
                .op(WasmInstr.SimpleOp.I32_NE)
                .if_()
                .i32Const(0)
                .return_()
                .end();
        c.localGet(0).call(dAnyIter.funcIndex()).localSet(itA);
        c.block()
                .loop()
                .localGet(itA)
                .call(dAnyIterHasNext.funcIndex())
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .brIf(1)
                .localGet(1)
                .localGet(itA)
                .i32Const(0)
                .call(dAnyIterNext.funcIndex())
                .call(dAnySetContains.funcIndex())
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .i32Const(0)
                .return_()
                .end()
                .br(0)
                .end()
                .end();
        c.i32Const(1).return_().end();

        // MAP
        c.localGet(0)
                .call(dAnyMapSize.funcIndex())
                .localGet(1)
                .call(dAnyMapSize.funcIndex())
                .op(WasmInstr.SimpleOp.I32_NE)
                .if_()
                .i32Const(0)
                .return_()
                .end();
        c.localGet(0).call(dAnyMapEntrySet.funcIndex()).call(dAnyIter.funcIndex()).localSet(itA);
        c.block()
                .loop()
                .localGet(itA)
                .call(dAnyIterHasNext.funcIndex())
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .brIf(1)
                .localGet(itA)
                .i32Const(0)
                .call(dAnyIterNext.funcIndex())
                .localSet(ent)
                .localGet(ent)
                .call(fnOpenEntryKey)
                .localSet(k)
                .localGet(ent)
                .call(fnOpenEntryVal)
                .localSet(v)
                .localGet(1)
                .localGet(k)
                .call(dAnyMapGet.funcIndex())
                .localSet(bv)
                .localGet(v)
                .localGet(bv)
                .call(rt.fnJavaEquals)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .i32Const(0)
                .return_()
                .end()
                .localGet(v)
                .refIsNull()
                .if_()
                .localGet(1)
                .localGet(k)
                .call(dAnyMapContainsKey.funcIndex())
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .i32Const(0)
                .return_()
                .end()
                .end()
                .br(0)
                .end()
                .end();
        c.i32Const(1);
    }

    private void emitOpenColHashBody() {
        WasmCodeBuilder c = dOpenColHash.code();
        int kind = dOpenColHash.addLocal("kind", WasmValType.I32, 1);
        int h = dOpenColHash.addLocal("h", WasmValType.I32, 1);
        int it = dOpenColHash.addLocal("it", ts.anyRef(), 1);
        int ent = dOpenColHash.addLocal("ent", ts.anyRef(), 1);

        c.localGet(0).call(dClassifyOpen.funcIndex()).localSet(kind);
        // ENTRY
        c.localGet(kind)
                .i32Const(KIND_ENTRY)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(0)
                .call(fnOpenEntryKey)
                .call(rt.fnJavaHash)
                .localGet(0)
                .call(fnOpenEntryVal)
                .call(rt.fnJavaHash)
                .op(WasmInstr.SimpleOp.I32_XOR)
                .return_()
                .end();
        // LIST
        c.localGet(kind).i32Const(KIND_LIST).op(WasmInstr.SimpleOp.I32_EQ).if_();
        c.i32Const(1).localSet(h);
        c.localGet(0).call(dAnyIter.funcIndex()).localSet(it);
        c.block()
                .loop()
                .localGet(it)
                .call(dAnyIterHasNext.funcIndex())
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .brIf(1)
                .localGet(h)
                .i32Const(31)
                .op(WasmInstr.SimpleOp.I32_MUL)
                .localGet(it)
                .i32Const(0)
                .call(dAnyIterNext.funcIndex())
                .call(rt.fnJavaHash)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(h)
                .br(0)
                .end()
                .end();
        c.localGet(h).return_().end();
        // SET
        c.localGet(kind).i32Const(KIND_SET).op(WasmInstr.SimpleOp.I32_EQ).if_();
        c.i32Const(0).localSet(h);
        c.localGet(0).call(dAnyIter.funcIndex()).localSet(it);
        c.block()
                .loop()
                .localGet(it)
                .call(dAnyIterHasNext.funcIndex())
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .brIf(1)
                .localGet(h)
                .localGet(it)
                .i32Const(0)
                .call(dAnyIterNext.funcIndex())
                .call(rt.fnJavaHash)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(h)
                .br(0)
                .end()
                .end();
        c.localGet(h).return_().end();
        // MAP
        c.localGet(kind).i32Const(KIND_MAP).op(WasmInstr.SimpleOp.I32_EQ).if_();
        c.i32Const(0).localSet(h);
        c.localGet(0).call(dAnyMapEntrySet.funcIndex()).call(dAnyIter.funcIndex()).localSet(it);
        c.block()
                .loop()
                .localGet(it)
                .call(dAnyIterHasNext.funcIndex())
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .brIf(1)
                .localGet(it)
                .i32Const(0)
                .call(dAnyIterNext.funcIndex())
                .localSet(ent)
                .localGet(h)
                .localGet(ent)
                .call(fnOpenEntryKey)
                .call(rt.fnJavaHash)
                .localGet(ent)
                .call(fnOpenEntryVal)
                .call(rt.fnJavaHash)
                .op(WasmInstr.SimpleOp.I32_XOR)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(h)
                .br(0)
                .end()
                .end();
        c.localGet(h).return_().end();
        c.i32Const(0);
    }

    private void emitOpenColFmtBody() {
        int gStack = gFmtStack;
        int gDepth = gFmtDepth;

        WasmCodeBuilder c = dOpenColFmt.code();
        int kind = dOpenColFmt.addLocal("kind", WasmValType.I32, 1);
        int out = dOpenColFmt.addLocal("out", WasmValType.refNull(ts.stringType), 1);
        int i = dOpenColFmt.addLocal("i", WasmValType.I32, 1);
        int depth = dOpenColFmt.addLocal("depth", WasmValType.I32, 1);
        int stack = dOpenColFmt.addLocal("stack", WasmValType.refNull(ts.anyArrType), 1);
        int exn = dOpenColFmt.addLocal("exn", WasmValType.EXNREF, 1);
        int it = dOpenColFmt.addLocal("it", ts.anyRef(), 1);
        int elem = dOpenColFmt.addLocal("elem", ts.anyRef(), 1);
        int k = dOpenColFmt.addLocal("k", ts.anyRef(), 1);
        int v = dOpenColFmt.addLocal("v", ts.anyRef(), 1);
        int first = dOpenColFmt.addLocal("first", WasmValType.I32, 1);

        c.localGet(0).call(dClassifyOpen.funcIndex()).localSet(kind);
        // ENTRY -> "k=v"
        c.localGet(kind)
                .i32Const(KIND_ENTRY)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(0)
                .call(fnOpenEntryKey)
                .call(rt.fnFormat);
        rt.emitStringLit(c, "=");
        c.call(rt.fnStrConcat)
                .localGet(0)
                .call(fnOpenEntryVal)
                .call(rt.fnFormat)
                .call(rt.fnStrConcat)
                .return_()
                .end();

        c.globalGet(gStack)
                .refIsNull()
                .if_()
                .i32Const(64)
                .arrayNewDefault(ts.anyArrType)
                .globalSet(gStack)
                .end();
        c.globalGet(gStack).localSet(stack);
        c.globalGet(gDepth).localSet(depth);

        // Cycle check
        c.i32Const(0).localSet(i);
        c.block()
                .loop()
                .localGet(i)
                .localGet(depth)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .brIf(1)
                .localGet(stack)
                .refAsNonNull()
                .localGet(i)
                .arrayGet(ts.anyArrType)
                .localGet(0)
                .refEq()
                .if_()
                .localGet(kind)
                .i32Const(KIND_MAP)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_();
        rt.emitStringLit(c, "(this Map)");
        c.return_().end();
        rt.emitStringLit(c, "(this Collection)");
        c.return_()
                .end()
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(i)
                .br(0)
                .end()
                .end();

        // Push self onto visited stack
        c.localGet(depth)
                .i32Const(64)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(stack)
                .refAsNonNull()
                .localGet(depth)
                .localGet(0)
                .arraySet(ts.anyArrType)
                .localGet(depth)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .globalSet(gDepth)
                .end();

        c.block(); // done
        c.block(WasmValType.EXNREF); // catch_exn
        c.tryTable(List.of(WasmInstr.CatchClause.catchAllRef(0)));

        c.localGet(kind).i32Const(KIND_MAP).op(WasmInstr.SimpleOp.I32_EQ).if_();
        rt.emitStringLit(c, "{");
        c.localSet(out);
        c.i32Const(1).localSet(first);
        c.localGet(0).call(dAnyMapEntrySet.funcIndex()).call(dAnyIter.funcIndex()).localSet(it);
        c.block()
                .loop()
                .localGet(it)
                .call(dAnyIterHasNext.funcIndex())
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .brIf(1)
                .localGet(first)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .localGet(out)
                .refAsNonNull();
        rt.emitStringLit(c, ", ");
        c.call(rt.fnStrConcat).localSet(out).end();
        c.i32Const(0).localSet(first);
        c.localGet(it).i32Const(0).call(dAnyIterNext.funcIndex()).localSet(elem);
        c.localGet(elem).call(fnOpenEntryKey).localSet(k);
        c.localGet(elem).call(fnOpenEntryVal).localSet(v);
        c.localGet(out).refAsNonNull();
        c.localGet(k).localGet(0).refEq().if_(WasmValType.ref(ts.stringType));
        rt.emitStringLit(c, "(this Map)");
        c.else_().localGet(k).call(rt.fnFormat).end();
        c.call(rt.fnStrConcat);
        rt.emitStringLit(c, "=");
        c.call(rt.fnStrConcat);
        c.localGet(v).localGet(0).refEq().if_(WasmValType.ref(ts.stringType));
        rt.emitStringLit(c, "(this Map)");
        c.else_().localGet(v).call(rt.fnFormat).end();
        c.call(rt.fnStrConcat).localSet(out);
        c.br(0).end().end();
        c.localGet(out).refAsNonNull();
        rt.emitStringLit(c, "}");
        c.call(rt.fnStrConcat).localSet(out);
        c.else_();
        // LIST or SET -> "[a, b]"
        rt.emitStringLit(c, "[");
        c.localSet(out);
        c.i32Const(1).localSet(first);
        c.localGet(0).call(dAnyIter.funcIndex()).localSet(it);
        c.block()
                .loop()
                .localGet(it)
                .call(dAnyIterHasNext.funcIndex())
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .brIf(1)
                .localGet(first)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .localGet(out)
                .refAsNonNull();
        rt.emitStringLit(c, ", ");
        c.call(rt.fnStrConcat).localSet(out).end();
        c.i32Const(0).localSet(first);
        c.localGet(it).i32Const(0).call(dAnyIterNext.funcIndex()).localSet(elem);
        c.localGet(out).refAsNonNull();
        c.localGet(elem).localGet(0).refEq().if_(WasmValType.ref(ts.stringType));
        rt.emitStringLit(c, "(this Collection)");
        c.else_().localGet(elem).call(rt.fnFormat).end();
        c.call(rt.fnStrConcat).localSet(out);
        c.br(0).end().end();
        c.localGet(out).refAsNonNull();
        rt.emitStringLit(c, "]");
        c.call(rt.fnStrConcat).localSet(out);
        c.end();

        c.end(); // end try_table
        c.br(1);
        c.end(); // catch_exn
        c.localSet(exn);
        c.localGet(depth)
                .i32Const(64)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(stack)
                .refAsNonNull()
                .localGet(depth)
                .refNull(ts.anyType)
                .arraySet(ts.anyArrType)
                .end();
        c.localGet(depth).globalSet(gDepth);
        c.localGet(exn).refAsNonNull().throwRef();
        c.end(); // done

        c.localGet(depth)
                .i32Const(64)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(stack)
                .refAsNonNull()
                .localGet(depth)
                .refNull(ts.anyType)
                .arraySet(ts.anyArrType)
                .end();
        c.localGet(depth).globalSet(gDepth);
        c.localGet(out).refAsNonNull();
    }
}
