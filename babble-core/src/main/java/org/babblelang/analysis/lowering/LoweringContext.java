package org.babblelang.analysis.lowering;

import java.util.List;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.ModuleDescriptor;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.typed.LoweringSink;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.analysis.types.TypeAlgebra;

/**
 * AST-free context port supplying {@link LoweringAnalyzer} and {@code DispatchTargetDeriver} with
 * converged type-algebra, member-signature, and module-cycle queries ({@code BIP053-I1}, {@code
 * BIP098-D6}).
 */
public interface LoweringContext {
    TypedProgramTree tree();

    LoweringSink sink();

    TypeAlgebra algebra();

    Type memberType(TypeDescriptor owner, TypeDescriptor.Member member);

    List<TypeVar> typeVarsOf(TypeDescriptor node);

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
