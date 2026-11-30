# Jailbreak: interop J2 class notnull strips ? from generic return TypeVariables
<!-- Surface: interop (J2) | Severity: S1 | Repro: POST /crib?modes=interpret,O0,O1,O2&fresh=true -->

## String.transform returning string? must not be typed as non-null string
```babble
println("COMPILED")
def s: string = "hello".transform(fn (x: string): string? -> (null))
println(s.length())
```
```error
Type error
```

## Optional.orElseGet on Optional of string? must not strip ?
```babble
println("COMPILED")
def opt: java.util.Optional of string? = java.util.Optional.empty()
def s: string = opt.orElseGet(fn (): string? -> (null))
println(s.length())
```
```error
Type error
```
