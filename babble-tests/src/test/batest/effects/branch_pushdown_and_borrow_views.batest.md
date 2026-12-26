# Bidirectional capability pushdown & borrow-covariant branches (BIP099-D3, BIP099-D4)

## Fresh temporary mut unique branch freezes to const shared in return position

```babble
# skip interpreter-lean: unsupported: 'list'
def meet = fn (xs: shared list of long): shared list of long -> (xs)

def clampRange = fn (empty: bool, xs: shared list of long): shared list of long -> (
    if empty then (list of long ()) else (meet(xs))
)

def base: shared list of long = freeze(list(1L, 2L))
assert(clampRange(true, base).isEmpty())
assert(clampRange(false, base).size() == 2)
```

## Nested if and match push down shared return capability

```babble
# skip interpreter-lean: unsupported: 'match'
def pick = fn (k: int, fallback: shared list of int): shared list of int -> (
    match k
    case 0 then (list of int ())
    case 1 then (if fallback.isEmpty() then (list(1, 2)) else (fallback))
    else (fallback)
)

def s: shared list of int = freeze(list(9))
assert(pick(0, s).isEmpty())
assert(pick(1, s).get(0) == 9)
```

## Otherwise pushes down shared return capability

```babble
# skip interpreter-lean: unsupported: 'list'
def optPick = fn (maybe: shared list? of int): shared list of int -> (
    maybe otherwise list of int ()
)

def s: shared list of int = freeze(list(9))
assert(optPick(null).isEmpty())
assert(optPick(s).get(0) == 9)
```

## Annotated local def with borrow-covariant list accepts shared if branches

```babble
# skip interpreter-lean: unsupported: 'list'
def Box = class (var v: int)

def f = fn (flag: bool, a: shared list of Box, b: shared Box): int -> (
    def xs: list of Box = if flag then (a) else (list(b))
    xs.size()
)

def b: shared Box = freeze(Box(7))
def a: shared list of Box = freeze(list(b, b))
assert(f(true, a, b) == 2 and f(false, a, b) == 1)
```

## Annotated local def with borrow-covariant list accepts shared match branches

```babble
# skip interpreter-lean: unsupported: 'match'
def Box = class (var v: int)

def f = fn (flag: bool, a: shared list of Box, b: shared Box): int -> (
    def ys: list of Box = match flag case true then (a) case false then (list(b))
    ys.size()
)

def b: shared Box = freeze(Box(7))
def a: shared list of Box = freeze(list(b, b))
assert(f(true, a, b) == 2 and f(false, a, b) == 1)
```

## Annotated local def with borrow-covariant list accepts shared otherwise fallback

```babble
# skip interpreter-lean: unsupported: 'list'
def Box = class (var v: int)

def inspect = fn (flag: bool, a: shared list of Box, b: shared Box): int -> (
    def opt: list? of shared Box = if flag then (a) else (null)
    def zs: list of Box = opt otherwise list(b)
    zs.size()
)

def b: shared Box = freeze(Box(7))
def a: shared list of Box = freeze(list(b, b))
assert(inspect(true, a, b) == 2)
assert(inspect(false, a, b) == 1)
```

## Soundness: named mut unique local in branch still requires explicit freeze

```babble
# skip babblebabble: static type error
# skip interpreter-lean: static type error
def bad = fn (flag: bool, xs: shared list of long): shared list of long -> (
    def fresh = list of long ()
    if flag then (fresh) else (xs)
)
```

```diagnostic
error[E0312]: Cannot freeze named binding without freeze(...): expected const shared, got mut unique
  --> <input>:3:18
   |
 3 |     if flag then (fresh) else (xs)
   |                  ^^^^^^^
```

## Soundness: const borrowed branch still rejected in shared return

```babble
# skip babblebabble: static type error
# skip interpreter-lean: static type error
def bad = fn (flag: bool, borrowedXs: list of long): shared list of long -> (
    if flag then (list of long ()) else (borrowedXs)
)
```

```diagnostic
error[E0306]: Cannot transfer const borrowed to const shared (return)
  --> <input>:2:41
   |
 2 |     if flag then (list of long ()) else (borrowedXs)
   |                                         ^^^^^^^^^^^^
```

## Explicit shared displayed on type-argument capability mismatch

```babble
# skip babblebabble: static type error
# skip interpreter-lean: static type error
def Box = class (var v: int)
def needMut = fn (xs: mut list of mut Box): void -> ()
def callIt = fn (xs: mut list of Box): void -> (needMut(xs))
```

```diagnostic
error[E0312]: Type error: expected list(mut Box), got list(shared Box)
  --> <input>:3:57
   |
 3 | def callIt = fn (xs: mut list of Box): void -> (needMut(xs))
   |                                                         ^^
```
