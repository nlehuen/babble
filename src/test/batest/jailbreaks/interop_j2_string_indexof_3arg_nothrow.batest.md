# Jailbreak: interop J2 String.indexOf 3-arg JDK 21 overload throws in nothrow
<!-- Surface: interop (J2) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## String.indexOf 3-arg range overload must not be curated nothrow
```babble
def f = fn nothrow (): int -> ("abc".indexOf("a", -1, 2))
try (println("RES:" + f()))
catch t: java.lang.Throwable then (println("ESCAPE:NOTHROW:" + t.getClass().getSimpleName()))
```
```error
nothrow
```
