package org.babblelang.tests.batest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.babblelang.batest.BatestEngine;
import org.babblelang.batest.BatestFile;
import org.babblelang.batest.BatestOutcomeWriter;
import org.babblelang.batest.BatestOutcomeWriter.Status;
import org.babblelang.batest.BatestV2Parser;
import org.babblelang.tests.batest.BatestEngineGate.CaseKey;
import org.babblelang.tests.batest.BatestEngineGate.Reported;

/**
 * Rewrites the {@code skip} declarations of {@code .batest.md} files from engine outcome records
 * ({@code -Dbatest.updateSkips=true}, {@code BIP067-D4}).
 *
 * <p>For each engine that ran: a case it passes loses its declaration (stale), a case it skips
 * without one gains one with the engine's reason, and a case it fails keeps whatever it declares
 * (blessing never declares a failure), unless the engine reports another cause than the declared
 * one, which then replaces it. Declarations of engines that did not run are kept. An engine every
 * case of a file skips for one reason is declared once at file level, and engines sharing a reason
 * share a line, written with a group name ({@code wasm}, {@code babblebabble}, {@code lean}) when
 * the whole group is there.
 */
final class BatestSkipBlesser {

    private static final Pattern FENCE = Pattern.compile("^ {0,3}(`{3,})\\s*(\\S*)(?:\\s+.*)?$");
    private static final Pattern HEADING = Pattern.compile("^##(?:\\s+(.*))?$");
    private static final Map<String, Set<BatestEngine>> GROUPS = new LinkedHashMap<>();

    static {
        for (String group : List.of("wasm", "babblebabble", "lean")) {
            GROUPS.put(group, BatestEngine.parse(group));
        }
    }

    private BatestSkipBlesser() {}

    /** Blesses every file of the corpus; returns how many files it rewrote. */
    static int bless(
            Path root,
            Map<CaseKey, Map.Entry<BatestFile, BatestFile.BatestCase>> corpus,
            Map<BatestEngine, Map<CaseKey, Reported>> outcomes,
            Set<BatestEngine> engines)
            throws IOException {
        Map<String, BatestFile> files = new LinkedHashMap<>();
        corpus.values().forEach(e -> files.putIfAbsent(e.getKey().relativePath(), e.getKey()));
        int rewritten = 0;
        for (BatestFile file : files.values()) {
            Path path = root.resolve(file.relativePath());
            String text = Files.readString(path, StandardCharsets.UTF_8);
            String blessed = blessFile(text, file, outcomes, engines);
            if (!blessed.equals(text)) {
                Files.writeString(path, blessed, StandardCharsets.UTF_8);
                rewritten++;
            }
        }
        return rewritten;
    }

    /** The text of {@code file} with its declarations rewritten, or {@code text} if unchanged. */
    static String blessFile(
            String text,
            BatestFile file,
            Map<BatestEngine, Map<CaseKey, Reported>> outcomes,
            Set<BatestEngine> engines) {
        List<Map<BatestEngine, String>> desired = new ArrayList<>();
        boolean changed = false;
        for (BatestFile.BatestCase c : file.cases()) {
            Map<BatestEngine, String> wanted = new EnumMap<>(BatestEngine.class);
            CaseKey key = new CaseKey(file.relativePath(), c.index());
            for (BatestEngine engine : BatestEngine.values()) {
                String declared = c.skips().get(engine);
                if (declared == null) {
                    declared = file.fileSkips().get(engine);
                }
                Reported r =
                        engines.contains(engine)
                                ? outcomes.getOrDefault(engine, Map.of()).get(key)
                                : null;
                String reason = declared;
                if (r != null && r.status() == Status.PASS) {
                    reason = null;
                } else if (r != null && r.status() == Status.SKIP && declared == null) {
                    BatestEngine implier = engine.impliedBy();
                    boolean implied = implier != null && wanted.containsKey(implier);
                    reason = implied ? null : r.reason();
                } else if (r != null && declared != null && r.cause() != null) {
                    String own = BatestOutcomeWriter.reasonNaming(declared, r.cause());
                    reason = own != null ? own : r.cause();
                }
                if (reason != null) {
                    wanted.put(engine, reason);
                }
                changed |= !java.util.Objects.equals(reason, declared);
            }
            desired.add(wanted);
        }
        if (!changed) {
            return text;
        }
        Map<BatestEngine, String> fileLevel = new EnumMap<>(BatestEngine.class);
        for (BatestEngine engine : BatestEngine.values()) {
            Map<String, Integer> reasons = new LinkedHashMap<>();
            for (Map<BatestEngine, String> w : desired) {
                String reason = w.get(engine);
                if (reason == null) {
                    reasons = null;
                    break;
                }
                reasons.merge(reason, 1, Integer::sum);
            }
            if (reasons == null || desired.size() <= 1) {
                continue;
            }
            String joined =
                    reasons.entrySet().stream()
                            .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                            .map(Map.Entry::getKey)
                            .collect(java.util.stream.Collectors.joining("; "));
            // A file-level reason too long to keep whole stays on its cases, where each is whole
            if (joined.length() <= MAX_REASON) {
                fileLevel.put(engine, joined);
                desired.forEach(w -> w.remove(engine));
            }
        }
        return render(text, fileLevel, desired);
    }

