# Unified JVM method names, collision escapes, `long` optional masks, and `> 64`-optional array fallback

References: `BIP065-D1`–`BIP065-D4` (`JvmMethodNames`, `CallableHandles`, `MethodEntryEmitter`, `CallEmitter`, `ClassGen`, `InterfaceGen`).

```babble
# babble module=elide_deleg_mod.ba
def privStep = fn (x: int): int -> (x + 10)
def DelegRec = record (a: int, b: int) (
    init (x: int) -> (
        assert(privStep(0) == 10)
        this(privStep(x), 2)
    )
)
export def evalDeleg = fn (x: int): int -> (def d = DelegRec(x); d.a + d.b)
```

```babble
# babble module=elide_ns_mod.ba
def privStep = fn (x: int): int -> (x + 1)
if true then (
    def LocalC = class () (def g = fn (): int -> (privStep(9)))
    assert(LocalC().g() == 10)
)
var finFlag = 0
def caught = try (
    def TryC = class () (def g = fn (): int -> (privStep(0)))
    assert(TryC().g() < 0)
    0
) catch _ (
    def CatchC = class () (def g = fn (): int -> (privStep(39)))
    CatchC().g()
) finally (
    def FinC = class () (def g = fn (): int -> (2))
    finFlag += FinC().g()
)
export def nsTotal: int = caught + finFlag
```

## Module private helper elision across delegating constructors and top-level namespace blocks

```babble
# skip interpreter-lean: virtual modules
def m1 = import("elide_deleg_mod.ba")
def m2 = import("elide_ns_mod.ba")
assert(m1.evalDeleg(30) == 42 and m2.nsTotal == 42)
```

## Class `toString` with optional parameter emits 0-arg `Object.toString()` bridge

```babble
# skip verifier-lean: outside the fragment: default arguments of an operator method
def Tag = class (def x: int) (
    def toString = fn (prefix: string = "#"): string -> (prefix + this.x)
)
def t = Tag(7)
assert("" + t == "#7" and t.toString() == "#7" and t.toString("v=") == "v=7")
```

## Class `toString` with 33 optional parameters emits `long` all-missing mask bridge

```babble
# babble large="intentional 33-optional-parameter long optMask toString bridge test"
# skip verifier-lean: outside the fragment: named arguments of an unknown function
def LongTs = class () (
    def toString = fn (
        p0: int = 1, p1: int = 1, p2: int = 1, p3: int = 1, p4: int = 1, p5: int = 1, p6: int = 1,
        p7: int = 1, p8: int = 1, p9: int = 1, p10: int = 1, p11: int = 1, p12: int = 1, p13: int = 1,
        p14: int = 1, p15: int = 1, p16: int = 1, p17: int = 1, p18: int = 1, p19: int = 1, p20: int = 1,
        p21: int = 1, p22: int = 1, p23: int = 1, p24: int = 1, p25: int = 1, p26: int = 1, p27: int = 1,
        p28: int = 1, p29: int = 1, p30: int = 1, p31: int = 1, p32: int = 1
    ): string -> ("s=" + (p0 + p32))
)
def v = LongTs()
assert("" + v == "s=2" and v.toString() == "s=2" and v.toString(p0: 10, p32: 20) == "s=30")
```

## Non-string 0-arg `toString` on interface and class, plus overloaded `toString`

```babble
# skip interpreter-lean: unsupported: 'overload'
def NumI = interface (def toString: fn (): int)
def NumC = class () implements NumI (def toString = fn (): int -> (42))
def OvTs = class () (
    def toString = overload (fn (): string -> ("ov0"), fn (n: int): string -> ("ov" + n))
)
assert(NumC().toString() == 42 and "" + OvTs() == "ov0" and OvTs().toString(3) == "ov3")
```

