# Unboxed-Record Interface Companions and Devirtualization Edge Cases

References: BIP096-I3, InterfaceUnboxSpecializer

```babble
# babble module=open_sealed_lib.ba
export def SealedOpen = sealed interface ( def s: fn (): int )
export def OpenI = interface ( def o: fn (): int )
export def SImpl = class () implements SealedOpen ( def s = fn (): int -> ( 11 ) )
def OImpl = class () implements OpenI ( def o = fn (): int -> ( 22 ) )
export def makeS = fn (): SealedOpen -> ( SImpl() )
export def makeO = fn (): OpenI -> ( OImpl() )
```

```babble
# babble module=unbox_ext_pair.ba
export def Pair = record (a: int(> 0), b: int(> 0))
```

## Polymorphic unboxed-record interface companions and optional arg bailout

```babble
# skip verifier-lean: outside the fragment: default arguments
def P = record (a: int, b: int)
def C = interface ( def run: fn (P): int; def opt = fn (p: P, k: int = 1): int -> (p.a + k) )
def A = class () implements C ( def run = fn (p: P): int -> (p.a + p.b) )
def B = class () implements C ( def run = fn (p: P): int -> (p.a * p.b) )
def go = fn (c: C, p: P): int -> (c.run(p) + c.opt(p))
assert(go(A(), P(4, 5)) == 14 and go(B(), P(4, 5)) == 25)
```

```hir
;; hir -O0 fn=go
fn go (c:obj, p:obj) -> int {pure unique}
  (+:int (call-iface var(c).run var(p)) (call-iface var(c).opt var(p)))
```

```hir
;; hir -O1 fn=go
fn go (c:obj, p:obj) -> int {pure unique}
  (+:int (call-iface var(c).run$u0 (get-field var(p).a) (get-field var(p).b)) (call-iface var(c).opt var(p)))
```

```hir
;; hir -O2 fn=go
fn go (c:obj, p:obj) -> int {pure unique}
  (+:int (call-iface var(c).run$u0 (get-field var(p).a) (get-field var(p).b)) (call-iface var(c).opt var(p)))
```

## DirectNew record passed to unboxed-record interface companion

```babble
def Pair = record (a: int, b: int)
def Calc = interface ( def run: fn (Pair): int )
def AddC = class () implements Calc ( def run = fn (p: Pair): int -> (p.a + p.b) )
def MulC = class () implements Calc ( def run = fn (p: Pair): int -> (p.a * p.b) )
def callNew = fn (c: Calc): int -> (c.run(Pair(2, 3)))
assert(callNew(AddC()) == 5 and callNew(MulC()) == 6)
```

```hir
;; hir -O0 fn=callNew
fn callNew (c:obj) -> int {pure unique}
  (call-iface var(c).run (record-new Pair 2:int 3:int))
```

```hir
;; hir -O1 fn=callNew
fn callNew (c:obj) -> int {pure unique}
  (call-iface var(c).run$u0 2:int 3:int)
```

```hir
;; hir -O2 fn=callNew
fn callNew (c:obj) -> int {pure unique}
  (call-iface var(c).run$u0 2:int 3:int)
```

## Default un-overridden interface method and rest-param bailout

```babble
# skip interpreter-lean: unsupported: 'record', 'interface', and module imports
def R = record (n: int)
def S = sealed interface (
    def go: fn (R): int
    def m = fn (): int -> (9)
    def rest = fn (xs: int...): int -> (var c = 0; for _ in xs do (c += 1); c)
)
def O = class () implements S (
    def go = fn (r: R): int -> (if r.n < 1 then (0) else (r.n + this.go(R(r.n - 1))))
)
def runS = fn (s: S): int -> (s.go(R(3)) + s.rest(1) + s.m())
assert(runS(O()) == 16)
```

```hir
;; hir -O0 fn=runS
fn runS (s:obj) -> int {pure unique}
  (+:int (+:int (call-iface var(s).go (record-new R 3:int)) (call-iface var(s).rest 1:int)) (call-iface var(s).m))
```

```hir
;; hir -O1 fn=runS
fn runS (s:obj) -> int {pure unique}
  (+:int (+:int (call-method var(s).go$u0 3:int) (call-iface var(s).rest 1:int)) (call-iface var(s).m))
```

```hir
;; hir -O2 fn=runS
fn runS (s:obj) -> int {pure unique}
  (+:int (+:int (call-method var(s).go$u0 3:int) (call-iface var(s).rest 1:int)) (call-iface var(s).m))
```

