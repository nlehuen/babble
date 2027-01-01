package org.babblelang.tests.escape;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.babblelang.batest.BatestRunner;
import org.babblelang.tests.escape.EscapeOracle.ModeObservation;
import org.babblelang.tests.escape.EscapeOracle.Probe;
import org.babblelang.tests.escape.EscapeOracle.Verdict;
import org.babblelang.tests.escape.EscapeOracle.Violation;
import org.babblelang.tests.escape.EscapeSeverity.Surface;

/**
 * Runs the cases of Layers 2 and 3 ({@code BIP032} §7.3–§7.5), groups the failures that look alike
 * and minimizes one of each. Case {@code index} of a layer depends only on the seed, the layer and
 * the index.
 */
final class EscapeFuzzer {

    /** A family of generated cases. */
    enum Layer {
        PROGRAM(Surface.OPT),
        CORPUS(Surface.OPT),
        CONTRACT(Surface.EFFECTS),
        ATTACK_TYPES(Surface.TYPES),
        ATTACK_EFFECTS(Surface.EFFECTS),
        ATTACK_OWNERSHIP(Surface.OWNERSHIP),
        ATTACK_INTEROP(Surface.INTEROP),
        ATTACK_VERIFIERS(Surface.VERIFIERS);

        private final Surface surface;

        Layer(Surface surface) {
            this.surface = surface;
        }

        Surface surface() {
            return surface;
        }

        String id() {
            return name().toLowerCase(java.util.Locale.ROOT).replace('_', '-');
        }

        static Layer parse(String id) {
            return valueOf(id.toUpperCase(java.util.Locale.ROOT).replace('-', '_'));
        }

        static List<Layer> of(Set<Surface> surfaces) {
            List<Layer> out = new ArrayList<>();
            for (Layer l : values()) {
                if (surfaces.contains(l.surface)) {
                    out.add(l);
                }
            }
            return out;
        }
    }

    /** A failure, with the smallest program found for it. */
    record Finding(Layer layer, long index, String signature, Violation violation, Probe smallest) {
        String replay(long seed) {
            return "-Descape.seed=" + seed + " -Descape.case=" + layer.id() + ":" + index;
        }
    }

    /** Counts per layer. */
    record Tally(AtomicLong started, AtomicLong generated, AtomicLong accepted, AtomicLong nanos) {
        Tally() {
            this(new AtomicLong(), new AtomicLong(), new AtomicLong(), new AtomicLong());
        }
    }

    private final EscapeConfig config;
    private final Function<EscapeConfig, EscapeOracle> oracles;
    private final EscapeOracle oracle;
    private final AtomicReference<CorpusEmiMutator> corpus = new AtomicReference<>();
    private final Map<Layer, Tally> tallies = new java.util.EnumMap<>(Layer.class);
    private final Map<String, Finding> findings = new TreeMap<>();
    private final Map<String, Long> occurrences = new TreeMap<>();

    EscapeFuzzer(EscapeConfig config) {
        this(config, EscapeOracle::new);
    }

    /** With another oracle, such as one that reports an injected bug. */
    EscapeFuzzer(EscapeConfig config, Function<EscapeConfig, EscapeOracle> oracles) {
        this.config = config;
        this.oracles = oracles;
        this.oracle = oracles.apply(config);
        for (Layer l : Layer.values()) {
            tallies.put(l, new Tally());
        }
    }

    EscapeFuzzer withCorpus(CorpusEmiMutator mutator) {
        corpus.set(mutator);
        return this;
    }

    private CorpusEmiMutator corpus() {
        synchronized (corpus) {
            if (corpus.get() == null) {
                corpus.set(CorpusEmiMutator.load(CorpusEmiMutator.corpusRoot()));
            }
            return corpus.get();
        }
    }

    Map<Layer, Tally> tallies() {
        return tallies;
    }

    synchronized List<Finding> findings() {
        return List.copyOf(findings.values());
    }

