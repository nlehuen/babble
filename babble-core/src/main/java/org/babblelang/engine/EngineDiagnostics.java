package org.babblelang.engine;

import java.io.IOException;
import java.io.Writer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.script.ScriptContext;
import org.babblelang.analysis.ScopeAnalysis;
import org.babblelang.analysis.model.CompilationTarget;
import org.babblelang.common.SourceSpan;
import org.babblelang.diagnostics.ColorMode;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.diagnostics.DiagnosticCode;
import org.babblelang.diagnostics.DiagnosticCollector;
import org.babblelang.diagnostics.DiagnosticFormat;
import org.babblelang.diagnostics.DiagnosticRenderer;
import org.babblelang.diagnostics.Severity;
import org.babblelang.diagnostics.SourceLookup;
import org.babblelang.runtime.jvm.RuntimeDiagnosticFormat;

/**
 * Engine-side diagnostic reporting and context configuration helpers ({@code BIP062-D11}, {@code
 * BIP062-D12}).
 *
 * <p>Keeps {@link BabbleScriptEngine} below its LOC ceiling while supporting JSR-223 plain
 * backwards compatibility alongside rich/JSON rendering and structured diagnostic capture for CLI,
 * REPL, and {@code babble-maven-plugin}.
 */
public final class EngineDiagnostics {
    public static final String DIAGNOSTICS_FORMAT = "babble.diagnostics";
    public static final String COLOR_MODE = "babble.color";
    public static final String MAX_ERRORS = "babble.maxErrors";
    public static final String DENY_WARNINGS = "babble.denyWarnings";
    public static final String SHOW_EXPLAIN_HINT = "babble.showExplainHint";
    public static final String SOURCE_LOOKUP = "babble.sourceLookup";
    public static final String DIAGNOSTIC_CAPTURE = "babble.diagnosticCapture";
    public static final String SUPPRESS_ERROR_WRITER = "babble.suppressErrorWriter";
    public static final String SUPPRESSED_SUMMARY_CAPTURE = "babble.suppressedSummaryCapture";
    public static final String IS_TTY = "babble.isTty";

    private EngineDiagnostics() {}

    /** Converts a {@link ScopeAnalysis.Warning} into a structured {@link Diagnostic}. */
    public static Diagnostic fromWarning(
            ScopeAnalysis.Warning warning, Severity severity, String sourceName) {
        SourceSpan span =
                warning.column() > 0
                        ? SourceSpan.point(sourceName, warning.line(), warning.column())
                        : SourceSpan.lineOnly(sourceName, warning.line());
        DiagnosticCode code =
                org.babblelang.analysis.DiagnosticHints.classify(warning.message(), severity);
        return (severity == Severity.WARNING
                        ? Diagnostic.warning(code, warning.message(), span)
                        : Diagnostic.error(code, warning.message(), span))
                .build();
    }

    /** Builds a structured runtime {@link Diagnostic} for an uncaught {@link Throwable}. */
    public static Diagnostic runtimeDiagnostic(Throwable throwable, SourceSpan span) {
        String codeStr = RuntimeDiagnosticFormat.classifyCode(throwable);
        DiagnosticCode code = DiagnosticCode.parse(codeStr).orElse(DiagnosticCode.E0606);
        String msg = RuntimeDiagnosticFormat.extractMessage(throwable);
        String label = RuntimeDiagnosticFormat.classifyLabel(codeStr);
        return Diagnostic.error(code, msg, span).primaryLabel(label).build();
    }

