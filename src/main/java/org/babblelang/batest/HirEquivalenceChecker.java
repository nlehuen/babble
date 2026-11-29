package org.babblelang.batest;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.babblelang.ir.IrSnapshot;
import org.babblelang.ir.IrTarget;
import org.babblelang.ir.IrTier;
import org.babblelang.ir.hir.HirCanonicalPrinter;
import org.babblelang.ir.hir.HirModule;

/**
 * Checks the {@code ;; babble equivalent} blocks of a case ({@code BIP029-D12}) against the run of
 * the case: in every JVM mode each equivalent program must print the same output and fail with the
 * same error as the case (warnings may differ: an optimization often removes the very code a
 * warning is about), and at each of its optimization levels its final canonical HIR must equal the
 * case's on every target, up to the renaming of local variables ({@link
 * HirCanonicalPrinter#printAlphaNormalized}), with the same exports.
 */
public final class HirEquivalenceChecker {
    private HirEquivalenceChecker() {}

    /** Returns one message per mismatch: empty when every equivalence holds. */
    public static List<String> checkAll(BatestRunner.RunResult run) {
        List<String> mismatches = new ArrayList<>();
        BatestRunner.CaseOutcome caseOutcome = run.outcome();
        for (BatestRunner.EquivalentRun eqRun : run.equivalentRuns()) {
            BatestFile.Equivalence eq = eqRun.equivalence();
            String behaviour = compareOutcomes(caseOutcome, eqRun.outcome());
            if (behaviour != null) {
                mismatches.add("[" + eq.describe() + "] " + behaviour);
                continue;
            }
            if (!run.compiledMode() || !eq.appliesTo(run.activeOptLevel())) {
                continue;
            }
            int opt = run.activeOptLevel();
            HirModule caseHir = finalHir(run.capturedIr(), opt);
            HirModule eqHir = finalHir(eqRun.capturedIr(), opt);
            if (caseHir == null || eqHir == null) {
                mismatches.add(
                        "["
                                + eq.describe()
                                + "] no final HIR captured at -O"
                                + opt
                                + " for the "
                                + (caseHir == null ? "case" : "equivalent program"));
                continue;
            }
            for (IrTarget target : eq.targets()) {
                String expected = print(eqHir, target);
                String actual = print(caseHir, target);
                if (!expected.equals(actual)) {
                    mismatches.add(
                            "["
                                    + eq.describe()
                                    + "] HIR differs at -O"
                                    + opt
                                    + " for "
                                    + target.format()
                                    + " (locals renamed by first occurrence)\n--- equivalent ---\n"
                                    + expected
                                    + "\n--- case ---\n"
                                    + actual);
                }
            }
            String[] caseExports = caseHir.exports();
            String[] eqExports = eqHir.exports();
            if (!Arrays.equals(caseExports, eqExports)) {
                mismatches.add(
                        "["
                                + eq.describe()
                                + "] exports differ: equivalent "
                                + Arrays.toString(eqExports)
                                + ", case "
                                + Arrays.toString(caseExports));
            }
        }
        return mismatches;
    }

    private static String compareOutcomes(
            BatestRunner.CaseOutcome caseOutcome, BatestRunner.CaseOutcome eqOutcome) {
        if (eqOutcome.kind() == BatestRunner.Kind.INTERNAL_CRASH) {
            return "equivalent program crashed: " + eqOutcome.text();
        }
        List<String> diffs = new ArrayList<>();
        if (eqOutcome.kind() != caseOutcome.kind()
                || !java.util.Objects.equals(eqOutcome.error(), caseOutcome.error())) {
            diffs.add(
                    "error: equivalent <"
                            + describeError(eqOutcome)
                            + ">, case <"
                            + describeError(caseOutcome)
                            + ">");
        }
        if (!eqOutcome.stdout().equals(caseOutcome.stdout())) {
            diffs.add(
                    "stdout: equivalent <"
                            + eqOutcome.stdout()
                            + ">, case <"
                            + caseOutcome.stdout()
                            + ">");
        }
        return diffs.isEmpty()
                ? null
                : "equivalent program behaves differently, " + String.join("; ", diffs);
    }

    private static String describeError(BatestRunner.CaseOutcome outcome) {
        return outcome.kind() == BatestRunner.Kind.OK ? "none" : outcome.error();
    }

    private static String print(HirModule module, IrTarget target) {
        try {
            return HirCanonicalPrinter.printAlphaNormalized(module, target).stripTrailing();
        } catch (IllegalArgumentException e) {
            return "<" + e.getMessage() + ">";
        }
    }

    private static HirModule finalHir(List<IrSnapshot> snapshots, int optLevel) {
        HirModule found = null;
        for (IrSnapshot s : snapshots) {
            if (s.tier() == IrTier.HIR
                    && s.optLevel() == optLevel
                    && IrSnapshot.STAGE_FINAL.equals(s.stage())
                    && s.moduleKey() == null
                    && s.ir() instanceof HirModule hir) {
                found = hir;
            }
        }
        return found;
    }
}
