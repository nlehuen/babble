package org.babblelang.backend.jvm;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.babblelang.common.BabbleFrame;
import org.babblelang.common.DebugIndex;
import org.babblelang.common.SourceSpan;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.InlineSite;
import org.babblelang.opt.HirRewriter;
import org.babblelang.runtime.jvm.BabbleStackTrace;

/**
 * Coordinates JVM debug-profile metadata emission ({@code BIP062-D3}, {@code BIP062-D4}, {@code
 * BIP062-D7}):
 *
 * <ul>
 *   <li>In Release builds ({@code !debug}): maps cross-module inlined expressions to the caller's
 *       {@code outermostCallSiteSpan().line()} in {@code LineNumberTable} and omits SMAP and {@link
 *       DebugIndex} entries.
 *   <li>In Debug builds ({@code debug}, default in-memory and opt-in {@code -dbg} for AOT):
 *       pre-allocates deterministic synthetic SMAP lines ({@code > maxSourceLine}) for inlined
 *       sites, generates JSR-45 {@code SourceDebugExtension} ({@code Babble} stratum) strings for
 *       {@code ClassVisitor.visitSource}, and populates {@link DebugIndex} with both sub-line
 *       throwing-site spans and inline-frame chains.
 * </ul>
 */
final class JvmDebugEmitter {
    private static final int MAX_SMAP_BYTES = 60_000;

    private record SmapKey(String calleeModule, int calleeLine, int callSiteLine) {}

    private final boolean debug;
    private final String moduleSourceName;
    private final String sourceFile;
    private final DebugIndex.Builder debugIndex = DebugIndex.builder();

    private int maxSourceLine = 1;
    private int nextSyntheticLine = 1;
    private final Map<SmapKey, Integer> syntheticLines = new LinkedHashMap<>();
    private final Map<String, Integer> smapFileIds = new LinkedHashMap<>();
    private String cachedSmap;

    private String currentClassInternalName;
    private String currentMethodName;
    private String currentBabbleSymbol;

    JvmDebugEmitter(HirModule module, String sourceFile, boolean debug) {
        this.debug = debug;
        this.moduleSourceName = module.sourceName();
        this.sourceFile = sourceFile;
        if (debug) {
            preallocateInlines(module);
        }
    }

    boolean isDebug() {
        return debug;
    }

    /** Returns the JSR-45 SMAP string for {@code visitSource}, or {@code null} if not needed. */
    String smap() {
        return debug ? cachedSmap : null;
    }

    void beginMethod(String classInternalName, String methodName) {
        this.currentClassInternalName = classInternalName;
        this.currentMethodName = methodName;
        this.currentBabbleSymbol =
                classInternalName != null && methodName != null
                        ? BabbleStackTrace.demangleSymbol(
                                classInternalName.replace('/', '.'),
                                methodName,
                                moduleSourceName,
                                0)
                        : "<module>";
    }

    void endMethod() {
        this.currentClassInternalName = null;
        this.currentMethodName = null;
        this.currentBabbleSymbol = null;
    }

    /**
     * Emits the JVM {@code LineNumberTable} entry for {@code expr} and records cold {@link
     * DebugIndex} metadata when {@code debug} is enabled.
     *
     * @return the active override line number for nested sub-emitters ({@code > 0} when {@code
     *     expr} is inlined and its raw line must be remapped), or {@code 0} for normal expressions
     */
    int emitExprLocation(HirExpr expr, MethodEmitContext ctx) {
        if (expr == null) {
            return 0;
        }
        ExprMeta meta = expr.meta();
        SourceSpan span = meta.span();
        InlineSite inline = meta.inlineSite();

        if (inline == null) {
            int line = span.line();
            if (line > 0) {
                ctx.emitRawLine(line);
                if (debug && isPotentiallyThrowing(expr)) {
                    SourceSpan attributed =
                            span.sourceName() != null
                                    ? span
                                    : span.withSourceName(moduleSourceName);
                    debugIndex.recordSpan(
                            currentClassInternalName, currentMethodName, line, attributed);
                }
            }
            return 0;
        }

        if (!debug) {
            // Release mode: never emit another module's line number into this class's LNT.
            String calleeMod = inline.calleeModule();
            int releaseLine =
                    (calleeMod != null && !calleeMod.equals(moduleSourceName))
                            ? inline.outermostCallSiteSpan().line()
                            : (span.hasLocation()
                                    ? span.line()
                                    : inline.outermostCallSiteSpan().line());
            if (releaseLine > 0) {
                ctx.emitRawLine(releaseLine);
                return releaseLine;
            }
            return 0;
        }

        // Debug mode: emit synthetic SMAP line and record full [callee (inlined), ..., caller].
        SmapKey key = smapKeyFor(inline, span);
        Integer synthLine = syntheticLines.get(key);
        if (synthLine == null) {
            int fallback = span.hasLocation() ? span.line() : inline.outermostCallSiteSpan().line();
            if (fallback > 0) {
                ctx.emitRawLine(fallback);
            }
            return 0;
        }
        ctx.emitRawLine(synthLine);
        List<BabbleFrame> frames = inline.expandFrames(moduleSourceName, currentBabbleSymbol);
        SourceSpan innermost =
                span.sourceName() != null
                        ? span
                        : span.withSourceName(
                                inline.calleeModule() != null
                                        ? inline.calleeModule()
                                        : moduleSourceName);
        debugIndex.recordInline(
                currentClassInternalName, currentMethodName, synthLine, frames, innermost);
        return synthLine;
    }

