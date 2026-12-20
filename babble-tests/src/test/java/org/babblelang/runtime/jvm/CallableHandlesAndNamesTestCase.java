package org.babblelang.runtime.jvm;

import java.io.StringWriter;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.IntUnaryOperator;
import java.util.function.Predicate;
import org.babblelang.analysis.model.JvmMethodNames;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.common.CallSite;
import org.babblelang.common.ClassShape;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Direct Java-value law and boundary tests for {@link ScriptRuntime}, {@link CallableHandles},
 * {@link CompiledFunction}, {@link CompiledMethod}, {@link SiteConstants}, and {@link
 * JvmMethodNames} ({@code BIP065-I1}, {@code BIP065-I2}).
 */
public class CallableHandlesAndNamesTestCase {
    private static final CallSite SITE = new CallSite("test.ba", 1, "f", new String[0]);

    public static int sampleStaticAdd(int a, int b) {
        return a + b;
    }

    public static String sampleStaticOpt(int a, double b, int mask) {
        double effB = (mask & 1) != 0 ? 2.5 : b;
        return a + ":" + effB;
    }

    public static long sampleWideScalars(
            byte b, short s, int i, long l, float f, double d, char c, boolean z, Object boxed) {
        return b + s + i + l + (long) f + (long) d + c + (z ? 1 : 0) + (boxed != null ? 10 : 0);
    }

    public static Object sampleArrayFn(
            CompiledFunction self, Object thiz, Object[] args, String[] names, CallSite site) {
        return args.length + ":" + (ScriptRuntime.current() != null);
    }

    public static final class SampleReceiver {
        final int base;

        SampleReceiver(int base) {
            this.base = base;
        }

        public int addOpt(int x, int mask) {
            int eff = (mask & 1) != 0 ? 10 : x;
            return base + eff;
        }

        public int addReq(int x) {
            return base + x;
        }

        public Object arrayMethod(Object[] args, String[] names, CallSite site) {
            return base + args.length;
        }
    }

