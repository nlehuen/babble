# Static method and exported overload soundness

References: BIP014, BIP021, BIP032; targets `DispatchTargetDeriver`, `HirCallLowerer`,
`InlinePass`, `CallEmitter`, `WasmCallEmitter`, `BabbleType`

Adversarial soundness cases for direct static method and exported overload lowering: TDZ
enforcement inside class and interface `static` blocks, cyclic module static calls, local
per-evaluation closures, mutable static function fields, optional/named/rest argument binding,
throwing static methods under GVN/LICM, and `same()` parity on static factories.

```babble
;; babble module=ssbox.ba
def m = import("std/math")
export def Box = record (minX: double, maxX: double) () static (
    def enclose = fn (a: Box, b: Box): Box -> (
        this(m.min(a.minX, b.minX), m.max(a.maxX, b.maxX))
    )
    def opt = fn (a: int, b: int = 10): int -> ( a + b )
    def restSum = fn (xs: int...): int -> ( var s = 0; for x in xs then ( s += x ); s )
    def many = fn (a: int, b: int, c: int, d: int, e: int, f: int, g: int, h: int, i: int): int -> (
        a + b + c + d + e + f + g + h + i
    )
    def spin = fn (n: int): int -> ( var i = 0; while i < n then ( i += 1 ); i )
)
```

```babble
;; babble module=sstag.ba
export def Tagged = class (_: int) () static (
    def make = fn (x: int): Tagged -> ( this(x) )
    def sub = fn (a: int, b: int): int -> ( a - b )
    def pair = fn (a: string, b: string): string -> ( a + ":" + b )
    def bigPair = fn (a: string, b: string): string -> ( if a == "" then ( return b ); a + ":" + b )
    def id = fn of T (x: T): T -> ( x )
)
export def MutCell = class (var x: int) () static (
    def bump = fn (b: mut MutCell): int -> ( b.x += 1; b.x )
)
export def ovIo = overload (
    fn (x: int): int -> ( x + 1 ),
    fn io (s: string): any? -> ( println("IO:" + s) )
)
```

```babble
;; babble module=sscyc_b.ba
def _a = import("sscyc_a.ba")
export def B = class () () static (
    def val = fn (): int -> ( 11 )
)
```

```babble
;; babble module=sscyc_a.ba
def b = import("sscyc_b.ba")
export def A = class () () static (
    def fromB = fn (): int -> ( b.B.val() )
)
```

```babble
;; babble module=smix.ba
export def Measurable = interface ( def m: fn (): double )
export def Scale = enum of int ( def TWO = 2 )
export def log = list of string ()
```

## Cross-module static method with optional, named, rest, and >8 arguments

```babble
;; skip interpreter-lean: virtual modules
def sb = import("ssbox.ba")
def r1 = sb.Box.opt(5)
def r2 = sb.Box.opt(b: 3, a: 4)
def r3 = sb.Box.restSum(1, 2, 3, 4)
def r4 = sb.Box.many(1, 2, 3, 4, 5, 6, 7, 8, 9)
println(string(r1) + "," + string(r2) + "," + string(r3) + "," + string(r4))
```

```stdout
15,7,10,45
```

## Forward-reference TDZ inside class static block

```babble
def A = class () () static (
    def x = this.mk()
    def mk = fn (): int -> ( 42 )
)
println(A.x)
```

```error
Member used before definition: mk
```

## Forward-reference TDZ inside interface static block

```babble
def I = interface () static (
    def x = this.mk()
    def mk = fn (): int -> ( 42 )
)
println(I.x)
```

```error
Member used before definition: mk
```

## Indirect TDZ via helper called from static block

```babble
def A = class () () static (
    def callMk = fn (): int -> ( this.mk() )
    def x = this.callMk()
    def mk = fn (): int -> ( 42 )
)
println(A.x)
```

```error
Member used before definition: mk
```

## Cyclic module static methods stay sound

```babble
;; skip interpreter-lean: virtual modules
def a = import("sscyc_a.ba")
def b = import("sscyc_b.ba")
println(string(a.A.fromB()) + "," + string(b.B.val()))
```

```stdout
11,11
```

## Local per-evaluation class static methods keep separate captures

