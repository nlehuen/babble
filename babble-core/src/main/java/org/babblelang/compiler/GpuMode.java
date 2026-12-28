package org.babblelang.compiler;

import java.util.Locale;

/**
 * Opt-in compute GPU offload policy for WebAssembly 3.0 ahead-of-time builds ({@code BIP092-D1}).
 */
public enum GpuMode {
    /** Default CPU-only compilation: zero GPU imports, zero GPU structs, zero WGSL segments. */
    NONE("none"),

    /**
     * Emits the WebGPU bridge and passive WGSL segments on {@code wasm-js}; uses GPU when a WebGPU
     * adapter and synchronous readback bridge are available, falling back transparently to CPU
     * otherwise.
     */
    AUTO("auto"),

    /**
     * Requires an active WebGPU adapter and synchronous readback bridge at instantiation time on
     * {@code wasm-js} (rejected at compile time on {@code wasm-bare}).
     */
    WEBGPU("webgpu");

    private final String cliName;

    GpuMode(String cliName) {
        this.cliName = cliName;
    }

    public String cliName() {
        return cliName;
    }

    public boolean isEnabled() {
        return this != NONE;
    }

    public boolean isRequired() {
        return this == WEBGPU;
    }

    public static GpuMode parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return NONE;
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "none", "off", "false", "cpu" -> NONE;
            case "auto" -> AUTO;
            case "webgpu", "wgpu", "gpu" -> WEBGPU;
            default ->
                    throw new IllegalArgumentException(
                            "Invalid --gpu mode '"
                                    + raw
                                    + "' (expected 'none', 'auto', or 'webgpu')");
        };
    }
}
