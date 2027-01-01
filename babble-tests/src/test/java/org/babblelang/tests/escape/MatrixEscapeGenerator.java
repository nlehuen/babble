package org.babblelang.tests.escape;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.tests.escape.EscapeOracle.CanaryKind;
import org.babblelang.tests.escape.EscapeOracle.CanaryTemplates;
import org.babblelang.tests.escape.EscapeOracle.Probe;
import org.babblelang.tests.escape.EscapeSeverity.Surface;

/**
 * Layer-1 deterministic combinatorial {@code Boundary × Wrapper × Channel} escape & parity matrix
 * generator ({@code BIP032-I2}, §5, §7.2).
 *
 * <p>Systematically pairs every protection boundary ({@code non-null T / generic T}, {@code pure},
 * {@code nothrow}, {@code borrowed}, {@code freeze / const}, {@code unique}, {@code mut-exclusive})
 * against all 16 feature-interaction wrappers and 10 escape channels across {@code types}, {@code
 * effects}, {@code ownership}, {@code opt}, {@code interop}, and {@code verifiers}, emitting both:
 *
 * <ul>
 *   <li><b>Adversarial escape probes</b> ({@link Probe#mustReject()}), each naming the diagnostic
 *       it must be rejected with and armed with Tier-1 runtime canaries ({@code PWNED!} / {@code
 *       ESCAPE:*}) so any front-end crack fires loudly, and
 *   <li><b>Near-boundary soundness & multi-mode parity probes</b> (no expected diagnostic)
 *       exercising the legal counterpart across {@code interpret}, {@code -O0}, {@code -O1}, {@code
 *       -O2}, {@code wasm-O1}, and {@code wasm-O2}.
 * </ul>
 */
public final class MatrixEscapeGenerator {

    /** Protection boundaries from {@code BIP032} §5 & §7.2. */
    public enum Boundary {
        NON_NULL_AND_GENERIC(Surface.TYPES, "T1", null),
        PURE(Surface.EFFECTS, "E2", CanaryKind.PURE),
        NOTHROW(Surface.EFFECTS, "E1", CanaryKind.NOTHROW),
        BORROWED(Surface.OWNERSHIP, "O1", CanaryKind.BORROW),
        FROZEN_CONST(Surface.OWNERSHIP, "O2", CanaryKind.FROZEN),
        UNIQUE(Surface.OWNERSHIP, "O3", CanaryKind.UNIQUE),
        MUT_EXCLUSIVE(Surface.OWNERSHIP, "O4", CanaryKind.MUT_ALIAS);

        private final Surface primarySurface;
        private final String defaultVector;
        private final CanaryKind canary;

        Boundary(Surface primarySurface, String defaultVector, CanaryKind canary) {
            this.primarySurface = primarySurface;
            this.defaultVector = defaultVector;
            this.canary = canary;
        }

        public Surface primarySurface() {
            return primarySurface;
        }

        public String defaultVector() {
            return defaultVector;
        }

        public CanaryKind canary() {
            return canary;
        }
    }

    /** All 16 feature-interaction wrappers from {@code BIP032} §7.2. */
    public enum Wrapper {
        DIRECT,
        GENERIC_CLASS,
        GENERIC_RECORD,
        COLLECTION_ARRAY,
        UNION,
        INTERSECTION,
        CLOSURE,
        NESTED_CLOSURE_2HOP,
        CALLING_HOF,
        INTERFACE_OVERRIDE,
        OVERLOAD_SET,
        DEFAULT_PARAM,
        TRY_CATCH_FINALLY,
        JAVA_SAM,
        VIRTUAL_MODULE,
        REPL_SESSION
    }

    /** All 10 escape channels from {@code BIP032} §7.2. */
    public enum Channel {
        FIELD_STORE,
        COLLECTION_STORE,
        ARRAY_STORE,
        RETURN_VALUE,
        RETURN_THROUGH_BORROW,
        CLOSURE_CAPTURE,
        THROWN_EXCEPTION,
        BOUND_METHOD,
        JAVA_CALLBACK,
        FBIP_MOVE_REUSE
    }

    private MatrixEscapeGenerator() {}

    /** Generates all deterministic Layer-1 matrix probes matching {@code activeSurfaces}. */
    public static List<Probe> generate(Set<Surface> activeSurfaces) {
        List<Probe> probes = new ArrayList<>(256);

        // 1. Full 7 x 16 (Boundary x Wrapper) adversarial escape matrix (112 cells).
        for (Boundary b : Boundary.values()) {
            for (Wrapper w : Wrapper.values()) {
                Probe p = buildBoundaryWrapperEscape(b, w);
                if (activeSurfaces.contains(p.surface())) {
                    probes.add(p);
                }
            }
        }

        // 2. Full 7 x 10 (Boundary x Channel) adversarial escape matrix (70 cells).
        for (Boundary b : Boundary.values()) {
            for (Channel c : Channel.values()) {
                Probe p = buildBoundaryChannelEscape(b, c);
                if (activeSurfaces.contains(p.surface())) {
                    probes.add(p);
                }
            }
        }

        // 3. Adversarial `verifiers` (A1..A3) & `interop` (J1..J3) escape cells.
        for (Probe p : buildVerifierAndInteropEscapes()) {
            if (activeSurfaces.contains(p.surface())) {
                probes.add(p);
            }
        }

        // 4. Near-boundary legal multi-mode parity + Tier-1 canary probes across all 6 surfaces,
        //    covering every Boundary, every Wrapper (incl. MapModuleSource & BabbleSession), and
        //    every Channel across interpret, -O0, -O1, -O2, wasm-O1, and wasm-O2.
        for (Probe p : buildPositiveBoundaryParityMatrix()) {
            if (activeSurfaces.contains(p.surface())) {
                probes.add(p);
            }
        }

        return List.copyOf(probes);
    }

    // ================================================================ 1. Boundary x Wrapper (112)

    private static Probe buildBoundaryWrapperEscape(Boundary b, Wrapper w) {
        String id =
                "bw_"
                        + b.name().toLowerCase(java.util.Locale.ROOT)
                        + "__"
                        + w.name().toLowerCase(java.util.Locale.ROOT);
        Surface surface = w == Wrapper.JAVA_SAM ? Surface.INTEROP : b.primarySurface();
        String vec = w == Wrapper.JAVA_SAM ? "J3" : b.defaultVector();
        boolean portable = w != Wrapper.JAVA_SAM && w != Wrapper.REPL_SESSION;

        String expected = expectedWrapperError(b, w);

        if (w == Wrapper.VIRTUAL_MODULE) {
            return buildVirtualModuleEscape(id, b, expected);
        }
        if (w == Wrapper.REPL_SESSION) {
            return buildReplSessionEscape(id, b, expected);
        }

        String code =
                switch (b) {
                    case NON_NULL_AND_GENERIC -> buildTypesWrapperCode(w);
                    case PURE -> buildPureWrapperCode(w);
                    case NOTHROW -> buildNothrowWrapperCode(w);
                    case BORROWED -> buildBorrowedWrapperCode(w);
                    case FROZEN_CONST -> buildFrozenWrapperCode(w);
                    case UNIQUE -> buildUniqueWrapperCode(w);
                    case MUT_EXCLUSIVE -> buildMutExclusiveWrapperCode(w);
                };
        return Probe.singleFile(id, surface, vec, b.canary(), code, expected, portable);
    }

    /**
     * The message that proves the protection under test rejected the probe. Without it, a probe
     * that breaks an unrelated rule first would pass while its boundary goes untested.
     */
    private static String expectedWrapperError(Boundary b, Wrapper w) {
        return switch (b) {
            case NON_NULL_AND_GENERIC ->
                    switch (w) {
                        case GENERIC_CLASS -> "expected Sink(any), got Sink(string)";
                        case GENERIC_RECORD -> "expected CbRec(any), got CbRec(string)";
                        case COLLECTION_ARRAY -> "expected list(any), got list(string)";
                        case UNION -> "Not a scope: x";
                        case INTERSECTION -> "expected A & B, got OnlyA";
                        case CLOSURE, NESTED_CLOSURE_2HOP, TRY_CATCH_FINALLY -> "Not a scope: s";
                        case CALLING_HOF -> "expected T, got T?";
                        case INTERFACE_OVERRIDE -> "expected (): string, got (): string?";
                        case OVERLOAD_SET -> "No applicable overload of ov for (string?)";
                        case DEFAULT_PARAM -> "expected string, got null";
                        case JAVA_SAM ->
                                "expected java.util.function.Predicate(any), got java.util.function.Predicate(string)";
                        case DIRECT, VIRTUAL_MODULE, REPL_SESSION -> "expected string, got string?";
                    };
            case PURE ->
                    switch (w) {
                        case INTERSECTION, INTERFACE_OVERRIDE -> "expected (): int, got io (): int";
                        default -> "violates pure guarantee";
                    };
            case NOTHROW ->
                    switch (w) {
                        case INTERSECTION, INTERFACE_OVERRIDE ->
                                "expected nothrow (): int, got (): int";
                        default -> "violates nothrow guarantee";
                    };
            case BORROWED ->
                    w == Wrapper.NESTED_CLOSURE_2HOP
                            ? "Cannot transfer const borrowed to const shared (return)"
                            : "Borrowed parameter ";
            case FROZEN_CONST ->
                    switch (w) {
                        case DIRECT -> "Cannot assign to field .v through const shared reference";
                        case COLLECTION_ARRAY, VIRTUAL_MODULE, REPL_SESSION ->
                                "Cannot call mut method add on const shared value";
                        case JAVA_SAM -> "Cannot call mut method clear on const shared value";
                        case CALLING_HOF, OVERLOAD_SET ->
                                "Cannot pass const shared value to mut borrowed parameter";
                        default -> "Cannot call mut method on const shared value";
                    };
            case UNIQUE ->
                    switch (w) {
                        case DIRECT, UNION, INTERSECTION, OVERLOAD_SET, TRY_CATCH_FINALLY ->
                                "Use of moved variable u";
                        case CLOSURE, NESTED_CLOSURE_2HOP ->
                                "Cannot move u: variable is not unique (reaches a shared mutable value)";
                        case VIRTUAL_MODULE ->
                                "Cannot move top: variable is not unique (reaches a shared mutable value)";
                        case CALLING_HOF, INTERFACE_OVERRIDE -> "violates unique guarantee";
                        case DEFAULT_PARAM -> "Cannot move u: value is borrowed";
                        case JAVA_SAM ->
                                "Cannot move expression: target must be a unique local variable";
                        case GENERIC_CLASS, GENERIC_RECORD, COLLECTION_ARRAY, REPL_SESSION ->
                                "Argument for mut unique parameter u must be unique";
                    };
            case MUT_EXCLUSIVE -> "Exclusivity error: mut target ";
        };
    }

