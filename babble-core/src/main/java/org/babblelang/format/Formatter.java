package org.babblelang.format;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.script.ScriptException;
import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.parser.BabbleLexer;
import org.babblelang.parser.BabbleParser;

/**
 * Babble's code formatter, behind the {@code babblefmt} command.
 *
 * <p>It keeps the line breaks of the source, and settles everything else: indentation (four spaces
 * a level, from the nesting of parentheses, plus one level for a line continuing an expression),
 * the spaces between tokens, blank lines (one at most, none at the edges of a block), semicolons
 * (only between two expressions of one line), trailing spaces, and the alignment of comments ending
 * consecutive lines. A block's opening parenthesis is brought back on the line of what it belongs
 * to, as are {@code else} and {@code static}.
 *
 * <p>It works on the tokens, comments included, and reads in the parse tree what each one is: a
 * call's parenthesis or a block's, a newline separating expressions or continuing one. The result
 * is parsed again, and must give the same tree.
 */
public final class Formatter {
    private static final int INDENT = 4;

    /** The least space between code and the comment ending its line. */
    private static final int BEFORE_COMMENT = 2;

    private static final int OPEN = BabbleLexer.LPAREN;
    private static final int CLOSE = BabbleLexer.RPAREN;

    /** What a newline does. The first is the default, for a text with no tree: only comments. */
    private static final byte SEPARATES = 0;

    /** Continues an expression: the next line is indented one level more. */
    private static final byte CONTINUES = 1;

    /** Continues a list between parentheses, which indent it already. */
    private static final byte IN_LIST = 2;

    /** Before a block's parenthesis, {@code else} or {@code static}: not kept. */
    private static final byte JOINS = 3;

    private final String source;
    private final List<Token> tokens;
    private final List<FormatDirectives.DisabledSpan> disabledSpans;
    private final byte[] newlines;

    /** The semicolons to keep: those between two expressions of one line. */
    private final boolean[] keptSemicolons;

    private final boolean[] callParentheses;

    /** The "-" of a negation, which sticks to its operand: {@code -x}. */
    private final boolean[] unaryMinus;

    /** The "..." / "?..." of a variadic parameter, which sticks to its type: {@code T...}. */
    private final boolean[] restEllipsis;

    /** The "..." of a spread call argument, which sticks to its operand: {@code ...e}. */
    private final boolean[] spreadEllipsis;

    /** For each "(", the token whose line gives the indentation of what it encloses. */
    private final int[] anchors;

    /**
     * For each trailing "," before ")" in a comma-separated list, the token index of its enclosing
     * "(" and ")", or {@code -1} when not a trailing comma.
     */
    private final int[] trailingCommaOpen;

    private final int[] trailingCommaClose;

    /** Tokens of an empty {@code ()} body on a {@code record}/{@code class} omitted by D2. */
    private final boolean[] omittedTokens;

    private final List<Line> lines = new ArrayList<>();
    private final Line[] lineOf;

    /** The indentation of the lines holding the anchors of the open parentheses. */
    private final Deque<Integer> open = new ArrayDeque<>();

    private static final class Line {
        final List<Token> items = new ArrayList<>();
        final boolean continuation;
        final String rawText;
        int indent;

        Line(boolean continuation) {
            this(continuation, null);
        }

        Line(boolean continuation, String rawText) {
            this.continuation = continuation;
            this.rawText = rawText;
        }

        boolean verbatim() {
            return rawText != null;
        }

        boolean blank() {
            return rawText == null && items.isEmpty();
        }

        /** The comment ending the line, after some code. */
        Token trailingComment() {
            if (verbatim() || items.size() <= 1) {
                return null;
            }
            Token last = items.get(items.size() - 1);
            return last.getType() == BabbleLexer.COMMENT ? last : null;
        }
    }

    private Formatter(
            String source,
            List<Token> tokens,
            BabbleParser.FileContext file,
            List<FormatDirectives.DisabledSpan> disabledSpans) {
        this.source = source;
        this.tokens = tokens;
        this.disabledSpans = disabledSpans;
        newlines = new byte[tokens.size()];
        keptSemicolons = new boolean[tokens.size()];
        callParentheses = new boolean[tokens.size()];
        unaryMinus = new boolean[tokens.size()];
        restEllipsis = new boolean[tokens.size()];
        spreadEllipsis = new boolean[tokens.size()];
        anchors = new int[tokens.size()];
        trailingCommaOpen = new int[tokens.size()];
        trailingCommaClose = new int[tokens.size()];
        Arrays.fill(trailingCommaOpen, -1);
        Arrays.fill(trailingCommaClose, -1);
        omittedTokens = new boolean[tokens.size()];
        lineOf = new Line[tokens.size()];
        if (file != null) {
            annotate(file);
        }
    }

