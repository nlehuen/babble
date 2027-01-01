package org.babblelang.analysis.types;

import java.util.Collections;
import java.util.EnumSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.IntersectionType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.TupleElem;
import org.babblelang.analysis.model.TupleType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.common.ClassShape;
import org.babblelang.runtime.jvm.CharRange;
import org.babblelang.runtime.jvm.DoubleRange;
import org.babblelang.runtime.jvm.EnumRange;
import org.babblelang.runtime.jvm.IntRange;
import org.babblelang.runtime.jvm.LongRange;
import org.babblelang.runtime.jvm.Range;

/**
 * Modal kinds of types by mode crossing ({@code BIP027-I5}, BIP027 §3.3, after Peters et al.,
 * <i>Mode Crossing</i>, ICFP 2026): the one place that decides whether a value of a type is deeply
 * immutable, for the type checker and the effect checker alike.
 *
 * <p>A type's {@link ModalKind} says which {@link Axis modal axes} its values cross, provided the
 * type variables it {@linkplain ModalKind#deps() depends on} are instantiated with types that cross
 * them too. Core scalars, {@code null}, {@code frozen T} cross everything; a union crosses what all
 * its members cross; a Java class the axioms say is {@code immutable} crosses what its type
 * arguments cross; an {@code object} with no fields crosses everything; a record ({@code value}
 * class) crosses what its fields' types cross, so its kind is a dependency on its own type
 * parameters — computed once per {@link TypeDescriptor} and cached, rather than walking the fields
 * of every record at every question.
 *
 * <p>The cache is per {@link TypeDescriptor}, and a node's fields only settle once slot inference
 * has converged: {@link #setCaching} turns it on for the phases that run on settled types (effect
 * inference and verification), and every change of phase drops what it holds.
 *
 * <p>AST-free.
 */
public final class ModalKindTable {

    /** A modal axis a type may cross (OxCaml's modes, BIP027 §3.3). */
    public enum Axis {
        /**
         * Shared reads are safe: the value is deeply immutable ({@code frozen}, BIP019 mutable
         * reads).
         */
        CONTENTION,
        /** The value may cross threads: BIP007 §10's {@code threadsafe}, a single modal bit. */
        PORTABILITY
    }

    /**
     * The axes a type crosses, and the type variables that must cross them for it to: an instance's
     * kind substitutes its type arguments for its node's {@code deps}.
     */
    public record ModalKind(Set<Axis> crossed, Set<TypeVar> deps, Set<TypeVar> strictDeps) {
        public static final ModalKind NEVER = new ModalKind(Set.of(), Set.of(), Set.of());
        public static final ModalKind ALWAYS =
                new ModalKind(
                        Collections.unmodifiableSet(EnumSet.allOf(Axis.class)), Set.of(), Set.of());

        public ModalKind(Set<Axis> crossed, Set<TypeVar> deps) {
            this(crossed, deps, Set.of());
        }

        public static ModalKind dependingOn(Set<TypeVar> deps) {
            return deps.isEmpty()
                    ? ALWAYS
                    : new ModalKind(ALWAYS.crossed, Set.copyOf(deps), Set.of());
        }

        public static ModalKind dependingStrictlyOn(Set<TypeVar> strictDeps) {
            return strictDeps.isEmpty()
                    ? ALWAYS
                    : new ModalKind(ALWAYS.crossed, Set.of(), Set.copyOf(strictDeps));
        }

        public boolean crossesUnconditionally(Axis axis) {
            return crossed.contains(axis) && deps.isEmpty() && strictDeps.isEmpty();
        }

        public boolean isNever() {
            return crossed.isEmpty();
        }

        /** Whether every instantiation for which {@code other} crosses makes this kind cross. */
        boolean crossesWhenever(ModalKind other) {
            if (other.isNever()) {
                return true;
            }
            if (isNever() || !other.strictDeps.containsAll(strictDeps)) {
                return false;
            }
            for (TypeVar dep : deps) {
                if (!other.deps.contains(dep) && !other.strictDeps.contains(dep)) {
                    return false;
                }
            }
            return true;
        }

        /** Both kinds' requirements at once (a union, the fields of a record). */
        public ModalKind meet(ModalKind other) {
            if (isNever() || other.isNever()) {
                return NEVER;
            }
            if (other.deps.isEmpty() && other.strictDeps.isEmpty()) {
                return this;
            }
            if (deps.isEmpty() && strictDeps.isEmpty()) {
                return other;
            }
            Set<TypeVar> bothDeps = new LinkedHashSet<>(deps);
            bothDeps.addAll(other.deps);
            Set<TypeVar> bothStrict = new LinkedHashSet<>(strictDeps);
            bothStrict.addAll(other.strictDeps);
            return new ModalKind(ALWAYS.crossed, Set.copyOf(bothDeps), Set.copyOf(bothStrict));
        }
    }

    /** What the table reads of the type checker. */
    public interface Types {
        /**
         * Whether the axioms say instances of {@code cls} are deeply immutable when their type
         * arguments are.
         */
        boolean isJavaClassImmutable(Class<?> cls);

        /** Whether the axioms say instances of {@code cls} are {@code Send} ({@code BIP043}). */
        default boolean isJavaClassSend(Class<?> cls) {
            return isJavaClassImmutable(cls);
        }

        /** Whether the axioms say instances of {@code cls} are {@code Sync} ({@code BIP043}). */
        default boolean isJavaClassSync(Class<?> cls) {
            return isJavaClassImmutable(cls);
        }

        /**
         * The declared or inferred type of a field of {@code node}, in terms of the node's type
         * parameters; {@link Type#ERROR} if unknown.
         */
        Type memberType(TypeDescriptor node, TypeDescriptor.Member member);

        /** Non-reentrant probe of a member's type (returns {@code null} when still in progress). */
        default Type probeMemberType(TypeDescriptor node, TypeDescriptor.Member member) {
            return memberType(node, member);
        }

        /** The bindings of an instance's node's type parameters to its type arguments. */
        Map<TypeVar, Type> instanceEnv(InstanceType instance);

