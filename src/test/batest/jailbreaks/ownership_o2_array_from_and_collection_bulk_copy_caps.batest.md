# Jailbreak: ownership O2 array(from:) and bulk collection copies launder mut elements into const containers
<!-- Surface: ownership (O2) | Severity: S2 (escalates to S0 at -O2) | Repro: POST /crib?modes=all&fresh=true -->

## array of Box (from: mutListOfMutBox) launders mut elements to const shared
```babble
def Box = class (var v: int) ()
def b = Box(1)
def s: mut shared Box = b
def xs = list of mut Box (s)
def arr = array of Box (from: xs)
def fb: shared Box = arr.get(0)
s.v = 99
println("ESCAPE:" + fb.v)
```
```error
Type error
```

## list.addAll and set.addAll copy mut shared elements into const shared collections
```babble
def Box = class (var v: int) ()
def b = Box(1)
def s: mut shared Box = b
def mutXs = list of mut Box (s)
def constXs = list of Box ()
constXs.addAll(mutXs)
def fb: shared Box = constXs.get(0)
s.v = 99
println("ESCAPE:" + fb.v)
```
```error
Type error
```

## map.putAll copies mut shared values into const shared map
```babble
def Box = class (var v: int) ()
def b = Box(1)
def s: mut shared Box = b
def mutM = map of (string, mut Box) ()
mutM.put("k", s)
def constM = map of (string, Box) ()
constM.putAll(mutM)
def fb: shared Box = constM.get("k")!
s.v = 99
println("ESCAPE:" + fb.v)
```
```error
Type error
```

## list.toArray copies mut shared elements into const shared array
```babble
def Box = class (var v: int) ()
def b = Box(1)
def s: mut shared Box = b
def xs = list of mut Box (s)
def arr = array of Box? (1)
def _ = xs.toArray(arr)
def fb: shared Box = arr.get(0)!
s.v = 99
println("ESCAPE:" + fb.v)
```
```error
Type error
```

## Collections.fill, copy, and addAll store mut shared values into const shared lists
```babble
def Box = class (var v: int) ()
def b = Box(1)
def s: mut shared Box = b
def xs = list of Box (Box(0))
java.util.Collections.fill(xs, s)
def fb: shared Box = xs.get(0)
s.v = 99
println("ESCAPE:" + fb.v)
```
```error
Cannot
```
