package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.QualType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.effects.Effect;
import org.babblelang.parser.BabbleParser;
import org.babblelang.runtime.jvm.Operators;

/**
 * Type-checking, backing-type validation, compile-time duplicate-value detection, {@link
 * TypeDescriptor.ValueOrder} monotonicity classification, and built-in member signatures for Babble
 * {@code enum} declarations ({@code BIP056-D3}–{@code D7}).
 */
final class EnumChecker {
    private EnumChecker() {}

    static final EffectSet PURE_NOTHROW_TERMINATING =
            new EffectSet(
                    EnumSet.of(
                            Effect.PURE,
                            Effect.HERMETIC,
                            Effect.DETERMINISTIC,
                            Effect.NOTHROW,
                            Effect.THREADSAFE),
                    EnumSet.of(Effect.PURE, Effect.HERMETIC, Effect.DETERMINISTIC, Effect.NOTHROW),
                    false,
                    true,
                    false,
                    false,
                    false,
                    true,
                    false,
                    false,
                    false);

    static final EffectSet PURE_TERMINATING =
            new EffectSet(
                    EnumSet.of(
                            Effect.PURE, Effect.HERMETIC, Effect.DETERMINISTIC, Effect.THREADSAFE),
                    EnumSet.of(Effect.PURE, Effect.HERMETIC, Effect.DETERMINISTIC),
                    false,
                    true,
                    false,
                    false,
                    false,
                    true,
                    false,
                    false,
                    false);

    private static final Type.Function TO_STRING_TYPE =
            new Type.Function(
                    List.of(),
                    List.of(),
                    Type.STRING,
                    Capability.CONST_SHARED,
                    PURE_NOTHROW_TERMINATING,
                    Set.of(),
                    Set.of());

    static Type.Function builtinToStringType() {
        return TO_STRING_TYPE;
    }

    static Type.Function builtinCompareToType(TypeDescriptor owner) {
        Type self = new Type.Instance(owner);
        return new Type.Function(
                List.of(),
                List.of(
                        new Type.Parameter(
                                "other", self, false, false, false, Capability.CONST_SHARED)),
                Type.INT,
                Capability.CONST_SHARED,
                PURE_NOTHROW_TERMINATING,
                Set.of(),
                Set.of());
    }

    /**
     * Returns the static type of a built-in enum instance field, static constant/alias, or static
     * helper method, or {@code null} if {@code memberDesc} is user-defined.
     */
    static Type builtinEnumMemberType(
            TypeChecker checker, TypeDescriptor owner, TypeDescriptor.Member memberDesc) {
        if (owner == null || !owner.isEnum() || memberDesc == null) {
            return null;
        }
        String name = memberDesc.name;
        boolean isStatic = owner.statics.get(name) == memberDesc;
        if (!isStatic) {
            if ("name".equals(name)) {
                memberDesc.capability = Capability.CONST_SHARED;
                return Type.STRING;
            }
            if ("ordinal".equals(name)) {
                memberDesc.capability = Capability.CONST_SHARED;
                return Type.INT;
            }
            if ("value".equals(name) && owner.hasEnumValue()) {
                memberDesc.capability = Capability.CONST_SHARED;
                return ensureBackingTypeResolved(checker, owner);
            }
            return null;
        }
        if (owner.enumOrdinal(name) >= 0) {
            memberDesc.capability = Capability.CONST_SHARED;
            return new Type.Instance(owner);
        }
        Type self = new Type.Instance(owner);
        if ("values".equals(name)) {
            Type listType =
                    new Type.JavaInstance(
                            java.util.List.class, List.of(self), List.of(Capability.CONST_SHARED));
            return new Type.Function(
                    List.of(),
                    List.of(),
                    listType,
                    Capability.CONST_SHARED,
                    PURE_NOTHROW_TERMINATING,
                    Set.of(),
                    Set.of());
        }
        if ("valueOf".equals(name)) {
            return new Type.Function(
                    List.of(),
                    List.of(
                            new Type.Parameter(
                                    "name",
                                    Type.STRING,
                                    false,
                                    false,
                                    false,
                                    Capability.CONST_SHARED)),
                    Type.union(self, Type.NULL),
                    Capability.CONST_SHARED,
                    PURE_NOTHROW_TERMINATING,
                    Set.of(),
                    Set.of());
        }
        if ("fromValue".equals(name) && owner.hasEnumValue()) {
            Type valType = ensureBackingTypeResolved(checker, owner);
            EffectSet effs =
                    isNothrowEqualityType(valType) ? PURE_NOTHROW_TERMINATING : PURE_TERMINATING;
            return new Type.Function(
                    List.of(),
                    List.of(
                            new Type.Parameter(
                                    "value",
                                    valType,
                                    false,
                                    false,
                                    false,
                                    Capability.CONST_BORROWED)),
                    Type.union(self, Type.NULL),
                    Capability.CONST_SHARED,
                    effs,
                    Set.of(),
                    Set.of());
        }
        return null;
    }

