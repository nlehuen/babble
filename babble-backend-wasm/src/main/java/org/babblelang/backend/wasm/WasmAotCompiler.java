package org.babblelang.backend.wasm;

import java.io.IOException;
import java.io.Writer;
import java.nio.file.Path;
import java.util.List;
import javax.script.ScriptContext;
import javax.script.ScriptException;
import org.babblelang.analysis.model.CompilationTarget;
import org.babblelang.compiler.BabbleCompiler;
import org.babblelang.compiler.GpuMode;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.ClassPathModuleSource;
import org.babblelang.engine.FileModuleSource;
import org.babblelang.engine.TypeCheckException;

/**
 * WebAssembly 3.0 ahead-of-time compiler ({@code babblec -target wasm-js|wasm-bare}, {@code
 * BIP025-I1}): compiles a Babble program and its static imports to HIR, checks portability, links
 * them into a {@code .wasm} binary (plus sibling {@code .mjs} loader on {@code wasm-js}), and
 * writes the outputs.
 */
public final class WasmAotCompiler {
    private WasmAotCompiler() {}

    /**
     * Compiles {@code main} under {@code root} to {@code outWasm}.
     *
     * @return the number of linked modules compiled into the output binary
     */
    public static int compile(
            Path main,
            Path root,
            Path outWasm,
            CompilationTarget target,
            ScriptContext context,
            Integer optLevel,
            boolean wasmOpt)
            throws ScriptException, IOException {
        return compile(main, root, outWasm, target, context, optLevel, wasmOpt, null, null);
    }

    public static int compile(
            Path main,
            Path root,
            Path outWasm,
            CompilationTarget target,
            ScriptContext context,
            Integer optLevel,
            boolean wasmOpt,
            List<Path> searchPath,
            Boolean allowStdOverride)
            throws ScriptException, IOException {
        return compile(
                main,
                root,
                outWasm,
                target,
                context,
                optLevel,
                false,
                true,
                wasmOpt,
                searchPath,
                allowStdOverride);
    }

    public static int compile(
            Path main,
            Path root,
            Path outWasm,
            CompilationTarget target,
            ScriptContext context,
            Integer optLevel,
            boolean debug,
            boolean embedSourcesContent,
            boolean wasmOpt,
            List<Path> searchPath,
            Boolean allowStdOverride)
            throws ScriptException, IOException {
        return compile(
                main,
                root,
                outWasm,
                target,
                context,
                optLevel,
                debug,
                embedSourcesContent,
                wasmOpt,
                searchPath,
                allowStdOverride,
                null);
    }

    public static int compile(
            Path main,
            Path root,
            Path outWasm,
            CompilationTarget target,
            ScriptContext context,
            Integer optLevel,
            boolean debug,
            boolean embedSourcesContent,
            boolean wasmOpt,
            List<Path> searchPath,
            Boolean allowStdOverride,
            ClassLoader targetClassLoader)
            throws ScriptException, IOException {
        return compile(
                main,
                root,
                outWasm,
                target,
                context,
                optLevel,
                debug,
                embedSourcesContent,
                wasmOpt,
                GpuMode.NONE,
                searchPath,
                allowStdOverride,
                targetClassLoader);
    }

    public static int compile(
            Path main,
            Path root,
            Path outWasm,
            CompilationTarget target,
            ScriptContext context,
            Integer optLevel,
            boolean debug,
            boolean embedSourcesContent,
            boolean wasmOpt,
            GpuMode gpuMode,
            List<Path> searchPath,
            Boolean allowStdOverride,
            ClassLoader targetClassLoader)
            throws ScriptException, IOException {
        if (target == CompilationTarget.WASM_BARE && gpuMode == GpuMode.WEBGPU) {
            throw new IllegalArgumentException(
                    "-target wasm-bare does not support --gpu=webgpu (wasm-bare emits zero host"
                            + " imports)");
        }
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.setContext(context);
        engine.put(BabbleScriptEngine.MODE, "compile");
        engine.put(BabbleCompiler.DEBUG, debug);
        if (optLevel != null) {
            engine.put(BabbleCompiler.OPT_LEVEL, optLevel);
        }
        ClassPathModuleSource cpSource =
                targetClassLoader != null ? new ClassPathModuleSource(targetClassLoader, "") : null;
        if ((searchPath != null && !searchPath.isEmpty()) || cpSource != null) {
            List<Object> modulePath = new java.util.ArrayList<>();
            if (searchPath != null) {
                modulePath.addAll(searchPath);
            }
            if (cpSource != null) {
                modulePath.add(cpSource);
            }
            engine.put(BabbleScriptEngine.MODULE_PATH, modulePath);
        }
        if (allowStdOverride != null) {
            engine.put(BabbleScriptEngine.ALLOW_STD_OVERRIDE, allowStdOverride);
        }
        FileModuleSource source = FileModuleSource.rooted(root);
        List<BabbleScriptEngine.HirProgramModule> hirMods =
                engine.compileProgramToHir(
                        source, main.toAbsolutePath().normalize().toString(), target);

        org.babblelang.diagnostics.SourceLookup stdLookup =
                org.babblelang.engine.EngineDiagnostics.standardLibrarySourceLookup();
        List<WasmProgramLinker.ModuleInput> inputs = new java.util.ArrayList<>(hirMods.size());
        for (BabbleScriptEngine.HirProgramModule m : hirMods) {
            String srcText = null;
            if (debug && embedSourcesContent) {
                try {
                    var read = source.read(m.id());
                    if (read != null) {
                        srcText = read.text();
                    }
                } catch (IOException | RuntimeException ignored) {
                    // Fall back to classpath / embedded stdlib source lookup below.
                }
                if (srcText == null && cpSource != null) {
                    try {
                        var read = cpSource.read(m.id());
                        if (read != null) {
                            srcText = read.text();
                        }
                    } catch (IOException | RuntimeException ignored) {
                        // Fall back to embedded stdlib source lookup below.
                    }
                }
                if (srcText == null) {
                    srcText = stdLookup.sourceText(m.id().displayName()).orElse(null);
                }
            }
            inputs.add(
                    new WasmProgramLinker.ModuleInput(
                            m.id().key(),
                            m.id().displayName(),
                            m.hir(),
                            m.staticImportKeys(),
                            srcText));
        }
        WasmCompiler.Options defaults = WasmCompiler.Options.defaults(target);
        int resolvedOpt = BabbleCompiler.resolveOptLevel(engine);
        WasmCompiler.Options opts =
                new WasmCompiler.Options(
                                target,
                                defaults.verify(),
                                defaults.debugNames() || debug,
                                defaults.dumpWat(),
                                wasmOpt,
                                debug,
                                embedSourcesContent,
                                resolvedOpt)
                        .withGpuMode(gpuMode);
        WasmCompiler.CompileResult result =
                WasmCompiler.compile(inputs, opts, outWasm.getFileName().toString());
        if (!result.ok()) {
            String mainName = main.getFileName().toString();
            List<org.babblelang.diagnostics.Diagnostic> structured =
                    result.portabilityErrors().stream().map(d -> d.toDiagnostic(mainName)).toList();
            Writer err = context.getErrorWriter();
            for (WasmPortabilityChecker.Diagnostic d : result.portabilityErrors()) {
                err.write(d.format() + "\n");
            }
            err.flush();
            WasmPortabilityChecker.Diagnostic first = result.portabilityErrors().get(0);
            throw new TypeCheckException(first.format(), mainName, first.line(), 1, structured);
        }
        WasmCompiler.writeOutputs(result, outWasm, opts);
        return inputs.size();
    }
}
