package org.babblelang.analysis;

import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.common.ClassShape;
import org.babblelang.parser.BabbleParser;

/**
 * Class, interface, {@code super}, and type-hierarchy metadata sub-view of {@link ScopeAnalysis}
 * (BIP027-D3).
 */
public final class HierarchyMetadata {
    private final ScopeAnalysis owner;
    private final Map<ParserRuleContext, ClassShape> shapes = new IdentityHashMap<>();
    private final Map<ParserRuleContext, BabbleParser.TypeContext> superTargets =
            new IdentityHashMap<>();
    private final Map<ParserRuleContext, LoweringTargets.SuperTargetInfo> superTargetInfos =
            new IdentityHashMap<>();
    private final Map<String, LoweringTargets.TypeHierarchyInfo> typeHierarchies =
            new LinkedHashMap<>();

    HierarchyMetadata(ScopeAnalysis owner) {
        this.owner = owner;
    }

    void setShape(ParserRuleContext type, ClassShape shape) {
        shapes.put(type, shape);
    }

    /** The shape of a class, object or interface expression. */
    public ClassShape shape(ParserRuleContext type) {
        return shapes.get(type);
    }

    void setSuperTarget(
            BabbleParser.SuperExpressionContext superExpression, BabbleParser.TypeContext type) {
        superTargets.put(superExpression, type);
    }

    /**
     * The interface a {@code super} call goes to: its qualifier, or for an unqualified call, the
     * entry of the implements or extends list that provides the default.
     */
    public BabbleParser.TypeContext superTarget(
            BabbleParser.SuperExpressionContext superExpression) {
        return superTargets.get(superExpression);
    }

    void setSuperTargetInfo(
            BabbleParser.SuperExpressionContext superExpression,
            LoweringTargets.SuperTargetInfo info) {
        superTargetInfos.put(superExpression, info);
    }

    public LoweringTargets.SuperTargetInfo superTargetInfo(
            BabbleParser.SuperExpressionContext superExpression) {
        return superTargetInfos.get(superExpression);
    }

    void setTypeHierarchy(String id, LoweringTargets.TypeHierarchyInfo info) {
        if (id != null && info != null) {
            typeHierarchies.put(id, info);
        }
    }

    public Map<String, LoweringTargets.TypeHierarchyInfo> typeHierarchies() {
        return Map.copyOf(typeHierarchies);
    }

    public LoweringTargets.TypeHierarchyInfo typeHierarchy(String id) {
        org.babblelang.analysis.typed.TypedProgramTree tree = owner.typedTree();
        return tree != null ? tree.resolveTypeHierarchy(id) : typeHierarchies.get(id);
    }
}
