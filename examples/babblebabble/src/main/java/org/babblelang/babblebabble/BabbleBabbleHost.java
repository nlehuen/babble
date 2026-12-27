package org.babblelang.babblebabble;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;
import javax.script.CompiledScript;
import javax.script.ScriptContext;
import javax.script.ScriptException;
import org.babblelang.analysis.model.CompilationTarget;
import org.babblelang.common.BabbleFrame;
import org.babblelang.common.SourceSpan;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.diagnostics.DiagnosticCode;
import org.babblelang.diagnostics.LabelStyle;
import org.babblelang.diagnostics.LabeledSpan;
import org.babblelang.diagnostics.Severity;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.BabbleSession;
import org.babblelang.engine.ClassPathModuleSource;
import org.babblelang.engine.DiagnosticScriptException;
import org.babblelang.engine.EngineDiagnostics;
import org.babblelang.engine.ModuleId;
import org.babblelang.engine.ModuleSource;
import org.babblelang.engine.StdModuleSource;
import org.babblelang.runtime.jvm.BabbleException;
import org.babblelang.runtime.jvm.Callable;
import org.babblelang.runtime.jvm.Members;
import org.babblelang.runtime.jvm.ScriptRuntime;

/**
 * JVM host adapter that compiles {@code babblebabble/jvm_bridge.ba} once per optimization level and
 * executes guest Babble scripts and sessions through it ({@code BIP035-D2}, {@code BIP035-I4}).
 */
public final class BabbleBabbleHost {
    /** System property overriding the optimization level used to compile babblebabble itself. */
    public static final String HOST_OPT_PROP = "babble.babblebabble.hostOpt";

    /** System property enabling optional host static checking prior to guest execution. */
    public static final String HOST_CHECK_PROP = "babble.babblebabble.hostCheck";

    private static final String[] NO_NAMES = null;
    private static final ClassPathModuleSource EMBEDDED_STD =
            new ClassPathModuleSource(
                    StdModuleSource.class.getClassLoader(), StdModuleSource.STD_RESOURCE_PREFIX);

    record CompiledHost(
            Callable evalScript,
            Callable openSession,
            Callable evalInSession,
            Callable closeSession,
            Callable classifyInput,
            Callable toJavaValue,
            ScriptRuntime runtime) {}

    private static final Map<Integer, CompiledHost> CACHE = new ConcurrentHashMap<>();

    private BabbleBabbleHost() {}

    /** Compiles a guest script for deferred execution under {@link BabbleBabbleScript}. */
    public static CompiledScript compile(
            BabbleScriptEngine engine, Reader reader, String sourceName, ScriptContext context)
            throws ScriptException {
        String source = readAll(reader);
        return new BabbleBabbleScript(engine, source, sourceName);
    }

    /** Evaluates a one-shot guest script through the compiled babblebabble runtime. */
    public static Object evalSource(
            BabbleScriptEngine engine, String source, String sourceName, ScriptContext context)
            throws ScriptException {
        if (isHostCheckEnabled(engine)) {
            runHostStaticCheck(engine, source, sourceName, context);
        }
        CompiledHost host = compiledHost(hostOptLevel(engine));
        BiFunction<String, String, String[]> resolver = moduleResolver(engine, sourceName);
        Writer writer = context != null ? context.getWriter() : null;
        List<String> guestArgs = extractGuestArgs(engine, context);
        Object evalResult;
        synchronized (host) {
            try {
                evalResult =
                        host.evalScript.call(
                                host.runtime,
                                new Object[] {source, sourceName, writer, resolver, guestArgs},
                                NO_NAMES,
                                null);
            } catch (BabbleException e) {
                throw new ScriptException(e);
            }
            return unwrapResult(host, evalResult, sourceName, context);
        }
    }

    /** Opens a persistent guest session for {@link BabbleSession}. */
    public static BabbleBabbleSession openSession(
            BabbleScriptEngine engine, ScriptContext context) {
        CompiledHost host = compiledHost(hostOptLevel(engine));
        BiFunction<String, String, String[]> resolver = moduleResolver(engine, "<input>");
        Writer writer = context != null ? context.getWriter() : null;
        List<String> guestArgs = extractGuestArgs(engine, context);
        Object sessionHandle;
        synchronized (host) {
            sessionHandle =
                    host.openSession.call(
                            host.runtime,
                            new Object[] {writer, resolver, guestArgs},
                            NO_NAMES,
                            null);
        }
        return new BabbleBabbleSession(host, sessionHandle);
    }

