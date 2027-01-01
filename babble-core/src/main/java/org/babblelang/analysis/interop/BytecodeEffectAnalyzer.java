package org.babblelang.analysis.interop;

import static org.babblelang.analysis.interop.BytecodeNothrowRules.MAX_TRACKED_PARAMS;
import static org.babblelang.analysis.interop.BytecodeNothrowRules.PROV_CONST;
import static org.babblelang.analysis.interop.BytecodeNothrowRules.PROV_EXTERNAL;
import static org.babblelang.analysis.interop.BytecodeNothrowRules.PROV_FRESH;
import static org.babblelang.analysis.interop.BytecodeNothrowRules.PROV_PARAM_SHIFT;
import static org.babblelang.analysis.interop.BytecodeNothrowRules.PROV_STORED_ELEM;
import static org.babblelang.analysis.interop.BytecodeNothrowRules.PROV_THIS;

import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.classfile.instruction.ArrayLoadInstruction;
import java.lang.classfile.instruction.ArrayStoreInstruction;
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.ConvertInstruction;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LoadInstruction;
import java.lang.classfile.instruction.MonitorInstruction;
import java.lang.classfile.instruction.NewMultiArrayInstruction;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.lang.classfile.instruction.NewPrimitiveArrayInstruction;
import java.lang.classfile.instruction.NewReferenceArrayInstruction;
import java.lang.classfile.instruction.OperatorInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.classfile.instruction.StoreInstruction;
import java.lang.classfile.instruction.ThrowInstruction;
import java.lang.classfile.instruction.TypeCheckInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.DynamicConstantDesc;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import org.babblelang.analysis.interop.BytecodeNothrowRules.ProvValue;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.JavaCallProfile;
import org.babblelang.analysis.model.Nullness;
import org.babblelang.common.TestOnly;
import org.babblelang.effects.Effect;

/**
 * Bytecode static effect, alias, reads, and nullness analyzer for Java methods and constructors
 * ({@code BIP019} §5, {@code BIP018}).
 *
 * <p>Runs lazily on demand as tier 7 (below curated axioms, on by default), uses {@link
 * BytecodeDataflowAnalyzer} with a provenance + nullness value lattice over a budget-bounded Tarjan
 * SCC call-graph fixed point, applies curated axioms to open/native calls it encounters, and caches
 * converged results in memory per {@code (AxiomRegistry, ClassLoader)}.
 */
public final class BytecodeEffectAnalyzer {

    private static final int MAX_CALL_GRAPH_NODES = 64;
    private static final int MAX_CALL_DEPTH = 12;

    /** The classes whose {@code toString()} has no effect; the boxed ones are final. */
    private static final Set<ClassDesc> HARMLESS_OPERANDS =
            Set.of(
                    ConstantDescs.CD_String,
                    ConstantDescs.CD_Integer,
                    ConstantDescs.CD_Long,
                    ConstantDescs.CD_Short,
                    ConstantDescs.CD_Byte,
                    ConstantDescs.CD_Character,
                    ConstantDescs.CD_Boolean,
                    ConstantDescs.CD_Float,
                    ConstantDescs.CD_Double);

    private static final int MAX_SCC_ITERATIONS = 8;

    /** Full inferred summary for one Java method or constructor. */
    public record Result(
            EffectSet effects,
            boolean mutReceiver,
            boolean borrowReceiver,
            boolean[] mutParams,
            boolean[] borrowParams,
            boolean readsReceiver,
            boolean[] readParams,
            boolean returnNonNull,
            boolean fresh,
            boolean view,
            boolean shallow,
            List<String> reasons) {

        public static final Result UNCONSTRAINED =
                new Result(
                        EffectSet.EMPTY,
                        false,
                        false,
                        new boolean[0],
                        new boolean[0],
                        true,
                        new boolean[0],
                        false,
                        false,
                        false,
                        false,
                        List.of("unconstrained"));

        public Result(EffectSet effects, List<String> reasons) {
            this(
                    effects,
                    false,
                    effects.isPure(),
                    new boolean[0],
                    new boolean[0],
                    true,
                    new boolean[0],
                    false,
                    effects.uniqueResult(),
                    false,
                    false,
                    reasons);
        }

        public static Result unconstrained(int paramCount, boolean isStatic, List<String> reasons) {
            boolean[] rp = new boolean[paramCount];
            Arrays.fill(rp, true);
            return new Result(
                    EffectSet.EMPTY,
                    false,
                    false,
                    new boolean[paramCount],
                    new boolean[paramCount],
                    !isStatic,
                    rp,
                    false,
                    false,
                    false,
                    false,
                    List.copyOf(reasons));
        }

        public JavaCallProfile toProfile(Executable exec) {
            int pCount = exec != null ? exec.getParameterCount() : mutParams.length;
            boolean isCtor = exec instanceof Constructor<?>;
            boolean isStatic = isCtor || (exec != null && Modifier.isStatic(exec.getModifiers()));
            boolean[] mp = padOrCopy(mutParams, pCount, false);
            boolean[] bp =
                    padOrCopy(borrowParams, pCount, !effects.isUnconstrained() && effects.isPure());
            boolean[] rp = padOrCopy(readParams, pCount, true);
            boolean[] up = new boolean[pCount];
            return new JavaCallProfile(
                    effects,
                    !isStatic && mutReceiver,
                    !isStatic && borrowReceiver,
                    mp,
                    bp,
                    up,
                    effects.isNothrow(),
                    view,
                    shallow,
                    fresh,
                    !isStatic && readsReceiver,
                    rp);
        }

        private static boolean[] padOrCopy(boolean[] src, int len, boolean fill) {
            boolean[] out = new boolean[len];
            int n = Math.min(src.length, len);
            System.arraycopy(src, 0, out, 0, n);
            if (fill && n < len) {
                Arrays.fill(out, n, len, true);
            }
            return out;
        }

        public boolean sameSummary(Result other) {
            if (other == null) return false;
            return mutReceiver == other.mutReceiver
                    && borrowReceiver == other.borrowReceiver
                    && readsReceiver == other.readsReceiver
                    && returnNonNull == other.returnNonNull
                    && fresh == other.fresh
                    && view == other.view
                    && shallow == other.shallow
                    && effects.equals(other.effects)
                    && Arrays.equals(mutParams, other.mutParams)
                    && Arrays.equals(borrowParams, other.borrowParams)
                    && Arrays.equals(readParams, other.readParams);
        }
    }

    private record MethodKey(String ownerInternalName, String name, String descriptor)
            implements Comparable<MethodKey> {
        @Override
        public int compareTo(MethodKey o) {
            int c = ownerInternalName.compareTo(o.ownerInternalName);
            if (c != 0) return c;
            c = name.compareTo(o.name);
            return c != 0 ? c : descriptor.compareTo(o.descriptor);
        }
    }

    /** Per-(AxiomRegistry, ClassLoader) cache for converged bytecode analysis results. */
    private static final Map<AxiomRegistry, Map<ClassLoader, Map<MethodKey, Result>>> CACHES =
            Collections.synchronizedMap(new IdentityHashMap<>());

    /** Lock-free fast-path cache for standard axioms + bootstrap class loader (java.base). */
    private static final ConcurrentHashMap<MethodKey, Result> STANDARD_BOOTSTRAP_CACHE =
            new ConcurrentHashMap<>();

    /**
     * Raw {@code .class} byte cache per ClassLoader so each class file is read once from I/O, while
     * {@link #loadClassModel} returns a fresh {@link ClassModel} per call (JDK 25's {@code
     * ClassReaderImpl} / {@code Utf8EntryImpl} lazily decode constant-pool entries into
     * non-volatile fields and are not safe to share across threads).
     */
    private static final Map<ClassLoader, Map<String, Optional<byte[]>>> CLASS_BYTES_CACHES =
            Collections.synchronizedMap(new WeakHashMap<>());

    /** Lock-free fast-path raw class-bytes cache for bootstrap class loader (java.base). */
    private static final ConcurrentHashMap<String, Optional<byte[]>> BOOTSTRAP_CLASS_BYTES =
            new ConcurrentHashMap<>();

    private static final int THREAD_CLASS_MODEL_CACHE_MAX = 512;

    /**
     * Per-thread bounded LRU {@link ClassModel} cache for bootstrap classes, parsed from {@link
     * #BOOTSTRAP_CLASS_BYTES}. Keeping {@link ClassModel} strictly thread-local prevents JDK 25's
     * {@code ClassReaderImpl}/{@code Utf8EntryImpl} non-volatile lazy UTF-8 decode races while
     * avoiding redundant {@link ClassFile#parse(byte[])} calls across methods on the same thread.
     */
    private static final ThreadLocal<Map<String, Optional<ClassModel>>>
            THREAD_BOOTSTRAP_CLASS_MODELS =
                    ThreadLocal.withInitial(() ->
                            new LinkedHashMap<>(64, 0.75f, true) {
                                @Override
                                protected boolean removeEldestEntry(
                                        Map.Entry<String, Optional<ClassModel>> eldest) {
                                    return size() > THREAD_CLASS_MODEL_CACHE_MAX;
                                }
                            });

