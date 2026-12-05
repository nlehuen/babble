# Capability collections, callbacks, and Java interop soundness (`BIP032` Round 24)

Adversarial soundness regressions from `BIP032` Round 24 covering SAM casts and constructors,
`array(from:)` and bulk collection copies (`addAll`, `putAll`, `toArray`, `Collections.*`),
mutating collection callbacks (`replaceAll`, `computeIfAbsent`, `merge`) and `getOrDefault`,
Java generic factories (`Optional.of`, `List.of`, `Collections.unmodifiableList`, `Arrays.asList`),
`Optional.orElse`, and Java instance field viewpoint adaptation.

```babble
;; babble preamble
def Box = class (var v: int) ()
```

## Explicit as SAM cast upgrades borrowed closure to mut unique and escapes borrowed parameter

```babble
def leak = fn (b: Box): mut shared java.util.function.IntSupplier -> (
    def f = fn volatile (): int -> (b.v)
    f as java.util.function.IntSupplier
)
def b = Box(42)
def sup = leak(b)
println("ESCAPE:" + sup.getAsInt())
```

```error
Cannot transfer mut borrowed to mut shared (return)
```

## Java SAM constructor upgrades borrowed closure to mut unique and escapes borrowed parameter

```babble
def leak = fn (b: Box): mut shared java.util.function.IntSupplier -> (
    def f = fn volatile (): int -> (b.v)
    java.util.function.IntSupplier(f)
)
def b = Box(42)
def sup = leak(b)
println("ESCAPE:" + sup.getAsInt())
```

```error
Cannot transfer mut borrowed to mut shared (return)
```

## array of Box (from: mutListOfMutBox) launders mut elements to const shared

```babble
def b = Box(1)
def s: mut shared Box = b
def xs = list of mut Box (s)
def arr = array of Box (from: xs)
def fb: shared Box = arr.get(0)
s.v = 99
println("ESCAPE:" + fb.v)
```

```error
Type error: expected const shared Box elements, got mut shared Box
```

## list.addAll and set.addAll copy mut shared elements into const shared collections

```babble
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
Type error: expected java.util.Collection(Box), got list(mut Box)
```

## map.putAll copies mut shared values into const shared map

```babble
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
Type error: expected map(string, Box), got map(string, mut Box)
```

## list.toArray copies mut shared elements into const shared array

```babble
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
Type error: expected array of mut Box?, got array of Box?
```

## Collections.fill, copy, and addAll store mut shared values into const shared lists

```babble
def b = Box(1)
def s: mut shared Box = b
def xs = list of Box (Box(0))
java.util.Collections.fill(xs, s)
def fb: shared Box = xs.get(0)
s.v = 99
println("ESCAPE:" + fb.v)
```

```error
Cannot pass mut shared value to const shared parameter
```

## list.replaceAll stores mut shared callback result into const shared list

```babble
def b = Box(1)
def s: mut shared Box = b
def xs = list of Box (Box(0))
xs.replaceAll(fn volatile (old: Box): mut shared Box -> (s))
def fb: shared Box = xs.get(0)
s.v = 99
println("ESCAPE:" + fb.v)
```

```error
Cannot store mut shared callback return value into const shared element
```

## map.computeIfAbsent stores mut shared callback result into const shared map

```babble
def b = Box(1)
def s: mut shared Box = b
def m = map of (string, Box) ()
m.computeIfAbsent("k", fn volatile (k: string): mut shared Box -> (s))
def fb: shared Box = m.get("k")!
s.v = 99
println("ESCAPE:" + fb.v)
```

```error
Cannot store mut shared callback return value into const shared element
```

## map.merge stores mut shared callback result into const shared map

```babble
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
Cannot store mut shared callback return value into const shared element
```

## map.getOrDefault launders mut shared default value into const shared return

```babble
def b = Box(1)
def s: mut shared Box = b
def m = map of (string, Box) ()
def fb: shared Box = m.getOrDefault("missing", s)
s.v = 99
println("ESCAPE:" + fb.v)
```

```error
Cannot transfer const borrowed to const shared (local fb)
```

## Java Optional.of launders mut shared Box into const shared Optional element

```babble
def b = Box(1)
def s: mut shared Box = b
def opt = java.util.Optional.of(s)
def fb: shared Box = opt.get()
s.v = 99
println("ESCAPE:" + fb.v)
```

```error
Cannot pass mut shared value to const shared parameter
```

## Java List.of and Collections.singletonList launder mut shared Box to const shared elements

```babble
def b = Box(1)
def s: mut shared Box = b
def xs = java.util.List.of(s)
def fb: shared Box = xs.get(0)
s.v = 99
println("ESCAPE:" + fb.v)
```

```error
Cannot pass mut shared value to const shared parameter
```

## Java Collections.unmodifiableList and List.copyOf launder mut list elements to const shared

```babble
def b = Box(1)
def s: mut shared Box = b
def xs = list of mut Box (s)
def uxs = java.util.Collections.unmodifiableList(xs)
def fb: shared Box = uxs.get(0)
s.v = 99
println("ESCAPE:" + fb.v)
```

```error
Cannot transfer mut shared to const shared (local fb)
```

## Reading public Java reference field on const shared Java object yields mut shared

```babble
def g = java.awt.GridBagConstraints()
def fg: shared java.awt.GridBagConstraints = freeze(move(g))
def ins: mut shared java.awt.Insets = fg.insets!
ins.top = 99
println("ESCAPE:" + fg.insets!.top)
```

```error
Cannot transfer const shared to mut shared (local ins)
```

## Collections.copy rejects copying list of mut Box into list of const Box

```babble
def b = Box(1)
def s: mut shared Box = b
def mutXs = list of mut Box (s)
def constXs = list of Box (Box(0))
java.util.Collections.copy(constXs, mutXs)
```

```error
Type error: expected list(borrowed Box)?, got list(mut Box)
```

## Collections.addAll rejects varargs mut shared element into const shared list

```babble
def b = Box(1)
def s: mut shared Box = b
def constXs = list of Box ()
def _ = java.util.Collections.addAll(constXs, s)
```

```error
Cannot pass mut shared value to const shared parameter
```

## Collections.replaceAll rejects mut shared element into const shared list

```babble
def b = Box(1)
def s: mut shared Box = b
def constXs = list of Box (Box(0))
def _ = java.util.Collections.replaceAll(constXs, Box(0), s)
```

```error
Cannot pass mut shared value to const shared parameter
```

## Arrays.asList preserves mut element capability of array of mut Box

```babble
def arr: shared array of mut Box = freeze(array of mut Box (from: list of mut Box (Box(1))))
def xs = java.util.Arrays.asList(arr)
def fb: mut shared Box = xs.get(0)
```

```error
Cannot transfer const shared to mut shared (local fb)
```

## Optional.orElse joins mut shared fallback with const shared element

```babble
def b = Box(1)
def s: mut shared Box = b
def opt: java.util.Optional of Box = java.util.Optional.empty()
def fb: shared Box = opt.orElse(s)
```

```error
Cannot transfer const borrowed to const shared (local fb)
```

## Unannotated callback returning mut shared into const list via replaceAll is rejected

```babble
def b = Box(1)
def s: mut shared Box = b
def xs = list of Box (Box(0))
xs.replaceAll(fn volatile (old: Box) -> (s))
```

```error
Cannot store mut shared callback return value into const shared element
```
