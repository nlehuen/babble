# Ranges, Counted Loops, and Floored Division Lowering and Optimization

References: `BIP031`, `BIP039`, `org.babblelang.opt.hir.{HirEGraphSimplifyPass,HirConstFolder,HirDcePass,HirSccpPass,HirAeGraphPass}`.

## Floored mod and integer division constant folding and algebraic identities

```babble
def arith = fn (x: int): int -> (
    def c = (-7 // 3) + (-7 % 3)
    def id = (x // 1) + (x % 1) + ((x % 5) % 5) + (0 % 5) + (5 // 5)
    c + id + (x // -1)
)
assert(arith(12) == 2 and arith(-7) == 3)
```

```hir
;; hir -O0 fn=arith
fn arith (x:int) -> int {nothrow unique}
  (def c (+:int (//:int -7:int 3:int) (%:int -7:int 3:int)))
  (def id (+:int (+:int (+:int (+:int (//:int var(x) 1:int) (%:int var(x) 1:int)) (%:int (%:int var(x) 5:int) 5:int)) (%:int 0:int 5:int)) (//:int 5:int 5:int)))
  (+:int (+:int var(c) var(id)) (//:int var(x) -1:int))
```

```hir
;; hir -O1 fn=arith
fn arith (x:int) -> int {nothrow unique}
  (def id (+:int (+:int var(x) (%:int var(x) 5:int)) 1:int))
  (-:int (+:int var(id) -1:int) var(x))
```

```hir
;; hir -O2 fn=arith
fn arith (x:int) -> int {nothrow unique}
  (block
    (def $cse0 (%:int var(x) 5:int))
    var($cse0))
```

## Zero-divisor throw folding and dead-code pruning

```babble
def divZero = fn (x: int): int -> (
    def d = 0
    def q = x // d
    q + 999
)
divZero(7)
```

```error
java.lang.ArithmeticException: / by zero
```

```hir
;; hir -O0 fn=divZero
fn divZero (x:int) -> int {pure unique}
  (def d 0:int)
  (def q (//:int var(x) var(d)))
  (+:int var(q) 999:int)
```

```hir
;; hir -O1 fn=divZero
fn divZero (x:int) -> int {pure unique}
  (throw (jnew ArithmeticException "/ by zero"))
```

```hir
;; hir -O2 fn=divZero
fn divZero (x:int) -> int {pure unique}
  (def q (throw (jnew ArithmeticException "/ by zero")))
```

## Counted range for loop lowering without allocation

```babble
def sumTo = fn (n: int): int -> (
    var acc = 0
    for i in 0..<n do ( acc += i )
    acc
)
assert(sumTo(0) == 0 and sumTo(5) == 10)
```

```hir
;; hir -O0 fn=sumTo
fn sumTo (n:int) -> int {nothrow unique}
  (def acc 0:int)
  (for-range i ..< 0:int var(n)
    (block
      (set acc += var(i))))
  var(acc)
```

```hir
;; hir -O1 fn=sumTo
fn sumTo (n:int) -> int {nothrow unique}
  (def acc 0:int)
  (for-range i ..< 0:int var(n)
    (block
      (set acc += var(i))))
  var(acc)
```

```hir
;; hir -O2 fn=sumTo
fn sumTo (n:int) -> int {nothrow unique}
  (def acc 0:int)
  (for-range i ..< 0:int var(n)
    (block
      (set acc += var(i))))
  var(acc)
```

## Stepped and reversed counted range for loop lowering

```babble
# skip interpreter-lean: unsupported: member step of range
def sumRevStep = fn (n: int): int -> (
    var acc = 0
    for i in (3..<n).step(5).reversed() do ( acc += i )
    acc
)
assert(sumRevStep(3) == 0 and sumRevStep(20) == 42)
```

```hir
;; hir -O0 fn=sumRevStep
fn sumRevStep (n:int) -> int {nothrow unique}
  (def acc 0:int)
  (for-range i ..< 3:int var(n) step 5:int reversed
    (block
      (set acc += var(i))))
  var(acc)
```

