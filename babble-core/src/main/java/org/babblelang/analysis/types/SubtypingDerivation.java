package org.babblelang.analysis.types;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.IntPredicate;
import java.util.function.Predicate;
import org.babblelang.analysis.model.BoundedScalarType;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.IntersectionType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.JavaMethodType;
import org.babblelang.analysis.model.TupleType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.types.TypeAlgebra.RelateMode;
import org.babblelang.runtime.jvm.JavaTypes;

/**
 * Coinductive cycle-guarded polarized subtyping and {@link Coercion} evidence derivation engine,
 * solving type variables in a persistent {@link ConstraintStore} ({@code BIP010} §4.1, {@code
 * BIP021}, {@code BIP022}, {@code BIP053}, {@code BIP098-D4}).
 */
final class SubtypingDerivation {
    private record RelationKey(
            Type sub,
            Type sup,
            RelateMode mode,
            boolean borrowCovariant,
            boolean waiveArrayNullness) {}

    private static final Coercion ID = Coercion.IDENTITY;

    private final TypeAlgebra algebra;
    private final TypeAlgebra.Env env;
    private final ConstraintStore store;
    private final Set<RelationKey> active;

    SubtypingDerivation(TypeAlgebra algebra, ConstraintStore store) {
        this(algebra, store, new HashSet<>());
    }

    private SubtypingDerivation(
            TypeAlgebra algebra, ConstraintStore store, Set<RelationKey> active) {
        this.algebra = algebra;
        this.env = algebra.env;
        this.store = store;
        this.active = active;
    }

    ConstraintStore currentStore() {
        return store;
    }

    private SubtypingDerivation with(ConstraintStore other) {
        return other == store ? this : new SubtypingDerivation(algebra, other, active);
    }

    private <T> Coercion firstOf(List<? extends T> candidates, Function<T, Coercion> step) {
        for (T candidate : candidates) {
            ConstraintStore.Bounds saved = store != null ? store.bounds() : null;
            Coercion c = step.apply(candidate);
            if (c != null) {
                return c;
            }
            if (store != null) {
                store.restore(saved);
            }
        }
        return null;
    }

    private <T> boolean anyOf(List<? extends T> candidates, Predicate<T> test) {
        return firstOf(candidates, (T c) -> test.test(c) ? ID : null) != null;
    }

    private static Coercion id(boolean holds) {
        return holds ? ID : null;
    }

    private static Coercion toSam(boolean holds, Type sam) {
        return holds ? new Coercion.ToSam(sam) : null;
    }

    Coercion rel(
            Type sub,
            Type sup,
            RelateMode mode,
            boolean borrowCovariant,
            boolean waiveArrayNullness) {
        if (sub == Type.ERROR || sup == Type.ERROR || sub == Type.NOTHING) {
            return ID;
        }
        if (store != null) {
            if (sub instanceof TypeVar tv && store.isSolving(tv)) {
                if (sup.equals(tv)) {
                    return id(store.addLower(tv, tv));
                }
                if (mode == RelateMode.INVARIANT_ARG && !store.addLower(tv, sup)) {
                    return null;
                }
                return id(store.addUpper(tv, sup));
            }
            if (sup instanceof TypeVar tv && store.isSolving(tv)) {
                if (mode == RelateMode.INVARIANT_ARG && !store.addUpper(tv, sub)) {
                    return null;
                }
                return id(store.addLower(tv, sub));
            }
        }
        if (sub.equals(sup) && (store == null || !store.mentionsSolving(sub))) {
            return ID;
        }
        if (mode == RelateMode.INVARIANT_ARG) {
            return id(
                    rel(sub, sup, RelateMode.SUBTYPE, false, false) != null
                            && rel(sup, sub, RelateMode.SUBTYPE, false, false) != null);
        }
        RelationKey key = new RelationKey(sub, sup, mode, borrowCovariant, waiveArrayNullness);
        if (!active.add(key)) {
            return ID;
        }
        try {
            return step(sub, sup, mode, borrowCovariant, waiveArrayNullness);
        } finally {
            active.remove(key);
        }
    }

