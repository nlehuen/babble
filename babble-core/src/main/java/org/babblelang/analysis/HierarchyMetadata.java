package org.babblelang.analysis;

import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstType;
import org.babblelang.common.ClassShape;

/**
 * Class, interface, {@code super}, and type-hierarchy metadata sub-view of {@link ScopeAnalysis}
 * ({@code BIP027-D3}, {@code BIP015-D6}).
 */
public final class HierarchyMetadata {
    private final ScopeAnalysis owner;
    private final Map<AstNode, ClassShape> shapes = new IdentityHashMap<>();
    private final Map<AstExpr.Super, AstType> superTargets = new IdentityHashMap<>();
    private final Map<AstExpr.Super, LoweringTargets.SuperTargetInfo> superTargetInfos =
            new IdentityHashMap<>();
    private final Map<String, LoweringTargets.TypeHierarchyInfo> typeHierarchies =
            new LinkedHashMap<>();

    HierarchyMetadata(ScopeAnalysis owner) {
        this.owner = owner;
    }

    void setShape(AstNode type, ClassShape shape) {
        shapes.put(type, shape);
    }

    /** The shape of a class, record, enum, or interface expression. */
    public ClassShape shape(AstNode type) {
        return shapes.get(type);
    }

    void setSuperTarget(AstExpr.Super superExpression, AstType type) {
        superTargets.put(superExpression, type);
    }

    /** The interface a {@code super} call goes to. */
    public AstType superTarget(AstExpr.Super superExpression) {
        return superTargets.get(superExpression);
    }

    void setSuperTargetInfo(AstExpr.Super superExpression, LoweringTargets.SuperTargetInfo info) {
        superTargetInfos.put(superExpression, info);
    }

    public LoweringTargets.SuperTargetInfo superTargetInfo(AstExpr.Super superExpression) {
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
