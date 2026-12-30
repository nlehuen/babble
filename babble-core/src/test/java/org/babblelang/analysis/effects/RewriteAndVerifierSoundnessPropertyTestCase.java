package org.babblelang.analysis.effects;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.babblelang.analysis.effects.AlgebraicVerifier.Binary;
import org.babblelang.analysis.effects.AlgebraicVerifier.Call;
import org.babblelang.analysis.effects.AlgebraicVerifier.Const;
import org.babblelang.analysis.effects.AlgebraicVerifier.Ctor;
import org.babblelang.analysis.effects.AlgebraicVerifier.FieldTransition;
import org.babblelang.analysis.effects.AlgebraicVerifier.Ite;
import org.babblelang.analysis.effects.AlgebraicVerifier.Param;
import org.babblelang.analysis.effects.AlgebraicVerifier.Term;
import org.babblelang.analysis.effects.AlgebraicVerifier.Throw;
import org.babblelang.analysis.effects.AlgebraicVerifier.Unary;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;
import org.babblelang.effects.Effect;
import org.babblelang.ir.egraph.AeGraph;
import org.babblelang.ir.egraph.AlgebraicRules;
import org.babblelang.ir.egraph.EGraph;
import org.babblelang.ir.egraph.EGraphView;
import org.babblelang.ir.egraph.ENode;
import org.babblelang.ir.egraph.ENodeConstFolder;
import org.junit.jupiter.api.Test;

/**
 * Soundness property-bridge tests directly exercising {@link EGraph}, {@link AeGraph}, {@link
 * ENodeConstFolder}, and {@link AlgebraicVerifier} against Java/IEEE-754 concrete semantics ({@code
 * BIP046-I2}, {@code BIP027}, {@code BIP057}, {@code BIP061-I5}).
 */
public class RewriteAndVerifierSoundnessPropertyTestCase {

    private static final int[] INT_VALS = {
        Integer.MIN_VALUE, Integer.MIN_VALUE + 1, -7, -2, -1, 0, 1, 2, 7, Integer.MAX_VALUE
    };

    private static final long[] LONG_VALS = {
        Long.MIN_VALUE, Long.MIN_VALUE + 1L, -7L, -2L, -1L, 0L, 1L, 2L, 7L, Long.MAX_VALUE
    };

    private static final float[] FLOAT_VALS = {
        Float.NEGATIVE_INFINITY,
        -Float.MAX_VALUE,
        -10.5f,
        -1.0f,
        -0.0f,
        +0.0f,
        Float.MIN_VALUE,
        1.0f,
        10.5f,
        Float.MAX_VALUE,
        Float.POSITIVE_INFINITY,
        Float.NaN
    };

    private static final double[] DOUBLE_VALS = {
        Double.NEGATIVE_INFINITY,
        -Double.MAX_VALUE,
        -10.5,
        -1.0,
        -0.0,
        +0.0,
        Double.MIN_VALUE,
        1.0,
        10.5,
        Double.MAX_VALUE,
        Double.POSITIVE_INFINITY,
        Double.NaN
    };

    private static final Object CYCLIC = new Object();

    private static final class EvalDivByZeroException extends RuntimeException {
        EvalDivByZeroException() {
            super("/ by zero");
        }
    }

    private static Object canonicalValue(Object v) {
        if (v instanceof Float f && Float.isNaN(f)) {
            return Float.valueOf(Float.NaN);
        }
        if (v instanceof Double d && Double.isNaN(d)) {
            return Double.valueOf(Double.NaN);
        }
        return v;
    }

    private static void assertSameObservable(Object expected, Object actual, String ctx) {
        if (expected instanceof Float ef && actual instanceof Float af) {
            if (Float.isNaN(ef) && Float.isNaN(af)) {
                return;
            }
            assertEquals(
                    Float.floatToRawIntBits(ef),
                    Float.floatToRawIntBits(af),
                    () -> ctx + " float bits differ: " + ef + " vs " + af);
            return;
        }
        if (expected instanceof Double ed && actual instanceof Double ad) {
            if (Double.isNaN(ed) && Double.isNaN(ad)) {
                return;
            }
            assertEquals(
                    Double.doubleToRawLongBits(ed),
                    Double.doubleToRawLongBits(ad),
                    () -> ctx + " double bits differ: " + ed + " vs " + ad);
            return;
        }
        assertEquals(canonicalValue(expected), canonicalValue(actual), ctx);
    }

    private static Object evalENode(
            EGraphView g,
            int classId,
            Map<String, Object> env,
            boolean skipThrowsOnEClassCheck,
            Map<Integer, Boolean> visiting) {
        int root = g.find(classId);
        List<ENode> nodes = new ArrayList<>(g.nodesIn(root));
        assertFalse(nodes.isEmpty(), "Empty e-class " + root);
        Object baseline = null;
        ENode baselineNode = null;
        for (ENode node : nodes) {
            if (node.op() == ENode.Op.CONST || node.op() == ENode.Op.OPAQUE) {
                baseline = evalSingleNode(g, root, node, env, visiting);
                baselineNode = node;
                break;
            }
        }
        if (baselineNode == null) {
            for (ENode node : nodes) {
                Object v = evalSingleNode(g, root, node, env, visiting);
                if (v != CYCLIC) {
                    baseline = v;
                    baselineNode = node;
                    break;
                }
            }
        }
        assertNotNull(baselineNode, "No acyclic representative in e-class " + root);
        for (ENode sibling : nodes) {
            if (sibling == baselineNode || isCyclicThrough(g, root, sibling, visiting)) {
                continue;
            }
            try {
                Object alt = evalSingleNode(g, root, sibling, env, visiting);
                if (alt != CYCLIC) {
                    assertSameObservable(
                            baseline,
                            alt,
                            "E-class mismatch on " + baselineNode + " vs " + sibling);
                }
            } catch (EvalDivByZeroException divEx) {
                if (!skipThrowsOnEClassCheck) {
                    throw divEx;
                }
            }
        }
        return baseline;
    }