    private Coercion step(Type sub, Type sup, RelateMode mode, boolean borrow, boolean waive) {
        if (sub instanceof IntersectionType intersection) {
            Type distributed = distribute(intersection);
            if (distributed != intersection) {
                return rel(distributed, sup, mode, borrow, waive);
            }
        }
        if (sub instanceof Type.Union union) {
            List<Coercion> coercions = new ArrayList<>(union.members().size());
            for (Type member : union.members()) {
                Coercion c = rel(member, sup, mode, borrow, waive);
                if (c == null) {
                    return null;
                }
                coercions.add(c);
            }
            return Coercion.perMember(union.members(), coercions);
        }
        if (sup instanceof IntersectionType intersection) {
            if (TypeProjections.isCallable(sub)) {
                if (mode != RelateMode.RUNTIME_EXACT
                        && JavaTypeBridge.resolveJavaSam(intersection)
                                instanceof JavaTypeBridge.JavaSamResolution.Valid valid) {
                    return toSam(
                            rel(sub, valid.samType(), mode, borrow, waive) != null, intersection);
                }
                if (!Type.containsParallelMarker(intersection)) {
                    return null;
                }
            }
            for (Type member : intersection.members()) {
                if (rel(sub, member, mode, borrow, waive) == null) {
                    return null;
                }
            }
            return ID;
        }
        if (sub instanceof TypeVar tv) {
            if (tv.owner() == null && store != null) {
                return ID;
            }
            if (TuplePackAlgebra.isSinglePackTupleOf(sup, tv)) {
                return ID;
            }
            Type bound = tv.bound();
            if (bound != null && bound != Type.ERROR) {
                Coercion viaBound = firstOf(List.of(bound), b -> rel(b, sup, mode, borrow, waive));
                if (viaBound != null) {
                    return viaBound;
                }
            }
            if (sup.equals(Type.NULLABLE_ANY)) {
                return ID;
            }
            return sup instanceof Type.Union union
                    ? firstOf(union.members(), m -> rel(sub, m, mode, borrow, waive))
                    : null;
        }
        if (sup instanceof TypeVar tv && tv.owner() == null) {
            return ID;
        }
        if (sup instanceof Type.Union union) {
            return Type.isParallelMarker(sub) && sup.equals(Type.NULLABLE_ANY)
                    ? ID
                    : firstOf(union.members(), m -> rel(sub, m, mode, borrow, waive));
        }
        if (sub instanceof IntersectionType intersection) {
            return firstOf(intersection.members(), m -> rel(m, sup, mode, borrow, waive));
        }
        if (Type.isParallelMarker(sup)) {
            return id(sup == Type.SEND ? env.isSend(sub) : env.isSync(sub));
        }
        if (sub == Type.NULL || Type.isParallelMarker(sub)) {
            return id(sup == sub);
        }
        if (sup == Type.ANY) {
            if (mode != RelateMode.RUNTIME_EXACT
                    && sub instanceof JavaInstanceType subJava
                    && JavaInteropPort.current()
                            .violatesAnyCuratedSupertypeEffects(subJava.type())) {
                return null;
            }
            return ID;
        }
        if (sub instanceof BoundedScalarType subBs) {
            if (sup == subBs.base()) {
                return ID;
            }
            if (sup instanceof BoundedScalarType supBs && subBs.base() == supBs.base()) {
                return id(subBs.bounds().isSubsetOf(supBs.bounds()));
            }
        }
        if (mode == RelateMode.ASSIGNABLE
                && Type.isWideningNumeric(sub, sup)
                && Type.unrefined(sub) != Type.unrefined(sup)) {
            return BoundedScalarAlgebra.allowsNumericWidening(sub, sup)
                    ? new Coercion.Widen(
                            (Type.Simple) Type.unrefined(sub), (Type.Simple) Type.unrefined(sup))
                    : null;
        }
        return switch (sup) {
            case JavaInstanceType java -> toJava(sub, java, mode, borrow);
            case Type.Array target ->
                    id(toArray(sub, target, mode, borrow, waive, !isRankOne(target.shape())));
            case Type.Slice target ->
                    id(
                            sub instanceof Type.Slice sl
                                    && TensorTypeAlgebra.relateSeqShape(
                                            algebra, store, sl.shape(), target.shape())
                                    && toArray(
                                            new Type.Array(sl.element(), sl.elementCapability()),
                                            new Type.Array(
                                                    target.element(), target.elementCapability()),
                                            mode,
                                            borrow,
                                            waive,
                                            true));
            case Type.Tensor target -> toTensor(sub, target, mode);
            case Type.DimArg target ->
                    id(TensorTypeAlgebra.relateDimArg(algebra, store, sub, target));
            case Type.ShapeArg target ->
                    id(TensorTypeAlgebra.relateShapeArg(algebra, store, sub, target));
            case TupleType target ->
                    id(TuplePackAlgebra.tupleRelates(algebra, this, sub, target, mode, borrow));
            case InstanceType target -> id(toInstance(sub, target, mode, borrow));
            case FunctionType target -> id(toFunction(sub, target, mode));
            case Type.Overloaded target -> id(toOverloaded(sub, target, mode));
            case TypeVar tv -> id(TuplePackAlgebra.isSinglePackTupleOf(sub, tv));
            default -> null;
        };
    }