## `io` `toString` on Java-interface-implementing class binds runtime safely

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interfaces
# skip wasm: not portable: java.lang.Runnable
def IoRun = class () implements java.lang.Runnable (
    def run = fn () -> (null)
    def toString = fn io (): string -> ("io-ok")
)
assert("" + IoRun() == "io-ok" and IoRun().toString() == "io-ok")
```

## Reserved `Object` method name collision escapes across interfaces and classes

```babble
def ResI = interface (def wait: fn (ms: int): int; def clone: fn (): string)
def ResC = class () implements ResI (
    def wait = fn (ms: int): int -> (ms + 1)
    def clone = fn (): string -> ("c")
    def notify = fn (n: int): int -> (n * 2)
)
def r: ResI = ResC()
assert(r.wait(4) == 5 and r.clone() == "c" and ResC().notify(5) == 10)
```

## Overloaded interface and class methods with colliding erased JVM parameter descriptors

```babble
# skip interpreter-lean: unsupported: char literal
def CollI = interface (
    def pick: overload (fn (x: int | char): int, fn (y: bool | string): int)
)
def CollC = class () implements CollI (
    def pick = overload (
        fn (x: int | char): int -> (11),
        fn (y: bool | string): int -> (22)
    )
)
def c: CollI = CollC()
assert(c.pick('a') == 11 and c.pick("b") == 22)
```

## Ancestor Babble interface optional-subset mismatch escapes and remaps ordinal mask

```babble
# skip verifier-lean: outside the fragment: default arguments of a function called as a value
def ReqI = interface (def calc: fn (a: int, b: int = ...): int)
def OptC = class () implements ReqI (
    def calc = fn (a: int = 10, b: int = 20): int -> (a + b)
)
def ri: ReqI = OptC()
assert(OptC().calc() == 30 and ri.calc(5) == 25 and ri.calc(5, 6) == 11)
```

## Ancestor overloaded Babble interface optional-subset mismatch escapes cleanly

```babble
# skip interpreter-lean: unsupported: 'overload'
def ReqOvI = interface (def calc: overload (fn (a: int, b: int = ...): int, fn (s: string): int))
def OptOvC = class () implements ReqOvI (
    def calc = overload (
        fn (a: int = 10, b: int = 20): int -> (a + b),
        fn (s: string): int -> (s.length())
    )
)
def ro: ReqOvI = OptOvC()
assert(OptOvC().calc() == 30 and ro.calc(3) == 23 and ro.calc("hi") == 2)
```

## 33-optional-parameter interface bridge, `int`-to-`long` mask widening, tail call, and dynamic call

```babble
# babble large="intentional 33-optional-parameter long optMask interface, bridge, tail-call, and dynamic call test"
# skip interpreter-lean: unsupported: spread arguments
def IShort = interface (def f: fn (a0: int = ..., a1: int = ...): int)
def I33 = interface (
    def f: fn (
        a0: int = ..., a1: int = ..., a2: int = ..., a3: int = ..., a4: int = ..., a5: int = ...,
        a6: int = ..., a7: int = ..., a8: int = ..., a9: int = ..., a10: int = ..., a11: int = ...,
        a12: int = ..., a13: int = ..., a14: int = ..., a15: int = ..., a16: int = ..., a17: int = ...,
        a18: int = ..., a19: int = ..., a20: int = ..., a21: int = ..., a22: int = ..., a23: int = ...,
        a24: int = ..., a25: int = ..., a26: int = ..., a27: int = ..., a28: int = ..., a29: int = ...,
        a30: int = ..., a31: int = ..., a32: int = ...
    ): int
)
def C33 = class () implements IShort, I33 (
    def f = fn (
        a0: int = 1, a1: int = 1, a2: int = 1, a3: int = 1, a4: int = 1, a5: int = 1,
        a6: int = 1, a7: int = 1, a8: int = 1, a9: int = 1, a10: int = 1, a11: int = 1,
        a12: int = 1, a13: int = 1, a14: int = 1, a15: int = 1, a16: int = 1, a17: int = 1,
        a18: int = 1, a19: int = 1, a20: int = 1, a21: int = 1, a22: int = 1, a23: int = 1,
        a24: int = 1, a25: int = 1, a26: int = 1, a27: int = 1, a28: int = 1, a29: int = 1,
        a30: int = 1, a31: int = 1, a32: int = 2
    ): int -> (a0 + a1 + a32)
)
def tail33 = fn (
    n: int,
    a0: int = 1, a1: int = 1, a2: int = 1, a3: int = 1, a4: int = 1, a5: int = 1,
    a6: int = 1, a7: int = 1, a8: int = 1, a9: int = 1, a10: int = 1, a11: int = 1,
    a12: int = 1, a13: int = 1, a14: int = 1, a15: int = 1, a16: int = 1, a17: int = 1,
    a18: int = 1, a19: int = 1, a20: int = 1, a21: int = 1, a22: int = 1, a23: int = 1,
    a24: int = 1, a25: int = 1, a26: int = 1, a27: int = 1, a28: int = 1, a29: int = 1,
    a30: int = 1, a31: int = 1, a32: int = 1
): int -> (
    if n <= 0 then (a0 + a32) else (recurse(n - 1, a0: a0 + 1, a32: a32 + 2))
)
def callSpr = fn (g: fn (int...): int, xs: list of int): int -> (g(...xs))
def s: IShort = C33()
def l: I33 = C33()
def c33 = C33()
def fRef: fn (a0: int = ..., a1: int = ...): int = c33.f
assert(s.f(10) == 13 and l.f() == 4 and l.f(7) == 10 and tail33(3) == 11)
assert(fRef(a0: 5, a1: 8) == 15 and fRef(a1: 8) == 11 and callSpr(fn (xs: int...): int -> (var r = 0; for x in xs do (r += c33.f(x)); r), list(6)) == 9)
```

## 65-optional-parameter array-convention function and method across bridges, tail call, and `recurse`

```babble
# babble module=ext65.ba large="intentional 65-optional-parameter cross-module array-convention method test"
export def Ext65 = class () (
    def sum = fn (
        a0: int = 1, a1: int = 1, a2: int = 1, a3: int = 1, a4: int = 1, a5: int = 1, a6: int = 1, a7: int = 1,
        a8: int = 1, a9: int = 1, a10: int = 1, a11: int = 1, a12: int = 1, a13: int = 1, a14: int = 1, a15: int = 1,
        a16: int = 1, a17: int = 1, a18: int = 1, a19: int = 1, a20: int = 1, a21: int = 1, a22: int = 1, a23: int = 1,
        a24: int = 1, a25: int = 1, a26: int = 1, a27: int = 1, a28: int = 1, a29: int = 1, a30: int = 1, a31: int = 1,
        a32: int = 1, a33: int = 1, a34: int = 1, a35: int = 1, a36: int = 1, a37: int = 1, a38: int = 1, a39: int = 1,
        a40: int = 1, a41: int = 1, a42: int = 1, a43: int = 1, a44: int = 1, a45: int = 1, a46: int = 1, a47: int = 1,
        a48: int = 1, a49: int = 1, a50: int = 1, a51: int = 1, a52: int = 1, a53: int = 1, a54: int = 1, a55: int = 1,
        a56: int = 1, a57: int = 1, a58: int = 1, a59: int = 1, a60: int = 1, a61: int = 1, a62: int = 1, a63: int = 1,
        a64: int = 2
    ): int -> (a0 + a1 + a64)
    def pair = fn (xs: int...): int -> (var s = 0; for x in xs do (s += x); s)
)
```

```babble
# babble large="intentional 65-optional-parameter array-convention function, method, tail-call, recurse, and bridge test"
# skip babblebabble: uses Java classes
# skip interpreter-lean: virtual modules
# skip wasm: not portable: java.util.function.IntBinaryOperator.applyAsInt
def ext = import("ext65.ba")
def I65 = interface (def applyAsInt: fn (a: int, b: int): int)
def C65 = class () implements I65, java.util.function.IntBinaryOperator (
    def applyAsInt = fn (
        a0: int = 1, a1: int = 1, a2: int = 1, a3: int = 1, a4: int = 1, a5: int = 1, a6: int = 1, a7: int = 1,
        a8: int = 1, a9: int = 1, a10: int = 1, a11: int = 1, a12: int = 1, a13: int = 1, a14: int = 1, a15: int = 1,
        a16: int = 1, a17: int = 1, a18: int = 1, a19: int = 1, a20: int = 1, a21: int = 1, a22: int = 1, a23: int = 1,
        a24: int = 1, a25: int = 1, a26: int = 1, a27: int = 1, a28: int = 1, a29: int = 1, a30: int = 1, a31: int = 1,
        a32: int = 1, a33: int = 1, a34: int = 1, a35: int = 1, a36: int = 1, a37: int = 1, a38: int = 1, a39: int = 1,
        a40: int = 1, a41: int = 1, a42: int = 1, a43: int = 1, a44: int = 1, a45: int = 1, a46: int = 1, a47: int = 1,
        a48: int = 1, a49: int = 1, a50: int = 1, a51: int = 1, a52: int = 1, a53: int = 1, a54: int = 1, a55: int = 1,
        a56: int = 1, a57: int = 1, a58: int = 1, a59: int = 1, a60: int = 1, a61: int = 1, a62: int = 1, a63: int = 1,
        a64: int = 2
    ): int -> (a0 + a1 + a64)
    def tailM = fn (
        n: int,
        a0: int = 1, a1: int = 1, a2: int = 1, a3: int = 1, a4: int = 1, a5: int = 1, a6: int = 1, a7: int = 1,
        a8: int = 1, a9: int = 1, a10: int = 1, a11: int = 1, a12: int = 1, a13: int = 1, a14: int = 1, a15: int = 1,
        a16: int = 1, a17: int = 1, a18: int = 1, a19: int = 1, a20: int = 1, a21: int = 1, a22: int = 1, a23: int = 1,
        a24: int = 1, a25: int = 1, a26: int = 1, a27: int = 1, a28: int = 1, a29: int = 1, a30: int = 1, a31: int = 1,
        a32: int = 1, a33: int = 1, a34: int = 1, a35: int = 1, a36: int = 1, a37: int = 1, a38: int = 1, a39: int = 1,
        a40: int = 1, a41: int = 1, a42: int = 1, a43: int = 1, a44: int = 1, a45: int = 1, a46: int = 1, a47: int = 1,
        a48: int = 1, a49: int = 1, a50: int = 1, a51: int = 1, a52: int = 1, a53: int = 1, a54: int = 1, a55: int = 1,
        a56: int = 1, a57: int = 1, a58: int = 1, a59: int = 1, a60: int = 1, a61: int = 1, a62: int = 1, a63: int = 1,
        a64: int = 0
    ): int -> (if n <= 0 then (a64) else (recurse(n - 1, a64: a64 + 3)))
    def nonTailM = fn (
        n: int,
        a0: int = 1, a1: int = 1, a2: int = 1, a3: int = 1, a4: int = 1, a5: int = 1, a6: int = 1, a7: int = 1,
        a8: int = 1, a9: int = 1, a10: int = 1, a11: int = 1, a12: int = 1, a13: int = 1, a14: int = 1, a15: int = 1,
        a16: int = 1, a17: int = 1, a18: int = 1, a19: int = 1, a20: int = 1, a21: int = 1, a22: int = 1, a23: int = 1,
        a24: int = 1, a25: int = 1, a26: int = 1, a27: int = 1, a28: int = 1, a29: int = 1, a30: int = 1, a31: int = 1,
        a32: int = 1, a33: int = 1, a34: int = 1, a35: int = 1, a36: int = 1, a37: int = 1, a38: int = 1, a39: int = 1,
        a40: int = 1, a41: int = 1, a42: int = 1, a43: int = 1, a44: int = 1, a45: int = 1, a46: int = 1, a47: int = 1,
        a48: int = 1, a49: int = 1, a50: int = 1, a51: int = 1, a52: int = 1, a53: int = 1, a54: int = 1, a55: int = 1,
        a56: int = 1, a57: int = 1, a58: int = 1, a59: int = 1, a60: int = 1, a61: int = 1, a62: int = 1, a63: int = 1,
        a64: int = 0
    ): int -> (if n <= 0 then (0) else (1 + recurse(n - 1, a64: a64 + 1)))
    def callSelf = fn (): int -> (this.applyAsInt(3, 4) + this.applyAsInt(a0: 5, a64: 6))
    def firstClassRec = fn (n: int): int -> (
        def r: fn (int): int = recurse
        if n <= 0 then (1) else (n * r(n - 1))
    )
    def spreadPair = fn (xs: list of int): int -> (this.pair(...xs))
    def pair = fn (xs: int...): int -> (var s = 0; for x in xs do (s += x); s)
)
def dynCall = fn (f: fn (int, int): int): int -> (f(10, 20))
def o = C65()
def bi: I65 = o
def ji: mut shared java.util.function.IntBinaryOperator = o
def e = ext.Ext65()
def xs = list(7, 8)
assert(o.callSelf() == 21 and o.tailM(4) == 12 and o.nonTailM(3) == 3 and o.firstClassRec(4) == 24)
assert(bi.applyAsInt(3, 4) == 9 and ji.applyAsInt(5, 6) == 13 and dynCall(o.applyAsInt) == 32)
assert(e.sum(2, 3) == 7 and e.sum(a0: 10, a64: 20) == 31 and o.spreadPair(xs) == 15 and e.pair(...xs) == 15)
```

## Capture-free static functions invoked through `CallCache` across `byte` and `short`

```babble
# skip interpreter-lean: unsupported: type byte
def fb = fn (x: byte): int -> (int(x) + 1)
def fs = fn (x: short): int -> (int(x) + 2)
def goB = fn (g: (fn (byte): int) | (fn (byte, byte = ...): int)): int -> (g(byte(3)))
def goS = fn (g: (fn (short): int) | (fn (short, short = ...): int)): int -> (g(short(4)))
assert(goB(fb) == 4 and goS(fs) == 6)
```

## Capture-free static functions invoked through `CallCache` across `float`

```babble
# skip interpreter-lean: unsupported: float literal
def ff = fn (x: float): double -> (double(x) + 0.5)
def goF = fn (g: (fn (float): double) | (fn (float, float = ...): double)): double -> (g(1.5f))
assert(goF(ff) == 2.0)
```

## Capture-free static functions invoked through `CallCache` across `char` and `bool`

```babble
# skip interpreter-lean: unsupported: char literal
def fc = fn (x: char): string -> ("" + x)
def fz = fn (x: bool): int -> (if x then (1) else (0))
def goC = fn (g: (fn (char): string) | (fn (char, char = ...): string)): string -> (g('Z'))
def goZ = fn (g: (fn (bool): int) | (fn (bool, bool = ...): int)): int -> (g(true))
assert(goC(fc) == "Z" and goZ(fz) == 1)
```

## Capture-free optional static function invoked through `TypedCallCache` and `CallCache`

```babble
# skip verifier-lean: outside the fragment: default arguments of a function called as a value
def fOpt = fn (a: int, b: int = 5): int -> (a + b)
def invokeTyped = fn (g: fn (int): int, v: int): int -> (g(v))
def invokeUnion = fn (g: (fn (int): int) | (fn (int, int = ...): int)): int -> (g(4))
assert(invokeTyped(fOpt, 10) == 15 and invokeUnion(fOpt) == 9)
```

## Capture-free variadic static function invoked through dynamic list spread

```babble
# skip interpreter-lean: unsupported: variadic parameters
def fVar = fn (xs: int...): int -> (var s = 0; for x in xs do (s += x); s)
def invokeSpread = fn (g: fn (int...): int, xs: list of int): int -> (g(...xs))
assert(invokeSpread(fVar, list(7, 5)) == 12)
```

## `long`-mask interface bridges into mismatched 34-optional and 65-optional (`!hasSpec`) implementations

```babble
# babble large="intentional 33/34/65-optional-parameter long-mask remap and boxed-bridge-arg test"
# skip verifier-lean: outside the fragment: default arguments of a function called as a value
def I33Req0 = interface (
    def f: fn (
        a0: int,
        a1: int = ..., a2: int = ..., a3: int = ..., a4: int = ..., a5: int = ..., a6: int = ...,
        a7: int = ..., a8: int = ..., a9: int = ..., a10: int = ..., a11: int = ..., a12: int = ...,
        a13: int = ..., a14: int = ..., a15: int = ..., a16: int = ..., a17: int = ..., a18: int = ...,
        a19: int = ..., a20: int = ..., a21: int = ..., a22: int = ..., a23: int = ..., a24: int = ...,
        a25: int = ..., a26: int = ..., a27: int = ..., a28: int = ..., a29: int = ..., a30: int = ...,
        a31: int = ..., a32: int = ..., a33: int = ...
    ): int
)
def C34AllOpt = class () implements I33Req0 (
    def f = fn (
        a0: int = 10,
        a1: int = 1, a2: int = 1, a3: int = 1, a4: int = 1, a5: int = 1, a6: int = 1,
        a7: int = 1, a8: int = 1, a9: int = 1, a10: int = 1, a11: int = 1, a12: int = 1,
        a13: int = 1, a14: int = 1, a15: int = 1, a16: int = 1, a17: int = 1, a18: int = 1,
        a19: int = 1, a20: int = 1, a21: int = 1, a22: int = 1, a23: int = 1, a24: int = 1,
        a25: int = 1, a26: int = 1, a27: int = 1, a28: int = 1, a29: int = 1, a30: int = 1,
        a31: int = 1, a32: int = 1, a33: int = 4
    ): int -> (a0 + a1 + a33)
)
def C65From33 = class () implements I33Req0 (
    def f = fn (
        a0: int = 10, a1: int = 1, a2: int = 1, a3: int = 1, a4: int = 1, a5: int = 1, a6: int = 1, a7: int = 1,
        a8: int = 1, a9: int = 1, a10: int = 1, a11: int = 1, a12: int = 1, a13: int = 1, a14: int = 1, a15: int = 1,
        a16: int = 1, a17: int = 1, a18: int = 1, a19: int = 1, a20: int = 1, a21: int = 1, a22: int = 1, a23: int = 1,
        a24: int = 1, a25: int = 1, a26: int = 1, a27: int = 1, a28: int = 1, a29: int = 1, a30: int = 1, a31: int = 1,
        a32: int = 1, a33: int = 5, a34: int = 1, a35: int = 1, a36: int = 1, a37: int = 1, a38: int = 1, a39: int = 1,
        a40: int = 1, a41: int = 1, a42: int = 1, a43: int = 1, a44: int = 1, a45: int = 1, a46: int = 1, a47: int = 1,
        a48: int = 1, a49: int = 1, a50: int = 1, a51: int = 1, a52: int = 1, a53: int = 1, a54: int = 1, a55: int = 1,
        a56: int = 1, a57: int = 1, a58: int = 1, a59: int = 1, a60: int = 1, a61: int = 1, a62: int = 1, a63: int = 1,
        a64: int = 6
    ): int -> (a0 + a1 + a33 + a64)
)
def x1: I33Req0 = C34AllOpt()
def x2: I33Req0 = C65From33()
assert(x1.f(7) == 12 and x1.f(7, 8) == 19 and x2.f(7) == 19 and x2.f(7, 8) == 26)
```

## Java `BooleanSupplier` bridge backed by overloaded Babble method

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interfaces
# skip wasm: not portable: java.util.function.BooleanSupplier.getAsBoolean
def JBool = class () implements java.util.function.BooleanSupplier (
    def getAsBoolean = overload (fn (): bool -> (true), fn (n: int): bool -> (n > 0))
)
def jb: mut shared java.util.function.BooleanSupplier = JBool()
assert(jb.getAsBoolean())
```

