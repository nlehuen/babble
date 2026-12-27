package org.babblelang.lsp;

import com.fasterxml.jackson.jr.ob.JSON;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import javax.script.ScriptException;
import org.babblelang.common.TestOnly;
import org.babblelang.diagnostics.ExplainLoader;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.ClassPathModuleSource;
import org.babblelang.format.BabbleFormatHost;
import org.babblelang.runtime.jvm.Callable;
import org.babblelang.runtime.jvm.Launcher;
import org.babblelang.runtime.jvm.Members;
import org.babblelang.runtime.jvm.ScriptRuntime;

/**
 * Single-owner JVM host adapter loading the precompiled {@code -O2} pure-Babble {@code
 * babblelsp/jvm_main.ba} module via {@link Launcher#open} ({@code BIP086-D4}, {@code BIP086-D8}).
 */
public final class BabbleLspHost implements AutoCloseable {
    private static final String[] NO_NAMES = null;
    private static final String JVM_MAIN_KEY = "babblelsp/jvm_main.ba";

    private static final List<String> STD_MODULES =
            List.of(
                    "atoms.ba",
                    "binary.ba",
                    "cli.ba",
                    "collections.ba",
                    "ffi.ba",
                    "func.ba",
                    "hash.ba",
                    "io.ba",
                    "json.ba",
                    "math.ba",
                    "net.ba",
                    "parallel.ba",
                    "sys.ba",
                    "test.ba",
                    "test/host.ba",
                    "text.ba",
                    "time.ba");

    private record CompiledLsp(
            Callable newServer,
            Callable destroyServer,
            Callable fnHeapSize,
            Callable setWorkspaceRoot,
            Callable addSearchRoot,
            Callable registerStdFile,
            Callable registerExplainDoc,
            Callable handleLspMessage,
            Callable handleMcpMessage,
            Callable mergeOracleDiagnosticsJson,
            Callable drainNotificationsJson,
            Callable drainAffectedUrisJson,
            Callable getOpenFileText,
            Callable getDocumentVersion,
            Callable getEarlyCutoffHits,
            Callable getCheckCount,
            Callable formatSource,
            Callable parseResilientSummary,
            ScriptRuntime runtime) {}

    private static volatile CompiledLsp cachedModule;

    private final CompiledLsp mod;
    private final Object serverHandle;
    private final BabbleCoreOracle oracle;
    private final boolean oracleEnabled;
    private final ConcurrentHashMap<String, String> openDocsSnapshot = new ConcurrentHashMap<>();
    private final AtomicBoolean closed = new AtomicBoolean(false);

    public BabbleLspHost(
            WorkspaceDiscovery.WorkspaceLayout layout,
            boolean oracleEnabled,
            boolean allowStdOverride) {
        this.mod = loadCompiledModule();
        this.oracleEnabled = oracleEnabled;

        Function<String, String> readFileFn =
                path -> {
                    try {
                        Path p = Path.of(path);
                        if (Files.isRegularFile(p)) {
                            return Files.readString(p, StandardCharsets.UTF_8);
                        }
                    } catch (Exception ignored) {
                        // Missing or virtual path
                    }
                    return null;
                };
        Function<String, String> listFilesFn =
                rootPath -> {
                    List<Path> files = WorkspaceDiscovery.listBabbleFiles(Path.of(rootPath));
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < files.size(); i++) {
                        if (i > 0) {
                            sb.append('\n');
                        }
                        sb.append(files.get(i).toAbsolutePath().normalize());
                    }
                    return sb.toString();
                };

        // Lock-free snapshot reader so BabbleCoreOracle never re-enters synchronized host methods
        // (BIP086-D8, BIP086-I11).
        BabbleCoreOracle[] oracleBox = new BabbleCoreOracle[1];
        Function<String, String> overlayReader = uri -> openDocsSnapshot.get(overlayKey(uri));

        this.oracle =
                oracleEnabled
                        ? new BabbleCoreOracle(layout, overlayReader, allowStdOverride)
                        : null;
        oracleBox[0] = this.oracle;

