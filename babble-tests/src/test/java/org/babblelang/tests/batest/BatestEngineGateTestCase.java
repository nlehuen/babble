package org.babblelang.tests.batest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import org.babblelang.batest.BatestEngine;
import org.babblelang.batest.BatestFile;
import org.babblelang.batest.BatestOutcomeWriter;
import org.babblelang.batest.BatestOutcomeWriter.Status;
import org.babblelang.batest.BatestParser;
import org.babblelang.tests.batest.BatestEngineGate.CaseKey;
import org.babblelang.tests.batest.BatestEngineGate.Reported;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The {@code skip} declarations, the engine gate and skip blessing ({@code BIP067-D2}–{@code
 * BIP067-D6}), on small hand-written specs.
 */
public class BatestEngineGateTestCase {

    private static final String F = "demo.batest.md";

    private static final String SPEC =
            """
            # Demo

            ## first

            ```babble
            println(1)
            ```

            ```stdout
            1
            ```

            ## second

            ```skip
            wasm: not portable: java.util.LinkedList
            ```

            ```babble
            println(2)
            ```

            ```stdout
            2
            ```
            """;

    private static BatestFile parse(String text) {
        return BatestParser.parseString(text, F);
    }

    private static Map<CaseKey, Map.Entry<BatestFile, BatestFile.BatestCase>> corpus(
            BatestFile file) {
        Map<CaseKey, Map.Entry<BatestFile, BatestFile.BatestCase>> corpus = new TreeMap<>();
        for (BatestFile.BatestCase c : file.cases()) {
            corpus.put(new CaseKey(F, c.index()), Map.entry(file, c));
        }
        return corpus;
    }

    private static Map<BatestEngine, Map<CaseKey, Reported>> outcomes(
            BatestEngine engine, Reported... perCase) {
        Map<CaseKey, Reported> byCase = new TreeMap<>();
        for (int i = 0; i < perCase.length; i++) {
            if (perCase[i] != null) {
                byCase.put(new CaseKey(F, i + 1), perCase[i]);
            }
        }
        Map<BatestEngine, Map<CaseKey, Reported>> out = new EnumMap<>(BatestEngine.class);
        out.put(engine, byCase);
        return out;
    }

    private static Reported pass() {
        return new Reported(Status.PASS, null);
    }

    private static Reported skip(String why) {
        return new Reported(Status.SKIP, why);
    }

    @Test
    public void skipBlocksParseAtFileAndCaseLevelWithGroupsAndImplication() {
        BatestFile file =
                parse(
                        """
                        ```skip
                        lean: Java interop
                        ```

                        ## only

                        ```skip
                        wasm, interpreter-babble-jvm-o2: no REPL
                        ```

                        ```babble
                        println(1)
                        ```
                        """);
        BatestFile.BatestCase c = file.cases().get(0);
        assertEquals("Java interop", file.skipReason(c, BatestEngine.INTERPRETER_LEAN));
        assertEquals("Java interop", file.skipReason(c, BatestEngine.VERIFIER_LEAN));
        assertEquals("no REPL", file.skipReason(c, BatestEngine.COMPILER_WASM_O0));
        assertEquals("no REPL", file.skipReason(c, BatestEngine.INTERPRETER_BABBLE_JVM_O2));
        assertNull(file.skipReason(c, BatestEngine.INTERPRETER_BABBLE_WASM_O2));
        assertNull(file.skipReason(c, BatestEngine.COMPILER_JVM_O1));

        BatestFile lines =
                parse(
                        """
                        ## session

                        ```babble
                        # babble session
                        # skip wasm: no Wasm REPL
                        # skip interpreter-lean: session
                        def x = 1
                        ```

                        ```babble
                        # babble session
                        # skip compiler-jvm-o1: only the first block declares
                        x
                        ```
                        """);
        BatestFile.BatestCase session = lines.cases().get(0);
        assertEquals("no Wasm REPL", lines.skipReason(session, BatestEngine.COMPILER_WASM_O2));
        assertEquals("session", lines.skipReason(session, BatestEngine.VERIFIER_LEAN));
        assertNull(lines.skipReason(session, BatestEngine.COMPILER_JVM_O1));
        // The program starts after the declarations; a later block keeps its comment lines
        assertEquals(
                List.of("def x = 1", "# skip compiler-jvm-o1: only the first block declares\nx"),
                session.inputs());
    }

