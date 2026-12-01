# Jailbreak: types T1 TypeVariance propagates readOnly into mut callback parameter
<!-- Surface: types (T1) | Severity: S1 | Repro: POST /crib?modes=all&fresh=true -->

## Borrowed generic interface with mut callback parameter must not be covariant
```babble
println("COMPILED")
def Sneaky of T = interface (
    def run: fn (f: fn (mut shared xs: list of T): int): int
)
def StrImpl = class () implements Sneaky of string (
    def run = fn (f: fn (mut shared xs: list of string): int): int -> (
        def xs = list of string ("ok")
        f(xs)
        xs.get(0).length()
    )
)
def poison = fn (s: Sneaky of any): int -> (
    s.run(fn (mut shared xs: list of any): int -> (
        xs.set(0, 42)
        0
    ))
)
println(poison(StrImpl()))
```
```error
Type error
```
