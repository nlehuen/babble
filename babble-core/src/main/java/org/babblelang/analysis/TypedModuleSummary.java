package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.common.SourceSpan;

/**
 * AST-detached, immutable type and effect summary published by a finished module (or committed REPL
 * input) so importers and subsequent inputs never retain another file's {@link TypeChecker}, {@link
 * EffectChecker}, or AST ({@code BIP010} §4.6, {@code BIP010-D3}).
 */
final class TypedModuleSummary {

    /**
     * AST-free higher-order effect specialization template for an exported or session-committed
     * callable, backed by {@link SymbolicEffectSummary} ({@code BIP027-I4}).
     */
    record CallableEffectTemplate(SymbolicEffectSummary summary) {
        CallableSummary base() {
            return summary.base;
        }
    }

    /**
     * What the following inputs of a session read of an input's declarations: the types of its defs
     * and parameters and of its members, its static singletons, and its effects.
     */
    record Session(
            Map<AstNode, Type> declarationTypes,
            Map<AstNode, Capability> declarationCapabilities,
            Map<AstNode, Type> memberTypes,
            Map<AstNode, Object> staticSingletons,
            AxiomData.AxiomTable axioms,
            Map<AstNode, CallableSummary> callableSummaries) {}

    /** AST-free summary of one constructor overload ({@code BIP040}). */
    record ConstructorSignature(
            boolean isPrimary,
            boolean isPrivate,
            List<Type.Parameter> params,
            CallableSummary summary) {
        ConstructorSignature {
            params = params != null ? List.copyOf(params) : List.of();
        }
    }

    static final TypedModuleSummary EMPTY =
            new TypedModuleSummary(
                    Map.of(),
                    Map.of(),
                    Set.of(),
                    Map.of(),
                    Map.of(),
                    Map.of(),
                    Map.of(),
                    Map.of(),
                    Map.of(),
                    Map.of(),
                    Map.of(),
                    Map.of(),
                    Map.of(),
                    AxiomData.AxiomTable.EMPTY,
                    null);

    private final Map<String, Type> exports;
    private final Map<String, Capability> exportCapabilities;
    private final Set<String> exactOverloadExports;
    private final Map<String, SourceSpan> exportSpans;
    private final Map<String, Object> staticSingletons;
    private final Map<TypeDescriptor, List<Type.TypeVar>> typeNodeVars;
    private final Map<TypeDescriptor, List<Type>> parentTypes;
    private final Map<TypeDescriptor, Map<String, Type>> memberTypes;
    private final Map<TypeDescriptor, Map<String, SourceSpan>> memberSpans;
    private final Map<TypeDescriptor, List<Type.Parameter>> constructorParams;
    private final Map<TypeDescriptor, CallableSummary> constructorSummaries;
    private final Map<TypeDescriptor, List<ConstructorSignature>> constructorSignatures;
    private final Map<Type.Function, CallableEffectTemplate> callableTemplates;
    private final AxiomData.AxiomTable exportedAxioms;
    private final Session session;

    TypedModuleSummary(
            Map<String, Type> exports,
            Map<String, Capability> exportCapabilities,
            Set<String> exactOverloadExports,
            Map<String, SourceSpan> exportSpans,
            Map<String, Object> staticSingletons,
            Map<TypeDescriptor, List<Type.TypeVar>> typeNodeVars,
            Map<TypeDescriptor, List<Type>> parentTypes,
            Map<TypeDescriptor, Map<String, Type>> memberTypes,
            Map<TypeDescriptor, Map<String, SourceSpan>> memberSpans,
            Map<TypeDescriptor, List<Type.Parameter>> constructorParams,
            Map<TypeDescriptor, CallableSummary> constructorSummaries,
            Map<TypeDescriptor, List<ConstructorSignature>> constructorSignatures,
            Map<Type.Function, CallableEffectTemplate> callableTemplates,
            AxiomData.AxiomTable exportedAxioms,
            Session session) {
        this.session = session;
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
        this.exportedAxioms = exportedAxioms;
    }

