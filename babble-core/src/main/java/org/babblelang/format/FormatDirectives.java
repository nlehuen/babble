package org.babblelang.format;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.script.ScriptException;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.babblelang.parser.BabbleLexer;
import org.babblelang.parser.BabbleParser;

/**
 * Parses and validates Babble's {@code #@} formatter directives ({@code BIP084}):
 *
 * <ul>
 *   <li>{@code #@ keep-sorted:on} / {@code #@ keep-sorted:off} (default {@code off})
 *   <li>{@code #@ formatter:off} / {@code #@ formatter:on} (default {@code on})
 * </ul>
 *
 * <p>Directives must be standalone comment lines matching one of the four exact strings (ignoring
 * trailing horizontal whitespace). Any unknown, misspelled, inline-trailing, redundant, unclosed
 * non-top-level, cross-boundary, or partially overlapping directive fails with a {@link
 * ScriptException} pointing at its exact source location.
 */
final class FormatDirectives {
    static final String KEEP_SORTED_ON_TEXT = "#@ keep-sorted:on";
    static final String KEEP_SORTED_OFF_TEXT = "#@ keep-sorted:off";
    static final String FORMATTER_ON_TEXT = "#@ formatter:on";
    static final String FORMATTER_OFF_TEXT = "#@ formatter:off";

    private FormatDirectives() {}

    enum DirectiveKind {
        KEEP_SORTED_ON,
        KEEP_SORTED_OFF,
        FORMATTER_ON,
        FORMATTER_OFF
    }

    enum ListKind {
        SEP,
        COMMA,
        CLAUSE
    }

    record DirectiveToken(DirectiveKind kind, Token token) {
        int tokenIndex() {
            return token.getTokenIndex();
        }
    }

    /**
     * A {@code #@ formatter:off} .. {@code #@ formatter:on} (or EOF) region.
     *
     * @param openTokenIdx token index of the {@code #@ formatter:off} comment
     * @param closeTokenIdx token index of the matching {@code #@ formatter:on} comment, or {@code
     *     eofTokenIdx} when closed implicitly by EOF
     * @param closedByEof true when no explicit {@code #@ formatter:on} closed this span
     */
    record DisabledSpan(int openTokenIdx, int closeTokenIdx, boolean closedByEof) {}

    /**
     * One homogeneous syntactic list in the parse tree ({@code BIP084-D3}).
     *
     * @param container the owning ANTLR rule context
     * @param kind separator kind ({@link ListKind#SEP}, {@link ListKind#COMMA}, or {@link
     *     ListKind#CLAUSE})
     * @param isTopLevelFile true only for {@link BabbleParser.FileContext}
     * @param hasOpenTail true for unparenthesized lists ({@code typeList}, {@code match} cases,
     *     {@code try} catches) whose closing directive may sit in the trailing trivia after the
     *     last item
     * @param rangeStartTok inclusive start token index of the list interior
     * @param rangeEndTok exclusive end token index of the list interior (including trailing trivia
     *     when {@code hasOpenTail} is true)
     * @param items homogeneous items in source order
     * @param commaTokens for {@link ListKind#COMMA}, the token index of the {@code ,} after each
     *     item, or {@code -1} if absent; empty otherwise
     */
    record SortableList(
            ParserRuleContext container,
            ListKind kind,
            boolean isTopLevelFile,
            boolean hasOpenTail,
            int rangeStartTok,
            int rangeEndTok,
            List<ParserRuleContext> items,
            int[] commaTokens) {
        int strictEndTok() {
            if (!hasOpenTail || items.isEmpty()) {
                return rangeEndTok;
            }
            return items.get(items.size() - 1).getStop().getTokenIndex() + 1;
        }

        boolean straddlesAnyItem(int tokIdx) {
            for (ParserRuleContext item : items) {
                int start = item.getStart().getTokenIndex();
                int stop = item.getStop().getTokenIndex();
                if (start < tokIdx && tokIdx < stop) {
                    return true;
                }
            }
            return false;
        }
    }

