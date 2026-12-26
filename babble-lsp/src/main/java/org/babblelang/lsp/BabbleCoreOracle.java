package org.babblelang.lsp;

import com.fasterxml.jackson.jr.ob.JSON;
import java.io.IOException;
import java.io.StringWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import javax.script.ScriptException;
import javax.script.SimpleScriptContext;
import org.babblelang.analysis.ScopeAnalysis;
import org.babblelang.common.SourceSpan;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.diagnostics.ExplainLoader;
import org.babblelang.diagnostics.LabeledSpan;
import org.babblelang.diagnostics.Severity;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.DiagnosticScriptException;
import org.babblelang.engine.ModuleId;
import org.babblelang.engine.ModuleSource;
import org.babblelang.engine.ModuleText;

/**
 * Authoritative JVM semantic oracle backed by {@code babble-core} ({@code BIP086-D5}).
 *
 * <p>Runs front-end analysis ({@link BabbleScriptEngine#analyzeForIde}) against an in-memory
 * overlay {@link ModuleSource} merging dirty editor buffers over disk and embedded {@code std/},
 * without ever compiling bytecode or executing user code.
 */
public final class BabbleCoreOracle {
    private static final int CK_METHOD = 2;
    private static final int CK_FIELD = 5;
    private static final int CK_CLASS = 7;

    private final Function<String, String> overlayReader;
    private volatile WorkspaceDiscovery.WorkspaceLayout layout;
    private volatile ClassLoader targetClassLoader;
    private final boolean allowStdOverride;

    private record CachedAnalysis(
            String text, ScopeAnalysis analysis, TypedTreeOffsetIndex index) {}

    private final Map<String, CachedAnalysis> cache = new ConcurrentHashMap<>();
    private final Map<String, CachedAnalysis> lastGood = new ConcurrentHashMap<>();
    // The texts that could not be analyzed.
    private final Map<String, String> failed = new ConcurrentHashMap<>();
    // How often each file, or something that it imports, has changed.
    private final Map<String, Integer> changes = new ConcurrentHashMap<>();
    private volatile boolean analyzedInBackground;

    public BabbleCoreOracle(
            WorkspaceDiscovery.WorkspaceLayout layout,
            Function<String, String> overlayReader,
            boolean allowStdOverride) {
        this.layout = layout;
        this.overlayReader = overlayReader;
        this.allowStdOverride = allowStdOverride;
        this.targetClassLoader =
                WorkspaceDiscovery.buildClassLoader(
                        layout.classpathEntries(), BabbleCoreOracle.class.getClassLoader());
    }

    public void updateLayout(WorkspaceDiscovery.WorkspaceLayout nextLayout) {
        ClassLoader nextClassLoader =
                WorkspaceDiscovery.buildClassLoader(
                        nextLayout.classpathEntries(), BabbleCoreOracle.class.getClassLoader());
        synchronized (changes) {
            this.layout = nextLayout;
            this.targetClassLoader = nextClassLoader;
            changes.replaceAll((sourceName, count) -> count + 1);
            cache.clear();
            lastGood.clear();
            failed.clear();
        }
    }

    /**
     * Whether someone else calls {@link #analyzeDocumentJson} after every change. A hover then
     * never waits for an analysis ({@code BIP086-I17}).
     */
    public void setAnalyzedInBackground(boolean analyzedInBackground) {
        this.analyzedInBackground = analyzedInBackground;
    }

    /** Forgets what is known about {@code uri}, also by an analysis that is still running. */
    public void invalidate(String uri) {
        if (uri != null) {
            String sourceName = uriToPathString(uri);
            synchronized (changes) {
                changes.merge(sourceName, 1, Integer::sum);
                cache.remove(sourceName);
                failed.remove(sourceName);
            }
        }
    }

