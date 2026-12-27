package org.babblelang.analysis.effects;

import java.util.Set;
import org.babblelang.analysis.interop.JavaEffectResolver;
import org.babblelang.analysis.model.CallableSummary;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.common.SourceSpan;

/**
 * AST-free effect-query interface consumed by {@link EffectCallGraph}, {@link
 * AlgebraicTermExtractor}, and {@link ScpTerminationExtractor} ({@code BIP053-I1}).
 */
interface TypedEffectContext {
    TypedProgramTree tree();

    int callableIdOf(FunctionType fn);

    Set<Integer> frameLocalCallableIds();

    Type memberType(TypeDescriptor owner, TypeDescriptor.Member member);

    TypeDescriptor.Member findMember(TypeDescriptor owner, String name);

    boolean assignable(Type from, Type to);

    boolean isImmutableConstantValue(Type type);

    EffectSet resolveCallEffects(TypedExpr call);

    CallableSummary constructorSummary(TypeDescriptor node, int ctorIndex);

    JavaEffectResolver javaResolver();

    void effectDiagnostic(String message, SourceSpan at);
}
