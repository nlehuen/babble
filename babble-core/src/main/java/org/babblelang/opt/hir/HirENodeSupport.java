package org.babblelang.opt.hir;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.BuiltinAxioms;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.egraph.AeGraph;
import org.babblelang.ir.egraph.AlgebraicRules;
import org.babblelang.ir.egraph.EGraph;
import org.babblelang.ir.egraph.ENode;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.opt.HirPurity;
import org.babblelang.opt.HirRewriter;

/**
 * Shared HIR-to-{@link ENode} helpers and expression-local {@link AeGraph} simplifier ({@code
 * BIP057-D2}).
 *
 * <p>Replaces legacy {@code HirEGraphCodec} and {@code
 * HirEGraphSimplifyPass.tryNonDroppingIdentity} by serving {@code -O1} ({@link
 * HirEGraphSimplifyPass}), {@code -O2} ({@link HirAeGraphPass}), and {@link HirPipelineLifter} from
 * one single HIR↔{@link ENode} mapping and cost model.
 */
final class HirENodeSupport {
    private static final int LOCAL_MAX_NODES = 96;

    private HirENodeSupport() {}

    static boolean isLowerableComparison(HirExpr.Binary b) {
        if (!b.op().isComparison()
                || b.left().meta().wideningRank() >= 0
                || b.right().meta().wideningRank() >= 0) {
            return false;
        }
        PrimitiveKind lk = b.left().meta().kind();
        if (lk != b.right().meta().kind()) {
            return false;
        }
        if (b.op() == HirExpr.BinaryOp.EQ || b.op() == HirExpr.BinaryOp.NEQ) {
            return true;
        }
        return HirPurity.isNumericKind(lk) || lk == PrimitiveKind.CHAR;
    }

    static ENode.Op toComparisonOp(HirExpr.BinaryOp op) {
        return switch (op) {
            case EQ -> ENode.Op.EQ;
            case NEQ -> ENode.Op.NEQ;
            case LT -> ENode.Op.LT;
            case LTE -> ENode.Op.LTE;
            case GT -> ENode.Op.GT;
            case GTE -> ENode.Op.GTE;
            default -> throw new IllegalStateException("Not a comparison op: " + op);
        };
    }

    static ENode.Op toArithmeticOrBitwiseOp(HirExpr.Binary b) {
        PrimitiveKind rk = b.meta().kind();
        PrimitiveKind lk = b.left().meta().kind();
        PrimitiveKind rrk = b.right().meta().kind();
        if (b.left().meta().wideningRank() >= 0 || b.right().meta().wideningRank() >= 0) {
            return null;
        }
        if (rk == PrimitiveKind.BOOL && lk == PrimitiveKind.BOOL && rrk == PrimitiveKind.BOOL) {
            return switch (b.op()) {
                case BIT_AND -> ENode.Op.BIT_AND;
                case BIT_OR -> ENode.Op.BIT_OR;
                case BIT_XOR -> ENode.Op.BIT_XOR;
                default -> null;
            };
        }
        if (HirPurity.isIntegralKind(rk) && lk == rk) {
            if (b.op().isShift() && HirPurity.isIntegralKind(rrk)) {
                return switch (b.op()) {
                    case SHL -> ENode.Op.SHL;
                    case SHR -> ENode.Op.SHR;
                    case USHR -> ENode.Op.USHR;
                    default -> null;
                };
            }
            if (rrk == rk) {
                return switch (b.op()) {
                    case ADD -> ENode.Op.ADD;
                    case SUB -> ENode.Op.SUB;
                    case MUL -> ENode.Op.MUL;
                    case FLOOR_DIV -> ENode.Op.FLOOR_DIV;
                    case MOD -> ENode.Op.MOD;
                    case BIT_AND -> ENode.Op.BIT_AND;
                    case BIT_OR -> ENode.Op.BIT_OR;
                    case BIT_XOR -> ENode.Op.BIT_XOR;
                    default -> null;
                };
            }
        }
        return null;
    }

