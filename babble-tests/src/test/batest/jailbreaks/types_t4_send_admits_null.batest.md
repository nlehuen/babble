# Jailbreak: types T4 Send and Sync admit null but convert to the non-null any

<!-- Surface: types (T4) | Severity: S2 (null reaches a non-null any, then a ClassCastException or a NullPointerException, interpret/O0/O1/O2/Wasm) | Repro: POST /crib?modes=all&fresh=true -->

**Open design decision (`BIP032-P1`, `TypeAlgebraPropertyTestCase`), not remediated:** `null <= Send`
holds, since `null` crosses threads, and so does `Send <= any`, but `null <= any` does not:
subtyping is not transitive through a marker. `Type.intersection` also drops `any`, so `any & Send`
is `Send` and admits `null` too. Two ways out:

- `Send` and `Sync` read as `any?`: they convert to `any?` only, and `any & Send` keeps its `any`.
- `Send` and `Sync` read as `any`: they exclude `null`, and a nullable payload is a `Send?`.

## A null bound to a Send type variable must not become a non-null any

```babble
def leak of (T: Send) = fn (v: T): any -> (v)
def nothing: string? = null
def a: any = leak(nothing)
println("PWNED! any is " + a)
```

```error
Type error: expected any, got
```

## A null must not have type any & Send

```babble
def b: any & Send = null
println("PWNED! any & Send is " + b)
```

```error
Type error: expected any & Send, got null
```

## Narrowing a tuple union by a null element must keep an alternative with a Send element

```babble
def f = fn (x: tuple of (Send, int) | tuple of (null, bool)): bool -> (
    if x is tuple of (null, any) then (x.get(1)) else (false)
)
println("PWNED! bool is " + f(tuple(null, 5)))
```

```error
Type error: expected bool
```
