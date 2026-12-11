# Nominal JVM descriptors and binder-free all-reference `$spec` entry points

References: `BIP061-I3`, `BIP061-D7`, `NominalRefTypes`, `JvmNominalTypes`, `ScriptClassWriter`.

```babble
;; babble preamble
def Color = enum of int (
    def RED = 1
    def BLUE = 2
)
def Wrap = interface (
    def step: fn (n: int): any?
    def pair: fn (s: string): string
)
def Boxed = class (def tag: string) implements Wrap (
    def step = fn (n: int | string): string -> ("u:" + n)
    def pair = fn (s: string = "def"): string -> (this.tag + ":" + s)
)
def Vec = record (x: double, y: double) (
    def add = fn (o: Vec): Vec -> (Vec(this.x + o.x, this.y + o.y))
)
def Link = record (label: string, next: Link?) (
    def walk = fn (acc: string): string -> (
        def n: Link? = this.next
        if n == null then (acc + this.label) else (n.walk(acc + this.label + ","))
    )
)
```

## All-reference `$spec`: 0-arg, named, default, and dynamic calls

```babble
;; skip interpreter-lean: unsupported: 'list'
def join3 = fn (a: string, b: string = "b", c: string = "c"): string -> (a + b + c)
def zeroArg = fn (): Vec -> (Vec(1.0, 2.0))
def fnSlot: fn (a: string, b: string = ..., c: string = ...): string = join3
def viaList = list(join3).get(0)
assert(join3("a") == "abc" and join3(c: "Z", a: "X") == "XbZ")
assert(zeroArg().x == 1.0 and viaList("d", "e", "f") == "def" and fnSlot("p", c: "Q") == "pbQ")
```

## All-reference `$spec` with rest parameter

```babble
;; skip interpreter-lean: unsupported: variadic parameters
def restStr = fn (head: string, tail: string...): string -> (
    var n = 0
    for _ in tail then (n += 1)
    head + ":" + n
)
assert(restStr("h", "x", "y") == "h:2")
```

## Nullable nominal fields, constructor params, and nullable defaults

```babble
;; skip verifier-lean: outside the fragment: comparison with null
def head = Link("a", Link("b", null))
assert(head.walk("") == "a,b")
def acceptOpt = fn (x: Link? = null): string -> (if x == null then ("nil") else (x.label))
assert(acceptOpt() == "nil" and acceptOpt(head) == "a")
```

## Mutually recursive forward-declared nominal record references

```babble
;; babble module=mutrec.ba
export def NodeA = record (label: string, next: NodeB?) (
    def hop = fn (): string -> (
        def b: NodeB? = this.next
        if b == null then (this.label) else (this.label + "->" + b.hop())
    )
)
export def NodeB = record (label: string, next: NodeA?) (
    def hop = fn (): string -> (
        def a: NodeA? = this.next
        if a == null then (this.label) else (this.label + "->" + a.hop())
    )
)
```

```babble
;; skip interpreter-lean: stuck: No such name: import
def mutrec = import("mutrec.ba")
def top = mutrec.NodeA("a", mutrec.NodeB("b", mutrec.NodeA("c", null)))
assert(top.hop() == "a->b->c")
```

## Interface bridges: primitive-to-union param, covariant return, optional default

```babble
;; skip interpreter-lean: unsupported: 'is'
def w: Wrap = Boxed("t")
assert(w.step(7) == "u:7" and w.pair("q") == "t:q")
def pick = fn (flag: bool, a: Vec, b: Wrap): any? -> (if flag then (a) else (b))
assert(pick(true, Vec(2.0, 3.0), w) is Vec)
```

## Array descriptors: generic typevar erasure, nominal arrays, and nullable arrays

```babble
;; skip interpreter-lean: unsupported: 'array'
def lenT = fn of T (xs: array of T): int -> (xs.size())
def firstStr = fn (a: array of string?): string? -> (a.get(0))
def firstX = fn (a: array of Vec): double -> (a.get(0).x)
assert(lenT((array of Vec).of(Vec(1.0, 2.0))) == 1 and lenT((array of string).of("ok")) == 1)
assert(firstStr((array of string?).of(null, "k")) == null)
assert(firstX((array of Vec).of(Vec(5.0, 6.0))) == 5.0)
```

## Spread list into nominal array parameter

```babble
;; skip interpreter-lean: unsupported: spread arguments
def firstVecX = fn (a: array of Vec): double -> (a.get(0).x)
assert(firstVecX(...list(Vec(5.0, 6.0))) == 5.0)
```

## Enum and nested matrix array descriptors

```babble
;; skip interpreter-lean: unsupported: 'array'
def colorVal = fn (c: Color): int -> (c.value)
def matPass = fn (m: array of array of double): double -> (m.get(0).get(0))
assert(colorVal(Color.BLUE) == 2 and matPass((array of array of double).of((array of double).of(3.5))) == 3.5)
```

## Class/interface join and reordered args in all-ref `$spec`

```babble
;; skip interpreter-lean: unsupported: 'int'
def reorderRef = fn (a: Vec, b: string, c: Color): string -> ("" + int(a.x) + b + c.value)
def joinVec = fn (f: bool, v1: Vec?, v2: Vec): Vec? -> (if f then (v1) else (v2))
assert(reorderRef(c: Color.RED, b: ":", a: Vec(4.0, 0.0)) == "4:1")
assert(joinVec(true, null, Vec(1.0, 1.0)) == null)
```

## Local class erasure, alias unwrapping, mutable ref params, and self-tail calls

```babble
;; skip interpreter-lean: unsupported: 'type'
def VAlias = type Vec
def tailWalk = fn (n: int, v: VAlias): double -> (
    if n <= 0 then (v.x) else (tailWalk(n - 1, Vec(v.x + 1.0, v.y)))
)
def Local = class (def k: string) ()
def useLocal = fn (l: Local, var s: string): string -> (s = s + l.k; s)
assert(tailWalk(4, Vec(0.0, 1.0)) == 4.0 and useLocal(Local("!"), "hi") == "hi!")
```

## Spread into nominal class and interface array parameters

```babble
;; skip interpreter-lean: unsupported: 'list'
def sumV = fn (xs: array of Vec): double -> (xs.get(0).x + xs.get(1).x)
def sumW = fn (xs: array of Wrap): string -> (xs.get(0).pair("1") + "," + xs.get(1).pair("2"))
def vl = list.of(Vec(1.0, 0.0), Vec(2.0, 0.0))
def wl: list of Wrap = list.of(Boxed("a"), Boxed("b"))
assert(sumV(...vl) == 3.0 and sumW(...wl) == "a:1,b:2")
```

## Spread into string and primitive array parameters

```babble
;; skip interpreter-lean: unsupported: spread arguments
def sumS = fn (xs: array of string): string -> (xs.get(0) + xs.get(1))
def sumI = fn (xs: array of int): int -> (xs.get(0) + xs.get(1))
assert(sumS(...list.of("x", "y")) == "xy" and sumI(...list.of(3, 4)) == 7)
```

## Spread list of arrays into nested nominal array parameter

```babble
;; skip interpreter-lean: unsupported: 'list'
def sumNested = fn (rows: array of (array of Vec)): double -> (rows.get(0).get(0).x + rows.get(1).get(0).x)
def rows = list.of((array of Vec).of(Vec(7.0, 0.0)), (array of Vec).of(Vec(8.0, 0.0)))
assert(sumNested(...rows) == 15.0)
```
