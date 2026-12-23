package org.babblelang.format;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.script.ScriptException;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.format.FormatDirectives.KeepSortedSlice;
import org.babblelang.format.FormatDirectives.ListKind;
import org.babblelang.format.FormatDirectives.Plan;
import org.babblelang.format.FormatDirectives.SortableList;
import org.babblelang.parser.BabbleLexer;
import org.babblelang.parser.BabbleParser;

/**
 * Bottom-up lexicographical token-stream sorter for {@code #@ keep-sorted:on} regions ({@code
 * BIP084-D4}).
 */
final class KeepSorted {
    private KeepSorted() {}

    /**
     * Sorts every {@code keep-sorted} slice in {@code source} bottom-up (deepest nesting level
     * first so outer slices compare already-sorted inner token streams).
     */
    static String sort(String source, String sourceName) throws ScriptException {
        String current = source;
        while (true) {
            Formatter.Lexed lexed = Formatter.lex(current);
            BabbleParser.FileContext file = BabbleScriptEngine.parseSource(current, sourceName);
            Plan plan = FormatDirectives.plan(lexed.tokens(), file, sourceName);
            if (!plan.hasKeepSorted()) {
                return current;
            }
            int maxDepth = 0;
            for (KeepSortedSlice slice : plan.slices()) {
                maxDepth = Math.max(maxDepth, slice.depth());
            }
            // Process all slices from maxDepth down to 0, re-lexing/re-parsing between levels when
            // nesting exists so outer slices always see the sorted inner token streams.
            for (int depth = maxDepth; depth >= 0; depth--) {
                if (depth < maxDepth) {
                    lexed = Formatter.lex(current);
                    file = BabbleScriptEngine.parseSource(current, sourceName);
                    plan = FormatDirectives.plan(lexed.tokens(), file, sourceName);
                }
                List<KeepSortedSlice> levelSlices = new ArrayList<>();
                for (KeepSortedSlice slice : plan.slices()) {
                    if (slice.depth() == depth && slice.toItem() - slice.fromItem() >= 2) {
                        levelSlices.add(slice);
                    }
                }
                if (levelSlices.isEmpty()) {
                    continue;
                }
                current = applyLevel(current, lexed.tokens(), file, levelSlices, plan.slices());
            }
            return current;
        }
    }

    /** Verifies that every {@code keep-sorted} slice in {@code plan} is already sorted. */
    static boolean isSorted(List<Token> tokens, BabbleParser.FileContext file, Plan plan) {
        if (!plan.hasKeepSorted()) {
            return true;
        }
        Set<Integer> trailingCommas = collectTrailingCommas(file);
        for (KeepSortedSlice slice : plan.slices()) {
            List<ParserRuleContext> items = slice.list().items();
            List<String> prevKey = null;
            for (int i = slice.fromItem(); i < slice.toItem(); i++) {
                List<String> key = sortKey(items.get(i), tokens, trailingCommas);
                if (prevKey != null && compareKeys(prevKey, key) > 0) {
                    return false;
                }
                prevKey = key;
            }
        }
        return true;
    }

    private static String applyLevel(
            String source,
            List<Token> tokens,
            BabbleParser.FileContext file,
            List<KeepSortedSlice> levelSlices,
            List<KeepSortedSlice> allSlices) {
        Set<Integer> trailingCommas = collectTrailingCommas(file);
        List<Replacement> replacements = new ArrayList<>(levelSlices.size());
        for (KeepSortedSlice slice : levelSlices) {
            Replacement rep = sortSlice(source, tokens, trailingCommas, slice, allSlices);
            if (rep != null) {
                replacements.add(rep);
            }
        }
        if (replacements.isEmpty()) {
            return source;
        }
        replacements.sort(Comparator.comparingInt(Replacement::startChar));
        StringBuilder out = new StringBuilder(source.length());
        int cursor = 0;
        for (Replacement rep : replacements) {
            out.append(source, cursor, rep.startChar());
            out.append(rep.text());
            cursor = rep.endChar();
        }
        out.append(source, cursor, source.length());
        return out.toString();
    }

    private record Replacement(int startChar, int endChar, String text) {}

