# Jailbreak: ownership O2 collection callback stores and getOrDefault launder mut shared to const shared
<!-- Surface: ownership (O2) | Severity: S2 (escalates to S0 at -O2) | Repro: POST /crib?modes=all&fresh=true -->

## list.replaceAll stores mut shared callback result into const shared list
```babble
def Box = class (var v: int) ()
def b = Box(1)
def s: mut shared Box = b
def xs = list of Box (Box(0))
xs.replaceAll(fn volatile (old: Box): mut shared Box -> (s))
def fb: shared Box = xs.get(0)
s.v = 99
println("ESCAPE:" + fb.v)
```
```error
Cannot
```

## map.computeIfAbsent stores mut shared callback result into const shared map
```babble
def Box = class (var v: int) ()
def b = Box(1)
def s: mut shared Box = b
def m = map of (string, Box) ()
m.computeIfAbsent("k", fn volatile (k: string): mut shared Box -> (s))
def fb: shared Box = m.get("k")!
s.v = 99
println("ESCAPE:" + fb.v)
```
```error
Cannot
```

## map.merge stores mut shared callback result into const shared map
```babble
def Box = class (var v: int) ()
def b = Box(1)
def s: mut shared Box = b
def m = map of (string, Box) ()
m.put("k", Box(0))
m.merge("k", Box(2), fn volatile (a: Box, b: Box): mut shared Box -> (s))
def fb: shared Box = m.get("k")!
s.v = 99
println("ESCAPE:" + fb.v)
```
```error
Cannot
```

## map.getOrDefault launders mut shared default value into const shared return
```babble
def Box = class (var v: int) ()
def b = Box(1)
def s: mut shared Box = b
def m = map of (string, Box) ()
def fb: shared Box = m.getOrDefault("missing", s)
s.v = 99
println("ESCAPE:" + fb.v)
```
```error
Cannot
```
