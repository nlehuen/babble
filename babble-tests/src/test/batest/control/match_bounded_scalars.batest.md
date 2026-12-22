# Match Exhaustiveness over Bounded Scalars

`BIP038` `match` exhaustiveness over Layer 2 bounded scalars (`BIP047-I6`): elementary-interval partitioning certifies matches without `else`, reports concrete missing witnesses, and keeps duplicate arms unreachable, while bounds that were only inferred never make an arm or an `else` redundant. References: `MatchExhaustiveness`, `MatchTyper`.

## Constant arms cover a small int bound

```babble
# skip verifier-lean: Babble Core does not pass this case
# skip interpreter-lean: outside the fragment: bounded scalar types
def name = fn (d: int(0..2)): string -> (match d case 0 then ("zero") case 1 then ("one") case 2 then ("two"))
assert(name(0) == "zero" and name(2) == "two")
```

## Missing constant reports a concrete witness

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def name = fn (d: int(0..2)): string -> (match d case 0 then ("zero") case 1 then ("one"))
```

```diagnostic
error[E0410]: Non-exhaustive match: missing 2
  --> <input>:1:42
   |
 1 | def name = fn (d: int(0..2)): string -> (match d case 0 then ("zero") case 1 then ("one"))
   |                                          ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |
   = help: add a matching arm for 2 or an 'else' branch
```

## Char bounds are covered by char constants

```babble
# skip interpreter-lean: unsupported: char literal
def rank = fn (c: char('a'..'c')): int -> (match c case 'a' then (1) case 'b' then (2) case 'c' then (3))
assert(rank('a') == 1 and rank('c') == 3)
```

## Missing char reports a char witness

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def rank = fn (c: char('a'..'c')): int -> (match c case 'a' then (1) case 'c' then (3))
```

```diagnostic
error[E0410]: Non-exhaustive match: missing 'b'
  --> <input>:1:44
   |
 1 | def rank = fn (c: char('a'..'c')): int -> (match c case 'a' then (1) case 'c' then (3))
   |                                            ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |
   = help: add a matching arm for 'b' or an 'else' branch
```

## Holes need no arm

```babble
# skip verifier-lean: Babble Core does not pass this case
# skip interpreter-lean: outside the fragment: bounded scalar types
def sign = fn (d: int(-1..1, != 0)): int -> (match d case -1 then (10) case 1 then (20))
assert(sign(-1) == 10 and sign(1) == 20)
```

## Range and relational arms partition a bound

```babble
# skip verifier-lean: Babble Core does not pass this case
# skip interpreter-lean: outside the fragment: bounded scalar types
def band = fn (p: int(0..100)): int -> (match p case < 50 then (1) case 50..89 then (2) case >= 90 then (3))
assert(band(0) == 1 and band(70) == 2 and band(100) == 3)
```

## Union of disjoint bounds is covered arm by arm

```babble
# skip interpreter-lean: unsupported: 'type'
def Code = type int(0..1) | int(10..11)
def f = fn (c: Code): int -> (match c case 0 or 1 then (1) case 10 then (2) case 11 then (3))
assert(f(1) == 1 and f(11) == 3)
```

## Nullable bound needs a null arm

```babble
# skip verifier-lean: Babble Core does not pass this case
# skip interpreter-lean: outside the fragment: bounded scalar types
def f = fn (d: int(0..1)?): int -> (match d case 0 then (1) case 1 then (2) case null then (3))
assert(f(0) == 1 and f(null) == 3)
```

## Duplicate constant arm is unreachable

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (d: int(0..2)): int -> (match d case 0 then (1) case 0 then (2) else (3))
```

```diagnostic
error[E0411]: Unreachable case: already matched by earlier case
  --> <input>:1:60
   |
 1 | def f = fn (d: int(0..2)): int -> (match d case 0 then (1) case 0 then (2) else (3))
   |                                                            ^^^^^^^^^^^^^^^
```

## Inferred loop bounds keep defensive arms quiet

```babble
# skip interpreter-lean: unsupported: 'match'
var s = 0
for x in 0..3 do (
    s += match x case < 0 then (-100) case 0 or 1 then (1) case 99 then (-1) else (x)
)
assert(s == 7)
```

## Interval-only exhaustiveness keeps an explicit else quiet

```babble
# skip interpreter-lean: unsupported: 'match'
def rel = fn (x: long): int -> (match x case < 0L then (-1) case <= 10L then (1) case > 10L then (2) else (0))
assert(rel(-5L) == -1 and rel(5L) == 1 and rel(50L) == 2)
```

## Missing null reports a null witness

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (d: int(0..1)?): int -> (match d case 0 then (1) case 1 then (2))
```

