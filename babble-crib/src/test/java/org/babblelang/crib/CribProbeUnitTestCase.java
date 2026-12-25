package org.babblelang.crib;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.babblelang.batest.CoverageScopes;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Unit tests of probe parsing, gate credit and bytecode decoding ({@code BIP041-I5}). */
public class CribProbeUnitTestCase {

    @Test
    public void probeLocationsParse() {
        CribProbeSpec line = CribProbeSpec.parse("org/babblelang/opt/HirEffectAnalysis:840");
        Assertions.assertEquals(CribProbeSpec.Kind.LINE, line.kind());
        Assertions.assertEquals("org.babblelang.opt.HirEffectAnalysis", line.className());
        Assertions.assertEquals(840, line.line());

        CribProbeSpec file = CribProbeSpec.parse("HirEffectAnalysis.java:12");
        Assertions.assertNull(file.className());
        Assertions.assertEquals("HirEffectAnalysis.java", file.sourceFile());

        CribProbeSpec branch = CribProbeSpec.parse("a.B$C:7:br");
        Assertions.assertEquals(CribProbeSpec.Kind.BRANCH, branch.kind());
        Assertions.assertEquals("a.B$C", branch.className());

        CribProbeSpec method = CribProbeSpec.parse("a.B::run(Ljava/lang/String;)I");
        Assertions.assertEquals(CribProbeSpec.Kind.METHOD, method.kind());
        Assertions.assertEquals("run", method.method());
        Assertions.assertEquals("(Ljava/lang/String;)I", method.descriptor());
        Assertions.assertEquals("<init>", CribProbeSpec.parse("a.B::<init>").method());

        for (String bad : List.of("", "a.B", "a.B:", "a.B:x", "a.B:0", ":3", "a..B:3", "a.B::")) {
            Assertions.assertThrows(
                    IllegalArgumentException.class, () -> CribProbeSpec.parse(bad), bad);
        }
    }

    @Test
    public void scopesCreditTheModesTheirCoverageComesFrom() {
        Assertions.assertTrue(CoverageScopes.Scope.COMPILER.credits("O0"));
        Assertions.assertTrue(CoverageScopes.Scope.COMPILER.credits("O1"));
        Assertions.assertTrue(CoverageScopes.Scope.COMPILER.credits("O2"));
        Assertions.assertFalse(CoverageScopes.Scope.COMPILER.credits("interpret"));
        Assertions.assertTrue(CoverageScopes.Scope.FRONT_END.credits("O1"));
        Assertions.assertFalse(CoverageScopes.Scope.FRONT_END.credits("interpret"));
        Assertions.assertTrue(CoverageScopes.Scope.SHARED_RUNTIME.credits("O2"));
        Assertions.assertTrue(CoverageScopes.Scope.STDLIB.credits("O1"));
        Assertions.assertFalse(CoverageScopes.Scope.STDLIB.credits("interpret"));
        for (CoverageScopes.Scope scope : CoverageScopes.Scope.values()) {
            Assertions.assertFalse(scope.credits("wasm-O1"), scope.name());
        }
        Assertions.assertEquals(
                CoverageScopes.Scope.OPTIMIZER_O2,
                CoverageScopes.scopeOf("org.babblelang.opt.hir.HirSccpPass$Lattice"));
        Assertions.assertEquals(
                CoverageScopes.Scope.STDLIB, CoverageScopes.scopeOf("babble.std.math$jvm$ba"));
        Assertions.assertEquals(
                CoverageScopes.Scope.STDLIB,
                CoverageScopes.scopeOf("babble.std.internal.col_list$ba$List"));
        Assertions.assertEquals(
                CoverageScopes.Scope.EXCLUDED, CoverageScopes.scopeOf("org.babblelang.Main$1"));
    }

    private static Map<Integer, Set<String>> reach(int caseIndex, String... modes) {
        Map<Integer, Set<String>> r = new TreeMap<>();
        if (modes.length > 0) {
            r.put(caseIndex, new java.util.TreeSet<>(List.of(modes)));
        }
        return r;
    }