        Function<String, String> analyzeFn =
                uri -> oracleBox[0] != null ? oracleBox[0].analyzeDocumentJson(uri) : "[]";
        Function<String, String> hoverFn =
                arg -> {
                    if (oracleBox[0] == null) {
                        return null;
                    }
                    String[] parts = arg.split("\n", 3);
                    if (parts.length < 3) {
                        return null;
                    }
                    return oracleBox[0].hoverAtJson(
                            parts[0], Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
                };
        Function<String, String> completeFn =
                arg -> {
                    if (oracleBox[0] == null) {
                        return "[]";
                    }
                    String[] parts = arg.split("\n", 4);
                    if (parts.length < 4) {
                        return "[]";
                    }
                    return oracleBox[0].completionsAtJson(
                            parts[0],
                            Integer.parseInt(parts[1]),
                            Integer.parseInt(parts[2]),
                            parts[3]);
                };
        Function<String, String> explainFn =
                code -> oracleBox[0] != null ? oracleBox[0].explainCode(code) : null;

        this.serverHandle =
                call(
                        mod.newServer,
                        readFileFn,
                        listFilesFn,
                        oracleEnabled,
                        analyzeFn,
                        hoverFn,
                        completeFn,
                        explainFn);

        setWorkspaceRoot(layout.root().toString());
        for (Path sr : layout.searchRoots()) {
            addSearchRoot(sr.toString());
        }
        mountEmbeddedStd();
        mountExplainBundle();
    }

    public boolean isOracleEnabled() {
        return oracleEnabled && oracle != null;
    }

    public BabbleCoreOracle oracle() {
        return oracle;
    }

    public synchronized void setWorkspaceRoot(String root) {
        call(mod.setWorkspaceRoot, serverHandle, root);
    }

    public synchronized void addSearchRoot(String root) {
        call(mod.addSearchRoot, serverHandle, root);
    }

    public synchronized void registerStdFile(String key, String content) {
        call(mod.registerStdFile, serverHandle, key, content);
    }

    public synchronized void registerExplainDoc(String code, String markdown) {
        call(mod.registerExplainDoc, serverHandle, code, markdown);
    }

    public synchronized String handleLspMessage(String rawJson) {
        Object res = call(mod.handleLspMessage, serverHandle, rawJson);
        syncOpenDocSnapshot(rawJson);
        return res != null ? res.toString() : null;
    }

    /** Clients and {@link Path#toUri} escape file URIs differently: compare them as paths. */
    private static String overlayKey(String uri) {
        return BabbleCoreOracle.uriToPathString(uri);
    }

    static boolean isSameUri(String a, String b) {
        return overlayKey(a).equals(overlayKey(b));
    }

    @SuppressWarnings("unchecked")
    private void syncOpenDocSnapshot(String rawJson) {
        if (rawJson == null
                || (!rawJson.contains("textDocument/didOpen")
                        && !rawJson.contains("textDocument/didChange")
                        && !rawJson.contains("textDocument/didSave")
                        && !rawJson.contains("textDocument/didClose"))) {
            return;
        }
        try {
            Map<String, Object> msg = JSON.std.mapFrom(rawJson);
            String method = msg.get("method") instanceof String s ? s : null;
            if (method == null || !(msg.get("params") instanceof Map<?, ?> p)) {
                return;
            }
            if (!(p.get("textDocument") instanceof Map<?, ?> td)
                    || !(td.get("uri") instanceof String uri)) {
                return;
            }
            if ("textDocument/didClose".equals(method)) {
                openDocsSnapshot.remove(overlayKey(uri));
            } else if ("textDocument/didOpen".equals(method)
                    || "textDocument/didChange".equals(method)
                    || "textDocument/didSave".equals(method)) {
                String text = getOpenFileTextInternal(serverHandle, uri);
                if (text != null) {
                    openDocsSnapshot.put(overlayKey(uri), text);
                } else {
                    openDocsSnapshot.remove(overlayKey(uri));
                }
            }
        } catch (IOException ignored) {
            // Malformed JSON already handled by Babble server
        }
    }

    @Override
    public synchronized void close() {
        if (closed.compareAndSet(false, true)) {
            call(mod.destroyServer, serverHandle);
            openDocsSnapshot.clear();
        }
    }

