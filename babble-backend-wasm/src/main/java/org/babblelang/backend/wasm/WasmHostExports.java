package org.babblelang.backend.wasm;

import java.util.HashSet;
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
}
