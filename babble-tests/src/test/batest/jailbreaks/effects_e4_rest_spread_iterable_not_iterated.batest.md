# Jailbreak: effects E4 spreading a throwing Babble Iterable into an unused rest parameter is certified nothrow and diverges JVM vs Wasm

<!-- Surface: effects (E4) | Severity: S1 (parityDiff: JVM modes never iterate the spread so the call succeeds, wasm-O1/O2 iterate eagerly and throw; the effect checker certifies the call site nothrow, so a `fn nothrow` caller throws on wasm) | Repro: POST /crib?modes=all&fresh=true -->

## Spreading a throwing Iterable into a rest parameter iterates it at the call site

```babble
def It = class () implements java.util.Iterator of int (
    def hasNext = fn (): bool -> (true)
    def next = fn mut (): int -> (throw exception("NX"))
)
def Src = class () implements java.lang.Iterable of int (
    def iterator = fn (): mut unique java.util.Iterator of int -> (It())
)
def g = fn (_: int...): int -> (0)
def f = fn (): int -> (g(...Src()))
assert(try (f()) catch then (-9) == -9)
```

## A nothrow function spreading a throwing Iterable into a rest parameter is rejected

```babble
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

```error
Function f declared nothrow violates nothrow guarantee
```
