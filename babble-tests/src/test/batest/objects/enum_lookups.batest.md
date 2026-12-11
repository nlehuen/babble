# Enum lookups, aliases, built-in members and statics

References: `BIP056` (enums: `valueOf`, `fromValue`, aliases, `compareTo`, static blocks), `BIP002` (interface default methods), `BIP046-P3` (Babble Core and the Featherweight Babble translation run these cases against each other: a constant is an instance laid out statically, and a lookup compared with a constant compares ordinals).

## `fromValue` and `valueOf` compared with constants, aliases and `null`

```babble
def Color = enum of string ( def RED = "r"; def GREEN = "g"; def VERT = GREEN )
assert(Color.fromValue("g") == Color.GREEN)
assert(Color.fromValue("x") == null)
assert(Color.valueOf("VERT") == Color.GREEN)
assert(Color.valueOf("RED") != Color.GREEN)
assert(Color.fromValue("r") == Color.valueOf("RED"))
println(Color.VERT)
```

```stdout
GREEN
```

## Built-in `compareTo` and `toString` on a constant

```babble
def Color = enum ( def RED; def GREEN; def BLUE )
println(Color.RED.compareTo(Color.BLUE))
println(Color.GREEN.toString())
println(Color.BLUE > Color.GREEN)
```

```stdout
-2
GREEN
true
```

## Enum statics, methods and interface defaults

```babble
def Named = interface ( def name: string; def shout = fn (): string -> ( this.name + "!" ) )
def Dir = enum implements Named (
    def N; def S
    def flip = fn (): Dir -> ( if (this.ordinal == 0) then ( Dir.S ) else ( Dir.N ) )
) static ( def DEFAULT: Dir = N )
println(Dir.N.flip())
println(Dir.DEFAULT.shout())
```

```stdout
S
N!
```