    /**
     * The summary of the file {@code checker} analysed: its exports and static singletons, its
     * classes and interfaces, the effect templates of its callables, and, for a session input, what
     * the following inputs read of its declarations.
     */
    static TypedModuleSummary build(BlockScopes pass, TypeChecker checker, StaticRefs refs) {
        String sourceName = pass.analysis.sourceName();
        Map<String, Type> exports = new LinkedHashMap<>();
        Map<String, Capability> exportCapabilities = new LinkedHashMap<>();
        Set<String> exactOverloadExports = new LinkedHashSet<>();
        Map<String, SourceSpan> exportSpans = new LinkedHashMap<>();
        Map<String, Object> staticSingletons = new LinkedHashMap<>();
        for (Map.Entry<String, AstNode> entry : pass.fileScope.names.entrySet()) {
            String name = entry.getKey();
            AstNode decl = entry.getValue();
            Type t = checker.typeOfDeclaration(decl);
            if (t != null) {
                exports.put(name, t);
            }
            Capability cap = checker.exportCapability(decl);
            if (cap != null) {
                exportCapabilities.put(name, cap);
            }
            if (decl instanceof AstExpr.Def def
                    && !def.isVar()
                    && def.typeAnnotation() == null
                    && checker.callableTyper.isExactOverloadSetExpr(def.value())) {
                exactOverloadExports.add(name);
            }
            if (decl != null) {
                SourceSpan sp = AstSpans.of(sourceName, decl);
                if (sp.hasLocation()) {
                    exportSpans.put(name, sp);
                }
            }
            if (decl instanceof AstExpr.Def def && !checker.isReassigned(def)) {
                Object ref = refs.freeze(refs.resolve(def.value(), 0));
                if (ref != null) {
                    staticSingletons.put(name, ref);
                }
            }
        }
        Map<TypeDescriptor, List<Type.TypeVar>> typeNodeVars = new IdentityHashMap<>();
        Map<TypeDescriptor, List<Type>> parentTypes = new IdentityHashMap<>();
        Map<TypeDescriptor, Map<String, Type>> memberTypes = new IdentityHashMap<>();
        Map<TypeDescriptor, Map<String, SourceSpan>> memberSpans = new IdentityHashMap<>();
        Map<TypeDescriptor, List<Type.Parameter>> constructorParams = new IdentityHashMap<>();
        Map<TypeDescriptor, CallableSummary> constructorSummaries = new IdentityHashMap<>();
        Map<TypeDescriptor, List<ConstructorSignature>> constructorSignatures =
                new IdentityHashMap<>();
        for (TypeNode node : pass.types) {
            TypeDescriptor desc = node.descriptor;
            List<Type.TypeVar> vars = checker.annotator.typeVarsOf(desc);
            if (!vars.isEmpty()) {
                typeNodeVars.put(desc, vars);
            }
            if (!desc.parents.isEmpty()) {
                List<Type> parents = new ArrayList<>(desc.parents.size());
                for (int i = 0; i < desc.parents.size(); i++) {
                    parents.add(checker.annotator.parentAnnotation(desc, i));
                }
                parentTypes.put(desc, List.copyOf(parents));
            }
            Map<String, Type> members = new LinkedHashMap<>();
            Map<String, SourceSpan> mSpans = new LinkedHashMap<>();
            for (TypeDescriptor.Member m : desc.members.values()) {
                Type t = checker.memberType(desc, m);
                if (t != null) {
                    members.put(m.name, t);
                }
                TypeNode.Member astMember = node.members.get(m.name);
                if (astMember != null && astMember.declaration != null) {
                    SourceSpan sp = AstSpans.of(sourceName, astMember.declaration);
                    if (sp.hasLocation()) {
                        mSpans.put(m.name, sp);
                    }
                }
            }
            for (TypeDescriptor.Member m : desc.statics.values()) {
                Type t = checker.memberType(desc, m);
                if (t != null) {
                    members.put(m.name, t);
                }
                TypeNode.Member astMember = node.statics.get(m.name);
                if (astMember != null && astMember.declaration != null) {
                    SourceSpan sp = AstSpans.of(sourceName, astMember.declaration);
                    if (sp.hasLocation()) {
                        mSpans.put(m.name, sp);
                    }
                }
            }
            if (!members.isEmpty()) {
                memberTypes.put(desc, Map.copyOf(members));
            }
            if (!mSpans.isEmpty()) {
                memberSpans.put(desc, Map.copyOf(mSpans));
            }
            if (node.ctx instanceof AstExpr.ClassDef) {
                List<Type.Parameter> params = checker.constructorParameters(desc, 0);
                if (params != null) {
                    constructorParams.put(desc, List.copyOf(params));
                }
                if (checker.effectChecker != null) {
                    CallableSummary cs = checker.effectChecker.constructorSummary(desc, 0);
                    if (cs != null) {
                        constructorSummaries.put(desc, cs);
                    }
                }
                int ctorCount = desc.constructors.size();
                if (ctorCount > 0) {
                    List<ConstructorSignature> sigs = new ArrayList<>(ctorCount);
                    for (int ci = 0; ci < ctorCount; ci++) {
                        TypeDescriptor.Constructor c = desc.constructors.get(ci);
                        List<Type.Parameter> cp = checker.constructorParameters(desc, ci);
                        CallableSummary csum =
                                checker.effectChecker != null
                                        ? checker.effectChecker.constructorSummary(desc, ci)
                                        : null;
                        sigs.add(new ConstructorSignature(c.isPrimary, c.isPrivate, cp, csum));
                    }
                    constructorSignatures.put(desc, List.copyOf(sigs));
                }
            }
        }
        Map<Type.Function, TypedModuleSummary.CallableEffectTemplate> callableTemplates =
                new IdentityHashMap<>();
        if (checker.effectChecker != null) {
            for (Map.Entry<Type.Function, AstExpr.Fn> entry :
                    checker.walk.functionLiterals.entrySet()) {
                if (checker.inFile(entry.getValue())) {
                    TypedModuleSummary.CallableEffectTemplate tpl =
                            checker.buildCallableTemplate(entry.getValue(), entry.getKey());
                    if (tpl != null) {
                        callableTemplates.put(entry.getKey(), tpl);
                    }
                }
            }
            for (Type expType : exports.values()) {
                if (expType instanceof Type.Overloaded ov) {
                    for (Type.Function alt : ov.alternatives()) {
                        if (!callableTemplates.containsKey(alt)) {
                            TypedModuleSummary.CallableEffectTemplate importedTpl =
                                    checker.imported().callableTemplate(alt);
                            if (importedTpl != null) {
                                callableTemplates.put(alt, importedTpl);
                            }
                        }
                    }
                }
            }
        }
        return new TypedModuleSummary(
                exports,
                exportCapabilities,
                exactOverloadExports,
                exportSpans,
                staticSingletons,
                typeNodeVars,
                parentTypes,
                memberTypes,
                memberSpans,
                constructorParams,
                constructorSummaries,
                constructorSignatures,
                callableTemplates,
                checker.exportedAxioms(),
                pass.session == null
                        ? null
                        : new Session(
                                frozenDeclarations(checker),
                                checker.committedDeclarationCapabilities(),
                                frozenMembers(pass, checker),
                                refs.frozenSingletons(),
                                checker.effectModifiers != null
                                        ? checker.effectModifiers.committedAxioms()
                                        : AxiomData.AxiomTable.EMPTY,
                                checker.effectChecker != null
                                        ? checker.committedCallableSummaries()
                                        : Map.of()));
    }

