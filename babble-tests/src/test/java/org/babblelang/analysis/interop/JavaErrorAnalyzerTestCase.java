package org.babblelang.analysis.interop;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Executable;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * Java-value laws of {@link JavaErrorAnalyzer}, the bytecode inference of whether a Java call may
 * throw a {@code java.lang.Error} ({@code BIP054-D2}), over fixture methods whose bytecode covers
 * each rule: explicit throws by static type, rethrows of caught exceptions, assertion-only code,
 * explicit {@code VirtualMachineError}s, open dispatch, natives, {@code invokedynamic} and the
 * curated {@code nothrow} cut-off.
 */
public class JavaErrorAnalyzerTestCase {

    @SuppressWarnings("unused")
    static final class Fixtures {
        static int throwsException(int x) {
            if (x < 0) {
                throw new IllegalArgumentException("negative");
            }
            return x;
        }

        static int throwsError(int x) {
            if (x < 0) {
                throw new LinkageError("negative");
            }
            return x;
        }

        static int throwsOutOfMemory(int x) {
            if (x < 0) {
                throw new OutOfMemoryError("too large");
            }
            return x;
        }

        static int callsThrowsError(int x) {
            return throwsError(x) + 1;
        }

        static int recursive(int x) {
            return x <= 0 ? throwsException(x) : recursive(x - 1);
        }

        static int withFinally(int x) {
            try {
                return throwsException(x);
            } finally {
                counter++;
            }
        }

        static int synchronizedBlock(Object lock, int x) {
            synchronized (lock) {
                return throwsException(x);
            }
        }

        static void sneakyThrow(Throwable t) throws Throwable {
            throw t;
        }

        static void throwsCheckedParam(Exception e) throws Exception {
            throw e;
        }

        static void throwsReturnedThrowable() throws Throwable {
            throw make();
        }

        static void throwsReturnedException() throws Exception {
            throw makeException();
        }

        static Throwable make() {
            return new LinkageError("made");
        }

        static Exception makeException() {
            return new IllegalStateException("made");
        }

        static void throwsCast(Object o) throws Throwable {
            throw (Throwable) o;
        }

        static void throwsConditional(boolean b) throws Throwable {
            Throwable t;
            if (b) {
                t = new IllegalStateException("a");
            } else {
                t = new LinkageError("b");
            }
            throw t;
        }

        static RuntimeException failure = new IllegalStateException("field");

        static void throwsField() {
            throw failure;
        }

        static int asserts(int x) {
            assert x >= 0 : "negative";
            return x;
        }

        static int callsInterface(Runnable r) {
            r.run();
            return 1;
        }

        static int callsOverridable(Object o) {
            return o.hashCode();
        }

        static int callsFinalClass(String s) {
            return s.length();
        }

        static Supplier<Integer> makesLambda(int x) {
            return () -> x;
        }

        static String concatsObject(Object o) {
            return "value: " + o;
        }

        @SuppressWarnings("DefaultLocale")
        static String formatsScalars(int x) {
            return String.format("%s=%d", "x", x);
        }

        @SuppressWarnings("DefaultLocale")
        static String formatsObject(Object o) {
            return String.format("%s", o);
        }

        static String concatsScalars(String s, int x) {
            return s + x;
        }

        static int[] clonesArray(int[] xs) {
            return xs.clone();
        }

        static long callsCuratedNative() {
            int[] a = new int[2];
            System.arraycopy(new int[] {1, 2}, 0, a, 0, 2);
            return a[1];
        }

        static native int uncuratedNative(Object o);

        static int callsUncuratedNative(Object o) {
            return uncuratedNative(o);
        }

        static int counter;

        static void throwsAssigned() {
            throw failure = new IllegalStateException("assigned");
        }

        static int readsBadInit() {
            return BadInit.VALUE;
        }

        static int readsGoodInit() {
            return GoodInit.VALUE;
        }

        static Object allocatesBadInit() {
            return new BadInitSub();
        }

        Fixtures() {}

        Fixtures(int x) {
            if (x < 0) {
                throw new LinkageError("negative");
            }
        }

        static final class BadInit {
            static final int VALUE;

            static {
                if (Boolean.getBoolean("babble.test.neverSet")) {
                    throw new LinkageError("init");
                }
                VALUE = 1;
            }
        }

        static final class GoodInit {
            static final int VALUE;

            static {
                VALUE = "a".length();
            }
        }

