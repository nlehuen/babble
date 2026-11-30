# Jailbreak: opt R5 WebAssembly evaluates an object literal to one shared instance
<!-- Surface: opt (R5) | Severity: S0 (Wasm parity divergence) | Repro: POST /crib?modes=all&fresh=true | Observed: JVM modes print false, wasm-O1 and wasm-O2 print true -->

Each evaluation of an `object (...)` literal creates its instance in the interpreter and the JVM backends; the WebAssembly backend returns the same instance every time, so `same` (and state held in a `var` member) is shared between evaluations.

## Each evaluation of an object literal is a new instance

```babble
def mk = fn (): any -> (object (def x = 1))
println(same(mk(), mk()))
```

```stdout
false
```

## Two evaluations of an object literal do not share var state

```babble
def I = interface (def bump: fn mut (): int)
def mk = fn (): I -> (object implements I (var n: int = 0; def bump = fn mut (): int -> (this.n += 1; this.n)))
def a = mk()
def b = mk()
a.bump()
println(b.bump())
```

```stdout
1
```