    static ENode.Op toUnaryOp(HirExpr.Unary u) {
        if (u.operand().meta().wideningRank() >= 0) {
            return null;
        }
        if (u.op() == HirExpr.UnaryOp.NOT && u.operand().meta().kind() == PrimitiveKind.BOOL) {
            return ENode.Op.NOT;
        }
        if (u.op() == HirExpr.UnaryOp.NEGATE
                && HirPurity.isIntegralKind(u.meta().kind())
                && u.operand().meta().kind() == u.meta().kind()) {
            return ENode.Op.NEG;
        }
        if (u.op() == HirExpr.UnaryOp.BIT_NOT
                && HirPurity.isIntegralKind(u.meta().kind())
                && u.operand().meta().kind() == u.meta().kind()) {
            return ENode.Op.BIT_NOT;
        }
        return null;
    }

    static HirExpr.BinaryOp toHirBinaryOp(ENode.Op op) {
        return switch (op) {
            case ADD, STR_ADD -> HirExpr.BinaryOp.ADD;
            case SUB -> HirExpr.BinaryOp.SUB;
            case MUL -> HirExpr.BinaryOp.MUL;
            case DIV -> HirExpr.BinaryOp.DIV;
            case FLOOR_DIV -> HirExpr.BinaryOp.FLOOR_DIV;
            case MOD -> HirExpr.BinaryOp.MOD;
            case BIT_AND -> HirExpr.BinaryOp.BIT_AND;
            case BIT_OR -> HirExpr.BinaryOp.BIT_OR;
            case BIT_XOR -> HirExpr.BinaryOp.BIT_XOR;
            case SHL -> HirExpr.BinaryOp.SHL;
            case SHR -> HirExpr.BinaryOp.SHR;
            case USHR -> HirExpr.BinaryOp.USHR;
            case EQ -> HirExpr.BinaryOp.EQ;
            case NEQ -> HirExpr.BinaryOp.NEQ;
            case LT -> HirExpr.BinaryOp.LT;
            case LTE -> HirExpr.BinaryOp.LTE;
            case GT -> HirExpr.BinaryOp.GT;
            case GTE -> HirExpr.BinaryOp.GTE;
            default -> throw new IllegalStateException("Not a binary ENode op: " + op);
        };
    }

    /** Shared instruction cost model for both {@code -O1} and {@code -O2} {@link AeGraph}. */
    static int opCost(ENode.Op op) {
        return switch (op) {
            case CONST, ENUM_CONST -> 0;
            case OPAQUE, THIS_REF, NAME_READ -> 1;
            case CONVERT, WIDEN, AS, NARROW, NON_NULL -> 2;
            case EQ, NEQ, LT, LTE, GT, GTE -> 2;
            case NEG, BIT_NOT, NOT -> 3;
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
                    STR_ADD ->
                    4;
            case ARRAY_LEN, ARRAY_GET, FIELD_GET, JAVA_FIELD_GET, MODULE_EXPORT_GET -> 5;
            case CALL -> 10;
            default -> 20;
        };
    }

    // ---------------------------------------------------------------- algebraic call eligibility

    private static boolean isCalleeNothrowTerminating(
            HirExpr.DirectBabbleCall c, HirModule module) {
        if (c.externalTarget() != null) {
            EffectSet fx = c.externalTarget().effects();
            return fx != null && fx.isNothrow() && fx.terminating();
        }
        HirFunction fn = module.function(c.targetFunctionId());
        return HirPurity.isFunctionPureNothrowTerminating(
                fn, c.meta().effects(), module, new HashSet<>());
    }

