package org.babblelang.analysis;

import java.lang.reflect.Method;
import java.util.Collection;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.CoreCollectionSpec;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.types.TypeDisplay;
import org.babblelang.analysis.types.ValueEqualityOverlap;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstText;
import org.babblelang.common.SourceSpan;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.diagnostics.DiagnosticCode;
import org.babblelang.parser.NumericLiterals;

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
            List<AstExpr.CallArg> arguments,
            List<Type> argumentTypes,
            AstExpr.Call ctx) {
        if (!checker.inFile(ctx)
                || checker.seedingRecursion()
                || best == null
                || arguments.isEmpty()) {
            return;
        }
        if (!(ctx.callee() instanceof AstExpr.Select sel)) {
            return;
        }
        AstExpr receiverExpr = sel.target();
        Type rawReceiver = checker.walk.types.get(receiverExpr);
        if (Type.isUnresolved(rawReceiver)) {
            return;
        }
        Type receiverType = Type.withoutNull(rawReceiver);
        if (Type.isUnresolved(receiverType)
                || receiverType == Type.ANY
                || receiverType instanceof TypeVar) {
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
            AstExpr receiverExpr,
            Type receiverType,
            Method best,
            String name,
            List<AstExpr.CallArg> arguments,
            List<Type> argumentTypes,
            AstExpr.Call ctx) {
        Type projected = checker.algebra.projectToJava(receiverType, Collection.class);
        if (!(projected instanceof JavaInstanceType colInst)
                || colInst.typeArguments().size() != 1) {
            return;
        }
        Type elemType = colInst.typeArguments().getFirst();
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
                    arguments.getFirst().value(),
                    argumentTypes.getFirst(),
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
            Type argType = argumentTypes.getFirst();
            if (!Type.isUnresolved(argType)
                    && argType != Type.NULL
                    && !ValueEqualityOverlap.overlapsJavaEquality(
                            checker.algebra, argType, elemType)) {
                reportIncompatibleLookup(
                        checker, name, "element", elemType, argType, arguments.getFirst().value());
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
            AstExpr argExpr = arguments.getFirst().value();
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
                Type argType = Type.withoutNull(argumentTypes.getFirst());
                Type projOther = checker.algebra.projectToJava(argType, Collection.class);
                if (projOther instanceof JavaInstanceType otherInst
                        && otherInst.typeArguments().size() == 1) {
                    Type otherElem = otherInst.typeArguments().getFirst();
                    if (!Type.isUnresolved(otherElem)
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
            AstExpr receiverExpr,
            Type elemType,
            Class<?> paramClass,
            AstExpr argExpr,
            Type argType,
            AstExpr.Call ctx) {
        if (EqualityAndTestChecks.isInsideLiterally(checker, ctx)) {
            return;
        }
        boolean intOrNumberList =
                Type.unrefined(elemType) == Type.INT
                        || (elemType instanceof JavaInstanceType ji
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
                                || (argType instanceof JavaInstanceType ji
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
            TypeChecker checker, AstExpr receiverExpr, AstExpr argExpr) {
        AstExpr cur = CallableTyper.unwrapSingleExprBlocks(argExpr);
        if (cur instanceof AstExpr.Binary bin) {
            return referencesReceiverSize(checker, receiverExpr, bin.left())
                    || referencesReceiverSize(checker, receiverExpr, bin.right());
        }
        if (cur instanceof AstExpr.Call call
                && call.args().isEmpty()
                && CallableTyper.unwrapSingleExprBlocks(call.callee()) instanceof AstExpr.Select sel
                && "size".equals(sel.member())) {
            return isSameReferencePath(checker, receiverExpr, sel.target());
        }
        return false;
    }

    private static boolean isExplicitIntConversion(AstExpr expr) {
        AstExpr cur = CallableTyper.unwrapSingleExprBlocks(expr);
        if (cur instanceof AstExpr.Call call && call.args().size() == 1) {
            AstExpr callee = CallableTyper.unwrapSingleExprBlocks(call.callee());
            if (callee instanceof AstExpr.CoreScalar sr
                    && sr.kind() == AstExpr.CoreScalarKind.INT) {
                return true;
            }
            if (callee instanceof AstExpr.Select sel && "intValue".equals(sel.member())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isExplicitIntegerBox(TypeChecker checker, AstExpr expr) {
        AstExpr cur = CallableTyper.unwrapSingleExprBlocks(expr);
        if (cur instanceof AstExpr.Call call
                && call.args().size() == 1
                && CallableTyper.unwrapSingleExprBlocks(call.callee()) instanceof AstExpr.Select sel
                && "valueOf".equals(sel.member())) {
            Type recv = checker.walk.types.get(sel.target());
            return recv instanceof Type.JavaClassValue jc && jc.type() == Integer.class;
        }
        return false;
    }

    private static void checkMapMethod(
            TypeChecker checker,
            Type receiverType,
            Method best,
            String name,
            List<AstExpr.CallArg> arguments,
            List<Type> argumentTypes) {
        Type projected = checker.algebra.projectToJava(receiverType, Map.class);
        if (!(projected instanceof JavaInstanceType mapInst)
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
            Type keyArg = argumentTypes.getFirst();
            if (!Type.isUnresolved(keyArg)
                    && keyArg != Type.NULL
                    && !ValueEqualityOverlap.overlapsJavaEquality(
                            checker.algebra, keyArg, keyType)) {
                reportIncompatibleLookup(
                        checker, name, "key", keyType, keyArg, arguments.getFirst().value());
            }
        }
        if (arity == 1
                && params.length == 1
                && params[0] == Object.class
                && "containsValue".equals(name)) {
            Type valArg = argumentTypes.getFirst();
            if (!Type.isUnresolved(valArg)
                    && valArg != Type.NULL
                    && !ValueEqualityOverlap.overlapsJavaEquality(
                            checker.algebra, valArg, valType)) {
                reportIncompatibleLookup(
                        checker, name, "value", valType, valArg, arguments.getFirst().value());
            }
        }
        if (arity == 2
                && params.length == 2
                && params[0] == Object.class
                && params[1] == Object.class
                && "remove".equals(name)) {
            Type valArg = argumentTypes.get(1);
            if (!Type.isUnresolved(valArg)
                    && valArg != Type.NULL
                    && !ValueEqualityOverlap.overlapsJavaEquality(
                            checker.algebra, valArg, valType)) {
                reportIncompatibleLookup(
                        checker, name, "value", valType, valArg, arguments.get(1).value());
            }
        }
    }

    private static void reportIncompatibleLookup(
            TypeChecker checker,
            String methodName,
            String role,
            Type containerElemType,
            Type actualArgType,
            AstNode at) {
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
            TypeChecker checker, CoreCollectionSpec spec, List<AstExpr.CallArg> args) {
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
        for (AstExpr.CallArg arg : args) {
            if (arg.spread() || arg.label() != null) {
                continue;
            }
            AstExpr keyExpr = isMap ? extractEntryKeyExpr(checker, arg.value()) : arg.value();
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

    private static AstExpr extractEntryKeyExpr(TypeChecker checker, AstExpr expr) {
        AstExpr cur = CallableTyper.unwrapSingleExprBlocks(expr);
        if (!(cur instanceof AstExpr.Call call)) {
            return null;
        }
        AstExpr callee = CallableTyper.unwrapSingleExprBlocks(call.callee());
        if (!(callee instanceof AstExpr.Ident id)
                || !"entry".equals(id.name())
                || checker.pass.analysis.lowering().builtinIdent(id)
                        != LoweringMetadata.BuiltinIdentKind.COLLECTION) {
            return null;
        }
        List<AstExpr.CallArg> entryArgs = call.args();
        if (entryArgs.size() != 2) {
            return null;
        }
        if ("value".equals(entryArgs.get(0).label())) {
            return entryArgs.get(1).value();
        }
        return entryArgs.get(0).value();
    }

    private record ConstKey(String tag, Object value, String display) {}

    private static ConstKey extractConstantKey(TypeChecker checker, AstExpr expr) {
        AstExpr cur = CallableTyper.unwrapSingleExprBlocks(expr);
        int sign = 1;
        if (cur instanceof AstExpr.Negate neg) {
            sign = -1;
            cur = CallableTyper.unwrapSingleExprBlocks(neg.operand());
        }
        if (sign == 1) {
            if (cur instanceof AstExpr.NullLit) {
                return new ConstKey("null", "null", "null");
            }
            if (cur instanceof AstExpr.BoolLit b) {
                return new ConstKey("bool", b.value(), b.value() ? "true" : "false");
            }
            if (cur instanceof AstExpr.CharLit c) {
                return new ConstKey("char", c.value(), c.rawText());
            }
            if (cur instanceof AstExpr.StringLit s) {
                return new ConstKey("string", s.value(), s.rawText());
            }
            Object resolved = checker.walk.resolvedLiterals.get(cur);
            if (resolved != null) {
                return new ConstKey(resolved.getClass().getName(), resolved, AstText.compact(cur));
            }
            if (cur instanceof AstExpr.Select sel) {
                Type recv = checker.walk.types.get(sel.target());
                if (recv instanceof Type.ClassValue cv && cv.descriptor().isEnum()) {
                    String member = sel.member();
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
        if (cur instanceof AstExpr.IntLit lit) {
            try {
                int val = NumericLiterals.parseInt(lit.rawText(), sign < 0);
                return new ConstKey("int", val, (sign < 0 ? "-" : "") + lit.rawText());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        if (cur instanceof AstExpr.LongLit lit) {
            String t = lit.rawText();
            try {
                long val = NumericLiterals.parseLong(t, sign < 0);
                return new ConstKey("long", val, (sign < 0 ? "-" : "") + t);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    static boolean isSameReferencePath(TypeChecker checker, AstExpr a, AstExpr b) {
        String pa = canonicalRefPath(checker, a);
        return pa != null && pa.equals(canonicalRefPath(checker, b));
    }

    private static String canonicalRefPath(TypeChecker checker, AstExpr expr) {
        AstExpr cur = CallableTyper.unwrapSingleExprBlocks(expr);
        if (cur instanceof AstExpr.This) {
            return "this";
        }
        if (cur instanceof AstExpr.Ident id) {
            ScopeNode scope = checker.facts.occurrenceScopes.get(id);
            Object decl = scope != null ? TypeChecker.resolveName(id, id.name(), scope) : null;
            if (decl instanceof AstNode dCtx) {
                return "decl@" + System.identityHashCode(dCtx);
            }
            return null;
        }
        if (cur instanceof AstExpr.Select sel) {
            if (sel.safe()) {
                return null;
            }
            String base = canonicalRefPath(checker, sel.target());
            return base != null ? base + "." + sel.member() : null;
        }
        return null;
    }
}
