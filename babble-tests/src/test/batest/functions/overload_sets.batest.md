# Overload sets: static ambiguity checking, most-specific resolution, numeric widening ranks,

union/nullable/intersection splits, set types, target selection, generics, lambdas, spreads,
effects, modules, and sessions.
References: BIP021-I5 (BIP021-D9..D16, D21), OverloadSolver, OverloadSet, CallSolver

```babble
# babble module=ov_shapes.ba
export def Circle = record (r: double)
export def area = overload (
    fn (c: Circle): double -> ( 3.0 * c.r * c.r ),
    fn (n: int): double -> ( double(n) )
)
```

```babble
# babble preamble
def Shape = interface ( def area: fn (): double )
def Named = interface ( def name: fn (): string )
def Circle = record (r: double) implements Shape ( def area = fn (): double -> ( 3.0 * this.r * this.r ) )
def Square = record (s: double) implements Shape ( def area = fn (): double -> ( this.s * this.s ) )
def Label = record (n: string) implements Named ( def name = fn (): string -> ( this.n ) )
def NamedCircle = record (r: double, n: string) implements Shape, Named (
    def area = fn (): double -> ( 3.0 * this.r * this.r )
    def name = fn (): string -> ( this.n )
)
```

## Case 1

```babble
# skip interpreter-lean: unsupported: 'overload'
def show = overload (
    fn (n: int): string -> ( "i:" + n ),
    fn (d: double): string -> ( "d:" + d ),
    fn (s: string): string -> ( "s:" + s ),
    fn (xs: list of int): string -> ( "l:" + xs.size() )
)
assert(show(42) == "i:42" and show(3.5) == "d:3.5" and show("hi") == "s:hi" and show(list(1, 2, 3)) == "l:3")
```

## Case 2

```babble
# skip interpreter-lean: unsupported: 'overload'
def base = overload ( fn (n: int): string -> ( "i:" + n ), fn (s: string): string -> ( "s:" + s ) )
def ext = overload ( base, fn (b: bool): string -> ( if b then ( "yes" ) else ( "no" ) ) )
assert(ext(7) == "i:7" and ext(true) == "yes" and ext("ok") == "s:ok")
```

## Case 3

```babble
# skip interpreter-lean: unsupported: 'overload'
def render = overload (
    fn (n: int): string -> ( if n <= 0 then ( "0" ) else ( "n=" + recurse(n - 1) ) ),
    fn (xs: list of int): string -> ( if xs.size() == 0 then ( "[]" ) else ( "[" + render(xs.get(0)) + "]" ) )
)
assert(render(2) == "n=n=0" and render(list(1)) == "[n=0]")
```

## Case 4

```babble
# skip interpreter-lean: unsupported: float literal
def pickNum = overload ( fn (x: long): string -> ( "L:" + x ), fn (x: double): string -> ( "D:" + x ) )
assert(pickNum(byte(1)) == "L:1" and pickNum(short(2)) == "L:2" and pickNum(3) == "L:3" and pickNum(4.5f) == "D:4.5")
```

## Case 5

```babble
# skip interpreter-lean: unsupported: 'overload'
def pickExact = overload (
    fn (x: int): string -> ( "I:" + x ),
    fn (x: long): string -> ( "L:" + x ),
    fn (x: double): string -> ( "D:" + x )
)
assert(pickExact(byte(1)) == "I:1" and pickExact(2) == "I:2" and pickExact(3L) == "L:3" and pickExact(4.5) == "D:4.5")
```

## Static dispatch picks by the expression's static type (Shape), not the runtime class (Circle)

```babble
# skip babblebabble: behaves differently at run time: dispatches overloads by run-time class, not static type
# skip interpreter-lean: unsupported: 'overload'
def tag = overload ( fn (c: Circle): string -> ( "circle" ), fn (s: Shape): string -> ( "shape" ) )
def staticShape: Shape = Circle(2.0)
assert(tag(Circle(2.0)) == "circle" and tag(staticShape) == "shape")
```

## Case 7

```babble
# skip interpreter-lean: unsupported: 'overload'
def area = overload ( fn (c: Circle): double -> ( c.area() ), fn (sq: Square): double -> ( sq.area() ) )
def getArea = fn (s: Circle | Square): double -> ( area(s) )
assert(getArea(Circle(2.0)) == 12.0 and getArea(Square(3.0)) == 9.0)
```

## Union split over interfaces tests the intersection meet (Shape & Named) before single interfaces