    private Coercion toJava(Type sub, JavaInstanceType java, RelateMode mode, boolean borrow) {
        if (mode != RelateMode.RUNTIME_EXACT
                && sub instanceof JavaInstanceType subJava
                && JavaInteropPort.current()
                        .violatesSupertypeEffects(subJava.type(), java.type())) {
            return null;
        }
        Type projected = algebra.projectToJava(sub, java.type());
        if (projected instanceof JavaInstanceType proj) {
            if (proj.typeArguments().size() != java.typeArguments().size()) {
                return id(java.type().isAssignableFrom(proj.type()));
            }
            return id(
                    argumentsRelate(
                            proj.typeArguments(),
                            proj.typeArgCapabilities(),
                            java.typeArguments(),
                            java.typeArgCapabilities(),
                            mode,
                            borrow,
                            i -> env.isJavaParamCovariant(java.type(), i, borrow),
                            i -> false));
        }
        if (projected != null) {
            return ID;
        }
        if (mode == RelateMode.RUNTIME_EXACT || !JavaTypes.isFunctionalInterface(java.type())) {
            return null;
        }
        if (sub instanceof FunctionType fn) {
            return toSam(samFunctionRelates(fn, java), java);
        }
        if (sub instanceof Type.Overloaded ov) {
            return toSam(anyOf(ov.alternatives(), alt -> samFunctionRelates(alt, java)), java);
        }
        if (TypeProjections.isCallable(sub)) {
            FunctionType sam = samFunctionType(java);
            return toSam(sam != null && callableSatisfies(sub, sam), java);
        }
        return null;
    }

    private Coercion toTensor(Type sub, Type.Tensor target, RelateMode mode) {
        if (sub instanceof Type.Tensor) {
            return id(TensorTypeAlgebra.relateTensor(algebra, store, sub, target, mode));
        }
        if (mode == RelateMode.ASSIGNABLE
                && (sub instanceof Type.Array || sub instanceof Type.Slice)) {
            Type seqElem = sub instanceof Type.Array a ? a.element() : ((Type.Slice) sub).element();
            var seqShape = sub instanceof Type.Array a ? a.shape() : ((Type.Slice) sub).shape();
            if (TensorTypeAlgebra.isConcreteTensorDType(seqElem)) {
                Type.Tensor viewAsTensor = new Type.Tensor(Type.unrefined(seqElem), seqShape);
                if (TensorTypeAlgebra.relateTensor(algebra, store, viewAsTensor, target, mode)) {
                    return new Coercion.ToTensor(target);
                }
            }
        }
        return null;
    }

    private static boolean isRankOne(org.babblelang.analysis.model.TensorShape shape) {
        return shape.isFixedRank() && shape.fixedRank() == 1;
    }