## Interface named reordered call and checked cast bailout

```babble
# skip interpreter-lean: unsupported: 'record', 'interface', and module imports
def BP = record (a: int, b: int)
def T = interface ( def f: fn (x: int, p: BP): any )
def IA = class () implements T ( def f = fn (x: int, p: BP): any -> (x + p.a) )
def IB = class () implements T ( def f = fn (x: int, p: BP): any -> (x + p.b) )
def runT = fn (t: T, p: BP): int -> ((t.f(p: p, x: 3) as int) + (t.f(4, p) as int))
assert(runT(IA(), BP(1, 2)) == 9)
```

```hir
;; hir -O0 fn=runT
fn runT (t:obj, p:obj) -> int {pure unique}
  (+:int (as (call-iface var(t).f var(p) 3:int) int|int|) (as (call-iface var(t).f 4:int var(p)) int|int|))
```

```hir
;; hir -O1 fn=runT
fn runT (t:obj, p:obj) -> int {pure unique}
  (+:int (as (call-iface var(t).f var(p) 3:int) int|int|) (as (call-iface var(t).f$u0 4:int (get-field var(p).a) (get-field var(p).b)) int|int|))
```

```hir
;; hir -O2 fn=runT
fn runT (t:obj, p:obj) -> int {pure unique}
  (+:int (as (call-iface var(t).f var(p) 3:int) int|int|) (as (call-iface var(t).f$u0 4:int (get-field var(p).a) (get-field var(p).b)) int|int|))
```

## Mutable interface method and class-param unbox bailouts

```babble
def BoxK = class (var v: int) ( def add = fn mut (d: int): int -> (this.v += d; this.v) )
def MutI = interface ( def step: fn mut (mut BoxK): int )
def ImpM = class () implements MutI ( def step = fn mut (b: mut BoxK): int -> (b.add(2)) )
def runM = fn (m: mut MutI, b: mut BoxK): int -> (m.step(b))
assert(runM(ImpM(), BoxK(3)) == 5)
```

```hir
;; hir -O0 fn=runM
fn runM (m:obj, b:obj) -> int {unique}
  (call-iface var(m).step var(b))
```

```hir
;; hir -O1 fn=runM
fn runM (m:obj, b:obj) -> int {nothrow unique}
  (block
    (set-this-field var(b).v += 2:int)
    (get-field var(b).v))
```

```hir
;; hir -O2 fn=runM
fn runM (m:obj, b:obj) -> int {nothrow unique}
  (block
    (set-this-field var(b).v += 2:int)
    (get-field var(b).v))
```

## Sealed two-implementer unboxed companion dispatch

```babble
def P2 = record (x: int, y: int)
def S2 = sealed interface ( def sum: fn (P2): int )
def A2 = class () implements S2 ( def sum = fn (p: P2): int -> (p.x + p.y) )
def B2 = class () implements S2 ( def sum = fn (p: P2): int -> (p.x - p.y) )
def callS2 = fn (s: S2): int -> (s.sum(P2(8, 3)))
assert(callS2(A2()) == 11 and callS2(B2()) == 5)
```

```hir
;; hir -O0 fn=callS2
fn callS2 (s:obj) -> int {pure unique}
  (call-iface var(s).sum (record-new P2 8:int 3:int))
```

```hir
;; hir -O1 fn=callS2
fn callS2 (s:obj) -> int {pure unique}
  (call-iface var(s).sum$u0 8:int 3:int)
```

```hir
;; hir -O2 fn=callS2
fn callS2 (s:obj) -> int {pure unique}
  (call-iface var(s).sum$u0 8:int 3:int)
```

## Exported vs sealed vs sub-interface devirtualization

```babble
# skip interpreter-lean: unsupported: 'record', 'interface', and module imports
def ex = import("open_sealed_lib.ba")
def Base = interface ( def b: fn (): int )
def Sub = interface extends Base ( def sub: fn (): int )
def SubImpl = class () implements Sub (
    def b = fn (): int -> ( 1 ); def sub = fn (): int -> ( 2 )
)
def testMod = fn (): int -> (
    def s: Sub = SubImpl(); def b: Base = s
    ex.makeS().s() + ex.makeO().o() + b.b() + s.sub()
)
assert(testMod() == 36)
```