    /** Returns the number of live callback slots in {@code jvm_main.fnHeap} (for leak tests). */
    public static int fnHeapSize() {
        CompiledLsp m = loadCompiledModule();
        Object res = m.fnHeapSize.call(m.runtime, new Object[0], NO_NAMES, null);
        return res instanceof Number n ? n.intValue() : 0;
    }

    public synchronized String handleMcpMessage(String rawJson) {
        Object res = call(mod.handleMcpMessage, serverHandle, rawJson);
        return res != null ? res.toString() : null;
    }

    public synchronized boolean mergeOracleDiagnosticsJson(
            String uri, int version, String diagsJson) {
        Object res = call(mod.mergeOracleDiagnosticsJson, serverHandle, uri, version, diagsJson);
        return res instanceof Boolean b && b;
    }

    public synchronized List<String> drainNotifications() {
        Object raw = call(mod.drainNotificationsJson, serverHandle);
        if (raw == null) {
            return List.of();
        }
        try {
            List<Object> arr = JSON.std.listFrom(raw.toString());
            List<String> out = new ArrayList<>(arr.size());
            for (Object item : arr) {
                if (item != null) {
                    out.add(item.toString());
                }
            }
            return out;
        } catch (IOException e) {
            return List.of();
        }
    }

    public synchronized List<String> drainAffectedUris() {
        Object raw = call(mod.drainAffectedUrisJson, serverHandle);
        if (raw == null) {
            return List.of();
        }
        try {
            List<Object> arr = JSON.std.listFrom(raw.toString());
            List<String> out = new ArrayList<>(arr.size());
            for (Object item : arr) {
                if (item != null) {
                    out.add(item.toString());
                }
            }
            return out;
        } catch (IOException e) {
            return List.of();
        }
    }

    public boolean isDocumentOpen(String uri) {
        return uri != null && openDocsSnapshot.containsKey(overlayKey(uri));
    }

    public synchronized int getDocumentVersion(String uri) {
        Object res = call(mod.getDocumentVersion, serverHandle, uri);
        return res instanceof Number n ? n.intValue() : 0;
    }

    public synchronized int getEarlyCutoffHits() {
        Object res = call(mod.getEarlyCutoffHits, serverHandle);
        return res instanceof Number n ? n.intValue() : 0;
    }

    /** How many times a module was checked, but for those that import each other. */
    @TestOnly
    public synchronized int getCheckCount() {
        Object res = call(mod.getCheckCount, serverHandle);
        return res instanceof Number n ? n.intValue() : 0;
    }

    /** Formats Babble source directly via pure-Babble {@code babble/format/formatter.ba}. */
    public static String formatPureBabble(String source) {
        return BabbleFormatHost.formatPureBabble(source);
    }

    /** Runs the resilient pure-Babble Pratt parser and returns {@code exprs:errors:comments}. */
    public static String parseResilientSummary(String source) {
        return BabbleFormatHost.parseResilientSummary(source);
    }

    private synchronized String getOpenFileTextInternal(Object handle, String uri) {
        Object res = call(mod.getOpenFileText, handle, uri);
        return res != null ? res.toString() : null;
    }

    private void mountEmbeddedStd() {
        ClassLoader cl = BabbleLspHost.class.getClassLoader();
        try (InputStream bundleIn = cl.getResourceAsStream("babble-lsp/std-bundle.json")) {
            if (bundleIn != null) {
                String json = new String(bundleIn.readAllBytes(), StandardCharsets.UTF_8);
                Map<String, Object> entries = JSON.std.mapFrom(json);
                for (Map.Entry<String, Object> e : entries.entrySet()) {
                    if (e.getValue() != null) {
                        registerStdFile(e.getKey(), e.getValue().toString());
                    }
                }
                return;
            }
        } catch (IOException ignored) {
            // Fall back to direct std resource list below
        }
        for (String name : STD_MODULES) {
            try (InputStream in = cl.getResourceAsStream("org/babblelang/std/" + name)) {
                if (in != null) {
                    String content = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                    registerStdFile("std/" + name, content);
                }
            } catch (IOException ignored) {
                // Best-effort std mounting
            }
        }
    }