    @Test
    public void testScriptRuntimeAmbientBindingsAndClassRegistry() {
        ScriptRuntime.runWith(
                null,
                () -> {
                    Assertions.assertNull(ScriptRuntime.currentOrNull());
                    ScriptRuntime def = ScriptRuntime.current();
                    Assertions.assertNotNull(def);

                    ScriptRuntime rt1 =
                            new ScriptRuntime(new Namespace(), new StringWriter(), null);
                    ScriptRuntime rtNoLocal =
                            new ScriptRuntime(new Namespace(), new StringWriter(), null, null);

                    Assertions.assertNull(
                            ScriptRuntime.withIfAbsent(null, ScriptRuntime::currentOrNull));
                    Assertions.assertSame(
                            rt1, ScriptRuntime.withIfAbsent(rt1, ScriptRuntime::current));
                    Assertions.assertNull(ScriptRuntime.currentOrNull());

                    ScriptRuntime.with(
                            rt1,
                            () -> {
                                Assertions.assertSame(rt1, ScriptRuntime.current());
                                Assertions.assertSame(
                                        rt1,
                                        ScriptRuntime.withIfAbsent(
                                                rtNoLocal, ScriptRuntime::current));
                                Assertions.assertSame(
                                        rtNoLocal,
                                        ScriptRuntime.with(rtNoLocal, ScriptRuntime::current));
                                Assertions.assertNull(
                                        ScriptRuntime.with(null, ScriptRuntime::currentOrNull));
                                Assertions.assertSame(rt1, ScriptRuntime.current());
                                return null;
                            });
                    Assertions.assertNull(ScriptRuntime.currentOrNull());

                    Assertions.assertEquals(
                            "ok",
                            ScriptRuntime.callBridge(
                                    rt1,
                                    () -> {
                                        Assertions.assertSame(rt1, ScriptRuntime.current());
                                        return "ok";
                                    }));
                    java.io.IOException checked = new java.io.IOException("boom");
                    Throwable thrownCall =
                            Assertions.assertThrows(
                                    java.io.IOException.class,
                                    () ->
                                            ScriptRuntime.callBridge(
                                                    rt1,
                                                    () -> {
                                                        throw checked;
                                                    }));
                    Assertions.assertSame(checked, thrownCall);
                    Assertions.assertNull(ScriptRuntime.currentOrNull());

                    java.util.concurrent.atomic.AtomicReference<ScriptRuntime> seen =
                            new java.util.concurrent.atomic.AtomicReference<>();
                    ScriptRuntime.runBridge(rt1, () -> seen.set(ScriptRuntime.current()));
                    Assertions.assertSame(rt1, seen.get());
                    Throwable thrownRun =
                            Assertions.assertThrows(
                                    java.io.IOException.class,
                                    () ->
                                            ScriptRuntime.runBridge(
                                                    rt1,
                                                    () -> {
                                                        throw checked;
                                                    }));
                    Assertions.assertSame(checked, thrownRun);
                    Assertions.assertNull(ScriptRuntime.currentOrNull());

                    BabbleClass dummy =
                            new BabbleClass(
                                    new ClassShape(
                                            ClassShape.Kind.CLASS,
                                            "D",
                                            new String[0],
                                            new int[0],
                                            new String[0],
                                            new int[0],
                                            0,
                                            -1,
                                            new String[0],
                                            new int[0],
                                            "D#1",
                                            new String[0],
                                            new String[0],
                                            null),
                                    new Namespace(),
                                    new Object[0],
                                    (instance, cls, args, names, site) -> instance,
                                    new Object[0],
                                    null);
                    ScriptRuntime.registerCompiledClass(null, SampleReceiver.class, dummy);
                    ScriptRuntime.registerCompiledClass(rt1, null, dummy);
                    ScriptRuntime.registerCompiledClass(rt1, SampleReceiver.class, null);
                    Assertions.assertSame(
                            dummy, ScriptRuntime.compiledClass(null, SampleReceiver.class, dummy));
                    Assertions.assertSame(
                            dummy,
                            ScriptRuntime.compiledClass(rtNoLocal, SampleReceiver.class, dummy));
                    ScriptRuntime.registerCompiledClass(rtNoLocal, SampleReceiver.class, dummy);
                    ScriptRuntime.registerCompiledClass(rt1, SampleReceiver.class, dummy);
                    Assertions.assertSame(
                            dummy, ScriptRuntime.compiledClass(rt1, SampleReceiver.class, null));
                    Assertions.assertSame(
                            dummy,
                            ScriptRuntime.compiledClass(
                                    rt1, CallableHandlesAndNamesTestCase.class, dummy));
                });
    }

