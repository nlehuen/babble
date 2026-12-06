package org.babblelang.tests.batest;

import java.util.List;
import java.util.Set;
import org.babblelang.batest.BatestFile;
import org.babblelang.batest.BatestParser;
import org.babblelang.batest.BatestRunner;
import org.babblelang.batest.HirEquivalenceChecker;
import org.babblelang.engine.BabbleScriptEngine.Mode;
import org.babblelang.ir.IrTarget;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Parsing and checking of {@code ;; babble equivalent} blocks ({@code BIP029-D12}): the passing
 * specs live in {@code babble-tests/src/test/batest/compiler/babble_equivalent_blocks.batest.md};
 * this class covers what a passing spec cannot show, the rejected blocks and the detected
 * mismatches.
 */
public class BatestEquivalenceTestCase {

    private static String spec(String code, String equivalent, String directive) {
        return "## Case\n\n```babble\n"
                + code
                + "\n```\n\n```babble\n;; babble "
                + directive
                + "\n"
                + equivalent
                + "\n```\n";
    }

    private static BatestFile parse(String md) {
        return BatestParser.parseString(md, "eq.batest.md");
    }

    private static IllegalArgumentException parseError(String md, String name) {
        return Assertions.assertThrows(
                IllegalArgumentException.class, () -> BatestParser.parseString(md, name));
    }

    private static List<String> check(String md, Mode mode, Integer opt) {
        BatestFile file = parse(md);
        BatestFile.BatestCase c = file.cases().get(0);
        return HirEquivalenceChecker.checkAll(BatestRunner.runWithIr(file, c, mode, opt));
    }

    @Test
    public void testDefaultsToO2AndModule() {
        BatestFile file =
                parse(
                        spec(
                                "def f = fn (): int -> (1 + 2)",
                                "def f = fn (): int -> (3)",
                                "equivalent"));
        BatestFile.BatestCase c = file.cases().get(0);
        Assertions.assertEquals(List.of("def f = fn (): int -> (1 + 2)"), c.inputs());
        BatestFile.Equivalence eq = c.equivalences().get(0);
        Assertions.assertEquals("def f = fn (): int -> (3)", eq.code());
        Assertions.assertEquals(Set.of(2), eq.optLevels());
        Assertions.assertEquals(List.of(new IrTarget.Module()), eq.targets());
        Assertions.assertEquals(7, eq.headerLine());
        Assertions.assertEquals("babble equivalent -O2 module (line 7)", eq.describe());
    }

    @Test
    public void testExplicitLevelsTargetsAndLarge() {
        BatestFile.Equivalence eq =
                parse(
                                spec(
                                        "def f = fn (): int -> (1)",
                                        "def f = fn (): int -> (1)",
                                        "equivalent -O0,-O1 fn=f top-level large=\"why not\""))
                        .cases()
                        .get(0)
                        .equivalences()
                        .get(0);
        Assertions.assertEquals(Set.of(0, 1), eq.optLevels());
        Assertions.assertEquals(
                List.of(new IrTarget.Fn("f"), new IrTarget.TopLevel()), eq.targets());
    }

    @Test
    public void testRejectedDirectives() {
        String code = "def f = fn (): int -> (1)";
        for (String[] bad :
                new String[][] {
                    {"equivalent fast", "unexpected token 'fast'"},
                    {"equivalent large", "unexpected token 'large'"},
                    {"equivalent -O1 -O2", "duplicate optimization level specifier '-O2'"},
                    {"equivalent -O1,-O1", "duplicate optimization level in '-O1,-O1'"},
                    {"equivalent fn=f fn=f", "duplicate target 'fn=f'"},
                    {"equivalent module fn=f", "'module' already covers every other target"},
                    {"equivalent equivalent", "unexpected token 'equivalent'"},
                }) {
            IllegalArgumentException e = parseError(spec(code, code, bad[0]), "eq.batest.md");
            Assertions.assertTrue(e.getMessage().contains(bad[1]), bad[0] + ": " + e.getMessage());
        }
        Assertions.assertTrue(
                parseError(spec(code, "", "equivalent"), "eq.batest.md")
                        .getMessage()
                        .contains("empty 'babble equivalent' block"));
        Assertions.assertTrue(
                parseError(spec(code, "x".repeat(400), "equivalent"), "eq.batest.md")
                        .getMessage()
                        .contains("'babble equivalent' block exceeds 400 code characters"));
        String session =
                "## Case\n\n```babble\n;; babble session\ndef x = 1\n```\n\n"
                        + "```babble\n;; babble equivalent\ndef x = 1\n```\n";
        Assertions.assertTrue(
                parseError(session, "eq.batest.md")
                        .getMessage()
                        .contains("not supported on 'babble session' cases"));
    }

