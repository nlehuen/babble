package org.babblelang.tests;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.babblelang.analysis.interop.AxiomDumper;
import org.babblelang.analysis.interop.AxiomRegistry;
import org.babblelang.analysis.interop.CallbackLifetimes;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Callbacks that run only during the call ({@code BIP054-D9}) and classes whose structure is
 * immutable ({@code BIP054-I4}), both read from bytecode.
 */
public class JavaPocketsTestCase {
    /** Methods that run their callback, or may keep it. The callback is the first parameter. */
    @SuppressWarnings("unused")
    public static class Callbacks {
        static Object kept;
        private final List<Object> list = new ArrayList<>();
        private final Object[] array = new Object[1];
        private Object field;

        public static void duringRun(Runnable r, long wide, String s) {
            if (r != null && wide > s.length()) {
                r.run();
            }
        }

        public static void duringLoop(Runnable r, double wide) {
            for (int i = 0; i < wide; i++) {
                r.run();
            }
        }

        public static void duringHelper(Runnable r) {
            helper(1L, r);
        }

        private static Runnable helper(long wide, Runnable r) {
            r.run();
            return r;
        }

        public static void duringRecursion(Runnable r, int n) {
            if (n > 0) {
                duringRecursion(r, n - 1);
            }
            r.run();
        }

        public static boolean duringTest(Object r) {
            Runnable run = (Runnable) r;
            run.run();
            return r instanceof Consumer<?> && r.getClass().isInterface();
        }

        public static int duringCatch(Supplier<int[]> r) {
            try {
                return r.get().length + r.get()[0];
            } catch (RuntimeException e) {
                return r.get().length;
            }
        }

        public static String duringCast(Object r) {
            return r instanceof String s ? keepString(s) : "";
        }

        private static String keepString(String s) {
            kept = s;
            return s;
        }

        public void keptInField(Runnable r) {
            field = r;
        }

        public static void keptInStatic(Runnable r) {
            kept = r;
        }

        public void keptInArray(Runnable r) {
            array[0] = r;
        }

        public void keptInList(Runnable r) {
            list.add(r);
        }

        public static Runnable keptByReturn(Runnable r) {
            return r;
        }

        public static Runnable keptByLambda(Runnable r) {
            return () -> r.run();
        }

        public static void keptByThread(Runnable r) {
            new Thread(r).start();
        }

        public static void keptThroughHelper(Runnable r) {
            kept = helper(1L, r);
        }

        public static void keptThroughBranch(Runnable r, boolean b) {
            Object o = b ? "x" : r;
            kept = o;
        }

        public static void keptByItself(Consumer<Object> r) {
            r.accept(r);
        }

        public static void keptByDefaultMethod(Consumer<Object> r) {
            var _ = r.andThen(r);
        }

        public static void keptByOverride(Runnable r, Callbacks other) {
            other.keptInField(r);
        }

        public static native void keptByNative(Runnable r);

        public static void keptByThrow(RuntimeException r) {
            throw r;
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "duringRun",
                "duringLoop",
                "duringHelper",
                "duringRecursion",
                "duringTest",
                "duringCatch",
                "duringCast",
                "keptInField",
                "keptInStatic",
                "keptInArray",
                "keptInList",
                "keptByReturn",
                "keptByLambda",
                "keptByThread",
                "keptThroughHelper",
                "keptThroughBranch",
                "keptByItself",
                "keptByDefaultMethod",
                "keptByOverride",
                "keptByNative",
                "keptByThrow"
            })
    void followsACallbackThroughTheBytecode(String name) {
        var method =
                List.of(Callbacks.class.getDeclaredMethods()).stream()
                        .filter(m -> m.getName().equals(name))
                        .findFirst()
                        .orElseThrow();
        Assertions.assertEquals(
                name.startsWith("during"), CallbackLifetimes.runsOnlyDuringCall(method, 0));
    }

    public record Point(double x, String label) {}

    public record Segment(Point from, Point to, LocalDate at) {}

    public enum Level {
        LOW,
        HIGH
    }

    public record Graded(Level level, Integer score) {}

    public record WithArray(int[] data) {}

    public record WithList(List<String> data) {}

    public record Generic<T>(T value) {}

    public record WithGeneric(java.util.Optional<int[]> value) {}

    public static class NotFinal {
        final int x = 1;
    }

    public static final class NotFinalField {
        int x;
    }

    public static class Counter {
        int n;
    }

    public static final class MutableParent extends Counter {
        final int x = 1;
    }

    public static final class LeaksThis {
        static Object last;
        final int x;

        public LeaksThis(int x) {
            last = this;
            this.x = x;
        }
    }

    public static final class NativeMemory {
        final long address;

        public NativeMemory(long address) {
            this.address = address;
        }

        native int read(long address);
    }

    public static final class Node {
        final Node next = null;
    }

    @ParameterizedTest
    @ValueSource(classes = {Point.class, Segment.class, LocalDate.class, java.util.UUID.class})
    void provesAnImmutableStructure(Class<?> cls) {
        Assertions.assertTrue(dump(cls).startsWith("# verified: immutable\n"), dump(cls));
    }

    @ParameterizedTest
    @ValueSource(classes = {Level.class, Graded.class})
    void provesEnumsAndBoxes(Class<?> cls) {
        Assertions.assertTrue(dump(cls).startsWith("# verified: immutable\n"), dump(cls));
    }

    @ParameterizedTest
    @ValueSource(
            classes = {
                WithArray.class,
                WithList.class,
                Generic.class,
                WithGeneric.class,
                NotFinal.class,
                NotFinalField.class,
                MutableParent.class,
                LeaksThis.class,
                NativeMemory.class,
                Runnable.class
            })
    void refusesAStructureThatMayChange(Class<?> cls) {
        Assertions.assertFalse(dump(cls).contains("immutable"), dump(cls));
    }

    private static String dump(Class<?> cls) {
        AxiomRegistry axioms = AxiomRegistry.standard();
        return AxiomDumper.dumpClass(cls, axioms);
    }
}
