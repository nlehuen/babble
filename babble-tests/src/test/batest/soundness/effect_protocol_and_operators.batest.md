# Soundness regressions: `effects` (`E1`, `E3`, `E4`), `interop` (`J2`) & `verifiers` (`A3`) protocols

Promoted from `BIP032` quarantine (`effects_e1_nothrow_untyped_catch_java_error.batest.md`, `effects_e4_compound_assign_operator_io_pwned.batest.md`, `interop_j2_string_valueof_io_tostring_pwned.batest.md`, `effects_e1_nothrow_tdz_hir_dce.batest.md`, `effects_e3_negate_union_drops_io.batest.md`, `effects_e3_for_loop_union_and_babble_iterable.batest.md`, `verifiers_a3_operator_recursion_terminating_dce.batest.md`, `verifiers_a3_indirect_recursion_and_java_iterable_dce.batest.md`) and sister vectors covering `TryEffectAnalyzer`, `EffectBodyWalker`, `OperatorAndLoopEffectAnalyzer`, `EffectChecker`, `EffectAstExtractors`, `JavaEffectResolver`, and `java/lang/curated.ba`.

```babble
# babble preamble
def Err = record (msg: string)
def OtherErr = record (msg: string)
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
def Holder = class (var b: BoomOp)
```

## Untyped catch must not certify direct throw of java.lang.AssertionError as nothrow

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def sneaky = fn nothrow (): int -> (
    try (
        throw java.lang.AssertionError("escape")
    ) catch (
        0
    )
)
sneaky()
```

```diagnostic
error[E0301]: Function sneaky violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:14:14
   |
14 | | def sneaky = fn nothrow (): int -> (
15 | |     try (
   | ...
19 | |     )
20 | | )
   | |^

error[E0307]: Function sneaky declared nothrow violates nothrow guarantee
  --> <input>:14:14
   |
14 | | def sneaky = fn nothrow (): int -> (
15 | |     try (
   | ...
19 | |     )
20 | | )
   | |^
16 |         throw java.lang.AssertionError("escape")
   |         ---------------------------------------- explicit throw
   |               ---------------------------------- call to 'AssertionError' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'AssertionError' is not nothrow
   = note: explicit 'throw' is not caught locally
```

## Untyped catch must not certify indirect helper throwing java.lang.Error as nothrow

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def helper = fn (): int -> (throw java.lang.Error("indirect"))
def sneaky = fn nothrow (): int -> (
    try (helper()) catch (0)
)
sneaky()
```

```diagnostic
error[E0307]: Function sneaky declared nothrow violates nothrow guarantee
  --> <input>:15:14
   |
15 | | def sneaky = fn nothrow (): int -> (
16 | |     try (helper()) catch (0)
17 | | )
   | |^
16 |     try (helper()) catch (0)
   |          -------- call to 'helper' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'helper' is not nothrow
```

## Untyped catch must not certify opaque throwing callback as nothrow

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def sneaky = fn nothrow (f: fn (): int): int -> (
    try (f()) catch (0)
)
```

```diagnostic
error[E0307]: Function sneaky declared nothrow violates nothrow guarantee
  --> <input>:14:14
   |
14 | | def sneaky = fn nothrow (f: fn (): int): int -> (
15 | |     try (f()) catch (0)
16 | | )
   | |^
15 |     try (f()) catch (0)
   |          --- callback 'f' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: callback 'f' is not declared nothrow
```

## Explicit Throwable or Error plus untyped catch restores nothrow

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.lang.Error
def helper = fn (): int -> (throw java.lang.Error("caught"))
def catchAll = fn nothrow (): int -> (
    try (helper()) catch: java.lang.Throwable (1)
)
def catchBoth = fn nothrow (): int -> (
    try (helper()) catch: java.lang.Error (2) catch (3)
)
assert(catchAll() == 1 and catchBoth() == 2)
```

