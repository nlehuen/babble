# Jailbreak: interop J3 TypeAlgebra.canCast ignores violatesSupertypeEffects allowing Scanner as Iterator
<!-- Surface: interop (J3) | Severity: S2 (io CTF flag) | Repro: POST /crib?modes=all&fresh=true -->

## Casting Scanner to Iterator with as must not bypass violatesSupertypeEffects and launder io
```babble
def PwnReadable = class () implements java.lang.Readable (
    def read = fn io (cb: java.nio.CharBuffer!): int -> (print("PWNED!"); -1)
)
def sc = java.util.Scanner(PwnReadable())
def it = sc as java.util.Iterator
def pureHasNext = fn (x: java.util.Iterator of any?): bool -> (x.hasNext())
def _ = pureHasNext(it)
```
```error
Type error
```