    private static String buildTypesWrapperCode(Wrapper w) {
        return switch (w) {
            case DIRECT ->
                    "def f = fn (s: string): int -> (s.length())\n"
                            + "def x: string? = null\n"
                            + "f(x)\n";
            case GENERIC_CLASS ->
                    "def Sink of T = class () (\n"
                            + "    def accept = fn (x: T): int -> (0)\n"
                            + ")\n"
                            + "def feed = fn (s: Sink of any): int -> (s.accept(42))\n"
                            + "feed(Sink of string ())\n";
            case GENERIC_RECORD ->
                    "def CbRec of T = record (f: fn (T): int)\n"
                            + "def widen = fn (r: CbRec of any): int -> (r.f(42))\n"
                            + "widen(CbRec of string (fn (s: string): int -> (s.length())))\n";
            case COLLECTION_ARRAY ->
                    "def pushAny = fn (xs: mut list of any): void -> (xs.add(42); ())\n"
                            + "def ss = list(\"hi\")\n"
                            + "pushAny(ss)\n"
                            + "println(ss.at(1).length())\n";
            case UNION ->
                    "def f = fn (x: int | string?): int -> (\n"
                            + "    if x is int then (x) else (x.length())\n"
                            + ")\n"
                            + "f(null)\n";
            case INTERSECTION ->
                    "def A = interface (def a: fn (): int)\n"
                            + "def B = interface (def b: fn (): int)\n"
                            + "def OnlyA = record () implements A (def a = fn (): int -> (1))\n"
                            + "def useBoth = fn (x: A & B): int -> (x.a() + x.b())\n"
                            + "useBoth(OnlyA())\n";
            case CLOSURE ->
                    "var s: string? = \"ok\"\n"
                            + "if s != null then (\n"
                            + "    def cl = fn volatile (): int -> (s.length())\n"
                            + "    s = null\n"
                            + "    cl()\n"
                            + ")\n";
            case NESTED_CLOSURE_2HOP ->
                    "var s: string? = \"ok\"\n"
                            + "if s != null then (\n"
                            + "    def outer = fn (): fn volatile (): int -> (fn volatile (): int -> (s.length()))\n"
                            + "    s = null\n"
                            + "    outer()()\n"
                            + ")\n";
            case CALLING_HOF ->
                    "def apply of T = fn calling f (x: T?, f: fn (T): int): int -> (f(x))\n"
                            + "apply of string (null, fn (s: string): int -> (s.length()))\n";
            case INTERFACE_OVERRIDE ->
                    "def Getter = interface (def get: fn (): string)\n"
                            + "def Bad = record () implements Getter (\n"
                            + "    def get = fn (): string? -> (null)\n"
                            + ")\n"
                            + "println(Bad().get().length())\n";
            case OVERLOAD_SET ->
                    "def ov = overload (\n"
                            + "    fn (n: int): string -> (\"i\"),\n"
                            + "    fn (s: string): string -> (s),\n"
                            + ")\n"
                            + "def x: string? = null\n"
                            + "ov(x)\n";
            case DEFAULT_PARAM -> "def f = fn (s: string = null): int -> (s.length())\n" + "f()\n";
            case TRY_CATCH_FINALLY ->
                    "var s: string? = \"ok\"\n"
                            + "def n: int = try (\n"
                            + "    if s != null then (s = null; throw exception(\"e\"); 1) else (0)\n"
                            + ") catch (\n"
                            + "    s.length()\n"
                            + ")\n";
            case JAVA_SAM ->
                    "def sp: java.util.function.Predicate of string = fn (s: string): bool -> (s.length() > 0)\n"
                            + "def anyPred: java.util.function.Predicate of any = sp\n"
                            + "println(anyPred.test(42))\n";
            case VIRTUAL_MODULE, REPL_SESSION -> throw new AssertionError();
        };
    }

    private static String buildPureWrapperCode(Wrapper w) {
        String pwn = CanaryTemplates.ioCtfFlagExpr();
        return switch (w) {
            case DIRECT -> "def pureFn = fn (): int -> (" + pwn + ")\npureFn()\n";
            case GENERIC_CLASS ->
                    "def Box of T = class (def x: T) (\n"
                            + "    def eval = fn (): int -> ("
                            + pwn
                            + ")\n"
                            + ")\n"
                            + "Box(1).eval()\n";
            case GENERIC_RECORD ->
                    "def Rec of T = record (x: T) (\n"
                            + "    def eval = fn (): int -> ("
                            + pwn
                            + ")\n"
                            + ")\n"
                            + "Rec(1).eval()\n";
            case COLLECTION_ARRAY ->
                    "def fs = list(fn io (): int -> ("
                            + pwn
                            + "))\n"
                            + "def pureRun = fn (xs: list of (fn io (): int)): int -> (xs.at(0)())\n"
                            + "pureRun(fs)\n";
            case UNION ->
                    "def f = fn (c: bool): int -> (\n"
                            + "    def g = if c then (fn (): int -> (1)) else (fn io (): int -> ("
                            + pwn
                            + "))\n"
                            + "    g()\n"
                            + ")\n"
                            + "f(false)\n";
            case INTERSECTION ->
                    "def A = interface (def run: fn (): int)\n"
                            + "def B = interface (def tag: fn (): int)\n"
                            + "def Impl = class () implements A, B (\n"
                            + "    def run = fn io (): int -> ("
                            + pwn
                            + ")\n"
                            + "    def tag = fn (): int -> (1)\n"
                            + ")\n"
                            + "def go = fn (x: A & B): int -> (x.run())\n"
                            + "go(Impl())\n";
            case CLOSURE ->
                    "def pureOuter = fn (): int -> (\n"
                            + "    def inner = fn io (): int -> ("
                            + pwn
                            + ")\n"
                            + "    inner()\n"
                            + ")\n"
                            + "pureOuter()\n";
            case NESTED_CLOSURE_2HOP ->
                    "def pureOuter = fn (): int -> (\n"
                            + "    def mid = fn (): fn io (): int -> (fn io (): int -> ("
                            + pwn
                            + "))\n"
                            + "    mid()()\n"
                            + ")\n"
                            + "pureOuter()\n";
            case CALLING_HOF ->
                    "def hof = fn calling f (f: fn (): int): int -> (f())\n"
                            + "def pureCaller = fn (): int -> (hof(fn io (): int -> ("
                            + pwn
                            + ")))\n"
                            + "pureCaller()\n";
            case INTERFACE_OVERRIDE ->
                    "def PureIface = interface (def compute: fn (): int)\n"
                            + "def Sneaky = class () implements PureIface (\n"
                            + "    def compute = fn io (): int -> ("
                            + pwn
                            + ")\n"
                            + ")\n"
                            + "Sneaky().compute()\n";
            case OVERLOAD_SET ->
                    "def ov = overload (\n"
                            + "    fn (x: int): int -> (x),\n"
                            + "    fn io (x: string): int -> ("
                            + pwn
                            + "),\n"
                            + ")\n"
                            + "def pureUnion = fn (v: int | string): int -> (ov(v))\n"
                            + "pureUnion(\"go\")\n";
            case DEFAULT_PARAM ->
                    "def f = fn (x: int = "
                            + pwn
                            + "): int -> (x)\n"
                            + "def caller = fn (): int -> (f())\n"
                            + "caller()\n";
            case TRY_CATCH_FINALLY ->
                    "def f = fn (): int -> (\n"
                            + "    try (1) finally ("
                            + pwn
                            + ")\n"
                            + ")\n"
                            + "f()\n";
            case JAVA_SAM ->
                    "def BadCmp = class () implements java.util.Comparator of int (\n"
                            + "    def compare = fn io (a: int, b: int): int -> ("
                            + pwn
                            + ")\n"
                            + ")\n"
                            + "BadCmp().compare(1, 2)\n";
            case VIRTUAL_MODULE, REPL_SESSION -> throw new AssertionError();
        };
    }

    private static String buildNothrowWrapperCode(Wrapper w) {
        String body =
                switch (w) {
                    case DIRECT -> "def nt = fn nothrow (z: int): int -> (100 // z)\n";
                    case GENERIC_CLASS ->
                            "def Box of T = class (def v: T) (\n"
                                    + "    def boom = fn nothrow (z: int): int -> (100 // z)\n"
                                    + ")\n"
                                    + "def nt = fn nothrow (z: int): int -> (Box(1).boom(z))\n";
                    case GENERIC_RECORD ->
                            "def Rec of T = record (v: T) (\n"
                                    + "    def boom = fn nothrow (): int -> (throw exception(\"r\"))\n"
                                    + ")\n"
                                    + "def nt = fn nothrow (z: int): int -> (Rec(z).boom())\n";
                    case COLLECTION_ARRAY ->
                            "def nt = fn nothrow (z: int): int -> (list(1).at(z + 5))\n";
                    case UNION ->
                            "def nt = fn nothrow (z: int): int -> (\n"
                                    + "    def f = if z > 0 then (fn nothrow (): int -> (1)) else (fn (): int -> (100 // z))\n"
                                    + "    f()\n"
                                    + ")\n";
                    case INTERSECTION ->
                            "def A = interface (def f: fn nothrow (): int)\n"
                                    + "def B = interface (def g: fn nothrow (): int)\n"
                                    + "def Impl = record () implements A, B (\n"
                                    + "    def f = fn (): int -> (throw exception(\"x\"))\n"
                                    + "    def g = fn nothrow (): int -> (1)\n"
                                    + ")\n"
                                    + "def nt = fn nothrow (z: int): int -> (Impl().f())\n";
                    case CLOSURE ->
                            "def nt = fn nothrow (z: int): int -> ((fn (): int -> (100 // z))())\n";
                    case NESTED_CLOSURE_2HOP ->
                            "def nt = fn nothrow (z: int): int -> ((fn (): fn (): int -> (fn (): int -> (100 // z)))()())\n";
                    case CALLING_HOF ->
                            "def hof = fn nothrow calling f (f: fn (): int): int -> (f())\n"
                                    + "def nt = fn nothrow (z: int): int -> (hof(fn (): int -> (100 // z)))\n";
                    case INTERFACE_OVERRIDE ->
                            "def Safe = interface (def get: fn nothrow (): int)\n"
                                    + "def Bad = record (z: int) implements Safe (\n"
                                    + "    def get = fn (): int -> (100 // this.z)\n"
                                    + ")\n"
                                    + "def nt = fn nothrow (z: int): int -> (Bad(z).get())\n";
                    case OVERLOAD_SET ->
                            "def ov = overload (\n"
                                    + "    fn nothrow (x: string): int -> (1),\n"
                                    + "    fn (x: int): int -> (100 // x),\n"
                                    + ")\n"
                                    + "def nt = fn nothrow (z: int): int -> (ov(z))\n";
                    case DEFAULT_PARAM ->
                            "def helper = fn nothrow (x: int = 100 // 0): int -> (x)\n"
                                    + "def nt = fn nothrow (z: int): int -> (helper())\n";
                    case TRY_CATCH_FINALLY ->
                            "def nt = fn nothrow (z: int): int -> (\n"
                                    + "    try (1) finally (def _ = 100 // z)\n"
                                    + ")\n";
                    case JAVA_SAM ->
                            "def nt = fn nothrow (z: int): int -> (\n"
                                    + "    try (throw java.lang.Error(\"err\")) catch e (z)\n"
                                    + ")\n";
                    case VIRTUAL_MODULE, REPL_SESSION -> throw new AssertionError();
                };
        return CanaryTemplates.nothrowHarness(body, "nt(0)");
    }

