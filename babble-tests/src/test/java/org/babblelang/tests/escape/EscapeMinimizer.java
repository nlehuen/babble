package org.babblelang.tests.escape;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstFile;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstType;
import org.babblelang.ast.AstWalk;
import org.babblelang.batest.BatestParser;
import org.babblelang.tests.escape.EscapeOracle.Probe;
import org.babblelang.tests.escape.EscapeOracle.Violation;

/**
 * Delta-minimizer guided by the parse tree ({@code BIP032} §7.5): deletes declarations, statements
 * and modifiers and replaces expressions by their parts, as long as the program still parses and
 * still fails in the same way.
 */
final class EscapeMinimizer {
    private final Predicate<Probe> stillFails;
    private final boolean keepClaims;
    private final int maxTrials;
    private final long deadline;
    private int trials;

    /**
     * @param stillFails whether a smaller probe has the failure being minimized, and not another
     * @param keepClaims whether the failure is a marker that the program prints when a contract is
     *     broken. Then only whole statements may go, and not the check that prints the marker:
     *     dropping a {@code freeze} or a {@code shared} would break the contract legitimately.
     */
    EscapeMinimizer(
            Predicate<Probe> stillFails, boolean keepClaims, int maxTrials, int maxSeconds) {
        this.stillFails = stillFails;
        this.keepClaims = keepClaims;
        this.maxTrials = maxTrials;
        this.deadline = System.nanoTime() + maxSeconds * 1_000_000_000L;
    }

    private boolean mayTry() {
        return trials < maxTrials && System.nanoTime() - deadline < 0;
    }

    int trials() {
        return trials;
    }

    Probe minimize(Probe probe) {
        Probe current = probe;
        if (!probe.preamble().isEmpty()) {
            Probe merged =
                    probe.withSources("", probe.preamble() + "\n" + probe.code(), probe.modules());
            if (attempt(merged)) {
                current = merged;
            }
        }
        boolean progress = true;
        while (progress && mayTry()) {
            progress = false;
            for (String slot : slots(current)) {
                Probe smaller = shrinkSlot(current, slot, false);
                if (smaller == current) {
                    smaller = shrinkSlot(current, slot, true);
                }
                progress |= smaller != current;
                current = smaller;
            }
        }
        return current;
    }

    /** The source texts of a probe: its main code, its preamble and its modules. */
    private static List<String> slots(Probe probe) {
        List<String> slots = new ArrayList<>(List.of("code"));
        if (!probe.preamble().isEmpty()) {
            slots.add("preamble");
        }
        probe.modules().keySet().forEach(m -> slots.add("module:" + m));
        return slots;
    }

    private static String get(Probe probe, String slot) {
        return switch (slot) {
            case "code" -> probe.code();
            case "preamble" -> probe.preamble();
            default -> probe.modules().get(slot.substring("module:".length()));
        };
    }

    private static Probe with(Probe probe, String slot, String text) {
        return switch (slot) {
            case "code" -> probe.withSources(probe.preamble(), text, probe.modules());
            case "preamble" -> probe.withSources(text, probe.code(), probe.modules());
            default -> {
                Map<String, String> modules = new LinkedHashMap<>(probe.modules());
                modules.put(slot.substring("module:".length()), text);
                yield probe.withSources(probe.preamble(), probe.code(), modules);
            }
        };
    }

    private boolean attempt(Probe candidate) {
        if (!mayTry()) {
            return false;
        }
        trials++;
        return stillFails.test(candidate);
    }

    /**
     * One pass over the edits of a text, largest first, keeping each one that still fails: cuts, or
     * (with {@code literals}) the slower replacements by a constant.
     */
    private Probe shrinkSlot(Probe probe, String slot, boolean literals) {
        if (keepClaims && literals) {
            return probe;
        }
        Probe current = probe;
        int next = 0;
        List<SourceEdits.Edit> edits = edits(get(current, slot), literals, keepClaims);
        while (next < edits.size() && mayTry()) {
            SourceEdits.Edit edit = edits.get(next);
            String text = edit.applyTo(get(current, slot));
            if (SourceEdits.parse(text) != null && attempt(with(current, slot, text))) {
                current = with(current, slot, text);
                // Keep going with edits of the same size: larger ones failed already.
                int size = edit.saved();
                edits = edits(text, literals, keepClaims);
                next = 0;
                while (next < edits.size() && edits.get(next).saved() > size) {
                    next++;
                }
            } else {
                next++;
            }
        }
        return current;
    }

    private static List<SourceEdits.Edit> edits(
            String source, boolean literals, boolean keepClaims) {
        AstFile file = SourceEdits.parse(source);
        if (file == null) {
            return List.of();
        }
        List<SourceEdits.Edit> out = new ArrayList<>();
        if (keepClaims) {
            List<AstNode> checks = claimChecks(source, file);
            for (AstNode node : SourceEdits.nodes(file)) {
                switch (node) {
                    case AstFile f -> deletions(source, f.expressions(), out);
                    case AstExpr.Block b -> deletions(source, b.expressions(), out);
                    default -> {}
                }
            }
            out.removeIf(edit ->
                    edit.saved() <= 0
                            || checks.stream()
                                    .anyMatch(c ->
                                            edit.start() < SourceEdits.end(c)
                                                    && SourceEdits.start(c) < edit.end()));
            out.sort(Comparator.comparingInt(SourceEdits.Edit::saved).reversed());
            return out;
        }
        for (AstNode node : SourceEdits.nodes(file)) {
            switch (node) {
                case AstFile f -> deletions(source, f.expressions(), out);
                case AstExpr.Block b -> deletions(source, b.expressions(), out);
                case AstExpr.WordToken w -> delete(source, w, out);
                case AstExpr.Def d -> {
                    AstType type = d.typeAnnotation();
                    if (type != null
                            && SourceEdits.hasSpan(type)
                            && SourceEdits.hasSpan(d.value())) {
                        int from = source.lastIndexOf(':', SourceEdits.start(type));
                        int to = source.lastIndexOf('=', SourceEdits.start(d.value()));
                        if (from > 0 && to > from) {
                            out.add(new SourceEdits.Edit(from, to, " "));
                        }
                    }
                }
                default -> {}
            }
            if (node instanceof AstExpr e && SourceEdits.hasSpan(e)) {
                simplifications(source, e, literals, out);
            }
        }
        out.removeIf(edit -> edit.saved() <= 0);
        out.sort(Comparator.comparingInt(SourceEdits.Edit::saved).reversed());
        return out;
    }