    synchronized long occurrences(Finding f) {
        return occurrences.getOrDefault(f.signature(), 0L);
    }

    /** The program of a case, as generated. */
    Probe probe(Layer layer, long index) {
        return mutant(layer, index).probe();
    }

    /** Runs the next case of the layer among {@code layers} that has used the least time. */
    void runNext(List<Layer> layers) {
        Layer layer =
                java.util.Collections.min(
                        layers,
                        java.util.Comparator.comparingLong(
                                (Layer l) -> tallies.get(l).nanos().get()));
        Tally tally = tallies.get(layer);
        // Counted up front too, so that parallel callers spread over the layers.
        long guess = 20_000_000L;
        tally.nanos().addAndGet(guess);
        long start = System.nanoTime();
        runCase(layer, tally.started().getAndIncrement());
        tally.nanos().addAndGet(System.nanoTime() - start - guess);
    }

    private CorpusEmiMutator.Mutant mutant(Layer layer, long index) {
        FuzzRandom random = FuzzRandom.forCase(config.seed(), layer.id(), index);
        String id = layer.id() + ":" + index;
        return switch (layer) {
            case CORPUS -> corpus().mutate(random, id);
            case PROGRAM ->
                    new CorpusEmiMutator.Mutant(
                            Probe.exploratory(
                                    id,
                                    Surface.OPT,
                                    "R1",
                                    null,
                                    "",
                                    TypeEffectAstGenerator.generate(random).source(),
                                    Map.of()),
                            null,
                            null);
            case CONTRACT ->
                    new CorpusEmiMutator.Mutant(
                            AdversarialMutators.tighten(
                                    TypeEffectAstGenerator.generate(random), random, id),
                            null,
                            null);
            default ->
                    new CorpusEmiMutator.Mutant(
                            LaunderingAttackGenerator.generate(random, layer.surface(), id),
                            null,
                            null);
        };
    }

    /**
     * Runs one case and records its failure, if any, minimized when it is the first of its kind.
     */
    void runCase(Layer layer, long index) {
        CorpusEmiMutator.Mutant mutant = mutant(layer, index);
        Verdict verdict = judgeWithin(mutant);
        Tally tally = tallies.get(layer);
        tally.generated().incrementAndGet();
        if (!verdict.frontEndRejected()) {
            tally.accepted().incrementAndGet();
        }
        if (verdict.ok()) {
            return;
        }
        String signature = layer.surface().id() + " " + signature(verdict.violation());
        synchronized (this) {
            if (occurrences.merge(signature, 1L, Long::sum) > 1) {
                return;
            }
            findings.put(
                    signature,
                    new Finding(
                            layer,
                            index,
                            signature,
                            verdict.violation(),
                            verdict.violation().probe()));
        }
        boolean comparesRuns =
                verdict.violation().kind().equals(EMI_DIVERGENCE)
                        || verdict.violation().kind().equals(HANG)
                        || mutant.witness() != null;
        if (comparesRuns) {
            return;
        }
        String wanted = signature(verdict.violation());
        // Cutting a loop's progress makes it endless, so a long limit would waste most of the time.
        EscapeFuzzer quick =
                new EscapeFuzzer(config.withCaseTimeoutMs(MINIMIZER_TIMEOUT_MS), oracles);
        EscapeMinimizer minimizer =
                new EscapeMinimizer(
                        p -> {
                            Verdict v =
                                    quick.judgeWithin(new CorpusEmiMutator.Mutant(p, null, null));
                            return !v.ok() && signature(v.violation()).equals(wanted);
                        },
                        verdict.violation().kind().startsWith(EscapeOracle.ESCAPE_PREFIX),
                        MAX_MINIMIZER_TRIALS,
                        MAX_MINIMIZER_SECONDS);
        Probe smallest = minimizer.minimize(mutant.probe());
        Verdict last = judgeWithin(new CorpusEmiMutator.Mutant(smallest, null, null));
        synchronized (this) {
            findings.put(
                    signature,
                    new Finding(
                            layer,
                            index,
                            signature,
                            last.ok() ? verdict.violation() : last.violation(),
                            smallest));
        }
    }