    public static String format(String source) throws ScriptException {
        return format(source, "<input>");
    }

    /**
     * @param sourceName the name of the text in error messages
     * @throws ScriptException on a lexical, syntax, or {@code #@} formatter-directive error: only a
     *     valid text is formatted
     * @throws IllegalStateException if the result does not parse as the source does, which is a bug
     *     of the formatter: the source is then best left as it is
     */
    public static String format(String source, String sourceName) throws ScriptException {
        Lexed lexed = lex(source);
        BabbleParser.FileContext file;
        try {
            file = BabbleScriptEngine.parseSource(source, sourceName);
        } catch (ScriptException e) {
            if (!lexed.valid || lexed.code) {
                throw e;
            }
            // Comments and nothing else: not a program, but something to format.
            file = null;
        }
        if (!FormatDirectives.hasAnyDirectiveComment(lexed.tokens)) {
            String result = new Formatter(source, lexed.tokens, file, List.of()).run();
            check(lexed, file, FormatDirectives.Plan.EMPTY, result, sourceName);
            return result;
        }

        // Validate all #@ directives on the original parse tree so errors carry exact source lines.
        FormatDirectives.Plan sourcePlan = FormatDirectives.plan(lexed.tokens, file, sourceName);
        String pass1 = new Formatter(source, lexed.tokens, file, sourcePlan.disabledSpans()).run();
        String result;
        if (file != null && sourcePlan.hasKeepSorted()) {
            String sorted = KeepSorted.sort(pass1, sourceName);
            Lexed sortedLexed = lex(sorted);
            BabbleParser.FileContext sortedFile =
                    BabbleScriptEngine.parseSource(sorted, sourceName);
            FormatDirectives.Plan sortedPlan =
                    FormatDirectives.plan(sortedLexed.tokens, sortedFile, sourceName);
            result =
                    new Formatter(
                                    sorted,
                                    sortedLexed.tokens,
                                    sortedFile,
                                    sortedPlan.disabledSpans())
                            .run();
        } else {
            result = pass1;
        }
        check(lexed, file, sourcePlan, result, sourceName);
        return result;
    }

    record Lexed(List<Token> tokens, boolean valid, boolean code, int comments) {}

    /** All the tokens of a text, comments included. */
    static Lexed lex(String source) {
        BabbleLexer lexer = new BabbleLexer(CharStreams.fromString(source));
        boolean[] failed = {false};
        lexer.removeErrorListeners();
        lexer.addErrorListener(
                new BaseErrorListener() {
                    @Override
                    public void syntaxError(
                            Recognizer<?, ?> recognizer,
                            Object offendingSymbol,
                            int line,
                            int charPositionInLine,
                            String msg,
                            RecognitionException e) {
                        failed[0] = true;
                    }
                });
        CommonTokenStream stream = new CommonTokenStream(lexer);
        stream.fill();
        boolean code = false;
        int comments = 0;
        for (Token token : stream.getTokens()) {
            if (isComment(token)) {
                comments++;
            } else {
                code |=
                        token.getType() != BabbleLexer.NL
                                && token.getType() != BabbleLexer.SEMICOLON
                                && token.getType() != Token.EOF;
            }
        }
        return new Lexed(stream.getTokens(), !failed[0], code, comments);
    }

    static boolean isComment(Token token) {
        return token.getType() == BabbleLexer.COMMENT
                || token.getType() == BabbleLexer.MULTILINECOMMENT;
    }

    // ---- What the tree says of the tokens

