# Syntax diagnostics, multi-error accumulation, layout, and hints

References: BIP062 (SyntaxDiagnostics, DiagnosticRenderer multi-line/gap/tab layout, DiagnosticHints provenance and typos)

```skip
babblebabble: expects a front-end error
interpreter-lean: expects a compile-time diagnostic
```

## Brace block common mistake help

```babble
def f = fn () -> { 1 }
```

```diagnostic
# diagnostic regex
error\[E0001\]: Lexical error.*
.*help: Babble uses '\( \.\.\. \)' instead of '\{ \.\.\. \}' for blocks
```

## Double equals in def common mistake help

```babble
def x == 1
```

```diagnostic
# diagnostic regex
error\[E0010\]: Syntax error: unexpected '=='.*
.*help: use '=' for definitions, not '==' \(comparison\)
```

## Missing then after if condition help

```babble
if 1 < 2 ( 1 )
```

```diagnostic
# diagnostic regex
error\[E0010\]: Syntax error:.*
.*expected 'then'.*
```

## Unterminated single-line string literal

```babble
def s = "unterminated
```

```diagnostic
# diagnostic regex
error\[E0002\]: Lexical error.*
.*unterminated string or character literal.*
```

## Unterminated multiline string literal

```babble
def s = """
    hello
```

```diagnostic
# diagnostic regex
error\[E0002\]: Lexical error.*
.*unterminated multiline string.*
```

## Invalid escape in multiline string

```babble
def s = """
    bad \q escape
    """
```

```diagnostic
# diagnostic regex
error\[E0003\]: Lexical error.*
.*invalid escape sequence.*
```

## Malformed numeric literal

```babble
def n = 0x
```

```diagnostic
# diagnostic regex
error\[E0004\]: Syntax error: unexpected 'x'.*
```

## Expected expression after assignment

```babble
def x =
```

```diagnostic
# diagnostic regex
error\[E0012\]: Syntax error: unexpected end of input.*
```

## Expected type annotation after colon

```babble
def x: = 1
```

```diagnostic
# diagnostic regex
error\[E0013\]: Syntax error: unexpected '='.*
```

## Unclosed delimiter before export declaration

```babble
def a = (
    1 + 2
export def b = 3
```

```diagnostic
# diagnostic regex
error\[E0011\]: Syntax error: unexpected end of input.*
.*'\(' opened here.*
```

## Multi-error accumulation in single pass

```babble
def a = unknownOne + 1
def b = unknownTwo + 2
```

```diagnostic
# diagnostic regex
error\[E0101\]: No such name: unknownOne.*
error\[E0101\]: No such name: unknownTwo.*
```

## Multi-line elided span exceeding six lines

```babble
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
# diagnostic regex
error\[E0301\]: Function longFn violates pure guarantee.*
.*\.\.\..*
```

## Large gap between secondary and primary span shows ellipsis

```babble
def Box = class (var n: int) ()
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
# diagnostic regex
error\[E0305\]:.*
.*
```

## Small gap between secondary and primary span bridges lines

```babble
var x = 1
def pad1 = 2
def pad2 = 3
x = "hi"
```

```diagnostic
# diagnostic regex
error\[E0201\]: Type error: expected int, got string.*
.*'x' declared here.*
.*def pad1 = 2.*
```

## Tab-indented source expands tabs consistently

```babble
def x = 10
	def y: int = "bad"
```

```diagnostic
# diagnostic regex
error\[E0201\]: Type error: expected int, got string.*
.*    def y: int = "bad".*
```

## Member typo suggestion via Levenshtein

```babble
def Pt = record (width: int, height: int) ()
Pt(1, 2).widht
```

```diagnostic
# diagnostic regex
error\[E0210\]: No such member: widht.*
.*did you mean 'width'\?
```

## Type name typo suggestion via Levenshtein

```babble
def x: strng = "hi"
```

```diagnostic
# diagnostic regex
error\[E0203\]: Unknown type: strng.*
```

## Duplicate def field initialization provenance

```babble
def Point = class () (
    def x: int
    init () -> (
        this.x = 1
        this.x = 2
    )
)
```

```diagnostic
# diagnostic regex
error\[E0402\]: Cannot assign to def field: x.*
```

## Unreachable match arm with earlier subsuming arm

```babble
def f = fn (x: int): int -> (
    match x
        case 1 then ( 10 )
        case 1 then ( 20 )
        else ( 0 )
)
```

```diagnostic
# diagnostic regex
error\[E0411\]: Unreachable.*
```

