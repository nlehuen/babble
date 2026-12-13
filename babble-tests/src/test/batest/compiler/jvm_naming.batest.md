# JVM naming: the Java packages, classes, and members Babble modules compile to

References: `BIP065-D1` (member names), `BIP065-D7` (packages, holders, nests), `BIP040`
(constructors), `BIP056` (enums); targets `BabbleCompiler.modulePackage` / `className`,
`JvmMethodNames`, `HirEmitter`, `ClassGen`, `InterfaceGen`, `EnumClassGen`.

Each case runs a script that uses one kind of entity of `geo.ba`, and its `jvm` block lists the
names the JVM backend gave that entity, `javap`-style (`JvmNamesListing`). Summary of the rules:

|                           Babble                           |                                  Java                                  |
|------------------------------------------------------------|------------------------------------------------------------------------|
| module `geo.ba`                                            | package `babble.geo`, holder class `GeoBa`, one nest hosted by `GeoBa` |
| top-level `interface`, `record`, `class`, `enum`, `object` | top-level class of the same name in the module's package               |
| capture-free top-level function                            | `public static` method of the holder, same name                        |
| `static (...)` method on a type                            | `public static` method on its owning type (capture-free when pure)     |
| function that makes a closure, lambda                      | holder method with a closure prefix; lambda `lambda$<enclosing>$<idx>` |
| default parameter values                                   | one method with a trailing `int` mask of the arguments passed          |
| overload alternatives                                      | Java overloads of one name; `<name>$<idx>` when the erasures collide   |
| method named like a reserved `Object` method               | `m$<name>`                                                             |
| header constructor / extra `init`                          | constructor `<Name>(...)` / static factory `$new$<idx>(...)`           |
| type or named `object` declared inside a function          | `<Name>$<idx>` (`object$<idx>` when anonymous)                         |
| script without a module key                                | `org.babblelang.generated.script_N.ScriptBa`                           |

```babble
;; babble module=geo.ba large="one module holding every kind of entity whose JVM name the cases show"
export def Shape = interface (
    def area: fn (): double
    def describe = fn (): string -> ("area " + this.area())
)

export def Rect = record (w: double, h: double) implements Shape (
    def area = fn (): double -> (this.w * this.h)
    def scale = overload (
        fn (k: double): Rect -> (Rect(this.w * k, this.h * k)),
        fn (r: Rect): Rect -> (Rect(this.w * r.w, this.h * r.h))
    )
    def wait = fn (): int -> (0)
) static (
    def unit = fn (): Rect -> (Rect(1.0, 1.0))
)

export def Counter = class (start: int) (
    var n = start
    init (s: string) -> (this(s.length()))
    def bump = fn mut (): int -> (
        this.n += 1
        this.n
    )
)

export def Color = enum (
    def Red
    def Green
)

export def total = fn (a: Shape, b: Shape): double -> (a.area() + b.area())
export def adder = fn (k: int): fn (int): int -> (fn (x: int): int -> (x + k))
export def greet = fn (name: string, hi: string = "Hello"): string -> (hi + ", " + name)
export def first = overload (
    fn (xs: list of int): int -> (xs.get(0)),
    fn (xs: list of string): int -> (xs.get(0).length())
)
export def square = fn (s: double): Shape -> (
    def Square = record (s: double) implements Shape (
        def area = fn (): double -> (this.s * this.s)
    )
    Square(s)
)
export def nothing = object implements Shape (
    def area = fn (): double -> (0.0)
)
```

## A module is a package, a holder class, and a nest

```babble
;; skip interpreter-lean: virtual modules
def geo = import("geo.ba")
assert(geo.total(geo.Rect(1.0, 2.0), geo.square(3.0)) == 11.0)
```

```jvm
;; jvm -O0,-O1,-O2 top-level in=geo.ba
package babble.geo
nest GeoBa: Shape Rect Counter Color Square$0 nothing
public final class GeoBa
public interface Shape
public final class Rect implements Shape
public final class Counter
public enum Color
public final class Square$0 implements Shape
public final class nothing implements Shape
```

## Top-level functions are static methods of the holder

```babble
;; skip interpreter-lean: virtual modules
def geo = import("geo.ba")
assert(geo.adder(10)(5) == 15)
assert(geo.greet("Ada") == "Hello, Ada")
assert(geo.greet("Ada", "Hi") == "Hi, Ada")
assert(geo.first(list(7)) == 7)
assert(geo.first(list("abc")) == 3)
```

```jvm
;; jvm -O0,-O1,-O2 class=GeoBa in=geo.ba
public final class GeoBa
  static Object run(ScriptRuntime, Namespace)
  public static double total(Shape, Shape)
  public static Object adder(CompiledFunction, Object, int)
  public static String greet(String, String, int)
  public static int first(Object)
  public static int first$1(Object)
  public static Shape square(CompiledFunction, Object, double)
  static Object cls$0$nothing(BabbleClass, Object, Object[], String[], CallSite)
  private static synthetic int lambda$adder$4(CompiledFunction, Object, int)
```

