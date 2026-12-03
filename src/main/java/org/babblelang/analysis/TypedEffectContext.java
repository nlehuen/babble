package org.babblelang.analysis;

import java.util.Set;
import org.babblelang.analysis.typed.SourceSpan;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedProgramTree;

/**
 * AST-free effect-query interface consumed by {@link EffectCallGraph}, {@link
 * AlgebraicTermExtractor}, and {@link ScpTerminationExtractor} ({@code BIP053-I1}).
 */
interface TypedEffectContext {
    TypedProgramTree tree();

    int callableIdOf(Type.Function fn);

    Set<Integer> frameLocalCallableIds();

    Type memberType(TypeNode owner, TypeNode.Member member);

    TypeNode.Member findMember(TypeNode owner, String name);

    boolean assignable(Type from, Type to);

    boolean isImmutableConstantValue(Type type);

    EffectSet resolveCallEffects(TypedExpr call);

    EffectChecker.CallableSummary constructorSummary(TypeNode node, int ctorIndex);

    JavaEffectResolver javaResolver();

    void effectDiagnostic(String message, SourceSpan at);
}
