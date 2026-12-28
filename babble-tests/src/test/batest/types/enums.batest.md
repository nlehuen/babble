# Enums (`BIP056`)

First-class algebraic `enum` declarations: symbolic and value-backed enums, aliases,
built-in members (`name`, `ordinal`, `value`, `values`, `valueOf`, `fromValue`, `compareTo`),
methods, `static` blocks, interfaces, discrete `EnumRange`, `match` exhaustiveness, and
diagnostics.

## Symbolic enum identity, `name`, `ordinal`, and `toString`

```babble
def Color = enum ( def RED; def GREEN; def BLUE )
println(Color.RED.name)
println(Color.RED.ordinal)
println(Color.BLUE.ordinal)
println(Color.RED == Color.RED)
println(Color.RED != Color.BLUE)
println(Color.RED.toString())
```

```stdout
RED
0
2
true
true
RED
```

## Symbolic enum ordering, `compareTo`, `values`, and `valueOf`

```babble
# skip interpreter-lean: unsupported: enum values() list
def Color = enum ( def RED; def GREEN; def BLUE )
println(Color.RED < Color.GREEN)
println(Color.BLUE > Color.RED)
println(Color.GREEN <= Color.GREEN)
println(Color.RED.compareTo(Color.BLUE) < 0)
println(Color.values().size())
println(Color.valueOf("GREEN") == Color.GREEN)
println(Color.valueOf("NOPE") == null)
```

```stdout
true
true
true
true
3
true
true
```

## `values` called, indexed and iterated inside a function stays deterministic

`values()` returns a `const shared` list, so functions that call it, index it or loop over it
stay deterministic.

```babble
# skip interpreter-lean: unsupported: enum values() list
def Color = enum ( def RED; def GREEN; def BLUE )
def count = fn (): int -> (Color.values().size())
def last = fn (): Color -> (Color.values().get(2))
def names = fn (): string -> (
    var out = ""
    for c in Color.values() do (out = out + c.name)
    out
)
assert(count() == 3)
assert(last() == Color.BLUE)
assert(names() == "REDGREENBLUE")
```

## Value-backed `int` and `string` enums and `fromValue`

```babble
def Http = enum of int ( def OK = 200; def NOT_FOUND = 404 )
def Dir = enum of string ( def NORTH = "N"; def SOUTH = "S" )
println(Http.OK.value)
println(Http.fromValue(404) == Http.NOT_FOUND)
println(Http.fromValue(999) == null)
println(Dir.NORTH.value)
println(Dir.fromValue("S") == Dir.SOUTH)
println(Dir.fromValue("X") == null)
```

```stdout
200
true
true
N
true
true
```

## Value-backed `bool`, `long`, and `char` enums

```babble
# skip interpreter-lean: unsupported: char literal
def Flag = enum of bool ( def OFF = false; def ON = true )
def Key = enum of char ( def UP = 'u'; def DOWN = 'd' )
def Big = enum of long ( def A = 10L; def B = 20L )
println(Flag.fromValue(false) == Flag.OFF)
println(Key.fromValue('d') == Key.DOWN)
println(Big.fromValue(20L) == Big.B)
```

```stdout
true
true
true
```

## Aliases share identity, canonical name, and ordinal

```babble
# skip interpreter-lean: unsupported: enum values() list
def Color = enum (
    def GRAY
    def GREY = GRAY
    def RED
    def CRIMSON = RED
)
println(Color.GREY == Color.GRAY)
println(Color.GREY.name)
println(Color.GREY.ordinal)
println(Color.values().size())
println(Color.valueOf("GREY") == Color.GRAY)
println(Color.valueOf("CRIMSON") == Color.RED)
```

```stdout
true
GRAY
0
2
true
true
```

## Runtime initializers and earlier-constant references

```babble
def BASE = 100
def Code = enum of int (
    def A = BASE + 1
    def B = A.value + 10
    def C = B.value * 2
)
println(Code.A.value)
println(Code.B.value)
println(Code.C.value)
println(Code.fromValue(111) == Code.B)
println(Code.fromValue(222) == Code.C)
```

```stdout
101
111
222
true
true
```

## Runtime duplicate value throws `BabbleException`

```babble
def makeVal = fn (x: int): int -> ( x )
def Dup = enum of int (
    def A = makeVal(10)
    def B = makeVal(10)
)
```

```error
Duplicate enum value: 10
```

## Instance methods, custom `toString`, and Babble interfaces

