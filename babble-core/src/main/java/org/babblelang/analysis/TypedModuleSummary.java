package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.interop.AxiomData;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.CallableSummary;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.ModuleSummary;
import org.babblelang.analysis.model.ModuleSummary.CallableEffectTemplate;
import org.babblelang.analysis.model.ModuleSummary.ConstructorSignature;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.common.SourceSpan;

/**
 * Front-end module and REPL session summary combining the AST-free cross-module {@link
 * ModuleSummary} with exported Java interop axioms and optional REPL AST {@link Session} maps
 * ({@code BIP010} §4.6, {@code BIP010-D3}, {@code BIP098-D3}).
 */
final class TypedModuleSummary {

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

    static final TypedModuleSummary EMPTY =
            new TypedModuleSummary(ModuleSummary.EMPTY, AxiomData.AxiomTable.EMPTY, null);

    private final ModuleSummary summary;
    private final AxiomData.AxiomTable exportedAxioms;
    private final Session session;

    TypedModuleSummary(
            ModuleSummary summary, AxiomData.AxiomTable exportedAxioms, Session session) {
        this.summary = summary;
        this.exportedAxioms = exportedAxioms;
        this.session = session;
    }

    ModuleSummary moduleSummary() {
        return summary;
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
        Map<TypeDescriptor, List<TypeVar>> typeNodeVars = new IdentityHashMap<>();
        Map<TypeDescriptor, List<Type>> parentTypes = new IdentityHashMap<>();
        Map<TypeDescriptor, Map<String, Type>> memberTypes = new IdentityHashMap<>();
        Map<TypeDescriptor, Map<String, SourceSpan>> memberSpans = new IdentityHashMap<>();
        Map<TypeDescriptor, List<CallableParam>> constructorParams = new IdentityHashMap<>();
        Map<TypeDescriptor, CallableSummary> constructorSummaries = new IdentityHashMap<>();
        Map<TypeDescriptor, List<ConstructorSignature>> constructorSignatures =
                new IdentityHashMap<>();
        for (TypeNode node : pass.types) {
            TypeDescriptor desc = node.descriptor;
            List<TypeVar> vars = checker.annotator.typeVarsOf(desc);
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
                List<CallableParam> params = checker.constructorParameters(desc, 0);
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
                        List<CallableParam> cp = checker.constructorParameters(desc, ci);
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
        Map<FunctionType, CallableEffectTemplate> callableTemplates = new IdentityHashMap<>();
        if (checker.effectChecker != null) {
            for (Map.Entry<FunctionType, AstExpr.Fn> entry :
                    checker.walk.functionLiterals.entrySet()) {
                if (checker.inFile(entry.getValue())) {
                    CallableEffectTemplate tpl =
                            checker.buildCallableTemplate(entry.getValue(), entry.getKey());
                    if (tpl != null) {
                        callableTemplates.put(entry.getKey(), tpl);
                    }
                }
            }
            for (Type expType : exports.values()) {
                if (expType instanceof Type.Overloaded ov) {
                    for (FunctionType alt : ov.alternatives()) {
                        if (!callableTemplates.containsKey(alt)) {
                            CallableEffectTemplate importedTpl =
                                    checker.imported().callableTemplate(alt);
                            if (importedTpl != null) {
                                callableTemplates.put(alt, importedTpl);
                            }
                        }
                    }
                }
            }
        }
        ModuleSummary modSummary =
                new ModuleSummary(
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
                        callableTemplates);
        return new TypedModuleSummary(
                modSummary,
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
                    && !Type.isUnresolved(entry.getValue())
                    && entry.getValue() != Type.NULL) {
                frozen.put(entry.getKey(), entry.getValue());
            }
        }
        for (Map.Entry<AstNode, Type> entry :
                checker.slots.inferredSnapshot(SlotInference.DEFS).entrySet()) {
            if (checker.inFile(entry.getKey())
                    && !Type.isUnresolved(entry.getValue())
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
            if (!Type.isUnresolved(type) && type != Type.NULL) {
                frozen.put(member.declaration, type);
            }
        }
    }

    Map<String, Type> exports() {
        return summary.exports();
    }

    Map<String, Capability> exportCapabilities() {
        return summary.exportCapabilities();
    }

    Set<String> exactOverloadExports() {
        return summary.exactOverloadExports();
    }

    Session session() {
        return session;
    }

    Type exportType(String name) {
        return summary.exportType(name);
    }

    SourceSpan exportSpan(String name) {
        return summary.exportSpan(name);
    }

    SourceSpan memberSpan(TypeDescriptor node, String member) {
        return summary.memberSpan(node, member);
    }

    Object staticSingleton(String name) {
        return summary.staticSingleton(name);
    }

    List<TypeVar> typeVarsOf(TypeDescriptor node) {
        return summary.typeVarsOf(node);
    }

    List<Type> parentTypesOf(TypeDescriptor node) {
        return summary.parentTypesOf(node);
    }

    Type memberType(TypeDescriptor node, String name) {
        return summary.memberType(node, name);
    }

    List<CallableParam> constructorParams(TypeDescriptor node) {
        return summary.constructorParams(node);
    }

    CallableSummary constructorSummary(TypeDescriptor node) {
        return summary.constructorSummary(node);
    }

    List<ConstructorSignature> constructorSignatures(TypeDescriptor node) {
        return summary.constructorSignatures(node);
    }

    CallableEffectTemplate callableTemplate(FunctionType fn) {
        return summary.callableTemplate(fn);
    }

    AxiomData.AxiomTable exportedAxioms() {
        return exportedAxioms;
    }

    Map<TypeDescriptor, List<TypeVar>> typeNodeVarsMap() {
        return summary.typeNodeVarsMap();
    }

    Map<TypeDescriptor, List<Type>> parentTypesMap() {
        return summary.parentTypesMap();
    }

    Map<TypeDescriptor, Map<String, Type>> memberTypesMap() {
        return summary.memberTypesMap();
    }

    Map<TypeDescriptor, List<CallableParam>> constructorParamsMap() {
        return summary.constructorParamsMap();
    }

    Map<TypeDescriptor, CallableSummary> constructorSummariesMap() {
        return summary.constructorSummariesMap();
    }

    Map<TypeDescriptor, List<ConstructorSignature>> constructorSignaturesMap() {
        return summary.constructorSignaturesMap();
    }

    Map<FunctionType, CallableEffectTemplate> callableTemplatesMap() {
        return summary.callableTemplatesMap();
    }
}
