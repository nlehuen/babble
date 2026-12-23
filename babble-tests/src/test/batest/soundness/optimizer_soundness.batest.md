# Soundness regressions: `opt` (`R3`, `R4`, `R5`) const-folding, numeric parity, LICM, SCCP, AEGraph, pipeline rewrites, tail calls & Wasm parity

Promoted from `BIP032` quarantine (`opt_r4_licm_for_iterable_verify_error.batest.md`, `opt_r5_o2_sccp_compound_assign_order.batest.md`, `opt_r5_o2_sccp_loop_fixpoint_cap.batest.md`, `opt_r5_aegraph_unique_param_mut_rle.batest.md`, `opt_r5_wasm_o2_byte_range_error_message.batest.md`, `opt_r3_double_range_contains_order_divergence.batest.md`, `opt_r3_mixed_int_float_comparison_parity.batest.md`, `opt_r4_licm_early_exit_null_guard_hoist.batest.md`, `opt_r5_tail_calls_reassigned_var_method.batest.md`, `opt_r4_range_clamp_loop_variant_bound.batest.md`, `opt_r5_wasm_undeclared_assignment_error.batest.md`, `opt_r3_match_range_numeric_parity.batest.md`, `opt_r5_sccp_while_result_null.batest.md`, `opt_r5_aegraph_drops_assign_in_cancel.batest.md`, `opt_r5_pipeline_rewrite_heap_bound_and_value_for.batest.md`, `opt_r5_wasm_string_isblank_split_parity.batest.md`, `opt_r5_wasm_number_string_conversion_parity.batest.md`, `opt_r5_wasm_unicode_case_and_whitespace_parity.batest.md`) and sister optimizer vectors covering `HirConstFolder`, `HirConvertMaterializer`, `HirLicmPass`, `HirSccpPass`, `HirLiveness`, `HirEffectAnalysis`, `TailCalls`, `AeGraphBuilder`, `HirPipelineLifter`, `MatchEmitter`, `MatchSupport`, `WasmStringOpsGen`, `WasmPortabilityChecker`, and `WasmVarAndDefEmitter`.

## For-loop with mutating iterable and loop-invariant body arithmetic verifies and matches interpret

```babble
# skip verifier-lean: outside the fragment: for over a non-range
def test = fn (n: int): int -> (
    var acc = 0
    var k = n
    for i in (k = n + 10; 0..3) do (
        acc += (k * 7 + 1) + i
    )
    acc
)
assert(test(1) == 318 and test(5) == 430)
```

## For-loop with mutating counted-range bound does not hoist body arithmetic before bound eval

```babble
def test = fn (n: int): int -> (
    var acc = 0
    var k = 0
    for i in 0..(k = n + 4; 3) do (
        acc += (k * 3) + i
    )
    acc
)
assert(test(2) == 78 and test(10) == 174)
```

## While-loop condition guard prevents hoisting guarded body division before loop

```babble
def safeLoop = fn (d: int): int -> (
    var i = 0
    var acc = 0
    while d != 0 and i < 3 do (
        acc += 12 // d
        i += 1
    )
    acc
)
assert(safeLoop(0) == 0 and safeLoop(3) == 12)
```

## Compound assignment reads LHS before RHS side effects at -O2

```babble
def test = fn (): int -> (
    var x = 10
    x += (x = 50; 1)
    x
)
assert(test() == 11)
```

## For-loop shift register longer than 32 must not constant-fold v0 to 0 at -O2

