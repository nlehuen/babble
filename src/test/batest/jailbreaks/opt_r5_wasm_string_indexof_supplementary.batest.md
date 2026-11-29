# Jailbreak: opt R5 Wasm String.indexOf/lastIndexOf supplementary code points
<!-- Surface: opt (R5) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## String indexOf and lastIndexOf must match supplementary code points in Wasm as on JVM
```babble
def s = "\uD83D\uDE00"
println("" + s.indexOf(128512) + "," + s.lastIndexOf(128512))
```
```stdout
0,0
```
