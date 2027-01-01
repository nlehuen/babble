# Axiom nullability (`class notnull`, `T!`) and inferred effects (`fn ...`)

References: `BIP030` (`class notnull`, universal `T!`, enforced `!`/`?` in Java axioms, `fn ...: T!`, return-only axioms, specificity, override contracts, diagnostics).

```skip
interpreter-lean: expects a front-end error; stuck: No such name: java; unsupported: 'axiom'; unsupported: 'type'; unsupported: 'as'; u...
```

## Universal `T!` equals `T` and strips null from nullable types and aliases

```babble
def Maybe = type string?
def a: string! = "hi"
def b: string = a
def c: (string?)! = a
def d: Maybe! = a
def f = fn (x: int!): string! -> ("" + x)
assert(b == "hi" and c == "hi" and d == "hi" and f(7) == "7")
```

## Casts `as string!`, `(x as string?)!`, and `is string!` narrowing

```babble
def v: any? = "ok"
def s1: string = v as string!
def s2: string = (v as string?)!
def s3: string = if v is string! then (v) else ("no")
assert(s1 == "ok" and s2 == "ok" and s3 == "ok")
```

## Cannot make null or void non-nullable with `!`

```babble
# skip babblebabble: reports a different diagnostic
def x: (null)! = null
```

```diagnostic
error[E0212]: Cannot make null non-nullable: null
  --> <input>:1:8
   |
 1 | def x: (null)! = null
   |        ^^^^^^^
```

## Cannot make void non-nullable with `!`

```babble
# skip babblebabble: accepts an invalid program
def x: void! = null
```

<!-- # QUESTIONABLE: void! reports 'Cannot make null non-nullable: null' instead of naming void -->

```diagnostic
error[E0212]: Cannot make null non-nullable: null
  --> <input>:1:8
   |
 1 | def x: void! = null
   |        ^^^^^
```

## Migrated `StringWriter.getBuffer` in `fn nothrow`

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.io.StringWriter
def sameBuf = fn nothrow (sw: java.io.StringWriter!): bool -> (
    def b1: java.lang.StringBuffer = sw.getBuffer()
    def b2: java.lang.StringBuffer = sw.getBuffer()
    same(b1, b2)
)
assert(sameBuf(java.io.StringWriter()))
```

## Migrated `Runtime.getRuntime` and `Thread.getName` in `fn nothrow`

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.lang.Runtime.availableProcessors
def rt = fn nothrow (): mut shared java.lang.Runtime! -> (java.lang.Runtime.getRuntime())
def tn = fn nothrow (t: java.lang.Thread!): string! -> (t.getName())
assert(rt().availableProcessors() > 0)
assert(tn(java.lang.Thread.currentThread()).length() > 0)
```

## Migrated `Optional.ofNullable` and `orElse` in `fn nothrow`

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.util.Optional.ofNullable
def pick = fn nothrow (s: string?): string? -> (
    def o: java.util.Optional of string? = java.util.Optional.ofNullable(s)
    o.orElse("def")
)
assert(pick(null) == "def" and pick("v") == "v")
```

## Migrated `Optional.of`, `get`, and `orElseThrow` in `pure` with `T!`

```babble
# skip babblebabble: uses Java classes
# skip compiler-wasm-o0: not portable: java.util.Optional.ofNullable
# skip compiler-wasm-o1, compiler-wasm-o2: not portable: java.util.Optional.orElseThrow
def unwrap = fn (o: java.util.Optional of string?): string! -> (o.get())
def make = fn (): string! -> (java.util.Optional.of("ok").orElseThrow())
assert(make() == "ok" and unwrap(java.util.Optional.ofNullable("x")) == "x")
```

## `Optional.of` rejects nullable argument via `T!` parameter

```babble
# skip babblebabble: uses Java classes
def s: string? = "maybe"
java.util.Optional.of(s)
```

```diagnostic
error[E0201]: Type error: expected string, got string?
  --> <input>:2:23
   |
 2 | java.util.Optional.of(s)
   |                       ^