```babble
;; skip interpreter-lean: unsupported: 'string'
def makeAdder = fn (k: int) -> (
    def Local = class () () static (
        def add = fn (x: int): int -> ( x + k )
    )
    Local.add(10)
)
println(string(makeAdder(1)) + "," + string(makeAdder(20)))
```

```stdout
11,30
```

## Mutable private static var function is never devirtualized

```babble
;; skip interpreter-lean: unsupported: 'string'
def M = class () () static (
    private var f: fn (int): int = fn (x: int): int -> ( x + 1 )
    def run = fn io (x: int): int -> ( this.f(x) )
    def swap = fn io () -> ( this.f = fn (x: int): int -> ( x * 10 ) )
)
def r1 = M.run(5)
M.swap()
def r2 = M.run(5)
println(string(r1) + "," + string(r2))
```

```stdout
6,50
```

## Throwing static method is not hoisted or duplicated

```babble
;; skip interpreter-lean: unsupported: 'list'
var hits = 0
def Boom = class () () static (
    def check = fn (x: int): int -> ( 10 // x )
)
def ok = try (
    var s = 0
    for i in list(2, 0, 5) then (
        hits += 1
        s += Boom.check(i)
    )
    s
) catch _ then ( -1 )
println(string(ok) + "," + string(hits))
```

```stdout
-1,2
```

## same() parity on static factories returning record vs class

```babble
;; skip interpreter-lean: virtual modules
def sb = import("ssbox.ba")
def st = import("sstag.ba")
def r1 = sb.Box.enclose(sb.Box(0.0, 1.0), sb.Box(1.0, 2.0))
def r2 = sb.Box.enclose(sb.Box(0.0, 1.0), sb.Box(1.0, 2.0))
def c1 = st.Tagged.make(5)
def c2 = st.Tagged.make(5)
println(string(same(r1, r2)) + "," + string(same(c1, c2)) + "," + string(same(c1, c1)))
```

```stdout
true,false,true
```

## Side-effecting receiver runs once before args even when inlined

```babble
;; skip interpreter-lean: virtual modules
def st = import("sstag.ba")
var log = ""
def getT = fn io () -> ( log += "R"; st.Tagged )
def getA = fn io (): int -> ( log += "A"; 10 )
def getB = fn io (): int -> ( log += "B"; 3 )
def r = getT().sub(getA(), getB())
println(log + ":" + string(r))
```

```stdout
RAB:7
```

## Mutable field and reassigned record var args are not substituted past writes

```babble
;; skip interpreter-lean: virtual modules
def st = import("sstag.ba")
def b = st.MutCell(1)
def mutate = fn io (x: mut st.MutCell): int -> ( x.x = 99; 2 )
def r1 = st.Tagged.sub(b.x, mutate(b))
def P = record (x: int) ()
var p = P(10)
def r2 = st.Tagged.sub(p.x, (p = P(99); 3))
println(string(r1) + "," + string(b.x) + "," + string(r2) + "," + string(p.x))
```

```stdout
-1,99,7,99
```

## Static method with mut parameter is not CSEd at -O2

```babble
;; skip interpreter-lean: virtual modules
def st = import("sstag.ba")
def b = st.MutCell(0)
def r1 = st.MutCell.bump(b)
def r2 = st.MutCell.bump(b)
println(string(r1) + "," + string(r2) + "," + string(b.x))
```

```stdout
1,2,2
```

## Try expressions inside DirectStaticMethodCall arguments normalize cleanly

```babble
;; skip interpreter-lean: virtual modules
def st = import("sstag.ba")
def f = fn (k: int): int -> (
    st.Tagged.sub(
        try ( 10 // k ) catch _ then ( 100 ),
        try ( 20 // (k - 1) ) catch _ then ( 200 )
    )
)
println(string(f(0)) + "," + string(f(1)) + "," + string(f(2)))
```

```stdout
120,-190,-15
```

## Recursive, generic, all-object non-spec, and io-overload static calls