    private static CribProtocol.ProbeResult branchResult(
            Map<Integer, Set<String>> next, Map<Integer, Set<String>> jump) {
        CribProbeResolver.ResolvedProbe probe =
                new CribProbeResolver.ResolvedProbe(
                        0,
                        CribProbeSpec.parse("org.babblelang.opt.HirEffectAnalysis:3:br"),
                        "org.babblelang.opt.HirEffectAnalysis",
                        List.of("org.babblelang.opt.HirEffectAnalysis"),
                        CoverageScopes.Scope.OPTIMIZER,
                        false);
        CribDebugSession.ProbeRun run =
                new CribDebugSession.ProbeRun(
                        List.of(reach(1)),
                        List.of(
                                List.of(
                                        new CribDebugSession.Arm("next", 4, 7, next, reach(1)),
                                        new CribDebugSession.Arm("jump", 4, 9, jump, reach(1)))),
                        null);
        CribWorkerPool.ProbedOutcome outcome =
                new CribWorkerPool.ProbedOutcome(null, null, List.of(), run);
        return CribProbeReport.build(List.of(probe), outcome, run, false).probes().get(0);
    }

    @Test
    public void branchCreditIsAllPartialOrNone() {
        Assertions.assertEquals(
                "all", branchResult(reach(1, "O1"), reach(2, "O1", "O2")).credited());
        Assertions.assertEquals("partial", branchResult(reach(1, "O1"), reach(2, "O2")).credited());
        // Reached, but only in modes the Optimizer (-O1) scope isn't measured from.
        Assertions.assertEquals(
                "none", branchResult(reach(1, "interpret"), reach(1, "O2")).credited());
    }

    @Test
    public void freshRunsMergeIntoTheFirst() {
        CribDebugSession.ProbeRun first =
                new CribDebugSession.ProbeRun(List.of(reach(1, "O0")), List.of(List.of()), null);
        CribDebugSession.ProbeRun fresh =
                new CribDebugSession.ProbeRun(
                        List.of(reach(1, "O1")), List.of(List.of()), "late failure");
        CribDebugSession.ProbeRun merged = CribProbeReport.merge(first, fresh);
        Assertions.assertEquals(Set.of("O0", "O1"), merged.reachedIn().get(0).get(1));
        Assertions.assertEquals("late failure", merged.failure());
    }

    @Test
    public void bytecodesDecodeBranchesAndSwitches() {
        // 0: iload_0; 1: ifle +5 (-> 6); 4: iconst_1; 5: ireturn; 6: iconst_0; 7: ireturn
        byte[] ifCode = {0x1a, (byte) 0x9e, 0x00, 0x05, 0x04, (byte) 0xac, 0x03, (byte) 0xac};
        Assertions.assertEquals(3, CribDebugSession.Bytecodes.length(ifCode, 1));
        Assertions.assertEquals(
                Map.of(4L, "next", 6L, "jump"), CribDebugSession.Bytecodes.arms(ifCode, 1));
        Assertions.assertEquals(List.of(6L), CribDebugSession.Bytecodes.targets(ifCode, 1));
        Assertions.assertTrue(CribDebugSession.Bytecodes.arms(ifCode, 0).isEmpty());

        // 0: iload_0; 1: tableswitch (2 bytes of padding) default +27, low 1, high 2, +23, +27
        byte[] table = new byte[30];
        table[0] = 0x1a;
        table[1] = (byte) 0xaa;
        int at = 4;
        for (int v : new int[] {27, 1, 2, 23, 27}) {
            table[at] = (byte) (v >>> 24);
            table[at + 1] = (byte) (v >>> 16);
            table[at + 2] = (byte) (v >>> 8);
            table[at + 3] = (byte) v;
            at += 4;
        }
        Assertions.assertEquals(23, CribDebugSession.Bytecodes.length(table, 1));
        Map<Long, String> arms = CribDebugSession.Bytecodes.arms(table, 1);
        Assertions.assertEquals(Map.of(28L, "default, case 2", 24L, "case 1"), arms);
    }

    @Test
    public void parseAndResolveStdlibProbes() {
        CribProbeSpec display = CribProbeSpec.parse("babble.std.text.ba:37");
        Assertions.assertEquals("babble.std.text.ba", display.className());
        Assertions.assertNull(display.sourceFile());
        Assertions.assertEquals(37, display.line());

        CribProbeSpec shortBa = CribProbeSpec.parse("text.ba:38:br");
        Assertions.assertNull(shortBa.className());
        Assertions.assertEquals("text.ba", shortBa.sourceFile());
        Assertions.assertEquals(CribProbeSpec.Kind.BRANCH, shortBa.kind());

        CribProbeSpec relBa = CribProbeSpec.parse("std/internal/fdlibm_exp.ba:7");
        Assertions.assertEquals("std/internal/fdlibm_exp.ba", relBa.sourceFile());

        CribProbeResolver resolver = new CribProbeResolver();
        List<CribProbeResolver.ResolvedProbe> resolved =
                resolver.resolveAll(
                        List.of(
                                "babble.std.text.ba:37",
                                "text.ba:38:br",
                                "babble.std.internal.fdlibm_exp.ba:7"));
        Assertions.assertEquals(3, resolved.size());
        for (CribProbeResolver.ResolvedProbe p : resolved) {
            Assertions.assertTrue(p.dynamic(), "Expected dynamic probe: " + p);
            Assertions.assertEquals(CoverageScopes.Scope.STDLIB, p.scope());
            Assertions.assertFalse(p.classes().isEmpty());
        }
        Assertions.assertThrows(
                IllegalArgumentException.class,
                () -> resolver.resolveAll(List.of("babble.std.no_such_module.ba:1")));
        Assertions.assertThrows(
                IllegalArgumentException.class,
                () -> resolver.resolveAll(List.of("babble.std.text.ba:37:br")));
    }