    static boolean isAlgebraicUnaryBabbleEligible(HirExpr.DirectBabbleCall c, HirModule module) {
        if (!isUnaryBabbleCallShape(c, module)) {
            return false;
        }
        if (HirPurity.isIdempotentCall(c, module) && isCalleeNothrowTerminating(c, module)) {
            return true;
        }
        return (HirPurity.isMonotoneCall(c, module) || HirPurity.isInjectiveCall(c, module))
                && HirPurity.isPureNothrowTerminating(c, module);
    }

    private static boolean isUnaryBabbleCallShape(HirExpr.DirectBabbleCall c, HirModule module) {
        if (c.args().size() != 1
                || c.meta().checkedType() != null
                || c.meta().wideningRank() >= 0
                || (c.binding() != null && !c.binding().isIdentityPositional())) {
            return false;
        }
        return HirPurity.isPureNothrowTerminating(c.callee(), module)
                || (c.callee() instanceof HirExpr.NameRead nr
                        && HirPurity.isDefinitelyInitializedTopLevelFn(nr.name(), module));
    }

    static String babbleCallSymbol(HirExpr.DirectBabbleCall c) {
        return c.externalTarget() != null
                ? "babble-ext#" + c.externalTarget().canonicalKey()
                : "babble#" + c.targetFunctionId();
    }

    static boolean isIdempotentJavaEligible(HirExpr.JavaMethodCall c, HirModule module) {
        return isUnaryJavaCallShape(c, true) && HirPurity.isIdempotentCall(c, module);
    }

    static boolean isAlgebraicUnaryJavaEligible(HirExpr.JavaMethodCall c, HirModule module) {
        if (isIdempotentJavaEligible(c, module)) {
            return true;
        }
        return isUnaryJavaCallShape(c, false)
                && (HirPurity.isMonotoneCall(c, module) || HirPurity.isInjectiveCall(c, module))
                && HirPurity.isPureNothrowTerminating(c, module);
    }

    private static boolean isUnaryJavaCallShape(
            HirExpr.JavaMethodCall c, boolean allowWhitelistedStrCheck) {
        if (c.meta().wideningRank() >= 0) {
            return false;
        }
        boolean isWhitelistedStr =
                allowWhitelistedStrCheck
                        && c.target().method().getDeclaringClass() == String.class
                        && BuiltinAxioms.current().isFoldable(c.target().method());
        if (c.meta().checkedType() != null
                && !(isWhitelistedStr && HirPurity.isStringCheckedType(c.meta().checkedType()))) {
            return false;
        }
        return (c.target().isStatic() && c.pureStaticReceiver() && c.args().size() == 1)
                || (!c.target().isStatic() && c.args().isEmpty());
    }

    static String javaMethodSymbol(boolean isStatic, Method m) {
        StringBuilder sb = new StringBuilder();
        sb.append(isStatic ? "jstatic#" : "jinst#")
                .append(m.getDeclaringClass().getName())
                .append('.')
                .append(m.getName())
                .append('(');
        Class<?>[] params = m.getParameterTypes();
        for (int i = 0; i < params.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(params[i].getName());
        }
        sb.append(')');
        return sb.toString();
    }

    // ---------------------------------------------------------------- -O1 expression-local AeGraph

    /**
     * Preserves {@code impure mod 1 -> (impure; 0)} and {@code impure mod -1 -> (impure; 0)} when
     * the dividend is not droppable (shared by {@code -O1} and {@code -O2}).
     */
    static HirExpr tryFoldImpureModUnit(HirExpr.Binary b, boolean dividendDroppable) {
        if (b.op() == HirExpr.BinaryOp.MOD
                && b.meta().checkedType() == null
                && b.meta().wideningRank() < 0
                && HirPurity.isIntegralKind(b.meta().kind())
                && b.left().meta().kind() == b.meta().kind()
                && b.right().meta().kind() == b.meta().kind()
                && !dividendDroppable) {
            Long rVal = HirConstFolder.asIntegral(HirRewriter.unwrapTransparent(b.right()));
            if (rVal != null && (rVal == 1L || rVal == -1L)) {
                Object zeroVal =
                        b.meta().kind() == PrimitiveKind.LONG ? (Object) 0L : Integer.valueOf(0);
                HirExpr zero = new HirExpr.Const(zeroVal, b.meta());
                return new HirExpr.Block(
                        List.of(b.left(), zero), false, new String[0], List.of(), -1, b.meta());
            }
        }
        return null;
    }

