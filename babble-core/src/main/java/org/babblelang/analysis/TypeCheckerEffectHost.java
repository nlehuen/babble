package org.babblelang.analysis;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.effects.EffectHost;
import org.babblelang.analysis.interop.AxiomData;
import org.babblelang.analysis.interop.AxiomRegistry;
import org.babblelang.analysis.interop.HostEffects;
import org.babblelang.analysis.interop.JavaEffectResolver;
import org.babblelang.analysis.lowering.FieldInitAnalysis;
import org.babblelang.analysis.lowering.LoweringContext;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.CallableSummary;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.ForIterableInfo;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.ModuleDescriptor;
import org.babblelang.analysis.model.ModuleSummary;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.typed.LoweringSink;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.analysis.types.JavaTypeBridge;
import org.babblelang.analysis.types.ModalKindTable;
import org.babblelang.analysis.types.TypeAlgebra;
import org.babblelang.analysis.types.TypeVariance;
import org.babblelang.ast.AstExpr;
import org.babblelang.common.SourceSpan;
import org.babblelang.diagnostics.LabeledSpan;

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
    public Type instanceMemberType(InstanceType inst, TypeDescriptor.Member member) {
        return checker.algebra.substitute(
                checker.memberType(inst.descriptor(), member), checker.algebra.instanceEnv(inst));
    }

    @Override
    public TypeDescriptor.Member findMember(TypeDescriptor owner, String name) {
        return MemberTypes.findMember(owner, name);
    }

    @Override
    public List<CallableParam> constructorParameters(TypeDescriptor node, int ctorIndex) {
        List<CallableParam> params = checker.constructorParameters(node, ctorIndex);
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
    public ForIterableInfo resolveForIterableInfo(Type iterType) {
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
    public CallableSummary externalSummaryOf(FunctionType fn) {
        if (pass.session == null || fn == null) {
            return null;
        }
        AstExpr.Fn lit = checker.walk.literalOf(fn);
        return lit != null ? pass.session.callableSummaries.get(lit) : null;
    }

    @Override
    public CallableSummary remoteConstructorSummary(TypeDescriptor node, int ctorIndex) {
        List<ModuleSummary.ConstructorSignature> sigs =
                checker.imported().constructorSignatures(node);
        if (sigs != null && ctorIndex >= 0 && ctorIndex < sigs.size()) {
            return sigs.get(ctorIndex).summary();
        }
        return ctorIndex == 0 ? checker.imported().constructorSummary(node) : null;
    }

    @Override
    public ModuleSummary.CallableEffectTemplate remoteCallableTemplate(FunctionType fn) {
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
    public void effectDiagnostic(
            String message,
            SourceSpan at,
            List<LabeledSpan> secondary,
            List<String> notes,
            String help) {
        checker.effectDiagnostic(message, at, secondary, notes, help);
    }

    @Override
    public boolean methodMayBeUndefined(
            org.babblelang.analysis.typed.TypedProgramTree tree,
            org.babblelang.analysis.typed.TypedTypeDecl td,
            String name) {
        return FieldInitAnalysis.methodMayBeUndefined(tree, td, name);
    }

    @Override
    public boolean classMayThrowFieldTdz(
            org.babblelang.analysis.typed.TypedProgramTree tree,
            org.babblelang.analysis.typed.TypedTypeDecl td) {
        return FieldInitAnalysis.classMayThrowFieldTdz(tree, td);
    }

    @Override
    public void effectWarning(String message, SourceSpan at, List<String> notes) {
        if (at == null || !at.hasLocation()) {
            return;
        }
        checker.diagSink.addWarning(
                DiagnosticHints.spanDiagnostic(
                        message,
                        at,
                        org.babblelang.diagnostics.Severity.WARNING,
                        checker.pass.analysis.sourceName(),
                        null,
                        notes,
                        null));
    }

    static TypeVariance createTypeVariance(TypeChecker checker) {
        return new TypeVariance(
                new TypeVariance.Lookup() {
                    @Override
                    public List<TypeVar> typeParameters(TypeDescriptor node) {
                        return checker.annotator.typeVarsOf(node);
                    }

                    @Override
                    public Type parentType(TypeDescriptor node, int index) {
                        return checker.annotator.parentAnnotation(node, index);
                    }

                    @Override
                    public Type memberType(TypeDescriptor owner, TypeDescriptor.Member member) {
                        return checker.varianceMemberType(owner, member);
                    }

                    @Override
                    public boolean isJavaMethodMut(Class<?> owner, Method method) {
                        return JavaEffectResolver.isJavaMethodMutForVariance(
                                checker.pass.hostEffects, owner, method);
                    }
                });
    }

    static TypeAlgebra createTypeAlgebra(TypeChecker checker) {
        return new TypeAlgebra(
                new TypeAlgebra.Env() {
                    @Override
                    public List<TypeVar> typeParameters(TypeDescriptor node) {
                        return checker.annotator.typeVarsOf(node);
                    }

                    @Override
                    public Type parentType(TypeDescriptor node, int index) {
                        return checker.annotator.parentAnnotation(node, index);
                    }

                    @Override
                    public FunctionType samFunctionType(JavaInstanceType java) {
                        return JavaTypeBridge.samFunctionType(java, checker.samEffectAdapter());
                    }

                    @Override
                    public boolean checkingEffects() {
                        return checker.checkingEffects;
                    }

                    @Override
                    public boolean callableSatisfies(Type from, FunctionType target) {
                        return checker.effectChecker == null
                                || checker.effectChecker.callableSatisfies(from, target);
                    }

                    @Override
                    public List<FunctionType> callableSignatures(Type from) {
                        return checker.callableSignatures(from);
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
                    public List<DimConstraint> activeDimConstraints() {
                        return checker.activeDimConstraints();
                    }

                    @Override
                    public void derived(FunctionType from, FunctionType to) {
                        AstExpr.Fn literal = checker.walk.functionLiterals.get(from);
                        if (literal != null) {
                            checker.walk.functionLiterals.put(to, literal);
                        }
                    }

                    @Override
                    public boolean isBabbleParamCovariant(
                            TypeDescriptor node, int paramIndex, boolean readOnly) {
                        return checker.variance.isBabbleParamCovariant(node, paramIndex, readOnly);
                    }

                    @Override
                    public boolean exposesMutableParam(TypeDescriptor node, int paramIndex) {
                        return checker.variance.exposesMutableParam(node, paramIndex);
                    }

                    @Override
                    public boolean isJavaParamCovariant(
                            Class<?> raw, int paramIndex, boolean readOnly) {
                        return checker.variance.isJavaParamCovariant(raw, paramIndex, readOnly);
                    }
                });
    }

    static ModalKindTable createModalKindTable(TypeChecker checker) {
        return new ModalKindTable(
                new ModalKindTable.Types() {
                    @Override
                    public boolean isJavaClassImmutable(Class<?> cls) {
                        return checker.effectChecker != null
                                ? checker.effectChecker.isJavaClassDeeplyImmutable(cls)
                                : JavaEffectResolver.isJavaClassDeeplyImmutable(
                                        cls,
                                        checker.pass.hostEffects,
                                        checker.effectModifiers.localAxioms());
                    }

                    @Override
                    public boolean isJavaClassSend(Class<?> cls) {
                        return isJavaClassImmutable(cls)
                                || (checker.effectChecker != null
                                        ? checker.effectChecker.isJavaClassSend(cls)
                                        : AxiomRegistry.current().isSend(cls));
                    }

                    @Override
                    public boolean isJavaClassSync(Class<?> cls) {
                        return isJavaClassImmutable(cls)
                                || (checker.effectChecker != null
                                        ? checker.effectChecker.isJavaClassSync(cls)
                                        : AxiomRegistry.current().isSync(cls));
                    }

                    @Override
                    public Type memberType(TypeDescriptor node, TypeDescriptor.Member member) {
                        return checker.memberType(node, member);
                    }

                    @Override
                    public Type probeMemberType(TypeDescriptor node, TypeDescriptor.Member member) {
                        return checker.memberType(node, member, true);
                    }

                    @Override
                    public Map<TypeVar, Type> instanceEnv(InstanceType instance) {
                        return checker.algebra.instanceEnv(instance);
                    }

                    @Override
                    public boolean capturesEnclosing(TypeDescriptor node) {
                        return checker.capturesEnclosing(node);
                    }

                    @Override
                    public List<CallableParam> keptParameters(TypeDescriptor node) {
                        return checker.keptParameters(node);
                    }

                    @Override
                    public boolean capturesOnlyBorrowedMethodThis(TypeDescriptor node) {
                        return checker.capturesOnlyBorrowedMethodThis(node);
                    }
                });
    }

    static LoweringContext createLoweringContext(TypeChecker checker, TypedProgramTree tree) {
        return new LoweringContext() {
            @Override
            public TypedProgramTree tree() {
                return tree;
            }

            @Override
            public LoweringSink sink() {
                return checker.pass.loweringSink;
            }

            @Override
            public TypeAlgebra algebra() {
                return checker.algebra;
            }

            @Override
            public Type memberType(TypeDescriptor owner, TypeDescriptor.Member member) {
                return checker.memberType(owner, member);
            }

            @Override
            public List<TypeVar> typeVarsOf(TypeDescriptor node) {
                return checker.annotator.typeVarsOf(node);
            }

            @Override
            public boolean isDeeplyImmutable(Type type) {
                return checker.isDeeplyImmutable(type);
            }

            @Override
            public boolean hasValueIdentity(Type type) {
                return checker.hasValueIdentity(type);
            }

            @Override
            public Capability exprCapability(int nodeId) {
                return checker.effectChecker != null
                        ? checker.effectChecker.capabilityOf(nodeId)
                        : null;
            }

            @Override
            public boolean isNonCyclicModule(ModuleDescriptor mod) {
                return checker.pass.analysis.isNonCyclicModule(mod);
            }

            @Override
            public boolean isNonCyclicNonDynamicTarget(ModuleDescriptor mod) {
                return checker.pass.analysis.isNonCyclicNonDynamicTarget(mod);
            }

            @Override
            public void onTypeHierarchy(String typeId, LoweringTargets.TypeHierarchyInfo info) {
                tree.lowering().setTypeHierarchy(typeId, info);
                checker.pass.analysis.hierarchy().setTypeHierarchy(typeId, info);
            }

            @Override
            public void finishTypeHierarchies() {
                if (checker.pass.analysis.moduleInterface() != null) {
                    checker.pass
                            .analysis
                            .moduleInterface()
                            .setTypeHierarchies(
                                    checker.pass.analysis.hierarchy().typeHierarchies());
                }
            }
        };
    }
}
