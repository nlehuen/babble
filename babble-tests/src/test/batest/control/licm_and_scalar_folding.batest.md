# Loop-invariant code motion and constant-folder scalar folding

Covers `HirLicmPass.checkOperandsInvariant` across static/method/interface/dynamic calls, frozen vs mutable receivers, bounds narrows, and blocks, plus `HirConstFolder` same-leaf, widening, and core-method folding.

## LICM across static, frozen-method, and interface calls

```babble
# skip interpreter-lean: stuck: No such name: freeze
def Op = interface (def run: fn (x: int): int)
def B = class (def k: int) implements Op (
    def run = fn (x: int): int -> (x + this.k)
) static (def add1 = fn (x: int): int -> (x + 1))
def work = fn (n: int, k: int, b: B, o: Op): int -> (
    var s = 0; var i = 0
    while i < n do (s += B.add1(k) + b.run(k) + o.run(k); i += 1)
    s
)
def bx = freeze(B(5))
assert(work(3, 2, bx, bx) == 51)
```

## LICM with computed callee inside loop

```babble
def f1 = fn (v: int): int -> (v + 2)
def f2 = fn (v: int): int -> (v + 3)
def work = fn (n: int, k: int): int -> (
    var s = 0; var i = 0
    while i < n do (
        def f = if k > 0 then (f1) else (f2)
        s += f(k)
        i += 1
    )
    s
)
assert(work(3, 2) == 12 and work(2, -1) == 4)
```

## LICM with mutable receivers, globals, and bounds checks

```babble
# skip interpreter-lean: unsupported: 'array'
var g = 3
def M = class (var v: int) (
  def f = fn (): int -> (this.v)
  def go = fn io (n: int, a: array of int, j: int): int -> (
    var s = 0; var i = 0
    while i < n do (
      def t = (def u = this.v + g; u * 2)
      if j >= 0 and j < a.size() then (s += a.get(j))
      s += t + this.f(); i += 1
    ); s
  )
)
assert(M(4).go(3, array of int(2), 1) == 54)
```

## Same-leaf scalar folding on int and long

```babble
# skip babblebabble: expects front-end warnings
def sameInt = fn (x: int): int -> (
    def a = (x - x) + (x ^ x) + (x & x) + (x | x)
    def c = if x == x and x <= x and x >= x then (1) else (0)
    def d = if x != x or x < x or x > x then (10) else (0)
    a + c + d
)
def sameLong = fn (x: long): long -> (
    (x - x) + (x ^ x) + (x & x) + (if x == x and not (x != x) then (1L) else (0L))
)
assert(sameInt(5) == 11 and sameLong(7L) == 8L)
```

