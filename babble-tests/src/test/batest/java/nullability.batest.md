# Java nullability alignment: unannotated returns, JDK java.base axioms, @NotNull, and boundary checks

References: BIP011 (§6.1-6.4, BIP011-D6..D7), BIP019 (curated java.base nullability axioms)

```babble
# babble preamble
def Demo = import("org.babblelang.tests").JavaClassDemo
```

```skip
babblebabble: uses Java classes; uses Babble's own Java classes
interpreter-lean: expects a front-end error; stuck: No such name: import; unsupported: non-null assertion '!'
```

## Unannotated Java returns are T?; System.getProperty 2-arg overload is non-null via axioms

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def maybeInt: int? = Demo.boxedInt(false)
def maybeOk: int? = Demo.boxedInt(true)
def mustInt: int = maybeOk!
def prop: string? = java.lang.System.getProperty("babble.nonexistent.p3.key")
def defProp: string = java.lang.System.getProperty("babble.nonexistent.p3.key", "fallback")
assert(maybeInt == null and mustInt == 42 and prop == null and defProp == "fallback")
```

## Error: Type error: expected int, got null

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
Demo.boxedInt(false)!
```

```error
Type error: expected int, got null
```

## Case 3

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def xs: mut java.util.List of string = java.util.ArrayList()
xs.add("alpha")
def first: string = xs.get(0)
def opt: java.util.Optional of string = java.util.Optional.of("ok")
def optVal: string = opt.get()
assert(first == "alpha" and first.startsWith("al") and optVal == "ok")
```

## Case 4

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def m: mut java.util.Map of (string, int) = java.util.HashMap()
m.put("a", 7)
def hit: int? = m.get("a")
def miss: int? = m.get("b")
def defaulted: int = m.getOrDefault("b", 99)
assert(hit == 7 and miss == null and defaulted == 99)
```

## Error: Type error: expected string, got string?

```babble
def s: string? = null
"hello".startsWith(s)
```

```diagnostic
error[E0201]: Type error: expected string, got string?
  --> <input>:3:20
   |
 3 | "hello".startsWith(s)
   |                    ^
```

## Error: Type error: expected string, got string? (2)

```babble
def s: string? = "a"
java.util.List.of(s)
```

```diagnostic
error[E0201]: Type error: expected string, got string?
  --> <input>:3:19
   |
 3 | java.util.List.of(s)
   |                   ^
```

## Defensive runtime check catches null element in raw-polluted List of int

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def xs: mut java.util.List of int = java.util.ArrayList()
def raw = xs as java.util.List
raw.add(null)
xs.get(0)
```

```error
Type error: expected int, got null
```

## Defensive runtime check catches wrong element type in raw-polluted List of int

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def xs: mut java.util.List of int = java.util.ArrayList()
def raw = xs as java.util.List
raw.add("oops")
xs.get(0)
```

```error
Type error: expected int, got string
```

## A functional interface's type variables take their arguments' nullability

`java.util.function`'s type variables are parametric (JSpecify bounds them `T extends @Nullable Object`): a `Function of (string?, string?)` takes and returns a `string?`, so a lambda returning one fits and `apply(null)` is accepted.

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def f: mut shared java.util.function.Function of (string?, string?) = fn (a: string?): string? -> ( a )
def p: mut shared java.util.function.Predicate of (string?) = fn (a: string?): bool -> ( a == null )
def s: mut shared java.util.function.Supplier of (string?) = fn (): string? -> ( null )
assert(f.apply(null) == null and p.test(null) and s.get() == null)
```

## A nullable result of a functional interface must be checked

```babble
def f: mut shared java.util.function.Function of (string, string?) = fn (a: string): string? -> ( null )
def s: string = f.apply("x")
```

```diagnostic
error[E0201]: Type error: expected string, got string?
  --> <input>:3:17
   |
 3 | def s: string = f.apply("x")
   |        ------ expected type declared here
   |                 ^^^^^^^^^^^^
```

## A non-null type argument of a functional interface still rejects null

```babble
def f: java.util.function.Function of (string, string) = fn (a: string): string -> ( a )
f.apply(null)
```

```diagnostic
error[E0221]: No applicable overload of java.util.function.Function.apply for (null)
  --> <input>:3:1
   |
 3 | f.apply(null)
   | ^^^^^^^^^^^^^
```
