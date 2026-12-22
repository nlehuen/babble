# BIP057: AEGraph Bitwise, Constant Folding, Conversion & Branch-Equality Coverage

References: `BIP057-D1`–`BIP057-D6`, `BIP057-I1`–`BIP057-I4`, `BitwiseRules`, `ENodeConstFolder`, `ConversionRules`, `HirENodeSupport`, `AeGraphState`.

## Left-constant and symmetric int/long bitwise identities and absorbers

```babble
# skip babblebabble: expects front-end warnings
def bitSymI = fn (x: int): int -> ((-1 & x) + (0 & x) + (0 | x) + (-1 | x) + (0 ^ x) + (-1 ^ x) + (x | -1))
def bitSymL = fn (x: long): long -> ((-1L & x) + (0L & x) + (0L | x) + (-1L | x) + (0L ^ x) + (-1L ^ x) + (x | -1L))
assert(bitSymI(13) == 23 and bitSymL(13L) == 23L)
```

```diagnostic
warning[W0011]: Bitwise AND with 0 ('0&x') always evaluates to 0
  --> <input>:1:48
   |
 1 | def bitSymI = fn (x: int): int -> ((-1 & x) + (0 & x) + (0 | x) + (-1 | x) + (0 ^ x) + (-1 ^ x) + (x | -1))
   |                                                ^^^^^ always evaluates to 0

warning[W0011]: Bitwise AND with 0 ('0L&x') always evaluates to 0
  --> <input>:2:51
   |
 2 | def bitSymL = fn (x: long): long -> ((-1L & x) + (0L & x) + (0L | x) + (-1L | x) + (0L ^ x) + (-1L ^ x) + (x | -1L))
   |                                                   ^^^^^^ always evaluates to 0
```

```hir
;; hir -O0 fn=bitSymI
fn bitSymI (x:int) -> int {nothrow unique}
  (+:int (+:int (+:int (+:int (+:int (+:int (&:int -1:int var(x)) (&:int 0:int var(x))) (|:int 0:int var(x))) (|:int -1:int var(x))) (^:int 0:int var(x))) (^:int -1:int var(x))) (|:int var(x) -1:int))
```

```hir
;; hir -O1 fn=bitSymI
fn bitSymI (x:int) -> int {nothrow unique}
  (+:int (+:int (+:int var(x) (+:int var(x) var(x))) (bitnot var(x))) -2:int)
```

```hir
;; hir -O2 fn=bitSymI
fn bitSymI (x:int) -> int {nothrow unique}
  (+:int (+:int (+:int var(x) (+:int var(x) var(x))) (bitnot var(x))) -2:int)
```

## Two-sided int bitwise constant merging and right-associative chains

```babble
def bitMergeI = fn (x: int, y: int, z: int): int -> (
    ((x & 15) & (y & 7)) + ((x | 4) | (y | 2)) + ((x ^ 5) ^ (y ^ 3)) +
        (x & (y & z)) + (x | (y | z)) + (x ^ (y ^ z))
)
assert(bitMergeI(11, 6, 3) == 2 + 15 + 11 + 2 + 15 + 14)
```

```hir
;; hir -O0 fn=bitMergeI
fn bitMergeI (x:int, y:int, z:int) -> int {nothrow unique}
  (+:int (+:int (+:int (+:int (+:int (&:int (&:int var(x) 15:int) (&:int var(y) 7:int)) (|:int (|:int var(x) 4:int) (|:int var(y) 2:int))) (^:int (^:int var(x) 5:int) (^:int var(y) 3:int))) (&:int var(x) (&:int var(y) var(z)))) (|:int var(x) (|:int var(y) var(z)))) (^:int var(x) (^:int var(y) var(z))))
```

```hir
;; hir -O1 fn=bitMergeI
fn bitMergeI (x:int, y:int, z:int) -> int {nothrow unique}
  (+:int (+:int (+:int (+:int (+:int (&:int (&:int var(x) var(y)) 7:int) (|:int (|:int var(x) var(y)) 6:int)) (^:int (^:int var(x) var(y)) 6:int)) (&:int var(x) (&:int var(y) var(z)))) (|:int var(x) (|:int var(y) var(z)))) (^:int var(x) (^:int var(y) var(z))))
```

```hir
;; hir -O2 fn=bitMergeI
fn bitMergeI (x:int, y:int, z:int) -> int {nothrow unique}
  (+:int (+:int (+:int (+:int (+:int (&:int (&:int var(x) var(y)) 7:int) (|:int (|:int var(x) var(y)) 6:int)) (^:int (^:int var(x) var(y)) 6:int)) (&:int var(x) (&:int var(y) var(z)))) (|:int var(x) (|:int var(y) var(z)))) (^:int var(x) (^:int var(y) var(z))))
```

## Two-sided long bitwise constant merging

```babble
def bitMergeL = fn (x: long, y: long): long -> (
    ((x & 15L) & (y & 7L)) + ((x | 4L) | (y | 2L)) + ((x ^ 5L) ^ (y ^ 3L))
)
assert(bitMergeL(11L, 6L) == 2L + 15L + 11L)
```

```hir
;; hir -O0 fn=bitMergeL
fn bitMergeL (x:long, y:long) -> long {nothrow unique}
  (+:long (+:long (&:long (&:long var(x) 15:long) (&:long var(y) 7:long)) (|:long (|:long var(x) 4:long) (|:long var(y) 2:long))) (^:long (^:long var(x) 5:long) (^:long var(y) 3:long)))
```

```hir
;; hir -O1 fn=bitMergeL
fn bitMergeL (x:long, y:long) -> long {nothrow unique}
  (+:long (+:long (&:long (&:long var(x) var(y)) 7:long) (|:long (|:long var(x) var(y)) 6:long)) (^:long (^:long var(x) var(y)) 6:long))
```

```hir
;; hir -O2 fn=bitMergeL
fn bitMergeL (x:long, y:long) -> long {nothrow unique}
  (+:long (+:long (&:long (&:long var(x) var(y)) 7:long) (|:long (|:long var(x) var(y)) 6:long)) (^:long (^:long var(x) var(y)) 6:long))
```

## Int complement laws, xor cancellation, arithmetic shift, and div safety

```babble
# skip babblebabble: expects front-end warnings
def bitCompI = fn (x: int, y: int, k: int): int -> (
    (~x & x) + (x & ~x) + (~x | x) + (x | ~x) + (~x ^ x) + (x ^ ~x) + (x ^ (x ^ y)) + (x ^ (y ^ x)) + (-1 >> k)
)
def bitSafe = fn (d: int): int -> ((10 // d) & 0)
assert(bitCompI(9, 4, 3) == 3 and bitSafe(2) == 0 and try (bitSafe(0)) catch _ (-99) == -99)
```

```diagnostic
warning[W0011]: Bitwise AND with 0 ('(10//d)&0') always evaluates to 0
  --> <input>:4:36
   |
 4 | def bitSafe = fn (d: int): int -> ((10 // d) & 0)
   |                                    ^^^^^^^^^^^^^ always evaluates to 0
```

```hir
;; hir -O0 fn=bitCompI
fn bitCompI (x:int, y:int, k:int) -> int {nothrow unique}
  (+:int (+:int (+:int (+:int (+:int (+:int (+:int (+:int (&:int (bitnot var(x)) var(x)) (&:int var(x) (bitnot var(x)))) (|:int (bitnot var(x)) var(x))) (|:int var(x) (bitnot var(x)))) (^:int (bitnot var(x)) var(x))) (^:int var(x) (bitnot var(x)))) (^:int var(x) (^:int var(x) var(y)))) (^:int var(x) (^:int var(y) var(x)))) (>>:int -1:int var(k)))
```

```hir
;; hir -O1 fn=bitCompI
fn bitCompI (x:int, y:int, k:int) -> int {nothrow unique}
  (+:int (+:int var(y) var(y)) -5:int)
```

