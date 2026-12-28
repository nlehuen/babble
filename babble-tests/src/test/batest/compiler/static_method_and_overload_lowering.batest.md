# Direct static method and exported overload lowering & inlining

References: BIP005, BIP006, BIP014, BIP021; targets `DispatchTargetDeriver`, `HirDeclLowerer`,
`HirCallLowerer`, `InlinePass`, `CrossModuleInlineExporter`, `CallEmitter`, `WasmCallEmitter`

Verifies direct lowering (`DirectStaticMethodCall`, `DirectBabbleCall`), cross-module inlining,
SROA, GVN/CSE, and SCCP bounds propagation across `-O0`, `-O1`, and `-O2`.

```babble
# babble module=smath.ba
export def pick = overload (
    fn (a: int, b: int): int -> ( if a < b then ( a ) else ( b ) ),
    fn (a: double, b: double): double -> ( if a < b then ( a ) else ( b ) )
)
def privPick = pick
export def pickAlias = privPick
```

```babble
# babble module=sbox.ba
def m = import("std/math")
def sm = import("smath.ba")
export def pick = sm.pick
export def Box = record (minX: double, maxX: double, minY: double, maxY: double) static (
    def enclose = fn (a: Box, b: Box): Box -> (
        this(
            m.min(a.minX, b.minX),
            m.max(a.maxX, b.maxX),
            m.min(a.minY, b.minY),
            m.max(a.maxY, b.maxY)
        )
    )
    def big = fn (a: int): int -> ( if a < 0 then ( return -a ); a + 1 )
    def bounded = fn (x: int): int -> ( if x < 0 then ( return 0 ); if x > 10 then ( return 10 ); x )
    def ov = overload (fn (x: int): int -> ( x + 1 ), fn (x: double): double -> ( x + 2.0 ))
)
```

```babble
# babble module=shelper.ba
export def Helper = interface (def value: fn (): int) static (
    def add = fn (a: int, b: int): int -> ( a + b )
    def ov = overload (fn (x: int): int -> ( x * 2 ), fn (x: double): double -> ( x * 3.0 ))
    def big = fn (x: int): int -> ( if x < 0 then ( return 0 ); x * 4 )
)
```

```babble
# babble module=sfacade.ba
def sb = import("sbox.ba")
def sh = import("shelper.ba")
export def Box = sb.Box
export def Helper = sh.Helper
export def pick = sb.pick
```

```skip
interpreter-lean: virtual modules; unsupported: 'overload'
```

## Cross-module Box.enclose inlines std/math overloads and SROAs

```babble
def sb = import("sbox.ba")
def f = fn (a: sb.Box, b: sb.Box): double -> ( sb.Box.enclose(a, b).minX )
def b1 = sb.Box(1.0, 5.0, 2.0, 6.0)
def b2 = sb.Box(-3.0, 4.0, 0.0, 9.0)
println(f(b1, b2))
```

```stdout
-3.0
```

```hir
;; hir -O0 fn=f
fn f (a:obj, b:obj) -> double {nothrow unique}
  (get-field (call-static (export name(sb).Box).enclose sbox.ba#Box.enclose var(a) var(b)).minX)
```

```hir
;; hir -O1,-O2 fn=f
fn f (a:obj, b:obj) -> double {nothrow unique}
  (jcall Math.min (get-field var(a).minX) (get-field var(b).minX))
```

## Cross-module exported overload and re-exported facade inline cleanly

```babble
def sf = import("sfacade.ba")
def sm = import("smath.ba")
def f = fn (a: int, b: int, x: double, y: double): double -> (
    double(sf.pick(a, b) + sm.pickAlias(a, b)) + sf.pick(x, y)
)
println(f(5, 2, 3.5, 1.5))
```

```stdout
5.5
```

```hir
;; hir -O0 fn=f
fn f (a:int, b:int, x:double, y:double) -> double {nothrow unique}
  (+:double (proven-convert[double] (+:int (call-fn smath.ba#pick$0 var(a) var(b)) (call-fn smath.ba#pickAlias$0 var(a) var(b)))) (call-fn smath.ba#pick$1 var(x) var(y)))
```

```hir
;; hir -O1 fn=f
fn f (a:int, b:int, x:double, y:double) -> double {nothrow unique}
  (+:double (proven-convert[double] (+:int (if (<:bool var(a) var(b)) var(a) var(b)) (if (<:bool var(a) var(b)) var(a) var(b)))) (if (<:bool var(x) var(y)) var(x) var(y)))
```

```hir
;; hir -O2 fn=f
fn f (a:int, b:int, x:double, y:double) -> double {nothrow unique}
  (block
    (def $cse0 (<:bool var(a) var(b)))
    (+:double (proven-convert[double] (+:int (if var($cse0) var(a) var(b)) (if var($cse0) var(a) var(b)))) (if (<:bool var(x) var(y)) var(x) var(y))))
```

## Re-exported facade class and interface static methods (plain and overloaded)

```babble
def sf = import("sfacade.ba")
def run = fn (n: int, d: double): double -> (
    double(sf.Box.ov(n) + sf.Helper.add(n, 3) + sf.Helper.ov(n) + sf.Helper.big(n)) +
        sf.Box.ov(d) + sf.Helper.ov(d)
)
println(run(2, 1.5))
```