    /**
     * Reports warnings and errors from {@code scopes} to {@code context}'s error writer and
     * optional {@link #DIAGNOSTIC_CAPTURE} list, returning the structured error list for {@link
     * TypeCheckException}.
     */
    @SuppressWarnings("unchecked")
    public static List<Diagnostic> report(
            ScopeAnalysis scopes, String sourceName, ScriptContext context) {
        List<Diagnostic> warnings = new ArrayList<>();
        if (!scopes.structuredWarnings().isEmpty()) {
            for (Diagnostic d : scopes.structuredWarnings()) {
                warnings.add(d.withDefaultSourceName(sourceName));
            }
        } else {
            for (ScopeAnalysis.Warning w : scopes.warnings()) {
                warnings.add(fromWarning(w, Severity.WARNING, sourceName));
            }
        }
        List<Diagnostic> errors = new ArrayList<>();
        if (!scopes.structuredErrors().isEmpty()) {
            for (Diagnostic d : scopes.structuredErrors()) {
                errors.add(d.withDefaultSourceName(sourceName));
            }
        } else {
            for (ScopeAnalysis.Warning d : scopes.typeDiagnostics()) {
                errors.add(fromWarning(d, Severity.ERROR, sourceName));
            }
        }
        if (warnings.isEmpty() && errors.isEmpty()) {
            return List.of();
        }
        int maxErrors = resolveMaxErrors(context);
        DiagnosticCollector collector = new DiagnosticCollector(maxErrors);
        collector.addAll(warnings);
        collector.addAll(errors);
        List<Diagnostic> collectedWarnings = collector.warnings();
        List<Diagnostic> collectedErrors = collector.errors();

        boolean cascadedImportError =
                scopes.importDiagnosticsAlreadyReported() && collectedWarnings.isEmpty();
        String suppressed = collector.suppressedSummary();
        if (context != null && !cascadedImportError) {
            Object capObj = context.getAttribute(DIAGNOSTIC_CAPTURE);
            if (capObj instanceof List<?> rawList) {
                List<Diagnostic> capture = (List<Diagnostic>) rawList;
                capture.addAll(collectedWarnings);
                capture.addAll(collectedErrors);
            }
            if (suppressed != null) {
                Object sumObj = context.getAttribute(SUPPRESSED_SUMMARY_CAPTURE);
                if (sumObj instanceof List<?> rawSummaryList) {
                    ((List<String>) rawSummaryList).add(suppressed);
                } else if (sumObj instanceof StringBuilder sb) {
                    if (!sb.isEmpty()) {
                        sb.append('\n');
                    }
                    sb.append(suppressed);
                }
            }
        }

        boolean suppressWriter =
                cascadedImportError
                        || (context != null
                                && Boolean.TRUE.equals(
                                        context.getAttribute(SUPPRESS_ERROR_WRITER)));
        Writer writer = (!suppressWriter && context != null) ? context.getErrorWriter() : null;
        if (writer != null) {
            DiagnosticFormat format = resolveFormat(context);
            if (format == DiagnosticFormat.PLAIN) {
                writePlainLegacy(writer, scopes, sourceName);
            } else {
                boolean isTty =
                        context != null && Boolean.TRUE.equals(context.getAttribute(IS_TTY));
                boolean ansi = resolveColor(context).useColor(isTty);
                boolean showExplain =
                        context != null
                                && Boolean.TRUE.equals(context.getAttribute(SHOW_EXPLAIN_HINT));
                SourceLookup lookup = resolveSourceLookup(context);
                DiagnosticRenderer.Options opts =
                        new DiagnosticRenderer.Options(format, ansi, showExplain, true);
                List<Diagnostic> all =
                        new ArrayList<>(collectedWarnings.size() + collectedErrors.size());
                all.addAll(collectedWarnings);
                all.addAll(collectedErrors);
                try {
                    writer.write(DiagnosticRenderer.renderAll(all, lookup, opts));
                    writer.write(System.lineSeparator());
                    if (suppressed != null && format == DiagnosticFormat.RICH) {
                        writer.write(suppressed);
                        writer.write(System.lineSeparator());
                    }
                    writer.flush();
                } catch (IOException e) {
                    // Diagnostics that cannot be written are not worth failing compilation for.
                }
            }
        }
        if (collectedErrors.isEmpty()
                && !collectedWarnings.isEmpty()
                && resolveDenyWarnings(context)) {
            return collectedWarnings;
        }
        return collectedErrors;
    }

    private static void writePlainLegacy(Writer writer, ScopeAnalysis scopes, String sourceName) {
        if (scopes.importLoadFailed()) {
            return;
        }
        try {
            if (scopes.resolution() != null) {
                for (ScopeAnalysis.Warning warning : scopes.warnings()) {
                    writer.write(legacyLine("Warning", warning, sourceName));
                }
            }
            for (ScopeAnalysis.Warning diagnostic : scopes.typeDiagnostics()) {
                writer.write(legacyLine("Error", diagnostic, sourceName));
            }
            writer.flush();
        } catch (IOException e) {
            // Diagnostics that cannot be written are not worth failing compilation for.
        }
    }

    private static String legacyLine(
            String label, ScopeAnalysis.Warning warning, String sourceName) {
        return label
                + ": "
                + warning.message()
                + " in "
                + sourceName
                + " at line number "
                + warning.line()
                + (warning.column() > 0 ? ", column " + warning.column() : "")
                + System.lineSeparator();
    }

    public static DiagnosticFormat resolveFormat(ScriptContext context) {
        Object attr = context != null ? context.getAttribute(DIAGNOSTICS_FORMAT) : null;
        if (attr instanceof DiagnosticFormat df) {
            return df;
        }
        if (attr != null) {
            return DiagnosticFormat.parseOrDefault(attr.toString(), DiagnosticFormat.PLAIN);
        }
        return DiagnosticFormat.PLAIN;
    }

