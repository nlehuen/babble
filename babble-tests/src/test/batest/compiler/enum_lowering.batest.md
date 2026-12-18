# Enum HIR, Optimizer, and WebAssembly 3.0 Lowering (`BIP056-D13`)

Verifies target-neutral `HirEnumOpt` folds (constant `.ordinal`/`.name`/`.value`/`valueOf`/`fromValue`/`compareTo`/`==`/`!=`/`match`, single-assignment enum constant propagation, universal `.value` injectivity, `ValueOrder`-gated monotonicity, SCCP `IntBounds`) and O(1) `TABLESWITCH` / Wasm `br_table` lowering.

## Dense enum match lowers to Wasm br_table

```babble
# skip interpreter-lean: unsupported: 'match'
def Day = enum ( def MON; def TUE; def WED; def THU )
def num = fn (d: Day): int -> (
    match d
    case Day.MON then (10)
    case Day.TUE then (20)
    case Day.WED then (30)
    case Day.THU then (40)
)
assert(num(Day.MON) == 10 and num(Day.WED) == 30 and num(Day.THU) == 40)
```

```hir
;; hir -O0 fn=num
fn num (d:obj) -> int {nothrow unique}
  (match var(d)
    (case (babble-enum Day.MON#0) (block 10:int))
    (case (babble-enum Day.TUE#1) (block 20:int))
    (case (babble-enum Day.WED#2) (block 30:int))
    (case (babble-enum Day.THU#3) (block 40:int)))
```

```hir
;; hir -O1 fn=num
fn num (d:obj) -> int {nothrow unique}
  (match var(d)
    (case (babble-enum Day.MON#0) 10:int)
    (case (babble-enum Day.TUE#1) 20:int)
    (case (babble-enum Day.WED#2) 30:int)
    (case (babble-enum Day.THU#3) 40:int))
```

```hir
;; hir -O2 fn=num
fn num (d:obj) -> int {nothrow unique}
  (match var(d)
    (case (babble-enum Day.MON#0) 10:int)
    (case (babble-enum Day.TUE#1) 20:int)
    (case (babble-enum Day.WED#2) 30:int)
    (case (babble-enum Day.THU#3) 40:int))
```

```wat
;; wat -O1 fn=num
(func $M0_fn2_num (type $t1) (param $d (ref null $Any)) (result i32)
    (local $v_$recurse (ref null $Any))
    (local $v_$match (ref null $Any))
    (local $$stTmp (ref null $Any))
    (local $$eOrd i32)
    local.get 0
    local.tee 2
    drop
    block (result i32)
      local.get 2
      ref.test (ref $C0_Day)
      if
        local.get 2
        ref.cast (ref $C0_Day)
        struct.get $C0_Day 2
        local.set 4
        block
          block
            block
              block
                block
                  local.get 4
                  i32.const 0
                  i32.lt_s
                  br_if 4
                  local.get 4
                  i32.const 3
                  i32.gt_s
                  br_if 4
                  local.get 4
                  br_table 0 1 2 3 4
                end
                i32.const 10
                br 5
              end
              i32.const 20
              br 4
            end
            i32.const 30
            br 3
          end
          i32.const 40
          br 2
        end
      end
      global.get $S_1
      ref.as_non_null
      local.get 2
      call $format
      call $str_concat
      i32.const 3
      call $throw_msg
      unreachable
    end
  )
```

## Constant enum ops and single-assignment propagation fold at -O1

```babble
# skip interpreter-lean: unsupported: member length of string
def Http = enum of int ( def OK = 200; def NOT_FOUND = 404; def ERROR = 500 )
def folded = fn (): int -> (
    def c = Http.NOT_FOUND
    c.ordinal + c.value + c.name.length() + Http.OK.compareTo(c)
)
assert(folded() == 1 + 404 + 9 - 1)
```

```hir
;; hir -O0 fn=folded
fn folded () -> int {nothrow unique}
  (def c (enum-const Http.NOT_FOUND#1))
  (+:int (+:int (+:int (enum-op.ordinal var(c)) (enum-op.value var(c))) (jcall String.length (enum-op.name var(c)))) (enum-op.compare_to (enum-const Http.OK#0) var(c)))
```

