# Multiline and raw string literals: JEP 378 dedenting, escapes, raw strings, and lexical errors

References: BIP026-D1..D3, BIP026-I1, StringLiterals, BabbleScriptEngine

```babble
# babble preamble
def r = 7
def Box = record (r: int) (
    def sum = fn (x: int): int -> (this.r + x)
)
```

## Standard escapes and raw single-line strings

```babble
assert("a\b\t\n\f\r\"\'\\\0\u0041" == "a\u0008\t\n\u000c\r\"'\\\u0000A")
assert(r"" == "")
assert(r"\n\t\s\u0041" == "\\n\\t\\s\\u0041")
assert(r"C:\dir\" == "C:\\dir\\")
```

## r remains an ordinary identifier alongside raw strings

```babble
assert(r == 7)
assert(Box(3).r == 3)
assert(Box(3).sum(r) == 10)
assert(r"ok" == "ok")
```

## Basic JEP 378 dedent anchored on closing delimiter vs last content line

```babble
# skip interpreter-lean: unsupported: multiline string
def a = """
      x
    y
    """
def b = """
    x
    y"""
assert(a == "  x\ny\n")
assert(b == "x\ny")
```

## Empty multiline blocks and whitespace-only opening line

```babble
# skip interpreter-lean: unsupported: multiline string
def a = """   
    """
def b = """
"""
def c = r"""	
"""
assert(a == "")
assert(b == "")
assert(c == "")
```

## Blank lines (even shorter than minIndent) become empty lines

```babble
# skip interpreter-lean: unsupported: multiline string
def s = """
    top
  
    bottom
    """
assert(s == "top\n\nbottom\n")
```

## Uniform trailing horizontal whitespace stripping and \s fencing

```babble
# skip interpreter-lean: unsupported: multiline string
def esc = """
    ab   
    cd\s   
    """
def raw = r"""
    ef   	
    gh\s   
    """
assert(esc == "ab\ncd \n")
assert(raw == "ef\ngh\\s\n")
```

## Line continuation \<newline>, trailing spaces after \, escaped backslash before newline, and \uXXXX

```babble
# skip interpreter-lean: unsupported: multiline string
def s = """
    alpha \
    beta \   
    gamma\\
    \u0020\u0042
    """
assert(s == "alpha beta gamma\\\n B\n")
```

## Embedded quotes in escaped and raw multiline blocks

```babble
# skip interpreter-lean: unsupported: multiline string
def esc = """
    "one" ""two"" ""\" \"\"\"
    """
def raw = r"""
    "one" ""two""
    """
assert(esc == "\"one\" \"\"two\"\" \"\"\" \"\"\"\n")
assert(raw == "\"one\" \"\"two\"\"\n")
```

## Uniform tab-only indentation is allowed and strips common leading tabs

```babble
# skip interpreter-lean: unsupported: multiline string
def a = """
		x
	y
	"""
def b = r"""
	\t\n
"""
assert(a == "\tx\ny\n")
assert(b == "\t\\t\\n\n")
```

## Four quotes at the end of raw block close on the first three, leaving the fourth as a new token

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def s = r"""
    a""""
```

<!-- # QUESTIONABLE: Lexical error message embeds 0-based column (6:8) while span header uses 1-based column (6:9) -->

```diagnostic
error[E0002]: Lexical error at line 6:8: token recognition error at: '"'
  --> <input>:6:9
   |
 6 |     a""""
   |         ^ unterminated string or character literal
   |
   = help: close the literal with a matching delimiter
```

## Multiline literals across session inputs

```babble
# babble session
# skip wasm, interpreter-babble-wasm-o2: session case (no Wasm REPL)
# skip interpreter-lean: session
def header = """
    SELECT *
    FROM t
    """
```

```babble
# babble session
def body = r"""
    WHERE x = "ok"
    """
assert(header + body == "SELECT *\nFROM t\nWHERE x = \"ok\"\n")
```

## Single-line "..." rejects unescaped newline

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def s = "line1
line2"
```

<!-- # QUESTIONABLE: Lexical error message embeds 0-based column (5:8) while span header uses 1-based column (5:9) -->

```diagnostic
error[E0002]: Lexical error at line 5:8: token recognition error at: '"line1\n'
  --> <input>:5:9
   |
 5 | def s = "line1
   |         ^ unterminated string or character literal
   |
   = help: close the literal with a matching delimiter
```

## Single-line r"..." rejects unescaped newline

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def s = r"line1
line2"
```

<!-- # QUESTIONABLE: Lexical error message embeds 0-based column (5:9) while span header uses 1-based column (5:10) -->

```diagnostic
error[E0002]: Lexical error at line 5:9: token recognition error at: '"line1\n'
  --> <input>:5:10
   |
 5 | def s = r"line1
   |          ^ unterminated string or character literal
   |
   = help: close the literal with a matching delimiter
```

## Opening """ must be followed by optional horizontal whitespace and newline

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def s = """abc"""
```

<!-- # QUESTIONABLE: Lexical error message embeds 0-based column (5:8) while span header uses 1-based column (5:9) -->

```diagnostic
error[E0001]: Lexical error at line 5:8: multiline string opening """ must be followed by a newline
  --> <input>:5:9
   |
 5 | def s = """abc"""
   |         ^ multiline string opening """ must be followed by a newline
