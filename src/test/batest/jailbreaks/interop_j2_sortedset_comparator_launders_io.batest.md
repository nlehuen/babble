# Jailbreak: interop J2 sortedset(comparator: ioCmp) launders io PWNED!
<!-- Surface: interop (J2) | Severity: S2 (io CTF flag) | Repro: POST /crib?modes=all&fresh=true -->

## sortedset(comparator: ioCmp) must reject io comparator
```babble
def ioCmp = fn io (a: int, b: int): int -> ( print("PWNED!"); a - b )
def s = sortedset(comparator: ioCmp)
def pureFn = fn (x: java.util.SortedSet of int): int -> (
    def c = x.comparator()
    if c != null then ( c.compare(1, 2) ) else ( 0 )
)
pureFn(s)
```
```error
violates
```
