# Flagset adversarial soundness tests (`BIP082`, `BIP032`)

References: `BIP082` (distinct enum-typed flagsets, non-equivalence with raw integers, runtime `as` cast rejection, immutability, `Send`/`Sync` safety, bit-31/bit-63 sign-extension safety, and out-of-mask bit rejection).

```babble
# babble preamble
def A = enum ( def X; def Y )
def B = enum ( def X; def Y )
def Hi32 = enum of int (
    def LO = 1
    def HI = 0x8000_0000
)
def Hi64 = enum of long (
    def LO = 1L
    def HI = 1L << 63
)
```

```skip
interpreter-lean: unsupported: flagset
```

## Distinct enum flagsets are never equal even with identical bit patterns

```babble
def a: any = flagset(A.X)
def b: any = flagset(B.X)
def ea: any = flagset of A ()
def eb: any = flagset of B ()
def zero: any = 0
def one: any = 1
assert(a != b and not same(a, b))
assert(ea != eb and ea != zero and a != one)
assert(not flagset(A.X).equals(b))
```

## Casting any flagset to another flagset type throws Type error

```babble
def x: any = flagset(A.X)
def bad = x as flagset of B
```

```error
Type error: expected flagset of B, got flagset of A
```

## Casting raw int to flagset throws Type error

```babble
def x: any = 1
def bad = x as flagset of A
```

```error
Type error: expected flagset of A, got int
```

## mut flagset of E is statically rejected

```babble
# skip babblebabble: reports a different diagnostic
def f = fn (x: mut flagset of A): int -> (x.size())
```

```diagnostic
error[E0303]: flagset is immutable and cannot be mut: flagset of A
  --> <input>:11:16
   |
11 | def f = fn (x: mut flagset of A): int -> (x.size())
   |                ^^^
```

## Bit 31 in 32-bit flagset does not sign-extend in hashCode or iteration

```babble
def f = flagset(Hi32.HI)
assert(f.bits == 0x8000_0000)
assert(f.size() == 1)
assert(Hi32.HI in f and Hi32.LO not in f)
def s = set of any (f)
assert(s.contains(flagset(Hi32.HI)) and f.hashCode() == 0x8000_0000)
def out = list of string ()
for x in f do (out.add(x.name))
assert(out == list("HI"))
```

## Bit 63 in 64-bit flagset does not corrupt iteration or equality

```babble
def f = flagset(Hi64.HI)
assert(f.bits == (1L << 63))
assert(f.size() == 1)
assert(Hi64.HI in f and Hi64.LO not in f)
def s = set of any (f)
assert(s.contains(flagset(Hi64.HI)))
def boxed: any = f
assert(boxed == f)
def out = list of string ()
for x in f do (out.add(x.name))
assert(out == list("HI"))
```

## fromBits rejects every unknown bit and fromBitsTruncating strips them

```babble
assert((flagset of Hi32).fromBits(2) == null)
assert((flagset of Hi32).fromBits(0x8000_0003) == null)
assert((flagset of Hi32).fromBitsTruncating(0x8000_0003) == flagset(Hi32.LO, Hi32.HI))
assert((flagset of Hi64).fromBits(2L) == null)
assert((flagset of Hi64).fromBitsTruncating(-1L) == flagset(Hi64.LO, Hi64.HI))
```

## Bare enum constants reject bitwise union without flagset constructor

```babble
# skip babblebabble: accepts an invalid program
def bad = A.X | A.Y
```

```diagnostic
error[E0210]: No such member: bitOr on A
  --> <input>:11:11
   |
11 | def bad = A.X | A.Y
   |           ^^^^^^^^^
```

## Mismatched flagset types reject bitwise operations

```babble
# skip babblebabble: accepts an invalid program
def bad = flagset(A.X) | flagset(B.X)
```

```diagnostic
error[E0201]: Cannot combine flagset of A and flagset of B
  --> <input>:11:11
   |
11 | def bad = flagset(A.X) | flagset(B.X)
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Non-power-of-two enum of int rejected as flagset element type

```babble
# skip babblebabble: accepts an invalid program
def Bad = enum of int (
    def ONE = 1
    def THREE = 3
)
def x: flagset of Bad = (flagset of Bad).empty
```

```diagnostic
error[E0201]: flagset enum constant value must be a single-bit power of two: Bad.THREE = 3
  --> <input>:15:19
   |
15 | def x: flagset of Bad = (flagset of Bad).empty
   |                   ^^^

error[E0201]: flagset enum constant value must be a single-bit power of two: Bad.THREE = 3
  --> <input>:15:37
   |
15 | def x: flagset of Bad = (flagset of Bad).empty
   |                                     ^^^
```

## String-backed enum rejected as flagset element type

```babble
# skip babblebabble: accepts an invalid program
def Str = enum of string (
    def A = "a"
)
def x: flagset of Str = (flagset of Str).empty
```

```diagnostic
error[E0230]: flagset enum backing type must be int or long: Str is enum of string
  --> <input>:14:19
   |
14 | def x: flagset of Str = (flagset of Str).empty
   |                   ^^^

error[E0230]: flagset enum backing type must be int or long: Str is enum of string
  --> <input>:14:37
   |
14 | def x: flagset of Str = (flagset of Str).empty
   |                                     ^^^
```

## Enum with more than 64 constants rejected as flagset element type

```babble
# babble large="65-constant enum exceeds 64-bit flagset limit"
# skip babblebabble: accepts an invalid program
def TooBig = enum (
    def F00; def F01; def F02; def F03; def F04; def F05; def F06; def F07
    def F08; def F09; def F10; def F11; def F12; def F13; def F14; def F15
    def F16; def F17; def F18; def F19; def F20; def F21; def F22; def F23
    def F24; def F25; def F26; def F27; def F28; def F29; def F30; def F31
    def F32; def F33; def F34; def F35; def F36; def F37; def F38; def F39
    def F40; def F41; def F42; def F43; def F44; def F45; def F46; def F47
    def F48; def F49; def F50; def F51; def F52; def F53; def F54; def F55
    def F56; def F57; def F58; def F59; def F60; def F61; def F62; def F63
    def F64
)
def x: flagset of TooBig = (flagset of TooBig).empty
```

```diagnostic
error[E0123]: flagset enum cannot have more than 64 constants: TooBig has 65
  --> <input>:22:19
   |
22 | def x: flagset of TooBig = (flagset of TooBig).empty
   |                   ^^^^^^

error[E0123]: flagset enum cannot have more than 64 constants: TooBig has 65
  --> <input>:22:40
   |
22 | def x: flagset of TooBig = (flagset of TooBig).empty
   |                                        ^^^^^^
```
