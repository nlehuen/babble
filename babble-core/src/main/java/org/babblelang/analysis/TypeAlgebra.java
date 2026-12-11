package org.babblelang.analysis;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.TypeVariable;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.IntPredicate;
import java.util.function.Predicate;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.effects.Effect;
import org.babblelang.runtime.jvm.JavaTypes;

/**
 * The algebra of {@link Type}s ({@code BIP010} §4.1), bound to the {@link Env} of one analysis: a
 * cycle-guarded polarized relation that returns its evidence (a {@link Coercion}, so the conversion
 * backends perform is the one the derivation chose) and solves type variables in a persistent
 * {@link ConstraintStore}, erased runtime overlap ({@link #overlapsErased}), directional {@link
 * #canCast}, union elimination ({@link #narrowTarget} / {@link #subtractType}), the two joins,
 * projections onto Babble and Java supertypes, and type-variable substitution.
 */
final class TypeAlgebra {
    enum RelateMode {
        /**
         * Top-level value flow: allows {@code int -> double} widening and Function/SAM subtyping.
         */
        ASSIGNABLE,
        /**
         * Container type arguments and Function returns: forbids {@code int -> double}, keeps
         * Function/SAM subtyping.
         */
        SUBTYPE,
        /**
         * Runtime representation ({@code narrowTarget}/{@code subtractType}/{@code
         * overlapsErased}): no widening or Function/SAM variance.
         */
        RUNTIME_EXACT,
        /** Exact type-argument matching inside invariant generics. */
        INVARIANT_ARG
    }

    /** What the algebra needs from the analysis it serves. */
    interface Env {
        /** The type parameters a class or interface declares, as type variables. */
        List<Type.TypeVar> typeParameters(TypeDescriptor node);

        /**
         * The {@code index}th {@code implements}/{@code extends} type of a class or interface, or
         * {@link Type#ERROR}.
         */
        Type parentType(TypeDescriptor node, int index);

        /** The function type of a Java functional interface, with its host effects. */
        Type.Function samFunctionType(Type.JavaInstance java);

        /**
         * Whether function types are compared with their effects (the final, effect-checking walk).
         */
        boolean checkingEffects();

        /**
         * Whether a callable that is not a Babble function (a Java method, a constructor, print)
         * satisfies the effects of {@code target}.
         */
        boolean callableSatisfies(Type from, Type.Function target);

        /**
         * Whether a value of {@code type} is deeply immutable (scalars, null, deep record, {@code
         * def}-only class, etc.; {@code BIP053} §4.9).
         */
        boolean isDeeplyImmutable(Type type);

        default boolean isSend(Type type) {
            return false;
        }

        default boolean isSync(Type type) {
            return false;
        }

        /**
         * {@link #substitute} derived {@code to} from {@code from} (to track which literal a
         * function type comes from).
         */
        default void derived(Type.Function from, Type.Function to) {}

        /**
         * Whether type parameter {@code paramIndex} of Babble type {@code node} is sound to treat
         * covariantly in the given access mode ({@code readOnly = true} for {@code const borrowed}
         * views).
         */
        default boolean isBabbleParamCovariant(
                TypeDescriptor node, int paramIndex, boolean readOnly) {
            return readOnly || node.kind == org.babblelang.common.ClassShape.Kind.VALUE_CLASS;
        }

        /**
         * Candidate function signatures of a non-function callable ({@link Type.JavaMethod} or
         * {@link Type.ClassValue}), or {@code null} when signature lookup is unavailable.
         */
        default List<Type.Function> callableSignatures(Type from) {
            return null;
        }

        /**
         * Whether type parameter {@code paramIndex} of Java class/interface {@code raw} is sound to
         * treat covariantly in the given access mode ({@code readOnly = true} for {@code const
         * borrowed} views).
         */
        default boolean isJavaParamCovariant(Class<?> raw, int paramIndex, boolean readOnly) {
            return readOnly
                    || raw == java.util.Optional.class
                    || raw == org.babblelang.runtime.jvm.Range.class;
        }
    }

    private record RelationKey(
            Type sub,
            Type sup,
            RelateMode mode,
            boolean borrowCovariant,
            boolean waiveArrayNullness) {}

    private static final Coercion ID = Coercion.IDENTITY;

    private final Env env;

    TypeAlgebra(Env env) {
        this.env = env;
    }

    boolean isDeeplyImmutable(Type type) {
        return env.isDeeplyImmutable(type);
    }

    boolean isBabbleParamReadOnlyCovariant(TypeDescriptor node, int paramIndex) {
        return env.isBabbleParamCovariant(node, paramIndex, true);
    }

    boolean isJavaParamReadOnlyCovariant(Class<?> raw, int paramIndex) {
        return env.isJavaParamCovariant(raw, paramIndex, true);
    }

    /**
     * A constraint store solving {@code solving}; {@code allowNumericWidening} joins {@code int}
     * and {@code double} lower bounds.
     */
    ConstraintStore store(Set<Type.TypeVar> solving, boolean allowNumericWidening) {
        return new ConstraintStore(this, solving, allowNumericWidening);
    }

    // ---------------------------------------------------------------- relations

    /** Whether a value of type {@code from} can be used where {@code to} is declared. */
    boolean assignable(Type from, Type to) {
        return new Derivation(null).rel(from, to, RelateMode.ASSIGNABLE, false, false) != null;
    }

    /**
     * Whether a value of type {@code from} can be passed to a non-{@code mut} {@code borrow}
     * parameter of type {@code to}.
     */
    boolean borrowAssignable(Type from, Type to) {
        return new Derivation(null).rel(from, to, RelateMode.ASSIGNABLE, true, false) != null;
    }

    /**
     * Assignability without the implicit {@code int -> double} widening (container arguments,
     * results).
     */
    boolean subtype(Type from, Type to) {
        return new Derivation(null).rel(from, to, RelateMode.SUBTYPE, false, false) != null;
    }

    /** Subtyping of runtime representations (no widening, functions only by identity). */
    boolean runtimeSubtype(Type from, Type to) {
        return new Derivation(null).rel(from, to, RelateMode.RUNTIME_EXACT, false, false) != null;
    }

    boolean relate(Type sub, Type sup, RelateMode mode, ConstraintStore store) {
        return relate(sub, sup, mode, store, false, false);
    }

    boolean relate(
            Type sub, Type sup, RelateMode mode, ConstraintStore store, boolean borrowCovariant) {
        return relate(sub, sup, mode, store, borrowCovariant, false);
    }

    boolean relate(
            Type sub,
            Type sup,
            RelateMode mode,
            ConstraintStore store,
            boolean borrowCovariant,
            boolean waiveArrayNullness) {
        return new Derivation(store).rel(sub, sup, mode, borrowCovariant, waiveArrayNullness)
                != null;
    }

    /**
     * The type of a value of type {@code from} once coerced to {@code to}: what an assignment
     * stores, and so what it evaluates to. A widened numeric member becomes its target, so {@code
     * (d = 3)} with {@code d: double} is a {@code double}, never the {@code int} it was written as.
     */
    Type coercedType(Type from, Type to) {
        Coercion c = coercion(from, to);
        return c == null ? from : coercedType(from, c);
    }

    private static Type coercedType(Type from, Coercion c) {
        return switch (c) {
            case Coercion.Widen w -> w.to();
            case Coercion.PerMember p -> {
                List<Type> members = new ArrayList<>(p.members().size());
                for (int i = 0; i < p.members().size(); i++) {
                    members.add(coercedType(p.members().get(i), p.coercions().get(i)));
                }
                yield Type.union(members);
            }
            case Coercion.Identity i -> from;
            case Coercion.ToSam s -> from;
        };
    }

    /**
     * How a value of type {@code from} becomes a value of {@code to} (directly, else through a
     * non-{@code mut} {@code borrow}), or null when it cannot.
     */
    Coercion coercion(Type from, Type to) {
        if (from == null || to == null) {
            return null;
        }
        Coercion c = new Derivation(null).rel(from, to, RelateMode.ASSIGNABLE, false, false);
        return c != null
                ? c
                : new Derivation(null).rel(from, to, RelateMode.ASSIGNABLE, true, false);
    }