```babble
# skip interpreter-lean: unsupported: 'overload'
def showItem = overload (
    fn (s: Shape): string -> ( "S:" + s.area() ),
    fn (n: Named): string -> ( "N:" + n.name() ),
    fn (b: Shape & Named): string -> ( "SN:" + b.name() + ":" + b.area() )
)
def go = fn (x: Shape | Named): string -> ( showItem(x) )
assert(go(Circle(2.0)) == "S:12.0" and go(Label("hi")) == "N:hi" and go(NamedCircle(2.0, "c")) == "SN:c:12.0")
```

## Case 9

```babble
# skip interpreter-lean: unsupported: 'overload'
def fmtOpt = overload (
    fn (n: null): string -> ( "none" ),
    fn (n: int): string -> ( "int:" + n ),
    fn (s: string): string -> ( "str:" + s )
)
def goOpt = fn (v: int?): string -> ( fmtOpt(v) )
def goU = fn (v: int | string): string -> ( fmtOpt(v) )
assert(goOpt(null) == "none" and goOpt(9) == "int:9" and goU(5) == "int:5" and goU("ok") == "str:ok")
```

## Case 10

```babble
# skip interpreter-lean: unsupported: 'overload'
def fmt = overload ( fn (n: int): string -> ( "i:" + n ), fn (s: string): string -> ( "s:" + s ), fn (b: bool): string -> ( "b:" + b ) )
def fmtInt: fn (x: int): string = fmt
def use = fn (f: overload (fn (x: int): string, fn (x: string): string)): string -> ( f(1) + "/" + f("a") )
assert(fmtInt(42) == "i:42" and use(fmt) == "i:1/s:a")
```

## Case 11

```babble
def use = fn (f: overload (fn (x: int): string, fn (x: string): string)): string -> ( f(1) + "/" + f("a") )
def general = fn (x: int | string): string -> ( "gen:" + x )
assert(use(general) == "gen:1/gen:a")
```

## Case 12

```babble
# skip interpreter-lean: unsupported: 'overload'
# skip wasm: not portable: java.util.List.sort
def cmp = overload ( fn (a: int, b: int): int -> ( b - a ), fn (a: string, b: string): int -> ( a.compareTo(b) ) )
def nums = list(3, 1, 2); nums.sort(cmp)
def words = list("pear", "apple", "fig"); words.sort(cmp)
assert(nums == list(3, 2, 1) and words == list("apple", "fig", "pear"))
```

## Case 13

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'overload'
# skip wasm: not portable: java.util.function.Function
def fnOv = overload ( fn (s: string): int -> ( s.length() ), fn (n: int): int -> ( n * 10 ) )
def mapper: mut shared java.util.function.Function of (string, int) = fnOv
assert(mapper.apply("hello") == 5)
```

## Case 14

```babble
# skip interpreter-lean: unsupported: 'overload'
def show = overload ( fn (n: int): string -> ( "int:" + n ), fn of T io (t: T): string -> ( "gen:" + t ) )
assert(show(10) == "int:10" and show("hi") == "gen:hi" and show(true) == "gen:true")
```

## Case 15

```babble
# skip interpreter-lean: unsupported: 'overload'
def mix = overload (
    fn (a: int, b: double): string -> ( "id" ),
    fn (a: double, b: int): string -> ( "di" ),
    fn (a: int, b: int): string -> ( "ii" )
)
assert(mix(1, 2) == "ii" and mix(1, 2.0) == "id" and mix(1.0, 2) == "di")
```

## Case 16

```babble
# skip interpreter-lean: unsupported: 'overload'
def apply = overload (
    fn (x: int, f: fn (n: int): int): int -> ( f(x) ),
    fn (s: string, f: fn (t: string): int): int -> ( f(s) )
)
assert(apply(5, fn (n) -> ( n * 2 )) == 10 and apply("hello", fn (t) -> ( t.length() )) == 5)
```

## Case 17

```babble
# skip interpreter-lean: unsupported: 'overload'
def consume = overload (
    fn (xs: list of int): string -> ( "list:" + xs.size() ),
    fn (xs: array of int): string -> ( "array:" + xs.size() )
)
assert(consume(...list(1, 2)) == "list:2" and consume(...array.of(3, 4, 5)) == "array:3")
```

## Effects follow the chosen alternative: pure callers may call a pure alternative alongside io siblings

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'overload'
# skip wasm: not portable: java.io.StringWriter
def sw = java.io.StringWriter()
def action = overload (
    fn (n: int): int -> ( n + 1 ),
    fn io (s: string): int -> ( print("io:" + s, to: sw); s.length() )
)
def pureCaller = fn (x: int): int -> ( action(x) )
assert(pureCaller(41) == 42 and action("hi") == 2 and sw.toString() == "io:hi")
```

