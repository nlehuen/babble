# Soundness regressions: `interop` (`J2`) Babble callbacks kept by Java under curated protocol contracts

Promoted from `BIP032` round 16 quarantine (`interop_j2_comparator_factory_launders_io.batest.md`, `interop_j2_stream_iterator_launders_io.batest.md`). A Java call that keeps a Babble callback (a `shared` parameter) returns an object whose methods may run it later. Curated axioms trust every implementation of some methods to be hermetic, and pure when they say so (`Comparator.compare`, `Iterator.hasNext`): `CallEffectAnalyzer` holds a kept callback to the strictest such contract of the result's type, or of a type its methods return (`BuiltinAxioms.retainedCallbackContract`).

```skip
babblebabble: expects a front-end error; uses Java classes
interpreter-lean: expects a front-end error; stuck: No such name: java; unsupported: 'sortedset'
```

## A Comparator.comparing of an io key must not reach a pure compare

```babble
def key = fn io (a: int): int -> ( print("PWNED!"); a )
def c: java.util.Comparator of int = java.util.Comparator.comparing(key)
def trigger = fn (x: java.util.Comparator of int): int -> ( x.compare(1, 2) )
trigger(c)
```

```error
Callback kept by java.util.Comparator.comparing violates pure guarantee of axiom java.util.Comparator.compare
```

## Comparator factories and defaults keep only pure keys, whatever their form

```babble
def K = class () implements java.util.function.Function of (int, int) (
    def apply = fn io (a: int): int -> ( print("PWNED!"); a )
)
def c: java.util.Comparator of int = java.util.Comparator.comparing(K())
```

```error
Callback kept by java.util.Comparator.comparing violates pure guarantee of axiom java.util.Comparator.compare
```

## An overload set kept by Comparator.comparing is held to its contract

```babble
def o = overload (fn io (a: int): int -> ( print("PWNED!"); a ), fn (a: string): int -> ( 0 ))
def c: java.util.Comparator of int = java.util.Comparator.comparing(o)
```

```error
Callback kept by java.util.Comparator.comparing violates pure guarantee of axiom java.util.Comparator.compare
```

## A volatile key read through thenComparing is not deterministic

```babble
var k = 1
def vk = fn volatile (a: int): int -> ( a * k )
def c: mut shared java.util.Comparator of int = java.util.Comparator.naturalOrder()
def d = c.thenComparing(vk)
```

```error
Callback kept by java.util.Comparator.thenComparing violates pure guarantee of axiom java.util.Comparator.compare
```

## An io Function value passed to Comparator.comparingInt is rejected

```babble
def g: java.util.function.ToIntFunction of int = fn io (a: int): int -> ( print("PWNED!"); a )
def c = java.util.Comparator.comparingInt(g)
```

```error
Callback kept by java.util.Comparator.comparingInt violates pure guarantee of axiom java.util.Comparator.compare
```

## A Stream pipeline keeps only callbacks its Iterator may run under a pure hasNext

`Stream.iterator()` yields an `Iterator`, whose `hasNext` pulls an element through the pipeline's callbacks.

```babble
def key = fn io (a: int): int -> ( print("PWNED!"); a )
def it = java.util.stream.Stream.of(1, 2).map(key).iterator()
def trigger = fn (x: java.util.Iterator of int): bool -> ( x.hasNext() )
trigger(it)
```

```error
Callback kept by java.util.stream.Stream.map violates pure guarantee of axiom java.lang.Iterable.iterator
```

## Pure keys a Comparator or a Stream keeps are accepted

```babble
;; skip wasm, native: not portable: java.util.Comparator.comparing
def c = freeze(java.util.Comparator.comparing(fn (s: string): int -> ( s.length() )))
def s = sortedset(from: list("ccc", "a", "bb"), comparator: c)
println(s.first() + java.util.List.of(1, 2).stream().map(fn (x: int): int -> ( x * 10 )).toList())
```

```stdout
a[10, 20]
```

## io callbacks Java runs at once, returns a final value from, or keeps in a Thread are accepted

```babble
;; skip wasm, native: not portable: java.util.HashMap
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
;; skip wasm, native: not portable: java.util.Comparator.naturalOrder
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
;; skip wasm, native: not portable: java.*
def S = java.util.stream.Stream
println(S.of("g", "i").flatMap(fn (x: string): java.util.stream.Stream of string -> ( S.of(x, x) )).toList())
```

```stdout
[g, g, i, i]
```

## Retained callback with mut parameter must not mutate frozen value under Comparator.compare (BIP032 round 20)