    private void mountExplainBundle() {
        ClassLoader cl = BabbleLspHost.class.getClassLoader();
        try (InputStream bundleIn = cl.getResourceAsStream("babble-lsp/explain-bundle.json")) {
            if (bundleIn != null) {
                String json = new String(bundleIn.readAllBytes(), StandardCharsets.UTF_8);
                Map<String, Object> entries = JSON.std.mapFrom(json);
                for (Map.Entry<String, Object> e : entries.entrySet()) {
                    if (e.getValue() != null) {
                        registerExplainDoc(e.getKey(), e.getValue().toString());
                    }
                }
                return;
            }
        } catch (IOException ignored) {
            // Fall back to ExplainLoader directly below
        }
        for (Map.Entry<String, String> e : ExplainLoader.allExplanations().entrySet()) {
            registerExplainDoc(e.getKey(), e.getValue());
        }
    }

    private Object call(Callable fn, Object... args) {
        return fn.call(mod.runtime, args, NO_NAMES, null);
    }

    private static CompiledLsp loadCompiledModule() {
        CompiledLsp local = cachedModule;
        if (local != null) {
            return local;
        }
        synchronized (BabbleLspHost.class) {
            if (cachedModule != null) {
                return cachedModule;
            }
            CompiledLsp precompiled = tryLoadPrecompiled();
            cachedModule = precompiled != null ? precompiled : compileFromClasspath();
            return cachedModule;
        }
    }

    private static CompiledLsp tryLoadPrecompiled() {
        try {
            Launcher launcher =
                    Launcher.open(
                            BabbleLspHost.class.getClassLoader(), new StringWriter(), List.of());
            if (!launcher.index().modules().containsKey(JVM_MAIN_KEY)) {
                return null;
            }
            Object module = launcher.loadModule(JVM_MAIN_KEY);
            return wrap(module);
        } catch (Exception e) {
            return null;
        }
    }

    private static CompiledLsp compileFromClasspath() {
        try {
            BabbleScriptEngine engine =
                    (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
            engine.put(BabbleScriptEngine.MODE, BabbleScriptEngine.Mode.COMPILE);
            engine.put("babble.opt", 1);
            ClassPathModuleSource cpSource =
                    new ClassPathModuleSource(BabbleLspHost.class.getClassLoader(), "");
            engine.put(BabbleScriptEngine.MODULE_SOURCE, cpSource);
            engine.put(BabbleScriptEngine.MODULE_PATH, List.of(cpSource));
            Object module = engine.eval("import(\"" + JVM_MAIN_KEY + "\")");
            return wrap(module);
        } catch (ScriptException e) {
            throw new IllegalStateException("Failed to load pure-Babble LSP module", e);
        }
    }

    private static CompiledLsp wrap(Object module) {
        ScriptRuntime rt = new ScriptRuntime(null, null, null);
        return new CompiledLsp(
                select(module, "newServer"),
                select(module, "destroyServer"),
                select(module, "fnHeapSize"),
                select(module, "setWorkspaceRoot"),
                select(module, "addSearchRoot"),
                select(module, "registerStdFile"),
                select(module, "registerExplainDoc"),
                select(module, "handleLspMessage"),
                select(module, "handleMcpMessage"),
                select(module, "mergeOracleDiagnosticsJson"),
                select(module, "drainNotificationsJson"),
                select(module, "drainAffectedUrisJson"),
                select(module, "getOpenFileText"),
                select(module, "getDocumentVersion"),
                select(module, "getEarlyCutoffHits"),
                select(module, "getCheckCount"),
                select(module, "formatSource"),
                select(module, "parseResilientSummary"),
                rt);
    }

    private static Callable select(Object module, String name) {
        return (Callable) Members.select(module, name, "jvm_main");
    }

    /** Convenience helper for reloading Maven classpath into the live oracle. */
    public synchronized Map<String, Object> reloadMavenClasspath(Path root) {
        if (oracle == null) {
            return Map.of("reloaded", false, "entries", 0);
        }
        List<Path> extraCp = WorkspaceDiscovery.reloadMavenClasspath(root);
        WorkspaceDiscovery.WorkspaceLayout refreshed =
                WorkspaceDiscovery.discover(root, List.of(), extraCp);
        oracle.updateLayout(refreshed);
        return Map.of("reloaded", true, "entries", refreshed.classpathEntries().size());
    }
}
