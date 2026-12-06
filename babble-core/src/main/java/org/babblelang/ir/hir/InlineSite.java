package org.babblelang.ir.hir;

import java.util.ArrayList;
import java.util.List;
import org.babblelang.common.BabbleFrame;
import org.babblelang.common.SourceSpan;

/**
 * Immutable provenance chain attached to {@link ExprMeta} whenever {@code InlinePass} clones a
 * callee expression into a caller ({@code BIP062-D7}).
 *
 * <p>Supports nested inlining ({@code A -> B -> C}) via {@link #parent()}: the head describes the
 * innermost inlined callee ({@code C}) and its call site inside {@code B}, while {@code parent}
 * links out to {@code B}'s call site inside {@code A}.
 */
public record InlineSite(
        String calleeModule,
        String calleeSymbol,
        SourceSpan calleeSpan,
        SourceSpan callSiteSpan,
        InlineSite parent) {

    public InlineSite {
        calleeSpan = calleeSpan != null ? calleeSpan : SourceSpan.UNKNOWN;
        callSiteSpan = callSiteSpan != null ? callSiteSpan : SourceSpan.UNKNOWN;
    }

    /** Returns the call-site span in the outermost (non-inlined) caller frame. */
    public SourceSpan outermostCallSiteSpan() {
        InlineSite cur = this;
        while (cur.parent != null) {
            cur = cur.parent;
        }
        return cur.callSiteSpan;
    }

    /**
     * Expands this inline chain into {@code [calleeFrame (inlined), ..., callerFrame]} for {@link
     * org.babblelang.common.DebugIndex}.
     */
    public List<BabbleFrame> expandFrames(String rootCallerModule, String rootCallerSymbol) {
        List<BabbleFrame> out = new ArrayList<>();
        InlineSite cur = this;
        while (cur != null) {
            String mod =
                    cur.calleeModule != null && !cur.calleeModule.isEmpty()
                            ? cur.calleeModule
                            : (cur.calleeSpan.sourceName() != null
                                    ? cur.calleeSpan.sourceName()
                                    : rootCallerModule);
            String sym =
                    cur.calleeSymbol != null && !cur.calleeSymbol.isEmpty()
                            ? cur.calleeSymbol
                            : "<fn>";
            out.add(new BabbleFrame(mod, sym, cur.calleeSpan.line(), true));
            if (cur.parent == null) {
                String callerMod =
                        cur.callSiteSpan.sourceName() != null
                                ? cur.callSiteSpan.sourceName()
                                : rootCallerModule;
                out.add(
                        new BabbleFrame(
                                callerMod,
                                rootCallerSymbol != null ? rootCallerSymbol : "<module>",
                                cur.callSiteSpan.line(),
                                false));
            }
            cur = cur.parent;
        }
        return List.copyOf(out);
    }
}
