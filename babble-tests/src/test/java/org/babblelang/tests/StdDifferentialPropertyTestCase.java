package org.babblelang.tests;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Random;
import java.util.TreeMap;
import java.util.TreeSet;
import org.babblelang.analysis.model.CompilationTarget;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.ClassPathModuleSource;
import org.babblelang.engine.MapModuleSource;
import org.babblelang.engine.StdModuleSource;
import org.babblelang.runtime.jvm.Callable;
import org.babblelang.runtime.jvm.Members;
import org.babblelang.runtime.jvm.Module;
import org.babblelang.runtime.jvm.ScriptRuntime;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Layer 4 differential property suite ({@code BIP051-D16}, {@code BIP051-D18}): verifies
 * pure-Babble {@code std/math} ({@code fdlibm}) against {@link StrictMath} and randomized stateful
 * differential fuzzing of pure-Babble {@code std/collections} against {@code java.util.*}.
 */
public class StdDifferentialPropertyTestCase {
    private static final ClassPathModuleSource EMBEDDED_STD =
            new ClassPathModuleSource(
                    StdModuleSource.class.getClassLoader(), StdModuleSource.STD_RESOURCE_PREFIX);

    @Test
    public void testPortableFdlibmMatchesStrictMath() throws Exception {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, "compile");
        StdModuleSource portable =
                new StdModuleSource(
                        new MapModuleSource(),
                        List.of(),
                        EMBEDDED_STD,
                        CompilationTarget.JVM,
                        true,
                        true);
        engine.put(BabbleScriptEngine.MODULE_SOURCE, portable);

        Module math = (Module) engine.eval("import(\"std/math\")");
        ScriptRuntime rt = engine.createRuntime(engine.getContext());

        double[] specials = {
            Double.NaN,
            Double.POSITIVE_INFINITY,
            Double.NEGATIVE_INFINITY,
            0.0,
            -0.0,
            1.0,
            -1.0,
            0.5,
            -0.5,
            2.0,
            -2.0,
            Math.PI,
            -Math.PI,
            Math.PI / 2.0,
            Math.PI / 4.0,
            1e-12,
            -1e-12,
            1e-300,
            Double.MIN_VALUE,
            Double.MIN_NORMAL,
            10.0,
            -10.0,
            100.0,
            -100.0,
            709.0,
            -709.0,
            1000.0,
            -1000.0
        };

        Random rng = new Random(0xB4BB1E51L);
        double[] samples = new double[specials.length + 80];
        System.arraycopy(specials, 0, samples, 0, specials.length);
        for (int i = specials.length; i < samples.length; i++) {
            samples[i] = (rng.nextDouble() - 0.5) * 40.0;
        }

        Callable sqrt = (Callable) math.getMember("sqrt", false);
        Callable cbrt = (Callable) math.getMember("cbrt", false);
        Callable sin = (Callable) math.getMember("sin", false);
        Callable cos = (Callable) math.getMember("cos", false);
        Callable tan = (Callable) math.getMember("tan", false);
        Callable asin = (Callable) math.getMember("asin", false);
        Callable acos = (Callable) math.getMember("acos", false);
        Callable atan = (Callable) math.getMember("atan", false);
        Callable sinh = (Callable) math.getMember("sinh", false);
        Callable cosh = (Callable) math.getMember("cosh", false);
        Callable tanh = (Callable) math.getMember("tanh", false);
        Callable exp = (Callable) math.getMember("exp", false);
        Callable expm1 = (Callable) math.getMember("expm1", false);
        Callable log = (Callable) math.getMember("log", false);
        Callable log1p = (Callable) math.getMember("log1p", false);
        Callable log10 = (Callable) math.getMember("log10", false);
        Callable atan2 = (Callable) math.getMember("atan2", false);
        Callable pow = (Callable) math.getMember("pow", false);
        Callable hypot = (Callable) math.getMember("hypot", false);

