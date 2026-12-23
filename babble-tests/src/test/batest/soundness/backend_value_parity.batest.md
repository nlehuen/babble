# Soundness regressions: `opt` (`R5`) & `interop` (`J3`) value parity across the interpreter, compiled code and WebAssembly

Promoted from `BIP032` round 17 quarantine (`interop_j3_interpreter_natural_order_compare.batest.md`, `opt_r5_sccp_abs_min_value_boxed_long.batest.md`, `opt_r5_wasm_collection_double_hashcode.batest.md`) round 18 (`opt_r5_wasm_method_used_before_definition.batest.md`) round 19 (`opt_r5_wasm_local_class_shared_across_evaluations.batest.md`, `opt_r4_local_interface_def_dropped_crash.batest.md`) and round 23 (`opt_r5_wasm_safe_nav_collection_member.batest.md`): a Java method a non-public JDK class specializes (`Overloads.resolveMethodDetailed`), an `int` constant `-O2` folds (`HirSccpBounds`, `HirVerifier`), the hash of collections, arrays and ranges (`Range.hash`, the WebAssembly runtime's `java_hash`), a method a class body reaches before its `def` (the WebAssembly `$mdef` counter, `WasmConstructorEmitter.methodTdzOrdinals`), the class value of each evaluation of a class expression (`ClassInfo.perEval`), the local interface an `implements` clause reads (`ClassExpr.typeRefVars`), and a `?.` call on a portable collection (`WasmMemberEmitter.emitSafeCall`).

## compare on a natural-order Comparator works in every mode

`Comparator.naturalOrder()` is a constant of a package-private enum whose `compare(Comparable, Comparable)` the interpreter reaches through its public bridge.

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.util.Comparator.naturalOrder
def nat: java.util.Comparator of int = java.util.Comparator.naturalOrder()
println(nat.compare(1, 2))
```

```stdout
-1
```

## compare on the JDK's other non-public specialized comparators works in every mode

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.util.Collections.reverseOrder
def r: java.util.Comparator of int = java.util.Collections.reverseOrder()
println(java.lang.String.CASE_INSENSITIVE_ORDER.compare("a", "B"))
println(r.compare(1, 2))
```

```stdout
-1
1
```

## Math.abs of a volatile MIN_VALUE folds to an int at -O2

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'string'
def m = fn volatile (): int -> ( -2147483648 )
def id = fn io (i: int): string -> ( string(i) )
println(id(java.lang.Math.abs(m())))
```

```stdout
-2147483648
```

## A collection's hashCode hashes its double elements with Double.hashCode

```babble
# skip babblebabble: hashCode differs from Java's
# skip interpreter-lean: unsupported: 'list'
println(list(2.0).hashCode())
println(list(-0.0).hashCode())
println(list(0.0 / 0.0).hashCode())
println(set(2.0).hashCode())
println(entry(2.0, 1).hashCode())
```

```stdout
1073741855
-2147483617
2146959391
1073741824
1073741825
```

## A collection's hashCode hashes floats, negative ints, shorts and bytes as Java does

```babble
# skip babblebabble: hashCode differs from Java's
# skip interpreter-lean: unsupported: 'list'
println(list(float(2.0), float(1.5)).hashCode())
println(list(-4).hashCode() + list(short(-4)).hashCode() + list(byte(-4)).hashCode())
println(map(entry(2.0, -0.0)).hashCode())
```

```stdout
-4193343
81
-1073741824
```

## A primitive array hashes as Arrays.hashCode

```babble
# skip babblebabble: hashCode differs from Java's
# skip interpreter-lean: unsupported: 'array'
println(array.of(2.0, -0.0).hashCode())
println(array.of(1, 2).hashCode())
```

```stdout
1073742785
994
```

## A range hashes its bounds, inclusiveness, step and direction the same in every backend

```babble
# skip babblebabble: hashCode differs from Java's
# skip interpreter-lean: unsupported: char literal
println((0.5..2.0).hashCode())
println((1..3).hashCode() == (1L..3L).hashCode())
println(('a'..'c').hashCode() == ("a".."c").hashCode())
println((1..<9).step(2).reversed().hashCode())
```

```stdout
267522563
true
true
2381690
```

## A field initializer calling a method defined below it fails in every mode

A class body runs in order: a method is a member defined when its `def` runs, so reaching it earlier fails, before its arguments are evaluated.

```babble
def C = class () (
    def a: int = this.m((print("arg "); 1))
    def m = fn (k: int): int -> ( k )
)
println(C().a)
```

```error
Member used before definition: m
```

## A field initializer reading a method value defined below it fails in every mode

```babble
def o = (class () (
    def f: fn (): int = this.m
    def m = fn (): int -> ( 5 )
))()
println(o.f())
```

```error
Member used before definition: m
```

## A method reached through an interface, a helper or a closure before its def fails in every mode

```babble
def I = interface ( def m: fn (): int )
def callI = fn (i: I): int -> ( i.m() )
def C = class () implements I (
    def h = fn (): int -> ( this.m() )
    def a: int = callI(this)
    def m = fn (): int -> ( 5 )
)
println(C().a)
```

```error
Member used before definition: m
```

## Methods defined above an initializer, init clauses and closures called later reach every method

```babble
def C = class () (
    def m = fn (): int -> ( 5 )
    def a: int = this.m()
    var b: int = 0
    def f: fn (): int = fn (): int -> ( this.n() )
    init ( this.b = this.n() )
    def n = fn (): int -> ( this.a + this.m() )
)
def c = C()
println(c.b + c.f())
```

```stdout
20
```

## Each evaluation of a local class has its own statics

A class is an expression: every evaluation of a `class`, `record`, `object` or `interface` expression is a new class value with statics of its own, in every backend.

```babble
def mk = fn io (k: int): int -> (
    def L = class ()
    static (
        private var n: int = 0
        def base = k * 10
        def bump = fn io (): int -> ( this.n += 1; this.n + this.base )
    )
    L.bump()
)
println(mk(1) + mk(2))
```

```stdout
32
```

## Two evaluations of a class, record, object or interface expression are different class values

```babble
# skip interpreter-lean: stuck: No such name: classof
def mkC = fn (): any -> ( def L = class (); L )
def mkR = fn (k: int): any -> ( def R = record (v: int); R(k) )
def mkO = fn (): any -> ( (class () ( def x = 1 ))() )
def mkI = fn (): any -> ( def I = interface ( def m: fn (): int ); I )
println("" + (mkC() == mkC()) + (mkR(1) == mkR(1)) + (classof(mkO()) == classof(mkO())) + (mkI() == mkI()))
```

```stdout
falsefalsefalsefalse
```

## Records and static factories of one evaluation share its class value

```babble
# skip interpreter-lean: unsupported: 'set'
def mk = fn io (k: int): string -> (
    def P = record (x: int) ( def bump = fn (): shared P -> ( P(this.x + 1) ) )
    static ( def make = fn (v: int): shared P -> ( this(v * k) ) )
    def a = P.make(2)
    "" + a.bump() + (classof(a.bump()) == P) + (a.bump() == P(2 * k + 1)) + set(P(1), P(1)).size()
)
println(mk(3))
```

```stdout
P(x: 7)truetrue1
```

## A local class implementing a local interface compiles at every level

The `implements` clause reads the local interface when the class is evaluated, so the optimizer keeps its `def`.

```babble
def mk = fn (k: int): int -> (
    def A = interface ( def a: fn (): int )
    def B = interface extends A ( def b = fn (): int -> ( this.a() * 2 ) )
    def C = class () implements B ( def a = fn (): int -> ( k ) )
    C().b()
)
println(mk(3))
```

```stdout
6
```

## Interface call to field-backed method before def throws Member used before definition on Wasm (BIP032 round 20)

```babble
def mk = fn (): shared fn (): int -> ( fn (): int -> ( 5 ) )
def I = interface ( def f: fn (): int )
def callI = fn (i: I): int -> ( i.f() )
def C = class () implements I (
    def a: int = callI(this)
    def f: fn (): int = mk()
)
println(C().a)
```

```error
Member used before definition: f
```

## Record hashCode and -NaN hashCode match JVM on Wasm (BIP032 round 20)

```babble
# skip interpreter-lean: unsupported: 'list'
def A = record (x: int)
def B = record (x: int)
def D = record (x: double)
println(list(B(1)).hashCode())
println(list(D(-(0.0 / 0.0))).hashCode())
```

```stdout
63
2146959422
```

## Collections compare array elements by reference identity on Wasm as on JVM (BIP032 round 20)

```babble
# skip babblebabble: compares array elements by value, not identity
# skip interpreter-lean: unsupported: 'array'
def a = freeze(array.of(1, 2))
def b = freeze(array.of(1, 2))
println(list(a) == list(b))
println(set(a, b).size())
```

```stdout
false
2
```

## Comparable range must not crash Interpreter (BIP032 round 21)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interfaces
# skip wasm: not portable: range of Comparable
def Box = class (def v: int) implements java.lang.Comparable of Box (
    def compareTo = fn (o: Box): int -> (this.v - o.v)
)
def c: java.lang.Comparable of Box = Box(1)
def r = c .. c
assert(r.contains(Box(1)) and not r.contains(Box(2)))
```

## char(0) truthiness must agree across interpret, JVM, and Wasm (BIP032 round 21)

```babble
# skip interpreter-lean: unsupported: type char
def check = fn (z: char): int -> (
    def a: any = z
    (if z then (1) else (2)) * 10 + (if a then (1) else (2))
)
assert(check(char(0)) == 11)
```

## Pipeline lifter must not hoist volatile function reading mutated top-level var (BIP032 round 21)

```babble
var lim = 10
def f = fn volatile nothrow (): int -> (
    var x = lim
    if x > 9 then (x += 0); if x > 8 then (x += 0); if x > 7 then (x += 0)
    if x > 6 then (x += 0); if x > 5 then (x += 0); if x > 4 then (x += 0); x
)
def run = fn io (): int -> (
    var s = 0
    for i in 0..<20 do (if i < f() then (s += i; if i == 2 then (lim = 1)))
    s
)
assert(run() == 3)
```

## RecordBetaReducer must not treat case is any as rejecting a record (BIP032 round 21)

```babble
# skip interpreter-lean: unsupported: 'match'
def Pt = record (x: int, y: int)
def f = fn (x: int, flag: bool): int -> (
    match Pt(x, 2)
    case is any if flag then (10)
    case is Pt(def a, def b) then (a + b)
)
assert(f(1, true) == 10 and f(1, false) == 3)
```

## Boxed long cast to float must single-round in Wasm like JVM (BIP032 round 21)

```babble
# skip interpreter-lean: unsupported: 'list'
def fns = list of (fn (any): float) (fn (b: any): float -> (b as float))
def x: long = 4611686293305294849L
def f1: float = fns.get(0)(x)
def direct: float = x
assert(f1 == direct)
```

## E-graph Java overload symbol collision must not truncate long Math.abs to int (BIP032 round 22)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
def test = fn (a: int, b: long): bool -> (
    ((java.lang.Math.abs(a) == 1) == (java.lang.Math.abs(b) == 1L)) == true
)
assert(not test(1, 4294967297L))
```

## Untyped catch must not swallow java.lang.Error thrown through Java Comparable proxy in interpret (BIP032 round 22)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interfaces
# skip wasm: not portable: java.lang.Error
def C = class () implements java.lang.Comparable of C (
    def compareTo = fn (o: C): int -> (throw java.lang.Error("boom"))
)
def run = fn (): string -> (
    try (java.util.Collections.sort(list(C(), C())); "OK")
    catch _ ("CAUGHT")
)
def res = try (run()) catch t: java.lang.Throwable ("ERR:" + t.getMessage())
assert(res == "ERR:boom")
```

## map() must accept Babble class implementing java.util.Map.Entry identically across modes (BIP032 round 22)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interfaces
# skip wasm: not portable: java.util.Map$Entry
def MyEntry = class (def k: int, def v: int) implements java.util.Map.Entry of (int, int) (
    def getKey = fn nothrow (): int -> (this.k)
    def getValue = fn nothrow (): int -> (this.v)
    def setValue = fn nothrow (nv: int): int -> (this.v)
)
def m = map of (int, int) (MyEntry(1, 10))
assert(m.get(1) == 10)
```

## Core collection factories unwrap Babble interface instances consistently across backends (BIP032 round 22)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interfaces
# skip wasm: not portable: java.util.Map$Entry
def MyEntry = class (def k: int, def v: int) implements java.util.Map.Entry of (int, int) (
    def getKey = fn nothrow (): int -> (this.k)
    def getValue = fn nothrow (): int -> (this.v)
    def setValue = fn nothrow (nv: int): int -> (this.v)
)
def e = MyEntry(1, 10)
assert(list(e).size() == 1 and set(e).size() == 1 and sortedmap of (int, int) (e).get(1) == 10 and entry(e, 2).getValue() == 2)
```

## SCCP match pattern refinement must not truncate double or long constant patterns to int (BIP032 round 22)

```babble
# skip interpreter-lean: unsupported: 'match'
def d = fn (x: int): string -> (
    if x >= 1 and x <= 2 then (match x case 1.5 then ("f") case 1 then ("one") else ("o")) else ("x")
)
def l = fn (x: int): string -> (
    if x >= 1 and x <= 2 then (match x case 4294967297L then ("b") case 2 then ("two") else ("one")) else ("x")
)
assert(d(1) == "one" and l(1) == "one")
```

## Wasm boxed long-to-float conversion and arithmetic must not double-round (BIP032 round 22)

```babble
# skip interpreter-lean: unsupported: type float
def f = fn (a: long | float, b: long | float): string -> (
    "" + float(a) + "|" + (a + b)
)
assert(f(18014401730707455L, float(0.0)) == "1.80144E16|1.80144E16")
```

## Wasm safe navigation to a map get runs like the JVM (BIP032 round 23)

`v?.get(k)` on a portable collection failed on WebAssembly with `No such member: get`: the `?.` fallback only knew Babble objects, and now dispatches like the non-safe call.

```babble
# skip interpreter-lean: unsupported: 'map'
def f = fn (v: map? of (string, int)): int? -> (v?.get("a"))
assert(f(map(entry("a", 1))) == 1)
assert(f(null) == null)
```

## Wasm safe navigation to a list add runs like the JVM (BIP032 round 23)

```babble
# skip interpreter-lean: unsupported: 'list'
def f = fn (v: mut list? of int): int -> (
    v?.add(1)
    if v != null then (v.size()) else (-1)
)
assert(f(list()) == 1)
assert(f(null) == -1)
```

## Wasm safe navigation to set, list and entry members returns boxed results (BIP032 round 23)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'list'
def l: list? of int = list(10, 20, 30)
def n: list? of int = null
def s: set? of string = set("a")
def e: java.util.Map.Entry? of (string, int) = entry("x", 1)
assert(l?.get(1) == 20 and n?.get(1) == null and l?.indexOf(30) == 2)
assert(s?.contains("a") == true and e?.getKey() == "x" and e?.getValue() == 1)
```

## Wasm safe navigation picks list overloads by arity and argument type (BIP032 round 23)

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: unsupported: 'list'
def f = fn (v: mut list? of int): string -> (
    v?.add(0, 5)
    v?.add(7)
    def r = v?.remove(0)
    v?.set(0, 9)
    "" + r + v
)
print(f(list(1, 2)) + "|" + f(null))
```

```diagnostic
warning[W0006]: Ambiguous list.remove call on list of int (resolves to index removal)
  --> <input>:4:13
   |
 4 |     def r = v?.remove(0)
   |             ^^^^^^^^^^^^ ambiguous index vs. element removal
   |
   = help: use remove(int(idx)) (or removeFirst()/removeLast() on JVM) for index removal, or remove(java.lang.Integer.valueOf(v)) for element removal
```

```stdout
5[9, 2, 7]|nullnull
```

## Wasm safe navigation lowers user methods named like collection methods at their own arity (BIP032 round 23)

A `?.` call tests its receiver for each portable collection kind only when that collection method takes as many arguments (`WasmCollectionEmitter.acceptsArity`), so `b?.get()` reaches `Box.get` and every argument is evaluated once.

```babble
# skip interpreter-lean: stuck: Not a function: null
def Box = class (v: int) (
    def get = fn (): int -> (v)
    def add = fn (a: int, b: int, c: int): int -> (a + b + c + v)
    def put = fn (k: int): int -> (k * v)
)
def b: Box? = Box(2)
def n: Box? = null
var calls = 0
def tick = fn io (x: int): int -> (calls += 1; x)
print("" + b?.get() + b?.add(tick(1), tick(2), tick(3)) + b?.put(5) + n?.get() + calls)
```

```stdout
2810null3
```

## Division guarded by range .step(x) inside a 0-trip loop does not hoist above the loop

```babble
# skip verifier-lean: outside the fragment: ranges as values
def run = fn (n: int, x: int): int -> (
    if n < 0 then (return run(0, x))
    var i = 0; var s = 0
    while i < n do (
        def r = (1..10).step(x)
        s += (20 // x) + r.start()
        i += 1
    )
    s
)
assert(run(0, 0) == 0)
```

## Stepped floating-point range pattern against int scrutinee is rejected as non-discrete

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def checkFloatStep = fn (x: int): bool -> (
    match x
        case (1.0..10.0).step(2) then (true)
        else (false)
)
assert(checkFloatStep(2))
```

```diagnostic
error[E0412]: Cannot step non-discrete range pattern: double
  --> <input>:3:14
   |
 3 |         case (1.0..10.0).step(2) then (true)
   |              ^^^^^^^^^^^^^^^^^^^
```

## Reference array type test distinguishes Babble element classes across all backends

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: unsupported: 'is'
def Foo = class (def a: int)
def Bar = class (def b: int)
def check = fn (xs: any): int -> (
    if xs is array of Foo then (xs.get(0).a) else (-1)
)
def arr = (array of Bar).of(Bar(1))
def ok = (array of Foo).of(Foo(7))
assert(check(arr) == -1 and check(ok) == 7)
```

```diagnostic
warning[W0003]: Unchecked cast: array of Foo
  --> <input>:4:8
   |
 4 |     if xs is array of Foo then (xs.get(0).a) else (-1)
   |        ^^^^^^^^^^^^^^^^^^
```

## Reference array type test in union distinguishes Babble element classes

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: unsupported: 'is'
def Foo = class (def a: int)
def Bar = class (def b: int)
def f = fn (xs: any): bool -> (xs is (array of Foo) | int)
assert(not f((array of Bar).of(Bar(1))) and f((array of Foo).of(Foo(1))))
```

```diagnostic
warning[W0003]: Unchecked cast: array of Foo | int
  --> <input>:3:32
   |
 3 | def f = fn (xs: any): bool -> (xs is (array of Foo) | int)
   |                                ^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Nested reference array type test distinguishes Babble element classes

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: unsupported: 'is'
def Foo = class (def a: int)
def Bar = class (def b: int)
def f = fn (xs: any): bool -> (xs is array of (array of Foo))
def nf: any = (array of (array of Foo)).of((array of Foo).of(Foo(2)))
def nb: any = (array of (array of Bar)).of((array of Bar).of(Bar(2)))
assert(f(nf) and not f(nb))
```

```diagnostic
warning[W0003]: Unchecked cast: array of (array of Foo)
  --> <input>:3:32
   |
 3 | def f = fn (xs: any): bool -> (xs is array of (array of Foo))
   |                                ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Array of string does not match array of range or list on Wasm

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: unsupported: 'is'
def isRangeArr = fn (xs: any): bool -> (xs is array of (range of int))
def isListArr = fn (xs: any): bool -> (xs is array of (list of int))
def sArr = (array of string).of("a")
def rArr = (array of (range of int)).of(1..3)
def lArr = (array of (list of int)).of(list(1, 2))
assert(not isRangeArr(sArr) and isRangeArr(rArr) and not isListArr(sArr) and isListArr(lArr))
```

```diagnostic
warning[W0003]: Unchecked cast: array of (range(int))
  --> <input>:1:41
   |
 1 | def isRangeArr = fn (xs: any): bool -> (xs is array of (range of int))
   |                                         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

warning[W0003]: Unchecked cast: array of (list(int))
  --> <input>:2:40
   |
 2 | def isListArr = fn (xs: any): bool -> (xs is array of (list of int))
   |                                        ^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Parent list mutation is visible through subList view on every backend

```babble
# skip babblebabble: subList is a copy, not a live view
# skip interpreter-lean: unsupported: 'list'
def xs = list(10, 20, 30, 40)
def sub = xs.subList(1, 3)
xs.set(1, 99)
assert(sub.get(0) == 99 and sub.indexOf(99) == 0 and sub.lastIndexOf(30) == 1)
assert(string(sub) == "[99, 30]" and sub == list(99, 30))
```

## SubList view iteration, array(from:), set, and add stay live with parent list

```babble
# skip babblebabble: subList is a copy, not a live view
# skip interpreter-lean: unsupported: 'list'
def xs = list(10, 20, 30, 40)
def sub = xs.subList(1, 3)
xs.set(1, 99)
def copy = array(from: sub)
def items = list of int ()
for v in sub do (items.add(v))
sub.set(1, 77); sub.add(88)
assert(copy.get(0) == 99 and items == list(99, 30) and xs == list(10, 99, 77, 88, 40))
```

## Invalid subList bounds throw uncaught IllegalArgumentException not caught by catch exception

```babble
# skip babblebabble: subList does not check its bounds
# skip interpreter-lean: regex expectation
def xs = list(10, 20, 30)
def r = try (
    xs.subList(2, 1)
    0
) catch _: exception (1)
assert(r == 1)
```

```error
# error regex
.*fromIndex\(2\) > toIndex\(1\).*
```

## Negative subList fromIndex throws uncaught IndexOutOfBoundsException

```babble
# skip babblebabble: subList does not check its bounds
# skip interpreter-lean: regex expectation
def xs = list(10, 20, 30)
try (xs.subList(-1, 2); 0) catch _: exception (1)
```

```error
# error regex
.*fromIndex = -1.*
```

## Parsing decimal float near midpoint must not double-round on Wasm

```babble
# skip interpreter-lean: unsupported: 'float'
def s = "1.0000001788139343"
println(float(s))
```

```stdout
1.0000001
```

## Parsing subnormal hex double must not double-round on Wasm

```babble
# skip interpreter-lean: unsupported: 'double'
def h = "0x1.0000000000002ffffffffp-1023"
println(double(h))
```

```stdout
1.112536929253601E-308
```

## indexOf supplementary code point with Integer.MAX_VALUE must return -1 on Wasm

```babble
# skip babblebabble: indexOf takes no code point argument
# skip interpreter-lean: unsupported: member indexOf of string
def s = "😀"
println(s.indexOf(128512, 2147483647))
```

```stdout
-1
```

## String.copyValueOf with overflowing offset+count must throw catchable exception on Wasm

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: member toCharArray of string
def cs = "abc".toCharArray()
try (
    println(java.lang.String.copyValueOf(cs, 1, 2147483647))
) catch _ (println("caught"))
```

```stdout
caught
```

## Iterating DaTrie entriesWithPrefix view after remove must throw ConcurrentModificationException

```babble
# skip interpreter-lean: expects a front-end error
def col = import("std/collections")
def t = col.trie of int ()
t.put("apple", 1)
t.put("apricot", 2)
def view = t.entriesWithPrefix("ap")
t.remove("apple")
t.remove("apricot")
def it = view.iterator()
discard(it.hasNext())
```

```error
ConcurrentModificationException
```

## Iterating DaTrie entriesWithPrefix view after clear must throw ConcurrentModificationException

```babble
# skip interpreter-lean: expects a front-end error
def col = import("std/collections")
def t = col.trie of int ()
t.put("apple", 1)
t.put("apricot", 2)
def view = t.entriesWithPrefix("ap")
t.clear()
def it = view.iterator()
discard(it.hasNext())
```

```error
ConcurrentModificationException
```

## Java Arrays.sort and binarySearch call a Babble record's compareTo through an array in every mode (BIP032 round 28)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interfaces
# skip wasm: not portable: java.util.Arrays.sort
def A = record (n: int) implements java.lang.Comparable of A (
    def compareTo = fn (o: A): int -> (this.n - o.n)
)
def f = fn io (): string -> (
    def arr = array.of(A(5), A(1))
    java.util.Arrays.sort(arr)
    "" + arr.get(0) + java.util.Arrays.binarySearch(arr, A(5))
)
assert(f() == "A(n: 1)1")
```

## A Java list view of a Babble array stores and sorts a Comparable record in every mode (BIP032 round 28)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interfaces
# skip wasm: not portable: java.util.Arrays.asList
def A = record (n: int) implements java.lang.Comparable of A (
    def compareTo = fn (o: A): int -> (this.n - o.n)
)
def f = fn io (): string -> (
    def arr = array.of(A(5), A(1))
    def l = java.util.Arrays.asList(arr)
    l.set(0, A(7))
    java.util.Collections.sort(l)
    "" + arr.get(0) + l.get(1)
)
assert(f() == "A(n: 1)A(n: 7)")
```

## equals, hashCode and toString work on a Babble record seen through a Java interface type (BIP032 round 28)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interfaces
# skip wasm: not portable: java.lang.Runnable
def P = record (n: int) implements java.lang.Runnable (
    def run = fn () -> ()
)
def r: java.lang.Runnable = P(9)
def s: java.lang.Runnable = P(9)
assert(r.equals(s) and r.hashCode() == s.hashCode())
assert(r.toString() == "P(n: 9)")
```

## equals works on a Babble record seen through java.lang.Comparable (BIP032 round 28)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interfaces
def A = record (n: int) implements java.lang.Comparable of A (
    def compareTo = fn (o: A): int -> (this.n - o.n)
)
def c: java.lang.Comparable of A = A(1)
assert(c.equals(A(1)) and c.compareTo(A(0)) == 1)
```

## Storing a foreign Babble instance through a covariant any array reports the Babble class name in every mode (BIP032 round 28)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'array'
def Circle = class (def r: int)
def Square = class (def s: int)
def cs = array.of(Circle(3))
def anys: mut array of any = cs
def e = try (anys.set(0, Square(1)); "none") catch e (string(e))
assert(e == "java.lang.ArrayStoreException: Square")
```

## Storing a foreign Babble array into a covariant nested array reports the Babble array type in every mode (BIP032 round 28)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'array'
def Circle = class (def r: int)
def Square = class (def s: int)
def mat = array.of((array of Circle?).of(Circle(1)))
def rows: mut array of (array of any?) = mat
def e = try (rows.set(0, (array of Square?).of(Square(2))); "none") catch e (string(e))
assert(e == "java.lang.ArrayStoreException: array of Square")
```

## Storing an array of int through a covariant any array reports array of int in every mode (BIP032 round 29)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'array'
def strs = array.of("a", "b")
def anys: mut array of any = strs
def e = try (anys.set(0, array.of(1)); "none") catch e (string(e))
assert(e == "java.lang.ArrayStoreException: array of int")
```

## Storing a range through a covariant any array reports range in every mode (BIP032 round 29)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'array'
def strs = array.of("a", "b")
def anys: mut array of any = strs
def e = try (anys.set(0, 0..<2); "none") catch e (string(e))
assert(e == "java.lang.ArrayStoreException: range")
```

## Interface default toString is used by string concatenation on a non-overriding class (BIP032 round 29)

```babble
# skip verifier-lean: Featherweight stuck on an operator on operands outside its types
def I = interface ( def toString = fn (): string -> ("i") )
def C = class () implements I
def i: I = C()
assert(("" + i) == "i")
```

## Interface default toString is callable directly on a non-overriding class (BIP032 round 29)

```babble
def I = interface ( def toString = fn (): string -> ("i") )
def C = class () implements I
assert(C().toString() == "i")
```

## catch: exception lets an integer division by zero through to an outer catch-all (BIP032 round 29)

```babble
# skip babblebabble: catch: exception also catches run-time errors
# skip verifier-lean: outside the fragment: typed catch
def g = fn (z: int): int -> ( 10 // z )
def inner = fn (z: int): string -> ( try ("" + g(z)) catch: exception ("core") )
def r = try (inner(0)) catch ("outer")
assert(r == "outer")
```

## catch: exception lets an array index out of bounds through to an outer catch-all (BIP032 round 29)

```babble
# skip babblebabble: catch: exception also catches run-time errors
# skip interpreter-lean: unsupported: 'array'
def g = fn (a: array of int): int -> ( a.get(5) )
def inner = fn (a: array of int): string -> ( try ("" + g(a)) catch: exception ("core") )
def r = try (inner(array.of(1))) catch ("outer")
assert(r == "outer")
```

## String.valueOf of a null any? calls valueOf(Object) in every mode (BIP032 round 29)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.lang.String.valueOf
def f = fn volatile (x: any?): string -> (java.lang.String.valueOf(x))
println(f(null))
println(f(1))
```

```stdout
null
1
```

## String.valueOf of a null string? calls valueOf(Object) in every mode (BIP032 round 29)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.lang.String.valueOf
def x: string? = null
println(java.lang.String.valueOf(x))
```

```stdout
null
```