```stdout
28.0
```

```hir
;; hir -O0 fn=run
fn run (n:int, d:double) -> double {nothrow unique}
  (+:double (+:double (proven-convert[double] (+:int (+:int (+:int (call-static (export name(sf).Box).ov sbox.ba#Box.ov$0 var(n)) (call-static (export name(sf).Helper).add shelper.ba#Helper.add var(n) 3:int)) (call-static (export name(sf).Helper).ov shelper.ba#Helper.ov$0 var(n))) (call-static (export name(sf).Helper).big shelper.ba#Helper.big var(n)))) (call-static (export name(sf).Box).ov sbox.ba#Box.ov$1 var(d))) (call-static (export name(sf).Helper).ov shelper.ba#Helper.ov$1 var(d)))
```

```hir
;; hir -O1,-O2 fn=run
fn run (n:int, d:double) -> double {nothrow unique}
  (+:double (+:double (proven-convert[double] (+:int (+:int (+:int (+:int var(n) var(n)) 4:int) (*:int var(n) 2:int)) (call-static (export name(sf).Helper).big shelper.ba#Helper.big var(n)))) (+:double var(d) 2.0:double)) (*:double var(d) 3.0:double))
```

## Non-inlined pure cross-module static method participates in GVN and SCCP

```babble
def sb = import("sbox.ba")
def g = fn (x: int): int -> (
    def a = sb.Box.big(x)
    def b = sb.Box.big(x)
    def c = sb.Box.bounded(x)
    if c >= 0 then ( a + b + c ) else ( -999 )
)
println(g(5))
```

```stdout
17
```

```hir
;; hir -O0 fn=g
fn g (x:int) -> int {nothrow unique}
  (def a (call-static (export name(sb).Box).big sbox.ba#Box.big var(x)))
  (def b (call-static (export name(sb).Box).big sbox.ba#Box.big var(x)))
  (def c (call-static (export name(sb).Box).bounded sbox.ba#Box.bounded var(x)))
  (if (>=:bool var(c) 0:int) (block (+:int (+:int var(a) var(b)) var(c))) (block -999:int))
```

```hir
;; hir -O1 fn=g
fn g (x:int) -> int {nothrow unique}
  (def a (call-static (export name(sb).Box).big sbox.ba#Box.big var(x)))
  (def b (call-static (export name(sb).Box).big sbox.ba#Box.big var(x)))
  (def c (call-static (export name(sb).Box).bounded sbox.ba#Box.bounded var(x)))
  (if (>=:bool var(c) 0:int) (+:int (+:int var(a) var(b)) var(c)) -999:int)
```

```hir
;; hir -O2 fn=g
fn g (x:int) -> int {nothrow unique}
  (block
    (def $cse0 (export name(sb).Box))
    (def a (call-static var($cse0).big sbox.ba#Box.big var(x)))
    (def c (call-static var($cse0).bounded sbox.ba#Box.bounded var(x))))
  (+:int (+:int var(a) var(a)) var(c))
```

## Same-module class static methods (plain, overloaded, this-call)

```babble
# skip babblebabble: reports a different diagnostic
def C = class (x: int) static (
    def ov = overload (fn (a: int): int -> ( a + 10 ), fn (a: double): double -> ( a + 0.5 ))
    def pair = fn (a: int): int -> ( this.ov(a) + 1 )
)
def run = fn (n: int, d: double): double -> ( double(C.pair(n)) + C.ov(d) )
println(run(4, 1.5))
```

```diagnostic
warning[W0016]: Unused parameter 'x'
  --> <input>:1:16
   |
 1 | def C = class (x: int) static (
   |                ^^^^^^ parameter is never read
   |
   = help: rename to '_' or '_x' if the parameter slot is required
```

```stdout
17.0
```

```hir
;; hir -O0 fn=run
fn run (n:int, d:double) -> double {nothrow unique}
  (+:double (proven-convert[double] (call-static name(C).pair pair var(n))) (call-static name(C).ov ov var(d)))
```

```hir
;; hir -O1,-O2 fn=run
fn run (n:int, d:double) -> double {nothrow unique}
  (+:double (proven-convert[double] (+:int var(n) 11:int)) (+:double var(d) 0.5:double))
```

## Same-module interface static methods (plain, overloaded, this-call)

```babble
def I = interface () static (
    def ov = overload (fn (a: int): int -> ( a * 3 ), fn (a: double): double -> ( a * 2.0 ))
    def dbl = fn (a: int): int -> ( this.ov(a) )
)
def run = fn (n: int, d: double): double -> ( double(I.dbl(n)) + I.ov(d) )
println(run(4, 1.5))
```

```stdout
15.0
```

```hir
;; hir -O0 fn=run
fn run (n:int, d:double) -> double {nothrow unique}
  (+:double (proven-convert[double] (call-static name(I).dbl dbl var(n))) (call-static name(I).ov ov var(d)))
```

```hir
;; hir -O1,-O2 fn=run
fn run (n:int, d:double) -> double {nothrow unique}
  (+:double (proven-convert[double] (*:int var(n) 3:int)) (*:double var(d) 2.0:double))
```