```hir
;; hir -O0 fn=testMod
fn testMod () -> int {pure unique}
  (def s (direct-new SubImpl))
  (def b var(s))
  (+:int (+:int (+:int (call-iface (call-fn open_sealed_lib.ba#makeS).s) (call-iface (call-fn open_sealed_lib.ba#makeO).o)) (call-iface var(b).b)) (call-iface var(s).sub))
```

```hir
;; hir -O1 fn=testMod
fn testMod () -> int {pure unique}
  (def s (direct-new SubImpl))
  (def b var(s))
  (+:int (+:int (+:int (call-iface (direct-new SImpl).s) (call-iface (direct-new OImpl).o)) (call-iface var(b).b)) 2:int)
```

```hir
;; hir -O2 fn=testMod
fn testMod () -> int {pure unique}
  (def s (direct-new SubImpl))
  (+:int (+:int (+:int (call-iface (direct-new SImpl).s) (call-iface (direct-new OImpl).o)) (call-iface var(s).b)) 2:int)
```

## Enum implementing interface with default method

```babble
def HasDef = interface (
    def d = fn (): int -> ( 7 )
    def req: fn (int): int
)
def EnumTag = enum of int implements HasDef (
    def A = 1; def B = 2
    def req = fn (x: int): int -> ( this.value + x )
)
def runEnum = fn (e: HasDef): int -> ( e.d() + e.req(4) )
assert(runEnum(EnumTag.A) == 12)
```

```hir
;; hir -O0 fn=runEnum
fn runEnum (e:obj) -> int {pure unique}
  (+:int (call-iface var(e).d) (call-iface var(e).req 4:int))
```

```hir
;; hir -O1 fn=runEnum
fn runEnum (e:obj) -> int {pure unique}
  (+:int (call-iface var(e).d) (call-iface var(e).req 4:int))
```

```hir
;; hir -O2 fn=runEnum
fn runEnum (e:obj) -> int {pure unique}
  (+:int (call-iface var(e).d) (call-iface var(e).req 4:int))
```

## Overloaded and default methods on sole implementor

```babble
# skip interpreter-lean: unsupported: 'record', 'interface', and module imports
def SoleI = interface ( def d = fn (): int -> ( 7 ); def req: fn (int): int )
def SoleOver = class () implements SoleI (
    def req = overload (fn (x: int): int -> ( x + 1 ), fn (x: int, y: int): int -> ( x + y ))
)
def runSole = fn (o: SoleI): int -> ( o.d() + o.req(5) )
assert(runSole(SoleOver()) == 13)
```

```hir
;; hir -O0 fn=runSole
fn runSole (o:obj) -> int {pure unique}
  (+:int (call-iface var(o).d) (call-iface var(o).req 5:int))
```

```hir
;; hir -O1 fn=runSole
fn runSole (o:obj) -> int {pure unique}
  (+:int (call-iface var(o).d) (call-iface var(o).req 5:int))
```

```hir
;; hir -O2 fn=runSole
fn runSole (o:obj) -> int {pure unique}
  (+:int (call-iface var(o).d) (call-iface var(o).req 5:int))
```

## Interface nullable receiver and boxed return kind

```babble
# skip verifier-lean: outside the fragment: comparison with null
def PR = record (x: int)
def R = interface ( def p: fn (PR): PR )
def A = class () implements R ( def p = fn (q: PR): PR -> ( PR(q.x + 1) ) )
def B = class () implements R ( def p = fn (q: PR): PR -> ( q ) )
def callNull = fn (r: R?): int -> ( if r != null then (r.p(PR(2)).x) else (0) )
assert(callNull(A()) == 3 and callNull(B()) == 2)
```

```hir
;; hir -O0 fn=callNull
fn callNull (r:obj) -> int {pure unique}
  (if (!=:bool var(r) null) (block (get-field (call-iface (narrow.nonnull var(r)).p (record-new PR 2:int)).x)) (block 0:int))
```

```hir
;; hir -O1 fn=callNull
fn callNull (r:obj) -> int {pure unique}
  (if (!=:bool var(r) null) (get-field (call-iface (narrow.nonnull var(r)).p$u0 2:int).x) 0:int)
```

```hir
;; hir -O2 fn=callNull
fn callNull (r:obj) -> int {pure unique}
  (if (!=:bool var(r) null) (get-field (call-iface (narrow.nonnull var(r)).p$u0 2:int).x) 0:int)
```

## Unboxed companion bailout: mutable and captured parameters