```diagnostic
error[E0410]: Non-exhaustive match: missing null
  --> <input>:1:37
   |
 1 | def f = fn (d: int(0..1)?): int -> (match d case 0 then (1) case 1 then (2))
   |                                     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |
   = help: add a matching arm for null or an 'else' branch
```

## Small stepped range arm is an exact set

```babble
# skip verifier-lean: Babble Core does not pass this case
# skip interpreter-lean: outside the fragment: bounded scalar types
def f = fn (d: int(0..6)): int -> (match d case (0..6).step(3) then (1) case 1 or 2 or 4 or 5 then (2))
assert(f(3) == 1 and f(4) == 2)
```

## Stepped char range arm is an exact set

```babble
# skip interpreter-lean: unsupported: char literal
def f = fn (c: char('a'..'f')): int -> (match c case ('a'..'f').step(2) then (1) case 'b' or 'd' or 'f' then (2))
assert(f('c') == 1 and f('d') == 2)
```

## Large stepped ranges need an else

Fifty-one even values exceed the exact-set limit, so the arms are not proven to cover `int(0..100)`, and no false witness is reported.

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (d: int(0..100)): int -> (match d case (0..100).step(2) then (0) case (1..99).step(2) then (1))
```

```diagnostic
error[E0410]: Non-exhaustive match: add an else branch
  --> <input>:1:38
   |
 1 | def f = fn (d: int(0..100)): int -> (match d case (0..100).step(2) then (0) case (1..99).step(2) then (1))
   |                                      ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Large stepped ranges with an else

```babble
# skip verifier-lean: Babble Core does not pass this case
# skip interpreter-lean: outside the fragment: bounded scalar types
def f = fn (d: int(0..100)): int -> (match d case (0..100).step(2) then (0) case (1..99).step(2) then (1) else (9))
assert(f(4) == 0 and f(7) == 1)
```

## Overlapping range arms keep first-match order

```babble
# skip verifier-lean: Babble Core does not pass this case
# skip interpreter-lean: outside the fragment: bounded scalar types
def f = fn (d: int(0..3)): int -> (match d case 0..1 then (1) case 2 then (2) case 1..3 then (3))
assert(f(1) == 1 and f(2) == 2 and f(3) == 3)
```

## Type pattern arms cover a bounded union

```babble
# skip verifier-lean: Babble Core does not pass this case
# skip interpreter-lean: outside the fragment: bounded scalar types
def f = fn (d: int(0..2) | string): int -> (match d case 0 then (1) case is int then (2) case is string then (3))
assert(f(0) + f(2) + f("x") == 6)
```

## Membership arms partition a bound

```babble
# skip verifier-lean: Babble Core does not pass this case
# skip interpreter-lean: outside the fragment: bounded scalar types
def f = fn (d: int(0..9)): int -> (match d case in 0..4 then (1) case in 5..9 then (2))
assert(f(3) == 1 and f(7) == 2)
```

## Not-equal arm then constant arm covers a bound

```babble
# skip verifier-lean: Babble Core does not pass this case
# skip interpreter-lean: outside the fragment: bounded scalar types
def f = fn (d: int(0..9)): int -> (match d case != 0 then (1) case 0 then (2))
assert(f(3) == 1 and f(0) == 2)
```

## Not-equal arm on a nullable bound matches null

```babble
# skip verifier-lean: Babble Core does not pass this case
# skip interpreter-lean: outside the fragment: bounded scalar types
def f = fn (d: int(0..9)?): int -> (match d case != 3 then (1) else (2))
assert(f(null) == 1 and f(3) == 2 and f(4) == 1)
```

## Relational arm with a dynamic operand needs an else

```babble
# skip verifier-lean: Babble Core does not pass this case
# skip interpreter-lean: outside the fragment: bounded scalar types
def f = fn (d: int(0..9), k: int): int -> (match d case < k then (1) else (2))
assert(f(3, 5) == 1 and f(7, 5) == 2)
```

## Char range arm with dynamic endpoints

```babble
# skip interpreter-lean: unsupported: char literal
def f = fn (c: char('a'..'z'), lo: char, hi: char): int -> (match c case lo..hi then (1) else (2))
assert(f('c', 'a', 'd') == 1 and f('x', 'a', 'd') == 2)
```

## Interleaved stepped arms cover a small bound

```babble
# skip verifier-lean: Babble Core does not pass this case
# skip interpreter-lean: outside the fragment: bounded scalar types
def f = fn (d: int(0..9)): int -> (match d case (0..9).step(2) then (1) case (1..9).step(2) then (2))
assert(f(4) == 1 and f(5) == 2)
```

## Long relational arms partition a long bound

