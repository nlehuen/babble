package org.babblelang.analysis.types;

import java.util.ArrayList;
import java.util.List;
import org.babblelang.analysis.model.Type;

/**
 * The evidence of an assignability derivation ({@code BIP010} §4.1): what a value of the source
 * type goes through at run time to become a value of the target type. {@link TypeAlgebra#coercion}
 * builds it together with its verdict, so the conversion the backends perform is the one the
 * derivation chose, never a second guess.
 *
 * <p>Only the top of a value is coerced: a function, array, or generic argument relates by {@link
 * #IDENTITY} (a callee widens its own parameters, a container's elements keep their
 * representation).
 */
public sealed interface Coercion {
    /** No conversion: the value already has a representation of the target type. */
    Identity IDENTITY = new Identity();

    /** See {@link #IDENTITY}. */
    record Identity() implements Coercion {}

    /** Numeric widening along {@code byte < short < int < long < float < double}. */
    record Widen(Type.Simple from, Type.Simple to) implements Coercion {}

    /** A Babble callable adapted to the Java functional interface (or intersection) {@code sam}. */
    record ToSam(Type sam) implements Coercion {}

    /**
     * Zero-copy coercion from a dense {@code array} or positive-strided {@code slice} of a valid
     * tensor {@code DType} into an immutable {@code tensor} ({@code BIP108-D2}).
     */
    record ToTensor(Type.Tensor target) implements Coercion {}

    /**
     * A union source: the coercion of each member, selected at run time by the value's own class
     * (built by {@link #perMember}, so at least one is not {@link #IDENTITY}).
     */
    record PerMember(List<Type> members, List<Coercion> coercions) implements Coercion {}

    /** The coercion of a union whose members coerce by {@code coercions}. */
    static Coercion perMember(List<Type> members, List<Coercion> coercions) {
        for (Coercion c : coercions) {
            if (!(c instanceof Identity)) {
                return new PerMember(List.copyOf(members), List.copyOf(coercions));
            }
        }
        return IDENTITY;
    }

    /**
     * The type of a value of type {@code from} once {@code coercion} converts it: what an
     * assignment stores, and so what it evaluates to. A widened numeric member becomes its target,
     * so {@code (d = 3)} with {@code d: double} is a {@code double}, never the {@code int} it was
     * written as.
     */
    static Type resultType(Type from, Coercion coercion) {
        return switch (coercion) {
            case Widen w -> w.to();
            case PerMember p -> {
                List<Type> members = new ArrayList<>(p.members().size());
                for (int i = 0; i < p.members().size(); i++) {
                    members.add(resultType(p.members().get(i), p.coercions().get(i)));
                }
                yield Type.union(members);
            }
            case Identity i -> from;
            case ToSam s -> from;
            case ToTensor tt -> tt.target();
        };
    }

    /**
     * The numeric rank (1 = short ... 5 = double) every numeric value of the source is converted
     * to, or -1 when none is: the widest target of a {@link Widen}, raised to the widest numeric
     * member that is kept as is, so no value is ever narrowed. The result is always the rank of a
     * numeric type the target accepts unchanged.
     */
    static int wideningRank(Coercion coercion) {
        return switch (coercion) {
            case Widen w -> Type.numericRank(w.to());
            case PerMember p -> {
                int widened = -1;
                int kept = -1;
                for (int i = 0; i < p.coercions().size(); i++) {
                    Coercion c = p.coercions().get(i);
                    if (c instanceof Identity) {
                        kept = Math.max(kept, Type.numericRank(p.members().get(i)));
                    } else {
                        widened = Math.max(widened, wideningRank(c));
                    }
                }
                yield widened < 0 ? -1 : Math.max(widened, kept);
            }
            case Identity i -> -1;
            case ToSam s -> -1;
            case ToTensor ignored -> -1;
        };
    }
}
