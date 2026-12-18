# Interface field reads reach every kind of implementation

A field an interface declares is read the same way whatever kind of class implements it: a
record field, a class header field, a class body field, a `var` field or an `object` field. On
WebAssembly each such read goes through the getter of the interface field, which jumps on the
receiver's class id to a direct read of that class's struct field (BIP025-D16). An `int` or
`double` field comes back unboxed when every implementation stores it unboxed.

References: BIP025-D15, BIP025-D16, BIP022

```babble
# babble preamble
def Tagged = interface (
    def tag: string
    def n: int
    def w: double
)
def Rec = record (tag: string, n: int, w: double) implements Tagged
def Cls = class (def tag: string) implements Tagged (
    def n: int = 7
    def w: double = 0.5
)
def Mut = class (var n: int) implements Tagged (
    def tag = "mut"
    var w: double = 1.5
)
def one = object implements Tagged (
    def tag = "one"
    def n = 1
    def w = 2.0
)
def show = fn (t: Tagged): string -> (t.tag + t.n + ":" + t.w)
```

## One read site reaches a record, a class and an object

```babble
assert(show(Rec("r", 2, 0.25)) == "r2:0.25")
assert(show(Cls("c")) == "c7:0.5")
assert(show(one) == "one1:2.0")
```

```wat
;; wat -O1,-O2 check module
count 3 (param $$recv (ref $Object))
regex \(func \$get_I\d+_Tagged_n_int .*\(result i32\)
regex \(func \$get_I\d+_Tagged_w_double .*\(result f64\)
```

## A var field is read at its current value

```babble
def m = Mut(4)
assert(show(m) == "mut4:1.5")
m.n = 5
m.w = 2.5
assert(show(m) == "mut5:2.5")
```

## A loop sums an int field across implementations

```babble
# skip interpreter-lean: unsupported: 'array'
def sum = fn (ts: array of Tagged): int -> (
    var s = 0
    for t in ts do (s = s + t.n)
    s
)
assert(sum(array.of(Rec("a", 1, 0.0), Cls("b"), one, Mut(6))) == 15)
```

## A safe read of a nullable interface value

```babble
# skip verifier-lean: outside the fragment: comparison with null
def tagOf = fn (t: Tagged?): string? -> (t?.tag)
assert(tagOf(null) == null)
assert(tagOf(one) == "one")
```

## A class declared inside a function is read on every evaluation

```babble
def tagged = fn (k: int): Tagged -> (
    def Local = class (def n: int) implements Tagged (
        def tag = "local" + k
        def w = 0.0
    )
    Local(k * 2)
)
assert(show(tagged(1)) == "local12:0.0" and tagged(3).n == 6)
```

## Error: Member used before definition: n

The constructor of `Early` passes `this` out before `n` is defined.

```babble
def peek = fn (t: Tagged): int -> (t.n)
def Early = class () implements Tagged (
    def tag = "early"
    def m: int = peek(this)
    def n: int = 5
    def w = 0.0
)
Early()
```

```error
Member used before definition: n
```