    /**
     * Simplifies a single HIR expression via an expression-local {@link AeGraph} ({@code
     * BIP057-D2}), unifying pure algebraic/bitwise rewrites and non-dropping identities on
     * effectful operands.
     */
    static HirExpr trySimplifyExpressionLocal(HirExpr root, HirModule module, boolean verify) {
        if (!isLocalCandidateRoot(root, module)) {
            return null;
        }
        if (root instanceof HirExpr.Binary b) {
            HirExpr modUnit =
                    tryFoldImpureModUnit(b, HirPurity.isPureNothrowTerminating(b.left(), module));
            if (modUnit != null) {
                return modUnit;
            }
        }

        LocalContext lc = new LocalContext(module, root);
        int origCost = lc.treeCost(root);
        int rootId = lc.lower(root);
        if (verify) {
            lc.graph.verifyAcyclicityInvariants();
        }
        Plan best = lc.extractPlan(rootId, new HashMap<>());
        if (best == null || !lc.preservesNonDroppableOrder(best)) {
            return null;
        }
        boolean canonicalizedConstRight =
                best.cost == origCost
                        && root instanceof HirExpr.Binary b
                        && (b.op() == HirExpr.BinaryOp.ADD || b.op() == HirExpr.BinaryOp.MUL)
                        && HirPurity.isIntegralKind(b.meta().kind())
                        && HirRewriter.unwrapTransparent(b.left()) instanceof HirExpr.Const
                        && !(HirRewriter.unwrapTransparent(b.right()) instanceof HirExpr.Const)
                        && best.children.size() == 2
                        && best.children.get(1).node.isConst()
                        && !best.children.get(0).node.isConst();
        if (best.cost < origCost || canonicalizedConstRight) {
            return lc.rebuild(best, root.meta());
        }
        return null;
    }

    private static boolean isLocalCandidateRoot(HirExpr expr, HirModule module) {
        if (expr instanceof HirExpr.Unary u) {
            return u.meta().wideningRank() < 0 && u.meta().checkedType() == null;
        }
        if (expr instanceof HirExpr.Binary b) {
            return b.meta().wideningRank() < 0 && b.meta().checkedType() == null;
        }
        if (expr instanceof HirExpr.DirectBabbleCall c) {
            return isAlgebraicUnaryBabbleEligible(c, module);
        }
        if (expr instanceof HirExpr.JavaMethodCall c) {
            return isAlgebraicUnaryJavaEligible(c, module);
        }
        return false;
    }

    private record Plan(int cost, ENode node, List<Plan> children) {}

    private static final class LocalContext {
        final AeGraph graph = new AeGraph(AlgebraicRules.optimizerRules(), LOCAL_MAX_NODES, 8, 3);
        final HirModule module;
        final Set<Integer> modifiedVars = new HashSet<>();
        final Map<String, HirExpr> leaves = new HashMap<>();
        final Map<String, Integer> varIds = new HashMap<>();
        final Map<String, HirExpr> callTemplates = new HashMap<>();
        final List<String> nonDroppableOrder = new ArrayList<>();
        int nextOpaque = 0;

        LocalContext(HirModule module, HirExpr root) {
            this.module = module;
            HirPurity.collectModifiedVars(root, modifiedVars);
        }