## Case 19

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'overload'
def wide = overload (
    fn (d: double): string -> ( "d:" + d ),
    fn io (c: java.lang.CharSequence): string -> ( "cs:" + c ),
    fn (u: bool | null): string -> ( "bn:" + u )
)
assert("" + wide == "overload (fn (d: double): string, fn io (c: java.lang.CharSequence): string, fn (u: bool?): string)")
```

## Case 20

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'overload'
def wide = overload ( fn (d: double): string -> ( "d:" + d ), fn io (c: java.lang.CharSequence): string -> ( "cs:" + c ) )
def call = fn io (g: overload (fn io (n: int): string, fn io (s: string): string)): string -> ( g(3) + "|" + g(4) + "|" + g("hi") )
assert(call(wide) == "d:3.0|d:4.0|cs:hi")
```

## Case 21

```babble
# skip interpreter-lean: unsupported: 'overload'
def wide = overload ( fn (u: bool | null): string -> ( "bn:" + u ), fn (n: int): string -> ( "i:" + n ) )
def call = fn io (g: overload (fn io (b: bool): string, fn io (n: null): string)): string -> ( g(true) + "|" + g(null) )
assert(call(wide) == "bn:true|bn:null")
```

## Case 22

```babble
# skip interpreter-lean: unsupported: 'overload'
def anyS = overload ( fn io (x: any): string -> ( "any:" + x ), fn (n: null): string -> ( "null" ) )
def callI = fn io (g: overload (fn io (n: int): string, fn io (s: string): string)): string -> ( g(3) + "|" + g("hi") )
assert(callI(anyS) == "any:3|any:hi")
```

## Case 23

```babble
# skip interpreter-lean: unsupported: 'overload'
def anyS = overload ( fn io (x: any): string -> ( "any:" + x ), fn (n: null): string -> ( "null" ) )
def callB = fn io (g: overload (fn io (b: bool): string, fn io (n: null): string)): string -> ( g(true) + "|" + g(null) )
assert(callB(anyS) == "any:true|null")
```

## Case 24

```babble
# skip interpreter-lean: unsupported: 'overload'
def ovArr = overload (
    fn (xs: array of int): string -> ( "ai:" + xs.size() ),
    fn (xs: array of double): string -> ( "ad:" + xs.size() ),
    fn (xs: array of string): string -> ( "as:" + xs.size() )
)
assert(ovArr(array.of(1, 2)) == "ai:2" and ovArr(array.of(1.0)) == "ad:1" and ovArr(array.of("a")) == "as:1")
```

## Case 25

```babble
# skip interpreter-lean: unsupported: 'overload'
def ovFn = overload (
    fn (f: fn (x: int): int): string -> ( "f1:" + f(5) ),
    fn (f: fn (x: int, y: int): int): string -> ( "f2:" + f(2, 3) )
)
assert(ovFn(fn (x: int): int -> ( x + 1 )) == "f1:6" and ovFn(fn (x: int, y: int): int -> ( x + y )) == "f2:5")
```

## Case 26

```babble
# skip interpreter-lean: unsupported: 'overload'
def ovLists = overload ( fn (xs: list of int): string -> ( "li:" + xs.size() ), fn (xs: list of string): string -> ( "ls:" + xs.size() ) )
assert(ovLists(list(1, 2)) == "li:2" and ovLists(list("a")) == "ls:1")
```

## Case 27

```babble
# skip interpreter-lean: unsupported: 'overload'
def ovFrozen = overload ( fn (xs: shared list of int): string -> ( "fl:" + xs.size() ), fn (n: int): string -> ( "i:" + n ) )
assert(ovFrozen(freeze(list(1, 2, 3))) == "fl:3" and ovFrozen(9) == "i:9")
```

## Case 28

```babble
# skip interpreter-lean: unsupported: 'overload'
def ovEntry = overload (
    fn (e: entry of (int, string)): string -> ( "ei:" + e.getKey() ),
    fn (e: entry of (string, int)): string -> ( "es:" + e.getKey() )
)
assert(ovEntry(entry(7, "k")) == "ei:7" and ovEntry(entry("k", 7)) == "es:k")
```

