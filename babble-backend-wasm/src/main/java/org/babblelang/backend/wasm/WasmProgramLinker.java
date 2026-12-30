package org.babblelang.backend.wasm;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.CompilationTarget;
import org.babblelang.compiler.GpuMode;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFieldTarget;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirInterface;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.runtime.wasm.WasmArrayOpsGen;
import org.babblelang.runtime.wasm.WasmCollectionOpsGen;
import org.babblelang.runtime.wasm.WasmRangeOpsGen;
import org.babblelang.runtime.wasm.WasmRuntimeGen;
import org.babblelang.runtime.wasm.WasmRuntimeOpsGen;
import org.babblelang.runtime.wasm.WasmStringOpsGen;

/**
 * Whole-program closed-world linker from {@link HirModule}s to a single WebAssembly 3.0 {@link
 * WasmModule} ({@code BIP025-I1}, {@code BIP025-I2}, {@code BIP025-D3}).
 *
 * <p>Resolves module globals, {@code $ModuleVal} exports, classes/records/objects, interfaces &amp;
 * typed {@code $ITable_I}s, functions &amp; closures, generic call trampolines, module
 * initialization guards, and entry-point exports.
 */
public final class WasmProgramLinker {
    public record ModuleInput(
            String key,
            String displayName,
            HirModule hir,
            Map<String, String> staticImports,
            String sourceText) {
        public ModuleInput {
            staticImports = staticImports != null ? Map.copyOf(staticImports) : Map.of();
        }

        public ModuleInput(
                String key, String displayName, HirModule hir, Map<String, String> staticImports) {
            this(key, displayName, hir, staticImports, null);
        }
    }

    /** Result of linking a closed-world Wasm program with runtime span &amp; symbol metadata. */
    public record LinkResult(
            WasmModule module,
            WasmSpanTableGen spanTable,
            Map<Integer, String[]> userFuncSymbols,
            List<WasmHostExports.HostExportSpec> hostExports) {
        public LinkResult {
            userFuncSymbols =
                    userFuncSymbols != null
                            ? java.util.Collections.unmodifiableMap(
                                    new LinkedHashMap<>(userFuncSymbols))
                            : Map.of();
            hostExports = hostExports != null ? List.copyOf(hostExports) : List.of();
        }

        public LinkResult(
                WasmModule module,
                WasmSpanTableGen spanTable,
                Map<Integer, String[]> userFuncSymbols) {
            this(module, spanTable, userFuncSymbols, List.of());
        }
    }

    /** Metadata for one compiled Babble function, class method, or interface default method. */
    public static final class FuncInfo {
        public final int moduleIndex;
        public final HirFunction hir;
        public final int directFuncIdx;
        public final WasmModule.FuncDef directFuncDef;
        public final int genericFuncIdx;
        public final WasmModule.FuncDef genericFuncDef;
        public final int
                closureStructType; // -1 if capture-free (uses $FnBase) or class/interface method
        public final int singletonGlobalIdx; // >= 0 if capture-free standalone function
        public final List<WasmValType> captureFieldTypes;
        public final boolean hasEnvParam;
        public final boolean hasThisParam;
        public final WasmObjectSystem.ClassInfo
                ownerClass; // non-null for class/record/object methods
        public final WasmObjectSystem.IfaceInfo
                ownerIface; // non-null for interface default methods
        public final boolean isInterfaceDefault;
        public final boolean hasOptMaskParam;
        public final boolean hasBoxedMissingOptParams;

        /**
         * Per HIR parameter, the heap type its direct signature declares as {@code (ref null $T)},
         * or -1 for an unboxed scalar or {@code $Any} ({@code BIP071-D11}).
         */
        public int[] paramRefTypes = new int[0];

        /**
         * Casts the boxed argument on the stack to parameter {@code i}'s declared type; a no-op for
         * an untyped parameter, and dropped by {@link WasmCodeBuilder} when the argument is a local
         * already of that type.
         */
        public void castArg(WasmCodeBuilder c, int i) {
            if (i >= 0 && i < paramRefTypes.length && paramRefTypes[i] >= 0) {
                c.refCastNull(paramRefTypes[i]);
            }
        }

        FuncInfo(
                int moduleIndex,
                HirFunction hir,
                WasmModule.FuncDef directFuncDef,
                WasmModule.FuncDef genericFuncDef,
                int closureStructType,
                int singletonGlobalIdx,
                List<WasmValType> captureFieldTypes,
                boolean hasEnvParam,
                boolean hasThisParam,
                WasmObjectSystem.ClassInfo ownerClass,
                WasmObjectSystem.IfaceInfo ownerIface,
                boolean isInterfaceDefault,
                boolean hasOptMaskParam,
                boolean hasBoxedMissingOptParams) {
            this.moduleIndex = moduleIndex;
            this.hir = hir;
            this.directFuncIdx = directFuncDef.funcIndex();
            this.directFuncDef = directFuncDef;
            this.genericFuncIdx = genericFuncDef != null ? genericFuncDef.funcIndex() : -1;
            this.genericFuncDef = genericFuncDef;
            this.closureStructType = closureStructType;
            this.singletonGlobalIdx = singletonGlobalIdx;
            this.captureFieldTypes = List.copyOf(captureFieldTypes);
            this.hasEnvParam = hasEnvParam;
            this.hasThisParam = hasThisParam;
            this.ownerClass = ownerClass;
            this.ownerIface = ownerIface;
            this.isInterfaceDefault = isInterfaceDefault;
            this.hasOptMaskParam = hasOptMaskParam;
            this.hasBoxedMissingOptParams = hasBoxedMissingOptParams;
        }

        public WasmObjectSystem.ClassInfo staticOwnerClass;
        public WasmObjectSystem.IfaceInfo staticOwnerIface;

        /**
         * The {@code $ITable_I} slot signature this class method is declared with, receiver erased
         * to {@code (ref $Object)} and cast once on entry, or -1 ({@code BIP025-D7}).
         */
        public int erasedSlotSig = -1;

        /**
         * The closure field holding the class or interface value of the evaluation whose static
         * block created this static method, or -1 (BIP032 round 19: a class expression evaluated
         * more than once has statics per evaluation).
         */
        public int staticThisEnvField = -1;
    }

    /**
     * Whether {@code cv} is a {@code BIP034-I5} value-captured immutable {@code def} (no {@code
     * $Cell}).
     */
    public static boolean isValueCapture(HirVar cv) {
        return cv != null && cv.capturedByValue() && !cv.cell();
    }

    /**
     * Typed WebAssembly global backing a module-level {@code def} or {@code var} ({@code
     * BIP071-D14}).
     */
    public record ModuleGlobal(
            int ownerModIndex,
            int globalIdx,
            org.babblelang.analysis.model.PrimitiveKind kind,
            int refTypeIdx,
            WasmValType valType,
            org.babblelang.ir.hir.HirFlagSetMeta flagSet,
            int initFlagGlobalIdx) {
        public boolean needsUndefinedCheck() {
            return initFlagGlobalIdx >= 0;
        }
    }

    /** Per-module linked state: top-level globals, ModuleVal, init function, and function table. */
    public static final class ModuleLinkInfo {
        public final int index;
        public final ModuleInput input;
        public final Map<String, Integer> topLevelGlobals = new LinkedHashMap<>();
        public final Map<String, ModuleGlobal> moduleGlobals = new LinkedHashMap<>();
        public final Map<String, Integer> topLevelDefIndex = new LinkedHashMap<>();
        public final Set<String> immutableTopLevelNames = new HashSet<>();
        public final Map<String, Object> immutableTopLevelConsts = new LinkedHashMap<>();
        public final Map<String, ModuleLinkInfo> immutableModuleImports = new LinkedHashMap<>();
        public final Map<String, FuncInfo> immutableTopLevelFuncs = new LinkedHashMap<>();
        public final Map<String, WasmObjectSystem.ClassInfo> immutableTopLevelClasses =
                new LinkedHashMap<>();
        public final Map<Integer, Integer> funcOwnerTopLevelStmtIdx = new HashMap<>();
        public final Map<Integer, Integer> classOwnerTopLevelStmtIdx = new HashMap<>();
        public final Map<Integer, FuncInfo> functions = new LinkedHashMap<>();
        public final Set<Integer> interfaceDefaultFuncIds = new HashSet<>();
        public final Map<Integer, Integer> interfaceDefaultOwnerIfaceId = new LinkedHashMap<>();
        public int initStateGlobalIdx; // 0 = uninit, 1 = initing, 2 = done
        public int modValGlobalIdx; // (mut (ref null $ModuleVal))
        public int initFuncIdx;
        public WasmModule.FuncDef initFuncDef;

        ModuleLinkInfo(int index, ModuleInput input) {
            this.index = index;
            this.input = input;
            for (HirInterface hi : input.hir().interfaces().values()) {
                for (int id : hi.defaultFunctionIds().values()) {
                    interfaceDefaultFuncIds.add(id);
                    interfaceDefaultOwnerIfaceId.put(id, hi.id());
                }
                for (List<Integer> ids : hi.defaultOverloadFunctionIds().values()) {
                    for (int id : ids) {
                        if (id >= 0) {
                            interfaceDefaultFuncIds.add(id);
                            interfaceDefaultOwnerIfaceId.put(id, hi.id());
                        }
                    }
                }
            }
        }
    }