    /**
     * {@code text} without its skip declarations, then with the given ones: a {@code skip} block
     * before the first case for the file, and {@code ;; skip} lines at the top of each case's first
     * {@code babble} block (after its {@code ;; babble} directive, if any).
     */
    static String render(
            String text,
            Map<BatestEngine, String> fileLevel,
            List<Map<BatestEngine, String>> perCase) {
        String[] lines = text.split("\n", -1);
        List<String> out = new ArrayList<>();
        int caseIndex = -1;
        boolean inputSeen = false;
        boolean fileBlockWritten = false;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            Matcher fence = FENCE.matcher(line);
            if (fence.matches() && !fence.group(2).isEmpty()) {
                int close = closingFence(lines, i, fence.group(1).length());
                String kind = fence.group(2);
                if ("skip".equals(kind)) {
                    i = close;
                    if (i + 1 < lines.length && lines[i + 1].isBlank()) {
                        i++;
                    }
                    continue;
                }
                out.add(line);
                int body = i + 1;
                if ("babble".equals(kind) && caseIndex >= 0 && !inputSeen && isInput(lines, body)) {
                    inputSeen = true;
                    if (body < close && lines[body].startsWith("# babble ")) {
                        out.add(lines[body++]);
                    }
                    for (String declaration : declarations(perCase.get(caseIndex))) {
                        out.add("# skip " + declaration);
                    }
                    while (body < close
                            && BatestV2Parser.SKIP_LINE.matcher(lines[body]).matches()) {
                        body++;
                    }
                }
                for (int j = body; j <= close && j < lines.length; j++) {
                    out.add(lines[j]);
                }
                i = close;
                continue;
            }
            if (HEADING.matcher(line).matches()) {
                if (!fileBlockWritten) {
                    fileBlockWritten = true;
                    if (!fileLevel.isEmpty()) {
                        out.add("```skip");
                        out.addAll(declarations(fileLevel));
                        out.add("```");
                        out.add("");
                    }
                }
                caseIndex++;
                inputSeen = false;
            }
            out.add(line);
        }
        return String.join("\n", out);
    }

    /** Whether the {@code babble} block whose body starts at {@code body} is a case's input. */
    private static boolean isInput(String[] lines, int body) {
        if (body >= lines.length || !lines[body].startsWith("# babble ")) {
            return true;
        }
        String directive = lines[body];
        return !directive.contains("module=") && !directive.contains("equivalent");
    }

    private static int closingFence(String[] lines, int open, int ticks) {
        for (int j = open + 1; j < lines.length; j++) {
            String t = lines[j].strip();
            if (t.length() >= ticks && t.chars().allMatch(ch -> ch == '`')) {
                return j;
            }
        }
        return lines.length - 1;
    }

    /** {@code reason} on one line, at most {@value #MAX_REASON} characters. */
    static String shorten(String reason) {
        String line = reason.replaceAll("\\s+", " ").strip();
        return line.length() <= MAX_REASON ? line : line.substring(0, MAX_REASON - 3) + "...";
    }

    static final int MAX_REASON = 120;

    /** The {@code <engines>: <reason>} lines declaring {@code skips}, one per reason. */
    static List<String> declarations(Map<BatestEngine, String> skips) {
        Map<String, Set<BatestEngine>> byReason = new LinkedHashMap<>();
        skips.forEach((engine, reason) ->
                byReason.computeIfAbsent(shorten(reason), r -> EnumSet.noneOf(BatestEngine.class))
                        .add(engine));
        List<String> lines = new ArrayList<>();
        byReason.forEach((reason, engines) -> {
            Set<String> names = new LinkedHashSet<>();
            Set<BatestEngine> left = EnumSet.copyOf(engines);
            for (var group : GROUPS.entrySet()) {
                if (left.containsAll(group.getValue())) {
                    names.add(group.getKey());
                    left.removeAll(group.getValue());
                }
            }
            left.forEach(e -> names.add(e.id()));
            lines.add(String.join(", ", names) + ": " + reason);
        });
        return lines;
    }
}
