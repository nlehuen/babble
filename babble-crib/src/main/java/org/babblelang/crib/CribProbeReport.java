package org.babblelang.crib;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.babblelang.batest.CoverageScopes;

/**
 * Turns what a trial's probes observed into the gate-credit answer of {@code POST /crib} ({@code
 * BIP041-D14}–{@code D17}).
 */
final class CribProbeReport {

    private CribProbeReport() {}

    /** Builds the probe report of a probed trial without a suite baseline. */
    static CribProtocol.ProbeReport build(
            List<CribProbeResolver.ResolvedProbe> probes,
            CribWorkerPool.ProbedOutcome outcome,
            CribDebugSession.ProbeRun run,
            boolean confirmedFresh) {
        return build(probes, outcome, run, null, confirmedFresh);
    }

    /**
     * Builds the probe report of a probed trial, optionally adjusting branch credit and marking
     * already-covered targets against a suite {@code baseline} ({@code BIP041-I6}).
     */
    static CribProtocol.ProbeReport build(
            List<CribProbeResolver.ResolvedProbe> probes,
            CribWorkerPool.ProbedOutcome outcome,
            CribDebugSession.ProbeRun run,
            CribProbeBaseline.BaselineSnapshot baseline,
            boolean confirmedFresh) {
        CribProtocol.Begun begun = outcome.begun();
        boolean commitReady = begun == null || begun.commitReady();
        List<String> violations = begun == null ? List.of() : begun.budgetViolations();
        String failure = run == null ? "the trial ended before its windows ran" : run.failure();
        if (failure == null && baseline != null && baseline.failure() != null) {
            failure = baseline.failure();
        }

        List<CribProtocol.ProbeResult> results = new ArrayList<>(probes.size());
        for (CribProbeResolver.ResolvedProbe probe : probes) {
            CribProbeBaseline.ProbeBaseline pb =
                    baseline != null && baseline.failure() == null
                            ? baseline.byLocation().get(probe.location())
                            : null;
            results.add(result(probe, run, pb));
        }
        if (baseline != null) {
            return new CribProtocol.ProbeReport(
                    commitReady,
                    violations,
                    failure != null,
                    failure,
                    confirmedFresh,
                    results,
                    baseline.glob(),
                    baseline.fileCount(),
                    baseline.elapsedMs(),
                    baseline.cached());
        }
        return new CribProtocol.ProbeReport(
                commitReady, violations, failure != null, failure, confirmedFresh, results);
    }

    private static CribProtocol.ProbeResult result(
            CribProbeResolver.ResolvedProbe probe,
            CribDebugSession.ProbeRun run,
            CribProbeBaseline.ProbeBaseline baseline) {
        CoverageScopes.Scope scope = probe.scope();
        int p = probe.index();
        if (probe.spec().kind() != CribProbeSpec.Kind.BRANCH) {
            Map<Integer, Set<String>> reach =
                    run != null && p < run.reachedIn().size() ? run.reachedIn().get(p) : Map.of();
            boolean baseReached = baseline != null && baseline.reached();
            boolean credited = !baseReached && credits(scope, reach);
            return new CribProtocol.ProbeResult(
                    probe.location(),
                    scope.label(),
                    credited,
                    copy(reach),
                    probe.onceOnly(),
                    List.of(),
                    0,
                    0,
                    baseReached);
        }
        List<CribDebugSession.Arm> arms =
                run != null && p < run.arms().size() ? run.arms().get(p) : List.of();
        List<CribProbeBaseline.ArmBaseline> baseArms =
                baseline != null ? baseline.arms() : List.of();

        // If a dynamic stdlib probe was loaded by the baseline but not by the candidate trial,
        // synthesize unreached arms from the baseline so missed counts and (baseline) markers show.
        if (arms.isEmpty() && !baseArms.isEmpty()) {
            List<CribProtocol.ArmResult> armResults = new ArrayList<>(baseArms.size());
            int missedTotal = 0;
            for (CribProbeBaseline.ArmBaseline ba : baseArms) {
                if (!ba.reached()) {
                    missedTotal++;
                }
                armResults.add(
                        new CribProtocol.ArmResult(
                                ba.name(),
                                ba.site(),
                                ba.bci(),
                                Map.of(),
                                false,
                                false,
                                ba.reached()));
            }
            boolean alreadyCovered = !armResults.isEmpty() && missedTotal == 0;
            return new CribProtocol.ProbeResult(
                    probe.location(),
                    scope.label(),
                    "none",
                    Map.of(),
                    probe.onceOnly(),
                    armResults,
                    0,
                    missedTotal,
                    alreadyCovered);
        }

        List<CribProtocol.ArmResult> armResults = new ArrayList<>(arms.size());
        Map<Integer, Set<String>> union = new TreeMap<>();
        int missedTotal = 0;
        int missedCredited = 0;
        for (int a = 0; a < arms.size(); a++) {
            CribDebugSession.Arm arm = arms.get(a);
            CribProbeBaseline.ArmBaseline baseArm = matchBaselineArm(baseArms, a, arm);
            boolean armBaseReached = baseArm != null && baseArm.reached();
            boolean armCredited = !armBaseReached && credits(scope, arm.reachedIn());
            if (!armBaseReached) {
                missedTotal++;
                if (armCredited) {
                    missedCredited++;
                }
            }
            boolean exhausted = !arm.exhaustedIn().isEmpty() && arm.reachedIn().isEmpty();
            armResults.add(
                    new CribProtocol.ArmResult(
                            arm.name(),
                            arm.site(),
                            arm.bci(),
                            copy(arm.reachedIn()),
                            armCredited,
                            exhausted,
                            armBaseReached));
            arm.reachedIn()
                    .forEach((k, v) -> union.computeIfAbsent(k, x -> new TreeSet<>()).addAll(v));
        }
        boolean alreadyCovered = baseline != null && !armResults.isEmpty() && missedTotal == 0;
        String credit =
                missedTotal == 0 || missedCredited == 0
                        ? "none"
                        : (missedCredited == missedTotal ? "all" : "partial");
        return new CribProtocol.ProbeResult(
                probe.location(),
                scope.label(),
                credit,
                copy(union),
                probe.onceOnly(),
                armResults,
                missedCredited,
                missedTotal,
                alreadyCovered);
    }

