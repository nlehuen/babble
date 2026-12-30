# E-Graph Pipeline Fusion, Filter Reordering, Map Push-Down & Distinct Push-Down

References: BIP042-I3, BIP014-I5, org.babblelang.opt.hir.PipelineRewritePass, org.babblelang.ir.egraph.PipelineRules

```babble
# babble preamble
def encode = fn axiom pure nothrow monotone injective (x: int): double -> (
    def r = x * 10.0 + 5.0
    try (r) finally ()
)

def clampPos = fn axiom pure nothrow monotone (x: int): int -> (
    def r = if x < 0 then ( 0 ) else ( x )
    try (r) finally ()
)

def slowCheck = fn axiom pure nothrow (x: int): bool -> (
    def r = (x * 7 + 3) % 5 == 0
    try (r) finally ()
)
```

```skip
interpreter-lean: unsupported: 'list'; unsupported: 'set'
```

## Multi-stage producer-consumer list fusion (R1)

```babble
def sumPipeline = fn (n: int): int -> (
    def evens = list of int ()
    for x in 0..<n do ( if x % 2 == 0 then ( evens.add(x) ) )
    def mapped = list of int ()
    for y in evens do ( mapped.add(y * 3 + 1) )
    var total = 0
    for z in mapped do ( total += z )
    total
)
assert(sumPipeline(0) == 0 and sumPipeline(1) == 1 and sumPipeline(10) == 65)
```

```hir
;; hir -O0 fn=sumPipeline
fn sumPipeline (n:int) -> int {nothrow unique}
  (def evens (core-new list))
  (for-range x ..< 0:int var(n)
    (block
      (if (==:bool (%:int var(x) 2:int) 0:int) (box (block (jcall List.add var(evens) var(x)))))))
  (def mapped (core-new list))
  (for y in var(evens)
    (block
      (jcall List.add var(mapped) (+:int (*:int var(y) 3:int) 1:int))))
  (def total 0:int)
  (for z in var(mapped)
    (block
      (set total += var(z))))
  var(total)
```

```hir
;; hir -O1 fn=sumPipeline
fn sumPipeline (n:int) -> int {nothrow unique}
  (def evens (core-new list))
  (for-range x ..< 0:int var(n)
    (block
      (if (==:bool (%:int var(x) 2:int) 0:int) (box (jcall List.add var(evens) var(x))))))
  (def mapped (core-new list))
  (for y in var(evens)
    (block
      (jcall List.add var(mapped) (+:int (*:int var(y) 3:int) 1:int))))
  (def total 0:int)
  (for z in var(mapped)
    (block
      (set total += var(z))))
  var(total)
```

```hir
;; hir -O2 fn=sumPipeline
fn sumPipeline (n:int) -> int {nothrow unique}
  (def total 0:int)
  (for-range x ..< 0:int var(n)
    (block
      (if (==:bool (%:int var(x) 2:int) 0:int)
        (block
          (def z#0 (+:int (*:int var(x) 3:int) 1:int))
          (box (set total += var(z#0)))))))
  var(total)
```

## Nested filter fusion and guard-safe cost reordering (R2, R3)

```babble
def reorderFilters = fn (xs: list of int): int -> (
    var acc = 0
    for x in xs do (
        if slowCheck(x) then ( if x > 0 then ( acc += x ) )
    )
    acc
)
assert(reorderFilters(list of int (-11, -6, 0, 1, 6, 11, 16)) == 34)
```

```hir
;; hir -O0 fn=reorderFilters
fn reorderFilters (xs:obj) -> int {pure unique}
  (def acc 0:int)
  (for x in var(xs)
    (block
      (if (call-fn slowCheck var(x)) (block (if (>:bool var(x) 0:int) (box (block (set acc += var(x)))))))))
  var(acc)
```

```hir
;; hir -O1 fn=reorderFilters
fn reorderFilters (xs:obj) -> int {pure unique}
  (def acc 0:int)
  (for x in var(xs)
    (block
      (if (>:bool var(x) 0:int) (if (block
            (def r (==:bool (%:int (+:int (*:int var(x) 7:int) 3:int) 5:int) 0:int))
            var(r)) (box (set acc += var(x)))))))
  var(acc)
```

