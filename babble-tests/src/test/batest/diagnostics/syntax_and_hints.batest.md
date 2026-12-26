# Syntax diagnostics, multi-error accumulation, layout, and hints

References: BIP062 (SyntaxDiagnostics, DiagnosticRenderer multi-line/gap/tab layout, DiagnosticHints provenance and typos)

```skip
interpreter-lean: expects a compile-time diagnostic
```

## Brace block common mistake help

```babble
def f = fn () -> { 1 }
```

<!-- # QUESTIONABLE: Lexical error message embeds 0-based column (1:17) while span header uses 1-based column (1:18) -->

```diagnostic
error[E0001]: Lexical error at line 1:17: token recognition error at: '{'
  --> <input>:1:18
   |
 1 | def f = fn () -> { 1 }
   |                  ^ unexpected character
   |
   = help: Babble uses '( ... )' instead of '{ ... }' for blocks
```

## Double equals in def common mistake help

```babble
def x == 1
```

```diagnostic
error[E0010]: Syntax error: unexpected '=='
  --> <input>:1:7
   |
 1 | def x == 1
   |       ^^ expected end of input, ';', or newline
   |
   = help: use '=' for definitions, not '==' (comparison)
```

## Missing then after if condition help

```babble
if 1 < 2 ( 1 )
```

```diagnostic
error[E0010]: Syntax error: unexpected end of input
  --> <input>:1:15
   |
 1 | if 1 < 2 ( 1 )
   |               ^ expected 'then'
```

## Unterminated single-line string literal

```babble
def s = "unterminated
```

<!-- # QUESTIONABLE: Lexical error message embeds 0-based column (1:8) while span header uses 1-based column (1:9) -->

```diagnostic
error[E0002]: Lexical error at line 1:8: token recognition error at: '"unterminated'
  --> <input>:1:9
   |
 1 | def s = "unterminated
   |         ^ unterminated string or character literal
   |
   = help: close the literal with a matching delimiter
```

## Unterminated multiline string literal

```babble
def s = """
    hello
```

<!-- # QUESTIONABLE: Lexical error message embeds 0-based column (1:8) while span header uses 1-based column (1:9) -->

```diagnostic
error[E0002]: Lexical error at line 1:8: unterminated multiline string
  --> <input>:1:9
   |
 1 | def s = """
   |         ^ unterminated multiline string starting here
   |
   = help: close the multiline string with '"""'
```

## Invalid escape in multiline string

```babble
def s = """
    bad \q escape
    """
```

<!-- # QUESTIONABLE: Lexical error message embeds 0-based column (1:8) while span header uses 1-based column (1:9) -->

```diagnostic
error[E0003]: Lexical error at line 1:8: unknown escape sequence: \q
  --> <input>:1:9
   |
 1 | def s = """
   |         ^ invalid escape sequence in multiline string
```

## Malformed numeric literal

```babble
def n = 0x
```

```diagnostic
error[E0004]: Syntax error: unexpected 'x'
  --> <input>:1:10
   |
 1 | def n = 0x
   |          ^ expected end of input, ';', or newline
```

## Expected expression after assignment

```babble
def x =
```

```diagnostic
error[E0012]: Syntax error: unexpected end of input
  --> <input>:1:8
   |
 1 | def x =
   |        ^ unexpected end of input
```

## Expected type annotation after colon

```babble
def x: = 1
```

```diagnostic
error[E0013]: Syntax error: unexpected '='
  --> <input>:1:8
   |
 1 | def x: = 1
   |        ^ unexpected '='
```

## Unclosed delimiter before export declaration

```babble
def a = (
    1 + 2
export def b = 3
```

```diagnostic
error[E0011]: Syntax error: unexpected end of input
  --> <input>:3:17
   |
 1 | def a = (
   |         - '(' opened here
 2 |     1 + 2
 3 | export def b = 3
   |                 ^ expected ')' before end of input
```