```babble
# babble large="shift register exceeding MAX_LOOP_FIXPOINT_ITERS (32)"
def shift34 = fn (): int -> (
    var v0 = 0
    var v1 = 0
    var v2 = 0
    var v3 = 0
    var v4 = 0
    var v5 = 0
    var v6 = 0
    var v7 = 0
    var v8 = 0
    var v9 = 0
    var v10 = 0
    var v11 = 0
    var v12 = 0
    var v13 = 0
    var v14 = 0
    var v15 = 0
    var v16 = 0
    var v17 = 0
    var v18 = 0
    var v19 = 0
    var v20 = 0
    var v21 = 0
    var v22 = 0
    var v23 = 0
    var v24 = 0
    var v25 = 0
    var v26 = 0
    var v27 = 0
    var v28 = 0
    var v29 = 0
    var v30 = 0
    var v31 = 0
    var v32 = 0
    var v33 = 1
    for _ in 0..40 do (
        v0 = v1
        v1 = v2
        v2 = v3
        v3 = v4
        v4 = v5
        v5 = v6
        v6 = v7
        v7 = v8
        v8 = v9
        v9 = v10
        v10 = v11
        v11 = v12
        v12 = v13
        v13 = v14
        v14 = v15
        v15 = v16
        v16 = v17
        v17 = v18
        v18 = v19
        v19 = v20
        v20 = v21
        v21 = v22
        v22 = v23
        v23 = v24
        v24 = v25
        v25 = v26
        v26 = v27
        v27 = v28
        v28 = v29
        v29 = v30
        v30 = v31
        v31 = v32
        v32 = v33
        v33 = 1
    )
    v0
)
assert(shift34() == 1)
```

## While-loop shift register longer than 32 preserves liveness and values across -O1 and -O2

```babble
# babble large="while-loop shift register exceeding MAX_LOOP_FIXPOINT_ITERS (32)"
def whileShift34 = fn (): int -> (
    var i = 0
    var v0 = 0
    var v1 = 0
    var v2 = 0
    var v3 = 0
    var v4 = 0
    var v5 = 0
    var v6 = 0
    var v7 = 0
    var v8 = 0
    var v9 = 0
    var v10 = 0
    var v11 = 0
    var v12 = 0
    var v13 = 0
    var v14 = 0
    var v15 = 0
    var v16 = 0
    var v17 = 0
    var v18 = 0
    var v19 = 0
    var v20 = 0
    var v21 = 0
    var v22 = 0
    var v23 = 0
    var v24 = 0
    var v25 = 0
    var v26 = 0
    var v27 = 0
    var v28 = 0
    var v29 = 0
    var v30 = 0
    var v31 = 0
    var v32 = 0
    var v33 = 7
    while i < 40 do (
        v0 = v1
        v1 = v2
        v2 = v3
        v3 = v4
        v4 = v5
        v5 = v6
        v6 = v7
        v7 = v8
        v8 = v9
        v9 = v10
        v10 = v11
        v11 = v12
        v12 = v13
        v13 = v14
        v14 = v15
        v15 = v16
        v16 = v17
        v17 = v18
        v18 = v19
        v19 = v20
        v20 = v21
        v21 = v22
        v22 = v23
        v23 = v24
        v24 = v25
        v25 = v26
        v26 = v27
        v27 = v28
        v28 = v29
        v29 = v30
        v30 = v31
        v31 = v32
        v32 = v33
        v33 = 7
        i += 1
    )
    v0
)
assert(whileShift34() == 7)
```

## Unique parameter field load must not be forwarded across mut call at -O2

```babble
def Box = class (var v: int)
def bump = fn (b: mut Box) -> (b.v += 10)
def test = fn (b: mut unique Box): int -> (
    def a = b.v
    bump(b)
    def c = b.v
    a * 100 + c
)
assert(test(Box(3)) == 313)
```

## Unique parameter field load must not be forwarded across mut method call at -O2

```babble
def Box = class (var v: int) (
    def inc = fn mut () -> (this.v += 10)
)
def test = fn (b: mut unique Box): int -> (
    def a = b.v
    b.inc()
    def c = b.v
    a * 100 + c
)
assert(test(Box(3)) == 313)
```

## Unique parameter aliased through local record field must not reuse stale load at -O2

