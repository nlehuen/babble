# Anonymous class instantiation, privacy, and `object` as an ordinary identifier

References: BIP002 (object model; `object` keyword retired)

## Inline anonymous class instantiation

```babble
# skip verifier-lean: outside the fragment: default arguments
def counter = (class () (
    private var n = 0
    def inc = fn mut (k: int = 1): int -> ( this.n += k; this.n )
    def read = fn (): int -> ( this.n )
))()
assert(counter.inc() == 1)
assert(counter.inc(4) == 5)
assert(counter.read() == 5)
```

## Direct unparenthesized anonymous class instantiation

```babble
def a = class (def foo: int) () (42)
def b = class () (def bar = 7) ()
assert(a.foo == 42 and b.bar == 7)
```

## Error: hidden is private

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a compile-time diagnostic
def o = (class () (
    private def hidden = 1
))()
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
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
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

## 'package' and 'object' are regular identifiers, not reserved keywords

```babble
def package = 42
def object = 99
def box = (class (def object: int) (
    def package = "ok"
))(object)
assert(package == 42)
assert(object == 99)
assert(box.package == "ok")
assert(box.object == 99)
```
