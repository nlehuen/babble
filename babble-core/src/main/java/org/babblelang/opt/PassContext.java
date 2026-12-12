package org.babblelang.opt;

import java.util.Map;
import org.babblelang.analysis.CompilationTarget;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.common.TestOnly;
import org.babblelang.ir.hir.HirFunction;

/**
 * Execution options and AOT cross-module context for {@link PassManager} (BIP014-I2, BIP014-D2,
 * BIP025-D11, BIP068).
 */
public record PassContext(
        int optLevel,
        boolean verify,
        String dumpIr,
        boolean aotCrossModule,
        Map<String, HirFunction> exportedInlineFunctions,
        CompilationTarget target,
        Map<String, LoweringTargets.UnboxParamLayout> externalUnboxedReturnMethods) {
    public PassContext {
        exportedInlineFunctions =
                exportedInlineFunctions != null ? Map.copyOf(exportedInlineFunctions) : Map.of();
        target = target != null ? target : CompilationTarget.JVM;
        externalUnboxedReturnMethods =
                externalUnboxedReturnMethods != null
                        ? Map.copyOf(externalUnboxedReturnMethods)
                        : Map.of();
    }

    public PassContext(
            int optLevel,
            boolean verify,
            String dumpIr,
            boolean aotCrossModule,
            Map<String, HirFunction> exportedInlineFunctions,
            CompilationTarget target) {
        this(optLevel, verify, dumpIr, aotCrossModule, exportedInlineFunctions, target, Map.of());
    }

    @TestOnly
    public PassContext(
            int optLevel,
            boolean verify,
            String dumpIr,
            boolean aotCrossModule,
            Map<String, HirFunction> exportedInlineFunctions) {
        this(
                optLevel,
                verify,
                dumpIr,
                aotCrossModule,
                exportedInlineFunctions,
                CompilationTarget.JVM,
                Map.of());
    }

    public static PassContext of(int optLevel, boolean verify, String dumpIr) {
        return new PassContext(
                optLevel, verify, dumpIr, false, Map.of(), CompilationTarget.JVM, Map.of());
    }
}
