package org.babblelang.backend.wasm;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.runtime.wasm.WasmArrayOpsGen;
import org.babblelang.runtime.wasm.WasmCollectionOpsGen;
import org.babblelang.runtime.wasm.WasmRangeOpsGen;
import org.babblelang.runtime.wasm.WasmRuntimeGen;
import org.babblelang.runtime.wasm.WasmRuntimeOpsGen;
import org.babblelang.runtime.wasm.WasmTupleOpsGen;

/**
 * Closed-world heap-type gating and post-link reachability pruning for WebAssembly 3.0 modules
 * ({@code BIP073-D11}, {@code BIP073-Q4}).
 *
 * <p>Runs once at the end of {@link WasmProgramLinker} linking:
 *
 * <ol>
 *   <li>Computes a closed-world fixed point of reachable functions, globals, first-class function
 *       singletons, and constructed WasmGC struct types ({@code struct.new} / {@code
 *       struct.new_default}).
 *   <li>Emits the deferred polymorphic runtime helpers ({@code equals}, {@code same}, {@code
 *       hashCode}, {@code compare}, {@code format}) with hooks enabled only for instantiated
 *       runtime value families (arrays, collections, ranges, tuples, and primitive box types),
 *       deferred function singletons only for live globals, deferred {@code TD_*} array descriptors
 *       only for read descriptors, and the passive UTF-16 string pool only for live string globals.
 *   <li>Prunes unreachable runtime imports (keeping all user-declared {@code axiom wasm.*} imports
 *       at {@code 0 .. userImportCount - 1}), unreachable defined functions, and unreachable
 *       globals, densely renumbering function and global indices across code, global initializers,
 *       exports, declarative function refs, and debug symbol maps.
 * </ol>
 */
final class WasmModulePruner {

    /** Deferred initialization descriptor for a capture-free top-level function singleton. */
    record SingletonInit(int globalIdx, int genericFuncIdx, int nameStrGlobalIdx, int fnId) {}

    private WasmModulePruner() {}