    /**
     * @param anyElement whether a type variable may stand for a primitive element. It may in a
     *     slice, and in an array with a header, since those have one representation for all
     *     elements. An array with one axis is an {@code int[]} or an {@code Object[]}.
     */
    private boolean toArray(
            Type sub,
            Type.Array target,
            RelateMode mode,
            boolean borrow,
            boolean waive,
            boolean anyElement) {
        if (!(sub instanceof Type.Array array)) {
            return false;
        }
        if (!TensorTypeAlgebra.relateSeqShape(algebra, store, array.shape(), target.shape())) {
            return false;
        }
        Type se = array.element();
        Type te = target.element();
        boolean solvingTarget = store != null && store.mentionsSolving(te);
        boolean solvingSource = store != null && store.mentionsSolving(se);
        boolean solvingAny = solvingTarget || solvingSource;
        if (Type.isPrimitiveScalar(se) || Type.isPrimitiveScalar(te)) {
            if (anyElement && te instanceof TypeVar tv && store != null && store.isSolving(tv)) {
                Type prev = store.lower(tv);
                return (prev == null || prev.equals(se)) && store.setExact(tv, se);
            }
            return !solvingAny && se.equals(te);
        }
        if (!TypeProjections.arrayClassDependsOnSolvingVar(se, store)
                && !TypeProjections.arrayClassDependsOnSolvingVar(te, store)
                && !JavaTypeBridge.jvmArrayAssignable(algebra, se, te)) {
            return false;
        }
        if (mode != RelateMode.RUNTIME_EXACT
                && !solvingAny
                && target.elementCapability().isMut()
                && OpenCollectionCapRules.checkMutTransfer(se, target.elementCapability(), te)
                        != null) {
            return false;
        }
        boolean immElem =
                (env.isDeeplyImmutable(se) || solvingSource)
                        && (env.isDeeplyImmutable(te) || solvingTarget)
                        && !(solvingSource && solvingTarget);
        if (mode != RelateMode.RUNTIME_EXACT
                && se != Type.ERROR
                && te != Type.ERROR
                && se != Type.NOTHING
                && !immElem
                && !(borrow
                        ? Capability.view(array.elementCapability(), target.elementCapability())
                        : array.elementCapability() == target.elementCapability())) {
            return false;
        }
        RelateMode elemMode =
                mode == RelateMode.RUNTIME_EXACT ? RelateMode.RUNTIME_EXACT : RelateMode.SUBTYPE;
        if (rel(se, te, elemMode, borrow, false) == null) {
            return false;
        }
        if (mode == RelateMode.RUNTIME_EXACT || borrow) {
            return true;
        }
        if (!waive && !solvingSource && Type.containsNull(te) && !Type.containsNull(se)) {
            return false;
        }
        if (solvingAny) {
            return true;
        }
        if (!waive && Type.containsNull(se) != Type.containsNull(te)) {
            return false;
        }
        Type seBase = Type.withoutNull(se);
        Type teBase = Type.withoutNull(te);
        boolean reifiableElem =
                isReifiableArrayElement(seBase)
                        || (teBase instanceof Type.Array
                                && seBase instanceof Type.Array sa
                                && Type.containsNull(sa.element())
                                && isReifiableArrayElement(Type.withoutNull(sa.element())));
        if (isErasedToObjectArray(seBase) || !reifiableElem) {
            Type srcCheck = waive ? Type.withoutNull(se) : se;
            Type tgtCheck = waive ? Type.withoutNull(te) : te;
            return srcCheck.equals(tgtCheck)
                    || with(null).rel(tgtCheck, srcCheck, RelateMode.SUBTYPE, false, false) != null;
        }
        return true;
    }

    private boolean toInstance(Type sub, InstanceType target, RelateMode mode, boolean borrow) {
        if (!(sub instanceof InstanceType instance)
                || !(algebra.projectToBabble(instance, target.descriptor())
                        instanceof InstanceType proj)) {
            return false;
        }
        boolean argsOk =
                proj.typeArguments().size() != target.typeArguments().size()
                        || argumentsRelate(
                                proj.typeArguments(),
                                proj.typeArgCapabilities(),
                                target.typeArguments(),
                                target.typeArgCapabilities(),
                                mode,
                                borrow,
                                i -> env.isBabbleParamCovariant(target.descriptor(), i, borrow),
                                i -> env.exposesMutableParam(target.descriptor(), i));
        return argsOk && TensorTypeAlgebra.refinementsSatisfy(algebra, store, proj, target);
    }

    private boolean toFunction(Type sub, FunctionType target, RelateMode mode) {
        if (mode == RelateMode.RUNTIME_EXACT) {
            return false;
        }
        boolean effects = env.checkingEffects();
        if (sub instanceof FunctionType fn) {
            return functionRelates(fn, target, effects);
        }
        if (sub instanceof Type.Overloaded ov) {
            return anyOf(ov.alternatives(), alt -> functionRelates(alt, target, effects));
        }
        return callableSatisfies(sub, target);
    }

