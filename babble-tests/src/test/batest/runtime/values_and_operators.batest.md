# Runtime Values, Operators, JavaLinker fast paths, Overloads, BabbleObjects, and interfaces

References: BIP002 (object model & interfaces), BIP008 (unions / casts), Values, Operators,
JavaLinker, Overloads, BabbleInterface, BabbleInstance, BabbleType, BoundMethod, Supers

```babble
# babble preamble
def ju = import("java.util")
def dyn = fn (v: any?): any? -> ( v )
def VBox = record (x: any?)
```

```skip
babblebabble: uses Java classes; expects a front-end error; expects front-end warnings
interpreter-lean: stuck: No such name: import; expects a front-end error; unsupported: Java interfaces; unsupported: 'array'; unsupport...
```

## JavaLinker fast-path caches via loop calls (BoundJavaMethod with String/null/StringBuilder, static JavaMethod)

```babble
# skip wasm: not portable: Java package import: java.util
def xs: mut ju.ArrayList of (mut shared any?) = ju.ArrayList()
def addFn: fn io (v: mut shared any?): bool = xs.add
var i = 0
while i < 2 do ( addFn("x"); i += 1 )
addFn(null)
addFn(java.lang.StringBuilder("y"))
assert(xs.toString() == "[x, x, null, y]")
def valOf: fn (n: int): string = java.lang.String.valueOf
assert(valOf(1) + ":" + valOf(2) == "1:2")
```

## Error: Ambiguous call to java.lang.StringBuilder.append for (null): candida...

```babble
# skip wasm: not portable: Java package import: java.util
def sb = java.lang.StringBuilder()
def addFn: fn io (v: shared any?): java.lang.StringBuilder = sb.append
addFn(null)
```

```error
Ambiguous call to java.lang.StringBuilder.append for (null): candidates are (java.lang.StringBuffer), (java.lang.CharSequence), (char[]), (java.lang.String), (java.lang.Object)
```

## Error: Type error assigning incompatible 3-arg signature to java.lang.StringBuilder.append

```babble
def sb = java.lang.StringBuilder()
def appFn: fn io (a: shared any?, b: shared any?, c: shared any?): any? = sb.append
appFn(null, "bad", 1)
```

```diagnostic
error[E0312]: Type error: expected io (a: shared any?, b: shared any?, c: shared any?): any?, got java.lang.StringBuilder.append
  --> <input>:5:75
   |
 5 | def appFn: fn io (a: shared any?, b: shared any?, c: shared any?): any? = sb.append
   |                                                                           ^^^^^^^^^
```

## JavaLinker.fail on fast-path exception (parseInt fails on 3rd call)

```babble
# skip wasm: not portable: Java package import: java.util
def parse: fn io (s: string): int = java.lang.Integer.parseInt
var i = 0
while i < 3 do (
    if i == 2 then ( parse("bad") ) else ( parse("12") )
    i += 1
)
```

```error
java.lang.NumberFormatException: For input string: "bad"
```

## JavaLinker.fail via non-primitive static JavaMethod in loop

```babble
# skip wasm: not portable: Java package import: java.util
def decFn: fn io (s: string): java.lang.Integer = java.lang.Integer.decode
var i = 0
while i < 3 do (
    if i == 2 then ( decFn("bad") ) else ( decFn("10") )
    i += 1
)
```

```error
java.lang.NumberFormatException: For input string: "bad"
```

## Error: java.lang.NumberFormatException: For input string: "notAnInt"

```babble
# skip wasm: not portable: Java package import: java.util
java.lang.Integer.parseInt("notAnInt")
```

```error
java.lang.NumberFormatException: For input string: "notAnInt"
```

## JavaLinker.select fast path via polymorphic StringBuilder instances in loop

```babble
# skip wasm: not portable: Java package import: java.util
def pickSb = fn io (i: int): java.lang.StringBuilder -> (
    if i == 0 then ( java.lang.StringBuilder("a") )
    else if i == 1 then ( java.lang.StringBuilder("bb") )
    else ( java.lang.StringBuilder("ccc") )
)
var total = 0
var i = 0
while i < 3 do ( total += pickSb(i).length(); i += 1 )
assert(total == 6)
```

## JavaLinker.call with non-primitive Map.put bound method in loop

