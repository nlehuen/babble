package org.babblelang.tests.escape;

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/**
 * Synthetic Java fixtures for {@link AxiomSoundnessTestCase} ({@code BIP032} §5.5 {@code J1}/{@code
 * J2}, §6.3 item 3): open virtual/abstract/interface dispatch, subclass Liskov effect weakening,
 * mutable static fields/caches/ThreadLocals, {@code fresh} vs aliased/cached returns, nullability
 * annotations and branch joins, parameter borrowing vs escaping, exception/{@code Error} paths,
 * generic bridge methods, and call-graph depth/node/SCC truncation boundaries.
 */
public final class AxiomSoundnessFixtures {
    private AxiomSoundnessFixtures() {}

    /** Simple mutable box used as a reference payload in provenance and mutation fixtures. */
    public static final class Payload {
        public int value;
        public @Nullable Object slot;

        public Payload(int value) {
            this.value = value;
        }
    }

    // ---------------------------------------------------------------- 1. Open overrides & Liskov

    public interface OpenHookInterface {
        default int defaultCompute(int x) {
            return x + 1;
        }
    }

    public abstract static class AbstractTemplateBase {
        public int templateRun(int x) {
            return hook(x) + 1;
        }

        public int hook(int x) {
            return x * 2;
        }
    }

    public static class ConcreteOpenParent {
        public int pureInBase(int x) {
            return x + 10;
        }

        public final int finalPureInBase(int x) {
            return x + 10;
        }
    }

    public static final class ImpureOverridingChild extends ConcreteOpenParent {
        public static int sideCounter = 0;

        @Override
        public int pureInBase(int x) {
            sideCounter += 1;
            if (x < 0) {
                throw new IllegalArgumentException("negative");
            }
            return x + sideCounter;
        }
    }

    public static final class ImpureTemplateSub extends AbstractTemplateBase
            implements OpenHookInterface {
        public int hits = 0;

        @Override
        public int hook(int x) {
            hits += 1;
            return x - hits;
        }

        @Override
        public int defaultCompute(int x) {
            hits += 1;
            return x + hits;
        }
    }

    // ---------------------------------------------------------------- 2. Static state, Fresh, Null

    public static final class ProvenanceAndNullFixtures {
        public static int mutableGlobal = 0;
        public static @Nullable Payload lazyCache = null;
        public static @Nullable Object leakedStatic = null;
        private static final Payload SINGLETON = new Payload(7);
        private static final ThreadLocal<Integer> LOCAL_STATE = ThreadLocal.withInitial(() -> 3);

        public static Payload alwaysFresh(int v) {
            return new Payload(v);
        }

        public static Payload freshOrSingleton(boolean flag, int v) {
            return flag ? new Payload(v) : SINGLETON;
        }

        public static Payload freshOrParam(boolean flag, Payload p) {
            return flag ? new Payload(1) : p;
        }

        public static Payload lazyStaticSingleton() {
            if (lazyCache == null) {
                lazyCache = new Payload(99);
            }
            return lazyCache;
        }

        public static int readMutableGlobal(int x) {
            return x + mutableGlobal;
        }

        public static int writeMutableGlobal(int x) {
            mutableGlobal = x;
            return x;
        }

        public static int readThreadLocal(int x) {
            return x + LOCAL_STATE.get();
        }

        public static @Nullable String nonNullOrNull(boolean ok) {
            return ok ? "ok" : null;
        }

        public static String bothBranchesNonNull(boolean flag) {
            return flag ? "left" : new StringBuilder("right").toString();
        }

        public static int readOnlyParam(Payload p) {
            return p.value + 1;
        }

        public static void mutateParamField(Payload p, int next) {
            p.value = next;
        }

        public static void mutateArrayParam(int[] arr) {
            arr[0] = 42;
        }

        public static void escapeParamToStatic(Object o) {
            leakedStatic = o;
        }

        public static int intDivide(int a, int b) {
            return a / b;
        }

        public static int arrayRead(int[] arr, int idx) {
            return arr[idx];
        }

        public static String unsafeCast(Object o) {
            return (String) o;
        }

        public static int catchRuntimeButThrowError(boolean boom) {
            try {
                if (boom) {
                    throw new AssertionError("uncaught error");
                }
                return 1;
            } catch (RuntimeException e) {
                return 0;
            }
        }

