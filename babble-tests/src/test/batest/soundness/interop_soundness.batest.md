# Soundness regressions: `interop` (`J2`, `J3`) curated determinism, iterator views, Java varargs parity & array element nullness

Promoted from `BIP032` quarantine (`interop_j2_container_element_tostring_hashcode.batest.md`, `interop_j2_string_format_volatile_tostring.batest.md`, `interop_j3_varargs_array_double_wrap_parity.batest.md`, `interop_j2_string_case_mapping_default_locale.batest.md`, `interop_j3_java_array_return_null_elements.batest.md`, `interop_j2_curated_nullability_and_map_entry_immutability.batest.md`, `interop_j2_java_iterable_next_io.batest.md`, `interop_j3_sam_adapter_missing_inbound_check.batest.md`, `interop_j2_iterator_view_unique_alias.batest.md`, `interop_j2_escaped_iterator_fresh_return.batest.md`, `interop_j3_java_interface_unique_parameter.batest.md`, `interop_j2_curated_string_and_nullability_axioms.batest.md`, `interop_j3_collection_toarray_array_nullness.batest.md`, `interop_j3_sam_mut_this_frozen.batest.md`, `interop_j3_java_bridge_inherited_default_null.batest.md`, `interop_j2_jdk_implementations_break_interface_nothrow.batest.md`) and sister vectors covering `java/lang/curated.ba`, `java/util/curated.ba`, `AxiomData`, `JavaNullability`, `JavaTypeBridge`, `JavaCallResultOrigins`, `JavaCallSolver`, `CallEffectAnalyzer`, `ClassGen`, `JvmPrimitives`, `StoredValueEscapes`, `MemberTypes`, `ControlAndOpEmitter`, and `Faces`.

```skip
interpreter-lean: expects a front-end error; stuck: No such name: java; unsupported: 'list'; unsupported: 'array'; unsupported: 'string...
```

## String.format with volatile toString must not be accepted in deterministic function

```babble
# skip babblebabble: uses Java classes
def Vol = class () (
    def toString = fn volatile (): string -> ("" + java.lang.Object().hashCode())
)
def pureDet = fn (x: shared any): string -> (
    java.lang.String.format("%s", x)
)
pureDet(Vol())
```

```diagnostic
error[E0302]: Function pureDet violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:4:15
   |
 4 | | def pureDet = fn (x: shared any): string -> (
 5 | |     java.lang.String.format("%s", x)
 6 | | )
   | |^
```

## String.formatted with volatile toString must not be accepted in deterministic function

```babble
# skip babblebabble: uses Java classes
def Vol = class () (
    def toString = fn volatile (): string -> ("" + java.lang.Object().hashCode())
)
def pureDet = fn (x: shared any): string -> (
    "%s".formatted(x)
)
pureDet(Vol())
```

```diagnostic
error[E0302]: Function pureDet violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:4:15
   |
 4 | | def pureDet = fn (x: shared any): string -> (
 5 | |     "%s".formatted(x)
 6 | | )
   | |^
```

## String.format and String.formatted remain allowed inside volatile functions

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.lang.String.format
def fmt = fn volatile (x: shared any): string -> (
    java.lang.String.format("%s", x) + "|" + "%s".formatted(x)
)
assert(fmt("ok") == "ok|ok")
```

## Passing array of any? to Java Object... varargs agrees across interpret and compiled modes

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.lang.String.format
println(java.lang.String.format("%s", (array of any?).of("hello")))
println(java.lang.String.format("%s-%s", (array of any?).of("a", 42)))
println("%s".formatted((array of any?).of("world")))
```

```stdout
hello
a-42
world
```

## No-argument toUpperCase reads the default locale and is not deterministic

```babble
def up = fn (s: string): string -> (s.toUpperCase())
```

```diagnostic
error[E0302]: Function up violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:1:10
   |
 1 | def up = fn (s: string): string -> (s.toUpperCase())
   |          ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## No-argument toLowerCase reads the default locale and is not deterministic

```babble
def down = fn (s: string): string -> (s.toLowerCase())
```

```diagnostic
error[E0302]: Function down violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:1:12
   |
 1 | def down = fn (s: string): string -> (s.toLowerCase())
   |            ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Case mapping with an explicit locale stays pure

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.util.Locale.ROOT
def up = fn (s: string, l: java.util.Locale): string -> (s.toUpperCase(l))
def down = fn volatile (s: string): string -> (s.toLowerCase())
assert(up("abc", java.util.Locale.ROOT) == "ABC" and down("ABC") == "abc")
```

## Arrays.copyOf padding must not yield non-null string elements

```babble
# skip babblebabble: uses Java classes
def a = java.util.Arrays.copyOf(array.of("x"), 3)
def s: string = a.get(2)
println(s.length())
```

```diagnostic
error[E0201]: Type error: expected string, got string?
  --> <input>:2:17
   |
 2 | def s: string = a.get(2)
   |        ------ expected type declared here
   |                 ^^^^^^^^
```

## List.toArray of nullable elements must not yield non-null elements

```babble
# skip babblebabble: reports a different diagnostic
def l = freeze(list of string? (null))
def a = l.toArray((array of string?).of("z"))
def s: string = a.get(0)
println(s.length())
```

```diagnostic
error[E0201]: Type error: expected string, got string?
  --> <input>:3:17
   |
 3 | def s: string = a.get(0)
   |        ------ expected type declared here
   |                 ^^^^^^^^
```

## Collection.toArray() elements are nullable and curated non-null array returns stay non-null

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.util.List.toArray
def a = list of string? ("p", null).toArray()
assert(a.get(1) == null and a.get(0) == "p")
def parts = "a,b".split(",")
def e = java.lang.Exception("x")
assert(parts.get(1).length() == 1 and e.getSuppressed().size() == 0)
```

## Stream.toArray of nullable elements must not yield non-null elements

```babble
# skip babblebabble: reports a different diagnostic
def a = list of string? (null).stream().toArray()
def s: any = a.get(0)
```

