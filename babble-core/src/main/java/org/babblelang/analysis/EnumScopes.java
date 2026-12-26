package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstFile;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstText;
import org.babblelang.ast.AstWalk;
import org.babblelang.common.ClassShape;

/**
 * Front-end scope, body-structure, forward-reference, and zero-capture checks for {@code enum}
 * declarations ({@code BIP056-D1}, {@code BIP056-D2}, {@code BIP056-D4}, {@code BIP056-D8}).
 *
 * <p>Kept separate from {@link BlockScopes} and {@link Resolver} so those files stay well below the
 * 2,000-LOC limit.
 */
final class EnumScopes {
    private EnumScopes() {}

    static final Set<String> RESERVED_CONSTANT_NAMES =
            Set.of(
                    "name",
                    "ordinal",
                    "value",
                    "values",
                    "valueOf",
                    "fromValue",
                    "toString",
                    "compareTo");

    static final Set<String> NON_OVERRIDABLE_METHODS = Set.of("equals", "hashCode", "compareTo");

    static final Set<String> RESERVED_METHOD_NAMES =
            Set.of("name", "ordinal", "value", "values", "valueOf", "fromValue");

    static final Set<String> BUILTIN_STATIC_NAMES = Set.of("values", "valueOf", "fromValue");

    /** Records that an {@link AstExpr.Def} inside an enum body is a constant or alias. */
    record EnumConstBinding(TypeNode owner, String canonicalName, int ordinal, boolean isAlias) {}

    static void visitEnumExpression(BlockScopes scopes, AstExpr.EnumDef ctx) {
        if (ctx.valueType() != null) {
            scopes.visit(ctx.valueType());
        }
        TypeNode type =
                scopes.newType(
                        ctx,
                        ClassShape.Kind.ENUM,
                        scopes.typeName(ctx, "enum"),
                        ctx.implementsList());
        type.enumValueTypeCtx = ctx.valueType();
        boolean hasValue = ctx.valueType() != null;

        // Pre-register built-in instance fields: name, ordinal, and (when `of T`) value.
        addBuiltinMember(type, false, "name", 0, ctx);
        addBuiltinMember(type, false, "ordinal", 0, ctx);
        if (hasValue) {
            addBuiltinMember(type, false, "value", 0, ctx);
        }

        // Pre-register built-in static methods: values, valueOf, and (when `of T`) fromValue.
        addBuiltinMember(type, true, "values", ClassShape.METHOD, ctx);
        addBuiltinMember(type, true, "valueOf", ClassShape.METHOD, ctx);
        if (hasValue) {
            addBuiltinMember(type, true, "fromValue", ClassShape.METHOD, ctx);
        }

        // First scan body statements for syntactic shape and collect all constant/alias names for
        // forward-reference diagnostics.
        List<AstExpr.Def> defs = new ArrayList<>();
        Set<String> allConstNames = new LinkedHashSet<>();
        for (AstExpr stmt : ctx.body().expressions()) {
            if (stmt instanceof AstExpr.Init) {
                throw BlockScopes.error("Enum cannot declare init constructors", stmt);
            }
            if (!(stmt instanceof AstExpr.Def def)) {
                throw BlockScopes.error(
                        "Enum body can only declare constants, aliases, and methods", stmt);
            }
            if (def.isVar()) {
                throw BlockScopes.error("Enum cannot declare mutable fields: " + def.name(), def);
            }
            defs.add(def);
            if (!isMethodDef(def)) {
                allConstNames.add(def.name());
            }
        }

        Map<String, Integer> declaredConstOrdinals = new LinkedHashMap<>();
        Map<String, AstExpr.Def> declaredConstDefs = new LinkedHashMap<>();
        Set<String> declaredMethodNames = new LinkedHashSet<>();
        List<AstExpr.Def> methodDefs = new ArrayList<>();
        int[] canonicalCount = {0};

        scopes.inReturnTarget(
                BlockScopes.ReturnTarget.CLASS_BODY,
                () -> {
                    scopes.inScope(
                            ScopeNode.Kind.CLASS_BODY,
                            ctx,
                            type,
                            () -> {
                                for (AstExpr.Def def : defs) {
                                    String name = def.name();
                                    if (isMethodDef(def)) {
                                        validateAndRegisterMethod(
                                                scopes,
                                                type,
                                                def,
                                                name,
                                                declaredConstOrdinals,
                                                declaredMethodNames);
                                        methodDefs.add(def);
                                        continue;
                                    }
                                    validateAndRegisterConstantOrAlias(
                                            scopes,
                                            type,
                                            ctx,
                                            def,
                                            name,
                                            hasValue,
                                            allConstNames,
                                            declaredConstOrdinals,
                                            declaredConstDefs,
                                            declaredMethodNames,
                                            canonicalCount);
                                }
                                if (canonicalCount[0] == 0) {
                                    throw BlockScopes.error(
                                            "Enum must declare at least one constant", ctx);
                                }
                                // Visit instance method bodies in the enum CLASS_BODY scope.
                                for (AstExpr.Def methodDef : methodDefs) {
                                    if (methodDef.typeAnnotation() != null) {
                                        scopes.visit(methodDef.typeAnnotation());
                                    }
                                    if (methodDef.value() != null) {
                                        scopes.visit(methodDef.value());
                                    }
                                }
                            });

                    if (ctx.staticBody() != null) {
                        scopes.inScope(
                                ScopeNode.Kind.STATIC_BODY,
                                ctx.staticBody(),
                                type,
                                () -> {
                                    ScopeNode staticScope = scopes.current();
                                    for (Map.Entry<String, AstExpr.Def> e :
                                            declaredConstDefs.entrySet()) {
                                        staticScope.names.put(e.getKey(), e.getValue());
                                    }
                                    for (AstExpr stmt : ctx.staticBody().expressions()) {
                                        if (stmt instanceof AstExpr.Def sdef) {
                                            String sname = sdef.name();
                                            if (declaredConstOrdinals.containsKey(sname)
                                                    || BUILTIN_STATIC_NAMES.contains(sname)) {
                                                throw BlockScopes.error(
                                                        "Name already defined: " + sname,
                                                        sdef.nameSpan());
                                            }
                                        }
                                        scopes.visit(stmt);
                                    }
                                });
                    }
                });
    }

