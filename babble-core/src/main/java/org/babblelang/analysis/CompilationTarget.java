package org.babblelang.analysis;

import java.util.List;
import java.util.Locale;

/**
 * Compilation backend target profile ({@code BIP025-D3}, {@code BIP025-D8}, {@code BIP051-D4}).
 *
 * <p>Kept strictly AST-free inside {@code org.babblelang.analysis} so front-end analysis, HIR
 * construction, Nanopass optimization ({@code FbipReusePass}), standard-library overlay resolution,
 * and backend emitters share one target abstraction.
 */
public enum CompilationTarget {
    /** Standard JVM bytecode backend ({@code babblec -target jvm}, the default). */
    JVM("jvm", List.of(".jvm.ba", ".ba")),
    /**
     * WebAssembly 3.0 (WasmGC) targeting browsers and Node.js with {@code app.mjs} glue ({@code
     * BIP025-D8}).
     */
    WASM_JS("wasm-js", List.of(".wasm-js.ba", ".wasm.ba", ".ba")),
    /** WebAssembly 3.0 (WasmGC) pure-compute module with zero host imports ({@code BIP025-D8}). */
    WASM_BARE("wasm-bare", List.of(".wasm-bare.ba", ".wasm.ba", ".ba")),
    /**
     * Native Cosmopolitan C++17 / APE executable and C++17 source backend ({@code babblec -target
     * native}, {@code BIP050-I1}).
     */
    NATIVE("native", List.of(".native.ba", ".ba")),
    /**
     * Static GC-free / exception-free restricted C++17 backend for embedded and bare-metal targets
     * such as {@code ESP32} ({@code babblec -target native-nogc}, {@code BIP050-I5}).
     */
    NATIVE_NOGC("native-nogc", List.of(".native-nogc.ba", ".native.ba", ".ba"));

    private final String cliName;
    private final List<String> overlaySuffixes;

    CompilationTarget(String cliName, List<String> overlaySuffixes) {
        this.cliName = cliName;
        this.overlaySuffixes = overlaySuffixes;
    }

    /**
     * Canonical CLI and diagnostic target name ({@code jvm}, {@code wasm-js}, {@code wasm-bare},
     * {@code native}).
     */
    public String cliName() {
        return cliName;
    }

    /**
     * Ordered standard-library overlay suffixes probed from most specific to portable fallback
     * ({@code BIP051-D4}).
     */
    public List<String> overlaySuffixes() {
        return overlaySuffixes;
    }

    public boolean isWasm() {
        return this == WASM_JS || this == WASM_BARE;
    }

    public boolean isWasmBare() {
        return this == WASM_BARE;
    }

    public boolean isNative() {
        return this == NATIVE || this == NATIVE_NOGC;
    }

    public boolean isNativeNoGc() {
        return this == NATIVE_NOGC;
    }

    /**
     * Parses a CLI {@code -target} value.
     *
     * @throws IllegalArgumentException if unknown or unsupported
     */
    public static CompilationTarget parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return JVM;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "jvm" -> JVM;
            case "wasm-js", "wasm_js" -> WASM_JS;
            case "wasm-bare", "wasm_bare" -> WASM_BARE;
            case "native" -> NATIVE;
            case "native-nogc", "native_nogc" -> NATIVE_NOGC;
            case "wasm-wasi", "wasm_wasi" ->
                    throw new IllegalArgumentException(
                            "Target wasm-wasi is deferred until the WasmGC Component Model Canonical ABI stabilizes (BIP025-D8)");
            default ->
                    throw new IllegalArgumentException(
                            "Unknown compilation target: "
                                    + raw
                                    + " (expected jvm, wasm-js, wasm-bare, native, or native-nogc)");
        };
    }
}
