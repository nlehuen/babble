package org.babblelang.analysis.effects;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.effects.AliasHeapModel.NodeId;
import org.babblelang.analysis.effects.AliasHeapModel.ValueRef;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.CoreCollectionSpec;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.ThrowSite;
import org.babblelang.analysis.model.ThrowSite.ThrowReason;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.BindingInfo;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedPattern;

/**
 * Flow-sensitive structured {@code nothrow} guard narrowing, invalidation, and {@link ThrowSite}
 * detail formatting ({@code BIP096-D8}, {@code BIP096-D11}).
 */
final class NothrowGuardAnalysis {
    private NothrowGuardAnalysis() {}

    record MatchArmGuardInfo(Set<BindingId> nonZeroBindings, TypedExpr guardExpr) {}

    static boolean isProvenNonZero(CoreEffectAnalyzer w, TypedExpr expr) {
        if (expr == null) {
            return false;
        }
        Long c = constantIntValue(expr);
        if (c != null && c != 0L) {
            return true;
        }
        Type eff = w.effectiveType(expr);
        IntBounds bounds = eff != null ? Type.effectiveIntBounds(eff) : null;
        if (bounds != null && bounds.isNonZero()) {
            return true;
        }
        BindingId id = trackableBinding(w, expr);
        return id != null && w.flow.nonZeroBindings.contains(id);
    }

    static boolean isProvenNonNegative(CoreEffectAnalyzer w, TypedExpr expr) {
        if (expr == null) {
            return false;
        }
        Long c = constantIntValue(expr);
        if (c != null && c >= 0L) {
            return true;
        }
        Type eff = w.effectiveType(expr);
        IntBounds bounds = eff != null ? Type.effectiveIntBounds(eff) : null;
        if (bounds != null && bounds.isNonNegative()) {
            return true;
        }
        if (isNonNegativeSizeExpr(w, expr)) {
            return true;
        }
        BindingId id = trackableBinding(w, expr);
        return id != null && w.flow.nonNegativeBindings.contains(id);
    }

    static boolean isStaticAxisInBounds(CoreEffectAnalyzer w, TypedExpr idxExpr, long ext) {
        if (ext <= 0L || idxExpr == null) {
            return false;
        }
        Long c = constantIntValue(idxExpr);
        if (c != null) {
            return c >= 0L && c < ext;
        }
        Type eff = w.effectiveType(idxExpr);
        IntBounds ib = eff != null ? Type.effectiveIntBounds(eff) : null;
        return ib != null && ib.min() >= 0L && ib.max() < ext;
    }

    static boolean isProvenInBounds(CoreEffectAnalyzer w, TypedExpr recvExpr, TypedExpr idxExpr) {
        if (recvExpr == null || idxExpr == null) {
            return false;
        }
        Type recvType = w.effectiveType(recvExpr);
        Type base = recvType != null ? Type.withoutNull(recvType) : null;
        org.babblelang.analysis.model.TensorShape shape =
                base instanceof Type.Array arr
                        ? arr.shape()
                        : base instanceof Type.Slice sl ? sl.shape() : null;
        if (shape != null && shape.isFixedRank() && shape.fixedRank() == 1) {
            var ext =
                    org.babblelang.analysis.types.DimAlgebra.tryConstEval(
                            ((org.babblelang.analysis.model.TensorShape.ShapeItem.Axis)
                                            shape.items().getFirst())
                                    .dim());
            if (ext.isPresent() && isStaticAxisInBounds(w, idxExpr, ext.getAsLong())) {
                return true;
            }
        }
        BindingId containerId = trackableContainerBinding(w, recvExpr);
        if (containerId == null) {
            return false;
        }
        BindingId idxId = trackableBinding(w, idxExpr);
        if (idxId != null) {
            Set<BindingId> containers = w.flow.inBoundsOf.get(idxId);
            if (containers != null && containers.contains(containerId)) {
                return true;
            }
        }
        if (w.flow.nonEmptyContainers.contains(containerId)) {
            Long c = constantIntValue(idxExpr);
            if (c != null && c == 0L) {
                return true;
            }
            BindingId minusOneContainer = containerOfSizeMinusOneExpr(w, idxExpr);
            if (containerId.equals(minusOneContainer)) {
                return true;
            }
        }
        return false;
    }

    static boolean hasSafeNullOrChecked(TypedExpr call, List<TypedExpr.CallArg> args) {
        if (args != null) {
            for (TypedExpr.CallArg arg : args) {
                if (arg.isSpread() || arg.checkedType() != null) {
                    return true;
                }
            }
        }
        if (call instanceof TypedExpr.CallMethod cm) {
            return cm.safeNull() || cm.calleeCheckedType() != null;
        }
        if (call instanceof TypedExpr.InvokeValue iv) {
            if (iv.checkedType() != null || iv.calleeCheckedType() != null) {
                return true;
            }
            TypedExpr callee = unwrapTypeApply(iv.calleeExpr());
            if (callee instanceof TypedExpr.BoundMethod bm) {
                return bm.safeNull() || bm.checkedType() != null;
            }
            if (callee instanceof TypedExpr.FieldRead fr) {
                return fr.safeNull() || fr.checkedType() != null;
            }
        }
        if (call instanceof TypedExpr.CallBabble cb) {
            TypedExpr callee = unwrapTypeApply(cb.calleeExpr());
            if (callee instanceof TypedExpr.BoundMethod bm) {
                return bm.safeNull() || bm.checkedType() != null;
            }
            if (callee instanceof TypedExpr.FieldRead fr) {
                return fr.safeNull() || fr.checkedType() != null;
            }
        }
        return false;
    }

