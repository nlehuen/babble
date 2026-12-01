# Jailbreak: interop J1 TreeMap.firstEntry certified fresh without receiver taint yields unique alias
<!-- Surface: interop (J1) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## TreeMap.firstEntry must not yield a unique freezable entry aliasing live mutable values
```babble
def Box = class (var v: int) ()
def b = Box(1)
def tm = java.util.TreeMap of (string, Box) ()
tm.put("k", b)
def fe = freeze(tm.firstEntry()!)
b.v = 99
println(fe.getValue().v)
```
```error
unique
```