```babble
;; skip interpreter-lean: virtual modules
def st = import("sstag.ba")
def Rec = class () () static (
    def fact = fn (n: int): int -> ( if n <= 1 then ( 1 ) else ( n * this.fact(n - 1) ) )
)
def n = st.ovIo(5)
st.ovIo("hi")
println(string(Rec.fact(5)) + "," + string(st.Tagged.id(7)) + "," + st.Tagged.pair("a", "b") + "," + st.Tagged.bigPair("c", "d") + "," + string(n))
```

```stdout
IO:hi
120,7,a:b,c:d,6
```

## Top-level forward call to non-inlined capture-free static method enforces TDZ

```babble
;; skip interpreter-lean: expects a front-end error
def early = fn (): int -> ( Late.loop(3) )
def x = early()
def Late = class () () static (
    def loop = fn (n: int): int -> ( var i = 0; while i < n then ( i += 1 ); i )
)
println(x)
```

```error
Name used before definition: Late
```

## Intra-static-block forward call to non-inlined capture-free static method enforces TDZ

```babble
def C = class () () static (
    def x = this.loop(3)
    def loop = fn (n: int): int -> ( var i = 0; while i < n then ( i += 1 ); i )
)
println(C.x)
```

```error
Member used before definition: loop
```

## Non-inlined capture-free static call evaluates side-effecting receiver once

```babble
;; skip interpreter-lean: virtual modules
def sb = import("ssbox.ba")
var ticks = 0
def Loc = record (v: int) () static (
    def spin = fn (n: int): Loc -> (
        var i = 0
        while i < n then ( i += 1 )
        this(i)
    )
)
def getLoc = fn io () -> ( ticks += 1; Loc )
def getBox = fn io () -> ( ticks += 10; sb.Box )
def f = sb.Box.opt
assert(getLoc().spin(4).v == 4 and getBox().spin(3) == 3 and f(5) == 15 and ticks == 11)
```

## Private type referenced only via capture-free static call

```babble
;; babble module=pmod.ba
def Priv = record (x: int) () static (
    def sumTo = fn (n: int): int -> (
        var s = 0; var i = 1
        while i <= n then ( s += i; i += 1 )
        s
    )
    def tag = 5
    def withTag = fn (n: int): int -> ( var i = 0; while i < n then ( i += 1 ); i + this.tag )
)
export def callFree = fn (n: int): int -> ( Priv.sumTo(n) )
export def callCap = fn (n: int): int -> ( Priv.withTag(n) )
export def Caller = class (def k: int) (
    def calc = fn (): int -> ( this.k + Priv.sumTo(4) )
)
```

```babble
;; skip interpreter-lean: virtual modules
def pm = import("pmod.ba")
assert(pm.Caller(2).calc() == 12 and pm.callFree(3) == 6 and pm.callCap(3) == 8)
```

## Local class static factory keeps separate outer captures

```babble
def mkFactory = fn (bias: int) -> (
    def Local = class (def x: int) (
        def get = fn (): int -> ( this.x + bias )
    ) static (
        def make = fn (x: int): Local -> ( this(x) )
    )
    Local
)
def F1 = mkFactory(10)
def F2 = mkFactory(50)
assert(F1.make(3).get() == 13 and F2.make(3).get() == 53)
```

## Mixed-module invariant exports hoist while parenthesized imports resolve

```babble
;; skip interpreter-lean: virtual modules
def math = (import("std/math"))
def Rng = (import("std/sys")).Lcg32
def mix = import("smix.ba")
def Vec = record (x: double, y: double = 0.0) implements mix.Measurable (
    def tag: int = mix.Scale.TWO.value
    def m = fn (): double -> ( math.hypot(this.x, this.y) + double(this.tag) )
)
assert(Vec(3.0, 4.0).m() == 7.0 and Rng(7).nextInt() != 0)
```

## Static self-constructor and static factory calls initialize in order

```babble
;; skip interpreter-lean: virtual modules
def math = import("std/math")
def sb = import("ssbox.ba")
def Pair = record (x: double, y: double) () static (
    def mk = fn (v: double): Pair -> ( this(double(sb.Box.opt(int(v))), 0.0) )
    def z: Pair = this(0.0, math.sin(0.0))
    def u: Pair = (fn (): Pair -> ( this.mk(1.0) ))()
)
assert(Pair.z.x == 0.0 and Pair.u.x == 11.0)
```

## Bare module identity stays per-evaluation