    static void applyConditionGuards(CoreEffectAnalyzer w, TypedExpr cond, boolean negated) {
        TypedExpr unwrapped = unwrapParenBlock(cond);
        if (unwrapped == null) {
            return;
        }
        switch (unwrapped) {
            case TypedExpr.UnaryOp u
                    when u.op() == TypedExpr.UnaryKind.NOT && u.methodDispatch() == null ->
                    applyConditionGuards(w, u.operand(), !negated);
            case TypedExpr.BooleanOp b -> {
                if (b.isAnd() && !negated) {
                    applyConditionGuards(w, b.left(), false);
                    applyConditionGuards(w, b.right(), false);
                } else if (!b.isAnd() && negated) {
                    applyConditionGuards(w, b.left(), true);
                    applyConditionGuards(w, b.right(), true);
                }
            }
            case TypedExpr.In inExpr -> {
                boolean effNeg = negated ^ inExpr.negated();
                if (!effNeg) {
                    BindingId idxId = trackableBinding(w, inExpr.left());
                    BindingId containerId = rangeZeroToSizeContainer(w, inExpr.right());
                    if (idxId != null && containerId != null) {
                        w.flow.nonNegativeBindings.add(idxId);
                        addInBounds(w, idxId, containerId);
                    }
                }
            }
            case TypedExpr.BinaryOp bo -> applyBinaryComparisonGuards(w, bo, negated);
            default -> {
                if (negated) {
                    BindingId emptyContainer = containerOfIsEmptyExpr(w, unwrapped);
                    if (emptyContainer != null) {
                        w.flow.nonEmptyContainers.add(emptyContainer);
                    }
                }
            }
        }
    }

    private static void applyBinaryComparisonGuards(
            CoreEffectAnalyzer w, TypedExpr.BinaryOp bo, boolean negated) {
        String op = effectiveCmpOp(bo.op(), negated);
        if (op == null) {
            return;
        }
        Type lt = w.effectiveType(bo.left());
        Type rt = w.effectiveType(bo.right());
        if (!Type.isIntegralScalar(lt) || !Type.isIntegralScalar(rt)) {
            return;
        }
        Long rightConst = constantIntValue(bo.right());
        if (rightConst != null) {
            applyConstRightComparison(w, bo.left(), op, rightConst);
            return;
        }
        Long leftConst = constantIntValue(bo.left());
        if (leftConst != null) {
            applyConstRightComparison(w, bo.right(), flipComparison(op), leftConst);
            return;
        }
        applySymbolicComparison(w, bo.left(), op, bo.right());
        applySymbolicComparison(w, bo.right(), flipComparison(op), bo.left());
    }

    private static void applyConstRightComparison(
            CoreEffectAnalyzer w, TypedExpr lhs, String op, long k) {
        BindingId containerSize = containerOfSizeExpr(w, lhs);
        if (containerSize != null) {
            boolean nonEmpty =
                    switch (op) {
                        case ">" -> k >= 0L;
                        case ">=" -> k >= 1L;
                        case "!=" -> k == 0L;
                        case "==" -> k >= 1L;
                        default -> false;
                    };
            if (nonEmpty) {
                w.flow.nonEmptyContainers.add(containerSize);
            }
        }
        BindingId id = trackableBinding(w, lhs);
        if (id == null) {
            return;
        }
        boolean nonZero =
                switch (op) {
                    case "!=" -> k == 0L;
                    case ">" -> k >= 0L;
                    case ">=" -> k >= 1L;
                    case "<" -> k <= 0L;
                    case "<=" -> k <= -1L;
                    case "==" -> k != 0L;
                    default -> false;
                };
        boolean nonNeg =
                switch (op) {
                    case ">=" -> k >= 0L;
                    case ">" -> k >= -1L;
                    case "==" -> k >= 0L;
                    default -> false;
                };
        if (nonZero) {
            w.flow.nonZeroBindings.add(id);
        }
        if (nonNeg) {
            addNonNegativeAndPromote(w, id);
        }
    }

    private static void applySymbolicComparison(
            CoreEffectAnalyzer w, TypedExpr lhs, String op, TypedExpr rhs) {
        BindingId idxId = trackableBinding(w, lhs);
        if (idxId == null) {
            return;
        }
        BindingId containerId = null;
        if ("<".equals(op)) {
            containerId = containerOfSizeExpr(w, rhs);
        } else if ("<=".equals(op)) {
            containerId = containerOfSizeMinusOneExpr(w, rhs);
        }
        if (containerId != null) {
            addUpperBound(w, idxId, containerId);
            if (isProvenNonNegative(w, lhs)) {
                addInBounds(w, idxId, containerId);
            }
        }
    }

    static BindingId countedIndexLoopContainer(CoreEffectAnalyzer w, TypedExpr.For ctx) {
        if (ctx == null || ctx.binding() == null) {
            return null;
        }
        if (ctx.protocol() != TypedExpr.ForProtocol.RANGE
                && ctx.protocol() != TypedExpr.ForProtocol.ITERABLE) {
            return null;
        }
        TypedExpr.TypedCountedRange cr = ctx.countedRange();
        if (cr != null) {
            if (cr.descending()) {
                return null;
            }
            if (cr.step() != null) {
                Long step = constantIntValue(cr.step());
                if (step == null || step <= 0L) {
                    return null;
                }
            }
            Long startVal = constantIntValue(cr.start());
            if (startVal == null || startVal < 0L) {
                return null;
            }
            return cr.inclusive()
                    ? containerOfSizeMinusOneExpr(w, cr.end())
                    : containerOfSizeExpr(w, cr.end());
        }
        TypedExpr cur = unwrapParenBlock(ctx.iterable());
        while (cur instanceof TypedExpr.CallJava cj
                && cj.hasReceiverSelector()
                && !cj.safeNull()
                && cj.receiver() != null
                && cj.member() != null
                && "step".equals(cj.member().name())
                && cj.args().size() == 1
                && !cj.args().get(0).isSpread()) {
            Long step = constantIntValue(cj.args().get(0).expr());
            if (step == null || step <= 0L) {
                return null;
            }
            cur = unwrapParenBlock(cj.receiver());
        }
        if (cur instanceof TypedExpr.RangeExpr re) {
            return rangeZeroToSizeContainer(w, re);
        }
        return null;
    }