        public static int catchAllThrowable(boolean boom) {
            try {
                if (boom) {
                    throw new IllegalStateException("caught");
                }
                return 1;
            } catch (Throwable t) {
                return 0;
            }
        }

        public static synchronized int synchronizedPureBody(int x) {
            return x + 1;
        }
    }

    public static final class ReceiverHolder {
        public int count;
        public @Nullable Object stored;

        public ReceiverHolder(int count) {
            this.count = count;
        }

        public ReceiverHolder freshOrThis(boolean fresh) {
            return fresh ? new ReceiverHolder(count) : this;
        }

        public void storeIntoField(Object o) {
            this.stored = o;
        }

        public int pureRead() {
            return count;
        }
    }

    // ---------------------------------------------------------------- 3. Generic bridge & JSpecify

    public interface GenericProducer<T> {
        T produce(T seed);
    }

    public static final class StringProducerBridge implements GenericProducer<String> {
        @Override
        public String produce(String seed) {
            return seed + "!";
        }
    }

    @NullMarked
    public static final class NullMarkedSample {
        public String echo(String required, @Nullable String optional) {
            return optional == null ? required : required + optional;
        }

        public @Nullable String maybeFind(boolean hit, @NonNull String value) {
            return hit ? value : null;
        }
    }

    // ---------------------------------------------------------------- 4. Budget truncation limits

    /**
     * Call chain of depth 16 ({@code > MAX_CALL_DEPTH = 12}) whose leaf mutates static state and
     * throws, plus mutual-recursion SCCs and a wide fan-out exceeding {@code MAX_CALL_GRAPH_NODES =
     * 64}.
     */
    public static final class TruncationLimits {
        public static int leafSideEffect = 0;

        public static int deep0(int x) {
            return deep1(x);
        }

        public static int deep1(int x) {
            return deep2(x);
        }

        public static int deep2(int x) {
            return deep3(x);
        }

        public static int deep3(int x) {
            return deep4(x);
        }

        public static int deep4(int x) {
            return deep5(x);
        }

        public static int deep5(int x) {
            return deep6(x);
        }

        public static int deep6(int x) {
            return deep7(x);
        }

        public static int deep7(int x) {
            return deep8(x);
        }

        public static int deep8(int x) {
            return deep9(x);
        }

        public static int deep9(int x) {
            return deep10(x);
        }

        public static int deep10(int x) {
            return deep11(x);
        }

        public static int deep11(int x) {
            return deep12(x);
        }

        public static int deep12(int x) {
            return deep13(x);
        }

        public static int deep13(int x) {
            return deep14(x);
        }

        public static int deep14(int x) {
            return deep15(x);
        }

        public static int deep15(int x) {
            leafSideEffect += 1;
            if (x == 0) {
                throw new IllegalStateException("deep leaf boom");
            }
            return x + leafSideEffect;
        }

        public static int mutualPureA(int n) {
            return n <= 0 ? 0 : mutualPureB(n - 1) + 1;
        }

        public static int mutualPureB(int n) {
            return n <= 0 ? 1 : mutualPureA(n - 1) + 1;
        }

        public static int mutualImpureA(int n) {
            return n <= 0 ? 0 : mutualImpureB(n - 1);
        }

        public static int mutualImpureB(int n) {
            leafSideEffect += 1;
            return mutualImpureA(n - 1);
        }

        public static int wideFanOutRoot(int x) {
            int s = 0;
            s +=
                    w00(x) + w01(x) + w02(x) + w03(x) + w04(x) + w05(x) + w06(x) + w07(x) + w08(x)
                            + w09(x);
            s +=
                    w10(x) + w11(x) + w12(x) + w13(x) + w14(x) + w15(x) + w16(x) + w17(x) + w18(x)
                            + w19(x);
            s +=
                    w20(x) + w21(x) + w22(x) + w23(x) + w24(x) + w25(x) + w26(x) + w27(x) + w28(x)
                            + w29(x);
            s +=
                    w30(x) + w31(x) + w32(x) + w33(x) + w34(x) + w35(x) + w36(x) + w37(x) + w38(x)
                            + w39(x);
            s +=
                    w40(x) + w41(x) + w42(x) + w43(x) + w44(x) + w45(x) + w46(x) + w47(x) + w48(x)
                            + w49(x);
            s +=
                    w50(x) + w51(x) + w52(x) + w53(x) + w54(x) + w55(x) + w56(x) + w57(x) + w58(x)
                            + w59(x);
            s +=
                    w60(x) + w61(x) + w62(x) + w63(x) + w64(x) + w65(x) + w66(x) + w67(x) + w68(x)
                            + w69(x);
            return s;
        }