    private record SlotItem(
            int originalIndex,
            List<String> key,
            String leadingComments,
            String firstLineIndent,
            boolean startedOwnLine,
            String coreText,
            String inlinePreSepComment,
            String trailingPrefix,
            String trailingComment,
            boolean trailingIsLineComment) {}

    private record SlotSeparator(
            boolean sameLine,
            String sameLineText,
            int newlineCount,
            String nextLineOriginalIndent) {}

    private static Replacement sortSlice(
            String source,
            List<Token> tokens,
            Set<Integer> trailingCommas,
            KeepSortedSlice slice,
            List<KeepSortedSlice> allSlices) {
        SortableList list = slice.list();
        List<ParserRuleContext> allItems = list.items();
        int from = slice.fromItem();
        int to = slice.toItem();
        int count = to - from;
        if (count < 2) {
            return null;
        }

        // Determine the exact character region strictly between the #@ keep-sorted:on line's '\n'
        // and the start of the #@ keep-sorted:off line (or EOF).
        Token openTok = tokens.get(slice.openTokenIdx());
        int regionStartTok = slice.openTokenIdx() + 1;
        int regionStartChar;
        if (regionStartTok < tokens.size()
                && tokens.get(regionStartTok).getType() == BabbleLexer.NL) {
            regionStartChar = tokens.get(regionStartTok).getStopIndex() + 1;
            regionStartTok++;
        } else {
            regionStartChar = openTok.getStopIndex() + 1;
        }

        int regionEndTok = slice.closeTokenIdx();
        int regionEndChar;
        if (slice.closedByEof()) {
            regionEndChar = source.length();
        } else {
            Token closeTok = tokens.get(slice.closeTokenIdx());
            regionEndChar = lineStartOffset(source, closeTok.getStartIndex());
        }

        // Check whether the original last item in the slice has a comma before closeTokenIdx.
        boolean isComma = list.kind() == ListKind.COMMA;
        int[] commas = list.commaTokens();
        boolean sliceEndsWithComma =
                isComma && commas[to - 1] >= 0 && commas[to - 1] < slice.closeTokenIdx();

        // Partition each item i in [0..count-1]:
        //   - itemEndTok[i]: token index of the last token belonging to item i on its line
        //     (including its comma if inside slice, inline multiline comments, and trailing line
        //     comment; excluding the NL ending the line).
        //   - lineEndNlTok[i]: token index of the NL ending item i's line, or -1 if the next item
        //     shares the same line.
        int[] itemCommaTok = new int[count];
        String[] inlinePreSep = new String[count];
        String[] trailingPrefix = new String[count];
        String[] trailingText = new String[count];
        boolean[] trailingLineComment = new boolean[count];
        int[] afterItemTok =
                new int[count]; // first token after item i's trailing trivia (NL or next item/sep)
        int[] afterItemChar = new int[count];

        int[] itemStopTok = new int[count];
        for (int i = 0; i < count; i++) {
            ParserRuleContext item = allItems.get(from + i);
            int startTok = item.getStart().getTokenIndex();
            int stopTok = item.getStop().getTokenIndex();
            // If this item encloses an inner open-tail keep-sorted slice (e.g. match without else,
            // try without finally, or bodyless class implements), its closing #@ keep-sorted:off
            // sits just after item.stop and must travel with this item when reordered.
            for (KeepSortedSlice inner : allSlices) {
                if (inner == slice || inner.closedByEof()) {
                    continue;
                }
                if (inner.openTokenIdx() > startTok
                        && inner.openTokenIdx() < stopTok
                        && inner.closeTokenIdx() > stopTok
                        && inner.closeTokenIdx() < slice.closeTokenIdx()) {
                    stopTok = Math.max(stopTok, inner.closeTokenIdx());
                }
            }
            itemStopTok[i] = stopTok;
        }

        for (int i = 0; i < count; i++) {
            int stopTok = itemStopTok[i];
            int commaIdx =
                    (isComma && commas[from + i] >= 0 && commas[from + i] < slice.closeTokenIdx())
                            ? commas[from + i]
                            : -1;
            itemCommaTok[i] = commaIdx;

            int nextBoundaryTok =
                    (i + 1 < count)
                            ? allItems.get(from + i + 1).getStart().getTokenIndex()
                            : regionEndTok;

            // Collect inline multiline comments between item.stop and comma (if any).
            StringBuilder preSep = new StringBuilder();
            int scanFrom = stopTok + 1;
            if (commaIdx >= 0) {
                for (int t = stopTok + 1; t < commaIdx; t++) {
                    Token tok = tokens.get(t);
                    if (tok.getType() == BabbleLexer.MULTILINECOMMENT) {
                        preSep.append(' ').append(tok.getText());
                    } else if (tok.getType() == BabbleLexer.COMMENT) {
                        // Line comment before a comma on the next line: move to trailing comment.
                        trailingText[i] =
                                appendTrailing(trailingText[i], tok.getText().stripTrailing());
                        trailingLineComment[i] = true;
                    }
                }
                scanFrom = commaIdx + 1;
            }
            inlinePreSep[i] = preSep.toString();

            // Scan same-line trailing comments after item (and its comma) up to NL or next item.
            // For SEP lists, also stop at a same-line SEMICOLON that separates two items on one
            // line.
            int t = scanFrom;
            int trailingEndChar =
                    commaIdx >= 0
                            ? tokens.get(commaIdx).getStopIndex() + 1
                            : tokens.get(stopTok).getStopIndex() + 1;
            while (t < nextBoundaryTok && t < tokens.size()) {
                Token tok = tokens.get(t);
                int type = tok.getType();
                if (type == BabbleLexer.NL) {
                    break;
                }
                if (type == BabbleLexer.SEMICOLON) {
                    // Only treat semicolon as trailing if followed by NL/comment/end, otherwise it
                    // is the same-line separator to item i+1.
                    if (isSameLineSeparator(tokens, t, nextBoundaryTok)) {
                        break;
                    }
                    // Trailing redundant semicolon before NL/comment: absorb on same line if inside
                    // formatter:off, otherwise skip (Pass 2 drops it anyway).
                    if (slice.enclosedByFormatterOff()) {
                        preSep.append(';');
                        inlinePreSep[i] = preSep.toString();
                    }
                    trailingEndChar = tok.getStopIndex() + 1;
                    t++;
                    continue;
                }
                if (type == BabbleLexer.COMMENT) {
                    if (trailingPrefix[i] == null) {
                        trailingPrefix[i] =
                                tok.getStartIndex() > trailingEndChar
                                        ? source.substring(trailingEndChar, tok.getStartIndex())
                                        : "  ";
                    }
                    trailingText[i] =
                            appendTrailing(trailingText[i], tok.getText().stripTrailing());
                    trailingLineComment[i] = true;
                    trailingEndChar = tok.getStopIndex() + 1;
                    t++;
                    break;
                }
                if (type == BabbleLexer.MULTILINECOMMENT) {
                    // If another item follows on the same line after a separator, a multiline
                    // comment after the separator belongs to the NEXT item, not this one.
                    if (isComma && commaIdx >= 0 && hasItemOnSameLine(tokens, t, nextBoundaryTok)) {
                        break;
                    }
                    if (trailingPrefix[i] == null) {
                        trailingPrefix[i] =
                                tok.getStartIndex() > trailingEndChar
                                        ? source.substring(trailingEndChar, tok.getStartIndex())
                                        : "  ";
                    }
                    trailingText[i] = appendTrailing(trailingText[i], tok.getText());
                    trailingEndChar = tok.getStopIndex() + 1;
                    t++;
                    continue;
                }
                break;
            }
            afterItemTok[i] = t;
            afterItemChar[i] = trailingEndChar;
        }

        // Now split the gap before item 0 into [headerTrivia] + [item 0 leadingComments],
        // and each gap between item i and item i+1 into [slotSeparator i] + [item i+1
        // leadingComments],
        // and the tail after item count-1 into [footerTrivia].
        int firstStartTok = allItems.get(from).getStart().getTokenIndex();
        GapSplit headerAndFirst =
                splitHeaderGap(source, tokens, regionStartTok, regionStartChar, firstStartTok);
        String headerTrivia = headerAndFirst.prefix();

        String[] leadingComments = new String[count];
        leadingComments[0] = headerAndFirst.leadingComments();

        SlotSeparator[] separators = new SlotSeparator[count - 1];
        for (int i = 0; i < count - 1; i++) {
            int nextStartTok = allItems.get(from + i + 1).getStart().getTokenIndex();
            GapSplit between =
                    splitBetweenGap(
                            source,
                            tokens,
                            afterItemTok[i],
                            afterItemChar[i],
                            nextStartTok,
                            list.kind());
            leadingComments[i + 1] = between.leadingComments();
            separators[i] = between.separator();
        }

        // Footer trivia after the last item's line.
        int footerStartTok = afterItemTok[count - 1];
        int footerStartChar;
        boolean lastItemEndedWithNl = false;
        if (footerStartTok < regionEndTok
                && tokens.get(footerStartTok).getType() == BabbleLexer.NL) {
            footerStartChar = tokens.get(footerStartTok).getStopIndex() + 1;
            lastItemEndedWithNl = true;
        } else {
            footerStartChar = afterItemChar[count - 1];
        }
        String footerTrivia =
                footerStartChar < regionEndChar
                        ? source.substring(footerStartChar, regionEndChar)
                        : "";

        // Build SlotItems.
        List<SlotItem> items = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            ParserRuleContext item = allItems.get(from + i);
            int itemStartChar = item.getStart().getStartIndex();
            int itemStopChar = tokens.get(itemStopTok[i]).getStopIndex() + 1;
            String coreText = source.substring(itemStartChar, itemStopChar);
            int lineStart = lineStartOffset(source, itemStartChar);
            boolean startedOwnLine = isHorizontalWhitespace(source, lineStart, itemStartChar);
            String indent = startedOwnLine ? source.substring(lineStart, itemStartChar) : "";
            List<String> key = sortKey(item, tokens, trailingCommas);
            items.add(
                    new SlotItem(
                            i,
                            key,
                            leadingComments[i],
                            indent,
                            startedOwnLine,
                            coreText,
                            inlinePreSep[i],
                            trailingPrefix[i] != null ? trailingPrefix[i] : "  ",
                            trailingText[i],
                            trailingLineComment[i]));
        }