    static void seedForLoopIndex(
            CoreEffectAnalyzer w, BindingId loopBinding, BindingId containerId) {
        if (loopBinding != null && containerId != null) {
            w.flow.nonNegativeBindings.add(loopBinding);
            addInBounds(w, loopBinding, containerId);
        }
    }

    static void prepareMatchArmGuards(CoreEffectAnalyzer w, TypedExpr.Match m) {
        if (m == null) {
            return;
        }
        BindingId scrutId = trackableBinding(w, m.scrutinee());
        boolean zeroCoveredByEarlierArm = false;
        for (TypedExpr.TypedMatchArm arm : m.arms()) {
            Set<BindingId> armNonZero = new HashSet<>();
            if (scrutId != null
                    && (zeroCoveredByEarlierArm || patternExcludesZero(arm.pattern()))) {
                armNonZero.add(scrutId);
            }
            if (zeroCoveredByEarlierArm
                    && arm.pattern() instanceof TypedPattern.Bind bind
                    && bind.nested() == null
                    && bind.binding() != null) {
                armNonZero.add(bind.binding());
            }
            if (!armNonZero.isEmpty() || arm.guard() != null) {
                w.matchArmGuards.put(
                        arm.body(),
                        new MatchArmGuardInfo(
                                armNonZero.isEmpty() ? Set.of() : Set.copyOf(armNonZero),
                                arm.guard()));
            }
            if (arm.guard() == null && patternCoversZero(arm.pattern())) {
                zeroCoveredByEarlierArm = true;
            }
        }
        if (m.elseArm() != null && zeroCoveredByEarlierArm) {
            Set<BindingId> elseNonZero = new HashSet<>();
            if (scrutId != null) {
                elseNonZero.add(scrutId);
            }
            if (m.elseArm().binding() != null) {
                elseNonZero.add(m.elseArm().binding());
            }
            if (!elseNonZero.isEmpty()) {
                w.matchArmGuards.put(
                        m.elseArm().body(), new MatchArmGuardInfo(Set.copyOf(elseNonZero), null));
            }
        }
    }

    static void cleanupMatchArmGuards(CoreEffectAnalyzer w, TypedExpr.Match m) {
        if (m == null) {
            return;
        }
        for (TypedExpr.TypedMatchArm arm : m.arms()) {
            w.matchArmGuards.remove(arm.body());
        }
        if (m.elseArm() != null) {
            w.matchArmGuards.remove(m.elseArm().body());
        }
    }

    static void applyPendingMatchArmGuard(CoreEffectAnalyzer w, TypedExpr expr) {
        if (expr == null || w.matchArmGuards.isEmpty()) {
            return;
        }
        MatchArmGuardInfo info = w.matchArmGuards.remove(expr);
        if (info == null) {
            return;
        }
        if (!info.nonZeroBindings().isEmpty()) {
            w.flow.nonZeroBindings.addAll(info.nonZeroBindings());
        }
        if (info.guardExpr() != null) {
            applyConditionGuards(w, info.guardExpr(), false);
        }
    }

    static boolean isNonViewListExpr(CoreEffectAnalyzer w, TypedExpr expr) {
        return ConcreteCollectionNothrow.defaultCollectionKindOf(w, expr)
                == CoreCollectionSpec.LIST;
    }

    static void onBindingAssigned(CoreEffectAnalyzer w, BindingId id) {
        if (id == null) {
            return;
        }
        w.flow.nonZeroBindings.remove(id);
        w.flow.nonNegativeBindings.remove(id);
        w.flow.nonEmptyContainers.remove(id);
        w.flow.defaultCollections.remove(id);
        w.flow.sizeAliasOf.remove(id);
        removeContainerFromValueMap(w.flow.sizeAliasOf, id);
        w.flow.inBoundsOf.remove(id);
        w.flow.upperBoundOf.remove(id);
        removeContainerFromBoundMap(w.flow.inBoundsOf, id);
        removeContainerFromBoundMap(w.flow.upperBoundOf, id);
    }

    static void onVarAssigned(
            CoreEffectAnalyzer w, BindingId id, BindingInfo info, TypedExpr plainRhs) {
        if (id == null) {
            return;
        }
        boolean trackable =
                info != null
                        && !info.isCaptured()
                        && !info.isFileScope()
                        && !info.isStaticBodyScope()
                        && !info.isClassOrInterfaceBodyScope()
                        && !info.isMemberOrStaticDef();
        boolean nonZero = trackable && plainRhs != null && isProvenNonZero(w, plainRhs);
        boolean nonNeg = trackable && plainRhs != null && isProvenNonNegative(w, plainRhs);
        CoreCollectionSpec defCol =
                trackable && plainRhs != null
                        ? ConcreteCollectionNothrow.defaultCollectionKindOf(w, plainRhs)
                        : null;
        BindingId sizeCont =
                trackable && plainRhs != null ? containerOfSizeExpr(w, plainRhs) : null;
        onBindingAssigned(w, id);
        if (nonZero) {
            w.flow.nonZeroBindings.add(id);
        }
        if (nonNeg || sizeCont != null) {
            addNonNegativeAndPromote(w, id);
        }
        if (defCol != null) {
            w.flow.defaultCollections.put(id, defCol);
        }
        if (sizeCont != null && !sizeCont.equals(id)) {
            w.flow.sizeAliasOf.put(id, sizeCont);
        }
    }

