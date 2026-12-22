# Half-precision floating-point scalars: `float16` and `bfloat16`

References: `BIP033-D7`, `Float16`, `BFloat16`, `HalfFloatTypes`, `WasmHalfFloatRuntimeGen`.

```skip
interpreter-lean: unsupported: float16 and bfloat16 scalars
verifier-lean: unsupported: float16 and bfloat16 scalars
```

```babble
# babble preamble
def boxAny = fn (v: any): any -> ( v )
```

## Literals, underscores, and hex floats

```babble
def a = 1.5f16
def b = -2.25F16
def c = 1_000.0f16
def d = 0x1.8p2f16
def e = 1.5bf16
def f = -2.25BF16
def g = 1_000.0bf16
def h = 0x1.8p2bf16
assert(a == 1.5f16 and b == -2.25f16 and c == 1000.0f16 and d == 6.0f16)
assert(e == 1.5bf16 and f == -2.25bf16 and g == 1000.0bf16 and h == 6.0bf16)
```

## Contextual literal adaptation

```babble
def h1: float16 = 0
def h2: float16 = 1.5
def h3: float16 = -42
def b1: bfloat16 = 0
def b2: bfloat16 = 3.25
def b3: bfloat16 = -128
assert(boxAny(h1) is float16 and h2 == 1.5f16 and h3 == -42.0f16)
assert(boxAny(b1) is bfloat16 and b2 == 3.25bf16 and b3 == -128.0bf16)
```

## Half-float arithmetic and unary negation

```babble
def x = 1.5f16
def y = 2.5f16
assert(boxAny(x + y) is float16 and x + y == 4.0f16)
assert((y - x) == 1.0f16 and (x * y) == 3.75f16 and (y / 2.0f16) == 1.25f16)
assert(boxAny(-x) is float16 and -x == -1.5f16)
def u = 1.5bf16
def v = 2.5bf16
assert(boxAny(u + v) is bfloat16 and u + v == 4.0bf16)
assert((v - u) == 1.0bf16 and (u * v) == 3.75bf16 and (-u) == -1.5bf16)
```

## Scalar widening DAG to float and double

```babble
def h = 1.5f16
def b = 2.5bf16
def hf: float = h
def hd: double = h
def bf: float = b
def bd: double = b
assert(hf == 1.5f and hd == 1.5 and bf == 2.5f and bd == 2.5)
assert(boxAny(h + 1) is float and h + 1 == 2.5f)
assert(boxAny(b + 2L) is float and b + 2L == 4.5f)
assert(boxAny(h + 0.5) is double and boxAny(b + 0.5) is double)
```

## Explicit conversions to float16 and bfloat16

```babble
assert(float16(byte(3)) == 3.0f16 and float16(short(4)) == 4.0f16)
assert(float16(5) == 5.0f16 and float16(6L) == 6.0f16)
assert(float16(1.5f) == 1.5f16 and float16(2.5) == 2.5f16)
assert(float16("3.5") == 3.5f16 and bfloat16("4.5") == 4.5bf16)
```

## Explicit conversions between half floats and integers

```babble
assert(bfloat16(7) == 7.0bf16 and bfloat16(1.5f16) == 1.5bf16)
assert(float16(2.5bf16) == 2.5f16 and int(3.5f16) == 3)
assert(long(4.5bf16) == 4L and short(2.0f16) == short(2))
```

## Type tests and casts

```babble
def f = fn (v: any): string -> (
    if v is float16 then ("f16:" + string(v))
    else if v is bfloat16 then ("bf16:" + string(v))
    else if v is short then ("short:" + string(v))
    else ("other")
)
assert(f(1.5f16) == "f16:1.5" and f(2.5bf16) == "bf16:2.5" and f(short(7)) == "short:7")
assert((1.5f16 as float) == 1.5f and (2.5bf16 as double) == 2.5)
```

## Disambiguating short, float16, and bfloat16 in records

```babble
def Holder = record (s: short, h: float16, b: bfloat16)
def item = Holder(short(3), 1.5f16, 2.5bf16)
assert(item.s == short(3) and item.h == 1.5f16 and item.b == 2.5bf16)
```

## Disambiguating float16 and bfloat16 in higher-order calls

```babble
def applyH = fn (f: fn (float16): float16, x: float16): float16 -> ( f(x) )
def applyB = fn (f: fn (bfloat16): bfloat16, x: bfloat16): bfloat16 -> ( f(x) )
assert(applyH(fn (v: float16): float16 -> ( v + 1.0f16 ), 2.0f16) == 3.0f16)
assert(applyB(fn (v: bfloat16): bfloat16 -> ( v + 1.0bf16 ), 2.0bf16) == 3.0bf16)
```

