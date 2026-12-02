package org.babblelang.tests;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import javax.script.ScriptContext;
import javax.script.SimpleScriptContext;
import org.babblelang.analysis.CompilationTarget;
import org.babblelang.batest.BatestFile;
import org.babblelang.batest.BatestParser;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.ClassPathModuleSource;
import org.babblelang.engine.MapModuleSource;
import org.babblelang.engine.StdModuleSource;
import org.babblelang.tests.batest.BatestTestCase;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DynamicContainer;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/**
 * Layer 2 parity suite ({@code BIP051-D18}): executes every pure {@code
 * src/test/batest/std/*.batest.md} specification on the JVM with {@code forcePortable = true}
 * (forcing pure-Babble {@code std/*.ba} fallbacks instead of {@code *.jvm.ba} overlays) to verify
 * 100% behavioral parity between portable fallbacks and JVM overlays.
 */
public class StdPortableParityTestCase {
    private static final Path STD_BATEST_DIR = BatestTestCase.BATEST_ROOT.resolve("std");
    private static final ClassPathModuleSource EMBEDDED_STD =
            new ClassPathModuleSource(
                    StdModuleSource.class.getClassLoader(), StdModuleSource.STD_RESOURCE_PREFIX);

    @TestFactory
    public Stream<DynamicNode> portableStdParitySuite() throws IOException {
        if (!Files.isDirectory(STD_BATEST_DIR)) {
            return Stream.empty();
        }
        List<Path> files;
        try (Stream<Path> walk = Files.walk(STD_BATEST_DIR)) {
            files =
                    walk.filter(Files::isRegularFile)
                            .filter(BatestTestCase::isBatestFile)
                            .sorted(Comparator.comparing(Path::toString))
                            .toList();
        }
        List<DynamicNode> containers = new ArrayList<>();
        for (Path file : files) {
            String rel = BatestTestCase.BATEST_ROOT.relativize(file).toString().replace('\\', '/');
            BatestFile bf = BatestParser.parse(file, rel);
            List<DynamicTest> tests = new ArrayList<>();
            for (BatestFile.BatestCase tc : bf.cases()) {
                if (tc.session()) {
                    continue;
                }
                tests.add(
                        DynamicTest.dynamicTest(
                                tc.displayName() + " [forcePortable]",
                                () -> runPortableCase(bf, tc)));
            }
            if (!tests.isEmpty()) {
                containers.add(DynamicContainer.dynamicContainer(rel + " [portable]", tests));
            }
        }
        return containers.stream();
    }

    private static void runPortableCase(BatestFile file, BatestFile.BatestCase tc) {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        MapModuleSource primary = new MapModuleSource();
        file.modules().forEach(primary::put);
        StdModuleSource portableSource =
                new StdModuleSource(
                        primary, List.of(), EMBEDDED_STD, CompilationTarget.JVM, true, true);
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();
        ScriptContext ctx = new SimpleScriptContext();
        ctx.setWriter(out);
        ctx.setErrorWriter(err);
        engine.setContext(ctx);
        engine.put(BabbleScriptEngine.MODULE_SOURCE, portableSource);

        try {
            engine.eval(tc.code());
            if (tc.expectedError() != null) {
                Assertions.fail(
                        file.relativePath()
                                + ":"
                                + tc.line()
                                + " expected error <"
                                + tc.expectedError()
                                + "> in forcePortable but succeeded");
            }
            if (tc.expectedStdout() != null) {
                Assertions.assertEquals(
                        tc.expectedStdout().text().trim(),
                        out.toString().replace("\r\n", "\n").trim());
            }
            if (tc.expectedStderr() != null) {
                Assertions.assertEquals(
                        tc.expectedStderr().text().trim(),
                        err.toString().replace("\r\n", "\n").trim());
            }
        } catch (Exception e) {
            if (tc.expectedError() == null) {
                Assertions.fail(
                        file.relativePath()
                                + ":"
                                + tc.line()
                                + " failed in forcePortable: "
                                + e.getMessage(),
                        e);
            }
            String expected = tc.expectedError().text();
            Assertions.assertTrue(
                    e.getMessage() != null && e.getMessage().contains(expected),
                    "Expected error containing <"
                            + expected
                            + "> but got <"
                            + e.getMessage()
                            + ">");
        }
    }
}
