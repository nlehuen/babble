package org.babblelang.runtime.jvm;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.babblelang.common.CallSite;
import org.babblelang.common.OverloadAltMeta;

/**
 * Runtime representation of a Babble {@code overload (...)} set (BIP021-D9, BIP021-D16).
 *
 * <p>Holds the flattened array of {@link Callable} alternatives along with per-alternative
 * signature metadata so compiled code can reach statically resolved alternatives via {@link
 * #member(int)}, calls through set types can select by signature via {@link #select(String)}, and
 * untyped/reflective calls can fall back to {@link #call(ScriptRuntime, Object[], String[],
 * CallSite)}.
 */
public final class OverloadSet implements Callable {

    private static final Map<Class<?>, String> JAVA_SCALAR_DESCS =
            Map.ofEntries(
                    Map.entry(byte.class, "byte|byte|"),
                    Map.entry(Byte.class, "byte|byte|"),
                    Map.entry(short.class, "short|short|"),
                    Map.entry(Short.class, "short|short|"),
                    Map.entry(int.class, "int|int|"),
                    Map.entry(Integer.class, "int|int|"),
                    Map.entry(long.class, "long|long|"),
                    Map.entry(Long.class, "long|long|"),
                    Map.entry(float.class, "float|float|"),
                    Map.entry(Float.class, "float|float|"),
                    Map.entry(double.class, "double|double|"),
                    Map.entry(Double.class, "double|double|"),
                    Map.entry(boolean.class, "bool|bool|"),
                    Map.entry(Boolean.class, "bool|bool|"),
                    Map.entry(char.class, "char|char|"),
                    Map.entry(Character.class, "char|char|"),
                    Map.entry(String.class, "string|string|"),
                    Map.entry(Object.class, ""));

    private static final Map<Class<?>, Integer> RUNTIME_NUMERIC_RANKS =
            Map.of(
                    Byte.class,
                    0,
                    Short.class,
                    1,
                    Integer.class,
                    2,
                    Long.class,
                    3,
                    Float.class,
                    4,
                    Double.class,
                    5);

    private final Callable[] alternatives;
    private final OverloadAltMeta[] metas;
    private final ConcurrentHashMap<String, Callable> selectionCache = new ConcurrentHashMap<>();

    private OverloadSet(Callable[] alternatives, OverloadAltMeta[] metas) {
        this.alternatives = alternatives;
        this.metas = metas;
    }

    /**
     * Builds an {@link OverloadSet} by flattening any nested {@link OverloadSet} operands and
     * pairing each alternative with its {@link OverloadAltMeta}.
     */
    public static OverloadSet create(
            Object[] operands,
            String[] sigKeys,
            String[] displays,
            int[] minArities,
            int[] maxArities,
            int[] restIndices,
            String[][] paramDescriptors) {
        OverloadAltMeta[] metas = new OverloadAltMeta[sigKeys.length];
        for (int i = 0; i < sigKeys.length; i++) {
            metas[i] =
                    new OverloadAltMeta(
                            sigKeys[i],
                            displays[i],
                            minArities[i],
                            maxArities[i],
                            restIndices[i],
                            paramDescriptors[i]);
        }
        return of(operands, metas);
    }

    /** Convenience overload used by the interpreter and tests when metadata is already bundled. */
    public static OverloadSet of(Object[] operands, OverloadAltMeta[] metas) {
        List<Callable> flatCallables = new ArrayList<>();
        List<OverloadAltMeta> flatMetas = new ArrayList<>();
        int metaIdx = 0;
        for (Object op : operands) {
            if (op instanceof OverloadSet nested) {
                for (int i = 0; i < nested.alternatives.length; i++) {
                    flatCallables.add(nested.alternatives[i]);
                    flatMetas.add(nested.metas[i]);
                    metaIdx++;
                }
            } else {
                flatCallables.add((Callable) op);
                flatMetas.add(metas[metaIdx++]);
            }
        }
        return new OverloadSet(
                flatCallables.toArray(Callable[]::new), flatMetas.toArray(OverloadAltMeta[]::new));
    }

    /** Indexed access to a statically resolved alternative (BIP021-D14, BIP021-D16). */
    public Callable member(int index) {
        return alternatives[index];
    }

    /** Number of flattened alternatives in this overload set. */
    public int size() {
        return alternatives.length;
    }

