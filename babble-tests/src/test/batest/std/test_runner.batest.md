# Layer-1 `std/test` Suite Runner, Hooks, Properties, and Reporters (`BIP088`)

Exercises `Suite`, `SuiteBuilder`, `ParallelSuite`, `RunOptions`, `RunnerHooks`, lifecycle error handling, `s.property`, `formatReport`, and `reportToJson` in `std/internal/test_runner.ba`.

```babble
# babble preamble
def test = import("std/test")
def SB = type test.SuiteBuilder
def C = type test.Context
def TS = test.TestStatus
def okBody = fn (t: mut C): void -> (t.assertTrue(true))
def noop = fn (t: mut C): void -> ()
def taggedSuite = fn (): test.Suite -> (
    test.suite("g", fn (s: mut SB): void -> (
        s.tag("u"); s.skip("later", "s1", fn (t: mut C): void -> (t.fail("x")))
        s.describe("d", fn (d: mut SB): void -> (
            d.tag("slow"); d.test("s2", fn (t: mut C): void -> (t.skip("y")))
            d.test("ok", okBody)
        ))
    ))
)
```

```skip
interpreter-lean: unsupported: 'type'
```

## Lifecycle hooks order across nested describe

```babble
def ev: mut list of string = list()
def mk = fn (m: string): shared fn io (t: mut C): void -> (fn io (t: mut C): void -> (ev.add(m)))
def s = test.suite("h", fn (s: mut SB): void -> (
    s.beforeAll(mk("bA")); s.afterAll(mk("aA"))
    s.beforeEach(mk("bE")); s.afterEach(mk("aE")); s.test("t1", mk("r1"))
))
assert(test.run(s).ok and ev.get(0) == "bA" and ev.get(4) == "aA")
```

## Nested describe inherits parent hooks

```babble
def ev: mut list of string = list()
def mk = fn (m: string): shared fn io (t: mut C): void -> (fn io (t: mut C): void -> (ev.add(m)))
def s = test.suite("h", fn (s: mut SB): void -> (
    s.beforeEach(mk("b1")); s.afterEach(mk("a1"))
    s.describe("d", fn (d: mut SB): void -> (d.test("t", mk("r"))))
))
assert(test.run(s).ok and ev.get(0) == "b1" and ev.get(1) == "r" and ev.get(2) == "a1")
```

## RunOptions tag and filter

```babble
def s = taggedSuite()
def r1 = test.run(s, test.RunOptions(tag: "u")).summary
def r2 = test.run(s, test.RunOptions(filter: "::ok")).summary
assert(r1.passed == 1 and r1.skipped == 2 and r2.passed == 1 and r2.tests == 1)
```

## RunOptions excludeTag and listOnly

```babble
def s = taggedSuite()
def r1 = test.run(s, test.RunOptions(excludeTag: "slow")).summary
def r2 = test.run(s, test.RunOptions(listOnly: true)).summary
assert(r1.skipped == 1 and r1.tests == 1 and r2.tests == 3)
```

## Parallel threadsafe group

```babble
def s = test.suite("p", fn (s: mut SB): void -> (
    s.parallel("g", fn (p: mut test.ParallelSuite): void -> (
        p.test("a", fn threadsafe (t: mut C): void -> (t.assertEq(9, 3 * 3)))
        p.test("b", fn threadsafe (t: mut C): void -> (t.assertTrue(true)))
    ))
))
assert(test.run(s).summary.passed == 2)
```

## Parameterized each

```babble
def s = test.suite("e", fn (s: mut SB): void -> (
    s.each("add", list(tuple(1, 2, 3), tuple(5, 7, 12)), fn (t: mut C, r: tuple of (int, int, int)): void -> (
        def (a, b, sum) = r; t.assertEq(sum, a + b)
    ))
))
assert(test.run(s).summary.passed == 2)
```

## Custom RunnerHooks receives start, end, and timestamps

```babble
def ev: mut list of string = list()
def H = class () implements test.RunnerHooks (
    def nowNanos = fn io (): long -> (100L)
    def onTestStart = fn mut io (id: string, n: string): void -> (ev.add(n))
    def onTestEnd = fn mut io (r: test.TestResult): void -> (ev.add(r.name))
)
assert(test.run(taggedSuite(), test.RunOptions(), H()).ok and ev.size() == 5)
```

## Uncaught exception in test and afterEach marks ERRORED

```babble
def s = test.suite("err", fn (s: mut SB): void -> (
    s.afterEach(fn io (t: mut C): void -> (throw exception("ae")))
    s.test("throws", fn io (t: mut C): void -> (throw exception("body")))
    s.test("ok", okBody)
))
def rep = test.run(s)
assert(not rep.ok and rep.summary.errored == 2 and rep.suites.get(0).status == TS.ERRORED)
```

## BeforeAll abort and afterAll exception

```babble
def s = test.suite("a", fn (s: mut SB): void -> (
    s.beforeAll(fn (t: mut C): void -> (t.fail("sf")))
    s.afterAll(fn io (t: mut C): void -> (throw exception("td")))
    s.test("t1", noop)
))
def r = test.run(s)
assert(not r.ok and r.summary.errored == 1 and r.suites.get(0).status == TS.ERRORED)
```

## BeforeAll exception and all-skipped suite

