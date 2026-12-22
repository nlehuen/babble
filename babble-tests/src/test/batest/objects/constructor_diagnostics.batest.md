# Constructors (`init`): static diagnostics and negative specifications

References: `BIP040` §5.6 (complete diagnostic catalog).

```babble
# babble module=priv_ctor.ba
export def Secret = class () (
    def x: int
    private init (x: int) -> (this.x = x)
)
```

```skip
babblebabble: expects a front-end error
```

## Init outside a class, record, or object body

```babble
# skip interpreter-lean: expects a front-end error
init (1)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0403]: init is only allowed in a class, record, or object body
  --> <input>:1
   |
 1 | init (1)
   | ^^^^^^^^
```

## Bare executable statement in a class body

```babble
# skip interpreter-lean: expects a front-end error
def C = class (x: int) (
    assert(x > 0)
)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0403]: Executable statements in a class body must be inside an init block
  --> <input>:2
   |
 2 |     assert(x > 0)
   |     ^^^^^^^^^^^^^
```

## Bare executable statement in a record body

```babble
# skip interpreter-lean: expects a front-end error
def R = record (x: int) (
    assert(x > 0)
)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0403]: Executable statements in a record body must be inside an init block
  --> <input>:2
   |
 2 |     assert(x > 0)
   |     ^^^^^^^^^^^^^
```

## Bare executable statement in an object body

```babble
# skip interpreter-lean: expects a front-end error
def O = object (
    assert(true)
)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0403]: Executable statements in an object body must be inside an init block
  --> <input>:2
   |
 2 |     assert(true)
   |     ^^^^^^^^^^^^
```

## Uninitialized field requires a type annotation

```babble
# skip interpreter-lean: expects a front-end error
def C = class () (
    def x
    init (this.x = 1)
)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0201]: Uninitialized field requires a type annotation: x
  --> <input>:2
   |
 2 |     def x
   |     ^^^^^
```

## Uninitialized field in a class with no init

```babble
# skip interpreter-lean: expects a front-end error
def C = class () (
    def x: int
)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0403]: Field requires an initializer or an init constructor: x
  --> <input>:2
   |
 2 |     def x: int
   |     ^^^^^^^^^^
```

## Duplicate parameterless init initializer

```babble
# skip interpreter-lean: expects a front-end error
def C = class () (
    init (assert(true))
    init (assert(true))
)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0102]: Duplicate init initializer
  --> <input>:3
   |
 3 |     init (assert(true))
   |     ^^^^^^^^^^^^^^^^^^^
```

## Mixing parameterless init with explicit init on empty class header

```babble
# skip interpreter-lean: expects a front-end error
def C = class () (
    def x: int
    init (this.x = 1)
    init (v: int) -> (this.x = v)
)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0403]: Cannot mix parameterless init block with explicit init constructors on an empty class header
  --> <input>:3
   |
 3 |     init (this.x = 1)
   |     ^^^^^^^^^^^^^^^^^
```

## Parameterized init in object literal

```babble
# skip interpreter-lean: expects a front-end error
def O = object (
    init (x: int) -> (assert(x > 0))
)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0403]: object literals cannot have parameterized init constructors
  --> <input>:2
   |
 2 |     init (x: int) -> (assert(x > 0))
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Private init in object literal

```babble
# skip interpreter-lean: expects a front-end error
def O = object (
    private init (assert(true))
)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0230]: private is not allowed on object init
  --> <input>:2
   |
 2 |     private init (assert(true))
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Init in interface

```babble
# skip interpreter-lean: expects a front-end error
def I = interface (
    init (assert(true))
)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0403]: An interface cannot declare an init constructor
  --> <input>:2
   |
 2 |     init (assert(true))
   |     ^^^^^^^^^^^^^^^^^^^
```

## Calling private init from outside its class

```babble
# skip interpreter-lean: expects a front-end error
def C = class () (
    def x: int
    private init (x: int) -> (this.x = x)
)
def c = C(1)
```

```diagnostic
error[E0211]: Constructor is private: C
  --> <input>:5:9
   |
 5 | def c = C(1)
   |         ^^^^
```

## Calling cross-module private init from outside its class

```babble
# skip interpreter-lean: virtual modules
def m = import("priv_ctor.ba")
def s = m.Secret(1)
```

```diagnostic
error[E0211]: Constructor is private: Secret
  --> <input>:2:9
   |
 2 | def s = m.Secret(1)
   |         ^^^^^^^^^^^
```

## Accessing init as a member on instance or class fails

```babble
def C = class () (
    def x: int
    init (this.x = 1)
)
def c = C()
c.init
```

```diagnostic
error[E0210]: No such member: init
  --> <input>:6:1
   |
 6 | c.init
   | ^^^^^^
```

## Using this before delegating constructor call

```babble
# skip interpreter-lean: expects a front-end error
def C = class (def x: int) (
    init (a: int, b: int) -> (
        def prev = this.x
        this(a + b)
    )
)
```

```diagnostic
error[E0201]: Cannot use this before delegating constructor call
  --> <input>:3:20
   |
 3 |         def prev = this.x
   |                    ^^^^
```