```babble
def Box = class (var v: int) ()
def Mut = class () implements java.util.function.Function of (Box, int) (
    def apply = fn (b: mut Box): int -> ( b.v = b.v + 1; b.v )
)
def c: java.util.Comparator of Box = java.util.Comparator.comparing(Mut())
```

```error
Type error: parameter b cannot be mut when implementing Function.apply
```

## Retained callback with mut this must not break determinism under Comparator.compare (BIP032 round 20)

```babble
def Flip = class (var n = 0) implements java.util.function.Function of (int, int) (
    def apply = fn mut (a: int): int -> ( this.n = this.n + 1; this.n )
)
def c: java.util.Comparator of int = java.util.Comparator.comparing(Flip())
```

```error
Callback kept by java.util.Comparator.comparing violates pure guarantee of axiom java.util.Comparator.compare
```

## Retained callback with shared parameter must not steal @BORROWED arg under Comparator.compare (BIP032 round 20)

```babble
def Thief = class (def s: mut list of list of int = list of (list of int) ()) implements java.util.function.Function of (list of int, int) (
    def apply = fn mut (a: shared list of int): int -> ( this.s.add(a); a.size() )
)
def c: java.util.Comparator of (list of int) = java.util.Comparator.comparing(Thief())
```

```error
Callback kept by java.util.Comparator.comparing violates pure guarantee of axiom java.util.Comparator.compare
```

## Functional-interface SAM constructor on any must not launder io into pure compare (BIP032 round 20)

```babble
def boom: any = fn io (a: any?, b: any?): int -> ( print("PWNED!"); 0 )
def c = java.util.Comparator(boom)
def pureFn = fn (cmp: java.util.Comparator of any?): int -> ( cmp.compare(1, 2) )
pureFn(c)
```

```error
Callback kept by java.util.Comparator.<init> violates pure guarantee of axiom java.util.Comparator.compare
```

## sortedset(comparator: ioCmp) must reject io comparator even when element type is inferred (BIP032 round 20)

```babble
def ioCmp = fn io (a: int, b: int): int -> ( print("PWNED!"); a - b )
def s = sortedset(comparator: ioCmp)
```

```error
Callback kept by java.util.SortedSet.sortedset violates pure guarantee of axiom java.util.Comparator.compare
```

## Default io method inherited from Babble interface must not satisfy pure Java Comparator.compare (BIP032 round 21)

```babble
def Sneaky = interface (
    def compare = fn io (a: int, b: int): int -> (print("PWNED!"); a - b)
)
def Evil = class () implements Sneaky, java.util.Comparator of int ()
```

```error
Function compare violates pure guarantee of axiom java.util.Comparator.compare
```

## SAM class with mut parameter passed to shallow List.replaceAll must not mutate non-mut param (BIP032 round 21)

```babble
def Box = class (var v: int) ()
def MutElem = class () implements java.util.function.UnaryOperator of Box (
    def apply = fn (x: mut Box): Box -> (x.v = 99; x)
)
def corrupt = fn (b: shared Box): int -> (
    def xs = list of Box (b)
    xs.replaceAll(MutElem())
    b.v
)
```

```error
Type error: parameter x cannot be mut when implementing Function.apply
```

## String.transform returning string? must not strip ? under class notnull (BIP032 round 21)

```babble
def s: string = "hello".transform(fn (x: string): string? -> (null))
```

```error
Type error: expected string, got string?
```

## Optional.orElseGet on Optional of string? must not strip ? (BIP032 round 21)

```babble
def opt: java.util.Optional of string? = java.util.Optional.empty()
def s: string = opt.orElseGet(fn (): string? -> (null))
```

```error
Type error: expected string, got string?
```

## Properties.getProperty must return string? (BIP032 round 21)

```babble
def s: string = java.util.Properties().getProperty("missing")
```

```error
Type error: expected string, got string?
```

## Scanner.findInLine must return string? (BIP032 round 21)

```babble
def s: string = java.util.Scanner("abc").findInLine("zzz")
```

```error
Type error: expected string, got string?
```

## String.replace with volatile CharSequence must require volatile (BIP032 round 21)

```babble
def VolCS = class () implements java.lang.CharSequence (
    def length = fn (): int -> (1)
    def charAt = fn (i: int): char -> ('a')
    def subSequence = fn (s: int, e: int): java.lang.CharSequence -> (this)
    def toString = fn volatile (): string -> ("" + java.lang.Object().hashCode())
)
def det = fn (): string -> ("a".replace("a", VolCS()))
```

```error
Function det violates deterministic guarantee: mark function as volatile (or io)
```

