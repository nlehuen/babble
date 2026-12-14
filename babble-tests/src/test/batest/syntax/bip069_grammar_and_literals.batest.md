# BIP069 Grammar, Numeric Literals, Escapes, and Syntax Diagnostics

References: BIP069-D1..D11

## Hex, binary, octal, and underscore int literals

```babble
def h: int = 0xFD2F_B528
def minI: int = 0x8000_0000
def allOnesI: int = 0xFFFF_FFFF
def binI: int = 0b1010_0101
def octI: int = 0o755
def decI: int = 1_000_000
assert(h == -47205080 and minI == -2147483648 and allOnesI == -1)
assert(binI == 165 and octI == 493 and decI == 1000000)
```

## Hex long and IEEE-754 hex-float literals

```babble
# skip interpreter-lean: unsupported: 'long'
def u32AsLong: long = 0xFFFF_FFFFL
def minL: long = 0x8000_0000_0000_0000L
def hf: float = 0x1.8p1f
def hd: double = 0x1.0p-4
assert(u32AsLong == 4294967295L and minL < 0L)
assert(hf == 3.0f and hd == 0.0625)
```

## Contextual unsigned bit-pattern byte and short literals

```babble
# skip interpreter-lean: unsupported: 'byte'
def bAll: byte = 0xFF
def bMin: byte = -0x80
def sAll: short = 0xFFFF
def sMin: short = -0x8000
assert(int(bAll) == -1 and int(bMin) == -128)
assert(int(sAll) == -1 and int(sMin) == -32768)
```

## Hex and binary scalar bounds across byte, short, int, and long

```babble
# skip interpreter-lean: unsupported: 'byte'
def bBin: byte(0b0000..0b1111) = 0b1010
def bExcl: byte(0x00..<0x80) = 0x7F
def sHex: short(-0x100..0x7FFF) = 0x1234
def bounded: int(0x00..<0x100) = 0xAB
def lHex: long(0x0L..<0x10L) = 0xFL
assert(int(bBin) == 10 and int(bExcl) == 127 and int(sHex) == 4660)
assert(bounded == 171 and lHex == 15L)
```

## Out-of-range hex scalar bound fails with E0239

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def bad: byte(0x00..0x100) = 0
```

```diagnostic
# diagnostic regex
error\[E0239\]: Invalid scalar bound: literal 0x100 is out of range for byte.*
```

## Negative hex zero integer literal emits W0008 warning

```babble
# skip babblebabble: front-end warning
def z = -0x0
assert(z == 0)
```

```stderr
Warning: Negative integer zero '-0' is identical to '0' (only floating-point '-0.0' has a negative zero)
```

## Precision-losing 32-bit hex float literal emits W0009 warning

```babble
# skip babblebabble, interpreter-lean: front-end warning
def f: float = 0x1.0000002p0f
assert(f == 1.0f)
```

```stderr
Warning: Floating-point literal loses precision as float: rounds to '0x1.0p0f'
```

## Leading zero on decimal int literal fails with E0007 and octal hint

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a compile-time diagnostic
def mode = 0755
```

```diagnostic
# diagnostic regex
error\[E0007\]: Lexical error.*leading zeros are not allowed on decimal literals: 0755.*
.*help: .*0o755.*
```

## Leading zero on decimal long literal fails with E0007

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a compile-time diagnostic
def z = 00L
```

```diagnostic
# diagnostic regex
error\[E0007\]: Lexical error.*leading zeros are not allowed on decimal literals: 00L.*
.*help: .*0o0L.*
```

## Out-of-range 32-bit hex literal suggests L suffix (E0238)

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def tooBig = 0x1_0000_0000
```

```diagnostic
# diagnostic regex
error\[E0238\]: Integer out of range: 0x1_0000_0000
.*help: append 'L' for a 64-bit long literal: 0x1_0000_0000L
```