## Secondary init constructor fails to delegate

```babble
# skip interpreter-lean: expects a front-end error
def C = class (def x: int) (
    init (a: int, b: int) -> (
        assert(a + b > 0)
    )
)
```

```diagnostic
error[E0403]: Secondary init constructor must delegate to this(...)
  --> <input>:2:5
   |
 2 | |     init (a: int, b: int) -> (
 3 | |         assert(a + b > 0)
 4 | |     )
   | |^
```

## Mixed delegating and non-delegating paths

```babble
# skip interpreter-lean: expects a front-end error
def C = class () (
    def x: int
    init (a: int) -> (this.x = a)
    init (a: int, flag: bool) -> (
        if flag then (this(a)) else (this.x = a)
    )
)
```

```diagnostic
error[E0201]: Constructor must either delegate on all paths or initialize fields directly
  --> <input>:5:23
   |
 5 |         if flag then (this(a)) else (this.x = a)
   |                       ^^^^^^^
```

## Delegation inside a loop

```babble
# skip interpreter-lean: expects a front-end error
def C = class (def x: int) (
    init (a: int, b: int) -> (
        while a > 0 do (this(b))
    )
)
```

```diagnostic
error[E0201]: Delegating constructor call cannot appear inside a loop or closure
  --> <input>:3:25
   |
 3 |         while a > 0 do (this(b))
   |                         ^^^^^^^
```

## Delegation inside a closure

```babble
# skip interpreter-lean: expects a front-end error
def C = class (def x: int) (
    init (a: int, b: int) -> (
        def f = fn () -> (this(a + b))
        f()
    )
)
```

```diagnostic
error[E0106]: this is not callable
  --> <input>:3:27
   |
 3 |         def f = fn () -> (this(a + b))
   |                           ^^^^^^^^^^^

error[E0201]: Delegating constructor call cannot appear inside a loop or closure
  --> <input>:3:27
   |
 3 |         def f = fn () -> (this(a + b))
   |                           ^^^^^^^^^^^
```

## Cyclic constructor delegation

```babble
# skip interpreter-lean: expects a front-end error
def C = class () (
    def x: int
    init (a: int) -> (this(a, 1))
    init (a: int, b: int) -> (this(a + b))
)
```

```diagnostic
error[E0403]: Cyclic constructor delegation
  --> <input>:4:31
   |
 4 |     init (a: int, b: int) -> (this(a + b))
   |                               ^^^^^^^^^^^
```

## Field not initialized on all normal paths

```babble
# skip interpreter-lean: expects a front-end error
def C = class (flag: bool) (
    def x: int
    init (
        if flag then (this.x = 1)
    )
)
```

```diagnostic
error[E0401]: Field may not be initialized by init: x
  --> <input>:1:9
   |
 1 | | def C = class (flag: bool) (
 2 | |     def x: int
 3 | |     init (
 4 | |         if flag then (this.x = 1)
 5 | |     )
 6 | | )
   | |^
```

## Reading field before initialization

```babble
# skip interpreter-lean: expects a front-end error
def C = class () (
    def x: int
    def y: int
    init (
        this.y = this.x + 1
        this.x = 2
    )
)
```

```diagnostic
error[E0401]: Field used before initialization: x
  --> <input>:5:18
   |
 5 |         this.y = this.x + 1
   |                  ^^^^^^
```

## Reassigning a def field in init

```babble
# skip interpreter-lean: expects a front-end error
def C = class () (
    def x: int
    init (
        this.x = 1
        this.x = 2
    )
)
```

```diagnostic
error[E0402]: Cannot assign to def field: x
  --> <input>:5:9
   |
 5 |         this.x = 2
   |         ^^^^^^^^^^
```

## Assigning a def field inside a loop in init

```babble
# skip interpreter-lean: expects a front-end error
def C = class (n: int) (
    def x: int
    init (
        var i = 0
        while i < n do (this.x = i; i += 1)
    )
)
```

```diagnostic
error[E0201]: Cannot assign to def field in a loop: x
  --> <input>:5:25
   |
 5 |         while i < n do (this.x = i; i += 1)
   |                         ^^^^^^^^^^
```

## Assigning a def field inside a closure in init

```babble
# skip interpreter-lean: expects a front-end error
def C = class () (
    def x: int = 1
    init (
        def f = fn () -> (this.x = 2)
        f()
    )
)
```

```diagnostic
error[E0201]: Cannot assign to def member: x
  --> <input>:4:27
   |
 4 |         def f = fn () -> (this.x = 2)
   |                           ^^^^^^^^^^
```

## Calling method on this before all fields are initialized

```babble
# skip interpreter-lean: expects a front-end error
def C = class () (
    def x: int
    init (
        def v = this.get()
        this.x = v
    )
    def get = fn (): int -> (1)
)
```

```diagnostic
error[E0201]: Cannot use this before all fields are initialized
  --> <input>:4:17
   |
 4 |         def v = this.get()
   |                 ^^^^^^^^^^
```

## Escaping this in record init