```babble
def Box = class (var v: int)
def Wrap = class (def b: mut Box)
def test = fn io (b: mut unique Box): int -> (
    def a = b.v
    def w = Wrap(b)
    w.b.v = 99
    def c = b.v
    a * 100 + c
)
assert(test(Box(3)) == 399)
```

## Nested branch scope must preserve prior impure memory barrier at -O2

```babble
def Box = class (var v: int)
def swapWrite = fn (a: mut Box, b: mut Box) -> (
    a.v = 77
    b.v = 88
)
def test = fn (a: mut unique Box, b: mut Box, flag: bool): int -> (
    def first = a.v
    swapWrite(a, b)
    def second = if flag then (a.v) else (a.v + 1)
    first * 100 + second
)
assert(test(Box(3), Box(4), true) == 377)
```

## Byte conversion range error names its operand in every mode

Called directly, `byte(...)` quotes its operand on every backend; called through a variable it still differs on Wasm, a divergence declared in `runtime/backend_divergences.batest.md`.

```babble
# skip interpreter-lean: expects a front-end error
def f = fn (b: byte): byte -> (byte(b + 1))
println(f(byte(127)))
```

```error
Out of the byte range: b+1 = 128
```

## Repeated builtin conversions are not hoisted into a temp at -O2

```babble
# skip interpreter-lean: expects a front-end error
def f = fn (b: byte, c: byte): int -> (int(byte(b + 1)) + int(byte(c + 1)))
println(f(byte(1), byte(127)))
```

```error
Out of the byte range: c+1 = 128
```

## DoubleRange.contains agrees across all modes on -0.0 and NaN

```babble
# skip interpreter-lean: unsupported: range of double
def f = fn (x: double): bool -> ((0.0..1.0).contains(x))
def g = fn (hi: double): bool -> ((0.0..hi).contains(1.0))
assert(f(-0.0) and not g(0.0 / 0.0))
```

## Comparing int with float does not lossily round int to float

```babble
# skip interpreter-lean: unsupported: type float
def cmp = fn (a: int, b: float): bool -> (a == b)
assert(not cmp(16777217, float(16777216)) and (16777217 > float(16777216)))
```

## Zero-trip while loop with early-exit null check must not hoist guarded field load

```babble
# skip verifier-lean: outside the fragment: comparison with null
def Point = record (x: int)
def test = fn (p: Point?, n: int): int -> (
    var s = 0
    var i = 0
    while i < n do (
        if p == null then (return s)
        s += p.x
        i += 1
    )
    s
)
assert(test(null, 0) == 0 and test(Point(5), 3) == 15)
```

## Early-exit reversed null and negated type-test guards prevent LICM hoisting

```babble
# skip interpreter-lean: unsupported: 'is'
def Pt = record (x: int)
def g1 = fn (p: Pt?, n: int): int -> (
    var s = 0; var i = 0
    while i < n do (if null == p then (return s); s += p.x; i += 1)
    s
)
def g2 = fn (p: any, n: int): int -> (
    var s = 0; var i = 0
    while i < n do (if not (p is Pt) then (return s); s += p.x; i += 1)
    s
)
assert(g1(null, 0) == 0 and g2(Pt(4), 2) == 8)
```

## Early-exit match guard prevents LICM hoisting

```babble
# skip interpreter-lean: unsupported: 'match'
def Pt = record (x: int)
def g3 = fn (p: Pt?, n: int): int -> (
    var s = 0; var i = 0
    while i < n do (
        def v = match p case null then (return s) case is Pt if p.x > 0 then (p.x) else (return s)
        s += v; i += 1
    )
    s
)
assert(g3(null, 0) == 0 and g3(Pt(3), 2) == 6)
```

## Early-exit short-circuit null guard inside counted for-loop prevents LICM hoisting

```babble
# skip verifier-lean: outside the fragment: comparison with null
def Pt = record (x: int)
def g4 = fn (p: Pt?, q: Pt?, n: int): int -> (
    var s = 0
    for _ in 0..<n do (
        if p != null and q != null then (s += p.x + q.x) else (return s)
    )
    s
)
assert(g4(null, Pt(1), 0) == 0 and g4(Pt(2), Pt(3), 2) == 10)
```

