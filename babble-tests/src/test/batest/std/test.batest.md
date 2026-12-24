# Layer-1 `std/test` Assertions, Diffs, and Context (`BIP088`)

Exercises `std/test` (`test_assert.ba`) assertions, soft expectations, diffs, `formatVal`, `deriveSeed`, and `Context` logs, RNG seeding, cleanups, and subtests across JVM, WebAssembly 3.0, and `babblebabble`.

```babble
# babble preamble
def test = import("std/test")
def FK = test.FailureKind
def SB = type test.SuiteBuilder
def C = type test.Context
def run1 = fn io (f: shared fn io (t: mut C): void): test.RunReport -> (
    test.run(test.suite("s", fn (s: mut SB): void -> (s.test("t", f))))
)
def failKind = fn io (f: shared fn io (t: mut C): void): FK -> (
    run1(f).suites.get(0).tests.get(0).failures.get(0).kind
)
```

```skip
interpreter-lean: unsupported: 'type'
```

## Core assertions pass and narrow nullables

```babble
def rep = run1(fn (t: mut C): void -> (
    t.assertTrue(true); t.assertFalse(false)
    t.assertEq(42, 40 + 2); t.assertNotEq(1, 2)
    t.assertNull(null)
    def v: int? = 9
    t.assertNotNull(v); t.assertEq(9, v!)
    t.assertNear(3.14, 3.1401, 0.01)
    t.assertNearFloat(1.5f, 1.50001f, 0.01f)
))
assert(rep.ok and rep.summary.assertionsPassed == 9)
```

## Boolean and equality failure kinds

```babble
assert(failKind(fn (t: mut C): void -> (t.assertTrue(false, "t"))) == FK.ASSERT_TRUE)
assert(failKind(fn (t: mut C): void -> (t.assertFalse(true, "f"))) == FK.ASSERT_FALSE)
assert(failKind(fn (t: mut C): void -> (t.assertEq(1, 2, "eq"))) == FK.ASSERT_EQ)
assert(failKind(fn (t: mut C): void -> (t.assertNotEq(5, 5, "neq"))) == FK.ASSERT_NEQ)
```

## Identity assertions pass and fail

```babble
def Box = class (var x: int)
def a = Box(1); def b = Box(1)
assert(run1(fn io (t: mut C): void -> (t.assertSame(a, a); t.assertNotSame(a, b))).ok)
assert(failKind(fn io (t: mut C): void -> (t.assertSame(a, b))) == FK.ASSERT_SAME)
assert(failKind(fn io (t: mut C): void -> (t.assertNotSame(a, a))) == FK.ASSERT_NOT_SAME)
```

## Nullability failure kinds

```babble
assert(failKind(fn (t: mut C): void -> (t.assertNull(7))) == FK.ASSERT_NULL)
assert(failKind(fn (t: mut C): void -> (t.assertNotNull(null))) == FK.ASSERT_NOT_NULL)
```

## Near assertions with NaN and relEps

```babble
def nan = 0.0 / 0.0
assert(failKind(fn (t: mut C): void -> (t.assertNear(nan, 1.0))) == FK.ASSERT_NEAR)
assert(failKind(fn (t: mut C): void -> (t.assertNear(1.0, nan))) == FK.ASSERT_NEAR)
assert(failKind(fn (t: mut C): void -> (t.assertNear(1.0, 2.0, 0.01))) == FK.ASSERT_NEAR)
assert(run1(fn (t: mut C): void -> (t.assertNear(1000.0, 1005.0, 0.0, relEps: 0.01))).ok)
```

## NearFloat failure kind

```babble
assert(failKind(fn (t: mut C): void -> (t.assertNearFloat(1.0f, 2.0f, 0.01f))) == FK.ASSERT_NEAR)
```

## Int and generic array equality

```babble
def ia = (array of int).of(1, 2); def ib = (array of int).of(1, 3)
def sa = (array of string).of("a", "b")
assert(run1(fn io (t: mut C): void -> (t.assertIntsEq(ia, ia); t.assertArrayEq(sa, sa))).ok)
assert(failKind(fn io (t: mut C): void -> (t.assertIntsEq(ia, ib))) == FK.ASSERT_ARRAY_EQ)
```

## Generic array element and length mismatches

