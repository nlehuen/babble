package org.babblelang.analysis.types;

import java.util.List;
import java.util.stream.Collectors;
import org.babblelang.analysis.model.BoundedScalarType;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.IntersectionType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.TupleElem;
import org.babblelang.analysis.model.TupleType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeVar;

/**
 * Types as Babble source writes them (BIP012): {@code list of int}, {@code map of (string, int)},
 * {@code fn io (n: int): string}, {@code list? of int}. What {@code :type} shows in the interactive
 * mode (BIP004 §9). Diagnostics keep {@code Type.toString()}, which their wording relies on.
 */
public final class TypeDisplay {
    private TypeDisplay() {}

    public static String display(Type type) {
        return switch (type) {
            case Type.Union union -> union(union);
            case IntersectionType intersection ->
                    intersection.members().stream()
                            .map(m ->
                                    m instanceof FunctionType
                                                    || m instanceof Type.Overloaded
                                                    || m instanceof Type.Union
                                            ? "(" + display(m) + ")"
                                            : display(m))
                            .collect(Collectors.joining(" & "));
            case Type.Array array ->
                    "array" + seqOf(array.element(), array.shape(), array.elementCapability());
            case Type.Slice slice ->
                    "slice" + seqOf(slice.element(), slice.shape(), slice.elementCapability());
            case Type.CoreArray ca ->
                    "array" + seqOf(ca.element(), ca.shape(), ca.elementCapability());
            case Type.FlagSet fs -> "flagset of " + display(fs.enumType());
            case Type.CoreFlagSet cf ->
                    cf.enumType() == null ? "flagset" : "flagset of " + display(cf.enumType());
            case TupleType tuple -> tuple(tuple);
            case Type.ArrayOfFactory af ->
                    af.element() == null
                            ? "array.of"
                            : "(array"
                                    + seqOf(af.element(), af.shape(), af.elementCapability())
                                    + ").of";
            case FunctionType function -> function(function);
            case Type.Overloaded overloaded ->
                    "overload ("
                            + overloaded.alternatives().stream()
                                    .map(TypeDisplay::function)
                                    .collect(Collectors.joining(", "))
                            + ")";
            case InstanceType instance ->
                    instance.descriptor().name
                            + of(instance.typeArguments(), instance.typeArgCapabilities());
            case Type.ClassValue value ->
                    (value.descriptor().isInterface() ? "interface " : "class ")
                            + value.descriptor().name
                            + of(value.typeArguments(), value.typeArgCapabilities());
            case Type.CoreCollection collection ->
                    collection.kind()
                            + of(collection.typeArguments(), collection.typeArgCapabilities());
            case JavaInstanceType instance ->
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
            return switch (base) {
                case Type.Array array ->
                        "array?" + seqOf(array.element(), array.shape(), array.elementCapability());
                case Type.Slice slice ->
                        "slice?" + seqOf(slice.element(), slice.shape(), slice.elementCapability());
                case Type.FlagSet fs -> "flagset? of " + display(fs.enumType());
                case TupleType tuple -> "tuple?" + tuple(tuple).substring("tuple".length());
                case InstanceType instance when !instance.typeArguments().isEmpty() ->
                        instance.descriptor().name
                                + "?"
                                + of(instance.typeArguments(), instance.typeArgCapabilities());
                case Type.CoreCollection collection when !collection.typeArguments().isEmpty() ->
                        collection.kind()
                                + "?"
                                + of(collection.typeArguments(), collection.typeArgCapabilities());
                case JavaInstanceType instance when !instance.typeArguments().isEmpty() ->
                        javaName(instance)
                                + "?"
                                + of(instance.typeArguments(), instance.typeArgCapabilities());
                default -> (simple(base) ? display(base) : "(" + display(base) + ")") + "?";
            };
        }
        return members.stream()
                .map(m ->
                        m instanceof FunctionType || m instanceof Type.Union
                                ? "(" + display(m) + ")"
                                : display(m))
                .collect(Collectors.joining(" | "));
    }

