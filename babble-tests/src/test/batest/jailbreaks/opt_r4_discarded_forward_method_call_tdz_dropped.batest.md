# Jailbreak: opt R4 -O1 drops a discarded call to a method defined below the field initializer

<!-- Surface: opt (R4) | Severity: S0 (O1, O2, wasm-O1 and wasm-O2 print 0; interpret and O0 throw "Member used before definition: w") | Repro: POST /crib?modes=all&fresh=true -->

A class body runs in order, so `this.w()` in a field initializer above `def w` must fail
(`backend_value_parity`: "A field initializer calling a method defined below it fails in every
mode"). When the call's result is discarded through `def _`, the optimizer treats the pure
method call as droppable and deletes the member TDZ check with it.

## A discarded call to a method defined below its field initializer still fails

```babble
def K = class () (
    def a: int = (def _ = this.w(); 0)
    def w = fn (): int -> (41)
)
println(K().a)
```

```error
Member used before definition: w
```