## Early-exit null guard prevents LICM hoisting of guarded array size and compound field load

```babble
# skip interpreter-lean: unsupported: 'array'
def Pt = record (x: int)
def g5 = fn (a: array? of int, p: Pt?, n: int): int -> (
    var s = 0; var i = 0
    while i < n do (
        if a == null or p == null then (return s)
        s += (a.size() + 1) + (p.x * 2)
        i += 1
    )
    s
)
assert(g5(null, null, 0) == 0 and g5(array.of(1, 2), Pt(5), 2) == 26)
```

## Reassigning var method field before tail call invokes the new function

```babble
def C = class () (
    var step: fn mut io (int): int = fn mut io (n: int): int -> (
        if n <= 0 then (0)
        else (
            this.step = fn mut io (k: int): int -> (999)
            this.step(n - 1)
        )
    )
)
assert(C().step(2) == 999)
```

## Range clamping must not hoist an upper bound the loop body reassigns

```babble
def up = fn (n: int): int -> (
    var lim = 2; var acc = 0
    for x in 0..n do (if x <= lim then (acc += x; lim += 1))
    acc
)
def ex = fn (n: int): int -> (
    var lim = 2; var acc = 0
    for x in 0..<n do (if x < lim then (acc += x; lim += 1))
    acc
)
assert(up(10) == 55 and ex(10) == 45)
```

## Range clamping must not hoist a lower bound the loop body reassigns

```babble
def f = fn (n: int): int -> (
    var lo = 0; var acc = 0
    for x in 0..n do (if x >= lo then (acc += x; lo += 2))
    acc
)
assert(f(10) == 30)
```

## Range clamping must not hoist a long bound the loop body reassigns

```babble
def f = fn (n: long): long -> (
    var lim = 2L; var acc = 0L
    for x in 0L..n do (if lim >= x then (acc += x; lim += 1L))
    acc
)
assert(f(10L) == 55L)
```

## Range clamping must not hoist a bound reassigned by a closure, nested loop or match arm

```babble
def viaFn = fn (n: int): int -> (
    var lim = 2; var acc = 0
    def bump = fn () -> (lim += 1)
    for x in 0..n do (if x <= lim then (acc += x; bump()))
    acc
)
def viaLoop = fn (n: int): int -> (
    var lim = 2; var acc = 0
    for x in 0..n do (if x <= lim then (acc += x; for _ in 0..<1 do (lim += 1)))
    acc
)
assert(viaFn(10) == 55 and viaLoop(10) == 55)
```

## Range clamping must not hoist a bound reassigned in a match arm

```babble
# skip interpreter-lean: unsupported: 'match'
def f = fn (n: int): int -> (
    var lim = 2; var acc = 0
    for x in 0..n do (
        if x <= lim then (acc += x; match x case 0 then (0) else (lim += 1))
    )
    acc
)
assert(f(10) == 55)
```

## Fused producer and consumer must not hoist a bound the consumer reassigns

```babble
# skip interpreter-lean: unsupported: 'list'
def f = fn (n: int): int -> (
    var lim = 1
    def tmp = list of int ()
    for x in 0..n do (tmp.add(x))
    var acc = 0
    for y in tmp do (if y <= lim then (acc += y; lim += 1))
    acc
)
assert(f(10) == 55)
```

## Loop-invariant bounds and bounds reassigned after the loop still agree

```babble
def f = fn (n: int): int -> (
    var lim = 4; var acc = 0
    for x in 0..n do (if x <= lim then (acc += x))
    lim = 0
    acc + lim
)
assert(f(10) == 10 and f(2) == 3)
```

## Assigning an undeclared name fails as No such name

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
zz = 3
```

```diagnostic
error[E0101]: No such name: zz
  --> <input>:1:1
   |
 1 | zz = 3
   | ^^
