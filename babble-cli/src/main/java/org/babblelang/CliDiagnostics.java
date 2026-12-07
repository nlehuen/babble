package org.babblelang;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.script.ScriptContext;
import javax.script.ScriptException;
import org.babblelang.common.BabbleFrame;
import org.babblelang.common.SourceSpan;
import org.babblelang.diagnostics.ColorMode;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.diagnostics.DiagnosticCode;
import org.babblelang.diagnostics.DiagnosticCollector;
import org.babblelang.diagnostics.DiagnosticFormat;
import org.babblelang.diagnostics.DiagnosticRenderer;
import org.babblelang.diagnostics.ExplainLoader;
import org.babblelang.diagnostics.SourceLookup;
import org.babblelang.engine.DiagnosticScriptException;
import org.babblelang.engine.EngineDiagnostics;
import org.babblelang.runtime.jvm.BabbleStackTrace;

/**
 * Shared CLI & REPL diagnostic configuration, {@code --explain <CODE>} lookup, source-text
 * resolution, and error rendering ({@code BIP062-D12}).
 */
final class CliDiagnostics {
    private static final SourceLookup STD_LOOKUP = EngineDiagnostics.standardLibrarySourceLookup();

    private final DiagnosticFormat format;
    private final ColorMode color;
    private final int maxErrors;
    private final boolean isTty;
    private final BabbleStackTrace.Mode stackTraceMode;
    private final boolean denyWarnings;

    CliDiagnostics(
            DiagnosticFormat format,
            ColorMode color,
            int maxErrors,
            boolean isTty,
            BabbleStackTrace.Mode stackTraceMode) {
        this(
                format,
                color,
                maxErrors,
                isTty,
                stackTraceMode,
                Boolean.parseBoolean(System.getProperty(EngineDiagnostics.DENY_WARNINGS, "false")));
    }

    CliDiagnostics(
            DiagnosticFormat format,
            ColorMode color,
            int maxErrors,
            boolean isTty,
            BabbleStackTrace.Mode stackTraceMode,
            boolean denyWarnings) {
        this.format = format != null ? format : DiagnosticFormat.RICH;
        this.color = color != null ? color : ColorMode.AUTO;
        this.maxErrors = Math.max(0, maxErrors);
        this.isTty = isTty;
        this.stackTraceMode =
                stackTraceMode != null ? stackTraceMode : BabbleStackTrace.Mode.BABBLE;
        this.denyWarnings = denyWarnings;
    }

    static CliDiagnostics fromDefaults(boolean isTty) {
        DiagnosticFormat fmt =
                DiagnosticFormat.parseOrDefault(
                        System.getProperty(EngineDiagnostics.DIAGNOSTICS_FORMAT),
                        DiagnosticFormat.RICH);
        ColorMode col =
                ColorMode.parseOrDefault(
                        System.getProperty(EngineDiagnostics.COLOR_MODE), ColorMode.AUTO);
        int maxErr = parseMaxErrors(System.getProperty(EngineDiagnostics.MAX_ERRORS));
        BabbleStackTrace.Mode traceMode = BabbleStackTrace.resolveMode();
        boolean deny =
                Boolean.parseBoolean(System.getProperty(EngineDiagnostics.DENY_WARNINGS, "false"));
        return new CliDiagnostics(fmt, col, maxErr, isTty, traceMode, deny);
    }

    boolean denyWarnings() {
        return denyWarnings;
    }

    static int parseMaxErrors(String raw) {
        if (raw == null || raw.isBlank()) {
            return DiagnosticCollector.DEFAULT_MAX_ERRORS;
        }
        try {
            return Math.max(0, Integer.parseInt(raw.trim()));
        } catch (NumberFormatException e) {
            return DiagnosticCollector.DEFAULT_MAX_ERRORS;
        }
    }

    DiagnosticFormat format() {
        return format;
    }

    boolean useAnsi() {
        return color.useColor(isTty);
    }

