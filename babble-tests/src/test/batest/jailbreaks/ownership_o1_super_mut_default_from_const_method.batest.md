# Jailbreak: ownership O1 super call to a mut interface default from a non-mut method mutates a frozen receiver

<!-- Surface: ownership (O1) | Severity: S2 (frozen object mutated, all 6 modes) | Repro: POST /crib?modes=all&fresh=true -->

A non-`mut` method sees `this` as `const borrowed`, so `this.bump()` on a `mut` method is
rejected. Calling a `mut` interface default through `super.poke()` is not checked against the
receiver capability: the default runs with a `mut` `this` and mutates a `freeze`d object.

## Non-mut method calling a mut default through super is rejected

```babble
def I = interface (
    def bump: fn mut (): int
    def poke = fn mut (): int -> ( this.bump() )
)
def C = class (var v: int) implements I (
    def bump = fn mut (): int -> ( this.v += 1; this.v )
    def peek = fn (): int -> ( super.poke() )
)
def f: shared C = freeze(C(1))
def _ = f.peek()
println(f.v)
```

```error
Cannot call mut method on const borrowed value
```

## Non-mut override calling the mut default it replaces through super is rejected

```babble
def I = interface (
    def bump: fn mut (): int
    def poke = fn mut (): int -> ( this.bump() )
)
def C = class (var v: int) implements I (
    def bump = fn mut (): int -> ( this.v += 1; this.v )
    def poke = fn (): int -> ( super.poke() )
)
def f: shared C = freeze(C(1))
def _ = f.poke()
println(f.v)
```

```error
Cannot call mut method on const borrowed value
```
