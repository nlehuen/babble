package org.babblelang.analysis.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.babblelang.common.ClassShape;

/**
 * AST-free nominal descriptor of a Babble class, record, object, or interface ({@code BIP053}
 * §6.4).
 *
 * <p>Owned by {@code org.babblelang.analysis.model} so {@link Type}, {@code
 * org.babblelang.analysis.typed}, and all downstream passes consume type metadata with zero
 * transitive dependency on ANTLR or front-end AST nodes. Front-end AST pointers live on the
 * wrapping {@code org.babblelang.analysis.TypeNode}.
 */
public final class TypeDescriptor {
    /** Parameters of the primary constructor that are not fields but that a method names. */
    public Set<String> keptParams = Set.of();

    public static final class Member {
        public final String name;
        public int flags;
        public final int index;
        public boolean hasFunction;
        public boolean isOverload;
        public boolean exactOverload;
        public Capability capability = Capability.CONST_SHARED;
        public CoreCollectionSpec defaultCollectionKind;

        public Member(String name, int flags, int index, boolean hasFunction, boolean isOverload) {
            this.name = name;
            this.flags = flags;
            this.index = index;
            this.hasFunction = hasFunction;
            this.isOverload = isOverload;
        }

        public void demoteSamField() {
            this.flags &= ~ClassShape.METHOD;
            this.hasFunction = false;
            this.isOverload = false;
            this.exactOverload = false;
        }

        public boolean isMethod() {
            return (flags & ClassShape.METHOD) != 0;
        }

        public boolean isPrivate() {
            return (flags & ClassShape.PRIVATE) != 0;
        }

        public boolean isMutable() {
            return (flags & ClassShape.MUTABLE) != 0;
        }
    }

    /**
     * AST-free constructor metadata for a class or record ({@code BIP040}): either the primary
     * header constructor or an explicit/secondary parameterized {@code init} constructor.
     */
    public static final class Constructor {
        public final int index;
        public final boolean isPrimary;
        public final boolean isPrivate;
        public final List<String> parameters;
        public final List<Integer> parameterMembers;
        public final int requiredParameters;
        public final int keywordOnlyStart;
        public final int restIndex;
        public final String[] paramTypes;
        public int delegateIndex = -1;
        public int delegateStmtIndex = -1;
        public boolean allDefFieldsFinalSafe = true;

        public Constructor(
                int index,
                boolean isPrimary,
                boolean isPrivate,
                List<String> parameters,
                List<Integer> parameterMembers,
                int requiredParameters,
                int keywordOnlyStart,
                int restIndex) {
            this.index = index;
            this.isPrimary = isPrimary;
            this.isPrivate = isPrivate;
            this.parameters = List.copyOf(parameters);
            this.parameterMembers = List.copyOf(parameterMembers);
            this.requiredParameters = requiredParameters;
            this.keywordOnlyStart = keywordOnlyStart;
            this.restIndex = restIndex;
            this.paramTypes = new String[this.parameters.size()];
        }
    }

    /**
     * Per-constructor direct fast-factory / {@code <init>} metadata preserved across {@code
     * detachAst()} for cross-module {@code DirectNew} dispatch ({@code BIP014-I4}, {@code
     * BIP065-I3}).
     */
    public record FastCtor(
            int index,
            PrimitiveKind[] paramKinds,
            int optionalBits,
            boolean plain,
            String[] paramJvmDescriptors,
            boolean valueType,
            boolean directJvmInit,
            boolean singletonBabbleClass) {
        public FastCtor {
            paramKinds = paramKinds != null ? paramKinds.clone() : new PrimitiveKind[0];
            paramJvmDescriptors =
                    paramJvmDescriptors != null
                            ? paramJvmDescriptors.clone()
                            : NominalRefTypes.defaultRefDescs(paramKinds);
        }

        public FastCtor(
                int index,
                PrimitiveKind[] paramKinds,
                int optionalBits,
                boolean plain,
                String[] paramJvmDescriptors) {
            this(index, paramKinds, optionalBits, plain, paramJvmDescriptors, true, false, false);
        }

        public FastCtor(int index, PrimitiveKind[] paramKinds, int optionalBits, boolean plain) {
            this(
                    index,
                    paramKinds,
                    optionalBits,
                    plain,
                    NominalRefTypes.defaultRefDescs(paramKinds),
                    true,
                    false,
                    false);
        }

        public String paramJvmDescriptor(int i) {
            if (paramJvmDescriptors != null
                    && i >= 0
                    && i < paramJvmDescriptors.length
                    && paramJvmDescriptors[i] != null) {
                return paramJvmDescriptors[i];
            }
            return i >= 0 && i < paramKinds.length
                    ? NominalRefTypes.primitiveDesc(paramKinds[i])
                    : NominalRefTypes.OBJECT_DESC;
        }
    }

