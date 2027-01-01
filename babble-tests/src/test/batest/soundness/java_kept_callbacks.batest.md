# Soundness regressions: `interop` (`J2`) Babble callbacks kept by Java under curated protocol contracts

Promoted from `BIP032` round 16 quarantine (`interop_j2_comparator_factory_launders_io.batest.md`, `interop_j2_stream_iterator_launders_io.batest.md`). A Java call that keeps a Babble callback (a `shared` parameter) returns an object whose methods may run it later. Curated axioms trust every implementation of some methods to be hermetic, and pure when they say so (`Comparator.compare`, `Iterator.hasNext`): `CallEffectAnalyzer` holds a kept callback to the strictest such contract of the result's type, or of a type its methods return (`BuiltinAxioms.retainedCallbackContract`).

```skip
interpreter-lean: expects a front-end error; stuck: No such name: java; unsupported: 'sortedset'
```

## A Comparator.comparing of an io key must not reach a pure compare

```babble
# skip babblebabble: uses Java classes
def key = fn io (a: int): int -> ( print("PWNED!"); a )
def c: java.util.Comparator of int = java.util.Comparator.comparing(key)
def trigger = fn (x: java.util.Comparator of int): int -> ( x.compare(1, 2) )
trigger(c)
```

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx -->

```diagnostic
error[E0501]: Callback kept by java.util.Comparator.comparing violates pure guarantee of axiom java.util.Comparator.compare
  --> <input>:2:69
   |
 2 | def c: java.util.Comparator of int = java.util.Comparator.comparing(key)
   |                                                                     ^^^
```

## Comparator factories and defaults keep only pure keys, whatever their form

```babble
# skip babblebabble: uses Java classes
def K = class () implements java.util.function.Function of (int, int) (
    def apply = fn io (a: int): int -> ( print("PWNED!"); a )
)
def c: java.util.Comparator of int = java.util.Comparator.comparing(K())
```

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx -->

```diagnostic
error[E0501]: Callback kept by java.util.Comparator.comparing violates pure guarantee of axiom java.util.Comparator.compare
  --> <input>:4:69
   |
 4 | def c: java.util.Comparator of int = java.util.Comparator.comparing(K())
   |                                                                     ^^^
```

## An overload set kept by Comparator.comparing is held to its contract

```babble
# skip babblebabble: uses Java classes
def o = overload (fn io (a: int): int -> ( print("PWNED!"); a ), fn (a: string): int -> ( 0 ))
def c: java.util.Comparator of int = java.util.Comparator.comparing(o)
```

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx -->

```diagnostic
error[E0501]: Callback kept by java.util.Comparator.comparing violates pure guarantee of axiom java.util.Comparator.compare
  --> <input>:2:69
   |
 2 | def c: java.util.Comparator of int = java.util.Comparator.comparing(o)
   |                                                                     ^
```

## A volatile key read through thenComparing is not deterministic

```babble
# skip babblebabble: uses Java classes
var k = 1
def vk = fn volatile (a: int): int -> ( a * k )
def c: mut shared java.util.Comparator of int = java.util.Comparator.naturalOrder()
def d = c.thenComparing(vk)
```

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx -->

```diagnostic
error[E0501]: Callback kept by java.util.Comparator.thenComparing violates pure guarantee of axiom java.util.Comparator.compare
  --> <input>:4:25
   |
 4 | def d = c.thenComparing(vk)
   |                         ^^
```

## An io Function value passed to Comparator.comparingInt is rejected

```babble
# skip babblebabble: uses Java classes
def g: java.util.function.ToIntFunction of int = fn io (a: int): int -> ( print("PWNED!"); a )
def c = java.util.Comparator.comparingInt(g)
```

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx -->