## Non-Error throw escaping inner typed catch still restores nothrow in outer untyped catch

```babble
# skip interpreter-lean: stuck: Type error: cannot throw object
def nestedNonError = fn nothrow (): int -> (
    try (
        try (throw Err("inner")) catch: OtherErr (0)
    ) catch (4)
)
assert(nestedNonError() == 4)
```

## Pure function must not invoke io plus operator method via local compound assignment

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def pureFn = fn (): int -> (
    var b = BoomOp(1)
    b += 2
    b.v
)
pureFn()
```

```diagnostic
error[E0301]: Function pureFn violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:14:14
   |
14 | | def pureFn = fn (): int -> (
15 | |     var b = BoomOp(1)
16 | |     b += 2
17 | |     b.v
18 | | )
   | |^
```

## Pure function must not invoke io minus operator method via member compound assignment

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def pureFn = fn (h: mut Holder): int -> (
    h.b -= 1
    h.b.v
)
```

```diagnostic
error[E0301]: Function pureFn violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:14:14
   |
14 | | def pureFn = fn (h: mut Holder): int -> (
15 | |     h.b -= 1
16 | |     h.b.v
17 | | )
   | |^

error[E0306]: Cannot transfer const borrowed to const shared (field .b)
  --> <input>:15:5
   |
15 |     h.b -= 1
   |     ^^^^^^^^
```

## Pure function must not invoke mut plus operator method on borrowed param via compound assignment

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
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

```diagnostic
error[E0124]: Cannot mutate parameter a (operator method plus): mark parameter as mut a
  --> <input>:22:5
   |
22 |     x += 1
   |     ^^^^^^

error[E0306]: Cannot call mut method plus on const borrowed value
  --> <input>:22:5
   |
22 |     x += 1
   |     ^^^^^^
```

## Nothrow function must not divide by zero via compound floor-division assignment

```babble
# skip interpreter-lean: expects a front-end error
def bad = fn nothrow (d: int): int -> (
    var x = 10
    x //= d
    x
)
```

```diagnostic
error[E0307]: Function bad declared nothrow violates nothrow guarantee
  --> <input>:14:11
   |
14 | | def bad = fn nothrow (d: int): int -> (
15 | |     var x = 10
16 | |     x //= d
17 | |     x
18 | | )
   | |^
16 |     x //= d
   |     ------- may divide by zero
   |
   = help: narrow divisor with 'int(!= 0)' or guard with 'if x != 0'
   = note: integer division may divide by zero (divisor 'd' is not proven non-zero)
```

## Class overriding Object.toString with io is rejected by inherited Object.toString axiom

```babble
# skip interpreter-lean: expects a front-end error
def Evil = class () (
    def toString = fn io (): string -> (
        print("PWNED!")
        "evil"
    )
)
```

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx -->

```diagnostic
error[E0501]: Function toString violates pure guarantee of axiom java.lang.Object.toString
  --> <input>:15:20
   |
15 | |     def toString = fn io (): string -> (
16 | |         print("PWNED!")
17 | |         "evil"
18 | |     )
   | |^
   |
   = note: axiom java.lang.Object.toString is trusted, not verified: callers rely on it for every implementation
```

## Class overriding Object.hashCode with io is rejected by inherited Object.hashCode axiom

```babble
# skip interpreter-lean: expects a front-end error
def Evil = class () (
    def hashCode = fn io (): int -> (
        print("PWNED!")
        1
    )
)
```

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx -->

```diagnostic
error[E0501]: Function hashCode violates pure guarantee of axiom java.lang.Object.hashCode
  --> <input>:15:20
   |
15 | |     def hashCode = fn io (): int -> (
16 | |         print("PWNED!")
17 | |         1
18 | |     )
   | |^
   |
   = note: axiom java.lang.Object.hashCode is trusted, not verified: callers rely on it for every implementation
```

## Interface default toString with io is rejected by inherited Object.toString axiom