    /** Per-thread weakly-keyed {@link ClassModel} cache for non-bootstrap class loaders. */
    private static final ThreadLocal<WeakHashMap<ClassLoader, Map<String, Optional<ClassModel>>>>
            THREAD_LOADER_CLASS_MODELS = ThreadLocal.withInitial(WeakHashMap::new);

    private static final ClassFile CLASS_FILE =
            ClassFile.of(
                    ClassFile.DebugElementsOption.DROP_DEBUG,
                    ClassFile.LineNumbersOption.DROP_LINE_NUMBERS);

    private static final ClassLoader NULL_LOADER_SENTINEL = new ClassLoader(null) {};

    private static final MethodKey STRING_VALUE_OF =
            new MethodKey("java/lang/String", "valueOf", "(Ljava/lang/Object;)Ljava/lang/String;");

    private BytecodeEffectAnalyzer() {}

    /** Whether a string concatenation has an operand whose {@code toString()} may run any code. */
    private static boolean callsToString(InvokeDynamicInstruction concat) {
        for (ClassDesc operand : concat.typeSymbol().parameterList()) {
            if (!operand.isPrimitive() && !HARMLESS_OPERANDS.contains(operand)) {
                return true;
            }
        }
        return false;
    }

    private static Map<MethodKey, Result> cacheFor(AxiomRegistry axioms, ClassLoader loader) {
        AxiomRegistry keyAxioms = axioms != null ? axioms : AxiomRegistry.standard();
        if (loader == null && keyAxioms == AxiomRegistry.standard()) {
            return STANDARD_BOOTSTRAP_CACHE;
        }
        ClassLoader keyLoader = loader != null ? loader : NULL_LOADER_SENTINEL;
        Map<ClassLoader, Map<MethodKey, Result>> byLoader;
        synchronized (CACHES) {
            byLoader =
                    CACHES.computeIfAbsent(
                            keyAxioms, k -> Collections.synchronizedMap(new WeakHashMap<>()));
        }
        synchronized (byLoader) {
            return byLoader.computeIfAbsent(keyLoader, k -> new ConcurrentHashMap<>());
        }
    }

    /** Analyzes a single Java {@link Method} using the active {@link AxiomRegistry}. */
    @TestOnly
    public static Result analyze(Method method) {
        return analyze((Executable) method, AxiomRegistry.current());
    }

    /**
     * Whether {@code exec} is sound to analyze as a root entry point. Constructors, {@code static},
     * {@code private}, and {@code final} methods cannot be overridden; concrete non-abstract
     * classes are analyzed under Babble's {@code BIP030} closed-class assumption, whereas non-final
     * instance methods on {@code abstract} classes or interfaces (e.g. {@code
     * InputStream.available()}, {@code OutputStream.flush()}) are template/default methods meant to
     * be overridden by subclasses and must never be analyzed as closed ({@code BIP032} J1).
     */
    private static boolean isAnalyzableRootExecutable(Executable exec) {
        if (exec instanceof Constructor<?>) {
            return true;
        }
        int mods = exec.getModifiers();
        if (Modifier.isStatic(mods) || Modifier.isPrivate(mods) || Modifier.isFinal(mods)) {
            return true;
        }
        Class<?> owner = exec.getDeclaringClass();
        return !owner.isInterface() && !Modifier.isAbstract(owner.getModifiers());
    }

    /** Analyzes a Java {@link Method} or {@link Constructor} using {@code axioms}. */
    public static Result analyze(Executable exec, AxiomRegistry axioms) {
        return analyze(exec, axioms, null);
    }

    public static Result analyze(Executable exec, AxiomRegistry axioms, ClassLoader targetLoader) {
        if (exec == null || !isAnalyzableRootExecutable(exec)) {
            return Result.UNCONSTRAINED;
        }
        Class<?> owner = exec.getDeclaringClass();
        String ownerInternal = JvmDescriptors.internalName(owner);
        String name = exec instanceof Constructor<?> ? "<init>" : exec.getName();
        String desc =
                exec instanceof Constructor<?> c
                        ? JvmDescriptors.constructorDescriptor(c)
                        : JvmDescriptors.methodDescriptor((Method) exec);
        MethodKey root = new MethodKey(ownerInternal, name, desc);
        AxiomRegistry effectiveAxioms = axioms != null ? axioms : AxiomRegistry.standard();
        ClassLoader loader = targetLoader != null ? targetLoader : owner.getClassLoader();
        Map<MethodKey, Result> cache = cacheFor(effectiveAxioms, loader);
        Result cached = cache.get(root);
        if (cached != null) {
            return cached;
        }
        Session session = new Session(effectiveAxioms, loader, cache, false);
        return session.solveRoot(root);
    }

    /**
     * Analyzes {@code exec}'s own bytecode directly (ignoring any curated axiom on {@code exec}
     * itself, while still applying curated axioms to callees), for {@code babble.axioms.report} and
     * {@code -axioms} dumps (§5.1).
     */
    public static Result analyzeRaw(Executable exec, AxiomRegistry axioms) {
        return analyzeRaw(exec, axioms, null);
    }

    public static Result analyzeRaw(
            Executable exec, AxiomRegistry axioms, ClassLoader targetLoader) {
        if (exec == null || !isAnalyzableRootExecutable(exec)) {
            return Result.UNCONSTRAINED;
        }
        Class<?> owner = exec.getDeclaringClass();
        String ownerInternal = JvmDescriptors.internalName(owner);
        String name = exec instanceof Constructor<?> ? "<init>" : exec.getName();
        String desc =
                exec instanceof Constructor<?> c
                        ? JvmDescriptors.constructorDescriptor(c)
                        : JvmDescriptors.methodDescriptor((Method) exec);
        MethodKey root = new MethodKey(ownerInternal, name, desc);
        AxiomRegistry effectiveAxioms = axioms != null ? axioms : AxiomRegistry.standard();
        ClassLoader loader = targetLoader != null ? targetLoader : owner.getClassLoader();
        Map<MethodKey, Result> cache = cacheFor(effectiveAxioms, loader);
        Session session = new Session(effectiveAxioms, loader, cache, true);
        return session.solveRoot(root);
    }

    /**
     * Whether {@code inferred} is at least as strong as {@code curated} on effects, mutation,
     * borrowing, and return nullness (for {@code babble.axioms.report} and {@code ;; curated,
     * inferred the same}).
     */
    public static boolean isAtLeastAsStrongAs(
            Result inferred, AxiomData.MemberAxiom curated, Executable exec) {
        if (inferred == null || curated == null || inferred.effects().isUnconstrained()) {
            return false;
        }
        // Check curated nullness for every curated axiom (including io and ... inferred effects,
        // BIP030-D6).
        if (curated.returnNullness() == Nullness.NON_NULL
                && exec instanceof Method m
                && !m.getReturnType().isPrimitive()
                && !inferred.returnNonNull()) {
            return false;
        }
        if (curated.returnNullness() == Nullness.PARAMETRIC
                && exec instanceof Method m
                && m.getGenericReturnType() instanceof java.lang.reflect.TypeVariable<?>) {
            return false;
        }
        if (curated.hasSignature() && exec != null) {
            Class<?>[] pts = exec.getParameterTypes();
            Nullness[] pNulls = curated.paramNullness();
            for (int i = 0; i < Math.min(pts.length, pNulls.length); i++) {
                if (!pts[i].isPrimitive()
                        && pNulls[i] != null
                        && pNulls[i] != Nullness.UNSPECIFIED) {
                    return false;
                }
            }
        }
        EffectSet req = curated.effects();
        if (curated.inferredEffects() || req.isIO()) {
            return true;
        }
        // Foldable, return bounds, and algebraic properties cannot be inferred from bytecode alone.
        if (curated.foldable()
                || curated.returnBound() != AxiomData.ReturnBound.NONE
                || curated.hasScalarBounds()) {
            return false;
        }
        for (Effect e : req.effects()) {
            if (e == Effect.IDEMPOTENT
                    || e == Effect.COMMUTATIVE
                    || e == Effect.ASSOCIATIVE
                    || e == Effect.MONOTONE
                    || e == Effect.INJECTIVE) {
                return false;
            }
        }
        EffectSet inf = inferred.effects();
        if (req.isHermetic() && !inf.isHermetic()) return false;
        if (req.isPure() && !inf.isPure()) return false;
        if (req.isDeterministic() && !inf.isDeterministic()) return false;
        if (req.isNothrow() && !inf.isNothrow()) return false;
        if ((curated.fresh() || req.uniqueResult()) && !(inferred.fresh() || inf.uniqueResult()))
            return false;
        if (curated.view() && !inferred.view()) return false;
        if (curated.shallow() && !inferred.shallow()) return false;
        boolean isStatic =
                exec instanceof Constructor<?>
                        || (exec != null && Modifier.isStatic(exec.getModifiers()));
        if (!isStatic) {
            if (!curated.mutReceiver() && inferred.mutReceiver()) return false;
            if (curated.borrowReceiver() && !inferred.borrowReceiver()) return false;
        }
        int pCount = exec != null ? exec.getParameterCount() : curated.paramDescriptors().size();
        for (int i = 0; i < pCount; i++) {
            boolean cMut =
                    curated.hasSignature()
                            && i < curated.mutParams().length
                            && curated.mutParams()[i];
            boolean cBorrow =
                    curated.hasSignature()
                            ? (i < curated.borrowParams().length && curated.borrowParams()[i])
                            : !curated.sharedReceiver();
            boolean iMut = i < inferred.mutParams().length && inferred.mutParams()[i];
            boolean iBorrow = i < inferred.borrowParams().length && inferred.borrowParams()[i];
            if (!cMut && iMut) return false;
            if (cBorrow && !iBorrow) return false;
        }
        return true;
    }

