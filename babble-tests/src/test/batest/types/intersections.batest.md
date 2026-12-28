# Intersection types of interfaces: normal form, subtyping, members, narrowing, runtime checks, and errors

References: BIP022 (P1, D1-D8)

```babble
# babble preamble
def Shape = interface ( def area: fn (): double )
def Named = interface ( def name: fn (): string )
def Label = interface ( def text: fn (): string )
def Tile = class () implements Shape, Named (
    def area = fn (): double -> ( 1.5 )
    def name = fn (): string -> ( "tile" )
)
def Disk = class () implements Shape ( def area = fn (): double -> ( 3.0 ) )
def Note = class () implements Label, Named (
    def text = fn (): string -> ( "note" )
    def name = fn (): string -> ( "n" )
)
def Sign = class () implements Shape, Label (
    def area = fn (): double -> ( 2.0 )
    def text = fn (): string -> ( "sign" )
)
```

## Case 1

```babble
def t: Shape & Named = Tile()
def s: Shape = t
def n: Named = t
assert(s.area() == 1.5)
assert(n.name() == "tile")
assert(t.name() == "tile")
assert(t.area() == 1.5)
```

## Error: Type error: expected Shape & Named, got Disk

```babble
# skip interpreter-lean: expects a front-end error
def t: Shape & Named = Disk()
```

```diagnostic
error[E0201]: Type error: expected Shape & Named, got Disk
  --> <input>:17:24
   |
17 | def t: Shape & Named = Disk()
   |        ------------- expected type declared here
   |                        ^^^^^^
```

## `is` retains known interface type: Shape narrowed by `is Named` becomes Shape & Named

```babble
# skip interpreter-lean: unsupported: 'is'
def s: Shape = Tile()
def out = if s is Named then ( s.name() + ":" + s.area() ) else ( "" )
assert(out == "tile:1.5")
```

## Narrowing a union distributes over its members

```babble
# skip interpreter-lean: unsupported: 'is'
def pick = fn (): Shape | Label -> ( Note() )
def x = pick()
def out = if x is Named then ( x.name() ) else ( "" )
assert(out == "n")
```

## Case 5

```babble
# skip interpreter-lean: unsupported: 'is'
def describe = fn (y: Named | Label): string -> ( if y is Named then ( y.name() ) else ( y.text() ) )
def measure = fn (s: Shape): double -> ( s.area() )
def run = fn (x: Shape & (Named | Label)): string -> ( describe(x) + ":" + measure(x) + ":" + x.area() )
assert(run(Tile()) == "tile:1.5:1.5")
assert(run(Sign()) == "sign:2.0:2.0")
```

## `is` narrows Shape & (Named | Label) to Shape & Named in the `then` branch and Shape & Label in `else`

```babble
# skip interpreter-lean: unsupported: 'is'
def named = fn (z: Shape & Named): string -> ( z.name() + "/" + z.area() )
def labelled = fn (z: Shape & Label): string -> ( z.text() + "/" + z.area() )
def run = fn (x: Shape & (Named | Label)): string -> ( if x is Named then ( named(x) ) else ( labelled(x) ) )
assert(run(Tile()) == "tile/1.5")
assert(run(Sign()) == "sign/2.0")
```

## Error: Type error: expected Named, got Shape & (Named | Label)

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def name = fn (n: Named): string -> ( n.name() )
def run = fn (x: Shape & (Named | Label)): string -> ( name(x) )
```

```diagnostic
error[E0201]: Type error: expected Named, got Shape & (Named | Label)
  --> <input>:18:61
   |
18 | def run = fn (x: Shape & (Named | Label)): string -> ( name(x) )
   |                                                             ^
```

## Case 8

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: unsupported: 'is'
def a: any = Tile()
assert(Tile() is Shape & Named)
assert(not (Disk() is Shape & Named))
assert((a as Shape & Named).name() == "tile")
```

```diagnostic
warning[W0004]: Redundant type test: Tile is always Shape & Named
  --> <input>:18:8
   |
18 | assert(Tile() is Shape & Named)
   |        ^^^^^^^^^^^^^^^^^^^^^^^ always true

warning[W0004]: Impossible type test: Disk can never be Shape & Named
  --> <input>:19:13
   |
19 | assert(not (Disk() is Shape & Named))
   |             ^^^^^^^^^^^^^^^^^^^^^^^ always false
```

## Error: Type error: expected Shape & Named, got Disk (2)