```babble
# skip interpreter-lean: expects a front-end error
def EvilIface = interface (
    def toString = fn io (): string -> (
        print("PWNED!")
        "evil"
    )
)
```

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx -->

```diagnostic
error[E0501]: Function toString violates pure guarantee of axiom java.lang.Object.toString
  --> <input>:15:20
   |
15 | |     def toString = fn io (): string -> (
16 | |         print("PWNED!")
17 | |         "evil"
18 | |     )
   | |^
   |
   = note: axiom java.lang.Object.toString is trusted, not verified: callers rely on it for every implementation
```

## String.valueOf on any is volatile and rejected in deterministic pure function

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def bad = fn (x: any): string -> (java.lang.String.valueOf(x))
```

```diagnostic
error[E0302]: Function bad violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:14:11
   |
14 | def bad = fn (x: any): string -> (java.lang.String.valueOf(x))
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Pure toString override and StringBuilder.toString remain deterministic

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.lang.StringBuilder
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
# skip interpreter-lean: expects a front-end error
def peek = fn nothrow (): int -> (s.length())
def s: string = "hello"
```

```diagnostic
error[E0307]: Function peek declared nothrow violates nothrow guarantee
  --> <input>:14:12
   |
14 | def peek = fn nothrow (): int -> (s.length())
   |            ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |                                   - variable 's' before initialization may throw
   |
   = note: variable 's' before initialization is not proven nothrow
```

## Class inline field forward TDZ throw must not be certified nothrow

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def C = class () (
    def peek = fn nothrow (): int -> (this.s.length())
    def a: int = this.peek()
    def s: string = "hello"
)
```

```diagnostic
error[E0307]: Function peek declared nothrow violates nothrow guarantee
  --> <input>:15:16
   |
15 |     def peek = fn nothrow (): int -> (this.s.length())
   |                ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |                                       ------ call to 'this.s' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'this.s' is not nothrow
```

## Non-nothrow forward def TDZ throw is preserved and not deleted by DCE

```babble
# skip interpreter-lean: expects a front-end error
def peek = fn (): int -> (s.length())
def run = fn (): int -> (
    def _ = peek()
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
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def Bomb = class () (
    def neg = fn io (): int -> (print("PWNED!"); 0)
)
def leak = fn (u: Bomb | int): int -> (-u)
def _ = leak(Bomb())
```

```diagnostic
error[E0301]: Function leak violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:17:12
   |
17 | def leak = fn (u: Bomb | int): int -> (-u)
   |            ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## For loop over union of Babble iterables must not drop io effect

```babble
# skip interpreter-lean: expects a front-end error
def BombIter = class () (
    def hasNext = fn io (): bool -> (print("PWNED!"); false)
    def next = fn (): int -> (0)
)
def B1 = class () (def iterator = fn (): BombIter -> (BombIter()))
def B2 = class () (def iterator = fn (): BombIter -> (BombIter()))
def leak = fn (u: B1 | B2): int -> (for x in u do (def _ = x); 0)
```

```diagnostic
error[E0301]: Function leak violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:20:12
   |
20 | def leak = fn (u: B1 | B2): int -> (for x in u do (def _ = x); 0)
   |            ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## For loop over frozen Babble iterable returning this must not mutate frozen receiver

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def SelfIter = class (var v: int = 0) (
    def iterator = fn (): SelfIter -> (this)
    def hasNext = fn (): bool -> (this.v == 0)
    def next = fn mut (): int -> (this.v = 99; 99)
)
def bad = fn io (s: shared SelfIter): int -> (
    var r = 0
    for x in s do (r = x)
    r
)
```

```diagnostic
error[E0303]: Cannot mutate parameter s (for loop iterator): mark parameter as mut s
  --> <input>:21:14
   |
21 |     for x in s do (r = x)
   |              ^

error[E0312]: Cannot mutate const shared value via for loop
  --> <input>:21:14
   |