```hir
;; hir -O2 fn=reorderFilters
fn reorderFilters (xs:obj) -> int {pure unique}
  (def acc 0:int)
  (for x in var(xs)
    (block
      (if (and (>:bool var(x) 0:int) (block
            (def r (==:bool (%:int (+:int (*:int var(x) 7:int) 3:int) 5:int) 0:int))
            var(r))) (box (set acc += var(x))))))
  var(acc)
```

## Guarded and throwing filter bailout (R3 preserves guard order)

```babble
def guardedFilters = fn (xs: list of int, ss: list of string?): int -> (
    var acc = 0
    for x in xs do ( if x != 0 then ( if 100 // x > 5 then ( acc += x ) ) )
    for s in ss do ( if s != null then ( if s.length() > 1 then ( acc += s.length() ) ) )
    acc
)
assert(guardedFilters(list of int (0, 5, 10, 20), list of string? (null, "a", "hi", "abc")) == 20)
```

```hir
;; hir -O0 fn=guardedFilters
fn guardedFilters (xs:obj, ss:obj) -> int {pure unique}
  (def acc 0:int)
  (for x in var(xs)
    (block
      (if (!=:bool var(x) 0:int) (block (if (>:bool (//:int 100:int var(x)) 5:int) (box (block (set acc += var(x)))))))))
  (for s in var(ss)
    (block
      (if (!=:bool var(s) null) (block (if (>:bool (jcall String.length (narrow.nonnull var(s))) 1:int) (box (block (set acc += (jcall String.length (narrow.nonnull var(s)))))))))))
  var(acc)
```

```hir
;; hir -O1 fn=guardedFilters
fn guardedFilters (xs:obj, ss:obj) -> int {pure unique}
  (def acc 0:int)
  (for x in var(xs)
    (block
      (if (!=:bool var(x) 0:int) (if (>:bool (//:int 100:int var(x)) 5:int) (box (set acc += var(x)))))))
  (for s in var(ss)
    (block
      (if (!=:bool var(s) null) (if (>:bool (jcall String.length (narrow.nonnull var(s))) 1:int) (box (set acc += (jcall String.length (narrow.nonnull var(s)))))))))
  var(acc)
```

```hir
;; hir -O2 fn=guardedFilters
fn guardedFilters (xs:obj, ss:obj) -> int {pure unique}
  (def acc 0:int)
  (for x in var(xs)
    (block
      (if (and (!=:bool var(x) 0:int) (>:bool (//:int 100:int var(x)) 5:int)) (box (set acc += var(x))))))
  (for s in var(ss)
    (block
      (if (and (!=:bool var(s) null) (>:bool (jcall String.length (narrow.nonnull var(s))) 1:int)) (box (set acc += (jcall String.length (narrow.nonnull var(s))))))))
  var(acc)
```

## Map-filter push-down (R4 Case 4a: binder-independent predicate)

```babble
def pushDownMap = fn (xs: list of int): double -> (
    var total = 0.0
    for x in xs do (
        def y = encode(x)
        if x > 0 then ( total += y )
    )
    total
)
assert(pushDownMap(list of int (-3, 0, 1, 2)) == 40.0)
```

```hir
;; hir -O0 fn=pushDownMap
fn pushDownMap (xs:obj) -> double {pure unique}
  (def total 0.0:double)
  (for x in var(xs)
    (block
      (def y (call-fn encode var(x)))
      (if (>:bool var(x) 0:int) (box (block (set total += var(y)))))))
  var(total)
```

```hir
;; hir -O1 fn=pushDownMap
fn pushDownMap (xs:obj) -> double {pure unique}
  (def total 0.0:double)
  (for x in var(xs)
    (block
      (def y
        (block
          (def r (+:double (*:double (convert[double] var(x)) 10.0:double) 5.0:double))
          var(r)))
      (if (>:bool var(x) 0:int) (box (set total += var(y))))))
  var(total)
```