```

## Migrated `Collections` and `Arrays.asList` in `pure` functions

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.*
def work = fn (): int -> (
    def C = java.util.Collections
    def e: list of string = C.emptyList()
    def s = C.singletonList("a")
    def r: java.util.Comparator of string = C.reverseOrder()
    def a = java.util.Arrays.asList(array.of("x", "y"))
    e.size() + s.size() + a.size() + (if same(r, r) then (1) else (0))
)
assert(work() == 4)
```

## Frame-local `StringTokenizer.nextToken` in `pure`

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.util.StringTokenizer
def countToks = fn (csv: string!): int -> (
    def st = java.util.StringTokenizer(csv, ",")
    var n = 0
    while st.hasMoreTokens() do (
        def t: string = st.nextToken()
        n += t.length()
    )
    n
)
assert(countToks("a,bb,ccc") == 6)
```

## Concrete `TreeMap` `NavigableMap` reads in `pure`

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.util.TreeMap
def floorVal = fn (k: int): string! -> (
    def m: mut java.util.TreeMap of (int, string) = java.util.TreeMap()
    m.put(10, "ten")
    def e = m.floorEntry(k)
    if e != null then (e.getValue()) else ("none")
)
assert(floorVal(15) == "ten" and floorVal(1) == "none")
```

## Local `class notnull` with member `: string?` override

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.io.File
axiom java.io.File: class notnull (
    def getParent: fn ...: string?
)
def f = java.io.File("onlyname")
def name: string = f.getName()
def parent: string? = f.getParent()
assert(name == "onlyname" and parent == null)
```

## Tier-1 local `fn ...: T!` falls through to tier-6 curated and tier-7 bytecode

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.io.StringWriter
axiom java.lang.String.trim: fn ...: string!
axiom java.io.StringWriter.getBuffer: fn ...: java.lang.StringBuffer!
def clean = fn nothrow (s: string!): string! -> (s.trim())
def getBuf = fn nothrow (sw: mut shared java.io.StringWriter!): java.lang.StringBuffer! -> (sw.getBuffer())
def sw = java.io.StringWriter()
assert(clean("  hi  ") == "hi" and same(getBuf(sw), sw.getBuffer()))
```

## Specificity rank: full signature beats return-only beats wildcard

```babble
# skip babblebabble: uses Java classes
axiom java.lang.String: class notnull (
    def *: fn volatile
    def substring: fn ...: string?
    def substring: fn ... (beginIndex: int): string!
)
def tail: string = "hello".substring(1)
def mid: string? = "hello".substring(1, 4)
assert(tail == "ello" and mid == "ell")
```

## Override contract skips `inferredEffects` (`fn ...: any!`)

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.util.function.Supplier.get
axiom java.util.function.Supplier.get: fn ...: any!
var n = 0
def S = class () implements java.util.function.Supplier of string (
    def get = fn io (): string! -> (
        n += 1
        "v=" + n
    )
)
def s: mut shared java.util.function.Supplier of string = S()
assert(s.get() == "v=1")
```

## Return-only `fn: any!` without `...` enforces `pure` override contract

```babble
# skip babblebabble: uses Java classes
axiom java.util.function.Supplier.get: fn: any!
var n = 0
def S = class () implements java.util.function.Supplier of string (
    def get = fn io (): string! -> (
        n += 1
        "v=" + n
    )
)
```

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx -->

```diagnostic
error[E0501]: Function get violates pure guarantee of axiom java.util.function.Supplier.get
  --> <input>:4:15
   |
 4 | |     def get = fn io (): string! -> (
 5 | |         n += 1
 6 | |         "v=" + n
 7 | |     )
   | |^
   |
   = note: axiom java.util.function.Supplier.get is trusted, not verified: callers rely on it for every implementation
```

## Error: `class nullmarked` removed

```babble
# skip babblebabble: uses Java classes
axiom java.io.File: class nullmarked ()
```

```diagnostic
error[E0501]: Unknown axiom class modifier: nullmarked
  --> <input>:1:1
   |
 1 | axiom java.io.File: class nullmarked ()
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: unmarked concrete return reference type in Java axiom

```babble
# skip babblebabble: uses Java classes
axiom java.io.File.getName: fn ...: string
```

```diagnostic
error[E0501]: Reference type in axiom must specify nullability with ! or ?: string
  --> <input>:1:37
   |
 1 | axiom java.io.File.getName: fn ...: string
   |                                     ^^^^^^
```