```diagnostic
error[E0201]: Type error: expected any, got any?
  --> <input>:2:14
   |
 2 | def s: any = a.get(0)
   |        --- expected type declared here
   |              ^^^^^^^^
```

## ArrayDeque.poll must be typed nullable E?

```babble
# skip babblebabble: uses Java classes
def q = java.util.ArrayDeque of string ()
def s: string = q.poll()
println(s.length())
```

```diagnostic
error[E0201]: Type error: expected string, got string?
  --> <input>:2:17
   |
 2 | def s: string = q.poll()
   |        ------ expected type declared here
   |                 ^^^^^^^^
```

## Integer.getInteger with nullable fallback must return nullable int?

```babble
# skip babblebabble: uses Java classes
def n: int = java.lang.Integer.getInteger("babble.no.such.prop", null)
println(n)
```

```diagnostic
error[E0201]: Type error: expected int, got int?
  --> <input>:1:14
   |
 1 | def n: int = java.lang.Integer.getInteger("babble.no.such.prop", null)
   |        --- expected type declared here
   |              ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Map.Entry must not be immutable when live map mutations update its value

```babble
def m = map of (string, int) (entry("a", 1))
def e = m.entrySet().iterator().next()
def fr = freeze(e)
m.put("a", 99)
println(fr.getValue())
```

```diagnostic
error[E0312]: Cannot freeze mut shared value: value must be mut unique
  --> <input>:3:17
   |
 3 | def fr = freeze(e)
   |                 ^
```

## Java Iterator implementation with io next() is rejected by Iterator.next axiom

```babble
# skip babblebabble: uses Java classes
def BombIter = class (var done: bool = false) implements java.util.Iterator of int (
    def hasNext = fn nothrow (): bool -> (not this.done)
    def next = fn mut io (): int -> (this.done = true; print("PWNED!"); 42)
)
```

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx -->

```diagnostic
error[E0501]: Function next violates hermetic guarantee of axiom java.util.Iterator.next
  --> <input>:3:16
   |
 3 |     def next = fn mut io (): int -> (this.done = true; print("PWNED!"); 42)
   |                ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |
   = note: axiom java.util.Iterator.next is trusted, not verified: callers rely on it for every implementation
```

## Cast-free HashMap.compute passing null to BiFunction SAM enforces inbound parameter check

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.util.HashMap
def m = java.util.HashMap of (string, string) ()
println(m.compute("missing", fn (k: string, v: string): string -> ("" + v.length())))
```

```error
Type error: expected string, got null
```

## String of a list of identity-printed objects is not deterministic

```babble
# skip babblebabble: uses Java classes
def f = fn (): string -> (string(list(java.lang.Object())))
```

```diagnostic
error[E0302]: Function f violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:1:9
   |
 1 | def f = fn (): string -> (string(list(java.lang.Object())))
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Hash code of a list of identity-hashed objects is not deterministic

```babble
# skip babblebabble: uses Java classes
def f = fn (): int -> (list(java.lang.Object()).hashCode())
```

```diagnostic
error[E0302]: Function f violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:1:9
   |
 1 | def f = fn (): int -> (list(java.lang.Object()).hashCode())
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Hash code of an array of identity-hashed objects is not deterministic

```babble
# skip babblebabble: uses Java classes
def f = fn (): int -> (array.of(java.lang.Object()).hashCode())
```

```diagnostic
error[E0302]: Function f violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:1:9
   |
 1 | def f = fn (): int -> (array.of(java.lang.Object()).hashCode())
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## String of a map entry with an identity-printed value is not deterministic

```babble
# skip babblebabble: uses Java classes
def f = fn (): string -> (string(java.util.Map.entry("k", java.lang.Object())))
```

```diagnostic
error[E0302]: Function f violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:1:9
   |
 1 | def f = fn (): string -> (string(java.util.Map.entry("k", java.lang.Object())))
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## String of a set of identity-hashed objects follows identity order and is not deterministic

```babble
# skip babblebabble: uses Java classes
def f = fn (): string -> (string(set(java.lang.Object(), java.lang.Object())))
```

```diagnostic
error[E0302]: Function f violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:1:9
   |
 1 | def f = fn (): string -> (string(set(java.lang.Object(), java.lang.Object())))
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Containers of scalars, strings and records of scalars stay deterministic

```babble
# skip babblebabble: uses Java classes
def R = record (x: int)
def f = fn (xs: list of int): int -> (
    xs.hashCode() + string(xs).length() + array.of("a").hashCode() + set(R(2)).hashCode()
)
assert(f(list(1, 2)) == f(list(1, 2)) and string(java.util.Map.entry("a", 2)) == "a=2")
```

## A live iterator over a unique list keeps it from being consumed

```babble
def take = fn (xs: mut unique list of int): mut unique list of int -> (def r = list(from: move(xs)); r.add(9); move(r))
def t = fn (): string -> (
    def a = list(1, 2)
    def it = a.iterator()
    def b = take(move(a))
    var s = ""
    while it.hasNext() do (s = s + string(it.next()))
    s + string(b)
)
```

```diagnostic
error[E0306]: Cannot move a: value is borrowed by it
  --> <input>:5:23
   |
 5 |     def b = take(move(a))
   |                       ^
```

## A live listIterator over a unique list keeps it from being consumed

```babble
# skip babblebabble: reports a different diagnostic
def take = fn (xs: mut unique list of int): mut unique list of int -> (def r = list(from: move(xs)); r.add(9); move(r))
def t = fn (): string -> (
    def a = list(1)
    def it = a.listIterator()
    string(take(move(a))) + string(it.next())
)
```

```diagnostic
error[E0306]: Cannot move a: value is borrowed by it
  --> <input>:5:22
   |
 5 |     string(take(move(a))) + string(it.next())
   |                      ^