```babble
# skip wasm: not portable: Java package import: java.util
def tbl: mut ju.Map of (any?, mut shared any?) = ju.HashMap()
def putFn: fn io (k: shared any?, v: mut shared any?): any? = tbl.put
var i = 0
while i < 3 do ( putFn("k" + i, "v" + i); i += 1 )
putFn(null, java.lang.StringBuilder("sb"))
assert(tbl.get("k1") == "v1" and string(tbl.get(null)) == "sb")
```

## JavaLinker.call with non-primitive Objects.toString static method in loop

```babble
# skip wasm: not portable: Java package import: java.util
def toStrFn: fn io (o: any?): string = ju.Objects.toString
var s = ""
var i = 0
while i < 3 do ( s += toStrFn("x"); i += 1 )
s += toStrFn(null) + ":" + toStrFn(java.lang.StringBuilder("y"))
assert(s == "xxxnull:y")
```

## JavaLinker.select wrapped StringBuilder method reference in loop

```babble
# skip wasm: not portable: Java package import: java.util
def pickSb = fn io (k: int): java.lang.StringBuilder -> (
    if k == 0 then ( java.lang.StringBuilder("a") ) else ( java.lang.StringBuilder("bb") )
)
var total = 0
var i = 0
while i < 3 do ( total += (pickSb(i).length)(); i += 1 )
assert(total == 5)
```

## JavaLinker.select raw BigInteger method reference in loop

```babble
# skip wasm: not portable: Java package import: java.util
def pickBig = fn io (k: int): mut shared java.math.BigInteger -> (
    if k == 0 then ( java.math.BigInteger.valueOf(1) ) else ( java.math.BigInteger.valueOf(2) )
)
var bigSum = java.math.BigInteger.ZERO
var i = 0
while i < 3 do ( bigSum = (pickBig(i).add)(java.math.BigInteger.ONE); i += 1 )
assert(bigSum.toString() == "3")
```

## JavaLinker loop with mixed null, String, StringBuilder, BabbleInstance, BabbleClass across 2 passes

```babble
# skip wasm: not portable: Java package import: java.util
def K = class (def v: int) ( def toString = fn (): string -> ( "K" ) )
def xs: mut ju.List of any? = ju.ArrayList()
def add: fn io (v: shared any?): bool = xs.add
def src = list of any?("s", null, java.lang.StringBuilder("sb"), K(1), K)
var p = 0
while p < 2 do ( for e in src do ( add(e) ); p += 1 )
assert(xs.size() == 10)
```

## Case 13

```babble
# skip wasm: not portable: Java package import: java.util
def K = class (def v: int) ( def toString = fn (): string -> ( "K" ) )
def toStr: fn io (o: any?): string = ju.Objects.toString
def items: mut ju.List of any? = ju.ArrayList()
items.add("s"); items.add(null); items.add(java.lang.StringBuilder("sb")); items.add(K(1)); items.add(K)
var out = ""
for x in items do ( out = out + toStr(x) + ";" )
assert(out == "s;null;sb;K;class K;")
```

## JavaLinker isWrappedOf / isWrappedKind across 2 passes & Overloads accessible interface

```babble
# skip wasm: not portable: Java package import: java.util
def arr: mut ju.List of (mut shared any?) = ju.ArrayList()
arr.add(java.lang.StringBuilder("a"))
arr.add((ju.ArrayList of any?)())
var k = 0
while k < 2 do (
    for e in arr do ( ju.Objects.equals(e, "a"); ju.Objects.toString(e) )
    k += 1
)
def empty: ju.List of int = ju.Collections.emptyList()
assert(empty.isEmpty() and not ju.List.of(1, 2).isEmpty())
```

## Case 15

```babble
# skip wasm: not portable: Java package import: java.util
def B = class (def x: int)
def items: mut ju.List of any? = ju.ArrayList()
items.add("hi"); items.add(B(1)); items.add(B); items.add(fn (x: int): int -> ( x + 1 ))
var lastStr: string? = ""
var p = 0
while p < 2 do (
    for x in items do ( lastStr = ju.Objects.toString(x) )
    p += 1
)
assert(lastStr != null)
```

## Case 16