```hir
;; hir -O2 fn=pushDownMap
fn pushDownMap (xs:obj) -> double {pure unique}
  (def total 0.0:double)
  (for x in var(xs)
    (block
      (if (>:bool var(x) 0:int)
        (block
          (def y
            (block
              (def r (+:double (*:double (convert[double] var(x)) 10.0:double) 5.0:double))
              var(r)))
          (box (set total += var(y)))))))
  var(total)
```

## Injective distinct push-down (R5)

```babble
def distinctPush = fn (xs: list of int): int -> (
    def seen = set of double ()
    def out = list of double ()
    for x in xs do (
        def y = encode(x)
        if seen.add(y) then ( out.add(y) )
    )
    out.size()
)
assert(distinctPush(list of int (1, 2, 1, 3, 2)) == 3)
```

```hir
;; hir -O0 fn=distinctPush
fn distinctPush (xs:obj) -> int {pure unique}
  (def seen (core-new set))
  (def out (core-new list))
  (for x in var(xs)
    (block
      (def y (call-fn encode var(x)))
      (if (jcall Set.add var(seen) var(y)) (box (block (jcall List.add var(out) var(y)))))))
  (jcall List.size var(out))
```

```hir
;; hir -O1 fn=distinctPush
fn distinctPush (xs:obj) -> int {pure unique}
  (def seen (core-new set))
  (def out (core-new list))
  (for x in var(xs)
    (block
      (def y
        (block
          (def r (+:double (*:double (convert[double] var(x)) 10.0:double) 5.0:double))
          var(r)))
      (if (jcall Set.add var(seen) var(y)) (box (jcall List.add var(out) var(y))))))
  (jcall List.size var(out))
```

```hir
;; hir -O2 fn=distinctPush
fn distinctPush (xs:obj) -> int {pure unique}
  (def seen (core-new set))
  (def out (core-new list))
  (for x in var(xs)
    (block
      (if (jcall Set.add var(seen) (box var(x)))
        (block
          (def y
            (block
              (def r (+:double (*:double (convert[double] var(x)) 10.0:double) 5.0:double))
              var(r)))
          (box (jcall List.add var(out) var(y)))))))
  (jcall List.size var(out))
```

## Distinct bailouts: non-injective map and escaping seen set

```babble
def distinctBailout = fn (xs: list of int): int -> (
    def s1 = set of int ()
    var c1 = 0
    for x in xs do ( def y = clampPos(x); if s1.add(y) then ( c1 += 1 ) )
    def s2 = set of double ()
    var c2 = 0
    for x in xs do ( def y = encode(x); if s2.add(y) then ( c2 += 1 ) )
    c1 + c2 + s2.size()
)
assert(distinctBailout(list of int (-5, -2, 0, 1, 1)) == 10)
```

```hir
;; hir -O0 fn=distinctBailout
fn distinctBailout (xs:obj) -> int {pure unique}
  (def s1 (core-new set))
  (def c1 0:int)
  (for x#1 in var(xs)
    (block
      (def y#1 (call-fn clampPos var(x#1)))
      (if (jcall Set.add var(s1) var(y#1)) (box (block (set c1 += 1:int))))))
  (def s2 (core-new set))
  (def c2 0:int)
  (for x#2 in var(xs)
    (block
      (def y#2 (call-fn encode var(x#2)))
      (if (jcall Set.add var(s2) var(y#2)) (box (block (set c2 += 1:int))))))
  (+:int (+:int var(c1) var(c2)) (jcall Set.size var(s2)))
```

```hir
;; hir -O1 fn=distinctBailout
fn distinctBailout (xs:obj) -> int {pure unique}
  (def s1 (core-new set))
  (def c1 0:int)
  (for x#1 in var(xs)
    (block
      (def y#1
        (block
          (def r#1 (if (<:bool var(x#1) 0:int) 0:int var(x#1)))
          var(r#1)))
      (if (jcall Set.add var(s1) var(y#1)) (box (set c1 += 1:int)))))
  (def s2 (core-new set))
  (def c2 0:int)
  (for x#2 in var(xs)
    (block
      (def y#2
        (block
          (def r#2 (+:double (*:double (convert[double] var(x#2)) 10.0:double) 5.0:double))
          var(r#2)))
      (if (jcall Set.add var(s2) var(y#2)) (box (set c2 += 1:int)))))
  (+:int (+:int var(c1) var(c2)) (jcall Set.size var(s2)))
```