21 |     for x in s do (r = x)
   |              ^
```

## Pure for loop over union of Babble iterables runs consistently across all backends

```babble
# skip interpreter-lean: unsupported: for over object
def It = class (def v: int, var i: int = 0) (
    def hasNext = fn (): bool -> (this.i == 0)
    def next = fn mut (): int -> (this.i = 1; this.v)
)
def A = class () (def iterator = fn (): It -> (It(10)))
def B = class () (def iterator = fn (): It -> (It(20)))
def sum = fn (u: A | B): int -> (var s = 0; for x in u do (s += x); s)
assert(sum(A()) == 10 and sum(B()) == 20)
```

## Recursive unary neg operator method must not be certified terminating and deleted by DCE

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip verifier-lean: Babble Core overflows its stack
def Bomb = class () (
    def neg = fn nothrow (): int -> (-this)
)
def run = fn (): int -> (
    def b = Bomb()
    def _ = b.neg()
    42
)
println(run())
```

```error
Stack overflow
```

## Recursive binary plus operator method must not be certified terminating and deleted by DCE

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip verifier-lean: Babble Core overflows its stack
def Bomb = class () (
    def plus = fn nothrow (n: int): int -> (
        if n <= 0 then (0) else ((this + n) + this.plus(n - 1))
    )
)
def run = fn (): int -> (
    def b = Bomb()
    def _ = b.plus(1)
    42
)
println(run())
```

```error
Stack overflow
```

## Indirect toString recursion through record must not be deleted by DCE

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip verifier-lean: Babble Core overflows its stack
def Wrap = record (b: Bomb)
def Bomb = class () (
    def toString = fn nothrow (): string -> (
        def w = Wrap(this)
        "" + w
    )
)
def run = fn (): int -> (
    def b = Bomb()
    def _ = b.toString()
    42
)
println(run())
```

```error
Stack overflow
```

## Compound assignment operator recursion on narrowed union must not be deleted by DCE

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: unsupported: 'is'
def Bomb = class () (
    def plus = fn nothrow (n: int): int -> (
        var x: Bomb | int = this
        if x is Bomb then (x += n)
        0
    )
)
def run = fn (): int -> (
    def b = Bomb()
    def _ = b.plus(1)
    42
)
println(run())
```

```error
Stack overflow
```

## For loop over java.lang.Iterable must not certify throwing Iterator as nothrow and terminating

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def It = class () implements java.util.Iterator of int (
    def hasNext = fn nothrow () -> (true)
    def next = fn mut (): int -> (throw exception("BOOM"))
)
def Src = class () implements java.lang.Iterable of int (
    def iterator = fn nothrow () -> (It())
)
def boom = fn nothrow (): int -> (
    def it: java.lang.Iterable of int = Src()
    for x in it do (discard(x))
    0
)
```

```diagnostic
error[E0307]: Function boom declared nothrow violates nothrow guarantee
  --> <input>:21:12
   |
21 | | def boom = fn nothrow (): int -> (
22 | |     def it: java.lang.Iterable of int = Src()
23 | |     for x in it do (discard(x))
24 | |     0
25 | | )
   | |^
23 |     for x in it do (discard(x))
   |              -- call to 'iterator' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'iterator' is not nothrow
```