```hir
;; hir -O2 fn=bitCompI
fn bitCompI (x:int, y:int, k:int) -> int {nothrow unique}
  (+:int (+:int var(y) var(y)) -5:int)
```

## Long double-complement, complement laws, and arithmetic shift of -1L

```babble
def bitCompL = fn (l: long, k: int): long -> (~(~l) + (~l & l) + (~l | l) + (~l ^ l) + (-1L >> k))
assert(bitCompL(21L, 3) == 18L)
```

```hir
;; hir -O0 fn=bitCompL
fn bitCompL (l:long, k:int) -> long {nothrow unique}
  (+:long (+:long (+:long (+:long (bitnot (bitnot var(l))) (&:long (bitnot var(l)) var(l))) (|:long (bitnot var(l)) var(l))) (^:long (bitnot var(l)) var(l))) (>>:long -1:long var(k)))
```

```hir
;; hir -O1 fn=bitCompL
fn bitCompL (l:long, k:int) -> long {nothrow unique}
  (+:long var(l) -3:long)
```

```hir
;; hir -O2 fn=bitCompL
fn bitCompL (l:long, k:int) -> long {nothrow unique}
  (+:long var(l) -3:long)
```

## Boolean bitwise identities, absorbers, self, and xor-to-not

```babble
# skip babblebabble: expects front-end warnings
def f = fn (p: bool): int -> (
    (if (true & p) and (false | p) and (p & p) and (p | p) then (1) else (0)) +
        (if (false & p) or (p & false) or (p ^ p) then (10) else (0)) +
        (if (true | p) and (p | true) then (2) else (0)) +
        (if (p ^ false) and (false ^ p) then (4) else (0)) +
        (if (p ^ true) and (true ^ p) then (8) else (0))
)
assert(f(true) - f(false) == -3)
```

```diagnostic
warning[W0013]: Identical operands on '&' ('p')
  --> <input>:2:41
   |
 2 |     (if (true & p) and (false | p) and (p & p) and (p | p) then (1) else (0)) +
   |                                         ^^^^^ both operands of '&' are identical

warning[W0013]: Identical operands on '|' ('p')
  --> <input>:2:53
   |
 2 |     (if (true & p) and (false | p) and (p & p) and (p | p) then (1) else (0)) +
   |                                                     ^^^^^ both operands of '|' are identical

warning[W0013]: Identical operands on '^' ('p')
  --> <input>:3:44
   |
 3 |         (if (false & p) or (p & false) or (p ^ p) then (10) else (0)) +
   |                                            ^^^^^ both operands of '^' are identical
```

```hir
;; hir -O0 fn=f
fn f (p:bool) -> int {nothrow unique}
  (+:int (+:int (+:int (+:int (if (and (and (and (&:bool true:bool var(p)) (|:bool false:bool var(p))) (&:bool var(p) var(p))) (|:bool var(p) var(p))) (block 1:int) (block 0:int)) (if (or (or (&:bool false:bool var(p)) (&:bool var(p) false:bool)) (^:bool var(p) var(p))) (block 10:int) (block 0:int))) (if (and (|:bool true:bool var(p)) (|:bool var(p) true:bool)) (block 2:int) (block 0:int))) (if (and (^:bool var(p) false:bool) (^:bool false:bool var(p))) (block 4:int) (block 0:int))) (if (and (^:bool var(p) true:bool) (^:bool true:bool var(p))) (block 8:int) (block 0:int)))
```

```hir
;; hir -O1 fn=f
fn f (p:bool) -> int {nothrow unique}
  (+:int (+:int (+:int (if (and (and (and var(p) var(p)) var(p)) var(p)) 1:int 0:int) 2:int) (if (and var(p) var(p)) 4:int 0:int)) (if (and (not var(p)) (not var(p))) 8:int 0:int))
```

```hir
;; hir -O2 fn=f
fn f (p:bool) -> int {nothrow unique}
  (+:int (+:int (+:int (if (and (and (and var(p) var(p)) var(p)) var(p)) 1:int 0:int) 2:int) (if (and var(p) var(p)) 4:int 0:int)) (if (and (not var(p)) (not var(p))) 8:int 0:int))
```

## ENodeConstFolder: rewrite-produced int bitwise, shifts, and div/mod-by-zero guards

```babble
# skip babblebabble: expects front-end warnings
def foldIntShift = fn (x: int): int -> (~(x & 0) + (((x & 0) + 1) << 3) + (((x & 0) + 16) >> 2) + (((x & 0) - 4) >>> 2))
def foldDivZero = fn (x: int): int -> (try (((x & 0) + 10) // (x & 0)) catch _ (try (((x & 0) + 10) % (x & 0)) catch _ (77)))
assert(foldIntShift(42) == 1073741834 and foldDivZero(5) == 77)
```

```diagnostic
warning[W0011]: Bitwise AND with 0 ('x&0') always evaluates to 0
  --> <input>:1:43
   |
 1 | def foldIntShift = fn (x: int): int -> (~(x & 0) + (((x & 0) + 1) << 3) + (((x & 0) + 16) >> 2) + (((x & 0) - 4) >>> 2))
   |                                           ^^^^^ always evaluates to 0

warning[W0011]: Bitwise AND with 0 ('x&0') always evaluates to 0
  --> <input>:1:55
   |
 1 | def foldIntShift = fn (x: int): int -> (~(x & 0) + (((x & 0) + 1) << 3) + (((x & 0) + 16) >> 2) + (((x & 0) - 4) >>> 2))
   |                                                       ^^^^^ always evaluates to 0

warning[W0011]: Bitwise AND with 0 ('x&0') always evaluates to 0
  --> <input>:1:78
   |
 1 | def foldIntShift = fn (x: int): int -> (~(x & 0) + (((x & 0) + 1) << 3) + (((x & 0) + 16) >> 2) + (((x & 0) - 4) >>> 2))
   |                                                                              ^^^^^ always evaluates to 0

warning[W0011]: Bitwise AND with 0 ('x&0') always evaluates to 0
  --> <input>:1:102
   |
 1 | def foldIntShift = fn (x: int): int -> (~(x & 0) + (((x & 0) + 1) << 3) + (((x & 0) + 16) >> 2) + (((x & 0) - 4) >>> 2))
   |                                                                                                      ^^^^^ always evaluates to 0

warning[W0011]: Bitwise AND with 0 ('x&0') always evaluates to 0
  --> <input>:2:47
   |
 2 | def foldDivZero = fn (x: int): int -> (try (((x & 0) + 10) // (x & 0)) catch _ (try (((x & 0) + 10) % (x & 0)) catch _ (77)))
   |                                               ^^^^^ always evaluates to 0

warning[W0011]: Bitwise AND with 0 ('x&0') always evaluates to 0
  --> <input>:2:64
   |
 2 | def foldDivZero = fn (x: int): int -> (try (((x & 0) + 10) // (x & 0)) catch _ (try (((x & 0) + 10) % (x & 0)) catch _ (77)))
   |                                                                ^^^^^ always evaluates to 0

warning[W0011]: Bitwise AND with 0 ('x&0') always evaluates to 0
  --> <input>:2:88
   |
 2 | def foldDivZero = fn (x: int): int -> (try (((x & 0) + 10) // (x & 0)) catch _ (try (((x & 0) + 10) % (x & 0)) catch _ (77)))
   |                                                                                        ^^^^^ always evaluates to 0

warning[W0011]: Bitwise AND with 0 ('x&0') always evaluates to 0
  --> <input>:2:104
   |
 2 | def foldDivZero = fn (x: int): int -> (try (((x & 0) + 10) // (x & 0)) catch _ (try (((x & 0) + 10) % (x & 0)) catch _ (77)))
   |                                                                                                        ^^^^^ always evaluates to 0
```