```hir
;; hir -O1 fn=sumRevStep
fn sumRevStep (n:int) -> int {nothrow unique}
  (def acc 0:int)
  (for-range i ..< 3:int var(n) step 5:int reversed
    (block
      (set acc += var(i))))
  var(acc)
```

```hir
;; hir -O2 fn=sumRevStep
fn sumRevStep (n:int) -> int {nothrow unique}
  (def acc 0:int)
  (for-range i ..< 3:int var(n) step 5:int reversed
    (block
      (set acc += var(i))))
  var(acc)
```

## Inline range contains deforestation and metadata folding

```babble
# skip interpreter-lean: unsupported: member inclusive of range
def mkExclInt = fn (a: int, b: int) -> (a..<b)
def checkRange = fn (x: int): bool -> (
    def inc = (1..10).inclusive()
    def empty = mkExclInt(10, 5).isEmpty()
    inc and empty and (3..<20).step(5).contains(x)
)
assert(checkRange(3) and checkRange(18) and not checkRange(19) and not checkRange(20))
```

```hir
;; hir -O0 fn=checkRange
fn checkRange (x:int) -> bool {nothrow unique}
  (def inc (jcall Range.inclusive (range .. 1:int 10:int)))
  (def empty (jcall Range.isEmpty (call-fn mkExclInt 10:int 5:int)))
  (and (and var(inc) var(empty)) (jcall IntRange.containsInt (jcall IntRange.step (range ..< 3:int 20:int) 5:int) var(x)))
```

```hir
;; hir -O1 fn=checkRange
fn checkRange (x:int) -> bool {nothrow unique}
  (and (and (<=:bool 3:int var(x)) (<:bool var(x) 20:int)) (==:bool (%:int (-:int var(x) 3:int) 5:int) 0:int))
```

```hir
;; hir -O2 fn=checkRange
fn checkRange (x:int) -> bool {nothrow unique}
  (and (and (<=:bool 3:int var(x)) (<:bool var(x) 20:int)) (==:bool (%:int (-:int var(x) 3:int) 5:int) 0:int))
```

## Dead pure range and terminating counted loop elimination

```babble
# skip babblebabble: expects front-end warnings
# skip verifier-lean: outside the fragment: ranges as values
def dropPure = fn (n: int): int -> (
    def unused = 0..<n
    def unusedMod = n % 5
    def unusedLoop = for i in 0..<n do ( def tmp = i * 2; tmp )
    42
)
assert(dropPure(10) == 42)
```

```diagnostic
warning[W0016]: Unused local variable 'unused'
  --> <input>:2:5
   |
 2 |     def unused = 0..<n
   |     ^^^^^^^^^^^^^^^^^^ local variable is never read
   |
   = help: remove the unused declaration or bind to '_' / '_unused'

warning[W0016]: Unused local variable 'unusedMod'
  --> <input>:3:5
   |
 3 |     def unusedMod = n % 5
   |     ^^^^^^^^^^^^^^^^^^^^^ local variable is never read
   |
   = help: remove the unused declaration or bind to '_' / '_unusedMod'

warning[W0016]: Unused local variable 'unusedLoop'
  --> <input>:4:5
   |
 4 |     def unusedLoop = for i in 0..<n do ( def tmp = i * 2; tmp )
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ local variable is never read
   |
   = help: remove the unused declaration or bind to '_' / '_unusedLoop'
```

```hir
;; hir -O0 fn=dropPure
fn dropPure (n:int) -> int {nothrow unique}
  (def unused (range ..< 0:int var(n)))
  (def unusedMod (%:int var(n) 5:int))
  (def unusedLoop
    (for-range i ..< 0:int var(n)
      (block
        (def tmp (*:int var(i) 2:int))
        var(tmp))))
  42:int
```

```hir
;; hir -O1 fn=dropPure
fn dropPure (n:int) -> int {nothrow unique}
  42:int
```

```hir
;; hir -O2 fn=dropPure
fn dropPure (n:int) -> int {nothrow unique}
  42:int
```

## Range start and end constant folding across scalar kinds