        static class BadInitBase {
            static {
                if (Boolean.getBoolean("babble.test.neverSet")) {
                    throw new LinkageError("init");
                }
            }
        }

        static final class BadInitSub extends BadInitBase {}

        abstract static class Base {
            abstract int value();

            int open() {
                return value();
            }
        }
    }

    private static boolean throwsError(String name, Class<?>... params) throws Exception {
        return throwsError(Fixtures.class.getDeclaredMethod(name, params));
    }

    private static boolean throwsError(Executable exec) {
        return JavaErrorAnalyzer.throwsJavaError(exec, AxiomRegistry.standard(), null);
    }

    @Test
    public void explicitThrowsFollowTheirStaticType() throws Exception {
        assertFalse(throwsError("throwsException", int.class));
        assertTrue(throwsError("throwsError", int.class));
        assertTrue(throwsError("callsThrowsError", int.class));
        assertFalse(throwsError("recursive", int.class));
        assertFalse(throwsError("throwsOutOfMemory", int.class));
        assertTrue(throwsError("sneakyThrow", Throwable.class));
        assertFalse(throwsError("throwsCheckedParam", Exception.class));
        assertTrue(throwsError("throwsReturnedThrowable"));
        assertFalse(throwsError("throwsReturnedException"));
        assertTrue(throwsError("throwsCast", Object.class));
        assertTrue(throwsError("throwsConditional", boolean.class));
        assertFalse(throwsError("throwsField"));
        // A PUTSTATIC does not produce the thrown value, so its type is not trusted.
        assertTrue(throwsError("throwsAssigned"));
    }

    @Test
    public void rethrowsAndAssertionsAddNothing() throws Exception {
        assertFalse(throwsError("withFinally", int.class));
        assertFalse(throwsError("synchronizedBlock", Object.class, int.class));
        assertFalse(throwsError("asserts", int.class));
    }

    @Test
    public void classpathStaticInitializersAreWalked() throws Exception {
        assertTrue(throwsError("readsBadInit"));
        assertFalse(throwsError("readsGoodInit"));
        assertTrue(throwsError("allocatesBadInit"));
        // A sealed JDK hierarchy (AbstractStringBuilder) is walked through its implementations,
        // and the JDK's own initializers are assumed to succeed.
        assertFalse(throwsError(StringBuilder.class.getMethod("append", String.class)));
        assertFalse(throwsError(String.class.getMethod("substring", int.class)));
        assertFalse(throwsError(Integer.class.getMethod("parseInt", String.class)));
    }

    @Test
    public void openDispatchNativesAndIndy() throws Exception {
        assertTrue(throwsError("callsInterface", Runnable.class));
        assertTrue(throwsError("callsOverridable", Object.class));
        assertFalse(throwsError("callsFinalClass", String.class));
        assertFalse(throwsError("makesLambda", int.class));
        assertTrue(throwsError("concatsObject", Object.class));
        assertFalse(throwsError("concatsScalars", String.class, int.class));
        assertFalse(throwsError("formatsScalars", int.class));
        assertTrue(throwsError("formatsObject", Object.class));
        assertFalse(throwsError("clonesArray", int[].class));
        assertFalse(throwsError("callsCuratedNative"));
        assertTrue(throwsError("callsUncuratedNative", Object.class));
    }

    @Test
    public void rootsConstructorsAndCache() throws Exception {
        assertFalse(throwsError(Fixtures.class.getDeclaredConstructor()));
        assertTrue(throwsError(Fixtures.class.getDeclaredConstructor(int.class)));
        assertTrue(throwsError(Fixtures.Base.class.getDeclaredMethod("value")));
        assertTrue(throwsError(Fixtures.Base.class.getDeclaredMethod("open")));
        assertTrue(throwsError(Runnable.class.getMethod("run")));
        assertTrue(throwsError((Executable) null));
        assertFalse(throwsError(Math.class.getMethod("floorDiv", int.class, int.class)));
        assertFalse(throwsError(Math.class.getMethod("floorDiv", int.class, int.class)));
        assertTrue(
                throwsError(java.util.HashMap.class.getMethod("put", Object.class, Object.class)));
        assertTrue(
                JavaErrorAnalyzer.throwsJavaError(
                        Fixtures.class.getDeclaredMethod("throwsError", int.class), null, null));
        assertFalse(
                JavaErrorAnalyzer.throwsJavaError(
                        Fixtures.class.getDeclaredMethod("callsCuratedNative"),
                        AxiomRegistry.standard(),
                        Fixtures.class.getClassLoader()));
    }
}
