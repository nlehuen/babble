# Sound flow-narrowing on var fields (BIP099-D5)

## Tier 1: var field narrowed through const shared receiver survives calls and loops

```babble
# skip interpreter-lean: stuck: No such name: freeze
def Node = class (var label: string?)
def ping = fn io (x: int): int -> (x + 1)

def readLabel = fn io (n: shared Node): int -> (
    if n.label != null then (
        def _ = ping(n.label.length())
        var sum = 0
        for _ in 0..<2 do (sum += n.label.length())
        sum
    ) else (0)
)

def n: shared Node = freeze(Node("hello"))
assert(readLabel(n) == 10)
```

## Tier 2: var field narrowed through const borrowed receiver in pure reads and single call

```babble
# skip verifier-lean: outside the fragment: comparison with null
def Expr = record (span: int)
def Bind = class (var expr: Expr?)
def spanOf = fn (e: Expr): int -> (e.span)

def evalBind = fn (b: Bind): int -> (
    if b.expr != null then (
        def s1 = b.expr.span
        def s2 = spanOf(b.expr)
        s1 + s2 + b.expr.span
    ) else (-1)
)

def b = Bind(Expr(7))
assert(evalBind(b) == 21)
b.expr = null
assert(evalBind(b) == -1)
```

## Soundness: aliased field write evicts Tier-2 var field narrowing

```babble
# skip babblebabble: static type error
# skip interpreter-lean: static type error
def Box = class (var s: string?)

def bad = fn (a: Box, b: mut Box): int -> (
    if a.s != null then (
        b.s = null
        a.s.length()
    ) else (0)
)
```

```diagnostic
error[E0212]: Not a scope: a.s
  --> <input>:6:9
   |
 6 |         a.s.length()
   |         ^^^^^^^^^^
```

## Soundness: mutating call evicts Tier-2 var field narrowing

```babble
# skip babblebabble: static type error
# skip interpreter-lean: static type error
def Box = class (var s: string?)
def clear = fn (b: mut Box): void -> (b.s = null)

def bad = fn (a: Box, b: mut Box): int -> (
    if a.s != null then (
        clear(b)
        a.s.length()
    ) else (0)
)
```

```diagnostic
error[E0212]: Not a scope: a.s
  --> <input>:7:9
   |
 7 |         a.s.length()
   |         ^^^^^^^^^^
```

## Soundness: nested closure evicts outer Tier-2 var field narrowing

```babble
# skip babblebabble: static type error
# skip interpreter-lean: static type error
def Box = class (var s: string?)

def bad = fn (a: Box): fn volatile (): int -> (
    if a.s != null then (
        fn volatile (): int -> (a.s.length())
    ) else (
        fn volatile (): int -> (0)
    )
)
```

```diagnostic
error[E0212]: Not a scope: a.s
  --> <input>:5:33
   |
 5 |         fn volatile (): int -> (a.s.length())
   |                                 ^^^^^^^^^^
```
