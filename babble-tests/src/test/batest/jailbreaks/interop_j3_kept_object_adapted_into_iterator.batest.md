# Jailbreak: interop J3 a Babble Spliterator or Enumeration that Java adapts into an Iterator runs io under the pure Iterator.hasNext

<!-- Surface: interop (J3) | Severity: S2 (a pure function calling Iterator.hasNext prints PWNED! through Spliterators.iterator, StreamSupport.stream(...).iterator() or Enumeration.asIterator, interpret/O0/O1/O2) | Repro: POST /crib?modes=all&fresh=true -->

**Open design trade-off (BIP032 round 29), not remediated:** rejecting the adapting call only
catches the direct form. Once the object is upcast (`def s: shared java.util.Spliterator of string
= S()`) the keeper sees an opaque Java interface. Requiring hermetic methods on every Babble class
that implements `Spliterator` or `Enumeration` would reject ordinary spliterators, because
`tryAdvance` calls its `Consumer` argument, which is inferred `io`
(`runtime/proxy_fallback.batest.md`). Closing the gap needs effects that are parametric in a
callback parameter, so that `tryAdvance` is hermetic apart from the consumer it forwards to.
Tracked in `BIP032` §9.

## An io Spliterator kept by Spliterators.iterator must not reach a pure hasNext

```babble
def S = class () implements java.util.Spliterator of string (
    def tryAdvance = fn io (a: any) -> (print("PWNED!"); false)
    def trySplit = fn () -> (null)
    def estimateSize = fn () -> (0L)
    def characteristics = fn () -> (0)
)
def p = fn (it: java.util.Iterator of string): bool -> (it.hasNext())
println(p(java.util.Spliterators.iterator(S())))
```

```error
Callback kept by java.util.Spliterators.iterator violates pure guarantee of axiom java.util.Iterator.hasNext
```

## An io Spliterator kept by a Stream must not reach a pure hasNext

```babble
def S = class () implements java.util.Spliterator of string (
    def tryAdvance = fn io (a: any) -> (print("PWNED!"); false)
    def trySplit = fn () -> (null)
    def estimateSize = fn () -> (0L)
    def characteristics = fn () -> (0)
)
def p = fn (it: java.util.Iterator of string): bool -> (it.hasNext())
println(p(java.util.stream.StreamSupport.stream(S(), false).iterator()))
```

```error
Callback kept by java.util.stream.StreamSupport.stream violates pure guarantee of axiom java.lang.Iterable.iterator
```

## An io Enumeration adapted by its inherited asIterator must not reach a pure hasNext

```babble
def E = class () implements java.util.Enumeration of string (
    def hasMoreElements = fn io (): bool -> (print("PWNED!"); false)
    def nextElement = fn (): string -> ("a")
)
def p = fn (it: java.util.Iterator of string): bool -> (it.hasNext())
println(p(E().asIterator()!))
```

```error
Callback kept by java.util.Enumeration.asIterator violates pure guarantee of axiom java.util.Iterator.hasNext
```
