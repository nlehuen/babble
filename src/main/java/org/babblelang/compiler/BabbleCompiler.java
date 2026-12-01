package org.babblelang.compiler;

import java.io.PrintWriter;
import java.util.Map;
import org.babblelang.analysis.AxiomDumper;
import org.babblelang.analysis.BuiltinAxioms;
import org.babblelang.analysis.CompilationTarget;
import org.babblelang.analysis.ScopeAnalysis;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.ir.CliIrDumper;
import org.babblelang.ir.IrObserver;
import org.babblelang.ir.hir.HirBuilder;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.opt.PassContext;
import org.babblelang.opt.PassManager;
import org.babblelang.parser.BabbleParser;

/**
 * Target-neutral compiler driver: resolves shared compilation switches ({@code babble.opt}, {@code
 * babble.verify}, {@code babble.dumpIr}, {@code babble.irObserver}) and lowers an analysed Babble
 * parse tree into an optimized target-neutral {@link HirModule}.
 *
 * <p>Backend-specific code generation lives in {@code org.babblelang.backend.jvm} ({@code
 * JvmCompiler}, {@code JvmAotCompiler}) and {@code org.babblelang.backend.wasm} ({@code
 * WasmCompiler}, {@code WasmAotCompiler}).
 */
public final class BabbleCompiler {
    public static final String VERIFY = "babble.verify";
    public static final String OPT_LEVEL = "babble.opt";
    public static final String DUMP_IR = "babble.dumpIr";

    /**
     * Per-engine {@link IrObserver} binding key for parallel-safe IR capture ({@code BIP029-I1}).
     */
    public static final String IR_OBSERVER = "babble.irObserver";

    /** Default optimization level in compile mode ({@code BIP014-D1}). */
    public static final int DEFAULT_OPT_LEVEL = 1;

    private BabbleCompiler() {}

    /** Result of building and optimizing a module's {@link HirModule}. */
    public record HirPipelineResult(
            HirModule hir, PassContext passCtx, IrObserver observer, BuiltinAxioms activeAxioms) {}

    /** Resolves the active optimization level ({@code 0}, {@code 1}, or {@code 2}). */
    public static int resolveOptLevel(BabbleScriptEngine engine) {
        Object value = engine != null ? engine.get(OPT_LEVEL) : null;
        if (value == null) {
            value = System.getProperty(OPT_LEVEL);
        }
        if (value == null) {
            return DEFAULT_OPT_LEVEL;
        }
        int parsed;
        if (value instanceof Number n) {
            parsed = n.intValue();
        } else {
            String text = value.toString().trim();
            if (text.isEmpty()) {
                return DEFAULT_OPT_LEVEL;
            }
            if (text.startsWith("-O") || text.startsWith("O")) {
                text = text.substring(text.indexOf('O') + 1);
            }
            try {
                parsed = Integer.parseInt(text);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Invalid optimization level: " + value);
            }
        }
        if (parsed < 0 || parsed > 2) {
            throw new IllegalArgumentException("Invalid optimization level: " + value);
        }
        return parsed;
    }

    /**
     * Resolves whether IR and backend verification ({@code HirVerifier} + backend verifier) is
     * enabled ({@code BIP041-D7}). Checks the per-engine {@link #VERIFY} binding before falling
     * back to the {@code babble.verify} system property.
     */
    public static boolean resolveVerify(BabbleScriptEngine engine) {
        Object value = engine != null ? engine.get(VERIFY) : null;
        if (value instanceof Boolean b) {
            return b;
        }
        if (value != null) {
            String text = value.toString().trim();
            if (!text.isEmpty()) {
                return Boolean.parseBoolean(text);
            }
        }
        return Boolean.getBoolean(VERIFY);
    }

    /** Resolves the IR dump target ({@code "hir"}, {@code "all"}, {@code "true"}, or null). */
    public static String resolveDumpIr(BabbleScriptEngine engine) {
        Object value = engine != null ? engine.get(DUMP_IR) : null;
        if (value == null) {
            value = System.getProperty(DUMP_IR);
        }
        if (value == null) {
            return null;
        }
        String text = value.toString().trim();
        return text.isEmpty() || "false".equalsIgnoreCase(text) ? null : text;
    }

