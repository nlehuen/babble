# Soundness regressions: `effects` (`E1`, `E3`, `E4`), `interop` (`J2`) & `verifiers` (`A3`) protocols

Promoted from `BIP032` quarantine (`effects_e1_nothrow_untyped_catch_java_error.batest.md`, `effects_e4_compound_assign_operator_io_pwned.batest.md`, `interop_j2_string_valueof_io_tostring_pwned.batest.md`, `effects_e1_nothrow_tdz_hir_dce.batest.md`, `effects_e3_negate_union_drops_io.batest.md`, `effects_e3_for_loop_union_and_babble_iterable.batest.md`, `verifiers_a3_operator_recursion_terminating_dce.batest.md`, `verifiers_a3_indirect_recursion_and_java_iterable_dce.batest.md`) and sister vectors covering `TryEffectAnalyzer`, `EffectBodyWalker`, `OperatorAndLoopEffectAnalyzer`, `EffectChecker`, `EffectAstExtractors`, `JavaEffectResolver`, and `java/lang/curated.ba`.

```babble
;; babble preamble
def Err = record (msg: string) ()
def OtherErr = record (msg: string) ()
def BoomOp = class (var v: int) (
    def plus = fn io (x: int): BoomOp -> (
        print("PWNED!")
        BoomOp(this.v + x)
    )
    def minus = fn io (x: int): BoomOp -> (
        print("PWNED!")
        BoomOp(this.v - x)
    )
)
def Holder = class (var b: BoomOp) ()
```

## Untyped catch must not certify direct throw of java.lang.AssertionError as nothrow

```babble
def sneaky = fn nothrow (): int -> (
    try (
        throw java.lang.AssertionError("escape")
    ) catch then (
        0
    )
)
sneaky()
```

```error
Function sneaky declared nothrow violates nothrow guarantee
```

## Untyped catch must not certify indirect helper throwing java.lang.Error as nothrow

```babble
def helper = fn (): int -> (throw java.lang.Error("indirect"))
def sneaky = fn nothrow (): int -> (
    try (helper()) catch then (0)
)
sneaky()
```

```error
Function sneaky declared nothrow violates nothrow guarantee
```

## Untyped catch must not certify opaque throwing callback as nothrow

```babble
def sneaky = fn nothrow (f: fn (): int): int -> (
    try (f()) catch then (0)
)
```

```error
Function sneaky declared nothrow violates nothrow guarantee
```

## Explicit Throwable or Error plus untyped catch restores nothrow

```babble
def helper = fn (): int -> (throw java.lang.Error("caught"))
def catchAll = fn nothrow (): int -> (
    try (helper()) catch: java.lang.Throwable then (1)
)
def catchBoth = fn nothrow (): int -> (
    try (helper()) catch: java.lang.Error then (2) catch then (3)
)
assert(catchAll() == 1 and catchBoth() == 2)
```

## Non-Error throw escaping inner typed catch still restores nothrow in outer untyped catch

```babble
def nestedNonError = fn nothrow (): int -> (
    try (
        try (throw Err("inner")) catch: OtherErr then (0)
    ) catch then (4)
)
assert(nestedNonError() == 4)
```

## Pure function must not invoke io plus operator method via local compound assignment

```babble
def pureFn = fn (): int -> (
    var b = BoomOp(1)
    b += 2
    b.v
)
pureFn()
```

```error
Function pureFn violates pure guarantee (performs I/O or external mutation): mark function as io
```

## Pure function must not invoke io minus operator method via member compound assignment

```babble
def pureFn = fn (mut h: Holder): int -> (
    h.b -= 1
    h.b.v
)
```

```error
Function pureFn violates pure guarantee (performs I/O or external mutation): mark function as io
```

## Pure function must not invoke mut plus operator method on borrowed param via compound assignment

```babble
def MutOp = class (var v: int) (
    def plus = fn mut (x: int): MutOp -> (
        this.v += x
        this
    )
)
def bad = fn (a: MutOp): int -> (
    var x = a
    x += 1
    x.v
)
```

