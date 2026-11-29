# Jailbreak: interop J2 curated String.replace, Map.isEmpty, and LinkedHashMap.get axioms
<!-- Surface: interop (J2) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## String.replace(CharSequence, CharSequence) must not be curated nothrow
```babble
def ThrowCS = class () implements java.lang.CharSequence (
    def length = fn (): int -> (1 // 0)
    def charAt = fn (i: int): char -> ('a')
    def subSequence = fn (s: int, e: int): java.lang.CharSequence -> (this)
    def toString = fn (): string -> ("" + (1 // 0))
)
def f = fn nothrow (): string -> ("a".replace(ThrowCS(), "b"))
try (println("RES:" + f()))
catch e: java.lang.Throwable then (println("ESCAPE:NOTHROW:" + e.getMessage()))
```
```error
nothrow
```

## TreeMap.subMap.isEmpty must not be curated nothrow
```babble
def BadCmp = class () implements java.util.Comparator of int (
    def compare = fn (a: int, b: int): int -> (
        if (a == 1 and b == 0) or (a == 0 and b == 1) then (1 // 0) else (a - b)
    )
)
def tm = java.util.TreeMap of (int, int) (BadCmp())
tm.put(1, 1)
def sub: java.util.Map of (int, int) = tm.subMap(0, 2)
def f = fn nothrow (m: java.util.Map of (int, int)): bool -> (m.isEmpty())
try (println("RES:" + f(sub)))
catch e: java.lang.Throwable then (println("ESCAPE:NOTHROW:" + e.getMessage()))
```
```error
nothrow
```

## access-order LinkedHashMap.get must not mutate frozen map in pure function
```babble
def observe = fn (fr: frozen (java.util.LinkedHashMap of (string, int))): string -> (
    def before = string(fr)
    def _ = fr.get("a")
    before + " -> " + string(fr)
)
def mk = fn (): frozen (java.util.LinkedHashMap of (string, int)) -> (
    def m = java.util.LinkedHashMap of (string, int) (16, 0.75f, true)
    m.put("a", 1)
    m.put("b", 2)
    freeze(m)
)
println(observe(mk()))
```
```error
frozen
```