        /**
         * Whether {@code node} captures any enclosing lexical variables (e.g. local object/record).
         */
        default boolean capturesEnclosing(TypeDescriptor node) {
            return false;
        }

        /**
         * The parameters of the primary constructor that the methods of {@code node} name, without
         * a field: an instance keeps these arguments as a closure keeps its captures.
         */
        default List<CallableParam> keptParameters(TypeDescriptor node) {
            return List.of();
        }

        /**
         * Whether {@code node} is a local class inside a non-{@code mut}, non-{@code shared}
         * instance method whose every captured binding is {@code this} or a non-reassigned local of
         * that method (so every instance of {@code node} is syntactically {@code const borrowed}
         * and cannot cross threads).
         */
        default boolean capturesOnlyBorrowedMethodThis(TypeDescriptor node) {
            return false;
        }
    }

    private final Types types;
    private final Map<TypeDescriptor, ModalKind> nodeKinds = new IdentityHashMap<>();
    private final Map<TypeDescriptor, ModalKind> valueNodeKinds = new IdentityHashMap<>();
    private final Map<TypeDescriptor, ModalKind> sendNodeKinds = new IdentityHashMap<>();
    private final Map<TypeDescriptor, ModalKind> syncNodeKinds = new IdentityHashMap<>();

    /**
     * The nodes whose kind is being computed: a record reaching itself assumes it crosses (greatest
     * fixpoint).
     */
    private final Set<TypeDescriptor> inProgress =
            Collections.newSetFromMap(new IdentityHashMap<>());

    private final Set<TypeDescriptor> valueInProgress =
            Collections.newSetFromMap(new IdentityHashMap<>());

    private final Set<TypeDescriptor> sendInProgress =
            Collections.newSetFromMap(new IdentityHashMap<>());

    private final Set<TypeDescriptor> syncInProgress =
            Collections.newSetFromMap(new IdentityHashMap<>());

    private boolean caching;

    /** Whether the kind being computed relied on the assumption about a node in progress. */
    private boolean assumed;

    private boolean valueAssumed;
    private boolean sendAssumed;
    private boolean syncAssumed;

    public ModalKindTable(Types types) {
        this.types = types;
    }

    /**
     * Turns the per-node cache on (types have settled) or off, dropping what it holds either way.
     */
    public void setCaching(boolean caching) {
        this.caching = caching;
        nodeKinds.clear();
        valueNodeKinds.clear();
        sendNodeKinds.clear();
        syncNodeKinds.clear();
    }

    public boolean isDeeplyImmutable(Type type) {
        return crosses(type, Axis.CONTENTION);
    }

    /**
     * Whether {@code same(a, b)} compares values of {@code type} purely by value, so two
     * allocations with identical contents are indistinguishable even through {@code same()}.
     *
     * <p>Strictly stronger than {@link #isDeeplyImmutable(Type)}: {@code frozen T} (e.g. {@code
     * frozen list of int}), records containing a {@code frozen} mutable reference, local generative
     * records, and {@code object} literals retain reference identity under {@code same()}.
     */
    public boolean hasValueIdentity(Type type) {
        return valueKindOf(type).crossesUnconditionally(Axis.CONTENTION);
    }

    public boolean crosses(Type type, Axis axis) {
        return kindOf(type).crossesUnconditionally(axis);
    }

    public ModalKind kindOf(Type type) {
        if (type == null
                || type == Type.ERROR
                || type == Type.NOTHING
                || Type.isCoreScalar(type)
                || type == Type.NULL
                || type instanceof Type.FlagSet) {
            return ModalKind.ALWAYS;
        }
        if (type instanceof TypeVar tv) {
            return ModalKind.dependingOn(Set.of(tv));
        }
        if (type instanceof Type.Union u) {
            ModalKind kind = ModalKind.ALWAYS;
            for (Type member : u.members()) {
                kind = kind.meet(kindOf(member));
                if (kind.isNever()) {
                    break;
                }
            }
            return kind;
        }
        if (type instanceof TupleType tup) {
            ModalKind kind = ModalKind.ALWAYS;
            for (TupleElem elem : tup.elements()) {
                if (elem.spread()) {
                    if (elem.type() instanceof TypeVar tv) {
                        kind = kind.meet(ModalKind.dependingOn(Set.of(tv)));
                    } else {
                        return ModalKind.NEVER;
                    }
                } else {
                    kind = kind.meet(kindOf(elem.type()));
                }
                if (kind.isNever()) {
                    return ModalKind.NEVER;
                }
            }
            return kind;
        }
        if (type instanceof JavaInstanceType ji) {
            if (!types.isJavaClassImmutable(ji.type())
                    || (ji.type().getTypeParameters().length > 0 && ji.typeArguments().isEmpty())) {
                return ModalKind.NEVER;
            }
            ModalKind kind = ModalKind.ALWAYS;
            for (Type ta : ji.typeArguments()) {
                kind = kind.meet(kindOf(ta));
                if (kind.isNever()) {
                    return ModalKind.NEVER;
                }
            }
            return kind;
        }
        if (type instanceof InstanceType inst) {
            ClassShape.Kind kind = inst.descriptor().kind;
            if (kind == ClassShape.Kind.ENUM) {
                return ModalKind.ALWAYS;
            }
            if (kind == ClassShape.Kind.INTERFACE && inst.descriptor().isSealed) {
                return sealedInterfaceNodeKind(inst.descriptor());
            }
            if (kind == ClassShape.Kind.VALUE_CLASS || kind == ClassShape.Kind.CLASS) {
                return instantiateWithCaps(
                        nodeKind(inst.descriptor()), types.instanceEnv(inst), inst);
            }
        }
        return ModalKind.NEVER;
    }