    DebugIndex buildDebugIndex() {
        return debug ? debugIndex.build() : DebugIndex.EMPTY;
    }

    private void preallocateInlines(HirModule module) {
        for (HirFunction fn : module.functions().values()) {
            maxSourceLine = Math.max(maxSourceLine, fn.line());
        }
        HirRewriter.rewriteModuleBodies(
                module,
                stmts -> {
                    for (HirExpr e : stmts) {
                        scanExprMaxLine(e);
                    }
                    return stmts;
                });
        nextSyntheticLine = maxSourceLine + 1;

        // Collect all InlineSite entries deterministically.
        HirRewriter.rewriteModuleBodies(
                module,
                stmts -> {
                    for (HirExpr e : stmts) {
                        collectInlinesFromExpr(e);
                    }
                    return stmts;
                });

        if (!syntheticLines.isEmpty()) {
            cachedSmap = buildSmapString();
        }
    }

    private HirExpr scanExprMaxLine(HirExpr expr) {
        if (expr == null) {
            return null;
        }
        ExprMeta meta = expr.meta();
        if (meta.inlineSite() == null && meta.span().hasLocation()) {
            maxSourceLine =
                    Math.max(maxSourceLine, Math.max(meta.span().line(), meta.span().endLine()));
        } else if (meta.inlineSite() != null) {
            SourceSpan outer = meta.inlineSite().outermostCallSiteSpan();
            if (outer.hasLocation()) {
                maxSourceLine = Math.max(maxSourceLine, Math.max(outer.line(), outer.endLine()));
            }
        }
        HirRewriter.rewriteChildren(expr, this::scanExprMaxLine);
        return expr;
    }

    private HirExpr collectInlinesFromExpr(HirExpr expr) {
        if (expr == null) {
            return null;
        }
        ExprMeta meta = expr.meta();
        if (meta.inlineSite() != null) {
            SmapKey key = smapKeyFor(meta.inlineSite(), meta.span());
            if (!syntheticLines.containsKey(key)) {
                int synth = nextSyntheticLine++;
                syntheticLines.put(key, synth);
                if (key.calleeModule() != null) {
                    smapFileIds.computeIfAbsent(key.calleeModule(), k -> smapFileIds.size() + 2);
                }
            }
        }
        HirRewriter.rewriteChildren(expr, this::collectInlinesFromExpr);
        return expr;
    }

    private SmapKey smapKeyFor(InlineSite inline, SourceSpan span) {
        String mod =
                inline.calleeModule() != null
                        ? inline.calleeModule()
                        : (span.sourceName() != null ? span.sourceName() : moduleSourceName);
        int calleeLine = span.hasLocation() ? span.line() : Math.max(1, inline.calleeSpan().line());
        int callSiteLine = Math.max(0, inline.outermostCallSiteSpan().line());
        return new SmapKey(mod != null ? mod : sourceFile, calleeLine, callSiteLine);
    }

    private String buildSmapString() {
        String primaryPath = moduleSourceName != null ? moduleSourceName : sourceFile;
        StringBuilder sb = new StringBuilder();
        sb.append("SMAP\n");
        sb.append(sourceFile).append('\n');
        sb.append("Babble\n");
        sb.append("*S Babble\n");
        sb.append("*F\n");
        sb.append("+ 1 ").append(basename(primaryPath)).append('\n');
        sb.append(primaryPath).append('\n');
        for (Map.Entry<String, Integer> f : smapFileIds.entrySet()) {
            if (!Objects.equals(f.getKey(), primaryPath)) {
                sb.append("+ ")
                        .append(f.getValue())
                        .append(' ')
                        .append(basename(f.getKey()))
                        .append('\n');
                sb.append(f.getKey()).append('\n');
            }
        }
        sb.append("*L\n");
        sb.append("1#1,").append(maxSourceLine).append(":1\n");
        for (Map.Entry<SmapKey, Integer> e : syntheticLines.entrySet()) {
            SmapKey k = e.getKey();
            int fileId =
                    Objects.equals(k.calleeModule(), primaryPath)
                            ? 1
                            : smapFileIds.getOrDefault(k.calleeModule(), 1);
            String lineEntry = k.calleeLine() + "#" + fileId + ":" + e.getValue() + "\n";
            if (sb.length() + lineEntry.length() + 4 > MAX_SMAP_BYTES) {
                break;
            }
            sb.append(lineEntry);
        }
        sb.append("*E\n");
        return sb.toString();
    }

    private static String basename(String path) {
        if (path == null) {
            return "<input>";
        }
        int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        return slash >= 0 ? path.substring(slash + 1) : path;
    }

    private static boolean isPotentiallyThrowing(HirExpr expr) {
        return !(expr instanceof HirExpr.Const)
                && !(expr instanceof HirExpr.VarRead)
                && !(expr instanceof HirExpr.ThisRef)
                && !(expr instanceof HirExpr.RecurseRef)
                && !(expr instanceof HirExpr.FunctionRef)
                && !(expr instanceof HirExpr.Block);
    }
}
