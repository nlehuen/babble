package org.babblelang.analysis.effects;

import java.util.List;
import org.babblelang.analysis.interop.AxiomData;
import org.babblelang.analysis.interop.HostEffects;
import org.babblelang.analysis.interop.JavaEffectResolver;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.CallableSummary;
import org.babblelang.analysis.model.ForIterableInfo;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.ModuleDescriptor;
import org.babblelang.analysis.model.ModuleSummary;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.typed.LoweringSink;
import org.babblelang.common.SourceSpan;
import org.babblelang.diagnostics.LabeledSpan;

/**
 * AST-free host callback interface supplying typing, member-lookup, session/remote summary, and
 * diagnostic services from {@link TypeChecker} to the AST-free {@link EffectChecker} pipeline
 * ({@code BIP053-I1}).
 */
public interface EffectHost extends JavaEffectResolver.TypeHost {
    HostEffects hostEffects();

    LoweringSink loweringSink();

    ModuleDescriptor moduleInterface();

    AxiomData.AxiomTable localAxioms();

    AxiomData.AxiomTable exportedAxioms();

    AxiomData.AxiomTable committedAxioms();

    @Override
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

    @Override
    Type memberType(TypeDescriptor owner, TypeDescriptor.Member member);

    @Override
    Type instanceMemberType(InstanceType inst, TypeDescriptor.Member member);

    @Override
    TypeDescriptor.Member findMember(TypeDescriptor owner, String name);

    List<CallableParam> constructorParameters(TypeDescriptor node, int ctorIndex);

    @Override
    boolean assignable(Type from, Type to);

    boolean assignableNoWidening(Type src, Type dst);

    boolean isCatchSubtype(Type thrown, Type caught);

    boolean catchesMayOverlap(Type thrown, Type caught);

    boolean isErasedOrCovariantNarrow(Type before, Type target);

    @Override
    Type projectToJava(Type type, Class<?> target);

    Type extractSequenceElement(Type type);

    ForIterableInfo resolveForIterableInfo(Type iterType);

    boolean isModuleExportImmutable(ModuleDescriptor mod, String fieldName, Type resType);

    boolean hasTypeDiagnosticIn(SourceSpan span);

    CallableSummary externalSummaryOf(FunctionType fn);

    CallableSummary remoteConstructorSummary(TypeDescriptor node, int ctorIndex);

    ModuleSummary.CallableEffectTemplate remoteCallableTemplate(FunctionType fn);

    int memberCallableId(TypeDescriptor.Member member);

    void effectDiagnostic(String message, SourceSpan at);

    /** Reports an error with an optional {@code help:} line. */
    default void effectDiagnostic(String message, SourceSpan at, String help) {
        effectDiagnostic(message, at);
    }

    /**
     * Reports an error with optional secondary spans, notes, and a {@code help:} line ({@code
     * BIP096-D11}).
     */
    default void effectDiagnostic(
            String message,
            SourceSpan at,
            List<LabeledSpan> secondary,
            List<String> notes,
            String help) {
        effectDiagnostic(message, at, help);
    }

    default boolean methodMayBeUndefined(
            org.babblelang.analysis.typed.TypedProgramTree tree,
            org.babblelang.analysis.typed.TypedTypeDecl td,
            String name) {
        return false;
    }

    default boolean classMayThrowFieldTdz(
            org.babblelang.analysis.typed.TypedProgramTree tree,
            org.babblelang.analysis.typed.TypedTypeDecl td) {
        return false;
    }

    default void effectWarning(String message, SourceSpan at) {
        effectWarning(message, at, List.of());
    }

    void effectWarning(String message, SourceSpan at, List<String> notes);
}