```babble
def s1 = test.suite("b", fn (s: mut SB): void -> (
    s.beforeAll(fn io (t: mut C): void -> (throw exception("sb")))
    s.test("t2", noop)
))
def s2 = test.suite("c", fn (s: mut SB): void -> (s.skip("no", "t3", noop)))
def r = test.runAll(list(s1, s2))
assert(not r.ok and r.summary.errored == 1 and r.suites.get(1).status == TS.SKIPPED)
```

## Property testing passes and shrinks counterexamples

```babble
def s = test.suite("p", fn (s: mut SB): void -> (
    s.property("ok", test.genInt(0, 9), fn (t: mut C, x: int): void -> (t.assertTrue(x >= 0)), 10, 3L)
    s.property("sh", test.genListOf(test.genInt(0, 50), 0, 12), fn (t: mut C, xs: list of int): void -> (t.assertTrue(xs.size() < 2)), 40, 7L)
))
assert(test.run(s).suites.get(0).tests.get(1).failures.get(0).property!.shrunkInput == "[0, 0]")
```

## Property testing exception and trial skip

```babble
def s = test.suite("p2", fn (s: mut SB): void -> (
    s.property("boom", test.genInt(0, 20), fn io (t: mut C, x: int): void -> (
        if x == 0 then (t.skip("z"))
        if x > 5 then (throw exception("big"))
    ), trials: 30, seed: 11L)
))
def rep = test.run(s)
assert(not rep.ok and rep.summary.failed == 1)
```

## Property testing skips filtered-out trials

```babble
def s = test.suite("p3", fn (s: mut SB): void -> (
    def g = test.genInt(0, 5).filter(fn (x: int): bool -> (x > 99), maxAttempts: 2)
    s.property("rej", g, fn (t: mut C, x: int): void -> (), trials: 3, seed: 1L)
))
assert(test.run(s).ok)
```

## FormatReport verbose and compact output

```babble
def s = test.suite("fmt", fn (s: mut SB): void -> (
    s.test("ok", okBody); s.skip("later", "sk", noop)
    s.test("bad", fn (t: mut C): void -> (t.assertEq(1, 2, "wrong")))
))
def rep = test.run(s)
def c = test.formatReport(rep, false); def v = test.formatReport(rep, true)
assert(c.indexOf("FAIL fmt::bad: wrong") >= 0 and v.indexOf("PASS fmt::ok") >= 0 and v.indexOf("SKIP fmt::sk") >= 0)
```

## ReportToJson escapes control characters and serializes snapshotPath

```babble
def s1 = test.suite("j1", fn (s: mut SB): void -> (
    s.tag("t1", "t2")
    s.test("e", fn (t: mut C): void -> (
        t.log("\"\\\"\nc\rd\t" + char(1)); t.log("2")
        t.recordFailure(test.FailureKind.FAIL, "s", "a", "b", "d", "a.snap", null)
        t.expectEq(1, 2)
    ))
))
def js = test.reportToJson(test.run(s1))
assert(js.indexOf("\\u0001") >= 0 and js.indexOf("a.snap") >= 0)
```

## ReportToJson serializes multiple suites

```babble
def s1 = test.suite("j1", fn (s: mut SB): void -> (s.test("a", okBody)))
def s2 = test.suite("j2", fn (s: mut SB): void -> (s.test("b", okBody)))
def js = test.reportToJson(test.runAll(list(s1, s2)))
assert(js.indexOf("\"j1\"") >= 0 and js.indexOf("\"j2\"") >= 0 and js.indexOf("\"ok\":true") >= 0)
```

## TestStatus enum values and valueOf round-trip

```babble
for st in TS.values() do (
    assert(TS.valueOf(st.name) == st)
)
assert(TS.valueOf("NO_SUCH") == null)
```

## Property default arguments and RunOptions testFileStem

```babble
def s = test.suite("df", fn (s: mut SB): void -> (
    s.property("p", test.genConstant(1), fn (t: mut C, v: int): void -> (t.assertEq(1, v)))
))
def rep = test.run(s, test.RunOptions(testFileStem: "stem"))
assert(rep.ok and test.formatReport(rep).indexOf("PASS:") >= 0)
```

## Soft property failure and errored report formatting

```babble
def s = test.suite("sf", fn (s: mut SB): void -> (
    s.property("soft", test.genInt(1, 5), fn (t: mut C, v: int): void -> (t.expectEq(0, v)), 5, 2L)
    s.test("err", fn io (t: mut C): void -> (throw exception("boom")))
))
assert(test.formatReport(test.run(s), true).indexOf("FAIL sf::err") >= 0)
```

## Non-matching filter and tag options select zero tests

```babble
def s = taggedSuite()
assert(test.run(s, test.RunOptions(filter: "none")).summary.tests == 0)
assert(test.run(s, test.RunOptions(tag: "none")).summary.tests == 0)
```

## FormatReport prints errorMessage when failures list is empty

```babble
def tr = test.TestResult("e::1", "1", list("e"), list(), TS.ERRORED, 0L, 0, 0, list(), list(), "", "crash")
def rep = test.RunReport(false, test.RunSummary(1, 1, 0, 0, 0, 1, 0, 0, 0L), list(test.SuiteReport("e", TS.ERRORED, 0L, list(tr))))
assert(test.formatReport(rep).indexOf("FAIL e::1: crash") >= 0)
```
