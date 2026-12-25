package org.babblelang.format;

import java.io.IOException;
import java.io.StringWriter;
import java.util.List;
import org.babblelang.runtime.jvm.Callable;
import org.babblelang.runtime.jvm.Launcher;
import org.babblelang.runtime.jvm.Members;
import org.babblelang.runtime.jvm.ScriptRuntime;

/**
 * Runtime host adapter loading the precompiled {@code -O2} pure-Babble {@code
 * babble/format/formatter.ba} and {@code babble/syntax/parser_resilient.ba} modules via {@link
 * Launcher#open} using only {@code babble-runtime}.
 */
public final class BabbleFormatHost {
    private static final String[] NO_NAMES = null;
    private static final String FORMATTER_KEY = "babble/format/formatter.ba";
    private static final String PARSER_RESILIENT_KEY = "babble/syntax/parser_resilient.ba";

    /** Structured outcome returned by {@link #formatDetailed(String, String)}. */
    public record FormatOutcome(
            String formatted,
            String errorMessage,
            int errorLine,
            int errorColumn,
            boolean internalBug) {}

    private record CompiledModules(
            Callable formatSourceDetailed,
            Callable formatSource,
            Callable formatRange,
            Callable parseResilient,
            ScriptRuntime runtime) {}

    private static volatile CompiledModules cached;

    private BabbleFormatHost() {}

    /** Formats Babble source and returns either the formatted text or structured error details. */
    public static FormatOutcome formatDetailed(String source, String sourceName) {
        CompiledModules m = load();
        Object res =
                m.formatSourceDetailed.call(
                        m.runtime,
                        new Object[] {source, sourceName != null ? sourceName : "<input>"},
                        NO_NAMES,
                        null);
        Object formattedObj = Members.select(res, "formatted", "FormatResult");
        Object errMsgObj = Members.select(res, "errorMessage", "FormatResult");
        Object errLineObj = Members.select(res, "errorLine", "FormatResult");
        Object errColObj = Members.select(res, "errorCol", "FormatResult");
        Object isBugObj = Members.select(res, "isInternalBug", "FormatResult");
        return new FormatOutcome(
                formattedObj != null ? formattedObj.toString() : null,
                errMsgObj != null ? errMsgObj.toString() : null,
                errLineObj instanceof Number n ? n.intValue() : -1,
                errColObj instanceof Number n ? n.intValue() : -1,
                isBugObj instanceof Boolean b && b);
    }

    /** Formats Babble source directly via pure-Babble {@code babble/format/formatter.ba}. */
    public static String formatPureBabble(String source) {
        CompiledModules m = load();
        Object res = m.formatSource.call(m.runtime, new Object[] {source}, NO_NAMES, null);
        return res != null ? res.toString() : null;
    }

    /** Formats only lines {@code [startLine..endLine]} (0-based inclusive) ({@code BIP086-I8}). */
    public static String formatRangePureBabble(String source, int startLine, int endLine) {
        CompiledModules m = load();
        Object res =
                m.formatRange.call(
                        m.runtime, new Object[] {source, startLine, endLine}, NO_NAMES, null);
        return res != null ? res.toString() : null;
    }

    /** Runs the resilient pure-Babble Pratt parser and returns {@code exprs:errors:comments}. */
    public static String parseResilientSummary(String source) {
        CompiledModules m = load();
        Object res = m.parseResilient.call(m.runtime, new Object[] {source}, NO_NAMES, null);
        Object file = Members.select(res, "file", "ResilientParseResult");
        Object exprs = Members.select(file, "exprs", "FileAst");
        Object errors = Members.select(res, "errors", "ResilientParseResult");
        Object comments = Members.select(res, "comments", "ResilientParseResult");
        int exprCount = exprs instanceof List<?> l ? l.size() : 0;
        int errCount = errors instanceof List<?> l ? l.size() : 0;
        int comCount = comments instanceof List<?> l ? l.size() : 0;
        return exprCount + ":" + errCount + ":" + comCount;
    }

    private static CompiledModules load() {
        CompiledModules local = cached;
        if (local != null) {
            return local;
        }
        synchronized (BabbleFormatHost.class) {
            if (cached != null) {
                return cached;
            }
            try {
                Launcher launcher =
                        Launcher.open(
                                BabbleFormatHost.class.getClassLoader(),
                                new StringWriter(),
                                List.of());
                Object fmtMod = launcher.loadModule(FORMATTER_KEY);
                Object prMod = launcher.loadModule(PARSER_RESILIENT_KEY);
                ScriptRuntime rt = new ScriptRuntime(null, null, null);
                cached =
                        new CompiledModules(
                                (Callable)
                                        Members.select(fmtMod, "formatSourceDetailed", "formatter"),
                                (Callable) Members.select(fmtMod, "formatSource", "formatter"),
                                (Callable) Members.select(fmtMod, "formatRange", "formatter"),
                                (Callable)
                                        Members.select(prMod, "parseResilient", "parser_resilient"),
                                rt);
                return cached;
            } catch (IOException e) {
                throw new IllegalStateException(
                        "Failed to load precompiled pure-Babble syntax/formatter modules", e);
            }
        }
    }
}
