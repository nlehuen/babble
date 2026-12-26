package org.babblelang.analysis;

import java.util.List;
import org.babblelang.analysis.model.ModuleDescriptor;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.typed.LoweringSink;
import org.babblelang.ast.AstExpr;
import org.babblelang.common.SourceSpan;

/**
 * {@link EffectHost} bridge implemented on top of {@link TypeChecker} and {@link BlockScopes}
 * ({@code BIP053-I1}).
 */
final class TypeCheckerEffectHost implements EffectHost {
    private final BlockScopes pass;
    private final TypeChecker checker;

    TypeCheckerEffectHost(BlockScopes pass, TypeChecker checker) {
        this.pass = pass;
        this.checker = checker;
    }

    @Override
    public HostEffects hostEffects() {
        return pass.hostEffects;
    }

    @Override
    public LoweringSink loweringSink() {
        return pass.loweringSink;
    }

    @Override
    public ModuleDescriptor moduleInterface() {
        ModuleInterface mi = pass.analysis.moduleInterface();
        return mi != null ? mi.descriptor() : null;
    }

    @Override
    public AxiomData.AxiomTable localAxioms() {
        return checker.effectModifiers.localAxioms();
    }

    @Override
    public AxiomData.AxiomTable exportedAxioms() {
        return checker.effectModifiers.exportedAxioms();
    }

    @Override
    public AxiomData.AxiomTable committedAxioms() {
        return checker.effectModifiers.committedAxioms();
    }

    @Override
    public boolean isDeeplyImmutable(Type type) {
        return checker.isDeeplyImmutable(type);
    }

    @Override
    public boolean isSend(Type type) {
        return checker.modalKinds.isSend(type);
    }

    @Override
    public boolean isSync(Type type) {
        return checker.modalKinds.isSync(type);
    }

    @Override
    public boolean isQualSync(Type type, org.babblelang.analysis.model.Capability cap) {
        return checker.modalKinds.isQualSync(type, cap);
    }

    @Override
    public Type memberType(TypeDescriptor owner, TypeDescriptor.Member member) {
        return checker.memberType(owner, member);
    }

    @Override
    public Type instanceMemberType(Type.Instance inst, TypeDescriptor.Member member) {
        return checker.algebra.substitute(
                checker.memberType(inst.descriptor(), member), checker.algebra.instanceEnv(inst));
    }

    @Override
    public TypeDescriptor.Member findMember(TypeDescriptor owner, String name) {
        return MemberTypes.findMember(owner, name);
    }

    @Override
    public List<Type.Parameter> constructorParameters(TypeDescriptor node, int ctorIndex) {
        List<Type.Parameter> params = checker.constructorParameters(node, ctorIndex);
        return params != null ? params : List.of();
    }

    @Override
    public boolean assignable(Type from, Type to) {
        return checker.algebra.assignable(from, to);
    }

    @Override
    public boolean assignableNoWidening(Type src, Type dst) {
        return checker.algebra.subtype(src, dst);
    }

    @Override
    public boolean isCatchSubtype(Type thrown, Type caught) {
        return checker.exceptionTyper.isCatchSubtype(thrown, caught);
    }

    @Override
    public boolean catchesMayOverlap(Type thrown, Type caught) {
        if (thrown == null || caught == null || thrown == Type.ERROR || caught == Type.ERROR) {
            return false;
        }
        if (checker.exceptionTyper.isCatchSubtype(thrown, caught)
                || checker.exceptionTyper.isCatchSubtype(caught, thrown)) {
            return true;
        }
        return checker.algebra.overlapsErased(Type.withoutNull(thrown), Type.withoutNull(caught));
    }

    @Override
    public boolean isErasedOrCovariantNarrow(Type before, Type target) {
        return checker.algebra.isErasedOrCovariantNarrow(before, target);
    }

    @Override
    public Type projectToJava(Type type, Class<?> target) {
        return checker.algebra.projectToJava(type, target);
    }

    @Override
    public Type extractSequenceElement(Type type) {
        return checker.callSolver.extractSequenceElement(type);
    }

    @Override
    public TypeChecker.ForIterableInfo resolveForIterableInfo(Type iterType) {
        if (iterType == null || iterType == Type.ERROR || iterType == Type.NOTHING) {
            return null;
        }
        return checker.members.resolveNonNullIterable(Type.withoutNull(iterType));
    }

    @Override
    public boolean isModuleExportImmutable(ModuleDescriptor mod, String fieldName, Type resType) {
        if (checker.effectChecker != null
                && checker.effectChecker.isImmutableConstantValue(resType)) {
            return true;
        }
        return mod != null
                && fieldName != null
                && mod.exportedCapability(fieldName).guaranteesDeepImmutability();
    }

    @Override
    public boolean hasTypeDiagnosticIn(SourceSpan span) {
        if (span == null || !span.hasLocation()) {
            return false;
        }
        if (checker.diagSink.hasDiagnosticIn(span)) {
            return true;
        }
        int startLine = span.line();
        int startCol = span.column();
        int endLine = span.endLine();
        int endCol = span.endColumn();
        for (ScopeAnalysis.Warning w : pass.analysis.typeDiagnostics()) {
            if ((w.line() > startLine || (w.line() == startLine && w.column() >= startCol))
                    && (w.line() < endLine || (w.line() == endLine && w.column() <= endCol))) {
                return true;
            }
        }
        return false;
    }

    @Override
    public CallableSummary externalSummaryOf(Type.Function fn) {
        if (pass.session == null || fn == null) {
            return null;
        }
        AstExpr.Fn lit = checker.walk.literalOf(fn);
        return lit != null ? pass.session.callableSummaries.get(lit) : null;
    }

    @Override
    public CallableSummary remoteConstructorSummary(TypeDescriptor node, int ctorIndex) {
        List<TypedModuleSummary.ConstructorSignature> sigs =
                checker.imported().constructorSignatures(node);
        if (sigs != null && ctorIndex >= 0 && ctorIndex < sigs.size()) {
            return sigs.get(ctorIndex).summary();
        }
        return ctorIndex == 0 ? checker.imported().constructorSummary(node) : null;
    }

    @Override
    public TypedModuleSummary.CallableEffectTemplate remoteCallableTemplate(Type.Function fn) {
        return checker.imported().callableTemplate(fn);
    }

    @Override
    public int memberCallableId(TypeDescriptor.Member member) {
        TypeNode.Member astMember = pass.memberNode(member);
        if (astMember == null || astMember.function == null) {
            return 0;
        }
        int cid = checker.emittedCallableIdOf(astMember.function);
        return Math.max(0, cid);
    }

    @Override
    public void effectDiagnostic(String message, SourceSpan at) {
        checker.effectDiagnostic(message, at, null);
    }

    @Override
    public void effectDiagnostic(String message, SourceSpan at, String help) {
        checker.effectDiagnostic(message, at, help);
    }

    @Override
    public void effectWarning(String message, SourceSpan at) {
        if (at == null || !at.hasLocation()) {
            return;
        }
        checker.diagSink.addWarning(
                DiagnosticHints.spanDiagnostic(
                        message,
                        at,
                        org.babblelang.diagnostics.Severity.WARNING,
                        checker.pass.analysis.sourceName()));
    }
}