    private void annotate(ParseTree node) {
        if (node instanceof BabbleParser.BlockContext blk
                && blk.getParent() instanceof BabbleParser.ClassExpressionContext cls
                && cls.classBlock == blk
                && blk.expression().isEmpty()
                && !(cls.staticBlock == null
                        && cls.getParent() instanceof BabbleParser.CallContext call
                        && call.nonOrExpr() == cls)) {
            int openIdx = blk.getStart().getTokenIndex();
            int closeIdx = blk.getStop().getTokenIndex();
            if (!hasCommentInTokenRange(openIdx, closeIdx)) {
                omittedTokens[openIdx] = true;
                omittedTokens[closeIdx] = true;
                return;
            }
        }
        if (node instanceof TerminalNode terminal) {
            Token token = terminal.getSymbol();
            int index = token.getTokenIndex();
            ParseTree parent = terminal.getParent();
            if (token.getType() == BabbleLexer.NL) {
                newlines[index] = newline(parent);
            } else if (token.getType() == BabbleLexer.COMMA
                    && parent instanceof ParserRuleContext prc) {
                TerminalNode closeNode = trailingCommaClosingParen(prc, terminal);
                if (closeNode != null) {
                    TerminalNode openNode = precedingOpenParen(prc, terminal);
                    if (openNode != null) {
                        trailingCommaOpen[index] = openNode.getSymbol().getTokenIndex();
                        trailingCommaClose[index] = closeNode.getSymbol().getTokenIndex();
                    }
                }
            } else if (token.getType() == BabbleLexer.MINUS) {
                unaryMinus[index] =
                        parent instanceof BabbleParser.NegateContext
                                || parent instanceof BabbleParser.ConstScalarLitContext;
            } else if (token.getType() == BabbleLexer.ELLIPSIS
                    || token.getType() == BabbleLexer.Q_ELLIPSIS) {
                restEllipsis[index] =
                        (parent instanceof BabbleParser.FnParamContext fp && fp.rest == token)
                                || (parent instanceof BabbleParser.FnTypeParamContext ftp
                                        && ftp.rest == token)
                                || (parent instanceof BabbleParser.NamedTypeParamContext tp
                                        && tp.rest == token)
                                || (parent instanceof BabbleParser.TypeOrDimRefArgContext ta
                                        && ta.pack == token);
                spreadEllipsis[index] =
                        (parent instanceof BabbleParser.CallParameterContext cp
                                        && cp.spread == token)
                                || parent instanceof BabbleParser.RestPatternContext;
            } else if (token.getType() == OPEN) {
                boolean isTypeApplyCall =
                        parent instanceof BabbleParser.CallParametersContext
                                && parent.getParent() instanceof BabbleParser.CallContext call
                                && call.nonOrExpr() instanceof BabbleParser.TypeApplyContext;
                callParentheses[index] =
                        (parent instanceof BabbleParser.CallParametersContext && !isTypeApplyCall)
                                || parent instanceof BabbleParser.SuperExpressionContext
                                || parent instanceof BabbleParser.PatternArgsContext
                                || parent instanceof BabbleParser.DefRecordPatternContext
                                || parent instanceof BabbleParser.ScalarBoundsContext;
                // What a block of an "if", a function, a class, a try/catch/finally... encloses is
                // indented from
                // the line where that expression starts, wherever its parenthesis is.
                anchors[index] =
                        parent instanceof BabbleParser.BlockContext block
                                        && !(block.getParent()
                                                instanceof BabbleParser.BlockExpressionContext)
                                ? (block.getParent() instanceof BabbleParser.CatchClauseContext cc
                                        ? cc.getParent().getStart().getTokenIndex()
                                        : block.getParent().getStart().getTokenIndex())
                                : parent instanceof BabbleParser.AxiomTypeContext axType
                                        ? axType.getParent().getStart().getTokenIndex()
                                        : (parent instanceof BabbleParser.OverloadExpressionContext
                                                        || parent
                                                                instanceof
                                                                BabbleParser.OverloadTypeContext
                                                        || (parent
                                                                        instanceof
                                                                        BabbleParser
                                                                                        .AxiomValueHeadContext
                                                                                avh
                                                                && avh.OVERLOAD() != null))
                                                ? ((ParserRuleContext) parent)
                                                        .getStart()
                                                        .getTokenIndex()
                                                : index;
            }
            return;
        }
        if (node instanceof BabbleParser.SepContext sep) {
            ParserRuleContext parent = sep.getParent();
            int position = parent.children.indexOf(sep);
            boolean first =
                    position == 0 || (parent instanceof BabbleParser.BlockContext && position == 1);
            // Followed by the end of the file, by the block's ")", or at the end of axiomMembers.
            boolean last =
                    parent instanceof BabbleParser.AxiomMembersContext
                            ? position == parent.getChildCount() - 1
                            : position == parent.getChildCount() - 2;
            if (sep.NL().isEmpty() && !first && !last) {
                keptSemicolons[((TerminalNode) sep.getChild(0)).getSymbol().getTokenIndex()] = true;
            }
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            annotate(node.getChild(i));
        }
    }