    /** Classifies REPL input completeness using babblebabble's own lexer/parser. */
    public static BabbleSession.Input classify(String source) {
        CompiledHost host = compiledHost(defaultHostOpt());
        Object raw;
        synchronized (host) {
            raw = host.classifyInput.call(host.runtime, new Object[] {source}, NO_NAMES, null);
        }
        int code = raw instanceof Number n ? n.intValue() : 1;
        return switch (code) {
            case 0 -> BabbleSession.Input.EMPTY;
            case 2 -> BabbleSession.Input.INCOMPLETE;
            default -> BabbleSession.Input.COMPLETE;
        };
    }

    static Object evalSessionInput(
            CompiledHost host, Object sessionHandle, String source, String sourceName)
            throws ScriptException {
        synchronized (host) {
            Object evalResult;
            try {
                evalResult =
                        host.evalInSession.call(
                                host.runtime,
                                new Object[] {sessionHandle, source, sourceName},
                                NO_NAMES,
                                null);
            } catch (BabbleException e) {
                throw new ScriptException(e);
            }
            return unwrapResult(host, evalResult, sourceName, null);
        }
    }

    static void closeSessionHandle(CompiledHost host, Object sessionHandle) {
        synchronized (host) {
            host.closeSession.call(host.runtime, new Object[] {sessionHandle}, NO_NAMES, null);
        }
    }

    @SuppressWarnings("unchecked")
    private static Object unwrapResult(
            CompiledHost host, Object evalResult, String sourceName, ScriptContext context)
            throws ScriptException {
        boolean ok = Boolean.TRUE.equals(Members.select(evalResult, "ok", "EvalResult"));
        List<Diagnostic> warnings = extractDiagnosticList(evalResult, "warnings", sourceName);
        if (context != null && !warnings.isEmpty()) {
            Object capObj = context.getAttribute(EngineDiagnostics.DIAGNOSTIC_CAPTURE);
            if (capObj instanceof List<?> rawList) {
                ((List<Diagnostic>) rawList).addAll(warnings);
            }
            boolean suppressWriter =
                    Boolean.TRUE.equals(
                            context.getAttribute(EngineDiagnostics.SUPPRESS_ERROR_WRITER));
            Writer errWriter = !suppressWriter ? context.getErrorWriter() : null;
            if (errWriter != null) {
                Object renderedObj =
                        Members.select(evalResult, "renderedWarnings", "EvalResult");
                String renderedWarns = renderedObj != null ? String.valueOf(renderedObj) : "";
                if (!renderedWarns.isEmpty()) {
                    try {
                        errWriter.write(renderedWarns);
                        errWriter.write(System.lineSeparator());
                        errWriter.flush();
                    } catch (IOException ignored) {
                        // Best-effort warning output.
                    }
                }
            }
        }
        if (ok && !warnings.isEmpty() && EngineDiagnostics.resolveDenyWarnings(context)) {
            Diagnostic first = warnings.get(0);
            String msg = first.message();
            int line = first.primary().span().line();
            int col = first.primary().span().column();
            DiagnosticScriptException se =
                    new DiagnosticScriptException(
                            msg,
                            sourceName != null ? sourceName : "<input>",
                            line,
                            col,
                            warnings,
                            List.of());
            se.initCause(new BabbleException(msg));
            throw se;
        }
        if (!ok) {
            Object errObj = Members.select(evalResult, "error", "EvalResult");
            String msg = errObj != null ? String.valueOf(errObj) : "Runtime error";
            Object lineObj = Members.select(evalResult, "errorLine", "EvalResult");
            Object colObj = Members.select(evalResult, "errorCol", "EvalResult");
            int line = lineObj instanceof Number n ? n.intValue() : -1;
            int col = colObj instanceof Number n ? n.intValue() : -1;
            List<Diagnostic> diags = extractDiagnosticList(evalResult, "errors", sourceName);
            if (diags.isEmpty()) {
                Diagnostic diag = extractDiagnostic(evalResult, msg, sourceName, line, col);
                if (diag != null) {
                    diags = List.of(diag);
                }
            }
            if (context != null && !diags.isEmpty()) {
                Object capObj = context.getAttribute(EngineDiagnostics.DIAGNOSTIC_CAPTURE);
                if (capObj instanceof List<?> rawList) {
                    ((List<Diagnostic>) rawList).addAll(diags);
                }
            }
            List<BabbleFrame> frames = extractFrames(evalResult);
            if (line > 0) {
                DiagnosticScriptException se =
                        new DiagnosticScriptException(
                                msg,
                                sourceName != null ? sourceName : "<input>",
                                line,
                                col,
                                diags,
                                frames);
                se.initCause(new BabbleException(msg));
                throw se;
            }
            DiagnosticScriptException se =
                    new DiagnosticScriptException(msg, null, -1, -1, diags, frames);
            se.initCause(new BabbleException(msg));
            throw se;
        }
        Object val = Members.select(evalResult, "value", "EvalResult");
        return host.toJavaValue.call(host.runtime, new Object[] {val}, NO_NAMES, null);
    }

