package org.babblelang.analysis.types;

import java.util.ArrayList;
import java.util.List;
import org.babblelang.analysis.model.BoundedScalarType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;

/**
 * Subtyping, cross-width widening, erased-overlap, {@code is}-narrowing, and type-subtraction
 * operations for {@link BoundedScalarType} ({@code BIP047-D9}, {@code BIP047-D10}, {@code
 * BIP047-D16}).
 */
public final class BoundedScalarAlgebra {

    private BoundedScalarAlgebra() {}

    public static boolean allowsNumericWidening(Type sub, Type sup) {
        if (sup instanceof BoundedScalarType supBs) {
            IntBounds subB = Type.effectiveIntBounds(sub);
            return subB != null && subB.isSubsetOf(supBs.bounds());
        }
        return true;
    }

    public static Boolean overlapsErasedScalar(Type a, Type b) {
        if (!(a instanceof BoundedScalarType) && !(b instanceof BoundedScalarType)) {
            return null;
        }
        if (Type.unrefined(a) != Type.unrefined(b)) {
            return null;
        }
        IntBounds ba = Type.effectiveIntBounds(a);
        IntBounds bb = Type.effectiveIntBounds(b);
        return ba != null && bb != null && IntBounds.meet(ba, bb) != null;
    }

    public static boolean isDiscreteScalarAtom(Type member) {
        return member instanceof BoundedScalarType
                || (member instanceof Type.Simple
                        && IntBounds.isDiscreteIntegral(PrimitiveKind.of(member)));
    }

    public static Type narrowTarget(TypeAlgebra algebra, Type current, Type target) {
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
                // Shape & Named (BIP022-D5). Arrays/slices keep known axis extents and element
                // capabilities when narrowing dynamic dimensions.
                Type learned = PureOperatorRules.rigidRawArguments(target);
                if (member instanceof Type.Array ma
                        && learned instanceof Type.Array ta
                        && ma.element().equals(ta.element())) {
                    learned =
                            new Type.Array(
                                    ma.element(),
                                    intersectSeqShapes(ma.shape(), ta.shape()),
                                    ma.elementCapability());
                } else if (member instanceof Type.Slice ms
                        && learned instanceof Type.Slice ts
                        && ms.element().equals(ts.element())) {
                    learned =
                            new Type.Slice(
                                    ms.element(),
                                    intersectSeqShapes(ms.shape(), ts.shape()),
                                    ms.elementCapability());
                }
                narrowed.add(
                        TypeAlgebra.isInterfaceLike(member) && TypeAlgebra.isInterfaceLike(target)
                                ? Type.intersection(member, learned)
                                : learned);
            }
        }
        return narrowed.isEmpty()
                ? PureOperatorRules.rigidRawArguments(target)
                : Type.union(narrowed);
    }

    private static org.babblelang.analysis.model.TensorShape intersectSeqShapes(
            org.babblelang.analysis.model.TensorShape cur,
            org.babblelang.analysis.model.TensorShape tgt) {
        if (!cur.isFixedRank() || !tgt.isFixedRank() || cur.fixedRank() != tgt.fixedRank()) {
            return tgt.isFixedRank() ? tgt : cur;
        }
        List<org.babblelang.analysis.model.TensorShape.ShapeItem> out =
                new ArrayList<>(tgt.fixedRank());
        for (int i = 0; i < tgt.fixedRank(); i++) {
            var ca = (org.babblelang.analysis.model.TensorShape.ShapeItem.Axis) cur.items().get(i);
            var ta = (org.babblelang.analysis.model.TensorShape.ShapeItem.Axis) tgt.items().get(i);
            String label = ta.label() != null ? ta.label() : ca.label();
            var dim =
                    ta.dim() instanceof org.babblelang.analysis.model.TensorShape.DimExpr.Dyn
                            ? ca.dim()
                            : ta.dim();
            out.add(new org.babblelang.analysis.model.TensorShape.ShapeItem.Axis(label, dim));
        }
        return new org.babblelang.analysis.model.TensorShape(out);
    }

    public static Type subtractType(TypeAlgebra algebra, Type current, Type target) {
        List<Type> remaining = new ArrayList<>();
        List<Type> targetAlts = TypeAlgebra.alternatives(target);
        for (Type member : TypeAlgebra.alternatives(current)) {
            if (algebra.runtimeSubtype(member, target)) {
                continue;
            }
            if (member instanceof InstanceType inst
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
    public static Type joinBoundedScalars(Type a, Type b) {
        if (a instanceof BoundedScalarType ba
                && b instanceof BoundedScalarType bb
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
    public static Type joinRanges(Type a, Type b) {
        if (!(a instanceof JavaInstanceType ja)
                || !(b instanceof JavaInstanceType jb)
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
        return new JavaInstanceType(ja.type(), List.of(elem));
    }
}
