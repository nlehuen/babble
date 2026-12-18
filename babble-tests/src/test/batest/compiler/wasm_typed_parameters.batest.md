# WebAssembly 3.0 typed reference parameters

References: BIP071-D11, BIP071-D12

A function's direct WebAssembly signature types a parameter of a class, enum, interface, `string` or `array of T` type with its heap type, `(ref null $T)`, instead of `$Any`. Callers that hold a boxed value cast it once at the call, and a cast the parameter's type already guarantees disappears in the callee.

## The caller casts once and the callee reads its array directly

`viaAny` holds an `any`, so it casts at the call to `total`; `total` reads its array parameter with no cast.

```babble
# skip interpreter-lean: unsupported: 'as'
def total = fn (a: array of int): int -> (a.get(0) + a.size())
def viaAny = fn (x: any): int -> (total(x as array of int))
assert(viaAny(array.of(3, 4)) == 5)
```

```hir
;; hir -O0 fn=viaAny
fn viaAny (x:obj) -> int {pure unique}
  (call-fn total (as var(x) java|array of int|[I))
```

```hir
;; hir -O1,-O2 fn=viaAny
fn viaAny (x:obj) -> int {pure unique}
  (block
    (def a (as var(x) java|array of int|[I))
    (+:int (array-op GET var(a) 0:int) (array-op SIZE var(a))))
```

```wat
;; wat -O0 fn=total
(func $M0_fn1_total (type $t1) (param $a (ref null $IntArray)) (result i32)
  (local $$arr (ref null $I32Arr))
  (local $$idx i32)
  local.get 0
  struct.get $IntArray 1
  local.set 1
  i32.const 0
  local.tee 2
  local.get 1
  array.len
  i32.const 1
  call $arr_check_bounds
  local.get 1
  ref.as_non_null
  local.get 2
  array.get $I32Arr
  local.get 0
  struct.get $IntArray 1
  array.len
  i32.add
)
```

```wat
;; wat -O0 fn=viaAny
(func $M0_fn2_viaAny (type $t1) (param $x (ref null $Any)) (result i32)
  (local $$asTmp (ref null $Any))
  local.get 0
  local.set 1
  local.get 1
  ref.test (ref $IntArray)
  i32.eqz
  if
    global.get $S_1
    ref.as_non_null
    local.get 1
    call $describe_type
    call $str_concat
    i32.const 1
    call $throw_msg
    unreachable
  end
  local.get 1
  ref.cast (ref null $IntArray)
  call $M0_fn1_total
)
```

## An exhaustive enum match keeps its guarded arm (BIP071-D12)

The scrutinee is the typed parameter, so the match tests it for null only, and the type checker's exhaustiveness proof makes the no-match path `unreachable`.

```babble
# skip interpreter-lean: unsupported: 'match'
def Day = enum ( def MON; def TUE; def WED )
def h = fn (d: Day, x: int): int -> (
    match d
    case Day.MON if x > 0 then (1)
    case Day.MON then (2)
    case Day.TUE then (3)
    case Day.WED then (4)
)
assert(h(Day.MON, 1) + h(Day.MON, 0) + h(Day.TUE, 0) + h(Day.WED, 0) == 10)
```

```hir
;; hir -O0 fn=h
fn h (d:obj, x:int) -> int {nothrow unique}
  (match var(d)
    (case (babble-enum Day.MON#0) if (>:bool var(x) 0:int) (block 1:int))
    (case (babble-enum Day.MON#0) (block 2:int))
    (case (babble-enum Day.TUE#1) (block 3:int))
    (case (babble-enum Day.WED#2) (block 4:int)))
```

```hir
;; hir -O1,-O2 fn=h
fn h (d:obj, x:int) -> int {nothrow unique}
  (match var(d)
    (case (babble-enum Day.MON#0) if (>:bool var(x) 0:int) 1:int)
    (case (babble-enum Day.MON#0) 2:int)
    (case (babble-enum Day.TUE#1) 3:int)
    (case (babble-enum Day.WED#2) 4:int))
```

```wat
;; wat -O1 fn=h
(func $M0_fn2_h (type $t1) (param $d (ref null $C0_Day)) (param $x i32) (result i32)
  (local $v_$match (ref null $C0_Day))
  (local $$eOrd i32)
  local.get 0
  local.set 2
  block (result i32)
    local.get 2
    ref.is_null
    if (result i32)
      i32.const 0
    else
      local.get 2
      global.get $G_E0_Day_MON
      ref.eq
    end
    if
      local.get 1
      i32.const 0
      i32.gt_s
      if
        i32.const 1
        br 2
      end
    end
    local.get 2
    ref.is_null
    i32.eqz
    if
      local.get 2
      struct.get $C0_Day 2
      local.set 3
      block
        block
          block
            block
              local.get 3
              br_table 0 1 2 3
            end
            i32.const 2
            br 4
          end
          i32.const 3
          br 3
        end
        i32.const 4
        br 2
      end
    end
    unreachable
  end
)
```