    @Test
    public void testEquivalencesCountAsCompilerHirAssertions() {
        String code = "def f = fn (): int -> (1)";
        Assertions.assertEquals(
                1,
                BatestParser.parseString(
                                spec(code, code, "equivalent -O0,-O1,-O2"), "compiler/eq.batest.md")
                        .cases()
                        .size());
        IllegalArgumentException e =
                parseError(spec(code, code, "equivalent"), "compiler/eq.batest.md");
        Assertions.assertTrue(
                e.getMessage().contains("missing required IR assertion(s): hir -O0, hir -O1"),
                e.getMessage());
    }

    @Test
    public void testMatchingEquivalenceHoldsAtItsLevelOnly() {
        String md =
                spec(
                        "def f = fn (x: int): int -> (x + 2 * 3)\nassert(f(1) == 7)",
                        "def f = fn (x: int): int -> (x + 6)\nassert(f(1) == 7)",
                        "equivalent -O1");
        Assertions.assertEquals(List.of(), check(md, Mode.COMPILE, 1));
        Assertions.assertEquals(List.of(), check(md, Mode.INTERPRET, null));
        // At -O0, where the block does not apply, only the behaviour is compared.
        Assertions.assertEquals(List.of(), check(md, Mode.COMPILE, 0));
    }

    @Test
    public void testHirMismatchIsReported() {
        String md =
                spec(
                        "def f = fn (x: int): int -> (x + 2 * 3)",
                        "def f = fn (x: int): int -> (x + 6)",
                        "equivalent -O0 fn=f");
        List<String> mismatches = check(md, Mode.COMPILE, 0);
        Assertions.assertEquals(1, mismatches.size(), mismatches.toString());
        String m = mismatches.get(0);
        Assertions.assertTrue(
                m.startsWith("[babble equivalent -O0 fn=f (line 7)] HIR differs at -O0 for fn=f"),
                m);
        Assertions.assertTrue(m.contains("--- equivalent ---\nfn f (x:int)"), m);
        Assertions.assertTrue(m.contains("(+:int var(x) 6:int)"), m);
        Assertions.assertTrue(m.contains("(*:int 2:int 3:int)"), m);
    }

    @Test
    public void testLocalsAreRenamedButParametersAreNot() {
        String locals =
                spec(
                        "def f = fn (x: int): int -> (\n    def a = x + 1\n    a * a\n)",
                        "def f = fn (x: int): int -> (\n    def b = x + 1\n    b * b\n)",
                        "equivalent -O0");
        Assertions.assertEquals(List.of(), check(locals, Mode.COMPILE, 0));
        String params =
                spec(
                        "def f = fn (x: int): int -> (x + 1)",
                        "def f = fn (y: int): int -> (y + 1)",
                        "equivalent -O0");
        List<String> mismatches = check(params, Mode.COMPILE, 0);
        Assertions.assertEquals(1, mismatches.size(), mismatches.toString());
        Assertions.assertTrue(mismatches.get(0).contains("fn f (y:int)"), mismatches.get(0));
    }

    @Test
    public void testExportsAreCompared() {
        String md = spec("export def a = 1", "def a = 1", "equivalent -O0");
        List<String> mismatches = check(md, Mode.COMPILE, 0);
        Assertions.assertEquals(
                List.of(
                        "[babble equivalent -O0 module (line 7)] exports differ: equivalent [],"
                                + " case [a]"),
                mismatches);
    }

    @Test
    public void testBehaviouralMismatchIsReportedInEveryMode() {
        String md =
                spec(
                        "def f = fn (x: int): int -> (x + 1)\nprintln(f(1))",
                        "def f = fn (x: int): int -> (x + 2)\nprintln(f(1))",
                        "equivalent");
        for (Mode mode : List.of(Mode.INTERPRET, Mode.COMPILE)) {
            List<String> mismatches = check(md, mode, mode == Mode.COMPILE ? 2 : null);
            Assertions.assertEquals(
                    List.of(
                            "[babble equivalent -O2 module (line 8)] equivalent program behaves"
                                    + " differently, stdout: equivalent <3>, case <2>"),
                    mismatches,
                    mode.toString());
        }
        String failing =
                spec(
                        "def x = 1 // 0",
                        "def x: int = throw java.lang.Exception(\"no\")",
                        "equivalent");
        List<String> errors = check(failing, Mode.INTERPRET, null);
        Assertions.assertEquals(1, errors.size(), errors.toString());
        Assertions.assertTrue(
                errors.get(0).contains("error: equivalent <java.lang.Exception: no>, case <"),
                errors.get(0));
    }
}
