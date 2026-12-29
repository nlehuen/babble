# Capability collections, callbacks, and Java interop soundness (`BIP032` Round 24)

Adversarial soundness regressions from `BIP032` Round 24 covering SAM casts and constructors,
`array(from:)` and bulk collection copies (`addAll`, `putAll`, `toArray`, `Collections.*`),
mutating collection callbacks (`replaceAll`, `computeIfAbsent`, `merge`) and `getOrDefault`,
Java generic factories (`Optional.of`, `List.of`, `Collections.unmodifiableList`, `Arrays.asList`),
`Optional.orElse`, and Java instance field viewpoint adaptation.

```babble
# babble preamble
def Box = class (var v: int)
```

```skip
babblebabble: uses Java classes; accepts an invalid program; reports a different diagnostic
interpreter-lean: expects a front-end error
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

```diagnostic
error[E0306]: Cannot transfer mut borrowed to mut shared (return)
  --> <input>:2:70
   |
 2 | | def leak = fn (b: Box): mut shared java.util.function.IntSupplier -> (
 3 | |     def f = fn volatile (): int -> (b.v)
 4 | |     f as java.util.function.IntSupplier
 5 | | )
   | |^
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

```diagnostic
error[E0306]: Cannot transfer mut borrowed to mut shared (return)
  --> <input>:2:70
   |
 2 | | def leak = fn (b: Box): mut shared java.util.function.IntSupplier -> (
 3 | |     def f = fn volatile (): int -> (b.v)
 4 | |     java.util.function.IntSupplier(f)
 5 | | )
   | |^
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

```diagnostic
error[E0311]: Type error: expected const shared Box elements, got mut shared Box
  --> <input>:5:31
   |
 5 | def arr = array of Box (from: xs)
   |                               ^^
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

```diagnostic
error[E0312]: Type error: expected java.util.Collection(shared Box), got list(mut Box)
  --> <input>:6:16
   |
 6 | constXs.addAll(mutXs)
   |                ^^^^^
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

```diagnostic
error[E0312]: Type error: expected map(string, shared Box), got map(string, mut Box)
  --> <input>:7:15
   |
 7 | constM.putAll(mutM)
   |               ^^^^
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

```diagnostic
error[E0220]: Cannot pass array of (Box?, 1) to a Java parameter that stores elements unchecked
  --> <input>:6:20
   |
 6 | def _ = xs.toArray(arr)
   |                    ^^^

error[E0312]: Type error: expected array of mut Box?, got array of (shared Box?, 1)
  --> <input>:6:20
   |
 6 | def _ = xs.toArray(arr)
   |                    ^^^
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

```diagnostic
error[E0312]: Cannot pass mut shared value to const shared parameter
  --> <input>:5:32
   |
 5 | java.util.Collections.fill(xs, s)
   |                                ^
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

```diagnostic
error[E0312]: Cannot store mut shared callback return value into const shared element
  --> <input>:5:15
   |
 5 | xs.replaceAll(fn volatile (old: Box): mut shared Box -> (s))
   |               ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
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

```diagnostic
error[E0312]: Cannot store mut shared callback return value into const shared element
  --> <input>:5:24
   |
 5 | m.computeIfAbsent("k", fn volatile (k: string): mut shared Box -> (s))
   |                        ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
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

```diagnostic
error[E0312]: Cannot store mut shared callback return value into const shared element
  --> <input>:6:22
   |
 6 | m.merge("k", Box(2), fn volatile (a: Box, b: Box): mut shared Box -> (s))
   |                      ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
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

```diagnostic
error[E0306]: Cannot transfer const borrowed to const shared (local fb)
  --> <input>:5:1
   |
 5 | def fb: shared Box = m.getOrDefault("missing", s)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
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

```diagnostic
error[E0312]: Cannot pass mut shared value to const shared parameter
  --> <input>:4:33
   |
 4 | def opt = java.util.Optional.of(s)
   |                                 ^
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

```diagnostic
error[E0312]: Cannot pass mut shared value to const shared parameter
  --> <input>:4:28
   |
 4 | def xs = java.util.List.of(s)
   |                            ^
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

```diagnostic
error[E0312]: Cannot transfer mut shared to const shared (local fb)
  --> <input>:6:1
   |
 6 | def fb: shared Box = uxs.get(0)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Reading public Java reference field on const shared Java object yields mut shared

```babble
def g = java.awt.GridBagConstraints()
def fg: shared java.awt.GridBagConstraints = freeze(g)
def ins: mut shared java.awt.Insets = fg.insets!
ins.top = 99
println("ESCAPE:" + fg.insets!.top)
```

```diagnostic
error[E0312]: Cannot transfer const shared to mut shared (local ins)
  --> <input>:4:1
   |
 4 | def ins: mut shared java.awt.Insets = fg.insets!
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Collections.copy rejects copying list of mut Box into list of const Box

