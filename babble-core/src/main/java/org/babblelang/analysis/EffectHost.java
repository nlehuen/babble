package org.babblelang.analysis;

import java.util.List;
import org.babblelang.analysis.model.ModuleDescriptor;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.typed.LoweringSink;
import org.babblelang.common.SourceSpan;

/**
 * AST-free host callback interface supplying typing, member-lookup, session/remote summary, and
 * diagnostic services from {@link TypeChecker} to the AST-free {@link EffectChecker} pipeline
 * ({@code BIP053-I1}).
 */
interface EffectHost {
    HostEffects hostEffects();

    LoweringSink loweringSink();

    ModuleDescriptor moduleInterface();

    AxiomData.AxiomTable localAxioms();

    AxiomData.AxiomTable exportedAxioms();

    AxiomData.AxiomTable committedAxioms();

    boolean isDeeplyImmutable(Type type);

    default boolean isSend(Type type) {
        return isDeeplyImmutable(type);
    }

    default boolean isSync(Type type) {
        return isDeeplyImmutable(type);
    }

    default boolean isQualSync(Type type, org.babblelang.analysis.model.Capability cap) {
        return (cap != null && cap.guaranteesDeepImmutability()) ? isSend(type) : isSync(type);
    }

    Type memberType(TypeDescriptor owner, TypeDescriptor.Member member);

    Type instanceMemberType(Type.Instance inst, TypeDescriptor.Member member);

    TypeDescriptor.Member findMember(TypeDescriptor owner, String name);

    List<Type.Parameter> constructorParameters(TypeDescriptor node, int ctorIndex);

    boolean assignable(Type from, Type to);

    boolean assignableNoWidening(Type src, Type dst);

    boolean isCatchSubtype(Type thrown, Type caught);

    boolean catchesMayOverlap(Type thrown, Type caught);

    boolean isErasedOrCovariantNarrow(Type before, Type target);

    Type projectToJava(Type type, Class<?> target);

    Type extractSequenceElement(Type type);

    TypeChecker.ForIterableInfo resolveForIterableInfo(Type iterType);

    boolean isModuleExportImmutable(ModuleDescriptor mod, String fieldName, Type resType);

    boolean hasTypeDiagnosticIn(SourceSpan span);

    CallableSummary externalSummaryOf(Type.Function fn);

    CallableSummary remoteConstructorSummary(TypeDescriptor node, int ctorIndex);

    TypedModuleSummary.CallableEffectTemplate remoteCallableTemplate(Type.Function fn);

    int memberCallableId(TypeDescriptor.Member member);

    void effectDiagnostic(String message, SourceSpan at);

    /** Reports an error with an optional {@code help:} line. */
    default void effectDiagnostic(String message, SourceSpan at, String help) {
        effectDiagnostic(message, at);
    }

    void effectWarning(String message, SourceSpan at);
}
