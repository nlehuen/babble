# Lexer and Parser Diagnostics (`E00xx`)

## E0001: Unexpected character

The lexer encountered a character that cannot start any Babble token.

Note that Babble uses `( ... )` for blocks rather than `{ ... }`, and `;;` for line comments rather than `#`.

### Failing example

```babble fail=E0001
# not a comment
1
```

### Fixed example

```babble ok
;; a Babble comment
1
```

## E0002: Unterminated string or character literal

A string (`"..."`, `"""..."""`, `r"..."`) or character (`'...'`) literal reached end of line or end of input without a closing delimiter.

### Failing example

```babble fail=E0002
def msg = "hello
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

## E0010: Unexpected token

The parser encountered a token that is not valid in the current grammatical position. Common mistakes include using `==` instead of `=` in definitions, or omitting `then` in `if` / `while`.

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