    DiagnosticRenderer.Options rendererOptions(boolean showExplainHint) {
        return new DiagnosticRenderer.Options(format, useAnsi(), showExplainHint, true);
    }

    void configureContext(ScriptContext context, SourceLookup lookup) {
        context.setAttribute(
                EngineDiagnostics.DIAGNOSTICS_FORMAT, format, ScriptContext.ENGINE_SCOPE);
        context.setAttribute(EngineDiagnostics.COLOR_MODE, color, ScriptContext.ENGINE_SCOPE);
        context.setAttribute(EngineDiagnostics.MAX_ERRORS, maxErrors, ScriptContext.ENGINE_SCOPE);
        context.setAttribute(
                EngineDiagnostics.DENY_WARNINGS, denyWarnings, ScriptContext.ENGINE_SCOPE);
        context.setAttribute(EngineDiagnostics.IS_TTY, isTty, ScriptContext.ENGINE_SCOPE);
        context.setAttribute(
                EngineDiagnostics.SHOW_EXPLAIN_HINT,
                format == DiagnosticFormat.RICH,
                ScriptContext.ENGINE_SCOPE);
        if (lookup != null) {
            context.setAttribute(
                    EngineDiagnostics.SOURCE_LOOKUP, lookup, ScriptContext.ENGINE_SCOPE);
        }
    }

    /** Builds a {@link SourceLookup} over cached texts, optional root dir, filesystem, and std. */
    static SourceLookup buildSourceLookup(Map<String, String> cache, Path root) {
        SourceLookup cached =
                name -> name == null ? Optional.empty() : Optional.ofNullable(cache.get(name));
        SourceLookup fsAndStd =
                name -> {
                    if (name == null || name.isEmpty() || name.startsWith("<")) {
                        return Optional.empty();
                    }
                    try {
                        if (root != null) {
                            Path underRoot = root.resolve(name).normalize();
                            if (Files.isRegularFile(underRoot)) {
                                return Optional.of(Files.readString(underRoot));
                            }
                        }
                        Path direct = Path.of(name);
                        if (Files.isRegularFile(direct)) {
                            return Optional.of(Files.readString(direct));
                        }
                    } catch (IOException | RuntimeException ignored) {
                        // Fall through to embedded stdlib lookup.
                    }
                    return STD_LOOKUP.sourceText(name);
                };
        return cached.orElse(fsAndStd);
    }

    /** Renders a {@link ScriptException} (syntax, scope, or runtime) to {@code out}. */
    void printScriptException(
            ScriptException e, SourceLookup lookup, PrintWriter out, boolean replMode) {
        if (format == DiagnosticFormat.PLAIN) {
            String msg = replMode ? Repl.message(e) : Repl.withoutClassNames(e.getMessage());
            out.println("Error: " + msg);
            if (e instanceof DiagnosticScriptException dse
                    && System.getProperty(BabbleStackTrace.PROPERTY) != null
                    && stackTraceMode != BabbleStackTrace.Mode.NONE
                    && !dse.frames().isEmpty()) {
                out.println(BabbleStackTrace.formatFrames(dse.frames(), true));
            }
            return;
        }
        if (e instanceof DiagnosticScriptException dse && !dse.diagnostics().isEmpty()) {
            List<BabbleFrame> frames =
                    stackTraceMode == BabbleStackTrace.Mode.NONE ? List.of() : dse.frames();
            DiagnosticRenderer.Options opts = rendererOptions(true);
            if (dse.diagnostics().size() == 1) {
                out.println(
                        DiagnosticRenderer.render(dse.diagnostics().get(0), lookup, frames, opts));
            } else {
                out.println(DiagnosticRenderer.renderAll(dse.diagnostics(), lookup, opts));
                if (!frames.isEmpty()) {
                    out.println(BabbleStackTrace.formatFrames(frames, true));
                }
            }
            return;
        }
        String rawMsg = Repl.withoutClassNames(e.getMessage());
        String cleanMsg = stripLocationSuffix(rawMsg, e.getFileName());
        SourceSpan span =
                e.getLineNumber() > 0
                        ? (e.getColumnNumber() > 0
                                ? SourceSpan.point(
                                        e.getFileName(), e.getLineNumber(), e.getColumnNumber())
                                : SourceSpan.lineOnly(e.getFileName(), e.getLineNumber()))
                        : new SourceSpan(e.getFileName(), 0, 0, 0, 0, -1, -1);
        DiagnosticCode code = classifyFallback(cleanMsg);
        Diagnostic diag = Diagnostic.error(code, cleanMsg, span).build();
        List<BabbleFrame> frames =
                e instanceof DiagnosticScriptException dse
                                && stackTraceMode != BabbleStackTrace.Mode.NONE
                        ? dse.frames()
                        : List.of();
        out.println(DiagnosticRenderer.render(diag, lookup, frames, rendererOptions(true)));
    }