    private static boolean isCyclicThrough(
            EGraphView g, int rootClass, ENode node, Map<Integer, Boolean> visiting) {
        for (int i = 0; i < node.arity(); i++) {
            int kid = g.find(node.child(i));
            if (kid == rootClass || Boolean.TRUE.equals(visiting.get(kid))) {
                return true;
            }
        }
        return false;
    }

    private static Object evalSingleNode(
            EGraphView g,
            int rootClass,
            ENode n,
            Map<String, Object> env,
            Map<Integer, Boolean> visiting) {
        if (Boolean.TRUE.equals(visiting.get(rootClass))) {
            return CYCLIC;
        }
        visiting.put(rootClass, Boolean.TRUE);
        try {
            return switch (n.op()) {
                case CONST -> n.literal();
                case OPAQUE -> {
                    Object v = env.get(n.symbol());
                    assertNotNull(v, () -> "Unbound opaque " + n.symbol());
                    yield v;
                }
                case NEG -> {
                    Object v = evalChild(g, n.child(0), env, visiting);
                    if (v == CYCLIC) yield CYCLIC;
                    yield switch (n.kind()) {
                        case INT -> -((Number) v).intValue();
                        case LONG -> -((Number) v).longValue();
                        case FLOAT -> -((Number) v).floatValue();
                        case DOUBLE -> -((Number) v).doubleValue();
                        default -> throw new IllegalStateException("NEG " + n.kind());
                    };
                }
                case NOT -> {
                    Object v = evalChild(g, n.child(0), env, visiting);
                    yield v == CYCLIC ? CYCLIC : !((Boolean) v);
                }
                case BIT_NOT -> {
                    Object v = evalChild(g, n.child(0), env, visiting);
                    if (v == CYCLIC) yield CYCLIC;
                    yield n.kind() == PrimitiveKind.LONG
                            ? ~((Number) v).longValue()
                            : ~((Number) v).intValue();
                }
                case CONVERT, WIDEN -> {
                    Object v = evalChild(g, n.child(0), env, visiting);
                    yield v == CYCLIC ? CYCLIC : convertVal(v, n.kind());
                }
                case ADD,
                        SUB,
                        MUL,
                        DIV,
                        FLOOR_DIV,
                        MOD,
                        BIT_AND,
                        BIT_OR,
                        BIT_XOR,
                        SHL,
                        SHR,
                        USHR,
                        AND,
                        OR,
                        EQ,
                        NEQ,
                        LT,
                        LTE,
                        GT,
                        GTE,
                        STR_ADD -> {
                    Object lv = evalChild(g, n.child(0), env, visiting);
                    Object rv = evalChild(g, n.child(1), env, visiting);
                    yield (lv == CYCLIC || rv == CYCLIC)
                            ? CYCLIC
                            : evalBinaryOp(n.op(), n.kind(), lv, rv);
                }
                case ITE -> {
                    Object cv = evalChild(g, n.child(0), env, visiting);
                    if (cv == CYCLIC) yield CYCLIC;
                    yield ((Boolean) cv)
                            ? evalChild(g, n.child(1), env, visiting)
                            : evalChild(g, n.child(2), env, visiting);
                }
                case CALL -> {
                    if (AlgebraicRules.SYM_ABS.equals(n.symbol())) {
                        Object v = evalChild(g, n.child(0), env, visiting);
                        if (v == CYCLIC) yield CYCLIC;
                        yield n.kind() == PrimitiveKind.LONG
                                ? Math.abs(((Number) v).longValue())
                                : Math.abs(((Number) v).intValue());
                    }
                    if (AlgebraicRules.SYM_MIN.equals(n.symbol())
                            || AlgebraicRules.SYM_MAX.equals(n.symbol())) {
                        Object a = evalChild(g, n.child(0), env, visiting);
                        Object b = evalChild(g, n.child(1), env, visiting);
                        if (a == CYCLIC || b == CYCLIC) yield CYCLIC;
                        boolean isMin = AlgebraicRules.SYM_MIN.equals(n.symbol());
                        if (n.kind() == PrimitiveKind.LONG) {
                            long la = ((Number) a).longValue();
                            long lb = ((Number) b).longValue();
                            yield isMin ? Math.min(la, lb) : Math.max(la, lb);
                        }
                        int ia = ((Number) a).intValue();
                        int ib = ((Number) b).intValue();
                        yield isMin ? Math.min(ia, ib) : Math.max(ia, ib);
                    }
                    Object a = evalChild(g, n.child(0), env, visiting);
                    Object b = evalChild(g, n.child(1), env, visiting);
                    yield (a == CYCLIC || b == CYCLIC) ? CYCLIC : List.of(n.symbol(), a, b);
                }
                default -> throw new UnsupportedOperationException("Unsupported op " + n.op());
            };
        } finally {
            visiting.remove(rootClass);
        }
    }

    private static Object evalChild(
            EGraphView g, int childId, Map<String, Object> env, Map<Integer, Boolean> visiting) {
        int root = g.find(childId);
        if (Boolean.TRUE.equals(visiting.get(root))) {
            return CYCLIC;
        }
        ENode c = g.constantOf(root);
        if (c != null) {
            return c.literal();
        }
        for (ENode candidate : g.nodesIn(root)) {
            if (candidate.op() == ENode.Op.OPAQUE) {
                return evalSingleNode(g, root, candidate, env, visiting);
            }
        }
        for (ENode candidate : g.nodesIn(root)) {
            if (!isCyclicThrough(g, root, candidate, visiting)) {
                try {
                    Object res = evalSingleNode(g, root, candidate, env, visiting);
                    if (res != CYCLIC) {
                        return res;
                    }
                } catch (EvalDivByZeroException ignored) {
                    // Continue searching for non-throwing equivalent representation if present.
                }
            }
        }
        return CYCLIC;
    }

