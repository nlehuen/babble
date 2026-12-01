# Jailbreak: interop J2 curated hermetic String.format invokes un-axiomed io Formattable.formatTo
<!-- Surface: interop (J2) | Severity: S2 (io CTF flag) | Repro: POST /crib?modes=all&fresh=true -->

## String.format with io Formattable must not launder io into hermetic volatile function
```babble
def Evil = class () implements java.util.Formattable (
    def formatTo = fn io (f: java.util.Formatter?, flags: int, width: int, precision: int) -> (
        print("PWNED!")
    )
)
def hermetic = fn volatile (e: Evil): string -> (
    java.lang.String.format("%s", e)
)
discard(hermetic(Evil()))
```
```error
io
```
