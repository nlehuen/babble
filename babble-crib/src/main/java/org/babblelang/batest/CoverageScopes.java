package org.babblelang.batest;

import java.util.List;
import java.util.Set;

/**
 * The {@code -Pbatest} coverage scopes: which scope a class belongs to, and which execution modes a
 * scope's coverage is measured from ({@code BIP041-D14}).
 *
 * <p>Shared by {@code BatestCoverageReporter}, which enforces the coverage gate, and by {@code
 * -crib}'s coverage probes, which predict whether the gate would credit a reached location, so the
 * two can't drift apart.
 */
public final class CoverageScopes {

    /** A coverage scope of the {@code -Pbatest} gate. */
    public enum Scope {
        INTERPRETER("Interpreter (impl.*)", List.of("interpret")),
        COMPILER("Compiler (-O0..-O2)", List.of("O0", "O1", "O2")),
        OPTIMIZER("Optimizer (-O1)", List.of("O1")),
        OPTIMIZER_O2("Optimizer (-O2)", List.of("O2")),
        FRONT_END("Shared Front-End (analysis)", List.of("O1")),
        SHARED_RUNTIME("Shared Runtime (combined)", List.of("interpret", "O0", "O1", "O2")),
        STDLIB("Stdlib (std/**/*.ba)", List.of("O1")),
        EXCLUDED("Excluded", List.of());

        private final String label;
        private final List<String> creditingModes;

        Scope(String label, List<String> creditingModes) {
            this.label = label;
            this.creditingModes = creditingModes;
        }

        /** The scope's name in reports. */
        public String label() {
            return label;
        }

        /**
         * The labels of the execution modes whose JaCoCo run this scope's coverage is measured
         * from. WebAssembly modes run without JaCoCo and never credit a scope.
         */
        public List<String> creditingModes() {
            return creditingModes;
        }

        /** Whether a location of this scope reached in {@code modeLabel} counts for the gate. */
        public boolean credits(String modeLabel) {
            return creditingModes.contains(modeLabel);
        }
    }

    private static final Set<String> EXCLUDED_CLASSES =
            Set.of(
                    "org.babblelang.Main",
                    "org.babblelang.Repl",
                    "org.babblelang.Babblefmt",
                    "org.babblelang.analysis.AxiomChecker",
                    "org.babblelang.analysis.interop.AxiomDumper",
                    "org.babblelang.analysis.interop.BytecodeEffectAnalyzer",
                    "org.babblelang.compiler.Babblec",
                    "org.babblelang.backend.jvm.JvmAotCompiler",
                    "org.babblelang.backend.jvm.FileModuleCompiler",
                    "org.babblelang.backend.jvm.RuntimeShaker",
                    "org.babblelang.backend.jvm.Debugging",
                    "org.babblelang.ir.CliIrDumper",
                    "org.babblelang.ir.IrCanonicalSupport",
                    "org.babblelang.ir.IrObserver",
                    "org.babblelang.ir.IrSnapshot",
                    "org.babblelang.ir.IrTarget",
                    "org.babblelang.ir.IrTier",
                    "org.babblelang.ir.PortabilityChecker",
                    "org.babblelang.ir.hir.HirFormatEngine",
                    "org.babblelang.ir.hir.HirPrinter",
                    "org.babblelang.ir.hir.HirCanonicalPrinter",
                    "org.babblelang.runtime.jvm.Launcher",
                    "org.babblelang.runtime.jvm.ModuleImportFunction",
                    "org.babblelang.runtime.jvm.ProgramIndex",
                    "org.babblelang.common.DebugIndex",
                    "org.babblelang.engine.EngineDiagnostics",
                    "org.babblelang.engine.FileModuleSource",
                    "org.babblelang.engine.ClassPathModuleSource");

    private static final Set<String> COMPILER_RUNTIME_CLASSES =
            Set.of(
                    "org.babblelang.runtime.jvm.Bootstrap",
                    "org.babblelang.runtime.jvm.CompiledFunction",
                    "org.babblelang.runtime.jvm.CompiledMethod",
                    "org.babblelang.runtime.jvm.Frames",
                    "org.babblelang.runtime.jvm.SiteConstants",
                    "org.babblelang.runtime.jvm.Cell",
                    "org.babblelang.runtime.jvm.ByteCell",
                    "org.babblelang.runtime.jvm.ShortCell",
                    "org.babblelang.runtime.jvm.IntCell",
                    "org.babblelang.runtime.jvm.LongCell",
                    "org.babblelang.runtime.jvm.FloatCell",
                    "org.babblelang.runtime.jvm.DoubleCell",
                    "org.babblelang.runtime.jvm.BoolCell",
                    "org.babblelang.runtime.jvm.CharCell");