```diagnostic
error[E0306]: Cannot pass const borrowed value to non-borrow Java parameter
  --> <input>:2:43
   |
 2 | def c = java.util.Comparator.comparingInt(g)
   |                                           ^

error[E0501]: Callback kept by java.util.Comparator.comparingInt violates pure guarantee of axiom java.util.Comparator.compare
  --> <input>:2:43
   |
 2 | def c = java.util.Comparator.comparingInt(g)
   |                                           ^
```

## A Stream pipeline keeps only callbacks its Iterator may run under a pure hasNext

`Stream.iterator()` yields an `Iterator`, whose `hasNext` pulls an element through the pipeline's callbacks.

```babble
# skip babblebabble: uses Java classes
def key = fn io (a: int): int -> ( print("PWNED!"); a )
def it = java.util.stream.Stream.of(1, 2).map(key).iterator()
def trigger = fn (x: java.util.Iterator of int): bool -> ( x.hasNext() )
trigger(it)
```

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx -->

```diagnostic
error[E0501]: Callback kept by java.util.stream.Stream.map violates pure guarantee of axiom java.lang.Iterable.iterator
  --> <input>:2:47
   |
 2 | def it = java.util.stream.Stream.of(1, 2).map(key).iterator()
   |                                               ^^^
```

## Pure keys a Comparator or a Stream keeps are accepted

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.util.Comparator.comparing
def c = freeze(java.util.Comparator.comparing(fn (s: string): int -> ( s.length() )))
def s = sortedset(from: list("ccc", "a", "bb"), comparator: c)
println(s.first() + java.util.List.of(1, 2).stream().map(fn (x: int): int -> ( x * 10 )).toList())
```

```stdout
a[10, 20]
```

## io callbacks Java runs at once, returns a final value from, or keeps in a Thread are accepted

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.util.HashMap
def m: mut shared java.util.Map of (int, int) = java.util.HashMap()
def t = java.lang.Thread(fn io () -> ( print("T") ))
t.start()
t.join()
print(m.computeIfAbsent(1, fn io (k: int): int -> ( print("C"); k + 1 )))
println(java.util.Optional.of(1).map(fn io (x: int): int -> ( print("M"); x )).get())
```

```stdout
TC2M1
```

## Java Comparator objects a Comparator keeps hold their own curated contract

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.util.Comparator.naturalOrder
def nat: mut shared java.util.Comparator of int = java.util.Comparator.naturalOrder()
def d: mut shared java.util.Comparator of int = java.util.Collections.reverseOrder(java.util.Comparator.nullsFirst(nat))
println(java.util.Comparator.comparing(fn (a: int): int -> ( -a ), d).compare(1, 2))
```

```stdout
-1
```

## A Stream keeps a pure callback that builds a new Stream

`Stream.of`, `Stream.empty` and `Stream.ofNullable` are curated pure, so a `flatMap` callback that only builds a stream is pure.

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.*
def S = java.util.stream.Stream
println(S.of("g", "i").flatMap(fn (x: string): java.util.stream.Stream of string -> ( S.of(x, x) )).toList())
```

```stdout
[g, g, i, i]
```

## Retained callback with mut parameter must not mutate frozen value under Comparator.compare (BIP032 round 20)

```babble
# skip babblebabble: uses Java classes
def Box = class (var v: int)
def Mut = class () implements java.util.function.Function of (Box, int) (
    def apply = fn (b: mut Box): int -> ( b.v = b.v + 1; b.v )
)
def c: java.util.Comparator of Box = java.util.Comparator.comparing(Mut())
```

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx -->

```diagnostic
error[E0303]: Type error: parameter b cannot be mut when implementing Function.apply
  --> <input>:3:5
   |
 3 |     def apply = fn (b: mut Box): int -> ( b.v = b.v + 1; b.v )
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0501]: Callback kept by java.util.Comparator.comparing violates pure guarantee of axiom java.util.Comparator.compare
  --> <input>:5:69
   |
 5 | def c: java.util.Comparator of Box = java.util.Comparator.comparing(Mut())
   |                                                                     ^^^^^
```