    private static byte newline(ParseTree parent) {
        if (parent instanceof BabbleParser.SepContext) {
            return SEPARATES;
        }
        if (parent instanceof BabbleParser.ClassParametersContext
                || parent instanceof BabbleParser.FnParametersContext
                || parent instanceof BabbleParser.FnTypeParametersContext
                || parent instanceof BabbleParser.CallParametersContext
                || parent instanceof BabbleParser.SuperExpressionContext
                || parent instanceof BabbleParser.ParenTypeContext
                || parent instanceof BabbleParser.SimpleTypeContext
                || parent instanceof BabbleParser.TypeParametersContext
                || parent instanceof BabbleParser.TypeArgumentsContext
                || parent instanceof BabbleParser.CallingClauseContext
                || parent instanceof BabbleParser.OverloadExpressionContext
                || parent instanceof BabbleParser.OverloadTypeContext
                || parent instanceof BabbleParser.AxiomValueHeadContext
                || parent instanceof BabbleParser.PatternArgsContext
                || parent instanceof BabbleParser.DefTuplePatternContext
                || parent instanceof BabbleParser.DefRecordPatternContext
                || parent instanceof BabbleParser.ScalarBoundsContext) {
            return IN_LIST;
        }
        // In these, a newline can only come before a block, "else", "static", "catch" or "finally".
        if (parent instanceof BabbleParser.IfExprContext
                || parent instanceof BabbleParser.WhileExpressionContext
                || parent instanceof BabbleParser.ForExpressionContext
                || parent instanceof BabbleParser.TryExpressionContext
                || parent instanceof BabbleParser.ParallelExpressionContext
                || parent instanceof BabbleParser.CatchClauseContext
                || parent instanceof BabbleParser.CaseClauseContext
                || parent instanceof BabbleParser.ElseClauseContext
                || parent instanceof BabbleParser.ClassExpressionContext
                || parent instanceof BabbleParser.InterfaceExpressionContext
                || parent instanceof BabbleParser.EnumExpressionContext
                || parent instanceof BabbleParser.FunctionLiteralContext
                || parent instanceof BabbleParser.InitExpressionContext
                || parent instanceof BabbleParser.ForeverExpressionContext
                || parent instanceof BabbleParser.LiterallyExpressionContext
                || parent instanceof BabbleParser.AxiomTypeContext) {
            return JOINS;
        }
        return CONTINUES;
    }

    private boolean hasCommentInTokenRange(int fromIdx, int toIdx) {
        for (int i = Math.max(0, fromIdx); i <= toIdx && i < tokens.size(); i++) {
            if (isComment(tokens.get(i))) {
                return true;
            }
        }
        return false;
    }

    /** Whether a comment stands between the tokens a newline separates: it then keeps its lines. */
    private boolean commentAround(int newline) {
        for (int step = -1; step <= 1; step += 2) {
            for (int i = newline + step; i >= 0 && i < tokens.size(); i += step) {
                Token token = tokens.get(i);
                if (isComment(token)) {
                    return true;
                }
                if (token.getType() != BabbleLexer.NL) {
                    break;
                }
            }
        }
        return false;
    }

    // ---- Lines

    private String run() {
        Map<Integer, FormatDirectives.DisabledSpan> spanByOpen = new HashMap<>();
        for (FormatDirectives.DisabledSpan span : disabledSpans) {
            spanByOpen.put(span.openTokenIdx(), span);
        }

        Line current = new Line(false);
        for (int i = 0; i < tokens.size(); i++) {
            Token token = tokens.get(i);
            int index = token.getTokenIndex();
            FormatDirectives.DisabledSpan startingSpan = spanByOpen.get(index);
            if (startingSpan != null) {
                // Emit the #@ formatter:off marker line itself using normal formatting.
                current.items.add(token);
                lineOf[index] = current;
                int afterOpen = i + 1;
                if (afterOpen < tokens.size()
                        && tokens.get(afterOpen).getType() == BabbleLexer.NL) {
                    finish(current);
                    current = new Line(false);
                    int bodyStartChar = tokens.get(afterOpen).getStopIndex() + 1;
                    int nextTokenIdx = emitDisabledSpan(startingSpan, afterOpen + 1, bodyStartChar);
                    i = nextTokenIdx - 1;
                }
                continue;
            }
            switch (token.getType()) {
                case Token.EOF -> {}
                case BabbleLexer.NL -> {
                    byte kind = newlines[index];
                    if (kind == JOINS) {
                        if (!commentAround(index)) {
                            continue;
                        }
                        kind = IN_LIST;
                    }
                    finish(current);
                    current = new Line(kind == CONTINUES);
                }
                case BabbleLexer.SEMICOLON -> {
                    if (keptSemicolons[index]) {
                        current.items.add(token);
                    }
                }
                default -> {
                    if (!omittedTokens[index]) {
                        current.items.add(token);
                        lineOf[index] = current;
                    }
                }
            }
        }
        finish(current);
        stripSingleLineTrailingCommas();
        return render();
    }