    static void onListMutated(CoreEffectAnalyzer w, ValueRef recvRef, TypedExpr recvExpr) {
        BindingId directId = trackableContainerBinding(w, recvExpr);
        Set<NodeId> targetNodes =
                recvRef != null && !recvRef.isEmpty() ? recvRef.nodes() : Set.of();
        boolean unknownTarget =
                recvRef == null
                        || recvRef.isEmpty()
                        || recvRef.nodes().contains(NodeId.External.INSTANCE)
                        || targetNodes.isEmpty();

        Set<BindingId> evicted = new HashSet<>();
        collectMatchingListContainers(
                w, w.flow.nonEmptyContainers, directId, targetNodes, unknownTarget, evicted);
        collectMatchingListContainers(
                w, w.flow.sizeAliasOf.values(), directId, targetNodes, unknownTarget, evicted);
        for (Set<BindingId> cs : w.flow.inBoundsOf.values()) {
            collectMatchingListContainers(w, cs, directId, targetNodes, unknownTarget, evicted);
        }
        for (Set<BindingId> cs : w.flow.upperBoundOf.values()) {
            collectMatchingListContainers(w, cs, directId, targetNodes, unknownTarget, evicted);
        }
        for (BindingId id : evicted) {
            w.flow.nonEmptyContainers.remove(id);
            removeContainerFromValueMap(w.flow.sizeAliasOf, id);
            removeContainerFromBoundMap(w.flow.inBoundsOf, id);
            removeContainerFromBoundMap(w.flow.upperBoundOf, id);
        }
    }

    static void onExternalOrUnknownMutation(CoreEffectAnalyzer w) {
        Set<BindingId> evicted = new HashSet<>();
        for (BindingId c : w.flow.nonEmptyContainers) {
            if (isMutableTrackedList(w, c)) {
                evicted.add(c);
            }
        }
        for (BindingId c : w.flow.sizeAliasOf.values()) {
            if (isMutableTrackedList(w, c)) {
                evicted.add(c);
            }
        }
        for (Set<BindingId> cs : w.flow.inBoundsOf.values()) {
            for (BindingId c : cs) {
                if (isMutableTrackedList(w, c)) {
                    evicted.add(c);
                }
            }
        }
        for (Set<BindingId> cs : w.flow.upperBoundOf.values()) {
            for (BindingId c : cs) {
                if (isMutableTrackedList(w, c)) {
                    evicted.add(c);
                }
            }
        }
        for (BindingId id : evicted) {
            w.flow.nonEmptyContainers.remove(id);
            removeContainerFromValueMap(w.flow.sizeAliasOf, id);
            removeContainerFromBoundMap(w.flow.inBoundsOf, id);
            removeContainerFromBoundMap(w.flow.upperBoundOf, id);
        }
    }

    static String divisorDetail(TypedExpr divisor) {
        TypedExpr inner = unwrapWiden(divisor);
        if (inner instanceof TypedExpr.VarRef vr && vr.name() != null) {
            return vr.name();
        }
        Long c = constantIntValue(inner);
        if (c != null && c == 0L) {
            return "0";
        }
        return "";
    }

    static String memberDetail(CoreEffectAnalyzer w, TypedExpr recv, String methodName) {
        String recvLabel = null;
        if (recv instanceof TypedExpr.VarRef vr && vr.name() != null) {
            recvLabel = vr.name();
        } else if (recv != null) {
            String l = w.tree.exprLabel(recv);
            if (l != null && !l.isEmpty() && !l.contains(" ")) {
                recvLabel = l;
            }
        }
        if (methodName == null || methodName.isEmpty()) {
            return recvLabel != null ? recvLabel : "";
        }
        return recvLabel != null ? recvLabel + "." + methodName : methodName;
    }

    static ThrowSite fallbackCallThrowSite(
            CoreEffectAnalyzer w, TypedExpr expr, boolean isOpaqueCallback) {
        String label = simpleCallName(w, expr);
        if (isOpaqueCallback) {
            return new ThrowSite(expr.span(), ThrowReason.OPAQUE_CALLBACK, label);
        }
        if (expr instanceof TypedExpr.CallJava || expr instanceof TypedExpr.JavaFieldRead) {
            return new ThrowSite(expr.span(), ThrowReason.JAVA_CALL, label);
        }
        return new ThrowSite(expr.span(), ThrowReason.CALLEE, label);
    }