## Java `LongSupplier` bridge backed by overloaded Babble method

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interfaces
# skip wasm: not portable: java.util.function.LongSupplier.getAsLong
def JLong = class () implements java.util.function.LongSupplier (
    def getAsLong = overload (fn (): long -> (99L), fn (n: long): long -> (n + 1L))
)
def jl: mut shared java.util.function.LongSupplier = JLong()
assert(jl.getAsLong() == 99L)
```

## Top-level first-class `recurse` and `241`-slot positional non-tail `recurse`

```babble
# babble large="intentional 241-slot (1 int + 120 double) >240-slot array-convention recurse test"
# skip interpreter-lean: unsupported: 'int'
def topFirstRec = fn (n: int): int -> (
    def r: fn (int): int = recurse
    if n <= 1 then (1) else (n + r(n - 1))
)
def rec241 = fn (
    n: int,
    d1: double, d2: double, d3: double, d4: double, d5: double, d6: double, d7: double, d8: double, d9: double, d10: double,
    d11: double, d12: double, d13: double, d14: double, d15: double, d16: double, d17: double, d18: double, d19: double, d20: double,
    d21: double, d22: double, d23: double, d24: double, d25: double, d26: double, d27: double, d28: double, d29: double, d30: double,
    d31: double, d32: double, d33: double, d34: double, d35: double, d36: double, d37: double, d38: double, d39: double, d40: double,
    d41: double, d42: double, d43: double, d44: double, d45: double, d46: double, d47: double, d48: double, d49: double, d50: double,
    d51: double, d52: double, d53: double, d54: double, d55: double, d56: double, d57: double, d58: double, d59: double, d60: double,
    d61: double, d62: double, d63: double, d64: double, d65: double, d66: double, d67: double, d68: double, d69: double, d70: double,
    d71: double, d72: double, d73: double, d74: double, d75: double, d76: double, d77: double, d78: double, d79: double, d80: double,
    d81: double, d82: double, d83: double, d84: double, d85: double, d86: double, d87: double, d88: double, d89: double, d90: double,
    d91: double, d92: double, d93: double, d94: double, d95: double, d96: double, d97: double, d98: double, d99: double, d100: double,
    d101: double, d102: double, d103: double, d104: double, d105: double, d106: double, d107: double, d108: double, d109: double, d110: double,
    d111: double, d112: double, d113: double, d114: double, d115: double, d116: double, d117: double, d118: double, d119: double, d120: double
): int -> (
    if n <= 0 then (int(d1 + d120)) else (
        1 + recurse(
            n - 1,
            d1, d2, d3, d4, d5, d6, d7, d8, d9, d10, d11, d12, d13, d14, d15, d16, d17, d18, d19, d20,
            d21, d22, d23, d24, d25, d26, d27, d28, d29, d30, d31, d32, d33, d34, d35, d36, d37, d38, d39, d40,
            d41, d42, d43, d44, d45, d46, d47, d48, d49, d50, d51, d52, d53, d54, d55, d56, d57, d58, d59, d60,
            d61, d62, d63, d64, d65, d66, d67, d68, d69, d70, d71, d72, d73, d74, d75, d76, d77, d78, d79, d80,
            d81, d82, d83, d84, d85, d86, d87, d88, d89, d90, d91, d92, d93, d94, d95, d96, d97, d98, d99, d100,
            d101, d102, d103, d104, d105, d106, d107, d108, d109, d110, d111, d112, d113, d114, d115, d116, d117, d118, d119, d120
        )
    )
)
assert(topFirstRec(4) == 10 and rec241(
    2,
    1.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
    0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
    0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
    0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
    0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
    0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 4.0
) == 7)
```

## Babble fixed-arity interface implemented by variadic class method

```babble
# skip interpreter-lean: unsupported: variadic parameters
def IFixed2 = interface (def sum2: fn (a: int, b: int): int)
def CVarImpl = class () implements IFixed2 (
    def sum2 = fn (xs: int...): int -> (var s = 0; for x in xs do (s += x); s)
)
def v: IFixed2 = CVarImpl()
assert(v.sum2(19, 23) == 42)
```

## Java `IntBinaryOperator` implemented by variadic Babble class method

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interfaces
# skip wasm: not portable: java.util.function.IntBinaryOperator.applyAsInt
def JVarBin = class () implements java.util.function.IntBinaryOperator (
    def applyAsInt = fn (xs: int...): int -> (var s = 0; for x in xs do (s = s * 10 + x); s)
)
def op: mut shared java.util.function.IntBinaryOperator = JVarBin()
assert(op.applyAsInt(4, 2) == 42)
```