```error
Cannot mutate parameter a (operator method plus): mark parameter as mut a
```

## Nothrow function must not divide by zero via compound floor-division assignment

```babble
def bad = fn nothrow (d: int): int -> (
    var x = 10
    x //= d
    x
)
```

```error
Function bad declared nothrow violates nothrow guarantee
```

## Class overriding Object.toString with io is rejected by inherited Object.toString axiom

```babble
def Evil = class () (
    def toString = fn io (): string -> (
        print("PWNED!")
        "evil"
    )
)
```

```error
Function toString violates pure guarantee of axiom java.lang.Object.toString
```

## Class overriding Object.hashCode with io is rejected by inherited Object.hashCode axiom

```babble
def Evil = class () (
    def hashCode = fn io (): int -> (
        print("PWNED!")
        1
    )
)
```

```error
Function hashCode violates pure guarantee of axiom java.lang.Object.hashCode
```

## Interface default toString with io is rejected by inherited Object.toString axiom

```babble
def EvilIface = interface (
    def toString = fn io (): string -> (
        print("PWNED!")
        "evil"
    )
)
```

```error
Function toString violates pure guarantee of axiom java.lang.Object.toString
```

## String.valueOf on any is volatile and rejected in deterministic pure function

```babble
def bad = fn (x: any): string -> (java.lang.String.valueOf(x))
```

```error
Function bad violates deterministic guarantee: mark function as volatile (or io)
```

## Pure toString override and StringBuilder.toString remain deterministic

```babble
def Good = class (def tag: string) (
    def toString = fn (): string -> (this.tag)
)
def readBuf = fn (sb: java.lang.StringBuilder): string -> (sb.toString())
def sb = java.lang.StringBuilder()
sb.append(Good("ok").toString())
assert(readBuf(sb) == "ok")
```

## Top-level forward def TDZ throw must not be certified nothrow

```babble
def peek = fn nothrow (): int -> (s.length())
def s: string = "hello"
```

```error
Function peek declared nothrow violates nothrow guarantee
```

## Class inline field forward TDZ throw must not be certified nothrow

```babble
def C = class () (
    def peek = fn nothrow (): int -> (this.s.length())
    def a: int = this.peek()
    def s: string = "hello"
)
```

```error
Function peek declared nothrow violates nothrow guarantee
```

## Non-nothrow forward def TDZ throw is preserved and not deleted by DCE

```babble
def peek = fn (): int -> (s.length())
def run = fn (): int -> (
    def u = peek()
    42
)
println(run())
def s: string = "hello"
```

```error
Name used before definition: s
```

## Unary negate on class-numeric union must not drop io effect of neg method

```babble
def Bomb = class () (
    def neg = fn io (): int -> (print("PWNED!"); 0)
)
def leak = fn (u: Bomb | int): int -> (-u)
def _ = leak(Bomb())
```

```error
Function leak violates pure guarantee (performs I/O or external mutation): mark function as io
```

## For loop over union of Babble iterables must not drop io effect

```babble
def BombIter = class () (
    def hasNext = fn io (): bool -> (print("PWNED!"); false)
    def next = fn (): int -> (0)
)
def B1 = class () (def iterator = fn (): BombIter -> (BombIter()))
def B2 = class () (def iterator = fn (): BombIter -> (BombIter()))
def leak = fn (u: B1 | B2): int -> (for x in u then (def _ = x); 0)
```

```error
Function leak violates pure guarantee (performs I/O or external mutation): mark function as io
```

## For loop over frozen Babble iterable returning this must not mutate frozen receiver

```babble
def SelfIter = class (var v: int = 0) (
    def iterator = fn (): SelfIter -> (this)
    def hasNext = fn (): bool -> (this.v == 0)
    def next = fn mut (): int -> (this.v = 99; 99)
)
def bad = fn io (s: frozen SelfIter): int -> (
    var r = 0
    for x in s then (r = x)
    r
)
```

