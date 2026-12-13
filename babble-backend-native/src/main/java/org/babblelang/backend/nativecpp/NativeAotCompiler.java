package org.babblelang.backend.nativecpp;

import java.io.IOException;
import java.io.Writer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.script.ScriptContext;
import javax.script.ScriptException;
import org.babblelang.analysis.CompilationTarget;
import org.babblelang.compiler.AotRequest;
import org.babblelang.compiler.BabbleCompiler;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.diagnostics.SourceLookup;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.EngineDiagnostics;
import org.babblelang.engine.FileModuleSource;
import org.babblelang.engine.ModuleSource;
import org.babblelang.engine.TypeCheckException;
import org.babblelang.ir.CliIrDumper;
import org.babblelang.ir.IrObserver;
import org.babblelang.ir.IrSnapshot;
import org.babblelang.ir.IrTier;
import org.babblelang.ir.PortabilityChecker;

/**
 * Native C++17 / Cosmopolitan APE ahead-of-time compiler ({@code babblec -target native}, {@code
 * BIP050-I1}).
 */
public final class NativeAotCompiler {
    private NativeAotCompiler() {}

    /** Executes an {@link AotRequest} targeting {@link CompilationTarget#NATIVE}. */
    public static int compile(AotRequest request) throws ScriptException, IOException {
        NativeCompileOptions options = NativeCompileOptions.fromRequest(request);
        BabbleScriptEngine engine = configureEngine(request);
        Path main = request.mainScript().toAbsolutePath().normalize();
        Path root =
                request.sourceRoot() != null
                        ? request.sourceRoot().toAbsolutePath().normalize()
                        : main.getParent();
        FileModuleSource source = FileModuleSource.rooted(root);
        List<BabbleScriptEngine.HirProgramModule> hirMods =
                engine.compileProgramToHir(source, main.toString(), CompilationTarget.NATIVE);
        List<CppProgramLinker.ModuleInput> inputs = toLinkerInputs(hirMods, source, options);

        CppProgramLinker.LinkResult linked = CppProgramLinker.link(inputs, options);
        if (!linked.ok()) {
            reportPortabilityErrors(
                    linked.errors(), main.getFileName().toString(), request.context());
        }

        notifyDumpIrObserver(linked.model(), main.getFileName().toString(), options.optLevel());

        if (request.mode() == AotRequest.Mode.CPP_SOURCE) {
            CosmoToolchain.writeCppBundle(
                    linked.model().fullTranslationUnit(), request.outputPath(), options);
        } else {
            CosmoToolchain.compileToExecutable(
                    linked.model().fullTranslationUnit(), request.outputPath(), options);
        }
        return inputs.size();
    }

    /**
     * Compiles in-memory {@code sourceCode} (plus optional virtual {@code modules}) to a linked
     * {@link CppProgramLinker.LinkResult} for unit and {@code .batest.md} testing.
     */
    public static CppProgramLinker.LinkResult compileInMemory(
            String sourceCode,
            String sourceName,
            Map<String, String> virtualModules,
            ScriptContext context,
            NativeCompileOptions options)
            throws ScriptException {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        if (context != null) {
            engine.setContext(context);
        }
        engine.put(BabbleScriptEngine.MODE, "compile");
        engine.put(BabbleCompiler.DEBUG, options.debug());
        engine.put(BabbleCompiler.OPT_LEVEL, options.optLevel());
        if (virtualModules != null && !virtualModules.isEmpty()) {
            org.babblelang.engine.MapModuleSource mapSrc =
                    new org.babblelang.engine.MapModuleSource();
            for (Map.Entry<String, String> e : virtualModules.entrySet()) {
                mapSrc.put(e.getKey(), e.getValue());
            }
            mapSrc.put(sourceName, sourceCode);
            List<BabbleScriptEngine.HirProgramModule> hirMods =
                    engine.compileProgramToHir(mapSrc, sourceName, CompilationTarget.NATIVE);
            return CppProgramLinker.link(toLinkerInputs(hirMods, mapSrc, options), options);
        }
        List<BabbleScriptEngine.HirProgramModule> hirMods =
                engine.compileSourceToHir(sourceCode, sourceName, CompilationTarget.NATIVE);
        List<CppProgramLinker.ModuleInput> inputs = new ArrayList<>(hirMods.size());
        for (BabbleScriptEngine.HirProgramModule m : hirMods) {
            inputs.add(
                    new CppProgramLinker.ModuleInput(
                            m.id().key(),
                            m.id().displayName(),
                            m.hir(),
                            m.staticImportKeys(),
                            m.id().displayName().equals(sourceName) ? sourceCode : null));
        }
        CppProgramLinker.LinkResult linked = CppProgramLinker.link(inputs, options);
        if (linked.ok()) {
            notifyDumpIrObserver(linked.model(), sourceName, options.optLevel());
        }
        return linked;
    }

