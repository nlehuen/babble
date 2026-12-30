package org.babblelang.tests;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import javax.script.ScriptContext;
import javax.script.ScriptEngine;
import org.babblelang.analysis.model.CompilationTarget;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.FileModuleSource;
import org.babblelang.engine.ModuleSource;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Compiles every script of {@code examples/} without running it: the ray tracers take too long to
 * run in the suite, but a language change that breaks them should still fail it. In the compiled
 * run, each script is compiled as a program, with every module it imports statically (and {@code
 * babble.verify} checks the generated classes); in the interpreted run, it is parsed, analysed and
 * type-checked, its static imports with it. Sharing one {@link BabbleScriptEngine} and {@link
 * ModuleSource} per example project root avoids recompiling shared transitive module graphs dozens
 * of times while still verifying every {@code .ba} file in {@code examples/}.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public class ExamplesTestCase {
    private final Map<Path, SharedRoot> roots = new ConcurrentHashMap<>();

    private static final class SharedRoot {
        final BabbleScriptEngine engine;
        final ModuleSource source;

        SharedRoot(Path root) throws IOException {
            this.engine = sharedEngine(root);
            this.source = (ModuleSource) engine.get(BabbleScriptEngine.MODULE_SOURCE);
        }

        synchronized void verifyCompiles(Path file) throws Exception {
            StringWriter errors = new StringWriter();
            engine.getContext().setErrorWriter(errors);
            if (engine.getMode() == BabbleScriptEngine.Mode.COMPILE) {
                List<BabbleScriptEngine.ProgramModule> modules =
                        engine.compileProgram(source, file.toString());
                Assertions.assertFalse(modules.isEmpty(), file.toString());
            } else {
                engine.getContext()
                        .setAttribute(
                                ScriptEngine.FILENAME, file.toString(), ScriptContext.ENGINE_SCOPE);
                engine.compile(Files.readString(file));
            }
            Assertions.assertEquals("", errors.toString(), file + " compiles with warnings");
        }
    }

    /** An engine for every script of {@code root}, which compiles the modules they share once. */
    static BabbleScriptEngine sharedEngine(Path root) throws IOException {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.put(BabbleScriptEngine.MODULE_PATH, modulePath(root));
        engine.put(
                BabbleScriptEngine.MODULE_SOURCE,
                engine.getEffectiveModuleSource(
                        FileModuleSource.rooted(root), CompilationTarget.JVM));
        return engine;
    }

    static List<Path> modulePath(Path root) {
        Path syntaxRoot = RepoPaths.resolve("babble-syntax/src/main/babble");
        if (root.endsWith(Path.of("src", "test", "babble"))
                && root.getParent() != null
                && root.getParent().getParent() != null) {
            Path mainBabble = root.getParent().getParent().resolve(Path.of("main", "babble"));
            if (Files.isDirectory(mainBabble)) {
                return List.of(mainBabble, syntaxRoot);
            }
        }
        return List.of(syntaxRoot);
    }

    static List<Path> scripts() throws IOException {
        try (Stream<Path> files = Files.walk(RepoPaths.resolve("examples"))) {
            return files.filter(path -> path.toString().endsWith(".ba"))
                    .filter(path -> !path.toString().replace('\\', '/').contains("/target/"))
                    .sorted()
                    .toList();
        }
    }

    static Path projectRoot(Path script) {
        Path examplesRoot = RepoPaths.resolve("examples").toAbsolutePath().normalize();
        Path file = script.toAbsolutePath().normalize();
        if (file.startsWith(examplesRoot)) {
            Path relative = examplesRoot.relativize(file);
            if (relative.getNameCount() >= 2) {
                Path exampleDir = examplesRoot.resolve(relative.getName(0));
                Path babbleRoot = exampleDir.resolve("src/main/babble");
                if (file.startsWith(babbleRoot)) {
                    return babbleRoot;
                }
                Path testBabbleRoot = exampleDir.resolve("src/test/babble");
                if (file.startsWith(testBabbleRoot)) {
                    return testBabbleRoot;
                }
                return exampleDir;
            }
        }
        return file.getParent();
    }

    private SharedRoot sharedRoot(Path root) throws IOException {
        SharedRoot existing = roots.get(root);
        if (existing != null) {
            return existing;
        }
        synchronized (roots) {
            existing = roots.get(root);
            if (existing == null) {
                existing = new SharedRoot(root);
                roots.put(root, existing);
            }
            return existing;
        }
    }

    @ParameterizedTest
    @MethodSource("scripts")
    public void testCompiles(Path script) throws Exception {
        Path file = script.toAbsolutePath().normalize();
        sharedRoot(projectRoot(file)).verifyCompiles(file);
    }
}
