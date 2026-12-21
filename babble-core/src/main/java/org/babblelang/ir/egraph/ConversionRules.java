package org.babblelang.ir.egraph;

import java.util.List;
import org.babblelang.analysis.model.PrimitiveKind;

/**
 * Shared declarative conversion, boxing/unboxing, narrowing, non-null, and lossless widening rules
 * ({@code BIP057-D1}, {@code BIP057-D3}).
 *
 * <p>Retires the hand-written {@code boxedOrigins}/{@code unboxedOrigins} side maps in {@code
 * AeGraphState} and {@code trySimplifyConvert}/{@code trySimplifyAs}/{@code handleNarrow} in {@code
 * AeGraphExtractor}.
 */
public final class ConversionRules {
    private ConversionRules() {}

    private static final List<EGraphView.RewriteRule> RULES =
            List.of(
                    ConversionRules::convertRules,
                    ConversionRules::widenRules,
                    ConversionRules::asCastRules,
                    ConversionRules::narrowRules,
                    ConversionRules::nonNullRules);

    public static List<EGraphView.RewriteRule> rules() {
        return RULES;
    }

    /** Returns the canonical exact primitive {@code As}/{@code Narrow} type descriptor. */
    public static String exactPrimitiveDescriptor(PrimitiveKind kind) {
        return switch (kind) {
            case BYTE -> "byte|byte|";
            case SHORT -> "short|short|";
            case INT -> "int|int|";
            case LONG -> "long|long|";
            case FLOAT16 -> "float16|float16|";
            case BFLOAT16 -> "bfloat16|bfloat16|";
            case FLOAT -> "float|float|";
            case DOUBLE -> "double|double|";
            case BOOL -> "bool|bool|";
            case CHAR -> "char|char|";
            case NONE -> "";
        };
    }

    /** True when {@code desc} matches an exact primitive narrow target for {@code expected}. */
    public static boolean matchesExactPrimitiveNarrow(PrimitiveKind expected, String desc) {
        if (desc == null) {
            return false;
        }
        if (exactPrimitiveDescriptor(expected).equals(desc)) {
            return true;
        }
        return switch (expected) {
            case BYTE -> "byte".equals(desc);
            case SHORT -> "short".equals(desc);
            case INT -> "int".equals(desc);
            case LONG -> "long".equals(desc);
            case FLOAT16 -> "float16".equals(desc);
            case BFLOAT16 -> "bfloat16".equals(desc);
            case FLOAT -> "float".equals(desc);
            case DOUBLE -> "double".equals(desc);
            case BOOL -> "bool".equals(desc);
            case CHAR -> "char".equals(desc);
            case NONE -> false;
        };
    }

    /** Encodes a {@code Narrow} node's symbol as {@code "<kind>|<guardId>|<targetDesc>"}. */
    public static String narrowKey(String narrowKind, int guardId, String targetDesc) {
        return narrowKind + "|" + guardId + "|" + (targetDesc != null ? targetDesc : "");
    }

    private static int findBoxedPrimitiveSource(
            EGraphView g, int boxedClassId, PrimitiveKind expectedPrim) {
        for (ENode inner : g.nodesIn(boxedClassId)) {
            if (inner.op() == ENode.Op.CONVERT
                    && inner.kind() == PrimitiveKind.NONE
                    && inner.arity() == 1
                    && RuleSupport.hasKind(g, inner.child(0), expectedPrim)) {
                return inner.child(0);
            }
        }
        return -1;
    }

