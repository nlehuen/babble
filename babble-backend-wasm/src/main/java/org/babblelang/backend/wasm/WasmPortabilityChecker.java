package org.babblelang.backend.wasm;

import java.util.List;
import org.babblelang.analysis.CompilationTarget;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.ir.PortabilityChecker;
import org.babblelang.ir.hir.HirModule;

/**
 * WebAssembly facade over the shared target-neutral {@link PortabilityChecker} ({@code BIP025-I0},
 * {@code BIP050-I1}).
 */
public final class WasmPortabilityChecker {
    public record Diagnostic(int line, String detail) {
        public org.babblelang.diagnostics.DiagnosticCode code() {
            return new PortabilityChecker.Diagnostic(line, detail, "wasm").code();
        }

        public org.babblelang.diagnostics.Diagnostic toDiagnostic(String sourceName) {
            return new PortabilityChecker.Diagnostic(line, detail, "wasm").toDiagnostic(sourceName);
        }

        public String format() {
            return new PortabilityChecker.Diagnostic(line, detail, "wasm").format();
        }
    }

    private WasmPortabilityChecker() {}

    public static List<Diagnostic> checkInputs(
            List<WasmProgramLinker.ModuleInput> modules, CompilationTarget target) {
        List<PortabilityChecker.ModuleInput> mapped =
                modules.stream()
                        .map(m ->
                                new PortabilityChecker.ModuleInput(
                                        m.hir(), m.staticImports().keySet()))
                        .toList();
        return PortabilityChecker.checkInputs(mapped, target).stream()
                .map(d -> new Diagnostic(d.line(), d.detail()))
                .toList();
    }

    public static List<Diagnostic> check(List<HirModule> modules, CompilationTarget target) {
        return PortabilityChecker.check(modules, target).stream()
                .map(d -> new Diagnostic(d.line(), d.detail()))
                .toList();
    }

    public static List<Diagnostic> check(HirModule module, CompilationTarget target) {
        return check(List.of(module), target);
    }

    public static boolean isPortable(List<HirModule> modules, CompilationTarget target) {
        return PortabilityChecker.isPortable(modules, target);
    }

    public static boolean isPortable(HirModule module, CompilationTarget target) {
        return PortabilityChecker.isPortable(module, target);
    }

    public static String portableCoreKind(LoweringTargets.JavaCallTarget target) {
        return PortabilityChecker.portableCoreKind(target);
    }
}