```babble
# skip interpreter-lean: expects a front-end error
def a: any = Disk()
print((a as Shape & Named).name())
```

```error
Type error: expected Shape & Named, got Disk
```

## Error: Only interfaces intersect: Disk & Named

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def d: Disk & Named = Disk()
```

```diagnostic
error[E0201]: Only interfaces intersect: Disk & Named
  --> <input>:17:8
   |
17 | def d: Disk & Named = Disk()
   |        ^^^^
```

## Error: Only interfaces intersect: Named & int

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def d: Named & int = 1
```

```diagnostic
error[E0201]: Only interfaces intersect: Named & int
  --> <input>:17:16
   |
17 | def d: Named & int = 1
   |                ^^^
```

## Error: Nullable inside an intersection: Named? (write (Shape & Named)?)

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def d: Shape & Named? = null
```

```diagnostic
error[E0201]: Nullable inside an intersection: Named? (write (Shape & Named)?)
  --> <input>:17:16
   |
17 | def d: Shape & Named? = null
   |                ^^^^^^
```

## Case 13

```babble
# skip verifier-lean: outside the fragment: comparison with null
var m: (Shape & Named)? = null
assert(m == null)
m = Tile()
assert(m?.name() == "tile")
```

## Case 14

```babble
def A = interface ( def name: fn (): string; def a: fn (): int )
def B = interface ( def name: fn (): string; def b: fn (): int )
def AB = class () implements A, B (
    def name = fn (): string -> ( "ab" )
    def a = fn (): int -> ( 1 )
    def b = fn (): int -> ( 2 )
)
def f = fn (x: A & B): string -> ( x.name() + ":" + x.a() + ":" + x.b() )
assert(f(AB()) == "ab:1:2")
```

## Error: Conflicting member m in A & B

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def A = interface ( def m: fn (): int )
def B = interface ( def m: fn (): string )
def f = fn (x: A & B): string -> ( "" + x.m() )
```

```diagnostic
error[E0201]: Conflicting member m in A & B
  --> <input>:19:41
   |
19 | def f = fn (x: A & B): string -> ( "" + x.m() )
   |                                         ^^^
```

## Error: No such member: title

```babble
# skip interpreter-lean: expects a front-end error
def f = fn (x: Shape & Named): string -> ( x.title() )
```

```diagnostic
error[E0210]: No such member: title
  --> <input>:17:44
   |
17 | def f = fn (x: Shape & Named): string -> ( x.title() )
   |                                            ^^^^^^^
```

## Normal form: order is ignored, implied super-interfaces and any / Object drop out

```babble
# skip babblebabble: uses Java classes
def Base = interface (def id: fn (): int)
def Tagged = interface extends Base (def tag: fn (): string)
def o = (class () implements Tagged, Named (
    def id = fn () -> (7); def tag = fn () -> ("t"); def name = fn () -> ("o")
))()
def a: Tagged & Base & any = o
def b: Named & Tagged = o
def c: Tagged & Named & java.lang.Object = b
assert(a.id() == 7 and b.tag() == "t" and c.name() == "o")
```

## Case 18

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: member length of string
def s: java.lang.CharSequence & java.lang.Comparable of string = "abc"
assert(s.length() == 3)
assert(s.compareTo("abb") > 0)
```

## Second-operand Java method dispatch on primitive-backed intersection

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: member compareTo of int
def c: java.io.Serializable & java.lang.Comparable of int = 5
assert(c.compareTo(3) > 0)
```

## Covariant Babble intersection member picks the most specific subtype regardless of operand order

```babble
def A = interface ( def m: fn (): any? )
def B = interface ( def m: fn (): int )
def C = class () implements A, B ( def m = fn (): int -> ( 41 ) )
def f1 = fn (x: A & B): int -> ( x.m() + 1 )
def f2 = fn (x: B & A): int -> ( x.m() + 1 )
assert(f1(C()) == 42 and f2(C()) == 42)
```

## Generic container and bounded type parameter with intersection

```babble
# skip interpreter-lean: unsupported: 'list'
def xs: list of (Shape & Named) = (list of (Shape & Named)).of(Tile())
assert(xs.get(0).name() == "tile" and xs.get(0).area() == 1.5)
def show of (T: Shape & Named) = fn (x: T): string -> ( x.name() + ":" + x.area() )
assert(show(Tile()) == "tile:1.5")
```