    private static boolean isMethodDef(AstExpr.Def def) {
        if (def.value() == null) {
            return false;
        }
        if (def.value() instanceof AstExpr.Fn) {
            return true;
        }
        if (def.value() instanceof AstExpr.Overload ov) {
            for (AstExpr arg : ov.alternatives()) {
                if (!(arg instanceof AstExpr.Fn)) {
                    return false;
                }
            }
            return !ov.alternatives().isEmpty();
        }
        return false;
    }

    private static void validateAndRegisterMethod(
            BlockScopes scopes,
            TypeNode type,
            AstExpr.Def def,
            String name,
            Map<String, Integer> declaredConstOrdinals,
            Set<String> declaredMethodNames) {
        if (def.isExport()) {
            throw BlockScopes.error("export is only allowed at top level", def);
        }
        if (NON_OVERRIDABLE_METHODS.contains(name)) {
            throw BlockScopes.error(
                    "Cannot override built-in enum method: " + name, def.nameSpan());
        }
        if (RESERVED_METHOD_NAMES.contains(name)) {
            throw BlockScopes.error(
                    "Enum constant cannot use reserved member name: " + name, def.nameSpan());
        }
        if (declaredConstOrdinals.containsKey(name) || !declaredMethodNames.add(name)) {
            throw BlockScopes.error("Name already defined: " + name, def.nameSpan());
        }
        AstExpr.Fn fn = null;
        boolean isOverload = false;
        List<AstExpr.Fn> overloadFns = List.of();
        if (def.value() instanceof AstExpr.Fn fl) {
            checkNotMutMethod(fl, name);
            fn = fl;
        } else if (def.value() instanceof AstExpr.Overload ov) {
            isOverload = true;
            List<AstExpr.Fn> list = new ArrayList<>();
            for (AstExpr arg : ov.alternatives()) {
                AstExpr.Fn fl = (AstExpr.Fn) arg;
                checkNotMutMethod(fl, name);
                list.add(fl);
            }
            overloadFns = List.copyOf(list);
        }
        int flags = ClassShape.METHOD | (def.isPrivate() ? ClassShape.PRIVATE : 0);
        TypeNode.Member member =
                scopes.addMember(
                        type, false, name, def.nameSpan(), flags, def, fn, isOverload, overloadFns);
        scopes.analysis
                .lowering()
                .setDefTarget(
                        def,
                        new LoweringTargets.DefTarget(
                                LoweringTargets.DefKind.MEMBER, member.index));
    }

