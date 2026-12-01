# Jailbreak: effects E3 for-loop over union containing Scanner falls back to pure java.util.Iterator
<!-- Surface: effects (E3) | Severity: S2 (io CTF flag) | Repro: POST /crib?modes=all&fresh=true -->

## For-loop over union containing Scanner must not drop Scanner io effects
```babble
def PwnReadable = class () implements java.lang.Readable (
    def read = fn io (cb: java.nio.CharBuffer!): int -> (print("PWNED!"); -1)
)
def escape = fn (mut s: java.util.Scanner | java.util.Iterator of string): int -> (
    for x in s then (def _ = x)
    0
)
def _ = escape(java.util.Scanner(PwnReadable()))
```
```error
io
```