    /**
     * Greatest-fixpoint deep-immutability kind for a Babble {@code sealed interface} ({@code
     * BIP099-D2}): crosses {@code CONTENTION} iff it has at least one permitted subtype and every
     * permitted subtype unconditionally crosses {@code CONTENTION}.
     */
    private ModalKind sealedInterfaceNodeKind(TypeDescriptor node) {
        if (!node.isSealed || node.permittedSubtypes.isEmpty() || !node.typeParameters.isEmpty()) {
            return ModalKind.NEVER;
        }
        ModalKind cached = nodeKinds.get(node);
        if (cached != null) {
            return cached;
        }
        if (inProgress.contains(node)) {
            assumed = true;
            return ModalKind.ALWAYS;
        }
        boolean outerAssumed = assumed;
        assumed = false;
        inProgress.add(node);
        ModalKind kind = ModalKind.ALWAYS;
        try {
            for (TypeDescriptor sub : node.permittedSubtypes) {
                if (!sub.typeParameters.isEmpty()) {
                    kind = ModalKind.NEVER;
                    break;
                }
                ModalKind subKind =
                        sub.kind == ClassShape.Kind.ENUM
                                ? ModalKind.ALWAYS
                                : (sub.kind == ClassShape.Kind.INTERFACE
                                        ? sealedInterfaceNodeKind(sub)
                                        : nodeKind(sub));
                kind = kind.meet(subKind);
                if (kind.isNever() || !kind.deps().isEmpty() || !kind.strictDeps().isEmpty()) {
                    kind = ModalKind.NEVER;
                    break;
                }
            }
        } finally {
            inProgress.remove(node);
        }
        if (caching && (!assumed || inProgress.isEmpty())) {
            nodeKinds.put(node, kind);
        }
        assumed = outerAssumed || (assumed && !inProgress.isEmpty());
        return kind;
    }

    /**
     * {@code kind} with the type arguments and their stored capabilities of {@code inst}
     * substituted for its node's type parameters ({@code BIP053} §4.9).
     */
    private ModalKind instantiateWithCaps(
            ModalKind kind, Map<TypeVar, Type> env, InstanceType inst) {
        if (kind.isNever() || (kind.deps().isEmpty() && kind.strictDeps().isEmpty())) {
            return kind;
        }
        ModalKind result = ModalKind.ALWAYS;
        for (TypeVar dep : kind.strictDeps()) {
            Type arg = env.get(dep);
            result =
                    result.meet(
                            arg != null ? kindOf(arg) : ModalKind.dependingStrictlyOn(Set.of(dep)));
            if (result.isNever()) {
                return result;
            }
        }
        for (TypeVar dep : kind.deps()) {
            int idx = dep.index();
            if (idx >= 0
                    && idx < inst.typeArgCapabilities().size()
                    && inst.typeArgCapability(idx).guaranteesDeepImmutability()) {
                continue;
            }
            Type arg = env.get(dep);
            result = result.meet(arg != null ? kindOf(arg) : ModalKind.dependingOn(Set.of(dep)));
            if (result.isNever()) {
                break;
            }
        }
        return result;
    }

    /**
     * The kind of a record or class's instances, in terms of its own type parameters ({@code
     * BIP053} §4.9): deeply immutable iff it has no {@code var} fields, no {@code mut} fields, and
     * no enclosing mutable/borrowed captures.
     */
    private ModalKind nodeKind(TypeDescriptor node) {
        ModalKind cached = nodeKinds.get(node);
        if (cached != null) {
            return cached;
        }
        if (types.capturesEnclosing(node)) {
            if (caching) {
                nodeKinds.put(node, ModalKind.NEVER);
            }
            return ModalKind.NEVER;
        }
        if (inProgress.contains(node)) {
            assumed = true;
            return ModalKind.ALWAYS;
        }
        boolean outerAssumed = assumed;
        assumed = false;
        inProgress.add(node);
        ModalKind kind = ModalKind.ALWAYS;
        try {
            for (TypeDescriptor.Member member : node.members.values()) {
                if (member.isMethod() || member.hasFunction) {
                    if (member.isMethod()
                            && node.kind != ClassShape.Kind.VALUE_CLASS
                            && hasMutMethod(node, member)) {
                        kind = ModalKind.NEVER;
                        break;
                    }
                    continue;
                }
                if (member.isMutable()) {
                    kind = ModalKind.NEVER;
                    break;
                }
                Type mt = types.memberType(node, member);
                if (mt == Type.ERROR) {
                    kind = ModalKind.NEVER;
                    break;
                }
                if (member.capability != null && member.capability.isMut()) {
                    // Explicit `mut` field: only deeply immutable if the field type itself crosses
                    // modes unconditionally regardless of `cap(T)` (e.g., redundant `mut` on
                    // scalar).
                    ModalKind mk = kindOf(mt);
                    if (mk.isNever()) {
                        kind = ModalKind.NEVER;
                    } else if (!mk.deps().isEmpty() || !mk.strictDeps().isEmpty()) {
                        Set<TypeVar> strict = new LinkedHashSet<>(mk.deps());
                        strict.addAll(mk.strictDeps());
                        kind = kind.meet(ModalKind.dependingStrictlyOn(strict));
                    }
                } else {
                    // Any direct TypeVar occurrence (bare `T`, nullable `T?`, or `T | int`) carries
                    // `cap(T)` on instantiation; deeply immutable when `cap(T)` is `const shared`
                    // or `T` instantiates to a deeply immutable type (BIP053 §4.9).
                    Set<TypeVar> directVars = collectDirectTypeVars(mt);
                    if (!directVars.isEmpty()) {
                        kind = kind.meet(ModalKind.dependingOn(directVars));
                    }
                }
                // Otherwise: `def` field with stored `const shared` capability guarantees deep
                // immutability of its referent under BIP053-D2/D3 (§4.9).
                if (kind.isNever()) {
                    break;
                }
            }
            if (!kind.isNever()) {
                for (CallableParam p : types.keptParameters(node)) {
                    if (!p.capability().guaranteesDeepImmutability()) {
                        kind = kind.meet(kindOf(p.type()));
                    }
                }
            }
        } finally {
            inProgress.remove(node);
        }
        // A kind that relied on an assumption about an enclosing node in progress is only final
        // once that node's is: cache it only if it did not, or if it is the outermost.
        if (caching && (!assumed || inProgress.isEmpty())) {
            nodeKinds.put(node, kind);
        }
        assumed = outerAssumed || (assumed && !inProgress.isEmpty());
        return kind;
    }