    private boolean toOverloaded(Type sub, Type.Overloaded target, RelateMode mode) {
        if (mode == RelateMode.RUNTIME_EXACT) {
            return false;
        }
        boolean effects = env.checkingEffects();
        List<FunctionType> offered =
                sub instanceof Type.Overloaded ov
                        ? ov.alternatives()
                        : sub instanceof FunctionType fn ? List.of(fn) : null;
        if (offered == null) {
            return false;
        }
        return OverloadSubtyping.satisfiesAll(
                offered, target.alternatives(), effects, this::functionRelates);
    }

    private boolean argumentsRelate(
            List<Type> subArgs,
            List<Capability> subCaps,
            List<Type> supArgs,
            List<Capability> supCaps,
            RelateMode outerMode,
            boolean borrow,
            IntPredicate covariant,
            IntPredicate exposesMutable) {
        for (int i = 0; i < supArgs.size(); i++) {
            boolean cov = outerMode == RelateMode.RUNTIME_EXACT || covariant.test(i);
            Type subArg = subArgs.get(i);
            Type supArg = supArgs.get(i);
            boolean solvingArg =
                    store != null
                            && (store.mentionsSolving(subArg) || store.mentionsSolving(supArg));
            if (outerMode != RelateMode.RUNTIME_EXACT && !solvingArg) {
                Capability supCap = i < supCaps.size() ? supCaps.get(i) : Capability.CONST_SHARED;
                if (supCap.isMut()
                        && OpenCollectionCapRules.checkMutTransfer(subArg, supCap, supArg)
                                != null) {
                    return false;
                }
            }
            if (outerMode != RelateMode.RUNTIME_EXACT
                    && !solvingArg
                    && subArg != Type.ERROR
                    && supArg != Type.ERROR
                    && subArg != Type.NOTHING
                    && !(env.isDeeplyImmutable(subArg) && env.isDeeplyImmutable(supArg))) {
                Capability subCap = i < subCaps.size() ? subCaps.get(i) : Capability.CONST_SHARED;
                Capability supCap = i < supCaps.size() ? supCaps.get(i) : Capability.CONST_SHARED;
                boolean capOk =
                        (cov && borrow) ? Capability.view(subCap, supCap) : subCap == supCap;
                if (!capOk) {
                    return false;
                }
            }
            RelateMode argMode = cov ? RelateMode.SUBTYPE : RelateMode.INVARIANT_ARG;
            boolean nestedBorrow =
                    cov
                            && borrow
                            && outerMode != RelateMode.RUNTIME_EXACT
                            && !exposesMutable.test(i);
            if (rel(subArg, supArg, argMode, nestedBorrow, false) == null) {
                return false;
            }
        }
        return true;
    }

    private boolean callableSatisfies(Type from, FunctionType target) {
        if (!TypeProjections.isCallable(from)) {
            return false;
        }
        List<FunctionType> signatures = env.callableSignatures(from);
        if (signatures != null
                && !anyOf(
                        signatures,
                        sig -> {
                            if (!functionRelates(sig, target, false)) {
                                return false;
                            }
                            if (from instanceof JavaMethodType
                                    && !defersCapabilityTransfer(sig.result(), target.result())
                                    && Capability.implicitTransfer(
                                                    sig.returnCapability(),
                                                    target.returnCapability())
                                            == null) {
                                return false;
                            }
                            return true;
                        })) {
            return false;
        }
        return !env.checkingEffects() || env.callableSatisfies(from, target);
    }

    private FunctionType samFunctionType(JavaInstanceType java) {
        Method samMethod = JavaTypes.functionalMethod(java.type());
        FunctionType sam = samMethod != null ? env.samFunctionType(java) : null;
        if (sam != null && samMethod.getReturnType() == void.class) {
            sam = new FunctionType(sam.parameters(), Type.NULLABLE_ANY, sam.effects());
        }
        return sam;
    }

    private boolean samFunctionRelates(FunctionType from, JavaInstanceType java) {
        FunctionType sam = samFunctionType(java);
        return sam != null && functionRelates(from, sam, env.checkingEffects());
    }