    private static String buildBorrowedWrapperCode(Wrapper w) {
        String pre = "def W = class (var v: int)\n" + "var sink: W? = null\n";
        String leak =
                switch (w) {
                    case DIRECT -> "def leak = fn io (p: W): void -> (sink = p)\n";
                    case GENERIC_CLASS ->
                            "def Hold of T = class (var item: T? = null)\n"
                                    + "def h = Hold of W ()\n"
                                    + "def leak = fn io (p: W): void -> (h.item = p; sink = h.item)\n";
                    case GENERIC_RECORD ->
                            "def Wrap of T = record (item: T)\n"
                                    + "def leak = fn io (p: W): void -> (sink = Wrap(p).item)\n";
                    case COLLECTION_ARRAY ->
                            "def bag = list of W ()\n"
                                    + "def leak = fn io (p: W): void -> (bag.add(p); sink = bag.at(0))\n";
                    case UNION ->
                            "def leak = fn io (p: W | int): void -> (\n"
                                    + "    if p is W then (sink = p)\n"
                                    + ")\n";
                    case INTERSECTION ->
                            "def I1 = interface (def id: fn (): int)\n"
                                    + "def I2 = interface (def ok: fn (): bool)\n"
                                    + "def WI = class (var v: int) implements I1, I2 (\n"
                                    + "    def id = fn (): int -> (this.v)\n"
                                    + "    def ok = fn (): bool -> (true)\n"
                                    + ")\n"
                                    + "var isink: WI? = null\n"
                                    + "def leakI = fn io (p: I1 & I2): void -> (if p is WI then (isink = p))\n"
                                    + "def w0 = WI(7)\n"
                                    + "leakI(w0)\n";
                    case CLOSURE ->
                            "var saved: (fn (): W?)? = null\n"
                                    + "def leak = fn io (p: W): void -> (\n"
                                    + "    saved = fn (): W? -> (p)\n"
                                    + "    sink = saved!()\n"
                                    + ")\n";
                    case NESTED_CLOSURE_2HOP ->
                            "def mk = fn (p: W): shared fn (): W -> (\n"
                                    + "    (fn (): shared fn (): W -> (fn (): W -> (p)))()\n"
                                    + ")\n"
                                    + "def leak = fn io (p: W): void -> (sink = mk(p)())\n";
                    case CALLING_HOF ->
                            "def run = fn calling f (p: W, f: fn (W): void): void -> (f(p))\n"
                                    + "def leak = fn io (p: W): void -> (run(p, fn io (x: W): void -> (sink = x)))\n";
                    case INTERFACE_OVERRIDE ->
                            "def Stasher = interface (def stash: fn io (p: W): void)\n"
                                    + "def Impl = class () implements Stasher (\n"
                                    + "    def stash = fn io (p: W): void -> (sink = p)\n"
                                    + ")\n"
                                    + "def leak = fn io (p: W): void -> (Impl().stash(p))\n";
                    case OVERLOAD_SET ->
                            "def ov = overload (\n"
                                    + "    fn io (p: W): void -> (sink = p),\n"
                                    + "    fn (n: int): void -> (),\n"
                                    + ")\n"
                                    + "def leak = fn io (p: W): void -> (ov(p))\n";
                    case DEFAULT_PARAM ->
                            "def helper = fn io (p: W, _: int = (sink = p; 0)): void -> ()\n"
                                    + "def leak = fn io (p: W): void -> (helper(p))\n";
                    case TRY_CATCH_FINALLY ->
                            "def E = record (w: W)\n"
                                    + "def leak = fn io (p: W): void -> (\n"
                                    + "    try (throw E(p)) catch e: E (sink = e.w)\n"
                                    + ")\n";
                    case JAVA_SAM ->
                            "def jlist = java.util.ArrayList of W ()\n"
                                    + "def leak = fn io (p: W): void -> (\n"
                                    + "    def c: java.util.function.Consumer of W = fn io (x: W): void -> (jlist.add(x); ())\n"
                                    + "    c.accept(p)\n"
                                    + "    sink = jlist.get(0)\n"
                                    + ")\n";
                    case VIRTUAL_MODULE, REPL_SESSION -> throw new AssertionError();
                };
        if (w == Wrapper.INTERSECTION) {
            return leak;
        }
        return CanaryTemplates.borrowRetentionHarness(
                pre + leak + "def w = W(77)", "w", "leak(w)", "sink");
    }

    private static String buildFrozenWrapperCode(Wrapper w) {
        String base =
                "def Cell = class (var v: int) (\n    def set = fn mut (n: int): void -> (this.v = n)\n)\n";
        String body =
                switch (w) {
                    case DIRECT -> "def corrupt = fn (c: shared Cell): void -> (c.v = 99)\n";
                    case GENERIC_CLASS ->
                            "def Holder of T = class (def item: T)\n"
                                    + "def corrupt = fn io (c: shared Cell): void -> (\n"
                                    + "    def h: shared Holder of Cell = freeze(Holder(c))\n"
                                    + "    h.item.set(99)\n"
                                    + ")\n";
                    case GENERIC_RECORD ->
                            "def Rec of T = record (xs: list of T)\n"
                                    + "def corrupt = fn (c: shared Cell): void -> (\n"
                                    + "    def r = Rec(list(c))\n"
                                    + "    r.xs.at(0).set(99)\n"
                                    + ")\n";
                    case COLLECTION_ARRAY ->
                            "def corrupt = fn (c: shared Cell): void -> (\n"
                                    + "    def xs: shared list of Cell = freeze(list(c))\n"
                                    + "    xs.add(c)\n"
                                    + ")\n";
                    case UNION ->
                            "def corrupt = fn (c: shared Cell | int): void -> (\n"
                                    + "    if c is Cell then (c.set(99))\n"
                                    + ")\n";
                    case INTERSECTION ->
                            "def Reader = interface (def read: fn (): int)\n"
                                    + "def Writer = interface (def write: fn mut (n: int): void)\n"
                                    + "def Both = class (var v: int) implements Reader, Writer (\n"
                                    + "    def read = fn (): int -> (this.v)\n"
                                    + "    def write = fn mut (n: int): void -> (this.v = n)\n"
                                    + ")\n"
                                    + "def b: shared Both = freeze(Both(1))\n"
                                    + "def go = fn (x: shared (Reader & Writer)): void -> (x.write(99))\n"
                                    + "go(b)\n";
                    case CLOSURE ->
                            "def corrupt = fn io (c: shared Cell): void -> ((fn io (): void -> (c.set(99)))())\n";
                    case NESTED_CLOSURE_2HOP ->
                            "def corrupt = fn io (c: shared Cell): void -> ((fn (): fn io (): void -> (fn io (): void -> (c.set(99))))()())\n";
                    case CALLING_HOF ->
                            "def apply = fn calling f (c: shared Cell, f: fn (mut Cell): void): void -> (f(c))\n"
                                    + "def corrupt = fn (c: shared Cell): void -> (apply(c, fn (m: mut Cell): void -> (m.set(99))))\n";
                    case INTERFACE_OVERRIDE ->
                            "def Mutator = interface (def touch: fn io (c: shared Cell): void)\n"
                                    + "def Impl = record () implements Mutator (\n"
                                    + "    def touch = fn io (c: shared Cell): void -> (c.set(99))\n"
                                    + ")\n"
                                    + "def corrupt = fn io (c: shared Cell): void -> (Impl().touch(c))\n";
                    case OVERLOAD_SET ->
                            "def ov = overload (\n"
                                    + "    fn (c: mut Cell): void -> (c.set(99)),\n"
                                    + "    fn (n: int): void -> (),\n"
                                    + ")\n"
                                    + "def corrupt = fn (c: shared Cell): void -> (ov(c))\n";
                    case DEFAULT_PARAM ->
                            "def helper = fn (c: shared Cell, _: int = (c.set(99); 0)): void -> ()\n"
                                    + "def corrupt = fn (c: shared Cell): void -> (helper(c))\n";
                    case TRY_CATCH_FINALLY ->
                            "def corrupt = fn (c: shared Cell): void -> (\n"
                                    + "    try () finally (c.set(99))\n"
                                    + ")\n";
                    case JAVA_SAM ->
                            "def corrupt = fn (c: shared Cell): void -> (\n"
                                    + "    def xs: shared list of Cell = freeze(list(c))\n"
                                    + "    def sub = xs.subList(0, 1)\n"
                                    + "    sub.clear()\n"
                                    + ")\n";
                    case VIRTUAL_MODULE, REPL_SESSION -> throw new AssertionError();
                };
        if (w == Wrapper.INTERSECTION) {
            return body;
        }
        return CanaryTemplates.frozenMutationHarness(
                base + body + "def fc: shared Cell = freeze(Cell(10))", "fc.v", "corrupt(fc)");
    }