    /**
     * The numeric rank (1 = short ... 5 = double) a value of type {@code from} is widened to where
     * {@code to} is expected, or -1 ({@link Coercion#wideningRank}).
     */
    int wideningRank(Type from, Type to) {
        Coercion c = coercion(from, to);
        return c == null ? -1 : Coercion.wideningRank(c);
    }

    boolean needsNumericWidening(Type from, Type to) {
        return wideningRank(from, to) >= 0;
    }

    /**
     * Whether a value of type {@code from} is converted to {@code double} where {@code to} is
     * expected.
     */
    boolean needsDoubleWidening(Type from, Type to) {
        return wideningRank(from, to) == 5;
    }

    /** Whether {@code from as to} always holds with no conversion (a redundant cast). */
    boolean alwaysIs(Type from, Type to) {
        return from != Type.ERROR
                && to != Type.ERROR
                && from != Type.NOTHING
                && from != Type.NULL
                && new Derivation(null).rel(from, to, RelateMode.ASSIGNABLE, false, false)
                        instanceof Coercion.Identity;
    }

    static boolean mayContainBabbleCallable(Type type) {
        if (type == null || type == Type.ERROR || type == Type.NOTHING) {
            return false;
        }
        if (isCallable(type) || type == Type.ANY) {
            return true;
        }
        if (type instanceof Type.Union union) {
            return union.members().stream().anyMatch(TypeAlgebra::mayContainBabbleCallable);
        }
        return false;
    }

    /**
     * Function assignability by parameters and result only, ignoring effects, {@code mut} and
     * {@code borrow}.
     */
    boolean assignableIgnoringEffects(Type.Function from, Type.Function to) {
        return functionRelates(from, to, false);
    }

    /** See {@link Derivation#functionRelates}. */
    boolean functionRelates(Type.Function from, Type.Function to, boolean withEffects) {
        return new Derivation(null).functionRelates(from, to, withEffects);
    }

    /**
     * One relation query: the constraint store it solves (or null) and the relations in progress
     * ({@code active}, assumed to hold when met again: the coinductive cycle guard). Every
     * speculative step goes through {@link #firstOf}, the only place a store is rolled back.
     */
    final class Derivation {
        private final ConstraintStore store;
        private final Set<RelationKey> active;

        Derivation(ConstraintStore store) {
            this(store, new HashSet<>());
        }

        private Derivation(ConstraintStore store, Set<RelationKey> active) {
            this.store = store;
            this.active = active;
        }

        ConstraintStore currentStore() {
            return store;
        }

        /** The same query, solving {@code other} instead. */
        private Derivation with(ConstraintStore other) {
            return other == store ? this : new Derivation(other, active);
        }

        /**
         * The first candidate {@code step} relates, with the coercion it yields; each failed
         * candidate's bounds are rolled back. Null when none relates.
         */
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

        /** A Babble callable seen as the Java functional interface {@code sam}. */
        private static Coercion toSam(boolean holds, Type sam) {
            return holds ? new Coercion.ToSam(sam) : null;
        }