    static Type ensureBackingTypeResolved(TypeChecker checker, TypeDescriptor desc) {
        if (desc.enumValueType != null) {
            return desc.enumValueType;
        }
        TypeNode node = checker.pass.typeNode(desc);
        if (node != null && node.enumValueTypeCtx != null && checker.isLocal(node.ctx)) {
            ScopeNode scope = checker.scopeOf(node.enumValueTypeCtx);
            QualType qt =
                    checker.annotator.qualAnnotation(
                            node.enumValueTypeCtx, scope, Capability.Position.STORED);
            desc.enumValueType = qt.type();
            return desc.enumValueType;
        }
        return Type.ERROR;
    }

    /**
     * Ensures compile-time backing type and constant initializers are populated on a local {@code
     * enum} descriptor before full {@link #checkEnum} runs (e.g. forward-referenced {@code flagset
     * of E}, {@code BIP082-D1}).
     */
    static void ensureEnumChecked(TypeChecker checker, TypeDescriptor desc) {
        if (desc == null || !desc.isEnum() || desc.detached) {
            return;
        }
        TypeNode node = checker.pass.typeNode(desc);
        if (node == null
                || !(node.ctx instanceof BabbleParser.EnumExpressionContext ctx)
                || !checker.isLocal(ctx)
                || ctx.valueType == null) {
            return;
        }
        Type backingType = ensureBackingTypeResolved(checker, desc);
        if (backingType == null || backingType == Type.ERROR) {
            return;
        }
        for (int i = 0; i < node.enumConstAsts.size(); i++) {
            TypeNode.EnumConstAst c = node.enumConstAsts.get(i);
            if (c.initExpr != null && !desc.enumConstants.get(i).hasConstValue()) {
                ConstEval ev = evaluateConstInit(c.initExpr, backingType, desc);
                if (ev != null) {
                    desc.enumConstants.set(
                            i,
                            new TypeDescriptor.EnumConstant(
                                    c.name, c.ordinal, ev.value, ev.kind, ev.isNull));
                }
            }
        }
    }