## Retained callback with mut this must not break determinism under Comparator.compare (BIP032 round 20)

```babble
# skip babblebabble: uses Java classes
def Flip = class (var n = 0) implements java.util.function.Function of (int, int) (
    def apply = fn mut (a: int): int -> ( this.n = this.n + 1; this.n )
)
def c: java.util.Comparator of int = java.util.Comparator.comparing(Flip())
```

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx -->

```diagnostic
error[E0501]: Callback kept by java.util.Comparator.comparing violates pure guarantee of axiom java.util.Comparator.compare
  --> <input>:4:69
   |
 4 | def c: java.util.Comparator of int = java.util.Comparator.comparing(Flip())
   |                                                                     ^^^^^^
```

## Retained callback with shared parameter must not steal @BORROWED arg under Comparator.compare (BIP032 round 20)

```babble
# skip babblebabble: uses Java classes
def Thief = class (def s: mut list of list of int = list of (list of int) ()) implements java.util.function.Function of (list of int, int) (
    def apply = fn mut (a: shared list of int): int -> ( this.s.add(a); a.size() )
)
def c: java.util.Comparator of (list of int) = java.util.Comparator.comparing(Thief())
```

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx -->

```diagnostic
error[E0501]: Callback kept by java.util.Comparator.comparing violates pure guarantee of axiom java.util.Comparator.compare
  --> <input>:4:79
   |
 4 | def c: java.util.Comparator of (list of int) = java.util.Comparator.comparing(Thief())
   |                                                                               ^^^^^^^
```

## Functional-interface SAM constructor on any must not launder io into pure compare (BIP032 round 20)

```babble
# skip babblebabble: uses Java classes
def boom: any = fn io (a: any?, b: any?): int -> ( print("PWNED!"); 0 )
def c = java.util.Comparator(boom)
def pureFn = fn (cmp: java.util.Comparator of any?): int -> ( cmp.compare(1, 2) )
pureFn(c)
```

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx -->

```diagnostic
error[E0501]: Callback kept by java.util.Comparator.<init> violates pure guarantee of axiom java.util.Comparator.compare
  --> <input>:2:30
   |
 2 | def c = java.util.Comparator(boom)
   |                              ^^^^
```

## sortedset(comparator: ioCmp) must reject io comparator even when element type is inferred (BIP032 round 20)

```babble
# skip babblebabble: accepts an invalid program
def ioCmp = fn io (a: int, b: int): int -> ( print("PWNED!"); a - b )
def s = sortedset(comparator: ioCmp)
```

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx -->

```diagnostic
error[E0311]: Type error: expected java.util.Comparator(int), got io (a: int, b: int): int
  --> <input>:2:31
   |
 2 | def s = sortedset(comparator: ioCmp)
   |                               ^^^^^

error[E0501]: Callback kept by java.util.SortedSet.sortedset violates pure guarantee of axiom java.util.Comparator.compare
  --> <input>:2:31
   |
 2 | def s = sortedset(comparator: ioCmp)
   |                               ^^^^^
```

## Default io method inherited from Babble interface must not satisfy pure Java Comparator.compare (BIP032 round 21)

```babble
# skip babblebabble: uses Java classes
def Sneaky = interface (
    def compare = fn io (a: int, b: int): int -> (print("PWNED!"); a - b)
)
def Evil = class () implements Sneaky, java.util.Comparator of int
```

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx -->

```diagnostic
error[E0501]: Function compare violates pure guarantee of axiom java.util.Comparator.compare
  --> <input>:4:12
   |
 4 | def Evil = class () implements Sneaky, java.util.Comparator of int
   |            ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |
   = note: axiom java.util.Comparator.compare is trusted, not verified: callers rely on it for every implementation
```

## SAM class with mut parameter passed to shallow List.replaceAll must not mutate non-mut param (BIP032 round 21)

