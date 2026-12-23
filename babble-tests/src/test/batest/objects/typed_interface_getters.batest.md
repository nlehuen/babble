# Typed interface getters

References: BIP071-D13, BIP025-D16

On WebAssembly, the getter of a field an interface declares with a `string`, class, enum, interface or `array of T` type returns that type's reference type, and a field of a type variable keeps the boxed `$Any` result (`objects/interface_field_reads.batest.md` pins the `string` getter and its read site). These cases read every kind of typed field from every kind of implementation, on every engine.

```babble
# babble preamble
def Shape = interface ( def area: fn (): int )
def Sq = record (s: int) implements Shape ( def area = fn (): int -> (this.s * this.s) )
def Day = enum ( def MON; def TUE )
def Holder = interface (
    def shape: Shape
    def sq: Sq
    def day: Day
)
```

## Class, enum and interface fields reach a record and an object

The object stores `shape` as a `Sq`, narrower than the `Shape` the interface declares.

```babble
def H = record (shape: Shape, sq: Sq, day: Day) implements Holder
def O = (class () implements Holder (
    def shape = Sq(2)
    def sq = Sq(3)
    def day = Day.TUE
))()
def total = fn (h: Holder): int -> (h.shape.area() + h.sq.s + h.day.ordinal)
assert(total(H(Sq(1), Sq(5), Day.MON)) == 6 and total(O) == 8)
```

```wat
;; wat -O1,-O2 fn=get_I1_Holder_sq
(func $get_I1_Holder_sq (type $t1) (param $$recv (ref $Object)) (result (ref null $C0_Sq))
  block
    block
      block
        local.get 0
        struct.get $Object 0
        struct.get $VTable 0
        i32.const 2
        i32.sub
        br_table 0 1 2
      end
      local.get 0
      ref.cast (ref $C2_H)
      struct.get $C2_H 2
      return
    end
    local.get 0
    ref.cast (ref $C3_class)
    struct.get $C3_class 3
    return
  end
  local.get 0
  global.get $S_1
  ref.as_non_null
  local.get 0
  struct.get $Object 0
  struct.get $VTable 9
  ref.as_non_null
  call_ref $GetMemFnSig
  ref.cast (ref null $C0_Sq)
)
```

## An array field is read once per use

```babble
# skip interpreter-lean: unsupported: 'array'
def Bag = interface ( def items: array of int )
def B = class (def items: array of int) implements Bag
def sumBag = fn (b: Bag): int -> (b.items.get(0) + b.items.size())
assert(sumBag(B(array.of(4, 5))) == 6)
```

## A nullable string field holds null

```babble
# skip verifier-lean: outside the fragment: comparison with null
# skip interpreter-lean: unsupported: member length of string
def Named = interface ( def name: string? )
def N = record (name: string?) implements Named
def len = fn (n: Named): int -> (
    def s = n.name
    if s == null then (-1) else (s.length())
)
assert(len(N(null)) == -1 and len(N("abc")) == 3)
```

## A field of a type variable stays boxed

```babble
def Box of T = interface ( def v: T )
def IntBox = record (v: int) implements Box of int
def StrBox = record (v: string) implements Box of string
def a = fn (b: Box of int): int -> (b.v + 1)
def s = fn (b: Box of string): string -> (b.v + "!")
assert(a(IntBox(41)) == 42 and s(StrBox("hi")) == "hi!")
```

## A sub-interface reads the field its parent declares

```babble
def Named = interface ( def name: string )
def Person = interface extends Named ( def age: int )
def P = record (name: string, age: int) implements Person
def label = fn (p: Person): string -> (p.name + p.age)
assert(label(P("ann", 7)) == "ann7")
```

## A field that may be undefined is read through its class's getMember

`Late` passes `this` out before `tag` is defined, so its getter arm asks the class for the field and casts the boxed value.

```babble
def Tagged = interface ( def tag: string )
def count = fn (t: Tagged): int -> (1)
def Late = class () implements Tagged (
    def k: int = count(this)
    def tag: string = "late"
)
def read = fn (t: Tagged): string -> (t.tag + "!")
assert(read(Late()) == "late!")
```

```wat
;; wat -O1,-O2 fn=get_I2_Tagged_tag
(func $get_I2_Tagged_tag (type $t1) (param $$recv (ref $Object)) (result (ref null $String))
  block
    block
      local.get 0
      struct.get $Object 0
      struct.get $VTable 0
      i32.const 2
      i32.sub
      br_table 0 1
    end
    local.get 0
    ref.cast (ref $C2_Late)
    struct.get $C2_Late 3
    ref.cast (ref null $String)
    return
  end
  local.get 0
  global.get $S_1
  ref.as_non_null
  local.get 0
  struct.get $Object 0
  struct.get $VTable 9
  ref.as_non_null
  call_ref $GetMemFnSig
  ref.cast (ref null $String)
)
```

## Error: Member used before definition: tag

The getter arm of `Early` asks the class for `tag`, which throws before the cast to `$String`.

```babble
def Tagged = interface ( def tag: string )
def peek = fn (t: Tagged): int -> (t.tag.length())
def Early = class () implements Tagged (
    def k: int = peek(this)
    def tag: string = "early"
)
Early()
```

```error
Member used before definition: tag
```

```wat
;; wat -O1,-O2 fn=get_I2_Tagged_tag
(func $get_I2_Tagged_tag (type $t1) (param $$recv (ref $Object)) (result (ref null $String))
  block
    block
      local.get 0
      struct.get $Object 0
      struct.get $VTable 0
      i32.const 2
      i32.sub
      br_table 0 1
    end
    local.get 0
    global.get $S_1
    ref.as_non_null
    call $C2_Early$getMember
    ref.cast (ref null $String)
    return
  end
  local.get 0
  global.get $S_1
  ref.as_non_null
  local.get 0
  struct.get $Object 0
  struct.get $VTable 9
  ref.as_non_null
  call_ref $GetMemFnSig
  ref.cast (ref null $String)
)
```
