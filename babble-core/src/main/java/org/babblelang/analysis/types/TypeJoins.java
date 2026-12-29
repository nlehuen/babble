package org.babblelang.analysis.types;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.TupleElem;
import org.babblelang.analysis.model.TupleType;
import org.babblelang.analysis.model.Type;
import org.babblelang.effects.Effect;

/**
 * Least-upper-bound join, reassignment join, numeric widening join, and function signature/effect
 * merge operations ({@code BIP010} §4.1, {@code BIP053}, {@code BIP098-D4}).
 */
final class TypeJoins {
    private TypeJoins() {}

    static Type join(TypeAlgebra algebra, Type a, Type b) {
        if (a == Type.ERROR || b == Type.ERROR) {
            return null;
        }
        if (a.equals(b) || b == Type.NOTHING) {
            return a;
        }
        if (a == Type.NOTHING) {
            return b;
        }
        if (a instanceof FunctionType fa
                && b instanceof FunctionType fb
                && fa.typeParameters().equals(fb.typeParameters())
                && fa.result().equals(fb.result())
                && sameParameters(fa, fb)) {
            return mergeFunctions(fa, fb);
        }
        if (a instanceof InstanceType ia && b instanceof InstanceType ib) {
            InstanceType joinedInst = TensorTypeAlgebra.joinInstanceRefinements(algebra, ia, ib);
            if (joinedInst != null) {
                return joinedInst;
            }
        }
        if (a instanceof Type.Array aa
                && b instanceof Type.Array ab
                && aa.element().equals(ab.element())
                && aa.elementCapability() == ab.elementCapability()) {
            return new Type.Array(
                    aa.element(),
                    TensorTypeAlgebra.joinSeqShapes(
                            aa.shape(), ab.shape(), algebra.activeDimConstraints()),
                    aa.elementCapability());
        }
        if (a instanceof Type.Slice sa
                && b instanceof Type.Slice sb
                && sa.element().equals(sb.element())
                && sa.elementCapability() == sb.elementCapability()) {
            return new Type.Slice(
                    sa.element(),
                    TensorTypeAlgebra.joinSeqShapes(
                            sa.shape(), sb.shape(), algebra.activeDimConstraints()),
                    sa.elementCapability());
        }
        if (a instanceof TupleType ta && b instanceof TupleType tb) {
            TupleType joinedTup = joinConcreteTuples(algebra, ta, tb);
            if (joinedTup != null) {
                return joinedTup;
            }
        }
        Type numJoined = PureOperatorRules.numericWideningJoin(a, b);
        if (numJoined != null) {
            return numJoined;
        }
        Type bsJoin = BoundedScalarAlgebra.joinBoundedScalars(a, b);
        if (bsJoin != null) {
            return bsJoin;
        }
        Type rangeJoin = BoundedScalarAlgebra.joinRanges(a, b);
        return rangeJoin != null ? rangeJoin : Type.union(a, b);
    }

    static Type reassignmentJoin(TypeAlgebra algebra, Type current, Type value) {
        if (current == Type.ERROR || value == Type.ERROR) {
            return null;
        }
        if (value == Type.NOTHING || current.equals(value)) {
            return current;
        }
        if (current == Type.NOTHING) {
            return value;
        }
        if (algebra.assignable(value, current)) {
            return current;
        }
        if (current instanceof FunctionType cf
                && value instanceof FunctionType vf
                && algebra.assignableIgnoringEffects(vf, cf)
                && cf.parameters().size() == vf.parameters().size()) {
            return mergeFunctions(cf, vf);
        }
        if (current == Type.NULL) {
            return Type.nullable(value);
        }
        if (value == Type.NULL) {
            return Type.nullable(current);
        }
        if (Type.withoutNull(current).equals(Type.withoutNull(value))) {
            return Type.union(current, value);
        }
        if (current instanceof Type.Tensor ta && value instanceof Type.Tensor tb) {
            return TensorTypeAlgebra.joinTensors(ta, tb, algebra.activeDimConstraints());
        }
        if (current instanceof Type.Array aa
                && value instanceof Type.Array ab
                && aa.element().equals(ab.element())
                && aa.elementCapability() == ab.elementCapability()) {
            return new Type.Array(
                    aa.element(),
                    TensorTypeAlgebra.joinSeqShapes(
                            aa.shape(), ab.shape(), algebra.activeDimConstraints()),
                    aa.elementCapability());
        }
        if (current instanceof Type.Slice sa
                && value instanceof Type.Slice sb
                && sa.element().equals(sb.element())
                && sa.elementCapability() == sb.elementCapability()) {
            return new Type.Slice(
                    sa.element(),
                    TensorTypeAlgebra.joinSeqShapes(
                            sa.shape(), sb.shape(), algebra.activeDimConstraints()),
                    sa.elementCapability());
        }
        if (current instanceof InstanceType ia && value instanceof InstanceType ib) {
            InstanceType joinedInst = TensorTypeAlgebra.joinInstanceRefinements(algebra, ia, ib);
            if (joinedInst != null) {
                return joinedInst;
            }
        }
        if (current instanceof TupleType ta && value instanceof TupleType tb) {
            TupleType joinedTup = joinConcreteTuples(algebra, ta, tb);
            if (joinedTup != null) {
                return joinedTup;
            }
        }
        return PureOperatorRules.numericWideningJoin(current, value);
    }