    boolean functionRelates(FunctionType from, FunctionType to, boolean withEffects) {
        boolean fromPoly = !from.typeParameters().isEmpty();
        boolean toPoly = !to.typeParameters().isEmpty();
        if (from.restIndex() < 0
                && from.packRestIndex() < 0
                && to.packRestIndex() < 0
                && from.parameters().size() < to.parameters().size()) {
            return false;
        }
        if (fromPoly) {
            return toPoly
                    ? renamingRelates(from, to, withEffects)
                    : instantiationRelates(from, to, withEffects);
        }
        return !toPoly && monomorphicRelates(from, to, withEffects);
    }

    private boolean renamingRelates(FunctionType from, FunctionType to, boolean effects) {
        List<TypeVar> fVars = from.typeParameters();
        List<TypeVar> tVars = to.typeParameters();
        if (fVars.size() != tVars.size()) {
            return false;
        }
        Map<TypeVar, Type> rename = new HashMap<>(fVars.size());
        for (int i = 0; i < fVars.size(); i++) {
            if (fVars.get(i).isVariadic() != tVars.get(i).isVariadic()) {
                return false;
            }
            rename.put(fVars.get(i), tVars.get(i));
        }
        for (int i = 0; i < fVars.size(); i++) {
            Type fBound = fVars.get(i).bound();
            if (fBound != null
                    && fBound != Type.ERROR
                    && with(null)
                                    .rel(
                                            tVars.get(i).effectiveBound(),
                                            algebra.substitute(fBound, rename),
                                            RelateMode.ASSIGNABLE,
                                            false,
                                            false)
                            == null) {
                return false;
            }
        }
        return functionRelates(
                stripTypeParams(from, rename), stripTypeParams(to, Map.of()), effects);
    }

    private boolean instantiationRelates(FunctionType from, FunctionType to, boolean effects) {
        List<TypeVar> fVars = from.typeParameters();
        FunctionType monoFrom = stripTypeParams(from, Map.of());
        ConstraintStore instStore = algebra.store(Set.copyOf(fVars), false);
        if (!with(instStore).functionRelates(monoFrom, to, false)) {
            return false;
        }
        Map<TypeVar, Type> solved = new HashMap<>(fVars.size());
        for (TypeVar tv : fVars) {
            Type sol = instStore.solution(tv);
            if (sol == null || sol == Type.ERROR) {
                return false;
            }
            solved.put(tv, sol);
        }
        for (TypeVar tv : fVars) {
            if (tv.bound() != null && tv.bound() != Type.ERROR) {
                Type subBound = algebra.substitute(tv.bound(), solved);
                boolean ok =
                        tv.isVariadic()
                                ? TuplePackAlgebra.satisfiesPackBound(
                                        algebra, tv, solved.get(tv), subBound)
                                : with(null)
                                                .rel(
                                                        solved.get(tv),
                                                        subBound,
                                                        RelateMode.ASSIGNABLE,
                                                        false,
                                                        false)
                                        != null;
                if (!ok) {
                    return false;
                }
            }
        }
        if (algebra.findPrimitiveArraySubstitution(monoFrom, solved) != null) {
            return false;
        }
        return functionRelates(stripTypeParams(from, solved), to, effects);
    }

