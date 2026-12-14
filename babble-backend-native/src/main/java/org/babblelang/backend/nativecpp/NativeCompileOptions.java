package org.babblelang.backend.nativecpp;

import java.nio.file.Path;
import java.util.Locale;
import org.babblelang.analysis.CompilationTarget;
import org.babblelang.compiler.AotRequest;

/**
 * Validated compilation options for {@code babble-backend-native} ({@code BIP050-I1}, {@code
 * BIP050-I5}).
 *
 * @param target {@link CompilationTarget#NATIVE} or {@link CompilationTarget#NATIVE_NOGC}
 * @param emitCpp {@code true} to emit self-contained restricted C++17 sources ({@code --emit-cpp})
 *     without invoking a C++ toolchain
 * @param debug {@code true} to retain full {@code [inlined]} site metadata, {@code #line}
 *     directives, and unstripped symbols ({@code -dbg})
 * @param embedSourcesContent whether source contents may be embedded in debug outputs
 * @param optLevel Babble HIR & C++ optimization level ({@code 0}, {@code 1}, or {@code 2})
 * @param arch {@code "fat"} (Cosmopolitan APE default) or {@code "host"}
 * @param cpu {@code "baseline"} (default), {@code "x86-64-v3"}, or {@code "native"}
 * @param gc {@code "rc"} (default on {@code native}), {@code "none"} (default on {@code
 *     native-nogc}, Level A deterministic {@code unique} heap), or {@code "zero"} (Level B
 *     zero-heap stack/static embedded mode)
 * @param cxxCompiler optional explicit C++17 compiler command/path ({@code -cxx})
 * @param zipDir optional directory to bundle under {@code /zip/...} on APE outputs ({@code -zip})
 */
public record NativeCompileOptions(
        CompilationTarget target,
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
        if (target == null) {
            target =
                    (gc != null
                                    && ("none".equalsIgnoreCase(gc.trim())
                                            || "zero".equalsIgnoreCase(gc.trim())))
                            ? CompilationTarget.NATIVE_NOGC
                            : CompilationTarget.NATIVE;
        }
        if (!target.isNative()) {
            throw new IllegalArgumentException(
                    "NativeCompileOptions requires a native target, got: " + target);
        }
        arch = normalizeChoice(arch, "fat", "-arch", "fat", "host");
        cpu = normalizeChoice(cpu, "baseline", "-cpu", "baseline", "x86-64-v3", "native");
        String defaultGc = target == CompilationTarget.NATIVE_NOGC ? "none" : "rc";
        gc = normalizeChoice(gc, defaultGc, "-gc", "rc", "none", "zero");
        if (target == CompilationTarget.NATIVE_NOGC && "rc".equals(gc)) {
            throw new IllegalArgumentException(
                    "Target native-nogc does not allow -gc rc (expected none or zero)");
        }
        if (optLevel < 0 || optLevel > 2) {
            throw new IllegalArgumentException("Invalid optimization level: " + optLevel);
        }
        if (cxxCompiler != null && cxxCompiler.isBlank()) {
            cxxCompiler = null;
        }
    }

    /** Backwards-compatible 9-argument constructor inferring {@code target} from {@code gc}. */
    public NativeCompileOptions(
            boolean emitCpp,
            boolean debug,
            boolean embedSourcesContent,
            int optLevel,
            String arch,
            String cpu,
            String gc,
            String cxxCompiler,
            Path zipDir) {
        this(
                null,
                emitCpp,
                debug,
                embedSourcesContent,
                optLevel,
                arch,
                cpu,
                gc,
                cxxCompiler,
                zipDir);
    }

    /**
     * {@code true} when compiling under the static no-GC / {@code -fno-exceptions} subset ({@code
     * -gc none} or {@code -gc zero}, {@code BIP050-I5}).
     */
    public boolean isNoGc() {
        return !"rc".equals(gc);
    }

    /**
     * {@code true} when compiling under Level B zero-heap mode ({@code -gc zero}, forbidding all
     * dynamic {@code malloc}/{@code free} allocations, {@code BIP050-I5}).
     */
    public boolean isZeroHeap() {
        return "zero".equals(gc);
    }

    public static NativeCompileOptions defaults(int optLevel, boolean debug) {
        return new NativeCompileOptions(
                CompilationTarget.NATIVE,
                false,
                debug,
                true,
                optLevel,
                "fat",
                "baseline",
                "rc",
                null,
                null);
    }

    public static NativeCompileOptions noGcDefaults(int optLevel, String gcMode) {
        return new NativeCompileOptions(
                CompilationTarget.NATIVE_NOGC,
                false,
                false,
                true,
                optLevel,
                "host",
                "baseline",
                gcMode,
                null,
                null);
    }

    public static NativeCompileOptions fromRequest(AotRequest request) {
        int opt = request.optLevel() != null ? request.optLevel() : 1;
        boolean emitCpp = request.mode() == AotRequest.Mode.CPP_SOURCE;
        AotRequest.NativeOptions n = request.nativeOptions();
        return new NativeCompileOptions(
                request.target(),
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