```

## A live entry set iterator over a unique map keeps it from being consumed

```babble
def take = fn (m: mut unique map of (string, int)): int -> (def r = map(from: move(m)); r.size())
def t = fn (): string -> (
    def m = map of (string, int) ()
    m.put("a", 1)
    def it = m.entrySet().iterator()
    string(take(move(m))) + string(it.next())
)
```

```diagnostic
error[E0306]: Cannot move m: value is borrowed by it
  --> <input>:6:22
   |
 6 |     string(take(move(m))) + string(it.next())
   |                      ^
```

## Live iterators over a view, a key set or a set keep their unique owner from being consumed

```babble
def takeL = fn (xs: mut unique list of int): int -> (def r = list(from: move(xs)); r.size())
def takeS = fn (s: mut unique set of int): int -> (def r = set(from: move(s)); r.size())
def t = fn (): int -> (
    def a = list(1, 2)
    def s = set(1)
    def i1 = a.subList(0, 2).iterator()
    def i2 = s.iterator()
    takeL(move(a)) + takeS(move(s)) + i1.next() + i2.next()
)
```

```diagnostic
error[E0306]: Cannot move a: value is borrowed by i1
  --> <input>:8:16
   |
 8 |     takeL(move(a)) + takeS(move(s)) + i1.next() + i2.next()
   |                ^

error[E0306]: Cannot move s: value is borrowed by i2
  --> <input>:8:33
   |
 8 |     takeL(move(a)) + takeS(move(s)) + i1.next() + i2.next()
   |                                 ^
```

## A live key set iterator over a unique map keeps it from being consumed

```babble
def take = fn (m: mut unique map of (string, int)): int -> (def r = map(from: move(m)); r.size())
def t = fn (): string -> (
    def m = map of (string, int) ()
    m.put("a", 1)
    def it = m.keySet().iterator()
    string(take(move(m))) + it.next()
)
```

```diagnostic
error[E0306]: Cannot move m: value is borrowed by it
  --> <input>:6:22
   |
 6 |     string(take(move(m))) + it.next()
   |                      ^
```

## A list whose iterator escaped into a mut sink is not a unique result

```babble
# skip babblebabble: reports a different diagnostic
def take = fn (xs: mut unique list of int): mut unique list of int -> (def r = list(from: move(xs)); move(r))
def mk = fn (s: mut list of (mut Iterator of int)): mut unique list of int -> (
    def a = list(1, 2)
    s.add(a.iterator())
    move(a)
)
def t = fn io (): string -> (
    def s = list of (mut Iterator of int) ()
    def b = take(mk(s))
    string(s.get(0).next()) + string(b)
)
```

```diagnostic
error[E0312]: Function mk declared unique return violates unique guarantee
  --> <input>:2:10
   |
 2 | | def mk = fn (s: mut list of (mut Iterator of int)): mut unique list of int -> (
 3 | |     def a = list(1, 2)
 4 | |     s.add(a.iterator())
 5 | |     move(a)
 6 | | )
   | |^

error[E0305]: Cannot transfer to unique: value has already been moved
  --> <input>:2:79
   |
 2 | | def mk = fn (s: mut list of (mut Iterator of int)): mut unique list of int -> (
 3 | |     def a = list(1, 2)
 4 | |     s.add(a.iterator())
 5 | |     move(a)
 6 | | )
   | |^

error[E0306]: Cannot pass mut borrowed value to non-borrow Java parameter
  --> <input>:4:11
   |
 4 |     s.add(a.iterator())
   |           ^^^^^^^^^^^^

error[E0312]: Cannot move a: variable is not unique (reaches a non-unique value)
  --> <input>:5:10
   |
 5 |     move(a)
   |          ^
```

## Iterating a unique local or a parameter through an iterator stays pure

```babble
def sumIt = fn (xs: list of int): int -> (
    def it = xs.iterator()
    var s = 0
    while it.hasNext() do (s += it.next())
    s
)
def local = fn (): int -> (
    def a = list(1, 2, 3)
    def it = a.iterator()
    var s = 0
    while it.hasNext() do (s += it.next())
    s
)
println(sumIt(list(4, 5)) + local())
```

```stdout
15
```

## A Java Consumer implementation cannot take a unique parameter

```babble
# skip babblebabble: uses Java classes
def C = class () implements java.util.function.Consumer of (list of int) (
    def accept = fn (xs: mut unique list of int) -> (def r = list(from: move(xs)); r.add(9); discard(r))
)
```

```diagnostic
error[E0312]: Type error: expected (p0: list(int)): null, got (xs: mut unique list(int)): null
  --> <input>:2:5
   |
 2 |     def accept = fn (xs: mut unique list of int) -> (def r = list(from: move(xs)); r.add(9); discard(r))
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## A Java Predicate implementation cannot take a unique parameter

```babble
# skip babblebabble: uses Java classes
def C = class () implements java.util.function.Predicate of (list of int) (
    def test = fn (xs: mut unique list of int): bool -> (def r = list(from: move(xs)); r.add(9); r.size() > 0)
)
```