    private static Object convertVal(Object v, PrimitiveKind dst) {
        if (v instanceof Character ch) {
            int cp = ch.charValue();
            return switch (dst) {
                case CHAR -> ch;
                case INT -> cp;
                case LONG -> (long) cp;
                case FLOAT -> (float) cp;
                case DOUBLE -> (double) cp;
                default -> throw new IllegalStateException();
            };
        }
        if (v instanceof Boolean b && dst == PrimitiveKind.BOOL) {
            return b;
        }
        Number n = (Number) v;
        return switch (dst) {
            case BYTE -> n.byteValue();
            case SHORT -> n.shortValue();
            case CHAR -> (char) n.intValue();
            case INT -> n.intValue();
            case LONG -> n.longValue();
            case FLOAT -> n.floatValue();
            case DOUBLE -> n.doubleValue();
            default -> throw new IllegalStateException("Unexpected dst " + dst);
        };
    }

    private static Object evalBinaryOp(ENode.Op op, PrimitiveKind kind, Object l, Object r) {
        if (op == ENode.Op.STR_ADD) {
            return String.valueOf(l) + String.valueOf(r);
        }
        if (op == ENode.Op.AND || op == ENode.Op.OR) {
            boolean lb = (Boolean) l;
            boolean rb = (Boolean) r;
            return op == ENode.Op.AND ? (lb && rb) : (lb || rb);
        }
        if (op == ENode.Op.EQ
                || op == ENode.Op.NEQ
                || op == ENode.Op.LT
                || op == ENode.Op.LTE
                || op == ENode.Op.GT
                || op == ENode.Op.GTE) {
            return evalCmp(op, l, r);
        }
        if (kind == PrimitiveKind.BOOL) {
            boolean lb = (Boolean) l;
            boolean rb = (Boolean) r;
            return switch (op) {
                case BIT_AND -> lb && rb;
                case BIT_OR -> lb || rb;
                case BIT_XOR -> lb ^ rb;
                default -> throw new IllegalStateException();
            };
        }
        if (kind == PrimitiveKind.INT) {
            int a = ((Number) l).intValue();
            int b = ((Number) r).intValue();
            return switch (op) {
                case ADD -> a + b;
                case SUB -> a - b;
                case MUL -> a * b;
                case FLOOR_DIV -> {
                    if (b == 0) throw new EvalDivByZeroException();
                    yield Math.floorDiv(a, b);
                }
                case MOD -> {
                    if (b == 0) throw new EvalDivByZeroException();
                    yield Math.floorMod(a, b);
                }
                case BIT_AND -> a & b;
                case BIT_OR -> a | b;
                case BIT_XOR -> a ^ b;
                case SHL -> a << b;
                case SHR -> a >> b;
                case USHR -> a >>> b;
                default -> throw new IllegalStateException();
            };
        }
        if (kind == PrimitiveKind.LONG) {
            long a = ((Number) l).longValue();
            long b = ((Number) r).longValue();
            return switch (op) {
                case ADD -> a + b;
                case SUB -> a - b;
                case MUL -> a * b;
                case FLOOR_DIV -> {
                    if (b == 0L) throw new EvalDivByZeroException();
                    yield Math.floorDiv(a, b);
                }
                case MOD -> {
                    if (b == 0L) throw new EvalDivByZeroException();
                    yield Math.floorMod(a, b);
                }
                case BIT_AND -> a & b;
                case BIT_OR -> a | b;
                case BIT_XOR -> a ^ b;
                case SHL -> a << (int) b;
                case SHR -> a >> (int) b;
                case USHR -> a >>> (int) b;
                default -> throw new IllegalStateException();
            };
        }
        if (kind == PrimitiveKind.FLOAT) {
            float a = ((Number) l).floatValue();
            float b = ((Number) r).floatValue();
            return switch (op) {
                case ADD -> a + b;
                case SUB -> a - b;
                case MUL -> a * b;
                case DIV -> a / b;
                default -> throw new IllegalStateException();
            };
        }
        double a = ((Number) l).doubleValue();
        double b = ((Number) r).doubleValue();
        return switch (op) {
            case ADD -> a + b;
            case SUB -> a - b;
            case MUL -> a * b;
            case DIV -> a / b;
            default -> throw new IllegalStateException();
        };
    }

