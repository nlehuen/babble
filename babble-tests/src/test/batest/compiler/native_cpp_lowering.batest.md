# Native C++17 (Cosmopolitan) lowering invariants

References: BIP050-I1, BIP050-D3, BIP050-D4, BIP050-D5, BIP024, BIP028, BIP061-I5, BIP062

## Two's-complement wrapping arithmetic and MIN_VALUE division edge cases (BIP050-I1)

```babble
;; skip interpreter-lean: unsupported: 'long'
def wrapOps = fn (minInt: int, maxInt: int, negOne: int): long -> (
    def negMin = -minInt
    def addWrap = maxInt + 1
    def divMin = minInt // negOne
    def modMin = minInt mod negOne
    long(negMin) + long(addWrap) + long(divMin) + long(modMin)
)
println(wrapOps(-2147483648, 2147483647, -1))
```

```stdout
-6442450944
```

```hir
;; hir -O0,-O1 fn=wrapOps
fn wrapOps (minInt:int, maxInt:int, negOne:int) -> long {pure unique}
  (def negMin (neg var(minInt)))
  (def addWrap (+:int var(maxInt) 1:int))
  (def divMin (//:int var(minInt) var(negOne)))
  (def modMin (mod:int var(minInt) var(negOne)))
  (+:long (+:long (+:long (proven-convert[long] var(negMin)) (proven-convert[long] var(addWrap))) (proven-convert[long] var(divMin))) (proven-convert[long] var(modMin)))
```

```hir
;; hir -O2 fn=wrapOps
fn wrapOps (minInt:int, maxInt:int, negOne:int) -> long {pure unique}
  (def negMin (neg var(minInt)))
  (def addWrap (+:int var(maxInt) 1:int))
  (def divMin (//:int var(minInt) var(negOne)))
  (def modMin (mod:int var(minInt) var(negOne)))
  (+:long (+:long (+:long (proven-convert[long] var(negMin)) (proven-convert[long] var(addWrap))) (proven-convert[long] var(divMin))) (proven-convert[long] var(modMin)))
```

```cpp
// cpp -O1,-O2 check fn=wrapOps
contains babble::bb_floordiv<int32_t>
contains babble::bb_floormod<int32_t>
!contains noexcept
```

## Floored integer division and modulo across all sign quadrants (BIP050-I1)

```babble
;; skip interpreter-lean: unsupported: 'string'
def checkFloor = fn (a: int, b: int): string -> (
    string(a // b) + ":" + string(a mod b)
)
println(checkFloor(7, 3), " ", checkFloor(-7, 3), " ", checkFloor(7, -3), " ", checkFloor(-7, -3))
```

```stdout
2:1 -3:2 -3:-2 2:-1
```

```hir
;; hir -O0,-O1,-O2 fn=checkFloor
fn checkFloor (a:int, b:int) -> obj {pure unique}
  (+:obj (+:obj (call name(string) (//:int var(a) var(b))) ":") (call name(string) (mod:int var(a) var(b))))
```

```cpp
// cpp -O1,-O2 check fn=checkFloor
contains babble::bb_floordiv<int32_t>
contains babble::bb_floormod<int32_t>
contains babble::bb_concat
```

## Dual IEEE-754 floating-point comparison vs total ordering (BIP061-I5)

```babble
;; skip interpreter-lean: unsupported: 'string'
def fpCheck = fn (z: double, nanOther: double): string -> (
    def nan = z / z
    def negZero = -z
    def ieee = (nan <> nanOther) and (negZero == z)
    def totalNeg = not same(negZero, z)
    def totalNan = same(nan, nanOther)
    string(ieee) + ":" + string(totalNeg) + ":" + string(totalNan)
)
println(fpCheck(0.0, 0.0 / 0.0))
```

```stdout
true:true:true
```