## Sub-interface inheriting overloaded method with erased descriptor collision

```babble
# skip interpreter-lean: unsupported: char literal
def I0 = interface (def f: overload (fn (x: int | char): int, fn (y: bool | string): int))
def I1 = interface extends I0 (def t: fn (): int)
def C1 = class () implements I1 (
    def f = overload (fn (x: int | char): int -> (40), fn (y: bool | string): int -> (2))
    def t = fn (): int -> (1)
)
def s: I1 = C1()
assert(s.f('a') + s.f("hi") == 42)
```

## Class `toString` with optional parameters emits `0`-mask `Object.toString` bridge

```babble
# skip interpreter-lean: unsupported: 'string'
def OptStr = class (def n: int) (
    def toString = fn (prefix: string = "#"): string -> (prefix + string(this.n))
)
assert(string(OptStr(7)) == "#7" and OptStr(7).toString("n=") == "n=7")
```

## First-class capture-free function `TypedCallCache`

```babble
# skip interpreter-lean: unsupported: 'string'
def topAdd = fn (x: int): int -> (x + 2)
def topTag = fn (x: int, s: string = "k"): string -> (string(x) + s)
def applyTyped = fn (f: fn (int): int, g: fn (int, string = ...): string): string -> (g(f(40)))
assert(applyTyped(topAdd, topTag) == "42k")
```

