# Jailbreak: interop J2 String.replace curated pure invokes volatile CharSequence.toString
<!-- Surface: interop (J2) | Severity: S2 | Repro: POST /crib?modes=interpret,O0,O1,O2&fresh=true -->

## String.replace with volatile CharSequence must require volatile
```babble
def VolCS = class () implements java.lang.CharSequence (
    def length = fn (): int -> (1)
    def charAt = fn (i: int): char -> ('a')
    def subSequence = fn (s: int, e: int): java.lang.CharSequence -> (this)
    def toString = fn volatile (): string -> ("" + java.lang.Object().hashCode())
)
def det = fn (): string -> ("a".replace("a", VolCS()))
println("eq=" + (det() == det()))
```
```error
volatile
```
