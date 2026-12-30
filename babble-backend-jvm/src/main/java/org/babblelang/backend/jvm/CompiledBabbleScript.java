package org.babblelang.backend.jvm;

import java.lang.invoke.MethodHandle;
import java.util.List;
import java.util.Map;
import javax.script.ScriptException;
import org.babblelang.common.BabbleFrame;
import org.babblelang.common.DebugIndex;
import org.babblelang.common.SourceSpan;
import org.babblelang.common.TestOnly;
import org.babblelang.compiler.AotUsage;
import org.babblelang.compiler.CompiledJvmScript;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.engine.BabbleScript;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.DiagnosticScriptException;
import org.babblelang.engine.EngineDiagnostics;
import org.babblelang.runtime.jvm.ArraySupport;
import org.babblelang.runtime.jvm.BabbleStackTrace;
import org.babblelang.runtime.jvm.ScriptRuntime;

/**
 * A script compiled to a JVM class. The class holds no state of its own, so it serves every eval:
 * each one gets fresh namespaces and its own ScriptRuntime.
 */
public final class CompiledBabbleScript extends BabbleScript implements CompiledJvmScript {
    private final Class<?> scriptClass;
    private final Map<String, byte[]> classes;
    private final MethodHandle run;
    private final String sourceName;
    private final int firstLine;
    private final String[] exports;
    private final Map<String, String> interfaceJvmNames;
    private final Map<String, String> classJvmNames;
    private final Map<String, org.babblelang.analysis.model.LoweringTargets.ExportedFunctionTarget>
            exportedFunctions;
    private final Map<String, Object> exportedConstants;
    private final Map<String, org.babblelang.ir.hir.HirFunction> crossModuleInlineExports;
    private final org.babblelang.ir.hir.HirModule rawHirForAd;
    private final AotUsage aotUsage;
    private final DebugIndex debugIndex;

    CompiledBabbleScript(
            BabbleScriptEngine engine,
            Class<?> scriptClass,
            Map<String, byte[]> classes,
            MethodHandle run,
            String sourceName,
            int firstLine,
            String[] exports,
            Map<String, String> interfaceJvmNames,
            Map<String, String> classJvmNames,
            Map<String, org.babblelang.analysis.model.LoweringTargets.ExportedFunctionTarget>
                    exportedFunctions,
            Map<String, Object> exportedConstants,
            Map<String, org.babblelang.ir.hir.HirFunction> crossModuleInlineExports,
            org.babblelang.ir.hir.HirModule rawHirForAd,
            AotUsage aotUsage,
            DebugIndex debugIndex) {
        super(engine);
        this.exports = exports;
        this.scriptClass = scriptClass;
        this.classes = classes;
        this.run = run;
        this.sourceName = sourceName;
        this.firstLine = firstLine;
        this.interfaceJvmNames =
                interfaceJvmNames != null ? Map.copyOf(interfaceJvmNames) : Map.of();
        this.classJvmNames = classJvmNames != null ? Map.copyOf(classJvmNames) : Map.of();
        this.exportedFunctions =
                exportedFunctions != null ? Map.copyOf(exportedFunctions) : Map.of();
        this.exportedConstants =
                exportedConstants != null ? Map.copyOf(exportedConstants) : Map.of();
        this.crossModuleInlineExports =
                crossModuleInlineExports != null ? Map.copyOf(crossModuleInlineExports) : Map.of();
        this.rawHirForAd = rawHirForAd;
        this.aotUsage = aotUsage != null ? aotUsage : AotUsage.EMPTY;
        this.debugIndex = debugIndex != null ? debugIndex : DebugIndex.EMPTY;
    }

    @Override
    public DebugIndex debugIndex() {
        return debugIndex;
    }

    /** Static implicit and import usage recorded from the compiled HIR for AOT jar trimming. */
    @Override
    public AotUsage aotUsage() {
        return aotUsage;
    }

    /** The generated class, for tests and debugging. */
    @Override
    public Class<?> getScriptClass() {
        return scriptClass;
    }

    /** The class file of the script class, for tests and debugging. */
    @TestOnly
    public byte[] getClassBytes() {
        return classes.values().iterator().next().clone();
    }