    /** Renders a {@link StackOverflowError} to {@code out}. */
    void printStackOverflow(
            StackOverflowError e, String sourceName, SourceLookup lookup, PrintWriter out) {
        if (format == DiagnosticFormat.PLAIN) {
            out.println(
                    sourceName != null
                            ? "Error: Stack overflow in " + sourceName
                            : "Error: Stack overflow");
            return;
        }
        SourceSpan span = new SourceSpan(sourceName, 0, 0, 0, 0, -1, -1);
        Diagnostic diag =
                Diagnostic.error(DiagnosticCode.E0610, "Stack overflow", span)
                        .primaryLabel("stack overflow")
                        .build();
        out.println(DiagnosticRenderer.render(diag, lookup, List.of(), rendererOptions(true)));
    }

    /**
     * Prints {@code --explain <CODE>} documentation; returns 0 if found, {@link Main#USAGE_ERROR}
     * otherwise.
     */
    static int printExplain(String code, PrintWriter out, PrintWriter err) {
        if (code == null || code.isBlank()) {
            err.println("--explain needs a diagnostic code (e.g. E0201)");
            err.flush();
            return Main.USAGE_ERROR;
        }
        Optional<String> doc = ExplainLoader.explain(code);
        if (doc.isEmpty()) {
            Optional<DiagnosticCode> known = DiagnosticCode.parse(code);
            if (known.isPresent()) {
                DiagnosticCode dc = known.get();
                out.println("## " + dc.code() + ": " + dc.title());
                out.flush();
                return 0;
            }
            err.println("Unknown diagnostic code: " + code);
            err.flush();
            return Main.USAGE_ERROR;
        }
        out.println(doc.get());
        out.flush();
        return 0;
    }

    private static String stripLocationSuffix(String msg, String fileName) {
        if (msg == null) {
            return "";
        }
        if (fileName != null) {
            int idx = msg.lastIndexOf(" in " + fileName);
            if (idx >= 0) {
                return msg.substring(0, idx);
            }
        }
        return msg;
    }

    private static DiagnosticCode classifyFallback(String msg) {
        if (msg == null) {
            return DiagnosticCode.E0606;
        }
        if (msg.startsWith("Lexical error")) {
            return DiagnosticCode.E0001;
        }
        if (msg.startsWith("Syntax error")) {
            return DiagnosticCode.E0010;
        }
        if (msg.startsWith("Cannot import ")) {
            return DiagnosticCode.E0110;
        }
        if (msg.startsWith("No such name:")) {
            return DiagnosticCode.E0101;
        }
        if (msg.startsWith("Name already defined:")) {
            return DiagnosticCode.E0102;
        }
        if (msg.startsWith("Cannot assign to def:")) {
            return DiagnosticCode.E0103;
        }
        if (msg.startsWith("Type error:")) {
            return DiagnosticCode.E0201;
        }
        return DiagnosticCode.E0606;
    }
}