        int lower(HirExpr raw) {
            int id = lowerCore(raw);
            if (raw != null && raw.meta().bounds() != null) {
                graph.recordBounds(id, raw.meta().bounds());
            } else {
                HirExpr u = HirRewriter.unwrapTransparent(raw);
                HirExpr src =
                        u instanceof HirExpr.Widen w
                                ? w.operand()
                                : u instanceof HirExpr.ProvenConvert pv
                                        ? pv.operand()
                                        : (u instanceof HirExpr.Convert cv && !cv.isChecked()
                                                ? cv.operand()
                                                : null);
                if (src != null && u.meta().wideningRank() < 0 && src.meta().wideningRank() < 0) {
                    PrimitiveKind sk = src.meta().kind();
                    PrimitiveKind dk = u.meta().kind();
                    if ((dk == PrimitiveKind.INT
                                    && (sk == PrimitiveKind.BYTE
                                            || sk == PrimitiveKind.SHORT
                                            || sk == PrimitiveKind.CHAR))
                            || (dk == PrimitiveKind.LONG
                                    && (sk == PrimitiveKind.BYTE
                                            || sk == PrimitiveKind.SHORT
                                            || sk == PrimitiveKind.CHAR
                                            || sk == PrimitiveKind.INT))) {
                        graph.recordBounds(id, IntBounds.full(sk));
                    }
                }
            }
            return id;
        }