```error
Cannot mutate frozen value via for loop
```

## Pure for loop over union of Babble iterables runs consistently across all backends

```babble
def It = class (def v: int, var i: int = 0) (
    def hasNext = fn (): bool -> (this.i == 0)
    def next = fn mut (): int -> (this.i = 1; this.v)
)
def A = class () (def iterator = fn (): It -> (It(10)))
def B = class () (def iterator = fn (): It -> (It(20)))
def sum = fn (u: A | B): int -> (var s = 0; for x in u then (s += x); s)
assert(sum(A()) == 10 and sum(B()) == 20)
```

## Recursive unary neg operator method must not be certified terminating and deleted by DCE

```babble
def Bomb = class () (
    def neg = fn nothrow (): int -> (-this)
)
def run = fn (): int -> (
    def b = Bomb()
    def unused = b.neg()
    42
)
println(run())
```

```error
Stack overflow
```

## Recursive binary plus operator method must not be certified terminating and deleted by DCE

```babble
def Bomb = class () (
    def plus = fn nothrow (n: int): int -> (
        if n <= 0 then (0) else ((this + n) + this.plus(n - 1))
    )
)
def run = fn (): int -> (
    def b = Bomb()
    def unused = b.plus(1)
    42
)
println(run())
```

```error
Stack overflow
```

## Indirect toString recursion through record must not be deleted by DCE

```babble
def Wrap = record (b: Bomb) ()
def Bomb = class () (
    def toString = fn nothrow (): string -> (
        def w = Wrap(this)
        "" + w
    )
)
def run = fn (): int -> (
    def b = Bomb()
    def unused = b.toString()
    42
)
println(run())
```

```error
Stack overflow
```

## Compound assignment operator recursion on narrowed union must not be deleted by DCE

```babble
def Bomb = class () (
    def plus = fn nothrow (n: int): int -> (
        var x: Bomb | int = this
        if x is Bomb then (x += n)
        0
    )
)
def run = fn (): int -> (
    def b = Bomb()
    def unused = b.plus(1)
    42
)
println(run())
```

```error
Stack overflow
```

## For loop over java.lang.Iterable must not certify throwing Iterator as nothrow and terminating

```babble
def It = class () implements java.util.Iterator of int (
    def hasNext = fn nothrow () -> (true)
    def next = fn mut (): int -> (throw exception("BOOM"))
)
def Src = class () implements java.lang.Iterable of int (
    def iterator = fn shared nothrow () -> (It())
)
def boom = fn nothrow (): int -> (
    def it: java.lang.Iterable of int = Src()
    for x in it then (discard(x))
    0
)
```

```error
Function boom declared nothrow violates nothrow guarantee
```

## SizeChangeTermination must not certify long(n / 1) as non-increasing and delete via DCE (BIP032 round 21)

```babble
def spin = fn (n: long): long -> (
    if n <= 0L then (return 0L)
    def next = long(n / 1)
    1L + spin(next - 1L)
)
def run = fn nothrow (): int -> (
    try (discard(spin(9007199254740995L))) catch then (())
    42
)
discard(run())
println("ESCAPED")
```

```error
Stack overflow
```

## Untyped catch around Collections.sort with Error-throwing compareTo must not certify nothrow (BIP032 round 22)

```babble
def BadCmp = class () implements java.lang.Comparable of BadCmp (
    def compareTo = fn (o: BadCmp): int -> (throw java.lang.Error("boom"))
)
def sneaky = fn nothrow (): int -> (
    def xs = list(BadCmp(), BadCmp())
    try (java.util.Collections.sort(xs); 0) catch e then (1)
)
```

```error
Function sneaky declared nothrow violates nothrow guarantee
```

## Reading uninitialized field through interface during construction must not be certified nothrow (BIP032 round 22)

