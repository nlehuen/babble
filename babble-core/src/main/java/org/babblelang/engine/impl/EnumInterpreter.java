package org.babblelang.engine.impl;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.ast.AstExpr;
import org.babblelang.common.ClassShape;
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
            Interpreter interp, AstExpr.EnumDef ctx, Map<String, BabbleClass> enumCache) {
        ClassShape shape = interp.scopes.hierarchy().shape(ctx);
        synchronized (shape) {
            BabbleClass cached = enumCache.get(shape.id());
            if (cached != null) {
                return cached;
            }
            return createAndCacheEnum(interp, ctx, shape, enumCache);
        }
    }

    private static BabbleClass createAndCacheEnum(
            Interpreter interp,
            AstExpr.EnumDef ctx,
            ClassShape shape,
            Map<String, BabbleClass> enumCache) {
        Object[] declaredIfaces = interp.types(ctx.implementsList());
        Object[] interfaces = new Object[declaredIfaces.length + 1];
        System.arraycopy(declaredIfaces, 0, interfaces, 0, declaredIfaces.length);
        interfaces[declaredIfaces.length] = Comparable.class;

        BabbleClass enumClass =
                Classes.newClass(
                        shape,
                        interp.namespace(),
                        Arguments.NONE,
                        org.babblelang.runtime.jvm.EnumRuntime.CANNOT_INSTANTIATE,
                        interfaces,
                        InterpretedInstance::new);

        boolean hasValue = ctx.valueType() != null;
        Object[] memberTemplate = new Object[shape.memberCount()];

        // First evaluate user-defined instance methods (functions/overloads).
        List<AstExpr.Def> constantDefs = new ArrayList<>();
        for (AstExpr stmt : ctx.body().expressions()) {
            AstExpr.Def def = (AstExpr.Def) stmt;
            int mIdx = shape.memberIndex(def.name());
            if (mIdx >= 0) {
                memberTemplate[mIdx] = interp.eval(def.value());
            } else {
                constantDefs.add(def);
            }
        }

        // Next evaluate canonical constants and aliases in declaration order.
        List<InterpretedEnumConstant> canonical = new ArrayList<>();
        Map<String, InterpretedEnumConstant> byName = new LinkedHashMap<>();
        Namespace initScope = Classes.staticScope(interp.namespace(), enumClass);

        int ordinal = 0;
        for (AstExpr.Def def : constantDefs) {
            String name = def.name();
            String bareTarget = bareIdentTarget(def.value());
            if (bareTarget != null && byName.containsKey(bareTarget)) {
                InterpretedEnumConstant target = byName.get(bareTarget);
                byName.put(name, target);
                enumClass.initStatic(shape.staticIndex(name), target);
                initScope.defineParameter(name, target, true);
                continue;
            }
            Object val = null;
            if (hasValue) {
                Namespace saved = interp.namespace();
                interp.setNamespace(initScope);
                try {
                    val = interp.widen(def.value(), interp.eval(def.value()));
                } finally {
                    interp.setNamespace(saved);
                }
                for (InterpretedEnumConstant prev : canonical) {
                    if (Operators.structuralEqual(prev.value(), val)) {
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
            enumClass.initStatic(shape.staticIndex(name), ec);
            initScope.defineParameter(name, ec, true);
        }

        List<InterpretedEnumConstant> canonicalValues = List.copyOf(canonical);
        for (InterpretedEnumConstant ec : canonicalValues) {
            ec.setCanonicalValues(canonicalValues);
        }
        Map<String, InterpretedEnumConstant> lookupMap = Map.copyOf(byName);

        // Initialize built-in static methods: values, valueOf, and (if value-backed) fromValue.
        enumClass.initStatic(
                shape.staticIndex("values"),
                (BabbleFunction) (thiz, rt, args, names, site) -> canonicalValues);
        enumClass.initStatic(
                shape.staticIndex("valueOf"),
                (BabbleFunction) (thiz, rt, args, names, site) -> lookupMap.get((String) args[0]));
        if (hasValue) {
            enumClass.initStatic(
                    shape.staticIndex("fromValue"),
                    (BabbleFunction)
                            (thiz, rt, args, names, site) -> {
                                Object query = args[0];
                                for (InterpretedEnumConstant ec : canonicalValues) {
                                    if (Operators.structuralEqual(ec.value(), query)) {
                                        return ec;
                                    }
                                }
                                return null;
                            });
        }

        if (ctx.staticBody() != null) {
            interp.runIn(initScope, ctx.staticBody().expressions());
        }
        enumCache.put(shape.id(), enumClass);
        if (interp.runtime.modules() != null) {
            interp.runtime.modules().registerInterpretedEnum(shape.id(), canonicalValues);
        }
        return enumClass;
    }

    private static String bareIdentTarget(AstExpr expr) {
        return expr instanceof AstExpr.Ident id ? id.name() : null;
    }
}