    @Test
    public void testCallableHandlesMetaPositionalAndAdapters() throws Throwable {
        Assertions.assertEquals(0, CallableHandles.unpackWidenRanks(null, 3).length);
        Assertions.assertEquals(0, CallableHandles.unpackWidenRanks("", 3).length);
        byte[] ranks = CallableHandles.unpackWidenRanks("16", 4);
        Assertions.assertArrayEquals(new byte[] {0, 5, -1, -1}, ranks);

        MethodHandles.Lookup lk = MethodHandles.lookup();
        MethodHandle mhAdd =
                lk.findStatic(
                        CallableHandlesAndNamesTestCase.class,
                        "sampleStaticAdd",
                        MethodType.methodType(int.class, int.class, int.class));
        CallableHandles.Meta metaNulls =
                new CallableHandles.Meta(
                        mhAdd, true, 0, false, 2, 2, -1, null, null, null, new String[0], null);
        Assertions.assertEquals(0, metaNulls.params().length);
        Assertions.assertEquals(0, metaNulls.optionalParams().length);
        Assertions.assertNull(metaNulls.paramChecks());
        Assertions.assertFalse(metaNulls.isOptional(-1));
        Assertions.assertFalse(metaNulls.isOptional(0));
        Assertions.assertEquals(-1, metaNulls.widenRank(-1));
        Assertions.assertEquals(-1, metaNulls.widenRank(5));

        CallableHandles.Meta metaAdd =
                new CallableHandles.Meta(
                        mhAdd,
                        true,
                        0,
                        false,
                        2,
                        2,
                        -1,
                        new String[] {"a", "b"},
                        new boolean[] {false, false},
                        null,
                        null,
                        "add");
        Assertions.assertNull(metaAdd.positionalHandle(1));
        Assertions.assertNull(metaAdd.positionalHandle(3));
        MethodHandle pos2 = metaAdd.positionalHandle(2);
        Assertions.assertNotNull(pos2);
        Assertions.assertSame(pos2, metaAdd.positionalHandle(2));
        Assertions.assertEquals(9, pos2.invoke(4, 5));
        Assertions.assertThrows(BabbleException.class, () -> pos2.invoke(Arguments.MISSING, 5));

        MethodHandle mhOpt =
                lk.findStatic(
                        CallableHandlesAndNamesTestCase.class,
                        "sampleStaticOpt",
                        MethodType.methodType(String.class, int.class, double.class, int.class));
        CallableHandles.Meta metaOpt =
                new CallableHandles.Meta(
                        mhOpt,
                        true,
                        0,
                        false,
                        1,
                        2,
                        -1,
                        new String[] {"a", "b"},
                        new boolean[] {false, true},
                        new byte[] {-1, 5},
                        null,
                        "opt");
        MethodHandle optPos1 = metaOpt.positionalHandle(1);
        MethodHandle optPos2 = metaOpt.positionalHandle(2);
        Assertions.assertEquals("3:2.5", optPos1.invoke(3));
        Assertions.assertEquals("3:4.0", optPos2.invoke(3, 4));
        Assertions.assertEquals("3:2.5", optPos2.invoke(3, Arguments.MISSING));
        Assertions.assertThrows(BabbleException.class, () -> optPos1.invoke(Arguments.MISSING));

        MethodHandle mhWide =
                lk.findStatic(
                        CallableHandlesAndNamesTestCase.class,
                        "sampleWideScalars",
                        MethodType.methodType(
                                long.class,
                                byte.class,
                                short.class,
                                int.class,
                                long.class,
                                float.class,
                                double.class,
                                char.class,
                                boolean.class,
                                Object.class));
        CallableHandles.Meta metaWide =
                new CallableHandles.Meta(
                        mhWide,
                        true,
                        0,
                        false,
                        9,
                        9,
                        -1,
                        new String[] {"b", "s", "i", "l", "f", "d", "c", "z", "o"},
                        new boolean[9],
                        new byte[] {0, 1, 2, 3, 4, 5, -1, -1, 5},
                        null,
                        "wide");
        MethodHandle widePos = metaWide.positionalHandle(9);
        Object wideRes = widePos.invoke((byte) 1, (byte) 2, (short) 3, 4, 5, 6.0f, 'A', true, 7);
        Assertions.assertEquals(1L + 2L + 3L + 4L + 5L + 6L + 'A' + 1L + 10L, wideRes);
        Assertions.assertThrows(
                BabbleException.class,
                () -> widePos.invoke(Arguments.MISSING, (short) 2, 3, 4L, 5f, 6d, 'A', true, 7));
        Assertions.assertThrows(
                BabbleException.class,
                () -> widePos.invoke((byte) 1, Arguments.MISSING, 3, 4L, 5f, 6d, 'A', true, 7));
        Assertions.assertThrows(
                BabbleException.class,
                () ->
                        widePos.invoke(
                                (byte) 1, (short) 2, 3, Arguments.MISSING, 5f, 6d, 'A', true, 7));
        Assertions.assertThrows(
                BabbleException.class,
                () ->
                        widePos.invoke(
                                (byte) 1, (short) 2, 3, 4L, Arguments.MISSING, 6d, 'A', true, 7));
        Assertions.assertThrows(
                BabbleException.class,
                () ->
                        widePos.invoke(
                                (byte) 1, (short) 2, 3, 4L, 5f, Arguments.MISSING, 'A', true, 7));
        Assertions.assertThrows(
                BabbleException.class,
                () ->
                        widePos.invoke(
                                (byte) 1, (short) 2, 3, 4L, 5f, 6d, Arguments.MISSING, true, 7));
        Assertions.assertThrows(
                BabbleException.class,
                () ->
                        widePos.invoke(
                                (byte) 1, (short) 2, 3, 4L, 5f, 6d, 'A', Arguments.MISSING, 7));
        Assertions.assertThrows(
                BabbleException.class,
                () ->
                        widePos.invoke(
                                (byte) 1, (short) 2, 3, 4L, 5f, 6d, 'A', true, Arguments.MISSING));

        // Receiver-prefixed (prefixCount == 1) positional handles (required-only & optional) +
        // array-convention CompiledFunction/CompiledMethod with explicit ScriptRuntime.
        MethodHandle mhRecvReq =
                lk.findVirtual(
                        SampleReceiver.class,
                        "addReq",
                        MethodType.methodType(int.class, int.class));
        CallableHandles.Meta metaRecvReq =
                new CallableHandles.Meta(
                        mhRecvReq,
                        true,
                        1,
                        false,
                        1,
                        1,
                        -1,
                        new String[] {"x"},
                        new boolean[] {false},
                        null,
                        null,
                        "addReq");
        Assertions.assertEquals(
                15, metaRecvReq.positionalHandle(1).invoke(new SampleReceiver(10), 5));

        MethodHandle mhRecvOpt =
                lk.findVirtual(
                        SampleReceiver.class,
                        "addOpt",
                        MethodType.methodType(int.class, int.class, int.class));
        CallableHandles.Meta metaRecvOpt =
                new CallableHandles.Meta(
                        mhRecvOpt,
                        true,
                        1,
                        false,
                        0,
                        1,
                        -1,
                        new String[] {"x"},
                        new boolean[] {true},
                        null,
                        null,
                        "addOpt");
        Assertions.assertEquals(20, metaRecvOpt.positionalHandle(0).invoke(new SampleReceiver(10)));
        Assertions.assertEquals(
                17, metaRecvOpt.positionalHandle(1).invoke(new SampleReceiver(10), 7));

        MethodHandle mhArrayFn =
                lk.findStatic(
                        CallableHandlesAndNamesTestCase.class,
                        "sampleArrayFn",
                        MethodType.methodType(
                                Object.class,
                                CompiledFunction.class,
                                Object.class,
                                Object[].class,
                                String[].class,
                                CallSite.class));
        CallableHandles.Meta metaArrayFn =
                SiteConstants.functionMeta(
                        lk,
                        "_",
                        CallableHandles.Meta.class,
                        mhArrayFn,
                        0,
                        0,
                        0,
                        -1,
                        "",
                        "",
                        "",
                        "",
                        "");
        Assertions.assertNull(metaArrayFn.positionalHandle(0));
        CompiledFunction cf = new CompiledFunction(metaArrayFn, null, null);
        Assertions.assertNull(cf.spec());
        Assertions.assertSame(mhArrayFn, cf.target());
        Assertions.assertNull(cf.name());
        ScriptRuntime altRt = new ScriptRuntime(new Namespace(), new StringWriter(), null);
        Assertions.assertEquals("2:true", cf.invoke(null, altRt, new Object[] {1, 2}, null, SITE));

        MethodHandle mhArrayMethod =
                lk.findVirtual(
                        SampleReceiver.class,
                        "arrayMethod",
                        MethodType.methodType(
                                Object.class, Object[].class, String[].class, CallSite.class));
        CompiledMethod cm =
                SiteConstants.compiledMethod(
                        lk,
                        "_",
                        CompiledMethod.class,
                        mhArrayMethod,
                        0,
                        0,
                        0,
                        -1,
                        "m",
                        "",
                        "",
                        "",
                        "");
        Assertions.assertNull(cm.spec());
        Assertions.assertSame(mhArrayMethod, cm.target());
        Assertions.assertEquals(
                13, cm.invoke(new SampleReceiver(10), altRt, new Object[] {1, 2, 3}, null, SITE));
    }