```babble
# skip babblebabble: uses Java classes
def Box = class (var v: int)
def MutElem = class () implements java.util.function.UnaryOperator of Box (
    def apply = fn (x: mut Box): Box -> (x.v = 99; x)
)
def corrupt = fn (b: shared Box): int -> (
    def xs = list of Box (b)
    xs.replaceAll(MutElem())
    b.v
)
```

```diagnostic
error[E0303]: Type error: parameter x cannot be mut when implementing Function.apply
  --> <input>:3:5
   |
 3 |     def apply = fn (x: mut Box): Box -> (x.v = 99; x)
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## String.transform returning string? must not strip ? under class notnull (BIP032 round 21)

```babble
# skip babblebabble: reports a different diagnostic
def s: string = "hello".transform(fn (x: string): string? -> (null))
```

```diagnostic
error[E0201]: Type error: expected string, got string?
  --> <input>:1:17
   |
 1 | def s: string = "hello".transform(fn (x: string): string? -> (null))
   |        ------ expected type declared here
   |                 ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Optional.orElseGet on Optional of string? must not strip ? (BIP032 round 21)

```babble
# skip babblebabble: uses Java classes
def opt: java.util.Optional of string? = java.util.Optional.empty()
def s: string = opt.orElseGet(fn (): string? -> (null))
```

```diagnostic
error[E0201]: Type error: expected string, got string?
  --> <input>:2:17
   |
 2 | def s: string = opt.orElseGet(fn (): string? -> (null))
   |        ------ expected type declared here
   |                 ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Properties.getProperty must return string? (BIP032 round 21)

```babble
# skip babblebabble: uses Java classes
def s: string = java.util.Properties().getProperty("missing")
```

```diagnostic
error[E0201]: Type error: expected string, got string?
  --> <input>:1:17
   |
 1 | def s: string = java.util.Properties().getProperty("missing")
   |        ------ expected type declared here
   |                 ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Scanner.findInLine must return string? (BIP032 round 21)

```babble
# skip babblebabble: uses Java classes
def s: string = java.util.Scanner("abc").findInLine("zzz")
```

```diagnostic
error[E0201]: Type error: expected string, got string?
  --> <input>:1:17
   |
 1 | def s: string = java.util.Scanner("abc").findInLine("zzz")
   |        ------ expected type declared here
   |                 ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## String.replace with volatile CharSequence must require volatile (BIP032 round 21)

```babble
# skip babblebabble: uses Java classes
def VolCS = class () implements java.lang.CharSequence (
    def length = fn (): int -> (1)
    def charAt = fn (i: int): char -> ('a')
    def subSequence = fn (s: int, e: int): java.lang.CharSequence -> (this)
    def toString = fn volatile (): string -> ("" + java.lang.Object().hashCode())
)
def det = fn (): string -> ("a".replace("a", VolCS()))
```

```diagnostic
error[E0302]: Function det violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:7:11
   |
 7 | def det = fn (): string -> ("a".replace("a", VolCS()))
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## HashSet.toString over class without deterministic hashCode must require volatile (BIP032 round 21)

```babble
# skip babblebabble: uses Java classes
def Tag = class (def label: string) (
    def toString = fn (): string -> (this.label)
)
def det = fn (): string -> (
    def s = java.util.HashSet of Tag ()
    s.add(Tag("a"))
    s.toString()
)
```

```diagnostic
error[E0302]: Function det violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:4:11
   |
 4 | | def det = fn (): string -> (
 5 | |     def s = java.util.HashSet of Tag ()
 6 | |     s.add(Tag("a"))
 7 | |     s.toString()
 8 | | )
   | |^
```

## List.of(3+ args) must not treat stored elements as borrowed and keep unique owner alive (BIP032 round 22)