```babble
# skip interpreter-lean: unsupported: char literal
def bounds = fn (): bool -> (
    def a = (1..10).start() + (1..10).end() == 11
    def b = (10L..20L).start() + (10L..20L).end() == 30L
    def c = ('a'..'z').start() == 'a' and ('a'..'z').end() == 'z'
    def d = (1.5..4.5).start() + (1.5..4.5).end() == 6.0
    a and b and c and d
)
assert(bounds())
```

```hir
;; hir -O0 fn=bounds
fn bounds () -> bool {nothrow unique}
  (def a (==:bool (+:int (jcall IntRange.startInt (range .. 1:int 10:int)) (jcall IntRange.endInt (range .. 1:int 10:int))) 11:int))
  (def b (==:bool (+:long (jcall LongRange.startLong (range .. 10:long 20:long)) (jcall LongRange.endLong (range .. 10:long 20:long))) 30:long))
  (def c (and (==:bool (jcall CharRange.startChar (range .. 'a' 'z')) 'a') (==:bool (jcall CharRange.endChar (range .. 'a' 'z')) 'z')))
  (def d (==:bool (+:double (jcall DoubleRange.startDouble (range .. 1.5:double 4.5:double)) (jcall DoubleRange.endDouble (range .. 1.5:double 4.5:double))) 6.0:double))
  (and (and (and var(a) var(b)) var(c)) var(d))
```

```hir
;; hir -O1 fn=bounds
fn bounds () -> bool {nothrow unique}
  true:bool
```

```hir
;; hir -O2 fn=bounds
fn bounds () -> bool {nothrow unique}
  true:bool
```

## Int and long range isEmpty and stepped contains folding

```babble
# skip interpreter-lean: unsupported: char literal
def rxi = fn (a: int, b: int) -> (a..<b)
def rxl = fn (a: long, b: long) -> (a..<b)
def checkEmpty = fn (x: long): bool -> (
    def a = not (1..5).isEmpty() and rxi(5, 5).isEmpty() and not (1L..5L).isEmpty() and rxl(5L, 5L).isEmpty()
    a and (0L..<100L).step(5L).contains(x)
)
assert(checkEmpty(15L) and not checkEmpty(14L))
```

```hir
;; hir -O0 fn=checkEmpty
fn checkEmpty (x:long) -> bool {nothrow unique}
  (def a (and (and (and (not (jcall Range.isEmpty (range .. 1:int 5:int))) (jcall Range.isEmpty (call-fn rxi 5:int 5:int))) (not (jcall Range.isEmpty (range .. 1:long 5:long)))) (jcall Range.isEmpty (call-fn rxl 5:long 5:long))))
  (and var(a) (jcall LongRange.containsLong (jcall LongRange.step (range ..< 0:long 100:long) 5:long) var(x)))
```

```hir
;; hir -O1 fn=checkEmpty
fn checkEmpty (x:long) -> bool {nothrow unique}
  (and (and (<=:bool 0:long var(x)) (<:bool var(x) 100:long)) (==:bool (%:long var(x) 5:long) 0:long))
```

```hir
;; hir -O2 fn=checkEmpty
fn checkEmpty (x:long) -> bool {nothrow unique}
  (and (and (<=:bool 0:long var(x)) (<:bool var(x) 100:long)) (==:bool (%:long var(x) 5:long) 0:long))
```

## Char and double range isEmpty folding

```babble
# skip interpreter-lean: unsupported: char literal
def ric = fn (a: char, b: char) -> (a..b)
def rxc = fn (a: char, b: char) -> (a..<b)
def checkCharDoubleEmpty = fn (): bool -> (
    not ('a'..'z').isEmpty() and ric('z', 'a').isEmpty() and rxc('a', 'a').isEmpty() and (2.0..1.0).isEmpty()
)
assert(checkCharDoubleEmpty())
```

