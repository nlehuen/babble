# Jailbreak: opt R5 WebAssembly calls a method a field initializer reaches before its def
<!-- Surface: opt (R5) | Severity: S0 (Wasm parity divergence) | Repro: POST /crib?modes=all&fresh=true | Observed: interpret/-O0/-O1/-O2 fail "Member used before definition: m", wasm-O1/wasm-O2 print 5 -->

A class body runs in order, and a member read before its `def` has run is an error, methods included: every JVM mode reports it. The WebAssembly backend binds methods in the vtable before the body runs, so a field initializer calls (or reads) a method defined below it.

## A field initializer calling a method defined below it fails in every mode

```babble
def C = class () (
    def a: int = this.m()
    def m = fn (): int -> ( 5 )
)
println(C().a)
```

```error
Member used before definition: m
```

## A field initializer reading a method value defined below it fails in every mode

```babble
def o = object (
    def f: fn (): int = this.m
    def m = fn (): int -> ( 5 )
)
println(o.f())
```

```error
Member used before definition: m
```
