# Soundness of private unique fields (BIP109)

A value held by an owned `var` field has one reference whatever aliases the object has, because
`move(this.f)` empties the field at run time and nothing else can read it.

```babble
# babble preamble
def Box = class (var v: int)
def Slot = class () (
    private var held: mut unique Box? = null
    def put = fn mut (b: mut unique Box): void -> (this.held = move(b))
    def take = fn mut (): mut unique Box? -> (move(this.held))
    def with = fn mut calling f (f: fn (Box): int): int -> (
        def b = move(this.held) otherwise (return -1)
        def r = f(b)
        this.held = move(b)
        r
    )
)
```

## Two moves in a row never yield the value twice

```babble
# skip interpreter-lean: stuck: No such name: move
def Twice = class () (
    private var b: mut unique Box? = Box(1)
    def both = fn mut (): bool -> (
        def x = move(this.b)
        def y = move(this.b)
        x != null and y == null
    )
)
def t = Twice()
assert(t.both() and not t.both())
```

## A move whose result is discarded still empties the field

```babble
# skip interpreter-lean: stuck: No such name: move
def s = Slot()
s.put(Box(1))
discard(s.take())
assert(s.take() == null)
```

## A method called between move and assignment finds the field empty

```babble
# skip interpreter-lean: stuck: No such name: move
def Re = class () (
    private var b: mut unique Box? = Box(7)
    def take = fn mut (): mut unique Box? -> (move(this.b))
    def run = fn mut (): bool -> (
        def b = move(this.b)
        def empty = this.take() == null
        this.b = move(b)
        empty
    )
)
def r = Re()
assert(r.run() and r.run() and r.take()!.v == 7)
```

## An exception between move and assignment leaves the field empty

```babble
# skip interpreter-lean: stuck: No such name: move
def s = Slot()
s.put(Box(7))
def r = try (s.with(fn (b: Box): int -> (throw exception("no")))) catch (-5)
assert(r == -5 and s.take() == null)
```

## Moves in a loop see each refill

```babble
# skip interpreter-lean: stuck: No such name: move
def Loop = class () (
    private var b: mut unique Box? = Box(0)
    def run = fn mut (n: int): int -> (
        for i in 0..<n do (
            def b = move(this.b) otherwise (return -1)
            b.v += i
            this.b = move(b)
        )
        def last = move(this.b)
        if last == null then (-2) else (last.v)
    )
)
assert(Loop().run(5) == 10)
```

## A frozen object never gives its value away

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (): mut unique Box? -> (
    def s = Slot()
    s.put(Box(1))
    def frozen = freeze(s)
    frozen.take()
)
```

```diagnostic
error[E0301]: Function f violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:13:9
   |
13 | | def f = fn (): mut unique Box? -> (
14 | |     def s = Slot()
15 | |     s.put(Box(1))
16 | |     def frozen = freeze(s)
17 | |     frozen.take()
18 | | )
   | |^

error[E0312]: Cannot freeze s: reaches a non-unique value
  --> <input>:16:25
   |
16 |     def frozen = freeze(s)
   |                         ^

error[E0312]: Cannot call mut method on const unique value
  --> <input>:17:5
   |
17 |     frozen.take()
   |     ^^^^^^^^^^^^^
```

## A value that refers to its owner is rejected

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def Node = class (def owner: mut Ring)
def Ring = class () (
    private var n: mut unique Node? = null
    def tie = fn mut shared (): void -> (this.n = Node(this))
    def take = fn mut (): mut unique Node? -> (move(this.n))
)
```

```diagnostic
error[E0312]: Cannot transfer to unique: reaches a non-unique value
  --> <input>:16:42
   |
16 |     def tie = fn mut shared (): void -> (this.n = Node(this))
   |                                          ^^^^^^^^^^^^^^^^^^^
```

## A value aliased by a container is rejected

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def leak = fn (s: mut Slot): int -> (
    def b = Box(1)
    def xs = list of mut Box (b)
    s.put(move(b))
    xs.size()
)
```

```diagnostic
error[E0312]: Argument for mut unique parameter b must be unique, got mut shared
  --> <input>:16:11
   |
16 |     s.put(move(b))
   |           ^^^^^^^

error[E0312]: Cannot move b: variable is not unique (mut shared)
  --> <input>:16:16
   |
16 |     s.put(move(b))
   |                ^
```

## A stored value can't be used under its old name

```babble
# skip interpreter-lean: expects a front-end error
def reuse = fn (s: mut Slot): int -> (
    def b = Box(1)
    s.put(move(b))
    b.v
)
```

```diagnostic
error[E0305]: Use of moved variable b
  --> <input>:16:5
   |
16 |     b.v
   |     ^
```

## A borrowed value can't be stored

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def Bad = class () (
    private var b: mut unique Box? = null
    def put = fn mut (x: mut Box): void -> (this.b = x)
    def take = fn mut (): mut unique Box? -> (move(this.b))
)
```

```diagnostic
error[E0304]: Borrowed parameter x escapes via field .b: mark parameter as shared x
  --> <input>:15:45
   |
15 |     def put = fn mut (x: mut Box): void -> (this.b = x)
   |                                             ^^^^^^^^^^

error[E0306]: Cannot transfer mut borrowed to mut unique (field .b)
  --> <input>:15:45
   |
15 |     def put = fn mut (x: mut Box): void -> (this.b = x)
   |                                             ^^^^^^^^^^
```

## A lent element blocks freezing the object that owns it

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def Bag = class () (
    private def xs: mut unique list of mut Box = list of mut Box ()
    def add = fn mut (x: mut shared Box): void -> (discard(this.xs.add(x)))
    def first = fn mut (): mut Box -> (this.xs.get(0))
)
def f = fn (): int -> (
    def bag = Bag()
    bag.add(Box(1))
    def b = bag.first()
    discard(freeze(bag))
    b.v
)
```

```diagnostic
error[E0306]: Cannot freeze bag: value is borrowed by b
  --> <input>:22:20
   |
22 |     discard(freeze(bag))
   |                    ^^^
```

## A header field consumes its argument

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def R = record (private b: mut unique Box) (def v = fn (): int -> (this.b.v))
def f = fn (): int -> (
    def b = Box(1)
    def r = R(b)
    b.v = 2
    r.v()
)
```

```diagnostic
error[E0305]: Use of moved variable b
  --> <input>:17:5
   |
17 |     b.v = 2
   |     ^
```

## Two parallel branches can't both move the field

```babble
# skip interpreter-lean: expects a front-end error
def P = class () (
    private var b: mut unique Box? = Box(1)
    def race = fn mut (): bool -> (
        parallel (
            def x = move(this.b)
            def y = move(this.b)
        ) then (x == null or y == null)
    )
)
```

```diagnostic
error[E0303]: Parallel branch must be threadsafe: mutates 'this' inside parallel branch
  --> <input>:17:21
   |
17 |             def x = move(this.b)
   |                     ^^^^^^^^^^^^

error[E0303]: Parallel branch must be threadsafe: mutates 'this' inside parallel branch
  --> <input>:18:21
   |
18 |             def y = move(this.b)
   |                     ^^^^^^^^^^^^
```

## A method that moves its field is not idempotent

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def I = class () (
    private var b: mut unique Box? = Box(1)
    def take = fn mut idempotent (): mut unique Box? -> (move(this.b))
)
```

```diagnostic
error[E0309]: Function take declared idempotent violates idempotent guarantee
  --> <input>:15:16
   |
15 |     def take = fn mut idempotent (): mut unique Box? -> (move(this.b))
   |                ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```