        public static int w00(int x) {
            return x + 0;
        }

        public static int w01(int x) {
            return x + 1;
        }

        public static int w02(int x) {
            return x + 2;
        }

        public static int w03(int x) {
            return x + 3;
        }

        public static int w04(int x) {
            return x + 4;
        }

        public static int w05(int x) {
            return x + 5;
        }

        public static int w06(int x) {
            return x + 6;
        }

        public static int w07(int x) {
            return x + 7;
        }

        public static int w08(int x) {
            return x + 8;
        }

        public static int w09(int x) {
            return x + 9;
        }

        public static int w10(int x) {
            return x + 10;
        }

        public static int w11(int x) {
            return x + 11;
        }

        public static int w12(int x) {
            return x + 12;
        }

        public static int w13(int x) {
            return x + 13;
        }

        public static int w14(int x) {
            return x + 14;
        }

        public static int w15(int x) {
            return x + 15;
        }

        public static int w16(int x) {
            return x + 16;
        }

        public static int w17(int x) {
            return x + 17;
        }

        public static int w18(int x) {
            return x + 18;
        }

        public static int w19(int x) {
            return x + 19;
        }

        public static int w20(int x) {
            return x + 20;
        }

        public static int w21(int x) {
            return x + 21;
        }

        public static int w22(int x) {
            return x + 22;
        }

        public static int w23(int x) {
            return x + 23;
        }

        public static int w24(int x) {
            return x + 24;
        }

        public static int w25(int x) {
            return x + 25;
        }

        public static int w26(int x) {
            return x + 26;
        }

        public static int w27(int x) {
            return x + 27;
        }

        public static int w28(int x) {
            return x + 28;
        }

        public static int w29(int x) {
            return x + 29;
        }

        public static int w30(int x) {
            return x + 30;
        }

        public static int w31(int x) {
            return x + 31;
        }

        public static int w32(int x) {
            return x + 32;
        }

        public static int w33(int x) {
            return x + 33;
        }

        public static int w34(int x) {
            return x + 34;
        }

        public static int w35(int x) {
            return x + 35;
        }

        public static int w36(int x) {
            return x + 36;
        }

        public static int w37(int x) {
            return x + 37;
        }

        public static int w38(int x) {
            return x + 38;
        }

        public static int w39(int x) {
            return x + 39;
        }

        public static int w40(int x) {
            return x + 40;
        }

        public static int w41(int x) {
            return x + 41;
        }

        public static int w42(int x) {
            return x + 42;
        }

        public static int w43(int x) {
            return x + 43;
        }

        public static int w44(int x) {
            return x + 44;
        }

        public static int w45(int x) {
            return x + 45;
        }

        public static int w46(int x) {
            return x + 46;
        }

        public static int w47(int x) {
            return x + 47;
        }

        public static int w48(int x) {
            return x + 48;
        }

        public static int w49(int x) {
            return x + 49;
        }

        public static int w50(int x) {
            return x + 50;
        }

        public static int w51(int x) {
            return x + 51;
        }

        public static int w52(int x) {
            return x + 52;
        }

        public static int w53(int x) {
            return x + 53;
        }

        public static int w54(int x) {
            return x + 54;
        }

        public static int w55(int x) {
            return x + 55;
        }

        public static int w56(int x) {
            return x + 56;
        }

        public static int w57(int x) {
            return x + 57;
        }

        public static int w58(int x) {
            return x + 58;
        }

        public static int w59(int x) {
            return x + 59;
        }

        public static int w60(int x) {
            return x + 60;
        }

        public static int w61(int x) {
            return x + 61;
        }

        public static int w62(int x) {
            return x + 62;
        }

        public static int w63(int x) {
            return x + 63;
        }

        public static int w64(int x) {
            return x + 64;
        }

        public static int w65(int x) {
            return x + 65;
        }

        public static int w66(int x) {
            return x + 66;
        }

        public static int w67(int x) {
            return x + 67;
        }

        public static int w68(int x) {
            leafSideEffect += 1;
            return x + leafSideEffect;
        }

        public static int w69(int x) {
            return x + 69;
        }
    }
}