    /**
     * Analyzes {@code uri} and returns a JSON array of {@code OracleDiagnostic} objects, or {@code
     * null} when the analysis itself failed, so that callers don't mistake it for a clean file.
     */
    public String analyzeDocumentJson(String uri) {
        String text = readSource(uri);
        if (text == null) {
            return null;
        }
        try {
            List<Diagnostic> diags = new ArrayList<>();
            CachedAnalysis cached = analyzeOrGet(uri, text, diags);
            if (cached != null && cached.analysis() != null) {
                diags.addAll(cached.analysis().structuredErrors());
                if (diags.isEmpty() && !cached.analysis().typeDiagnostics().isEmpty()) {
                    String srcName = uriToPathString(uri);
                    for (ScopeAnalysis.Warning td : cached.analysis().typeDiagnostics()) {
                        org.babblelang.common.SourceSpan sp =
                                td.line() > 0
                                        ? new org.babblelang.common.SourceSpan(
                                                srcName,
                                                td.line(),
                                                Math.max(1, td.column()),
                                                td.line(),
                                                Math.max(1, td.column()),
                                                -1,
                                                -1)
                                        : org.babblelang.common.SourceSpan.lineOnly(srcName, 1);
                        org.babblelang.diagnostics.DiagnosticCode code =
                                org.babblelang.analysis.DiagnosticHints.classify(
                                        td.message(), org.babblelang.diagnostics.Severity.ERROR);
                        diags.add(Diagnostic.error(code, td.message(), sp).build());
                    }
                }
                diags.addAll(cached.analysis().structuredWarnings());
            } else if (diags.isEmpty()) {
                return null;
            }
            return serializeDiagnostics(uri, diags);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /**
     * Returns a JSON object {@code {type, effects, capability, detail}} for the word at a position,
     * or {@code null} when there is nothing to say about it, or not yet.
     */
    public String hoverAtJson(String uri, int line, int col) {
        try {
            String text = readSource(uri);
            if (text == null) {
                return null;
            }
            String sourceName = uriToPathString(uri);
            CachedAnalysis known =
                    analyzedInBackground
                            ? cached(sourceName, text)
                            : analyzeOrGet(uri, text, new ArrayList<>());
            if (known == null && text.equals(failed.get(sourceName))) {
                known = lastGood.get(sourceName);
            }
            // Positions in an older text only hold where nothing moved.
            if (known == null || !lineAt(known.text(), line).equals(lineAt(text, line))) {
                return null;
            }
            TypedTreeOffsetIndex.HoverHit hit = known.index().hoverAt(known.text(), line, col);
            if (hit == null || hit.typeText().isEmpty()) {
                return null;
            }
            Map<String, Object> obj = new LinkedHashMap<>();
            obj.put("type", hit.typeText());
            obj.put("effects", hit.effectText());
            obj.put("capability", hit.capabilityText());
            obj.put("detail", hit.detail());
            return JSON.std.asString(obj);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Returns Java interop member completions as a JSON array of {@code {name, kind, detail, doc}}
     * for both static Java classes (e.g. {@code java.lang.Math.}) and Java instances from the typed
     * AST (e.g. {@code sb.}) ({@code BIP086-I11}).
     */
    public String completionsAtJson(String uri, int line, int col, String receiverChain) {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            if (receiverChain != null && !receiverChain.isBlank()) {
                Class<?> cls = tryLoadJavaClass(receiverChain);
                if (cls != null) {
                    addJavaMembers(cls, true, out);
                    return JSON.std.asString(out);
                }
            }
            TypedTreeOffsetIndex.JavaTypeHit hit = javaReceiver(uri, line, col, receiverChain);
            if (hit != null) {
                addJavaMembers(hit.javaClass(), hit.isStaticClass(), out);
            }
            return JSON.std.asString(out);
        } catch (Exception e) {
            return "[]";
        }
    }

    /** The 1-based {@code line} of {@code text}, or an empty string. */
    private static String lineAt(String text, int line) {
        return text.lines().skip(line - 1L).findFirst().orElse("");
    }

    /** The Java type of what precedes the dot of the member name at 1-based {@code (line, col)}. */
    private TypedTreeOffsetIndex.JavaTypeHit javaReceiver(
            String uri, int line, int col, String receiverText) {
        String text = readSource(uri);
        if (text == null) {
            return null;
        }
        int cursor = 0;
        for (int l = 1; l < line; l++) {
            cursor = text.indexOf('\n', cursor) + 1;
        }
        cursor = Math.min(cursor + col - 1, text.length());
        int dot = cursor;
        while (dot > 0 && Character.isJavaIdentifierPart(text.charAt(dot - 1))) {
            dot--;
        }
        if (dot == 0 || text.charAt(dot - 1) != '.') {
            return null;
        }
        dot -= dot > 1 && text.charAt(dot - 2) == '?' ? 2 : 1;
        CachedAnalysis whole = analyzeOrGet(uri, text, new ArrayList<>());
        if (whole == null) {
            // A member name that is not typed yet is a syntax error: do without it.
            String before = text.substring(0, dot) + text.substring(cursor);
            whole = analyze(uriToPathString(uri), before, new ArrayList<>());
        }
        if (whole != null) {
            return whole.index().javaTypeEndingAt(dot - 1);
        }
        CachedAnalysis last = lastGood.get(uriToPathString(uri));
        return last != null && receiverText != null && !receiverText.isBlank()
                ? last.index().javaTypeOfText(last.text(), receiverText, line)
                : null;
    }

    /** Looks up {@code --explain <CODE>} Markdown documentation from {@link ExplainLoader}. */
    public String explainCode(String code) {
        return ExplainLoader.explain(code).orElse(null);
    }

    private CachedAnalysis cached(String sourceName, String text) {
        CachedAnalysis known = cache.get(sourceName);
        return known != null && known.text().equals(text) ? known : null;
    }

    private CachedAnalysis analyzeOrGet(String uri, String text, List<Diagnostic> outErrors) {
        String sourceName = uriToPathString(uri);
        CachedAnalysis prev = cached(sourceName, text);
        if (prev != null) {
            return prev;
        }
        int changesBefore = changes.computeIfAbsent(sourceName, name -> 0);
        CachedAnalysis next = analyze(sourceName, text, outErrors);
        synchronized (changes) {
            // Something changed meanwhile, so this may not hold any more.
            if (changes.get(sourceName) != changesBefore) {
                return next;
            }
            if (next != null) {
                cache.put(sourceName, next);
                lastGood.put(sourceName, next);
                failed.remove(sourceName);
            } else {
                failed.put(sourceName, text);
            }
        }
        return next;
    }

    private CachedAnalysis analyze(String sourceName, String text, List<Diagnostic> outErrors) {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, BabbleScriptEngine.Mode.COMPILE);
        engine.put(BabbleScriptEngine.ALLOW_STD_OVERRIDE, allowStdOverride);
        if (!layout.searchRoots().isEmpty()) {
            engine.put(BabbleScriptEngine.MODULE_PATH, layout.searchRoots());
        }
        if (targetClassLoader != null) {
            engine.put(BabbleScriptEngine.CLASS_LOADER, targetClassLoader);
        }
        SimpleScriptContext ctx = new SimpleScriptContext();
        ctx.setErrorWriter(new StringWriter());
        try {
            engine.put(BabbleScriptEngine.MODULE_SOURCE, buildOverlaySource());
            ScopeAnalysis analysis = engine.analyzeForIde(text, sourceName, ctx);
            return new CachedAnalysis(text, analysis, TypedTreeOffsetIndex.build(analysis));
        } catch (DiagnosticScriptException dse) {
            outErrors.addAll(dse.diagnostics());
            return null;
        } catch (ScriptException se) {
            return null;
        }
    }

    /**
     * Files under their absolute paths, with open editor buffers over the disk. An import is
     * resolved from the importing file's directory, then from the workspace and search roots.
     */
    private ModuleSource buildOverlaySource() {
        List<Path> roots = new ArrayList<>();
        roots.add(layout.root());
        for (Path sr : layout.searchRoots()) {
            if (!roots.contains(sr)) {
                roots.add(sr);
            }
        }
        return new ModuleSource() {
            @Override
            public ModuleId resolve(String name, ModuleId importer) throws IOException {
                List<Path> directories = new ArrayList<>(roots.size() + 1);
                if (importer != null) {
                    Path parent = Path.of(importer.key()).getParent();
                    if (parent != null) {
                        directories.add(parent);
                    }
                }
                directories.addAll(nearestFirst(roots, directories));
                for (Path directory : directories) {
                    Path candidate = directory.resolve(name).normalize();
                    if (overlayText(candidate) != null || Files.isRegularFile(candidate)) {
                        return moduleId(candidate);
                    }
                }
                throw new NoSuchFileException(directories.getFirst().resolve(name).toString());
            }

            @Override
            public ModuleId identify(String sourceName) {
                try {
                    return moduleId(Path.of(sourceName).toAbsolutePath().normalize());
                } catch (InvalidPathException e) {
                    return null;
                }
            }

            @Override
            public ModuleText read(ModuleId module) throws IOException {
                Path p = Path.of(module.key());
                String dirty = overlayText(p);
                if (dirty != null) {
                    return new ModuleText(
                            dirty, "overlay:" + Integer.toHexString(dirty.hashCode()));
                }
                return new ModuleText(
                        Files.readString(p), "file:" + Files.getLastModifiedTime(p).toMillis());
            }
        };
    }

    /** The same order as {@code nearestRoots} in {@code vfs.ba}: a file means its own project. */
    private static List<Path> nearestFirst(List<Path> roots, List<Path> importerDirectory) {
        if (importerDirectory.isEmpty()) {
            return roots;
        }
        Path directory = importerDirectory.getFirst();
        return roots.stream()
                .sorted(Comparator.comparingInt((Path root) -> -sharedDepth(root, directory)))
                .toList();
    }

    private static int sharedDepth(Path a, Path b) {
        int depth = 0;
        int limit = Math.min(a.getNameCount(), b.getNameCount());
        while (depth < limit && a.getName(depth).equals(b.getName(depth))) {
            depth++;
        }
        return depth;
    }

    private static ModuleId moduleId(Path path) {
        return new ModuleId(path.toString(), path.toString());
    }

    private String overlayText(Path path) {
        return overlayReader.apply(path.toUri().toString());
    }

    private String readSource(String uri) {
        String dirty = overlayReader.apply(uri);
        if (dirty != null) {
            return dirty;
        }
        try {
            Path p = Path.of(uriToPathString(uri));
            if (Files.isRegularFile(p)) {
                return Files.readString(p);
            }
        } catch (Exception ignored) {
            // Virtual or unreadable URI
        }
        return null;
    }

    private Class<?> tryLoadJavaClass(String name) {
        try {
            return Class.forName(name, false, targetClassLoader);
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        }
    }

    private static void addJavaMembers(
            Class<?> cls, boolean staticOnly, List<Map<String, Object>> out) {
        Set<String> seen = new TreeSet<>();
        for (Method m : cls.getMethods()) {
            if (Modifier.isStatic(m.getModifiers()) != staticOnly) {
                continue;
            }
            if (!seen.add(m.getName())) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", m.getName());
            item.put("kind", CK_METHOD);
            item.put("detail", formatJavaMethod(m));
            item.put("doc", "Java method on `" + cls.getName() + "`");
            out.add(item);
        }
        for (Field f : cls.getFields()) {
            if (Modifier.isStatic(f.getModifiers()) != staticOnly) {
                continue;
            }
            if (!seen.add(f.getName())) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", f.getName());
            item.put("kind", CK_FIELD);
            item.put("detail", f.getType().getSimpleName());
            item.put("doc", "Java field on `" + cls.getName() + "`");
            out.add(item);
        }
        if (staticOnly) {
            for (Class<?> nested : cls.getClasses()) {
                if (!seen.add(nested.getSimpleName())) {
                    continue;
                }
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("name", nested.getSimpleName());
                item.put("kind", CK_CLASS);
                item.put("detail", nested.getName());
                item.put("doc", "Java nested type");
                out.add(item);
            }
        }
    }

    private static String formatJavaMethod(Method m) {
        StringBuilder sb = new StringBuilder("(");
        Class<?>[] pts = m.getParameterTypes();
        for (int i = 0; i < pts.length; i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(pts[i].getSimpleName());
        }
        sb.append("): ").append(m.getReturnType().getSimpleName());
        return sb.toString();
    }

    private static String serializeDiagnostics(String defaultUri, List<Diagnostic> diags)
            throws IOException {
        List<Map<String, Object>> list = new ArrayList<>(diags.size());
        for (Diagnostic d : diags) {
            SourceSpan sp = d.primarySpan();
            Map<String, Object> obj = new LinkedHashMap<>();
            obj.put("uri", defaultUri);
            obj.put("code", d.code().code());
            obj.put("severity", d.severity() == Severity.WARNING ? 2 : 1);
            obj.put("message", d.message());
            int sl = sp.hasLocation() ? sp.line() : 1;
            int sc = sp.hasColumn() ? sp.column() : 1;
            int el = sp.endLine() > 0 ? sp.endLine() : sl;
            int ec = sp.endColumn() > 0 ? sp.endColumn() : sc;
            obj.put("startLine", sl);
            obj.put("startCol", sc);
            obj.put("endLine", el);
            obj.put("endCol", ec);

            List<Map<String, Object>> rel = new ArrayList<>();
            for (LabeledSpan sec : d.secondary()) {
                SourceSpan ssp = sec.span();
                Map<String, Object> rm = new LinkedHashMap<>();
                String rUri =
                        ssp.sourceName() != null && !ssp.sourceName().isEmpty()
                                ? pathToUri(ssp.sourceName(), defaultUri)
                                : defaultUri;
                rm.put("uri", rUri);
                rm.put("startLine", ssp.hasLocation() ? ssp.line() : 1);
                rm.put("startCol", ssp.hasColumn() ? ssp.column() : 1);
                rm.put("endLine", ssp.endLine() > 0 ? ssp.endLine() : Math.max(1, ssp.line()));
                rm.put("endCol", ssp.endColumn() > 0 ? ssp.endColumn() : Math.max(1, ssp.column()));
                rm.put("message", sec.label());
                rel.add(rm);
            }
            obj.put("related", rel);
            obj.put("helps", d.helps());
            list.add(obj);
        }
        return JSON.std.asString(list);
    }

    static String uriToPathString(String uri) {
        if (uri == null) {
            return "<input>";
        }
        if (uri.startsWith("file://")) {
            try {
                return Path.of(URI.create(uri)).toAbsolutePath().normalize().toString();
            } catch (Exception ignored) {
                return uri.substring("file://".length());
            }
        }
        return uri;
    }

    private static String pathToUri(String pathOrName, String fallback) {
        if (pathOrName.startsWith("file://") || pathOrName.startsWith("babble-std://")) {
            return pathOrName;
        }
        try {
            Path p = Path.of(pathOrName);
            if (p.isAbsolute()) {
                return p.normalize().toUri().toString();
            }
        } catch (Exception ignored) {
            // Fall through
        }
        return fallback;
    }
}
