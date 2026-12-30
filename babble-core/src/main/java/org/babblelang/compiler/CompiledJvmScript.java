package org.babblelang.compiler;

import java.util.Map;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirModule;

/**
 * JVM-compiled script contract exposed to {@code babble-core} without depending on {@code
 * org.babblelang.backend.jvm} ({@code BIP055-D2}).
 */
public interface CompiledJvmScript {
    /** The generated script class. */
    Class<?> getScriptClass();

    /** The class loader that defined the generated script class. */
    default ClassLoader getClassLoader() {
        return getScriptClass().getClassLoader();
    }

    /** Generated JVM class files keyed by internal class name (without {@code .class}). */
    Map<String, byte[]> getClasses();

    /** Static implicit and import usage recorded for AOT jar tree-shaking. */
    AotUsage aotUsage();

    /** Cold per-module debug metadata ({@code BIP062-D3}), empty in Release builds. */
    default org.babblelang.common.DebugIndex debugIndex() {
        return org.babblelang.common.DebugIndex.EMPTY;
    }

    /** Internal JVM names of Babble interfaces compiled by this script, keyed by shape id. */
    Map<String, String> interfaceJvmNames();

    /**
     * Internal JVM names of top-level Babble classes compiled by this script, keyed by shape id.
     */
    Map<String, String> classJvmNames();

    /** Direct static JVM targets of top-level exported Babble functions compiled by this script. */
    Map<String, LoweringTargets.ExportedFunctionTarget> exportedFunctions();

    /** Immutable primitive constant values exported by this script for cross-module folding. */
    Map<String, Object> exportedConstants();

    /**
     * Small self-contained pure exported HIR functions and {@code fastRecord} methods eligible for
     * cross-module inlining.
     */
    Map<String, HirFunction> crossModuleInlineExports();

    /** Pre-AD raw {@link HirModule} snapshot for cross-module automatic differentiation. */
    default HirModule rawHirForAd() {
        return null;
    }
}