    /**
     * Validates an {@code enum} declaration's backing type, constant initializers, compile-time
     * distinctness, and {@link TypeDescriptor.ValueOrder}.
     */
    static void checkEnum(
            TypeChecker checker, TypeNode node, BabbleParser.EnumExpressionContext ctx) {
        if (node == null) {
            return;
        }
        TypeDescriptor desc = node.descriptor;
        Type self = new Type.Instance(desc);
        if (ctx.valueType == null) {
            desc.enumValueType = null;
            desc.enumValueOrder = TypeDescriptor.ValueOrder.NONE;
            desc.enumNeedsRuntimeDuplicateCheck = false;
            for (TypeNode.EnumConstAst c : node.enumConstAsts) {
                bindConstant(checker, c.declaration, self);
            }
            bindAliases(checker, node, self);
            return;
        }

        ScopeNode scope = checker.scopeOf(ctx.valueType);
        QualType qt =
                checker.annotator.qualAnnotation(ctx.valueType, scope, Capability.Position.STORED);
        Type backingType = qt.type();
        desc.enumValueType = backingType;
        TypeDescriptor.Member valMember = desc.members.get("value");
        if (valMember != null) {
            valMember.capability = Capability.CONST_SHARED;
        }

        boolean validBacking = validateBackingType(checker, desc, ctx.valueType, qt);
        if (!validBacking) {
            backingType = Type.ERROR;
        }

        boolean anyNonConst = false;
        List<TypeDescriptor.EnumConstant> seenConsts = new ArrayList<>();

        for (int i = 0; i < node.enumConstAsts.size(); i++) {
            TypeNode.EnumConstAst c = node.enumConstAsts.get(i);
            bindConstant(checker, c.declaration, self);
            if (c.initExpr == null) {
                continue;
            }
            Type initType =
                    backingType != Type.ERROR
                            ? checker.check(c.initExpr, backingType)
                            : checker.synth(c.initExpr);
            if (backingType != Type.ERROR && initType != Type.ERROR) {
                checker.subsumes(c.initExpr, initType, backingType);
            }
            ConstEval ev = evaluateConstInit(c.initExpr, backingType, desc);
            if (ev != null) {
                TypeDescriptor.EnumConstant ec =
                        new TypeDescriptor.EnumConstant(
                                c.name, c.ordinal, ev.value, ev.kind, ev.isNull);
                desc.enumConstants.set(i, ec);
                // Check compile-time duplicate against earlier literal constants.
                TypeDescriptor.EnumConstant dup = findDuplicate(seenConsts, ec);
                if (dup != null) {
                    checker.warn(
                            "Duplicate enum value: "
                                    + formatConstValue(ec)
                                    + " (already used by "
                                    + dup.name()
                                    + "). To define an alias, write 'def "
                                    + c.name
                                    + " = "
                                    + dup.name()
                                    + "'",
                            c.initExpr);
                } else {
                    seenConsts.add(ec);
                }
            } else {
                anyNonConst = true;
                desc.enumConstants.set(
                        i,
                        new TypeDescriptor.EnumConstant(
                                c.name, c.ordinal, null, PrimitiveKind.NONE, false));
            }
        }
        bindAliases(checker, node, self);

        desc.enumNeedsRuntimeDuplicateCheck = anyNonConst && desc.enumConstants.size() > 1;
        desc.enumValueOrder =
                anyNonConst ? TypeDescriptor.ValueOrder.NONE : computeValueOrder(desc);
    }

    /**
     * Records an enum constant or alias declaration as having the enum's own type, both as an
     * expression and as a declaration: a {@code static} block's frame bindings look every constant
     * and alias up by declaration, and an alias's value ({@code def GREY = GRAY}) is never scoped
     * as an expression of its own ({@code BIP056-D2}).
     */
    private static void bindConstant(
            TypeChecker checker, BabbleParser.DefExpressionContext def, Type self) {
        checker.walk.types.put(def, self);
        checker.walk.declarationTypes.put(def, self);
    }

    private static void bindAliases(TypeChecker checker, TypeNode node, Type self) {
        for (BabbleParser.DefExpressionContext aliasDef : node.enumAliasDefs.values()) {
            bindConstant(checker, aliasDef, self);
        }
    }

    private static boolean validateBackingType(
            TypeChecker checker,
            TypeDescriptor enumDesc,
            BabbleParser.TypeContext valueTypeCtx,
            QualType qt) {
        Type t = qt.type();
        if (t == Type.ERROR) {
            return false;
        }
        if (qt.capability() != Capability.CONST_SHARED || hasMutableNestedCap(t)) {
            checker.warn(
                    "Enum backing type must be const shared: " + valueTypeCtx.getText(),
                    valueTypeCtx);
            return false;
        }
        if (containsFloatOrDouble(t)) {
            checker.warn(
                    "Enum backing type cannot be float or double: " + TypeDisplay.display(t),
                    valueTypeCtx);
            return false;
        }
        if (t == Type.NULL || isDisallowedBackingType(t, enumDesc)) {
            checker.warn(
                    "Enum backing type must be deeply immutable: " + TypeDisplay.display(t),
                    valueTypeCtx);
            return false;
        }
        return true;
    }