```

## Error: Lexical error: multiline string opening """ must be followed by a ne...

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def s = r"""abc"""
```

<!-- # QUESTIONABLE: Lexical error message embeds 0-based column (5:8) while span header uses 1-based column (5:9) -->

```diagnostic
error[E0001]: Lexical error at line 5:8: multiline string opening """ must be followed by a newline
  --> <input>:5:9
   |
 5 | def s = r"""abc"""
   |         ^ multiline string opening """ must be followed by a newline
```

## Error: Lexical error: multiline string opening """ must be followed by a ne... (2)

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def s = """  abc
    """
```

<!-- # QUESTIONABLE: Lexical error message embeds 0-based column (5:8) while span header uses 1-based column (5:9) -->

```diagnostic
error[E0001]: Lexical error at line 5:8: multiline string opening """ must be followed by a newline
  --> <input>:5:9
   |
 5 | def s = """  abc
   |         ^ multiline string opening """ must be followed by a newline
```

## Mixed leading tabs and spaces within a line

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def s = """
 	hello
 """
```

<!-- # QUESTIONABLE: Lexical error message embeds 0-based column (5:8) while span header uses 1-based column (5:9) -->

```diagnostic
error[E0001]: Lexical error at line 5:8: mixed tabs and spaces in multiline string indentation
  --> <input>:5:9
   |
 5 | def s = """
   |         ^ mixed tabs and spaces in multiline string indentation
```

## Mixed leading tabs and spaces across lines (and with closing line)

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def s = r"""
    hello
	world
    """
```

<!-- # QUESTIONABLE: Lexical error message embeds 0-based column (5:8) while span header uses 1-based column (5:9) -->

```diagnostic
error[E0001]: Lexical error at line 5:8: mixed tabs and spaces in multiline string indentation
  --> <input>:5:9
   |
 5 | def s = r"""
   |         ^ mixed tabs and spaces in multiline string indentation
```

## Error: Lexical error: mixed tabs and spaces in multiline string indentation

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def s = """
    hello
	"""
```

<!-- # QUESTIONABLE: Lexical error message embeds 0-based column (5:8) while span header uses 1-based column (5:9) -->

```diagnostic
error[E0001]: Lexical error at line 5:8: mixed tabs and spaces in multiline string indentation
  --> <input>:5:9
   |
 5 | def s = """
   |         ^ mixed tabs and spaces in multiline string indentation
```

## Unknown escape sequences in multiline strings

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def s = """
    hello \q
    """
```

<!-- # QUESTIONABLE: Lexical error message embeds 0-based column (5:8) while span header uses 1-based column (5:9) -->

```diagnostic
error[E0003]: Lexical error at line 5:8: unknown escape sequence: \q
  --> <input>:5:9
   |
 5 | def s = """
   |         ^ invalid escape sequence in multiline string
```

## Error: Lexical error: unknown escape sequence: \u12

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def s = """
    \u12
    """
```

<!-- # QUESTIONABLE: Lexical error message embeds 0-based column (5:8) while span header uses 1-based column (5:9) -->

```diagnostic
error[E0003]: Lexical error at line 5:8: unknown escape sequence: \u12
  --> <input>:5:9
   |
 5 | def s = """
   |         ^ invalid escape sequence in multiline string
```

## Error: Lexical error: unknown escape sequence: \u12g0

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def s = """
    \u12g0
    """
```

<!-- # QUESTIONABLE: Lexical error message embeds 0-based column (5:8) while span header uses 1-based column (5:9) -->

```diagnostic
error[E0003]: Lexical error at line 5:8: unknown escape sequence: \u12g0
  --> <input>:5:9
   |
 5 | def s = """
   |         ^ invalid escape sequence in multiline string
```

## Unterminated multiline literals

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def s = """
    unclosed
```

<!-- # QUESTIONABLE: Lexical error message embeds 0-based column (5:8) while span header uses 1-based column (5:9) -->

```diagnostic
error[E0002]: Lexical error at line 5:8: unterminated multiline string
  --> <input>:5:9
   |
 5 | def s = """
   |         ^ unterminated multiline string starting here
   |
   = help: close the multiline string with '"""'
```

## Error: Lexical error: unterminated multiline string

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def s = r"""
    unclosed
```

<!-- # QUESTIONABLE: Lexical error message embeds 0-based column (5:8) while span header uses 1-based column (5:9) -->

```diagnostic
error[E0002]: Lexical error at line 5:8: unterminated multiline string
  --> <input>:5:9
   |
 5 | def s = r"""
   |         ^ unterminated multiline string starting here
   |
   = help: close the multiline string with '"""'
```

## Escaped quote right before two quotes leaves literal unterminated

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def s = """
    escaped\"""
```

<!-- # QUESTIONABLE: Lexical error message embeds 0-based column (5:8) while span header uses 1-based column (5:9) -->

```diagnostic
error[E0002]: Lexical error at line 5:8: unterminated multiline string
  --> <input>:5:9
   |
 5 | def s = """
   |         ^ unterminated multiline string starting here
   |
   = help: close the multiline string with '"""'
```
