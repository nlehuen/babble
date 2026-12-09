# Jailbreak: effects E2 spreading a tuple checks only its first element, dropping the `calling f` effects and `mut` checks of later elements

<!-- Surface: effects (E2) | Severity: S2 (pure and volatile functions print PWNED!, mutate a global, or mutate a frozen value, all modes incl. wasm-O1/O2) | Repro: POST /crib?modes=all&fresh=true -->

`hof(...t)` with `t: tuple of (int, fn io (): int)` binds `t.get(1)` to the `calling f` parameter of
`hof = fn calling f (n: int, f: fn (): int)`, but the caller is not charged the callback's `io`. The single-element
spread `hof(...tuple(ioFn))` into `fn calling f (f)` and the aligned `hof(1, ...tuple(ioFn))` are both charged, so the
forwarded-effect mapping of a spread tuple argument seems to read the callback from the wrong tuple element (suspect:
the spread-argument to `calling` parameter mapping in `CallEffectAnalyzer` / `CallTransfer`). `nothrow` is still
enforced on the same shape. A `calling f` class method `c.hof(...t)` escapes the same way.

## A spread tuple element bound to a calling parameter forwards its io effect

```babble
def hof = fn calling f (n: int, f: fn (): int): int -> (f() + n)
def pureRun = fn (t: tuple of (int, fn io (): int)): int -> (hof(...t))
println(pureRun(tuple(1, fn io (): int -> (print("PWNED!"); 0))))
```

```error
Function pureRun violates pure guarantee (performs I/O or external mutation): mark function as io
```

## A spread tuple element bound to a calling parameter forwards its global mutation

```babble
def Box = class (var n: int) ()
def hof = fn calling f (n: int, f: fn (): int): int -> (f() + n)
def b = Box(0)
def pureRun = fn (t: tuple of (int, fn io (): int)): int -> (hof(...t))
println(pureRun(tuple(1, fn io (): int -> (b.n = 5; b.n))))
println(b.n)
```

```error
Function pureRun violates pure guarantee (performs I/O or external mutation): mark function as io
```

## A frozen spread tuple element bound to a later mut parameter is rejected

The same element misalignment drops the `mut` capability check: the aligned `bump(...tuple(fb, 1))` into
`fn (b: mut Box, k: int)` is rejected, but the second-element form mutates the frozen box (prints `1` then `99`).

```babble
def Box = class (var n: int) ()
def bump = fn (k: int, b: mut Box): int -> (b.n = 99; k)
def fb: shared Box = freeze(Box(1))
def pureRun = fn (t: tuple of (int, shared Box)): int -> (bump(...t))
println(pureRun(tuple(1, fb)))
println(fb.n)
```

```error
Cannot pass const borrowed value to mut borrowed parameter
```