```babble
def b = Box(1)
def s: mut shared Box = b
def mutXs = list of mut Box (s)
def constXs = list of Box (Box(0))
java.util.Collections.copy(constXs, mutXs)
```

```diagnostic
error[E0306]: Type error: expected list(borrowed Box)?, got list(mut Box)
  --> <input>:6:37
   |
 6 | java.util.Collections.copy(constXs, mutXs)
   |                                     ^^^^^
```

## Collections.addAll rejects varargs mut shared element into const shared list

```babble
def b = Box(1)
def s: mut shared Box = b
def constXs = list of Box ()
def _ = java.util.Collections.addAll(constXs, s)
```

```diagnostic
error[E0312]: Cannot pass mut shared value to const shared parameter
  --> <input>:5:47
   |
 5 | def _ = java.util.Collections.addAll(constXs, s)
   |                                               ^
```

## Collections.replaceAll rejects mut shared element into const shared list

```babble
def b = Box(1)
def s: mut shared Box = b
def constXs = list of Box (Box(0))
def _ = java.util.Collections.replaceAll(constXs, Box(0), s)
```

```diagnostic
error[E0312]: Cannot pass mut shared value to const shared parameter
  --> <input>:5:59
   |
 5 | def _ = java.util.Collections.replaceAll(constXs, Box(0), s)
   |                                                           ^
```

## Arrays.asList preserves mut element capability of array of mut Box

```babble
def arr: shared array of mut Box = freeze(array of mut Box (from: list of mut Box (Box(1))))
def xs = java.util.Arrays.asList(arr)
def fb: mut shared Box = xs.get(0)
```

```diagnostic
error[E0312]: Cannot transfer const shared to mut shared (local fb)
  --> <input>:4:1
   |
 4 | def fb: mut shared Box = xs.get(0)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0303]: Type error: expected Box, got array of mut Box
  --> <input>:4:26
   |
 4 | def fb: mut shared Box = xs.get(0)
   |                          ^^^^^^^^^
```

## Optional.orElse joins mut shared fallback with const shared element

```babble
def b = Box(1)
def s: mut shared Box = b
def opt: java.util.Optional of Box = java.util.Optional.empty()
def fb: shared Box = opt.orElse(s)
```

```diagnostic
error[E0306]: Cannot transfer const borrowed to const shared (local fb)
  --> <input>:5:1
   |
 5 | def fb: shared Box = opt.orElse(s)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Unannotated callback returning mut shared into const list via replaceAll is rejected

```babble
def b = Box(1)
def s: mut shared Box = b
def xs = list of Box (Box(0))
xs.replaceAll(fn volatile (old: Box) -> (s))
```

```diagnostic
error[E0312]: Cannot store mut shared callback return value into const shared element
  --> <input>:5:15
   |
 5 | xs.replaceAll(fn volatile (old: Box) -> (s))
   |               ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Arrays.asList must not yield a mutable wrapper over a frozen array

```babble
def a: shared array of string = freeze(array.of("hello"))
def xs = java.util.Arrays.asList(a)
xs.set(0, "MUTATED")
println(a.get(0))
```

```diagnostic
error[E0312]: Cannot call mut method set on const shared value
  --> <input>:4:1
   |
 4 | xs.set(0, "MUTATED")
   | ^^^^^^^^^^^^^^^^^^^^
```

## Collections.synchronizedList must not yield a mutable wrapper over a frozen list

```babble
def fl: shared list of int = freeze(list of int (1, 2))
def sl = java.util.Collections.synchronizedList(fl)
sl.add(3)
println(fl.size())
```

```diagnostic
error[E0312]: Cannot call mut method add on const shared value
  --> <input>:4:1
   |
 4 | sl.add(3)
   | ^^^^^^^^^
```

## Frozen map entry from entrySet().iterator().next() must not allow setValue

```babble
def fm: shared map of (string, int) = freeze(map(entry("a", 1)))
def e = fm.entrySet().iterator().next()
e.setValue(999)
println(fm.get("a"))
```

```diagnostic
error[E0312]: Cannot call mut method setValue on const shared value
  --> <input>:4:1
   |
 4 | e.setValue(999)
   | ^^^^^^^^^^^^^^^
```

## Frozen list of mut Box must not yield mutable elements via iterator().next()

```babble
def fl: shared list of (mut Box) = freeze(list of (mut Box) (Box(1)))
def b = fl.iterator().next()
b.v = 999
println(fl.get(0).v)
```

```diagnostic
error[E0313]: Cannot assign to field .v through const shared reference
  --> <input>:4:1
   |
 4 | b.v = 999
   | ^^^^^^^^^
```

## Returning listIterator from helper must not allow mutating frozen list

```babble
def getIter = fn (xs: shared list of int): mut borrowed java.util.ListIterator of int -> (xs.listIterator())
def fl: shared list of int = freeze(list of int (1, 2))
def it = getIter(fl)
it.add(99)
println(fl.size())
```

