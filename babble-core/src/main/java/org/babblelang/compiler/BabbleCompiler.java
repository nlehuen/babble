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

    /**
     * Engine attribute / system property controlling debug metadata emission ({@code BIP062-D1}):
     * defaults to {@code true} for in-memory {@link BabbleScriptEngine}, and {@code false} for AOT
     * ({@code babblec} / {@code babble-maven-plugin}) unless {@code -dbg} is passed.
     */
    public static final String DEBUG = "babble.debug";

    public static boolean resolveDebug(BabbleScriptEngine engine) {
        Object attr = engine != null ? engine.get(DEBUG) : null;
        if (attr instanceof Boolean b) {
            return b;
        }
        if (attr != null) {
            return !"false".equalsIgnoreCase(attr.toString().trim());
        }
        String prop = System.getProperty(DEBUG);
        if (prop != null && !prop.isBlank()) {
            return !"false".equalsIgnoreCase(prop.trim());
        }
        return true;
    }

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
            CompilationTarget target,
            Map<String, org.babblelang.analysis.model.LoweringTargets.UnboxParamLayout>
                    externalUnboxedReturnMethods) {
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
                        target,
                        externalUnboxedReturnMethods)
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
                target,
                Map.of());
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
            CompilationTarget target,
            Map<String, org.babblelang.analysis.model.LoweringTargets.UnboxParamLayout>
                    externalUnboxedReturnMethods) {
        HirModule hir =
                HirBuilder.build(
                        internalName,
                        sourceName,
                        scopes.typedTree(),
                        knownInterfaceJvmNames,
                        knownClassJvmNames);
        int optLevel = resolveOptLevel(engine);
        boolean verify = resolveVerify(engine);
        String dumpIr = resolveDumpIr(engine);
        BuiltinAxioms activeAxioms =
                engine != null ? engine.builtinAxioms() : BuiltinAxioms.standard();
        String dumpAxioms = System.getProperty("babble.dumpAxioms");
        if (dumpAxioms != null && !dumpAxioms.isBlank()) {
            AxiomDumper.dumpTargets(
                    dumpAxioms,
                    activeAxioms,
                    new PrintWriter(System.err, true, java.nio.charset.StandardCharsets.UTF_8));
        }
        IrObserver observer = resolveIrObserver(engine, dumpIr, internalName, optLevel);
        Map<String, HirFunction> inlineMap =
                (optLevel > 0 && crossModuleInlineExports != null)
                        ? crossModuleInlineExports
                        : Map.of();
        Map<String, org.babblelang.analysis.model.LoweringTargets.UnboxParamLayout> unbRetMap =
                (optLevel > 0 && externalUnboxedReturnMethods != null)
                        ? externalUnboxedReturnMethods
                        : Map.of();
        PassContext passCtx =
                new PassContext(
                        optLevel,
                        verify,
                        dumpIr,
                        !inlineMap.isEmpty(),
                        inlineMap,
                        target,
                        unbRetMap);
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
     * Maps a logical module key (e.g. {@code lib/vec3.ba}, {@code std/io.jvm.ba}, {@code
     * for-each/class.ba}) 1-to-1 to its sanitized Java internal package name (e.g. {@code
     * babble/lib/vec3}, {@code babble/std/io_jvm}, {@code babble/for_each/class_}) ({@code
     * BIP065-D7}).
     */
    public static String modulePackage(String moduleKey) {
        String path = moduleKey.replaceFirst("^[a-z]+:", "");
        if (path.endsWith(".ba") && path.length() > 3) {
            path = path.substring(0, path.length() - 3);
        }
        StringBuilder pkg = new StringBuilder("babble");
        for (String segment : path.split("/")) {
            if (segment.isEmpty()) {
                continue;
            }
            pkg.append('/').append(sanitizePackageSegment(segment));
        }
        return pkg.toString();
    }

    /** Sanitizes a single path segment into a valid {@code javac}-importable package identifier. */
    public static String sanitizePackageSegment(String segment) {
        StringBuilder sb = new StringBuilder(segment.length() + 2);
        for (int i = 0; i < segment.length(); i++) {
            char c = segment.charAt(i);
            if ((c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '_') {
                sb.append(c);
            } else {
                sb.append('_');
            }
        }
        if (sb.isEmpty() || Character.isDigit(sb.charAt(0))) {
            sb.insert(0, '_');
        }
        String s = sb.toString();
        if (org.babblelang.runtime.jvm.BabbleStackTrace.isJavaKeywordOrLiteral(s)) {
            return s + "_";
        }
        return s;
    }

    /**
     * Returns whether {@code tree} declares a top-level user type whose simple name collides
     * (case-insensitively, for macOS/Windows filesystem safety) with {@code holderSimple}.
     */
    public static boolean holdsCollidingTopLevelType(
            org.babblelang.analysis.typed.TypedProgramTree tree, String holderSimple) {
        if (tree == null || holderSimple == null) {
            return false;
        }
        for (org.babblelang.analysis.typed.TypedTypeDecl decl : tree.types()) {
            if ((decl.isStaticTopLevel() || decl.isEnum())
                    && decl.name() != null
                    && decl.name().equalsIgnoreCase(holderSimple)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The canonical internal JVM class name of a module holder from its key ({@code BIP065-D7}):
     * {@code lib/vec3.ba} -> {@code babble/lib/vec3/Vec3Ba} (escaping to {@code Vec3Ba$} only when
     * {@code tree} declares a top-level user type named {@code Vec3Ba}).
     */
    public static String className(String moduleKey) {
        return className(moduleKey, null);
    }

    public static String className(
            String moduleKey, org.babblelang.analysis.typed.TypedProgramTree tree) {
        String pkg = modulePackage(moduleKey);
        int lastSlash = pkg.lastIndexOf('/');
        String stemSeg = lastSlash >= 0 ? pkg.substring(lastSlash + 1) : pkg;
        String holder =
                org.babblelang.runtime.jvm.BabbleStackTrace.holderSimpleNameFromPkgSegment(stemSeg);
        if (holdsCollidingTopLevelType(tree, holder)) {
            holder = holder + "$";
        }
        return pkg + "/" + holder;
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