    /**
     * Compile-time value-order classification for a value-backed {@code enum of T} ({@code
     * BIP056-D7}).
     */
    public enum ValueOrder {
        NONE,
        STRICTLY_INCREASING,
        STRICTLY_DECREASING,
        DISTINCT_UNORDERED
    }

    /**
     * Metadata for one canonical constant of a Babble {@code enum} ({@code BIP056-D11}).
     *
     * @param name canonical declared identifier
     * @param ordinal 0-based canonical declaration index
     * @param constScalarValue compile-time literal backing value (or {@code null} when symbolic or
     *     non-literal)
     * @param constScalarKind primitive kind of {@code constScalarValue} (or {@link
     *     PrimitiveKind#NONE})
     * @param hasConstNull {@code true} when {@code constScalarValue == null} represents a literal
     *     {@code null} backing value (e.g. {@code enum of int?})
     */
    public record EnumConstant(
            String name,
            int ordinal,
            Object constScalarValue,
            PrimitiveKind constScalarKind,
            boolean hasConstNull) {
        public EnumConstant {
            constScalarKind = constScalarKind != null ? constScalarKind : PrimitiveKind.NONE;
        }

        public boolean hasConstValue() {
            return constScalarValue != null || hasConstNull;
        }
    }

    /**
     * AST-free default method provider metadata: {@code owner} is either a {@link TypeDescriptor}
     * (Babble interface) or a {@link Class} (Java interface).
     */
    public record DefaultProvider(
            Object owner,
            String name,
            boolean hasFunction,
            int minParams,
            int maxParams,
            int line,
            boolean isOverload) {}

    private static final AtomicLong IDS = new AtomicLong();

    /** An id unique within the JVM, for a type of a script that is not a module. */
    public static String nextId() {
        return "T" + IDS.incrementAndGet();
    }

    /**
     * The nominal type id: in a module, {@code lib/vec3.ba#Vec3}; elsewhere, unique within the JVM.
     */
    public final String id;

    public final ClassShape.Kind kind;
    public final String name;
    public final List<String> typeParameters;

    /** Owner of the rigid type arguments of a raw {@code is} test or {@code as} cast. */
    public final SymbolId rawTypeArgOwner;

    public final Map<String, Member> members = new LinkedHashMap<>();
    public final Map<String, Member> statics = new LinkedHashMap<>();
    public final List<String> parameters = new ArrayList<>();
    public final List<Integer> parameterMembers = new ArrayList<>();
    public int requiredParameters = 0;
    public int keywordOnlyStart = -1;

    /** Constructors of this class or record ({@code BIP040}). */
    public final List<Constructor> constructors = new ArrayList<>();

    /** Field names declared without an inline {@code = expr} initializer ({@code BIP040-D6}). */
    public final Set<String> uninitializedFields = new LinkedHashSet<>();

    /**
     * Algebraic dimension invariants declared via {@code where ...} on a {@code record}, {@code
     * class}, or {@code interface} ({@code BIP079-D2}).
     */
    public final List<TensorShape.DimConstraint> dimConstraints = new ArrayList<>();

    /** Resolved parents: {@link TypeDescriptor} interfaces or Java interface {@link Class}es. */
    public final List<Object> parents = new ArrayList<>();

