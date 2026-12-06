# Jailbreak: opt R5 AeGraphBuilder.visitBlock resets currentStmtHasPriorEffect causing stale CSE load at -O2

<!-- Surface: opt (R5) | Severity: S0 (silent wrong code: 21 at -O2/wasm-O2 vs 32 at interpret/-O0/-O1/wasm-O1) | Repro: POST /crib?modes=all&fresh=true -->

## CSE must not hoist field load across side-effecting block subexpression at -O2

```babble
def Box = class () (var v: int = 1)
def bump = fn (b: mut Box): int -> (b.v = 2; 10)
def f = fn (): int -> (
    def b = Box()
    def a = (bump(b); 1) + b.v
    def c = b.v
    a * 10 + c
)
println(f())
```

```stdout
32
```