```

## Assigning an undeclared name inside a call argument fails as No such name

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def g = fn (a: int): int -> (a)
println(g(zz = 3))
```

```diagnostic
error[E0101]: No such name: zz
  --> <input>:2:11
   |
 2 | println(g(zz = 3))
   |           ^^
```

## Match double range pattern agrees across all modes on -0.0 and NaN

```babble
# skip interpreter-lean: unsupported: float literal
def f = fn (x: double, hi: double): int -> (match x case 0.0..hi then (1) else (0))
assert(f(-0.0, 1.0) == 1 and f(0.0 / 0.0, 0.0 / 0.0) == 0)
assert((match -0.0 case 0.0..1.0 then (1) else (0)) == 1)
assert((match 1.0 case 0.0..<1.0 then (1) else (0)) == 0)
assert((match 0.0 / 0.0 case 0.0..1.0 then (1) else (0)) == 0)
assert((match -0.0f case 0.0f..1.0f then (1) else (0)) == 1)
```

## Constant match folding parity across nulls, float/double ranges, and char stepped ranges

```babble
# skip interpreter-lean: unsupported: char literal
def z: int? = null
def c = match z case < 5 then (1) case 0..5 then (2) else (3)
def h = match 'c' case ('a'..'e').step(2) then (1) else (0)
def h2 = match 'b' case ('a'..'e').step(2) then (1) else (0)
def o = match 2.0 case 0.0..1.0 then (1) else (0)
assert(c + h + h2 + o == 4)
```

## Constant match folding parity with non-const pattern bounds and steps

```babble
# skip interpreter-lean: unsupported: 'match'
def g = fn (k: int): int -> (
    def a = match 1 case k or 2 then (1) else (0)
    def b = match 1 case < k then (1) else (0)
    def d = match 1 case 0..k then (1) else (0)
    def e = match 1 case (0..10).step(k) then (1) else (0)
    a + b + d + e
)
assert(g(2) == 2)
```

## Match stepped int and long range patterns handle full-span widths without overflow

```babble
# skip babblebabble: a full-span stepped long range overflows
# skip interpreter-lean: unsupported: 'match'
def checkInt = fn (x: int): int -> (
    match x
        case ((-2147483647 - 1)..2147483647).step(3) then (1)
        else (0)
)
def checkLong = fn (x: long): int -> (
    match x
        case ((-9223372036854775807L - 1L)..9223372036854775807L).step(3L) then (1)
        else (0)
)
assert(checkInt(2147483647) == 1)
assert(checkLong(9223372036854775807L) == 1)
```

## Value-returning while loop without break must not fold to null at -O2

```babble
# skip interpreter-lean: unsupported: 'is'
def Pt = record (x: int, y: string)
def test = fn (n: int): any? -> (
    var p = Pt(0, "init")
    var i = 0
    def r = while i < n do (
        i += 1
        def z = p.x
        p = Pt(i + z, "hi")
    )
    r
)
def r = test(3)
assert(r is Pt)
```

## Injective comparison cancellation must preserve side-effecting assignments in operands

```babble
def bump = fn injective (x: int): int -> (x + 1)
def test = fn (a: int, b: int): int -> (
    var s = 0
    var t = 0
    def eq = (s = bump(a)) == (t = bump(b))
    s * 100 + t * 10 + (if eq then (1) else (0))
)
assert(test(2, 3) == 340)
```

## Range clamping must not hoist heap-reading pure bound mutated in loop body

```babble
def Box = class (var lim: int)
def getLim = fn (b: Box): int -> (b.lim)
def test = fn (n: int): int -> (
    def b = Box(2)
    var acc = 0
    for x in 0..n do (
        if x <= getLim(b) then (
            acc += x
            b.lim += 1
        )
    )
    acc
)
assert(test(10) == 55)
```

## PipelineRewrite must not clamp a value-returning for loop