## Dynamic union select on non-static method member

```babble
def DM1 = class () (var x = 1; def m = fn (): int -> (this.x + 41))
def DM2 = class () (var x = 2; def m = fn (): int -> (this.x + 40))
def dm: mut unique DM1 | mut unique DM2 = DM1()
assert(dm.m() == 42)
```

## Record parameter default referencing `this` and delegating constructor referencing private helper

```babble
# skip interpreter-lean: unsupported: explicit init constructors
def privBase = fn (): int -> (10)
def SelfDefRec = record (a: int, b: int = 21, tag: string = "ok")
def DelegR = record (a: int, b: int) (
    init (x: int) -> (
        assert(privBase() == 10)
        this(x + privBase(), 2)
    )
)
def r = SelfDefRec(20)
def dc = DelegR(10)
assert(r.b == 21 and r.tag == "ok" and dc.a + dc.b == 22)
```

## Top-level `try`/`catch`/`finally` block scopes alongside capture-free helper

```babble
def privHelper = fn (x: int): int -> (x + 1)
var finCount = 0
def tRes = try (
    def innerFn = fn (): int -> (privHelper(40))
    assert(innerFn() < 0)
    0
) catch _ (
    def recFn = fn (): int -> (privHelper(40))
    recFn()
) finally (
    def finFn = fn (): int -> (1)
    finCount += finFn()
)
assert(tRes + finCount == 42)
```