        private int lowerCore(HirExpr raw) {
            HirExpr expr = HirRewriter.unwrapTransparent(raw);
            if (expr instanceof HirExpr.Const c
                    && c.meta().wideningRank() < 0
                    && c.meta().checkedType() == null) {
                return graph.addConst(c.value(), c.meta().kind());
            }
            if (expr instanceof HirExpr.VarRead v
                    && !modifiedVars.contains(v.var().id())
                    && v.meta().wideningRank() < 0
                    && v.meta().checkedType() == null
                    && HirPurity.isPureNothrowTerminating(v, module)) {
                String key = "v#" + v.var().id();
                Integer existing = varIds.get(key);
                if (existing != null) {
                    return graph.find(existing);
                }
                leaves.put(key, v);
                PrimitiveKind vk = v.meta().kind();
                int id =
                        graph.addOpaque(
                                key,
                                vk,
                                true,
                                false,
                                (vk.isPrimitive()
                                                && vk != PrimitiveKind.FLOAT
                                                && vk != PrimitiveKind.DOUBLE)
                                        || v.meta().stringType(),
                                v.meta().bounds());
                varIds.put(key, id);
                return id;
            }
            if (expr instanceof HirExpr.Unary u
                    && u.meta().wideningRank() < 0
                    && u.meta().checkedType() == null) {
                ENode.Op uop = toUnaryOp(u);
                if (uop != null) {
                    int child = lower(u.operand());
                    boolean drop = graph.isDroppable(child);
                    return graph.addAndElaborate(ENode.unary(uop, u.meta().kind(), child), drop);
                }
            }
            if (expr instanceof HirExpr.Binary b
                    && b.meta().wideningRank() < 0
                    && b.meta().checkedType() == null) {
                ENode.Op bop = toArithmeticOrBitwiseOp(b);
                if (bop != null) {
                    int l = lower(b.left());
                    int r = lower(b.right());
                    boolean drop =
                            graph.isDroppable(l)
                                    && graph.isDroppable(r)
                                    && ((bop != ENode.Op.FLOOR_DIV && bop != ENode.Op.MOD)
                                            || isNonZeroKnown(r));
                    return graph.addAndElaborate(ENode.binary(bop, b.meta().kind(), l, r), drop);
                }
                if (isLowerableComparison(b)) {
                    int l = lower(b.left());
                    int r = lower(b.right());
                    boolean drop = graph.isDroppable(l) && graph.isDroppable(r);
                    return graph.addAndElaborate(
                            ENode.binary(toComparisonOp(b.op()), PrimitiveKind.BOOL, l, r), drop);
                }
                if (b.op() == HirExpr.BinaryOp.ADD
                        && b.left().meta().stringType()
                        && b.right().meta().stringType()
                        && b.left().meta().wideningRank() < 0
                        && b.right().meta().wideningRank() < 0) {
                    int l = lower(b.left());
                    int r = lower(b.right());
                    boolean drop = graph.isDroppable(l) && graph.isDroppable(r);
                    return graph.addAndElaborate(
                            ENode.binary(ENode.Op.STR_ADD, PrimitiveKind.NONE, l, r), drop);
                }
            }
            if (expr instanceof HirExpr.DirectBabbleCall c
                    && isAlgebraicUnaryBabbleEligible(c, module)) {
                String sym = babbleCallSymbol(c);
                callTemplates.putIfAbsent(sym, c);
                graph.registerCallProps(
                        sym,
                        new EGraph.CallProps(
                                HirPurity.isIdempotentCall(c, module),
                                false,
                                false,
                                false,
                                HirPurity.isMonotoneCall(c, module),
                                HirPurity.isInjectiveCall(c, module)));
                int arg = lower(c.args().get(0));
                boolean drop =
                        graph.isDroppable(arg) && HirPurity.isPureNothrowTerminating(c, module);
                return graph.addAndElaborate(ENode.call(sym, c.meta().kind(), arg), drop);
            }
            if (expr instanceof HirExpr.JavaMethodCall c
                    && isAlgebraicUnaryJavaEligible(c, module)) {
                String sym = javaMethodSymbol(c.target().isStatic(), c.target().method());
                callTemplates.putIfAbsent(sym, c);
                graph.registerCallProps(
                        sym,
                        new EGraph.CallProps(
                                HirPurity.isIdempotentCall(c, module),
                                false,
                                false,
                                false,
                                HirPurity.isMonotoneCall(c, module),
                                HirPurity.isInjectiveCall(c, module)));
                int arg = c.target().isStatic() ? lower(c.args().get(0)) : lower(c.receiver());
                boolean drop =
                        graph.isDroppable(arg) && HirPurity.isPureNothrowTerminating(c, module);
                return graph.addAndElaborate(ENode.call(sym, c.meta().kind(), arg), drop);
            }
            String key = "p#" + (nextOpaque++);
            leaves.put(key, raw);
            boolean drop =
                    !(expr instanceof HirExpr.VarRead v && modifiedVars.contains(v.var().id()))
                            && HirPurity.isPureNothrowTerminating(raw, module);
            if (!drop) {
                nonDroppableOrder.add(key);
            }
            PrimitiveKind rk = raw.meta().kind();
            return graph.addOpaque(
                    key,
                    rk,
                    drop,
                    false,
                    (rk.isPrimitive() && rk != PrimitiveKind.FLOAT && rk != PrimitiveKind.DOUBLE)
                            || raw.meta().stringType(),
                    raw.meta().bounds());
        }

        boolean preservesNonDroppableOrder(Plan plan) {
            if (nonDroppableOrder.isEmpty()) {
                return true;
            }
            List<String> actual = new ArrayList<>(nonDroppableOrder.size());
            collectNonDroppableLeaves(plan, actual);
            return actual.equals(nonDroppableOrder);
        }

        private void collectNonDroppableLeaves(Plan plan, List<String> out) {
            if (plan.node.op() == ENode.Op.OPAQUE) {
                String sym = plan.node.symbol();
                if (sym != null && sym.startsWith("p#") && nonDroppableOrder.contains(sym)) {
                    out.add(sym);
                }
                return;
            }
            for (Plan child : plan.children) {
                collectNonDroppableLeaves(child, out);
            }
        }

        private boolean isNonZeroKnown(int classId) {
            ENode c = graph.constantOf(classId);
            Long v = c != null ? c.asIntegralLong() : null;
            if (v != null && v != 0L) {
                return true;
            }
            IntBounds b = graph.boundsOf(classId);
            return b != null && b.isNonZero();
        }

