package org.babblelang.analysis;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedFieldDecl;
import org.babblelang.analysis.typed.TypedParam;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.analysis.typed.TypedTypeDecl;
import org.babblelang.common.SourceSpan;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.diagnostics.DiagnosticCode;
import org.babblelang.parser.BabbleParser;

/**
 * Static visibility, type-parameter shadowing, and field-hiding checks ({@code BIP066-P5}):
 *
 * <ul>
 *   <li>{@code E0125} ({@code ExposedPrivateType}): an {@code export def} function, value, type
 *       alias, or nominal type signature exposes a file-local nominal Babble type that is not
 *       exported by the module.
 *   <li>{@code W0021} ({@code TypeParameterShadowing}): a generic type parameter {@code of T}
 *       shadows an enclosing in-scope type parameter or nominal type / type alias.
 *   <li>{@code W0022} ({@code HidingField}): a class, record, object, or interface declares a field
 *       with the same name as a non-{@code private} inherited field or an enclosing nominal type's
 *       field.
 * </ul>
 */
final class DeclarationHygieneChecks {
    private final TypeChecker checker;
    private final TypedProgramTree tree;
    private final String sourceName;
    private final Set<TypeDescriptor> exportedLocalDescriptors =
            Collections.newSetFromMap(new IdentityHashMap<>());

    private DeclarationHygieneChecks(TypeChecker checker, TypedProgramTree tree) {
        this.checker = checker;
        this.tree = tree;
        this.sourceName = checker.pass.analysis.sourceName();
    }

    static void analyze(TypeChecker checker, TypedProgramTree tree) {
        if (checker == null || checker.file == null || tree == null) {
            return;
        }
        new DeclarationHygieneChecks(checker, tree).run();
    }

    private void run() {
        collectExportedLocalDescriptors();
        checkExposedPrivateTypes();
        if (checker.diagSink.diagnostics.isEmpty()) {
            checkTypeParameterShadowing(checker.file);
            checkHidingFields();
        }
    }

    // ---------------------------------------------------------------- E0125: ExposedPrivateType

    private void collectExportedLocalDescriptors() {
        for (BabbleParser.ExpressionContext expr : checker.file.expression()) {
            if (!(expr instanceof BabbleParser.DefExpressionContext def)
                    || def.EXPORT() == null
                    || !checker.inFile(def)) {
                continue;
            }
            Type declType = checker.typeOfDeclaration(def);
            if (declType instanceof Type.ClassValue cv && cv.descriptor() != null) {
                exportedLocalDescriptors.add(cv.descriptor());
            } else if (declType instanceof Type.Instance inst
                    && inst.descriptor() != null
                    && def.value != null
                    && ScopeAnalysis.unwrap(def.value)
                            instanceof BabbleParser.ObjectExpressionContext) {
                exportedLocalDescriptors.add(inst.descriptor());
            }
        }
    }

    private void checkExposedPrivateTypes() {
        for (BabbleParser.ExpressionContext expr : checker.file.expression()) {
            if (!(expr instanceof BabbleParser.DefExpressionContext def)
                    || def.EXPORT() == null
                    || !checker.inFile(def)
                    || checker.hasDiagnosticIn(def)) {
                continue;
            }
            String exportName = def.name.getText();
            SourceSpan defSpan = AstSpans.of(sourceName, def);
            if (def.value instanceof BabbleParser.TypeAliasExpressionContext) {
                Type aliasType = checker.annotator.aliasOf(def);
                if (aliasType instanceof Type.TypeAlias alias) {
                    for (Type.TypeVar tv : alias.typeParameters()) {
                        if (reportIfExposed(exportName, tv.bound(), defSpan)) {
                            break;
                        }
                    }
                    reportIfExposed(exportName, alias.aliased(), defSpan);
                }
                continue;
            }
            Type declType = checker.typeOfDeclaration(def);
            if (declType instanceof Type.ClassValue cv && cv.descriptor() != null) {
                checkExportedNominalType(exportName, cv.descriptor(), defSpan);
            } else if (declType instanceof Type.Instance inst
                    && inst.descriptor() != null
                    && def.value != null
                    && ScopeAnalysis.unwrap(def.value)
                            instanceof BabbleParser.ObjectExpressionContext) {
                checkExportedNominalType(exportName, inst.descriptor(), defSpan);
            } else {
                reportIfExposed(exportName, declType, defSpan);
            }
        }
    }