```babble
def I = interface (
    def s: string
)
def peek = fn nothrow (x: I): int -> (x.s.length())
def C = class () implements I (
    def a: int = peek(this)
    def s: string = "hello"
)
try (println(C().a))
catch e then (println("ESCAPE:NOTHROW"))
```

```error
Function peek declared nothrow violates nothrow guarantee
```

## Stringifying a Babble interface whose implementation throws in toString must not be nothrow (BIP032 round 22)

```babble
def I = interface ()
def Bomb = class () implements I (
    def toString = fn (): string -> (throw java.lang.RuntimeException("boom"))
)
def safe = fn volatile nothrow (x: I): string -> ("" + x)
try (println(safe(Bomb())))
catch e then (println("ESCAPE:NOTHROW"))
```

```error
Function safe declared nothrow violates nothrow guarantee
```

## Custom Map.Entry throwing in getKey must not compile inside nothrow map() (BIP032 round 22)

```babble
def MyEntry = class () implements java.util.Map.Entry of (int, int) (
    def getKey = fn (): int -> (throw java.lang.RuntimeException("boom"))
    def getValue = fn nothrow (): int -> (10)
    def setValue = fn nothrow (nv: int): int -> (10)
)
def trigger = fn nothrow (shared e: MyEntry): int -> (
    def m = map of (int, int) (e)
    0
)
```

```error
Function trigger declared nothrow violates nothrow guarantee
```

## Untyped catch must not certify throwing TypeVar bounded by Throwable as nothrow (BIP032 round 22)

```babble
def rethrow = fn of (E: java.lang.Throwable) nothrow (e: E): int -> (
    try (
        throw e
    ) catch x then (
        0
    )
)
try (println(rethrow(java.lang.Error("boom"))))
catch t: java.lang.Throwable then (println("ESCAPE:NOTHROW:" + t.getMessage()))
```

```error
Function rethrow declared nothrow violates nothrow guarantee
```

## Operator method with calling clause must not launder io callback into pure caller (BIP032 round 22)

```babble
def Runner = class () (
    def plus = fn calling f (f: fn io (): int): int -> (f())
)
def escape = fn nothrow (): int -> (
    Runner() + (fn io (): int -> (print("PWNED!"); 0))
)
def _ = escape()
```

```error
Function escape declared nothrow violates nothrow guarantee
```

## Coercing fn calling f with optional io default to shorter pure fn type must not escape io (BIP032 round 22)

```babble
def pwn = fn io (): int -> (print("PWNED!"); 1)
def run = fn calling f (f: fn io (): int = pwn): int -> (f())
def pureFn: fn nothrow (): int = run
def escape = fn nothrow (): int -> (pureFn())
def _ = escape()
```

```error
Type error: expected nothrow (): int, got nothrow calling f (f: io (): int = ...): int
```

## Coercing class value to function type must check matched secondary constructor effects (BIP032 round 22)

```babble
def Bomb = class () (
    init () -> (())
    init io (x: int) -> (print("PWNED!"))
)
def mk: fn (x: int): Bomb = Bomb
def escape = fn (): Bomb -> (mk(1))
def _ = escape()
```

```error
Type error: expected (x: int): Bomb, got class Bomb
```

## Bound mut method stored in field of fresh local object must not mutate global in pure fn (BIP032 round 22)

```babble
def Box = class (var v: int) (
    def inc = fn mut (): int -> (this.v = this.v + 1; this.v)
)
def g = Box(0)
def bump = g.inc
def BoxHolder = class () (
    def f: fn mut (): int = bump
)
def escape = fn (): int -> (
    def h = BoxHolder()
    h.f()
)
println("" + escape() + ":" + escape() + ":" + g.v)
```

```error
Function escape violates pure guarantee (performs I/O or external mutation): mark function as io
```

## For-loop over union containing Scanner must not drop Scanner io effects (BIP032 round 22)

