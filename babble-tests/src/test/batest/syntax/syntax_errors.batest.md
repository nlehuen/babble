# Syntax error diagnostics

References: BIP012 (predicate-free LL(1)/LL(2) grammar), Babble.g4

```skip
babblebabble, interpreter-lean: expects a front-end error
```

## Error: Syntax error: unexpected '='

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

## Error: Syntax error: unexpected end of input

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

## `true ( 1 )` parses as a call condition, so the missing `then` is reported at EOF

```babble
if true ( 1 )
```

```diagnostic
error[E0010]: Syntax error: unexpected end of input
  --> <input>:1:14
   |
 1 | if true ( 1 )
   |              ^ expected 'then'
```

## Error: Syntax error: unexpected '->'

```babble
def f = fn (a: int -> ( a )
```

```diagnostic
error[E0010]: Syntax error: unexpected '->'
  --> <input>:1:20
   |
 1 | def f = fn (a: int -> ( a )
   |                    ^^ expected ')', ',', or newline
```

## Error: Syntax error: unexpected ')'

```babble
1 + )
```

```diagnostic
error[E0012]: Syntax error: unexpected ')'
  --> <input>:1:5
   |
 1 | 1 + )
   |     ^ unexpected ')'
```

## Double trailing '?' on single-arg generic is a syntax error (BIP012-D2)

```babble
def x: list of int?? = null
```

```diagnostic
error[E0010]: Syntax error: unexpected '?'
  --> <input>:1:20
   |
 1 | def x: list of int?? = null
   |                    ^ expected end of input, ';', or newline
```