```babble
def Pair = record (a: int, b: int)
def U1 = interface ( def mutM: fn mut (Pair): int; def capM: fn (Pair): int )
def U1I = class (var s: int) implements U1 (
    def mutM = fn mut (p: Pair): int -> ( this.s += p.a; this.s )
    def capM = fn (p: Pair): int -> ( (fn (): int -> (p.a + p.b))() )
)
def goU1 = fn (u: mut U1): int -> ( u.mutM(Pair(1, 2)) + u.capM(Pair(2, 3)) )
assert(goU1(U1I(0)) == 6)
```

```hir
;; hir -O0 fn=goU1
fn goU1 (u:obj) -> int {unique}
  (+:int (call-iface var(u).mutM (record-new Pair 1:int 2:int)) (call-iface var(u).capM (record-new Pair 2:int 3:int)))
```

```hir
;; hir -O1 fn=goU1
fn goU1 (u:obj) -> int {unique}
  (+:int (call-method var(u).mutM$u0 1:int 2:int) (call-iface var(u).capM$u0 2:int 3:int))
```

```hir
;; hir -O2 fn=goU1
fn goU1 (u:obj) -> int {unique}
  (+:int (call-method var(u).mutM$u0 1:int 2:int) (call-iface var(u).capM$u0 2:int 3:int))
```

## Unboxed companion bailout: self recursion

```babble
def Pair = record (a: int, b: int)
def U2 = interface ( def recM: fn (Pair): int )
def U2I = class () implements U2 (
    def recM = fn (p: Pair): int -> ( if p.a <= 0 then (0) else (p.b + this.recM(Pair(p.a - 1, p.b))) )
)
def goU2 = fn (u: U2): int -> ( u.recM(Pair(2, 3)) )
assert(goU2(U2I()) == 6)
```

```hir
;; hir -O0 fn=goU2
fn goU2 (u:obj) -> int {pure unique}
  (call-iface var(u).recM (record-new Pair 2:int 3:int))
```

```hir
;; hir -O1 fn=goU2
fn goU2 (u:obj) -> int {nothrow unique}
  (call-method var(u).recM$u0 2:int 3:int)
```

```hir
;; hir -O2 fn=goU2
fn goU2 (u:obj) -> int {nothrow unique}
  (call-method var(u).recM$u0 2:int 3:int)
```

## Unboxed companion bailout: default parameter and borrow escape

```babble
# skip verifier-lean: outside the fragment: default arguments
def P = record (a: int, b: int)
def U = interface ( def dm: fn (P, int): int; def em: fn (P): int )
def hold = fn (p: P): int -> ( p.a )
def UI = class () implements U (
    def dm = fn (p: P, k: int = 1): int -> ( p.a + k )
    def em = fn (p: P): int -> ( hold(p) )
)
def goU3 = fn (u: U): int -> ( u.dm(P(1, 0), 4) + u.em(P(5, 0)) )
assert(goU3(UI()) == 10)
```

```hir
;; hir -O0 fn=goU3
fn goU3 (u:obj) -> int {pure unique}
  (+:int (call-iface var(u).dm (record-new P 1:int 0:int) 4:int) (call-iface var(u).em (record-new P 5:int 0:int)))
```

```hir
;; hir -O1 fn=goU3
fn goU3 (u:obj) -> int {pure unique}
  (+:int (call-iface var(u).dm$u0 1:int 0:int 4:int) (call-method var(u).em$u0 5:int 0:int))
```

```hir
;; hir -O2 fn=goU3
fn goU3 (u:obj) -> int {pure unique}
  (+:int (call-iface var(u).dm$u0 1:int 0:int 4:int) (call-method var(u).em$u0 5:int 0:int))
```

## Unboxed companion bailout: enum implementor and interface default method

```babble
def P = record (a: int)
def RI = interface ( def s: fn (P): int; def d = fn (p: P): int -> ( p.a + 1 ) )
def ER = enum of int implements RI ( def One = 10; def s = fn (p: P): int -> ( this.value + p.a ) )
def DO = class () implements RI ( def s = fn (p: P): int -> ( p.a ) )
def goER = fn (r1: RI, r2: RI): int -> ( r1.s(P(2)) + r2.d(P(3)) )
assert(goER(ER.One, DO()) == 16)
```

