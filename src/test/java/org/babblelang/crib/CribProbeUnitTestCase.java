package org.babblelang.crib;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.babblelang.batest.CoverageScopes;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/** Unit tests of probe parsing, gate credit and bytecode decoding ({@code BIP041-I5}). */
public class CribProbeUnitTestCase {

    @Test
    public void probeLocationsParse() {
        CribProbeSpec line = CribProbeSpec.parse("org/babblelang/opt/HirPurity:840");
        Assertions.assertEquals(CribProbeSpec.Kind.LINE, line.kind());
        Assertions.assertEquals("org.babblelang.opt.HirPurity", line.className());
        Assertions.assertEquals(840, line.line());

        CribProbeSpec file = CribProbeSpec.parse("HirPurity.java:12");
        Assertions.assertNull(file.className());
        Assertions.assertEquals("HirPurity.java", file.sourceFile());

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
        Assertions.assertFalse(CoverageScopes.Scope.COMPILER.credits("O1"));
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
                        CribProbeSpec.parse("org.babblelang.opt.HirPurity:3:br"),
                        "org.babblelang.opt.HirPurity",
                        List.of("org.babblelang.opt.HirPurity"),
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
        CribProbeSpec display = CribProbeSpec.parse("babble.std.text.ba:30");
        Assertions.assertEquals("babble.std.text.ba", display.className());
        Assertions.assertNull(display.sourceFile());
        Assertions.assertEquals(30, display.line());

        CribProbeSpec shortBa = CribProbeSpec.parse("text.ba:31:br");
        Assertions.assertNull(shortBa.className());
        Assertions.assertEquals("text.ba", shortBa.sourceFile());
        Assertions.assertEquals(CribProbeSpec.Kind.BRANCH, shortBa.kind());

        CribProbeSpec relBa = CribProbeSpec.parse("std/internal/fdlibm_exp.ba:7");
        Assertions.assertEquals("std/internal/fdlibm_exp.ba", relBa.sourceFile());

        CribProbeResolver resolver = new CribProbeResolver();
        List<CribProbeResolver.ResolvedProbe> resolved =
                resolver.resolveAll(
                        List.of(
                                "babble.std.text.ba:30",
                                "text.ba:31:br",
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
                () -> resolver.resolveAll(List.of("babble.std.text.ba:30:br")));
    }
}