    private static TupleType joinConcreteTuples(TypeAlgebra algebra, TupleType ta, TupleType tb) {
        if (!ta.isConcrete() || !tb.isConcrete() || ta.size() != tb.size()) {
            return null;
        }
        List<TupleElem> elems = new ArrayList<>(ta.size());
        for (int i = 0; i < ta.size(); i++) {
            TupleElem ea = ta.elements().get(i);
            TupleElem eb = tb.elements().get(i);
            if (ea.capability() != eb.capability()) {
                return null;
            }
            if (ea.capability().isMut()) {
                if (!ea.type().equals(eb.type())) {
                    return null;
                }
                elems.add(ea);
                continue;
            }
            Type ej = join(algebra, ea.type(), eb.type());
            if (ej == null || !algebra.subtype(ea.type(), ej) || !algebra.subtype(eb.type(), ej)) {
                ej = Type.union(ea.type(), eb.type());
                if (!algebra.subtype(ea.type(), ej) || !algebra.subtype(eb.type(), ej)) {
                    return null;
                }
            }
            elems.add(new TupleElem(ej, ea.capability(), false));
        }
        TupleType out = new TupleType(elems);
        return algebra.assignable(ta, out) && algebra.assignable(tb, out) ? out : null;
    }

    private static boolean sameParameters(FunctionType fa, FunctionType fb) {
        if (fa.parameters().size() != fb.parameters().size()) {
            return false;
        }
        for (int i = 0; i < fa.parameters().size(); i++) {
            CallableParam pa = fa.parameters().get(i);
            CallableParam pb = fb.parameters().get(i);
            if (!pa.name().equals(pb.name())
                    || !pa.type().equals(pb.type())
                    || pa.optional() != pb.optional()
                    || pa.keywordOnly() != pb.keywordOnly()
                    || paramCapabilityMeet(pa.capability(), pb.capability()) == null) {
                return false;
            }
        }
        return true;
    }

    private static Capability paramCapabilityMeet(Capability a, Capability b) {
        if (a == b) {
            return a;
        }
        if (Capability.implicitTransfer(a, b) != null) {
            return a;
        }
        if (Capability.implicitTransfer(b, a) != null) {
            return b;
        }
        Capability best = null;
        for (Capability c : Capability.values()) {
            if (Capability.implicitTransfer(c, a) != null
                    && Capability.implicitTransfer(c, b) != null) {
                if (best == null || Capability.implicitTransfer(best, c) != null) {
                    best = c;
                }
            }
        }
        return best;
    }

    private static FunctionType mergeFunctions(FunctionType first, FunctionType second) {
        List<CallableParam> params = new ArrayList<>(first.parameters().size());
        boolean anyMutParam = false;
        for (int i = 0; i < first.parameters().size(); i++) {
            CallableParam a = first.parameters().get(i);
            CallableParam b = second.parameters().get(i);
            Capability cap = paramCapabilityMeet(a.capability(), b.capability());
            if (cap == null) {
                cap = Capability.MUT_UNIQUE;
            }
            anyMutParam |= cap.isMut();
            params.add(
                    new CallableParam(
                            a.name(),
                            a.type(),
                            a.optional() && b.optional(),
                            a.keywordOnly() || b.keywordOnly(),
                            a.rest() && b.rest(),
                            a.packRest() && b.packRest(),
                            cap));
        }
        Capability retCap = Capability.join(first.returnCapability(), second.returnCapability());
        Set<Integer> commonForwarded = new LinkedHashSet<>(first.forwardedEffectParams());
        commonForwarded.retainAll(second.forwardedEffectParams());
        EffectSet common =
                absorbOneSidedForwarding(first, params, commonForwarded)
                        .intersect(absorbOneSidedForwarding(second, params, commonForwarded));
        if (anyMutParam && common.isPure()) {
            EnumSet<Effect> effs = EffectSet.copySet(common.effects());
            effs.remove(Effect.PURE);
            EnumSet<Effect> decl = EffectSet.copySet(common.declared());
            decl.remove(Effect.PURE);
            common =
                    new EffectSet(
                            effs,
                            decl,
                            common.mutThis(),
                            common.borrowThis(),
                            common.explicitSharedThis(),
                            common.uniqueResult(),
                            common.explicitUniqueResult(),
                            common.terminating(),
                            common.isIO(),
                            common.explicitVolatile(),
                            common.axiomatic());
        }
        Set<String> captured = new TreeSet<>(first.capturedCallings());
        captured.addAll(second.capturedCallings());
        return new FunctionType(
                first.typeParameters(),
                params,
                first.result(),
                retCap,
                common,
                Set.copyOf(commonForwarded),
                captured);
    }

    private static EffectSet absorbOneSidedForwarding(
            FunctionType fn, List<CallableParam> joinParams, Set<Integer> kept) {
        EffectSet effects = fn.effects();
        for (int idx : fn.forwardedEffectParams()) {
            if (!kept.contains(idx)
                    && idx < joinParams.size()
                    && joinParams.get(idx).type() instanceof FunctionType callback) {
                effects = effects.combineForwarded(callback.effects());
            }
        }
        return effects;
    }
}
