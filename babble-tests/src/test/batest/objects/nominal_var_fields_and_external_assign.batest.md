# Nominal TDZ-safe var fields, external ThisFieldAssign, and typed ArrayOp

References: `BIP064` (`TypeHierarchyIndex`, `DispatchTargetDeriver`, `CrossModuleInlineExporter`, `AssignAndMemberEmitter`).

```babble
;; babble module=state_mod.ba
export def Mode = enum (def FAST; def SAFE)
export def Snap = record (pos: int, mode: Mode) ()

export def BufferState = class (def cap: int) (
    var data: mut array of byte = (array of byte)(this.cap)
    var pos: int = 0
    var weight: double = 1.0
    var tag: string = "s"
    def append = fn mut (b: byte): null -> (
        this.data.set(this.pos, b)
        this.pos += 1
        null
    )
)

export def writeAndSnap = fn (b: mut BufferState, v: int, m: Mode): Snap -> (
    b.data.set(b.pos, byte(v))
    b.pos += 1
    b.weight += 0.5
    b.tag += "!"
    Snap(b.pos, if m == Mode.FAST then (Mode.SAFE) else (Mode.FAST))
)
```

```babble
;; babble preamble
def sm = import("state_mod.ba")
```

```skip
interpreter-lean: virtual modules
```

## Cross-module external field mutations, void/value ArrayOp, and LICM array loop

```babble
def st = sm.BufferState(4)
st.append(byte(10))
def snap = sm.writeAndSnap(st, 20, sm.Mode.FAST)
def vSet: null = st.data.set(2, byte(30))
st.pos = 3
var i = 0
var sum = 0
while i < st.pos then (
    sum += int(st.data.get(i))
    i += 1
)
assert(snap.pos == 2 and snap.mode == sm.Mode.SAFE and vSet == null)
assert(sum == 60 and st.weight == 1.5 and st.tag == "s!" and st.data.size() == 4)
```

## Cross-module inlined throwing helper preserves conversion range error

```babble
def st = sm.BufferState(4)
sm.writeAndSnap(st, 300, sm.Mode.FAST)
```

```error
Out of the byte range: v = 300
```

## Same-module external ThisFieldAssign in value and compound expression contexts

```babble
def Counter = class () (
    var n: int = 1
    var d: double = 2.0
    var s: string = "a"
)
def c = Counter()
assert((c.n = 5) == 5 and (c.n += 3) == 8)
assert((c.d = 4) == 4.0 and (c.d *= 1.5) == 6.0)
assert((c.s = "x") == "x" and (c.s += "y") == "xy")
assert(c.n == 8 and c.d == 6.0 and c.s == "xy")
```

## Explicit init block reading and mutating nominal var fields after ThisFieldInit

```babble
def InitBuf = class () (
    var buf: mut array of byte
    var n: int
    var s: string
    init (sz: int) -> (
        this.buf = (array of byte)(sz)
        this.buf.set(0, byte(9))
        this.n = 1
        this.n += int(this.buf.get(0))
        this.s = "ok"
        this.s += "!"
    )
)
def ib = InitBuf(2)
assert(ib.n == 10 and ib.s == "ok!" and ib.buf.size() == 2)
```

## Aliased shared mut external ThisFieldAssign invalidates cached field reads

```babble
def aliasAssign = fn (a: mut shared sm.BufferState, b: mut shared sm.BufferState): int -> (
    a.pos = 4
    b.pos = 9
    a.pos
)
def s: mut shared sm.BufferState = sm.BufferState(2)
assert(aliasAssign(s, s) == 9)
```

## Reference and nested 2D array operations in void and expression positions

```babble
def a: mut array of string = (array of string).of("a", "b")
a.set(0, "x")
def r: null = a.set(1, "y")
def g: mut array of mut array of byte = (array of mut array of byte).of((array of byte)(2))
g.get(0).set(1, byte(7))
assert(r == null and a.get(0) == "x" and a.size() == 2 and g.get(0).get(1) == 7)
```

## TDZ-unsafe inline this escape before var field definition throws on read

```babble
var active = false
var leakRead: fn io (any): int = fn (o: any): int -> (0)
def EarlyR = class () (
    def h: int = if active then (leakRead(this)) else (0)
    var late: int = 42
)
leakRead = fn (o: any): int -> ((o as EarlyR).late)
active = true
EarlyR()
```

```error
Member used before definition: late
```

## TDZ-unsafe inline this escape before reference var field throws on external write

```babble
var active = false
var leakWrite: fn io (mut any): null = fn (o: mut any): null -> (null)
def EarlyW = class () (
    def h: null = if active then (leakWrite(this)) else (null)
    var lateStr: string = "ok"
)
leakWrite = fn (o: mut any): null -> ((o as mut EarlyW).lateStr = "bad"; null)
active = true
EarlyW()
```

```error
Member used before definition: lateStr
```

## TDZ-unsafe inline this escape before primitive var field throws on compound write

```babble
var active = false
var leakAdd: fn io (mut any): null = fn (o: mut any): null -> (null)
def EarlyC = class () (
    def h: null = if active then (leakAdd(this)) else (null)
    var lateInt: int = 10
)
leakAdd = fn (o: mut any): null -> ((o as mut EarlyC).lateInt += 5; null)
active = true
EarlyC()
```

```error
Member used before definition: lateInt
```

## TDZ-unsafe inline this escape before primitive var field throws on simple write

```babble
var active = false
var leakSet: fn io (mut any): null = fn (o: mut any): null -> (null)
def EarlyP = class () (
    def h: null = if active then (leakSet(this)) else (null)
    var lateInt: int = 10
)
leakSet = fn (o: mut any): null -> ((o as mut EarlyP).lateInt = 5; null)
active = true
EarlyP()
```

```error
Member used before definition: lateInt
```

## An assignment evaluates to the value it stored, widened to the target's type

```babble
;; skip babblebabble: widens an assigned int to a double field from static types
def Meter = class () (
    var d: double = 2.0
)
def m = Meter()
var v: double = 1.0
assert((m.d = 4) == 4.0)
println(m.d = 4)
println(v = 3)
def w = (v = 5)
println(w + 0.5)
```

```stdout
4.0
3.0
5.5
```
