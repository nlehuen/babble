# C2 Inline Cliff, Single-Use Pure Args, NonNull, and Frame Trimming

References: `BIP061-I2`, `InlineSubstHelper`, `JavaCallEmitter`, `AssignAndMemberEmitter`, `ClassGen`, `HirEmitter`, `MethodEntryEmitter`.

```babble
# babble preamble
def math = import("std/math")
def Demo = import("org.babblelang.tests").JavaClassDemo
def dyn = fn (v: any?): any? -> ( v )
```

```skip
babblebabble: uses Babble's own Java classes
interpreter-lean: stuck: No such name: import; expects a front-end error; unsupported: non-null assertion '!'
```

## Nested std/math calls inline pure JavaMethodCall args without closure frame

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def pick = fn (a: double, b: double, c: double): double -> (
    math.max(a, math.min(b, c))
)
def run = fn (x: double, y: double, z: double): double -> (
    pick(math.abs(x), math.min(y, z), math.max(x, y))
)
assert(run(-2.0, 5.0, 3.0) == 3.0)
```

```hir
;; hir -O0 fn=run
fn run (x:double, y:double, z:double) -> double {nothrow unique}
  (call-fn pick (call-fn std/math#abs$3 var(x)) (call-fn std/math#min$3 var(y) var(z)) (call-fn std/math#max$3 var(x) var(y)))
```

```hir
;; hir -O1,-O2 fn=run
fn run (x:double, y:double, z:double) -> double {nothrow unique}
  (block
    name(pick)
    (jcall Math.max (jcall Math.abs var(x)) (jcall Math.min (jcall Math.min var(y) var(z)) (jcall Math.max var(x) var(y)))))
```

## Mutable argument evaluation order is preserved around inlined pure math calls

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def combine = fn (a: double, b: double): double -> ( b - a )
def orderTest = fn (): double -> (
    var n = 1.0
    def bump = fn (): double -> ( n = n + 10.0; n )
    combine(bump(), math.min(n, 5.0))
)
assert(orderTest() == -6.0)
```

```hir
;; hir -O0 fn=orderTest
fn orderTest () -> double {nothrow unique}
  (def n 1.0:double)
  (def bump (fn-ref bump))
  (call-fn combine (call-fn bump) (call-fn std/math#min$3 var(n) 5.0:double))
```

```hir
;; hir -O1 fn=orderTest
fn orderTest () -> double {nothrow unique}
  (def n 1.0:double)
  (def bump (fn-ref bump))
  (block
    name(combine)
    (def a#1 (call-fn bump))
    (def b
      (block
        (def a#2 var(n))
        (jcall Math.min var(a#2) 5.0:double)))
    (-:double var(b) var(a#1)))
```

```hir
;; hir -O2 fn=orderTest
fn orderTest () -> double {nothrow unique}
  (def n 1.0:double)
  (def bump (fn-ref bump))
  (block
    name(combine)
    (def a#1 (call-fn bump))
    (def b
      (block
        (def a#2 var(n))
        (jcall Math.min var(a#2) 5.0:double)))
    (-:double var(b) var(a#1)))
```

## Immutable class static final methods, mutable class methods, and captured class methods

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def ImmutablePair = class (def x: double, def y: double) (
    def sum = fn (): double -> ( this.x + this.y )
    def scaled = fn (k: double): double -> ( this.sum() * k )
)
def Counter = class (var n: int) (
    def add = fn mut (d: int): int -> ( this.n += d; this.n )
)
def c = Counter(2)
assert(ImmutablePair(1.5, 2.5).scaled(3.0) == 12.0 and c.add(5) == 7)
```

```hir
;; hir -O0 class=ImmutablePair
class ImmutablePair (x:double, y:double)
  (def sum (fn-ref ImmutablePair.sum))
  (def scaled (fn-ref ImmutablePair.scaled))
  fn ImmutablePair.sum () -> double {nothrow unique}
    (+:double (get-this-field x) (get-this-field y))
  fn ImmutablePair.scaled (k:double) -> double {nothrow unique}
    (*:double (call-method this.sum) var(k))
```

```hir
;; hir -O1 class=ImmutablePair
class ImmutablePair (x:double, y:double)
  (def sum (fn-ref ImmutablePair.sum))
  (def scaled (fn-ref ImmutablePair.scaled))
  fn ImmutablePair.sum () -> double {nothrow unique}
    (+:double (get-this-field x) (get-this-field y))
  fn ImmutablePair.scaled (k:double) -> double {nothrow unique}
    (*:double (+:double (get-this-field x) (get-this-field y)) var(k))
```

```hir
;; hir -O2 class=ImmutablePair
class ImmutablePair (x:double, y:double)
  (def sum (fn-ref ImmutablePair.sum))
  (def scaled (fn-ref ImmutablePair.scaled))
  fn ImmutablePair.sum () -> double {nothrow unique}
    (+:double (get-this-field x) (get-this-field y))
  fn ImmutablePair.scaled (k:double) -> double {nothrow unique}
    (*:double (+:double (get-this-field x) (get-this-field y)) var(k))
```

## Local class capturing outer variable skips static final method hoisting

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def makeCaptured = fn (k: int): int -> (
    def Local = class (def a: int) (
        def get = fn (): int -> ( this.a + k )
    )
    Local(4).get()
)
assert(makeCaptured(6) == 10)
```

```hir
;; hir -O0 fn=makeCaptured
fn makeCaptured (k:int) -> int {nothrow unique}
  (def Local (class-ref Local))
  (call-method (call var(Local) 4:int).get)
```

```hir
;; hir -O1 fn=makeCaptured
fn makeCaptured (k:int) -> int {nothrow unique}
  (def Local (class-ref Local))
  (call-method (call var(Local) 4:int).get)
```

```hir
;; hir -O2 fn=makeCaptured
fn makeCaptured (k:int) -> int {nothrow unique}
  (def Local (class-ref Local))
  (call-method (call var(Local) 4:int).get)
```

## Constructor TDZ read through helper method throws Member used before definition

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def EarlyRead = class () (
    def readOwn = fn (): int -> ( this.x )
    def a = this.readOwn()
    def x: int = 1
)
EarlyRead()
```

```error
Member used before definition: x
```

## Static nonNull elides scope check on guaranteed non-null receiver

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def Tag = class (def name: string) (
    def label = fn (): string -> ( this.name.trim() )
)
def runNonNull = fn (arr: array of string): string -> (
    def first: string? = arr.get(0)
    def checked = first!
    Tag(checked).label()
)
assert(runNonNull(array.of(" hi ")) == "hi")
```

```hir
;; hir -O0 fn=runNonNull
fn runNonNull (arr:obj) -> obj {pure unique}
  (def first (array-op GET var(arr) 0:int))
  (def checked (nonnull var(first)))
  (call-method (direct-new Tag var(checked)).label)
```

```hir
;; hir -O1 fn=runNonNull
fn runNonNull (arr:obj) -> obj {pure unique}
  (def first (array-op GET var(arr) 0:int))
  (def checked (nonnull var(first)))
  (block
    (block
      name(Tag)
      (def $ca0 var(checked))
      (set $cs_$this_name var($ca0))
      null)
    (jcall String.trim var($cs_$this_name)))
```

```hir
;; hir -O2 fn=runNonNull
fn runNonNull (arr:obj) -> obj {pure unique}
  (def first (array-op GET var(arr) 0:int))
  (def checked (nonnull var(first)))
  (block
    (block
      name(Tag)
      (set $cs_$this_name var(checked))
      null)
    (jcall String.trim var($cs_$this_name)))
```

## Unannotated Java return Demo.first(list(null)) still fails null check at runtime

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
Demo.first(list(null))!
```

```error
Type error: expected any, got null
```

## Unannotated dynamic scalar fails with Not a scope

```babble
def v = (dyn(Demo.first(list(1))) as any)
v.label
```

```diagnostic
error[E0212]: Not a scope: v
  --> <input>:5:1
   |
 5 | v.label
   | ^^^^^^^
```

## SelfRecurseCall omits recurseTarget while value-read recurse preserves it

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def fact = fn (n: int): int -> ( if n <= 1 then ( 1 ) else ( n * recurse(n - 1) ) )
def callFn = fn (f: fn (int): int, x: int): int -> ( f(x) )
def recVal = fn (n: int): int -> (
    if n <= 0 then ( 1 ) else ( def f: fn (int): int = recurse; n * callFn(f, n - 1) )
)
assert(fact(5) == 120 and recVal(4) == 24)
```

```hir
;; hir -O0 fn=fact
fn fact (n:int) -> int {nothrow unique}
  (if (<=:bool var(n) 1:int) (block 1:int) (block (*:int var(n) (self-recurse fact (-:int var(n) 1:int)))))
```

```hir
;; hir -O1 fn=fact
fn fact (n:int) -> int {nothrow unique}
  (if (<=:bool var(n) 1:int) 1:int (*:int var(n) (self-recurse fact (-:int var(n) 1:int))))
```

```hir
;; hir -O2 fn=fact
fn fact (n:int) -> int {nothrow unique}
  (if (<=:bool var(n) 1:int) 1:int (*:int var(n) (self-recurse fact (-:int var(n) 1:int))))
```