    private static List<Diagnostic> extractDiagnosticList(
            Object evalResult, String fieldName, String fallbackFile) {
        List<Diagnostic> out = new ArrayList<>();
        try {
            Object rawList = Members.select(evalResult, fieldName, "EvalResult");
            if (rawList instanceof Iterable<?> it) {
                for (Object rawDiag : it) {
                    Diagnostic d = convertDiagnostic(rawDiag, fallbackFile, -1, -1);
                    if (d != null) {
                        out.add(d);
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // Fall back to empty if field unavailable.
        }
        return out;
    }

    private static Diagnostic extractDiagnostic(
            Object evalResult, String fallbackMsg, String fallbackFile, int line, int col) {
        try {
            Object rawDiag = Members.select(evalResult, "diagnostic", "EvalResult");
            return convertDiagnostic(rawDiag, fallbackFile, line, col);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static Diagnostic convertDiagnostic(
            Object rawDiag, String fallbackFile, int line, int col) {
        if (rawDiag == null) {
            return null;
        }
        try {
            String codeStr = String.valueOf(Members.select(rawDiag, "code", "Diagnostic"));
            DiagnosticCode code = DiagnosticCode.parse(codeStr).orElse(DiagnosticCode.E0606);
            Object sevObj = Members.select(rawDiag, "severity", "Diagnostic");
            Severity sev =
                    sevObj != null && "WARNING".equals(String.valueOf(sevObj))
                            ? Severity.WARNING
                            : Severity.ERROR;
            String message = String.valueOf(Members.select(rawDiag, "message", "Diagnostic"));
            LabeledSpan primary =
                    extractLabeledSpan(
                            Members.select(rawDiag, "primary", "Diagnostic"),
                            LabelStyle.PRIMARY,
                            fallbackFile);
            if (primary == null) {
                SourceSpan fallback =
                        line > 0
                                ? (col > 0
                                        ? SourceSpan.point(fallbackFile, line, col)
                                        : SourceSpan.lineOnly(fallbackFile, line))
                                : SourceSpan.UNKNOWN;
                primary = LabeledSpan.primary(fallback);
            }
            List<LabeledSpan> secondary = new ArrayList<>();
            Object rawSecs = Members.select(rawDiag, "secondary", "Diagnostic");
            if (rawSecs instanceof Iterable<?> it) {
                for (Object item : it) {
                    LabeledSpan ls = extractLabeledSpan(item, LabelStyle.SECONDARY, fallbackFile);
                    if (ls != null) {
                        secondary.add(ls);
                    }
                }
            }
            List<String> notes = extractStringList(Members.select(rawDiag, "notes", "Diagnostic"));
            List<String> helps = extractStringList(Members.select(rawDiag, "helps", "Diagnostic"));
            return new Diagnostic(code, sev, message, primary, secondary, notes, helps);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static LabeledSpan extractLabeledSpan(
            Object rawLs, LabelStyle defaultStyle, String fallbackFile) {
        if (rawLs == null) {
            return null;
        }
        Object rawSp = Members.select(rawLs, "span", "LabeledSpan");
        if (rawSp == null) {
            return null;
        }
        Object fileObj = Members.select(rawSp, "file", "SourceSpan");
        String file = fileObj != null ? String.valueOf(fileObj) : fallbackFile;
        int line = ((Number) Members.select(rawSp, "line", "SourceSpan")).intValue();
        int col = ((Number) Members.select(rawSp, "column", "SourceSpan")).intValue();
        int endLine = ((Number) Members.select(rawSp, "endLine", "SourceSpan")).intValue();
        int endCol = ((Number) Members.select(rawSp, "endColumn", "SourceSpan")).intValue();
        SourceSpan sp =
                line > 0
                        ? new SourceSpan(
                                file, line, col, endLine > 0 ? endLine : line, endCol)
                        : SourceSpan.UNKNOWN;
        Object lblObj = Members.select(rawLs, "label", "LabeledSpan");
        String label = lblObj != null ? String.valueOf(lblObj) : "";
        return new LabeledSpan(sp, label, defaultStyle);
    }

    private static List<String> extractStringList(Object raw) {
        List<String> out = new ArrayList<>();
        if (raw instanceof Iterable<?> it) {
            for (Object item : it) {
                if (item != null) {
                    out.add(String.valueOf(item));
                }
            }
        }
        return out;
    }

    private static List<BabbleFrame> extractFrames(Object evalResult) {
        List<BabbleFrame> out = new ArrayList<>();
        try {
            Object rawFrames = Members.select(evalResult, "frames", "EvalResult");
            if (rawFrames instanceof Iterable<?> it) {
                for (Object f : it) {
                    String mod = String.valueOf(Members.select(f, "moduleName", "BabbleFrame"));
                    String sym = String.valueOf(Members.select(f, "symbolName", "BabbleFrame"));
                    int ln = ((Number) Members.select(f, "line", "BabbleFrame")).intValue();
                    boolean inl =
                            Boolean.TRUE.equals(Members.select(f, "inlined", "BabbleFrame"));
                    out.add(new BabbleFrame(mod, sym, ln, inl));
                }
            }
        } catch (RuntimeException ignored) {
            // Leave empty if frames unavailable.
        }
        return out;
    }

    private static CompiledHost compiledHost(int optLevel) {
        return CACHE.computeIfAbsent(optLevel, BabbleBabbleHost::compileBridge);
    }

    private static CompiledHost compileBridge(int optLevel) {
        if (optLevel == 2) {
            CompiledHost precompiled = tryLoadPrecompiledBridge();
            if (precompiled != null) {
                return precompiled;
            }
        }
        try {
            BabbleScriptEngine hostEngine =
                    (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
            hostEngine.put(BabbleScriptEngine.MODE, BabbleScriptEngine.Mode.COMPILE);
            hostEngine.put("babble.opt", optLevel);
            ClassPathModuleSource cpSource =
                    new ClassPathModuleSource(BabbleBabbleHost.class.getClassLoader(), "");
            hostEngine.put(BabbleScriptEngine.MODULE_SOURCE, cpSource);
            hostEngine.put(BabbleScriptEngine.MODULE_PATH, List.of(cpSource));
            Object mod = hostEngine.eval("import(\"babblebabble/jvm_bridge.ba\")");
            return wrapBridgeModule(mod);
        } catch (ScriptException e) {
            throw new IllegalStateException("Failed to compile babblebabble host bridge", e);
        }
    }

    private static CompiledHost tryLoadPrecompiledBridge() {
        try {
            org.babblelang.runtime.jvm.Launcher launcher =
                    org.babblelang.runtime.jvm.Launcher.open(
                            BabbleBabbleHost.class.getClassLoader(),
                            new java.io.StringWriter(),
                            List.of());
            if (!launcher.index().modules().containsKey("babblebabble/jvm_bridge.ba")) {
                return null;
            }
            Object mod = launcher.loadModule("babblebabble/jvm_bridge.ba");
            return wrapBridgeModule(mod);
        } catch (Exception e) {
            return null;
        }
    }

    private static CompiledHost wrapBridgeModule(Object mod) {
        ScriptRuntime rt = new ScriptRuntime(null, null, null);
        return new CompiledHost(
                (Callable) Members.select(mod, "evalScript", "jvm_bridge"),
                (Callable) Members.select(mod, "openSession", "jvm_bridge"),
                (Callable) Members.select(mod, "evalInSession", "jvm_bridge"),
                (Callable) Members.select(mod, "closeSession", "jvm_bridge"),
                (Callable) Members.select(mod, "classifyInput", "jvm_bridge"),
                (Callable) Members.select(mod, "toJavaValue", "jvm_bridge"),
                rt);
    }

    private static BiFunction<String, String, String[]> moduleResolver(
            BabbleScriptEngine engine, String entrySourceName) {
        ModuleSource primary = engine.getModuleSource();
        StdModuleSource stdSource =
                new StdModuleSource(
                        primary,
                        engine.getModuleSearchPath(),
                        EMBEDDED_STD,
                        CompilationTarget.WASM_BARE,
                        engine.isStdOverrideAllowed(),
                        true);
        Map<String, ModuleId> knownIds = new ConcurrentHashMap<>();
        if (entrySourceName != null
                && !entrySourceName.isEmpty()
                && !entrySourceName.startsWith("<")) {
            ModuleId entryId = stdSource.identify(entrySourceName);
            if (entryId != null) {
                knownIds.put(entrySourceName, entryId);
            }
        }
        return (spec, fromPath) -> {
            try {
                ModuleId from = fromPath != null ? knownIds.get(fromPath) : null;
                if (from == null
                        && fromPath != null
                        && !fromPath.isEmpty()
                        && !fromPath.startsWith("<")) {
                    from = stdSource.identify(fromPath);
                    if (from != null) {
                        knownIds.put(fromPath, from);
                    }
                }
                ModuleId id = stdSource.resolve(spec, from);
                if (id == null) {
                    return null;
                }
                String text = stdSource.read(id).text();
                String display = id.displayName();
                knownIds.put(display, id);
                return new String[] {display, text};
            } catch (IOException | BabbleException e) {
                return null;
            }
        };
    }

    private static List<String> extractGuestArgs(BabbleScriptEngine engine, ScriptContext context) {
        Object raw = context != null ? context.getAttribute("args") : null;
        if (raw == null) {
            raw = engine.get("args");
        }
        raw = org.babblelang.runtime.jvm.Values.unwrap(raw);
        List<String> out = new ArrayList<>();
        if (raw instanceof Iterable<?> it) {
            for (Object o : it) {
                out.add(String.valueOf(o));
            }
        } else if (raw instanceof String[] arr) {
            for (String s : arr) {
                out.add(s);
            }
        }
        return out;
    }

    private static int hostOptLevel(BabbleScriptEngine engine) {
        Object attr = engine.get(HOST_OPT_PROP);
        if (attr instanceof Number n) {
            return clampOpt(n.intValue());
        }
        if (attr instanceof String s && !s.isBlank()) {
            return clampOpt(Integer.parseInt(s.trim()));
        }
        return defaultHostOpt();
    }

    private static int defaultHostOpt() {
        String prop = System.getProperty(HOST_OPT_PROP);
        if (prop != null && !prop.isBlank()) {
            return clampOpt(Integer.parseInt(prop.trim()));
        }
        return 2;
    }

    private static int clampOpt(int level) {
        return Math.max(0, Math.min(2, level));
    }

    private static boolean isHostCheckEnabled(BabbleScriptEngine engine) {
        Object attr = engine.get(HOST_CHECK_PROP);
        if (attr instanceof Boolean b) {
            return b;
        }
        if (attr instanceof String s) {
            return Boolean.parseBoolean(s.trim());
        }
        return Boolean.getBoolean(HOST_CHECK_PROP);
    }

    private static void runHostStaticCheck(
            BabbleScriptEngine engine, String source, String sourceName, ScriptContext context)
            throws ScriptException {
        BabbleScriptEngine checker =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        checker.put(BabbleScriptEngine.MODE, BabbleScriptEngine.Mode.INTERPRET);
        checker.put(BabbleScriptEngine.MODULE_SOURCE, engine.getModuleSource());
        if (engine.get(BabbleScriptEngine.MODULE_PATH) != null) {
            checker.put(BabbleScriptEngine.MODULE_PATH, engine.get(BabbleScriptEngine.MODULE_PATH));
        }
        if (sourceName != null) {
            checker.put(javax.script.ScriptEngine.FILENAME, sourceName);
        }
        checker.compile(source);
    }

    private static String readAll(Reader reader) throws ScriptException {
        try (Reader r = reader) {
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[4096];
            int n;
            while ((n = r.read(buf)) >= 0) {
                sb.append(buf, 0, n);
            }
            return sb.toString();
        } catch (IOException e) {
            throw new ScriptException(e);
        }
    }

    /** Compiles and caches the bridge explicitly (useful in benchmarks to exclude warmup). */
    public static void warmUp(int optLevel) {
        compiledHost(clampOpt(optLevel));
    }

    /** Clears cached compiled bridges (for tests switching host optimization levels). */
    public static void clearCache() {
        CACHE.clear();
    }

    /**
     * Reads a UTF-8 classpath resource under {@code babblebabble/} (helper for meta-circular M3).
     */
    public static String readBabbleBabbleResource(String name) throws IOException {
        try (var in = BabbleBabbleHost.class.getResourceAsStream("/babblebabble/" + name)) {
            if (in == null) {
                throw new IOException("Missing babblebabble resource: " + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