```hir
;; hir -O0 fn=foldIntShift
fn foldIntShift (x:int) -> int {nothrow unique}
  (+:int (+:int (+:int (bitnot (&:int var(x) 0:int)) (<<:int (+:int (&:int var(x) 0:int) 1:int) 3:int)) (>>:int (+:int (&:int var(x) 0:int) 16:int) 2:int)) (>>>:int (-:int (&:int var(x) 0:int) 4:int) 2:int))
```

```hir
;; hir -O1 fn=foldIntShift
fn foldIntShift (x:int) -> int {nothrow unique}
  1073741834:int
```

```hir
;; hir -O2 fn=foldIntShift
fn foldIntShift (x:int) -> int {nothrow unique}
  1073741834:int
```

## ENodeConstFolder: rewrite-produced int ordering outcomes

```babble
# skip babblebabble: expects front-end warnings
def f1 = fn (x: int): int -> ((if (x & 0) < 1 then (1) else (0)) + (if (x & 0) < 0 then (2) else (0)) + (if (x & 0) <= 0 then (4) else (0)) + (if (x & 0) <= -1 then (8) else (0)))
def f2 = fn (x: int): int -> ((if (x & 0) > -1 then (1) else (0)) + (if (x & 0) > 0 then (2) else (0)) + (if (x & 0) >= 0 then (4) else (0)) + (if (x & 0) >= 1 then (8) else (0)))
assert(f1(4) == 5 and f2(4) == 5)
```

```diagnostic
warning[W0011]: Bitwise AND with 0 ('x&0') always evaluates to 0
  --> <input>:1:36
   |
 1 | def f1 = fn (x: int): int -> ((if (x & 0) < 1 then (1) else (0)) + (if (x & 0) < 0 then (2) else (0)) + (if (x & 0) <= 0 then (4) else (0)) + (if (x & 0) <= -1 then (8) else (0)))
   |                                    ^^^^^ always evaluates to 0

warning[W0011]: Bitwise AND with 0 ('x&0') always evaluates to 0
  --> <input>:1:73
   |
 1 | def f1 = fn (x: int): int -> ((if (x & 0) < 1 then (1) else (0)) + (if (x & 0) < 0 then (2) else (0)) + (if (x & 0) <= 0 then (4) else (0)) + (if (x & 0) <= -1 then (8) else (0)))
   |                                                                         ^^^^^ always evaluates to 0

warning[W0011]: Bitwise AND with 0 ('x&0') always evaluates to 0
  --> <input>:1:110
   |
 1 | def f1 = fn (x: int): int -> ((if (x & 0) < 1 then (1) else (0)) + (if (x & 0) < 0 then (2) else (0)) + (if (x & 0) <= 0 then (4) else (0)) + (if (x & 0) <= -1 then (8) else (0)))
   |                                                                                                              ^^^^^ always evaluates to 0

warning[W0011]: Bitwise AND with 0 ('x&0') always evaluates to 0
  --> <input>:1:148
   |
 1 | def f1 = fn (x: int): int -> ((if (x & 0) < 1 then (1) else (0)) + (if (x & 0) < 0 then (2) else (0)) + (if (x & 0) <= 0 then (4) else (0)) + (if (x & 0) <= -1 then (8) else (0)))
   |                                                                                                                                                    ^^^^^ always evaluates to 0

warning[W0011]: Bitwise AND with 0 ('x&0') always evaluates to 0
  --> <input>:2:36
   |
 2 | def f2 = fn (x: int): int -> ((if (x & 0) > -1 then (1) else (0)) + (if (x & 0) > 0 then (2) else (0)) + (if (x & 0) >= 0 then (4) else (0)) + (if (x & 0) >= 1 then (8) else (0)))
   |                                    ^^^^^ always evaluates to 0

warning[W0011]: Bitwise AND with 0 ('x&0') always evaluates to 0
  --> <input>:2:74
   |
 2 | def f2 = fn (x: int): int -> ((if (x & 0) > -1 then (1) else (0)) + (if (x & 0) > 0 then (2) else (0)) + (if (x & 0) >= 0 then (4) else (0)) + (if (x & 0) >= 1 then (8) else (0)))
   |                                                                          ^^^^^ always evaluates to 0

warning[W0011]: Bitwise AND with 0 ('x&0') always evaluates to 0
  --> <input>:2:111
   |
 2 | def f2 = fn (x: int): int -> ((if (x & 0) > -1 then (1) else (0)) + (if (x & 0) > 0 then (2) else (0)) + (if (x & 0) >= 0 then (4) else (0)) + (if (x & 0) >= 1 then (8) else (0)))
   |                                                                                                               ^^^^^ always evaluates to 0

warning[W0011]: Bitwise AND with 0 ('x&0') always evaluates to 0
  --> <input>:2:149
   |
 2 | def f2 = fn (x: int): int -> ((if (x & 0) > -1 then (1) else (0)) + (if (x & 0) > 0 then (2) else (0)) + (if (x & 0) >= 0 then (4) else (0)) + (if (x & 0) >= 1 then (8) else (0)))
   |                                                                                                                                                     ^^^^^ always evaluates to 0
```

```hir
;; hir -O0 fn=f1
fn f1 (x:int) -> int {nothrow unique}
  (+:int (+:int (+:int (if (<:bool (&:int var(x) 0:int) 1:int) (block 1:int) (block 0:int)) (if (<:bool (&:int var(x) 0:int) 0:int) (block 2:int) (block 0:int))) (if (<=:bool (&:int var(x) 0:int) 0:int) (block 4:int) (block 0:int))) (if (<=:bool (&:int var(x) 0:int) -1:int) (block 8:int) (block 0:int)))
```

```hir
;; hir -O1 fn=f1
fn f1 (x:int) -> int {nothrow unique}
  5:int
```

```hir
;; hir -O2 fn=f1
fn f1 (x:int) -> int {nothrow unique}
  5:int
```

## ENodeConstFolder: rewrite-produced int equality and inequality outcomes

```babble
# skip babblebabble: expects front-end warnings
def foldNeq = fn (x: int): int -> ((if (x & 0) != 0 then (1) else (0)) + (if (x & 0) != 1 then (2) else (0)) + (if (x & 0) == 0 then (4) else (0)) + (if (x & 0) == 1 then (8) else (0)))
assert(foldNeq(9) == 6)
```

```diagnostic
warning[W0011]: Bitwise AND with 0 ('x&0') always evaluates to 0
  --> <input>:1:41
   |
 1 | def foldNeq = fn (x: int): int -> ((if (x & 0) != 0 then (1) else (0)) + (if (x & 0) != 1 then (2) else (0)) + (if (x & 0) == 0 then (4) else (0)) + (if (x & 0) == 1 then (8) else (0)))
   |                                         ^^^^^ always evaluates to 0

warning[W0011]: Impossible bitmask comparison: (x & 0) can never equal 1 (always true for '!=')
  --> <input>:1:78
   |
 1 | def foldNeq = fn (x: int): int -> ((if (x & 0) != 0 then (1) else (0)) + (if (x & 0) != 1 then (2) else (0)) + (if (x & 0) == 0 then (4) else (0)) + (if (x & 0) == 1 then (8) else (0)))
   |                                                                              ^^^^^^^^^^^^ bitmask excludes bits required by 1

warning[W0011]: Bitwise AND with 0 ('x&0') always evaluates to 0
  --> <input>:1:79
   |
 1 | def foldNeq = fn (x: int): int -> ((if (x & 0) != 0 then (1) else (0)) + (if (x & 0) != 1 then (2) else (0)) + (if (x & 0) == 0 then (4) else (0)) + (if (x & 0) == 1 then (8) else (0)))
   |                                                                               ^^^^^ always evaluates to 0

warning[W0011]: Bitwise AND with 0 ('x&0') always evaluates to 0
  --> <input>:1:117
   |
 1 | def foldNeq = fn (x: int): int -> ((if (x & 0) != 0 then (1) else (0)) + (if (x & 0) != 1 then (2) else (0)) + (if (x & 0) == 0 then (4) else (0)) + (if (x & 0) == 1 then (8) else (0)))
   |                                                                                                                     ^^^^^ always evaluates to 0

warning[W0011]: Impossible bitmask comparison: (x & 0) can never equal 1 (always false for '==')
  --> <input>:1:154
   |
 1 | def foldNeq = fn (x: int): int -> ((if (x & 0) != 0 then (1) else (0)) + (if (x & 0) != 1 then (2) else (0)) + (if (x & 0) == 0 then (4) else (0)) + (if (x & 0) == 1 then (8) else (0)))
   |                                                                                                                                                          ^^^^^^^^^^^^ bitmask excludes bits required by 1

warning[W0011]: Bitwise AND with 0 ('x&0') always evaluates to 0
  --> <input>:1:155
   |
 1 | def foldNeq = fn (x: int): int -> ((if (x & 0) != 0 then (1) else (0)) + (if (x & 0) != 1 then (2) else (0)) + (if (x & 0) == 0 then (4) else (0)) + (if (x & 0) == 1 then (8) else (0)))
   |                                                                                                                                                           ^^^^^ always evaluates to 0
```

