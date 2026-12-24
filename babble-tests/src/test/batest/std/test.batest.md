# Layer-1 `std/test` unit testing framework (`BIP088`)

Exercises Layer-1 pure portable `std/test` across JVM (`interpret`, `-O0`, `-O1`, `-O2`), WebAssembly 3.0 (`wasm-O1`, `wasm-O2`), and `babblebabble`.

```babble
# babble preamble
def test = import("std/test")
def SB = type test.SuiteBuilder
def C = type test.Context
def run1 = fn io (f: shared fn io (t: mut C): void): test.RunReport -> (
    test.run(test.suite("s", fn (s: mut SB): void -> (s.test("t", f))))
)
```

## Core assertions and narrowing

```babble
def rep = run1(fn (t: mut C): void -> (
    t.assertTrue(true)
    t.assertFalse(false)
    t.assertEq(42, 40 + 2)
    t.assertNotEq(1, 2)
    t.assertNull(null)
    def v: int? = 9
    t.assertNotNull(v)
    t.assertEq(9, v!)
    t.assertNear(3.14, 3.1401, 0.01)
))
print(rep.ok, "|", rep.summary.assertionsPassed)
```

```stdout
true|8
```

## Soft expect and assertThrows

```babble
def rep = run1(fn io (t: mut C): void -> (
    t.assertFalse(t.expectEq(1, 2, "a") or t.expectEq(3, 4, "b"))
    def e = t.assertThrows(fn io (): void -> (throw exception("boom")), "boom")
    t.assertContains(string(e), "boom")
))
print(rep.ok, "|", rep.suites.get(0).tests.get(0).failures.size())
```

```stdout
false|2
```

## Catching exception cannot mask recorded failure

```babble
def rep = run1(fn (t: mut C): void -> (
    try (t.assertEq(1, 2, "fail")) catch _: exception (
        # intentionally swallowed
    )
))
print(rep.ok, "|", rep.summary.failed, "|", rep.summary.assertionsFailed)
```

```stdout
false|1|1
```

## Lifecycle hooks order

```babble
def ev: mut list of string = list()
def mark = fn (m: string): shared fn io (t: mut C): void -> (fn io (t: mut C): void -> (ev.add(m)))
def s = test.suite("h", fn (s: mut SB): void -> (
    s.beforeAll(mark("bA"))
    s.afterAll(mark("aA"))
    s.beforeEach(mark("bE"))
    s.afterEach(mark("aE"))
    s.test("t1", mark("run"))
))
print(test.run(s).ok, "|", ev)
```

```stdout
true|[bA, bE, run, aE, aA]
```

## Cleanup LIFO and subtests

```babble
def ev: mut list of string = list()
def rep = run1(fn io (t: mut C): void -> (
    t.cleanup(fn io (): void -> (ev.add("c1")))
    t.cleanup(fn io (): void -> (ev.add("c2")))
    t.run("sub", fn io (u: mut C): void -> (u.assertEq(2, 1 + 1)))
    ev.add("ok")
))
print(rep.ok, "|", ev)
```

```stdout
true|[ok, c2, c1]
```

## Skip, tags, and nested describe

```babble
def s = test.suite("g", fn (s: mut SB): void -> (
    s.tag("u")
    s.skip("later", "s1", fn (t: mut C): void -> (t.fail("x")))
    s.describe("d", fn (d: mut SB): void -> (
        d.test("s2", fn (t: mut C): void -> (t.skip("y")))
        d.test("ok", fn (t: mut C): void -> (t.assertEq(1, 1)))
    ))
))
def r = test.run(s, test.RunOptions(tag: "u")).summary
print(r.passed, "|", r.skipped)
```

```stdout
1|2
```

## Parallel threadsafe group

```babble
def s = test.suite("g", fn (s: mut SB): void -> (
    s.parallel("p", fn (p: mut test.ParallelSuite): void -> (
        p.test("ok", fn threadsafe (t: mut C): void -> (t.assertEq(9, 3 * 3)))
    ))
))
def rep = test.run(s)
print(rep.ok, "|", rep.summary.passed)
```

```stdout
true|1
```

## Parameterized each

```babble
def s = test.suite("e", fn (s: mut SB): void -> (
    s.each("add", list(tuple(1, 2, 3), tuple(5, 7, 12)), fn (t: mut C, r: tuple of (int, int, int)): void -> (
        def (a, b, sum) = r
        t.assertEq(sum, a + b)
    ))
))
print(test.run(s).summary.passed)
```

```stdout
2
```

## Byte diffs

```babble
def rep = run1(fn (t: mut C): void -> (
    def a = (array of byte).of(byte(1), byte(2))
    def b = (array of byte).of(byte(1), byte(9))
    t.assertBytesEq(a, a)
    t.assertFalse(t.expectBytesEq(a, b))
))
print(rep.ok, "|", rep.summary.assertionsPassed, "|", rep.summary.assertionsFailed)
```

```stdout
false|2|1
```

## Property testing with integrated shrinking and JSON report

```babble
def s = test.suite("p", fn (s: mut SB): void -> (
    s.property("len", test.genListOf(test.genInt(0, 50), 0, 12), fn (t: mut C, xs: list of int): void -> (
        t.assertTrue(xs.size() < 2)
    ), trials: 40, seed: 7L)
))
def rep = test.run(s)
def pi = rep.suites.get(0).tests.get(0).failures.get(0).property!
print(pi.shrunkInput, "|", test.reportToJson(rep).indexOf("\"ok\":false") >= 0)
```

```stdout
[0, 0]|true
```