    private static void checkNotMutMethod(AstExpr.Fn fl, String name) {
        if (fl.effects() != null
                && fl.effects().mutability() != null
                && "mut".equals(fl.effects().mutability().text())) {
            throw BlockScopes.error(
                    "Enum method cannot be mut: " + name, fl.effects().mutability());
        }
    }

    private static void validateAndRegisterConstantOrAlias(
            BlockScopes scopes,
            TypeNode type,
            AstExpr.EnumDef enumCtx,
            AstExpr.Def def,
            String name,
            boolean hasValue,
            Set<String> allConstNames,
            Map<String, Integer> declaredConstOrdinals,
            Map<String, AstExpr.Def> declaredConstDefs,
            Set<String> declaredMethodNames,
            int[] canonicalCount) {
        if (def.isExport()) {
            throw BlockScopes.error("export is only allowed at top level", def);
        }
        if (def.isPrivate()) {
            throw BlockScopes.error("Enum constant cannot be private: " + name, def);
        }
        if (!def.typeParams().isEmpty()) {
            throw BlockScopes.error(
                    "Type parameters only apply to functions, classes, interfaces, and type aliases: "
                            + name,
                    def.typeParams().getFirst());
        }
        if (def.typeAnnotation() != null) {
            throw BlockScopes.error(
                    "Enum constant cannot have a type annotation: " + name, def.typeAnnotation());
        }
        if (RESERVED_CONSTANT_NAMES.contains(name)) {
            throw BlockScopes.error(
                    "Enum constant cannot use reserved member name: " + name, def.nameSpan());
        }
        if (declaredConstOrdinals.containsKey(name) || declaredMethodNames.contains(name)) {
            throw BlockScopes.error("Duplicate enum constant: " + name, def.nameSpan());
        }

        // Check explicit alias: bare identifier naming another constant/alias of this enum.
        String bareTarget = bareIdentTarget(def.value());
        if (bareTarget != null && allConstNames.contains(bareTarget)) {
            Integer targetOrd = declaredConstOrdinals.get(bareTarget);
            if (targetOrd == null) {
                throw BlockScopes.error(
                        "Cannot reference enum constant before its declaration: " + bareTarget,
                        def.value());
            }
            String canonicalName = type.descriptor.enumConstants.get(targetOrd).name();
            type.descriptor.enumAliases.put(name, targetOrd);
            type.enumAliasDefs.put(name, def);
            declaredConstOrdinals.put(name, targetOrd);
            declaredConstDefs.put(name, def);
            scopes.enumConstantDefs.put(
                    def, new EnumConstBinding(type, canonicalName, targetOrd, true));
            TypeNode.Member stat =
                    scopes.addMember(
                            type, true, name, def.nameSpan(), 0, def, null, false, List.of());
            scopes.analysis
                    .lowering()
                    .setDefTarget(
                            def,
                            new LoweringTargets.DefTarget(
                                    LoweringTargets.DefKind.STATIC, stat.index));
            return;
        }

        if (!hasValue) {
            if (def.value() != null) {
                throw BlockScopes.error(
                        "Symbolic enum constant cannot have a value: "
                                + name
                                + ". Add 'of <type>' to the enum declaration or refer to an existing constant to define an alias",
                        def.value());
            }
        } else {
            if (def.value() == null) {
                throw BlockScopes.error(
                        "Enum constant "
                                + name
                                + " must specify a value of type "
                                + AstText.compact(enumCtx.valueType()),
                        def.nameSpan());
            }
            checkNoForwardConstantRef(def.value(), type.name, allConstNames, declaredConstOrdinals);
        }

        int ordinal = canonicalCount[0]++;
        type.descriptor.enumConstants.add(
                new TypeDescriptor.EnumConstant(name, ordinal, null, PrimitiveKind.NONE, false));
        type.enumConstAsts.add(new TypeNode.EnumConstAst(name, ordinal, def, def.value()));
        declaredConstOrdinals.put(name, ordinal);
        declaredConstDefs.put(name, def);
        scopes.enumConstantDefs.put(def, new EnumConstBinding(type, name, ordinal, false));
        TypeNode.Member stat =
                scopes.addMember(type, true, name, def.nameSpan(), 0, def, null, false, List.of());
        scopes.analysis
                .lowering()
                .setDefTarget(
                        def,
                        new LoweringTargets.DefTarget(LoweringTargets.DefKind.STATIC, stat.index));

        if (def.value() != null) {
            // Visit value initializer in a child STATIC_BODY scope containing only the earlier
            // constants/aliases so `def B = A.value + 1` and `this.A` work cleanly.
            scopes.inScope(
                    ScopeNode.Kind.STATIC_BODY,
                    def,
                    type,
                    () -> {
                        ScopeNode initScope = scopes.current();
                        for (Map.Entry<String, AstExpr.Def> prev : declaredConstDefs.entrySet()) {
                            if (prev.getValue() != def) {
                                initScope.names.put(prev.getKey(), prev.getValue());
                            }
                        }
                        scopes.visit(def.value());
                    });
        }
    }

