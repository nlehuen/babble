package org.babblelang.tests.escape;

import java.io.StringWriter;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.math.BigInteger;
import java.nio.CharBuffer;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.AbstractMap;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Hashtable;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.ListIterator;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.NavigableSet;
import java.util.Objects;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Properties;
import java.util.Queue;
import java.util.Random;
import java.util.SequencedCollection;
import java.util.SequencedMap;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.StringTokenizer;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.WeakHashMap;
import java.util.function.Supplier;
import org.babblelang.analysis.AxiomChecker;
import org.babblelang.analysis.BuiltinAxioms;
import org.babblelang.analysis.CuratedAxiomValidation;
import org.babblelang.analysis.interop.AxiomData;
import org.babblelang.analysis.interop.AxiomRegistry;
import org.babblelang.analysis.interop.BytecodeEffectAnalyzer;
import org.babblelang.analysis.interop.HostEffects;
import org.babblelang.analysis.interop.JavaEffectResolver;
import org.babblelang.analysis.interop.JavaNullability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.JavaCallProfile;
import org.babblelang.analysis.model.Nullness;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.effects.Effect;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Tier-3 Java axiom & {@link BytecodeEffectAnalyzer} soundness property suite ({@code BIP032-I1},
 * §5.5 {@code J1}/{@code J2}, §6.3 item 3).
 *
 * <p>Cross-checks {@link BuiltinAxioms} ({@code curated.ba} and {@code builtins.ba}), {@link
 * BytecodeEffectAnalyzer}, {@link BytecodeEffectAnalyzer#isAtLeastAsStrongAs}, {@link
 * JavaEffectResolver}, and {@link JavaNullability} against actual reflective JDK execution over
 * adversarial boundary domains across {@code java.lang}, {@code java.util}, {@code java.io}, {@code
 * java.math}, {@code java.nio}, {@code java.time}, and synthetic adversarial Java fixtures.
 */
public class AxiomSoundnessTestCase {

    private static final int SAMPLES_PER_EXECUTABLE = 10;

    /**
     * In-memory curated {@code java.base} classes across {@code java.lang}, {@code java.util},
     * {@code java.io}, {@code java.math}, {@code java.nio}, and {@code java.time}. Explicitly
     * excludes OS/filesystem/network/process/thread entry points ({@code BIP032-D5}).
     */
    private static final List<Class<?>> CURATED_JAVA_BASE_CLASSES =
            List.of(
                    Boolean.class,
                    Byte.class,
                    Short.class,
                    Integer.class,
                    Long.class,
                    Float.class,
                    Double.class,
                    Character.class,
                    String.class,
                    StringBuilder.class,
                    StringBuffer.class,
                    CharSequence.class,
                    Comparable.class,
                    Iterable.class,
                    Math.class,
                    StrictMath.class,
                    Object.class,
                    Throwable.class,
                    Error.class,
                    ArithmeticException.class,
                    AbstractMap.SimpleEntry.class,
                    AbstractMap.SimpleImmutableEntry.class,
                    ArrayDeque.class,
                    ArrayList.class,
                    Arrays.class,
                    Collection.class,
                    Collections.class,
                    Comparator.class,
                    Deque.class,
                    HashMap.class,
                    HashSet.class,
                    Hashtable.class,
                    IdentityHashMap.class,
                    Iterator.class,
                    LinkedHashMap.class,
                    LinkedHashSet.class,
                    LinkedList.class,
                    List.class,
                    ListIterator.class,
                    Locale.class,
                    Map.class,
                    Map.Entry.class,
                    NavigableMap.class,
                    NavigableSet.class,
                    Objects.class,
                    Optional.class,
                    PriorityQueue.class,
                    Properties.class,
                    Queue.class,
                    SequencedCollection.class,
                    SequencedMap.class,
                    Set.class,
                    SortedMap.class,
                    SortedSet.class,
                    StringTokenizer.class,
                    TreeMap.class,
                    TreeSet.class,
                    WeakHashMap.class,
                    StringWriter.class,
                    BigInteger.class,
                    CharBuffer.class,
                    DayOfWeek.class,
                    LocalDate.class);

    /**
     * Methods on otherwise in-memory classes that block threads, trigger GC, read system properties
     * or wall-clock/default-zone state, or allocate enormous multi-megabyte buffers when given
     * {@code Integer.MAX_VALUE}.
     */
    private static final Set<String> SKIPPED_HOST_OR_BLOCKING_METHODS =
            Set.of(
                    "wait",
                    "notify",
                    "notifyAll",
                    "getInteger",
                    "getLong",
                    "getBoolean",
                    "now",
                    "parallelSort",
                    "parallelPrefix",
                    "parallelSetAll");

    @BeforeAll
    static void checkPrimaryLeg() {
        EscapeConfig.assumePrimarySurefireLeg();
    }

    @Test
    public void curatedJavaBaseAxiomsAndBytecodeProfilesHoldAtRuntime() {
        AxiomRegistry registry = AxiomRegistry.standard();
        JavaEffectResolver resolver =
                new JavaEffectResolver(
                        HostEffects.DEFAULT, null, () -> AxiomData.AxiomTable.EMPTY, m -> null);
        Random rng = new Random(EscapeConfig.DEFAULT_SEED);
        List<String> violations = new ArrayList<>();
        int checkedExecutables = 0;
        int checkedInvocations = 0;
        int checkedAlgebraicProps = 0;

        for (Class<?> cls : CURATED_JAVA_BASE_CLASSES) {
            if (!cls.isInterface() && !Modifier.isAbstract(cls.getModifiers())) {
                for (Constructor<?> ctor : cls.getConstructors()) {
                    if (ctor.isSynthetic() || !areAllTypesSupported(ctor.getParameterTypes())) {
                        continue;
                    }
                    JavaCallProfile profile = resolver.resolveJavaConstructorProfile(cls, ctor);
                    if (profile.effects().isIO() || profile.effects().isUnconstrained()) {
                        continue;
                    }
                    checkedExecutables++;
                    checkedInvocations +=
                            verifyConstructorSamples(cls, ctor, profile, rng, violations);
                }
            }

            for (Method method : cls.getMethods()) {
                if (method.isSynthetic()
                        || method.isBridge()
                        || SKIPPED_HOST_OR_BLOCKING_METHODS.contains(method.getName())) {
                    continue;
                }
                boolean isStatic = Modifier.isStatic(method.getModifiers());
                if (!isStatic && !isReceiverSupported(cls)) {
                    continue;
                }
                if (!areAllTypesSupported(method.getParameterTypes())) {
                    continue;
                }
                JavaCallProfile profile =
                        resolver.resolveJavaMethodProfile(cls, method.getName(), method);
                if (profile.effects().isIO() || profile.effects().isUnconstrained()) {
                    continue;
                }
                checkedExecutables++;
                checkedInvocations +=
                        verifyMethodSamples(cls, method, profile, registry, rng, violations);
                checkedAlgebraicProps +=
                        verifyAlgebraicAndFoldableLaws(
                                cls, method, profile, registry, rng, violations);
            }
        }

        Assertions.assertTrue(
                checkedExecutables >= 400,
                "Expected >= 400 curated/analyzed java.base executables, checked "
                        + checkedExecutables);
        Assertions.assertTrue(
                checkedInvocations >= 3_000,
                "Expected >= 3,000 reflective property invocations, checked " + checkedInvocations);
        Assertions.assertTrue(
                checkedAlgebraicProps >= 25,
                "Expected >= 25 curated algebraic property checks, checked "
                        + checkedAlgebraicProps);
        Assertions.assertEquals(List.of(), violations, "Java axiom/bytecode soundness violations");
    }

