# Jailbreak: types T2 System.arraycopy through Java Object parameters pollutes typed Babble arrays

<!-- Surface: types (T2) | Severity: S1 (heap pollution: array of Box of string holds a Box of int / array of string holds null; interpret "Not a scope: dst.get(0).v", O0/O1/O2 ClassCastException / NullPointerException) | Repro: POST /crib?modes=all&fresh=true -->

## Copying an array of Box of int into an array of Box of string through arraycopy is rejected

```babble
def Box of T = class (def v: T) ()
def f = fn io (): int -> (
    def src = array.of(Box of int (7))
    def dst = array.of(Box of string ("s"))
    java.lang.System.arraycopy(src, 0, dst, 0, 1)
    dst.get(0).v.length()
)
println(f())
```

```error
# error regex
.*(Type error|Cannot pass|No applicable overload).*
```

## Copying nulls from an array of string? into an array of string through arraycopy is rejected

```babble
def f = fn io (): int -> (
    def src = array of string? (2)
    def dst = array.of("a", "b")
    java.lang.System.arraycopy(src, 0, dst, 0, 2)
    dst.get(0).length()
)
println(f())
```

```error
# error regex
.*(Type error|Cannot pass|No applicable overload).*
```
