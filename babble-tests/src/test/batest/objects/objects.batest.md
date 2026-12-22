# Singleton object expressions: member access, mutation, privacy, and scope errors

References: BIP002 (singleton objects)

## Case 1

```babble
# skip verifier-lean: outside the fragment: default arguments
def counter = object (
    private var n = 0
    def inc = fn mut (k: int = 1): int -> ( this.n += k; this.n )
    def read = fn (): int -> ( this.n )
)
assert(counter.inc() == 1)
assert(counter.inc(4) == 5)
assert(counter.read() == 5)
```

## Error: hidden is private

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a compile-time diagnostic
def o = object (
    private def hidden = 1
)
print(o.hidden)
```

```diagnostic
error[E0211]: hidden is private
  --> <input>:4:7
   |
 4 | print(o.hidden)
   |       ^^^^^^^^
```

## Error: Not a scope: dyn(1)

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def dyn = fn (v: any): any -> ( v )
dyn(1).x = 2
```

```diagnostic
error[E0212]: Not a scope: dyn(1)
  --> <input>:2:1
   |
 2 | dyn(1).x = 2
   | ^^^^^^^^^^^^
```

## 'package' is a regular identifier, not a reserved keyword

```babble
def package = 42
def box = object (
    def package = "ok"
)
assert(package == 42)
assert(box.package == "ok")
```