    /**
     * Bound Wasm host import declared via {@code axiom wasm.<mod>.<name>: fn ...} ({@code
     * BIP025-D9}).
     */
    public record WasmImportBinding(
            org.babblelang.analysis.model.LoweringTargets.WasmImportSpec spec, int funcIdx) {}

    private final List<ModuleInput> inputs;
    private final CompilationTarget target;
    private final boolean debug;
    private final int optLevel;
    private final GpuMode gpuMode;
    private final WasmSpanTableGen spanTable;
    private final Map<Integer, String[]> userFuncSymbols = new LinkedHashMap<>();
    private final WasmModule mod;
    private final WasmTypeSystem ts;
    private final Map<String, WasmImportBinding> wasmImports = new LinkedHashMap<>();
    private final List<org.babblelang.analysis.model.LoweringTargets.WasmImportSpec>
            deferredNoopGpuImports = new ArrayList<>();
    private boolean usesByteArrayHostImports;
    private final WasmRuntimeGen rt;
    private final WasmOpenCollectionGen openCols;
    private final org.babblelang.runtime.wasm.WasmLinearMemoryGen linearMem;
    private final org.babblelang.runtime.wasm.WasmGpuRuntimeGen gpuRuntime;
    private final org.babblelang.runtime.wasm.WasmSimdKernelsGen simdKernels;
    private final org.babblelang.runtime.wasm.WasmLinearByteKernelsGen linearByteKernels;
    private final org.babblelang.runtime.wasm.WasmSharedMemGen sharedMem;
    private WasmLinearSpecializer linearSpecializer;
    private WasmLinearOwnerSpecializer linearOwnerSpecializer;
    private final WasmRuntimeOpsGen ops;
    private final WasmArrayOpsGen arrOps;
    private final WasmStringOpsGen strOps;
    private final WasmCollectionOpsGen colOps;
    private final WasmRangeOpsGen rangeOps;
    private final org.babblelang.runtime.wasm.WasmTupleOpsGen tupleOps;
    private final org.babblelang.runtime.wasm.WasmSliceOpsGen sliceOps;
    private final org.babblelang.runtime.wasm.WasmTensorCoreGen tensorCore;
    private final org.babblelang.runtime.wasm.WasmTensorViewGen tensorViews;
    private final org.babblelang.runtime.wasm.WasmTensorOpsGen tensorOps;
    private final org.babblelang.runtime.wasm.WasmNdSeqBlasGen ndSeqBlas;
    private final org.babblelang.runtime.wasm.WasmNdSeqOpsGen ndSeqOps;
    private final org.babblelang.runtime.wasm.WasmNdSeqBridgeGen ndSeqBridge;
    private final org.babblelang.runtime.wasm.WasmGpuTensorGen gpuTensor;
    private final org.babblelang.runtime.wasm.WasmGpuMatmulGen gpuMatmul;
    private final org.babblelang.runtime.wasm.WasmTensorAdOpsGen tensorAdOps;
    private final WasmObjectSystem objects;
    private final WasmEnumSystem enums;
    private final WasmFlagSetSystem flagSets;
    private final List<ModuleLinkInfo> linkedModules = new ArrayList<>();
    private final Map<String, ModuleLinkInfo> modulesByKey = new LinkedHashMap<>();
    private final WasmModule.FuncDef fnInitSingletonsDef;
    private final List<WasmModulePruner.SingletonInit> pendingSingletons = new ArrayList<>();

    private WasmProgramLinker(
            List<ModuleInput> inputs,
            CompilationTarget target,
            boolean debug,
            int optLevel,
            GpuMode gpuMode) {
        this.inputs = List.copyOf(inputs);
        this.target = target;
        this.debug = debug;
        this.optLevel = optLevel;
        this.gpuMode =
                (target == CompilationTarget.WASM_JS && gpuMode != null) ? gpuMode : GpuMode.NONE;
        this.spanTable = new WasmSpanTableGen(debug);
        String modName = inputs.isEmpty() ? "babble" : sanitizeName(inputs.get(0).displayName());
        this.mod = new WasmModule(modName);
        this.ts = new WasmTypeSystem(mod, target, this.gpuMode.isEnabled());
        declareUserWasmImports();
        mod.markRuntimeStart();
        org.babblelang.runtime.wasm.WasmGpuRuntimeGen.Imports gpuImports =
                this.gpuMode.isEnabled()
                        ? org.babblelang.runtime.wasm.WasmGpuRuntimeGen.declareImports(
                                mod,
                                ts,
                                (modNameKey, fieldName) -> {
                                    WasmImportBinding b =
                                            wasmImports.get(modNameKey + "." + fieldName);
                                    return b != null ? b.funcIdx() : null;
                                })
                        : null;
        this.rt = new WasmRuntimeGen(mod, ts, target);
        emitDeferredNoopGpuImports();
        WasmOpenCollectionGen.Flags openFlags = WasmOpenCollectionGen.Flags.analyze(this.inputs);
        this.openCols = new WasmOpenCollectionGen(this, mod, ts, rt, openFlags);
        this.linearMem = new org.babblelang.runtime.wasm.WasmLinearMemoryGen(mod, ts, rt);
        this.gpuRuntime =
                gpuImports != null
                        ? new org.babblelang.runtime.wasm.WasmGpuRuntimeGen(
                                mod, ts, rt, linearMem, this.gpuMode, gpuImports)
                        : null;
        this.simdKernels = new org.babblelang.runtime.wasm.WasmSimdKernelsGen(mod, ts, linearMem);
        this.linearByteKernels =
                new org.babblelang.runtime.wasm.WasmLinearByteKernelsGen(mod, ts, linearMem);
        this.sharedMem = new org.babblelang.runtime.wasm.WasmSharedMemGen(mod, ts);
        this.ops =
                new WasmRuntimeOpsGen(
                        mod,
                        ts,
                        rt,
                        target,
                        openCols.fnIsOpenBuiltin,
                        openCols.fnOpenEntryKey,
                        openCols.fnOpenEntryVal);
        this.arrOps = new WasmArrayOpsGen(mod, ts, rt, ops, openCols.fnIsOpenCoreElem);
        this.strOps = new WasmStringOpsGen(mod, ts, rt, arrOps);
        this.rangeOps = new WasmRangeOpsGen(mod, ts, rt);
        this.colOps =
                new WasmCollectionOpsGen(
                        mod, ts, rt, rangeOps, openCols.fnOpenColEq, openCols.fnOpenMapPutAll);
        this.tupleOps = new org.babblelang.runtime.wasm.WasmTupleOpsGen(mod, ts, rt, colOps);
        this.sliceOps =
                new org.babblelang.runtime.wasm.WasmSliceOpsGen(
                        mod, ts, rt, arrOps, colOps, tupleOps);
        this.sliceOps.setSimdKernels(linearMem, simdKernels);
        this.tensorCore =
                new org.babblelang.runtime.wasm.WasmTensorCoreGen(mod, ts, rt, arrOps, gpuRuntime);
        this.tensorViews =
                new org.babblelang.runtime.wasm.WasmTensorViewGen(mod, ts, rt, tensorCore);
        this.tensorOps =
                new org.babblelang.runtime.wasm.WasmTensorOpsGen(
                        mod, ts, rt, tensorCore, tensorViews, simdKernels);
        this.ndSeqBlas =
                new org.babblelang.runtime.wasm.WasmNdSeqBlasGen(mod, ts, rt, sliceOps, tensorCore);
        this.sliceOps.setNdBlas(ndSeqBlas);
        this.ndSeqOps =
                new org.babblelang.runtime.wasm.WasmNdSeqOpsGen(
                        mod, ts, rt, arrOps, colOps, sliceOps, tensorCore, ndSeqBlas);
        this.ndSeqBridge =
                new org.babblelang.runtime.wasm.WasmNdSeqBridgeGen(
                        mod, ts, rt, arrOps, tensorCore, tensorViews, ndSeqOps, ndSeqBlas);
        this.sliceOps.emitPolymorphicBodies(
                ndSeqBridge.fnNdEq,
                ndSeqBridge.fnNdHash,
                ndSeqBridge.fnNdFmt,
                ndSeqOps.fnSameBackingDomain);
        this.ops.emitDescribeTypeBody(ndSeqBridge.fnDescribeSeqType);
        this.gpuTensor =
                this.gpuRuntime != null
                        ? new org.babblelang.runtime.wasm.WasmGpuTensorGen(
                                gpuRuntime, tensorCore, tensorViews, tensorOps)
                        : null;
        this.gpuMatmul =
                this.gpuRuntime != null
                        ? new org.babblelang.runtime.wasm.WasmGpuMatmulGen(
                                gpuRuntime, tensorCore, tensorViews, tensorOps, gpuTensor)
                        : null;
        this.tensorAdOps =
                new org.babblelang.runtime.wasm.WasmTensorAdOpsGen(
                        mod, ts, rt, tensorCore, tensorViews, gpuTensor);
        this.ops.setCollections(colOps);
        this.ops.setTuples(tupleOps);
        this.objects = new WasmObjectSystem(this);
        this.enums = new WasmEnumSystem(this);
        this.flagSets = new WasmFlagSetSystem(this);
        if (!openCols.hasAny()) {
            this.arrOps.emitTdSubtypeBody(objects);
        }
        this.ops.emitClassofWithTable(objects.gClassVals);
        this.fnInitSingletonsDef =
                mod.addFunction("init_fn_singletons", ts.internFuncType(List.of(), List.of()));
        mod.markProgramStart();
    }