    @Test
    public void baselineExactBranchCreditAndAlreadyCoveredPartition() {
        CribProbeResolver.ResolvedProbe branchProbe =
                new CribProbeResolver.ResolvedProbe(
                        0,
                        CribProbeSpec.parse("org.babblelang.opt.HirEffectAnalysis:3:br"),
                        "org.babblelang.opt.HirEffectAnalysis",
                        List.of("org.babblelang.opt.HirEffectAnalysis"),
                        CoverageScopes.Scope.OPTIMIZER,
                        false);
        CribProbeResolver.ResolvedProbe lineProbe =
                new CribProbeResolver.ResolvedProbe(
                        1,
                        CribProbeSpec.parse("org.babblelang.opt.HirEffectAnalysis:10"),
                        "org.babblelang.opt.HirEffectAnalysis",
                        List.of("org.babblelang.opt.HirEffectAnalysis"),
                        CoverageScopes.Scope.OPTIMIZER,
                        false);

        // Baseline covers arm 0 ("case 1") of a 3-arm switch and already covers line 10.
        CribProbeBaseline.ProbeBaseline branchBase =
                new CribProbeBaseline.ProbeBaseline(
                        false,
                        List.of(
                                new CribProbeBaseline.ArmBaseline("case 1", 4, 10, true),
                                new CribProbeBaseline.ArmBaseline("case 2", 4, 20, false),
                                new CribProbeBaseline.ArmBaseline("default", 4, 30, false)));
        CribProbeBaseline.ProbeBaseline lineBase =
                new CribProbeBaseline.ProbeBaseline(true, List.of());
        CribProbeBaseline.BaselineSnapshot snapshot =
                new CribProbeBaseline.BaselineSnapshot(
                        "babble-tests/src/test/batest/**",
                        12,
                        45L,
                        false,
                        Map.of(
                                branchProbe.location(), branchBase,
                                lineProbe.location(), lineBase),
                        null);

        // Draft hits only baseline-covered arm ("case 1") + already-covered line 10.
        CribDebugSession.ProbeRun hitCoveredOnly =
                new CribDebugSession.ProbeRun(
                        List.of(reach(1), reach(1, "O1")),
                        List.of(
                                List.of(
                                        new CribDebugSession.Arm(
                                                "case 1", 4, 10, reach(1, "O1"), reach(1)),
                                        new CribDebugSession.Arm(
                                                "case 2", 4, 20, reach(1), reach(1)),
                                        new CribDebugSession.Arm(
                                                "default", 4, 30, reach(1), reach(1))),
                                List.of()),
                        null);
        CribWorkerPool.ProbedOutcome outcome =
                new CribWorkerPool.ProbedOutcome(null, null, List.of(), hitCoveredOnly);
        CribProtocol.ProbeReport rep1 =
                CribProbeReport.build(
                        List.of(branchProbe, lineProbe), outcome, hitCoveredOnly, snapshot, false);
        CribProtocol.ProbeResult br1 = rep1.probes().get(0);
        Assertions.assertEquals("none", br1.credited());
        Assertions.assertEquals(0, br1.armsCredited());
        Assertions.assertEquals(2, br1.armsTotal());
        Assertions.assertFalse(br1.baselineReached());
        Assertions.assertTrue(br1.arms().get(0).baselineReached());
        Assertions.assertFalse(br1.arms().get(1).baselineReached());

        CribProtocol.ProbeResult ln1 = rep1.probes().get(1);
        Assertions.assertEquals(Boolean.FALSE, ln1.credited());
        Assertions.assertTrue(ln1.baselineReached());
        Assertions.assertEquals(0, rep1.credited());
        Assertions.assertEquals(0, rep1.partial());
        Assertions.assertEquals(1, rep1.alreadyCovered());
        Assertions.assertEquals(1, rep1.notCovered());

        // Draft hits one of two missed arms ("case 2") -> partial 1/2.
        CribDebugSession.ProbeRun hitOneMissed =
                new CribDebugSession.ProbeRun(
                        List.of(reach(1), reach(1)),
                        List.of(
                                List.of(
                                        new CribDebugSession.Arm(
                                                "case 1", 4, 10, reach(1), reach(1)),
                                        new CribDebugSession.Arm(
                                                "case 2", 4, 20, reach(1, "O1"), reach(1)),
                                        new CribDebugSession.Arm(
                                                "default", 4, 30, reach(1), reach(1))),
                                List.of()),
                        null);
        CribProtocol.ProbeReport rep2 =
                CribProbeReport.build(
                        List.of(branchProbe, lineProbe), outcome, hitOneMissed, snapshot, false);
        Assertions.assertEquals("partial", rep2.probes().get(0).credited());
        Assertions.assertEquals(1, rep2.probes().get(0).armsCredited());
        Assertions.assertEquals(2, rep2.probes().get(0).armsTotal());

        // Draft hits both missed arms ("case 2" & "default"), never touching "case 1" -> "all" 2/2.
        CribDebugSession.ProbeRun hitAllMissed =
                new CribDebugSession.ProbeRun(
                        List.of(reach(1), reach(1)),
                        List.of(
                                List.of(
                                        new CribDebugSession.Arm(
                                                "case 1", 4, 10, reach(1), reach(1)),
                                        new CribDebugSession.Arm(
                                                "case 2", 4, 20, reach(1, "O1"), reach(1)),
                                        new CribDebugSession.Arm(
                                                "default", 4, 30, reach(1, "O1"), reach(1))),
                                List.of()),
                        null);
        CribProtocol.ProbeReport rep3 =
                CribProbeReport.build(
                        List.of(branchProbe, lineProbe), outcome, hitAllMissed, snapshot, false);
        Assertions.assertEquals("all", rep3.probes().get(0).credited());
        Assertions.assertEquals(2, rep3.probes().get(0).armsCredited());
        Assertions.assertEquals(2, rep3.probes().get(0).armsTotal());
        Assertions.assertEquals(1, rep3.credited());
        Assertions.assertEquals(1, rep3.alreadyCovered());
        Assertions.assertEquals(0, rep3.notCovered());

        // All arms already covered by baseline -> "none" 0/0 + baselineReached=true.
        CribProbeBaseline.BaselineSnapshot allCoveredSnapshot =
                new CribProbeBaseline.BaselineSnapshot(
                        "babble-tests/src/test/batest/**",
                        12,
                        0L,
                        true,
                        Map.of(
                                branchProbe.location(),
                                new CribProbeBaseline.ProbeBaseline(
                                        true,
                                        List.of(
                                                new CribProbeBaseline.ArmBaseline(
                                                        "case 1", 4, 10, true),
                                                new CribProbeBaseline.ArmBaseline(
                                                        "case 2", 4, 20, true),
                                                new CribProbeBaseline.ArmBaseline(
                                                        "default", 4, 30, true)))),
                        null);
        CribProtocol.ProbeReport rep4 =
                CribProbeReport.build(
                        List.of(branchProbe), outcome, hitAllMissed, allCoveredSnapshot, false);
        CribProtocol.ProbeResult br4 = rep4.probes().get(0);
        Assertions.assertEquals("none", br4.credited());
        Assertions.assertEquals(0, br4.armsCredited());
        Assertions.assertEquals(0, br4.armsTotal());
        Assertions.assertTrue(br4.baselineReached());

        CribProtocol.TrialResponse fakeResp =
                new CribProtocol.TrialResponse(
                                true,
                                5L,
                                List.of("O1"),
                                true,
                                true,
                                false,
                                false,
                                null,
                                null,
                                new CribProtocol.TrialSummary(1, 1, 0, 0, 0, 0),
                                List.of())
                        .withProbes(rep4);
        String text = CribProtocol.formatText(fakeResp);
        Assertions.assertTrue(text.contains("1 already covered, 0 not covered"), text);
        Assertions.assertTrue(
                text.contains("baseline: babble-tests/src/test/batest/** (12 files, cached)"),
                text);
        Assertions.assertTrue(text.contains("[ALREADY COVERED]"), text);
        Assertions.assertTrue(text.contains("case 1 (baseline)"), text);
    }