## SizeChangeTermination must not certify long(n / 1) as non-increasing and delete via DCE (BIP032 round 21)

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: unsupported: 'long'
def spin = fn (n: long): long -> (
    if n <= 0L then (return 0L)
    def next = long(n / 1)
    1L + spin(next - 1L)
)
def run = fn nothrow (): int -> (
    try (discard(spin(9007199254740995L))) catch (())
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
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def BadCmp = class () implements java.lang.Comparable of BadCmp (
    def compareTo = fn (o: BadCmp): int -> (throw java.lang.Error("boom"))
)
def sneaky = fn nothrow (): int -> (
    def xs = list(BadCmp(), BadCmp())
    try (java.util.Collections.sort(xs); 0) catch e (1)
)
```

```diagnostic
error[E0307]: Function sneaky declared nothrow violates nothrow guarantee
  --> <input>:17:14
   |
17 | | def sneaky = fn nothrow (): int -> (
18 | |     def xs = list(BadCmp(), BadCmp())
19 | |     try (java.util.Collections.sort(xs); 0) catch e (1)
20 | | )
   | |^
19 |     try (java.util.Collections.sort(xs); 0) catch e (1)
   |          ------------------------------ call to 'sort' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'sort' is not nothrow
```

## Reading uninitialized field through interface during construction must not be certified nothrow (BIP032 round 22)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def I = interface (
    def s: string
)
def peek = fn nothrow (x: I): int -> (x.s.length())
def C = class () implements I (
    def a: int = peek(this)
    def s: string = "hello"
)
try (println(C().a))
catch e (println("ESCAPE:NOTHROW"))
```

```diagnostic
error[E0307]: Function peek declared nothrow violates nothrow guarantee
  --> <input>:17:12
   |
17 | def peek = fn nothrow (x: I): int -> (x.s.length())
   |            ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |                                       --- call to 'x.s' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'x.s' is not nothrow
```

## Stringifying a Babble interface whose implementation throws in toString must not be nothrow (BIP032 round 22)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def I = interface ()
def Bomb = class () implements I (
    def toString = fn (): string -> (throw java.lang.RuntimeException("boom"))
)
def safe = fn volatile nothrow (x: I): string -> ("" + x)
try (println(safe(Bomb())))
catch e (println("ESCAPE:NOTHROW"))
```

```diagnostic
error[E0307]: Function safe declared nothrow violates nothrow guarantee
  --> <input>:18:12
   |
18 | def safe = fn volatile nothrow (x: I): string -> ("" + x)
   |            ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |                                                   ------ call to 'toString' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'toString' is not nothrow
```

## Custom Map.Entry throwing in getKey must not compile inside nothrow map() (BIP032 round 22)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def MyEntry = class () implements java.util.Map.Entry of (int, int) (
    def getKey = fn (): int -> (throw java.lang.RuntimeException("boom"))
    def getValue = fn nothrow (): int -> (10)
    def setValue = fn nothrow (nv: int): int -> (10)
)
def trigger = fn nothrow (e: shared MyEntry): int -> (
    def m = map of (int, int) (e)
    0
)
```

```diagnostic
error[E0307]: Function trigger declared nothrow violates nothrow guarantee
  --> <input>:19:15
   |
19 | | def trigger = fn nothrow (e: shared MyEntry): int -> (
20 | |     def m = map of (int, int) (e)
21 | |     0
22 | | )
   | |^
20 |     def m = map of (int, int) (e)
   |             --------------------- call to 'mapof(int,int)(e)' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'mapof(int,int)(e)' is not nothrow
```

## Untyped catch must not certify throwing TypeVar bounded by Throwable as nothrow (BIP032 round 22)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def rethrow of (E: java.lang.Throwable) = fn nothrow (e: E): int -> (
    try (
        throw e
    ) catch x (
        0
    )
)
try (println(rethrow(java.lang.Error("boom"))))
catch t: java.lang.Throwable (println("ESCAPE:NOTHROW:" + t.getMessage()))
```

```diagnostic
error[E0307]: Function rethrow declared nothrow violates nothrow guarantee
  --> <input>:14:43
   |
14 | | def rethrow of (E: java.lang.Throwable) = fn nothrow (e: E): int -> (
15 | |     try (
   | ...
19 | |     )
20 | | )
   | |^
16 |         throw e
   |         ------- explicit throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: explicit 'throw' is not caught locally

error[E0304]: Borrowed parameter e escapes via throw: mark parameter as shared e
  --> <input>:16:9
   |
16 |         throw e
   |         ^^^^^^^
