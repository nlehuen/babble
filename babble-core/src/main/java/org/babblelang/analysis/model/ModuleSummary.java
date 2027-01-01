package org.babblelang.analysis.model;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.common.SourceSpan;

/**
 * AST-free, reflection-free cross-module type and effect summary published by a finished module
 * ({@code BIP010} §4.6, {@code BIP010-D3}, {@code BIP098-D3}).
 *
 * <p>REPL AST session maps and module-exported Java interop axioms remain in the front-end wrapper
 * {@code TypedModuleSummary} inside {@code org.babblelang.analysis}.
 */
public final class ModuleSummary {

    /**
     * AST-free higher-order effect specialization template for an exported or session-committed
     * callable, backed by {@link SymbolicEffectSummary} ({@code BIP027-I4}). {@code sharedCapture}
     * says what it shares that another thread must not touch, or is null ({@code BIP054-D10}).
     */
    public record CallableEffectTemplate(SymbolicEffectSummary summary, String sharedCapture) {
        public CallableSummary base() {
            return summary.base;
        }
    }

    /** AST-free summary of one constructor overload ({@code BIP040}). */
    public record ConstructorSignature(
            boolean isPrimary,
            boolean isPrivate,
            List<CallableParam> params,
            CallableSummary summary) {
        public ConstructorSignature {
            params = params != null ? List.copyOf(params) : List.of();
        }
    }

    public static final ModuleSummary EMPTY =
            new ModuleSummary(
                    Map.of(), Map.of(), Set.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(),
                    Map.of(), Map.of(), Map.of(), Map.of(), Map.of());

    private final Map<String, Type> exports;
    private final Map<String, Capability> exportCapabilities;
    private final Set<String> exactOverloadExports;
    private final Map<String, SourceSpan> exportSpans;
    private final Map<String, Object> staticSingletons;
    private final Map<TypeDescriptor, List<TypeVar>> typeNodeVars;
    private final Map<TypeDescriptor, List<Type>> parentTypes;
    private final Map<TypeDescriptor, Map<String, Type>> memberTypes;
    private final Map<TypeDescriptor, Map<String, SourceSpan>> memberSpans;
    private final Map<TypeDescriptor, List<CallableParam>> constructorParams;
    private final Map<TypeDescriptor, CallableSummary> constructorSummaries;
    private final Map<TypeDescriptor, List<ConstructorSignature>> constructorSignatures;
    private final Map<FunctionType, CallableEffectTemplate> callableTemplates;

    public ModuleSummary(
            Map<String, Type> exports,
            Map<String, Capability> exportCapabilities,
            Set<String> exactOverloadExports,
            Map<String, SourceSpan> exportSpans,
            Map<String, Object> staticSingletons,
            Map<TypeDescriptor, List<TypeVar>> typeNodeVars,
            Map<TypeDescriptor, List<Type>> parentTypes,
            Map<TypeDescriptor, Map<String, Type>> memberTypes,
            Map<TypeDescriptor, Map<String, SourceSpan>> memberSpans,
            Map<TypeDescriptor, List<CallableParam>> constructorParams,
            Map<TypeDescriptor, CallableSummary> constructorSummaries,
            Map<TypeDescriptor, List<ConstructorSignature>> constructorSignatures,
            Map<FunctionType, CallableEffectTemplate> callableTemplates) {
        this.exports = Map.copyOf(exports);
        this.exportCapabilities = Map.copyOf(exportCapabilities);
        this.exactOverloadExports = Set.copyOf(exactOverloadExports);
        this.exportSpans = Map.copyOf(exportSpans);
        this.staticSingletons = Map.copyOf(staticSingletons);
        this.typeNodeVars = typeNodeVars;
        this.parentTypes = parentTypes;
        this.memberTypes = memberTypes;
        this.memberSpans = memberSpans;
        this.constructorParams = constructorParams;
        this.constructorSummaries = constructorSummaries;
        this.constructorSignatures = constructorSignatures;
        this.callableTemplates = callableTemplates;
    }

    public Map<String, Type> exports() {
        return exports;
    }

    public Map<String, Capability> exportCapabilities() {
        return exportCapabilities;
    }

    public Set<String> exactOverloadExports() {
        return exactOverloadExports;
    }

    public Type exportType(String name) {
        return exports.get(name);
    }

    public SourceSpan exportSpan(String name) {
        return exportSpans.get(name);
    }

    public SourceSpan memberSpan(TypeDescriptor node, String member) {
        Map<String, SourceSpan> spans = memberSpans.get(node);
        return spans != null ? spans.get(member) : null;
    }

    public Object staticSingleton(String name) {
        return staticSingletons.get(name);
    }

    public List<TypeVar> typeVarsOf(TypeDescriptor node) {
        return typeNodeVars.get(node);
    }

    public List<Type> parentTypesOf(TypeDescriptor node) {
        return parentTypes.get(node);
    }

    public Type memberType(TypeDescriptor node, String name) {
        Map<String, Type> map = memberTypes.get(node);
        return map != null ? map.get(name) : null;
    }

    public List<CallableParam> constructorParams(TypeDescriptor node) {
        return constructorParams.get(node);
    }

    public CallableSummary constructorSummary(TypeDescriptor node) {
        return constructorSummaries.get(node);
    }

    public List<ConstructorSignature> constructorSignatures(TypeDescriptor node) {
        return constructorSignatures.get(node);
    }

    public CallableEffectTemplate callableTemplate(FunctionType fn) {
        return callableTemplates.get(fn);
    }

    public Map<TypeDescriptor, List<TypeVar>> typeNodeVarsMap() {
        return typeNodeVars;
    }

    public Map<TypeDescriptor, List<Type>> parentTypesMap() {
        return parentTypes;
    }

    public Map<TypeDescriptor, Map<String, Type>> memberTypesMap() {
        return memberTypes;
    }

    public Map<TypeDescriptor, List<CallableParam>> constructorParamsMap() {
        return constructorParams;
    }

    public Map<TypeDescriptor, CallableSummary> constructorSummariesMap() {
        return constructorSummaries;
    }

    public Map<TypeDescriptor, List<ConstructorSignature>> constructorSignaturesMap() {
        return constructorSignatures;
    }

    public Map<FunctionType, CallableEffectTemplate> callableTemplatesMap() {
        return callableTemplates;
    }
}