```hir
;; hir -O0 fn=goER
fn goER (r1:obj, r2:obj) -> int {pure unique}
  (+:int (call-iface var(r1).s (record-new P 2:int)) (call-iface var(r2).d (record-new P 3:int)))
```

```hir
;; hir -O1 fn=goER
fn goER (r1:obj, r2:obj) -> int {pure unique}
  (+:int (call-iface var(r1).s$u0 2:int) (call-iface var(r2).d$u0 3:int))
```

```hir
;; hir -O2 fn=goER
fn goER (r1:obj, r2:obj) -> int {pure unique}
  (+:int (call-iface var(r1).s$u0 2:int) (call-iface var(r2).d$u0 3:int))
```

## Unboxed companion bailout: captured outer variable

```babble
def P = record (a: int, b: int)
def CapI = interface ( def sc: fn (P): int )
def mkCap = fn (k: int): CapI -> ( class () implements CapI ( def sc = fn (p: P): int -> ( p.a + k ) )() )
def goCap = fn (c: CapI): int -> ( c.sc(P(1, 0)) )
assert(goCap(mkCap(7)) == 8)
```

```hir
;; hir -O0 fn=goCap
fn goCap (c:obj) -> int {pure unique}
  (call-iface var(c).sc (record-new P 1:int 0:int))
```

```hir
;; hir -O1 fn=goCap
fn goCap (c:obj) -> int {pure unique}
  (call-iface var(c).sc$u0 1:int 0:int)
```

```hir
;; hir -O2 fn=goCap
fn goCap (c:obj) -> int {pure unique}
  (call-iface var(c).sc$u0 1:int 0:int)
```

## Unboxed companion bailout: rest parameter

```babble
# skip interpreter-lean: unsupported: 'record', 'interface', and module imports
def P = record (a: int)
def RI = interface ( def sm: fn (p: P, xs: int...): int )
def RImpl = class () implements RI (
    def sm = fn (p: P, xs: int...): int -> ( var t = p.a; for x in xs do (t += x); t )
)
def goRest = fn (r: RI): int -> ( r.sm(P(2), 1, 2) )
assert(goRest(RImpl()) == 5)
```

```hir
;; hir -O0 fn=goRest
fn goRest (r:obj) -> int {pure unique}
  (call-iface var(r).sm (record-new P 2:int) 1:int 2:int)
```

```hir
;; hir -O1 fn=goRest
fn goRest (r:obj) -> int {pure unique}
  (call-iface var(r).sm (record-new P 2:int) 1:int 2:int)
```

```hir
;; hir -O2 fn=goRest
fn goRest (r:obj) -> int {pure unique}
  (call-iface var(r).sm (record-new P 2:int) 1:int 2:int)
```

## Unboxed companion: non-simple receiver and later prefix flattening

```babble
def P = record (a: int)
def D = interface ( def mix: fn (P, P): int )
def A = class () implements D ( def mix = fn (p: P, q: P): int -> ( p.a + q.a ) )
def B = class () implements D ( def mix = fn (p: P, q: P): int -> ( p.a * q.a ) )
def flatMix = fn (f: bool, x: int): int -> ( (if f then (A()) else (B())).mix(P(2), (def k = x + 3; P(k))) )
assert(flatMix(true, 1) + flatMix(false, 0) == 12)
```

```hir
;; hir -O0 fn=flatMix
fn flatMix (f:bool, x:int) -> int {nothrow unique}
  (call (select (if var(f) (block (direct-new A)) (block (direct-new B))).mix) (record-new P 2:int) (block
      (def k (+:int var(x) 3:int))
      (record-new P var(k))))
```

```hir
;; hir -O1 fn=flatMix
fn flatMix (f:bool, x:int) -> int {nothrow unique}
  (call (select (if var(f) (direct-new A) (direct-new B)).mix) (record-new P 2:int) (block
      (def k (+:int var(x) 3:int))
      (record-new P var(k))))
```

```hir
;; hir -O2 fn=flatMix
fn flatMix (f:bool, x:int) -> int {nothrow unique}
  (call (select (if var(f) (direct-new A) (direct-new B)).mix) (record-new P 2:int) (block
      (def k (+:int var(x) 3:int))
      (record-new P var(k))))
```

## Unboxed companion: interface default inheritance and SAM parameter

