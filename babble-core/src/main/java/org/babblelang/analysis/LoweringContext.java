package org.babblelang.analysis;

import java.util.List;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.ModuleDescriptor;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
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

    Type memberType(TypeDescriptor owner, TypeDescriptor.Member member);

    List<Type.TypeVar> typeVarsOf(TypeDescriptor node);

    List<Type.Parameter> constructorParameters(TypeDescriptor node, int ctorIdx);

    boolean isDeeplyImmutable(Type type);

    boolean hasValueIdentity(Type type);

    default org.babblelang.analysis.model.Capability exprCapability(int nodeId) {
        return null;
    }

    boolean isNonCyclicModule(ModuleDescriptor mod);

    boolean isNonCyclicNonDynamicTarget(ModuleDescriptor mod);

    void onTypeHierarchy(String typeId, LoweringTargets.TypeHierarchyInfo info);

    void finishTypeHierarchies();
}
