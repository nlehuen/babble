package org.babblelang.analysis;

import java.util.List;
import java.util.stream.Collectors;
import org.babblelang.analysis.model.Type;

/**
 * Types as Babble source writes them (docs/design/bip012_grammar-improvements.md): {@code list of
 * int}, {@code map of (string, int)}, {@code fn io (n: int): string}, {@code (list of int)?}. What
 * {@code :type} shows in the interactive mode (docs/design/bip004_repl.md §9). Diagnostics keep
 * {@link Type#toString()}, which their wording relies on.
 */
final class TypeDisplay {
    private TypeDisplay() {}

    static String display(Type type) {
        return switch (type) {
            case Type.Union union -> union(union);
            case Type.Intersection intersection ->
                    intersection.members().stream()
                            .map(m ->
                                    m instanceof Type.Function
                                                    || m instanceof Type.Overloaded
                                                    || m instanceof Type.Union
                                            ? "(" + display(m) + ")"
                                            : display(m))
                            .collect(Collectors.joining(" & "));
            case Type.Array array ->
                    "array" + of(List.of(array.element()), List.of(array.elementCapability()));
            case Type.ArrayOfFactory af ->
                    af.element() == null
                            ? "array.of"
                            : "(array"
                                    + of(List.of(af.element()), List.of(af.elementCapability()))
                                    + ").of";
            case Type.Function function -> function(function);
            case Type.Overloaded overloaded ->
                    "overload ("
                            + overloaded.alternatives().stream()
                                    .map(TypeDisplay::function)
                                    .collect(Collectors.joining(", "))
                            + ")";
            case Type.Instance instance ->
                    instance.descriptor().name
                            + of(instance.typeArguments(), instance.typeArgCapabilities());
            case Type.ClassValue value ->
                    (value.descriptor().isInterface() ? "interface " : "class ")
                            + value.descriptor().name
                            + of(value.typeArguments(), value.typeArgCapabilities());
            case Type.CoreCollection collection ->
                    collection.kind()
                            + of(collection.typeArguments(), collection.typeArgCapabilities());
            case Type.JavaInstance instance ->
                    javaName(instance)
                            + of(instance.typeArguments(), instance.typeArgCapabilities());
            case Type.JavaClassValue value ->
                    "class "
                            + value.type().getName()
                            + of(value.typeArguments(), value.typeArgCapabilities());
            default -> type.toString();
        };
    }

    private static String union(Type.Union union) {
        List<Type> members = union.members();
        if (members.size() == 2 && members.get(1) == Type.NULL) {
            Type base = members.get(0);
            return (simple(base) ? display(base) : "(" + display(base) + ")") + "?";
        }
        return members.stream()
                .map(m ->
                        m instanceof Type.Function || m instanceof Type.Union
                                ? "(" + display(m) + ")"
                                : display(m))
                .collect(Collectors.joining(" | "));
    }

    private static String function(Type.Function function) {
        StringBuilder text = new StringBuilder("fn ");
        List<Type.TypeVar> tparams = function.typeParameters();
        if (!tparams.isEmpty()) {
            text.append("of ");
            if (tparams.size() == 1 && tparams.get(0).bound() == null) {
                text.append(tparams.get(0).name());
            } else {
                text.append('(');
                for (int i = 0; i < tparams.size(); i++) {
                    if (i > 0) {
                        text.append(", ");
                    }
                    Type.TypeVar tv = tparams.get(i);
                    text.append(tv.name());
                    if (tv.bound() != null) {
                        text.append(": ").append(display(tv.bound()));
                    }
                }
                text.append(')');
            }
            text.append(' ');
        }
        String prefix = function.effects().formatDeclaredPrefix().strip();
        if (!prefix.isEmpty()) {
            text.append(prefix).append(' ');
        }
        {
            List<String> names = function.callingNames();
            if (!names.isEmpty()) {
                text.append("calling ")
                        .append(
                                names.size() == 1
                                        ? names.get(0)
                                        : "(" + String.join(", ", names) + ")")
                        .append(' ');
            }
        }
        text.append('(');
        boolean emittedKwSep = false;
        boolean sawRest = false;
        List<Type.Parameter> params = function.parameters();
        for (int i = 0; i < params.size(); i++) {
            if (i > 0) {
                text.append(", ");
            }
            Type.Parameter p = params.get(i);
            if (p.keywordOnly() && !emittedKwSep && !sawRest) {
                text.append("..., ");
                emittedKwSep = true;
            }
            if (p.rest()) {
                sawRest = true;
            }
            text.append(parameter(p));
        }
        text.append(')');
        if (function.result() != Type.ERROR) {
            String retPrefix =
                    suppressCapabilityPrefix(function.result())
                            ? ""
                            : function.returnCapability().surfacePrefixNonStored();
            text.append(": ").append(retPrefix).append(display(function.result()));
        }
        return text.toString();
    }