    /**
     * Non-null when this descriptor IS one of the six canonical open collection interfaces in
     * {@code std/internal/open_collections} ({@code BIP106-D2}).
     */
    public OpenCollectionSpec openCollectionSpec;

    /** Open collection specs directly implemented or extended by this type ({@code BIP106-D2}). */
    public final Set<OpenCollectionSpec> directOpenSpecs = new LinkedHashSet<>();

    /**
     * Per-open-collection list of omitted changing members ({@code BIP106-D4}); empty for a fully
     * mutable implementation.
     */
    public final Map<OpenCollectionSpec, List<String>> missingOpenWriteMembersMap =
            new LinkedHashMap<>();

    /** All open collection specs implemented or extended by this type, including parent specs. */
    public Set<OpenCollectionSpec> allOpenCollectionSpecs() {
        Set<OpenCollectionSpec> out = new LinkedHashSet<>();
        collectOpenCollectionSpecs(out, Collections.newSetFromMap(new IdentityHashMap<>()));
        return out;
    }

    private void collectOpenCollectionSpecs(Set<OpenCollectionSpec> out, Set<TypeDescriptor> seen) {
        if (!seen.add(this)) {
            return;
        }
        if (openCollectionSpec != null) {
            addSpecWithParents(out, openCollectionSpec);
        }
        for (OpenCollectionSpec s : directOpenSpecs) {
            addSpecWithParents(out, s);
        }
        for (Object p : parents) {
            if (p instanceof TypeDescriptor pd) {
                pd.collectOpenCollectionSpecs(out, seen);
            }
        }
    }

    private static void addSpecWithParents(Set<OpenCollectionSpec> out, OpenCollectionSpec spec) {
        for (OpenCollectionSpec cur = spec; cur != null; cur = cur.parentSpec()) {
            out.add(cur);
        }
    }

    /**
     * Returns the omitted required changing members when viewing this type as {@code targetSpec},
     * or {@code null}/{@code List.of()} when all changing members are implemented ({@code
     * BIP106-D4}).
     */
    public List<String> missingOpenWriteMembers(OpenCollectionSpec targetSpec) {
        if (targetSpec == null || missingOpenWriteMembersMap.isEmpty()) {
            return List.of();
        }
        List<String> direct = missingOpenWriteMembersMap.get(targetSpec);
        if (direct != null && !direct.isEmpty()) {
            return direct;
        }
        for (Map.Entry<OpenCollectionSpec, List<String>> e :
                missingOpenWriteMembersMap.entrySet()) {
            if (e.getKey().isSubSpecOf(targetSpec) && !e.getValue().isEmpty()) {
                return e.getValue();
            }
        }
        return List.of();
    }

    /**
     * Whether this interface is a same-module closed {@code sealed interface} ({@code BIP099-D1}).
     */
    public boolean isSealed;

    /** Module key (or source identity) where this type was declared ({@code BIP099-D1}). */
    public String declaringModuleKey;

    /**
     * Direct same-module subtypes of a {@code sealed interface}, in declaration order ({@code
     * BIP099-D1}); preserved across {@code detachAst()} for cross-module exhaustiveness.
     */
    public final List<TypeDescriptor> permittedSubtypes = new ArrayList<>();

    /**
     * Erased {@code Send}/{@code Sync} marker obligations declared via {@code extends}/{@code
     * implements} ({@code BIP043-D2}).
     */
    public boolean requiresSend;

    public boolean requiresSync;