    /**
     * One validated {@code #@ keep-sorted:on} .. {@code #@ keep-sorted:off} (or EOF) slice inside a
     * single {@link SortableList}.
     */
    record KeepSortedSlice(
            SortableList list,
            int openTokenIdx,
            int closeTokenIdx,
            boolean closedByEof,
            int fromItem,
            int toItem,
            int depth,
            boolean enclosedByFormatterOff) {}

    record Plan(List<DisabledSpan> disabledSpans, List<KeepSortedSlice> slices) {
        static final Plan EMPTY = new Plan(List.of(), List.of());

        boolean hasKeepSorted() {
            return !slices.isEmpty();
        }
    }

    /** Quick linear check for whether any {@code #@} comment exists in the token stream. */
    static boolean hasAnyDirectiveComment(List<Token> tokens) {
        for (Token token : tokens) {
            if (token.getType() == BabbleLexer.COMMENT && token.getText().startsWith("#@")) {
                return true;
            }
        }
        return false;
    }

    /**
     * Scans, validates, and binds all {@code #@} directives in {@code tokens} against {@code file}.
     *
     * @throws ScriptException on any malformed, unknown, inline-trailing, redundant, unclosed,
     *     cross-boundary, or partially overlapping directive
     */
    static Plan plan(List<Token> tokens, BabbleParser.FileContext file, String sourceName)
            throws ScriptException {
        List<DirectiveToken> directives = scanDirectives(tokens, sourceName);
        if (directives.isEmpty()) {
            return Plan.EMPTY;
        }

        int eofIdx = findEofIndex(tokens);
        List<DisabledSpan> disabledSpans = buildDisabledSpans(directives, eofIdx, sourceName);

        if (file == null) {
            validateCommentOnlyKeepSorted(directives, sourceName);
            return new Plan(disabledSpans, List.of());
        }

        List<SortableList> lists = collectSortableLists(file, tokens, eofIdx);
        List<KeepSortedSlice> slices =
                bindKeepSortedSlices(directives, lists, disabledSpans, tokens, eofIdx, sourceName);

        return new Plan(disabledSpans, slices);
    }

    private static int findEofIndex(List<Token> tokens) {
        if (tokens.isEmpty()) {
            return 0;
        }
        Token last = tokens.get(tokens.size() - 1);
        return last.getType() == Token.EOF ? last.getTokenIndex() : tokens.size();
    }

    private static List<DirectiveToken> scanDirectives(List<Token> tokens, String sourceName)
            throws ScriptException {
        List<DirectiveToken> result = new ArrayList<>();
        for (int i = 0; i < tokens.size(); i++) {
            Token tok = tokens.get(i);
            if (tok.getType() != BabbleLexer.COMMENT) {
                continue;
            }
            String text = tok.getText().stripTrailing();
            if (!text.startsWith("#@")) {
                continue;
            }
            DirectiveKind kind =
                    switch (text) {
                        case KEEP_SORTED_ON_TEXT -> DirectiveKind.KEEP_SORTED_ON;
                        case KEEP_SORTED_OFF_TEXT -> DirectiveKind.KEEP_SORTED_OFF;
                        case FORMATTER_ON_TEXT -> DirectiveKind.FORMATTER_ON;
                        case FORMATTER_OFF_TEXT -> DirectiveKind.FORMATTER_OFF;
                        default ->
                                throw error(
                                        "Unknown or invalid formatter directive: " + text,
                                        sourceName,
                                        tok);
                    };
            if (!isStandaloneLine(tokens, i)) {
                throw error(
                        "Formatter directive must be on its own line: " + text, sourceName, tok);
            }
            result.add(new DirectiveToken(kind, tok));
        }
        return result;
    }

    private static boolean isStandaloneLine(List<Token> tokens, int idx) {
        if (idx == 0) {
            return true;
        }
        return tokens.get(idx - 1).getType() == BabbleLexer.NL;
    }