    /**
     * The class files of the script class, then of the classes generated for class and object
     * expressions, by internal name.
     */
    @Override
    public Map<String, byte[]> getClasses() {
        return java.util.Collections.unmodifiableMap(classes);
    }

    /**
     * Internal JVM names of Babble interfaces compiled by this script, keyed by {@code
     * ClassShape.id()}.
     */
    @Override
    public Map<String, String> interfaceJvmNames() {
        return interfaceJvmNames;
    }

    /**
     * Internal JVM names of static top-level Babble classes compiled by this script, keyed by
     * {@code ClassShape.id()}.
     */
    @Override
    public Map<String, String> classJvmNames() {
        return classJvmNames;
    }

    /** Direct static JVM targets of top-level exported Babble functions compiled by this script. */
    @Override
    public Map<String, org.babblelang.analysis.model.LoweringTargets.ExportedFunctionTarget>
            exportedFunctions() {
        return exportedFunctions;
    }

    /** Immutable primitive constant values exported by this script for cross-module folding. */
    @Override
    public Map<String, Object> exportedConstants() {
        return exportedConstants;
    }

    /**
     * Small self-contained pure exported HIR functions and {@code fastRecord} methods eligible for
     * cross-module inlining.
     */
    @Override
    public Map<String, org.babblelang.ir.hir.HirFunction> crossModuleInlineExports() {
        return crossModuleInlineExports;
    }

    @Override
    public org.babblelang.ir.hir.HirModule rawHirForAd() {
        return rawHirForAd;
    }

    @Override
    public String[] exports() {
        return exports.clone();
    }

    @Override
    public Object eval(ScriptRuntime runtime) throws ScriptException {
        try {
            return ScriptRuntime.with(
                    runtime,
                    () -> {
                        try {
                            return (Object) run.invokeExact(runtime, runtime.root());
                        } catch (Error e) {
                            throw e;
                        } catch (Throwable t) {
                            throw toDiagnosticException(t);
                        }
                    });
        } finally {
            BabbleScriptEngine.flush(runtime.writer());
        }
    }

    private DiagnosticScriptException toDiagnosticException(Throwable t) {
        SourceSpan span =
                BabbleStackTrace.extractInnermostSpan(
                        t,
                        sourceName,
                        firstLine,
                        this::sourceNameForClass,
                        this::debugIndexForClass);
        List<BabbleFrame> frames =
                BabbleStackTrace.extractFrames(
                        t, this::sourceNameForClass, this::debugIndexForClass);
        String errFile =
                span.sourceName() != null && !span.sourceName().isEmpty()
                        ? span.sourceName()
                        : sourceName;
        int errLine = span.hasLocation() ? span.line() : lineOf(t);
        Diagnostic diag = EngineDiagnostics.runtimeDiagnostic(t, span);
        return new DiagnosticScriptException(
                ArraySupport.formatThrowable(t), errFile, errLine, List.of(diag), frames);
    }

    private boolean isOwnClass(String className) {
        String ownName = scriptClass.getName();
        if (className.equals(ownName) || className.startsWith(ownName + "$")) {
            return true;
        }
        if ((ownName.startsWith("babble.")
                        || ownName.startsWith("org.babblelang.generated.script_"))
                && !ownName.contains("$ba")) {
            int ownDot = ownName.lastIndexOf('.');
            int clsDot = className.lastIndexOf('.');
            if (ownDot > 0 && ownDot == clsDot) {
                return className.regionMatches(0, ownName, 0, ownDot);
            }
        }
        return false;
    }

    private String sourceNameForClass(String className) {
        return isOwnClass(className) ? sourceName : null;
    }

    private DebugIndex debugIndexForClass(String className) {
        if (isOwnClass(className)) {
            return debugIndex;
        }
        return DebugIndex.loadForClassName(className, scriptClass.getClassLoader());
    }

    /**
     * The Babble line of the innermost frame of the script's classes that has one: the module
     * holder class, or any user/local type compiled into the module's package. Runtime helpers and
     * frames without a line are skipped.
     */
    private int lineOf(Throwable t) {
        for (StackTraceElement element : t.getStackTrace()) {
            if (isOwnClass(element.getClassName()) && element.getLineNumber() >= 0) {
                return element.getLineNumber();
            }
        }
        return firstLine;
    }
}
