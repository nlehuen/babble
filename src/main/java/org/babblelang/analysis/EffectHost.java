package org.babblelang.analysis;

import java.util.List;
import org.babblelang.analysis.typed.LoweringSink;
import org.babblelang.analysis.typed.SourceSpan;

/**
 * ANTLR-free host callback interface supplying typing, member-lookup, session/remote summary, and
 * diagnostic services from {@link TypeChecker} to the ANTLR-free {@link EffectChecker} pipeline
 * ({@code BIP053-I1}).
 */
interface EffectHost {
    HostEffects hostEffects();

    LoweringSink loweringSink();

    ModuleInterface moduleInterface();

    AxiomData.AxiomTable localAxioms();

    AxiomData.AxiomTable exportedAxioms();

    AxiomData.AxiomTable committedAxioms();

    boolean isDeeplyImmutable(Type type);

    Type memberType(TypeNode owner, TypeNode.Member member);

    Type instanceMemberType(Type.Instance inst, TypeNode.Member member);

    TypeNode.Member findMember(TypeNode owner, String name);

    List<Type.Parameter> constructorParameters(TypeNode node, int ctorIndex);

    boolean assignable(Type from, Type to);

    boolean assignableNoWidening(Type src, Type dst);

    boolean isCatchSubtype(Type thrown, Type caught);

    boolean isUnsoundMutableNarrow(Type before, Type target);

    Type projectToJava(Type type, Class<?> target);

    Type extractSequenceElement(Type type);

    TypeChecker.ForIterableInfo resolveForIterableInfo(Type iterType);

    boolean isModuleExportImmutable(ModuleInterface mod, String fieldName, Type resType);

    boolean hasTypeDiagnosticIn(SourceSpan span);

    EffectChecker.CallableSummary externalSummaryOf(Type.Function fn);

    EffectChecker.CallableSummary remoteConstructorSummary(TypeNode node, int ctorIndex);

    TypedModuleSummary.CallableEffectTemplate remoteCallableTemplate(Type.Function fn);

    int memberCallableId(TypeNode.Member member);

    void effectDiagnostic(String message, SourceSpan at);

    void effectWarning(String message, SourceSpan at);
}