    private static List<DisabledSpan> buildDisabledSpans(
            List<DirectiveToken> directives, int eofIdx, String sourceName) throws ScriptException {
        List<DisabledSpan> spans = new ArrayList<>();
        DirectiveToken open = null;
        for (DirectiveToken d : directives) {
            if (d.kind() == DirectiveKind.FORMATTER_OFF) {
                if (open != null) {
                    throw error(
                            "Redundant '" + FORMATTER_OFF_TEXT + "' directive",
                            sourceName,
                            d.token());
                }
                open = d;
            } else if (d.kind() == DirectiveKind.FORMATTER_ON) {
                if (open == null) {
                    throw error(
                            "Redundant '" + FORMATTER_ON_TEXT + "' directive",
                            sourceName,
                            d.token());
                }
                spans.add(new DisabledSpan(open.tokenIndex(), d.tokenIndex(), false));
                open = null;
            }
        }
        if (open != null) {
            spans.add(new DisabledSpan(open.tokenIndex(), eofIdx, true));
        }
        return spans;
    }

    private static void validateCommentOnlyKeepSorted(
            List<DirectiveToken> directives, String sourceName) throws ScriptException {
        boolean on = false;
        for (DirectiveToken d : directives) {
            if (d.kind() == DirectiveKind.KEEP_SORTED_ON) {
                if (on) {
                    throw error(
                            "Redundant '" + KEEP_SORTED_ON_TEXT + "' directive",
                            sourceName,
                            d.token());
                }
                on = true;
            } else if (d.kind() == DirectiveKind.KEEP_SORTED_OFF) {
                if (!on) {
                    throw error(
                            "Unmatched '" + KEEP_SORTED_OFF_TEXT + "' directive",
                            sourceName,
                            d.token());
                }
                on = false;
            }
        }
    }

    // ---- Homogeneous syntactic list discovery (BIP084-D3)

    private static List<SortableList> collectSortableLists(
            BabbleParser.FileContext file, List<Token> tokens, int eofIdx) {
        List<SortableList> lists = new ArrayList<>();
        collectListsWalk(file, tokens, eofIdx, lists);
        return lists;
    }

