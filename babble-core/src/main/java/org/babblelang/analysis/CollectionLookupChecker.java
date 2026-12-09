package org.babblelang.analysis;

import java.lang.reflect.Method;
import java.util.Collection;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.analysis.model.CoreCollectionSpec;
import org.babblelang.analysis.model.Type;
import org.babblelang.common.SourceSpan;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.diagnostics.DiagnosticCode;
import org.babblelang.parser.BabbleParser;
import org.babblelang.parser.StringLiterals;

/**
 * ErrorProne-inspired collection and map bug checks ({@code BIP066-I1}):
 *
 * <ul>
 *   <li>{@code E0235} ({@code CollectionIncompatibleType}): {@code Object}-accepting lookup and
 *       removal methods on {@link Collection}, {@link List}, {@link Deque}, and {@link Map} whose
 *       argument domain cannot equal any stored element/key/value under {@link
 *       ValueEqualityOverlap#overlapsJavaEquality}.
 *   <li>{@code E0235} ({@code ModifyingCollectionWithItself}): {@code c.addAll(c)}, {@code
 *       c.removeAll(c)}, and {@code c.retainAll(c)} on the same collection binding.
 *   <li>{@code W0006} ({@code ListRemoveAmbiguous}): {@code xs.remove(i)} on {@code list of int}
 *       (disambiguated via {@code removeFirst()}, {@code removeLast()}, {@code int(index)}, or
 *       {@code java.lang.Integer.valueOf(elem)}).
 *   <li>{@code W0007} ({@code DuplicateMapKeys}): duplicate compile-time constant elements in
 *       {@code set(...)}/{@code sortedset(...)} or keys in {@code map(...)}/{@code sortedmap(...)}.
 * </ul>
 */
final class CollectionLookupChecker {
    private CollectionLookupChecker() {}

    static void checkJavaMethodCall(
            TypeChecker checker,
            Method best,
            List<BabbleParser.CallParameterContext> arguments,
            List<Type> argumentTypes,
            BabbleParser.CallContext ctx) {
        if (!checker.inFile(ctx)
                || checker.seedingRecursion()
                || best == null
                || arguments.isEmpty()) {
            return;
        }
        if (!(ScopeAnalysis.unwrap(ctx.nonOrExpr()) instanceof BabbleParser.SelectorContext sel)
                || sel.nonOrExpr() == null) {
            return;
        }
        ParserRuleContext receiverExpr = sel.nonOrExpr();
        Type rawReceiver = checker.walk.types.get(receiverExpr);
        if (TypeChecker.isUnresolved(rawReceiver)) {
            return;
        }
        Type receiverType = Type.withoutNull(rawReceiver);
        if (TypeChecker.isUnresolved(receiverType)
                || receiverType == Type.ANY
                || receiverType instanceof Type.TypeVar) {
            return;
        }
        Class<?> declaring = best.getDeclaringClass();
        String name = best.getName();
        int arity = arguments.size();
        if (argumentTypes.size() < arity) {
            return;
        }

        if (Collection.class.isAssignableFrom(declaring)) {
            checkCollectionMethod(
                    checker, receiverExpr, receiverType, best, name, arguments, argumentTypes, ctx);
        } else if (Map.class.isAssignableFrom(declaring)) {
            checkMapMethod(checker, receiverType, best, name, arguments, argumentTypes);
        }
    }

