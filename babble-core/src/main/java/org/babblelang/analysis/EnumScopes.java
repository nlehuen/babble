package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.tree.ParseTree;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.common.ClassShape;
import org.babblelang.parser.BabbleParser;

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

    /** Records that a {@code DefExpressionContext} inside an enum body is a constant or alias. */
    record EnumConstBinding(TypeNode owner, String canonicalName, int ordinal, boolean isAlias) {}

    static void visitEnumExpression(BlockScopes scopes, BabbleParser.EnumExpressionContext ctx) {
        if (ctx.valueType != null) {
            scopes.visit(ctx.valueType);
        }
        TypeNode type =
                scopes.newType(
                        ctx,
                        ClassShape.Kind.ENUM,
                        BlockScopes.typeName(ctx, "enum"),
                        ctx.typeList());
        type.enumValueTypeCtx = ctx.valueType;
        boolean hasValue = ctx.valueType != null;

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
        List<BabbleParser.DefExpressionContext> defs = new ArrayList<>();
        Set<String> allConstNames = new LinkedHashSet<>();
        for (BabbleParser.ExpressionContext stmt : ctx.enumBlock.expression()) {
            if (stmt instanceof BabbleParser.InitExpressionContext) {
                throw BlockScopes.error("Enum cannot declare init constructors", stmt);
            }
            if (!(stmt instanceof BabbleParser.DefExpressionContext def)) {
                throw BlockScopes.error(
                        "Enum body can only declare constants, aliases, and methods", stmt);
            }
            if (def.VAR() != null) {
                throw BlockScopes.error(
                        "Enum cannot declare mutable fields: " + def.name.getText(),
                        def.VAR().getSymbol());
            }
            defs.add(def);
            if (!isMethodDef(def)) {
                allConstNames.add(def.name.getText());
            }
        }

        Map<String, Integer> declaredConstOrdinals = new LinkedHashMap<>();
        Map<String, BabbleParser.DefExpressionContext> declaredConstDefs = new LinkedHashMap<>();
        Set<String> declaredMethodNames = new LinkedHashSet<>();
        List<BabbleParser.DefExpressionContext> methodDefs = new ArrayList<>();
        int[] canonicalCount = {0};

        scopes.inReturnTarget(
                BlockScopes.ReturnTarget.CLASS_BODY,
                () -> {
                    scopes.inScope(
                            ScopeNode.Kind.CLASS_BODY,
                            ctx,
                            type,
                            () -> {
                                for (BabbleParser.DefExpressionContext def : defs) {
                                    String name = def.name.getText();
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
                                for (BabbleParser.DefExpressionContext methodDef : methodDefs) {
                                    if (methodDef.type() != null) {
                                        scopes.visit(methodDef.type());
                                    }
                                    if (methodDef.value != null) {
                                        scopes.visit(methodDef.value);
                                    }
                                }
                            });

                    if (ctx.staticBlock != null) {
                        scopes.inScope(
                                ScopeNode.Kind.STATIC_BODY,
                                ctx.staticBlock,
                                type,
                                () -> {
                                    ScopeNode staticScope = scopes.current();
                                    for (Map.Entry<String, BabbleParser.DefExpressionContext> e :
                                            declaredConstDefs.entrySet()) {
                                        staticScope.names.put(e.getKey(), e.getValue());
                                    }
                                    for (BabbleParser.ExpressionContext stmt :
                                            ctx.staticBlock.expression()) {
                                        if (stmt
                                                instanceof BabbleParser.DefExpressionContext sdef) {
                                            String sname = sdef.name.getText();
                                            if (declaredConstOrdinals.containsKey(sname)
                                                    || BUILTIN_STATIC_NAMES.contains(sname)) {
                                                throw BlockScopes.error(
                                                        "Name already defined: " + sname,
                                                        sdef.name);
                                            }
                                        }
                                        scopes.visit(stmt);
                                    }
                                });
                    }
                });
    }

    private static boolean isMethodDef(BabbleParser.DefExpressionContext def) {
        if (def.value == null) {
            return false;
        }
        ParserRuleContext unwrapped = ScopeAnalysis.unwrap(def.value);
        if (unwrapped instanceof BabbleParser.FunctionLiteralContext) {
            return true;
        }
        if (unwrapped instanceof BabbleParser.OverloadExpressionContext ov) {
            for (BabbleParser.ExpressionContext arg : ov.expression()) {
                if (!(ScopeAnalysis.unwrap(arg) instanceof BabbleParser.FunctionLiteralContext)) {
                    return false;
                }
            }
            return !ov.expression().isEmpty();
        }
        return false;
    }

    private static void validateAndRegisterMethod(
            BlockScopes scopes,
            TypeNode type,
            BabbleParser.DefExpressionContext def,
            String name,
            Map<String, Integer> declaredConstOrdinals,
            Set<String> declaredMethodNames) {
        if (def.EXPORT() != null) {
            throw BlockScopes.error(
                    "export is only allowed at top level", def.EXPORT().getSymbol());
        }
        if (NON_OVERRIDABLE_METHODS.contains(name)) {
            throw BlockScopes.error("Cannot override built-in enum method: " + name, def.name);
        }
        if (RESERVED_METHOD_NAMES.contains(name)) {
            throw BlockScopes.error(
                    "Enum constant cannot use reserved member name: " + name, def.name);
        }
        if (declaredConstOrdinals.containsKey(name) || !declaredMethodNames.add(name)) {
            throw BlockScopes.error("Name already defined: " + name, def.name);
        }
        ParserRuleContext unwrapped = ScopeAnalysis.unwrap(def.value);
        BabbleParser.FunctionLiteralContext fn = null;
        boolean isOverload = false;
        List<BabbleParser.FunctionLiteralContext> overloadFns = List.of();
        if (unwrapped instanceof BabbleParser.FunctionLiteralContext fl) {
            checkNotMutMethod(fl, name);
            fn = fl;
        } else if (unwrapped instanceof BabbleParser.OverloadExpressionContext ov) {
            isOverload = true;
            List<BabbleParser.FunctionLiteralContext> list = new ArrayList<>();
            for (BabbleParser.ExpressionContext arg : ov.expression()) {
                BabbleParser.FunctionLiteralContext fl =
                        (BabbleParser.FunctionLiteralContext) ScopeAnalysis.unwrap(arg);
                checkNotMutMethod(fl, name);
                list.add(fl);
            }
            overloadFns = List.copyOf(list);
        }
        int flags = ClassShape.METHOD | (def.PRIVATE() != null ? ClassShape.PRIVATE : 0);
        TypeNode.Member member =
                scopes.addMember(type, false, def.name, flags, def, fn, isOverload, overloadFns);
        scopes.analysis
                .lowering()
                .setDefTarget(
                        def,
                        new LoweringTargets.DefTarget(
                                LoweringTargets.DefKind.MEMBER, member.index));
    }

    private static void checkNotMutMethod(BabbleParser.FunctionLiteralContext fl, String name) {
        if (fl.effectPrefix() != null) {
            for (BabbleParser.EffectWordContext word : fl.effectPrefix().effectWord()) {
                if (word.effectModifier() != null && word.effectModifier().MUT() != null) {
                    throw BlockScopes.error(
                            "Enum method cannot be mut: " + name,
                            word.effectModifier().MUT().getSymbol());
                }
            }
        }
    }

    private static void validateAndRegisterConstantOrAlias(
            BlockScopes scopes,
            TypeNode type,
            BabbleParser.EnumExpressionContext enumCtx,
            BabbleParser.DefExpressionContext def,
            String name,
            boolean hasValue,
            Set<String> allConstNames,
            Map<String, Integer> declaredConstOrdinals,
            Map<String, BabbleParser.DefExpressionContext> declaredConstDefs,
            Set<String> declaredMethodNames,
            int[] canonicalCount) {
        if (def.EXPORT() != null) {
            throw BlockScopes.error(
                    "export is only allowed at top level", def.EXPORT().getSymbol());
        }
        if (def.PRIVATE() != null) {
            throw BlockScopes.error(
                    "Enum constant cannot be private: " + name, def.PRIVATE().getSymbol());
        }
        if (def.typeParameters() != null) {
            throw BlockScopes.error(
                    "Type parameters only apply to functions, classes, interfaces, and type aliases: "
                            + name,
                    def.typeParameters());
        }
        if (def.type() != null) {
            throw BlockScopes.error(
                    "Enum constant cannot have a type annotation: " + name, def.type());
        }
        if (RESERVED_CONSTANT_NAMES.contains(name)) {
            throw BlockScopes.error(
                    "Enum constant cannot use reserved member name: " + name, def.name);
        }
        if (declaredConstOrdinals.containsKey(name) || declaredMethodNames.contains(name)) {
            throw BlockScopes.error("Duplicate enum constant: " + name, def.name);
        }

        // Check explicit alias: bare identifier naming another constant/alias of this enum.
        String bareTarget = bareIdentTarget(def.value);
        if (bareTarget != null && allConstNames.contains(bareTarget)) {
            Integer targetOrd = declaredConstOrdinals.get(bareTarget);
            if (targetOrd == null) {
                throw BlockScopes.error(
                        "Cannot reference enum constant before its declaration: " + bareTarget,
                        def.value);
            }
            String canonicalName = type.descriptor.enumConstants.get(targetOrd).name();
            type.descriptor.enumAliases.put(name, targetOrd);
            type.enumAliasDefs.put(name, def);
            declaredConstOrdinals.put(name, targetOrd);
            declaredConstDefs.put(name, def);
            scopes.enumConstantDefs.put(
                    def, new EnumConstBinding(type, canonicalName, targetOrd, true));
            TypeNode.Member stat =
                    scopes.addMember(type, true, def.name, 0, def, null, false, List.of());
            scopes.analysis
                    .lowering()
                    .setDefTarget(
                            def,
                            new LoweringTargets.DefTarget(
                                    LoweringTargets.DefKind.STATIC, stat.index));
            return;
        }

        if (!hasValue) {
            if (def.value != null) {
                throw BlockScopes.error(
                        "Symbolic enum constant cannot have a value: "
                                + name
                                + ". Add 'of <type>' to the enum declaration or refer to an existing constant to define an alias",
                        def.value);
            }
        } else {
            if (def.value == null) {
                throw BlockScopes.error(
                        "Enum constant "
                                + name
                                + " must specify a value of type "
                                + enumCtx.valueType.getText(),
                        def.name);
            }
            checkNoForwardConstantRef(def.value, type.name, allConstNames, declaredConstOrdinals);
        }

        int ordinal = canonicalCount[0]++;
        type.descriptor.enumConstants.add(
                new TypeDescriptor.EnumConstant(name, ordinal, null, PrimitiveKind.NONE, false));
        type.enumConstAsts.add(new TypeNode.EnumConstAst(name, ordinal, def, def.value));
        declaredConstOrdinals.put(name, ordinal);
        declaredConstDefs.put(name, def);
        scopes.enumConstantDefs.put(def, new EnumConstBinding(type, name, ordinal, false));
        TypeNode.Member stat =
                scopes.addMember(type, true, def.name, 0, def, null, false, List.of());
        scopes.analysis
                .lowering()
                .setDefTarget(
                        def,
                        new LoweringTargets.DefTarget(LoweringTargets.DefKind.STATIC, stat.index));

        if (def.value != null) {
            // Visit value initializer in a child STATIC_BODY scope containing only the earlier
            // constants/aliases so `def B = A.value + 1` and `this.A` work cleanly.
            scopes.inScope(
                    ScopeNode.Kind.STATIC_BODY,
                    def,
                    type,
                    () -> {
                        ScopeNode initScope = scopes.current();
                        for (Map.Entry<String, BabbleParser.DefExpressionContext> prev :
                                declaredConstDefs.entrySet()) {
                            if (prev.getValue() != def) {
                                initScope.names.put(prev.getKey(), prev.getValue());
                            }
                        }
                        scopes.visit(def.value);
                    });
        }
    }

    private static void addBuiltinMember(
            TypeNode type, boolean isStatic, String name, int flags, ParserRuleContext decl) {
        Map<String, TypeNode.Member> map = isStatic ? type.statics : type.members;
        TypeNode.Member member =
                new TypeNode.Member(name, flags, map.size(), decl, null, false, List.of());
        if (isStatic) {
            type.addStatic(member);
        } else {
            type.addMember(member);
        }
    }

    private static String bareIdentTarget(BabbleParser.ExpressionContext expr) {
        if (expr == null) {
            return null;
        }
        ParserRuleContext unwrapped = ScopeAnalysis.unwrap(expr);
        if (unwrapped instanceof BabbleParser.SelectorContext sel
                && sel.nonOrExpr() == null
                && sel.ident() != null) {
            return sel.ident().getText();
        }
        return null;
    }

    private static void checkNoForwardConstantRef(
            ParseTree tree,
            String enumName,
            Set<String> allConstNames,
            Map<String, Integer> declaredSoFar) {
        if (tree instanceof BabbleParser.SelectorContext sel) {
            if (sel.nonOrExpr() == null && sel.ident() != null) {
                String id = sel.ident().getText();
                if (allConstNames.contains(id) && !declaredSoFar.containsKey(id)) {
                    throw BlockScopes.error(
                            "Cannot reference enum constant before its declaration: " + id, sel);
                }
            } else if (sel.nonOrExpr() != null && sel.memberName() != null) {
                String member = sel.memberName().getText();
                ParserRuleContext recv = ScopeAnalysis.unwrap(sel.nonOrExpr());
                boolean isSelfEnum =
                        recv instanceof BabbleParser.ThisExpressionContext
                                || (recv instanceof BabbleParser.SelectorContext rsel
                                        && rsel.nonOrExpr() == null
                                        && rsel.ident() != null
                                        && enumName.equals(rsel.ident().getText()));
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
        }
        for (int i = 0; i < tree.getChildCount(); i++) {
            checkNoForwardConstantRef(tree.getChild(i), enumName, allConstNames, declaredSoFar);
        }
    }

    /**
     * Enforces {@code BIP056-D8}: enum declarations (constant initializers, instance methods,
     * nested lambdas, and static blocks) cannot capture any enclosing local variable.
     */
    static void checkZeroCapture(BlockScopes pass, Resolution resolution) {
        for (TypeNode type : pass.types) {
            if (!type.isEnum()
                    || !(type.ctx instanceof BabbleParser.EnumExpressionContext enumCtx)) {
                continue;
            }
            Set<Resolution.Variable> captured = resolution.captured.get(enumCtx);
            if (captured != null && !captured.isEmpty()) {
                Resolution.Variable first = captured.iterator().next();
                throw new AnalysisException(
                        "Enum cannot capture enclosing variable: " + first.name(),
                        enumCtx.getStart().getLine());
            }
            // Also check static block (sibling of CLASS_BODY) for references to enclosing locals.
            // Its frame (constants, aliases, static defs, `this`) lives in the enclosing method,
            // so judge a variable by where it is declared instead.
            if (enumCtx.staticBlock != null) {
                for (Map.Entry<ParserRuleContext, Resolution.Variable> e :
                        resolution.bindings.entrySet()) {
                    if (isDescendantOf(e.getKey(), enumCtx.staticBlock)) {
                        Resolution.Variable v = e.getValue();
                        if (v != null
                                && v.method() != null
                                && v.kind() != VariableKind.THIS
                                && !isDescendantOf(v.declaration(), enumCtx)
                                && !isDescendantOf(v.method(), enumCtx)
                                && !(v.method() instanceof BabbleParser.FileContext)) {
                            throw new AnalysisException(
                                    "Enum cannot capture enclosing variable: " + v.name(),
                                    e.getKey().getStart().getLine());
                        }
                    }
                }
            }
        }
    }

    private static boolean isDescendantOf(ParserRuleContext node, ParserRuleContext ancestor) {
        for (ParserRuleContext cur = node; cur != null; cur = cur.getParent()) {
            if (cur == ancestor) {
                return true;
            }
        }
        return false;
    }
}
