# Layer 0 `std/atoms` implicit prelude and `STDERR` (`BIP051-D6`, `BIP051-D19`, `BIP051-D22`)

## Implicit prelude `Closer` without explicit import

```babble
;; skip interpreter-lean: stuck: No such name: Closer
var closed = false
def Handle = class () implements Closer (
    def close = fn io (): null -> (closed = true; null)
)
def h: mut Closer = Handle()
h.close()
assert(closed)
```

## Implicit prelude `Iterable`, `Iterator`, `Appendable`

```babble
;; skip interpreter-lean: unsupported: 'list'
def sum = fn (xs: Iterable of int): int -> (
    var acc = 0
    for x in xs then (acc += x)
    acc
)
assert(sum(list(1, 2, 3, 4)) == 10)
def it: mut Iterator of int = list(5, 6).iterator()
assert(it.hasNext() and it.next() == 5 and it.next() == 6 and not it.hasNext())
def w: mut shared Appendable = STDOUT
w.append("ok\n")
```

```stdout
ok
```

## Implicit prelude `STDERR` is an `Appendable` distinct from `STDOUT`

```babble
;; skip interpreter-lean: stuck: No such name: STDERR
def err: Appendable = STDERR
assert(not same(STDOUT, err))
```

## User declaration shadows implicit prelude names

```babble
def Closer = record (tag: string) ()
def c = Closer("mine")
assert(c.tag == "mine")
```

## Explicit `import("std/atoms")` shares canonical `Closer` with prelude

```babble
;; skip interpreter-lean: unsupported: Java interfaces
def atoms = import("std/atoms")
var closed = false
def H = class () implements atoms.Closer (
    def close = fn io (): null -> (closed = true; null)
)
def h: mut Closer = H()
h.close()
assert(closed)
```
