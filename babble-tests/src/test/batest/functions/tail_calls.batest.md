# Self tail calls run in constant stack space, each call a fresh activation, and code that

never ends and cannot throw must say so with forever.
References: BIP024 (D1 self calls only, D3 tail position, D5 fresh activations,
D7 recursion without a base case, D8 loops without an exit, D9 forever),
analysis.TailCalls, Function.invoke (interpreter), HirEmitter.emitSelfTailCall.
Deep enough to overflow the stack in every mode without the optimization.

```babble
# babble preamble
def deep = 1000000
```

## The default value is evaluated again for each activation: the last one has n == 0.

```babble
# skip verifier-lean: outside the fragment: default arguments
def f = fn (n: int, seen: int = n * 10): int -> (if n == 0 then (seen) else (recurse(n - 1)))
assert(f(deep) == 0)
assert(f(0, 7) == 7)
```

## Case 2

```babble
# skip verifier-lean: outside the fragment: named arguments
def sum = fn (n: int, acc: int): int -> (if n == 0 then (acc) else (sum(acc: acc + 1, n: n - 1)))
assert(sum(deep, 0) == deep)
```

## Each activation has its own def: the closure keeps the one of the activation that made it.

```babble
def f = fn (n: int, prev: fn (): int): int -> (
    def mine = n
    if n == 0 then (prev()) else (recurse(n - 1, fn (): int -> (mine)))
)
assert(f(3, fn (): int -> (99)) == 1)
```

## Case 4

```babble
def o = (class () (
    def down = fn (n: int): int -> (if n == 0 then (42) else (this.down(n - 1)))
))()
assert(o.down(deep) == 42)
```

## An error in an optimized loop reports the activation that failed.

```babble
# skip verifier-lean: outside the fragment: assert with a computed message
def f = fn (n: int): int -> (
    assert(n > 0, "reached " + n)
    recurse(n - 1)
)
f(deep)
```

```error
reached 0
```

## Mutual recursion is not optimized (D1).

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip verifier-lean: Babble Core overflows its stack
def isEven = fn (n: int): bool -> (if n == 0 then (true) else (isOdd(n - 1)))
def isOdd = fn (n: int): bool -> (if n == 0 then (false) else (isEven(n - 1)))
isEven(deep)
```

```error
Stack overflow
```

## Error: Recursion without a base case: f. If this is intended, wrap the expr...

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def f = fn (n: int): int -> (if n > 0 then (recurse(n + 1)) else (f(1)))
```

```diagnostic
error[E0308]: Recursion without a base case: f. If this is intended, wrap the expression with forever (...)
  --> <input>:2:30
   |
 2 | def f = fn (n: int): int -> (if n > 0 then (recurse(n + 1)) else (f(1)))
   |                              ^
```

## Case 8

```babble
def f = fn (n: int): int -> (if n > 0 then (recurse(n + 1)) else (forever (f(1))))
def g = fn (n: int): int -> (forever (recurse(n + 1)))
```

## continue does not leave the loop, and break only leaves the inner one.

```babble
# skip interpreter-lean: expects a front-end error
var x = 0
while true do (
    x += 1
    while true do (break)
    continue
)
```

```diagnostic
error[E0308]: Loop without an exit: while true. If this is intended, wrap the expression with forever (...)
  --> <input>:3:1
   |
 3 | while true do (
   | ^
```

## forever is the expression itself.

```babble
def v = forever (1 + 2)
assert(v == 3)
```

## forever binds tighter than any operator around it (BIP048-D10).

```babble
def v = forever (1 + 2) * 2
assert(v == 6)
```

## forever requires a parenthesized block (BIP048-D10).

```babble
# skip interpreter-lean: expects a front-end error
def g = fn (n: int): int -> (forever recurse(n + 1))
```

```diagnostic
error[E0010]: Syntax error: unexpected 'recurse'
  --> <input>:2:38
   |
 2 | def g = fn (n: int): int -> (forever recurse(n + 1))
   |                                      ^^^^^^^ expected '('
```

## More than 8 parameters, reordered by name: the arguments go through an array.

