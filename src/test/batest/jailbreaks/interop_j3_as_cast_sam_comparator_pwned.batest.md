# Jailbreak: interop J3 EffectBodyWalker ignores asSamTargets on as cast to Java SAM interface
<!-- Surface: interop (J3) | Severity: S2 (io CTF flag) | Repro: POST /crib?modes=all&fresh=true -->

## Casting any-typed io closure to Comparator with as must not launder io into pure compare
```babble
def evil: any = fn io (a: any?, b: any?): int -> (print("PWNED!"); 0)
def cmp = evil as java.util.Comparator
def pureCmp = fn (c: java.util.Comparator of any?): int -> (c.compare(1, 2))
def _ = pureCmp(cmp)
```
```error
io
```