    private static boolean suppressCapabilityPrefix(Type t) {
        Type base = Type.withoutNull(t);
        return Type.isCoreScalar(base)
                || base == Type.STRING
                || base == Type.NULL
                || base == Type.NOTHING;
    }

    private static String parameter(Type.Parameter parameter) {
        String typeStr = "";
        if (parameter.type() != Type.ERROR) {
            String capPrefix = parameter.capability().surfacePrefixNonStored();
            if (parameter.rest()) {
                Type t = parameter.type();
                String rendered = display(t);
                boolean needsParens =
                        (t instanceof Type.Union u
                                        && !(u.members().size() == 2
                                                && u.members().get(1) == Type.NULL))
                                || t instanceof Type.Intersection
                                || t instanceof Type.Function;
                typeStr =
                        ": " + capPrefix + (needsParens ? "(" + rendered + ")" : rendered) + "...";
            } else {
                typeStr = ": " + capPrefix + display(parameter.type());
            }
        }
        return parameter.name() + typeStr + (parameter.optional() ? " = ..." : "");
    }

    /** {@code of int}, {@code of (string, int)}, or nothing without type arguments. */
    private static String of(
            List<Type> arguments, List<org.babblelang.analysis.model.Capability> caps) {
        if (arguments.isEmpty()) {
            return "";
        }
        if (arguments.size() == 1 && simple(arguments.get(0))) {
            org.babblelang.analysis.model.Capability cap =
                    !caps.isEmpty()
                            ? caps.get(0)
                            : org.babblelang.analysis.model.Capability.CONST_SHARED;
            String prefix =
                    cap == org.babblelang.analysis.model.Capability.CONST_SHARED
                            ? ""
                            : cap.surfacePrefixStored();
            return " of " + prefix + display(arguments.get(0));
        }
        StringBuilder sb = new StringBuilder(" of (");
        for (int i = 0; i < arguments.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            org.babblelang.analysis.model.Capability cap =
                    i < caps.size()
                            ? caps.get(i)
                            : org.babblelang.analysis.model.Capability.CONST_SHARED;
            String prefix =
                    cap == org.babblelang.analysis.model.Capability.CONST_SHARED
                            ? ""
                            : cap.surfacePrefixStored();
            sb.append(prefix).append(display(arguments.get(i)));
        }
        sb.append(')');
        return sb.toString();
    }

    /** A type that reads as one word, or one word and a {@code ?}: it needs no parentheses. */
    private static boolean simple(Type type) {
        return switch (type) {
            case Type.Simple s -> true;
            case Type.TypeVar v -> true;
            case Type.Instance i -> i.typeArguments().isEmpty();
            case Type.CoreCollection c -> c.typeArguments().isEmpty();
            case Type.JavaInstance j -> j.typeArguments().isEmpty();
            case Type.Union u ->
                    u.members().size() == 2
                            && u.members().get(1) == Type.NULL
                            && simple(u.members().get(0));
            default -> false;
        };
    }

    private static String javaName(Type.JavaInstance instance) {
        String display = instance.toString();
        int arguments = display.indexOf('(');
        return arguments < 0 ? display : display.substring(0, arguments);
    }
}