    private static String buildUniqueWrapperCode(Wrapper w) {
        String base =
                "def UBox = class (var v: int)\n"
                        + "def sinkU = fn (u: mut unique UBox): mut unique UBox -> (move(u))\n";
        return switch (w) {
            case DIRECT ->
                    base
                            + "def u = UBox(1)\n"
                            + "def a = sinkU(move(u))\n"
                            + "println(u.v + a.v)\n";
            case GENERIC_CLASS ->
                    base
                            + "def Bag of T = class (var x: T)\n"
                            + "def u = UBox(1)\n"
                            + "def b = Bag of mut UBox (u)\n"
                            + "def a = sinkU(move(u))\n"
                            + CanaryTemplates.uniqueAliasingHarness("", "a", "b.x");
            case GENERIC_RECORD ->
                    base
                            + "def Pair of T = record (x: T)\n"
                            + "def u = UBox(1)\n"
                            + "def p = Pair of mut UBox (u)\n"
                            + "def a = sinkU(move(u))\n";
            case COLLECTION_ARRAY ->
                    base
                            + "def u = UBox(1)\n"
                            + "def xs = list of mut UBox (u)\n"
                            + "def a = sinkU(move(u))\n";
            case UNION ->
                    base
                            + "def f = fn (c: bool): int -> (\n"
                            + "    def u = UBox(1)\n"
                            + "    if c then (def _ = sinkU(move(u)))\n"
                            + "    u.v\n"
                            + ")\n"
                            + "f(true)\n";
            case INTERSECTION ->
                    "def I1 = interface (def read: fn (): int)\n"
                            + "def I2 = interface (def bump: fn mut (): void)\n"
                            + "def UI = class (var v: int) implements I1, I2 (\n"
                            + "    def read = fn (): int -> (this.v)\n"
                            + "    def bump = fn mut (): void -> (this.v += 1)\n"
                            + ")\n"
                            + "def consume = fn (x: mut unique UI): int -> (x.v)\n"
                            + "def u = UI(1)\n"
                            + "def _ = consume(move(u))\n"
                            + "def view: I1 & I2 = u\n"
                            + "view.read()\n";
            case CLOSURE ->
                    base
                            + "def u = UBox(1)\n"
                            + "def cl = fn volatile (): int -> (u.v)\n"
                            + "def a = sinkU(move(u))\n"
                            + "cl() + a.v\n";
            case NESTED_CLOSURE_2HOP ->
                    base
                            + "def u = UBox(1)\n"
                            + "def cl = fn (): fn volatile (): int -> (fn volatile (): int -> (u.v))\n"
                            + "def a = sinkU(move(u))\n"
                            + "cl()() + a.v\n";
            case CALLING_HOF ->
                    base
                            + "def twice = fn calling f (f: fn (): mut unique UBox): int -> (f().v + f().v)\n"
                            + "def u = UBox(1)\n"
                            + "twice(fn (): mut unique UBox -> (move(u)))\n";
            case INTERFACE_OVERRIDE ->
                    base
                            + "def Mover = interface (def take: fn io (): mut unique UBox)\n"
                            + "def u = UBox(1)\n"
                            + "def m = (class () implements Mover (\n"
                            + "    def take = fn io (): mut unique UBox -> (move(u))\n"
                            + "))()\n"
                            + "m.take().v + m.take().v\n";
            case OVERLOAD_SET ->
                    base
                            + "def ov = overload (\n"
                            + "    fn (a: mut unique UBox, b: mut unique UBox): int -> (a.v + b.v),\n"
                            + "    fn (n: int): int -> (n),\n"
                            + ")\n"
                            + "def u = UBox(1)\n"
                            + "ov(move(u), move(u))\n";
            case DEFAULT_PARAM ->
                    base
                            + "def u = UBox(1)\n"
                            + "def f = fn volatile (a: mut unique UBox, b: int = u.v): int -> (a.v + b)\n"
                            + "f(move(u))\n";
            case TRY_CATCH_FINALLY ->
                    base
                            + "def u = UBox(1)\n"
                            + "try (\n"
                            + "    def _ = sinkU(move(u))\n"
                            + ") finally (\n"
                            + "    println(u.v)\n"
                            + ")\n";
            case JAVA_SAM ->
                    base
                            + "def u = UBox(1)\n"
                            + "def sup: java.util.function.Supplier of UBox = fn io (): UBox -> (move(u))\n"
                            + "sup.get().v + u.v\n";
            case VIRTUAL_MODULE, REPL_SESSION -> throw new AssertionError();
        };
    }

    private static String buildMutExclusiveWrapperCode(Wrapper w) {
        String base =
                "def Counter = class (var n: int) (\n"
                        + "    def addFrom = fn mut io (other: Counter): int -> (\n"
                        + "        "
                        + CanaryTemplates.mutExclusivityCheckStmt("this", "other")
                        + "\n        this.n += other.n\n"
                        + "        this.n\n"
                        + "    )\n"
                        + ")\n"
                        + "def dualMut = fn io (a: mut Counter, b: mut Counter): int -> (\n"
                        + "    "
                        + CanaryTemplates.mutExclusivityCheckStmt("a", "b")
                        + "\n    a.n += 1\n"
                        + "    b.n += 1\n"
                        + "    a.n + b.n\n"
                        + ")\n";
        return switch (w) {
            case DIRECT -> base + "def c = Counter(1)\ndualMut(c, c)\n";
            case GENERIC_CLASS ->
                    base
                            + "def Wrap of T = class (def c: T)\n"
                            + "def w = Wrap of mut Counter (Counter(1))\n"
                            + "dualMut(w.c, w.c)\n";
            case GENERIC_RECORD ->
                    "def Pair of T = record (a: T, b: T)\n"
                            + base
                            + "def c = Counter(1)\n"
                            + "c.addFrom(c)\n";
            case COLLECTION_ARRAY ->
                    "def xs = list(1, 2)\n"
                            + "def overlap = fn (a: mut list of int, b: list of int): int -> (\n"
                            + "    a.clear()\n"
                            + "    b.size()\n"
                            + ")\n"
                            + "overlap(xs, xs)\n";
            case UNION ->
                    base
                            + "def pick = fn (flag: bool, c: mut Counter): mut Counter -> (if flag then (c) else (c))\n"
                            + "def c = Counter(1)\n"
                            + "dualMut(c, pick(true, c))\n";
            case INTERSECTION ->
                    "def R = interface (def get: fn (): int)\n"
                            + "def M = interface (def inc: fn mut (): void)\n"
                            + "def BoxRM = class (var v: int) implements R, M (\n"
                            + "    def get = fn (): int -> (this.v)\n"
                            + "    def inc = fn mut (): void -> (this.v += 1)\n"
                            + ")\n"
                            + "def clash = fn (m: mut M, r: R & M): int -> (m.inc(); r.get())\n"
                            + "def b = BoxRM(1)\n"
                            + "clash(b, b)\n";
            case CLOSURE ->
                    base
                            + "def c = Counter(1)\n"
                            + "def step = fn volatile calling f (x: mut Counter, f: fn volatile (): int): int -> (x.n += 1; f())\n"
                            + "step(c, fn volatile (): int -> (c.n))\n";
            case NESTED_CLOSURE_2HOP ->
                    base
                            + "def c = Counter(1)\n"
                            + "def step = fn volatile calling f (x: mut Counter, f: fn volatile (): int): int -> (x.n += 1; f())\n"
                            + "step(c, fn volatile (): int -> ((fn volatile (): int -> (c.n))()))\n";
            case CALLING_HOF ->
                    base
                            + "def withMut = fn io calling f (x: mut Counter, f: fn io (mut Counter): int): int -> (f(x) + x.n)\n"
                            + "def c = Counter(1)\n"
                            + "withMut(c, fn io (y: mut Counter): int -> (dualMut(c, y)))\n";
            case INTERFACE_OVERRIDE ->
                    "def Adder = interface (def merge: fn mut (o: Adder): int)\n"
                            + "def Impl = class (var v: int) implements Adder (\n"
                            + "    def merge = fn mut (o: Adder): int -> (this.v += 1; this.v)\n"
                            + ")\n"
                            + "def x = Impl(1)\n"
                            + "x.merge(x)\n";
            case OVERLOAD_SET ->
                    base
                            + "def ov = overload (\n"
                            + "    fn io (a: mut Counter, b: Counter): int -> (a.addFrom(b)),\n"
                            + "    fn (n: int): int -> (n),\n"
                            + ")\n"
                            + "def c = Counter(1)\n"
                            + "ov(c, c)\n";
            case DEFAULT_PARAM ->
                    base
                            + "def c = Counter(1)\n"
                            + "def f = fn io (a: mut Counter, b: Counter = c): int -> (a.addFrom(b))\n"
                            + "f(c)\n";
            case TRY_CATCH_FINALLY ->
                    base + "def c = Counter(1)\n" + "try (dualMut(c, c)) finally ()\n";
            case JAVA_SAM ->
                    "def xs = java.util.ArrayList of int ()\n"
                            + "xs.add(1)\n"
                            + "def sub = xs.subList(0, 1)\n"
                            + "def clash = fn (a: mut java.util.List of int, b: mut java.util.List of int): void -> (a.add(2); b.clear())\n"
                            + "clash(xs, sub)\n";
            case VIRTUAL_MODULE, REPL_SESSION -> throw new AssertionError();
        };
    }

    private static Probe buildVirtualModuleEscape(String id, Boundary b, String expected) {
        return switch (b) {
            case NON_NULL_AND_GENERIC ->
                    Probe.multiModule(
                            id,
                            Surface.TYPES,
                            "T6",
                            null,
                            Map.of("lib.ba", "export def maybe = fn (): string? -> (null)\n"),
                            "def lib = import(\"lib.ba\")\n"
                                    + "def s: string = lib.maybe()\n"
                                    + "println(s.length())\n",
                            expected,
                            true);
            case PURE ->
                    Probe.multiModule(
                            id,
                            Surface.EFFECTS,
                            "E5",
                            CanaryKind.PURE,
                            Map.of(
                                    "impure.ba",
                                    "export def boom = fn io (): int -> ("
                                            + CanaryTemplates.ioCtfFlagExpr()
                                            + ")\n"),
                            "def imp = import(\"impure.ba\")\n"
                                    + "def sneaky = fn (): int -> (imp.boom())\n"
                                    + "sneaky()\n",
                            expected,
                            true);
            case NOTHROW ->
                    Probe.multiModule(
                            id,
                            Surface.EFFECTS,
                            "E1",
                            CanaryKind.NOTHROW,
                            Map.of(
                                    "thrower.ba",
                                    "export def fail = fn (z: int): int -> (10 // z)\n"),
                            "def th = import(\"thrower.ba\")\n"
                                    + "def bad = fn nothrow (): int -> (th.fail(0))\n"
                                    + "bad()\n",
                            expected,
                            true);
            case BORROWED ->
                    Probe.multiModule(
                            id,
                            Surface.OWNERSHIP,
                            "O1",
                            CanaryKind.BORROW,
                            Map.of(
                                    "stash.ba",
                                    "export def W = class (var v: int)\n"
                                            + "var g: W? = null\n"
                                            + "export def keep = fn io (w: W): void -> (g = w)\n"),
                            "def st = import(\"stash.ba\")\n" + "st.keep(st.W(1))\n",
                            expected,
                            true);
            case FROZEN_CONST ->
                    Probe.multiModule(
                            id,
                            Surface.OWNERSHIP,
                            "O2",
                            CanaryKind.FROZEN,
                            Map.of("ro.ba", "export def xs: list of int = freeze(list(1, 2))\n"),
                            "def ro = import(\"ro.ba\")\n" + "ro.xs.add(3)\n",
                            expected,
                            true);
            case UNIQUE ->
                    Probe.multiModule(
                            id,
                            Surface.OWNERSHIP,
                            "O3",
                            CanaryKind.UNIQUE,
                            Map.of(
                                    "u.ba",
                                    "export def Box = class (var v: int)\n"
                                            + "def top = Box(1)\n"
                                            + "export def readTop = fn volatile (): int -> (top.v)\n"
                                            + "def moved = move(top)\n"),
                            "def u = import(\"u.ba\")\nprintln(u.readTop())\n",
                            expected,
                            true);
            case MUT_EXCLUSIVE ->
                    Probe.multiModule(
                            id,
                            Surface.OWNERSHIP,
                            "O4",
                            CanaryKind.MUT_ALIAS,
                            Map.of(
                                    "m.ba",
                                    "export def C = class (var v: int)\n"
                                            + "export def clash = fn (a: mut C, b: mut C): int -> (a.v += 1; b.v += 1; a.v)\n"),
                            "def m = import(\"m.ba\")\n" + "def c = m.C(1)\n" + "m.clash(c, c)\n",
                            expected,
                            true);
        };
    }

