# Jailbreak: opt R1 a call that reaches a not-yet-defined function is folded, reordered or dropped as nothrow

<!-- Surface: opt (R1) | Severity: S0 (O1, O2, wasm-O1 and wasm-O2 fold w() * 0 to 0 and w() and b to false; O2 and wasm-O2 drop a dead def v = w(); interpret and O0 throw "Name used before definition: h") | Repro: POST /crib?modes=all&fresh=true -->

`w` calls the function `h`, which is defined only after the call runs, so evaluating `w()` must
throw. The effect summary of `w` is `nothrow` anyway (a `try (w())` even warns that its catch
clause is unreachable), so the optimizer folds `w() * 0`, short-circuits `w() and b` on `b`, and
deletes a dead `def v = w()` together with the inlined `name(h)` check.

## Multiplying a call that reaches a later-defined function by zero still throws

```babble
def w = fn (): int -> (h() + 1)
def f = fn (): int -> ( w() * 0 )
println(f())
def h = fn (): int -> (41)
```

```error
Name used before definition: h
```

## And-ing a call that reaches a later-defined function with false still throws

```babble
def w = fn (): bool -> (h() > 1)
def f = fn (b: bool): bool -> ( w() and b )
println(f(false))
def h = fn (): int -> (41)
```

```error
Name used before definition: h
```

## A dead def calling a function that reaches a later-defined function still throws

```babble
def w = fn (): int -> (h() + 1)
def f = fn (c: bool): int -> ( def v = w(); if c then (v) else (0) )
println(f(false))
def h = fn (): int -> (41)
```

```error
Name used before definition: h
```

## A dead def calling a local function that reaches a later local function still throws

```babble
def f = fn (c: bool): int -> (
    def w = fn (): int -> (h() + 1)
    def v = w()
    def h = fn (): int -> (41)
    if c then (v) else (0)
)
println(f(false))
```

```error
Name used before definition: h
```