```babble
# skip verifier-lean: Babble Core does not pass this case
# skip interpreter-lean: outside the fragment: bounded scalar types
def f = fn (d: long(0..10)): int -> (match d case < 5L then (1) case >= 5L then (2))
assert(f(3L) == 1 and f(7L) == 2)
```

## Equality guard makes a single constant arm exhaustive

```babble
# skip interpreter-lean: unsupported: 'match'
def f = fn (x: int): int -> (if x == 5 then (match x case 5 then (1)) else (0))
assert(f(5) == 1 and f(4) == 0)
```

## Stepped arm after a range arm needs an else

```babble
# skip verifier-lean: Babble Core does not pass this case
# skip interpreter-lean: outside the fragment: bounded scalar types
def f = fn (d: int(0..100)): int -> (match d case 0..10 then (1) case (0..100).step(2) then (2) else (3))
assert(f(5) == 1 and f(12) == 2 and f(13) == 3)
```

## Type pattern arm covers the rest of a bound

```babble
# skip verifier-lean: Babble Core does not pass this case
# skip interpreter-lean: outside the fragment: bounded scalar types
def f = fn (d: int(0..2)): int -> (match d case 0 then (1) case is int then (2))
assert(f(0) == 1 and f(2) == 2)
```

## Empty discrete range pattern

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (d: int(0..9)): int -> (match d case 5..<5 then (1) else (2))
```

```diagnostic
error[E0239]: Empty discrete range: 5..<5
  --> <input>:1:49
   |
 1 | def f = fn (d: int(0..9)): int -> (match d case 5..<5 then (1) else (2))
   |                                                 ^^^^^
```

## Int range pattern on a long bound

```babble
# skip verifier-lean: Babble Core does not pass this case
# skip interpreter-lean: outside the fragment: bounded scalar types
def f = fn (d: long(0..10)): int -> (match d case 0..4 then (1) else (2))
assert(f(3L) == 1 and f(7L) == 2)
```

## Range pattern on a nullable bound

```babble
# skip verifier-lean: Babble Core does not pass this case
# skip interpreter-lean: outside the fragment: bounded scalar types
def f = fn (d: int(0..9)?): int -> (match d case 0..4 then (1) case null then (3) else (2))
assert(f(3) == 1 and f(7) == 2 and f(null) == 3)
```

## Fractional relational pattern on an int bound

```babble
# skip verifier-lean: Babble Core does not pass this case
# skip interpreter-lean: outside the fragment: bounded scalar types
def f = fn (d: int(0..9)): int -> (match d case < 2.5 then (1) else (2))
assert(f(2) == 1 and f(3) == 2)
```

## Membership pattern on a nullable bound

```babble
# skip verifier-lean: Babble Core does not pass this case
# skip interpreter-lean: outside the fragment: bounded scalar types
def f = fn (d: int(0..9)?): int -> (match d case in 0..4 then (1) case null then (3) else (2))
assert(f(3) == 1 and f(7) == 2 and f(null) == 3)
```

## Stepped membership pattern

```babble
# skip verifier-lean: Babble Core does not pass this case
# skip interpreter-lean: outside the fragment: bounded scalar types
def f = fn (d: int(0..9)): int -> (match d case in (0..9).step(2) then (1) else (2))
assert(f(4) == 1 and f(5) == 2)
```

## Membership pattern on a bounded union

```babble
# skip verifier-lean: Babble Core does not pass this case
# skip interpreter-lean: outside the fragment: bounded scalar types
def f = fn (d: int(0..9) | string): int -> (match d case in 0..4 then (1) else (2))
assert(f(3) == 1 and f(7) == 2 and f("x") == 2)
```

## Membership pattern with a dynamic range

```babble
# skip verifier-lean: Babble Core does not pass this case
# skip interpreter-lean: outside the fragment: bounded scalar types
def f = fn (d: int(0..9), hi: int): int -> (match d case in 0..hi then (1) else (2))
assert(f(3, 5) == 1 and f(7, 5) == 2)
```

## Diamond not-equal pattern

```babble
# skip verifier-lean: Babble Core does not pass this case
# skip interpreter-lean: outside the fragment: bounded scalar types
def f = fn (d: int(0..9)): int -> (match d case != 0 then (1) case 0 then (2))
assert(f(3) == 1 and f(0) == 2)
```

## Range pattern on a byte bound

```babble
# skip interpreter-lean: unsupported: type byte
def f = fn (b: byte(0..9)): int -> (match b case 0..4 then (1) case 5..9 then (2))
assert(f(byte(3)) == 1 and f(byte(7)) == 2)
```

## Relational pattern below the minimum matches nothing

```babble
# skip interpreter-lean: unsupported: 'match'
def f = fn (d: int): int -> (match d case < -2147483648 then (1) else (2))
assert(f(-2147483648) == 2 and f(0) == 2)
```
