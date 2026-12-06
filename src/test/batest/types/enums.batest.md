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

## Discrete `EnumRange` (`..`, `..<`, `in`, `.step`, `.reversed`, `for`)

```babble
def Day = enum ( def MON; def TUE; def WED; def THU; def FRI; def SAT; def SUN )
def work = Day.MON..Day.FRI
println(Day.WED in work)
println(Day.SAT in work)
println(work.isEmpty())
var a = ""
for d in (Day.MON..Day.FRI).step(2) then ( a = a + d.name + "," )
println(a)
var b = ""
for d in (Day.MON..<Day.THU).reversed() then ( b = b + d.name + "," )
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
def Day = enum ( def MON; def TUE; def WED; def THU )
def opt = fn (d: Day?): string -> (
    match d
    case null then ("none")
    case Day.MON | Day.THU then ("edge")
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
def Color = enum ( def RED; def GREEN; def BLUE )
def f = fn (c: Color): int -> (
    match c
    case Color.RED then (1)
    case Color.GREEN then (2)
)
```

```error
Non-exhaustive match: missing Color.BLUE
```

## Compile-time diagnostic: `float` / `double` backing type rejected

```babble
def Bad = enum of double ( def A = 1.0 )
```

```error
Enum backing type cannot be float or double: double
```

## Compile-time diagnostic: cross-integral duplicate literal

```babble
def Bad = enum of int | long (
    def A = 1
    def B = 1L
)
```

```error
Duplicate enum value: 1 (already used by A). To define an alias, write 'def B = A'
```

## Compile-time diagnostic: capture rejected

```babble
def make = fn (x: int) -> (
    def E = enum of int ( def A = x )
    E
)
```

```error
Enum cannot capture enclosing variable: x
```