## Overloads disambiguating short, float16, and bfloat16

```babble
def tag = overload (
    fn (x: short): string -> ( "s" ),
    fn (x: float16): string -> ( "h" ),
    fn (x: bfloat16): string -> ( "b" )
)
assert(tag(short(1)) == "s" and tag(1.0f16) == "h" and tag(1.0bf16) == "b")
```

## Arrays of float16 and bfloat16

```babble
def ah = array of float16 (3)
assert(ah.size() == 3 and ah.get(0) == 0.0f16)
ah.set(1, 2.5f16)
assert(ah.get(1) == 2.5f16)
def ab = array of bfloat16 .of(1.0bf16, 2.0bf16, 3.5bf16)
assert(ab.size() == 3 and ab.get(2) == 3.5bf16)
assert(ab == array of bfloat16 .of(1.0bf16, 2.0bf16, 3.5bf16))
```

## IEEE-754 special values: NaN, infinities, and signed zero

```babble
def z = 0.0f16
def nz = -0.0f16
def inf = 1.0f16 / 0.0f16
def nan = 0.0f16 / 0.0f16
def nan2 = 0.0f16 / 0.0f16
assert(z == nz and not same(z, nz))
assert(nan != nan2 and same(nan, nan2))
assert(inf > 65504.0f16 and -inf < -65504.0f16)
def bnan = 0.0bf16 / 0.0bf16
assert(bnan != (0.0bf16 / 0.0bf16) and same(bnan, 0.0bf16 / 0.0bf16))
```

## Pattern matching with float16 and bfloat16

```babble
def classify = fn (x: any): string -> (
    match x
        case def h: float16 then ( "h:" + string(h) )
        case def b: bfloat16 then ( "b:" + string(b) )
        case def s: short then ( "s:" + string(s) )
        else ( "other" )
)
assert(classify(1.5f16) == "h:1.5")
assert(classify(2.5bf16) == "b:2.5")
assert(classify(short(9)) == "s:9")
```

## Error: Cannot mix float16 and bfloat16 in arithmetic

```babble
# skip babblebabble: expects a front-end error
def x = 1.0f16 + 1.0bf16
```

```diagnostic
error[E0242]: Cannot mix float16 and bfloat16: convert explicitly
  --> <input>:2:9
   |
 2 | def x = 1.0f16 + 1.0bf16
   |         ^^^^^^^^^^^^^^^^
```

## Error: No implicit conversion from float16 to bfloat16

```babble
# skip babblebabble: expects a front-end error
def h = 1.5f16
def b: bfloat16 = h
```

```diagnostic
error[E0201]: Type error: expected bfloat16, got float16
  --> <input>:3:19
   |
 3 | def b: bfloat16 = h
   |        -------- expected type declared here
   |                   ^
```

## Error: No implicit conversion from int to float16

```babble
# skip babblebabble: expects a front-end error
def n: int = 3
def h: float16 = n
```

```diagnostic
error[E0201]: Type error: expected float16, got int
  --> <input>:3:18
   |
 3 | def h: float16 = n
   |        ------- expected type declared here
   |                  ^
```

## Error: Float16 literal overflow

```babble
# skip babblebabble: expects a front-end error
def huge = 70000.0f16
```

```diagnostic
error[E0242]: Float16 literal overflows finite range (-65504..65504): 70000.0f16
  --> <input>:2:12
   |
 2 | def huge = 70000.0f16
   |            ^^^^^^^^^^
```

## Error: Contextual float16 literal overflow

```babble
# skip babblebabble: expects a front-end error
def huge: float16 = 70000
```

```diagnostic
error[E0242]: Float16 literal overflows finite range (-65504..65504): 70000
  --> <input>:2:21
   |
 2 | def huge: float16 = 70000
   |                     ^^^^^
```

## Captured mutable float16 and bfloat16 cells in closures

```babble
var h: float16 = 1.5f16
var b: bfloat16 = 2.5bf16
def inc = fn io (): float -> (
    h = h + 1.0f16
    b = b + 2.0bf16
    float(h) + float(b)
)
assert(inc() == 7.0f and inc() == 10.0f)
```

## Double to float16 edge conversions: subnormals, overflow, inf, nan

```babble
def hSub = float16(1.0e-6)
def hZero = float16(1.0e-20)
def hInf = float16(1.0e10)
def hNeg = float16(-1.0e10)
def hNan = float16(0.0 / 0.0)
assert(hSub > 0.0f16 and hZero == 0.0f16 and hInf > 65504.0f16 and hNeg < -65504.0f16)
assert(hNan != float16(0.0 / 0.0))
```