```diagnostic
warning[W0013]: Identical operands on '-' ('x')
  --> <input>:2:14
   |
 2 |     def a = (x - x) + (x ^ x) + (x & x) + (x | x)
   |              ^^^^^ both operands of '-' are identical

warning[W0013]: Identical operands on '^' ('x')
  --> <input>:2:24
   |
 2 |     def a = (x - x) + (x ^ x) + (x & x) + (x | x)
   |                        ^^^^^ both operands of '^' are identical

warning[W0013]: Identical operands on '&' ('x')
  --> <input>:2:34
   |
 2 |     def a = (x - x) + (x ^ x) + (x & x) + (x | x)
   |                                  ^^^^^ both operands of '&' are identical

warning[W0013]: Identical operands on '|' ('x')
  --> <input>:2:44
   |
 2 |     def a = (x - x) + (x ^ x) + (x & x) + (x | x)
   |                                            ^^^^^ both operands of '|' are identical

warning[W0013]: Self-comparison using '==' ('x')
  --> <input>:3:16
   |
 3 |     def c = if x == x and x <= x and x >= x then (1) else (0)
   |                ^^^^^^ both sides of '==' are identical

warning[W0013]: Self-comparison using '<=' ('x')
  --> <input>:3:27
   |
 3 |     def c = if x == x and x <= x and x >= x then (1) else (0)
   |                           ^^^^^^ both sides of '<=' are identical

warning[W0013]: Self-comparison using '>=' ('x')
  --> <input>:3:38
   |
 3 |     def c = if x == x and x <= x and x >= x then (1) else (0)
   |                                      ^^^^^^ both sides of '>=' are identical

warning[W0013]: Self-comparison using '!=' ('x')
  --> <input>:4:16
   |
 4 |     def d = if x != x or x < x or x > x then (10) else (0)
   |                ^^^^^^ both sides of '!=' are identical

warning[W0013]: Self-comparison using '<' ('x')
  --> <input>:4:26
   |
 4 |     def d = if x != x or x < x or x > x then (10) else (0)
   |                          ^^^^^ both sides of '<' are identical

warning[W0013]: Self-comparison using '>' ('x')
  --> <input>:4:35
   |
 4 |     def d = if x != x or x < x or x > x then (10) else (0)
   |                                   ^^^^^ both sides of '>' are identical

warning[W0013]: Identical operands on '-' ('x')
  --> <input>:8:6
   |
 8 |     (x - x) + (x ^ x) + (x & x) + (if x == x and not (x != x) then (1L) else (0L))
   |      ^^^^^ both operands of '-' are identical

warning[W0013]: Identical operands on '^' ('x')
  --> <input>:8:16
   |
 8 |     (x - x) + (x ^ x) + (x & x) + (if x == x and not (x != x) then (1L) else (0L))
   |                ^^^^^ both operands of '^' are identical

warning[W0013]: Identical operands on '&' ('x')
  --> <input>:8:26
   |
 8 |     (x - x) + (x ^ x) + (x & x) + (if x == x and not (x != x) then (1L) else (0L))
   |                          ^^^^^ both operands of '&' are identical

warning[W0013]: Self-comparison using '==' ('x')
  --> <input>:8:39
   |
 8 |     (x - x) + (x ^ x) + (x & x) + (if x == x and not (x != x) then (1L) else (0L))
   |                                       ^^^^^^ both sides of '==' are identical

warning[W0013]: Self-comparison using '!=' ('x')
  --> <input>:8:55
   |
 8 |     (x - x) + (x ^ x) + (x & x) + (if x == x and not (x != x) then (1L) else (0L))
   |                                                       ^^^^^^ both sides of '!=' are identical
```

## Same-leaf char and bool folding

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: unsupported: char literal
def sameCB = fn (c: char, b: bool): int -> (
    def r1 = if c == c and c <= c and c >= c and not (c < c) and not (c > c) and not (c != c) then (1) else (0)
    def r2 = if (b == b) and not (b != b) and ((b & b) == b) and ((b | b) == b) then (2) else (0)
    r1 + r2
)
assert(sameCB('k', true) == 3 and sameCB('a', false) == 3)
```

```diagnostic
warning[W0013]: Self-comparison using '==' ('c')
  --> <input>:2:17
   |
 2 |     def r1 = if c == c and c <= c and c >= c and not (c < c) and not (c > c) and not (c != c) then (1) else (0)
   |                 ^^^^^^ both sides of '==' are identical

warning[W0013]: Self-comparison using '<=' ('c')
  --> <input>:2:28
   |
 2 |     def r1 = if c == c and c <= c and c >= c and not (c < c) and not (c > c) and not (c != c) then (1) else (0)
   |                            ^^^^^^ both sides of '<=' are identical

warning[W0013]: Self-comparison using '>=' ('c')
  --> <input>:2:39
   |
 2 |     def r1 = if c == c and c <= c and c >= c and not (c < c) and not (c > c) and not (c != c) then (1) else (0)
   |                                       ^^^^^^ both sides of '>=' are identical

warning[W0013]: Self-comparison using '<' ('c')
  --> <input>:2:55
   |
 2 |     def r1 = if c == c and c <= c and c >= c and not (c < c) and not (c > c) and not (c != c) then (1) else (0)
   |                                                       ^^^^^ both sides of '<' are identical