```babble
def P = record (a: int, b: int)
def BI = interface ( def run = fn (p: P): int -> ( p.a + p.b ) )
def SI = interface extends BI ( def cb: fn (P, fn (int): int): int )
def S = class () implements SI ( def cb = fn (p: P, f: fn (int): int): int -> ( f(p.a) ) )
def goSub = fn (si: SI): int -> ( si.run(P(1, 2)) + si.cb(P(3, 4), fn (x: int): int -> (x + 1)) )
assert(goSub(S()) == 7)
```

```hir
;; hir -O0 fn=goSub
fn goSub (si:obj) -> int {pure unique}
  (+:int (call-iface var(si).run (record-new P 1:int 2:int)) (call-iface var(si).cb (record-new P 3:int 4:int) (fn-ref <anon#0>)))
```

```hir
;; hir -O1 fn=goSub
fn goSub (si:obj) -> int {pure unique}
  (+:int (call-iface var(si).run$u0 1:int 2:int) (call-method var(si).cb$u0 3:int 4:int (fn-ref <anon#0>)))
```

```hir
;; hir -O2 fn=goSub
fn goSub (si:obj) -> int {pure unique}
  (+:int (call-iface var(si).run$u0 1:int 2:int) (call-method var(si).cb$u0 3:int 4:int (fn-ref <anon#0>)))
```

## Unboxed companion bailout: secondary constructor and named reorder call

```babble
# skip interpreter-lean: unsupported: 'record', 'interface', and module imports
def P = record (a: int, b: int) ( init (v: int) -> (this(v, v)) )
def CI = interface ( def r: fn (p: P, k: int): int )
def C1 = class () implements CI ( def r = fn (p: P, k: int): int -> (p.a + k) )
def C2 = class () implements CI ( def r = fn (p: P, k: int): int -> (p.a * k) )
def goOrd = fn (c: CI): int -> (c.r(P(4), 3) + c.r(k: 3, p: P(b: 2, a: 1)))
assert(goOrd(C1()) + goOrd(C2()) == 26)
```

```hir
;; hir -O0 fn=goOrd
fn goOrd (c:obj) -> int {pure unique}
  (+:int (call-iface var(c).r (record-new P#1 4:int) 3:int) (call-iface var(c).r 3:int (record-new P 2:int 1:int)))
```

```hir
;; hir -O1 fn=goOrd
fn goOrd (c:obj) -> int {pure unique}
  (+:int (call-iface var(c).r (record-new P#1 4:int) 3:int) (call-iface var(c).r 3:int (record-new P 2:int 1:int)))
```

```hir
;; hir -O2 fn=goOrd
fn goOrd (c:obj) -> int {pure unique}
  (+:int (call-iface var(c).r (record-new P#1 4:int) 3:int) (call-iface var(c).r 3:int (record-new P 2:int 1:int)))
```

## Unboxed companion bailout: external record layout

```babble
# skip interpreter-lean: unsupported: 'record', 'interface', and module imports
def ex = import("unbox_ext_pair.ba")
def XI = interface ( def m: fn (ex.Pair): int )
def A = class () implements XI ( def m = fn (p: ex.Pair): int -> ( p.a ) )
def B = class () implements XI ( def m = fn (p: ex.Pair): int -> ( p.b ) )
def goExt = fn (f: bool): int -> (
    def x: XI = if f then (A()) else (B()); x.m(ex.Pair(2, 3))
)
assert(goExt(true) + goExt(false) == 5)
```

```hir
;; hir -O0 fn=goExt
fn goExt (f:bool) -> int {pure unique}
  (def x (if var(f) (block (direct-new A)) (block (direct-new B))))
  (call-iface var(x).m (record-new Pair 2:int 3:int))
```

```hir
;; hir -O1 fn=goExt
fn goExt (f:bool) -> int {pure unique}
  (def x (if var(f) (direct-new A) (direct-new B)))
  (call-iface var(x).m$u0 2:int 3:int)
```

```hir
;; hir -O2 fn=goExt
fn goExt (f:bool) -> int {pure unique}
  (def x (if var(f) (direct-new A) (direct-new B)))
  (call-iface var(x).m$u0 2:int 3:int)
```

## Unboxed companion: move or freeze peel and widened later prefix

```babble
# skip interpreter-lean: unsupported: 'record', 'interface', and module imports
def PL = record (a: long)
def DL = interface ( def m: fn (PL, PL): long )
def A = class () implements DL ( def m = fn (p: PL, q: PL): long -> ( p.a + q.a ) )
def B = class () implements DL ( def m = fn (p: PL, q: PL): long -> ( p.a * q.a ) )
def goWide = fn (d: DL?, k: int): long -> (
    if d == null then (0L) else (d.m(PL(1), (def m = long(k); PL(m))))
)
assert(goWide(A(), 4) == 5L)
```