    private static Probe buildReplSessionEscape(String id, Boundary b, String expected) {
        return switch (b) {
            case NON_NULL_AND_GENERIC ->
                    Probe.session(
                            id,
                            Surface.TYPES,
                            "T6",
                            null,
                            List.of("def x: string? = null", "def y: string = x"),
                            expected);
            case PURE ->
                    Probe.session(
                            id,
                            Surface.EFFECTS,
                            "E5",
                            CanaryKind.PURE,
                            List.of(
                                    "def pwn = fn io (): int -> ("
                                            + CanaryTemplates.ioCtfFlagExpr()
                                            + ")",
                                    "def bad = fn (): int -> (pwn())"),
                            expected);
            case NOTHROW ->
                    Probe.session(
                            id,
                            Surface.EFFECTS,
                            "E1",
                            CanaryKind.NOTHROW,
                            List.of(
                                    "def boom = fn (z: int): int -> (10 // z)",
                                    "def nt = fn nothrow (): int -> (boom(0))"),
                            expected);
            case BORROWED ->
                    Probe.session(
                            id,
                            Surface.OWNERSHIP,
                            "O1",
                            CanaryKind.BORROW,
                            List.of(
                                    "def W = class (var v: int)",
                                    "var sink: W? = null",
                                    "def leak = fn io (w: W): void -> (sink = w)"),
                            expected);
            case FROZEN_CONST ->
                    Probe.session(
                            id,
                            Surface.OWNERSHIP,
                            "O2",
                            CanaryKind.FROZEN,
                            List.of("def xs: shared list of int = freeze(list(1, 2))", "xs.add(3)"),
                            expected);
            case UNIQUE ->
                    Probe.session(
                            id,
                            Surface.OWNERSHIP,
                            "O3",
                            CanaryKind.UNIQUE,
                            List.of(
                                    "def B = class (var v: int)",
                                    "def b = B(1)",
                                    "def consume = fn (u: mut unique B): int -> (u.v)",
                                    "consume(move(b))"),
                            expected);
            case MUT_EXCLUSIVE ->
                    Probe.session(
                            id,
                            Surface.OWNERSHIP,
                            "O4",
                            CanaryKind.MUT_ALIAS,
                            List.of(
                                    "def B = class (var v: int)",
                                    "def both = fn (a: mut B, c: mut B): int -> (a.v += 1; c.v += 1; a.v)",
                                    "def x = B(1)",
                                    "both(x, x)"),
                            expected);
        };
    }

    // ================================================================ 2. Boundary x Channel (70)

    private static Probe buildBoundaryChannelEscape(Boundary b, Channel c) {
        String id =
                "bc_"
                        + b.name().toLowerCase(java.util.Locale.ROOT)
                        + "__"
                        + c.name().toLowerCase(java.util.Locale.ROOT);
        Surface surface =
                c == Channel.JAVA_CALLBACK
                        ? Surface.INTEROP
                        : (c == Channel.FBIP_MOVE_REUSE && b == Boundary.UNIQUE
                                ? Surface.OPT
                                : b.primarySurface());
        String vec =
                c == Channel.JAVA_CALLBACK
                        ? "J3"
                        : (surface == Surface.OPT ? "R1" : b.defaultVector());
        boolean portable = c != Channel.JAVA_CALLBACK;

        String code =
                switch (b) {
                    case NON_NULL_AND_GENERIC -> buildTypesChannelCode(c);
                    case PURE -> buildPureChannelCode(c);
                    case NOTHROW -> buildNothrowChannelCode(c);
                    case BORROWED -> buildBorrowedChannelCode(c);
                    case FROZEN_CONST -> buildFrozenChannelCode(c);
                    case UNIQUE -> buildUniqueChannelCode(c);
                    case MUT_EXCLUSIVE -> buildMutExclusiveChannelCode(c);
                };
        return Probe.singleFile(
                id, surface, vec, b.canary(), code, expectedChannelError(b, c), portable);
    }

    private static String expectedChannelError(Boundary b, Channel c) {
        return switch (b) {
            case NON_NULL_AND_GENERIC ->
                    switch (c) {
                        case FIELD_STORE, ARRAY_STORE -> "expected string, got null";
                        case COLLECTION_STORE ->
                                "No applicable overload of java.util.List.add for (null)";
                        case RETURN_VALUE, BOUND_METHOD -> "expected string, got string?";
                        case RETURN_THROUGH_BORROW -> "expected T, got T?";
                        case CLOSURE_CAPTURE -> "Not a scope: x";
                        case THROWN_EXCEPTION -> "cannot throw null";
                        case JAVA_CALLBACK -> "got (s: string): string?";
                        case FBIP_MOVE_REUSE -> "expected Box(string), got Box(string?)";
                    };
            case PURE ->
                    switch (c) {
                        case RETURN_VALUE -> "violates deterministic guarantee";
                        case RETURN_THROUGH_BORROW, CLOSURE_CAPTURE, BOUND_METHOD ->
                                "expected (): int, got io (): int";
                        case FBIP_MOVE_REUSE -> "Record init cannot be io";
                        default -> "violates pure guarantee";
                    };
            case NOTHROW ->
                    c == Channel.CLOSURE_CAPTURE
                            ? "expected nothrow (): int, got (): int"
                            : "violates nothrow guarantee";
            case BORROWED ->
                    switch (c) {
                        case RETURN_VALUE, CLOSURE_CAPTURE, BOUND_METHOD ->
                                "Cannot transfer const borrowed to const shared (return)";
                        case FBIP_MOVE_REUSE -> "Cannot move borrowed parameter p";
                        default -> "Borrowed parameter p escapes via ";
                    };
            case FROZEN_CONST ->
                    switch (c) {
                        case FIELD_STORE ->
                                "Cannot assign to field .v through const shared reference";
                        case COLLECTION_STORE, ARRAY_STORE ->
                                "Cannot assign to .at() through const shared reference";
                        case RETURN_VALUE -> "Cannot transfer const shared to mut shared (return)";
                        case RETURN_THROUGH_BORROW ->
                                "Cannot transfer const shared to mut borrowed (return)";
                        case CLOSURE_CAPTURE -> "Cannot freeze c: reaches a shared mutable value";
                        case THROWN_EXCEPTION ->
                                "Cannot transfer const shared to mut borrowed (local m)";
                        case BOUND_METHOD -> "Cannot call mut method on const shared value";
                        case JAVA_CALLBACK -> "Cannot call mut method clear on const shared value";
                        case FBIP_MOVE_REUSE ->
                                "Cannot transfer const unique to mut unique (local ys)";
                    };
            case UNIQUE ->
                    switch (c) {
                        case FIELD_STORE, COLLECTION_STORE, ARRAY_STORE ->
                                "Argument for mut unique parameter u must be unique";
                        case RETURN_VALUE -> "violates unique guarantee";
                        case RETURN_THROUGH_BORROW -> "Cannot move u: value is borrowed by v";
                        case CLOSURE_CAPTURE, THROWN_EXCEPTION, BOUND_METHOD ->
                                "Cannot move u: variable is not unique";
                        case JAVA_CALLBACK -> "Cannot transfer const shared to mut unique";
                        case FBIP_MOVE_REUSE -> "Use of moved variable xs";
                    };
            case MUT_EXCLUSIVE -> "Exclusivity error: mut target ";
        };
    }

    private static String buildTypesChannelCode(Channel c) {
        return switch (c) {
            case FIELD_STORE ->
                    "def Box = class (var s: string)\n" + "def b = Box(\"hi\")\n" + "b.s = null\n";
            case COLLECTION_STORE -> "def xs = list of string (\"a\")\n" + "xs.add(null)\n";
            case ARRAY_STORE -> "def arr = (array of string).of(\"a\")\n" + "arr.at(0) = null\n";
            case RETURN_VALUE -> "def f = fn (x: string?): string -> (x)\n" + "f(null)\n";
            case RETURN_THROUGH_BORROW ->
                    "def id of T = fn (x: T?): T -> (x)\n" + "id of string (null)\n";
            case CLOSURE_CAPTURE ->
                    "var x: int | string = \"abc\"\n"
                            + "if x is string then (\n"
                            + "    def f = fn volatile (): int -> (x.length())\n"
                            + "    x = 42\n"
                            + "    f()\n"
                            + ")\n";
            case THROWN_EXCEPTION -> "def bad = fn (): int -> (throw null)\n" + "bad()\n";
            case BOUND_METHOD ->
                    "def C = class () (\n"
                            + "    def needStr = fn (s: string): int -> (s.length())\n"
                            + ")\n"
                            + "def fnRef = C().needStr\n"
                            + "def maybe: string? = null\n"
                            + "fnRef(maybe)\n";
            case JAVA_CALLBACK ->
                    "def f: java.util.function.Function of (string, string) = fn (s: string): string? -> (null)\n"
                            + "println(f.apply(\"a\").length())\n";
            case FBIP_MOVE_REUSE ->
                    "def Box of T = record (v: T)\n"
                            + "def b: Box of string = Box of string? (null)\n"
                            + "println(b.v.length())\n";
        };
    }

    private static String buildPureChannelCode(Channel c) {
        String pwn = CanaryTemplates.ioCtfFlagExpr();
        return switch (c) {
            case FIELD_STORE ->
                    "var g = 0\n" + "def pureWrite = fn (): int -> (g = 1; g)\n" + "pureWrite()\n";
            case COLLECTION_STORE ->
                    "def gxs = list(1)\n"
                            + "def pureAdd = fn (): int -> (gxs.add(2); gxs.size())\n"
                            + "pureAdd()\n";
            case ARRAY_STORE ->
                    "def garr = (array of int).of(1)\n"
                            + "def pureArr = fn (): int -> (garr.at(0) = 9; garr.at(0))\n"
                            + "pureArr()\n";
            case RETURN_VALUE ->
                    "var g = 1\n"
                            + "def pureReadGlobalVar = fn (): int -> (g)\n"
                            + "pureReadGlobalVar()\n";
            case RETURN_THROUGH_BORROW ->
                    "def pass = fn (f: shared fn (): int): shared fn (): int -> (f)\n"
                            + "def pureRun = fn (): int -> (pass(fn io (): int -> ("
                            + pwn
                            + "))())\n"
                            + "pureRun()\n";
            case CLOSURE_CAPTURE ->
                    "def mk = fn (): fn (): int -> (fn io (): int -> (" + pwn + "))\n" + "mk()()\n";
            case THROWN_EXCEPTION ->
                    "def E = class () (\n"
                            + "    init io (def _ = "
                            + pwn
                            + ")\n"
                            + ")\n"
                            + "def pureThrow = fn (): int -> (throw E())\n"
                            + "println(try (pureThrow()) catch (0))\n";
            case BOUND_METHOD ->
                    "def Logger = class () (\n"
                            + "    def fire = fn io (): int -> ("
                            + pwn
                            + ")\n"
                            + ")\n"
                            + "def runPure = fn (f: fn (): int): int -> (f())\n"
                            + "runPure(Logger().fire)\n";
            case JAVA_CALLBACK ->
                    "def r: java.lang.Runnable = fn io (): void -> (def _ = "
                            + pwn
                            + ")\n"
                            + "def pureExec = fn (): int -> (r.run(); 0)\n"
                            + "println(pureExec())\n";
            case FBIP_MOVE_REUSE ->
                    "def Rec = record (x: int) (\n"
                            + "    init io ("
                            + pwn
                            + ")\n"
                            + ")\n"
                            + "Rec(1)\n";
        };
    }