```hir
;; hir -O0 fn=checkCharDoubleEmpty
fn checkCharDoubleEmpty () -> bool {nothrow unique}
  (and (and (and (not (jcall Range.isEmpty (range .. 'a' 'z'))) (jcall Range.isEmpty (call-fn ric 'z' 'a'))) (jcall Range.isEmpty (call-fn rxc 'a' 'a'))) (jcall Range.isEmpty (range .. 2.0:double 1.0:double)))
```

```hir
;; hir -O1 fn=checkCharDoubleEmpty
fn checkCharDoubleEmpty () -> bool {nothrow unique}
  true:bool
```

```hir
;; hir -O2 fn=checkCharDoubleEmpty
fn checkCharDoubleEmpty () -> bool {nothrow unique}
  true:bool
```

## Long floored division folding and same-leaf if collapse

```babble
# skip babblebabble: expects front-end warnings
def longOps = fn (flag: bool, x: int): long -> (
    def c = (-7L // 3L) + (-7L % 3L) + (10L // 3L) + (10L % 3L)
    def same1 = if flag then (x) else (x)
    def same2 = if flag then (4) else (4)
    c + same1 + same2
)
assert(longOps(true, 10) == 17L and longOps(false, 10) == 17L)
```

```diagnostic
warning[W0014]: Duplicate if/else branches: 'then' and 'else' have identical bodies
  --> <input>:3:17
   |
 3 |     def same1 = if flag then (x) else (x)
   |                 ^^^^^^^^^^^^^^^^^^^^^^^^^ both branches execute identical code

warning[W0014]: Duplicate if/else branches: 'then' and 'else' have identical bodies
  --> <input>:4:17
   |
 4 |     def same2 = if flag then (4) else (4)
   |                 ^^^^^^^^^^^^^^^^^^^^^^^^^ both branches execute identical code
```

```hir
;; hir -O0 fn=longOps
fn longOps (flag:bool, x:int) -> long {nothrow unique}
  (def c (+:long (+:long (+:long (//:long -7:long 3:long) (%:long -7:long 3:long)) (//:long 10:long 3:long)) (%:long 10:long 3:long)))
  (def same1 (if var(flag) (block var(x)) (block var(x))))
  (def same2 (if var(flag) (block 4:int) (block 4:int)))
  (+:long (+:long var(c) (convert[long] var(same1))) (convert[long] var(same2)))
```

```hir
;; hir -O1 fn=longOps
fn longOps (flag:bool, x:int) -> long {nothrow unique}
  (def same1 (if var(flag) var(x) var(x)))
  (def same2 (if var(flag) 4:int 4:int))
  (+:long (+:long (convert[long] var(same1)) 3:long) (convert[long] var(same2)))
```

```hir
;; hir -O2 fn=longOps
fn longOps (flag:bool, x:int) -> long {nothrow unique}
  (def same1 (if var(flag) var(x) var(x)))
  (+:long (convert[long] var(same1)) 7:long)
```

## Impure zero-divisor preserves side effect before throwing

```babble
# skip babblebabble: uses Java classes
# skip verifier-lean: outside the fragment: typed catch
# skip wasm: not portable: java.lang.ArithmeticException
var ticks = 0
def bump = fn io (): int -> (ticks += 1; ticks)
def runDiv = fn io (): int -> (
    def z = 0
    try (bump() // z) catch: java.lang.ArithmeticException (-1)
)
assert(runDiv() == -1 and ticks == 1)
```

```hir
;; hir -O0 fn=runDiv
fn runDiv () -> int {io}
  (def z 0:int)
  (try
    (block
      (//:int (call-fn bump) var(z)))
    (catch _:java|java.lang.ArithmeticException
      -1:int))
```

```hir
;; hir -O1 fn=runDiv
fn runDiv () -> int {io}
  (try
    (block
      (block
        (call-fn bump)
        (throw (jnew ArithmeticException "/ by zero"))))
    (catch _:java|java.lang.ArithmeticException
      -1:int))
```

```hir
;; hir -O2 fn=runDiv
fn runDiv () -> int {io}
  (try
    (block
      (block
        (call-fn bump)
        (throw (jnew ArithmeticException "/ by zero"))))
    (catch _:java|java.lang.ArithmeticException
      -1:int))
```