## Case 29

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'overload'
# skip wasm: not portable: java.lang.StringBuilder
def ovJava = overload ( fn io (c: java.lang.CharSequence): string -> ( "cs:" + c.length() ), fn (s: string): string -> ( "s:" + s ) )
def ovRest = overload ( fn (h: int, xs: int...): string -> ( "ri" ), fn (h: string, xs: string...): string -> ( "rs" ) )
assert(ovJava(java.lang.StringBuilder("abc")) == "cs:3" and ovJava("ok") == "s:ok" and ovRest(1, 2) == "ri" and ovRest("a", "b") == "rs")
```

## Case 30

```babble
# skip interpreter-lean: unsupported: 'overload'
def ovKw = overload (
    fn (a: int, ..., tag: string = "x"): string -> ( "k1:" + a + ":" + tag ),
    fn (a: string, ..., tag: string = "y"): string -> ( "k2:" + a + ":" + tag )
)
assert(ovKw(1) == "k1:1:x" and ovKw(1, tag: "z") == "k1:1:z" and ovKw("a", tag: "w") == "k2:a:w")
```

## Case 31

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'overload'
def ovBound = overload (
    fn (a: int, b: int): string -> ( "bi:" + (a + b) ),
    fn of (T: java.lang.Comparable of T) (a: T, b: T): string -> ( "bc:" + a.compareTo(b) )
)
assert(ovBound(2, 3) == "bi:5" and ovBound("a", "b") == "bc:-1")
```

## Case 32

```babble
# skip interpreter-lean: unsupported: float literal
def num = overload ( fn (n: int): string -> ( "i:" + n ), fn (d: double): string -> ( "d:" + d ), fn io (x: any): string -> ( "a:" + x ) )
def go = fn io (g: overload (fn io (b: byte): string, fn io (f: float): string, fn io (s: string): string)): string -> ( g(byte(1)) + "|" + g(1.5f) + "|" + g("ok") )
assert(go(num) == "i:1|d:1.5|a:ok")
```

## Case 33

```babble
# skip interpreter-lean: unsupported: float literal
def go = fn io (g: overload (fn io (b: byte): string, fn io (f: float): string, fn io (s: string): string)): string -> ( g(byte(1)) + "|" + g(1.5f) + "|" + g("ok") )
def one = fn io (x: any?): string -> ( "one:" + x )
assert(go(one) == "one:1|one:1.5|one:ok")
```

## Case 34

```babble
# skip interpreter-lean: unsupported: 'overload'
def ov = overload (
    fn (a: int, b: int = 10): string -> ( "ab:" + a + "," + b ),
    fn (f: fn (x: int): int): string -> ( "fn:" + f(4) )
)
assert(ov(b: 2, a: 1) == "ab:1,2" and ov(5) == "ab:5,10" and ov(fn (x) -> ( x * 3 )) == "fn:12")
```

## Case 35

```babble
# skip interpreter-lean: unsupported: 'overload'
def ov = overload (
    fn (n: int): string -> ( "i:" + n ),
    fn (s: string, xs: int...): string -> ( var t = 0; for x in xs do ( t += x ); s + ":" + t )
)
assert(ov("sum", 1, 2, 3) == "sum:6" and ov("sp", ...list(4, 5)) == "sp:9")
```

## Case 36

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interfaces
def CompCls = class (def n: int) implements java.lang.Comparable of CompCls ( def compareTo = fn (o: CompCls): int -> ( this.n - o.n ) )
def ovComp = overload ( fn (c: CompCls): string -> ( "cls:" + c.n ), fn (c: java.lang.Comparable of CompCls): string -> ( "cmp" ) )
assert(ovComp(CompCls(7)) == "cls:7")
```

## Case 37

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'type'
# skip wasm: not portable: java.util.ArrayList
def AL = type java.util.ArrayList of int
def ov = overload ( fn (xs: AL): string -> ( "al:" + xs.size() ), fn (xs: list of int): string -> ( "l:" + xs.size() ), fn (xs: java.lang.Iterable of int): string -> ( "it" ) )
def al: mut AL = java.util.ArrayList(); al.add(1); def li: list of int = al; def it: java.lang.Iterable of int = al
assert(ov(al) == "al:1" and ov(li) == "l:1" and ov(it) == "it")
```