    @Test
    public void classImmutabilityUnorderedAndSupertypeLiskovInvariantsHold() throws Exception {
        BuiltinAxioms std = BuiltinAxioms.standard();
        AxiomRegistry reg = std.registry();
        JavaEffectResolver resolver =
                new JavaEffectResolver(
                        HostEffects.DEFAULT, null, () -> AxiomData.AxiomTable.EMPTY, m -> null);
        List<String> violations = new ArrayList<>();

        // 1. Every curated `immutable` Java class has zero public non-static mutable fields and
        //    zero mutating public instance methods.
        Set<Class<?>> allCuratedClasses = new LinkedHashSet<>(CURATED_JAVA_BASE_CLASSES);
        for (String pkg : CuratedAxiomValidation.discoverCuratedPackages()) {
            AxiomData.AxiomTable table = reg.loadPackage(pkg);
            allCuratedClasses.addAll(table.membersByOwner().keySet());
        }
        int immutableClassesChecked = 0;
        for (Class<?> cls : allCuratedClasses) {
            if (!reg.isDeeplyImmutable(cls)) {
                continue;
            }
            immutableClassesChecked++;
            for (java.lang.reflect.Field f : cls.getFields()) {
                if (!Modifier.isStatic(f.getModifiers()) && !Modifier.isFinal(f.getModifiers())) {
                    violations.add("Immutable class has mutable public field: " + f);
                }
            }
            for (Method m : cls.getMethods()) {
                if (Modifier.isStatic(m.getModifiers()) || m.isBridge() || m.isSynthetic()) {
                    continue;
                }
                JavaCallProfile prof = resolver.resolveJavaMethodProfile(cls, m.getName(), m);
                if (!prof.effects().isUnconstrained()
                        && !prof.effects().isIO()
                        && prof.mutReceiver()) {
                    violations.add("Immutable class has mutReceiver method: " + m);
                }
            }
        }
        Assertions.assertTrue(
                immutableClassesChecked >= 3,
                "Expected curated immutable classes, checked " + immutableClassesChecked);

        // 2. `unordered` is direct-class-only (never inherited by LinkedHashMap / LinkedHashSet).
        Assertions.assertTrue(reg.isUnordered(HashMap.class));
        Assertions.assertTrue(reg.isUnordered(HashSet.class));
        Assertions.assertTrue(reg.isUnordered(Hashtable.class));
        Assertions.assertTrue(reg.isUnordered(IdentityHashMap.class));
        Assertions.assertTrue(reg.isUnordered(WeakHashMap.class));
        Assertions.assertTrue(reg.isUnordered(Properties.class));
        Assertions.assertFalse(reg.isUnordered(LinkedHashMap.class));
        Assertions.assertFalse(reg.isUnordered(LinkedHashSet.class));
        Assertions.assertFalse(reg.isUnordered(TreeMap.class));
        Assertions.assertFalse(reg.isUnordered(TreeSet.class));
        Assertions.assertFalse(reg.isUnordered(ArrayList.class));

        // 3. Curated subclass effect weakenings are detected by `violatesSupertypeEffects`.
        Assertions.assertTrue(
                reg.violatesSupertypeEffects(LinkedHashMap.class, Map.class),
                "LinkedHashMap.get is mut whereas Map.get is const");
        Assertions.assertTrue(
                reg.violatesSupertypeEffects(WeakHashMap.class, Map.class),
                "WeakHashMap reads are volatile mut whereas Map reads are pure");
        Assertions.assertTrue(
                reg.violatesSupertypeEffects(IdentityHashMap.class, Map.class),
                "IdentityHashMap lookups are volatile whereas Map lookups are deterministic");
        Assertions.assertTrue(
                reg.violatesSupertypeEffects(java.util.Scanner.class, Iterator.class),
                "Scanner.hasNext/next are io whereas Iterator is hermetic");
        Assertions.assertTrue(
                reg.violatesSupertypeEffects(java.util.ServiceLoader.class, Iterable.class),
                "ServiceLoader.iterator is io whereas Iterable.iterator is pure view");
        Assertions.assertFalse(reg.violatesSupertypeEffects(ArrayList.class, List.class));

        // 4. Regression (BIP032-I1): HeapByteMappedRegion has mutable `closed` state and wraps a
        //    caller-supplied `byte[]` without copying, so it must NOT be `immutable`, its
        //    `close()` must be `io`, and its constructors / `MappedFiles.fromBytes` must require
        //    `const shared` byte arrays so mutable arrays cannot alias a frozen region.
        Assertions.assertFalse(
                reg.isDeeplyImmutable(org.babblelang.runtime.jvm.mmap.HeapByteMappedRegion.class));
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.getContext().setErrorWriter(new StringWriter());
        Assertions.assertThrows(
                org.babblelang.engine.TypeCheckException.class,
                () ->
                        engine.eval(
                                """
                                def org = import("org")
                                def H = type org.babblelang.runtime.jvm.mmap.HeapByteMappedRegion
                                def sneakClose = fn (r: H): int -> (r.close(); 0)
                                """));
        Assertions.assertThrows(
                org.babblelang.engine.TypeCheckException.class,
                () ->
                        engine.eval(
                                """
                                def org = import("org")
                                def ctor = org.babblelang.runtime.jvm.mmap.HeapByteMappedRegion
                                def arr = (array of byte).of(byte(10))
                                def reg = freeze(ctor(arr))
                                arr.at(0) = byte(99)
                                reg.getByte(0L)
                                """));

        Assertions.assertEquals(List.of(), violations);
    }