    private void declareUserWasmImports() {
        if (target != CompilationTarget.WASM_JS) {
            return;
        }
        for (ModuleInput in : inputs) {
            for (var spec : in.hir().wasmImports()) {
                String key = spec.module() + "." + spec.name();
                if (wasmImports.containsKey(key)) {
                    continue;
                }
                if (!gpuMode.isEnabled() && "babble_gpu".equals(spec.module())) {
                    // Under --gpu=none, std/gpu.wasm-js.ba folds to internal no-op stubs so zero
                    // babble_gpu host imports are emitted (BIP092-D1).
                    deferredNoopGpuImports.add(spec);
                    continue;
                }
                List<WasmValType> params = buildWasmImportParams(spec, true);
                List<WasmValType> results = buildWasmImportResults(spec, true);
                int sigIdx = ts.internFuncType(params, results);
                int fidx =
                        mod.addFuncImport(
                                spec.module(),
                                spec.name(),
                                sigIdx,
                                "wasm_"
                                        + sanitizeName(spec.module())
                                        + "_"
                                        + sanitizeName(spec.name()));
                wasmImports.put(key, new WasmImportBinding(spec, fidx));
            }
        }
    }

    private List<WasmValType> buildWasmImportParams(
            org.babblelang.analysis.model.LoweringTargets.WasmImportSpec spec,
            boolean trackByteArrays) {
        List<WasmValType> params = new ArrayList<>(spec.paramKinds().length);
        for (int i = 0; i < spec.paramKinds().length; i++) {
            if (spec.paramIsString()[i]) {
                params.add(WasmValType.EXTERNREF);
            } else if (spec.paramIsByteArray()[i]) {
                params.add(WasmValType.refNull(ts.i8ArrType));
                if (trackByteArrays) {
                    usesByteArrayHostImports = true;
                }
            } else if (spec.paramKinds()[i] != org.babblelang.analysis.model.PrimitiveKind.NONE) {
                params.add(ts.valTypeFor(spec.paramKinds()[i]));
            } else {
                params.add(WasmValType.EXTERNREF);
            }
        }
        return params;
    }

    private List<WasmValType> buildWasmImportResults(
            org.babblelang.analysis.model.LoweringTargets.WasmImportSpec spec,
            boolean trackByteArrays) {
        if (spec.returnIsVoid()) {
            return List.of();
        }
        if (spec.returnIsString()) {
            return List.of(WasmValType.EXTERNREF);
        }
        if (spec.returnIsByteArray()) {
            if (trackByteArrays) {
                usesByteArrayHostImports = true;
            }
            return List.of(WasmValType.refNull(ts.i8ArrType));
        }
        if (spec.returnKind() != org.babblelang.analysis.model.PrimitiveKind.NONE) {
            return List.of(ts.valTypeFor(spec.returnKind()));
        }
        return List.of(WasmValType.EXTERNREF);
    }

    private void emitDeferredNoopGpuImports() {
        for (var spec : deferredNoopGpuImports) {
            String key = spec.module() + "." + spec.name();
            if (wasmImports.containsKey(key)) {
                continue;
            }
            // For string returns under --gpu=none, return null externref? Wait: WasmCallEmitter
            // calls extern.convert_any / js-string import on externref! Let's return empty $String
            // or handle string in WasmCallEmitter, or call js-string empty externref!
            List<WasmValType> params = buildWasmImportParams(spec, false);
            List<WasmValType> results = buildWasmImportResults(spec, false);
            int sigIdx = ts.internFuncType(params, results);
            WasmModule.FuncDef stub =
                    mod.addFunction("gpu_noop_" + sanitizeName(spec.name()), sigIdx);
            if (!results.isEmpty()) {
                WasmValType r = results.get(0);
                if (r == WasmValType.I32) {
                    stub.code().i32Const(0);
                } else if (r == WasmValType.I64) {
                    stub.code().i64Const(0L);
                } else if (r == WasmValType.F32) {
                    stub.code().f32Const(0.0f);
                } else if (r == WasmValType.F64) {
                    stub.code().f64Const(0.0);
                } else if (r == WasmValType.EXTERNREF) {
                    if (spec.returnIsString()) {
                        rt.emitStringLit(stub.code(), "");
                        stub.code().call(rt.fnToExternStr);
                    } else {
                        stub.code().refNull(WasmValType.HeapType.Abstract.EXTERN);
                    }
                } else if (r instanceof WasmValType.Ref ref) {
                    stub.code().refNull(ref.heapType());
                }
            }
            wasmImports.put(key, new WasmImportBinding(spec, stub.funcIndex()));
        }
    }

    public WasmImportBinding wasmImport(String module, String name) {
        return wasmImports.get(module + "." + name);
    }

    public static WasmModule link(List<ModuleInput> inputs, CompilationTarget target) {
        return linkWithMetadata(inputs, target, false).module();
    }

    public static LinkResult linkWithMetadata(
            List<ModuleInput> inputs, CompilationTarget target, boolean debug) {
        return linkWithMetadata(inputs, target, debug, 1);
    }

    public static LinkResult linkWithMetadata(
            List<ModuleInput> inputs, CompilationTarget target, boolean debug, int optLevel) {
        return linkWithMetadata(inputs, target, debug, optLevel, GpuMode.NONE);
    }

    public static LinkResult linkWithMetadata(
            List<ModuleInput> inputs,
            CompilationTarget target,
            boolean debug,
            int optLevel,
            GpuMode gpuMode) {
        WasmProgramLinker linker = new WasmProgramLinker(inputs, target, debug, optLevel, gpuMode);
        linker.build();
        linker.mod.pruneUnusedLocals();
        return new LinkResult(
                linker.mod, linker.spanTable, linker.userFuncSymbols, linker.hostExports);
    }

    private List<WasmHostExports.HostExportSpec> hostExports = List.of();

    public boolean isDebug() {
        return debug;
    }

    public WasmSpanTableGen spanTable() {
        return spanTable;
    }

    private static String stripConstCloneSuffix(String name) {
        int idx = name.indexOf("$cc");
        return idx > 0 ? name.substring(0, idx) : name;
    }

    public void registerUserFunc(int funcIndex, String moduleName, String symbolName) {
        if (funcIndex >= 0) {
            userFuncSymbols.put(
                    funcIndex,
                    new String[] {
                        moduleName != null ? moduleName : "<input>",
                        symbolName != null && !symbolName.isEmpty() ? symbolName : "<fn>"
                    });
        }
    }

    public String userFuncSymbol(int funcIndex) {
        String[] entry = userFuncSymbols.get(funcIndex);
        return entry != null ? entry[1] : "<module>";
    }

    public WasmModule module() {
        return mod;
    }

    public List<ModuleLinkInfo> linkedModules() {
        return java.util.Collections.unmodifiableList(linkedModules);
    }

    public WasmTypeSystem types() {
        return ts;
    }

    public WasmRuntimeGen runtime() {
        return rt;
    }

    public WasmOpenCollectionGen openCollections() {
        return openCols;
    }

    public org.babblelang.runtime.wasm.WasmLinearMemoryGen linearMem() {
        return linearMem;
    }

    public org.babblelang.runtime.wasm.WasmGpuRuntimeGen gpuRuntime() {
        return gpuRuntime;
    }

    public GpuMode gpuMode() {
        return gpuMode;
    }

    public org.babblelang.runtime.wasm.WasmSimdKernelsGen simdKernels() {
        return simdKernels;
    }

    public org.babblelang.runtime.wasm.WasmLinearByteKernelsGen linearByteKernels() {
        return linearByteKernels;
    }

    public WasmLinearSpecializer linearSpecializer() {
        return linearSpecializer;
    }

    public WasmLinearOwnerSpecializer linearOwnerSpecializer() {
        return linearOwnerSpecializer;
    }

    public int optLevel() {
        return optLevel;
    }

    public org.babblelang.runtime.wasm.WasmSharedMemGen sharedMem() {
        return sharedMem;
    }

    public WasmRuntimeOpsGen ops() {
        return ops;
    }

    public WasmArrayOpsGen arrays() {
        return arrOps;
    }

    public WasmStringOpsGen strings() {
        return strOps;
    }

    public WasmCollectionOpsGen collections() {
        return colOps;
    }

    public WasmRangeOpsGen ranges() {
        return rangeOps;
    }

    public org.babblelang.runtime.wasm.WasmTupleOpsGen tuples() {
        return tupleOps;
    }

    public org.babblelang.runtime.wasm.WasmSliceOpsGen slices() {
        return sliceOps;
    }

    public org.babblelang.runtime.wasm.WasmNdSeqBlasGen ndSeqBlas() {
        return ndSeqBlas;
    }

    public org.babblelang.runtime.wasm.WasmNdSeqOpsGen ndSeqOps() {
        return ndSeqOps;
    }

    public org.babblelang.runtime.wasm.WasmNdSeqBridgeGen ndSeqBridge() {
        return ndSeqBridge;
    }