```hir
;; hir -O1 fn=folded
fn folded () -> int {nothrow unique}
  413:int
```

```hir
;; hir -O2 fn=folded
fn folded () -> int {nothrow unique}
  413:int
```

## Constant enum match folds completely at -O1

```babble
# skip interpreter-lean: unsupported: 'match'
def Color = enum ( def RED; def GREEN; def BLUE )
def pick = fn (): int -> (
    def c = Color.GREEN
    match c
    case Color.RED then (1)
    case Color.GREEN then (42)
    case Color.BLUE then (99)
)
assert(pick() == 42)
```

```hir
;; hir -O0 fn=pick
fn pick () -> int {nothrow unique}
  (def c (enum-const Color.GREEN#1))
  (match var(c)
    (case (babble-enum Color.RED#0) (block 1:int))
    (case (babble-enum Color.GREEN#1) (block 42:int))
    (case (babble-enum Color.BLUE#2) (block 99:int)))
```

```hir
;; hir -O1 fn=pick
fn pick () -> int {nothrow unique}
  42:int
```

```hir
;; hir -O2 fn=pick
fn pick () -> int {nothrow unique}
  42:int
```

## Constant `valueOf` and `fromValue` fold at -O1

```babble
def Http = enum of int ( def OK = 200; def NOT_FOUND = 404; def SUCCESS = OK )
def lookup = fn (): bool -> (
    Http.valueOf("SUCCESS") == Http.OK and
        Http.fromValue(404) == Http.NOT_FOUND and
        Http.valueOf("MISSING") == null and
        Http.fromValue(999) == null
)
assert(lookup())
```

```hir
;; hir -O0 fn=lookup
fn lookup () -> bool {nothrow unique}
  (and (and (and (==:bool (enum-op.value_of name(Http) "SUCCESS") (enum-const Http.OK#0)) (==:bool (enum-op.from_value name(Http) 404:int) (enum-const Http.NOT_FOUND#1))) (==:bool (enum-op.value_of name(Http) "MISSING") null)) (==:bool (enum-op.from_value name(Http) 999:int) null))
```

```hir
;; hir -O1 fn=lookup
fn lookup () -> bool {nothrow unique}
  (and (==:bool null null) (==:bool null null))
```

```hir
;; hir -O2 fn=lookup
fn lookup () -> bool {nothrow unique}
  (and (==:bool null null) (==:bool null null))
```

## Universal `.value` injectivity (`fromValue(e.value) -> e`, `a.value == b.value -> a == b`)

```babble
def Tag = enum of string ( def A = "alpha"; def B = "beta"; def C = "gamma" )
def roundTrip = fn (t: Tag): Tag? -> ( Tag.fromValue(t.value) )
def sameVal = fn (a: Tag, b: Tag): bool -> ( a.value == b.value )
assert(roundTrip(Tag.B) == Tag.B)
assert(sameVal(Tag.A, Tag.A) and not sameVal(Tag.A, Tag.C))
```

```hir
;; hir -O0 fn=roundTrip
fn roundTrip (t:obj) -> obj {nothrow unique}
  (enum-op.from_value name(Tag) (enum-op.value var(t)))
```

```hir
;; hir -O1 fn=roundTrip
fn roundTrip (t:obj) -> obj {nothrow unique}
  var(t)
```

```hir
;; hir -O2 fn=roundTrip
fn roundTrip (t:obj) -> obj {nothrow unique}
  var(t)
```

```hir
;; hir -O0 fn=sameVal
fn sameVal (a:obj, b:obj) -> bool {nothrow unique}
  (==:bool (enum-op.value var(a)) (enum-op.value var(b)))
```

```hir
;; hir -O1 fn=sameVal
fn sameVal (a:obj, b:obj) -> bool {nothrow unique}
  (==:bool var(a) var(b))
```

```hir
;; hir -O2 fn=sameVal
fn sameVal (a:obj, b:obj) -> bool {nothrow unique}
  (==:bool var(a) var(b))
```

## `ValueOrder.STRICTLY_INCREASING` and `STRICTLY_DECREASING` rewrite `.value` ordering to ordinals