    /** Lowers {@code file} to HIR and runs {@link PassManager} for {@code target}. */
    public static HirModule buildAndOptimizeHir(
            BabbleScriptEngine engine,
            BabbleParser.FileContext file,
            ScopeAnalysis scopes,
            String sourceName,
            String internalName,
            String moduleKey,
            Map<String, String> knownInterfaceJvmNames,
            Map<String, String> knownClassJvmNames,
            Map<String, HirFunction> crossModuleInlineExports,
            CompilationTarget target) {
        return buildAndOptimizeHirWithContext(
                        engine,
                        file,
                        scopes,
                        sourceName,
                        internalName,
                        moduleKey,
                        knownInterfaceJvmNames,
                        knownClassJvmNames,
                        crossModuleInlineExports,
                        target)
                .hir();
    }

    /**
     * Lowers {@code file} to HIR and runs {@link PassManager} for {@code target}, returning the
     * optimized {@link HirModule} together with its resolved {@link PassContext}.
     */
    public static HirPipelineResult buildAndOptimizeHirWithContext(
            BabbleScriptEngine engine,
            BabbleParser.FileContext file,
            ScopeAnalysis scopes,
            String sourceName,
            String internalName,
            String moduleKey,
            Map<String, String> knownInterfaceJvmNames,
            Map<String, String> knownClassJvmNames,
            Map<String, HirFunction> crossModuleInlineExports,
            CompilationTarget target) {
        HirModule hir =
                HirBuilder.build(
                        internalName,
                        sourceName,
                        file,
                        scopes,
                        knownInterfaceJvmNames,
                        knownClassJvmNames);
        int optLevel = resolveOptLevel(engine);
        boolean verify = resolveVerify(engine);
        String dumpIr = resolveDumpIr(engine);
        BuiltinAxioms activeAxioms =
                engine != null ? engine.builtinAxioms() : BuiltinAxioms.standard();
        String dumpAxioms = System.getProperty("babble.dumpAxioms");
        if (dumpAxioms != null && !dumpAxioms.isBlank()) {
            AxiomDumper.dumpTargets(dumpAxioms, activeAxioms, new PrintWriter(System.err, true));
        }
        IrObserver observer = resolveIrObserver(engine, dumpIr, internalName, optLevel);
        Map<String, HirFunction> inlineMap =
                (optLevel > 0 && crossModuleInlineExports != null)
                        ? crossModuleInlineExports
                        : Map.of();
        PassContext passCtx =
                new PassContext(optLevel, verify, dumpIr, !inlineMap.isEmpty(), inlineMap, target);
        HirModule unoptimized = hir;
        hir =
                BuiltinAxioms.withCurrent(
                        activeAxioms,
                        () ->
                                PassManager.defaultFor(optLevel)
                                        .optimize(unoptimized, passCtx, observer, moduleKey));
        return new HirPipelineResult(hir, passCtx, observer, activeAxioms);
    }

    /**
     * The canonical internal name of a module from its key: the same every time the module is
     * compiled (docs/design/bip006_module-sources-and-aot.md §5.2). {@code lib/vec3.ba} is {@code
     * babble/lib/vec3$ba}; a scheme ({@code file:}, {@code classpath:}) is dropped, each "."
     * becomes "$", and a character a class name can't hold, "_".
     */
    public static String className(String moduleKey) {
        String path = moduleKey.replaceFirst("^[a-z]+:", "");
        StringBuilder name = new StringBuilder("babble");
        for (String segment : path.split("/")) {
            if (segment.isEmpty()) {
                continue;
            }
            name.append('/');
            for (int i = 0; i < segment.length(); i++) {
                char c = segment.charAt(i);
                if (c == '.') {
                    name.append('$');
                } else if (Character.isLetterOrDigit(c) || c == '_' || c == '-' || c == '$') {
                    name.append(c);
                } else {
                    name.append('_');
                }
            }
        }
        return name.toString();
    }

    private static IrObserver resolveIrObserver(
            BabbleScriptEngine engine, String dumpIr, String internalName, int optLevel) {
        IrObserver engineObserver = null;
        if (engine != null && engine.get(IR_OBSERVER) instanceof IrObserver obs) {
            engineObserver = obs;
        }
        IrObserver cliObserver = CliIrDumper.forSpec(dumpIr, internalName, optLevel);
        return IrObserver.combine(engineObserver, cliObserver);
    }
}
