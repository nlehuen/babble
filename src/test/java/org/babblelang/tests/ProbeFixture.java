package org.babblelang.tests;

/**
 * Java code for {@code -crib} coverage probe tests ({@code BIP041-P5}), called from Babble cases.
 * Tests find the lines they probe by their {@code probe:} marker comments, so editing this file
 * doesn't break them.
 */
public final class ProbeFixture {

    private static boolean firstCallDone;

    private ProbeFixture() {}

    /** An {@code if} without {@code else} : the jump arm targets a join point. */
    public static int classify(int x) {
        int r = 0; // probe:classify-start
        if (x > 0) { // probe:classify-if
            r = 1; // probe:classify-then
        }
        return r;
    }

    /** A switch with two cases and a default. */
    public static String name(int x) {
        switch (x) { // probe:name-switch
            case 1:
                return "one";
            case 2:
                return "two";
            default:
                return "many";
        }
    }

    /** A hot loop whose branch takes only one arm while {@code n >= 0}. */
    public static int count(int n) {
        int s = 0;
        for (int i = 0; i < n; i++) {
            if (i < 0) { // probe:count-never
                s--;
            }
            s++; // probe:count-body
        }
        return s;
    }

    /** A path taken once per JVM, like a cache miss. */
    public static int firstCall() {
        if (!firstCallDone) {
            firstCallDone = true;
            return 1; // probe:first-call
        }
        return 0;
    }

    /** A line reached only on another thread. */
    public static int onThread() throws InterruptedException {
        int[] box = new int[1];
        Thread t =
                new Thread(() -> {
                    box[0] = 42; // probe:on-thread
                });
        t.start();
        t.join();
        return box[0];
    }

    /** A class nothing touches before a probe on it. */
    public static final class Lazy {
        private static final int VALUE = compute(); // probe:lazy-clinit

        private Lazy() {}

        private static int compute() {
            return 7;
        }

        public static int value() {
            return VALUE; // probe:lazy-value
        }
    }
}