    /** Returns a copy of this overload set with {@code alternatives[index]} replaced. */
    public OverloadSet withAlternative(int index, Callable replacement) {
        Callable[] copy = Arrays.copyOf(alternatives, alternatives.length);
        copy[index] = replacement;
        return new OverloadSet(copy, metas);
    }

    /**
     * Indexed access from an arbitrary callable target (returns {@code target} directly when a
     * single function satisfies an overload set type per BIP021-D12).
     */
    public static Callable memberOf(Object target, int index) {
        if (target instanceof OverloadSet set) {
            return set.member(index);
        }
        return (Callable) target;
    }

    /**
     * Signature-keyed selection from an arbitrary callable target (returns {@code target} directly
     * when a single function satisfies an overload set type per BIP021-D12).
     */
    public static Callable selectFrom(Object target, String signatureKey) {
        if (target instanceof OverloadSet set) {
            return set.select(signatureKey);
        }
        return (Callable) target;
    }

    /**
     * Returns a new {@link OverloadSet} whose {@link BabbleFunction} alternatives are bound to
     * {@code receiver}.
     */
    public OverloadSet bind(Object receiver) {
        Callable[] bound = new Callable[alternatives.length];
        for (int i = 0; i < alternatives.length; i++) {
            Callable alt = alternatives[i];
            bound[i] = alt instanceof BabbleFunction bf ? new BoundMethod(bf, receiver) : alt;
        }
        return new OverloadSet(bound, metas);
    }