    public org.babblelang.runtime.wasm.WasmTensorCoreGen tensorCore() {
        return tensorCore;
    }

    public org.babblelang.runtime.wasm.WasmTensorViewGen tensorViews() {
        return tensorViews;
    }

    public org.babblelang.runtime.wasm.WasmTensorOpsGen tensorOps() {
        return tensorOps;
    }

    public org.babblelang.runtime.wasm.WasmGpuTensorGen gpuTensor() {
        return gpuTensor;
    }

    public org.babblelang.runtime.wasm.WasmGpuMatmulGen gpuMatmul() {
        return gpuMatmul;
    }

    public org.babblelang.runtime.wasm.WasmTensorAdOpsGen tensorAdOps() {
        return tensorAdOps;
    }

    public WasmObjectSystem objects() {
        return objects;
    }

    public WasmEnumSystem enums() {
        return enums;
    }

    public WasmFlagSetSystem flagSets() {
        return flagSets;
    }

    public CompilationTarget target() {
        return target;
    }

    public ModuleLinkInfo moduleInfo(int index) {
        return linkedModules.get(index);
    }

    public ModuleLinkInfo moduleByKey(String key) {
        return modulesByKey.get(key);
    }

    private void build() {
        // Phase 1a: Create ModuleLinkInfo shells and top-level globals for every module
        for (int m = 0; m < inputs.size(); m++) {
            ModuleInput in = inputs.get(m);
            ModuleLinkInfo info = new ModuleLinkInfo(m, in);
            linkedModules.add(info);
            modulesByKey.put(in.key(), info);
            modulesByKey.put(in.hir().moduleId(), info);

            info.initStateGlobalIdx =
                    mod.addGlobal(
                            "M" + m + "_state",
                            WasmValType.I32,
                            true,
                            List.of(new WasmInstr.I32Const(0)));
            info.modValGlobalIdx =
                    mod.addGlobal(
                            "M" + m + "_mod",
                            WasmValType.refNull(ts.moduleValType),
                            true,
                            ts.defaultConstExpr(WasmValType.refNull(ts.moduleValType)));

            for (String name : in.hir().topLevelDeclaredNames()) {
                int g =
                        mod.addGlobal(
                                "M" + m + "_g_" + sanitizeName(name),
                                ts.anyRef(),
                                true,
                                ts.defaultConstExpr(ts.anyRef()));
                info.topLevelGlobals.put(name, g);
            }
            for (String exp : in.hir().exports()) {
                if (!info.topLevelGlobals.containsKey(exp)) {
                    int g =
                            mod.addGlobal(
                                    "M" + m + "_g_" + sanitizeName(exp),
                                    ts.anyRef(),
                                    true,
                                    ts.defaultConstExpr(ts.anyRef()));
                    info.topLevelGlobals.put(exp, g);
                }
            }
            for (HirExpr stmt : in.hir().topLevelStatements()) {
                if (stmt instanceof HirExpr.Def d
                        && d.var() == null
                        && !info.topLevelGlobals.containsKey(d.name())) {
                    int g =
                            mod.addGlobal(
                                    "M" + m + "_g_" + sanitizeName(d.name()),
                                    ts.anyRef(),
                                    true,
                                    ts.defaultConstExpr(ts.anyRef()));
                    info.topLevelGlobals.put(d.name(), g);
                }
            }

            int initSig = ts.internFuncType(List.of(), List.of(ts.anyRef()));
            info.initFuncDef = mod.addFunction("M" + m + "_init", initSig);
            registerUserFunc(info.initFuncDef.funcIndex(), info.input.displayName(), "<module>");
            info.initFuncIdx = info.initFuncDef.funcIndex();
        }

        // Phase 1b: Declare all interfaces, classes, records, objects, bitsets & itables globally
        objects.declareAll(linkedModules);
        openCols.bindInterfaces(objects);
        if (openCols.hasAny()) {
            arrOps.emitTdSubtypeBody(objects);
        }
        enums.declareAll();

        // Phase 1c: Declare all functions, class methods, and interface default methods
        for (ModuleLinkInfo info : linkedModules) {
            Set<Integer> perEvalStatics = perEvalStaticMethodIds(info);
            Map<Integer, String> staticOwnerNames = new HashMap<>();
            for (HirClass hc : info.input.hir().classes().values()) {
                if (hc.staticBlock() != null) {
                    Set<Integer> fnIds = new HashSet<>();
                    collectStaticFnIds(hc.staticBlock().body(), fnIds);
                    String ownerDisp = hc.displayName();
                    for (int fnId : fnIds) {
                        staticOwnerNames.put(fnId, ownerDisp);
                    }
                }
            }
            for (HirInterface hi : info.input.hir().interfaces().values()) {
                if (hi.staticBlock() != null) {
                    Set<Integer> fnIds = new HashSet<>();
                    collectStaticFnIds(hi.staticBlock().body(), fnIds);
                    String ownerDisp = hi.displayName();
                    for (int fnId : fnIds) {
                        staticOwnerNames.put(fnId, ownerDisp);
                    }
                }
            }
            for (HirFunction fn : info.input.hir().functions().values()) {
                declareFunction(
                        info, fn, perEvalStatics.contains(fn.id()), staticOwnerNames.get(fn.id()));
            }
            for (HirClass hc : info.input.hir().classes().values()) {
                if (hc.staticBlock() != null) {
                    WasmObjectSystem.ClassInfo ci = objects.classByLocal(info.index, hc.id());
                    markStaticMethods(info, hc.staticBlock().body(), ci, null);
                }
            }
            for (HirInterface hi : info.input.hir().interfaces().values()) {
                if (hi.staticBlock() != null) {
                    WasmObjectSystem.IfaceInfo ii = objects.ifaceByLocal(info.index, hi.id());
                    markStaticMethods(info, hi.staticBlock().body(), null, ii);
                }
            }
        }
        WasmModuleGlobalAnalyzer.linkModuleGlobals(this, linkedModules);
        indexImmutableStaticBindings();
        if (optLevel >= 2) {
            this.linearSpecializer = WasmLinearSpecializer.analyze(this);
            this.linearOwnerSpecializer =
                    WasmLinearOwnerSpecializer.analyze(this, this.linearSpecializer);
            this.linearSpecializer.setOwnerSpecializer(this.linearOwnerSpecializer);
        }

        // Phase 2: Emit all function/method bodies, constructors, vtable hooks, itables, and module
        // inits
        WasmCallEmitter callEmitter = new WasmCallEmitter(this);
        WasmFuncEmitter funcEmitter = new WasmFuncEmitter(this, callEmitter);
        callEmitter.setFuncEmitter(funcEmitter);

        for (ModuleLinkInfo info : linkedModules) {
            for (FuncInfo fi : info.functions.values()) {
                if (!org.babblelang.runtime.wasm.WasmLinearBufferIntrinsicGen.tryEmitIntrinsic(
                        this, info, fi)) {
                    funcEmitter.emitFunction(info, fi);
                }
                if (fi.genericFuncDef != null) {
                    callEmitter.emitGenericTrampoline(info, fi);
                }
            }
        }
        objects.emitAll(funcEmitter, callEmitter);
        openCols.emitBodies();
        enums.emitAll();

        for (ModuleLinkInfo info : linkedModules) {
            funcEmitter.emitModuleInit(info);
        }

        while ((this.linearSpecializer != null && this.linearSpecializer.hasPendingClones())
                || (this.linearOwnerSpecializer != null
                        && this.linearOwnerSpecializer.hasPendingCtors())) {
            if (this.linearSpecializer != null) {
                this.linearSpecializer.emitPendingClones(funcEmitter);
            }
            if (this.linearOwnerSpecializer != null) {
                this.linearOwnerSpecializer.emitDropsAndPendingCtors(funcEmitter.constructors());
            }
        }
        if (this.linearOwnerSpecializer != null) {
            this.linearOwnerSpecializer.emitDropsAndPendingCtors(funcEmitter.constructors());
        }

        // Phase 3: Emit entry-point exports (_start stub, _babble_run, and result/error readers)
        WasmModule.FuncDef startFn = emitEntryPoints();

        // Phase 3b: Emit deferred SIMD matmul bodies and passive WGSL shaders (BIP089-D1,
        // BIP092-D11)
        tensorOps.finalizeMatmulBodies();
        if (gpuRuntime != null) {
            gpuRuntime.finalizeShadersAndExports();
        }

        // Phase 4: Closed-world gating, deferred init/string finalization, and reachability pruning
        WasmModulePruner.finalizeAndPrune(
                this, startFn, fnInitSingletonsDef, pendingSingletons, userFuncSymbols);
    }

    /** The static methods of the classes and interfaces evaluated more than once. */
    private Set<Integer> perEvalStaticMethodIds(ModuleLinkInfo info) {
        Set<Integer> ids = new java.util.HashSet<>();
        for (HirClass hc : info.input.hir().classes().values()) {
            WasmObjectSystem.ClassInfo ci = objects.classByLocal(info.index, hc.id());
            if (hc.staticBlock() != null && ci != null && ci.perEval) {
                collectStaticFnIds(hc.staticBlock().body(), ids);
            }
        }
        for (HirInterface hi : info.input.hir().interfaces().values()) {
            WasmObjectSystem.IfaceInfo ii = objects.ifaceByLocal(info.index, hi.id());
            if (hi.staticBlock() != null && ii != null && ii.perEval) {
                collectStaticFnIds(hi.staticBlock().body(), ids);
            }
        }
        return ids;
    }