    static String simpleCallName(CoreEffectAnalyzer w, TypedExpr expr) {
        if (expr == null) {
            return "";
        }
        if (expr instanceof TypedExpr.CallMethod cm && cm.methodName() != null) {
            return cm.methodName();
        }
        if (expr instanceof TypedExpr.CallCollection cc && cc.methodName() != null) {
            return cc.methodName();
        }
        if (expr instanceof TypedExpr.CallJava cj && cj.member() != null) {
            return cj.member().isConstructor()
                    ? cj.member().owner().getSimpleName()
                    : cj.member().name();
        }
        if (expr instanceof TypedExpr.CallSuper cs && cs.methodName() != null) {
            return cs.methodName();
        }
        if (expr instanceof TypedExpr.CallBabble cb) {
            String m = selectorMemberName(unwrapTypeApply(cb.calleeExpr()));
            if (m != null) {
                return m;
            }
            if (cb.calleeExpr() instanceof TypedExpr.VarRef vr && vr.name() != null) {
                return vr.name();
            }
        }
        if (expr instanceof TypedExpr.InvokeValue iv) {
            String m = selectorMemberName(unwrapTypeApply(iv.calleeExpr()));
            if (m != null) {
                return m;
            }
            if (iv.calleeExpr() instanceof TypedExpr.VarRef vr && vr.name() != null) {
                return vr.name();
            }
        }
        if (expr instanceof TypedExpr.SeqOp so && so.plan() != null) {
            return switch (so.plan().kind()) {
                case OP_AT -> "at";
                case OP_SET -> "set";
                case META_SIZE -> "size";
                case META_RANK -> "rank";
                case META_DIM -> "dim";
                case META_SHAPE -> "shape";
                case META_IS_CONTIGUOUS -> "isContiguous";
                case VIEW_SLICE -> "slice";
                case VIEW_SLICE_MUT -> "sliceMut";
                case VIEW_AS_SLICE -> "asSlice";
                case VIEW_AS_SLICE_MUT -> "asSliceMut";
                case OP_COPY_TO -> "copyTo";
                case OP_COPY_OF -> "copyOf";
                case OP_TO_ARRAY -> "toArray";
                case OP_FILL -> "fill";
                default -> so.plan().kind().name().toLowerCase(java.util.Locale.ROOT);
            };
        }
        if (expr instanceof TypedExpr.NewBabble nb && nb.typeDescriptor() != null) {
            return nb.typeDescriptor().name;
        }
        String l = w.tree.exprLabel(expr);
        if (l != null && !l.isEmpty() && l.length() <= 40 && !l.contains("\n")) {
            return l;
        }
        return "";
    }

    // ---------------------------------------------------------------- internals

    private static void addNonNegativeAndPromote(CoreEffectAnalyzer w, BindingId id) {
        w.flow.nonNegativeBindings.add(id);
        Set<BindingId> uppers = w.flow.upperBoundOf.get(id);
        if (uppers != null && !uppers.isEmpty()) {
            for (BindingId c : uppers) {
                addInBounds(w, id, c);
            }
        }
    }

    private static void addInBounds(CoreEffectAnalyzer w, BindingId idxId, BindingId containerId) {
        w.flow.inBoundsOf.computeIfAbsent(idxId, k -> new HashSet<>()).add(containerId);
    }

    private static void addUpperBound(
            CoreEffectAnalyzer w, BindingId idxId, BindingId containerId) {
        w.flow.upperBoundOf.computeIfAbsent(idxId, k -> new HashSet<>()).add(containerId);
    }

    private static void removeContainerFromBoundMap(
            Map<BindingId, Set<BindingId>> map, BindingId containerId) {
        if (map.isEmpty()) {
            return;
        }
        var it = map.entrySet().iterator();
        while (it.hasNext()) {
            Set<BindingId> cs = it.next().getValue();
            cs.remove(containerId);
            if (cs.isEmpty()) {
                it.remove();
            }
        }
    }

    private static void removeContainerFromValueMap(
            Map<BindingId, BindingId> map, BindingId containerId) {
        if (map.isEmpty()) {
            return;
        }
        map.values().removeIf(containerId::equals);
    }

    private static void collectMatchingListContainers(
            CoreEffectAnalyzer w,
            Iterable<BindingId> candidates,
            BindingId directId,
            Set<NodeId> targetNodes,
            boolean unknownTarget,
            Set<BindingId> out) {
        for (BindingId c : candidates) {
            if (!isListBinding(w, c)) {
                continue;
            }
            if (c.equals(directId)) {
                out.add(c);
                continue;
            }
            if (!isMutableTrackedList(w, c)) {
                continue;
            }
            if (unknownTarget) {
                out.add(c);
                continue;
            }
            ValueRef ref = w.flow.env.get(c);
            if (ref == null || ref.isEmpty() || ref.nodes().contains(NodeId.External.INSTANCE)) {
                out.add(c);
                continue;
            }
            for (NodeId n : ref.nodes()) {
                if (targetNodes.contains(n)) {
                    out.add(c);
                    break;
                }
            }
        }
    }

    private static boolean isMutableTrackedList(CoreEffectAnalyzer w, BindingId id) {
        if (!isListBinding(w, id)) {
            return false;
        }
        Capability cap = w.flow.bindingCap(id);
        return cap == null || cap != Capability.CONST_SHARED;
    }

    private static boolean isListBinding(CoreEffectAnalyzer w, BindingId id) {
        BindingInfo info = w.tree.bindingInfo(id);
        return info != null && isListType(info.type());
    }

    static BindingId trackableBinding(CoreEffectAnalyzer w, TypedExpr expr) {
        TypedExpr inner = unwrapWiden(expr);
        if (!(inner instanceof TypedExpr.VarRef vr)) {
            return null;
        }
        if (vr.binding() == null
                || (vr.refKind() != TypedExpr.VarRefKind.LOCAL
                        && vr.refKind() != TypedExpr.VarRefKind.PARAM)
                || vr.resolvesToFileScope()
                || vr.checkedType() != null) {
            return null;
        }
        BindingInfo info = w.tree.bindingInfo(vr.binding());
        if (info == null
                || info.isCaptured()
                || info.isFileScope()
                || info.isStaticBodyScope()
                || info.isClassOrInterfaceBodyScope()
                || info.isMemberOrStaticDef()) {
            return null;
        }
        return vr.binding();
    }