## Error: unmarked parameter reference type in Java axiom

```babble
# skip babblebabble: uses Java classes
axiom java.lang.String.valueOf: fn (obj: any): string!
```

```diagnostic
error[E0501]: Reference type in axiom must specify nullability with ! or ?: any
  --> <input>:1:42
   |
 1 | axiom java.lang.String.valueOf: fn (obj: any): string!
   |                                          ^^^
```

## Error: unmarked nested generic type argument in Java axiom

```babble
# skip babblebabble: uses Java classes
axiom java.lang.System.getenv: fn io (): java.util.Map! of (string, string!)
```

```diagnostic
error[E0501]: Reference type in axiom must specify nullability with ! or ?: string
  --> <input>:1:61
   |
 1 | axiom java.lang.System.getenv: fn io (): java.util.Map! of (string, string!)
   |                                                             ^^^^^^
```

## Error: unmarked array element reference type in Java axiom

```babble
# skip babblebabble: uses Java classes
axiom java.util.Arrays.toString: fn ... (a: array! of any): string!
```

```diagnostic
error[E0501]: Reference type in axiom must specify nullability with ! or ?: any
  --> <input>:1:55
   |
 1 | axiom java.util.Arrays.toString: fn ... (a: array! of any): string!
   |                                                       ^^^
```

## Error: unmarked array itself in Java axiom

```babble
# skip babblebabble: uses Java classes
axiom java.util.Arrays.toString: fn ... (a: array of int): string!
```

```diagnostic
error[E0501]: Reference type in axiom must specify nullability with ! or ?: array
  --> <input>:1:45
   |
 1 | axiom java.util.Arrays.toString: fn ... (a: array of int): string!
   |                                             ^^^^^^^^^^^^
```

## Error: primitive type does not take `!` in Java axiom

```babble
# skip babblebabble: uses Java classes
axiom java.lang.Math.abs: fn nothrow (a: int!): int
```

```diagnostic
error[E0501]: Primitive type does not take ! in axiom: int!
  --> <input>:1:42
   |
 1 | axiom java.lang.Math.abs: fn nothrow (a: int!): int
   |                                          ^^^^
```

## Error: `...` cannot be combined with explicit effect words

```babble
# skip babblebabble: uses Java classes
axiom java.lang.String.trim: fn ... nothrow (): string!
```

```diagnostic
error[E0501]: ... cannot be combined with effect modifiers in axiom: java.lang.String.trim
  --> <input>:1:30
   |
 1 | axiom java.lang.String.trim: fn ... nothrow (): string!
   |                              ^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: `...` cannot be combined with parameter effect modifiers

```babble
# skip babblebabble: uses Java classes
axiom java.util.List.add: fn ... (e: shared any!): bool
```

```diagnostic
error[E0501]: ... cannot be combined with effect modifiers in axiom: java.util.List.add
  --> <input>:1:27
   |
 1 | axiom java.util.List.add: fn ... (e: shared any!): bool
   |                           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: `...` requires a signature or return type

```babble
# skip babblebabble: uses Java classes
axiom java.lang.String.trim: fn ...
```

```diagnostic
error[E0501]: ... requires a signature or return type in axiom: java.lang.String.trim
  --> <input>:1:30
   |
 1 | axiom java.lang.String.trim: fn ...
   |                              ^^^^^^
```

## Error: `...` is only valid on Java axioms

```babble
# skip babblebabble: accepts an invalid program
axiom myHostFn: fn ... (x: int): int
```

```diagnostic
error[E0501]: ... is only valid on Java axioms: myHostFn
  --> <input>:1:20
   |
 1 | axiom myHostFn: fn ... (x: int): int
   |                    ^^^
```

## Error: constructor axiom `new` cannot declare a return type

```babble
# skip babblebabble: uses Java classes
axiom java.lang.StringBuilder: class static (
    def new: fn ...: java.lang.StringBuilder!
)
```

```diagnostic
error[E0501]: Constructor axiom new cannot declare a return type: java.lang.StringBuilder
  --> <input>:2:14
   |
 2 |     def new: fn ...: java.lang.StringBuilder!
   |              ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```