```hir
;; hir -O0 fn=goWide
fn goWide (d:obj, k:int) -> long {pure unique}
  (if (==:bool var(d) null) (block 0:long) (block (call-iface (narrow.nonnull var(d)).m (record-new PL 1:long) (block
          (def m (proven-convert[long] var(k)))
          (record-new PL var(m))))))
```

```hir
;; hir -O1 fn=goWide
fn goWide (d:obj, k:int) -> long {pure unique}
  (if (==:bool var(d) null)
    0:long
    (block
      (def $u0_recv (narrow.nonnull var(d)))
      (def m (proven-convert[long] var(k)))
      (call-iface var($u0_recv).m$u0 1:long var(m))))
```

```hir
;; hir -O2 fn=goWide
fn goWide (d:obj, k:int) -> long {pure unique}
  (if (==:bool var(d) null)
    0:long
    (block
      (def $u0_recv (narrow.nonnull var(d)))
      (def m (proven-convert[long] var(k)))
      (call-iface var($u0_recv).m$u0 1:long var(m))))
```

## Unboxed companion bailout: argument reassigned in later argument

```babble
# skip interpreter-lean: unsupported: 'record', 'interface', and module imports
def P = record (a: int, b: int)
def RI = interface ( def mix: fn (P, P): int )
def R1 = class () implements RI ( def mix = fn (p: P, q: P): int -> ( p.a + q.b ) )
def R2 = class () implements RI ( def mix = fn (p: P, q: P): int -> ( p.b * q.a ) )
def goMutArg = fn (c: RI): int -> ( var p = P(1, 2); c.mix(p, (p = P(3, 4); freeze(p))) )
assert(goMutArg(R1()) + goMutArg(R2()) == 11)
```

```hir
;; hir -O0 fn=goMutArg
fn goMutArg (c:obj) -> int {pure unique}
  (def p (record-new P 1:int 2:int))
  (call-iface var(c).mix var(p) (block
      (set p (record-new P 3:int 4:int))
      (freeze var(p))))
```

```hir
;; hir -O1 fn=goMutArg
fn goMutArg (c:obj) -> int {pure unique}
  (def p (record-new P 1:int 2:int))
  (call-iface var(c).mix var(p) (block
      (set p (record-new P 3:int 4:int))
      (freeze var(p))))
```

```hir
;; hir -O2 fn=goMutArg
fn goMutArg (c:obj) -> int {pure unique}
  (def p (record-new P 1:int 2:int))
  (call-iface var(c).mix var(p) (block
      (set p (record-new P 3:int 4:int))
      (freeze var(p))))
```

## Unboxed companion bailout: conflicting dual interface signatures

```babble
# skip interpreter-lean: unsupported: 'record', 'interface', and module imports
# skip wasm: overload across dual interfaces hits WasmGC illegal cast
def P = record (a: int); def Q = record (a: int, b: int)
def IA = interface ( def m: fn (P): int )
def IB = interface ( def m: fn (Q): int )
def Dual = class () implements IA, IB (
    def m = overload (fn (p: P): int -> (p.a), fn (q: Q): int -> (q.a + q.b))
)
def goDual = fn (a: IA, b: IB): int -> ( a.m(P(2)) + b.m(Q(3, 4)) )
assert(goDual(Dual(), Dual()) == 9)
```

```hir
;; hir -O0 fn=goDual
fn goDual (a:obj, b:obj) -> int {pure unique}
  (+:int (call-iface var(a).m (record-new P 2:int)) (call-iface var(b).m (record-new Q 3:int 4:int)))
```

```hir
;; hir -O1 fn=goDual
fn goDual (a:obj, b:obj) -> int {pure unique}
  (+:int (call-iface var(a).m$u0 2:int) (call-iface var(b).m$u0 3:int 4:int))
```

```hir
;; hir -O2 fn=goDual
fn goDual (a:obj, b:obj) -> int {pure unique}
  (+:int (call-iface var(a).m$u0 2:int) (call-iface var(b).m$u0 3:int 4:int))
```

## Unboxed companion bailout: widened field arg and captured var