```babble
# skip wasm: not portable: Java package import: java.util
def nums = ju.ArrayList(ju.List.of(3, 1, 2))
ju.Collections.sort(nums, fn (a, b) -> ( a - b ))
assert(nums.toString() == "[1, 2, 3]")
```

## Case 17

```babble
# skip wasm: not portable: Java package import: java.util
def R = class () implements java.lang.Runnable ( def run = fn () -> (); def toString = fn () -> ( "R" ) )
def xs: mut ju.List of (mut shared any?) = ju.ArrayList()
xs.add("a"); xs.add(null); xs.add(java.lang.StringBuilder("z")); xs.add(R())
def ts: fn io (o: any?, d: string): string? = ju.Objects.toString
var a = ""
for x in xs do ( a += "" + ts(x, "nil") + ";" )
assert(a == "a;nil;z;R;")
```

## Values.hash via record with null, int, 2.0, Double.MAX_VALUE

```babble
# skip wasm: not portable: Java package import: java.util
def V = record (a: any?, b: double, c: double)
def v1 = V(null, 2.0, java.lang.Double.MAX_VALUE)
def v2 = V(2, 2.0, java.lang.Double.MAX_VALUE)
def tbl: mut ju.Map of (V, string) = ju.HashMap()
tbl.put(v1, "one"); tbl.put(v2, "two")
assert(v1 == V(null, 2.0, java.lang.Double.MAX_VALUE))
assert(tbl.get(V(null, 2.0, java.lang.Double.MAX_VALUE)) == "one" and tbl.get(v2) == "two")
```

## UnionType.convert (double | string) and AnyType cast

```babble
# skip wasm: not portable: Java package import: java.util
def dOrS: double | string = dyn(3) as double | string
def dOrS2: double | string = dyn("ok") as double | string
def an: any = dyn(5) as any
def uNum: string | double = 3
assert(dOrS == 3.0 and dOrS2 == "ok" and an == 5 and uNum == 3.0)
```

## Case 20

```babble
# skip wasm: not portable: Java package import: java.util
def RImpl = class () implements java.lang.Runnable ( def run = fn () -> () )
assert(not same(dyn(RImpl()) as java.lang.Runnable, null))
assert(not same(dyn(fn () -> ()) as java.lang.Runnable, null))
```

## Error: Type error: expected (x: int): int, got string

```babble
# skip wasm: not portable: Java package import: java.util
def fns: mut ju.List of fn (x: int): int = ju.ArrayList()
def rawList = fns as ju.List
rawList.add("notfn")
fns.get(0)
```

```error
Type error: expected (x: int): int, got string
```

## Supers default Java interface call

```babble
# skip wasm: not portable: Java package import: java.util
def Cmp = class () implements ju.Comparator of int (
    def compare = fn (a: int, b: int): int -> ( a - b )
    def rev = fn shared io () -> ( super(ju.Comparator).reversed() )
)
assert(Cmp().rev().compare(1, 5) > 0)
```

## Case 23

```babble
# skip wasm: not portable: Java package import: java.util
def MyComp = class () implements ju.Comparator of int (
    def compare = fn (a: int, b: int): int -> ( a - b )
    def rev = fn shared io (): ju.Comparator of any? -> ( super(ju.Comparator).reversed() )
)
assert(MyComp().rev().compare(1, 5) > 0)
```

## BabbleInstance record value equals/hashCode vs class reference equals & custom toString

```babble
# skip wasm: not portable: Java package import: java.util
def V1 = record (x: int)
def V2 = record (x: int)
def Rf = class (def x: int) (
    private def _p = 9
    def toString = fn (): string -> ("R(" + this.x + ")")
)
def v = V1(1)
def vAny: any = v
assert(vAny != V2(1) and v != V1(2) and v == v and Rf(1) != Rf(1))
assert(string(Rf(5)) == "R(5)" and ju.Objects.equals(v, V1(1)))
assert(ju.List.of(v).hashCode() == ju.List.of(V1(1)).hashCode())
```

```diagnostic
warning[W0013]: Self-comparison using '==' ('v')
  --> <input>:12:41
   |
12 | assert(vAny != V2(1) and v != V1(2) and v == v and Rf(1) != Rf(1))
   |                                         ^^^^^^ both sides of '==' are identical
```

## BabbleInterface hierarchy and Values.fromJava round-trip

