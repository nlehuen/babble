package org.babblelang.backend.nativecpp;

import java.nio.file.Path;
import java.util.Locale;
import org.babblelang.compiler.AotRequest;

/**
 * Validated compilation options for {@code babble-backend-native} ({@code BIP050-I1}).
 *
 * @param emitCpp {@code true} to emit self-contained restricted C++17 sources ({@code --emit-cpp})
 *     without invoking a C++ toolchain
 * @param debug {@code true} to retain full {@code [inlined]} site metadata, {@code #line}
 *     directives, and unstripped symbols ({@code -dbg})
 * @param embedSourcesContent whether source contents may be embedded in debug outputs
 * @param optLevel Babble HIR & C++ optimization level ({@code 0}, {@code 1}, or {@code 2})
 * @param arch {@code "fat"} (Cosmopolitan APE default) or {@code "host"}
 * @param cpu {@code "baseline"} (default), {@code "x86-64-v3"}, or {@code "native"}
 * @param gc {@code "rc"} (default) or {@code "none"}
 * @param cxxCompiler optional explicit C++17 compiler command/path ({@code -cxx})
 * @param zipDir optional directory to bundle under {@code /zip/...} on APE outputs ({@code -zip})
 */
public record NativeCompileOptions(
        boolean emitCpp,
        boolean debug,
        boolean embedSourcesContent,
        int optLevel,
        String arch,
        String cpu,
        String gc,
        String cxxCompiler,
        Path zipDir) {

    public NativeCompileOptions {
        arch = normalizeChoice(arch, "fat", "-arch", "fat", "host");
        cpu = normalizeChoice(cpu, "baseline", "-cpu", "baseline", "x86-64-v3", "native");
        gc = normalizeChoice(gc, "rc", "-gc", "rc", "none");
        if (optLevel < 0 || optLevel > 2) {
            throw new IllegalArgumentException("Invalid optimization level: " + optLevel);
        }
        if (cxxCompiler != null && cxxCompiler.isBlank()) {
            cxxCompiler = null;
        }
    }

    public static NativeCompileOptions defaults(int optLevel, boolean debug) {
        return new NativeCompileOptions(
                false, debug, true, optLevel, "fat", "baseline", "rc", null, null);
    }

    public static NativeCompileOptions fromRequest(AotRequest request) {
        int opt = request.optLevel() != null ? request.optLevel() : 1;
        boolean emitCpp = request.mode() == AotRequest.Mode.CPP_SOURCE;
        AotRequest.NativeOptions n = request.nativeOptions();
        return new NativeCompileOptions(
                emitCpp,
                request.debug(),
                request.embedSourcesContent(),
                opt,
                n.arch(),
                n.cpu(),
                n.gc(),
                n.cxxCompiler(),
                n.zipDir());
    }

    private static String normalizeChoice(
            String raw, String defaultVal, String flag, String... allowed) {
        if (raw == null || raw.isBlank()) {
            return defaultVal;
        }
        String norm = raw.trim().toLowerCase(Locale.ROOT);
        for (String a : allowed) {
            if (a.equals(norm)) {
                return a;
            }
        }
        throw new IllegalArgumentException(
                "Invalid "
                        + flag
                        + " value: "
                        + raw
                        + " (expected "
                        + String.join(", ", allowed)
                        + ")");
    }
}