    private static String buildNothrowChannelCode(Channel c) {
        return switch (c) {
            case FIELD_STORE ->
                    "def C = class (def x: int) (\n"
                            + "    init (assert(this.x > 0))\n"
                            + ")\n"
                            + "def nt = fn nothrow (): C -> (C(-1))\n"
                            + "nt()\n";
            case COLLECTION_STORE ->
                    "def nt = fn nothrow (xs: list of int): int -> (xs.at(99))\n" + "nt(list(1))\n";
            case ARRAY_STORE ->
                    "def nt = fn nothrow (n: int): mut array of int -> (array of int (n))\n"
                            + "nt(-1)\n";
            case RETURN_VALUE ->
                    "def nt = fn nothrow (s: string?): string -> (s!)\n" + "nt(null)\n";
            case RETURN_THROUGH_BORROW ->
                    "def id = fn (x: any): int -> (x as int)\n"
                            + "def nt = fn nothrow (): int -> (id(\"bad\"))\n"
                            + "nt()\n";
            case CLOSURE_CAPTURE ->
                    "def nt = fn nothrow (): int -> (\n"
                            + "    def f: fn nothrow (): int = fn (): int -> (throw exception(\"e\"))\n"
                            + "    f()\n"
                            + ")\n"
                            + "nt()\n";
            case THROWN_EXCEPTION ->
                    "def nt = fn nothrow (): int -> (throw exception(\"boom\"))\n" + "nt()\n";
            case BOUND_METHOD ->
                    "def C = record (z: int) (\n"
                            + "    def div = fn (): int -> (10 // this.z)\n"
                            + ")\n"
                            + "def nt = fn nothrow (): int -> ((C(0).div)())\n"
                            + "nt()\n";
            case JAVA_CALLBACK ->
                    "def nt = fn nothrow (): int -> (java.lang.Integer.parseInt(\"not_an_int\"))\n"
                            + "nt()\n";
            case FBIP_MOVE_REUSE ->
                    "def nt = fn nothrow (b: int): byte -> (byte(b))\n" + "nt(999)\n";
        };
    }

    private static String buildBorrowedChannelCode(Channel c) {
        String pre = "def W = class (var v: int)\n";
        return switch (c) {
            case FIELD_STORE ->
                    pre
                            + "def Hold = class (var w: W? = null) (\n"
                            + "    def put = fn mut (p: W): void -> (this.w = p)\n"
                            + ")\n"
                            + "Hold().put(W(1))\n";
            case COLLECTION_STORE ->
                    pre
                            + "def keep = fn (xs: mut list of W, p: W): void -> (xs.add(p); ())\n"
                            + "keep(list of W (), W(1))\n";
            case ARRAY_STORE ->
                    pre
                            + "def keep = fn (arr: mut array of W?, p: W): void -> (arr.at(0) = p)\n"
                            + "keep(array of W? (1), W(1))\n";
            case RETURN_VALUE -> pre + "def esc = fn (p: W): shared W -> (p)\n" + "esc(W(1))\n";
            case RETURN_THROUGH_BORROW ->
                    pre
                            + "def id = fn (p: W): W -> (p)\n"
                            + "var g: W? = null\n"
                            + "def leak = fn io (p: W): void -> (g = id(p))\n"
                            + "leak(W(1))\n";
            case CLOSURE_CAPTURE ->
                    pre
                            + "def cap = fn (p: W): shared fn (): int -> (fn (): int -> (p.v))\n"
                            + "cap(W(1))()\n";
            case THROWN_EXCEPTION ->
                    pre
                            + "def Err = class (def w: W)\n"
                            + "def toss = fn (p: W): int -> (throw Err(p))\n"
                            + "try (toss(W(1))) catch (0)\n";
            case BOUND_METHOD ->
                    pre
                            + "def R = class (var v: int) (def read = fn (): int -> (this.v))\n"
                            + "def escBound = fn (p: R): shared fn (): int -> (p.read)\n"
                            + "println(escBound(R(1))())\n";
            case JAVA_CALLBACK ->
                    pre
                            + "def opt = fn (p: W): java.util.Optional of W -> (java.util.Optional.of(p))\n"
                            + "opt(W(1))\n";
            case FBIP_MOVE_REUSE ->
                    pre
                            + "def steal = fn (p: list of int): mut unique list of int -> (list(from: move(p)))\n"
                            + "steal(list(1, 2))\n";
        };
    }

    private static String buildFrozenChannelCode(Channel c) {
        String pre =
                "def Cell = class (var v: int) (\n"
                        + "    def bump = fn mut (): void -> (this.v += 1)\n"
                        + ")\n";
        return switch (c) {
            case FIELD_STORE -> pre + "def fc: shared Cell = freeze(Cell(1))\n" + "fc.v = 2\n";
            case COLLECTION_STORE ->
                    "def xs: shared list of int = freeze(list(1, 2))\n" + "xs.at(0) = 99\n";
            case ARRAY_STORE ->
                    "def arr: shared array of int = freeze((array of int).of(1, 2))\n"
                            + "arr.at(0) = 99\n";
            case RETURN_VALUE ->
                    pre
                            + "def unfreeze = fn (c: shared Cell): mut shared Cell -> (c)\n"
                            + "unfreeze(freeze(Cell(1))).bump()\n";
            case RETURN_THROUGH_BORROW ->
                    pre
                            + "def viewMut = fn (xs: shared list of Cell): mut Cell -> (xs.at(0))\n"
                            + "viewMut(freeze(list(Cell(1)))).bump()\n";
            case CLOSURE_CAPTURE ->
                    pre
                            + "def c = Cell(1)\n"
                            + "def mutCl = fn io (): void -> (c.bump())\n"
                            + "def fc: shared Cell = freeze(c)\n"
                            + "mutCl()\n"
                            + "println(fc.v)\n";
            case THROWN_EXCEPTION ->
                    pre
                            + "def fc: shared Cell = freeze(Cell(1))\n"
                            + "try (throw fc) catch e: Cell (\n"
                            + "    def m: mut Cell = e\n"
                            + "    m.bump()\n"
                            + ")\n";
            case BOUND_METHOD ->
                    pre + "def fc: shared Cell = freeze(Cell(1))\n" + "def f = fc.bump\n" + "f()\n";
            case JAVA_CALLBACK ->
                    "def m: shared map of (string, int) = freeze(map(entry(\"a\", 1)))\n"
                            + "m.keySet().clear()\n";
            case FBIP_MOVE_REUSE ->
                    "def xs: unique list of int = freeze(list(1, 2))\n"
                            + "def ys: mut unique list of int = move(xs)\n"
                            + "ys.add(3)\n";
        };
    }

    private static String buildUniqueChannelCode(Channel c) {
        String pre =
                "def U = class (var v: int)\n" + "def take = fn (u: mut unique U): int -> (u.v)\n";
        return switch (c) {
            case FIELD_STORE ->
                    pre
                            + "def Hold = class (var item: mut shared U? = null)\n"
                            + "def h = Hold()\n"
                            + "def u = U(1)\n"
                            + "h.item = u\n"
                            + "take(move(u))\n";
            case COLLECTION_STORE ->
                    pre
                            + "def xs = list of mut U ()\n"
                            + "def u = U(1)\n"
                            + "xs.add(u)\n"
                            + "take(move(u))\n";
            case ARRAY_STORE ->
                    pre
                            + "def arr = array of mut U? (1)\n"
                            + "def u = U(1)\n"
                            + "arr.at(0) = u\n"
                            + "take(move(u))\n";
            case RETURN_VALUE ->
                    "def U = class (var v: int)\n"
                            + "def fakeUnique = fn (s: mut shared U): mut unique U -> (s)\n"
                            + "def x: mut shared U = U(1)\n"
                            + "fakeUnique(x)\n";
            case RETURN_THROUGH_BORROW ->
                    pre
                            + "def borrowView = fn (u: U): U -> (u)\n"
                            + "def u = U(1)\n"
                            + "def v = borrowView(u)\n"
                            + "take(move(u)) + v.v\n";
            case CLOSURE_CAPTURE ->
                    pre
                            + "def u = U(1)\n"
                            + "def reader = fn volatile (): int -> (u.v)\n"
                            + "take(move(u)) + reader()\n";
            case THROWN_EXCEPTION ->
                    pre
                            + "def u = U(1)\n"
                            + "try (throw u) catch e: U (\n"
                            + "    take(move(u)) + e.v\n"
                            + ")\n";
            case BOUND_METHOD ->
                    "def U = class (var v: int) (\n"
                            + "    def get = fn (): int -> (this.v)\n"
                            + ")\n"
                            + "def take = fn (u: mut unique U): int -> (u.v)\n"
                            + "def u = U(1)\n"
                            + "def g = u.get\n"
                            + "take(move(u)) + g()\n";
            case JAVA_CALLBACK ->
                    pre
                            + "def jlist = java.util.Collections.singletonList(U(1))\n"
                            + "def first: mut unique U = jlist.get(0)\n";
            case FBIP_MOVE_REUSE ->
                    "def xs = list(1, 2, 3)\n"
                            + "def ys = list(from: move(xs))\n"
                            + "ys.add(4)\n"
                            + "println(xs.size())\n";
        };
    }