    private static void collectListsWalk(
            ParseTree node, List<Token> tokens, int eofIdx, List<SortableList> out) {
        if (node instanceof BabbleParser.FileContext file) {
            out.add(
                    new SortableList(
                            file,
                            ListKind.SEP,
                            true,
                            false,
                            0,
                            eofIdx,
                            castItems(file.expression()),
                            new int[0]));
        } else if (node instanceof BabbleParser.BlockContext blk) {
            int start = blk.getStart().getTokenIndex() + 1;
            int end = blk.getStop().getTokenIndex();
            out.add(
                    new SortableList(
                            blk,
                            ListKind.SEP,
                            false,
                            false,
                            start,
                            end,
                            castItems(blk.expression()),
                            new int[0]));
        } else if (node instanceof BabbleParser.AxiomMembersContext members) {
            ParserRuleContext parent = members.getParent();
            int pos = parent != null ? parent.children.indexOf(members) : -1;
            if (pos > 0 && pos + 1 < parent.getChildCount()) {
                Token lparen = findPrecedingParen(parent, pos, BabbleLexer.LPAREN);
                Token rparen = findFollowingParen(parent, pos, BabbleLexer.RPAREN);
                if (lparen != null && rparen != null) {
                    out.add(
                            new SortableList(
                                    members,
                                    ListKind.SEP,
                                    false,
                                    false,
                                    lparen.getTokenIndex() + 1,
                                    rparen.getTokenIndex(),
                                    castItems(members.axiomMember()),
                                    new int[0]));
                }
            }
        } else if (node instanceof BabbleParser.CallParametersContext ctx) {
            addCommaList(ctx, ctx.LPAREN(), ctx.RPAREN(), ctx.callParameter(), tokens, out);
        } else if (node instanceof BabbleParser.OverloadExpressionContext ctx) {
            addCommaList(ctx, ctx.LPAREN(), ctx.RPAREN(), ctx.expression(), tokens, out);
        } else if (node instanceof BabbleParser.OverloadTypeContext ctx) {
            addCommaList(ctx, ctx.LPAREN(), ctx.RPAREN(), ctx.type(), tokens, out);
        } else if (node instanceof BabbleParser.AxiomValueHeadContext ctx
                && ctx.OVERLOAD() != null) {
            addCommaList(ctx, ctx.LPAREN(), ctx.RPAREN(), ctx.type(), tokens, out);
        } else if (node instanceof BabbleParser.ClassParametersContext ctx) {
            addSplitParamLists(
                    ctx,
                    ctx.LPAREN(),
                    ctx.RPAREN(),
                    ctx.kwSep,
                    ctx.classParam(),
                    ctx.kwParam,
                    tokens,
                    out);
        } else if (node instanceof BabbleParser.FnParametersContext ctx) {
            addSplitParamLists(
                    ctx,
                    ctx.LPAREN(),
                    ctx.RPAREN(),
                    ctx.kwSep,
                    ctx.fnParam(),
                    ctx.kwParam,
                    tokens,
                    out);
        } else if (node instanceof BabbleParser.FnTypeParametersContext ctx) {
            addSplitParamLists(
                    ctx,
                    ctx.LPAREN(),
                    ctx.RPAREN(),
                    ctx.kwSep,
                    ctx.fnTypeParam(),
                    ctx.kwParam,
                    tokens,
                    out);
        } else if (node instanceof BabbleParser.TypeParametersContext ctx && ctx.LPAREN() != null) {
            addCommaList(ctx, ctx.LPAREN(), ctx.RPAREN(), ctx.typeParam(), tokens, out);
        } else if (node instanceof BabbleParser.TypeArgumentsContext ctx && ctx.LPAREN() != null) {
            addCommaList(ctx, ctx.LPAREN(), ctx.RPAREN(), ctx.typeArg(), tokens, out);
        } else if (node instanceof BabbleParser.TypeListContext ctx) {
            Token kw = findPrecedingKeyword(ctx);
            if (kw != null) {
                int start = kw.getTokenIndex() + 1;
                int end = nextCodeTokenIndex(tokens, ctx.getStop().getTokenIndex(), eofIdx);
                List<ParserRuleContext> items = castItems(ctx.type());
                out.add(
                        new SortableList(
                                ctx,
                                ListKind.COMMA,
                                false,
                                true,
                                start,
                                end,
                                items,
                                findCommaTokens(items, end, tokens)));
            }
        } else if (node instanceof BabbleParser.CallingClauseContext ctx && ctx.LPAREN() != null) {
            addCommaList(ctx, ctx.LPAREN(), ctx.RPAREN(), ctx.ident(), tokens, out);
        } else if (node instanceof BabbleParser.PatternArgsContext ctx) {
            int start = ctx.LPAREN().getSymbol().getTokenIndex() + 1;
            int end =
                    ctx.restPattern() != null
                            ? ctx.restPattern().getStart().getTokenIndex()
                            : ctx.RPAREN().getSymbol().getTokenIndex();
            List<ParserRuleContext> items = castItems(ctx.patternArg());
            out.add(
                    new SortableList(
                            ctx,
                            ListKind.COMMA,
                            false,
                            false,
                            start,
                            end,
                            items,
                            findCommaTokens(items, end, tokens)));
        } else if (node instanceof BabbleParser.DefTuplePatternContext ctx) {
            addCommaList(ctx, ctx.LPAREN(), ctx.RPAREN(), ctx.defTupleElem(), tokens, out);
        } else if (node instanceof BabbleParser.DefRecordPatternContext ctx) {
            int start = ctx.LPAREN().getSymbol().getTokenIndex() + 1;
            int end =
                    ctx.rest != null
                            ? ctx.rest.getTokenIndex()
                            : ctx.RPAREN().getSymbol().getTokenIndex();
            List<ParserRuleContext> items = castItems(ctx.defRecordArg());
            out.add(
                    new SortableList(
                            ctx,
                            ListKind.COMMA,
                            false,
                            false,
                            start,
                            end,
                            items,
                            findCommaTokens(items, end, tokens)));
        } else if (node instanceof BabbleParser.ScalarBoundsContext ctx) {
            addCommaList(ctx, ctx.LPAREN(), ctx.RPAREN(), ctx.scalarConstraint(), tokens, out);
        } else if (node instanceof BabbleParser.MatchExpressionContext ctx) {
            int start = ctx.scrutinee.getStop().getTokenIndex() + 1;
            boolean hasElse = ctx.elseClause() != null;
            int end =
                    hasElse
                            ? ctx.elseClause().getStart().getTokenIndex()
                            : nextCodeTokenIndex(tokens, ctx.getStop().getTokenIndex(), eofIdx);
            out.add(
                    new SortableList(
                            ctx,
                            ListKind.CLAUSE,
                            false,
                            !hasElse,
                            start,
                            end,
                            castItems(ctx.caseClause()),
                            new int[0]));
        } else if (node instanceof BabbleParser.TryExpressionContext ctx
                && !ctx.catchClause().isEmpty()) {
            int start = ctx.tryBlock.getStop().getTokenIndex() + 1;
            boolean hasFinally = ctx.FINALLY() != null;
            int end =
                    hasFinally
                            ? ctx.FINALLY().getSymbol().getTokenIndex()
                            : nextCodeTokenIndex(tokens, ctx.getStop().getTokenIndex(), eofIdx);
            out.add(
                    new SortableList(
                            ctx,
                            ListKind.CLAUSE,
                            false,
                            !hasFinally,
                            start,
                            end,
                            castItems(ctx.catchClause()),
                            new int[0]));
        }

        for (int i = 0; i < node.getChildCount(); i++) {
            collectListsWalk(node.getChild(i), tokens, eofIdx, out);
        }
    }

