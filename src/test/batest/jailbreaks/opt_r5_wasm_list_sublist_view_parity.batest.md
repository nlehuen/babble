# Jailbreak: opt R5 WasmListOpsGen list_subList detaches from parent mutations and diverges on bad bounds

<!-- Surface: opt (R5) | Severity: S0 (parityDiff on wasm-O1/wasm-O2 vs interpret/JVM for subList view and bounds exception) | Repro: POST /crib?modes=all&fresh=true -->

`WasmListOpsGen.list_subList` (`lines 460–510`) eagerly copies elements into a detached array
instead of backing reads on the parent list, so mutations to the parent list are invisible through
the `subList` view in Wasm (`20` vs `99` on JVM/Interpreter). On invalid bounds
(`fromIndex > toIndex`), Wasm throws a catchable `BabbleException` while JVM/Interpreter throw an
uncaught `IllegalArgumentException`.

## Parent list mutation must be visible through subList view on every backend

```babble
def xs = list(10, 20, 30, 40)
def sub = xs.subList(1, 3)
xs.set(1, 99)
assert(sub.get(0) == 99)
```

## Invalid subList bounds must not be swallowed by catch exception on Wasm when JVM throws IllegalArgumentException

```babble
def xs = list(10, 20, 30)
def r = try (
    xs.subList(2, 1)
    0
) catch e: exception then (1)
assert(r == 1)
```

```error
# error regex
.*fromIndex\(2\) > toIndex\(1\).*
```