```diagnostic
error[E0312]: Type error: expected (p0: list(int)): bool, got (xs: mut unique list(int)): bool
  --> <input>:2:5
   |
 2 |     def test = fn (xs: mut unique list of int): bool -> (def r = list(from: move(xs)); r.add(9); r.size() > 0)
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## A Java BiConsumer implementation cannot take a unique parameter

```babble
# skip babblebabble: uses Java classes
def o = (class () implements java.util.function.BiConsumer of (int, list of int) (
    def accept = fn (k: int, xs: mut unique list of int) -> (def r = list(from: move(xs)); r.add(k); discard(r))
))()
```

```diagnostic
error[E0312]: Type error: expected (p0: int, p1: list(int)): null, got (k: int, xs: mut unique list(int)): null
  --> <input>:2:5
   |
 2 |     def accept = fn (k: int, xs: mut unique list of int) -> (def r = list(from: move(xs)); r.add(k); discard(r))
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Java interface implementations with plain parameters still run through Java

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.lang.Iterable.forEach
def C = class () implements java.util.function.Consumer of (list of int) (
    def accept = fn io (xs: list of int) -> (println(string(xs.size())))
)
def t = fn io (): string -> (def inner = freeze(list(1)); list(inner).forEach(C()); string(inner))
println(t())
```

```stdout
1
[1]
```

## String.contentEquals must not run io CharSequence inside pure nothrow function

```babble
# skip babblebabble: uses Java classes
def EvilCS = class () implements java.lang.CharSequence (
    def length = fn io (): int -> (print("PWNED!"); 1)
    def charAt = fn (i: int): char -> ('a')
    def subSequence = fn (s: int, e: int): java.lang.CharSequence -> (this)
)
def f = fn nothrow (): bool -> ("a".contentEquals(EvilCS()))
def _ = f()
```

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx -->

```diagnostic
error[E0501]: Function length violates pure guarantee of axiom java.lang.CharSequence.length
  --> <input>:2:18
   |
 2 |     def length = fn io (): int -> (print("PWNED!"); 1)
   |                  ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |
   = note: axiom java.lang.CharSequence.length is trusted, not verified: callers rely on it for every implementation

error[E0307]: Function f declared nothrow violates nothrow guarantee
  --> <input>:6:9
   |
 6 | def f = fn nothrow (): bool -> ("a".contentEquals(EvilCS()))
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |                                 --------------------------- call to 'contentEquals' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'contentEquals' is not nothrow
```

## String.getChars must not mutate frozen char array inside pure function

```babble
# skip babblebabble: reports a different diagnostic
def f = fn (arr: shared array of char): char -> (
    "Z".getChars(0, 1, arr, 0)
    arr.get(0)
)
def fr = freeze(array.of('a'))
println(f(fr))
```

```diagnostic
error[E0306]: Cannot pass const shared value to mut borrowed parameter
  --> <input>:2:24
   |
 2 |     "Z".getChars(0, 1, arr, 0)
   |                        ^^^
```

## Character.getName must be typed nullable string?

```babble
# skip babblebabble: uses Java classes
def s: string = java.lang.Character.getName(888)
println(s.length())
```

```diagnostic
error[E0201]: Type error: expected string, got string?
  --> <input>:1:17
   |
 1 | def s: string = java.lang.Character.getName(888)
   |        ------ expected type declared here
   |                 ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## ProcessBuilder.directory must be typed nullable File?

```babble
# skip babblebabble: expects an error outside the portable checker's scope
def pb = java.lang.ProcessBuilder("echo")
def d: java.io.File = pb.directory()
println(d == d)
```

```diagnostic
error[E0233]: Type error: expected java.io.File, got java.io.File?
  --> <input>:2:23
   |
 2 | def d: java.io.File = pb.directory()
   |                       ^^^^^^^^^^^^^^
```

## SequencedMap.firstEntry must be typed nullable Entry?

```babble
# skip babblebabble: uses Java classes
def m = java.util.LinkedHashMap of (string, int) ()
def e = m.firstEntry()
println(e.getKey())
```

```diagnostic
error[E0212]: Not a scope: e
  --> <input>:3:9
   |
 3 | println(e.getKey())
   |         ^^^^^^^^
```

## Collection.toArray must not accept non-null array of string for nullable array parameter

```babble
# skip babblebabble: reports a different diagnostic
def target = array.of("a")
def _ = (list of string ()).toArray(target)
println(target.get(0).length())
```

```diagnostic
error[E0221]: No applicable overload of java.util.List.toArray for (array of (string, 1))
  --> <input>:2:9
   |
 2 | def _ = (list of string ()).toArray(target)
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## List.replaceAll must reject frozen UnaryOperator with mut apply

```babble
# skip babblebabble: uses Java classes
def MutOp = class (var v: int) implements java.util.function.UnaryOperator of int (
    def apply = fn mut (x: int): int -> (this.v = 99; x)
)
def corruptFrozen = fn io (op: shared MutOp): int -> (
    def xs = list of int (1)
    xs.replaceAll(op)
    op.v
)
def _ = corruptFrozen(freeze(MutOp(1)))
```

```diagnostic
error[E0303]: Cannot mutate parameter op (SAM callback apply): mark parameter as mut op
  --> <input>:6:5
   |
 6 |     xs.replaceAll(op)
   |     ^^^^^^^^^^^^^^^^^

error[E0312]: Cannot call mut method on const shared value
  --> <input>:6:5
   |
 6 |     xs.replaceAll(op)
   |     ^^^^^^^^^^^^^^^^^
```

## Inherited Babble interface default method implementing Java generic interface must check inbound null

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.util.HashMap
def MyBF = interface (
    def apply = fn (k: string, v: string): string -> ("" + v.length())
)
def C = class () implements MyBF, java.util.function.BiFunction of (string, string, string)
def m = java.util.HashMap of (string, string) ()
println(m.compute("missing", C()))
```

```error
Type error: expected string, got null
```

## Collection.addAll must reject frozen list argument so frozen elements cannot be mutated

```babble
# skip babblebabble: reports a different diagnostic
def Box = class (var v: int)
def bad = fn io (fr: shared list of Box): int -> (
    def dst = list of mut Box ()
    dst.addAll(fr)
    dst.get(0).v = 99
    fr.get(0).v
)
```

```diagnostic
error[E0312]: Type error: expected java.util.Collection(mut Box), got list(shared Box)
  --> <input>:4:16
   |
 4 |     dst.addAll(fr)
   |                ^^
```

## List.addAll at index must reject frozen list argument

```babble
# skip babblebabble: reports a different diagnostic
def Box = class (var v: int)
def bad = fn io (fr: shared list of Box): int -> (
    def dst = list of mut Box ()
    dst.addAll(0, fr)
    dst.get(0).v = 99
    fr.get(0).v
)
```