    private static BabbleScriptEngine configureEngine(AotRequest request) {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        if (request.context() != null) {
            engine.setContext(request.context());
        }
        engine.put(BabbleScriptEngine.MODE, "compile");
        engine.put(BabbleCompiler.DEBUG, request.debug());
        if (request.optLevel() != null) {
            engine.put(BabbleCompiler.OPT_LEVEL, request.optLevel());
        }
        if (request.verify() != null) {
            engine.put(BabbleCompiler.VERIFY, request.verify());
        }
        if (!request.searchPaths().isEmpty()) {
            engine.put(BabbleScriptEngine.MODULE_PATH, request.searchPaths());
        }
        if (request.allowStdOverride() != null) {
            engine.put(BabbleScriptEngine.ALLOW_STD_OVERRIDE, request.allowStdOverride());
        }
        return engine;
    }

    private static List<CppProgramLinker.ModuleInput> toLinkerInputs(
            List<BabbleScriptEngine.HirProgramModule> hirMods,
            ModuleSource source,
            NativeCompileOptions options) {
        SourceLookup stdLookup = EngineDiagnostics.standardLibrarySourceLookup();
        List<CppProgramLinker.ModuleInput> inputs = new ArrayList<>(hirMods.size());
        for (BabbleScriptEngine.HirProgramModule m : hirMods) {
            String srcText = null;
            if (options.debug() && options.embedSourcesContent()) {
                try {
                    var read = source.read(m.id());
                    if (read != null) {
                        srcText = read.text();
                    }
                } catch (IOException | RuntimeException ignored) {
                    // Fall back to embedded stdlib lookup
                }
                if (srcText == null) {
                    srcText = stdLookup.sourceText(m.id().displayName()).orElse(null);
                }
            }
            inputs.add(
                    new CppProgramLinker.ModuleInput(
                            m.id().key(),
                            m.id().displayName(),
                            m.hir(),
                            m.staticImportKeys(),
                            srcText));
        }
        return inputs;
    }

    private static void notifyDumpIrObserver(
            CppModuleModel model, String internalName, int optLevel) {
        String dumpSpec = System.getProperty("babble.dumpIr");
        if (dumpSpec == null || dumpSpec.isBlank()) {
            return;
        }
        IrObserver observer = CliIrDumper.forSpec(dumpSpec, internalName, optLevel);
        if (observer != null && observer.wants(IrTier.CPP, optLevel, IrSnapshot.STAGE_FINAL)) {
            observer.onSnapshot(
                    new IrSnapshot(
                            IrTier.CPP,
                            null,
                            internalName,
                            optLevel,
                            IrSnapshot.STAGE_FINAL,
                            model));
        }
    }

    private static void reportPortabilityErrors(
            List<PortabilityChecker.Diagnostic> errors, String mainName, ScriptContext context)
            throws IOException, TypeCheckException {
        List<Diagnostic> structured = errors.stream().map(d -> d.toDiagnostic(mainName)).toList();
        if (context != null && context.getErrorWriter() != null) {
            Writer err = context.getErrorWriter();
            for (PortabilityChecker.Diagnostic d : errors) {
                err.write(d.format() + "\n");
            }
            err.flush();
        }
        PortabilityChecker.Diagnostic first = errors.get(0);
        throw new TypeCheckException(first.format(), mainName, first.line(), 1, structured);
    }
}
