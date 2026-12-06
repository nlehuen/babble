# Jailbreak: opt R5 WasmJsGlueGen double-rounds float(string) and subnormal hex double(string)

<!-- Surface: opt (R5) | Severity: S0 (JVM vs Wasm numeric parity divergence) | Repro: POST /crib?modes=all&fresh=true -->

## Parsing decimal float near midpoint must not double-round on Wasm

```babble
def s = "1.0000001788139343"
println(float(s))
```

```stdout
1.0000001
```

## Parsing subnormal hex double must not double-round on Wasm

```babble
def h = "0x1.0000000000002ffffffffp-1023"
println(double(h))
```

```stdout
1.112536929253601E-308
```
