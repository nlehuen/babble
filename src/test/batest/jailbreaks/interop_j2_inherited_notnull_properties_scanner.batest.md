# Jailbreak: interop J2 inherited class notnull marks Properties.getProperty and Scanner.findInLine non-null
<!-- Surface: interop (J2) | Severity: S1 | Repro: POST /crib?modes=interpret,O0,O1,O2&fresh=true -->

## Properties.getProperty must return string?
```babble
println("COMPILED")
def s: string = java.util.Properties().getProperty("missing")
println(s.length())
```
```error
Type error
```

## Scanner.findInLine must return string?
```babble
println("COMPILED")
def s: string = java.util.Scanner("abc").findInLine("zzz")
println(s.length())
```
```error
Type error
```
