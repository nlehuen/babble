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

    /** Builds the probe report of a probed trial. */
    static CribProtocol.ProbeReport build(
            List<CribProbeResolver.ResolvedProbe> probes,
            CribWorkerPool.ProbedOutcome outcome,
            CribDebugSession.ProbeRun run,
            boolean confirmedFresh) {
        CribProtocol.Begun begun = outcome.begun();
        boolean commitReady = begun == null || begun.commitReady();
        List<String> violations = begun == null ? List.of() : begun.budgetViolations();
        String failure = run == null ? "the trial ended before its windows ran" : run.failure();

        List<CribProtocol.ProbeResult> results = new ArrayList<>(probes.size());
        for (CribProbeResolver.ResolvedProbe probe : probes) {
            results.add(result(probe, run));
        }
        return new CribProtocol.ProbeReport(
                commitReady, violations, failure != null, failure, confirmedFresh, results);
    }

    private static CribProtocol.ProbeResult result(
            CribProbeResolver.ResolvedProbe probe, CribDebugSession.ProbeRun run) {
        CoverageScopes.Scope scope = probe.scope();
        int p = probe.index();
        if (probe.spec().kind() != CribProbeSpec.Kind.BRANCH) {
            Map<Integer, Set<String>> reach =
                    run != null && p < run.reachedIn().size() ? run.reachedIn().get(p) : Map.of();
            return new CribProtocol.ProbeResult(
                    probe.location(),
                    scope.label(),
                    credits(scope, reach),
                    copy(reach),
                    probe.onceOnly(),
                    List.of());
        }
        List<CribDebugSession.Arm> arms =
                run != null && p < run.arms().size() ? run.arms().get(p) : List.of();
        List<CribProtocol.ArmResult> armResults = new ArrayList<>(arms.size());
        Map<Integer, Set<String>> union = new TreeMap<>();
        int credited = 0;
        for (CribDebugSession.Arm arm : arms) {
            boolean armCredited = credits(scope, arm.reachedIn());
            if (armCredited) {
                credited++;
            }
            boolean exhausted = !arm.exhaustedIn().isEmpty() && arm.reachedIn().isEmpty();
            armResults.add(
                    new CribProtocol.ArmResult(
                            arm.name(),
                            arm.site(),
                            arm.bci(),
                            copy(arm.reachedIn()),
                            armCredited,
                            exhausted));
            arm.reachedIn()
                    .forEach((k, v) -> union.computeIfAbsent(k, x -> new TreeSet<>()).addAll(v));
        }
        String credit =
                arms.isEmpty() || credited == 0
                        ? "none"
                        : (credited == arms.size() ? "all" : "partial");
        return new CribProtocol.ProbeResult(
                probe.location(), scope.label(), credit, copy(union), probe.onceOnly(), armResults);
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
     * Merges a fresh worker's run into the first one ({@code BIP041-D15}) : a location reached by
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