    static void finalizeAndPrune(
            WasmProgramLinker linker,
            WasmModule.FuncDef startFn,
            WasmModule.FuncDef fnInitSingletonsDef,
            List<SingletonInit> pendingSingletons,
            Map<Integer, String[]> userFuncSymbols) {
        WasmModule mod = linker.module();
        WasmTypeSystem ts = linker.types();
        WasmRuntimeGen rt = linker.runtime();
        WasmRuntimeOpsGen ops = linker.ops();
        WasmArrayOpsGen arrOps = linker.arrays();
        WasmCollectionOpsGen colOps = linker.collections();
        WasmRangeOpsGen rangeOps = linker.ranges();
        WasmTupleOpsGen tupleOps = linker.tuples();
        org.babblelang.runtime.wasm.WasmSliceOpsGen sliceOps = linker.slices();
        org.babblelang.runtime.wasm.WasmTensorCoreGen tensorCore = linker.tensorCore();
        WasmObjectSystem objects = linker.objects();

        int importCount = mod.funcImports().size();
        List<WasmModule.FuncDef> defined = mod.definedFuncs();
        List<WasmModule.GlobalDef> globals = mod.globals();

        Map<Integer, SingletonInit> singletonByGlobal = new HashMap<>(pendingSingletons.size() * 2);
        for (SingletonInit s : pendingSingletons) {
            singletonByGlobal.put(s.globalIdx(), s);
        }

        // 1. Closed-world fixed-point reachability & heap-type instantiation scan
        Set<Integer> liveFuncs = new HashSet<>();
        Set<Integer> liveGlobals = new HashSet<>();
        Set<Integer> liveSingletons = new HashSet<>();
        Set<Integer> constructedTypes = new HashSet<>();
        ArrayDeque<Integer> funcQueue = new ArrayDeque<>();
        ArrayDeque<Integer> globalQueue = new ArrayDeque<>();

        Runnable seedRoots =
                () -> {
                    if (mod.startFuncIndex() >= 0 && liveFuncs.add(mod.startFuncIndex())) {
                        funcQueue.add(mod.startFuncIndex());
                    }
                    for (WasmModule.ExportDef e : mod.exports()) {
                        if (e.kind() == WasmModule.ExportKind.FUNC && liveFuncs.add(e.index())) {
                            funcQueue.add(e.index());
                        } else if (e.kind() == WasmModule.ExportKind.GLOBAL
                                && liveGlobals.add(e.index())) {
                            globalQueue.add(e.index());
                        }
                    }
                    for (WasmProgramLinker.ModuleLinkInfo mi : linker.linkedModules()) {
                        if (liveFuncs.add(mi.initFuncIdx)) {
                            funcQueue.add(mi.initFuncIdx);
                        }
                    }
                    if (!ops.isInitBuiltinsEmpty() && liveFuncs.add(ops.fnInitBuiltins)) {
                        funcQueue.add(ops.fnInitBuiltins);
                    }
                    if (!objects.isInitObjectsEmpty() && liveFuncs.add(objects.fnInitObjects)) {
                        funcQueue.add(objects.fnInitObjects);
                    }
                };
        seedRoots.run();

        boolean usesArgs = false;
        boolean hasArrays = false;
        boolean hasCollections = false;
        boolean hasRanges = false;
        boolean hasTuples = false;
        boolean hasSlices = false;
        boolean hasTensors = false;
        boolean eqBaseAdded = false;
        boolean sameBaseAdded = false;
        boolean hashBaseAdded = false;
        boolean cmpBaseAdded = false;
        boolean fmtBaseAdded = false;

        while (!funcQueue.isEmpty() || !globalQueue.isEmpty()) {
            while (!funcQueue.isEmpty()) {
                int fidx = funcQueue.poll();
                if (fidx < importCount) {
                    continue;
                }
                WasmModule.FuncDef fn = defined.get(fidx - importCount);
                boolean[] argsHit = {usesArgs};
                fn.code()
                        .forEachInstruction(ins ->
                                scanInstr(
                                        ins,
                                        rt.gArgs,
                                        rt.fnInitArgs,
                                        singletonByGlobal,
                                        liveFuncs,
                                        liveGlobals,
                                        liveSingletons,
                                        constructedTypes,
                                        funcQueue,
                                        globalQueue,
                                        argsHit));
                usesArgs = argsHit[0];
            }
            while (!globalQueue.isEmpty()) {
                int gidx = globalQueue.poll();
                boolean[] argsHit = {usesArgs};
                for (WasmInstr ins : globals.get(gidx).init()) {
                    scanInstr(
                            ins,
                            rt.gArgs,
                            rt.fnInitArgs,
                            singletonByGlobal,
                            liveFuncs,
                            liveGlobals,
                            liveSingletons,
                            constructedTypes,
                            funcQueue,
                            globalQueue,
                            argsHit);
                }
                usesArgs = argsHit[0];
            }

            // Unconditional callees of deferred polymorphic helpers
            if (!eqBaseAdded && liveFuncs.contains(rt.fnEquals)) {
                eqBaseAdded = true;
                enqueueAll(
                        liveFuncs,
                        funcQueue,
                        rt.fnStrEq,
                        rt.fnNumRank,
                        rt.fnNumAsLong,
                        rt.fnNumAsDouble,
                        rt.fnF64Compare);
            }
            if (!sameBaseAdded && liveFuncs.contains(rt.fnSame)) {
                sameBaseAdded = true;
                enqueueAll(liveFuncs, funcQueue, rt.fnStrEq, rt.fnF64Compare, rt.fnF32Compare);
            }
            if (!hashBaseAdded && liveFuncs.contains(rt.fnHashCode)) {
                hashBaseAdded = true;
                enqueueAll(
                        liveFuncs,
                        funcQueue,
                        rt.fnStrHash,
                        rt.fnNumRank,
                        rt.fnNumAsLong,
                        rt.fnNumAsDouble);
            }
            if (!cmpBaseAdded && liveFuncs.contains(rt.fnCompare)) {
                cmpBaseAdded = true;
                enqueueAll(
                        liveFuncs,
                        funcQueue,
                        rt.fnNumRank,
                        rt.fnNumAsLong,
                        rt.fnNumAsDouble,
                        rt.fnF64Compare,
                        rt.fnStrCmp,
                        rt.fnUnboxInt,
                        rt.fnStrConcat,
                        rt.fnThrowMsg);
            }
            if (!fmtBaseAdded && liveFuncs.contains(rt.fnFormat)) {
                fmtBaseAdded = true;
                enqueueAll(liveFuncs, funcQueue, rt.fnStrConcat, rt.fnStrEq);
            }

            // Subsystem instantiation triggers
            if (!hasArrays && hasConstructedSubtype(mod, constructedTypes, ts.arrayBaseType)) {
                hasArrays = true;
            }
            if (!hasCollections
                    && (constructedTypes.contains(ts.listType)
                            || constructedTypes.contains(ts.setType)
                            || constructedTypes.contains(ts.mapType)
                            || constructedTypes.contains(ts.entryType))) {
                hasCollections = true;
            }
            if (!hasRanges && hasConstructedSubtype(mod, constructedTypes, ts.rangeBaseType)) {
                hasRanges = true;
            }
            if (!hasTuples && constructedTypes.contains(ts.tupleType)) {
                hasTuples = true;
            }
            if (!hasSlices
                    && (constructedTypes.contains(ts.sliceType)
                            || constructedTypes.contains(ts.ndArrayType)
                            || constructedTypes.contains(ts.ndSliceType))) {
                hasSlices = true;
            }
            if (!hasTensors && constructedTypes.contains(ts.tensorType)) {
                hasTensors = true;
            }

            // Conditional polymorphic hook callees
            if (hasArrays) {
                if (liveFuncs.contains(rt.fnEquals)) {
                    enqueue(liveFuncs, funcQueue, arrOps.fnArrayDeepEquals);
                }
                if (liveFuncs.contains(rt.fnHashCode)) {
                    enqueue(liveFuncs, funcQueue, arrOps.fnArrayDeepHash);
                }
                if (liveFuncs.contains(rt.fnFormat)) {
                    enqueue(liveFuncs, funcQueue, arrOps.fnArrayFormat);
                }
            }
            if (hasCollections) {
                if (liveFuncs.contains(rt.fnEquals)) {
                    enqueue(liveFuncs, funcQueue, colOps.fnColEq);
                }
                if (liveFuncs.contains(rt.fnHashCode)) {
                    enqueue(liveFuncs, funcQueue, colOps.fnColHash);
                }
                if (liveFuncs.contains(rt.fnFormat)) {
                    enqueue(liveFuncs, funcQueue, colOps.fnColFmt);
                }
            }
            if (hasRanges) {
                if (liveFuncs.contains(rt.fnEquals) || liveFuncs.contains(rt.fnSame)) {
                    enqueue(liveFuncs, funcQueue, rangeOps.fnRangeEq);
                }
                if (liveFuncs.contains(rt.fnHashCode)) {
                    enqueue(liveFuncs, funcQueue, rangeOps.fnRangeHash);
                }
                if (liveFuncs.contains(rt.fnFormat)) {
                    enqueue(liveFuncs, funcQueue, rangeOps.fnRangeFmt);
                }
            }
            if (hasTuples) {
                if (liveFuncs.contains(rt.fnEquals)) {
                    enqueue(liveFuncs, funcQueue, tupleOps.fnTupleEq);
                }
                if (liveFuncs.contains(rt.fnSame)) {
                    enqueue(liveFuncs, funcQueue, tupleOps.fnTupleSame);
                }
                if (liveFuncs.contains(rt.fnHashCode)) {
                    enqueue(liveFuncs, funcQueue, tupleOps.fnTupleHash);
                }
                if (liveFuncs.contains(rt.fnCompare)) {
                    enqueue(liveFuncs, funcQueue, tupleOps.fnTupleCompare);
                }
                if (liveFuncs.contains(rt.fnFormat)) {
                    enqueue(liveFuncs, funcQueue, tupleOps.fnTupleFmt);
                }
            }
            if (hasSlices) {
                if (liveFuncs.contains(rt.fnEquals)) {
                    enqueue(liveFuncs, funcQueue, sliceOps.fnSliceEq);
                }
                if (liveFuncs.contains(rt.fnHashCode)) {
                    enqueue(liveFuncs, funcQueue, sliceOps.fnSliceHash);
                }
                if (liveFuncs.contains(rt.fnFormat)) {
                    enqueue(liveFuncs, funcQueue, sliceOps.fnSliceFmt);
                }
            }
            if (hasTensors) {
                if (liveFuncs.contains(rt.fnEquals)) {
                    enqueue(liveFuncs, funcQueue, tensorCore.fnTensorEq);
                }
                if (liveFuncs.contains(rt.fnHashCode)) {
                    enqueue(liveFuncs, funcQueue, tensorCore.fnTensorHash);
                }
                if (liveFuncs.contains(rt.fnFormat)) {
                    enqueue(liveFuncs, funcQueue, tensorCore.fnTensorFmt);
                }
            }
        }

        // 2. Emit deferred polymorphic helpers, live function singletons, live array TDs, and live
        // strings
        boolean hasInt =
                constructedTypes.contains(ts.boxIntType)
                        || constructedTypes.contains(ts.boxShortType)
                        || constructedTypes.contains(ts.boxByteType);
        boolean hasLong = constructedTypes.contains(ts.boxLongType);
        boolean hasFloat =
                constructedTypes.contains(ts.boxFloatType)
                        || constructedTypes.contains(ts.boxFloat16Type)
                        || constructedTypes.contains(ts.boxBFloat16Type);
        boolean hasDouble = constructedTypes.contains(ts.boxDoubleType);
        boolean hasChar = constructedTypes.contains(ts.boxCharType);

        rt.emitPolymorphicHelpers(
                hasArrays ? arrOps.fnArrayDeepEquals : -1,
                hasArrays ? arrOps.fnArrayDeepHash : -1,
                hasArrays ? arrOps.fnArrayFormat : -1,
                hasCollections ? colOps.fnColEq : -1,
                hasCollections ? colOps.fnColHash : -1,
                hasCollections ? colOps.fnColFmt : -1,
                hasRanges ? rangeOps.fnRangeEq : -1,
                hasRanges ? rangeOps.fnRangeHash : -1,
                hasRanges ? rangeOps.fnRangeFmt : -1,
                hasTuples ? tupleOps.fnTupleEq : -1,
                hasTuples ? tupleOps.fnTupleSame : -1,
                hasTuples ? tupleOps.fnTupleHash : -1,
                hasTuples ? tupleOps.fnTupleCompare : -1,
                hasTuples ? tupleOps.fnTupleFmt : -1,
                hasSlices ? sliceOps.fnSliceEq : -1,
                hasSlices ? sliceOps.fnSliceHash : -1,
                hasSlices ? sliceOps.fnSliceFmt : -1,
                hasTensors ? tensorCore.fnTensorEq : -1,
                hasTensors ? tensorCore.fnTensorHash : -1,
                hasTensors ? tensorCore.fnTensorFmt : -1,
                hasInt,
                hasLong,
                hasFloat,
                hasDouble,
                hasChar);

        WasmCodeBuilder singInit = fnInitSingletonsDef.code();
        for (SingletonInit s : pendingSingletons) {
            if (!liveSingletons.contains(s.globalIdx())) {
                continue;
            }
            singInit.refFunc(s.genericFuncIdx());
            rt.emitStringGlobal(singInit, s.nameStrGlobalIdx());
            singInit.i32Const(s.fnId()).structNew(ts.fnBaseType).globalSet(s.globalIdx());
        }

        // Collect all GLOBAL_GETs across every reachable function (including the newly emitted
        // polymorphic helpers and live singletons) so TD_* and S_* pools keep every needed entry.
        Set<Integer> liveReadGlobals =
                collectLiveReadGlobals(
                        mod,
                        linker,
                        usesArgs ? rt.fnInitArgs : -1,
                        ops.isInitBuiltinsEmpty() ? -1 : ops.fnInitBuiltins,
                        objects.isInitObjectsEmpty() ? -1 : objects.fnInitObjects,
                        fnInitSingletonsDef.code().isEmpty()
                                ? -1
                                : fnInitSingletonsDef.funcIndex());

        arrOps.finalizeInitArrayTypes(liveReadGlobals);
        if (!arrOps.isInitArrayTypesEmpty()) {
            WasmModule.FuncDef initArr = defined.get(arrOps.fnInitArrayTypes - importCount);
            initArr.code()
                    .forEachInstruction(ins -> {
                        if (ins instanceof WasmInstr.Idx i
                                && i.op() == WasmInstr.IdxOp.GLOBAL_GET) {
                            liveReadGlobals.add(i.index());
                        }
                    });
        }

        rt.finalizeStrings(liveReadGlobals);

        // Emit _start calling only the non-empty init functions
        WasmCodeBuilder sc = startFn.code();
        if (!rt.isInitStringsEmpty()) {
            sc.call(rt.fnInitStrings);
        }
        if (usesArgs) {
            sc.call(rt.fnInitArgs);
        }
        if (!ops.isInitBuiltinsEmpty()) {
            sc.call(ops.fnInitBuiltins);
        }
        if (!arrOps.isInitArrayTypesEmpty()) {
            sc.call(arrOps.fnInitArrayTypes);
        }
        if (!objects.isInitObjectsEmpty()) {
            sc.call(objects.fnInitObjects);
        }
        if (!fnInitSingletonsDef.code().isEmpty()) {
            sc.call(fnInitSingletonsDef.funcIndex());
        }
        if (!linker.linkedModules().isEmpty()) {
            sc.call(linker.linkedModules().get(0).initFuncIdx).globalSet(rt.gLastResult);
        }

        // 3. Final exact reachability pass + dense index compaction
        pruneModule(mod, linker.linkedModules(), userFuncSymbols);
    }

