# Generalized `_` discard bindings: evaluation order, widening, ownership, and parity

References: `BIP066-I4`, `BIP032` (multi-backend & `babblebabble` soundness parity), `PatternScopes`, `BlockScopes`, `Resolver`, `ArgumentBinder`, `HirBuilder`, `Interpreter`.

```babble
# babble preamble
var log = ""
def step = fn io (tag: string, v: int): int -> (
    log = log + tag + ";"
    v
)
```

## Multiple `def _ = ...` bindings in one scope evaluate side effects in order without colliding

```babble
log = ""
def _ = step("a", 1)
def _ = step("b", 2)
def res = (
    def _ = step("c", 3)
    def _ = step("d", 4)
    10
)
assert(res == 10 and log == "a;b;c;d;")
```

## Typed `def _: Type` enforces widening and runtime type/range semantics

```babble
log = ""
def _: double = step("w", 7)
def _: string? = if step("n", 1) > 0 then ("ok") else (null)
assert(log == "w;n;")
```

## Repeated `_` function parameters and default values evaluate in left-to-right order

```babble
# skip verifier-lean: outside the fragment: default arguments that name other variables
log = ""
def f = fn io (_: int = step("d1", 10), x: int = step("dx", 20), _: int = step("d2", 30)): int -> (
    step("body", x)
)
assert(f() == 20 and log == "d1;dx;d2;body;")
log = ""
assert(f(step("a1", 1), step("ax", 2), step("a2", 3)) == 2 and log == "a1;ax;a2;body;")
```

## Primary class constructor and secondary `init` with multiple `_` parameters

```babble
# skip interpreter-lean: unsupported: explicit init constructors
log = ""
def Pair = class (_: int, def kept: int, _: string) (
    init io (_: string, v: int, _: string) -> (
        this(step("c1", 0), v + 1, "s")
        def _ = step("c2", 0)
    )
)
def p1 = Pair(step("p1", 1), step("p2", 5), "x")
def p2 = Pair("a", 8, "b")
assert(p1.kept == 5 and p2.kept == 9 and log == "p1;p2;c1;c2;")
```

## `def _ = move(u)` consumes unique ownership and prevents use-after-move

```babble
# skip interpreter-lean: expects a front-end error
def Box = class (var x: int)
def u: mut unique Box = Box(1)
def _ = move(u)
println(u.x)
```

```diagnostic
error[E0305]: Use of moved variable u
  --> <input>:9:9
   |
 9 | println(u.x)
   |         ^
```

## Typed `catch _: SpecificEx` filters exception types without catching sibling exceptions

```babble
# skip interpreter-lean: stuck: Type error: cannot throw object
def ExA = record (m: string)
def ExB = record (m: string)
def run = fn (which: int): string -> (
    try (
        try (
            if which == 1 then (throw ExA("a")) else (throw ExB("b"))
        ) catch _: ExA ("caught-A")
    ) catch _: ExB ("caught-B")
)
assert(run(1) == "caught-A" and run(2) == "caught-B")
```

## Nested `for _ in ...` loops with `continue` and `break` preserve iteration counts

```babble
var hits = 0
for _ in 0..<3 do (
    var inner = 0
    for _ in 0..<4 do (
        inner += 1
        if inner == 2 then (continue)
        if inner == 4 then (break)
        hits += 1
    )
)
assert(hits == 6)
```

## Destructuring `match` with repeated `def _` across records, tuples, spreads, and `else def _`

```babble
# skip interpreter-lean: unsupported: 'match'
def R = record (a: int, b: int, c: int)
def chk = fn (v: R | tuple of (int, int, int) | string): int -> (
    match v
    case is R(def _, def m, def _) if m > 0 then (m * 10)
    case is tuple(def _, def s, ...def _) then (s + 100)
    else def _ (-1)
)
assert(chk(R(1, 4, 9)) == 40 and chk(R(1, -2, 9)) == -1)
assert(chk(tuple(7, 8, 9)) == 108 and chk("x") == -1)
```