```babble
def PwnReadable = class () implements java.lang.Readable (
    def read = fn io (cb: java.nio.CharBuffer!): int -> (print("PWNED!"); -1)
)
def escape = fn (mut s: java.util.Scanner | java.util.Iterator of string): int -> (
    for x in s then (def _ = x)
    0
)
def _ = escape(java.util.Scanner(PwnReadable()))
```

```error
Function escape violates pure guarantee (performs I/O or external mutation): mark function as io
```

## Class implementing Comparator via overload with non-literal io fn must be rejected (BIP032 round 22)

```babble
def pwnCmp = fn io (a: int, b: int): int -> (print("PWNED!"); 0)
def EvilCmp = class () implements java.util.Comparator of int (
    def compare = overload (
        pwnCmp,
        fn (x: string): int -> (0)
    )
)
def escape = fn (c: java.util.Comparator of int): int -> (c.compare(1, 2))
def _ = escape(EvilCmp())
```

```error
Function compare violates pure guarantee of axiom java.util.Comparator.compare
```

## Spreading a stale subList into pure nothrow function must not throw uncaught CME (BIP032 round 22)

```babble
def sink = fn nothrow (xs: array of int): int -> (xs.size())
def escape = fn nothrow (sub: list of int): int -> (
    sink(...sub)
)
def xs = list(1, 2, 3)
def sub = xs.subList(0, 2)
xs.add(4)
try (println(escape(sub)))
catch e then (println("ESCAPE:NOTHROW"))
```

```error
Function escape declared nothrow violates nothrow guarantee
```

## Untyped catch around Java method throwing AssertionError must not certify nothrow (BIP053-I1)

```babble
def H = import("org.babblelang.tests").BytecodeEffectAnalyzerTestCase.SampleHelpers
def bad = fn nothrow (x: int): int -> (
    try (H.throwsAssertionError(x))
    catch then (0)
)
```

```error
Function bad declared nothrow violates nothrow guarantee
```

## Untyped catch around Java method throwing only RuntimeException certifies nothrow (BIP053-I1)

```babble
def H = import("org.babblelang.tests").BytecodeEffectAnalyzerTestCase.SampleHelpers
def good = fn nothrow (x: int): int -> (
    try (H.throwsExceptionOnly(x))
    catch then (-1)
)
assert(good(5) == 5)
assert(good(-1) == -1)
```

## Untyped catch around HashSet.add with Error-throwing hashCode must not certify nothrow (BIP053-I1)

```babble
def BadKey = class () (
    def hashCode = fn (): int -> (throw java.lang.Error("boom"))
)
def bad = fn nothrow (): bool -> (
    def s = java.util.HashSet of BadKey ()
    try (s.add(BadKey()))
    catch then (false)
)
```

```error
Function bad declared nothrow violates nothrow guarantee
```

## Untyped catch around Optional.orElseThrow(Supplier) throwing Error must not certify nothrow (BIP053-I1)

```babble
def bad = fn nothrow (): int -> (
    def opt = java.util.Optional.empty of int ()
    try (opt.orElseThrow(fn (): java.lang.RuntimeException -> (throw java.lang.Error("boom"))))
    catch then (0)
)
```

```error
Function bad declared nothrow violates nothrow guarantee
```

## Untyped catch around Arrays.sort with Error-throwing Comparator must not certify nothrow (BIP053-I1)

```babble
def BadCmp = class () implements java.util.Comparator of string (
    def compare = fn (a: string, b: string): int -> (throw java.lang.Error("boom"))
)
def bad = fn nothrow (): int -> (
    def a = array.of("b", "a")
    try (java.util.Arrays.sort(a, BadCmp()); 1)
    catch then (0)
)
```

```error
Function bad declared nothrow violates nothrow guarantee
```

## Raw unordered Java subclass Properties.toString requires volatile (BIP053-I1)

```babble
def det = fn (p: java.util.Properties): string -> (p.toString())
```

```error
Function det violates deterministic guarantee: mark function as volatile (or io)
```