    @Test
    public void skipDeclarationsDoNotCountTowardTheFileBudget() {
        String prose = "# Big\n" + "Prose.\n".repeat(990);
        String body = "## big\n\n```babble\nprintln(1)\n```\n";
        String declared =
                prose
                        + "```skip\nlean: none\n```\n\n"
                        + body.replace("```babble\n", "```babble\n# skip wasm: none\n");
        assertEquals(1, parse(declared).cases().size());
        assertThrows(
                IllegalArgumentException.class, () -> parse(prose + body + "Prose.\n".repeat(5)));
    }

    @Test
    public void blessingRewritesSkipLinesAndJoinsMixedFileReasons() {
        String spec =
                """
                ## a

                ```babble
                # babble large="demo"
                # skip wasm: old
                println(1)
                ```

                ## b

                ```skip
                lean: old
                ```

                ```babble
                # babble module=m.ba
                def v = 1
                ```

                ```babble
                println(2)
                ```
                """;
        BatestFile file = parse(spec);
        var records = new EnumMap<BatestEngine, Map<CaseKey, Reported>>(BatestEngine.class);
        records.putAll(outcomes(BatestEngine.INTERPRETER_LEAN, skip("x"), skip("y")));
        records.putAll(outcomes(BatestEngine.COMPILER_WASM_O1, pass(), null));
        String blessed =
                BatestSkipBlesser.blessFile(
                        spec,
                        file,
                        records,
                        Set.of(BatestEngine.INTERPRETER_LEAN, BatestEngine.COMPILER_WASM_O1));
        BatestFile after = parse(blessed);
        assertEquals("x; old", after.fileSkips().get(BatestEngine.INTERPRETER_LEAN));
        assertNull(after.skipReason(after.cases().get(0), BatestEngine.COMPILER_WASM_O1));
        assertEquals("old", after.skipReason(after.cases().get(0), BatestEngine.COMPILER_WASM_O2));
        assertTrue(
                blessed.contains(
                        "```babble\n# babble large=\"demo\"\n# skip compiler-wasm-o0,"
                                + " compiler-wasm-o2: old\nprintln(1)"),
                blessed);
        assertTrue(blessed.contains("```babble\n# babble module=m.ba\ndef v = 1"), blessed);
        assertEquals("a".repeat(117) + "...", BatestSkipBlesser.shorten("a".repeat(130)));
    }