## Multi-error accumulation in single pass

```babble
def a = unknownOne + 1
def b = unknownTwo + 2
```

```diagnostic
error[E0101]: No such name: unknownOne
  --> <input>:1:9
   |
 1 | def a = unknownOne + 1
   |         ^^^^^^^^^^

error[E0101]: No such name: unknownTwo
  --> <input>:2:9
   |
 2 | def b = unknownTwo + 2
   |         ^^^^^^^^^^
```

## Multi-line elided span exceeding six lines

```babble
# skip babblebabble: expects a front-end error
def longFn = fn (): int -> (
    def a = 1
    def b = 2
    def c = 3
    def d = 4
    def e = 5
    println(a + b + c + d + e)
    0
)
```

```diagnostic
error[E0301]: Function longFn violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:1:14
   |
 1 | | def longFn = fn (): int -> (
 2 | |     def a = 1
   | ...
 8 | |     0
 9 | | )
   | |^
```

## Large gap between secondary and primary span shows ellipsis

```babble
# skip babblebabble: expects a front-end error
def Box = class (var n: int)
def take = fn (b: unique Box): int -> ( b.n )
def b: unique Box = Box(1)
def v1 = take(move(b))
def a = 1
def c = 2
def d = 3
def e = 4
def f = 5
b.n
```

```diagnostic
error[E0305]: Use of moved variable b
  --> <input>:10:1
   |
10 | b.n
   | ^
```

## Small gap between secondary and primary span bridges lines

```babble
# skip babblebabble: expects a front-end error
var x = 1
def pad1 = 2
def pad2 = 3
x = "hi"
```

```diagnostic
error[E0201]: Type error: expected int, got string
  --> <input>:4:5
   |
 1 | var x = 1
   | --------- 'x' declared here
 2 | def pad1 = 2
 3 | def pad2 = 3
 4 | x = "hi"
   |     ^^^^
```

## Tab-indented source expands tabs consistently

```babble
# skip babblebabble: expects a front-end error
def x = 10
	def y: int = "bad"
```

```diagnostic
error[E0201]: Type error: expected int, got string
  --> <input>:2:15
   |
 2 |     def y: int = "bad"
   |            --- expected type declared here
   |                  ^^^^^
```

## Member typo suggestion via Levenshtein

```babble
# skip babblebabble: expects a front-end error
def Pt = record (width: int, height: int)
Pt(1, 2).widht
```

```diagnostic
error[E0210]: No such member: widht
  --> <input>:2:1
   |
 2 | Pt(1, 2).widht
   | ^^^^^^^^^^^^^^
   |
   = help: did you mean 'width'?
```

## Type name typo suggestion via Levenshtein

```babble
def x: strng = "hi"
```

```diagnostic
error[E0203]: Unknown type: strng
  --> <input>:1:8
   |
 1 | def x: strng = "hi"
   |        ^^^^^
   |
   = help: did you mean 'string'?
```

## Duplicate def field initialization provenance

```babble
# skip babblebabble: expects a front-end error
def Point = class () (
    def x: int
    init () -> (
        this.x = 1
        this.x = 2
    )
)
```

```diagnostic
error[E0402]: Cannot assign to def field: x
  --> <input>:5:9
   |
 5 |         this.x = 2
   |         ^^^^^^^^^^
```

## Unreachable match arm with earlier subsuming arm

```babble
# skip babblebabble: expects a front-end error
def f = fn (x: int): int -> (
    match x
        case 1 then ( 10 )
        case 1 then ( 20 )
        else ( 0 )
)
```

```diagnostic
error[E0411]: Unreachable case: already matched by earlier case
  --> <input>:4:9
   |
 4 |         case 1 then ( 20 )
   |         ^^^^^^^^^^^^^^^^^^
```

## Double equals in var common mistake help

```babble
var x == 1
```

