package org.babblelang.common;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Cold per-module debug metadata storing both sub-line runtime spans and {@code -dbg} synthetic
 * SMAP inline-frame chains ({@code BIP062-D3}).
 *
 * <p>Held in memory on {@code CompiledBabbleScript} in dev mode and emitted as deterministic UTF-8
 * {@code <scriptClassInternalName>.debug} sidecars alongside {@code .class} files in {@code -dbg}
 * AOT builds. Never parsed on the happy path; loaded lazily via {@link
 * ClassLoader#getResourceAsStream} only when formatting an uncaught error or stack trace.
 */
public final class DebugIndex {
    public static final String EXTENSION = ".debug";
    private static final String FORMAT_VERSION = "v1";

    public static final DebugIndex EMPTY = new DebugIndex(Map.of(), Map.of());

    /** Sub-line source span recorded for a JVM (class, method, line) location. */
    public record SpanEntry(
            String sourceName, int line, int column, int endLine, int endColumn, boolean coarse) {

        /** Converts this entry to a {@link SourceSpan}. */
        public SourceSpan toSourceSpan() {
            return new SourceSpan(sourceName, line, column, endLine, endColumn);
        }

        /** Merges two spans on the same bytecode line into a coarse union span. */
        public SpanEntry mergeCoarse(SpanEntry other) {
            if (other == null) {
                return this;
            }
            SourceSpan merged = toSourceSpan().merge(other.toSourceSpan());
            return new SpanEntry(
                    merged.sourceName(),
                    merged.line(),
                    merged.column(),
                    merged.endLine(),
                    merged.endColumn(),
                    true);
        }
    }

    /** Reconstructed inline-frame chain and innermost span for a synthetic SMAP line. */
    public record InlineEntry(List<BabbleFrame> frames, SpanEntry innermostSpan) {
        public InlineEntry {
            frames = frames != null ? List.copyOf(frames) : List.of();
        }
    }

    /** Key identifying a JVM bytecode line inside a class method. */
    public record LineKey(String classInternalName, String methodName, int line)
            implements Comparable<LineKey> {
        @Override
        public int compareTo(LineKey o) {
            int c = classInternalName.compareTo(o.classInternalName);
            if (c != 0) {
                return c;
            }
            c = methodName.compareTo(o.methodName);
            if (c != 0) {
                return c;
            }
            return Integer.compare(line, o.line);
        }
    }

    private static final ClassValue<DebugIndex> CLASS_CACHE =
            new ClassValue<>() {
                @Override
                protected DebugIndex computeValue(Class<?> type) {
                    return loadFromClassLoader(type.getName(), type.getClassLoader());
                }
            };

    private static final Map<ClassLoader, Map<String, DebugIndex>> LOADER_CACHE =
            Collections.synchronizedMap(new WeakHashMap<>());

    private final Map<LineKey, SpanEntry> spans;
    private final Map<LineKey, InlineEntry> inlines;

    private DebugIndex(Map<LineKey, SpanEntry> spans, Map<LineKey, InlineEntry> inlines) {
        this.spans = Collections.unmodifiableMap(spans);
        this.inlines = Collections.unmodifiableMap(inlines);
    }

    public boolean isEmpty() {
        return spans.isEmpty() && inlines.isEmpty();
    }

    public Map<LineKey, SpanEntry> spans() {
        return spans;
    }

    public Map<LineKey, InlineEntry> inlines() {
        return inlines;
    }

    public SpanEntry lookupSpan(String classInternalName, String methodName, int line) {
        if (spans.isEmpty() || classInternalName == null || methodName == null || line <= 0) {
            return null;
        }
        return spans.get(new LineKey(classInternalName, methodName, line));
    }

    public InlineEntry lookupInline(
            String classInternalName, String methodName, int syntheticLine) {
        if (inlines.isEmpty()
                || classInternalName == null
                || methodName == null
                || syntheticLine <= 0) {
            return null;
        }
        return inlines.get(new LineKey(classInternalName, methodName, syntheticLine));
    }

    /** Writes this debug index in deterministic sorted UTF-8 tab-separated {@code v1} format. */
    public void write(Writer out) throws IOException {
        out.write(FORMAT_VERSION);
        out.write('\n');
        for (Map.Entry<LineKey, SpanEntry> e : spans.entrySet()) {
            LineKey k = e.getKey();
            SpanEntry v = e.getValue();
            out.write("S\t");
            out.write(escape(k.classInternalName()));
            out.write('\t');
            out.write(escape(k.methodName()));
            out.write('\t');
            out.write(Integer.toString(k.line()));
            out.write('\t');
            writeSpanFields(out, v);
            out.write('\n');
        }
        for (Map.Entry<LineKey, InlineEntry> e : inlines.entrySet()) {
            LineKey k = e.getKey();
            InlineEntry v = e.getValue();
            out.write("I\t");
            out.write(escape(k.classInternalName()));
            out.write('\t');
            out.write(escape(k.methodName()));
            out.write('\t');
            out.write(Integer.toString(k.line()));
            out.write('\t');
            writeSpanFields(out, v.innermostSpan());
            out.write('\t');
            out.write(Integer.toString(v.frames().size()));
            for (BabbleFrame frame : v.frames()) {
                out.write('\t');
                out.write(escapeFrame(frame.moduleName()));
                out.write('|');
                out.write(escapeFrame(frame.symbolName()));
                out.write('|');
                out.write(Integer.toString(frame.line()));
                out.write('|');
                out.write(frame.inlined() ? "1" : "0");
            }
            out.write('\n');
        }
    }

    private static void writeSpanFields(Writer out, SpanEntry v) throws IOException {
        if (v == null) {
            out.write("\t0\t0\t0\t0\t0");
            return;
        }
        out.write(escape(v.sourceName() != null ? v.sourceName() : ""));
        out.write('\t');
        out.write(Integer.toString(v.line()));
        out.write('\t');
        out.write(Integer.toString(v.column()));
        out.write('\t');
        out.write(Integer.toString(v.endLine()));
        out.write('\t');
        out.write(Integer.toString(v.endColumn()));
        out.write('\t');
        out.write(v.coarse() ? "1" : "0");
    }

    /** Serializes this index into UTF-8 bytes for JAR or loose-file emission. */
    public byte[] toBytes() {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (Writer w = new OutputStreamWriter(baos, StandardCharsets.UTF_8)) {
            write(w);
        } catch (IOException e) {
            throw new IllegalStateException("In-memory UTF-8 write failed", e);
        }
        return baos.toByteArray();
    }

    /** Reads a {@link DebugIndex} from UTF-8 {@code .debug} stream bytes. */
    public static DebugIndex read(InputStream in) throws IOException {
        BufferedReader reader =
                new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        String header = reader.readLine();
        if (!FORMAT_VERSION.equals(header)) {
            throw new IOException("Unsupported DebugIndex format version: " + header);
        }
        TreeMap<LineKey, SpanEntry> spans = new TreeMap<>();
        TreeMap<LineKey, InlineEntry> inlines = new TreeMap<>();
        String line;
        while ((line = reader.readLine()) != null) {
            if (line.isEmpty()) {
                continue;
            }
            String[] parts = line.split("\t", -1);
            if (parts.length < 10) {
                throw new IOException("Malformed DebugIndex record: " + line);
            }
            String kind = parts[0];
            LineKey key =
                    new LineKey(unescape(parts[1]), unescape(parts[2]), Integer.parseInt(parts[3]));
            SpanEntry span = parseSpan(parts, 4);
            if ("S".equals(kind)) {
                spans.put(key, span);
            } else if ("I".equals(kind)) {
                if (parts.length < 11) {
                    throw new IOException("Malformed DebugIndex inline record: " + line);
                }
                int count = Integer.parseInt(parts[10]);
                if (parts.length < 11 + count) {
                    throw new IOException("Truncated DebugIndex inline frames: " + line);
                }
                List<BabbleFrame> frames = new ArrayList<>(count);
                for (int i = 0; i < count; i++) {
                    frames.add(parseFrame(parts[11 + i]));
                }
                inlines.put(key, new InlineEntry(frames, span));
            } else {
                throw new IOException("Unknown DebugIndex record kind: " + kind);
            }
        }
        if (spans.isEmpty() && inlines.isEmpty()) {
            return EMPTY;
        }
        return new DebugIndex(spans, inlines);
    }

    private static SpanEntry parseSpan(String[] parts, int offset) {
        String source = unescape(parts[offset]);
        int line = Integer.parseInt(parts[offset + 1]);
        int col = Integer.parseInt(parts[offset + 2]);
        int endLine = Integer.parseInt(parts[offset + 3]);
        int endCol = Integer.parseInt(parts[offset + 4]);
        boolean coarse = "1".equals(parts[offset + 5]);
        if (source.isEmpty() && line <= 0) {
            return null;
        }
        return new SpanEntry(source.isEmpty() ? null : source, line, col, endLine, endCol, coarse);
    }

    private static BabbleFrame parseFrame(String encoded) throws IOException {
        List<String> fields = splitFrameFields(encoded);
        if (fields.size() != 4) {
            throw new IOException("Malformed DebugIndex frame: " + encoded);
        }
        return new BabbleFrame(
                fields.get(0),
                fields.get(1),
                Integer.parseInt(fields.get(2)),
                "1".equals(fields.get(3)));
    }

    /** Lazily loads and caches the per-module {@code .debug} sidecar for a loaded Babble class. */
    public static DebugIndex loadForClass(Class<?> cls) {
        if (cls == null) {
            return EMPTY;
        }
        return CLASS_CACHE.get(cls);
    }

    /**
     * Registers an in-memory {@link DebugIndex} for dynamically loaded classes under {@code loader}
     * (weakly keyed by {@code loader} so GC reclaims unloaded scripts automatically).
     */
    public static void register(ClassLoader loader, String scriptInternalName, DebugIndex index) {
        if (loader == null
                || scriptInternalName == null
                || scriptInternalName.isEmpty()
                || index == null
                || index.isEmpty()) {
            return;
        }
        Map<String, DebugIndex> perLoader;
        synchronized (LOADER_CACHE) {
            perLoader = LOADER_CACHE.computeIfAbsent(loader, k -> new ConcurrentHashMap<>());
        }
        perLoader.put(scriptInternalName, index);
    }

    /**
     * Loads (and caches) the {@link DebugIndex} for {@code className} from {@code loader}, falling
     * back to dynamically registered script loaders when {@code loader} does not own the class.
     */
    public static DebugIndex loadForClassName(String className, ClassLoader loader) {
        if (className == null || className.isEmpty()) {
            return EMPTY;
        }
        String scriptInternal = scriptInternalNameOf(className);
        if (scriptInternal == null) {
            return EMPTY;
        }
        DebugIndex found = EMPTY;
        if (loader == null) {
            found = loadFromClassLoader(className, null);
        } else {
            Map<String, DebugIndex> perLoader;
            synchronized (LOADER_CACHE) {
                perLoader = LOADER_CACHE.computeIfAbsent(loader, k -> new ConcurrentHashMap<>());
            }
            found =
                    perLoader.computeIfAbsent(
                            scriptInternal, k -> readResource(k + EXTENSION, loader));
        }
        if (!found.isEmpty()) {
            return found;
        }
        synchronized (LOADER_CACHE) {
            for (Map<String, DebugIndex> map : LOADER_CACHE.values()) {
                DebugIndex candidate = map.get(scriptInternal);
                if (candidate != null && !candidate.isEmpty()) {
                    return candidate;
                }
            }
        }
        return EMPTY;
    }

    private static DebugIndex loadFromClassLoader(String className, ClassLoader loader) {
        String scriptInternal = scriptInternalNameOf(className);
        if (scriptInternal == null) {
            return EMPTY;
        }
        return readResource(scriptInternal + EXTENSION, loader);
    }

    private static DebugIndex readResource(String resourcePath, ClassLoader loader) {
        InputStream in =
                loader != null
                        ? loader.getResourceAsStream(resourcePath)
                        : ClassLoader.getSystemResourceAsStream(resourcePath);
        if (in == null) {
            return EMPTY;
        }
        try (in) {
            return read(in);
        } catch (IOException e) {
            return EMPTY;
        }
    }

    /**
     * Derives the per-module debug sidecar internal resource stem from any Babble module holder,
     * class, record, enum, object, or interface class name (e.g. {@code babble.core.vec3.Vec3} or
     * {@code babble.core.vec3.Vec3Ba} -> {@code babble/core/vec3/module}; {@code
     * org.babblelang.generated.script_7.Box} -> {@code org/babblelang/generated/script_7/module}).
     * Returns {@code null} for non-Babble classes ({@code BIP065-D7}).
     */
    public static String scriptInternalNameOf(String className) {
        if (className == null || className.isEmpty()) {
            return null;
        }
        String internal = className.replace('.', '/');
        if ("babble/$Implicits".equals(internal)) {
            return null;
        }
        int marker = internal.indexOf("$ba");
        if (marker >= 0) {
            int end = marker + 3;
            if (end == internal.length() || internal.charAt(end) == '$') {
                return internal.substring(0, end);
            }
        }
        if (internal.startsWith("org/babblelang/generated/Script$")) {
            int start = "org/babblelang/generated/Script$".length();
            int nextDollar = internal.indexOf('$', start);
            return nextDollar >= 0 ? internal.substring(0, nextDollar) : internal;
        }
        if (internal.startsWith("org/babblelang/generated/script_")) {
            int slash = internal.lastIndexOf('/');
            int prefixSlash = "org/babblelang/generated".length();
            return slash > prefixSlash ? internal.substring(0, slash) + "/module" : internal;
        }
        if (internal.startsWith("babble/")) {
            int slash = internal.lastIndexOf('/');
            if (slash > "babble".length()) {
                return internal.substring(0, slash) + "/module";
            }
            int dollar = internal.indexOf('$', slash + 1);
            return dollar >= 0 ? internal.substring(0, dollar) : internal;
        }
        return null;
    }

    /** Mutable builder producing a deterministic sorted {@link DebugIndex}. */
    public static final class Builder {
        private final TreeMap<LineKey, SpanEntry> spans = new TreeMap<>();
        private final TreeMap<LineKey, InlineEntry> inlines = new TreeMap<>();

        public Builder recordSpan(
                String classInternalName, String methodName, int emittedLine, SourceSpan span) {
            if (classInternalName == null
                    || methodName == null
                    || emittedLine <= 0
                    || span == null
                    || !span.hasLocation()) {
                return this;
            }
            LineKey key = new LineKey(classInternalName, methodName, emittedLine);
            SpanEntry entry =
                    new SpanEntry(
                            span.sourceName(),
                            span.line(),
                            span.column(),
                            span.endLine() > 0 ? span.endLine() : span.line(),
                            span.endColumn(),
                            false);
            SpanEntry existing = spans.get(key);
            if (existing == null) {
                spans.put(key, entry);
            } else if (!existing.equals(entry)) {
                spans.put(key, existing.mergeCoarse(entry));
            }
            return this;
        }

        public Builder recordInline(
                String classInternalName,
                String methodName,
                int syntheticLine,
                List<BabbleFrame> frames,
                SourceSpan innermostSpan) {
            if (classInternalName == null
                    || methodName == null
                    || syntheticLine <= 0
                    || frames == null
                    || frames.isEmpty()) {
                return this;
            }
            SpanEntry spanEntry =
                    innermostSpan != null && innermostSpan.hasLocation()
                            ? new SpanEntry(
                                    innermostSpan.sourceName(),
                                    innermostSpan.line(),
                                    innermostSpan.column(),
                                    innermostSpan.endLine() > 0
                                            ? innermostSpan.endLine()
                                            : innermostSpan.line(),
                                    innermostSpan.endColumn(),
                                    false)
                            : null;
            inlines.put(
                    new LineKey(classInternalName, methodName, syntheticLine),
                    new InlineEntry(frames, spanEntry));
            return this;
        }

        public Builder mergeFrom(DebugIndex other) {
            if (other == null || other.isEmpty()) {
                return this;
            }
            for (Map.Entry<LineKey, SpanEntry> e : other.spans.entrySet()) {
                SpanEntry existing = spans.get(e.getKey());
                if (existing == null) {
                    spans.put(e.getKey(), e.getValue());
                } else if (!existing.equals(e.getValue())) {
                    spans.put(e.getKey(), existing.mergeCoarse(e.getValue()));
                }
            }
            inlines.putAll(other.inlines);
            return this;
        }

        public DebugIndex build() {
            if (spans.isEmpty() && inlines.isEmpty()) {
                return EMPTY;
            }
            return new DebugIndex(new LinkedHashMap<>(spans), new LinkedHashMap<>(inlines));
        }
    }

    public static Builder builder() {
        return new Builder();
    }

    private static String escape(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '\t' -> sb.append("\\t");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String unescape(String s) {
        if (s == null || s.indexOf('\\') < 0) {
            return s == null ? "" : s;
        }
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char next = s.charAt(++i);
                switch (next) {
                    case 't' -> sb.append('\t');
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case '\\' -> sb.append('\\');
                    case 'p' -> sb.append('|');
                    default -> sb.append(next);
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String escapeFrame(String s) {
        String base = escape(s);
        return base.indexOf('|') >= 0 ? base.replace("|", "\\p") : base;
    }

    private static List<String> splitFrameFields(String encoded) {
        List<String> out = new ArrayList<>(4);
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < encoded.length(); i++) {
            char c = encoded.charAt(i);
            if (c == '\\' && i + 1 < encoded.length()) {
                char next = encoded.charAt(++i);
                switch (next) {
                    case 't' -> cur.append('\t');
                    case 'n' -> cur.append('\n');
                    case 'r' -> cur.append('\r');
                    case '\\' -> cur.append('\\');
                    case 'p' -> cur.append('|');
                    default -> cur.append(next);
                }
            } else if (c == '|') {
                out.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        out.add(cur.toString());
        return out;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof DebugIndex that)) {
            return false;
        }
        return spans.equals(that.spans) && inlines.equals(that.inlines);
    }

    @Override
    public int hashCode() {
        return Objects.hash(spans, inlines);
    }
}