```hir
;; hir -O0,-O1,-O2 fn=fpCheck
fn fpCheck (z:double, nanOther:double) -> obj {nothrow unique}
  (def nan (/:double var(z) var(z)))
  (def negZero (neg var(z)))
  (def ieee (and (<>:bool var(nan) var(nanOther)) (==:bool var(negZero) var(z))))
  (def totalNeg (not (call name(same) var(negZero) var(z))))
  (def totalNan (call name(same) var(nan) var(nanOther)))
  (+:obj (+:obj (+:obj (+:obj (call name(string) var(ieee)) ":") (call name(string) var(totalNeg))) ":") (call name(string) var(totalNan)))
```

```cpp
// cpp -O1,-O2 check fn=fpCheck
contains noexcept
contains babble::bb_f64_total_cmp
```

## Constant-stack self tail call lowers to BABBLE_MUSTTAIL and noexcept (BIP024, BIP050-D3)

```babble
;; skip verifier-lean: Featherweight out of fuel
def sumTail = fn (n: int, acc: long): long -> (
    if n <= 0 then (acc) else (recurse(n - 1, acc + n))
)
println(sumTail(100000, 0L))
```

```stdout
5000050000
```

```hir
;; hir -O0 fn=sumTail
fn sumTail (n:int, acc:long) -> long {nothrow unique}
  (if (<=:bool var(n) 0:int) (block var(acc)) (block (tail-call sumTail (-:int var(n) 1:int) (+:long var(acc) (convert[long] var(n))))))
```

```hir
;; hir -O1,-O2 fn=sumTail
fn sumTail (n:int, acc:long) -> long {nothrow unique}
  (if (<=:bool var(n) 0:int) var(acc) (tail-call sumTail (-:int var(n) 1:int) (+:long var(acc) (convert[long] var(n)))))
```

```cpp
// cpp -O1,-O2 check fn=sumTail
contains noexcept
contains BABBLE_MUSTTAIL return
!contains bcall
```

## Nullable Opt<T> scalars, bounded discrete scalar casts, and loops (BIP047-I7, BIP050-I1)

```babble
;; skip interpreter-lean: unsupported: 'is'
def probeOpt = fn (x: int?): int -> (
    if x is int(> 0, != 5) then (
        x + 10
    ) else (
        -1
    )
)
var total = 0
for i in 0..6 then (
    total += probeOpt(i)
)
total += probeOpt(null)
println(total)
```

```stdout
63
```

```hir
;; hir -O0 fn=probeOpt
fn probeOpt (x:obj) -> int {nothrow unique}
  (if (is var(x) bounded|int(> 0, != 5)|int:1..4;6..2147483647) (block (+:int (narrow.is[bounded|int(> 0, != 5)|int:1..4;6..2147483647] var(x)) 10:int)) (block -1:int))
```

```hir
;; hir -O1,-O2 fn=probeOpt
fn probeOpt (x:obj) -> int {nothrow unique}
  (if (is var(x) bounded|int(> 0, != 5)|int:1..4;6..2147483647) (+:int (narrow.is[bounded|int(> 0, != 5)|int:1..4;6..2147483647] var(x)) 10:int) -1:int)
```

```cpp
// cpp -O1,-O2 check fn=probeOpt
contains babble::Opt<int32_t>
contains noexcept
```

## UTF-8 BabbleString indexing and substring with astral UTF-16 code units (BIP050-D5)

```babble
;; skip interpreter-lean: unsupported: 'string'
def strOps = fn (s: string): string -> (
    string(s.length()) + ":" + s.substring(0, 2) + ":" + string(int(s.charAt(1)))
)
println(strOps("Aé😊B"))
```

```stdout
5:Aé:233
```

```hir
;; hir -O0,-O1,-O2 fn=strOps
fn strOps (s:obj) -> obj {pure unique}
  (+:obj (+:obj (+:obj (+:obj (call name(string) (jcall String.length var(s))) ":") (jcall String.substring var(s) 0:int 2:int)) ":") (call name(string) (proven-convert[int] (jcall String.charAt var(s) 1:int))))
```

