package org.babblelang.backend.wasm;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.babblelang.analysis.model.CompilationTarget;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.runtime.wasm.WasmArrayOpsGen;
import org.babblelang.runtime.wasm.WasmRuntimeGen;

/**
 * Exports the entry module's {@code export def} functions as WebAssembly function exports ({@code
 * BIP025-I4}, {@code BIP104-I1}).
 *
 * <p>Pure non-{@code void} scalar {@code export def} functions export their unboxed direct function
 * directly on both {@code wasm-bare} and {@code wasm-js} for zero-marshalling host and Wasm-to-Wasm
 * calls. On {@code wasm-js}, capture-free, non-optional, non-variadic {@code export def} functions
 * taking or returning {@code string}/{@code string?}, {@code array of byte}/{@code (array of
 * byte)?}, or {@code void} emit a boundary trampoline marshalling {@code wasm:js-string} {@code
 * externref} strings and {@code $I8Arr} byte arrays while recording {@link HostExportSpec} metadata
 * for {@code instance.babble.<name>} in the generated {@code .mjs} loader.
 */
public final class WasmHostExports {
    public enum AbiKind {
        SCALAR("s"),
        BOOL("z"),
        VOID("v"),
        STRING("str"),
        NULLABLE_STRING("str?"),
        BYTES("bytes"),
        NULLABLE_BYTES("bytes?");

        private final String wireTag;

        AbiKind(String wireTag) {
            this.wireTag = wireTag;
        }

        public String wireTag() {
            return wireTag;
        }

        public boolean isBytes() {
            return this == BYTES || this == NULLABLE_BYTES;
        }

        public boolean isNullable() {
            return this == NULLABLE_STRING || this == NULLABLE_BYTES;
        }
    }

    public record HostExportSpec(
            String name, List<AbiKind> params, AbiKind result, boolean usesBytes) {
        public HostExportSpec {
            params = List.copyOf(params);
        }
    }

    private WasmHostExports() {}