    private static void convertRules(EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (n.op() != ENode.Op.CONVERT || n.arity() != 1) {
            return;
        }
        int x = n.child(0);
        PrimitiveKind to = n.kind();
        if (to.isPrimitive()) {
            // Identity primitive conversion: convert[T](x:T) -> x
            if (RuleSupport.hasKind(g, x, to)) {
                out.union(id, x);
                return;
            }
            // unbox[T](box(a:T)) -> a
            int unboxedSrc = findBoxedPrimitiveSource(g, x, to);
            if (unboxedSrc >= 0) {
                out.union(id, unboxedSrc);
                return;
            }
            // Lossless primitive widening chain: convert[T2](convert[T1](a:T0)) -> convert[T2](a)
            int r2 = to.numericRank();
            if (r2 >= 0) {
                for (ENode inner : g.nodesIn(x)) {
                    if (inner.op() == ENode.Op.CONVERT
                            && inner.kind().isPrimitive()
                            && inner.arity() == 1) {
                        int r1 = inner.kind().numericRank();
                        PrimitiveKind srcKind = inferPrimitiveKind(g, inner.child(0));
                        int r0 = srcKind != null ? srcKind.numericRank() : -1;
                        boolean losslessHalfChain =
                                srcKind != null
                                        && srcKind.isHalfFloat()
                                        && inner.kind() == PrimitiveKind.FLOAT
                                        && to == PrimitiveKind.DOUBLE;
                        if (losslessHalfChain
                                || (r0 >= 0
                                        && r1 >= r0
                                        && r2 >= r1
                                        && ((r1 <= 3 && r2 <= 3) || (r1 <= 2 && r2 == 5)))) {
                            if (srcKind == to) {
                                out.union(id, inner.child(0));
                            } else {
                                out.addAndUnion(id, ENode.convert(to, inner.child(0)));
                            }
                            return;
                        }
                    }
                }
            }
            return;
        }
        // Boxing an already-unboxed safe Narrow/NonNull local:
        // box(unbox(narrow(v))) -> narrow(v):obj; box(unbox(v!)) -> v (only when inner is
        // droppable, i.e. already evaluated on a dominating statement).
        if (to == PrimitiveKind.NONE && g.isDroppable(x)) {
            for (ENode inner : g.nodesIn(x)) {
                if (inner.op() == ENode.Op.NARROW
                        && inner.kind().isPrimitive()
                        && inner.arity() == 1
                        && RuleSupport.hasKind(g, inner.child(0), PrimitiveKind.NONE)) {
                    out.addAndUnion(
                            id, ENode.narrow(inner.symbol(), PrimitiveKind.NONE, inner.child(0)));
                    return;
                }
                if (inner.op() == ENode.Op.NON_NULL
                        && inner.kind().isPrimitive()
                        && inner.arity() == 1
                        && RuleSupport.hasKind(g, inner.child(0), PrimitiveKind.NONE)) {
                    out.union(id, inner.child(0));
                    return;
                }
            }
        }
    }

    private static void widenRules(EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (n.op() != ENode.Op.WIDEN || n.arity() != 1) {
            return;
        }
        int x = n.child(0);
        int r2 = n.intTag();
        if (n.kind().isPrimitive() && RuleSupport.hasKind(g, x, n.kind())) {
            out.union(id, x);
            return;
        }
        for (ENode inner : g.nodesIn(x)) {
            if (inner.op() == ENode.Op.WIDEN && inner.arity() == 1) {
                int r1 = inner.intTag();
                if (r1 == r2 || (r1 <= 3 && r2 <= 3 && r1 < r2) || (r1 <= 2 && r2 == 5)) {
                    int mergedRank = Math.max(r1, r2);
                    PrimitiveKind mergedKind = PrimitiveKind.ofNumericRank(mergedRank);
                    if (mergedKind != PrimitiveKind.NONE) {
                        out.addAndUnion(id, ENode.widen(mergedRank, mergedKind, inner.child(0)));
                        return;
                    }
                }
            }
        }
    }

    private static void asCastRules(EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (n.op() != ENode.Op.AS || n.arity() != 1 || !n.kind().isPrimitive()) {
            return;
        }
        if (!exactPrimitiveDescriptor(n.kind()).equals(n.symbol())) {
            return;
        }
        int src = findBoxedPrimitiveSource(g, n.child(0), n.kind());
        if (src >= 0) {
            out.union(id, src);
        }
    }

    private static void narrowRules(EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (n.op() != ENode.Op.NARROW || n.arity() != 1 || !n.kind().isPrimitive()) {
            return;
        }
        String key = n.symbol();
        if (key == null) {
            return;
        }
        int sep1 = key.indexOf('|');
        int sep2 = sep1 >= 0 ? key.indexOf('|', sep1 + 1) : -1;
        if (sep1 < 0 || sep2 < 0) {
            return;
        }
        String narrowKind = key.substring(0, sep1);
        String targetDesc = key.substring(sep2 + 1);
        boolean kindOk =
                "NON_NULL".equals(narrowKind) || matchesExactPrimitiveNarrow(n.kind(), targetDesc);
        if (!kindOk) {
            return;
        }
        int src = findBoxedPrimitiveSource(g, n.child(0), n.kind());
        if (src >= 0) {
            out.union(id, src);
        }
    }

    private static void nonNullRules(EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (n.op() != ENode.Op.NON_NULL || n.arity() != 1) {
            return;
        }
        int x = n.child(0);
        if (n.kind() == PrimitiveKind.NONE) {
            if (g.isNonNull(x) && RuleSupport.hasKind(g, x, PrimitiveKind.NONE)) {
                out.union(id, x);
            }
            return;
        }
        if (n.kind().isPrimitive()) {
            int src = findBoxedPrimitiveSource(g, x, n.kind());
            if (src >= 0) {
                out.union(id, src);
            }
        }
    }

    private static PrimitiveKind inferPrimitiveKind(EGraphView g, int classId) {
        for (ENode node : g.nodesIn(classId)) {
            if (node.kind().isPrimitive()) {
                return node.kind();
            }
        }
        return null;
    }
}