```babble
def N = interface ( def name: string; def ordinal: int; def desc: fn(): string )
def P = enum of int implements N (
    def LOW = 1; def HIGH = 3
    def desc = fn (): string -> ( this.name + "=" + this.value )
    def toString = fn (): string -> ( "P(" + this.name + ")" )
)
def f = fn (n: N): string -> ( n.name + "#" + n.ordinal + ":" + n.desc() )
println(f(P.HIGH))
println(P.LOW.toString())
```

```stdout
HIGH#1:HIGH=3
P(LOW)
```

## Enum `static` block accesses constants

```babble
def Level = enum (
    def LOW
    def MID
    def HIGH
) static (
    def DEFAULT = MID
    def isHigh = fn (x: Level): bool -> ( x == HIGH )
)
println(Level.DEFAULT == Level.MID)
println(Level.isHigh(Level.HIGH))
println(Level.isHigh(Level.LOW))
```

```stdout
true
true
false
```

## Enum `static` block alongside aliases

A `static` block sees aliases too, typed as the enum itself, in symbolic and value-backed enums.

```babble
def Color = enum (
    def RED
    def GRAY
    def GREY = GRAY
) static (
    def DEFAULT = GRAY
    def SPELLED: Color = GREY
)
def Size = enum of int (
    def S = 1
    def M = 2
    def MEDIUM = M
) static ( def total = fn (): int -> ( S.value + MEDIUM.value ) )
println(Color.DEFAULT == Color.GREY)
println(Color.SPELLED.name)
println(Size.total())
```

```stdout
true
GRAY
3
```

## Enum declared in a function reads its own names from its `static` block

Constants, aliases, and `this` belong to the enum, not to the enclosing function, so they are not
captures; a file-level name is not a capture either.

```babble
def outer = 5
def f = fn volatile (k: int): int -> (
    def K = enum of int ( def X = 1; def Y = X ) static (
        def a = Y.value
        def b = this.a + this.X.value
        def c = fn (x: int): int -> ( x + outer )
    )
    K.c(K.b) + k
)
println(f(10))
```

```stdout
17
```

## Discrete `EnumRange` (`..`, `..<`, `in`, `.step`, `.reversed`, `for`)

```babble
# skip interpreter-lean: unsupported: range of object
def Day = enum ( def MON; def TUE; def WED; def THU; def FRI; def SAT; def SUN )
def work = Day.MON..Day.FRI
println(Day.WED in work)
println(Day.SAT in work)
println(work.isEmpty())
var a = ""
for d in (Day.MON..Day.FRI).step(2) do ( a = a + d.name + "," )
println(a)
var b = ""
for d in (Day.MON..<Day.THU).reversed() do ( b = b + d.name + "," )
println(b)
```

```stdout
true
false
false
MON,WED,FRI,
WED,TUE,MON,
```

## Exhaustive `match` with aliases, ranges, and relational patterns

```babble
# skip interpreter-lean: unsupported: 'match'
def Day = enum ( def MON; def TUE; def WED; def THU; def FRI; def SAT; def SUN; def MONDAY = MON )
def kind = fn (d: Day): string -> (
    match d
    case Day.MONDAY then ("start")
    case Day.TUE..Day.THU then ("mid")
    case Day.FRI then ("fri")
    case > Day.FRI then ("wknd")
)
println(kind(Day.MON))
println(kind(Day.WED))
println(kind(Day.FRI))
println(kind(Day.SUN))
```

```stdout
start
mid
fri
wknd
```

## Exhaustive `match` switch table on enum constants

```babble
# skip interpreter-lean: unsupported: 'match'
def Day = enum ( def MON; def TUE; def WED; def THU )
def num = fn (d: Day): int -> (
    match d
    case Day.MON then (1)
    case Day.TUE then (2)
    case Day.WED then (3)
    case Day.THU then (4)
)
println(num(Day.MON))
println(num(Day.WED))
println(num(Day.THU))
```

```stdout
1
3
4
```

## Exhaustive `match` on nullable enum

```babble
# skip interpreter-lean: unsupported: 'match'
def Day = enum ( def MON; def TUE; def WED; def THU )
def opt = fn (d: Day?): string -> (
    match d
    case null then ("none")
    case Day.MON or Day.THU then ("edge")
    else (d.name)
)
println(opt(null))
println(opt(Day.THU))
println(opt(Day.TUE))
```

```stdout
none
edge
TUE
```

## Dynamic `any`, `is`, `as`, and first-class static method values

```babble
# skip interpreter-lean: unsupported: 'is'
def Suit = enum of string ( def HEARTS = "H"; def SPADES = "S" )
def x: any = Suit.HEARTS
println(x is Suit)
println(x is Comparable)
def s = x as Suit
println(s.name + ":" + s.value)
def lookup = Suit.valueOf
println(lookup("SPADES") == Suit.SPADES)
def byVal = Suit.fromValue
println(byVal("H") == Suit.HEARTS)
```