    private static void scanInstr(
            WasmInstr ins,
            int gArgs,
            int fnInitArgs,
            Map<Integer, SingletonInit> singletonByGlobal,
            Set<Integer> liveFuncs,
            Set<Integer> liveGlobals,
            Set<Integer> liveSingletons,
            Set<Integer> constructedTypes,
            ArrayDeque<Integer> funcQueue,
            ArrayDeque<Integer> globalQueue,
            boolean[] argsHit) {
        if (!(ins instanceof WasmInstr.Idx idx)) {
            return;
        }
        WasmInstr.IdxOp op = idx.op();
        int target = idx.index();
        switch (op.idxKind()) {
            case FUNC -> enqueue(liveFuncs, funcQueue, target);
            case GLOBAL -> {
                if (liveGlobals.add(target)) {
                    globalQueue.add(target);
                }
                if (op == WasmInstr.IdxOp.GLOBAL_GET) {
                    if (target == gArgs && !argsHit[0]) {
                        argsHit[0] = true;
                        enqueue(liveFuncs, funcQueue, fnInitArgs);
                    }
                    SingletonInit s = singletonByGlobal.get(target);
                    if (s != null && liveSingletons.add(target)) {
                        enqueue(liveFuncs, funcQueue, s.genericFuncIdx());
                    }
                }
            }
            case TYPE -> {
                if (op == WasmInstr.IdxOp.STRUCT_NEW || op == WasmInstr.IdxOp.STRUCT_NEW_DEFAULT) {
                    constructedTypes.add(target);
                }
            }
            default -> {}
        }
    }