```babble
# skip verifier-lean: outside the fragment: comparison with null
def f = fn (n: int): string? -> (
    for x in 0..n do (
        if x <= 3 then ("v" + x)
    )
)
assert(f(5) == null)
```

## String.isBlank matches Java Character.isWhitespace across JVM and Wasm

```babble
# skip interpreter-lean: unsupported: 'char'
def nul = "" + char(0)
def emSpace = "" + char(8195)
assert(not nul.isBlank())
assert(emSpace.isBlank())
```

## String.split matches Java regex semantics across JVM and Wasm

```babble
# skip babblebabble: String.split takes a literal, not a regex
# skip interpreter-lean: unsupported: member split of string
# skip wasm: not portable: java.lang.String.split (regex)
assert("a.b".split(".").size() == 0)
```

## Subnormal doubles print the closest two-digit decimal in every backend

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: unsupported: 'list'
for x in list(5.0e-324, 1.0e-323, 1.0e-322, 1.5e-323, 1.0e21) do (println("" + x))
```

```diagnostic
warning[W0009]: Floating-point literal loses precision as double: rounds to '4.9E-324'
  --> <input>:1:15
   |
 1 | for x in list(5.0e-324, 1.0e-323, 1.0e-322, 1.5e-323, 1.0e21) do (println("" + x))
   |               ^^^^^^^^ cannot be represented with this precision in 64-bit double
   |
   = help: write '4.9E-324'

warning[W0009]: Floating-point literal loses precision as double: rounds to '9.9E-324'
  --> <input>:1:25
   |
 1 | for x in list(5.0e-324, 1.0e-323, 1.0e-322, 1.5e-323, 1.0e21) do (println("" + x))
   |                         ^^^^^^^^ cannot be represented with this precision in 64-bit double
   |
   = help: write '9.9E-324'

warning[W0009]: Floating-point literal loses precision as double: rounds to '9.9E-323'
  --> <input>:1:35
   |
 1 | for x in list(5.0e-324, 1.0e-323, 1.0e-322, 1.5e-323, 1.0e21) do (println("" + x))
   |                                   ^^^^^^^^ cannot be represented with this precision in 64-bit double
   |
   = help: write '9.9E-323'
```

```stdout
4.9E-324
9.9E-324
9.9E-323
1.5E-323
1.0E21
```

## Hexadecimal floating-point strings convert in every backend

```babble
# skip interpreter-lean: unsupported: 'double'
println("" + double("0x1p3") + " " + float("0X1.8P1") + " " + double("-0x.8p-1d"))
println(try ("" + double("0x1.8")) catch _ ("ERR"))
```

```stdout
8.0 3.0 -0.25
ERR
```

## Unicode decimal digits convert to int and long in every backend

```babble
# skip interpreter-lean: unsupported: 'int'
println("" + int("٣") + " " + long("١٢") + " " + int("-１２"))
```

```stdout
3 12 -12
```

## Non-ASCII case mapping agrees in every backend

```babble
# skip interpreter-lean: unsupported: member toUpperCase of string
println("Héllo Wörld ß".toUpperCase() + " " + "ÀÖ İ".toLowerCase() + " " + "ǅ ΑΣ ﬁ".toUpperCase())
println("ΑΣ".toLowerCase())
```

```stdout
HÉLLO WÖRLD SS àö i̇ Ǆ ΑΣ FI
ας
```

## Non-ASCII equalsIgnoreCase agrees in every backend

```babble
# skip interpreter-lean: unsupported: member equalsIgnoreCase of string
println("" + "ı".equalsIgnoreCase("I") + " " + "ǅ".equalsIgnoreCase("ǆ") + " " + "é".equalsIgnoreCase("É"))
println("" + "ß".equalsIgnoreCase("SS") + " " + "K".equalsIgnoreCase("K"))
```

```stdout
true true true
false true
```

## strip removes exactly the Character.isWhitespace characters in every backend

```babble
# skip interpreter-lean: unsupported: member strip of string
def s = " x "
def t = "\u0001x "
println("" + s.strip().length() + " " + s.trim().length() + " " + t.strip().length() + " " + t.trim().length())
```

```stdout
1 3 3 2
```

## Const match with throwing first Or alternative must still throw (BIP032 round 14)

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: unsupported: 'match'
def f = fn (): int -> (
    match 1
    case (1 // 0) or 1 then (42)
    else (0)
)
println(f())
```