    /**
     * Formats a ready-to-paste Babble {@code axiom Class.method: fn ...} suggestion, or {@code
     * null} if unconstrained.
     */
    @TestOnly
    public static String suggestAxiom(Method method) {
        Result r = analyze(method);
        EffectSet eff = r.effects();
        if (eff.isUnconstrained()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        if (eff.isPure() && eff.isDeterministic()) {
            sb.append("pure ");
        } else if (eff.isHermetic() && !eff.isDeterministic()) {
            sb.append("volatile ");
        }
        if (r.mutReceiver()) {
            sb.append("mut ");
        }
        if (!Modifier.isStatic(method.getModifiers()) && !r.borrowReceiver()) {
            sb.append("shared ");
        }
        if (eff.isNothrow()) {
            sb.append("nothrow ");
        }
        if (r.view()) {
            sb.append("view ");
        }
        if (r.shallow()) {
            sb.append("shallow ");
        }
        if (r.fresh() || eff.uniqueResult()) {
            sb.append("fresh ");
        }
        String prefix = sb.toString().trim();
        if (prefix.isEmpty()) {
            return null;
        }
        return "axiom "
                + method.getDeclaringClass().getName()
                + "."
                + method.getName()
                + ": fn "
                + prefix;
    }

    // ================================================================ Fixed-Point Analysis Session

    private static final class Session {
        final AxiomRegistry axioms;
        final ClassLoader loader;
        final Map<MethodKey, Result> globalCache;
        final boolean ignoreRootCurated;
        final Map<MethodKey, MethodModel> methodModels = new HashMap<>();
        final Map<MethodKey, Set<MethodKey>> callGraph = new LinkedHashMap<>();
        final Set<MethodKey> visited = new HashSet<>();
        final Map<MethodKey, Result> localResults = new HashMap<>();
        boolean budgetExceeded = false;

        Session(
                AxiomRegistry axioms,
                ClassLoader loader,
                Map<MethodKey, Result> globalCache,
                boolean ignoreRootCurated) {
            this.axioms = axioms;
            this.loader = loader;
            this.globalCache = globalCache;
            this.ignoreRootCurated = ignoreRootCurated;
        }

        Result solveRoot(MethodKey root) {
            discover(root, 0, true);
            List<List<MethodKey>> sccs = tarjanSccs(root);
            for (List<MethodKey> scc : sccs) {
                solveScc(scc, root);
            }
            Result out = localResults.getOrDefault(root, Result.UNCONSTRAINED);
            if (!ignoreRootCurated && !budgetExceeded) {
                for (Map.Entry<MethodKey, Result> e : localResults.entrySet()) {
                    globalCache.putIfAbsent(e.getKey(), e.getValue());
                }
            }
            return out;
        }

        private void discover(MethodKey key, int depth, boolean isRoot) {
            if (!visited.add(key)) {
                return;
            }
            if (!isRoot && globalCache.containsKey(key)) {
                localResults.put(key, globalCache.get(key));
                callGraph.put(key, Set.of());
                return;
            }
            if (!isRoot) {
                Result preset = lookupCuratedOrSeeded(key);
                if (preset != null) {
                    localResults.put(key, preset);
                    callGraph.put(key, Set.of());
                    return;
                }
            }
            if (depth > MAX_CALL_DEPTH || methodModels.size() >= MAX_CALL_GRAPH_NODES) {
                budgetExceeded = true;
                int argCount = JvmDescriptors.parameterCount(key.descriptor());
                localResults.put(
                        key,
                        Result.unconstrained(argCount, false, List.of("analysis budget exceeded")));
                callGraph.put(key, Set.of());
                return;
            }
            MethodModel mm = findMethodModel(key);
            if (mm == null) {
                int argCount = JvmDescriptors.parameterCount(key.descriptor());
                localResults.put(
                        key,
                        Result.unconstrained(
                                argCount,
                                false,
                                List.of("bytecode unavailable for " + key.ownerInternalName)));
                callGraph.put(key, Set.of());
                return;
            }
            methodModels.put(key, mm);
            Set<MethodKey> callees = new TreeSet<>();
            int flags = mm.flags().flagsMask();
            CodeModel code = mm.code().orElse(null);
            if ((flags & (ClassFile.ACC_NATIVE | ClassFile.ACC_ABSTRACT)) == 0 && code != null) {
                for (CodeElement elem : code.elementList()) {
                    if (elem instanceof InvokeInstruction ii) {
                        String owner = ii.owner().asInternalName();
                        String name = ii.name().stringValue();
                        String desc = ii.type().stringValue();
                        if ("<init>".equals(name) && "java/lang/Object".equals(owner)) {
                            continue;
                        }
                        MethodKey calleeKey = new MethodKey(owner, name, desc);
                        if (lookupCuratedOrSeeded(calleeKey) != null) {
                            continue;
                        }
                        if (isClosedCall(ii.opcode(), owner, name, desc)) {
                            callees.add(calleeKey);
                        }
                    }
                }
            }
            callGraph.put(key, callees);
            for (MethodKey callee : callees) {
                discover(callee, depth + 1, false);
            }
        }

        private List<List<MethodKey>> tarjanSccs(MethodKey root) {
            Map<MethodKey, Integer> indexMap = new HashMap<>();
            Map<MethodKey, Integer> lowlink = new HashMap<>();
            Deque<MethodKey> stack = new ArrayDeque<>();
            Set<MethodKey> onStack = new HashSet<>();
            List<List<MethodKey>> sccs = new ArrayList<>();
            int[] nextIndex = {0};

            class Dfs {
                void visit(MethodKey v) {
                    indexMap.put(v, nextIndex[0]);
                    lowlink.put(v, nextIndex[0]);
                    nextIndex[0]++;
                    stack.push(v);
                    onStack.add(v);
                    for (MethodKey w : callGraph.getOrDefault(v, Set.of())) {
                        if (!indexMap.containsKey(w)) {
                            visit(w);
                            lowlink.put(v, Math.min(lowlink.get(v), lowlink.get(w)));
                        } else if (onStack.contains(w)) {
                            lowlink.put(v, Math.min(lowlink.get(v), indexMap.get(w)));
                        }
                    }
                    if (lowlink.get(v).equals(indexMap.get(v))) {
                        List<MethodKey> comp = new ArrayList<>();
                        while (true) {
                            MethodKey w = stack.pop();
                            onStack.remove(w);
                            comp.add(w);
                            if (w.equals(v)) break;
                        }
                        comp.sort(Comparator.naturalOrder());
                        sccs.add(comp);
                    }
                }
            }
            new Dfs().visit(root);
            return sccs;
        }

        private void solveScc(List<MethodKey> scc, MethodKey root) {
            if (scc.size() == 1 && localResults.containsKey(scc.get(0))) {
                return;
            }
            boolean cyclic =
                    scc.size() > 1
                            || callGraph.getOrDefault(scc.get(0), Set.of()).contains(scc.get(0));
            for (MethodKey k : scc) {
                if (localResults.containsKey(k)) continue;
                MethodModel mm = methodModels.get(k);
                if (mm == null) continue;
                int pCount = JvmDescriptors.parameterCount(k.descriptor());
                boolean isStatic = (mm.flags().flagsMask() & ClassFile.ACC_STATIC) != 0;
                boolean[] bp = new boolean[pCount];
                Arrays.fill(bp, true);
                EffectSet opt =
                        EffectSet.ofInferred(
                                EnumSet.of(
                                        Effect.PURE,
                                        Effect.HERMETIC,
                                        Effect.DETERMINISTIC,
                                        Effect.NOTHROW,
                                        Effect.THREADSAFE),
                                false,
                                !isStatic,
                                false,
                                !cyclic);
                localResults.put(
                        k,
                        new Result(
                                opt,
                                false,
                                !isStatic,
                                new boolean[pCount],
                                bp,
                                false,
                                new boolean[pCount],
                                true,
                                true,
                                false,
                                true,
                                List.of()));
            }
            for (int iter = 0; iter < MAX_SCC_ITERATIONS; iter++) {
                boolean changed = false;
                for (MethodKey k : scc) {
                    MethodModel mm = methodModels.get(k);
                    if (mm == null) continue;
                    Result prev = localResults.get(k);
                    Result next =
                            analyzeSingleMethod(k, mm, cyclic, k.equals(root) && ignoreRootCurated);
                    if (!next.sameSummary(prev)) {
                        localResults.put(k, next);
                        changed = true;
                    }
                }
                if (!changed) {
                    break;
                }
            }
        }

        private Result analyzeSingleMethod(
                MethodKey key, MethodModel mm, boolean cyclic, boolean skipSelfCurated) {
            int flags = mm.flags().flagsMask();
            boolean isStatic = (flags & ClassFile.ACC_STATIC) != 0;
            boolean isCtor = "<init>".equals(key.name());
            List<ClassDesc> argTypes = JvmDescriptors.parameterTypes(key.descriptor());
            int pCount = argTypes.size();
            ClassDesc retType = JvmDescriptors.returnType(key.descriptor());
            boolean overlayNonNull =
                    !skipSelfCurated
                            && !isCtor
                            && !retType.isPrimitive()
                            && curatedReturnNonNull(key, true);

            if ((flags & ClassFile.ACC_NATIVE) != 0) {
                return unconstrainedWithNonNull(
                        pCount, isStatic || isCtor, overlayNonNull, List.of("native method"));
            }
            CodeModel code = mm.code().orElse(null);
            if ((flags & ClassFile.ACC_ABSTRACT) != 0 || code == null) {
                return unconstrainedWithNonNull(
                        pCount, isStatic || isCtor, overlayNonNull, List.of("abstract method"));
            }

            if (!skipSelfCurated) {
                Result preset = lookupCuratedOrSeeded(key);
                if (preset != null) {
                    return preset;
                }
            }

            // Run BytecodeDataflowAnalyzer<ProvValue> for sound control-flow value lattice.
            ProvLattice lattice = new ProvLattice(this, argTypes);
            BytecodeDataflowAnalyzer.AnalyzedCode<ProvValue> analyzed;
            try {
                BytecodeDataflowAnalyzer<ProvValue> analyzer =
                        new BytecodeDataflowAnalyzer<>(lattice);
                analyzed = analyzer.analyze(key.ownerInternalName(), mm, code);
            } catch (BytecodeDataflowAnalyzer.AnalysisException | RuntimeException e) {
                return Result.unconstrained(
                        pCount, isStatic || isCtor, List.of("bytecode verification failed"));
            }

            // Initialize summary state from analyzed frames.
            boolean hermetic = true;
            boolean deterministic = true;
            boolean nothrow = true;
            boolean terminating = !cyclic;
            boolean mutReceiver = false;
            boolean borrowReceiver = !(isStatic || isCtor);
            boolean[] mutParams = new boolean[pCount];
            boolean[] borrowParams = new boolean[pCount];
            Arrays.fill(borrowParams, true);
            boolean readsReceiver = false;
            boolean[] readParams = new boolean[pCount];
            boolean returnNonNull = !retType.isPrimitive();
            boolean hasObjectReturn = false;
            boolean allReturnsFresh = !retType.isPrimitive();
            boolean allReturnsAliasThis = !(isStatic || isCtor) && !retType.isPrimitive();
            boolean touchedStoredElemCall = false;
            Set<String> reasons = new LinkedHashSet<>();

            if ((flags & ClassFile.ACC_SYNCHRONIZED) != 0) {
                hermetic = false;
                deterministic = false;
                nothrow = false;
                reasons.add("synchronized method");
            }
            if (cyclic) {
                reasons.add("recursive cycle");
            }

            CodeElement[] elems = analyzed.elements();
            BytecodeDataflowAnalyzer.Frame<ProvValue>[] frames = analyzed.frames();
            Map<Label, Integer> labelIndex = analyzed.labelIndex();
            boolean[] mayThrowAt = new boolean[elems.length];

            for (int i = 0; i < elems.length; i++) {
                BytecodeDataflowAnalyzer.Frame<ProvValue> frame = frames[i];
                if (frame == null || !(elems[i] instanceof Instruction insn)) {
                    continue;
                }
                if (insn instanceof BranchInstruction bi) {
                    Integer targetIdx = labelIndex.get(bi.target());
                    if (targetIdx != null && targetIdx <= i) {
                        terminating = false;
                    }
                    continue;
                }
                if (insn instanceof FieldInstruction fi) {
                    String owner = fi.owner().asInternalName();
                    String name = fi.name().stringValue();
                    switch (fi.opcode()) {
                        case PUTSTATIC -> {
                            hermetic = false;
                            deterministic = false;
                            reasons.add("writes static " + owner + "." + name);
                        }
                        case GETSTATIC -> {
                            if (!isFinalStaticField(owner, name)) {
                                deterministic = false;
                                reasons.add("reads mutable static " + owner + "." + name);
                            }
                        }
                        case PUTFIELD -> {
                            int top = frame.getStackSize();
                            ProvValue obj = frame.getStack(top - 2);
                            ProvValue val = frame.getStack(top - 1);
                            if (obj.mayBeNull) {
                                mayThrowAt[i] = true;
                            }
                            if (val.hasThis()
                                    && !(obj.hasThis() && (obj.provBits & ~PROV_THIS) == 0)) {
                                borrowReceiver = false;
                            }
                            clearParamBits(val.provBits, borrowParams);
                            if (!obj.isPurelyFresh()) {
                                if (obj.hasThis()
                                        && !(isCtor && (obj.provBits & ~PROV_THIS) == 0)) {
                                    mutReceiver = true;
                                }
                                markParamBits(obj.provBits, mutParams);
                                if (obj.hasExternal()) {
                                    hermetic = false;
                                    reasons.add("writes external field " + owner + "." + name);
                                }
                            }
                        }
                        case GETFIELD -> {
                            ProvValue obj = frame.getStack(frame.getStackSize() - 1);
                            if (obj.mayBeNull) {
                                mayThrowAt[i] = true;
                            }
                            if (!isFinalInstanceField(owner, name)) {
                                if (obj.hasThis() && !isCtor) {
                                    readsReceiver = true;
                                }
                                markParamBits(obj.provBits, readParams);
                                if (obj.hasExternal()) {
                                    deterministic = false;
                                    reasons.add("reads external field " + owner + "." + name);
                                }
                            }
                        }
                        default -> {}
                    }
                } else if (insn instanceof ArrayStoreInstruction asi) {
                    mayThrowAt[i] = true;
                    int top = frame.getStackSize();
                    ProvValue arr = frame.getStack(top - 3);
                    ProvValue val = frame.getStack(top - 1);
                    if (asi.opcode() == Opcode.AASTORE) {
                        if (val.hasThis() && !(arr.hasThis() && (arr.provBits & ~PROV_THIS) == 0)) {
                            borrowReceiver = false;
                        }
                        clearParamBits(val.provBits, borrowParams);
                    }
                    if (!arr.isPurelyFresh()) {
                        if (arr.hasThis() && !(isCtor && (arr.provBits & ~PROV_THIS) == 0)) {
                            mutReceiver = true;
                        }
                        markParamBits(arr.provBits, mutParams);
                        if (arr.hasExternal()) {
                            hermetic = false;
                            reasons.add("writes external array");
                        }
                    }
                } else if (insn instanceof ArrayLoadInstruction) {
                    mayThrowAt[i] = true;
                    ProvValue arr = frame.getStack(frame.getStackSize() - 2);
                    if (!arr.isPurelyFresh()) {
                        if (arr.hasThis() && !isCtor) {
                            readsReceiver = true;
                        }
                        markParamBits(arr.provBits, readParams);
                        if (arr.hasExternal()) {
                            deterministic = false;
                            reasons.add("reads external array");
                        }
                    }
                } else if (insn instanceof OperatorInstruction oi) {
                    switch (oi.opcode()) {
                        case ARRAYLENGTH -> {
                            ProvValue arr = frame.getStack(frame.getStackSize() - 1);
                            if (arr.mayBeNull) {
                                mayThrowAt[i] = true;
                            }
                        }
                        case IDIV, IREM, LDIV, LREM -> {
                            ProvValue divisor = frame.getStack(frame.getStackSize() - 1);
                            if (!divisor.knownNonZero) {
                                mayThrowAt[i] = true;
                            }
                        }
                        default -> {}
                    }
                } else if (insn instanceof ThrowInstruction) {
                    mayThrowAt[i] = true;
                } else if (insn instanceof TypeCheckInstruction tci
                        && tci.opcode() == Opcode.CHECKCAST) {
                    ProvValue obj = frame.getStack(frame.getStackSize() - 1);
                    if (obj.sourceLocalSlot < 0
                            || !frame.hasTypeFact(obj.sourceLocalSlot, tci.type().asSymbol())) {
                        mayThrowAt[i] = true;
                    }
                } else if (insn instanceof MonitorInstruction) {
                    hermetic = false;
                    deterministic = false;
                    mayThrowAt[i] = true;
                    reasons.add("monitor synchronization");
                } else if (insn instanceof ReturnInstruction ri && ri.opcode() == Opcode.ARETURN) {
                    hasObjectReturn = true;
                    ProvValue ret = frame.getStack(frame.getStackSize() - 1);
                    clearParamBits(ret.provBits, borrowParams);
                    if (ret.mayBeNull) {
                        returnNonNull = false;
                    }
                    if (!ret.isPurelyFresh()) {
                        allReturnsFresh = false;
                    }
                    if (!ret.hasThis()) {
                        allReturnsAliasThis = false;
                    }
                } else if (insn instanceof InvokeInstruction ii) {
                    String owner = ii.owner().asInternalName();
                    String name = ii.name().stringValue();
                    String desc = ii.type().stringValue();
                    if ("<init>".equals(name) && "java/lang/Object".equals(owner)) {
                        continue;
                    }
                    int cArgCount = ii.typeSymbol().parameterCount();
                    boolean cStatic = ii.opcode() == Opcode.INVOKESTATIC;
                    int totalPop = cArgCount + (cStatic ? 0 : 1);
                    int base = frame.getStackSize() - totalPop;
                    ProvValue cRecv = cStatic ? null : frame.getStack(base);
                    ProvValue[] cArgVals = new ProvValue[cArgCount];
                    for (int a = 0; a < cArgCount; a++) {
                        cArgVals[a] = frame.getStack(base + (cStatic ? 0 : 1) + a);
                    }
                    if (cRecv != null && cRecv.mayBeNull) {
                        mayThrowAt[i] = true;
                    }

                    MethodKey calleeKey = new MethodKey(owner, name, desc);
                    Result calleeRes = resolveCalleeResult(ii.opcode(), calleeKey, reasons);
                    if (calleeRes == null) {
                        hermetic = false;
                        deterministic = false;
                        mayThrowAt[i] = true;
                        terminating = false;
                        borrowReceiver = false;
                        Arrays.fill(borrowParams, false);
                        reasons.add("open dispatch " + owner + "." + name);
                        continue;
                    }
                    EffectSet ce = calleeRes.effects();
                    if (!ce.isHermetic()) hermetic = false;
                    if (!ce.isDeterministic()) deterministic = false;
                    if (!ce.isNothrow()) mayThrowAt[i] = true;
                    if (!ce.terminating()) terminating = false;

                    if (cRecv != null) {
                        if (calleeRes.mutReceiver() && !cRecv.isPurelyFresh()) {
                            if (cRecv.hasThis()
                                    && !(isCtor && (cRecv.provBits & ~PROV_THIS) == 0)) {
                                mutReceiver = true;
                            }
                            markParamBits(cRecv.provBits, mutParams);
                            if (cRecv.hasExternal()) {
                                hermetic = false;
                            }
                        }
                        if (calleeRes.readsReceiver() && !cRecv.isPurelyFresh()) {
                            if (cRecv.hasThis() && !isCtor) {
                                readsReceiver = true;
                            }
                            markParamBits(cRecv.provBits, readParams);
                            if (cRecv.hasExternal()) {
                                deterministic = false;
                            }
                        }
                        if (!calleeRes.borrowReceiver() && !ce.isPure()) {
                            if (cRecv.hasThis()) {
                                borrowReceiver = false;
                            }
                            clearParamBits(cRecv.provBits, borrowParams);
                        }
                        if (cRecv.hasStoredElem()) {
                            touchedStoredElemCall = true;
                        }
                    }
                    for (int a = 0; a < cArgVals.length; a++) {
                        ProvValue av = cArgVals[a];
                        boolean cMutP =
                                a < calleeRes.mutParams().length && calleeRes.mutParams()[a];
                        boolean cReadP =
                                a < calleeRes.readParams().length && calleeRes.readParams()[a];
                        boolean cBorrowP =
                                a < calleeRes.borrowParams().length && calleeRes.borrowParams()[a];
                        if (cMutP && !av.isPurelyFresh()) {
                            if (av.hasThis() && !(isCtor && (av.provBits & ~PROV_THIS) == 0)) {
                                mutReceiver = true;
                            }
                            markParamBits(av.provBits, mutParams);
                            if (av.hasExternal()) {
                                hermetic = false;
                            }
                        }
                        if (cReadP && !av.isPurelyFresh()) {
                            if (av.hasThis() && !isCtor) {
                                readsReceiver = true;
                            }
                            markParamBits(av.provBits, readParams);
                            if (av.hasExternal()) {
                                deterministic = false;
                            }
                        }
                        if (!cBorrowP) {
                            if (av.hasThis()) {
                                borrowReceiver = false;
                            }
                            clearParamBits(av.provBits, borrowParams);
                        }
                        if (av.hasStoredElem() && !ce.isPure()) {
                            touchedStoredElemCall = true;
                        }
                    }
                    if (!calleeRes.reasons().isEmpty()
                            && (!ce.isHermetic() || !ce.isDeterministic())) {
                        reasons.addAll(calleeRes.reasons());
                    }
                } else if (insn instanceof InvokeDynamicInstruction indy) {
                    String bsmOwner = JvmDescriptors.internalNameOf(indy.bootstrapMethod().owner());
                    if ("java/lang/invoke/StringConcatFactory".equals(bsmOwner)) {
                        // Pure, except that it calls toString() on object operands. javac 19+
                        // compiles that call as String.valueOf; older class files leave it here.
                        if (callsToString(indy)) {
                            Result text =
                                    resolveCalleeResult(
                                            Opcode.INVOKESTATIC, STRING_VALUE_OF, reasons);
                            EffectSet te = (text != null ? text : Result.UNCONSTRAINED).effects();
                            hermetic &= te.isHermetic();
                            deterministic &= te.isDeterministic();
                            mayThrowAt[i] |= !te.isNothrow();
                            terminating &= te.terminating();
                            reasons.add("toString() of a concatenated object");
                        }
                    } else if ("java/lang/invoke/LambdaMetafactory".equals(bsmOwner)) {
                        int cArgCount = indy.typeSymbol().parameterCount();
                        int base = frame.getStackSize() - cArgCount;
                        for (int a = 0; a < cArgCount; a++) {
                            ProvValue av = frame.getStack(base + a);
                            if (av.hasThis()) borrowReceiver = false;
                            clearParamBits(av.provBits, borrowParams);
                        }
                    } else {
                        hermetic = false;
                        deterministic = false;
                        mayThrowAt[i] = true;
                        terminating = false;
                        reasons.add("invokedynamic " + indy.name().stringValue());
                    }
                }
            }

            if (nothrow
                    && !BytecodeNothrowRules.allThrowsCaught(
                            mayThrowAt, elems, frames, labelIndex, code)) {
                nothrow = false;
            }

            boolean nonNullRet = isCtor || (hasObjectReturn && returnNonNull) || overlayNonNull;
            if (!hermetic) {
                boolean[] allReads = new boolean[pCount];
                Arrays.fill(allReads, true);
                return new Result(
                        EffectSet.EMPTY,
                        false,
                        false,
                        new boolean[pCount],
                        new boolean[pCount],
                        !(isStatic || isCtor),
                        allReads,
                        nonNullRet,
                        false,
                        false,
                        false,
                        List.copyOf(reasons));
            }
            boolean anyMutParam = false;
            for (boolean mp : mutParams) {
                anyMutParam |= mp;
            }
            EnumSet<Effect> effs = EnumSet.noneOf(Effect.class);
            effs.add(Effect.HERMETIC);
            if (!mutReceiver && !anyMutParam) {
                effs.add(Effect.PURE);
            }
            if (deterministic) {
                effs.add(Effect.DETERMINISTIC);
            }
            if (nothrow) {
                effs.add(Effect.NOTHROW);
            }
            if (!mutReceiver && !anyMutParam && deterministic) {
                effs.add(Effect.THREADSAFE);
            }
            boolean isFresh = hasObjectReturn && allReturnsFresh;
            boolean isView = hasObjectReturn && allReturnsAliasThis && !mutReceiver;
            boolean isShallow = mutReceiver && !anyMutParam && !touchedStoredElemCall;
            if (isCtor) {
                mutReceiver = false;
                borrowReceiver = false;
                readsReceiver = false;
                isFresh = allParamsBorrowed(borrowParams);
            }
            EffectSet effectSet =
                    EffectSet.ofInferred(effs, mutReceiver, borrowReceiver, isFresh, terminating);
            return new Result(
                    effectSet,
                    mutReceiver,
                    borrowReceiver,
                    mutParams,
                    borrowParams,
                    readsReceiver,
                    readParams,
                    nonNullRet,
                    isFresh,
                    isView,
                    isShallow,
                    List.copyOf(reasons));
        }

        private Result unconstrainedWithNonNull(
                int pCount, boolean isStaticOrCtor, boolean nonNullRet, List<String> reasons) {
            if (!nonNullRet) {
                return Result.unconstrained(pCount, isStaticOrCtor, reasons);
            }
            boolean[] rp = new boolean[pCount];
            Arrays.fill(rp, true);
            return new Result(
                    EffectSet.EMPTY,
                    false,
                    false,
                    new boolean[pCount],
                    new boolean[pCount],
                    !isStaticOrCtor,
                    rp,
                    true,
                    false,
                    false,
                    false,
                    List.copyOf(reasons));
        }

        Result resolveCalleeResult(Opcode opcode, MethodKey calleeKey, Set<String> reasons) {
            if (calleeKey.ownerInternalName().startsWith("[")
                    && "clone".equals(calleeKey.name())
                    && "()Ljava/lang/Object;".equals(calleeKey.descriptor())) {
                EffectSet es =
                        EffectSet.ofInferred(
                                EnumSet.of(
                                        Effect.PURE,
                                        Effect.HERMETIC,
                                        Effect.DETERMINISTIC,
                                        Effect.NOTHROW,
                                        Effect.THREADSAFE),
                                false,
                                true,
                                true,
                                true);
                return new Result(
                        es,
                        false,
                        true,
                        new boolean[0],
                        new boolean[0],
                        true,
                        new boolean[0],
                        true,
                        true,
                        false,
                        false,
                        List.of());
            }
            Result curated = lookupCuratedOrSeeded(calleeKey);
            if (curated != null) {
                if (reasons != null && !curated.reasons().isEmpty()) {
                    reasons.addAll(curated.reasons());
                }
                return curated;
            }
            if (isClosedCall(
                    opcode,
                    calleeKey.ownerInternalName(),
                    calleeKey.name(),
                    calleeKey.descriptor())) {
                return localResults.get(calleeKey);
            }
            return null;
        }

        Result lookupCuratedOrSeeded(MethodKey key) {
            // 1. Curated axioms (BIP019 §5.1–§5.2; BIP030 skips ... inferred-effect axioms here)
            if (axioms != null && !axioms.isEmpty()) {
                Class<?> cls = loadClass(key.ownerInternalName(), loader);
                if (cls != null) {
                    if ("<init>".equals(key.name())) {
                        Constructor<?> ctor = findReflectedConstructor(cls, key.descriptor());
                        AxiomData.MemberAxiom ax = axioms.constructorAxiom(cls, ctor);
                        if (ax != null && !ax.inferredEffects()) {
                            return resultFromAxiom(
                                    ax,
                                    ctor,
                                    "curated " + ax.ownerClass().getSimpleName() + ".new");
                        }
                    } else {
                        Method m = findReflectedMethod(cls, key.name(), key.descriptor());
                        AxiomData.MemberAxiom ax = axioms.methodAxiom(cls, key.name(), m);
                        if (ax != null && !ax.inferredEffects()) {
                            return resultFromAxiom(
                                    ax,
                                    m,
                                    "curated " + ax.ownerClass().getSimpleName() + "." + ax.name());
                        }
                    }
                }
            }
            return null;
        }

        boolean curatedReturnNonNull(MethodKey key, boolean allowExact) {
            if (axioms == null || axioms.isEmpty() || "<init>".equals(key.name())) {
                return false;
            }
            Class<?> cls = loadClass(key.ownerInternalName(), loader);
            if (cls == null) {
                return false;
            }
            Method m = findReflectedMethod(cls, key.name(), key.descriptor());
            AxiomData.MemberAxiom ax = axioms.methodAxiom(cls, key.name(), m);
            return ax != null
                    && (allowExact || !ax.exact())
                    && ax.returnNullness() == Nullness.NON_NULL;
        }

        private Result resultFromAxiom(AxiomData.MemberAxiom ax, Executable exec, String reason) {
            JavaCallProfile prof = ax.toProfile(exec);
            boolean retNonNull =
                    exec instanceof Constructor<?> || ax.returnNullness() == Nullness.NON_NULL;
            return new Result(
                    prof.effects(),
                    prof.mutReceiver(),
                    prof.borrowReceiver(),
                    prof.mutParams(),
                    prof.borrowParams(),
                    prof.readsReceiver(),
                    prof.readParams(),
                    retNonNull,
                    prof.fresh(),
                    prof.view(),
                    prof.shallow(),
                    List.of(reason));
        }

        private boolean isClosedCall(
                Opcode opcode, String ownerInternal, String methodName, String methodDesc) {
            if (opcode == Opcode.INVOKESTATIC || opcode == Opcode.INVOKESPECIAL) {
                return true;
            }
            if (opcode == Opcode.INVOKEVIRTUAL) {
                Class<?> cls = loadClass(ownerInternal, loader);
                if (cls == null) {
                    return false;
                }
                if (Modifier.isFinal(cls.getModifiers())) {
                    return true;
                }
                Method m = findReflectedMethod(cls, methodName, methodDesc);
                if (m != null
                        && (Modifier.isFinal(m.getModifiers())
                                || Modifier.isPrivate(m.getModifiers()))) {
                    return true;
                }
            }
            return false;
        }

        private MethodModel findMethodModel(MethodKey key) {
            DeclaredMethod found =
                    findDeclaredMethod(
                            key.ownerInternalName(), key.name(), key.descriptor(), loader);
            return found != null ? found.model() : null;
        }

        private boolean isFinalStaticField(String ownerInternal, String fieldName) {
            try {
                Class<?> cls = loadClass(ownerInternal, loader);
                if (cls == null) return false;
                for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
                    try {
                        Field f = c.getDeclaredField(fieldName);
                        return Modifier.isFinal(f.getModifiers())
                                && Modifier.isStatic(f.getModifiers());
                    } catch (NoSuchFieldException ignored) {
                        // Expected/best-effort fallback; ignore.
                    }
                }
                return false;
            } catch (Throwable t) {
                return false;
            }
        }

        private boolean isFinalInstanceField(String ownerInternal, String fieldName) {
            try {
                Class<?> cls = loadClass(ownerInternal, loader);
                if (cls == null) return false;
                for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
                    try {
                        Field f = c.getDeclaredField(fieldName);
                        return Modifier.isFinal(f.getModifiers())
                                && !Modifier.isStatic(f.getModifiers());
                    } catch (NoSuchFieldException ignored) {
                        // Expected/best-effort fallback; ignore.
                    }
                }
                return false;
            } catch (Throwable t) {
                return false;
            }
        }
    }

    // ================================================================ Dataflow ValueLattice for
    // ProvValue

    private static final class ProvLattice
            implements BytecodeDataflowAnalyzer.ValueLattice<ProvValue> {
        private final Session session;
        private final List<ClassDesc> argTypes;

        ProvLattice(Session session, List<ClassDesc> argTypes) {
            this.session = session;
            this.argTypes = argTypes;
        }

        @Override
        public int sizeOf(ProvValue value) {
            return value.size;
        }

        @Override
        public ProvValue newParameterValue(boolean isInstanceMethod, int local, ClassDesc type) {
            if (isInstanceMethod && local == 0) {
                return ProvValue.THIS_VAL;
            }
            int paramIdx = findParamIndex(isInstanceMethod, local);
            return ProvValue.ofParam(paramIdx, type);
        }

        private int findParamIndex(boolean isInstanceMethod, int local) {
            int slot = isInstanceMethod ? 1 : 0;
            for (int i = 0; i < argTypes.size(); i++) {
                if (slot == local) {
                    return i;
                }
                slot += JvmDescriptors.slotSize(argTypes.get(i));
            }
            return MAX_TRACKED_PARAMS;
        }

        @Override
        public ProvValue newEmptyValue(int local) {
            return ProvValue.UNINITIALIZED;
        }

        @Override
        public ProvValue newValue(ClassDesc type) {
            if (type == null) return ProvValue.UNINITIALIZED;
            if (ConstantDescs.CD_void.equals(type)) return null;
            if (type.isPrimitive()) {
                return JvmDescriptors.slotSize(type) == 2 ? ProvValue.CONST_2 : ProvValue.CONST_1;
            }
            return ProvValue.EXTERNAL_NULLABLE;
        }

        @Override
        public ProvValue newOperation(Instruction insn) {
            if (insn instanceof ConstantInstruction ci) {
                if (ci.opcode() == Opcode.ACONST_NULL) {
                    return ProvValue.NULL_VAL;
                }
                boolean nz = BytecodeNothrowRules.isNonZeroConstant(ci);
                if (ci.typeKind() == TypeKind.LONG || ci.typeKind() == TypeKind.DOUBLE) {
                    return nz ? ProvValue.CONST_2_NZ : ProvValue.CONST_2;
                }
                if (ci.constantValue() instanceof DynamicConstantDesc<?> dcd
                        && JvmDescriptors.slotSize(dcd.constantType()) == 2) {
                    return nz ? ProvValue.CONST_2_NZ : ProvValue.CONST_2;
                }
                return nz ? ProvValue.CONST_1_NZ : ProvValue.CONST_1;
            }
            if (insn instanceof FieldInstruction fi && fi.opcode() == Opcode.GETSTATIC) {
                ClassDesc ft = fi.typeSymbol();
                if (ft.isPrimitive()) {
                    return JvmDescriptors.slotSize(ft) == 2 ? ProvValue.CONST_2 : ProvValue.CONST_1;
                }
                boolean nonNull =
                        isNonNullFinalStatic(fi.owner().asInternalName(), fi.name().stringValue());
                return nonNull ? ProvValue.EXTERNAL_NONNULL : ProvValue.EXTERNAL_NULLABLE;
            }
            if (insn instanceof NewObjectInstruction) {
                return ProvValue.FRESH_VAL;
            }
            return ProvValue.CONST_1;
        }

        private boolean isNonNullFinalStatic(String ownerInternal, String name) {
            try {
                Class<?> cls = loadClass(ownerInternal, session.loader);
                if (cls == null) return false;
                Field f = cls.getDeclaredField(name);
                if (Modifier.isStatic(f.getModifiers())
                        && Modifier.isFinal(f.getModifiers())
                        && Modifier.isPublic(f.getModifiers())) {
                    return f.get(null) != null;
                }
            } catch (Throwable ignored) {
                // Expected/best-effort fallback; ignore.
            }
            return false;
        }

        @Override
        public ProvValue copyOperation(Instruction insn, ProvValue value) {
            if (insn instanceof LoadInstruction li && li.typeKind() == TypeKind.REFERENCE) {
                return value.withSourceLocalSlot(li.slot());
            }
            if (insn instanceof StoreInstruction) {
                return value.withSourceLocalSlot(-1);
            }
            return value;
        }

        @Override
        public ProvValue unaryOperation(Instruction insn, ProvValue value) {
            if (insn instanceof OperatorInstruction oi) {
                return (oi.opcode() == Opcode.LNEG || oi.opcode() == Opcode.DNEG)
                        ? ProvValue.CONST_2
                        : ProvValue.CONST_1;
            }
            if (insn instanceof ConvertInstruction ci) {
                boolean nz = BytecodeNothrowRules.isNonZeroConvert(ci, value.knownNonZero);
                return (ci.toType() == TypeKind.LONG || ci.toType() == TypeKind.DOUBLE)
                        ? (nz ? ProvValue.CONST_2_NZ : ProvValue.CONST_2)
                        : (nz ? ProvValue.CONST_1_NZ : ProvValue.CONST_1);
            }
            if (insn instanceof NewPrimitiveArrayInstruction
                    || insn instanceof NewReferenceArrayInstruction) {
                return ProvValue.FRESH_VAL;
            }
            if (insn instanceof TypeCheckInstruction tci && tci.opcode() == Opcode.INSTANCEOF) {
                return value.sourceLocalSlot >= 0
                        ? ProvValue.ofInstanceOf(value.sourceLocalSlot, tci.type().asSymbol())
                        : ProvValue.CONST_1;
            }
            if (insn instanceof TypeCheckInstruction tci && tci.opcode() == Opcode.CHECKCAST) {
                return value; // preserves provenance, nullness, and sourceLocalSlot
            }
            if (insn instanceof FieldInstruction fi && fi.opcode() == Opcode.GETFIELD) {
                ClassDesc ft = fi.typeSymbol();
                if (ft.isPrimitive()) {
                    return JvmDescriptors.slotSize(ft) == 2 ? ProvValue.CONST_2 : ProvValue.CONST_1;
                }
                long bits = value.provBits;
                if ((bits & PROV_THIS) != 0) {
                    bits |= PROV_STORED_ELEM;
                }
                return ProvValue.of(1, bits, true);
            }
            return ProvValue.CONST_1;
        }

        @Override
        public ProvValue binaryOperation(Instruction insn, ProvValue value1, ProvValue value2) {
            if (insn instanceof ArrayLoadInstruction ali) {
                return switch (ali.opcode()) {
                    case LALOAD, DALOAD -> ProvValue.CONST_2;
                    case AALOAD -> {
                        long bits = value1.provBits;
                        if ((bits & PROV_THIS) != 0) {
                            bits |= PROV_STORED_ELEM;
                        }
                        yield ProvValue.of(1, bits, true);
                    }
                    default -> ProvValue.CONST_1;
                };
            }
            if (insn instanceof OperatorInstruction oi) {
                boolean nz =
                        BytecodeNothrowRules.isNonZeroBinary(
                                oi, value1.knownNonZero, value2.knownNonZero);
                return switch (oi.opcode()) {
                    case LADD,
                            DADD,
                            LSUB,
                            DSUB,
                            LMUL,
                            DMUL,
                            LDIV,
                            DDIV,
                            LREM,
                            DREM,
                            LSHL,
                            LSHR,
                            LUSHR,
                            LAND,
                            LOR,
                            LXOR ->
                            nz ? ProvValue.CONST_2_NZ : ProvValue.CONST_2;
                    default -> nz ? ProvValue.CONST_1_NZ : ProvValue.CONST_1;
                };
            }
            if (insn instanceof FieldInstruction) {
                return null;
            }
            return ProvValue.CONST_1;
        }

        @Override
        public ProvValue ternaryOperation(
                Instruction insn, ProvValue value1, ProvValue value2, ProvValue value3) {
            return null;
        }

        @Override
        public ProvValue naryOperation(Instruction insn, List<ProvValue> values) {
            if (insn instanceof NewMultiArrayInstruction) {
                return ProvValue.FRESH_VAL;
            }
            if (insn instanceof InvokeDynamicInstruction indy) {
                ClassDesc ret = indy.typeSymbol().returnType();
                if (ConstantDescs.CD_void.equals(ret)) return null;
                if (ret.isPrimitive()) {
                    return JvmDescriptors.slotSize(ret) == 2
                            ? ProvValue.CONST_2
                            : ProvValue.CONST_1;
                }
                String bsmOwner = JvmDescriptors.internalNameOf(indy.bootstrapMethod().owner());
                if ("java/lang/invoke/StringConcatFactory".equals(bsmOwner)) {
                    return ProvValue.FRESH_VAL;
                }
                if ("java/lang/invoke/LambdaMetafactory".equals(bsmOwner)) {
                    // Non-capturing LambdaMetafactory sites (0 captured arguments, e.g.
                    // Map.Entry.comparingByKey()) bind a cached static singleton (`PROV_CONST`),
                    // whereas capturing sites allocate a fresh lambda instance whose captured
                    // arguments are already marked escaping via `borrowParams` (BIP032 J1).
                    return values.isEmpty()
                            ? ProvValue.of(1, PROV_CONST, false)
                            : ProvValue.FRESH_VAL;
                }
                return ProvValue.EXTERNAL_NULLABLE;
            }
            InvokeInstruction ii = (InvokeInstruction) insn;
            ClassDesc ret = ii.typeSymbol().returnType();
            if (ConstantDescs.CD_void.equals(ret)) return null;
            if (ret.isPrimitive()) {
                return JvmDescriptors.slotSize(ret) == 2 ? ProvValue.CONST_2 : ProvValue.CONST_1;
            }

            MethodKey calleeKey =
                    new MethodKey(
                            ii.owner().asInternalName(),
                            ii.name().stringValue(),
                            ii.type().stringValue());
            Result res = session.resolveCalleeResult(ii.opcode(), calleeKey, null);
            if (res == null) {
                return session.curatedReturnNonNull(calleeKey, false)
                        ? ProvValue.EXTERNAL_NONNULL
                        : ProvValue.EXTERNAL_NULLABLE;
            }
            boolean mayBeNull = !res.returnNonNull();
            if (res.fresh() || res.effects().uniqueResult()) {
                return ProvValue.of(1, PROV_FRESH, mayBeNull);
            }
            if (res.effects().isHermetic() && res.effects().isDeterministic()) {
                long bits = 0L;
                for (ProvValue v : values) {
                    bits |= v.provBits;
                }
                if (bits == 0L) {
                    // Zero-arg / primitive-arg pure callees that did not prove `fresh` (e.g.
                    // Collections.reverseOrder, Collections.emptyList) may return a shared static
                    // singleton (`PROV_CONST`), never `PROV_FRESH` (BIP032 J1).
                    bits = PROV_CONST;
                }
                return ProvValue.of(1, bits, mayBeNull);
            }
            return ProvValue.of(1, PROV_EXTERNAL, mayBeNull);
        }

        @Override
        public void refineBranch(
                BranchInstruction insn,
                ProvValue condValue,
                BytecodeDataflowAnalyzer.Frame<ProvValue> takenFrame,
                BytecodeDataflowAnalyzer.Frame<ProvValue> fallthroughFrame)
                throws BytecodeDataflowAnalyzer.AnalysisException {
            if (condValue.instanceOfSlot >= 0 && condValue.instanceOfTarget != null) {
                BytecodeDataflowAnalyzer.Frame<ProvValue> trueFrame =
                        insn.opcode() == Opcode.IFNE
                                ? takenFrame
                                : (insn.opcode() == Opcode.IFEQ ? fallthroughFrame : null);
                if (trueFrame != null) {
                    trueFrame.addTypeFact(condValue.instanceOfSlot, condValue.instanceOfTarget);
                    ProvValue local = trueFrame.getLocal(condValue.instanceOfSlot);
                    if (local != null && local.mayBeNull) {
                        trueFrame.setLocal(condValue.instanceOfSlot, local.withNonNull());
                    }
                }
            }
        }

        @Override
        public ProvValue onSlotOverwritten(int clearedSlot, ProvValue value) {
            return (value.sourceLocalSlot == clearedSlot || value.instanceOfSlot == clearedSlot)
                    ? value.clearSlotRef(clearedSlot)
                    : value;
        }

        @Override
        public ProvValue merge(ProvValue v1, ProvValue v2) {
            if (v1.equals(v2)) return v1;
            int sz = v1.size == v2.size ? v1.size : 1;
            int srcSlot =
                    v1.sourceLocalSlot >= 0 && v1.sourceLocalSlot == v2.sourceLocalSlot
                            ? v1.sourceLocalSlot
                            : -1;
            int instSlot =
                    v1.instanceOfSlot >= 0
                                    && v1.instanceOfSlot == v2.instanceOfSlot
                                    && Objects.equals(v1.instanceOfTarget, v2.instanceOfTarget)
                            ? v1.instanceOfSlot
                            : -1;
            ClassDesc instTarget = instSlot >= 0 ? v1.instanceOfTarget : null;
            return new ProvValue(
                    sz,
                    v1.provBits | v2.provBits,
                    v1.mayBeNull | v2.mayBeNull,
                    v1.knownNonZero && v2.knownNonZero,
                    srcSlot,
                    instSlot,
                    instTarget);
        }
    }

    // ================================================================ Helpers

    private static void markParamBits(long provBits, boolean[] target) {
        long pBits = provBits >>> PROV_PARAM_SHIFT;
        int idx = 0;
        while (pBits != 0L && idx < target.length) {
            if ((pBits & 1L) != 0L) {
                target[idx] = true;
            }
            pBits >>>= 1;
            idx++;
        }
    }

    private static void clearParamBits(long provBits, boolean[] target) {
        long pBits = provBits >>> PROV_PARAM_SHIFT;
        int idx = 0;
        while (pBits != 0L && idx < target.length) {
            if ((pBits & 1L) != 0L) {
                target[idx] = false;
            }
            pBits >>>= 1;
            idx++;
        }
    }

    private static boolean allParamsBorrowed(boolean[] borrowParams) {
        for (boolean b : borrowParams) {
            if (!b) return false;
        }
        return true;
    }

    /** A method body and the internal name of the class that declares it. */
    record DeclaredMethod(String owner, MethodModel model) {}

    /** The method {@code owner} declares or inherits from a superclass, or null. */
    static DeclaredMethod findDeclaredMethod(
            String owner, String name, String descriptor, ClassLoader loader) {
        String current = owner;
        while (current != null) {
            ClassModel cm = loadClassModel(current, loader);
            if (cm == null) {
                return null;
            }
            for (MethodModel mm : cm.methods()) {
                if (mm.methodName().stringValue().equals(name)
                        && mm.methodType().stringValue().equals(descriptor)) {
                    return new DeclaredMethod(current, mm);
                }
            }
            current =
                    "<init>".equals(name)
                            ? null
                            : cm.superclass().map(c -> c.asInternalName()).orElse(null);
        }
        return null;
    }

    public static ClassModel loadClassModel(String ownerInternal, ClassLoader loader) {
        Map<String, Optional<ClassModel>> localByName;
        if (loader == null) {
            localByName = THREAD_BOOTSTRAP_CLASS_MODELS.get();
        } else {
            localByName =
                    THREAD_LOADER_CLASS_MODELS.get().computeIfAbsent(loader, k -> new HashMap<>());
        }
        Optional<ClassModel> localHit = localByName.get(ownerInternal);
        if (localHit != null) {
            return localHit.orElse(null);
        }
        Map<String, Optional<byte[]>> byName;
        if (loader == null) {
            byName = BOOTSTRAP_CLASS_BYTES;
        } else {
            synchronized (CLASS_BYTES_CACHES) {
                byName = CLASS_BYTES_CACHES.computeIfAbsent(loader, k -> new ConcurrentHashMap<>());
            }
        }
        Optional<byte[]> cached = byName.get(ownerInternal);
        byte[] bytes;
        if (cached != null) {
            bytes = cached.orElse(null);
        } else {
            bytes = loadClassBytes(ownerInternal, loader);
            if (bytes == null) {
                byName.put(ownerInternal, Optional.empty());
                localByName.put(ownerInternal, Optional.empty());
                return null;
            }
            Optional<byte[]> existing = byName.putIfAbsent(ownerInternal, Optional.of(bytes));
            if (existing != null) {
                bytes = existing.orElse(null);
            }
        }
        if (bytes == null) {
            localByName.put(ownerInternal, Optional.empty());
            return null;
        }
        ClassModel cm = CLASS_FILE.parse(bytes);
        localByName.put(ownerInternal, Optional.of(cm));
        return cm;
    }

    private static byte[] loadClassBytes(String ownerInternal, ClassLoader loader) {
        String resource = ownerInternal + ".class";
        ClassLoader cl = loader != null ? loader : BytecodeEffectAnalyzer.class.getClassLoader();
        try (InputStream in =
                cl != null
                        ? cl.getResourceAsStream(resource)
                        : ClassLoader.getSystemResourceAsStream(resource)) {
            if (in == null) {
                return null;
            }
            return in.readAllBytes();
        } catch (IOException e) {
            return null;
        }
    }

    public static Class<?> loadClass(String internalName, ClassLoader loader) {
        try {
            String binary = internalName.replace('/', '.');
            return loader != null ? Class.forName(binary, false, loader) : Class.forName(binary);
        } catch (Throwable t) {
            return null;
        }
    }

    public static Method findReflectedMethod(Class<?> cls, String name, String desc) {
        int expectedParams = JvmDescriptors.parameterCount(desc);
        for (Method m : cls.getMethods()) {
            if (m.getParameterCount() == expectedParams
                    && m.getName().equals(name)
                    && JvmDescriptors.methodDescriptor(m).equals(desc)) {
                return m;
            }
        }
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (m.getParameterCount() == expectedParams
                        && m.getName().equals(name)
                        && JvmDescriptors.methodDescriptor(m).equals(desc)) {
                    return m;
                }
            }
        }
        return null;
    }

    public static Constructor<?> findReflectedConstructor(Class<?> cls, String desc) {
        int expectedParams = JvmDescriptors.parameterCount(desc);
        for (Constructor<?> c : cls.getDeclaredConstructors()) {
            if (c.getParameterCount() == expectedParams
                    && JvmDescriptors.constructorDescriptor(c).equals(desc)) {
                return c;
            }
        }
        return null;
    }
}