## Case 38

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'overload'
# skip wasm: not portable: array of java.lang.CharSequence
def ovArrCov = overload (
    fn (xs: array of string): string -> ( "as:" + xs.size() ),
    fn (xs: array of java.lang.CharSequence): string -> ( "acs:" + xs.size() )
)
def csArr: array of mut java.lang.CharSequence = (array of mut java.lang.CharSequence).of(java.lang.StringBuilder("a"))
assert(ovArrCov(array.of("a", "b")) == "as:2" and ovArrCov(csArr) == "acs:1")
```

## Generic alternative T accepts the whole union statically without splitting

```babble
# skip babblebabble: behaves differently at run time: dispatches overloads by run-time class, not static type
# skip interpreter-lean: unsupported: 'overload'
def gen = overload ( fn (n: null): string -> ( "null" ), fn (n: int): string -> ( "int:" + n ), fn of T io (x: T): string -> ( "gen:" + x ) )
def run = fn io (x: int | string | null): string -> ( gen(x) )
assert(run(null) == "gen:null" and run(5) == "gen:5" and run("hi") == "gen:hi")
```

## Case 40

```babble
def exactSetFn: overload (fn (n: int): string, fn (s: string): string) = fn (x: int | string): string -> ( "both:" + x )
assert(exactSetFn(1) == "both:1" and exactSetFn("a") == "both:a")
```

## Case 41

```babble
# skip interpreter-lean: unsupported: 'overload'
def uSet = overload ( fn (x: int | string): string -> ( "u:" + x ), fn (x: Shape): string -> ( "s:" + x.area() ) )
def callU = fn (g: overload (fn (x: int | string): string, fn (x: Shape & Named): string)): string -> ( g(1) + "|" + g("s") + "|" + g(NamedCircle(2.0, "c")) )
assert(callU(uSet) == "u:1|u:s|s:12.0")
```

## Case 42

```babble
# skip interpreter-lean: unsupported: 'overload'
def iSet = overload ( fn (x: Shape & Named): string -> ( "sn:" + x.name() ), fn (x: int): string -> ( "i:" + x ) )
def callI = fn (g: overload (fn (x: Shape & Named): string, fn (x: int): string)): string -> ( g(NamedCircle(2.0, "c")) + "|" + g(9) )
assert(callI(iSet) == "sn:c|i:9")
```

## Case 43

```babble
# skip interpreter-lean: virtual modules
def shapes = import("ov_shapes.ba")
def area = overload ( shapes.area, fn (sq: Square): double -> ( sq.s * sq.s ) )
assert(shapes.area(shapes.Circle(2.0)) == 12.0)
assert(area(shapes.Circle(2.0)) == 12.0 and area(5) == 5.0 and area(Square(4.0)) == 16.0)
```

## Case 44

```babble
# babble session
# skip wasm, interpreter-babble-wasm-o2: session case (no Wasm REPL)
# skip interpreter-lean: session
def f = overload ( fn (n: int): string -> ( "i:" + n ), fn (s: string): string -> ( "s:" + s ) )
assert(f(1) == "i:1" and f("a") == "s:a")
```

```babble
# babble session
def f2 = overload ( f, fn (b: bool): string -> ( "b:" + b ) )
assert(f2(2) == "i:2" and f2(true) == "b:true")
```

```babble
# babble session
def f = overload ( f2, fn (d: double): string -> ( "d:" + d ) )
assert(f(1.5) == "d:1.5" and f(false) == "b:false")
```

## Error: Function bad violates pure guarantee (performs I/O or external mutati...

```babble
# skip interpreter-lean: expects a front-end error
def action = overload ( fn (n: int): int -> ( n + 1 ), fn io (s: string): int -> ( println(s); s.length() ) )
def bad = fn (s: string): int -> ( action(s) )
```

```diagnostic
error[E0301]: Function bad violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:11:11
   |
11 | def bad = fn (s: string): int -> ( action(s) )
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Ambiguous overloads of f: f(int, int) fits fn (a: int, b: double) ...

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def f = overload ( fn (a: int, b: double): int -> ( 1 ), fn (a: double, b: int): int -> ( 2 ) )
```

```diagnostic
error[E0108]: Ambiguous overloads of f: f(int, int) fits fn (a: int, b: double): int and fn (a: double, b: int): int
  --> <input>:10:9
   |