    @Test
    public void testJvmMethodNamesEdgeCases() throws Exception {
        LoweringTargets.FunctionSignature emptyStrSig =
                new LoweringTargets.FunctionSignature(
                        new PrimitiveKind[0],
                        PrimitiveKind.NONE,
                        0,
                        -1,
                        new String[0],
                        "Ljava/lang/String;",
                        new boolean[0],
                        null);
        LoweringTargets.FunctionSignature arrayFallbackSig =
                new LoweringTargets.FunctionSignature(
                        new PrimitiveKind[245],
                        PrimitiveKind.INT,
                        0,
                        -1,
                        new String[245],
                        "I",
                        new boolean[245],
                        null);
        Arrays.fill(arrayFallbackSig.parameterKinds(), PrimitiveKind.INT);

        Assertions.assertEquals("m$", JvmMethodNames.interfaceBaseMethodName(null, emptyStrSig));
        Assertions.assertEquals("m$", JvmMethodNames.interfaceBaseMethodName("", emptyStrSig));
        Assertions.assertEquals("m$$x", JvmMethodNames.interfaceBaseMethodName("$x", emptyStrSig));
        Assertions.assertEquals(
                "m$",
                JvmMethodNames.resolveClassMethodName(
                        null, emptyStrSig, false, true, true, true, List.of(), Map.of()));
        Assertions.assertEquals(
                "m$",
                JvmMethodNames.resolveClassMethodName(
                        "", emptyStrSig, false, true, true, true, List.of(), Map.of()));
        Assertions.assertEquals(
                "m$$x",
                JvmMethodNames.resolveClassMethodName(
                        "$x", emptyStrSig, false, true, true, true, List.of(), Map.of()));
        Assertions.assertEquals(
                "em$compareTo",
                JvmMethodNames.resolveClassMethodName(
                        "compareTo", emptyStrSig, true, true, true, true, List.of(), Map.of()));
        Assertions.assertEquals(
                "em$values",
                JvmMethodNames.resolveClassMethodName(
                        "values", emptyStrSig, true, true, true, true, List.of(), Map.of()));

        Assertions.assertFalse(
                JvmMethodNames.isDirectObjectToString("other", emptyStrSig, true, true));
        Assertions.assertFalse(JvmMethodNames.isDirectObjectToString("toString", null, true, true));
        Assertions.assertFalse(
                JvmMethodNames.isDirectObjectToString("toString", arrayFallbackSig, true, true));

        Method intOp = IntUnaryOperator.class.getMethod("applyAsInt", int.class);
        Method predOp = Predicate.class.getMethod("test", Object.class);
        Assertions.assertTrue(JvmMethodNames.canImplementJavaMethodDirectly(intOp, true, false));
        Assertions.assertFalse(JvmMethodNames.canImplementJavaMethodDirectly(intOp, false, false));
        Assertions.assertFalse(JvmMethodNames.canImplementJavaMethodDirectly(intOp, true, true));
        Assertions.assertFalse(JvmMethodNames.canImplementJavaMethodDirectly(predOp, true, false));

        // Non-interface Class entries and >240-slot overload signatures are handled cleanly.
        List<String> bigOverloads =
                JvmMethodNames.resolveClassOverloadMethodNames(
                        "big",
                        List.of(arrayFallbackSig, emptyStrSig),
                        false,
                        null,
                        true,
                        null,
                        Arrays.asList(null, String.class, Runnable.class),
                        Map.of());
        Assertions.assertEquals(List.of("big", "big"), bigOverloads);
    }
}