```diagnostic
error[E0312]: Cannot call mut method it.add on iterator over const shared value
  --> <input>:5:1
   |
 5 | it.add(99)
   | ^^^^^^^^^^
```

## Bound listIterator().add passed to calling f must not mutate frozen list

```babble
def run = fn calling f (f: fn (int): null) -> (f(999))
def fl: shared list of int = freeze(list of int (1, 2))
def it = fl.listIterator()
run(it.add)
println(fl.size())
```

```diagnostic
error[E0312]: Cannot call mut method on const shared value
  --> <input>:5:1
   |
 5 | run(it.add)
   | ^^^^^^^^^^^
```

## For-loop element capability must respect iterator().next() return capability

```babble
def FIter of T = class (def fb: shared Box, def d: T) (
    def iterator = fn () -> (
        def s = this.fb
        (class () (
            var d = false
            def hasNext = fn (): bool -> (not this.d)
            def next = fn mut (): shared Box -> (this.d = true; s)
        ))()
    )
)
def f: shared Box = freeze(Box(1))
for x in FIter of (mut shared Box) (f, Box(2)) do (x.v = 999)
```

```diagnostic
error[E0313]: Cannot assign to field .v through const shared reference
  --> <input>:13:52
   |
13 | for x in FIter of (mut shared Box) (f, Box(2)) do (x.v = 999)
   |                                                    ^^^^^^^^^
```

## List.addAll of a freeze()d list into a mut list of mut Box is rejected (BIP032 round 28)

```babble
def xs = freeze(list of (mut shared Box) (Box(1)))
def ys = list of (mut shared Box) ()
ys.addAll(xs)
ys.get(0).v = 99
assert(xs.get(0).v == 1)
```

```diagnostic
error[E0312]: Cannot copy the elements of a const unique container into a container of mut elements
  --> <input>:4:11
   |
 4 | ys.addAll(xs)
   |           ^^
```

## Spreading a freeze()d list into Collections.addAll of a mut list of mut Box is rejected (BIP032 round 28)

```babble
def xs = freeze(list of (mut shared Box) (Box(1)))
def ys = list of (mut shared Box) ()
java.util.Collections.addAll(ys, ...xs)
ys.get(0).v = 99
assert(xs.get(0).v == 1)
```

```diagnostic
error[E0222]: Cannot pass const shared spread elements to mut shared parameter
  --> <input>:4:37
   |
 4 | java.util.Collections.addAll(ys, ...xs)
   |                                     ^^
```

## AtomicReference of mut shared Box constructor rejects a const shared Box (BIP032 round 28)

```babble
def f: shared Box = freeze(Box(1))
def r = java.util.concurrent.atomic.AtomicReference of (mut shared Box) (f)
r.get()!.v = 99
assert(f.v == 1)
```

```diagnostic
error[E0312]: Cannot pass const shared value to mut shared parameter
  --> <input>:3:74
   |
 3 | def r = java.util.concurrent.atomic.AtomicReference of (mut shared Box) (f)
   |                                                                          ^
```

## SimpleEntry of mut shared Box constructor rejects a const shared Box (BIP032 round 28)

```babble
def f: shared Box = freeze(Box(1))
def e = java.util.AbstractMap.SimpleEntry of (string, mut shared Box) ("a", f)
e.getValue().v = 99
assert(f.v == 1)
```

```diagnostic
error[E0312]: Cannot pass const shared value to mut shared parameter
  --> <input>:3:77
   |
 3 | def e = java.util.AbstractMap.SimpleEntry of (string, mut shared Box) ("a", f)
   |                                                                             ^
```

## Objects.requireNonNull keeps the const shared capability of its argument (BIP032 round 28)

```babble
def f: shared Box = freeze(Box(1))
java.util.Objects.requireNonNull(f)!.v = 99
assert(f.v == 1)
```

```diagnostic
error[E0313]: Cannot assign to field .v through const shared reference
  --> <input>:3:1
   |
 3 | java.util.Objects.requireNonNull(f)!.v = 99
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Parallel branches cannot mutate a const shared value through Objects.requireNonNull (BIP032 round 28)

```babble
def f: shared Box = freeze(Box(0))
parallel (
    def a = (java.util.Objects.requireNonNull(f)!.v += 1; 1)
    def c = (java.util.Objects.requireNonNull(f)!.v += 1; 2)
) then (assert(a + c == 3 and f.v == 0))
```

```diagnostic
error[E0313]: Cannot assign to field .v through const shared reference
  --> <input>:4:14
   |
 4 |     def a = (java.util.Objects.requireNonNull(f)!.v += 1; 1)
   |              ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0313]: Cannot assign to field .v through const shared reference
  --> <input>:5:14
   |
 5 |     def c = (java.util.Objects.requireNonNull(f)!.v += 1; 2)
   |              ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```