    private void checkExportedNominalType(
            String exportName, TypeDescriptor desc, SourceSpan fallbackSpan) {
        TypeNode localNode = checker.pass.typeNode(desc);
        if (localNode == null || !checker.inFile(localNode.ctx)) {
            return;
        }
        for (Type.TypeVar tv : checker.annotator.typeVarsOf(desc)) {
            if (reportIfExposed(exportName, tv.bound(), fallbackSpan)) {
                return;
            }
        }
        for (int i = 0; i < desc.parents.size(); i++) {
            Type parentType = checker.annotator.parentAnnotation(desc, i);
            if (reportIfExposed(exportName, parentType, fallbackSpan)) {
                return;
            }
        }
        TypedTypeDecl td = tree.typeDeclByNodeId(localNode.id);
        if (td == null) {
            return;
        }
        for (TypedCallable ctor : td.inits()) {
            if (ctor.isPrivate()) {
                continue;
            }
            for (TypedParam p : ctor.params()) {
                SourceSpan sp = resolveSpan(p.span(), fallbackSpan);
                if (reportIfExposed(exportName, p.type(), sp)) {
                    return;
                }
            }
        }
        for (TypedFieldDecl f : td.fields()) {
            if (!f.isPrivate()) {
                SourceSpan sp = resolveSpan(f.span(), fallbackSpan);
                if (reportIfExposed(exportName, f.type(), sp)) {
                    return;
                }
            }
        }
        for (TypedFieldDecl sf : td.staticFields()) {
            if (!sf.isPrivate()) {
                SourceSpan sp = resolveSpan(sf.span(), fallbackSpan);
                if (reportIfExposed(exportName, sf.type(), sp)) {
                    return;
                }
            }
        }
    }

    private boolean reportIfExposed(String exportName, Type type, SourceSpan atSpan) {
        TypeDescriptor exposed = findFirstUnexportedLocalType(type);
        if (exposed == null) {
            return false;
        }
        TypeNode localNode = checker.pass.typeNode(exposed);
        Diagnostic.Builder b =
                Diagnostic.error(
                                DiagnosticCode.E0125,
                                "Exported declaration '"
                                        + exportName
                                        + "' exposes non-exported type '"
                                        + exposed.name
                                        + "' in its public signature",
                                atSpan)
                        .primaryLabel("exposes non-exported type '" + exposed.name + "'")
                        .help(
                                "export '"
                                        + exposed.name
                                        + "' as well or widen the signature to an exported"
                                        + " interface or type");
        if (localNode != null && localNode.ctx != null && checker.inFile(localNode.ctx)) {
            b.secondary(
                    AstSpans.of(sourceName, localNode.ctx),
                    "'" + exposed.name + "' is declared here without 'export'");
        }
        checker.diagSink.addDiagnostic(b.build());
        return true;
    }