```babble
# skip wasm: not portable: Java package import: java.util
def IA = interface ( def p = fn () -> ( 10 ) )
def IB = interface extends IA, java.lang.Runnable ( def q = fn () -> ( 20 ) )
def IC = interface extends IB ()
def C = class () implements IC ( def run = fn () -> () )
def O = class ()
def x = dyn(C())
assert(x is IC and x is IB and x is IA and not (dyn(O()) is IA))
assert(x is java.lang.Runnable and not (x is java.io.Serializable))
```

```diagnostic
warning[W0004]: Redundant type test: IC is always IB
  --> <input>:10:20
   |
10 | assert(x is IC and x is IB and x is IA and not (dyn(O()) is IA))
   |                    ^^^^^^^ always true

warning[W0004]: Redundant type test: IC is always IA
  --> <input>:10:32
   |
10 | assert(x is IC and x is IB and x is IA and not (dyn(O()) is IA))
   |                                ^^^^^^^ always true
```

## Case 26

```babble
# skip wasm: not portable: Java package import: java.util
def IA = interface ()
def IB = interface extends IA, java.lang.Runnable ()
def Impl = class () implements IB ( def run = fn () -> () )
def im = Impl()
def jlist: mut ju.List of java.lang.Runnable = ju.ArrayList()
jlist.add(im)
assert(same(jlist.get(0), im))
```

## BabbleInterface 2-level extendsType

```babble
# skip wasm: not portable: Java package import: java.util
def Empty = interface ()
def SubEmpty = interface extends Empty ()
def HasDefault = interface ( def ok = fn (): int -> ( 1 ) )
def SubDefault = interface extends HasDefault, Empty ()
def Impl = class () implements SubDefault
assert(dyn(Impl()) is Empty and dyn(Impl()) is HasDefault and dyn(Impl()) is SubDefault)
assert(not (dyn(Impl()) is SubEmpty))
```

## Case 28

```babble
# skip wasm: not portable: Java package import: java.util
def SubOp = interface extends ju.function.UnaryOperator of int ()
def LImpl = class () implements SubOp ( def apply = fn (x: int): int -> ( x ) )
assert(dyn(LImpl()) is ju.function.Function)
```

## Case 29

```babble
# skip wasm: not portable: Java package import: java.util
def IRun = interface extends java.lang.Runnable ()
def Runner = class () implements IRun ( def run = fn () -> ( () ) )
def obj = (class () ( def x = 42 ))()
assert(dyn(Runner()) is java.lang.Runnable and dyn(Runner()) is IRun)
assert(not (dyn(Runner()) is java.io.Serializable) and obj.x == 42)
```

## BabbleInterface findDefault multi-parent & diamond

```babble
# skip wasm: not portable: Java package import: java.util
def ILeft = interface ( def leftM = fn (): int -> ( 1 ) )
def IRight = interface ( def rightM = fn (): int -> ( 2 ) )
def IChild = interface extends ILeft, IRight ()
def Impl = class () implements IChild ( def leftM = fn (): int -> ( 10 ) )
def c: IChild = Impl()
assert(c.leftM() == 10 and c.rightM() == 2)
assert(dyn(c) is ILeft and dyn(c) is IRight)
```

## Values.is on primitives, Java types, and any

```babble
# skip wasm: not portable: Java package import: java.util
assert(not (dyn(java.lang.StringBuilder()) is int))
assert(dyn(1) is int and dyn(1.5) is double and dyn("s") is string)
assert(dyn(true) is bool and dyn(java.lang.Integer.valueOf(1)) is java.lang.Number)
assert(not (dyn(null) is string) and not (dyn(null) is any) and dyn(false) is any)
```

## Values.hash and equality across boxed numeric types & huge doubles

```babble
# skip wasm: not portable: Java package import: java.util
def huge = 1.0 * 1000000000 * 1000000000 * 100
assert(VBox(java.lang.Long.valueOf(5)) == VBox(java.lang.Integer.valueOf(5)))
assert(VBox(1.0) == VBox(1) and VBox(1.5) == VBox(1.5) and VBox(huge) == VBox(huge))
```

## Case 33