```hir
;; hir -O0 fn=foldNeq
fn foldNeq (x:int) -> int {nothrow unique}
  (+:int (+:int (+:int (if (!=:bool (&:int var(x) 0:int) 0:int) (block 1:int) (block 0:int)) (if (!=:bool (&:int var(x) 0:int) 1:int) (block 2:int) (block 0:int))) (if (==:bool (&:int var(x) 0:int) 0:int) (block 4:int) (block 0:int))) (if (==:bool (&:int var(x) 0:int) 1:int) (block 8:int) (block 0:int)))
```

```hir
;; hir -O1 fn=foldNeq
fn foldNeq (x:int) -> int {nothrow unique}
  6:int
```

```hir
;; hir -O2 fn=foldNeq
fn foldNeq (x:int) -> int {nothrow unique}
  6:int
```

## ENodeConstFolder: rewrite-produced long bitwise, shifts, and floor div/mod

```babble
# skip babblebabble: expects front-end warnings
def foldLong = fn (l: long): long -> (
    ~(l & 0L) + (((l & 0L) + 10L) // 3L) + (((l & 0L) + 10L) % 3L) +
        (((l & 0L) + 7L) & 3L) + (((l & 0L) + 4L) | 2L) + (((l & 0L) + 5L) ^ 3L) +
        (((l & 0L) + 1L) << 3) + (((l & 0L) + 16L) >> 2) + (((l & 0L) - 4L) >>> 2)
)
assert(foldLong(9L) == 30L + (-4L >>> 2))
```

```diagnostic
warning[W0011]: Bitwise AND with 0 ('l&0L') always evaluates to 0
  --> <input>:2:7
   |
 2 |     ~(l & 0L) + (((l & 0L) + 10L) // 3L) + (((l & 0L) + 10L) % 3L) +
   |       ^^^^^^ always evaluates to 0

warning[W0011]: Bitwise AND with 0 ('l&0L') always evaluates to 0
  --> <input>:2:20
   |
 2 |     ~(l & 0L) + (((l & 0L) + 10L) // 3L) + (((l & 0L) + 10L) % 3L) +
   |                    ^^^^^^ always evaluates to 0

warning[W0011]: Bitwise AND with 0 ('l&0L') always evaluates to 0
  --> <input>:2:47
   |
 2 |     ~(l & 0L) + (((l & 0L) + 10L) // 3L) + (((l & 0L) + 10L) % 3L) +
   |                                               ^^^^^^ always evaluates to 0

warning[W0011]: Bitwise AND with 0 ('l&0L') always evaluates to 0
  --> <input>:3:12
   |
 3 |         (((l & 0L) + 7L) & 3L) + (((l & 0L) + 4L) | 2L) + (((l & 0L) + 5L) ^ 3L) +
   |            ^^^^^^ always evaluates to 0

warning[W0011]: Bitwise AND with 0 ('l&0L') always evaluates to 0
  --> <input>:3:37
   |
 3 |         (((l & 0L) + 7L) & 3L) + (((l & 0L) + 4L) | 2L) + (((l & 0L) + 5L) ^ 3L) +
   |                                     ^^^^^^ always evaluates to 0

warning[W0011]: Bitwise AND with 0 ('l&0L') always evaluates to 0
  --> <input>:3:62
   |
 3 |         (((l & 0L) + 7L) & 3L) + (((l & 0L) + 4L) | 2L) + (((l & 0L) + 5L) ^ 3L) +
   |                                                              ^^^^^^ always evaluates to 0

warning[W0011]: Bitwise AND with 0 ('l&0L') always evaluates to 0
  --> <input>:4:12
   |
 4 |         (((l & 0L) + 1L) << 3) + (((l & 0L) + 16L) >> 2) + (((l & 0L) - 4L) >>> 2)
   |            ^^^^^^ always evaluates to 0

warning[W0011]: Bitwise AND with 0 ('l&0L') always evaluates to 0
  --> <input>:4:37
   |
 4 |         (((l & 0L) + 1L) << 3) + (((l & 0L) + 16L) >> 2) + (((l & 0L) - 4L) >>> 2)
   |                                     ^^^^^^ always evaluates to 0

warning[W0011]: Bitwise AND with 0 ('l&0L') always evaluates to 0
  --> <input>:4:63
   |
 4 |         (((l & 0L) + 1L) << 3) + (((l & 0L) + 16L) >> 2) + (((l & 0L) - 4L) >>> 2)
   |                                                               ^^^^^^ always evaluates to 0
```

```hir
;; hir -O0 fn=foldLong
fn foldLong (l:long) -> long {nothrow unique}
  (+:long (+:long (+:long (+:long (+:long (+:long (+:long (+:long (bitnot (&:long var(l) 0:long)) (//:long (+:long (&:long var(l) 0:long) 10:long) 3:long)) (%:long (+:long (&:long var(l) 0:long) 10:long) 3:long)) (&:long (+:long (&:long var(l) 0:long) 7:long) 3:long)) (|:long (+:long (&:long var(l) 0:long) 4:long) 2:long)) (^:long (+:long (&:long var(l) 0:long) 5:long) 3:long)) (<<:long (+:long (&:long var(l) 0:long) 1:long) 3:int)) (>>:long (+:long (&:long var(l) 0:long) 16:long) 2:int)) (>>>:long (-:long (&:long var(l) 0:long) 4:long) 2:int))
```

```hir
;; hir -O1 fn=foldLong
fn foldLong (l:long) -> long {nothrow unique}
  4611686018427387933:long
```

```hir
;; hir -O2 fn=foldLong
fn foldLong (l:long) -> long {nothrow unique}
  4611686018427387933:long
```

## ENodeConstFolder: long div/mod-by-zero guards and bool xor/equality folding

```babble
# skip babblebabble: expects front-end warnings
def foldLongZero = fn (l: long): long -> (try (((l & 0L) + 10L) // (l & 0L)) catch _ (try (((l & 0L) + 10L) % (l & 0L)) catch _ (88L)))
def foldBool = fn (x: int): bool -> (((x == x) ^ false) and not ((x == x) ^ true) and ((x == x) == true) and ((x == x) != false))
assert(foldLongZero(9L) == 88L and foldBool(3))
```