    private static BindingId trackableContainerBinding(CoreEffectAnalyzer w, TypedExpr expr) {
        TypedExpr inner = unwrapParenBlock(expr);
        if (!(inner instanceof TypedExpr.VarRef vr)) {
            return null;
        }
        BindingId id = trackableBinding(w, vr);
        if (id == null) {
            return null;
        }
        Type t = Type.withoutNull(w.effectiveType(vr));
        if (t instanceof Type.Array
                || t instanceof Type.Slice
                || t == Type.STRING
                || isListType(t)) {
            return id;
        }
        return null;
    }

    private static boolean isListType(Type type) {
        Type t = Type.withoutNull(type);
        return (t instanceof JavaInstanceType ji && List.class.isAssignableFrom(ji.type()))
                || (t instanceof Type.CoreCollection cc && "list".equals(cc.kind()));
    }

    private static boolean isNonNegativeSizeExpr(CoreEffectAnalyzer w, TypedExpr expr) {
        TypedExpr e = unwrapWiden(expr);
        if (e instanceof TypedExpr.CallCollection cc
                && "size".equals(cc.methodName())
                && !cc.safeNull()
                && cc.args().isEmpty()
                && cc.calleeCheckedType() == null) {
            return ConcreteCollectionNothrow.defaultCollectionKindOf(w, cc.receiver()) != null;
        }
        if (e instanceof TypedExpr.CallJava cj
                && cj.receiver() != null
                && cj.member() != null
                && "length".equals(cj.member().name())
                && !cj.safeNull()
                && cj.args().isEmpty()
                && cj.checkedType() == null
                && Type.withoutNull(w.effectiveType(cj.receiver())) == Type.STRING
                && !Type.containsNull(w.effectiveType(cj.receiver()))) {
            return true;
        }
        TypedExpr recv = null;
        String m = null;
        if (e instanceof TypedExpr.CallMethod cm
                && !cm.safeNull()
                && cm.args().isEmpty()
                && cm.calleeCheckedType() == null
                && TypedExpr.checkedTypeOf(cm) == null) {
            recv = cm.receiver();
            m = cm.methodName();
        } else if (e instanceof TypedExpr.InvokeValue iv
                && iv.args().isEmpty()
                && !hasSafeNullOrChecked(iv, iv.args())) {
            TypedExpr callee = unwrapTypeApply(iv.calleeExpr());
            recv = selectorReceiver(callee);
            m = selectorMemberName(callee);
        } else if (e instanceof TypedExpr.CallBabble cb
                && cb.args().isEmpty()
                && !hasSafeNullOrChecked(cb, cb.args())) {
            TypedExpr callee = unwrapTypeApply(cb.calleeExpr());
            recv = selectorReceiver(callee);
            m = selectorMemberName(callee);
        }
        if (recv != null && ("size".equals(m) || "length".equals(m))) {
            Type rt = w.effectiveType(recv);
            if (rt == null || Type.containsNull(rt)) {
                return false;
            }
            return rt instanceof Type.Array
                    || rt instanceof Type.Slice
                    || rt instanceof org.babblelang.analysis.model.TupleType
                    || rt instanceof Type.FlagSet
                    || ("size".equals(m) && isNonViewListExpr(w, recv));
        }
        return false;
    }

    private static BindingId containerOfSizeExpr(CoreEffectAnalyzer w, TypedExpr expr) {
        TypedExpr e = unwrapWiden(expr);
        BindingId aliasId = trackableBinding(w, e);
        if (aliasId != null) {
            return w.flow.sizeAliasOf.get(aliasId);
        }
        if (e instanceof TypedExpr.CallCollection cc
                && cc.receiverKind() == TypedExpr.CollectionReceiverKind.LIST
                && "size".equals(cc.methodName())
                && !cc.safeNull()
                && cc.args().isEmpty()
                && cc.calleeCheckedType() == null
                && isNonViewListExpr(w, cc.receiver())) {
            return trackableContainerBinding(w, cc.receiver());
        }
        if (e instanceof TypedExpr.CallJava cj
                && cj.receiver() != null
                && cj.member() != null
                && "length".equals(cj.member().name())
                && !cj.safeNull()
                && cj.args().isEmpty()
                && cj.checkedType() == null
                && Type.withoutNull(w.effectiveType(cj.receiver())) == Type.STRING) {
            return trackableContainerBinding(w, cj.receiver());
        }
        if (e instanceof TypedExpr.SeqOp so
                && so.plan() != null
                && so.plan().kind() == org.babblelang.analysis.model.SeqCallPlan.OpKind.META_SIZE
                && so.receiver() != null) {
            Type rt = Type.withoutNull(w.effectiveType(so.receiver()));
            if ((rt instanceof Type.Array a && a.isRank1())
                    || (rt instanceof Type.Slice s && s.isRank1())) {
                return trackableContainerBinding(w, so.receiver());
            }
        }
        if (e instanceof TypedExpr.CallMethod cm
                && cm.receiver() != null
                && "size".equals(cm.methodName())
                && !cm.safeNull()
                && cm.args().isEmpty()
                && cm.calleeCheckedType() == null) {
            Type rt = Type.withoutNull(w.effectiveType(cm.receiver()));
            if (rt instanceof Type.Array
                    || rt instanceof Type.Slice
                    || (isListType(rt) && isNonViewListExpr(w, cm.receiver()))) {
                return trackableContainerBinding(w, cm.receiver());
            }
        }
        if (e instanceof TypedExpr.InvokeValue iv
                && iv.args().isEmpty()
                && !hasSafeNullOrChecked(iv, iv.args())) {
            TypedExpr callee = unwrapTypeApply(iv.calleeExpr());
            TypedExpr recv = selectorReceiver(callee);
            String m = selectorMemberName(callee);
            if (recv != null && "size".equals(m)) {
                Type rt = Type.withoutNull(w.effectiveType(recv));
                if (rt instanceof Type.Array
                        || rt instanceof Type.Slice
                        || (isListType(rt) && isNonViewListExpr(w, recv))) {
                    return trackableContainerBinding(w, recv);
                }
            }
        }
        if (e instanceof TypedExpr.CallBabble cb
                && cb.args().isEmpty()
                && !hasSafeNullOrChecked(cb, cb.args())) {
            TypedExpr callee = unwrapTypeApply(cb.calleeExpr());
            TypedExpr recv = selectorReceiver(callee);
            String m = selectorMemberName(callee);
            if (recv != null && "size".equals(m)) {
                Type rt = Type.withoutNull(w.effectiveType(recv));
                if (rt instanceof Type.Array
                        || rt instanceof Type.Slice
                        || (isListType(rt) && isNonViewListExpr(w, recv))) {
                    return trackableContainerBinding(w, recv);
                }
            }
        }
        return null;
    }