```babble
def Inc = enum of int ( def A = 10; def B = 20; def C = 30 )
def Dec = enum of int ( def A = 30; def B = 20; def C = 10 )
def ltInc = fn (a: Inc, b: Inc): bool -> ( a.value < b.value )
def ltDec = fn (a: Dec, b: Dec): bool -> ( a.value < b.value )
assert(ltInc(Inc.A, Inc.C) and not ltInc(Inc.C, Inc.A))
assert(ltDec(Dec.C, Dec.A) and not ltDec(Dec.A, Dec.C))
```

```hir
;; hir -O0 fn=ltInc
fn ltInc (a:obj, b:obj) -> bool {nothrow unique}
  (<:bool (enum-op.value var(a)) (enum-op.value var(b)))
```

```hir
;; hir -O1 fn=ltInc
fn ltInc (a:obj, b:obj) -> bool {nothrow unique}
  (<:bool (enum-op.ordinal var(a)) (enum-op.ordinal var(b)))
```

```hir
;; hir -O2 fn=ltInc
fn ltInc (a:obj, b:obj) -> bool {nothrow unique}
  (<:bool (enum-op.ordinal var(a)) (enum-op.ordinal var(b)))
```

```hir
;; hir -O0 fn=ltDec
fn ltDec (a:obj, b:obj) -> bool {nothrow unique}
  (<:bool (enum-op.value var(a)) (enum-op.value var(b)))
```

```hir
;; hir -O1 fn=ltDec
fn ltDec (a:obj, b:obj) -> bool {nothrow unique}
  (>:bool (enum-op.ordinal var(a)) (enum-op.ordinal var(b)))
```

```hir
;; hir -O2 fn=ltDec
fn ltDec (a:obj, b:obj) -> bool {nothrow unique}
  (>:bool (enum-op.ordinal var(a)) (enum-op.ordinal var(b)))
```

## `ValueOrder.NONE` preserves `.value` ordering without ordinal rewrite

```babble
def Mixed = enum of int ( def A = 20; def B = 5; def C = 30 )
def ltMixed = fn (a: Mixed, b: Mixed): bool -> ( a.value < b.value )
assert(ltMixed(Mixed.B, Mixed.A) and not ltMixed(Mixed.A, Mixed.B))
assert(ltMixed(Mixed.A, Mixed.C))
```

```hir
;; hir -O0 fn=ltMixed
fn ltMixed (a:obj, b:obj) -> bool {nothrow unique}
  (<:bool (enum-op.value var(a)) (enum-op.value var(b)))
```

```hir
;; hir -O1 fn=ltMixed
fn ltMixed (a:obj, b:obj) -> bool {nothrow unique}
  (<:bool (enum-op.value var(a)) (enum-op.value var(b)))
```

```hir
;; hir -O2 fn=ltMixed
fn ltMixed (a:obj, b:obj) -> bool {nothrow unique}
  (<:bool (enum-op.value var(a)) (enum-op.value var(b)))
```

## SCCP `IntBounds` proves `.ordinal` and integral `.value` ranges at -O2

```babble
def Pri = enum of int ( def LOW = 10; def MID = 20; def HIGH = 30 )
def inRange = fn (p: Pri): bool -> (
    p.ordinal >= 0 and p.ordinal < 3 and p.value >= 10 and p.value <= 30
)
assert(inRange(Pri.LOW) and inRange(Pri.MID) and inRange(Pri.HIGH))
```

```hir
;; hir -O0 fn=inRange
fn inRange (p:obj) -> bool {nothrow unique}
  (and (and (and (>=:bool (enum-op.ordinal var(p)) 0:int) (<:bool (enum-op.ordinal var(p)) 3:int)) (>=:bool (enum-op.value var(p)) 10:int)) (<=:bool (enum-op.value var(p)) 30:int))
```

```hir
;; hir -O1 fn=inRange
fn inRange (p:obj) -> bool {nothrow unique}
  (and (and (and (>=:bool (enum-op.ordinal var(p)) 0:int) (<:bool (enum-op.ordinal var(p)) 3:int)) (>=:bool (enum-op.value var(p)) 10:int)) (<=:bool (enum-op.value var(p)) 30:int))
```

```hir
;; hir -O2 fn=inRange
fn inRange (p:obj) -> bool {nothrow unique}
  true:bool
```