        // Stable sort by token-stream key.
        List<SlotItem> sorted = new ArrayList<>(items);
        sorted.sort((a, b) -> compareKeys(a.key(), b.key()));

        // Check if already in order!
        boolean changed = false;
        for (int i = 0; i < count; i++) {
            if (sorted.get(i).originalIndex() != i) {
                changed = true;
                break;
            }
        }
        if (!changed) {
            return null;
        }

        // Reassemble the sorted region.
        StringBuilder out = new StringBuilder();
        out.append(headerTrivia);
        String slot0Indent = items.get(0).firstLineIndent();
        boolean atLineStart = true;

        for (int slot = 0; slot < count; slot++) {
            SlotItem placed = sorted.get(slot);
            if (!placed.leadingComments().isEmpty()) {
                if (!atLineStart) {
                    out.append('\n');
                    atLineStart = true;
                }
                out.append(placed.leadingComments());
                // leadingComments either ends with '\n' (standalone comment lines) or is an inline
                // multiline comment on the same line.
                atLineStart = placed.leadingComments().endsWith("\n");
            }
            if (atLineStart) {
                String indent =
                        placed.startedOwnLine()
                                ? placed.firstLineIndent()
                                : (slot == 0
                                        ? slot0Indent
                                        : separators[slot - 1].nextLineOriginalIndent());
                out.append(indent);
            }
            out.append(placed.coreText());
            out.append(placed.inlinePreSepComment());
            if (isComma && (slot < count - 1 || sliceEndsWithComma)) {
                out.append(',');
            }
            if (placed.trailingComment() != null) {
                out.append(placed.trailingPrefix()).append(placed.trailingComment());
            }

            if (slot < count - 1) {
                SlotSeparator sep = separators[slot];
                SlotItem nextPlaced = sorted.get(slot + 1);
                boolean nextHasLineComment =
                        !nextPlaced.leadingComments().isEmpty()
                                && nextPlaced.leadingComments().endsWith("\n");
                if (sep.sameLine() && !placed.trailingIsLineComment() && !nextHasLineComment) {
                    out.append(sep.sameLineText());
                    atLineStart = false;
                } else {
                    int nls = sep.sameLine() ? 1 : Math.max(1, sep.newlineCount());
                    out.append("\n".repeat(nls));
                    atLineStart = true;
                }
            }
        }