    @Test
    public void bytecodeAnalyzerAndIsAtLeastAsStrongAsSoundOnAdversarialFixtures()
            throws Exception {
        AxiomRegistry reg = AxiomRegistry.standard();

        // 1. Open abstract & interface default methods must NOT be analyzed as closed roots (J1).
        Method ifaceDefault =
                AxiomSoundnessFixtures.OpenHookInterface.class.getMethod(
                        "defaultCompute", int.class);
        Assertions.assertSame(
                BytecodeEffectAnalyzer.Result.UNCONSTRAINED,
                BytecodeEffectAnalyzer.analyze(ifaceDefault, reg));

        Method abstractTemplate =
                AxiomSoundnessFixtures.AbstractTemplateBase.class.getMethod(
                        "templateRun", int.class);
        Assertions.assertSame(
                BytecodeEffectAnalyzer.Result.UNCONSTRAINED,
                BytecodeEffectAnalyzer.analyze(abstractTemplate, reg));

        // A concrete subclass may override ConcreteOpenParent.pureInBase with impure effects, so
        // no contract relies on the parent's body (BIP054-I3, java_fact_tiers.batest.md), and the
        // subclass stays usable as its parent (J1/J3).
        Assertions.assertFalse(
                reg.violatesSupertypeEffects(
                        AxiomSoundnessFixtures.ImpureOverridingChild.class,
                        AxiomSoundnessFixtures.ConcreteOpenParent.class));

        // 2. Freshness vs cached / aliased returns (J1).
        Class<?> pf = AxiomSoundnessFixtures.ProvenanceAndNullFixtures.class;
        BytecodeEffectAnalyzer.Result alwaysFresh =
                BytecodeEffectAnalyzer.analyze(pf.getMethod("alwaysFresh", int.class), reg);
        Assertions.assertTrue(alwaysFresh.fresh());
        Assertions.assertTrue(alwaysFresh.returnNonNull());
        Assertions.assertTrue(alwaysFresh.effects().isPure());
        Assertions.assertTrue(alwaysFresh.effects().isNothrow());

        BytecodeEffectAnalyzer.Result freshOrSingleton =
                BytecodeEffectAnalyzer.analyze(
                        pf.getMethod("freshOrSingleton", boolean.class, int.class), reg);
        Assertions.assertFalse(
                freshOrSingleton.fresh(), "Returning static singleton on one branch is not fresh");

        BytecodeEffectAnalyzer.Result freshOrParam =
                BytecodeEffectAnalyzer.analyze(
                        pf.getMethod(
                                "freshOrParam",
                                boolean.class,
                                AxiomSoundnessFixtures.Payload.class),
                        reg);
        Assertions.assertFalse(
                freshOrParam.fresh(), "Returning parameter alias on one branch is not fresh");

        BytecodeEffectAnalyzer.Result lazySingleton =
                BytecodeEffectAnalyzer.analyze(pf.getMethod("lazyStaticSingleton"), reg);
        Assertions.assertFalse(lazySingleton.effects().isPure());
        Assertions.assertFalse(lazySingleton.effects().isHermetic());
        Assertions.assertFalse(lazySingleton.effects().isDeterministic());
        Assertions.assertFalse(lazySingleton.fresh());

        BytecodeEffectAnalyzer.Result freshOrThis =
                BytecodeEffectAnalyzer.analyze(
                        AxiomSoundnessFixtures.ReceiverHolder.class.getMethod(
                                "freshOrThis", boolean.class),
                        reg);
        Assertions.assertFalse(
                freshOrThis.fresh(), "Returning `this` on one branch must not be marked fresh");

        // 3. Static mutable state, ThreadLocal, synchronized (J1).
        BytecodeEffectAnalyzer.Result readGlobal =
                BytecodeEffectAnalyzer.analyze(pf.getMethod("readMutableGlobal", int.class), reg);
        Assertions.assertFalse(readGlobal.effects().isDeterministic());

        BytecodeEffectAnalyzer.Result writeGlobal =
                BytecodeEffectAnalyzer.analyze(pf.getMethod("writeMutableGlobal", int.class), reg);
        Assertions.assertFalse(writeGlobal.effects().isPure());
        Assertions.assertFalse(writeGlobal.effects().isHermetic());

        BytecodeEffectAnalyzer.Result readTl =
                BytecodeEffectAnalyzer.analyze(pf.getMethod("readThreadLocal", int.class), reg);
        Assertions.assertFalse(readTl.effects().isDeterministic());

        BytecodeEffectAnalyzer.Result syncMethod =
                BytecodeEffectAnalyzer.analyze(
                        pf.getMethod("synchronizedPureBody", int.class), reg);
        Assertions.assertFalse(syncMethod.effects().isPure());
        Assertions.assertFalse(syncMethod.effects().isDeterministic());

        // 4. Nullability joins & JSpecify @NullMarked / @Nullable annotations (J1/J2).
        Method nonNullOrNull = pf.getMethod("nonNullOrNull", boolean.class);
        Assertions.assertFalse(BytecodeEffectAnalyzer.analyze(nonNullOrNull, reg).returnNonNull());
        Assertions.assertNotEquals(
                Nullness.NON_NULL, JavaNullability.returnNullness(nonNullOrNull));

        Method bothNonNull = pf.getMethod("bothBranchesNonNull", boolean.class);
        Assertions.assertTrue(BytecodeEffectAnalyzer.analyze(bothNonNull, reg).returnNonNull());
        Assertions.assertEquals(Nullness.NON_NULL, JavaNullability.returnNullness(bothNonNull));

        Method nmEcho =
                AxiomSoundnessFixtures.NullMarkedSample.class.getMethod(
                        "echo", String.class, String.class);
        Assertions.assertEquals(Nullness.NON_NULL, JavaNullability.returnNullness(nmEcho));
        Assertions.assertEquals(Nullness.NON_NULL, JavaNullability.parameterNullness(nmEcho, 0));
        Assertions.assertEquals(Nullness.NULLABLE, JavaNullability.parameterNullness(nmEcho, 1));

        Method nmMaybe =
                AxiomSoundnessFixtures.NullMarkedSample.class.getMethod(
                        "maybeFind", boolean.class, String.class);
        Assertions.assertEquals(Nullness.NULLABLE, JavaNullability.returnNullness(nmMaybe));
        Assertions.assertEquals(Nullness.NON_NULL, JavaNullability.parameterNullness(nmMaybe, 1));

        // 5. Parameter borrowing vs mutation vs escaping (J1).
        BytecodeEffectAnalyzer.Result roParam =
                BytecodeEffectAnalyzer.analyze(
                        pf.getMethod("readOnlyParam", AxiomSoundnessFixtures.Payload.class), reg);
        Assertions.assertFalse(roParam.mutParams()[0]);
        Assertions.assertTrue(roParam.borrowParams()[0]);

        BytecodeEffectAnalyzer.Result mutParam =
                BytecodeEffectAnalyzer.analyze(
                        pf.getMethod(
                                "mutateParamField",
                                AxiomSoundnessFixtures.Payload.class,
                                int.class),
                        reg);
        Assertions.assertTrue(mutParam.mutParams()[0]);
        Assertions.assertFalse(mutParam.effects().isPure());

        BytecodeEffectAnalyzer.Result mutArr =
                BytecodeEffectAnalyzer.analyze(pf.getMethod("mutateArrayParam", int[].class), reg);
        Assertions.assertTrue(mutArr.mutParams()[0]);
        Assertions.assertFalse(mutArr.effects().isPure());

        BytecodeEffectAnalyzer.Result escapeStatic =
                BytecodeEffectAnalyzer.analyze(
                        pf.getMethod("escapeParamToStatic", Object.class), reg);
        Assertions.assertFalse(escapeStatic.effects().isHermetic());
        Assertions.assertFalse(escapeStatic.borrowParams()[0]);

        BytecodeEffectAnalyzer.Result escapeField =
                BytecodeEffectAnalyzer.analyze(
                        AxiomSoundnessFixtures.ReceiverHolder.class.getMethod(
                                "storeIntoField", Object.class),
                        reg);
        Assertions.assertTrue(escapeField.mutReceiver());
        Assertions.assertFalse(escapeField.borrowParams()[0]);

        // 6. Exception & java.lang.Error paths (J1).
        Assertions.assertFalse(
                BytecodeEffectAnalyzer.analyze(pf.getMethod("intDivide", int.class, int.class), reg)
                        .effects()
                        .isNothrow());
        Assertions.assertFalse(
                BytecodeEffectAnalyzer.analyze(
                                pf.getMethod("arrayRead", int[].class, int.class), reg)
                        .effects()
                        .isNothrow());
        Assertions.assertFalse(
                BytecodeEffectAnalyzer.analyze(pf.getMethod("unsafeCast", Object.class), reg)
                        .effects()
                        .isNothrow());
        Assertions.assertFalse(
                BytecodeEffectAnalyzer.analyze(
                                pf.getMethod("catchRuntimeButThrowError", boolean.class), reg)
                        .effects()
                        .isNothrow(),
                "AssertionError escapes catch(RuntimeException) and must not be nothrow");

        // 7. Generic bridge method consistency.
        Method concreteProduce =
                AxiomSoundnessFixtures.StringProducerBridge.class.getMethod(
                        "produce", String.class);
        Method bridgeProduce =
                AxiomSoundnessFixtures.StringProducerBridge.class.getMethod(
                        "produce", Object.class);
        Assertions.assertTrue(bridgeProduce.isBridge());
        Assertions.assertFalse(
                BytecodeEffectAnalyzer.analyze(bridgeProduce, reg).effects().isNothrow(),
                "Erased bridge method contains CHECKCAST and must not claim nothrow");
        Assertions.assertTrue(BytecodeEffectAnalyzer.analyze(concreteProduce, reg).returnNonNull());

        // 8. Truncation limits: MAX_CALL_DEPTH (12), MAX_CALL_GRAPH_NODES (64), mutual SCCs.
        Class<?> tl = AxiomSoundnessFixtures.TruncationLimits.class;
        BytecodeEffectAnalyzer.Result deepRes =
                BytecodeEffectAnalyzer.analyze(tl.getMethod("deep0", int.class), reg);
        Assertions.assertFalse(
                deepRes.effects().isPure(),
                "Exceeded MAX_CALL_DEPTH must fall back conservatively, never claiming pure");
        Assertions.assertFalse(deepRes.effects().isHermetic());
        Assertions.assertFalse(deepRes.effects().isNothrow());

        BytecodeEffectAnalyzer.Result wideRes =
                BytecodeEffectAnalyzer.analyze(tl.getMethod("wideFanOutRoot", int.class), reg);
        Assertions.assertFalse(
                wideRes.effects().isPure(),
                "Exceeded MAX_CALL_GRAPH_NODES must fall back conservatively");
        Assertions.assertFalse(wideRes.effects().isHermetic());

        BytecodeEffectAnalyzer.Result mutualPure =
                BytecodeEffectAnalyzer.analyze(tl.getMethod("mutualPureA", int.class), reg);
        Assertions.assertFalse(
                mutualPure.effects().terminating(),
                "Mutually recursive SCC must not be marked @TERMINATING");

        BytecodeEffectAnalyzer.Result mutualImpure =
                BytecodeEffectAnalyzer.analyze(tl.getMethod("mutualImpureA", int.class), reg);
        Assertions.assertFalse(mutualImpure.effects().isPure());
        Assertions.assertFalse(mutualImpure.effects().isHermetic());

        // 9. Exhaustive `isAtLeastAsStrongAs` lattice & curated cross-check.
        verifyIsAtLeastAsStrongAsLattice();
    }

    @Test
    public void builtinPreludeAndAdversarialAxiomCheckerHold() throws Exception {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, "compile");

        // 1. Builtin prelude `nothrow` conversions & `same` commutativity/reflexivity across
        //    adversarial boundaries (including NaN, -0.0 vs +0.0, MIN_VALUE/MAX_VALUE, null).
        Object ok =
                engine.eval(
                        """
                        def nan = 0.0 / 0.0
                        assert(same(nan, nan))
                        assert(not same(-0.0, 0.0))
                        assert(same(null, null))
                        def vals = list(null, 0, -1, 2147483647, -2147483648, -0.0, 0.0, nan, "a", "")
                        for a in vals do (
                            assert(same(a, a))
                            assert(classof(a) != null or a == null)
                            for b in vals do (
                                assert(same(a, b) == same(b, a))
                            )
                        )
                        assert(int(byte(-128)) == -128)
                        assert(int(short(32767)) == 32767)
                        assert(int('\\u{FFFF}') == 65535)
                        assert(long(-2147483648) == -2147483648L)
                        assert(double(-9223372036854775808L) < 0.0)
                        true
                        """);
        Assertions.assertEquals(Boolean.TRUE, ok);

        // 2. Expanded adversarial boundary-domain AxiomChecker catches overflow, MIN_VALUE,
        //    and IEEE-754 NaN/-0.0/Infinity falsifications that small random integers miss!
        AxiomChecker adversarial = createAdversarialAxiomChecker(EscapeConfig.DEFAULT_SEED, 48);

        AxiomChecker.Report overflowMono =
                engine.checkAxioms(
                        "def badOverflow = fn axiom pure nothrow monotone (x: int): int -> (x + 1)",
                        adversarial);
        Assertions.assertFalse(
                overflowMono.ok(), "Expected MAX_VALUE + 1 overflow to falsify monotone");
        Assertions.assertEquals(Effect.MONOTONE, overflowMono.failures().get(0).axiom());

        AxiomChecker.Report minValThrow =
                engine.checkAxioms(
                        """
                        def trapMin = fn axiom pure nothrow (x: int): int -> (
                            assert(x != -2147483648)
                            x
                        )
                        """,
                        adversarial);
        Assertions.assertFalse(
                minValThrow.ok(), "Expected Integer.MIN_VALUE boundary to falsify nothrow");
        Assertions.assertEquals(Effect.NOTHROW, minValThrow.failures().get(0).axiom());

        AxiomChecker.Report fpAssoc =
                engine.checkAxioms(
                        "def badFpAdd = fn axiom pure nothrow associative (a: double, b: double): double -> (a + b)",
                        adversarial);
        Assertions.assertFalse(
                fpAssoc.ok(),
                "Expected IEEE-754 rounding/Infinity to falsify double + associative");
        Assertions.assertEquals(Effect.ASSOCIATIVE, fpAssoc.failures().get(0).axiom());