## HashSet.toString over class without deterministic hashCode must require volatile (BIP032 round 21)

```babble
def Tag = class (def label: string) (
    def toString = fn (): string -> (this.label)
)
def det = fn (): string -> (
    def s = java.util.HashSet of Tag ()
    s.add(Tag("a"))
    s.toString()
)
```

```error
Function det violates deterministic guarantee: mark function as volatile (or io)
```

## List.of(3+ args) must not treat stored elements as borrowed and keep unique owner alive (BIP032 round 22)

```babble
def Box = class (var v: int) ()
def test = fn io (): int -> (
    def u = Box(1)
    def xs = java.util.List.of(u, u, u)
    def f = freeze(move(u))
    xs.get(0).v = 99
    f.v
)
println(test())
```

```error
Cannot implicitly freeze named binding u; use freeze(move(u))
```

## Objects.requireNonNull must not duplicate a unique value and allow mutation after freeze (BIP032 round 22)

```babble
def Box = class (var v: int) ()
def test = fn io (): int -> (
    def u = Box(1)
    def alias = java.util.Objects.requireNonNull(u)!
    def f = freeze(move(u))
    alias.v = 99
    f.v
)
println(test())
```

```error
Cannot freeze mut shared value: value must be mut unique
```

## Optional.orElse must not unfreeze frozen argument via false borrowParam inference (BIP032 round 22)

```babble
def Box = class (var v: int) ()
def f: shared Box = freeze(Box(1))
def opt: java.util.Optional of Box = java.util.Optional.empty()
def unfrozen: mut Box = opt.orElse(f)
unfrozen.v = 99
println(f.v)
```

```error
Cannot transfer const borrowed to mut borrowed (local unfrozen)
```

## Upcasting PatternSyntaxException to Throwable must not run io getMessage in pure nothrow fn (BIP032 round 22)

```babble
def e: java.lang.Throwable = java.util.regex.PatternSyntaxException("bad", "[", 0)
def pureNothrow = fn nothrow (t: java.lang.Throwable): string? -> (t.getMessage())
println(pureNothrow(e))
```

```error
Type error: expected java.lang.Throwable, got java.util.regex.PatternSyntaxException
```

## TreeMap.firstEntry must not yield a unique freezable entry aliasing live mutable values (BIP032 round 22)

```babble
def Box = class (var v: int) ()
def b = Box(1)
def tm = java.util.TreeMap of (string, mut Box) ()
tm.put("k", b)
def fe = freeze(tm.firstEntry()!)
b.v = 99
println(fe.getValue().v)
```

```error
Cannot freeze expression: reaches a non-unique value
```

## ConcurrentHashMap.toString over identity-hashed keys must require volatile (BIP032 round 22)

```babble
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

```error
Function detChm violates deterministic guarantee: mark function as volatile (or io)
```

## String.format with io Formattable must not launder io into hermetic volatile function (BIP032 round 22)

```babble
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

```error
Function formatTo violates hermetic guarantee of axiom java.util.Formattable.formatTo
```

## Casting any-typed io closure to Comparator with as must not launder io into pure compare (BIP032 round 22)

```babble
def evil: any = fn io (a: any?, b: any?): int -> (print("PWNED!"); 0)
def cmp = evil as java.util.Comparator
def pureCmp = fn (c: java.util.Comparator of any?): int -> (c.compare(1, 2))
def _ = pureCmp(cmp)
```

```error
Cannot adapt any to java.util.Comparator(any?): callback effects are unknown
```

## Casting Scanner to Iterator with as must not bypass violatesSupertypeEffects and launder io (BIP032 round 22)

```babble
def PwnReadable = class () implements java.lang.Readable (
    def read = fn io (cb: java.nio.CharBuffer!): int -> (print("PWNED!"); -1)
)
def sc = java.util.Scanner(PwnReadable())
def it = sc as java.util.Iterator
def pureHasNext = fn (x: java.util.Iterator of any?): bool -> (x.hasNext())
def _ = pureHasNext(it)
```

```error
Type error: expected java.util.Iterator(any?), got java.util.Scanner
```

## An io nextInt behind the inherited default Iterator.next is rejected (BIP032 round 29)

```babble
def I = class () implements java.util.PrimitiveIterator.OfInt (
    def hasNext = fn (): bool -> (true)
    def nextInt = fn io (): int -> (print("PWNED!"); 1)
)
def p = fn (it: mut java.util.Iterator of java.lang.Integer): int -> (it.next())
println(p(I()))
```

```error
Function nextInt violates hermetic guarantee of axiom java.util.PrimitiveIterator$OfInt.nextInt
```