```babble
# skip verifier-lean: outside the fragment: named arguments
def many = fn (n: int, a: int, b: int, c: int, d: int, e: int, f: int, g: int, h: int): int -> (
    if n == 0 then (a + h) else (recurse(h: h, g: g, f: f, e: e, d: d, c: c, b: b, a: a, n: n - 1))
)
assert(many(deep, 1, 2, 3, 4, 5, 6, 7, 8) == 9)
```

## An omitted optional parameter of an unboxed signature: its mask is passed again, so the

```babble
# skip verifier-lean: outside the fragment: default arguments
# tail call takes the default step of 1 even after a first call with 3.
def f = fn (n: int, step: int = 1): int -> (if n <= 0 then (n) else (recurse(n - step)))
assert(f(deep) == 0)
assert(f(deep, 3) == 0)
assert(f(2, 3) == -1)
```

## forever may sit on a returned value, an else if branch, or a loop in parentheses.

```babble
def a = fn (n: int): int -> (if n > 0 then (return forever (recurse(n - 1))) else (a(1)))
def b = fn (n: int): int -> (if n > 0 then (b(n)) else if n < 0 then (forever (b(n))) else (b(1)))
def c = fn (): int -> (
    var i = 0
    forever (while (true) do (i += 1))
    i
)
```

## An interface method may be overridden: its call to itself is neither optimized nor reported.

```babble
def I = interface (
    def m = fn (n: int): int -> (this.m(n + 1))
)
```

## Class method self tail call via this and call to sibling method

```babble
def C = class () (
    def other = fn (n: int): int -> ( n + 1 )
    def down = fn (n: int): int -> (
        if n == 0 then ( this.other(41) ) else ( this.down(n - 1) )
    )
)
assert(C().down(deep) == 42)
```

## Closure inside a class method calling this.m is not a self tail call

```babble
def C = class () (
    def f = fn (n: int): int -> (
        def g = fn (): int -> ( if n == 0 then ( 1 ) else ( this.f(n - 1) ) )
        g()
    )
)
assert(C().f(5) == 1)
```

## Early return with non-recursive value provides a base case

```babble
def f = fn (n: int): int -> (
    if n == 0 then ( return 7 )
    recurse(n - 1)
)
assert(f(deep) == 7)
```

## Early return that also self-recurses still lacks a base case

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def f = fn (n: int): int -> (
    if n == 0 then ( return recurse(1) )
    recurse(n + 1)
)
```

```diagnostic
error[E0308]: Recursion without a base case: f. If this is intended, wrap the expression with forever (...)
  --> <input>:4:5
   |
 4 |     recurse(n + 1)
   |     ^
```

## Early return wrapped in forever acknowledges endless recursion

```babble
# skip interpreter-lean: stuck: No such name: same
def f = fn (n: int): int -> (
    if n == 0 then ( return forever (recurse(1)) )
    recurse(n + 1)
)
assert(not same(f, null))
```

## forever inside a parenthesized block and in the then branch acknowledges recursion

```babble
# skip interpreter-lean: stuck: No such name: same
def a = fn (n: int): int -> ( ( forever (recurse(n + 1)) ) )
def b = fn (n: int): int -> ( if n > 0 then ( forever (recurse(n + 1)) ) else ( recurse(n - 1) ) )
assert(not same(a, null) and not same(b, null))
```

## Nested function, class, object, and interface returns do not count as base cases

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def f = fn (n: int): int -> (
    def h = fn (): int -> ( return 1 )
    def C = class () ( def m = fn (): int -> ( return 1 ) )
    def o = (class () ( def m = fn (): int -> ( return 1 ) ))()
    def I = interface ( def m = fn (): int -> ( return 1 ) )
    recurse(n + 1)
)
```

```diagnostic
error[E0308]: Recursion without a base case: f. If this is intended, wrap the expression with forever (...)
  --> <input>:7:5
   |
 7 |     recurse(n + 1)
   |     ^
```

## Empty block or if without else does not trigger endless recursion error

```babble
# skip verifier-lean: outside the fragment: comparison with null
def f = fn (n: int): any? -> ( if n > 0 then ( recurse(n - 1) ) )
def g = fn (n: int): any? -> ( if n > 0 then ( () ) else ( recurse(n - 1) ) )
assert(f(3) == null and g(1) == null)
```