```babble
# skip wasm: not portable: Java package import: java.util
def huge = 1.0 * 1000000000 * 1000000000 * 100
def xs = ju.List.of(VBox(java.lang.Long.valueOf(5)), VBox(java.lang.Short.valueOf("1")), VBox(java.lang.Byte.valueOf("2")), VBox(1.5), VBox(huge))
assert(xs.hashCode() == xs.hashCode())
```

## Operators.isIntegral (Long, Short, Byte, Float, huge Double)

```babble
# skip wasm: not portable: Java package import: java.util
def iL = dyn(java.lang.Long.valueOf("5"))
def iS = dyn(java.lang.Short.valueOf("5"))
def iB = dyn(java.lang.Byte.valueOf("5"))
def dF = dyn(java.lang.Float.valueOf("1.5"))
def huge = 1.0 * 100000000000000000000.0
assert(iL == iS and iS == iB and dF == dyn(1.5) and dyn(huge) == dyn(huge))
```

## Values.hash and equality with Float & Infinity

```babble
# skip wasm: not portable: Java package import: java.util
assert(VBox(java.lang.Float.valueOf("1.5")) == VBox(1.5))
assert(VBox(1.0 / 0.0) == VBox(1.0 / 0.0))
def xs = ju.List.of(VBox(java.lang.Float.valueOf("1.5")), VBox(1.0 / 0.0))
assert(xs.hashCode() == xs.hashCode())
```

## Case 36

```babble
# skip wasm: not portable: Java package import: java.util
def ch1 = java.lang.Character.valueOf(java.lang.StringBuilder("a").charAt(0))
def sb1 = java.lang.StringBuilder("a")
def sb2 = java.lang.StringBuilder("a")
assert(same(ch1, ch1) and same(sb1, sb1) and not same(sb1, sb2))
def fnRename: fn (x: int): int = fn (y = 0): int -> ( y + 1 )
assert(fnRename(x: 5) == 6)
```

## Operators union arithmetic and comparisons (routed through a parameter to prevent -O1 folding)

```babble
# skip wasm: not portable: Java package import: java.util
def pickNum = fn (flag: bool, x: int, y: double): int | double -> (
    if flag then ( x ) else ( y )
)
def a = pickNum(true, 2, 2.5)
def b = pickNum(false, 3, 3.5)
assert(a + b == 5.5 and a - b == -1.5 and a * b == 7.0)
assert(a < b and a <= b and b > a and b >= a and a != b)
```

## Error: Not comparable: dyn("a") and dyn(1)

```babble
dyn("a") < dyn(1)
```

```diagnostic
error[E0232]: Not comparable: dyn("a") and dyn(1)
  --> <input>:4:1
   |
 4 | dyn("a") < dyn(1)
   | ^^^^^^^^^^^^^^^^^
```

## Error: Not comparable: dyn(java.awt.Point(1,2)) and dyn(java.awt.Point(3,4))

```babble
dyn(java.awt.Point(1, 2)) < dyn(java.awt.Point(3, 4))
```

```diagnostic
error[E0232]: Not comparable: dyn(java.awt.Point(1,2)) and dyn(java.awt.Point(3,4))
  --> <input>:4:1
   |
 4 | dyn(java.awt.Point(1, 2)) < dyn(java.awt.Point(3, 4))
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Not comparable: a and b

```babble
def a: any = java.lang.Object()
def b: any = java.lang.Object()
a < b
```

```diagnostic
error[E0232]: Not comparable: a and b
  --> <input>:6:1
   |
 6 | a < b
   | ^^^^^
```

## Error: Not a number: dyn(true)

```babble
dyn(true) + dyn(1)
```

```diagnostic
error[E0208]: Not a number: dyn(true)
  --> <input>:4:1
   |
 4 | dyn(true) + dyn(1)
   | ^^^^^^^^^

error[E0208]: Not a number: dyn(1)
  --> <input>:4:13
   |
 4 | dyn(true) + dyn(1)
   |             ^^^^^^
```

## Error: Not a number: dyn("a")

```babble
dyn("a") - dyn("b")
```

```diagnostic
error[E0208]: Not a number: dyn("a")
  --> <input>:4:1
   |
 4 | dyn("a") - dyn("b")
   | ^^^^^^^^

error[E0208]: Not a number: dyn("b")
  --> <input>:4:12
   |
 4 | dyn("a") - dyn("b")
   |            ^^^^^^^^