```diagnostic
warning[W0011]: Bitwise AND with 0 ('l&0L') always evaluates to 0
  --> <input>:1:50
   |
 1 | def foldLongZero = fn (l: long): long -> (try (((l & 0L) + 10L) // (l & 0L)) catch _ (try (((l & 0L) + 10L) % (l & 0L)) catch _ (88L)))
   |                                                  ^^^^^^ always evaluates to 0

warning[W0011]: Bitwise AND with 0 ('l&0L') always evaluates to 0
  --> <input>:1:69
   |
 1 | def foldLongZero = fn (l: long): long -> (try (((l & 0L) + 10L) // (l & 0L)) catch _ (try (((l & 0L) + 10L) % (l & 0L)) catch _ (88L)))
   |                                                                     ^^^^^^ always evaluates to 0

warning[W0011]: Bitwise AND with 0 ('l&0L') always evaluates to 0
  --> <input>:1:94
   |
 1 | def foldLongZero = fn (l: long): long -> (try (((l & 0L) + 10L) // (l & 0L)) catch _ (try (((l & 0L) + 10L) % (l & 0L)) catch _ (88L)))
   |                                                                                              ^^^^^^ always evaluates to 0

warning[W0011]: Bitwise AND with 0 ('l&0L') always evaluates to 0
  --> <input>:1:112
   |
 1 | def foldLongZero = fn (l: long): long -> (try (((l & 0L) + 10L) // (l & 0L)) catch _ (try (((l & 0L) + 10L) % (l & 0L)) catch _ (88L)))
   |                                                                                                                ^^^^^^ always evaluates to 0

warning[W0013]: Self-comparison using '==' ('x')
  --> <input>:2:40
   |
 2 | def foldBool = fn (x: int): bool -> (((x == x) ^ false) and not ((x == x) ^ true) and ((x == x) == true) and ((x == x) != false))
   |                                        ^^^^^^ both sides of '==' are identical

warning[W0013]: Self-comparison using '==' ('x')
  --> <input>:2:67
   |
 2 | def foldBool = fn (x: int): bool -> (((x == x) ^ false) and not ((x == x) ^ true) and ((x == x) == true) and ((x == x) != false))
   |                                                                   ^^^^^^ both sides of '==' are identical

warning[W0013]: Self-comparison using '==' ('x')
  --> <input>:2:89
   |
 2 | def foldBool = fn (x: int): bool -> (((x == x) ^ false) and not ((x == x) ^ true) and ((x == x) == true) and ((x == x) != false))
   |                                                                                         ^^^^^^ both sides of '==' are identical

warning[W0013]: Self-comparison using '==' ('x')
  --> <input>:2:112
   |
 2 | def foldBool = fn (x: int): bool -> (((x == x) ^ false) and not ((x == x) ^ true) and ((x == x) == true) and ((x == x) != false))
   |                                                                                                                ^^^^^^ both sides of '==' are identical
```

```hir
;; hir -O0 fn=foldBool
fn foldBool (x:int) -> bool {nothrow unique}
  (and (and (and (^:bool (==:bool var(x) var(x)) false:bool) (not (^:bool (==:bool var(x) var(x)) true:bool))) (==:bool (==:bool var(x) var(x)) true:bool)) (!=:bool (==:bool var(x) var(x)) false:bool))
```

```hir
;; hir -O1 fn=foldBool
fn foldBool (x:int) -> bool {nothrow unique}
  true:bool
```

```hir
;; hir -O2 fn=foldBool
fn foldBool (x:int) -> bool {nothrow unique}
  true:bool
```

## Left-constant subtraction gathering and DIV/SHR HIR rebuild at -O1

```babble
def subAndRebuild = fn (x: int, y: int, k: int): int -> (((20 - x) + 5) + ((20 - x) - 5) + ((x - y) - x) + ((x + 0) // y) + ((x + 0) >> k))
assert(subAndRebuild(8, 2, 1) == 30)
```

```hir
;; hir -O0 fn=subAndRebuild
fn subAndRebuild (x:int, y:int, k:int) -> int {pure unique}
  (+:int (+:int (+:int (+:int (+:int (-:int 20:int var(x)) 5:int) (-:int (-:int 20:int var(x)) 5:int)) (-:int (-:int var(x) var(y)) var(x))) (//:int (+:int var(x) 0:int) var(y))) (>>:int (+:int var(x) 0:int) var(k)))
```

```hir
;; hir -O1 fn=subAndRebuild
fn subAndRebuild (x:int, y:int, k:int) -> int {pure unique}
  (+:int (+:int (-:int (+:int (-:int 25:int var(x)) (-:int 15:int var(x))) var(y)) (//:int var(x) var(y))) (>>:int var(x) var(k)))
```

```hir
;; hir -O2 fn=subAndRebuild
fn subAndRebuild (x:int, y:int, k:int) -> int {pure unique}
  (+:int (+:int (-:int (+:int (-:int 25:int var(x)) (-:int 15:int var(x))) var(y)) (//:int var(x) var(y))) (>>:int var(x) var(k)))
```

## ConversionRules: primitive narrows across byte, short, long, float, and char

```babble
# skip interpreter-lean: unsupported: float literal
def narrowAll = fn (a: any, b: any, c: any, d: any, e: any): double -> (
    (if a is byte then (a) else (0)) + (if b is short then (b) else (0)) +
        (if c is long then (c) else (0L)) + (if d is float then (d) else (0.0f)) +
        (if e is char and e == 'a' then (1) else (0))
)
assert(narrowAll(byte(1), short(2), 3L, 4.0f, 'a') == 11.0)
```

```hir
;; hir -O0 fn=narrowAll
fn narrowAll (a:obj, b:obj, c:obj, d:obj, e:obj) -> double {nothrow unique}
  (widen[double] (+:float (+:float (convert[float] (+:long (convert[long] (+:int (if (is var(a) byte) (widen[int] (block (narrow.is[byte] var(a)))) (block 0:int)) (if (is var(b) short) (widen[int] (block (narrow.is[short] var(b)))) (block 0:int)))) (if (is var(c) long) (block (narrow.is[long] var(c))) (block 0:long)))) (if (is var(d) float) (block (narrow.is[float] var(d))) (block 0.0:float))) (convert[float] (if (and (is var(e) char) (==:bool (narrow.is[char] var(e)) 'a')) (block 1:int) (block 0:int)))))
```

```hir
;; hir -O1 fn=narrowAll
fn narrowAll (a:obj, b:obj, c:obj, d:obj, e:obj) -> double {nothrow unique}
  (widen[double] (+:float (+:float (convert[float] (+:long (convert[long] (+:int (if (is var(a) byte) (widen[int] (narrow.is[byte] var(a))) 0:int) (if (is var(b) short) (widen[int] (narrow.is[short] var(b))) 0:int))) (if (is var(c) long) (narrow.is[long] var(c)) 0:long))) (if (is var(d) float) (narrow.is[float] var(d)) 0.0:float)) (convert[float] (if (and (is var(e) char) (==:bool (narrow.is[char] var(e)) 'a')) 1:int 0:int))))
```

```hir
;; hir -O2 fn=narrowAll
fn narrowAll (a:obj, b:obj, c:obj, d:obj, e:obj) -> double {nothrow unique}
  (widen[double] (+:float (+:float (convert[float] (+:long (convert[long] (+:int (if (is var(a) byte) (widen[int] (narrow.is[byte] var(a))) 0:int) (if (is var(b) short) (widen[int] (narrow.is[short] var(b))) 0:int))) (if (is var(c) long) (narrow.is[long] var(c)) 0:long))) (if (is var(d) float) (narrow.is[float] var(d)) 0.0:float)) (convert[float] (if (and (is var(e) char) (==:bool (narrow.is[char] var(e)) 'a')) 1:int 0:int))))
```

## ConversionRules: multi-step widening chains across byte, short, int, long, and double

```babble
# skip interpreter-lean: unsupported: type byte
def widenChain = fn (b: byte, s: short, i: int): double -> (
    def bi: int = b
    def bl: long = bi
    def si: int = s
    def sd: double = si
    def il: long = i
    bl + sd + il
)
assert(widenChain(byte(2), short(3), 4) == 9.0)
```