    public static ColorMode resolveColor(ScriptContext context) {
        Object attr = context != null ? context.getAttribute(COLOR_MODE) : null;
        if (attr instanceof ColorMode cm) {
            return cm;
        }
        if (attr != null) {
            return ColorMode.parseOrDefault(attr.toString(), ColorMode.NEVER);
        }
        return ColorMode.NEVER;
    }

    public static int resolveMaxErrors(ScriptContext context) {
        Object attr = context != null ? context.getAttribute(MAX_ERRORS) : null;
        if (attr instanceof Number n) {
            return Math.max(0, n.intValue());
        }
        if (attr != null) {
            try {
                return Math.max(0, Integer.parseInt(attr.toString().trim()));
            } catch (NumberFormatException ignored) {
                return DiagnosticCollector.DEFAULT_MAX_ERRORS;
            }
        }
        return DiagnosticCollector.DEFAULT_MAX_ERRORS;
    }

    public static boolean resolveDenyWarnings(ScriptContext context) {
        Object attr = context != null ? context.getAttribute(DENY_WARNINGS) : null;
        if (attr instanceof Boolean b) {
            return b;
        }
        if (attr != null) {
            return Boolean.parseBoolean(attr.toString().trim());
        }
        return Boolean.parseBoolean(System.getProperty(DENY_WARNINGS, "false"));
    }

    public static SourceLookup resolveSourceLookup(ScriptContext context) {
        Object attr = context != null ? context.getAttribute(SOURCE_LOOKUP) : null;
        if (attr instanceof SourceLookup sl) {
            return sl;
        }
        return SourceLookup.EMPTY;
    }

    private static final ClassPathModuleSource EMBEDDED_STD =
            new ClassPathModuleSource(StdModuleSource.class.getClassLoader(), "org/babblelang");

    /** Returns a {@link SourceLookup} resolving embedded {@code std/...} modules. */
    public static SourceLookup standardLibrarySourceLookup() {
        return name -> {
            if (name == null || !name.startsWith("std/")) {
                return Optional.empty();
            }
            String rel = name.endsWith(".ba") ? name : name + ".ba";
            try {
                ModuleId id = EMBEDDED_STD.resolve(rel, null);
                if (id != null) {
                    ModuleText text = EMBEDDED_STD.read(id);
                    return text != null ? Optional.ofNullable(text.text()) : Optional.empty();
                }
            } catch (IOException | RuntimeException ignored) {
                // Not found.
            }
            return Optional.empty();
        };
    }

    /**
     * Returns a target-aware {@link SourceLookup} resolving embedded {@code std/...} modules via
     * {@link StdModuleSource} overlays (e.g., {@code .jvm.ba}, {@code .wasm-js.ba}) and falling
     * back to raw embedded {@code std/...} files.
     */
    public static SourceLookup standardLibrarySourceLookup(CompilationTarget target) {
        return standardLibrarySourceLookup(target, false);
    }

    /**
     * Returns a target-aware {@link SourceLookup} resolving embedded {@code std/...} modules,
     * forcing portable {@code .ba} files when {@code forcePortable} is {@code true}.
     */
    public static SourceLookup standardLibrarySourceLookup(
            CompilationTarget target, boolean forcePortable) {
        if (target == null) {
            return standardLibrarySourceLookup();
        }
        StdModuleSource std =
                new StdModuleSource(
                        new MapModuleSource(Map.of()),
                        List.of(),
                        new ClassPathModuleSource(
                                StdModuleSource.class.getClassLoader(),
                                StdModuleSource.STD_RESOURCE_PREFIX),
                        target,
                        false,
                        forcePortable || Boolean.getBoolean(StdModuleSource.FORCE_PORTABLE_PROP));
        return sourceLookupFor(std).orElse(standardLibrarySourceLookup());
    }

    /** Creates a {@link SourceLookup} backed by a {@link ModuleSource} (including embedded std). */
    public static SourceLookup sourceLookupFor(ModuleSource source) {
        if (source == null) {
            return SourceLookup.EMPTY;
        }
        return name -> {
            if (name == null || name.isEmpty()) {
                return Optional.empty();
            }
            try {
                ModuleId id = source.identify(name);
                if (id != null) {
                    ModuleText text = source.read(id);
                    return text != null ? Optional.ofNullable(text.text()) : Optional.empty();
                }
            } catch (IOException | RuntimeException ignored) {
                // Fall through.
            }
            return Optional.empty();
        };
    }
}
