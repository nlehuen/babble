package org.babblelang.engine.impl;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.analysis.ScopeAnalysis;
import org.babblelang.common.ClassShape;
import org.babblelang.parser.BabbleParser;
import org.babblelang.runtime.jvm.Arguments;
import org.babblelang.runtime.jvm.BabbleClass;
import org.babblelang.runtime.jvm.BabbleException;
import org.babblelang.runtime.jvm.BabbleFunction;
import org.babblelang.runtime.jvm.Classes;
import org.babblelang.runtime.jvm.ErrorFormat;
import org.babblelang.runtime.jvm.InterpretedEnumConstant;
import org.babblelang.runtime.jvm.InterpretedInstance;
import org.babblelang.runtime.jvm.Namespace;
import org.babblelang.runtime.jvm.Operators;

/**
 * Interpreter evaluation of {@code enum} expressions ({@code BIP056-D12}), kept separate from
 * {@link Interpreter} so {@code Interpreter.java} stays below the 2,000-LOC hard limit.
 */
final class EnumInterpreter {
    private EnumInterpreter() {}

    static BabbleClass evaluateEnum(
            Interpreter interp,
            BabbleParser.EnumExpressionContext ctx,
            Map<String, BabbleClass> enumCache) {
        ClassShape shape = interp.scopes.hierarchy().shape(ctx);
        BabbleClass cached = enumCache.get(shape.id());
        if (cached != null) {
            return cached;
        }
        Object[] declaredIfaces = interp.types(ctx.typeList());
        Object[] interfaces = new Object[declaredIfaces.length + 1];
        System.arraycopy(declaredIfaces, 0, interfaces, 0, declaredIfaces.length);
        interfaces[declaredIfaces.length] = Comparable.class;

        BabbleClass enumClass =
                Classes.newClass(
                        shape,
                        interp.namespace,
                        Arguments.NONE,
                        (bc, inst, rt, args, names, site) -> {
                            throw new BabbleException(
                                    "Cannot instantiate enum: "
                                            + shape.name()
                                            + ". Use enum constants or "
                                            + shape.name()
                                            + ".fromValue(...)");
                        },
                        interfaces,
                        InterpretedInstance::new);

        boolean hasValue = ctx.valueType != null;
        Object[] memberTemplate = new Object[shape.memberCount()];

        // First evaluate user-defined instance methods (functions/overloads).
        List<BabbleParser.DefExpressionContext> constantDefs = new ArrayList<>();
        for (BabbleParser.ExpressionContext stmt : ctx.enumBlock.expression()) {
            if (!(stmt instanceof BabbleParser.DefExpressionContext def)) {
                continue;
            }
            int mIdx = shape.memberIndex(def.name.getText());
            if (mIdx >= 0 && shape.isMethod(mIdx)) {
                memberTemplate[mIdx] = interp.visit(def.value);
            } else {
                constantDefs.add(def);
            }
        }

        // Next evaluate canonical constants and aliases in declaration order.
        List<InterpretedEnumConstant> canonical = new ArrayList<>();
        Map<String, InterpretedEnumConstant> byName = new LinkedHashMap<>();
        Namespace initScope = Classes.staticScope(interp.namespace, enumClass);

        int ordinal = 0;
        for (BabbleParser.DefExpressionContext def : constantDefs) {
            String name = def.name.getText();
            String bareTarget = bareIdentTarget(def.value);
            if (bareTarget != null && byName.containsKey(bareTarget)) {
                InterpretedEnumConstant target = byName.get(bareTarget);
                byName.put(name, target);
                int sIdx = shape.staticIndex(name);
                if (sIdx >= 0) {
                    enumClass.initStatic(sIdx, target);
                }
                initScope.defineParameter(name, target, true);
                continue;
            }
            Object val = null;
            if (hasValue && def.value != null) {
                Namespace saved = interp.namespace;
                interp.namespace = initScope;
                try {
                    val = interp.widen(def.value, interp.visit(def.value));
                } finally {
                    interp.namespace = saved;
                }
                for (InterpretedEnumConstant prev : canonical) {
                    if (Operators.equal(prev.value(), val)) {
                        throw new BabbleException(
                                "Duplicate enum value: " + ErrorFormat.format(val));
                    }
                }
            }
            InterpretedEnumConstant ec =
                    new InterpretedEnumConstant(
                            enumClass,
                            interp.runtime,
                            name,
                            ordinal++,
                            val,
                            hasValue,
                            memberTemplate);
            canonical.add(ec);
            byName.put(name, ec);
            int sIdx = shape.staticIndex(name);
            if (sIdx >= 0) {
                enumClass.initStatic(sIdx, ec);
            }
            initScope.defineParameter(name, ec, true);
        }

        List<InterpretedEnumConstant> canonicalValues = List.copyOf(canonical);
        for (InterpretedEnumConstant ec : canonicalValues) {
            ec.setCanonicalValues(canonicalValues);
        }
        Map<String, InterpretedEnumConstant> lookupMap = Map.copyOf(byName);

        // Initialize built-in static methods: values, valueOf, and (if value-backed) fromValue.
        int valuesIdx = shape.staticIndex("values");
        if (valuesIdx >= 0) {
            enumClass.initStatic(
                    valuesIdx, (BabbleFunction) (thiz, rt, args, names, site) -> canonicalValues);
        }
        int valueOfIdx = shape.staticIndex("valueOf");
        if (valueOfIdx >= 0) {
            enumClass.initStatic(
                    valueOfIdx,
                    (BabbleFunction)
                            (thiz, rt, args, names, site) -> {
                                String key =
                                        args.length > 0 && args[0] instanceof String s ? s : null;
                                return key != null ? lookupMap.get(key) : null;
                            });
        }
        if (hasValue) {
            int fromValueIdx = shape.staticIndex("fromValue");
            if (fromValueIdx >= 0) {
                enumClass.initStatic(
                        fromValueIdx,
                        (BabbleFunction)
                                (thiz, rt, args, names, site) -> {
                                    Object query = args.length > 0 ? args[0] : null;
                                    for (InterpretedEnumConstant ec : canonicalValues) {
                                        if (Operators.equal(ec.value(), query)) {
                                            return ec;
                                        }
                                    }
                                    return null;
                                });
            }
        }

        if (ctx.staticBlock != null) {
            interp.runIn(initScope, ctx.staticBlock.expression());
        }
        enumCache.put(shape.id(), enumClass);
        return enumClass;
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
}