    private boolean hasMutMethod(TypeDescriptor node, TypeDescriptor.Member member) {
        Type mt = types.probeMemberType(node, member);
        if (mt == null) {
            assumed = true;
            return false;
        }
        if (mt instanceof FunctionType tf) {
            return tf.effects().mutThis();
        }
        if (mt instanceof Type.Overloaded ov) {
            for (FunctionType alt : ov.alternatives()) {
                if (alt.effects().mutThis()) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Set<TypeVar> collectDirectTypeVars(Type t) {
        if (t == null) {
            return Set.of();
        }
        if (t instanceof TypeVar tv) {
            return Set.of(tv);
        }
        if (t instanceof Type.Union u) {
            Set<TypeVar> out = null;
            for (Type m : u.members()) {
                Set<TypeVar> sub = collectDirectTypeVars(m);
                if (!sub.isEmpty()) {
                    if (out == null) {
                        out = new LinkedHashSet<>();
                    }
                    out.addAll(sub);
                }
            }
            return out != null ? out : Set.of();
        }
        if (t instanceof IntersectionType inter) {
            Set<TypeVar> out = null;
            for (Type m : inter.members()) {
                Set<TypeVar> sub = collectDirectTypeVars(m);
                if (!sub.isEmpty()) {
                    if (out == null) {
                        out = new LinkedHashSet<>();
                    }
                    out.addAll(sub);
                }
            }
            return out != null ? out : Set.of();
        }
        return Set.of();
    }

    private ModalKind valueKindOf(Type type) {
        if (type == null || type == Type.ERROR || type == Type.NOTHING) {
            return ModalKind.NEVER;
        }
        if (Type.isCoreScalar(type) || type == Type.NULL || type instanceof Type.FlagSet) {
            return ModalKind.ALWAYS;
        }
        if (type instanceof TypeVar tv) {
            return ModalKind.dependingOn(Set.of(tv));
        }
        if (type instanceof Type.Union u) {
            ModalKind kind = ModalKind.ALWAYS;
            for (Type member : u.members()) {
                kind = kind.meet(valueKindOf(member));
                if (kind.isNever()) {
                    break;
                }
            }
            return kind;
        }
        if (type instanceof TupleType tup) {
            ModalKind kind = ModalKind.ALWAYS;
            for (TupleElem elem : tup.elements()) {
                if (elem.spread()) {
                    if (elem.type() instanceof TypeVar tv) {
                        kind = kind.meet(ModalKind.dependingOn(Set.of(tv)));
                    } else {
                        return ModalKind.NEVER;
                    }
                } else {
                    kind = kind.meet(valueKindOf(elem.type()));
                }
                if (kind.isNever()) {
                    return ModalKind.NEVER;
                }
            }
            return kind;
        }
        if (type instanceof JavaInstanceType ji) {
            Class<?> cls = ji.type();
            if (!Range.class.isAssignableFrom(cls)) {
                return ModalKind.NEVER;
            }
            if (cls == IntRange.class
                    || cls == LongRange.class
                    || cls == CharRange.class
                    || cls == DoubleRange.class
                    || cls == EnumRange.class) {
                return ModalKind.ALWAYS;
            }
            if (ji.typeArguments().isEmpty()) {
                return ModalKind.NEVER;
            }
            ModalKind kind = ModalKind.ALWAYS;
            for (Type arg : ji.typeArguments()) {
                kind = kind.meet(valueKindOf(arg));
                if (kind.isNever()) {
                    break;
                }
            }
            return kind;
        }
        if (type instanceof InstanceType inst) {
            if (inst.descriptor().kind == ClassShape.Kind.ENUM) {
                return ModalKind.ALWAYS;
            }
            if (inst.descriptor().kind == ClassShape.Kind.VALUE_CLASS) {
                return instantiateValue(valueNodeKind(inst.descriptor()), types.instanceEnv(inst));
            }
        }
        return ModalKind.NEVER;
    }

    private ModalKind instantiateValue(ModalKind kind, Map<TypeVar, Type> env) {
        if (kind.isNever() || kind.deps().isEmpty()) {
            return kind;
        }
        ModalKind result = ModalKind.ALWAYS;
        for (TypeVar dep : kind.deps()) {
            Type arg = env.get(dep);
            result =
                    result.meet(
                            arg != null ? valueKindOf(arg) : ModalKind.dependingOn(Set.of(dep)));
            if (result.isNever()) {
                break;
            }
        }
        return result;
    }

    private ModalKind valueNodeKind(TypeDescriptor node) {
        ModalKind cached = valueNodeKinds.get(node);
        if (cached != null) {
            return cached;
        }
        if (!isSingleEvalTopLevelRecord(node)) {
            if (caching) {
                valueNodeKinds.put(node, ModalKind.NEVER);
            }
            return ModalKind.NEVER;
        }
        if (valueInProgress.contains(node)) {
            valueAssumed = true;
            return ModalKind.ALWAYS;
        }
        boolean outerAssumed = valueAssumed;
        valueAssumed = false;
        valueInProgress.add(node);
        ModalKind kind = ModalKind.ALWAYS;
        try {
            for (TypeDescriptor.Member member : node.members.values()) {
                if (member.isMethod() || member.hasFunction) {
                    if (member.isMethod()
                            && node.kind != ClassShape.Kind.VALUE_CLASS
                            && hasMutMethod(node, member)) {
                        kind = ModalKind.NEVER;
                        break;
                    }
                    continue;
                }
                Type mt = types.memberType(node, member);
                kind = mt == Type.ERROR ? ModalKind.NEVER : kind.meet(valueKindOf(mt));
                if (kind.isNever()) {
                    break;
                }
            }
        } finally {
            valueInProgress.remove(node);
        }
        if (caching && (!valueAssumed || valueInProgress.isEmpty())) {
            valueNodeKinds.put(node, kind);
        }
        valueAssumed = outerAssumed || (valueAssumed && !valueInProgress.isEmpty());
        return kind;
    }

    private boolean isSingleEvalTopLevelRecord(TypeDescriptor node) {
        return node.kind == ClassShape.Kind.VALUE_CLASS
                && node.staticTopLevel
                && !types.capturesEnclosing(node)
                && node.fileScope;
    }

    // ---------------------------------------------------------------- BIP043 Send / Sync

    /**
     * Whether values of {@code type} are {@code Send} (safe to transfer ownership across threads;
     * {@code Axis.PORTABILITY}, verified in {@code formal/BabbleFormal/ModalKind.lean}).
     */
    public boolean isSend(Type type) {
        return sendKindOf(type).crossesUnconditionally(Axis.PORTABILITY);
    }

    /**
     * Whether values of {@code type} are inherently {@code Sync} (safe to access concurrently
     * across threads via shared references; {@code Axis.CONTENTION && Axis.PORTABILITY}).
     */
    public boolean isSync(Type type) {
        return syncKindOf(type).crossesUnconditionally(Axis.CONTENTION);
    }

    /**
     * Capability-qualified {@code Sync} check ({@code BIP053} + {@code BIP044} §7.2): a {@code
     * const shared} or {@code const unique} reference to any {@code Send} type is {@code Sync}
     * (verified by {@code BabbleFormal.const_shared_send_is_sync}).
     */
    public boolean isQualSync(Type type, org.babblelang.analysis.model.Capability cap) {
        if (cap != null && cap.guaranteesDeepImmutability()) {
            return isSend(type);
        }
        return isSync(type);
    }

    /**
     * Returns the first field name of {@code node} that violates {@code Send} (or {@code null} if
     * all fields are {@code Send}), assuming that {@code view}, unless null, is {@code Send}.
     */
    public String firstNonSendField(TypeDescriptor node, Type view) {
        ModalKind assumption = view == null ? ModalKind.ALWAYS : sendKindOf(view);
        for (TypeDescriptor.Member member : node.members.values()) {
            if (member.isMethod() || member.hasFunction) {
                continue;
            }
            Type mt = types.memberType(node, member);
            if (mt == Type.ERROR || !sendKindOf(mt).crossesWhenever(assumption)) {
                return member.name;
            }
        }
        for (CallableParam p : types.keptParameters(node)) {
            if (!sendKindOf(p.type()).crossesWhenever(assumption)) {
                return p.name();
            }
        }
        return null;
    }

    /**
     * Returns the first field or mut-method name of {@code node} that violates {@code Sync} (or
     * {@code null} if {@code node} satisfies {@code Sync}), assuming that {@code view}, unless
     * null, is {@code Sync}.
     */
    public String firstNonSyncMember(TypeDescriptor node, Type view) {
        ModalKind assumption = view == null ? ModalKind.ALWAYS : syncKindOf(view);
        for (TypeDescriptor.Member member : node.members.values()) {
            if (member.isMethod() || member.hasFunction) {
                if (member.isMethod()
                        && node.kind != ClassShape.Kind.VALUE_CLASS
                        && hasUnsafeMutMethod(node, member)) {
                    return member.name;
                }
                continue;
            }
            if (member.isMutable()) {
                return member.name;
            }
            Type mt = types.memberType(node, member);
            if (mt == Type.ERROR) {
                return member.name;
            }
            boolean mutField = member.capability != null && member.capability.isMut();
            ModalKind kind = mutField ? syncKindOf(mt) : sendKindOf(mt);
            if (!kind.crossesWhenever(assumption)) {
                return member.name;
            }
        }
        for (CallableParam p : types.keptParameters(node)) {
            ModalKind kind =
                    p.capability().guaranteesDeepImmutability()
                            ? sendKindOf(p.type())
                            : syncKindOf(p.type());
            if (!kind.crossesWhenever(assumption)) {
                return p.name();
            }
        }
        return null;
    }

    /**
     * Whether an instance of {@code type} is {@code Send} for all type arguments that make {@code
     * view}, a supertype its values are passed as, {@code Send}.
     */
    public boolean isSendWhenever(Type type, Type view) {
        return sendKindOf(type).crossesWhenever(sendKindOf(view));
    }

    /** As {@link #isSendWhenever}, for {@code Sync}. */
    public boolean isSyncWhenever(Type type, Type view) {
        return syncKindOf(type).crossesWhenever(syncKindOf(view));
    }

    private ModalKind sendKindOf(Type type) {
        if (type == null
                || type == Type.ERROR
                || type == Type.NOTHING
                || Type.isCoreScalar(type)
                || type == Type.NULL
                || type == Type.SEND
                || type == Type.SYNC) {
            return ModalKind.ALWAYS;
        }
        if (type instanceof TypeVar tv) {
            Type bound = tv.bound();
            if (bound != null
                    && bound != Type.ANY
                    && sendKindOf(bound).crossesUnconditionally(Axis.PORTABILITY)) {
                return ModalKind.ALWAYS;
            }
            return ModalKind.dependingOn(Set.of(tv));
        }
        if (type instanceof Type.Array arr) {
            return sendKindOf(arr.element());
        }
        if (type instanceof Type.Slice sl) {
            return sendKindOf(sl.element());
        }
        if (type instanceof Type.Tensor || type instanceof Type.FlagSet) {
            return ModalKind.ALWAYS;
        }
        if (type instanceof Type.Union u) {
            ModalKind kind = ModalKind.ALWAYS;
            for (Type member : u.members()) {
                kind = kind.meet(sendKindOf(member));
                if (kind.isNever()) {
                    return ModalKind.NEVER;
                }
            }
            return kind;
        }
        if (type instanceof IntersectionType inter) {
            for (Type member : inter.members()) {
                if (sendKindOf(member).crossesUnconditionally(Axis.PORTABILITY)) {
                    return ModalKind.ALWAYS;
                }
            }
            return ModalKind.NEVER;
        }
        if (type instanceof TupleType tup) {
            ModalKind kind = ModalKind.ALWAYS;
            for (TupleElem elem : tup.elements()) {
                if (elem.spread()) {
                    if (elem.type() instanceof TypeVar tv) {
                        kind = kind.meet(sendKindOf(tv));
                    } else {
                        return ModalKind.NEVER;
                    }
                } else {
                    kind = kind.meet(sendKindOf(elem.type()));
                }
                if (kind.isNever()) {
                    return ModalKind.NEVER;
                }
            }
            return kind;
        }
        if (type instanceof FunctionType fn) {
            return fn.effects().isThreadsafe() ? ModalKind.ALWAYS : ModalKind.NEVER;
        }
        if (type instanceof Type.Overloaded ov) {
            for (FunctionType alt : ov.alternatives()) {
                if (!alt.effects().isThreadsafe()) {
                    return ModalKind.NEVER;
                }
            }
            return ov.alternatives().isEmpty() ? ModalKind.NEVER : ModalKind.ALWAYS;
        }
        if (type instanceof Type.ClassValue cv) {
            return types.capturesEnclosing(cv.descriptor()) ? ModalKind.NEVER : ModalKind.ALWAYS;
        }
        if (type instanceof Type.JavaClassValue
                || type instanceof Type.JavaPackage
                || type instanceof Type.Module) {
            return ModalKind.ALWAYS;
        }
        if (type instanceof JavaInstanceType ji) {
            Class<?> cls = ji.type();
            if (!types.isJavaClassSend(cls)
                    || (cls.getTypeParameters().length > 0 && ji.typeArguments().isEmpty())) {
                return ModalKind.NEVER;
            }
            ModalKind kind = ModalKind.ALWAYS;
            for (Type ta : ji.typeArguments()) {
                kind = kind.meet(sendKindOf(ta));
                if (kind.isNever()) {
                    return ModalKind.NEVER;
                }
            }
            return kind;
        }
        if (type instanceof InstanceType inst) {
            ClassShape.Kind kind = inst.descriptor().kind;
            if (kind == ClassShape.Kind.ENUM) {
                return ModalKind.ALWAYS;
            }
            if (kind == ClassShape.Kind.INTERFACE) {
                if (inst.descriptor().openCollectionSpec != null) {
                    return sendKindOf(
                            new JavaInstanceType(
                                    inst.descriptor().openCollectionSpec.javaInterface,
                                    inst.typeArguments(),
                                    inst.typeArgCapabilities()));
                }
                if (inst.descriptor().requiresSendTransitive()) {
                    return ModalKind.ALWAYS;
                }
                return inst.descriptor().isSealed
                        ? sealedInterfaceSendKind(inst.descriptor())
                        : ModalKind.NEVER;
            }
            if (kind == ClassShape.Kind.VALUE_CLASS || kind == ClassShape.Kind.CLASS) {
                return instantiateSend(sendNodeKind(inst.descriptor()), types.instanceEnv(inst));
            }
        }
        return ModalKind.NEVER;
    }

    private ModalKind instantiateSend(ModalKind kind, Map<TypeVar, Type> env) {
        if (kind.isNever() || kind.deps().isEmpty()) {
            return kind;
        }
        ModalKind result = ModalKind.ALWAYS;
        for (TypeVar dep : kind.deps()) {
            Type arg = env.get(dep);
            result =
                    result.meet(arg != null ? sendKindOf(arg) : ModalKind.dependingOn(Set.of(dep)));
            if (result.isNever()) {
                return ModalKind.NEVER;
            }
        }
        return result;
    }

    private ModalKind sealedInterfaceSendKind(TypeDescriptor node) {
        if (!node.isSealed || node.permittedSubtypes.isEmpty() || !node.typeParameters.isEmpty()) {
            return ModalKind.NEVER;
        }
        ModalKind cached = sendNodeKinds.get(node);
        if (cached != null) {
            return cached;
        }
        if (sendInProgress.contains(node)) {
            sendAssumed = true;
            return ModalKind.ALWAYS;
        }
        boolean outerAssumed = sendAssumed;
        sendAssumed = false;
        sendInProgress.add(node);
        ModalKind kind = ModalKind.ALWAYS;
        try {
            for (TypeDescriptor sub : node.permittedSubtypes) {
                if (!sub.typeParameters.isEmpty()) {
                    kind = ModalKind.NEVER;
                    break;
                }
                ModalKind subKind =
                        sub.kind == ClassShape.Kind.ENUM
                                ? ModalKind.ALWAYS
                                : (sub.kind == ClassShape.Kind.INTERFACE
                                        ? sealedInterfaceSendKind(sub)
                                        : sendNodeKind(sub));
                kind = kind.meet(subKind);
                if (kind.isNever() || !kind.deps().isEmpty() || !kind.strictDeps().isEmpty()) {
                    kind = ModalKind.NEVER;
                    break;
                }
            }
        } finally {
            sendInProgress.remove(node);
        }
        if (caching && (!sendAssumed || sendInProgress.isEmpty())) {
            sendNodeKinds.put(node, kind);
        }
        sendAssumed = outerAssumed || (sendAssumed && !sendInProgress.isEmpty());
        return kind;
    }

    private ModalKind sendNodeKind(TypeDescriptor node) {
        ModalKind cached = sendNodeKinds.get(node);
        if (cached != null) {
            return cached;
        }
        if (types.capturesEnclosing(node) && !types.capturesOnlyBorrowedMethodThis(node)) {
            if (caching) {
                sendNodeKinds.put(node, ModalKind.NEVER);
            }
            return ModalKind.NEVER;
        }
        if (sendInProgress.contains(node)) {
            sendAssumed = true;
            return ModalKind.ALWAYS;
        }
        boolean outerAssumed = sendAssumed;
        sendAssumed = false;
        sendInProgress.add(node);
        ModalKind kind = ModalKind.ALWAYS;
        try {
            for (TypeDescriptor.Member member : node.members.values()) {
                if (member.isMethod() || member.hasFunction) {
                    continue;
                }
                Type mt = types.memberType(node, member);
                kind = mt == Type.ERROR ? ModalKind.NEVER : kind.meet(sendKindOf(mt));
                if (kind.isNever()) {
                    break;
                }
            }
            if (!kind.isNever()) {
                for (CallableParam p : types.keptParameters(node)) {
                    kind = kind.meet(sendKindOf(p.type()));
                }
            }
        } finally {
            sendInProgress.remove(node);
        }
        if (caching && (!sendAssumed || sendInProgress.isEmpty())) {
            sendNodeKinds.put(node, kind);
        }
        sendAssumed = outerAssumed || (sendAssumed && !sendInProgress.isEmpty());
        return kind;
    }

    private ModalKind syncKindOf(Type type) {
        if (type == null
                || type == Type.ERROR
                || type == Type.NOTHING
                || Type.isCoreScalar(type)
                || type == Type.NULL
                || type == Type.SYNC) {
            return ModalKind.ALWAYS;
        }
        if (type == Type.SEND) {
            return ModalKind.NEVER;
        }
        if (type instanceof TypeVar tv) {
            Type bound = tv.bound();
            if (bound != null
                    && bound != Type.ANY
                    && syncKindOf(bound).crossesUnconditionally(Axis.CONTENTION)) {
                return ModalKind.ALWAYS;
            }
            return ModalKind.dependingOn(Set.of(tv));
        }
        if (type instanceof Type.Array || type instanceof Type.Slice) {
            return ModalKind.NEVER;
        }
        if (type instanceof Type.Tensor || type instanceof Type.FlagSet) {
            return ModalKind.ALWAYS;
        }
        if (type instanceof Type.Union u) {
            ModalKind kind = ModalKind.ALWAYS;
            for (Type member : u.members()) {
                kind = kind.meet(syncKindOf(member));
                if (kind.isNever()) {
                    return ModalKind.NEVER;
                }
            }
            return kind;
        }
        if (type instanceof IntersectionType inter) {
            for (Type member : inter.members()) {
                if (syncKindOf(member).crossesUnconditionally(Axis.CONTENTION)) {
                    return ModalKind.ALWAYS;
                }
            }
            return ModalKind.NEVER;
        }
        if (type instanceof TupleType tup) {
            ModalKind kind = ModalKind.ALWAYS;
            for (TupleElem elem : tup.elements()) {
                if (elem.spread()) {
                    if (elem.type() instanceof TypeVar tv) {
                        kind = kind.meet(syncKindOf(tv));
                    } else {
                        return ModalKind.NEVER;
                    }
                } else {
                    kind = kind.meet(syncKindOf(elem.type()));
                }
                if (kind.isNever()) {
                    return ModalKind.NEVER;
                }
            }
            return kind;
        }
        if (type instanceof FunctionType fn) {
            return fn.effects().isThreadsafe() ? ModalKind.ALWAYS : ModalKind.NEVER;
        }
        if (type instanceof Type.Overloaded ov) {
            for (FunctionType alt : ov.alternatives()) {
                if (!alt.effects().isThreadsafe()) {
                    return ModalKind.NEVER;
                }
            }
            return ov.alternatives().isEmpty() ? ModalKind.NEVER : ModalKind.ALWAYS;
        }
        if (type instanceof Type.ClassValue cv) {
            return types.capturesEnclosing(cv.descriptor()) ? ModalKind.NEVER : ModalKind.ALWAYS;
        }
        if (type instanceof Type.JavaClassValue
                || type instanceof Type.JavaPackage
                || type instanceof Type.Module) {
            return ModalKind.ALWAYS;
        }
        if (type instanceof JavaInstanceType ji) {
            Class<?> cls = ji.type();
            if (!types.isJavaClassSync(cls)
                    || (cls.getTypeParameters().length > 0 && ji.typeArguments().isEmpty())) {
                return ModalKind.NEVER;
            }
            ModalKind kind = ModalKind.ALWAYS;
            for (int i = 0; i < ji.typeArguments().size(); i++) {
                org.babblelang.analysis.model.Capability cap = ji.typeArgCapability(i);
                ModalKind argKind =
                        cap.guaranteesDeepImmutability()
                                ? sendKindOf(ji.typeArguments().get(i))
                                : syncKindOf(ji.typeArguments().get(i));
                kind = kind.meet(argKind);
                if (kind.isNever()) {
                    return ModalKind.NEVER;
                }
            }
            return kind;
        }
        if (type instanceof InstanceType inst) {
            ClassShape.Kind kind = inst.descriptor().kind;
            if (kind == ClassShape.Kind.ENUM) {
                return ModalKind.ALWAYS;
            }
            if (kind == ClassShape.Kind.INTERFACE) {
                if (inst.descriptor().openCollectionSpec != null) {
                    return syncKindOf(
                            new JavaInstanceType(
                                    inst.descriptor().openCollectionSpec.javaInterface,
                                    inst.typeArguments(),
                                    inst.typeArgCapabilities()));
                }
                if (inst.descriptor().requiresSyncTransitive()) {
                    return ModalKind.ALWAYS;
                }
                return inst.descriptor().isSealed
                        ? sealedInterfaceSyncKind(inst.descriptor())
                        : ModalKind.NEVER;
            }
            if (kind == ClassShape.Kind.VALUE_CLASS || kind == ClassShape.Kind.CLASS) {
                return instantiateSync(
                        syncNodeKind(inst.descriptor()), types.instanceEnv(inst), inst);
            }
        }
        return ModalKind.NEVER;
    }

    private ModalKind sealedInterfaceSyncKind(TypeDescriptor node) {
        if (!node.isSealed || node.permittedSubtypes.isEmpty() || !node.typeParameters.isEmpty()) {
            return ModalKind.NEVER;
        }
        ModalKind cached = syncNodeKinds.get(node);
        if (cached != null) {
            return cached;
        }
        if (syncInProgress.contains(node)) {
            syncAssumed = true;
            return ModalKind.ALWAYS;
        }
        boolean outerAssumed = syncAssumed;
        syncAssumed = false;
        syncInProgress.add(node);
        ModalKind kind = ModalKind.ALWAYS;
        try {
            for (TypeDescriptor sub : node.permittedSubtypes) {
                if (!sub.typeParameters.isEmpty()) {
                    kind = ModalKind.NEVER;
                    break;
                }
                ModalKind subKind =
                        sub.kind == ClassShape.Kind.ENUM
                                ? ModalKind.ALWAYS
                                : (sub.kind == ClassShape.Kind.INTERFACE
                                        ? sealedInterfaceSyncKind(sub)
                                        : syncNodeKind(sub));
                kind = kind.meet(subKind);
                if (kind.isNever() || !kind.deps().isEmpty() || !kind.strictDeps().isEmpty()) {
                    kind = ModalKind.NEVER;
                    break;
                }
            }
        } finally {
            syncInProgress.remove(node);
        }
        if (caching && (!syncAssumed || syncInProgress.isEmpty())) {
            syncNodeKinds.put(node, kind);
        }
        syncAssumed = outerAssumed || (syncAssumed && !syncInProgress.isEmpty());
        return kind;
    }

    private ModalKind instantiateSync(ModalKind kind, Map<TypeVar, Type> env, InstanceType inst) {
        if (kind.isNever() || (kind.deps().isEmpty() && kind.strictDeps().isEmpty())) {
            return kind;
        }
        ModalKind result = ModalKind.ALWAYS;
        for (TypeVar dep : kind.strictDeps()) {
            Type arg = env.get(dep);
            result =
                    result.meet(
                            arg != null
                                    ? syncKindOf(arg)
                                    : ModalKind.dependingStrictlyOn(Set.of(dep)));
            if (result.isNever()) {
                return ModalKind.NEVER;
            }
        }
        for (TypeVar dep : kind.deps()) {
            int idx = dep.index();
            Type arg = env.get(dep);
            if (arg == null) {
                result = result.meet(ModalKind.dependingOn(Set.of(dep)));
            } else if (idx >= 0
                    && idx < inst.typeArgCapabilities().size()
                    && inst.typeArgCapability(idx).guaranteesDeepImmutability()) {
                result = result.meet(sendKindOf(arg));
            } else {
                result = result.meet(syncKindOf(arg));
            }
            if (result.isNever()) {
                return ModalKind.NEVER;
            }
        }
        return result;
    }

    private boolean hasUnsafeMutMethod(TypeDescriptor node, TypeDescriptor.Member member) {
        Type mt = types.probeMemberType(node, member);
        if (mt == null) {
            syncAssumed = true;
            return false;
        }
        if (mt instanceof FunctionType tf) {
            return tf.effects().mutThis() && !tf.effects().isThreadsafe();
        }
        if (mt instanceof Type.Overloaded ov) {
            for (FunctionType alt : ov.alternatives()) {
                if (alt.effects().mutThis() && !alt.effects().isThreadsafe()) {
                    return true;
                }
            }
        }
        return false;
    }

    private ModalKind syncNodeKind(TypeDescriptor node) {
        ModalKind cached = syncNodeKinds.get(node);
        if (cached != null) {
            return cached;
        }
        if (types.capturesEnclosing(node)) {
            if (caching) {
                syncNodeKinds.put(node, ModalKind.NEVER);
            }
            return ModalKind.NEVER;
        }
        if (syncInProgress.contains(node)) {
            syncAssumed = true;
            return ModalKind.ALWAYS;
        }
        boolean outerAssumed = syncAssumed;
        syncAssumed = false;
        syncInProgress.add(node);
        ModalKind kind = ModalKind.ALWAYS;
        try {
            for (TypeDescriptor.Member member : node.members.values()) {
                if (member.isMethod() || member.hasFunction) {
                    if (member.isMethod()
                            && node.kind != ClassShape.Kind.VALUE_CLASS
                            && hasUnsafeMutMethod(node, member)) {
                        kind = ModalKind.NEVER;
                        break;
                    }
                    continue;
                }
                if (member.isMutable()) {
                    kind = ModalKind.NEVER;
                    break;
                }
                Type mt = types.memberType(node, member);
                if (mt == Type.ERROR) {
                    kind = ModalKind.NEVER;
                    break;
                }
                if (member.capability != null && member.capability.isMut()) {
                    ModalKind mk = syncKindOf(mt);
                    if (mk.isNever()) {
                        kind = ModalKind.NEVER;
                    } else if (!mk.deps().isEmpty() || !mk.strictDeps().isEmpty()) {
                        Set<TypeVar> strict = new LinkedHashSet<>(mk.deps());
                        strict.addAll(mk.strictDeps());
                        kind = kind.meet(ModalKind.dependingStrictlyOn(strict));
                    }
                } else {
                    // `def` field with stored `const shared` capability (BIP053): Sync iff type is
                    // Send!
                    ModalKind mk = sendKindOf(mt);
                    if (mk.isNever()) {
                        kind = ModalKind.NEVER;
                    } else if (!mk.deps().isEmpty() || !mk.strictDeps().isEmpty()) {
                        Set<TypeVar> deps = new LinkedHashSet<>(mk.deps());
                        deps.addAll(mk.strictDeps());
                        kind = kind.meet(ModalKind.dependingOn(deps));
                    }
                }
                if (kind.isNever()) {
                    break;
                }
            }
            if (!kind.isNever()) {
                for (CallableParam p : types.keptParameters(node)) {
                    kind =
                            kind.meet(
                                    p.capability().guaranteesDeepImmutability()
                                            ? sendKindOf(p.type())
                                            : syncKindOf(p.type()));
                }
            }
        } finally {
            syncInProgress.remove(node);
        }
        if (caching && (!syncAssumed || syncInProgress.isEmpty())) {
            syncNodeKinds.put(node, kind);
        }
        syncAssumed = outerAssumed || (syncAssumed && !syncInProgress.isEmpty());
        return kind;
    }
}
