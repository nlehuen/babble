# Constructor (`init`) lowering: HIR `HirConstructor`, `ThisFieldInit`, body `def` immutability, and Wasm local-staged `struct.new`

References: `BIP040-D10` (unified HIR, direct JVM `<init>` with `ACC_FINAL` body `def` fields, and Wasm 3.0 local-staged immutable `struct.new`).

## Parameterless init initializes final body def field and enables dead read elimination

```babble
# skip babblebabble: reports a different diagnostic
def Sphere = class (def r: double) (
    def rSq: double
    init (
        def tmp = this.r * this.r
        this.rSq = tmp
    )
    def getR = fn (): double -> (def dead = this.rSq; this.r)
)
def run = fn (): double -> (
    def s = Sphere(3.0)
    def unused = s.rSq
    s.getR()
)
assert(run() == 3.0)
```

```diagnostic
warning[W0016]: Unused local variable 'dead'
  --> <input>:7:34
   |
 7 |     def getR = fn (): double -> (def dead = this.rSq; this.r)
   |                                  ^^^^^^^^^^^^^^^^^^^ local variable is never read
   |
   = help: remove the unused declaration or bind to '_' / '_dead'

warning[W0016]: Unused local variable 'unused'
  --> <input>:11:5
   |
11 |     def unused = s.rSq
   |     ^^^^^^^^^^^^^^^^^^ local variable is never read
   |
   = help: remove the unused declaration or bind to '_' / '_unused'
```

```hir
;; hir -O0 fn=run
fn run () -> double {nothrow unique}
  (def s (direct-new Sphere 3.0:double))
  (def unused (get-field var(s).rSq))
  (call-method var(s).getR)
```

```hir
;; hir -O1 fn=run
fn run () -> double {nothrow unique}
  (block
    (set $cs_s_r 3.0:double)
    null)
  var($cs_s_r)
```

```hir
;; hir -O2 fn=run
fn run () -> double {nothrow unique}
  3.0:double
```

## Overloaded and delegating init constructors lower to distinct typed constructor slots

```babble
# skip interpreter-lean: unsupported: explicit init constructors
def Point = class () (
    def x: int
    def y: int

    init (x: int, y: int) -> (
        this.x = x
        this.y = y
    )

    init (v: int) -> (
        def doubled = v * 2
        this(doubled, v)
    )
)
def run = fn (a: int): int -> (
    def p1 = Point(a, a + 1)
    def p2 = Point(a)
    p1.x + p1.y + p2.x + p2.y
)
assert(run(3) == 16)
```

```hir
;; hir -O0 fn=run
fn run (a:int) -> int {nothrow unique}
  (def p1 (direct-new Point var(a) (+:int var(a) 1:int)))
  (def p2 (direct-new Point#1 var(a)))
  (+:int (+:int (+:int (get-field var(p1).x) (get-field var(p1).y)) (get-field var(p2).x)) (get-field var(p2).y))
```

```hir
;; hir -O1 fn=run
fn run (a:int) -> int {nothrow unique}
  (block
    (def $ca0 var(a))
    (def $ca1 (+:int var(a) 1:int))
    (def x var($ca0))
    (def y var($ca1))
    (set $cs_p1_x var(x))
    (set $cs_p1_y var(y))
    null)
  (def p2 (direct-new Point#1 var(a)))
  (+:int (+:int (+:int var($cs_p1_x) var($cs_p1_y)) (get-field var(p2).x)) (get-field var(p2).y))
```

```hir
;; hir -O2 fn=run
fn run (a:int) -> int {nothrow unique}
  (block
    (def $ca0 (+:int var(a) 1:int))
    (set $cs_p1_x var(a))
    (set $cs_p1_y var($ca0))
    null)
  (def p2 (direct-new Point#1 var(a)))
  (+:int (+:int (+:int var($cs_p1_x) var($cs_p1_y)) (get-field var(p2).x)) (get-field var(p2).y))
```

## DirectNew plain class with defaults, post-delegation body, and identity preservation

```babble
# skip interpreter-lean: unsupported: explicit init constructors
def Counter = class () (
    var v: int
    init (start: int = 10, step: int = 1) -> (this.v = start + step)
    init (tag: string) -> (this(tag.length()); this.v += 100)
)
def run = fn (): bool -> (
    def a = Counter()
    def b = Counter(5)
    def c = Counter("abcd")
    a.v == 11 and b.v == 6 and c.v == 105 and Counter(1, 2) != Counter(1, 2)
)
assert(run())
```

```hir
;; hir -O0,-O1,-O2 fn=run
fn run () -> bool {nothrow unique}
  (def a (direct-new Counter))
  (def b (direct-new Counter 5:int))
  (def c (direct-new Counter#1 "abcd"))
  (and (and (and (==:bool (get-field var(a).v) 11:int) (==:bool (get-field var(b).v) 6:int)) (==:bool (get-field var(c).v) 105:int)) (!=:bool (direct-new Counter 1:int 2:int) (direct-new Counter 1:int 2:int)))
```