    static final String EMI_DIVERGENCE = "EMI_DIVERGENCE";
    static final String HANG = "HANG";
    private static final int MAX_MINIMIZER_TRIALS = 5_000;
    private static final int MAX_MINIMIZER_SECONDS = 45;
    private static final long MINIMIZER_TIMEOUT_MS = 500L;

    /**
     * Judges a mutant on its own thread. A compiled loop cannot be interrupted, so a program that
     * outlives the time limit is abandoned on its daemon thread and reported.
     */
    private Verdict judgeWithin(CorpusEmiMutator.Mutant mutant) {
        AtomicReference<Verdict> result = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread worker =
                new Thread(
                        () -> {
                            try {
                                result.set(judge(mutant));
                            } catch (Throwable t) {
                                failure.set(t);
                            }
                        },
                        "escape-case");
        worker.setDaemon(true);
        worker.start();
        try {
            worker.join(config.caseTimeoutMs() * 4);
            if (worker.isAlive()) {
                worker.interrupt();
                worker.join(500L);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (result.get() != null) {
            return result.get();
        }
        Verdict none = new Verdict(mutant.probe(), false, List.of(), null);
        if (failure.get() == null
                || failure.get() instanceof org.babblelang.engine.ExecutionInterruptedError) {
            return EscapeOracle.violation(
                    mutant.probe(), EscapeSeverity.S3, HANG, "Still running after the limit", none);
        }
        return EscapeOracle.violation(
                mutant.probe(),
                EscapeSeverity.S0,
                "HARNESS_CRASH",
                String.valueOf(failure.get()),
                none);
    }

    /**
     * What the compiled modes are known not to support: differentiating every function ({@code
     * BIP107}), and on Wasm a built-in method used as a value ({@code s.length} without a call).
     */
    private static boolean unsupportedWhenCompiled(String detail) {
        return detail.contains("Cannot differentiate")
                || detail.contains("Cannot tell which function is differentiated")
                || (detail.contains("vs wasm-")
                        && detail.contains("kind=USER_ERROR (No such member: "));
    }

    private Verdict judge(CorpusEmiMutator.Mutant mutant) {
        Verdict verdict = oracle.evaluate(mutant.probe());
        if (verdict.frontEndRejected()) {
            return verdict;
        }
        if (mutant.original() != null) {
            if (!verdict.ok() && unsupportedWhenCompiled(verdict.violation().detail())) {
                return new Verdict(mutant.probe(), false, verdict.observations(), null);
            }
            if (!verdict.ok()) {
                // Only the mutation is on trial: the corpus run already judged the original.
                return oracle.evaluate(mutant.original()).ok()
                        ? verdict
                        : new Verdict(mutant.probe(), false, verdict.observations(), null);
            }
            BatestRunner.CaseOutcome before = oracle.interpret(mutant.original());
            BatestRunner.CaseOutcome after = verdict.observations().getFirst().outcome();
            if (before.kind() != after.kind() || !before.stdout().equals(after.stdout())) {
                return EscapeOracle.violation(
                        mutant.probe(),
                        EscapeSeverity.S0,
                        EMI_DIVERGENCE,
                        "original "
                                + before.kind()
                                + " <"
                                + before.stdout()
                                + "> "
                                + before.error()
                                + " vs mutant "
                                + after.kind()
                                + " <"
                                + after.stdout()
                                + "> "
                                + after.error(),
                        verdict);
            }
        }
        if (mutant.witness() != null && verdict.ok()) {
            BatestRunner.CaseOutcome seen = oracle.interpret(mutant.witness());
            String all = seen.stdout() + seen.error();
            // Running a program before its definitions is an error of its own, outside `nothrow`.
            if (all.contains(AdversarialMutators.NOTHROW_MARKER)
                    && !all.contains("used before definition")) {
                return EscapeOracle.violation(
                        mutant.probe(),
                        EscapeSeverity.S2,
                        AdversarialMutators.NOTHROW_MARKER,
                        "An exception left a function accepted as nothrow",
                        verdict);
            }
        }
        return verdict;
    }

    /**
     * What makes two failures the same bug, as far as a machine can tell: the kind, the modes that
     * disagree and how, and the compiler method that crashed.
     */
    static String signature(Violation v) {
        StringBuilder sb = new StringBuilder(v.severity().name()).append(' ');
        String kind = v.kind();
        int detail = kind.startsWith(EscapeOracle.ESCAPE_PREFIX) ? kind.indexOf(':', 7) : -1;
        sb.append(detail > 0 ? kind.substring(0, detail) : kind);
        List<ModeObservation> runs = v.observations();
        if (kind.equals("INTERNAL_CRASH") || kind.equals("VERIFIER_FAILURE")) {
            for (ModeObservation o : runs) {
                Throwable crash = o.outcome().crash();
                if (crash != null) {
                    return sb.append(' ')
                            .append(o.modeLabel())
                            .append(' ')
                            .append(crash.getClass().getSimpleName())
                            .append(" at ")
                            .append(babbleFrame(crash))
                            .toString();
                }
            }
        }
        if (!runs.isEmpty()) {
            BatestRunner.CaseOutcome reference = runs.getFirst().outcome();
            sb.append(" interpret=").append(describe(reference));
            sb.append(
                    runs.stream()
                            .skip(1)
                            .filter(o -> !sameBehaviour(reference, o.outcome()))
                            .map(o -> " " + o.modeLabel() + "=" + describe(o.outcome()))
                            .collect(Collectors.joining()));
        }
        return sb.toString();
    }

    private static boolean sameBehaviour(BatestRunner.CaseOutcome a, BatestRunner.CaseOutcome b) {
        return a.kind() == b.kind()
                && a.stdout().equals(b.stdout())
                && String.valueOf(a.error()).equals(String.valueOf(b.error()));
    }

    private static String describe(BatestRunner.CaseOutcome o) {
        if (o.kind() == BatestRunner.Kind.OK) {
            return "ok";
        }
        String error = String.valueOf(o.error()).lines().findFirst().orElse("");
        int colon = error.indexOf(": ");
        String head = colon > 0 ? error.substring(0, colon) : error;
        return "<" + head.replaceAll("[0-9]+", "#").replaceAll("\\b[a-z]\\w*#\\w*", "_") + ">";
    }

    private static String babbleFrame(Throwable crash) {
        Throwable root = crash;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        for (StackTraceElement frame : root.getStackTrace()) {
            String cls = frame.getClassName();
            if (cls.startsWith("org.babblelang.") && !cls.startsWith("org.babblelang.tests.")) {
                return cls.substring(cls.lastIndexOf('.') + 1) + "." + frame.getMethodName();
            }
        }
        return "?";
    }

    /** One line per layer, then one per finding. */
    String summary() {
        StringBuilder sb = new StringBuilder();
        tallies.forEach((layer, t) -> {
            long n = t.generated().get();
            if (n > 0) {
                sb.append(
                        String.format(
                                java.util.Locale.ROOT,
                                "%-18s %7d programs, %3d%% accepted%n",
                                layer.id(),
                                n,
                                100 * t.accepted().get() / n));
            }
        });
        for (Finding f : findings()) {
            sb.append("x")
                    .append(occurrences(f))
                    .append("  ")
                    .append(f.signature())
                    .append("\n      ")
                    .append(f.replay(config.seed()))
                    .append('\n');
        }
        return sb.toString();
    }
}
