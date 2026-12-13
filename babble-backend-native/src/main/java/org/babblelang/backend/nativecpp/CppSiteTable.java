package org.babblelang.backend.nativecpp;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.common.BabbleFrame;
import org.babblelang.common.SourceSpan;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.InlineSite;

/**
 * Dense 1-based runtime throw- and call-site table for C++17 cold exception landing pads ({@code
 * bcall<SiteId>}) and {@code BIP062} stack-trace demangling ({@code BIP050-D4}, {@code BIP050-I1}).
 */
public final class CppSiteTable {
    private final boolean debug;
    private final Map<List<BabbleFrame>, Integer> framesToSiteId = new LinkedHashMap<>();
    private final List<List<BabbleFrame>> siteEntries = new ArrayList<>();

    public CppSiteTable(boolean debug) {
        this.debug = debug;
    }

    public boolean isDebug() {
        return debug;
    }

    /**
     * Records a throwing or calling site from {@code meta} inside {@code callerModule}/{@code
     * callerSymbol} and returns its 1-based {@code siteId} (or {@code 0} if unknown).
     */
    public int recordSite(ExprMeta meta, String callerModule, String callerSymbol) {
        String mod = callerModule != null && !callerModule.isEmpty() ? callerModule : "<input>";
        String sym = callerSymbol != null && !callerSymbol.isEmpty() ? callerSymbol : "<module>";
        if (meta == null) {
            return intern(List.of(new BabbleFrame(mod, sym, 0, false)));
        }
        SourceSpan span = meta.span();
        InlineSite inline = meta.inlineSite();
        if (debug && inline != null) {
            List<BabbleFrame> expanded = inline.expandFrames(mod, sym);
            if (!expanded.isEmpty()) {
                return intern(expanded);
            }
        }
        int line;
        if (inline != null && inline.calleeModule() != null && !inline.calleeModule().equals(mod)) {
            line = inline.outermostCallSiteSpan().line();
        } else if (span.hasLocation()) {
            line = span.line();
        } else if (inline != null) {
            line = inline.outermostCallSiteSpan().line();
        } else {
            line = 0;
        }
        String effectiveMod =
                (!debug
                                || span.sourceName() == null
                                || span.sourceName().isEmpty()
                                || inline != null)
                        ? mod
                        : span.sourceName();
        return intern(List.of(new BabbleFrame(effectiveMod, sym, line, false)));
    }

    public int recordDirect(String moduleName, String symbolName, int line) {
        String mod = moduleName != null && !moduleName.isEmpty() ? moduleName : "<input>";
        String sym = symbolName != null && !symbolName.isEmpty() ? symbolName : "<module>";
        return intern(List.of(new BabbleFrame(mod, sym, Math.max(0, line), false)));
    }

    private int intern(List<BabbleFrame> frames) {
        List<BabbleFrame> copy = List.copyOf(frames);
        Integer existing = framesToSiteId.get(copy);
        if (existing != null) {
            return existing;
        }
        int id = siteEntries.size() + 1;
        framesToSiteId.put(copy, id);
        siteEntries.add(copy);
        return id;
    }

    public int siteCount() {
        return siteEntries.size() + 1; // index 0 reserved for "no site"
    }

    /**
     * Emits static {@code .rodata} C++17 tables {@code g_babble_frames} and {@code g_babble_sites}.
     */
    public void emitCppTables(StringBuilder sb) {
        List<BabbleFrame> flatFrames = new ArrayList<>();
        List<int[]> spans = new ArrayList<>();
        spans.add(new int[] {0, 0}); // site 0
        for (List<BabbleFrame> entry : siteEntries) {
            int first = flatFrames.size();
            flatFrames.addAll(entry);
            spans.add(new int[] {first, entry.size()});
        }

        sb.append("static const babble::BabbleSiteFrame g_babble_frames[] = {\n");
        if (flatFrames.isEmpty()) {
            sb.append("    {\"<input>\", \"<module>\", 0, false}\n");
        } else {
            for (int i = 0; i < flatFrames.size(); i++) {
                BabbleFrame fr = flatFrames.get(i);
                sb.append("    {")
                        .append(CppNameMangler.formatCStringLiteral(fr.moduleName()))
                        .append(", ")
                        .append(CppNameMangler.formatCStringLiteral(fr.symbolName()))
                        .append(", ")
                        .append(fr.line())
                        .append(", ")
                        .append(fr.inlined() ? "true" : "false")
                        .append("}")
                        .append(i + 1 < flatFrames.size() ? ",\n" : "\n");
            }
        }
        sb.append("};\n\n");

        sb.append("static const babble::BabbleSiteSpan g_babble_sites[] = {\n");
        for (int i = 0; i < spans.size(); i++) {
            int[] sp = spans.get(i);
            sb.append("    {")
                    .append(sp[0])
                    .append("u, ")
                    .append(sp[1])
                    .append("u}")
                    .append(i + 1 < spans.size() ? ",\n" : "\n");
        }
        sb.append("};\n");
        sb.append("static constexpr uint32_t kBabbleSiteCount = ")
                .append(spans.size())
                .append("u;\n\n");
    }
}