    private static void checkCollectionMethod(
            TypeChecker checker,
            ParserRuleContext receiverExpr,
            Type receiverType,
            Method best,
            String name,
            List<BabbleParser.CallParameterContext> arguments,
            List<Type> argumentTypes,
            BabbleParser.CallContext ctx) {
        Type projected = checker.algebra.projectToJava(receiverType, Collection.class);
        if (!(projected instanceof Type.JavaInstance colInst)
                || colInst.typeArguments().size() != 1) {
            return;
        }
        Type elemType = colInst.typeArguments().get(0);
        int arity = arguments.size();
        Class<?>[] params = best.getParameterTypes();

        if (arity == 1
                && "remove".equals(name)
                && List.class.isAssignableFrom(best.getDeclaringClass())) {
            checkAmbiguousListRemove(
                    checker,
                    receiverExpr,
                    elemType,
                    params[0],
                    arguments.get(0).expression(),
                    argumentTypes.get(0),
                    ctx);
        }

        if (arity == 1
                && params.length == 1
                && params[0] == Object.class
                && ("contains".equals(name)
                        || "remove".equals(name)
                        || "indexOf".equals(name)
                        || "lastIndexOf".equals(name)
                        || "removeFirstOccurrence".equals(name)
                        || "removeLastOccurrence".equals(name))) {
            Type argType = argumentTypes.get(0);
            if (!TypeChecker.isUnresolved(argType)
                    && argType != Type.NULL
                    && !ValueEqualityOverlap.overlapsJavaEquality(
                            checker.algebra, argType, elemType)) {
                reportIncompatibleLookup(
                        checker, name, "element", elemType, argType, arguments.get(0).expression());
            }
            return;
        }

        if (arity == 1
                && params.length == 1
                && Collection.class.isAssignableFrom(params[0])
                && ("containsAll".equals(name)
                        || "removeAll".equals(name)
                        || "retainAll".equals(name)
                        || "addAll".equals(name))) {
            ParserRuleContext argExpr = arguments.get(0).expression();
            if (!"containsAll".equals(name)
                    && isSameReferencePath(checker, receiverExpr, argExpr)) {
                String src = checker.pass.analysis.sourceName();
                SourceSpan span = AstSpans.of(src, ctx);
                String help =
                        "removeAll".equals(name)
                                ? "use clear() to empty a collection"
                                : ("retainAll".equals(name)
                                        ? "retainAll on itself has no effect; remove this call"
                                        : "copy the collection before calling addAll on itself");
                checker.diagSink.addDiagnostic(
                        Diagnostic.error(
                                        DiagnosticCode.E0235,
                                        "Modifying collection with itself in '" + name + "'",
                                        span)
                                .primaryLabel("receiver and argument refer to the same collection")
                                .help(help)
                                .build());
                return;
            }
            if (!"addAll".equals(name)) {
                Type argType = Type.withoutNull(argumentTypes.get(0));
                Type projOther = checker.algebra.projectToJava(argType, Collection.class);
                if (projOther instanceof Type.JavaInstance otherInst
                        && otherInst.typeArguments().size() == 1) {
                    Type otherElem = otherInst.typeArguments().get(0);
                    if (!TypeChecker.isUnresolved(otherElem)
                            && !ValueEqualityOverlap.overlapsJavaEquality(
                                    checker.algebra, otherElem, elemType)) {
                        reportIncompatibleLookup(
                                checker, name, "element", elemType, otherElem, argExpr);
                    }
                }
            }
        }
    }

    private static void checkAmbiguousListRemove(
            TypeChecker checker,
            ParserRuleContext receiverExpr,
            Type elemType,
            Class<?> paramClass,
            ParserRuleContext argExpr,
            Type argType,
            BabbleParser.CallContext ctx) {
        if (EqualityAndTestChecks.isInsideLiterally(ctx)) {
            return;
        }
        boolean intOrNumberList =
                Type.unrefined(elemType) == Type.INT
                        || (elemType instanceof Type.JavaInstance ji
                                && (ji.type() == Integer.class || ji.type() == Number.class));
        if (!intOrNumberList) {
            return;
        }
        if (paramClass == int.class
                && (isExplicitIntConversion(argExpr)
                        || referencesReceiverSize(checker, receiverExpr, argExpr))) {
            return;
        }
        if (paramClass == Object.class && isExplicitIntegerBox(checker, argExpr)) {
            return;
        }
        if (paramClass == int.class
                || (paramClass == Object.class
                        && (Type.unrefined(argType) == Type.INT
                                || (argType instanceof Type.JavaInstance ji
                                        && ji.type() == Integer.class)))) {
            String src = checker.pass.analysis.sourceName();
            SourceSpan span = AstSpans.of(src, ctx);
            String mode = paramClass == int.class ? "index" : "element";
            checker.diagSink.addWarning(
                    Diagnostic.warning(
                                    DiagnosticCode.W0006,
                                    "Ambiguous list.remove call on list of "
                                            + TypeDisplay.display(elemType)
                                            + " (resolves to "
                                            + mode
                                            + " removal)",
                                    span)
                            .primaryLabel("ambiguous index vs. element removal")
                            .help(
                                    "use remove(int(idx)) (or removeFirst()/removeLast() on JVM)"
                                            + " for index removal, or"
                                            + " remove(java.lang.Integer.valueOf(v)) for element"
                                            + " removal")
                            .build());
        }
    }

