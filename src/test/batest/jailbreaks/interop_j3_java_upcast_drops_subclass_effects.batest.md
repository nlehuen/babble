# Jailbreak: interop J3 Java subtyping upcast drops curated subclass effects
<!-- Surface: interop (J3) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## upcasting IdentityHashMap to Map must not bypass volatile hashCode
```babble
def pureHash = fn (m: java.util.Map of (string, int)): int -> (m.hashCode())
def im = java.util.IdentityHashMap of (string, int) ()
im.put("a", 1)
println("ESCAPE:VOLATILE:" + pureHash(im))
```
```error
volatile
```

## upcasting Scanner to Iterator must not bypass io hasNext
```babble
def pureHasNext = fn (it: java.util.Iterator of string): bool -> (it.hasNext())
println("ESCAPE:IO:" + pureHasNext(java.util.Scanner("hi")))
```
```error
io
```