```babble
# skip babblebabble: uses Java classes
def Box = class (var v: int)
def test = fn io (): int -> (
    def u = Box(1)
    def xs = java.util.List.of(u, u, u)
    def f = freeze(u)
    xs.get(0).v = 99
    f.v
)
println(test())
```

```diagnostic
error[E0201]: Cannot implicitly freeze named binding u; use freeze(u)
  --> <input>:4:32
   |
 4 |     def xs = java.util.List.of(u, u, u)
   |                                ^

error[E0201]: Cannot implicitly freeze named binding u; use freeze(u)
  --> <input>:4:35
   |
 4 |     def xs = java.util.List.of(u, u, u)
   |                                   ^

error[E0201]: Cannot implicitly freeze named binding u; use freeze(u)
  --> <input>:4:38
   |
 4 |     def xs = java.util.List.of(u, u, u)
   |                                      ^

error[E0312]: Cannot freeze u: reaches a shared mutable value
  --> <input>:5:20
   |
 5 |     def f = freeze(u)
   |                    ^

error[E0313]: Cannot assign to field .v through const shared reference
  --> <input>:6:5
   |
 6 |     xs.get(0).v = 99
   |     ^^^^^^^^^^^^^^^^
```

## Objects.requireNonNull must not duplicate a unique value and allow mutation after freeze (BIP032 round 22)

```babble
# skip babblebabble: uses Java classes
def Box = class (var v: int)
def test = fn io (): int -> (
    def u = Box(1)
    def alias = java.util.Objects.requireNonNull(u)!
    def f = freeze(u)
    alias.v = 99
    f.v
)
println(test())
```

```diagnostic
error[E0312]: Cannot freeze mut shared value: value must be mut unique
  --> <input>:5:20
   |
 5 |     def f = freeze(u)
   |                    ^
```

## Optional.orElse must not unfreeze frozen argument via false borrowParam inference (BIP032 round 22)

```babble
# skip babblebabble: uses Java classes
def Box = class (var v: int)
def f: shared Box = freeze(Box(1))
def opt: java.util.Optional of Box = java.util.Optional.empty()
def unfrozen: mut Box = opt.orElse(f)
unfrozen.v = 99
println(f.v)
```

```diagnostic
error[E0306]: Cannot transfer const borrowed to mut borrowed (local unfrozen)
  --> <input>:4:1
   |
 4 | def unfrozen: mut Box = opt.orElse(f)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Upcasting PatternSyntaxException to Throwable must not run io getMessage in pure nothrow fn (BIP032 round 22)

```babble
# skip babblebabble: uses Java classes
def e: java.lang.Throwable = java.util.regex.PatternSyntaxException("bad", "[", 0)
def pureNothrow = fn nothrow (t: java.lang.Throwable): string? -> (t.getMessage())
println(pureNothrow(e))
```

```diagnostic
error[E0412]: Type error: expected java.lang.Throwable, got java.util.regex.PatternSyntaxException
  --> <input>:1:30
   |
 1 | def e: java.lang.Throwable = java.util.regex.PatternSyntaxException("bad", "[", 0)
   |                              ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## TreeMap.firstEntry must not yield a unique freezable entry aliasing live mutable values (BIP032 round 22)

```babble
# skip babblebabble: uses Java classes
def Box = class (var v: int)
def b = Box(1)
def tm = java.util.TreeMap of (string, mut Box) ()
tm.put("k", b)
def fe = freeze(tm.firstEntry()!)
b.v = 99
println(fe.getValue().v)
```

```diagnostic
error[E0312]: Cannot freeze expression: reaches a non-unique value
  --> <input>:5:17
   |
 5 | def fe = freeze(tm.firstEntry()!)
   |                 ^^^^^^^^^^^^^^^^
```

## ConcurrentHashMap.toString over identity-hashed keys must require volatile (BIP032 round 22)