        for (double x : samples) {
            assertUlps("sqrt", x, StrictMath.sqrt(x), call1(rt, sqrt, x), 0);
            assertUlps("cbrt", x, StrictMath.cbrt(x), call1(rt, cbrt, x), 2);
            assertUlps("sin", x, StrictMath.sin(x), call1(rt, sin, x), 2);
            assertUlps("cos", x, StrictMath.cos(x), call1(rt, cos, x), 2);
            assertUlps("tan", x, StrictMath.tan(x), call1(rt, tan, x), 4);
            assertUlps("asin", x, StrictMath.asin(x), call1(rt, asin, x), 3);
            assertUlps("acos", x, StrictMath.acos(x), call1(rt, acos, x), 3);
            assertUlps("atan", x, StrictMath.atan(x), call1(rt, atan, x), 2);
            assertUlps("sinh", x, StrictMath.sinh(x), call1(rt, sinh, x), 3);
            assertUlps("cosh", x, StrictMath.cosh(x), call1(rt, cosh, x), 3);
            assertUlps("tanh", x, StrictMath.tanh(x), call1(rt, tanh, x), 3);
            assertUlps("exp", x, StrictMath.exp(x), call1(rt, exp, x), 2);
            assertUlps("expm1", x, StrictMath.expm1(x), call1(rt, expm1, x), 2);
            assertUlps("log", x, StrictMath.log(x), call1(rt, log, x), 2);
            assertUlps("log1p", x, StrictMath.log1p(x), call1(rt, log1p, x), 4);
            assertUlps("log10", x, StrictMath.log10(x), call1(rt, log10, x), 3);
        }