## Double to bfloat16 edge conversions: subnormals, overflow, inf, nan

```babble
def bSub = bfloat16(1.0e-40)
def bZero = bfloat16(1.0e-100)
def bInf = bfloat16(1.0e100)
def bNan = bfloat16(0.0 / 0.0)
assert(bSub >= 0.0bf16 and bZero == 0.0bf16 and bInf > 1000.0bf16 and bNan != bfloat16(0.0 / 0.0))
```

## Half-float map keys, ranges, division promotion, and widening joins

```babble
def m = map(entry(1.5f16, "a"), entry(2.5f16, "b"))
def mb = map(entry(1.5bf16, "x"), entry(2.5bf16, "y"))
assert(m.get(1.5f16) == "a" and mb.get(2.5bf16) == "y")
assert((1.0f16..3.0f16).contains(2.0f16) and (1.0bf16..3.0bf16).contains(2.0bf16))
assert(boxAny(4.0f16 / 2.0f) is float and boxAny(4.0bf16 / 2.0) is double)
assert(boxAny(4.0f16 / 2) is float and boxAny(4 / 2.0bf16) is float)
```

## Half-float widening joins and negative zero / infinity double conversions

```babble
# skip babblebabble: widens if-branch half-floats to float/double from static types
var flag = true
def j1 = if flag then ( 1.5f16 ) else ( 2.5f )
def j2 = if flag then ( 1.5bf16 ) else ( 2.5 )
def h0 = float16(-0.0); def b0 = bfloat16(-0.0)
def bi = bfloat16(-1.0 / 0.0); def hi = float16(1.0 / 0.0)
assert(boxAny(j1) is float and boxAny(j2) is double and h0 == 0.0f16 and b0 == 0.0bf16)
assert(bi < -1000.0bf16 and hi > 65504.0f16)
```

## Error: BFloat16 literal overflow

```babble
# skip babblebabble: expects a front-end error
def huge = 1e50bf16
```

```diagnostic
error[E0232]: Out of bfloat16 range: 1e50bf16
  --> <input>:2:12
   |
 2 | def huge = 1e50bf16
   |            ^^^^^^^^
```

## HalfFloatTypes & half-float cells: mutable closure capture and indirect call

```babble
var a: float16 = 1.5f16
var b: bfloat16 = 2.5bf16
def incA = fn io (d: float16): float16 -> ( a = a + d; a )
def incB = fn io (d: bfloat16): bfloat16 -> ( b = b + d; b )
def callA: fn io (float16): float16 = incA
def callB: fn io (bfloat16): bfloat16 = incB
print("" + incA(0.5f16) + "," + incB(0.5bf16) + "," + callA(1.0f16) + "," + callB(1.0bf16))
```

```stdout
2.0,3.0,3.0,4.0
```

## HalfFloatTypes: mixed ranges and division

```babble
def f16: float16 = 1.0f16
def bf16: bfloat16 = 1.0bf16
def r1 = f16..2.0
def r2 = bf16..2.0
def r3 = f16..3
def r4 = bf16..3
print("" + r1.contains(1.5) + "," + r2.contains(1.5) + "," + r3.contains(2.0f) + "," + r4.contains(2.0f) + "," + (f16 / 2L) + "," + (bf16 / 2.0) + "," + (f16 / 2) + "," + (bf16 / 2))
```

```stdout
true,true,true,true,0.5,0.5,0.5,0.5
```

## HalfFloatTypes error: negative float16 double literal overflow

```babble
# skip babblebabble: expects a front-end error
def x: float16 = -70000.0
```

```diagnostic
error[E0242]: Float16 literal overflows finite range (-65504..65504): -70000.0
  --> <input>:2:18
   |
 2 | def x: float16 = -70000.0
   |                  ^^^^^^^^
```

## HalfFloatTypes error: negative bfloat16 double literal overflow

```babble
# skip babblebabble: expects a front-end error
def x: bfloat16 = -1e40
```

```diagnostic
error[E0232]: Out of bfloat16 range: -1e40
  --> <input>:2:19
   |
 2 | def x: bfloat16 = -1e40
   |                   ^^^^^
```

## HalfFloatTypes error: negative float16 int literal overflow

```babble
# skip babblebabble: expects a front-end error
def x: float16 = -70000
```

```diagnostic
error[E0242]: Float16 literal overflows finite range (-65504..65504): -70000
  --> <input>:2:18
   |
 2 | def x: float16 = -70000
   |                  ^^^^^^
```