    private static boolean evalCmp(ENode.Op op, Object l, Object r) {
        if (l instanceof Boolean lb && r instanceof Boolean rb) {
            return switch (op) {
                case EQ -> lb.booleanValue() == rb.booleanValue();
                case NEQ -> lb.booleanValue() != rb.booleanValue();
                case LT -> Boolean.compare(lb, rb) < 0;
                case LTE -> Boolean.compare(lb, rb) <= 0;
                case GT -> Boolean.compare(lb, rb) > 0;
                case GTE -> Boolean.compare(lb, rb) >= 0;
                default -> false;
            };
        }
        if (l instanceof String ls && r instanceof String rs) {
            return switch (op) {
                case EQ -> ls.equals(rs);
                case NEQ -> !ls.equals(rs);
                case LT -> ls.compareTo(rs) < 0;
                case LTE -> ls.compareTo(rs) <= 0;
                case GT -> ls.compareTo(rs) > 0;
                case GTE -> ls.compareTo(rs) >= 0;
                default -> false;
            };
        }
        if (l instanceof Float lf && r instanceof Float rf) {
            return switch (op) {
                case LT -> lf < rf;
                case LTE -> lf <= rf;
                case EQ -> lf.floatValue() == rf.floatValue();
                case NEQ -> lf.floatValue() != rf.floatValue();
                case GTE -> lf >= rf;
                case GT -> lf > rf;
                default -> false;
            };
        }
        if (l instanceof Double ld && r instanceof Double rd) {
            return switch (op) {
                case LT -> ld < rd;
                case LTE -> ld <= rd;
                case EQ -> ld.doubleValue() == rd.doubleValue();
                case NEQ -> ld.doubleValue() != rd.doubleValue();
                case GTE -> ld >= rd;
                case GT -> ld > rd;
                default -> false;
            };
        }
        int cmp;
        if (l instanceof Character lc && r instanceof Character rc) {
            cmp = Character.compare(lc, rc);
        } else if (l instanceof Long || r instanceof Long) {
            cmp = Long.compare(((Number) l).longValue(), ((Number) r).longValue());
        } else {
            cmp = Integer.compare(((Number) l).intValue(), ((Number) r).intValue());
        }
        return switch (op) {
            case LT -> cmp < 0;
            case LTE -> cmp <= 0;
            case EQ -> cmp == 0;
            case NEQ -> cmp != 0;
            case GTE -> cmp >= 0;
            case GT -> cmp > 0;
            default -> false;
        };
    }

    @Test
    void testEGraphAndENodeConstFolderPreserveExactSemantics() {
        // 1. ENodeConstFolder exact match across representative constant pairs
        for (int a : INT_VALS) {
            for (int b : INT_VALS) {
                for (ENode.Op op :
                        new ENode.Op[] {
                            ENode.Op.ADD,
                            ENode.Op.SUB,
                            ENode.Op.MUL,
                            ENode.Op.FLOOR_DIV,
                            ENode.Op.MOD,
                            ENode.Op.BIT_AND,
                            ENode.Op.BIT_OR,
                            ENode.Op.BIT_XOR,
                            ENode.Op.SHL,
                            ENode.Op.SHR,
                            ENode.Op.USHR
                        }) {
                    if ((op == ENode.Op.FLOOR_DIV || op == ENode.Op.MOD) && b == 0) {
                        continue;
                    }
                    EGraph g = new EGraph();
                    int c0 = g.add(ENode.constVal(a, PrimitiveKind.INT));
                    int c1 = g.add(ENode.constVal(b, PrimitiveKind.INT));
                    ENode node = ENode.binary(op, PrimitiveKind.INT, c0, c1);
                    ENode folded = ENodeConstFolder.tryFold(g, node);
                    assertNotNull(folded);
                    assertEquals(evalBinaryOp(op, PrimitiveKind.INT, a, b), folded.literal());
                }
            }
        }
        // Check FP fold preserve -0.0 and NaN
        for (float fa : new float[] {-0.0f, +0.0f, Float.NaN, -Float.MAX_VALUE, 1.5f}) {
            for (float fb : new float[] {-0.0f, +0.0f, Float.NaN, 2.0f}) {
                EGraph g = new EGraph();
                int c0 = g.add(ENode.constVal(fa, PrimitiveKind.FLOAT));
                int c1 = g.add(ENode.constVal(fb, PrimitiveKind.FLOAT));
                for (ENode.Op op :
                        new ENode.Op[] {ENode.Op.ADD, ENode.Op.SUB, ENode.Op.MUL, ENode.Op.DIV}) {
                    ENode folded =
                            ENodeConstFolder.tryFold(
                                    g, ENode.binary(op, PrimitiveKind.FLOAT, c0, c1));
                    assertNotNull(folded);
                    assertSameObservable(
                            evalBinaryOp(op, PrimitiveKind.FLOAT, fa, fb),
                            folded.literal(),
                            op + " fp fold");
                }
            }
        }

        // 2. Saturate rich expressions in EGraph across optimizerRules, aeGraphRules, verifierRules
        EGraph g = new EGraph();
        int ix = g.add(ENode.opaque("$x", PrimitiveKind.INT));
        int iy = g.add(ENode.opaque("$y", PrimitiveKind.INT));
        int iz = g.add(ENode.opaque("$z", PrimitiveKind.INT));
        g.markReflexiveEq(ix);
        g.markReflexiveEq(iy);
        int c7 = g.add(ENode.constVal(7, PrimitiveKind.INT));
        int c2 = g.add(ENode.constVal(2, PrimitiveKind.INT));
        int cm3 = g.add(ENode.constVal(-3, PrimitiveKind.INT));

        int subCancel =
                g.add(
                        ENode.binary(
                                ENode.Op.ADD,
                                PrimitiveKind.INT,
                                g.add(ENode.binary(ENode.Op.SUB, PrimitiveKind.INT, ix, iy)),
                                iy));
        int bitDeMorgan =
                g.add(
                        ENode.binary(
                                ENode.Op.AND,
                                PrimitiveKind.BOOL,
                                g.add(
                                        ENode.unary(
                                                ENode.Op.NOT,
                                                PrimitiveKind.BOOL,
                                                g.add(
                                                        ENode.binary(
                                                                ENode.Op.LT,
                                                                PrimitiveKind.BOOL,
                                                                ix,
                                                                iy)))),
                                g.add(
                                        ENode.unary(
                                                ENode.Op.NOT,
                                                PrimitiveKind.BOOL,
                                                g.add(
                                                        ENode.binary(
                                                                ENode.Op.EQ,
                                                                PrimitiveKind.BOOL,
                                                                ix,
                                                                iz))))));
        int mulEven =
                g.add(
                        ENode.binary(
                                ENode.Op.BIT_XOR,
                                PrimitiveKind.INT,
                                g.add(ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, ix, iy)),
                                g.add(ENode.binary(ENode.Op.SUB, PrimitiveKind.INT, iy, ix))));
        int shiftAndMod =
                g.add(
                        ENode.binary(
                                ENode.Op.MOD,
                                PrimitiveKind.INT,
                                g.add(
                                        ENode.binary(
                                                ENode.Op.MOD,
                                                PrimitiveKind.INT,
                                                g.add(
                                                        ENode.binary(
                                                                ENode.Op.MUL,
                                                                PrimitiveKind.INT,
                                                                ix,
                                                                c2)),
                                                c7)),
                                c7));
        int absNeg =
                g.add(
                        ENode.call(
                                AlgebraicRules.SYM_ABS,
                                PrimitiveKind.INT,
                                g.add(ENode.unary(ENode.Op.NEG, PrimitiveKind.INT, ix))));
        int signedMinMax =
                g.add(
                        ENode.binary(
                                ENode.Op.MUL,
                                PrimitiveKind.INT,
                                g.add(ENode.binary(ENode.Op.SUB, PrimitiveKind.INT, ix, cm3)),
                                c7));