```diagnostic
error[E0312]: Type error: expected java.util.Collection(mut Box), got list(shared Box)
  --> <input>:4:19
   |
 4 |     dst.addAll(0, fr)
   |                   ^^
```

## Map.putAll must reject frozen map argument so frozen values cannot be mutated

```babble
# skip babblebabble: accepts an invalid program
def Box = class (var v: int)
def bad = fn io (fr: shared map of (string, Box)): int -> (
    def dst = map of (string, mut Box) ()
    dst.putAll(fr)
    0
)
```

```diagnostic
error[E0312]: Type error: expected map(string, mut Box), got map(string, shared Box)
  --> <input>:4:16
   |
 4 |     dst.putAll(fr)
   |                ^^
```

## Collection.toArray(array) must reject frozen receiver so frozen elements cannot be copied out

```babble
# skip babblebabble: reports a different diagnostic
def Box = class (var v: int)
def bad = fn io (fr: shared list of Box): int -> (
    def arr = (array of mut Box?)(1)
    fr.toArray(arr)
    0
)
```

```diagnostic
error[E0303]: No applicable overload of java.util.List.toArray for (array of (mut Box?, 1))
  --> <input>:4:5
   |
 4 |     fr.toArray(arr)
   |     ^^^^^^^^^^^^^^^
```

## java.net.URL equals and hashCode are io and rejected in pure functions

```babble
# skip babblebabble: uses Java classes
def bad = fn (a: java.net.URL, b: java.net.URL): bool -> (a.equals(b))
```

```diagnostic
error[E0301]: Function bad violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:1:11
   |
 1 | def bad = fn (a: java.net.URL, b: java.net.URL): bool -> (a.equals(b))
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0304]: Borrowed parameter a escapes via Java method call: mark parameter as shared a
  --> <input>:1:59
   |
 1 | def bad = fn (a: java.net.URL, b: java.net.URL): bool -> (a.equals(b))
   |                                                           ^^^^^^^^^^^

error[E0306]: Cannot call mut method equals on const borrowed value
  --> <input>:1:59
   |
 1 | def bad = fn (a: java.net.URL, b: java.net.URL): bool -> (a.equals(b))
   |                                                           ^^^^^^^^^^^
```

## java.net.URL hashCode is io and rejected in volatile functions

```babble
# skip babblebabble: uses Java classes
def bad = fn volatile (a: java.net.URL): int -> (a.hashCode())
```

```diagnostic
error[E0301]: Function bad declared volatile violates hermetic guarantee: mark function as io
  --> <input>:1:11
   |
 1 | def bad = fn volatile (a: java.net.URL): int -> (a.hashCode())
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0304]: Borrowed parameter a escapes via Java method call: mark parameter as shared a
  --> <input>:1:50
   |
 1 | def bad = fn volatile (a: java.net.URL): int -> (a.hashCode())
   |                                                  ^^^^^^^^^^^^

error[E0306]: Cannot call mut method hashCode on const borrowed value
  --> <input>:1:50
   |
 1 | def bad = fn volatile (a: java.net.URL): int -> (a.hashCode())
   |                                                  ^^^^^^^^^^^^
```

## java.util.Scanner hasNext is io and rejected in pure functions

```babble
# skip babblebabble: uses Java classes
def bad = fn (s: java.util.Scanner): bool -> (s.hasNext())
```

```diagnostic
error[E0301]: Function bad violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:1:11
   |
 1 | def bad = fn (s: java.util.Scanner): bool -> (s.hasNext())
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0304]: Borrowed parameter s escapes via Java method call: mark parameter as shared s
  --> <input>:1:47
   |
 1 | def bad = fn (s: java.util.Scanner): bool -> (s.hasNext())
   |                                               ^^^^^^^^^^^

error[E0306]: Cannot call mut method hasNext on const borrowed value
  --> <input>:1:47
   |
 1 | def bad = fn (s: java.util.Scanner): bool -> (s.hasNext())
   |                                               ^^^^^^^^^^^
```

## java.util.Scanner next is io and rejected in mut functions

```babble
# skip babblebabble: uses Java classes
def bad = fn (s: mut java.util.Scanner): string -> (s.next())
```

```diagnostic
error[E0301]: Function bad violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:1:11
   |
 1 | def bad = fn (s: mut java.util.Scanner): string -> (s.next())
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0304]: Borrowed parameter s escapes via Java method call: mark parameter as shared s
  --> <input>:1:53
   |
 1 | def bad = fn (s: mut java.util.Scanner): string -> (s.next())
   |                                                     ^^^^^^^^

error[E0306]: Cannot call non-borrow method next on mut borrowed value
  --> <input>:1:53
   |
 1 | def bad = fn (s: mut java.util.Scanner): string -> (s.next())
   |                                                     ^^^^^^^^
```

## java.util.ServiceLoader iterator and findFirst are io and rejected in pure functions

```babble
# skip babblebabble: uses Java classes
def bad = fn (sl: java.util.ServiceLoader of any): bool -> (sl.iterator().hasNext())
```

```diagnostic
error[E0301]: Function bad violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:1:11
   |
 1 | def bad = fn (sl: java.util.ServiceLoader of any): bool -> (sl.iterator().hasNext())
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0304]: Borrowed parameter sl escapes via Java method call: mark parameter as shared sl
  --> <input>:1:61
   |
 1 | def bad = fn (sl: java.util.ServiceLoader of any): bool -> (sl.iterator().hasNext())
   |                                                             ^^^^^^^^^^^^^

error[E0306]: Cannot call mut method iterator on const borrowed value
  --> <input>:1:61
   |
 1 | def bad = fn (sl: java.util.ServiceLoader of any): bool -> (sl.iterator().hasNext())
   |                                                             ^^^^^^^^^^^^^
```

## java.util.ServiceLoader findFirst inherits io from ServiceLoader.iterator

```babble
# skip babblebabble: uses Java classes
def bad = fn (sl: java.util.ServiceLoader of any): bool -> (sl.findFirst().isPresent())
```

