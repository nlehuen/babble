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
import org.babblelang.analysis.CompilationTarget;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.BabbleSession;
import org.babblelang.engine.ClassPathModuleSource;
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
            return unwrapResult(host, evalResult, sourceName);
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
            return unwrapResult(host, evalResult, sourceName);
        }
    }

    static void closeSessionHandle(CompiledHost host, Object sessionHandle) {
        synchronized (host) {
            host.closeSession.call(host.runtime, new Object[] {sessionHandle}, NO_NAMES, null);
        }
    }

    private static Object unwrapResult(CompiledHost host, Object evalResult, String sourceName)
            throws ScriptException {
        boolean ok = Boolean.TRUE.equals(Members.select(evalResult, "ok", "EvalResult"));
        if (!ok) {
            Object errObj = Members.select(evalResult, "error", "EvalResult");
            String msg = errObj != null ? String.valueOf(errObj) : "Runtime error";
            Object lineObj = Members.select(evalResult, "errorLine", "EvalResult");
            Object colObj = Members.select(evalResult, "errorCol", "EvalResult");
            int line = lineObj instanceof Number n ? n.intValue() : -1;
            int col = colObj instanceof Number n ? n.intValue() : -1;
            if (line > 0) {
                ScriptException se =
                        new ScriptException(
                                msg, sourceName != null ? sourceName : "<input>", line, col);
                se.initCause(new BabbleException(msg));
                throw se;
            }
            throw new ScriptException(new BabbleException(msg));
        }
        Object val = Members.select(evalResult, "value", "EvalResult");
        return host.toJavaValue.call(host.runtime, new Object[] {val}, NO_NAMES, null);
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
            hostEngine.put(
                    BabbleScriptEngine.MODULE_SOURCE,
                    new ClassPathModuleSource(
                            BabbleBabbleHost.class.getClassLoader(), "babblebabble"));
            Object mod = hostEngine.eval("import(\"jvm_bridge.ba\")");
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