    private static CribProbeBaseline.ArmBaseline matchBaselineArm(
            List<CribProbeBaseline.ArmBaseline> baseArms, int index, CribDebugSession.Arm arm) {
        if (baseArms.isEmpty()) {
            return null;
        }
        if (index < baseArms.size()) {
            CribProbeBaseline.ArmBaseline candidate = baseArms.get(index);
            if (candidate.name().equals(arm.name())
                    && candidate.site() == arm.site()
                    && candidate.bci() == arm.bci()) {
                return candidate;
            }
        }
        for (CribProbeBaseline.ArmBaseline candidate : baseArms) {
            if (candidate.name().equals(arm.name())
                    && candidate.site() == arm.site()
                    && candidate.bci() == arm.bci()) {
                return candidate;
            }
        }
        return null;
    }

    private static boolean credits(CoverageScopes.Scope scope, Map<Integer, Set<String>> reach) {
        for (Set<String> modes : reach.values()) {
            for (String mode : modes) {
                if (scope.credits(mode)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Map<Integer, List<String>> copy(Map<Integer, Set<String>> reach) {
        Map<Integer, List<String>> out = new TreeMap<>();
        reach.forEach((k, v) -> out.put(k, List.copyOf(v)));
        return out;
    }

    /**
     * Merges a fresh worker's run into the first one ({@code BIP041-D15}): a location reached by
     * either run is reached, and a branch's arms are the union of both runs'.
     */
    static CribDebugSession.ProbeRun merge(
            CribDebugSession.ProbeRun first, CribDebugSession.ProbeRun fresh) {
        if (first == null) {
            return fresh;
        }
        if (fresh == null) {
            return first;
        }
        List<Map<Integer, Set<String>>> reached = new ArrayList<>();
        int n = Math.max(first.reachedIn().size(), fresh.reachedIn().size());
        for (int i = 0; i < n; i++) {
            reached.add(union(at(first.reachedIn(), i), at(fresh.reachedIn(), i)));
        }
        List<List<CribDebugSession.Arm>> arms = new ArrayList<>();
        int m = Math.max(first.arms().size(), fresh.arms().size());
        for (int i = 0; i < m; i++) {
            List<CribDebugSession.Arm> a =
                    i < first.arms().size() ? first.arms().get(i) : List.of();
            List<CribDebugSession.Arm> b =
                    i < fresh.arms().size() ? fresh.arms().get(i) : List.of();
            if (a.size() != b.size()) {
                arms.add(a.isEmpty() ? b : a);
                continue;
            }
            List<CribDebugSession.Arm> merged = new ArrayList<>(a.size());
            for (int k = 0; k < a.size(); k++) {
                CribDebugSession.Arm x = a.get(k);
                CribDebugSession.Arm y = b.get(k);
                merged.add(
                        new CribDebugSession.Arm(
                                x.name(),
                                x.site(),
                                x.bci(),
                                union(x.reachedIn(), y.reachedIn()),
                                union(x.exhaustedIn(), y.exhaustedIn())));
            }
            arms.add(merged);
        }
        String failure = first.failure() != null ? first.failure() : fresh.failure();
        return new CribDebugSession.ProbeRun(reached, arms, failure);
    }

    private static Map<Integer, Set<String>> at(List<Map<Integer, Set<String>>> list, int i) {
        return i < list.size() ? list.get(i) : Map.of();
    }

    private static Map<Integer, Set<String>> union(
            Map<Integer, Set<String>> a, Map<Integer, Set<String>> b) {
        Map<Integer, Set<String>> out = new TreeMap<>();
        a.forEach((k, v) -> out.computeIfAbsent(k, x -> new TreeSet<>()).addAll(v));
        b.forEach((k, v) -> out.computeIfAbsent(k, x -> new TreeSet<>()).addAll(v));
        return out;
    }
}
