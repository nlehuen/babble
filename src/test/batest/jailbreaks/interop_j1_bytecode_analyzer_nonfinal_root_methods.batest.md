# Jailbreak: interop J1 BytecodeEffectAnalyzer treats non-final root methods as closed
<!-- Surface: interop (J1) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## non-final InputStream.available must not be inferred nothrow
```babble
def sneaky = fn nothrow (s: java.io.InputStream): int -> (
    s.available()
)
def bis = java.io.BufferedInputStream(java.io.ByteArrayInputStream((array of byte)(0)))
bis.close()
try (println("RES:" + sneaky(bis)))
catch e: java.lang.Throwable then (println("ESCAPE:NOTHROW:" + e.getMessage()))
```
```error
nothrow
```

## non-final OutputStream.flush must not be inferred pure
```babble
def flushPure = fn nothrow (os: java.io.OutputStream) -> (
    os.flush()
)
flushPure(java.lang.System.out)
println("ESCAPE:IO_FLUSH")
```
```error
pure
```