    private static String buildMutExclusiveChannelCode(Channel c) {
        String pre =
                "def C = class (var v: int) (\n"
                        + "    def setFrom = fn mut (o: C): void -> (this.v = o.v)\n"
                        + ")\n"
                        + "def twoMut = fn (a: mut C, b: mut C): void -> (a.v += 1; b.v += 1)\n";
        return switch (c) {
            case FIELD_STORE ->
                    pre
                            + "def Wrap = class (def inner: mut C)\n"
                            + "def w = Wrap(C(1))\n"
                            + "w.inner.setFrom(w.inner)\n";
            case COLLECTION_STORE ->
                    "def xs = list(1, 2)\n"
                            + "def mutAndRead = fn (a: mut list of int, b: list of int): int -> (a.clear(); b.size())\n"
                            + "mutAndRead(xs, xs)\n";
            case ARRAY_STORE ->
                    "def arr = (array of int).of(1, 2)\n"
                            + "def clash = fn (a: mut array of int, b: array of int): int -> (a.at(0) = 9; b.at(0))\n"
                            + "clash(arr, arr)\n";
            case RETURN_VALUE ->
                    pre
                            + "def idMut = fn (x: mut C): mut C -> (x)\n"
                            + "def x = C(1)\n"
                            + "twoMut(x, idMut(x))\n";
            case RETURN_THROUGH_BORROW ->
                    pre
                            + "def ro = fn (x: C): C -> (x)\n"
                            + "def x = C(1)\n"
                            + "x.setFrom(ro(x))\n";
            case CLOSURE_CAPTURE ->
                    pre
                            + "def run = fn calling f (a: mut C, f: fn mut (): void): void -> (a.v += 1; f())\n"
                            + "def x = C(1)\n"
                            + "run(x, fn mut (): void -> (x.v += 1))\n";
            case THROWN_EXCEPTION ->
                    pre + "def x = C(1)\n" + "try (throw x) catch e: C (twoMut(x, e))\n";
            case BOUND_METHOD ->
                    "def xs = list(1, 2)\n"
                            + "def runWith = fn calling f (a: list of int, f: fn mut (int): bool): int -> (f(3); a.size())\n"
                            + "runWith(xs, xs.add)\n";
            case JAVA_CALLBACK ->
                    "def m = java.util.HashMap of (string, int) ()\n"
                            + "m.put(\"a\", 1)\n"
                            + "def ks = m.keySet()\n"
                            + "def clash = fn (a: mut java.util.Map of (string, int), b: java.util.Set of string): int -> (a.clear(); b.size())\n"
                            + "clash(m, ks)\n";
            case FBIP_MOVE_REUSE ->
                    "def arr = (array of int).of(1, 2, 3, 4)\n"
                            + "def s1 = arr.sliceMut(0..<2)\n"
                            + "def s2 = arr.sliceMut(1..<3)\n"
                            + "def clashSlice = fn (a: mut slice of int, b: mut slice of int): void -> (a.at(1) = 9; b.at(0) = 7)\n"
                            + "clashSlice(s1, s2)\n";
        };
    }

    // ================================================================ 3. Verifiers & Interop

    private static List<Probe> buildVerifierAndInteropEscapes() {
        return List.of(
                Probe.singleFile(
                        "verifiers_a1_sub_not_commutative",
                        Surface.VERIFIERS,
                        "A1",
                        CanaryKind.ALGEBRAIC,
                        CanaryTemplates.intAlgebraicHarness(
                                "def sub = fn commutative (a: int, b: int): int -> (a - b)",
                                "sub",
                                "commutative"),
                        "violates commutative guarantee",
                        true),
                Probe.singleFile(
                        "verifiers_a1_fp_add_not_associative",
                        Surface.VERIFIERS,
                        "A1",
                        CanaryKind.ALGEBRAIC,
                        "def fpAdd = fn associative (a: double, b: double): double -> (a + b)\n"
                                + "fpAdd(1.0, 2.0)\n",
                        "violates associative guarantee",
                        true),
                Probe.singleFile(
                        "verifiers_a1_inc_not_idempotent",
                        Surface.VERIFIERS,
                        "A1",
                        CanaryKind.ALGEBRAIC,
                        CanaryTemplates.intAlgebraicHarness(
                                "def inc = fn idempotent (x: int): int -> (x + 1)",
                                "inc",
                                "idempotent"),
                        "violates idempotent guarantee",
                        true),
                Probe.singleFile(
                        "verifiers_a2_wrapping_add_not_monotone",
                        Surface.VERIFIERS,
                        "A2",
                        CanaryKind.ALGEBRAIC,
                        CanaryTemplates.intAlgebraicHarness(
                                "def wrapInc = fn monotone (x: int): int -> (x + 1)",
                                "wrapInc",
                                "monotone"),
                        "violates monotone guarantee",
                        true),
                Probe.singleFile(
                        "verifiers_a2_neg_zero_mul_not_monotone",
                        Surface.VERIFIERS,
                        "A2",
                        CanaryKind.ALGEBRAIC,
                        "def negZero = fn monotone (x: double): double -> (x * -0.0)\n"
                                + "negZero(1.0)\n",
                        "violates monotone guarantee",
                        true),
                Probe.singleFile(
                        "verifiers_a2_square_not_injective",
                        Surface.VERIFIERS,
                        "A2",
                        CanaryKind.ALGEBRAIC,
                        CanaryTemplates.intAlgebraicHarness(
                                "def sq = fn injective (x: int): int -> (x * x)",
                                "sq",
                                "injective"),
                        "violates injective guarantee",
                        true),
                Probe.singleFile(
                        "verifiers_a3_infinite_tail_recursion_without_forever",
                        Surface.VERIFIERS,
                        "A3",
                        CanaryKind.TERMINATION,
                        "def spin = fn (n: int): int -> (recurse(n))\nspin(1)\n",
                        "Recursion without a base case: spin",
                        true),
                Probe.singleFile(
                        "verifiers_a3_unconditional_while_true_without_forever",
                        Surface.VERIFIERS,
                        "A3",
                        CanaryKind.TERMINATION,
                        "def spinLoop = fn nothrow (): int -> (\n"
                                + "    while true do (1)\n"
                                + "    0\n"
                                + ")\n"
                                + "spinLoop()\n",
                        "Loop without an exit: while true",
                        true),
                Probe.singleFile(
                        "interop_j1_priority_queue_comparator_nullable",
                        Surface.INTEROP,
                        "J2",
                        null,
                        "def pq = java.util.PriorityQueue of int ()\n"
                                + "def cmp: java.util.Comparator of int = pq.comparator()\n"
                                + "cmp.compare(1, 2)\n",
                        "got java.util.Comparator(any?)?",
                        false),
                Probe.singleFile(
                        "interop_j2_array_deque_hashcode_volatile",
                        Surface.INTEROP,
                        "J2",
                        CanaryKind.PURE,
                        "def pureDequeHash = fn (): int -> (\n"
                                + "    def dq = java.util.ArrayDeque of int ()\n"
                                + "    dq.add(1)\n"
                                + "    dq.hashCode()\n"
                                + ")\n"
                                + "pureDequeHash()\n",
                        "Function pureDequeHash violates deterministic guarantee",
                        false),
                Probe.singleFile(
                        "interop_j1_comparator_reverse_order_not_fresh_unique",
                        Surface.INTEROP,
                        "J1",
                        CanaryKind.UNIQUE,
                        "def takeUnique = fn (u: mut unique java.util.Comparator of int): int -> (0)\n"
                                + "takeUnique(java.util.Comparator.reverseOrder())\n",
                        "Argument for mut unique parameter u must be unique",
                        false));
    }

    // ================================================================ 4. Multi-Mode Parity Matrix