```hir
;; hir -O0 fn=widenChain
fn widenChain (b:byte, s:short, i:int) -> double {nothrow unique}
  (def bi (widen[int] var(b)))
  (def bl (widen[long] var(bi)))
  (def si (widen[int] var(s)))
  (def sd (widen[double] var(si)))
  (def il (widen[long] var(i)))
  (+:double (+:double (convert[double] var(bl)) var(sd)) (convert[double] var(il)))
```

```hir
;; hir -O1 fn=widenChain
fn widenChain (b:byte, s:short, i:int) -> double {nothrow unique}
  (def bi (widen[int] var(b)))
  (def bl (widen[long] var(bi)))
  (def si (widen[int] var(s)))
  (def sd (widen[double] var(si)))
  (def il (widen[long] var(i)))
  (+:double (+:double (convert[double] var(bl)) var(sd)) (convert[double] var(il)))
```

```hir
;; hir -O2 fn=widenChain
fn widenChain (b:byte, s:short, i:int) -> double {nothrow unique}
  (def bl (widen[long] var(b)))
  (def sd (widen[double] var(s)))
  (def il (widen[long] var(i)))
  (+:double (+:double (convert[double] var(bl)) var(sd)) (convert[double] var(il)))
```

## ConversionRules: box-unbox roundtrips across byte, short, long, float, and char

```babble
# skip interpreter-lean: unsupported: float literal
def boxRound = fn (b: byte, s: short, l: long, f: float, c: char): int -> (
    def ab: any = b; def as_: any = s; def al: any = l; def af: any = f; def ac: any = c
    (ab as byte) + (as_ as short) + (if (al as long) == l then (1) else (0)) +
        (if (af as float) == f then (1) else (0)) + (if (ac as char) == c then (1) else (0))
)
assert(boxRound(byte(2), short(3), 4L, 5.0f, 'z') == 8)
```

```hir
;; hir -O0 fn=boxRound
fn boxRound (b:byte, s:short, l:long, f:float, c:char) -> int {pure unique}
  (def ab (box var(b)))
  (def as_ (box var(s)))
  (def al (box var(l)))
  (def af (box var(f)))
  (def ac (box var(c)))
  (+:int (+:int (+:int (+:int (convert[int] (as var(ab) byte|byte|)) (convert[int] (as var(as_) short|short|))) (if (==:bool (as var(al) long|long|) var(l)) (block 1:int) (block 0:int))) (if (==:bool (as var(af) float|float|) var(f)) (block 1:int) (block 0:int))) (if (==:bool (as var(ac) char|char|) var(c)) (block 1:int) (block 0:int)))
```

```hir
;; hir -O1 fn=boxRound
fn boxRound (b:byte, s:short, l:long, f:float, c:char) -> int {pure unique}
  (def ab (box var(b)))
  (def as_ (box var(s)))
  (def al (box var(l)))
  (def af (box var(f)))
  (def ac (box var(c)))
  (+:int (+:int (+:int (+:int (convert[int] (as var(ab) byte|byte|)) (convert[int] (as var(as_) short|short|))) (if (==:bool (as var(al) long|long|) var(l)) 1:int 0:int)) (if (==:bool (as var(af) float|float|) var(f)) 1:int 0:int)) (if (==:bool (as var(ac) char|char|) var(c)) 1:int 0:int))
```

```hir
;; hir -O2 fn=boxRound
fn boxRound (b:byte, s:short, l:long, f:float, c:char) -> int {pure unique}
  (+:int (+:int (+:int (convert[int] var(b)) (convert[int] var(s))) (if (==:bool var(f) var(f)) 1:int 0:int)) 2:int)
```

## ConversionRules: scoped NonNull elimination after prior check or narrow

```babble
# skip interpreter-lean: unsupported: non-null assertion '!'
def nonNullElim = fn (s: string?): int -> (
    def a = s!
    def b = s!
    a.length() + b.length()
)
assert(nonNullElim("abc") == 6 and try (nonNullElim(null)) catch _ (-1) == -1)
```

```hir
;; hir -O0 fn=nonNullElim
fn nonNullElim (s:obj) -> int {pure unique}
  (def a (nonnull var(s)))
  (def b (nonnull var(s)))
  (+:int (jcall String.length var(a)) (jcall String.length var(b)))
```

```hir
;; hir -O1 fn=nonNullElim
fn nonNullElim (s:obj) -> int {pure unique}
  (def a (nonnull var(s)))
  (def b (nonnull var(s)))
  (+:int (jcall String.length var(a)) (jcall String.length var(b)))
```

```hir
;; hir -O2 fn=nonNullElim
fn nonNullElim (s:obj) -> int {pure unique}
  (def a (nonnull var(s)))
  (+:int (jcall String.length var(a)) (jcall String.length var(s)))
```

## ConversionRules: NonNull elimination preserves stringType for STR_ADD gathering

```babble
# skip interpreter-lean: unsupported: non-null assertion '!'
def nonNullStrAdd = fn (s: string?): string -> (
    def a = s!
    a + ((s! + "x") + "y")
)
assert(nonNullStrAdd("hi") == "hihixy")
assert(try (nonNullStrAdd(null); false) catch _ (true))
```

```hir
;; hir -O0 fn=nonNullStrAdd
fn nonNullStrAdd (s:obj) -> obj {pure unique}
  (def a (nonnull var(s)))
  (+:obj var(a) (+:obj (+:obj (nonnull var(s)) "x") "y"))
```

```hir
;; hir -O1 fn=nonNullStrAdd
fn nonNullStrAdd (s:obj) -> obj {pure unique}
  (def a (nonnull var(s)))
  (+:obj var(a) (+:obj (nonnull var(s)) "xy"))
```

```hir
;; hir -O2 fn=nonNullStrAdd
fn nonNullStrAdd (s:obj) -> obj {pure unique}
  (def a (nonnull var(s)))
  (+:obj var(a) (+:obj var(s) "xy"))
```

## Scoped branch equality: const-left, var-to-const, not-eq else, and discrete kinds

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: unsupported: char literal
def brEq = fn (a: int, b: int, ch: char, l: long, f: bool): long -> (
    def k = 7
    (if 5 == a then (a + 1) else (0)) + (if a == k then (a + 2) else (0)) +
        (if not (a == b) then (0) else (a - b)) + (if ch == 'x' and ch == 'x' then (1) else (0)) +
        (if l == 10L then (l + 1L) else (0L)) + (if f == true and f then (1) else (0))
)
assert(brEq(5, 5, 'x', 10L, true) == 19L)
```

```diagnostic
warning[W0013]: Identical operands on 'and' ('ch=='x'')
  --> <input>:4:55
   |
 4 |         (if not (a == b) then (0) else (a - b)) + (if ch == 'x' and ch == 'x' then (1) else (0)) +
   |                                                       ^^^^^^^^^^^^^^^^^^^^^^^ duplicate 'and' operand
```

```hir
;; hir -O0 fn=brEq
fn brEq (a:int, b:int, ch:char, l:long, f:bool) -> long {nothrow unique}
  (def k 7:int)
  (+:long (+:long (convert[long] (+:int (+:int (+:int (if (==:bool 5:int var(a)) (block (+:int var(a) 1:int)) (block 0:int)) (if (==:bool var(a) var(k)) (block (+:int var(a) 2:int)) (block 0:int))) (if (not (==:bool var(a) var(b))) (block 0:int) (block (-:int var(a) var(b))))) (if (and (==:bool var(ch) 'x') (==:bool var(ch) 'x')) (block 1:int) (block 0:int)))) (if (==:bool var(l) 10:long) (block (+:long var(l) 1:long)) (block 0:long))) (convert[long] (if (and (==:bool var(f) true:bool) var(f)) (block 1:int) (block 0:int))))