    private static String function(FunctionType function) {
        StringBuilder text = new StringBuilder("fn ");
        List<TypeVar> tparams = function.typeParameters();
        if (!tparams.isEmpty()) {
            text.append("of ");
            if (tparams.size() == 1
                    && tparams.get(0).bound() == null
                    && !tparams.get(0).isVariadic()) {
                text.append(tparams.get(0).name());
            } else {
                text.append('(');
                for (int i = 0; i < tparams.size(); i++) {
                    if (i > 0) {
                        text.append(", ");
                    }
                    TypeVar tv = tparams.get(i);
                    text.append(tv.name());
                    if (tv.isVariadic()) {
                        text.append("...");
                    }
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
        List<CallableParam> params = function.parameters();
        for (int i = 0; i < params.size(); i++) {
            if (i > 0) {
                text.append(", ");
            }
            CallableParam p = params.get(i);
            if (p.keywordOnly() && !emittedKwSep && !sawRest) {
                text.append("..., ");
                emittedKwSep = true;
            }
            if (p.rest() || p.packRest()) {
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

    private static String parameter(CallableParam parameter) {
        String typeStr = "";
        if (parameter.type() != Type.ERROR) {
            String capPrefix = parameter.capability().surfacePrefixNonStored();
            if (parameter.rest() || parameter.packRest()) {
                Type t = parameter.type();
                String rendered = display(t);
                boolean needsParens =
                        (t instanceof Type.Union u
                                        && !(u.members().size() == 2
                                                && u.members().get(1) == Type.NULL))
                                || t instanceof IntersectionType
                                || t instanceof FunctionType;
                typeStr =
                        ": " + capPrefix + (needsParens ? "(" + rendered + ")" : rendered) + "...";
            } else {
                typeStr = ": " + capPrefix + display(parameter.type());
            }
        }
        return parameter.name() + typeStr + (parameter.optional() ? " = ..." : "");
    }

    private static String seqOf(
            Type elem,
            org.babblelang.analysis.model.TensorShape shape,
            org.babblelang.analysis.model.Capability cap) {
        if (shape == null || shape.isDefault1D()) {
            return of(List.of(elem), List.of(cap));
        }
        String prefix =
                cap == org.babblelang.analysis.model.Capability.CONST_SHARED
                        ? ""
                        : cap.surfacePrefixStored();
        return " of (" + prefix + display(elem) + ", " + shape.format() + ")";
    }

    private static String formatExplicitSeq(
            String keyword,
            Type elem,
            org.babblelang.analysis.model.TensorShape shape,
            org.babblelang.analysis.model.Capability cap,
            java.util.function.Predicate<Type> isDeeplyImmutable) {
        if (shape == null || shape.isDefault1D()) {
            return keyword + " of " + formatExplicitSeqElem(elem, cap, isDeeplyImmutable);
        }
        return keyword
                + " of ("
                + formatExplicitTypeArg(elem, cap, isDeeplyImmutable)
                + ", "
                + shape.format()
                + ")";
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

    /**
     * Whether {@code type} carries a non-default ({@code mut} or {@code borrowed}) type-argument
     * capability anywhere inside a container/generic type ({@code BIP099-D4}).
     */
    public static boolean hasNonDefaultTypeArgCapability(Type type) {
        if (type == null) {
            return false;
        }
        return switch (type) {
            case Type.Array arr ->
                    arr.elementCapability() != org.babblelang.analysis.model.Capability.CONST_SHARED
                            || hasNonDefaultTypeArgCapability(arr.element());
            case Type.Slice sl ->
                    sl.elementCapability() != org.babblelang.analysis.model.Capability.CONST_SHARED
                            || hasNonDefaultTypeArgCapability(sl.element());
            case Type.CoreCollection cc ->
                    hasNonDefaultCapList(cc.typeArgCapabilities(), cc.typeArguments());
            case InstanceType inst ->
                    hasNonDefaultCapList(inst.typeArgCapabilities(), inst.typeArguments());
            case JavaInstanceType ji ->
                    hasNonDefaultCapList(ji.typeArgCapabilities(), ji.typeArguments());
            case TupleType tup ->
                    tup.elements().stream()
                            .anyMatch(e ->
                                    e.capability()
                                                    != org.babblelang.analysis.model.Capability
                                                            .CONST_SHARED
                                            || hasNonDefaultTypeArgCapability(e.type()));
            case Type.Union u ->
                    u.members().stream().anyMatch(TypeDisplay::hasNonDefaultTypeArgCapability);
            case IntersectionType inter ->
                    inter.members().stream().anyMatch(TypeDisplay::hasNonDefaultTypeArgCapability);
            default -> false;
        };
    }

    private static boolean hasNonDefaultCapList(
            List<org.babblelang.analysis.model.Capability> caps, List<Type> args) {
        for (org.babblelang.analysis.model.Capability cap : caps) {
            if (cap != null && cap != org.babblelang.analysis.model.Capability.CONST_SHARED) {
                return true;
            }
        }
        for (Type arg : args) {
            if (hasNonDefaultTypeArgCapability(arg)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether {@code type} is a parameterized container/generic/tuple/array/slice (or nullable).
     */
    public static boolean isParameterizedType(Type type) {
        Type base = Type.withoutNull(type);
        return base instanceof Type.Array
                || base instanceof Type.Slice
                || (base instanceof Type.CoreCollection cc && !cc.typeArguments().isEmpty())
                || (base instanceof InstanceType inst && !inst.typeArguments().isEmpty())
                || (base instanceof JavaInstanceType ji && !ji.typeArguments().isEmpty())
                || (base instanceof TupleType tup && !tup.elements().isEmpty());
    }

    /**
     * Formats {@code type} like {@code Type.toString()} while printing {@code shared} explicitly on
     * non-deeply-immutable {@code CONST_SHARED} type arguments ({@code BIP099-D4}), preventing
     * backwards-looking diagnostics such as {@code expected list(borrowed T), got list(T)}.
     */
    public static String formatWithExplicitCapabilities(
            Type type, java.util.function.Predicate<Type> isDeeplyImmutable) {
        if (type == null) {
            return "null";
        }
        return switch (type) {
            case Type.Union u -> {
                List<Type> ms = u.members();
                if (ms.size() == 2 && ms.get(1) == Type.NULL) {
                    Type base = ms.get(0);
                    String inner = formatWithExplicitCapabilities(base, isDeeplyImmutable);
                    boolean wrap =
                            base instanceof FunctionType
                                    || base instanceof Type.Overloaded
                                    || base instanceof IntersectionType;
                    yield (wrap ? "(" + inner + ")" : inner) + "?";
                }
                yield ms.stream()
                        .map(m -> formatWithExplicitCapabilities(m, isDeeplyImmutable))
                        .collect(Collectors.joining(" | "));
            }
            case IntersectionType inter ->
                    inter.members().stream()
                            .map(m -> formatWithExplicitCapabilities(m, isDeeplyImmutable))
                            .collect(Collectors.joining(" & "));
            case Type.Array arr ->
                    formatExplicitSeq(
                            "array",
                            arr.element(),
                            arr.shape(),
                            arr.elementCapability(),
                            isDeeplyImmutable);
            case Type.Slice sl ->
                    formatExplicitSeq(
                            "slice",
                            sl.element(),
                            sl.shape(),
                            sl.elementCapability(),
                            isDeeplyImmutable);
            case Type.CoreCollection cc ->
                    cc.kind()
                            + formatExplicitTypeArgs(
                                    cc.typeArguments(),
                                    cc.typeArgCapabilities(),
                                    isDeeplyImmutable);
            case InstanceType inst ->
                    inst.typeArguments().isEmpty()
                            ? inst.toString()
                            : inst.descriptor().name
                                    + formatExplicitTypeArgs(
                                            inst.typeArguments(),
                                            inst.typeArgCapabilities(),
                                            isDeeplyImmutable);
            case JavaInstanceType ji ->
                    ji.typeArguments().isEmpty()
                            ? ji.toString()
                            : javaName(ji)
                                    + formatExplicitTypeArgs(
                                            ji.typeArguments(),
                                            ji.typeArgCapabilities(),
                                            isDeeplyImmutable);
            case TupleType tup -> {
                if (tup.elements().isEmpty()) {
                    yield "tuple of ()";
                }
                StringBuilder sb = new StringBuilder("tuple of (");
                for (int i = 0; i < tup.elements().size(); i++) {
                    if (i > 0) {
                        sb.append(", ");
                    }
                    TupleElem e = tup.elements().get(i);
                    sb.append(formatExplicitTypeArg(e.type(), e.capability(), isDeeplyImmutable));
                    if (e.spread()) {
                        sb.append("...");
                    }
                }
                sb.append(')');
                yield sb.toString();
            }
            default -> type.toString();
        };
    }

    private static String formatExplicitTypeArgs(
            List<Type> args,
            List<org.babblelang.analysis.model.Capability> caps,
            java.util.function.Predicate<Type> isDeeplyImmutable) {
        if (args.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("(");
        for (int i = 0; i < args.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            org.babblelang.analysis.model.Capability cap =
                    i < caps.size()
                            ? caps.get(i)
                            : org.babblelang.analysis.model.Capability.CONST_SHARED;
            sb.append(formatExplicitTypeArg(args.get(i), cap, isDeeplyImmutable));
        }
        sb.append(')');
        return sb.toString();
    }

    private static String formatExplicitSeqElem(
            Type elem,
            org.babblelang.analysis.model.Capability cap,
            java.util.function.Predicate<Type> isDeeplyImmutable) {
        String rendered = formatWithExplicitCapabilities(elem, isDeeplyImmutable);
        String wrapped = simple(elem) ? rendered : "(" + rendered + ")";
        if (cap == null || cap == org.babblelang.analysis.model.Capability.CONST_SHARED) {
            return isDeeplyImmutable.test(elem) ? wrapped : "shared " + wrapped;
        }
        return cap.surfacePrefixStored() + wrapped;
    }

    private static String formatExplicitTypeArg(
            Type arg,
            org.babblelang.analysis.model.Capability cap,
            java.util.function.Predicate<Type> isDeeplyImmutable) {
        String rendered = formatWithExplicitCapabilities(arg, isDeeplyImmutable);
        if (cap == null || cap == org.babblelang.analysis.model.Capability.CONST_SHARED) {
            return isDeeplyImmutable.test(arg) ? rendered : "shared " + rendered;
        }
        return cap.surfacePrefixStored() + rendered;
    }

    /** A type that reads as one word, or one word and a {@code ?}: it needs no parentheses. */
    private static boolean simple(Type type) {
        return switch (type) {
            case Type.Simple s -> true;
            case BoundedScalarType ignored -> true;
            case TypeVar v -> true;
            case InstanceType i -> i.typeArguments().isEmpty();
            case Type.CoreCollection c -> c.typeArguments().isEmpty();
            case JavaInstanceType j -> j.typeArguments().isEmpty();
            case Type.Union u ->
                    u.members().size() == 2
                            && u.members().get(1) == Type.NULL
                            && simple(u.members().get(0));
            default -> false;
        };
    }

    private static String tuple(TupleType tuple) {
        StringBuilder sb = new StringBuilder("tuple of (");
        List<TupleElem> elems = tuple.elements();
        for (int i = 0; i < elems.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            TupleElem e = elems.get(i);
            org.babblelang.analysis.model.Capability cap = e.capability();
            String prefix =
                    cap == org.babblelang.analysis.model.Capability.CONST_SHARED
                            ? ""
                            : cap.surfacePrefixStored();
            String rendered = display(e.type());
            if (e.spread()) {
                boolean needsParens =
                        e.type() instanceof Type.Union
                                || e.type() instanceof IntersectionType
                                || e.type() instanceof FunctionType;
                sb.append(prefix)
                        .append(needsParens ? "(" + rendered + ")" : rendered)
                        .append("...");
            } else {
                sb.append(prefix).append(rendered);
            }
        }
        sb.append(')');
        return sb.toString();
    }

    private static String javaName(JavaInstanceType instance) {
        String display = instance.toString();
        int arguments = display.indexOf('(');
        return arguments < 0 ? display : display.substring(0, arguments);
    }
}