<!-- # QUESTIONABLE: Division/modulo by zero is misclassified as W0004 (Redundant null check or always-true type test) -->

```diagnostic
warning[W0004]: Division by zero: always throws java.lang.ArithmeticException
  --> <input>:3:11
   |
 3 |     case (1 // 0) or 1 then (42)
   |           ^^^^^^
```

```error
java.lang.ArithmeticException: / by zero
```

## CSE must not hoist expression before same-statement mutation of variable it reads (BIP032 round 15)

```babble
# skip interpreter-lean: unsupported: 'export'
export def test = fn (y: int): int -> (
    var x = 1
    def a = (x = y + 1; 0) + (x * 3) + (x * 3)
    a
)
println(test(10))
```

```stdout
66
```

## Array deep equality rejects mismatched array element types in Wasm and JVM (BIP032 round 15)

```babble
# skip babblebabble: array equality ignores element types
# skip interpreter-lean: unsupported: 'array'
def a: any = (array of int).of(1, 2)
def b: any = (array of long).of(1L, 2L)
def c: any = (array of any).of(1, 2)
println("" + (a == b) + "," + (a == c))
```

```stdout
false,false
```

## Array creation from range succeeds in Wasm and JVM (BIP032 round 15)

```babble
# skip interpreter-lean: unsupported: 'array'
def a = (array of int)(from: 1..5)
println(a)
```

```stdout
[1, 2, 3, 4, 5]
```

## String indexOf and lastIndexOf match supplementary code points in Wasm and JVM (BIP032 round 15)

```babble
# skip babblebabble: indexOf takes no code point argument
# skip interpreter-lean: unsupported: member indexOf of string
def s = "\uD83D\uDE00"
println("" + s.indexOf(128512) + "," + s.lastIndexOf(128512))
```

```stdout
0,0
```

## List equality uses Java Object.equals in Wasm and JVM (BIP032 round 15)

```babble
# skip babblebabble: int and long compare equal in collections
# skip interpreter-lean: unsupported: 'list'
def a: list of any = list of any(1)
def b: list of any = list of any(1L)
println(a == b)
```

```stdout
false
```

## -O2 value numbering preserves value-based same() on records and ranges (BIP032 round 16)

Deeply immutable top-level records and ranges compare by value under `same()`, so CSE/LICM on them preserves semantics.

```babble
# skip interpreter-lean: stuck: No such name: same
def P = record (x: int) ( def twice = fn (): P -> ( P(this.x * 2) ) )
def mkP = fn (a: int): P -> ( P(a) )
def rg = fn (a: int): range of int -> ( 0..a )
println(same(mkP(1), mkP(1)) and same(rg(1), rg(1)))
println(same(P(1).twice(), P(1).twice()))
```

```stdout
true
true
```

## -O2 value numbering keeps fresh classes, frozen collections, and local records apart (BIP032 round 16)

Mutable classes, `frozen` mutable collections, records holding a `frozen` mutable collection, and local generative records retain reference identity under `same()` and must never be value-numbered.

```babble
# skip interpreter-lean: unsupported: 'list'
def C = class (def x: int)
def Wrap = record (xs: list of int)
def mkC = fn (a: int): C -> ( C(a) )
def mkW = fn (): Wrap -> ( Wrap(freeze(list(1))) )
def fl = fn (): unique list of int -> ( freeze(list(1)) )
def mkL = fn (a: int) -> ( def L = record (x: int); L(a) )
println(same(fl(), fl()) or same(mkC(1), mkC(1)) or same(mkW(), mkW()) or same(mkL(1), mkL(1)))
```