    private static void addCommaList(
            ParserRuleContext container,
            TerminalNode lparen,
            TerminalNode rparen,
            List<? extends ParserRuleContext> rawItems,
            List<Token> tokens,
            List<SortableList> out) {
        if (lparen == null || rparen == null) {
            return;
        }
        int start = lparen.getSymbol().getTokenIndex() + 1;
        int end = rparen.getSymbol().getTokenIndex();
        List<ParserRuleContext> items = castItems(rawItems);
        out.add(
                new SortableList(
                        container,
                        ListKind.COMMA,
                        false,
                        false,
                        start,
                        end,
                        items,
                        findCommaTokens(items, end, tokens)));
    }

    private static void addSplitParamLists(
            ParserRuleContext container,
            TerminalNode lparen,
            TerminalNode rparen,
            Token kwSep,
            List<? extends ParserRuleContext> allParams,
            List<? extends ParserRuleContext> kwParams,
            List<Token> tokens,
            List<SortableList> out) {
        if (lparen == null || rparen == null) {
            return;
        }
        int openIdx = lparen.getSymbol().getTokenIndex() + 1;
        int closeIdx = rparen.getSymbol().getTokenIndex();
        if (kwSep == null) {
            List<ParserRuleContext> items = castItems(allParams);
            out.add(
                    new SortableList(
                            container,
                            ListKind.COMMA,
                            false,
                            false,
                            openIdx,
                            closeIdx,
                            items,
                            findCommaTokens(items, closeIdx, tokens)));
            return;
        }
        int sepIdx = kwSep.getTokenIndex();
        List<ParserRuleContext> positional = new ArrayList<>();
        for (ParserRuleContext p : allParams) {
            if (p.getStart().getTokenIndex() < sepIdx) {
                positional.add(p);
            }
        }
        out.add(
                new SortableList(
                        container,
                        ListKind.COMMA,
                        false,
                        false,
                        openIdx,
                        sepIdx,
                        positional,
                        findCommaTokens(positional, sepIdx, tokens)));

        List<ParserRuleContext> kwItems = castItems(kwParams);
        int kwStart = sepIdx + 1;
        if (!kwItems.isEmpty()) {
            // Advance past the ',' directly following '...' so a directive cannot sit before it.
            int firstKw = kwItems.get(0).getStart().getTokenIndex();
            for (int i = sepIdx + 1; i < firstKw; i++) {
                if (tokens.get(i).getType() == BabbleLexer.COMMA) {
                    kwStart = i + 1;
                    break;
                }
            }
        }
        out.add(
                new SortableList(
                        container,
                        ListKind.COMMA,
                        false,
                        false,
                        kwStart,
                        closeIdx,
                        kwItems,
                        findCommaTokens(kwItems, closeIdx, tokens)));
    }

