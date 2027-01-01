package org.babblelang.tests.escape;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.babblelang.batest.BatestEngine;
import org.babblelang.batest.BatestFile;
import org.babblelang.batest.BatestParser;
import org.babblelang.tests.escape.EscapeOracle.Probe;
import org.babblelang.tests.escape.EscapeSeverity.Surface;

/**
 * Layer 3 ({@code BIP032} §7.4): mutates the programs of the {@code .batest.md} corpus.
 *
 * <p>An EMI mutant ("equivalent modulo inputs") must behave like its original, which the passing
 * corpus vouches for. A {@code nothrow} claim must be rejected unless no exception ever leaves the
 * function that makes it.
 */
final class CorpusEmiMutator {

    /** One runnable corpus case. */
    record Seed(
            String name,
            String preamble,
            String code,
            Map<String, String> modules,
            boolean portable) {}

    /**
     * @param original the unchanged program of an EMI mutant, or {@code null}
     * @param witness a program that reports an exception leaving the function of a {@code nothrow}
     *     claim, or {@code null}
     */
    record Mutant(Probe probe, Probe original, Probe witness) {}

    private final List<Seed> seeds;

    CorpusEmiMutator(List<Seed> seeds) {
        this.seeds = List.copyOf(seeds);
    }

    /** The corpus under {@code babble.repoRoot} (or the closest parent that has one). */
    static Path corpusRoot() {
        String configured = System.getProperty("babble.repoRoot");
        Path dir = Path.of(configured != null ? configured : "").toAbsolutePath();
        while (dir != null) {
            Path corpus = dir.resolve("babble-tests/src/test/batest");
            if (Files.isDirectory(corpus)) {
                return corpus;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("No babble-tests/src/test/batest above the working folder");
    }

    /**
     * Loads the cases of {@code root} that compile, in a stable order. Skipped: sessions, the
     * quarantined {@code jailbreaks}, cases about compile errors, cases whose outcome depends on
     * the backend, and cases that exhaust the stack.
     */
    private static final Pattern HOST =
            Pattern.compile(
                    "std/(test/host|io|time|http|process|net)|java\\.(io|nio|net)\\b"
                            + "|ProcessBuilder|getRuntime|System\\.exit|tempDir|createTemp");

    static CorpusEmiMutator load(Path root) {
        return load(root, name -> true);
    }

    static CorpusEmiMutator load(Path root, Predicate<String> wanted) {
        List<Path> files;
        try (Stream<Path> walk = Files.walk(root)) {
            files =
                    walk.filter(p -> p.toString().endsWith(".batest.md"))
                            .filter(p -> !root.relativize(p).startsWith("jailbreaks"))
                            .sorted()
                            .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        List<Seed> seeds = new ArrayList<>();
        for (Path path : files) {
            String name = root.relativize(path).toString();
            if (!wanted.test(name)) {
                continue;
            }
            BatestFile file;
            try {
                file = BatestParser.parse(path, name);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            for (BatestFile.BatestCase tc : file.cases()) {
                if (isSeed(tc) && !usesHost(file, tc)) {
                    Map<String, String> modules = new LinkedHashMap<>(file.modules());
                    modules.putAll(tc.caseModules());
                    seeds.add(
                            new Seed(
                                    name + "@" + tc.name(),
                                    file.preamble(),
                                    tc.code(),
                                    modules,
                                    isPortable(file, tc)));
                }
            }
        }
        return new CorpusEmiMutator(seeds);
    }

    /** A mutant must not touch files, processes or the clock, even where its original may. */
    private static boolean usesHost(BatestFile file, BatestFile.BatestCase tc) {
        String code = file.preamble() + tc.code() + file.modules() + tc.caseModules();
        return HOST.matcher(code).find();
    }

    private static boolean isSeed(BatestFile.BatestCase tc) {
        boolean compileError =
                tc.expectedDiagnostic() != null && tc.expectedDiagnostic().hasErrorDiagnostic();
        boolean exhaustsStack =
                tc.expectedError() != null && tc.expectedError().text().contains("Stack overflow");
        return !tc.session()
                && !compileError
                && !exhaustsStack
                && tc.jvmOnly().equals(BatestFile.BackendExpectations.NONE)
                && tc.wasmOnly().equals(BatestFile.BackendExpectations.NONE);
    }

    private static boolean isPortable(BatestFile file, BatestFile.BatestCase tc) {
        return file.skipReason(tc, BatestEngine.forWasm(1)) == null
                && file.skipReason(tc, BatestEngine.forWasm(2)) == null;
    }

    List<Seed> seeds() {
        return seeds;
    }

    Mutant mutate(FuzzRandom random, String id) {
        Seed seed = random.pick(seeds);
        String name = id + " " + seed.name();
        boolean inPreamble = !seed.preamble().isEmpty() && random.chance(50);
        String target = inPreamble ? seed.preamble() : seed.code();
        Probe original = probe(name, seed, seed.preamble(), seed.code());
        if (random.chance(30)) {
            AdversarialMutators.NothrowClaim claim =
                    AdversarialMutators.claimNothrow(target, random);
            if (claim != null) {
                return new Mutant(
                        edited(name, seed, inPreamble, claim.claimed()),
                        null,
                        edited(name, seed, inPreamble, claim.witness()));
            }
        }
        String wrapped = AdversarialMutators.wrap(target, random, random.between(1, 4));
        return new Mutant(edited(name, seed, inPreamble, wrapped), original, null);
    }

    private static Probe edited(String id, Seed seed, boolean inPreamble, String text) {
        return inPreamble
                ? probe(id, seed, text, seed.code())
                : probe(id, seed, seed.preamble(), text);
    }

    private static Probe probe(String id, Seed seed, String preamble, String code) {
        return Probe.exploratory(id, Surface.OPT, "R1", null, preamble, code, seed.modules())
                .withPortableWasm(seed.portable());
    }
}
