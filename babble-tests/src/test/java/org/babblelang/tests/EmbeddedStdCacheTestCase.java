package org.babblelang.tests;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.babblelang.analysis.BuiltinAxioms;
import org.babblelang.analysis.model.CompilationTarget;
import org.babblelang.compiler.BabbleCompiler;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Verifies process-wide sharing and isolation invariants of {@code EmbeddedStdCache} across
 * concurrent engines, Wasm HIR compilation, JVM compilation/interpretation, and {@code babble.path}
 * overrides.
 */
public class EmbeddedStdCacheTestCase {

    @Test
    public void sharesEmbeddedStdHirAcrossEnginesAndRespectsOptOut() throws Exception {
        String code =
                """
                def m = import("std/math")
                m.sqrt(16.0)
                """;
        BabbleScriptEngine e1 = newCompileEngine(1);
        BabbleScriptEngine e2 = newCompileEngine(1);
        List<BabbleScriptEngine.HirProgramModule> mods1 =
                e1.compileSourceToHir(code, "a.ba", CompilationTarget.WASM_JS);
        List<BabbleScriptEngine.HirProgramModule> mods2 =
                e2.compileSourceToHir(code, "b.ba", CompilationTarget.WASM_JS);

        BabbleScriptEngine.HirProgramModule stdMath1 = findByDisplay(mods1, "std/math");
        BabbleScriptEngine.HirProgramModule stdMath2 = findByDisplay(mods2, "std/math");
        Assertions.assertNotNull(stdMath1);
        Assertions.assertSame(
                stdMath1.hir(),
                stdMath2.hir(),
                "Expected cached std/math HirModule to be shared across engines");

        // Opting out via babble.std.cache=false compiles a fresh module.
        BabbleScriptEngine uncached = newCompileEngine(1);
        uncached.put(BabbleScriptEngine.STD_CACHE, Boolean.FALSE);
        List<BabbleScriptEngine.HirProgramModule> mods3 =
                uncached.compileSourceToHir(code, "c.ba", CompilationTarget.WASM_JS);
        BabbleScriptEngine.HirProgramModule stdMath3 = findByDisplay(mods3, "std/math");
        Assertions.assertNotNull(stdMath3);
        Assertions.assertNotSame(
                stdMath1.hir(),
                stdMath3.hir(),
                "Expected fresh std/math HirModule when babble.std.cache=false");
    }

    @Test
    public void babblePathStdOverrideBypassesSharedCache(@TempDir Path tempDir) throws Exception {
        Path stdDir = tempDir.resolve("std");
        Files.createDirectories(stdDir);
        Files.writeString(
                stdDir.resolve("math.ba"),
                "export def customAnswer = fn (): int -> ( 777 )\n",
                StandardCharsets.UTF_8);

        // Warm shared cache first with default embedded std/math.
        BabbleScriptEngine defaultEngine = newCompileEngine(1);
        Assertions.assertEquals(
                4.0, defaultEngine.eval("def m = import(\"std/math\"); m.sqrt(16.0)"));

        // Override std/math via babble.path on another engine: must bypass cache.
        BabbleScriptEngine overrideEngine = newCompileEngine(1);
        overrideEngine.put(BabbleScriptEngine.MODULE_PATH, List.of(tempDir));
        Assertions.assertEquals(
                777, overrideEngine.eval("def m = import(\"std/math\"); m.customAnswer()"));
    }

    @Test
    public void customBuiltinAxiomsBypassSharedCache() throws Exception {
        BabbleScriptEngine e1 = newCompileEngine(1);
        List<BabbleScriptEngine.HirProgramModule> m1 =
                e1.compileSourceToHir(
                        "def a = import(\"std/atoms\"); 1", "a.ba", CompilationTarget.WASM_JS);
        BabbleScriptEngine e2 = newCompileEngine(1);
        e2.setBuiltinAxioms(BuiltinAxioms.EMPTY);
        List<BabbleScriptEngine.HirProgramModule> m2 =
                e2.compileSourceToHir(
                        "def a = import(\"std/atoms\"); 1", "b.ba", CompilationTarget.WASM_JS);
        Assertions.assertNotSame(
                findByDisplay(m1, "std/atoms").hir(),
                findByDisplay(m2, "std/atoms").hir(),
                "Custom BuiltinAxioms must bypass shared std cache");
    }

    @Test
    public void concurrentCompileAndEvalAcrossEnginesIsThreadSafe() throws Exception {
        String code =
                """
                def col = import("std/collections")
                def m = import("std/math")
                def xs = col.arrayList of int()
                xs.add(3)
                xs.add(1)
                xs.add(2)
                def ys = list(3, 1, 2)
                col.sort(ys)
                ys.get(0) + xs.size() + int(m.sqrt(16.0))
                """;
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Callable<Integer>> tasks = new ArrayList<>();
            for (int i = 0; i < 16; i++) {
                final int idx = i;
                tasks.add(() -> {
                    BabbleScriptEngine engine = newCompileEngine(1);
                    if (idx % 2 == 0) {
                        List<BabbleScriptEngine.HirProgramModule> mods =
                                engine.compileSourceToHir(
                                        code, "t" + idx + ".ba", CompilationTarget.WASM_JS);
                        Assertions.assertNotNull(findByDisplay(mods, "std/collections"));
                        return 8;
                    }
                    Object res = engine.eval(code);
                    return ((Number) res).intValue();
                });
            }
            for (Future<Integer> f : pool.invokeAll(tasks)) {
                Assertions.assertEquals(8, f.get());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private static BabbleScriptEngine newCompileEngine(int optLevel) {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, "compile");
        engine.put(BabbleCompiler.OPT_LEVEL, optLevel);
        return engine;
    }

    private static BabbleScriptEngine.HirProgramModule findByDisplay(
            List<BabbleScriptEngine.HirProgramModule> mods, String display) {
        for (BabbleScriptEngine.HirProgramModule m : mods) {
            if (display.equals(m.id().displayName())) {
                return m;
            }
        }
        return null;
    }
}