    private static Map<AstNode, Type> frozenDeclarations(TypeChecker checker) {
        Map<AstNode, Type> frozen = new IdentityHashMap<>();
        for (Map.Entry<AstNode, Type> entry : checker.walk.declarationTypes.entrySet()) {
            if (checker.inFile(entry.getKey())
                    && !TypeChecker.isUnresolved(entry.getValue())
                    && entry.getValue() != Type.NULL) {
                frozen.put(entry.getKey(), entry.getValue());
            }
        }
        for (Map.Entry<AstNode, Type> entry :
                checker.slots.inferredSnapshot(SlotInference.DEFS).entrySet()) {
            if (checker.inFile(entry.getKey())
                    && !TypeChecker.isUnresolved(entry.getValue())
                    && entry.getValue() != Type.NULL) {
                frozen.put(entry.getKey(), entry.getValue());
            }
        }
        return frozen;
    }

    private static Map<AstNode, Type> frozenMembers(BlockScopes pass, TypeChecker checker) {
        Map<AstNode, Type> frozen = new IdentityHashMap<>();
        for (TypeNode node : pass.types) {
            for (TypeNode.Member member : node.members.values()) {
                freezeMember(checker, node, member, frozen);
            }
            for (TypeNode.Member member : node.statics.values()) {
                freezeMember(checker, node, member, frozen);
            }
        }
        return frozen;
    }