```babble
;; skip interpreter-lean: virtual modules
def mix = import("smix.ba")
def ModBox = record () (
    def getMod = fn () -> ( mix )
)
assert(same(ModBox().getMod(), import("smix.ba")))
```

## Forward top-level TDZ stays per-evaluation

```babble
;; skip interpreter-lean: stuck: lateVal is used before it is initialized
def helper = fn (): int -> ( lateVal )
def Early = record () (
    def d = fn (): int -> ( lateVal )
    def h = fn (): int -> ( helper() )
)
def b1 = try ( Early().d() ) catch _ then ( -1 )
def b2 = try ( Early().h() ) catch _ then ( -2 )
def lateVal: int = 9
assert(b1 == -1 and b2 == -2 and Early().d() == 9)
```

## TDZ forward calls to capture-free static methods on class, interface, and enum

```babble
;; skip interpreter-lean: stuck: C is used before it is initialized
def go = fn (f: fn (): int): string -> ( try ( f(); "ok" ) catch _ then ( "t" ) )
def s = go(fn () -> ( C.g() )) + go(fn () -> ( I.g() )) + go(fn () -> ( E.g() ))
def C = class () () static ( def g = fn (): int -> ( 1 ) )
def I = interface () static ( def g = fn (): int -> ( 2 ) )
def E = enum ( def A ) static ( def g = fn (): int -> ( 3 ) )
println(s + (C.g() + I.g() + E.g()))
```

```stdout
ttt6
```

## Multi-eval loop class and interface with capturing static blocks

```babble
;; skip interpreter-lean: unsupported: 'list'
def fns: mut list of (fn (): int) = list()
for i in 1..3 then (
    def C = class () () static ( def g = fn (): int -> ( i * 10 ) )
    def I = interface () static ( def g = fn (): int -> ( i * 100 ) )
    fns.add(C.g)
    fns.add(I.g)
)
var s = 0
for f in fns then ( s = s + f() )
println(s)
```

```stdout
660
```

## Static vs optional-param bridge and inherited interface default collisions

```babble
;; skip verifier-lean: outside the fragment: default arguments
def B = interface ( def r = fn (x: int, y: int = 10): int -> ( x + y ) )
def D = class () implements B (
    def r = fn (x: int, y: int = 20): int -> ( x * y )
) static (
    def r = fn (x: int, y: int = 30): int -> ( x - y )
)
def b: B = D()
def d = D()
println("" + b.r(5) + "," + b.r(5, 2) + "," + d.r(5) + "," + D.r(5) + "," + D.r(5, 2))
```

```stdout
100,10,100,-25,3
```

## Cross-module erased list overloads and narrowed overload annotations

```babble
;; babble module=ov_parity.ba
export def Box = class () (
    def m = overload (fn (x: list of int): int -> (x.size()), fn (y: list of string): int -> (y.size() + 1))
    def nm: overload (fn (int): int, fn (string): int) = overload (
        fn (d: double): int -> (1), fn (a: int): int -> (a + 10), fn (s: string): int -> (s.length())
    )
) static (
    def sm = overload (fn (x: list of int): int -> (x.size()), fn (y: list of string): int -> (y.size() + 2))
    def snm: overload (fn (int): int, fn (string): int) = overload (
        fn (d: double): int -> (2), fn (a: int): int -> (a + 20), fn (s: string): int -> (s.length())
    )
)
export def nm: overload (fn (int): int, fn (string): int) = overload (
    fn (d: double): int -> (3), fn (a: int): int -> (a + 30), fn (s: string): int -> (s.length())
)
```

```babble
;; skip interpreter-lean: virtual modules
def m = import("ov_parity.ba")
def b = m.Box()
assert(b.m(list(1, 2)) == 2)
assert(b.m(list("x")) == 2)
assert(m.Box.sm(list(1, 2)) == 2)
assert(m.Box.sm(list("x")) == 3)
assert(b.nm(5) == 15)
assert(b.nm("hi") == 2)
assert(m.Box.snm(5) == 25)
assert(m.Box.snm("hi") == 2)
assert(m.nm(5) == 35)
assert(m.nm("hi") == 2)
println("ok")
```

```stdout
ok
```
