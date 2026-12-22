# Lexical errors, comments, and string escape handling

References: BIP012 (lexer & grammar), Babble.g4

## Error: Lexical error: token recognition error at: '$'

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def $ = 1
```

<!-- # QUESTIONABLE: Lexical error message embeds 0-based column (1:4) while span header uses 1-based column (1:5) -->

```diagnostic
error[E0001]: Lexical error at line 1:4: token recognition error at: '$'
  --> <input>:1:5
   |
 1 | def $ = 1
   |     ^ unexpected character
```

## Error: Lexical error: token recognition error at: '"unterminated'

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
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

## Error: Lexical error: token recognition error at: '"bad\"'

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def s = "bad\"
```

<!-- # QUESTIONABLE: Lexical error message embeds 0-based column (1:8) while span header uses 1-based column (1:9) -->

```diagnostic
error[E0002]: Lexical error at line 1:8: token recognition error at: '"bad\"'
  --> <input>:1:9
   |
 1 | def s = "bad\"
   |         ^ unterminated string or character literal
   |
   = help: close the literal with a matching delimiter
```

## Line comment

```babble
#( multi
line
comment #)
def x = 42
assert(x == 42)
```

## Printed output verifies decoded escape characters directly without tautological string escapes

```babble
println("a\"b\\c")
```

```stdout
a"b\c
```