## Out-of-range contextual byte hex literal fails with E0238

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def badByte: byte = 0x100
```

```diagnostic
# diagnostic regex
error\[E0238\]: Out of byte range: 0x100.*
```

## Hex byte and braced Unicode escapes in strings, chars, and multiline strings

```babble
# skip interpreter-lean: unsupported: char literal
def s = "\x41\x7f\xff\u{3bb}\u{1F680}"
def c1: char = '\x41'
def c2: char = '\u{03bb}'
def m = """
    \x42:\u{1F680}
    """
assert(s.length() == 6 and c1 == 'A' and int(c2) == 0x03BB)
assert(int(s.charAt(2)) == 0xFF and int(s.charAt(4)) == 0xD83D and int(s.charAt(5)) == 0xDE80)
assert(m == "B:\u{1F680}\n")
```

## Surrogate and out-of-range braced Unicode escapes fail with E0008

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def bad = "\u{D800}"
```

```diagnostic
# diagnostic regex
error\[E0008\]: Lexical error.*invalid Unicode code point escape: \\u\{D800\}.*
```

## Supplementary code point in 16-bit char literal fails with E0008

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def bad: char = '\u{1F680}'
```

```diagnostic
# diagnostic regex
error\[E0008\]: Lexical error.*character literal code point exceeds 16-bit char range: \\u\{1F680\}.*
```

## Multiline invalid braced Unicode escape fails with E0008

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def bad = """
    \u{110000}
    """
```

```diagnostic
# diagnostic regex
error\[E0008\]: Lexical error.*invalid Unicode code point escape: \\u\{110000\}.*
```

## Unterminated multiline comment fails with E0002 and closing hint

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a compile-time diagnostic
def x = 1
#( unclosed comment
```

```diagnostic
# diagnostic regex
error\[E0002\]: Lexical error.*unterminated multiline comment.*
.*help: close the multiline comment with '#\)'
```

## Non-associative range chaining fails with E0006

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a compile-time diagnostic
def r = 1..2..3
```

```diagnostic
# diagnostic regex
error\[E0006\]: Syntax error: operators '\.\.' and '\.\.' cannot be chained without parentheses.*
.*help: parenthesize range endpoints explicitly
```

## Non-associative predicate chaining fails with E0006

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a compile-time diagnostic
def f = fn (x: int): bool -> (0 <= x < 10)
```

```diagnostic
# diagnostic regex
error\[E0006\]: Syntax error: operators '<=' and '<' cannot be chained without parentheses.*
.*help: combine conditions with 'and' / 'or'.*
```

## Non-associative right-hand is/in predicate chaining fails with E0006

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a compile-time diagnostic
def x: any = 1
def bad = true == x is int
```

```diagnostic
# diagnostic regex
error\[E0006\]: Syntax error: operators '==' and 'is' cannot be chained without parentheses.*
```

## Non-associative right-hand in predicate chaining fails with E0006

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a compile-time diagnostic
def bad = true == 1 in list(1)
```

```diagnostic
# diagnostic regex
error\[E0006\]: Syntax error: operators '==' and 'in' cannot be chained without parentheses.*
```

## Non-associative right-hand not-in predicate chaining fails with E0006

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a compile-time diagnostic
def bad = true == 1 not in list(1)
```

```diagnostic
# diagnostic regex
error\[E0006\]: Syntax error: operators '==' and 'not in' cannot be chained without parentheses.*
```

## Legacy while-then syntax emits E0010 help pointing to do

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a compile-time diagnostic
var x = 0
while (x < 3) #( inline comment #) then (x += 1)
```

```diagnostic
# diagnostic regex
error\[E0010\]: Syntax error: unexpected 'then'.*
.*help: use 'do' before a 'while' or 'for' loop body.*
```

## Legacy for-then syntax emits E0010 help pointing to do

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a compile-time diagnostic
for x in 0..3 then (discard(x))
```

```diagnostic
# diagnostic regex
error\[E0010\]: Syntax error: unexpected 'then'.*
.*help: use 'do' before a 'while' or 'for' loop body.*
```

