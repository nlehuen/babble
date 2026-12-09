# Jailbreak: opt R3 -O1 deletes a pure def that is read after an always-throwing def, failing HirVerifier

<!-- Surface: opt (R3) | Severity: S1 (O1 and wasm-O1 crash in HirVerifier "VarRead of undefined local a" for the direct form; O1, O2, wasm-O1 and wasm-O2 for the inlined form; interpret and O0 catch the ArithmeticException) | Repro: POST /crib?modes=all&fresh=true -->

Once SCCP folds `k // ZERO` into an unconditional throw, `def a = x + 1` is deleted as dead, while
the unreachable `b - a` that reads it is kept: the final HIR is `(def b (throw ...)) (- var(b)
var(a))` with no `def a`. Without verification the program still runs, since the read is never
reached.

## A pure def read after an always-throwing def stays defined at -O1

```babble
def ZERO = 0
def z = fn (x: int, k: int): int -> ( def a = x + 1; def b = k // ZERO; b - a )
def r = try ("" + z(1, 1)) catch e then (string(e))
assert(r == "java.lang.ArithmeticException: / by zero")
```

## An inlined call whose second argument always throws keeps its first argument defined

```babble
def ZERO = 0
def sub = fn (a: int, b: int): int -> ( b - a )
def z = fn (x: int, k: int): int -> ( sub(x + 1, k // ZERO) )
def r = try ("" + z(1, 1)) catch e then (string(e))
assert(r == "java.lang.ArithmeticException: / by zero")
```