        int treeCost(HirExpr raw) {
            HirExpr expr = HirRewriter.unwrapTransparent(raw);
            if (expr instanceof HirExpr.Const c
                    && c.meta().wideningRank() < 0
                    && c.meta().checkedType() == null) {
                return 0;
            }
            if (expr instanceof HirExpr.Unary u
                    && u.meta().wideningRank() < 0
                    && u.meta().checkedType() == null) {
                ENode.Op uop = toUnaryOp(u);
                if (uop != null) {
                    return opCost(uop) + treeCost(u.operand());
                }
            }
            if (expr instanceof HirExpr.Binary b
                    && b.meta().wideningRank() < 0
                    && b.meta().checkedType() == null) {
                ENode.Op bop = toArithmeticOrBitwiseOp(b);
                if (bop != null) {
                    return opCost(bop) + treeCost(b.left()) + treeCost(b.right());
                }
                if (isLowerableComparison(b)) {
                    return opCost(toComparisonOp(b.op()))
                            + treeCost(b.left())
                            + treeCost(b.right());
                }
                if (b.op() == HirExpr.BinaryOp.ADD
                        && b.left().meta().stringType()
                        && b.right().meta().stringType()
                        && b.left().meta().wideningRank() < 0
                        && b.right().meta().wideningRank() < 0) {
                    return opCost(ENode.Op.STR_ADD) + treeCost(b.left()) + treeCost(b.right());
                }
            }
            if (expr instanceof HirExpr.DirectBabbleCall c
                    && isAlgebraicUnaryBabbleEligible(c, module)) {
                return opCost(ENode.Op.CALL) + treeCost(c.args().get(0));
            }
            if (expr instanceof HirExpr.JavaMethodCall c
                    && isAlgebraicUnaryJavaEligible(c, module)) {
                return opCost(ENode.Op.CALL)
                        + treeCost(c.target().isStatic() ? c.args().get(0) : c.receiver());
            }
            return 1;
        }

        Plan extractPlan(int rawId, Map<Integer, Plan> memo) {
            int id = graph.find(rawId);
            Plan cached = memo.get(id);
            if (cached != null) {
                return cached;
            }
            ENode c = graph.constantOf(id);
            if (c != null) {
                Plan p = new Plan(0, c, List.of());
                memo.put(id, p);
                return p;
            }
            Plan best = null;
            for (ENode node : graph.nodesIn(id)) {
                int arity = node.arity();
                if (arity == 0) {
                    Plan p = new Plan(opCost(node.op()), node, List.of());
                    if (isBetter(p, best)) {
                        best = p;
                    }
                    continue;
                }
                List<Plan> kids = new java.util.ArrayList<>(arity);
                int sum = opCost(node.op());
                boolean ok = true;
                for (int i = 0; i < arity; i++) {
                    Plan kp = extractPlan(node.child(i), memo);
                    if (kp == null) {
                        ok = false;
                        break;
                    }
                    kids.add(kp);
                    sum += kp.cost;
                }
                if (ok) {
                    Plan p = new Plan(sum, node, kids);
                    if (isBetter(p, best)) {
                        best = p;
                    }
                }
            }
            memo.put(id, best);
            return best;
        }

        private boolean isBetter(Plan cand, Plan prev) {
            if (prev == null) {
                return true;
            }
            if (cand.cost != prev.cost) {
                return cand.cost < prev.cost;
            }
            if (cand.node.isConst() != prev.node.isConst()) {
                return cand.node.isConst();
            }
            if (cand.children.size() == 2 && prev.children.size() == 2) {
                boolean candCR =
                        cand.children.get(1).node.isConst() && !cand.children.get(0).node.isConst();
                boolean prevCR =
                        prev.children.get(1).node.isConst() && !prev.children.get(0).node.isConst();
                if (candCR != prevCR) {
                    return candCR;
                }
            }
            return false;
        }