## Misplaced then inside parenthesized expression fails with E0010

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a compile-time diagnostic
def bad = (1 then 2)
```

```diagnostic
# diagnostic regex
error\[E0010\]: Syntax error: unexpected 'then'.*
```

## Misplaced then at start of input fails with E0010

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a compile-time diagnostic
then
```

```diagnostic
# diagnostic regex
error\[E0010\]: Syntax error: unexpected 'then'.*
```

## Misplaced then after completed while-do body fails with E0010

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a compile-time diagnostic
while false do (1) then
```

```diagnostic
# diagnostic regex
error\[E0010\]: Syntax error: unexpected 'then'.*
```

## Out-of-order function effect modifiers emit canonical BIP044 order hint

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a compile-time diagnostic
def f = fn threadsafe mut () -> ()
```

```diagnostic
# diagnostic regex
error\[E0010\]: Syntax error: unexpected 'mut'.*
.*help: write function/init modifiers in canonical BIP044 order.*
```

## Duplicate axiom modifier in function header emits canonical BIP044 order hint

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a compile-time diagnostic
def f = fn axiom axiom () -> ()
```

```diagnostic
# diagnostic regex
error\[E0010\]: Syntax error: unexpected 'axiom'.*
.*help: write function/init modifiers in canonical BIP044 order.*
```

## Invalid identifier suffix on long literal fails with E0004

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a compile-time diagnostic
def bad = 10Lfoo
```

```diagnostic
# diagnostic regex
error\[E0004\]: Syntax error: unexpected 'foo'.*
```

## Invalid identifier suffix on float literal fails with E0004

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a compile-time diagnostic
def bad = 1.5ffoo
```

```diagnostic
# diagnostic regex
error\[E0004\]: Syntax error: unexpected 'foo'.*
```

## Unclosed parenthesis before top-level def declaration fails with E0011

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a compile-time diagnostic
def f: fn (int,
def b = 3
```

```diagnostic
# diagnostic regex
error\[E0011\]: Syntax error: unexpected 'def'.*
.*expected '\)' before 'def'.*
```

## Unclosed parenthesis before top-level var declaration fails with E0011

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a compile-time diagnostic
def f: fn (int,
var b = 3
```

```diagnostic
# diagnostic regex
error\[E0011\]: Syntax error: unexpected 'var'.*
.*expected '\)' before 'var'.*
```

## Unclosed parenthesis before top-level export declaration fails with E0011

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a compile-time diagnostic
def f: fn (int,
export def b = 3
```

```diagnostic
# diagnostic regex
error\[E0011\]: Syntax error: unexpected 'export'.*
.*expected '\)' before 'export'.*
```

## Trailing commas, bodyless records, nullable generic shorthand, and bare return

```babble
# skip interpreter-lean: unsupported: 'list'
def Pair of (A, B,) = record (
    first: A,
    second: B,
)
def step = fn (xs: mut list? of int, flag: bool,): void -> (
    if not flag or xs == null then (return)
    discard(xs.add(42,))
)
def xs: mut list? of int = list(1, 2,)
step(xs, true,)
def p = Pair(xs!.get(0), xs!.size(),)
assert(p.first == 1 and p.second == 3)
```

## Reserved keywords allowed as member definitions and dot selectors

```babble
# skip verifier-lean: outside the fragment: named arguments
def api = object (
    def do = 10
    def catch = 5
    def match = fn (a: int, b: int,): int -> (a + b)
)
assert(api.match(a: api.do, b: api.catch,) == 15)
```

## Nullable tuple shorthand with union and function elements

```babble
# skip verifier-lean: outside the fragment: comparison with null
def t: tuple? of (int | string, fn (): int,) = null
assert(t == null)
t
```

## Local keyword variable binding fails with E0126

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (): int -> (
    def match = 1
    0
)
```

```diagnostic
# diagnostic regex
error\[E0126\]: Keyword 'match' cannot be used as a local variable name.*
```