```diagnostic
error[E0010]: Syntax error: unexpected '=='
  --> <input>:1:7
   |
 1 | var x == 1
   |       ^^ expected end of input, ';', or newline
   |
   = help: use '=' for definitions, not '==' (comparison)
```

## Missing do after while condition shows expected do

```babble
while true ( 1 )
```

```diagnostic
error[E0010]: Syntax error: unexpected end of input
  --> <input>:1:17
   |
 1 | while true ( 1 )
   |                 ^ expected 'do'
```

## Expected expression after binary operator

```babble
def x = 1 +
```

```diagnostic
error[E0012]: Syntax error: unexpected end of input
  --> <input>:1:12
   |
 1 | def x = 1 +
   |            ^ unexpected end of input
```

## Unclosed parenthesis before top-level def declaration

```babble
def a = (
    1 + 2
def b = 3
```

```diagnostic
error[E0011]: Syntax error: unexpected end of input
  --> <input>:3:10
   |
 1 | def a = (
   |         - '(' opened here
 2 |     1 + 2
 3 | def b = 3
   |          ^ expected ')' before end of input
```

## Module export typo suggestion via Levenshtein

```babble
# skip babblebabble: expects a front-end error
def m = import("std/math")
m.sinn(1.0)
```

```diagnostic
error[E0111]: No such export: sinn in std/math
  --> <input>:2:3
   |
 2 | m.sinn(1.0)
   |   ^^^^
   |
   = help: did you mean 'sin'?
```

## Static class member typo suggestion via Levenshtein

```babble
# skip babblebabble: expects a front-end error
def C = class () static (
    def make = fn (): int -> ( 1 )
)
C.mak()
```

```diagnostic
error[E0210]: No such member: mak
  --> <input>:4:1
   |
 4 | C.mak()
   | ^^^^^
   |
   = help: did you mean 'make'?
```

## Cross-module call type mismatch shows secondary provenance span

```babble
# skip babblebabble: expects a front-end error
def m = import("std/text")
m.utf8Length(123)
```

```diagnostic
error[E0201]: Type error: expected string, got int
   --> <input>:2:14
    |
  2 | m.utf8Length(123)
    |              ^^^
    |
   ::: std/text:180:1
    |
180 | | export def utf8Length = fn axiom pure nothrow threadsafe (s: string): int -> (
181 | |     def n = s.length()
    | ...
203 | |     bytes
204 | | )
    | |- 'utf8Length' declared here
```

## Non-exhaustive enum match attaches missing arm help

```babble
# skip babblebabble: expects a front-end error
def Color = enum ( def RED; def GREEN; def BLUE )
def f = fn (c: Color): int -> (
    match c
        case Color.RED then ( 1 )
        case Color.GREEN then ( 2 )
)
```

```diagnostic
error[E0410]: Non-exhaustive match: missing Color.BLUE
  --> <input>:3:5
   |
 3 | |     match c
 4 | |         case Color.RED then ( 1 )
 5 | |         case Color.GREEN then ( 2 )
   | |^
   |
   = help: add a matching arm for Color.BLUE or an 'else' branch
```

## Malformed floating-point literal with trailing identifier

```babble
def f = 1.5abc
```

```diagnostic
error[E0004]: Syntax error: unexpected 'abc'
  --> <input>:1:12
   |
 1 | def f = 1.5abc
   |            ^^^ expected end of input, ';', or newline
```

## Pure function io violation shows enclosing callable header

```babble
# skip babblebabble: expects a front-end error
def bad = fn (): int -> (
    println("hi")
    1
)
```

```diagnostic
error[E0301]: Function bad violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:1:11
   |
 1 | | def bad = fn (): int -> (
 2 | |     println("hi")
 3 | |     1
 4 | | )
   | |^
```

## Expected expression after minus, multiply, and divide operators

```babble
def a = 1 -
```

```diagnostic
error[E0012]: Syntax error: unexpected end of input
  --> <input>:1:12
   |
 1 | def a = 1 -
   |            ^ unexpected end of input
```