    /** Whether any alternative in this overload set accepts zero arguments. */
    public boolean acceptsZeroArgs() {
        for (OverloadAltMeta m : metas) {
            if (m.minArity == 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * Selects the most specific alternative matching a Java interface method's parameter types, or
     * {@code null} if none matches (used by {@link Faces} for interpreted Java interface proxies).
     */
    public Callable selectForJavaMethod(java.lang.reflect.Method jm) {
        Class<?>[] params = jm.getParameterTypes();
        String[] descs = new String[params.length];
        for (int i = 0; i < params.length; i++) {
            descs[i] = javaClassToDescriptor(params[i]);
        }
        int best = -1;
        for (int i = 0; i < metas.length; i++) {
            OverloadAltMeta m = metas[i];
            boolean matches;
            if (jm.isVarArgs()
                    && m.restIndex == params.length - 1
                    && params[params.length - 1].isArray()) {
                String[] expanded = Arrays.copyOf(descs, params.length);
                expanded[params.length - 1] =
                        javaClassToDescriptor(params[params.length - 1].getComponentType());
                matches = OverloadAltMeta.acceptsDescriptors(m, expanded);
            } else {
                matches = OverloadAltMeta.acceptsDescriptors(m, descs);
            }
            if (matches
                    && (best < 0
                            || OverloadAltMeta.isMoreSpecificMeta(m, metas[best], params.length))) {
                best = i;
            }
        }
        if (best >= 0) {
            return alternatives[best];
        }
        // Erased generic Java interface methods (e.g. `Function.apply(Object)`) present `"any?"`
        // descriptors that are wider than a Babble overload arm's declared parameter type. If a
        // unique alternative matches the arity, select it so its inbound parameter checks run.
        int arityMatch = -1;
        int arityMatches = 0;
        for (int i = 0; i < metas.length; i++) {
            OverloadAltMeta m = metas[i];
            if (params.length >= m.minArity && (m.restIndex >= 0 || params.length <= m.maxArity)) {
                arityMatch = i;
                arityMatches++;
            }
        }
        return arityMatches == 1 ? alternatives[arityMatch] : null;
    }

    private static String javaClassToDescriptor(Class<?> cls) {
        String scalar = JAVA_SCALAR_DESCS.get(cls);
        return scalar != null ? scalar : "java|" + cls.getName() + "|" + cls.getName();
    }

    /**
     * Selects the runtime alternative matching {@code signatureKey} (exact match first, then
     * most-specific alternative accepting the target signature's parameter descriptors), cached per
     * signature key (BIP021-D12, BIP021-D16).
     */
    public Callable select(String signatureKey) {
        return selectionCache.computeIfAbsent(signatureKey, this::findBySignature);
    }

    private Callable findBySignature(String signatureKey) {
        // 1. Exact signature match.
        for (int i = 0; i < metas.length; i++) {
            if (signatureKey.equals(metas[i].signatureKey)) {
                return alternatives[i];
            }
        }
        // 2. Fallback: match by encoded parameter descriptors ("desc0;desc1;...#restIdx").
        int hash = signatureKey.lastIndexOf('#');
        String paramsPart = hash >= 0 ? signatureKey.substring(0, hash) : signatureKey;
        String[] targetDescs = paramsPart.isEmpty() ? new String[0] : paramsPart.split(";", -1);
        int best = -1;
        for (int i = 0; i < metas.length; i++) {
            OverloadAltMeta m = metas[i];
            if (OverloadAltMeta.acceptsDescriptors(m, targetDescs)
                    && (best < 0
                            || OverloadAltMeta.isMoreSpecificMeta(
                                    m, metas[best], targetDescs.length))) {
                best = i;
            }
        }
        if (best >= 0) {
            return alternatives[best];
        }
        throw new BabbleException(
                "No applicable overload for ("
                        + String.join(", ", targetDescs)
                        + "): candidates are "
                        + candidatesSummary());
    }

    /**
     * Dynamic fallback for untyped/reflective calls (BIP021-D16): resolves by runtime argument
     * classes under BIP021-D11.
     */
    @Override
    public Object call(ScriptRuntime runtime, Object[] arguments, String[] names, CallSite site) {
        int n = arguments.length;
        int best = -1;
        for (int i = 0; i < metas.length; i++) {
            OverloadAltMeta m = metas[i];
            if (n < m.minArity || n > m.maxArity || !matchesRuntimeArgs(m, arguments)) {
                continue;
            }
            if (best < 0 || OverloadAltMeta.isMoreSpecificMeta(m, metas[best], n)) {
                best = i;
            }
        }
        if (best < 0) {
            throw new BabbleException(
                    "No applicable overload for ("
                            + runtimeArgNames(arguments)
                            + "): candidates are "
                            + candidatesSummary());
        }
        Callable target = alternatives[best];
        OverloadAltMeta meta = metas[best];
        if (meta.restIndex >= 0 && !isPackedRestCall(meta, arguments)) {
            Object[] packed = new Object[meta.restIndex + 1];
            System.arraycopy(arguments, 0, packed, 0, meta.restIndex);
            packed[meta.restIndex] =
                    Spreads.packedRest(
                            ArgumentsView.of(
                                    Arrays.copyOfRange(
                                            arguments, meta.restIndex, arguments.length)));
            return target.call(runtime, packed, null, site);
        }
        return target.call(runtime, arguments, names, site);
    }

    private static boolean isPackedRestCall(OverloadAltMeta m, Object[] arguments) {
        return m.restIndex >= 0
                && arguments.length == m.restIndex + 1
                && arguments[m.restIndex] instanceof ArgumentsView.PackedRest;
    }

    private static boolean matchesRuntimeArgs(OverloadAltMeta m, Object[] arguments) {
        int limit = isPackedRestCall(m, arguments) ? m.restIndex : arguments.length;
        for (int i = 0; i < limit; i++) {
            if (!matchesValue(arguments[i], OverloadAltMeta.paramDescAt(m, i))) {
                return false;
            }
        }
        return true;
    }

    private static boolean matchesValue(Object value, String desc) {
        if (desc.isEmpty()) {
            return true;
        }
        if (Types.matches(value, desc)) {
            return true;
        }
        if (value == null) {
            return false;
        }
        int valRank = RUNTIME_NUMERIC_RANKS.getOrDefault(value.getClass(), -1);
        int targetRank =
                OverloadAltMeta.DESC_NUMERIC_RANKS.getOrDefault(
                        OverloadAltMeta.descriptorTag(desc), -1);
        return valRank >= 0 && targetRank >= 0 && valRank <= targetRank;
    }

    private String candidatesSummary() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < metas.length; i++) {
            if (i > 0) sb.append(", ");
            sb.append(metas[i].display);
        }
        return sb.toString();
    }

    private static String runtimeArgNames(Object[] args) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < args.length; i++) {
            if (i > 0) sb.append(", ");
            sb.append(args[i] == null ? "null" : Types.describe(args[i]));
        }
        return sb.toString();
    }

    @Override
    public String toString() {
        return "overload (" + candidatesSummary() + ")";
    }
}
