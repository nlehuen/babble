# Jailbreak: ownership O2 for-loop blindly uses typeArgCapabilities().get(0) for custom iterables

<!-- Surface: ownership (O2) | Severity: S2 (mutates frozen shared object via for-loop element binding) | Repro: POST /crib?modes=all&fresh=true -->

## For-loop element capability must respect iterator().next() return capability

```babble
def Box = class (var v: int) ()
def FakeIter of T = class (def fb: shared Box, def dummy: T) (
    def iterator = fn () -> (
        def saved = this.fb
        object (
            var done = false
            def hasNext = fn (): bool -> (not this.done)
            def next = fn mut (): shared Box -> (this.done = true; saved)
        )
    )
)
def f: shared Box = freeze(Box(1))
def it = FakeIter of (mut shared Box) (f, Box(2))
for x in it then (x.v = 999)
println(f.v)
```

```error
const
```