## An interface is a Java interface and its body a default method

```babble
;; skip interpreter-lean: virtual modules
def geo = import("geo.ba")
assert(geo.Rect(2.0, 3.0).describe() == "area 6.0")
```

```jvm
;; jvm -O0,-O1,-O2 class=Shape in=geo.ba
public interface Shape
  public abstract double area()
  public default String describe()
```

## A record is a final class with final fields and static methods

```babble
;; skip interpreter-lean: virtual modules
def geo = import("geo.ba")
def r = geo.Rect(1.0, 2.0)
assert(r.scale(2.0) == geo.Rect(2.0, 4.0))
assert(r.scale(r) == geo.Rect(1.0, 4.0))
assert(r.wait() == 0)
assert(geo.Rect.unit() == geo.Rect(1.0, 1.0))
```

```jvm
;; jvm -O0,-O1,-O2 class=Rect in=geo.ba
public final class Rect implements Shape
  public final double w
  public final double h
  public Rect(double, double)
  public boolean equals(Object)
  public int hashCode()
  public double area()
  public Rect scale(double)
  public Rect scale(Rect)
  public int m$wait()
  public static Rect unit()
  public bridge synthetic String describe()
  public String toString()
```

## A class keeps its var fields mutable and its init constructors as factories

```babble
;; skip interpreter-lean: virtual modules
def geo = import("geo.ba")
def c = geo.Counter("ab")
assert(c.bump() == 3)
assert(geo.Counter(5).bump() == 6)
```

```jvm
;; jvm -O0,-O1,-O2 class=Counter in=geo.ba
public final class Counter
  public int n
  public boolean equals(Object)
  public int bump()
  public Counter(int)
  public String toString()
  public static Counter $new$1(String)
```

## An enum is a java.lang.Enum

```babble
;; skip interpreter-lean: virtual modules
def geo = import("geo.ba")
assert(geo.Color.Green.ordinal == 1)
assert(geo.Color.Red.name == "Red")
```

```jvm
;; jvm -O0,-O1,-O2 class=Color in=geo.ba
public enum Color
  public static final Color Red
  public static final Color Green
  private static final synthetic Color[] $VALUES
  public static final synthetic java.util.List $VALUES_LIST
  private Color(String, int)
  static {}
  public static Color[] values()
  public static Color valueOf(String)
  public java.util.List enumValues()
  public static java.util.List m$values()
  public static Color m$valueOf(String)
  public static synthetic void $bindRuntime(BabbleClass)
  public static synthetic void $registerStatics(BabbleClass)
```

## A type declared inside a function is numbered

```babble
;; skip interpreter-lean: virtual modules
def geo = import("geo.ba")
assert(geo.square(3.0).area() == 9.0)
```

```jvm
;; jvm -O0,-O1,-O2 class=Square$0 in=geo.ba
public final class Square$0 implements Shape
  public final double s
  public Square$0(BabbleClass, double)
  public boolean equals(Object)
  public int hashCode()
  public double area()
  public bridge synthetic String describe()
  public String toString()
```

## A top-level object literal takes its binding name

```babble
;; skip interpreter-lean: virtual modules
def geo = import("geo.ba")
assert(geo.nothing.describe() == "area 0.0")
```

```jvm
;; jvm -O0,-O1,-O2 class=nothing in=geo.ba
public final class nothing implements Shape
  public Object area
  public nothing(BabbleClass)
  public boolean equals(Object)
  public double area()
  public bridge synthetic String describe()
  public String toString()
```

## Local named and anonymous object literals are numbered

```babble
;; babble module=local_obj.ba
export def HasVal = interface (
    def val: fn (): int
)
export def makeNamed = fn (x: int): HasVal -> (
    def item = object implements HasVal (
        def val = fn (): int -> (x)
    )
    item
)
export def makeAnon = fn (y: int): HasVal -> (
    object implements HasVal (
        def val = fn (): int -> (y)
    )
)
```

```babble
;; skip interpreter-lean: virtual modules
def m = import("local_obj.ba")
assert(m.makeNamed(7).val() == 7)
assert(m.makeAnon(9).val() == 9)
```

```jvm
;; jvm -O0,-O1,-O2 top-level in=local_obj.ba
package babble.local_obj
nest LocalObjBa: HasVal item$0 object$1
public final class LocalObjBa
public interface HasVal
public final class item$0 implements HasVal
public final class object$1 implements HasVal
```

## Static methods on interfaces resolve collisions on the owning interface