        g.saturate(AlgebraicRules.verifierRules(), 8, 512);
        Map<String, Object> env = new HashMap<>();
        for (int xv : new int[] {Integer.MIN_VALUE, -5, -1, 0, 1, 7, Integer.MAX_VALUE}) {
            for (int yv : new int[] {Integer.MIN_VALUE, -1, 0, 1, 7, Integer.MAX_VALUE}) {
                env.put("$x", xv);
                env.put("$y", yv);
                env.put("$z", xv ^ yv);
                assertEquals(xv, evalENode(g, subCancel, env, false, new HashMap<>()));
                evalENode(g, bitDeMorgan, env, false, new HashMap<>());
                evalENode(g, mulEven, env, false, new HashMap<>());
                evalENode(g, shiftAndMod, env, false, new HashMap<>());
                evalENode(g, absNeg, env, false, new HashMap<>());
                evalENode(g, signedMinMax, env, false, new HashMap<>());
            }
        }

        // 3. AeGraph + ConversionRules lossless widening & box/unbox chains
        AeGraph ae = new AeGraph(AlgebraicRules.aeGraphRules());
        int ib = ae.addOpaque("$b", PrimitiveKind.BYTE, true, false, true, IntBounds.BYTE_FULL);
        int convInt = ae.addAndElaborate(ENode.convert(PrimitiveKind.INT, ib), true);
        int convLong = ae.addAndElaborate(ENode.convert(PrimitiveKind.LONG, convInt), true);
        int directLong = ae.addAndElaborate(ENode.convert(PrimitiveKind.LONG, ib), true);
        assertEquals(ae.find(directLong), ae.find(convLong));
        int boxed = ae.addAndElaborate(ENode.convert(PrimitiveKind.NONE, ib), true);
        int unboxed = ae.addAndElaborate(ENode.convert(PrimitiveKind.BYTE, boxed), true);
        assertEquals(ae.find(ib), ae.find(unboxed));
        Map<String, Object> bEnv = new HashMap<>();
        for (byte bv : new byte[] {Byte.MIN_VALUE, -1, 0, 1, Byte.MAX_VALUE}) {
            bEnv.put("$b", bv);
            assertEquals((long) bv, evalENode(ae, convLong, bEnv, false, new HashMap<>()));
        }
    }

    @Test
    void testAlgebraicVerifierSoundnessAcrossPrimitivesAndMutation() {
        // 1.Soundness of positive + negative pure algebraic classifications
        List<CallableParam> oneInt = List.of(new CallableParam("x", Type.INT, false));
        List<CallableParam> oneDouble = List.of(new CallableParam("x", Type.DOUBLE, false));
        List<CallableParam> twoInts =
                List.of(
                        new CallableParam("a", Type.INT, false),
                        new CallableParam("b", Type.INT, false));
        Param p0Int = new Param(0, Type.INT, PrimitiveKind.INT);
        Param p1Int = new Param(1, Type.INT, PrimitiveKind.INT);
        Param p0Dbl = new Param(0, Type.DOUBLE, PrimitiveKind.DOUBLE);

        // Odd int multiplier -> INJECTIVE (not MONOTONE); even int multiplier -> NEITHER!
        Term mul3 =
                new Binary(
                        ENode.Op.MUL,
                        p0Int,
                        new Const(3, Type.INT, PrimitiveKind.INT),
                        Type.INT,
                        PrimitiveKind.INT);
        EnumSet<Effect> eMul3 = verifyPure(mul3, oneInt, Type.INT);
        assertTrue(eMul3.contains(Effect.INJECTIVE));
        assertFalse(eMul3.contains(Effect.MONOTONE));
        for (int a : INT_VALS) {
            for (int b : INT_VALS) {
                if (a * 3 == b * 3) {
                    assertEquals(a, b);
                }
            }
        }

        Term mul2 =
                new Binary(
                        ENode.Op.MUL,
                        p0Int,
                        new Const(2, Type.INT, PrimitiveKind.INT),
                        Type.INT,
                        PrimitiveKind.INT);
        EnumSet<Effect> eMul2 = verifyPure(mul2, oneInt, Type.INT);
        assertFalse(eMul2.contains(Effect.INJECTIVE));

        // Double: x * (-0.0) and x + MAX_VALUE + (x - MAX_VALUE) must NOT be MONOTONE;
        // (x + 10.0) + (x - 5.0) MUST be MONOTONE; sound min (c <= x ? c : x) MUST be MONOTONE;
        // broken -0.0 min (x <= -0.0 ? x : -0.0) & max (x > 0.0 ? x : 0.0) must NOT be MONOTONE!
        Term mulNegZero =
                new Binary(
                        ENode.Op.MUL,
                        p0Dbl,
                        new Const(-0.0, Type.DOUBLE, PrimitiveKind.DOUBLE),
                        Type.DOUBLE,
                        PrimitiveKind.DOUBLE);
        assertFalse(verifyPure(mulNegZero, oneDouble, Type.DOUBLE).contains(Effect.MONOTONE));

        Term safeSumShifts =
                new Binary(
                        ENode.Op.ADD,
                        new Binary(
                                ENode.Op.ADD,
                                p0Dbl,
                                new Const(10.0, Type.DOUBLE, PrimitiveKind.DOUBLE),
                                Type.DOUBLE,
                                PrimitiveKind.DOUBLE),
                        new Binary(
                                ENode.Op.SUB,
                                p0Dbl,
                                new Const(5.0, Type.DOUBLE, PrimitiveKind.DOUBLE),
                                Type.DOUBLE,
                                PrimitiveKind.DOUBLE),
                        Type.DOUBLE,
                        PrimitiveKind.DOUBLE);
        assertTrue(verifyPure(safeSumShifts, oneDouble, Type.DOUBLE).contains(Effect.MONOTONE));
        for (double a : DOUBLE_VALS) {
            for (double b : DOUBLE_VALS) {
                if (Double.compare(a, b) <= 0) {
                    double fa = (a + 10.0) + (a - 5.0);
                    double fb = (b + 10.0) + (b - 5.0);
                    assertTrue(Double.compare(fa, fb) <= 0);
                }
            }
        }

        Term unsafeMaxShifts =
                new Binary(
                        ENode.Op.ADD,
                        new Binary(
                                ENode.Op.ADD,
                                p0Dbl,
                                new Const(Double.MAX_VALUE, Type.DOUBLE, PrimitiveKind.DOUBLE),
                                Type.DOUBLE,
                                PrimitiveKind.DOUBLE),
                        new Binary(
                                ENode.Op.ADD,
                                p0Dbl,
                                new Const(-Double.MAX_VALUE, Type.DOUBLE, PrimitiveKind.DOUBLE),
                                Type.DOUBLE,
                                PrimitiveKind.DOUBLE),
                        Type.DOUBLE,
                        PrimitiveKind.DOUBLE);
        assertFalse(verifyPure(unsafeMaxShifts, oneDouble, Type.DOUBLE).contains(Effect.MONOTONE));

        Const cZeroD = new Const(0.0, Type.DOUBLE, PrimitiveKind.DOUBLE);
        Term soundMin =
                new Ite(
                        new Binary(ENode.Op.LTE, cZeroD, p0Dbl, Type.BOOL, PrimitiveKind.BOOL),
                        cZeroD,
                        p0Dbl,
                        Type.DOUBLE,
                        PrimitiveKind.DOUBLE);
        assertTrue(verifyPure(soundMin, oneDouble, Type.DOUBLE).contains(Effect.MONOTONE));
        for (double a : DOUBLE_VALS) {
            for (double b : DOUBLE_VALS) {
                if (Double.compare(a, b) <= 0) {
                    double fa = (0.0 <= a) ? 0.0 : a;
                    double fb = (0.0 <= b) ? 0.0 : b;
                    assertTrue(Double.compare(fa, fb) <= 0);
                }
            }
        }

        Const negZeroD = new Const(-0.0, Type.DOUBLE, PrimitiveKind.DOUBLE);
        Term badMin =
                new Ite(
                        new Binary(ENode.Op.LTE, p0Dbl, negZeroD, Type.BOOL, PrimitiveKind.BOOL),
                        p0Dbl,
                        negZeroD,
                        Type.DOUBLE,
                        PrimitiveKind.DOUBLE);
        assertFalse(verifyPure(badMin, oneDouble, Type.DOUBLE).contains(Effect.MONOTONE));

        Term badMax =
                new Ite(
                        new Binary(ENode.Op.GT, p0Dbl, cZeroD, Type.BOOL, PrimitiveKind.BOOL),
                        p0Dbl,
                        cZeroD,
                        Type.DOUBLE,
                        PrimitiveKind.DOUBLE);
        assertFalse(verifyPure(badMax, oneDouble, Type.DOUBLE).contains(Effect.MONOTONE));

        // 2. Commutative + Associative on integer addition & bitwise OR; Triangular Ctor
        // injectivity
        Term intAdd = new Binary(ENode.Op.ADD, p0Int, p1Int, Type.INT, PrimitiveKind.INT);
        EnumSet<Effect> addEff = verifyPure(intAdd, twoInts, Type.INT);
        assertTrue(addEff.contains(Effect.COMMUTATIVE));
        assertTrue(addEff.contains(Effect.ASSOCIATIVE));
        for (int a : INT_VALS) {
            for (int b : INT_VALS) {
                assertEquals(a + b, b + a);
                for (int c : new int[] {Integer.MIN_VALUE, -1, 0, 1, Integer.MAX_VALUE}) {
                    assertEquals((a + b) + c, a + (b + c));
                }
            }
        }

        Ctor triCtor =
                new Ctor(
                        "Pair",
                        List.of(p0Int, intAdd),
                        true,
                        new Type.Simple("Pair", Object.class));
        assertTrue(
                verifyPure(triCtor, twoInts, new Type.Simple("Pair", Object.class))
                        .contains(Effect.INJECTIVE));

        // Float double-negation & unary NEG monotonicity check across all FLOAT_VALS
        Param p0Flt = new Param(0, Type.FLOAT, PrimitiveKind.FLOAT);
        Term doubleNegFlt =
                new Unary(
                        ENode.Op.NEG,
                        new Unary(ENode.Op.NEG, p0Flt, Type.FLOAT, PrimitiveKind.FLOAT),
                        Type.FLOAT,
                        PrimitiveKind.FLOAT);
        assertTrue(
                verifyPure(
                                doubleNegFlt,
                                List.of(new CallableParam("x", Type.FLOAT, false)),
                                Type.FLOAT)
                        .contains(Effect.MONOTONE));
        for (float a : FLOAT_VALS) {
            for (float b : FLOAT_VALS) {
                if (Float.compare(a, b) <= 0) {
                    assertTrue(Float.compare(-(-a), -(-b)) <= 0);
                }
            }
        }

        // Mut FieldTransition IDEMPOTENT & COMMUTATIVE
        Term mutOr =
                new Binary(
                        ENode.Op.BIT_OR,
                        new Param(1, Type.INT, PrimitiveKind.INT),
                        p0Int,
                        Type.INT,
                        PrimitiveKind.INT);
        FieldTransition ft =
                new FieldTransition(1, -1, 1, List.of(PrimitiveKind.INT), PrimitiveKind.INT, mutOr);
        EnumSet<Effect> mutEff = EnumSet.noneOf(Effect.class);
        AlgebraicVerifier.verifyMutProperties(ft, mutEff);
        assertTrue(mutEff.contains(Effect.IDEMPOTENT));
        assertTrue(mutEff.contains(Effect.COMMUTATIVE));
        for (int s0 : INT_VALS) {
            for (int x : INT_VALS) {
                assertEquals((s0 | x) | x, s0 | x);
                for (int y : INT_VALS) {
                    assertEquals((s0 | x) | y, (s0 | y) | x);
                }
            }
        }
        // Check LONG associative addition
        for (long a : LONG_VALS) {
            for (long b : LONG_VALS) {
                assertEquals(a + b, b + a);
            }
        }
    }

    private static EnumSet<Effect> verifyPure(Term body, List<CallableParam> params, Type result) {
        EnumSet<Effect> out = EnumSet.noneOf(Effect.class);
        AlgebraicVerifier.verifyPureProperties(body, params, result, Type::equals, out);
        return out;
    }

    @Test
    public void testMayThrowLawsHoldForValuesAndExceptions() {
        // BIP096-D4: a law inferred for a function that may throw means that both sides throw for
        // the same arguments, and agree on the value otherwise.
        List<CallableParam> params =
                List.of(
                        new CallableParam("a", Type.INT, false),
                        new CallableParam("b", Type.INT, false));
        int[] values = {-2, -1, 0, 1, 2, 3};
        Random random = new Random(96);
        int commutative = 0;
        int guarded = 0;
        for (int round = 0; round < 4_000; round++) {
            Term body = randomMayThrowTerm(random, 3);
            if (round % 2 == 0) {
                body = binary(randomOp(random), body, swapParams(body));
            }
            if (round % 3 == 0) {
                body = randomGuards(random, body);
            }
            if (!AlgebraicVerifier.mayThrow(body)) {
                continue;
            }
            EnumSet<Effect> laws = EnumSet.noneOf(Effect.class);
            AlgebraicVerifier.verifyPureProperties(
                    body, params, Type.INT, Type::equals, false, true, laws);
            commutative += laws.contains(Effect.COMMUTATIVE) ? 1 : 0;
            guarded += round % 3 == 0 && laws.contains(Effect.COMMUTATIVE) ? 1 : 0;
            for (int a : values) {
                for (int b : values) {
                    if (laws.contains(Effect.COMMUTATIVE)) {
                        assertEquals(applyTerm(body, a, b), applyTerm(body, b, a), body.toString());
                    }
                    for (int c : values) {
                        if (laws.contains(Effect.ASSOCIATIVE)) {
                            assertEquals(
                                    applyTerm(body, applyTerm(body, a, b), c),
                                    applyTerm(body, a, applyTerm(body, b, c)),
                                    body.toString());
                        }
                    }
                }
            }
        }
        assertTrue(commutative > 50, "only " + commutative + " commutative terms");
        assertTrue(guarded > 50, "only " + guarded + " guarded commutative terms");

        // Without termination the exception that wins could be a divergence: infer nothing.
        Term quotients = binary(ENode.Op.ADD, quotient(0), quotient(1));
        EnumSet<Effect> laws = EnumSet.noneOf(Effect.class);
        AlgebraicVerifier.verifyPureProperties(
                quotients, params, Type.INT, Type::equals, false, true, laws);
        assertEquals(EnumSet.of(Effect.COMMUTATIVE), laws);
        laws.clear();
        AlgebraicVerifier.verifyPureProperties(
                quotients, params, Type.INT, Type::equals, false, false, laws);
        assertEquals(EnumSet.noneOf(Effect.class), laws);

        // A wrapper of an associative call evaluates both parameters, so it inherits the law; a
        // term that skips one would hide the exception of an inner call.
        Term call =
                new Call(
                        "op",
                        List.of(intParam(0), intParam(1)),
                        EffectSet.EMPTY,
                        new EGraph.CallProps(false, true, false, false, false, false),
                        Type.INT,
                        PrimitiveKind.INT,
                        false);
        AlgebraicVerifier.verifyPureProperties(
                call, params, Type.INT, Type::equals, false, true, laws);
        assertEquals(EnumSet.of(Effect.ASSOCIATIVE), laws);
        laws.clear();
        Term skipping = binary(ENode.Op.FLOOR_DIV, intConst(1), intConst(0));
        AlgebraicVerifier.verifyPureProperties(
                skipping, params, Type.INT, Type::equals, false, true, laws);
        assertFalse(laws.contains(Effect.ASSOCIATIVE));
    }

    private static final String THREW = "threw";

    private static Term quotient(int param) {
        return binary(ENode.Op.FLOOR_DIV, intConst(10), intParam(param));
    }

    private static Term intConst(int value) {
        return new Const(value, Type.INT, PrimitiveKind.INT);
    }

    private static Term intParam(int index) {
        return new Param(index, Type.INT, PrimitiveKind.INT);
    }

    private static Term binary(ENode.Op op, Term left, Term right) {
        return new Binary(op, left, right, Type.INT, PrimitiveKind.INT);
    }

    private static ENode.Op randomOp(Random random) {
        ENode.Op[] ops = {
            ENode.Op.ADD, ENode.Op.MUL, ENode.Op.SUB, ENode.Op.FLOOR_DIV, ENode.Op.MOD
        };
        return ops[random.nextInt(ops.length)];
    }

    /** Wraps {@code body} in guards that throw, half of the time also with swapped parameters. */
    private static Term randomGuards(Random random, Term body) {
        Term cond = randomCondition(random, 2);
        Term guarded = guard(random, cond, body);
        return random.nextInt(4) == 0 ? guarded : guard(random, swapParams(cond), guarded);
    }

    private static Term guard(Random random, Term cond, Term body) {
        return random.nextBoolean()
                ? new Ite(cond, new Throw(), body, Type.INT, PrimitiveKind.INT)
                : new Ite(cond, body, new Throw(), Type.INT, PrimitiveKind.INT);
    }

    private static Term randomCondition(Random random, int depth) {
        int pick = depth == 0 ? 0 : random.nextInt(4);
        if (pick == 1) {
            return new Unary(
                    ENode.Op.NOT,
                    randomCondition(random, depth - 1),
                    Type.BOOL,
                    PrimitiveKind.BOOL);
        }
        if (pick >= 2) {
            Term left = randomCondition(random, depth - 1);
            Term right =
                    random.nextBoolean() ? swapParams(left) : randomCondition(random, depth - 1);
            return new Binary(
                    pick == 2 ? ENode.Op.AND : ENode.Op.OR,
                    left,
                    right,
                    Type.BOOL,
                    PrimitiveKind.BOOL);
        }
        return new Binary(
                random.nextBoolean() ? ENode.Op.LT : ENode.Op.EQ,
                randomMayThrowTerm(random, 1),
                randomMayThrowTerm(random, 1),
                Type.BOOL,
                PrimitiveKind.BOOL);
    }

    private static Term randomMayThrowTerm(Random random, int depth) {
        if (depth == 0 || random.nextInt(5) == 0) {
            return random.nextInt(3) == 0
                    ? intConst(random.nextInt(4) - 1)
                    : intParam(random.nextInt(2));
        }
        return switch (random.nextInt(8)) {
            case 0 ->
                    new Unary(
                            ENode.Op.NEG,
                            randomMayThrowTerm(random, depth - 1),
                            Type.INT,
                            PrimitiveKind.INT);
            case 1 ->
                    new Ite(
                            new Binary(
                                    random.nextBoolean() ? ENode.Op.LT : ENode.Op.EQ,
                                    randomMayThrowTerm(random, depth - 1),
                                    randomMayThrowTerm(random, depth - 1),
                                    Type.BOOL,
                                    PrimitiveKind.BOOL),
                            randomMayThrowTerm(random, depth - 1),
                            randomMayThrowTerm(random, depth - 1),
                            Type.INT,
                            PrimitiveKind.INT);
            default ->
                    binary(
                            randomOp(random),
                            randomMayThrowTerm(random, depth - 1),
                            randomMayThrowTerm(random, depth - 1));
        };
    }

    private static Term swapParams(Term term) {
        return switch (term) {
            case Param p -> intParam(1 - p.index());
            case Unary u -> new Unary(u.op(), swapParams(u.operand()), u.type(), u.kind());
            case Binary b ->
                    new Binary(
                            b.op(),
                            swapParams(b.left()),
                            swapParams(b.right()),
                            b.type(),
                            b.kind());
            case Ite i ->
                    new Ite(
                            swapParams(i.cond()),
                            swapParams(i.thenBranch()),
                            swapParams(i.elseBranch()),
                            i.type(),
                            i.kind());
            default -> term;
        };
    }

    /** The value of {@code term}, or {@link #THREW} when an argument or an operator threw. */
    private static Object applyTerm(Term term, Object a, Object b) {
        if (THREW.equals(a) || THREW.equals(b)) {
            return THREW;
        }
        try {
            return evalTerm(term, a, b);
        } catch (EvalDivByZeroException _) {
            return THREW;
        }
    }

    private static Object evalTerm(Term term, Object a, Object b) {
        return switch (term) {
            case Param p -> p.index() == 0 ? a : b;
            case Const c -> c.value();
            case Unary u when u.op() == ENode.Op.NOT -> !((Boolean) evalTerm(u.operand(), a, b));
            case Unary u -> -((Integer) evalTerm(u.operand(), a, b));
            case Binary n when n.op() == ENode.Op.AND ->
                    (Boolean) evalTerm(n.left(), a, b) && (Boolean) evalTerm(n.right(), a, b);
            case Binary n when n.op() == ENode.Op.OR ->
                    (Boolean) evalTerm(n.left(), a, b) || (Boolean) evalTerm(n.right(), a, b);
            case Throw _ -> throw new EvalDivByZeroException();
            case Binary n ->
                    evalBinaryOp(
                            n.op(), n.kind(), evalTerm(n.left(), a, b), evalTerm(n.right(), a, b));
            case Ite i ->
                    evalTerm(
                            (Boolean) evalTerm(i.cond(), a, b) ? i.thenBranch() : i.elseBranch(),
                            a,
                            b);
            default -> throw new IllegalStateException("Unexpected term " + term);
        };
    }
}