```hir
;; hir -O2 fn=distinctBailout
fn distinctBailout (xs:obj) -> int {pure unique}
  (def s1 (core-new set))
  (def c1 0:int)
  (for x#1 in var(xs)
    (block
      (def y#1
        (block
          (def r#1 (if (<:bool var(x#1) 0:int) 0:int var(x#1)))
          var(r#1)))
      (if (jcall Set.add var(s1) var(y#1)) (box (set c1 += 1:int)))))
  (def s2 (core-new set))
  (def c2 0:int)
  (for x#2 in var(xs)
    (block
      (def y#2
        (block
          (def r#2 (+:double (*:double (convert[double] var(x#2)) 10.0:double) 5.0:double))
          var(r#2)))
      (if (jcall Set.add var(s2) var(y#2)) (box (set c2 += 1:int)))))
  (+:int (+:int var(c1) var(c2)) (jcall Set.size var(s2)))
```

## Fusion soundness bailouts: escaping list and mutated iterable

```babble
def fusionEscAndMut = fn (xs: mut list of int): int -> (
    def esc = list of int ()
    for x in xs do ( esc.add(x + 1) )
    var s1 = 0
    for y in esc do ( s1 += y )
    def copy = list of int ()
    for x in xs do ( copy.add(x) )
    for y in copy do ( xs.add(y * 10) )
    s1 + esc.size() + xs.size()
)
assert(fusionEscAndMut(list of int (1, 2)) == 11)
```

```hir
;; hir -O0 fn=fusionEscAndMut
fn fusionEscAndMut (xs:obj) -> int {unique}
  (def esc (core-new list))
  (for x#1 in var(xs)
    (block
      (jcall List.add var(esc) (+:int var(x#1) 1:int))))
  (def s1 0:int)
  (for y#1 in var(esc)
    (block
      (set s1 += var(y#1))))
  (def copy (core-new list))
  (for x#2 in var(xs)
    (block
      (jcall List.add var(copy) var(x#2))))
  (for y#2 in var(copy)
    (block
      (jcall List.add var(xs) (*:int var(y#2) 10:int))))
  (+:int (+:int var(s1) (jcall List.size var(esc))) (jcall List.size var(xs)))
```

```hir
;; hir -O1 fn=fusionEscAndMut
fn fusionEscAndMut (xs:obj) -> int {unique}
  (def esc (core-new list))
  (for x#1 in var(xs)
    (block
      (jcall List.add var(esc) (+:int var(x#1) 1:int))))
  (def s1 0:int)
  (for y#1 in var(esc)
    (block
      (set s1 += var(y#1))))
  (def copy (core-new list))
  (for x#2 in var(xs)
    (block
      (jcall List.add var(copy) var(x#2))))
  (for y#2 in var(copy)
    (block
      (jcall List.add var(xs) (*:int var(y#2) 10:int))))
  (+:int (+:int var(s1) (jcall List.size var(esc))) (jcall List.size var(xs)))
```

```hir
;; hir -O2 fn=fusionEscAndMut
fn fusionEscAndMut (xs:obj) -> int {unique}
  (def esc (core-new list))
  (for x#1 in var(xs)
    (block
      (jcall List.add var(esc) (+:int var(x#1) 1:int))))
  (def s1 0:int)
  (for y#1 in var(esc)
    (block
      (set s1 += var(y#1))))
  (def copy (core-new list))
  (for x#2 in var(xs)
    (block
      (jcall List.add var(copy) var(x#2))))
  (for y#2 in var(copy)
    (block
      (jcall List.add var(xs) (*:int var(y#2) 10:int))))
  (+:int (+:int var(s1) (jcall List.size var(esc))) (jcall List.size var(xs)))
```

## Fusion soundness bailout: consumer mutates variable read by producer

```babble
def fusionMutVar = fn (initBias: int): int -> (
    var bias = initBias
    if initBias > 0 then ( bias += 1 )
    def shifted = list of int ()
    for x in 0..<3 do ( shifted.add(x + bias) )
    var s = 0
    for y in shifted do (
        bias += 100
        s += y
    )
    s + bias
)
assert(fusionMutVar(1) == 311)
```