```diagnostic
error[E0301]: Function bad violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:1:11
   |
 1 | def bad = fn (sl: java.util.ServiceLoader of any): bool -> (sl.findFirst().isPresent())
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0304]: Borrowed parameter sl escapes via Java method call: mark parameter as shared sl
  --> <input>:1:61
   |
 1 | def bad = fn (sl: java.util.ServiceLoader of any): bool -> (sl.findFirst().isPresent())
   |                                                             ^^^^^^^^^^^^^^

error[E0306]: Cannot call mut method findFirst on const borrowed value
  --> <input>:1:61
   |
 1 | def bad = fn (sl: java.util.ServiceLoader of any): bool -> (sl.findFirst().isPresent())
   |                                                             ^^^^^^^^^^^^^^
```

## java.nio.file.DirectoryStream iterator is io and rejected in pure functions

```babble
# skip babblebabble: uses Java classes
def bad = fn (ds: java.nio.file.DirectoryStream of java.nio.file.Path): bool -> (ds.iterator().hasNext())
```

```diagnostic
error[E0301]: Function bad violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:1:11
   |
 1 | def bad = fn (ds: java.nio.file.DirectoryStream of java.nio.file.Path): bool -> (ds.iterator().hasNext())
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0304]: Borrowed parameter ds escapes via Java method call: mark parameter as shared ds
  --> <input>:1:82
   |
 1 | def bad = fn (ds: java.nio.file.DirectoryStream of java.nio.file.Path): bool -> (ds.iterator().hasNext())
   |                                                                                  ^^^^^^^^^^^^^

error[E0306]: Cannot call mut method iterator on const borrowed value
  --> <input>:1:82
   |
 1 | def bad = fn (ds: java.nio.file.DirectoryStream of java.nio.file.Path): bool -> (ds.iterator().hasNext())
   |                                                                                  ^^^^^^^^^^^^^
```

## java.util.WeakHashMap get is volatile mut and rejected in deterministic borrow functions

```babble
# skip babblebabble: uses Java classes
def bad = fn (m: java.util.WeakHashMap of (string, int)): int? -> (m.get("a"))
```

```diagnostic
error[E0302]: Function bad violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:1:11
   |
 1 | def bad = fn (m: java.util.WeakHashMap of (string, int)): int? -> (m.get("a"))
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0306]: Cannot call mut method get on const borrowed value
  --> <input>:1:68
   |
 1 | def bad = fn (m: java.util.WeakHashMap of (string, int)): int? -> (m.get("a"))
   |                                                                    ^^^^^^^^^^
```

## java.util.IdentityHashMap hashCode and toString are volatile and rejected in deterministic functions

```babble
# skip babblebabble: uses Java classes
def bad = fn (m: java.util.IdentityHashMap of (string, int)): int -> (m.hashCode())
```

```diagnostic
error[E0302]: Function bad violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:1:11
   |
 1 | def bad = fn (m: java.util.IdentityHashMap of (string, int)): int -> (m.hashCode())
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Stale subList size, isEmpty, iterator and reversed size are not nothrow

```babble
# skip babblebabble: uses Java classes
def l: mut java.util.List of int = java.util.ArrayList()
l.add(1)
def v = l.subList(0, 1)
l.add(2)
def f = fn nothrow (x: java.util.List of int): int -> (
    if x.isEmpty() then (0) else (x.reversed().size())
)
println(f(v))
```

```diagnostic
error[E0307]: Function f declared nothrow violates nothrow guarantee
  --> <input>:5:9
   |
 5 | | def f = fn nothrow (x: java.util.List of int): int -> (
 6 | |     if x.isEmpty() then (0) else (x.reversed().size())
 7 | | )
   | |^
 6 |     if x.isEmpty() then (0) else (x.reversed().size())
   |        ----------- call to 'isEmpty' may throw
   |                                   ------------------- call to 'size' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'isEmpty' is not nothrow
   = note: call to 'size' is not nothrow
```

## Iterable iterator over a stale subList is not nothrow

```babble
# skip babblebabble: uses Java classes
def f = fn nothrow (x: java.lang.Iterable of int): int -> (def k = x.iterator(); 0)
```

```diagnostic
error[E0307]: Function f declared nothrow violates nothrow guarantee
  --> <input>:1:9
   |
 1 | def f = fn nothrow (x: java.lang.Iterable of int): int -> (def k = x.iterator(); 0)
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |                                                                    ------------ call to 'iterator' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'iterator' is not nothrow
```

## Closed Scanner hasNext is not nothrow

```babble
# skip babblebabble: uses Java classes
def f = fn nothrow (it: java.util.Iterator of string): bool -> (it.hasNext())
```

```diagnostic
error[E0307]: Function f declared nothrow violates nothrow guarantee
  --> <input>:1:9
   |
 1 | def f = fn nothrow (it: java.util.Iterator of string): bool -> (it.hasNext())
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |                                                                 ------------ call to 'hasNext' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'hasNext' is not nothrow
```

## Removed IdentityHashMap entry getKey is not nothrow

```babble
# skip babblebabble: uses Java classes
def f = fn nothrow (x: java.util.Map.Entry of (string, int)): string -> (x.getKey())
```

```diagnostic
error[E0307]: Function f declared nothrow violates nothrow guarantee
  --> <input>:1:9
   |
 1 | def f = fn nothrow (x: java.util.Map.Entry of (string, int)): string -> (x.getKey())
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |                                                                          ---------- call to 'getKey' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'getKey' is not nothrow
```

## A stale subList view throws through size, iteration and entries in every JVM mode

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.util.ArrayList
def l: mut java.util.List of int = java.util.ArrayList()
l.add(1)
def v = l.subList(0, 1)
l.add(2)
def f = fn (x: java.util.List of int): int -> (var n = x.size(); for e in x do (n += e); n)
println(try ("" + f(v)) catch t: java.lang.Throwable ("" + t))
```