```stdout
false
```

## A loop-carried fresh reference object from a pure call is never the previous one at -O2 (BIP032 round 16)

```babble
# skip interpreter-lean: stuck: No such name: same
def C = class (def x: int)
def mkC = fn (a: int): C -> ( C(a) )
var prev = mkC(0); var cnt = 0
for _ in 0..<3 do (
    def cur = mkC(0)
    if same(cur, prev) then ( cnt += 1 )
    prev = cur
)
println(cnt)
```

```stdout
0
```

## Every evaluation of an object literal is a new instance in Wasm and JVM (BIP032 round 16)

```babble
# skip interpreter-lean: stuck: No such name: same
def I = interface ( def bump: fn mut (): int )
def mk = fn (): mut unique I -> ( (class () implements I ( var n: int = 0; def bump = fn mut (): int -> ( this.n += 1; this.n ) ))() )
def a = mk()
def b = mk()
a.bump()
println(same(a, b))
println(b.bump())
```

```stdout
false
1
```

## HirDcePass must not strip try-catch or dead block around throwing compound //= (BIP032 round 20)

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: unsupported: 'export'
export def f = fn (d: int): int -> (
    try ( var x = 10; x //= d; 1 ) catch _ ( 99 )
)
def z = 0
println(f(z))
```

```diagnostic
warning[W0017]: Variable 'x' is assigned or updated, but its value is never read
  --> <input>:2:11
   |
 2 |     try ( var x = 10; x //= d; 1 ) catch _ ( 99 )
   |           ^^^^^^^^^^ modified but never read
```

```stdout
99
```

## HirDcePass must not drop dead local block with throwing compound //= (BIP032 round 20)

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: unsupported: 'export'
export def f = fn (d: int): int -> (
    def _ = ( var x = 10; x //= d; 1 )
    42
)
def z = 0
println(f(z))
```

```diagnostic
warning[W0017]: Variable 'x' is assigned or updated, but its value is never read
  --> <input>:2:15
   |
 2 |     def _ = ( var x = 10; x //= d; 1 )
   |               ^^^^^^^^^^ modified but never read
```

```error
java.lang.ArithmeticException: / by zero
```

## Match pattern containing try/catch must pass JVM bytecode verification (BIP032 round 20)

```babble
# skip interpreter-lean: unsupported: 'export'
export def f = fn (x: int): int -> (
    match x
    case (try ( 10 // x ) catch _ ( 0 )) then ( 1 )
    else ( 2 )
)
def z = 0
println(f(z))
```

```stdout
1
```

## HirLicmPass must not hoist fresh reference-identity allocation out of loop breaking same() (BIP032 round 20)

```babble
# skip interpreter-lean: unsupported: 'list'
def W = record (xs: list of int)
def mk = fn nothrow (a: int): W -> ( if a == -9 then ( return W(freeze(list())) ); W(freeze(list(a))) )
export def test = fn (k: int): bool -> (
    var p: W? = null; var d = false; var i = 0
    while i < 2 do (
        def c = mk(k)
        if p != null and same(c, p) then ( d = true )
        p = c; i += 1
    )
    d
)
println(test(0))
```

```stdout
false
```

## InlinePass must not skip TDZ check for method invoked via this-capturing closure field (BIP032 round 20)

```babble
def C = class () (
    var f: fn (): int = fn (): int -> ( this.m() )
    def a: int = (this.f)()
    def m = fn (): int -> ( 5 )
)
println(C().a)
```

```error
Member used before definition: m
```

## AeGraphBuilder must not hoist CSE expression across same-statement conditional mutation (BIP032 round 20)

```babble
# skip interpreter-lean: unsupported: 'export'
export def test = fn (flag: bool): int -> (
    var x = 10
    def a = (if flag then ( x = 20 ) else ( 0 )) + (x * 3)
    def b = x * 3
    a + b
)
def f = true
println(test(f))
```

```stdout
140
```
