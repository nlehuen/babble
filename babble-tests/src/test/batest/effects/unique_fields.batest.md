# Private unique fields (BIP109)

A `private` instance field may own its value. A `var` field is emptied by `move(this.f)` and
refilled by assignment; a `def` field only lends its value.

```babble
# babble preamble
def Box = class (var v: int)
def Slot = class () (
    private var held: mut unique Box? = null
    def put = fn mut (b: mut unique Box): void -> (this.held = move(b))
    def take = fn mut (): mut unique Box? -> (move(this.held))
    def bump = fn mut (): int -> (
        def b = move(this.held) otherwise (return -1)
        b.v += 1
        def r = b.v
        this.held = move(b)
        r
    )
)
```

## A var field is emptied by move and refilled by assignment

```babble
# skip interpreter-lean: stuck: No such name: move
def s = Slot()
assert(s.bump() == -1)
s.put(Box(4))
assert(s.bump() == 5 and s.bump() == 6)
def alias = s
def b = s.take() otherwise (throw exception("empty"))
assert(b.v == 6 and alias.take() == null and s.bump() == -1)
```

## Assigning an owned field yields null

```babble
# skip interpreter-lean: stuck: No such name: move
def Keep = class () (
    private var held: mut unique Box? = null
    def set = fn mut (b: mut unique Box) -> (this.held = move(b))
    def take = fn mut (): mut unique Box? -> (move(this.held))
)
def k = Keep()
assert(k.set(Box(1)) == null and k.take() != null)
```

## Header fields, initializers, and init may fill an owned field

```babble
# skip interpreter-lean: stuck: No such name: move
def H = class (private var a: mut unique Box?) (
    private var b: mut unique Box? = Box(2)
    private var c: mut unique Box?
    init (this.c = Box(3))
    def sum = fn mut (): int -> (
        def x = move(this.a)!
        def y = move(this.b)!
        def z = move(this.c)!
        x.v + y.v + z.v
    )
)
assert(H(Box(1)).sum() == 6)
```

## A def field lends its value to the methods of its object

```babble
# skip interpreter-lean: stuck: No such name: move
def Bag = class () (
    private def xs: mut unique list of int = list of int ()
    def add = fn mut (x: int): void -> (discard(this.xs.add(x)))
    def size = fn (): int -> (this.xs.size())
    def view = fn (): list of int -> (this.xs)
)
def bag = Bag()
bag.add(3)
bag.add(4)
assert(bag.size() == 2 and bag.view().get(1) == 4)
```

## A record may own a field too

```babble
# skip interpreter-lean: unsupported: 'array'
def Counter = record (name: string, private hits: mut unique array of int) (
    def hit = fn mut (): int -> (
        this.hits.set(0, this.hits.at(0) + 1)
        this.hits.at(0)
    )
)
def c = Counter("a", array of int (1))
assert(c.hit() == 1 and c.hit() == 2)
```

## A const unique field owns a frozen value

```babble
# skip interpreter-lean: stuck: No such name: move
def Holder = class () (
    private var xs: unique list? of int = null
    def set = fn mut (xs: unique list of int): void -> (this.xs = move(xs))
    def take = fn mut (): unique list? of int -> (move(this.xs))
)
def h = Holder()
h.set(freeze(list(1, 2)))
assert(h.take() != null and h.take() == null)
```

## A generic class may own a value of its type parameter

```babble
# skip interpreter-lean: stuck: No such name: move
def Cell of T = class () (
    private var v: mut unique T? = null
    def set = fn mut (x: mut unique T): void -> (this.v = move(x))
    def take = fn mut (): mut unique T? -> (move(this.v))
)
def c = Cell of (mut Box) ()
c.set(Box(8))
def b = c.take()!
b.v = 9
assert(b.v == 9 and c.take() == null)
```

## Only a private field may be unique

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def Bad = class (var b: mut unique Box?)
```

```diagnostic
error[E0312]: Stored position cannot be unique: mut unique Box?
  --> <input>:14:25
   |
14 | def Bad = class (var b: mut unique Box?)
   |                         ^^^^^^^^^^^^^^^
```

## A static field can't be unique

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def Bad = class () static (private var b: mut unique Box? = null)
```

