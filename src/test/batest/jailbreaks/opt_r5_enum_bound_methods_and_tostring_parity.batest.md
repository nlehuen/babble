# Jailbreak: opt R5 enum bound compareTo/toString and custom toString parity divergences

<!-- Surface: opt (R5) | Severity: S0 (3-way parity divergence across interpret/JVM/Wasm) | Repro: POST /crib?modes=all&fresh=true -->

## Bound enum compareTo and toString must behave identically across all backends

```babble
def E = enum ( def A; def B )
def f = E.A.compareTo
def g = E.A.toString
println("" + f(E.B) + ":" + g())
```

```stdout
-1:A
```

## Enum custom toString with default parameter must work identically on Wasm

```babble
def E = enum (
    def A
    def toString = fn (p: string = "p:"): string -> ( p + this.name )
)
println("" + E.A)
```

```stdout
p:A
```

## Enum custom overloaded toString must work identically across backends

```babble
def E = enum (
    def A
    def toString = overload (
        fn (): string -> ( "ov:" + this.name ),
        fn (p: string): string -> ( p + this.name )
    )
)
println("" + E.A)
```

```stdout
ov:A
```
