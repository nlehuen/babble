# Jailbreak : opt R5 WebAssembly string case mapping and strip are ASCII-only
<!-- Surface: opt (R5) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true | Observed : parityDiff between interpret/O0/O1/O2 and wasm-O1/wasm-O2 -->

`toUpperCase()`, `toLowerCase()` and `equalsIgnoreCase(...)` are portable, but the WebAssembly 3.0 string runtime maps only ASCII letters : `é`, `ö`, `ß` (to `SS`), `İ` (to `i̇`), `ǅ`, final sigma and `ﬁ` keep their case, and `equalsIgnoreCase` compares non-ASCII letters exactly. `strip()` (unlike the already fixed `isBlank()`) also misses non-ASCII `Character.isWhitespace` characters such as ` `.

## Non-ASCII case mapping agrees in every backend

```babble
println("Héllo Wörld ß".toUpperCase() + " " + "ÀÖ İ".toLowerCase() + " " + "ǅ ΑΣ ﬁ".toUpperCase())
println("ΑΣ".toLowerCase())
```

```stdout
HÉLLO WÖRLD SS àö i̇ Ǆ ΑΣ FI
ας
```

## Non-ASCII equalsIgnoreCase agrees in every backend

```babble
println("" + "ı".equalsIgnoreCase("I") + " " + "ǅ".equalsIgnoreCase("ǆ") + " " + "K".equalsIgnoreCase("K") + " " + "é".equalsIgnoreCase("É"))
```

```stdout
true true true true
```

## strip removes non-ASCII whitespace in every backend

```babble
def s = " x "
println("" + s.strip().length() + " " + s.trim().length())
```

```stdout
1 3
```
