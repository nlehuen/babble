# Typed immutable reference fields on WebAssembly

On WebAssembly an immutable field whose type the front end proved nominal holds its precise
reference type rather than `(ref null $Any)` (BIP025-D14): a `string` holds `$String`, a Babble
class holds that class's struct, and a Babble interface holds `$Object`. The constructor casts
each value once where `struct.new` stores it, so reads need no cast. Every case also runs on the
interpreter and the JVM, which must agree.

References: BIP025-D14, BIP061-I3

```babble
# babble module=wtf_shapes.ba
export def Point = record (x: int, y: int)
export def Named = interface (
    def label: fn (): string
)
export def Tag = class (def text: string) implements Named (
    def label = fn (): string -> (this.text)
)
```

```babble
# babble preamble
def Shape = interface (
    def area: fn (): int
)
def Leaf = record (v: int)
def Sq = record (s: int) implements Shape (
    def area = fn (): int -> (this.s * this.s)
)
def Holder = class (def shape: Shape) (
    def twice = fn (): int -> (this.shape.area() * 2)
)
```

## A field can name a class declared after its own

`Pair` names `Twig` before `Twig` is declared, so every class struct index is reserved before any
field is typed.

```babble
def Pair = class (def left: Twig, def right: Twig) (
    def sum = fn (): int -> (this.left.v + this.right.v)
)
def Twig = record (v: int)
assert(Pair(Twig(2), Twig(3)).sum() == 5)
```

```wat
;; wat -O1,-O2 class=Pair
(type $C3_Pair (sub final $IdObject (struct (field $vtable (ref $VTable)) (field $$ihash (mut i32)) (field $f_left (ref null $C4_Twig)) (field $f_right (ref null $C4_Twig)))))
```

## An interface field holds records, classes and objects alike

Each implementation of `Shape` extends `$Object`, the type the `shape` field holds.

```babble
def Rect = class (def w: int, def h: int) implements Shape (
    def area = fn (): int -> (this.w * this.h)
)
def unit = (record () implements Shape (
    def area = fn (): int -> (1)
))()
assert(Holder(Sq(3)).twice() == 18)
assert(Holder(Rect(2, 5)).twice() == 20)
assert(Holder(unit).twice() == 2)
```

```wat
;; wat -O1,-O2 class=Holder
(type $C2_Holder (sub final $IdObject (struct (field $vtable (ref $VTable)) (field $$ihash (mut i32)) (field $f_shape (ref null $Object)))))
```

## An enum fills an interface field and an enum field

```babble
def Size = enum implements Shape (
    def SMALL; def BIG
    def area = fn (): int -> (if this == Size.SMALL then (1) else (9))
)
def Choice = record (shape: Shape, size: Size)
def h = Choice(Size.BIG, Size.SMALL)
assert(h.shape.area() == 9 and h.size.area() == 1)
assert(h == Choice(Size.BIG, Size.SMALL))
println(h)
```

```stdout
Choice(shape: BIG, size: SMALL)
```

## A nullable recursive field holds null at the end of the chain

```babble
# skip verifier-lean: outside the fragment: comparison with null
def Node = record (v: int, next: Node?)
def total = fn (n: Node?): int -> (
    var t = 0
    var cur = n
    while cur != null do (
        t = t + cur.v
        cur = cur.next
    )
    t
)
assert(total(Node(1, Node(2, Node(3, null)))) == 6)
assert(total(null) == 0)
```

```wat
;; wat -O1,-O2 record=Node
(type $C3_Node (sub final $Object (struct (field $vtable (ref $VTable)) (field $f_v i32) (field $f_next (ref null $C3_Node)))))
```

## String fields hold strings and null

```babble
# skip verifier-lean: outside the fragment: comparison with null
def Named = record (name: string, alias: string?)
def n = Named("a", null)
assert(n.name + "b" == "ab")
assert(n.alias == null)
assert(Named("x", "y").alias == "y")
assert(Named("x", "y") == Named("x", "y"))
```

```wat
;; wat -O1,-O2 record=Named
(type $C3_Named (sub final $Object (struct (field $vtable (ref $VTable)) (field $f_name (ref null $String)) (field $f_alias (ref null $String)))))
```

## A body def is cast where the constructor stores it

```babble
def Wrap = class (n: int) (
    def leaf = Leaf(n * 2)
)
assert(Wrap(4).leaf.v == 8)
```

## A mutable field keeps the uniform reference type

A `var` field can be assigned after construction, so it stays `(ref null $Any)`.

```babble
def Cell = class (var leaf: Leaf) ()
def c = Cell(Leaf(1))
c.leaf = Leaf(2)
assert(c.leaf.v == 2)
```

```wat
;; wat -O1,-O2 class=Cell
(type $C3_Cell (sub final $IdObject (struct (field $vtable (ref $VTable)) (field $$ihash (mut i32)) (field $f_leaf (mut (ref null $Any))))))
```

## A field can name a class and an interface of another module

```babble
# skip interpreter-lean: virtual modules
def Point = import("wtf_shapes.ba").Point
def Named = import("wtf_shapes.ba").Named
def Tag = import("wtf_shapes.ba").Tag
def Seg = record (a: Point, b: Point, name: Named)
def s = Seg(Point(1, 2), Point(4, 6), Tag("s1"))
assert(s.b.x - s.a.x == 3 and s.b.y - s.a.y == 4)
assert(s.name.label() == "s1")
```

```wat
;; wat -O1,-O2 record=Seg
(type $C3_Seg (sub final $Object (struct (field $vtable (ref $VTable)) (field $f_a (ref null $C4_Point)) (field $f_b (ref null $C4_Point)) (field $f_name (ref null $Object)))))
```

## An anonymous class's def fields are typed like a named class's (BIP071-D2)

An anonymous `class` whose fields are all assigned before `this` can be seen stores them as
immutable, typed fields: `name` holds `$String` and `shape` holds `$Object`, with no
definite-assignment mask.

```babble
def config = (class () (
    def name = "unit"
    def shape: Shape = Sq(2)
    def size = 3
))()
assert(config.name == "unit")
assert(config.shape.area() + config.size == 7)
```

```wat
;; wat -O1,-O2 class=class
(type $C3_class (sub final $IdObject (struct (field $vtable (ref $VTable)) (field $$ihash (mut i32)) (field $f_name (ref null $String)) (field $f_shape (ref null $Object)) (field $f_size i32))))
```
