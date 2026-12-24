package org.babblelang.backend.wasm;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.babblelang.ir.hir.HirParam;

/**
 * Exports the entry module's scalar {@code export def} functions as WebAssembly function exports
 * ({@code BIP025-I4}).
 *
 * <p>A top-level {@code export def name = fn (...)} of the entry module whose parameters and result
 * are all Wasm-native scalars ({@code bool}, {@code byte} to {@code char}, {@code long}, {@code
 * float}, {@code double}) is exported under its Babble name with its unboxed direct signature, so
 * the host, or another Wasm module importing it, calls it with zero marshalling. Functions with
 * captures, optional parameters or reference-typed parameters or results stay internal. The host
 * runs {@code _start} (or {@code _babble_run}) before calling an export, so module state is
 * initialized.
 */
final class WasmHostExports {
    private WasmHostExports() {}

    /** Adds one export per scalar {@code export def} function of {@code entry}. */
    static int exportScalarFunctions(WasmModule mod, WasmProgramLinker.ModuleLinkInfo entry) {
        Set<String> taken = new HashSet<>();
        for (WasmModule.ExportDef e : mod.exports()) {
            taken.add(e.name());
        }
        int count = 0;
        for (String name : entry.input.hir().exports()) {
            WasmProgramLinker.FuncInfo fi = entry.immutableTopLevelFuncs.get(name);
            if (fi != null && hasScalarAbi(fi) && taken.add(name)) {
                mod.addExport(name, WasmModule.ExportKind.FUNC, fi.directFuncIdx);
                count++;
            }
        }
        return count;
    }

    private static boolean hasScalarAbi(WasmProgramLinker.FuncInfo fi) {
        if (fi.hasEnvParam
                || fi.hasThisParam
                || fi.hasOptMaskParam
                || fi.hasBoxedMissingOptParams) {
            return false;
        }
        for (HirParam p : fi.hir.params()) {
            if (!p.kind().isPrimitive()) {
                return false;
            }
        }
        return fi.hir.returnKind().isPrimitive();
    }

    /**
     * Exports compact WasmGC {@code $I8Arr} transfer helpers plus the opt-in {@code _babble_mem}
     * zero-copy linear-memory host staging bridge ({@code BIP073-D10}, {@code BIP089-D4}).
     */
    static void exportByteArrayHostBridge(
            WasmModule mod,
            WasmTypeSystem ts,
            org.babblelang.runtime.wasm.WasmLinearMemoryGen linearMem) {
        WasmValType refI8 = WasmValType.ref(ts.i8ArrType);
        WasmValType i32 = WasmValType.I32;

        // Zero-copy linear-memory transfer slab exports (BIP089-D4)
        int memIdx = linearMem.ensureLocalMemory();
        mod.addExport("_babble_mem", WasmModule.ExportKind.MEMORY, memIdx);
        mod.addExport("_babble_io_alloc", WasmModule.ExportKind.FUNC, linearMem.ensureHeapAlloc());
        mod.addExport("_babble_io_free", WasmModule.ExportKind.FUNC, linearMem.ensureHeapFree());
        mod.addExport(
                "_babble_bytes_copy_from_mem",
                WasmModule.ExportKind.FUNC,
                linearMem.ensureBytesCopyFromMem());
        mod.addExport(
                "_babble_bytes_copy_to_mem",
                WasmModule.ExportKind.FUNC,
                linearMem.ensureBytesCopyToMem());

        WasmModule.FuncDef fNew =
                mod.addFunction(
                        "_babble_bytes_new",
                        ts.internFuncType(List.of(i32), List.of(refI8)),
                        List.of("len"));
        fNew.code().localGet(0).arrayNewDefault(ts.i8ArrType);
        mod.addExport("_babble_bytes_new", WasmModule.ExportKind.FUNC, fNew.funcIndex());

        WasmModule.FuncDef fLen =
                mod.addFunction(
                        "_babble_bytes_len",
                        ts.internFuncType(List.of(refI8), List.of(i32)),
                        List.of("arr"));
        fLen.code().localGet(0).arrayLen();
        mod.addExport("_babble_bytes_len", WasmModule.ExportKind.FUNC, fLen.funcIndex());

        WasmModule.FuncDef fGetU8 =
                mod.addFunction(
                        "_babble_bytes_get_u8",
                        ts.internFuncType(List.of(refI8, i32), List.of(i32)),
                        List.of("arr", "off"));
        fGetU8.code().localGet(0).localGet(1).arrayGetU(ts.i8ArrType);
        mod.addExport("_babble_bytes_get_u8", WasmModule.ExportKind.FUNC, fGetU8.funcIndex());

        WasmModule.FuncDef fGetI32 =
                mod.addFunction(
                        "_babble_bytes_get_i32",
                        ts.internFuncType(List.of(refI8, i32), List.of(i32)),
                        List.of("arr", "off"));
        fGetI32.code()
                .localGet(0)
                .localGet(1)
                .arrayGetU(ts.i8ArrType)
                .localGet(0)
                .localGet(1)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .arrayGetU(ts.i8ArrType)
                .i32Const(8)
                .op(WasmInstr.SimpleOp.I32_SHL)
                .op(WasmInstr.SimpleOp.I32_OR)
                .localGet(0)
                .localGet(1)
                .i32Const(2)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .arrayGetU(ts.i8ArrType)
                .i32Const(16)
                .op(WasmInstr.SimpleOp.I32_SHL)
                .op(WasmInstr.SimpleOp.I32_OR)
                .localGet(0)
                .localGet(1)
                .i32Const(3)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .arrayGetU(ts.i8ArrType)
                .i32Const(24)
                .op(WasmInstr.SimpleOp.I32_SHL)
                .op(WasmInstr.SimpleOp.I32_OR);
        mod.addExport("_babble_bytes_get_i32", WasmModule.ExportKind.FUNC, fGetI32.funcIndex());

        WasmModule.FuncDef fSetU8 =
                mod.addFunction(
                        "_babble_bytes_set_u8",
                        ts.internFuncType(List.of(refI8, i32, i32), List.of()),
                        List.of("arr", "off", "b"));
        fSetU8.code().localGet(0).localGet(1).localGet(2).arraySet(ts.i8ArrType);
        mod.addExport("_babble_bytes_set_u8", WasmModule.ExportKind.FUNC, fSetU8.funcIndex());

        WasmModule.FuncDef fSetI32x4 =
                mod.addFunction(
                        "_babble_bytes_set_i32x4",
                        ts.internFuncType(List.of(refI8, i32, i32, i32, i32, i32), List.of()),
                        List.of("arr", "off", "w0", "w1", "w2", "w3"));
        WasmCodeBuilder sc = fSetI32x4.code();
        for (int w = 0; w < 4; w++) {
            int wParam = 2 + w;
            for (int b = 0; b < 4; b++) {
                int byteOff = w * 4 + b;
                sc.localGet(0).localGet(1);
                if (byteOff > 0) {
                    sc.i32Const(byteOff).op(WasmInstr.SimpleOp.I32_ADD);
                }
                sc.localGet(wParam);
                if (b > 0) {
                    sc.i32Const(b * 8).op(WasmInstr.SimpleOp.I32_SHR_U);
                }
                sc.arraySet(ts.i8ArrType);
            }
        }
        mod.addExport("_babble_bytes_set_i32x4", WasmModule.ExportKind.FUNC, fSetI32x4.funcIndex());
    }
}