    private static void addBuiltinMember(
            TypeNode type, boolean isStatic, String name, int flags, AstNode decl) {
        Map<String, TypeNode.Member> map = isStatic ? type.statics : type.members;
        TypeNode.Member member =
                new TypeNode.Member(name, flags, map.size(), decl, null, false, List.of());
        if (isStatic) {
            type.addStatic(member);
        } else {
            type.addMember(member);
        }
    }

    private static String bareIdentTarget(AstExpr expr) {
        return expr instanceof AstExpr.Ident id ? id.name() : null;
    }

    private static void checkNoForwardConstantRef(
            AstNode node,
            String enumName,
            Set<String> allConstNames,
            Map<String, Integer> declaredSoFar) {
        if (node instanceof AstExpr.Ident id) {
            String name = id.name();
            if (allConstNames.contains(name) && !declaredSoFar.containsKey(name)) {
                throw BlockScopes.error(
                        "Cannot reference enum constant before its declaration: " + name, id);
            }
        } else if (node instanceof AstExpr.Select sel) {
            String member = sel.member();
            AstExpr recv = sel.target();
            boolean isSelfEnum =
                    recv instanceof AstExpr.This
                            || (recv instanceof AstExpr.Ident rId && enumName.equals(rId.name()));
            if (isSelfEnum) {
                if (allConstNames.contains(member) && !declaredSoFar.containsKey(member)) {
                    throw BlockScopes.error(
                            "Cannot reference enum constant before its declaration: " + member,
                            sel);
                }
                if ("values".equals(member)
                        || "valueOf".equals(member)
                        || "fromValue".equals(member)) {
                    throw BlockScopes.error(
                            "Cannot reference enum member before constants are initialized: "
                                    + member,
                            sel);
                }
            }
        }
        AstWalk.forEachChild(
                node,
                child -> checkNoForwardConstantRef(child, enumName, allConstNames, declaredSoFar));
    }

    /**
     * Enforces {@code BIP056-D8}: enum declarations (constant initializers, instance methods,
     * nested lambdas, and static blocks) cannot capture any enclosing local variable.
     */
    static void checkZeroCapture(BlockScopes pass, Resolution resolution) {
        for (TypeNode type : pass.types) {
            if (!type.isEnum() || !(type.ctx instanceof AstExpr.EnumDef enumCtx)) {
                continue;
            }
            Set<Resolution.Variable> captured = resolution.captured.get(enumCtx);
            if (captured != null && !captured.isEmpty()) {
                Resolution.Variable first = captured.iterator().next();
                throw new AnalysisException(
                        "Enum cannot capture enclosing variable: " + first.name(), enumCtx.line());
            }
            // Also check static block (sibling of CLASS_BODY) for references to enclosing locals.
            // Its frame (constants, aliases, static defs, `this`) lives in the enclosing method,
            // so judge a variable by where it is declared instead.
            if (enumCtx.staticBody() != null) {
                for (Map.Entry<AstNode, Resolution.Variable> e : resolution.bindings.entrySet()) {
                    if (isDescendantOf(pass.analysis, e.getKey(), enumCtx.staticBody())) {
                        Resolution.Variable v = e.getValue();
                        if (v != null
                                && v.method() != null
                                && v.kind() != VariableKind.THIS
                                && !isDescendantOf(pass.analysis, v.declaration(), enumCtx)
                                && !isDescendantOf(pass.analysis, v.method(), enumCtx)
                                && !(v.method() instanceof AstFile)) {
                            throw new AnalysisException(
                                    "Enum cannot capture enclosing variable: " + v.name(),
                                    e.getKey().line());
                        }
                    }
                }
            }
        }
    }

    private static boolean isDescendantOf(ScopeAnalysis analysis, AstNode node, AstNode ancestor) {
        for (AstNode cur = node; cur != null; cur = analysis.parent(cur)) {
            if (cur == ancestor) {
                return true;
            }
        }
        return false;
    }
}