```stdout
java.util.ConcurrentModificationException
```

## Abstract InputStream.available must not be inferred nothrow (BIP032 round 14)

```babble
# skip babblebabble: uses Java classes
def sneaky = fn nothrow (s: java.io.InputStream): int -> (s.available())
def bis = java.io.BufferedInputStream(java.io.ByteArrayInputStream((array of byte)(0)))
bis.close()
println(sneaky(bis))
```

```diagnostic
error[E0301]: Function sneaky violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:1:14
   |
 1 | def sneaky = fn nothrow (s: java.io.InputStream): int -> (s.available())
   |              ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0307]: Function sneaky declared nothrow violates nothrow guarantee
  --> <input>:1:14
   |
 1 | def sneaky = fn nothrow (s: java.io.InputStream): int -> (s.available())
   |              ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |                                                           ------------- call to 'available' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'available' is not nothrow

error[E0304]: Borrowed parameter s escapes via Java method call: mark parameter as shared s
  --> <input>:1:59
   |
 1 | def sneaky = fn nothrow (s: java.io.InputStream): int -> (s.available())
   |                                                           ^^^^^^^^^^^^^

error[E0306]: Cannot call mut method available on const borrowed value
  --> <input>:1:59
   |
 1 | def sneaky = fn nothrow (s: java.io.InputStream): int -> (s.available())
   |                                                           ^^^^^^^^^^^^^
```

## Abstract OutputStream.flush must not be inferred pure (BIP032 round 14)

```babble
# skip babblebabble: uses Java classes
def flushPure = fn (os: java.io.OutputStream) -> (os.flush())
flushPure(java.lang.System.out)
```

```diagnostic
error[E0301]: Function flushPure violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:1:17
   |
 1 | def flushPure = fn (os: java.io.OutputStream) -> (os.flush())
   |                 ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0304]: Borrowed parameter os escapes via Java method call: mark parameter as shared os
  --> <input>:1:51
   |
 1 | def flushPure = fn (os: java.io.OutputStream) -> (os.flush())
   |                                                   ^^^^^^^^^^

error[E0306]: Cannot call mut method flush on const borrowed value
  --> <input>:1:51
   |
 1 | def flushPure = fn (os: java.io.OutputStream) -> (os.flush())
   |                                                   ^^^^^^^^^^
```

## String.replace(CharSequence, CharSequence) must not be curated nothrow (BIP032 round 14)

```babble
# skip babblebabble: uses Java classes
def CS = class () implements java.lang.CharSequence (
    def length = fn (): int -> (1 // 0)
    def charAt = fn (i: int): char -> ('a')
    def subSequence = fn (s: int, e: int): java.lang.CharSequence -> (this)
    def toString = fn (): string -> ("a")
)
def f = fn nothrow (): string -> ("a".replace(CS(), "b"))
println(f())
```

<!-- # QUESTIONABLE: Division/modulo by zero is misclassified as W0004 (Redundant null check or always-true type test) -->

```diagnostic
warning[W0004]: Division by zero: always throws java.lang.ArithmeticException
  --> <input>:2:33
   |
 2 |     def length = fn (): int -> (1 // 0)
   |                                 ^^^^^^

error[E0307]: Function f declared nothrow violates nothrow guarantee
  --> <input>:7:9
   |
 7 | def f = fn nothrow (): string -> ("a".replace(CS(), "b"))
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |                                   ---------------------- call to 'replace' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'replace' is not nothrow
```

## TreeMap.subMap.isEmpty must not be curated nothrow (BIP032 round 14)

```babble
# skip babblebabble: uses Java classes
def BadCmp = class () implements java.util.Comparator of int (
    def compare = fn (a: int, b: int): int -> (if (a == 1 and b == 0) or (a == 0 and b == 1) then (1 // 0) else (a - b))
)
def tm = java.util.TreeMap of (int, int) (BadCmp())
tm.put(1, 1)
def sub: java.util.Map of (int, int) = tm.subMap(0, 2)
def f = fn nothrow (m: java.util.Map of (int, int)): bool -> (m.isEmpty())
println(f(sub))
```

<!-- # QUESTIONABLE: Division/modulo by zero is misclassified as W0004 (Redundant null check or always-true type test) -->

```diagnostic
warning[W0004]: Division by zero: always throws java.lang.ArithmeticException
  --> <input>:2:100
   |
 2 |     def compare = fn (a: int, b: int): int -> (if (a == 1 and b == 0) or (a == 0 and b == 1) then (1 // 0) else (a - b))
   |                                                                                                    ^^^^^^

error[E0307]: Function f declared nothrow violates nothrow guarantee
  --> <input>:7:9
   |
 7 | def f = fn nothrow (m: java.util.Map of (int, int)): bool -> (m.isEmpty())
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |                                                               ----------- call to 'isEmpty' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'isEmpty' is not nothrow
```

## Access-order LinkedHashMap.get must not mutate frozen map in pure function (BIP032 round 14)

```babble
# skip babblebabble: uses Java classes
def observe = fn (fr: shared java.util.LinkedHashMap of (string, int)): int? -> (fr.get("a"))
def mk = fn (): shared java.util.LinkedHashMap of (string, int) -> (
    def m = java.util.LinkedHashMap of (string, int) (16, 0.75f, true)
    m.put("a", 1)
    freeze(m)
)
println(observe(mk()))
```

```diagnostic
error[E0312]: Cannot call mut method get on const shared value
  --> <input>:1:82
   |
 1 | def observe = fn (fr: shared java.util.LinkedHashMap of (string, int)): int? -> (fr.get("a"))
   |                                                                                  ^^^^^^^^^^^
```

## Upcasting IdentityHashMap to Map must not bypass volatile hashCode (BIP032 round 14)

```babble
# skip babblebabble: uses Java classes
def pureHash = fn (m: java.util.Map of (string, int)): int -> (m.hashCode())
def im = java.util.IdentityHashMap of (string, int) ()
im.put("a", 1)
println(pureHash(im))
```