    /**
     * Emits all lines strictly inside {@code span} verbatim (normalizing only {@code \r\n} to
     * {@code \n}), while still updating {@link #lineOf} and the {@link #open} parenthesis stack so
     * code after {@code #@ formatter:on} indents accurately ({@code BIP084-D5}).
     *
     * @return the next token index to resume normal formatting at ({@code closeTokenIdx} or EOF)
     */
    private int emitDisabledSpan(
            FormatDirectives.DisabledSpan span, int startTokIdx, int bodyStartChar) {
        int endTokIdx = span.closeTokenIdx();
        int bodyEndChar;
        if (span.closedByEof()) {
            bodyEndChar = source.length();
        } else {
            int closeStart = tokens.get(endTokIdx).getStartIndex();
            bodyEndChar = closeStart;
            while (bodyEndChar > bodyStartChar
                    && source.charAt(bodyEndChar - 1) != '\n'
                    && source.charAt(bodyEndChar - 1) != '\r') {
                bodyEndChar--;
            }
        }

        int chunkStartChar = bodyStartChar;
        int tok = startTokIdx;
        List<Token> lineTokens = new ArrayList<>();
        while (tok < endTokIdx && tok < tokens.size()) {
            Token t = tokens.get(tok);
            int type = t.getType();
            if (type == Token.EOF) {
                break;
            }
            if (type == BabbleLexer.NL) {
                int nlStartChar = t.getStartIndex();
                String raw = normalizeLineEndings(source.substring(chunkStartChar, nlStartChar));
                Line disabledLine = new Line(false, raw);
                for (Token lt : lineTokens) {
                    disabledLine.items.add(lt);
                    lineOf[lt.getTokenIndex()] = disabledLine;
                }
                finish(disabledLine);
                lineTokens.clear();
                chunkStartChar = t.getStopIndex() + 1;
            } else if (!omittedTokens[t.getTokenIndex()]) {
                lineTokens.add(t);
            }
            tok++;
        }

        // Handle any trailing line inside an EOF-terminated formatter:off without a final newline.
        if (chunkStartChar < bodyEndChar) {
            String raw = normalizeLineEndings(source.substring(chunkStartChar, bodyEndChar));
            Line disabledLine = new Line(false, raw);
            for (Token lt : lineTokens) {
                disabledLine.items.add(lt);
                lineOf[lt.getTokenIndex()] = disabledLine;
            }
            finish(disabledLine);
        }
        return endTokIdx;
    }

    private static String normalizeLineEndings(String text) {
        if (text.indexOf('\r') < 0) {
            return text;
        }
        return text.replace("\r\n", "\n").replace('\r', '\n');
    }

    private void stripSingleLineTrailingCommas() {
        for (Line line : lines) {
            if (line.verbatim()) {
                continue;
            }
            line.items.removeIf(tok -> {
                int idx = tok.getTokenIndex();
                if (idx < 0 || idx >= trailingCommaOpen.length) {
                    return false;
                }
                int openIdx = trailingCommaOpen[idx];
                int closeIdx = trailingCommaClose[idx];
                return openIdx >= 0
                        && closeIdx >= 0
                        && lineOf[openIdx] != null
                        && lineOf[openIdx] == lineOf[closeIdx];
            });
        }
    }

    static TerminalNode trailingCommaClosingParen(ParserRuleContext parent, TerminalNode comma) {
        int pos = parent.children.indexOf(comma);
        if (pos < 0) {
            return null;
        }
        for (int i = pos + 1; i < parent.getChildCount(); i++) {
            ParseTree child = parent.getChild(i);
            if (child instanceof TerminalNode tn) {
                int t = tn.getSymbol().getType();
                if (t == BabbleLexer.NL) {
                    continue;
                }
                return t == CLOSE ? tn : null;
            }
            return null;
        }
        return null;
    }