    private boolean monomorphicRelates(FunctionType from, FunctionType to, boolean withEffects) {
        if (from.packRestIndex() >= 0 || to.packRestIndex() >= 0) {
            return TuplePackAlgebra.functionPackRelates(algebra, this, from, to, withEffects);
        }
        int fromRest = from.restIndex();
        int toRest = to.restIndex();
        if (toRest >= 0) {
            if (fromRest < 0 || fromRest > toRest) {
                return false;
            }
            int fromKw = from.parameters().size() - (fromRest + 1);
            int toKw = to.parameters().size() - (toRest + 1);
            if (fromKw < toKw) {
                return false;
            }
            for (int i = 0; i <= toRest; i++) {
                int fi = Math.min(i, fromRest);
                CallableParam fp = from.parameters().get(fi);
                CallableParam tp = to.parameters().get(i);
                if (i < fromRest
                        && ((tp.optional() && !fp.optional())
                                || (!tp.keywordOnly() && fp.keywordOnly()))) {
                    return false;
                }
                if (!paramRelates(from, fi, fp, to, i, tp, withEffects)) {
                    return false;
                }
            }
            for (int k = 0; k < fromKw; k++) {
                int fi = fromRest + 1 + k;
                CallableParam fp = from.parameters().get(fi);
                if (k < toKw) {
                    int ti = toRest + 1 + k;
                    CallableParam tp = to.parameters().get(ti);
                    if ((tp.optional() && !fp.optional())
                            || !paramRelates(from, fi, fp, to, ti, tp, withEffects)) {
                        return false;
                    }
                } else if (!fp.optional()) {
                    return false;
                }
            }
        } else if (fromRest >= 0) {
            for (CallableParam tp : to.parameters()) {
                if (tp.keywordOnly()) {
                    return false;
                }
            }
            int toPos = to.parameters().size();
            for (int i = 0; i < toPos; i++) {
                int fi = Math.min(i, fromRest);
                CallableParam fp = from.parameters().get(fi);
                CallableParam tp = to.parameters().get(i);
                if (i < fromRest && tp.optional() && !fp.optional()) {
                    return false;
                }
                if (!paramRelates(from, fi, fp, to, i, tp, withEffects)) {
                    return false;
                }
            }
            for (int i = toPos; i < fromRest; i++) {
                if (!from.parameters().get(i).optional()) {
                    return false;
                }
            }
            for (int i = fromRest + 1; i < from.parameters().size(); i++) {
                if (!from.parameters().get(i).optional()) {
                    return false;
                }
            }
        } else {
            for (int i = 0; i < from.parameters().size(); i++) {
                CallableParam fp = from.parameters().get(i);
                if (i >= to.parameters().size()) {
                    if (!fp.optional()) {
                        return false;
                    }
                    continue;
                }
                CallableParam tp = to.parameters().get(i);
                if ((tp.optional() && !fp.optional())
                        || (!tp.keywordOnly() && fp.keywordOnly())
                        || !paramRelates(from, i, fp, to, i, tp, withEffects)) {
                    return false;
                }
            }
        }
        return returnAndEffectsRelate(from, to, withEffects);
    }

    boolean returnAndEffectsRelate(FunctionType from, FunctionType to, boolean withEffects) {
        boolean retBorrow = to.returnCapability() == Capability.CONST_BORROWED;
        if (rel(from.result(), to.result(), RelateMode.SUBTYPE, retBorrow, false) == null) {
            return false;
        }
        if (withEffects
                && to.returnCapability().isMut()
                && OpenCollectionCapRules.checkMutTransfer(
                                from.result(), to.returnCapability(), to.result())
                        != null) {
            return false;
        }
        if (withEffects
                && !defersCapabilityTransfer(from.result(), to.result())
                && Capability.implicitTransfer(from.returnCapability(), to.returnCapability())
                        == null) {
            return false;
        }
        return !withEffects
                || (effectsRelate(from, to)
                        && PureOperatorRules.dependentCallingsPreserved(from, to));
    }

    boolean defersCapabilityTransfer(Type a, Type b) {
        if (OpenCollectionCapRules.requiresConstBranchJoin(a, b)) {
            return false;
        }
        return (env.isDeeplyImmutable(a) && env.isDeeplyImmutable(b))
                || (store != null && (store.mentionsSolving(a) || store.mentionsSolving(b)));
    }

    private boolean effectsRelate(FunctionType from, FunctionType to) {
        EffectSet effectiveFromEffects = from.effects();
        for (int idx : from.forwardedEffectParams()) {
            if (idx >= to.parameters().size()) {
                if (idx < from.parameters().size()
                        && from.parameters().get(idx).type() instanceof FunctionType fromCb) {
                    effectiveFromEffects = effectiveFromEffects.combineForwarded(fromCb.effects());
                } else {
                    return false;
                }
            } else if (!to.forwardedEffectParams().contains(idx)) {
                if (to.parameters().get(idx).type() instanceof FunctionType toCb) {
                    effectiveFromEffects = effectiveFromEffects.combineForwarded(toCb.effects());
                }
                if (to.parameters().get(idx).optional()
                        && idx < from.parameters().size()
                        && from.parameters().get(idx).type() instanceof FunctionType fromCb) {
                    effectiveFromEffects = effectiveFromEffects.combineForwarded(fromCb.effects());
                }
            }
        }
        EffectSet targetFx =
                (to.effects().uniqueResult()
                                && defersCapabilityTransfer(from.result(), to.result()))
                        ? to.effects().withoutUniqueResult()
                        : to.effects();
        return effectiveFromEffects.satisfies(targetFx)
                && to.capturedCallings().containsAll(from.capturedCallings());
    }