## Double equals in var common mistake help

```babble
var x == 1
```

```diagnostic
# diagnostic regex
error\[E0010\]: Syntax error: unexpected '=='.*
.*help: use '=' for definitions, not '==' \(comparison\)
```

## Missing then after while condition shows expected then

```babble
while true ( 1 )
```

```diagnostic
# diagnostic regex
error\[E0010\]: Syntax error:.*
.*expected 'then'.*
```

## Expected expression after binary operator

```babble
def x = 1 +
```

```diagnostic
# diagnostic regex
error\[E0012\]: Syntax error: unexpected end of input.*
```

## Unclosed parenthesis before top-level def declaration

```babble
def a = (
    1 + 2
def b = 3
```

```diagnostic
# diagnostic regex
error\[E0011\]: Syntax error:.*
.*'\(' opened here.*
```

## Module export typo suggestion via Levenshtein

```babble
def m = import("std/math")
m.sinn(1.0)
```

```diagnostic
# diagnostic regex
error\[E0111\]: No such export: sinn.*
.*did you mean 'sin'\?
```

## Static class member typo suggestion via Levenshtein

```babble
def C = class () () static (
    def make = fn (): int -> ( 1 )
)
C.mak()
```

```diagnostic
# diagnostic regex
error\[E0210\]: No such member: mak.*
.*did you mean 'make'\?
```

## Cross-module call type mismatch shows secondary provenance span

```babble
def m = import("std/math")
m.sin("bad")
```

```diagnostic
# diagnostic regex
error\[E0201\]: Type error:.*
```

## Non-exhaustive enum match attaches missing arm help

```babble
def Color = enum ( def RED; def GREEN; def BLUE )
def f = fn (c: Color): int -> (
    match c
        case Color.RED then ( 1 )
        case Color.GREEN then ( 2 )
)
```

```diagnostic
# diagnostic regex
error\[E0410\]: Non-exhaustive match.*
.*help: add a matching arm for.*
```

## Malformed floating-point literal with trailing identifier

```babble
def f = 1.5abc
```

```diagnostic
# diagnostic regex
error\[E0004\]: Syntax error: unexpected 'abc'.*
```

## Pure function io violation shows enclosing callable header

```babble
def bad = fn (): int -> (
    println("hi")
    1
)
```

```diagnostic
# diagnostic regex
error\[E0301\]: Function bad violates pure guarantee.*
```

## Expected expression after minus, multiply, and divide operators

```babble
def a = 1 -
```

```diagnostic
# diagnostic regex
error\[E0012\]: Syntax error: unexpected end of input.*
```

## Expected expression after multiply operator

```babble
def a = 2 *
```

```diagnostic
# diagnostic regex
error\[E0012\]: Syntax error: unexpected end of input.*
```

## Expected expression after divide operator

```babble
def a = 4 /
```

```diagnostic
# diagnostic regex
error\[E0012\]: Syntax error: unexpected end of input.*
```

## Unexpected closing brace triggers block syntax help

```babble
def x = 1 }
```

```diagnostic
# diagnostic regex
error\[E0001\]: Lexical error.*
.*help: Babble uses '\( \.\.\. \)' instead of '\{ \.\.\. \}' for blocks
```

## Extra closing parenthesis before syntax error

```babble
def x = (1)) +
```

```diagnostic
# diagnostic regex
error\[E0010\]: Syntax error: unexpected '\)'.*
```

## Missing arrow in function literal shows friendly expected token

```babble
def f = fn (x: int) ( x )
```

```diagnostic
# diagnostic regex
error\[E0010\]: Syntax error:.*
.*expected.*'->'.*
```

## Missing identifier after def reports unexpected equals

```babble
def = 1
```

```diagnostic
# diagnostic regex
error\[E0010\]: Syntax error: unexpected '='.*
```

## Nothrow violation attaches enclosing function header

```babble
def pureFn = fn nothrow (): int -> (
    throw exception("boom")
    1
)
```

```diagnostic
# diagnostic regex
error\[E0307\]:.*nothrow.*
```

## Unclosed parenthesis before top-level var declaration

```babble
def a = (
    1 + 2
var b = 3
```

```diagnostic
# diagnostic regex
error\[E0011\]: Syntax error:.*
.*'\(' opened here.*
```

## Volatile call inside pure function triggers E0302

```babble
def v = fn volatile (): int -> ( 1 )
def clock = fn (): int -> (
    v()
)
```

```diagnostic
# diagnostic regex
error\[E0302\]:.*
```
