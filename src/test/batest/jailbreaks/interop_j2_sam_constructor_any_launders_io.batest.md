# Jailbreak: interop J2 functional-interface SAM constructor via any launders io PWNED!
<!-- Surface: interop (J2) | Severity: S2 (io CTF flag) | Repro: POST /crib?modes=all&fresh=true -->

## java.util.Comparator(any) must not launder io callback into pure compare
```babble
def boom: any = fn io (a: any?, b: any?): int -> ( print("PWNED!"); 0 )
def c = java.util.Comparator(boom)
def pureFn = fn (cmp: java.util.Comparator of any?): int -> ( cmp.compare(1, 2) )
pureFn(c)
```
```error
Type error
```