```diagnostic
error[E0312]: Stored position cannot be unique: mut unique Box?
  --> <input>:14:43
   |
14 | def Bad = class () static (private var b: mut unique Box? = null)
   |                                           ^^^^^^^^^^^^^^^
```

## A unique var field must be nullable

```babble
# skip interpreter-lean: expects a front-end error
def Bad = class (private var b: mut unique Box) (def f = fn mut (): void -> (this.b = Box(1)))
```

```diagnostic
error[E0312]: Unique var field must be nullable: b (move(this.b) leaves null in it)
  --> <input>:14:18
   |
14 | def Bad = class (private var b: mut unique Box) (def f = fn mut (): void -> (this.b = Box(1)))
   |                  ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## A unique var field can't be read

```babble
# skip interpreter-lean: expects a front-end error
def Bad = class () (
    private var b: mut unique Box? = null
    def empty = fn (): bool -> (this.b == null)
)
```

```diagnostic
error[E0312]: Cannot read unique var field .b: take its value with move(this.b) and assign it back
  --> <input>:16:33
   |
16 |     def empty = fn (): bool -> (this.b == null)
   |                                 ^^^^^^
```

## Moving a field needs a mut method

```babble
# skip interpreter-lean: expects a front-end error
def Bad = class () (
    private var b: mut unique Box? = Box(1)
    def take = fn (): mut unique Box? -> (move(this.b))
)
```

```diagnostic
error[E0303]: Cannot mutate this (move of field .b): function is not declared mut
  --> <input>:16:43
   |
16 |     def take = fn (): mut unique Box? -> (move(this.b))
   |                                           ^^^^^^^^^^^^
```

## Storing a named value needs move

```babble
# skip interpreter-lean: expects a front-end error
def Bad = class () (
    private var b: mut unique Box? = null
    def put = fn mut (x: mut unique Box): void -> (this.b = x)
)
```

```diagnostic
error[E0312]: Cannot store x in unique field .b: use move(x)
  --> <input>:16:52
   |
16 |     def put = fn mut (x: mut unique Box): void -> (this.b = x)
   |                                                    ^^^^^^^^^^
```

## Storing a shared value is rejected

```babble
# skip interpreter-lean: expects a front-end error
def Bad = class () (
    private var b: mut unique Box? = null
    def put = fn mut (x: mut shared Box): void -> (this.b = x)
)
```

```diagnostic
error[E0312]: Cannot transfer mut shared to mut unique (field .b)
  --> <input>:16:52
   |
16 |     def put = fn mut (x: mut shared Box): void -> (this.b = x)
   |                                                    ^^^^^^^^^^
```

## A def field can't be moved

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def Bad = class () (
    private def b: mut unique Box = Box(1)
    def take = fn mut (): mut unique Box -> (move(this.b))
)
```

```diagnostic
error[E0312]: Function take declared unique return violates unique guarantee
  --> <input>:16:16
   |
16 |     def take = fn mut (): mut unique Box -> (move(this.b))
   |                ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0306]: Cannot transfer mut borrowed to mut unique (return)
  --> <input>:16:45
   |
16 |     def take = fn mut (): mut unique Box -> (move(this.b))
   |                                             ^^^^^^^^^^^^^^

error[E0312]: Cannot move expression: target must be a unique local variable
  --> <input>:16:51
   |
16 |     def take = fn mut (): mut unique Box -> (move(this.b))
   |                                                   ^^^^^^
```

## A lent value can't be shared

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def Bad = class () (
    private def b: mut unique Box = Box(1)
    def leak = fn mut (): mut shared Box -> (this.b)
)
```

```diagnostic
error[E0306]: Cannot transfer mut borrowed to mut shared (return)
  --> <input>:16:45
   |
16 |     def leak = fn mut (): mut shared Box -> (this.b)
   |                                             ^^^^^^^^
```

## A field can't be moved in init

```babble
# skip interpreter-lean: expects a front-end error
def Bad = class () (
    private var b: mut unique Box? = Box(1)
    init (discard(move(this.b)))
)
```

```diagnostic
error[E0201]: Cannot move field .b inside init
  --> <input>:16:19
   |
16 |     init (discard(move(this.b)))
   |                   ^^^^^^^^^^^^
```
