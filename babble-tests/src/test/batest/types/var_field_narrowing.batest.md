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

## Tier 2: var field narrowing survives pure calls on core Java receivers (BIP100-D2)

```babble
# skip interpreter-lean: unsupported: 'map'
def Cell = class (var cap: string?)
def go = fn (cells: map of (string, mut Cell)): map of (string, string) -> (
    def out = map of (string, string) ()
    for ent in cells.entrySet() do (
        def c = ent.getValue()
        if c.cap != null then (out.put(ent.getKey(), c.cap))
    )
    out
)
def cells = map of (string, mut Cell) ()
cells.put("a", Cell("x"))
assert(go(cells).get("a") == "x")
```

## Tier 2: var field narrowing survives string and lookup calls (BIP100-D2)

```babble
# skip interpreter-lean: unsupported: 'map'
def Cell = class (var cap: string?)
def j = fn (a: int?, b: string): string -> ("" + a + b)
def f = fn (c: Cell, s: string, m: map of (string, int), xs: list of int): string -> (
    if c.cap != null then (
        j(s.length(), c.cap) + j(m.get(s), c.cap) + j(xs.size(), c.cap)
    ) else ("")
)
def m = map of (string, int) ()
m.put("k", 1)
assert(f(Cell("!"), "k", m, list(1, 2)) == "1!1!2!")
```

## Soundness: a Java call that takes a closure evicts Tier-2 narrowing

```babble
# skip babblebabble: static type error
# skip interpreter-lean: static type error
def Cell = class (var cap: string?)
def bad = fn io (c: mut Cell, xs: mut list of int): int -> (
    if c.cap != null then (
        xs.removeIf(fn io (x: int) -> (
            c.cap = null
            false
        ))
        c.cap.length()
    ) else (0)
)
```

```diagnostic
error[E0212]: Not a scope: c.cap
  --> <input>:8:9
   |
 8 |         c.cap.length()
   |         ^^^^^^^^^^^^
```

## Soundness: a mutating Java call evicts Tier-2 narrowing

```babble
# skip babblebabble: static type error
# skip interpreter-lean: static type error
def Cell = class (var cap: string?)
def bad = fn (c: mut Cell, cells: mut list of mut Cell): int -> (
    if c.cap != null then (
        cells.clear()
        c.cap.length()
    ) else (0)
)
```

```diagnostic
error[E0212]: Not a scope: c.cap
  --> <input>:5:9
   |
 5 |         c.cap.length()
   |         ^^^^^^^^^^^^
```
