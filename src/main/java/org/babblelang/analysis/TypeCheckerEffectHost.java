package org.babblelang.analysis;

import java.util.List;
import org.babblelang.analysis.typed.LoweringSink;
import org.babblelang.analysis.typed.SourceSpan;
import org.babblelang.parser.BabbleParser;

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
    public ModuleInterface moduleInterface() {
        return pass.analysis.moduleInterface();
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
    public Type memberType(TypeNode owner, TypeNode.Member member) {
        return checker.memberType(owner, member);
    }

    @Override
    public Type instanceMemberType(Type.Instance inst, TypeNode.Member member) {
        return checker.algebra.substitute(
                checker.memberType(inst.node(), member), checker.algebra.instanceEnv(inst));
    }

    @Override
    public TypeNode.Member findMember(TypeNode owner, String name) {
        return MemberTypes.findMember(owner, name);
    }

    @Override
    public List<Type.Parameter> constructorParameters(TypeNode node, int ctorIndex) {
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
    public boolean isUnsoundMutableNarrow(Type before, Type target) {
        return checker.algebra.isUnsoundMutableNarrow(before, target);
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
    public boolean isModuleExportImmutable(ModuleInterface mod, String fieldName, Type resType) {
        return checker.effectChecker != null
                && checker.effectChecker.isImmutableConstantValue(resType);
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
    public EffectChecker.CallableSummary externalSummaryOf(Type.Function fn) {
        if (pass.session == null || fn == null) {
            return null;
        }
        BabbleParser.FunctionLiteralContext lit = checker.typingResults().literalOf(fn);
        return lit != null ? pass.session.callableSummaries.get(lit) : null;
    }

    @Override
    public EffectChecker.CallableSummary remoteConstructorSummary(TypeNode node, int ctorIndex) {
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
    public int memberCallableId(TypeNode.Member member) {
        if (member == null || member.function == null || checker.builtTypedTree == null) {
            return 0;
        }
        return checker.builtTypedTree.callableIds().getOrDefault(member.function, 0);
    }

    @Override
    public void effectDiagnostic(String message, SourceSpan at) {
        checker.effectDiagnostic(message, at);
    }

    @Override
    public void effectWarning(String message, SourceSpan at) {
        if (at == null || !at.hasLocation()) {
            return;
        }
        checker.diagSink.warnings.add(new TypeChecker.Diagnostic(at.line(), at.column(), message));
    }
}