```

## BabbleType static read/write and private static member access

```babble
# skip wasm: not portable: Java package import: java.util
def C = class (def x: int) (
    private def secret = 99
    def m = fn (): int -> ( this.secret - 98 )
) static (
    private def sp = 7
    private var sv = 10
    def setSv = fn io (v: int) -> ( this.sv = v )
    def getSv = fn volatile (): int -> ( this.sv )
    def sm = fn (): int -> ( this.sp )
)
C.setSv(25)
assert(C.getSv() == 25 and C.sm() == 7 and C(3).m() == 1)
```

## 1-arg toString does not override 0-arg toString; Java default method on BabbleInstance

```babble
# skip wasm: not portable: Java package import: java.util
def V = record (x: int) ( def toString = fn (unused: int): string -> ( "hi" ) )
def Comp = class () implements ju.Comparator of int ( def compare = fn (a: int, b: int): int -> ( a - b ) )
assert(string(V(4)) == "V(x: 4)" and Comp().reversed().compare(1, 5) > 0)
```

## BoundMethod.equals across same, equal receiver+fn, different receiver, different fn, non-BoundMethod

```babble
# skip wasm: not portable: Java package import: java.util
def C = class (def n: int) (
    def m1 = fn (): int -> ( this.n )
    def m2 = fn (): int -> ( this.n + 1 )
)
def a = C(1)
def b = C(2)
def am = a.m1
def amAny: any = am
assert(am == am and am == a.m1 and am != b.m1 and am != a.m2 and amAny != "x")
```

```diagnostic
warning[W0013]: Self-comparison using '==' ('am')
  --> <input>:12:8
   |
12 | assert(am == am and am == a.m1 and am != b.m1 and am != a.m2 and amAny != "x")
   |        ^^^^^^^^ both sides of '==' are identical
```

## JavaClass, JavaObject equals/toString, array length, Java field write

```babble
# skip wasm: not portable: Java package import: java.util
def o = java.lang.Object()
def pt = java.awt.Point(1, 2)
pt.x = 7
def arr = java.lang.String("ab").toCharArray()
assert(o == o and o != java.lang.Object() and pt.x == 7 and arr.size() == 2)
def strCls: any = java.lang.String
assert(java.lang.String == java.lang.String and strCls != java.lang.Integer)
assert(string(java.awt.Point(3, 4)) == "java.awt.Point[x=3,y=4]")
```

```diagnostic
warning[W0013]: Self-comparison using '==' ('o')
  --> <input>:8:8
   |
 8 | assert(o == o and o != java.lang.Object() and pt.x == 7 and arr.size() == 2)
   |        ^^^^^^ both sides of '==' are identical

warning[W0013]: Self-comparison using '==' ('java.lang.String')
  --> <input>:10:8
   |
10 | assert(java.lang.String == java.lang.String and strCls != java.lang.Integer)
   |        ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ both sides of '==' are identical