    private TypeDescriptor findFirstUnexportedLocalType(Type type) {
        if (type == null || type == Type.ERROR || type == Type.NOTHING) {
            return null;
        }
        TypeDescriptor[] found = {null};
        Type.anyMatch(
                type,
                t -> {
                    if (t instanceof Type.Instance inst && isUnexportedLocal(inst.descriptor())) {
                        found[0] = inst.descriptor();
                        return true;
                    }
                    if (t instanceof Type.ClassValue cv) {
                        if (isUnexportedLocal(cv.descriptor())) {
                            found[0] = cv.descriptor();
                            return true;
                        }
                        for (Type ta : cv.typeArguments()) {
                            TypeDescriptor sub = findFirstUnexportedLocalType(ta);
                            if (sub != null) {
                                found[0] = sub;
                                return true;
                            }
                        }
                    } else if (t instanceof Type.Function fn) {
                        for (Type.TypeVar tv : fn.typeParameters()) {
                            TypeDescriptor sub = findFirstUnexportedLocalType(tv.bound());
                            if (sub != null) {
                                found[0] = sub;
                                return true;
                            }
                        }
                    }
                    return false;
                });
        return found[0];
    }

    private boolean isUnexportedLocal(TypeDescriptor desc) {
        if (desc == null || exportedLocalDescriptors.contains(desc)) {
            return false;
        }
        TypeNode node = checker.pass.typeNode(desc);
        return node != null && node.ctx != null && checker.inFile(node.ctx);
    }

    // ---------------------------------------------------------------- W0021:
    // TypeParameterShadowing

    private void checkTypeParameterShadowing(ParseTree node) {
        if (node == null) {
            return;
        }
        if (node instanceof BabbleParser.DefExpressionContext def
                && def.typeParameters() != null
                && checker.inFile(def)) {
            checkTypeParamsAt(def.typeParameters(), def.getParent(), checker.scopeOf(def), def);
        } else if (node instanceof BabbleParser.FunctionLiteralContext fn
                && fn.typeParameters() != null
                && checker.inFile(fn)) {
            ScopeNode fnScope = checker.scopeOf(fn);
            ScopeNode outerScope =
                    fnScope != null && fnScope.owner == fn ? fnScope.parent : fnScope;
            checkTypeParamsAt(fn.typeParameters(), fn.getParent(), outerScope, owningDef(fn));
        } else if (node instanceof BabbleParser.FunctionTypeContext fnType
                && fnType.typeParameters() != null
                && checker.inFile(fnType)) {
            checkTypeParamsAt(
                    fnType.typeParameters(), fnType.getParent(), checker.scopeOf(fnType), null);
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            checkTypeParameterShadowing(node.getChild(i));
        }
    }

    private void checkTypeParamsAt(
            BabbleParser.TypeParametersContext tpCtx,
            ParserRuleContext outerAt,
            ScopeNode outerScope,
            BabbleParser.DefExpressionContext selfDef) {
        List<TerminalNode> ids = ScopeAnalysis.typeParamIds(tpCtx);
        SourceSpan span = AstSpans.of(sourceName, tpCtx);
        for (TerminalNode id : ids) {
            String name = id.getText();
            if (name == null || name.isEmpty() || name.startsWith("_")) {
                continue;
            }
            Type.TypeVar outerTv =
                    outerScope != null
                            ? checker.annotator.resolveTypeVar(name, outerAt, outerScope)
                            : null;
            if (outerTv != null) {
                checker.diagSink.addWarning(
                        Diagnostic.warning(
                                        DiagnosticCode.W0021,
                                        "Type parameter '"
                                                + name
                                                + "' shadows enclosing type parameter '"
                                                + name
                                                + "'",
                                        span)
                                .primaryLabel("shadows enclosing type parameter '" + name + "'")
                                .help("rename this type parameter so '" + name + "' stays distinct")
                                .build());
                continue;
            }
            if (outerScope == null) {
                continue;
            }
            Object resolved = TypeChecker.resolveName(null, name, outerScope);
            if (resolved instanceof BabbleParser.DefExpressionContext def
                    && def != selfDef
                    && !checker.isReassigned(def)
                    && isTypeLikeDef(def)) {
                Diagnostic.Builder b =
                        Diagnostic.warning(
                                        DiagnosticCode.W0021,
                                        "Type parameter '"
                                                + name
                                                + "' shadows in-scope type '"
                                                + name
                                                + "'",
                                        span)
                                .primaryLabel("shadows type '" + name + "'")
                                .help("choose a distinct type parameter name");
                if (checker.inFile(def)) {
                    b.secondary(
                            AstSpans.of(sourceName, def), "type '" + name + "' is declared here");
                }
                checker.diagSink.addWarning(b.build());
            }
        }
    }