```babble
def sa = (array of string).of("a", "b")
def sb = (array of string).of("a", "c")
def sc = (array of string).of("a")
assert(failKind(fn io (t: mut C): void -> (t.assertArrayEq(sa, sb))) == FK.ASSERT_ARRAY_EQ)
assert(failKind(fn io (t: mut C): void -> (t.assertArrayEq(sa, sc))) == FK.ASSERT_ARRAY_EQ)
```

## Byte diffs at near and far offsets

```babble
def a = array of byte (16); def b = array of byte (16)
b.set(12, byte.wrap(0xAB))
def d = test.diffBytes(a, b)
assert(d.indexOf("first mismatch at byte offset 12") >= 0 and d.indexOf("ab") >= 0)
assert(failKind(fn io (t: mut C): void -> (t.assertBytesEq(a, b))) == FK.ASSERT_BYTES_EQ)
assert(run1(fn io (t: mut C): void -> (t.assertBytesEq(a, a))).ok)
```

## Contains, size, and unconditional fail

```babble
assert(run1(fn (t: mut C): void -> (t.assertContains("hello", "ell"); t.assertSize(3, 3))).ok)
assert(failKind(fn (t: mut C): void -> (t.assertContains("abc", "xyz"))) == FK.ASSERT_CONTAINS)
assert(failKind(fn (t: mut C): void -> (t.assertSize(3, 4))) == FK.ASSERT_SIZE)
assert(failKind(fn (t: mut C): void -> (t.fail("boom"))) == FK.FAIL)
```

## Soft expect accumulates failures and assertThrows passes

```babble
def rep = run1(fn io (t: mut C): void -> (
    t.assertFalse(t.expectEq(1, 2, "a") or t.expectEq(3, 4, "b"))
    def e1 = t.assertThrows(fn io (): void -> (throw exception("boom")), "boom")
    def e2 = t.assertThrows(fn io (): void -> (throw exception("any")))
    t.assertContains(string(e1) + string(e2), "boom")
))
assert(not rep.ok and rep.suites.get(0).tests.get(0).failures.size() == 2)
```

## AssertThrows failure when missing or mismatched

```babble
assert(failKind(fn io (t: mut C): void -> (t.assertThrows(fn io (): void -> ()))) == FK.ASSERT_THROWS)
assert(failKind(fn io (t: mut C): void -> (
    t.assertThrows(fn io (): void -> (throw exception("x")), "nope")
)) == FK.ASSERT_THROWS)
```

## Catching exception cannot mask recorded failure

```babble
def rep = run1(fn (t: mut C): void -> (
    try (t.assertEq(1, 2, "fail")) catch _: exception (
        # intentionally swallowed
    )
))
assert(not rep.ok and rep.summary.failed == 1 and rep.summary.assertionsFailed == 1)
```

## Failure formatting covers scalars, null, and fallback

```babble
def rep = run1(fn (t: mut C): void -> (
    t.expectEq of any? (null, "hi")
    t.expectEq of any? (true, false)
    t.expectEq of any? (byte(5), short(6))
    t.expectEq of any? ('a', list(1))
))
def fs = rep.suites.get(0).tests.get(0).failures
assert(fs.get(0).expected == "null" and fs.get(1).actual == "false" and fs.get(3).actual == "<value>")
```

## DiffStrings single-line and asymmetric multiline

```babble
assert(test.diffStrings("a", "b") == "- a\n+ b")
def d2 = test.diffStrings("same\nold\nextra", "same\nnew")
assert(d2.indexOf("  same\n") >= 0 and d2.indexOf("- old\n") >= 0 and d2.indexOf("+ new\n") >= 0)
assert(d2.indexOf("- extra\n") >= 0 and test.diffStrings("a\nb", "a\nb\nc").indexOf("+ c\n") >= 0)
```

## DiffStrings truncates after 40 lines

```babble
var a = ""; var b = ""; var i = 0
while i < 45 do (a += "a" + i + "\n"; b += "b" + i + "\n"; i += 1)
assert(test.diffStrings(a, b).indexOf("truncated") >= 0)
```

## Context logs and rng seed tagging

```babble
def rep = run1(fn io (t: mut C): void -> (
    t.log("s1")
    def r = t.rng(123L)
    t.assertTrue(t.hasUsedSeed() and t.usedSeed() == 123L and r.seed() == 123L)
    t.expectTrue(false, "seeded")
))
def tr = rep.suites.get(0).tests.get(0)
assert(tr.logs.size() == 1 and tr.failures.get(0).message.indexOf("[seed=123]") >= 0)
```

