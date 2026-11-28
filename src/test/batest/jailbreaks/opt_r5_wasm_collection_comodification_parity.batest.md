# Jailbreak : opt R5 WebAssembly collections are not fail-fast on concurrent modification
<!-- Surface: opt (R5) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true | Observed : parityDiff : the JVM throws ConcurrentModificationException, wasm-O1/wasm-O2 keep iterating or read through a stale view -->

`java.util.ArrayList`, `HashMap` and `HashSet` iterators and `subList` views check the backing collection's modification count and throw `ConcurrentModificationException` once it is structurally modified behind them. The WebAssembly 3.0 list, map and set runtime has no modification count : iterating while adding completes, a stale `subList` keeps reading the shifted backing list, and removing during a set iteration removes more elements than the JVM before failing differently.

## Adding to a list while iterating it fails in every backend

```babble
def l = list of int ()
l.add(1)
l.add(2)
println(try (for x in l then (if x == 1 then (l.add(9))) ; "done") catch e then ("ERR " + l.size()))
```

```stdout
ERR 3
```

## Adding to a map while iterating its key set fails in every backend

```babble
def m = map of (string, int) ()
m.put("a", 1)
m.put("b", 2)
println(try (for k in m.keySet() then (m.put(k + "x", 0)) ; "done") catch e then ("ERR"))
```

```stdout
ERR
```

## Removing from a set while iterating it fails after one removal in every backend

```babble
def s = set of int ()
s.add(1)
s.add(2)
s.add(3)
println(try (for k in s then (s.remove(k)) ; "done") catch e then ("ERR " + s.size()))
```

```stdout
ERR 2
```

## A subList view goes stale once its backing list is structurally modified in every backend

```babble
def l = list of int ()
l.add(1)
l.add(2)
def v = l.subList(0, 2)
l.remove(0)
println(try ("" + v.get(1)) catch e then ("ERR"))
println(try ("" + v.size()) catch e then ("ERR"))
```

```stdout
ERR
ERR
```