```

```hir
;; hir -O1 fn=brEq
fn brEq (a:int, b:int, ch:char, l:long, f:bool) -> long {nothrow unique}
  (+:long (+:long (convert[long] (+:int (+:int (+:int (if (==:bool 5:int var(a)) (+:int var(a) 1:int) 0:int) (if (==:bool var(a) 7:int) (+:int var(a) 2:int) 0:int)) (if (!=:bool var(a) var(b)) 0:int (-:int var(a) var(b)))) (if (and (==:bool var(ch) 'x') (==:bool var(ch) 'x')) 1:int 0:int))) (if (==:bool var(l) 10:long) (+:long var(l) 1:long) 0:long)) (convert[long] (if (and var(f) var(f)) 1:int 0:int)))
```

```hir
;; hir -O2 fn=brEq
fn brEq (a:int, b:int, ch:char, l:long, f:bool) -> long {nothrow unique}
  (+:long (+:long (convert[long] (+:int (+:int (if (==:bool 5:int var(a)) 6:int 0:int) (if (==:bool var(a) 7:int) 9:int 0:int)) (if (==:bool var(ch) 'x') 1:int 0:int))) (if (==:bool var(l) 10:long) 11:long 0:long)) (convert[long] (if (and var(f) var(f)) 1:int 0:int)))
```

## Zero-net constant cancellation in add/sub chains and wraparound

```babble
def zeroNet = fn (x: int): int -> (
    ((x - 5) + 5) + ((x + 5) - 5) + ((5 - x) + (-5)) + ((5 - x) - 5) + ((x - (-2147483648)) - (-2147483648))
)
assert(zeroNet(10) == 10 and zeroNet(-7) == -7)
```

```hir
;; hir -O0 fn=zeroNet
fn zeroNet (x:int) -> int {nothrow unique}
  (+:int (+:int (+:int (+:int (+:int (-:int var(x) 5:int) 5:int) (-:int (+:int var(x) 5:int) 5:int)) (+:int (-:int 5:int var(x)) -5:int)) (-:int (-:int 5:int var(x)) 5:int)) (-:int (-:int var(x) -2147483648:int) -2147483648:int))
```

```hir
;; hir -O1 fn=zeroNet
fn zeroNet (x:int) -> int {nothrow unique}
  var(x)
```

```hir
;; hir -O2 fn=zeroNet
fn zeroNet (x:int) -> int {nothrow unique}
  var(x)
