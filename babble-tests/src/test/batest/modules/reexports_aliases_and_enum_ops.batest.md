# Module re-exports, local alias chains, interface statics, and dynamic enum receivers

Covers `HirDeclLowerer.collectOwnExportedFunctions` (transitive imports, re-exports, local alias chains, interface static blocks) and `HirEmitter` enum ops on non-pure receivers at `-O0`.

```babble
;; babble module=reexp_base.ba
export def E = enum (def A; def B)
export def EVal = enum of int (def X = 10; def Y = 20)
export def add1 = fn (x: int): int -> (x + 1)
export def ov = overload (fn (x: int): int -> (x * 2), fn (s: string): int -> (s.length()))
export def IStat = interface (
    def id: fn (): int
) static (
    def s = fn (x: int): int -> (x + 10)
    def sov = overload (fn (x: int): int -> (x + 1), fn (s: string): int -> (s.length()))
)
```

```babble
;; babble module=reexp_mid.ba
def base = import("reexp_base.ba")
def _ = 1
def loc = fn (x: int): int -> (x + 3)
def loc1 = loc
export def aliasFn = loc1
def lov = overload (fn (x: int): int -> (x + 4), fn (s: string): int -> (s.length()))
def lov1 = lov
export def aliasOv = lov1
export def reAdd1 = base.add1
export def reOv = base.ov
export def reE = base.E
export def reEVal = base.EVal
export def reI = base.IStat
```

```skip
interpreter-lean: virtual modules; unsupported: 'overload'
```

## Transitive re-exports, local alias chains, and interface static overloads

```babble
def mid = import("reexp_mid.ba")
assert(mid.aliasFn(2) == 5 and mid.aliasOv(2) == 6 and mid.aliasOv("hi") == 2)
assert(mid.reAdd1(4) == 5 and mid.reOv(3) == 6 and mid.reOv("abc") == 3)
assert(mid.reI.s(5) == 15 and mid.reI.sov(5) == 6 and mid.reI.sov("ok") == 2)
```

## Dynamic enum receivers for values, valueOf, and fromValue plus imported enum range

```babble
def base = import("reexp_base.ba")
def mid = import("reexp_mid.ba")
def getE = fn (): any -> (base.E)
def getEVal = fn (): any -> (base.EVal)
def r = base.E.A..base.E.B
assert(base.E.values().size() == 2 and base.E.valueOf("B") == base.E.B)
assert(mid.reE.values().size() == 2 and mid.reEVal.fromValue(20) == base.EVal.Y)
assert(base.E.A in r and base.E.B in r)
```

## Class static overload capturing local variable and non-function static member

```babble
def mk = fn (k: int): int -> (
    def C = class () () static (
        def tag = 7
        def ov = overload (fn (x: int): int -> (x + k), fn (s: string): int -> (s.length() + k))
    )
    C.tag + C.ov(3) + C.ov("ab")
)
assert(mk(4) == 20)
```