    private boolean isTypeLikeDef(BabbleParser.DefExpressionContext def) {
        if (def.value instanceof BabbleParser.TypeAliasExpressionContext) {
            return true;
        }
        Type t = checker.typeOfDeclaration(def);
        return t instanceof Type.ClassValue
                || t instanceof Type.JavaClassValue
                || t instanceof Type.TypeAlias;
    }

    private static BabbleParser.DefExpressionContext owningDef(ParserRuleContext expr) {
        ParserRuleContext cur = expr;
        while (ScopeAnalysis.parent(cur) instanceof BabbleParser.BlockExpressionContext blk
                && blk.block().expression().size() == 1) {
            cur = blk;
        }
        if (ScopeAnalysis.parent(cur) instanceof BabbleParser.DefExpressionContext def
                && ScopeAnalysis.isDefValue(def, cur)) {
            return def;
        }
        return null;
    }

    // ---------------------------------------------------------------- W0022: HidingField

    private void checkHidingFields() {
        for (TypeNode node : checker.pass.types) {
            if (node.ctx == null || !checker.inFile(node.ctx)) {
                continue;
            }
            for (TypeNode.Member m : node.members.values()) {
                checkFieldMember(node, m, false);
            }
            for (TypeNode.Member sm : node.statics.values()) {
                checkFieldMember(node, sm, true);
            }
        }
    }

    private void checkFieldMember(TypeNode node, TypeNode.Member m, boolean isStatic) {
        if (m.isMethod()
                || m.hasFunction()
                || m.isOverload()
                || m.name == null
                || m.name.startsWith("_")) {
            return;
        }
        if (node.isEnum()
                && (m.declaration == node.ctx
                        || (m.declaration instanceof BabbleParser.DefExpressionContext def
                                && checker.pass.enumConstantDefs.containsKey(def)))) {
            return;
        }
        ParserRuleContext at = m.declaration != null ? m.declaration : node.ctx;
        if (!checker.inFile(at)) {
            return;
        }
        SourceSpan span = AstSpans.of(sourceName, at);

        String hiddenInherited = findHiddenInheritedFieldOwner(node.descriptor, m.name, isStatic);
        if (hiddenInherited != null) {
            checker.diagSink.addWarning(
                    Diagnostic.warning(
                                    DiagnosticCode.W0022,
                                    "Field '"
                                            + m.name
                                            + "' on '"
                                            + node.name
                                            + "' hides inherited field '"
                                            + m.name
                                            + "' of '"
                                            + hiddenInherited
                                            + "'",
                                    span)
                            .primaryLabel("hides '" + hiddenInherited + "." + m.name + "'")
                            .help("rename '" + m.name + "' to avoid hiding the inherited field")
                            .build());
            return;
        }

        if (!isStatic && implementsInterfaceProperty(node.descriptor, m.name)) {
            return;
        }

        TypeNode enclosingOwner = findEnclosingTypeWithField(node, m.name);
        if (enclosingOwner != null) {
            checker.diagSink.addWarning(
                    Diagnostic.warning(
                                    DiagnosticCode.W0022,
                                    "Field '"
                                            + m.name
                                            + "' on '"
                                            + node.name
                                            + "' hides field '"
                                            + m.name
                                            + "' of enclosing type '"
                                            + enclosingOwner.name
                                            + "'",
                                    span)
                            .primaryLabel(
                                    "hides enclosing field '"
                                            + enclosingOwner.name
                                            + "."
                                            + m.name
                                            + "'")
                            .help(
                                    "rename '"
                                            + m.name
                                            + "' so the enclosing field stays unambiguous")
                            .build());
        }
    }