```

## Non-droppable bitwise self/complement and mixed two-sided bitwise ops

```babble
# skip babblebabble: expects front-end warnings
def bitMix = fn (x: int, y: int, z: int, d: int): int -> (
    ((x & 7) & (y & z)) + ((x & 7) & (y + 1)) + ((10 // d) & (10 // d)) +
        ((10 // d) | (10 // d)) + ((10 // d) ^ (10 // d)) +
        ((10 // d) & ~(10 // d)) + ((10 // d) | ~(10 // d)) + ((10 // d) ^ ~(10 // d))
)
assert(bitMix(5, 3, 1, 2) == 1 + 4 + 5 + 5 + 0 + 0 - 1 - 1)
```

```diagnostic
warning[W0013]: Identical operands on '&' ('10//d')
  --> <input>:2:50
   |
 2 |     ((x & 7) & (y & z)) + ((x & 7) & (y + 1)) + ((10 // d) & (10 // d)) +
   |                                                  ^^^^^^^^^^^^^^^^^^^^^ both operands of '&' are identical

warning[W0013]: Identical operands on '|' ('10//d')
  --> <input>:3:10
   |
 3 |         ((10 // d) | (10 // d)) + ((10 // d) ^ (10 // d)) +
   |          ^^^^^^^^^^^^^^^^^^^^^ both operands of '|' are identical

warning[W0013]: Identical operands on '^' ('10//d')
  --> <input>:3:36
   |
 3 |         ((10 // d) | (10 // d)) + ((10 // d) ^ (10 // d)) +
   |                                    ^^^^^^^^^^^^^^^^^^^^^ both operands of '^' are identical
```

```hir
;; hir -O0 fn=bitMix
fn bitMix (x:int, y:int, z:int, d:int) -> int {pure unique}
  (+:int (+:int (+:int (+:int (+:int (+:int (+:int (&:int (&:int var(x) 7:int) (&:int var(y) var(z))) (&:int (&:int var(x) 7:int) (+:int var(y) 1:int))) (&:int (//:int 10:int var(d)) (//:int 10:int var(d)))) (|:int (//:int 10:int var(d)) (//:int 10:int var(d)))) (^:int (//:int 10:int var(d)) (//:int 10:int var(d)))) (&:int (//:int 10:int var(d)) (bitnot (//:int 10:int var(d))))) (|:int (//:int 10:int var(d)) (bitnot (//:int 10:int var(d))))) (^:int (//:int 10:int var(d)) (bitnot (//:int 10:int var(d)))))
```

```hir
;; hir -O1 fn=bitMix
fn bitMix (x:int, y:int, z:int, d:int) -> int {pure unique}
  (+:int (+:int (+:int (+:int (+:int (+:int (+:int (&:int (&:int var(x) 7:int) (&:int var(y) var(z))) (&:int (&:int var(x) 7:int) (+:int var(y) 1:int))) (&:int (//:int 10:int var(d)) (//:int 10:int var(d)))) (|:int (//:int 10:int var(d)) (//:int 10:int var(d)))) (^:int (//:int 10:int var(d)) (//:int 10:int var(d)))) (&:int (//:int 10:int var(d)) (bitnot (//:int 10:int var(d))))) (|:int (//:int 10:int var(d)) (bitnot (//:int 10:int var(d))))) (^:int (//:int 10:int var(d)) (bitnot (//:int 10:int var(d)))))
```

```hir
;; hir -O2 fn=bitMix
fn bitMix (x:int, y:int, z:int, d:int) -> int {pure unique}
  (block
    (def $cse0 (&:int var(x) 7:int))
    (def $cse1 (//:int 10:int var(d)))
    (+:int (+:int var($cse1) (+:int var($cse1) (+:int (&:int var(z) (&:int var($cse0) var(y))) (&:int var($cse0) (+:int var(y) 1:int))))) -2:int))
```

## Non-droppable bool bitwise ops and constant div/mod-by-zero folding guards

```babble
# skip babblebabble: expects front-end warnings
def bitBoolSafe = fn (d: int): int -> (
    def z = 0
    (if ((10 // d == 5) & (10 // d == 5)) then (1) else (0)) +
        (if ((10 // d == 5) ^ (10 // d == 5)) then (2) else (0)) +
        (try (10 // z) catch e (4)) + (try (10 % z) catch e (8))
)
assert(bitBoolSafe(2) == 13 and try (bitBoolSafe(0)) catch e (-1) == -1)
```

```diagnostic
warning[W0013]: Identical operands on '&' ('10//d==5')
  --> <input>:3:10
   |
 3 |     (if ((10 // d == 5) & (10 // d == 5)) then (1) else (0)) +
   |          ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ both operands of '&' are identical

warning[W0013]: Identical operands on '^' ('10//d==5')
  --> <input>:4:14
   |
 4 |         (if ((10 // d == 5) ^ (10 // d == 5)) then (2) else (0)) +
   |              ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ both operands of '^' are identical

warning[W0016]: Unused catch variable 'e'
  --> <input>:5:24
   |
 5 |         (try (10 // z) catch e (4)) + (try (10 % z) catch e (8))
   |                        ^^^^^^^^^^^ caught exception binding is never read
   |
   = help: replace 'catch e' with 'catch _' or omit the binding name

warning[W0016]: Unused catch variable 'e'
  --> <input>:5:53
   |
 5 |         (try (10 // z) catch e (4)) + (try (10 % z) catch e (8))
   |                                                     ^^^^^^^^^^^ caught exception binding is never read
   |
   = help: replace 'catch e' with 'catch _' or omit the binding name

warning[W0016]: Unused catch variable 'e'
  --> <input>:7:54
   |
 7 | assert(bitBoolSafe(2) == 13 and try (bitBoolSafe(0)) catch e (-1) == -1)
   |                                                      ^^^^^^^^^^^^ caught exception binding is never read
   |
   = help: replace 'catch e' with 'catch _' or omit the binding name
```

```hir
;; hir -O0 fn=bitBoolSafe
fn bitBoolSafe (d:int) -> int {pure unique}
  (def z 0:int)
  (block
    (def $try0
      (block
        (def $try2 (+:int (if (&:bool (==:bool (//:int 10:int var(d)) 5:int) (==:bool (//:int 10:int var(d)) 5:int)) (block 1:int) (block 0:int)) (if (^:bool (==:bool (//:int 10:int var(d)) 5:int) (==:bool (//:int 10:int var(d)) 5:int)) (block 2:int) (block 0:int))))
        (def $try3
          (try
            (block
              (//:int 10:int var(z)))
            (catch e#1
              4:int)))
        (+:int var($try2) var($try3))))
    (def $try1
      (try
        (block
          (%:int 10:int var(z)))
        (catch e#2
          8:int)))
    (+:int var($try0) var($try1)))
```

```hir
;; hir -O1 fn=bitBoolSafe
fn bitBoolSafe (d:int) -> int {pure unique}
  (block
    (def $try0
      (block
        (def $try2 (+:int (if (&:bool (==:bool (//:int 10:int var(d)) 5:int) (==:bool (//:int 10:int var(d)) 5:int)) 1:int 0:int) (if (^:bool (==:bool (//:int 10:int var(d)) 5:int) (==:bool (//:int 10:int var(d)) 5:int)) 2:int 0:int)))
        (def $try3
          (try
            (block
              (throw (jnew ArithmeticException "/ by zero")))
            (catch e#1
              4:int)))
        (+:int var($try2) var($try3))))
    (def $try1
      (try
        (block
          (throw (jnew ArithmeticException "/ by zero")))
        (catch e#2
          8:int)))
    (+:int var($try0) var($try1)))
```

```hir
;; hir -O2 fn=bitBoolSafe
fn bitBoolSafe (d:int) -> int {pure unique}
  (block
    (def $cse0 (//:int 10:int var(d)))
    (def $cse1 (==:bool var($cse0) 5:int))
    (block
      (def $try0
        (block
          (def $try2 (if var($cse1) 1:int 0:int))
          (def $try3
            (try
              (block
                (throw (jnew ArithmeticException "/ by zero")))
              (catch e#1
                4:int)))
          (+:int var($try2) var($try3))))
      (def $try1
        (try
          (block
            (throw (jnew ArithmeticException "/ by zero")))
          (catch e#2
            8:int)))
      (+:int var($try0) var($try1))))
```

## Constant match folding with ranges, ors, bindings, and guards

```babble
# skip interpreter-lean: unsupported: char literal
def matchFold = fn (): double -> (
    def a: double = (match 2 case 1 then (1) case 2 or 3 then (20) else (0))
    def b = (match "hi" case "no" then (1) case "hi" then (2) else (0))
    def c = (match 'z' case 'a'..'m' then (1) case 'z' then (3) else (0))
    def d = (match 9L case 1L then (1) else def x (int(x)))
    a + b + c + d
)
assert(matchFold() == 34.0)
```

```hir
;; hir -O0 fn=matchFold
fn matchFold () -> double {pure unique}
  (def a
    (match 2:int
      (case 1:int (widen[double] (block 1:int)))
      (case (or 2:int 3:int) (widen[double] (block 20:int)))
      (else (widen[double] (block 0:int)))))
  (def b
    (match "hi"
      (case "no" (block 1:int))
      (case "hi" (block 2:int))
      (else (block 0:int))))
  (def c
    (match 'z'
      (case (range-pat .. 'a' 'm') (block 1:int))
      (case 'z' (block 3:int))
      (else (block 0:int))))
  (def d
    (match 9:long
      (case 1:long (block 1:int))
      (else x (block (convert.checked[int] var(x))))))
  (+:double (+:double (+:double var(a) (convert[double] var(b))) (convert[double] var(c))) (convert[double] var(d)))
```

```hir
;; hir -O1 fn=matchFold
fn matchFold () -> double {pure unique}
  (def d
    (block
      (def x 9:long)
      9:int))
  (+:double 25.0:double (convert[double] var(d)))
```

```hir
;; hir -O2 fn=matchFold
fn matchFold () -> double {pure unique}
  34.0:double
```

## Constant match with guarded range, double, and bool patterns

```babble
# skip interpreter-lean: unsupported: 'match'
def matchGuard = fn (): int -> (
    def a = (match 5 case 1..10 if false then (1) case 1..10 if true then (7) else (0))
    def b = (match 1.5 case 0.5 then (1) case 1.5 then (4) else (0))
    def c = (match true case false then (1) case true then (5))
    a + b + c
)
assert(matchGuard() == 16)
```

```hir
;; hir -O0 fn=matchGuard
fn matchGuard () -> int {nothrow unique}
  (def a
    (match 5:int
      (case (range-pat .. 1:int 10:int) if false:bool (block 1:int))
      (case (range-pat .. 1:int 10:int) if true:bool (block 7:int))
      (else (block 0:int))))
  (def b
    (match 1.5:double
      (case 0.5:double (block 1:int))
      (case 1.5:double (block 4:int))
      (else (block 0:int))))
  (def c
    (match true:bool
      (case false:bool (block 1:int))
      (case true:bool (block 5:int))))
  (+:int (+:int var(a) var(b)) var(c))
```

```hir
;; hir -O1 fn=matchGuard
fn matchGuard () -> int {nothrow unique}
  16:int
```

```hir
;; hir -O2 fn=matchGuard
fn matchGuard () -> int {nothrow unique}
  16:int
```

## Constant-condition branch adaptation across primitive, widened, and nullable types

```babble
# skip verifier-lean: outside the fragment: comparison with null
def adaptIf = fn (x: int): double -> (
    def a: double = (if true then (1) else (2.5))
    def b: double = (if true then (x) else (x + 1)) + 1.0
    def c: any = (if true then ("hi") else (1))
    def d: string? = (if true then (null) else ("no"))
    a + b + (if c == "hi" and d == null then (3.0) else (0.0))
)
assert(adaptIf(4) == 9.0)
```

```hir
;; hir -O0 fn=adaptIf
fn adaptIf (x:int) -> double {pure unique}
  (def a (if true:bool (widen[double] (block 1:int)) (block 2.5:double)))
  (def b (+:double (convert[double] (if true:bool (block var(x)) (block (+:int var(x) 1:int)))) 1.0:double))
  (def c (if true:bool (block "hi") (box (block 1:int))))
  (def d (if true:bool (block null) (block "no")))
  (+:double (+:double var(a) var(b)) (if (and (==:bool var(c) "hi") (==:bool var(d) null)) (block 3.0:double) (block 0.0:double)))
```

```hir
;; hir -O1 fn=adaptIf
fn adaptIf (x:int) -> double {pure unique}
  (def b (+:double (convert[double] var(x)) 1.0:double))
  (+:double (+:double 1.0:double var(b)) (if (==:bool null null) 3.0:double 0.0:double))
```

```hir
;; hir -O2 fn=adaptIf
fn adaptIf (x:int) -> double {pure unique}
  (def b (+:double (convert[double] var(x)) 1.0:double))
  (+:double (+:double 1.0:double var(b)) (if (==:bool null null) 3.0:double 0.0:double))
```
