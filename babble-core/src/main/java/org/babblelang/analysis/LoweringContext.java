package org.babblelang.analysis;

import java.util.List;
import org.babblelang.analysis.typed.LoweringSink;
import org.babblelang.analysis.typed.TypedProgramTree;

/**
 * AST-free context port supplying {@link LoweringAnalyzer} and {@link DispatchTargetDeriver} with
 * converged type-algebra, member-signature, constructor, and module-cycle queries ({@code
 * BIP053-I1}).
 */
interface LoweringContext {
    TypedProgramTree tree();

    LoweringSink sink();

    TypeAlgebra algebra();

    Type memberType(TypeNode owner, TypeNode.Member member);

    List<Type.TypeVar> typeVarsOf(TypeNode node);

    List<Type.Parameter> constructorParameters(TypeNode node, int ctorIdx);

    boolean isDeeplyImmutable(Type type);

    boolean hasValueIdentity(Type type);

    boolean isNonCyclicModule(ModuleInterface mod);

    boolean isNonCyclicNonDynamicTarget(ModuleInterface mod);

    void onTypeHierarchy(String typeId, LoweringTargets.TypeHierarchyInfo info);

    void finishTypeHierarchies();
}