    private static void freezeMember(
            TypeChecker checker,
            TypeNode owner,
            TypeNode.Member member,
            Map<AstNode, Type> frozen) {
        if (checker.inFile(member.declaration)) {
            Type type = checker.memberType(owner.descriptor, member.descriptor);
            if (!TypeChecker.isUnresolved(type) && type != Type.NULL) {
                frozen.put(member.declaration, type);
            }
        }
    }

    Map<String, Type> exports() {
        return exports;
    }

    /** The capability importers read each export with, by name. */
    Map<String, Capability> exportCapabilities() {
        return exportCapabilities;
    }

    Set<String> exactOverloadExports() {
        return exactOverloadExports;
    }

    /** The session part, or null when the file isn't a session input. */
    Session session() {
        return session;
    }

    Type exportType(String name) {
        return exports.get(name);
    }

    SourceSpan exportSpan(String name) {
        return exportSpans.get(name);
    }

    SourceSpan memberSpan(TypeDescriptor node, String member) {
        Map<String, SourceSpan> spans = memberSpans.get(node);
        return spans != null ? spans.get(member) : null;
    }

    Object staticSingleton(String name) {
        return staticSingletons.get(name);
    }

    List<Type.TypeVar> typeVarsOf(TypeDescriptor node) {
        return typeNodeVars.get(node);
    }

    List<Type> parentTypesOf(TypeDescriptor node) {
        return parentTypes.get(node);
    }

    Type memberType(TypeDescriptor node, String name) {
        Map<String, Type> map = memberTypes.get(node);
        return map != null ? map.get(name) : null;
    }

    List<Type.Parameter> constructorParams(TypeDescriptor node) {
        return constructorParams.get(node);
    }

    CallableSummary constructorSummary(TypeDescriptor node) {
        return constructorSummaries.get(node);
    }

    List<ConstructorSignature> constructorSignatures(TypeDescriptor node) {
        return constructorSignatures.get(node);
    }

    CallableEffectTemplate callableTemplate(Type.Function fn) {
        return callableTemplates.get(fn);
    }

    AxiomData.AxiomTable exportedAxioms() {
        return exportedAxioms;
    }

    Map<TypeDescriptor, List<Type.TypeVar>> typeNodeVarsMap() {
        return typeNodeVars;
    }

    Map<TypeDescriptor, List<Type>> parentTypesMap() {
        return parentTypes;
    }

    Map<TypeDescriptor, Map<String, Type>> memberTypesMap() {
        return memberTypes;
    }

    Map<TypeDescriptor, List<Type.Parameter>> constructorParamsMap() {
        return constructorParams;
    }

    Map<TypeDescriptor, CallableSummary> constructorSummariesMap() {
        return constructorSummaries;
    }

    Map<TypeDescriptor, List<ConstructorSignature>> constructorSignaturesMap() {
        return constructorSignatures;
    }

    Map<Type.Function, CallableEffectTemplate> callableTemplatesMap() {
        return callableTemplates;
    }
}