## Anonymous `241`-slot `SelfTailCall` and non-tail `SelfRecurseCall`

```babble
# babble large="intentional 241-slot anonymous lambda SelfTailCall and SelfRecurseCall test"
# skip interpreter-lean: unsupported: 'int'
def runAnon241 = fn (): int -> (
    (fn (
        n: int,
        d1: double, d2: double, d3: double, d4: double, d5: double, d6: double, d7: double, d8: double, d9: double, d10: double,
        d11: double, d12: double, d13: double, d14: double, d15: double, d16: double, d17: double, d18: double, d19: double, d20: double,
        d21: double, d22: double, d23: double, d24: double, d25: double, d26: double, d27: double, d28: double, d29: double, d30: double,
        d31: double, d32: double, d33: double, d34: double, d35: double, d36: double, d37: double, d38: double, d39: double, d40: double,
        d41: double, d42: double, d43: double, d44: double, d45: double, d46: double, d47: double, d48: double, d49: double, d50: double,
        d51: double, d52: double, d53: double, d54: double, d55: double, d56: double, d57: double, d58: double, d59: double, d60: double,
        d61: double, d62: double, d63: double, d64: double, d65: double, d66: double, d67: double, d68: double, d69: double, d70: double,
        d71: double, d72: double, d73: double, d74: double, d75: double, d76: double, d77: double, d78: double, d79: double, d80: double,
        d81: double, d82: double, d83: double, d84: double, d85: double, d86: double, d87: double, d88: double, d89: double, d90: double,
        d91: double, d92: double, d93: double, d94: double, d95: double, d96: double, d97: double, d98: double, d99: double, d100: double,
        d101: double, d102: double, d103: double, d104: double, d105: double, d106: double, d107: double, d108: double, d109: double, d110: double,
        d111: double, d112: double, d113: double, d114: double, d115: double, d116: double, d117: double, d118: double, d119: double, d120: double
    ): int -> (
        if n <= 0 then (int(d1 + d120))
        else if n == 1 then (
            10 + recurse(
                0,
                d1, d2, d3, d4, d5, d6, d7, d8, d9, d10, d11, d12, d13, d14, d15, d16, d17, d18, d19, d20,
                d21, d22, d23, d24, d25, d26, d27, d28, d29, d30, d31, d32, d33, d34, d35, d36, d37, d38, d39, d40,
                d41, d42, d43, d44, d45, d46, d47, d48, d49, d50, d51, d52, d53, d54, d55, d56, d57, d58, d59, d60,
                d61, d62, d63, d64, d65, d66, d67, d68, d69, d70, d71, d72, d73, d74, d75, d76, d77, d78, d79, d80,
                d81, d82, d83, d84, d85, d86, d87, d88, d89, d90, d91, d92, d93, d94, d95, d96, d97, d98, d99, d100,
                d101, d102, d103, d104, d105, d106, d107, d108, d109, d110, d111, d112, d113, d114, d115, d116, d117, d118, d119, d120
            )
        ) else (
            recurse(
                n - 1,
                d1 + 1.0, d2, d3, d4, d5, d6, d7, d8, d9, d10, d11, d12, d13, d14, d15, d16, d17, d18, d19, d20,
                d21, d22, d23, d24, d25, d26, d27, d28, d29, d30, d31, d32, d33, d34, d35, d36, d37, d38, d39, d40,
                d41, d42, d43, d44, d45, d46, d47, d48, d49, d50, d51, d52, d53, d54, d55, d56, d57, d58, d59, d60,
                d61, d62, d63, d64, d65, d66, d67, d68, d69, d70, d71, d72, d73, d74, d75, d76, d77, d78, d79, d80,
                d81, d82, d83, d84, d85, d86, d87, d88, d89, d90, d91, d92, d93, d94, d95, d96, d97, d98, d99, d100,
                d101, d102, d103, d104, d105, d106, d107, d108, d109, d110, d111, d112, d113, d114, d115, d116, d117, d118, d119, d120
            )
        )
    ))(
        2,
        1.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
        0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
        0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
        0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
        0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
        0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 30.0
    )
)
assert(runAnon241() == 42)
```