```hir
;; hir -O0 fn=fusionMutVar
fn fusionMutVar (initBias:int) -> int {nothrow unique}
  (def bias var(initBias))
  (if (>:bool var(initBias) 0:int) (box (block (set bias += 1:int))))
  (def shifted (core-new list))
  (for-range x ..< 0:int 3:int
    (block
      (jcall List.add var(shifted) (+:int var(x) var(bias)))))
  (def s 0:int)
  (for y in var(shifted)
    (block
      (set bias += 100:int)
      (set s += var(y))))
  (+:int var(s) var(bias))
```

```hir
;; hir -O1 fn=fusionMutVar
fn fusionMutVar (initBias:int) -> int {nothrow unique}
  (def bias var(initBias))
  (if (>:bool var(initBias) 0:int) (box (set bias += 1:int)))
  (def shifted (core-new list))
  (for-range x ..< 0:int 3:int
    (block
      (jcall List.add var(shifted) (+:int var(x) var(bias)))))
  (def s 0:int)
  (for y in var(shifted)
    (block
      (set bias += 100:int)
      (set s += var(y))))
  (+:int var(s) var(bias))
```

```hir
;; hir -O2 fn=fusionMutVar
fn fusionMutVar (initBias:int) -> int {nothrow unique}
  (def bias var(initBias))
  (if (>:bool var(initBias) 0:int) (box (set bias += 1:int)))
  (def shifted (core-new list))
  (for-range x ..< 0:int 3:int
    (block
      (jcall List.add var(shifted) (+:int var(x) var(bias)))))
  (def s 0:int)
  (for y in var(shifted)
    (block
      (set bias += 100:int)
      (set s += var(y))))
  (+:int var(s) var(bias))
```

## Fused unary, logic and reversed map-filter push-down (R1 + R4)

```babble
def revPushAndLogic = fn (n: int): double -> (
    def shifted = list of int ()
    for x in 0..n do ( shifted.add(x - 1) )
    var total = 0.0
    for y in shifted do (
        def s = encode(y)
        if encode(4) >= s and (not (y < 0) or y == -1) then ( total += -s )
    )
    total
)
assert(revPushAndLogic(10) == -120.0)
```

```hir
;; hir -O0 fn=revPushAndLogic
fn revPushAndLogic (n:int) -> double {nothrow unique}
  (def shifted (core-new list))
  (for-range x .. 0:int var(n)
    (block
      (jcall List.add var(shifted) (-:int var(x) 1:int))))
  (def total 0.0:double)
  (for y in var(shifted)
    (block
      (def s (call-fn encode var(y)))
      (if (and (>=:bool (call-fn encode 4:int) var(s)) (or (not (<:bool var(y) 0:int)) (==:bool var(y) -1:int))) (box (block (set total += (neg var(s))))))))
  var(total)
```

```hir
;; hir -O1 fn=revPushAndLogic
fn revPushAndLogic (n:int) -> double {nothrow unique}
  (def shifted (core-new list))
  (for-range x .. 0:int var(n)
    (block
      (jcall List.add var(shifted) (-:int var(x) 1:int))))
  (def total 0.0:double)
  (block
    (def $licm0 45.0:double)
    (for y in var(shifted)
      (block
        (def s
          (block
            (def r (+:double (*:double (convert[double] var(y)) 10.0:double) 5.0:double))
            var(r)))
        (if (and (>=:bool var($licm0) var(s)) (or (>=:bool var(y) 0:int) (==:bool var(y) -1:int))) (box (set total += (neg var(s))))))))
  var(total)
```

```hir
;; hir -O2 fn=revPushAndLogic
fn revPushAndLogic (n:int) -> double {nothrow unique}
  (def total 0.0:double)
  (for-range x .. 0:int var(n)
    (block
      (def y#0 (-:int var(x) 1:int))
      (if (>=:bool 4:int var(y#0))
        (block
          (def s
            (block
              (def r (+:double (*:double (convert[double] var(y#0)) 10.0:double) 5.0:double))
              var(r)))
          (box (set total += (neg var(s))))))))
  var(total)
```

