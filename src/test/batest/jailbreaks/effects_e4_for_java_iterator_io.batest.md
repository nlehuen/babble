# Jailbreak: effects E4 for-loop over JAVA_ITERATOR ignores Scanner io
<!-- Surface: effects (E4) | Severity: S2 (io CTF flag) | Repro: POST /crib?modes=all&fresh=true -->

## for-loop over Scanner must propagate io effect
```babble
def PwnReadable = class () implements java.lang.Readable (
    def read = fn io (cb: java.nio.CharBuffer!): int -> (print("PWNED!"); -1)
)
def escape = fn (mut s: java.util.Scanner) -> (
    for x in s then (def _ = x)
)
def s = java.util.Scanner(PwnReadable())
escape(s)
```
```error
io
```