warning[W0013]: Self-comparison using '>' ('c')
  --> <input>:2:71
   |
 2 |     def r1 = if c == c and c <= c and c >= c and not (c < c) and not (c > c) and not (c != c) then (1) else (0)
   |                                                                       ^^^^^ both sides of '>' are identical

warning[W0013]: Self-comparison using '!=' ('c')
  --> <input>:2:87
   |
 2 |     def r1 = if c == c and c <= c and c >= c and not (c < c) and not (c > c) and not (c != c) then (1) else (0)
   |                                                                                       ^^^^^^ both sides of '!=' are identical

warning[W0013]: Self-comparison using '==' ('b')
  --> <input>:3:18
   |
 3 |     def r2 = if (b == b) and not (b != b) and ((b & b) == b) and ((b | b) == b) then (2) else (0)
   |                  ^^^^^^ both sides of '==' are identical

warning[W0013]: Self-comparison using '!=' ('b')
  --> <input>:3:35
   |
 3 |     def r2 = if (b == b) and not (b != b) and ((b & b) == b) and ((b | b) == b) then (2) else (0)
   |                                   ^^^^^^ both sides of '!=' are identical

warning[W0013]: Identical operands on '&' ('b')
  --> <input>:3:49
   |
 3 |     def r2 = if (b == b) and not (b != b) and ((b & b) == b) and ((b | b) == b) then (2) else (0)
   |                                                 ^^^^^ both operands of '&' are identical

warning[W0013]: Identical operands on '|' ('b')
  --> <input>:3:68
   |
 3 |     def r2 = if (b == b) and not (b != b) and ((b & b) == b) and ((b | b) == b) then (2) else (0)
   |                                                                    ^^^^^ both operands of '|' are identical
```

## Constant tuple and string core methods

```babble
# skip interpreter-lean: unsupported: 'tuple'
def t = tuple(10, "hi")
assert(t.size() == 2 and t.get(0) == 10 and "abc".length() == 3)
assert(not "abc".isEmpty() and "".isEmpty())
```

## Constant widening chains

```babble
# skip interpreter-lean: unsupported: float literal
def w1: long = byte(4)
def w2: double = byte(5)
def w3: double = short(6)
def w4: double = 7
def w5: float = short(8)
def w6: double = 1.5f
assert(w1 == 4L and w2 == 5.0 and w3 == 6.0 and w4 == 7.0 and w5 == 8.0f and w6 == 1.5)
```

## Constant range start and end folding

```babble
# skip interpreter-lean: unsupported: char literal
assert((2..9).start() == 2 and (2..9).end() == 9)
assert((2L..9L).start() == 2L and (2L..9L).end() == 9L)
assert(('b'..'f').start() == 'b' and ('b'..'f').end() == 'f')
assert((1.5..3.5).start() == 1.5 and (1.5..3.5).end() == 3.5)
```

## Binary op with impure left and throwing right preserves left side effect

```babble
# skip interpreter-lean: unsupported: 'throw'
def Boom = record ()
var side = 0
def bump = fn io (): int -> (side += 1; side)
def r = try (bump() + (throw Boom())) catch _ (side)
assert(r == 1)
```

## Constant folding of char relational and inequality comparisons

```babble
# skip interpreter-lean: unsupported: char literal
assert(('a' < 'b') and not ('b' < 'a') and ('a' != 'b') and not ('a' != 'a'))
assert(('b' > 'a') and not ('a' > 'b'))
```

## Constant folding of stepped char and mixed float range matches

```babble
# skip interpreter-lean: unsupported: 'match'
def m1 = match 'c' case ('a'..'g').step(2) then (1) else (0)
def m2 = match 'b' case ('a'..'g').step(2) then (1) else (0)
def m3 = match 2 case 1.0..3.0 then (1) else (0)
def m4 = match 2 case 1..3.0 then (1) else (0)
def m5 = try (match 2 case (1..5).step(0) then (1) else (0)) catch _ (-1)
assert(m1 == 1 and m2 == 0 and m3 == 1 and m4 == 1 and m5 == -1)
```