    private static List<ParserRuleContext> castItems(List<? extends ParserRuleContext> raw) {
        List<ParserRuleContext> items = new ArrayList<>(raw.size());
        items.addAll(raw);
        return items;
    }

    private static Token findPrecedingParen(ParserRuleContext parent, int pos, int tokenType) {
        for (int i = pos - 1; i >= 0; i--) {
            if (parent.getChild(i) instanceof TerminalNode tn
                    && tn.getSymbol().getType() == tokenType) {
                return tn.getSymbol();
            }
        }
        return null;
    }

    private static Token findFollowingParen(ParserRuleContext parent, int pos, int tokenType) {
        for (int i = pos + 1; i < parent.getChildCount(); i++) {
            if (parent.getChild(i) instanceof TerminalNode tn
                    && tn.getSymbol().getType() == tokenType) {
                return tn.getSymbol();
            }
        }
        return null;
    }

    private static Token findPrecedingKeyword(BabbleParser.TypeListContext ctx) {
        ParserRuleContext parent = ctx.getParent();
        if (parent == null) {
            return null;
        }
        int pos = parent.children.indexOf(ctx);
        for (int i = pos - 1; i >= 0; i--) {
            if (parent.getChild(i) instanceof TerminalNode tn) {
                int type = tn.getSymbol().getType();
                if (type == BabbleLexer.IMPLEMENTS || type == BabbleLexer.EXTENDS) {
                    return tn.getSymbol();
                }
            }
        }
        return null;
    }

    private static int nextCodeTokenIndex(List<Token> tokens, int afterIdx, int eofIdx) {
        for (int i = afterIdx + 1; i < tokens.size(); i++) {
            Token tok = tokens.get(i);
            if (tok.getType() == Token.EOF) {
                return tok.getTokenIndex();
            }
            if (tok.getChannel() == Token.DEFAULT_CHANNEL && tok.getType() != BabbleLexer.NL) {
                return tok.getTokenIndex();
            }
        }
        return eofIdx;
    }

    private static int[] findCommaTokens(
            List<ParserRuleContext> items, int rangeEndTok, List<Token> tokens) {
        int[] commas = new int[items.size()];
        for (int i = 0; i < items.size(); i++) {
            int searchStart = items.get(i).getStop().getTokenIndex() + 1;
            int searchEnd =
                    (i + 1 < items.size())
                            ? items.get(i + 1).getStart().getTokenIndex()
                            : rangeEndTok;
            int found = -1;
            for (int t = searchStart; t < searchEnd && t < tokens.size(); t++) {
                if (tokens.get(t).getType() == BabbleLexer.COMMA) {
                    found = t;
                    break;
                }
            }
            commas[i] = found;
        }
        return commas;
    }

    // ---- Per-list keep-sorted binding, validation, and orthogonality checks

