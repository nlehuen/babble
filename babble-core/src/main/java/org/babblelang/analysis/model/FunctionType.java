package org.babblelang.analysis.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.babblelang.effects.Effect;

/**
 * A function type ({@code BIP098-D2}). {@code forwardedEffectParams} are the indices of its own
 * callback parameters named in {@code calling} ({@code BIP017-D1}); {@code capturedCallings} the
 * names of callback parameters of an enclosing function it captures and forwards the effects of
 * ({@code fn calling (f, g) (a: A): C} returned by {@code compose}), which a call of that enclosing
 * function replaces by the effects of its arguments ({@code BIP017-D5}).
 */
public record FunctionType(
        List<TypeVar> typeParameters,
        List<CallableParam> parameters,
        Type result,
        Capability returnCapability,
        EffectSet effects,
        Set<Integer> forwardedEffectParams,
        Set<String> capturedCallings,
        List<TensorShape.DimConstraint> dimConstraints)
        implements Type {
    public FunctionType {
        effects = effects != null ? effects : EffectSet.EMPTY;
        returnCapability = returnCapability != null ? returnCapability : Capability.CONST_BORROWED;
        forwardedEffectParams =
                forwardedEffectParams == null || forwardedEffectParams.isEmpty()
                        ? Set.of()
                        : Set.copyOf(forwardedEffectParams);
        capturedCallings =
                capturedCallings == null || capturedCallings.isEmpty()
                        ? Set.of()
                        : Collections.unmodifiableSet(new TreeSet<>(capturedCallings));
        dimConstraints =
                dimConstraints == null || dimConstraints.isEmpty()
                        ? List.of()
                        : List.copyOf(dimConstraints);
    }

    public FunctionType(
            List<TypeVar> typeParameters,
            List<CallableParam> parameters,
            Type result,
            Capability returnCapability,
            EffectSet effects,
            Set<Integer> forwardedEffectParams,
            Set<String> capturedCallings) {
        this(
                typeParameters,
                parameters,
                result,
                returnCapability,
                effects,
                forwardedEffectParams,
                capturedCallings,
                List.of());
    }

    public FunctionType(
            List<TypeVar> typeParameters,
            List<CallableParam> parameters,
            Type result,
            EffectSet effects,
            Set<Integer> forwardedEffectParams,
            Set<String> capturedCallings) {
        this(
                typeParameters,
                parameters,
                result,
                effects != null && effects.explicitUniqueResult()
                        ? Capability.CONST_UNIQUE
                        : Capability.CONST_BORROWED,
                effects,
                forwardedEffectParams,
                capturedCallings);
    }

    public FunctionType(
            List<TypeVar> typeParameters,
            List<CallableParam> parameters,
            Type result,
            EffectSet effects,
            Set<Integer> forwardedEffectParams) {
        this(typeParameters, parameters, result, effects, forwardedEffectParams, Set.of());
    }

    public FunctionType(List<CallableParam> parameters, Type result) {
        this(List.of(), parameters, result, EffectSet.EMPTY, Set.of());
    }

    public FunctionType(List<CallableParam> parameters, Type result, EffectSet effects) {
        this(List.of(), parameters, result, effects, Set.of());
    }

    public FunctionType(List<TypeVar> typeParameters, List<CallableParam> parameters, Type result) {
        this(typeParameters, parameters, result, EffectSet.EMPTY, Set.of());
    }

    public FunctionType(
            List<TypeVar> typeParameters,
            List<CallableParam> parameters,
            Type result,
            EffectSet effects) {
        this(typeParameters, parameters, result, effects, Set.of());
    }

    public Capability receiverCapability() {
        return effects.receiverCapability();
    }

    /** Index of the single rest parameter ({@code xs: T...}), or {@code -1} if none. */
    public int restIndex() {
        for (int i = 0; i < parameters.size(); i++) {
            if (parameters.get(i).rest()) {
                return i;
            }
        }
        return -1;
    }

    /** Index of the trailing pack rest parameter ({@code args: Args...}), or {@code -1}. */
    public int packRestIndex() {
        for (int i = 0; i < parameters.size(); i++) {
            if (parameters.get(i).packRest()) {
                return i;
            }
        }
        return -1;
    }

    /** This type with a different return type (and the same everything else). */
    public FunctionType withResult(Type newResult) {
        return new FunctionType(
                typeParameters,
                parameters,
                newResult,
                returnCapability,
                effects,
                forwardedEffectParams,
                capturedCallings,
                dimConstraints);
    }

    /** This type with a different return type and return capability. */
    public FunctionType withResult(Type newResult, Capability newReturnCapability) {
        return new FunctionType(
                typeParameters,
                parameters,
                newResult,
                newReturnCapability,
                effects,
                forwardedEffectParams,
                capturedCallings,
                dimConstraints);
    }

    public FunctionType withReturnCapability(Capability newReturnCapability) {
        return newReturnCapability == returnCapability
                ? this
                : new FunctionType(
                        typeParameters,
                        parameters,
                        result,
                        newReturnCapability,
                        effects,
                        forwardedEffectParams,
                        capturedCallings,
                        dimConstraints);
    }

    public FunctionType withDimConstraints(List<TensorShape.DimConstraint> newConstraints) {
        return new FunctionType(
                typeParameters,
                parameters,
                result,
                returnCapability,
                effects,
                forwardedEffectParams,
                capturedCallings,
                newConstraints);
    }

    /** The names of the enclosing function's parameters that {@code type} (a result) forwards. */
    public static Set<String> capturedCallingsOf(Type type) {
        Set<String> names = new TreeSet<>();
        for (Type member : Type.membersOf(type)) {
            if (member instanceof FunctionType fn) {
                names.addAll(fn.capturedCallings());
                names.addAll(capturedCallingsOf(fn.result()));
            }
        }
        return names;
    }

    public FunctionType withEffects(EffectSet newEffects) {
        return new FunctionType(
                typeParameters,
                parameters,
                result,
                returnCapability,
                newEffects,
                forwardedEffectParams,
                capturedCallings);
    }

    public FunctionType withEffects(EffectSet newEffects, List<CallableParam> newParameters) {
        return new FunctionType(
                typeParameters,
                newParameters,
                result,
                returnCapability,
                newEffects,
                forwardedEffectParams,
                capturedCallings);
    }

    /** The names a {@code calling} clause lists: own callback parameters, then captured ones. */
    public List<String> callingNames() {
        List<String> names =
                new ArrayList<>(
                        forwardedEffectParams.stream()
                                .sorted()
                                .filter(i -> i >= 0 && i < parameters.size())
                                .map(i -> parameters.get(i).name())
                                .toList());
        names.addAll(capturedCallings);
        return names;
    }

    private String formatCallingClause() {
        List<String> names = callingNames();
        if (names.isEmpty()) {
            return "";
        }
        return names.size() == 1
                ? "calling " + names.get(0) + " "
                : "calling (" + String.join(", ", names) + ") ";
    }

    private static String formatTypeParams(List<TypeVar> typeParameters) {
        if (typeParameters.isEmpty()) {
            return "";
        }
        if (typeParameters.size() == 1
                && typeParameters.get(0).bound() == null
                && !typeParameters.get(0).isVariadic()
                && typeParameters.get(0).kind() == TypeVar.Kind.TYPE) {
            return "of " + typeParameters.get(0).name() + " ";
        }
        StringBuilder sb = new StringBuilder("of (");
        for (int i = 0; i < typeParameters.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            TypeVar tv = typeParameters.get(i);
            sb.append(tv.name());
            if (tv.isVariadic()) {
                sb.append("...");
            }
            if (tv.isDim()) {
                sb.append(": dim");
            } else if (tv.isShape()) {
                sb.append(": shape");
            } else if (tv.bound() != null) {
                sb.append(": ").append(tv.bound());
            }
        }
        sb.append(") ");
        return sb.toString();
    }

    /** Formats this function type highlighting guarantees relevant to {@code expected}. */
    public String describeAgainst(FunctionType expected) {
        EnumSet<Effect> shown = EffectSet.copySet(effects.declared());
        for (Effect req : expected.effects().effects()) {
            if (effects.has(req)) {
                shown.add(req);
            }
        }
        boolean showIO =
                effects.isIO() || (expected.effects().isHermetic() && !effects.isHermetic());
        boolean showVolatile =
                !showIO
                        && (effects.explicitVolatile()
                                || (expected.effects().isDeterministic()
                                        && effects.isHermetic()
                                        && !effects.isDeterministic()));
        boolean showSharedThis =
                effects.explicitSharedThis()
                        || (expected.effects().borrowThis() && !effects.borrowThis());

        String prefix =
                EffectSet.formatSurface(
                                shown, showIO, showVolatile, effects.mutThis(), showSharedThis)
                        + formatCallingClause();
        boolean showFn = !expected.typeParameters().isEmpty() || !typeParameters.isEmpty();
        String tp = formatTypeParams(typeParameters);
        StringBuilder params = new StringBuilder("(");
        boolean emittedKwSep = false;
        boolean sawRest = false;
        for (int i = 0; i < parameters.size(); i++) {
            if (i > 0) {
                params.append(", ");
            }
            CallableParam p = parameters.get(i);
            if (p.keywordOnly() && !emittedKwSep && !sawRest) {
                params.append("..., ");
                emittedKwSep = true;
            }
            if (p.rest() || p.packRest()) {
                sawRest = true;
            }
            boolean showShared =
                    i < expected.parameters().size() && expected.parameters().get(i).borrow();
            params.append(p.format(showShared));
        }
        params.append(")");
        String retPrefix =
                suppressReturnCapPrefix(result) ? "" : returnCapability.surfacePrefixNonStored();
        return (showFn ? "fn " : "")
                + tp
                + prefix
                + params
                + (result == Type.ERROR ? "" : ": " + retPrefix + result);
    }

    @Override
    public String toString() {
        String tp = formatTypeParams(typeParameters);
        StringBuilder params = new StringBuilder("(");
        boolean emittedKwSep = false;
        boolean sawRest = false;
        for (int i = 0; i < parameters.size(); i++) {
            if (i > 0) {
                params.append(", ");
            }
            CallableParam p = parameters.get(i);
            if (p.keywordOnly() && !emittedKwSep && !sawRest) {
                params.append("..., ");
                emittedKwSep = true;
            }
            if (p.rest() || p.packRest()) {
                sawRest = true;
            }
            params.append(p);
        }
        params.append(")");
        return (typeParameters.isEmpty() ? "" : "fn ")
                + tp
                + effects.formatDeclaredPrefix()
                + formatCallingClause()
                + params
                + (result == Type.ERROR
                        ? ""
                        : ": "
                                + (suppressReturnCapPrefix(result)
                                        ? ""
                                        : returnCapability.surfacePrefixNonStored())
                                + result);
    }

    private static boolean suppressReturnCapPrefix(Type t) {
        Type base = Type.withoutNull(t);
        return Type.isCoreScalar(base)
                || base == Type.STRING
                || base == Type.NULL
                || base == Type.NOTHING;
    }
}
