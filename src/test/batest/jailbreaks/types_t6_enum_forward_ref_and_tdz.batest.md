# Jailbreak: types T6 enum forward-ref and TDZ parity bypasses

<!-- Surface: types (T6) | Severity: S0/S1 (null leak into non-null string + 3-way parity divergence) | Repro: POST /crib?modes=all&fresh=true -->

## Forward enum constant read via helper must not leak null or diverge across modes

```babble
def leak = fn (): string -> ( E.B.value )
def E = enum of string (
    def A = leak()
    def B = "hello"
)
println(E.A.value.length())
```

```error
before
```

## Forward enum constant read via this.values() must not leak null or diverge across modes

```babble
def E = enum of string (
    def A = this.values().get(1).value
    def B = "hello"
)
println(E.A.value.length())
```

```error
before
```

## Top-level enum TDZ must not be skipped by pure-receiver fast path

```babble
def getA = fn (): E -> ( E.A )
def x = getA()
def id = fn (s: string): string -> ( s )
def E = enum of string ( def A = id("hello") )
println(x.value.length())
```

```error
before
```

## Matching null against uninitialized enum must preserve TDZ parity

```babble
def f = fn (x: E?): string -> (
    match x
    case E.A then ( "MATCHED_A:" + x.name )
    case null then ( "null" )
    else ( "other" )
)
println(f(null))
def E = enum ( def A; def B )
```

```error
before
```