```cpp
// cpp -O1,-O2 check fn=strOps
contains babble::bb_str_length
contains babble::bb_str_substring
contains babble::bb_str_char_at
```

## Throwing finally attaches suppressed exception to primary exception (BIP028-D5, BIP050-D4)

```babble
;; skip babblebabble: expects front-end warnings
try (
    throw exception("primary")
) finally (
    throw exception("from-finally")
)
```

```error
primary
```

```stderr
Warning: Throwing an exception from a 'finally' block discards any active exception from the 'try' block
```

## Zero-hot-cost bcall cold unwind and [inlined] stacktrace parity (BIP050-D4, BIP062)

```babble
def leafFail = fn (z: int): int -> (100 // z)
def midInline = fn (z: int): int -> (leafFail(z) + 1)
def outerCall = fn (z: int): int -> (midInline(z) * 2)
def deepCall = fn (depth: int, z: int): int -> (
    if depth <= 0 then (outerCall(z)) else (recurse(depth - 1, z) + 1)
)
println(deepCall(1, 0))
```

```error
java.lang.ArithmeticException: / by zero
```

```stacktrace
# stacktrace -O0
at leafFail (<input>:1)
at midInline (<input>:2)
at outerCall (<input>:3)
at deepCall (<input>:5)
at deepCall (<input>:5)
at <module> (<input>:7)
```

```stacktrace
# stacktrace -O1,-O2
at leafFail (<input>:1) [inlined]
at midInline (<input>:2) [inlined]
at outerCall (<input>:3) [inlined]
at deepCall (<input>:5)
at deepCall (<input>:5)
at <module> (<input>:7)
```

## Disjoint concrete pointer parameters emit BABBLE_RESTRICT (BIP050-I4)

```babble
;; skip interpreter-lean: unsupported: 'array'
export def scaleWeighted = fn (dst: mut array of double, weights: array of int): double -> (
    var sum = 0.0
    def n = dst.size()
    for i in 0..<n then (
        def v = dst.get(i) * double(weights.get(i))
        dst.set(i, v)
        sum += v
    )
    sum
)
def xs = (array of double).of(1.5, 2.5, 3.0)
def ws = (array of int).of(2, 4, 5)
println(scaleWeighted(xs, ws))
```

```stdout
28.0
```

```hir
;; hir -O0 fn=scaleWeighted
fn scaleWeighted (dst:obj, weights:obj) -> double {unique}
  (def sum 0.0:double)
  (def n (array-op SIZE var(dst)))
  (for-range i ..< 0:int var(n)
    (block
      (def v (*:double (array-op GET var(dst) var(i)) (proven-convert[double] (array-op GET var(weights) var(i)))))
      (array-op SET var(dst) var(i) var(v))
      (set sum += var(v))))
  var(sum)
```

```hir
;; hir -O1 fn=scaleWeighted
fn scaleWeighted (dst:obj, weights:obj) -> double {unique}
  (def sum 0.0:double)
  (def n (array-op SIZE var(dst)))
  (for-range i ..< 0:int var(n)
    (block
      (def v (*:double (array-op GET var(dst) var(i)) (proven-convert[double] (array-op GET var(weights) var(i)))))
      (array-op SET var(dst) var(i) var(v))
      (set sum += var(v))))
  var(sum)
```

```hir
;; hir -O2 fn=scaleWeighted
fn scaleWeighted (dst:obj, weights:obj) -> double {unique}
  (def sum 0.0:double)
  (def n (array-op SIZE var(dst)))
  (for-range i ..< 0:int var(n)
    (block
      (def v (*:double (array-op GET var(dst) var(i)) (proven-convert[double] (array-op GET var(weights) var(i)))))
      (array-op SET var(dst) var(i) var(v))
      (set sum += var(v))))
  var(sum)
```

```cpp
// cpp -O1,-O2 check fn=scaleWeighted
contains babble::BabbleDoubleArray* BABBLE_RESTRICT
contains const babble::BabbleIntArray* BABBLE_RESTRICT
```
