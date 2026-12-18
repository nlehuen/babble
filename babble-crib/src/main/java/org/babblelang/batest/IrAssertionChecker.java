package org.babblelang.batest;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.babblelang.ir.IrSnapshot;

/**
 * Compares {@link BatestFile.IrExpectation} blocks with the full canonical text of captured {@link
 * IrSnapshot}s ({@code BIP029-D4}, {@code BIP029-D8}, {@code BIP029-I2}).
 */
public final class IrAssertionChecker {

    public record IrMismatch(
            BatestFile.IrExpectation expectation, String actualCanonical, String message) {}

    private IrAssertionChecker() {}

    /**
     * Checks all IR expectations applicable to {@code activeOptLevel} against the full canonical
     * text of their target. Returns an empty list on success.
     */
    public static List<IrMismatch> checkAll(
            List<BatestFile.IrExpectation> expectations,
            List<IrSnapshot> capturedSnapshots,
            int activeOptLevel) {
        List<IrMismatch> mismatches = new ArrayList<>();
        boolean hasWatSnapshots =
                capturedSnapshots.stream().anyMatch(s -> s.tier() == org.babblelang.ir.IrTier.WAT);
        for (BatestFile.IrExpectation exp : expectations) {
            if (!exp.appliesTo(activeOptLevel)) {
                continue;
            }
            if (exp.tier() == org.babblelang.ir.IrTier.WAT && !hasWatSnapshots) {
                continue;
            }
            for (String st : exp.stages()) {
                IrSnapshot snap = findLatestSnapshot(capturedSnapshots, exp, activeOptLevel, st);
                if (snap == null) {
                    mismatches.add(
                            new IrMismatch(
                                    exp,
                                    null,
                                    "No "
                                            + exp.tier().label().toUpperCase(java.util.Locale.ROOT)
                                            + " snapshot captured for ["
                                            + exp.describe()
                                            + " (stage="
                                            + st
                                            + ")]"));
                    continue;
                }
                String actual;
                try {
                    actual = snap.ir().printCanonical(exp.target()).stripTrailing();
                } catch (IllegalArgumentException e) {
                    mismatches.add(
                            new IrMismatch(
                                    exp,
                                    null,
                                    "Target resolution failed for ["
                                            + exp.describe()
                                            + " (stage="
                                            + st
                                            + ")]: "
                                            + e.getMessage()));
                    continue;
                }
                String expected = exp.expected().stripTrailing();
                if (!expected.equals(actual)) {
                    mismatches.add(
                            new IrMismatch(
                                    exp,
                                    actual,
                                    "IR mismatch for ["
                                            + exp.describe()
                                            + "] (stage="
                                            + st
                                            + ")\n--- expected ---\n"
                                            + expected
                                            + "\n--- actual ---\n"
                                            + actual));
                }
            }
        }
        return mismatches;
    }

    private static IrSnapshot findLatestSnapshot(
            List<IrSnapshot> snapshots,
            BatestFile.IrExpectation exp,
            int activeOptLevel,
            String stage) {
        IrSnapshot found = null;
        for (IrSnapshot s : snapshots) {
            if (s.tier() == exp.tier()
                    && s.optLevel() == activeOptLevel
                    && s.stage().equals(stage)
                    && Objects.equals(s.moduleKey(), exp.modulePath())) {
                found = s;
            }
        }
        return found;
    }
}
