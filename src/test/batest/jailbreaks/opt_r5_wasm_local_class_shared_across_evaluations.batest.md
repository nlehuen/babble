# Jailbreak: opt R5 WebAssembly shares one class value between evaluations of a class expression
<!-- Surface: opt (R5) | Severity: S0 (Wasm parity divergence) | Repro: POST /crib?modes=all&fresh=true | Observed: JVM modes print 1 1 / false / false; wasm-O1 and wasm-O2 print 1 2 / true / true -->

A class is an expression: every evaluation of a `class` or `record` expression creates a new class value, with its own statics, in the interpreter and the JVM backends (as every evaluation of an `object` literal creates a new instance). The WebAssembly backend keeps one class value for the expression, so two evaluations share their statics, and their classes and records compare equal.

## Each evaluation of a local class has its own statics

```babble
def mk = fn io (): any -> (
    def L = class () ()
    static (
        private var n: int = 0
        def bump = fn io (): int -> ( this.n += 1; this.n )
    )
    L.bump()
)
println(mk())
println(mk())
```

```stdout
1
1
```

## Two evaluations of a class expression are different classes

```babble
def mkC = fn (): any -> ( def L = class () (); L )
println(mkC() == mkC())
def mk = fn (k: int): any -> ( def R = record (v: int) (); R(k) )
println(mk(1) == mk(1))
```

```stdout
false
false
```

## Each evaluation of an object literal or interface expression is a different class value

```babble
def mkO = fn (): any -> ( object ( def x = 1 ) )
println(classof(mkO()) == classof(mkO()))
def mkI = fn (): any -> ( def I = interface ( def m: fn (): int ); I )
println(mkI() == mkI())
```

```stdout
false
false
```