    /** Serializes {@code specs} into a compact JSON object embedded in {@code app.mjs}. */
    public static String toJson(List<HostExportSpec> specs) {
        if (specs == null || specs.isEmpty()) {
            return "{}";
        }
        StringBuilder sb = new StringBuilder();
        sb.append('{');
        boolean first = true;
        for (HostExportSpec s : specs) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            WasmSourceMapBuilder.appendJsonString(sb, s.name());
            sb.append(":{\"p\":[");
            for (int i = 0; i < s.params().size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                WasmSourceMapBuilder.appendJsonString(sb, s.params().get(i).wireTag());
            }
            sb.append("],\"r\":");
            WasmSourceMapBuilder.appendJsonString(sb, s.result().wireTag());
            sb.append('}');
        }
        sb.append('}');
        return sb.toString();
    }

    /**
     * Exports eligible top-level {@code export def} functions of {@code entry}, returning {@code
     * wasm-js} {@link HostExportSpec} metadata for {@code instance.babble}.
     */
    static List<HostExportSpec> exportFunctions(
            WasmModule mod,
            WasmTypeSystem ts,
            WasmRuntimeGen rt,
            WasmArrayOpsGen arrays,
            WasmProgramLinker.ModuleLinkInfo entry,
            CompilationTarget target) {
        Set<String> taken = new HashSet<>();
        for (WasmModule.ExportDef e : mod.exports()) {
            taken.add(e.name());
        }
        List<HostExportSpec> specs = new ArrayList<>();
        for (String name : entry.input.hir().exports()) {
            WasmProgramLinker.FuncInfo fi = entry.immutableTopLevelFuncs.get(name);
            if (fi == null || !isEligibleCallable(fi) || taken.contains(name)) {
                continue;
            }
            if (hasScalarAbi(fi)) {
                taken.add(name);
                mod.addExport(name, WasmModule.ExportKind.FUNC, fi.directFuncIdx);
                if (target == CompilationTarget.WASM_JS && !hasHalfFloatScalar(fi)) {
                    List<AbiKind> paramKinds = new ArrayList<>(fi.hir.params().size());
                    for (HirParam p : fi.hir.params()) {
                        paramKinds.add(
                                p.kind() == PrimitiveKind.BOOL ? AbiKind.BOOL : AbiKind.SCALAR);
                    }
                    AbiKind retKind =
                            fi.hir.returnKind() == PrimitiveKind.BOOL
                                    ? AbiKind.BOOL
                                    : AbiKind.SCALAR;
                    specs.add(new HostExportSpec(name, paramKinds, retKind, false));
                }
                continue;
            }
            if (target != CompilationTarget.WASM_JS) {
                continue;
            }
            LoweringTargets.ExportedFunctionTarget eft =
                    entry.input.hir().ownExportedFunctions().get(name);
            FunctionType fnType = unwrapFunctionType(eft != null ? eft.callableType() : null);
            if (fnType == null
                    || !fnType.typeParameters().isEmpty()
                    || fnType.parameters().size() != fi.hir.params().size()) {
                continue;
            }
            HostExportSpec spec = classifyExtendedJsAbi(name, fi, fnType);
            if (spec == null) {
                continue;
            }
            taken.add(name);
            int wrapperIdx = emitJsExportTrampoline(mod, ts, rt, arrays, fi, spec);
            mod.addExport(name, WasmModule.ExportKind.FUNC, wrapperIdx);
            specs.add(spec);
        }
        return List.copyOf(specs);
    }

    private static boolean isEligibleCallable(WasmProgramLinker.FuncInfo fi) {
        return !fi.hasEnvParam
                && !fi.hasThisParam
                && !fi.hasOptMaskParam
                && !fi.hasBoxedMissingOptParams
                && fi.hir.restIndex() < 0
                && fi.hir.packRestIndex() < 0;
    }

    private static boolean hasScalarAbi(WasmProgramLinker.FuncInfo fi) {
        if (!isEligibleCallable(fi)) {
            return false;
        }
        for (HirParam p : fi.hir.params()) {
            if (!p.kind().isPrimitive()) {
                return false;
            }
        }
        return fi.hir.returnKind().isPrimitive();
    }

    private static boolean hasHalfFloatScalar(WasmProgramLinker.FuncInfo fi) {
        for (HirParam p : fi.hir.params()) {
            if (p.kind().isHalfFloat()) {
                return true;
            }
        }
        return fi.hir.returnKind().isHalfFloat();
    }

    private static FunctionType unwrapFunctionType(Type raw) {
        Type cur = unwrapAliases(raw);
        return cur instanceof FunctionType f ? f : null;
    }

    private static Type unwrapAliases(Type type) {
        Type cur = type;
        int guard = 0;
        while (cur instanceof Type.TypeAlias ta && guard++ < 16) {
            cur = ta.aliased();
        }
        return cur;
    }

    private static Type unwrapNonNullBase(Type type) {
        Type cur = type;
        int guard = 0;
        while (guard++ < 16) {
            Type next = Type.unrefined(Type.withoutNull(unwrapAliases(cur)));
            if (next == cur) {
                return cur;
            }
            cur = next;
        }
        return cur;
    }

    private static HostExportSpec classifyExtendedJsAbi(
            String name, WasmProgramLinker.FuncInfo fi, FunctionType fnType) {
        List<AbiKind> params = new ArrayList<>(fi.hir.params().size());
        boolean usesBytes = false;
        for (int i = 0; i < fi.hir.params().size(); i++) {
            HirParam hp = fi.hir.params().get(i);
            Type pt = fnType.parameters().get(i).type();
            AbiKind kind = classifyValueAbi(hp.kind(), pt, false);
            if (kind == null) {
                return null;
            }
            if (kind.isBytes()) {
                usesBytes = true;
            }
            params.add(kind);
        }
        AbiKind ret = classifyValueAbi(fi.hir.returnKind(), fnType.result(), true);
        if (ret == null) {
            return null;
        }
        if (ret.isBytes()) {
            usesBytes = true;
        }
        return new HostExportSpec(name, params, ret, usesBytes);
    }

    private static AbiKind classifyValueAbi(PrimitiveKind pk, Type type, boolean allowVoid) {
        if (pk != null && pk.isPrimitive()) {
            if (pk.isHalfFloat()) {
                return null;
            }
            return pk == PrimitiveKind.BOOL ? AbiKind.BOOL : AbiKind.SCALAR;
        }
        Type aliased = unwrapAliases(type);
        if (allowVoid && aliased == Type.NULL) {
            return AbiKind.VOID;
        }
        boolean nullable = Type.containsNull(aliased);
        Type base = unwrapNonNullBase(aliased);
        if (base == Type.STRING) {
            return nullable ? AbiKind.NULLABLE_STRING : AbiKind.STRING;
        }
        if (base instanceof Type.Array arr) {
            Type elem = unwrapAliases(arr.element());
            if (!Type.containsNull(elem) && Type.unrefined(elem) == Type.BYTE) {
                return nullable ? AbiKind.NULLABLE_BYTES : AbiKind.BYTES;
            }
        }
        return null;
    }

    private static WasmValType wasmBoundaryType(WasmTypeSystem ts, PrimitiveKind pk, AbiKind kind) {
        return switch (kind) {
            case SCALAR, BOOL -> ts.valTypeFor(pk);
            case STRING, NULLABLE_STRING -> WasmValType.EXTERNREF;
            case BYTES, NULLABLE_BYTES -> WasmValType.refNull(ts.i8ArrType);
            case VOID -> throw new IllegalStateException("VOID has no Wasm value type");
        };
    }

    private static int emitJsExportTrampoline(
            WasmModule mod,
            WasmTypeSystem ts,
            WasmRuntimeGen rt,
            WasmArrayOpsGen arrays,
            WasmProgramLinker.FuncInfo fi,
            HostExportSpec spec) {
        List<WasmValType> wasmParams = new ArrayList<>(spec.params().size());
        List<String> paramNames = new ArrayList<>(spec.params().size());
        for (int i = 0; i < spec.params().size(); i++) {
            HirParam hp = fi.hir.params().get(i);
            wasmParams.add(wasmBoundaryType(ts, hp.kind(), spec.params().get(i)));
            paramNames.add(hp.name());
        }
        List<WasmValType> wasmResults =
                spec.result() == AbiKind.VOID
                        ? List.of()
                        : List.of(wasmBoundaryType(ts, fi.hir.returnKind(), spec.result()));
        int sigIdx = ts.internFuncType(wasmParams, wasmResults);
        WasmModule.FuncDef wrapper =
                mod.addFunction(
                        "export_" + WasmProgramLinker.sanitizeName(spec.name()),
                        sigIdx,
                        paramNames);
        int paramCount = wasmParams.size();
        int exnVal = wrapper.addLocal("exnVal", ts.anyRef(), paramCount);
        int exnLine = wrapper.addLocal("exnLine", WasmValType.I32, paramCount);
        int exnRef = wrapper.addLocal("exnRef", WasmValType.EXNREF, paramCount);
        int resLocal =
                wasmResults.isEmpty()
                        ? -1
                        : wrapper.addLocal("res", wasmResults.get(0), paramCount);
        int retAnyLocal =
                (spec.result() == AbiKind.STRING
                                || spec.result() == AbiKind.NULLABLE_STRING
                                || spec.result() == AbiKind.BYTES
                                || spec.result() == AbiKind.NULLABLE_BYTES)
                        ? wrapper.addLocal("retAny", ts.anyRef(), paramCount)
                        : -1;

        WasmCodeBuilder wc = wrapper.code();
        int line = fi.hir.line();
        wc.refNull(ts.stringType).globalSet(rt.gLastError);
        wc.i32Const(0).globalSet(rt.gLastErrorSite);
        wc.block()
                .blockType(ts.exnCatchRefTripleType)
                .tryTable(List.of(WasmInstr.CatchClause.catchRefTag(rt.babbleExnTag, 0)));

        for (int i = 0; i < spec.params().size(); i++) {
            HirParam hp = fi.hir.params().get(i);
            AbiKind pk = spec.params().get(i);
            switch (pk) {
                case SCALAR -> wc.localGet(i);
                case BOOL -> wc.localGet(i).i32Const(0).op(WasmInstr.SimpleOp.I32_NE);
                case STRING -> {
                    wc.localGet(i).refIsNull().if_();
                    rt.emitStringLit(wc, "Null argument for non-null parameter: " + hp.name());
                    wc.i32Const(line).call(rt.fnThrowMsg).unreachable().end();
                    wc.localGet(i).call(rt.fnFromExternStr);
                }
                case NULLABLE_STRING ->
                        wc.localGet(i)
                                .refIsNull()
                                .if_(WasmValType.refNull(ts.stringType))
                                .refNull(ts.stringType)
                                .else_()
                                .localGet(i)
                                .call(rt.fnFromExternStr)
                                .end();
                case BYTES -> {
                    wc.localGet(i).refIsNull().if_();
                    rt.emitStringLit(wc, "Null argument for non-null parameter: " + hp.name());
                    wc.i32Const(line).call(rt.fnThrowMsg).unreachable().end();
                    wc.globalGet(arrays.gTdByte)
                            .refAsNonNull()
                            .i32Const(0)
                            .localGet(i)
                            .refAsNonNull()
                            .structNew(ts.byteArrayType);
                }
                case NULLABLE_BYTES ->
                        wc.localGet(i)
                                .refIsNull()
                                .if_(WasmValType.refNull(ts.byteArrayType))
                                .refNull(ts.byteArrayType)
                                .else_()
                                .globalGet(arrays.gTdByte)
                                .refAsNonNull()
                                .i32Const(0)
                                .localGet(i)
                                .refAsNonNull()
                                .structNew(ts.byteArrayType)
                                .end();
                case VOID -> throw new IllegalStateException("Parameter cannot have VOID ABI");
            }
        }

        wc.call(fi.directFuncIdx);

        switch (spec.result()) {
            case VOID -> wc.drop();
            case SCALAR, BOOL -> wc.localSet(resLocal);
            case STRING, NULLABLE_STRING ->
                    wc.localTee(retAnyLocal)
                            .refIsNull()
                            .if_(WasmValType.EXTERNREF)
                            .refNull(WasmValType.HeapType.Abstract.EXTERN)
                            .else_()
                            .localGet(retAnyLocal)
                            .refCast(ts.stringType)
                            .call(rt.fnToExternStr)
                            .end()
                            .localSet(resLocal);
            case BYTES, NULLABLE_BYTES ->
                    wc.localTee(retAnyLocal)
                            .refIsNull()
                            .if_(WasmValType.refNull(ts.i8ArrType))
                            .refNull(ts.i8ArrType)
                            .else_()
                            .localGet(retAnyLocal)
                            .refCast(ts.byteArrayType)
                            .structGet(ts.byteArrayType, WasmTypeSystem.ARRAY_DATA_FIELD)
                            .end()
                            .localSet(resLocal);
        }

        wc.br(2)
                .end() // end try_table
                .unreachable()
                .end() // end exnCatchRefTripleType block
                .localSet(exnRef)
                .localSet(exnLine)
                .localSet(exnVal)
                .localGet(exnLine)
                .globalSet(rt.gLastErrorSite)
                .localGet(exnVal)
                .refAsNonNull()
                .call(rt.fnFormat)
                .globalSet(rt.gLastError)
                .localGet(exnRef)
                .refAsNonNull()
                .throwRef()
                .end(); // end outer done block

        if (resLocal >= 0) {
            wc.localGet(resLocal);
        }
        return wrapper.funcIndex();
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