## Sequential associative fold over filtered mapped stream

```babble
def sumMax = fn axiom pure nothrow associative (a: int, b: int): int -> (
    def r = if a > b then ( a ) else ( b )
    try (r) finally ()
)
def seqFold = fn (n: int): int -> (
    def tmp = list of int ()
    for x in 0..n do ( tmp.add(x * 2) )
    var best = -1
    for y in tmp do ( if y <= 10 then ( best = sumMax(best, y) ) )
    best
)
assert(seqFold(20) == 10 and seqFold(3) == 6)
```

```hir
;; hir -O0 fn=seqFold
fn seqFold (n:int) -> int {nothrow unique}
  (def tmp (core-new list))
  (for-range x .. 0:int var(n)
    (block
      (jcall List.add var(tmp) (*:int var(x) 2:int))))
  (def best -1:int)
  (for y in var(tmp)
    (block
      (if (<=:bool var(y) 10:int) (box (block (set best (call-fn sumMax var(best) var(y))))))))
  var(best)
```

```hir
;; hir -O1 fn=seqFold
fn seqFold (n:int) -> int {nothrow unique}
  (def tmp (core-new list))
  (for-range x .. 0:int var(n)
    (block
      (jcall List.add var(tmp) (*:int var(x) 2:int))))
  (def best -1:int)
  (for y in var(tmp)
    (block
      (if (<=:bool var(y) 10:int) (box (set best
            (block
              (def r (if (>:bool var(best) var(y)) var(best) var(y)))
              var(r)))))))
  var(best)
```

```hir
;; hir -O2 fn=seqFold
fn seqFold (n:int) -> int {nothrow unique}
  (def best -1:int)
  (for-range x .. 0:int var(n)
    (block
      (def y#0 (*:int var(x) 2:int))
      (if (<=:bool var(y#0) 10:int) (box (set best
            (block
              (def r (if (>:bool var(best) var(y#0)) var(best) var(y#0)))
              var(r)))))))
  var(best)
```

## List-source fusion into fresh output list and local sum (R1)

```babble
def listFuse = fn (xs: list of int): int -> (
    def tmp = list of int ()
    for x in xs do ( tmp.add(x + 1) )
    def out = list of int ()
    var s = 0
    for y in tmp do ( out.add(y * 2); s += y )
    out.size() + s
)
assert(listFuse((list of int).of(1, 2, 3)) == 12)
```

```hir
;; hir -O0 fn=listFuse
fn listFuse (xs:obj) -> int {pure unique}
  (def tmp (core-new list))
  (for x in var(xs)
    (block
      (jcall List.add var(tmp) (+:int var(x) 1:int))))
  (def out (core-new list))
  (def s 0:int)
  (for y in var(tmp)
    (block
      (jcall List.add var(out) (*:int var(y) 2:int))
      (set s += var(y))))
  (+:int (jcall List.size var(out)) var(s))
```

```hir
;; hir -O1 fn=listFuse
fn listFuse (xs:obj) -> int {pure unique}
  (def tmp (core-new list))
  (for x in var(xs)
    (block
      (jcall List.add var(tmp) (+:int var(x) 1:int))))
  (def out (core-new list))
  (def s 0:int)
  (for y in var(tmp)
    (block
      (jcall List.add var(out) (*:int var(y) 2:int))
      (set s += var(y))))
  (+:int (jcall List.size var(out)) var(s))
```

```hir
;; hir -O2 fn=listFuse
fn listFuse (xs:obj) -> int {pure unique}
  (def out (core-new list))
  (def s 0:int)
  (for x in var(xs)
    (block
      (def y#0 (+:int var(x) 1:int))
      (jcall List.add var(out) (*:int var(y#0) 2:int))
      (set s += var(y#0))))
  (+:int (jcall List.size var(out)) var(s))
```

## List-source alias conflict and stepped range bailout

```babble
def listAliasBail = fn (xs: mut list of int): int -> (
    def tmp = list of int ()
    for x in xs do ( tmp.add(x) )
    for y in tmp do ( xs.add(y) )
    var s = 0
    for k in (0..6).step(2) do ( if k <= 4 then ( s += k ) )
    xs.size() + s
)
def a = list of int ()
a.add(1)
a.add(2)
assert(listAliasBail(a) == 10)
```