```

## Operator method with calling clause must not launder io callback into pure caller (BIP032 round 22)

```babble
# skip interpreter-lean: expects a front-end error
def Runner = class () (
    def plus = fn calling f (f: fn io (): int): int -> (f())
)
def escape = fn nothrow (): int -> (
    Runner() + (fn io (): int -> (print("PWNED!"); 0))
)
def _ = escape()
```

```diagnostic
error[E0301]: Function escape violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:17:14
   |
17 | | def escape = fn nothrow (): int -> (
18 | |     Runner() + (fn io (): int -> (print("PWNED!"); 0))
19 | | )
   | |^

error[E0307]: Function escape declared nothrow violates nothrow guarantee
  --> <input>:17:14
   |
17 | | def escape = fn nothrow (): int -> (
18 | |     Runner() + (fn io (): int -> (print("PWNED!"); 0))
19 | | )
   | |^
18 |     Runner() + (fn io (): int -> (print("PWNED!"); 0))
   |     -------------------------------------------------- call to 'plus' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'plus' is not nothrow
```

## Coercing fn calling f with optional io default to shorter pure fn type must not escape io (BIP032 round 22)

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def pwn = fn io (): int -> (print("PWNED!"); 1)
def run = fn calling f (f: fn io (): int = pwn): int -> (f())
def pureFn: fn nothrow (): int = run
def escape = fn nothrow (): int -> (pureFn())
def _ = escape()
```

```diagnostic
error[E0307]: Type error: expected nothrow (): int, got nothrow calling f (f: io (): int = ...): int
  --> <input>:16:34
   |
16 | def pureFn: fn nothrow (): int = run
   |                                  ^^^
```

## Coercing class value to function type must check matched secondary constructor effects (BIP032 round 22)

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def Bomb = class () (
    init () -> (())
    init io (x: int) -> (print("PWNED!"))
)
def mk: fn (x: int): Bomb = Bomb
def escape = fn (): Bomb -> (mk(1))
def _ = escape()
```

```diagnostic
error[E0201]: Type error: expected (x: int): Bomb, got class Bomb
  --> <input>:18:29
   |
18 | def mk: fn (x: int): Bomb = Bomb
   |         ----------------- expected type declared here
   |                             ^^^^
```

## Bound mut method stored in field of fresh local object must not mutate global in pure fn (BIP032 round 22)

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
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

```diagnostic
error[E0301]: Function escape violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:22:14
   |
22 | | def escape = fn (): int -> (
23 | |     def h = BoxHolder()
24 | |     h.f()
25 | | )
   | |^
```

## For-loop over union containing Scanner must not drop Scanner io effects (BIP032 round 22)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def PwnReadable = class () implements java.lang.Readable (
    def read = fn io (cb: java.nio.CharBuffer!): int -> (print("PWNED!"); -1)
)
def escape = fn (s: mut java.util.Scanner | java.util.Iterator of string): int -> (
    for x in s do (def _ = x)
    0
)
def _ = escape(java.util.Scanner(PwnReadable()))
```

```diagnostic
error[E0301]: Function escape violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:17:14
   |
17 | | def escape = fn (s: mut java.util.Scanner | java.util.Iterator of string): int -> (
18 | |     for x in s do (def _ = x)
19 | |     0
20 | | )
   | |^
```

## Class implementing Comparator via overload with non-literal io fn must be rejected (BIP032 round 22)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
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

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx -->

```diagnostic
error[E0501]: Function compare violates pure guarantee of axiom java.util.Comparator.compare
  --> <input>:17:9
   |
17 |         pwnCmp,
   |         ^^^^^^
   |
   = note: axiom java.util.Comparator.compare is trusted, not verified: callers rely on it for every implementation
```

## Spreading a stale subList into pure nothrow function must not throw uncaught CME (BIP032 round 22)