```babble
# skip interpreter-lean: expects a front-end error
def R = record (x: int) (
    def m = fn (): int -> (this.x)
    init (
        assert(this.m() > 0)
    )
)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0106]: this cannot escape a value class under construction
  --> <input>:4
   |
 4 |         assert(this.m() > 0)
   |         ^^^^^^^^^^^^^^^^^^^^
```

## Post-delegation statements in record secondary init

```babble
# skip interpreter-lean: expects a front-end error
def R = record (x: int, y: int) (
    init (v: int) -> (
        this(v, v)
        assert(this.x == v)
    )
)
```

```diagnostic
error[E0403]: Record delegating init cannot have statements after this(...)
  --> <input>:4:9
   |
 4 |         assert(this.x == v)
   |         ^^^^^^^^^^^^^^^^^^^
```

## Return inside init

```babble
# skip interpreter-lean: expects a front-end error
def C = class () (
    init (
        return 1
    )
)
```

```diagnostic
error[E0104]: return in an init constructor
  --> <input>:3:9
   |
 3 |         return 1
   |         ^^^^^^^^
```

## Recurse inside init

```babble
# skip interpreter-lean: expects a front-end error
def C = class () (
    init (
        recurse()
    )
)
```

```diagnostic
error[E0104]: recurse cannot be used in an init constructor
  --> <input>:3:9
   |
 3 |         recurse()
   |         ^^^^^^^
```

## Mut modifier on init is rejected

```babble
# skip interpreter-lean: expects a front-end error
def C = class () (
    var x: int
    init mut (this.x = 1)
)
```

```diagnostic
error[E0303]: mut is not allowed on init: constructing this is always allowed
  --> <input>:3:5
   |
 3 |     init mut (this.x = 1)
   |     ^^^^^^^^^^^^^^^^^^^^^
```

## Record init cannot be io

```babble
# skip interpreter-lean: expects a front-end error
def R = record (x: int) (
    init io (
        println(this.x)
    )
)
```

```diagnostic
error[E0201]: value class R constructor must be pure
  --> <input>:2:5
   |
 2 | |     init io (
 3 | |         println(this.x)
 4 | |     )
   | |^

error[E0403]: Record init cannot be io
  --> <input>:2:5
   |
 2 | |     init io (
 3 | |         println(this.x)
 4 | |     )
   | |^
```

## Record init cannot be volatile

```babble
# skip interpreter-lean: expects a front-end error
def R = record (x: int) (
    init volatile (
        assert(this.x > 0)
    )
)
```

```diagnostic
error[E0403]: Record init cannot be volatile
  --> <input>:2:5
   |
 2 | |     init volatile (
 3 | |         assert(this.x > 0)
 4 | |     )
   | |^
```

## Cannot move this inside init

```babble
# skip interpreter-lean: expects a front-end error
def C = class (def x: int) (
    init (
        def y = move(this)
        assert(y.x > 0)
    )
)
```

```diagnostic
error[E0201]: Cannot move or consume this inside init
  --> <input>:3:22
   |
 3 |         def y = move(this)
   |                      ^^^^
```

## Cannot freeze this inside init

```babble
# skip interpreter-lean: expects a front-end error
def C = class (def x: int) (
    init (
        def y = freeze(this)
        assert(y.x > 0)
    )
)
```

```diagnostic
error[E0201]: Cannot move or consume this inside init
  --> <input>:3:24
   |
 3 |         def y = freeze(this)
   |                        ^^^^
```

## Cannot discard this inside init

```babble
# skip interpreter-lean: expects a front-end error
def C = class (def x: int) (
    init (
        discard(this)
    )
)
```

```diagnostic
error[E0201]: Cannot move or consume this inside init
  --> <input>:3:17
   |
 3 |         discard(this)
   |                 ^^^^
```

## Cannot pass this to unique sink inside init

```babble
# skip interpreter-lean: expects a front-end error
def consume = fn (x: mut unique any): bool -> (not same(x, null))
def C = class (def x: int) (
    init (
        assert(consume(this))
    )
)
```

```diagnostic
error[E0201]: Cannot move or consume this inside init
  --> <input>:4:24
   |
 4 |         assert(consume(this))
   |                        ^^^^
```

## Pure init calling io function fails without io modifier

```babble
# skip interpreter-lean: expects a front-end error
def C = class (def x: int) (
    init (
        println(this.x)
    )
)
```

```diagnostic
error[E0403]: Constructor violates pure guarantee (performs I/O or external mutation): mark init as io
  --> <input>:2:5
   |
 2 | |     init (
 3 | |         println(this.x)
 4 | |     )
   | |^
```

## Demoted non-unique constructor cannot satisfy unique parameter

```babble
# skip interpreter-lean: expects a front-end error
def Reg = class () (
    var items: mut list of any = list()
    def add = fn mut (x: shared any) -> (this.items.add(x))
)
def Tracked = class (def id: int, reg: mut Reg) (
    init (reg.add(this))
)
def takeU = fn (t: unique Tracked): int -> (t.id)
def r = Reg()
takeU(Tracked(1, r))
```

```diagnostic
error[E0312]: Argument for const unique parameter t must be unique, got const shared
  --> <input>:10:7
   |
10 | takeU(Tracked(1, r))
   |       ^^^^^^^^^^^^^
```
