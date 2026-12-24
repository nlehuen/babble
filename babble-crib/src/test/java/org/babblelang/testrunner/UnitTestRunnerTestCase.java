package org.babblelang.testrunner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.jr.ob.JSON;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.crib.CribMode;
import org.babblelang.runtime.wasm.WasmExecWorker;
import org.babblelang.testrunner.TestResultModel.RunSnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** End-to-end tests for {@link TestDiscovery}, {@link UnitTestRunner}, and {@link TestCli}. */
class UnitTestRunnerTestCase {

    @Test
    void runsPureAndHostSuitesAcrossModesAndWritesReports(@TempDir Path dir) throws Exception {
        Files.writeString(
                dir.resolve("math.ba"),
                """
                export def add = fn (a: int, b: int): int -> (a + b)
                """,
                StandardCharsets.UTF_8);

        Files.writeString(
                dir.resolve("math_test.ba"),
                """
                def test = import("std/test")
                def m = import("./math.ba")

                export def suite = test.suite("math", fn (s: mut test.SuiteBuilder): void -> (
                    s.test("adds integers", fn (t: mut test.Context): void -> (
                        t.assertEq(m.add(2, 3), 5)
                    ))
                    s.each("table", list(tuple(1, 2, 3), tuple(-1, 1, 0)), fn (t: mut test.Context, row: tuple of (int, int, int)): void -> (
                        def (a, b, expected) = row
                        t.assertEq(m.add(a, b), expected)
                    ))
                    s.property("commutativity", test.genInt(-100, 100), fn (t: mut test.Context, x: int): void -> (
                        t.assertEq(m.add(x, 7), m.add(7, x))
                    ))
                ))
                """,
                StandardCharsets.UTF_8);

        List<CribMode> modes =
                WasmExecWorker.isNodeAvailable()
                        ? List.of(CribMode.INTERPRET, CribMode.O1, CribMode.WASM_O1)
                        : List.of(CribMode.INTERPRET, CribMode.O1);
        Path jsonOut = dir.resolve("out/results.json");
        Path junitDir = dir.resolve("out/junit");

        TestConfig.Builder b = new TestConfig.Builder(dir);
        b.modes = modes;
        b.parity = true;
        b.reportJson = jsonOut;
        b.reportJunitDir = junitDir;
        TestConfig cfg = b.build();

        try (UnitTestRunner runner = new UnitTestRunner()) {
            RunSnapshot snap =
                    runner.run(
                            cfg,
                            List.of("test"),
                            Set.of(),
                            null,
                            UnitTestRunner.NOOP_LISTENER,
                            () -> false);
            assertTrue(snap.ok(), () -> TestResultModel.formatTerminal(snap, false));
            assertEquals(1, snap.summary().files());
            assertEquals(4, snap.summary().passed());
            assertEquals(0, snap.summary().parityDivergences());

            String json = TestResultModel.toJson(snap);
            Map<String, Object> parsed = JSON.std.mapFrom(json);
            assertEquals(1, ((Number) parsed.get("schemaVersion")).intValue());
            assertEquals(true, parsed.get("ok"));

            TestResultModel.writeJunitXml(snap, junitDir);
            Path xml = junitDir.resolve("TEST-math_test.ba.xml");
            assertTrue(Files.isRegularFile(xml));
            String xmlContent = Files.readString(xml, StandardCharsets.UTF_8);
            assertTrue(xmlContent.contains("tests=\"4\""));
            assertTrue(xmlContent.contains("failures=\"0\""));
        }
    }

    @Test
    void importGraphFindsTransitivelyAffectedTests(@TempDir Path dir) throws Exception {
        Path helper = dir.resolve("helper.ba");
        Path lib = dir.resolve("lib.ba");
        Path aTest = dir.resolve("a_test.ba");
        Path bTest = dir.resolve("b_test.ba");
        Files.writeString(helper, "export def x = 1\n", StandardCharsets.UTF_8);
        Files.writeString(
                lib,
                "def h = import(\"./helper.ba\")\nexport def y = h.x\n",
                StandardCharsets.UTF_8);
        Files.writeString(
                aTest,
                "def l = import(\"./lib.ba\")\ndef test = import(\"std/test\")\nexport def suite = test.suite(\"a\", fn (s: mut test.SuiteBuilder): void -> ())\n",
                StandardCharsets.UTF_8);
        Files.writeString(
                bTest,
                "def test = import(\"std/test\")\nexport def suite = test.suite(\"b\", fn (s: mut test.SuiteBuilder): void -> ())\n",
                StandardCharsets.UTF_8);

        TestDiscovery.ImportGraph graph = new TestDiscovery.ImportGraph(dir, List.of());
        graph.rebuild(TestDiscovery.discoverAllBabbleFiles(dir));
        List<Path> affected = graph.affectedTests(List.of(helper), List.of(aTest, bTest));
        assertEquals(List.of(aTest.toAbsolutePath().normalize()), affected);
    }

    @Test
    void hostTempDirAndSnapshotWorkflow(@TempDir Path dir) throws Exception {
        Files.writeString(
                dir.resolve("snap_test.ba"),
                """
                def test = import("std/test")
                def host = import("std/test/host")
                def io = import("std/io")

                export def suite = test.suite("host", fn (s: mut test.SuiteBuilder): void -> (
                    s.test("tempDir cleans up", fn io (t: mut test.Context): void -> (
                        def d = host.tempDir(t)
                        def f = d + "/hello.txt"
                        io.fs.writeText(f, "hi")
                        t.assertEq(io.fs.readText(f), "hi")
                    ))
                    s.test("snapshot text", fn io (t: mut test.Context): void -> (
                        host.assertSnapshot(t, "greeting", "hello world\\n")
                    ))
                ))
                """,
                StandardCharsets.UTF_8);

        StringWriter out1 = new StringWriter();
        StringWriter err1 = new StringWriter();
        // First run without --update-snapshots fails because snapshot does not exist yet
        int rc1 =
                TestCli.run(
                        new String[] {"--root", dir.toString(), "--no-config", "--ci"},
                        new PrintWriter(out1),
                        new PrintWriter(err1),
                        false);
        assertEquals(1, rc1, "Missing snapshot must fail in --ci mode: " + out1 + err1);

        // Run with --update-snapshots creates the baseline and passes
        StringWriter out2 = new StringWriter();
        StringWriter err2 = new StringWriter();
        int rc2 =
                TestCli.run(
                        new String[] {
                            "--root", dir.toString(), "--no-config", "--update-snapshots"
                        },
                        new PrintWriter(out2),
                        new PrintWriter(err2),
                        false);
        assertEquals(0, rc2, "Update snapshots should pass: " + out2 + err2);

        Path snapFile = dir.resolve("__snapshots__/snap_test/greeting.snap");
        assertTrue(Files.isRegularFile(snapFile));
        assertEquals("hello world\n", Files.readString(snapFile, StandardCharsets.UTF_8));

        // Subsequent --ci run passes against the saved baseline
        StringWriter out3 = new StringWriter();
        StringWriter err3 = new StringWriter();
        int rc3 =
                TestCli.run(
                        new String[] {"--root", dir.toString(), "--no-config", "--ci"},
                        new PrintWriter(out3),
                        new PrintWriter(err3),
                        false);
        assertEquals(0, rc3, "Subsequent CI run should pass: " + out3 + err3);
        assertFalse(out3.toString().contains("FAIL:"));
    }
}
