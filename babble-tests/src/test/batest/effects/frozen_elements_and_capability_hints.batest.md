# Shared elements read back from a container, and capability hints (BIP100)

## Freeze a map after reading a shared element back and storing it again

```babble
# skip interpreter-lean: stuck: No such name: freeze
def build = fn (src: shared list of string): shared map of (string, list of string) -> (
    def fields = map of (string, list of string) ()
    fields.put("a", src)
    def first = fields.get("a")
    if first != null then (fields.put("b", first))
    freeze(fields)
)
assert(build(list("x")).get("b")!.get(0) == "x")
```

## Freeze a map whose put result is the value of a branch

```babble
# skip interpreter-lean: stuck: No such name: freeze
def merge = fn (a: shared map of (string, list of string), c: bool): shared map of (string, list of string) -> (
    def fields = map of (string, list of string) ()
    if c then (fields.put("x", a.get("x")!))
    freeze(fields)
)
def one = map of (string, list of string) ()
one.put("x", list("1", "2"))
assert(merge(freeze(one), true).get("x")!.size() == 2)
```

## Freeze a list of lists after reading elements back in a loop

```babble
# skip interpreter-lean: stuck: No such name: freeze
def twice = fn (src: shared list of int): shared list of list of int -> (
    def out = list of list of int ()
    out.add(src)
    for i in 0..<3 do (
        def last = out.get(i)
        out.add(last)
    )
    freeze(out)
)
assert(twice(list(4, 5)).size() == 4)
```

## Soundness: a live map entry still blocks freeze

`setValue` writes through to the map, so an entry is not a shared element.

```babble
# skip babblebabble: static type error
# skip interpreter-lean: static type error
def bad = fn (): int -> (
    def m = map of (string, int) ()
    m.put("a", 1)
    def ent = m.entrySet().iterator().next()
    def f: shared map of (string, int) = freeze(m)
    ent.setValue(7)
    f.get("a")!
)
```

```diagnostic
error[E0312]: Cannot freeze m: field [*] reaches a non-unique value
  --> <input>:5:49
   |
 5 |     def f: shared map of (string, int) = freeze(m)
   |                                                 ^
```

## Soundness: reading a mutable element back still blocks freeze

```babble
# skip babblebabble: static type error
# skip interpreter-lean: static type error
def bad = fn (): shared list of mut list of int -> (
    def xs = list of mut list of int ()
    xs.add(list(1))
    def inner = xs.get(0)
    def f = freeze(xs)
    inner.add(10)
    f
)
```

```diagnostic
error[E0312]: Cannot freeze xs: field [[lit:i:0]] reaches a non-unique value
  --> <input>:5:20
   |
 5 |     def f = freeze(xs)
   |                    ^^
```

## Soundness: a live key set still blocks freeze after reading an element back

```babble
# skip babblebabble: static type error
# skip interpreter-lean: static type error
def bad = fn (p: shared list of string): int -> (
    def m = map of (string, list of string) ()
    m.put("a", p)
    def keys = m.keySet()
    def first = m.get("a")!
    m.put("b", first)
    def f: shared map of (string, list of string) = freeze(m)
    keys.clear()
    f.size()
)
```

```diagnostic
error[E0306]: Cannot freeze m: value is borrowed by keys
  --> <input>:7:60
   |
 7 |     def f: shared map of (string, list of string) = freeze(m)
   |                                                            ^
```

## Soundness: an element read back is shared, never unique

```babble
# skip babblebabble: static type error
# skip interpreter-lean: static type error
def bad = fn (p: shared list of int): mut unique list of int -> (
    def m = list of list of int ()
    m.add(p)
    def o = m.get(0)
    o
)
```

```diagnostic
error[E0312]: Function bad declared unique return violates unique guarantee
  --> <input>:1:11
   |
 1 | | def bad = fn (p: shared list of int): mut unique list of int -> (
 2 | |     def m = list of list of int ()
 3 | |     m.add(p)
 4 | |     def o = m.get(0)
 5 | |     o
 6 | | )
   | |^

error[E0312]: Cannot transfer const shared to mut unique (return)
  --> <input>:1:65
   |
 1 | | def bad = fn (p: shared list of int): mut unique list of int -> (
 2 | |     def m = list of list of int ()
 3 | |     m.add(p)
 4 | |     def o = m.get(0)
 5 | |     o
 6 | | )
   | |^
```

## Hint: a plain closure in a mut method needs fn mut to change this

```babble
# skip babblebabble: static type error
# skip interpreter-lean: static type error
def each = fn calling f (n: int, f: fn (int): void): void -> (for i in 0..<n do (f(i)))
def Counter = class (var total: int) (
    def step = fn mut (i: int): void -> (this.total += i)
    def run = fn mut (n: int): void -> (each(n, fn (i: int) -> (this.step(i))))
)
```

```diagnostic
error[E0301]: Function run violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:4:15
   |
 4 |     def run = fn mut (n: int): void -> (each(n, fn (i: int) -> (this.step(i))))
   |               ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0306]: Cannot call mut method on const borrowed value
  --> <input>:4:65
   |
 4 |     def run = fn mut (n: int): void -> (each(n, fn (i: int) -> (this.step(i))))
   |                                                                 ^^^^^^^^^^^^
   |
   = help: write 'fn mut' on this closure to let it change 'this'
```

## A fn mut closure changes this through a synchronous higher-order function

```babble
# skip interpreter-lean: static type error
def each = fn calling f (n: int, f: fn (int): void): void -> (for i in 0..<n do (f(i)))
def Counter = class (var total: int) (
    private def step = fn mut (i: int): void -> (this.total += i)
    def run = fn mut (n: int): void -> (each(n, fn mut (i: int) -> (this.step(i))))
)
def c = Counter(0)
c.run(4)
assert(c.total == 6)
```

## Hint: a bare return type is const borrowed and cannot be stored

```babble
# skip babblebabble: static type error
# skip interpreter-lean: static type error
def names = fn (): list of string -> (freeze(list("a")))
def Holder = class (def xs: list of string)
def direct = fn (): shared Holder -> (Holder(names()))
def named = fn (): shared Holder -> (
    def ns = names()
    Holder(ns)
)
```

```diagnostic
error[E0306]: Cannot pass const borrowed value to const shared parameter
  --> <input>:3:46
   |
 3 | def direct = fn (): shared Holder -> (Holder(names()))
   |                                              ^^^^^^^
   |
   = help: 'names' returns a const borrowed value, which cannot be stored; if it returns a new or shared value, write ': shared ...' as its return type

error[E0306]: Cannot pass const borrowed value to const shared parameter
  --> <input>:6:12
   |
 6 |     Holder(ns)
   |            ^^
   |
   = help: 'names' returns a const borrowed value, which cannot be stored; if it returns a new or shared value, write ': shared ...' as its return type
```

## Hint: a read-only method called on a mut shared value drops shared

```babble
# skip babblebabble: static type error
# skip interpreter-lean: static type error
def Scope = class (def names: mut list of string) (
    def size = fn shared (): int -> (this.names.size())
)
def read = fn (s: mut shared Scope): int -> (s.size())
```

```diagnostic
error[E0312]: Cannot call const shared method on mut shared value
  --> <input>:4:46
   |
 4 | def read = fn (s: mut shared Scope): int -> (s.size())
   |                                              ^^^^^^^^
   |
   = help: a method that only reads needs no 'shared': a plain 'fn' method accepts any receiver
```
