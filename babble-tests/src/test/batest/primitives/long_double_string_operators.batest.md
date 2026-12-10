# `long`, `double` and `string` operators, widening and concatenation

References: `BIP008` (numeric widening at declarations, assignments, parameters, returns and members), `BIP046-P3` (Babble Core and the Featherweight Babble translation run these cases against each other: Featherweight's scalar operators are Babble Core's).

## Annotations widen at declarations and assignments

```babble
def a: long = 2147483647
var b: double = 1
b = 3
var c: long = 0
c = 2147483647
c += 1
assert(a + 1 == 2147483648L and c == 2147483648L)
println(b)
```

```stdout
3.0
```

## Parameters and returns widen

```babble
def f = fn (x: long): long -> ( x * 2147483647 )
def g = fn (n: int): double -> ( n )
assert(f(2) == 4294967294L)
println(g(7))
println(g(-3))
```

```stdout
7.0
-3.0
```

## Members widen when constructed and assigned

```babble
def Acc = class (var total: double) ()
def a = Acc(1)
a.total = 2
a.total += 1
def P = record (x: double) ()
println(a.total)
println(P(2))
```

```stdout
3.0
P(x: 2.0)
```

## Negating zero gives negative zero

```babble
def z = 0.0
println(-z)
println(0.0 - z)
println(-z == z)
```

```stdout
-0.0
0.0
true
```

## NaN is unordered and unequal, infinities print by name

```babble
def nan = 0.0 / 0.0
def other = 0.0 / 0.0
assert(not (nan < 1.0) and not (nan <= 1.0) and not (nan >= 1.0) and not (nan > other))
assert(nan != other and not (nan == other))
println(nan)
println(1.0 / 0.0)
println(-1 / 0.0)
```

```stdout
NaN
Infinity
-Infinity
```

## Records compare doubles by total order

```babble
def P = record (x: double) ()
def nan = 0.0 / 0.0
assert(P(nan) == P(nan))
assert(P(0.0) != P(-0.0))
assert(P(1) == P(1.0))
```

## `long` arithmetic wraps and floors

```babble
def big = 9223372036854775807L
assert(big + 1 == -big - 1)
assert(-7L // 2 == -4L and -7L mod 2 == 1L and 7 // -2L == -4L)
println(big * 3)
println(-big * 2)
```

```stdout
9223372036854775805
2
```

## `long` division by zero throws

```babble
def z = 0L
println(5L // z)
```

```error
java.lang.ArithmeticException: / by zero
```

## Shifts take the left operand's kind, bitwise operators join

```babble
def x = 1L << 40
assert(x == 1099511627776L and (x >> 38) == 4L and (-1L >>> 60) == 15L)
assert((5 & 3) == 1 and (5 | 3L) == 7L and (true ^ false) and ~5L == -6L)
var d = 33
println(1 << d)
```

```stdout
2
```

## Concatenation formats each operand as `String.valueOf` does

```babble
def s = "x" + 0.1 + 0.2
assert(s == "x0.10.2")
println("n=" + 1L + true + null)
println("d=" + (0.1 + 0.2))
println("" + 1e21 + " " + 1.0E-5 + " " + 100.0 + " " + 1e7)
```

```stdout
n=1truenull
d=0.30000000000000004
1.0E21 1.0E-5 100.0 1.0E7
```

## Strings compare by content

```babble
def a = "apple"
def b = "app" + "le"
assert(a == b and a < "banana" and "B" < "a" and not ("b" <= "a"))
var t = "hi"
t += 42
assert(t == "hi42")
```

## String-valued enums

```babble
def Color = enum of string ( def RED = "r"; def GREEN = "g" )
assert(Color.fromValue("g") == Color.GREEN)
println(Color.RED.value + Color.GREEN.name)
```

```stdout
rGREEN
```

## A loop over a `long` range

```babble
var sum = 0L
for i in 2147483646L..2147483648L then ( sum += i )
println(sum)
```

```stdout
6442450941
```

## A closure's assignment widens to the variable's type

```babble
var d: double = 0
def put = fn io (): double -> ( d = 5 )
println(put())
println(d)
```

```stdout
5.0
5.0
```

## Records compare and print fields of every scalar kind

```babble
def R = record (a: long, b: string, c: bool, d: double) ()
assert(R(1, "x", true, 0.5) == R(1L, "x", true, 0.5))
assert(R(1, "x", true, 0.5) != R(1, "y", true, 0.5))
println(R(3, "s", false, 1e-3))
```

```stdout
R(a: 3, b: s, c: false, d: 0.001)
```

## Shift distances are masked to the left operand's width

```babble
def f = fn (x: long, n: int): long -> ( x << n )
def g = fn (x: int, n: long): int -> ( x >> n )
println(f(1L, 65))
println(g(-16, 2L))
println(f(3L, -1))
```

```stdout
2
-4
-9223372036854775808
```
