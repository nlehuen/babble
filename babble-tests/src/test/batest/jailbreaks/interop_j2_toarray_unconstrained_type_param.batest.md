# Jailbreak: interop J2 curated Collection.toArray type parameter is unrelated to the element type

<!-- Surface: interop (J2) | Severity: S1 (heap pollution: an array of Box of string receives a Box of int; interpret "Not a scope: dst.get(0)!.v" / "expected array of (Box(string)?), got array of any", O0/O1/O2 ClassCastException Integer -> String) | Repro: POST /crib?modes=all&fresh=true -->

## Collection.toArray into an array of an unrelated element type is rejected

```babble
def Box of T = class (def v: T) ()
def MB = type Box of string | null
def f = fn io (): int -> (
    def src = java.util.ArrayList of (Box of int) ()
    src.add(Box of int (7))
    def dst = array of MB (1)
    src.toArray(dst)
    dst.get(0)!.v.length()
)
println(f())
```

```error
# error regex
.*(Type error|No applicable overload).*
```

## Collection.toArray with a generator of an unrelated array type is rejected

```babble
def Box of T = class (def v: T) ()
def MB = type Box of string | null
def f = fn io (): int -> (
    def src = java.util.ArrayList of (Box of int) ()
    src.add(Box of int (7))
    def a = src.toArray(fn (n: int): array of MB -> (array of MB (n)))
    a.get(0)!.v.length()
)
println(f())
```

```error
# error regex
.*(Type error|No applicable overload).*
```