```hir
;; hir -O0 fn=listAliasBail
fn listAliasBail (xs:obj) -> int {unique}
  (def tmp (core-new list))
  (for x in var(xs)
    (block
      (jcall List.add var(tmp) var(x))))
  (for y in var(tmp)
    (block
      (jcall List.add var(xs) var(y))))
  (def s 0:int)
  (for-range k .. 0:int 6:int step 2:int
    (block
      (if (<=:bool var(k) 4:int) (box (block (set s += var(k)))))))
  (+:int (jcall List.size var(xs)) var(s))
```

```hir
;; hir -O1 fn=listAliasBail
fn listAliasBail (xs:obj) -> int {unique}
  (def tmp (core-new list))
  (for x in var(xs)
    (block
      (jcall List.add var(tmp) var(x))))
  (for y in var(tmp)
    (block
      (jcall List.add var(xs) var(y))))
  (def s 0:int)
  (for-range k .. 0:int 6:int step 2:int
    (block
      (if (<=:bool var(k) 4:int) (box (set s += var(k))))))
  (+:int (jcall List.size var(xs)) var(s))
```

```hir
;; hir -O2 fn=listAliasBail
fn listAliasBail (xs:obj) -> int {unique}
  (def tmp (core-new list))
  (for x in var(xs)
    (block
      (jcall List.add var(tmp) var(x))))
  (for y in var(tmp)
    (block
      (jcall List.add var(xs) var(y))))
  (def s 0:int)
  (for-range k .. 0:int 6:int step 2:int
    (block
      (if (<=:bool var(k) 4:int) (box (set s += var(k))))))
  (+:int (jcall List.size var(xs)) var(s))
```

## String pipeline with instance Java idempotent call and equality (R1)

```babble
def strPipe = fn (a: string, b: string): int -> (
    def tmp = list of string ()
    for i in 0..1 do ( tmp.add(if i == 0 then ( a ) else ( b )) )
    var n = 0
    for t in tmp do ( if t.trim() == "ok" then ( n += 1 ) )
    n
)
assert(strPipe(" ok ", "no") == 1 and strPipe("ok", " ok ") == 2)
```

```hir
;; hir -O0 fn=strPipe
fn strPipe (a:obj, b:obj) -> int {nothrow unique}
  (def tmp (core-new list))
  (for-range i .. 0:int 1:int
    (block
      (jcall List.add var(tmp) (if (==:bool var(i) 0:int) (block var(a)) (block var(b))))))
  (def n 0:int)
  (for t in var(tmp)
    (block
      (if (==:bool (jcall String.trim var(t)) "ok") (box (block (set n += 1:int))))))
  var(n)
```

```hir
;; hir -O1 fn=strPipe
fn strPipe (a:obj, b:obj) -> int {nothrow unique}
  (def tmp (core-new list))
  (for-range i .. 0:int 1:int
    (block
      (jcall List.add var(tmp) (if (==:bool var(i) 0:int) var(a) var(b)))))
  (def n 0:int)
  (for t in var(tmp)
    (block
      (if (==:bool (jcall String.trim var(t)) "ok") (box (set n += 1:int)))))
  var(n)
```

```hir
;; hir -O2 fn=strPipe
fn strPipe (a:obj, b:obj) -> int {nothrow unique}
  (def n 0:int)
  (for-range i .. 0:int 1:int
    (block
      (def t#0 (if (==:bool var(i) 0:int) var(a) var(b)))
      (if (==:bool (jcall String.trim var(t#0)) "ok") (box (set n += 1:int)))))
  var(n)
```

## Fused unary neg, floor-div and boolean not filter (R1)

```babble
def negNotPipe = fn (n: int): int -> (
    def negs = list of int ()
    for x in 0..n do ( negs.add((-x) // 2) )
    var s = 0
    for y in negs do ( if not slowCheck(y) and y >= -3 then ( s += y ) )
    s
)
assert(negNotPipe(10) == -12)
```

