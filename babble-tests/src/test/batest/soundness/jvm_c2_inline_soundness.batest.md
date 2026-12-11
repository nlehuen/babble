# `BIP032` Soundness: JVM C2-Aware Partial-Approval Inlining, Side-Effect Order, and Exception Parity (`BIP063`)

References: `BIP063` §3.4D, §5.3, `BIP032`, `BIP062`, `JvmInlinePlanner`, `InlinePass`.

```babble
;; babble preamble
def Pt = record (x: int, y: int) (
    def mix = fn (k: int): int -> (this.x * k + this.y)
)
def hv = fn (x: int): int -> (
    def a = if x > 10 then (x * 7 + 3) else (x * 5 + 9)
    if a > 50 then (a * 3 - 11) else (a * 11 + 19)
)
def inc = fn (x: int): int -> (x + 1)
def bz = fn (x: int, tag: string): int -> (
    if x == 0 then (throw exception("zero:" + tag + ":" + string(x + 99)))
    def a = if x > 4 then (x * 3 + 1) else (x * 7 - 2)
    if a > 20 then (a - 5) else (a + 13)
)
```

```skip
interpreter-lean: unsupported: 'string'
```

## Nested f(g(x), h(x)) with inner trivial g approved and outer f cliff-rejected preserves evaluation order

```babble
var log = ""
def bump = fn io (tag: string, v: int): int -> (
    log = log + tag
    inc(v)
)
def bigCaller = fn io (n: int): int -> (
    def p = hv(n) + hv(n + 1) + hv(n + 2) + hv(n + 3) + hv(n + 4)
    p + hv(inc(bump("A", n)) + bump("B", n * 2))
)
def r = bigCaller(3)
assert(log == "AB" and r == 2215)
```

## Nested outer SROA approved while inner ordinary calls stay out of line past 300 B

```babble
var trace = ""
def rec = fn io (s: string, v: int): int -> (trace = trace + s; v)
def outerSroa = fn io (n: int, trig: int): int -> (
    def p = hv(n) + hv(n + 1) + hv(n + 2) + hv(n + 3) + hv(n + 4)
    def pt = Pt(inc(hv(rec("L", n))), bz(rec("R", trig), "arg"))
    p + pt.mix(2)
)
assert(outerSroa(2, 5) == 2177 and trace == "LR")
```

## Throwing sibling inside SROA record after cliff preserves side effects and exception message

```babble
var tr = ""
def rc = fn io (s: string, v: int): int -> (tr = tr + s; v)
def ot = fn io (n: int): int -> (
    def p = hv(n) + hv(n + 1) + hv(n + 2) + hv(n + 3) + hv(n + 4)
    def pt = Pt(inc(hv(rc("L", n))), bz(rc("R", 0), "arg"))
    p + pt.mix(2)
)
def err = try (string(ot(2))) catch e then (string(e))
assert(tr == "LR" and err.contains("zero:arg:99"))
```

## Class constructor body and cold throw branch partial approval parity

```babble
def Acc = class (def x: int) (
    def a: int = inc(this.x)
    def b: int = hv(this.x)
    init (if this.x < 0 then (throw exception("neg:" + string(hv(-this.x)))))
    def tot = fn (): int -> (
        def u = this.a
        hv(u) + hv(u + 1) + hv(u + 2) + hv(u + 3) + this.b
    )
)
assert(Acc(3).tot() == 1965)
assert(try (string(Acc(-2).tot())) catch e then (string(e)).contains("neg:228"))
```

## Trivial throwing helper inlined above 300 B preserves exception parity across modes

```babble
def divChk = fn (a: int, b: int): int -> (a // b)
def aboveThrow = fn (n: int, d: int): int -> (
    def p = hv(n) + hv(n + 1) + hv(n + 2) + hv(n + 3) + hv(n + 4)
    divChk(p, d) + hv(n + 5)
)
assert(aboveThrow(2, 5) == 841)
def dz = try (string(aboveThrow(2, 0))) catch _ then ("div0")
assert(dz == "div0")
```