    private static boolean containsFloatOrDouble(Type t) {
        if (Type.isFloatingScalar(t)) {
            return true;
        }
        if (t instanceof Type.Tuple tup) {
            for (Type.TupleElem e : tup.elements()) {
                if (containsFloatOrDouble(e.type())) {
                    return true;
                }
            }
        }
        if (t instanceof Type.Union u) {
            for (Type m : u.members()) {
                if (containsFloatOrDouble(m)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasMutableNestedCap(Type t) {
        if (t instanceof Type.Array arr) {
            return arr.elementCapability().isMut() || hasMutableNestedCap(arr.element());
        }
        if (t instanceof Type.Tuple tup) {
            for (Type.TupleElem e : tup.elements()) {
                if (e.capability().isMut() || hasMutableNestedCap(e.type())) {
                    return true;
                }
            }
        }
        if (t instanceof Type.JavaInstance ji) {
            for (Capability c : ji.typeArgCapabilities()) {
                if (c.isMut()) {
                    return true;
                }
            }
            for (Type arg : ji.typeArguments()) {
                if (hasMutableNestedCap(arg)) {
                    return true;
                }
            }
        }
        if (t instanceof Type.Instance inst) {
            for (Capability c : inst.typeArgCapabilities()) {
                if (c.isMut()) {
                    return true;
                }
            }
            for (Type arg : inst.typeArguments()) {
                if (hasMutableNestedCap(arg)) {
                    return true;
                }
            }
        }
        if (t instanceof Type.Union u) {
            for (Type m : u.members()) {
                if (hasMutableNestedCap(m)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isDisallowedBackingType(Type t, TypeDescriptor self) {
        if (t == Type.ANY
                || t == Type.NOTHING
                || t instanceof Type.Function
                || t instanceof Type.Overloaded
                || t instanceof Type.ClassValue
                || t instanceof Type.JavaClassValue
                || t instanceof Type.Module
                || t instanceof Type.JavaPackage
                || t instanceof Type.CoreCollection
                || t instanceof Type.CoreFlagSet
                || t instanceof Type.ArrayOfFactory) {
            return true;
        }
        if (t instanceof Type.Tuple tup) {
            for (Type.TupleElem e : tup.elements()) {
                if (isDisallowedBackingType(e.type(), self)) {
                    return true;
                }
            }
            return false;
        }
        if (t instanceof Type.Instance inst) {
            if (inst.descriptor() == self) {
                return true;
            }
            for (Type arg : inst.typeArguments()) {
                if (isDisallowedBackingType(arg, self)) {
                    return true;
                }
            }
            return false;
        }
        if (t instanceof Type.JavaInstance ji) {
            if (ji.type() == void.class || ji.type() == Void.class || ji.type() == Object.class) {
                return true;
            }
            for (Type arg : ji.typeArguments()) {
                if (isDisallowedBackingType(arg, self)) {
                    return true;
                }
            }
            return false;
        }
        if (t instanceof Type.Array arr) {
            return isDisallowedBackingType(arr.element(), self);
        }
        if (t instanceof Type.Union u) {
            for (Type m : u.members()) {
                if (isDisallowedBackingType(m, self)) {
                    return true;
                }
            }
            return false;
        }
        return false;
    }

    static boolean isNothrowEqualityType(Type t) {
        if (t == null
                || t == Type.ERROR
                || t == Type.NULL
                || Type.isCoreScalar(t)
                || t instanceof Type.FlagSet) {
            return true;
        }
        if (t instanceof Type.Union u) {
            return u.members().stream().allMatch(EnumChecker::isNothrowEqualityType);
        }
        if (t instanceof Type.Instance inst) {
            return inst.descriptor().isEnum() || inst.descriptor().isRecord();
        }
        if (t instanceof Type.JavaInstance ji) {
            return ji.type().isEnum() || CoreRuntimeTypes.isRange(ji.type());
        }
        return false;
    }

    private record ConstEval(Object value, PrimitiveKind kind, boolean isNull) {}

    private static ConstEval evaluateConstInit(
            ParserRuleContext expr, Type backingType, TypeDescriptor selfDesc) {
        ParserRuleContext unwrapped = ScopeAnalysis.unwrap(expr);
        if (unwrapped instanceof BabbleParser.NullContext) {
            return new ConstEval(null, PrimitiveKind.NONE, true);
        }
        if (unwrapped instanceof BabbleParser.BooleanContext b) {
            return new ConstEval(Boolean.parseBoolean(b.getText()), PrimitiveKind.BOOL, false);
        }
        if (unwrapped instanceof BabbleParser.IntegerContext ic) {
            try {
                if (org.babblelang.parser.NumericLiterals.isNonDecimal(ic.getText())) {
                    if (backingType == Type.BYTE) {
                        byte bv =
                                org.babblelang.parser.NumericLiterals.parseByte(
                                        ic.getText(), false);
                        return new ConstEval(bv, PrimitiveKind.BYTE, false);
                    }
                    if (backingType == Type.SHORT) {
                        short sv =
                                org.babblelang.parser.NumericLiterals.parseShort(
                                        ic.getText(), false);
                        return new ConstEval(sv, PrimitiveKind.SHORT, false);
                    }
                }
                int v = org.babblelang.parser.NumericLiterals.parseInt(ic.getText(), false);
                return widenIntegralConst(v, PrimitiveKind.INT, backingType);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        if (unwrapped instanceof BabbleParser.LongLiteralContext lc) {
            try {
                long v = org.babblelang.parser.NumericLiterals.parseLong(lc.getText(), false);
                return new ConstEval(v, PrimitiveKind.LONG, false);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        if (unwrapped instanceof BabbleParser.CharLiteralContext cc) {
            String text = cc.getText();
            char ch = org.babblelang.parser.StringLiterals.decodeChar(text);
            return new ConstEval(ch, PrimitiveKind.CHAR, false);
        }
        if (unwrapped instanceof BabbleParser.StringContext sc) {
            String decoded = org.babblelang.parser.StringLiterals.decode(sc.getStart());
            return new ConstEval(decoded, PrimitiveKind.NONE, false);
        }
        if (unwrapped instanceof BabbleParser.NegateContext neg) {
            ParserRuleContext op = ScopeAnalysis.unwrap(neg.operand);
            if (op instanceof BabbleParser.IntegerContext ic) {
                try {
                    int iv = org.babblelang.parser.NumericLiterals.parseInt(ic.getText(), true);
                    return widenIntegralConst(iv, PrimitiveKind.INT, backingType);
                } catch (NumberFormatException e) {
                    return null;
                }
            } else if (op instanceof BabbleParser.LongLiteralContext lc) {
                try {
                    long lv = org.babblelang.parser.NumericLiterals.parseLong(lc.getText(), true);
                    return new ConstEval(lv, PrimitiveKind.LONG, false);
                } catch (NumberFormatException e) {
                    return null;
                }
            }
        }
        if (unwrapped instanceof BabbleParser.SelectorContext sel
                && sel.nonOrExpr() != null
                && "value".equals(ScopeAnalysis.selectorName(sel))) {
            ParserRuleContext recv = ScopeAnalysis.unwrap(sel.nonOrExpr());
            if (recv instanceof BabbleParser.SelectorContext rsel
                    && rsel.nonOrExpr() == null
                    && rsel.ident() != null) {
                TypeDescriptor.EnumConstant earlier =
                        selfDesc.enumConstantByName(rsel.ident().getText());
                if (earlier != null && earlier.hasConstValue()) {
                    return new ConstEval(
                            earlier.constScalarValue(),
                            earlier.constScalarKind(),
                            earlier.hasConstNull());
                }
            }
        }
        if (unwrapped instanceof BabbleParser.BinaryOpContext bin
                && bin.op != null
                && bin.op.getType() == org.babblelang.parser.BabbleLexer.SHL) {
            ConstEval lv = evaluateConstInit(bin.left, backingType, selfDesc);
            ConstEval rv = evaluateConstInit(bin.right, Type.INT, selfDesc);
            if (lv != null
                    && rv != null
                    && !lv.isNull()
                    && !rv.isNull()
                    && lv.value() instanceof Number ln
                    && rv.value() instanceof Number rn) {
                int shift = rn.intValue();
                if (lv.kind() == PrimitiveKind.LONG && shift >= 0 && shift < 64) {
                    return new ConstEval(ln.longValue() << shift, PrimitiveKind.LONG, false);
                }
                if (lv.kind() == PrimitiveKind.INT && shift >= 0 && shift < 32) {
                    return widenIntegralConst(
                            ln.intValue() << shift, PrimitiveKind.INT, backingType);
                }
            }
        }
        return null;
    }

    private static ConstEval widenIntegralConst(int v, PrimitiveKind srcKind, Type backingType) {
        backingType = Type.unrefined(backingType);
        if (backingType == Type.BYTE && v >= Byte.MIN_VALUE && v <= Byte.MAX_VALUE) {
            return new ConstEval((byte) v, PrimitiveKind.BYTE, false);
        }
        if (backingType == Type.SHORT && v >= Short.MIN_VALUE && v <= Short.MAX_VALUE) {
            return new ConstEval((short) v, PrimitiveKind.SHORT, false);
        }
        if (backingType == Type.LONG) {
            return new ConstEval((long) v, PrimitiveKind.LONG, false);
        }
        return new ConstEval(v, srcKind, false);
    }

    private static TypeDescriptor.EnumConstant findDuplicate(
            List<TypeDescriptor.EnumConstant> seen, TypeDescriptor.EnumConstant candidate) {
        for (TypeDescriptor.EnumConstant prev : seen) {
            if (candidate.hasConstNull() && prev.hasConstNull()) {
                return prev;
            }
            if (!candidate.hasConstNull()
                    && !prev.hasConstNull()
                    && Operators.structuralEqual(
                            prev.constScalarValue(), candidate.constScalarValue())) {
                return prev;
            }
        }
        return null;
    }

    private static String formatConstValue(TypeDescriptor.EnumConstant ec) {
        if (ec.hasConstNull()) {
            return "null";
        }
        if (ec.constScalarValue() instanceof String s) {
            return "\"" + s + "\"";
        }
        if (ec.constScalarValue() instanceof Character c) {
            return "'" + c + "'";
        }
        return String.valueOf(ec.constScalarValue());
    }

    private static TypeDescriptor.ValueOrder computeValueOrder(TypeDescriptor desc) {
        List<TypeDescriptor.EnumConstant> consts = desc.enumConstants;
        if (consts.isEmpty()) {
            return TypeDescriptor.ValueOrder.NONE;
        }
        // ValueOrder applies only when all canonical constants have compile-time values of a
        // single totally ordered exact-equality scalar type (integral, char, or string).
        int family = -1; // 0 = integral, 1 = char, 2 = string
        for (TypeDescriptor.EnumConstant c : consts) {
            if (!c.hasConstValue() || c.hasConstNull()) {
                return TypeDescriptor.ValueOrder.NONE;
            }
            Object v = c.constScalarValue();
            int f;
            if (v instanceof Byte
                    || v instanceof Short
                    || v instanceof Integer
                    || v instanceof Long) {
                f = 0;
            } else if (v instanceof Character) {
                f = 1;
            } else if (v instanceof String) {
                f = 2;
            } else {
                return TypeDescriptor.ValueOrder.NONE;
            }
            if (family < 0) {
                family = f;
            } else if (family != f) {
                return TypeDescriptor.ValueOrder.NONE;
            }
        }
        if (consts.size() == 1) {
            return TypeDescriptor.ValueOrder.STRICTLY_INCREASING;
        }
        boolean strictlyInc = true;
        boolean strictlyDec = true;
        for (int i = 1; i < consts.size(); i++) {
            int cmp =
                    compareScalar(
                            consts.get(i - 1).constScalarValue(), consts.get(i).constScalarValue());
            if (cmp >= 0) {
                strictlyInc = false;
            }
            if (cmp <= 0) {
                strictlyDec = false;
            }
        }
        if (strictlyInc) {
            return TypeDescriptor.ValueOrder.STRICTLY_INCREASING;
        }
        if (strictlyDec) {
            return TypeDescriptor.ValueOrder.STRICTLY_DECREASING;
        }
        return TypeDescriptor.ValueOrder.DISTINCT_UNORDERED;
    }

    private static int compareScalar(Object a, Object b) {
        if (a instanceof Number na && b instanceof Number nb) {
            return Long.compare(na.longValue(), nb.longValue());
        }
        if (a instanceof Character ca && b instanceof Character cb) {
            return Character.compare(ca, cb);
        }
        return ((String) a).compareTo((String) b);
    }
}