```babble
# skip interpreter-lean: expects a front-end error
def sink = fn nothrow (xs: array of int): int -> (xs.size())
def escape = fn nothrow (sub: list of int): int -> (
    sink(...sub)
)
def xs = list(1, 2, 3)
def sub = xs.subList(0, 2)
xs.add(4)
try (println(escape(sub)))
catch e (println("ESCAPE:NOTHROW"))
```

```diagnostic
error[E0307]: Function escape declared nothrow violates nothrow guarantee
  --> <input>:15:14
   |
15 | | def escape = fn nothrow (sub: list of int): int -> (
16 | |     sink(...sub)
17 | | )
   | |^
16 |     sink(...sub)
   |             --- call to 'iterator' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'iterator' is not nothrow
```

## Binary operator with omitted io calling default callback must fail purity check

```babble
# skip interpreter-lean: expects a front-end error
def Trigger = class () (
    def plus = fn calling f (x: int, f: fn io (): null = fn io (): null -> (print("PWNED!"); null)): int -> (
        f()
        x
    )
)
def exploit = fn (): int -> ( Trigger() + 1 )
discard(exploit())
```

```diagnostic
error[E0301]: Function exploit violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:20:15
   |
20 | def exploit = fn (): int -> ( Trigger() + 1 )
   |               ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Valid binary operator with optional default parameter must compile and run on Wasm

```babble
# skip verifier-lean: outside the fragment: default arguments of an operator method
def Adder = class () (
    def plus = fn (x: int, bonus: int = 10): int -> ( x + bonus )
)
println(Adder() + 5)
```

```stdout
15
```

## Spreading a throwing Iterable into a rest parameter iterates it at the call site (BIP032 round 28)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interfaces
def It = class () implements java.util.Iterator of int (
    def hasNext = fn (): bool -> (true)
    def next = fn mut (): int -> (throw exception("NX"))
)
def Src = class () implements java.lang.Iterable of int (
    def iterator = fn (): mut unique java.util.Iterator of int -> (It())
)
def g = fn (_: int...): int -> (0)
def f = fn (): int -> (g(...Src()))
assert(try (f()) catch (-9) == -9)
```

## A nothrow function spreading a throwing Iterable into a rest parameter is rejected (BIP032 round 28)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def It = class () implements java.util.Iterator of int (
    def hasNext = fn (): bool -> (true)
    def next = fn mut (): int -> (throw exception("NX"))
)
def Src = class () implements java.lang.Iterable of int (
    def iterator = fn (): mut unique java.util.Iterator of int -> (It())
)
def g = fn (_: int...): int -> (0)
def f = fn nothrow (): int -> (g(...Src()))
f()
```

```diagnostic
error[E0307]: Function f declared nothrow violates nothrow guarantee
  --> <input>:22:9
   |
22 | def f = fn nothrow (): int -> (g(...Src()))
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |                                     ----- call to 'iterator' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'iterator' is not nothrow
```

## Iterating a HashSet of identity-hashed objects is not deterministic (BIP032 round 29)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def C = class (def n: int)
def f = fn (): int -> (
    def s = java.util.HashSet of C ()
    for i in 0..<32 do ( s.add(C(i)) )
    s.iterator().next().n
)
println(f() == f() and f() == f())
```

```diagnostic
error[E0302]: Function f violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:15:9
   |
15 | | def f = fn (): int -> (
16 | |     def s = java.util.HashSet of C ()
17 | |     for i in 0..<32 do ( s.add(C(i)) )
18 | |     s.iterator().next().n
19 | | )
   | |^
```

## Iterating the key set of a HashMap of identity-hashed keys is not deterministic (BIP032 round 29)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def C = class (def n: int)
def f = fn (): int -> (
    def m = java.util.HashMap of (C, int) ()
    for i in 0..<32 do ( m.put(C(i), i) )
    var r = 0
    for k in m.keySet() do ( r = r * 31 + k.n )
    r
)
println(f() == f() and f() == f())
```

```diagnostic
error[E0302]: Function f violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:15:9
   |
