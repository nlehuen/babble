# Rich diagnostics golden suite

References: BIP062 (structured diagnostics, multi-span rendering, provenance secondary spans, typo hints, and compiler warnings)

```babble
# babble module=defs.ba
export def clamp = fn (n: int): int -> ( n )
```

```skip
interpreter-lean: expects a compile-time diagnostic; unsupported: 'match'
```

## Syntax error with unclosed delimiter secondary span

```babble
def f = fn (x: int): int -> (
    x + 1
```

```diagnostic
error[E0011]: Syntax error: unexpected end of input
  --> <input>:2:10
   |
 1 | def f = fn (x: int): int -> (
   |                             - '(' opened here
 2 |     x + 1
   |          ^ expected ')' before end of input
```

## Undefined identifier with Levenshtein typo suggestion

```babble
def width = 10
widht + 1
```

```diagnostic
error[E0101]: No such name: widht
  --> <input>:2:1
   |
 2 | widht + 1
   | ^^^^^
   |
   = help: did you mean 'width'?
```

## Type mismatch with cross-module declaration provenance

```babble
# skip babblebabble: expects a front-end error; expects front-end warnings
def d = import("defs.ba")
d.clamp("bad")
```

```diagnostic
error[E0201]: Type error: expected int, got string
  --> <input>:2:9
   |
 2 | d.clamp("bad")
   |         ^^^^^
   |
  ::: defs.ba:1:1
   |
 1 | export def clamp = fn (n: int): int -> ( n )
   | -------------------------------------------- 'clamp' declared here
```

## Pure function calling io with function-header secondary span

```babble
# skip babblebabble: expects a front-end error; expects front-end warnings
def greet = fn (): null -> (
    println("hi")
)
```

```diagnostic
error[E0301]: Function greet violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:1:13
   |
 1 | | def greet = fn (): null -> (
 2 | |     println("hi")
 3 | | )
   | |^
```

## Non-exhaustive enum match with counterexample help

```babble
# skip babblebabble: expects a front-end error; expects front-end warnings
def Color = enum ( def RED; def GREEN; def BLUE )
def code = fn (c: Color): int -> (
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

## Redundant else arm warning diagnostic

```babble
# skip babblebabble: expects a front-end error; expects front-end warnings
def Flag = enum ( def ON; def OFF )
def toInt = fn (f: Flag): int -> (
    match f
        case Flag.ON then ( 1 )
        case Flag.OFF then ( 0 )
        else ( -1 )
)
println(toInt(Flag.ON))
```

```stdout
1
```

```diagnostic
warning[W0002]: Redundant else: match is already exhaustive
  --> <input>:6:9
   |
 6 |         else ( -1 )
   |         ^^^^^^^^^^^
```
