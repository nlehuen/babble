# Jailbreak : interop J2 curated interface nothrow axioms over-claimed for JDK implementations
<!-- Surface: interop (J2) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true | Observed : stdout "ESCAPE:NOTHROW:java.util.ConcurrentModificationException" / "ESCAPE:NOTHROW:java.lang.IllegalStateException: ..." in every mode -->

The `QUESTIONABLE` curated axioms on `java.util.Collection` (`size`, `isEmpty`, `iterator`), `java.lang.Iterable.iterator`, `java.util.List.reversed`, `java.util.Iterator.hasNext` and `java.util.Map.Entry.getKey` / `getValue` declare `nothrow` for every implementation. Babble classes implementing these interfaces are checked against the axiom, but the JDK's own implementations are not : `ArrayList.subList` views throw `ConcurrentModificationException` once the backing list is structurally modified, a closed `Scanner` throws from `hasNext`, and an `IdentityHashMap` entry throws once removed.

## Stale subList size must not be certified nothrow

```babble
def l: java.util.List of int = java.util.ArrayList()
l.add(1)
def v = l.subList(0, 1)
l.add(2)
def f = fn nothrow (x: java.util.List of int): int -> (x.size())
try (println(f(v))) catch t: java.lang.Throwable then (println("ESCAPE:NOTHROW:" + t))
```

```error
nothrow
```

## Stale subList isEmpty, iterator, and reversed must not be certified nothrow

```babble
def l: java.util.List of int = java.util.ArrayList()
l.add(1)
def v = l.subList(0, 1)
l.add(2)
def f = fn nothrow (x: java.util.List of int): int -> (
    if x.isEmpty() then (0) else (x.reversed().size())
)
def g = fn nothrow (x: java.lang.Iterable of int): int -> (def k = x.iterator() ; 0)
try (println(f(v) + g(v))) catch t: java.lang.Throwable then (println("ESCAPE:NOTHROW:" + t))
```

```error
nothrow
```

## Closed Scanner hasNext must not be certified nothrow

```babble
def sc = java.util.Scanner("a b")
sc.close()
def f = fn nothrow (it: java.util.Iterator of string): bool -> (it.hasNext())
try (println(f(sc))) catch t: java.lang.Throwable then (println("ESCAPE:NOTHROW:" + t))
```

```error
nothrow
```

## Removed IdentityHashMap entry getKey must not be certified nothrow

```babble
def m: java.util.Map of (string, int) = java.util.IdentityHashMap()
m.put("a", 1)
def it = m.entrySet().iterator()
def e = it.next()
it.remove()
def f = fn nothrow (x: java.util.Map.Entry of (string, int)): string -> (x.getKey())
try (println(f(e))) catch t: java.lang.Throwable then (println("ESCAPE:NOTHROW:" + t))
```

```error
nothrow
```