## Expected expression after multiply operator

```babble
def a = 2 *
```

```diagnostic
error[E0012]: Syntax error: unexpected end of input
  --> <input>:1:12
   |
 1 | def a = 2 *
   |            ^ unexpected end of input
```

## Expected expression after divide operator

```babble
def a = 4 /
```

```diagnostic
error[E0012]: Syntax error: unexpected end of input
  --> <input>:1:12
   |
 1 | def a = 4 /
   |            ^ unexpected end of input
```

## Unexpected closing brace triggers block syntax help

```babble
def x = 1 }
```

<!-- # QUESTIONABLE: Lexical error message embeds 0-based column (1:10) while span header uses 1-based column (1:11) -->

```diagnostic
error[E0001]: Lexical error at line 1:10: token recognition error at: '}'
  --> <input>:1:11
   |
 1 | def x = 1 }
   |           ^ unexpected character
   |
   = help: Babble uses '( ... )' instead of '{ ... }' for blocks
```

## Extra closing parenthesis before syntax error

```babble
def x = (1)) +
```

```diagnostic
error[E0010]: Syntax error: unexpected ')'
  --> <input>:1:12
   |
 1 | def x = (1)) +
   |            ^ expected end of input, ';', or newline
```

## Missing arrow in function literal shows friendly expected token

```babble
def f = fn (x: int) ( x )
```

```diagnostic
error[E0010]: Syntax error: unexpected '('
  --> <input>:1:21
   |
 1 | def f = fn (x: int) ( x )
   |                     ^ expected '->'
```

## Missing identifier after def reports unexpected equals

```babble
def = 1
```

```diagnostic
error[E0010]: Syntax error: unexpected '='
  --> <input>:1:5
   |
 1 | def = 1
   |     ^ unexpected '='
```

## Nothrow violation attaches enclosing function header

```babble
# skip babblebabble: expects a front-end error
def pureFn = fn nothrow (): int -> (
    throw exception("boom")
    1
)
```

```diagnostic
error[E0307]: Function pureFn declared nothrow violates nothrow guarantee
  --> <input>:1:14
   |
 1 | | def pureFn = fn nothrow (): int -> (
 2 | |     throw exception("boom")
 3 | |     1
 4 | | )
   | |^
```

## Unclosed parenthesis before top-level var declaration

```babble
def a = (
    1 + 2
var b = 3
```

```diagnostic
error[E0011]: Syntax error: unexpected end of input
  --> <input>:3:10
   |
 1 | def a = (
   |         - '(' opened here
 2 |     1 + 2
 3 | var b = 3
   |          ^ expected ')' before end of input
```

## Volatile call inside pure function triggers E0302

```babble
# skip babblebabble: expects a front-end error
def v = fn volatile (): int -> ( 1 )
def clock = fn (): int -> (
    v()
)
```

```diagnostic
error[E0302]: Function clock violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:2:13
   |
 2 | | def clock = fn (): int -> (
 3 | |     v()
 4 | | )
   | |^
```

## Unresolved std/math function suggests importing std/math (BIP101-D5)

```babble
# skip babblebabble: expects a front-end error
def x = min(1, 2)
```

```diagnostic
error[E0101]: No such name: min
  --> <input>:1:9
   |
 1 | def x = min(1, 2)
   |         ^^^
   |
   = help: 'min' is in std/math; add 'def math = import("std/math")' and use 'math.min'
```

## Unresolved std/math constant suggests importing std/math (BIP101-D5)

```babble
# skip babblebabble: expects a front-end error
def c = 2.0 * PI
```

```diagnostic
error[E0101]: No such name: PI
  --> <input>:1:15
   |
 1 | def c = 2.0 * PI
   |               ^^
   |
   = help: 'PI' is in std/math; add 'def math = import("std/math")' and use 'math.PI'
```