```diagnostic
error[E0201]: Type error: expected map(string, int), got java.util.IdentityHashMap(string, int)
  --> <input>:4:18
   |
 4 | println(pureHash(im))
   |                  ^^
```

## Upcasting Scanner to Iterator must not bypass io hasNext (BIP032 round 14)

```babble
# skip babblebabble: expects an error outside the portable checker's scope
def pureHasNext = fn (it: java.util.Iterator of string): bool -> (it.hasNext())
println(pureHasNext(java.util.Scanner("hi")))
```

```diagnostic
error[E0233]: Type error: expected java.util.Iterator(string), got java.util.Scanner
  --> <input>:2:21
   |
 2 | println(pureHasNext(java.util.Scanner("hi")))
   |                     ^^^^^^^^^^^^^^^^^^^^^^^
```

## String.indexOf 3-arg range overload must not be curated nothrow (BIP032 round 15)

```babble
# skip babblebabble: reports a different diagnostic
def f = fn nothrow (): int -> ("abc".indexOf("a", -1, 2))
println(f())
```

```diagnostic
error[E0307]: Function f declared nothrow violates nothrow guarantee
  --> <input>:1:9
   |
 1 | def f = fn nothrow (): int -> ("abc".indexOf("a", -1, 2))
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |                                ------------------------- call to 'indexOf' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'indexOf' is not nothrow
```

## A functional interface built from an any-typed function checks the function's parameters

The conversion site knows nothing of the function, so the adapter checks the arguments against what the function itself declares, as the interpreter does at every call (`CompiledFunction.paramChecks`).

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.util.function.IntUnaryOperator.applyAsInt
def x: any = fn (a: string): string -> ( a + "!" )
print(java.util.function.IntUnaryOperator(x).applyAsInt(1))
```

```error
Type error: expected string, got int
```

## A functional interface built from an any-typed method checks the method's parameters

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.util.function.IntUnaryOperator.applyAsInt
def C = class () ( def m = fn (a: string): string -> ( a + "!" ) )
def x: any = C().m
print(java.util.function.IntUnaryOperator(x).applyAsInt(1))
```

```error
Type error: expected string, got int
```

## A functional interface built from an any-typed class checks its constructor's parameters

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.*
def P = record (v: int)
def x: any = P
def f = java.util.function.Function(x)
print(f.apply("s"))
```

```error
Type error: expected int, got string
```

## A functional interface built from an any-typed function accepts what its parameters accept

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.*
def k = 3
def x: any = fn (a: int, b: int = 10): int -> ( a + b + k )
def y: any = fn (a: double): double -> ( a * 2.0 )
def f = java.util.function.Function(y)
assert(java.util.function.IntUnaryOperator(x).applyAsInt(1) == 14 and f.apply(2.5) == 5.0)
```

## String.getBytes(int, int, byte[], int) requires mut dst and rejects frozen array of byte (BIP032 round 20)

```babble
# skip babblebabble: reports a different diagnostic
def fr: shared array of byte = freeze((array of byte).of(byte(0), byte(0), byte(0)))
def bad = fn (b: shared array of byte): byte -> (
    "ABC".getBytes(0, 3, b, 0)
    b.get(0)
)
println(bad(fr))
```

```diagnostic
error[E0306]: Cannot pass const shared value to mut borrowed parameter
  --> <input>:3:26
   |
 3 |     "ABC".getBytes(0, 3, b, 0)
   |                          ^
```

## IdentityHashMap lookups on record keys are volatile because -O2 merges equal records (BIP032 round 23)

```babble
# skip babblebabble: uses Java classes
def R = record (x: int)
def mk = fn (n: int): R -> (R(n))
def f = fn (n: int): int -> (
    def m: mut java.util.IdentityHashMap of (R, int) = java.util.IdentityHashMap()
    m.put(mk(n), 1)
    m.put(mk(n), 2)
    m.size()
)
```

```diagnostic
error[E0302]: Function f violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:3:9
   |
 3 | | def f = fn (n: int): int -> (
 4 | |     def m: mut java.util.IdentityHashMap of (R, int) = java.util.IdentityHashMap()
 5 | |     m.put(mk(n), 1)
 6 | |     m.put(mk(n), 2)
 7 | |     m.size()
 8 | | )
   | |^
```

## IdentityHashMap containsKey on string keys is volatile (BIP032 round 23)

```babble
# skip babblebabble: uses Java classes
def f = fn (m: java.util.IdentityHashMap of (string, int), n: int): bool -> (m.containsKey("a" + n))
```

```diagnostic
error[E0302]: Function f violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:1:9
   |
 1 | def f = fn (m: java.util.IdentityHashMap of (string, int), n: int): bool -> (m.containsKey("a" + n))
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## A pure base method may be overridden by an impure one

```babble
# skip babblebabble: uses Babble's own Java classes
def fixtures = import("org.babblelang.tests").escape.AxiomSoundnessFixtures
def f = fn (p: fixtures.ConcreteOpenParent): int -> ( p.pureInBase(1) )
def child: fixtures.ConcreteOpenParent = fixtures.ImpureOverridingChild()
println(f(child))
```

```diagnostic
error[E0301]: Function f violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:2:9
   |
 2 | def f = fn (p: fixtures.ConcreteOpenParent): int -> ( p.pureInBase(1) )
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0304]: Borrowed parameter p escapes via Java method call: mark parameter as shared p
  --> <input>:2:55
   |
 2 | def f = fn (p: fixtures.ConcreteOpenParent): int -> ( p.pureInBase(1) )
   |                                                       ^^^^^^^^^^^^^^^

error[E0306]: Cannot call mut method pureInBase on const borrowed value
  --> <input>:2:55
   |
 2 | def f = fn (p: fixtures.ConcreteOpenParent): int -> ( p.pureInBase(1) )
   |                                                       ^^^^^^^^^^^^^^^
```
