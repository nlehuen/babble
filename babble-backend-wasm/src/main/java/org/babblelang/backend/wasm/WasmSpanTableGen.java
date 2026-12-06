package org.babblelang.backend.wasm;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.common.BabbleFrame;
import org.babblelang.common.SourceSpan;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.InlineSite;

/**
 * Dense 1-based runtime throw-site table for WebAssembly 3.0 ({@code BIP062-D9}).
 *
 * <p>In Debug mode ({@code -dbg} or dev in-memory), each throwing expression receives a dense
 * {@code siteId: i32} recording exact sub-line {@link SourceSpan} coordinates and any {@code
 * [inlined]} frame chain. In Release mode, sites are deduplicated to minimal {@code (sourceName,
 * line)} entries. Serialized into the sibling {@code .mjs} glue so {@code .wasm} binaries stay
 * compact and {@code wasm-bare} remains zero-import.
 */
public final class WasmSpanTableGen {

    /** One recorded runtime throw-site entry (1-based {@code siteId}). */
    public record SiteEntry(
            int siteId,
            String sourceName,
            int line,
            int column,
            int endLine,
            int endColumn,
            List<BabbleFrame> inlinedFrames) {
        public SiteEntry {
            inlinedFrames = inlinedFrames != null ? List.copyOf(inlinedFrames) : List.of();
        }
    }

    private record SiteKey(
            String sourceName,
            int line,
            int column,
            int endLine,
            int endColumn,
            List<BabbleFrame> inlinedFrames) {}

    private final boolean debug;
    private final Map<SiteKey, Integer> keyToId = new LinkedHashMap<>();
    private final List<SiteEntry> entries = new ArrayList<>();

    public WasmSpanTableGen(boolean debug) {
        this.debug = debug;
    }

    public boolean isDebug() {
        return debug;
    }

    /**
     * Records a throwing site from {@code meta} inside {@code callerModule}/{@code callerSymbol}
     * and returns its 1-based {@code siteId} (or {@code 0} when no location is known).
     */
    public int recordSite(ExprMeta meta, String callerModule, String callerSymbol) {
        if (meta == null) {
            return 0;
        }
        SourceSpan span = meta.span();
        InlineSite inline = meta.inlineSite();
        if (!debug) {
            String file = callerModule != null ? callerModule : span.sourceName();
            int line =
                    inline != null
                                    && inline.calleeModule() != null
                                    && !inline.calleeModule().equals(callerModule)
                            ? inline.outermostCallSiteSpan().line()
                            : (span.hasLocation()
                                    ? span.line()
                                    : (inline != null ? inline.outermostCallSiteSpan().line() : 0));
            return recordLine(file, line);
        }
        String src =
                span.sourceName() != null && !span.sourceName().isEmpty()
                        ? span.sourceName()
                        : (inline != null && inline.calleeModule() != null
                                ? inline.calleeModule()
                                : callerModule);
        int line =
                span.hasLocation()
                        ? span.line()
                        : (inline != null ? inline.calleeSpan().line() : 0);
        if (line <= 0) {
            return 0;
        }
        int col = Math.max(0, span.column());
        int endLine = span.endLine() > 0 ? span.endLine() : line;
        int endCol = Math.max(0, span.endColumn());
        List<BabbleFrame> inlinedFrames =
                inline != null ? inline.expandFrames(callerModule, callerSymbol) : List.of();
        SiteKey key =
                new SiteKey(
                        src != null ? src : "<input>", line, col, endLine, endCol, inlinedFrames);
        return intern(key);
    }

    /** Records a line-only site (used when only a module name and line number are available). */
    public int recordLine(String sourceName, int line) {
        if (line <= 0) {
            return 0;
        }
        String src = sourceName != null && !sourceName.isEmpty() ? sourceName : "<input>";
        return intern(new SiteKey(src, line, 0, line, 0, List.of()));
    }

    private int intern(SiteKey key) {
        Integer existing = keyToId.get(key);
        if (existing != null) {
            return existing;
        }
        int id = entries.size() + 1;
        keyToId.put(key, id);
        entries.add(
                new SiteEntry(
                        id,
                        key.sourceName(),
                        key.line(),
                        key.column(),
                        key.endLine(),
                        key.endColumn(),
                        key.inlinedFrames()));
        return id;
    }

    public List<SiteEntry> entries() {
        return Collections.unmodifiableList(entries);
    }

    /**
     * Serializes the site table as a compact JSON array indexed by {@code siteId - 1}: {@code
     * [file, line, col, endLine, endCol, [[mod, sym, line, inlined], ...]]}.
     */
    public String toJson() {
        StringBuilder sb = new StringBuilder();
        sb.append('[');
        for (int i = 0; i < entries.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            SiteEntry e = entries.get(i);
            sb.append('[');
            WasmSourceMapBuilder.appendJsonString(sb, e.sourceName());
            sb.append(',').append(e.line());
            sb.append(',').append(e.column());
            sb.append(',').append(e.endLine());
            sb.append(',').append(e.endColumn());
            if (!e.inlinedFrames().isEmpty()) {
                sb.append(",[");
                for (int j = 0; j < e.inlinedFrames().size(); j++) {
                    if (j > 0) {
                        sb.append(',');
                    }
                    BabbleFrame f = e.inlinedFrames().get(j);
                    sb.append('[');
                    WasmSourceMapBuilder.appendJsonString(sb, f.moduleName());
                    sb.append(',');
                    WasmSourceMapBuilder.appendJsonString(sb, f.symbolName());
                    sb.append(',').append(f.line());
                    sb.append(',').append(f.inlined() ? '1' : '0');
                    sb.append(']');
                }
                sb.append(']');
            }
            sb.append(']');
        }
        sb.append(']');
        return sb.toString();
    }
}
