# Fast-record derived body fields and delegating init soundness

References: BIP014, BIP032, BIP040; targets `TypeHierarchyIndex`, `HirEffectAnalysis`, `HirPurity`, `RecordLayout`, `ClassGen`, `MethodEntryEmitter`, `WasmMemberEmitter`

## Fast-record derived body def projection must not be bypassed by SROA

```babble
def Inv = record (x: int) (
    def q: int = 100 // this.x
)
def f = fn (n: int): int -> ( Inv(n).x )
println(f(0))
```

```error
java.lang.ArithmeticException: / by zero
```

## Fast-record primary init assertion must not be eliminated or bypassed

```babble
def Pos = record (x: int) (
    init ( assert(this.x > 0) )
)
def f = fn (n: int): int -> (
    def p = Pos(n)
    p.x
)
println(f(-1))
```

```error
Assertion failed: this.x>0
```

## Fast-record delegating init evaluation order: delegating default before pre-delegate body

```babble
;; skip interpreter-lean: unsupported: explicit init constructors
def ck = fn (tag: string, v: int): int -> ( assert(v > 0, tag); v )
def R = record (a: int, b: int, c: int = ck("tdef", 0)) (
    def d: int = ck("body", this.a)
    init ( ck("pinit", this.a - 1) )
    init (_: string, y: int = ck("ddef", 0)) -> (
        def pre = ck("pre", y)
        this(ck("darg", pre), pre)
    )
)
def r1 = R(3, 4, 5)
assert(r1.d == 3)
def r2 = R("go")
```

```error
ddef
```

## Fast-record delegating init evaluation order: pre-delegate body before delegate args

```babble
;; skip interpreter-lean: unsupported: explicit init constructors
def failAt = fn (tag: string, v: int): int -> ( assert(v > 0, tag); v )
def R = record (a: int, b: int) (
    init (x: int) -> (
        def pre = failAt("pre", x)
        this(failAt("darg", -1), pre)
    )
)
def r = R(0)
```

```error
pre
```

## Fast-record delegating init evaluation order: target default before body and primary init

```babble
;; skip interpreter-lean: unsupported: explicit init constructors
def failAt = fn (tag: string, v: int): int -> ( assert(v > 0, tag); v )
def R = record (a: int, b: int, c: int = failAt("tdef", 0)) (
    def d: int = failAt("body", this.a)
    init ( failAt("pinit", this.a) )
    init (x: int) -> ( this(x, x) )
)
def r = R(0)
```

```error
tdef
```

## Fast-record delegating init evaluation order: derived body before primary init

```babble
;; skip interpreter-lean: unsupported: explicit init constructors
def failAt = fn (tag: string, v: int): int -> ( assert(v > 0, tag); v )
def R = record (a: int, b: int) (
    def c: int = failAt("body", this.a)
    init ( failAt("pinit", this.b) )
    init (x: int) -> ( this(x, 0) )
)
def r = R(0)
```

```error
body
```

## Fast-record delegating init with captured param, defaults, and widening

```babble
;; skip interpreter-lean: unsupported: keyword-only parameters
def R = record (a: double, b: int = (def t = 4; t + 1), ..., kw: double? = 2) (
    def s: double = ( def k = this.kw; this.a + this.b + (if k != null then ( k ) else ( 0.0 )) )
    init (_: string, x: int, y: double? = 3) -> ( def f = fn () -> ( x + 10 ); this(kw: y, a: f()) )
)
def c = R
println("" + c("a", 2).s + "|" + c("a", 2, 4).s + "|" + c(1.5, kw: 5).s + "|" + R(3.0, 6).s)
```

```stdout
20.0|21.0|11.5|11.0
```

## Fast-record primary ctor mixed with non-fast rest-param delegating init fallbacks

```babble
;; skip interpreter-lean: unsupported: explicit init constructors
def R = record (a: int, b: int) (
    def s: int = this.a + this.b
    init (_: string, xs: int...) -> ( var acc = 0; for v in xs then ( acc += v ); this(acc, 1) )
    init (xs: list of int) -> ( this("s", xs.get(0), xs.get(1)) )
)
println("" + R(2, 3).s + "|" + R("k", 4, 5).s + "|" + R(list(6, 7)).s)
```

```stdout
5|10|14
```
