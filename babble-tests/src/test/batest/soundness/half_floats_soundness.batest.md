# Half-float soundness and edge-case parity (`float16` and `bfloat16`)

References: `BIP033-D7`, `BIP032`, `Float16`, `BFloat16`, `Bootstrap`, `WasmHalfFloatRuntimeGen`.

```skip
interpreter-lean: unsupported: float16 and bfloat16 scalars
verifier-lean: unsupported: float16 and bfloat16 scalars
```

## Exact RNE rounding and subnormals for float16

```babble
# 65504 is max finite f16; 65519 rounds to 65504; 65520 rounds to +Inf (tie to even).
assert(float16(65504.0) == 65504.0f16)
assert(float16(65519.0) == 65504.0f16)
assert(float16(65520.0) > 65504.0f16)
# Min subnormal is 2^-24 = 5.960464477539063e-8
def minSub = float16(0x1.0p-24)
assert(minSub > 0.0f16 and float(minSub) == 0x1.0p-24f)
assert(float16(0x1.0p-25) == 0.0f16)
```

## Exact RNE rounding and ties-to-even for bfloat16

```babble
# bfloat16 has 7 mantissa bits: ULP at 1.0 is 2^-7 = 1/128.
# 1.0 + 1/256 is an exact midpoint tie to even (1.0); 1.0 + 3/256 ties to even (1.0 + 2/128).
def t0 = bfloat16(1.0 + 1.0 / 256.0)
def t1 = bfloat16(1.0 + 3.0 / 256.0)
assert(float(t0) == 1.0f)
assert(float(t1) == 1.0f + 2.0f / 128.0f)
```

## Single-step double-to-half conversion avoids double rounding

```babble
# For float16: 1.0 + 2^-11 + 2^-30 is slightly above the midpoint 1.0 + 2^-11,
# so single-step RNE from double rounds UP to 1.0 + 2^-10 (unlike double->float->f16).
def x = 1.0 + 0x1.0p-11 + 0x1.0p-30
assert(float(float16(x)) == 1.0f + 0x1.0p-10f)
# For bfloat16: 1.0 + 2^-8 + 2^-30 rounds UP to 1.0 + 2^-7.
def y = 1.0 + 0x1.0p-8 + 0x1.0p-30
assert(float(bfloat16(y)) == 1.0f + 0x1.0p-7f)
```

## Dynamic dispatch on narrowed half-floats

```babble
def addAny = fn (a: any, b: any): any -> (
    if a is float16 and b is float16 then ( a + b )
    else if a is bfloat16 and b is bfloat16 then ( a + b )
    else ( 0 )
)
assert(addAny(1.5f16, 2.5f16) == 4.0f16)
assert(addAny(1.5bf16, 2.5bf16) == 4.0bf16)
```

## Mutable captured float16 and bfloat16 cells

```babble
def makeAcc = fn (): fn io (float16, bfloat16): float -> (
    var h = 1.0f16
    var b = 2.0bf16
    fn io (dh: float16, db: bfloat16): float -> (
        h = h + dh
        b = b + db
        h + float(b)
    )
)
def acc = makeAcc()
assert(acc(0.5f16, 1.5bf16) == 5.0f)
assert(acc(1.0f16, 0.5bf16) == 6.5f)
```

## Dynamic SelectCache field boxing on unboxed half-float fields

```babble
def Box = class (var h: float16, var b: bfloat16, var s: short)
def box: any = Box(1.5f16, 2.5bf16, short(4))
def dynH: any = (box as Box).h
def dynB: any = (box as Box).b
def dynS: any = (box as Box).s
assert(dynH is float16 and dynH == 1.5f16)
assert(dynB is bfloat16 and dynB == 2.5bf16)
assert(dynS is short and dynS == short(4))
```

## Higher-order default parameter and omitted-arg half-float calls

```babble
def f = fn (a: float16 = 1.5f16, b: bfloat16 = 2.5bf16): float -> ( a + float(b) )
def g = f
assert(g() == 4.0f)
assert(g(3.0f16) == 5.5f)
assert(g(b: 4.5bf16) == 6.0f)
```

## Array hashing and equality parity for float16 and bfloat16

```babble
def a1 = array of float16 .of(0.0f16, 1.5f16, -2.0f16)
def a2 = array of float16 .of(0.0f16, 1.5f16, -2.0f16)
def a3 = array of float16 .of(-0.0f16, 1.5f16, -2.0f16)
assert(a1 == a2 and a1 != a3)
def b1 = array of bfloat16 .of(1.0bf16, 2.0bf16)
def b2 = array of bfloat16 .of(1.0bf16, 2.0bf16)
assert(b1 == b2)
```
