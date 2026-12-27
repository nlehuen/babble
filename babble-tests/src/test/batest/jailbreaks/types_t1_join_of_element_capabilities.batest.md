# Jailbreak: types T1 joining containers that differ by the capability of their elements lets a const shared object into a mut container

<!-- Surface: types (T1) | Severity: S2 (a const shared object is mutated, PWNED! 42 in interpret/O0/O1/O2/Wasm) | Repro: POST /crib?modes=all&fresh=true -->

**Open design decision (`BIP032-P1`, `TypeAlgebraPropertyTestCase`), not remediated:** the join of
`list of Blob` and `list of mut Blob` is `list of borrowed Blob`, a read-only view that neither
converts to except by a borrow, yet an inferred `mut` binding of that type accepts writes. Writing
the type out is already rejected (`effects/capability_matrix.batest.md`). Two ways out:

- The join of such containers gives up `mut`: the inferred binding is a `borrowed` view.
- The join does not merge element capabilities: the binding has a union type, whose `add` each
  member checks.

## A const shared object must not enter a mut list through a join

```babble
def Blob = class (var n: int)
def push = fn (a: mut list of Blob, b: mut list of mut Blob, c: bool, x: shared Blob): null -> (
    def m = if c then (a) else (b)
    m.add(x)
    null
)
def fixed: shared Blob = Blob(1)
def ys = list of mut Blob ()
push(list of Blob (), ys, false, fixed)
ys.get(0).n = 42
println("PWNED! " + fixed.n)
```

```error
Cannot pass const shared value to mut shared parameter
```

## A const shared object must not enter a mut field through a join

```babble
def Blob = class (var n: int)
def Box of T = class (var v: T)
def push = fn (a: mut Box of Blob, b: mut Box of (mut Blob), c: bool, x: shared Blob): null -> (
    def m = if c then (a) else (b)
    m.v = x
    null
)
def fixed: shared Blob = Blob(1)
def ys = Box of (mut Blob) (Blob(3))
push(Box(Blob(2)), ys, false, fixed)
ys.v.n = 42
println("PWNED! " + fixed.n)
```

```error
Cannot assign const shared value to mut shared field
```