10 | def f = overload ( fn (a: int, b: double): int -> ( 1 ), fn (a: double, b: int): int -> ( 2 ) )
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Ambiguous overloads of f: f(int) fits fn (a: int): int and fn (a :...

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def f = overload ( fn (a: int): int -> ( 1 ), fn (a: int, b: int = 0): int -> ( 2 ) )
```

```diagnostic
error[E0108]: Ambiguous overloads of f: f(int) fits fn (a: int): int and fn (a: int, b: int = ...): int
  --> <input>:10:9
   |
10 | def f = overload ( fn (a: int): int -> ( 1 ), fn (a: int, b: int = 0): int -> ( 2 ) )
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Ambiguous overloads of f: f(int) fits fn (a: int): int and fn (xs ...

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def f = overload ( fn (a: int): int -> ( 1 ), fn (xs: int...): int -> ( 2 ) )
```

```diagnostic
error[E0108]: Ambiguous overloads of f: f(int) fits fn (a: int): int and fn (xs: int...): int
  --> <input>:10:9
   |
10 | def f = overload ( fn (a: int): int -> ( 1 ), fn (xs: int...): int -> ( 2 ) )
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Ambiguous overloads of f: f(Shape & Named) fits fn (s: Shape): str...

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def f = overload ( fn (s: Shape): string -> ( "s" ), fn (n: Named): string -> ( "n" ) )
```

```diagnostic
error[E0108]: Ambiguous overloads of f: f(Shape & Named) fits fn (s: Shape): string and fn (n: Named): string
  --> <input>:10:9
   |
10 | def f = overload ( fn (s: Shape): string -> ( "s" ), fn (n: Named): string -> ( "n" ) )
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Cannot dispatch f on list of int | list of string: its alternatives ...

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def f = overload ( fn (xs: list of int): string -> ( "i" ), fn (xs: list of string): string -> ( "s" ) )
def g = fn (xs: list of int | list of string): string -> ( f(xs) )
```

```diagnostic
error[E0201]: Cannot dispatch f on list of int | list of string: its alternatives are not told apart at runtime
  --> <input>:11:60
   |
11 | def g = fn (xs: list of int | list of string): string -> ( f(xs) )
   |                                                            ^^^^^
```

## Error: Cannot apply type arguments to an overload set: f

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def f = overload ( fn (n: int): int -> ( n ), fn of T (t: T): T -> ( t ) )
f of string
```

```diagnostic
error[E0208]: Cannot apply type arguments to an overload set: f
  --> <input>:11:6
   |
11 | f of string
   |      ^^^^^^
```

## Error: Missing type: x

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def f = overload ( fn (x): int -> ( 1 ), fn (s: string): int -> ( 2 ) )
```

```diagnostic
error[E0202]: Missing type: x
  --> <input>:10:24
   |
10 | def f = overload ( fn (x): int -> ( 1 ), fn (s: string): int -> ( 2 ) )
   |                        ^
```

## Error: Missing type: x (2)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def run = overload ( fn (f: fn (x: int): int): int -> ( f(1) ), fn (f: fn (x: string): string): string -> ( f("a") ) )
run(fn (x) -> ( 1 ))
```

```diagnostic
error[E0202]: Missing type: x
  --> <input>:11:9
   |
11 | run(fn (x) -> ( 1 ))
   |         ^
```

## Error: Ambiguous call to f for (...set of int): candidates are (xs: list o...

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def f = overload ( fn (xs: list of int): int -> ( xs.size() ), fn (xs: array of int): int -> ( xs.size() ) )
f(...set(1, 2))
```

```diagnostic
error[E0221]: Ambiguous call to f for (...set of int): candidates are (xs: list of int), (xs: array of int)
  --> <input>:11:1
   |
11 | f(...set(1, 2))
   | ^^^^^^^^^^^^^^^
```

## Error: No applicable overload of area for (Triangle): candidates are (c: C...

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def Triangle = record (b: double)
def area = overload ( fn (c: Circle): double -> ( c.r ), fn (s: Square): double -> ( s.s ) )
area(Triangle(1.0))
```

```diagnostic
error[E0221]: No applicable overload of area for (Triangle): candidates are (c: Circle), (s: Square)
  --> <input>:12:1
   |
12 | area(Triangle(1.0))
   | ^^^^^^^^^^^^^^^^^^^
```

## Error: Ambiguous overloads of badKw: badKw(int, b: int) fits fn (a: int, ....

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def badKw = overload (
    fn (a: int, ..., b: double = 1.0, c: int = 2): double -> ( a + b + c ),
    fn (a: double, ..., b: int = 3, c: int = 4): double -> ( a + b + c )
)
badKw(1, b: 2)
```

```diagnostic
error[E0108]: Ambiguous overloads of badKw: badKw(int, b: int) fits fn (a: int, ..., b: double = ..., c: int = ...): double and fn (a: double, ..., b: int = ..., c: int = ...): double
  --> <input>:10:13
   |
10 | | def badKw = overload (
11 | |     fn (a: int, ..., b: double = 1.0, c: int = 2): double -> ( a + b + c ),
12 | |     fn (a: double, ..., b: int = 3, c: int = 4): double -> ( a + b + c )
13 | | )
   | |^
```

## Error: Ambiguous overloads of badRest: badRest(int) fits fn (xs: int...) :...

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def badRest = overload ( fn (xs: int...): int -> ( 1 ), fn (a: int, xs: double...): int -> ( 2 ) )
badRest(1)
```

```diagnostic
error[E0108]: Ambiguous overloads of badRest: badRest(int) fits fn (xs: int...): int and fn (a: int, xs: double...): int
  --> <input>:10:15
   |
10 | def badRest = overload ( fn (xs: int...): int -> ( 1 ), fn (a: int, xs: double...): int -> ( 2 ) )
   |               ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Ambiguous overloads of badBJ: badBJ(Named & java.lang.CharSequence) ...

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def badBJ = overload ( fn (x: Named): string -> ( "n" ), fn (x: java.lang.CharSequence): string -> ( "cs" ) )
badBJ
```

```diagnostic
error[E0108]: Ambiguous overloads of badBJ: badBJ(Named & java.lang.CharSequence) fits fn (x: Named): string and fn (x: java.lang.CharSequence): string
  --> <input>:10:13
   |
10 | def badBJ = overload ( fn (x: Named): string -> ( "n" ), fn (x: java.lang.CharSequence): string -> ( "cs" ) )
   |             ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Ambiguous overloads of badJJ: badJJ(java.lang.CharSequence & java.la...

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def badJJ = overload ( fn (x: java.lang.CharSequence): string -> ( "cs" ), fn (x: java.lang.Comparable of string): string -> ( "cmp" ) )
badJJ
```

```diagnostic
error[E0108]: Ambiguous overloads of badJJ: badJJ(java.lang.CharSequence & java.lang.Comparable of string) fits fn (x: java.lang.CharSequence): string and fn (x: java.lang.Comparable(string)): string
  --> <input>:10:13
   |
10 | def badJJ = overload ( fn (x: java.lang.CharSequence): string -> ( "cs" ), fn (x: java.lang.Comparable of string): string -> ( "cmp" ) )
   |             ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Ambiguous overloads of badFnOv: badFnOv(fn (x: int, y: double): i...

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def badFnOv = overload (
    fn (f: fn (x: int, y: double): int): int -> ( f(1, 2.0) ),
    fn (f: fn (x: double, y: int): int): int -> ( f(1.0, 2) )
)
badFnOv
```

```diagnostic
error[E0108]: Ambiguous overloads of badFnOv: badFnOv(fn (x: int, y: double): int) fits fn (f: (x: int, y: double): int): int and fn (f: (x: double, y: int): int): int
  --> <input>:10:15
   |
10 | | def badFnOv = overload (
11 | |     fn (f: fn (x: int, y: double): int): int -> ( f(1, 2.0) ),
12 | |     fn (f: fn (x: double, y: int): int): int -> ( f(1.0, 2) )
13 | | )
   | |^
```

## Error: Ambiguous overloads of badNull: badNull(int, int) fits fn (a: int?,...

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def badNull = overload ( fn (a: int?, b: int): int -> ( b ), fn (a: int, b: int?): int -> ( a ) )
badNull
```

```diagnostic
error[E0108]: Ambiguous overloads of badNull: badNull(int, int) fits fn (a: int?, b: int): int and fn (a: int, b: int?): int
  --> <input>:10:15
   |
10 | def badNull = overload ( fn (a: int?, b: int): int -> ( b ), fn (a: int, b: int?): int -> ( a ) )
   |               ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Ambiguous overloads of badAny: badAny(int, int) fits fn (a: any, b ...

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def badAny = overload ( fn (a: any, b: int): int -> ( b ), fn (a: int, b: any): int -> ( a ) )
badAny
```

```diagnostic
error[E0108]: Ambiguous overloads of badAny: badAny(int, int) fits fn (a: any, b: int): int and fn (a: int, b: any): int
  --> <input>:10:14
   |
10 | def badAny = overload ( fn (a: any, b: int): int -> ( b ), fn (a: int, b: any): int -> ( a ) )
   |              ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Target selection and union split on a non-exact overload-set parameter

```babble
# skip interpreter-lean: unsupported: 'overload'
def wide = overload ( fn (n: int): string -> ( "i:" + n ), fn (s: string): string -> ( "s:" + s ), fn (b: bool): string -> ( "b" ) )
def use = fn (g: overload (fn (int): string, fn (string): string), x: int | string): string -> (
    def fi: fn (int): string = g
    fi(1) + "|" + g(x)
)
assert(use(wide, 2) == "i:1|i:2" and use(wide, "a") == "i:1|s:a")
```

## Union split on nullable int? dispatches int vs null across disjoint siblings

```babble
# skip interpreter-lean: unsupported: 'overload'
def tagOpt = overload (
    fn (n: int): string -> ( "i:" + n ),
    fn (s: string?): string -> ( if s == null then ( "none" ) else ( "s:" + s ) )
)
def go = fn (v: int?): string -> ( tagOpt(v) )
assert(go(7) == "i:7" and go(null) == "none")
```

## Union split with spread adaptation alongside a non-spread union argument

```babble
# skip interpreter-lean: unsupported: 'overload'
def mix = overload (
    fn (n: int, xs: list of int): string -> ( "i:" + n + ":" + xs.size() ),
    fn (s: string, xs: array of int): string -> ( "s:" + s + ":" + xs.size() )
)
def go = fn (k: int | string, src: array of int): string -> ( mix(k, ...src) )
def a = array.of(10, 20)
assert(go(3, a) == "i:3:2" and go("hi", a) == "s:hi:2")
```

## Overload dispatched at run time on a nullable union argument

```babble
# skip interpreter-lean: unsupported: 'overload'
def f = overload(fn (x: string?): string -> ( "s" ), fn (x: int): string -> ( "i" ))
def g = fn (v: int | string?): string -> ( f(v) )
println(g(null) + g(1) + g("x"))
```

```stdout
sis
```

## Overload dispatched at run time, non-null alternative first

```babble
# skip interpreter-lean: unsupported: 'overload'
def f = overload(fn (x: int): string -> ( "i" ), fn (x: string?): string -> ( "s" ))
def g = fn (v: int | string?): string -> ( f(v) )
println(g(null) + g(1) + g("x"))
```

```stdout
sis
```

## Overload dispatched at run time with a spread argument

```babble
# skip interpreter-lean: unsupported: variadic parameters
def sum = fn (xs: int...): int -> ( var s = 0; for x in xs do ( s += x ); s )
def f = overload(fn (a: int, xs: int...): int -> ( a + sum(...xs) ), fn (a: string, xs: int...): int -> ( a.length() * 10 + sum(...xs) ))
def g = fn (u: int | string): int -> ( f(u, ...list(1, 2)) )
println(g(5) + g("ab"))
```

```stdout
31
```

## Overload dispatched at run time, spreading functions into a Java functional rest parameter

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: variadic parameters
# skip wasm: not portable: java.util.function.IntUnaryOperator.applyAsInt
def run = fn io (a: int, ops: mut shared java.util.function.IntUnaryOperator...): int -> (
    var v = a
    for op in ops do ( v = op.applyAsInt(v) )
    v
)
def f = overload(run, fn io (a: string, ops: mut shared java.util.function.IntUnaryOperator...): int -> ( a.length() ))
def g = fn io (u: int | string): int -> ( f(u, ...list(fn (x: int): int -> ( x * 2 ))) )
println(g(5) + g("abc"))
```

```stdout
13
```

## Imported record method overload called with each alternative's argument

The method is selected across the module boundary, so every backend must read `r.scale` as the
whole overload set before picking an alternative (Wasm used to read a single alternative).

```babble
# babble module=ov_rect.ba
export def Rect = record (w: double) (
    def scale = overload (
        fn (k: double): Rect -> ( Rect(this.w * k) ),
        fn (r: Rect): Rect -> ( Rect(this.w * r.w) ),
        fn (s: string): Rect -> ( Rect(this.w + s.length()) )
    )
)
```

```babble
# skip interpreter-lean: virtual modules
def r = import("ov_rect.ba").Rect(3.0)
assert(r.scale(2.0).w == 6.0)
assert(r.scale(r).w == 9.0)
assert(r.scale("ab").w == 5.0)
```

## Imported record method overload read as a value

```babble
# babble module=ov_rect.ba
export def Rect = record (w: double) (
    def scale = overload (
        fn (k: double): Rect -> ( Rect(this.w * k) ),
        fn (s: string): Rect -> ( Rect(this.w + s.length()) )
    )
)
```

```babble
# skip interpreter-lean: virtual modules
def s = import("ov_rect.ba").Rect(1.0).scale
assert(s(2.0).w == 2.0)
assert(s("abc").w == 4.0)
```
