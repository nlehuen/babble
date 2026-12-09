# Jailbreak: effects E2 a `shared` callback named only in a returned `fn calling f` type launders io into pure slots

<!-- Surface: effects (E2) | Severity: S2 (pure function prints PWNED!, all modes incl. wasm-O1/O2) | Repro: POST /crib?modes=all&fresh=true -->

A function whose return type is a dependent `fn calling f (...)` (as `std/func` `compose`/`partial` do) accepts an `io`
argument for `f`, even though `f` is declared with a pure function type. `EffectModifiers.validateCallingClause` only
requires a `calling` parameter to be borrowed for the function's own clause; when the clause names an enclosing
parameter (`BIP017-D5`), it skips the borrow check. A `shared` `f` can therefore be stored, inside the body, into any
pure-typed slot (a record field, a `mut` holder), and a pure function later calls it.

## A shared callback named in a returned calling clause must not be stored into a record

```babble
def Box = record (g: fn (): int) ()
def mk = fn (f: shared fn (): int): fn calling f (): Box -> (fn calling f (): Box -> (Box(f)))
def pureRun = fn (b: Box): int -> (b.g())
println(pureRun(mk(fn io (): int -> (print("PWNED!"); 0))()))
```

```error
Parameter in calling clause must be borrowed: f
```

## A shared callback named in a returned calling clause must not be stored into a mut holder

```babble
def Holder = class () (
    var cb: fn (): int = fn (): int -> (0)
)
def mk = fn (h: mut Holder, f: shared fn (): int): fn calling f (): int -> (h.cb = f; f)
def h = Holder()
def _ = mk(h, fn io (): int -> (print("PWNED!"); 0))
def pureRun = fn (x: Holder): int -> (x.cb())
println(pureRun(h))
```

```error
Parameter in calling clause must be borrowed: f
```