    /** The smallest statements that print a marker under a condition. */
    private static List<AstNode> claimChecks(String source, AstFile file) {
        List<AstNode> checks = new ArrayList<>();
        for (AstNode node : SourceEdits.nodes(file)) {
            boolean isCheck =
                    (node instanceof AstExpr.If || node instanceof AstExpr.Try)
                            && SourceEdits.hasSpan(node)
                            && SourceEdits.text(source, node).contains(EscapeOracle.ESCAPE_PREFIX);
            if (isCheck) {
                checks.removeIf(c ->
                        SourceEdits.start(c) <= SourceEdits.start(node)
                                && SourceEdits.end(node) <= SourceEdits.end(c));
                checks.add(node);
            }
        }
        return checks;
    }

    /** Deletes runs of statements, halves first (ddmin). */
    private static void deletions(
            String source, List<AstExpr> statements, List<SourceEdits.Edit> out) {
        int n = statements.size();
        for (int run = n; run >= 1; run = run / 2) {
            for (int from = 0; from + run <= n; from += run) {
                AstExpr first = statements.get(from);
                AstExpr last = statements.get(from + run - 1);
                if (SourceEdits.hasSpan(first) && SourceEdits.hasSpan(last)) {
                    out.add(
                            new SourceEdits.Edit(
                                    SourceEdits.start(first),
                                    separatorEnd(source, SourceEdits.end(last)),
                                    ""));
                }
            }
        }
    }

    private static int separatorEnd(String source, int from) {
        int end = from;
        while (end < source.length() && " \t;".indexOf(source.charAt(end)) >= 0) {
            end++;
        }
        return end < source.length() && source.charAt(end) == '\n' ? end + 1 : end;
    }

    private static void delete(String source, AstNode node, List<SourceEdits.Edit> out) {
        if (SourceEdits.hasSpan(node)) {
            int end = SourceEdits.end(node);
            while (end < source.length() && source.charAt(end) == ' ') {
                end++;
            }
            out.add(new SourceEdits.Edit(SourceEdits.start(node), end, ""));
        }
    }

    private static void simplifications(
            String source, AstExpr e, boolean literals, List<SourceEdits.Edit> out) {
        if (e instanceof AstExpr.Block) {
            return;
        }
        if (literals) {
            if (!(e instanceof AstExpr.Def)) {
                for (String literal : List.of("0", "1", "\"\"", "true", "null", "()")) {
                    out.add(SourceEdits.replace(e, literal));
                }
            }
            return;
        }
        List<AstNode> parts = new ArrayList<>();
        AstWalk.forEachChild(
                e,
                child -> {
                    if (child instanceof AstExpr) {
                        parts.add(child);
                    } else {
                        AstWalk.forEachChild(child, parts::add);
                    }
                });
        for (AstNode part : parts) {
            if (part instanceof AstExpr && SourceEdits.hasSpan(part)) {
                out.add(SourceEdits.replace(e, SourceEdits.text(source, part)));
            }
        }
    }

    // ================================================================ Reproducers

    /** A {@code .batest.md} file with the minimized probe, ready for {@code jailbreaks/}. */
    static String toBatest(Probe probe, Violation violation, String replay) {
        StringBuilder sb = new StringBuilder();
        sb.append("# Jailbreak: ")
                .append(probe.surface().id())
                .append(' ')
                .append(probe.vectorId())
                .append(' ')
                .append(violation.kind().replace('\n', ' '))
                .append("\n\n<!-- Surface: ")
                .append(probe.surface().id())
                .append(" (")
                .append(probe.vectorId())
                .append(") | Severity: ")
                .append(violation.severity().name())
                .append(" | Replay: ")
                .append(replay)
                .append(" -->\n\n");
        violation.detail().lines().limit(12).forEach(l -> sb.append("    ").append(l).append('\n'));
        sb.append('\n');
        if (!probe.preamble().isEmpty()) {
            block(sb, "preamble", probe.preamble(), BatestParser.MAX_PREAMBLE_CODE_CHARS);
        }
        probe.modules()
                .forEach((path, text) ->
                        block(sb, "module=" + path, text, BatestParser.MAX_PREAMBLE_CODE_CHARS));
        sb.append("## Minimized reproducer\n\n");
        block(sb, "", probe.code(), BatestParser.MAX_CASE_CODE_CHARS);
        return sb.toString();
    }

    private static void block(StringBuilder sb, String option, String code, int limit) {
        String fence = code.contains("```") ? "````" : "```";
        String directive = option;
        if (BatestParser.codeLength(code) >= limit) {
            directive = (option + " large=\"minimized adversarial reproducer\"").strip();
        }
        sb.append(fence).append("babble\n");
        if (!directive.isEmpty()) {
            sb.append("# babble ").append(directive).append('\n');
        }
        sb.append(code.strip()).append('\n').append(fence).append("\n\n");
    }
}