```stdout
true
true
HEARTS:H
true
true
```

## Compile-time diagnostic: non-exhaustive `match`

```babble
# skip interpreter-lean: expects a front-end error
def Color = enum ( def RED; def GREEN; def BLUE )
def f = fn (c: Color): int -> (
    match c
    case Color.RED then (1)
    case Color.GREEN then (2)
)
```

```diagnostic
error[E0410]: Non-exhaustive match: missing Color.BLUE
  --> <input>:3:5
   |
 3 | |     match c
 4 | |     case Color.RED then (1)
 5 | |     case Color.GREEN then (2)
   | |^
   |
   = help: add a matching arm for Color.BLUE or an 'else' branch
```

## Compile-time diagnostic: `float` / `double` backing type rejected

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def Bad = enum of double ( def A = 1.0 )
```

```diagnostic
error[E0123]: Enum backing type cannot be float or double: double
  --> <input>:1:19
   |
 1 | def Bad = enum of double ( def A = 1.0 )
   |                   ^^^^^^
```

## Compile-time diagnostic: cross-integral duplicate literal

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Bad = enum of int | long (
    def A = 1
    def B = 1L
)
```

```diagnostic
error[E0102]: Duplicate enum value: 1 (already used by A). To define an alias, write 'def B = A'
  --> <input>:3:13
   |
 3 |     def B = 1L
   |             ^^
```

## Compile-time diagnostic: capture rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def make = fn (x: int) -> (
    def E = enum of int ( def A = x )
    E
)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0123]: Enum cannot capture enclosing variable: x
  --> <input>:2
   |
 2 |     def E = enum of int ( def A = x )
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Value-backed `byte` and `short` enums

```babble
# skip interpreter-lean: unsupported: type byte
def B = enum of byte ( def Z = byte(0); def O = byte(1) )
def S = enum of short ( def LO = short(1); def HI = short(9) )
assert(B.fromValue(byte(1)) == B.O and B.Z.value == byte(0))
assert(S.fromValue(short(9)) == S.HI and S.LO.value == short(1))
```

## Value-backed `record` and `list` enums

```babble
# skip interpreter-lean: unsupported: 'list'
def Pt = record (x: int, y: int)
def V = enum of Pt ( def ORIGIN = Pt(0, 0); def UNIT = Pt(1, 0) )
def L = enum of list of int ( def EMPTY = list(); def ONE = list(1) )
assert(V.fromValue(Pt(1, 0)) == V.UNIT and V.fromValue(Pt(2, 2)) == null)
assert(L.fromValue(list(1)) == L.ONE and L.fromValue(list(2)) == null)
```

## Chained aliases, overloaded methods, and default interface methods

```babble
# skip interpreter-lean: unsupported: 'overload'
def Base = interface (
    def tag = fn (): string -> ( "base" )
)
def E = enum implements Base (
    def A; def B = A; def C = B
    def fmt = overload (
        fn (): string -> ( this.name ),
        fn (p: string): string -> ( p + ":" + this.name )
    )
)
assert(E.C == E.A and E.valueOf("C") == E.A)
assert(E.A.fmt() == "A" and E.A.fmt("k") == "k:A" and E.A.tag() == "base")
```

## Cross-module exported enum with `match`, `fromValue`, and `EnumRange`

```babble
# babble module=colors.ba
export def Color = enum of string (
    def RED = "#f00"
    def GREEN = "#0f0"
    def BLUE = "#00f"
)
```

```babble
# skip interpreter-lean: stuck: No such name: import
def colors = import("colors.ba")
def C = colors.Color
assert(C.values().size() == 3)
assert(C.fromValue("#0f0") == C.GREEN)
var out = ""
for c in C.RED..C.BLUE do ( out = out + c.name + ":" )
assert(out == "RED:GREEN:BLUE:")
```

## `EnumRange` inspection (`start`, `end`, `inclusive`, `equals`, `hashCode`, `toString`, empty)

```babble
# skip interpreter-lean: unsupported: range of object
def D = enum ( def A; def B; def C; def D )
def r = D.A..D.C
def r2 = (D.A..D.C).step(2).reversed()
assert(r.start() == D.A and r.end() == D.C and r.inclusive())
assert(r == (D.A..D.C) and r.hashCode() == (D.A..D.C).hashCode())
assert(r.toString() == "A..C")
assert(r2.toString() == "(A..C).step(2).reversed()")
assert((D.C..D.A).isEmpty() and (D.B..<D.B).isEmpty())
```