    private static void collectStaticFnIds(List<HirExpr> stmts, Set<Integer> ids) {
        for (HirExpr e : stmts) {
            if (e instanceof HirExpr.Def d && d.value() != null) {
                collectFnRefIds(d.value(), ids);
            }
        }
    }

    private static void collectFnRefIds(HirExpr expr, Set<Integer> ids) {
        HirExpr u = unwrapTypeApply(expr);
        if (u instanceof HirExpr.FunctionRef fr) {
            ids.add(fr.functionId());
        } else if (u instanceof HirExpr.MakeOverloadSet ov) {
            for (HirExpr op : ov.operands()) {
                collectFnRefIds(op, ids);
            }
        }
    }

    private static void markStaticMethods(
            ModuleLinkInfo info,
            List<HirExpr> stmts,
            WasmObjectSystem.ClassInfo ci,
            WasmObjectSystem.IfaceInfo ii) {
        for (HirExpr e : stmts) {
            if (e instanceof HirExpr.Def d && d.value() != null) {
                markStaticFnExpr(info, d.value(), ci, ii);
            }
        }
    }

    private static void markStaticFnExpr(
            ModuleLinkInfo info,
            HirExpr expr,
            WasmObjectSystem.ClassInfo ci,
            WasmObjectSystem.IfaceInfo ii) {
        if (expr instanceof HirExpr.FunctionRef fr) {
            FuncInfo fi = info.functions.get(fr.functionId());
            if (fi != null) {
                fi.staticOwnerClass = ci;
                fi.staticOwnerIface = ii;
            }
        } else if (expr instanceof HirExpr.MakeOverloadSet ov) {
            for (HirExpr op : ov.operands()) {
                markStaticFnExpr(info, op, ci, ii);
            }
        }
    }

