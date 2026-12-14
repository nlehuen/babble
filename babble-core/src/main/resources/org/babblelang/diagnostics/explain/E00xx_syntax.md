# Lexer and Parser Diagnostics (`E00xx`)

## E0001: Unexpected character

The lexer encountered a character that cannot start any Babble token.

Note that Babble uses `( ... )` for blocks rather than `{ ... }`, and `#` / `#( ... #)` for comments.

### Failing example

```babble fail=E0001
{ def x = 1 }
```

### Fixed example

```babble ok
# a Babble comment
(def x = 1; x)
```

## E0002: Unterminated literal or block comment

A string (`"..."`, `"""..."""`, `r"..."`), character (`'...'`), or block comment (`#( ... #)`) reached end of line or end of input without a closing delimiter.

### Failing example

```babble fail=E0002
def msg = "hello
```

```babble fail=E0002
#( unclosed block comment
def x = 1
```

### Fixed example

```babble ok
def msg = "hello"
```

## E0003: Invalid escape sequence

A string or character literal contains an unrecognized escape sequence or malformed `\uXXXX` Unicode escape.

### Failing example

```babble fail=E0003
def s = """
    bad \q escape
    """
```

### Fixed example

```babble ok
def s = """
    valid \n escape
    """
```

## E0004: Malformed numeric literal

A numeric literal is syntactically incomplete or uses invalid digits for its base.

### Failing example

```babble fail=E0004
def n = 0x
```

### Fixed example

```babble ok
def n = 16
```

## E0005: Bidirectional Unicode control character

Raw bidirectional Unicode override or isolate control characters (`U+202A`–`U+202E`, `U+2066`–`U+2069`) are disallowed anywhere in Babble source files (including comments and string literals) because they can visually reorder source code relative to how the compiler parses it (Trojan Source, CVE-2021-42574). When a directional character is genuinely needed inside a string or character literal, write an explicit `\uXXXX` escape.

### Failing example

```babble
# Contains raw U+202E (RIGHT-TO-LEFT OVERRIDE): rejected with E0005
def s = "rtl: <U+202E>abc"
```

### Fixed example

```babble ok
def s = "rtl: \u202eabc"
s.length()
```

## E0006: Non-associative operator chaining

Range operators (`..`, `..<`) and relational/predicate operators (`<`, `<=`, `==`, `!=`, `>=`, `>`, `is`, `in`, `not in`) are non-associative and cannot be chained directly without explicit parentheses or boolean `and`/`or`.

### Failing example

```babble fail=E0006
def inBounds = fn (x: int): bool -> (0 <= x < 10)
```

### Fixed example

```babble ok
def inBounds = fn (x: int): bool -> (0 <= x and x < 10)
inBounds(5)
```

## E0007: Leading zero on decimal literal

Multi-digit decimal integer and long literals cannot begin with `0` (such as `0755` or `00`), preventing confusion with C-style octal notation. Write an explicit `0o...` prefix for octal or remove the leading zero for decimal.

### Failing example

```babble fail=E0007
def mode = 0755
```

### Fixed example

```babble ok
def mode = 0o755
mode
```

## E0008: Invalid Unicode code point escape

A `\u{...}` Unicode escape must contain 1 to 6 hexadecimal digits representing a valid non-surrogate Unicode scalar value (`0x0..0xD7FF` or `0xE000..0x10FFFF`), and character literals (`'...'`) are restricted to 16-bit BMP code points (`<= 0xFFFF`).

### Failing example

```babble fail=E0008
def bad = "\u{110000}"
```

### Fixed example

```babble ok
def rocket = "\u{1F680}"
rocket
```

## E0010: Unexpected token

The parser encountered a token that is not valid in the current grammatical position. Common mistakes include using `==` instead of `=` in definitions, or omitting `then` in `if` or `do` in `while` / `for`.

### Failing example

```babble fail=E0010
def x == 1
```

### Fixed example

```babble ok
def x = 1
```

## E0011: Unclosed delimiter

An opening parenthesis `(` was not closed before the end of input or before a subsequent top-level declaration.

### Failing example

```babble fail=E0011
def f = fn (x: int): int -> (
    x + 1
```

### Fixed example

```babble ok
def f = fn (x: int): int -> (
    x + 1
)
```

## E0012: Expected expression

An expression was expected after an operator or assignment `=`.

### Failing example

```babble fail=E0012
def x =
```

### Fixed example

```babble ok
def x = 42
```

## E0013: Expected type annotation

A type annotation was expected after `:`.

### Failing example

```babble fail=E0013
def x: = 1
```

### Fixed example

```babble ok
def x: int = 1
```