    public boolean requiresSendTransitive() {
        return requiresSendTransitive(
                java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>()));
    }

    private boolean requiresSendTransitive(Set<TypeDescriptor> seen) {
        if (!seen.add(this)) {
            return false;
        }
        if (requiresSend || requiresSync) {
            return true;
        }
        for (Object p : parents) {
            if (p instanceof TypeDescriptor pd && pd.requiresSendTransitive(seen)) {
                return true;
            }
        }
        return false;
    }

    public boolean requiresSyncTransitive() {
        return requiresSyncTransitive(
                java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>()));
    }

    private boolean requiresSyncTransitive(Set<TypeDescriptor> seen) {
        if (!seen.add(this)) {
            return false;
        }
        if (requiresSync) {
            return true;
        }
        for (Object p : parents) {
            if (p instanceof TypeDescriptor pd && pd.requiresSyncTransitive(seen)) {
                return true;
            }
        }
        return false;
    }

    /** For interfaces: the defaults it provides, its own and inherited ones. */
    public Map<String, DefaultProvider> defaults;

    /** The declared types of members and statics, by name, as Types descriptors. */
    public final Map<String, String> memberTypes = new LinkedHashMap<>();

    public final Map<String, String> staticTypes = new LinkedHashMap<>();

    /**
     * Converged lowering facts preserved across {@code detachAst()} for cross-module direct
     * dispatch ({@code BIP014-I4}).
     */
    public boolean fastRecord;

    public boolean singletonBabbleClass;

    /**
     * An enum whose static members, method closures or static block depend on per-evaluation state:
     * each evaluation of a compiled script builds its own {@code BabbleClass} for it, which code
     * resolves through the current {@code ScriptRuntime} ({@code SingletonClassAnalyzer}).
     */
    public boolean enumPerEval;

    /**
     * An {@link #enumPerEval} enum whose backing value initializers depend on per-evaluation state:
     * each evaluation computes its own backing values.
     */
    public boolean enumPerEvalValues;

    public final Map<Integer, FastCtor> fastCtors = new LinkedHashMap<>();
    public final Map<String, PrimitiveKind> memberKinds = new LinkedHashMap<>();
    public final Map<String, String> memberNominalDescriptors = new LinkedHashMap<>();
    public final Set<String> definiteFields = new LinkedHashSet<>();
    public final Set<String> nonNullFields = new LinkedHashSet<>();
    public final Map<String, LoweringTargets.FunctionSignature> methodSignatures =
            new LinkedHashMap<>();
    public final Map<String, LoweringTargets.FunctionSignature> overloadMethodSignatures =
            new LinkedHashMap<>();
    public final Map<String, String> methodJvmNames = new LinkedHashMap<>();
    public final boolean staticTopLevel;
    public final boolean fileScope;
    public boolean detached;
    public boolean resolving;

    /** Enum metadata ({@code BIP056-D11}), populated iff {@code kind == ClassShape.Kind.ENUM}. */
    public final List<EnumConstant> enumConstants = new ArrayList<>();

    /** Declared alias name -> canonical constant ordinal ({@code BIP056-D4}). */
    public final Map<String, Integer> enumAliases = new LinkedHashMap<>();

    /** Backing type {@code T} for {@code enum of T}, or {@code null} for symbolic enums. */
    public Type enumValueType;

    /** Compile-time value-order monotonicity classification ({@code BIP056-D7}). */
    public ValueOrder enumValueOrder = ValueOrder.NONE;

    /** Whether runtime duplicate-value checking is required during enum initialization. */
    public boolean enumNeedsRuntimeDuplicateCheck;

    public TypeDescriptor(
            String id,
            ClassShape.Kind kind,
            String name,
            List<String> typeParameters,
            boolean staticTopLevel) {
        this(id, kind, name, typeParameters, staticTopLevel, true);
    }

    public TypeDescriptor(
            String id,
            ClassShape.Kind kind,
            String name,
            List<String> typeParameters,
            boolean staticTopLevel,
            boolean fileScope) {
        this.id = id;
        this.kind = kind;
        this.name = name;
        this.typeParameters = typeParameters != null ? List.copyOf(typeParameters) : List.of();
        this.rawTypeArgOwner = new SymbolId("raw " + name);
        this.staticTopLevel = staticTopLevel;
        this.fileScope = fileScope;
    }

    public String id() {
        return id;
    }

    public ClassShape.Kind kind() {
        return kind;
    }

    /** Looks up an instance member on this descriptor or its Babble parent interfaces. */
    public Member findMember(String memberName) {
        Member member = members.get(memberName);
        if (member != null || !isInterface()) {
            return member;
        }
        for (Object parent : parents) {
            if (parent instanceof TypeDescriptor parentNode) {
                member = parentNode.findMember(memberName);
                if (member != null) {
                    return member;
                }
            }
        }
        return null;
    }

    public boolean isInterface() {
        return kind == ClassShape.Kind.INTERFACE;
    }

    public boolean isRecord() {
        return kind == ClassShape.Kind.VALUE_CLASS;
    }

    public boolean isEnum() {
        return kind == ClassShape.Kind.ENUM;
    }

    public boolean hasEnumValue() {
        return isEnum() && enumValueType != null;
    }

    /** Returns the canonical ordinal of a canonical constant or alias name, or {@code -1}. */
    public int enumOrdinal(String constantOrAlias) {
        for (EnumConstant c : enumConstants) {
            if (c.name().equals(constantOrAlias)) {
                return c.ordinal();
            }
        }
        Integer aliasOrd = enumAliases.get(constantOrAlias);
        return aliasOrd != null ? aliasOrd : -1;
    }

    /** Resolves a canonical constant or alias name to its canonical {@link EnumConstant}. */
    public EnumConstant enumConstantByName(String constantOrAlias) {
        int ord = enumOrdinal(constantOrAlias);
        return ord >= 0 && ord < enumConstants.size() ? enumConstants.get(ord) : null;
    }

    public boolean isStaticTopLevel() {
        return detached || staticTopLevel;
    }

    public FastCtor fastCtor(int index) {
        return fastCtors.get(index);
    }

    /** Whether {@code this} is nominally equal to or implements/extends {@code target}. */
    public boolean isSubtypeOf(TypeDescriptor target) {
        if (this == target) {
            return true;
        }
        return isSubtypeDfs(target, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private boolean isSubtypeDfs(TypeDescriptor target, Set<TypeDescriptor> visited) {
        if (!visited.add(this)) {
            return false;
        }
        for (Object parent : parents) {
            if (parent instanceof TypeDescriptor parentDesc) {
                if (parentDesc == target || parentDesc.isSubtypeDfs(target, visited)) {
                    return true;
                }
            }
        }
        return false;
    }

    public ClassShape shape() {
        String[] memberNames = new String[members.size()];
        int[] flags = new int[members.size()];
        String[] memberTypeDescriptors = new String[members.size()];
        for (Member member : members.values()) {
            memberNames[member.index] = member.name;
            flags[member.index] = member.flags;
            memberTypeDescriptors[member.index] = memberTypes.get(member.name);
        }
        String[] staticNames = new String[statics.size()];
        int[] staticFlags = new int[statics.size()];
        String[] staticTypeDescriptors = new String[statics.size()];
        for (Member member : statics.values()) {
            staticNames[member.index] = member.name;
            staticFlags[member.index] = member.flags;
            staticTypeDescriptors[member.index] = staticTypes.get(member.name);
        }
        int kwStart = keywordOnlyStart >= 0 ? keywordOnlyStart : parameters.size();
        ClassShape.ConstructorShape[] ctorShapes = null;
        if (!constructors.isEmpty()) {
            ctorShapes = new ClassShape.ConstructorShape[constructors.size()];
            for (int i = 0; i < constructors.size(); i++) {
                Constructor c = constructors.get(i);
                ctorShapes[i] =
                        new ClassShape.ConstructorShape(
                                c.isPrimary,
                                c.isPrivate,
                                c.parameters.toArray(new String[0]),
                                c.parameterMembers.stream().mapToInt(Integer::intValue).toArray(),
                                c.requiredParameters,
                                c.keywordOnlyStart >= 0 ? c.keywordOnlyStart : c.parameters.size(),
                                c.restIndex,
                                c.paramTypes.clone());
            }
        }
        return new ClassShape(
                kind,
                name,
                memberNames,
                flags,
                parameters.toArray(new String[0]),
                parameterMembers.stream().mapToInt(Integer::intValue).toArray(),
                requiredParameters,
                kwStart,
                staticNames,
                staticFlags,
                id,
                memberTypeDescriptors,
                staticTypeDescriptors,
                ctorShapes);
    }
}