        if (lastItemEndedWithNl || !footerTrivia.isEmpty() || !slice.closedByEof()) {
            out.append('\n');
        }
        out.append(footerTrivia);

        return new Replacement(regionStartChar, regionEndChar, out.toString());
    }

    private record GapSplit(String prefix, String leadingComments, SlotSeparator separator) {}

    /**
     * Splits the region between {@code #@ keep-sorted:on}'s newline and item 0's start into header
     * trivia (comments/blank lines before the last blank line) and item 0's attached leading
     * comments.
     */
    private static GapSplit splitHeaderGap(
            String source,
            List<Token> tokens,
            int regionStartTok,
            int regionStartChar,
            int firstItemStartTok) {
        int lastBlankEndChar = regionStartChar;
        int consecutiveNls = 0;
        for (int t = regionStartTok; t < firstItemStartTok; t++) {
            Token tok = tokens.get(t);
            if (tok.getType() == BabbleLexer.NL) {
                consecutiveNls++;
                if (consecutiveNls >= 2 || t == regionStartTok) {
                    lastBlankEndChar = tok.getStopIndex() + 1;
                }
            } else {
                consecutiveNls = 0;
            }
        }

        int firstItemStartChar = tokens.get(firstItemStartTok).getStartIndex();
        int firstItemLineStart = lineStartOffset(source, firstItemStartChar);

        String header =
                lastBlankEndChar > regionStartChar
                        ? source.substring(regionStartChar, lastBlankEndChar)
                        : "";
        int leadingEndChar =
                isHorizontalWhitespace(source, firstItemLineStart, firstItemStartChar)
                        ? firstItemLineStart
                        : firstItemStartChar;
        String leading =
                leadingEndChar > lastBlankEndChar
                        ? source.substring(lastBlankEndChar, leadingEndChar)
                        : "";
        return new GapSplit(header, leading, null);
    }

    /**
     * Splits the gap between item {@code i}'s trailing trivia and item {@code i+1}'s start into the
     * slot separator and item {@code i+1}'s attached leading comments.
     */
    private static GapSplit splitBetweenGap(
            String source,
            List<Token> tokens,
            int afterItemTok,
            int afterItemChar,
            int nextItemStartTok,
            ListKind kind) {
        int nextItemStartChar = tokens.get(nextItemStartTok).getStartIndex();
        int nextItemLineStart = lineStartOffset(source, nextItemStartChar);
        String nextIndent =
                isHorizontalWhitespace(source, nextItemLineStart, nextItemStartChar)
                        ? source.substring(nextItemLineStart, nextItemStartChar)
                        : "";

        // Count leading newlines starting at afterItemTok (ignoring any redundant semicolon right
        // before the newline).
        int t = afterItemTok;
        int nlCount = 0;
        int sepEndChar = afterItemChar;
        while (t < nextItemStartTok && tokens.get(t).getType() == BabbleLexer.NL) {
            nlCount++;
            sepEndChar = tokens.get(t).getStopIndex() + 1;
            t++;
        }

        if (nlCount == 0) {
            // Same-line separator!
            int sepTokEndChar = afterItemChar;
            if (kind == ListKind.SEP
                    && t < nextItemStartTok
                    && tokens.get(t).getType() == BabbleLexer.SEMICOLON) {
                sepTokEndChar = tokens.get(t).getStopIndex() + 1;
                t++;
            }
            // Include horizontal whitespace right after the separator token (e.g. "; " or ", ").
            int wsEnd = sepTokEndChar;
            while (wsEnd < nextItemStartChar
                    && (source.charAt(wsEnd) == ' ' || source.charAt(wsEnd) == '\t')) {
                wsEnd++;
            }
            String sameLineSep =
                    kind == ListKind.COMMA
                            ? source.substring(afterItemChar, wsEnd)
                            : (wsEnd > afterItemChar
                                    ? source.substring(afterItemChar, wsEnd)
                                    : (kind == ListKind.SEP ? "; " : " "));
            String leading =
                    nextItemStartChar > wsEnd ? source.substring(wsEnd, nextItemStartChar) : "";
            return new GapSplit("", leading, new SlotSeparator(true, sameLineSep, 0, nextIndent));
        }

        // Multi-line gap: everything from sepEndChar up to the start of nextItem's line (or
        // nextItemStartChar if an inline multiline comment precedes it on the same line) is
        // nextItem's leading comment block.
        int leadingEndChar =
                isHorizontalWhitespace(source, nextItemLineStart, nextItemStartChar)
                        ? nextItemLineStart
                        : nextItemStartChar;
        String leading =
                leadingEndChar > sepEndChar ? source.substring(sepEndChar, leadingEndChar) : "";
        return new GapSplit("", leading, new SlotSeparator(false, "", nlCount, nextIndent));
    }

    private static boolean isSameLineSeparator(List<Token> tokens, int semiIdx, int nextBoundary) {
        for (int i = semiIdx + 1; i < nextBoundary && i < tokens.size(); i++) {
            int type = tokens.get(i).getType();
            if (type == BabbleLexer.NL) {
                return false;
            }
        }
        return nextBoundary < tokens.size()
                && tokens.get(nextBoundary).getLine() == tokens.get(semiIdx).getLine();
    }

    private static boolean hasItemOnSameLine(List<Token> tokens, int tokIdx, int nextBoundary) {
        return nextBoundary < tokens.size()
                && tokens.get(nextBoundary).getLine() == tokens.get(tokIdx).getLine();
    }

    private static String appendTrailing(String existing, String addition) {
        return existing == null ? addition : existing + " " + addition;
    }

    private static int lineStartOffset(String source, int offset) {
        int i = Math.min(offset, source.length());
        while (i > 0 && source.charAt(i - 1) != '\n' && source.charAt(i - 1) != '\r') {
            i--;
        }
        return i;
    }

    private static boolean isHorizontalWhitespace(String source, int from, int to) {
        for (int i = from; i < to; i++) {
            char c = source.charAt(i);
            if (c != ' ' && c != '\t') {
                return false;
            }
        }
        return true;
    }

    // ---- Token-stream lexicographical key (BIP084-D4)

    static List<String> sortKey(
            ParserRuleContext item, List<Token> tokens, Set<Integer> trailingCommas) {
        int start = item.getStart().getTokenIndex();
        int stop = item.getStop().getTokenIndex();
        List<String> key = new ArrayList<>();
        for (int i = start; i <= stop && i < tokens.size(); i++) {
            Token tok = tokens.get(i);
            if (tok.getChannel() != Token.DEFAULT_CHANNEL) {
                continue;
            }
            int type = tok.getType();
            if (type == BabbleLexer.NL || type == BabbleLexer.SEMICOLON) {
                continue;
            }
            if (type == BabbleLexer.COMMA && trailingCommas.contains(i)) {
                continue;
            }
            key.add(tok.getText());
        }
        return key;
    }

    static int compareKeys(List<String> a, List<String> b) {
        int n = Math.min(a.size(), b.size());
        for (int i = 0; i < n; i++) {
            int cmp = a.get(i).compareTo(b.get(i));
            if (cmp != 0) {
                return cmp;
            }
        }
        return Integer.compare(a.size(), b.size());
    }

    private static Set<Integer> collectTrailingCommas(ParseTree tree) {
        Set<Integer> trailing = new HashSet<>();
        collectTrailingCommasWalk(tree, trailing);
        return trailing;
    }

    private static void collectTrailingCommasWalk(ParseTree node, Set<Integer> out) {
        if (node instanceof TerminalNode tn) {
            Token tok = tn.getSymbol();
            if (tok.getType() == BabbleLexer.COMMA
                    && tn.getParent() instanceof ParserRuleContext prc
                    && Formatter.trailingCommaClosingParen(prc, tn) != null) {
                out.add(tok.getTokenIndex());
            }
            return;
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            collectTrailingCommasWalk(node.getChild(i), out);
        }
    }
}
