package org.babblelang.tests.escape;

import java.nio.file.Path;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import org.babblelang.compiler.BabbleCompiler;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.tests.NodeWasmRunner;
import org.junit.jupiter.api.Assumptions;

/**
 * Deterministic seed, budget, active-surface, and single-leg execution configuration for {@code
 * BIP032} adversarial soundness suites (§7.1, §8.3).
 */
public record EscapeConfig(
        long seed,
        int seconds,
        int maxCases,
        Set<EscapeSeverity.Surface> surfaces,
        Path outDir,
        boolean wasmEnabled,
        long caseTimeoutMs) {

    public static final String PROP_SEED = "escape.seed";
    public static final String PROP_SECONDS = "escape.seconds";
    public static final String PROP_MAX_CASES = "escape.maxCases";
    public static final String PROP_SURFACES = "escape.surfaces";
    public static final String PROP_OUT_DIR = "escape.outDir";
    public static final String PROP_WASM = "escape.wasm";
    public static final String PROP_TIMEOUT_MS = "escape.timeoutMs";
    public static final String PROP_FORCE_RUN = "escape.forceRun";

    public static final long DEFAULT_SEED = 20261124L;
    public static final int DEFAULT_SECONDS = 5;
    public static final int DEFAULT_MAX_CASES = 0;
    public static final long DEFAULT_CASE_TIMEOUT_MS = 5_000L;
    public static final Path DEFAULT_OUT_DIR = Path.of("target", "escape-repros");

    public EscapeConfig {
        if (seconds < 0) {
            throw new IllegalArgumentException("seconds must be >= 0: " + seconds);
        }
        if (maxCases < 0) {
            throw new IllegalArgumentException("maxCases must be >= 0: " + maxCases);
        }
        if (caseTimeoutMs <= 0L) {
            throw new IllegalArgumentException("caseTimeoutMs must be > 0: " + caseTimeoutMs);
        }
        Objects.requireNonNull(surfaces, "surfaces");
        if (surfaces.isEmpty()) {
            throw new IllegalArgumentException("surfaces must not be empty");
        }
        EnumSet<EscapeSeverity.Surface> copy = EnumSet.copyOf(surfaces);
        surfaces = Collections.unmodifiableSet(copy);
        Objects.requireNonNull(outDir, "outDir");
    }

    public static EscapeConfig defaults() {
        return new EscapeConfig(
                DEFAULT_SEED,
                DEFAULT_SECONDS,
                DEFAULT_MAX_CASES,
                EscapeSeverity.Surface.all(),
                DEFAULT_OUT_DIR,
                isWasmRuntimeReady(),
                DEFAULT_CASE_TIMEOUT_MS);
    }

    public static EscapeConfig fromSystemProperties() {
        long seed = parseLongProp(PROP_SEED, DEFAULT_SEED);
        int seconds = (int) parseLongProp(PROP_SECONDS, DEFAULT_SECONDS);
        int maxCases = (int) parseLongProp(PROP_MAX_CASES, DEFAULT_MAX_CASES);
        Set<EscapeSeverity.Surface> surfaces =
                EscapeSeverity.Surface.parseSet(System.getProperty(PROP_SURFACES));
        String rawDir = System.getProperty(PROP_OUT_DIR);
        Path outDir = (rawDir == null || rawDir.isBlank()) ? DEFAULT_OUT_DIR : Path.of(rawDir);
        String rawWasm = System.getProperty(PROP_WASM);
        boolean wasmEnabled =
                (rawWasm == null || rawWasm.isBlank())
                        ? isWasmRuntimeReady()
                        : (Boolean.parseBoolean(rawWasm.trim()) && isWasmRuntimeReady());
        long timeoutMs = parseLongProp(PROP_TIMEOUT_MS, DEFAULT_CASE_TIMEOUT_MS);
        return new EscapeConfig(seed, seconds, maxCases, surfaces, outDir, wasmEnabled, timeoutMs);
    }

    public static boolean isWasmRuntimeReady() {
        return NodeWasmRunner.isNodeAvailable() && NodeWasmRunner.nodeMajorVersion() >= 24;
    }

    /**
     * Mode-independent suites in {@code babble-tests} (such as {@code AxiomSoundnessTestCase} and
     * {@code EscapeSmokeTestCase}, which internally drives all execution modes) run once per Maven
     * build on the primary {@code compiled-tests} / {@code unit-coverage} leg (or direct IDE JUnit
     * runs), avoiding 3–4× redundant Surefire executions ({@code BIP032} §8.3).
     */
    public static boolean isPrimarySurefireLeg() {
        if (Boolean.getBoolean(PROP_FORCE_RUN)) {
            return true;
        }
        String mode = System.getProperty(BabbleScriptEngine.MODE);
        if (mode == null || mode.isBlank()) {
            return true;
        }
        if (!"compile".equalsIgnoreCase(mode.trim())) {
            return false;
        }
        String opt = System.getProperty(BabbleCompiler.OPT_LEVEL);
        return opt == null || opt.isBlank() || "1".equals(opt.trim());
    }

    public static void assumePrimarySurefireLeg() {
        Assumptions.assumeTrue(
                isPrimarySurefireLeg(),
                "Single-leg BIP032 suite runs once per build on primary compile -O1 Surefire leg");
    }

    public boolean includesSurface(EscapeSeverity.Surface surface) {
        return surfaces.contains(surface);
    }

    public EscapeConfig withSeed(long nextSeed) {
        return new EscapeConfig(
                nextSeed, seconds, maxCases, surfaces, outDir, wasmEnabled, caseTimeoutMs);
    }

    public EscapeConfig withSurfaces(Set<EscapeSeverity.Surface> nextSurfaces) {
        return new EscapeConfig(
                seed, seconds, maxCases, nextSurfaces, outDir, wasmEnabled, caseTimeoutMs);
    }

    public EscapeConfig withWasmEnabled(boolean nextWasm) {
        return new EscapeConfig(
                seed,
                seconds,
                maxCases,
                surfaces,
                outDir,
                nextWasm && isWasmRuntimeReady(),
                caseTimeoutMs);
    }

    public EscapeConfig withCaseTimeoutMs(long nextTimeoutMs) {
        return new EscapeConfig(
                seed, seconds, maxCases, surfaces, outDir, wasmEnabled, nextTimeoutMs);
    }

    private static long parseLongProp(String key, long fallback) {
        String raw = System.getProperty(key);
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        return Long.parseLong(raw.trim());
    }
}