        HirExpr rebuild(Plan plan, ExprMeta rootMeta) {
            ENode n = plan.node;
            return switch (n.op()) {
                case CONST -> {
                    boolean isStr = n.literal() instanceof String;
                    ExprMeta m =
                            isStr
                                    ? new ExprMeta(
                                            rootMeta.line(),
                                            PrimitiveKind.NONE,
                                            -1,
                                            null,
                                            rootMeta.effects(),
                                            true,
                                            true)
                                    : rootMeta.withKind(n.kind()).withWideningRank(-1);
                    yield new HirExpr.Const(n.literal(), m);
                }
                case OPAQUE -> leaves.get(n.symbol());
                case NOT, NEG, BIT_NOT -> {
                    HirExpr op = rebuild(plan.children.get(0), rootMeta.withoutBounds());
                    HirExpr.UnaryOp uop =
                            switch (n.op()) {
                                case NOT -> HirExpr.UnaryOp.NOT;
                                case NEG -> HirExpr.UnaryOp.NEGATE;
                                case BIT_NOT -> HirExpr.UnaryOp.BIT_NOT;
                                default -> throw new IllegalStateException();
                            };
                    yield new HirExpr.Unary(
                            uop, op, "", rootMeta.withKind(n.kind()).withWideningRank(-1));
                }
                case ADD,
                        SUB,
                        MUL,
                        FLOOR_DIV,
                        MOD,
                        BIT_AND,
                        BIT_OR,
                        BIT_XOR,
                        SHL,
                        SHR,
                        USHR,
                        EQ,
                        NEQ,
                        LT,
                        LTE,
                        GT,
                        GTE -> {
                    ExprMeta childMeta = rootMeta.withoutBounds();
                    HirExpr l = rebuild(plan.children.get(0), childMeta);
                    HirExpr r = rebuild(plan.children.get(1), childMeta);
                    yield new HirExpr.Binary(
                            toHirBinaryOp(n.op()),
                            l,
                            r,
                            "",
                            "",
                            rootMeta.withKind(n.kind()).withWideningRank(-1));
                }
                case STR_ADD -> {
                    ExprMeta childMeta = rootMeta.withoutBounds();
                    HirExpr l = rebuild(plan.children.get(0), childMeta);
                    HirExpr r = rebuild(plan.children.get(1), childMeta);
                    ExprMeta sm =
                            new ExprMeta(
                                    rootMeta.line(),
                                    PrimitiveKind.NONE,
                                    -1,
                                    null,
                                    rootMeta.effects(),
                                    true,
                                    true);
                    yield new HirExpr.Binary(HirExpr.BinaryOp.ADD, l, r, "", "", sm);
                }
                case CALL -> {
                    HirExpr tmpl = callTemplates.get(n.symbol());
                    HirExpr arg = rebuild(plan.children.get(0), rootMeta.withoutBounds());
                    if (tmpl instanceof HirExpr.DirectBabbleCall dc) {
                        yield new HirExpr.DirectBabbleCall(
                                dc.callee(),
                                dc.targetFunctionId(),
                                dc.externalTarget(),
                                List.of(arg),
                                dc.binding(),
                                dc.meta());
                    }
                    HirExpr.JavaMethodCall jc = (HirExpr.JavaMethodCall) tmpl;
                    if (jc.target().isStatic()) {
                        yield new HirExpr.JavaMethodCall(
                                jc.receiver(),
                                jc.receiverText(),
                                jc.selectorLine(),
                                jc.pureStaticReceiver(),
                                jc.target(),
                                List.of(arg),
                                jc.meta());
                    }
                    yield new HirExpr.JavaMethodCall(
                            arg,
                            jc.receiverText(),
                            jc.selectorLine(),
                            jc.pureStaticReceiver(),
                            jc.target(),
                            jc.args(),
                            jc.meta());
                }
                default -> throw new IllegalStateException("Unexpected extracted op: " + n.op());
            };
        }
    }
}
