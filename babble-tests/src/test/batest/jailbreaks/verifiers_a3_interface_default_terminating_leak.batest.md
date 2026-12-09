# Jailbreak: verifiers A3 interface default method leaks inferred termination to non-terminating overrides

<!-- Surface: verifiers (A3) | Severity: S0 (O1/O2/wasm-O1/wasm-O2 DCE the discarded i.m(1) interface call and print 42 while interpret/O0 overflow the stack) | Repro: POST /crib?modes=all&fresh=true -->

## Interface default certified terminating must not let a recursive class override be deleted by DCE

```babble
def I = interface ( def m = fn nothrow (n: int): int -> (n) )
def C = class () implements I ( def m = fn nothrow (n: int): int -> (1 + this.m(n + 1)) )
def run = fn (i: I): int -> (
    def _ = i.m(1)
    42
)
println(run(C()))
```

```error
Stack overflow
```

## Interface default certified terminating must not let a recursive object literal override be deleted by DCE

```babble
def I = interface ( def m = fn nothrow (n: int): int -> (n) )
def mk = fn (): I -> (object implements I ( def m = fn nothrow (n: int): int -> (1 + this.m(n + 1)) ))
def run = fn (i: I): int -> (
    def _ = i.m(1)
    42
)
println(run(mk()))
```

```error
Stack overflow
```