        AxiomChecker.Report validAdversarial =
                engine.checkAxioms(
                        """
                        def widenMono = fn axiom pure nothrow monotone injective (x: int): long -> (long(x) * 2L + 1L)
                        def wrapAdd = fn axiom pure nothrow commutative associative (a: int, b: int): int -> (a + b)
                        def clampZero = fn axiom pure nothrow idempotent monotone (x: int): int -> (if x < 0 then (0) else (x))
                        """,
                        adversarial);
        Assertions.assertTrue(
                validAdversarial.ok(), "Valid axioms failed: " + validAdversarial.failures());
        Assertions.assertEquals(3, validAdversarial.checkedFunctions());
    }

    // ================================================================ Verification Helpers

    private static void verifyIsAtLeastAsStrongAsLattice() throws Exception {
        BuiltinAxioms std = BuiltinAxioms.standard();
        AxiomRegistry reg = std.registry();
        List<String> violations = new ArrayList<>();
        int checked = 0;

        for (String pkg : CuratedAxiomValidation.discoverCuratedPackages()) {
            AxiomData.AxiomTable table = reg.loadPackage(pkg);
            for (Map.Entry<Class<?>, List<AxiomData.MemberAxiom>> entry :
                    table.membersByOwner().entrySet()) {
                Class<?> cls = entry.getKey();
                for (AxiomData.MemberAxiom curated : entry.getValue()) {
                    if (curated.isWildcard()) {
                        continue;
                    }
                    List<Executable> matched = findMatchedExecutables(cls, curated);
                    for (Executable exec : matched) {
                        BytecodeEffectAnalyzer.Result raw =
                                BytecodeEffectAnalyzer.analyzeRaw(exec, reg);
                        boolean strong =
                                BytecodeEffectAnalyzer.isAtLeastAsStrongAs(raw, curated, exec);
                        checked++;
                        if (!strong) {
                            continue;
                        }
                        // Whenever `isAtLeastAsStrongAs` returns true, every positive guarantee
                        // of `curated` must genuinely hold on `raw`:
                        if (curated.returnNullness() == Nullness.NON_NULL
                                && exec instanceof Method m
                                && !m.getReturnType().isPrimitive()
                                && !raw.returnNonNull()) {
                            violations.add("isAtLeastAsStrongAs missed returnNonNull on " + exec);
                        }
                        if (!curated.inferredEffects() && !curated.effects().isIO()) {
                            EffectSet req = curated.effects();
                            EffectSet inf = raw.effects();
                            if (req.isPure() && !inf.isPure()) {
                                violations.add("isAtLeastAsStrongAs missed pure on " + exec);
                            }
                            if (req.isDeterministic() && !inf.isDeterministic()) {
                                violations.add(
                                        "isAtLeastAsStrongAs missed deterministic on " + exec);
                            }
                            if (req.isNothrow() && !inf.isNothrow()) {
                                violations.add("isAtLeastAsStrongAs missed nothrow on " + exec);
                            }
                            if (curated.fresh() && !(raw.fresh() || inf.uniqueResult())) {
                                violations.add("isAtLeastAsStrongAs missed fresh on " + exec);
                            }
                            if (curated.foldable()
                                    || curated.returnBound() != AxiomData.ReturnBound.NONE
                                    || curated.hasScalarBounds()) {
                                violations.add(
                                        "isAtLeastAsStrongAs claimed bytecode proves foldable/bounds on "
                                                + exec);
                            }
                        }
                    }
                }
            }
        }
        Assertions.assertTrue(
                checked >= 150, "Expected >= 150 curated executables, got " + checked);

        // Negative perturbation checks: weakening any axis of `alwaysFresh` must return false.
        Method alwaysFreshMethod =
                AxiomSoundnessFixtures.ProvenanceAndNullFixtures.class.getMethod(
                        "alwaysFresh", int.class);
        BuiltinAxioms strongCurated =
                BuiltinAxioms.fromSource(
                        """
                        axiom org.babblelang.tests.escape.AxiomSoundnessFixtures.ProvenanceAndNullFixtures: class static (
                            def alwaysFresh: fn nothrow fresh (v: int): org.babblelang.tests.escape.AxiomSoundnessFixtures.Payload!
                        )
                        """,
                        "strong.ba");
        AxiomData.MemberAxiom ax =
                strongCurated
                        .registry()
                        .methodAxiom(
                                AxiomSoundnessFixtures.ProvenanceAndNullFixtures.class,
                                "alwaysFresh",
                                alwaysFreshMethod);
        Assertions.assertNotNull(ax);
        BytecodeEffectAnalyzer.Result exact =
                BytecodeEffectAnalyzer.analyzeRaw(alwaysFreshMethod, AxiomRegistry.standard());
        Assertions.assertTrue(
                BytecodeEffectAnalyzer.isAtLeastAsStrongAs(exact, ax, alwaysFreshMethod));

        // Drop `returnNonNull` -> must fail `Payload!`
        BytecodeEffectAnalyzer.Result nullableRes =
                new BytecodeEffectAnalyzer.Result(
                        exact.effects(),
                        exact.mutReceiver(),
                        exact.borrowReceiver(),
                        exact.mutParams(),
                        exact.borrowParams(),
                        exact.readsReceiver(),
                        exact.readParams(),
                        false,
                        exact.fresh(),
                        exact.view(),
                        exact.shallow(),
                        List.of());
        Assertions.assertFalse(
                BytecodeEffectAnalyzer.isAtLeastAsStrongAs(nullableRes, ax, alwaysFreshMethod));

        // Drop `fresh` -> must fail `fresh`
        EffectSet nonUniqueEffects =
                new EffectSet(
                        exact.effects().effects(),
                        exact.effects().declared(),
                        false,
                        true,
                        false,
                        false,
                        false,
                        exact.effects().terminating(),
                        false,
                        false,
                        false);
        BytecodeEffectAnalyzer.Result nonFreshRes =
                new BytecodeEffectAnalyzer.Result(
                        nonUniqueEffects,
                        exact.mutReceiver(),
                        exact.borrowReceiver(),
                        exact.mutParams(),
                        exact.borrowParams(),
                        exact.readsReceiver(),
                        exact.readParams(),
                        true,
                        false,
                        exact.view(),
                        exact.shallow(),
                        List.of());
        Assertions.assertFalse(
                BytecodeEffectAnalyzer.isAtLeastAsStrongAs(nonFreshRes, ax, alwaysFreshMethod));

        // `Result.UNCONSTRAINED` must never be treated as at least as strong as an `io` axiom.
        Method osClose = java.io.OutputStream.class.getMethod("close");
        AxiomData.MemberAxiom ioCloseAx =
                AxiomRegistry.standard().methodAxiom(java.io.OutputStream.class, "close", osClose);
        Assertions.assertNotNull(ioCloseAx);
        Assertions.assertFalse(
                BytecodeEffectAnalyzer.isAtLeastAsStrongAs(
                        BytecodeEffectAnalyzer.Result.UNCONSTRAINED, ioCloseAx, osClose));

        Assertions.assertEquals(List.of(), violations);
    }

    private static List<Executable> findMatchedExecutables(
            Class<?> cls, AxiomData.MemberAxiom curated) {
        List<Executable> out = new ArrayList<>();
        if (curated.isConstructor()) {
            for (Constructor<?> c : cls.getConstructors()) {
                if (curated.matches(c)) {
                    out.add(c);
                }
            }
            return out;
        }
        for (Method m : cls.getMethods()) {
            if (!m.isBridge() && !m.isSynthetic() && curated.matches(m)) {
                out.add(m);
            }
        }
        return out;
    }

    private static int verifyConstructorSamples(
            Class<?> cls,
            Constructor<?> ctor,
            JavaCallProfile profile,
            Random rng,
            List<String> violations) {
        Class<?>[] paramTypes = ctor.getParameterTypes();
        Nullness[] paramNulls = new Nullness[paramTypes.length];
        IntBounds[] paramBounds = new IntBounds[paramTypes.length];
        for (int i = 0; i < paramTypes.length; i++) {
            paramNulls[i] = JavaNullability.parameterNullness(ctor, i);
            PrimitiveKind pk = primitiveKindOf(paramTypes[i]);
            paramBounds[i] = pk != null ? JavaNullability.parameterScalarBounds(ctor, i, pk) : null;
        }
        int runs = 0;
        for (int s = 0; s < SAMPLES_PER_EXECUTABLE; s++) {
            int sampleSeed = rng.nextInt();
            final int sampleIdx = s;
            Supplier<Object[]> argFactory =
                    () ->
                            buildArguments(
                                    cls,
                                    "<init>",
                                    paramTypes,
                                    paramNulls,
                                    paramBounds,
                                    sampleIdx,
                                    sampleSeed);
            Object[] args1 = argFactory.get();
            Object[] preSnaps = snapshotArray(args1);
            runs++;
            Outcome out1 = invokeReflective(ctor, null, args1);
            checkParamNonMutation(ctor.toString(), profile, args1, preSnaps, violations);
            if (out1.thrown() != null) {
                if ((profile.explicitNothrow() || profile.effects().isNothrow())
                        && !(out1.thrown() instanceof VirtualMachineError)) {
                    violations.add(
                            "nothrow constructor threw "
                                    + out1.thrown().getClass().getName()
                                    + " on "
                                    + ctor
                                    + " args="
                                    + formatArgs(args1));
                }
                continue;
            }
            if (profile.fresh()) {
                for (Object a : args1) {
                    if (a != null && out1.value() == a) {
                        violations.add("fresh constructor returned argument alias on " + ctor);
                    }
                }
                Outcome out2 = invokeReflective(ctor, null, argFactory.get());
                if (out2.thrown() == null && out1.value() == out2.value()) {
                    violations.add("fresh constructor returned identical singleton on " + ctor);
                }
            }
        }
        return runs;
    }

    private static int verifyMethodSamples(
            Class<?> owner,
            Method method,
            JavaCallProfile profile,
            AxiomRegistry registry,
            Random rng,
            List<String> violations) {
        boolean isStatic = Modifier.isStatic(method.getModifiers());
        Class<?>[] paramTypes = method.getParameterTypes();
        Nullness[] paramNulls = new Nullness[paramTypes.length];
        IntBounds[] paramBounds = new IntBounds[paramTypes.length];
        for (int i = 0; i < paramTypes.length; i++) {
            paramNulls[i] = JavaNullability.parameterNullness(method, i);
            PrimitiveKind pk = primitiveKindOf(paramTypes[i]);
            paramBounds[i] =
                    pk != null ? JavaNullability.parameterScalarBounds(method, i, pk) : null;
        }
        Nullness retNullness = JavaNullability.returnNullness(method);
        Nullness retElemNullness = JavaNullability.returnElementNullness(method);
        PrimitiveKind retKind = primitiveKindOf(method.getReturnType());
        IntBounds retBounds =
                retKind != null ? JavaNullability.returnScalarBounds(method, retKind) : null;
        String label = owner.getName() + "." + method.getName() + Arrays.toString(paramTypes);

        int runs = 0;
        for (int s = 0; s < SAMPLES_PER_EXECUTABLE; s++) {
            int sampleSeed = rng.nextInt();
            final int sampleIdx = s;
            Supplier<Object> recvFactory =
                    isStatic ? () -> null : () -> generateReceiver(owner, sampleIdx, sampleSeed);
            Supplier<Object[]> argFactory =
                    () ->
                            buildArguments(
                                    owner,
                                    method.getName(),
                                    paramTypes,
                                    paramNulls,
                                    paramBounds,
                                    sampleIdx,
                                    sampleSeed ^ 0x5A5A5A5A);

            Object recv1 = recvFactory.get();
            if (!isStatic && recv1 == null) {
                continue;
            }
            Object[] args1 = argFactory.get();
            Object preRecvSnap = isStatic ? null : snapshot(recv1);
            Object[] preArgSnaps = snapshotArray(args1);

            runs++;
            Outcome out1 = invokeReflective(method, recv1, args1);

            if (!isStatic && !profile.mutReceiver()) {
                Object postRecvSnap = snapshot(recv1);
                if (!Objects.equals(preRecvSnap, postRecvSnap)) {
                    violations.add(
                            "const receiver mutated by "
                                    + label
                                    + ": before="
                                    + preRecvSnap
                                    + ", after="
                                    + postRecvSnap);
                }
            }
            checkParamNonMutation(label, profile, args1, preArgSnaps, violations);

            if (out1.thrown() != null) {
                if ((profile.explicitNothrow() || profile.effects().isNothrow())
                        && !(out1.thrown() instanceof VirtualMachineError)) {
                    violations.add(
                            "nothrow method threw "
                                    + out1.thrown().getClass().getName()
                                    + "("
                                    + out1.thrown().getMessage()
                                    + ") on "
                                    + label
                                    + " recv="
                                    + formatVal(recv1)
                                    + " args="
                                    + formatArgs(args1));
                }
                continue;
            }

            Object v1 = out1.value();
            if (method.getReturnType() != void.class
                    && retNullness == Nullness.NON_NULL
                    && v1 == null) {
                violations.add(
                        "returnNonNull method returned null on "
                                + label
                                + " recv="
                                + formatVal(recv1)
                                + " args="
                                + formatArgs(args1));
            }
            if (retElemNullness == Nullness.NON_NULL && v1 instanceof Object[] arr) {
                for (int i = 0; i < arr.length; i++) {
                    if (arr[i] == null) {
                        violations.add(
                                "returnElementNullness=NON_NULL returned null element at "
                                        + i
                                        + " on "
                                        + label);
                        break;
                    }
                }
            }
            if (retBounds != null && v1 != null) {
                long lv = integralLongValue(v1);
                if (!retBounds.contains(lv)) {
                    violations.add(
                            "returnBounds "
                                    + retBounds
                                    + " violated by "
                                    + lv
                                    + " on "
                                    + label
                                    + " recv="
                                    + formatVal(recv1)
                                    + " args="
                                    + formatArgs(args1));
                }
            }

            boolean checkFresh =
                    (profile.fresh() || profile.effects().uniqueResult())
                            && !method.getReturnType().isPrimitive()
                            && method.getReturnType() != void.class
                            && v1 != null;
            boolean receiverIsUnorderedWithObjectKeys =
                    !isStatic && recv1 != null && registry.isUnordered(recv1.getClass());
            boolean checkDeterministic =
                    profile.effects().isDeterministic()
                            && !profile.mutReceiver()
                            && !anyTrue(profile.mutParams())
                            && !receiverIsUnorderedWithObjectKeys;

            if (checkFresh || checkDeterministic) {
                // Perturb identity-hash counter between the two calls.
                int noise = System.identityHashCode(new Object());
                if (noise == Integer.MIN_VALUE) {
                    Assertions.assertTrue(noise == Integer.MIN_VALUE);
                }
                Object recv2 = recvFactory.get();
                Object[] args2 = argFactory.get();
                Outcome out2 = invokeReflective(method, recv2, args2);
                if (checkFresh) {
                    if (!isStatic && v1 == recv1) {
                        violations.add("fresh method returned `this` on " + label);
                    }
                    for (Object a : args1) {
                        if (a != null && v1 == a) {
                            violations.add("fresh method returned argument alias on " + label);
                        }
                    }
                    if (out2.thrown() == null && out2.value() != null && v1 == out2.value()) {
                        violations.add(
                                "fresh method returned cached/shared instance across calls on "
                                        + label
                                        + " val="
                                        + formatVal(v1));
                    }
                }
                if (checkDeterministic && method.getReturnType() != void.class) {
                    if (out2.thrown() != null) {
                        violations.add(
                                "deterministic method succeeded then threw "
                                        + out2.thrown()
                                        + " on "
                                        + label);
                    } else if (!deterministicResultsMatch(v1, out2.value(), checkFresh)) {
                        violations.add(
                                "deterministic method returned "
                                        + formatVal(v1)
                                        + " then "
                                        + formatVal(out2.value())
                                        + " on "
                                        + label);
                    }
                }
            }
        }
        return runs;
    }

    private static int verifyAlgebraicAndFoldableLaws(
            Class<?> owner,
            Method method,
            JavaCallProfile profile,
            AxiomRegistry registry,
            Random rng,
            List<String> violations) {
        EffectSet eff = profile.effects();
        boolean isStatic = Modifier.isStatic(method.getModifiers());
        Class<?>[] pts = method.getParameterTypes();
        String label = owner.getName() + "." + method.getName() + Arrays.toString(pts);
        int checked = 0;

        if (registry.isFoldable(method)) {
            checked++;
            if (!eff.isPure() || !eff.isDeterministic() || profile.mutReceiver()) {
                violations.add("foldable method is not pure+deterministic: " + label);
            }
        }

        // Idempotent: unary static f(f(x)) == f(x), or 0-arg pure instance x.m().m() == x.m().
        if (eff.has(Effect.IDEMPOTENT)) {
            if (isStatic && pts.length == 1 && pts[0] == method.getReturnType()) {
                checked++;
                for (int i = 0; i < 16; i++) {
                    Object x = generateValue(pts[0], Nullness.NON_NULL, null, i, rng.nextInt());
                    Outcome fx = invokeReflective(method, null, new Object[] {x});
                    if (fx.thrown() == null) {
                        Outcome ffx = invokeReflective(method, null, new Object[] {fx.value()});
                        if (ffx.thrown() != null
                                || !deterministicResultsMatch(fx.value(), ffx.value(), false)) {
                            violations.add(
                                    "idempotent law violated on "
                                            + label
                                            + " for x="
                                            + formatVal(x)
                                            + ": f(x)="
                                            + formatVal(fx.value())
                                            + ", f(f(x))="
                                            + formatVal(ffx.value()));
                            break;
                        }
                    }
                }
            } else if (!isStatic
                    && pts.length == 0
                    && owner.isAssignableFrom(method.getReturnType())) {
                checked++;
                for (int i = 0; i < 16; i++) {
                    Object x = generateReceiver(owner, i, rng.nextInt());
                    Outcome fx = invokeReflective(method, x, new Object[0]);
                    if (fx.thrown() == null && fx.value() != null) {
                        Outcome ffx = invokeReflective(method, fx.value(), new Object[0]);
                        if (ffx.thrown() != null
                                || !deterministicResultsMatch(fx.value(), ffx.value(), false)) {
                            violations.add(
                                    "idempotent instance law violated on "
                                            + label
                                            + " for x="
                                            + formatVal(x));
                            break;
                        }
                    }
                }
            }
        }

        // Commutative & Associative on binary homogeneous static methods (e.g. Math.min, Math.max).
        if (isStatic && pts.length == 2 && pts[0] == pts[1]) {
            if (eff.has(Effect.COMMUTATIVE)) {
                checked++;
                for (int i = 0; i < 16; i++) {
                    Object a = generateValue(pts[0], Nullness.NON_NULL, null, i, rng.nextInt());
                    Object b = generateValue(pts[0], Nullness.NON_NULL, null, i + 3, rng.nextInt());
                    Outcome ab = invokeReflective(method, null, new Object[] {a, b});
                    Outcome ba = invokeReflective(method, null, new Object[] {b, a});
                    if (ab.thrown() == null
                            && ba.thrown() == null
                            && !deterministicResultsMatch(ab.value(), ba.value(), false)) {
                        violations.add(
                                "commutative law violated on "
                                        + label
                                        + " for ("
                                        + formatVal(a)
                                        + ", "
                                        + formatVal(b)
                                        + "): "
                                        + formatVal(ab.value())
                                        + " vs "
                                        + formatVal(ba.value()));
                        break;
                    }
                }
            }
            if (eff.has(Effect.ASSOCIATIVE) && pts[0] == method.getReturnType()) {
                checked++;
                for (int i = 0; i < 16; i++) {
                    Object a = generateValue(pts[0], Nullness.NON_NULL, null, i, rng.nextInt());
                    Object b = generateValue(pts[0], Nullness.NON_NULL, null, i + 2, rng.nextInt());
                    Object c = generateValue(pts[0], Nullness.NON_NULL, null, i + 5, rng.nextInt());
                    Outcome ab = invokeReflective(method, null, new Object[] {a, b});
                    Outcome bc = invokeReflective(method, null, new Object[] {b, c});
                    if (ab.thrown() == null && bc.thrown() == null) {
                        Outcome lhs = invokeReflective(method, null, new Object[] {ab.value(), c});
                        Outcome rhs = invokeReflective(method, null, new Object[] {a, bc.value()});
                        if (lhs.thrown() == null
                                && rhs.thrown() == null
                                && !deterministicResultsMatch(lhs.value(), rhs.value(), false)) {
                            violations.add(
                                    "associative law violated on "
                                            + label
                                            + " for ("
                                            + formatVal(a)
                                            + ", "
                                            + formatVal(b)
                                            + ", "
                                            + formatVal(c)
                                            + ")");
                            break;
                        }
                    }
                }
            }
        }
        return checked;
    }

    private static void checkParamNonMutation(
            String label,
            JavaCallProfile profile,
            Object[] args,
            Object[] preSnaps,
            List<String> violations) {
        boolean[] mutParams = profile.mutParams();
        for (int i = 0; i < args.length; i++) {
            boolean isMut = i < mutParams.length && mutParams[i];
            if (!isMut) {
                Object post = snapshot(args[i]);
                if (!Objects.equals(preSnaps[i], post)) {
                    violations.add(
                            "const param["
                                    + i
                                    + "] mutated by "
                                    + label
                                    + ": before="
                                    + preSnaps[i]
                                    + ", after="
                                    + post);
                }
            }
        }
    }

    private record Outcome(Object value, Throwable thrown) {}

    private static Outcome invokeReflective(Executable exec, Object recv, Object[] args) {
        try {
            Object val =
                    exec instanceof Constructor<?> c
                            ? c.newInstance(args)
                            : ((Method) exec).invoke(recv, args);
            return new Outcome(val, null);
        } catch (InvocationTargetException ite) {
            Throwable cause = ite.getTargetException();
            return new Outcome(null, cause != null ? cause : ite);
        } catch (Throwable t) {
            return new Outcome(null, t);
        }
    }

    // ================================================================ Adversarial Generators

    private static AxiomChecker createAdversarialAxiomChecker(long seed, int samples) {
        int[] ints = {0, 1, -1, 2, -2, 42, -42, Integer.MAX_VALUE, Integer.MIN_VALUE};
        long[] longs = {0L, 1L, -1L, 42L, -42L, Long.MAX_VALUE, Long.MIN_VALUE};
        double[] doubles = {
            0.0,
            -0.0,
            1.0,
            -1.0,
            0.5,
            1e16,
            -1e16,
            Double.MIN_VALUE,
            Double.MAX_VALUE,
            Double.NaN,
            Double.POSITIVE_INFINITY,
            Double.NEGATIVE_INFINITY
        };
        float[] floats = {
            0.0f,
            -0.0f,
            1.0f,
            -1.0f,
            1e8f,
            -1e8f,
            Float.MIN_VALUE,
            Float.MAX_VALUE,
            Float.NaN,
            Float.POSITIVE_INFINITY,
            Float.NEGATIVE_INFINITY
        };
        String[] strings = {"", "a", "  hi  ", "\0", "\uD800", "abc"};
        return new AxiomChecker(seed, samples)
                .registerGenerator("int", r -> ints[r.nextInt(ints.length)])
                .registerGenerator("long", r -> longs[r.nextInt(longs.length)])
                .registerGenerator("double", r -> doubles[r.nextInt(doubles.length)])
                .registerGenerator("float", r -> floats[r.nextInt(floats.length)])
                .registerGenerator("string", r -> strings[r.nextInt(strings.length)]);
    }

    private static boolean areAllTypesSupported(Class<?>[] types) {
        for (Class<?> t : types) {
            if (!isValueSupported(t)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isReceiverSupported(Class<?> cls) {
        return isValueSupported(cls)
                || cls == Throwable.class
                || cls == Error.class
                || cls == ArithmeticException.class
                || cls == StringWriter.class
                || cls == StringTokenizer.class;
    }

    private static boolean isValueSupported(Class<?> t) {
        if (t.isPrimitive()) {
            return t != void.class;
        }
        if (t.isArray()) {
            Class<?> comp = t.getComponentType();
            return comp.isPrimitive() || comp == Object.class || comp == String.class;
        }
        return t == Object.class
                || t == Boolean.class
                || t == Byte.class
                || t == Short.class
                || t == Integer.class
                || t == Long.class
                || t == Float.class
                || t == Double.class
                || t == Character.class
                || t == Number.class
                || t == String.class
                || t == CharSequence.class
                || t == StringBuilder.class
                || t == StringBuffer.class
                || t == Comparable.class
                || t == Comparator.class
                || t == Iterable.class
                || t == Collection.class
                || t == SequencedCollection.class
                || t == List.class
                || t == ArrayList.class
                || t == LinkedList.class
                || t == Queue.class
                || t == Deque.class
                || t == ArrayDeque.class
                || t == PriorityQueue.class
                || t == Set.class
                || t == HashSet.class
                || t == LinkedHashSet.class
                || t == SortedSet.class
                || t == NavigableSet.class
                || t == TreeSet.class
                || t == Map.class
                || t == SequencedMap.class
                || t == HashMap.class
                || t == LinkedHashMap.class
                || t == Hashtable.class
                || t == IdentityHashMap.class
                || t == WeakHashMap.class
                || t == Properties.class
                || t == SortedMap.class
                || t == NavigableMap.class
                || t == TreeMap.class
                || t == Map.Entry.class
                || t == AbstractMap.SimpleEntry.class
                || t == AbstractMap.SimpleImmutableEntry.class
                || t == Iterator.class
                || t == ListIterator.class
                || t == Optional.class
                || t == Locale.class
                || t == BigInteger.class
                || t == CharBuffer.class
                || t == DayOfWeek.class
                || t == LocalDate.class
                || t == Throwable.class;
    }

    private static Object[] buildArguments(
            Class<?> owner,
            String memberName,
            Class<?>[] paramTypes,
            Nullness[] paramNulls,
            IntBounds[] paramBounds,
            int sampleIdx,
            int seed) {
        Random r = new Random(seed);
        Object[] out = new Object[paramTypes.length];
        // Avoid multi-gigabyte allocations on initialCapacity / nCopies / copyOf length params.
        boolean capSizes =
                "<init>".equals(memberName)
                        || "nCopies".equals(memberName)
                        || "copyOf".equals(memberName)
                        || "copyOfRange".equals(memberName)
                        || "ensureCapacity".equals(memberName)
                        || "setLength".equals(memberName)
                        || "repeat".equals(memberName)
                        || "shiftLeft".equals(memberName)
                        || "shiftRight".equals(memberName)
                        || "pow".equals(memberName)
                        || (owner == BigInteger.class && paramTypes.length >= 1);
        for (int i = 0; i < paramTypes.length; i++) {
            Nullness n = paramNulls[i];
            IntBounds b = paramBounds[i];
            if (capSizes && (paramTypes[i] == int.class || paramTypes[i] == Integer.class)) {
                int[] small = {0, 1, -1, 2, 4, 8, 16};
                int v = small[Math.floorMod(sampleIdx + i, small.length)];
                if (b != null && !b.contains(v)) {
                    v = (int) Math.max(b.min(), Math.min(b.max(), 2L));
                }
                out[i] = v;
            } else {
                out[i] = generateValue(paramTypes[i], n, b, sampleIdx + i * 3, r.nextInt());
            }
        }
        return out;
    }

    private static Object generateReceiver(Class<?> cls, int sampleIdx, int seed) {
        if (cls == Throwable.class) {
            return sampleIdx % 2 == 0 ? new Throwable("msg") : new Throwable();
        }
        if (cls == Error.class) {
            return sampleIdx % 2 == 0 ? new Error("err") : new Error();
        }
        if (cls == ArithmeticException.class) {
            return new ArithmeticException("div by zero");
        }
        if (cls == StringWriter.class) {
            StringWriter sw = new StringWriter();
            if (sampleIdx % 2 == 1) {
                sw.write("hello");
            }
            return sw;
        }
        if (cls == StringTokenizer.class) {
            return new StringTokenizer(sampleIdx % 2 == 0 ? "a b c" : "");
        }
        if (cls == LinkedHashMap.class && sampleIdx % 3 == 2) {
            // Access-order LinkedHashMap! Tests that `get`/`getOrDefault` are marked `mut`.
            LinkedHashMap<String, String> lhm = new LinkedHashMap<>(8, 0.75f, true);
            lhm.put("a", "1");
            lhm.put("b", "2");
            return lhm;
        }
        if ((cls == List.class || cls == Collection.class || cls == Iterable.class)
                && sampleIdx == SAMPLES_PER_EXECUTABLE - 1) {
            // Stale structurally-modified subList view! Tests that Collection.size / isEmpty /
            // iterator are NOT falsely marked `nothrow` (BIP032 J2).
            ArrayList<String> backing = new ArrayList<>(List.of("a", "b", "c"));
            List<String> sub = backing.subList(0, 2);
            backing.add("invalidate");
            return sub;
        }
        return generateValue(cls, Nullness.NON_NULL, null, sampleIdx, seed);
    }

    @SuppressWarnings("JdkObsolete")
    private static Object generateValue(
            Class<?> t, Nullness nullness, IntBounds bounds, int sampleIdx, int seed) {
        // Inject `null` on one sample whenever Babble's parameter contract explicitly allows null
        // (NULLABLE, or Object/any? UNSPECIFIED on non-notnull methods).
        if (!t.isPrimitive()
                && (nullness == Nullness.NULLABLE
                        || (nullness == Nullness.UNSPECIFIED && t == Object.class))
                && Math.floorMod(sampleIdx, 5) == 4) {
            return null;
        }

        if (t == boolean.class || t == Boolean.class) {
            return (sampleIdx & 1) == 1;
        }
        if (t == byte.class || t == Byte.class) {
            byte[] vals = {0, 1, -1, 2, Byte.MIN_VALUE, Byte.MAX_VALUE};
            byte v = vals[Math.floorMod(sampleIdx, vals.length)];
            return bounds != null ? (byte) clampToBounds(v, bounds) : v;
        }
        if (t == short.class || t == Short.class) {
            short[] vals = {0, 1, -1, 10, Short.MIN_VALUE, Short.MAX_VALUE};
            short v = vals[Math.floorMod(sampleIdx, vals.length)];
            return bounds != null ? (short) clampToBounds(v, bounds) : v;
        }
        if (t == int.class || t == Integer.class || t == Number.class) {
            int[] vals = {0, 1, -1, 2, -2, 5, 32, -32, Integer.MAX_VALUE, Integer.MIN_VALUE};
            int v = vals[Math.floorMod(sampleIdx, vals.length)];
            return bounds != null ? (int) clampToBounds(v, bounds) : v;
        }
        if (t == long.class || t == Long.class) {
            long[] vals = {0L, 1L, -1L, 2L, 32L, 64L, -64L, Long.MAX_VALUE, Long.MIN_VALUE};
            long v = vals[Math.floorMod(sampleIdx, vals.length)];
            return bounds != null ? clampToBounds(v, bounds) : v;
        }
        if (t == float.class || t == Float.class) {
            float[] vals = {
                0.0f,
                -0.0f,
                1.0f,
                -1.0f,
                0.5f,
                Float.MIN_VALUE,
                Float.MIN_NORMAL,
                Float.MAX_VALUE,
                Float.NaN,
                Float.POSITIVE_INFINITY,
                Float.NEGATIVE_INFINITY
            };
            return vals[Math.floorMod(sampleIdx, vals.length)];
        }
        if (t == double.class || t == Double.class) {
            double[] vals = {
                0.0,
                -0.0,
                1.0,
                -1.0,
                0.5,
                Double.MIN_VALUE,
                Double.MIN_NORMAL,
                Double.MAX_VALUE,
                Double.NaN,
                Double.POSITIVE_INFINITY,
                Double.NEGATIVE_INFINITY
            };
            return vals[Math.floorMod(sampleIdx, vals.length)];
        }
        if (t == char.class || t == Character.class) {
            char[] vals = {'a', 'Z', '0', ' ', '\0', '\n', '\uD800', '\uDFFF', Character.MAX_VALUE};
            char v = vals[Math.floorMod(sampleIdx, vals.length)];
            return bounds != null ? (char) clampToBounds(v, bounds) : v;
        }
        if (t == String.class
                || t == CharSequence.class
                || t == Comparable.class
                || t == Object.class) {
            String[] vals = {"", "a", "  hi  ", "abc", "0", "-1", "\0", "\uD800", "a,b", "hello"};
            return vals[Math.floorMod(sampleIdx, vals.length)];
        }
        if (t == StringBuilder.class) {
            return new StringBuilder(sampleIdx % 2 == 0 ? "" : "init" + (sampleIdx % 5));
        }
        if (t == StringBuffer.class) {
            return new StringBuffer(sampleIdx % 2 == 0 ? "" : "buf" + (sampleIdx % 5));
        }
        if (t == BigInteger.class) {
            BigInteger[] vals = {
                BigInteger.ZERO,
                BigInteger.ONE,
                BigInteger.ONE.negate(),
                BigInteger.TEN,
                BigInteger.valueOf(Long.MAX_VALUE),
                BigInteger.valueOf(Long.MIN_VALUE)
            };
            return vals[Math.floorMod(sampleIdx, vals.length)];
        }
        if (t == CharBuffer.class) {
            return CharBuffer.wrap((sampleIdx % 2 == 0 ? "abcd" : "").toCharArray());
        }
        if (t == DayOfWeek.class) {
            DayOfWeek[] days = DayOfWeek.values();
            return days[Math.floorMod(sampleIdx, days.length)];
        }
        if (t == LocalDate.class) {
            LocalDate[] dates = {
                LocalDate.of(2026, 1, 1),
                LocalDate.of(2024, 2, 29),
                LocalDate.of(1970, 1, 1),
                LocalDate.of(2026, 12, 31)
            };
            return dates[Math.floorMod(sampleIdx, dates.length)];
        }
        if (t == Locale.class) {
            Locale[] locales = {Locale.ROOT, Locale.ENGLISH, Locale.US};
            return locales[Math.floorMod(sampleIdx, locales.length)];
        }
        if (t == Optional.class) {
            return sampleIdx % 3 == 0 ? Optional.empty() : Optional.of("v" + (sampleIdx % 4));
        }
        if (t == Comparator.class) {
            return Comparator.naturalOrder();
        }
        if (t == Throwable.class) {
            return new RuntimeException("cause");
        }
        if (t.isArray()) {
            int len = Math.floorMod(sampleIdx, 4);
            Class<?> comp = t.getComponentType();
            Object arr = Array.newInstance(comp, len);
            for (int i = 0; i < len; i++) {
                Array.set(
                        arr, i, generateValue(comp, Nullness.NON_NULL, null, sampleIdx + i, seed));
            }
            return arr;
        }
        int len = Math.floorMod(sampleIdx, 4);
        List<String> elems = new ArrayList<>(len);
        for (int i = 0; i < len; i++) {
            elems.add("e" + ((sampleIdx + i) % 5));
        }
        if (t == List.class
                || t == ArrayList.class
                || t == Collection.class
                || t == SequencedCollection.class
                || t == Iterable.class) {
            return new ArrayList<>(elems);
        }
        if (t == LinkedList.class) {
            return new LinkedList<>(elems);
        }
        if (t == Queue.class || t == Deque.class || t == ArrayDeque.class) {
            return new ArrayDeque<>(elems);
        }
        if (t == PriorityQueue.class) {
            return new PriorityQueue<>(elems);
        }
        if (t == Set.class || t == HashSet.class) {
            return new HashSet<>(elems);
        }
        if (t == LinkedHashSet.class) {
            return new LinkedHashSet<>(elems);
        }
        if (t == SortedSet.class || t == NavigableSet.class || t == TreeSet.class) {
            return new TreeSet<>(elems);
        }
        if (t == Iterator.class) {
            return new ArrayList<>(elems).iterator();
        }
        if (t == ListIterator.class) {
            return new ArrayList<>(elems).listIterator();
        }
        if (t == Map.Entry.class || t == AbstractMap.SimpleEntry.class) {
            return new AbstractMap.SimpleEntry<>("k" + (sampleIdx % 3), "v" + (sampleIdx % 3));
        }
        if (t == AbstractMap.SimpleImmutableEntry.class) {
            return new AbstractMap.SimpleImmutableEntry<>(
                    "k" + (sampleIdx % 3), "v" + (sampleIdx % 3));
        }
        Map<String, String> seedMap = new LinkedHashMap<>();
        for (int i = 0; i < len; i++) {
            seedMap.put("k" + ((sampleIdx + i) % 5), "v" + i);
        }
        if (t == Properties.class) {
            Properties props = new Properties();
            props.putAll(seedMap);
            return props;
        }
        if (t == Hashtable.class) {
            return new Hashtable<>(seedMap);
        }
        if (t == IdentityHashMap.class) {
            return new IdentityHashMap<>(seedMap);
        }
        if (t == WeakHashMap.class) {
            return new WeakHashMap<>(seedMap);
        }
        if (t == LinkedHashMap.class || t == SequencedMap.class) {
            return new LinkedHashMap<>(seedMap);
        }
        if (t == SortedMap.class || t == NavigableMap.class || t == TreeMap.class) {
            return new TreeMap<>(seedMap);
        }
        if (t == Map.class || t == HashMap.class) {
            return new HashMap<>(seedMap);
        }
        return null;
    }

    private static long clampToBounds(long v, IntBounds b) {
        if (b.contains(v)) {
            return v;
        }
        return b.min();
    }

    private static PrimitiveKind primitiveKindOf(Class<?> cls) {
        if (cls == byte.class || cls == Byte.class) return PrimitiveKind.BYTE;
        if (cls == short.class || cls == Short.class) return PrimitiveKind.SHORT;
        if (cls == int.class || cls == Integer.class) return PrimitiveKind.INT;
        if (cls == long.class || cls == Long.class) return PrimitiveKind.LONG;
        if (cls == char.class || cls == Character.class) return PrimitiveKind.CHAR;
        return null;
    }

    private static long integralLongValue(Object v) {
        if (v instanceof Character c) {
            return c;
        }
        return ((Number) v).longValue();
    }

    private static boolean anyTrue(boolean[] flags) {
        for (boolean f : flags) {
            if (f) return true;
        }
        return false;
    }

    // ================================================================ Observable Snapshots

    private static Object[] snapshotArray(Object[] arr) {
        Object[] out = new Object[arr.length];
        for (int i = 0; i < arr.length; i++) {
            out[i] = snapshot(arr[i]);
        }
        return out;
    }

    private static Object snapshot(Object v) {
        if (v == null) {
            return "<null>";
        }
        if (v instanceof Double d) {
            return "D:" + Double.doubleToRawLongBits(d);
        }
        if (v instanceof Float f) {
            return "F:" + Float.floatToRawIntBits(f);
        }
        if (v instanceof Number
                || v instanceof Boolean
                || v instanceof Character
                || v instanceof String) {
            return v;
        }
        if (v instanceof StringBuilder sb) {
            return "SB:" + sb;
        }
        if (v instanceof StringBuffer sb) {
            return "SBuf:" + sb;
        }
        if (v instanceof StringWriter sw) {
            return "SW:" + sw;
        }
        if (v instanceof CharBuffer cb) {
            return "CB:" + cb.position() + ":" + cb.limit() + ":" + cb;
        }
        if (v.getClass().isArray()) {
            int len = Array.getLength(v);
            List<Object> items = new ArrayList<>(len);
            for (int i = 0; i < len; i++) {
                items.add(snapshot(Array.get(v, i)));
            }
            return "Arr(" + v.getClass().getComponentType().getSimpleName() + "):" + items;
        }
        if (v instanceof Iterator<?> || v instanceof StringTokenizer) {
            // One-shot stateful cursors cannot be drained without mutating them; track non-cursor
            // state only (their step methods `next`/`nextToken` must declare `mutReceiver = true`).
            return v.getClass().getName();
        }
        if (v instanceof Map<?, ?> map) {
            try {
                List<String> entries = new ArrayList<>(map.size());
                for (Map.Entry<?, ?> e : map.entrySet()) {
                    entries.add(snapshot(e.getKey()) + "=" + snapshot(e.getValue()));
                }
                return map.getClass().getSimpleName() + entries;
            } catch (RuntimeException ex) {
                return "BrokenMap:" + ex.getClass().getName();
            }
        }
        if (v instanceof Collection<?> col) {
            try {
                List<Object> items = new ArrayList<>(col.size());
                for (Object e : col) {
                    items.add(snapshot(e));
                }
                return col.getClass().getSimpleName() + items;
            } catch (RuntimeException ex) {
                return "BrokenCol:" + ex.getClass().getName();
            }
        }
        if (v instanceof Map.Entry<?, ?> e) {
            try {
                return "Entry(" + snapshot(e.getKey()) + "," + snapshot(e.getValue()) + ")";
            } catch (RuntimeException ex) {
                return "BrokenEntry:" + ex.getClass().getName();
            }
        }
        if (v instanceof Optional<?> opt) {
            return opt.isPresent() ? "Opt(" + snapshot(opt.get()) + ")" : "Opt.empty";
        }
        if (v instanceof Throwable t) {
            return t.getClass().getName() + ":" + t.getMessage();
        }
        return v.getClass().getName() + ":" + v;
    }

    private static boolean deterministicResultsMatch(Object a, Object b, boolean isFresh) {
        if (a == b) {
            return true;
        }
        if (a == null || b == null) {
            return false;
        }
        if (a instanceof Double da && b instanceof Double db) {
            return (Double.isNaN(da) && Double.isNaN(db))
                    || Double.doubleToRawLongBits(da) == Double.doubleToRawLongBits(db);
        }
        if (a instanceof Float fa && b instanceof Float fb) {
            return (Float.isNaN(fa) && Float.isNaN(fb))
                    || Float.floatToRawIntBits(fa) == Float.floatToRawIntBits(fb);
        }
        if (a.getClass().isArray() && b.getClass().isArray()) {
            return Objects.equals(snapshot(a), snapshot(b));
        }
        if (a instanceof Collection<?> || a instanceof Map<?, ?> || a instanceof Map.Entry<?, ?>) {
            return Objects.equals(snapshot(a), snapshot(b));
        }
        if (a instanceof Iterator<?> || a instanceof StringTokenizer) {
            return a.getClass() == b.getClass();
        }
        if (a instanceof StringBuilder
                || a instanceof StringBuffer
                || a instanceof StringWriter
                || a instanceof CharBuffer) {
            return Objects.equals(snapshot(a), snapshot(b));
        }
        if (a instanceof java.util.Spliterator<?> sa && b instanceof java.util.Spliterator<?> sb) {
            if (sa.characteristics() != sb.characteristics()) {
                return false;
            }
            List<Object> la = new ArrayList<>();
            List<Object> lb = new ArrayList<>();
            sa.forEachRemaining(e -> la.add(snapshot(e)));
            sb.forEachRemaining(e -> lb.add(snapshot(e)));
            return Objects.equals(la, lb);
        }
        if (a instanceof java.util.stream.BaseStream<?, ?> sa
                && b instanceof java.util.stream.BaseStream<?, ?> sb) {
            List<Object> la = new ArrayList<>();
            List<Object> lb = new ArrayList<>();
            Iterator<?> ia = sa.iterator();
            Iterator<?> ib = sb.iterator();
            while (ia.hasNext()) {
                la.add(snapshot(ia.next()));
            }
            while (ib.hasNext()) {
                lb.add(snapshot(ib.next()));
            }
            return Objects.equals(la, lb);
        }
        if (a instanceof java.util.Enumeration<?> ea && b instanceof java.util.Enumeration<?> eb) {
            List<Object> la = new ArrayList<>();
            List<Object> lb = new ArrayList<>();
            ea.asIterator().forEachRemaining(e -> la.add(snapshot(e)));
            eb.asIterator().forEachRemaining(e -> lb.add(snapshot(e)));
            return Objects.equals(la, lb);
        }
        if (a instanceof Comparator<?> ca && b instanceof Comparator<?> cb) {
            return comparatorsAgree(ca, cb);
        }
        if (a instanceof java.io.Writer && b instanceof java.io.Writer) {
            return a.getClass() == b.getClass();
        }
        if (isFresh) {
            return Objects.equals(snapshot(a), snapshot(b));
        }
        return Objects.equals(a, b);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static boolean comparatorsAgree(Comparator ca, Comparator cb) {
        Object[][] probes = {
            {"a", "b"},
            {"b", "a"},
            {"a", "a"},
            {
                new AbstractMap.SimpleImmutableEntry<>("a", "1"),
                new AbstractMap.SimpleImmutableEntry<>("b", "2")
            },
            {
                new AbstractMap.SimpleImmutableEntry<>("b", "1"),
                new AbstractMap.SimpleImmutableEntry<>("a", "2")
            }
        };
        for (Object[] pair : probes) {
            Integer ra = null;
            Integer rb = null;
            Class<?> ta = null;
            Class<?> tb = null;
            try {
                ra = Integer.signum(ca.compare(pair[0], pair[1]));
            } catch (RuntimeException e) {
                ta = e.getClass();
            }
            try {
                rb = Integer.signum(cb.compare(pair[0], pair[1]));
            } catch (RuntimeException e) {
                tb = e.getClass();
            }
            if (!Objects.equals(ra, rb) || !Objects.equals(ta, tb)) {
                return false;
            }
        }
        return true;
    }

    private static String formatArgs(Object[] args) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < args.length; i++) {
            if (i > 0) sb.append(", ");
            sb.append(formatVal(args[i]));
        }
        return sb.append(']').toString();
    }

    private static String formatVal(Object v) {
        if (v == null) return "null";
        if (v.getClass().isArray()) return String.valueOf(snapshot(v));
        if (v instanceof Collection<?> || v instanceof Map<?, ?>) {
            return String.valueOf(snapshot(v));
        }
        return v.getClass().getSimpleName() + "(" + v + ")";
    }
}