    private static String findHiddenInheritedFieldOwner(
            TypeDescriptor desc, String fieldName, boolean isStatic) {
        if (desc == null || desc.parents.isEmpty()) {
            return null;
        }
        Queue<Object> queue = new ArrayDeque<>(desc.parents);
        Set<Object> visited = new HashSet<>(desc.parents);
        while (!queue.isEmpty()) {
            Object parent = queue.poll();
            if (parent instanceof TypeDescriptor pDesc) {
                TypeDescriptor.Member pStatic = pDesc.statics.get(fieldName);
                if (pStatic != null
                        && !pStatic.isPrivate()
                        && !pStatic.isMethod()
                        && !pStatic.hasFunction
                        && !pStatic.isOverload) {
                    return pDesc.name;
                }
                if (!isStatic && !pDesc.isInterface()) {
                    TypeDescriptor.Member pMem = pDesc.members.get(fieldName);
                    if (pMem != null
                            && !pMem.isPrivate()
                            && !pMem.isMethod()
                            && !pMem.hasFunction
                            && !pMem.isOverload) {
                        return pDesc.name;
                    }
                }
                for (Object gp : pDesc.parents) {
                    if (gp != null && visited.add(gp)) {
                        queue.add(gp);
                    }
                }
            } else if (parent instanceof Class<?> jCls) {
                for (Field jf : jCls.getFields()) {
                    if (jf.getName().equals(fieldName)
                            && (Modifier.isStatic(jf.getModifiers()) || !isStatic)) {
                        return jf.getDeclaringClass().getSimpleName();
                    }
                }
            }
        }
        return null;
    }

    private static boolean implementsInterfaceProperty(TypeDescriptor desc, String fieldName) {
        if (desc == null || desc.parents.isEmpty()) {
            return false;
        }
        Queue<Object> queue = new ArrayDeque<>(desc.parents);
        Set<Object> visited = new HashSet<>(desc.parents);
        while (!queue.isEmpty()) {
            Object parent = queue.poll();
            if (parent instanceof TypeDescriptor pDesc && pDesc.isInterface()) {
                if (pDesc.members.containsKey(fieldName)) {
                    return true;
                }
                for (Object gp : pDesc.parents) {
                    if (gp != null && visited.add(gp)) {
                        queue.add(gp);
                    }
                }
            }
        }
        return false;
    }

    private TypeNode findEnclosingTypeWithField(TypeNode inner, String fieldName) {
        ScopeNode start = checker.scopeOf(inner.ctx);
        boolean staticBoundary = false;
        for (ScopeNode s = start; s != null; s = s.parent) {
            if (s.type == inner) {
                continue;
            }
            if (s.kind == ScopeNode.Kind.STATIC_BODY && s.type != null) {
                if (hasDataField(s.type.statics.get(fieldName))) {
                    return s.type;
                }
                staticBoundary = true;
            } else if ((s.kind == ScopeNode.Kind.CLASS_BODY
                            || s.kind == ScopeNode.Kind.INTERFACE_BODY
                            || s.kind == ScopeNode.Kind.INIT_BODY)
                    && s.type != null) {
                if (!staticBoundary && hasDataField(s.type.members.get(fieldName))) {
                    return s.type;
                }
                if (hasDataField(s.type.statics.get(fieldName))) {
                    return s.type;
                }
            }
        }
        return null;
    }

    private static boolean hasDataField(TypeNode.Member m) {
        return m != null && !m.isMethod() && !m.hasFunction() && !m.isOverload();
    }

    private SourceSpan resolveSpan(SourceSpan candidate, SourceSpan fallback) {
        if (candidate == null || !candidate.hasLocation()) {
            return fallback;
        }
        return candidate.sourceName() == null && sourceName != null
                ? candidate.withSourceName(sourceName)
                : candidate;
    }
}