    private static BindingId containerOfIsEmptyExpr(CoreEffectAnalyzer w, TypedExpr expr) {
        TypedExpr e = unwrapParenBlock(expr);
        if (e instanceof TypedExpr.CallCollection cc
                && cc.receiverKind() == TypedExpr.CollectionReceiverKind.LIST
                && "isEmpty".equals(cc.methodName())
                && !cc.safeNull()
                && cc.args().isEmpty()
                && cc.calleeCheckedType() == null
                && isNonViewListExpr(w, cc.receiver())) {
            return trackableContainerBinding(w, cc.receiver());
        }
        if (e instanceof TypedExpr.CallJava cj
                && cj.receiver() != null
                && cj.member() != null
                && "isEmpty".equals(cj.member().name())
                && !cj.safeNull()
                && cj.args().isEmpty()
                && cj.checkedType() == null
                && Type.withoutNull(w.effectiveType(cj.receiver())) == Type.STRING) {
            return trackableContainerBinding(w, cj.receiver());
        }
        if (e instanceof TypedExpr.CallMethod cm
                && cm.receiver() != null
                && "isEmpty".equals(cm.methodName())
                && !cm.safeNull()
                && cm.args().isEmpty()
                && cm.calleeCheckedType() == null) {
            Type rt = Type.withoutNull(w.effectiveType(cm.receiver()));
            if (rt instanceof Type.Array
                    || rt instanceof Type.Slice
                    || (isListType(rt) && isNonViewListExpr(w, cm.receiver()))) {
                return trackableContainerBinding(w, cm.receiver());
            }
        }
        if (e instanceof TypedExpr.InvokeValue iv
                && iv.args().isEmpty()
                && !hasSafeNullOrChecked(iv, iv.args())) {
            TypedExpr callee = unwrapTypeApply(iv.calleeExpr());
            TypedExpr recv = selectorReceiver(callee);
            String m = selectorMemberName(callee);
            if (recv != null && "isEmpty".equals(m)) {
                Type rt = Type.withoutNull(w.effectiveType(recv));
                if (rt instanceof Type.Array
                        || rt instanceof Type.Slice
                        || (isListType(rt) && isNonViewListExpr(w, recv))) {
                    return trackableContainerBinding(w, recv);
                }
            }
        }
        return null;
    }

    private static BindingId containerOfSizeMinusOneExpr(CoreEffectAnalyzer w, TypedExpr expr) {
        TypedExpr e = unwrapWiden(expr);
        if (e instanceof TypedExpr.BinaryOp bo && bo.methodDispatch() == null) {
            if ("-".equals(bo.op())) {
                Long c = constantIntValue(bo.right());
                if (c != null && c == 1L) {
                    return containerOfSizeExpr(w, bo.left());
                }
            } else if ("+".equals(bo.op())) {
                Long c = constantIntValue(bo.right());
                if (c != null && c == -1L) {
                    return containerOfSizeExpr(w, bo.left());
                }
            }
        }
        return null;
    }

    private static BindingId rangeZeroToSizeContainer(CoreEffectAnalyzer w, TypedExpr expr) {
        TypedExpr inner = unwrapParenBlock(expr);
        if (!(inner instanceof TypedExpr.RangeExpr re)) {
            return null;
        }
        Long startVal = constantIntValue(re.start());
        if (startVal == null || startVal < 0L) {
            return null;
        }
        return re.exclusive()
                ? containerOfSizeExpr(w, re.end())
                : containerOfSizeMinusOneExpr(w, re.end());
    }

    private static boolean patternExcludesZero(TypedPattern pat) {
        return switch (pat) {
            case TypedPattern.Value v -> {
                Long c = constantIntValue(v.expr());
                yield c != null && c != 0L;
            }
            case TypedPattern.Range r -> {
                Long lo = constantIntValue(r.low());
                Long hi = constantIntValue(r.high());
                if (lo == null || hi == null) {
                    yield false;
                }
                yield r.inclusive()
                        ? (lo > 0L && hi > 0L) || (lo < 0L && hi < 0L)
                        : (lo > 0L && hi >= 0L) || (lo < 0L && hi <= 0L);
            }
            case TypedPattern.Relational rel -> {
                Long rhs = constantIntValue(rel.rhs());
                if (rhs == null || rel.resolvedOp() != null) {
                    yield false;
                }
                yield switch (rel.op()) {
                    case ">" -> rhs >= 0L;
                    case ">=" -> rhs >= 1L;
                    case "<" -> rhs <= 0L;
                    case "<=" -> rhs <= -1L;
                    case "!=" -> rhs == 0L;
                    case "==" -> rhs != 0L;
                    default -> false;
                };
            }
            case TypedPattern.Or or -> {
                if (or.alternatives().isEmpty()) {
                    yield false;
                }
                for (TypedPattern alt : or.alternatives()) {
                    if (!patternExcludesZero(alt)) {
                        yield false;
                    }
                }
                yield true;
            }
            default -> false;
        };
    }

