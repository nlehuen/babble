package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.List;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;

/**
 * Subtyping, cross-width widening, erased-overlap, {@code is}-narrowing, and type-subtraction
 * operations for {@link Type.BoundedScalar} ({@code BIP047-D9}, {@code BIP047-D10}, {@code
 * BIP047-D16}).
 */
final class BoundedScalarAlgebra {

    private BoundedScalarAlgebra() {}

    static boolean allowsNumericWidening(Type sub, Type sup) {
        if (sup instanceof Type.BoundedScalar supBs) {
            IntBounds subB = Type.effectiveIntBounds(sub);
            return subB != null && subB.isSubsetOf(supBs.bounds());
        }
        return true;
    }

    static Boolean overlapsErasedScalar(Type a, Type b) {
        if (!(a instanceof Type.BoundedScalar) && !(b instanceof Type.BoundedScalar)) {
            return null;
        }
        if (Type.unrefined(a) != Type.unrefined(b)) {
            return null;
        }
        IntBounds ba = Type.effectiveIntBounds(a);
        IntBounds bb = Type.effectiveIntBounds(b);
        return ba != null && bb != null && IntBounds.meet(ba, bb) != null;
    }

    static boolean isDiscreteScalarAtom(Type member) {
        return member instanceof Type.BoundedScalar
                || (member instanceof Type.Simple
                        && IntBounds.isDiscreteIntegral(PrimitiveKind.of(member)));
    }

    static Type narrowTarget(TypeAlgebra algebra, Type current, Type target) {
        List<Type> narrowed = new ArrayList<>();
        List<Type> targetAlts = TypeAlgebra.alternatives(target);
        for (Type member : TypeAlgebra.alternatives(current)) {
            if (member == Type.NULL) {
                if (Type.containsNull(target)) {
                    narrowed.add(Type.NULL);
                }
                continue;
            }
            if (algebra.runtimeSubtype(member, target)) {
                narrowed.add(member);
            } else if (isDiscreteScalarAtom(member)) {
                Type mBase = Type.unrefined(member);
                IntBounds mBounds = Type.effectiveIntBounds(member);
                for (Type tAlt : targetAlts) {
                    if (tAlt == Type.ANY) {
                        narrowed.add(member);
                    } else if (Type.unrefined(tAlt) == mBase) {
                        IntBounds inter = IntBounds.meet(mBounds, Type.effectiveIntBounds(tAlt));
                        if (inter != null) {
                            narrowed.add(Type.bounded((Type.Simple) mBase, inter));
                        }
                    } else if (algebra.overlapsErased(member, tAlt)) {
                        narrowed.add(member);
                    }
                }
            } else if (algebra.overlapsErased(member, target)) {
                // An interface tested against an interface keeps what it was: Shape is Named gives
                // Shape & Named (BIP022-D5).
                Type learned = Narrowing.rigidRawArguments(target);
                narrowed.add(
                        TypeAlgebra.isInterfaceLike(member) && TypeAlgebra.isInterfaceLike(target)
                                ? Type.intersection(member, learned)
                                : learned);
            }
        }
        return narrowed.isEmpty() ? Narrowing.rigidRawArguments(target) : Type.union(narrowed);
    }

    static Type subtractType(TypeAlgebra algebra, Type current, Type target) {
        List<Type> remaining = new ArrayList<>();
        List<Type> targetAlts = TypeAlgebra.alternatives(target);
        for (Type member : TypeAlgebra.alternatives(current)) {
            if (algebra.runtimeSubtype(member, target)) {
                continue;
            }
            if (member instanceof Type.Instance inst
                    && inst.descriptor().isSealed
                    && !inst.descriptor().permittedSubtypes.isEmpty()) {
                List<Type> leaves = SealedSubtypes.flattenSealedLeaves(inst, algebra);
                for (Type leaf : leaves) {
                    if (!algebra.runtimeSubtype(leaf, target)) {
                        remaining.add(leaf);
                    }
                }
                continue;
            }
            if (isDiscreteScalarAtom(member)) {
                Type mBase = Type.unrefined(member);
                IntBounds cur = Type.effectiveIntBounds(member);
                for (Type tAlt : targetAlts) {
                    if (cur == null) {
                        break;
                    }
                    if (Type.unrefined(tAlt) == mBase) {
                        IntBounds tb = Type.effectiveIntBounds(tAlt);
                        if (tb != null) {
                            for (int i = 0; i < tb.intervalCount() && cur != null; i++) {
                                cur = cur.excludingRange(tb.intervalMin(i), tb.intervalMax(i));
                            }
                        }
                    }
                }
                if (cur != null) {
                    remaining.add(Type.bounded((Type.Simple) mBase, cur));
                }
                continue;
            }
            remaining.add(member);
        }
        return remaining.isEmpty() ? Type.NOTHING : Type.union(remaining);
    }

    /**
     * Joins two bounded scalars sharing the same discrete base ({@code int(0..10)} and {@code
     * int(20..30)} give {@code int(0..10, 20..30)}, {@code BIP099-D6}); null when not applicable.
     */
    static Type joinBoundedScalars(Type a, Type b) {
        if (a instanceof Type.BoundedScalar ba
                && b instanceof Type.BoundedScalar bb
                && ba.base() == bb.base()) {
            return Type.bounded(ba.base(), IntBounds.join(ba.bounds(), bb.bounds()));
        }
        return null;
    }

    /**
     * Joins two immutable covariant ranges whose elements differ only in scalar bounds ({@code
     * range of int(1..5)} and {@code range of int(2..6)} give {@code range of int(1..6)}), so
     * branch joins keep a single statically dispatched range type (BIP047-D4); null when not
     * applicable.
     */
    static Type joinRanges(Type a, Type b) {
        if (!(a instanceof Type.JavaInstance ja)
                || !(b instanceof Type.JavaInstance jb)
                || ja.type() != jb.type()
                || !org.babblelang.runtime.jvm.Range.class.isAssignableFrom(ja.type())
                || ja.typeArguments().size() != 1
                || jb.typeArguments().size() != 1) {
            return null;
        }
        Type ea = ja.typeArguments().get(0);
        Type eb = jb.typeArguments().get(0);
        Type base = Type.unrefined(ea);
        if (base != Type.unrefined(eb) || !(base instanceof Type.Simple simpleBase)) {
            return null;
        }
        IntBounds ba = Type.effectiveIntBounds(ea);
        IntBounds bb = Type.effectiveIntBounds(eb);
        if (ba == null || bb == null) {
            return null;
        }
        Type elem = Type.bounded(simpleBase, IntBounds.join(ba, bb));
        return new Type.JavaInstance(ja.type(), List.of(elem));
    }
}