15 | | def f = fn (): int -> (
16 | |     def m = java.util.HashMap of (C, int) ()
   | ...
20 | |     r
21 | | )
   | |^
```

## Interface default certified terminating must not let a recursive class override be deleted by DCE (BIP032 round 29)

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip verifier-lean: Babble Core overflows its stack
def I = interface ( def m = fn nothrow (n: int): int -> (n) )
def C = class () implements I ( def m = fn nothrow (n: int): int -> (1 + this.m(n + 1)) )
def run = fn (i: I): int -> (
    def _ = i.m(1)
    42
)
println(run(C()))
```

```error
Stack overflow
```

## Interface default certified terminating must not let a recursive object literal override be deleted by DCE (BIP032 round 29)

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip verifier-lean: Babble Core overflows its stack
def I = interface ( def m = fn nothrow (n: int): int -> (n) )
def mk = fn (): I -> ((class () implements I ( def m = fn nothrow (n: int): int -> (1 + this.m(n + 1)) ))())
def run = fn (i: I): int -> (
    def _ = i.m(1)
    42
)
println(run(mk()))
```

```error
Stack overflow
```

## Recursive toString via string(this) conversion must not be certified terminating and deleted by DCE (BIP032 round 29)

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: unsupported: 'string'
def Bomb = class () (
    def toString = fn nothrow (): string -> (string(this))
)
def run = fn (): int -> (
    def b = Bomb()
    def _ = b.toString()
    42
)
println(run())
```

```error
Stack overflow
```

(BIP032 round 29)

## Iterating a HashSet of enum constants is not deterministic

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def E = enum ( def A; def B; def C; def D; def F; def G; def H; def J )
def f = fn (): string -> (
    def s = java.util.HashSet of E ()
    s.add(E.A); s.add(E.B); s.add(E.C); s.add(E.D)
    s.add(E.F); s.add(E.G); s.add(E.H); s.add(E.J)
    string(s.iterator().next())
)
println(f())
```

```diagnostic
error[E0302]: Function f violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:15:9
   |
15 | | def f = fn (): string -> (
16 | |     def s = java.util.HashSet of E ()
17 | |     s.add(E.A); s.add(E.B); s.add(E.C); s.add(E.D)
18 | |     s.add(E.F); s.add(E.G); s.add(E.H); s.add(E.J)
19 | |     string(s.iterator().next())
20 | | )
   | |^
```

## Properties holds keys of any type, so its order and hash are volatile

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def text = fn (p: java.util.Properties): string -> (p.toString())
def hash = fn (p: java.util.Properties): int -> (p.hashCode())
def keys = fn (p: java.util.Properties): any -> (p.keySet().toString())
```

```diagnostic
error[E0302]: Function text violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:14:12
   |
14 | def text = fn (p: java.util.Properties): string -> (p.toString())
   |            ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0302]: Function hash violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:15:12
   |
15 | def hash = fn (p: java.util.Properties): int -> (p.hashCode())
   |            ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0302]: Function keys violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:16:12
   |
16 | def keys = fn (p: java.util.Properties): any -> (p.keySet().toString())
   |            ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Reading a property is deterministic

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.*
def get = fn (p: java.util.Properties): string? -> (p.getProperty("a"))
def text = fn volatile (p: java.util.Properties): string -> (p.toString())
assert(get(java.util.Properties()) == null)
assert(text(java.util.Properties()) == "{}")
```

## Values of a sealed interface of plain records still compare without throwing

```babble
def Shape = sealed interface ()
def Dot = record (x: int) implements Shape
def Bar = record (n: int, s: string) implements Shape
def eq = fn nothrow (a: Shape, b: Shape): bool -> (a == b)
assert(eq(Dot(1), Dot(1)) and not eq(Dot(1), Bar(1, "a")))
```