    /**
     * Indexes immutable top-level module imports, functions, classes, and class static methods
     * across the closed-world module DAG so {@link WasmCallEmitter} can emit direct typed Wasm
     * {@code call} instructions instead of runtime {@code $ModuleVal}/{@code $ClassVal} lookups and
     * {@code $generic} boxing arrays.
     */
    private void indexImmutableStaticBindings() {
        Set<String> globallyAssignedMembers = new HashSet<>();
        Map<Integer, Set<String>> moduleReassignedNames = new HashMap<>();
        for (ModuleLinkInfo info : linkedModules) {
            Set<String> reassigned = new HashSet<>();
            walkModuleExprs(
                    info.input.hir(),
                    e -> {
                        if (e instanceof HirExpr.NameAssign na) {
                            reassigned.add(na.name());
                        } else if (e instanceof HirExpr.FieldSet fs
                                && fs.target() instanceof HirFieldTarget.DynamicMember dm) {
                            globallyAssignedMembers.add(dm.memberName());
                        }
                    });
            moduleReassignedNames.put(info.index, reassigned);
        }

        // Pass 1: record top-level statement ownership + direct immutable bindings within each
        // module
        for (ModuleLinkInfo info : linkedModules) {
            HirModule hm = info.input.hir();
            String[] declNames = hm.topLevelDeclaredNames();
            boolean[] declFinals = hm.topLevelDeclaredFinals();
            for (int fi = 0; fi < Math.min(declNames.length, declFinals.length); fi++) {
                if (declFinals[fi]) {
                    info.immutableTopLevelNames.add(declNames[fi]);
                }
            }
            Set<String> reassigned = moduleReassignedNames.getOrDefault(info.index, Set.of());
            Map<String, Integer> defCounts = new HashMap<>();
            List<HirExpr> stmts = hm.topLevelStatements();
            for (HirExpr stmt : stmts) {
                if (stmt instanceof HirExpr.Def d && d.var() == null) {
                    defCounts.merge(d.name(), 1, Integer::sum);
                }
            }
            for (int i = 0; i < stmts.size(); i++) {
                final int stmtIdx = i;
                HirExpr stmt = stmts.get(i);
                markOwnedByTopLevelStmt(info, stmt, stmtIdx);
                if (!(stmt instanceof HirExpr.Def d) || d.var() != null || d.value() == null) {
                    continue;
                }
                if (defCounts.getOrDefault(d.name(), 0) != 1 || reassigned.contains(d.name())) {
                    continue;
                }
                info.topLevelDefIndex.put(d.name(), i);
                info.immutableTopLevelNames.add(d.name());
                HirExpr val = unwrapTypeApply(d.value());
                ModuleLinkInfo imported = resolveStaticImportExpr(info, val);
                if (imported != null && isAcyclicDependency(info, imported)) {
                    info.immutableModuleImports.put(d.name(), imported);
                } else if (val instanceof HirExpr.FunctionRef fr) {
                    FuncInfo fi = info.functions.get(fr.functionId());
                    if (fi != null && !fi.hasEnvParam && !fi.hasThisParam) {
                        info.immutableTopLevelFuncs.put(d.name(), fi);
                    }
                } else if (val instanceof HirExpr.MakeOverloadSet mos) {
                    for (int alt = 0; alt < mos.operands().size(); alt++) {
                        HirExpr op = unwrapTypeApply(mos.operands().get(alt));
                        if (op instanceof HirExpr.FunctionRef fr) {
                            FuncInfo fi = info.functions.get(fr.functionId());
                            if (fi != null && !fi.hasEnvParam && !fi.hasThisParam) {
                                info.immutableTopLevelFuncs.put(d.name() + "$" + alt, fi);
                            }
                        }
                    }
                } else if (val instanceof HirExpr.ClassExpr ce) {
                    WasmObjectSystem.ClassInfo ci = objects.classByLocal(info.index, ce.classId());
                    if (ci != null && !ci.hasCaptures) {
                        info.immutableTopLevelClasses.put(d.name(), ci);
                    }
                } else if (val instanceof HirExpr.Const cst
                        && isFoldableConst(cst.value())
                        && d.meta().wideningRank() < 0
                        && d.value().meta().flagSet() == null) {
                    info.immutableTopLevelConsts.put(d.name(), cst.value());
                }
            }
        }

        // Pass 2: propagate immutable imported aliases (`def X = import("...").Y` or `def X =
        // mod.Y`)
        for (int pass = 0; pass < linkedModules.size(); pass++) {
            boolean changed = false;
            for (ModuleLinkInfo info : linkedModules) {
                List<HirExpr> stmts = info.input.hir().topLevelStatements();
                for (int i = 0; i < stmts.size(); i++) {
                    if (!(stmts.get(i) instanceof HirExpr.Def d)
                            || d.var() != null
                            || d.value() == null) {
                        continue;
                    }
                    if (!info.topLevelDefIndex.containsKey(d.name())) {
                        continue;
                    }
                    HirExpr val = unwrapTypeApply(d.value());
                    if (val instanceof HirExpr.FieldGet meg
                            && meg.target() instanceof HirFieldTarget.ModuleExport me) {
                        ModuleLinkInfo targetMod =
                                resolveStaticImportExpr(info, unwrapTypeApply(meg.receiver()));
                        if (targetMod == null && meg.receiver() instanceof HirExpr.NameRead nr) {
                            Integer modDefIdx = info.topLevelDefIndex.get(nr.name());
                            if (modDefIdx != null && modDefIdx < i) {
                                targetMod = info.immutableModuleImports.get(nr.name());
                            }
                        }
                        if (targetMod != null && isAcyclicDependency(info, targetMod)) {
                            String exportName = me.target().name();
                            if (!info.immutableTopLevelFuncs.containsKey(d.name())) {
                                FuncInfo tfi = targetMod.immutableTopLevelFuncs.get(exportName);
                                if (tfi != null) {
                                    info.immutableTopLevelFuncs.put(d.name(), tfi);
                                    changed = true;
                                }
                            }
                            String ovPrefix = exportName + "$";
                            for (Map.Entry<String, FuncInfo> oe :
                                    targetMod.immutableTopLevelFuncs.entrySet()) {
                                if (oe.getKey().startsWith(ovPrefix)) {
                                    String localKey =
                                            d.name() + oe.getKey().substring(exportName.length());
                                    if (!info.immutableTopLevelFuncs.containsKey(localKey)) {
                                        info.immutableTopLevelFuncs.put(localKey, oe.getValue());
                                        changed = true;
                                    }
                                }
                            }
                            if (!info.immutableTopLevelClasses.containsKey(d.name())) {
                                WasmObjectSystem.ClassInfo tci =
                                        targetMod.immutableTopLevelClasses.get(exportName);
                                if (tci != null) {
                                    info.immutableTopLevelClasses.put(d.name(), tci);
                                    changed = true;
                                }
                            }
                            if (!info.immutableTopLevelConsts.containsKey(d.name())
                                    && d.meta().wideningRank() < 0) {
                                Object tcst = targetMod.immutableTopLevelConsts.get(exportName);
                                if (tcst != null) {
                                    info.immutableTopLevelConsts.put(d.name(), tcst);
                                    changed = true;
                                }
                            }
                        }
                    }
                }
            }
            if (!changed) break;
        }

        // Pass 3: index immutable static methods & fields on classes (e.g. `HitRecord.create`,
        // `Vec3.ZERO`)
        for (ModuleLinkInfo info : linkedModules) {
            for (HirClass hc : info.input.hir().classes().values()) {
                if (hc.staticBlock() == null) continue;
                WasmObjectSystem.ClassInfo ci = objects.classByLocal(info.index, hc.id());
                if (ci == null) continue;
                List<HirExpr> body = hc.staticBlock().body();
                Map<String, Integer> stDefCounts = new HashMap<>();
                Set<String> stReassigned = new HashSet<>();
                Deque<HirExpr> work = new ArrayDeque<>(body);
                Set<Integer> seenFns = new HashSet<>();
                for (HirExpr e : body) {
                    if (e instanceof HirExpr.Def d && d.var() == null) {
                        stDefCounts.merge(d.name(), 1, Integer::sum);
                    }
                }
                while (!work.isEmpty()) {
                    walkExpr(
                            work.poll(),
                            x -> {
                                if (x instanceof HirExpr.NameAssign na) {
                                    stReassigned.add(na.name());
                                } else if (x instanceof HirExpr.FunctionRef fr
                                        && seenFns.add(fr.functionId())) {
                                    HirFunction hf =
                                            info.input.hir().functions().get(fr.functionId());
                                    if (hf != null) {
                                        for (HirParam p : hf.params()) {
                                            if (p.defaultValue() != null)
                                                work.add(p.defaultValue());
                                        }
                                        work.addAll(hf.body());
                                    }
                                }
                            });
                }
                for (HirExpr e : body) {
                    if (!(e instanceof HirExpr.Def d) || d.var() != null || d.value() == null)
                        continue;
                    if (stDefCounts.getOrDefault(d.name(), 0) != 1
                            || stReassigned.contains(d.name())) continue;
                    int sIdx = ci.shape.staticIndex(d.name());
                    boolean isImmutableStaticDef = sIdx >= 0 && !ci.shape.isStaticMutable(sIdx);
                    if (!isImmutableStaticDef && globallyAssignedMembers.contains(d.name()))
                        continue;
                    if (isImmutableStaticDef) {
                        ci.immutableStaticFields.add(d.name());
                    }
                    HirExpr val = unwrapTypeApply(d.value());
                    if (val instanceof HirExpr.FunctionRef fr) {
                        FuncInfo fi = info.functions.get(fr.functionId());
                        if (fi != null && !fi.hasEnvParam && !fi.hasThisParam) {
                            ci.immutableStaticMethods.put(d.name(), fi);
                        }
                    } else if (val instanceof HirExpr.MakeOverloadSet mos) {
                        for (int alt = 0; alt < mos.operands().size(); alt++) {
                            HirExpr op = unwrapTypeApply(mos.operands().get(alt));
                            if (op instanceof HirExpr.FunctionRef fr) {
                                FuncInfo fi = info.functions.get(fr.functionId());
                                if (fi != null && !fi.hasEnvParam && !fi.hasThisParam) {
                                    ci.immutableStaticMethods.put(d.name() + "$" + alt, fi);
                                }
                            }
                        }
                    } else if (isImmutableStaticDef
                            && val instanceof HirExpr.Const cst
                            && isFoldableConst(cst.value())
                            && d.meta().wideningRank() < 0) {
                        ci.immutableStaticConsts.put(d.name(), cst.value());
                    }
                }
            }
            for (HirInterface hi : info.input.hir().interfaces().values()) {
                if (hi.staticBlock() == null) continue;
                WasmObjectSystem.IfaceInfo ii = objects.ifaceByLocal(info.index, hi.id());
                if (ii == null) continue;
                for (HirExpr e : hi.staticBlock().body()) {
                    if (!(e instanceof HirExpr.Def d) || d.var() != null || d.value() == null)
                        continue;
                    int sIdx = hi.shape().staticIndex(d.name());
                    if (sIdx < 0
                            || !hi.shape().isStaticMethod(sIdx)
                            || hi.shape().isStaticMutable(sIdx)) {
                        continue;
                    }
                    HirExpr val = unwrapTypeApply(d.value());
                    if (val instanceof HirExpr.FunctionRef fr) {
                        FuncInfo fi = info.functions.get(fr.functionId());
                        if (fi != null && !fi.hasEnvParam && !fi.hasThisParam) {
                            ii.immutableStaticMethods.put(d.name(), fi);
                        }
                    } else if (val instanceof HirExpr.MakeOverloadSet mos) {
                        for (int alt = 0; alt < mos.operands().size(); alt++) {
                            HirExpr op = unwrapTypeApply(mos.operands().get(alt));
                            if (op instanceof HirExpr.FunctionRef fr) {
                                FuncInfo fi = info.functions.get(fr.functionId());
                                if (fi != null && !fi.hasEnvParam && !fi.hasThisParam) {
                                    ii.immutableStaticMethods.put(d.name() + "$" + alt, fi);
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private static boolean isFoldableConst(Object value) {
        return value instanceof Byte
                || value instanceof Short
                || value instanceof Integer
                || value instanceof Long
                || value instanceof Float
                || value instanceof Double
                || value instanceof Boolean
                || value instanceof Character
                || value instanceof String;
    }

    private void markOwnedByTopLevelStmt(ModuleLinkInfo info, HirExpr root, int stmtIdx) {
        HirModule hm = info.input.hir();
        Deque<HirExpr> work = new ArrayDeque<>();
        Set<Integer> seenFns = new HashSet<>();
        Set<Integer> seenCls = new HashSet<>();
        Set<Integer> seenIfaces = new HashSet<>();
        if (root != null) work.add(root);
        while (!work.isEmpty()) {
            HirExpr cur = work.poll();
            walkExpr(
                    cur,
                    e -> {
                        if (e instanceof HirExpr.FunctionRef fr && seenFns.add(fr.functionId())) {
                            info.funcOwnerTopLevelStmtIdx.putIfAbsent(fr.functionId(), stmtIdx);
                            HirFunction hf = hm.functions().get(fr.functionId());
                            if (hf != null) {
                                for (HirParam p : hf.params())
                                    if (p.defaultValue() != null) work.add(p.defaultValue());
                                work.addAll(hf.body());
                            }
                        } else if (e instanceof HirExpr.ClassExpr ce && seenCls.add(ce.classId())) {
                            info.classOwnerTopLevelStmtIdx.putIfAbsent(ce.classId(), stmtIdx);
                            HirClass hc = hm.classes().get(ce.classId());
                            if (hc != null) {
                                for (HirParam p : hc.params())
                                    if (p.defaultValue() != null) work.add(p.defaultValue());
                                work.addAll(hc.body());
                                for (org.babblelang.ir.hir.HirConstructor ctor :
                                        hc.constructors()) {
                                    for (HirParam p : ctor.params())
                                        if (p.defaultValue() != null) work.add(p.defaultValue());
                                    work.addAll(ctor.preDelegateBody());
                                    for (var a : ctor.delegateArgs()) work.add(a.value());
                                    work.addAll(ctor.body());
                                }
                                if (hc.staticBlock() != null) work.addAll(hc.staticBlock().body());
                                for (int unbId : hc.unboxedMethodFunctionIds().values()) {
                                    if (seenFns.add(unbId)) {
                                        info.funcOwnerTopLevelStmtIdx.putIfAbsent(unbId, stmtIdx);
                                        HirFunction uhf = hm.functions().get(unbId);
                                        if (uhf != null) {
                                            for (HirParam p : uhf.params())
                                                if (p.defaultValue() != null)
                                                    work.add(p.defaultValue());
                                            work.addAll(uhf.body());
                                        }
                                    }
                                }
                            }
                        } else if (e instanceof HirExpr.InterfaceExpr ie
                                && seenIfaces.add(ie.interfaceId())) {
                            HirInterface hi = hm.interfaces().get(ie.interfaceId());
                            if (hi != null) {
                                work.addAll(hi.body());
                                if (hi.staticBlock() != null) work.addAll(hi.staticBlock().body());
                            }
                        }
                    });
        }
    }

    private static HirExpr unwrapTypeApply(HirExpr e) {
        while (e instanceof HirExpr.Annotation a
                && a.op() instanceof org.babblelang.ir.hir.AnnotationOp.TypeApply) {
            e = a.operand();
        }
        return e;
    }

    ModuleLinkInfo resolveStaticImportExpr(ModuleLinkInfo fromMod, HirExpr expr) {
        if (expr instanceof HirExpr.Call dc
                && dc.target() instanceof HirCallTarget.Dynamic
                && dc.receiver() instanceof HirExpr.NameRead nr
                && ("import".equals(nr.name()) || "importe".equals(nr.name()))
                && dc.args().size() == 1
                && dc.argExpr(0) instanceof HirExpr.Const cst
                && cst.value() instanceof String path) {
            String key = fromMod.input.staticImports().get(path);
            return key != null ? moduleByKey(key) : null;
        }
        return null;
    }

    /** True iff {@code targetMod} does not transitively import {@code fromMod} (no init cycle). */
    boolean isAcyclicDependency(ModuleLinkInfo fromMod, ModuleLinkInfo targetMod) {
        if (fromMod.index == targetMod.index) return false;
        Set<Integer> visited = new HashSet<>();
        Deque<ModuleLinkInfo> stack = new ArrayDeque<>();
        stack.push(targetMod);
        visited.add(targetMod.index);
        while (!stack.isEmpty()) {
            ModuleLinkInfo cur = stack.pop();
            for (String depKey : cur.input.staticImports().values()) {
                ModuleLinkInfo dep = moduleByKey(depKey);
                if (dep == null) continue;
                if (dep.index == fromMod.index) return false;
                if (visited.add(dep.index)) stack.push(dep);
            }
        }
        return true;
    }

    private static void walkModuleExprs(
            HirModule hm, java.util.function.Consumer<HirExpr> visitor) {
        for (HirExpr e : hm.topLevelStatements()) walkExpr(e, visitor);
        for (HirFunction f : hm.functions().values()) {
            for (HirParam p : f.params()) walkExpr(p.defaultValue(), visitor);
            for (HirExpr e : f.body()) walkExpr(e, visitor);
        }
        for (HirClass c : hm.classes().values()) {
            for (HirParam p : c.params()) walkExpr(p.defaultValue(), visitor);
            for (HirExpr e : c.body()) walkExpr(e, visitor);
            for (org.babblelang.ir.hir.HirConstructor ctor : c.constructors()) {
                for (HirParam p : ctor.params()) walkExpr(p.defaultValue(), visitor);
                for (HirExpr e : ctor.preDelegateBody()) walkExpr(e, visitor);
                for (var a : ctor.delegateArgs()) walkExpr(a.value(), visitor);
                for (HirExpr e : ctor.body()) walkExpr(e, visitor);
            }
            if (c.staticBlock() != null) {
                for (HirExpr e : c.staticBlock().body()) walkExpr(e, visitor);
            }
        }
        for (HirInterface hi : hm.interfaces().values()) {
            for (HirExpr e : hi.body()) walkExpr(e, visitor);
            if (hi.staticBlock() != null) {
                for (HirExpr e : hi.staticBlock().body()) walkExpr(e, visitor);
            }
        }
    }

    private static void walkExpr(HirExpr e, java.util.function.Consumer<HirExpr> visitor) {
        if (e == null) return;
        visitor.accept(e);
        e.forEachChild(c -> walkExpr(c, visitor));
    }

    /**
     * The heap type parameter {@code i} of {@code fn} takes in its direct signature, or -1 for
     * {@code $Any} ({@code BIP071-D11}): a reference parameter of a nominal class, enum, interface,
     * {@code string} or array type, unless it is optional or a rest parameter, whose
     * missing-argument and list encodings stay boxed, or belongs to an interface default method,
     * which an itable slot of the interface's erased signature calls directly.
     */
    private int typedRefParam(HirFunction fn, int i) {
        HirParam p = fn.params().get(i);
        if (p.kind().isPrimitive()
                || fn.isInterfaceDefault()
                || p.defaultValue() != null
                || i == fn.restIndex()
                || i == fn.packRestIndex()) {
            return -1;
        }
        return objects.nominalParamTypeIdx(p.nominalDescriptor());
    }

    private void declareFunction(
            ModuleLinkInfo modInfo, HirFunction fn, boolean staticThisEnv, String staticOwnerName) {
        WasmObjectSystem.ClassInfo ownerClass =
                fn.ownerClassId() >= 0
                        ? objects.classByLocal(modInfo.index, fn.ownerClassId())
                        : null;
        boolean isIfaceDefault =
                ownerClass == null && modInfo.interfaceDefaultFuncIds.contains(fn.id());
        Integer ownerIfaceId =
                isIfaceDefault ? modInfo.interfaceDefaultOwnerIfaceId.get(fn.id()) : null;
        WasmObjectSystem.IfaceInfo ownerIface =
                ownerIfaceId != null ? objects.ifaceByLocal(modInfo.index, ownerIfaceId) : null;
        boolean hasThis = ownerClass != null || isIfaceDefault;

        List<WasmValType> capTypes = new ArrayList<>();
        if (!hasThis) {
            for (HirVar cv : fn.capturedVars()) {
                capTypes.add(
                        isValueCapture(cv)
                                ? ts.valTypeFor(cv.primitiveKind())
                                : WasmValType.ref(ts.cellTypeFor(cv.primitiveKind())));
            }
        }
        if (!hasThis && staticThisEnv) {
            capTypes.add(ts.anyRef()); // the class value of its evaluation, after the captures
        }
        boolean hasEnv = !hasThis && !capTypes.isEmpty();
        int closureType = -1;
        if (hasEnv) {
            closureType = ts.addClosureType("M" + modInfo.index + "_Clos_" + fn.id(), capTypes);
        }

        boolean hasOptMask =
                fn.optionalMaskKind() == org.babblelang.ir.hir.HirFunction.OptionalMaskKind.INT;
        int optCount = 0;
        for (HirParam p : fn.params()) {
            if (p.defaultValue() != null) optCount++;
        }
        boolean hasBoxedMissingOpt = optCount > 0 && !hasOptMask;

        List<WasmValType> params = new ArrayList<>();
        List<String> paramNames = new ArrayList<>();
        if (ownerClass != null) {
            params.add(WasmValType.ref(ownerClass.structTypeIdx));
            paramNames.add("$this");
        } else if (isIfaceDefault) {
            params.add(WasmValType.ref(ts.objectType));
            paramNames.add("$this");
        } else if (hasEnv) {
            params.add(WasmValType.ref(closureType));
            paramNames.add("$env");
        }
        int erasedSig = ownerClass != null ? objects.exactSlotSig(ownerClass, fn) : -1;
        int[] paramRefTypes = new int[fn.params().size()];
        for (int i = 0; i < fn.params().size(); i++) {
            HirParam p = fn.params().get(i);
            paramRefTypes[i] = erasedSig < 0 ? typedRefParam(fn, i) : -1;
            if (hasBoxedMissingOpt && p.defaultValue() != null) {
                params.add(ts.anyRef());
            } else if (paramRefTypes[i] >= 0) {
                params.add(WasmValType.refNull(paramRefTypes[i]));
            } else {
                params.add(ts.valTypeFor(p.kind()));
            }
            paramNames.add(p.name());
        }
        if (hasOptMask) {
            params.add(WasmValType.I32);
            paramNames.add("$optMask");
        }
        List<WasmValType> results = List.of(ts.valTypeFor(fn.returnKind()));
        int directSig = erasedSig >= 0 ? erasedSig : ts.internFuncType(params, results);
        if (erasedSig >= 0) {
            paramNames.set(0, "$thisObj");
        }

        String fnLabel =
                "M"
                        + modInfo.index
                        + "_fn"
                        + fn.id()
                        + (fn.name() != null && !fn.name().isEmpty()
                                ? "_" + sanitizeName(fn.name())
                                : "");
        WasmModule.FuncDef directDef = mod.addFunction(fnLabel, directSig, paramNames);
        String babbleSym;
        if (ownerClass != null && fn.memberName() != null) {
            babbleSym = ownerClass.hir.displayName() + "." + stripConstCloneSuffix(fn.memberName());
        } else if (ownerIface != null && fn.memberName() != null) {
            babbleSym = ownerIface.hir.displayName() + "." + stripConstCloneSuffix(fn.memberName());
        } else if (staticOwnerName != null && fn.name() != null && !fn.name().isEmpty()) {
            babbleSym = staticOwnerName + "." + stripConstCloneSuffix(fn.name());
        } else if (fn.name() != null && !fn.name().isEmpty()) {
            babbleSym = stripConstCloneSuffix(fn.name());
        } else if (fn.jvmMethodName() != null && fn.jvmMethodName().startsWith("lambda$")) {
            String rest = fn.jvmMethodName().substring("lambda$".length());
            int lastDollar = rest.lastIndexOf('$');
            String enc = lastDollar > 0 ? rest.substring(0, lastDollar) : "";
            if (!enc.isEmpty()) {
                babbleSym = enc + ".<fn>";
            } else if (fn.line() > 0) {
                babbleSym = "<fn at " + modInfo.input.displayName() + ":" + fn.line() + ">";
            } else {
                babbleSym = "<fn>";
            }
        } else if (fn.jvmMethodName() != null && fn.jvmMethodName().contains("$fn$")) {
            babbleSym =
                    fn.jvmMethodName().substring(0, fn.jvmMethodName().indexOf("$fn$")) + ".<fn>";
        } else if (fn.line() > 0) {
            babbleSym = "<fn at " + modInfo.input.displayName() + ":" + fn.line() + ">";
        } else {
            babbleSym = "<fn>";
        }
        registerUserFunc(directDef.funcIndex(), modInfo.input.displayName(), babbleSym);

        WasmModule.FuncDef genericDef = null;
        int singletonGlobal = -1;
        if (!hasThis) {
            genericDef =
                    mod.addFunction(
                            fnLabel + "$generic",
                            ts.genericCallSigType,
                            List.of("self", "args", "names"));
            mod.declareFuncRef(genericDef.funcIndex());
            if (!hasEnv) {
                singletonGlobal =
                        mod.addGlobal(
                                "G_" + fnLabel,
                                WasmValType.refNull(ts.fnBaseType),
                                true,
                                ts.defaultConstExpr(WasmValType.refNull(ts.fnBaseType)));
                int nameStrIdx =
                        rt.internString(
                                fn.name() != null && !fn.name().isEmpty() ? fn.name() : "<fn>");
                pendingSingletons.add(
                        new WasmModulePruner.SingletonInit(
                                singletonGlobal, genericDef.funcIndex(), nameStrIdx, fn.id()));
            }
        }

        FuncInfo fi =
                new FuncInfo(
                        modInfo.index,
                        fn,
                        directDef,
                        genericDef,
                        closureType,
                        singletonGlobal,
                        capTypes,
                        hasEnv,
                        hasThis,
                        ownerClass,
                        ownerIface,
                        isIfaceDefault,
                        hasOptMask,
                        hasBoxedMissingOpt);
        fi.erasedSlotSig = erasedSig;
        fi.paramRefTypes = paramRefTypes;
        if (hasEnv && staticThisEnv) {
            fi.staticThisEnvField = 3 + capTypes.size() - 1;
        }
        modInfo.functions.put(fn.id(), fi);
    }

    private WasmModule.FuncDef emitEntryPoints() {
        int tVoid = ts.internFuncType(List.of(), List.of());
        int tI32 = ts.internFuncType(List.of(), List.of(WasmValType.I32));
        int tI32ToI32 = ts.internFuncType(List.of(WasmValType.I32), List.of(WasmValType.I32));

        // Body is emitted by WasmModulePruner once live init helpers are known (BIP073-D11).
        WasmModule.FuncDef startFn = mod.addFunction("_start", tVoid);
        mod.addExport("_start", WasmModule.ExportKind.FUNC, startFn.funcIndex());

        WasmModule.FuncDef runFn = mod.addFunction("_babble_run", tI32);
        int exnVal = runFn.addLocal("exnVal", ts.anyRef(), 0);
        int exnLine = runFn.addLocal("exnLine", WasmValType.I32, 0);
        WasmCodeBuilder rc = runFn.code();
        rc.refNull(ts.stringType).globalSet(rt.gLastError);
        rc.i32Const(0).globalSet(rt.gLastErrorSite);
        rc.block(WasmValType.I32)
                .blockType(ts.exnCatchPairType)
                .tryTable(List.of(WasmInstr.CatchClause.catchTag(rt.babbleExnTag, 0)))
                .call(startFn.funcIndex())
                .end()
                .i32Const(0)
                .br(1)
                .end()
                .localSet(exnLine)
                .localSet(exnVal)
                .localGet(exnLine)
                .globalSet(rt.gLastErrorSite)
                .localGet(exnVal)
                .call(rt.fnFormat)
                .globalSet(rt.gLastError)
                .i32Const(1)
                .end();
        mod.addExport("_babble_run", WasmModule.ExportKind.FUNC, runFn.funcIndex());

        WasmModule.FuncDef errSite = mod.addFunction("_babble_error_site", tI32);
        errSite.code().globalGet(rt.gLastErrorSite);
        mod.addExport("_babble_error_site", WasmModule.ExportKind.FUNC, errSite.funcIndex());

        WasmModule.FuncDef resStrLen = mod.addFunction("_babble_result_len", tI32);
        resStrLen
                .code()
                .globalGet(rt.gLastResult)
                .call(rt.fnFormat)
                .structGet(ts.stringType, 0)
                .arrayLen();
        mod.addExport("_babble_result_len", WasmModule.ExportKind.FUNC, resStrLen.funcIndex());

        WasmModule.FuncDef resStrChar =
                mod.addFunction("_babble_result_char", tI32ToI32, List.of("i"));
        resStrChar
                .code()
                .globalGet(rt.gLastResult)
                .call(rt.fnFormat)
                .structGet(ts.stringType, 0)
                .localGet(0)
                .arrayGetU(ts.charArrType);
        mod.addExport("_babble_result_char", WasmModule.ExportKind.FUNC, resStrChar.funcIndex());

        WasmModule.FuncDef errStrLen = mod.addFunction("_babble_error_len", tI32);
        errStrLen
                .code()
                .globalGet(rt.gLastError)
                .refIsNull()
                .if_(WasmValType.I32)
                .i32Const(-1)
                .else_()
                .globalGet(rt.gLastError)
                .refAsNonNull()
                .structGet(ts.stringType, 0)
                .arrayLen()
                .end();
        mod.addExport("_babble_error_len", WasmModule.ExportKind.FUNC, errStrLen.funcIndex());

        WasmModule.FuncDef errStrChar =
                mod.addFunction("_babble_error_char", tI32ToI32, List.of("i"));
        errStrChar
                .code()
                .globalGet(rt.gLastError)
                .refAsNonNull()
                .structGet(ts.stringType, 0)
                .localGet(0)
                .arrayGetU(ts.charArrType);
        mod.addExport("_babble_error_char", WasmModule.ExportKind.FUNC, errStrChar.funcIndex());

        if (target == CompilationTarget.WASM_JS) {
            int tExt = ts.internFuncType(List.of(), List.of(WasmValType.EXTERNREF));
            WasmModule.FuncDef resJs = mod.addFunction("_babble_result_js", tExt);
            resJs.code().globalGet(rt.gLastResult).call(rt.fnFormat).call(rt.fnToExternStr);
            mod.addExport("_babble_result_js", WasmModule.ExportKind.FUNC, resJs.funcIndex());

            WasmModule.FuncDef errJs = mod.addFunction("_babble_error_js", tExt);
            errJs.code()
                    .globalGet(rt.gLastError)
                    .refIsNull()
                    .if_(WasmValType.EXTERNREF)
                    .refNull(WasmValType.HeapType.Abstract.EXTERN)
                    .else_()
                    .globalGet(rt.gLastError)
                    .refAsNonNull()
                    .call(rt.fnToExternStr)
                    .end();
            mod.addExport("_babble_error_js", WasmModule.ExportKind.FUNC, errJs.funcIndex());
        }

        boolean exportUsesBytes = false;
        if (!linkedModules.isEmpty()) {
            this.hostExports =
                    WasmHostExports.exportFunctions(
                            mod, ts, rt, arrOps, linkedModules.get(0), target);
            for (WasmHostExports.HostExportSpec s : this.hostExports) {
                if (s.usesBytes()) {
                    exportUsesBytes = true;
                    break;
                }
            }
        }
        if (target == CompilationTarget.WASM_JS && (usesByteArrayHostImports || exportUsesBytes)) {
            WasmHostExports.exportByteArrayHostBridge(mod, ts, linearMem);
        }
        return startFn;
    }

    private List<org.babblelang.common.OverloadAltMeta> cachedOverloadMetas;

    /**
     * Returns all {@code AltMeta} descriptors appearing in any {@code MakeOverloadSet} across
     * linked modules.
     */
    public List<org.babblelang.common.OverloadAltMeta> allOverloadAltMetas() {
        if (cachedOverloadMetas != null) {
            return cachedOverloadMetas;
        }
        List<org.babblelang.common.OverloadAltMeta> out = new ArrayList<>();
        for (ModuleLinkInfo mi : linkedModules) {
            HirModule hm = mi.input.hir();
            for (HirExpr e : hm.topLevelStatements()) collectOverloadMetas(e, out);
            for (HirFunction f : hm.functions().values()) {
                for (HirParam p : f.params()) collectOverloadMetas(p.defaultValue(), out);
                for (HirExpr e : f.body()) collectOverloadMetas(e, out);
            }
            for (HirClass c : hm.classes().values()) {
                for (HirParam p : c.params()) collectOverloadMetas(p.defaultValue(), out);
                for (HirExpr e : c.body()) collectOverloadMetas(e, out);
                for (org.babblelang.ir.hir.HirConstructor ctor : c.constructors()) {
                    for (HirParam p : ctor.params()) collectOverloadMetas(p.defaultValue(), out);
                    for (HirExpr e : ctor.preDelegateBody()) collectOverloadMetas(e, out);
                    for (var a : ctor.delegateArgs()) collectOverloadMetas(a.value(), out);
                    for (HirExpr e : ctor.body()) collectOverloadMetas(e, out);
                }
                if (c.staticBlock() != null) {
                    for (HirExpr e : c.staticBlock().body()) collectOverloadMetas(e, out);
                }
            }
            for (HirInterface hi : hm.interfaces().values()) {
                for (HirExpr e : hi.body()) collectOverloadMetas(e, out);
                if (hi.staticBlock() != null) {
                    for (HirExpr e : hi.staticBlock().body()) collectOverloadMetas(e, out);
                }
            }
        }
        cachedOverloadMetas = List.copyOf(out);
        return cachedOverloadMetas;
    }

    private static void collectOverloadMetas(
            HirExpr e, List<org.babblelang.common.OverloadAltMeta> out) {
        if (e == null) return;
        if (e instanceof HirExpr.MakeOverloadSet m) {
            for (var info : m.metas()) {
                out.add(
                        new org.babblelang.common.OverloadAltMeta(
                                info.signatureKey(),
                                info.display(),
                                info.minArity(),
                                info.maxArity(),
                                info.restIndex(),
                                info.paramDescriptors()));
            }
        }
        e.forEachChild(c -> collectOverloadMetas(c, out));
    }

    public static String sanitizeName(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "anon";
        }
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if ((c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '_') {
                sb.append(c);
            } else {
                sb.append('_');
            }
        }
        return sb.toString();
    }
}