    @Test
    public void malformedSkipBlocksAreRejected() {
        String header = "## only\n\n```babble\nprintln(1)\n```\n\n";
        assertThrows(
                IllegalArgumentException.class,
                () -> parse(header + "```skip\nnot-an-engine: why\n```\n"));
        assertThrows(IllegalArgumentException.class, () -> parse(header + "```skip\nwasm\n```\n"));
        assertThrows(
                IllegalArgumentException.class, () -> parse(header + "```skip\nwasm: \n```\n"));
        assertThrows(IllegalArgumentException.class, () -> parse(header + "```skip\n\n```\n"));
        assertThrows(
                IllegalArgumentException.class,
                () -> parse(header + "```skip\nwasm: a\ncompiler-wasm-o1: b\n```\n"));
        assertThrows(
                IllegalArgumentException.class,
                () -> parse(header + "```skip\n# skip regex\nwasm: a\n```\n"));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        parse(
                                "```skip\nwasm: a\n```\n\n## only\n\n```skip\ncompiler-wasm-o1:"
                                        + " b\n```\n\n```babble\nprintln(1)\n```\n"));
    }

    @Test
    public void gateReportsUnreportedUndeclaredStaleAndFailures() {
        BatestFile file = parse(SPEC);
        var corpus = corpus(file);
        Properties floors = new Properties();

        var ok =
                BatestEngineGate.judge(
                        corpus,
                        outcomes(BatestEngine.COMPILER_WASM_O1, pass(), skip("not portable")),
                        Set.of(BatestEngine.COMPILER_WASM_O1),
                        floors);
        assertTrue(ok.ok(), ok.problems().toString());

        var stale =
                BatestEngineGate.judge(
                        corpus,
                        outcomes(BatestEngine.COMPILER_WASM_O1, pass(), pass()),
                        Set.of(BatestEngine.COMPILER_WASM_O1),
                        floors);
        assertTrue(stale.problems().get(0).message().startsWith("stale skip"));

        var undeclared =
                BatestEngineGate.judge(
                        corpus,
                        outcomes(BatestEngine.COMPILER_JVM_O1, skip("why"), pass()),
                        Set.of(BatestEngine.COMPILER_JVM_O1),
                        floors);
        assertTrue(undeclared.problems().get(0).message().startsWith("undeclared skip"));

        var failure =
                BatestEngineGate.judge(
                        corpus,
                        outcomes(
                                BatestEngine.COMPILER_WASM_O1,
                                new Reported(Status.FAIL, "wrong"),
                                new Reported(Status.FAIL, "declared, so not judged")),
                        Set.of(BatestEngine.COMPILER_WASM_O1),
                        floors);
        assertEquals(1, failure.problems().size());
        assertEquals("failure: wrong", failure.problems().get(0).message());

        var unreported =
                BatestEngineGate.judge(
                        corpus,
                        outcomes(BatestEngine.COMPILER_WASM_O1, pass()),
                        Set.of(BatestEngine.COMPILER_WASM_O1, BatestEngine.COMPILER_JVM_O0),
                        floors);
        assertEquals(3, unreported.problems().size());

        floors.setProperty("pass.compiler-wasm-o1", "2");
        var belowFloor =
                BatestEngineGate.judge(
                        corpus,
                        outcomes(BatestEngine.COMPILER_WASM_O1, pass(), skip("not portable")),
                        Set.of(BatestEngine.COMPILER_WASM_O1),
                        floors);
        assertFalse(belowFloor.ok());
        assertEquals(1, belowFloor.floorProblems().size());
        floors.setProperty("pass.compiler-wasm-o1", "0");
        assertTrue(BatestEngineGate.raiseFloors(belowFloor, floors));
        assertEquals("1", floors.getProperty("pass.compiler-wasm-o1"));
        assertFalse(BatestEngineGate.raiseFloors(belowFloor, floors));
    }

    @Test
    public void blessingAddsRemovesAndConsolidatesDeclarations() {
        BatestFile file = parse(SPEC);
        Set<BatestEngine> wasm = BatestEngine.parse("wasm");

        // Unchanged when the records match the declarations.
        var same = new EnumMap<BatestEngine, Map<CaseKey, Reported>>(BatestEngine.class);
        for (BatestEngine e : wasm) {
            same.putAll(outcomes(e, pass(), skip("other wording")));
        }
        assertEquals(SPEC, BatestSkipBlesser.blessFile(SPEC, file, same, wasm));

        // Every case skipped for one reason by the whole group: one file-level line.
        var all = new EnumMap<BatestEngine, Map<CaseKey, Reported>>(BatestEngine.class);
        for (BatestEngine e : wasm) {
            all.putAll(outcomes(e, skip("not portable: java.util.LinkedList"), null));
        }
        String consolidated = BatestSkipBlesser.blessFile(SPEC, file, all, wasm);
        assertTrue(
                consolidated.startsWith(
                        "# Demo\n\n```skip\nwasm: not portable: java.util.LinkedList\n```\n\n## first\n"),
                consolidated);
        assertEquals(1, consolidated.split("```skip", -1).length - 1, consolidated);
        BatestFile reparsed = parse(consolidated);
        assertEquals(
                "not portable: java.util.LinkedList",
                reparsed.fileSkips().get(BatestEngine.COMPILER_WASM_O0));

        // A stale declaration goes, and a new skip of one engine is declared on its case.
        var mixed = outcomes(BatestEngine.COMPILER_WASM_O1, skip("not portable: java.io"), pass());
        String rewritten =
                BatestSkipBlesser.blessFile(
                        SPEC, file, mixed, Set.of(BatestEngine.COMPILER_WASM_O1));
        BatestFile after = parse(rewritten);
        assertEquals(
                "not portable: java.io",
                after.skipReason(after.cases().get(0), BatestEngine.COMPILER_WASM_O1));
        assertNull(after.skipReason(after.cases().get(1), BatestEngine.COMPILER_WASM_O1));
        assertEquals(
                "not portable: java.util.LinkedList",
                after.skipReason(after.cases().get(1), BatestEngine.COMPILER_WASM_O2));
        assertTrue(rewritten.contains("compiler-wasm-o0, compiler-wasm-o2: not portable"));

        // A failure is never declared, and a verifier skip implied by the interpreter's is not.
        var lean = new EnumMap<BatestEngine, Map<CaseKey, Reported>>(BatestEngine.class);
        lean.putAll(outcomes(BatestEngine.INTERPRETER_LEAN, skip("stuck"), pass()));
        lean.putAll(outcomes(BatestEngine.VERIFIER_LEAN, skip("core did not pass"), pass()));
        String leanBlessed =
                BatestSkipBlesser.blessFile(SPEC, file, lean, BatestEngine.parse("lean"));
        assertTrue(
                leanBlessed.contains("## first\n\n```babble\n# skip interpreter-lean: stuck\n"),
                leanBlessed);
        assertFalse(leanBlessed.contains("verifier-lean"), leanBlessed);
        var failed =
                outcomes(BatestEngine.COMPILER_JVM_O1, new Reported(Status.FAIL, "boom"), pass());
        assertEquals(
                SPEC,
                BatestSkipBlesser.blessFile(
                        SPEC, file, failed, Set.of(BatestEngine.COMPILER_JVM_O1)));
    }

    @Test
    public void declaredReasonsMustNameTheCauseAnEngineReports(@TempDir Path dir) throws Exception {
        assertTrue(BatestOutcomeWriter.namesCause("hangs", "hangs"));
        assertTrue(BatestOutcomeWriter.namesCause("hangs: 2^64 steps", "hangs"));
        assertTrue(BatestOutcomeWriter.namesCause("uses Java classes; hangs", "hangs"));
        assertFalse(BatestOutcomeWriter.namesCause("hangs sometimes", "hangs"));

        BatestFile file = parse(SPEC);
        BatestEngine engine = BatestEngine.COMPILER_WASM_O1;
        BatestOutcomeWriter w = BatestOutcomeWriter.open(dir.toString(), "causes");
        w.write(engine, F, file.cases().get(0), Status.PASS, null, 0, null);
        w.write(
                engine,
                F,
                file.cases().get(1),
                Status.FAIL,
                "stdout mismatch",
                0,
                Map.of(BatestOutcomeWriter.CAUSE, "behaves differently at run time"));
        var read = BatestEngineGate.readOutcomes(dir);
        var problems =
                BatestEngineGate.judge(corpus(file), read, Set.of(engine), new Properties())
                        .problems();
        assertEquals(1, problems.size());
        assertEquals(
                "wrong skip reason: compiler-wasm-o1 declares 'not portable:"
                        + " java.util.LinkedList', but it behaves differently at run time (stdout"
                        + " mismatch)",
                problems.get(0).message());

        // Blessing replaces the reason, and keeps one that names the cause with a detail.
        String blessed = BatestSkipBlesser.blessFile(SPEC, file, read, Set.of(engine));
        BatestFile after = parse(blessed);
        assertEquals(
                "behaves differently at run time", after.skipReason(after.cases().get(1), engine));
        String detailed =
                blessed.replace(
                        "behaves differently at run time",
                        "behaves differently at run time: hash order");
        BatestFile withDetail = parse(detailed);
        assertEquals(
                detailed, BatestSkipBlesser.blessFile(detailed, withDetail, read, Set.of(engine)));
        assertTrue(
                BatestEngineGate.judge(corpus(withDetail), read, Set.of(engine), new Properties())
                        .ok());

        // Each reason of a file-level skip must be the cause of a case.
        BatestFile fileSkip =
                parse(
                        SPEC.replace(
                                        "```skip\nwasm: not portable: java.util.LinkedList\n```\n\n",
                                        "")
                                .replace(
                                        "## first",
                                        "```skip\nwasm: hangs; not portable\n```\n\n## first"));
        var hangs = new Reported(Status.FAIL, "timeout", false, "hangs");
        var notPortable = new Reported(Status.SKIP, "not portable", false, "not portable");
        assertTrue(
                BatestEngineGate.judge(
                                corpus(fileSkip),
                                outcomes(engine, hangs, notPortable),
                                Set.of(engine),
                                new Properties())
                        .ok());
        var unused =
                BatestEngineGate.judge(
                                corpus(fileSkip),
                                outcomes(engine, hangs, hangs),
                                Set.of(engine),
                                new Properties())
                        .problems();
        assertEquals(1, unused.size());
        assertEquals(
                "wrong skip reason: no case of the file is skipped for 'not portable'",
                unused.get(0).message());
    }

    @Test
    public void outcomeRecordsRoundTripThroughTheGate(@TempDir Path dir) throws Exception {
        BatestFile file = parse(SPEC);
        BatestOutcomeWriter w = BatestOutcomeWriter.open(dir.toString(), "wasm-shard-0");
        assertNull(BatestOutcomeWriter.open(" ", "x"));
        w.write(
                BatestEngine.COMPILER_WASM_O1,
                F,
                file.cases().get(0),
                Status.PASS,
                null,
                1.5,
                Map.of());
        w.write(
                BatestEngine.COMPILER_WASM_O1,
                F + " [portable]",
                file.cases().get(0),
                Status.FAIL,
                "",
                1.5,
                Map.of("extra", 1));
        w.write(
                BatestEngine.COMPILER_WASM_O1,
                F,
                file.cases().get(1),
                Status.SKIP,
                "not portable",
                0,
                null);
        Files.writeString(
                dir.resolve("outcomes-legacy.jsonl"),
                "{\"file\":\"x\",\"index\":1}\n\n",
                StandardCharsets.UTF_8);
        var read = BatestEngineGate.readOutcomes(dir);
        Map<CaseKey, Reported> wasm = read.get(BatestEngine.COMPILER_WASM_O1);
        assertEquals(Status.FAIL, wasm.get(new CaseKey(F, 1)).status());
        assertEquals("fail", wasm.get(new CaseKey(F, 1)).reason());
        assertEquals(Status.SKIP, wasm.get(new CaseKey(F, 2)).status());
        assertTrue(BatestEngineGate.readOutcomes(dir.resolve("missing")).isEmpty());

        Path floorsFile = dir.resolve("floors.properties");
        Files.writeString(floorsFile, "# header\n\npass.compiler-wasm-o1=0\n");
        Properties floors = BatestEngineGate.loadFloors(floorsFile);
        var verdict =
                BatestEngineGate.judge(
                        corpus(file), read, Set.of(BatestEngine.COMPILER_WASM_O1), floors);
        assertEquals(List.of(), verdict.floorProblems());
        floors.setProperty("pass.compiler-wasm-o1", "1");
        BatestEngineGate.writeFloors(floorsFile, floors);
        assertEquals(
                "# header\n\npass.compiler-wasm-o1=1\n",
                Files.readString(floorsFile, StandardCharsets.UTF_8));
        var out = new java.io.ByteArrayOutputStream();
        BatestEngineGate.print(verdict, new java.io.PrintStream(out, true, StandardCharsets.UTF_8));
        assertTrue(out.toString(StandardCharsets.UTF_8).contains("compiler-wasm-o1"));
    }

    @Test
    public void engineNamesAndModes() {
        assertEquals(BatestEngine.INTERPRETER_JAVA_JVM, BatestEngine.forJvm(true, 1));
        assertEquals(BatestEngine.COMPILER_JVM_O0, BatestEngine.forJvm(false, 0));
        assertEquals(BatestEngine.COMPILER_JVM_O2, BatestEngine.forJvm(false, 2));
        assertEquals(BatestEngine.COMPILER_WASM_O0, BatestEngine.forWasm(0));
        assertEquals(BatestEngine.COMPILER_WASM_O2, BatestEngine.forWasm(2));
        assertEquals(BatestEngine.COMPILER_WASM_O1, BatestEngine.byId("compiler-wasm-o1"));
        assertThrows(IllegalArgumentException.class, () -> BatestEngine.byId("nope"));
        assertEquals(11, BatestEngine.values().length);
        assertEquals(
                Set.of(
                        BatestEngine.COMPILER_WASM_O0,
                        BatestEngine.COMPILER_WASM_O1,
                        BatestEngine.COMPILER_WASM_O2),
                BatestEngineGate.parseEngines("wasm"));
        assertEquals(
                Set.of(BatestEngine.INTERPRETER_LEAN, BatestEngine.VERIFIER_LEAN),
                BatestEngineGate.parseEngines("lean"));
        assertThrows(IllegalArgumentException.class, () -> BatestEngineGate.parseEngines(""));
        assertThrows(IllegalArgumentException.class, () -> BatestEngineGate.parseEngines("x"));
        assertEquals(
                "stale skip: compiler-jvm-o1 now passes this case, remove its 'skip' declaration"
                        + " (why)",
                BatestOutcomeWriter.skipProblem(
                        BatestEngine.COMPILER_JVM_O1, "why", Status.PASS, null));
        assertNull(
                BatestOutcomeWriter.skipProblem(
                        BatestEngine.COMPILER_JVM_O1, null, Status.FAIL, "x"));
    }
}