    private static boolean patternCoversZero(TypedPattern pat) {
        return switch (pat) {
            case TypedPattern.Bind b -> b.nested() == null && !b.hasExplicitTypeTest();
            case TypedPattern.Value v -> {
                Long c = constantIntValue(v.expr());
                yield c != null && c == 0L;
            }
            case TypedPattern.Range r -> {
                Long lo = constantIntValue(r.low());
                Long hi = constantIntValue(r.high());
                if (lo == null || hi == null) {
                    yield false;
                }
                if (r.step() != null) {
                    Long step = constantIntValue(r.step());
                    if (step == null || step != 1L) {
                        yield false;
                    }
                }
                yield lo <= 0L && (r.inclusive() ? hi >= 0L : hi > 0L);
            }
            case TypedPattern.Relational rel -> {
                Long rhs = constantIntValue(rel.rhs());
                if (rhs == null || rel.resolvedOp() != null) {
                    yield false;
                }
                yield switch (rel.op()) {
                    case "==" -> rhs == 0L;
                    case "!=" -> rhs != 0L;
                    case "<" -> 0L < rhs;
                    case "<=" -> 0L <= rhs;
                    case ">" -> 0L > rhs;
                    case ">=" -> 0L >= rhs;
                    default -> false;
                };
            }
            case TypedPattern.Or or -> {
                for (TypedPattern alt : or.alternatives()) {
                    if (patternCoversZero(alt)) {
                        yield true;
                    }
                }
                yield false;
            }
            default -> false;
        };
    }

    private static Long constantIntValue(TypedExpr expr) {
        if (expr == null) {
            return null;
        }
        TypedExpr inner = unwrapWiden(expr);
        if (inner instanceof TypedExpr.Literal lit) {
            return switch (lit.kind()) {
                case BYTE, SHORT, INT, LONG ->
                        lit.value() instanceof Number n ? n.longValue() : null;
                case CHAR -> lit.value() instanceof Character ch ? (long) ch : null;
                default -> null;
            };
        }
        if (inner instanceof TypedExpr.UnaryOp u && u.methodDispatch() == null) {
            if (u.op() == TypedExpr.UnaryKind.NEGATE) {
                Long sub = constantIntValue(u.operand());
                return sub != null && sub != Long.MIN_VALUE ? -sub : null;
            }
            if (u.op() == TypedExpr.UnaryKind.BIT_NOT) {
                Long sub = constantIntValue(u.operand());
                return sub != null ? ~sub : null;
            }
        }
        return null;
    }

    private static TypedExpr unwrapWiden(TypedExpr expr) {
        TypedExpr cur = expr;
        while (true) {
            if (cur instanceof TypedExpr.Block b
                    && b.statements().size() == 1
                    && !b.opensScope()
                    && b.declaredFrameBindings().isEmpty()) {
                cur = b.statements().get(0);
            } else if (cur instanceof TypedExpr.Widen w
                    && Type.isIntegralScalar(w.type())
                    && Type.isIntegralScalar(w.expr().type())) {
                cur = w.expr();
            } else {
                return cur;
            }
        }
    }

    static TypedExpr unwrapParenBlock(TypedExpr expr) {
        TypedExpr cur = expr;
        while (cur instanceof TypedExpr.Block b
                && b.statements().size() == 1
                && !b.opensScope()
                && b.declaredFrameBindings().isEmpty()) {
            cur = b.statements().get(0);
        }
        return cur;
    }

    private static TypedExpr unwrapTypeApply(TypedExpr expr) {
        TypedExpr cur = expr;
        while (cur instanceof TypedExpr.TypeApplyExpr ta) {
            cur = ta.target();
        }
        return cur;
    }

    private static TypedExpr selectorReceiver(TypedExpr expr) {
        return switch (expr) {
            case TypedExpr.FieldRead fr -> fr.receiver();
            case TypedExpr.JavaFieldRead jfr -> jfr.receiver();
            case TypedExpr.BoundMethod bm -> bm.receiver();
            default -> null;
        };
    }

    private static String selectorMemberName(TypedExpr expr) {
        return switch (expr) {
            case TypedExpr.FieldRead fr -> fr.fieldName();
            case TypedExpr.JavaFieldRead jfr -> jfr.fieldName();
            case TypedExpr.BoundMethod bm -> bm.methodName();
            default -> null;
        };
    }

    private static String effectiveCmpOp(String op, boolean negated) {
        if (!negated) {
            return switch (op) {
                case "==", "!=", "<", "<=", ">", ">=" -> op;
                default -> null;
            };
        }
        return switch (op) {
            case "==" -> "!=";
            case "!=" -> "==";
            case "<" -> ">=";
            case ">=" -> "<";
            case ">" -> "<=";
            case "<=" -> ">";
            default -> null;
        };
    }

    private static String flipComparison(String op) {
        return switch (op) {
            case "<" -> ">";
            case ">" -> "<";
            case "<=" -> ">=";
            case ">=" -> "<=";
            default -> op;
        };
    }
}