```

## Values.hash in Java HashMap with double, NaN, Point, and Object

```babble
# skip wasm: not portable: Java package import: java.util
def o = java.lang.Object()
def pt = java.awt.Point(1, 2)
def tbl: mut ju.Map of (mut shared any, string) = ju.HashMap()
tbl.put(1.0, "one"); tbl.put(0.0 / 0.0, "nan"); tbl.put(pt, "pt"); tbl.put(o, "obj")
assert(tbl.get(1.0) == "one" and tbl.get(pt) == "pt" and tbl.get(o) == "obj")
```

## Error: Member used before definition: late

```babble
# skip wasm: not portable: Java package import: java.util
def C = class () static (
    def readLate = fn (): int -> ( this.late )
    def r = this.readLate()
    def late: int = 5
)
C.r
```

```error
Member used before definition: late
```

## Error: Member used before definition: late (2)

```babble
# skip wasm: not portable: Java package import: java.util
def LateRef = class () (
    def readLate = fn (): string -> ( this.late )
    def r = this.readLate()
    def late: string = "hi"
)
LateRef()
```

```error
Member used before definition: late
```

## Error: Member used before definition: b

```babble
# skip wasm: not portable: Java package import: java.util
def C = class () (
    def getB = fn (): int -> ( this.b )
    def a: int = this.getB()
    def b = 1
)
C()
```

```error
Member used before definition: b
```

## Error: Name used before definition: C

```babble
# skip wasm: not portable: Java package import: java.util
def C = class () static (
    def getB = fn (): int -> ( C.b )
    def a: int = C.getB()
    def b = 1
)
C.a
```

```error
Name used before definition: C
```

## ArraySupport.deepEquals across int, double, long, and bool arrays

```babble
# skip wasm: not portable: Java package import: java.util
assert(dyn((array of int).of(1, 2)) == dyn((array of int).of(1, 2)))
assert(dyn((array of double).of(1.5)) == dyn((array of double).of(1.5)))
assert(dyn((array of long).of(long(5))) == dyn((array of long).of(long(5))))
assert(dyn((array of bool).of(true)) == dyn((array of bool).of(true)))
```

## ArraySupport.deepEquals across byte, short, float, and char arrays

```babble
# skip wasm: not portable: Java package import: java.util
assert(dyn((array of byte).of(byte(3))) == dyn((array of byte).of(byte(3))))
assert(dyn((array of short).of(short(4))) == dyn((array of short).of(short(4))))
assert(dyn((array of float).of(float(1.5))) == dyn((array of float).of(float(1.5))))
assert(dyn((array of char).of(char("a"))) == dyn((array of char).of(char("a"))))
```

## ArraySupport.deepEquals mismatch across distinct primitive array types and null

```babble
# skip wasm: not portable: Java package import: java.util
assert(dyn((array of int).of(1)) != dyn((array of double).of(1.0)))
assert(dyn((array of long).of(long(1))) != dyn((array of byte).of(byte(1))))
assert(dyn((array of short).of(short(1))) != dyn((array of float).of(float(1.0))))
assert(dyn((array of int).of(1)) != dyn(null) and dyn(null) != dyn((array of int).of(1)))
```

## ArraySupport.deepToString on long, bool, short, and float arrays

```babble
# skip wasm: not portable: Java package import: java.util
assert(string((array of long).of(long(1), long(2))) == "[1, 2]")
assert(string((array of bool).of(true, false)) == "[true, false]")
assert(string((array of short).of(short(3))) == "[3]")
assert(string((array of float).of(float(1.5))) == "[1.5]")
```

## Values.hash and ArraySupport.deepHashCode on char arrays in a record key

```babble
# skip wasm: not portable: Java package import: java.util
def ca = (array of char).of(char("a"), char("b"))
def tbl: mut ju.Map of (VBox, string) = ju.HashMap()
tbl.put(VBox(freeze(ca)), "ok")
assert(tbl.get(VBox((array of char).of(char("a"), char("b")))) == "ok")
```

## ArraySupport.from primitive arraycopy fast path, widenBoxedNumeric (Long), and ArraySupport.get

```babble
# skip wasm: not portable: Java package import: java.util
def src = (array of int).of(10, 20)
def copy = (array of int)(from: src)
assert(copy == src and not same(copy, src))
def longs = (array of long)(from: list.of(1, 2))
assert(longs.get(0) == long(1) and longs.get(1) == long(2))
assert((array of double).of(2.5).get(0) == 2.5)
assert((array of byte).of(byte(7)).get(0) == byte(7))
assert((array of char).of(char("z")).get(0) == char("z"))
```

## Operators union arithmetic across byte, short, long, float, and double

```babble
# skip wasm: not portable: Java package import: java.util
def op = fn (a: byte | short | int | long | float | double, b: byte | short | int | long | float | double): double -> (
    double((a + b) - (a - b) + (a * b) / b)
)
assert(op(byte(2), short(3)) == 8.0 and op(short(2), long(4)) == 10.0)
assert(op(long(2), float(4.0)) == 10.0 and op(float(2.0), byte(4)) == 10.0)
assert(op(float(2.0), short(4)) == 10.0 and op(float(2.0), 4.0) == 10.0)
```

## CoreCollections empty sortedset, set(from: ...), and sortedset(from: ...)

```babble
# skip wasm: not portable: Java package import: java.util
def ss: mut sortedset of int = sortedset()
ss.add(3); ss.add(1)
assert(ss.size() == 2 and ss.first() == 1)
def s: set of int = set(from: list.of(2, 1, 2))
assert(s.size() == 2 and s.contains(1) and s.contains(2))
```