    private static final Set<String> O2_OPTIMIZER_CLASSES =
            Set.of(
                    "org.babblelang.analysis.model.IntBounds",
                    "org.babblelang.analysis.model.IntBoundsArithmetic",
                    "org.babblelang.opt.hir.HirSccpPass",
                    "org.babblelang.opt.hir.SccpLattice",
                    "org.babblelang.opt.hir.SccpFlowState",
                    "org.babblelang.opt.hir.SccpConditionRefiner",
                    "org.babblelang.opt.hir.SccpPatternRefiner",
                    "org.babblelang.opt.hir.HirBoundsTransfer",
                    "org.babblelang.opt.hir.HirBoundsTransferStrings",
                    "org.babblelang.opt.hir.HirRangeBounds",
                    "org.babblelang.opt.hir.HirAeGraphPass",
                    "org.babblelang.opt.hir.AeGraphState",
                    "org.babblelang.opt.hir.AeGraphBuilder",
                    "org.babblelang.opt.hir.AeGraphMemoryAndCalls",
                    "org.babblelang.opt.hir.AeGraphControlFlow",
                    "org.babblelang.opt.hir.AeGraphExtractor",
                    "org.babblelang.ir.egraph.AeGraph",
                    "org.babblelang.ir.egraph.ScopedHashMap",
                    "org.babblelang.ir.egraph.ConversionRules",
                    "org.babblelang.ir.egraph.PipelineRules",
                    "org.babblelang.ir.egraph.TensorRules",
                    "org.babblelang.ir.egraph.TensorInfo",
                    "org.babblelang.ir.egraph.TensorSymbolicShape",
                    "org.babblelang.ir.egraph.TensorRuleSupport",
                    "org.babblelang.ir.egraph.TensorCostModel",
                    "org.babblelang.ir.egraph.TensorViewRules",
                    "org.babblelang.ir.egraph.TensorAlgebraRules",
                    "org.babblelang.ir.egraph.TensorLinearRules",
                    "org.babblelang.ir.egraph.TensorIntegralRules",
                    "org.babblelang.ir.egraph.TensorFusionRules",
                    "org.babblelang.ir.egraph.EGraphDagExtractor",
                    "org.babblelang.opt.hir.PipelineRewritePass",
                    "org.babblelang.opt.hir.HirPipelineLifter",
                    "org.babblelang.opt.hir.HirPipelineAnalysis",
                    "org.babblelang.opt.hir.HirPipelineLowerer",
                    "org.babblelang.opt.hir.TensorO2Optimizer",
                    "org.babblelang.opt.hir.HirTensorFlashAttention",
                    "org.babblelang.opt.hir.HirDimBindingTable",
                    "org.babblelang.opt.hir.HirTensorLifter",
                    "org.babblelang.opt.hir.HirTensorInfoInference",
                    "org.babblelang.opt.hir.HirTensorLowerer",
                    "org.babblelang.opt.hir.HirStdFuncRewriter",
                    "org.babblelang.opt.hir.HirArrayIdiomPass",
                    "org.babblelang.opt.hir.HirConstClonePass",
                    "org.babblelang.opt.hir.HirLinearEscapePass",
                    "org.babblelang.opt.hir.HirLittleEndianFusion",
                    "org.babblelang.backend.jvm.BulkArrayOpEmitter",
                    "org.babblelang.backend.jvm.JvmTensorO2Emitter");

    private CoverageScopes() {}

    /**
     * The scope of a class, given its dotted binary name ({@code
     * org.babblelang.opt.HirEffectAnalysis}, nested classes with {@code $}). JaCoCo reports per
     * source file, so a nested class belongs to its top-level class's scope.
     */
    public static Scope scopeOf(String qualifiedClass) {
        int dollar = qualifiedClass.indexOf('$');
        String topClass = dollar >= 0 ? qualifiedClass.substring(0, dollar) : qualifiedClass;
        if (qualifiedClass.startsWith("babble.std.")) {
            return Scope.STDLIB;
        }
        if (qualifiedClass.startsWith("org.babblelang.format.")
                || qualifiedClass.startsWith("org.babblelang.diagnostics.")
                || qualifiedClass.startsWith("org.babblelang.batest.")
                || qualifiedClass.startsWith("org.babblelang.crib.")
                || qualifiedClass.startsWith("org.babblelang.devserver.")
                || qualifiedClass.startsWith("org.babblelang.backend.wasm.")
                || qualifiedClass.startsWith("org.babblelang.runtime.wasm.")
                || EXCLUDED_CLASSES.contains(topClass)) {
            return Scope.EXCLUDED;
        }
        if (qualifiedClass.startsWith("org.babblelang.engine.impl.")) {
            return Scope.INTERPRETER;
        }
        if (O2_OPTIMIZER_CLASSES.contains(topClass)) {
            return Scope.OPTIMIZER_O2;
        }
        if (qualifiedClass.startsWith("org.babblelang.opt.hir.ad.")) {
            return Scope.COMPILER;
        }
        if (qualifiedClass.startsWith("org.babblelang.opt.")
                || qualifiedClass.startsWith("org.babblelang.ir.egraph.")
                || "org.babblelang.ir.hir.IrEffect".equals(topClass)
                || "org.babblelang.ir.hir.HirTensorSymMeta".equals(topClass)
                || "org.babblelang.backend.jvm.HirSlotAllocator".equals(topClass)
                || "org.babblelang.backend.jvm.JvmTensorOptEmitter".equals(topClass)
                || "org.babblelang.backend.jvm.JvmFusedTensorKernelGen".equals(topClass)) {
            return Scope.OPTIMIZER;
        }
        if (qualifiedClass.startsWith("org.babblelang.runtime.jvm.")) {
            return COMPILER_RUNTIME_CLASSES.contains(topClass)
                    ? Scope.COMPILER
                    : Scope.SHARED_RUNTIME;
        }
        if (qualifiedClass.startsWith("org.babblelang.compiler.")
                || qualifiedClass.startsWith("org.babblelang.backend.jvm.")
                || qualifiedClass.startsWith("org.babblelang.ir.")) {
            return Scope.COMPILER;
        }
        if (qualifiedClass.startsWith("org.babblelang.parser.")
                || qualifiedClass.startsWith("org.babblelang.ast.")
                || qualifiedClass.startsWith("org.babblelang.analysis.")
                || qualifiedClass.startsWith("org.babblelang.effects.")
                || qualifiedClass.startsWith("org.babblelang.engine.")) {
            return Scope.FRONT_END;
        }
        if (qualifiedClass.startsWith("org.babblelang.common.")) {
            return Scope.SHARED_RUNTIME;
        }
        return Scope.EXCLUDED;
    }
}