```babble
;; babble module=iface_statics.ba
export def Iface = interface (
    def ping: fn (int): int
) static (
    def helper = fn (x: int): int -> (x + 1)
    def ping = fn (x: int): int -> (x + 2)
    def wait = fn (): int -> (3)
    def mix = overload (
        fn (a: int): int -> (a + 10),
        fn (b: string): int -> (b.length()),
        fn (xs: list of int): int -> (xs.size()),
        fn (ys: list of string): int -> (ys.size() + 1)
    )
)
```

```babble
;; skip interpreter-lean: virtual modules
def i = import("iface_statics.ba")
assert(i.Iface.helper(4) == 5)
assert(i.Iface.ping(4) == 6)
assert(i.Iface.wait() == 3)
assert(i.Iface.mix(1) == 11)
assert(i.Iface.mix("ab") == 2)
assert(i.Iface.mix(list(1, 2)) == 2)
assert(i.Iface.mix(list("x")) == 2)
```

```jvm
;; jvm -O0,-O1,-O2 class=Iface in=iface_statics.ba
public interface Iface
  public static int helper(int)
  public static int ping$0(int)
  public static int m$wait()
  public static int mix(int)
  public static int mix(String)
  public static int mix(Object)
  public static int mix$3(Object)
  public abstract int ping(int)
```

## Static methods on classes and capturing local classes resolve collisions on the owning class

```babble
;; babble module=class_statics.ba
def Iface = interface (
    def ping: fn (int): int
)
export def Box = class (def v: int) implements Iface (
    def ping = fn (x: int): int -> (this.v + x)
    def sameSig = fn (x: int): int -> (x)
) static (
    def sameSig = fn (x: int): int -> (x + 5)
    def toString = fn (): string -> ("Box")
    def wait = fn (): int -> (4)
    def make = overload (
        fn (a: int): Box -> (Box(a)),
        fn (a: list of int): Box -> (Box(a.size())),
        fn (a: list of string): Box -> (Box(a.size() + 10))
    )
)
export def cap = fn (k: int): int -> (
    def Local = class () () static (
        def get = fn (): int -> (k)
    )
    Local.get()
)
```

```babble
;; skip interpreter-lean: virtual modules
def s = import("class_statics.ba")
assert(s.Box.sameSig(3) == 8)
assert(s.Box.toString() == "Box")
assert(s.Box.wait() == 4)
assert(s.Box.make(2).v == 2)
assert(s.Box.make(list(1, 2)).v == 2)
assert(s.Box.make(list("a")).v == 11)
assert(s.cap(42) == 42)
```

```jvm
;; jvm -O0,-O1,-O2 class=Box in=class_statics.ba
public final class Box implements Iface
  public final int v
  public boolean equals(Object)
  public int ping(int)
  public int sameSig(int)
  public Box(int)
  public static int sameSig$0(int)
  public static String m$toString()
  public static int m$wait()
  public static Box make(int)
  public static Box make(Object)
  public static Box make$2(Object)
  public String toString()
```

```jvm
;; jvm -O0,-O1,-O2 class=Local$0 in=class_statics.ba
public final class Local$0
  public boolean equals(Object)
  public Local$0(BabbleClass)
  public static int get(CompiledFunction, Object)
  public String toString()
```

## Static methods on enums escape Enum and constant collisions

```babble
;; babble module=enum_statics.ba
export def Kind = enum (
    def A
    def B
) static (
    def enumValues = fn (): int -> (2)
    def ordinal = fn (): int -> (3)
    def name = fn (): string -> ("Kind")
    def toString = fn (): string -> ("KindStr")
    def pick = fn (b: bool): Kind -> (if b then (A) else (B))
)
```

```babble
;; skip interpreter-lean: virtual modules
def e = import("enum_statics.ba")
assert(e.Kind.enumValues() == 2)
assert(e.Kind.ordinal() == 3)
assert(e.Kind.name() == "Kind")
assert(e.Kind.toString() == "KindStr")
assert(e.Kind.pick(true) == e.Kind.A)
```

```jvm
;; jvm -O0,-O1,-O2 class=Kind in=enum_statics.ba
public enum Kind
  public static final Kind A
  public static final Kind B
  private static final synthetic Kind[] $VALUES
  public static final synthetic java.util.List $VALUES_LIST
  private Kind(String, int)
  static {}
  public static Kind[] values()
  public static Kind valueOf(String)
  public java.util.List enumValues()
  public static java.util.List m$values()
  public static Kind m$valueOf(String)
  public static synthetic void $bindRuntime(BabbleClass)
  public static synthetic void $registerStatics(BabbleClass)
  public static int em$enumValues()
  public static int em$ordinal()
  public static String em$name()
  public static String m$toString()
  public static Kind pick(boolean)
```

## A script is ScriptBa in a numbered generated package

```babble
def twice = fn (x: int): int -> (2 * x)
assert(twice(21) == 42)
```