        double[] pairs = {
            Double.NaN,
            Double.POSITIVE_INFINITY,
            Double.NEGATIVE_INFINITY,
            0.0,
            -0.0,
            1.0,
            -1.0,
            2.0,
            -2.0,
            0.5,
            3.0,
            -3.5,
            1e-150,
            1e150
        };
        for (double a : pairs) {
            for (double b : pairs) {
                assertUlps("atan2", a, StrictMath.atan2(a, b), call2(rt, atan2, a, b), 3);
                assertUlps("hypot", a, StrictMath.hypot(a, b), call2(rt, hypot, a, b), 2);
                if (Math.abs(a) < 1e10 && Math.abs(b) < 20.0) {
                    assertUlps("pow", a, StrictMath.pow(a, b), call2(rt, pow, a, b), 8);
                }
            }
        }
    }

    private static double call1(ScriptRuntime rt, Callable fn, double x) {
        return ((Number) fn.call(rt, new Object[] {x}, null, null)).doubleValue();
    }

    private static double call2(ScriptRuntime rt, Callable fn, double a, double b) {
        return ((Number) fn.call(rt, new Object[] {a, b}, null, null)).doubleValue();
    }

    private static void assertUlps(
            String name, double input, double expected, double actual, long maxUlps) {
        if (Double.isNaN(expected)) {
            Assertions.assertTrue(
                    Double.isNaN(actual), name + "(" + input + ") expected NaN, got " + actual);
            return;
        }
        if (Double.isInfinite(expected)) {
            Assertions.assertEquals(expected, actual, name + "(" + input + ") infinity mismatch");
            return;
        }
        if (expected == 0.0 && actual == 0.0) {
            return;
        }
        long eb = Double.doubleToRawLongBits(expected);
        long ab = Double.doubleToRawLongBits(actual);
        if (eb == ab) {
            return;
        }
        // Signed magnitude ordering for IEEE-754 double ULP distance
        long eo = eb < 0 ? (Long.MIN_VALUE - eb) : eb;
        long ao = ab < 0 ? (Long.MIN_VALUE - ab) : ab;
        long diff = Math.abs(eo - ao);
        Assertions.assertTrue(
                diff <= maxUlps,
                name
                        + "("
                        + input
                        + "): expected="
                        + expected
                        + " actual="
                        + actual
                        + " ulpDiff="
                        + diff
                        + " > "
                        + maxUlps);
    }

    private record PortableEnv(ScriptRuntime rt, Module col) {}

    private static PortableEnv loadPortableCollections() throws Exception {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, "compile");
        StdModuleSource portable =
                new StdModuleSource(
                        new MapModuleSource(),
                        List.of(),
                        EMBEDDED_STD,
                        CompilationTarget.JVM,
                        true,
                        true);
        engine.put(BabbleScriptEngine.MODULE_SOURCE, portable);
        Module col = (Module) engine.eval("import(\"std/collections\")");
        ScriptRuntime rt = engine.createRuntime(engine.getContext());
        return new PortableEnv(rt, col);
    }

    private static Object invoke(ScriptRuntime rt, Object recv, String method, Object... a) {
        Callable fn = (Callable) Members.select(recv, method, method);
        return fn.call(rt, a, null, null);
    }

    private static List<Object> drainIterable(ScriptRuntime rt, Object iterable) {
        Object rawIt = invoke(rt, iterable, "iterator");
        List<Object> out = new ArrayList<>();
        if (rawIt instanceof Iterator<?> jit) {
            while (jit.hasNext()) {
                out.add(jit.next());
            }
            return out;
        }
        while ((Boolean) invoke(rt, rawIt, "hasNext")) {
            out.add(invoke(rt, rawIt, "next"));
        }
        return out;
    }

    @Test
    public void testPortableArrayListMatchesJavaUtil() throws Exception {
        PortableEnv env = loadPortableCollections();
        ScriptRuntime rt = env.rt();
        Object bl = invoke(rt, env.col(), "arrayList");
        ArrayList<Integer> ref = new ArrayList<>();
        Random rng = new Random(0xA11A7157L);

        for (int step = 0; step < 1200; step++) {
            int op = rng.nextInt(100);
            if (op < 40) {
                int v = rng.nextInt(50);
                Assertions.assertEquals(ref.add(v), invoke(rt, bl, "add", v));
            } else if (op < 55 && !ref.isEmpty()) {
                int idx = rng.nextInt(ref.size() + 1);
                int v = rng.nextInt(50);
                ref.add(idx, v);
                invoke(rt, bl, "addAt", idx, v);
            } else if (op < 70 && !ref.isEmpty()) {
                int idx = rng.nextInt(ref.size());
                int v = rng.nextInt(50);
                Assertions.assertEquals(ref.set(idx, v), invoke(rt, bl, "set", idx, v));
            } else if (op < 85 && !ref.isEmpty()) {
                int idx = rng.nextInt(ref.size());
                Assertions.assertEquals(ref.remove(/* index */ idx), invoke(rt, bl, "remove", idx));
            } else if (op < 95) {
                int v = rng.nextInt(50);
                Assertions.assertEquals(ref.contains(v), invoke(rt, bl, "contains", v));
                Assertions.assertEquals(ref.indexOf(v), invoke(rt, bl, "indexOf", v));
                Assertions.assertEquals(ref.lastIndexOf(v), invoke(rt, bl, "lastIndexOf", v));
            } else {
                ref.clear();
                invoke(rt, bl, "clear");
            }
            Assertions.assertEquals(ref.size(), invoke(rt, bl, "size"));
            if (step % 50 == 0) {
                Assertions.assertEquals(ref, drainIterable(rt, bl));
                Assertions.assertEquals(ref, bl);
            }
        }
        Assertions.assertInstanceOf(List.class, bl);
        Assertions.assertEquals(ref, drainIterable(rt, bl));
        Assertions.assertEquals(ref, bl);
    }

    @Test
    public void testPortableLinkedHashSetAndMapMatchJavaUtil() throws Exception {
        PortableEnv env = loadPortableCollections();
        ScriptRuntime rt = env.rt();
        Object bSet = invoke(rt, env.col(), "linkedHashSet");
        Object bMap = invoke(rt, env.col(), "linkedHashMap");
        LinkedHashSet<Integer> refSet = new LinkedHashSet<>();
        LinkedHashMap<String, Integer> refMap = new LinkedHashMap<>();
        Random rng = new Random(0xBA5E5E7L);

        for (int step = 0; step < 1200; step++) {
            int k = rng.nextInt(64);
            String sk = "k" + k;
            int op = rng.nextInt(100);
            if (op < 55) {
                int v = rng.nextInt(1000);
                Assertions.assertEquals(refSet.add(k), invoke(rt, bSet, "add", k));
                Assertions.assertEquals(refMap.put(sk, v), invoke(rt, bMap, "put", sk, v));
            } else if (op < 85) {
                Assertions.assertEquals(refSet.remove(k), invoke(rt, bSet, "remove", k));
                Assertions.assertEquals(refMap.remove(sk), invoke(rt, bMap, "remove", sk));
            } else if (op < 96) {
                Assertions.assertEquals(refSet.contains(k), invoke(rt, bSet, "contains", k));
                Assertions.assertEquals(
                        refMap.containsKey(sk), invoke(rt, bMap, "containsKey", sk));
                Assertions.assertEquals(refMap.get(sk), invoke(rt, bMap, "get", sk));
            } else {
                refSet.clear();
                refMap.clear();
                invoke(rt, bSet, "clear");
                invoke(rt, bMap, "clear");
            }
            Assertions.assertEquals(refSet.size(), invoke(rt, bSet, "size"));
            Assertions.assertEquals(refMap.size(), invoke(rt, bMap, "size"));
            if (step % 60 == 0) {
                Assertions.assertEquals(new ArrayList<>(refSet), drainIterable(rt, bSet));
                Assertions.assertEquals(refSet, bSet);
                Assertions.assertEquals(refMap.keySet(), invoke(rt, bMap, "keySet"));
                Assertions.assertEquals(
                        new ArrayList<>(refMap.values()), invoke(rt, bMap, "values"));
                Assertions.assertEquals(refMap, bMap);
            }
        }
        Assertions.assertInstanceOf(java.util.Set.class, bSet);
        Assertions.assertInstanceOf(Map.class, bMap);
        Assertions.assertEquals(new ArrayList<>(refSet), drainIterable(rt, bSet));
        Assertions.assertEquals(refMap.keySet(), invoke(rt, bMap, "keySet"));
        Assertions.assertEquals(refMap, bMap);
    }

    @Test
    public void testPortableTreeSetAndTreeMapMatchJavaUtil() throws Exception {
        PortableEnv env = loadPortableCollections();
        ScriptRuntime rt = env.rt();
        Object bSet = invoke(rt, env.col(), "treeSet", new Object[] {null});
        Object bMap = invoke(rt, env.col(), "treeMap", new Object[] {null});
        TreeSet<Integer> refSet = new TreeSet<>();
        TreeMap<Integer, Integer> refMap = new TreeMap<>();
        Random rng = new Random(0x7EE3A9L);

        for (int step = 0; step < 1500; step++) {
            int k = rng.nextInt(120) - 60;
            int op = rng.nextInt(100);
            if (op < 55) {
                int v = rng.nextInt(10000);
                Assertions.assertEquals(refSet.add(k), invoke(rt, bSet, "add", k));
                Assertions.assertEquals(refMap.put(k, v), invoke(rt, bMap, "put", k, v));
            } else if (op < 88) {
                Assertions.assertEquals(refSet.remove(k), invoke(rt, bSet, "remove", k));
                Assertions.assertEquals(refMap.remove(k), invoke(rt, bMap, "remove", k));
            } else if (op < 97) {
                Assertions.assertEquals(refSet.contains(k), invoke(rt, bSet, "contains", k));
                Assertions.assertEquals(refMap.get(k), invoke(rt, bMap, "get", k));
                if (!refSet.isEmpty()) {
                    Assertions.assertEquals(refSet.first(), invoke(rt, bSet, "first"));
                    Assertions.assertEquals(refSet.last(), invoke(rt, bSet, "last"));
                    Assertions.assertEquals(refMap.firstKey(), invoke(rt, bMap, "firstKey"));
                    Assertions.assertEquals(refMap.lastKey(), invoke(rt, bMap, "lastKey"));
                }
            } else {
                refSet.clear();
                refMap.clear();
                invoke(rt, bSet, "clear");
                invoke(rt, bMap, "clear");
            }
            Assertions.assertEquals(refSet.size(), invoke(rt, bSet, "size"));
            Assertions.assertEquals(refMap.size(), invoke(rt, bMap, "size"));
            if (step % 75 == 0) {
                Assertions.assertEquals(new ArrayList<>(refSet), drainIterable(rt, bSet));
                Assertions.assertEquals(refSet, bSet);
                Assertions.assertEquals(refMap.keySet(), invoke(rt, bMap, "keySet"));
                Assertions.assertEquals(
                        new ArrayList<>(refMap.values()), invoke(rt, bMap, "values"));
                Assertions.assertEquals(refMap, bMap);
            }
        }
        Assertions.assertInstanceOf(java.util.SortedSet.class, bSet);
        Assertions.assertInstanceOf(java.util.SortedMap.class, bMap);
        Assertions.assertEquals(new ArrayList<>(refSet), drainIterable(rt, bSet));
        Assertions.assertEquals(refMap.keySet(), invoke(rt, bMap, "keySet"));
        Assertions.assertEquals(refMap, bMap);
    }

    @Test
    public void testPortableDequePriorityQueueBitSetAndLruCache() throws Exception {
        PortableEnv env = loadPortableCollections();
        ScriptRuntime rt = env.rt();
        Object bDq = invoke(rt, env.col(), "Deque");
        Object bPq = invoke(rt, env.col(), "PriorityQueue", new Object[] {null});
        Object bBs = invoke(rt, env.col(), "BitSet", 64);
        Object bLru = invoke(rt, env.col(), "LruCache", 8);

        ArrayDeque<Integer> refDq = new ArrayDeque<>();
        PriorityQueue<Integer> refPq = new PriorityQueue<>();
        BitSet refBs = new BitSet();
        LinkedHashMap<Integer, Integer> refLru =
                new LinkedHashMap<>(16, 0.75f, true) {
                    @Override
                    protected boolean removeEldestEntry(Map.Entry<Integer, Integer> eldest) {
                        return size() > 8;
                    }
                };
        Random rng = new Random(0xDEC0DE51L);

        for (int step = 0; step < 1000; step++) {
            int v = rng.nextInt(30);
            int bit = rng.nextInt(256);
            int op = rng.nextInt(100);
            if (op < 30) {
                refDq.addFirst(v);
                invoke(rt, bDq, "pushFirst", v);
                refPq.add(v);
                invoke(rt, bPq, "push", v);
                refBs.set(bit);
                invoke(rt, bBs, "set", bit);
                Assertions.assertEquals(
                        refLru.put(v % 14, step), invoke(rt, bLru, "put", v % 14, step));
            } else if (op < 60) {
                refDq.addLast(v);
                invoke(rt, bDq, "pushLast", v);
                Assertions.assertEquals(refPq.poll(), invoke(rt, bPq, "pop"));
                refBs.flip(bit);
                invoke(rt, bBs, "flip", bit);
                Assertions.assertEquals(refLru.get(v % 14), invoke(rt, bLru, "get", v % 14));
            } else if (op < 80) {
                Assertions.assertEquals(refDq.pollFirst(), invoke(rt, bDq, "popFirst"));
                Assertions.assertEquals(refPq.peek(), invoke(rt, bPq, "peek"));
                refBs.clear(bit);
                invoke(rt, bBs, "clear", bit);
                Assertions.assertEquals(refLru.remove(v % 14), invoke(rt, bLru, "remove", v % 14));
            } else {
                Assertions.assertEquals(refDq.pollLast(), invoke(rt, bDq, "popLast"));
                Assertions.assertEquals(refBs.get(bit), invoke(rt, bBs, "get", bit));
            }
            Assertions.assertEquals(refDq.size(), invoke(rt, bDq, "size"));
            Assertions.assertEquals(refPq.size(), invoke(rt, bPq, "size"));
            Assertions.assertEquals(refBs.cardinality(), invoke(rt, bBs, "cardinality"));
            Assertions.assertEquals(refBs.length(), invoke(rt, bBs, "length"));
            Assertions.assertEquals(refLru.size(), invoke(rt, bLru, "size"));
        }
        Assertions.assertEquals(new ArrayList<>(refDq), drainIterable(rt, bDq));
    }

    @Test
    public void testPortableDaTrieAgainstTreeMap() throws Exception {
        PortableEnv env = loadPortableCollections();
        ScriptRuntime rt = env.rt();
        Object bTrie = invoke(rt, env.col(), "trie");
        TreeMap<String, Integer> ref = new TreeMap<>();
        Random rng = new Random(0xDA7A1E51L);

        // Diverse alphabet: ASCII, NUL, 2-byte UTF-8, 3-byte CJK, emoji surrogate pairs, lone
        // surrogates
        String[] tokens = {
            "", "a", "ab", "abc", "b", "ba", "z", "\u0000", "é", "Ω", "中", "国", "🚀", "\ud800",
            "\udfff"
        };

        for (int step = 0; step < 1200; step++) {
            String key = randomTrieKey(rng, tokens);
            int op = rng.nextInt(100);
            if (op < 42) {
                Assertions.assertEquals(ref.put(key, step), invoke(rt, bTrie, "put", key, step));
            } else if (op < 64) {
                Assertions.assertEquals(ref.remove(key), invoke(rt, bTrie, "remove", key));
            } else if (op < 78) {
                Assertions.assertEquals(ref.get(key), invoke(rt, bTrie, "get", key));
                Assertions.assertEquals(
                        ref.containsKey(key), invoke(rt, bTrie, "containsKey", key));
                Assertions.assertEquals(
                        ref.getOrDefault(key, -999), invoke(rt, bTrie, "getOrDefault", key, -999));
            } else if (op < 88) {
                boolean expectedHasPrefix = false;
                List<String> expectedPrefKeys = new ArrayList<>();
                for (String k : ref.keySet()) {
                    if (k.startsWith(key)) {
                        expectedHasPrefix = true;
                        expectedPrefKeys.add(k);
                    }
                }
                Assertions.assertEquals(expectedHasPrefix, invoke(rt, bTrie, "hasPrefix", key));
                Object prefIter = invoke(rt, bTrie, "keysWithPrefix", key);
                Assertions.assertEquals(expectedPrefKeys, drainIterable(rt, prefIter));
            } else if (op < 95) {
                List<String> expectedCommonKeys = new ArrayList<>();
                Map.Entry<String, Integer> expectedLongest = null;
                for (Map.Entry<String, Integer> e : ref.entrySet()) {
                    if (key.startsWith(e.getKey())) {
                        expectedCommonKeys.add(e.getKey());
                        expectedLongest = e;
                    }
                }
                Object longest = invoke(rt, bTrie, "longestPrefixOf", key);
                if (expectedLongest == null) {
                    Assertions.assertNull(longest);
                } else {
                    Assertions.assertNotNull(longest);
                    Assertions.assertEquals(
                            expectedLongest.getKey(), invoke(rt, longest, "getKey"));
                    Assertions.assertEquals(
                            expectedLongest.getValue(), invoke(rt, longest, "getValue"));
                }
                Object cpIter = invoke(rt, bTrie, "commonPrefixesOf", key);
                List<Object> gotCp = drainIterable(rt, cpIter);
                List<String> gotCpKeys = new ArrayList<>();
                for (Object e : gotCp) {
                    gotCpKeys.add((String) invoke(rt, e, "getKey"));
                }
                Assertions.assertEquals(expectedCommonKeys, gotCpKeys);
            } else if (op < 98) {
                invoke(rt, bTrie, "compact");
            } else {
                ref.clear();
                invoke(rt, bTrie, "clear");
            }

            Assertions.assertEquals(ref.size(), invoke(rt, bTrie, "size"));
            Assertions.assertEquals(ref.isEmpty(), invoke(rt, bTrie, "isEmpty"));
            Assertions.assertEquals(
                    ref.isEmpty() ? null : ref.firstKey(), invoke(rt, bTrie, "firstKey"));
            Assertions.assertEquals(
                    ref.isEmpty() ? null : ref.lastKey(), invoke(rt, bTrie, "lastKey"));

            if (step % 150 == 0) {
                List<Object> gotEntries = drainIterable(rt, bTrie);
                Assertions.assertEquals(ref.size(), gotEntries.size());
                int idx = 0;
                for (Map.Entry<String, Integer> e : ref.entrySet()) {
                    Object ge = gotEntries.get(idx++);
                    Assertions.assertEquals(e.getKey(), invoke(rt, ge, "getKey"));
                    Assertions.assertEquals(e.getValue(), invoke(rt, ge, "getValue"));
                }
                // Also verify trieFrom round-trip
                Object rebuilt = invoke(rt, env.col(), "trieFrom", bTrie);
                Assertions.assertEquals(ref.size(), invoke(rt, rebuilt, "size"));
                Assertions.assertEquals(
                        new ArrayList<>(ref.keySet()),
                        drainIterable(rt, invoke(rt, rebuilt, "keysWithPrefix", "")));
            }
        }
    }

    private static String randomTrieKey(Random rng, String[] tokens) {
        int parts = rng.nextInt(5);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts; i++) {
            sb.append(tokens[rng.nextInt(tokens.length)]);
        }
        return sb.toString();
    }
}
