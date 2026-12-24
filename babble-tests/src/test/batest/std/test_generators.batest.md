# Layer-1 `std/test` Generators, PRNG, and Choice-Tape Shrinker (`BIP088`)

Exercises `TestRng`, `ChoiceTape`, `Gen` combinators (`map`, `flatMap`, `filter`, `zip`), built-in generators, and `shrinkTape` in `std/internal/test_gen.ba`.

```babble
# babble preamble
def test = import("std/test")
def throws = fn io (f: fn io (): any?): bool -> (
    try (f(); false) catch _: exception (true)
)
```

```skip
interpreter-lean: unsupported: 'type'
```

## TestRng bounds and primitives

```babble
def r = test.TestRng(42L)
assert(r.seed() == 42L)
def n = r.nextBounded(10)
def ir = r.nextIntRange(5, 15)
def lr = r.nextLongRange(100L, 200L)
def eq = r.nextLongRange(7L, 7L)
def d = r.nextDouble()
def _ = r.nextByte(); def _ = r.nextBool()
assert(n >= 0 and n < 10 and ir >= 5 and ir <= 15 and lr >= 100L and lr <= 200L and eq == 7L and d >= 0.0 and d < 1.0)
```

## TestRng full-width ranges and invalid bound errors

```babble
def r = test.TestRng(1L)
def _ = r.nextIntRange(-2147483648, 2147483647)
def _ = r.nextLongRange(-9223372036854775807L - 1L, 9223372036854775807L)
assert(throws(fn io (): any? -> (r.nextBounded(0))))
assert(throws(fn io (): any? -> (r.nextIntRange(10, 5))))
assert(throws(fn io (): any? -> (r.nextLongRange(10L, 5L))))
```

## ChoiceTape record mode and overflow long draw

```babble
def rng: mut shared test.TestRng = test.TestRng(9L)
def rec = test.ChoiceTape(rng, list(), false)
assert(rec.drawU64(0L) == 0L and rec.drawU64(9223372036854775807L) >= 0L)
assert(rec.drawInt(5, 5) == 5 and rec.drawLong(8L, 8L) == 8L)
def _ = rec.drawLong(-5000000000000000000L, 5000000000000000000L)
def _ = rec.drawBool()
assert(rec.snapshot().size() == 5)
```

## ChoiceTape replay clamping and exhaustion

```babble
def rng: mut shared test.TestRng = test.TestRng(9L)
def rep = test.ChoiceTape(rng, list(-5L, 99L), true)
assert(rep.drawU64(10L) == 0L and rep.drawU64(10L) == 99L % 11L)
var ex = false
try (rep.drawU64(5L)) catch _ (ex = true)
assert(ex)
```

## Gen map, flatMap, filter, and zip

```babble
def rng: mut shared test.TestRng = test.TestRng(17L)
def g = test.genInt(1, 20).filter(fn (x: int): bool -> (x % 2 == 0)).map(fn (x: int): int -> (x * 10)).flatMap(fn (x: int): shared test.Gen of int -> (test.genConstant(x + 1)))
def (v, b) = g.zip(test.genBool()).draw(test.ChoiceTape(rng, list(), false))
assert(v >= 21 and v <= 201 and v % 10 == 1 and (b or not b))
```

## Gen filter throws TapeRejected after maxAttempts

```babble
def rng: mut shared test.TestRng = test.TestRng(17L)
def g = test.genInt(0, 5).filter(fn (x: int): bool -> (x > 100), maxAttempts: 3)
var rejected = false
try (g.draw(test.ChoiceTape(rng, list(), false))) catch _ (rejected = true)
assert(rejected)
```

## Built-in scalar generators

```babble
def rng: mut shared test.TestRng = test.TestRng(99L)
def tape = test.ChoiceTape(rng, list(), false)
def l = test.genLong(10L, 20L).draw(tape)
def d = test.genDouble(1.0, 2.0).draw(tape)
def c = test.genChar('a', 'z').draw(tape)
assert(l >= 10L and l <= 20L and d >= 1.0 and d <= 2.0 and c >= 'a' and c <= 'z')
```

## Built-in collection generators and genOneOf guard

```babble
def rng: mut shared test.TestRng = test.TestRng(99L)
def tape = test.ChoiceTape(rng, list(), false)
def bs = test.genBytes(2, 6).draw(tape)
def s = test.genAsciiString(3, 8).draw(tape)
def picked = test.genOneOf(list("x", "y")).draw(tape)
assert(bs.size() >= 2 and s.length() >= 3 and (picked == "x" or picked == "y"))
assert(throws(fn io (): any? -> (test.genOneOf(list of int ()))))
```

## Property shrinking binary searches integer counterexamples

```babble
def s = test.suite("sh", fn (s: mut test.SuiteBuilder): void -> (
    s.property("b", test.genInt(0, 100), fn (t: mut test.Context, v: int): void -> (t.assertTrue(v < 17)), 50, 7L)
))
def p = test.run(s).suites.get(0).tests.get(0).failures.get(0).property!
assert(p.shrunkInput == "17" and p.shrinkSteps > 0)
```

## Property shrinking reports zero steps for minimal constant input

```babble
def s = test.suite("z", fn (s: mut test.SuiteBuilder): void -> (
    s.property("z", test.genConstant(0), fn (t: mut test.Context, v: int): void -> (t.fail("m")), 5, 1L)
))
def p = test.run(s).suites.get(0).tests.get(0).failures.get(0).property!
assert(p.shrunkInput == "0" and p.shrinkSteps == 0)
```

## Default TestRng seed, nextBool distribution, and shrink budget cap

```babble
def r = test.TestRng()
var t = 0; var f = 0; var i = 0
while i < 20 do (if r.nextBool() then (t += 1) else (f += 1); i += 1)
assert(t > 0 and f > 0)
def s = test.suite("c", fn (s: mut test.SuiteBuilder): void -> (
    s.property("c", test.genListOf(test.genInt(0, 9), 2, 9), fn (c: mut test.Context, xs: list of int): void -> (c.fail()), 5, 3L, 2)
))
assert(not test.run(s).ok)
```
