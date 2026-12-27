package org.babblelang.analysis.model;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.stream.Collectors;

/**
 * An intersection of interface types ({@code BIP022}, {@code BIP098-D2}): the values that are all
 * of its members. Built by {@link #of(Collection)}, so it has at least two distinct members, none
 * of them an intersection, {@code any} or a type another member implies; a member may be a union of
 * interfaces, which relations distribute ({@code BIP022-D2}).
 */
public record IntersectionType(List<Type> members) implements Type {
    /**
     * The normal form of an intersection ({@code BIP022-D2}): nested intersections flattened,
     * {@code any} and duplicates dropped, and a member another member implies dropped ({@code Shape
     * & Base} is {@code Shape} when {@code Shape extends Base}); one member left is that member.
     * {@code any} stays beside a lone marker, which admits {@code null} ({@code any & Send}).
     */
    public static Type of(Collection<? extends Type> types) {
        List<Type> flat = new ArrayList<>();
        for (Type t : types) {
            if (t == Type.ERROR || t == Type.NOTHING) {
                return t;
            }
            flat.addAll(t instanceof IntersectionType i ? i.members() : List.of(t));
        }
        if ((flat.removeIf(t -> t == Type.ANY) || flat.isEmpty())
                && flat.stream().allMatch(Type::isParallelMarker)) {
            flat.add(0, Type.ANY);
        }
        List<Type> kept = new ArrayList<>(flat.size());
        for (int i = 0; i < flat.size(); i++) {
            Type candidate = flat.get(i);
            boolean redundant = false;
            for (int j = 0; j < flat.size() && !redundant; j++) {
                if (i == j) {
                    continue;
                }
                Type other = flat.get(j);
                redundant = other.equals(candidate) ? j < i : impliesNominally(other, candidate);
            }
            if (!redundant) {
                kept.add(candidate);
            }
        }
        return kept.size() == 1 ? kept.get(0) : new IntersectionType(List.copyOf(kept));
    }

    /**
     * Whether every value of {@code sub} is a {@code sup}, by declared interfaces alone (no type
     * arguments on {@code sup}).
     */
    private static boolean impliesNominally(Type sub, Type sup) {
        if (sub == Type.SYNC && sup == Type.SEND) {
            return true;
        }
        if (sub instanceof InstanceType s
                && sup instanceof InstanceType t
                && t.typeArguments().isEmpty()) {
            return s.descriptor() != t.descriptor() && s.descriptor().isSubtypeOf(t.descriptor());
        }
        if (sub instanceof JavaInstanceType s
                && sup instanceof JavaInstanceType t
                && t.typeArguments().isEmpty()) {
            return s.type() != t.type() && t.type().isAssignableFrom(s.type());
        }
        return false;
    }

    @Override
    public String toString() {
        return members.stream()
                .map(m ->
                        m instanceof Type.Union || m instanceof FunctionType
                                ? "(" + m + ")"
                                : m.toString())
                .collect(Collectors.joining(" & "));
    }
}