    private static boolean hasConstructedSubtype(
            WasmModule mod, Set<Integer> constructedTypes, int superType) {
        if (superType < 0) {
            return false;
        }
        for (int t : constructedTypes) {
            if (mod.isSubtype(t, superType)) {
                return true;
            }
        }
        return false;
    }

    private static void enqueue(Set<Integer> seen, ArrayDeque<Integer> queue, int idx) {
        if (idx >= 0 && seen.add(idx)) {
            queue.add(idx);
        }
    }

    private static void enqueueAll(Set<Integer> seen, ArrayDeque<Integer> queue, int... indices) {
        for (int idx : indices) {
            enqueue(seen, queue, idx);
        }
    }

    private static Set<Integer> collectLiveReadGlobals(
            WasmModule mod, WasmProgramLinker linker, int... extraRootFuncs) {
        int importCount = mod.funcImports().size();
        List<WasmModule.FuncDef> defined = mod.definedFuncs();
        List<WasmModule.GlobalDef> globals = mod.globals();

        Set<Integer> seenFuncs = new HashSet<>();
        Set<Integer> seenGlobals = new HashSet<>();
        Set<Integer> readGlobals = new HashSet<>();
        ArrayDeque<Integer> fq = new ArrayDeque<>();
        ArrayDeque<Integer> gq = new ArrayDeque<>();

        enqueue(seenFuncs, fq, mod.startFuncIndex());
        for (WasmModule.ExportDef e : mod.exports()) {
            if (e.kind() == WasmModule.ExportKind.FUNC) {
                enqueue(seenFuncs, fq, e.index());
            } else if (e.kind() == WasmModule.ExportKind.GLOBAL) {
                enqueue(seenGlobals, gq, e.index());
                readGlobals.add(e.index());
            }
        }
        for (WasmProgramLinker.ModuleLinkInfo mi : linker.linkedModules()) {
            enqueue(seenFuncs, fq, mi.initFuncIdx);
        }
        enqueueAll(seenFuncs, fq, extraRootFuncs);

        while (!fq.isEmpty() || !gq.isEmpty()) {
            while (!fq.isEmpty()) {
                int fidx = fq.poll();
                if (fidx < importCount) {
                    continue;
                }
                defined.get(fidx - importCount)
                        .code()
                        .forEachInstruction(ins -> {
                            if (ins instanceof WasmInstr.Idx i) {
                                if (i.op().idxKind() == WasmInstr.IdxOp.IdxKind.FUNC) {
                                    enqueue(seenFuncs, fq, i.index());
                                } else if (i.op().idxKind() == WasmInstr.IdxOp.IdxKind.GLOBAL) {
                                    enqueue(seenGlobals, gq, i.index());
                                    if (i.op() == WasmInstr.IdxOp.GLOBAL_GET) {
                                        readGlobals.add(i.index());
                                    }
                                }
                            }
                        });
            }
            while (!gq.isEmpty()) {
                int gidx = gq.poll();
                for (WasmInstr ins : globals.get(gidx).init()) {
                    if (ins instanceof WasmInstr.Idx i) {
                        if (i.op().idxKind() == WasmInstr.IdxOp.IdxKind.FUNC) {
                            enqueue(seenFuncs, fq, i.index());
                        } else if (i.op().idxKind() == WasmInstr.IdxOp.IdxKind.GLOBAL) {
                            enqueue(seenGlobals, gq, i.index());
                            if (i.op() == WasmInstr.IdxOp.GLOBAL_GET) {
                                readGlobals.add(i.index());
                            }
                        }
                    }
                }
            }
        }
        return readGlobals;
    }