## Java interface implementation on an enum

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interfaces
# skip wasm: not portable: java.util.function.IntUnaryOperator.applyAsInt
def Op = enum of int implements java.util.function.IntUnaryOperator (
    def ADD1 = 1
    def ADD10 = 10
    def applyAsInt = fn (x: int): int -> ( x + this.value )
)
assert(Op.ADD1.andThen(Op.ADD10).applyAsInt(5) == 16)
```

## Compile-time diagnostic: empty enum rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Empty = enum ()
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0123]: Enum must declare at least one constant
  --> <input>:1
   |
 1 | def Empty = enum ()
   | ^^^^^^^^^^^^^^^^^^^
```

## Compile-time diagnostic: `var` field in enum body rejected

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def Bad = enum ( def A; var x = 1 )
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0123]: Enum cannot declare mutable fields: x
  --> <input>:1
   |
 1 | def Bad = enum ( def A; var x = 1 )
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Compile-time diagnostic: `init` constructor in enum body rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Bad = enum ( def A; init () -> ( null ) )
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0123]: Enum cannot declare init constructors
  --> <input>:1
   |
 1 | def Bad = enum ( def A; init () -> ( null ) )
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Compile-time diagnostic: `private` constant rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Bad = enum ( private def A )
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0123]: Enum constant cannot be private: A
  --> <input>:1
   |
 1 | def Bad = enum ( private def A )
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Compile-time diagnostic: type annotation on enum constant rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Bad = enum of int ( def A: int = 1 )
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0123]: Enum constant cannot have a type annotation: A
  --> <input>:1
   |
 1 | def Bad = enum of int ( def A: int = 1 )
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Compile-time diagnostic: reserved member name rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Bad = enum ( def ordinal )
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0123]: Enum constant cannot use reserved member name: ordinal
  --> <input>:1
   |
 1 | def Bad = enum ( def ordinal )
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Compile-time diagnostic: overriding built-in `equals` rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Bad = enum (
    def A
    def equals = fn (o: any?): bool -> ( false )
)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0201]: Cannot override built-in enum method: equals
  --> <input>:3
   |
 3 |     def equals = fn (o: any?): bool -> ( false )
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Compile-time diagnostic: `mut` method on enum rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Bad = enum (
    def A
    def bump = fn mut (): int -> ( 1 )
)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0123]: Enum method cannot be mut: bump
  --> <input>:3
   |
 3 |     def bump = fn mut (): int -> ( 1 )
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Compile-time diagnostic: forward reference to later constant rejected

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def Bad = enum of int (
    def A = B.value
    def B = 2
)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0201]: Cannot reference enum constant before its declaration: B
  --> <input>:2
   |
 2 |     def A = B.value
   |     ^^^^^^^^^^^^^^^
```

## Compile-time diagnostic: mutable backing type rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Bad = enum of mut list of int ( def A = list(1) )
```

```diagnostic
error[E0123]: Enum backing type must be const shared: mutlistofint
  --> <input>:1:19
   |
 1 | def Bad = enum of mut list of int ( def A = list(1) )
   |                   ^^^^^^^^^^^^^^^
```

## Compile-time diagnostic: `any` backing type rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Bad = enum of any ( def A = 1 )
```

```diagnostic
error[E0123]: Enum backing type must be deeply immutable: any
  --> <input>:1:19
   |
 1 | def Bad = enum of any ( def A = 1 )
   |                   ^^^
```

## Compile-time diagnostic: symbolic constant with value rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Bad = enum ( def A = 1 )
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0123]: Symbolic enum constant cannot have a value: A. Add 'of <type>' to the enum declaration or refer to an existing constant to define an alias
  --> <input>:1
   |
 1 | def Bad = enum ( def A = 1 )
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Compile-time diagnostic: value-backed constant without value rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Bad = enum of int ( def A )
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0123]: Enum constant A must specify a value of type int
  --> <input>:1
   |
 1 | def Bad = enum of int ( def A )
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Compile-time diagnostic: direct enum instantiation rejected

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def Color = enum ( def RED; def BLUE )
def x = Color()
```

```diagnostic
error[E0222]: Cannot instantiate enum: Color. Use enum constants or Color.fromValue(...)
  --> <input>:2:9
   |
 2 | def x = Color()
   |         ^^^^^^^
```

## Compile-time diagnostic: non-pure constant initializer rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def side = fn io (): int -> ( println("hi"); 1 )
def Bad = enum of int ( def A = side() )
```

```diagnostic
error[E0123]: Enum constant initializer must be pure: A
  --> <input>:2:33
   |
 2 | def Bad = enum of int ( def A = side() )
   |                                 ^^^^^^
```