```jvm
;; jvm -O0,-O1,-O2 module
package org.babblelang.generated.script_N

public final class ScriptBa
  static Object run(ScriptRuntime, Namespace)
  public static int twice(int)
```

## Package segments are sanitized into Java identifiers

```babble
;; babble module=my-lib/for.ba
export def id = fn (x: int): int -> (x)
```

```babble
;; skip interpreter-lean: virtual modules
assert(import("my-lib/for.ba").id(3) == 3)
```

```jvm
;; jvm -O0,-O1,-O2 module in=my-lib/for.ba
package babble.my_lib.for_

public final class ForBa
  static Object run(ScriptRuntime, Namespace)
  public static int id(int)
```

## A type named like the holder moves the holder to a dollar name

```babble
;; babble module=clash.ba
export def ClashBa = record (k: int) ()
```

```babble
;; skip interpreter-lean: virtual modules
assert(import("clash.ba").ClashBa(1).k == 1)
```

```jvm
;; jvm -O0,-O1,-O2 top-level in=clash.ba
package babble.clash
nest ClashBa$: ClashBa
public final class ClashBa$
public final class ClashBa
```

## Capture-free static block methods omit CompiledFunction and Object

```babble
;; babble module=sstatic.ba
export def Pair = record (a: int, b: int) () static (
    def make = overload (
        fn (x: int): Pair -> (this(x, x)),
        fn (x: int, y: int, bias: int = 0): Pair -> (this(x + bias, y + bias))
    )
    def tag = 7
    def withTag = fn (x: int): Pair -> (this(x, this.tag))
)
```

```babble
;; skip interpreter-lean: virtual modules; unsupported: 'overload'
def ss = import("sstatic.ba")
def f = ss.Pair.make
assert(ss.Pair.make(3) == ss.Pair(3, 3))
assert(ss.Pair.make(2, 4, 1) == ss.Pair(3, 5))
assert(f(5) == ss.Pair(5, 5) and f(1, 2) == ss.Pair(1, 2))
assert(ss.Pair.withTag(9) == ss.Pair(9, 7))
```

```jvm
;; jvm -O0,-O1,-O2 class=SstaticBa in=sstatic.ba
public final class SstaticBa
  static Object run(ScriptRuntime, Namespace)
```

```jvm
;; jvm -O0,-O1,-O2 class=Pair in=sstatic.ba
public final class Pair
  public final int a
  public final int b
  public Pair(int, int)
  public boolean equals(Object)
  public int hashCode()
  public static Pair make(int)
  public static Pair make(int, int, int, int)
  public static Pair withTag(CompiledFunction, Object, int)
  public String toString()
```

## Invariant exports of a mixed module hoist BabbleClass while per-eval exports keep it

```babble
;; babble module=mixmod.ba
export def Measurable = interface (def measure: fn (): double)
export def Pt = record (a: double, b: double) ()
export def log: mut list of string = list of string ()
```

```babble
;; babble module=usemix.ba
def math = import("std/math")
def Rng = import("std/sys").Lcg32
def mix = import("mixmod.ba")
export def NormVec = record (x: double, y: double) implements mix.Measurable (
    def measure = fn (): double -> (
        math.hypot(this.x, this.y) + mix.Pt(1.0, 2.0).a + (if Rng(7).nextInt() != 0 then (1.0) else (0.0))
    )
)
export def LogBox = record (t: string) (
    def push = fn io (): int -> (mix.log.add(this.t); mix.log.size())
)
```

```babble
;; skip interpreter-lean: virtual modules
def u = import("usemix.ba")
assert(u.NormVec(3.0, 4.0).measure() == 7.0 and u.LogBox("a").push() == 1)
```

```jvm
;; jvm -O0,-O1,-O2 class=NormVec in=usemix.ba
public final class NormVec implements babble.mixmod.Measurable
  public final double x
  public final double y
  public NormVec(double, double)
  public boolean equals(Object)
  public int hashCode()
  public double measure()
  public String toString()
```

```jvm
;; jvm -O0,-O1,-O2 class=LogBox in=usemix.ba
public final class LogBox
  public final String t
  public LogBox(BabbleClass, String)
  public boolean equals(Object)
  public int hashCode()
  public int push()
  public String toString()
```

## A top-level object named like the holder moves the holder to a dollar name

```babble
;; babble module=clash_obj.ba
export def ClashObjBa = object (
    def k = 7
)
```

```babble
;; skip interpreter-lean: virtual modules
assert(import("clash_obj.ba").ClashObjBa.k == 7)
```

```jvm
;; jvm -O0,-O1,-O2 top-level in=clash_obj.ba
package babble.clash_obj
nest ClashObjBa$: ClashObjBa
public final class ClashObjBa$
public final class ClashObjBa
```
