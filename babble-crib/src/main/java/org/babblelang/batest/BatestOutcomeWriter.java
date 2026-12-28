package org.babblelang.batest;

import com.fasterxml.jackson.jr.ob.JSON;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Writes one JSON Lines outcome record per {@code .batest.md} case an engine was assigned ({@code
 * BIP067-D5}), the input of {@code BatestEngineGate}.
 *
 * <p>Every record carries {@code engine}, {@code file} (relative to the corpus root), {@code index}
 * (1-based, as {@link BatestV2Parser} numbers cases), {@code line}, {@code name}, {@code status}
 * ({@code pass}, {@code fail} or {@code skip}), {@code reason} (for {@code fail} and {@code skip}),
 * and {@code durationMs}; runners may add fields of their own.
 */
public final class BatestOutcomeWriter {

    /** What an engine made of a case. */
    public enum Status {
        PASS,
        FAIL,
        SKIP;

        /** The lowercase spelling used in records. */
        public String id() {
            return name().toLowerCase(Locale.ROOT);
        }

        /** The status spelled {@code id}. */
        public static Status parse(String id) {
            return valueOf(id.toUpperCase(Locale.ROOT));
        }
    }

    private final Path file;

    private BatestOutcomeWriter(Path file) {
        this.file = file;
    }

    /**
     * A writer to {@code dir/outcomes-<name>.jsonl}, created empty, or {@code null} when {@code
     * dir} is {@code null} or blank (recording disabled).
     */
    public static BatestOutcomeWriter open(String dir, String name) {
        if (dir == null || dir.isBlank()) {
            return null;
        }
        try {
            Path directory = Path.of(dir);
            Files.createDirectories(directory);
            Path file = directory.resolve("outcomes-" + name + ".jsonl");
            Files.writeString(
                    file,
                    "",
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING);
            return new BatestOutcomeWriter(file);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to create batest outcome file in " + dir, e);
        }
    }

    /**
     * The record field in which an engine says, in the words its {@code skip} declarations use, why
     * it does not pass a case.
     */
    public static final String CAUSE = "cause";

    /** The file this writer appends to. */
    public Path file() {
        return file;
    }

    /** Appends the record of {@code engine}'s run of {@code testCase}. */
    public synchronized void write(
            BatestEngine engine,
            String relativeFile,
            BatestFile.BatestCase testCase,
            Status status,
            String reason,
            double durationMs,
            Map<String, Object> extras) {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("engine", engine.id());
        json.put("file", relativeFile);
        json.put("index", testCase.index());
        json.put("line", testCase.line());
        if (!testCase.name().isEmpty()) {
            json.put("name", testCase.name());
        }
        json.put("status", status.id());
        if (status != Status.PASS) {
            json.put("reason", reason == null || reason.isBlank() ? status.id() : reason);
        }
        json.put("durationMs", Math.round(durationMs * 1000.0) / 1000.0);
        if (extras != null) {
            extras.forEach(json::putIfAbsent);
        }
        try {
            Files.writeString(
                    file,
                    JSON.std.asString(json) + "\n",
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to write batest outcome record to " + file, e);
        }
    }

    /**
     * Whether {@code -Dbatest.updateSkips=true} is set: runners then record undeclared and stale
     * skips without failing, so {@code BatestEngineGate} can bless the declarations ({@code
     * BIP067-D4}).
     */
    public static boolean isUpdateSkipsEnabled() {
        return Boolean.getBoolean("batest.updateSkips");
    }

    /**
     * The problem with {@code status} given a case's declared skip reason ({@code BIP067-D3}): a
     * stale skip ({@code pass} under a declaration) or an undeclared skip, or {@code null} when
     * there is none. A failure without a declaration is the runner's own failure, not reported
     * here.
     */
    public static String skipProblem(
            BatestEngine engine, String declaredReason, Status status, String reportedReason) {
        return skipProblem(engine, declaredReason, status, reportedReason, null);
    }

    /**
     * As {@link #skipProblem(BatestEngine, String, Status, String)}, for an engine that also
     * reports the {@code cause} it cannot pass the case for ({@link #CAUSE}): a declaration that
     * gives another reason is a problem too, since it would hide a new failure behind an old skip.
     */
    public static String skipProblem(
            BatestEngine engine,
            String declaredReason,
            Status status,
            String reportedReason,
            String cause) {
        if (declaredReason != null && status == Status.PASS) {
            return "stale skip: "
                    + engine.id()
                    + " now passes this case, remove its 'skip' declaration ("
                    + declaredReason
                    + ")";
        }
        if (declaredReason == null && status == Status.SKIP) {
            return "undeclared skip: "
                    + engine.id()
                    + " skips this case ("
                    + reportedReason
                    + "); declare it in a 'skip' block or make the engine support it";
        }
        if (declaredReason != null && cause != null && !namesCause(declaredReason, cause)) {
            return "wrong skip reason: "
                    + engine.id()
                    + " declares '"
                    + declaredReason
                    + "', but it "
                    + cause
                    + " ("
                    + reportedReason
                    + ")";
        }
        return null;
    }

    /**
     * Whether one of the {@code "; "}-separated reasons of {@code declaredReason} is {@code cause},
     * alone or followed by {@code ": "} and a detail.
     */
    public static boolean namesCause(String declaredReason, String cause) {
        return reasonNaming(declaredReason, cause) != null;
    }

    /** The reason of {@code declaredReason} that {@link #namesCause}, or {@code null}. */
    public static String reasonNaming(String declaredReason, String cause) {
        for (String reason : declaredReason.split("; ")) {
            if (reason.equals(cause) || reason.startsWith(cause + ": ")) {
                return reason;
            }
        }
        return null;
    }
}