    @Test
    public void baselineGlobMatchingSecurityAndFingerprinting(@TempDir Path root) throws Exception {
        Path a = root.resolve("suite/types/a.batest.md");
        Path b = root.resolve("suite/compiler/b.batest.md");
        Path top = root.resolve("suite/top.batest.md");
        Path jail = root.resolve("suite/jailbreaks/escape.batest.md");
        Path ignored = root.resolve("suite/types/notes.md");
        Files.createDirectories(a.getParent());
        Files.createDirectories(b.getParent());
        Files.createDirectories(jail.getParent());
        Files.writeString(a, "# a\n");
        Files.writeString(b, "# b\n");
        Files.writeString(top, "# top\n");
        Files.writeString(jail, "# jail\n");
        Files.writeString(ignored, "# notes\n");

        // Standard recursive glob excludes jailbreaks/ and non-.batest.md files.
        CribProbeBaseline.FileMatch all = CribProbeBaseline.matchFiles(root, "suite/**");
        Assertions.assertEquals(
                List.of(
                        "suite/compiler/b.batest.md",
                        "suite/top.batest.md",
                        "suite/types/a.batest.md"),
                all.files().stream().map(CribProbeBaseline.MatchedFile::relativePath).toList());

        // "**/" matches zero or more intermediate directories.
        CribProbeBaseline.FileMatch starStarSlash =
                CribProbeBaseline.matchFiles(root, "suite/**/*.batest.md");
        Assertions.assertEquals(all.files().size(), starStarSlash.files().size());

        // Directory shorthand expands to dir/**.
        CribProbeBaseline.FileMatch dirShort = CribProbeBaseline.matchFiles(root, "suite");
        Assertions.assertEquals(all.files().size(), dirShort.files().size());

        // Multi-directory brace glob.
        CribProbeBaseline.FileMatch brace =
                CribProbeBaseline.matchFiles(root, "suite/{types,compiler}/*.batest.md");
        Assertions.assertEquals(
                List.of("suite/compiler/b.batest.md", "suite/types/a.batest.md"),
                brace.files().stream().map(CribProbeBaseline.MatchedFile::relativePath).toList());

        // Explicitly naming jailbreaks includes them.
        CribProbeBaseline.FileMatch jailMatch =
                CribProbeBaseline.matchFiles(root, "suite/jailbreaks/*.batest.md");
        Assertions.assertEquals(
                List.of("suite/jailbreaks/escape.batest.md"),
                jailMatch.files().stream()
                        .map(CribProbeBaseline.MatchedFile::relativePath)
                        .toList());

        // Fingerprint changes when a matched file changes.
        String fpBefore = all.fingerprint();
        Files.writeString(a, "# a modified content\n");
        String fpAfter = CribProbeBaseline.matchFiles(root, "suite/**").fingerprint();
        Assertions.assertNotEquals(fpBefore, fpAfter);

        // Security & validation rejections.
        for (String bad :
                List.of("", "  ", "/etc/**", "../suite/**", "suite/../suite/**", "missing/**")) {
            Assertions.assertThrows(
                    IllegalArgumentException.class,
                    () -> CribProbeBaseline.matchFiles(root, bad),
                    bad);
        }

        // Symlink pointing outside --root is rejected/ignored.
        Path outside = Files.createTempFile("crib-outside-", ".batest.md");
        try {
            Files.writeString(outside, "# outside\n");
            Path link = root.resolve("suite/types/escape_link.batest.md");
            Files.createSymbolicLink(link, outside);
            CribProbeBaseline.FileMatch afterLink = CribProbeBaseline.matchFiles(root, "suite/**");
            Assertions.assertFalse(
                    afterLink.files().stream()
                            .anyMatch(f -> f.relativePath().contains("escape_link")));
            Assertions.assertThrows(
                    IllegalArgumentException.class,
                    () -> CribProbeBaseline.matchFiles(root, "suite/types/escape_link.batest.md"));
        } finally {
            Files.deleteIfExists(outside);
        }
    }

    @Test
    public void cliParsesRootAndRejectsNonExistentRoot(@TempDir Path dir) {
        CribConfig cfg = CribCli.parseArgs(new String[] {"--root", dir.toString()});
        Assertions.assertNotNull(cfg);
        Assertions.assertEquals(dir.toAbsolutePath().normalize(), cfg.root());

        Path missing = dir.resolve("does_not_exist");
        Assertions.assertThrows(
                IllegalArgumentException.class,
                () -> CribCli.parseArgs(new String[] {"--root", missing.toString()}));
    }
}