```babble
# skip interpreter-lean: unsupported: 'record', 'interface', and module imports
def P = record (a: int, b: int)
def CI = interface ( def f: fn (P): int )
def C1 = class () implements CI ( def f = fn (p: P): int -> (p.a) )
def C2 = class () implements CI ( def f = fn (p: P): int -> (p.b) )
def goCapW = fn (x: CI, k: byte): int -> (
    def c = P(int(k), 2); def _ = fn (): int -> (c.b)
    x.f(P(int(k), 3)) + x.f(c)
)
assert(goCapW(C1(), byte(4)) + C2().f(P(1, 5)) == 13)
```

```hir
;; hir -O0 fn=goCapW
fn goCapW (x:obj, k:byte) -> int {pure unique}
  (def c (record-new P (proven-convert[int] var(k)) 2:int))
  (def _ (fn-ref _))
  (+:int (call-iface var(x).f (record-new P (proven-convert[int] var(k)) 3:int)) (call-iface var(x).f var(c)))
```

```hir
;; hir -O1 fn=goCapW
fn goCapW (x:obj, k:byte) -> int {pure unique}
  (def c (record-new P (proven-convert[int] var(k)) 2:int))
  (+:int (call-iface var(x).f$u0 (proven-convert[int] var(k)) 3:int) (call-iface var(x).f var(c)))
```

```hir
;; hir -O2 fn=goCapW
fn goCapW (x:obj, k:byte) -> int {pure unique}
  (block
    (def $cse0 (proven-convert[int] var(k)))
    (def c (record-new P var($cse0) 2:int))
    (+:int (call-iface var(x).f$u0 var($cse0) 3:int) (call-iface var(x).f var(c))))
```

## Unboxed companion bailout: checked cast argument

```babble
# skip interpreter-lean: unsupported: 'record', 'interface', and module imports
def P = record (a: int, b: int)
def CI = interface ( def f: fn (P): int )
def C1 = class () implements CI ( def f = fn (p: P): int -> (p.a) )
def C2 = class () implements CI ( def f = fn (p: P): int -> (p.b) )
def goCast = fn (x: CI, a: any): int -> ( x.f(a as P) )
assert(goCast(C1(), P(1, 5)) + goCast(C2(), P(1, 5)) == 6)
```

```hir
;; hir -O0 fn=goCast
fn goCast (x:obj, a:obj) -> int {pure unique}
  (call-iface var(x).f (as var(a) babble|P))
```

```hir
;; hir -O1 fn=goCast
fn goCast (x:obj, a:obj) -> int {pure unique}
  (call-iface var(x).f (as var(a) babble|P))
```

```hir
;; hir -O2 fn=goCast
fn goCast (x:obj, a:obj) -> int {pure unique}
  (call-iface var(x).f (as var(a) babble|P))
```

## Unboxed companion bailout: this receiver prefix and widening before later prefix

```babble
# skip interpreter-lean: unsupported: 'record', 'interface', and module imports
def WP = record (a: int, b: long)
def WI = interface ( def mix: fn (WP, int): long )
def WC = class () implements WI (
    def mix = fn (p: WP, k: int): long -> ( p.b + long(p.a + k) )
    def runSelf = fn (x: int): long -> ( this.mix(WP(1, x), (def z = x + 1; z)) )
)
def goSelf = fn (w: WC, wi: WI): long -> ( w.runSelf(3) + wi.mix(WP(1, 2), (def t = 4; t)) )
assert(goSelf(WC(), WC()) == 15L)
```

```hir
;; hir -O0 fn=goSelf
fn goSelf (w:obj, wi:obj) -> long {pure unique}
  (+:long (call-method var(w).runSelf 3:int) (call-iface var(wi).mix (record-new WP 1:int 2:long) (block
        (def t 4:int)
        var(t))))
```

```hir
;; hir -O1 fn=goSelf
fn goSelf (w:obj, wi:obj) -> long {pure unique}
  (+:long (block
      (block
        (def $sr_p_0 1:int)
        (def $sr_p_1 3:long))
      (+:long var($sr_p_1) (proven-convert[long] (+:int var($sr_p_0) 4:int)))) (call-iface var(wi).mix$u0 1:int 2:long 4:int))
```

```hir
;; hir -O2 fn=goSelf
fn goSelf (w:obj, wi:obj) -> long {pure unique}
  (+:long (block
      (block (def $sr_p_1 3:long))
      8:long) (call-iface var(wi).mix$u0 1:int 2:long 4:int))
```
