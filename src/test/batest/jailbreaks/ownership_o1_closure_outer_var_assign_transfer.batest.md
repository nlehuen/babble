# Jailbreak: ownership O1 outer var assignment inside closures bypasses checkTransfer

<!-- Surface: ownership (O1) | Severity: S2 (borrowed->shared, mut unique->shared, and const shared->mut shared bypasses in closures) | Repro: POST /crib?modes=all&fresh=true -->

In `CoreEffectAnalyzer.evalVarAssign`, both the frame-local closure outer-`var` path
(`recordFrameOuterVarAssign`) and the escaping closure outer-`var` path return after recording heap
escapes without calling `checkTransfer(rhsCap, bindingCap(decl))`. Closures can therefore store
`borrowed` into `shared`, `mut unique` into `shared` without `freeze`, and `const shared` into
`mut shared`.

```babble
;; babble preamble
def Box = class (var v: int) ()
```

## Frame-local closure must reject storing borrowed into shared outer var

```babble
def f = fn (b: borrowed Box): shared Box -> (
    var s: shared Box = freeze(Box(0))
    def cl = fn () -> (s = b)
    cl()
    s
)
def m = Box(1)
def escaped = f(m)
m.v = 99
assert(escaped.v == 1)
```

```error
# error regex
.*(Cannot transfer|Borrowed|escapes).*
```

## Frame-local closure must reject storing mut unique into shared outer var without freeze

```babble
def f = fn (): shared Box -> (
    var s: shared Box = freeze(Box(0))
    def m = Box(1)
    def cl = fn () -> (s = m)
    cl()
    m.v = 99
    s
)
assert(f().v == 1)
```

```error
# error regex
.*(Cannot transfer|freeze).*
```

## Frame-local closure must reject storing const shared into mut shared outer var

```babble
def f = fn (cs: shared Box): mut shared Box -> (
    var ms: mut shared Box = Box(0)
    def cl = fn () -> (ms = cs)
    cl()
    ms
)
def cs = freeze(Box(1))
def ms = f(cs)
ms.v = 42
assert(cs.v == 1)
```

```error
# error regex
.*Cannot transfer const shared to mut shared.*
```

## Escaping closure must reject storing const shared into mut shared outer var

```babble
def makeWriter = fn (cs: shared Box): fn io (): mut shared Box -> (
    var ms: mut shared Box = Box(0)
    def cl = fn io (): mut shared Box -> (ms = cs; ms)
    cl
)
def cs = freeze(Box(1))
def ms = makeWriter(cs)()
ms.v = 77
assert(cs.v == 1)
```

```error
# error regex
.*Cannot transfer const shared to mut shared.*
```