    private static TerminalNode precedingOpenParen(ParserRuleContext parent, TerminalNode comma) {
        int pos = parent.children.indexOf(comma);
        for (int i = pos - 1; i >= 0; i--) {
            if (parent.getChild(i) instanceof TerminalNode tn && tn.getSymbol().getType() == OPEN) {
                return tn;
            }
        }
        return null;
    }

    /** Indents a line, from the parentheses open where it starts. */
    private void finish(Line line) {
        lines.add(line);
        if (line.items.isEmpty()) {
            return;
        }
        int next = 0;
        // A line starting with ")" goes back to the line of what the parenthesis belongs to.
        while (next < line.items.size() && line.items.get(next).getType() == CLOSE) {
            line.indent = open.isEmpty() ? 0 : open.pop();
            next++;
        }
        if (next == 0) {
            line.indent = (open.isEmpty() ? 0 : open.peek() + 1) + (line.continuation ? 1 : 0);
        }
        for (; next < line.items.size(); next++) {
            Token token = line.items.get(next);
            if (token.getType() == OPEN) {
                Line anchorLine = lineOf[anchors[token.getTokenIndex()]];
                open.push(anchorLine != null ? anchorLine.indent : line.indent);
            } else if (token.getType() == CLOSE) {
                if (!open.isEmpty()) {
                    open.pop();
                }
            }
        }
    }