        /** The coercion of {@code sub} to {@code sup}, or null when they do not relate. */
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
                if (sub instanceof Type.TypeVar tv && store.isSolving(tv)) {
                    if (sup.equals(tv)) {
                        return id(store.addLower(tv, tv));
                    }
                    if (mode == RelateMode.INVARIANT_ARG && !store.addLower(tv, sup)) {
                        return null;
                    }
                    return id(store.addUpper(tv, sup));
                }
                if (sup instanceof Type.TypeVar tv && store.isSolving(tv)) {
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

        /**
         * The rules, in order: invertible decompositions first (distribution, left union, right
         * intersection), then type variables, the speculative ones (right union, left
         * intersection), and the structural rules by the shape of {@code sup}.
         */
        private Coercion step(Type sub, Type sup, RelateMode mode, boolean borrow, boolean waive) {
            // An intersection with a union member is a union of intersections, first (BIP022-D2)
            if (sub instanceof Type.Intersection intersection) {
                Type distributed = distribute(intersection);
                if (distributed != intersection) {
                    return rel(distributed, sup, mode, borrow, waive);
                }
            }
            // Left-union universal split ([FCB08]): each member coerces on its own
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
            // Right intersection: a value of every member (BIP022-D3), or a Babble callable -> SAM
            // + markers (BIP022-D7)
            if (sup instanceof Type.Intersection intersection) {
                if (isCallable(sub)) {
                    if (mode != RelateMode.RUNTIME_EXACT
                            && JavaTypeBridge.resolveJavaSam(intersection)
                                    instanceof JavaTypeBridge.JavaSamResolution.Valid valid) {
                        return toSam(
                                rel(sub, valid.samType(), mode, borrow, waive) != null,
                                intersection);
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
            // TypeVar upper-bound & top-guard (BIP021-D19)
            if (sub instanceof Type.TypeVar tv) {
                if (tv.owner() == null && store != null) {
                    return ID;
                }
                if (TuplePackAlgebra.isSinglePackTupleOf(sup, tv)) {
                    return ID;
                }
                Type bound = tv.bound();
                if (bound != null && bound != Type.ERROR) {
                    Coercion viaBound =
                            firstOf(List.of(bound), b -> rel(b, sup, mode, borrow, waive));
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
            if (sup instanceof Type.TypeVar tv && tv.owner() == null) {
                return ID;
            }
            // Right-union existential search, in member order, rolling back failed members
            if (sup instanceof Type.Union union) {
                return firstOf(union.members(), m -> rel(sub, m, mode, borrow, waive));
            }
            // Left intersection: one member suffices (BIP022-D3); union members were distributed
            if (sub instanceof Type.Intersection intersection) {
                return firstOf(intersection.members(), m -> rel(m, sup, mode, borrow, waive));
            }
            if (sup == Type.SEND) {
                return id(env.isSend(sub));
            }
            if (sup == Type.SYNC) {
                return id(env.isSync(sub));
            }
            if (sub == Type.NULL) {
                return id(sup == Type.NULL);
            }
            if (sup == Type.ANY) {
                if (mode != RelateMode.RUNTIME_EXACT
                        && sub instanceof Type.JavaInstance subJava
                        && BuiltinAxioms.current()
                                .violatesAnyCuratedSupertypeEffects(subJava.type())) {
                    return null;
                }
                return ID;
            }
            if (mode == RelateMode.ASSIGNABLE
                    && Type.isNumericScalar(sub)
                    && Type.isNumericScalar(sup)
                    && Type.numericRank(sub) < Type.numericRank(sup)) {
                return new Coercion.Widen((Type.Simple) sub, (Type.Simple) sup);
            }
            return switch (sup) {
                case Type.JavaInstance java -> toJava(sub, java, mode, borrow);
                case Type.Array target -> id(toArray(sub, target, mode, borrow, waive));
                case Type.Tuple target ->
                        id(
                                TuplePackAlgebra.tupleRelates(
                                        TypeAlgebra.this, this, sub, target, mode, borrow));
                case Type.Instance target -> id(toInstance(sub, target, mode, borrow));
                case Type.Function target -> id(toFunction(sub, target, mode));
                case Type.Overloaded target -> id(toOverloaded(sub, target, mode));
                case Type.TypeVar tv -> id(TuplePackAlgebra.isSinglePackTupleOf(sub, tv));
                default -> null;
            };
        }

        private Coercion toJava(Type sub, Type.JavaInstance java, RelateMode mode, boolean borrow) {
            if (mode != RelateMode.RUNTIME_EXACT
                    && sub instanceof Type.JavaInstance subJava
                    && BuiltinAxioms.current()
                            .violatesSupertypeEffects(subJava.type(), java.type())) {
                return null;
            }
            Type projected = projectToJava(sub, java.type());
            if (projected instanceof Type.JavaInstance proj) {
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
                                i -> env.isJavaParamCovariant(java.type(), i, borrow)));
            }
            if (projected != null) {
                return ID;
            }
            if (mode == RelateMode.RUNTIME_EXACT || !JavaTypes.isFunctionalInterface(java.type())) {
                return null;
            }
            if (sub instanceof Type.Function fn) {
                return toSam(samFunctionRelates(fn, java), java);
            }
            if (sub instanceof Type.Overloaded ov) {
                return toSam(anyOf(ov.alternatives(), alt -> samFunctionRelates(alt, java)), java);
            }
            if (isCallable(sub)) {
                Type.Function sam = samFunctionType(java);
                return toSam(sam != null && callableSatisfies(sub, sam), java);
            }
            return null;
        }

        private boolean toArray(
                Type sub, Type.Array target, RelateMode mode, boolean borrow, boolean waive) {
            if (!(sub instanceof Type.Array array)) {
                return false;
            }
            Type se = array.element();
            Type te = target.element();
            boolean solvingTarget = store != null && store.mentionsSolving(te);
            boolean solvingSource = store != null && store.mentionsSolving(se);
            boolean solvingAny = solvingTarget || solvingSource;
            if (Type.isPrimitiveScalar(se) || Type.isPrimitiveScalar(te)) {
                return !solvingAny && se.equals(te);
            }
            if (!arrayClassDependsOnSolvingVar(se, store)
                    && !arrayClassDependsOnSolvingVar(te, store)
                    && !jvmArrayAssignable(se, te)) {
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
                    mode == RelateMode.RUNTIME_EXACT
                            ? RelateMode.RUNTIME_EXACT
                            : RelateMode.SUBTYPE;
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
                // An array whose JVM class does not check every store is invariant
                Type srcCheck = waive ? Type.withoutNull(se) : se;
                Type tgtCheck = waive ? Type.withoutNull(te) : te;
                return srcCheck.equals(tgtCheck)
                        || with(null).rel(tgtCheck, srcCheck, RelateMode.SUBTYPE, false, false)
                                != null;
            }
            return true;
        }

        private boolean toInstance(
                Type sub, Type.Instance target, RelateMode mode, boolean borrow) {
            if (!(sub instanceof Type.Instance instance)
                    || !(projectToBabble(instance, target.descriptor())
                            instanceof Type.Instance proj)) {
                return false;
            }
            return proj.typeArguments().size() != target.typeArguments().size()
                    || argumentsRelate(
                            proj.typeArguments(),
                            proj.typeArgCapabilities(),
                            target.typeArguments(),
                            target.typeArgCapabilities(),
                            mode,
                            borrow,
                            i -> env.isBabbleParamCovariant(target.descriptor(), i, borrow));
        }

        private boolean toFunction(Type sub, Type.Function target, RelateMode mode) {
            if (mode == RelateMode.RUNTIME_EXACT) {
                return false;
            }
            boolean effects = env.checkingEffects();
            if (sub instanceof Type.Function fn) {
                return functionRelates(fn, target, effects);
            }
            if (sub instanceof Type.Overloaded ov) {
                return anyOf(ov.alternatives(), alt -> functionRelates(alt, target, effects));
            }
            return callableSatisfies(sub, target);
        }

        /** An overload set stands for another when each required alternative has a sound match. */
        private boolean toOverloaded(Type sub, Type.Overloaded target, RelateMode mode) {
            if (mode == RelateMode.RUNTIME_EXACT) {
                return false;
            }
            boolean effects = env.checkingEffects();
            List<Type.Function> offered =
                    sub instanceof Type.Overloaded ov
                            ? ov.alternatives()
                            : sub instanceof Type.Function fn ? List.of(fn) : null;
            if (offered == null) {
                return false;
            }
            return OverloadSubtyping.satisfiesAll(
                    offered, target.alternatives(), effects, this::functionRelates);
        }

        /**
         * Generic arguments: covariant where {@code covariant} allows it (always for runtime
         * representations), invariant otherwise; under a {@code const borrowed} outer reference,
         * read-only covariant arguments compare capabilities by {@link Capability#view} ({@code
         * BIP053-D11}, §4.3.2), while invariant arguments require exact capability equality.
         */
        private boolean argumentsRelate(
                List<Type> subArgs,
                List<Capability> subCaps,
                List<Type> supArgs,
                List<Capability> supCaps,
                RelateMode outerMode,
                boolean borrow,
                IntPredicate covariant) {
            for (int i = 0; i < supArgs.size(); i++) {
                boolean cov = outerMode == RelateMode.RUNTIME_EXACT || covariant.test(i);
                Type subArg = subArgs.get(i);
                Type supArg = supArgs.get(i);
                boolean solvingArg =
                        store != null
                                && (store.mentionsSolving(subArg) || store.mentionsSolving(supArg));
                if (outerMode != RelateMode.RUNTIME_EXACT
                        && !solvingArg
                        && subArg != Type.ERROR
                        && supArg != Type.ERROR
                        && subArg != Type.NOTHING
                        && !(env.isDeeplyImmutable(subArg) && env.isDeeplyImmutable(supArg))) {
                    Capability subCap =
                            i < subCaps.size() ? subCaps.get(i) : Capability.CONST_SHARED;
                    Capability supCap =
                            i < supCaps.size() ? supCaps.get(i) : Capability.CONST_SHARED;
                    boolean capOk =
                            (cov && borrow) ? Capability.view(subCap, supCap) : subCap == supCap;
                    if (!capOk) {
                        return false;
                    }
                }
                RelateMode argMode = cov ? RelateMode.SUBTYPE : RelateMode.INVARIANT_ARG;
                boolean nestedBorrow = cov && borrow && outerMode != RelateMode.RUNTIME_EXACT;
                if (rel(subArg, supArg, argMode, nestedBorrow, false) == null) {
                    return false;
                }
            }
            return true;
        }

        /**
         * A non-function callable stands for a function type when it is callable, at least one of
         * its candidate signatures relates to {@code target}, and while checking effects it
         * satisfies them.
         */
        private boolean callableSatisfies(Type from, Type.Function target) {
            if (!isCallable(from)) {
                return false;
            }
            List<Type.Function> signatures = env.callableSignatures(from);
            if (signatures != null
                    && !anyOf(
                            signatures,
                            sig -> {
                                if (!functionRelates(sig, target, false)) {
                                    return false;
                                }
                                if (from instanceof Type.JavaMethod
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

        /**
         * The function type of a Java functional interface, a {@code void} result accepting any
         * result.
         */
        private Type.Function samFunctionType(Type.JavaInstance java) {
            Method samMethod = JavaTypes.functionalMethod(java.type());
            Type.Function sam = samMethod != null ? env.samFunctionType(java) : null;
            if (sam != null && samMethod.getReturnType() == void.class) {
                sam = new Type.Function(sam.parameters(), Type.NULLABLE_ANY, sam.effects());
            }
            return sam;
        }

        private boolean samFunctionRelates(Type.Function from, Type.JavaInstance java) {
            Type.Function sam = samFunctionType(java);
            return sam != null && functionRelates(from, sam, env.checkingEffects());
        }

        /**
         * A function can stand for another when it accepts the other's arguments by position, at
         * types at least as wide, needs no more of them, and returns a narrower result; with {@code
         * withEffects}, its effects must also satisfy the other's, and it may not mutate a
         * parameter the other doesn't, nor keep one the other only borrows. Parameter names aren't
         * compared: a callback is normally called by position.
         *
         * <p>Polymorphic functions ({@code BIP021-D20}): polymorphic &lt;= polymorphic by renaming
         * of equal arity and compatible bounds; polymorphic &lt;= monomorphic by instantiation
         * satisfying every bound; monomorphic is never &lt;= polymorphic.
         */
        boolean functionRelates(Type.Function from, Type.Function to, boolean withEffects) {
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

        /** Polymorphic &lt;= polymorphic: rename, check bounds contravariantly, compare bodies. */
        private boolean renamingRelates(Type.Function from, Type.Function to, boolean effects) {
            List<Type.TypeVar> fVars = from.typeParameters();
            List<Type.TypeVar> tVars = to.typeParameters();
            if (fVars.size() != tVars.size()) {
                return false;
            }
            Map<Type.TypeVar, Type> rename = new HashMap<>(fVars.size());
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
                                                substitute(fBound, rename),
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

        /** Polymorphic &lt;= monomorphic: solve the instantiation, check bounds, compare it. */
        private boolean instantiationRelates(
                Type.Function from, Type.Function to, boolean effects) {
            List<Type.TypeVar> fVars = from.typeParameters();
            Type.Function monoFrom = stripTypeParams(from, Map.of());
            ConstraintStore instStore = store(Set.copyOf(fVars), false);
            if (!with(instStore).functionRelates(monoFrom, to, false)) {
                return false;
            }
            Map<Type.TypeVar, Type> solved = new HashMap<>(fVars.size());
            for (Type.TypeVar tv : fVars) {
                Type sol = instStore.solution(tv);
                if (sol == null || sol == Type.ERROR) {
                    return false;
                }
                solved.put(tv, sol);
            }
            for (Type.TypeVar tv : fVars) {
                if (tv.bound() != null && tv.bound() != Type.ERROR) {
                    Type subBound = substitute(tv.bound(), solved);
                    boolean ok =
                            tv.isVariadic()
                                    ? TuplePackAlgebra.satisfiesPackBound(
                                            TypeAlgebra.this, tv, solved.get(tv), subBound)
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
            if (findPrimitiveArraySubstitution(monoFrom, solved) != null) {
                return false;
            }
            return functionRelates(stripTypeParams(from, solved), to, effects);
        }

        private boolean monomorphicRelates(
                Type.Function from, Type.Function to, boolean withEffects) {
            if (from.packRestIndex() >= 0 || to.packRestIndex() >= 0) {
                return TuplePackAlgebra.functionPackRelates(
                        TypeAlgebra.this, this, from, to, withEffects);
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
                    Type.Parameter fp = from.parameters().get(fi);
                    Type.Parameter tp = to.parameters().get(i);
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
                    Type.Parameter fp = from.parameters().get(fi);
                    if (k < toKw) {
                        int ti = toRest + 1 + k;
                        Type.Parameter tp = to.parameters().get(ti);
                        if ((tp.optional() && !fp.optional())
                                || !paramRelates(from, fi, fp, to, ti, tp, withEffects)) {
                            return false;
                        }
                    } else if (!fp.optional()) {
                        return false;
                    }
                }
            } else if (fromRest >= 0) {
                // Non-variadic target satisfied by variadic source (BIP021-D5): the target must
                // not have keyword-only params (no PackedRest sentinel on non-variadic calls).
                for (Type.Parameter tp : to.parameters()) {
                    if (tp.keywordOnly()) {
                        return false;
                    }
                }
                int toPos = to.parameters().size();
                for (int i = 0; i < toPos; i++) {
                    int fi = Math.min(i, fromRest);
                    Type.Parameter fp = from.parameters().get(fi);
                    Type.Parameter tp = to.parameters().get(i);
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
                    Type.Parameter fp = from.parameters().get(i);
                    if (i >= to.parameters().size()) {
                        if (!fp.optional()) {
                            return false;
                        }
                        continue;
                    }
                    Type.Parameter tp = to.parameters().get(i);
                    // BIP021-D3: a required parameter cannot satisfy an optional one, and a
                    // keyword-only parameter cannot satisfy a positional one.
                    if ((tp.optional() && !fp.optional())
                            || (!tp.keywordOnly() && fp.keywordOnly())
                            || !paramRelates(from, i, fp, to, i, tp, withEffects)) {
                        return false;
                    }
                }
            }
            return returnAndEffectsRelate(from, to, withEffects);
        }

        boolean returnAndEffectsRelate(Type.Function from, Type.Function to, boolean withEffects) {
            boolean retBorrow = to.returnCapability() == Capability.CONST_BORROWED;
            if (rel(from.result(), to.result(), RelateMode.SUBTYPE, retBorrow, false) == null) {
                return false;
            }
            if (withEffects
                    && !defersCapabilityTransfer(from.result(), to.result())
                    && Capability.implicitTransfer(from.returnCapability(), to.returnCapability())
                            == null) {
                return false;
            }
            return !withEffects
                    || (effectsRelate(from, to) && DependentCallings.preserved(from, to));
        }

        boolean defersCapabilityTransfer(Type a, Type b) {
            return (env.isDeeplyImmutable(a) && env.isDeeplyImmutable(b))
                    || (store != null && (store.mentionsSolving(a) || store.mentionsSolving(b)));
        }

        private boolean effectsRelate(Type.Function from, Type.Function to) {
            EffectSet effectiveFromEffects = from.effects();
            for (int idx : from.forwardedEffectParams()) {
                if (idx >= to.parameters().size()) {
                    // Omitted optional calling param: invoking through `to` runs `from`'s default
                    // callback, whose effects must be subsumed by `to.effects()` (BIP032 E2).
                    if (idx < from.parameters().size()
                            && from.parameters().get(idx).type() instanceof Type.Function fromCb) {
                        effectiveFromEffects =
                                effectiveFromEffects.combineForwarded(fromCb.effects());
                    } else {
                        return false;
                    }
                } else if (!to.forwardedEffectParams().contains(idx)) {
                    if (to.parameters().get(idx).type() instanceof Type.Function toCb) {
                        effectiveFromEffects =
                                effectiveFromEffects.combineForwarded(toCb.effects());
                    }
                    if (to.parameters().get(idx).optional()
                            && idx < from.parameters().size()
                            && from.parameters().get(idx).type() instanceof Type.Function fromCb) {
                        effectiveFromEffects =
                                effectiveFromEffects.combineForwarded(fromCb.effects());
                    }
                }
            }
            // A function forwarding a captured callback's effects has those effects on top of its
            // own, which only a type forwarding the same callback accounts for (BIP017-D5).
            EffectSet targetFx =
                    (to.effects().uniqueResult()
                                    && defersCapabilityTransfer(from.result(), to.result()))
                            ? to.effects().withoutUniqueResult()
                            : to.effects();
            return effectiveFromEffects.satisfies(targetFx)
                    && to.capturedCallings().containsAll(from.capturedCallings());
        }

        boolean paramRelates(
                Type.Function from,
                int fi,
                Type.Parameter fp,
                Type.Function to,
                int ti,
                Type.Parameter tp,
                boolean withEffects) {
            boolean borrowReadOnly = fp.capability() == Capability.CONST_BORROWED;
            Type toParamType = tp.type();
            Type fromParamType = fp.type();
            if (withEffects) {
                if (to.forwardedEffectParams().contains(ti)
                        && toParamType instanceof Type.Function tf) {
                    toParamType = tf.withEffects(tf.effects().relaxedForForwardedCallback());
                }
                if (from.forwardedEffectParams().contains(fi)
                        && fromParamType instanceof Type.Function ff) {
                    fromParamType = ff.withEffects(ff.effects().relaxedForForwardedCallback());
                }
            }
            if (rel(toParamType, fromParamType, RelateMode.ASSIGNABLE, borrowReadOnly, false)
                    == null) {
                return false;
            }
            if (!withEffects) {
                return true;
            }
            if (defersCapabilityTransfer(toParamType, fromParamType)) {
                return true;
            }
            return Capability.implicitTransfer(tp.capability(), fp.capability()) != null;
        }
    }

    private Type.Function stripTypeParams(Type.Function fn, Map<Type.TypeVar, Type> mapping) {
        List<Type.Parameter> params = TuplePackAlgebra.substituteFunctionParams(this, fn, mapping);
        Type res = mapping.isEmpty() ? fn.result() : substitute(fn.result(), mapping);
        return new Type.Function(
                List.of(),
                params,
                res,
                fn.returnCapability(),
                fn.effects(),
                fn.forwardedEffectParams(),
                fn.capturedCallings());
    }

    /**
     * {@code (A | B) & C} as {@code (A & C) | (B & C)}; an intersection without union members as
     * is.
     */
    static Type distribute(Type.Intersection intersection) {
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

    /**
     * The members of a union, with intersections of unions distributed: {@code Shape & (Named |
     * Label)} has two.
     */
    static List<Type> alternatives(Type type) {
        List<Type> out = new ArrayList<>();
        for (Type member : Type.membersOf(type)) {
            if (member instanceof Type.Intersection intersection) {
                out.addAll(Type.membersOf(distribute(intersection)));
            } else {
                out.add(member);
            }
        }
        return out;
    }

    /** Interface types and intersections of them: what {@code is} can intersect (BIP022-D5). */
    static boolean isInterfaceLike(Type type) {
        return type instanceof Type.Intersection
                || (type instanceof Type.Instance instance && instance.descriptor().isInterface())
                || (type instanceof Type.JavaInstance java && java.type().isInterface());
    }

    static boolean isErasedToObjectArray(Type base) {
        if (base instanceof Type.Simple s) {
            return s == Type.ANY || s == Type.NULL || s == Type.NOTHING || s == Type.ERROR;
        }
        if (base instanceof Type.JavaInstance ji) {
            return ji.type() == Object.class;
        }
        return !(base instanceof Type.Instance) && !(base instanceof Type.Array);
    }

    /**
     * Whether the JVM array store check on an array of {@code base} checks the whole static element
     * type: a non-generic class or Java type, a non-top scalar, or a 1-level primitive array (an
     * inner reference array {@code array of R} / {@code array of R?} erases nullability and {@code
     * frozen} to {@code R[]}, so widening {@code array of (array of R?)} to {@code array of any}
     * would let a non-null {@code array of R} be stored and polluted with {@code null}; BIP032
     * round 20).
     */
    static boolean isReifiableArrayElement(Type base) {
        return switch (base) {
            case Type.Instance i -> i.typeArguments().isEmpty();
            case Type.JavaInstance ji -> ji.typeArguments().isEmpty();
            case Type.Simple s ->
                    s != Type.ANY && s != Type.NULL && s != Type.NOTHING && s != Type.ERROR;
            case Type.Array a -> Type.isPrimitiveScalar(a.element());
            default -> false;
        };
    }

    private static Class<?> jvmRefElemClass(Type base) {
        if (base instanceof Type.Simple simple) {
            return simple.javaClass();
        }
        if (base instanceof Type.JavaInstance ji) {
            return ji.type();
        }
        return null;
    }

    static boolean jvmArrayAssignable(Type srcElem, Type tgtElem) {
        if (Type.isPrimitiveScalar(srcElem) || Type.isPrimitiveScalar(tgtElem)) {
            return srcElem.equals(tgtElem);
        }
        Type sBase = Type.withoutNull(srcElem);
        Type tBase = Type.withoutNull(tgtElem);
        if (sBase == Type.NOTHING || isErasedToObjectArray(tBase)) {
            return true;
        }
        if (isErasedToObjectArray(sBase)) {
            return false;
        }
        if (tBase instanceof Type.Array tInner) {
            return sBase instanceof Type.Array sInner
                    && jvmArrayAssignable(sInner.element(), tInner.element());
        }
        if (sBase instanceof Type.Array) {
            return tBase instanceof Type.JavaInstance tj
                    && (tj.type() == Cloneable.class || tj.type() == java.io.Serializable.class);
        }
        if (tBase instanceof Type.Instance tInst) {
            return sBase instanceof Type.Instance sInst
                    && isSubtype(sInst.descriptor(), tInst.descriptor());
        }
        if (tBase instanceof Type.JavaInstance tJava) {
            if (sBase instanceof Type.Instance sInst) {
                return implementsJava(sInst.descriptor(), tJava.type());
            }
            Class<?> sc = jvmRefElemClass(sBase);
            return sc != null && tJava.type().isAssignableFrom(sc);
        }
        if (tBase instanceof Type.Simple tSimple && tSimple.javaClass() != null) {
            Class<?> sc = jvmRefElemClass(sBase);
            return sc != null && tSimple.javaClass().isAssignableFrom(sc);
        }
        return false;
    }

    // ---------------------------------------------------------------- runtime tags

    private boolean isErasedSubtype(Type from, Type to) {
        if (to == Type.ANY) {
            return true;
        }
        if (from instanceof Type.Instance f && to instanceof Type.Instance t) {
            return isSubtype(f.descriptor(), t.descriptor());
        }
        if (from instanceof Type.Instance f && to instanceof Type.JavaInstance t) {
            return implementsJava(f.descriptor(), t.type());
        }
        if (to instanceof Type.JavaInstance t) {
            Class<?> fc = JavaTypeBridge.javaClassOf(from);
            return fc != null && t.type().isAssignableFrom(fc);
        }
        if (to instanceof Type.Array t) {
            return from instanceof Type.Array a && jvmArrayAssignable(a.element(), t.element());
        }
        return false;
    }

    /** Symmetric erased runtime-value inhabitation: whether some value can have both types. */
    boolean overlapsErased(Type a, Type b) {
        if (a == Type.ERROR
                || b == Type.ERROR
                || a == Type.NOTHING
                || b == Type.NOTHING
                || a.equals(b)) {
            return true;
        }
        if (a == Type.NULL || b == Type.NULL) {
            return a == b;
        }
        if ((a instanceof Type.Function || a instanceof Type.Overloaded)
                && (b instanceof Type.Function || b instanceof Type.Overloaded)) {
            return true;
        }
        if (a instanceof Type.TypeVar
                || b instanceof Type.TypeVar
                || a == Type.ANY
                || b == Type.ANY) {
            return true;
        }
        if (a instanceof Type.Union u) {
            return u.members().stream().anyMatch(m -> overlapsErased(m, b));
        }
        if (b instanceof Type.Union u) {
            return u.members().stream().anyMatch(m -> overlapsErased(a, m));
        }
        if (a instanceof Type.Intersection i) {
            return i.members().stream().allMatch(m -> overlapsErased(m, b));
        }
        if (b instanceof Type.Intersection i) {
            return i.members().stream().allMatch(m -> overlapsErased(a, m));
        }
        if (a instanceof Type.Tuple ta && b instanceof Type.Tuple tb) {
            return TuplePackAlgebra.overlapsErasedTuple(this, ta, tb);
        }
        if (a instanceof Type.Array aa && b instanceof Type.Array ba) {
            Type ae = aa.element();
            Type be = ba.element();
            if (Type.isPrimitiveScalar(ae) || Type.isPrimitiveScalar(be)) {
                return ae.equals(be);
            }
            Type aBase = Type.withoutNull(ae);
            Type bBase = Type.withoutNull(be);
            if (aBase == Type.NOTHING || bBase == Type.NOTHING) {
                return true;
            }
            return overlapsErased(aBase, bBase);
        }
        if (runtimeSubtype(a, b)
                || runtimeSubtype(b, a)
                || isErasedSubtype(a, b)
                || isErasedSubtype(b, a)) {
            return true;
        }
        if (a instanceof Type.Instance f && b instanceof Type.Instance t) {
            return f.descriptor().isInterface() && t.descriptor().isInterface();
        }
        if (a instanceof Type.Instance f && b instanceof Type.JavaInstance t) {
            return f.descriptor().isInterface() && t.type().isInterface();
        }
        if (a instanceof Type.JavaInstance f && b instanceof Type.Instance t) {
            return f.type().isInterface() && t.descriptor().isInterface();
        }
        Class<?> ca = JavaTypeBridge.javaClassOf(a);
        Class<?> cb = JavaTypeBridge.javaClassOf(b);
        if (ca != null && cb != null) {
            if ((org.babblelang.runtime.jvm.Range.class.isAssignableFrom(ca)
                            && java.util.Collection.class.isAssignableFrom(cb))
                    || (org.babblelang.runtime.jvm.Range.class.isAssignableFrom(cb)
                            && java.util.Collection.class.isAssignableFrom(ca))) {
                return false;
            }
            return (ca.isInterface() && cb.isInterface())
                    || (ca.isInterface() && !Modifier.isFinal(cb.getModifiers()))
                    || (cb.isInterface() && !Modifier.isFinal(ca.getModifiers()));
        }
        return false;
    }

    /** Directional runtime castability: whether {@code from as to} can succeed. */
    boolean canCast(Type from, Type to) {
        if (from == Type.ERROR || to == Type.ERROR || from == Type.NOTHING) {
            return true;
        }
        if (from instanceof Type.Union union) {
            return union.members().stream().anyMatch(member -> canCast(member, to));
        }
        if (to instanceof Type.Union union) {
            return union.members().stream().anyMatch(member -> canCast(from, member));
        }
        if (from instanceof Type.Intersection intersection) {
            return intersection.members().stream().allMatch(member -> canCast(member, to));
        }
        if (to instanceof Type.Intersection intersection) {
            if (isCallable(from)) {
                return JavaTypeBridge.resolveJavaSam(intersection)
                                instanceof JavaTypeBridge.JavaSamResolution.Valid
                        && assignable(from, intersection);
            }
            return intersection.members().stream().allMatch(member -> canCast(from, member));
        }
        if (from == Type.NULL || to == Type.NULL) {
            return from == to;
        }
        if (from instanceof Type.TypeVar || to instanceof Type.TypeVar || from == Type.ANY) {
            return true;
        }
        if (to == Type.ANY) {
            return !(from instanceof Type.JavaInstance fj
                    && BuiltinAxioms.current().violatesAnyCuratedSupertypeEffects(fj.type()));
        }
        if (Type.isNumericScalar(from) && Type.isNumericScalar(to)) {
            return Type.numericRank(from) <= Type.numericRank(to);
        }
        if (from instanceof Type.JavaInstance fj
                && to instanceof Type.JavaInstance tj
                && BuiltinAxioms.current().violatesSupertypeEffects(fj.type(), tj.type())) {
            return false;
        }
        return assignable(from, to) || assignable(to, from) || overlapsErased(from, to);
    }

    /**
     * Whether narrowing {@code current} to {@code target} cannot verify all type arguments at
     * runtime (erased generics or JVM-covariant reference arrays), so the narrowed binding must
     * receive capability {@link Capability#CONST_BORROWED} ({@code BIP053-D5}).
     */
    boolean isErasedOrCovariantNarrow(Type current, Type target) {
        if (current == null || target == null) {
            return false;
        }
        if (!isErasedOrCovariantNarrowTarget(target)) {
            return false;
        }
        for (Type member : alternatives(current)) {
            if (member == Type.NULL) {
                continue;
            }
            if (!runtimeSubtype(member, target) && overlapsErased(member, target)) {
                return true;
            }
        }
        return false;
    }

    private boolean isErasedOrCovariantNarrowTarget(Type target) {
        if (target == null) {
            return false;
        }
        Type base = Type.withoutNull(target);
        if (base instanceof Type.Union u) {
            for (Type m : u.members()) {
                if (isErasedOrCovariantNarrowTarget(m)) {
                    return true;
                }
            }
            return false;
        }
        if (base instanceof Type.Intersection inter) {
            for (Type m : inter.members()) {
                if (isErasedOrCovariantNarrowTarget(m)) {
                    return true;
                }
            }
            return false;
        }
        if (base instanceof Type.Array arr) {
            Type elem = arr.element();
            if (Type.isPrimitiveScalar(elem)) {
                return false;
            }
            Type elemBase = Type.withoutNull(elem);
            return !(Type.containsNull(elem) && Type.isPrimitiveScalar(elemBase));
        }
        if (base instanceof Type.Instance inst && !inst.typeArguments().isEmpty()) {
            return true;
        }
        if (base instanceof Type.JavaInstance ji && !ji.typeArguments().isEmpty()) {
            return true;
        }
        return false;
    }

    /** What {@code x is target} narrows {@code current} to ({@code BIP053-D5}). */
    Type narrowTarget(Type current, Type target) {
        List<Type> narrowed = new ArrayList<>();
        for (Type member : alternatives(current)) {
            if (member == Type.NULL) {
                if (Type.containsNull(target)) {
                    narrowed.add(Type.NULL);
                }
                continue;
            }
            if (runtimeSubtype(member, target)) {
                narrowed.add(member);
            } else if (overlapsErased(member, target)) {
                // An interface tested against an interface keeps what it was: Shape is Named gives
                // Shape & Named (BIP022-D5).
                Type learned = Narrowing.rigidRawArguments(target);
                narrowed.add(
                        isInterfaceLike(member) && isInterfaceLike(target)
                                ? Type.intersection(member, learned)
                                : learned);
            }
        }
        return narrowed.isEmpty() ? Narrowing.rigidRawArguments(target) : Type.union(narrowed);
    }

    /** What remains of {@code current} when {@code x is target} fails. */
    Type subtractType(Type current, Type target) {
        List<Type> remaining = new ArrayList<>();
        for (Type member : alternatives(current)) {
            if (!runtimeSubtype(member, target)) {
                remaining.add(member);
            }
        }
        return remaining.isEmpty() ? Type.NOTHING : Type.union(remaining);
    }

    // ---------------------------------------------------------------- joins

    /**
     * The type of a value that is one of two ({@code if} branches, a loop or null), widening along
     * {@code byte < short < int < long < float < double} and uniting other types; null when an
     * error prevents joining.
     */
    Type join(Type a, Type b) {
        if (a == Type.ERROR || b == Type.ERROR) {
            return null;
        }
        if (a.equals(b) || b == Type.NOTHING) {
            return a;
        }
        if (a == Type.NOTHING) {
            return b;
        }
        if (a instanceof Type.Function fa
                && b instanceof Type.Function fb
                && fa.typeParameters().equals(fb.typeParameters())
                && fa.result().equals(fb.result())
                && sameParameters(fa, fb)) {
            return mergeFunctions(fa, fb);
        }
        int ra = singleNumericRank(a);
        int rb = singleNumericRank(b);
        if (ra >= 0 && rb >= 0 && ra != rb) {
            Type joined = Type.numericOfRank(Math.max(ra, rb));
            return (Type.containsNull(a) || Type.containsNull(b)) ? Type.nullable(joined) : joined;
        }
        return Type.union(a, b);
    }

    /**
     * Widening allowed across the reassignments of an unannotated def or member: numeric widening
     * along {@code byte..double}, {@code T <-> null}, and compatible functions (intersecting their
     * effects); null for heterogeneous types.
     */
    Type reassignmentJoin(Type current, Type value) {
        if (current == Type.ERROR || value == Type.ERROR) {
            return null;
        }
        if (value == Type.NOTHING || current.equals(value)) {
            return current;
        }
        if (current == Type.NOTHING) {
            return value;
        }
        if (assignable(value, current)) {
            return current;
        }
        if (current instanceof Type.Function cf
                && value instanceof Type.Function vf
                && assignableIgnoringEffects(vf, cf)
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
        int rc = singleNumericRank(current);
        int rv = singleNumericRank(value);
        if (rc >= 0 && rv >= 0 && rc != rv) {
            Type joined = Type.numericOfRank(Math.max(rc, rv));
            return (Type.containsNull(current) || Type.containsNull(value))
                    ? Type.nullable(joined)
                    : joined;
        }
        return null;
    }

    private static boolean sameParameters(Type.Function fa, Type.Function fb) {
        if (fa.parameters().size() != fb.parameters().size()) {
            return false;
        }
        for (int i = 0; i < fa.parameters().size(); i++) {
            Type.Parameter pa = fa.parameters().get(i);
            Type.Parameter pb = fb.parameters().get(i);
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

    /**
     * Greatest lower bound (contravariant meet) of two parameter capabilities in the implicit
     * transfer order: the weakest capability {@code c} such that {@code c => a} and {@code c => b},
     * or {@code null} when none exists (e.g. {@code mut borrowed} vs {@code const shared}).
     */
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

    /**
     * The function type both {@code first} and {@code second} can stand for: the first's signature,
     * a parameter {@code rest} only if both are, parameter capabilities met contravariantly, return
     * capability joined covariantly, and the effects both guarantee (not {@code pure} once a
     * parameter is mutated).
     */
    private static Type.Function mergeFunctions(Type.Function first, Type.Function second) {
        List<Type.Parameter> params = new ArrayList<>(first.parameters().size());
        boolean anyMutParam = false;
        for (int i = 0; i < first.parameters().size(); i++) {
            Type.Parameter a = first.parameters().get(i);
            Type.Parameter b = second.parameters().get(i);
            Capability cap = paramCapabilityMeet(a.capability(), b.capability());
            if (cap == null) {
                cap = Capability.MUT_UNIQUE;
            }
            anyMutParam |= cap.isMut();
            params.add(
                    new Type.Parameter(
                            a.name(),
                            a.type(),
                            a.optional() && b.optional(),
                            a.keywordOnly() || b.keywordOnly(),
                            a.rest() && b.rest(),
                            cap));
        }
        Capability retCap = Capability.join(first.returnCapability(), second.returnCapability());
        // A callback only one side forwards stays a plain parameter of the join, of its declared
        // type, so that side's effects absorb the callback's declared effects, as functionRelates
        // does for a target that does not forward it: each side is then a value of the join.
        Set<Integer> commonForwarded = new java.util.LinkedHashSet<>(first.forwardedEffectParams());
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
        // Forwarding a captured callback weakens a function: the join forwards those of both.
        Set<String> captured = new java.util.TreeSet<>(first.capturedCallings());
        captured.addAll(second.capturedCallings());
        return new Type.Function(
                first.typeParameters(),
                params,
                first.result(),
                retCap,
                common,
                Set.copyOf(commonForwarded),
                captured);
    }

    /**
     * The effects of {@code fn} called through a join that forwards only {@code kept}: those of
     * each other callback {@code fn} forwards come on top, at the join's declared parameter type.
     */
    private static EffectSet absorbOneSidedForwarding(
            Type.Function fn, List<Type.Parameter> joinParams, Set<Integer> kept) {
        EffectSet effects = fn.effects();
        for (int idx : fn.forwardedEffectParams()) {
            if (!kept.contains(idx)
                    && idx < joinParams.size()
                    && joinParams.get(idx).type() instanceof Type.Function callback) {
                effects = effects.combineForwarded(callback.effects());
            }
        }
        return effects;
    }

    // ---------------------------------------------------------------- generics and projections

    /** The type arguments of an instance by the type variables of its class. */
    Map<Type.TypeVar, Type> instanceEnv(Type.Instance instance) {
        List<Type.TypeVar> params = env.typeParameters(instance.descriptor());
        List<Type> args = instance.typeArguments();
        if (params.isEmpty() || args.isEmpty()) {
            return Map.of();
        }
        Map<Type.TypeVar, Type> bindings = new HashMap<>(params.size());
        for (int i = 0; i < Math.min(params.size(), args.size()); i++) {
            bindings.put(params.get(i), args.get(i));
        }
        return bindings;
    }

    /** {@code type} with its free type variables replaced by their {@code bindings}. */
    Type substitute(Type type, Map<Type.TypeVar, Type> bindings) {
        if (type == null || bindings.isEmpty()) {
            return type;
        }
        return Type.mapTypes(
                type,
                t -> {
                    if (t instanceof Type.TypeVar tv) {
                        return bindings.getOrDefault(tv, tv);
                    }
                    if (t instanceof Type.Tuple tup) {
                        return TuplePackAlgebra.substituteTuple(this, tup, bindings);
                    }
                    if (t instanceof Type.Function fn) {
                        Map<Type.TypeVar, Type> active = bindings;
                        if (!fn.typeParameters().isEmpty()) {
                            active = new HashMap<>(bindings);
                            fn.typeParameters().forEach(active::remove);
                            if (active.isEmpty()) {
                                return fn;
                            }
                        }
                        List<Type.Parameter> params =
                                TuplePackAlgebra.substituteFunctionParams(this, fn, active);
                        Type.Function substituted =
                                new Type.Function(
                                        fn.typeParameters(),
                                        params,
                                        substitute(fn.result(), active),
                                        fn.returnCapability(),
                                        fn.effects(),
                                        fn.forwardedEffectParams(),
                                        fn.capturedCallings());
                        env.derived(fn, substituted);
                        return substituted;
                    }
                    return null;
                });
    }

    /** {@code source} seen as an instance of {@code targetNode}, one of its ancestors, or null. */
    Type projectToBabble(Type.Instance source, TypeDescriptor targetNode) {
        if (source.descriptor() == targetNode) {
            return source;
        }
        Map<Type.TypeVar, Type> bindings = instanceEnv(source);
        Map<Type.TypeVar, Capability> capBindings = instanceCapEnv(source);
        for (int i = 0; i < source.descriptor().parents.size(); i++) {
            Type rawParent = env.parentType(source.descriptor(), i);
            if (substitute(rawParent, bindings) instanceof Type.Instance parent) {
                if (rawParent instanceof Type.Instance rawInst && !capBindings.isEmpty()) {
                    parent = propagateInstanceCaps(rawInst, parent, capBindings);
                }
                Type projected = projectToBabble(parent, targetNode);
                if (projected != null) {
                    return projected;
                }
            }
        }
        return null;
    }

    private Map<Type.TypeVar, Capability> instanceCapEnv(Type.Instance instance) {
        List<Type.TypeVar> params = env.typeParameters(instance.descriptor());
        List<Capability> caps = instance.typeArgCapabilities();
        if (params.isEmpty() || caps.isEmpty()) {
            return Map.of();
        }
        Map<Type.TypeVar, Capability> bindings = new HashMap<>(params.size());
        for (int i = 0; i < Math.min(params.size(), caps.size()); i++) {
            bindings.put(params.get(i), caps.get(i));
        }
        return bindings;
    }

    private static Type.Instance propagateInstanceCaps(
            Type.Instance rawParent,
            Type.Instance substitutedParent,
            Map<Type.TypeVar, Capability> capBindings) {
        List<Type> rawArgs = rawParent.typeArguments();
        List<Capability> caps = new ArrayList<>(substitutedParent.typeArgCapabilities());
        boolean changed = false;
        for (int i = 0; i < Math.min(rawArgs.size(), caps.size()); i++) {
            if (rawArgs.get(i) instanceof Type.TypeVar tv && capBindings.containsKey(tv)) {
                Capability c = capBindings.get(tv);
                if (caps.get(i) == Capability.CONST_SHARED && c != Capability.CONST_SHARED) {
                    caps.set(i, c);
                    changed = true;
                }
            }
        }
        return changed ? substitutedParent.withCapabilities(caps) : substitutedParent;
    }

    /** {@code source} seen as an instance of the Java type {@code targetClass}, or null. */
    Type projectToJava(Type source, Class<?> targetClass) {
        if (targetClass == Object.class) {
            return Type.ANY;
        }
        if (source instanceof Type.Intersection inter) {
            for (Type member : inter.members()) {
                Type projected = projectToJava(member, targetClass);
                if (projected != null) {
                    return projected;
                }
            }
            return null;
        }
        if (source instanceof Type.JavaInstance ji) {
            if (ji.type() == targetClass) {
                return ji;
            }
            if (ji.type() == org.babblelang.runtime.jvm.Range.class
                    && targetClass == Iterable.class
                    && !ji.typeArguments().isEmpty()
                    && Type.isDiscreteRangeElement(ji.typeArguments().get(0))) {
                return new Type.JavaInstance(
                        Iterable.class,
                        List.of(ji.typeArguments().get(0)),
                        List.of(ji.typeArgCapabilities().get(0)));
            }
            if (!targetClass.isAssignableFrom(ji.type())) {
                return null;
            }
            TypeVariable<?>[] targetParams = targetClass.getTypeParameters();
            if (targetParams.length == 0) {
                return JavaTypeBridge.fromJava(targetClass);
            }
            Map<TypeVariable<?>, Type> javaEnv =
                    JavaTypeBridge.javaTypeEnv(ji.type(), ji.typeArguments());
            Map<TypeVariable<?>, Capability> capEnv =
                    JavaTypeBridge.javaCapEnv(ji.type(), ji.typeArgCapabilities());
            List<Type> args = new ArrayList<>(targetParams.length);
            List<Capability> caps = new ArrayList<>(targetParams.length);
            for (TypeVariable<?> tp : targetParams) {
                args.add(javaEnv.getOrDefault(tp, Type.NULLABLE_ANY));
                caps.add(capEnv.getOrDefault(tp, Capability.CONST_SHARED));
            }
            return new Type.JavaInstance(targetClass, args, caps);
        }
        if (source instanceof Type.Instance inst) {
            Map<Type.TypeVar, Type> bindings = instanceEnv(inst);
            Map<Type.TypeVar, Capability> capBindings = instanceCapEnv(inst);
            for (int i = 0; i < inst.descriptor().parents.size(); i++) {
                Type rawParent = env.parentType(inst.descriptor(), i);
                Type substituted = substitute(rawParent, bindings);
                if (substituted instanceof Type.JavaInstance subJava
                        && rawParent instanceof Type.JavaInstance rawJava
                        && !capBindings.isEmpty()) {
                    List<Type> rawArgs = rawJava.typeArguments();
                    List<Capability> caps = new ArrayList<>(subJava.typeArgCapabilities());
                    boolean changed = false;
                    for (int j = 0; j < Math.min(rawArgs.size(), caps.size()); j++) {
                        if (rawArgs.get(j) instanceof Type.TypeVar tv
                                && capBindings.containsKey(tv)
                                && caps.get(j) == Capability.CONST_SHARED) {
                            caps.set(j, capBindings.get(tv));
                            changed = true;
                        }
                    }
                    if (changed) {
                        substituted = subJava.withCapabilities(caps);
                    }
                } else if (substituted instanceof Type.Instance subInst
                        && rawParent instanceof Type.Instance rawInst
                        && !capBindings.isEmpty()) {
                    substituted = propagateInstanceCaps(rawInst, subInst, capBindings);
                }
                Type projected = projectToJava(substituted, targetClass);
                if (projected != null) {
                    return projected;
                }
            }
            return null;
        }
        if (source instanceof Type.Simple simple && simple.javaClass() != null) {
            return projectToJava(new Type.JavaInstance(simple.javaClass()), targetClass);
        }
        if (source instanceof Type.Tuple tup) {
            return TuplePackAlgebra.projectToJava(this, tup, targetClass);
        }
        if (source instanceof Type.Array) {
            return (targetClass == Cloneable.class || targetClass == java.io.Serializable.class)
                    ? JavaTypeBridge.fromJava(targetClass)
                    : null;
        }
        return null;
    }

    // ---------------------------------------------------------------- structural predicates

    /**
     * Whether a value of this type can be called: functions, overload sets, Java methods, and
     * classes.
     */
    static boolean isCallable(Type type) {
        if (type instanceof Type.Union union) {
            return union.members().stream().allMatch(TypeAlgebra::isCallable);
        }
        return type instanceof Type.Function
                || type instanceof Type.Overloaded
                || type instanceof Type.JavaMethod
                || (type instanceof Type.ClassValue value && !value.descriptor().isInterface());
    }

    /**
     * The unique numeric rank if {@code type} (ignoring {@code null}) is a single numeric scalar,
     * else -1.
     */
    static int singleNumericRank(Type type) {
        Type base = Type.withoutNull(type);
        return Type.numericRank(base);
    }

    /**
     * Whether a value of this type may be null (a type variable might be instantiated nullable).
     */
    static boolean canBeNull(Type type) {
        if (type == Type.NULL || type instanceof Type.TypeVar) {
            return true;
        }
        return type instanceof Type.Union union
                && union.members().stream().anyMatch(TypeAlgebra::canBeNull);
    }

    static boolean containsFunction(Type type) {
        if (type instanceof Type.Function || type instanceof Type.Overloaded) {
            return true;
        }
        return (type instanceof Type.Union union
                        && union.members().stream().anyMatch(TypeAlgebra::containsFunction))
                || (type instanceof Type.Tuple t
                        && t.elements().stream().anyMatch(e -> containsFunction(e.type())));
    }

    /** Whether a class or interface is {@code target} or has it among its ancestors. */
    static boolean isSubtype(TypeDescriptor node, TypeDescriptor target) {
        if (node == target) {
            return true;
        }
        for (Object parent : node.parents) {
            if (parent instanceof TypeDescriptor parentNode && isSubtype(parentNode, target)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether {@code elem}'s runtime JVM array class still depends on a variable in {@code
     * store.solving()}.
     */
    private static boolean arrayClassDependsOnSolvingVar(Type elem, ConstraintStore store) {
        if (store == null || elem == null) {
            return false;
        }
        return switch (elem) {
            case Type.TypeVar tv -> store.solving().contains(tv);
            case Type.Array a -> arrayClassDependsOnSolvingVar(a.element(), store);
            case Type.Union u ->
                    u.members().stream().anyMatch(m -> arrayClassDependsOnSolvingVar(m, store));
            case Type.Intersection i ->
                    i.members().stream().anyMatch(m -> arrayClassDependsOnSolvingVar(m, store));
            default -> false;
        };
    }

    record BadArraySubstitution(
            Type.TypeVar cause, Type.Array patternArray, Type substitutedElement) {
        String message() {
            return "Type error: type argument "
                    + substitutedElement
                    + " cannot be a primitive in "
                    + patternArray;
        }
    }

    /**
     * Checks BIP020-D13 (§2.6): whether substituting {@code env} into {@code pattern} turns any
     * generic reference array ({@code Object[]} in generic code) into a primitive array ({@code
     * int[]}, etc.).
     */
    BadArraySubstitution findPrimitiveArraySubstitution(Type pattern, Map<Type.TypeVar, Type> env) {
        if (pattern == null || env == null || env.isEmpty()) {
            return null;
        }
        boolean anyPrimitive =
                env.values().stream().anyMatch(v -> v != null && Type.isPrimitiveScalar(v));
        if (!anyPrimitive) {
            return null;
        }
        BadArraySubstitution[] found = new BadArraySubstitution[1];
        Type.anyMatch(
                pattern,
                t -> {
                    if (t instanceof Type.Array arr && !Type.isPrimitiveScalar(arr.element())) {
                        Type sub = substitute(arr.element(), env);
                        if (Type.isPrimitiveScalar(sub)) {
                            found[0] =
                                    new BadArraySubstitution(
                                            findPrimitivelyBoundVar(arr.element(), env), arr, sub);
                            return true;
                        }
                    }
                    return false;
                });
        return found[0];
    }

    private static Type.TypeVar findPrimitivelyBoundVar(Type elem, Map<Type.TypeVar, Type> env) {
        Type.TypeVar[] found = new Type.TypeVar[1];
        Type.anyMatch(
                elem,
                t -> {
                    if (t instanceof Type.TypeVar tv && Type.isPrimitiveScalar(env.get(tv))) {
                        found[0] = tv;
                        return true;
                    }
                    return false;
                });
        return found[0];
    }

    /**
     * Whether a class or interface implements the Java type {@code java}, directly or through its
     * ancestors.
     */
    static boolean implementsJava(TypeDescriptor node, Class<?> java) {
        for (Object parent : node.parents) {
            if (parent instanceof TypeDescriptor parentNode
                    ? implementsJava(parentNode, java)
                    : (parent instanceof Class<?> c && java.isAssignableFrom(c))) {
                return true;
            }
        }
        return java == Object.class;
    }
}
