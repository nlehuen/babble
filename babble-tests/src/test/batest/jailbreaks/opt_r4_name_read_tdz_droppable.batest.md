# Jailbreak: opt R4 AeGraph marks uninitialized NameRead pure and droppable

<!-- Surface: opt (R4) | Severity: S0 (O2 and wasm-O2 eliminate TDZ throw on X - X) | Repro: POST /crib?modes=all&fresh=true -->

## Uninitialized final top-level binding preserves TDZ throw under X - X

```babble
def f = fn (): int -> (X - X)
var threw = false
try (f()) catch e then (threw = true)
def X = 42
assert(threw)
```