    private String render() {
        List<Line> kept = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            Line line = lines.get(i);
            if (!line.verbatim() && line.blank() && !keepsBlank(kept, i)) {
                continue;
            }
            kept.add(line);
        }
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < kept.size(); ) {
            Line first = kept.get(i);
            if (first.verbatim()) {
                result.append(first.rawText).append('\n');
                i++;
                continue;
            }
            // Comments ending consecutive lines are aligned.
            int end = i;
            int width = 0;
            List<String> codes = new ArrayList<>();
            while (end < kept.size()
                    && !kept.get(end).verbatim()
                    && !kept.get(end).blank()
                    && kept.get(end).trailingComment() != null) {
                String code = code(kept.get(end));
                if (code.indexOf('\n') >= 0) {
                    break;
                }
                codes.add(code);
                width = Math.max(width, code.length());
                end++;
            }
            if (end == i) {
                Line line = kept.get(i);
                if (!line.blank()) {
                    result.append(code(line));
                    if (line.trailingComment() != null) {
                        result.append(" ".repeat(BEFORE_COMMENT))
                                .append(line.trailingComment().getText().stripTrailing());
                    }
                }
                result.append('\n');
                i++;
                continue;
            }
            for (; i < end; i++) {
                String code = codes.get(codes.size() - (end - i));
                result.append(code)
                        .append(" ".repeat(width - code.length() + BEFORE_COMMENT))
                        .append(kept.get(i).trailingComment().getText().stripTrailing())
                        .append('\n');
            }
        }
        return result.toString();
    }

    /** One blank line at most, and none at the edges of the file, after a "(" or before a ")". */
    private boolean keepsBlank(List<Line> kept, int index) {
        if (kept.isEmpty()) {
            return false;
        }
        Line previous = kept.get(kept.size() - 1);
        if (previous.blank()
                || (!previous.items.isEmpty()
                        && previous.items.get(previous.items.size() - 1).getType() == OPEN)) {
            return false;
        }
        for (int i = index + 1; i < lines.size(); i++) {
            Line next = lines.get(i);
            if (!next.blank()) {
                return next.items.isEmpty() || next.items.get(0).getType() != CLOSE;
            }
        }
        return false;
    }

    /** A line without the comment ending it. */
    private String code(Line line) {
        StringBuilder code = new StringBuilder(" ".repeat(line.indent * INDENT));
        int count = line.trailingComment() != null ? line.items.size() - 1 : line.items.size();
        for (int i = 0; i < count; i++) {
            Token token = line.items.get(i);
            if (i > 0 && space(line.items.get(i - 1), token)) {
                code.append(' ');
            }
            if (token.getType() == BabbleLexer.MULTILINECOMMENT) {
                code.append(
                        i == 0
                                ? moved(token, line.indent * INDENT)
                                : stripped(token.getText().split("\\R", -1), 0));
            } else if (token.getType() == BabbleLexer.MULTILINE_STRING
                    || token.getType() == BabbleLexer.RAW_MULTILINE_STRING) {
                code.append(formatMultilineString(token, (line.indent + 1) * INDENT));
            } else if (token.getType() == BabbleLexer.COMMENT) {
                code.append(token.getText().stripTrailing());
            } else {
                code.append(token.getText());
            }
        }
        return code.toString();
    }

    private boolean space(Token before, Token token) {
        if (isComment(before) || isComment(token)) {
            return true;
        }
        int type = token.getType();
        if (before.getType() == OPEN
                || type == CLOSE
                || type == BabbleLexer.COMMA
                || type == BabbleLexer.SEMICOLON
                || type == BabbleLexer.COLON
                || type == BabbleLexer.DOT
                || before.getType() == BabbleLexer.DOT
                || type == BabbleLexer.SAFE_DOT
                || before.getType() == BabbleLexer.SAFE_DOT
                || type == BabbleLexer.RANGE
                || before.getType() == BabbleLexer.RANGE
                || type == BabbleLexer.RANGE_EXCL
                || before.getType() == BabbleLexer.RANGE_EXCL
                || type == BabbleLexer.QUESTION
                || type == BabbleLexer.BANG
                || restEllipsis[token.getTokenIndex()]
                || spreadEllipsis[before.getTokenIndex()]
                || before.getType() == BabbleLexer.TILDE
                || (before.getType() == BabbleLexer.MINUS
                        && unaryMinus[before.getTokenIndex()]
                        && type != BabbleLexer.MINUS)) {
            return false;
        }
        return type != OPEN || !callParentheses[token.getTokenIndex()];
    }

    private static String formatMultilineString(Token token, int targetIndent) {
        org.babblelang.parser.StringLiterals.MultilineLayout layout =
                org.babblelang.parser.StringLiterals.layout(token);
        List<String> lines = layout.lines();
        boolean[] blank = layout.blank();
        int minIndent = layout.minIndent();
        String indentPrefix =
                layout.extraIndentHasTabs()
                        ? lines.get(lines.size() - 1).substring(0, minIndent)
                        : " ".repeat(targetIndent);
        StringBuilder out = new StringBuilder(layout.openingDelimiter());
        for (int i = 0; i < lines.size(); i++) {
            out.append('\n');
            if (!blank[i]) {
                out.append(indentPrefix)
                        .append(
                                org.babblelang.parser.StringLiterals.stripTrailingHorizontal(
                                        lines.get(i).substring(minIndent)));
            }
            if (i == lines.size() - 1) {
                out.append("\"\"\"");
            }
        }
        return out.toString();
    }

    /** A comment of several lines starting a line: its other lines move as its first one does. */
    private static String moved(Token comment, int column) {
        int start = comment.getStartIndex();
        int inLine = comment.getCharPositionInLine();
        String before =
                inLine == 0
                        ? ""
                        : comment.getInputStream().getText(Interval.of(start - inLine, start - 1));
        return stripped(
                comment.getText().split("\\R", -1), column - width(before, before.length()));
    }

    private static String stripped(String[] commentLines, int shift) {
        StringBuilder result = new StringBuilder(commentLines[0].stripTrailing());
        for (int i = 1; i < commentLines.length; i++) {
            String line = commentLines[i].stripTrailing();
            result.append('\n');
            if (!line.isEmpty()) {
                int margin = 0;
                while (line.charAt(margin) == ' ' || line.charAt(margin) == '\t') {
                    margin++;
                }
                result.append(" ".repeat(Math.max(0, width(line, margin) + shift)))
                        .append(line, margin, line.length());
            }
        }
        return result.toString();
    }

    /** The width of the start of a line, where a tab counts for a level of indentation. */
    private static int width(String line, int length) {
        int width = 0;
        for (int i = 0; i < length; i++) {
            width += line.charAt(i) == '\t' ? INDENT : 1;
        }
        return width;
    }

    // ---- The result means what the source does

    private static void check(
            Lexed sourceLexed,
            BabbleParser.FileContext file,
            FormatDirectives.Plan sourcePlan,
            String result,
            String sourceName) {
        Lexed lexed = lex(result);
        boolean same = lexed.valid && lexed.comments == sourceLexed.comments;
        if (same && file == null) {
            same = !lexed.code;
        } else if (same) {
            try {
                BabbleParser.FileContext resultFile =
                        BabbleScriptEngine.parseSource(result, sourceName);
                if (sourcePlan.hasKeepSorted()) {
                    FormatDirectives.Plan resultPlan =
                            FormatDirectives.plan(lexed.tokens, resultFile, sourceName);
                    same =
                            KeepSorted.isSorted(lexed.tokens, resultFile, resultPlan)
                                    && shape(resultFile, resultPlan)
                                            .equals(shape(file, sourcePlan));
                } else {
                    same =
                            shape(resultFile, FormatDirectives.Plan.EMPTY)
                                    .equals(shape(file, FormatDirectives.Plan.EMPTY));
                }
            } catch (ScriptException e) {
                same = false;
            }
        }
        if (!same) {
            throw new IllegalStateException(
                    "babblefmt would change what "
                            + sourceName
                            + " means: this is a bug of babblefmt");
        }
    }

    /**
     * A parse tree without what the formatter may change: newlines, semicolons, trailing commas,
     * empty class {@code ()} bodies, and permutations inside {@code #@ keep-sorted:on} slices
     * ({@code BIP084-D7}).
     */
    private static String shape(ParseTree tree, FormatDirectives.Plan plan) {
        Map<ParserRuleContext, FormatDirectives.KeepSortedSlice> sliceStarts = new HashMap<>();
        Set<ParserRuleContext> sliceFollowers = new HashSet<>();
        for (FormatDirectives.KeepSortedSlice slice : plan.slices()) {
            if (slice.toItem() - slice.fromItem() < 2) {
                continue;
            }
            List<ParserRuleContext> items = slice.list().items();
            sliceStarts.put(items.get(slice.fromItem()), slice);
            for (int i = slice.fromItem() + 1; i < slice.toItem(); i++) {
                sliceFollowers.add(items.get(i));
            }
        }
        StringBuilder shape = new StringBuilder();
        shape(tree, sliceStarts, sliceFollowers, shape);
        return shape.toString();
    }

    private static void shape(
            ParseTree node,
            Map<ParserRuleContext, FormatDirectives.KeepSortedSlice> sliceStarts,
            Set<ParserRuleContext> sliceFollowers,
            StringBuilder shape) {
        if (node instanceof TerminalNode terminal) {
            int type = terminal.getSymbol().getType();
            if (type == BabbleLexer.COMMA
                    && terminal.getParent() instanceof ParserRuleContext prc
                    && trailingCommaClosingParen(prc, terminal) != null) {
                return;
            }
            if (type != BabbleLexer.NL && type != BabbleLexer.SEMICOLON) {
                String text =
                        (type == BabbleLexer.MULTILINE_STRING
                                        || type == BabbleLexer.RAW_MULTILINE_STRING)
                                ? org.babblelang.parser.StringLiterals.decode(terminal.getSymbol())
                                : terminal.getText();
                shape.append(type).append(':').append(text).append('\u0000');
            }
        } else if (node instanceof BabbleParser.BlockContext blk
                && blk.getParent() instanceof BabbleParser.ClassExpressionContext cls
                && cls.classBlock == blk
                && blk.expression().isEmpty()
                && !(cls.staticBlock == null
                        && cls.getParent() instanceof BabbleParser.CallContext call
                        && call.nonOrExpr() == cls)) {
            // Optional empty `()` body on `record` / `class` (BIP069-D2).
            return;
        } else if (!(node instanceof BabbleParser.SepContext)) {
            shape.append('<').append(node.getClass().getSimpleName()).append('\u0000');
            for (int i = 0; i < node.getChildCount(); i++) {
                ParseTree child = node.getChild(i);
                if (child instanceof ParserRuleContext prc) {
                    FormatDirectives.KeepSortedSlice slice = sliceStarts.get(prc);
                    if (slice != null) {
                        List<ParserRuleContext> items = slice.list().items();
                        List<String> itemShapes =
                                new ArrayList<>(slice.toItem() - slice.fromItem());
                        for (int k = slice.fromItem(); k < slice.toItem(); k++) {
                            StringBuilder itemBuf = new StringBuilder();
                            shape(items.get(k), sliceStarts, sliceFollowers, itemBuf);
                            itemShapes.add(itemBuf.toString());
                        }
                        Collections.sort(itemShapes);
                        shape.append("[sorted\u0000");
                        for (String s : itemShapes) {
                            shape.append(s).append('\u0001');
                        }
                        shape.append(']');
                        continue;
                    }
                    if (sliceFollowers.contains(prc)) {
                        continue;
                    }
                }
                shape(child, sliceStarts, sliceFollowers, shape);
            }
            shape.append('>');
        }
    }
}