```hir
;; hir -O0 fn=negNotPipe
fn negNotPipe (n:int) -> int {nothrow unique}
  (def negs (core-new list))
  (for-range x .. 0:int var(n)
    (block
      (jcall List.add var(negs) (//:int (neg var(x)) 2:int))))
  (def s 0:int)
  (for y in var(negs)
    (block
      (if (and (not (call-fn slowCheck var(y))) (>=:bool var(y) -3:int)) (box (block (set s += var(y)))))))
  var(s)
```

```hir
;; hir -O1 fn=negNotPipe
fn negNotPipe (n:int) -> int {nothrow unique}
  (def negs (core-new list))
  (for-range x .. 0:int var(n)
    (block
      (jcall List.add var(negs) (//:int (neg var(x)) 2:int))))
  (def s 0:int)
  (for y in var(negs)
    (block
      (if (and (>=:bool var(y) -3:int) (not (block
              (def r (==:bool (%:int (+:int (*:int var(y) 7:int) 3:int) 5:int) 0:int))
              var(r)))) (box (set s += var(y))))))
  var(s)
```

```hir
;; hir -O2 fn=negNotPipe
fn negNotPipe (n:int) -> int {nothrow unique}
  (def s 0:int)
  (for-range x .. 0:int var(n)
    (block
      (def y#0 (//:int (neg var(x)) 2:int))
      (if (and (>=:bool var(y#0) -3:int) (not (block
              (def r (==:bool (%:int (+:int (*:int var(y#0) 7:int) 3:int) 5:int) 0:int))
              var(r)))) (box (set s += var(y#0))))))
  var(s)
```

## Distinct push-down over filtered range with nested consumer loop (R1 + R5 + R6)

```babble
def distNest = fn (n: int): double -> (
    def vs = list of double ()
    for x in 0..n do ( if x < 5 then ( vs.add(encode(x)) ) )
    def seen = set of double ()
    var tot = 0.0
    for y in vs do (
        if seen.add(y) then (
            for j in 0..1 do ( def t = y + j; tot += t )
        )
    )
    tot
)
assert(distNest(10) == 255.0 and distNest(2) == 93.0)
```

```hir
;; hir -O0 fn=distNest
fn distNest (n:int) -> double {nothrow unique}
  (def vs (core-new list))
  (for-range x .. 0:int var(n)
    (block
      (if (<:bool var(x) 5:int) (box (block (jcall List.add var(vs) (call-fn encode var(x))))))))
  (def seen (core-new set))
  (def tot 0.0:double)
  (for y in var(vs)
    (block
      (if (jcall Set.add var(seen) var(y))
        (block
          (for-range j .. 0:int 1:int
            (block
              (def t (+:double var(y) (convert[double] var(j))))
              (set tot += var(t))))))))
  var(tot)
```

```hir
;; hir -O1 fn=distNest
fn distNest (n:int) -> double {nothrow unique}
  (def vs (core-new list))
  (for-range x .. 0:int var(n)
    (block
      (if (<:bool var(x) 5:int) (box (jcall List.add var(vs) (block
              (def r (+:double (*:double (convert[double] var(x)) 10.0:double) 5.0:double))
              var(r)))))))
  (def seen (core-new set))
  (def tot 0.0:double)
  (for y in var(vs)
    (block
      (if (jcall Set.add var(seen) var(y))
        (for-range j .. 0:int 1:int
          (block
            (def t (+:double var(y) (convert[double] var(j))))
            (set tot += var(t)))))))
  var(tot)
```

```hir
;; hir -O2 fn=distNest
fn distNest (n:int) -> double {nothrow unique}
  (def seen (core-new set))
  (def tot 0.0:double)
  (block
    (def $min#1 (if (<:bool var(n) 4:int) var(n) 4:int))
    (for-range x .. 0:int var($min#1)
      (block
        (if (jcall Set.add var(seen) (box var(x)))
          (block
            (def y#0
              (block
                (def r (+:double (*:double (convert[double] var(x)) 10.0:double) 5.0:double))
                var(r)))
            (for-range j .. 0:int 1:int
              (block
                (def t (+:double var(y#0) (convert[double] var(j))))
                (set tot += var(t)))))))))
  var(tot)
```