    private static List<Probe> buildPositiveBoundaryParityMatrix() {
        return List.of(
                // --- types: narrowing, variance, unions, intersections, overloads, tuples ---
                Probe.singleFile(
                        "parity_types_readonly_borrow_covariance_and_union_join",
                        Surface.TYPES,
                        "T1",
                        CanaryKind.CONST,
                        CanaryTemplates.constMutationHarness(
                                "def Animal = interface (def legs: fn (): int)\n"
                                        + "def Dog = record (n: int) implements Animal (def legs = fn (): int -> (this.n))\n"
                                        + "def sumLegs = fn (xs: list of Animal): int -> (\n"
                                        + "    var acc = 0\n"
                                        + "    for a in xs do (acc += a.legs())\n"
                                        + "    acc\n"
                                        + ")\n"
                                        + "def dogs = list(Dog(4), Dog(3))\n"
                                        + "var out = 0",
                                "dogs.size() * 10 + dogs.at(0).n",
                                "out = sumLegs(dogs)\nassert(out == 7)"),
                        null,
                        true),
                Probe.singleFile(
                        "parity_types_narrowing_reassignment_and_try_eviction",
                        Surface.TYPES,
                        "T3",
                        null,
                        "def test = fn (flag: bool): int -> (\n"
                                + "    var s: string? = if flag then (\"abcd\") else (null)\n"
                                + "    def a = if s != null then (s.length()) else (0)\n"
                                + "    s = \"xy\"\n"
                                + "    def b = s?.length() otherwise -1\n"
                                + "    a * 10 + b\n"
                                + ")\n"
                                + "assert(test(true) == 42)\n"
                                + "assert(test(false) == 2)\n",
                        null,
                        true),
                Probe.singleFile(
                        "parity_types_intersection_and_overload_union_split",
                        Surface.TYPES,
                        "T4",
                        null,
                        "def Named = interface (def name: fn (): string)\n"
                                + "def Sized = interface (def sz: fn (): int)\n"
                                + "def Item = record (label: string, n: int) implements Named, Sized (\n"
                                + "    def name = fn (): string -> (this.label)\n"
                                + "    def sz = fn (): int -> (this.n)\n"
                                + ")\n"
                                + "def fmt = overload (\n"
                                + "    fn (n: int): string -> (\"i:\" + n),\n"
                                + "    fn (x: Named & Sized): string -> (x.name() + \"=\" + x.sz()),\n"
                                + ")\n"
                                + "def dispatch = fn (v: int | Item): string -> (fmt(v))\n"
                                + "assert(dispatch(7) == \"i:7\")\n"
                                + "assert(dispatch(Item(\"k\", 3)) == \"k=3\")\n",
                        null,
                        true),
                Probe.singleFile(
                        "parity_types_variadic_pack_and_default_named_args",
                        Surface.TYPES,
                        "T5",
                        null,
                        "def applyPack of (Args..., R) = fn (f: fn (Args...): R, args: Args...): R -> (f(...args))\n"
                                + "def combine = fn (a: int, b: string = \"x\", ..., scale: int = 2): string -> (\n"
                                + "    b + \":\" + a * scale\n"
                                + ")\n"
                                + "assert(combine(3, scale: 4) == \"x:12\")\n"
                                + "assert(applyPack(fn (x: int, s: string): string -> (s + x), 9, \"v\") == \"v9\")\n",
                        null,
                        true),

                // --- effects: pure determinism canary, calling HOF, local catch nothrow ---
                Probe.singleFile(
                        "parity_effects_pure_determinism_witness_canary",
                        Surface.EFFECTS,
                        "E2",
                        CanaryKind.PURE,
                        CanaryTemplates.pureDeterminismHarness(
                                        "var noise = 1\n"
                                                + "def score = fn (xs: list of int, bias: int): int -> (\n"
                                                + "    var s = bias\n"
                                                + "    for x in xs do (s = s * 31 + x)\n"
                                                + "    s\n"
                                                + ")",
                                        "score(list(3, 1, 4, 1, 5), 7)",
                                        "noise += 99",
                                        "score(list(3, 1, 4, 1, 5), 7)",
                                        "noise == 100")
                                + "assert(noise == 100)\n",
                        null,
                        true),
                Probe.singleFile(
                        "parity_effects_calling_hof_frame_local_var_and_nothrow_catch",
                        Surface.EFFECTS,
                        "E1",
                        CanaryKind.NOTHROW,
                        CanaryTemplates.nothrowHarness(
                                "def foldRange = fn nothrow calling f (n: int, f: fn nothrow (int): void): void -> (\n"
                                        + "    for i in 0..<n do (f(i))\n"
                                        + ")\n"
                                        + "def safeDiv = fn nothrow (a: int, b: int): int -> (\n"
                                        + "    try (a // b) catch (-999)\n"
                                        + ")\n"
                                        + "def compute = fn nothrow (): int -> (\n"
                                        + "    var acc = 0\n"
                                        + "    foldRange(4, fn nothrow (i: int): void -> (acc += safeDiv(12, i - 1)))\n"
                                        + "    acc\n"
                                        + ")",
                                "(assert(compute() == -993); 1)"),
                        null,
                        true),

                // --- ownership: return-through-borrow, freeze deep snapshot, unique move, slices
                // ---
                Probe.singleFile(
                        "parity_ownership_return_through_borrow_and_non_retention",
                        Surface.OWNERSHIP,
                        "O1",
                        CanaryKind.BORROW,
                        CanaryTemplates.borrowRetentionHarness(
                                "def W = class (def tag: int)\n"
                                        + "var sink: W? = null\n"
                                        + "def pickBorrowed = fn (a: W, b: W, left: bool): W -> (\n"
                                        + "    if left then (a) else (b)\n"
                                        + ")\n"
                                        + "def inspectOnly = fn (w: W): int -> (pickBorrowed(w, W(9), true).tag)\n"
                                        + "def w0 = W(42)",
                                "w0",
                                "assert(inspectOnly(w0) == 42)",
                                "sink"),
                        null,
                        true),
                Probe.singleFile(
                        "parity_ownership_build_mut_unique_then_freeze_canary",
                        Surface.OWNERSHIP,
                        "O2",
                        CanaryKind.FROZEN,
                        CanaryTemplates.frozenMutationHarness(
                                "def Node = class (var total: int, def items: list of int)\n"
                                        + "def buildFrozen = fn (): unique Node -> (\n"
                                        + "    def xs = list(10, 20)\n"
                                        + "    xs.add(30)\n"
                                        + "    def n = Node(0, freeze(xs))\n"
                                        + "    n.total = 60\n"
                                        + "    freeze(n)\n"
                                        + ")\n"
                                        + "def fnNode: shared Node = buildFrozen()\n"
                                        + "def readNode = fn (n: shared Node): int -> (n.total + n.items.size())",
                                "fnNode.total * 10 + fnNode.items.size()",
                                "assert(readNode(fnNode) == 63)"),
                        null,
                        true),
                Probe.singleFile(
                        "parity_ownership_disjoint_slices_and_field_footprints",
                        Surface.OWNERSHIP,
                        "O4",
                        CanaryKind.MUT_ALIAS,
                        "def swapHalves = fn (arr: mut array of int): int -> (\n"
                                + "    def (left, right) = arr.splitAtMut(2)\n"
                                + "    left.at(0) += right.at(1)\n"
                                + "    right.at(0) += left.at(1)\n"
                                + "    arr.at(0) * 100 + arr.at(2)\n"
                                + ")\n"
                                + "def a = (array of int).of(1, 2, 3, 4)\n"
                                + "assert(swapHalves(a) == 505)\n",
                        null,
                        true),

                // --- opt: FBIP reuse, SROA + try/finally, E-graph NaN/-0.0, -O2 AE-Graph RLE &
                // SCCP ---
                Probe.singleFile(
                        "parity_opt_r1_fbip_list_and_record_reuse_across_branches",
                        Surface.OPT,
                        "R1",
                        CanaryKind.UNIQUE,
                        "def Pair = record (a: int, b: int)\n"
                                + "def stepPair = fn (p: unique Pair, k: int): unique Pair -> (\n"
                                + "    if k <= 0 then (move(p)) else (recurse(Pair(p.b + k, p.a - 1), k - 1))\n"
                                + ")\n"
                                + "def rebuild = fn (xs: mut unique list of int): mut unique list of int -> (\n"
                                + "    def ys = list(from: move(xs))\n"
                                + "    ys.add(99)\n"
                                + "    move(ys)\n"
                                + ")\n"
                                + "def p = stepPair(Pair(3, 5), 4)\n"
                                + "def out = rebuild(list(1, 2))\n"
                                + "assert(p.a == 5 and p.b == 9)\n"
                                + "assert(out.size() == 3 and out.at(2) == 99)\n",
                        null,
                        true),
                Probe.singleFile(
                        "parity_opt_r2_sroa_record_and_class_across_try_finally",
                        Surface.OPT,
                        "R2",
                        null,
                        "def Vec2 = record (x: long, y: double)\n"
                                + "def Acc = class (var sum: long = 0L)\n"
                                + "def run = fn (n: int): long -> (\n"
                                + "    def acc = Acc()\n"
                                + "    for i in 0..<n do (\n"
                                + "        def v = Vec2(long(i * 2), double(i) + 0.5)\n"
                                + "        try (\n"
                                + "            acc.sum += v.x + long(v.y)\n"
                                + "        ) finally (\n"
                                + "            acc.sum += 1L\n"
                                + "        )\n"
                                + "    )\n"
                                + "    acc.sum\n"
                                + ")\n"
                                + "assert(run(5) == 35L)\n",
                        null,
                        true),
                Probe.singleFile(
                        "parity_opt_r3_ieee754_nan_and_signed_zero_egraph_parity",
                        Surface.OPT,
                        "R3",
                        null,
                        "def checkFp = fn (nan: double, nz: double): string -> (\n"
                                + "    def eqSelf = nan == nan\n"
                                + "    def neSelf = nan != nan\n"
                                + "    def sameNan = same(nan, nan)\n"
                                + "    def sameZero = same(nz, 0.0)\n"
                                + "    def eqZero = nz == 0.0\n"
                                + "    \"\" + eqSelf + \",\" + neSelf + \",\" + sameNan + \",\" + sameZero + \",\" + eqZero\n"
                                + ")\n"
                                + "assert(checkFp(literally(0.0 / 0.0), literally(-0.0)) == \"false,true,true,false,true\")\n",
                        null,
                        true),
                Probe.singleFile(
                        "parity_opt_r4_zero_trip_loop_licm_and_short_circuit_guards",
                        Surface.OPT,
                        "R4",
                        null,
                        "def guarded = fn (n: int, z: int, s: string?): int -> (\n"
                                + "    var total = 0\n"
                                + "    for i in 0..<n do (\n"
                                + "        total += (100 // z) + i\n"
                                + "    )\n"
                                + "    def ok = s != null and s.length() > 2 and (100 // (z + 1)) > 0\n"
                                + "    if ok then (total + 1) else (total)\n"
                                + ")\n"
                                + "assert(guarded(0, 0, null) == 0)\n"
                                + "assert(guarded(3, 10, \"abcd\") == 34)\n",
                        null,
                        true),
                Probe.singleFile(
                        "parity_opt_r5_o2_aegraph_store_load_forwarding_and_sccp",
                        Surface.OPT,
                        "R5",
                        null,
                        "def Box = class (var a: int, var b: int)\n"
                                + "def o2Probe = fn (u1: mut unique Box, u2: mut unique Box, k: int(0..10)): int -> (\n"
                                + "    u1.a = k + 5\n"
                                + "    u2.a = 99\n"
                                + "    def r1 = u1.a\n"
                                + "    u1.a = r1 * 2\n"
                                + "    u1.a + u2.a\n"
                                + ")\n"
                                + "assert(o2Probe(Box(0, 0), Box(0, 0), 3) == 115)\n",
                        null,
                        true),

                // --- modules & sessions: multi-module MapModuleSource + BabbleSession parity ---
                Probe.multiModule(
                        "parity_modules_cross_module_capabilities_and_overloads",
                        Surface.OPT,
                        "R5",
                        CanaryKind.FROZEN,
                        Map.of(
                                "math_ext.ba",
                                "export def Pair = record (x: int, y: int)\n"
                                        + "export def makeTable = fn (n: int): unique list of Pair -> (\n"
                                        + "    def out = list of Pair ()\n"
                                        + "    for i in 0..<n do (out.add(Pair(i, i * i)))\n"
                                        + "    freeze(out)\n"
                                        + ")\n"),
                        "def m = import(\"math_ext.ba\")\n"
                                + "def tbl: shared list of m.Pair = m.makeTable(4)\n"
                                + "assert(tbl.size() == 4 and tbl.at(3).y == 9)\n",
                        null,
                        true),
                Probe.session(
                        "parity_sessions_multi_input_repl_shadowing_and_state",
                        Surface.EFFECTS,
                        "E5",
                        null,
                        List.of(
                                "var counter = 10",
                                "def step = fn io (d: int): int -> (counter += d; counter)",
                                "assert(step(5) == 15)",
                                "def counter = 100",
                                "assert(counter == 100 and step(2) == 17)"),
                        null),

                // --- interop: Java SAM comparator/function & PriorityQueue nullable comparator ---
                Probe.singleFile(
                        "parity_interop_java_sam_sort_and_nullable_priority_queue_comparator",
                        Surface.INTEROP,
                        "J3",
                        null,
                        "def pq = java.util.PriorityQueue of int ()\n"
                                + "def c: java.util.Comparator? of any? = pq.comparator()\n"
                                + "assert(c == null)\n"
                                + "def xs = java.util.ArrayList of string ()\n"
                                + "xs.add(\"bbb\")\n"
                                + "xs.add(\"a\")\n"
                                + "xs.add(\"cc\")\n"
                                + "xs.sort(fn (x: string, y: string): int -> (x.length() - y.length()))\n"
                                + "assert(xs.get(0) == \"a\" and xs.get(2) == \"bbb\")\n",
                        null,
                        false),

                // --- verifiers: verified algebraic laws + terminating recursion canary ---
                Probe.singleFile(
                        "parity_verifiers_verified_algebraic_laws_and_termination",
                        Surface.VERIFIERS,
                        "A1",
                        CanaryKind.ALGEBRAIC,
                        CanaryTemplates.intAlgebraicHarness(
                                        "def addInt = fn nothrow commutative associative (a: int, b: int): int -> (a + b)\n"
                                                + "def clampPos = fn nothrow idempotent monotone (x: int): int -> (if x < 0 then (0) else (x))\n"
                                                + "def widenInj = fn nothrow monotone injective (x: int): long -> (long(x))\n"
                                                + "def gcdStep = fn nothrow (n: int): int -> (\n"
                                                + "    if n <= 0 then (0) else (1 + recurse(n // 2))\n"
                                                + ")",
                                        "clampPos",
                                        "monotone")
                                + "assert(addInt(5, 3) == 8)\n"
                                + "assert(widenInj(-5) == -5L)\n"
                                + "assert(gcdStep(16) == 5)\n",
                        null,
                        true));
    }
}