    boolean paramRelates(
            FunctionType from,
            int fi,
            CallableParam fp,
            FunctionType to,
            int ti,
            CallableParam tp,
            boolean withEffects) {
        boolean borrowReadOnly = fp.capability() == Capability.CONST_BORROWED;
        Type toParamType = tp.type();
        Type fromParamType = fp.type();
        if (withEffects) {
            if (to.forwardedEffectParams().contains(ti) && toParamType instanceof FunctionType tf) {
                toParamType = tf.withEffects(tf.effects().relaxedForForwardedCallback());
            }
            if (from.forwardedEffectParams().contains(fi)
                    && fromParamType instanceof FunctionType ff) {
                fromParamType = ff.withEffects(ff.effects().relaxedForForwardedCallback());
            }
        }
        if (rel(toParamType, fromParamType, RelateMode.ASSIGNABLE, borrowReadOnly, false) == null) {
            return false;
        }
        if (!withEffects) {
            return true;
        }
        if (fp.capability().isMut()
                && OpenCollectionCapRules.checkMutTransfer(
                                toParamType, fp.capability(), fromParamType)
                        != null) {
            return false;
        }
        if (defersCapabilityTransfer(toParamType, fromParamType)) {
            return true;
        }
        return Capability.implicitTransfer(tp.capability(), fp.capability()) != null;
    }

    private FunctionType stripTypeParams(FunctionType fn, Map<TypeVar, Type> mapping) {
        List<CallableParam> params =
                TuplePackAlgebra.substituteFunctionParams(algebra, fn, mapping);
        Type res = mapping.isEmpty() ? fn.result() : algebra.substitute(fn.result(), mapping);
        return new FunctionType(
                List.of(),
                params,
                res,
                fn.returnCapability(),
                fn.effects(),
                fn.forwardedEffectParams(),
                fn.capturedCallings());
    }

    static Type distribute(IntersectionType intersection) {
        List<List<Type>> products = new ArrayList<>();
        products.add(new ArrayList<>());
        boolean any = false;
        for (Type member : intersection.members()) {
            List<Type> choices = Type.membersOf(member);
            any |= choices.size() > 1;
            List<List<Type>> next = new ArrayList<>();
            for (List<Type> product : products) {
                for (Type choice : choices) {
                    List<Type> extended = new ArrayList<>(product);
                    extended.add(choice);
                    next.add(extended);
                }
            }
            products = next;
        }
        if (!any) {
            return intersection;
        }
        List<Type> alternatives = new ArrayList<>(products.size());
        for (List<Type> product : products) {
            alternatives.add(Type.intersection(product));
        }
        return Type.union(alternatives);
    }

    static List<Type> alternatives(Type type) {
        List<Type> out = new ArrayList<>();
        for (Type member : Type.membersOf(type)) {
            if (member instanceof IntersectionType intersection) {
                out.addAll(Type.membersOf(distribute(intersection)));
            } else {
                out.add(member);
            }
        }
        return out;
    }

    static boolean isInterfaceLike(Type type) {
        return type instanceof IntersectionType
                || (type instanceof InstanceType instance && instance.descriptor().isInterface())
                || (type instanceof JavaInstanceType java && java.type().isInterface());
    }

    static boolean isErasedToObjectArray(Type base) {
        base = Type.unrefined(base);
        if (base instanceof Type.Simple s) {
            return s == Type.ANY || s == Type.NULL || s == Type.NOTHING || s == Type.ERROR;
        }
        if (base instanceof JavaInstanceType ji) {
            return ji.type() == Object.class;
        }
        return !(base instanceof InstanceType) && !(base instanceof Type.Array);
    }

    static boolean isReifiableArrayElement(Type base) {
        return switch (base) {
            case InstanceType i -> i.typeArguments().isEmpty();
            case JavaInstanceType ji -> ji.typeArguments().isEmpty();
            case Type.Simple s ->
                    s != Type.ANY && s != Type.NULL && s != Type.NOTHING && s != Type.ERROR;
            case BoundedScalarType ignored -> true;
            case Type.Array a -> Type.isPrimitiveScalar(a.element());
            default -> false;
        };
    }

    static boolean jvmArrayAssignable(Type srcElem, Type tgtElem) {
        return JavaTypeBridge.jvmArrayAssignable(null, srcElem, tgtElem);
    }
}