    private static boolean referencesReceiverSize(
            TypeChecker checker, ParserRuleContext receiverExpr, ParserRuleContext argExpr) {
        ParserRuleContext cur = unwrapParens(argExpr);
        if (cur instanceof BabbleParser.BinaryOpContext bin) {
            return referencesReceiverSize(checker, receiverExpr, bin.left)
                    || referencesReceiverSize(checker, receiverExpr, bin.right);
        }
        if (cur instanceof BabbleParser.CallContext call
                && call.callParameters().callParameter().isEmpty()
                && unwrapParens(call.nonOrExpr()) instanceof BabbleParser.SelectorContext sel
                && "size".equals(ScopeAnalysis.selectorName(sel))
                && sel.nonOrExpr() != null) {
            return isSameReferencePath(checker, receiverExpr, sel.nonOrExpr());
        }
        return false;
    }

    private static boolean isExplicitIntConversion(ParserRuleContext expr) {
        ParserRuleContext cur = unwrapParens(expr);
        if (cur instanceof BabbleParser.CallContext call
                && call.callParameters().callParameter().size() == 1) {
            ParserRuleContext callee = unwrapParens(call.nonOrExpr());
            if (callee instanceof BabbleParser.CoreScalarRefContext sr
                    && "int".equals(sr.coreScalarKeyword().getText())) {
                return true;
            }
            if (callee instanceof BabbleParser.SelectorContext sel
                    && "intValue".equals(ScopeAnalysis.selectorName(sel))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isExplicitIntegerBox(TypeChecker checker, ParserRuleContext expr) {
        ParserRuleContext cur = unwrapParens(expr);
        if (cur instanceof BabbleParser.CallContext call
                && call.callParameters().callParameter().size() == 1
                && unwrapParens(call.nonOrExpr()) instanceof BabbleParser.SelectorContext sel
                && "valueOf".equals(ScopeAnalysis.selectorName(sel))
                && sel.nonOrExpr() != null) {
            Type recv = checker.walk.types.get(sel.nonOrExpr());
            return recv instanceof Type.JavaClassValue jc && jc.type() == Integer.class;
        }
        return false;
    }

    private static void checkMapMethod(
            TypeChecker checker,
            Type receiverType,
            Method best,
            String name,
            List<BabbleParser.CallParameterContext> arguments,
            List<Type> argumentTypes) {
        Type projected = checker.algebra.projectToJava(receiverType, Map.class);
        if (!(projected instanceof Type.JavaInstance mapInst)
                || mapInst.typeArguments().size() != 2) {
            return;
        }
        Type keyType = mapInst.typeArguments().get(0);
        Type valType = mapInst.typeArguments().get(1);
        int arity = arguments.size();
        Class<?>[] params = best.getParameterTypes();

        if (arity >= 1
                && params.length >= 1
                && params[0] == Object.class
                && ("get".equals(name)
                        || "containsKey".equals(name)
                        || "remove".equals(name)
                        || "getOrDefault".equals(name))) {
            Type keyArg = argumentTypes.get(0);
            if (!TypeChecker.isUnresolved(keyArg)
                    && keyArg != Type.NULL
                    && !ValueEqualityOverlap.overlapsJavaEquality(
                            checker.algebra, keyArg, keyType)) {
                reportIncompatibleLookup(
                        checker, name, "key", keyType, keyArg, arguments.get(0).expression());
            }
        }
        if (arity == 1
                && params.length == 1
                && params[0] == Object.class
                && "containsValue".equals(name)) {
            Type valArg = argumentTypes.get(0);
            if (!TypeChecker.isUnresolved(valArg)
                    && valArg != Type.NULL
                    && !ValueEqualityOverlap.overlapsJavaEquality(
                            checker.algebra, valArg, valType)) {
                reportIncompatibleLookup(
                        checker, name, "value", valType, valArg, arguments.get(0).expression());
            }
        }
        if (arity == 2
                && params.length == 2
                && params[0] == Object.class
                && params[1] == Object.class
                && "remove".equals(name)) {
            Type valArg = argumentTypes.get(1);
            if (!TypeChecker.isUnresolved(valArg)
                    && valArg != Type.NULL
                    && !ValueEqualityOverlap.overlapsJavaEquality(
                            checker.algebra, valArg, valType)) {
                reportIncompatibleLookup(
                        checker, name, "value", valType, valArg, arguments.get(1).expression());
            }
        }
    }

    private static void reportIncompatibleLookup(
            TypeChecker checker,
            String methodName,
            String role,
            Type containerElemType,
            Type actualArgType,
            ParserRuleContext at) {
        String src = checker.pass.analysis.sourceName();
        SourceSpan span = AstSpans.of(src, at);
        String expDisp = TypeDisplay.display(containerElemType);
        String actDisp = TypeDisplay.display(actualArgType);
        String msg =
                "Incompatible "
                        + role
                        + " type for '"
                        + methodName
                        + "': container holds "
                        + expDisp
                        + ", got "
                        + actDisp;
        checker.diagSink.addDiagnostic(
                Diagnostic.error(DiagnosticCode.E0235, msg, span)
                        .primaryLabel("'" + actDisp + "' can never match '" + expDisp + "'")
                        .build());
    }

    static void checkDuplicateFactoryConstants(
            TypeChecker checker,
            CoreCollectionSpec spec,
            List<BabbleParser.CallParameterContext> args) {
        if (args.size() < 2 || checker.seedingRecursion()) {
            return;
        }
        boolean isSet = spec == CoreCollectionSpec.SET || spec == CoreCollectionSpec.SORTEDSET;
        boolean isMap = spec.isMap;
        if (!isSet && !isMap) {
            return;
        }
        String src = checker.pass.analysis.sourceName();
        Map<ConstKey, SourceSpan> seen = new LinkedHashMap<>();
        for (BabbleParser.CallParameterContext arg : args) {
            if (arg.spread != null || ScopeAnalysis.callParamName(arg) != null) {
                continue;
            }
            ParserRuleContext keyExpr =
                    isMap ? extractEntryKeyExpr(arg.expression()) : arg.expression();
            if (keyExpr == null || !checker.inFile(keyExpr)) {
                continue;
            }
            ConstKey key = extractConstantKey(checker, keyExpr);
            if (key == null) {
                continue;
            }
            SourceSpan span = AstSpans.of(src, keyExpr);
            SourceSpan prev = seen.putIfAbsent(key, span);
            if (prev != null) {
                String label = isMap ? "Duplicate map key" : "Duplicate set element";
                checker.diagSink.addWarning(
                        Diagnostic.warning(
                                        DiagnosticCode.W0007,
                                        label + " in " + spec.kind + "(...): " + key.display(),
                                        span)
                                .primaryLabel("duplicate " + (isMap ? "key" : "element"))
                                .secondary(prev, "first occurrence here")
                                .build());
            }
        }
    }

    private static ParserRuleContext extractEntryKeyExpr(ParserRuleContext expr) {
        ParserRuleContext cur = unwrapParens(expr);
        if (!(cur instanceof BabbleParser.CallContext call)) {
            return null;
        }
        ParserRuleContext callee = unwrapParens(call.nonOrExpr());
        if (!(callee instanceof BabbleParser.CoreCollectionContext cc)
                || !"entry".equals(cc.coreCollectionKeyword().getText())) {
            return null;
        }
        List<BabbleParser.CallParameterContext> entryArgs = call.callParameters().callParameter();
        if (entryArgs.size() != 2) {
            return null;
        }
        String n0 = ScopeAnalysis.callParamName(entryArgs.get(0));
        if ("value".equals(n0)) {
            return entryArgs.get(1).expression();
        }
        return entryArgs.get(0).expression();
    }

    private record ConstKey(String tag, Object value, String display) {}

    private static ConstKey extractConstantKey(TypeChecker checker, ParserRuleContext expr) {
        ParserRuleContext cur = unwrapParens(expr);
        int sign = 1;
        if (cur instanceof BabbleParser.NegateContext neg) {
            sign = -1;
            cur = unwrapParens(neg.operand);
        }
        if (sign == 1) {
            if (cur instanceof BabbleParser.NullContext) {
                return new ConstKey("null", "null", "null");
            }
            if (cur instanceof BabbleParser.BooleanContext b) {
                return new ConstKey("bool", Boolean.valueOf(b.getText()), b.getText());
            }
            if (cur instanceof BabbleParser.CharLiteralContext c) {
                return new ConstKey("char", StringLiterals.decodeChar(c.getText()), c.getText());
            }
            if (cur instanceof BabbleParser.StringContext s) {
                return new ConstKey("string", StringLiterals.decode(s), s.getText());
            }
            Object resolved = checker.walk.resolvedLiterals.get(cur);
            if (resolved != null) {
                return new ConstKey(resolved.getClass().getName(), resolved, cur.getText());
            }
            if (cur instanceof BabbleParser.SelectorContext sel && sel.nonOrExpr() != null) {
                Type recv = checker.walk.types.get(sel.nonOrExpr());
                if (recv instanceof Type.ClassValue cv && cv.descriptor().isEnum()) {
                    String member = ScopeAnalysis.selectorName(sel);
                    int ord = cv.descriptor().enumOrdinal(member);
                    if (ord >= 0) {
                        return new ConstKey(
                                "enum:" + cv.descriptor().id,
                                ord,
                                cv.descriptor().name + "." + member);
                    }
                }
            }
        }
        if (cur instanceof BabbleParser.IntegerContext lit) {
            try {
                long raw = Long.parseLong(lit.getText()) * sign;
                if (raw >= Integer.MIN_VALUE && raw <= Integer.MAX_VALUE) {
                    return new ConstKey("int", (int) raw, (sign < 0 ? "-" : "") + lit.getText());
                }
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        if (cur instanceof BabbleParser.LongLiteralContext lit) {
            String t = lit.getText();
            String digits = t.substring(0, t.length() - 1);
            try {
                long val = sign < 0 ? Long.parseLong("-" + digits) : Long.parseLong(digits);
                return new ConstKey("long", val, (sign < 0 ? "-" : "") + t);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    static boolean isSameReferencePath(
            TypeChecker checker, ParserRuleContext a, ParserRuleContext b) {
        String pa = canonicalRefPath(checker, a);
        return pa != null && pa.equals(canonicalRefPath(checker, b));
    }

    private static String canonicalRefPath(TypeChecker checker, ParserRuleContext expr) {
        ParserRuleContext cur = unwrapParens(expr);
        if (cur instanceof BabbleParser.ThisExpressionContext) {
            return "this";
        }
        if (cur instanceof BabbleParser.SelectorContext sel) {
            String name = ScopeAnalysis.selectorName(sel);
            if (sel.nonOrExpr() == null) {
                ScopeNode scope = checker.facts.occurrenceScopes.get(sel);
                Object decl = scope != null ? TypeChecker.resolveName(sel, name, scope) : null;
                if (decl instanceof ParserRuleContext dCtx) {
                    return "decl@" + System.identityHashCode(dCtx);
                }
                return null;
            }
            if (sel.safe != null) {
                return null;
            }
            String base = canonicalRefPath(checker, sel.nonOrExpr());
            return base != null ? base + "." + name : null;
        }
        return null;
    }

    private static ParserRuleContext unwrapParens(ParserRuleContext expr) {
        ParserRuleContext cur = ScopeAnalysis.unwrap(expr);
        while (cur instanceof BabbleParser.BlockExpressionContext b
                && b.block().expression().size() == 1) {
            cur = ScopeAnalysis.unwrap(b.block().expression(0));
        }
        return cur;
    }
}