    private static List<KeepSortedSlice> bindKeepSortedSlices(
            List<DirectiveToken> directives,
            List<SortableList> lists,
            List<DisabledSpan> disabledSpans,
            List<Token> tokens,
            int eofIdx,
            String sourceName)
            throws ScriptException {
        // Track currently open keep-sorted:on directive per SortableList.
        Map<SortableList, DirectiveToken> openByList = new HashMap<>();
        List<RawSlice> rawSlices = new ArrayList<>();

        for (DirectiveToken d : directives) {
            if (d.kind() != DirectiveKind.KEEP_SORTED_ON
                    && d.kind() != DirectiveKind.KEEP_SORTED_OFF) {
                continue;
            }
            int tokIdx = d.tokenIndex();
            if (d.kind() == DirectiveKind.KEEP_SORTED_ON) {
                SortableList owner = findOwnerForOn(lists, tokIdx);
                if (owner == null || owner.straddlesAnyItem(tokIdx)) {
                    throw error(
                            "'"
                                    + KEEP_SORTED_ON_TEXT
                                    + "' must appear between items of a homogeneous list",
                            sourceName,
                            d.token());
                }
                if (openByList.containsKey(owner)) {
                    throw error(
                            "Redundant '" + KEEP_SORTED_ON_TEXT + "' directive",
                            sourceName,
                            d.token());
                }
                validateCommaBeforeOpen(owner, tokIdx, sourceName, d.token());
                openByList.put(owner, d);
            } else {
                SortableList owner = findOwnerForOff(openByList, tokIdx);
                if (owner == null || owner.straddlesAnyItem(tokIdx)) {
                    throw error(
                            "Unmatched '" + KEEP_SORTED_OFF_TEXT + "' directive",
                            sourceName,
                            d.token());
                }
                DirectiveToken open = openByList.remove(owner);
                if (open == null) {
                    throw error(
                            "Unmatched '" + KEEP_SORTED_OFF_TEXT + "' directive",
                            sourceName,
                            d.token());
                }
                rawSlices.add(new RawSlice(owner, open.token(), tokIdx, false));
            }
        }

        // Remaining open directives: allowed only at top-level FileContext (EOF auto-close).
        for (Map.Entry<SortableList, DirectiveToken> entry : openByList.entrySet()) {
            SortableList owner = entry.getKey();
            DirectiveToken open = entry.getValue();
            if (owner.isTopLevelFile()) {
                rawSlices.add(new RawSlice(owner, open.token(), eofIdx, true));
            } else {
                throw error(
                        "Unclosed '" + KEEP_SORTED_ON_TEXT + "' directive",
                        sourceName,
                        open.token());
            }
        }

        // Compute nesting depth and validate orthogonality with formatter:off spans.
        List<KeepSortedSlice> slices = new ArrayList<>(rawSlices.size());
        for (RawSlice raw : rawSlices) {
            int openIdx = raw.openToken().getTokenIndex();
            int closeIdx = raw.closeTokenIdx();
            int depth = 0;
            for (RawSlice other : rawSlices) {
                if (other == raw) {
                    continue;
                }
                int otherOpen = other.openToken().getTokenIndex();
                int otherClose = other.closeTokenIdx();
                if (otherOpen < openIdx && closeIdx < otherClose) {
                    depth++;
                }
            }

            List<ParserRuleContext> items = raw.list().items();
            int fromItem = items.size();
            int toItem = items.size();
            for (int i = 0; i < items.size(); i++) {
                int itemStart = items.get(i).getStart().getTokenIndex();
                if (itemStart > openIdx) {
                    fromItem = i;
                    break;
                }
            }
            for (int i = fromItem; i < items.size(); i++) {
                int itemStop = items.get(i).getStop().getTokenIndex();
                if (itemStop >= closeIdx) {
                    toItem = i;
                    break;
                }
            }

            boolean enclosedByDisabled =
                    validateDisabledOrthogonality(
                            raw, fromItem, toItem, disabledSpans, tokens, sourceName);

            slices.add(
                    new KeepSortedSlice(
                            raw.list(),
                            openIdx,
                            closeIdx,
                            raw.closedByEof(),
                            fromItem,
                            toItem,
                            depth,
                            enclosedByDisabled));
        }

        return slices;
    }

    private record RawSlice(
            SortableList list, Token openToken, int closeTokenIdx, boolean closedByEof) {}