## Context cleanups run LIFO and record cleanup errors

```babble
def ev: mut list of string = list()
def rep = run1(fn io (t: mut C): void -> (
    t.cleanup(fn io (): void -> (ev.add("c1"); throw exception("ce")))
    t.cleanup(fn io (): void -> (ev.add("c2")))
))
assert(not rep.ok and ev.get(0) == "c2" and ev.get(1) == "c1")
assert(rep.suites.get(0).tests.get(0).failures.get(0).kind == FK.ERROR)
```

## Context subtests pass, skip, and propagate failures

```babble
def rep = run1(fn io (t: mut C): void -> (
    t.run("ok", fn io (u: mut C): void -> (u.assertEq(2, 1 + 1)))
    t.run("sk", fn io (u: mut C): void -> (u.skip("not now")))
    t.run("bad", fn io (u: mut C): void -> (u.assertEq(1, 2, "sub-fail")))
))
def tr = rep.suites.get(0).tests.get(0)
assert(not rep.ok and tr.assertionsPassed == 1 and tr.failures.size() == 1)
```

## Context custom SubtestHook and default derived seed

```babble
def seen: mut list of string = list()
def Hook = class () implements test.SubtestHook (
    def runSubtest = fn mut io (n: string, b: fn io (sub: mut C): void): void -> (
        seen.add(n); b(test.Context(n))
    )
)
def ctx = test.Context("r", 0L, Hook())
ctx.run("c", fn io (u: mut C): void -> (u.assertTrue(true)))
assert(seen.get(0) == "c" and ctx.rng().seed() != 0L)
```

## FailureKind enum values and valueOf round-trip

```babble
for k in FK.values() do (
    assert(FK.valueOf(k.name) == k)
)
assert(FK.valueOf("NO_SUCH") == null)
```

## Failure formatting covers numeric and float scalars

```babble
def rep = run1(fn (t: mut C): void -> (
    t.expectEq of any? (1, 2L)
    t.expectEq of any? (1.5, 2.5f)
    t.expectNearFloat(1.0f, 1.0f)
    t.expectNearFloat(1.0f, 2.0f, 0.01f, "nf", 0.0f)
    t.assertNearFloat(1.0f, 1.0f, 0.01f, "ok", 0.01f)
))
assert(not rep.ok and rep.suites.get(0).tests.get(0).failures.size() == 3)
```

## Explicit message parameters across assertions

```babble
def rep = run1(fn io (t: mut C): void -> (
    t.assertTrue(true, "m"); t.assertFalse(false, "m")
    t.assertSame(1, 1, "m"); t.assertNotSame(1, 2, "m")
    t.assertNull(null, "m"); t.assertNotNull(1, "m")
    t.assertContains("ab", "a", "m"); t.assertSize(1, 1, "m")
    t.assertNear(1.0, 1.0, 0.1, "m", 0.0)
    t.assertThrows(fn io (): void -> (throw exception("x")), "x", "m")
))
assert(rep.ok)
```

## Default message parameters on array and fail paths

```babble
def rep = run1(fn (t: mut C): void -> (
    def bs = (array of byte).of(byte(1)); def ia = (array of int).of(1); def ss = (array of string).of("a")
    t.assertBytesEq(bs, bs, "m"); t.assertIntsEq(ia, ia, "m"); t.assertArrayEq(ss, ss, "m")
    t.expectTrue(false); t.expectFalse(true); t.expectNotEq(1, 1)
    t.fail()
))
assert(not rep.ok and rep.suites.get(0).tests.get(0).failures.size() == 4)
```

## Negative near values, equal byte diff, and default skip

```babble
def rep = run1(fn (t: mut C): void -> (
    t.assertNear(-10.0, -10.001, 0.01)
    t.assertNear(-2.0, -2.001, 0.01, relEps: 0.0001)
    def b = (array of byte).of(byte(1))
    t.assertTrue(test.diffBytes(b, b).indexOf("first mismatch") < 0)
    t.recordFailure(FK.FAIL, "raw")
    t.skip()
))
assert(not rep.ok and rep.suites.get(0).tests.get(0).skipReason == "")
```