    private static void pruneModule(
            WasmModule mod,
            List<WasmProgramLinker.ModuleLinkInfo> linkedModules,
            Map<Integer, String[]> userFuncSymbols) {
        int oldImportCount = mod.funcImports().size();
        int oldTotalFuncs = mod.totalFuncCount();
        List<WasmModule.FuncImport> oldImports = mod.funcImports();
        List<WasmModule.MemoryImport> oldMemImports = mod.memoryImports();
        List<WasmModule.MemoryDef> oldDefinedMemories = mod.definedMemories();
        int oldTotalMemories = mod.totalMemoryCount();
        List<WasmModule.FuncDef> oldDefined = mod.definedFuncs();
        List<WasmModule.GlobalDef> oldGlobals = mod.globals();

        boolean[] liveFunc = new boolean[oldTotalFuncs];
        boolean[] liveGlobal = new boolean[oldGlobals.size()];
        boolean[] liveMemory = new boolean[oldTotalMemories];
        boolean[] liveData = new boolean[mod.dataSegments().size()];
        ArrayDeque<Integer> fq = new ArrayDeque<>();
        ArrayDeque<Integer> gq = new ArrayDeque<>();

        // Keep all user-declared wasm:* imports (0 .. userImportCount - 1)
        for (int i = 0; i < mod.userImportCount(); i++) {
            liveFunc[i] = true;
            fq.add(i);
        }
        if (mod.startFuncIndex() >= 0 && !liveFunc[mod.startFuncIndex()]) {
            liveFunc[mod.startFuncIndex()] = true;
            fq.add(mod.startFuncIndex());
        }
        for (WasmModule.ExportDef e : mod.exports()) {
            if (e.kind() == WasmModule.ExportKind.FUNC) {
                if (!liveFunc[e.index()]) {
                    liveFunc[e.index()] = true;
                    fq.add(e.index());
                }
            } else if (e.kind() == WasmModule.ExportKind.GLOBAL) {
                if (!liveGlobal[e.index()]) {
                    liveGlobal[e.index()] = true;
                    gq.add(e.index());
                }
            } else if (e.kind() == WasmModule.ExportKind.MEMORY) {
                liveMemory[e.index()] = true;
            }
        }
        for (WasmProgramLinker.ModuleLinkInfo mi : linkedModules) {
            if (!liveFunc[mi.initFuncIdx]) {
                liveFunc[mi.initFuncIdx] = true;
                fq.add(mi.initFuncIdx);
            }
        }

        while (!fq.isEmpty() || !gq.isEmpty()) {
            while (!fq.isEmpty()) {
                int fidx = fq.poll();
                if (fidx < oldImportCount) {
                    continue;
                }
                oldDefined
                        .get(fidx - oldImportCount)
                        .code()
                        .forEachInstruction(ins -> {
                            if (ins instanceof WasmInstr.Idx i) {
                                if (i.op().idxKind() == WasmInstr.IdxOp.IdxKind.FUNC
                                        && !liveFunc[i.index()]) {
                                    liveFunc[i.index()] = true;
                                    fq.add(i.index());
                                } else if (i.op().idxKind() == WasmInstr.IdxOp.IdxKind.GLOBAL
                                        && !liveGlobal[i.index()]) {
                                    liveGlobal[i.index()] = true;
                                    gq.add(i.index());
                                } else if (i.op().idxKind() == WasmInstr.IdxOp.IdxKind.MEMORY) {
                                    liveMemory[i.index()] = true;
                                } else if (i.op().idxKind() == WasmInstr.IdxOp.IdxKind.DATA) {
                                    liveData[i.index()] = true;
                                }
                            } else if (ins instanceof WasmInstr.Idx2 i2) {
                                if (i2.op() == WasmInstr.Idx2Op.MEMORY_COPY) {
                                    liveMemory[i2.index1()] = true;
                                    liveMemory[i2.index2()] = true;
                                } else if (i2.op() == WasmInstr.Idx2Op.MEMORY_INIT) {
                                    liveData[i2.index1()] = true;
                                    liveMemory[i2.index2()] = true;
                                } else if (i2.op() == WasmInstr.Idx2Op.ARRAY_NEW_DATA) {
                                    liveData[i2.index2()] = true;
                                }
                            } else if (ins instanceof WasmInstr.MemOp m) {
                                liveMemory[m.memArg().memoryIndex()] = true;
                            }
                        });
            }
            while (!gq.isEmpty()) {
                int gidx = gq.poll();
                for (WasmInstr ins : oldGlobals.get(gidx).init()) {
                    if (ins instanceof WasmInstr.Idx i) {
                        if (i.op().idxKind() == WasmInstr.IdxOp.IdxKind.FUNC
                                && !liveFunc[i.index()]) {
                            liveFunc[i.index()] = true;
                            fq.add(i.index());
                        } else if (i.op().idxKind() == WasmInstr.IdxOp.IdxKind.GLOBAL
                                && !liveGlobal[i.index()]) {
                            liveGlobal[i.index()] = true;
                            gq.add(i.index());
                        }
                    }
                }
            }
        }

        int[] memRemap = new int[oldTotalMemories];
        Arrays.fill(memRemap, -1);
        List<WasmModule.MemoryImport> newMemImports = new ArrayList<>();
        int nextMem = 0;
        for (int i = 0; i < oldMemImports.size(); i++) {
            if (liveMemory[i]) {
                WasmModule.MemoryImport imp = oldMemImports.get(i);
                memRemap[i] = nextMem;
                newMemImports.add(
                        new WasmModule.MemoryImport(
                                nextMem, imp.module(), imp.field(), imp.limits(), imp.debugName()));
                nextMem++;
            }
        }
        List<WasmModule.MemoryDef> newDefinedMemories = new ArrayList<>();
        for (int i = 0; i < oldDefinedMemories.size(); i++) {
            int oldIdx = oldMemImports.size() + i;
            if (liveMemory[oldIdx]) {
                WasmModule.MemoryDef mem = oldDefinedMemories.get(i);
                memRemap[oldIdx] = nextMem;
                newDefinedMemories.add(new WasmModule.MemoryDef(nextMem, mem.name(), mem.limits()));
                nextMem++;
            }
        }

        int[] funcRemap = new int[oldTotalFuncs];
        Arrays.fill(funcRemap, -1);
        List<WasmModule.FuncImport> newImports = new ArrayList<>();
        int nextFunc = 0;
        for (int i = 0; i < oldImportCount; i++) {
            if (liveFunc[i]) {
                WasmModule.FuncImport imp = oldImports.get(i);
                funcRemap[i] = nextFunc;
                newImports.add(
                        new WasmModule.FuncImport(
                                nextFunc,
                                imp.module(),
                                imp.field(),
                                imp.typeIndex(),
                                imp.debugName()));
                nextFunc++;
            }
        }
        int oldProgramFuncStart = mod.programFuncStart();
        int newProgramFuncStart = 0;
        List<WasmModule.FuncDef> newDefined = new ArrayList<>();
        for (int i = 0; i < oldDefined.size(); i++) {
            int oldIdx = oldImportCount + i;
            if (liveFunc[oldIdx]) {
                WasmModule.FuncDef fn = oldDefined.get(i);
                funcRemap[oldIdx] = nextFunc;
                fn.setFuncIndex(nextFunc);
                newDefined.add(fn);
                if (i < oldProgramFuncStart) {
                    newProgramFuncStart++;
                }
                nextFunc++;
            }
        }

        int[] globalRemap = new int[oldGlobals.size()];
        Arrays.fill(globalRemap, -1);
        int oldProgramGlobalStart = mod.programGlobalStart();
        int newProgramGlobalStart = 0;
        int nextGlobal = 0;
        for (int i = 0; i < oldGlobals.size(); i++) {
            if (liveGlobal[i]) {
                globalRemap[i] = nextGlobal++;
                if (i < oldProgramGlobalStart) {
                    newProgramGlobalStart++;
                }
            }
        }

        List<WasmModule.GlobalDef> newGlobals = new ArrayList<>(nextGlobal);
        for (int i = 0; i < oldGlobals.size(); i++) {
            if (liveGlobal[i]) {
                WasmModule.GlobalDef g = oldGlobals.get(i);
                List<WasmInstr> remappedInit = new ArrayList<>(g.init().size());
                for (WasmInstr ins : g.init()) {
                    if (ins instanceof WasmInstr.Idx idx) {
                        if (idx.op().idxKind() == WasmInstr.IdxOp.IdxKind.FUNC) {
                            remappedInit.add(new WasmInstr.Idx(idx.op(), funcRemap[idx.index()]));
                            continue;
                        } else if (idx.op().idxKind() == WasmInstr.IdxOp.IdxKind.GLOBAL) {
                            remappedInit.add(new WasmInstr.Idx(idx.op(), globalRemap[idx.index()]));
                            continue;
                        }
                    }
                    remappedInit.add(ins);
                }
                newGlobals.add(
                        new WasmModule.GlobalDef(
                                globalRemap[i], g.name(), g.type(), g.mutable(), remappedInit));
            }
        }

        List<WasmModule.DataSegment> oldDataSegments = mod.dataSegments();
        int[] dataRemap = new int[oldDataSegments.size()];
        Arrays.fill(dataRemap, -1);
        List<WasmModule.DataSegment> newDataSegments = new ArrayList<>(oldDataSegments.size());
        int nextData = 0;
        for (int d = 0; d < oldDataSegments.size(); d++) {
            WasmModule.DataSegment seg = oldDataSegments.get(d);
            if (seg instanceof WasmModule.ActiveData a) {
                int mappedMem = a.memoryIndex() < memRemap.length ? memRemap[a.memoryIndex()] : -1;
                if (mappedMem >= 0) {
                    dataRemap[d] = nextData++;
                    newDataSegments.add(
                            new WasmModule.ActiveData(mappedMem, a.offset(), a.bytes()));
                }
            } else if (liveData[d]) {
                dataRemap[d] = nextData++;
                newDataSegments.add(seg);
            }
        }

        for (WasmModule.FuncDef fn : newDefined) {
            fn.code()
                    .remapFuncsGlobalsMemoriesAndData(
                            idx -> funcRemap[idx],
                            idx -> globalRemap[idx],
                            idx -> memRemap[idx],
                            idx -> dataRemap[idx]);
        }

        List<WasmModule.ExportDef> newExports = new ArrayList<>(mod.exports().size());
        for (WasmModule.ExportDef e : mod.exports()) {
            int remapped =
                    switch (e.kind()) {
                        case FUNC -> funcRemap[e.index()];
                        case MEMORY -> memRemap[e.index()];
                        case GLOBAL -> globalRemap[e.index()];
                        case TAG -> e.index();
                    };
            newExports.add(new WasmModule.ExportDef(e.name(), e.kind(), remapped));
        }

        Set<Integer> newDeclaredFuncRefs = new LinkedHashSet<>();
        for (int fidx : mod.declaredFuncRefs()) {
            if (fidx >= 0 && fidx < funcRemap.length && funcRemap[fidx] >= 0) {
                newDeclaredFuncRefs.add(funcRemap[fidx]);
            }
        }

        int newStartFunc = mod.startFuncIndex() >= 0 ? funcRemap[mod.startFuncIndex()] : -1;

        mod.applyPruned(
                newImports,
                newMemImports,
                newDefinedMemories,
                newDefined,
                newGlobals,
                newExports,
                newDataSegments,
                newDeclaredFuncRefs,
                newStartFunc,
                newProgramFuncStart,
                newProgramGlobalStart);

        if (userFuncSymbols != null && !userFuncSymbols.isEmpty()) {
            Map<Integer, String[]> remappedSymbols = new LinkedHashMap<>();
            for (Map.Entry<Integer, String[]> entry : userFuncSymbols.entrySet()) {
                int oldIdx = entry.getKey();
                if (oldIdx >= 0 && oldIdx < funcRemap.length && funcRemap[oldIdx] >= 0) {
                    remappedSymbols.put(funcRemap[oldIdx], entry.getValue());
                }
            }
            userFuncSymbols.clear();
            userFuncSymbols.putAll(remappedSymbols);
        }
    }
}