    private static SortableList findOwnerForOn(List<SortableList> lists, int tokIdx) {
        SortableList best = null;
        int bestSpan = Integer.MAX_VALUE;
        for (SortableList list : lists) {
            int end = list.strictEndTok();
            if (tokIdx >= list.rangeStartTok() && tokIdx < end) {
                int span = list.rangeEndTok() - list.rangeStartTok();
                if (span < bestSpan) {
                    best = list;
                    bestSpan = span;
                }
            }
        }
        return best;
    }

    private static SortableList findOwnerForOff(
            Map<SortableList, DirectiveToken> openByList, int tokIdx) {
        // First prefer an already-open list containing tokIdx (allowing open-tail matches for
        // match/try/typeList).
        SortableList bestOpen = null;
        int bestOpenSpan = Integer.MAX_VALUE;
        for (SortableList list : openByList.keySet()) {
            if (tokIdx >= list.rangeStartTok() && tokIdx < list.rangeEndTok()) {
                int span = list.rangeEndTok() - list.rangeStartTok();
                if (span < bestOpenSpan) {
                    bestOpen = list;
                    bestOpenSpan = span;
                }
            }
        }
        if (bestOpen != null) {
            return bestOpen;
        }
        return null;
    }

    private static void validateCommaBeforeOpen(
            SortableList owner, int openIdx, String sourceName, Token openToken)
            throws ScriptException {
        if (owner.kind() != ListKind.COMMA) {
            return;
        }
        List<ParserRuleContext> items = owner.items();
        int[] commas = owner.commaTokens();
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).getStop().getTokenIndex() < openIdx && commas[i] > openIdx) {
                throw error(
                        "'" + KEEP_SORTED_ON_TEXT + "' cannot appear between an item and its comma",
                        sourceName,
                        openToken);
            }
        }
    }

    /**
     * Enforces {@code BIP084-D6}: a {@code #@ formatter:off} span overlapping a {@code keep-sorted}
     * slice must either fully enclose the slice or sit strictly inside a single item.
     *
     * @return true if a {@code DisabledSpan} fully encloses this slice
     */
    private static boolean validateDisabledOrthogonality(
            RawSlice raw,
            int fromItem,
            int toItem,
            List<DisabledSpan> disabledSpans,
            List<Token> tokens,
            String sourceName)
            throws ScriptException {
        int sliceOpen = raw.openToken().getTokenIndex();
        int sliceClose = raw.closeTokenIdx();
        boolean enclosed = false;

        for (DisabledSpan ds : disabledSpans) {
            int dOpen = ds.openTokenIdx();
            int dClose = ds.closeTokenIdx();

            // Disjoint?
            if (dClose <= sliceOpen || dOpen >= sliceClose) {
                continue;
            }
            // Fully encloses the keep-sorted slice?
            boolean coversStart = dOpen < sliceOpen;
            boolean coversEnd =
                    ds.closedByEof()
                            ? (raw.closedByEof() || dClose >= sliceClose)
                            : dClose > sliceClose;
            if (coversStart && coversEnd) {
                enclosed = true;
                continue;
            }
            // Strictly inside a single item of the slice?
            boolean insideSingleItem = false;
            List<ParserRuleContext> items = raw.list().items();
            for (int i = fromItem; i < toItem; i++) {
                int itemStart = items.get(i).getStart().getTokenIndex();
                int itemStop = items.get(i).getStop().getTokenIndex();
                if (itemStart < dOpen && !ds.closedByEof() && dClose < itemStop) {
                    insideSingleItem = true;
                    break;
                }
            }
            if (!insideSingleItem) {
                Token culprit =
                        dOpen > sliceOpen && dOpen < tokens.size()
                                ? tokens.get(dOpen)
                                : raw.openToken();
                throw error(
                        "'"
                                + FORMATTER_OFF_TEXT
                                + "' cannot partially overlap a '"
                                + KEEP_SORTED_ON_TEXT
                                + "' region across item boundaries",
                        sourceName,
                        culprit);
            }
        }
        return enclosed;
    }

    private static ScriptException error(String message, String sourceName, Token token) {
        return new ScriptException(
                message, sourceName, token.getLine(), token.getCharPositionInLine() + 1);
    }
}
