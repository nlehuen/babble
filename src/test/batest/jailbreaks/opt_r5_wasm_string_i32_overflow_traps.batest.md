# Jailbreak: opt R5 Wasm string indexOf and copyValueOf signed i32 overflow traps

<!-- Surface: opt (R5) | Severity: S0 (Wasm uncaught RuntimeError trap vs JVM parity) | Repro: POST /crib?modes=all&fresh=true -->

## indexOf supplementary code point with Integer.MAX_VALUE must return -1 on Wasm

```babble
def s = "😀"
println(s.indexOf(128512, 2147483647))
```

```stdout
-1
```

## String.copyValueOf with overflowing offset+count must throw catchable exception on Wasm

```babble
def cs = "abc".toCharArray()
try (
    println(java.lang.String.copyValueOf(cs, 1, 2147483647))
) catch e then (println("caught"))
```

```stdout
caught
```