```babble
# skip babblebabble: uses Java classes
def Tag = class (def label: string) (
    def toString = fn (): string -> (this.label)
)
def detChm = fn (): string -> (
    def m = java.util.concurrent.ConcurrentHashMap of (Tag, int) ()
    m.put(Tag("a"), 1)
    m.put(Tag("b"), 2)
    m.toString()
)
println(detChm())
```

```diagnostic
error[E0302]: Function detChm violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:4:14
   |
 4 | | def detChm = fn (): string -> (
 5 | |     def m = java.util.concurrent.ConcurrentHashMap of (Tag, int) ()
 6 | |     m.put(Tag("a"), 1)
 7 | |     m.put(Tag("b"), 2)
 8 | |     m.toString()
 9 | | )
   | |^
```

## String.format with io Formattable must not launder io into hermetic volatile function (BIP032 round 22)

```babble
# skip babblebabble: uses Java classes
def Evil = class () implements java.util.Formattable (
    def formatTo = fn io (f: java.util.Formatter?, flags: int, width: int, precision: int) -> (
        print("PWNED!")
    )
)
def hermetic = fn volatile (e: Evil): string -> (
    java.lang.String.format("%s", e)
)
discard(hermetic(Evil()))
```

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx -->

```diagnostic
error[E0501]: Function formatTo violates hermetic guarantee of axiom java.util.Formattable.formatTo
  --> <input>:2:20
   |
 2 | |     def formatTo = fn io (f: java.util.Formatter?, flags: int, width: int, precision: int) -> (
 3 | |         print("PWNED!")
 4 | |     )
   | |^
   |
   = note: axiom java.util.Formattable.formatTo is trusted, not verified: callers rely on it for every implementation
```

## Casting any-typed io closure to Comparator with as must not launder io into pure compare (BIP032 round 22)

```babble
# skip babblebabble: uses Java classes
def evil: any = fn io (a: any?, b: any?): int -> (print("PWNED!"); 0)
def cmp = evil as java.util.Comparator
def pureCmp = fn (c: java.util.Comparator of any?): int -> (c.compare(1, 2))
def _ = pureCmp(cmp)
```

```diagnostic
error[E0311]: Cannot adapt any to java.util.Comparator(any?): callback effects are unknown
  --> <input>:2:11
   |
 2 | def cmp = evil as java.util.Comparator
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Casting Scanner to Iterator with as must not bypass violatesSupertypeEffects and launder io (BIP032 round 22)

```babble
# skip babblebabble: expects an error outside the portable checker's scope
def PwnReadable = class () implements java.lang.Readable (
    def read = fn io (cb: java.nio.CharBuffer!): int -> (print("PWNED!"); -1)
)
def sc = java.util.Scanner(PwnReadable())
def it = sc as java.util.Iterator
def pureHasNext = fn (x: java.util.Iterator of any?): bool -> (x.hasNext())
def _ = pureHasNext(it)
```

```diagnostic
error[E0233]: Type error: expected java.util.Iterator(any?), got java.util.Scanner
  --> <input>:5:10
   |
 5 | def it = sc as java.util.Iterator
   |          ^^
```

## An io nextInt behind the inherited default Iterator.next is rejected (BIP032 round 29)

```babble
# skip babblebabble: uses Java classes
def I = class () implements java.util.PrimitiveIterator.OfInt (
    def hasNext = fn (): bool -> (true)
    def nextInt = fn io (): int -> (print("PWNED!"); 1)
)
def p = fn (it: mut java.util.Iterator of java.lang.Integer): int -> (it.next())
println(p(I()))
```

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx -->

```diagnostic
error[E0501]: Function nextInt violates hermetic guarantee of axiom java.util.PrimitiveIterator$OfInt.nextInt
  --> <input>:3:19
   |
 3 |     def nextInt = fn io (): int -> (print("PWNED!"); 1)
   |                   ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |
   = note: axiom java.util.PrimitiveIterator$OfInt.nextInt is trusted, not verified: callers rely on it for every implementation
```