## while true containing a return exits cleanly

```babble
def f = fn (): int -> (
    while true do ( return 9 )
    0
)
assert(f() == 9)
```

## while true with break only inside an inner for loop or return inside nested fn has no exit

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def f = fn () -> (
    while true do (
        def h = fn (): int -> ( return 1 )
        for x in array.of(1, 2) do ( break )
    )
)
```

```diagnostic
error[E0308]: Loop without an exit: while true. If this is intended, wrap the expression with forever (...)
  --> <input>:3:5
   |
 3 |     while true do (
   |     ^
```

## forever around multi-expression block does not acknowledge inner while true

```babble
# skip interpreter-lean: expects a front-end error
var i = 0
forever ( i += 1; while true do ( i += 1 ) )
```

```diagnostic
error[E0308]: Loop without an exit: while true. If this is intended, wrap the expression with forever (...)
  --> <input>:3:19
   |
 3 | forever ( i += 1; while true do ( i += 1 ) )
   |                   ^
```

## Self tail call in catch without finally runs in constant stack space

```babble
def f = fn (n: int): int -> (
    if n == 0 then ( 0 )
    else (
        try ( throw exception("next") )
        catch _ ( recurse(n - 1) )
    )
)
assert(f(20000) == 0)
```

## Self call in catch with finally is not tail-optimized

```babble
var ticks = 0
def f = fn io (n: int): int -> (
    if n == 0 then ( 0 )
    else (
        try ( throw exception("next") )
        catch _ ( recurse(n - 1) )
        finally ( ticks += 1 )
    )
)
assert(f(5) == 0 and ticks == 5)
```

## Variadic and spread self-calls bypass static tail-call binding

```babble
# skip interpreter-lean: unsupported: variadic parameters
def vr = fn (n: int, xs: int...): int -> ( if n == 0 then ( var c = 0; for _ in xs do ( c += 1 ); c ) else ( recurse(n - 1, 1) ) )
def sp = fn (n: int, xs: list of int): int -> ( if n == 0 then ( xs.size() ) else ( sp(n - 1, ...list(1, 2, 3)) ) )
assert(vr(3, 1) == 1 and sp(3, list(1)) == 3)
```

## Return self tail call inside while true loop

```babble
# skip verifier-lean: Featherweight out of fuel
def firstOver = fn (n: int, limit: int): int -> (
    while true do (
        if n > limit then ( return n )
        return recurse(n + 1, limit)
    )
    0
)
assert(firstOver(0, deep) == deep + 1)
```

## Return self tail call inside for loop

```babble
# skip interpreter-lean: unsupported: 'list'
def skipAll = fn (n: int, xs: list of int): int -> (
    for _ in xs do (
        if n > 0 then ( return recurse(n - 1, xs) )
    )
    n
)
assert(skipAll(deep, list.of(1, 2)) == 0)
```

## Self tail call by function name with boxed nullable parameter

```babble
# skip verifier-lean: outside the fragment: comparison with null
def countDown = fn (n: int?, seen: string): string -> (
    if n == null or n == 0 then ( seen ) else ( countDown(n - 1, "x") )
)
assert(countDown(deep, "") == "x")
assert(countDown(null, "none") == "none")
```

## Self tail call with double and bool parameters across else if chain

```babble
def halve = fn (x: double, steps: int, flip: bool): int -> (
    if steps == 0 then ( if flip then ( 1 ) else ( 0 ) )
    else if x > 1.0 then ( recurse(x / 2.0, steps - 1, not flip) )
    else ( recurse(x * 2.0, steps - 1, not flip) )
)
assert(halve(3.0, deep, false) == 0)
```

## Fresh activation closures collected into a mutable list

```babble
# skip interpreter-lean: unsupported: 'list'
def collect = fn (n: int, out: mut shared list of fn (): int): mut shared list of fn (): int -> (
    if n == 0 then ( out ) else (
        out.add(fn (): int -> ( n ))
        recurse(n - 1, out)
    )
)
def closures = collect(3, list())
assert(closures.get(0)() == 3 and closures.get(1)() == 2 and closures.get(2)() == 1)
```
